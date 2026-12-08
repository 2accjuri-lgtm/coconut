package coconut.builder.build;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.path.PathFinder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Findet fuer einen Ziel-Blockstate eine Platzierung (Nachbar + Flaeche +
 * Trefferpunkt + Blickrichtung), die genau diesen Zustand erzeugt - und die ein
 * Server-Anti-Cheat auch akzeptiert:
 * <ul>
 *   <li>nur Flaechen, die zum Auge zeigen,</li>
 *   <li>der Klickpunkt ist das, was der Blickstrahl wirklich trifft - liegt ein
 *       anderer Block dazwischen, faellt die Moeglichkeit weg,</li>
 *   <li>die Blickrichtung zeigt genau auf diesen Klickpunkt (keine festen
 *       Himmelsrichtungen, die woanders hinschauen).</li>
 * </ul>
 * Die Ausrichtung (Treppe, Ofen, Observer ...) haengt dann davon ab, von wo aus man
 * schaut. Geht es vom aktuellen Standort nicht, sucht {@link #findStandSpot} einen
 * Platz, von dem aus es legal klappt.
 */
public final class PlacementSolver {
    private PlacementSolver() {}

    /** Standard-Reichweite: etwas unter der des Spielers, damit der Server nie knapp ablehnt. */
    public static double reach(ClientPlayerEntity player) {
        return Math.max(3.0, player.getBlockInteractionRange() - 0.3);
    }

    /**
     * Plan vom jetzigen Standort aus. Aufrecht, wenn das geht - geduckt nur, wenn es
     * noetig ist: an einer Kante, ohne Platz zum Aufrichten, oder wenn nur ein Block
     * zum Anklicken bleibt, der selbst reagieren wuerde (Kiste, Tuer, Hebel ...).
     */
    public static Optional<PlacePlan> solve(World world, ClientPlayerEntity player, TargetBlock target) {
        return solve(world, player, target, null);
    }

    /**
     * Wie {@link #solve(World, ClientPlayerEntity, TargetBlock)}, behandelt aber
     * {@code assumeSolid} als vorhandenen Block - so laesst sich vorab pruefen, ob
     * ein Hilfsblock an dieser Stelle die gewuenschte Ausrichtung ermoeglicht.
     */
    public static Optional<PlacePlan> solve(World world, ClientPlayerEntity player, TargetBlock target, BlockPos assumeSolid) {
        return solveAt(world, player, target, assumeSolid, player.getEntityPos(), canStand(world, player), reach(player));
    }

    /** Erst aufrecht (falls {@code mayStand}), sonst geduckt - von den Fuessen {@code feet} aus. */
    static Optional<PlacePlan> solveAt(World world, ClientPlayerEntity player, TargetBlock target, BlockPos assumeSolid,
                                       Vec3d feet, boolean mayStand, double reach) {
        if (mayStand) {
            Optional<PlacePlan> p = solveFrom(world, player, target, assumeSolid, feet.add(0, STAND_EYE, 0), reach, false);
            if (p.isPresent()) return p;
        }
        return solveFrom(world, player, target, assumeSolid, feet.add(0, CROUCH_EYE, 0), reach, true);
    }

    /** Kern: Platzierung vom Auge {@code eye} aus (das muss nicht die echte Position sein). */
    static Optional<PlacePlan> solveFrom(World world, ClientPlayerEntity player, TargetBlock target,
                                         BlockPos assumeSolid, Vec3d eye, double reach, boolean sneak) {
        SpecialBlocks.Recipe recipe = SpecialBlocks.recipeFor(target.state());
        Item item = recipe.placeItem();
        if (item == null || item == net.minecraft.item.Items.AIR) return Optional.empty();
        // Wand-Variante (Wandfackel, Wandschild ...) kommt aus demselben Item wie die Bodenvariante.
        Block want = target.state().getBlock();
        Block wallVariant = item instanceof BlockItem bi && want != bi.getBlock() && want.asItem() == item ? want : null;
        // Zweite Haelfte einer Doppelkiste: steht die erste schon, muss sie wirklich andocken (nicht einzeln daneben).
        BlockState ts = target.state();
        boolean dockChest = ts.getBlock() instanceof net.minecraft.block.ChestBlock
            && ts.get(net.minecraft.block.ChestBlock.CHEST_TYPE) != net.minecraft.block.enums.ChestType.SINGLE
            && world.getBlockState(target.pos().offset(net.minecraft.block.ChestBlock.getFacing(ts))).isOf(ts.getBlock());
        // Bauplan-Schiene: was herauskommt, haengt nur an der Startform (Blickrichtung beim Setzen: NORTH_SOUTH oder
        // EAST_WEST) - der Planer hat vorgerechnet, welche gehen (Endform, sonst Vorstufe; "trotzdem legen": jede, die
        // nichts Fertiges verbiegt). So passen Planer und Loeser zusammen, auch beim gedachten Nachbarn (Saeule).
        if (RailSim.isRail(ts)) {
            java.util.Set<net.minecraft.block.enums.RailShape> starts = railStarts.apply(target.pos());
            if (starts != null) {
                Optional<PlacePlan> r = starts.isEmpty() ? Optional.empty() : search(world, player, item, target.pos(), assumeSolid, null, eye, reach,
                    placed -> placed.isOf(ts.getBlock()) && starts.contains(RailSim.shape(placed)), recipe.post(), sneak, wallVariant, true);
                if (r.isPresent()) return r;
                // Endform nur aus der anderen Blickrichtung: dann wenigstens als Vorstufe (biegt sich spaeter selbst richtig)
                java.util.Set<net.minecraft.block.enums.RailShape> part = railFallbackStarts.apply(target.pos());
                if (part.isEmpty()) return r;
                return search(world, player, item, target.pos(), assumeSolid, null, eye, reach,
                    placed -> placed.isOf(ts.getBlock()) && part.contains(RailSim.shape(placed)), recipe.post(), sneak, wallVariant, true);
            }
        }
        return search(world, player, item, target.pos(), assumeSolid, null, eye, reach,
            placed -> accepts(placed, ts, recipe.post())
                && (!dockChest || placed.get(net.minecraft.block.ChestBlock.CHEST_TYPE) == ts.get(net.minecraft.block.ChestBlock.CHEST_TYPE)),
            recipe.post(), sneak, wallVariant);
    }

    /**
     * Wuerde ein Rechtsklick auf diesen Block (mit einem Block in der Hand) etwas
     * anderes tun als setzen - Kiste/Ofen oeffnen, Tuer/Hebel/Knopf schalten, Note
     * aendern ...? Dann muss man sich dafuer ducken.
     */
    public static boolean reactsToClick(World world, BlockPos pos, BlockState s) {
        if (s.hasBlockEntity()) return true; // Kisten, Oefen, Truhen, Schilder, Betten, Glocken ...
        if (s.createScreenHandlerFactory(world, pos) != null) return true; // Werkbank, Amboss, Steinsaege ...
        Block b = s.getBlock();
        return b instanceof net.minecraft.block.DoorBlock || b instanceof net.minecraft.block.TrapdoorBlock
            || b instanceof net.minecraft.block.FenceGateBlock || b instanceof net.minecraft.block.ButtonBlock
            || b instanceof net.minecraft.block.LeverBlock || b instanceof net.minecraft.block.AbstractRedstoneGateBlock
            || b instanceof net.minecraft.block.RedstoneWireBlock || b instanceof net.minecraft.block.NoteBlock
            || b instanceof net.minecraft.block.CakeBlock || b instanceof net.minecraft.block.CandleCakeBlock
            || b instanceof net.minecraft.block.AbstractCauldronBlock || b instanceof net.minecraft.block.ComposterBlock
            || b instanceof net.minecraft.block.FlowerPotBlock || b instanceof net.minecraft.block.RespawnAnchorBlock
            || b instanceof net.minecraft.block.DragonEggBlock || b instanceof net.minecraft.block.SweetBerryBushBlock
            || b instanceof net.minecraft.block.CaveVines;
    }

    /**
     * Darf er zum Setzen aufrecht stehen? Nicht an einer Kante (Mitte ueber Luft - da
     * haelt ihn nur das Ducken) und nicht, wenn ueber ihm kein Platz zum Aufrichten ist.
     */
    public static boolean canStand(World world, ClientPlayerEntity player) {
        Vec3d p = player.getEntityPos();
        BlockPos below = BlockPos.ofFloored(p.x, p.y - 0.1, p.z);
        if (world.getBlockState(below).getCollisionShape(world, below).isEmpty()) return false;
        return world.isSpaceEmpty(player, new Box(p.x - 0.3, p.y, p.z - 0.3, p.x + 0.3, p.y + 1.8, p.z + 0.3).contract(1.0E-7));
    }

    /**
     * Probiert alle sichtbaren Nachbarflaechen und Klickpunkte durch. {@code accept}
     * entscheidet, ob der simulierte Blockzustand passt (bei Eimern nicht gefragt).
     */
    private static Optional<PlacePlan> search(World world, ClientPlayerEntity player, Item item, BlockPos targetPos,
                                              BlockPos assumeSolid, BlockPos avoid, Vec3d eye, double reach,
                                              Predicate<BlockState> accept, SpecialBlocks.Post post, boolean sneak,
                                              Block wallVariant) {
        return search(world, player, item, targetPos, assumeSolid, avoid, eye, reach, accept, post, sneak, wallVariant, false);
    }

    /** {@code byStart}: Schiene, {@code accept} prueft die Startform (der Planer hat das Ergebnis schon gerechnet). */
    private static Optional<PlacePlan> search(World world, ClientPlayerEntity player, Item item, BlockPos targetPos,
                                              BlockPos assumeSolid, BlockPos avoid, Vec3d eye, double reach,
                                              Predicate<BlockState> accept, SpecialBlocks.Post post, boolean sneak,
                                              Block wallVariant, boolean byStart) {
        ItemStack stack = new ItemStack(item);
        Block baseBlock = item instanceof BlockItem bi ? bi.getBlock() : null;
        double r2 = reach * reach;

        float yaw0 = player.getYaw(), pitch0 = player.getPitch();
        // Geduckt oder nicht aendert manches Ergebnis (Kiste neben Kiste: einzeln statt Doppelkiste) - so rechnen,
        // wie der Plan spaeter klickt.
        net.minecraft.util.PlayerInput input0 = player.input == null ? null : player.input.playerInput;
        if (input0 != null) {
            player.input.playerInput = new net.minecraft.util.PlayerInput(input0.forward(), input0.backward(), input0.left(),
                input0.right(), input0.jump(), sneak, input0.sprint());
        }
        try {
            // Steht im Ziel etwas Ersetzbares mit Umriss (Gras, Schneedecke), trifft der Blick
            // zuerst DAS - dann wird es selbst angeklickt, wie im Vanilla-Spiel.
            BlockState here = world.getBlockState(targetPos);
            if (!here.isAir() && here.isReplaceable() && !here.getOutlineShape(world, targetPos).isEmpty()) {
                for (Direction face : Direction.values()) {
                    if (!Sight.faceVisible(eye, targetPos, face)) continue;
                    for (double[] fp : Sight.FACE_POINTS) {
                        Vec3d point = Sight.facePoint(targetPos, face, fp[0], fp[1]);
                        BlockHitResult hit = Sight.ray(world, player, eye, point);
                        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(targetPos)) continue;
                        if (eye.squaredDistanceTo(hit.getPos()) > r2) continue;
                        Optional<PlacePlan> plan = tryPlace(player, stack, baseBlock, wallVariant, item, targetPos, hit, eye, accept, post, false, sneak, byStart);
                        if (plan.isPresent()) return plan;
                    }
                }
            }

            for (Direction d : Direction.values()) {
                BlockPos neighbor = targetPos.offset(d);
                if (neighbor.equals(avoid)) continue;
                Direction face = d.getOpposite();
                boolean assumed = neighbor.equals(assumeSolid);
                BlockState ns = world.getBlockState(neighbor);
                if (!assumed && (ns.isAir() || ns.isReplaceable())) continue; // nichts zum Anklicken
                if (!sneak && !assumed && reactsToClick(world, neighbor, ns)) continue; // ginge nur geduckt
                if (!Sight.faceVisible(eye, neighbor, face)) continue;        // Rueckseite
                // Zugangspruefung: der angeklickte Block bleibt natuerlich stehen - nur die anderen sind "weg".
                boolean unghosted = Sight.ghost != null && Sight.ghost.remove(neighbor);
                try {
                for (double[] fp : Sight.FACE_POINTS) {
                    Vec3d point = Sight.facePoint(neighbor, face, fp[0], fp[1]);
                    if (eye.squaredDistanceTo(point) > r2) continue;
                    BlockHitResult hit;
                    if (assumed) {
                        // Der Block steht noch nicht - nur der Weg dorthin muss frei sein.
                        if (!Sight.clearTo(world, player, eye, point)) continue;
                        hit = new BlockHitResult(point, face, neighbor, false);
                    } else {
                        hit = Sight.ray(world, player, eye, point);
                        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(neighbor)
                            || hit.getSide() != face) continue; // verdeckt oder andere Flaeche
                        if (eye.squaredDistanceTo(hit.getPos()) > r2) continue;
                        if (!Sight.stable(world, player, eye, hit)) continue; // Kante: winzige Abweichung trifft woanders
                    }
                    Optional<PlacePlan> plan = tryPlace(player, stack, baseBlock, wallVariant, item, targetPos, hit, eye, accept, post, assumed, sneak, byStart);
                    if (plan.isPresent()) return plan;
                }
                } finally {
                    if (unghosted) Sight.ghost.add(neighbor);
                }
            }
        } finally {
            player.setYaw(yaw0);
            player.setPitch(pitch0);
            if (input0 != null) player.input.playerInput = input0;
        }
        return Optional.empty();
    }

    /** Blick genau auf den Treffer richten und simulieren, was dort entstehen wuerde. */
    private static Optional<PlacePlan> tryPlace(ClientPlayerEntity player, ItemStack stack, Block baseBlock, Block wallVariant, Item item,
                                                BlockPos targetPos, BlockHitResult hit, Vec3d eye,
                                                Predicate<BlockState> accept, SpecialBlocks.Post post,
                                                boolean assumedNeighbor, boolean sneak, boolean byStart) {
        float[] look = lookAt(eye, hit.getPos());
        PlacePlan plan = new PlacePlan(hit.getBlockPos(), hit.getSide(), hit.getPos(), look[0], look[1], item, post, sneak);
        if (baseBlock == null) {
            // Eimer: der Server zielt selbst mit der Blickrichtung; es zaehlt, dass der Strahl passt.
            BlockPos lands = hit.getBlockPos().offset(hit.getSide());
            // Ein angeklickter Block, der selbst Wasser aufnimmt (Stufe, Treppe, Falltuer ...), wird durchnaesst - das
            // Wasser kaeme nie ins Ziel (Test G: obere Stufe neben dem Becken wurde nass, beim Abbau blieb eine Quelle).
            if (item == net.minecraft.item.Items.WATER_BUCKET && !hit.getBlockPos().equals(targetPos)) {
                BlockState hs = player.getEntityWorld().getBlockState(hit.getBlockPos());
                if (hs.getBlock() instanceof net.minecraft.block.FluidFillable
                    && hs.contains(net.minecraft.state.property.Properties.WATERLOGGED)
                    && !hs.get(net.minecraft.state.property.Properties.WATERLOGGED)) return Optional.empty();
            }
            return lands.equals(targetPos) || hit.getBlockPos().equals(targetPos) ? Optional.of(plan) : Optional.empty();
        }
        // Auch mit leicht verschobenem Blick (Standplatz nie ganz mittig) muss dasselbe
        // herauskommen - sonst kippt z.B. eine Treppe an der 45-Grad-Grenze um.
        // Ebenso fuer einen leicht verschobenen Klickpunkt: das Paket uebertraegt ihn nur
        // gerundet - liegt er genau auf einer Grenze (z.B. halbe Hoehe bei Stufen), kaeme
        // auf dem Server etwas anderes heraus als hier berechnet.
        for (BlockHitResult h : jittered(hit))
        for (float[] d : ROBUST) {
            player.setYaw(look[0] + d[0]);
            player.setPitch(MathHelper.clamp(look[1] + d[1], -90f, 90f));
            ItemPlacementContext ctx = new ItemPlacementContext(player, Hand.MAIN_HAND, stack, h);
            if (!ctx.canPlace()) return Optional.empty();
            // Bei einem gedachten Hilfsblock ist die angeklickte Stelle noch leer - Minecraft
            // wuerde dorthin statt ans Ziel setzen. Sobald der Hilfsblock steht, stimmt es.
            if (!assumedNeighbor && !ctx.getBlockPos().equals(targetPos)) return Optional.empty();
            BlockState placed = simulate(baseBlock, wallVariant, ctx);
            if (placed != null && RailSim.isRail(placed) && !assumedNeighbor && !byStart) {
                // Schiene ausserhalb des Bauplans (Hilfsschiene): zaehlt, was nach dem Verbinden mit den Nachbarn
                // herauskommt - und kein fertiger Nachbar (keine Vorstufe) darf dabei verbogen werden.
                java.util.Map<BlockPos, BlockState> after = RailSim.place(player.getEntityWorld(), targetPos, placed, null);
                if (!railGuard.test(targetPos, after)) return Optional.empty();
                placed = after.get(targetPos);
            }
            if (placed == null || !accept.test(placed)) return Optional.empty();
        }
        return Optional.of(plan);
    }

    /**
     * Duerfen die Nachbarschienen so umbiegen, wie es das Setzen einer Schiene bei {@code target} ergibt ({@code after}:
     * alle geaenderten Zustaende)? Der Builder setzt hier die Schematic-Regel ein (fertige Schienen und Vorstufen nicht
     * verbiegen).
     */
    public static java.util.function.BiPredicate<BlockPos, java.util.Map<BlockPos, BlockState>> railGuard = (t, after) -> true;

    /**
     * Startformen (Blickrichtung beim Setzen), mit denen die Bauplan-Schiene bei dieser Stelle jetzt kommen darf - null =
     * keine Bauplan-Schiene. Setzt der Builder (siehe {@code BuildPlanner.railStarts}).
     */
    public static java.util.function.Function<BlockPos, java.util.Set<net.minecraft.block.enums.RailShape>> railStarts = p -> null;
    /** Ausweich-Startformen (nur Vorstufe) nach {@link #railStarts} - setzt der Builder. */
    public static java.util.function.Function<BlockPos, java.util.Set<net.minecraft.block.enums.RailShape>> railFallbackStarts = p -> java.util.Set.of();

    /**
     * Was beim Klick entstuende. Items wie Fackel, Schild, Banner oder Kopf setzen je nach
     * angeklickter Flaeche die Boden- oder die Wandvariante - hier nachgebildet wie in
     * Minecrafts {@code VerticallyAttachableBlockItem}: die Richtungen der Reihe nach, oben/
     * unten ergibt die Bodenvariante, seitlich die Wandvariante, die erste, die haelt, gilt.
     */
    private static BlockState simulate(Block baseBlock, Block wallVariant, ItemPlacementContext ctx) {
        if (wallVariant == null) return baseBlock.getPlacementState(ctx);
        World w = ctx.getWorld();
        BlockPos pos = ctx.getBlockPos();
        BlockState wall = wallVariant.getPlacementState(ctx);
        for (Direction d : ctx.getPlacementDirections()) {
            BlockState st = d.getAxis() == Direction.Axis.Y ? baseBlock.getPlacementState(ctx) : wall;
            if (st != null && st.canPlaceAt(w, pos)) {
                return w.canPlace(st, pos, net.minecraft.block.ShapeContext.absent()) ? st : null;
            }
        }
        return null;
    }

    private static final double HIT_JITTER = 0.06;

    /** Der Treffer plus vier leicht verschobene Varianten in der Flaechenebene. */
    private static BlockHitResult[] jittered(BlockHitResult hit) {
        Vec3d p = hit.getPos();
        Direction side = hit.getSide();
        double[][] offs = {{0, 0}, {HIT_JITTER, 0}, {-HIT_JITTER, 0}, {0, HIT_JITTER}, {0, -HIT_JITTER}};
        BlockHitResult[] out = new BlockHitResult[offs.length];
        for (int i = 0; i < offs.length; i++) {
            double a = offs[i][0], b = offs[i][1];
            Vec3d q = switch (side.getAxis()) {
                case X -> p.add(0, a, b);
                case Y -> p.add(a, 0, b);
                case Z -> p.add(a, b, 0);
            };
            out[i] = new BlockHitResult(q, side, hit.getBlockPos(), hit.isInsideBlock());
        }
        return out;
    }

    /** Blick-Abweichungen (Grad), gegen die ein Plan robust sein muss. */
    private static final float[][] ROBUST = {{0, 0}, {7, 0}, {-7, 0}, {0, 7}, {0, -7}};

    /**
     * Trifft der Blick des Plans vom JETZIGEN Auge aus noch genau die geplante Flaeche?
     * Nach dem Laufen rutscht der Spieler ein Stueck - dann zeigt derselbe Winkel auf
     * einen anderen Block, und der Server saehe einen Klick "daneben".
     */
    public static boolean stillValid(World world, ClientPlayerEntity player, PlacePlan plan) {
        Vec3d eye = player.getEyePos();
        Vec3d dir = Vec3d.fromPolar(plan.pitch(), plan.yaw());
        Vec3d end = eye.add(dir.multiply(reach(player) + 1.0));
        BlockHitResult hit = world.raycast(new net.minecraft.world.RaycastContext(eye, end,
            net.minecraft.world.RaycastContext.ShapeType.OUTLINE, net.minecraft.world.RaycastContext.FluidHandling.NONE, player));
        if (hit.getType() != HitResult.Type.BLOCK) {
            // Hilfsblock-Plan gegen eine noch leere Stelle: dann zaehlt nur, dass der Weg frei ist
            return false;
        }
        return hit.getBlockPos().equals(plan.neighbor()) && hit.getSide() == plan.face()
            && eye.squaredDistanceTo(hit.getPos()) <= reach(player) * reach(player);
    }

    // ------------------------------------------------------------------ Standplatz

    /** Augenhoehe aufrecht bzw. geduckt. Geduckt wird nur, wenn es noetig ist (siehe {@link #solve}). */
    public static final double STAND_EYE = 1.62;
    public static final double CROUCH_EYE = 1.27;
    /** So weit (von der Blockmitte) schiebt er sich geduckt an eine Kante: 0,2 ueber den Rand. */
    static final double EDGE_OFFSET = 0.7;


    /** Ein Standplatz: Block der Fuesse plus genaue Position (Mitte oder an der Kante). */
    public record Stand(BlockPos feet, Vec3d pos, boolean edge) {
        public Vec3d eye(double eyeHeight) {
            return pos.add(0, eyeHeight, 0);
        }
    }

    private static final int SPOT_RADIUS = 4;
    private static final int MAX_SPOTS = 160;
    static final int[][] EDGE_DIRS ={{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /**
     * Ein Standplatz, von dem aus {@code ok} fuer das Auge dort gilt - z.B. "Treppe
     * laesst sich legal richtig herum setzen". Erst Blockmitten (naechste zuerst), dann -
     * falls {@code edges} - Plaetze geduckt an einer Kante, von denen aus man unter sich
     * an die Seite des Blocks klicken kann (Bridgen). {@code null}, wenn es keinen gibt.
     */
    public static Stand findStandSpot(World world, ClientPlayerEntity player, BlockPos around, double reach,
                                      double eyeHeight, boolean edges, Predicate<Stand> ok) {
        List<Stand> l = findStandSpots(world, player, around, reach, eyeHeight, edges, ok, 1);
        return l.isEmpty() ? null : l.get(0);
    }

    /** Wie {@link #findStandSpot}, aber bis zu {@code max} passende Plaetze (naechste zuerst). */
    public static List<Stand> findStandSpots(World world, ClientPlayerEntity player, BlockPos around, double reach,
                                             double eyeHeight, boolean edges, Predicate<Stand> ok, int max) {
        List<Stand> found = new ArrayList<>();
        BlockPos feet = player.getBlockPos();
        List<BlockPos> spots = new ArrayList<>();
        for (int dx = -SPOT_RADIUS; dx <= SPOT_RADIUS; dx++) {
            for (int dz = -SPOT_RADIUS; dz <= SPOT_RADIUS; dz++) {
                for (int dy = -3; dy <= 2; dy++) {
                    BlockPos s = around.add(dx, dy, dz);
                    if (s.equals(around) || s.up().equals(around)) continue; // nicht im Zielblock stehen
                    if (!PathFinder.standable(world, s)) continue;
                    if (bodyHits(PathFinder.standPos(world, s), around)) continue; // tief in einer Mulde: Kopf im Ziel
                    if (PathFinder.standPos(world, s).add(0, eyeHeight, 0).squaredDistanceTo(Vec3d.ofCenter(around)) > (reach + 1.2) * (reach + 1.2)) continue;
                    spots.add(s);
                }
            }
        }
        spots.sort(Comparator.comparingDouble(s -> s.getSquaredDistance(feet)));
        List<Stand> candidates = new ArrayList<>();
        for (BlockPos s : spots) candidates.add(new Stand(s, PathFinder.standPos(world, s), false));
        if (edges) {
            for (BlockPos s : spots) {
                for (int[] d : EDGE_DIRS) {
                    if (!edgeFree(world, s, d, around)) continue;
                    Vec3d pos = PathFinder.standPos(world, s).add(d[0] * EDGE_OFFSET, 0, d[1] * EDGE_OFFSET);
                    candidates.add(new Stand(s, pos, true));
                }
            }
        }
        // Naechste zuerst - Kantenplaetze zaehlen dabei genauso (bei gleichem Abstand die Mitte zuerst),
        // sonst fuellen weit entfernte Mitten die Liste, bevor die Kante unter den eigenen Fuessen drankommt.
        if (max > 1) candidates.sort(Comparator.comparingDouble(st -> st.feet().getSquaredDistance(feet)));
        int checked = 0;
        for (Stand st : candidates) {
            if (++checked > MAX_SPOTS) break;
            if (ok.test(st)) {
                found.add(st);
                if (found.size() >= max) break;
            }
        }
        return found;
    }

    /**
     * Kann er sich von {@code s} aus in Richtung d an die Kante schieben? Der Koerper
     * ragt dann in die Nachbarspalte(n) - die muessen auf Fuss- und Kopfhoehe frei sein,
     * und er darf nicht im Zielblock stehen. Nur sinnvoll, wenn dort wirklich eine Kante
     * ist (kein Boden unter dem Nachbarfeld).
     */
    static boolean edgeFree(World world, BlockPos s, int[] d, BlockPos target) {
        if (!edgeColumnsFree(world, s, d, target)) return false;
        // Der Koerper muss an der Kante wirklich Platz haben (in Trichter/Kessel haelt ihn der Rand zurueck)
        double f = PathFinder.feetY(world, s);
        if (Double.isNaN(f)) return false;
        double cx = s.getX() + 0.5 + d[0] * EDGE_OFFSET, cz = s.getZ() + 0.5 + d[1] * EDGE_OFFSET;
        Box body = new Box(cx - 0.3, f, cz - 0.3, cx + 0.3, f + 1.8, cz + 0.3).contract(1.0E-7);
        return world.isSpaceEmpty(body) && !body.intersects(new Box(target));
    }

    /** Ragt der Spieler (aufrecht, Fuesse bei {@code feet}) in die Zelle {@code cell}? */
    static boolean bodyHits(Vec3d feet, BlockPos cell) {
        return new Box(feet.x - 0.3, feet.y, feet.z - 0.3, feet.x + 0.3, feet.y + 1.8, feet.z + 0.3).intersects(new Box(cell));
    }

    /** Die Nachbarspalten an der Kante: frei fuer Fuesse und Kopf, darunter eine Kante (kein Boden). */
    private static boolean edgeColumnsFree(World world, BlockPos s, int[] d, BlockPos target) {
        List<BlockPos> cols = new ArrayList<>();
        if (d[0] != 0) cols.add(s.add(d[0], 0, 0));
        if (d[1] != 0) cols.add(s.add(0, 0, d[1]));
        if (d[0] != 0 && d[1] != 0) cols.add(s.add(d[0], 0, d[1]));
        boolean overAir = false;
        for (BlockPos c : cols) {
            if (c.equals(target) || c.up().equals(target)) return false;
            if (world.getBlockState(c).blocksMovement() || world.getBlockState(c.up()).blocksMovement()) return false;
            if (world.getBlockState(c.down()).getCollisionShape(world, c.down()).isEmpty()) overAir = true;
        }
        return overAir;
    }

    /** Bis zu {@code max} Standplaetze (auch oben auf schon Gebautem), von denen aus der Zielblock geht. */
    public static List<Stand> findPlaceSpots(World world, ClientPlayerEntity player, TargetBlock target, double reach, int max) {
        return findStandSpots(world, player, target.pos(), reach, CROUCH_EYE, true,
            st -> solveAt(world, player, target, null, st.pos(), !st.edge(), reach).isPresent(), max);
    }

    /** Standplatz, von dem aus der Zielblock legal und richtig ausgerichtet gesetzt werden kann. */
    public static Stand findPlaceSpot(World world, ClientPlayerEntity player, TargetBlock target, double reach) {
        // In der Blockmitte gern aufrecht; an einer Kante nur geduckt.
        return findStandSpot(world, player, target.pos(), reach, CROUCH_EYE, true,
            st -> solveAt(world, player, target, null, st.pos(), !st.edge(), reach).isPresent());
    }

    /**
     * Nur das eigene Feld: an welche Kante (geduckt) muss er sich schieben, damit der Block geht? Oben auf
     * Saeule oder Steg darf er nicht weglaufen - {@link #findPlaceSpot} prueft mit max=1 aber erst alle Mitten
     * im Umkreis und liefert dann eine fremde Mitte statt der eigenen Kante (seitlich an die Saeule setzen
     * kam so nie zustande: "Saeule bringt nichts"). Liefert den Kantenplatz oder null.
     */
    public static Stand findEdgeHere(World world, ClientPlayerEntity player, TargetBlock target, double reach) {
        BlockPos feet = player.getBlockPos();
        if (!PathFinder.standable(world, feet)) return null;
        Vec3d center = PathFinder.standPos(world, feet);
        for (int[] d : EDGE_DIRS) {
            if (!edgeFree(world, feet, d, target.pos())) continue;
            Vec3d pos = center.add(d[0] * EDGE_OFFSET, 0, d[1] * EDGE_OFFSET);
            if (solveAt(world, player, target, null, pos, false, reach).isPresent()) return new Stand(feet, pos, true);
        }
        return null;
    }

    /** Standplatz, von dem aus der Block sichtbar ist (zum Abbauen/Oeffnen, aufrecht). */
    public static Stand findViewSpot(World world, ClientPlayerEntity player, BlockPos pos, double reach) {
        // Nie auf dem Block selbst stehen - beim Abbauen fiele er sonst herunter.
        return findStandSpot(world, player, pos, reach, STAND_EYE, false,
            st -> !st.feet().down().equals(pos) && !st.feet().equals(pos)
                && Sight.visibleHit(world, player, st.eye(STAND_EYE), pos, reach).isPresent());
    }

    /** Augenhoehe eines Spielers, der aufrecht mittig auf {@code feet} steht. */
    public static Vec3d eyeOf(BlockPos feet) {
        return new Vec3d(feet.getX() + 0.5, feet.getY() + 1.62, feet.getZ() + 0.5);
    }

    // ------------------------------------------------------------------ Zugang

    /**
     * Wie ein sonst unsetzbarer Block doch geht: diese fertigen Bloecke kurz weg ({@code remove}), diese
     * Naturbloecke als Mulde ausheben ({@code dig}, oben zuerst) - und genau von {@code stand} aus setzen.
     */
    public record Access(Set<BlockPos> remove, List<BlockPos> dig, Stand stand) {}

    /** Hoechstens so viele fertige Bloecke baut er fuer einen Zugang kurz ab. */
    private static final int MAX_ACCESS_REMOVE = 3;

    /** So weit lehnt er sich (von der Blockmitte) zum Ziel hin - ohne dass der Koerper ins Nachbarfeld ragt. */
    private static final double LEAN = 0.2;

    /**
     * Laesst sich {@code target} von keinem normalen Platz aus richtig ausgerichtet setzen? Dann die
     * guenstigste Abhilfe suchen:
     * <ul>
     *   <li>Hinlehnen: am Rand des eigenen Feldes, naeher am Ziel - fuer steile Blicke (Observer nach oben);</li>
     *   <li>Zugang: schon fertige Bloecke versperren jeden passenden Blick (Reihenfolge, z.B. ein Deckenknopf,
     *       der nach Norden zeigen soll, in einem Kanal, dessen Suedwand schon steht) - die kurz abbauen;</li>
     *   <li>Mulde: vom Boden aus ist das Auge zu hoch (Observer ganz unten, nach oben) - einen Naturblock
     *       ausheben und darin stehen.</li>
     * </ul>
     * {@code removable}: fertige Bloecke, die er dafuer abbauen und danach wieder setzen darf; {@code diggable}:
     * Naturbloecke fuer eine Mulde; {@code reachable}: Standzellen, die er zu Fuss erreicht (bevorzugt).
     * Leer, wenn es schon von einem normalen Platz aus geht oder nichts hilft.
     */
    public static Optional<Access> accessPlan(World world, ClientPlayerEntity player, TargetBlock target,
                                              Predicate<BlockPos> removable, Predicate<BlockPos> diggable,
                                              Predicate<BlockPos> reachable, Predicate<BlockPos> leavable, double reach) {
        BlockPos t = target.pos();
        Set<BlockPos> ghost = new java.util.HashSet<>();
        for (BlockPos p : BlockPos.iterate(t.add(-2, -2, -2), t.add(2, 2, 2))) {
            if (p.equals(t)) continue;
            BlockState s = world.getBlockState(p);
            if (s.isAir() || s.getOutlineShape(world, p).isEmpty()) continue;
            if (removable.test(p)) ghost.add(p.toImmutable());
        }
        // Standplaetze: normal, sowie Mulden (Naturblock mit Boden darunter und Luft darueber)
        record Cand(BlockPos feet, Vec3d pos, BlockPos pit, boolean lean) {}
        List<Cand> cands = new ArrayList<>();
        Vec3d tc = Vec3d.ofCenter(t);
        double far = (reach + 1.5) * (reach + 1.5);
        for (int dx = -SPOT_RADIUS; dx <= SPOT_RADIUS; dx++) {
            for (int dz = -SPOT_RADIUS; dz <= SPOT_RADIUS; dz++) {
                for (int dy = -3; dy <= 2; dy++) {
                    BlockPos c = t.add(dx, dy, dz);
                    if (c.equals(t) || c.up().equals(t)) continue;
                    Vec3d base;
                    BlockPos pit = null;
                    if (PathFinder.standable(world, c)) {
                        if (ghost.contains(c.down())) continue; // stuende auf einem Block, der weg soll
                        base = PathFinder.standPos(world, c);
                    } else if (diggable.test(c) && free(world, c.up()) && free(world, c.up(2)) && !c.up(2).equals(t)
                        && world.getBlockState(c.down()).isSideSolidFullSquare(world, c.down(), Direction.UP)
                        && !ghost.contains(c.down())) {
                        base = new Vec3d(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
                        pit = c.toImmutable();
                    } else continue;
                    if (base.add(0, CROUCH_EYE, 0).squaredDistanceTo(tc) > far) continue;
                    cands.add(new Cand(c.toImmutable(), base, pit, false));
                    // Hinlehnen: Richtung Ziel, soweit das Feld daneben dort frei ist (nur dann ginge er hin)
                    double lx = Integer.signum(t.getX() - c.getX()) * LEAN, lz = Integer.signum(t.getZ() - c.getZ()) * LEAN;
                    if (lx != 0 || lz != 0) cands.add(new Cand(c.toImmutable(), base.add(lx, 0, lz), pit, true));
                }
            }
        }
        BlockPos feet0 = player.getBlockPos();
        cands.sort(Comparator.comparingDouble(c -> c.feet().getSquaredDistance(feet0)));
        Access best = null;
        double bestScore = Double.MAX_VALUE;
        Set<BlockPos> saved = Sight.ghost;
        try {
            int checked = 0;
            for (Cand c : cands) {
                if (++checked > 3 * MAX_SPOTS) break;
                Set<BlockPos> g = new java.util.HashSet<>(ghost);
                if (c.pit() != null) g.add(c.pit());
                Sight.ghost = g;
                for (int pass = 0; pass < 2; pass++) {
                    boolean sneak = pass == 1;
                    if (!sneak && c.lean()) continue; // am Rand nur geduckt (wie an einer Kante)
                    Vec3d eye = c.pos().add(0, sneak ? CROUCH_EYE : STAND_EYE, 0);
                    Optional<PlacePlan> p = solveFrom(world, player, target, null, eye, reach, sneak);
                    if (p.isEmpty()) continue;
                    // Von dort muss er wieder herunterkommen (sonst sitzt er nach dem Hinlehnen oben fest)
                    if (!leavable.test(c.pit() != null ? c.feet().up() : c.feet())) break;
                    Set<BlockPos> cross = Sight.ghostsCrossed(world, player, eye, p.get().hit(), p.get().face());
                    cross.remove(p.get().neighbor());
                    if (c.pit() != null) cross.remove(c.pit());
                    // Zu Fuss erreichbar zaehlt viel: sonst kaeme er weder zum Abbauen noch zum Setzen hin.
                    boolean walkable = reachable.test(c.pit() != null ? c.feet().up() : c.feet());
                    // Geht von einem normalen, erreichbaren Platz aus ohne alles: dann ist es kein Fall fuer diese Hilfe
                    // (ein Platz, an den er nicht herankommt, zaehlt nicht - dann lieber Rueckbau mit erreichbarem Platz).
                    if (cross.isEmpty() && c.pit() == null && !c.lean() && walkable) {
                        // Geht von einem erreichbaren Platz aus ohne alles - nur hat ihn die normale Platzsuche nicht
                        // gefunden (sonst stuende der Block). Dann genau diesen Platz mitgeben.
                        return Optional.of(new Access(Set.of(), List.of(), new Stand(c.feet(), c.pos(), true)));
                    }
                    if (cross.size() > MAX_ACCESS_REMOVE) break; // so viel Rueckbau lohnt nicht
                    double score = cross.size() * 2 + (c.pit() != null ? 3 : 0) + (c.lean() ? 0.5 : 0)
                        + (walkable ? 0 : 10) + Math.sqrt(c.feet().getSquaredDistance(feet0)) * 0.05;
                    if (score < bestScore) {
                        bestScore = score;
                        best = new Access(cross, c.pit() == null ? List.of() : List.of(c.pit()), new Stand(c.feet(), c.pos(), true));
                    }
                    break;
                }
            }
        } finally {
            Sight.ghost = saved;
        }
        return Optional.ofNullable(best);
    }

    /** Frei fuer den Koerper (Luft, Gras ...)? */
    private static boolean free(World world, BlockPos p) {
        return world.getBlockState(p).getCollisionShape(world, p).isEmpty() && world.getFluidState(p).isEmpty();
    }

    // ------------------------------------------------------------------ Hilfsbloecke

    /** Wo der Hilfsblock hin soll und wie er gesetzt wird. */
    public record HelperPlan(BlockPos pos, PlacePlan place) {}

    /**
     * Sucht fuer einen Zielblock, der sich mangels passendem Nachbarn nicht richtig
     * ausgerichtet setzen laesst (z.B. einzelner liegender Stamm, obere Stufe), eine
     * Nachbarstelle fuer einen Hilfsblock: frei, nicht Teil der Schematic, nicht im
     * Spieler, selbst legal anklickbar - und dagegen geklickt entstuende der Soll-Zustand.
     */
    public static Optional<HelperPlan> findHelper(World world, ClientPlayerEntity player, TargetBlock target,
                                                  Predicate<BlockPos> schematicWants, Item helperItem, double reach) {
        return findHelperAt(world, player, target, schematicWants, helperItem, reach,
            player.getEntityPos(), canStand(world, player));
    }

    /**
     * Wie oben, aber fuer einen Spieler mit den Fuessen bei {@code feet} (fuer die
     * Standplatz-Suche). Auch hier: aufrecht, wenn es geht, sonst geduckt.
     */
    public static Optional<HelperPlan> findHelperAt(World world, ClientPlayerEntity player, TargetBlock target,
                                                    Predicate<BlockPos> schematicWants, Item helperItem, double reach,
                                                    Vec3d feet, boolean mayStand) {
        if (!(helperItem instanceof BlockItem bi)) return Optional.empty();
        Box body = new Box(feet.x - 0.3, feet.y, feet.z - 0.3, feet.x + 0.3, feet.y + 1.8, feet.z + 0.3);
        Block helperBlock = bi.getBlock();
        for (Direction d : Direction.values()) {
            BlockPos n = target.pos().offset(d);
            BlockState ns = world.getBlockState(n);
            if (!ns.isAir() && !ns.isReplaceable()) continue;
            if (!ns.getFluidState().isEmpty()) continue;
            if (schematicWants.test(n)) continue;
            if (player.getBoundingBox().intersects(new Box(n)) || body.intersects(new Box(n))) continue;
            if (solveAt(world, player, target, n, feet, mayStand, reach).isEmpty()) continue;
            for (int pass = mayStand ? 0 : 1; pass < 2; pass++) {
                boolean sneak = pass == 1;
                Vec3d eye = feet.add(0, sneak ? CROUCH_EYE : STAND_EYE, 0);
                Optional<PlacePlan> place = search(world, player, helperItem, n, null, target.pos(), eye, reach,
                    placed -> placed.isOf(helperBlock), SpecialBlocks.Post.NONE, sneak, null);
                if (place.isPresent()) return Optional.of(new HelperPlan(n, place.get()));
            }
        }
        // Kette: der passende Hilfsblock schwebte selbst (z.B. obere Falltuer in der Luft - der Block, an den
        // man klicken muesste, haette keinen Halt). Dann zuerst einen zweiten Hilfsblock, an den der erste
        // kommt (Boden -> Hilfsblock -> daran das Ziel). Ist der gesetzt, ist der erste ein ganz normaler Fall.
        for (Direction d : Direction.values()) {
            BlockPos n = target.pos().offset(d);
            if (!helperCellFree(world, player, body, schematicWants, n)) continue;
            if (solveAt(world, player, target, n, feet, mayStand, reach).isEmpty()) continue;
            for (Direction e : Direction.values()) {
                BlockPos m = n.offset(e);
                if (m.equals(target.pos()) || !helperCellFree(world, player, body, schematicWants, m)) continue;
                for (int pass = mayStand ? 0 : 1; pass < 2; pass++) {
                    boolean sneak = pass == 1;
                    Vec3d eye = feet.add(0, sneak ? CROUCH_EYE : STAND_EYE, 0);
                    Optional<PlacePlan> first = search(world, player, helperItem, m, null, target.pos(), eye, reach,
                        placed -> placed.isOf(helperBlock), SpecialBlocks.Post.NONE, sneak, null);
                    if (first.isEmpty()) continue;
                    Optional<PlacePlan> second = search(world, player, helperItem, n, m, target.pos(), eye, reach,
                        placed -> placed.isOf(helperBlock), SpecialBlocks.Post.NONE, sneak, null);
                    if (second.isPresent()) return Optional.of(new HelperPlan(m, first.get()));
                }
            }
        }
        return Optional.empty();
    }

    /** Darf in {@code n} ein Hilfsblock hin: frei, kein Wasser, nicht Teil der Schematic, nicht im Spieler? */
    private static boolean helperCellFree(World world, ClientPlayerEntity player, Box body, Predicate<BlockPos> schematicWants, BlockPos n) {
        BlockState ns = world.getBlockState(n);
        if (!ns.isAir() && !ns.isReplaceable()) return false;
        if (!ns.getFluidState().isEmpty() || schematicWants.test(n)) return false;
        return !player.getBoundingBox().intersects(new Box(n)) && !body.intersects(new Box(n));
    }

    // ------------------------------------------------------------------ Helfer

    private static boolean accepts(BlockState placed, BlockState target, SpecialBlocks.Post post) {
        if (post == SpecialBlocks.Post.HOE || post == SpecialBlocks.Post.SHOVEL) {
            return placed.isOf(Blocks.DIRT); // Grundblock fuer Farmland/Trampelpfad
        }
        if (post == SpecialBlocks.Post.FILL) return placed.isOf(Blocks.CAULDRON);
        if (post == SpecialBlocks.Post.POT) return placed.isOf(Blocks.FLOWER_POT);
        return WorldScanner.matches(placed, target, true);
    }

    /** Blickwinkel (yaw, pitch), um von {@code from} auf {@code to} zu schauen. */
    public static float[] lookAt(Vec3d from, Vec3d to) {
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) MathHelper.wrapDegrees(Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) MathHelper.wrapDegrees(-Math.toDegrees(Math.atan2(dy, dist)));
        return new float[] {yaw, pitch};
    }
}

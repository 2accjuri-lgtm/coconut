package coconut.builder.restock;

import net.minecraft.block.BlockState;
import net.minecraft.block.BlockWithEntity;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.FluidBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.fluid.FluidState;
import net.minecraft.fluid.Fluids;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import coconut.builder.build.Aim;
import coconut.builder.build.PlacementEngine;
import coconut.builder.build.PlacementSolver;
import coconut.builder.build.Sight;
import coconut.builder.path.LocalPather;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Leere Eimer mit Wasser fuellen - wie ein Spieler: zur naechsten Wasserquelle laufen,
 * auf die Oberflaeche schauen, Eimer benutzen. Bevorzugt endlose Quellen (mindestens zwei
 * Quellbloecke daneben), damit kein See leer geschoepft wird. Nie aus der Schematic selbst
 * und nie aus Bloecken mit Wasser darin (Laub, Stufen ...), das wuerde den Bau kaputt machen.
 *
 * <p>Gibt es in der Naehe kein Wasser, kann er mit zwei vollen Eimern selbst eine endlose
 * Quelle bauen: drei Bloecke nebeneinander aus dem Boden graben und in die beiden aeusseren
 * Wasser giessen - der mittlere wird zur Quelle, aus der man beliebig oft schoepfen kann.
 */
public final class WaterRefill {
    private enum Phase { IDLE, WALK, AIM, FILL, WAIT_SOURCE, DIG, POUR }

    private static final int SEARCH_RADIUS = 32;
    private static final int SEARCH_HEIGHT = 12;
    private static final int AIM_TIMEOUT = 40;
    private static final int FILL_WAIT = 12;
    private static final int SOURCE_WAIT = 30;
    private static final int BREAK_TIMEOUT = 300;
    private static final int SPRING_RADIUS = 10;

    private Phase phase = Phase.IDLE;
    private final LocalPather walker = new LocalPather();
    private final Set<BlockPos> badSources = new HashSet<>();
    /** Wo das Auffuellen begann - dorthin muss er vom Wasser aus zurueckkommen (keine Einbahn-Wege). */
    private BlockPos home;
    private final List<BlockPos> sources = new ArrayList<>();
    private Predicate<BlockPos> forbidden = p -> false;
    private BlockPos source;
    private int wait;
    private int aimIndex;
    private int filled;
    private int emptyBefore;
    private String info = "";
    private boolean failed;
    /** Nur einen Eimer schoepfen (verschuettetes Wasser wieder aufnehmen). */
    private boolean single;

    // Quelle bauen
    private final List<BlockPos> springDig = new ArrayList<>();
    private final List<BlockPos> springPour = new ArrayList<>();
    private BlockPos springMiddle;
    private boolean breakStarted;

    public boolean isActive() { return phase != Phase.IDLE; }
    public String info() { return info; }
    /** Hat die letzte Tour kein Wasser bekommen? */
    public boolean failed() { return failed; }

    public void stop() {
        phase = Phase.IDLE;
        walker.stop();
        Aim.clear();
        PlacementEngine.releaseAttack();
    }

    // ------------------------------------------------------------------ Start

    /**
     * Auffuellen starten, falls leere Eimer da sind und es eine erreichbare Quelle gibt.
     * {@code forbidden}: Positionen der Schematic (nie daraus schoepfen oder dort graben).
     */
    public boolean start(ClientWorld world, ClientPlayerEntity player, Predicate<BlockPos> forbidden) {
        if (count(player, Items.BUCKET) == 0) return false;
        this.forbidden = forbidden;
        failed = false;
        single = false;
        filled = 0;
        home = LocalPather.startNode(world, player);
        sources.clear();
        sources.addAll(findSources(world, player));
        if (sources.isEmpty()) return false;
        return nextSource(world, player);
    }

    /**
     * Mit zwei vollen Eimern eine endlose Quelle bauen (drei Bloecke Boden ausheben, aussen
     * Wasser hinein). false, wenn es dafuer keinen passenden Platz gibt.
     */
    public boolean startSpring(ClientWorld world, ClientPlayerEntity player, Predicate<BlockPos> forbidden) {
        if (count(player, Items.WATER_BUCKET) < 2) return false;
        this.forbidden = forbidden;
        failed = false;
        single = false;
        List<BlockPos> row = findSpringSpot(world, player);
        if (row == null) return false;
        springDig.clear();
        springDig.addAll(row);
        springPour.clear();
        springPour.add(row.get(0));
        springPour.add(row.get(2));
        springMiddle = row.get(1);
        phase = Phase.DIG;
        breakStarted = false;
        wait = 0;
        info = "Baut eine Wasserquelle bei " + springMiddle.toShortString();
        coconut.builder.BuilderCore.LOG.info("[Builder] Kein Wasser in der Naehe - baut eine endlose Quelle bei {}", springMiddle.toShortString());
        return true;
    }

    /** Eine versehentlich gesetzte Wasserquelle mit einem leeren Eimer wieder aufnehmen. */
    public boolean startScoop(ClientWorld world, ClientPlayerEntity player, BlockPos src) {
        if (count(player, Items.BUCKET) == 0 || !(isSource(world, src) || waterlogged(world, src))) return false;
        forbidden = p -> false;
        failed = false;
        single = true;
        filled = 0;
        home = LocalPather.startNode(world, player);
        sources.clear();
        sources.add(src);
        badSources.remove(src);
        return nextSource(world, player);
    }

    /** Gibt es in Reichweite der Suche eine nutzbare Wasserquelle? */
    public boolean hasSourceNearby(ClientWorld world, ClientPlayerEntity player, Predicate<BlockPos> forbidden) {
        this.forbidden = forbidden;
        return !findSources(world, player).isEmpty();
    }

    // ------------------------------------------------------------------ Tick

    public void tick(ClientWorld world, ClientPlayerEntity player, double reach) {
        switch (phase) {
            case IDLE -> {}
            case WALK -> walk(world, player, reach);
            case AIM -> aim(world, player, reach);
            case FILL -> fill(world, player);
            case WAIT_SOURCE -> waitSource(world, player);
            case DIG -> dig(world, player, reach);
            case POUR -> pour(world, player, reach);
        }
    }

    private void walk(ClientWorld world, ClientPlayerEntity player, double reach) {
        if (!scoopable(world, source)) { badSources.add(source); nextSource(world, player); return; }
        if (inReach(player, source, reach - 0.5)) {
            walker.stop();
            phase = Phase.AIM;
            wait = 0;
            aimIndex = 0;
            return;
        }
        if (walker.isFailed()) { badSources.add(source); walker.stop(); nextSource(world, player); return; }
        if (!walker.isActive()) {
            BlockPos from = LocalPather.startNode(world, player);
            coconut.builder.path.PathFinder.Path p = coconut.builder.path.PathFinder.findToward(world, from, source, reach - 0.5);
            if (p == null) { badSources.add(source); nextSource(world, player); return; }
            // Keine Einbahn-Wege: hinunter geht es per Fallen leicht, hinauf aber vielleicht nicht mehr -
            // dann saesse er am Wasser fest. Der Rueckweg zum Ausgangspunkt muss moeglich sein.
            BlockPos end = p.nodes().isEmpty() ? from : p.nodes().get(p.nodes().size() - 1);
            if (home != null && !end.equals(home) && coconut.builder.path.PathFinder.findTo(world, end, home) == null) {
                badSources.add(source);
                nextSource(world, player);
                return;
            }
            walker.follow(player, p.nodes(), null);
            if (walker.isFailed()) { badSources.add(source); walker.stop(); nextSource(world, player); return; }
        }
        walker.step(player);
        info = "Läuft zum Wasser bei " + source.toShortString();
    }

    private static final double[][] AIM_POINTS = {{0.5, 0.5}, {0.3, 0.3}, {0.7, 0.7}, {0.3, 0.7}, {0.7, 0.3}};

    private void aim(ClientWorld world, ClientPlayerEntity player, double reach) {
        if (!scoopable(world, source)) { phase = Phase.WAIT_SOURCE; wait = 0; return; }
        double[] a = AIM_POINTS[aimIndex % AIM_POINTS.length];
        Vec3d point = new Vec3d(source.getX() + a[0], source.getY() + 0.85, source.getZ() + a[1]);
        float[] look = PlacementSolver.lookAt(player.getEyePos(), point);
        Aim.set(look[0], look[1]);
        if (!PlacementEngine.prepareHeld(Items.BUCKET)) { info = "Nimmt einen leeren Eimer in die Hand"; return; }
        if (!Aim.settled()) {
            if (++wait > AIM_TIMEOUT) { badSources.add(source); nextSource(world, player); }
            return;
        }
        // Trifft der Blick genau diese Quelle als Erstes? Wie der Server beim leeren Eimer: nur
        // Quellen zaehlen (fliessendes Wasser, in dem er selbst steht, faengt den Strahl nicht ab).
        Vec3d eye = player.getEyePos();
        HitResult h = world.raycast(new net.minecraft.world.RaycastContext(eye, eye.add(player.getRotationVec(1f).multiply(reach)),
            net.minecraft.world.RaycastContext.ShapeType.OUTLINE, net.minecraft.world.RaycastContext.FluidHandling.SOURCE_ONLY, player));
        if (!(h instanceof BlockHitResult b) || h.getType() != HitResult.Type.BLOCK || !b.getBlockPos().equals(source)) {
            if (++aimIndex >= AIM_POINTS.length * 2) { badSources.add(source); nextSource(world, player); }
            return;
        }
        emptyBefore = count(player, Items.BUCKET);
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.interactionManager == null) return;
        var r = mc.interactionManager.interactItem(player, Hand.MAIN_HAND);
        if (r.isAccepted()) player.swingHand(Hand.MAIN_HAND);
        phase = Phase.FILL;
        wait = 0;
        info = "Füllt einen Eimer bei " + source.toShortString();
    }

    private void fill(ClientWorld world, ClientPlayerEntity player) {
        if (count(player, Items.BUCKET) < emptyBefore) {
            filled++;
            if (single) { finish("Verschüttetes Wasser wieder aufgenommen"); return; }
            if (count(player, Items.BUCKET) == 0) { finish("Eimer gefüllt (" + filled + ")"); return; }
            phase = Phase.WAIT_SOURCE; // naechster Eimer - endlose Quelle fuellt sich gleich wieder
            wait = 0;
            return;
        }
        if (++wait > FILL_WAIT) { // Server hat nicht gefuellt -> anders zielen
            aimIndex++;
            phase = Phase.AIM;
            wait = 0;
        }
    }

    private void waitSource(ClientWorld world, ClientPlayerEntity player) {
        if (scoopable(world, source)) { phase = Phase.AIM; wait = 0; aimIndex = 0; return; }
        if (++wait > SOURCE_WAIT) nextSource(world, player); // nicht endlos -> naechste Quelle
    }

    // ------------------------------------------------------------------ Quelle bauen

    private void dig(ClientWorld world, ClientPlayerEntity player, double reach) {
        if (springDig.isEmpty()) { PlacementEngine.releaseAttack(); phase = Phase.POUR; wait = 0; return; }
        BlockPos p = springDig.get(0);
        BlockState s = world.getBlockState(p);
        if (s.isAir() || s.isReplaceable()) {
            springDig.remove(0);
            PlacementEngine.releaseAttack();
            breakStarted = false;
            wait = 0;
            return;
        }
        if (walker.isActive()) { walker.step(player); return; }
        Optional<BlockHitResult> vis = Sight.visibleHit(world, player, player.getEyePos(), p, reach);
        if (vis.isEmpty() || standsOn(player, p)) {
            PlacementSolver.Stand spot = PlacementSolver.findViewSpot(world, player, p, reach);
            if (spot == null || ++wait > 3) { fail("Kommt nicht an die Stelle für die Wasserquelle"); return; }
            walker.startTo(world, player, spot.feet());
            if (walker.isFailed()) { walker.stop(); fail("Kein Weg zur Stelle für die Wasserquelle"); }
            return;
        }
        float[] look = PlacementSolver.lookAt(player.getEyePos(), vis.get().getPos());
        Aim.set(look[0], look[1]);
        if (!breakStarted && !PlacementEngine.prepareBestTool(s)) { PlacementEngine.releaseAttack(); return; }
        boolean aimed = Aim.settled();
        PlacementEngine.breakTick(p, vis.get().getSide(), aimed);
        if (aimed) breakStarted = true;
        if (++wait > BREAK_TIMEOUT) fail("Boden für die Wasserquelle geht nicht ab");
        info = "Gräbt für eine Wasserquelle (noch " + springDig.size() + ")";
    }

    private void pour(ClientWorld world, ClientPlayerEntity player, double reach) {
        // Mitte ist schon Quelle? Dann daraus schoepfen.
        if (springPour.isEmpty() || isSource(world, springMiddle)) {
            if (++wait < 6 && !isSource(world, springMiddle)) return; // Wasser fliesst noch
            if (!isSource(world, springMiddle)) { fail("Die Wasserquelle hat nicht geklappt"); return; }
            sources.clear();
            sources.add(springMiddle);
            if (count(player, Items.BUCKET) == 0) { finish("Wasserquelle gebaut"); return; }
            nextSource(world, player);
            return;
        }
        BlockPos p = springPour.get(0);
        if (isSource(world, p)) { springPour.remove(0); wait = 0; return; }
        if (walker.isActive()) { walker.step(player); return; }
        // Auf den Boden des Lochs zielen - der Eimer giesst dann genau hinein.
        BlockPos floor = p.down();
        Vec3d point = new Vec3d(p.getX() + 0.5, p.getY() + 0.02, p.getZ() + 0.5);
        if (player.getEyePos().squaredDistanceTo(point) > (reach - 0.3) * (reach - 0.3)) {
            PlacementSolver.Stand spot = PlacementSolver.findViewSpot(world, player, floor, reach);
            if (spot == null || ++wait > 3) { fail("Kommt nicht an die Wasserquelle"); return; }
            walker.startTo(world, player, spot.feet());
            if (walker.isFailed()) { walker.stop(); fail("Kein Weg zur Wasserquelle"); }
            return;
        }
        float[] look = PlacementSolver.lookAt(player.getEyePos(), point);
        Aim.set(look[0], look[1]);
        if (!PlacementEngine.prepareHeld(Items.WATER_BUCKET)) return;
        if (!Aim.settled()) return;
        HitResult h = player.raycast(reach, 1f, false);
        if (!(h instanceof BlockHitResult b) || h.getType() != HitResult.Type.BLOCK || !b.getBlockPos().equals(floor)
            || b.getSide() != Direction.UP) {
            if (++wait > AIM_TIMEOUT) fail("Kann nicht in das Loch zielen");
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.interactionManager == null) return;
        var r = mc.interactionManager.interactItem(player, Hand.MAIN_HAND);
        if (r.isAccepted()) player.swingHand(Hand.MAIN_HAND);
        wait = 0;
        info = "Gießt Wasser in die Quelle";
    }

    /**
     * Drei Bloecke nebeneinander im Boden (auf Fusshoehe -1), natuerlich (Erde, Stein, Sand ...),
     * mit festen Bloecken darunter und ringsum, freiem Raum darueber - und nicht Teil der Schematic.
     */
    private List<BlockPos> findSpringSpot(ClientWorld world, ClientPlayerEntity player) {
        BlockPos feet = player.getBlockPos();
        List<List<BlockPos>> found = new ArrayList<>();
        for (int dy = -1; dy >= -3; dy--) {
            for (int dx = -SPRING_RADIUS; dx <= SPRING_RADIUS; dx++) {
                for (int dz = -SPRING_RADIUS; dz <= SPRING_RADIUS; dz++) {
                    BlockPos a = feet.add(dx, dy, dz);
                    for (Direction d : new Direction[] {Direction.EAST, Direction.SOUTH}) {
                        List<BlockPos> row = List.of(a, a.offset(d), a.offset(d, 2));
                        if (springOk(world, player, row, d)) found.add(row);
                    }
                }
            }
            if (!found.isEmpty()) break;
        }
        found.sort(java.util.Comparator.comparingDouble(r -> r.get(1).getSquaredDistance(feet)));
        return found.isEmpty() ? null : found.get(0);
    }

    private boolean springOk(ClientWorld world, ClientPlayerEntity player, List<BlockPos> row, Direction d) {
        BlockPos under = player.getBlockPos().down();
        for (BlockPos p : row) {
            if (p.equals(under) || forbidden.test(p) || !world.isPosLoaded(p)) return false;
            if (!diggable(world, p)) return false;
            if (!solidFull(world, p.down())) return false;
            BlockState above = world.getBlockState(p.up());
            if (!above.isAir() || forbidden.test(p.up())) return false;
            // Seitenwaende (quer zur Reihe)
            Direction side = d.rotateYClockwise();
            if (!solidFull(world, p.offset(side)) || !solidFull(world, p.offset(side.getOpposite()))) return false;
        }
        // Stirnseiten
        return solidFull(world, row.get(0).offset(d.getOpposite())) && solidFull(world, row.get(2).offset(d));
    }

    private static boolean diggable(ClientWorld world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        if (s.isAir() || s.getBlock() instanceof BlockWithEntity || s.getBlock() instanceof FallingBlock) return false;
        if (!s.getFluidState().isEmpty()) return false;
        float h = s.getHardness(world, p);
        if (h < 0 || h > 2.0f) return false;
        return s.isOf(Blocks.DIRT) || s.isOf(Blocks.GRASS_BLOCK) || s.isOf(Blocks.COARSE_DIRT) || s.isOf(Blocks.STONE)
            || s.isOf(Blocks.DEEPSLATE) || s.isOf(Blocks.ANDESITE) || s.isOf(Blocks.DIORITE) || s.isOf(Blocks.GRANITE)
            || s.isOf(Blocks.TUFF) || s.isOf(Blocks.NETHERRACK) || s.isOf(Blocks.COBBLESTONE) || s.isOf(Blocks.PODZOL)
            || s.isOf(Blocks.MYCELIUM) || s.isOf(Blocks.ROOTED_DIRT) || s.isOf(Blocks.MUD) || s.isOf(Blocks.CLAY)
            || s.isOf(Blocks.TERRACOTTA) || s.isOf(Blocks.SANDSTONE) || s.isOf(Blocks.END_STONE);
    }

    private static boolean solidFull(ClientWorld world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        return s.isFullCube(world, p) && s.getFluidState().isEmpty();
    }

    // ------------------------------------------------------------------ Hilfen

    /** Nutzbare Quellen (endlose zuerst, dann naechste) - nie Schematic, nie Wasser in Bloecken. */
    private List<BlockPos> findSources(ClientWorld world, ClientPlayerEntity player) {
        BlockPos c = player.getBlockPos();
        List<BlockPos> out = new ArrayList<>();
        // Nur Quellen, an die man zu Fuss wirklich herankommt (nicht Wasser in einer Hoehle unter dem
        // Boden) - sortiert nach echtem Laufweg statt Luftlinie.
        coconut.builder.path.PathFinder.Flood fl = coconut.builder.path.PathFinder.flood(world, LocalPather.startNode(world, player), FLOOD_COST, FLOOD_NODES);
        java.util.Map<BlockPos, Double> walk = new java.util.HashMap<>();
        java.util.Map<BlockPos, Boolean> back = new java.util.HashMap<>();
        returnChecks = 0;
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                for (int dy = -SEARCH_HEIGHT; dy <= SEARCH_HEIGHT; dy++) {
                    m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    if (!isSource(world, m)) continue;
                    BlockPos p = m.toImmutable();
                    if (badSources.contains(p) || forbidden.test(p)) continue;
                    // Von oben erreichbar? (sonst kann man nicht hineinschauen)
                    if (!world.getBlockState(p.up()).getCollisionShape(world, p.up()).isEmpty()) continue;
                    // Kommt man zu Fuss in Reichweite? Sonst zaehlt sie nicht - dann ist eine eigene Quelle
                    // besser als vergeblich hinzulaufen.
                    double cost = walkCost(world, fl, p, back);
                    if (cost == Double.POSITIVE_INFINITY) continue;
                    walk.put(p, cost);
                    out.add(p);
                }
            }
        }
        out.sort(java.util.Comparator.<BlockPos>comparingInt(p -> infinite(world, p) ? 0 : 1)
            .thenComparingDouble(walk::get));
        return out.size() > 16 ? new ArrayList<>(out.subList(0, 16)) : out;
    }

    /** So weit (Laufkosten) sucht er Wasser, und so viele Felder hoechstens. */
    private static final double FLOOD_COST = 90;
    private static final int FLOOD_NODES = 12000;

    /**
     * Laufkosten bis zu einem Standfeld, von dem aus man die Quelle (Oberseite) erreicht - oder
     * unendlich. Fuehrt der Weg dorthin irgendwo mehr als einen Block hinunter (in eine Hoehle, eine
     * Grube), muss es auch zurueckgehen ({@code back} merkt sich das je Feld).
     */
    private double walkCost(ClientWorld world, coconut.builder.path.PathFinder.Flood fl, BlockPos src, java.util.Map<BlockPos, Boolean> back) {
        Vec3d top = new Vec3d(src.getX() + 0.5, src.getY() + 0.9, src.getZ() + 0.5);
        List<BlockPos> cells = new ArrayList<>();
        for (BlockPos s : fl.reachedIn(src.getX() - 3, src.getY(), src.getZ() - 3, src.getX() + 3, src.getY() + 3, src.getZ() + 3)) {
            double feet = fl.feet(s);
            if (Double.isNaN(feet)) continue;
            Vec3d eye = new Vec3d(s.getX() + 0.5, feet + 1.62, s.getZ() + 0.5);
            if (eye.squaredDistanceTo(top) <= 4.2 * 4.2) cells.add(s);
        }
        cells.sort(java.util.Comparator.comparingDouble(fl::cost));
        for (BlockPos s : cells) {
            if (back.computeIfAbsent(s, k -> returnable(world, fl, k))) return fl.cost(s);
        }
        return Double.POSITIVE_INFINITY;
    }

    /** Rueckweg-Suchen je Quellensuche hoechstens (jede ist eine eigene Wegsuche - kein Lag). */
    private static final int MAX_RETURN_CHECKS = 24;
    private int returnChecks;

    /** Kommt man von {@code s} wieder zum Start der Flutung zurueck? (Nur geprueft, wenn der Weg hinabspringt.) */
    private boolean returnable(ClientWorld world, coconut.builder.path.PathFinder.Flood fl, BlockPos s) {
        List<BlockPos> path = fl.path(s);
        if (path == null) return false;
        int y = fl.start().getY();
        boolean drop = false;
        for (BlockPos p : path) {
            if (p.getY() < y - 1) { drop = true; break; }
            y = p.getY();
        }
        if (!drop) return true;
        if (++returnChecks > MAX_RETURN_CHECKS) return false;
        return coconut.builder.path.PathFinder.findTo(world, s, fl.start()) != null;
    }

    /**
     * Hier Wasser schoepfen? Eine echte Quelle - und beim Wiederaufnehmen ausgelaufenen Wassers
     * ({@code single}) auch ein durchnaesster Block (der Eimer leert ihn, der Block bleibt).
     */
    private boolean scoopable(ClientWorld world, BlockPos p) {
        return isSource(world, p) || single && waterlogged(world, p);
    }

    private static boolean waterlogged(ClientWorld world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        return s.contains(net.minecraft.state.property.Properties.WATERLOGGED) && s.get(net.minecraft.state.property.Properties.WATERLOGGED);
    }

    /** Wasser-Quellblock (echtes Wasser, kein Laub/keine Stufe mit Wasser darin)? */
    private static boolean isSource(ClientWorld world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        if (!(s.getBlock() instanceof FluidBlock) || !s.isOf(Blocks.WATER)) return false;
        FluidState f = s.getFluidState();
        return f.isStill() && f.getFluid() == Fluids.WATER;
    }

    /** Endlos: mindestens zwei waagerechte Quell-Nachbarn und Halt darunter - fuellt sich selbst nach. */
    private static boolean infinite(ClientWorld world, BlockPos p) {
        int n = 0;
        for (Direction d : Direction.Type.HORIZONTAL) if (isSource(world, p.offset(d))) n++;
        BlockState below = world.getBlockState(p.down());
        return n >= 2 && (below.isSolidBlock(world, p.down()) || isSource(world, p.down()));
    }

    private boolean nextSource(ClientWorld world, ClientPlayerEntity player) {
        while (!sources.isEmpty()) {
            source = sources.remove(0);
            if (badSources.contains(source) || !scoopable(world, source)) continue;
            phase = Phase.WALK;
            wait = 0;
            aimIndex = 0;
            walker.stop();
            info = "Läuft zum Wasser bei " + source.toShortString();
            return true;
        }
        if (filled > 0) finish("Eimer gefüllt (" + filled + ")");
        else fail("Keine erreichbare Wasserquelle");
        return false;
    }

    private void finish(String msg) {
        phase = Phase.IDLE;
        walker.stop();
        Aim.clear();
        PlacementEngine.releaseAttack();
        info = msg;
    }

    private void fail(String msg) {
        failed = true;
        coconut.builder.BuilderCore.LOG.info("[Builder] Wasser: {}", msg);
        finish(msg);
    }

    private static boolean inReach(ClientPlayerEntity player, BlockPos p, double reach) {
        return player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(p)) <= reach * reach;
    }

    private static boolean standsOn(ClientPlayerEntity player, BlockPos pos) {
        net.minecraft.util.math.Box b = player.getBoundingBox();
        return b.minY >= pos.getY() + 0.4 && b.minY <= pos.getY() + 1.05
            && b.minX < pos.getX() + 1 && b.maxX > pos.getX()
            && b.minZ < pos.getZ() + 1 && b.maxZ > pos.getZ();
    }

    public static int count(ClientPlayerEntity player, net.minecraft.item.Item item) {
        int n = 0;
        var main = player.getInventory().getMainStacks();
        for (ItemStack s : main) if (s.isOf(item)) n += s.getCount();
        return n;
    }
}

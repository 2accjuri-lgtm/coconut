package coconut.builder.layer;

import coconut.builder.build.Aim;
import coconut.builder.build.PlacementEngine;
import coconut.builder.path.LocalPather;
import coconut.builder.path.PathFinder;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Hochkommen und Aufraeumen.
 *
 * <p><b>Saeule</b>: liegt die naechste Ebene zu hoch, um sie vom Boden aus zu erreichen, baut er sich neben dem Bau
 * eine Saeule aus Hilfsbloecken (Erde, Bruchstein ...): springen, im Sprung unter sich einen Block setzen. Oben steigt
 * er auf die fertige Ebene darunter und baut von dort weiter.
 *
 * <p><b>Auf der Stelle hoch</b>: ist nur noch das Feld frei, auf dem er selbst steht, setzt er den Zielblock im Sprung
 * unter sich - danach steht er auf der neuen Ebene.
 *
 * <p><b>Aufraeumen</b>: am Ende werden die Hilfsbloecke von oben nach unten wieder abgebaut.
 */
final class Climb {
    enum Mode { NONE, WALK_SITE, PILLAR, CLEANUP, STEPDOWN }

    static final List<Item> HELPER_ITEMS = List.of(
        Items.DIRT, Items.COBBLESTONE, Items.NETHERRACK, Items.COBBLED_DEEPSLATE, Items.STONE,
        Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF);

    private static final int STALL_TICKS = 120;
    private static final int SITE_RADIUS = 6;
    private static final int MAX_CLEANUP_TRIES = 3;

    private Mode mode = Mode.NONE;
    private BlockPos site;
    private int targetFeetY;
    private Item item;
    /** Setzt er einen Zielblock unter sich (kein Hilfsblock)? */
    private boolean asTarget;
    private boolean pillarCovered;
    /** Die zuletzt gebaute Saeule, wenn ueber ihr noch gebaut wird (sie wuerde eingeschlossen) - sonst leer. */
    private final Set<BlockPos> coveredPillar = new java.util.HashSet<>();
    private BlockPos base;
    private int bestY;
    private long progressAt;
    private long ticks;
    private String info = "";
    private final Set<BlockPos> helpers = new LinkedHashSet<>();
    private final Map<BlockPos, Integer> cleanupTries = new HashMap<>();
    private BlockPos cleaning;
    /** Beim Abstieg: nur diese Hilfsbloecke (die Saeule unter ihm), sonst null = alle. */
    private Set<BlockPos> only;
    /** Meldung, wenn die Teilmenge {@link #only} abgebaut ist. */
    private String onlyDone = "Unten";
    private final StepDown down = new StepDown(helpers);

    boolean active() { return mode != Mode.NONE; }
    Mode mode() { return mode; }
    String info() { return info; }
    Set<BlockPos> helpers() { return helpers; }

    void stop() {
        if (mode != Mode.NONE) release();
        mode = Mode.NONE;
        cleaning = null;
    }

    void forgetHelpers() {
        helpers.clear();
        cleanupTries.clear();
    }

    // ------------------------------------------------------------------ Start

    /**
     * Saeule beginnen, bis die Fuesse auf {@code feetY} stehen - an einer Stelle nahe {@code near}, deren Saeule keine
     * Felder des Bauplans belegt ({@code wanted}). false = es gibt keine solche Stelle oder keine Hilfsbloecke.
     */
    boolean startPillar(World world, ClientPlayerEntity player, LocalPather walker, int feetY, BlockPos near,
                        Predicate<BlockPos> wanted, Predicate<Item> spare, long now) {
        Item helper = helperItem(player, spare);
        if (helper == null) { info = "Keine Hilfsblöcke (Erde, Bruchstein …) zum Hochbauen"; return false; }
        BlockPos s = findSite(world, player, feetY, near, wanted);
        if (s == null) { info = "Kein Platz für eine Säule neben dem Bau"; return false; }
        item = helper;
        asTarget = false;
        targetFeetY = feetY;
        site = s;
        coveredPillar.clear();
        pillarCovered = covered(s, feetY, wanted);
        begin(now);
        if (!LocalPather.startNode(world, player).equals(s)) {
            walker.setPrecise(true);
            walker.startTo(world, player, s);
            if (walker.isFailed()) { walker.stop(); return false; }
            mode = Mode.WALK_SITE;
            info = "Geht zum Platz für die Säule";
        } else {
            mode = Mode.PILLAR;
        }
        return true;
    }

    /** Den Zielblock {@code cell} (sein Feld ist das, auf dem er steht) im Sprung unter sich setzen. */
    void startJumpPlace(BlockPos cell, Item targetItem, long now) {
        item = targetItem;
        asTarget = true;
        targetFeetY = cell.getY() + 1;
        site = cell;
        begin(now);
        mode = Mode.PILLAR;
    }

    /** Hilfsbloecke von oben nach unten abbauen. false = keine da. */
    boolean startCleanup(World world) {
        helpers.removeIf(h -> isClear(world.getBlockState(h)));
        if (helpers.isEmpty()) return false;
        mode = Mode.CLEANUP;
        cleaning = null;
        only = null;
        cleanupTries.clear(); // von einem anderen Standort aus (oben / unten) ist anderes erreichbar
        return true;
    }

    /**
     * Zwischendurch aufraeumen: Hilfsbloecke unter {@code belowY}, auf denen er nicht steht - bevor sie zugebaut werden
     * (eine Saeule im Haus ist unter dem Dach von aussen nicht mehr zu erreichen). false = keine.
     */
    boolean startTidy(World world, ClientPlayerEntity player, int belowY) {
        return startTidy(world, player, Integer.MIN_VALUE, belowY);
    }

    /** Wie {@link #startTidy(World, ClientPlayerEntity, int)}, nur Hilfsbloecke mit {@code fromY <= y < belowY}. */
    boolean startTidy(World world, ClientPlayerEntity player, int fromY, int belowY) {
        helpers.removeIf(h -> isClear(world.getBlockState(h)));
        Set<BlockPos> pick = new java.util.HashSet<>();
        Set<BlockPos> under = new java.util.HashSet<>(); // die Saeule, auf der er gerade steht
        for (BlockPos p = LocalPather.startNode(world, player).down(); helpers.contains(p); p = p.down()) under.add(p.toImmutable());
        for (BlockPos h : helpers) {
            if (h.getY() >= belowY || h.getY() < fromY || cleanupTries.getOrDefault(h, 0) >= MAX_CLEANUP_TRIES || under.contains(h)) continue;
            pick.add(h);
        }
        if (pick.isEmpty()) return false;
        mode = Mode.CLEANUP;
        cleaning = null;
        only = pick;
        onlyDone = "Alte Hilfsblöcke abgebaut";
        info = "Baut alte Hilfsblöcke ab";
        return true;
    }

    /**
     * Ist er von einer Saeule herunter, ueber der noch gebaut wird (Dach): sie jetzt abbauen, solange sie noch offen
     * liegt - danach waere sie eingeschlossen. false = keine solche Saeule oder er steht noch darauf.
     */
    boolean startLeavePillar(World world, ClientPlayerEntity player) {
        if (coveredPillar.isEmpty() || mode != Mode.NONE || !player.isOnGround()) return false;
        coveredPillar.removeIf(h -> isClear(world.getBlockState(h)) || !helpers.contains(h));
        if (coveredPillar.isEmpty() || coveredPillar.contains(LocalPather.startNode(world, player).down())) return false;
        mode = Mode.CLEANUP;
        cleaning = null;
        only = new java.util.HashSet<>(coveredPillar);
        coveredPillar.clear();
        onlyDone = "Säule abgebaut";
        info = "Baut die Säule ab, bevor sie zugebaut wird";
        return true;
    }

    /** Steht er auf einer eigenen Saeule (Hilfsblock direkt unter den Fuessen)? */
    boolean onHelper(World world, ClientPlayerEntity player) {
        return helpers.contains(LocalPather.startNode(world, player).down());
    }

    /**
     * Von der Saeule herunter, auf der er steht: ihre Hilfsbloecke von oben nach unten abbauen. Fuer den Fall, dass
     * von oben kein Weg mehr weiterfuehrt. false = er steht auf keiner.
     */
    boolean startDescend(World world, ClientPlayerEntity player) {
        Set<BlockPos> column = new java.util.HashSet<>();
        BlockPos p = LocalPather.startNode(world, player).down();
        while (helpers.contains(p)) { column.add(p.toImmutable()); p = p.down(); }
        if (column.isEmpty()) return false;
        mode = Mode.CLEANUP;
        cleaning = null;
        only = column;
        onlyDone = "Unten";
        for (BlockPos h : column) cleanupTries.remove(h);
        info = "Steigt von der Säule herunter";
        return true;
    }

    /**
     * Sitzt er oben auf dem Bau fest (kein Weg zu Fuessen auf hoechstens {@code feetY}): Stufen hinunter bauen.
     * false = er sitzt nicht fest.
     */
    boolean startStepDown(World world, ClientPlayerEntity player, int feetY, Predicate<BlockPos> wanted,
                          Predicate<Item> spare, long now) {
        if (!down.start(world, player, feetY, wanted, helperItem(player, spare), now)) return false;
        mode = Mode.STEPDOWN;
        info = down.info();
        return true;
    }

    private void begin(long now) {
        base = null;
        bestY = Integer.MIN_VALUE;
        progressAt = now;
    }

    // ------------------------------------------------------------------ Tick

    /** true = laeuft weiter, false = fertig oder aufgegeben (siehe {@link #info}). */
    boolean tick(World world, ClientPlayerEntity player, LocalPather walker, double reach, long now) {
        ticks = now;
        return switch (mode) {
            case NONE -> false;
            case WALK_SITE -> walkSite(world, player, walker);
            case PILLAR -> pillar(world, player, walker, now);
            case CLEANUP -> cleanup(world, player, walker, reach);
            case STEPDOWN -> {
                boolean more = down.tick(world, player, walker, reach, now);
                info = down.info();
                if (!more) mode = Mode.NONE;
                yield more;
            }
        };
    }

    private boolean walkSite(World world, ClientPlayerEntity player, LocalPather walker) {
        if (walker.isActive()) { walker.step(player); return true; }
        if (walker.isFailed() || !LocalPather.startNode(world, player).equals(site)) {
            walker.stop();
            info = "Platz für die Säule nicht erreichbar";
            mode = Mode.NONE;
            return false;
        }
        mode = Mode.PILLAR;
        progressAt = ticks;
        return true;
    }

    private boolean pillar(World world, ClientPlayerEntity player, LocalPather walker, long now) {
        if (walker.isActive()) { walker.step(player); return true; }
        BlockPos feet = player.getBlockPos();
        if (player.isOnGround() && feet.getY() >= targetFeetY) {
            release();
            info = asTarget ? "Steht auf der neuen Ebene" : "Oben angekommen";
            mode = Mode.NONE;
            return false;
        }
        if (feet.getY() > bestY) { bestY = feet.getY(); progressAt = now; }
        if (now - progressAt > STALL_TICKS) {
            release();
            info = "Hochbauen klappt hier nicht";
            mode = Mode.NONE;
            return false;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        Aim.set(player.getYaw(), 90f);
        mc.options.sneakKey.setPressed(false);
        if (!PlacementEngine.prepareHeld(item)) {
            if (!has(player, item)) { release(); info = "Keine Blöcke mehr zum Hochbauen"; mode = Mode.NONE; return false; }
            return true;
        }
        if (player.isOnGround()) {
            // Erst genau in die Mitte des Blocks, auf dem er wirklich steht (an einer Kante haengt die Mitte sonst
            // ueber Luft, und der Block unter ihm haette nichts zum Anklicken).
            BlockPos cell = LocalPather.startNode(world, player);
            double dx = player.getX() - (cell.getX() + 0.5), dz = player.getZ() - (cell.getZ() + 0.5);
            if (dx * dx + dz * dz > 0.04) {
                walker.setPrecise(true);
                walker.startTo(world, player, cell, new Vec3d(cell.getX() + 0.5, player.getY(), cell.getZ() + 0.5));
                if (walker.isFailed()) walker.stop();
                return true;
            }
            base = cell;
            mc.options.jumpKey.setPressed(Aim.settled());
            info = asTarget ? "Setzt den Block unter sich" : "Baut sich hoch";
            return true;
        }
        mc.options.jumpKey.setPressed(false);
        if (base != null && player.getY() >= base.getY() + 1.02 && isClear(world.getBlockState(base))
            && !isClear(world.getBlockState(base.down()))) {
            PlacementEngine.useBlock(new BlockHitResult(new Vec3d(base.getX() + 0.5, base.getY(), base.getZ() + 0.5),
                Direction.UP, base.down(), false));
            if (!asTarget) {
                helpers.add(base.toImmutable());
                if (pillarCovered) coveredPillar.add(base.toImmutable());
            }
            base = null;
        }
        return true;
    }

    private boolean cleanup(World world, ClientPlayerEntity player, LocalPather walker, double reach) {
        helpers.removeIf(h -> isClear(world.getBlockState(h)));
        if (cleaning != null && !helpers.contains(cleaning)) { cleaning = null; PlacementEngine.releaseAttack(); }
        if (cleaning == null) {
            List<BlockPos> left = new ArrayList<>(helpers);
            left.removeIf(h -> cleanupTries.getOrDefault(h, 0) >= MAX_CLEANUP_TRIES);
            if (only != null) left.retainAll(only);
            if (left.isEmpty()) {
                if (only != null) { only = null; mode = Mode.NONE; PlacementEngine.releaseAttack(); info = onlyDone; return false; }
                PlacementEngine.releaseAttack();
                info = helpers.isEmpty() ? "Hilfsblöcke abgebaut" : helpers.size() + " Hilfsblöcke ließen sich nicht abbauen";
                if (!helpers.isEmpty()) coconut.builder.BuilderCore.LOG.info("[Climb] Stehen noch: {} (Spieler bei {})", helpers,
                    player.getBlockPos().toShortString());
                mode = Mode.NONE;
                return false;
            }
            left.sort(Comparator.comparingInt((BlockPos h) -> -h.getY())
                .thenComparingDouble(h -> h.getSquaredDistance(player.getEntityPos())));
            cleaning = left.get(0);
        }
        if (walker.isActive()) { walker.step(player); return true; }
        BlockState s = world.getBlockState(cleaning);
        BlockPos under = player.getBlockPos().down();
        java.util.Optional<BlockHitResult> hit;
        if (under.equals(cleaning) && player.isOnGround()) {
            // Steht darauf: senkrecht nach unten abbauen, er faellt ein Stueck.
            hit = java.util.Optional.of(new BlockHitResult(Vec3d.ofCenter(cleaning).add(0, 0.5, 0), Direction.UP, cleaning, false));
        } else {
            hit = coconut.builder.build.Sight.visibleHit(world, player, player.getEyePos(), cleaning, reach);
        }
        if (hit.isEmpty()) {
            PlacementEngine.releaseAttack();
            if (cleanupTries.merge(cleaning, 1, Integer::sum) >= MAX_CLEANUP_TRIES) { cleaning = null; return true; }
            // Gezielt einen Platz suchen, von dem aus der Block zu sehen ist (nicht nur "in Reichweite").
            BlockPos spot = viewSpot(world, player, cleaning, reach);
            walker.setPrecise(spot != null);
            if (spot != null) walker.startTo(world, player, spot);
            else walker.start(world, player, cleaning, reach - 0.5);
            if (walker.isFailed()) { walker.stop(); cleanupTries.put(cleaning, MAX_CLEANUP_TRIES); cleaning = null; }
            info = "Geht zu einem Hilfsblock";
            return true;
        }
        float[] look = coconut.builder.build.PlacementSolver.lookAt(player.getEyePos(), hit.get().getPos());
        Aim.set(look[0], look[1]);
        PlacementEngine.prepareBestTool(s);
        PlacementEngine.breakTick(cleaning, hit.get().getSide(), Aim.settled());
        info = "Baut Hilfsblöcke ab (" + helpers.size() + " übrig)";
        return true;
    }

    /** Naechster zu Fuss erreichbarer Standplatz, von dem aus {@code block} sichtbar und in Reichweite ist. */
    private static BlockPos viewSpot(World world, ClientPlayerEntity player, BlockPos block, double reach) {
        BlockPos start = LocalPather.startNode(world, player);
        PathFinder.Flood flood = PathFinder.flood(world, start, 60, 4000);
        int r = (int) Math.ceil(reach);
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (BlockPos c : flood.reachedIn(block.getX() - r, block.getY() - r - 2, block.getZ() - r,
                block.getX() + r, block.getY() + 1, block.getZ() + r)) {
            if (c.equals(start)) continue; // von hier ging es ja nicht
            double cost = flood.cost(c);
            if (cost >= bestCost) continue;
            Vec3d eye = PathFinder.standPos(world, c).add(0, 1.62, 0);
            if (coconut.builder.build.Sight.visibleHit(world, player, eye, block, reach - 0.3).isEmpty()) continue;
            best = c;
            bestCost = cost;
        }
        return best;
    }

    private static void release() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options == null) return;
        mc.options.jumpKey.setPressed(false);
        PlacementEngine.releaseAttack();
    }

    // ------------------------------------------------------------------ Hilfen

    /** Stelle fuer die Saeule: zu Fuss erreichbar, nah an {@code near}, Saeule frei und ausserhalb des Bauplans. */
    private static BlockPos findSite(World world, ClientPlayerEntity player, int feetY, BlockPos near, Predicate<BlockPos> wanted) {
        BlockPos start = LocalPather.startNode(world, player);
        if (columnOk(world, start, feetY, wanted) && feetY - start.getY() <= 2 && nearEnough(start, near)
            && !covered(start, feetY, wanted)) return start;
        PathFinder.Flood flood = PathFinder.flood(world, start, 80, 6000);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockPos c : flood.reachedIn(near.getX() - SITE_RADIUS, Math.min(start.getY(), near.getY()) - 6, near.getZ() - SITE_RADIUS,
                near.getX() + SITE_RADIUS, near.getY(), near.getZ() + SITE_RADIUS)) {
            if (c.getY() >= feetY || !nearEnough(c, near) || !columnOk(world, c, feetY, wanted)) continue;
            double dx = c.getX() - near.getX(), dz = c.getZ() - near.getZ();
            // Hoch gelegene Plaetze (Dach, fertige Ebene) zuerst: jede Stufe Saeule kostet Bloecke und Abbau-Zeit.
            double score = dx * dx + dz * dz + flood.cost(c) * 0.2 + (feetY - c.getY()) * 6.0;
            // Kommt ueber der Saeule noch etwas hin (Dach), wird sie eingeschlossen und laesst sich nicht mehr abbauen.
            if (covered(c, feetY, wanted)) score += 500;
            if (score < bestScore) { bestScore = score; best = c; }
        }
        return best;
    }

    /** Oben auf der Saeule muss das Ziel in Reichweite sein: hoechstens 3 Bloecke waagrecht daneben. */
    private static boolean nearEnough(BlockPos site, BlockPos near) {
        int dx = site.getX() - near.getX(), dz = site.getZ() - near.getZ();
        return dx * dx + dz * dz <= 9;
    }

    private static boolean covered(BlockPos c, int feetY, Predicate<BlockPos> wanted) {
        for (int y = feetY; y <= feetY + 24; y++) if (wanted.test(new BlockPos(c.getX(), y, c.getZ()))) return true;
        return false;
    }

    private static boolean columnOk(World world, BlockPos feet, int feetY, Predicate<BlockPos> wanted) {
        if (feet.getY() >= feetY) return false;
        for (int y = feet.getY(); y <= feetY + 1; y++) {
            BlockPos p = new BlockPos(feet.getX(), y, feet.getZ());
            if (!isClear(world.getBlockState(p))) return false;
            if (y < feetY && wanted.test(p)) return false;
        }
        return true;
    }

    static boolean isClear(BlockState s) {
        return s.isAir() || (s.isReplaceable() && s.getFluidState().isEmpty());
    }

    /** Ein Hilfsblock, von dem er mehr hat, als der Bau noch braucht ({@code spare}). */
    static Item helperItem(ClientPlayerEntity player, Predicate<Item> spare) {
        var inv = player.getInventory();
        for (Item item : HELPER_ITEMS) {
            if (!spare.test(item)) continue;
            for (int i = 0; i < inv.getMainStacks().size(); i++) if (inv.getStack(i).isOf(item)) return item;
        }
        return null;
    }

    static boolean has(ClientPlayerEntity player, Item item) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack st = inv.getStack(i);
            if (st.isOf(item)) return true;
        }
        return false;
    }

    /** Ein einfacher, voller Block ohne Ausrichtung - nur der laesst sich sicher im Sprung unter sich setzen. */
    static boolean jumpPlaceable(BlockState want) {
        if (!(want.getBlock().asItem() instanceof BlockItem)) return false;
        return want == want.getBlock().getDefaultState()
            && want.isFullCube(net.minecraft.world.EmptyBlockView.INSTANCE, BlockPos.ORIGIN)
            && !(want.getBlock() instanceof net.minecraft.block.FallingBlock);
    }
}

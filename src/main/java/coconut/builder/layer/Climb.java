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
    enum Mode { NONE, WALK_SITE, PILLAR, CLEANUP }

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
    private BlockPos base;
    private int bestY;
    private long progressAt;
    private long ticks;
    private String info = "";
    private final Set<BlockPos> helpers = new LinkedHashSet<>();
    private final Map<BlockPos, Integer> cleanupTries = new HashMap<>();
    private BlockPos cleaning;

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
                        Predicate<BlockPos> wanted, long now) {
        Item helper = helperItem(player);
        if (helper == null) { info = "Keine Hilfsblöcke (Erde, Bruchstein …) zum Hochbauen"; return false; }
        BlockPos s = findSite(world, player, feetY, near, wanted);
        if (s == null) { info = "Kein Platz für eine Säule neben dem Bau"; return false; }
        item = helper;
        asTarget = false;
        targetFeetY = feetY;
        site = s;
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
            case PILLAR -> pillar(world, player, now);
            case CLEANUP -> cleanup(world, player, walker, reach);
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

    private boolean pillar(World world, ClientPlayerEntity player, long now) {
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
            base = feet;
            mc.options.jumpKey.setPressed(Aim.settled());
            info = asTarget ? "Setzt den Block unter sich" : "Baut sich hoch";
            return true;
        }
        mc.options.jumpKey.setPressed(false);
        if (base != null && player.getY() >= base.getY() + 1.02 && isClear(world.getBlockState(base))
            && !isClear(world.getBlockState(base.down()))) {
            PlacementEngine.useBlock(new BlockHitResult(new Vec3d(base.getX() + 0.5, base.getY(), base.getZ() + 0.5),
                Direction.UP, base.down(), false));
            if (!asTarget) helpers.add(base.toImmutable());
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
            if (left.isEmpty()) {
                PlacementEngine.releaseAttack();
                info = helpers.isEmpty() ? "Hilfsblöcke abgebaut" : helpers.size() + " Hilfsblöcke ließen sich nicht abbauen";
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
            walker.start(world, player, cleaning, reach - 0.5);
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
        if (columnOk(world, start, feetY, wanted)) return start;
        PathFinder.Flood flood = PathFinder.flood(world, start, 80, 6000);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockPos c : flood.reachedIn(near.getX() - SITE_RADIUS, Math.min(start.getY(), near.getY()) - 6, near.getZ() - SITE_RADIUS,
                near.getX() + SITE_RADIUS, near.getY(), near.getZ() + SITE_RADIUS)) {
            if (c.getY() >= feetY || !columnOk(world, c, feetY, wanted)) continue;
            double dx = c.getX() - near.getX(), dz = c.getZ() - near.getZ();
            double score = dx * dx + dz * dz + flood.cost(c) * 0.2;
            if (score < bestScore) { bestScore = score; best = c; }
        }
        return best;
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

    static Item helperItem(ClientPlayerEntity player) {
        var inv = player.getInventory();
        for (Item item : HELPER_ITEMS) {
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

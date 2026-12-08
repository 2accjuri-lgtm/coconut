package coconut.builder.layer;

import coconut.builder.build.Aim;
import coconut.builder.build.PlacePlan;
import coconut.builder.build.PlacementEngine;
import coconut.builder.build.PlacementSolver;
import coconut.builder.build.Sight;
import coconut.builder.build.TargetBlock;
import coconut.builder.path.LocalPather;
import coconut.builder.path.PathFinder;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Herunter vom Bau, wenn kein Weg mehr hinunterfuehrt (oben auf dem Schornstein, auf dem Dach, auf der Wandkrone):
 * Stufen aus Hilfsbloecken an die Aussenseite setzen, jede einen Block tiefer, hinuntersteigen und die Stufe
 * darueber gleich wieder abbauen. Geht das nicht (keine Hilfsbloecke, kein Platz), springt er bei fast vollem Leben
 * hinunter, wenn das hoechstens ein Herz kostet.
 */
final class StepDown {
    enum Phase { DECIDE, PLACE, LAND, BREAK }

    private static final int MAX_STEPS = 16;
    private static final int STALL_TICKS = 240;
    private static final int MAX_CANDIDATES = 24;

    private final Set<BlockPos> helpers;
    private Phase phase = Phase.DECIDE;
    private int goalFeetY;
    private Predicate<BlockPos> wanted;
    private Item item;
    private BlockPos step, last, prev;
    private PlacePlan plan;
    private final Set<BlockPos> bad = new HashSet<>();
    private int steps, poseWait, clicks, tries;
    private long phaseAt, progressAt, lastClick = -100;
    private int bestY;
    private String info = "";

    StepDown(Set<BlockPos> helpers) { this.helpers = helpers; }

    String info() { return info; }

    /**
     * Ist er so hoch, dass er zu Fuss (Faelle bis 3) keine Standzelle mit Fuessen auf hoechstens {@code feetY}
     * erreicht?
     */
    static boolean stuckAbove(World world, ClientPlayerEntity player, int feetY) {
        BlockPos start = LocalPather.startNode(world, player);
        if (start.getY() <= feetY) return false;
        PathFinder.Flood f = PathFinder.flood(world, start, 120, 8000);
        return lowest(f, start, feetY) == null;
    }

    /** false = hier geht es schon hinunter, oder es gibt nichts, womit er Stufen bauen koennte, und keinen Sprung. */
    boolean start(World world, ClientPlayerEntity player, int feetY, Predicate<BlockPos> wanted, Item helper, long now) {
        this.goalFeetY = feetY;
        this.wanted = wanted;
        this.item = helper;
        step = last = prev = null;
        plan = null;
        bad.clear();
        steps = 0;
        tries = 0;
        bestY = LocalPather.startNode(world, player).getY();
        progressAt = now;
        phase = Phase.DECIDE;
        phaseAt = now;
        info = "Baut Stufen vom Bau hinunter";
        return stuckAbove(world, player, feetY);
    }

    /** true = laeuft weiter. */
    boolean tick(World world, ClientPlayerEntity player, LocalPather walker, double reach, long now) {
        if (walker.isActive()) { walker.step(player); return true; }
        BlockPos feet = LocalPather.startNode(world, player);
        if (player.isOnGround() && feet.getY() < bestY) { bestY = feet.getY(); progressAt = now; }
        if (now - progressAt > STALL_TICKS || steps > MAX_STEPS) return end("Kommt vom Bau nicht herunter");
        return switch (phase) {
            case DECIDE -> decide(world, player, walker, reach, now);
            case PLACE -> place(world, player, walker, now);
            case LAND -> land(world, player, now);
            case BREAK -> breakPrev(world, player, reach, now);
        };
    }

    private boolean decide(World world, ClientPlayerEntity player, LocalPather walker, double reach, long now) {
        if (!player.isOnGround()) return true;
        BlockPos start = LocalPather.startNode(world, player);
        // Von der letzten Stufe heruntergegangen: sie abbauen, solange sie noch zu erreichen ist.
        if (last != null && helpers.contains(last) && !start.down().equals(last)) {
            prev = last;
            last = null;
            to(Phase.BREAK, now);
            return true;
        }
        PathFinder.Flood f = PathFinder.flood(world, start, 120, 8000);
        if (lowest(f, start, goalFeetY) != null) return end("Unten");
        BlockState state = item instanceof BlockItem bi ? bi.getBlock().getDefaultState() : null;
        if (state != null && Climb.has(player, item)) {
            for (BlockPos h : candidates(world, f, start)) {
                List<PlacementSolver.Stand> spots = PlacementSolver.findPlaceSpots(world, player, new TargetBlock(h, state), reach, 3);
                for (PlacementSolver.Stand s : spots) {
                    walker.setPrecise(true);
                    walker.setAvoid(h);
                    if (s.feet().equals(start) && !s.edge()) { walker.stop(); }
                    else if (s.edge()) walker.startTo(world, player, s.feet(), s.pos());
                    else walker.startTo(world, player, s.feet());
                    if (walker.isFailed()) { walker.stop(); continue; }
                    step = h;
                    to(Phase.PLACE, now);
                    info = "Setzt eine Stufe nach unten";
                    coconut.builder.BuilderCore.LOG.info("[StepDown] Stufe {} (steht bei {})", h.toShortString(), start.toShortString());
                    return true;
                }
                bad.add(h);
            }
        }
        // Keine Stufe moeglich: bei fast vollem Leben ein Sprung, der hoechstens ein Herz kostet.
        return jump(world, player, walker) ? true : end("Kommt vom Bau nicht herunter");
    }

    private boolean place(World world, ClientPlayerEntity player, LocalPather walker, long now) {
        if (!Climb.isClear(world.getBlockState(step))) {
            helpers.add(step.toImmutable());
            plan = null;
            MinecraftClient.getInstance().options.sneakKey.setPressed(false);
            walker.setPrecise(true);
            walker.setAvoid(null);
            walker.startTo(world, player, step.up());
            if (walker.isFailed()) { walker.stop(); bad(step, "kein Weg auf die Stufe", now); return true; }
            to(Phase.LAND, now);
            return true;
        }
        if (now - phaseAt > 120) { plan = null; bad(step, "Setzen dauert zu lange", now); return true; }
        BlockState state = ((BlockItem) item).getBlock().getDefaultState();
        if (plan == null) {
            plan = PlacementSolver.solve(world, player, new TargetBlock(step, state)).orElse(null);
            if (plan == null) {
                if (++tries > 3) bad(step, "von hier kein Klick (steht bei " + LocalPather.startNode(world, player).toShortString() + ")", now);
                return true;
            }
            poseWait = 0;
        }
        Aim.set(plan.yaw(), plan.pitch());
        if (!PlacementEngine.prepareHeld(plan.placeItem())) {
            if (!Climb.has(player, item)) return end("Keine Hilfsblöcke mehr für Stufen");
            return true;
        }
        MinecraftClient.getInstance().options.sneakKey.setPressed(plan.sneak());
        if (player.isInSneakingPose() != plan.sneak()) {
            if (++poseWait > 20) { plan = null; bad(step, "Haltung klappt nicht", now); }
            return true;
        }
        if (!Aim.settled() || now - lastClick < 4 || player.getVelocity().horizontalLengthSquared() > 0.0004) return true;
        if (!PlacementSolver.stillValid(world, player, plan)) { plan = null; return true; }
        PlacementEngine.interactBase(plan);
        lastClick = now;
        plan = null;
        if (++clicks > 6) bad(step, "Klick setzt nichts", now);
        return true;
    }

    private boolean land(World world, ClientPlayerEntity player, long now) {
        if (!player.isOnGround()) return true;
        if (!LocalPather.startNode(world, player).equals(step.up())) {
            bad(step, "nicht auf der Stufe gelandet", now);
            return true;
        }
        steps++;
        prev = last;
        last = step;
        step = null;
        to(prev != null && helpers.contains(prev) ? Phase.BREAK : Phase.DECIDE, now);
        return true;
    }

    /** Die Stufe darueber abbauen - sie wird nicht mehr gebraucht. Geht es nicht, raeumt das Aufraeumen sie spaeter. */
    private boolean breakPrev(World world, ClientPlayerEntity player, double reach, long now) {
        if (Climb.isClear(world.getBlockState(prev))) {
            helpers.remove(prev);
            PlacementEngine.releaseAttack();
            to(Phase.DECIDE, now);
            return true;
        }
        Optional<BlockHitResult> hit = Sight.visibleHit(world, player, player.getEyePos(), prev, reach);
        if (hit.isEmpty() || now - phaseAt > 100) {
            PlacementEngine.releaseAttack();
            to(Phase.DECIDE, now);
            return true;
        }
        MinecraftClient.getInstance().options.sneakKey.setPressed(true); // auf der schmalen Stufe nicht abrutschen
        float[] look = PlacementSolver.lookAt(player.getEyePos(), hit.get().getPos());
        Aim.set(look[0], look[1]);
        PlacementEngine.prepareBestTool(world.getBlockState(prev));
        PlacementEngine.breakTick(prev, hit.get().getSide(), Aim.settled());
        progressAt = now;
        info = "Baut die Stufe darüber ab";
        return true;
    }

    /**
     * Wohin eine Stufe kann: neben einer erreichbaren Standzelle ist es tiefer als drei Bloecke. Die Stufe kommt 1-3
     * Bloecke unter diese Hoehe, frei, ausserhalb des Bauplans und mit einem Nachbarblock zum Anklicken. Tiefer zuerst.
     */
    private List<BlockPos> candidates(World world, PathFinder.Flood f, BlockPos start) {
        record Cand(BlockPos h, double score) {}
        List<Cand> out = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        for (BlockPos s : f.reachedIn(start.getX() - 24, start.getY() - 8, start.getZ() - 24,
                start.getX() + 24, start.getY() + 2, start.getZ() + 24)) {
            double cost = f.cost(s);
            if (cost > 60) continue;
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos n = s.offset(d);
                if (!clear(world, n) || !clear(world, n.up()) || !clear(world, n.down())) continue;
                // Eine Stufe tiefer als der Standplatz: tiefer laesst sie sich von oben nicht mehr anklicken
                // (der Loeser sucht Standplaetze hoechstens zwei ueber dem Block).
                BlockPos h = n.down(2);
                if (!clear(world, h) || bad.contains(h) || wanted.test(h) || wanted.test(h.up()) || !anchored(world, h) || !seen.add(h)) continue;
                out.add(new Cand(h.toImmutable(), cost * 0.3 + h.getY() * 2.0));
            }
        }
        out.sort(Comparator.comparingDouble(Cand::score));
        List<BlockPos> res = new ArrayList<>();
        for (int i = 0; i < out.size() && i < MAX_CANDIDATES; i++) res.add(out.get(i).h());
        return res;
    }

    /** Notloesung: ein Sprung (Fall bis 5), der zusammen hoechstens ein Herz kostet, und nur bei fast vollem Leben. */
    private boolean jump(World world, ClientPlayerEntity player, LocalPather walker) {
        if (player.getHealth() < 16f || player.getAbilities().invulnerable) return false;
        BlockPos start = LocalPather.startNode(world, player);
        PathFinder.escapeFall = 5;
        try {
            PathFinder.Flood f = PathFinder.flood(world, start, 160, 8000);
            BlockPos low = lowest(f, start, goalFeetY);
            if (low == null) return false;
            List<BlockPos> path = f.path(low);
            if (path == null) return false;
            double prevFeet = f.feet(start);
            int dmg = 0;
            for (BlockPos n : path) {
                double ft = f.feet(n);
                if (Double.isNaN(ft)) continue;
                if (prevFeet - ft > 3.0) dmg += (int) Math.ceil(prevFeet - ft - 3.0);
                prevFeet = ft;
            }
            if (dmg > 2 || player.getHealth() - dmg < 12f) return false;
            walker.setPrecise(false);
            walker.follow(player, path, null);
            coconut.builder.BuilderCore.LOG.info("[StepDown] Keine Stufe möglich – springt hinunter nach {} ({} Schaden)", low.toShortString(), dmg);
            info = "Springt vom Bau hinunter";
            steps = MAX_STEPS; // danach nicht noch einmal
            return true;
        } finally {
            PathFinder.escapeFall = 0;
        }
    }

    private boolean end(String why) {
        info = why;
        PlacementEngine.releaseAttack();
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options != null) mc.options.sneakKey.setPressed(false);
        coconut.builder.BuilderCore.LOG.info("[StepDown] Ende: {} ({} Stufen)", why, steps);
        return false;
    }

    private void bad(BlockPos h, String why, long now) {
        bad.add(h);
        coconut.builder.BuilderCore.LOG.info("[StepDown] Stufe {} geht nicht: {}", h.toShortString(), why);
        to(Phase.DECIDE, now);
    }

    private void to(Phase p, long now) {
        phase = p;
        phaseAt = now;
        clicks = 0;
        tries = 0;
    }

    /** Erreichte Standzelle mit Fuessen auf hoechstens {@code feetY} (die guenstigste), sonst null. */
    private static BlockPos lowest(PathFinder.Flood f, BlockPos start, int feetY) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (BlockPos c : f.reachedIn(start.getX() - 64, feetY - 64, start.getZ() - 64, start.getX() + 64, feetY, start.getZ() + 64)) {
            double cost = f.cost(c);
            if (cost < bestCost) { bestCost = cost; best = c; }
        }
        return best;
    }

    private static boolean clear(World world, BlockPos p) { return Climb.isClear(world.getBlockState(p)); }

    /** Hat die Stelle einen festen Nachbarn, an den sich ein Block setzen laesst? */
    private static boolean anchored(World world, BlockPos h) {
        for (Direction d : Direction.values()) {
            BlockPos q = h.offset(d);
            if (!world.getBlockState(q).getCollisionShape(world, q).isEmpty()) return true;
        }
        return false;
    }
}

package coconut.modules.macros;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;
import java.util.function.ToIntBiFunction;

final class AncientCoverage {
    private static final Direction[] DIRECTIONS = Direction.values();
    static final String METRIC = "newly_visible_one_cover_v1";

    private AncientCoverage() {}

    static final float MAX_HARDNESS = 10;

    static boolean useful(ClientWorld world, BlockPos pos) {
        var state = world.getBlockState(pos);
        if (!state.isIn(BlockTags.PICKAXE_MINEABLE) || !state.getFluidState().isEmpty()) return false;
        float hardness = state.getHardness(world, pos);
        return hardness >= 0 && hardness <= MAX_HARDNESS || state.isOf(Blocks.ANCIENT_DEBRIS);
    }

    // For one block of cover, an opening exposes the wall and the cell immediately behind it.
    static int fromOpening(BlockPos opening, LongPredicate observe) {
        int added = 0;
        int x = opening.getX(), y = opening.getY(), z = opening.getZ();
        for (Direction side : DIRECTIONS) {
            int dx = side.getOffsetX(), dy = side.getOffsetY(), dz = side.getOffsetZ();
            if (observe.test(BlockPos.asLong(x + dx, y + dy, z + dz))) added++;
            if (observe.test(BlockPos.asLong(x + 2 * dx, y + 2 * dy, z + 2 * dz))) added++;
        }
        return added;
    }

    static LongOpenHashSet hiddenBefore(BlockPos opening, LongPredicate open, LongPredicate hiddenRock) {
        LongOpenHashSet hidden = new LongOpenHashSet();
        if (!open.test(opening.asLong())) fromOpening(opening, key -> hiddenRock.test(key) && hidden.add(key));
        return hidden;
    }

    static int confirmExposure(BlockPos opening, LongOpenHashSet hiddenBefore, LongPredicate open,
                               LongPredicate solidRock, LongPredicate markNew) {
        if (!open.test(opening.asLong())) return 0;
        int count = 0;
        for (long key : hiddenBefore) if (solidRock.test(key) && markNew.test(key)) count++;
        return count;
    }

    static boolean betterRate(int gain, int cost, int bestGain, int bestCost) {
        long score = (long) gain * bestCost;
        long bestScore = (long) bestGain * cost;
        return score > bestScore || score == bestScore && gain > bestGain;
    }

    record Corridor(List<BlockPos> steps, int cost) {}

    record Branch(Direction direction, List<BlockPos> steps, int cost, int gain) {}

    static Branch bestBranch(BlockPos start, Direction[] directions, int maxSteps, int minGain,
                             ToIntBiFunction<BlockPos, BlockPos> edge, LongPredicate open, LongPredicate rock) {
        Branch best = null;
        for (Direction direction : directions) {
            List<BlockPos> steps = new ArrayList<>();
            BlockPos at = start;
            int cost = 0;
            for (int i = 0; i < maxSteps; i++) {
                BlockPos next = at.offset(direction);
                long feet = next.asLong();
                long head = next.up().asLong();
                boolean cutFeet = !open.test(feet);
                boolean cutHead = !open.test(head);
                if (!cutFeet && !cutHead) break;
                int stepCost = edge.applyAsInt(at, next);
                if (stepCost < 0) break;
                steps.add(next);
                cost += stepCost;
                at = next;
                int gain = corridorGain(steps, open, rock);
                if (gain < minGain) continue;
                if (best == null || betterRate(gain, cost, best.gain(), best.cost())) {
                    best = new Branch(direction, List.copyOf(steps), cost, gain);
                }
            }
        }
        return best;
    }

    static int corridorGain(List<BlockPos> steps, LongPredicate open, LongPredicate hiddenRock) {
        LongOpenHashSet openings = new LongOpenHashSet();
        for (BlockPos step : steps) {
            long feet = step.asLong();
            long head = step.up().asLong();
            if (!open.test(feet)) openings.add(feet);
            if (!open.test(head)) openings.add(head);
        }
        LongOpenHashSet considered = new LongOpenHashSet();
        int gain = 0;
        for (long opening : openings) {
            gain += fromOpening(BlockPos.fromLong(opening), candidate -> !openings.contains(candidate)
                && considered.add(candidate) && hiddenRock.test(candidate));
        }
        return gain;
    }

    static boolean visibleFrom(BlockPos rock, LongPredicate open) {
        int x = rock.getX(), y = rock.getY(), z = rock.getZ();
        for (Direction side : DIRECTIONS) {
            int dx = side.getOffsetX(), dy = side.getOffsetY(), dz = side.getOffsetZ();
            if (open.test(BlockPos.asLong(x + dx, y + dy, z + dz))
                || open.test(BlockPos.asLong(x + 2 * dx, y + 2 * dy, z + 2 * dz))) return true;
        }
        return false;
    }

    /**
     * Schickt der Server diesen Block echt? Ja, wenn ein offenes Feld hoechstens 2 Schritte entfernt liegt (auch schraeg:
     * Paper-Anti-Xray deckt beim Abbau mit Radius 2 auf, als Raute). Fuer Erz; die Gestein-Zaehlung nutzt weiter
     * {@link #visibleFrom}.
     */
    static boolean revealedFrom(BlockPos ore, LongPredicate open) {
        if (visibleFrom(ore, open)) return true;
        int x = ore.getX(), y = ore.getY(), z = ore.getZ();
        for (int a = -1; a <= 1; a += 2) {
            for (int b = -1; b <= 1; b += 2) {
                if (open.test(BlockPos.asLong(x + a, y + b, z)) || open.test(BlockPos.asLong(x + a, y, z + b))
                    || open.test(BlockPos.asLong(x, y + a, z + b))) return true;
            }
        }
        return false;
    }

    static Corridor toward(BlockPos start, BlockPos goal, Direction direction, int budget,
                           ToIntBiFunction<BlockPos, BlockPos> edge) {
        List<BlockPos> steps = new ArrayList<>();
        BlockPos at = start;
        int cost = 0;
        while (steps.size() < 6) {
            BlockPos next = at.offset(direction);
            if (next.getManhattanDistance(goal) >= at.getManhattanDistance(goal)) break;
            int nextCost = edge.applyAsInt(at, next);
            if (nextCost < 0 || cost + nextCost > budget) break;
            cost += nextCost;
            steps.add(next);
            at = next;
        }
        return new Corridor(steps, cost);
    }

    static Corridor direct(BlockPos start, BlockPos goal, int budget, ToIntBiFunction<BlockPos, BlockPos> edge) {
        if (start.getY() != goal.getY() || start.getManhattanDistance(goal) > budget) return null;
        Corridor xFirst = axisOrdered(start, goal, budget, edge, true);
        if (start.getX() == goal.getX() || start.getZ() == goal.getZ()) return xFirst;
        Corridor zFirst = axisOrdered(start, goal, xFirst == null ? budget : xFirst.cost(), edge, false);
        return zFirst != null ? zFirst : xFirst;
    }

    private static Corridor axisOrdered(BlockPos start, BlockPos goal, int budget,
                                        ToIntBiFunction<BlockPos, BlockPos> edge, boolean xFirst) {
        List<BlockPos> steps = new ArrayList<>();
        BlockPos at = start;
        int cost = 0;
        while (!at.equals(goal)) {
            int dx = Integer.compare(goal.getX(), at.getX());
            int dz = Integer.compare(goal.getZ(), at.getZ());
            BlockPos next = (xFirst && dx != 0 || dz == 0) ? at.add(dx, 0, 0) : at.add(0, 0, dz);
            int nextCost = edge.applyAsInt(at, next);
            if (nextCost < 0 || cost + nextCost > budget) return null;
            cost += nextCost;
            steps.add(next);
            at = next;
        }
        return new Corridor(steps, cost);
    }
}

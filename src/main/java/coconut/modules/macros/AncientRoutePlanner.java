package coconut.modules.macros;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;
import java.util.function.ToIntBiFunction;

/** Compares straight and single-turn routes using unique projected exposure per unit of time. */
final class AncientRoutePlanner {
    private static final int MAX_STEPS = 9;
    private static final int MAX_OPEN_STEPS = 2;
    private static final int TURN_COST = 2;
    static final int ROUTE_START_COST = 8;

    private AncientRoutePlanner() {}

    record Plan(List<BlockPos> steps, Direction heading, int cost, int gain) {}

    static int turnCost(Direction from, Direction to) {
        if (from == null || !from.getAxis().isHorizontal() || from == to) return 0;
        return from == to.getOpposite() ? 2 * TURN_COST : TURN_COST;
    }

    static Plan choose(BlockPos start, Direction preferred, int maxSteps, int minGain,
                       ToIntBiFunction<BlockPos, BlockPos> edge, LongPredicate open, LongPredicate hiddenRock) {
        if (maxSteps <= 0) return null;
        var rollout = new Rollout(Math.min(maxSteps, MAX_STEPS), Math.max(1, minGain), edge, open, hiddenRock);
        Direction first = preferred != null && preferred.getAxis().isHorizontal() ? preferred : Direction.NORTH;
        for (Direction direction : new Direction[] {first, first.rotateYClockwise(), first.rotateYCounterclockwise(), first.getOpposite()}) {
            rollout.step(start, direction, ROUTE_START_COST + turnCost(preferred, direction), 0, false);
        }
        return rollout.best;
    }

    private static final class Rollout {
        private final int limit;
        private final int minGain;
        private final ToIntBiFunction<BlockPos, BlockPos> edge;
        private final LongPredicate open;
        private final LongPredicate hiddenRock;
        private final List<BlockPos> path;
        private final LongOpenHashSet plannedOpenings = new LongOpenHashSet();
        private final Long2IntOpenHashMap exposureReferences = new Long2IntOpenHashMap();
        private final Long2ObjectOpenHashMap<long[]> exposureByOpening = new Long2ObjectOpenHashMap<>();
        private int gain;
        private Plan best;
        private Direction heading;

        Rollout(int limit, int minGain, ToIntBiFunction<BlockPos, BlockPos> edge,
                LongPredicate open, LongPredicate hiddenRock) {
            this.limit = limit;
            this.minGain = minGain;
            this.edge = edge;
            this.open = open;
            this.hiddenRock = hiddenRock;
            path = new ArrayList<>(limit);
        }

        void step(BlockPos at, Direction direction, int cost, int openInRow, boolean turned) {
            BlockPos next = at.offset(direction);
            int stepCost = edge.applyAsInt(at, next);
            if (stepCost < 0) return;
            long feet = next.asLong();
            long head = next.up().asLong();
            boolean cutFeet = !open.test(feet);
            boolean cutHead = !open.test(head);
            boolean digging = cutFeet || cutHead;
            int nextOpen = digging ? 0 : openInRow + 1;
            if (nextOpen > MAX_OPEN_STEPS) return;

            if (path.isEmpty()) heading = direction;
            path.add(next);
            if (cutFeet) addOpening(next, feet);
            if (cutHead) addOpening(next.up(), head);
            int totalCost = cost + Math.max(1, stepCost);
            if (digging && gain >= minGain
                && (best == null || AncientCoverage.betterRate(gain, totalCost, best.gain(), best.cost()))) {
                best = new Plan(List.copyOf(path), heading, totalCost, gain);
            }
            if (path.size() < limit) {
                step(next, direction, totalCost, nextOpen, turned);
                if (!turned) {
                    step(next, direction.rotateYClockwise(), totalCost + TURN_COST, nextOpen, true);
                    step(next, direction.rotateYCounterclockwise(), totalCost + TURN_COST, nextOpen, true);
                }
            }
            if (cutHead) removeOpening(head);
            if (cutFeet) removeOpening(feet);
            path.removeLast();
        }

        private void addOpening(BlockPos pos, long opening) {
            plannedOpenings.add(opening);
            if (exposureReferences.containsKey(opening)) gain--;
            long[] candidates = exposureByOpening.get(opening);
            if (candidates == null) {
                candidates = AncientCoverage.hiddenBefore(pos, open, hiddenRock).toLongArray();
                exposureByOpening.put(opening, candidates);
            }
            for (long key : candidates) {
                if (exposureReferences.addTo(key, 1) == 0 && !plannedOpenings.contains(key)) gain++;
            }
        }

        private void removeOpening(long opening) {
            for (long key : exposureByOpening.get(opening)) {
                if (exposureReferences.addTo(key, -1) == 1) {
                    exposureReferences.remove(key);
                    if (!plannedOpenings.contains(key)) gain--;
                }
            }
            plannedOpenings.remove(opening);
            if (exposureReferences.containsKey(opening)) gain++;
        }
    }
}

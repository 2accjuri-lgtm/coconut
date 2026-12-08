package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.BiFunction;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntBiFunction;
import java.util.function.ToIntFunction;

/** Ranks complete mining opportunities, including the cost of reaching the first useful block. */
final class AncientExcavationPlanner {
    static final int LOW_Y = 13;
    static final int HIGH_Y = 20;
    static final int TRANSIT_LOW_Y = LOW_Y - 3;
    static final int TRANSIT_HIGH_Y = HIGH_Y + 4;
    private static final Direction[] DIRECTIONS = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int[] HEIGHTS = {0, -1, 1};
    private static final int CUT_LENGTH = 8;
    private static final int SETUP_COST = 6;

    record Job(List<BlockPos> access, AncientRoutePlanner.Plan cut, BlockPos entrance, int accessCost,
               boolean openAccess, int rankingCost) {
        int cost() {
            return SETUP_COST + accessCost + cut.cost() + rankingCost;
        }
    }

    private record Node(BlockPos pos, Node previous, int cost, int steps, int digCost) {
        List<BlockPos> path() {
            var result = new ArrayDeque<BlockPos>();
            for (Node node = this; node.previous != null; node = node.previous) result.addFirst(node.pos);
            return List.copyOf(result);
        }
    }

    private AncientExcavationPlanner() {}

    static Job select(BlockPos start, Direction heading, ToIntBiFunction<BlockPos, BlockPos> edge,
                      LongPredicate open, LongPredicate hidden, Predicate<BlockPos> canApproach,
                      ToIntFunction<AncientRoutePlanner.Plan> footprintCost) {
        var local = new Node(start, null, 0, 0, 0);
        Job best = bestCut(local, null, heading, edge, open, hidden, footprintCost);
        if (best != null && best.cut.gain() >= 5 * best.cut.steps().size()
            && best.rankingCost == 0) return best;

        int nodeLimit = best == null ? 480 : 128;
        int range = best == null ? 28 : 10;
        return search(local, best, heading, edge, open, hidden, canApproach, footprintCost, range, nodeLimit, false);
    }

    /** Looks beyond depleted terrain while keeping the eventual excavation in the mining band. */
    static Job relocate(BlockPos start, Direction heading, ToIntBiFunction<BlockPos, BlockPos> edge,
                        LongPredicate open, LongPredicate hidden, Predicate<BlockPos> canApproach,
                        ToIntFunction<AncientRoutePlanner.Plan> footprintCost) {
        return search(new Node(start, null, 0, 0, 0), null, heading, edge, open, hidden, canApproach,
            footprintCost, 44, 950, true);
    }

    private static Job search(Node local, Job best, Direction heading, ToIntBiFunction<BlockPos, BlockPos> edge,
                              LongPredicate open, LongPredicate hidden, Predicate<BlockPos> canApproach,
                              ToIntFunction<AncientRoutePlanner.Plan> footprintCost, int range, int nodeLimit, boolean relocate) {
        int minY = relocate ? TRANSIT_LOW_Y : LOW_Y;
        int maxY = relocate ? TRANSIT_HIGH_Y : HIGH_Y;
        var queue = new PriorityQueue<Node>(Comparator.comparingInt(Node::cost));
        var cheapest = new HashMap<BlockPos, Node>();
        enqueue(queue, cheapest, local);
        int expanded = 0;
        while (!queue.isEmpty() && expanded < nodeLimit) {
            Node at = queue.remove();
            if (cheapest.get(at.pos) != at) continue;
            expanded++;
            if (at.steps > 0 && at.pos.getY() >= LOW_Y && at.pos.getY() <= HIGH_Y && canApproach.test(at.pos)) {
                best = bestCut(at, best, heading, edge, open, hidden, footprintCost);
            }
            if (at.steps == range) continue;
            for (Direction side : DIRECTIONS) {
                for (int dy : HEIGHTS) {
                    BlockPos next = at.pos.offset(side).up(dy);
                    if (next.getY() < minY || next.getY() > maxY || next.equals(local.pos)) continue;
                    int step = edge.applyAsInt(at.pos, next);
                    if (step < 1) continue;
                    int digCost = at.digCost + step - 1;
                    // A long relocation may have a few short barriers along the route, even after an open stretch.
                    if (relocate ? digCost > 14 : step > 1 && (at.steps >= 3 || at.cost >= 18)) continue;
                    int cost = at.cost + step + 2 + Math.abs(dy);
                    if (cost > 3 * range + (relocate ? 18 : 4)) continue;
                    enqueue(queue, cheapest, new Node(next, at, cost, at.steps + 1, digCost));
                }
            }
        }
        return best;
    }

    private static Job bestCut(Node at, Job best, Direction heading,
                               ToIntBiFunction<BlockPos, BlockPos> edge, LongPredicate open, LongPredicate hidden,
                               ToIntFunction<AncientRoutePlanner.Plan> footprintCost) {
        int heightCost = 8 * AncientRockSearch.preferredDistance(at.pos.getY());
        for (Direction direction : DIRECTIONS) {
            var cut = AncientRockSearch.cut(at.pos, direction, CUT_LENGTH, edge, open, hidden);
            if (cut == null) continue;
            int overlapCost = footprintCost.applyAsInt(cut);
            if (overlapCost < 0) continue;
            int penalty = heightCost + overlapCost;
            int cost = SETUP_COST + at.cost + cut.cost() + penalty + AncientRoutePlanner.turnCost(heading, direction);
            if (best == null || AncientCoverage.betterRate(cut.gain(), cost,
                best.cut.gain(), best.cost() + AncientRoutePlanner.turnCost(heading, best.cut.heading()))) {
                best = new Job(at.path(), cut, at.pos, at.cost, at.digCost == 0, penalty);
            }
        }
        return best;
    }

    /** Finds the next safe segment toward the band, allowing a short sideways detour around cliffs. */
    static List<BlockPos> towardBand(BlockPos start, ToIntBiFunction<BlockPos, BlockPos> edge, Predicate<BlockPos> canStop) {
        return towardBand(start, edge, (from, side) -> null, canStop, 10, 180, 36);
    }

    static List<BlockPos> detourTowardBand(BlockPos start, ToIntBiFunction<BlockPos, BlockPos> edge, Predicate<BlockPos> canStop) {
        return towardBand(start, edge, (from, side) -> null, canStop, 22, 440, 76);
    }

    static List<BlockPos> recoverDescent(BlockPos start, ToIntBiFunction<BlockPos, BlockPos> edge,
                                         BiFunction<BlockPos, Direction, BlockPos> openDrop, Predicate<BlockPos> canStop) {
        return towardBand(start, edge, openDrop, canStop, 26, 650, 96);
    }

    private static List<BlockPos> towardBand(BlockPos start, ToIntBiFunction<BlockPos, BlockPos> edge,
                                            BiFunction<BlockPos, Direction, BlockPos> openDrop, Predicate<BlockPos> canStop,
                                            int stepLimit, int nodeLimit, int costLimit) {
        var queue = new PriorityQueue<Node>(Comparator.comparingInt(Node::cost));
        var cheapest = new HashMap<BlockPos, Node>();
        enqueue(queue, cheapest, new Node(start, null, 0, 0, 0));
        int startHeight = AncientRockSearch.preferredDistance(start.getY());
        Node best = null;
        int bestProgress = 0;
        int expanded = 0;
        while (!queue.isEmpty() && expanded < nodeLimit) {
            Node at = queue.remove();
            if (cheapest.get(at.pos) != at) continue;
            expanded++;
            int progress = startHeight - AncientRockSearch.preferredDistance(at.pos.getY());
            if (progress > 0 && canStop.test(at.pos)
                && (best == null || AncientCoverage.betterRate(progress, at.cost, bestProgress, best.cost))) {
                best = at;
                bestProgress = progress;
            }
            if (progress == startHeight || at.steps >= stepLimit) continue;
            for (Direction side : DIRECTIONS) {
                BlockPos landing = openDrop.apply(at.pos, side);
                if (landing != null && at.cost + 5 <= costLimit) {
                    enqueue(queue, cheapest, new Node(landing, at, at.cost + 5, at.steps + 1, at.digCost));
                }
                for (int dy : HEIGHTS) {
                    BlockPos next = at.pos.offset(side).up(dy);
                    if (AncientRockSearch.preferredDistance(next.getY()) > startHeight + 1) continue;
                    int step = edge.applyAsInt(at.pos, next);
                    if (step < 1) continue;
                    int cost = at.cost + step + 2;
                    if (cost > costLimit) continue;
                    enqueue(queue, cheapest, new Node(next, at, cost, at.steps + 1, at.digCost + step - 1));
                }
            }
        }
        return best == null ? List.of() : best.path();
    }

    private static void enqueue(PriorityQueue<Node> queue, Map<BlockPos, Node> cheapest, Node candidate) {
        Node old = cheapest.get(candidate.pos);
        if (old != null && old.cost <= candidate.cost) return;
        cheapest.put(candidate.pos, candidate);
        queue.add(candidate);
    }
}

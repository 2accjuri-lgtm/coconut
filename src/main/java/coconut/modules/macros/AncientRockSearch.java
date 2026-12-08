package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.LongPredicate;
import java.util.function.ToIntBiFunction;

final class AncientRockSearch {
    static final int PREFERRED_MIN_Y = 14;
    static final int PREFERRED_MAX_Y = 16;
    private static final Direction[] DIRECTIONS = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int[] STEP_HEIGHTS = {0, 1, -1};
    private static final int MIN_COLUMNS = 2;
    private static final int MIN_GAIN = 10;

    private AncientRockSearch() {}

    static int preferredDistance(int y) {
        return Math.abs(y - Math.clamp(y, PREFERRED_MIN_Y, PREFERRED_MAX_Y));
    }

    static List<BlockPos> returnFromBranch(BlockPos feet, BlockPos entrance, Direction side, int depth,
                                           ToIntBiFunction<BlockPos, BlockPos> edge) {
        int distance = entrance.getManhattanDistance(feet);
        if (distance > depth || !entrance.offset(side, distance).equals(feet)) return List.of();
        List<BlockPos> walk = new ArrayList<>(distance);
        BlockPos at = feet;
        while (!at.equals(entrance)) {
            BlockPos next = at.offset(side.getOpposite());
            if (edge.applyAsInt(at, next) != 1) return List.of();
            walk.add(next);
            at = next;
        }
        return walk;
    }

    static AncientRoutePlanner.Plan cut(BlockPos start, Direction direction, int limit,
                                       ToIntBiFunction<BlockPos, BlockPos> edge, LongPredicate open, LongPredicate hidden) {
        return cut(start, direction, limit, MIN_GAIN, edge, open, hidden);
    }

    static AncientRoutePlanner.Plan cut(BlockPos start, Direction direction, int limit, int minGain,
                                       ToIntBiFunction<BlockPos, BlockPos> edge, LongPredicate open, LongPredicate hidden) {
        List<BlockPos> steps = new ArrayList<>();
        BlockPos at = start;
        int cost = 0;
        int solidColumns = 0;
        for (int i = 0; i < limit; i++) {
            BlockPos next = at.offset(direction);
            boolean openFeet = open.test(next.asLong());
            boolean openHead = open.test(next.up().asLong());
            // A stepped entrance can be half open, provided there's a solid seam behind it.
            if (openFeet && openHead || i > 0 && (openFeet || openHead)) break;
            int stepCost = edge.applyAsInt(at, next);
            if (stepCost < 0) break;
            if (!openFeet && !openHead) solidColumns++;
            cost += stepCost;
            steps.add(next);
            at = next;
        }
        if (solidColumns < MIN_COLUMNS) return null;
        int gain = AncientCoverage.corridorGain(steps, open, hidden);
        if (gain < minGain || gain < steps.size() * 3) return null;
        return new AncientRoutePlanner.Plan(List.copyOf(steps), direction, cost, gain);
    }

    record Approach(List<BlockPos> walk, AncientRoutePlanner.Plan cut, int travelCost) {}

    static boolean worthSideCut(AncientRoutePlanner.Plan side, int penalty, int forwardGain, int forwardCost) {
        // Turning into the wall and back costs time even if neither cut requires walking.
        return AncientCoverage.betterRate(side.gain(), side.cost() + penalty + 3, forwardGain, forwardCost);
    }
    private record Node(BlockPos position, int steps, int travelCost) {}

    static Approach find(BlockPos start, int radius, int maxNodes, int minY, int maxY,
                         ToIntBiFunction<BlockPos, BlockPos> edge, LongPredicate open, LongPredicate hidden) {
        return find(start, radius, maxNodes, minY, maxY, 3 * radius, false, edge, open, hidden);
    }

    static Approach findPreferred(BlockPos start, int minY, int maxY,
                                  ToIntBiFunction<BlockPos, BlockPos> edge, LongPredicate open, LongPredicate hidden) {
        return find(start, 5, 120, minY, maxY, 30, true, edge, open, hidden);
    }

    private static Approach find(BlockPos start, int radius, int maxNodes, int minY, int maxY, int maxTravelCost,
                                 boolean allowStepsThroughRock, ToIntBiFunction<BlockPos, BlockPos> edge,
                                 LongPredicate open, LongPredicate hidden) {
        var queue = new ArrayDeque<Node>();
        var previous = new HashMap<BlockPos, BlockPos>();
        queue.add(new Node(start, 0, 0));
        previous.put(start, start);
        BlockPos end = null;
        AncientRoutePlanner.Plan best = null;
        int bestCost = 0;
        int bestTravel = 0;
        while (!queue.isEmpty()) {
            var node = queue.removeFirst();
            var feet = node.position();
            int heightDistance = preferredDistance(feet.getY());
            for (Direction side : DIRECTIONS) {
                if (node.steps() > 0 && (!allowStepsThroughRock || heightDistance == 0)) {
                    var candidate = cut(feet, side, 8, edge, open, hidden);
                    if (candidate != null) {
                        int cost = candidate.cost() + node.travelCost() + 3 * heightDistance;
                        int bestHeightDistance = end == null ? Integer.MAX_VALUE : preferredDistance(end.getY());
                        if (heightDistance < bestHeightDistance || heightDistance == bestHeightDistance
                            && AncientCoverage.betterRate(candidate.gain(), cost, best.gain(), bestCost)) {
                            best = candidate;
                            bestCost = cost;
                            bestTravel = node.travelCost();
                            end = feet;
                        }
                    }
                }
                if (node.steps() >= radius) continue;
                for (int dy : STEP_HEIGHTS) {
                    BlockPos next = feet.offset(side).up(dy);
                    if (previous.size() >= maxNodes || next.getY() < minY || next.getY() > maxY
                        || previous.containsKey(next)) continue;
                    if (allowStepsThroughRock && preferredDistance(next.getY()) > heightDistance) continue;
                    int stepCost = edge.applyAsInt(feet, next);
                    if (stepCost < 1 || !allowStepsThroughRock && stepCost != 1) continue;
                    int travel = node.travelCost() + stepCost + 2;
                    if (travel > maxTravelCost) continue;
                    previous.put(next, feet);
                    queue.addLast(new Node(next, node.steps() + 1, travel));
                }
            }
        }
        if (best == null) return null;
        ArrayDeque<BlockPos> walk = new ArrayDeque<>();
        for (BlockPos p = end; !p.equals(start); p = previous.get(p)) walk.addFirst(p);
        return new Approach(List.copyOf(walk), best, bestTravel);
    }
}

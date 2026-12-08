package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntBiFunction;
import java.util.function.ToIntFunction;

final class AncientFinderApproach {
    private static final Direction[] DIRECTIONS = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int[] STEP_HEIGHTS = {0, -1, 1};
    private static final int NEAR_ACCESS_COST = 36;
    private static final int NEAR_ACCESS_STEPS = 8;
    private static final int NODE_LIMIT = 240;
    private static final int PASSAGE_NODE_LIMIT = 630;
    private static final int GOAL_LIMIT = 4;
    private static final int MIN_TRAVEL_COST = 3;
    private static final int MAX_COVERAGE_CREDIT = 24;
    private static final int PASSAGE_BUDGET = 240;
    private static final int ENTRANCE_SPACING = 5;

    record Plan(Box box, List<BlockPos> steps, BlockPos entrance, AncientRoutePlanner.Plan cut, int accessCost,
                boolean openAccess, int footprintCost, int approachGain) {
        int cost() {
            return 6 + accessCost + cut.cost() + footprintCost + 3 * AncientRockSearch.preferredDistance(entrance.getY());
        }

        boolean worthTaking(AncientExcavationPlanner.Job other) {
            return other == null || nearby()
                || AncientCoverage.betterRate(2 * gain(), cost(), other.cut().gain(), other.cost());
        }

        private int gain() {
            return cut.gain() + approachGain;
        }

        boolean betterThan(Plan previous) {
            return previous == null || AncientCoverage.betterRate(gain(), cost(), previous.gain(), previous.cost());
        }

        boolean nearby() {
            return steps.size() <= NEAR_ACCESS_STEPS && accessCost <= NEAR_ACCESS_COST;
        }
    }

    private record Node(BlockPos cell, Node previous, int cost, int guidedCost, int estimate, boolean open) {}

    private AncientFinderApproach() {}

    static int travelLimit(int budget) {
        return budget + maxCoverageCredit(budget);
    }

    private static int maxCoverageCredit(int budget) {
        return Math.min(MAX_COVERAGE_CREDIT, budget / 2);
    }

    static Plan find(BlockPos start, int preferredY, Box box, int budget, ToIntBiFunction<BlockPos, BlockPos> edge,
                     LongPredicate open, LongPredicate hidden, Predicate<BlockPos> canApproach,
                     ToIntFunction<AncientRoutePlanner.Plan> footprintCost) {
        return find(start, preferredY, box, budget, edge, (from, side) -> null, open, hidden, canApproach, footprintCost, false);
    }

    static Plan findAlongPassages(BlockPos start, int preferredY, Box box, ToIntBiFunction<BlockPos, BlockPos> edge,
                                  BiFunction<BlockPos, Direction, BlockPos> openDrop, LongPredicate open,
                                  LongPredicate hidden, Predicate<BlockPos> canApproach,
                                  ToIntFunction<AncientRoutePlanner.Plan> footprintCost) {
        ToIntBiFunction<BlockPos, BlockPos> passageEdge = (from, to) -> {
            int cost = edge.applyAsInt(from, to);
            BlockPos closest = AncientMiningPlan.entry(box, to, to.getY());
            return cost <= 1 || to.getManhattanDistance(closest) <= 3 ? cost : -1;
        };
        return find(start, preferredY, box, PASSAGE_BUDGET, passageEdge, openDrop, open, hidden, canApproach, footprintCost, true);
    }

    private static Plan find(BlockPos start, int preferredY, Box box, int budget, ToIntBiFunction<BlockPos, BlockPos> edge,
                             BiFunction<BlockPos, Direction, BlockPos> openDrop, LongPredicate open,
                             LongPredicate hidden, Predicate<BlockPos> canApproach,
                             ToIntFunction<AncientRoutePlanner.Plan> footprintCost, boolean alongPassages) {
        if (budget <= 0) return null;
        int limit = travelLimit(budget);
        LongPredicate hiddenInBox = key -> hidden.test(key) && AncientMiningPlan.containsBlock(box, BlockPos.fromLong(key));
        ToIntBiFunction<BlockPos, BlockPos> inBoxEdge =
            (from, to) -> AncientMiningPlan.containsStand(box, to) ? edge.applyAsInt(from, to) : -1;
        var goals = new LinkedHashMap<BlockPos, AncientRoutePlanner.Plan>();
        for (BlockPos entrance : entrances(start, preferredY, box, alongPassages)) {
            if (lowerBound(start, entrance) > limit || !entrance.equals(start) && !canApproach.test(entrance)) continue;
            var cut = cutFrom(entrance, inBoxEdge, open, hiddenInBox, footprintCost);
            if (cut != null) goals.put(entrance, cut);
        }
        if (goals.isEmpty()) return null;
        if (goals.containsKey(start)) {
            var cut = goals.get(start);
            return new Plan(box, List.of(), start, cut, 0, true, footprintCost.applyAsInt(cut), 0);
        }

        Plan direct = null;
        for (var entry : goals.entrySet()) {
            BlockPos entrance = entry.getKey();
            if (entrance.getY() != start.getY()) continue;
            var path = AncientCoverage.direct(start, entrance, limit, (from, to) -> {
                int step = edge.applyAsInt(from, to);
                return step < 1 ? -1 : step + 2;
            });
            if (path == null) continue;
            var cut = entry.getValue();
            var plan = score(box, path.steps(), entrance, cut, path.cost(), path.cost() == MIN_TRAVEL_COST * path.steps().size(),
                budget, open, hidden, footprintCost);
            if (plan != null && plan.betterThan(direct)) direct = plan;
        }
        if (direct != null && direct.nearby() && (direct.steps().size() <= 3 || direct.approachGain() >= 5 * direct.steps().size())) {
            return direct;
        }
        return search(start, box, budget, edge, openDrop, goals, direct, open, hidden, footprintCost,
            alongPassages ? PASSAGE_NODE_LIMIT : NODE_LIMIT);
    }

    private static Plan score(Box box, List<BlockPos> steps, BlockPos entrance, AncientRoutePlanner.Plan cut,
                              int accessCost, boolean openAccess, int budget, LongPredicate open, LongPredicate hidden,
                              ToIntFunction<AncientRoutePlanner.Plan> footprintCost) {
        int approachGain = 0;
        if (!openAccess) {
            var combined = new ArrayList<>(steps);
            combined.addAll(cut.steps());
            approachGain = Math.max(0, AncientCoverage.corridorGain(combined, open, hidden)
                - AncientCoverage.corridorGain(cut.steps(), open, hidden));
        }
        if (accessCost > budget + Math.min(maxCoverageCredit(budget), approachGain / 2)) return null;
        return new Plan(box, steps, entrance, cut, accessCost, openAccess, footprintCost.applyAsInt(cut), approachGain);
    }

    private static AncientRoutePlanner.Plan cutFrom(BlockPos entrance, ToIntBiFunction<BlockPos, BlockPos> edge,
                                                     LongPredicate open, LongPredicate hidden,
                                                     ToIntFunction<AncientRoutePlanner.Plan> footprintCost) {
        AncientRoutePlanner.Plan best = null;
        int bestCost = 0;
        for (Direction side : DIRECTIONS) {
            var cut = AncientRockSearch.cut(entrance, side, 6, edge, open, hidden);
            if (cut == null) continue;
            int penalty = footprintCost.applyAsInt(cut);
            if (penalty < 0) continue;
            int cost = cut.cost() + penalty;
            if (best == null || AncientCoverage.betterRate(cut.gain(), cost, best.gain(), bestCost)) {
                best = cut;
                bestCost = cost;
            }
        }
        return best;
    }

    private static Set<BlockPos> entrances(BlockPos start, int preferredY, Box box, boolean alongPassages) {
        var cells = new LinkedHashSet<>(AncientMiningPlan.entrances(box, start, preferredY));
        BlockPos at = AncientMiningPlan.entry(box, start, preferredY);
        for (int offset : new int[] {2, -2, 4, -4}) {
            for (BlockPos candidate : List.of(at.add(offset, 0, 0), at.add(0, 0, offset))) {
                if (AncientMiningPlan.containsStand(box, candidate)) cells.add(candidate);
            }
        }
        // A safe staircase can reach a layer other than the player's level or the preferred level.
        var horizontal = List.copyOf(cells);
        for (int y = (int) box.minY; y <= (int) box.maxY - 2; y++) {
            for (BlockPos cell : horizontal) cells.add(new BlockPos(cell.getX(), y, cell.getZ()));
        }
        if (alongPassages) {
            int minX = (int) box.minX, maxX = (int) box.maxX - 1;
            int minZ = (int) box.minZ, maxZ = (int) box.maxZ - 1;
            int low = Math.max((int) box.minY, AncientRockSearch.PREFERRED_MIN_Y);
            int high = Math.min((int) box.maxY - 2, AncientRockSearch.PREFERRED_MAX_Y);
            for (int y = low; y <= high; y++) {
                for (int x = minX; x <= maxX; x += ENTRANCE_SPACING) {
                    cells.add(new BlockPos(x, y, minZ));
                    cells.add(new BlockPos(x, y, maxZ));
                }
                for (int z = minZ; z <= maxZ; z += ENTRANCE_SPACING) {
                    cells.add(new BlockPos(minX, y, z));
                    cells.add(new BlockPos(maxX, y, z));
                }
            }
        }
        return cells;
    }

    private static Plan search(BlockPos start, Box box, int budget, ToIntBiFunction<BlockPos, BlockPos> edge,
                               BiFunction<BlockPos, Direction, BlockPos> openDrop,
                               Map<BlockPos, AncientRoutePlanner.Plan> goals, Plan best, LongPredicate open, LongPredicate hidden,
                               ToIntFunction<AncientRoutePlanner.Plan> footprintCost, int nodeLimit) {
        int limit = travelLimit(budget);
        var pending = new PriorityQueue<Node>(Comparator.comparingInt(Node::estimate).thenComparingInt(Node::cost));
        var visited = new HashMap<BlockPos, Node>();
        var credits = new HashMap<BlockPos, Integer>();
        var initial = new Node(start, null, 0, 0, estimate(start, goals.keySet()), true);
        pending.add(initial);
        visited.put(start, initial);
        int expanded = 0;
        int scoredGoals = 0;
        while (!pending.isEmpty() && expanded < nodeLimit) {
            Node at = pending.remove();
            if (at != visited.get(at.cell)) continue;
            expanded++;
            var cut = goals.get(at.cell);
            if (cut != null) {
                var steps = new ArrayDeque<BlockPos>();
                for (Node node = at; node.previous != null; node = node.previous) steps.addFirst(node.cell);
                var plan = score(box, List.copyOf(steps), at.cell, cut, at.cost, at.open, budget, open, hidden, footprintCost);
                if (plan != null && plan.betterThan(best)) best = plan;
                if (plan != null && ++scoredGoals >= GOAL_LIMIT) return best;
            }
            for (Direction side : DIRECTIONS) {
                for (int dy : STEP_HEIGHTS) {
                    BlockPos next = at.cell.offset(side).up(dy);
                    if (!transitHeight(next)) continue;
                    int step = edge.applyAsInt(at.cell, next);
                    if (step < 1) continue;
                    int credit = step > 1 ? credits.computeIfAbsent(next, cell ->
                        Math.min(3, AncientCoverage.corridorGain(List.of(cell), open, hidden) / 2)) : 0;
                    enqueue(at, next, step + 2 + Math.abs(dy), Math.min(credit, step - 1), step == 1,
                        goals.keySet(), limit, visited, pending);
                }
                BlockPos landing = openDrop.apply(at.cell, side);
                if (landing != null && transitHeight(landing)) {
                    enqueue(at, landing, 3 + at.cell.getY() - landing.getY(), 0, true, goals.keySet(), limit, visited, pending);
                }
            }
        }
        return best;
    }

    private static boolean transitHeight(BlockPos cell) {
        return cell.getY() >= AncientExcavationPlanner.TRANSIT_LOW_Y && cell.getY() <= AncientExcavationPlanner.TRANSIT_HIGH_Y;
    }

    private static void enqueue(Node at, BlockPos next, int effort, int credit, boolean open, Set<BlockPos> goals,
                                int limit, Map<BlockPos, Node> visited, PriorityQueue<Node> pending) {
        int cost = at.cost + effort;
        int guidedCost = at.guidedCost + effort - credit;
        int remaining = estimate(next, goals);
        if (cost + remaining > limit) return;
        var previous = visited.get(next);
        if (previous != null && (guidedCost > previous.guidedCost
            || guidedCost == previous.guidedCost && cost >= previous.cost)) return;
        var node = new Node(next, at, cost, guidedCost, guidedCost + remaining, at.open && open);
        visited.put(next, node);
        pending.add(node);
    }

    private static int estimate(BlockPos from, Set<BlockPos> goals) {
        int best = Integer.MAX_VALUE;
        for (BlockPos to : goals) best = Math.min(best, lowerBound(from, to));
        return best;
    }

    private static int lowerBound(BlockPos from, BlockPos to) {
        int horizontal = Math.abs(to.getX() - from.getX()) + Math.abs(to.getZ() - from.getZ());
        return MIN_TRAVEL_COST * Math.max(horizontal, Math.abs(to.getY() - from.getY()));
    }
}

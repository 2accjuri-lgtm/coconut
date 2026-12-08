package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongPredicate;
import java.util.function.ToIntBiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientRoutePlannerTest {
    private static final BlockPos START = new BlockPos(-7, 15, 5);

    @Test
    void crossesTwoAlreadyOpenCellsToReachProductiveRockBeyondTheWall() {
        Set<Long> air = new HashSet<>();
        for (int x = 0; x <= 2; x++) {
            air.add(START.east(x).asLong());
            air.add(START.east(x).up().asLong());
        }
        var plan = AncientRoutePlanner.choose(START, Direction.EAST, 8, 8,
            (from, next) -> next.getZ() == START.getZ() && next.getX() > START.getX()
                && next.getX() <= START.getX() + 6 ? air.contains(next.asLong()) ? 1 : 5 : -1,
            air::contains, key -> !air.contains(key) && !AncientCoverage.visibleFrom(BlockPos.fromLong(key), air::contains));
        assertNotNull(plan);
        assertEquals(Direction.EAST, plan.heading());
        assertEquals(List.of(START.east(), START.east(2)), plan.steps().subList(0, 2));
        assertTrue(plan.steps().size() > 2);
        assertTrue(plan.gain() >= 8);
    }

    @Test
    void followsAProductiveCornerWithoutCrossingUnsafeCells() {
        var corner = START.east();
        var afterTurn = corner.north();
        var end = afterTurn.north();
        List<BlockPos> corridor = List.of(corner, afterTurn, end);
        Set<Long> fresh = Set.of(afterTurn.west().asLong(), end.west().asLong(), end.east().asLong());
        var plan = AncientRoutePlanner.choose(START, Direction.EAST, 9, 3,
            (from, next) -> corridor.contains(next) ? 5 : -1, key -> false, fresh::contains);
        assertNotNull(plan);
        assertEquals(corridor, plan.steps());
        assertEquals(17 + AncientRoutePlanner.ROUTE_START_COST, plan.cost());
        assertEquals(3, plan.gain());
    }

    @Test
    void chargesAWallCutOnceAndExcludesCellsThatTheRouteRemoves() {
        var first = START.east();
        var second = first.east();
        var visibleFromBoth = second.east();
        Set<Long> candidates = Set.of(visibleFromBoth.asLong(), second.up().asLong(), second.up().north().asLong(),
            second.up().south().asLong());
        var plan = AncientRoutePlanner.choose(START, Direction.EAST, 9, 3,
            (from, next) -> next.equals(first) || next.equals(second) ? 5 : -1, key -> false, candidates::contains);
        assertNotNull(plan);
        assertEquals(List.of(first, second), plan.steps());
        assertEquals(3, plan.gain());
        assertNull(AncientRoutePlanner.choose(START, Direction.EAST, 9, 4,
            (from, next) -> next.equals(first) || next.equals(second) ? 5 : -1, key -> false, candidates::contains));
    }

    @Test
    void selectsTheBestExposureRateInsteadOfMaximizingBlocksRemoved() {
        var east = START.east();
        var east2 = east.east();
        var north = START.north();
        var north2 = north.north();
        var north3 = north2.north();
        Set<Long> fresh = Set.of(east.south().asLong(), east2.south().asLong(), east.up().south().asLong(),
            east2.up().south().asLong(), north3.north(2).asLong(), north3.east().asLong(), north3.up().east().asLong(),
            north3.west().asLong(), north3.up().west().asLong());
        var plan = AncientRoutePlanner.choose(START, Direction.EAST, 9, 3,
            (from, next) -> next.equals(east) || next.equals(east2) ? 2
                : next.equals(north) || next.equals(north2) || next.equals(north3) ? 15 : -1,
            key -> false, fresh::contains);
        assertNotNull(plan);
        assertEquals(List.of(east, east2), plan.steps());
        assertEquals(4, plan.gain());
        assertEquals(4 + AncientRoutePlanner.ROUTE_START_COST, plan.cost());
    }

    @Test
    void continuesAStraightProductiveRouteInsteadOfRepeatedlyPayingTheSetupCost() {
        var plan = AncientRoutePlanner.choose(START, Direction.EAST, 8, 8,
            (from, next) -> next.getZ() == START.getZ() && next.getX() > START.getX() ? 5 : -1,
            key -> false, key -> true);
        assertNotNull(plan);
        assertTrue(plan.steps().size() >= 4, () -> "Route ended after " + plan.steps().size() + " steps");
    }

    @Test
    void skipsUnproductiveOpenRoutesAndKeepsTheSearchBounded() {
        var tried = new HashSet<BlockPos>();
        var plan = AncientRoutePlanner.choose(START, null, 1_000, 1, (from, next) -> {
            tried.add(next);
            return 1;
        }, key -> true, key -> true);
        assertNull(plan);
        assertTrue(tried.stream().allMatch(pos -> pos.getManhattanDistance(START) <= 3));
    }

    @Test
    void uncoversMoreRockUnderTheSameBudgetInAnOffsetPocketFixture() {
        int budget = 36;
        int previous = playOffsetPocket(budget, false);
        int revised = playOffsetPocket(budget, true);
        assertTrue(previous > 0);
        assertTrue(revised > previous * 2, () -> "Previous exposure " + previous + ", revised " + revised);
    }

    private static int playOffsetPocket(int budget, boolean revised) {
        Set<BlockPos> corridor = new HashSet<>();
        Set<Long> open = new HashSet<>();
        for (int x = 0; x <= 2; x++) {
            BlockPos cell = START.east(x);
            corridor.add(cell);
            open.add(cell.asLong());
            open.add(cell.up().asLong());
        }
        for (int z = 1; z <= 8; z++) corridor.add(START.east(2).north(z));
        for (int z = 1; z <= 4; z++) corridor.add(START.south(z));

        Set<Long> exposed = new HashSet<>();
        LongPredicate hidden = key -> {
            BlockPos pos = BlockPos.fromLong(key);
            boolean inRock = pos.getY() >= 13 && pos.getY() <= 18
                && pos.getX() >= START.getX() - 3 && pos.getX() <= START.getX() + 5
                && pos.getZ() >= START.getZ() - 10 && pos.getZ() <= START.getZ() + 5;
            boolean useful = pos.getZ() < START.getZ() || pos.getY() >= 16;
            return inRock && useful && !open.contains(key) && !exposed.contains(key)
                && !AncientCoverage.visibleFrom(pos, open::contains);
        };
        ToIntBiFunction<BlockPos, BlockPos> edge = (from, next) -> {
            if (!corridor.contains(next)) return -1;
            return open.contains(next.asLong()) ? 1 : 5;
        };
        BlockPos at = START;
        Direction heading = Direction.EAST;
        while (budget > 0) {
            AncientRoutePlanner.Plan plan = revised
                ? AncientRoutePlanner.choose(at, heading, 6, 8, edge, open::contains, hidden)
                : previousPlan(at, heading, edge, open::contains, hidden);
            if (plan == null) break;
            for (BlockPos step : plan.steps()) {
                Direction nextHeading = direction(at, step);
                int cost = edge.applyAsInt(at, step) + AncientRoutePlanner.turnCost(heading, nextHeading);
                if (cost > budget) return exposed.size();
                budget -= cost;
                var newlyVisible = AncientCoverage.hiddenBefore(step, open::contains, hidden);
                newlyVisible.addAll(AncientCoverage.hiddenBefore(step.up(), open::contains, hidden));
                open.add(step.asLong());
                open.add(step.up().asLong());
                for (long key : newlyVisible) if (!open.contains(key)) exposed.add(key);
                at = step;
                heading = nextHeading;
            }
        }
        return exposed.size();
    }

    private static AncientRoutePlanner.Plan previousPlan(BlockPos at, Direction heading,
                                                          ToIntBiFunction<BlockPos, BlockPos> edge,
                                                          LongPredicate open, LongPredicate hidden) {
        AncientRoutePlanner.Plan best = null;
        for (Direction direction : new Direction[] {Direction.EAST, Direction.NORTH, Direction.WEST, Direction.SOUTH}) {
            var branch = AncientCoverage.bestBranch(at, new Direction[] {direction}, 4, 8, edge, open, hidden);
            if (branch == null) continue;
            int cost = branch.cost() + AncientRoutePlanner.turnCost(heading, direction);
            if (best == null || AncientCoverage.betterRate(branch.gain(), cost, best.gain(), best.cost())) {
                best = new AncientRoutePlanner.Plan(branch.steps(), direction, cost, branch.gain());
            }
        }
        return best;
    }

    private static Direction direction(BlockPos from, BlockPos to) {
        for (Direction direction : new Direction[] {Direction.EAST, Direction.NORTH, Direction.WEST, Direction.SOUTH}) {
            if (from.offset(direction).equals(to)) return direction;
        }
        throw new AssertionError("Route contains nonadjacent steps");
    }
}

package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientCoverageTest {
    @Test
    void countsOnlyPreviouslyHiddenRockFromAnOpeningThatStaysOpen() {
        var oldTunnel = new BlockPos(0, 15, 0);
        var wall = oldTunnel.east();
        var alreadyVisible = wall.east();
        var newlyVisible = wall.east(2);
        var open = new HashSet<Long>(List.of(oldTunnel.asLong()));
        var rock = new HashSet<Long>(List.of(wall.asLong(), alreadyVisible.asLong(), newlyVisible.asLong()));
        var known = new HashSet<Long>();
        var before = AncientCoverage.hiddenBefore(wall, open::contains, key -> rock.contains(key)
            && !AncientCoverage.visibleFrom(BlockPos.fromLong(key), open::contains));
        assertFalse(before.contains(alreadyVisible.asLong()));
        assertTrue(before.contains(newlyVisible.asLong()));
        assertEquals(0, AncientCoverage.confirmExposure(wall, before, open::contains, rock::contains, known::add));
        open.add(wall.asLong());
        assertEquals(1, AncientCoverage.confirmExposure(wall, before, open::contains, rock::contains, known::add));
        assertEquals(0, AncientCoverage.confirmExposure(wall, before, open::contains, rock::contains, known::add));
        assertEquals(0, AncientCoverage.confirmExposure(wall, before, open::contains, key -> false, key -> true));
        assertTrue(AncientCoverage.hiddenBefore(wall, open::contains, rock::contains).isEmpty());
    }

    @Test
    void aLongerRouteWinsWhenItExposesMoreFreshRockPerCost() {
        assertTrue(AncientCoverage.betterRate(24, 8, 4, 2));
        assertFalse(AncientCoverage.betterRate(30, 20, 4, 2));
        assertTrue(AncientCoverage.betterRate(12, 6, 4, 2));
    }

    @Test
    void countsOnlyTheWallAndOneBlockBehindItWithoutDoubleCounting() {
        var seen = new HashSet<Long>();
        var opening = new BlockPos(-8, 15, 5);
        assertEquals(12, AncientCoverage.fromOpening(opening, seen::add));
        assertEquals(0, AncientCoverage.fromOpening(opening, seen::add));
        assertTrue(seen.contains(opening.east(2).asLong()));
        assertFalse(seen.contains(opening.east(3).asLong()));
        assertFalse(seen.contains(opening.east().north().asLong()));
    }

    @Test
    void twoNormalTunnelStripsExposeEveryRemainingColumnBetweenThemAtGapFive() {
        var covered = new HashSet<Long>();
        var first = new BlockPos(0, 15, 0);
        var second = first.east(5);
        AncientCoverage.fromOpening(first, covered::add);
        AncientCoverage.fromOpening(second, covered::add);
        for (int x = 1; x <= 4; x++) assertTrue(covered.contains(first.east(x).asLong()));
    }

    @Test
    void testsTheOtherDirectRouteIfAProtectedOrUnsafeCellBlocksTheFirst() {
        var start = new BlockPos(0, 15, 0);
        var goal = start.add(2, 0, 1);
        var route = AncientCoverage.direct(start, goal, 12, (from, next) -> next.equals(start.east()) ? -1 : 4);
        assertNotNull(route);
        assertEquals(List.of(start.south(), start.south().east(), goal), route.steps());
        assertEquals(12, route.cost());
        assertNull(AncientCoverage.direct(start, goal, 11, (from, next) -> 4));
    }

    @Test
    void stagesOnlyAffordableSafeStepsThatCloseTheDistance() {
        var start = new BlockPos(0, 15, 0);
        var goal = start.east(30);
        var safe = AncientCoverage.toward(start, goal, Direction.EAST, 32,
            (from, next) -> next.equals(start.east(4)) ? -1 : 4);
        assertEquals(List.of(start.east(), start.east(2), start.east(3)), safe.steps());
        assertEquals(12, safe.cost());
        assertEquals(2, AncientCoverage.toward(start, goal, Direction.EAST, 10, (from, next) -> 4).steps().size());
        assertTrue(AncientCoverage.toward(start, goal, Direction.WEST, 32, (from, next) -> 4).steps().isEmpty());
    }

    @Test
    void branchesIntoFreshRockInsteadOfFollowingAnExistingTunnel() {
        var start = new BlockPos(0, 15, 0);
        var directions = new Direction[] {Direction.EAST, Direction.NORTH, Direction.WEST, Direction.SOUTH};
        var air = new HashSet<Long>();
        for (int x = -6; x <= 6; x++) {
            air.add(start.add(x, 0, 0).asLong());
            air.add(start.add(x, 1, 0).asLong());
        }
        var branch = AncientCoverage.bestBranch(start, directions, 4, 8,
            (from, next) -> next.getZ() < 0 ? -1 : 5, air::contains, key -> !air.contains(key)
                && !AncientCoverage.visibleFrom(BlockPos.fromLong(key), air::contains));
        assertNotNull(branch);
        assertEquals(Direction.SOUTH, branch.direction());
        assertEquals(List.of(start.south(), start.south(2), start.south(3), start.south(4)), branch.steps());
        assertTrue(branch.gain() >= 8);
    }

    @Test
    void ignoresRockAlreadyVisibleBetweenTwoPassages() {
        var start = new BlockPos(0, 15, 0);
        var air = new HashSet<Long>();
        var visibleRock = new HashSet<Long>();
        for (int x = -6; x <= 6; x++) {
            for (int y = 0; y <= 1; y++) {
                air.add(start.add(x, y, 0).asLong());
                air.add(start.add(x, y, -3).asLong());
                visibleRock.add(start.add(x, y, -1).asLong());
                visibleRock.add(start.add(x, y, -2).asLong());
            }
        }
        assertNull(AncientCoverage.bestBranch(start, new Direction[] {Direction.NORTH}, 4, 1,
            (from, next) -> 5, air::contains, key -> visibleRock.contains(key)
                && !AncientCoverage.visibleFrom(BlockPos.fromLong(key), air::contains)));
    }

    @Test
    void excludesRockThatTheSamePlanWillDigAway() {
        var start = new BlockPos(0, 15, 0);
        var first = start.east();
        var second = first.east();
        var remaining = second.north();
        var candidates = new HashSet<>(List.of(second.asLong(), second.up().asLong(), remaining.asLong()));
        assertEquals(1, AncientCoverage.corridorGain(List.of(first, second), key -> false, candidates::contains));
    }

    @Test
    void stopsTheBranchBeforeAnUnproductiveTail() {
        var start = new BlockPos(0, 15, 0);
        var fresh = new HashSet<Long>();
        for (int dx = 1; dx <= 2; dx++) {
            fresh.add(start.add(dx, 0, -1).asLong());
            fresh.add(start.add(dx, 1, -1).asLong());
        }
        var branch = AncientCoverage.bestBranch(start, new Direction[] {Direction.EAST}, 4, 3,
            (from, next) -> 5, key -> false, fresh::contains);
        assertNotNull(branch);
        assertEquals(List.of(start.east(), start.east(2)), branch.steps());
        assertEquals(4, branch.gain());
    }
}

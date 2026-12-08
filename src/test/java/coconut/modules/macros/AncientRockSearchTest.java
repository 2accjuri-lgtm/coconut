package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientRockSearchTest {
    private static final BlockPos START = new BlockPos(0, 15, 0);

    @Test
    void onlyTurnsAsideIfTheCutPaysForTheTurn() {
        var side = new AncientRoutePlanner.Plan(List.of(START.north(), START.north(2)), Direction.NORTH, 10, 20);
        assertTrue(AncientRockSearch.worthSideCut(side, 0, 10, 15));
        assertFalse(AncientRockSearch.worthSideCut(side, 0, 25, 15));
        assertFalse(AncientRockSearch.worthSideCut(side, 15, 12, 15));
    }

    @Test
    void doesNotStartACutThroughAThinExposedPartition() {
        Set<Long> air = new HashSet<>();
        openColumn(air, START);
        openColumn(air, START.east(2));
        assertNull(AncientRockSearch.cut(START, Direction.EAST, 8, (from, next) -> 5, air::contains, key -> true));
    }

    @Test
    void reachesBuriedRockByAnOpenDetourAndDoesNotCrossLava() {
        BlockPos first = START.north();
        BlockPos turn = first.north().up();
        BlockPos wall = turn.east();
        Set<Long> air = new HashSet<>();
        for (BlockPos p : List.of(START, first, turn, START.east())) openColumn(air, p);
        LongPredicate hidden = key -> !air.contains(key)
            && !AncientCoverage.visibleFrom(BlockPos.fromLong(key), air::contains);
        var approach = AncientRockSearch.find(START, 12, 24, 13, 20, (from, next) -> {
            if (from.equals(START) && next.equals(first) || from.equals(first) && next.equals(turn)) return 1;
            if (from.getY() == turn.getY() && from.getZ() == wall.getZ()
                && next.equals(from.east()) && next.getX() >= wall.getX()) return 5;
            return -1;
        }, air::contains, hidden);
        assertNotNull(approach);
        assertEquals(List.of(first, turn), approach.walk());
        assertEquals(Direction.EAST, approach.cut().heading());
        assertEquals(wall, approach.cut().steps().getFirst());
    }

    @Test
    void rejectsSolidRockThatWouldOnlyOpenAlreadyVisibleBlocks() {
        assertNull(AncientRockSearch.cut(START, Direction.NORTH, 8, (from, next) -> 5, key -> false, key -> false));
    }

    @Test
    void acceptsASteppedEntranceOnlyWithSolidRockBehindIt() {
        Set<Long> air = Set.of(START.east().up().asLong());
        var cut = AncientRockSearch.cut(START, Direction.EAST, 3, (from, next) -> 5, air::contains, key -> true);
        assertNotNull(cut);
        assertEquals(START.east(3), cut.steps().getLast());
        assertNull(AncientRockSearch.cut(START, Direction.EAST, 2, (from, next) -> 5, air::contains, key -> true));
    }

    @Test
    void prefersAProductiveCutInTheMiningBandOverACloserCutAboveIt() {
        BlockPos start = START.up(3);
        BlockPos near = start.east();
        BlockPos step = start.west().down();
        BlockPos lower = step.west().down();
        Set<Long> air = new HashSet<>();
        for (BlockPos cell : List.of(start, near, step, lower)) openColumn(air, cell);
        var approach = AncientRockSearch.find(start, 5, 24, 13, 20, (from, next) -> {
            if (from.equals(start) && (next.equals(near) || next.equals(step))
                || from.equals(step) && next.equals(lower)) return 1;
            if (from.getX() == near.getX() || from.getX() == lower.getX()) {
                if (next.equals(from.north())) return 5;
            }
            return -1;
        }, air::contains, key -> !air.contains(key));
        assertNotNull(approach);
        assertEquals(List.of(step, lower), approach.walk());
        assertEquals(Direction.NORTH, approach.cut().heading());
    }

    @Test
    void acceptsAShortSafeStairOnlyWhenItLeadsToAProductiveCutAtThePreferredHeight() {
        BlockPos start = START.up(2);
        BlockPos lower = start.west().down();
        var approach = AncientRockSearch.findPreferred(start, 13, 20, (from, next) -> {
            if (from.equals(start) && next.equals(lower)) return 7;
            if (from.getY() == lower.getY() && from.getX() == lower.getX() && next.equals(from.north())) return 5;
            return -1;
        }, key -> key == start.asLong() || key == start.up().asLong(), key -> true);
        assertNotNull(approach);
        assertEquals(List.of(lower), approach.walk());
        assertEquals(9, approach.travelCost());
    }

    @Test
    void returningToTheMainTunnelUsesOnlyTheOpenPerpendicularCut() {
        BlockPos tip = START.north(3);
        assertEquals(List.of(START.north(2), START.north(), START), AncientRockSearch.returnFromBranch(
            tip, START, Direction.NORTH, 4, (from, next) -> 1));
        assertEquals(List.of(), AncientRockSearch.returnFromBranch(tip, START, Direction.NORTH, 4,
            (from, next) -> next.equals(START.north()) ? -1 : 1));
        assertEquals(List.of(), AncientRockSearch.returnFromBranch(tip.east(), START, Direction.NORTH, 4, (from, next) -> 1));
    }

    private static void openColumn(Set<Long> air, BlockPos p) {
        air.add(p.asLong());
        air.add(p.up().asLong());
    }
}

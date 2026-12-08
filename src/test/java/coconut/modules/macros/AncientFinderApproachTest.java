package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientFinderApproachTest {
    private static final BlockPos START = new BlockPos(-1, 15, 2);
    private static final Box SPOT = new Box(5, 13, 0, 15, 18, 10);

    @Test
    void givesPriorityToANearbyBoxEvenWithGoodRockAtTheCurrentPosition() {
        var plan = AncientFinderApproach.find(START, 15, SPOT, 64, (from, to) ->
            to.equals(from.east()) && from.getZ() == 2 ? to.getX() < 5 ? 1 : 5 : -1,
            key -> BlockPos.fromLong(key).getX() < 5, key -> true, cell -> true, cut -> 0);
        assertNotNull(plan);
        assertTrue(plan.steps().contains(new BlockPos(5, 15, 2)));
        assertTrue(plan.nearby());
        assertTrue(plan.cut().steps().stream().allMatch(pos -> AncientMiningPlan.containsStand(SPOT, pos)));
        var local = new AncientExcavationPlanner.Job(java.util.List.of(),
            new AncientRoutePlanner.Plan(java.util.List.of(START.north()), Direction.NORTH, 5, 100),
            START, 0, true, 0);
        assertTrue(plan.worthTaking(local));
    }

    @Test
    void findsTheShortSafeDetourWithoutEnteringARejectedColumn() {
        BlockPos forbidden = new BlockPos(2, 15, 2);
        Set<Integer> dryRows = Set.of(2, 3);
        var plan = AncientFinderApproach.find(START, 15, SPOT, 64, (from, to) -> {
            if (to.equals(forbidden) || to.getY() != 15 || !dryRows.contains(to.getZ())) return -1;
            return to.getX() < 5 ? 1 : 5;
        }, key -> BlockPos.fromLong(key).getX() < 5, key -> true, cell -> true, cut -> 0);
        assertNotNull(plan);
        assertFalse(plan.steps().contains(forbidden));
        assertTrue(AncientMiningPlan.containsStand(SPOT, plan.entrance()));
    }

    @Test
    void findsTheOnlySafeEntranceOnAnotherLayerOfTheBox() {
        var plan = AncientFinderApproach.find(START, 15, SPOT, 64, (from, to) -> {
            if (from.getZ() != 2 || to.getZ() != 2 || to.getX() != from.getX() + 1) return -1;
            int height = to.getX() < 3 ? 15 : to.getX() == 3 ? 14 : 13;
            return to.getY() != height ? -1 : to.getX() < 5 ? 1 : 5;
        }, key -> BlockPos.fromLong(key).getX() < 5, key -> true, cell -> true, cut -> 0);
        assertNotNull(plan);
        assertTrue(plan.steps().contains(new BlockPos(5, 13, 2)));
        assertEquals(13, plan.entrance().getY());
    }

    @Test
    void investsInAProductiveApproachBeyondTheOrdinaryTravelBudget() {
        BlockPos start = new BlockPos(-5, 15, 2);
        var plan = AncientFinderApproach.find(start, 15, SPOT, 64, (from, to) ->
            to.equals(from.east()) && from.getZ() == 2 ? 5 : -1,
            key -> false, key -> true, cell -> true, cut -> 0);
        assertNotNull(plan);
        assertTrue(plan.steps().contains(new BlockPos(5, 15, 2)));
        assertTrue(plan.accessCost() > 64);
        assertTrue(plan.approachGain() >= 12);
    }

    @Test
    void doesNotExtendTheBudgetForDiggingThroughAlreadyVisibleRock() {
        BlockPos start = new BlockPos(-5, 15, 2);
        assertNull(AncientFinderApproach.find(start, 15, SPOT, 64, (from, to) ->
            to.equals(from.east()) && from.getZ() == 2 ? 5 : -1,
            key -> false, key -> BlockPos.fromLong(key).getX() >= 7, cell -> true, cut -> 0));
    }

    @Test
    void prefersAProductiveRouteToTheSameBoxOverAnOpenCorridor() {
        var plan = AncientFinderApproach.find(START, 15, SPOT, 64, (from, to) -> {
            if (from.equals(START) && to.equals(START.south())) return 1;
            if (from.getZ() < 2 || from.getZ() > 3 || !to.equals(from.east())) return -1;
            return to.getX() >= 5 || productiveApproachColumn(to) ? 5 : 1;
        }, key -> {
            BlockPos cell = BlockPos.fromLong(key);
            return cell.getX() < 5 && !productiveApproachColumn(cell);
        }, key -> true, cell -> true, cut -> 0);
        assertNotNull(plan);
        assertEquals(START.south(), plan.steps().getFirst());
        assertTrue(plan.approachGain() > 0);
    }

    private static boolean productiveApproachColumn(BlockPos cell) {
        return cell.getZ() == 3 && cell.getX() >= 0 && cell.getX() <= 2;
    }

    @Test
    void findsTheFarSideOfABoxThroughALongSafePassageAfterShortApproachesFail() {
        BlockPos start = new BlockPos(-28, 15, 2);
        Box far = new Box(5, 13, 0, 15, 18, 30);
        var edge = (java.util.function.ToIntBiFunction<BlockPos, BlockPos>) (from, to) -> {
            if (from.getX() == -28 && from.getZ() < 15 && to.equals(from.south())) return 1;
            if (from.getZ() != 15 || !to.equals(from.east())) return -1;
            return to.getX() < 5 ? 1 : 5;
        };
        var open = (java.util.function.LongPredicate) key -> BlockPos.fromLong(key).getX() < 5;
        assertNull(AncientFinderApproach.find(start, 15, far, 64, edge, open, key -> true, cell -> true, cut -> 0));
        var plan = AncientFinderApproach.findAlongPassages(start, 15, far, edge, (from, side) -> null,
            open, key -> true, cell -> true, cut -> 0);
        assertNotNull(plan);
        assertTrue(plan.steps().size() >= 46);
        assertEquals(15, plan.entrance().getZ());
        assertTrue(plan.cut().steps().stream().allMatch(pos -> AncientMiningPlan.containsStand(far, pos)));
    }

    @Test
    void ignoresBoxesWithoutASafeEntranceOrOutsideTheConfiguredBudget() {
        assertNull(AncientFinderApproach.find(START, 15, SPOT, 64, (from, to) ->
            to.getX() == 2 ? -1 : 5, key -> false, key -> true, cell -> true, cut -> 0));
        assertNull(AncientFinderApproach.find(START, 15, SPOT, 10, (from, to) -> 1,
            key -> false, key -> true, cell -> true, cut -> 0));
    }
}

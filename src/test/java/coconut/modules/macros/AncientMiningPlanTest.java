package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientMiningPlanTest {
    @Test
    void sweepingFrontageUsesRoofAndShouldersWithoutTakingFloorOrRearBlocks() {
        var feet = new BlockPos(-7, 15, 5);
        assertEquals(2, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.east(2).up(2), 3));
        assertEquals(3, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.east(3).north().up(), 3));
        assertEquals(0, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.south(), 3));
        assertEquals(-1, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.east().down(), 3));
        assertEquals(-1, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.west().up(2), 3));
        assertEquals(-1, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.east(4).up(2), 3));
        assertEquals(-1, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.east(2).north().up(2), 3));
        assertEquals(-1, AncientMiningPlan.sweepDepth(feet, Direction.EAST, feet.east(2).up(), 3));
    }

    @Test
    void onlyConsumesAnEnteredWaypointEarlyOnAnAlignedLevelStretch() {
        var cell = new BlockPos(-7, 15, 5);
        assertTrue(AncientMiningPlan.straightContinuation(cell.west(), cell, cell.east()));
        assertFalse(AncientMiningPlan.straightContinuation(cell.west(), cell, cell.north()));
        assertFalse(AncientMiningPlan.straightContinuation(cell.west(), cell, cell.east().down()));
        assertFalse(AncientMiningPlan.straightContinuation(cell.west(), cell, cell.west()));
        var center = net.minecraft.util.math.Vec3d.ofBottomCenter(cell);
        assertTrue(AncientMiningPlan.onTunnelCenterline(cell.west(), cell, center.add(0.42, 0, 0.15)));
        assertFalse(AncientMiningPlan.onTunnelCenterline(cell.west(), cell, center.add(0.42, 0, 0.38)));
    }

    @Test
    void smallYawChangesDoNotRequestAnUnnecessaryDiagonal() {
        assertEquals(new AncientMiningPlan.TunnelInput(1, 0), AncientMiningPlan.tunnelInput(0.9, 0.2));
        assertEquals(new AncientMiningPlan.TunnelInput(0, -1), AncientMiningPlan.tunnelInput(-0.2, -0.9));
        assertEquals(new AncientMiningPlan.TunnelInput(1, 1), AncientMiningPlan.tunnelInput(0.7, 0.7));
        assertEquals(new AncientMiningPlan.TunnelInput(0, 0), AncientMiningPlan.tunnelInput(0.07, 0.09));
    }

    @Test
    void assignsMoreEffortToHarderRockAndToBlocksThatNeedAnotherTool() {
        assertEquals(1, AncientMiningPlan.diggingEffort(0.4f, true));
        assertEquals(2, AncientMiningPlan.diggingEffort(1.5f, true));
        assertEquals(4, AncientMiningPlan.diggingEffort(0.5f, false));
    }

    @Test
    void sweepCirclesAcrossBothTunnelHeightsAndReturnsToTheStart() {
        var cell = new BlockPos(-7, 15, 5);
        var east = Direction.EAST;
        var start = AncientMiningPlan.tunnelSweepPoint(cell, east, 0);
        var top = AncientMiningPlan.tunnelSweepPoint(cell, east, 2);
        var opposite = AncientMiningPlan.tunnelSweepPoint(cell, east, 4);
        var bottom = AncientMiningPlan.tunnelSweepPoint(cell, east, 6);
        assertEquals(start, AncientMiningPlan.tunnelSweepPoint(cell, east, 8));
        assertEquals(start.x, top.x);
        assertTrue(start.z > opposite.z);
        assertTrue(top.y > cell.getY() + 1);
        assertTrue(bottom.y < cell.getY() + 1);
        assertTrue(AncientMiningPlan.isSweepSide(cell, east, cell.north().up()));
        assertTrue(AncientMiningPlan.isSweepSide(cell, east, cell.south()));
        assertFalse(AncientMiningPlan.isSweepSide(cell, east, cell.south().down()));
        assertFalse(AncientMiningPlan.isSweepSide(cell, east, cell.east()));
    }

    @Test
    void pushesOnlyIntoASafeAdjacentLevelCellEvenWithoutASelectedTarget() {
        var feet = new BlockPos(-7, 15, 5);
        var next = feet.east();
        assertTrue(AncientMiningPlan.canPushIntoWall(feet, next, next::equals));
        assertFalse(AncientMiningPlan.canPushIntoWall(feet, next, cell -> false));
        assertFalse(AncientMiningPlan.canPushIntoWall(feet, next.down(), cell -> true));
        assertFalse(AncientMiningPlan.canPushIntoWall(feet, next.east(), cell -> true));
        assertFalse(AncientMiningPlan.canPushIntoWall(feet, feet, cell -> true));
    }

    @Test
    void canUseTheOtherBlockAlreadyUnderTheCrosshairBeforeMiningStarts() {
        var next = new BlockPos(3, 15, 2);
        assertTrue(AncientMiningPlan.canSwitchTunnelHit(next, next.up(), next, 0, false));
        assertTrue(AncientMiningPlan.canSwitchTunnelHit(next, next, next.up(), 0, false));
        assertFalse(AncientMiningPlan.canSwitchTunnelHit(next, next, next.up(), 1, false));
        assertFalse(AncientMiningPlan.canSwitchTunnelHit(next, next, next.up(), 0, true));
        assertFalse(AncientMiningPlan.canSwitchTunnelHit(next, next, next.down(), 0, false));
        assertFalse(AncientMiningPlan.canSwitchTunnelHit(next, next, next.north(), 0, false));
    }

    @Test
    void keepsAdvancingThroughAnOpenCellAfterCrossingItsEdge() {
        BlockPos feet = new BlockPos(-7, 15, 5);
        assertTrue(AncientMiningPlan.canAdvanceWhileMining(feet, feet, cell -> true, cell -> true));
        assertTrue(AncientMiningPlan.canAdvanceWhileMining(feet, feet.east(), cell -> true, cell -> true));
        assertFalse(AncientMiningPlan.canAdvanceWhileMining(feet, feet.east(), cell -> !cell.equals(feet.east().up()), cell -> true));
        assertFalse(AncientMiningPlan.canAdvanceWhileMining(feet, feet.east(), cell -> true, cell -> false));
        assertFalse(AncientMiningPlan.canAdvanceWhileMining(feet, feet.east().down(), cell -> true, cell -> true));
        assertFalse(AncientMiningPlan.canAdvanceWhileMining(feet, feet.east(2), cell -> true, cell -> true));
    }

    @Test
    void checksEveryCellOfTheStruckFace() {
        BlockPos center = new BlockPos(-7, 16, 5);
        for (Direction.Axis axis : Direction.Axis.values()) {
            var cells = new HashSet<BlockPos>();
            assertTrue(AncientMiningPlan.safeArea(center, axis, cell -> {
                cells.add(cell);
                return true;
            }));
            assertEquals(9, cells.size());
            assertTrue(cells.contains(center));
            assertTrue(cells.stream().allMatch(cell -> axis.choose(
                cell.getX() - center.getX(), cell.getY() - center.getY(), cell.getZ() - center.getZ()) == 0));
        }
    }

    @Test
    void rejectsLavaOrFloorAtTheOuterCorner() {
        BlockPos center = new BlockPos(4, 17, -8);
        var corner = center.add(0, -1, 1);
        assertFalse(AncientMiningPlan.safeArea(center, Direction.Axis.X, cell -> !cell.equals(corner)));
    }

    @Test
    void choosesTheNearestInsideColumnWithHeadroom() {
        var spot = new Box(-15, 13, 30, -5, 18, 40);
        assertEquals(new BlockPos(-6, 16, 30),
            AncientMiningPlan.entry(spot, new BlockPos(-3, 18, 29), 18));
    }

    @Test
    void offersNearbyAlternativeEntrancesAtSafeHeights() {
        var box = new Box(0, 13, 0, 10, 18, 10);
        var entrances = AncientMiningPlan.entrances(box, new BlockPos(-4, 17, 4), 15);

        assertTrue(entrances.contains(new BlockPos(0, 16, 4)));
        assertTrue(entrances.contains(new BlockPos(0, 15, 5)));
        assertTrue(entrances.stream().allMatch(pos -> AncientMiningPlan.containsStand(box, pos)));
        assertTrue(AncientMiningPlan.containsBlock(box, new BlockPos(4, 17, 4)));
        assertFalse(AncientMiningPlan.containsStand(box, new BlockPos(4, 17, 4)));
        assertFalse(AncientMiningPlan.containsBlock(box, new BlockPos(10, 15, 4)));
    }

    @Test
    void areaWaitOnlyDefersNeighborsInTheMinedPlaneAndExpires() {
        var center = new BlockPos(-4, 16, 8);
        var hit = new AncientMiningPlan.AreaBreak(center, Direction.Axis.Z, 200);
        assertTrue(hit.awaits(center.down(), 199));
        assertTrue(hit.awaits(center.up().east(), 199));
        assertFalse(hit.awaits(center, 199));
        assertFalse(hit.awaits(center.north(), 199));
        assertFalse(hit.awaits(center.down(2), 199));
        assertFalse(hit.awaits(center.down(), 200));
    }

    @Test
    void areaConfirmationBudgetRemainsShortEvenAtHighPing() {
        assertEquals(50_000_000L, AncientMiningPlan.areaWaitNanos(0));
        assertEquals(95_000_000L, AncientMiningPlan.areaWaitNanos(60));
        assertEquals(200_000_000L, AncientMiningPlan.areaWaitNanos(1000));
    }

    @Test
    void nearerBoxBeatsALargerDistantBox() {
        var feet = new BlockPos(0, 15, 0);
        var near = new Box(3, 13, 0, 13, 18, 10);
        var far = new Box(9, 13, 0, 70, 18, 60);

        assertTrue(AncientMiningPlan.distanceScore(near, feet) < AncientMiningPlan.distanceScore(far, feet));
    }
}

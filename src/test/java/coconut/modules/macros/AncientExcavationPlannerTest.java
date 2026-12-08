package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientExcavationPlannerTest {
    @Test
    void recoveryCrossesARockBarrierAndUsesADryDropTowardTheMiningBand() {
        BlockPos start = new BlockPos(0, 29, 0);
        BlockPos blocked = start.east();
        BlockPos lower = blocked.east().down(3);
        var path = AncientExcavationPlanner.recoverDescent(start, (from, to) ->
            from.equals(start) && to.equals(blocked) ? 5 : -1,
            (from, side) -> from.equals(blocked) && side == Direction.EAST ? lower : null,
            cell -> true);
        assertEquals(List.of(blocked, lower), path);
    }

    @Test
    void aFailedHeightPlanGetsARecoveryWindowAndVerticalProgressStartsItOver() {
        var recovery = new AncientDescentProgress();
        assertFalse(recovery.exhausted(0, 29));
        assertFalse(recovery.exhausted(100, 29));
        assertFalse(recovery.exhausted(120, 25));
        assertFalse(recovery.exhausted(230, 25));
        assertTrue(recovery.exhausted(281, 25));
    }

    @Test
    void relocatesThroughAnOldCorridorAndClearsALateBarrierBeforeMining() {
        BlockPos start = new BlockPos(-16, 15, 2);
        var path = new ArrayList<BlockPos>();
        for (int step = 0; step <= 7; step++) path.add(start.north(step));
        BlockPos entrance = path.getLast();
        var passable = new java.util.HashSet<Long>();
        for (var pos : path) {
            if (pos.equals(start.north(5))) continue;
            passable.add(pos.asLong());
            passable.add(pos.up().asLong());
        }
        java.util.function.ToIntBiFunction<BlockPos, BlockPos> edge = (from, to) -> {
            int step = path.indexOf(from);
            if (step >= 0 && step + 1 < path.size() && to.equals(path.get(step + 1))) {
                return to.equals(start.north(5)) ? 5 : 1;
            }
            if (from.getZ() == entrance.getZ() && to.equals(from.east())) return 5;
            return -1;
        };
        assertNull(AncientExcavationPlanner.select(start, Direction.EAST, edge, passable::contains,
            key -> !passable.contains(key), cell -> true, cut -> 0));
        var job = AncientExcavationPlanner.relocate(start, Direction.EAST, edge, passable::contains,
            key -> !passable.contains(key), cell -> true, cut -> 0);
        assertNotNull(job);
        assertEquals(path.subList(1, path.size()), job.access());
        assertEquals(entrance, job.entrance());
        assertFalse(job.openAccess());
    }

    @Test
    void takesAStairOutsideTheMiningBandAndReturnsToItBeforeExcavating() {
        BlockPos start = new BlockPos(0, 20, 0);
        BlockPos upper = start.north().up();
        BlockPos over = upper.east();
        BlockPos entrance = over.east().down();
        var open = Set.of(start.asLong(), start.up().asLong(), upper.asLong(), upper.up().asLong(),
            over.asLong(), over.up().asLong(), entrance.asLong(), entrance.up().asLong());
        var job = AncientExcavationPlanner.relocate(start, Direction.EAST, (from, to) -> {
            if (from.equals(start) && to.equals(upper) || from.equals(upper) && to.equals(over)
                || from.equals(over) && to.equals(entrance)) return 1;
            if (from.getY() == entrance.getY() && from.getZ() == entrance.getZ() && from.getX() >= entrance.getX()
                && to.equals(from.east())) return 5;
            return -1;
        }, open::contains, key -> !open.contains(key), cell -> true, cut -> 0);
        assertNotNull(job);
        assertEquals(List.of(upper, over, entrance), job.access());
        assertEquals(20, job.entrance().getY());
    }

    @Test
    void usesABroaderDryDetourToReachTheFirstDescentAfterTeleports() {
        BlockPos start = new BlockPos(0, 24, 0);
        java.util.function.ToIntBiFunction<BlockPos, BlockPos> edge = (from, to) -> {
            if (from.getY() != 24) return -1;
            if (from.getX() < 12 && to.equals(from.east())) return 1;
            return from.getX() == 12 && to.equals(from.east().down()) ? 1 : -1;
        };
        assertTrue(AncientExcavationPlanner.towardBand(start, edge, cell -> true).isEmpty());
        var path = AncientExcavationPlanner.detourTowardBand(start, edge, cell -> true);
        assertEquals(13, path.size());
        assertEquals(23, path.getLast().getY());
    }
    @Test
    void followsAShortClearedAccessToFreshRockAtThePreferredHeight() {
        BlockPos start = new BlockPos(-17, 18, 30);
        BlockPos first = start.north().down();
        BlockPos rock = first.north().down();
        var open = Set.of(start.asLong(), start.up().asLong(), first.asLong(), first.up().asLong(),
            rock.asLong(), rock.up().asLong());
        var selected = AncientExcavationPlanner.select(start, Direction.EAST,
            (from, to) -> {
                if (from.equals(start) && to.equals(first) || from.equals(first) && to.equals(rock)) return 1;
                if (from.getY() == rock.getY() && from.getZ() == rock.getZ() && to.equals(from.east())) return 5;
                return -1;
            }, open::contains, key -> !open.contains(key), cell -> true, cut -> 0);
        assertNotNull(selected);
        assertEquals(List.of(first, rock), selected.access());
        assertTrue(selected.openAccess());
        assertEquals(Direction.EAST, selected.cut().heading());
        assertEquals(16, selected.entrance().getY());
    }

    @Test
    void choosesRealHeightProgressViaASidewaysDetour() {
        BlockPos start = new BlockPos(4, 33, 2);
        BlockPos ledge = start.south();
        BlockPos lower = ledge.west().down();
        BlockPos safer = lower.west().down();
        var route = AncientExcavationPlanner.towardBand(start, (from, to) -> {
            if (from.equals(start) && to.equals(ledge) || from.equals(ledge) && to.equals(lower)
                || from.equals(lower) && to.equals(safer)) return 1;
            return -1;
        }, cell -> true);
        assertEquals(List.of(ledge, lower, safer), route);
        assertTrue(AncientExcavationPlanner.towardBand(start, (from, to) -> to.equals(ledge) ? 1 : -1, cell -> true).isEmpty());
    }

    @Test
    void doesNotReturnToTheSameHeightConnectorUntilMiningRevealsNewRock() {
        BlockPos lower = new BlockPos(4, 16, 2);
        BlockPos upper = lower.east().up();
        var progress = new AncientAccessProgress();
        progress.reset(20);
        progress.departed(lower, upper, 1);
        progress.update(20);
        assertTrue(AncientExcavationPlanner.towardBand(upper, (from, to) ->
            from.equals(upper) && to.equals(lower) ? 1 : -1, progress::canApproach).isEmpty());
        progress.update(21);
        assertEquals(List.of(lower), AncientExcavationPlanner.towardBand(upper, (from, to) ->
            from.equals(upper) && to.equals(lower) ? 1 : -1, progress::canApproach));
    }

    @Test
    void abandonsAStationaryLavaAttemptEvenWhenThePlayerKeepsBobbing() {
        var progress = new AncientLavaEscape();
        boolean retried = false;
        for (int tick = 0; tick < 160; tick++) {
            var action = progress.advance(new Vec3d(20, 30 + tick % 2, 20));
            retried |= action == AncientLavaEscape.Action.CHANGE_EXIT;
            if (action == AncientLavaEscape.Action.LEAVE_AREA) break;
        }
        assertTrue(retried);
        assertTrue(progress.ticks() <= 130);
        assertEquals(AncientLavaEscape.Action.LEAVE_AREA, progress.advance(new Vec3d(20, 30, 20)));
        progress.reset();
        assertEquals(0, progress.ticks());
    }

    @Test
    void givesAnEscapeWithHorizontalProgressTimeToReachTheShore() {
        var progress = new AncientLavaEscape();
        for (int tick = 0; tick < 120; tick++) {
            assertEquals(AncientLavaEscape.Action.CONTINUE, progress.advance(new Vec3d(20 + 0.1 * tick, 30, 20)));
        }
        assertEquals(120, progress.ticks());
    }
}

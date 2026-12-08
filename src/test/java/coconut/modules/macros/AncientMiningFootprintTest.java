package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class AncientMiningFootprintTest {
    @Test
    void distinguishesFreshGroundAndRejectsAnUnproductiveCutOverEarlierWork() {
        var footprint = new AncientMiningFootprint();
        BlockPos first = new BlockPos(-16, 15, -17);
        var columns = List.of(first.north(), first.north(2), first.north(3));
        columns.forEach(footprint::mined);
        assertEquals(0, footprint.overlap(cut(columns, 12)));
        var raised = columns.stream().map(BlockPos::up).toList();
        assertEquals(3, footprint.overlap(cut(raised, 12)));
        assertEquals(-1, footprint.routingCost(cut(raised, 12)));
        assertEquals(27, footprint.routingCost(cut(raised, 26)));
        assertEquals(0, footprint.routingCost(cut(raised.stream().map(p -> p.east(3)).toList(), 12)));
    }

    @Test
    void choosesAFreshHorizontalExitOverRepeatingAnEarlierCut() {
        BlockPos feet = new BlockPos(0, 16, 0);
        var footprint = new AncientMiningFootprint();
        for (int step = 3; step <= 8; step++) footprint.mined(feet.east(step).down());
        var hidden = new java.util.HashSet<Long>();
        for (int step = 1; step <= 8; step++) {
            for (BlockPos column : Set.of(feet.north(step), feet.east(step))) {
                Direction side = column.getX() == feet.getX() ? Direction.WEST : Direction.SOUTH;
                for (int y = 0; y <= 1; y++) {
                    for (int distance = 1; distance <= 2; distance++) {
                        hidden.add(column.up(y).offset(side, distance).asLong());
                    }
                }
            }
        }
        var job = AncientExcavationPlanner.select(feet, Direction.EAST, (from, to) ->
            to.equals(from.north()) || to.equals(from.east()) ? 5 : -1,
            key -> false, hidden::contains, cell -> true, footprint::routingCost);
        assertNotNull(job);
        assertEquals(Direction.NORTH, job.cut().heading());
        assertEquals(0, footprint.overlap(job.cut()));
    }

    private static AncientRoutePlanner.Plan cut(List<BlockPos> steps, int gain) {
        return new AncientRoutePlanner.Plan(steps, Direction.NORTH, 15, gain);
    }
}

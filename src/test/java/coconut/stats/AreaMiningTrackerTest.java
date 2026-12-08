package coconut.stats;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static coconut.stats.AreaMiningTracker.RESPONSE_NANOS;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AreaMiningTrackerTest {
    @Test
    void countsOnlyServerRemovalsInTheHitFacePlaneWithoutDuplicates() {
        var tracker = new AreaMiningTracker();
        tracker.begin(BlockPos.ORIGIN, Direction.Axis.X, 0, 40, true);

        tracker.observe(new BlockPos(0, -1, 1), "stone", 1);
        tracker.observe(new BlockPos(0, -1, 1), "stone", 2);
        tracker.observe(new BlockPos(0, 1, 0), "ore", 3);
        tracker.observe(new BlockPos(1, 0, 1), "outside plane", 4);
        tracker.observe(new BlockPos(0, 2, 0), "outside area", 5);
        tracker.observe(BlockPos.ORIGIN, "already counted", 6);

        assertEquals(List.of("stone@40", "ore@40"), finish(tracker, RESPONSE_NANOS));
    }

    @Test
    void acceptsAnUnknownToolOnlyWhenNeighborsDisappearInABurst() {
        var tracker = new AreaMiningTracker();
        tracker.begin(BlockPos.ORIGIN, Direction.Axis.Y, 0, 3, false);
        tracker.observe(new BlockPos(1, 0, 0), "single", 1);
        assertEquals(List.of(), finish(tracker, RESPONSE_NANOS));

        tracker.begin(BlockPos.ORIGIN, Direction.Axis.Y, RESPONSE_NANOS, 5, false);
        tracker.observe(new BlockPos(1, 0, 0), "stone", RESPONSE_NANOS + 1);
        tracker.observe(new BlockPos(1, 0, 1), "ore", RESPONSE_NANOS + 3);
        assertEquals(List.of("stone@5", "ore@5"), finish(tracker, 2 * RESPONSE_NANOS));
    }

    @Test
    void ignoresLateUpdatesAndRejectedCenterBreaks() {
        var tracker = new AreaMiningTracker();
        tracker.begin(BlockPos.ORIGIN, Direction.Axis.Z, 0, 1, true);
        tracker.observe(new BlockPos(1, 0, 0), "late", RESPONSE_NANOS);
        assertEquals(List.of(), finish(tracker, RESPONSE_NANOS));

        tracker.begin(BlockPos.ORIGIN, Direction.Axis.Z, RESPONSE_NANOS, 3, true);
        tracker.observe(new BlockPos(1, 0, 0), "stone", RESPONSE_NANOS + 1);
        tracker.cancel(BlockPos.ORIGIN);
        assertEquals(List.of(), finish(tracker, 2 * RESPONSE_NANOS));
    }

    @Test
    void countsAServerUpdateOnlyOnceAcrossConsecutiveBreaks() {
        var tracker = new AreaMiningTracker();
        tracker.begin(BlockPos.ORIGIN, Direction.Axis.Y, 0, 1, true);
        tracker.begin(new BlockPos(0, 0, 1), Direction.Axis.Y, 1, 2, true);
        tracker.observe(new BlockPos(1, 0, 0), "stone", 2);

        assertEquals(List.of("stone@2"), finish(tracker, RESPONSE_NANOS + 1));
    }

    private static List<String> finish(AreaMiningTracker tracker, long now) {
        List<String> recorded = new ArrayList<>();
        tracker.finish(now, (block, time) -> recorded.add(block + "@" + time));
        return recorded;
    }
}

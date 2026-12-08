package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

import java.util.List;

final class AncientSpotSurvey {
    static final int DEFAULT_MINIMUM = 1;
    private static final int RADIUS = 48;
    private static final int MIN_SETTLE_TICKS = 40;
    private static final int SPARSE_WAIT_TICKS = 160;

    enum Decision { WAIT, READY, SEARCH_AROUND, RELOCATE }

    private int startedAt = -1;
    private boolean accepted;
    private int sparseSince = -1;

    boolean started() {
        return startedAt >= 0;
    }

    boolean accepted() {
        return accepted;
    }

    void reset() {
        startedAt = -1;
        accepted = false;
        foundRoute();
    }

    void foundRoute() {
        sparseSince = -1;
    }

    Decision assess(int age, boolean scanned, int nearbyBoxes, int minimum) {
        if (accepted) return Decision.READY;
        if (!started()) startedAt = age;
        int elapsed = age - startedAt;
        if (elapsed < MIN_SETTLE_TICKS) return Decision.WAIT;
        if (!scanned) return elapsed >= SPARSE_WAIT_TICKS ? Decision.SEARCH_AROUND : Decision.WAIT;
        if (nearbyBoxes >= minimum) {
            accepted = true;
            return Decision.READY;
        }
        return elapsed >= SPARSE_WAIT_TICKS ? Decision.RELOCATE : Decision.WAIT;
    }

    Decision afterRouteMiss(int age, boolean scanned, int nearbyBoxes, int minimum) {
        if (nearbyBoxes >= minimum || !scanned) {
            sparseSince = -1;
            return nearbyBoxes >= minimum ? Decision.SEARCH_AROUND : Decision.WAIT;
        }
        if (sparseSince < 0) sparseSince = age;
        return age - sparseSince >= SPARSE_WAIT_TICKS ? Decision.RELOCATE : Decision.WAIT;
    }

    static int nearby(BlockPos feet, List<Box> boxes) {
        return nearbyBoxes(feet, boxes).size();
    }

    static List<Box> nearbyBoxes(BlockPos feet, List<Box> boxes) {
        return boxes.stream().distinct().filter(AncientSpotSurvey::usableHeight)
            .filter(box -> {
                BlockPos nearest = AncientMiningPlan.entry(box, feet, feet.getY());
                int dx = nearest.getX() - feet.getX();
                int dz = nearest.getZ() - feet.getZ();
                return (long) dx * dx + (long) dz * dz <= RADIUS * RADIUS;
            }).toList();
    }

    private static boolean usableHeight(Box box) {
        return box.minY <= AncientRockSearch.PREFERRED_MAX_Y && box.maxY > AncientRockSearch.PREFERRED_MIN_Y + 1;
    }
}

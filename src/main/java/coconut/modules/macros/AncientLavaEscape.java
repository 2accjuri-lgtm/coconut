package coconut.modules.macros;

import net.minecraft.util.math.Vec3d;

final class AncientLavaEscape {
    private static final int STALL_TICKS = 60;
    private static final int TOTAL_LIMIT = 180;
    private static final double PROGRESS_SQUARED = 0.75 * 0.75;

    enum Action { CONTINUE, CHANGE_EXIT, LEAVE_AREA }

    private Vec3d anchor;
    private int ticks;
    private int stalled;
    private boolean changedExit;

    int ticks() {
        return ticks;
    }

    Action advance(Vec3d position) {
        ticks++;
        if (anchor == null || horizontalProgress(position)) {
            anchor = position;
            stalled = 0;
        } else {
            stalled++;
        }
        if (ticks >= TOTAL_LIMIT || changedExit && stalled >= STALL_TICKS) return Action.LEAVE_AREA;
        if (stalled < STALL_TICKS) return Action.CONTINUE;
        changedExit = true;
        stalled = 0;
        return Action.CHANGE_EXIT;
    }

    private boolean horizontalProgress(Vec3d position) {
        double x = position.x - anchor.x;
        double z = position.z - anchor.z;
        return x * x + z * z >= PROGRESS_SQUARED;
    }

    void reset() {
        anchor = null;
        ticks = 0;
        stalled = 0;
        changedExit = false;
    }
}

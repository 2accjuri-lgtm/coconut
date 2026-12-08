package coconut.modules.macros;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.util.math.BlockPos;

/** Tracks excavated columns across heights, separately from the visibility counters. */
final class AncientMiningFootprint {
    private static final int LOW = AncientExcavationPlanner.LOW_Y;
    private static final int HIGH = AncientExcavationPlanner.HIGH_Y;
    private final Long2IntOpenHashMap levels = new Long2IntOpenHashMap();

    void clear() {
        levels.clear();
    }

    void mined(BlockPos column) {
        int y = column.getY();
        if (y < LOW || y > HIGH) return;
        long key = horizontalKey(column.getX(), column.getZ());
        levels.put(key, levels.get(key) | 1 << (y - LOW));
    }

    int overlap(AncientRoutePlanner.Plan cut) {
        int overlap = 0;
        for (BlockPos column : cut.steps()) if (nearAnotherLayer(column)) overlap++;
        return overlap;
    }

    int routingCost(AncientRoutePlanner.Plan cut) {
        int repeated = overlap(cut);
        if (2 * repeated >= cut.steps().size() && cut.gain() < 6 * repeated) return -1;
        return repeated * 9;
    }

    private boolean nearAnotherLayer(BlockPos column) {
        int mask = ~(1 << (column.getY() - LOW));
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.abs(dx) + Math.abs(dz) > 2) continue;
                if ((levels.get(horizontalKey(column.getX() + dx, column.getZ() + dz)) & mask) != 0) return true;
            }
        }
        return false;
    }

    private static long horizontalKey(int x, int z) {
        return (long) x << 32 | (z & 0xFFFFFFFFL);
    }
}

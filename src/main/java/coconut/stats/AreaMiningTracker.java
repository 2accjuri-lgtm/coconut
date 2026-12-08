package coconut.stats;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ObjLongConsumer;

final class AreaMiningTracker {
    static final long RESPONSE_NANOS = 1_500_000_000L;
    private static final long BURST_NANOS = 250_000_000L;

    private static final class Break {
        final BlockPos center;
        final Direction.Axis axis;
        final long sentAt;
        final long sessionSecond;
        final boolean recognizedTool;
        final Map<BlockPos, String> neighbors = new LinkedHashMap<>();
        long firstChange;
        long lastChange;

        Break(BlockPos center, Direction.Axis axis, long sentAt, long sessionSecond, boolean recognizedTool) {
            this.center = center;
            this.axis = axis;
            this.sentAt = sentAt;
            this.sessionSecond = sessionSecond;
            this.recognizedTool = recognizedTool;
        }

        boolean includes(BlockPos pos) {
            int dx = pos.getX() - center.getX();
            int dy = pos.getY() - center.getY();
            int dz = pos.getZ() - center.getZ();
            return !center.equals(pos) && Math.abs(dx) <= 1 && Math.abs(dy) <= 1 && Math.abs(dz) <= 1
                && axis.choose(dx, dy, dz) == 0;
        }

        boolean shouldCount() {
            return recognizedTool || (neighbors.size() >= 2 && lastChange - firstChange <= BURST_NANOS);
        }
    }

    private final Deque<Break> pending = new ArrayDeque<>();

    void begin(BlockPos center, Direction.Axis axis, long now, long sessionSecond, boolean recognizedTool) {
        pending.addLast(new Break(center.toImmutable(), axis, now, sessionSecond, recognizedTool));
    }

    boolean hasPending() {
        return !pending.isEmpty();
    }

    void observe(BlockPos pos, String block, long now) {
        var newestFirst = pending.descendingIterator();
        while (newestFirst.hasNext()) {
            Break hit = newestFirst.next();
            if (now - hit.sentAt >= RESPONSE_NANOS) return;
            if (!hit.includes(pos)) continue;
            if (hit.neighbors.isEmpty()) hit.firstChange = now;
            if (hit.neighbors.putIfAbsent(pos.toImmutable(), block) == null) hit.lastChange = now;
            return;
        }
    }

    void finish(long now, ObjLongConsumer<String> record) {
        while (!pending.isEmpty() && now - pending.getFirst().sentAt >= RESPONSE_NANOS) {
            Break hit = pending.removeFirst();
            if (!hit.shouldCount()) continue;
            for (String id : hit.neighbors.values()) record.accept(id, hit.sessionSecond);
        }
    }

    void cancel(BlockPos center) {
        pending.removeIf(hit -> hit.center.equals(center));
    }

    void clear() {
        pending.clear();
    }
}

package coconut.modules.macros;

import java.util.ArrayDeque;

import static java.util.concurrent.TimeUnit.MINUTES;
import static java.util.concurrent.TimeUnit.HOURS;

final class AncientHarvestRate {
    private static final long EARLIEST = MINUTES.toNanos(1);
    private static final long WINDOW = MINUTES.toNanos(5);

    record Rates(boolean available, double sessionPerHour, long nextHour) {}
    private record Pickup(long time, int count) {}

    private final ArrayDeque<Pickup> pickups = new ArrayDeque<>();
    private int recentTotal;

    void reset() {
        pickups.clear();
        recentTotal = 0;
    }

    void collected(long now, int count) {
        expire(now);
        pickups.addLast(new Pickup(now, count));
        recentTotal += count;
    }

    Rates rates(long now, long elapsed, int total) {
        if (elapsed < EARLIEST) return new Rates(false, 0, 0);
        expire(now);
        double perHour = (double) total * HOURS.toNanos(1) / elapsed;
        long nextHour = Math.round((double) recentTotal * HOURS.toNanos(1) / Math.min(elapsed, WINDOW));
        return new Rates(true, perHour, nextHour);
    }

    private void expire(long now) {
        while (!pickups.isEmpty() && now - pickups.getFirst().time() >= WINDOW) {
            recentTotal -= pickups.removeFirst().count();
        }
    }
}

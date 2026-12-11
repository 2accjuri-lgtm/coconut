package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Erkennt ein geschuetztes Gebiet: der Server setzt hier (fast) jeden Abbau zurueck. Zaehlt in den letzten 3 min jeden
 * abgebauten Block und jeden, der danach wieder da war. Geschuetzt = mindestens 8 zurueckgesetzt, an mindestens 4
 * verschiedenen Stellen, und mindestens die Haelfte aller Abbauten. Einzelne Ruecksetzer (Anti-Cheat, Lag) - auch 20 %
 * ueber laengere Zeit - zaehlen so nicht als Schutz.
 */
final class AncientResetWatch {
    static final long WINDOW_MS = 180_000;
    static final int MIN_RESETS = 8;
    static final int MIN_BLOCKS = 4;
    static final double MIN_SHARE = 0.5;

    /** {Zeit, Position, 1 = zurueckgesetzt / 0 = abgebaut}. */
    private final ArrayDeque<long[]> events = new ArrayDeque<>();

    void broke(long now, BlockPos pos) {
        events.addLast(new long[] {now, pos.asLong(), 0});
        trim(now);
    }

    void reset(long now, BlockPos pos) {
        events.addLast(new long[] {now, pos.asLong(), 1});
        trim(now);
    }

    boolean protectedArea(long now) {
        trim(now);
        int resets = 0, broken = 0;
        Set<Long> places = new HashSet<>();
        for (long[] e : events) {
            if (e[2] == 1) {
                resets++;
                places.add(e[1]);
            } else broken++;
        }
        return resets >= MIN_RESETS && places.size() >= MIN_BLOCKS && resets >= MIN_SHARE * Math.max(broken, resets);
    }

    int resets() {
        int n = 0;
        for (long[] e : events) n += (int) e[2];
        return n;
    }

    void clear() {
        events.clear();
    }

    private void trim(long now) {
        while (!events.isEmpty() && events.peekFirst()[0] < now - WINDOW_MS) events.removeFirst();
    }
}

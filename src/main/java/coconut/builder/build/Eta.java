package coconut.builder.build;

import java.util.ArrayDeque;

/**
 * Timer fuer Bauen und Abbauen: wie lange er schon arbeitet (die Uhr steht, solange er angehalten ist)
 * und ungefaehr wie lange noch - aus dem Tempo der letzten {@value #WINDOW_MS} ms Arbeit, damit
 * Kistentouren oder Pausen von vorhin die Schaetzung nicht dauerhaft verderben.
 */
public final class Eta {
    private static final long WINDOW_MS = 120_000;
    private static final long SAMPLE_MS = 2_000;
    /** Erst ab so viel Fortschritt im Fenster gibt es eine Schaetzung. */
    private static final int MIN_BLOCKS = 5;
    private static final long MIN_MS = 15_000;

    /** Aufsummierte Arbeitszeit bis zum letzten Update. */
    private long workMs;
    /** Wanduhr beim letzten Update (0 = angehalten). */
    private long lastWall;
    /** Stichproben {Arbeitszeit, erledigte Bloecke}. */
    private final ArrayDeque<long[]> samples = new ArrayDeque<>();
    private int done;
    private int total;

    public void reset() {
        workMs = 0;
        lastWall = 0;
        samples.clear();
        done = 0;
        total = 0;
    }

    /** Jeden Tick, waehrend er arbeitet. */
    public void update(int done, int total) {
        long wall = System.currentTimeMillis();
        if (lastWall != 0) workMs += Math.min(wall - lastWall, 1_000); // Ruckler/Ladebildschirm nicht mitzaehlen
        lastWall = wall;
        this.done = done;
        this.total = total;
        if (samples.isEmpty() || workMs - samples.peekLast()[0] >= SAMPLE_MS) samples.addLast(new long[] {workMs, done});
        while (samples.size() > 1 && workMs - samples.peekFirst()[0] > WINDOW_MS) samples.removeFirst();
    }

    /** Angehalten: die Uhr bleibt stehen. */
    public void pause() { lastWall = 0; }

    public long elapsedMs() { return workMs; }

    /** Geschaetzte Restzeit in ms, -1 = noch keine Schaetzung. */
    public long remainingMs() {
        if (samples.isEmpty() || total <= 0) return -1;
        if (done >= total) return 0;
        long[] first = samples.peekFirst();
        long dt = workMs - first[0];
        long db = done - first[1];
        if (dt < MIN_MS || db < MIN_BLOCKS) return -1;
        return (long) ((total - done) * (double) dt / db);
    }

    /** "4:12" bzw. "1:05:03". */
    public static String format(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, sec) : String.format("%d:%02d", m, sec);
    }

    /** "4:12 · noch ca. 6:30" (ohne Schaetzung nur die Zeit), leer vor dem ersten Start. */
    public String text() {
        if (workMs == 0 && lastWall == 0) return "";
        long rest = remainingMs();
        return format(workMs) + (rest > 0 ? " · noch ca. " + format(rest) : "");
    }
}

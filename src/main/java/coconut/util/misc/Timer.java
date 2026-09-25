package coconut.util.misc;

/**
 * Einfache Stoppuhr auf Basis der Systemzeit.
 *
 * <p>Typische Verwendung: {@code if (timer.finished(delay)) { ...; timer.reset(); }}
 */
public class Timer {
    private long start = System.currentTimeMillis();

    public void reset() {
        start = System.currentTimeMillis();
    }

    public long elapsed() {
        return System.currentTimeMillis() - start;
    }

    public boolean finished(long millis) {
        return elapsed() >= millis;
    }

    /** Laeuft die Uhr ab, wird sie zurueckgesetzt und {@code true} geliefert. */
    public boolean tryReset(long millis) {
        if (!finished(millis)) return false;
        reset();
        return true;
    }
}

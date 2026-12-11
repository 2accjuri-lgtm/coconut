package coconut.modules.macros;

/**
 * Arbeits-Waechter: misst nicht die Position, sondern ob der Bot arbeitet - neu aufgedecktes Gestein und abgebautes
 * Debris. Pendeln, Kreisen und "plant und verwirft"-Schleifen bewegen ihn, liefern aber keine Arbeit; genau das faengt er.
 * <p>
 * An den Logs vom 09./10.12. geeicht: 120 s mit weniger als 100 neuen Bloecken und keinem Debris loesten 122-mal aus,
 * nur 6 % davon kamen von selbst wieder in Gang (normal sind 650-790 neue Bloecke pro Minute).
 * <p>
 * Stufe 1 ({@link Verdict#RESET}) nach {@link #STALL_TICKS} Ticks ohne Arbeit: oertlichen Plan verwerfen. Kommt danach
 * {@link #LEAVE_TICKS} Ticks lang wieder nichts: Stufe 2 ({@link Verdict#LEAVE}) = weg von hier (/rtp).
 * Ticks, in denen Warten richtig ist (Lava-Flucht, wartendes Debris, Finder-Umfrage), zaehlen nicht.
 */
final class AncientWorkWatch {
    static final int STALL_TICKS = 2400;
    static final int LEAVE_TICKS = 1200;
    /** So viel Arbeit (neues Gestein; ein Debris zaehlt {@link #DEBRIS_WORK}) gilt als Fortschritt. */
    static final long MIN_WORK = 100;
    static final long DEBRIS_WORK = MIN_WORK;
    /** Weiter als so viele Bloecke auf einmal: Teleport (/rtp, /spawn) - neue Stelle, neue Rechnung. */
    static final int TELEPORT_DISTANCE = 64;

    enum Verdict { OK, RESET, LEAVE }

    private long baseline = -1;
    private int idle;
    private boolean warned;
    private int lastX, lastY, lastZ;
    private boolean hasLast;

    void reset() {
        baseline = -1;
        idle = 0;
        warned = false;
        hasLast = false;
    }

    /** Ticks seit der letzten Arbeit (ohne die erlaubten Wartezeiten). */
    int idleTicks() {
        return idle;
    }

    /** Stufe 1 ist schon passiert, jetzt laeuft die Frist bis zum Weggehen. */
    boolean warned() {
        return warned;
    }

    /**
     * Ein Tick.
     * @param work Arbeitszaehler (darf zurueckgesetzt werden - dann wird neu angesetzt, die Wartezeit laeuft weiter)
     * @param exempt Warten ist gerade richtig: dieser Tick zaehlt nicht
     */
    Verdict tick(long work, boolean exempt, int x, int y, int z) {
        if (hasLast && Math.max(Math.abs(x - lastX), Math.max(Math.abs(y - lastY), Math.abs(z - lastZ))) > TELEPORT_DISTANCE) {
            reset();
        }
        lastX = x;
        lastY = y;
        lastZ = z;
        hasLast = true;
        if (baseline < 0 || work < baseline) baseline = work;
        if (work - baseline >= MIN_WORK) {
            baseline = work;
            idle = 0;
            warned = false;
            return Verdict.OK;
        }
        if (exempt) return Verdict.OK;
        idle++;
        if (!warned && idle >= STALL_TICKS) {
            warned = true;
            idle = 0;
            return Verdict.RESET;
        }
        if (warned && idle >= LEAVE_TICKS) {
            warned = false;
            idle = 0;
            return Verdict.LEAVE;
        }
        return Verdict.OK;
    }
}

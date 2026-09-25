package coconut.util.misc;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Ein Wertebereich mit unterer und oberer Grenze.
 *
 * <p>Gedacht fuer randomisierte Verzoegerungen: statt eines festen Wertes gibt
 * {@link #random()} bei jedem Aufruf einen neuen Wert zwischen {@link #min} und
 * {@link #max} zurueck. Unveraenderlich - {@link #with} liefert eine neue Instanz.
 */
public final class Range {
    public final double min;
    public final double max;

    public Range(double min, double max) {
        this.min = Math.min(min, max);
        this.max = Math.max(min, max);
    }

    public Range with(double min, double max) {
        return new Range(min, max);
    }

    public Range withMin(double min) {
        return new Range(min, Math.max(min, max));
    }

    public Range withMax(double max) {
        return new Range(Math.min(min, max), max);
    }

    /** Zufaelliger Wert im Bereich. Bei min == max ohne Zufall. */
    public double random() {
        return min == max ? min : ThreadLocalRandom.current().nextDouble(min, max);
    }

    /** Zufaelliger ganzzahliger Wert im Bereich, beide Grenzen eingeschlossen. */
    public int randomInt() {
        int lo = (int) Math.round(min);
        int hi = (int) Math.round(max);
        return lo >= hi ? lo : ThreadLocalRandom.current().nextInt(lo, hi + 1);
    }

    /** Zufaellige Millisekunden-Verzoegerung im Bereich. */
    public long randomMillis() {
        return randomInt();
    }

    public boolean contains(double value) {
        return value >= min && value <= max;
    }

    @Override
    public String toString() {
        return format(min) + " - " + format(max);
    }

    private static String format(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format("%.2f", v);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Range other)) return false;
        return Double.compare(min, other.min) == 0 && Double.compare(max, other.max) == 0;
    }

    @Override
    public int hashCode() {
        return Double.hashCode(min) * 31 + Double.hashCode(max);
    }
}

package coconut.market;

import java.util.Locale;

/** Geldbetraege lesen und schreiben, so wie der Server sie zeigt: {@code $4,444}, {@code $1.5K}. */
public final class Money {
    private Money() {}

    /**
     * Liest einen Betrag. Tausender-Kommas und Kurzformen (K, M, B) sind erlaubt.
     *
     * @return der Betrag in $, oder -1, wenn der Text kein Betrag ist
     */
    public static double parse(String raw) {
        if (raw == null) return -1;

        String s = raw.trim().replace("$", "").replace(" ", "").replace("_", "");
        if (s.isEmpty()) return -1;

        double multiplier = 1.0;
        char last = Character.toLowerCase(s.charAt(s.length() - 1));
        switch (last) {
            case 'k' -> multiplier = 1_000.0;
            case 'm' -> multiplier = 1_000_000.0;
            case 'b' -> multiplier = 1_000_000_000.0;
            default -> {
            }
        }
        if (multiplier != 1.0) s = s.substring(0, s.length() - 1);

        // Kommas sind Tausendertrenner - der Punkt ist das Komma. Ausser es sind mehrere Punkte (1.000.000):
        // dann sind auch die Punkte Tausendertrenner (HugoSMP schreibt beides)
        s = s.replace(",", "");
        if (s.matches("\\d{1,3}(\\.\\d{3}){2,}")) s = s.replace(".", "");
        if (s.isEmpty() || !s.matches("\\d+(\\.\\d+)?")) return -1;

        try {
            double value = Double.parseDouble(s) * multiplier;
            return Double.isFinite(value) ? value : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Eine Stueckzahl (immer ganz): Punkte und Kommas sind hier nur Tausendertrenner ({@code 20,000}, {@code 1.000.000},
     * {@code 100.000}); k/m/b als Abkuerzung. -1, wenn unlesbar.
     */
    public static double parseCount(String raw) {
        if (raw == null) return -1;
        String s = raw.trim().replace("$", "").replace(" ", "").replace("_", "");
        if (s.isEmpty()) return -1;
        char last = Character.toLowerCase(s.charAt(s.length() - 1));
        // Mit Abkuerzung (1.5k) bleibt der Punkt ein Komma
        if (last == 'k' || last == 'm' || last == 'b') return parse(s);
        s = s.replace(",", "").replace(".", "");
        if (!s.matches("\\d+")) return -1;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** {@code $4,444} bzw. {@code $54.69} - Cent nur, wenn der Betrag klein ist. */
    public static String format(double value) {
        if (!Double.isFinite(value)) return "-";
        if (Math.abs(value) >= 1000 || value == Math.rint(value)) return String.format(Locale.ROOT, "$%,.0f", value);
        return String.format(Locale.ROOT, "$%,.2f", value);
    }

    /** Auf die kleinste Preiseinheit abrunden. */
    public static double roundDown(double value, double step) {
        if (step <= 0) return value;
        return Math.floor(value / step + 1e-9) * step;
    }

    /** Auf die kleinste Preiseinheit aufrunden. */
    public static double roundUp(double value, double step) {
        if (step <= 0) return value;
        return Math.ceil(value / step - 1e-9) * step;
    }
}

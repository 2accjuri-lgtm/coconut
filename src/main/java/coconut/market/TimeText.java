package coconut.market;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Laufzeiten wie {@code 23h 59m 59s} oder {@code 1d 2h} lesen und ausgeben. */
public final class TimeText {
    private static final Pattern PART = Pattern.compile("(\\d+)\\s*([dhms])", Pattern.CASE_INSENSITIVE);

    private TimeText() {}

    /** @return Sekunden, oder -1, wenn nichts Lesbares drinsteht */
    public static long parseSeconds(String raw) {
        if (raw == null) return -1;

        Matcher m = PART.matcher(raw);
        long total = 0;
        boolean any = false;
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            total += switch (Character.toLowerCase(m.group(2).charAt(0))) {
                case 'd' -> n * 86_400;
                case 'h' -> n * 3_600;
                case 'm' -> n * 60;
                default -> n;
            };
            any = true;
        }
        return any ? total : -1;
    }

    /** {@code 4m}, {@code 2h 14m} - fuer Logs. */
    public static String formatHours(double hours) {
        if (!Double.isFinite(hours)) return "unbekannt";
        long minutes = Math.round(hours * 60);
        if (minutes < 60) return minutes + "m";
        return String.format(Locale.ROOT, "%dh %dm", minutes / 60, minutes % 60);
    }
}

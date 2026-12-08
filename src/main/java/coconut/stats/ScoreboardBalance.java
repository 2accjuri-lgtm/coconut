package coconut.stats;

import coconut.market.Money;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class ScoreboardBalance {
    private static final Pattern STYLE = Pattern.compile("§.|[\\p{Co}\\p{So}\\p{Cntrl}]");
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern AMOUNT = Pattern.compile(
        "^([+−-]?)\\s*[$€]?\\s*(\\d[\\d.,_ ]*)\\s*([kmb]?)\\s*(?:[$€]|coins?|münzen)?$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final Pattern labels;

    ScoreboardBalance(String configuredLabels) {
        String alternatives = Arrays.stream(configuredLabels.split(","))
            .map(String::strip).filter(label -> !label.isEmpty())
            .map(Pattern::quote).collect(Collectors.joining("|"));
        labels = alternatives.isEmpty() ? null : Pattern.compile(
            "^[»›•|: ]*(?:" + alternatives + ")(?=$|[ :|=–-])(?:\\s*[:|=]\\s*|\\s+[–-]\\s+|\\s+)?(.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    double read(String left, String right) {
        if (labels == null) return Double.NaN;
        Matcher label = labels.matcher(clean(left));
        if (!label.matches()) return Double.NaN;
        String inline = label.group(1).strip();
        String token = inline.isEmpty() ? clean(right) : inline;
        if (token.startsWith("$") || token.startsWith("€")) token = token.substring(1).stripLeading();
        Matcher amount = AMOUNT.matcher(token);
        if (!amount.matches()) return Double.NaN;

        String digits = amount.group(2).replace(" ", "").replace("_", "");
        String suffix = amount.group(3);
        if (digits.contains(",") && digits.contains(".")) {
            digits = digits.lastIndexOf(',') > digits.lastIndexOf('.')
                ? digits.replace(".", "").replace(',', '.') : digits.replace(",", "");
        } else if (suffix.isEmpty() && digits.matches("\\d{1,3}([.,]\\d{3})+")) {
            digits = digits.replace(",", "").replace(".", "");
        } else {
            digits = digits.replace(',', '.');
        }

        double value = Money.parse(digits + suffix);
        if (value < 0) return Double.NaN;
        return switch (amount.group(1)) {
            case "-", "−" -> -value;
            default -> value;
        };
    }

    private static String clean(String text) {
        return SPACES.matcher(STYLE.matcher(text).replaceAll(" ")).replaceAll(" ").strip();
    }
}

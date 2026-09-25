package coconut.market;

import java.util.List;
import java.util.Locale;

/**
 * Das Ergebnis der Bewertung eines Items - mit allen Zahlen, damit jede Entscheidung
 * nachvollziehbar ist.
 */
public record Decision(Action action, String itemKey, String itemName, int stackSize,
                       double buyUnit, double sellUnit, long quantity,
                       ProfitCalculator.ProfitResult profit, double demandScore,
                       double fillHours, double sellHours, RiskManager.Level risk,
                       List<String> reasons, double score) {

    public enum Action { BUY, REJECTED }

    /** Die Logzeilen wie im Pflichtenheft: {@code [OPPORTUNITY]} oder {@code [REJECTED]}. */
    public String toLog() {
        StringBuilder sb = new StringBuilder();
        if (action == Action.BUY) {
            sb.append("[OPPORTUNITY]\n");
            line(sb, "Item", itemName + " (" + itemKey + ")");
            line(sb, "Buy price", unit(buyUnit));
            line(sb, "Expected sell price", unit(sellUnit));
            line(sb, "Quantity", quantity + " (" + stacks(quantity) + ")");
            line(sb, "Fees", Money.format(profit.fees()));
            line(sb, "Expected profit", Money.format(profit.profit()) + " (" + Money.format(profit.profitPerUnit())
                + "/unit, " + Money.format(profit.profitPerStack()) + "/stack)");
            line(sb, "Margin", String.format(Locale.ROOT, "%.1f%%", profit.margin() * 100));
            line(sb, "Demand score", String.format(Locale.ROOT, "%.0f/100", demandScore));
            line(sb, "Expected fill time", TimeText.formatHours(fillHours));
            line(sb, "Expected sell time", TimeText.formatHours(sellHours));
            line(sb, "Profit per hour", Money.format(profit.profitPerHour()));
            line(sb, "Required capital", Money.format(profit.requiredCapital()));
            line(sb, "Risk", risk.name());
            line(sb, "Decision", "BUY");
        } else {
            sb.append("[REJECTED]\n");
            line(sb, "Item", itemName + " (" + itemKey + ")");
            line(sb, "Reason", reasons.isEmpty() ? "-" : String.join("; ", reasons));
            if (profit != null) {
                line(sb, "Expected margin", String.format(Locale.ROOT, "%.1f%%", profit.margin() * 100));
                line(sb, "Required capital", Money.format(profit.requiredCapital()));
            }
            if (Double.isFinite(sellHours)) line(sb, "Expected sell time", TimeText.formatHours(sellHours));
            line(sb, "Demand score", String.format(Locale.ROOT, "%.0f/100", demandScore));
        }
        return sb.toString();
    }

    /** Eine Zeile fuer den Chat. */
    public String summary() {
        if (action == Action.BUY) {
            return String.format(Locale.ROOT, "%s: kaufen %d zu %s, verkaufen zu %s - %s Gewinn (%.1f%%), %s",
                itemName, quantity, Money.format(buyUnit), Money.format(sellUnit), Money.format(profit.profit()),
                profit.margin() * 100, TimeText.formatHours(fillHours + sellHours));
        }
        return itemName + ": " + (reasons.isEmpty() ? "abgelehnt" : reasons.get(0));
    }

    private String unit(double value) {
        return Money.format(value) + "/unit (" + Money.format(value * stackSize) + "/stack)";
    }

    private String stacks(long units) {
        return String.format(Locale.ROOT, "%.1f stacks", units / (double) Math.max(1, stackSize));
    }

    private static void line(StringBuilder sb, String label, String value) {
        sb.append(label).append(": ").append(value).append('\n');
    }
}

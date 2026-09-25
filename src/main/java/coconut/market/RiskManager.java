package coconut.market;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Schutzmechanismen: jede Grenze wird geprueft, und jeder Verstoss steht mit Zahlen im Grund.
 * Im Zweifel wird nicht gehandelt - fehlen Daten, ist das ein Grund, kein Ratespiel.
 */
public final class RiskManager {
    public enum Level { LOW, MEDIUM, HIGH }

    /** Alles, was fuer die Entscheidung ueber einen Trade bekannt ist. */
    public record Candidate(String itemKey, boolean tradeable, PriceAnalyzer.PriceStats price,
                            DemandAnalyzer.DemandStats demand, ProfitCalculator.ProfitResult profit,
                            double fillHours, double sellHours) {}

    /** @param reasons leer = alles in Ordnung */
    public record Assessment(List<String> reasons, Level level) {
        public boolean accepted() {
            return reasons.isEmpty();
        }
    }

    private RiskManager() {}

    public static Assessment assess(Candidate c, Portfolio portfolio, long now, MarketConfig config) {
        List<String> reasons = new ArrayList<>();
        PriceAnalyzer.PriceStats price = c.price();
        DemandAnalyzer.DemandStats demand = c.demand();
        ProfitCalculator.ProfitResult profit = c.profit();

        if (config.emergencyStop) reasons.add("Emergency stop active");
        if (!c.tradeable()) reasons.add("Item not fungible (enchanted, damaged or with contents)");

        if (demand.observations() < config.minObservations || demand.observedHours() < config.minObservedHours) {
            reasons.add(String.format(Locale.ROOT, "Too little market data (%d scans over %s, need %d over %s)",
                demand.observations(), TimeText.formatHours(demand.observedHours()),
                config.minObservations, TimeText.formatHours(config.minObservedHours)));
        }
        if (!demand.knowsSales()) reasons.add("Sales speed unknown (needs scans sorted by price or time)");
        if (!demand.knowsFills()) reasons.add("Order fill speed unknown (needs order scans)");

        if (price.historicalMedian() > 0 && price.hasMarket()) {
            double deviation = Math.abs(price.lowestUnit() - price.historicalMedian()) / price.historicalMedian();
            if (deviation > config.extremeDeviation) {
                reasons.add(String.format(Locale.ROOT, "Extreme price (lowest %s vs median %s, %.0f%% off)",
                    Money.format(price.lowestUnit()), Money.format(price.historicalMedian()), deviation * 100));
            }
        }

        if (demand.score() < config.minDemandScore) {
            reasons.add(String.format(Locale.ROOT, "Demand too low (%.0f/100, need %.0f)", demand.score(), config.minDemandScore));
        }
        if (c.fillHours() > config.maxExpectedFillTimeHours) {
            reasons.add("Order would fill too slowly (" + TimeText.formatHours(c.fillHours()) + ", max "
                + TimeText.formatHours(config.maxExpectedFillTimeHours) + ")");
        }
        if (c.sellHours() > config.maxExpectedSellTimeHours) {
            reasons.add("Expected sell time too long (" + TimeText.formatHours(c.sellHours()) + ", max "
                + TimeText.formatHours(config.maxExpectedSellTimeHours) + ")");
        }

        if (profit != null) {
            if (profit.profit() < config.minProfit) {
                reasons.add("Profit below minimum (" + Money.format(profit.profit()) + ", need " + Money.format(config.minProfit) + ")");
            }
            if (profit.margin() < config.minMargin) {
                reasons.add(String.format(Locale.ROOT, "Margin below minimum (%.1f%%, need %.1f%%)", profit.margin() * 100, config.minMargin * 100));
            }

            double expectedDrop = -price.trendPerHour() * profit.holdHours();
            if (Double.isFinite(expectedDrop) && expectedDrop > config.maxPriceDrop) {
                reasons.add(String.format(Locale.ROOT, "Expected price drop %.1f%% while holding (max %.1f%%)",
                    expectedDrop * 100, config.maxPriceDrop * 100));
            }

            double itemLimit = config.availableBalance * config.maxItemCapitalUsage;
            if (portfolio.committed(c.itemKey()) + profit.requiredCapital() > itemLimit + 1e-6) {
                reasons.add("Item capital limit (" + Money.format(profit.requiredCapital()) + " > " + Money.format(itemLimit) + ")");
            }
            double totalLimit = config.availableBalance * config.maxTotalCapitalUsage;
            if (portfolio.committedTotal() + profit.requiredCapital() > totalLimit + 1e-6) {
                reasons.add("Total capital limit (" + Money.format(portfolio.committedTotal() + profit.requiredCapital())
                    + " > " + Money.format(totalLimit) + ")");
            }
        }

        long last = portfolio.lastActionAt(c.itemKey());
        if (last != Long.MIN_VALUE && now - last < config.actionCooldownSeconds * 1000) reasons.add("Cooldown");

        return new Assessment(reasons, level(c, config));
    }

    /** Einschaetzung des Restrisikos, auch fuer angenommene Trades. */
    static Level level(Candidate c, MarketConfig config) {
        DemandAnalyzer.DemandStats d = c.demand();
        double trend = c.price().trendPerHour();

        if (d.stability() < 0.4 || trend < -0.02 || d.observations() < config.minObservations) return Level.HIGH;
        if (d.stability() >= 0.7 && d.observations() >= 2 * config.minObservations && d.score() >= config.minDemandScore + 20) {
            return Level.LOW;
        }
        return Level.MEDIUM;
    }
}

package coconut.market;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Bewertet jedes beobachtete Item und entscheidet: kaufen oder nicht - mit Begruendung.
 *
 * <p>Ablauf pro Item:
 * <ol>
 *   <li>Preise und Nachfrage aus dem Verlauf ({@link PriceAnalyzer}, {@link DemandAnalyzer}).</li>
 *   <li>Verkaufspreis ({@link SellManager}) und Orderpreis ({@link OrderManager}) - ueberbieten
 *       nur, wenn es sich rechnet.</li>
 *   <li>Menge: begrenzt durch Kapital (pro Item und gesamt), Hoechstmenge und durch die
 *       Nachfrage - nicht mehr, als in der erlaubten Verkaufszeit weggeht.</li>
 *   <li>Zeiten: bis die Order voll ist und bis alles verkauft ist.</li>
 *   <li>Gewinn ({@link ProfitCalculator}) und Pruefung ({@link RiskManager}).</li>
 * </ol>
 *
 * <p>Rangfolge der Kaufgelegenheiten: Gewinn pro Stunde, abgeschwaecht durch das Risiko.
 * Ein Item mit 30 % Marge, das kaum verkauft wird, faellt so hinter eines mit 8 %, das
 * staendig weggeht.
 */
public final class TradingStrategy {
    private TradingStrategy() {}

    public static List<Decision> evaluate(MarketHistory history, Portfolio portfolio, long now, MarketConfig config) {
        List<Decision> decisions = new ArrayList<>();
        for (ItemHistory h : history.all()) {
            // Nur Items der Beobachtungsliste, und nur solche, die gerade im Auktionshaus beobachtet werden
            if (!config.watches(h.itemKey)) continue;
            if (h.lastSeen < 0 || now - h.lastSeen > config.lookbackHours * 3_600_000) continue;
            decisions.add(evaluate(h, portfolio, now, config));
        }

        decisions.sort(Comparator.comparing((Decision d) -> d.action() != Decision.Action.BUY)
            .thenComparing(Comparator.comparingDouble(Decision::score).reversed()));
        return decisions;
    }

    public static Decision evaluate(ItemHistory h, Portfolio portfolio, long now, MarketConfig config) {
        PriceAnalyzer.PriceStats price = PriceAnalyzer.analyze(h, now, config);
        DemandAnalyzer.DemandStats demand = DemandAnalyzer.analyze(h, now, config, price);
        int stack = Math.max(1, h.maxCount);

        if (!price.hasMarket()) {
            String why = h.lastSeen >= 0 && config.pricesTooOld(h.lastSeen, now)
                ? String.format(java.util.Locale.ROOT, "No current listings - last seen %d min ago (older than %.0f min, waiting for the next scan)",
                    (now - h.lastSeen) / 60_000, config.maxPriceAgeMinutes)
                : "No current listings - market price unknown";
            return rejected(h, stack, demand, why, null, Double.NaN);
        }

        double sellUnit = SellManager.plan(price, 0, config);
        OrderManager.BuyPlan buy = OrderManager.plan(price, sellUnit, stack, config);
        if (!buy.ok()) {
            Decision d = rejected(h, stack, demand, buy.reason(), null, Double.NaN);
            return withPrices(d, buy.unitPrice(), sellUnit);
        }

        // Menge: Kapital, Hoechstmenge, Nachfrage
        double unitCost = buy.unitPrice() * (1 + config.orderFeePercent);
        long byItemCapital = (long) Math.floor((config.availableBalance * config.maxItemCapitalUsage - portfolio.committed(h.itemKey)) / unitCost);
        long byTotalCapital = (long) Math.floor((config.availableBalance * config.maxTotalCapitalUsage - portfolio.committedTotal()) / unitCost);
        long byDemand = demand.knowsSales()
            ? (long) Math.floor(demand.salesPerHour() * config.maxExpectedSellTimeHours) - PriceAnalyzer.listedUnitsAtOrBelow(h, now, sellUnit)
            : 0;

        long quantity = Math.min(config.maxOrderQuantity, Math.min(byItemCapital, Math.min(byTotalCapital, byDemand)));
        if (quantity >= stack) quantity -= quantity % stack;   // ganze Stacks - ein Angebot fasst einen Stack

        if (quantity < config.minOrderQuantity) {
            String limit;
            if (!demand.knowsSales()) limit = "Sales speed unknown (needs scans sorted by price or time)";
            else if (byDemand < config.minOrderQuantity) limit = String.format(Locale.ROOT,
                "Demand too low for a trade (sells %.0f/h, %d already listed at or below %s)",
                demand.salesPerHour(), PriceAnalyzer.listedUnitsAtOrBelow(h, now, sellUnit), Money.format(sellUnit));
            else limit = "Not enough free capital for a minimum order";
            return withPrices(rejected(h, stack, demand, limit, null, Double.NaN), buy.unitPrice(), sellUnit);
        }

        double fillHours = DemandAnalyzer.expectedFillHours(h, demand, buy.unitPrice(), quantity);
        double sellHours = DemandAnalyzer.expectedSellHours(h, now, demand, sellUnit, quantity);
        ProfitCalculator.ProfitResult profit = ProfitCalculator.calculate(buy.unitPrice(), sellUnit, quantity, stack,
            fillHours + sellHours, config);

        RiskManager.Candidate candidate = new RiskManager.Candidate(h.itemKey, h.tradeable, price, demand, profit, fillHours, sellHours);
        RiskManager.Assessment risk = RiskManager.assess(candidate, portfolio, now, config);

        double score = score(profit, risk.level(), demand);
        return new Decision(risk.accepted() ? Decision.Action.BUY : Decision.Action.REJECTED, h.itemKey, h.itemName, stack,
            buy.unitPrice(), sellUnit, quantity, profit, demand.score(), fillHours, sellHours, risk.level(), risk.reasons(), score);
    }

    /** Gewinn pro Stunde, abgeschwaecht durch Risiko und duenne Datenlage. */
    static double score(ProfitCalculator.ProfitResult profit, RiskManager.Level level, DemandAnalyzer.DemandStats demand) {
        if (profit == null || profit.profitPerHour() <= 0) return 0;

        double risk = switch (level) {
            case LOW -> 1.0;
            case MEDIUM -> 0.75;
            case HIGH -> 0.4;
        };
        return profit.profitPerHour() * risk * (0.5 + demand.score() / 200.0);
    }

    private static Decision rejected(ItemHistory h, int stack, DemandAnalyzer.DemandStats demand, String reason,
                                     ProfitCalculator.ProfitResult profit, double sellHours) {
        return new Decision(Decision.Action.REJECTED, h.itemKey, h.itemName, stack, 0, 0, 0, profit, demand.score(),
            Double.NaN, sellHours, RiskManager.Level.HIGH, List.of(reason), 0);
    }

    private static Decision withPrices(Decision d, double buyUnit, double sellUnit) {
        return new Decision(d.action(), d.itemKey(), d.itemName(), d.stackSize(), buyUnit, sellUnit, d.quantity(), d.profit(),
            d.demandScore(), d.fillHours(), d.sellHours(), d.risk(), d.reasons(), d.score());
    }
}

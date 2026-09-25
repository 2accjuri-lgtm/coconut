package coconut.market;

import java.util.Locale;

/**
 * Preis fuer eine eigene Kauf-Order.
 *
 * <p>Geliefert wird zuerst an die Order mit dem hoechsten Stueckpreis. Eine Order unter der
 * hoechsten fuellt sich erst, wenn die darueber voll sind - also wird knapp ueberboten. Bringt
 * schon das Ueberbieten die Mindestmarge nicht mehr, lohnt die Order nicht: dann wird nicht
 * gekauft, statt eine Order zu stellen, die nie beliefert wird.
 */
public final class OrderManager {
    private OrderManager() {}

    /** @param reason warum es keine Order gibt; {@code null}, wenn {@code unitPrice} gilt */
    public record BuyPlan(double unitPrice, double maxUnitPrice, String reason) {
        public boolean ok() {
            return reason == null;
        }
    }

    public static BuyPlan plan(PriceAnalyzer.PriceStats price, double sellUnit, int stackSize, MarketConfig config) {
        double max = Money.roundDown(ProfitCalculator.maxBuyUnit(sellUnit, stackSize, config), config.priceStep);

        if (price.topOrderUnit() <= 0) {
            return new BuyPlan(0, max, "No competing buy orders - fill speed unknown");
        }

        double top = price.topOrderUnit();
        double desired = Money.roundUp(Math.max(top * (1 + config.outbidPercent), top + config.priceStep), config.priceStep);

        if (desired > max) {
            return new BuyPlan(desired, max, String.format(Locale.ROOT,
                "Outbidding not worth it (top order %s, would need %s, max for %.0f%% margin %s)",
                Money.format(top), Money.format(desired), config.minMargin * 100, Money.format(max)));
        }
        return new BuyPlan(desired, max, null);
    }
}

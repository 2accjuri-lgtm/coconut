package coconut.market;

/**
 * Verkaufspreis fuer eigene Ware.
 *
 * <p>Nicht der hoechste Preis, sondern knapp unter dem guenstigsten (bereinigten) Angebot -
 * wer am billigsten ist, wird zuerst gekauft. Ist das guenstigste Angebot aber ein
 * Ausverkauf deutlich unter dem Median der Vergangenheit, wird der nicht mitgemacht: dann gilt
 * der Median minus der erlaubten Abweichung, und das Angebot braucht eben laenger. Unter den
 * Mindestpreis (Mindestgewinn) geht es nie.
 */
public final class SellManager {
    private SellManager() {}

    /**
     * @param minUnit kleinster erlaubter Stueckpreis (0 = keiner)
     * @return Stueckpreis, oder 0, wenn es keinen Marktpreis gibt
     */
    public static double plan(PriceAnalyzer.PriceStats price, double minUnit, MarketConfig config) {
        if (!price.hasMarket()) return 0;

        double base = price.lowestUnit();
        double floor = price.historicalMedian() * (1 - config.maxDipBelowHistory);
        if (price.historicalMedian() > 0 && base < floor) base = floor;

        double sell = Money.roundDown(base * (1 - config.undercutPercent), config.priceStep);
        if (minUnit > 0 && sell < minUnit) sell = Money.roundUp(minUnit, config.priceStep);
        return sell;
    }

    /** Kleinster Stueckpreis, der bei diesem Einkauf noch Mindestmarge und Mindestgewinn bringt. */
    public static double minUnitFor(double buyUnit, long quantity, int stackSize, MarketConfig config) {
        if (quantity <= 0) return 0;

        double cost = buyUnit * (1 + config.orderFeePercent);
        double byMargin = cost * (1 + config.minMargin);
        double byProfit = cost + config.minProfit / quantity;
        long perListing = Math.max(1, Math.min(stackSize, quantity));
        double listingPerUnit = config.listingFee / perListing;
        double needed = Math.max(byMargin, byProfit) + listingPerUnit;

        // Die Steuerstufe haengt am Preis, der Preis an der Steuer: ein hoeherer Preis kann in eine
        // hoehere Stufe rutschen. Die Stufen steigen nur an - nach wenigen Runden steht der Wert
        double unit = needed / (1 - config.sellCostRate(needed * perListing));
        for (int i = 0; i < 4; i++) {
            double next = needed / (1 - config.sellCostRate(unit * perListing));
            if (next <= unit) break;
            unit = next;
        }
        return unit;
    }
}

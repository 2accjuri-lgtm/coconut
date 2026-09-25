package coconut.market;

/**
 * Gewinnrechnung eines Trades - mit allen Gebuehren, nicht nur Verkaufspreis minus Einkauf.
 *
 * <pre>
 * Einkauf        = Menge x Kaufpreis x (1 + Order-Gebuehr)
 * Verkaufserloes = Menge x Verkaufspreis x (1 - Verkaufsgebuehr - Einstellgebuehr - Steuer)
 *                  - Angebote x feste Angebotsgebuehr
 *                  (Steuerstufe nach dem Preis eines Angebots = ein Stack)
 * Gewinn         = Verkaufserloes - Einkauf
 * Marge          = Gewinn / Einkauf
 * Kapital-Effiz. = Gewinn / gebundenes Kapital
 * Gewinn/Stunde  = Gewinn / (Zeit bis die Order voll ist + Verkaufszeit)
 * </pre>
 *
 * Ein Angebot fasst hoechstens einen Stack; die Angebotsgebuehr faellt pro Stack an.
 */
public final class ProfitCalculator {
    private ProfitCalculator() {}

    public record ProfitResult(double buyUnit, double sellUnit, long quantity, int stackSize,
                               double buyCost, double revenue, double fees, double profit,
                               double margin, double requiredCapital, double capitalEfficiency,
                               double holdHours, double profitPerHour) {

        public double profitPerUnit() {
            return quantity == 0 ? 0 : profit / quantity;
        }

        public double profitPerStack() {
            return profitPerUnit() * stackSize;
        }
    }

    public static ProfitResult calculate(double buyUnit, double sellUnit, long quantity, int stackSize,
                                         double holdHours, MarketConfig config) {
        int stack = Math.max(1, stackSize);
        long listings = quantity <= 0 ? 0 : (quantity + stack - 1) / stack;

        double orderFee = buyUnit * quantity * config.orderFeePercent;
        double buyCost = buyUnit * quantity + orderFee;

        double gross = sellUnit * quantity;
        double listingPrice = sellUnit * Math.min(stack, Math.max(1, quantity));
        double sellFee = gross * (config.sellFeePercent + config.sellTaxRate(listingPrice));
        double listingFees = listings * config.listingFee + gross * config.listingFeePercent;
        double revenue = gross - sellFee - listingFees;

        double fees = orderFee + sellFee + listingFees;
        double profit = revenue - buyCost;
        double margin = buyCost > 0 ? profit / buyCost : 0;
        double perHour = holdHours > 0 && Double.isFinite(holdHours) ? profit / holdHours : 0;

        return new ProfitResult(buyUnit, sellUnit, quantity, stack, buyCost, revenue, fees, profit,
            margin, buyCost, margin, holdHours, perHour);
    }

    /**
     * Hoechster Stueck-Kaufpreis, bei dem der Verkauf zu {@code sellUnit} noch die Mindestmarge
     * bringt (Angebotsgebuehr auf einen vollen Stack verteilt).
     */
    public static double maxBuyUnit(double sellUnit, int stackSize, MarketConfig config) {
        int stack = Math.max(1, stackSize);
        double netUnit = sellUnit * (1 - config.sellCostRate(sellUnit * stack)) - config.listingFee / stack;
        return netUnit / (1 + config.minMargin) / (1 + config.orderFeePercent);
    }
}

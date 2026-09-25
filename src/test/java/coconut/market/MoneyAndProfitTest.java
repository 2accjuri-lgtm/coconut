package coconut.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Betraege lesen, Gewinn und Gebuehren rechnen. */
class MoneyAndProfitTest {
    @Test
    void parsesServerAmounts() {
        assertEquals(4444, Money.parse("$4,444"), 1e-9);
        assertEquals(100_000, Money.parse("$100,000"), 1e-9);
        assertEquals(1500, Money.parse("$1.5K"), 1e-9);
        assertEquals(2_000_000, Money.parse("$2M"), 1e-9);
        assertEquals(3_000_000_000.0, Money.parse("3b"), 1e-3);
        assertEquals(5, Money.parse("5"), 1e-9);
        assertEquals(12.5, Money.parse("$12.50"), 1e-9);
    }

    @Test
    void rejectsGarbage() {
        assertEquals(-1, Money.parse(null));
        assertEquals(-1, Money.parse(""));
        assertEquals(-1, Money.parse("$"));
        assertEquals(-1, Money.parse("abc"));
        assertEquals(-1, Money.parse("$-5"));
        assertEquals(-1, Money.parse("1.2.3"));
    }

    @Test
    void formatsLikeTheServer() {
        assertEquals("$4,444", Money.format(4444));
        assertEquals("$54.69", Money.format(54.6875));
        assertEquals("$5", Money.format(5));
    }

    /** Das Beispiel aus der Aufgabe: 10 Stacks Bambus, Order $3,500/Stack, Markt $4,444/Stack. */
    @Test
    void bambooExampleWithoutFees() {
        MarketConfig c = new MarketConfig();
        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(3500 / 64.0, 4444 / 64.0, 640, 64, 2.0, c);

        assertEquals(35_000, r.requiredCapital(), 1e-6);
        assertEquals(9_440, r.profit(), 1e-6);
        assertEquals(944, r.profitPerStack(), 1e-6);
        assertEquals(9_440 / 35_000.0, r.margin(), 1e-9);
        assertEquals(r.margin(), r.capitalEfficiency(), 1e-12);
        assertEquals(4_720, r.profitPerHour(), 1e-6);
        assertEquals(0, r.fees(), 1e-9);
    }

    @Test
    void feesAreSubtracted() {
        MarketConfig c = new MarketConfig();
        c.sellFeePercent = 0.05;
        c.listingFee = 10;
        c.orderFeePercent = 0.01;

        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(3500 / 64.0, 4444 / 64.0, 640, 64, 1.0, c);

        double orderFee = 35_000 * 0.01;
        double sellFee = 44_440 * 0.05;
        double listingFees = 10 * 10;   // 10 Stacks = 10 Angebote
        assertEquals(orderFee + sellFee + listingFees, r.fees(), 1e-6);
        assertEquals(44_440 - sellFee - listingFees - (35_000 + orderFee), r.profit(), 1e-6);
        assertTrue(r.margin() < 9_440 / 35_000.0);
    }

    @Test
    void partialStackStillPaysOneListing() {
        MarketConfig c = new MarketConfig();
        c.listingFee = 100;

        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(1, 2, 65, 64, 1.0, c);

        assertEquals(200, r.fees(), 1e-9);   // 65 Stueck = 2 Angebote
    }

    @Test
    void maxBuyPriceMeetsTheMinimumMargin() {
        MarketConfig c = new MarketConfig();
        c.minMargin = 0.10;
        c.sellFeePercent = 0.02;

        double max = ProfitCalculator.maxBuyUnit(100, 64, c);
        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(max, 100, 64, 64, 1, c);

        assertEquals(0.10, r.margin(), 1e-9);
    }

    @Test
    void lossIsNegativeProfit() {
        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(80, 70, 64, 64, 1, new MarketConfig());

        assertEquals(-640, r.profit(), 1e-9);
        assertTrue(r.margin() < 0);
    }

    @Test
    void infiniteHoldTimeGivesNoHourlyProfit() {
        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(1, 2, 64, 64, Double.POSITIVE_INFINITY, new MarketConfig());

        assertEquals(0, r.profitPerHour(), 1e-9);
    }
}

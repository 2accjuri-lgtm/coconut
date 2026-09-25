package coconut.market;

import static coconut.market.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Jede Grenze einzeln: ein guter Kandidat wird angenommen, jede Verletzung abgelehnt. */
class RiskManagerTest {
    private static final String KEY = "minecraft:bamboo";

    /** Ein Trade, der alle Standardgrenzen einhaelt. */
    private static RiskManager.Candidate good(Consumer<Builder> change) {
        Builder b = new Builder();
        change.accept(b);
        return b.build();
    }

    private static final class Builder {
        boolean tradeable = true;
        double lowest = 68;
        double historical = 68;
        double trend = 0;
        double salesPerHour = 700;
        double fillsPerHour = 600;
        double stability = 0.9;
        double score = 90;
        int observations = 20;
        double observedHours = 3;
        double buyUnit = 50;
        double sellUnit = 67;
        long quantity = 384;
        double fillHours = 0.6;
        double sellHours = 0.5;

        RiskManager.Candidate build() {
            MarketConfig config = new MarketConfig();
            PriceAnalyzer.PriceStats price = new PriceAnalyzer.PriceStats(lowest, lowest, lowest, historical, trend, 0, 10, buyUnit);
            DemandAnalyzer.DemandStats demand = new DemandAnalyzer.DemandStats(salesPerHour, fillsPerHour, 768, 1,
                stability, score, observations, observedHours);
            ProfitCalculator.ProfitResult profit = ProfitCalculator.calculate(buyUnit, sellUnit, quantity, 64, fillHours + sellHours, config);
            return new RiskManager.Candidate(KEY, tradeable, price, demand, profit, fillHours, sellHours);
        }
    }

    private static RiskManager.Assessment assess(RiskManager.Candidate c) {
        return RiskManager.assess(c, new Portfolio(), T0, new MarketConfig());
    }

    private static void rejectedFor(RiskManager.Candidate c, String reasonStart) {
        RiskManager.Assessment a = assess(c);
        assertFalse(a.accepted());
        assertTrue(a.reasons().stream().anyMatch(r -> r.startsWith(reasonStart)), a.reasons().toString());
    }

    @Test
    void goodTradeIsAccepted() {
        RiskManager.Assessment a = assess(good(b -> {}));

        assertTrue(a.accepted(), a.reasons().toString());
        assertEquals(RiskManager.Level.LOW, a.level());
    }

    @Test
    void emergencyStopBlocksEverything() {
        MarketConfig config = new MarketConfig();
        config.emergencyStop = true;

        assertFalse(RiskManager.assess(good(b -> {}), new Portfolio(), T0, config).accepted());
    }

    @Test
    void thinDataBlocks() {
        rejectedFor(good(b -> b.observations = 2), "Too little market data");
        rejectedFor(good(b -> b.observedHours = 0.1), "Too little market data");
        rejectedFor(good(b -> b.salesPerHour = Double.NaN), "Sales speed unknown");
        rejectedFor(good(b -> b.fillsPerHour = Double.NaN), "Order fill speed unknown");
    }

    @Test
    void extremePricesBlock() {
        rejectedFor(good(b -> b.lowest = 20), "Extreme price");
        rejectedFor(good(b -> {
            b.lowest = 500;
            b.sellUnit = 490;
        }), "Extreme price");
    }

    @Test
    void demandAndSellTimeBlock() {
        rejectedFor(good(b -> b.score = 10), "Demand too low");
        rejectedFor(good(b -> b.sellHours = 5), "Expected sell time too long");
        rejectedFor(good(b -> b.fillHours = 25), "Order would fill too slowly");
    }

    @Test
    void profitAndMarginBlock() {
        rejectedFor(good(b -> b.quantity = 16), "Profit below minimum");
        rejectedFor(good(b -> b.sellUnit = 53), "Margin below minimum");
    }

    @Test
    void expectedPriceDropBlocks() {
        // -10 %/h ueber 1,1 h Haltedauer = 11 % > 10 %
        rejectedFor(good(b -> b.trend = -0.10), "Expected price drop");
    }

    @Test
    void capitalLimitsBlock() {
        rejectedFor(good(b -> b.quantity = 640), "Item capital limit");   // 32.000 > 20 % von 100.000

        Portfolio busy = new Portfolio();
        busy.commit("minecraft:other", 50_000);
        RiskManager.Assessment a = RiskManager.assess(good(b -> {}), busy, T0, new MarketConfig());
        assertTrue(a.reasons().stream().anyMatch(r -> r.startsWith("Total capital limit")), a.reasons().toString());
    }

    @Test
    void cooldownBlocksRepeats() {
        Portfolio portfolio = new Portfolio();
        portfolio.markAction(KEY, T0 - 10_000);

        RiskManager.Assessment a = RiskManager.assess(good(b -> {}), portfolio, T0, new MarketConfig());
        assertTrue(a.reasons().contains("Cooldown"));

        assertTrue(RiskManager.assess(good(b -> {}), portfolio, T0 + 120_000, new MarketConfig()).accepted());
    }

    @Test
    void nonFungibleItemsAreNeverTraded() {
        rejectedFor(good(b -> b.tradeable = false), "Item not fungible");
    }
}

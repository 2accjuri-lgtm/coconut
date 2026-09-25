package coconut.market;

import static coconut.market.Fixtures.HOUR;
import static coconut.market.Fixtures.MINUTE;
import static coconut.market.Fixtures.T0;
import static coconut.market.Fixtures.auctions;
import static coconut.market.Fixtures.listing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Verkaufserkennung, Raten, Nachfrage-Score, Preisstatistik und Preisaenderungen. */
class DemandAndPriceTest {
    private static final String BAMBOO = "minecraft:bamboo";

    // ------------------------------------------------------------------ Verkaeufe erkennen

    @Test
    void listingMissingInsidePriceWindowIsSold() {
        Listing a = listing(BAMBOO, 64, 100, "A", T0 + 10 * HOUR, T0);
        Listing b = listing(BAMBOO, 64, 200, "B", T0 + 10 * HOUR, T0);
        Listing c = listing(BAMBOO, 64, 300, "C", T0 + 10 * HOUR, T0);

        ParsedPage later = auctions(T0 + MINUTE, ParsedPage.Sort.LOWEST_PRICE, 0, List.of(a, c));

        assertEquals(List.of(b), DemandAnalyzer.detectVanished(List.of(a, b, c), later, BAMBOO));
    }

    @Test
    void listingsOutsideTheWindowAreNotJudged() {
        Listing cheap = listing(BAMBOO, 64, 50, "X", T0 + 10 * HOUR, T0);
        Listing b = listing(BAMBOO, 64, 200, "B", T0 + 10 * HOUR, T0);
        Listing c = listing(BAMBOO, 64, 300, "C", T0 + 10 * HOUR, T0);
        Listing expensive = listing(BAMBOO, 64, 900, "Y", T0 + 10 * HOUR, T0);

        // Unbekannte Seitennummer: nur was echt zwischen 200 und 300 liegt, muss da sein
        ParsedPage later = auctions(T0 + MINUTE, ParsedPage.Sort.LOWEST_PRICE, 0, List.of(b, c));

        assertTrue(DemandAnalyzer.detectVanished(List.of(cheap, b, c, expensive), later, BAMBOO).isEmpty());
    }

    @Test
    void firstPageCatchesTheCheapestSale() {
        Listing cheapest = listing(BAMBOO, 64, 50, "X", T0 + 10 * HOUR, T0);
        Listing b = listing(BAMBOO, 64, 200, "B", T0 + 10 * HOUR, T0);
        Listing c = listing(BAMBOO, 64, 300, "C", T0 + 10 * HOUR, T0);

        ParsedPage firstPage = auctions(T0 + MINUTE, ParsedPage.Sort.LOWEST_PRICE, 1, List.of(b, c));

        assertEquals(List.of(cheapest), DemandAnalyzer.detectVanished(List.of(cheapest, b, c), firstPage, BAMBOO));
    }

    @Test
    void expiredAndFilteredListingsAreNotSales() {
        Listing expiring = listing(BAMBOO, 64, 150, "E", T0 + 30_000, T0);
        Listing single = listing(BAMBOO, 1, 150, "S", T0 + 10 * HOUR, T0);
        Listing b = listing(BAMBOO, 64, 100, "B", T0 + 10 * HOUR, T0);
        Listing c = listing(BAMBOO, 64, 300, "C", T0 + 10 * HOUR, T0);

        ParsedPage fullStacksOnly = new ParsedPage(ParsedPage.Kind.AUCTIONS, List.of(b, c), List.of(),
            ParsedPage.Sort.LOWEST_PRICE, ParsedPage.StackFilter.FULL_STACKS, 0, 0, T0 + MINUTE);

        assertTrue(DemandAnalyzer.detectVanished(List.of(expiring, single, b, c), fullStacksOnly, BAMBOO).isEmpty());
    }

    @Test
    void unknownSortAllowsNoConclusion() {
        Listing a = listing(BAMBOO, 64, 100, "A", T0 + 10 * HOUR, T0);
        Listing b = listing(BAMBOO, 64, 200, "B", T0 + 10 * HOUR, T0);
        Listing c = listing(BAMBOO, 64, 300, "C", T0 + 10 * HOUR, T0);

        ParsedPage unsorted = auctions(T0 + MINUTE, ParsedPage.Sort.UNKNOWN, 1, List.of(a, c));

        assertTrue(DemandAnalyzer.detectVanished(List.of(a, b, c), unsorted, BAMBOO).isEmpty());
    }

    @Test
    void newestSortUsesTheExpiryWindow() {
        Listing older = listing(BAMBOO, 64, 100, "A", T0 + 5 * HOUR, T0);
        Listing middle = listing(BAMBOO, 64, 999, "B", T0 + 6 * HOUR, T0);
        Listing newer = listing(BAMBOO, 64, 100, "C", T0 + 7 * HOUR, T0);

        ParsedPage later = auctions(T0 + MINUTE, ParsedPage.Sort.NEWEST, 0, List.of(newer, older));

        assertEquals(List.of(middle), DemandAnalyzer.detectVanished(List.of(older, middle, newer), later, BAMBOO));
    }

    // ------------------------------------------------------------------ Raten und Score

    @Test
    void ratesAreLearnedFromObservations() {
        MarketHistory history = new MarketHistory();
        // 2 Stacks alle 10 Minuten verkauft = 768/h; Order bekommt 100 Stueck pro 10 Minuten = 600/h
        Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 50, 100, 19, 10);

        long now = T0 + 180 * MINUTE;
        ItemHistory h = history.get(BAMBOO);
        MarketConfig config = new MarketConfig();
        PriceAnalyzer.PriceStats price = PriceAnalyzer.analyze(h, now, config);
        DemandAnalyzer.DemandStats demand = DemandAnalyzer.analyze(h, now, config, price);

        assertEquals(768, demand.salesPerHour(), 1e-6);
        assertEquals(600, demand.fillsPerHour(), 1e-6);
        assertEquals(19, demand.observations());
        assertTrue(demand.score() > 80, "Score " + demand.score());
    }

    @Test
    void tooShortObservationGivesNoRate() {
        MarketHistory history = new MarketHistory();
        Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 50, 100, 2, 5);

        ItemHistory h = history.get(BAMBOO);
        MarketConfig config = new MarketConfig();
        DemandAnalyzer.DemandStats demand = DemandAnalyzer.analyze(h, T0 + 5 * MINUTE, config,
            PriceAnalyzer.analyze(h, T0 + 5 * MINUTE, config));

        assertFalse(demand.knowsSales());
        assertEquals(0, demand.score(), 1e-9);
    }

    @Test
    void scoreRewardsSpeedOverSupply() {
        double fastThin = DemandAnalyzer.score(640, 0.5, 0.8);
        double slowThick = DemandAnalyzer.score(10, 20, 0.8);
        double none = DemandAnalyzer.score(0, Double.POSITIVE_INFINITY, 0.8);

        assertTrue(fastThin > slowThick);
        assertTrue(slowThick > none);
        assertTrue(fastThin <= 100 && none >= 0);
    }

    @Test
    void sellTimeQueuesBehindCheaperOffers() {
        MarketHistory history = new MarketHistory();
        Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 50, 100, 19, 10);
        long now = T0 + 180 * MINUTE;
        ItemHistory h = history.get(BAMBOO);
        MarketConfig config = new MarketConfig();
        DemandAnalyzer.DemandStats demand = DemandAnalyzer.analyze(h, now, config, PriceAnalyzer.analyze(h, now, config));

        double first = DemandAnalyzer.expectedSellHours(h, now, demand, 4399 / 64.0, 64);
        double behindAll = DemandAnalyzer.expectedSellHours(h, now, demand, 10_000 / 64.0, 64);

        assertEquals(64 / 768.0, first, 1e-9);
        assertEquals((12 * 64 + 64) / 768.0, behindAll, 1e-9);
    }

    // ------------------------------------------------------------------ Preise

    @Test
    void baitAndFantasyPricesAreOutliers() {
        List<Double> kept = PriceAnalyzer.withoutOutliers(List.of(70.0, 71.0, 69.0, 72.0, 70.5, 1.0, 10_000.0), 3.0);

        assertFalse(kept.contains(1.0));
        assertFalse(kept.contains(10_000.0));
        assertEquals(5, kept.size());
    }

    @Test
    void identicalPricesStillDropABait() {
        List<Double> kept = PriceAnalyzer.withoutOutliers(List.of(70.0, 70.0, 70.0, 70.0, 1.0), 3.0);

        assertEquals(List.of(70.0, 70.0, 70.0, 70.0), kept);
    }

    @Test
    void emptyMarketHasNoPrice() {
        ItemHistory h = new ItemHistory(BAMBOO);
        PriceAnalyzer.PriceStats price = PriceAnalyzer.analyze(h, T0, new MarketConfig());

        assertFalse(price.hasMarket());
        assertEquals(0, price.topOrderUnit(), 1e-9);
    }

    @Test
    void fallingPricesGiveANegativeTrend() {
        MarketHistory history = new MarketHistory();
        for (int step = 0; step < 7; step++) {
            long now = T0 + step * 30 * MINUTE;
            double stack = 6400 * (1 - 0.05 * step);   // -10 % pro Stunde
            history.apply(auctions(now, ParsedPage.Sort.UNKNOWN, 0, List.of(
                listing(BAMBOO, 64, stack, "A" + step, now + 20 * HOUR, now),
                listing(BAMBOO, 64, stack * 1.01, "B" + step, now + 20 * HOUR, now))));
        }

        PriceAnalyzer.PriceStats price = PriceAnalyzer.analyze(history.get(BAMBOO), T0 + 180 * MINUTE, new MarketConfig());

        assertTrue(price.trendPerHour() < -0.05, "Trend " + price.trendPerHour());
    }

    @Test
    void sellPriceUndercutsButDoesNotFollowADump() {
        MarketConfig config = new MarketConfig();
        config.undercutPercent = 0.01;
        config.maxDipBelowHistory = 0.15;

        PriceAnalyzer.PriceStats normal = new PriceAnalyzer.PriceStats(100, 105, 110, 100, 0, 0, 10, 60);
        PriceAnalyzer.PriceStats dumped = new PriceAnalyzer.PriceStats(50, 100, 110, 100, 0, 0, 10, 60);

        assertEquals(99, SellManager.plan(normal, 0, config), 1e-9);
        assertEquals(84.15, SellManager.plan(dumped, 0, config), 1e-9);   // 100 x 0.85 x 0.99
        assertEquals(120, SellManager.plan(normal, 120, config), 1e-9);   // nie unter den Mindestpreis
    }

    @Test
    void outbiddingOnlyWhenItStillPays() {
        MarketConfig config = new MarketConfig();
        config.minMargin = 0.10;

        PriceAnalyzer.PriceStats cheapOrders = new PriceAnalyzer.PriceStats(100, 100, 100, 100, 0, 0, 10, 60);
        PriceAnalyzer.PriceStats highOrders = new PriceAnalyzer.PriceStats(100, 100, 100, 100, 0, 0, 10, 95);
        PriceAnalyzer.PriceStats noOrders = new PriceAnalyzer.PriceStats(100, 100, 100, 100, 0, 0, 10, 0);

        OrderManager.BuyPlan plan = OrderManager.plan(cheapOrders, 100, 64, config);
        assertTrue(plan.ok());
        assertEquals(60.30, plan.unitPrice(), 1e-9);

        assertFalse(OrderManager.plan(highOrders, 100, 64, config).ok());
        assertFalse(OrderManager.plan(noOrders, 100, 64, config).ok());
    }
}

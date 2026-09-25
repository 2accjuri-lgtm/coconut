package coconut.market;

import static coconut.market.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Schneller Markt: alte Preise gelten nicht als aktuell, der Vergleichspreis kommt aus kurzer Zeit. */
class FastMarketTest {
    private static final long MIN = 60_000L;
    private static final long HOUR = 60 * MIN;

    private static MarketHistory seenOnce(long at, double stackPrice) {
        MarketHistory history = new MarketHistory(line -> {});
        history.apply(Fixtures.auctions(at, ParsedPage.Sort.LOWEST_PRICE, 1, List.of(
            Fixtures.listing("minecraft:tnt", 64, stackPrice, "A", at + 20 * HOUR, at))));
        return history;
    }

    private static MarketConfig fast() {
        MarketConfig c = new MarketConfig();
        c.maxPriceAgeMinutes = 10;
        c.priceHistoryHours = 2;
        return c;
    }

    @Test
    void recentPricesAreCurrent() {
        ItemHistory h = seenOnce(T0, 46_000).get("minecraft:tnt");

        assertTrue(PriceAnalyzer.analyze(h, T0 + 5 * MIN, fast()).hasMarket());
    }

    @Test
    void oldPricesAreNotCurrent() {
        ItemHistory h = seenOnce(T0, 46_000).get("minecraft:tnt");

        // Das Angebot laeuft noch, ist aber vor 20 Minuten zuletzt gesehen - auf einem schnellen Markt veraltet
        assertFalse(PriceAnalyzer.analyze(h, T0 + 20 * MIN, fast()).hasMarket());
        // Ohne Grenze (alte Einstellung) haette es weiter als aktueller Preis gezaehlt
        assertTrue(PriceAnalyzer.analyze(h, T0 + 20 * MIN, new MarketConfig()).hasMarket());
    }

    @Test
    void staleItemIsRejectedWithAClearReason() {
        MarketHistory history = seenOnce(T0, 46_000);

        Decision d = TradingStrategy.evaluate(history.get("minecraft:tnt"), new Portfolio(), T0 + 30 * MIN, fast());

        assertEquals(Decision.Action.REJECTED, d.action());
        assertTrue(d.reasons().getFirst().startsWith("No current listings - last seen 30 min ago"), d.reasons().getFirst());
    }

    @Test
    void comparisonPriceUsesOnlyTheShortWindow() {
        MarketHistory history = new MarketHistory(line -> {});
        // Heute Morgen teuer, jetzt billig: der Vergleich soll sich an jetzt halten
        history.apply(Fixtures.auctions(T0 - 6 * HOUR, ParsedPage.Sort.LOWEST_PRICE, 1, List.of(
            Fixtures.listing("minecraft:tnt", 64, 64_000, "Alt", T0 + 10 * HOUR, T0 - 6 * HOUR))));
        history.apply(Fixtures.auctions(T0, ParsedPage.Sort.LOWEST_PRICE, 1, List.of(
            Fixtures.listing("minecraft:tnt", 64, 32_000, "Neu", T0 + 20 * HOUR, T0))));
        ItemHistory h = history.get("minecraft:tnt");

        double shortWindow = PriceAnalyzer.analyze(h, T0 + MIN, fast()).historicalMedian();
        MarketConfig longWindow = fast();
        longWindow.priceHistoryHours = 0;   // = lookback 24 h
        double longMedian = PriceAnalyzer.analyze(h, T0 + MIN, longWindow).historicalMedian();

        assertEquals(500, shortWindow, 1e-9, "nur der Preis von jetzt (32,000 / 64)");
        assertTrue(longMedian > shortWindow, "mit 24 h zieht der alte Preis den Vergleich hoch");
    }
}

package coconut.market;

import static coconut.market.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Laufende Angebote und Orders ueberstehen einen Neustart ({@code active.tsv}) - sonst stuende
 * nach jedem Einschalten jedes Item ohne aktuellen Preis da.
 */
class ActivePersistenceTest {
    private static final long HOUR = 3_600_000L;

    @Test
    void listingsAndOrdersComeBackAfterRestart() {
        MarketHistory before = new MarketHistory(line -> {});
        before.apply(Fixtures.auctions(T0, ParsedPage.Sort.LOWEST_PRICE, 1, List.of(
            Fixtures.listing("minecraft:end_crystal", 64, 59_500_000, "Verkaeufer\tMit Tab", T0 + 20 * HOUR, T0),
            Fixtures.listing("minecraft:end_crystal", 64, 62_000_000, "B", T0 + 5 * HOUR, T0))));
        before.apply(Fixtures.orders(T0, List.of(Fixtures.order("minecraft:end_crystal", "hanz10610", 880_000, 0, 64, T0))));

        List<String> saved = before.exportActive(T0 + 60_000);

        MarketHistory after = new MarketHistory(line -> {});
        for (String line : saved) after.importActive(line, T0 + 60_000, 24);

        ItemHistory h = after.get("minecraft:end_crystal");
        assertEquals(2, h.activeListings().size());
        assertEquals(1, h.activeOrders().size());
        assertEquals("hanz10610", h.activeOrders().getFirst().owner());
        assertTrue(h.activeListings().stream().anyMatch(l -> l.seller().equals("Verkaeufer Mit Tab")), "Tab im Namen zerlegt die Zeile nicht");

        // Mit Angeboten kennt die Bewertung wieder einen Marktpreis
        PriceAnalyzer.PriceStats stats = PriceAnalyzer.analyze(h, T0 + 60_000, new MarketConfig());
        assertTrue(stats.hasMarket());
        assertEquals(59_500_000 / 64.0, stats.lowestUnit(), 1e-6);
    }

    @Test
    void expiredListingsStayGone() {
        MarketHistory before = new MarketHistory(line -> {});
        before.apply(Fixtures.auctions(T0, ParsedPage.Sort.LOWEST_PRICE, 1, List.of(
            Fixtures.listing("minecraft:tnt", 64, 46_000, "A", T0 + HOUR, T0))));
        List<String> saved = before.exportActive(T0);

        MarketHistory after = new MarketHistory(line -> {});
        for (String line : saved) after.importActive(line, T0 + 2 * HOUR, 24);

        assertTrue(after.get("minecraft:tnt") == null || after.get("minecraft:tnt").activeListings().isEmpty());
    }

    @Test
    void brokenLinesAreSkipped() {
        MarketHistory after = new MarketHistory(line -> {});
        after.importActive("L\tminecraft:tnt\tTNT\tkaputt", T0, 24);
        after.importActive("", T0, 24);

        assertTrue(after.all().isEmpty() || after.get("minecraft:tnt").activeListings().isEmpty());
    }
}

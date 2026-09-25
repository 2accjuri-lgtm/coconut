package coconut.market;

import static coconut.market.Fixtures.HOUR;
import static coconut.market.Fixtures.MINUTE;
import static coconut.market.Fixtures.T0;
import static coconut.market.Fixtures.auctions;
import static coconut.market.Fixtures.listing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Ganze Ablaeufe: simulierter Markt, Entscheidung, Dry-Run, Speichern und Laden. */
class TradingStrategyTest {
    private static final String BAMBOO = "minecraft:bamboo";
    private static final long END = T0 + 180 * MINUTE;

    private static MarketHistory liquidBamboo() {
        MarketHistory history = new MarketHistory();
        Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 50, 100, 19, 10);
        return history;
    }

    @Test
    void liquidProfitableItemIsBought() {
        Decision d = TradingStrategy.evaluate(liquidBamboo().get(BAMBOO), new Portfolio(), END, new MarketConfig());

        assertEquals(Decision.Action.BUY, d.action(), d.toLog());
        assertEquals(50.25, d.buyUnit(), 1e-9);                          // knapp ueber der hoechsten Order
        assertEquals(68.40, d.sellUnit(), 1e-9);                         // knapp unter dem guenstigsten Angebot
        assertEquals(384, d.quantity());                                 // 20 % Kapital, ganze Stacks
        assertTrue(d.profit().profit() > 5_000, d.toLog());
        assertTrue(d.sellHours() <= 2.0);
        assertTrue(d.toLog().startsWith("[OPPORTUNITY]"));
        assertTrue(d.toLog().contains("Decision: BUY"));
    }

    @Test
    void emptyMarketMeansNoTrades() {
        MarketHistory history = new MarketHistory();
        history.apply(auctions(T0, ParsedPage.Sort.NEWEST, 1, List.of()));

        assertTrue(TradingStrategy.evaluate(history, new Portfolio(), T0, new MarketConfig()).isEmpty());
    }

    @Test
    void goneListingsMeanNoMarketPrice() {
        MarketHistory history = new MarketHistory();
        history.apply(auctions(T0, ParsedPage.Sort.UNKNOWN, 0, List.of(listing(BAMBOO, 64, 4400, "A", T0 + MINUTE, T0))));

        Decision d = TradingStrategy.evaluate(history.get(BAMBOO), new Portfolio(), T0 + 5 * MINUTE, new MarketConfig());

        assertEquals(Decision.Action.REJECTED, d.action());
        assertTrue(d.reasons().get(0).startsWith("No current listings"));
    }

    @Test
    void littleDataMeansNoTrade() {
        MarketHistory history = new MarketHistory();
        Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 50, 100, 3, 10);

        Decision d = TradingStrategy.evaluate(history.get(BAMBOO), new Portfolio(), T0 + 20 * MINUTE, new MarketConfig());

        assertEquals(Decision.Action.REJECTED, d.action(), d.toLog());
        assertTrue(d.toLog().startsWith("[REJECTED]"));
    }

    @Test
    void ordersTooCloseToTheMarketAreNotOutbid() {
        MarketHistory history = new MarketHistory();
        Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 66, 100, 19, 10);   // Order $66, Markt $68.75

        Decision d = TradingStrategy.evaluate(history.get(BAMBOO), new Portfolio(), END, new MarketConfig());

        assertEquals(Decision.Action.REJECTED, d.action());
        assertTrue(d.reasons().get(0).startsWith("Outbidding not worth it"), d.reasons().toString());
    }

    /** 30 % Marge, aber kaum Umsatz, gegen 9 % Marge mit staendigem Umsatz. */
    @Test
    void liquidityBeatsMargin() {
        MarketHistory history = new MarketHistory();
        // A: Markt $130, Orders $100, alle 10 Minuten ein halber Stack Umsatz ... sehr langsam
        Fixtures.simulate(history, "minecraft:rare", 130 * 64, 64, 12, 1, 100, 5, 19, 60);
        // B: Markt $110.50, Orders $100, 4 Stacks alle 10 Minuten
        Fixtures.simulate(history, "minecraft:common", 110.5 * 64, 5, 20, 4, 100, 400, 19, 10);

        MarketConfig config = new MarketConfig();
        config.minDemandScore = 0;
        config.maxExpectedSellTimeHours = 100;
        config.maxExpectedFillTimeHours = 100;
        config.minProfit = 0;
        long now = T0 + 18 * HOUR;

        Decision rare = TradingStrategy.evaluate(history.get("minecraft:rare"), new Portfolio(), now, config);
        Decision common = TradingStrategy.evaluate(history.get("minecraft:common"), new Portfolio(), now, config);

        assertTrue(rare.profit().margin() > common.profit().margin(), rare.toLog() + common.toLog());
        assertTrue(common.score() > rare.score(), "common " + common.score() + " vs rare " + rare.score());

        // Mit den Standardgrenzen fliegt das seltene Item ganz raus: die Order braeuchte einen Tag
        Decision rareDefault = TradingStrategy.evaluate(history.get("minecraft:rare"), new Portfolio(), now, new MarketConfig());
        assertEquals(Decision.Action.REJECTED, rareDefault.action());
        assertTrue(rareDefault.reasons().stream().anyMatch(r -> r.startsWith("Order would fill too slowly")), rareDefault.toLog());
    }

    @Test
    void crashingPricesAreNotBought() {
        MarketHistory history = liquidBamboo();
        // Danach bricht der Preis ein: jede halbe Stunde 8 % billiger
        for (int step = 1; step <= 4; step++) {
            long now = END + step * 30 * MINUTE;
            double stack = 4400 * (1 - 0.08 * step);
            List<Listing> page = new ArrayList<>();
            for (int i = 0; i < 12; i++) page.add(listing(BAMBOO, 64, stack + i * 10, "C" + step + "_" + i, now + 20 * HOUR, now));
            history.apply(auctions(now, ParsedPage.Sort.UNKNOWN, 0, page));
        }

        MarketConfig config = new MarketConfig();
        config.lookbackHours = 2;   // nur die juengste Zeit zaehlt
        Decision d = TradingStrategy.evaluate(history.get(BAMBOO), new Portfolio(), END + 120 * MINUTE, config);

        assertEquals(Decision.Action.REJECTED, d.action(), d.toLog());
    }

    @Test
    void dryRunOnlyAnnouncesAndRespectsTheCooldown() {
        List<String> said = new ArrayList<>();
        List<String> log = new ArrayList<>();
        MarketEngine engine = new MarketEngine(liquidBamboo(), new TradeExecutor.DryRun(said::add), log::add);

        engine.evaluate(END, new MarketConfig());

        assertEquals(2, said.size(), said.toString());
        assertTrue(said.get(0).startsWith("Would BUY 384x"));
        assertTrue(said.get(1).startsWith("Would SELL 384x"));
        assertEquals(0, engine.portfolio().committedTotal(), 1e-9);   // Probelauf bindet kein Geld

        // Gleich danach: Cooldown - nichts Neues
        engine.evaluate(END + 10_000, new MarketConfig());
        assertEquals(2, said.size());
    }

    @Test
    void emergencyStopStopsTheEngine() {
        List<String> said = new ArrayList<>();
        MarketEngine engine = new MarketEngine(liquidBamboo(), new TradeExecutor.DryRun(said::add), line -> {});
        MarketConfig config = new MarketConfig();
        config.emergencyStop = true;

        assertTrue(engine.evaluate(END, config).isEmpty());
        assertTrue(said.isEmpty());
    }

    @Test
    void historySurvivesARestart(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("history.tsv");
        try (MarketStore store = new MarketStore(file)) {
            MarketHistory history = new MarketHistory(store::append);
            Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 50, 100, 19, 10);
            store.flush();
        }

        MarketHistory restored = new MarketHistory();
        new MarketStore(file).load(restored, END, 24);
        ItemHistory h = restored.get(BAMBOO);

        assertEquals(19, h.observations());
        assertEquals(18 * 2, h.sales().size());
        assertEquals(18, h.fills().size());

        MarketConfig config = new MarketConfig();
        DemandAnalyzer.DemandStats demand = DemandAnalyzer.analyze(h, END, config, PriceAnalyzer.analyze(h, END, config));
        assertEquals(768, demand.salesPerHour(), 1e-6);
        assertEquals(600, demand.fillsPerHour(), 1e-6);
        assertFalse(PriceAnalyzer.analyze(h, END, config).hasMarket());   // aktuelle Angebote werden neu gelesen
    }

    @Test
    void oldHistoryIsNotLoaded(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("history.tsv");
        try (MarketStore store = new MarketStore(file)) {
            MarketHistory history = new MarketHistory(store::append);
            Fixtures.simulate(history, BAMBOO, 4400, 20, 12, 2, 50, 100, 19, 10);
        }

        MarketHistory restored = new MarketHistory();
        new MarketStore(file).load(restored, END + 48 * HOUR, 24);

        assertTrue(restored.all().isEmpty());
    }
}

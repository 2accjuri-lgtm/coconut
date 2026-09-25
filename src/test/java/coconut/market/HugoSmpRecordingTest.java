package coconut.market;

import static coconut.market.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Die Texte genau so, wie sie der Recorder am 2026-09-25 auf HugoSMP aufgenommen hat
 * (Auktionshaus, Orders, eigene Ansicht, Gebuehren-Knoepfe).
 */
class HugoSmpRecordingTest {
    private static SlotSnapshot slot(int id, String key, int count, String name, String... lore) {
        return new SlotSnapshot(id, key, name, count, 64, true, name, List.of(lore));
    }

    private static SlotSnapshot button(int id, String name, String... lore) {
        return new SlotSnapshot(id, "minecraft:paper", name, 1, 64, false, name, List.of(lore));
    }

    /** Knopf 52 im Auktionshaus, so wie er auf der Marktansicht aussieht. */
    private static SlotSnapshot marketView() {
        return button(52, "Deine Auktionen", "", "> Alle Auktionen anzeigen", "Laufende Auktionen", "Verkaufte Auktionen",
            "Gekaufte Auktionen", "Abgelaufene Auktionen", "", "Insgesamt ausgegeben: $0", "Insgesamt verdient: $0", "",
            "Klicken, um zu öffnen");
    }

    private static SlotSnapshot auctionFilter() {
        return button(49, "Filter", "", "Sortierung:", "> Neueste Auktionen", "Älteste Auktionen", "Niedrigster Preis",
            "Höchster Preis", "", "Stack-Filter:", "> Alle", "Nur ganze Stacks", "Nur einzelne Items", "",
            "Linksklick, um die Sortierung zu ändern", "Rechtsklick, um den Stack-Filter zu ändern");
    }

    @Test
    void readsRealAuctionPage() {
        SlotSnapshot trim = slot(0, "minecraft:silence_armor_trim_smithing_template", 1, "Silence Armor Trim",
            "", "Preis: $39,000", "Verkäufer: Phiyl02", "Läuft ab in: 23h 59m 59s");
        // Signierte Elytra: unter dem Angebot stehen noch mehr Zeilen
        SlotSnapshot elytra = slot(1, "minecraft:elytra", 1, "Elytra",
            "", "Preis: $799,000,000", "Verkäufer: 95865", "Läuft ab in: 41m 20s", "", "Signiert von FAMOUS xyzoom am 04.09.2026", "", "xyzoom");

        ParsedPage page = GuiParser.parse(List.of(trim, elytra, button(45, "Aktualisieren"), button(46, "Suche"),
            button(48, "Vorherige Seite"), auctionFilter(), button(50, "Nächste Seite"), marketView(), button(53, "Auktion erstellen")), T0);

        assertEquals(ParsedPage.Kind.AUCTIONS, page.kind());
        assertEquals(ParsedPage.Sort.NEWEST, page.sort());
        assertEquals(ParsedPage.StackFilter.ALL, page.stackFilter());
        assertEquals(2, page.listings().size());
        assertEquals(0, page.invalid());
        assertEquals(799_000_000, page.listings().get(1).price(), 1e-6);
        assertEquals("95865", page.listings().get(1).seller());
    }

    @Test
    void readsRealOrderAndSkipsOwnOrder() {
        SlotSnapshot crystal = slot(0, "minecraft:end_crystal", 1, "Order von hanz10610",
            "Enderkristall", "Preis pro Stück: $880,000", "", "0/64 Geliefert", "$0/$56,320,000 Ausgezahlt", "",
            "Klicke, um hanz10610 Enderkristall zu liefern");
        SlotSnapshot own = slot(1, "minecraft:water_bucket", 1, "Deine Order",
            "Wassereimer", "Preis pro Stück: $100", "", "0/1 Geliefert", "$0/$100 Ausgezahlt", "", "Items abholen: 0", "",
            "Klicke, um Items abzuholen");

        ParsedPage page = GuiParser.parse(List.of(crystal, own,
            button(52, "Deine Orders", "", "> Alle Orders", "Offene Orders", "Abgeschlossene Orders", "Geleerte Orders", "Stornierte Orders")), T0);

        assertEquals(ParsedPage.Kind.ORDERS, page.kind());
        assertEquals(1, page.orders().size(), "die eigene Order ist keine Konkurrenz");
        assertEquals(0, page.invalid(), "die eigene Order ist auch nicht unlesbar");
        BuyOrder o = page.orders().getFirst();
        assertEquals("hanz10610", o.owner());
        assertEquals(880_000, o.unitPrice(), 1e-6);
        assertEquals(64, o.remaining());
    }

    @Test
    void ownViewIsNotTheMarket() {
        SlotSnapshot mine = slot(0, "minecraft:apple", 16, "Apple", "", "Preis: $1,000", "Verkäufer: Ich", "Läuft ab in: 23h 59m 59s");
        SlotSnapshot running = button(52, "Deine Auktionen", "", "Alle Auktionen anzeigen", "> Laufende Auktionen",
            "Verkaufte Auktionen", "Gekaufte Auktionen", "Abgelaufene Auktionen");

        ParsedPage page = GuiParser.parse(List.of(mine, running), T0);

        assertEquals(ParsedPage.Kind.OWN, page.kind());
        assertTrue(page.listings().isEmpty(), "eigene Angebote sind keine Marktpreise");
    }

    @Test
    void ownOrderViewIsNotTheMarket() {
        ParsedPage page = GuiParser.parse(List.of(
            button(52, "Deine Orders", "", "Alle Orders", "Offene Orders", "Abgeschlossene Orders", "> Geleerte Orders", "Stornierte Orders")), T0);

        assertEquals(ParsedPage.Kind.OWN, page.kind());
    }

    // ------------------------------------------------------------------ Gebuehren (Knopf "Steuern")

    private static MarketConfig hugoSmp() {
        MarketConfig c = new MarketConfig();
        c.listingFeePercent = 0.01;
        c.orderFeePercent = 0.01;
        c.sellTaxLimits = new double[] {10_000, 1_000_000};
        c.sellTaxRates = new double[] {0.01, 0.02, 0.03};
        return c;
    }

    @Test
    void sellTaxFollowsTheServerTiers() {
        MarketConfig c = hugoSmp();

        assertEquals(0.01, c.sellTaxRate(10_000), 1e-12);
        assertEquals(0.02, c.sellTaxRate(10_001), 1e-12);
        assertEquals(0.02, c.sellTaxRate(1_000_000), 1e-12);
        assertEquals(0.03, c.sellTaxRate(1_000_001), 1e-12);
    }

    @Test
    void listingFeeMatchesTheServerMenu() {
        // Aufnahme: 16 Aepfel fuer $1,000 -> "Einstellgebuehr: $10"
        MarketConfig c = hugoSmp();

        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(0, 1000 / 16.0, 16, 64, 1, c);

        double listing = 1000 * 0.01;
        double tax = 1000 * 0.01;
        assertEquals(listing + tax, r.fees(), 1e-9);
        assertEquals(1000 - listing - tax, r.revenue(), 1e-9);
    }

    @Test
    void orderFeeMatchesTheServerMenu() {
        // Aufnahme: 1 Wassereimer zu $100 -> "Erstellgebuehr: $1, Gesamtzahlung: $101"
        MarketConfig c = hugoSmp();

        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(100, 0, 1, 1, 1, c);

        assertEquals(101, r.buyCost(), 1e-9);
    }

    @Test
    void minimumSellPriceAccountsForTheHigherTaxTier() {
        MarketConfig c = hugoSmp();
        c.minMargin = 0.10;
        c.minProfit = 0;

        // Einkauf knapp unter der $10,000-Grenze: der noetige Verkaufspreis liegt darueber
        double unit = SellManager.minUnitFor(9_500, 1, 1, c);
        ProfitCalculator.ProfitResult r = ProfitCalculator.calculate(9_500, unit, 1, 1, 1, c);

        assertTrue(unit > 10_000);
        assertEquals(0.02, c.sellTaxRate(unit), 1e-12);
        assertTrue(r.margin() >= 0.10 - 1e-9, "Marge " + r.margin());
    }
}

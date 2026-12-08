package coconut.market;

import static coconut.market.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Die Texte aus den Screenshots - und was passiert, wenn etwas fehlt oder kaputt ist. */
class GuiParserTest {
    @Test
    void readsListingFromScreenshot() {
        SlotSnapshot bamboo = Fixtures.listingSlot(0, "minecraft:bamboo", 64, "$4,444", "BInvergeben", "23h 59m 59s");

        Listing l = GuiParser.parseListing(bamboo, T0);

        assertNotNull(l);
        assertEquals(4444, l.price(), 1e-9);
        assertEquals(4444 / 64.0, l.unitPrice(), 1e-9);
        assertEquals("BInvergeben", l.seller());
        assertEquals(T0 + (23 * 3600 + 59 * 60 + 59) * 1000L, l.expiresAt());
    }

    @Test
    void readsOrderFromScreenshot() {
        SlotSnapshot cobble = Fixtures.orderSlot(0, "minecraft:cobblestone", "Strozzi117", "$5", "35", "20,000");

        BuyOrder o = GuiParser.parseOrder(cobble, T0);

        assertNotNull(o);
        assertEquals("Strozzi117", o.owner());
        assertEquals(5, o.unitPrice(), 1e-9);
        assertEquals(35, o.delivered());
        assertEquals(20_000, o.target());
        assertEquals(19_965, o.remaining());
    }

    @Test
    void readsBigOrderWithDotSeparators() {
        // Grosse Sand-Order: Punkte als Tausendertrenner - frueher unlesbar bzw. 100.000 als 100 gelesen
        BuyOrder o = GuiParser.parseOrder(Fixtures.orderSlot(0, "minecraft:sand", "Big", "$2", "123.456", "1.000.000"), T0);
        assertNotNull(o);
        assertEquals(123_456, o.delivered());
        assertEquals(1_000_000, o.target());

        BuyOrder p = GuiParser.parseOrder(Fixtures.orderSlot(0, "minecraft:sand", "Big", "$2", "45.231", "100.000"), T0);
        assertNotNull(p);
        assertEquals(54_769, p.remaining());
        assertEquals(1_000_000, Money.parse("$1.000.000"), 1e-9);
    }

    @Test
    void readsSwissGermanOrder() {
        // Spielsprache Schweizerdeutsch (HugoSMP-Mitschnitt 2026-12-08)
        SlotSnapshot s = new SlotSnapshot(1, "minecraft:ancient_debris", "Antiker Schrott", 1, 64, true, "Order vo TheRedDe4th",
            List.of("Antiker Schrott", "Priis pro Stück: $378.001", "", "1,877/3,000 Glieferet",
                "$709.507.877/$1.134.003.000 Usbezahlt", "", "Klick, um TheRedDe4th Antiker Schrott z'liefere"));
        BuyOrder o = GuiParser.parseOrder(s, T0);
        assertNotNull(o);
        assertEquals("TheRedDe4th", o.owner());
        assertEquals(378_001, o.unitPrice(), 1e-9);
        assertEquals(1_877, o.delivered());
        assertEquals(3_000, o.target());
    }

    @Test
    void readsSortAndStackFilter() {
        ParsedPage page = GuiParser.parse(List.of(Fixtures.filterSlot("Niedrigster Preis", "Nur ganze Stacks"),
            Fixtures.listingSlot(0, "minecraft:bamboo", 64, "$4,444", "A", "1h")), T0);

        assertEquals(ParsedPage.Kind.AUCTIONS, page.kind());
        assertEquals(ParsedPage.Sort.LOWEST_PRICE, page.sort());
        assertEquals(ParsedPage.StackFilter.FULL_STACKS, page.stackFilter());
    }

    @Test
    void emptyAuctionPageIsStillRecognised() {
        ParsedPage page = GuiParser.parse(List.of(Fixtures.filterSlot("Neueste Auktionen", "Alle")), T0);

        assertEquals(ParsedPage.Kind.AUCTIONS, page.kind());
        assertTrue(page.listings().isEmpty());
        assertEquals(0, page.invalid());
    }

    @Test
    void unknownMenuIsUnknown() {
        SlotSnapshot stone = new SlotSnapshot(0, "minecraft:stone", "Stone", 1, 64, true, "Stone", List.of("Irgendwas"));

        assertEquals(ParsedPage.Kind.UNKNOWN, GuiParser.parse(List.of(stone), T0).kind());
        assertEquals(ParsedPage.Kind.UNKNOWN, GuiParser.parse(List.of(), T0).kind());
    }

    @Test
    void incompleteListingsAreCountedNotGuessed() {
        SlotSnapshot noSeller = new SlotSnapshot(0, "minecraft:bamboo", "Bamboo", 64, 64, true, "Bamboo",
            List.of("Preis: $4,444", "Läuft ab in: 1h"));
        SlotSnapshot brokenPrice = Fixtures.listingSlot(1, "minecraft:bamboo", 64, "$abc", "A", "1h");
        SlotSnapshot zeroPrice = Fixtures.listingSlot(2, "minecraft:bamboo", 64, "$0", "A", "1h");
        SlotSnapshot noTime = new SlotSnapshot(3, "minecraft:bamboo", "Bamboo", 64, 64, true, "Bamboo",
            List.of("Preis: $10", "Verkäufer: A", "Läuft ab in: bald"));
        SlotSnapshot ok = Fixtures.listingSlot(4, "minecraft:bamboo", 64, "$10", "A", "1h");

        ParsedPage page = GuiParser.parse(List.of(noSeller, brokenPrice, zeroPrice, noTime, ok), T0);

        assertEquals(1, page.listings().size());
        assertEquals(4, page.invalid());
    }

    @Test
    void impossibleOrdersAreRejected() {
        SlotSnapshot overDelivered = Fixtures.orderSlot(0, "minecraft:cobblestone", "A", "$5", "30,000", "20,000");
        SlotSnapshot noPrice = new SlotSnapshot(1, "minecraft:cobblestone", "Cobblestone", 64, 64, true, "Order von B",
            List.of("Bruchstein", "35/20,000 Geliefert"));

        ParsedPage page = GuiParser.parse(List.of(overDelivered, noPrice), T0);

        assertTrue(page.orders().isEmpty());
        assertEquals(2, page.invalid());
    }

    @Test
    void umlautsMayBeSpelledOut() {
        SlotSnapshot spelled = new SlotSnapshot(0, "minecraft:bamboo", "Bamboo", 64, 64, true, "Bamboo",
            List.of("Preis: $1.5K", "Verkaeufer: X", "Laeuft ab in: 2h 5m"));

        Listing l = GuiParser.parseListing(spelled, T0);

        assertNotNull(l);
        assertEquals(1500, l.price(), 1e-9);
        assertEquals(T0 + (2 * 3600 + 5 * 60) * 1000L, l.expiresAt());
    }

    @Test
    void pageNumberFromButtonTooltip() {
        SlotSnapshot next = new SlotSnapshot(41, "minecraft:arrow", "Arrow", 1, 64, true, "Nächste Seite", List.of("Seite 3/12"));

        assertEquals(3, GuiParser.readPage(next));
        assertEquals(0, GuiParser.readPage(Fixtures.listingSlot(0, "minecraft:bamboo", 64, "$1", "Seite", "1h")));
    }

    @Test
    void missingSlotsAreSkipped() {
        java.util.ArrayList<SlotSnapshot> slots = new java.util.ArrayList<>();
        slots.add(null);
        slots.add(Fixtures.listingSlot(0, "minecraft:bamboo", 64, "$10", "A", "1h"));

        assertEquals(1, GuiParser.parse(slots, T0).listings().size());
        assertNull(GuiParser.parseListing(new SlotSnapshot(0, null, "x", 1, 64, true, "x",
            List.of("Preis: $1", "Verkäufer: A", "Läuft ab in: 1h")), T0));
    }
}

package coconut.market;

import java.util.ArrayList;
import java.util.List;

/** Bausteine fuer die Markt-Tests: Plaetze wie im Spiel, Angebote, Orders, Seiten. */
final class Fixtures {
    static final long T0 = 1_800_000_000_000L;
    static final long MINUTE = 60_000;
    static final long HOUR = 3_600_000;

    private Fixtures() {}

    // ------------------------------------------------------------------ Plaetze (Text wie im Spiel)

    static SlotSnapshot listingSlot(int slot, String key, int count, String price, String seller, String expires) {
        return new SlotSnapshot(slot, key, name(key), count, 64, true, name(key),
            List.of("Preis: " + price, "Verkäufer: " + seller, "Läuft ab in: " + expires));
    }

    static SlotSnapshot orderSlot(int slot, String key, String owner, String unitPrice, String delivered, String target) {
        return new SlotSnapshot(slot, key, name(key), 64, 64, true, "Order von " + owner,
            List.of(name(key), "Preis pro Stück: " + unitPrice, delivered + "/" + target + " Geliefert",
                "$0/$0 Ausgezahlt", "Klicke, um " + owner + " " + name(key) + " zu liefern"));
    }

    /** Der Filter-Knopf des Auktionshauses; {@code sort}/{@code stack} werden mit ">" markiert. */
    static SlotSnapshot filterSlot(String sort, String stack) {
        List<String> lore = new ArrayList<>();
        lore.add("Sortierung:");
        for (String s : List.of("Neueste Auktionen", "Älteste Auktionen", "Niedrigster Preis", "Höchster Preis")) {
            lore.add(s.equals(sort) ? "> " + s : s);
        }
        lore.add("Stack-Filter:");
        for (String s : List.of("Alle", "Nur ganze Stacks", "Nur einzelne Items")) lore.add(s.equals(stack) ? "> " + s : s);
        lore.add("Linksklick, um die Sortierung zu ändern");
        lore.add("Rechtsklick, um den Stack-Filter zu ändern");
        return new SlotSnapshot(40, "minecraft:paper", "Paper", 1, 64, true, "Filter", lore);
    }

    static String name(String key) {
        String path = key.substring(key.indexOf(':') + 1);
        return Character.toUpperCase(path.charAt(0)) + path.substring(1).replace('_', ' ');
    }

    // ------------------------------------------------------------------ Fertige Objekte

    static Listing listing(String key, int count, double price, String seller, long expiresAt, long seenAt) {
        return new Listing(key, name(key), count, 64, true, price, seller, expiresAt, seenAt);
    }

    static BuyOrder order(String key, String owner, double unit, long delivered, long target, long seenAt) {
        return new BuyOrder(key, name(key), owner, unit, delivered, target, seenAt);
    }

    static ParsedPage auctions(long now, ParsedPage.Sort sort, int page, List<Listing> listings) {
        return new ParsedPage(ParsedPage.Kind.AUCTIONS, List.copyOf(listings), List.of(), sort, ParsedPage.StackFilter.ALL, page, 0, now);
    }

    static ParsedPage orders(long now, List<BuyOrder> orders) {
        return new ParsedPage(ParsedPage.Kind.ORDERS, List.of(), List.copyOf(orders), ParsedPage.Sort.UNKNOWN,
            ParsedPage.StackFilter.UNKNOWN, 0, 0, now);
    }
}

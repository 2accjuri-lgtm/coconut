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

    // ------------------------------------------------------------------ Ein simulierter Markt

    /**
     * Ein Item, das gleichmaessig gehandelt wird: alle {@code stepMinutes} Minuten wird geschaut
     * (erste Seite, niedrigster Preis). Dazwischen werden die {@code soldPerStep} billigsten
     * Stacks gekauft und durch neue zum selben Preis ersetzt; die hoechste Order bekommt
     * {@code fillPerStep} Stueck geliefert.
     */
    static void simulate(MarketHistory history, String key, double stackPrice, double priceStepPerListing,
                         int listings, int soldPerStep, double topOrderUnit, long fillPerStep,
                         int steps, long stepMinutes) {
        List<Listing> pool = new ArrayList<>();
        int seller = 0;
        for (int i = 0; i < listings; i++) {
            pool.add(listing(key, 64, stackPrice + i * priceStepPerListing, "S" + seller++, T0 + 20 * HOUR + i * MINUTE, T0));
        }

        long delivered = 0;
        for (int step = 0; step < steps; step++) {
            long now = T0 + step * stepMinutes * MINUTE;

            List<Listing> page = new ArrayList<>();
            for (Listing l : pool) page.add(listing(key, l.count(), l.price(), l.seller(), l.expiresAt(), now));
            page.sort((a, b) -> Double.compare(a.price(), b.price()));
            history.apply(auctions(now, ParsedPage.Sort.LOWEST_PRICE, 1, page));

            history.apply(orders(now, List.of(
                order(key, "Top", topOrderUnit, delivered, 100_000, now),
                order(key, "Low", topOrderUnit * 0.9, 0, 5_000, now))));
            delivered += fillPerStep;

            // Bis zum naechsten Blick: die billigsten Stacks gehen weg, neue kommen zum selben Preis
            pool.sort((a, b) -> Double.compare(a.price(), b.price()));
            for (int i = 0; i < soldPerStep && !pool.isEmpty(); i++) {
                Listing sold = pool.remove(0);
                pool.add(listing(key, 64, sold.price(), "S" + seller++, now + 20 * HOUR, now));
            }
        }
    }
}

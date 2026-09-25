package coconut.market;

import java.util.List;

/**
 * Was auf einer Menue-Seite erkannt wurde.
 *
 * @param page    Seitennummer ab 1, 0 = unbekannt
 * @param invalid Plaetze, die wie Angebote/Orders aussahen, aber nicht lesbar waren
 */
public record ParsedPage(Kind kind, List<Listing> listings, List<BuyOrder> orders,
                         Sort sort, StackFilter stackFilter, int page, int invalid, long observedAt) {

    /**
     * {@code OWN}: die eigene Ansicht ("Deine Auktionen" / "Deine Orders" auf laufend, verkauft
     * usw. gestellt) - das ist nicht der Markt und darf nicht in die Analyse.
     */
    public enum Kind { AUCTIONS, ORDERS, OWN, UNKNOWN }

    /** Sortierung des Auktionshauses - gelesen aus dem Filter-Knopf. */
    public enum Sort { NEWEST, OLDEST, LOWEST_PRICE, HIGHEST_PRICE, UNKNOWN }

    public enum StackFilter { ALL, FULL_STACKS, SINGLE_ITEMS, UNKNOWN }

    public static ParsedPage empty(long now) {
        return new ParsedPage(Kind.UNKNOWN, List.of(), List.of(), Sort.UNKNOWN, StackFilter.UNKNOWN, 0, 0, now);
    }

    /** Dieselbe Seite mit bekannter Seitennummer (vom Scanner, der selbst blaettert). */
    public ParsedPage withPage(int number) {
        return new ParsedPage(kind, listings, orders, sort, stackFilter, number, invalid, observedAt);
    }

    /** Zeigt diese Seite nur Angebote, die der Stack-Filter erlaubt? */
    public boolean filterAllows(Listing listing) {
        return switch (stackFilter) {
            case ALL -> true;
            case FULL_STACKS -> listing.count() >= listing.maxCount();
            case SINGLE_ITEMS -> listing.count() == 1;
            case UNKNOWN -> false;
        };
    }
}

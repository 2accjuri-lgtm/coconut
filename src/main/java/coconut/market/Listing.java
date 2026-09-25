package coconut.market;

/**
 * Ein Angebot im Auktionshaus.
 *
 * @param price     Preis fuer den ganzen Stack in diesem Angebot
 * @param expiresAt Ablaufzeitpunkt (ms), aus "Laeuft ab in" und dem Beobachtungszeitpunkt
 * @param seenAt    wann es beobachtet wurde (ms)
 */
public record Listing(String itemKey, String itemName, int count, int maxCount, boolean tradeable,
                      double price, String seller, long expiresAt, long seenAt) {

    /** Zwei Scans desselben Angebots liefern leicht verschiedene Ablaufzeiten - so viel Spiel ist erlaubt. */
    public static final long EXPIRY_TOLERANCE_MS = 120_000;

    public double unitPrice() {
        return price / Math.max(1, count);
    }

    /** Dasselbe Angebot wie {@code other}? Verkaeufer, Menge, Preis gleich, Ablauf fast gleich. */
    public boolean sameAs(Listing other) {
        return itemKey.equals(other.itemKey)
            && count == other.count
            && Math.abs(price - other.price) < 0.005
            && seller.equalsIgnoreCase(other.seller)
            && Math.abs(expiresAt - other.expiresAt) <= EXPIRY_TOLERANCE_MS;
    }
}

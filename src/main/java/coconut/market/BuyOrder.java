package coconut.market;

/**
 * Eine Kauf-Order eines Spielers.
 *
 * @param unitPrice Preis pro Stueck
 * @param delivered schon geliefert
 * @param target    bestellte Gesamtmenge
 */
public record BuyOrder(String itemKey, String itemName, String owner, double unitPrice,
                       long delivered, long target, long seenAt) {

    public long remaining() {
        return Math.max(0, target - delivered);
    }

    /** Dieselbe Order wie {@code other}? Geliefert darf sich unterscheiden - genau das wird gemessen. */
    public boolean sameAs(BuyOrder other) {
        return itemKey.equals(other.itemKey)
            && owner.equalsIgnoreCase(other.owner)
            && Math.abs(unitPrice - other.unitPrice) < 0.005
            && target == other.target;
    }
}

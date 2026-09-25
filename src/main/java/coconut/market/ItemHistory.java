package coconut.market;

import java.util.ArrayList;
import java.util.List;

/**
 * Alles, was ueber ein Item beobachtet wurde: die zuletzt gesehenen Angebote und Orders,
 * Preis-Schnappschuesse und die daraus erkannten Verkaeufe und Lieferungen.
 */
public final class ItemHistory {
    /** Ein Preisstand zu einem Zeitpunkt. */
    public record PriceSnapshot(long at, double lowestUnit, double medianUnit, int listings, long units) {}

    /** Ein Angebot ist vor Ablauf verschwunden - verkauft (oder zurueckgezogen). */
    public record SaleEvent(long at, long units, double unitPrice) {}

    /** An eine Order wurde geliefert - so schnell fliesst Ware in Kauf-Orders. */
    public record FillEvent(long at, long units, double unitPrice) {}

    public final String itemKey;
    public String itemName;
    public int maxCount = 64;
    public boolean tradeable = true;

    final List<Listing> activeListings = new ArrayList<>();
    final List<BuyOrder> activeOrders = new ArrayList<>();
    final List<PriceSnapshot> snapshots = new ArrayList<>();
    final List<SaleEvent> sales = new ArrayList<>();
    final List<FillEvent> fills = new ArrayList<>();

    /** Wann das Item zuletzt/zuerst im Auktionshaus gesehen wurde. */
    long firstSeen = -1;
    long lastSeen = -1;

    /** Zeitraum, in dem Verkaeufe erkannt werden konnten (passende Sortierung). */
    long firstInference = -1;
    long lastInference = -1;

    /** Zeitraum, in dem Orders des Items beobachtet wurden. */
    long firstOrderSeen = -1;
    long lastOrderSeen = -1;

    /** Anzahl der Beobachtungen im Auktionshaus. */
    int observations;

    public ItemHistory(String itemKey) {
        this.itemKey = itemKey;
        this.itemName = itemKey;
    }

    public List<Listing> activeListings() {
        return List.copyOf(activeListings);
    }

    public List<BuyOrder> activeOrders() {
        return List.copyOf(activeOrders);
    }

    public List<PriceSnapshot> snapshots() {
        return List.copyOf(snapshots);
    }

    public List<SaleEvent> sales() {
        return List.copyOf(sales);
    }

    public List<FillEvent> fills() {
        return List.copyOf(fills);
    }

    public int observations() {
        return observations;
    }

    void seenAt(long now) {
        if (firstSeen < 0) firstSeen = now;
        lastSeen = Math.max(lastSeen, now);
    }

    void inferenceAt(long now) {
        if (firstInference < 0) firstInference = now;
        lastInference = Math.max(lastInference, now);
    }

    void orderSeenAt(long now) {
        if (firstOrderSeen < 0) firstOrderSeen = now;
        lastOrderSeen = Math.max(lastOrderSeen, now);
    }
}

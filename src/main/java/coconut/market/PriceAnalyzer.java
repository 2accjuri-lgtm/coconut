package coconut.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Preise eines Items: guenstigstes Angebot, Marktmedian, hoechster sinnvoller Preis, Median
 * der Vergangenheit, Trend - und die hoechste Kauf-Order.
 *
 * <p>Ausreisser fliegen vorher raus (Median plus/minus einige robuste Standardabweichungen):
 * ein einzelnes Koeder-Angebot fuer $1 oder ein Fantasiepreis sollen weder den Marktpreis noch
 * den eigenen Verkaufspreis bestimmen.
 */
public final class PriceAnalyzer {
    /** Angebote/Orders, die laenger als das vor der letzten Beobachtung gesehen wurden, zaehlen nicht mehr als aktuell. */
    static final long FRESH_MS = 15 * 60_000;

    /** Mindestens so viele Schnappschuesse fuer einen Trend. */
    private static final int MIN_TREND_POINTS = 3;

    private PriceAnalyzer() {}

    /**
     * @param lowestUnit        guenstigster (bereinigter) Stueckpreis, 0 wenn keiner
     * @param medianUnit        Median der aktuellen Stueckpreise
     * @param highestRelevant   75-%-Quantil - darueber kauft kaum jemand
     * @param historicalMedian  Median der Vergangenheit, 0 wenn keine
     * @param trendPerHour      Preisaenderung pro Stunde als Anteil (-0.02 = -2 %/h)
     * @param outliers          aussortierte Angebote
     * @param listings          aktuelle Angebote (bereinigt)
     * @param topOrderUnit      hoechste Kauf-Order pro Stueck, 0 wenn keine
     */
    public record PriceStats(double lowestUnit, double medianUnit, double highestRelevant, double historicalMedian,
                             double trendPerHour, int outliers, int listings, double topOrderUnit) {

        public boolean hasMarket() {
            return listings > 0 && lowestUnit > 0;
        }
    }

    public static PriceStats analyze(ItemHistory h, long now, MarketConfig config) {
        List<Double> prices = new ArrayList<>();
        // Zuletzt vor zu langer Zeit gesehen: auf einem schnellen Markt ist das kein aktueller Preis
        if (!config.pricesTooOld(h.lastSeen, now)) {
            for (Listing listing : freshListings(h, now)) prices.add(listing.unitPrice());
        }

        List<Double> kept = withoutOutliers(prices, config.outlierFactor);
        Collections.sort(kept);

        double lowest = kept.isEmpty() ? 0 : kept.get(0);
        double median = median(kept);
        double high = quantile(kept, 0.75);

        long since = now - (long) (config.priceWindowHours() * 3_600_000);
        List<Double> history = new ArrayList<>();
        for (ItemHistory.PriceSnapshot s : h.snapshots) if (s.at() >= since && s.medianUnit() > 0) history.add(s.medianUnit());
        Collections.sort(history);
        double historical = median(history);

        BuyOrder top = config.pricesTooOld(h.lastOrderSeen, now) ? null : topOrder(h, now);

        return new PriceStats(lowest, median, high, historical, trend(h, since, historical), prices.size() - kept.size(),
            kept.size(), top == null ? 0 : top.unitPrice());
    }

    /** Die Angebote aus der letzten Beobachtung des Items, die noch laufen. */
    static List<Listing> freshListings(ItemHistory h, long now) {
        List<Listing> fresh = new ArrayList<>();
        for (Listing listing : h.activeListings) {
            if (listing.expiresAt() > now && listing.seenAt() >= h.lastSeen - FRESH_MS && listing.tradeable()) fresh.add(listing);
        }
        return fresh;
    }

    /** Hoechste noch offene Kauf-Order aus der letzten Beobachtung. */
    static BuyOrder topOrder(ItemHistory h, long now) {
        BuyOrder top = null;
        for (BuyOrder order : h.activeOrders) {
            if (order.remaining() <= 0 || order.seenAt() < h.lastOrderSeen - FRESH_MS) continue;
            if (top == null || order.unitPrice() > top.unitPrice()) top = order;
        }
        return top;
    }

    /** Offene Menge aller aktuellen Orders. */
    static long openOrderUnits(ItemHistory h, long now) {
        long units = 0;
        for (BuyOrder order : h.activeOrders) if (order.seenAt() >= h.lastOrderSeen - FRESH_MS) units += order.remaining();
        return units;
    }

    /** Offene Menge der Orders, die mehr bieten als {@code unitPrice} - die werden vor einem beliefert. */
    public static long orderUnitsAbove(ItemHistory h, double unitPrice) {
        long units = 0;
        for (BuyOrder order : h.activeOrders) {
            if (order.seenAt() >= h.lastOrderSeen - FRESH_MS && order.unitPrice() > unitPrice + 1e-9) units += order.remaining();
        }
        return units;
    }

    /** Angebotene Menge bis einschliesslich {@code unitPrice} - die wird vor einem verkauft. */
    public static long listedUnitsAtOrBelow(ItemHistory h, long now, double unitPrice) {
        long units = 0;
        for (Listing listing : freshListings(h, now)) if (listing.unitPrice() <= unitPrice + 1e-9) units += listing.count();
        return units;
    }

    /** Preisstand fuer den Verlauf; {@code null}, wenn gerade nichts angeboten wird. */
    static ItemHistory.PriceSnapshot snapshot(ItemHistory h, long now) {
        List<Listing> fresh = freshListings(h, now);
        if (fresh.isEmpty()) return null;

        List<Double> prices = new ArrayList<>();
        long units = 0;
        for (Listing listing : fresh) {
            prices.add(listing.unitPrice());
            units += listing.count();
        }
        Collections.sort(prices);
        return new ItemHistory.PriceSnapshot(now, prices.get(0), median(prices), fresh.size(), units);
    }

    // ------------------------------------------------------------------ Statistik

    /** Robuster Ausreisser-Filter: Median +- Faktor x MAD (in Standardabweichungen umgerechnet). */
    static List<Double> withoutOutliers(List<Double> values, double factor) {
        if (values.size() < 3) return new ArrayList<>(values);

        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        double median = median(sorted);

        List<Double> deviations = new ArrayList<>();
        for (double v : sorted) deviations.add(Math.abs(v - median));
        Collections.sort(deviations);
        double mad = median(deviations) * 1.4826;

        // Fast alle gleich (MAD 0): dann gilt, was hoechstens 50 % vom Median abweicht
        double limit = mad > 1e-9 ? factor * mad : median * 0.5;

        List<Double> kept = new ArrayList<>();
        for (double v : sorted) if (Math.abs(v - median) <= limit) kept.add(v);
        return kept;
    }

    static double median(List<Double> sorted) {
        if (sorted.isEmpty()) return 0;
        int n = sorted.size();
        return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
    }

    static double quantile(List<Double> sorted, double q) {
        if (sorted.isEmpty()) return 0;
        int index = (int) Math.ceil(q * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    /** Lineare Regression der Mediane ueber die Zeit, als Anteil vom Median pro Stunde. */
    static double trend(ItemHistory h, long since, double reference) {
        List<ItemHistory.PriceSnapshot> points = new ArrayList<>();
        for (ItemHistory.PriceSnapshot s : h.snapshots) if (s.at() >= since && s.medianUnit() > 0) points.add(s);
        if (points.size() < MIN_TREND_POINTS || reference <= 0) return 0;

        double t0 = points.get(0).at();
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (ItemHistory.PriceSnapshot p : points) {
            double x = (p.at() - t0) / 3_600_000.0;
            double y = p.medianUnit();
            sx += x;
            sy += y;
            sxx += x * x;
            sxy += x * y;
        }
        int n = points.size();
        double denominator = n * sxx - sx * sx;
        if (Math.abs(denominator) < 1e-12) return 0;

        double slope = (n * sxy - sx * sy) / denominator;
        return slope / reference;
    }
}

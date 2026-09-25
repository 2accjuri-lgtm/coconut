package coconut.market;

import java.util.ArrayList;
import java.util.List;

/**
 * Nachfrage und Liquiditaet eines Items - gelernt aus den eigenen Beobachtungen.
 *
 * <p><b>Verkaeufe</b> werden erkannt, wenn ein bekanntes, noch laufendes Angebot fehlt, obwohl
 * es auf der gerade sichtbaren Seite stehen muesste: Bei Preis-Sortierung zeigt eine Seite
 * alle Angebote zwischen ihrem kleinsten und groessten Preis, bei Zeit-Sortierung alle
 * zwischen ihrem fruehesten und spaetesten Ablauf. Liegt ein bekanntes Angebot echt innerhalb
 * dieses Fensters und fehlt, ist es weg - verkauft oder zurueckgezogen. Auf der ersten Seite
 * reicht das Fenster bis zum Anfang: dort muss alles stehen, was billiger (bzw. neuer) ist -
 * genau dort wird ja zuerst gekauft. Ohne bekannte Sortierung wird nichts gefolgert.
 *
 * <p><b>Nachfrage-Score</b> (0-100), deterministisch:
 * <ul>
 *   <li>50 % Verkaufstempo: {@code 1 - e^(-verkauft pro Stunde / 64)} - ein Stack pro Stunde
 *       gibt 63 %, vier Stacks fast 100 %.</li>
 *   <li>25 % Konkurrenz: {@code 1 / (1 + Vorrat in Stunden / 4)} - wie lange das guenstige
 *       Angebot beim beobachteten Tempo reicht.</li>
 *   <li>25 % Preisstabilitaet: {@code 1 - 3 x Variationskoeffizient} der Mediane.</li>
 * </ul>
 */
public final class DemandAnalyzer {
    /** Ein Angebot, das so kurz vor dem Ablauf steht, gilt nicht als verkauft, wenn es fehlt. */
    private static final long EXPIRY_MARGIN_MS = 60_000;

    /** Unter dieser Beobachtungsdauer (Stunden) sind Raten Zufall. */
    private static final double MIN_RATE_SPAN_HOURS = 0.25;

    private DemandAnalyzer() {}

    /**
     * @param salesPerHour  am AH verkaufte Stueck pro Stunde, NaN wenn unbekannt
     * @param fillsPerHour  an Orders gelieferte Stueck pro Stunde, NaN wenn unbekannt
     * @param nearUnits     angebotene Menge bis 5 % ueber dem guenstigsten Preis
     * @param hoursOfSupply wie lange diese Menge beim Verkaufstempo reicht
     * @param stability     0-1, 1 = Preis ruhig
     * @param score         Nachfrage-Score 0-100
     */
    public record DemandStats(double salesPerHour, double fillsPerHour, long nearUnits, double hoursOfSupply,
                              double stability, double score, int observations, double observedHours) {

        public boolean knowsSales() {
            return !Double.isNaN(salesPerHour);
        }

        public boolean knowsFills() {
            return !Double.isNaN(fillsPerHour);
        }
    }

    // ------------------------------------------------------------------ Verkaeufe erkennen

    /** Laesst diese Seite ueberhaupt Rueckschluesse auf Verkaeufe zu? */
    static boolean canInferSales(ParsedPage page) {
        return page.kind() == ParsedPage.Kind.AUCTIONS && page.sort() != ParsedPage.Sort.UNKNOWN
            && page.stackFilter() != ParsedPage.StackFilter.UNKNOWN && !page.listings().isEmpty();
    }

    /**
     * Welche bekannten Angebote des Items fehlen, obwohl sie auf dieser Seite stehen muessten.
     * Aendert {@code known} nicht.
     */
    static List<Listing> detectVanished(List<Listing> known, ParsedPage page, String itemKey) {
        List<Listing> vanished = new ArrayList<>();
        if (!canInferSales(page)) return vanished;

        long now = page.observedAt();
        boolean byPrice = page.sort() == ParsedPage.Sort.LOWEST_PRICE || page.sort() == ParsedPage.Sort.HIGHEST_PRICE;

        // Das Sichtfenster der Seite - ueber alle Angebote, denn sortiert wird die ganze Seite
        double lo = Double.MAX_VALUE;
        double hi = -Double.MAX_VALUE;
        for (Listing l : page.listings()) {
            double key = byPrice ? l.price() : l.expiresAt();
            lo = Math.min(lo, key);
            hi = Math.max(hi, key);
        }
        double tolerance = byPrice ? 1e-6 : Listing.EXPIRY_TOLERANCE_MS;

        // Erste Seite: das Fenster ist zum Anfang der Sortierung hin offen
        boolean ascending = page.sort() == ParsedPage.Sort.LOWEST_PRICE || page.sort() == ParsedPage.Sort.OLDEST;
        if (page.page() == 1) {
            if (ascending) lo = -Double.MAX_VALUE;
            else hi = Double.MAX_VALUE;
        }

        List<Listing> onPage = new ArrayList<>(page.listings());
        for (Listing k : known) {
            if (!k.itemKey().equals(itemKey)) continue;

            // Noch da? (jeder Treffer zaehlt nur einmal)
            Listing match = null;
            for (Listing l : onPage) {
                if (l.sameAs(k)) {
                    match = l;
                    break;
                }
            }
            if (match != null) {
                onPage.remove(match);
                continue;
            }

            if (!page.filterAllows(k)) continue;
            if (k.expiresAt() <= now + EXPIRY_MARGIN_MS) continue;

            double key = byPrice ? k.price() : k.expiresAt();
            if (key > lo + tolerance && key < hi - tolerance) vanished.add(k);
        }
        return vanished;
    }

    // ------------------------------------------------------------------ Kennzahlen

    public static DemandStats analyze(ItemHistory h, long now, MarketConfig config, PriceAnalyzer.PriceStats price) {
        long since = now - (long) (config.lookbackHours * 3_600_000);

        double salesPerHour = rate(h.sales.stream().filter(s -> s.at() >= since).mapToLong(ItemHistory.SaleEvent::units).sum(),
            h.firstInference, h.lastInference, since);
        double fillsPerHour = rate(h.fills.stream().filter(f -> f.at() >= since).mapToLong(ItemHistory.FillEvent::units).sum(),
            h.firstOrderSeen, h.lastOrderSeen, since);

        long nearUnits = price.hasMarket() ? PriceAnalyzer.listedUnitsAtOrBelow(h, now, price.lowestUnit() * 1.05) : 0;
        double hoursOfSupply = Double.isNaN(salesPerHour) ? Double.NaN
            : salesPerHour <= 0 ? Double.POSITIVE_INFINITY : nearUnits / salesPerHour;

        double stability = stability(h, since);
        double observedHours = h.firstSeen < 0 ? 0 : (h.lastSeen - Math.max(h.firstSeen, since)) / 3_600_000.0;

        return new DemandStats(salesPerHour, fillsPerHour, nearUnits, hoursOfSupply, stability,
            score(salesPerHour, hoursOfSupply, stability), h.observations, Math.max(0, observedHours));
    }

    /** Nachfrage-Score 0-100 aus Tempo, Konkurrenz und Stabilitaet (siehe Klassenbeschreibung). */
    public static double score(double salesPerHour, double hoursOfSupply, double stability) {
        if (Double.isNaN(salesPerHour)) return 0;

        double speed = 1 - Math.exp(-salesPerHour / 64.0);
        double competition = Double.isNaN(hoursOfSupply) || Double.isInfinite(hoursOfSupply) ? 0 : 1 / (1 + hoursOfSupply / 4.0);
        return 100 * (0.5 * speed + 0.25 * competition + 0.25 * stability);
    }

    /**
     * Erwartete Verkaufszeit in Stunden fuer {@code quantity} Stueck zum Preis {@code unitPrice}:
     * erst muss alles verkauft sein, was billiger oder gleich teuer angeboten wird, dann die
     * eigene Menge.
     */
    public static double expectedSellHours(ItemHistory h, long now, DemandStats demand, double unitPrice, long quantity) {
        if (!demand.knowsSales() || demand.salesPerHour() <= 0) return Double.POSITIVE_INFINITY;

        long ahead = PriceAnalyzer.listedUnitsAtOrBelow(h, now, unitPrice);
        return (ahead + quantity) / demand.salesPerHour();
    }

    /**
     * Erwartete Zeit, bis eine Order ueber {@code quantity} Stueck zu {@code unitPrice} voll ist:
     * Orders mit hoeherem Preis werden zuerst beliefert.
     */
    public static double expectedFillHours(ItemHistory h, DemandStats demand, double unitPrice, long quantity) {
        if (!demand.knowsFills() || demand.fillsPerHour() <= 0) return Double.POSITIVE_INFINITY;

        long ahead = PriceAnalyzer.orderUnitsAbove(h, unitPrice);
        return (ahead + quantity) / demand.fillsPerHour();
    }

    /** Menge pro Stunde, oder NaN, wenn zu kurz beobachtet. */
    private static double rate(long units, long first, long last, long since) {
        if (first < 0 || last < 0) return Double.NaN;

        double hours = (last - Math.max(first, since)) / 3_600_000.0;
        if (hours < MIN_RATE_SPAN_HOURS) return Double.NaN;
        return units / hours;
    }

    /** 1 - 3 x Variationskoeffizient der Mediane; ohne Verlauf 0.5 (weder gut noch schlecht). */
    static double stability(ItemHistory h, long since) {
        List<Double> values = new ArrayList<>();
        for (ItemHistory.PriceSnapshot s : h.snapshots) if (s.at() >= since && s.medianUnit() > 0) values.add(s.medianUnit());
        if (values.size() < 2) return 0.5;

        double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        if (mean <= 0) return 0;
        double variance = values.stream().mapToDouble(v -> (v - mean) * (v - mean)).sum() / values.size();
        double cv = Math.sqrt(variance) / mean;
        return Math.max(0, Math.min(1, 1 - 3 * cv));
    }
}

package coconut.market;

/**
 * Alle Grenzen und Stellschrauben des Markt-Handels an einer Stelle.
 *
 * <p>Im Spiel fuellt das Modul {@code Market Trader} diese Werte aus seinen Einstellungen;
 * Tests setzen sie direkt. Prozentwerte sind Anteile (0.08 = 8 %), Geld in Dollar, Zeiten in
 * Stunden bzw. Sekunden wie im Namen angegeben.
 */
public final class MarketConfig {
    /** Nur anzeigen, was getan wuerde - nie echt kaufen oder verkaufen. */
    public boolean dryRun = true;

    /** Not-Aus: nichts bewerten, nichts tun. */
    public boolean emergencyStop = false;

    // ------------------------------------------------------------------ Kapital

    /** Verfuegbares Guthaben in $. */
    public double availableBalance = 100_000;

    /** Hoechstens so viel vom Guthaben darf insgesamt gebunden sein (MAX_TOTAL_CAPITAL_USAGE). */
    public double maxTotalCapitalUsage = 0.60;

    /** Hoechstens so viel vom Guthaben in einem einzigen Item (MAX_ITEM_CAPITAL_USAGE). */
    public double maxItemCapitalUsage = 0.20;

    // ------------------------------------------------------------------ Schwellen

    /** Mindestgewinn eines Trades in $ (MIN_PROFIT). */
    public double minProfit = 500;

    /** Mindestmarge (MIN_MARGIN). */
    public double minMargin = 0.08;

    /** Mindest-Nachfrage 0-100 (MIN_DEMAND_SCORE). */
    public double minDemandScore = 40;

    /** Laengste erwartete Verkaufszeit in Stunden (MAX_EXPECTED_SELL_TIME). */
    public double maxExpectedSellTimeHours = 2.0;

    /**
     * Mindest-Liquiditaet der Einkaufsseite: laengste erwartete Zeit, bis die eigene Order
     * voll ist (Stunden). Solange wartet das Kapital, ohne etwas zu verdienen.
     */
    public double maxExpectedFillTimeHours = 4.0;

    /** Hoechstmenge pro Order. */
    public int maxOrderQuantity = 640;

    /** Kleinere Orders lohnen den Aufwand nicht. */
    public int minOrderQuantity = 16;

    /** Groesster erwarteter Preisverfall waehrend der Haltedauer (Anteil). */
    public double maxPriceDrop = 0.10;

    // ------------------------------------------------------------------ Datenbasis

    /** Mindestens so viele Marktbeobachtungen des Items, sonst wird nicht gehandelt. */
    public int minObservations = 5;

    /** Mindestens so lange muss das Item schon beobachtet sein (Stunden). */
    public double minObservedHours = 0.5;

    /** Wie weit zurueck Beobachtungen zaehlen (Stunden). */
    public double lookbackHours = 24;

    /**
     * So alt darf die letzte Beobachtung eines Items hoechstens sein, damit seine Preise als
     * aktuell gelten (Minuten). Auf einem schnellen Markt ist ein Preis von vor einer Stunde
     * keiner mehr - dann wird auf den naechsten Scan gewartet statt darauf gehandelt.
     * 0 = keine Grenze (nur die laufenden Angebote der letzten Beobachtung zaehlen).
     */
    public double maxPriceAgeMinutes = 0;

    /**
     * Zeitraum fuer den Vergleichspreis der Vergangenheit und den Trend (Stunden) - kuerzer als
     * {@link #lookbackHours}, weil sich Preise schneller aendern als die Nachfrage.
     * 0 = wie {@link #lookbackHours}.
     */
    public double priceHistoryHours = 0;

    /**
     * Beobachtungsliste: nur diese Items werden bewertet (Minecraft-IDs wie
     * {@code minecraft:end_crystal}). Varianten zaehlen mit - {@code minecraft:potion} umfasst
     * alle Traenke. Leer = alle gesehenen Items.
     */
    public java.util.Set<String> watchlist = java.util.Set.of();

    /** Gehoert dieses Item (samt Variante, z. B. {@code minecraft:potion#...}) zur Beobachtungsliste? */
    public boolean watches(String itemKey) {
        if (watchlist.isEmpty()) return true;

        int variant = itemKey.indexOf('#');
        return watchlist.contains(variant < 0 ? itemKey : itemKey.substring(0, variant));
    }

    /** Sind die Preise eines Items zuletzt vor {@code at} gesehen worden, zu alt? */
    public boolean pricesTooOld(long lastSeen, long now) {
        return maxPriceAgeMinutes > 0 && (lastSeen < 0 || now - lastSeen > maxPriceAgeMinutes * 60_000);
    }

    public double priceWindowHours() {
        return priceHistoryHours > 0 ? priceHistoryHours : lookbackHours;
    }

    // ------------------------------------------------------------------ Preise

    /** Gebuehr beim Verkauf, Anteil vom Verkaufspreis. */
    public double sellFeePercent = 0.0;

    /** Feste Gebuehr pro Angebot in $. */
    public double listingFee = 0.0;

    /** Gebuehr auf eine Kauf-Order, Anteil vom Orderwert. */
    public double orderFeePercent = 0.0;

    /**
     * Einstellgebuehr, Anteil vom Preis des Angebots (HugoSMP: 1 %). Wird beim Einstellen
     * faellig und beim Zurueckholen nicht erstattet.
     */
    public double listingFeePercent = 0.0;

    /**
     * Verkaufssteuer, gestaffelt nach dem Preis des Angebots: bis {@code sellTaxLimits[i]}
     * gilt {@code sellTaxRates[i]}, darueber der letzte Satz. HugoSMP: bis $10,000 1 %, bis
     * $1,000,000 2 %, darueber 3 % - nur bei erfolgreichem Verkauf. Leer = keine Steuer.
     */
    public double[] sellTaxLimits = {};
    public double[] sellTaxRates = {};

    /** Steuersatz fuer ein Angebot zu diesem Gesamtpreis. */
    public double sellTaxRate(double listingPrice) {
        if (sellTaxRates.length == 0) return 0;

        for (int i = 0; i < sellTaxLimits.length && i < sellTaxRates.length; i++) {
            if (listingPrice <= sellTaxLimits[i]) return sellTaxRates[i];
        }
        return sellTaxRates[sellTaxRates.length - 1];
    }

    /**
     * Alles, was vom Verkaufspreis eines Angebots abgeht, als Anteil: pauschale Gebuehr,
     * Einstellgebuehr und die Steuer seiner Preisstufe.
     */
    public double sellCostRate(double listingPrice) {
        return sellFeePercent + listingFeePercent + sellTaxRate(listingPrice);
    }

    /** So weit wird das guenstigste Angebot unterboten (Anteil). */
    public double undercutPercent = 0.005;

    /** So weit wird die hoechste Kauf-Order ueberboten (Anteil). */
    public double outbidPercent = 0.005;

    /** Kleinste Preiseinheit in $ - Preise werden darauf gerundet. */
    public double priceStep = 0.01;

    /** Ausreisser-Grenze: so viele (robuste) Standardabweichungen vom Median. */
    public double outlierFactor = 3.0;

    /**
     * Liegt der guenstigste Preis weiter als das unter dem Median der Vergangenheit, wird er
     * als Ausverkauf/Koeder behandelt: verkauft wird dann nicht darunter, und gekauft wird
     * nicht auf dieser Grundlage.
     */
    public double maxDipBelowHistory = 0.15;

    /** Ab dieser Abweichung vom Median der Vergangenheit gilt ein Preis als extrem. */
    public double extremeDeviation = 0.50;

    // ------------------------------------------------------------------ Ablauf

    /** Pause zwischen zwei Aktionen zum selben Item (Sekunden). */
    public long actionCooldownSeconds = 60;
}

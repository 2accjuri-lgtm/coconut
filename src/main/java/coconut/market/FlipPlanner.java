package coconut.market;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Entscheidet fuer eine Suchseite des Auktionshauses, ob sich ein Flip lohnt: das billigste
 * Angebot kaufen und knapp unter dem naechstbilligen wieder einstellen.
 *
 * <p>Gerechnet wird mit den Gebuehren von HugoSMP: 1 % Einstellgebuehr vom Angebotspreis (wird
 * nicht erstattet) und die Verkaufssteuer gestaffelt wie eine Einkommensteuer - 1 % auf die
 * ersten $10,000, 2 % bis $1,000,000, 3 % auf den Rest. Belegt durch die Order-Lieferung vom
 * 2026-09-25: $1,760,000 Lieferwert, $42,700 Steuer (2.43 %). <b>ANNAHME:</b> Das Auktionshaus
 * rechnet genauso - es zeigt dieselbe Steuertabelle.
 *
 * <p>Reine Logik ohne Minecraft, damit sie getestet werden kann.
 */
public final class FlipPlanner {
    /** Einstellgebuehr, vom Angebotspreis. */
    public static final double LISTING_FEE = 0.01;

    /** So viel unter dem naechstbilligen Angebot wird eingestellt. */
    public static final double UNDERCUT = 0.005;

    private static final double[] TAX_LIMITS = {10_000, 1_000_000};
    private static final double[] TAX_RATES = {0.01, 0.02, 0.03};

    /** Ein Angebot auf der Seite und der Platz, auf dem es liegt. */
    public record Offer(int slot, Listing listing) {}

    /**
     * @param minProfitPercent Mindestgewinn nach allen Gebuehren, in Prozent vom Kaufpreis
     * @param maxPerBuy        hoechstens so viel fuer ein Angebot (0 = egal)
     * @param budgetLeft       so viel darf insgesamt noch ausgegeben werden
     * @param minOthers        so viele andere Angebote muss es geben - sonst ist der Preis Zufall
     * @param self             eigener Name - eigene Angebote werden weder gekauft noch als Preis genommen
     */
    public record Limits(double minProfitPercent, double maxPerBuy, double budgetLeft, int minOthers, String self) {}

    /** Kaufen, was auf {@code slot} liegt, und fuer {@code resaleTotal} wieder einstellen. */
    public record Plan(int slot, Listing listing, long resaleTotal, double profit, double profitPercent) {
        public String describe() {
            return String.format(Locale.ROOT, "%dx %s fuer %s kaufen, fuer %s einstellen - Gewinn %s (%.1f %%)",
                listing.count(), listing.itemName(), Money.format(listing.price()), Money.format(resaleTotal),
                Money.format(profit), profitPercent);
        }
    }

    /** Entweder ein Plan oder der Grund, warum nicht. */
    public record Result(Plan plan, String reason) {
        static Result no(String reason, Object... args) {
            return new Result(null, String.format(Locale.ROOT, reason, args));
        }
    }

    private FlipPlanner() {}

    public static Result plan(List<Offer> offers, String itemKey, Limits limits) {
        List<Offer> market = new ArrayList<>();
        for (Offer o : offers) {
            Listing l = o.listing();
            if (!l.itemKey().equals(itemKey) || !l.tradeable()) continue;
            if (limits.self() != null && l.seller().equalsIgnoreCase(limits.self())) continue;
            market.add(o);
        }
        if (market.isEmpty()) return Result.no("keine Angebote gefunden");

        market.sort(Comparator.comparingDouble(o -> o.listing().unitPrice()));
        if (market.size() < 1 + limits.minOthers()) {
            return Result.no("nur %d Angebot(e) - zu wenige fuer einen sicheren Preis", market.size());
        }

        Offer cheapest = market.getFirst();
        Listing buy = cheapest.listing();
        double reference = market.get(1).listing().unitPrice();

        long resaleTotal = (long) Math.floor(reference * (1 - UNDERCUT) * buy.count());
        if (resaleTotal < 1) return Result.no("Wiederverkaufspreis unter $1");

        double profit = netProceeds(resaleTotal) - buy.price();
        double percent = profit / buy.price() * 100;

        if (limits.maxPerBuy() > 0 && buy.price() > limits.maxPerBuy()) {
            return Result.no("billigstes Angebot %s ueber dem Hoechstpreis %s", Money.format(buy.price()), Money.format(limits.maxPerBuy()));
        }
        if (buy.price() > limits.budgetLeft()) {
            return Result.no("billigstes Angebot %s ueber dem restlichen Budget %s", Money.format(buy.price()), Money.format(limits.budgetLeft()));
        }
        if (percent < limits.minProfitPercent()) {
            return Result.no("Gewinn nur %.1f %% (billigstes %s/Stk, naechstes %s/Stk)", percent,
                Money.format(buy.unitPrice()), Money.format(reference));
        }

        return new Result(new Plan(cheapest.slot(), buy, resaleTotal, profit, percent), null);
    }

    /** Was von einem Verkauf fuer {@code price} uebrig bleibt: minus Einstellgebuehr und Steuer. */
    public static double netProceeds(double price) {
        return price - price * LISTING_FEE - tax(price);
    }

    /** Die Verkaufssteuer, gestaffelt: jeder Satz gilt nur fuer den Teil in seiner Stufe. */
    public static double tax(double price) {
        double tax = 0;
        double lower = 0;
        for (int i = 0; i < TAX_RATES.length; i++) {
            double upper = i < TAX_LIMITS.length ? TAX_LIMITS[i] : Double.MAX_VALUE;
            if (price <= lower) break;
            tax += (Math.min(price, upper) - lower) * TAX_RATES[i];
            lower = upper;
        }
        return tax;
    }
}

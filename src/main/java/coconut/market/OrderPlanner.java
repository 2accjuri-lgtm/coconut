package coconut.market;

import java.util.List;
import java.util.Locale;

/**
 * Entscheidet, ob und zu welchem Preis eine eigene Kauf-Order lohnt: Spieler liefern an die
 * Order, die abgeholte Ware geht ins Auktionshaus - knapp unter das billigste Angebot.
 *
 * <p>Preis: einen kleinen Schritt ueber der bestbezahlten fremden Order, damit Lieferanten zuerst
 * zu uns kommen. Gibt es keine, der hoechste Preis, bei dem der Mindestgewinn noch sitzt.
 * Gerechnet wird mit 1 % Erstellgebuehr auf die Einzahlung (Menue "Erstellgebuehr", nicht
 * erstattet) und beim Wiederverkauf mit Einstellgebuehr und gestaffelter Steuer wie im
 * {@link FlipPlanner}, je Stack ein Angebot.
 */
public final class OrderPlanner {
    /** Erstellgebuehr einer Order, von der Einzahlung. */
    public static final double ORDER_FEE = 0.01;

    /** Hoechstens so viele Stacks pro Order - die Ware muss beim Abholen ins Inventar passen. */
    public static final int MAX_STACKS = 27;

    /** @param unitPrice was wir pro Stueck bieten; {@code resaleUnit} der Wiederverkaufspreis im Auktionshaus */
    public record Plan(String itemKey, double unitPrice, int amount, double resaleUnit, double profit, double profitPercent) {
        public double deposit() {
            return unitPrice * amount;
        }

        public double totalCost() {
            return deposit() * (1 + ORDER_FEE);
        }

        public String describe(String name) {
            return String.format(Locale.ROOT, "Order %dx %s zu %s/Stk (%s gesamt), Wiederverkauf %s/Stk - Gewinn %s (%.1f %%)",
                amount, name, Money.format(unitPrice), Money.format(totalCost()), Money.format(resaleUnit),
                Money.format(profit), profitPercent);
        }
    }

    public record Result(Plan plan, String reason) {
        static Result no(String reason, Object... args) {
            return new Result(null, String.format(Locale.ROOT, reason, args));
        }
    }

    private OrderPlanner() {}

    /**
     * @param auctions  Angebote aus der Suche im Auktionshaus
     * @param orders    fremde Orders aus der Suche bei den Orders
     * @param stackSize Stackgroesse des Items (fuer Steuer und Obergrenze)
     */
    public static Result plan(List<Listing> auctions, List<BuyOrder> orders, String itemKey, int stackSize, FlipPlanner.Limits limits) {
        String self = limits.self();

        List<Listing> market = auctions.stream()
            .filter(l -> l.itemKey().equals(itemKey) && l.tradeable() && (self == null || !l.seller().equalsIgnoreCase(self)))
            .sorted((a, b) -> Double.compare(a.unitPrice(), b.unitPrice()))
            .toList();
        if (market.size() < limits.minOthers()) {
            return Result.no("nur %d Angebot(e) im Auktionshaus - kein sicherer Wiederverkaufspreis", market.size());
        }

        double resaleUnit = market.getFirst().unitPrice() * (1 - FlipPlanner.UNDERCUT);
        int stack = Math.max(1, stackSize);
        double netUnit = FlipPlanner.netProceeds(resaleUnit * stack) / stack;

        // Der hoechste Preis pro Stueck, bei dem nach allen Gebuehren noch der Mindestgewinn bleibt
        double maxUnit = netUnit / (1 + ORDER_FEE) / (1 + limits.minProfitPercent() / 100.0);

        double best = orders.stream()
            .filter(o -> o.itemKey().equals(itemKey) && o.remaining() > 0 && (self == null || !o.owner().equalsIgnoreCase(self)))
            .mapToDouble(BuyOrder::unitPrice)
            .max().orElse(-1);

        double price = round(best > 0 ? best + step(best) : maxUnit);
        if (price <= 0) return Result.no("Wiederverkaufspreis zu klein");
        if (price > maxUnit) {
            return Result.no("beste Order zahlt schon %s/Stk, Auktionshaus %s/Stk - zu wenig Abstand",
                Money.format(best), Money.format(market.getFirst().unitPrice()));
        }

        double money = limits.maxPerBuy() > 0 ? Math.min(limits.maxPerBuy(), limits.budgetLeft()) : limits.budgetLeft();
        long amount = (long) Math.floor(money / (price * (1 + ORDER_FEE)));
        amount = Math.min(amount, (long) MAX_STACKS * stack);
        if (amount < 1) return Result.no("Budget reicht nicht fuer ein Stueck zu %s", Money.format(price));

        double cost = price * (1 + ORDER_FEE);
        double profit = (netUnit - cost) * amount;
        return new Result(new Plan(itemKey, price, (int) amount, resaleUnit, profit, (netUnit / cost - 1) * 100), null);
    }

    /**
     * Soll eine laufende eigene Order weg? Ja, wenn sie ueberboten ist (dann wird sie nicht
     * beliefert) oder wenn sie beim heutigen Auktionshaus-Preis Verlust macht.
     *
     * @return der Grund, oder {@code null}: behalten (auch wenn der Markt gerade nicht lesbar ist)
     */
    public static String cancelReason(double ownUnit, List<Listing> auctions, List<BuyOrder> orders, String itemKey,
                                      int stackSize, FlipPlanner.Limits limits) {
        String self = limits.self();
        List<Listing> market = auctions.stream()
            .filter(l -> l.itemKey().equals(itemKey) && l.tradeable() && (self == null || !l.seller().equalsIgnoreCase(self)))
            .sorted((a, b) -> Double.compare(a.unitPrice(), b.unitPrice()))
            .toList();

        if (market.size() >= limits.minOthers()) {
            int stack = Math.max(1, stackSize);
            double netUnit = FlipPlanner.netProceeds(market.getFirst().unitPrice() * (1 - FlipPlanner.UNDERCUT) * stack) / stack;
            if (ownUnit * (1 + ORDER_FEE) > netUnit) {
                return String.format(Locale.ROOT, "macht Verlust (Order %s/Stk, Wiederverkauf bringt %s/Stk)",
                    Money.format(ownUnit), Money.format(netUnit));
            }
        }

        double best = orders.stream()
            .filter(o -> o.itemKey().equals(itemKey) && o.remaining() > 0 && (self == null || !o.owner().equalsIgnoreCase(self)))
            .mapToDouble(BuyOrder::unitPrice)
            .max().orElse(-1);
        if (best > ownUnit + 0.001) {
            return String.format(Locale.ROOT, "ueberboten (beste fremde %s/Stk, unsere %s/Stk) - wird nicht beliefert",
                Money.format(best), Money.format(ownUnit));
        }
        return null;
    }

    /** Ein kleiner Schritt ueber einem Preis: 0,5 %, mindestens $1 - bei Kleinstpreisen ein Cent. */
    static double step(double price) {
        if (price < 10) return 0.01;
        return Math.max(1, Math.ceil(price * 0.005));
    }

    /** Ab $10 ganze Dollar, darunter Cent - so, wie man es auf ein Schild schreibt. */
    static double round(double price) {
        return price >= 10 ? Math.floor(price) : Math.floor(price * 100) / 100;
    }

    /** Der Preis als Text fuers Schild: "875600" oder "0.25". */
    public static String signText(double price) {
        if (price >= 10 || price == Math.floor(price)) return Long.toString((long) Math.floor(price));
        return String.format(Locale.ROOT, "%.2f", price);
    }
}

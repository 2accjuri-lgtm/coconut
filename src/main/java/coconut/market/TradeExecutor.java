package coconut.market;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Fuehrt Entscheidungen aus. Solange die Ablaeufe "Order erstellen" und "gekaufte Ware
 * abholen" im Spiel nicht belegt sind (siehe {@code docs/market/GUI-Analyse.md}), gibt es nur
 * den {@link DryRun}: er sagt, was er taete, und tut nichts.
 */
public interface TradeExecutor {
    void placeBuyOrder(Decision decision);

    void listForSale(Decision decision);

    /** DRY_RUN: nur ansagen. */
    final class DryRun implements TradeExecutor {
        private final Consumer<String> out;

        public DryRun(Consumer<String> out) {
            this.out = out;
        }

        @Override
        public void placeBuyOrder(Decision d) {
            out.accept(String.format(Locale.ROOT, "Would BUY %dx %s @ %s/unit via order (capital %s) | Expected profit: %s",
                d.quantity(), d.itemName(), Money.format(d.buyUnit()), Money.format(d.profit().requiredCapital()),
                Money.format(d.profit().profit())));
        }

        @Override
        public void listForSale(Decision d) {
            out.accept(String.format(Locale.ROOT, "Would SELL %dx %s @ %s/unit (%s/stack) after purchase",
                d.quantity(), d.itemName(), Money.format(d.sellUnit()), Money.format(d.sellUnit() * d.stackSize())));
        }
    }
}

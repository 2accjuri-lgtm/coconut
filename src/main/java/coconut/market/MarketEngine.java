package coconut.market;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Der Ablauf aus dem Pflichtenheft, ohne Minecraft:
 * SCAN &rarr; PARSE &rarr; UPDATE DATABASE (hier: {@link #onPage}) und
 * PRICES &rarr; DEMAND &rarr; PROFIT &rarr; RISK &rarr; RANK &rarr; SELECT &rarr; ORDER
 * (hier: {@link #evaluate}).
 *
 * <p>Jede Entscheidung geht ins Entscheidungs-Log; abgelehnte Items nur, wenn sich der Grund
 * geaendert hat - sonst stuende dort alle paar Sekunden dasselbe.
 */
public final class MarketEngine {
    private final MarketHistory history;
    private final Portfolio portfolio = new Portfolio();
    private final TradeExecutor executor;
    private final Consumer<String> decisionLog;

    /** Letzter geloggter Stand je Item - geloggt wird nur bei Aenderung. */
    private final Map<String, String> lastLogged = new HashMap<>();

    private List<Decision> lastDecisions = List.of();

    public MarketEngine(MarketHistory history, TradeExecutor executor, Consumer<String> decisionLog) {
        this.history = history;
        this.executor = executor;
        this.decisionLog = decisionLog;
    }

    public MarketHistory history() {
        return history;
    }

    public Portfolio portfolio() {
        return portfolio;
    }

    public List<Decision> lastDecisions() {
        return lastDecisions;
    }

    /** SCAN/PARSE ist schon passiert - hier kommt die gelesene Seite in den Verlauf. */
    public void onPage(ParsedPage page) {
        history.apply(page);
    }

    /**
     * Alle Items bewerten und fuer die Kaufgelegenheiten den Executor aufrufen.
     *
     * @return die Entscheidungen, Kaufgelegenheiten zuerst
     */
    public List<Decision> evaluate(long now, MarketConfig config) {
        history.prune(now, config.lookbackHours);
        if (config.emergencyStop) return lastDecisions = List.of();

        List<Decision> decisions = TradingStrategy.evaluate(history, portfolio, now, config);
        for (Decision d : decisions) {
            log(d);
            if (d.action() != Decision.Action.BUY) continue;

            executor.placeBuyOrder(d);
            executor.listForSale(d);
            portfolio.markAction(d.itemKey(), now);
            // Im Probelauf wird kein Geld gebunden - es wurde ja nichts gekauft
            if (!config.dryRun) portfolio.commit(d.itemKey(), d.profit().requiredCapital());
        }
        return lastDecisions = decisions;
    }

    private void log(Decision d) {
        String key = d.action() + "|" + d.reasons();
        if (d.action() == Decision.Action.REJECTED && key.equals(lastLogged.get(d.itemKey()))) return;

        lastLogged.put(d.itemKey(), key);
        decisionLog.accept(d.toLog());
    }
}

package coconut.market;

import java.util.HashMap;
import java.util.Map;

/**
 * Was schon gebunden ist: offene Orders und Ware, die auf den Verkauf wartet - dazu, wann
 * zuletzt etwas mit einem Item gemacht wurde (Cooldown).
 */
public final class Portfolio {
    private final Map<String, Double> committed = new HashMap<>();
    private final Map<String, Long> lastAction = new HashMap<>();

    public double committedTotal() {
        return committed.values().stream().mapToDouble(Double::doubleValue).sum();
    }

    public double committed(String itemKey) {
        return committed.getOrDefault(itemKey, 0.0);
    }

    public void commit(String itemKey, double amount) {
        committed.merge(itemKey, amount, Double::sum);
    }

    public void release(String itemKey) {
        committed.remove(itemKey);
    }

    public long lastActionAt(String itemKey) {
        return lastAction.getOrDefault(itemKey, Long.MIN_VALUE);
    }

    public void markAction(String itemKey, long now) {
        lastAction.put(itemKey, now);
    }
}

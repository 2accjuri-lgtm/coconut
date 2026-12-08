package coconut.builder.layer;

import coconut.builder.build.SpecialBlocks;
import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Materialverteilung ohne Nachschub.
 *
 * <p>Gibt es fuer ein Item keinen Nachschub (Kisten aus, keine Kiste markiert, oder die Kisten sind leer), reicht der
 * Vorrat im Inventar vielleicht nicht fuer alles. Dann bekommen die groessten Flaechen das Item zuerst - erst die
 * groesste ganz, dann die naechstgroessere, der Rest geht an die naechste. Flaechen, fuer die nichts mehr uebrig
 * ist, werden ausgelassen und am Ende als fehlend gemeldet. Kommt Material dazu (aufgehoben, selbst ins Inventar
 * gelegt), wird neu verteilt.
 */
final class Budget {
    /** Flaechen, die mangels Material ausgelassen werden. */
    private final Set<LayerPlan.Region> starved = new HashSet<>();
    /** Was fuer die ausgelassenen Flaechen fehlt (Item -> Stueck). */
    private final Map<Item, Integer> missing = new HashMap<>();

    /**
     * Neu verteilen. {@code scope}: die Flaechen, um die es noch geht (offene Felder), {@code limited}: Items ohne
     * Nachschub, {@code inventory}: Vorrat je Item.
     */
    void recompute(List<LayerPlan.Region> scope, Set<Item> limited, Map<Item, Integer> inventory, LayerPlan plan) {
        starved.clear();
        missing.clear();
        if (limited.isEmpty()) return;
        Map<Item, List<LayerPlan.Region>> byItem = new HashMap<>();
        for (LayerPlan.Region r : scope) {
            if (r.open.isEmpty() || !limited.contains(r.item)) continue;
            byItem.computeIfAbsent(r.item, k -> new ArrayList<>()).add(r);
        }
        for (Map.Entry<Item, List<LayerPlan.Region>> e : byItem.entrySet()) {
            int supply = inventory.getOrDefault(e.getKey(), 0);
            List<LayerPlan.Region> regions = e.getValue();
            // Groesste zuerst; gleich gross: die tiefere Ebene (wird frueher gebaut).
            regions.sort(Comparator.comparingInt((LayerPlan.Region r) -> -need(r, plan)).thenComparingInt(r -> r.y));
            for (LayerPlan.Region r : regions) {
                int n = need(r, plan);
                if (supply > 0) {
                    supply -= Math.min(supply, n);
                    // Der Teil, der nicht mehr reicht, bleibt offen und wird spaeter als fehlend gemeldet.
                    continue;
                }
                starved.add(r);
                missing.merge(e.getKey(), n, Integer::sum);
            }
        }
    }

    /** Stueckzahl des Items, die die offenen Felder der Flaeche noch brauchen. */
    static int need(LayerPlan.Region r, LayerPlan plan) {
        int n = 0;
        for (BlockPos p : r.open) n += SpecialBlocks.amount(plan.want(p));
        return n;
    }

    boolean starved(LayerPlan.Region r) { return starved.contains(r); }

    Map<Item, Integer> missing() { return missing; }

    void clear() {
        starved.clear();
        missing.clear();
    }
}

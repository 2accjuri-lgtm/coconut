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
 * Vorrat im Inventar vielleicht nicht fuer alles. Dann bekommen die grossen Flaechen das Item zuerst (von unten nach
 * oben, jede ganz), danach die kleinen. Flaechen, fuer die nichts mehr uebrig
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
    void recompute(List<LayerPlan.Region> scope, Set<Item> limited, Map<Item, Integer> inventory, LayerPlan plan,
                   java.util.function.Predicate<BlockPos> solid) {
        starved.clear();
        missing.clear();
        if (limited.isEmpty()) return;
        // Ausgeschlossen: Flaechen, die nur auf ausgelassenen Flaechen stuenden (sie schwebten). Deren Material geht
        // an die naechsten - so lange, bis sich nichts mehr aendert.
        Set<LayerPlan.Region> excluded = new HashSet<>();
        for (int round = 0; round < 8; round++) {
            allocate(scope, limited, inventory, plan, excluded);
            Set<LayerPlan.Region> out = new HashSet<>(starved);
            boolean changed = false;
            for (LayerPlan.Region r : scope) {
                if (r.open.isEmpty() || out.contains(r) || !hangsOn(r, out, plan, solid)) continue;
                excluded.add(r);
                out.add(r);
                changed = true;
            }
            if (!changed) break;
        }
        for (LayerPlan.Region r : excluded) {
            if (starved.add(r)) missing.merge(r.item, need(r, plan), Integer::sum);
        }
    }

    private void allocate(List<LayerPlan.Region> scope, Set<Item> limited, Map<Item, Integer> inventory, LayerPlan plan,
                          Set<LayerPlan.Region> excluded) {
        starved.clear();
        missing.clear();
        Map<Item, List<LayerPlan.Region>> byItem = new HashMap<>();
        for (LayerPlan.Region r : scope) {
            if (r.open.isEmpty() || !limited.contains(r.item) || excluded.contains(r)) continue;
            byItem.computeIfAbsent(r.item, k -> new ArrayList<>()).add(r);
        }
        for (Map.Entry<Item, List<LayerPlan.Region>> e : byItem.entrySet()) {
            int supply = inventory.getOrDefault(e.getKey(), 0);
            List<LayerPlan.Region> regions = e.getValue();
            // Grosse Flaechen zuerst (mindestens halb so gross wie die groesste - eine Wand mit Fenstern zaehlt so viel
            // wie eine ohne), unter ihnen von unten nach oben, damit nichts schwebt. Danach die kleinen, groesste zuerst.
            // Groesse = ganze Flaeche, nicht der offene Rest - sonst verloere eine fast fertige Flaeche ihren Vorrang.
            int max = 0;
            for (LayerPlan.Region r : regions) max = Math.max(max, r.size());
            int big = (max + 1) / 2;
            regions.sort(Comparator.comparingInt((LayerPlan.Region r) -> r.size() >= big ? 0 : 1)
                .thenComparingInt(r -> r.size() >= big ? r.y : -r.size())
                .thenComparingInt(r -> r.y));
            int[] left = {supply};
            Set<LayerPlan.Region> members = new HashSet<>(regions);
            Set<LayerPlan.Region> done = new HashSet<>();
            for (LayerPlan.Region r : regions) fund(r, members, done, left, plan);
        }
    }

    /**
     * Material fuer eine Flaeche - vorher fuer die Flaechen aus demselben Material direkt darunter (sonst bekaeme eine
     * grosse Wand den Vorrat, und die Fensterecken darunter blieben offen). Was nicht mehr reicht, wird ausgelassen.
     */
    private void fund(LayerPlan.Region r, Set<LayerPlan.Region> members, Set<LayerPlan.Region> done, int[] left, LayerPlan plan) {
        if (!done.add(r)) return;
        for (BlockPos p : r.open) {
            LayerPlan.Region under = plan.regionOf(p.down());
            if (under != null && under != r && members.contains(under)) fund(under, members, done, left, plan);
        }
        int n = need(r, plan);
        if (left[0] > 0) {
            left[0] -= Math.min(left[0], n); // der Teil, der nicht mehr reicht, bleibt offen und wird spaeter gemeldet
            return;
        }
        starved.add(r);
        missing.merge(r.item, n, Integer::sum);
    }

    /**
     * Stuende die Flaeche ueberwiegend in der Luft, weil Flaechen unter ihr ausgelassen werden? Ja, wenn mehr ihrer
     * offenen Felder auf ausgelassenen Feldern stuenden als auf etwas, das schon da ist oder noch gebaut wird. (Eine
     * Wand, unter der fast nur Luecken blieben - die paar Fenster darunter tragen sie nicht; ein Dach ueber Waenden,
     * die fehlen werden; ein Schornstein auf so einem Dach.)
     */
    private static boolean hangsOn(LayerPlan.Region r, Set<LayerPlan.Region> out, LayerPlan plan,
                                   java.util.function.Predicate<BlockPos> solid) {
        if (r.open.isEmpty()) return false;
        int overOut = 0, carried = 0;
        for (BlockPos p : r.open) {
            BlockPos below = p.down();
            LayerPlan.Region under = plan.regionOf(below);
            boolean belowOpen = under != null && under.open.contains(below);
            if (belowOpen && out.contains(under)) overOut++;
            else if (belowOpen || solid.test(below)) carried++;
        }
        return overOut > carried;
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

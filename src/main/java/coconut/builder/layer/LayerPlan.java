package coconut.builder.layer;

import coconut.builder.build.SpecialBlocks;
import coconut.builder.schematic.Schematic;
import net.minecraft.block.BlockState;
import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * Bauplan nach Ebenen und einheitlichen Flaechen.
 *
 * <p>Jede Ebene (Y) wird in Flaechen zerlegt: zusammenhaengende Felder (Nachbarn links, rechts, vorne, hinten),
 * die mit demselben Item gebaut werden - ein Steinboden ist eine Flaeche, die Holzwand daneben eine andere.
 * Gebaut wird Ebene fuer Ebene von unten, darin Flaeche fuer Flaeche: erst eine ganz fertig, dann die naechste.
 * So bleibt ein Item lange in der Hand, und grosse Flaechen entstehen am Stueck.
 *
 * <p>Innerhalb einer Flaeche laufen die Felder in Schlangenlinien entlang ihrer laengeren Seite, beginnend an der
 * Ecke, die dem Spieler beim Start der Flaeche am naechsten ist.
 */
final class LayerPlan {

    /** Eine einheitliche Flaeche: gleiche Ebene, gleiches Item, zusammenhaengend. */
    static final class Region {
        final int id;
        final int y;
        final Item item;
        final List<BlockPos> cells;
        final int minX, minZ, maxX, maxZ;
        /** Noch nicht fertige Felder (in Bau-Reihenfolge, sobald {@link #order} gesetzt ist). */
        final LinkedHashSet<BlockPos> open = new LinkedHashSet<>();
        /** Arbeitsreihenfolge (Schlangenlinien), null bis die Flaeche drankommt. */
        List<BlockPos> order;

        Region(int id, int y, Item item, List<BlockPos> cells) {
            this.id = id;
            this.y = y;
            this.item = item;
            this.cells = cells;
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (BlockPos p : cells) {
                x0 = Math.min(x0, p.getX()); z0 = Math.min(z0, p.getZ());
                x1 = Math.max(x1, p.getX()); z1 = Math.max(z1, p.getZ());
            }
            minX = x0; minZ = z0; maxX = x1; maxZ = z1;
        }

        int size() { return cells.size(); }

        /** Waagrechter Abstand (Quadrat) von {@code x/z} zum Rechteck der Flaeche. */
        double distSq(double x, double z) {
            double dx = x < minX ? minX - x : x > maxX + 1 ? x - maxX - 1 : 0;
            double dz = z < minZ ? minZ - z : z > maxZ + 1 ? z - maxZ - 1 : 0;
            return dx * dx + dz * dz;
        }

        /**
         * Reihenfolge festlegen: Reihen entlang der laengeren Seite, in Schlangenlinien, ab der Ecke beim Spieler.
         * Offene Felder werden in diese Reihenfolge gebracht.
         */
        void orderFrom(double px, double pz) {
            boolean alongX = maxX - minX >= maxZ - minZ;
            boolean rowsFromHigh = alongX ? pz > (minZ + maxZ) / 2.0 : px > (minX + maxX) / 2.0;
            boolean firstBackward = alongX ? px > (minX + maxX) / 2.0 : pz > (minZ + maxZ) / 2.0;
            List<BlockPos> sorted = new ArrayList<>(cells);
            sorted.sort(Comparator.comparingInt((BlockPos p) -> {
                int row = alongX ? p.getZ() : p.getX();
                return rowsFromHigh ? -row : row;
            }).thenComparingInt(p -> {
                int row = alongX ? p.getZ() : p.getX();
                int rowIndex = Math.abs(row - (rowsFromHigh ? (alongX ? maxZ : maxX) : (alongX ? minZ : minX)));
                int along = alongX ? p.getX() : p.getZ();
                boolean backward = (rowIndex % 2 == 1) != firstBackward;
                return backward ? -along : along;
            }));
            order = Collections.unmodifiableList(sorted);
            List<BlockPos> stillOpen = new ArrayList<>();
            for (BlockPos p : sorted) if (open.contains(p)) stillOpen.add(p);
            open.clear();
            open.addAll(stillOpen);
        }

        String label() {
            return coconut.builder.build.MaterialManager.displayName(item);
        }
    }

    private final TreeMap<Integer, List<Region>> layers = new TreeMap<>();
    private final Map<BlockPos, Region> regionOf = new HashMap<>();
    private final Map<BlockPos, BlockState> want = new HashMap<>();
    private final int minY;
    private final int maxY;

    LayerPlan(Schematic placed) {
        minY = placed.minY();
        maxY = placed.maxY();
        Map<Integer, Map<BlockPos, Item>> byY = new TreeMap<>();
        for (Map.Entry<BlockPos, BlockState> e : placed.blocks().entrySet()) {
            BlockPos p = e.getKey().toImmutable();
            want.put(p, e.getValue());
            byY.computeIfAbsent(p.getY(), y -> new HashMap<>()).put(p, itemOf(e.getValue()));
        }
        int id = 0;
        for (Map.Entry<Integer, Map<BlockPos, Item>> layer : byY.entrySet()) {
            Map<BlockPos, Item> cells = layer.getValue();
            Set<BlockPos> seen = new java.util.HashSet<>();
            List<Region> regions = new ArrayList<>();
            for (Map.Entry<BlockPos, Item> c : cells.entrySet()) {
                if (seen.contains(c.getKey())) continue;
                List<BlockPos> group = flood(c.getKey(), c.getValue(), cells, seen);
                Region r = new Region(id++, layer.getKey(), c.getValue(), group);
                regions.add(r);
                for (BlockPos p : group) regionOf.put(p, r);
            }
            layers.put(layer.getKey(), regions);
        }
    }

    /** Mit welchem Item ein Block gebaut wird - das bestimmt, was eine "gleiche Flaeche" ist. */
    static Item itemOf(BlockState s) {
        Item i = SpecialBlocks.recipeFor(s).placeItem();
        return i == null ? net.minecraft.item.Items.AIR : i;
    }

    /** Zusammenhaengende Felder mit demselben Item (4er-Nachbarschaft in der Ebene). */
    private static List<BlockPos> flood(BlockPos start, Item item, Map<BlockPos, Item> cells, Set<BlockPos> seen) {
        List<BlockPos> out = new ArrayList<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start);
        seen.add(start);
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            out.add(p);
            for (BlockPos n : new BlockPos[] {p.north(), p.south(), p.east(), p.west()}) {
                if (seen.contains(n) || cells.get(n) != item) continue;
                seen.add(n);
                queue.add(n);
            }
        }
        return out;
    }

    int minY() { return minY; }
    int maxY() { return maxY; }
    int height() { return maxY - minY + 1; }

    NavigableMap<Integer, List<Region>> layers() { return layers; }

    List<Region> regions(int y) { return layers.getOrDefault(y, List.of()); }

    Region regionOf(BlockPos p) { return regionOf.get(p); }

    BlockState want(BlockPos p) { return want.get(p); }

    Set<BlockPos> cells() { return want.keySet(); }

    /** Ebene {@code n} (1 = unterste der Schematic) als Y. */
    int yOfLayer(int n) { return minY + n - 1; }

    /** Nummer (1 = unterste) der Ebene {@code y}. */
    int layerNumber(int y) { return y - minY + 1; }
}

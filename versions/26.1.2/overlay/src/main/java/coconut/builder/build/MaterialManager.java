package coconut.builder.build;

import coconut.builder.schematic.Schematic;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Ermittelt Materialbedarf (aus dem Soll) und Bestand (aktuell nur Spieler-
 * inventar; Kisten/Shulker kommen ueber einen spaeteren StorageScanner dazu).
 */
public final class MaterialManager {
    private MaterialManager() {}

    /**
     * Stellvertreter fuer "irgendeine Hacke/Schaufel" in Bedarfs- und Bestandslisten -
     * welche es ist, spielt keine Rolle (Holz bis Netherit).
     */
    public static final Item ANY_HOE = Items.WOODEN_HOE;
    public static final Item ANY_SHOVEL = Items.WOODEN_SHOVEL;

    /** Schluessel fuer Bedarf/Bestand: Hacken und Schaufeln zaehlen je als eine Sorte. */
    public static Item key(ItemStack stack) {
        if (stack.is(ItemTags.HOES)) return ANY_HOE;
        if (stack.is(ItemTags.SHOVELS)) return ANY_SHOVEL;
        return stack.getItem();
    }

    public static Item key(Item item) {
        return key(item.getDefaultInstance());
    }

    /** Einmaliger Inventar-Abzug fuer einen Planner-Durchlauf (statt 36 Slots je Kandidat). */
    public record InvSnapshot(Set<Item> items, boolean hoe, boolean shovel) {
        public boolean has(Item item) {
            return item != null && items.contains(item);
        }

        /** Werkzeug, Eimer bzw. Pflanze fuer die Folgeaktion da? */
        public boolean hasFor(SpecialBlocks.Recipe r) {
            return switch (r.post()) {
                case NONE -> true;
                case HOE -> hoe;
                case SHOVEL -> shovel;
                case WATERLOG -> items.contains(Items.WATER_BUCKET);
                case FILL, POT -> r.postItem() != null && items.contains(r.postItem());
            };
        }

        /** Alles da, um den Block fertig zu bauen (Item und ggf. Werkzeug)? */
        public boolean canBuild(SpecialBlocks.Recipe r) {
            return (r.placeItem() == null || has(r.placeItem())) && hasFor(r);
        }
    }

    /**
     * Was ein Block braucht, in {@code out} zaehlen: sein Item, dazu Hacke/Schaufel
     * (einmal) bzw. je Block einen Wassereimer.
     */
    public static void countNeed(BlockState want, Map<Item, Integer> out) {
        SpecialBlocks.Recipe r = SpecialBlocks.recipeFor(want);
        Item item = r.placeItem();
        if (item != null && item != Items.AIR) out.merge(item, SpecialBlocks.amount(want), Integer::sum);
        switch (r.post()) {
            case HOE -> out.putIfAbsent(ANY_HOE, 1);
            case SHOVEL -> out.putIfAbsent(ANY_SHOVEL, 1);
            case WATERLOG -> out.merge(Items.WATER_BUCKET, 1, Integer::sum);
            case FILL, POT -> { if (r.postItem() != null) out.merge(r.postItem(), 1, Integer::sum); }
            case NONE -> {}
        }
    }

    public static InvSnapshot snapshot(Player player) {
        Set<Item> items = new HashSet<>();
        boolean hoe = false, shovel = false;
        var main = player.getInventory().getNonEquipmentItems();
        for (int i = 0; i < main.size(); i++) {
            ItemStack stack = main.get(i);
            if (stack.isEmpty()) continue;
            items.add(stack.getItem());
            if (stack.is(ItemTags.HOES)) hoe = true;
            if (stack.is(ItemTags.SHOVELS)) shovel = true;
        }
        return new InvSnapshot(items, hoe, shovel);
    }

    /** Gesamtbedarf: Zielblock -> zu setzendes Item (Farmland zaehlt als Dirt usw.). */
    public static Map<Item, Integer> required(Schematic schematic) {
        Map<Item, Integer> out = new LinkedHashMap<>();
        for (BlockState state : schematic.blocks().values()) {
            Item item = SpecialBlocks.recipeFor(state).placeItem();
            if (item == null || item == Items.AIR) continue;
            out.merge(item, 1, Integer::sum);
        }
        return out;
    }

    /** Bestand im Spielerinventar (Haupt-Slots inkl. Hotbar); Hacken/Schaufeln unter {@link #key}. */
    public static Map<Item, Integer> available(Player player) {
        Map<Item, Integer> out = new HashMap<>();
        var main = player.getInventory().getNonEquipmentItems();
        for (int i = 0; i < main.size(); i++) {
            ItemStack stack = main.get(i);
            if (!stack.isEmpty()) out.merge(key(stack), stack.getCount(), Integer::sum);
        }
        return out;
    }

    public static boolean has(Player player, Item item) {
        if (item == null || item == Items.AIR) return false;
        var main = player.getInventory().getNonEquipmentItems();
        for (int i = 0; i < main.size(); i++) {
            if (main.get(i).is(item)) return true;
        }
        return false;
    }

    /**
     * Was fuer die noch nicht fertigen Bloecke gebraucht wird: jeder Soll-Block, der
     * in der Welt noch nicht stimmt, zaehlt mit seinem Item. {@code world == null}
     * zaehlt alles.
     */
    public static Map<Item, Integer> remaining(Schematic placed, net.minecraft.world.level.Level world) {
        Map<Item, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<net.minecraft.core.BlockPos, BlockState> e : placed.blocks().entrySet()) {
            if (world != null && WorldScanner.matches(world.getBlockState(e.getKey()), e.getValue())) continue;
            Item item = SpecialBlocks.recipeFor(e.getValue()).placeItem();
            if (item == null || item == Items.AIR) continue;
            out.merge(item, 1, Integer::sum);
        }
        return out;
    }

    /** "28× Tiefenschiefer-Fliesen, 4× Glas" - die groessten Luecken zuerst. */
    public static String describe(Map<Item, Integer> missing, int max) {
        StringBuilder sb = new StringBuilder();
        var rows = new java.util.ArrayList<>(missing.entrySet());
        rows.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        int shown = 0;
        for (var e : rows) {
            if (shown == max) {
                sb.append(" und ").append(rows.size() - max).append(" weitere");
                break;
            }
            if (shown > 0) sb.append(", ");
            sb.append(e.getValue()).append("× ").append(displayName(e.getKey()));
            shown++;
        }
        return sb.toString();
    }

    /** Anzeigename; die Werkzeug-Stellvertreter heissen allgemein "Hacke"/"Schaufel". */
    public static String displayName(Item item) {
        if (item == ANY_HOE) return "Hacke";
        if (item == ANY_SHOVEL) return "Schaufel";
        return net.minecraft.network.chat.Component.translatable(item.getDescriptionId()).getString();
    }

    /** Fehlende Menge je Item (Bedarf minus Bestand), nur positive Werte. */
    public static Map<Item, Integer> missing(Schematic schematic, Player player) {
        Map<Item, Integer> need = required(schematic);
        Map<Item, Integer> have = available(player);
        Map<Item, Integer> out = new LinkedHashMap<>();
        for (var e : need.entrySet()) {
            int deficit = e.getValue() - have.getOrDefault(e.getKey(), 0);
            if (deficit > 0) out.put(e.getKey(), deficit);
        }
        return out;
    }
}

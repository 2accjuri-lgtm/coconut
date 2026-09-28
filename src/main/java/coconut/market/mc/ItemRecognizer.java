package coconut.market.mc;

import coconut.market.SlotSnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.BundleContentsComponent;
import net.minecraft.component.type.ContainerComponent;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/**
 * Welches Item ist das - unabhaengig von Namen und Sprache.
 *
 * <p>Schluessel ist die Minecraft-ID, bei Traenken und verzauberten Buechern plus Variante:
 * ein Trank der Schnelligkeit ist eine andere Ware als einer der Staerke. Namen taugen nicht:
 * der Server zeigt mal Englisch ("Bamboo"), mal Deutsch ("Bruchstein").
 *
 * <p>Handelbar ist nur austauschbare Ware - nichts Verzaubertes, nichts Beschaedigtes, keine
 * gefuellte Kiste. Das wird trotzdem beobachtet, aber nie gekauft.
 */
public final class ItemRecognizer {
    private ItemRecognizer() {}

    public static String key(ItemStack stack) {
        String id = Registries.ITEM.getId(stack.getItem()).toString();

        PotionContentsComponent potion = stack.get(DataComponentTypes.POTION_CONTENTS);
        if (potion != null && potion.potion().isPresent()) return id + "#" + potion.potion().get().getIdAsString();

        ItemEnchantmentsComponent stored = stack.get(DataComponentTypes.STORED_ENCHANTMENTS);
        if (stored != null && !stored.isEmpty()) return id + "#" + enchantments(stored);

        // Verzauberte Ausruestung: die Verzauberungen gehoeren zum Schluessel - Schaerfe 5 ist eine andere Ware als ohne
        ItemEnchantmentsComponent enchants = stack.get(DataComponentTypes.ENCHANTMENTS);
        if (enchants != null && !enchants.isEmpty()) return id + "#" + enchantments(enchants);
        return id;
    }

    private static String enchantments(ItemEnchantmentsComponent component) {
        List<String> parts = new ArrayList<>();
        for (var entry : component.getEnchantmentEntries()) parts.add(entry.getKey().getIdAsString() + "=" + entry.getIntValue());
        Collections.sort(parts);
        return String.join(",", parts);
    }

    /** Handelbar: nicht beschaedigt, kein Inhalt. Verzauberungen stehen im Schluessel und sind darum kein Hindernis. */
    public static boolean tradeable(ItemStack stack) {
        if (stack.isDamaged()) return false;

        ContainerComponent container = stack.get(DataComponentTypes.CONTAINER);
        if (container != null && container.iterateNonEmpty().iterator().hasNext()) return false;

        BundleContentsComponent bundle = stack.get(DataComponentTypes.BUNDLE_CONTENTS);
        return bundle == null || bundle.isEmpty();
    }

    /** Platz in reinen Text uebersetzen - ohne Farbcodes. */
    public static SlotSnapshot snapshot(int slot, ItemStack stack) {
        List<String> lore = new ArrayList<>();
        LoreComponent component = stack.get(DataComponentTypes.LORE);
        if (component != null) for (Text line : component.lines()) lore.add(plain(line));

        return new SlotSnapshot(slot, key(stack), plain(stack.getItemName()), stack.getCount(), stack.getMaxCount(),
            tradeable(stack), plain(stack.getName()), List.copyOf(lore));
    }

    /** Nur die Plaetze des Menues, nicht das eigene Inventar darunter. */
    public static List<SlotSnapshot> menu(net.minecraft.client.gui.screen.ingame.HandledScreen<?> screen) {
        List<SlotSnapshot> slots = new ArrayList<>();
        for (net.minecraft.screen.slot.Slot slot : screen.getScreenHandler().slots) {
            if (slot.inventory instanceof net.minecraft.entity.player.PlayerInventory || slot.getStack().isEmpty()) continue;
            slots.add(snapshot(slot.id, slot.getStack()));
        }
        return slots;
    }

    public static String plain(Text text) {
        String s = Formatting.strip(text.getString());
        return s == null ? "" : s;
    }
}

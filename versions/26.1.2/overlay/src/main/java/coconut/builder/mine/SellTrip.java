package coconut.builder.mine;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;

/**
 * Verkaufen per {@code /sell} (HugoSMP): Inventar voll beim Abbau - Befehl schicken, im Verkaufsfenster die unnoetigen
 * Stapel aus dem eigenen Inventar per Shift-Klick hineinlegen, Fenster schliessen; beim Schliessen verkauft der Server.
 * Wie ein Spieler: ein Klick alle {@value #CLICK_GAP} Ticks. Das Geld ist fuer XP-Flaschen & Co.
 *
 * <p>Unnoetig ist alles ausser: Werkzeuge, Waffen und alles mit Haltbarkeit, Ruestung und Anziehbares, Essen,
 * XP-Flaschen, Eimer, Fackeln, Totems, Enderperlen, Shulkerkisten, Verzaubertes, Umbenanntes, der gehaltene Platz und
 * der groesste Stapel Bruchstein/Erde & Co. (zum Ueberbruecken). Was der Server nicht nimmt (liegt nach dem Schliessen
 * noch da), merkt er sich und legt es nicht wieder hinein. Oeffnet sich kein Fenster (Server ohne {@code /sell}),
 * bleibt {@code /sell} bis zum naechsten Start aus - dann wirft er wie bisher Muell weg.
 */
public final class SellTrip {
    private enum Phase { IDLE, WAIT_GUI, MOVE, CLOSED }

    /** So lange (Ticks) darf das Verkaufsfenster nach dem Befehl brauchen. */
    private static final int GUI_TIMEOUT = 60;
    /** Abstand zwischen zwei Shift-Klicks. */
    private static final int CLICK_GAP = 2;
    /** Nach dem Schliessen so lange warten, bis der Server das Inventar aktualisiert hat. */
    private static final int SETTLE = 20;
    /** Fruehestens so lange (Ticks) nach einem Verkauf der naechste - kein Befehls-Spam. */
    private static final int COOLDOWN = 200;

    private static final Set<Item> KEEP = Set.of(
        Items.EXPERIENCE_BOTTLE, Items.BUCKET, Items.WATER_BUCKET, Items.LAVA_BUCKET, Items.TORCH, Items.SOUL_TORCH,
        Items.TOTEM_OF_UNDYING, Items.ENDER_PEARL, Items.ENCHANTED_BOOK);

    private Phase phase = Phase.IDLE;
    private int ticks;
    private int lastClick;
    private long nextAllowed;
    private boolean unavailable;
    private final Set<Item> refused = new HashSet<>();
    private Map<Item, Integer> before = Map.of();
    private Set<Item> offered = new HashSet<>();
    /** Slot (im Fenster), der zuletzt angeklickt wurde, und wie viel darin lag - liegt es danach noch da, ist das Fenster voll. */
    private int lastSlotId = -1;
    private int lastCount;
    private String info = "";

    public boolean isActive() { return phase != Phase.IDLE; }
    public String info() { return info; }

    /** Neuer Abbau: /sell wieder versuchen, Abgelehntes vergessen. */
    public void reset() {
        phase = Phase.IDLE;
        unavailable = false;
        refused.clear();
        nextAllowed = 0;
    }

    /** Laufenden Verkauf abbrechen (Fenster zu). */
    public void stop(LocalPlayer p) {
        if (phase == Phase.MOVE && p != null && isSellScreen(Minecraft.getInstance().screen)) p.closeContainer();
        phase = Phase.IDLE;
    }

    /** Verkauf starten, wenn /sell geht und etwas Unnoetiges im Inventar liegt ({@code now}: Tick-Zaehler). true = Befehl ist raus. */
    public boolean start(LocalPlayer p, long now) {
        if (unavailable || now < nextAllowed || p == null || p.connection == null) return false;
        if (!hasSellable(p)) return false;
        before = counts(p);
        offered = new HashSet<>();
        p.connection.sendCommand("sell");
        phase = Phase.WAIT_GUI;
        ticks = 0;
        lastClick = -100;
        lastSlotId = -1;
        info = "Inventar voll – verkauft Unnötiges per /sell";
        coconut.builder.BuilderCore.LOG.info("[Builder] Inventar voll - /sell");
        return true;
    }

    /** Jeden Tick aufrufen, solange {@link #isActive()} ({@code now}: Tick-Zaehler). */
    public void tick(LocalPlayer p, long now) {
        if (phase == Phase.IDLE || p == null) return;
        Minecraft mc = Minecraft.getInstance();
        ticks++;
        switch (phase) {
            case WAIT_GUI -> {
                if (isSellScreen(mc.screen)) {
                    phase = Phase.MOVE;
                    ticks = 0;
                    return;
                }
                if (ticks > GUI_TIMEOUT) {
                    unavailable = true;
                    phase = Phase.IDLE;
                    info = "Kein /sell auf diesem Server – wirft Müll weg";
                    coconut.builder.BuilderCore.LOG.info("[Builder] /sell: kein Verkaufsfenster nach {} Ticks - bis zum naechsten Start aus", GUI_TIMEOUT);
                }
            }
            case MOVE -> {
                if (!isSellScreen(mc.screen)) { phase = Phase.CLOSED; ticks = 0; return; } // vom Server geschlossen
                if (ticks - lastClick < CLICK_GAP || mc.gameMode == null) return;
                AbstractContainerMenu h = ((AbstractContainerScreen<?>) mc.screen).getMenu();
                // Lag der zuletzt angeklickte Stapel nach dem Klick noch unveraendert da: das Fenster ist voll.
                if (lastSlotId >= 0 && lastSlotId < h.slots.size()) {
                    ItemStack st = h.slots.get(lastSlotId).getItem();
                    if (!st.isEmpty() && st.getCount() == lastCount) { close(p); return; }
                }
                Inventory inv = p.getInventory();
                int keep = keepSlot(inv);
                Slot next = null;
                for (Slot s : h.slots) {
                    if (s.container != inv || !s.hasItem()) continue;
                    int i = s.getContainerSlot();
                    if (i < 0 || i >= inv.getNonEquipmentItems().size()) continue;
                    if (sellable(inv, i, keep)) { next = s; break; }
                }
                if (next == null) { close(p); return; }
                offered.add(next.getItem().getItem());
                lastSlotId = next.index;
                lastCount = next.getItem().getCount();
                mc.gameMode.handleContainerInput(h.containerId, next.index, 0, ContainerInput.QUICK_MOVE, p);
                lastClick = ticks;
                info = "Legt " + next.getItem().getHoverName().getString() + " in /sell";
            }
            case CLOSED -> {
                if (ticks < SETTLE) return;
                Map<Item, Integer> after = counts(p);
                int gone = 0;
                for (Item it : offered) {
                    int b = before.getOrDefault(it, 0), a = after.getOrDefault(it, 0);
                    if (a < b) gone += b - a;
                    else refused.add(it); // nahm der Server nicht
                }
                coconut.builder.BuilderCore.LOG.info("[Builder] /sell: {} Teile verkauft{}", gone,
                    refused.isEmpty() ? "" : ", nimmt nicht: " + refused.stream().map(i -> net.minecraft.network.chat.Component.translatable(i.getDescriptionId()).getString()).toList());
                info = gone > 0 ? "Per /sell verkauft (" + gone + " Teile)" : "/sell nahm nichts";
                nextAllowed = now + COOLDOWN;
                phase = Phase.IDLE;
            }
            default -> {}
        }
    }

    private void close(LocalPlayer p) {
        p.closeContainer(); // beim Schliessen verkauft der Server
        phase = Phase.CLOSED;
        ticks = 0;
    }

    /** Ein fremdes Behaelter-Fenster (nicht das eigene Inventar) - das Verkaufsfenster. */
    public static boolean isSellScreen(Screen s) {
        return s instanceof AbstractContainerScreen<?> && !(s instanceof InventoryScreen) && !(s instanceof CreativeModeInventoryScreen);
    }

    private boolean hasSellable(LocalPlayer p) {
        Inventory inv = p.getInventory();
        int keep = keepSlot(inv);
        for (int i = 0; i < inv.getNonEquipmentItems().size(); i++) if (sellable(inv, i, keep)) return true;
        return false;
    }

    /** Darf der Stapel in Inventarslot {@code i} verkauft werden? */
    private boolean sellable(Inventory inv, int i, int keepSlot) {
        ItemStack s = inv.getItem(i);
        if (s.isEmpty() || i == keepSlot || i == inv.getSelectedSlot()) return false;
        Item it = s.getItem();
        if (refused.contains(it) || KEEP.contains(it)) return false;
        if (s.isDamageableItem() || s.has(DataComponents.TOOL) || s.has(DataComponents.EQUIPPABLE)) return false;
        if (s.has(DataComponents.FOOD) || s.isEnchanted() || s.has(DataComponents.CUSTOM_NAME)) return false;
        return !(Block.byItem(it) instanceof ShulkerBoxBlock);
    }

    /** Der groesste Stapel Ueberbrueckungs-Material (wie beim Wegwerfen) bleibt. -1 = keiner. */
    private static int keepSlot(Inventory inv) {
        int keep = -1, best = 0;
        for (int i = 0; i < inv.getNonEquipmentItems().size(); i++) {
            ItemStack s = inv.getItem(i);
            if (MineTools.bridgeMaterial(s) && s.getCount() > best) { keep = i; best = s.getCount(); }
        }
        return keep;
    }

    private static Map<Item, Integer> counts(LocalPlayer p) {
        Map<Item, Integer> m = new HashMap<>();
        Inventory inv = p.getInventory();
        for (int i = 0; i < inv.getNonEquipmentItems().size(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty()) m.merge(s.getItem(), s.getCount(), Integer::sum);
        }
        return m;
    }
}

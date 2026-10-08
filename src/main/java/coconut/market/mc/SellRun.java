package coconut.market.mc;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Einmal per {@code /sell} verkaufen (HugoSMP): Befehl schicken, im Verkaufsfenster die Stapel aus dem eigenen
 * Inventar, die {@link Sellable} zulaesst, per Shift-Klick hineinlegen und das Fenster schliessen - beim Schliessen
 * verkauft der Server. Ein Klick je {@code clickDelay} Ticks, wie ein Spieler.
 *
 * <p>Was nach dem Schliessen noch im Inventar liegt, nahm der Server nicht ({@link #refused()}). Geht nach dem Befehl
 * kein Fenster auf, endet der Lauf mit {@link #noWindow()}. Befehl nur ohne offenes Menue (wie bei {@link KitRun}).
 */
public final class SellRun {
    /** Darf der Stapel auf Inventarplatz {@code slot} (0-35) verkauft werden? */
    public interface Sellable {
        boolean test(PlayerInventory inv, int slot);
    }

    private enum Phase { IDLE, MENU, MOVE, SETTLE }

    /** So lange darf das Verkaufsfenster nach dem Befehl brauchen. */
    private static final int MENU_TIMEOUT = 100;
    /** Nach dem Schliessen so lange warten, bis der Server das Inventar aktualisiert hat. */
    private static final int SETTLE_TICKS = 20;

    private Phase phase = Phase.IDLE;
    private Sellable sellable;
    private int clickDelay;
    private int timer;
    private boolean noWindow;
    private int sold;
    private Map<Item, Integer> before = Map.of();
    private final Set<Item> offered = new HashSet<>();
    private final Set<Item> refused = new HashSet<>();
    /** Zuletzt angeklickter Fensterplatz und wie viel darauf lag - liegt es danach unveraendert da, ist das Fenster voll. */
    private int lastSlotId = -1;
    private int lastCount;

    public boolean running() { return phase != Phase.IDLE; }
    /** Nach dem Befehl ging kein Verkaufsfenster auf (Server ohne /sell, Befehl gesperrt). */
    public boolean noWindow() { return noWindow; }
    /** So viele Teile sind beim letzten Lauf weggegangen. */
    public int sold() { return sold; }
    /** Sorten, die beim letzten Lauf hineingelegt wurden, aber wieder da sind - nimmt der Server nicht. */
    public Set<Item> refused() { return refused; }

    public void start(MinecraftClient mc, Sellable sellable, int clickDelay) {
        this.sellable = sellable;
        this.clickDelay = Math.max(1, clickDelay);
        noWindow = false;
        sold = 0;
        offered.clear();
        refused.clear();
        lastSlotId = -1;
        if (mc.player == null || mc.getNetworkHandler() == null || mc.currentScreen != null) return;
        before = counts(mc.player.getInventory());
        mc.getNetworkHandler().sendChatCommand("sell");
        phase = Phase.MENU;
        timer = MENU_TIMEOUT;
    }

    public void abort(MinecraftClient mc) {
        if (phase == Phase.MOVE && mc.player != null && isSellScreen(mc.currentScreen)) mc.player.closeHandledScreen();
        phase = Phase.IDLE;
    }

    public void tick(MinecraftClient mc) {
        if (phase == Phase.IDLE || mc.player == null || mc.interactionManager == null) return;
        switch (phase) {
            case MENU -> {
                if (isSellScreen(mc.currentScreen)) {
                    phase = Phase.MOVE;
                    timer = clickDelay;
                } else if (--timer <= 0) {
                    noWindow = true;
                    phase = Phase.IDLE;
                }
            }
            case MOVE -> {
                if (!isSellScreen(mc.currentScreen)) { settle(); return; } // vom Server geschlossen
                if (--timer > 0) return;
                timer = clickDelay;
                ScreenHandler h = ((HandledScreen<?>) mc.currentScreen).getScreenHandler();
                if (lastSlotId >= 0 && lastSlotId < h.slots.size()) {
                    ItemStack st = h.slots.get(lastSlotId).getStack();
                    if (!st.isEmpty() && st.getCount() == lastCount) { close(mc); return; } // Fenster voll
                }
                PlayerInventory inv = mc.player.getInventory();
                Slot next = null;
                for (Slot s : h.slots) {
                    if (s.inventory != inv || !s.hasStack()) continue;
                    int i = s.getIndex();
                    if (i >= 0 && i < 36 && sellable.test(inv, i)) { next = s; break; }
                }
                if (next == null) { close(mc); return; }
                offered.add(next.getStack().getItem());
                lastSlotId = next.id;
                lastCount = next.getStack().getCount();
                mc.interactionManager.clickSlot(h.syncId, next.id, 0, SlotActionType.QUICK_MOVE, mc.player);
            }
            case SETTLE -> {
                if (--timer > 0) return;
                Map<Item, Integer> after = counts(mc.player.getInventory());
                for (Item it : offered) {
                    int b = before.getOrDefault(it, 0), a = after.getOrDefault(it, 0);
                    if (a < b) sold += b - a;
                    else refused.add(it);
                }
                phase = Phase.IDLE;
            }
            default -> {}
        }
    }

    private void close(MinecraftClient mc) {
        mc.player.closeHandledScreen(); // beim Schliessen verkauft der Server
        settle();
    }

    private void settle() {
        phase = Phase.SETTLE;
        timer = SETTLE_TICKS;
    }

    /** Ein fremdes Behaelter-Fenster (nicht das eigene Inventar) - das Verkaufsfenster. */
    private static boolean isSellScreen(Screen s) {
        return s instanceof HandledScreen<?> && !(s instanceof InventoryScreen) && !(s instanceof CreativeInventoryScreen);
    }

    private static Map<Item, Integer> counts(PlayerInventory inv) {
        Map<Item, Integer> m = new HashMap<>();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty()) m.merge(s.getItem(), s.getCount(), Integer::sum);
        }
        return m;
    }
}

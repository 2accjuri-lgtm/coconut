package coconut.modules.macros;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.ItemListSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.player.SlotUtils;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Verkauft ueber das Menue von {@code /sell}: Befehl schicken, Inventar hineinraeumen,
 * Menue zumachen.
 *
 * <p>Los geht es erst, wenn das Inventar voll genug ist ({@code min-slots}) - so laeuft das
 * Modul im Hintergrund mit, ohne bei jedem einzelnen Item den Server anzufunken. Welche
 * Items hineinwandern, entscheidet der Modus: alles, nur die Liste, oder alles ausser der
 * Liste.
 *
 * <p>Geraeumt wird mit Shift-Klicks, einer pro Tick - dieselbe Bewegung, die ein Mensch im
 * Menue macht. ESC bricht jederzeit ab.
 */
public class SellMacro extends Module {
    private enum Mode { Alles, Nur_Liste, Ausser_Liste }

    private enum State { WAIT, OPENING, MOVING, CLOSING }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Was ins Menue gelegt wird.")
        .defaultValue(Mode.Nur_Liste)
        .build());

    private final Setting<List<Item>> items = sgGeneral.add(new ItemListSetting.Builder()
        .name("items")
        .description("Die Liste fuer den gewaehlten Modus.")
        .defaultValue(new ArrayList<>(0))
        .visible(() -> mode.get() != Mode.Alles)
        .build());

    private final Setting<Integer> minSlots = sgGeneral.add(new IntSetting.Builder()
        .name("min-slots")
        .description("Erst starten, wenn so viele Inventarplaetze belegt sind (36 = randvoll).")
        .defaultValue(30)
        .min(1)
        .max(36)
        .sliderRange(1, 36)
        .build());

    private final Setting<Boolean> keepHotbar = sgGeneral.add(new BoolSetting.Builder()
        .name("keep-hotbar")
        .description("Hotbar nicht anruehren.")
        .defaultValue(true)
        .build());

    private final Setting<String> command = sgAdvanced.add(new StringSetting.Builder()
        .name("command")
        .description("Befehl ohne Schraegstrich.")
        .defaultValue("sell")
        .build());

    private final Setting<Integer> openTimeout = sgAdvanced.add(new IntSetting.Builder()
        .name("open-timeout")
        .description("Ticks, die auf das Menue gewartet wird.")
        .defaultValue(60)
        .min(10)
        .max(200)
        .sliderRange(20, 120)
        .build());

    private final Setting<Integer> clickDelay = sgAdvanced.add(new IntSetting.Builder()
        .name("click-delay")
        .description("Ticks zwischen zwei Shift-Klicks.")
        .defaultValue(2)
        .min(0)
        .max(20)
        .sliderRange(0, 10)
        .build());

    private final Setting<Integer> cooldown = sgAdvanced.add(new IntSetting.Builder()
        .name("cooldown")
        .description("Ticks Pause nach einem Durchgang.")
        .defaultValue(100)
        .min(0)
        .sliderMax(400)
        .build());

    private final Setting<Boolean> chatInfo = sgAdvanced.add(new BoolSetting.Builder()
        .name("chat-info")
        .description("Jeden Durchgang melden.")
        .defaultValue(true)
        .build());

    private State state = State.WAIT;
    private int timer;
    private int moved;

    public SellMacro() {
        super(Categories.Macros, "sell-macro", "Raeumt das Inventar ueber das /sell-Menue leer.");
    }

    @Override
    public void onActivate() {
        state = State.WAIT;
        timer = 0;
        moved = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        if (timer > 0) {
            timer--;
            return;
        }

        switch (state) {
            case WAIT -> waitForFullInventory();
            case OPENING -> waitForScreen();
            case MOVING -> moveOne();
            case CLOSING -> finish();
        }
    }

    private void waitForFullInventory() {
        if (mc.currentScreen != null) return;
        if (usedSlots() < minSlots.get()) return;

        mc.getNetworkHandler().sendChatCommand(command.get());
        state = State.OPENING;
        timer = openTimeout.get();
        moved = 0;
    }

    /** Das Menue kommt vom Server - bis dahin laeuft der Zeitgeber ab. */
    private void waitForScreen() {
        if (mc.currentScreen instanceof HandledScreen<?>) {
            state = State.MOVING;
            timer = clickDelay.get();
            return;
        }

        // openTimeout ist abgelaufen, sonst waeren wir nicht hier
        if (chatInfo.get()) warning("Kein Menue nach /%s - warte auf den naechsten Versuch.", command.get());
        state = State.WAIT;
        timer = cooldown.get();
    }

    private void moveOne() {
        if (!(mc.currentScreen instanceof HandledScreen<?> screen)) {
            state = State.WAIT;
            timer = cooldown.get();
            return;
        }

        int slot = nextSlot(screen);
        if (slot == -1) {
            state = State.CLOSING;
            return;
        }

        mc.interactionManager.clickSlot(screen.getScreenHandler().syncId, slot, 0, SlotActionType.QUICK_MOVE, mc.player);
        moved++;
        timer = clickDelay.get();
    }

    private void finish() {
        mc.player.closeHandledScreen();
        if (chatInfo.get()) info("%d Stapel ins Menue gelegt.", moved);

        state = State.WAIT;
        timer = cooldown.get();
    }

    /**
     * Erster passender Spielerslot im offenen Menue. Die Spielerslots stehen immer am Ende
     * der Slotliste - die letzten neun sind die Hotbar.
     */
    private int nextSlot(HandledScreen<?> screen) {
        List<net.minecraft.screen.slot.Slot> slots = screen.getScreenHandler().slots;
        int total = slots.size();
        int playerStart = total - 36;
        if (playerStart < 0) return -1;

        int end = keepHotbar.get() ? total - 9 : total;

        for (int i = playerStart; i < end; i++) {
            net.minecraft.screen.slot.Slot slot = slots.get(i);
            if (!slot.inventory.equals(mc.player.getInventory())) continue;

            ItemStack stack = slot.getStack();
            if (stack.isEmpty() || !wanted(stack)) continue;

            return i;
        }

        return -1;
    }

    private boolean wanted(ItemStack stack) {
        return switch (mode.get()) {
            case Alles -> true;
            case Nur_Liste -> items.get().contains(stack.getItem());
            case Ausser_Liste -> !items.get().contains(stack.getItem());
        };
    }

    private int usedSlots() {
        int used = 0;

        for (int i = 0; i <= SlotUtils.MAIN_END; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && wanted(stack)) used++;
        }

        return used;
    }

    @Override
    public String getInfoString() {
        return switch (state) {
            case WAIT -> null;
            case OPENING -> "oeffnet";
            case MOVING -> moved + " gelegt";
            case CLOSING -> "schliesst";
        };
    }
}

package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;

/**
 * Pearl Catch: auf Tastendruck eine Enderperle werfen und kurz danach eine Windkugel
 * hinterher - der Rueckstoss schleudert einen der eigenen Perle nach.
 *
 * <p>Nachgebaut nach dem Modul aus {@code silk-id-1.0.0.jar}, mit zwei Unterschieden. Dort
 * wurde die Benutzen-Taste gedrueckt ({@code doItemUse}); schaut man dabei auf eine Truhe,
 * eine Tuer oder einen Hebel, wird die benutzt statt geworfen. Hier geht der Wurf direkt
 * raus ({@code interactItem}), egal wohin man schaut. Und dort wurde der Ausgangs-Slot beim
 * zweiten Wechsel ueberschrieben - war die Wechsel-Pause laenger als die Windkugel-Pause,
 * landete man am Ende auf der Perle. Hier wird der Slot vor dem ersten Wurf gemerkt.
 *
 * <p>Geworfen wird in die Richtung, in die man schaut. Zwischen Perle und Windkugel bleibt
 * die Perle in der Hand; zurueckgewechselt wird einmal, nach der Windkugel.
 */
public class PearlCatch extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> catchKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("catch-key")
        .description("Taste: Perle werfen, dann die Windkugel hinterher.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Integer> windDelay = sgGeneral.add(new IntSetting.Builder()
        .name("wind-delay")
        .description("Ticks zwischen Perle und Windkugel (1 Tick = 50 ms). 0 = beide im selben Tick.")
        .defaultValue(4)
        .range(0, 40)
        .sliderRange(0, 10)
        .build());

    private final Setting<Integer> switchDelay = sgGeneral.add(new IntSetting.Builder()
        .name("switch-delay")
        .description("Ticks nach der Windkugel, bis zurueck auf den alten Slot gewechselt wird.")
        .defaultValue(1)
        .range(0, 10)
        .sliderRange(0, 5)
        .build());

    /** Slot vor dem Wurf, -1 = nichts zurueckzustellen. */
    private int originalSlot = -1;

    /** Ticks bis zur Windkugel, -1 = keine geplant. */
    private int windIn = -1;

    /** Ticks bis zum Zurueckwechseln, -1 = keins geplant. */
    private int backIn = -1;

    public PearlCatch() {
        super(Categories.Combat, "pearl-catch", "Wirft eine Perle und gleich danach eine Windkugel hinterher.", "pearl", "perle", "wind");
    }

    @Override
    public void onDeactivate() {
        restore();
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press && mc.currentScreen == null && catchKey.get().matches(event.input)) start();
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action == KeyAction.Press && mc.currentScreen == null && catchKey.get().matches(event.input)) start();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            originalSlot = -1;
            windIn = backIn = -1;
            return;
        }

        // Menue offen: nichts mehr werfen, aber den Slot zurueckstellen
        if (mc.currentScreen != null) {
            if (windIn >= 0 || backIn >= 0) restore();
            return;
        }

        if (windIn > 0 && --windIn == 0) throwWind();
        if (backIn > 0 && --backIn == 0) restore();
    }

    /** Perle werfen und die Windkugel einplanen. */
    private void start() {
        if (mc.player == null || mc.interactionManager == null) return;
        if (windIn >= 0) return;   // der letzte Catch laeuft noch

        FindItemResult pearl = InvUtils.findInHotbar(Items.ENDER_PEARL);
        if (!pearl.found()) {
            warning("Keine Enderperle in der Hotbar.");
            return;
        }
        if (coolingDown(Items.ENDER_PEARL)) return;

        if (!InvUtils.findInHotbar(Items.WIND_CHARGE).found()) {
            warning("Keine Windkugel in der Hotbar.");
            return;
        }

        // Nur beim ersten Wechsel merken - laeuft das Zurueckwechseln noch, ist der Slot schon bekannt
        if (originalSlot == -1) originalSlot = mc.player.getInventory().getSelectedSlot();
        backIn = -1;

        use(pearl.slot());

        windIn = windDelay.get();
        if (windIn == 0) throwWind();
    }

    private void throwWind() {
        windIn = -1;

        FindItemResult wind = InvUtils.findInHotbar(Items.WIND_CHARGE);
        if (wind.found() && !coolingDown(Items.WIND_CHARGE)) use(wind.slot());

        backIn = switchDelay.get();
        if (backIn == 0) restore();
    }

    /** Slot waehlen und werfen - der Slotwechsel geht im selben Paket-Tick vor dem Wurf raus. */
    private void use(int slot) {
        InvUtils.swap(slot, false);
        if (mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND).isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
    }

    private boolean coolingDown(Item item) {
        return mc.player.getItemCooldownManager().isCoolingDown(item.getDefaultStack());
    }

    private void restore() {
        if (originalSlot != -1 && mc.player != null) InvUtils.swap(originalSlot, false);

        originalSlot = -1;
        windIn = backIn = -1;
    }

    @Override
    public String getInfoString() {
        return windIn >= 0 ? "wirft" : null;
    }
}

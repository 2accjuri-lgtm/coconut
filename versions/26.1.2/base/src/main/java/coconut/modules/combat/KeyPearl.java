package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;

/**
 * Wirft auf Tastendruck eine Enderperle in Blickrichtung.
 *
 * <p>Liegt eine Perle in der Nebenhand, geht der Wurf von dort raus - ohne Slotwechsel.
 * Sonst wird kurz auf die Perle in der Hotbar gewechselt und danach zurueck.
 *
 * <p>Geworfen wird direkt ({@code interactItem}), nicht ueber die Benutzen-Taste: schaut man
 * dabei auf eine Truhe, eine Tuer oder einen Hebel, wird trotzdem geworfen statt benutzt.
 */
public class KeyPearl extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> pearlKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("pearl-key")
        .description("Taste: eine Enderperle werfen.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Boolean> switchBack = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-back")
        .description("Nach dem Wurf zurueck auf den Slot von vorher.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> switchDelay = sgGeneral.add(new IntSetting.Builder()
        .name("switch-delay")
        .description("Ticks nach dem Wurf, bis zurueckgewechselt wird (1 Tick = 50 ms). 0 = sofort im selben Tick.")
        .defaultValue(1)
        .range(0, 10)
        .sliderRange(0, 5)
        .visible(switchBack::get)
        .build());

    /** Slot vor dem Wurf, -1 = nichts zurueckzustellen. */
    private int originalSlot = -1;

    /** Der Perlen-Slot, den das Modul gewaehlt hat. */
    private int pearlSlot = -1;

    /** Ticks bis zum Zurueckwechseln, -1 = keins geplant. */
    private int backIn = -1;

    public KeyPearl() {
        super(Categories.Combat, "key-pearl", "Wirft per Taste eine Enderperle.", "pearl", "perle");
    }

    @Override
    public void onDeactivate() {
        restore();
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press && mc.screen == null && pearlKey.get().matches(event.input)) throwPearl();
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action == KeyAction.Press && mc.screen == null && pearlKey.get().matches(event.input)) throwPearl();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null) {
            originalSlot = pearlSlot = backIn = -1;
            return;
        }
        if (backIn > 0 && --backIn == 0) restore();
    }

    private void throwPearl() {
        if (mc.player == null || mc.gameMode == null) return;
        if (mc.player.getCooldowns().isOnCooldown(Items.ENDER_PEARL.getDefaultInstance())) return;

        // Nebenhand: kein Wechsel noetig
        if (mc.player.getOffhandItem().is(Items.ENDER_PEARL)) {
            use(InteractionHand.OFF_HAND);
            return;
        }

        FindItemResult pearl = InvUtils.findInHotbar(Items.ENDER_PEARL);
        if (!pearl.found()) {
            warning("Keine Enderperle in der Hotbar.");
            return;
        }

        // Nur beim ersten Wechsel merken - laeuft das Zurueckwechseln noch, ist der Slot schon bekannt
        if (originalSlot == -1) originalSlot = mc.player.getInventory().getSelectedSlot();
        InvUtils.swap(pearl.slot(), false);
        pearlSlot = pearl.slot();
        use(InteractionHand.MAIN_HAND);

        if (!switchBack.get()) {
            originalSlot = pearlSlot = backIn = -1;
            return;
        }
        backIn = switchDelay.get();
        if (backIn == 0) restore();
    }

    private void use(InteractionHand hand) {
        if (mc.gameMode.useItem(mc.player, hand).consumesAction()) mc.player.swing(hand);
    }

    /** Zurueck - aber nur, wenn noch der Perlen-Slot gewaehlt ist; hat man selbst umgeschaltet, bleibt das. */
    private void restore() {
        if (originalSlot != -1 && mc.player != null && mc.player.getInventory().getSelectedSlot() == pearlSlot) {
            InvUtils.swap(originalSlot, false);
        }
        originalSlot = pearlSlot = backIn = -1;
    }
}

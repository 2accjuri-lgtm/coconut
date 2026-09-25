package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.entity.SendMovementPacketsEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;

/**
 * Portiert aus dem Hugon-Payload ({@code hugon.p.zt}, Kategorie UTILITY).
 *
 * <p>Wirft Erfahrungsflaschen mit der eingestellten Rate, solange die
 * Benutzen-Taste gehalten wird. Der Slot wird nur fuer den Wurf getauscht und
 * sofort wieder zurueckgesetzt, ohne Paket - genau wie im Original.
 */
public class FastXp extends Module {
    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();

    private final Setting<Integer> cps = sgGeneral.add(new IntSetting.Builder()
        .name("cps")
        .description("Wuerfe pro Sekunde. Ueber 20 fliegen mehrere Flaschen pro Tick.")
        .defaultValue(10)
        .range(1, 60)
        .sliderRange(1, 40)
        .build());

    /** Angesparte Wuerfe - bei 30 cps kommen abwechselnd ein und zwei pro Tick. */
    private double owed;

    public FastXp() {
        super(Categories.Player, "fast-xp", "Wirft Erfahrungsflaschen mit fester Rate.");
    }

    @Override
    public void onActivate() {
        owed = 0;
    }

    @EventHandler
    private void onPreMovement(SendMovementPacketsEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (mc.currentScreen != null || !mc.isWindowFocused()) return;
        if (!mc.options.useKey.isPressed()) {
            owed = 0;
            return;
        }

        int slot = findXpSlot();
        if (slot < 0) return;

        // Ein Bewegungspaket pro Tick, also 20 pro Sekunde - mehr cps heisst mehrere Wuerfe je Tick
        owed = Math.min(owed + cps.get() / 20.0, 4.0);
        int throwsNow = (int) owed;
        if (throwsNow == 0) return;
        owed -= throwsNow;

        int previous = mc.player.getInventory().getSelectedSlot();
        mc.player.getInventory().setSelectedSlot(slot);
        for (int i = 0; i < throwsNow; i++) {
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            mc.player.swingHand(Hand.MAIN_HAND);
        }
        mc.player.getInventory().setSelectedSlot(previous);
    }

    private int findXpSlot() {
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isOf(Items.EXPERIENCE_BOTTLE)) return i;
        }
        return -1;
    }
}

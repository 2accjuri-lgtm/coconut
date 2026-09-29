package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.util.player.InvUtils;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.component.type.PiercingWeaponComponent;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;

/**
 * Spear Swap: auf Tastendruck zum Speer in der Hotbar wechseln und sofort zustechen - mit
 * Ausfallschritt (Lunge) ist das ein Dash nach vorn, ohne den Speer vorher aufzuladen.
 *
 * <p>Warum das ohne Aufladen geht (aus dem Spielcode, 1.21.11): der Server laesst den Stich nur
 * zu, wenn der Angriff aufgeladen ist ({@code isBelowMinimumAttackCharge(stack, 5)} bei
 * {@code PlayerActionC2SPacket.Action.STAB}). Die Aufladung wird beim Item-Wechsel aber erst im
 * naechsten Spieler-Tick zurueckgesetzt ({@code PlayerEntity.tick -> resetTicksSince}). Kommen
 * Slotwechsel und Stich im selben Tick an, zaehlt noch die Aufladung des vorherigen Items.
 * Darum geht beides direkt beim Tastendruck raus, ohne auf den naechsten Tick zu warten -
 * {@code attackWithPiercingWeapon} schickt den Slotwechsel selbst unmittelbar vor dem Stich.
 *
 * <p>Den Dash macht die Verzauberung Ausfallschritt (nicht auf einem Reittier, nicht mit
 * Elytren im Flug, nicht im Wasser - so steht es in {@code lunge.json}). Ohne sie ist es nur ein Stich.
 */
public class SpearSwap extends Module {
    /** Ticks nach dem Stich, bis zurueckgewechselt wird. */
    private static final int SWITCH_BACK_DELAY = 1;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> spearKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("spear-key")
        .description("Taste: zum Speer wechseln und zustechen - mit Ausfallschritt ein Dash, ohne Aufladen.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Boolean> switchBack = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-back")
        .description("Nach dem Stich zurueck auf den Slot von vorher.")
        .defaultValue(true)
        .build());

    /** Slot vor dem Wechsel, -1 = nichts zurueckzustellen. */
    private int originalSlot = -1;

    /** Der Speer-Slot, den das Modul gewaehlt hat. */
    private int spearSlot = -1;

    /** Ticks bis zum Zurueckwechseln, -1 = keins geplant. */
    private int backIn = -1;

    public SpearSwap() {
        super(Categories.Combat, "spear-swap", "Wechselt per Taste zum Speer und sticht sofort - Dash ohne Aufladen.", "spear", "speer", "lunge");
    }

    @Override
    public void onDeactivate() {
        restore();
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press && mc.currentScreen == null && spearKey.get().matches(event.input)) stab();
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action == KeyAction.Press && mc.currentScreen == null && spearKey.get().matches(event.input)) stab();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null) {
            originalSlot = spearSlot = backIn = -1;
            return;
        }
        if (backIn > 0 && --backIn == 0) restore();
    }

    private void stab() {
        if (mc.player == null || mc.interactionManager == null || mc.player.isSpectator()) return;

        int slot = bestSpear();
        if (slot == -1) {
            warning("Kein Speer in der Hotbar.");
            return;
        }

        ItemStack spear = mc.player.getInventory().getStack(slot);
        PiercingWeaponComponent piercing = spear.get(DataComponentTypes.PIERCING_WEAPON);
        if (piercing == null) return;

        // Nur beim ersten Wechsel merken - laeuft das Zurueckwechseln noch, ist der alte Slot schon bekannt
        int current = mc.player.getInventory().getSelectedSlot();
        if (originalSlot == -1 && current != slot) originalSlot = current;

        // Slotwechsel und Stich im selben Augenblick: beide Pakete landen im selben Server-Tick
        InvUtils.swap(slot, false);
        spearSlot = slot;
        mc.interactionManager.attackWithPiercingWeapon(piercing);
        mc.player.swingHand(Hand.MAIN_HAND);

        if (lungeLevel(spear) == 0) info("Speer ohne Ausfallschritt - nur ein Stich, kein Dash.");

        if (!switchBack.get() || originalSlot == -1) {
            originalSlot = spearSlot = backIn = -1;
            return;
        }
        backIn = SWITCH_BACK_DELAY;
    }

    /** Der Speer in der Hotbar mit dem staerksten Ausfallschritt; sonst der erste Speer; -1 = keiner. */
    private int bestSpear() {
        int best = -1;
        int bestLevel = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty() || !stack.contains(DataComponentTypes.PIERCING_WEAPON)) continue;
            int level = lungeLevel(stack);
            if (level > bestLevel) {
                best = i;
                bestLevel = level;
            }
        }
        return best;
    }

    private static int lungeLevel(ItemStack stack) {
        ItemEnchantmentsComponent enchants = stack.getEnchantments();
        for (var entry : enchants.getEnchantmentEntries()) {
            if (entry.getKey().getIdAsString().equals("minecraft:lunge")) return entry.getIntValue();
        }
        return 0;
    }

    /** Zurueck - aber nur, wenn noch der Speer-Slot gewaehlt ist; hat man selbst umgeschaltet, bleibt das. */
    private void restore() {
        if (originalSlot != -1 && mc.player != null && mc.player.getInventory().getSelectedSlot() == spearSlot) {
            InvUtils.swap(originalSlot, false);
        }
        originalSlot = spearSlot = backIn = -1;
    }
}

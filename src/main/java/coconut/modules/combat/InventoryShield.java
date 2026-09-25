package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.mixin.ClientPlayerEntityAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import coconut.util.player.InvUtils;
import coconut.util.player.SlotUtils;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Blocken mit einem Schild, das im Inventar liegt statt in der Hotbar.
 *
 * <p>Solange die Taste gedrueckt ist, tauscht das Modul das Schild auf den eingestellten
 * Hotbarplatz, waehlt ihn und haelt die Benutzen-Taste - man blockt. Beim Loslassen geht
 * alles zurueck: das Schild ins Inventar, das alte Item auf seinen Platz, die vorher
 * gewaehlte Hand. Das Schild belegt so keinen festen Hotbarplatz.
 *
 * <p>Getauscht wird mit einem einzigen Klick (Taste 1-9 ueber dem Inventarplatz), und
 * derselbe Klick tauscht beim Loslassen auch wieder zurueck.
 *
 * <p>Im Laufen blockte es nicht: Anti-Cheats wie Grim verwerfen Inventarklicks, bei denen
 * man sprintet oder sich bei "offenem" Inventar bewegt - ein echter Spieler kann das nicht.
 * Dann kam das Schild beim Server nie in die Hand. Darum laeuft der Tausch jetzt so ab wie
 * bei einem Menschen: erst Sprint aus, dann klicken, dann das Inventar wieder schliessen -
 * alles noch vor dem Bewegungspaket dieses Ticks, sodass zwischen Klick und Schliessen
 * keine Bewegung liegt.
 */
public class InventoryShield extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> key = sgGeneral.add(new KeybindSetting.Builder()
        .name("key")
        .description("Solange diese Taste gedrueckt ist, wird geblockt.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Integer> slot = sgGeneral.add(new IntSetting.Builder()
        .name("slot")
        .description("Auf diesen Hotbarplatz kommt das Schild, solange geblockt wird.")
        .defaultValue(9)
        .min(1)
        .max(9)
        .sliderRange(1, 9)
        .build());

    private boolean holding;

    /** Inventarplatz, aus dem das Schild geholt wurde; -1, wenn es schon in der Hotbar lag. */
    private int fromSlot = -1;

    private int previousSlot = -1;

    /** Der Hotbarplatz, auf den das Schild getauscht wurde. */
    private int usedSlot = -1;

    public InventoryShield() {
        super(Categories.Combat, "inventory-shield", "Blockt per Taste mit einem Schild aus dem Inventar.", "shield", "schild");
    }

    @Override
    public void onDeactivate() {
        if (holding) release();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.interactionManager == null) return;

        // Im Menue wird nur das Blocken beendet - zurueckgetauscht wird erst danach, denn
        // geklickt werden kann nur im eigenen Inventar
        if (mc.currentScreen != null) {
            if (holding) stopBlocking();
            return;
        }

        boolean pressed = key.get().isSet() && key.get().isPressed();

        if (pressed && !holding) raise();
        else if (!pressed && holding) release();

        // Die Benutzen-Taste jeden Tick festhalten - ein eigener Rechtsklick dazwischen
        // wuerde sie sonst loslassen
        if (holding) mc.options.useKey.setPressed(true);
    }

    private void raise() {
        int target = slot.get() - 1;
        int hotbar = findShield(SlotUtils.HOTBAR_START, SlotUtils.HOTBAR_END);

        if (hotbar != -1) {
            fromSlot = -1;
            target = hotbar;
        } else {
            int stored = findShield(SlotUtils.MAIN_START, SlotUtils.MAIN_END);
            if (stored == -1) return;   // kein Schild da - nichts tun, bis die Taste neu gedrueckt wird

            swap(stored, target);
            fromSlot = stored;
        }

        usedSlot = target;

        previousSlot = mc.player.getInventory().getSelectedSlot();
        InvUtils.swap(target, false);
        holding = true;
    }

    private void stopBlocking() {
        mc.options.useKey.setPressed(false);
        if (mc.player != null && mc.interactionManager != null && mc.player.isUsingItem()) {
            mc.interactionManager.stopUsingItem(mc.player);
        }
    }

    private void release() {
        holding = false;
        stopBlocking();
        if (mc.player == null || mc.interactionManager == null) return;

        if (previousSlot != -1) InvUtils.swap(previousSlot, false);

        // Derselbe Tausch noch einmal: Schild zurueck ins Inventar, altes Item auf seinen Platz.
        // Liegt das Schild nicht mehr dort (zerbrochen, umgeraeumt), bleibt alles, wie es ist.
        if (fromSlot != -1 && mc.player.getInventory().getStack(usedSlot).isOf(Items.SHIELD)) swap(fromSlot, usedSlot);

        fromSlot = -1;
        previousSlot = -1;
    }

    /** Inventarplatz mit Hotbarplatz tauschen - so, wie es ein Mensch mit offenem Inventar taete. */
    private void swap(int inventorySlot, int hotbarSlot) {
        if (mc.player.isSprinting()) {
            mc.player.setSprinting(false);
            ((ClientPlayerEntityAccessor) mc.player).coconut$sendSprintingPacket();
        }

        int syncId = mc.player.playerScreenHandler.syncId;
        mc.interactionManager.clickSlot(syncId, SlotUtils.indexToId(inventorySlot), hotbarSlot, SlotActionType.SWAP, mc.player);
        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(syncId));
    }

    private int findShield(int start, int end) {
        for (int i = start; i <= end; i++) {
            if (mc.player.getInventory().getStack(i).isOf(Items.SHIELD)) return i;
        }
        return -1;
    }

    @Override
    public String getInfoString() {
        return holding ? "blockt" : null;
    }
}

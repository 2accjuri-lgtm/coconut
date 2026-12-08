package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.modules.macros.AncientFarmer;
import coconut.modules.macros.Farmer;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.player.InvUtils;
import coconut.util.player.SlotUtils;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Haelt ein Totem in der Nebenhand - und sorgt dafuer, dass auch nach einem Pop sofort
 * wieder eines greifbar ist.
 *
 * <p>Drei Wege, die sich ergaenzen:
 * <ul>
 *   <li>Nebenhand nachlegen - entweder sofort oder erst, wenn du dein Inventar
 *       oeffnest ({@code when})</li>
 *   <li>einen festen Hotbarslot mit Totems vorhalten</li>
 *   <li>nach einem Pop sofort auf diesen Slot wechseln, weil ein Totem auch in der
 *       Haupthand wirkt und der Slotwechsel ohne Inventarklick auskommt</li>
 * </ul>
 *
 * <p>Geklickt wird nur im eigenen Inventar - bei offener Kiste stimmen die Slotnummern
 * nicht, das Totem waere sonst weg.
 */
public class AutoTotem extends Module {
    private static final int TOTEM_POP_STATUS = 35;

    /**
     * So lange ruht das Inventar nach einem Klick mindestens.
     *
     * <p>Was ein Klick bewirkt hat, bestaetigt der Server erst ein, zwei Ticks spaeter. Wer
     * vorher wieder klickt, sieht noch den alten Stand, klickt ein zweites Mal - und tauscht
     * das Totem womoeglich gleich wieder heraus. Genau das sah aus wie wildes Hin- und
     * Herspringen zwischen den Slots.
     */
    private static final int SETTLE_TICKS = 3;

    /**
     * So lange wird nach einem Pop weiter versucht zu wechseln, falls gerade kein Totem in
     * der Hotbar liegt - etwa weil der feste Platz erst noch nachgefuellt wird.
     */
    private static final int POP_RETRY_TICKS = 20;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<Boolean> always = sgGeneral.add(new BoolSetting.Builder()
        .name("always")
        .description("Totem dauerhaft in der Nebenhand halten.")
        .defaultValue(true)
        .build());

    private final Setting<Double> health = sgGeneral.add(new DoubleSetting.Builder()
        .name("health")
        .description("Erst unter dieser Herzzahl nachlegen.")
        .defaultValue(12.0)
        .min(1.0)
        .max(20.0)
        .sliderRange(1.0, 20.0)
        .visible(() -> !always.get())
        .build());

    private final Setting<When> when = sgGeneral.add(new EnumSetting.Builder<When>()
        .name("when")
        .description("Sofort nachlegen oder erst, wenn du dein Inventar oeffnest.")
        .defaultValue(When.Inventar)
        .build());

    private final Setting<Integer> hotbarSlot = sgGeneral.add(new IntSetting.Builder()
        .name("hotbar-slot")
        .description("Dieser Hotbarplatz wird mit Totems gefuellt gehalten. 0 = aus.")
        .defaultValue(0)
        .min(0)
        .max(9)
        .sliderRange(0, 9)
        .build());

    private final Setting<Boolean> switchOnPop = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-on-pop")
        .description("Nach einem Pop sofort auf ein Totem in der Hotbar wechseln.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> delay = sgAdvanced.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks Ruhe nach jedem Klick im Inventar. Unter 3 kann es flackern, weil der Server noch nicht geantwortet hat.")
        .defaultValue(3)
        .min(0)
        .max(20)
        .sliderRange(0, 10)
        .build());

    private final Setting<Boolean> chatInfo = sgAdvanced.add(new BoolSetting.Builder()
        .name("chat-info")
        .description("Melden, wenn kein Totem mehr da ist.")
        .defaultValue(false)
        .build());

    private int ticks;
    private boolean warned;

    /** Ticks, in denen nach einem Pop noch ein Wechsel aussteht; 0 = keiner. */
    private int pendingSwitch;

    /**
     * Hotbarplatz, dessen Totem der letzte Pop verbraucht hat - bis der Server das
     * bestaetigt, zeigt der Client dort noch ein Totem. -1 = keiner.
     */
    private int consumedSlot = -1;

    public AutoTotem() {
        super(Categories.Combat, "auto-totem", "Haelt ein Totem in der Nebenhand.");
    }

    @Override
    public void onActivate() {
        ticks = 0;
        warned = false;
        pendingSwitch = 0;
        consumedSlot = -1;
    }

    /** Der Server meldet den Pop als Entity-Status 35. */
    @EventHandler
    private void onPacket(PacketEvent.Receive event) {
        if (!switchOnPop.get() || !(event.packet instanceof EntityStatusS2CPacket packet)) return;
        if (packet.getStatus() != TOTEM_POP_STATUS || mc.world == null) return;
        if (packet.getEntity(mc.world) != mc.player) return;

        // Wir sind auf dem Netzwerk-Thread, vor dem Paket selbst. mc.execute reiht den
        // Wechsel noch vor dem Status und vor dem Slot-Update des Servers ein: die Hand sieht
        // dann noch so aus wie im Moment des Pops, und gewechselt wird im selben Frame statt
        // erst im naechsten Tick.
        mc.execute(this::onPop);
    }

    /**
     * Der Server nimmt das Totem aus der Haupthand, wenn dort eines liegt, sonst aus der
     * Nebenhand ({@code Hand.values()}: MAIN_HAND vor OFF_HAND). Lag es in der Haupthand,
     * ist genau dieser Platz jetzt leer - auch wenn der Client dort noch ein Totem zeigt.
     */
    private void onPop() {
        if (!isActive() || mc.player == null) return;

        consumedSlot = mc.player.getMainHandStack().isOf(Items.TOTEM_OF_UNDYING)
            ? mc.player.getInventory().getSelectedSlot()
            : -1;

        pendingSwitch = POP_RETRY_TICKS;
        if (switchToTotem()) pendingSwitch = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null) return;

        // Hat der Server den leeren Platz bestaetigt, darf dort wieder ein Totem hin
        if (consumedSlot != -1 && !mc.player.getInventory().getStack(consumedSlot).isOf(Items.TOTEM_OF_UNDYING)) {
            consumedSlot = -1;
        }

        if (pendingSwitch > 0) {
            if (switchToTotem()) {
                pendingSwitch = 0;
            } else if (--pendingSwitch == 0 && chatInfo.get()) {
                warning("Totem gepoppt - keins mehr in der Hotbar.");
            }
        }

        Farmer farmer = Farmer.activeFarmer();
        boolean ancientFarming = farmer instanceof AncientFarmer;
        if (!canClick(ancientFarming)) return;

        // Auto Miner/Farmer reparieren gerade mit dem Werkzeug in der Nebenhand - nicht dazwischenfunken
        coconut.modules.macros.AutoMiner miner = coconut.module.Modules.get(coconut.modules.macros.AutoMiner.class);
        if (miner != null && miner.holdsOffhand()) return;
        if (farmer != null && farmer.holdsOffhand()) return;

        // Nach einem Klick erst die Antwort des Servers abwarten
        if (++ticks < Math.max(SETTLE_TICKS, delay.get())) return;

        // Eine Aktion pro Durchgang - die Nebenhand zuerst, sie rettet das Leben
        if (fillOffhand(ancientFarming) || fillHotbarSlot()) ticks = 0;
    }

    /**
     * Geklickt wird nur im eigenen Inventar - bei fremden Kisten stimmen die Slotnummern
     * nicht. Im Modus {@code Inventar} passiert ausserdem gar nichts, solange es zu ist.
     */
    private boolean canClick(boolean ancientFarming) {
        if (mc.currentScreen instanceof InventoryScreen) return true;

        return mc.currentScreen == null && (ancientFarming || when.get() == When.Immer);
    }

    /** @return ob geklickt wurde */
    private boolean fillOffhand(boolean ancientFarming) {
        if (mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING)) {
            warned = false;
            return false;
        }

        if (!ancientFarming && !always.get() && mc.player.getHealth() + mc.player.getAbsorptionAmount() > health.get()) return false;

        // Nie aus dem Slot, der gerade in der Hand liegt - sonst wechselt unter der Hand das Item
        int held = mc.player.getInventory().getSelectedSlot();
        int slot = findTotem(reservedSlot(), held, true);
        if (slot == -1) slot = findTotem(-1, held, true);   // notfalls auch aus dem festen Platz
        if (slot == -1 && ancientFarming && isTotemSource(held, -1, -1)) slot = held;

        if (slot == -1) {
            if (chatInfo.get() && !warned) {
                warned = true;
                warning("Kein Totem im Inventar.");
            }
            return false;
        }

        warned = false;
        // SWAP mit der Nebenhand: ein Klick statt aufnehmen und ablegen
        mc.interactionManager.clickSlot(
            mc.player.currentScreenHandler.syncId, SlotUtils.indexToId(slot), 40, SlotActionType.SWAP, mc.player);
        return true;
    }

    /** Haelt den reservierten Hotbarplatz voll. @return ob geklickt wurde */
    private boolean fillHotbarSlot() {
        int slot = reservedSlot();
        if (slot == -1) return false;

        ItemStack stack = mc.player.getInventory().getStack(slot);
        if (!stack.isEmpty() && !stack.isOf(Items.TOTEM_OF_UNDYING)) return false;   // da liegt etwas anderes
        if (stack.getCount() >= stack.getMaxCount() && stack.isOf(Items.TOTEM_OF_UNDYING)) return false;

        // Nachschub nur aus dem Hauptinventar - aus der Hotbar geholt, fehlte er dort
        int source = findTotem(slot, mc.player.getInventory().getSelectedSlot(), true);
        if (source == -1 || source <= SlotUtils.HOTBAR_END) return false;

        InvUtils.move().from(source).toHotbar(slot);
        return true;
    }

    /**
     * Nach dem Pop zaehlt jeder Tick: Slotwechsel geht ohne Inventarklick. Der gerade
     * verbrauchte Platz zaehlt nicht, auch wenn der Client dort noch ein Totem zeigt.
     *
     * @return ob jetzt ein echtes Totem in der Haupthand liegt
     */
    private boolean switchToTotem() {
        int held = mc.player.getInventory().getSelectedSlot();
        if (held != consumedSlot && mc.player.getMainHandStack().isOf(Items.TOTEM_OF_UNDYING)) return true;

        int slot = reservedSlot();
        if (slot == -1 || slot == consumedSlot || !mc.player.getInventory().getStack(slot).isOf(Items.TOTEM_OF_UNDYING)) {
            slot = -1;
            for (int i = SlotUtils.HOTBAR_START; i <= SlotUtils.HOTBAR_END; i++) {
                if (i != consumedSlot && mc.player.getInventory().getStack(i).isOf(Items.TOTEM_OF_UNDYING)) {
                    slot = i;
                    break;
                }
            }
        }

        if (slot == -1) return false;

        InvUtils.swap(slot, false);
        if (chatInfo.get()) info("Totem gepoppt - auf Platz %d gewechselt.", slot + 1);
        return true;
    }

    /** Der reservierte Hotbarplatz als Inventarindex, -1 wenn keiner eingestellt ist. */
    private int reservedSlot() {
        return hotbarSlot.get() == 0 ? -1 : hotbarSlot.get() - 1;
    }

    /**
     * Index eines Totems im Inventar, {@code skip} wird ausgelassen - ebenso der Platz, den
     * der letzte Pop geleert hat. Mit {@code preferMain} kommt das Hauptinventar zuerst
     * dran, damit die Hotbar heil bleibt.
     */
    private int findTotem(int skip, int skipToo, boolean preferMain) {
        if (preferMain) {
            for (int i = SlotUtils.MAIN_START; i <= SlotUtils.MAIN_END; i++) {
                if (isTotemSource(i, skip, skipToo)) return i;
            }
        }

        for (int i = 0; i <= SlotUtils.MAIN_END; i++) {
            if (isTotemSource(i, skip, skipToo)) return i;
        }

        return -1;
    }

    private boolean isTotemSource(int i, int skip, int skipToo) {
        return i != skip && i != skipToo && i != consumedSlot
            && mc.player.getInventory().getStack(i).isOf(Items.TOTEM_OF_UNDYING);
    }

    /** Wann die Nebenhand nachgefuellt wird. */
    public enum When {
        Immer,
        Inventar
    }

    @Override
    public String getInfoString() {
        // Laeuft auch im Titelbildschirm, wo es noch keinen Spieler gibt
        if (mc.player == null) return null;

        return mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) ? null : "leer";
    }
}

package coconut.modules.player;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.mixin.ClientPlayerEntityAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.IntSetting;
import coconut.setting.ItemListSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.player.SlotUtils;
import java.util.List;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Fuellt ausgewaehlte Items in der Hotbar aus dem Inventar nach.
 *
 * <p>Jeder Hotbar-Slot merkt sich, welches der ausgewaehlten Items zuletzt darin lag. Wird er
 * leer, kommt dasselbe Item wieder hinein; wird der Stapel klein (unter {@code threshold}),
 * wird er aufgestockt. Die Hotbar bleibt so, wie man sie sortiert hat - in fremde Slots wird
 * nie etwas gelegt.
 *
 * <p>Zusammengelegt wird nur, was wirklich gleich ist (Item und Komponenten): ein Staerke-Trank
 * wird nicht mit einem Tempo-Trank aufgefuellt. Beim leeren Slot wird zuerst genau der Stapel
 * gesucht, der vorher darin lag, sonst irgendeiner vom selben Item.
 *
 * <p>Geklickt wird wie beim Inventory Shield: Sprint aus, Klicks auf das Spielerinventar,
 * sofort "Inventar zu" hinterher - alles vor dem Bewegungspaket des Ticks. Ohne das verwirft
 * der Anti-Cheat auf HugoSMP Inventarklicks im Laufen. Nicht, solange man ein Item benutzt
 * (Essen, Bogen - der Server koennte das abbrechen), und nicht mit offenem Menue.
 */
public class HotbarRefill extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<List<Item>> items = sgGeneral.add(new ItemListSetting.Builder()
        .name("items")
        .description("Diese Items werden in der Hotbar nachgefuellt.")
        .defaultValue(Items.ENDER_PEARL, Items.GOLDEN_APPLE, Items.EXPERIENCE_BOTTLE, Items.WIND_CHARGE, Items.COBWEB)
        .build());

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks zwischen zwei Nachfuell-Vorgaengen (1 Tick = 50 ms). 0 = jeden Tick.")
        .defaultValue(2)
        .range(0, 40)
        .sliderRange(0, 20)
        .build());

    private final Setting<Integer> threshold = sgGeneral.add(new IntSetting.Builder()
        .name("threshold")
        .description("Aufstocken, sobald der Stapel hoechstens so viel Prozent voll ist. 0 = erst, wenn der Slot leer ist.")
        .defaultValue(50)
        .range(0, 99)
        .sliderRange(0, 99)
        .build());

    /** Was zuletzt in jedem Hotbar-Slot lag (nur ausgewaehlte Items), sonst leer. */
    private final ItemStack[] remembered = new ItemStack[9];

    private int wait;

    public HotbarRefill() {
        super(Categories.Player, "hotbar-refill", "Fuellt ausgewaehlte Items in der Hotbar aus dem Inventar nach.", "refill", "nachfuellen");
    }

    @Override
    public void onActivate() {
        java.util.Arrays.fill(remembered, ItemStack.EMPTY);
        wait = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        remember();

        if (wait > 0) {
            wait--;
            return;
        }
        if (mc.currentScreen != null || mc.player.isUsingItem()) return;
        if (!mc.player.currentScreenHandler.getCursorStack().isEmpty()) return;

        for (int slot = 0; slot < 9; slot++) {
            if (refill(slot)) {
                wait = delay.get();
                return;   // ein Vorgang pro Durchgang
            }
        }
    }

    /** Merken, welches ausgewaehlte Item wo liegt; liegt dort etwas anderes, ist der Slot frei. */
    private void remember() {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty()) {
                if (remembered[i] == null) remembered[i] = ItemStack.EMPTY;
                continue;
            }
            remembered[i] = items.get().contains(stack.getItem()) ? stack.copyWithCount(1) : ItemStack.EMPTY;
        }
    }

    /** Diesen Slot nachfuellen, wenn noetig; true, wenn geklickt wurde. */
    private boolean refill(int slot) {
        ItemStack wanted = remembered[slot];
        if (wanted == null || wanted.isEmpty() || !items.get().contains(wanted.getItem())) return false;

        ItemStack current = mc.player.getInventory().getStack(slot);

        if (current.isEmpty()) {
            // Zuerst genau der Stapel, der vorher drin lag - sonst derselbe Gegenstand
            int source = findInInventory(wanted, true);
            if (source == -1) source = findInInventory(wanted, false);
            if (source == -1) return false;

            begin();
            click(SlotUtils.indexToId(source), slot, SlotActionType.SWAP);
            end();
            return true;
        }

        int max = current.getMaxCount();
        if (max <= 1 || current.getCount() >= max || current.getCount() * 100 > max * threshold.get()) return false;

        int source = findInInventory(current, true);
        if (source == -1) return false;

        // Aufnehmen, auf den Hotbar-Stapel legen (fuellt bis zum Maximum), Rest zurueck
        int sourceId = SlotUtils.indexToId(source);
        begin();
        click(sourceId, 0, SlotActionType.PICKUP);
        click(SlotUtils.indexToId(slot), 0, SlotActionType.PICKUP);
        if (!mc.player.currentScreenHandler.getCursorStack().isEmpty()) click(sourceId, 0, SlotActionType.PICKUP);
        end();
        return true;
    }

    /** Ein passender Stapel im Inventar (Slots 9-35); {@code exact} = auch die Komponenten gleich. */
    private int findInInventory(ItemStack like, boolean exact) {
        for (int i = 9; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty()) continue;
            if (exact ? ItemStack.areItemsAndComponentsEqual(stack, like) : stack.isOf(like.getItem())) return i;
        }
        return -1;
    }

    private void begin() {
        if (mc.player.isSprinting()) {
            mc.player.setSprinting(false);
            ((ClientPlayerEntityAccessor) mc.player).coconut$sendSprintingPacket();
        }
    }

    private void click(int slotId, int button, SlotActionType action) {
        mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, slotId, button, action, mc.player);
    }

    private void end() {
        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(mc.player.playerScreenHandler.syncId));
    }
}

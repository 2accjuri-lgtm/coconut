package coconut.modules.macros;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.ItemListSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.player.SlotUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Verkauft auf Donut, wo {@code /ah sell <preis>} immer den Stack in der Hand nimmt.
 *
 * <p>Weil die Menge nicht im Befehl steht, legt das Modul sie vorher zurecht: es baut im
 * aktiven Hotbarslot genau {@code amount} Stueck zusammen und schickt erst dann den
 * Befehl. Gearbeitet wird mit einem Klick pro Tick - ein Rechtsklick legt genau ein Stueck
 * ab, und nur so kommt man auf eine krumme Menge.
 */
public class DonutAHSeller extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = this.settings.createGroup("Erweitert", false);

    private final Setting<List<Item>> items = sgGeneral.add(new ItemListSetting.Builder()
        .name("items")
        .description("Welche Items verkauft werden.")
        .defaultValue(new ArrayList<>(0))
        .build());

    private final Setting<String> price = sgGeneral.add(new StringSetting.Builder()
        .name("price")
        .description("Preis. Kurzformen erlaubt: 1000, 5k, 1.5m, 2b.")
        .defaultValue("1000")
        .build());

    private final Setting<Integer> amount = sgGeneral.add(new IntSetting.Builder()
        .name("amount")
        .description("Wie viele Stueck pro Verkauf in der Hand liegen sollen.")
        .defaultValue(64)
        .min(1)
        .max(64)
        .sliderRange(1, 64)
        .build());

    private int timer;

    private final Setting<String> command = sgAdvanced.add(new StringSetting.Builder()
        .name("command")
        .description("Befehl ohne Schraegstrich; %s wird durch den Preis ersetzt.")
        .defaultValue("ah sell %s")
        .build());

    private final Setting<Integer> clickDelay = sgAdvanced.add(new IntSetting.Builder()
        .name("click-delay")
        .description("Ticks zwischen zwei Inventarklicks.")
        .defaultValue(1)
        .min(0)
        .max(10)
        .sliderRange(0, 5)
        .build());

    private final Setting<Integer> sellDelay = sgAdvanced.add(new IntSetting.Builder()
        .name("sell-delay")
        .description("Ticks Pause nach einem Verkauf.")
        .defaultValue(40)
        .min(1)
        .sliderMax(200)
        .build());

    private final Setting<Boolean> chatInfo = sgAdvanced.add(new BoolSetting.Builder()
        .name("chat-info")
        .description("Jeden Verkauf melden.")
        .defaultValue(true)
        .build());

    public DonutAHSeller() {
        super(Categories.Macros, "donut-ah-seller", "Legt die Menge in die Hand und verkauft per /ah sell <preis>.");
    }

    @Override
    public void onActivate() {
        timer = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.getNetworkHandler() == null) return;
        if (mc.currentScreen != null) return;

        if (timer > 0) {
            timer--;
            return;
        }

        long parsedPrice = parsePrice(price.get());
        if (parsedPrice <= 0) {
            warning("Ungueltiger Preis '%s'. Beispiele: 1000, 5k, 1.5m.", price.get());
            toggle();
            return;
        }

        if (items.get().isEmpty()) {
            warning("Keine Items ausgewaehlt.");
            toggle();
            return;
        }

        int selected = mc.player.getInventory().getSelectedSlot();
        ItemStack inHand = mc.player.getInventory().getStack(selected);
        ItemStack cursor = mc.player.currentScreenHandler.getCursorStack();

        // Fertig zurechtgelegt: verkaufen.
        if (cursor.isEmpty() && isWanted(inHand) && inHand.getCount() == amount.get()) {
            mc.getNetworkHandler().sendChatCommand(String.format(command.get(), parsedPrice));
            if (chatInfo.get()) info("%dx %s fuer %d angeboten.", amount.get(), inHand.getItem().getName().getString(), parsedPrice);
            timer = sellDelay.get();
            return;
        }

        timer = clickDelay.get();
        arrange(selected, inHand, cursor);
    }

    /** Ein Klick pro Aufruf, bis im aktiven Slot genau die gewuenschte Menge liegt. */
    private void arrange(int selected, ItemStack inHand, ItemStack cursor) {
        int selectedId = SlotUtils.indexToId(selected);

        if (!cursor.isEmpty()) {
            if (!isWanted(cursor)) {
                // Fremdes Zeug erst loswerden
                int free = findSlot(stack -> stack.isEmpty(), selected);
                if (free != -1) left(SlotUtils.indexToId(free));
                return;
            }

            if (inHand.isEmpty() || isWanted(inHand) && inHand.getCount() < amount.get()) {
                right(selectedId);   // legt genau ein Stueck ab
                return;
            }

            // Genug in der Hand - Rest des Cursors zurueckraeumen
            int home = findSlot(stack -> stack.isEmpty() || isWanted(stack) && stack.getCount() < stack.getMaxCount(), selected);
            if (home != -1) left(SlotUtils.indexToId(home));
            return;
        }

        if (!inHand.isEmpty() && !isWanted(inHand)) {
            left(selectedId);        // falsches Item aus der Hand nehmen
            return;
        }

        if (isWanted(inHand) && inHand.getCount() > amount.get()) {
            left(selectedId);        // zu viel - alles aufnehmen und neu abzaehlen
            return;
        }

        // Nachschub holen
        int source = findSlot(this::isWanted, selected);
        if (source == -1) {
            if (chatInfo.get()) info("Keine passenden Items mehr - deaktiviere.");
            toggle();
            return;
        }

        left(SlotUtils.indexToId(source));
    }

    private boolean isWanted(ItemStack stack) {
        return !stack.isEmpty() && items.get().contains(stack.getItem());
    }

    /** Erster Slot im Inventar (ausser dem aktiven), auf den die Bedingung passt. */
    private int findSlot(java.util.function.Predicate<ItemStack> predicate, int skip) {
        for (int i = 0; i <= SlotUtils.MAIN_END; i++) {
            if (i == skip) continue;
            if (predicate.test(mc.player.getInventory().getStack(i))) return i;
        }

        return -1;
    }

    private void left(int slotId) {
        mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, slotId, 0, SlotActionType.PICKUP, mc.player);
    }

    private void right(int slotId) {
        mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, slotId, 1, SlotActionType.PICKUP, mc.player);
    }

    /** Wandelt "1000", "5k", "1.5m", "2b" in eine Zahl. -1 bei ungueltiger Eingabe. */
    private static long parsePrice(String raw) {
        if (raw == null) return -1;

        String s = raw.trim().toLowerCase(Locale.ROOT).replace(",", "").replace("_", "").replace(" ", "");
        if (s.isEmpty()) return -1;

        double multiplier = 1.0;
        char last = s.charAt(s.length() - 1);
        switch (last) {
            case 'k' -> multiplier = 1_000.0;
            case 'm' -> multiplier = 1_000_000.0;
            case 'b' -> multiplier = 1_000_000_000.0;
            default -> {
            }
        }

        if (multiplier != 1.0) s = s.substring(0, s.length() - 1);

        try {
            double value = Double.parseDouble(s) * multiplier;
            return value < 1 ? -1 : (long) value;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @Override
    public String getInfoString() {
        return amount.get() + "x";
    }
}

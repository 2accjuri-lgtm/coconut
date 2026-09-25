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
import coconut.util.Utils;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Verkauft ein Item ueber das Chat-Kommando {@code /ah sell <preis> [<menge>]}.
 *
 * <p>Ablauf pro Zyklus: das eingestellte Item in die Hotbar holen und den Slot auswaehlen, dann das Kommando senden.
 * Ist das Item aufgebraucht, schaltet sich das Modul ab.
 *
 * <p>Angefangene Stapel sind der Normalfall, nicht die Ausnahme: nach ein paar Verkaeufen
 * liegen im Slot weniger Stueck, als das Kommando verlangt. Darum wird vorher aus dem
 * uebrigen Inventar aufgefuellt - und wenn der ganze Bestand nicht mehr reicht, geht der
 * Rest zum selben Preis raus, statt dass der Verkauf ins Leere laeuft.
 *
 * <p>Der Preis wird als Text eingegeben und versteht Kurzformen: {@code 5k}, {@code 1m}, {@code 1.5m}, {@code 2b}.
 * Ist {@code whole-stack} an, wird die Menge weggelassen ({@code /ah sell <preis>}).
 */
public class HugoAHSeller extends Module {
    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = this.settings.createGroup("Erweitert", false);

    private final Setting<List<Item>> items = sgGeneral.add(new ItemListSetting.Builder()
        .name("items")
        .description("Welche Items verkauft werden sollen (per Button auswaehlen).")
        .defaultValue(new ArrayList<>(0))
        .build());

    private final Setting<String> price = sgGeneral.add(new StringSetting.Builder()
        .name("price")
        .description("Preis. Kurzformen erlaubt: 1000, 5k, 1.5m, 2b.")
        .defaultValue("1000")
        .build());

    private int delayTimer;

    private final Setting<Boolean> wholeStack = sgGeneral.add(new BoolSetting.Builder()
        .name("whole-stack")
        .description("Ganzen Stack verkaufen - dann wird die Menge im Kommando weggelassen.")
        .defaultValue(false)
        .build());

    private final Setting<Integer> amount = sgGeneral.add(new IntSetting.Builder()
        .name("amount")
        .description("Menge hinter dem Preis (/ah sell <preis> <menge>).")
        .defaultValue(64)
        .min(1)
        .max(64)
        .sliderRange(1, 64)
        .visible(() -> !wholeStack.get())
        .build());

    private final Setting<Boolean> refill = sgAdvanced.add(new BoolSetting.Builder()
        .name("refill")
        .description("Liegt im Slot weniger als die Menge, aus dem restlichen Inventar nachlegen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> sellRest = sgAdvanced.add(new BoolSetting.Builder()
        .name("sell-rest")
        .description("Reicht der ganze Bestand nicht fuer die volle Menge, den Rest trotzdem verkaufen.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> delay = sgAdvanced.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks zwischen zwei Verkaeufen (20 = 1 Sekunde).")
        .defaultValue(15)
        .min(1)
        .sliderMax(60)
        .build());

    public HugoAHSeller() {
        super(Categories.Macros, "hugo-ah-seller", "Verkauft ein Item ueber /ah sell <preis> [<menge>].");
    }

    @Override
    public void onActivate() {
        delayTimer = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        // Waehrend du tippst, wird nichts verkauft - ein Menue vom Server wuerde den Chat schliessen
        if (Utils.typing()) return;

        if (delayTimer > 0) {
            delayTimer--;
            return;
        }

        long parsedPrice = parsePrice(price.get());
        if (parsedPrice <= 0) {
            warning("Ungueltiger Preis '%s'. Beispiele: 1000, 5k, 1.5m.", price.get());
            toggle();
            return;
        }

        if (items.get().isEmpty()) {
            warning("Keine Items ausgewaehlt - waehle per Button welche aus.");
            toggle();
            return;
        }

        FindItemResult found = InvUtils.find(stack -> items.get().contains(stack.getItem()));
        if (!found.found()) {
            info("Keine ausgewaehlten Items mehr im Inventar - deaktiviere.");
            toggle();
            return;
        }

        // Item in die Hotbar holen und auswaehlen.
        if (found.isHotbar()) {
            mc.player.getInventory().setSelectedSlot(found.slot());
        } else {
            int target = mc.player.getInventory().getSelectedSlot();
            InvUtils.move().from(found.slot()).toHotbar(target);
        }

        int selected = mc.player.getInventory().getSelectedSlot();
        int have = mc.player.getInventory().getStack(selected).getCount();
        int want = wholeStack.get() ? 1 : amount.get();

        // Angefangener Stack im Slot: aus dem Rest des Inventars nachlegen
        if (refill.get() && have < want && topUp(selected)) {
            delayTimer = 2;
            return;
        }

        have = mc.player.getInventory().getStack(selected).getCount();

        if (!wholeStack.get() && have < want) {
            if (!sellRest.get()) {
                info("Nur noch %d von %d - deaktiviere.", have, want);
                toggle();
                return;
            }

            want = have;
        }

        // Kommando senden.
        String command = "ah sell " + parsedPrice + (wholeStack.get() ? "" : " " + want);
        mc.getNetworkHandler().sendChatCommand(command);

        delayTimer = delay.get();
    }

    /**
     * Schiebt einen weiteren passenden Stapel auf den aktiven Slot.
     *
     * <p>Das Spiel legt gleiche Items beim Verschieben von selbst zusammen, bis der Stapel
     * voll ist. Gesucht wird alles ausser dem Slot selbst - auch die uebrige Hotbar, denn
     * dort liegen die Reste genauso oft wie im Rucksack.
     *
     * @return ob etwas verschoben wurde; dann lohnt im naechsten Tick ein neuer Blick
     */
    private boolean topUp(int selected) {
        Item wanted = mc.player.getInventory().getStack(selected).getItem();

        for (int slot = 0; slot < mc.player.getInventory().size(); slot++) {
            if (slot == selected || slot == 40) continue;

            ItemStack stack = mc.player.getInventory().getStack(slot);
            if (stack.isEmpty() || !stack.isOf(wanted)) continue;

            InvUtils.move().from(slot).toHotbar(selected);
            return true;
        }

        return false;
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
                if (!Character.isDigit(last) && last != '.') return -1;
            }
        }
        if (multiplier != 1.0) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) return -1;

        try {
            double value = Double.parseDouble(s) * multiplier;
            return value < 1 ? -1 : Math.round(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}

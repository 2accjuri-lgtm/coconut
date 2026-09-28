package coconut.modules.macros;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.world.TickEvent;
import coconut.market.FlipPlanner;
import coconut.market.Money;
import coconut.market.mc.FlipRun;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.ItemListSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.Utils;
import coconut.util.misc.input.KeyAction;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.item.Item;

/**
 * Auktions-Flip fuer HugoSMP: sucht die eingestellten Items im Auktionshaus, kauft das billigste
 * Angebot, wenn es deutlich unter dem naechsten liegt, und stellt es knapp darunter wieder ein.
 *
 * <p>Laeuft nur, wenn du gerade nichts tust (kein Menue, ein paar Sekunden keine Taste, kein
 * Kampf), und hoert bei jeder Taste und jedem Klick sofort auf. Ohne {@code live} wird nur
 * gesagt, was gekauft wuerde. Geht beim echten Kaufen etwas anders als erwartet, schaltet sich
 * das Modul ab, statt weiterzukaufen. Jeder Schritt steht in {@code coconut/market/flip.log}.
 */
public class AhFlip extends Module {
    /** So viele andere Angebote muss es geben, bevor der Preis als Marktpreis gilt. */
    private static final int MIN_OTHERS = 2;

    /** Abstand zwischen zwei Klicks (Ticks), dazu etwas Streuung. */
    private static final int CLICK_DELAY = 4;

    /** Erst nach so langer Ruhe (keine Taste, kein Klick) oeffnet er ein Menue (ms). */
    private static final long IDLE_BEFORE_MS = 5_000;

    /** Nach Schaden so lange nichts (ms). */
    private static final long CALM_AFTER_DAMAGE_MS = 15_000;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<List<Item>> items = sgGeneral.add(new ItemListSetting.Builder()
        .name("items")
        .description("Welche Items gehandelt werden. Jedes wird per /ah <name> gesucht.")
        .defaultValue(new ArrayList<>(0))
        .build());

    private final Setting<Boolean> live = sgGeneral.add(new BoolSetting.Builder()
        .name("live")
        .description("Wirklich kaufen und einstellen. Aus: er sagt nur im Chat, was er kaufen wuerde.")
        .defaultValue(false)
        .build());

    private final Setting<Integer> minProfit = sgGeneral.add(new IntSetting.Builder()
        .name("min-profit")
        .description("Mindestgewinn in Prozent vom Kaufpreis - nach Einstellgebuehr und Steuer.")
        .defaultValue(15)
        .range(1, 200)
        .sliderRange(5, 50)
        .build());

    private final Setting<String> maxPrice = sgGeneral.add(new StringSetting.Builder()
        .name("max-price")
        .description("Hoechstens so viel fuer ein einzelnes Angebot. Kurzformen: 50k, 1.5m. 0 = egal.")
        .defaultValue("1m")
        .build());

    private final Setting<String> budget = sgGeneral.add(new StringSetting.Builder()
        .name("budget")
        .description("Hoechstens so viel insgesamt, solange das Modul an ist.")
        .defaultValue("5m")
        .build());

    private final Setting<Integer> pause = sgGeneral.add(new IntSetting.Builder()
        .name("pause")
        .description("Sekunden zwischen zwei Durchgaengen durch die Liste.")
        .defaultValue(60)
        .range(10, 3600)
        .sliderRange(15, 600)
        .build());

    private final FlipRun run = new FlipRun(this::say);

    private double spent;
    private double expectedProfit;
    private long nextRun;
    private long lastInput;
    private long lastHurt;

    public AhFlip() {
        super(Categories.Macros, "ah-flip", "Kauft billige Angebote im Auktionshaus und stellt sie teurer wieder ein.",
            "flip", "reseller", "auktion", "ah");
    }

    /** Laeuft gerade ein Durchgang? Dann oeffnet der Market Trader nichts. */
    public boolean busy() {
        return run.running();
    }

    @Override
    public void onActivate() {
        spent = 0;
        expectedProfit = 0;
        long now = System.currentTimeMillis();
        nextRun = now + 5_000;
        lastInput = now;
        lastHurt = 0;

        if (items.get().isEmpty()) info("Noch keine Items gewaehlt - waehle sie unter \"items\".");
        info("%s - Mindestgewinn %d %%, hoechstens %s pro Kauf, Budget %s.", live.get() ? "LIVE" : "Probelauf",
            minProfit.get(), Money.format(price(maxPrice.get(), 0)), Money.format(price(budget.get(), 0)));
    }

    @Override
    public void onDeactivate() {
        run.abort(mc, "Modul aus");
        if (spent > 0) info("Ausgegeben: %s, erwarteter Gewinn: %s.", Money.format(spent), Money.format(expectedProfit));
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press) return;
        userInput();
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action != KeyAction.Press) return;
        userInput();
    }

    /** Du bist dran: ein laufender Durchgang hoert sofort auf. */
    private void userInput() {
        lastInput = System.currentTimeMillis();
        if (run.running()) {
            run.abort(mc, "Taste oder Klick");
            ended(lastInput);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;
        long now = System.currentTimeMillis();
        if (mc.player.hurtTime > 0) lastHurt = now;

        if (run.running()) {
            run.tick(mc);
            if (!run.running()) ended(now);
            return;
        }

        if (now < nextRun || items.get().isEmpty() || !ready(now)) return;

        double total = price(budget.get(), -1);
        double cap = price(maxPrice.get(), -1);
        if (total < 0 || cap < 0) {
            warning("Preis nicht lesbar (max-price \"%s\", budget \"%s\"). Beispiele: 50k, 1.5m.", maxPrice.get(), budget.get());
            nextRun = now + pause.get() * 1000L;
            return;
        }
        if (total - spent <= 0) {
            info("Budget aufgebraucht (%s) - schalte ab.", Money.format(spent));
            toggle();
            return;
        }

        FlipPlanner.Limits limits = new FlipPlanner.Limits(minProfit.get(), cap, total - spent, MIN_OTHERS,
            mc.player.getGameProfile().name());
        log("--- Durchgang (" + (live.get() ? "LIVE" : "Probelauf") + ")");
        run.start(mc, new FlipRun.Plan(List.copyOf(items.get()), live.get(), limits, CLICK_DELAY), total - spent);
    }

    private void ended(long now) {
        spent += run.spent();
        expectedProfit += run.expectedProfit();
        nextRun = now + pause.get() * 1000L;

        if (run.outcome() == FlipRun.Outcome.STOP) {
            warning("Etwas lief anders als erwartet - Auktions-Flip schaltet sich ab. Details: coconut/market/flip.log");
            toggle();
        }
    }

    /**
     * Nur wenn du gerade nichts tust - und kein anderes Makro gerade Menues oeffnet oder
     * Befehle schickt.
     */
    private boolean ready(long now) {
        if (mc.currentScreen != null || Utils.typing() || mc.getNetworkHandler() == null) return false;
        if (now - lastInput < IDLE_BEFORE_MS || now - lastHurt < CALM_AFTER_DAMAGE_MS) return false;
        if (Modules.isActive(SellMacro.class) || Modules.isActive(HugoAHSeller.class) || Modules.isActive(DonutAHSeller.class)) return false;

        MarketTrader trader = Modules.get(MarketTrader.class);
        return trader == null || !trader.scanning();
    }

    private void say(String line) {
        log(line);
        info("%s", line);
    }

    private void log(String line) {
        try {
            Path folder = coconut.Coconut.FOLDER.resolve("market");
            Files.createDirectories(folder);
            Files.writeString(folder.resolve("flip.log"), "[" + LocalDateTime.now() + "] " + line + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // Log ist Komfort
        }
    }

    /** "1.5m" -> 1500000; leer oder "0" -> 0; unlesbar -> {@code fallback}. */
    private static double price(String raw, double fallback) {
        if (raw == null || raw.isBlank() || raw.trim().equals("0")) return 0;
        double v = Money.parse(raw.trim().toLowerCase(Locale.ROOT));
        return v < 0 ? fallback : v;
    }

    @Override
    public String getInfoString() {
        if (mc.player == null) return null;
        String text = (live.get() ? "" : "Probe ") + (spent > 0 ? Money.format(spent) : "");
        return text.isBlank() ? null : text.trim();
    }
}

package coconut.modules.macros;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import coconut.market.FlipPlanner;
import coconut.market.Money;
import coconut.market.mc.FlipRun;
import coconut.market.mc.ItemSpec;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.WareListSetting;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.network.packet.s2c.play.GameMessageS2CPacket;

/**
 * Handels-Makro fuer HugoSMP: kauft die eingestellten Items billig ein und stellt sie im
 * Auktionshaus knapp unter dem billigsten Angebot wieder ein.
 *
 * <p>Eingekauft wird auf zwei Wegen (Ablauf in {@link FlipRun}): ueber eine eigene Kauf-Order
 * knapp ueber der besten fremden - das bringt den groesseren Abstand, weil Orders deutlich unter
 * dem Auktionshaus-Preis liegen -, und sofort im Auktionshaus, wenn dort ein Angebot weit unter
 * den anderen liegt. Gelieferte Ware wird bei jedem Durchgang abgeholt und eingestellt.
 *
 * <p>Laeuft nur, wenn du gerade nichts tust (kein Menue, ein paar Sekunden keine Taste, kein
 * Kampf), und hoert bei jeder Taste und jedem Klick sofort auf. Ohne {@code live} wird nur
 * gesagt, was er tun wuerde. Geht beim Kaufen oder Order-Aufgeben etwas anders als erwartet,
 * schaltet sich das Modul ab, statt weiterzumachen. Jeder Schritt steht in
 * {@code coconut/market/flip.log}, neue und unerwartete Menues liegen in {@code coconut/market/gui/}.
 */
public class AhFlip extends Module {
    /** So viele Vergleichsangebote muss es geben, bevor ein Preis als Marktpreis gilt. */
    private static final int MIN_OTHERS = 2;

    /** Abstand zwischen zwei Klicks (Ticks), dazu etwas Streuung. */
    private static final int CLICK_DELAY = 3;

    /** Spieler-Chat: "[Clan] PREMIUM Name: Text" oder "Name » Text" - kommt nicht ins Log. */
    private static final java.util.regex.Pattern PLAYER_CHAT =
        java.util.regex.Pattern.compile("^(\\[[^\\]]{1,12}\\] )?((PREMIUM|MEDIA|VIP) )?[.\\w]{3,17}(: | » )");

    /** Erst nach so langer Ruhe (keine Taste, kein Klick) oeffnet er ein Menue (ms). */
    private static final long IDLE_BEFORE_MS = 5_000;

    /** Nach Schaden so lange nichts (ms). */
    private static final long CALM_AFTER_DAMAGE_MS = 15_000;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<List<String>> items = sgGeneral.add(new WareListSetting.Builder()
        .name("items")
        .description("Welche Waren gehandelt werden. Bei Traenken und Verzaubertem waehlst du die Eigenschaften gleich mit.")
        .build());

    private final Setting<Boolean> live = sgGeneral.add(new BoolSetting.Builder()
        .name("live")
        .description("Wirklich kaufen, Orders aufgeben und einstellen. Aus: er sagt nur im Chat, was er tun wuerde.")
        .defaultValue(false)
        .build());

    private final Setting<Integer> minProfit = sgGeneral.add(new IntSetting.Builder()
        .name("min-profit")
        .description("Mindestgewinn in Prozent vom Einkaufspreis - nach Order-Gebuehr, Einstellgebuehr und Steuer.")
        .defaultValue(15)
        .range(1, 200)
        .sliderRange(5, 50)
        .build());

    private final Setting<String> maxPrice = sgGeneral.add(new StringSetting.Builder()
        .name("max-price")
        .description("Hoechstens so viel Geld pro Kauf bzw. pro Order. Kurzformen: 50k, 1.5m. 0 = egal.")
        .defaultValue("1m")
        .build());

    private final Setting<String> budget = sgGeneral.add(new StringSetting.Builder()
        .name("budget")
        .description("Hoechstens so viel insgesamt, solange das Modul an ist (Orders zaehlen mit ihrer Einzahlung).")
        .defaultValue("5m")
        .build());

    private final Setting<Integer> maxAuctions = sgGeneral.add(new IntSetting.Builder()
        .name("max-auctions")
        .description("Hoechstens so viele eigene Angebote gleichzeitig im Auktionshaus. Ist das voll, bleibt die Ware im Inventar, bis etwas verkauft ist.")
        .defaultValue(10)
        .range(1, 100)
        .sliderRange(1, 45)
        .build());

    private final Setting<Integer> perItem = sgGeneral.add(new IntSetting.Builder()
        .name("per-item")
        .description("So viele Angebote stellt er pro Ware und Durchgang auf einmal ein.")
        .defaultValue(5)
        .range(1, 27)
        .sliderRange(1, 10)
        .build());

    private final Setting<Integer> perAuction = sgGeneral.add(new IntSetting.Builder()
        .name("per-auction")
        .description("So viele Items kommen in ein Angebot (1-64). Jedes Angebot zaehlt als eine Auktion. Items, die nicht stapeln (Traenke), immer einzeln.")
        .defaultValue(64)
        .range(1, 64)
        .sliderRange(1, 64)
        .build());

    private final Setting<Integer> pause = sgGeneral.add(new IntSetting.Builder()
        .name("pause")
        .description("Sekunden zwischen zwei Durchgaengen (abholen, einstellen, Orders pruefen).")
        .defaultValue(60)
        .range(10, 3600)
        .sliderRange(15, 600)
        .build());

    /** Abgeholte Order-Lieferungen, die noch verkauft werden muessen (Item-Schluessel -> Stueck). */
    private final Map<String, Integer> stock = new HashMap<>();

    /** Gelernt: auf dem ersten Order-Schild steht der Preis, nicht die Menge. */
    private boolean priceSignFirst;

    /** Gelernte Pause zwischen zwei /ah sell (Ticks). */
    private int sellGap = FlipRun.SELL_GAP_START;

    private final FlipRun run = new FlipRun(this::say, this::log, folder().resolve("gui"), new FlipRun.Memory() {
        @Override
        public Map<String, Integer> stock() {
            return stock;
        }

        @Override
        public boolean priceSignFirst() {
            return priceSignFirst;
        }

        @Override
        public void setPriceSignFirst(boolean value) {
            priceSignFirst = value;
        }

        @Override
        public int sellGap() {
            return sellGap;
        }

        @Override
        public void setSellGap(int ticks) {
            sellGap = ticks;
        }

        @Override
        public void save() {
            saveMemory();
        }
    });

    private double spent;
    private double expectedProfit;
    private long nextRun;

    /** Zuletzt gelesene Warenliste - nur bei Aenderung wird neu gemeldet, was erkannt wurde. */
    private String lastExtra;
    private long lastInput;
    private long lastHurt;

    public AhFlip() {
        super(Categories.Macros, "ah-flip", "Kauft per Order und im Auktionshaus billig ein und stellt teurer wieder ein.",
            "flip", "reseller", "auktion", "ah", "order", "handel");
    }

    /** Laeuft gerade ein Durchgang? */
    public boolean busy() {
        return run.running();
    }

    private static Path folder() {
        return Coconut.FOLDER.resolve("market");
    }

    @Override
    public void onActivate() {
        spent = 0;
        expectedProfit = 0;
        loadMemory();
        long now = System.currentTimeMillis();
        nextRun = now + 5_000;
        lastInput = now;
        lastHurt = 0;

        lastExtra = null;
        if (items.get().isEmpty()) info("Noch keine Ware gewaehlt - unter \"items\".");
        else wares(true);
        info("%s - Mindestgewinn %d %%, hoechstens %s pro Kauf/Order, Budget %s.", live.get() ? "LIVE" : "Probelauf",
            minProfit.get(), Money.format(price(maxPrice.get(), 0)), Money.format(price(budget.get(), 0)));
        if (!stock.isEmpty()) info("Noch zu verkaufen aus Orders: %s", stock);
    }

    @Override
    public void onDeactivate() {
        run.abort(mc, "Modul aus");
        if (spent > 0) info("Eingesetzt: %s, erwarteter Gewinn: %s.", Money.format(spent), Money.format(expectedProfit));
    }

    // ------------------------------------------------------------------ Gedaechtnis

    /** Bestand und Schild-Reihenfolge ueberstehen Neustarts - sonst bliebe abgeholte Ware liegen. */
    private void loadMemory() {
        stock.clear();
        priceSignFirst = false;
        sellGap = FlipRun.SELL_GAP_START;
        Path file = folder().resolve("flip-memory.tsv");
        if (!Files.exists(file)) return;

        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] p = line.split("\t");
                if (p.length == 2 && p[0].equals("price-sign-first")) priceSignFirst = Boolean.parseBoolean(p[1]);
                else if (p.length == 2 && p[0].equals("sell-gap")) sellGap = Integer.parseInt(p[1]);
                else if (p.length == 3 && p[0].equals("stock")) stock.put(p[1], Integer.parseInt(p[2]));
            }
        } catch (IOException | NumberFormatException e) {
            warning("flip-memory.tsv nicht lesbar: %s", e.getMessage());
        }
    }

    private void saveMemory() {
        List<String> lines = new ArrayList<>();
        lines.add("price-sign-first\t" + priceSignFirst);
        lines.add("sell-gap\t" + sellGap);
        stock.forEach((k, v) -> lines.add("stock\t" + k + "\t" + v));
        try {
            Files.createDirectories(folder());
            Files.write(folder().resolve("flip-memory.tsv"), lines, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Beim naechsten Mal
        }
    }

    // ------------------------------------------------------------------ Ereignisse

    /** Server-Nachrichten: "Order erstellt." bestaetigt eine Order; alles von HugoSMP kommt ins Log. */
    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (!(event.packet instanceof GameMessageS2CPacket msg) || msg.overlay()) return;

        String text = msg.content().getString();
        mc.execute(() -> {
            if (!run.running()) return;
            // Alles von HugoSMP, und kurz nach einem eigenen Befehl jede Meldung, die kein Spieler-Chat ist -
            // so sieht man, wenn der Server einen Befehl ablehnt ("Bitte warte ...")
            if (text.contains("HugoSMP") || run.recentlyCommanded() && !PLAYER_CHAT.matcher(text).find()) log("Server: " + text);
            run.onChat(text);
        });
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
        List<ItemSpec> wares = wares(false);
        if (wares.isEmpty()) {
            nextRun = now + pause.get() * 1000L;
            return;
        }

        double total = price(budget.get(), -1);
        double cap = price(maxPrice.get(), -1);
        if (total < 0 || cap < 0) {
            warning("Preis nicht lesbar (max-price \"%s\", budget \"%s\"). Beispiele: 50k, 1.5m.", maxPrice.get(), budget.get());
            nextRun = now + pause.get() * 1000L;
            return;
        }

        FlipPlanner.Limits limits = new FlipPlanner.Limits(minProfit.get(), cap, Math.max(0, total - spent), MIN_OTHERS,
            mc.player.getGameProfile().name());
        log("--- Durchgang (" + (live.get() ? "LIVE" : "Probelauf") + ")");
        run.start(mc, new FlipRun.Plan(wares, live.get(), true, limits, CLICK_DELAY, maxAuctions.get(), perItem.get(), perAuction.get()), Math.max(0, total - spent));
    }

    private void ended(long now) {
        spent += run.spent();
        expectedProfit += run.expectedProfit();
        nextRun = now + pause.get() * 1000L;

        if (run.outcome() == FlipRun.Outcome.STOP) {
            warning("Etwas lief anders als erwartet - Handel schaltet sich ab. Details: coconut/market/flip.log");
            toggle();
        }
    }

    /** Alle Waren aus der Liste. Was nicht lesbar ist, wird gemeldet, sobald sich die Liste aendert. */
    private List<ItemSpec> wares(boolean announce) {
        List<ItemSpec> out = new ArrayList<>();
        String now = String.join(";", items.get());
        boolean changed = !now.equals(lastExtra);
        lastExtra = now;
        for (String raw : items.get()) {
            ItemSpec.Parsed parsed = ItemSpec.decode(raw, mc);
            if (parsed.spec() != null) {
                out.add(parsed.spec());
                if (announce || changed) info("Ware: %s", parsed.spec().name());
            } else if (parsed.error() != null && (announce || changed)) {
                warning("%s", parsed.error());
            }
        }
        return out;
    }

    /** Nur wenn du gerade nichts tust - und kein anderes Makro gerade Befehle schickt. */
    private boolean ready(long now) {
        if (mc.currentScreen != null || Utils.typing() || mc.getNetworkHandler() == null) return false;
        if (now - lastInput < IDLE_BEFORE_MS || now - lastHurt < CALM_AFTER_DAMAGE_MS) return false;
        return !Modules.isActive(SellMacro.class) && !Modules.isActive(HugoAHSeller.class) && !Modules.isActive(DonutAHSeller.class)
            && !Modules.isActive(KitBuyer.class);
    }

    private void say(String line) {
        log(line);
        info("%s", line);
    }

    private void log(String line) {
        try {
            Files.createDirectories(folder());
            Files.writeString(folder().resolve("flip.log"), "[" + LocalDateTime.now() + "] " + line + "\n",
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

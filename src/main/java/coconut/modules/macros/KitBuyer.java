package coconut.modules.macros;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.world.TickEvent;
import coconut.market.KitEntry;
import coconut.market.Money;
import coconut.market.mc.KitRun;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.KitSetting;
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

/**
 * Kit-Einkauf fuer HugoSMP: das eingestellte Kit wird vervollstaendigt - was es im {@code /shop}
 * gibt, von dort, der Rest aus dem Auktionshaus, jeweils nur bis zum Hoechstpreis pro Stueck.
 * Danach entweder behalten (Ruestung an, Hotbar auf ihre Plaetze) oder in zwei Shulkerkisten
 * packen: Kiste 1 das Inventar, Kiste 2 Ruestung und Hotbar.
 *
 * <p>Einschalten startet einen Einkauf, danach schaltet sich das Modul selbst ab. Jede Taste und
 * jeder Klick bricht ab. Ohne {@code live} sagt es nur, was es kaufen wuerde. Ablauf in
 * {@link KitRun}, Log in {@code coconut/market/kit.log}.
 */
public class KitBuyer extends Module {
    private static final int CLICK_DELAY = 4;

    /** Nach dem Einschalten (Klick im Menue, Taste) erst so lange Ruhe, dann geht es los (ms). */
    private static final long IDLE_BEFORE_MS = 1_500;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<List<String>> kit = sgGeneral.add(new KitSetting.Builder()
        .name("kit")
        .description("Dein Kit: jedes Teil mit Platz, Menge und Hoechstpreis pro Stueck. Uebernimm es aus dem Inventar oder stell es zusammen.")
        .build());

    private final Setting<Boolean> live = sgGeneral.add(new BoolSetting.Builder()
        .name("live")
        .description("Wirklich kaufen. Aus: er sagt nur im Chat, was er wo kaufen wuerde.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> shulkers = sgGeneral.add(new BoolSetting.Builder()
        .name("shulkers")
        .description("In zwei Shulkerkisten packen - Kiste 1 das Inventar, Kiste 2 Ruestung und Hotbar. Aus: alles behalten und anziehen.")
        .defaultValue(false)
        .build());

    private final Setting<String> shulkerPrice = sgGeneral.add(new StringSetting.Builder()
        .name("shulker-price")
        .description("Hoechstpreis fuer eine Shulkerkiste, falls keine zwei leeren dabei sind. Kurzformen: 5k, 1.5m.")
        .defaultValue("20k")
        .visible(shulkers::get)
        .build());

    private final KitRun run = new KitRun(this::say, this::log, Coconut.FOLDER.resolve("market").resolve("gui"));

    private boolean started;
    private long lastInput;

    public KitBuyer() {
        super(Categories.Macros, "kit-buyer", "Kauft dein Kit im Shop und Auktionshaus zusammen - behalten oder in zwei Shulkerkisten.",
            "kit", "shop", "auktion", "ah", "einkauf", "shulker");
    }

    @Override
    public void onActivate() {
        started = false;
        lastInput = System.currentTimeMillis();
        if (kit.get().isEmpty()) {
            warning("Noch kein Kit eingestellt - unter \"kit\".");
            toggle();
        }
    }

    @Override
    public void onDeactivate() {
        run.abort(mc, "Modul aus");
        if (run.spent() > 0) info("Ausgegeben: %s.", Money.format(run.spent()));
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press) userInput();
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action == KeyAction.Press) userInput();
    }

    private void userInput() {
        lastInput = System.currentTimeMillis();
        if (run.running()) {
            run.abort(mc, "Taste oder Klick");
            toggle();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;

        if (started) {
            run.tick(mc);
            if (!run.running()) {
                if (run.spent() > 0) info("Ausgegeben: %s.", Money.format(run.spent()));
                toggle();
            }
            return;
        }

        long now = System.currentTimeMillis();
        if (mc.currentScreen != null || Utils.typing() || mc.getNetworkHandler() == null || now - lastInput < IDLE_BEFORE_MS) return;
        if (Modules.isActive(AhFlip.class) && Modules.get(AhFlip.class).busy()) return;

        List<KitEntry> entries = new ArrayList<>();
        for (String line : kit.get()) {
            KitEntry e = KitEntry.decode(line);
            if (e != null) entries.add(e);
        }
        double boxMax = price(shulkerPrice.get());
        started = true;
        log("--- Kit-Einkauf (" + (live.get() ? "LIVE" : "Probelauf") + (shulkers.get() ? ", in Shulker" : "") + ")");
        run.start(mc, new KitRun.Plan(entries, live.get(), shulkers.get(), boxMax, CLICK_DELAY, mc.player.getGameProfile().name()));
        if (!run.running()) toggle();
    }

    private void say(String line) {
        log(line);
        info("%s", line);
    }

    private void log(String line) {
        try {
            Path folder = Coconut.FOLDER.resolve("market");
            Files.createDirectories(folder);
            Files.writeString(folder.resolve("kit.log"), "[" + LocalDateTime.now() + "] " + line + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // Log ist Komfort
        }
    }

    private static double price(String raw) {
        if (raw == null || raw.isBlank()) return 0;
        double v = Money.parse(raw.trim().toLowerCase(Locale.ROOT));
        return Math.max(0, v);
    }

    @Override
    public String getInfoString() {
        return live.get() ? null : "Probe";
    }
}

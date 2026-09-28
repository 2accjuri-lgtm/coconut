package coconut.modules.macros;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.market.Decision;
import coconut.market.MarketConfig;
import coconut.market.MarketEngine;
import coconut.market.MarketHistory;
import coconut.market.MarketStore;
import coconut.market.ParsedPage;
import coconut.market.SlotSnapshot;
import coconut.market.TradeExecutor;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.market.mc.ActiveScan;
import coconut.market.mc.GuiRecorder;
import coconut.module.Modules;
import coconut.util.Utils;
import coconut.util.misc.input.KeyAction;
import coconut.market.mc.MarketScanner;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import coconut.event.events.packet.PacketEvent;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.dialog.DialogScreen;
import net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen;
import net.minecraft.client.gui.screen.ingame.BookEditScreen;
import net.minecraft.client.gui.screen.ingame.BookScreen;
import net.minecraft.network.packet.c2s.common.CustomClickActionC2SPacket;
import net.minecraft.network.packet.s2c.common.ShowDialogS2CPacket;
import net.minecraft.network.packet.s2c.play.OverlayMessageS2CPacket;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.network.packet.c2s.play.ChatMessageC2SPacket;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.network.packet.c2s.play.CommandExecutionC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.network.packet.s2c.play.CloseScreenS2CPacket;
import net.minecraft.network.packet.s2c.play.GameMessageS2CPacket;
import net.minecraft.network.packet.s2c.play.OpenScreenS2CPacket;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.registry.Registries;

/**
 * Marktanalyse fuer Auktionshaus und Kauf-Orders (DonutSMP) - vorerst als Probelauf.
 *
 * <p>Was offen ist - Auktionen, Orders -, wird mitgelesen, in den Verlauf geschrieben und alle
 * paar Sekunden bewertet. Jede Entscheidung steht begruendet im Log
 * ({@code coconut/market/decisions.log}), die aktuelle Rangliste in {@code report.txt}.
 * Kaufgelegenheiten kommen als "Would BUY"/"Would SELL" in den Chat.
 *
 * <p>Echte Kaeufe und Verkaeufe gibt es noch nicht: wie eine Order im Menue angelegt und wie
 * gekaufte Ware abgeholt wird, ist erst belegt, wenn der GUI-Recorder die Menues aufgenommen
 * hat (siehe {@code docs/market/GUI-Analyse.md}). Bis dahin bleibt es beim Probelauf, egal
 * was eingestellt ist.
 */
public class MarketTrader extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgScan = settings.createGroup("Scan");
    private final SettingGroup sgLimits = settings.createGroup("Limits", false);
    private final SettingGroup sgFees = settings.createGroup("Gebuehren", false);
    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    // --- Allgemein

    private final Setting<Boolean> dryRun = sgGeneral.add(new BoolSetting.Builder()
        .name("dry-run")
        .description("Nur anzeigen, was gekauft und verkauft wuerde. Echter Handel ist noch nicht freigeschaltet.")
        .defaultValue(true)
        .build());

    private final Setting<Double> balance = sgGeneral.add(new DoubleSetting.Builder()
        .name("balance")
        .description("Dein verfuegbares Geld in $ - davon wird hoechstens der eingestellte Anteil eingesetzt.")
        .defaultValue(100_000)
        .min(0)
        .noSlider()
        .decimalPlaces(0)
        .build());

    private final Setting<Boolean> chatSummary = sgGeneral.add(new BoolSetting.Builder()
        .name("chat-summary")
        .description("Kaufgelegenheiten im Chat melden (Would BUY/SELL).")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> recordGui = sgGeneral.add(new BoolSetting.Builder()
        .name("record-gui")
        .description("Jedes geoeffnete Menue komplett in coconut/market/gui speichern - klaert die offenen Punkte der GUI-Analyse.")
        .defaultValue(false)
        .build());

    // --- Scan: selbst blaettern (nur lesend)

    private final Setting<Boolean> autoScan = sgScan.add(new BoolSetting.Builder()
        .name("auto-scan")
        .description("Oeffnet /ah und /order selbst und blaettert durch - nur lesen, es wird nichts gekauft. Laeuft nur, wenn du gerade nichts tust, und bricht bei jeder Taste ab.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> scanEvery = sgScan.add(new IntSetting.Builder()
        .name("scan-every")
        .description("Alle so viele Minuten ein Scan. Kuerzer = frischere Preise; max-price-age sollte etwa das Doppelte sein.")
        .defaultValue(3).range(1, 120).sliderRange(1, 30)
        .visible(autoScan::get)
        .build());

    private final Setting<Integer> auctionPages = sgScan.add(new IntSetting.Builder()
        .name("auction-pages")
        .description("So viele Seiten Auktionshaus pro Scan (sortiert nach niedrigstem Preis).")
        .defaultValue(5).range(1, 50).sliderRange(1, 20)
        .visible(autoScan::get)
        .build());

    private final Setting<Integer> orderPages = sgScan.add(new IntSetting.Builder()
        .name("order-pages")
        .description("So viele Seiten Orders pro Scan. 0 = Orders auslassen.")
        .defaultValue(3).range(0, 50).sliderRange(0, 20)
        .visible(autoScan::get)
        .build());

    private final Setting<Integer> clickDelay = sgScan.add(new IntSetting.Builder()
        .name("click-delay")
        .description("Ticks zwischen zwei Klicks beim Blaettern (20 = 1 Sekunde), dazu etwas Streuung.")
        .defaultValue(10).range(4, 60).sliderRange(4, 40)
        .visible(autoScan::get)
        .build());

    private final Setting<Boolean> sortLowest = sgScan.add(new BoolSetting.Builder()
        .name("sort-lowest")
        .description("Vor dem Blaettern die Sortierung auf \"Niedrigster Preis\" stellen - damit erkennt der Trader Verkaeufe am besten.")
        .defaultValue(true)
        .visible(autoScan::get)
        .build());

    // --- Limits

    private final Setting<Integer> maxTotalCapital = sgLimits.add(new IntSetting.Builder()
        .name("max-total-capital")
        .description("Hoechstens so viel % des Guthabens duerfen insgesamt gebunden sein.")
        .defaultValue(60).range(1, 100).sliderRange(5, 100).build());

    private final Setting<Integer> maxItemCapital = sgLimits.add(new IntSetting.Builder()
        .name("max-item-capital")
        .description("Hoechstens so viel % des Guthabens in einem Item.")
        .defaultValue(20).range(1, 100).sliderRange(1, 50).build());

    private final Setting<Double> minProfit = sgLimits.add(new DoubleSetting.Builder()
        .name("min-profit")
        .description("Mindestgewinn eines Trades in $.")
        .defaultValue(500).min(0).noSlider().decimalPlaces(0).build());

    private final Setting<Double> minMargin = sgLimits.add(new DoubleSetting.Builder()
        .name("min-margin")
        .description("Mindestmarge in %.")
        .defaultValue(8).range(0, 500).sliderRange(1, 50).decimalPlaces(1).build());

    private final Setting<Integer> minDemand = sgLimits.add(new IntSetting.Builder()
        .name("min-demand-score")
        .description("Mindest-Nachfrage (0-100).")
        .defaultValue(40).range(0, 100).sliderRange(0, 100).build());

    private final Setting<Integer> maxSellMinutes = sgLimits.add(new IntSetting.Builder()
        .name("max-sell-time")
        .description("Laengste erwartete Verkaufszeit in Minuten.")
        .defaultValue(120).range(5, 10_080).sliderRange(10, 720).build());

    private final Setting<Integer> maxFillMinutes = sgLimits.add(new IntSetting.Builder()
        .name("max-fill-time")
        .description("Laengste erwartete Zeit, bis die eigene Order voll ist, in Minuten.")
        .defaultValue(240).range(5, 10_080).sliderRange(10, 720).build());

    private final Setting<Integer> maxQuantity = sgLimits.add(new IntSetting.Builder()
        .name("max-order-quantity")
        .description("Hoechstmenge pro Order in Stueck.")
        .defaultValue(640).range(1, 1_000_000).sliderRange(64, 6_400).build());

    private final Setting<Double> maxPriceDrop = sgLimits.add(new DoubleSetting.Builder()
        .name("max-price-drop")
        .description("Groesster erwarteter Preisverfall waehrend der Haltedauer in %.")
        .defaultValue(10).range(0, 100).sliderRange(1, 50).decimalPlaces(1).build());

    private final Setting<Integer> minObservations = sgLimits.add(new IntSetting.Builder()
        .name("min-observations")
        .description("So oft muss ein Item mindestens beobachtet sein, bevor gehandelt wird.")
        .defaultValue(5).range(1, 1000).sliderRange(1, 50).build());

    // --- Markttempo: auf HugoSMP aendern sich die Preise laufend

    private final Setting<Integer> maxPriceAge = sgLimits.add(new IntSetting.Builder()
        .name("max-price-age")
        .description("So viele Minuten darf die letzte Beobachtung eines Items alt sein, damit seine Preise als aktuell gelten. Aeltere Preise: warten auf den naechsten Scan statt darauf handeln. Etwa doppelt so lang wie scan-every.")
        .defaultValue(10).range(1, 240).sliderRange(2, 60).build());

    private final Setting<Integer> priceHistory = sgLimits.add(new IntSetting.Builder()
        .name("price-history")
        .description("Ueber so viele Stunden wird der Vergleichspreis und der Trend gerechnet. Kurz halten, wenn sich Preise schnell aendern.")
        .defaultValue(2).range(1, 168).sliderRange(1, 24).build());

    private final Setting<Integer> minObservedMinutes = sgLimits.add(new IntSetting.Builder()
        .name("min-observed")
        .description("So viele Minuten muss ein Item mindestens beobachtet sein, bevor es vorgeschlagen wird.")
        .defaultValue(15).range(1, 1440).sliderRange(5, 120).build());

    // --- Gebuehren (HugoSMP, aus den Menue-Aufnahmen vom 2026-09-25: Knopf "Steuern" beim
    // Einstellen und "Erstellgebuehr" beim Order-Aufgeben)

    private final Setting<Double> listingFee = sgFees.add(new DoubleSetting.Builder()
        .name("listing-fee-percent")
        .description("Einstellgebuehr in % des Angebotspreises - beim Zurueckholen nicht erstattet. HugoSMP: 1 %.")
        .defaultValue(1).range(0, 50).sliderRange(0, 10).decimalPlaces(2).build());

    private final Setting<Double> taxSmall = sgFees.add(new DoubleSetting.Builder()
        .name("sell-tax-small")
        .description("Verkaufssteuer in % fuer Angebote bis $10,000. HugoSMP: 1 %.")
        .defaultValue(1).range(0, 50).sliderRange(0, 10).decimalPlaces(2).build());

    private final Setting<Double> taxMedium = sgFees.add(new DoubleSetting.Builder()
        .name("sell-tax-medium")
        .description("Verkaufssteuer in % fuer Angebote bis $1,000,000. HugoSMP: 2 %.")
        .defaultValue(2).range(0, 50).sliderRange(0, 10).decimalPlaces(2).build());

    private final Setting<Double> taxLarge = sgFees.add(new DoubleSetting.Builder()
        .name("sell-tax-large")
        .description("Verkaufssteuer in % fuer Angebote ueber $1,000,000. HugoSMP: 3 %.")
        .defaultValue(3).range(0, 50).sliderRange(0, 10).decimalPlaces(2).build());

    private final Setting<Double> orderFee = sgFees.add(new DoubleSetting.Builder()
        .name("order-fee")
        .description("Erstellgebuehr auf eine Kauf-Order in % des Orderwerts - beim Abbrechen nicht erstattet. HugoSMP: 1 %.")
        .defaultValue(1).range(0, 50).sliderRange(0, 10).decimalPlaces(2).build());

    private final Setting<Double> sellFee = sgFees.add(new DoubleSetting.Builder()
        .name("sell-fee")
        .description("Zusaetzliche pauschale Gebuehr beim Verkauf in % - auf HugoSMP keine.")
        .defaultValue(0).range(0, 50).sliderRange(0, 20).decimalPlaces(2).build());

    // --- Erweitert

    private final Setting<Double> undercut = sgAdvanced.add(new DoubleSetting.Builder()
        .name("undercut")
        .description("So viel % wird das guenstigste Angebot unterboten.")
        .defaultValue(0.5).range(0, 20).sliderRange(0, 5).decimalPlaces(2).build());

    private final Setting<Double> outbid = sgAdvanced.add(new DoubleSetting.Builder()
        .name("outbid")
        .description("So viel % wird die hoechste Kauf-Order ueberboten.")
        .defaultValue(0.5).range(0, 20).sliderRange(0, 5).decimalPlaces(2).build());

    private final Setting<Integer> cooldown = sgAdvanced.add(new IntSetting.Builder()
        .name("cooldown")
        .description("Sekunden zwischen zwei Aktionen zum selben Item.")
        .defaultValue(60).range(0, 3600).sliderRange(0, 600).build());

    private final Setting<Integer> evaluateEvery = sgAdvanced.add(new IntSetting.Builder()
        .name("evaluate-every")
        .description("Alle so viele Sekunden wird der Markt neu bewertet.")
        .defaultValue(30).range(5, 3600).sliderRange(5, 300).build());

    private final Setting<Integer> lookback = sgAdvanced.add(new IntSetting.Builder()
        .name("lookback")
        .description("Ueber so viele Stunden werden Verkaeufe und Lieferungen gezaehlt (Nachfrage). Preise nutzen den kuerzeren Zeitraum price-history.")
        .defaultValue(24).range(1, 720).sliderRange(1, 168).build());

    private final Setting<Boolean> assumeFirstPage = sgAdvanced.add(new BoolSetting.Builder()
        .name("assume-page-one")
        .description("ANNAHME: Ein frisch geoeffnetes Auktionshaus zeigt Seite 1. Noetig, um Verkaeufe der billigsten Angebote zu erkennen - wird mit dem Recorder bestaetigt.")
        .defaultValue(true)
        .build());

    private final MarketScanner scanner = new MarketScanner();
    private final List<String> chatLines = new ArrayList<>();

    private MarketStore store;
    private MarketEngine engine;
    private long nextEvaluation;
    private boolean warnedLive;
    private String lastStatus;
    private long nextStatus;

    // --- Scan

    /** Erst nach so langer Ruhe (keine Taste, kein Klick) oeffnet der Scan ein Menue (ms). */
    private static final long IDLE_BEFORE_SCAN_MS = 5_000;

    /** Nach Schaden so lange kein Scan - wer kaempft, braucht kein Auktionshaus vor der Nase (ms). */
    private static final long CALM_AFTER_DAMAGE_MS = 15_000;

    private final ActiveScan activeScan = new ActiveScan();
    private long nextScan;
    private long lastInput;
    private long lastHurt;

    /** Recorder: zuletzt gespeicherter Menue-Stand, ohne die Restlaufzeiten. */
    private String lastRecorded;
    private String recordCandidate;
    private int recordStable;

    /** Recorder: zuletzt aufgenommener Bildschirm, der kein Inventar ist (Schild, Buch, Dialog). */
    private Screen lastOther;

    /** Recorder: jeder Platz des offenen Menues, wie er zu Tickende aussah - fuer die Klick-Zeilen. */
    private List<String> slotsBeforeClick = List.of();

    /** Befehle, die Auktionshaus oder Orders frisch oeffnen - {@code /ah}, {@code /ah cryst}, {@code /order ...}. */
    private static final Pattern MARKET_COMMAND = Pattern.compile("(?i)^(ah|auction|auktion|order|orders)(\\s|$)");

    /** Befehle, die im Ablauf nie auftauchen - dort koennte ein Passwort stehen. */
    private static final Pattern PRIVATE_COMMAND = Pattern.compile("(?i)^(login|l|register|reg|changepassword|changepw|cp|email|2fa)(\\s.*)?$");

    public MarketTrader() {
        super(Categories.Macros, "market-trader", "Analysiert Auktionshaus und Orders und zeigt lohnende Trades (Probelauf).",
            "market", "auktion", "ah", "orders", "trading");

        // Handelt im Probelauf nicht - ESC fuers Pausemenue soll die gesammelten Beobachtungen nicht
        // jedes Mal wegwerfen. Der aktive Scan klickt zwar, bricht aber bei jeder Taste (auch ESC)
        // von selbst ab. Mit echtem Handel neu entscheiden.
        stopsOnEscape = false;
    }

    private Path folder() {
        return Coconut.FOLDER.resolve("market");
    }

    @Override
    public void onActivate() {
        store = new MarketStore(folder().resolve("history.tsv"));
        MarketHistory history = new MarketHistory(store::append);
        long now = System.currentTimeMillis();
        try {
            store.load(history, now, lookback.get());
        } catch (IOException e) {
            warning("Verlauf konnte nicht geladen werden: %s", e.getMessage());
        }
        int restored = loadActive(history, now);

        engine = new MarketEngine(history, new TradeExecutor.DryRun(this::announce), this::logDecision);
        // Erste Bewertung erst, wenn es etwas zu sehen gab - sonst meldet sie nur "keine Preise"
        nextEvaluation = now + evaluateEvery.get() * 1000L;
        nextStatus = 0;
        lastStatus = null;
        // Erster Scan bald - aber erst nach ein paar ruhigen Sekunden
        nextScan = now + 10_000;
        lastInput = now;
        lastHurt = 0;
        warnedLive = false;
        lastRecorded = null;
        lastOther = null;
        info("Liest mit, sobald Auktionshaus oder Orders offen sind - selbst oeffnet er nichts. %d Items im Verlauf, %d laufende Angebote wiederhergestellt.",
            history.all().size(), restored);
        if (restored == 0) info("Oeffne /ah (am besten Filter auf \"Niedrigster Preis\") und /order und blaettere ein paar Seiten.");
    }

    // ------------------------------------------------------------------ Laufende Angebote sichern

    private Path activeFile() {
        return folder().resolve("active.tsv");
    }

    /** @return wie viele Angebote und Orders wieder da sind */
    private int loadActive(MarketHistory history, long now) {
        if (!Files.exists(activeFile())) return 0;

        try {
            List<String> lines = Files.readAllLines(activeFile(), StandardCharsets.UTF_8);
            for (String line : lines) history.importActive(line, now, lookback.get());
            return history.exportActive(now).size();
        } catch (IOException e) {
            warning("Laufende Angebote konnten nicht geladen werden: %s", e.getMessage());
            return 0;
        }
    }

    private void saveActive(long now) {
        if (engine == null) return;

        try {
            Files.createDirectories(folder());
            Files.write(activeFile(), engine.history().exportActive(now), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Beim naechsten Mal wird es wieder versucht
        }
    }

    // ------------------------------------------------------------------ Recorder: der Ablauf

    /** Was der Server schickt: Nachrichten, Titel, Menues auf und zu. Kommt vom Netzwerk-Thread. */
    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (!recordGui.get()) return;

        Path gui = folder().resolve("gui");
        switch (event.packet) {
            case GameMessageS2CPacket p -> GuiRecorder.log(gui, (p.overlay() ? "Aktionsleiste: " : "Server: ") + p.content().getString());
            case OverlayMessageS2CPacket p -> GuiRecorder.log(gui, "Aktionsleiste: " + p.text().getString());
            // Dialoge (seit 1.21.6) sind der moderne Weg fuer Eingaben wie Preis oder Menge - komplett festhalten
            case ShowDialogS2CPacket p -> GuiRecorder.log(gui, "Server zeigt Dialog: " + p.dialog().value());
            case TitleS2CPacket p -> GuiRecorder.log(gui, "Titel: " + p.text().getString());
            case SubtitleS2CPacket p -> GuiRecorder.log(gui, "Untertitel: " + p.text().getString());
            case OpenScreenS2CPacket p -> GuiRecorder.log(gui, "Server oeffnet Menue: " + Registries.SCREEN_HANDLER.getId(p.getScreenHandlerType())
                + " \"" + p.getName().getString() + "\" (Sync-ID " + p.getSyncId() + ")");
            case CloseScreenS2CPacket p -> GuiRecorder.log(gui, "Server schliesst das Menue");
            default -> {
            }
        }
    }

    /** Was du tust: Klicks (mit dem angeklickten Knopf), Eingaben, Befehle, Schliessen. */
    @EventHandler
    private void onSend(PacketEvent.Send event) {
        // Der Scanner muss jeden Klick kennen: auf HugoSMP oeffnet jeder Seitenknopf ein neues Menue,
        // und nur so weiss er, dass das neue Menue Seite 2 ist und nicht wieder Seite 1
        if (event.packet instanceof ClickSlotC2SPacket click) scanner.click(click.slot(), System.currentTimeMillis());
        if (event.packet instanceof CloseHandledScreenC2SPacket) scanner.closedByPlayer();
        if (event.packet instanceof CommandExecutionC2SPacket command && MARKET_COMMAND.matcher(command.command()).find()) scanner.commandSent();

        if (!recordGui.get()) return;

        Path gui = folder().resolve("gui");
        switch (event.packet) {
            case ClickSlotC2SPacket p -> {
                // Beschrieben wird der Platz, wie er VOR dem Klick aussah - das Paket geht erst raus,
                // wenn der Client das Item schon aufgenommen hat
                String target = p.slot() >= 0 && p.slot() < slotsBeforeClick.size() ? slotsBeforeClick.get(p.slot()) : "(ausserhalb)";
                GuiRecorder.log(gui, "Klick: Platz " + p.slot() + ", Taste " + p.button() + ", " + p.actionType() + " -> " + target);
            }
            case CustomClickActionC2SPacket p -> GuiRecorder.log(gui, "Du (Dialog): " + p.id() + p.payload().map(n -> " " + n).orElse(""));
            // Was du aufs Schild schreibst - zeigt, welches Schild die Menge und welches den Preis will
            case UpdateSignC2SPacket p -> GuiRecorder.log(gui, "Du (Schild): " + String.join(" | ", p.getText()));
            case CommandExecutionC2SPacket p -> {
                if (!PRIVATE_COMMAND.matcher(p.command()).matches()) GuiRecorder.log(gui, "Du: /" + p.command());
            }
            case ChatMessageC2SPacket p -> GuiRecorder.log(gui, "Du (Chat): " + p.chatMessage());
            case CloseHandledScreenC2SPacket p -> GuiRecorder.log(gui, "Menue geschlossen");
            default -> {
            }
        }
    }

    @Override
    public void onDeactivate() {
        activeScan.abort(mc, "Modul aus");
        saveActive(System.currentTimeMillis());
        if (store != null) store.close();
        store = null;
        engine = null;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || engine == null) return;
        long now = System.currentTimeMillis();

        ParsedPage page = scanner.poll(mc, assumeFirstPage.get(), now);
        if (page != null) {
            // Viele unlesbare Plaetze: der Server zeigt etwas anderes als erwartet - nicht handeln
            if (page.invalid() > 0 && page.invalid() >= page.listings().size() + page.orders().size()) {
                warning("%d Plaetze nicht lesbar - Menue hat sich veraendert? Seite wird verworfen.", page.invalid());
            } else {
                engine.onPage(page);
            }
        }

        if (recordGui.get()) recordIfChanged();

        scanTick(now);

        if (now >= nextEvaluation) {
            nextEvaluation = now + evaluateEvery.get() * 1000L;
            evaluate(now);
        }

        flushChat();
    }

    private void evaluate(long now) {
        MarketConfig config = config();
        if (!dryRun.get() && !warnedLive) {
            warnedLive = true;
            warning("Echter Handel ist noch nicht freigeschaltet - es bleibt beim Probelauf.");
        }

        List<Decision> decisions = engine.evaluate(now, config);
        writeReport(decisions, config);
        if (store != null) store.flush();
        saveActive(now);
        status(decisions, now);
    }

    // ------------------------------------------------------------------ Scan

    /** Jede Taste und jeder Klick von dir: du bist dran - ein laufender Scan hoert sofort auf. */
    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press) return;
        lastInput = System.currentTimeMillis();
        if (activeScan.running()) {
            activeScan.abort(mc, "Taste gedrueckt");
            scanEnded(lastInput);
        }
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action != KeyAction.Press) return;
        lastInput = System.currentTimeMillis();
        if (activeScan.running()) {
            activeScan.abort(mc, "Klick");
            scanEnded(lastInput);
        }
    }

    private void scanTick(long now) {
        if (mc.player.hurtTime > 0) lastHurt = now;

        if (activeScan.running()) {
            activeScan.tick(mc);
            if (!activeScan.running()) scanEnded(now);
            return;
        }

        if (autoScan.get() && now >= nextScan && readyForScan(now)) {
            activeScan.start(mc, new ActiveScan.Plan(auctionPages.get(), orderPages.get(), clickDelay.get(), sortLowest.get()));
        }
    }

    /**
     * Nur wenn du gerade nichts tust: kein Menue offen, kein Tippen, ein paar Sekunden keine
     * Taste, kein Kampf - und kein anderes Makro, das selbst Menues oeffnet.
     */
    private boolean readyForScan(long now) {
        if (mc.currentScreen != null || Utils.typing() || mc.getNetworkHandler() == null) return false;
        if (now - lastInput < IDLE_BEFORE_SCAN_MS || now - lastHurt < CALM_AFTER_DAMAGE_MS) return false;

        if (Modules.isActive(SellMacro.class) || Modules.isActive(HugoAHSeller.class) || Modules.isActive(DonutAHSeller.class)) return false;

        AhFlip flip = Modules.get(AhFlip.class);
        return flip == null || !flip.busy();
    }

    /** Blaettert der Scan gerade selbst? Dann oeffnet der Auktions-Flip nichts. */
    public boolean scanning() {
        return activeScan.running();
    }

    private void scanEnded(long now) {
        nextScan = now + scanEvery.get() * 60_000L;
        String result = activeScan.result();
        appendLog("[SCAN] " + result);
        // Abbrueche melden - ein fertiger Scan steht in der naechsten Status-Zeile
        if (result.startsWith("abgebrochen")) info("Scan %s - naechster in %d min.", result, scanEvery.get());
        else lastStatus = null;   // neuer Stand: die naechste Status-Zeile darf gleich kommen
    }

    /** So oft hoechstens meldet sich der Trader im Chat, wenn sich nichts tut (ms). */
    private static final long STATUS_EVERY_MS = 5 * 60_000;

    /**
     * Ohne Gelegenheit bliebe der Chat sonst stumm, und es saehe aus, als taete das Modul nichts.
     * Gemeldet wird, wenn sich der Stand aendert - hoechstens alle fuenf Minuten.
     */
    private void status(List<Decision> decisions, long now) {
        long buys = decisions.stream().filter(d -> d.action() == Decision.Action.BUY).count();
        if (buys > 0 || !chatSummary.get()) return;   // Gelegenheiten meldet schon der Probelauf

        int items = engine.history().all().size();
        long withPrice = decisions.stream().filter(d -> d.reasons().stream().noneMatch(r -> r.startsWith("No current listings"))).count();

        String text;
        if (items == 0 || withPrice == 0) {
            text = autoScan.get()
                ? String.format(Locale.ROOT, "%d Items bekannt, noch keins mit aktuellen Angeboten - der Scan blaettert, sobald du ein paar Sekunden nichts tust.", items)
                : String.format(Locale.ROOT, "%d Items bekannt, aber keins mit aktuellen Angeboten - oeffne /ah und blaettere ein paar Seiten.", items);
        } else {
            Map<String, Long> reasons = new HashMap<>();
            for (Decision d : decisions) if (!d.reasons().isEmpty()) reasons.merge(d.reasons().getFirst().replaceAll("[0-9$.,%]+", "#"), 1L, Long::sum);
            String top = reasons.entrySet().stream().max(Map.Entry.comparingByValue())
                .map(e -> e.getKey() + " (" + e.getValue() + "x)").orElse("-");
            text = String.format(Locale.ROOT, "%d Items, %d mit aktuellem Preis - noch keine lohnende Gelegenheit. Haeufigster Grund: %s. Details: coconut/market/report.txt",
                items, withPrice, top);
        }

        if (text.equals(lastStatus) && now < nextStatus) return;
        lastStatus = text;
        nextStatus = now + STATUS_EVERY_MS;
        info("%s", text);
    }

    /** Einstellungen in die Konfiguration des Markt-Kerns uebersetzen. Probelauf ist Pflicht. */
    private MarketConfig config() {
        MarketConfig c = new MarketConfig();
        c.dryRun = true;
        c.availableBalance = balance.get();
        c.maxTotalCapitalUsage = maxTotalCapital.get() / 100.0;
        c.maxItemCapitalUsage = maxItemCapital.get() / 100.0;
        c.minProfit = minProfit.get();
        c.minMargin = minMargin.get() / 100.0;
        c.minDemandScore = minDemand.get();
        c.maxExpectedSellTimeHours = maxSellMinutes.get() / 60.0;
        c.maxExpectedFillTimeHours = maxFillMinutes.get() / 60.0;
        c.maxOrderQuantity = maxQuantity.get();
        c.maxPriceDrop = maxPriceDrop.get() / 100.0;
        c.minObservations = minObservations.get();
        c.minObservedHours = minObservedMinutes.get() / 60.0;
        c.maxPriceAgeMinutes = maxPriceAge.get();
        c.priceHistoryHours = priceHistory.get();
        c.sellFeePercent = sellFee.get() / 100.0;
        c.listingFeePercent = listingFee.get() / 100.0;
        c.orderFeePercent = orderFee.get() / 100.0;
        // Stufengrenzen stehen so im Server-Menue "Steuern"
        c.sellTaxLimits = new double[] {10_000, 1_000_000};
        c.sellTaxRates = new double[] {taxSmall.get() / 100.0, taxMedium.get() / 100.0, taxLarge.get() / 100.0};
        c.undercutPercent = undercut.get() / 100.0;
        c.outbidPercent = outbid.get() / 100.0;
        c.actionCooldownSeconds = cooldown.get();
        c.lookbackHours = lookback.get();
        return c;
    }

    // ------------------------------------------------------------------ Ausgaben

    /** Aus dem Dry-Run: in den Chat (gesammelt, im Tick ausgegeben) und ins Log. */
    private void announce(String line) {
        appendLog(line);
        if (chatSummary.get()) chatLines.add(line);
    }

    private void flushChat() {
        for (String line : chatLines) info("%s", line);
        chatLines.clear();
    }

    private void logDecision(String block) {
        appendLog(block);
    }

    private void appendLog(String text) {
        try {
            Files.createDirectories(folder());
            Files.writeString(folder().resolve("decisions.log"), "[" + LocalDateTime.now() + "]\n" + text + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // Log ist Komfort
        }
    }

    /** Die aktuelle Rangliste, bei jeder Bewertung neu. */
    private void writeReport(List<Decision> decisions, MarketConfig config) {
        List<String> out = new ArrayList<>();
        out.add("Markt-Bericht " + LocalDateTime.now() + "  (DRY RUN)");
        out.add(String.format("Guthaben %s, Grenzen: %d%% gesamt, %d%% pro Item, Mindestgewinn %s, Mindestmarge %.1f%%",
            coconut.market.Money.format(config.availableBalance), maxTotalCapital.get(), maxItemCapital.get(),
            coconut.market.Money.format(config.minProfit), config.minMargin * 100));
        out.add(String.format(Locale.ROOT, "Gebuehren: Order %.2f %%, Einstellen %.2f %%, Steuer %.2f/%.2f/%.2f %% (bis $10k / bis $1M / darueber)",
            config.orderFeePercent * 100, config.listingFeePercent * 100,
            config.sellTaxRate(1) * 100, config.sellTaxRate(10_001) * 100, config.sellTaxRate(1_000_001) * 100));
        out.add("");
        for (Decision d : decisions) out.add(d.toLog());

        try {
            Files.createDirectories(folder());
            Files.write(folder().resolve("report.txt"), out, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    /**
     * Jeden neuen Menue-Stand einmal aufnehmen - auch unbekannte Menues, genau die sind gesucht.
     * Die sekuendlich herunterzaehlende Restlaufzeit zaehlt nicht als Aenderung.
     */
    private void recordIfChanged() {
        // Schild, Buch, Dialog: dort will der Server eine Eingabe - einmal pro Bildschirm festhalten
        Screen current = mc.currentScreen;
        slotsBeforeClick = current instanceof HandledScreen<?> handled ? describeSlots(handled) : List.of();

        if (current != null && current != lastOther && asksForInput(current)) {
            lastOther = current;
            Path file = GuiRecorder.recordOther(current, folder().resolve("gui"));
            if (file != null) {
                GuiRecorder.log(folder().resolve("gui"), "Bildschirm offen: " + current.getClass().getSimpleName() + " -> " + file.getFileName());
                info("Bildschirm aufgenommen: %s", file.getFileName());
            }
        }

        if (!(current instanceof HandledScreen<?> screen)) return;

        List<SlotSnapshot> slots = MarketScanner.read(screen);
        String key = System.identityHashCode(screen) + "|" + Objects.hash(screen.getTitle().getString(),
            slots.stream().map(s -> s.slot() + s.itemKey() + s.count() + s.name()
                + s.lore().stream().filter(l -> !l.startsWith("Läuft ab") && !l.startsWith("Laeuft ab")).toList()).toList());

        // Erst aufnehmen, wenn der Server fertig befuellt hat
        if (!key.equals(recordCandidate)) {
            recordCandidate = key;
            recordStable = 0;
            return;
        }
        if (++recordStable != 5 || key.equals(lastRecorded)) return;
        lastRecorded = key;

        Path file = GuiRecorder.record(screen, folder().resolve("gui"));
        if (file != null) {
            GuiRecorder.log(folder().resolve("gui"), "Menue aufgenommen: \"" + screen.getTitle().getString() + "\" -> " + file.getFileName());
            info("Menue aufgenommen: %s", file.getFileName());
        }
    }

    /** Bildschirme, ueber die ein Server Eingaben abfragt - nicht Lade-, Pause- oder Einstellungsbildschirme. */
    private static boolean asksForInput(Screen screen) {
        return screen instanceof AbstractSignEditScreen || screen instanceof BookEditScreen
            || screen instanceof BookScreen || screen instanceof DialogScreen<?>;
    }

    private static List<String> describeSlots(HandledScreen<?> screen) {
        List<String> out = new ArrayList<>(screen.getScreenHandler().slots.size());
        for (int i = 0; i < screen.getScreenHandler().slots.size(); i++) out.add(GuiRecorder.describe(screen, i));
        return out;
    }

    @Override
    public String getInfoString() {
        if (engine == null) return null;
        if (activeScan.running()) return "scannt";
        long buys = engine.lastDecisions().stream().filter(d -> d.action() == Decision.Action.BUY).count();
        return buys > 0 ? buys + " Trades" : engine.history().all().size() + " Items";
    }
}

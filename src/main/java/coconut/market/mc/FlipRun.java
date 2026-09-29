package coconut.market.mc;

import coconut.market.BuyOrder;
import coconut.market.FlipPlanner;
import coconut.market.GuiParser;
import coconut.market.Listing;
import coconut.market.Money;
import coconut.market.OrderPlanner;
import coconut.market.ParsedPage;
import coconut.market.SlotSnapshot;
import coconut.mixin.AbstractSignEditScreenAccessor;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Ein Durchgang des Handels-Makros auf HugoSMP.
 *
 * <ol>
 *   <li><b>Abholen:</b> {@code /order}, Ansicht "Offene Orders" und "Abgeschlossene Orders" -
 *       was an die eigenen Orders geliefert wurde, abholen ("Items abholen: n", Klick auf "Deine
 *       Order"). Die abgeholte Menge wird als Bestand gemerkt: nur sie wird spaeter verkauft,
 *       nie andere eigene Items. Danach die Ansicht zurueck auf "Alle Orders".</li>
 *   <li><b>Je Item, Auktionshaus:</b> {@code /ah <suche>}, Filter "Niedrigster Preis", lesen. Lohnt
 *       ein Sofort-Flip ({@link FlipPlanner}), kaufen. Gekauftes und abgeholter Bestand werden
 *       knapp unter dem billigsten Angebot eingestellt ({@code /ah sell <preis> <menge>}).</li>
 *   <li><b>Je Item, Order:</b> Laeuft keine eigene Order, {@code /order <suche>}, Filter "Am meisten
 *       Geld pro Item", lesen; lohnt es ({@link OrderPlanner}), eine Order knapp ueber der besten
 *       aufgeben: "Order erstellen" -> Item waehlen -> zwei Schilder (Menge, Preis) -> Bestaetigung
 *       pruefen -> "Order aufgeben".</li>
 * </ol>
 *
 * <p>Welches Schild die Menge und welches den Preis will, steht (vermutlich) auf dem Schild; sonst
 * wird geraten. Das ist ungefaehrlich: die Bestaetigung zeigt "Anzahl" und "Preis pro Stueck", und
 * nur wenn beide stimmen, wird die Order aufgegeben. Sind sie vertauscht, wird abgebrochen und
 * beim naechsten Mal andersherum geschrieben.
 *
 * <p>Belegt durch Aufnahmen: Suche per Befehl, Filter, Order erstellen bis zur Bestaetigung,
 * "Deine Order" mit "Items abholen", die Ansichten von "Deine Orders", {@code /ah sell}.
 * <b>ANNAHMEN</b> (noch nie gesehen): das Bestaetigungs-Menue beim Kauf im Auktionshaus, was ein
 * Klick auf "Deine Order" genau tut, der Text auf den Order-Schildern. Jedes Menue an diesen
 * Stellen wird deshalb nach {@code coconut/market/gui/} gespeichert.
 *
 * <p>Alles Unerwartete beim Kaufen oder Order-Aufgeben beendet den Durchgang mit
 * {@link Outcome#STOP} - dann soll das Modul nicht blind weitermachen. Beim Abholen und Einstellen
 * wird nur uebersprungen: dabei geht kein Geld weg.
 */
public final class FlipRun {
    private static final int STABLE_TICKS = 3;
    private static final int MENU_TIMEOUT = 100;
    private static final int SEARCH_TIMEOUT = 100;
    private static final int ARRIVAL_TIMEOUT = 100;
    /** Die Antwort auf /ah sell kam im Log nach 0,1-0,25 s. */
    private static final int SELL_TIMEOUT = 40;

    /**
     * Pause zwischen zwei {@code /ah sell} (Ticks). HugoSMP verschluckt ein zweites /ah sell kurz nach
     * dem ersten ohne jede Meldung (Log 2026-09-29: 0,35 s danach - keine Antwort; 2,85 s ging immer).
     * Die genaue Sperre ist unbekannt - die Pause wird gelernt: bleibt eine Antwort aus, wird sie
     * laenger, nach vielen glatten Verkaeufen wieder etwas kuerzer. Sie steht in flip-memory.tsv.
     */
    public static final int SELL_GAP_START = 20;
    private static final int SELL_GAP_MIN = 10;
    private static final int SELL_GAP_MAX = 60;
    private static final int SELL_GAP_STEP = 10;
    private static final int SELL_STREAK_TO_SHORTEN = 15;
    private static final int COLLECT_TIMEOUT = 60;
    private static final int PLACED_TIMEOUT = 80;
    private static final int AFTER_CLOSE = 3;
    private static final int MAX_FILTER_CLICKS = 4;
    private static final int MAX_VIEW_CLICKS = 6;
    private static final int MAX_COLLECT_CLICKS = 12;

    private static final String VIEW_OPEN = "offene orders";
    private static final String VIEW_DONE = "abgeschlossene orders";
    private static final String VIEW_ALL = "alle orders";

    private static final Pattern AMOUNT_LINE = Pattern.compile("^Anzahl:\\s*([\\d.,]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIT_LINE = Pattern.compile("^Preis pro St(?:ü|ue)ck:\\s*(\\$?\\s*[\\d.,]+\\s*[kKmMbB]?)", Pattern.CASE_INSENSITIVE);

    private enum Phase {
        IDLE,
        COLLECT_OPEN, COLLECT_VIEW, COLLECT_EDIT, COLLECT_WAIT, COLLECT_PAGES, COLLECT_TAKE,
        AH_COUNT, AH_SEARCH, BUY_CLICKED, BUY_CONFIRMED,
        SELL_CLOSE, SELL_HOLD, SELL_SENT,
        ORDER_SEARCH, CREATE_PICK, CREATE_ENCHANT, CREATE_SEARCH_SIGN, CREATE_SIGN, CREATE_CONFIRM, CREATE_PLACED,
        CANCEL_OPEN, CANCEL_VIEW, CANCEL_EDIT, CANCEL_WAIT
    }

    /** So lange (ms) nach einem Storno fuer dasselbe Item nicht noch einmal - sonst Wettbieten mit Gebuehren. */
    private static final long CANCEL_COOLDOWN_MS = 10 * 60_000;

    /** So viele Seiten Auktionshaus hoechstens, wenn auf der ersten zu wenig von der Ware liegt. */
    private static final int MAX_AH_PAGES = 3;

    /** So oft wird eine Order-Suche versucht, die nicht antwortet. */
    private static final int ORDER_SEARCH_TRIES = 4;

    public enum Outcome { RUNNING, DONE, STOP }

    /** Was ein Durchgang tun soll. */
    public record Plan(List<ItemSpec> items, boolean live, boolean orders, FlipPlanner.Limits limits, int clickDelayTicks,
                       int maxAuctions, int perItem, int perAuction) {}

    /** Ein Angebot, das eingestellt werden soll; {@code fromStock}: aus abgeholten Order-Lieferungen. */
    private record SellJob(String key, int amount, long price, boolean fromStock) {}

    /** Was der Durchgang ueber sich hinaus merken muss: Bestand und Schild-Reihenfolge. */
    public interface Memory {
        Map<String, Integer> stock();

        boolean priceSignFirst();

        void setPriceSignFirst(boolean value);

        /** Gelernte Pause zwischen zwei /ah sell (Ticks). */
        int sellGap();

        void setSellGap(int ticks);

        void save();
    }

    private final Random random = new Random();
    private final Consumer<String> say;

    /** Nur ins Log, nicht in den Chat. */
    private final Consumer<String> note;
    private final Path guiFolder;
    private final Memory memory;

    private Phase phase = Phase.IDLE;
    private Outcome outcome = Outcome.DONE;
    private Plan plan;
    private double budgetLeft;
    private double spent;
    private double expectedProfit;

    // Menue-Warten
    private Screen screen;
    private Screen awaitingReplacementOf;
    private int signature;
    private int stable;
    private int wait;
    private int timeout;
    private int clicks;

    // Abholen
    private final List<String> views = new ArrayList<>();
    private final Set<String> openOrders = new HashSet<>();
    private boolean ordersKnown;
    private String collectKey;
    private int collectBefore;
    private int collectClicks;
    private Screen collectScreen;

    // Je Item
    private int itemIndex;
    private ItemSpec item;
    private String key;
    private List<String> queries = List.of();
    private int queryIndex;
    private List<Listing> auctions = List.of();
    private final List<FlipPlanner.Offer> ahOffers = new ArrayList<>();
    private int ahPages;
    private String lastAhPage;
    private double cheapestOther = -1;

    // Kaufen und Verkaufen
    private FlipPlanner.Plan buying;
    private int countBefore;
    private final Deque<SellJob> sells = new ArrayDeque<>();
    private SellJob selling;
    private int sellAmount;
    private int sellRetries;

    // Order
    private OrderPlanner.Plan ordering;
    private boolean pickSearched;
    private int pickPages;
    private String lastPickPage;

    /** So viele Seiten Suchtreffer in der Item-Auswahl hoechstens. */
    private static final int MAX_PICK_PAGES = 3;
    private int signIndex;
    private boolean chatOrderCreated;

    /** So lange wurde schon auf den Text eines leeren Schilds gewartet (Ticks). */
    private int signWaited;

    /** Ein Befehl, der rausgeht, sobald das Menue ein paar Ticks zu ist. */
    private String pendingCommand;
    private int pendingDelay;

    /** Wann zuletzt ein Befehl rausging (ms) - Server-Meldungen kurz danach kommen ins Log. */
    private long lastCommandAt;

    /** Versuche fuer die Order-Suche des aktuellen Items. */
    private int orderTry;

    /** Eigene laufende Angebote im Auktionshaus - gezaehlt am Anfang, dann mitgezaehlt. */
    private int activeAuctions;
    private int countPages;
    private String lastCountPage;
    private boolean countRestore;

    /** Klicks, um eine umgestellte Ansicht ("Deine Auktionen/Orders") zurueckzuschalten. */
    private int viewClicks;

    /** Eigene offene Orders aus "Offene Orders" (Item-Schluessel -> Order). */
    private final Map<String, GuiParser.OwnOrder> ownOpen = new java.util.HashMap<>();

    /** "Offene Orders" wurde in dieser Sitzung schon einmal aufgenommen. */
    private boolean ownViewRecorded;

    /** Verzauberungs-Auswahl beim Order-Erstellen (Rechtsklick aufs Item). */
    private final Set<String> enchantClicked = new HashSet<>();
    private int enchantClicks;
    private int enchantPages;
    private String lastEnchantPage;
    private boolean enchantRecorded;

    /** Abholseiten: wie viel von der Ware gebraucht wird, wie viel die Order bereithaelt. */
    private int collectNeed;
    private long collectAvailable;
    private int collectTakes;
    private int collectLast;
    private boolean pagesRecorded;
    private boolean collectBackTried;
    private int backHops;

    /** Glatte /ah sell am Stueck - nach genug davon wird die Pause kuerzer. */
    private int sellStreak;
    private long lastSellAt;

    /** Reihenfolge der Waren in diesem Durchgang: mit Bestand zuerst, damit er schnell verkauft wird. */
    private List<ItemSpec> order = List.of();

    /** In diesem Durchgang schon abgeholt (oder bewusst liegen gelassen) - nicht noch einmal. */
    private final Set<String> collectDone = new HashSet<>();

    // Stornieren
    private String cancelKey;
    private boolean cancelClicked;
    private boolean cancelConfirmed;
    private boolean cancelRestore;
    private boolean cancelChat;
    private final Map<String, Long> cancelledAt = new java.util.HashMap<>();

    private int previousSlot = -1;

    public FlipRun(Consumer<String> say, Consumer<String> note, Path guiFolder, Memory memory) {
        this.say = say;
        this.note = note;
        this.guiFolder = guiFolder;
        this.memory = memory;
    }

    public boolean running() {
        return phase != Phase.IDLE;
    }

    public Outcome outcome() {
        return outcome;
    }

    public double spent() {
        return spent;
    }

    public double expectedProfit() {
        return expectedProfit;
    }

    public void start(MinecraftClient mc, Plan plan, double budgetLeft) {
        this.plan = plan;
        this.budgetLeft = budgetLeft;
        spent = 0;
        expectedProfit = 0;
        outcome = Outcome.RUNNING;
        itemIndex = -1;
        sells.clear();
        openOrders.clear();
        ownOpen.clear();
        ordersKnown = false;
        previousSlot = mc.player.getInventory().getSelectedSlot();

        views.clear();
        views.add(VIEW_OPEN);
        views.add(VIEW_DONE);
        views.add(VIEW_ALL);
        collectClicks = 0;
        collectDone.clear();
        clicks = 0;
        command(mc, "order", Phase.COLLECT_OPEN);
    }

    /** Server-Nachricht (vom Modul, im Spiel-Thread). */
    public void onChat(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (phase == Phase.CREATE_PLACED && lower.contains("order erstellt")) chatOrderCreated = true;
        if (cancelKey != null && (lower.contains("storniert") || lower.contains("abgebrochen"))) cancelChat = true;
    }

    /** Ging gerade (vor weniger als 5 s) ein Befehl raus? Dann ist die naechste Server-Meldung vermutlich die Antwort. */
    public boolean recentlyCommanded() {
        return running() && System.currentTimeMillis() - lastCommandAt < 5_000;
    }

    /** Abbrechen, weil du etwas tust - ein offenes Menue oder Schild wird geschlossen. */
    public void abort(MinecraftClient mc, String why) {
        if (phase == Phase.IDLE) return;

        if (!sells.isEmpty() || selling != null || phase == Phase.BUY_CONFIRMED) {
            say.accept("Abgebrochen (" + why + ") - gekaufte oder abgeholte Ware liegt noch im Inventar.");
        } else {
            say.accept("Abgebrochen: " + why);
        }
        closeAny(mc);
        finish(mc, Outcome.DONE);
    }

    // ------------------------------------------------------------------ Takt

    public void tick(MinecraftClient mc) {
        if (phase == Phase.IDLE || mc.player == null || mc.interactionManager == null || mc.getNetworkHandler() == null) return;

        Screen current = mc.currentScreen;
        boolean signPhase = phase == Phase.CREATE_SIGN || phase == Phase.CREATE_SEARCH_SIGN;
        if (current != null && !(current instanceof HandledScreen<?>) && !(signPhase && current instanceof AbstractSignEditScreen)) {
            abort(mc, "anderes Fenster offen");
            return;
        }

        if (sendPending(mc)) return;

        switch (phase) {
            case BUY_CONFIRMED -> {
                waitForArrival(mc);
                return;
            }
            case COLLECT_WAIT -> {
                waitForCollect(mc);
                return;
            }
            case COLLECT_TAKE -> {
                waitForTake(mc);
                return;
            }
            case SELL_CLOSE -> {
                if (--wait <= 0) hold(mc);
                return;
            }
            case SELL_HOLD -> {
                if (--wait <= 0) sell(mc);
                return;
            }
            case SELL_SENT -> {
                waitForSale(mc);
                return;
            }
            case CREATE_PLACED -> {
                waitForPlaced(mc);
                return;
            }
            default -> {
            }
        }

        if (phase == Phase.BUY_CLICKED && arrived(mc)) {
            bought(mc);
            return;
        }

        // Schild: kurz stehen lassen (der Server schreibt seinen Hinweis drauf), dann ausfuellen
        if (signPhase && current instanceof AbstractSignEditScreen sign) {
            if (sign != screen) {
                screen = sign;
                wait = 8;
                signWaited = 0;
                return;
            }
            if (--wait > 0) return;
            // Der Hinweis des Servers kommt manchmal erst nach dem Oeffnen - bei leerem Schild noch etwas warten
            if (Arrays.stream(((AbstractSignEditScreenAccessor) sign).coconut$getMessages()).allMatch(l -> l == null || l.isBlank())
                && ++signWaited < 20) return;
            if (phase == Phase.CREATE_SEARCH_SIGN) searchSign(mc, sign);
            else orderSign(mc, sign);
            return;
        }

        if (!(current instanceof HandledScreen<?> handled) || current == awaitingReplacementOf) {
            if (--timeout > 0) return;
            timedOut(mc);
            return;
        }

        if (handled != screen) {
            screen = handled;
            awaitingReplacementOf = null;
            signature = 0;
            stable = 0;
            wait = plan.clickDelayTicks() + random.nextInt(Math.max(1, plan.clickDelayTicks() / 2 + 1));
            return;
        }

        int now = ItemRecognizer.menu(handled).hashCode();
        if (now != signature) {
            signature = now;
            stable = 0;
            return;
        }
        boolean settled = ++stable >= STABLE_TICKS;
        if (--wait > 0 || !settled) return;

        switch (phase) {
            case COLLECT_OPEN, COLLECT_VIEW -> collectView(mc, handled);
            case AH_SEARCH -> ahMenu(mc, handled);
            case BUY_CLICKED -> buyConfirm(mc, handled);
            case ORDER_SEARCH -> orderMenu(mc, handled);
            case CREATE_PICK -> pick(mc, handled);
            case CREATE_ENCHANT -> pickEnchantments(mc, handled);
            case CREATE_CONFIRM -> orderConfirm(mc, handled);
            case CANCEL_OPEN, CANCEL_VIEW -> cancelView(mc, handled);
            case CANCEL_WAIT -> cancelAfterClick(mc, handled);
            case AH_COUNT -> countAuctions(mc, handled);
            case COLLECT_EDIT -> collectEdit(mc, handled);
            case COLLECT_PAGES -> collectPages(mc, handled);
            case CANCEL_EDIT -> cancelEdit(mc, handled);
            default -> {
            }
        }
    }

    /** Kein (neues) Menue in der erwarteten Zeit. */
    private void timedOut(MinecraftClient mc) {
        switch (phase) {
            case COLLECT_OPEN, COLLECT_VIEW -> {
                say.accept("Abholen uebersprungen: kein Order-Menue.");
                startItems(mc);
            }
            case COLLECT_PAGES -> {
                if (count(mc, collectKey) > collectBefore) {
                    collected(mc);
                } else {
                    say.accept("Abholseiten: keine Seite geoeffnet - uebersprungen.");
                    collectDone.add(collectKey);
                    clicks = 0;
                    command(mc, "order", Phase.COLLECT_VIEW);
                }
            }
            case COLLECT_EDIT -> {
                // Kein "Order bearbeiten" - vielleicht kam die Ware direkt
                if (count(mc, collectKey) > collectBefore) {
                    collected(mc);
                } else {
                    say.accept("Abholen: nach dem Klick auf \"Deine Order\" kam nichts - uebersprungen.");
                    startItems(mc);
                }
            }
            case AH_SEARCH -> {
                // Suche ohne Treffer: der Server oeffnet dann kein Menue
                if (queryIndex + 1 < queries.size()) {
                    queryIndex++;
                    resetAuctionPages();
                    command(mc, "ah " + queries.get(queryIndex), Phase.AH_SEARCH);
                } else {
                    // Ohne Angebote kein Wiederverkaufspreis - dann auch keine Order
                    say.accept(name() + ": kein Menue auf /ah " + String.join(", /ah ", queries)
                        + " - vermutlich gerade keine Angebote. Uebersprungen.");
                    nextItem(mc);
                }
            }
            case ORDER_SEARCH -> {
                // Der Server verschluckt die Order-Suche manchmal (2026-09-28 22:22: dreimal kein
                // Menue, um 22:11 auf denselben Befehl schon). Also nach einer Pause noch einmal,
                // dann mit den anderen Suchbegriffen.
                if (++orderTry < ORDER_SEARCH_TRIES) {
                    String q = orderTry == 1 ? orderQuery(0) : orderQuery(orderTry - 1);
                    say.accept(name() + ": keine Order-Liste - neuer Versuch mit /order " + q);
                    command(mc, "order " + q, Phase.ORDER_SEARCH, 30);
                    return;
                }
                // Ohne sichtbare Order-Liste wissen wir nicht, was die anderen zahlen. Frueher galt
                // "kein Menue = keine Konkurrenz" - am 2026-09-28 kam das Menue nur zu spaet, und die
                // Order landete bei $707k statt ueber der besten ($850k): sie wird nie beliefert.
                say.accept(name() + ": keine Order-Liste zu sehen - ohne Vergleich keine Order.");
                nextItem(mc);
            }
            case AH_COUNT -> {
                say.accept("Laufende Auktionen nicht zaehlbar - das Limit zaehlt nur die Angebote dieses Durchgangs.");
                activeAuctions = 0;
                beginItems(mc);
            }
            case CANCEL_OPEN, CANCEL_VIEW, CANCEL_EDIT, CANCEL_WAIT -> {
                say.accept(name() + ": Stornieren kam nicht weiter (" + phase + ") - Order bleibt.");
                endCancel(mc);
            }
            case BUY_CLICKED -> stop(mc, "nach dem Klick aufs Angebot kam kein Menue und keine Ware - nichts gekauft.");
            case CREATE_PICK, CREATE_ENCHANT, CREATE_SIGN, CREATE_SEARCH_SIGN -> {
                say.accept(name() + ": Order-Erstellen kam nicht weiter (" + phase + ") - abgebrochen, nichts aufgegeben.");
                closeAny(mc);
                nextItem(mc);
            }
            case CREATE_CONFIRM -> stop(mc, "nach den Schildern kam keine Bestaetigung - pruefe /order, ob eine Order entstanden ist.");
            default -> stop(mc, "der Server hat kein Menue geoeffnet (" + phase + ").");
        }
    }

    // ------------------------------------------------------------------ 1. Abholen

    private void collectView(MinecraftClient mc, HandledScreen<?> handled) {
        String target = views.getFirst();
        Slot button = findButton(handled, "deine orders");
        if (button == null && collectBackTried) {
            // "Zurueck" fuehrte nicht in die Liste (etwa von den Abholseiten erst ins Order-Menue): noch
            // einmal zurueck, danach per Befehl
            collectBackTried = false;
            if (++backHops <= 2) backToOrders(mc);
            else command(mc, "order", Phase.COLLECT_VIEW);
            return;
        }
        collectBackTried = false;
        backHops = 0;
        if (button == null) {
            record(handled);
            say.accept("Abholen uebersprungen: Knopf \"Deine Orders\" nicht gefunden.");
            startItems(mc);
            return;
        }

        String shown = GuiParser.marked(snapshot(button).lore()).toLowerCase(Locale.ROOT);
        if (!shown.equals(target)) {
            if (++clicks > MAX_VIEW_CLICKS) {
                say.accept("Abholen uebersprungen: Ansicht \"" + target + "\" nicht erreicht.");
                startItems(mc);
                return;
            }
            phase = Phase.COLLECT_VIEW;
            click(mc, handled, button, 0);
            return;
        }
        clicks = 0;

        if (target.equals(VIEW_ALL)) {
            ordersKnown = true;
            say.accept(openOrders.isEmpty() ? "Abholen: keine eigene offene Order."
                : "Abholen fertig - offene eigene Orders: " + String.join(", ", openOrders));
            startItems(mc);
            return;
        }

        List<GuiParser.OwnOrder> own = new ArrayList<>();
        for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
            GuiParser.OwnOrder o = GuiParser.parseOwnOrder(s);
            if (o != null) own.add(o);
        }
        if (target.equals(VIEW_OPEN)) {
            for (GuiParser.OwnOrder o : own) {
                if (o.delivered() >= o.target()) continue;
                openOrders.add(o.itemKey());
                ownOpen.put(o.itemKey(), o);
            }
            // Wie eigene Orders hier genau aussehen, ist noch nicht belegt - einmal pro Sitzung festhalten
            if (!ownViewRecorded) {
                ownViewRecorded = true;
                record(handled);
            }
        }

        for (GuiParser.OwnOrder o : own) {
            if (o.toCollect() <= 0 || collectDone.contains(o.itemKey())) continue;
            if (collectClicks >= MAX_COLLECT_CLICKS) break;
            int need = collectNeed(mc, o.itemKey());
            if (need <= 0) {
                collectDone.add(o.itemKey());
                note.accept("Abholen: " + o.itemKey() + " - genug im Inventar fuer diesen Durchgang, Rest bleibt in der Order.");
                continue;
            }
            if (freeSlots(mc) < 1) {
                say.accept("Inventar voll - Abholen spaeter.");
                break;
            }
            collectClicks++;
            collectNeed = need;
            collectAvailable = o.toCollect();
            collectKey = o.itemKey();
            collectBefore = count(mc, collectKey);
            collectScreen = handled;
            // Belegt 2026-09-28: der Klick oeffnet "Order bearbeiten" (Items abholen, Order abbrechen)
            phase = Phase.COLLECT_EDIT;
            click(mc, handled, handled.getScreenHandler().getSlot(o.slot()), 0);
            return;
        }

        // Diese Ansicht ist fertig - weiter zur naechsten
        views.removeFirst();
        phase = Phase.COLLECT_VIEW;
        collectView(mc, handled);
    }

    /** "Order bearbeiten": 0 Zurueck, 3 die Order, 5 "Items abholen", 6 "Abholseiten", 8 "Order abbrechen". */
    private void collectEdit(MinecraftClient mc, HandledScreen<?> handled) {
        if (count(mc, collectKey) > collectBefore) {
            collected(mc);
            return;
        }
        // Liegt mehr bereit als gebraucht wird, nur so viel ueber die Abholseiten holen - sonst waere
        // das Inventar voll mit einer Sorte (Nutzer 2026-09-29)
        Slot pages = findButton(handled, "abholseiten");
        if (pages != null && collectAvailable > collectNeed) {
            collectTakes = 0;
            collectLast = count(mc, collectKey);
            phase = Phase.COLLECT_PAGES;
            click(mc, handled, pages, 0);
            return;
        }
        Slot take = findButton(handled, "items abholen");
        if (take == null) {
            record(handled);
            say.accept("Abholen: kein Knopf \"Items abholen\" - aufgenommen in coconut/market/gui, uebersprungen.");
            startItems(mc);
            return;
        }
        phase = Phase.COLLECT_WAIT;
        timeout = COLLECT_TIMEOUT;
        clickRaw(mc, handled, take, 0);
    }

    private void waitForCollect(MinecraftClient mc) {
        if (count(mc, collectKey) > collectBefore) {
            collected(mc);
            return;
        }
        if (--timeout > 0) return;

        if (mc.currentScreen instanceof HandledScreen<?> h) record(h);
        say.accept("Abholen: \"Items abholen\" hat nichts ins Inventar gebracht (voll?) - uebersprungen.");
        startItems(mc);
    }

    /**
     * Abholseiten (Bild vom Nutzer 2026-09-29): oben die abholbaren Items, unten Knoepfe. Ein Klick
     * auf ein Item holt es - so lange, bis genug da ist. Wie genau der Server den Klick behandelt
     * (direkt ins Inventar oder erst auf den Mauszeiger), ist nicht belegt; beides wird abgefangen.
     */
    private void collectPages(MinecraftClient mc, HandledScreen<?> handled) {
        if (!pagesRecorded) {
            pagesRecorded = true;
            record(handled);
        }
        int got = count(mc, collectKey) - collectBefore;
        if (got >= collectNeed) {
            collected(mc);
            return;
        }

        int menuSize = handled.getScreenHandler().slots.size() - 36;
        Slot item = null;
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            // Die unterste Reihe sind Knoepfe (Zurueck, Seiten, Droppen)
            if (menuSize > 9 && slot.id >= menuSize - 9) continue;
            if (collectKey.equals(ItemRecognizer.key(slot.getStack())) && ItemRecognizer.tradeable(slot.getStack())) {
                item = slot;
                break;
            }
        }
        if (item == null || freeSlots(mc) < 1 || ++collectTakes > collectNeed + 5) {
            if (item == null) note.accept("Abholseiten: keine " + collectKey + " mehr auf dieser Seite.");
            else if (freeSlots(mc) < 1) say.accept("Inventar voll - Abholen spaeter.");
            if (got > 0) {
                collected(mc);
            } else {
                record(handled);
                say.accept("Abholseiten: nichts geholt - uebersprungen (Seite liegt in coconut/market/gui).");
                collectDone.add(collectKey);
                clicks = 0;
                command(mc, "order", Phase.COLLECT_VIEW);
            }
            return;
        }

        collectLast = count(mc, collectKey);
        phase = Phase.COLLECT_TAKE;
        timeout = COLLECT_TIMEOUT;
        clickRaw(mc, handled, item, 0);
    }

    /** Nach dem Klick auf ein Item der Abholseite: landet es auf dem Mauszeiger, in einen freien Platz legen. */
    private void waitForTake(MinecraftClient mc) {
        if (mc.currentScreen instanceof HandledScreen<?> handled) {
            ItemStack cursor = handled.getScreenHandler().getCursorStack();
            if (!cursor.isEmpty() && collectKey.equals(ItemRecognizer.key(cursor))) {
                for (Slot slot : handled.getScreenHandler().slots) {
                    if (slot.inventory instanceof PlayerInventory && slot.getIndex() < 36 && slot.getStack().isEmpty()) {
                        clickRaw(mc, handled, slot, 0);
                        break;
                    }
                }
                return;
            }
        }
        if (count(mc, collectKey) > collectLast) {
            // Seite neu lesen, dann das naechste Item
            phase = Phase.COLLECT_PAGES;
            screen = null;
            awaitingReplacementOf = null;
            timeout = MENU_TIMEOUT;
            return;
        }
        if (--timeout > 0) return;

        if (mc.currentScreen instanceof HandledScreen<?> h) record(h);
        if (count(mc, collectKey) > collectBefore) {
            collected(mc);
            return;
        }
        say.accept("Abholseiten: Klick auf die Ware hat nichts ins Inventar gebracht - uebersprungen.");
        collectDone.add(collectKey);
        clicks = 0;
        command(mc, "order", Phase.COLLECT_VIEW);
    }

    /**
     * Zurueck zur Order-Liste: erst ueber "Zurueck" im offenen Menue (spart Schliessen + Befehl);
     * landet das nicht in der Liste, geht collectView auf /order.
     */
    private void backToOrders(MinecraftClient mc) {
        if (mc.currentScreen instanceof HandledScreen<?> handled) {
            Slot back = findButton(handled, "zurück");
            if (back == null) back = findButton(handled, "zurueck");
            if (back != null) {
                collectBackTried = true;
                phase = Phase.COLLECT_VIEW;
                click(mc, handled, back, 0);
                return;
            }
        }
        command(mc, "order", Phase.COLLECT_VIEW);
    }

    /** So viel von der Ware, wie dieser Durchgang einstellen kann ({@code per-item} x {@code per-auction}), abzueglich Lager im Inventar. */
    private int collectNeed(MinecraftClient mc, String itemKey) {
        int max = 64;
        for (ItemSpec spec : plan.items()) if (spec.key().equals(itemKey)) max = spec.maxCount();
        int perListing = Math.max(1, Math.min(max, plan.perAuction()));
        int have = Math.min(memory.stock().getOrDefault(itemKey, 0), count(mc, itemKey));
        return plan.perItem() * perListing - have;
    }

    /** Ware ist da: als Bestand merken, dann zurueck in die Liste - dort kann noch mehr abzuholen sein. */
    private void collected(MinecraftClient mc) {
        collectDone.add(collectKey);
        int got = count(mc, collectKey) - collectBefore;
        memory.stock().merge(collectKey, got, Integer::sum);
        memory.save();
        say.accept(String.format(Locale.ROOT, "Abgeholt: %dx %s.", got, collectKey));
        clicks = 0;
        backToOrders(mc);
    }

    // ------------------------------------------------------------------ 2. Auktionshaus

    /** Nach dem Abholen: erst die eigenen laufenden Angebote zaehlen (fuer max-auctions), dann die Waren. */
    private void startItems(MinecraftClient mc) {
        activeAuctions = 0;
        countPages = 0;
        lastCountPage = null;
        countRestore = false;
        clicks = 0;
        command(mc, "ah", Phase.AH_COUNT);
    }

    /**
     * Auktionshaus -> "Deine Auktionen" bis "Laufende Auktionen", belegte Plaetze zaehlen (bis zu 3
     * Seiten), dann zurueck auf "Alle Auktionen anzeigen" (belegt 2026-09-25, Knopf 52).
     */
    private void countAuctions(MinecraftClient mc, HandledScreen<?> handled) {
        Slot view = findButton(handled, "deine auktionen");
        if (view == null) {
            say.accept("Laufende Auktionen nicht zaehlbar (Knopf fehlt) - das Limit zaehlt nur diesen Durchgang.");
            beginItems(mc);
            return;
        }
        String shown = GuiParser.marked(snapshot(view).lore()).toLowerCase(Locale.ROOT);

        if (!countRestore) {
            if (!shown.startsWith("laufende")) {
                if (++clicks > MAX_VIEW_CLICKS) {
                    say.accept("Ansicht \"Laufende Auktionen\" nicht erreicht - das Limit zaehlt nur diesen Durchgang.");
                    countRestore = true;
                    clicks = 0;
                } else {
                    click(mc, handled, view, 0);
                    return;
                }
            } else {
                List<SlotSnapshot> page = new ArrayList<>();
                for (SlotSnapshot s : ItemRecognizer.menu(handled)) if (s.slot() < 45) page.add(s);
                String signature = page.toString();
                if (!signature.equals(lastCountPage)) {
                    activeAuctions += page.size();
                    lastCountPage = signature;
                    countPages++;
                }
                Slot next = findButton(handled, "nächste seite");
                if (next == null) next = findButton(handled, "naechste seite");
                if (page.size() >= 45 && next != null && countPages < MAX_AH_PAGES) {
                    click(mc, handled, next, 0);
                    return;
                }
                note.accept("Laufende eigene Auktionen: " + activeAuctions);
                countRestore = true;
                clicks = 0;
            }
        }

        if (!shown.startsWith("alle")) {
            if (++clicks <= MAX_VIEW_CLICKS) {
                click(mc, handled, view, 0);
                return;
            }
        }
        beginItems(mc);
    }

    /** Kein Platz mehr fuer ein weiteres eigenes Angebot? */
    private boolean auctionsFull() {
        return plan.maxAuctions() > 0 && activeAuctions >= plan.maxAuctions();
    }

    private void beginItems(MinecraftClient mc) {
        List<ItemSpec> sorted = new ArrayList<>(plan.items());
        sorted.sort(java.util.Comparator.comparingInt((ItemSpec s) -> Math.min(memory.stock().getOrDefault(s.key(), 0), count(mc, s.key())) > 0 ? 0 : 1));
        order = sorted;
        if (auctionsFull()) {
            say.accept(String.format(Locale.ROOT, "%d eigene Angebote laufen (Limit %d) - diesmal wird nichts eingestellt.",
                activeAuctions, plan.maxAuctions()));
        }
        itemIndex = -1;
        nextItem(mc);
    }

    private void nextItem(MinecraftClient mc) {
        itemIndex++;
        buying = null;
        ordering = null;
        if (itemIndex >= order.size()) {
            closeAny(mc);
            finish(mc, Outcome.DONE);
            return;
        }

        item = order.get(itemIndex);
        key = item.key();
        queries = item.queries();
        viewClicks = 0;
        resetAuctionPages();
        queryIndex = 0;
        auctions = List.of();
        cheapestOther = -1;
        clicks = 0;
        command(mc, "ah " + queries.getFirst(), Phase.AH_SEARCH);
    }

    private void ahMenu(MinecraftClient mc, HandledScreen<?> handled) {
        Slot filter = findButton(handled, "filter");
        ParsedPage.Sort sort = filter == null ? ParsedPage.Sort.UNKNOWN : GuiParser.readSort(snapshot(filter).lore());
        if (filter != null && sort != ParsedPage.Sort.UNKNOWN && sort != ParsedPage.Sort.LOWEST_PRICE && clicks < MAX_FILTER_CLICKS) {
            clicks++;
            click(mc, handled, filter, 0);
            return;
        }

        List<SlotSnapshot> slots = ItemRecognizer.menu(handled);
        long now = System.currentTimeMillis();
        if (GuiParser.parse(slots, now).kind() == ParsedPage.Kind.OWN) {
            // Ansicht steht auf "Deine Auktionen" (auch von Hand umgestellt) - zurueck auf den Markt
            Slot view = findButton(handled, "deine auktionen");
            if (view != null && ++viewClicks <= MAX_VIEW_CLICKS) {
                click(mc, handled, view, 0);
                return;
            }
            stop(mc, "das Auktionshaus zeigt deine eigenen Auktionen und laesst sich nicht zurueckschalten.");
            return;
        }

        List<FlipPlanner.Offer> page = new ArrayList<>();
        StringBuilder signatureOfPage = new StringBuilder();
        for (SlotSnapshot s : slots) {
            Listing l = GuiParser.parseListing(s, now);
            if (l == null) continue;
            page.add(new FlipPlanner.Offer(s.slot(), l));
            signatureOfPage.append(l.itemKey()).append(l.price()).append(l.seller()).append('|');
        }
        // "Naechste Seite" auf der letzten Seite zeigt dieselbe Seite noch einmal - die zaehlt nicht doppelt
        boolean samePage = signatureOfPage.toString().equals(lastAhPage);
        lastAhPage = signatureOfPage.toString();
        if (!samePage) {
            ahOffers.addAll(page);
            ahPages++;
        }

        String self = plan.limits().self();
        long matching = ahOffers.stream().filter(o -> o.listing().itemKey().equals(key) && o.listing().tradeable()
            && (self == null || !o.listing().seller().equalsIgnoreCase(self))).count();

        // Breite Suche ("splash potion"): die gesuchte Variante steht vielleicht erst weiter hinten
        Slot next = findButton(handled, "nächste seite");
        if (next == null) next = findButton(handled, "naechste seite");
        if (!samePage && matching < plan.limits().minOthers() + 1 && ahPages < MAX_AH_PAGES && next != null) {
            click(mc, handled, next, 0);
            return;
        }

        if (matching == 0 && queryIndex + 1 < queries.size()) {
            queryIndex++;
            clicks = 0;
            resetAuctionPages();
            command(mc, "ah " + queries.get(queryIndex), Phase.AH_SEARCH);
            return;
        }

        List<FlipPlanner.Offer> offers = new ArrayList<>(ahOffers);
        List<Listing> listings = new ArrayList<>();
        for (FlipPlanner.Offer o : offers) listings.add(o.listing());
        auctions = listings;
        cheapestOther = listings.stream()
            .filter(l -> l.itemKey().equals(key) && l.tradeable() && (self == null || !l.seller().equalsIgnoreCase(self)))
            .mapToDouble(Listing::unitPrice).min().orElse(-1);

        queueStockSales(mc);

        FlipPlanner.Limits l = plan.limits();
        FlipPlanner.Result result = FlipPlanner.plan(offers, key, new FlipPlanner.Limits(l.minProfitPercent(), l.maxPerBuy(),
            budgetLeft - spent, l.minOthers(), self));

        if (result.plan() == null) {
            say.accept(name() + " (Auktionshaus): " + result.reason());
            afterAuctions(mc);
            return;
        }

        FlipPlanner.Plan p = result.plan();
        if (!plan.live()) {
            say.accept("Probelauf - wuerde " + p.describe());
            afterAuctions(mc);
            return;
        }

        // Das Angebot muss auf der offenen Seite liegen - Plaetze frueherer Seiten gelten hier nicht
        if (page.stream().noneMatch(o -> o.listing() == p.listing())) {
            say.accept(name() + ": guenstiges Angebot auf einer frueheren Seite - Sofortkauf erst im naechsten Durchgang.");
            afterAuctions(mc);
            return;
        }

        // Kurz vor dem Klick noch einmal: liegt dort wirklich genau dieses Angebot?
        Slot slot = handled.getScreenHandler().getSlot(p.slot());
        Listing again = GuiParser.parseListing(snapshot(slot), now);
        if (again == null || !again.itemKey().equals(key) || again.count() != p.listing().count()
            || Math.abs(again.price() - p.listing().price()) > 0.5 || !again.seller().equalsIgnoreCase(p.listing().seller())) {
            say.accept(name() + ": Angebot hat sich gerade geaendert.");
            afterAuctions(mc);
            return;
        }

        if (auctionsFull()) {
            say.accept(name() + ": lohnender Sofortkauf, aber das Limit von " + plan.maxAuctions() + " Angeboten ist voll.");
            afterAuctions(mc);
            return;
        }

        buying = p;
        countBefore = count(mc, key);
        say.accept("Kaufe: " + p.describe());
        phase = Phase.BUY_CLICKED;
        click(mc, handled, slot, 0);
    }

    private void resetAuctionPages() {
        ahOffers.clear();
        ahPages = 0;
        lastAhPage = null;
    }

    /** Abgeholten Bestand dieses Items zum Verkauf einreihen - knapp unter dem billigsten Angebot. */
    private void queueStockSales(MinecraftClient mc) {
        int stock = Math.min(memory.stock().getOrDefault(key, 0), count(mc, key));
        if (stock <= 0) return;
        if (cheapestOther <= 0) {
            say.accept(name() + ": " + stock + " Stueck auf Lager, aber kein Vergleichsangebot - bleibt liegen.");
            return;
        }

        // So viele Items pro Angebot - hoechstens ein Stack; jedes Angebot zaehlt als eine Auktion
        int max = Math.max(1, Math.min(item.maxCount(), plan.perAuction()));
        double unit = cheapestOther * (1 - FlipPlanner.UNDERCUT);
        int jobs = 0;
        while (stock > 0 && jobs++ < plan.perItem()) {
            int n = Math.min(max, stock);
            long price = (long) Math.floor(unit * n);
            if (price < 1) break;
            sells.add(new SellJob(key, n, price, true));
            stock -= n;
        }
    }

    /** Nach dem Auktionshaus: erst einstellen, was ansteht, dann die Order. */
    private void afterAuctions(MinecraftClient mc) {
        if (!sells.isEmpty()) {
            startSelling(mc);
            return;
        }
        orderStep(mc);
    }

    private void buyConfirm(MinecraftClient mc, HandledScreen<?> handled) {
        List<SlotSnapshot> slots = ItemRecognizer.menu(handled);
        record(handled);

        ParsedPage page = GuiParser.parse(slots, System.currentTimeMillis());
        if (page.kind() == ParsedPage.Kind.AUCTIONS && page.listings().size() > 1) {
            say.accept("Angebot war schon weg - nichts gekauft.");
            buying = null;
            afterAuctions(mc);
            return;
        }

        boolean showsItem = slots.stream().anyMatch(s -> key.equals(s.itemKey()) && s.count() == buying.listing().count());
        Slot button = confirmButton(handled, "kauf", "bestätig", "bestaetig", "confirm");
        if (button == null || !showsItem) {
            stop(mc, "unbekanntes Menue nach dem Klick aufs Angebot - nichts gekauft. Es liegt jetzt in coconut/market/gui.");
            return;
        }

        for (SlotSnapshot s : slots) {
            for (String line : s.lore()) {
                String t = line.trim();
                if (!t.toLowerCase(Locale.ROOT).startsWith("preis:")) continue;
                double shown = Money.parse(t.substring(6));
                if (shown > 0 && shown > buying.listing().price() + 0.5) {
                    stop(mc, "Bestaetigung zeigt einen hoeheren Preis (" + Money.format(shown) + ") - nichts gekauft.");
                    return;
                }
            }
        }

        phase = Phase.BUY_CONFIRMED;
        timeout = ARRIVAL_TIMEOUT;
        clickRaw(mc, handled, button, 0);
    }

    private void waitForArrival(MinecraftClient mc) {
        if (arrived(mc)) {
            bought(mc);
            return;
        }
        if (--timeout > 0) return;
        stop(mc, "bestaetigt, aber die Ware kam nicht ins Inventar. Schau unter /ah -> \"Deine Auktionen\" -> Gekaufte nach.");
    }

    private boolean arrived(MinecraftClient mc) {
        return buying != null && count(mc, key) >= countBefore + buying.listing().count();
    }

    private void bought(MinecraftClient mc) {
        spent += buying.listing().price();
        expectedProfit += buying.profit();
        say.accept(String.format(Locale.ROOT, "Gekauft fuer %s.", Money.format(buying.listing().price())));
        sells.addFirst(new SellJob(key, buying.listing().count(), buying.resaleTotal(), false));
        buying = null;
        startSelling(mc);
    }

    // ------------------------------------------------------------------ Einstellen

    private void startSelling(MinecraftClient mc) {
        phase = Phase.SELL_CLOSE;
        wait = AFTER_CLOSE;
        if (mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
    }

    private void hold(MinecraftClient mc) {
        selling = sells.poll();
        if (selling == null) {
            orderStep(mc);
            return;
        }

        String k = selling.key();
        sellAmount = selling.amount();
        FindItemResult found = InvUtils.find(stack -> k.equals(ItemRecognizer.key(stack)) && ItemRecognizer.tradeable(stack));
        if (!found.found()) {
            say.accept("Einstellen: Ware nicht mehr im Inventar.");
            dropSells(k);
            nextSell(mc);
            return;
        }

        if (found.isHotbar()) mc.player.getInventory().setSelectedSlot(found.slot());
        else InvUtils.move().from(found.slot()).toHotbar(mc.player.getInventory().getSelectedSlot());

        ItemStack hand = mc.player.getMainHandStack();
        if (k.equals(ItemRecognizer.key(hand)) && hand.getCount() < sellAmount && hand.getCount() < hand.getMaxCount()) {
            int selected = mc.player.getInventory().getSelectedSlot();
            for (int i = 0; i < 36; i++) {
                if (i == selected || !k.equals(ItemRecognizer.key(mc.player.getInventory().getStack(i)))) continue;
                InvUtils.move().from(i).toHotbar(selected);
                break;
            }
        }

        phase = Phase.SELL_HOLD;
        wait = 3;
    }

    private void sell(MinecraftClient mc) {
        if (auctionsFull()) {
            say.accept(String.format(Locale.ROOT, "Limit von %d Angeboten erreicht - Ware bleibt im Inventar, bis etwas verkauft ist.",
                plan.maxAuctions()));
            sells.clear();
            selling = null;
            orderStep(mc);
            return;
        }
        ItemStack hand = mc.player.getMainHandStack();
        if (!selling.key().equals(ItemRecognizer.key(hand))) {
            say.accept("Einstellen: Ware nicht in der Hand - uebersprungen.");
            dropSells(selling.key());
            nextSell(mc);
            return;
        }

        // Die Pause gilt ab dem letzten /ah sell - auch wenn dazwischen eine andere Ware gelesen wurde
        long due = lastSellAt + memory.sellGap() * 50L;
        long now = System.currentTimeMillis();
        if (now < due) {
            phase = Phase.SELL_HOLD;
            wait = (int) ((due - now + 49) / 50);
            return;
        }

        int amount = Math.min(sellAmount, hand.getCount());
        long price = amount == selling.amount() ? selling.price() : (long) Math.floor((double) selling.price() * amount / selling.amount());
        sellAmount = amount;
        countBefore = count(mc, selling.key());

        lastSellAt = System.currentTimeMillis();
        mc.getNetworkHandler().sendChatCommand("ah sell " + price + " " + amount);
        say.accept(String.format(Locale.ROOT, "/ah sell %d %d (%s)", price, amount, Money.format(price)));
        phase = Phase.SELL_SENT;
        timeout = SELL_TIMEOUT;
    }

    private void waitForSale(MinecraftClient mc) {
        if (count(mc, selling.key()) <= countBefore - sellAmount) {
            if (selling.fromStock()) {
                memory.stock().computeIfPresent(selling.key(), (k, v) -> v - sellAmount > 0 ? v - sellAmount : null);
                memory.save();
            }
            activeAuctions++;
            if (sellRetries == 0 && ++sellStreak >= SELL_STREAK_TO_SHORTEN && memory.sellGap() > SELL_GAP_MIN) {
                sellStreak = 0;
                memory.setSellGap(Math.max(SELL_GAP_MIN, memory.sellGap() - 2));
                memory.save();
                note.accept("Pause zwischen /ah sell jetzt " + memory.sellGap() + " Ticks.");
            }
            sellRetries = 0;
            say.accept("Eingestellt.");
            nextSell(mc);
            return;
        }
        if (--timeout > 0) return;

        // Keine Antwort: der Server nimmt kurz hintereinander kein zweites /ah sell - warten, nochmal
        sellStreak = 0;
        if (memory.sellGap() < SELL_GAP_MAX) {
            memory.setSellGap(Math.min(SELL_GAP_MAX, memory.sellGap() + SELL_GAP_STEP));
            memory.save();
        }
        if (sellRetries < 1) {
            sellRetries++;
            note.accept("Keine Antwort auf /ah sell - Pause jetzt " + memory.sellGap() + " Ticks, neuer Versuch.");
            sells.addFirst(selling);
            selling = null;
            phase = Phase.SELL_CLOSE;
            wait = memory.sellGap();
            return;
        }
        sellRetries = 0;
        say.accept("Einstellen hat auch im zweiten Versuch nicht geklappt - Ware bleibt im Inventar (Limit des Servers erreicht?).");
        dropSells(selling.key());
        nextSell(mc);
    }

    private void nextSell(MinecraftClient mc) {
        selling = null;
        if (sells.isEmpty()) {
            orderStep(mc);
            return;
        }
        // Erst nach der Pause das naechste /ah sell - SELL_CLOSE wartet und nimmt dann den naechsten Auftrag
        phase = Phase.SELL_CLOSE;
        wait = memory.sellGap();
    }

    private void dropSells(String k) {
        sells.removeIf(j -> j.key().equals(k));
    }

    // ------------------------------------------------------------------ 3. Order

    private void orderStep(MinecraftClient mc) {
        if (!plan.orders()) {
            nextItem(mc);
            return;
        }
        if (!ordersKnown) {
            say.accept(name() + ": eigene Orders unbekannt (Abholen kam nicht durch) - keine neue Order.");
            nextItem(mc);
            return;
        }
        // Auch mit laufender eigener Order suchen: nur so sieht man, ob sie ueberboten ist
        clicks = 0;
        orderTry = 0;
        command(mc, "order " + orderQuery(0), Phase.ORDER_SEARCH);
    }

    /** Suchbegriffe fuer /order: zuerst der, mit dem das Auktionshaus Treffer hatte, dann die anderen. */
    private String orderQuery(int n) {
        List<String> order = new ArrayList<>();
        order.add(queries.get(Math.min(queryIndex, queries.size() - 1)));
        for (String q : queries) if (!order.contains(q)) order.add(q);
        return order.get(Math.min(n, order.size() - 1));
    }

    private void orderMenu(MinecraftClient mc, HandledScreen<?> handled) {
        // Die Ansicht bleibt beim Server stehen (auch von Hand oder nach einem Abbruch) - erst zurueck auf "Alle Orders"
        Slot view = findButton(handled, "deine orders");
        if (view != null && !GuiParser.marked(snapshot(view).lore()).toLowerCase(Locale.ROOT).equals(VIEW_ALL)
            && ++viewClicks <= MAX_VIEW_CLICKS) {
            click(mc, handled, view, 0);
            return;
        }
        Slot filter = findButton(handled, "filter");
        String sort = filter == null ? "" : GuiParser.marked(snapshot(filter).lore()).toLowerCase(Locale.ROOT);
        if (filter != null && !sort.isEmpty() && !sort.contains("geld pro item") && clicks < MAX_FILTER_CLICKS) {
            clicks++;
            click(mc, handled, filter, 0);
            return;
        }

        long now = System.currentTimeMillis();
        List<BuyOrder> orders = new ArrayList<>();
        for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
            BuyOrder o = GuiParser.parseOrder(s, now);
            if (o != null) orders.add(o);
            GuiParser.OwnOrder own = GuiParser.parseOwnOrder(s);
            if (own != null && own.itemKey().equals(key) && own.delivered() < own.target()) {
                openOrders.add(key);
                ownOpen.putIfAbsent(key, own);
            }
        }
        if (openOrders.contains(key)) {
            checkOwnOrder(mc, orders);
            return;
        }

        // Nur mit sichtbarer Konkurrenz: sonst koennte das hier die ungefilterte Liste sein (Suche
        // ignoriert, Menue von vorher), und der Preis laege irgendwo mitten im Feld
        String self = plan.limits().self();
        boolean competitor = orders.stream().anyMatch(o -> o.itemKey().equals(key) && o.remaining() > 0
            && (self == null || !o.owner().equalsIgnoreCase(self)));
        if (!competitor) {
            say.accept(name() + ": keine fremde Order auf das Item zu sehen - ohne Vergleich keine Order.");
            nextItem(mc);
            return;
        }

        FlipPlanner.Limits l = plan.limits();
        OrderPlanner.Result result = OrderPlanner.plan(auctions, orders, key, item.maxCount(),
            new FlipPlanner.Limits(l.minProfitPercent(), l.maxPerBuy(), budgetLeft - spent, l.minOthers(), l.self()));
        if (result.plan() == null) {
            say.accept(name() + " (Order): " + result.reason());
            nextItem(mc);
            return;
        }

        OrderPlanner.Plan p = result.plan();
        if (!plan.live()) {
            say.accept("Probelauf - wuerde " + p.describe(name()));
            nextItem(mc);
            return;
        }

        Slot create = findButton(handled, "order erstellen");
        if (create == null) {
            record(handled);
            say.accept(name() + ": Knopf \"Order erstellen\" nicht gefunden.");
            nextItem(mc);
            return;
        }

        ordering = p;
        pickSearched = false;
        say.accept("Gebe auf: " + p.describe(name()));
        phase = Phase.CREATE_PICK;
        click(mc, handled, create, 0);
    }

    /** Item-Auswahl beim Erstellen: das Item anklicken, sonst erst suchen. */
    private void pick(MinecraftClient mc, HandledScreen<?> handled) {
        // Verzaubertes: das Grund-Item per Rechtsklick "Anpassungen bearbeiten" (Bild vom Nutzer 2026-09-29)
        if (!wantedEnchantments().isEmpty()) {
            for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
                if (!baseKey(key).equals(baseKey(s.itemKey()))) continue;
                if (s.lore().stream().noneMatch(line -> line.toLowerCase(Locale.ROOT).contains("rechtsklick"))) continue;
                enchantClicked.clear();
                enchantClicks = 0;
                enchantPages = 0;
                lastEnchantPage = null;
                phase = Phase.CREATE_ENCHANT;
                expectScreen(handled);
                clickRaw(mc, handled, handled.getScreenHandler().getSlot(s.slot()), 1);
                return;
            }
        }
        for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
            if (!key.equals(s.itemKey())) continue;
            // "Klicken, um auszuwählen" - auch als "auszuwaehlen"
            if (s.lore().stream().noneMatch(line -> line.toLowerCase(Locale.ROOT).contains("wählen") || line.toLowerCase(Locale.ROOT).contains("waehlen"))) continue;

            signIndex = 0;
            phase = Phase.CREATE_SIGN;
            expectScreen(handled);
            clickRaw(mc, handled, handled.getScreenHandler().getSlot(s.slot()), 0);
            return;
        }

        // In den Suchtreffern weiterblaettern: das eine Suchwort ("minecart") findet mehrere Items
        if (pickSearched && pickPages < MAX_PICK_PAGES) {
            String signature = ItemRecognizer.menu(handled).toString();
            Slot next = findButton(handled, "nächste seite");
            if (next == null) next = findButton(handled, "naechste seite");
            if (next != null && !signature.equals(lastPickPage)) {
                lastPickPage = signature;
                pickPages++;
                click(mc, handled, next, 0);
                return;
            }
        }

        Slot search = findButton(handled, "suche");
        if (pickSearched || search == null) {
            record(handled);
            say.accept(name() + ": in der Item-Auswahl nicht gefunden (Suche \"" + pickWord() + "\") - keine Order.");
            closeAny(mc);
            nextItem(mc);
            return;
        }
        pickSearched = true;
        pickPages = 0;
        lastPickPage = null;
        phase = Phase.CREATE_SEARCH_SIGN;
        expectScreen(handled);
        clickRaw(mc, handled, search, 0);
    }

    /**
     * Anpassungen: oben Verzauberungsbuecher ("Linksklick, um auszuwaehlen"), unten Zurueck, Suche,
     * Seiten, das Item mit dem bisher Gewaehlten und ein gruener Haken (Bild vom Nutzer 2026-09-29).
     * Jedes fehlende Buch einmal anklicken; stimmt das Item unten, den Haken. Was dabei genau passiert,
     * ist nicht belegt - die Bestaetigung vor "Order aufgeben" prueft die Verzauberung noch einmal.
     */
    private void pickEnchantments(MinecraftClient mc, HandledScreen<?> handled) {
        if (!enchantRecorded) {
            enchantRecorded = true;
            record(handled);
        }
        Set<String> wanted = wantedEnchantments();
        int menuSize = handled.getScreenHandler().slots.size() - 36;
        int bottom = Math.max(0, menuSize - 9);

        // Das Item in der Knopfleiste zeigt, was schon gewaehlt ist
        SlotSnapshot preview = null;
        for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
            if (s.slot() >= bottom && s.itemKey() != null && baseKey(s.itemKey()).equals(baseKey(key))) preview = s;
        }
        Set<String> chosen = preview != null ? enchantmentsOf(preview.itemKey()) : enchantClicked;
        if (preview != null && !wanted.containsAll(chosen)) {
            record(handled);
            say.accept(name() + ": Auswahl hat andere Verzauberungen (" + String.join(", ", chosen) + ") - keine Order.");
            closeAny(mc);
            nextItem(mc);
            return;
        }

        if (chosen.containsAll(wanted)) {
            Slot done = confirmButton(handled, "bestätig", "bestaetig", "fertig", "übernehm", "uebernehm", "anwenden", "speicher", "weiter", "auswählen", "auswaehlen", "confirm");
            if (done == null || done.id < bottom) {
                // Knopfname unbekannt: der letzte Platz der Knopfleiste (gruener Haken im Bild)
                Slot last = handled.getScreenHandler().getSlot(menuSize - 1);
                done = last.getStack().isEmpty() || preview != null && last.id == preview.slot() ? null : last;
            }
            if (done == null) {
                record(handled);
                say.accept(name() + ": Haken zum Bestaetigen der Verzauberungen nicht gefunden - keine Order.");
                closeAny(mc);
                nextItem(mc);
                return;
            }
            note.accept("Verzauberungen gewaehlt: " + String.join(", ", wanted));
            signIndex = 0;
            phase = Phase.CREATE_SIGN;
            expectScreen(handled);
            clickRaw(mc, handled, done, 0);
            return;
        }

        if (++enchantClicks > wanted.size() * 3 + MAX_PICK_PAGES + 2) {
            record(handled);
            say.accept(name() + ": Verzauberungen liessen sich nicht waehlen - keine Order.");
            closeAny(mc);
            nextItem(mc);
            return;
        }

        for (String e : wanted) {
            if (chosen.contains(e) || preview == null && enchantClicked.contains(e)) continue;
            for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
                if (s.slot() >= bottom || s.itemKey() == null || !s.itemKey().equals("minecraft:enchanted_book#" + e)) continue;
                enchantClicked.add(e);
                note.accept("Verzauberung waehlen: " + e);
                reread(Phase.CREATE_ENCHANT);
                clickRaw(mc, handled, handled.getScreenHandler().getSlot(s.slot()), 0);
                return;
            }
        }

        // Nicht auf dieser Seite - weiterblaettern
        String signature = ItemRecognizer.menu(handled).toString();
        Slot next = findButton(handled, "nächste seite");
        if (next == null) next = findButton(handled, "naechste seite");
        if (next != null && enchantPages < MAX_PICK_PAGES && !signature.equals(lastEnchantPage)) {
            lastEnchantPage = signature;
            enchantPages++;
            click(mc, handled, next, 0);
            return;
        }
        record(handled);
        say.accept(name() + ": Verzauberung nicht in der Auswahl (" + String.join(", ", wanted) + ") - keine Order.");
        closeAny(mc);
        nextItem(mc);
    }

    /** Die Verzauberungen der Ware als "id=stufe" - leer bei Traenken und Einfachem. */
    private Set<String> wantedEnchantments() {
        return key.contains("=") ? enchantmentsOf(key) : Set.of();
    }

    private static Set<String> enchantmentsOf(String itemKey) {
        int hash = itemKey.indexOf('#');
        if (hash < 0 || !itemKey.contains("=")) return Set.of();
        return new LinkedHashSet<>(List.of(itemKey.substring(hash + 1).split(",")));
    }

    private static String baseKey(String itemKey) {
        if (itemKey == null) return "";
        int hash = itemKey.indexOf('#');
        return hash < 0 ? itemKey : itemKey.substring(0, hash);
    }

    /** Das Suchwort fuers Schild: ein Wort ohne Leerzeichen - "minecart with tnt" findet der Server nicht. */
    private String pickWord() {
        for (String q : queries) if (!q.contains(" ") && !q.contains("_")) return q;
        return queries.getFirst().split("[ _]")[0];
    }

    private void searchSign(MinecraftClient mc, AbstractSignEditScreen sign) {
        note.accept("Such-Schild: " + pickWord());
        write(sign, pickWord());
        phase = Phase.CREATE_PICK;
        expectScreen(sign);
        sign.close();
    }

    /** Ein Schild beim Order-Erstellen: Menge oder Preis eintragen. */
    private void orderSign(MinecraftClient mc, AbstractSignEditScreen sign) {
        String[] lines = ((AbstractSignEditScreenAccessor) sign).coconut$getMessages();
        String text = String.join(" | ", lines);
        String lower = text.toLowerCase(Locale.ROOT);
        if (signIndex == 0) GuiRecorder.recordOther(sign, guiFolder);

        boolean price;
        if (lower.contains("preis")) price = true;
        else if (lower.contains("menge") || lower.contains("anzahl") || lower.contains("stück") || lower.contains("stueck")) price = false;
        else price = signIndex == 0 == memory.priceSignFirst();

        String value = price ? OrderPlanner.signText(ordering.unitPrice()) : Integer.toString(ordering.amount());
        say.accept(String.format(Locale.ROOT, "Schild %d (\"%s\") -> %s %s", signIndex + 1, text.trim(), price ? "Preis" : "Menge", value));
        write(sign, value);

        signIndex++;
        phase = signIndex >= 2 ? Phase.CREATE_CONFIRM : Phase.CREATE_SIGN;
        expectScreen(sign);
        sign.close();
    }

    /**
     * In die erste Zeile schreiben - dort tippt man bei Schild-Eingaben; darunter stehen die
     * Hinweise des Servers. Nicht "die erste leere Zeile": steht dort noch Text vom letzten Schild
     * (der Server schickt den neuen Text manchmal erst nach dem Oeffnen), landete der Wert sonst
     * in Zeile 2, und der Server liest Zeile 1.
     */
    private static void write(AbstractSignEditScreen sign, String value) {
        ((AbstractSignEditScreenAccessor) sign).coconut$getMessages()[0] = value;
    }

    private void orderConfirm(MinecraftClient mc, HandledScreen<?> handled) {
        record(handled);
        long amount = -1;
        double unit = -1;
        for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
            for (String raw : s.lore()) {
                String line = raw.trim();
                Matcher m;
                if ((m = AMOUNT_LINE.matcher(line)).find()) amount = (long) Money.parse(m.group(1));
                else if ((m = UNIT_LINE.matcher(line)).find()) unit = Money.parse(m.group(1));
            }
        }

        // Zeigt die Bestaetigung das Item in einer anderen Variante (Verzauberung, Trank), nicht aufgeben
        List<SlotSnapshot> shown = ItemRecognizer.menu(handled);
        boolean baseShown = shown.stream().anyMatch(s -> baseKey(s.itemKey()).equals(baseKey(key)));
        boolean exactShown = shown.stream().anyMatch(s -> key.equals(s.itemKey()));
        if (key.contains("#") && baseShown && !exactShown) {
            closeAny(mc);
            say.accept(name() + ": Bestaetigung zeigt eine andere Variante des Items - nichts aufgegeben.");
            nextItem(mc);
            return;
        }

        Slot place = findButton(handled, "order aufgeben");
        boolean amountOk = amount == ordering.amount();
        boolean priceOk = Math.abs(unit - ordering.unitPrice()) < 0.011;

        if (place != null && amountOk && priceOk) {
            chatOrderCreated = false;
            phase = Phase.CREATE_PLACED;
            timeout = PLACED_TIMEOUT;
            clickRaw(mc, handled, place, 0);
            return;
        }

        // Vertauscht: nicht aufgeben, beim naechsten Mal andersherum
        boolean swapped = amount == (long) Math.floor(ordering.unitPrice()) && Math.abs(unit - ordering.amount()) < 0.011;
        closeAny(mc);
        if (swapped) {
            memory.setPriceSignFirst(!memory.priceSignFirst());
            memory.save();
            say.accept(name() + ": Menge und Preis waren vertauscht - nichts aufgegeben, naechstes Mal andersherum.");
            nextItem(mc);
            return;
        }
        stop(mc, String.format(Locale.ROOT, "Bestaetigung passt nicht (Anzahl %d, Preis %s statt %d zu %s) - nichts aufgegeben.",
            amount, Money.format(unit), ordering.amount(), Money.format(ordering.unitPrice())));
    }

    private void waitForPlaced(MinecraftClient mc) {
        if (chatOrderCreated) {
            spent += ordering.totalCost();
            expectedProfit += ordering.profit();
            openOrders.add(key);
            say.accept(String.format(Locale.ROOT, "Order aufgegeben: %dx %s zu %s.", ordering.amount(), name(), Money.format(ordering.unitPrice())));
            nextItem(mc);
            return;
        }
        if (--timeout > 0) return;
        stop(mc, "keine Meldung \"Order erstellt\" - pruefe /order, ob die Order entstanden ist.");
    }

    // ------------------------------------------------------------------ 4. Stornieren

    /** Eigene Order laeuft: behalten, oder stornieren, wenn sie ueberboten ist oder Verlust macht. */
    private void checkOwnOrder(MinecraftClient mc, List<BuyOrder> orders) {
        GuiParser.OwnOrder own = ownOpen.get(key);
        if (own == null) {
            say.accept(name() + ": eigene Order laeuft noch (Preis nicht lesbar).");
            nextItem(mc);
            return;
        }

        FlipPlanner.Limits l = plan.limits();
        String why = OrderPlanner.cancelReason(own.unitPrice(), auctions, orders, key, item.maxCount(), l);
        if (why == null) {
            say.accept(String.format(Locale.ROOT, "%s: eigene Order laeuft (%s/Stk, %d/%d geliefert).",
                name(), Money.format(own.unitPrice()), own.delivered(), own.target()));
            nextItem(mc);
            return;
        }
        if (!plan.live()) {
            say.accept("Probelauf - wuerde stornieren: " + name() + " " + why);
            nextItem(mc);
            return;
        }
        Long last = cancelledAt.get(key);
        if (last != null && System.currentTimeMillis() - last < CANCEL_COOLDOWN_MS) {
            say.accept(name() + ": " + why + " - gerade erst storniert, erst spaeter wieder.");
            nextItem(mc);
            return;
        }

        say.accept("Storniere: " + name() + " " + why);
        cancelKey = key;
        cancelClicked = false;
        cancelConfirmed = false;
        cancelRestore = false;
        cancelChat = false;
        clicks = 0;
        command(mc, "order", Phase.CANCEL_OPEN);
    }

    /**
     * In "Offene Orders" die eigene Order stornieren - oder nachsehen, ob sie weg ist - und danach
     * die Ansicht zurueck auf "Alle Orders" stellen (sie bleibt sonst fuer alle Suchen stehen).
     *
     * <p>Wie man storniert, ist nicht aufgenommen. Gelesen wird es vom Eintrag selbst: eine Zeile
     * mit "storn" oder "abbrech" nennt die Klickart ("Rechtsklick, um zu stornieren"). Steht dort
     * nichts, wird nicht geraten.
     */
    private void cancelView(MinecraftClient mc, HandledScreen<?> handled) {
        Slot button = findButton(handled, "deine orders");
        if (button == null) {
            record(handled);
            say.accept("Stornieren: Knopf \"Deine Orders\" nicht gefunden - Order bleibt.");
            endCancel(mc);
            return;
        }

        String target = cancelRestore ? VIEW_ALL : VIEW_OPEN;
        String shown = GuiParser.marked(snapshot(button).lore()).toLowerCase(Locale.ROOT);
        if (!shown.equals(target)) {
            if (++clicks > MAX_VIEW_CLICKS) {
                say.accept("Stornieren: Ansicht \"" + target + "\" nicht erreicht.");
                endCancel(mc);
                return;
            }
            phase = Phase.CANCEL_VIEW;
            click(mc, handled, button, 0);
            return;
        }
        clicks = 0;

        if (cancelRestore) {
            endCancel(mc);
            return;
        }

        SlotSnapshot entry = null;
        for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
            GuiParser.OwnOrder o = GuiParser.parseOwnOrder(s);
            if (o != null && o.itemKey().equals(cancelKey) && o.delivered() < o.target()) {
                entry = s;
                break;
            }
        }

        if (cancelClicked) {
            // Nachsehen: ist sie weg?
            if (entry == null || cancelChat) {
                say.accept(name() + ": Order storniert.");
                openOrders.remove(cancelKey);
                ownOpen.remove(cancelKey);
                cancelledAt.put(cancelKey, System.currentTimeMillis());
            } else {
                record(handled);
                say.accept(name() + ": Order steht nach dem Stornieren noch da - aufgenommen in coconut/market/gui.");
            }
            restoreView(mc, handled);
            return;
        }

        if (entry == null) {
            say.accept(name() + ": eigene Order nicht unter \"Offene Orders\" gefunden.");
            restoreView(mc, handled);
            return;
        }

        // Belegt 2026-09-28: Klick auf die eigene Order oeffnet "Order bearbeiten" mit "Order abbrechen"
        phase = Phase.CANCEL_EDIT;
        click(mc, handled, handled.getScreenHandler().getSlot(entry.slot()), 0);
    }

    /** "Order bearbeiten": auf "Order abbrechen" (Platz 8) klicken. */
    private void cancelEdit(MinecraftClient mc, HandledScreen<?> handled) {
        record(handled);
        Slot abort = findButton(handled, "order abbrechen");
        if (abort == null) {
            say.accept(name() + ": kein Knopf \"Order abbrechen\" - aufgenommen in coconut/market/gui, Order bleibt.");
            cancelRestore = true;
            clicks = 0;
            command(mc, "order", Phase.CANCEL_OPEN);
            return;
        }
        cancelClicked = true;
        reread(Phase.CANCEL_WAIT);
        clickRaw(mc, handled, abort, 0);
    }

    /** Nach dem Storno-Klick: Bestaetigung klicken, oder zurueck in die Ansicht zum Nachsehen. */
    private void cancelAfterClick(MinecraftClient mc, HandledScreen<?> handled) {
        record(handled);
        if (findButton(handled, "deine orders") != null) {
            phase = Phase.CANCEL_VIEW;
            cancelView(mc, handled);
            return;
        }

        if (!cancelConfirmed) {
            Slot confirm = confirmButton(handled, "bestätig", "bestaetig", "stornier", "ja");
            if (confirm != null) {
                cancelConfirmed = true;
                reread(Phase.CANCEL_WAIT);
                clickRaw(mc, handled, confirm, 0);
                return;
            }
        }

        // Keine Bestaetigung zu sehen (z. B. wieder "Order bearbeiten"): in "Offene Orders" nachsehen
        clicks = 0;
        command(mc, "order", Phase.CANCEL_OPEN);
    }

    private void restoreView(MinecraftClient mc, HandledScreen<?> handled) {
        cancelRestore = true;
        phase = Phase.CANCEL_VIEW;
        cancelView(mc, handled);
    }

    private void endCancel(MinecraftClient mc) {
        cancelKey = null;
        closeAny(mc);
        nextItem(mc);
    }

    // ------------------------------------------------------------------ Helfer

    private String name() {
        return item == null ? "?" : item.name();
    }

    private void stop(MinecraftClient mc, String why) {
        if (mc.currentScreen instanceof HandledScreen<?> h) record(h);
        say.accept("Gestoppt: " + why);
        closeAny(mc);
        finish(mc, Outcome.STOP);
    }

    private void finish(MinecraftClient mc, Outcome result) {
        if (previousSlot >= 0 && mc.player != null) mc.player.getInventory().setSelectedSlot(previousSlot);
        previousSlot = -1;
        pendingCommand = null;
        cancelKey = null;
        phase = Phase.IDLE;
        outcome = result;
        screen = null;
        awaitingReplacementOf = null;
        buying = null;
        ordering = null;
        selling = null;
        sells.clear();
    }

    private void closeAny(MinecraftClient mc) {
        if (mc.player == null) return;
        if (mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
        else if (mc.currentScreen instanceof AbstractSignEditScreen sign) sign.close();
    }

    /**
     * Einen Befehl schicken - nie bei offenem Menue: HugoSMP fuehrt Befehle dann nicht aus (Log
     * vom 2026-09-28: jede Suche nach dem Abholen blieb ohne Antwort, solange das Order-Menue
     * offen war). Also erst schliessen, ein paar Ticks warten, dann schicken - Schliessen und
     * Befehl im selben Tick arbeitet der Server sonst womoeglich verkehrt herum ab.
     */
    private void command(MinecraftClient mc, String command, Phase next) {
        command(mc, command, next, 0);
    }

    /** @param extraDelay zusaetzliche Ticks vor dem Absenden (fuer einen zweiten Versuch) */
    private void command(MinecraftClient mc, String command, Phase next, int extraDelay) {
        phase = next;
        expectScreen(null);
        pendingCommand = command;
        pendingDelay = extraDelay;
        if (mc.currentScreen instanceof HandledScreen<?>) {
            mc.player.closeHandledScreen();
            pendingDelay += AFTER_CLOSE;
        }
    }

    /** @return ob noch auf das Absenden gewartet wird */
    private boolean sendPending(MinecraftClient mc) {
        if (pendingCommand == null) return false;
        if (pendingDelay-- > 0) return true;

        mc.getNetworkHandler().sendChatCommand(pendingCommand);
        note.accept("/" + pendingCommand);
        lastCommandAt = System.currentTimeMillis();
        pendingCommand = null;
        expectScreen(null);
        // Eine Suche ohne Treffer oeffnet gar nichts - darauf nicht lange warten
        if (phase == Phase.AH_SEARCH || phase == Phase.ORDER_SEARCH) timeout = SEARCH_TIMEOUT;
        return true;
    }

    /** Ab jetzt zaehlt erst ein Bildschirm, der {@code old} ersetzt. */
    private void expectScreen(Screen old) {
        screen = null;
        awaitingReplacementOf = old;
        timeout = MENU_TIMEOUT;
    }

    /** Das aktuelle Menue neu lesen, sobald es steht - auch wenn es dasselbe bleibt. */
    private void reread(Phase next) {
        phase = next;
        screen = null;
        awaitingReplacementOf = null;
        timeout = MENU_TIMEOUT;
    }

    /** Klick auf einen Knopf, der ein neues Menue oeffnet. */
    private void click(MinecraftClient mc, HandledScreen<?> handled, Slot slot, int button) {
        expectScreen(handled);
        clickRaw(mc, handled, slot, button);
    }

    private static void clickRaw(MinecraftClient mc, HandledScreen<?> handled, Slot slot, int button) {
        mc.interactionManager.clickSlot(handled.getScreenHandler().syncId, slot.id, button, SlotActionType.PICKUP, mc.player);
    }

    private void record(HandledScreen<?> handled) {
        GuiRecorder.record(handled, guiFolder);
    }

    private static SlotSnapshot snapshot(Slot slot) {
        return ItemRecognizer.snapshot(slot.id, slot.getStack());
    }

    private static int count(MinecraftClient mc, String key) {
        int n = 0;
        PlayerInventory inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getStack(i);
            if (!stack.isEmpty() && key.equals(ItemRecognizer.key(stack))) n += stack.getCount();
        }
        ItemStack offhand = inv.getStack(40);
        if (!offhand.isEmpty() && key.equals(ItemRecognizer.key(offhand))) n += offhand.getCount();
        return n;
    }

    private static int freeSlots(MinecraftClient mc) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    private static Slot findButton(HandledScreen<?> handled, String name) {
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            if (ItemRecognizer.plain(slot.getStack().getName()).trim().toLowerCase(Locale.ROOT).equals(name)) return slot;
        }
        return null;
    }

    /** Ein Knopf, dessen Name eines der Woerter enthaelt - nie einer, der abbricht oder zurueckgeht. */
    private static Slot confirmButton(HandledScreen<?> handled, String... words) {
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            String name = ItemRecognizer.plain(slot.getStack().getName()).trim().toLowerCase(Locale.ROOT);
            if (name.contains("abbrech") || name.contains("zurück") || name.contains("zurueck") || name.contains("cancel")) continue;
            for (String w : words) if (name.contains(w)) return slot;
        }
        return null;
    }
}

package coconut.market.mc;

import coconut.market.GuiParser;
import coconut.market.KitEntry;
import coconut.market.Listing;
import coconut.market.Money;
import coconut.market.ParsedPage;
import coconut.market.SlotSnapshot;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import coconut.util.world.BlockUtils;
import coconut.util.world.PlacePlan;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.block.Block;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ContainerComponent;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * Einmal das Kit einkaufen: was fehlt, zuerst im {@code /shop} (alles, was es dort gibt und unter
 * dem Hoechstpreis liegt), den Rest im Auktionshaus - dann behalten (Ruestung anziehen, Hotbar auf
 * ihre Plaetze) oder in zwei Shulkerkisten packen (1: Inventar, 2: Ruestung + Hotbar).
 *
 * <p>Shop, belegt durch die Aufnahme vom 2026-09-25: {@code /shop} -> 9x3 mit Kategorien (Barriere
 * "Kommt bald" zaehlt nicht) -> Kategorie mit Items und "Kaufpreis: $X" (22 "Zurueck") -> Klick aufs
 * Item -> "Kaufen": -64/-10/-1, das Item, +1/+10/=64, 21 "Abbrechen", 23 "Kaufen ($Gesamt)". Das
 * Kaufen-Menue bleibt offen; jeder Klick kauft die eingestellte Menge noch einmal.
 *
 * <p>Auktionshaus wie beim Handel ({@link FlipRun}): Suche mit einem Wort, Filter "Niedrigster Preis",
 * Angebot anklicken, Bestaetigung, Ware muss im Inventar ankommen. Befehle nie bei offenem Menue.
 */
public final class KitRun {
    private static final int STABLE_TICKS = 6;
    private static final int MENU_TIMEOUT = 100;
    private static final int ARRIVAL_TIMEOUT = 100;
    private static final int AFTER_CLOSE = 6;
    private static final int MAX_FILTER_CLICKS = 4;
    private static final int MAX_VIEW_CLICKS = 6;
    private static final int MAX_AMOUNT_CLICKS = 20;
    private static final int MAX_AH_PAGES = 3;
    private static final int BREAK_TIMEOUT = 200;
    private static final int PICKUP_TIMEOUT = 160;
    /** Menue offen, aber es wird nie ruhig (Anzeigen, die sich staendig aendern): nach so vielen Ticks trotzdem lesen. */
    private static final int CHURN_TICKS = 40;
    /** So lange (10 s) darf ein offenes Menue ohne jeden Schritt bleiben - danach weiter wie bei einer Zeitueberschreitung. */
    private static final int STALL_TICKS = 200;

    // Die Menue-Texte folgen der Spielsprache (Deutsch "Kaufen ($400)" / "Menge: 1", Schweizerdeutsch
    // "Chaufe ($400)" / "Mängi: 1", Englisch "Buy ..."): darum nicht an einem Wort festmachen.
    private static final Pattern SHOP_PRICE = Pattern.compile("^(?!.*(?:verkauf|verchauf|sell))[\\p{L} ]*?(?:preis|priis|price)\\s*:\\s*(\\$?\\s*[\\d.,]+\\s*[kKmMbB]?)",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern BUY_TOTAL = Pattern.compile("^\\p{L}+\\s*\\((\\$\\s*[\\d.,]+\\s*[kKmMbB]?)\\)", Pattern.CASE_INSENSITIVE);
    /** Eingestellte Menge im Lore des Kaufen-Knopfs ("Menge: 2", "Mängi: 2", "Amount: 2"). */
    private static final Pattern BUY_QTY = Pattern.compile("^(?:menge|m[äa]ngi|m[äa]ng[äe]|anzahl|amount|quantity)\\s*:\\s*(\\d+)",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** Der Shop sagt selbst, dass das Geld nicht reicht ("Nicht genug Geld.", "Nöd gnueg Gäld", "Not enough money"). */
    private static final Pattern NO_MONEY = Pattern.compile("(?:genug|gnueg|gnue|enough)\\s+(?:geld|gäld|money)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private enum Phase {
        IDLE,
        SHOP_OPEN, SHOP_CATEGORY, SHOP_NAV_MAIN, SHOP_NAV_CATEGORY, SHOP_BUY, SHOP_BOUGHT,
        AH_SEARCH, AH_CLICKED, AH_CONFIRMED,
        ARRANGE,
        PACK_PLACE, PACK_OPEN, PACK_FILL, PACK_BREAK, PACK_PICKUP
    }

    /**
     * Was ein Einkauf tun soll. {@code shulkerMax} = Hoechstpreis fuer eine fehlende Shulkerkiste.
     * {@code anyOf}: Waren, bei denen irgendeine passende Sorte reicht (z. B. Essen). {@code shopOnly}:
     * nur im Shop kaufen - kein Auktionshaus, danach nichts einraeumen.
     */
    public record Plan(List<KitEntry> kit, List<AnyOf> anyOf, boolean live, boolean pack, double shulkerMax, int clickDelayTicks, String self,
                       boolean shopOnly, List<AhWant> ahWants) {
        public Plan(List<KitEntry> kit, List<AnyOf> anyOf, boolean live, boolean pack, double shulkerMax, int clickDelayTicks, String self,
                    boolean shopOnly) {
            this(kit, anyOf, live, pack, shulkerMax, clickDelayTicks, self, shopOnly, List.of());
        }

        public Plan(List<KitEntry> kit, boolean live, boolean pack, double shulkerMax, int clickDelayTicks, String self) {
            this(kit, List.of(), live, pack, shulkerMax, clickDelayTicks, self, false);
        }
    }

    /**
     * Nur im Auktionshaus: irgendein Angebot, dessen Schluessel {@code accepts} besteht (z. B. "Schaufel mit
     * mindestens Effizienz V, Reparatur, Haltbarkeit III" - auch mit mehr Verzauberungen oder aus Netherite).
     * Gesucht wird mit {@code queries}, genommen das billigste bis {@code maxUnit}.
     */
    public record AhWant(String name, Predicate<String> accepts, List<String> queries, int count, double maxUnit) {}

    /**
     * Irgendeine passende Ware: {@code accepts} entscheidet am Schluessel, {@code worth} sagt, was ein Stueck
     * wert ist - im Shop wird die Sorte mit dem meisten Wert pro Dollar genommen (nur Shop, nicht im AH).
     */
    public record AnyOf(String name, Predicate<String> accepts, ToDoubleFunction<String> worth, int count, double maxUnit) {}

    /** Eine Ware, von der noch etwas fehlt. */
    private static final class Need {
        final String key;
        final String name;
        final ItemStack sample;
        final Predicate<String> matches;
        final double maxUnit;
        final List<String> queries;
        int missing;
        /** Was im Shop dafuer gekauft wird - die Ware selbst, bei "irgendeine passende" die gewaehlte Sorte. */
        String shopKey;
        AnyOf any;
        /** Gibt es nur im Auktionshaus (kein Shop-Eintrag). */
        boolean ahOnly;

        Need(String key, String name, ItemStack sample, Predicate<String> matches, double maxUnit, List<String> queries, int missing) {
            this.key = key;
            this.name = name;
            this.sample = sample;
            this.matches = matches;
            this.maxUnit = maxUnit;
            this.queries = queries;
            this.missing = missing;
            this.shopKey = key;
        }
    }

    private record ShopItem(int category, int slot, double price) {}

    /**
     * Shop-Katalog vom letzten Durchsehen (pro Server, solange das Spiel laeuft): beim naechsten Einkauf direkt in
     * die richtige Kategorie und auf die Ware, statt jedes Mal alle Kategorien durchzuklicken. {@code knownComplete}:
     * alle Kategorien gelesen - was dann fehlt, gibt es im Shop nicht. Liegt eine Ware nicht mehr da, wo sie war,
     * wird der Katalog vergessen und neu gelesen.
     */
    private static String knownServer;
    private static boolean knownComplete;
    private static final List<Integer> KNOWN_CATEGORIES = new ArrayList<>();
    private static final Map<String, ShopItem> KNOWN_CATALOG = new HashMap<>();

    private final Random random = new Random();
    private final Consumer<String> say;
    private final Consumer<String> note;
    private final Path guiFolder;

    private Phase phase = Phase.IDLE;
    private Plan plan;
    private double spent;
    private boolean stopped;

    // Menue-Warten
    private Screen screen;
    private Screen awaitingReplacementOf;
    private int signature;
    private int stable;
    private int seen;
    private int stall;
    private int wait;
    private int timeout;
    private int clicks;
    private String pendingCommand;
    private int pendingDelay;

    // Bedarf
    private final List<Need> needs = new ArrayList<>();
    private int needIndex;
    private Need need;

    // Shop
    private final List<Integer> categories = new ArrayList<>();
    private int categoryIndex;
    private final Map<String, ShopItem> catalog = new HashMap<>();
    private int countBefore;
    private int buyAmount;
    /**
     * Mengenwahl im Kaufen-Menue: manche Shops zeigen bei +1/+10/=64 weder einen neuen Gesamtpreis noch eine
     * neue Stueckzahl (der Knopf zeigt nur den Stueckpreis). Aendert sich nach einem Klick nichts Sichtbares,
     * wird blind weitergeklickt und die Menge mitgerechnet; gekauft wird nach dem, was im Inventar ankommt.
     */
    private boolean noFeedback;
    private boolean clickedQty;
    private int assumedQty = 1;
    private int pendingQty = 1;
    private double sigTotal;
    private int sigCount;
    private int sigLabel;
    /** Hoechstmenge, ueber die der Shop nicht hinausgeht (Geld/Grenze): ein "+"-Klick hat die Menge-Zeile nicht erhoeht. */
    private int qtyCap = Integer.MAX_VALUE;
    /** Die Mengenknoepfe wirken nicht: pro Klick auf Kaufen kommt nur {@code perClick} an - dann einfach so oft klicken. */
    private boolean justClosed;
    private boolean qtyBroken;
    private int perClick = 1;
    private double buyTotal;

    // Auktionshaus
    private int queryIndex;
    private int ahPages;
    private String lastAhPage;
    private Listing buying;

    // Einsortieren und Einpacken
    private int arrangeMoves;
    private final List<List<KitEntry>> groups = new ArrayList<>();
    private int groupIndex;
    private BlockPos boxPos;
    private boolean pickaxeSelected;
    private boolean walking;
    private int packedBefore;
    private final Map<String, Integer> toPack = new LinkedHashMap<>();

    public KitRun(Consumer<String> say, Consumer<String> note, Path guiFolder) {
        this.say = say;
        this.note = note;
        this.guiFolder = guiFolder;
    }

    public boolean running() {
        return phase != Phase.IDLE;
    }

    public boolean stopped() {
        return stopped;
    }

    public double spent() {
        return spent;
    }

    // ------------------------------------------------------------------ Start

    public void start(MinecraftClient mc, Plan plan) {
        this.plan = plan;
        spent = 0;
        stopped = false;
        needs.clear();
        catalog.clear();
        categories.clear();

        // Was fehlt - pro Ware zusammengezaehlt. Beim Einpacken zaehlt nur, was lose im Inventar liegt.
        Map<String, Need> byKey = new LinkedHashMap<>();
        for (KitEntry e : plan.kit()) {
            ItemSpec.Parsed p = ItemSpec.decode(e.ware(), mc);
            if (p.spec() == null) {
                say.accept("Kit-Zeile nicht lesbar: " + p.error());
                continue;
            }
            if (e.maxUnit() <= 0) {
                say.accept(p.spec().name() + ": kein Hoechstpreis - wird nicht gekauft.");
                continue;
            }
            ItemSpec spec = p.spec();
            Need n = byKey.computeIfAbsent(spec.key(), k -> new Need(k, spec.name(), spec.stack(), k::equals, e.maxUnit(), spec.queries(), 0));
            n.missing += e.count();
        }
        for (AnyOf a : plan.anyOf()) {
            Need n = new Need("any:" + a.name(), a.name(), ItemStack.EMPTY, a.accepts(), a.maxUnit(), List.of(), a.count());
            n.any = a;
            n.shopKey = null;
            byKey.put(n.key, n);
        }
        for (AhWant w : plan.ahWants()) {
            Need n = new Need("ah:" + w.name(), w.name(), ItemStack.EMPTY, w.accepts(), w.maxUnit(), w.queries(), w.count());
            n.ahOnly = true;
            byKey.put(n.key, n);
        }
        for (Need n : byKey.values()) {
            n.missing -= count(mc, n.matches, plan.pack() ? 35 : KitEntry.OFFHAND);
            if (n.missing > 0) needs.add(n);
        }

        if (plan.pack()) {
            int shulkers = 2 - emptyShulkers(mc);
            if (shulkers > 0) {
                if (plan.shulkerMax() <= 0) {
                    say.accept("Zum Einpacken fehlen " + shulkers + " leere Shulkerkisten und es ist kein Preis dafuer gesetzt.");
                } else {
                    ItemStack box = new ItemStack(Items.SHULKER_BOX);
                    needs.add(new Need("minecraft:shulker_box", "Shulkerkiste", box, k -> k.endsWith("shulker_box"), plan.shulkerMax(),
                        List.of("shulker", "shulker box", "shulker_box"), shulkers));
                }
            }
        }

        if (needs.isEmpty()) {
            say.accept("Alles fürs Kit ist schon da - nichts zu kaufen.");
            afterBuying(mc);
            return;
        }
        StringBuilder sb = new StringBuilder("Fehlt: ");
        for (Need n : needs) sb.append(n.missing).append("x ").append(n.name).append(", ");
        say.accept(sb.substring(0, sb.length() - 2));

        clicks = 0;
        // Alles nur im Auktionshaus zu haben: gar nicht erst in den Shop
        if (needs.stream().allMatch(n -> n.ahOnly)) {
            startAh(mc);
            return;
        }
        // Shop schon bekannt: direkt zur Ware
        if (useKnownCatalog(mc)) {
            note.accept("Shop-Katalog bekannt - direkt zur Ware.");
            startShopBuys(mc);
            return;
        }
        command(mc, "shop", Phase.SHOP_OPEN);
    }

    private static String serverId(MinecraftClient mc) {
        return mc.getCurrentServerEntry() != null ? mc.getCurrentServerEntry().address : "lokal";
    }

    /** Den gemerkten Katalog nehmen, wenn er fuer diesen Server gilt und alles Gesuchte drin steht (oder er vollstaendig ist). */
    private boolean useKnownCatalog(MinecraftClient mc) {
        if (KNOWN_CATALOG.isEmpty() || !serverId(mc).equals(knownServer)) return false;
        categories.addAll(KNOWN_CATEGORIES);
        catalog.putAll(KNOWN_CATALOG);
        if (knownComplete || shopNeedsFound()) return true;
        categories.clear();
        catalog.clear();
        return false;
    }

    /** Steht fuer jede Ware, die es im Shop geben koennte, schon etwas Passendes im Katalog? */
    private boolean shopNeedsFound() {
        for (Need n : needs) {
            if (n.ahOnly || n.missing <= 0) continue;
            boolean found = n.any != null ? catalog.keySet().stream().anyMatch(n.matches) : catalog.containsKey(n.shopKey);
            if (!found) return false;
        }
        return true;
    }

    private void rememberCatalog(MinecraftClient mc, boolean complete) {
        knownServer = serverId(mc);
        knownComplete = complete;
        KNOWN_CATEGORIES.clear();
        KNOWN_CATEGORIES.addAll(categories);
        KNOWN_CATALOG.clear();
        KNOWN_CATALOG.putAll(catalog);
    }

    private static void forgetCatalog() {
        knownServer = null;
        knownComplete = false;
        KNOWN_CATEGORIES.clear();
        KNOWN_CATALOG.clear();
    }

    public void abort(MinecraftClient mc, String why) {
        if (phase == Phase.IDLE) return;
        say.accept("Abgebrochen: " + why);
        closeAny(mc);
        finish(true);
    }

    // ------------------------------------------------------------------ Takt

    public void tick(MinecraftClient mc) {
        if (phase == Phase.IDLE || mc.player == null || mc.interactionManager == null || mc.getNetworkHandler() == null) return;

        Screen current = mc.currentScreen;
        if (current != null && !(current instanceof HandledScreen<?>)) {
            abort(mc, "anderes Fenster offen");
            return;
        }
        if (sendPending(mc)) return;

        switch (phase) {
            case SHOP_BOUGHT -> {
                waitShopArrival(mc);
                return;
            }
            case AH_CONFIRMED -> {
                waitAhArrival(mc);
                return;
            }
            case ARRANGE -> {
                arrangeStep(mc);
                return;
            }
            case PACK_PLACE -> {
                waitPlaced(mc);
                return;
            }
            case PACK_FILL -> {
                fillStep(mc);
                return;
            }
            case PACK_BREAK -> {
                breakStep(mc);
                return;
            }
            case PACK_PICKUP -> {
                waitPickup(mc);
                return;
            }
            default -> {
            }
        }

        if (phase == Phase.AH_CLICKED && buying != null && count(mc, need.matches, KitEntry.OFFHAND) >= countBefore + buying.count()) {
            ahBought(mc);
            return;
        }

        if (!(current instanceof HandledScreen<?> handled) || current == awaitingReplacementOf) {
            if (--timeout > 0) return;
            timedOut(mc);
            return;
        }
        // Ein offenes Menue, in dem nichts weitergeht: nie ewig davor stehen bleiben
        if (++stall > STALL_TICKS) {
            record(handled);
            note.accept("Menue hing " + STALL_TICKS / 20 + " s ohne Fortschritt (" + phase + ").");
            closeAny(mc);
            stall = 0;
            timedOut(mc);
            return;
        }
        if (handled != screen) {
            screen = handled;
            awaitingReplacementOf = null;
            signature = 0;
            stable = 0;
            seen = 0;
            wait = plan.clickDelayTicks() + random.nextInt(Math.max(1, plan.clickDelayTicks() / 2 + 1));
            return;
        }
        int now = ItemRecognizer.menu(handled).hashCode();
        // Aendert sich das Menue staendig (Animation, Countdown im Lore), wird es nach CHURN_TICKS trotzdem gelesen
        boolean churning = ++seen >= CHURN_TICKS;
        if (now != signature && !churning) {
            signature = now;
            stable = 0;
            return;
        }
        if (!churning && ++stable < STABLE_TICKS || --wait > 0) return;
        stall = 0;

        switch (phase) {
            case SHOP_OPEN -> shopMain(mc, handled);
            case SHOP_CATEGORY -> shopCategory(mc, handled);
            case SHOP_NAV_MAIN -> navMain(mc, handled);
            case SHOP_NAV_CATEGORY -> navCategory(mc, handled);
            case SHOP_BUY -> shopBuy(mc, handled);
            case AH_SEARCH -> ahMenu(mc, handled);
            case AH_CLICKED -> ahConfirm(mc, handled);
            case PACK_OPEN -> {
                if (handled.getScreenHandler() instanceof ShulkerBoxScreenHandler) {
                    phase = Phase.PACK_FILL;
                    wait = 4;
                } else {
                    stop(mc, "statt der Shulkerkiste ging ein anderes Menue auf.");
                }
            }
            default -> {
            }
        }
    }

    private void timedOut(MinecraftClient mc) {
        switch (phase) {
            case SHOP_OPEN, SHOP_CATEGORY -> {
                say.accept("Shop nicht lesbar" + (plan.shopOnly() ? "." : " - alles aus dem Auktionshaus."));
                startAh(mc);
            }
            case SHOP_NAV_MAIN, SHOP_NAV_CATEGORY, SHOP_BUY -> {
                forgetCatalog();
                say.accept(need.name + ": Shop kam nicht weiter" + (plan.shopOnly() ? "." : " - versuche das Auktionshaus."));
                nextShopNeed(mc);
            }
            case AH_SEARCH -> {
                if (queryIndex + 1 < need.queries.size()) {
                    queryIndex++;
                    resetPages();
                    command(mc, "ah " + need.queries.get(queryIndex), Phase.AH_SEARCH);
                } else {
                    say.accept(need.name + ": im Auktionshaus nichts gefunden.");
                    nextAhNeed(mc);
                }
            }
            case AH_CLICKED -> stop(mc, "nach dem Klick aufs Angebot kam kein Menue und keine Ware - nichts gekauft.");
            case PACK_OPEN -> stop(mc, "die Shulkerkiste liess sich nicht oeffnen.");
            default -> stop(mc, "der Server hat kein Menue geoeffnet (" + phase + ").");
        }
    }

    // ------------------------------------------------------------------ Shop: Katalog

    private void shopMain(MinecraftClient mc, HandledScreen<?> handled) {
        if (categories.isEmpty()) {
            for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
                if (s.itemKey() == null || s.itemKey().equals("minecraft:barrier") || s.itemKey().contains("glass_pane")) continue;
                categories.add(s.slot());
            }
            categoryIndex = 0;
            if (categories.isEmpty()) {
                record(handled);
                say.accept("Shop ohne Kategorien" + (plan.shopOnly() ? "." : " - alles aus dem Auktionshaus."));
                startAh(mc);
                return;
            }
        }
        if (categoryIndex >= categories.size()) {
            note.accept("Shop-Katalog: " + catalog.size() + " Items");
            rememberCatalog(mc, true);
            startShopBuys(mc);
            return;
        }
        phase = Phase.SHOP_CATEGORY;
        click(mc, handled, handled.getScreenHandler().getSlot(categories.get(categoryIndex)), 0);
    }

    private void shopCategory(MinecraftClient mc, HandledScreen<?> handled) {
        for (SlotSnapshot s : ItemRecognizer.menu(handled)) {
            for (String line : s.lore()) {
                Matcher m = SHOP_PRICE.matcher(line.trim());
                if (m.find() && s.itemKey() != null) catalog.putIfAbsent(s.itemKey(), new ShopItem(categoryIndex, s.slot(), Money.parse(m.group(1))));
            }
        }
        categoryIndex++;
        // Alles Gesuchte gefunden: nicht weiter durchklicken
        if (categoryIndex < categories.size() && shopNeedsFound()) {
            note.accept("Shop: alles Gesuchte gefunden - Rest nicht durchgeklickt.");
            rememberCatalog(mc, false);
            startShopBuys(mc);
            return;
        }
        Slot back = findButton(handled, "zurück");
        if (back == null) back = findButton(handled, "zurueck");
        if (back == null) back = findButton(handled, "zrugg");
        if (back != null) {
            phase = Phase.SHOP_OPEN;
            click(mc, handled, back, 0);
        } else {
            command(mc, "shop", Phase.SHOP_OPEN);
        }
    }

    // ------------------------------------------------------------------ Shop: Kaufen

    private void startShopBuys(MinecraftClient mc) {
        needIndex = -1;
        nextShopNeed(mc);
    }

    private void nextShopNeed(MinecraftClient mc) {
        while (++needIndex < needs.size()) {
            Need n = needs.get(needIndex);
            if (n.missing <= 0) continue;
            if (n.any != null) {
                n.shopKey = bestSort(n);
                if (n.shopKey == null) {
                    say.accept(String.format(Locale.ROOT, "%s: im Shop nichts Passendes bis %s/Stk.", n.name, Money.format(n.maxUnit)));
                    continue;
                }
            }
            ShopItem item = catalog.get(n.shopKey);
            if (item == null) {
                say.accept(n.name + ": nicht im Shop-Katalog (" + catalog.size() + " Items gelesen)" + orAh());
                continue;
            }
            if (item.price() > n.maxUnit) {
                say.accept(String.format(Locale.ROOT, "%s: Shop %s/Stk ueber dem Hoechstpreis %s%s", n.name,
                    Money.format(item.price()), Money.format(n.maxUnit), orAh()));
                continue;
            }
            need = n;
            clicks = 0;
            command(mc, "shop", Phase.SHOP_NAV_MAIN);
            return;
        }
        startAh(mc);
    }

    private void navMain(MinecraftClient mc, HandledScreen<?> handled) {
        ShopItem item = catalog.get(need.shopKey);
        if (item.category() >= categories.size()) {
            nextShopNeed(mc);
            return;
        }
        phase = Phase.SHOP_NAV_CATEGORY;
        click(mc, handled, handled.getScreenHandler().getSlot(categories.get(item.category())), 0);
    }

    private void navCategory(MinecraftClient mc, HandledScreen<?> handled) {
        ShopItem item = catalog.get(need.shopKey);
        Slot slot = handled.getScreenHandler().getSlot(item.slot());
        if (!need.shopKey.equals(ItemRecognizer.key(slot.getStack()))) {
            record(handled);
            say.accept(need.name + ": im Shop an anderer Stelle" + orAh());
            forgetCatalog();
            nextShopNeed(mc);
            return;
        }
        clicks = 0;
        noFeedback = false;
        clickedQty = false;
        qtyBroken = false;
        assumedQty = 1;
        qtyCap = Integer.MAX_VALUE;
        phase = Phase.SHOP_BUY;
        click(mc, handled, slot, 0);
    }

    /** "Kaufen": Menge einstellen, Gesamtpreis pruefen, kaufen. */
    private void shopBuy(MinecraftClient mc, HandledScreen<?> handled) {
        ShopItem item = catalog.get(need.shopKey);
        Slot buy = null;
        double total = -1;
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            Matcher m = BUY_TOTAL.matcher(ItemRecognizer.plain(slot.getStack().getName()).trim());
            if (m.find()) {
                buy = slot;
                total = Money.parse(m.group(1));
            }
        }
        if (buy == null || total <= 0) {
            record(handled);
            say.accept(need.name + ": Kaufen-Menue nicht erkannt" + orAh());
            closeAny(mc);
            nextShopNeed(mc);
            return;
        }

        int shown = centerCount(handled);
        // Steht die Menge am Kaufen-Knopf ("Menge: 2"), gilt die - die Mitte zeigt bei Totems & Co. immer 1
        int label = buyQty(buy);
        if (clickedQty) {
            clickedQty = false;
            if (label > 0) {
                // "+" geklickt, Menge blieb gleich: der Shop laesst nicht mehr zu (Geld, Grenze) - nicht blind weiterzaehlen
                if (label == sigLabel && pendingQty > label) {
                    qtyCap = label;
                    note.accept("Shop laesst hoechstens " + label + " zu.");
                }
            } else if (!noFeedback && total == sigTotal && shown == sigCount) {
                noFeedback = true;
                assumedQty = pendingQty;
                note.accept("Kaufen-Menue zeigt die Menge nicht an - rechne selbst mit.");
            }
        }
        int fromLabel = (int) Math.round(total / item.price());
        int amount = qtyBroken ? perClick : label > 0 ? label : noFeedback ? assumedQty : Math.max(fromLabel, shown);
        int target = Math.min(Math.min(need.missing, 64), qtyCap);
        // Was nicht stapelt (Totems), braucht pro Stueck einen freien Platz - mehr kaeme nicht an oder fiele auf den Boden
        if (!need.sample.isEmpty() && need.sample.getMaxCount() == 1) {
            int free = freeSlots(mc);
            if (free <= 0) {
                say.accept(need.name + ": kein freier Platz im Inventar" + orAh());
                closeAny(mc);
                nextShopNeed(mc);
                return;
            }
            target = Math.min(target, free);
        }

        // Der Shop sagt selbst, dass das Geld nicht reicht: nicht klicken (es kaeme ohnehin nichts an)
        if (moneyShort(handled, buy)) {
            record(handled);
            say.accept(need.name + ": laut Shop nicht genug Geld" + orAh());
            closeAny(mc);
            nextShopNeed(mc);
            return;
        }
        if (!qtyBroken && amount != target) {
            if (++clicks > MAX_AMOUNT_CLICKS) {
                say.accept(need.name + ": Menge laesst sich nicht einstellen" + orAh());
                closeAny(mc);
                nextShopNeed(mc);
                return;
            }
            String name;
            int diff = target - amount;
            if (target == 64 && findButton(handled, "=64") != null) name = "=64";
            else if (diff >= 10) name = "+10";
            else if (diff > 0) name = "+1";
            else if (diff <= -10) name = "-10";
            else name = "-1";
            Slot button = findButton(handled, name);
            if (button == null) {
                say.accept(need.name + ": Knopf \"" + name + "\" fehlt" + orAh());
                closeAny(mc);
                nextShopNeed(mc);
                return;
            }
            int next = switch (name) {
                case "=64" -> 64;
                case "+10" -> amount + 10;
                case "+1" -> amount + 1;
                case "-10" -> Math.max(1, amount - 10);
                default -> Math.max(1, amount - 1);
            };
            if (noFeedback && label <= 0) {
                assumedQty = next;
            } else {
                clickedQty = true;
                pendingQty = next;
                sigTotal = total;
                sigCount = shown;
                sigLabel = label;
            }
            reread(Phase.SHOP_BUY);
            clickRaw(mc, handled, button);
            return;
        }

        // Zeigt der Knopf den Gesamtpreis, muss er zur Menge passen; sonst reicht die Obergrenze (Stueckpreis x Menge)
        boolean labelDynamic = !noFeedback && fromLabel == amount;
        if (labelDynamic && Math.abs(total - item.price() * amount) > 1 || total > need.maxUnit * amount + 0.5) {
            record(handled);
            say.accept(String.format(Locale.ROOT, "%s: Gesamtpreis %s passt nicht zu %dx %s - nicht gekauft.", need.name,
                Money.format(total), amount, Money.format(item.price())));
            closeAny(mc);
            nextShopNeed(mc);
            return;
        }

        if (!plan.live()) {
            say.accept(String.format(Locale.ROOT, "Probelauf - wuerde im Shop %dx %s fuer %s kaufen.", amount, need.name, Money.format(total)));
            need.missing -= amount;
            closeAny(mc);
            if (need.missing > 0) needIndex--;
            nextShopNeed(mc);
            return;
        }

        countBefore = count(mc, need.matches, KitEntry.OFFHAND);
        buyAmount = amount;
        buyTotal = total;
        phase = Phase.SHOP_BOUGHT;
        timeout = ARRIVAL_TIMEOUT;
        clickRaw(mc, handled, buy);
    }

    /** Freie Plaetze im Hauptinventar (ohne Ruestung und Nebenhand). */
    private static int freeSlots(MinecraftClient mc) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    /** Menge aus dem Lore des Kaufen-Knopfs ("Menge: 2"); -1, wenn dort keine steht. */
    private static int buyQty(Slot buy) {
        for (String line : snapshot(buy).lore()) {
            Matcher m = BUY_QTY.matcher(line.trim());
            if (m.find()) return Integer.parseInt(m.group(1));
        }
        return -1;
    }

    /**
     * Sagt der Kaufen-Knopf (Name oder Lore) oder der Name eines anderen Knopfs, dass das Geld nicht reicht? Das Lore
     * anderer Knoepfe zaehlt nicht: "Inventar füllen" schreibt "Nicht genug Geld.", sobald das volle Inventar zu teuer
     * waere - die eingestellte Menge kann trotzdem bezahlbar sein.
     */
    private static boolean moneyShort(HandledScreen<?> handled, Slot buy) {
        for (String line : snapshot(buy).lore()) if (NO_MONEY.matcher(line).find()) return true;
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            if (NO_MONEY.matcher(ItemRecognizer.plain(slot.getStack().getName())).find()) return true;
        }
        return false;
    }

    /** Stueckzahl der Ware in der Mitte des Kaufen-Menues (zeigt manchmal die gewaehlte Menge). */
    private int centerCount(HandledScreen<?> handled) {
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            if (need.shopKey.equals(ItemRecognizer.key(slot.getStack()))) return slot.getStack().getCount();
        }
        return 0;
    }

    private void waitShopArrival(MinecraftClient mc) {
        int got = count(mc, need.matches, KitEntry.OFFHAND) - countBefore;
        boolean partial = false;
        if (got < buyAmount) {
            if (--timeout > 0) return;
            if (got <= 0) {
                if (mc.currentScreen instanceof HandledScreen<?> h) record(h);
                say.accept(need.name + ": Shop-Kauf kam nicht an (Geld? Inventar voll?) - weiter mit dem Rest.");
                closeAny(mc);
                nextShopNeed(mc);
                return;
            }
            // Es kam etwas an, aber weniger als eingestellt: die Mengenknoepfe wirken nicht - ab jetzt pro Klick so viel
            partial = true;
            qtyBroken = true;
            perClick = got;
            note.accept("Mengenknoepfe wirken nicht - kaufe " + got + " pro Klick.");
        }
        double paid = catalog.get(need.shopKey).price() * got;
        need.missing -= got;
        spent += paid;
        say.accept(String.format(Locale.ROOT, "Shop: %dx %s fuer %s gekauft.", got, need.name, Money.format(paid)));
        if (need.missing > 0) {
            clicks = 0;
            reread(Phase.SHOP_BUY);
        } else {
            closeAny(mc);
            nextShopNeed(mc);
        }
    }

    // ------------------------------------------------------------------ Auktionshaus

    /** Beste Sorte im Shop fuer "irgendeine passende Ware": meister Wert pro Dollar, nicht ueber dem Hoechstpreis. */
    private String bestSort(Need n) {
        String best = null;
        double bestScore = 0;
        for (Map.Entry<String, ShopItem> e : catalog.entrySet()) {
            double price = e.getValue().price();
            if (price <= 0 || price > n.maxUnit || !n.any.accepts().test(e.getKey())) continue;
            double score = n.any.worth().applyAsDouble(e.getKey()) / price;
            if (score > bestScore) {
                bestScore = score;
                best = e.getKey();
            }
        }
        return best;
    }

    private String orAh() {
        return plan.shopOnly() ? "." : " - Auktionshaus.";
    }

    private void startAh(MinecraftClient mc) {
        if (plan.shopOnly()) {
            afterBuying(mc);
            return;
        }
        needIndex = -1;
        nextAhNeed(mc);
    }

    private void nextAhNeed(MinecraftClient mc) {
        while (++needIndex < needs.size()) {
            Need n = needs.get(needIndex);
            if (n.missing <= 0) continue;
            need = n;
            searchAh(mc);
            return;
        }
        afterBuying(mc);
    }

    private void searchAh(MinecraftClient mc) {
        queryIndex = 0;
        clicks = 0;
        resetPages();
        command(mc, "ah " + need.queries.getFirst(), Phase.AH_SEARCH);
    }

    private void resetPages() {
        ahPages = 0;
        lastAhPage = null;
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
            Slot view = findButton(handled, "deine auktionen");
            if (view != null && ++clicks <= MAX_VIEW_CLICKS + MAX_FILTER_CLICKS) {
                click(mc, handled, view, 0);
                return;
            }
            stop(mc, "das Auktionshaus zeigt deine eigenen Auktionen und laesst sich nicht zurueckschalten.");
            return;
        }

        // Das billigste passende Angebot auf dieser Seite
        Listing best = null;
        int bestSlot = -1;
        int matching = 0;
        StringBuilder sig = new StringBuilder();
        for (SlotSnapshot s : slots) {
            Listing l = GuiParser.parseListing(s, now);
            if (l == null) continue;
            sig.append(l.itemKey()).append(l.price()).append(l.seller()).append('|');
            if (!need.matches.test(l.itemKey()) || !l.tradeable()) continue;
            if (plan.self() != null && l.seller().equalsIgnoreCase(plan.self())) continue;
            matching++;
            if (l.unitPrice() > need.maxUnit) continue;
            if (l.count() > need.missing && l.price() > need.maxUnit * need.missing) continue;
            if (best == null || l.unitPrice() < best.unitPrice()) {
                best = l;
                bestSlot = s.slot();
            }
        }
        boolean samePage = sig.toString().equals(lastAhPage);
        lastAhPage = sig.toString();
        if (!samePage) ahPages++;

        if (best == null) {
            Slot next = findButton(handled, "nächste seite");
            if (next == null) next = findButton(handled, "naechste seite");
            // Sortiert nach niedrigstem Preis: weiter hinten wird es nur teurer - blaettern nur, solange die Ware noch gar nicht auftauchte
            if (matching == 0 && !samePage && next != null && ahPages < MAX_AH_PAGES) {
                click(mc, handled, next, 0);
                return;
            }
            if (matching == 0 && queryIndex + 1 < need.queries.size()) {
                queryIndex++;
                resetPages();
                clicks = 0;
                command(mc, "ah " + need.queries.get(queryIndex), Phase.AH_SEARCH);
                return;
            }
            say.accept(String.format(Locale.ROOT, "%s: kein Angebot bis %s/Stk - fehlen noch %d.", need.name, Money.format(need.maxUnit), need.missing));
            nextAhNeed(mc);
            return;
        }

        if (!plan.live()) {
            say.accept(String.format(Locale.ROOT, "Probelauf - wuerde im Auktionshaus %dx %s fuer %s kaufen (%s/Stk).", best.count(), need.name,
                Money.format(best.price()), Money.format(best.unitPrice())));
            need.missing -= best.count();
            nextAhNeed(mc);
            return;
        }

        buying = best;
        countBefore = count(mc, need.matches, KitEntry.OFFHAND);
        say.accept(String.format(Locale.ROOT, "Kaufe im Auktionshaus: %dx %s fuer %s.", best.count(), need.name, Money.format(best.price())));
        phase = Phase.AH_CLICKED;
        click(mc, handled, handled.getScreenHandler().getSlot(bestSlot), 0);
    }

    private void ahConfirm(MinecraftClient mc, HandledScreen<?> handled) {
        List<SlotSnapshot> slots = ItemRecognizer.menu(handled);
        record(handled);
        ParsedPage page = GuiParser.parse(slots, System.currentTimeMillis());
        if (page.kind() == ParsedPage.Kind.AUCTIONS && page.listings().size() > 1) {
            say.accept("Angebot war schon weg - naechstes.");
            buying = null;
            searchAh(mc);
            return;
        }
        Slot button = confirmButton(handled, "kauf", "bestätig", "bestaetig", "confirm");
        boolean showsItem = slots.stream().anyMatch(s -> s.itemKey() != null && need.matches.test(s.itemKey()) && s.count() == buying.count());
        if (button == null || !showsItem) {
            stop(mc, "unbekanntes Menue nach dem Klick aufs Angebot - nichts gekauft. Es liegt jetzt in coconut/market/gui.");
            return;
        }
        for (SlotSnapshot s : slots) {
            for (String line : s.lore()) {
                String t = line.trim();
                if (!t.toLowerCase(Locale.ROOT).startsWith("preis:")) continue;
                double shown = Money.parse(t.substring(6));
                if (shown > 0 && shown > buying.price() + 0.5) {
                    stop(mc, "Bestaetigung zeigt einen hoeheren Preis (" + Money.format(shown) + ") - nichts gekauft.");
                    return;
                }
            }
        }
        phase = Phase.AH_CONFIRMED;
        timeout = ARRIVAL_TIMEOUT;
        clickRaw(mc, handled, button);
    }

    private void waitAhArrival(MinecraftClient mc) {
        if (count(mc, need.matches, KitEntry.OFFHAND) >= countBefore + buying.count()) {
            ahBought(mc);
            return;
        }
        if (--timeout > 0) return;
        stop(mc, "bestaetigt, aber die Ware kam nicht ins Inventar. Schau unter /ah -> \"Deine Auktionen\" -> Gekaufte nach.");
    }

    private void ahBought(MinecraftClient mc) {
        need.missing -= buying.count();
        spent += buying.price();
        say.accept("Gekauft.");
        buying = null;
        if (need.missing > 0) searchAh(mc);
        else nextAhNeed(mc);
    }

    // ------------------------------------------------------------------ Danach: behalten oder einpacken

    private void afterBuying(MinecraftClient mc) {
        closeAny(mc);
        for (Need n : needs) if (n.missing > 0) say.accept("Fehlt noch: " + n.missing + "x " + n.name);
        if (!plan.live() || plan.shopOnly()) {
            finish(false);
            return;
        }
        if (plan.pack()) startPacking(mc);
        else startArranging(mc);
    }

    /** Behalten: Ruestung, Hotbar und Nebenhand auf die Plaetze aus dem Kit. */
    private void startArranging(MinecraftClient mc) {
        arrangeMoves = 0;
        phase = Phase.ARRANGE;
        wait = AFTER_CLOSE;
    }

    private void arrangeStep(MinecraftClient mc) {
        if (--wait > 0) return;
        PlayerInventory inv = mc.player.getInventory();
        for (KitEntry e : plan.kit()) {
            if (!e.armorOrHotbar()) continue;
            ItemSpec.Parsed p = ItemSpec.decode(e.ware(), mc);
            if (p.spec() == null) continue;
            String key = p.spec().key();
            if (key.equals(ItemRecognizer.key(inv.getStack(e.slot())))) continue;

            // Eine passende Ware, die nicht schon auf ihrem eigenen Kit-Platz liegt
            for (int i = 0; i <= KitEntry.OFFHAND; i++) {
                if (i == e.slot() || !key.equals(ItemRecognizer.key(inv.getStack(i)))) continue;
                if (placedByKit(mc, i, key)) continue;
                // Schlaegt ein Verschieben fehl, wuerde er es endlos neu versuchen
                if (++arrangeMoves > 3 * plan.kit().size() + 5) {
                    say.accept("Einraeumen klappt nicht ganz - den Rest bitte selbst.");
                    finish(false);
                    return;
                }
                InvUtils.move().from(i).to(e.slot());
                wait = 3;
                return;
            }
        }
        say.accept("Kit eingeraeumt.");
        finish(false);
    }

    /** Liegt auf Platz {@code i} schon genau die Ware, die das Kit dort haben will? */
    private boolean placedByKit(MinecraftClient mc, int i, String key) {
        for (KitEntry e : plan.kit()) {
            if (e.slot() != i) continue;
            ItemSpec.Parsed p = ItemSpec.decode(e.ware(), mc);
            return p.spec() != null && key.equals(p.spec().key());
        }
        return false;
    }

    /** Einpacken: Kiste 1 das Inventar, Kiste 2 Ruestung und Hotbar (samt Nebenhand). */
    private void startPacking(MinecraftClient mc) {
        groups.clear();
        List<KitEntry> inventory = new ArrayList<>();
        List<KitEntry> gear = new ArrayList<>();
        for (KitEntry e : plan.kit()) (e.armorOrHotbar() ? gear : inventory).add(e);
        if (!inventory.isEmpty()) groups.add(inventory);
        if (!gear.isEmpty()) groups.add(gear);
        groupIndex = -1;
        nextGroup(mc);
    }

    private void nextGroup(MinecraftClient mc) {
        if (++groupIndex >= groups.size()) {
            say.accept("Kit eingepackt.");
            finish(false);
            return;
        }
        toPack.clear();
        for (KitEntry e : groups.get(groupIndex)) {
            ItemSpec.Parsed p = ItemSpec.decode(e.ware(), mc);
            if (p.spec() != null) toPack.merge(p.spec().key(), e.count(), Integer::sum);
        }

        int box = emptyShulkerSlot(mc);
        if (box == -1) {
            stop(mc, "keine leere Shulkerkiste im Inventar - Kiste " + (groupIndex + 1) + " nicht gepackt.");
            return;
        }
        int hotbar = box <= 8 ? box : mc.player.getInventory().getSelectedSlot();
        if (box > 8) InvUtils.move().from(box).toHotbar(hotbar);

        BlockPos pos = null;
        PlacePlan placePlan = null;
        BlockPos feet = mc.player.getBlockPos();
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos candidate = feet.offset(d);
            // Frei, und darueber auch - sonst geht der Deckel nicht auf
            if (!mc.world.getBlockState(candidate).isReplaceable() || !mc.world.getBlockState(candidate.up()).isAir()) continue;
            if (candidate.equals(feet) || !mc.world.getOtherEntities(null, new net.minecraft.util.math.Box(candidate)).isEmpty()) continue;
            PlacePlan p = PlacePlan.of(candidate, Direction.DOWN, 4.5, false);
            if (p == null) continue;
            pos = candidate;
            placePlan = p;
            break;
        }
        if (pos == null) {
            stop(mc, "kein freier Platz neben dir, um die Shulkerkiste abzustellen.");
            return;
        }

        boxPos = pos;
        PlacePlan chosen = placePlan;
        int slot = hotbar;
        InvUtils.swap(slot, false);
        float[] angles = angles(mc, chosen.hit());
        Rotations.rotate(angles[0], angles[1], 90, () -> chosen.click(slot, false));
        phase = Phase.PACK_PLACE;
        timeout = 40;
    }

    private void waitPlaced(MinecraftClient mc) {
        if (Block.getBlockFromItem(mc.world.getBlockState(boxPos).getBlock().asItem()) instanceof ShulkerBoxBlock) {
            Vec3d top = Vec3d.ofCenter(boxPos).add(0, 0.5, 0);
            note.accept("Kiste " + (groupIndex + 1) + " steht bei " + boxPos.toShortString());
            float[] a = angles(mc, top);
            phase = Phase.PACK_OPEN;
            screen = null;
            awaitingReplacementOf = null;
            timeout = MENU_TIMEOUT;
            Rotations.rotate(a[0], a[1], 90, () -> BlockUtils.interact(new BlockHitResult(top, Direction.UP, boxPos, false), Hand.MAIN_HAND, true));
            return;
        }
        if (--timeout > 0) return;
        stop(mc, "die Shulkerkiste liess sich nicht abstellen.");
    }

    /** Pro Schritt ein Shift-Klick: ein passender Stapel aus dem Inventar in die Kiste. */
    private void fillStep(MinecraftClient mc) {
        if (--wait > 0) return;
        if (!(mc.currentScreen instanceof HandledScreen<?> handled) || !(handled.getScreenHandler() instanceof ShulkerBoxScreenHandler)) {
            stop(mc, "die Shulkerkiste ist zu.");
            return;
        }
        for (Map.Entry<String, Integer> e : toPack.entrySet()) {
            if (e.getValue() <= 0) continue;
            for (Slot slot : handled.getScreenHandler().slots) {
                if (!(slot.inventory instanceof PlayerInventory) || slot.getStack().isEmpty()) continue;
                if (!e.getKey().equals(ItemRecognizer.key(slot.getStack()))) continue;
                e.setValue(e.getValue() - slot.getStack().getCount());
                mc.interactionManager.clickSlot(handled.getScreenHandler().syncId, slot.id, 0, SlotActionType.QUICK_MOVE, mc.player);
                wait = 3;
                return;
            }
            // Nichts mehr davon im Inventar
            e.setValue(0);
        }
        note.accept("Kiste " + (groupIndex + 1) + " gefuellt");
        mc.player.closeHandledScreen();
        packedBefore = filledShulkers(mc);
        pickaxeSelected = false;
        phase = Phase.PACK_BREAK;
        timeout = BREAK_TIMEOUT;
        wait = AFTER_CLOSE;
    }

    private void breakStep(MinecraftClient mc) {
        if (--wait > 0) return;
        if (mc.world.getBlockState(boxPos).isAir()) {
            note.accept("Kiste " + (groupIndex + 1) + " abgebaut");
            phase = Phase.PACK_PICKUP;
            timeout = PICKUP_TIMEOUT;
            return;
        }
        if (--timeout <= 0) {
            stop(mc, "die Shulkerkiste liess sich nicht abbauen.");
            return;
        }
        if (!pickaxeSelected) {
            pickaxeSelected = true;
            var pick = InvUtils.findInHotbar(stack -> stack.isIn(net.minecraft.registry.tag.ItemTags.PICKAXES));
            if (pick.found()) InvUtils.swap(pick.slot(), false);
        }
        Vec3d center = Vec3d.ofCenter(boxPos);
        float[] a = angles(mc, center);
        mc.player.setYaw(a[0]);
        mc.player.setPitch(a[1]);
        mc.interactionManager.updateBlockBreakingProgress(boxPos, Direction.UP);
        mc.player.swingHand(Hand.MAIN_HAND);
    }

    /** Die abgebaute Kiste aufheben - liegt sie ausser Reichweite, hinlaufen. */
    private void waitPickup(MinecraftClient mc) {
        if (filledShulkers(mc) > packedBefore) {
            walk(mc, false);
            say.accept("Kiste " + (groupIndex + 1) + " gepackt.");
            nextGroup(mc);
            return;
        }
        if (--timeout <= 0) {
            walk(mc, false);
            stop(mc, mc.world.getBlockState(boxPos).isAir() ? "die gepackte Shulkerkiste liegt noch am Boden - bitte aufheben."
                : "die Shulkerkiste steht noch (Server hat das Abbauen nicht angenommen) - bitte selbst abbauen.");
            return;
        }
        ItemEntity drop = null;
        for (ItemEntity e : mc.world.getEntitiesByClass(ItemEntity.class, mc.player.getBoundingBox().expand(6), e -> isShulker(e.getStack()))) {
            if (drop == null || e.squaredDistanceTo(mc.player) < drop.squaredDistanceTo(mc.player)) drop = e;
        }
        if (drop == null || drop.squaredDistanceTo(mc.player) < 0.8) {
            walk(mc, false);
            return;
        }
        mc.player.setYaw(angles(mc, drop.getEntityPos())[0]);
        walk(mc, true);
    }

    private void walk(MinecraftClient mc, boolean on) {
        if (!on && !walking) return;
        walking = on;
        mc.options.forwardKey.setPressed(on);
    }

    // ------------------------------------------------------------------ Helfer

    private void stop(MinecraftClient mc, String why) {
        if (mc.currentScreen instanceof HandledScreen<?> h) record(h);
        say.accept("Gestoppt: " + why);
        closeAny(mc);
        finish(true);
    }

    private void finish(boolean stop) {
        if (walking) walk(net.minecraft.client.MinecraftClient.getInstance(), false);
        stopped = stop;
        phase = Phase.IDLE;
        screen = null;
        awaitingReplacementOf = null;
        pendingCommand = null;
        buying = null;
    }

    private void closeAny(MinecraftClient mc) {
        if (mc.player != null && mc.currentScreen instanceof HandledScreen<?>) {
            mc.player.closeHandledScreen();
            justClosed = true;
        }
    }

    /** Befehle nie bei offenem Menue - HugoSMP fuehrt sie dann nicht aus. Erst schliessen, kurz warten. */
    private void command(MinecraftClient mc, String command, Phase next) {
        phase = next;
        screen = null;
        awaitingReplacementOf = null;
        timeout = MENU_TIMEOUT;
        stall = 0;
        pendingCommand = command;
        pendingDelay = 0;
        if (mc.currentScreen instanceof HandledScreen<?>) {
            mc.player.closeHandledScreen();
            pendingDelay = AFTER_CLOSE;
        } else if (justClosed) {
            pendingDelay = AFTER_CLOSE; // gerade erst geschlossen: der Server fuehrt den Befehl sonst vor dem Schliessen aus
        }
        justClosed = false;
    }

    private boolean sendPending(MinecraftClient mc) {
        if (pendingCommand == null) return false;
        if (pendingDelay-- > 0) return true;
        mc.getNetworkHandler().sendChatCommand(pendingCommand);
        note.accept("/" + pendingCommand);
        pendingCommand = null;
        timeout = MENU_TIMEOUT;
        return true;
    }

    private void reread(Phase next) {
        phase = next;
        screen = null;
        awaitingReplacementOf = null;
        timeout = MENU_TIMEOUT;
        stall = 0;
    }

    private void click(MinecraftClient mc, HandledScreen<?> handled, Slot slot, int button) {
        screen = null;
        awaitingReplacementOf = handled;
        timeout = MENU_TIMEOUT;
        stall = 0;
        mc.interactionManager.clickSlot(handled.getScreenHandler().syncId, slot.id, button, SlotActionType.PICKUP, mc.player);
    }

    private static void clickRaw(MinecraftClient mc, HandledScreen<?> handled, Slot slot) {
        mc.interactionManager.clickSlot(handled.getScreenHandler().syncId, slot.id, 0, SlotActionType.PICKUP, mc.player);
    }

    private void record(HandledScreen<?> handled) {
        GuiRecorder.record(handled, guiFolder);
    }

    private static SlotSnapshot snapshot(Slot slot) {
        return ItemRecognizer.snapshot(slot.id, slot.getStack());
    }

    /** Wie viel passende Ware im Inventar liegt (Getragenes zaehlt auch abgenutzt, gefuellte Kisten nicht) - Plaetze 0 bis {@code last} (35 = ohne Ruestung und Nebenhand). */
    private static int count(MinecraftClient mc, Predicate<String> matches, int last) {
        int n = 0;
        PlayerInventory inv = mc.player.getInventory();
        for (int i = 0; i <= last; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty() || isShulker(stack) && !isEmptyShulker(stack)) continue;
            if (matches.test(ItemRecognizer.key(stack))) n += stack.getCount();
        }
        return n;
    }

    private static boolean isShulker(ItemStack stack) {
        return !stack.isEmpty() && Block.getBlockFromItem(stack.getItem()) instanceof ShulkerBoxBlock;
    }

    private static boolean isEmptyShulker(ItemStack stack) {
        if (!isShulker(stack)) return false;
        ContainerComponent c = stack.get(DataComponentTypes.CONTAINER);
        return c == null || !c.iterateNonEmpty().iterator().hasNext();
    }

    private static int emptyShulkers(MinecraftClient mc) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (isEmptyShulker(mc.player.getInventory().getStack(i))) n += mc.player.getInventory().getStack(i).getCount();
        return n;
    }

    private static int emptyShulkerSlot(MinecraftClient mc) {
        for (int i = 0; i < 36; i++) if (isEmptyShulker(mc.player.getInventory().getStack(i))) return i;
        return -1;
    }

    private static int filledShulkers(MinecraftClient mc) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (isShulker(s) && !isEmptyShulker(s)) n++;
        }
        return n;
    }

    private static float[] angles(MinecraftClient mc, Vec3d target) {
        Vec3d d = target.subtract(mc.player.getEyePos());
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        return new float[] {yaw, pitch};
    }

    private static Slot findButton(HandledScreen<?> handled, String name) {
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            if (ItemRecognizer.plain(slot.getStack().getName()).trim().toLowerCase(Locale.ROOT).equals(name)) return slot;
        }
        return null;
    }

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

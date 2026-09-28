package coconut.market.mc;

import coconut.market.FlipPlanner;
import coconut.market.GuiParser;
import coconut.market.Listing;
import coconut.market.Money;
import coconut.market.ParsedPage;
import coconut.market.SlotSnapshot;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Ein Durchgang des Auktions-Flips: fuer jedes Item der Liste suchen, das billigste Angebot
 * kaufen, wenn es sich lohnt, und knapp unter dem naechsten wieder einstellen.
 *
 * <p>Ablauf je Item:
 * <ol>
 *   <li>{@code /ah <suchbegriff>} - erst der Name mit Leerzeichen, dann die ID (belegt: {@code /ah cryst}
 *       zeigt die Endkristalle).</li>
 *   <li>Sortierung per "Filter" auf "Niedrigster Preis" - dann stehen die billigsten auf Seite 1.</li>
 *   <li>Seite lesen, {@link FlipPlanner} entscheidet.</li>
 *   <li>Angebot anklicken. <b>ANNAHME:</b> es kommt ein Bestaetigungs-Menue mit einem Knopf, der
 *       "Kaufen" oder "Bestaetigen" heisst - so wie beim Einstellen und beim Liefern. Kommt
 *       stattdessen gleich die Ware, ist es auch recht.</li>
 *   <li>Pruefen, ob die Ware im Inventar liegt - erst dann ist der Kauf echt.</li>
 *   <li>Menue schliessen, Stack in die Hand, {@code /ah sell <preis> <menge>} (belegt durch den
 *       Hugo AH Seller). <b>ANNAHME:</b> der Preis gilt fuer das ganze Angebot, wie im
 *       Auktionshaus angezeigt. Wuerde er pro Stueck gelten, waere das Angebot nur zu teuer -
 *       nie zu billig.</li>
 * </ol>
 *
 * <p>Alles, was anders aussieht als erwartet - unbekanntes Menue, Ware kommt nicht an, Einstellen
 * klappt nicht -, beendet den Durchgang mit {@link Outcome#STOP}: dann soll das Modul nicht blind
 * weiterkaufen.
 */
public final class FlipRun {
    /** So viele Ticks muss ein Menue unveraendert sein, bevor geklickt wird. */
    private static final int STABLE_TICKS = 6;

    /** So lange wird auf ein Menue gewartet (Ticks). */
    private static final int MENU_TIMEOUT = 100;

    /** So lange darf die gekaufte Ware brauchen (Ticks). */
    private static final int ARRIVAL_TIMEOUT = 100;

    /** So lange darf das Einstellen brauchen (Ticks). */
    private static final int SELL_TIMEOUT = 80;

    /** Schliessen und Befehl nie im selben Tick - der Server arbeitet sie sonst verkehrt herum ab. */
    private static final int AFTER_CLOSE = 6;

    private static final int MAX_SORT_CLICKS = 4;

    private enum Phase { IDLE, SEARCH, SORT, READ, BUY_CLICKED, CONFIRMED, CLOSE_FOR_SELL, HOLD, SELL_SENT }

    public enum Outcome { RUNNING, DONE, STOP }

    /** Was ein Durchgang tun soll. */
    public record Plan(List<Item> items, boolean live, FlipPlanner.Limits limits, int clickDelayTicks) {}

    private final Random random = new Random();
    private final Consumer<String> say;

    private Phase phase = Phase.IDLE;
    private Outcome outcome = Outcome.DONE;
    private Plan plan;
    private double budgetLeft;
    private double spent;
    private double expectedProfit;

    private int itemIndex;
    private List<String> queries = List.of();
    private int queryIndex;

    private Screen screen;
    private Screen awaitingReplacementOf;
    private int signature;
    private int stable;
    private int wait;
    private int timeout;
    private int sortClicks;

    private FlipPlanner.Plan buying;
    private int countBefore;
    private int sellAmount;
    private long sellPrice;
    private int previousSlot = -1;

    public FlipRun(Consumer<String> say) {
        this.say = say;
    }

    public boolean running() {
        return phase != Phase.IDLE;
    }

    public Outcome outcome() {
        return outcome;
    }

    /** Was der Durchgang ausgegeben hat - fuer das Budget des Moduls. */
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
        itemIndex = -1;
        outcome = Outcome.RUNNING;
        previousSlot = mc.player.getInventory().getSelectedSlot();
        nextItem(mc);
    }

    /** Abbrechen, weil du etwas tust - ein offenes Menue wird geschlossen. */
    public void abort(MinecraftClient mc, String why) {
        if (phase == Phase.IDLE) return;

        if (buying != null && (phase == Phase.CONFIRMED || phase == Phase.CLOSE_FOR_SELL || phase == Phase.HOLD || phase == Phase.SELL_SENT)) {
            say.accept("Abgebrochen (" + why + ") - gekaufte Ware liegt noch im Inventar, eingestellt ist sie nicht.");
        } else {
            say.accept("Abgebrochen: " + why);
        }
        if (mc.player != null && mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
        finish(mc, Outcome.DONE);
    }

    public void tick(MinecraftClient mc) {
        if (phase == Phase.IDLE || mc.player == null || mc.interactionManager == null || mc.getNetworkHandler() == null) return;

        Screen current = mc.currentScreen;
        if (current != null && !(current instanceof HandledScreen<?>)) {
            abort(mc, "anderes Fenster offen");
            return;
        }

        switch (phase) {
            case CONFIRMED -> {
                waitForArrival(mc);
                return;
            }
            case CLOSE_FOR_SELL -> {
                if (--wait <= 0) hold(mc);
                return;
            }
            case HOLD -> {
                if (--wait <= 0) sell(mc);
                return;
            }
            case SELL_SENT -> {
                waitForSale(mc);
                return;
            }
            default -> {
            }
        }

        // Kauf angeklickt: die Ware kann auch ohne Bestaetigung direkt kommen
        if (phase == Phase.BUY_CLICKED && arrived(mc)) {
            bought(mc);
            return;
        }

        // Auf ein (neues) Menue warten
        if (!(current instanceof HandledScreen<?> handled) || current == awaitingReplacementOf) {
            if (--timeout > 0) return;
            if (phase == Phase.BUY_CLICKED) {
                stop(mc, "nach dem Klick aufs Angebot kam kein Menue und keine Ware - nichts gekauft.");
            } else {
                stop(mc, "der Server hat kein Menue geoeffnet.");
            }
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

        int now = MarketScanner.read(handled).hashCode();
        if (now != signature) {
            signature = now;
            stable = 0;
            return;
        }
        if (++stable < STABLE_TICKS || --wait > 0) return;

        switch (phase) {
            case SEARCH, SORT -> sortThenRead(mc, handled);
            case READ -> read(mc, handled);
            case BUY_CLICKED -> confirm(mc, handled);
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ Suchen und lesen

    private void nextItem(MinecraftClient mc) {
        itemIndex++;
        if (itemIndex >= plan.items().size()) {
            if (mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
            finish(mc, Outcome.DONE);
            return;
        }

        queries = queries(plan.items().get(itemIndex));
        queryIndex = 0;
        search(mc);
    }

    /** Suchbegriffe fuer ein Item: Name mit Leerzeichen ("end crystal"), dann die ID ("end_crystal"). */
    static List<String> queries(Item item) {
        String path = Registries.ITEM.getId(item).getPath();
        Set<String> out = new LinkedHashSet<>();
        out.add(path.replace('_', ' '));
        out.add(path);
        return new ArrayList<>(out);
    }

    private void search(MinecraftClient mc) {
        sortClicks = 0;
        // /ah ersetzt ein offenes Auktionshaus von selbst - nicht erst schliessen (siehe ActiveScan)
        command(mc, "ah " + queries.get(queryIndex), Phase.SEARCH);
    }

    private void sortThenRead(MinecraftClient mc, HandledScreen<?> handled) {
        Slot filter = findButton(handled, "filter");
        ParsedPage.Sort sort = filter == null ? ParsedPage.Sort.UNKNOWN : GuiParser.readSort(ItemRecognizer.snapshot(filter.id, filter.getStack()).lore());

        if (filter != null && sort != ParsedPage.Sort.UNKNOWN && sort != ParsedPage.Sort.LOWEST_PRICE && sortClicks < MAX_SORT_CLICKS) {
            sortClicks++;
            phase = Phase.SORT;
            click(mc, handled, filter);
            return;
        }

        phase = Phase.READ;
        read(mc, handled);
    }

    private void read(MinecraftClient mc, HandledScreen<?> handled) {
        Item item = plan.items().get(itemIndex);
        String key = ItemRecognizer.key(item.getDefaultStack());
        List<SlotSnapshot> slots = MarketScanner.read(handled);
        long now = System.currentTimeMillis();

        if (GuiParser.parse(slots, now).kind() == ParsedPage.Kind.OWN) {
            stop(mc, "das Auktionshaus zeigt deine eigenen Auktionen statt des Markts (Knopf \"Deine Auktionen\").");
            return;
        }

        List<FlipPlanner.Offer> offers = new ArrayList<>();
        for (SlotSnapshot s : slots) {
            Listing l = GuiParser.parseListing(s, now);
            if (l != null) offers.add(new FlipPlanner.Offer(s.slot(), l));
        }

        boolean any = offers.stream().anyMatch(o -> o.listing().itemKey().equals(key));
        if (!any && queryIndex + 1 < queries.size()) {
            queryIndex++;
            search(mc);
            return;
        }

        FlipPlanner.Limits l = plan.limits();
        FlipPlanner.Result result = FlipPlanner.plan(offers, key, new FlipPlanner.Limits(l.minProfitPercent(), l.maxPerBuy(),
            budgetLeft - spent, l.minOthers(), l.self()));
        String name = item.getName().getString();

        if (result.plan() == null) {
            say.accept(name + ": " + result.reason());
            nextItem(mc);
            return;
        }

        FlipPlanner.Plan p = result.plan();
        if (!plan.live()) {
            say.accept("Probelauf - wuerde " + p.describe());
            nextItem(mc);
            return;
        }

        // Kurz vor dem Klick noch einmal: liegt dort wirklich genau dieses Angebot?
        Slot slot = handled.getScreenHandler().getSlot(p.slot());
        Listing now2 = GuiParser.parseListing(ItemRecognizer.snapshot(slot.id, slot.getStack()), now);
        if (now2 == null || !now2.itemKey().equals(key) || now2.count() != p.listing().count()
            || Math.abs(now2.price() - p.listing().price()) > 0.5 || !now2.seller().equalsIgnoreCase(p.listing().seller())) {
            say.accept(name + ": Angebot hat sich gerade geaendert - naechster Versuch im naechsten Durchgang.");
            nextItem(mc);
            return;
        }

        buying = p;
        countBefore = count(mc, key);
        say.accept("Kaufe: " + p.describe());
        phase = Phase.BUY_CLICKED;
        click(mc, handled, slot);
    }

    // ------------------------------------------------------------------ Kaufen

    /** Das Menue nach dem Klick aufs Angebot: Bestaetigung suchen - oder erkennen, dass es weg ist. */
    private void confirm(MinecraftClient mc, HandledScreen<?> handled) {
        List<SlotSnapshot> slots = MarketScanner.read(handled);

        // Wieder eine Auktionsseite: das Angebot war schon weg (oder der Klick hat nichts ausgeloest)
        ParsedPage page = GuiParser.parse(slots, System.currentTimeMillis());
        if (page.kind() == ParsedPage.Kind.AUCTIONS && page.listings().size() > 1) {
            say.accept("Angebot war schon weg - nichts gekauft.");
            buying = null;
            nextItem(mc);
            return;
        }

        String key = buying.listing().itemKey();
        boolean showsItem = slots.stream().anyMatch(s -> key.equals(s.itemKey()) && s.count() == buying.listing().count());
        Slot button = confirmButton(handled);
        if (button == null || !showsItem) {
            stop(mc, "unbekanntes Menue nach dem Klick aufs Angebot - nichts gekauft. Einmal von Hand kaufen, mit record-gui beim Market Trader an - dann laesst sich der echte Ablauf einbauen.");
            return;
        }

        // Steht im Bestaetigungs-Menue ein Preis, muss er zum Angebot passen
        for (SlotSnapshot s : slots) {
            for (String line : s.lore()) {
                String t = line.trim();
                if (!t.toLowerCase(Locale.ROOT).startsWith("preis:")) continue;
                double shown = Money.parse(t.substring(6));
                if (shown > 0 && shown > buying.listing().price() + 0.5) {
                    stop(mc, "Bestaetigung zeigt einen hoeheren Preis (" + Money.format(shown) + ") - abgebrochen, nichts gekauft.");
                    return;
                }
            }
        }

        phase = Phase.CONFIRMED;
        timeout = ARRIVAL_TIMEOUT;
        click(mc, handled, button);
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
        return buying != null && count(mc, buying.listing().itemKey()) >= countBefore + buying.listing().count();
    }

    private void bought(MinecraftClient mc) {
        spent += buying.listing().price();
        expectedProfit += buying.profit();
        say.accept(String.format(Locale.ROOT, "Gekauft fuer %s.", Money.format(buying.listing().price())));

        phase = Phase.CLOSE_FOR_SELL;
        wait = AFTER_CLOSE;
        if (mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
    }

    // ------------------------------------------------------------------ Einstellen

    /** Die gekaufte Ware in die Hand nehmen - in den aktuellen Hotbar-Platz. */
    private void hold(MinecraftClient mc) {
        String key = buying.listing().itemKey();
        sellAmount = buying.listing().count();

        FindItemResult found = InvUtils.find(stack -> key.equals(ItemRecognizer.key(stack)) && ItemRecognizer.tradeable(stack));
        if (!found.found()) {
            stop(mc, "gekaufte Ware nicht mehr im Inventar - nicht eingestellt.");
            return;
        }

        if (found.isHotbar()) {
            mc.player.getInventory().setSelectedSlot(found.slot());
        } else {
            InvUtils.move().from(found.slot()).toHotbar(mc.player.getInventory().getSelectedSlot());
        }

        // Liegt weniger in der Hand, als gekauft wurde (auf mehrere Plaetze verteilt), einen Stapel nachlegen
        ItemStack hand = mc.player.getMainHandStack();
        if (key.equals(ItemRecognizer.key(hand)) && hand.getCount() < sellAmount && hand.getCount() < hand.getMaxCount()) {
            int selected = mc.player.getInventory().getSelectedSlot();
            for (int i = 0; i < 36; i++) {
                ItemStack other = mc.player.getInventory().getStack(i);
                if (i == selected || !key.equals(ItemRecognizer.key(other))) continue;
                InvUtils.move().from(i).toHotbar(selected);
                break;
            }
        }

        phase = Phase.HOLD;
        wait = 3;
    }

    private void sell(MinecraftClient mc) {
        String key = buying.listing().itemKey();
        ItemStack hand = mc.player.getMainHandStack();
        if (!key.equals(ItemRecognizer.key(hand))) {
            stop(mc, "gekaufte Ware nicht in der Hand - nicht eingestellt.");
            return;
        }

        int amount = Math.min(sellAmount, hand.getCount());
        // Nur ein Teil in der Hand: der Preis anteilig, damit das Stueck gleich viel kostet
        sellPrice = amount == buying.listing().count() ? buying.resaleTotal()
            : (long) Math.floor((double) buying.resaleTotal() * amount / buying.listing().count());
        sellAmount = amount;
        countBefore = count(mc, key);

        mc.getNetworkHandler().sendChatCommand("ah sell " + sellPrice + " " + amount);
        say.accept(String.format(Locale.ROOT, "/ah sell %d %d (%s)", sellPrice, amount, Money.format(sellPrice)));
        phase = Phase.SELL_SENT;
        timeout = SELL_TIMEOUT;
    }

    private void waitForSale(MinecraftClient mc) {
        if (count(mc, buying.listing().itemKey()) <= countBefore - sellAmount) {
            say.accept("Eingestellt.");
            buying = null;
            nextItem(mc);
            return;
        }
        if (--timeout > 0) return;

        stop(mc, "Einstellen hat nicht geklappt - die Ware liegt im Inventar.");
    }

    // ------------------------------------------------------------------ Helfer

    private void stop(MinecraftClient mc, String why) {
        say.accept("Gestoppt: " + why);
        if (mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
        finish(mc, Outcome.STOP);
    }

    private void finish(MinecraftClient mc, Outcome result) {
        if (previousSlot >= 0 && mc.player != null) mc.player.getInventory().setSelectedSlot(previousSlot);
        previousSlot = -1;
        phase = Phase.IDLE;
        outcome = result;
        screen = null;
        awaitingReplacementOf = null;
        buying = null;
    }

    private void command(MinecraftClient mc, String command, Phase next) {
        phase = next;
        screen = null;
        awaitingReplacementOf = mc.currentScreen;
        timeout = MENU_TIMEOUT;
        mc.getNetworkHandler().sendChatCommand(command);
    }

    private void click(MinecraftClient mc, HandledScreen<?> handled, Slot slot) {
        awaitingReplacementOf = handled;
        timeout = MENU_TIMEOUT;
        mc.interactionManager.clickSlot(handled.getScreenHandler().syncId, slot.id, 0, SlotActionType.PICKUP, mc.player);
    }

    /** Wie viel von dem Item im eigenen Inventar liegt (ohne Ruestung). */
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

    private static Slot findButton(HandledScreen<?> handled, String... names) {
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            String name = ItemRecognizer.plain(slot.getStack().getName()).trim().toLowerCase(Locale.ROOT);
            for (String wanted : names) if (name.equals(wanted)) return slot;
        }
        return null;
    }

    /**
     * Der Knopf, der den Kauf bestaetigt: Name mit "kauf" oder "bestätig"/"bestaetig" oder
     * "confirm" - und nie einer, der abbricht oder zurueckgeht.
     */
    private static Slot confirmButton(HandledScreen<?> handled) {
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            String name = ItemRecognizer.plain(slot.getStack().getName()).trim().toLowerCase(Locale.ROOT);
            if (name.contains("abbrech") || name.contains("zurück") || name.contains("zurueck") || name.contains("cancel")) continue;
            if (name.contains("kauf") || name.contains("bestätig") || name.contains("bestaetig") || name.contains("confirm")) return slot;
        }
        return null;
    }
}

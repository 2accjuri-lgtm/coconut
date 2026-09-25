package coconut.market.mc;

import coconut.market.GuiParser;
import coconut.market.Listing;
import coconut.market.BuyOrder;
import coconut.market.ParsedPage;
import java.util.Locale;
import java.util.Random;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

/**
 * Blaettert Auktionshaus und Orders selbst durch - nur lesend. Gekauft, verkauft oder bestellt
 * wird hier nichts; das Mitlesen macht wie immer der {@link MarketScanner}.
 *
 * <p>Ablauf (Knoepfe laut Aufnahme vom 2026-09-25, gefunden ueber ihren Namen):
 * <ol>
 *   <li>{@code /ah} - Sortierung per "Filter" auf "Niedrigster Preis" stellen (daran haengt die
 *       Verkaufserkennung). Wurde umgestellt, einmal schliessen und {@code /ah} neu oeffnen:
 *       dann ist sicher Seite 1 offen und nicht irgendeine.</li>
 *   <li>die eingestellte Zahl Seiten per "Naechste Seite" - Schluss auch, wenn die Seite gleich
 *       bleibt (letzte Seite).</li>
 *   <li>schliessen, {@code /order}, ebenso blaettern, schliessen.</li>
 * </ol>
 *
 * <p>Geklickt wird erst, wenn der Inhalt einer Seite eine Weile unveraendert ist (der Scanner
 * hat sie dann schon gelesen), und mit etwas Streuung im Abstand. Kommt ein anderes Fenster
 * dazwischen oder antwortet der Server nicht, bricht der Scan ab - kein Raten, kein Wiederholen
 * in einer Schleife; der naechste kommt planmaessig.
 */
public final class ActiveScan {
    /** So viele Ticks muss eine Seite unveraendert sein, bevor weitergeklickt wird. */
    private static final int STABLE_TICKS = 6;

    /** So lange wird auf ein Menue gewartet (Ticks). */
    private static final int TIMEOUT_TICKS = 100;

    /** Hoechstens so oft wird am Filter geklickt - es gibt vier Sortierungen. */
    private static final int MAX_SORT_CLICKS = 4;

    private enum Phase { IDLE, OPEN_AH, SORT, REOPEN_AH, AH_PAGES, OPEN_ORDERS, ORDER_PAGES }

    /** Was ein Scan tun soll. */
    public record Plan(int auctionPages, int orderPages, int clickDelayTicks, boolean sortLowest) {}

    private final Random random = new Random();

    private Phase phase = Phase.IDLE;
    private Plan plan;
    private Screen screen;
    private Screen awaitingReplacementOf;
    private int signature;
    private int stable;
    private int wait;
    private int timeout;
    private int sortClicks;
    private int pages;
    private String lastContent;
    private String result = "";

    public boolean running() {
        return phase != Phase.IDLE;
    }

    /** Wie der letzte Scan ausgegangen ist - fuer Chat und Info-Text. */
    public String result() {
        return result;
    }

    /** Einen Scan beginnen. Vorbedingungen (kein Menue offen, Spieler untaetig) prueft der Aufrufer. */
    public void start(MinecraftClient mc, Plan plan) {
        this.plan = plan;
        sortClicks = 0;
        result = "";
        command(mc, "ah", Phase.OPEN_AH);
    }

    /**
     * Abbrechen - ein offenes Menue wird geschlossen. Waehrend eines Scans ist jedes offene
     * Menue eines des Scans: er beginnt nur ohne offenes Fenster, und jedes andere bricht ab.
     */
    public void abort(MinecraftClient mc, String why) {
        if (phase == Phase.IDLE) return;

        if (mc.player != null && mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
        finish("abgebrochen: " + why);
    }

    /** Einmal pro Tick - nach dem Scanner, damit die Seite schon gelesen ist, bevor weitergeklickt wird. */
    public void tick(MinecraftClient mc) {
        if (phase == Phase.IDLE || mc.player == null || mc.interactionManager == null) return;

        Screen current = mc.currentScreen;

        // Ein anderes Fenster (Chat, Pausemenue ...) - das ist der Spieler, nicht der Server
        if (current != null && !(current instanceof HandledScreen<?>)) {
            abort(mc, "anderes Fenster offen");
            return;
        }

        // Warten auf ein (neues) Menue
        if (!(current instanceof HandledScreen<?> handled) || current == awaitingReplacementOf) {
            if (--timeout > 0) return;
            if (awaitingReplacementOf != null && current == awaitingReplacementOf && isPaging()) {
                nextSection(mc);   // "Naechste Seite" ohne neues Menue: das war die letzte
                return;
            }
            abort(mc, "der Server hat kein Menue geoeffnet");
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

        act(mc, handled);
    }

    private void act(MinecraftClient mc, HandledScreen<?> handled) {
        switch (phase) {
            case OPEN_AH -> {
                phase = plan.sortLowest() ? Phase.SORT : Phase.AH_PAGES;
                startPaging();
                act(mc, handled);
            }
            case REOPEN_AH -> {
                phase = Phase.AH_PAGES;
                startPaging();
                act(mc, handled);
            }
            case SORT -> sort(mc, handled);
            case AH_PAGES -> page(mc, handled, plan.auctionPages());
            case OPEN_ORDERS -> {
                phase = Phase.ORDER_PAGES;
                startPaging();
                act(mc, handled);
            }
            case ORDER_PAGES -> page(mc, handled, plan.orderPages());
            case IDLE -> {
            }
        }
    }

    /** Sortierung auf "Niedrigster Preis" - danach neu oeffnen, damit die Seitenzahl sicher 1 ist. */
    private void sort(MinecraftClient mc, HandledScreen<?> handled) {
        Slot filter = findButton(handled, "filter");
        ParsedPage.Sort sort = filter == null ? ParsedPage.Sort.UNKNOWN : GuiParser.readSort(lore(filter));

        if (filter == null || sort == ParsedPage.Sort.UNKNOWN || sortClicks >= MAX_SORT_CLICKS) {
            phase = Phase.AH_PAGES;   // nicht einstellbar - dann eben so, wie es ist
            page(mc, handled, plan.auctionPages());
            return;
        }

        if (sort == ParsedPage.Sort.LOWEST_PRICE) {
            if (sortClicks == 0) {
                phase = Phase.AH_PAGES;
                page(mc, handled, plan.auctionPages());
            } else {
                // Nicht erst schliessen: Schliessen und Befehl im selben Tick kann der Server in
                // falscher Reihenfolge abarbeiten - dann schliesst er das neue Menue gleich wieder
                // und jeder weitere Klick geht ins Leere. /ah ersetzt das offene Menue von selbst.
                command(mc, "ah", Phase.REOPEN_AH);
            }
            return;
        }

        sortClicks++;
        click(mc, handled, filter);
    }

    private void startPaging() {
        pages = 0;
        lastContent = null;
    }

    /** Eine Seite ist gelesen - weiter oder Schluss. */
    private void page(MinecraftClient mc, HandledScreen<?> handled, int maxPages) {
        String content = content(handled);
        boolean sameAsBefore = content.equals(lastContent);
        lastContent = content;
        if (!sameAsBefore) pages++;

        Slot next = findButton(handled, "nächste seite", "naechste seite");
        if (sameAsBefore || pages >= maxPages || next == null) {
            nextSection(mc);
            return;
        }
        click(mc, handled, next);
    }

    /** Auktionshaus fertig: weiter zu den Orders. Orders fertig: Schluss. */
    private void nextSection(MinecraftClient mc) {
        if (phase == Phase.AH_PAGES || phase == Phase.SORT) {
            int ahPages = pages;
            if (plan.orderPages() <= 0) {
                mc.player.closeHandledScreen();
                finish(String.format(Locale.ROOT, "fertig: %d Seiten Auktionshaus", ahPages));
                return;
            }
            result = String.format(Locale.ROOT, "%d Seiten Auktionshaus", ahPages);
            // /order ersetzt das Auktionshaus direkt - kein Schliessen davor (siehe sort)
            command(mc, "order", Phase.OPEN_ORDERS);
            return;
        }

        String ah = result;
        mc.player.closeHandledScreen();
        finish(String.format(Locale.ROOT, "fertig: %s, %d Seiten Orders", ah, pages));
    }

    private void finish(String text) {
        phase = Phase.IDLE;
        screen = null;
        awaitingReplacementOf = null;
        result = text;
    }

    private void command(MinecraftClient mc, String command, Phase next) {
        phase = next;
        screen = null;
        // Ist schon ein Menue offen, zaehlt erst das, das es ersetzt
        awaitingReplacementOf = mc.currentScreen;
        timeout = TIMEOUT_TICKS;
        mc.getNetworkHandler().sendChatCommand(command);
    }

    /** Linksklick auf einen Knopf - auf HugoSMP oeffnet jeder Knopf ein neues Menue. */
    private void click(MinecraftClient mc, HandledScreen<?> handled, Slot button) {
        awaitingReplacementOf = handled;
        timeout = TIMEOUT_TICKS;
        mc.interactionManager.clickSlot(handled.getScreenHandler().syncId, button.id, 0, SlotActionType.PICKUP, mc.player);
    }

    private boolean isPaging() {
        return phase == Phase.AH_PAGES || phase == Phase.ORDER_PAGES;
    }

    // ------------------------------------------------------------------ Lesen

    /** Ein Knopf im Menue (nicht im eigenen Inventar), gefunden ueber seinen Namen. */
    private static Slot findButton(HandledScreen<?> handled, String... names) {
        for (Slot slot : handled.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;

            String name = ItemRecognizer.plain(slot.getStack().getName()).trim().toLowerCase(Locale.ROOT);
            for (String wanted : names) if (name.equals(wanted)) return slot;
        }
        return null;
    }

    private static java.util.List<String> lore(Slot slot) {
        return ItemRecognizer.snapshot(slot.id, slot.getStack()).lore();
    }

    /** Was auf der Seite steht, ohne Restlaufzeiten - gleich heisst: letzte Seite erreicht. */
    private static String content(HandledScreen<?> handled) {
        ParsedPage page = GuiParser.parse(MarketScanner.read(handled), 0);
        StringBuilder sb = new StringBuilder();
        for (Listing l : page.listings()) sb.append(l.itemKey()).append(l.count()).append(l.price()).append(l.seller()).append('|');
        for (BuyOrder o : page.orders()) sb.append(o.itemKey()).append(o.owner()).append(o.unitPrice()).append(o.delivered()).append('|');
        return sb.toString();
    }
}

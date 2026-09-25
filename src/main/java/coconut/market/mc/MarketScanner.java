package coconut.market.mc;

import coconut.market.GuiParser;
import coconut.market.ParsedPage;
import coconut.market.SlotSnapshot;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.screen.slot.Slot;

/**
 * Liest offene Menues mit - passiv: was auch immer gerade offen ist (vom Spieler oder spaeter
 * vom Modul selbst geoeffnet), wird gelesen, sobald sich sein Inhalt gesetzt hat.
 *
 * <p>Der Server zaehlt "Laeuft ab in" jede Sekunde herunter und schickt die Plaetze dafuer neu.
 * Wuerde jede dieser Aktualisierungen als neue Beobachtung zaehlen, sammelte ein offenes Menue
 * in einer Minute sechzig "Beobachtungen" - die Datenbasis saehe viel besser aus, als sie ist.
 * Darum geht eine Seite nur dann weiter, wenn sich ihr Inhalt (ohne die Restzeit) geaendert
 * hat oder seit der letzten Weitergabe eine Minute vergangen ist.
 */
public final class MarketScanner {
    /** So viele Ticks muss der Inhalt unveraendert sein - der Server fuellt Menues Platz fuer Platz. */
    private static final int STABLE_TICKS = 3;

    /** Unveraenderte Seiten zaehlen hoechstens so oft als neue Beobachtung. */
    private static final long REPEAT_MS = 60_000;

    /**
     * So lange nach einem Klick gilt ein neu geoeffnetes Menue als dessen Folge (ms). Der Server
     * antwortet in Millisekunden; ein spaeteres Menue hat mit dem Klick nichts mehr zu tun.
     */
    private static final long CLICK_WINDOW_MS = 3_000;

    /** Was ein Knopf mit der Seitennummer macht. Auf HugoSMP oeffnet jeder Knopf ein neues Menue. */
    private enum PageStep { NONE, NEXT, PREVIOUS, SAME, UNKNOWN }

    private Screen current;
    private int rawSignature;
    private int stableTicks;
    private String lastContent;
    private long lastHandedOut;

    /** Seite des offenen Menues, 0 = unbekannt. */
    private int screenPage;
    /** Welcher Knopf das offene Menue geoeffnet hat. */
    private PageStep screenStep = PageStep.NONE;
    /** Inhalt der zuletzt weitergegebenen Seite, ueber Menues hinweg. */
    private String lastHandedContent;
    /** Zuletzt weitergegebene Seitennummer - Grundlage fuer "naechste Seite". */
    private int lastPage;

    /** Namen der Plaetze zu Tickende - ein Klick nimmt das Item schon vor dem Paket auf. */
    private final Map<Integer, String> names = new HashMap<>();
    private PageStep lastStep = PageStep.NONE;
    private long lastStepAt;

    /**
     * Ein Klick im offenen Menue - vom Modul beim ausgehenden Klick-Paket gemeldet. Daran
     * haengt, welche Seite das naechste Menue zeigt.
     */
    public void click(int slotId, long now) {
        String name = names.getOrDefault(slotId, "").toLowerCase(Locale.ROOT);
        if (name.isEmpty()) return;

        if (name.startsWith("nächste seite") || name.startsWith("naechste seite")) lastStep = PageStep.NEXT;
        else if (name.startsWith("vorherige seite")) lastStep = PageStep.PREVIOUS;
        else if (name.startsWith("aktualisieren")) lastStep = PageStep.SAME;
        // Filter, Suche, eigene Ansicht, ein Angebot ...: wohin das fuehrt, ist nicht sicher
        else lastStep = PageStep.UNKNOWN;
        lastStepAt = now;
    }

    /**
     * {@code /ah} oder {@code /order} ging raus (von dir oder vom Scan): das naechste Menue ist
     * frisch geoeffnet, also Seite 1 - auch wenn kurz davor ein Knopf geklickt wurde.
     */
    public void commandSent() {
        lastStep = PageStep.NONE;
        lastStepAt = 0;
        lastPage = 0;
    }

    /** Du hast das Menue selbst geschlossen: was danach aufgeht, faengt wieder vorn an. */
    public void closedByPlayer() {
        lastStep = PageStep.NONE;
        lastPage = 0;
    }

    /**
     * Einmal pro Tick aufrufen.
     *
     * @param assumeFirstPage ANNAHME aus der GUI-Analyse: ein ohne Klick geoeffnetes Menue (per
     *                        {@code /ah}, {@code /order}) zeigt Seite 1
     * @return eine neue Seite, oder {@code null}
     */
    public ParsedPage poll(MinecraftClient mc, boolean assumeFirstPage, long now) {
        if (!(mc.currentScreen instanceof HandledScreen<?> screen)) {
            // Die Seitennummer bleibt: schliesst der Server kurz und oeffnet gleich das naechste
            // Menue, geht es auf der richtigen Seite weiter. Zurueckgesetzt wird nur, wenn DU
            // schliesst - siehe closedByPlayer
            current = null;
            names.clear();
            return null;
        }

        if (screen != current) {
            current = screen;
            rawSignature = 0;
            stableTicks = 0;
            lastContent = null;
            screenStep = now - lastStepAt <= CLICK_WINDOW_MS ? lastStep : PageStep.NONE;
            screenPage = pageOf(screenStep, assumeFirstPage);
            lastStep = PageStep.NONE;
        }

        List<SlotSnapshot> slots = read(screen);
        names.clear();
        for (SlotSnapshot slot : slots) names.put(slot.slot(), slot.name() == null ? "" : slot.name().trim());
        int signature = slots.hashCode();
        if (signature != rawSignature) {
            rawSignature = signature;
            stableTicks = 0;
            return null;
        }
        if (++stableTicks != STABLE_TICKS) return null;

        ParsedPage page = GuiParser.parse(slots, now);
        // Eigene Ansicht (Deine Auktionen/Orders) ist nicht der Markt
        if (page.kind() == ParsedPage.Kind.UNKNOWN || page.kind() == ParsedPage.Kind.OWN) return null;

        String content = content(page);

        // "Naechste Seite" auf der letzten Seite: der Server zeigt dieselbe Seite noch einmal.
        // Das ist keine neue Seite - sonst zaehlte die letzte doppelt, mit falscher Nummer.
        if (screenStep == PageStep.NEXT && content.equals(lastHandedContent)) return null;

        boolean changed = !content.equals(lastContent);
        if (!changed && now - lastHandedOut < REPEAT_MS) return null;

        lastContent = content;
        lastHandedContent = content;
        lastHandedOut = now;

        if (page.page() == 0 && screenPage > 0) page = page.withPage(screenPage);
        lastPage = page.page();
        return page;
    }

    /** Seite des neuen Menues, abgeleitet aus dem Knopf davor; 0, wenn es nicht sicher ist. */
    private int pageOf(PageStep step, boolean assumeFirstPage) {
        return switch (step) {
            case NONE -> assumeFirstPage ? 1 : 0;
            case NEXT -> lastPage > 0 ? lastPage + 1 : 0;
            case PREVIOUS -> lastPage > 1 ? lastPage - 1 : 0;
            case SAME -> lastPage;
            case UNKNOWN -> 0;
        };
    }

    /** Nur die Plaetze des Menues, nicht das eigene Inventar darunter. */
    public static List<SlotSnapshot> read(HandledScreen<?> screen) {
        List<SlotSnapshot> slots = new ArrayList<>();
        for (Slot slot : screen.getScreenHandler().slots) {
            if (slot.inventory instanceof PlayerInventory || slot.getStack().isEmpty()) continue;
            slots.add(ItemRecognizer.snapshot(slot.id, slot.getStack()));
        }
        return slots;
    }

    /** Inhalt ohne Zeitangaben - daran wird "hat sich geaendert" gemessen. */
    static String content(ParsedPage page) {
        StringBuilder sb = new StringBuilder().append(page.kind()).append(page.sort()).append(page.stackFilter()).append(page.page());
        page.listings().forEach(l -> sb.append('|').append(l.itemKey()).append(l.count()).append(l.price()).append(l.seller()));
        page.orders().forEach(o -> sb.append('|').append(o.itemKey()).append(o.owner()).append(o.unitPrice())
            .append(o.delivered()).append('/').append(o.target()));
        return Objects.toString(sb);
    }
}

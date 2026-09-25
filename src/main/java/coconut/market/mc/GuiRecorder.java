package coconut.market.mc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import coconut.mixin.AbstractSignEditScreenAccessor;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.ComponentType;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.screen.slot.Slot;
import net.minecraft.text.Text;

/**
 * Schreibt ein offenes Menue vollstaendig in eine Textdatei - fuer die offenen Punkte der
 * GUI-Analyse (Knoepfe, Order erstellen). Jede Datei zeigt, was im Spiel wirklich ankommt:
 * Titel samt Zeichencodes (Ressourcenpaket-Glyphen), Menuetyp, jeden Platz mit ID, Anzahl,
 * Name, Tooltip und Komponenten.
 */
public final class GuiRecorder {
    private static final DateTimeFormatter FILE = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private GuiRecorder() {}

    /** @return die geschriebene Datei, oder {@code null} bei Fehler */
    public static Path record(HandledScreen<?> screen, Path folder) {
        List<String> out = new ArrayList<>();
        String title = screen.getTitle().getString();

        out.add("Zeit: " + LocalDateTime.now());
        out.add("Titel: " + title);
        out.add("Titel-Zeichen: " + codepoints(title));
        out.add("Menue: " + menuType(screen));
        out.add("Plaetze gesamt: " + screen.getScreenHandler().slots.size());
        out.add("Sync-ID: " + screen.getScreenHandler().syncId);
        out.add("");

        for (Slot slot : screen.getScreenHandler().slots) {
            ItemStack stack = slot.getStack();
            if (stack.isEmpty()) continue;

            boolean player = slot.inventory instanceof net.minecraft.entity.player.PlayerInventory;
            out.add(String.format(Locale.ROOT, "[%d]%s %s x%d", slot.id, player ? " (Spielerinventar)" : "",
                Registries.ITEM.getId(stack.getItem()), stack.getCount()));
            if (player) continue;

            out.add("  Name: " + stack.getName().getString());
            out.add("  Schluessel: " + ItemRecognizer.key(stack) + (ItemRecognizer.tradeable(stack) ? "" : " (nicht handelbar)"));
            LoreComponent lore = stack.get(DataComponentTypes.LORE);
            if (lore != null) for (Text line : lore.lines()) out.add("  | " + line.getString());

            // Nur was der Server gegenueber dem normalen Item geaendert hat - mit Wert
            for (var change : stack.getComponentChanges().entrySet()) {
                ComponentType<?> type = change.getKey();
                if (type == DataComponentTypes.LORE) continue;
                out.add("  " + Registries.DATA_COMPONENT_TYPE.getId(type) + " = " + change.getValue().map(String::valueOf).orElse("(entfernt)"));
            }
        }

        try {
            Files.createDirectories(folder);
            Path file = folder.resolve(LocalDateTime.now().format(FILE) + ".txt");
            Files.write(file, out, StandardCharsets.UTF_8);
            return file;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Ein Bildschirm, der kein Inventar ist - etwa ein Schild oder Buch, in das der Server eine
     * Eingabe (Suchbegriff, Preis, Menge) haben will. Mehr als Art und Titel gibt es dort nicht.
     *
     * @return die geschriebene Datei, oder {@code null} bei Fehler
     */
    public static Path recordOther(Screen screen, Path folder) {
        String title = screen.getTitle().getString();
        List<String> out = new ArrayList<>(List.of(
            "Zeit: " + LocalDateTime.now(),
            "Bildschirm: " + screen.getClass().getName() + " (kein Inventar - hier will der Server vermutlich eine Eingabe)",
            "Titel: " + title,
            "Titel-Zeichen: " + codepoints(title)));

        // Auf dem Schild steht, was eingegeben werden soll - etwa "^^^ Menge ^^^"
        if (screen instanceof AbstractSignEditScreenAccessor sign) {
            String[] lines = sign.coconut$getMessages();
            for (int i = 0; i < lines.length; i++) out.add("Schild-Zeile " + (i + 1) + ": " + lines[i]);
        }

        try {
            Files.createDirectories(folder);
            Path file = folder.resolve(LocalDateTime.now().format(FILE) + "-bildschirm.txt");
            Files.write(file, out, StandardCharsets.UTF_8);
            return file;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Eine Zeile an den Ablauf haengen ({@code ablauf.txt}): welcher Knopf geklickt wurde, was
     * danach aufging, was der Server im Chat, in der Aktionsleiste oder als Titel geschrieben
     * hat und was du selbst eingegeben hast. Zusammen mit den Menue-Dateien zeigt das den
     * ganzen Weg, etwa "Order erstellen" Schritt fuer Schritt. Laeuft auch vom Netzwerk-Thread.
     */
    public static synchronized void log(Path folder, String line) {
        try {
            Files.createDirectories(folder);
            Files.writeString(folder.resolve("ablauf.txt"), LocalDateTime.now().format(TIME) + "  " + line + System.lineSeparator(),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // Eine fehlende Zeile im Ablauf ist kein Grund, das Spiel zu stoeren
        }
    }

    /** Erste Tooltip-Zeile bzw. Name des Items auf einem Platz - damit der Klick im Ablauf lesbar ist. */
    public static String describe(HandledScreen<?> screen, int slotId) {
        if (slotId < 0 || slotId >= screen.getScreenHandler().slots.size()) return "(ausserhalb)";

        ItemStack stack = screen.getScreenHandler().slots.get(slotId).getStack();
        if (stack.isEmpty()) return "(leer)";

        StringBuilder sb = new StringBuilder(Registries.ITEM.getId(stack.getItem()).toString())
            .append(" \"").append(stack.getName().getString()).append('"');
        LoreComponent lore = stack.get(DataComponentTypes.LORE);
        if (lore != null && !lore.lines().isEmpty()) sb.append(" | ").append(lore.lines().getFirst().getString());
        return sb.toString();
    }

    private static String menuType(HandledScreen<?> screen) {
        try {
            return String.valueOf(Registries.SCREEN_HANDLER.getId(screen.getScreenHandler().getType()));
        } catch (UnsupportedOperationException e) {
            return screen.getClass().getSimpleName();
        }
    }

    private static String codepoints(String text) {
        StringBuilder sb = new StringBuilder();
        text.codePoints().forEach(cp -> {
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(cp < 128 && cp >= 32 ? String.valueOf((char) cp) : String.format(Locale.ROOT, "U+%04X", cp));
        });
        return sb.toString();
    }
}

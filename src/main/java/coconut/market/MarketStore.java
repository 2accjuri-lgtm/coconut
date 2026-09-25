package coconut.market;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * Marktverlauf auf der Festplatte: eine Textdatei, eine Zeile pro Ereignis, tab-getrennt.
 *
 * <pre>
 * S  zeit  item  name  stackgroesse  handelbar  verkaufs-erkennung  guenstigster  median  angebote  menge
 * V  zeit  item  stueck  stueckpreis             (Angebot verschwunden = verkauft)
 * F  zeit  item  stueck  stueckpreis             (an eine Order geliefert)
 * O  zeit  item  name  hoechste-order  offene-menge
 * </pre>
 *
 * Eine einfache Textdatei statt einer Datenbank: keine zusaetzliche Bibliothek im Mod, lesbar
 * mit jedem Editor, und ein abgebrochener Schreibvorgang verdirbt hoechstens eine Zeile.
 */
public final class MarketStore implements AutoCloseable {
    private final Path file;
    private BufferedWriter writer;

    public MarketStore(Path file) {
        this.file = file;
    }

    /** Gespeicherte Zeilen in den Verlauf einspielen; aelteres als der Rueckblick wird uebersprungen. */
    public void load(MarketHistory history, long now, double lookbackHours) throws IOException {
        if (!Files.exists(file)) return;

        long limit = now - (long) (lookbackHours * 3_600_000);
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (String line : lines) {
            String[] f = line.split("\t", 3);
            if (f.length < 2) continue;
            try {
                if (Long.parseLong(f[1]) < limit) continue;
            } catch (NumberFormatException e) {
                continue;
            }
            history.replay(line);
        }
    }

    /** Eine Zeile anhaengen. */
    public synchronized void append(String line) {
        try {
            if (writer == null) {
                Files.createDirectories(file.getParent());
                writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            writer.write(line);
            writer.newLine();
        } catch (IOException ignored) {
            // Speichern ist Komfort - der Handel soll daran nicht scheitern
        }
    }

    public synchronized void flush() {
        try {
            if (writer != null) writer.flush();
        } catch (IOException ignored) {
        }
    }

    @Override
    public synchronized void close() {
        try {
            if (writer != null) writer.close();
        } catch (IOException ignored) {
        }
        writer = null;
    }
}

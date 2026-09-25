package coconut.license;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Legt die signierte Lizenzantwort ab und holt sie wieder.
 *
 * <p>Mehr nicht: kein Pruefen, kein Entscheiden, keine Anzeige. Was hier heraus kommt, ist
 * eine Zeichenkette, deren Echtheit erst die Bibliothek anhand der Signatur beurteilt -
 * diese Klasse muss ihr also nicht trauen und tut es auch nicht.
 *
 * <p>Der eingegebene Schluessel wird bewusst nicht gespeichert. In der signierten Antwort
 * steckt alles, was fuer spaetere Starts noetig ist.
 *
 * <p>Die Lizenz gehoert dem Rechner, nicht der Instanz - gebunden ist sie an seinen
 * Maschinencode. Darum liegt sie in einem Ordner, den alle Instanzen teilen
 * ({@link #machineFolder()}): einmal aktiviert, und jede weitere Instanz startet sofort.
 */
public class LicenseStorage {
    private static final String FILE_NAME = "license.txt";

    private final Path file;

    public LicenseStorage(Path folder) {
        this.file = folder.resolve(FILE_NAME);
    }

    /**
     * Der Ordner, den alle Minecraft-Instanzen dieses Benutzers teilen: unter Windows
     * {@code %APPDATA%\coconut}, sonst {@code ~/.coconut}.
     */
    public static Path machineFolder() {
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) return Path.of(appData, "coconut");

        return Path.of(System.getProperty("user.home"), ".coconut");
    }

    /** Der gemeinsame Speicher fuer diesen Rechner; siehe {@link #shared(Path, Path)}. */
    public static LicenseStorage shared(Path instanceFolder) {
        return shared(machineFolder(), instanceFolder);
    }

    /**
     * Der gemeinsame Speicher. Liegt dort noch nichts, aber im Ordner der Instanz eine
     * Lizenz von frueher, wird sie einmal hinuebergenommen - wer schon aktiviert hat, muss
     * es nicht noch einmal tun. Ob sie echt ist, prueft wie immer erst die Signatur.
     */
    static LicenseStorage shared(Path machineFolder, Path instanceFolder) {
        LicenseStorage shared = new LicenseStorage(machineFolder);

        if (!shared.exists() && instanceFolder != null) {
            new LicenseStorage(instanceFolder).load().ifPresent(shared::save);
        }

        return shared;
    }

    public Path path() {
        return file;
    }

    public boolean exists() {
        return Files.exists(file);
    }

    /**
     * Die gespeicherte Antwort, oder nichts, wenn keine da ist oder die Datei offensichtlich
     * nicht taugt. Ob der Inhalt echt ist, entscheidet spaeter die Signaturpruefung.
     */
    public Optional<String> load() {
        if (!Files.exists(file)) return Optional.empty();

        try {
            String content = Files.readString(file, StandardCharsets.UTF_8).trim();
            return content.isEmpty() ? Optional.empty() : Optional.of(content);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** @return ob das Schreiben geklappt hat */
    public boolean save(String signedLicense) {
        if (signedLicense == null || signedLicense.isBlank()) return false;

        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, signedLicense, StandardCharsets.UTF_8);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public void clear() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Beim naechsten Start faellt die Datei ohnehin durch die Signaturpruefung
        }
    }
}

package coconut.license;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Die Ablage: speichern, lesen, loeschen - und kaputte Dateien erkennen. */
class LicenseStorageTest {
    @Test
    void speichernUndLesen(@TempDir Path folder) {
        LicenseStorage storage = new LicenseStorage(folder);

        assertFalse(storage.exists());
        assertTrue(storage.load().isEmpty());

        assertTrue(storage.save("signierte-antwort"));
        assertTrue(storage.exists());
        assertEquals(Optional.of("signierte-antwort"), storage.load());
    }

    @Test
    void leereAntwortWirdNichtGespeichert(@TempDir Path folder) {
        LicenseStorage storage = new LicenseStorage(folder);

        assertFalse(storage.save(""));
        assertFalse(storage.save(null));
        assertFalse(storage.exists());
    }

    @Test
    void leereDateiGiltAlsNichtVorhanden(@TempDir Path folder) throws IOException {
        LicenseStorage storage = new LicenseStorage(folder);
        Files.writeString(storage.path(), "   \n", StandardCharsets.UTF_8);

        assertTrue(storage.load().isEmpty());
    }

    @Test
    void loeschenRaeumtAuf(@TempDir Path folder) {
        LicenseStorage storage = new LicenseStorage(folder);
        storage.save("irgendwas");

        storage.clear();

        assertFalse(storage.exists());
        assertTrue(storage.load().isEmpty());
    }

    @Test
    void loeschenOhneDateiWirftNicht(@TempDir Path folder) {
        new LicenseStorage(folder).clear();
    }

    /**
     * Eine veraenderte Datei kommt hier unbeanstandet heraus - das ist Absicht. Ob der
     * Inhalt echt ist, entscheidet die Signaturpruefung, nicht die Ablage.
     */
    @Test
    void veraenderterInhaltWirdDurchgereicht(@TempDir Path folder) {
        LicenseStorage storage = new LicenseStorage(folder);
        storage.save("nicht-signiert");

        assertEquals(Optional.of("nicht-signiert"), storage.load());
    }

    @Test
    void sharedTakesOverLicenseFromInstanceOnce(@TempDir Path temp) {
        Path machine = temp.resolve("machine");
        Path instance = temp.resolve("instance");
        new LicenseStorage(instance).save("alte-lizenz");

        LicenseStorage shared = LicenseStorage.shared(machine, instance);

        assertEquals(Optional.of("alte-lizenz"), shared.load());
        assertEquals(machine.resolve("license.txt"), shared.path());
    }

    @Test
    void sharedKeepsExistingMachineLicense(@TempDir Path temp) {
        Path machine = temp.resolve("machine");
        Path instance = temp.resolve("instance");
        new LicenseStorage(machine).save("rechner-lizenz");
        new LicenseStorage(instance).save("instanz-lizenz");

        assertEquals(Optional.of("rechner-lizenz"), LicenseStorage.shared(machine, instance).load());
    }

    @Test
    void sharedWithoutAnyLicenseStaysEmpty(@TempDir Path temp) {
        LicenseStorage shared = LicenseStorage.shared(temp.resolve("machine"), temp.resolve("instance"));

        assertFalse(shared.exists());
    }
}

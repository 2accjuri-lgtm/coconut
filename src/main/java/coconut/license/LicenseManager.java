package coconut.license;

import coconut.Coconut;
import coconut.util.network.Async;
import io.cryptolens.methods.Helpers;
import io.cryptolens.methods.Key;
import io.cryptolens.models.APIError;
import io.cryptolens.models.ActivateModel;
import io.cryptolens.models.LicenseKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Fuehrt die Lizenzpruefung: beim Start aus der gespeicherten Antwort, auf Wunsch neu beim
 * Server.
 *
 * <p>Zwei Wege fuehren zum freigeschalteten Client. Der gewoehnliche ist der stille: beim
 * Start liegt eine signierte Antwort vom letzten Mal vor, die Bibliothek prueft die
 * Signatur gegen den oeffentlichen Schluessel, und wenn Produkt, Laufzeit und Rechner
 * stimmen, war kein Netz noetig. Der andere ist die Aktivierung mit einem Schluessel.
 *
 * <p>Dass die Anfrage durchging, reicht nie: geprueft werden immer Produktnummer, Sperre,
 * Laufzeit und Rechnerbindung. Diese Pruefung steht in {@link #verify} und kennt weder
 * Netz noch Dateien - damit laesst sie sich einzeln testen.
 *
 * <p>Ohne Netz kommt der Client nur hoch, wenn eine gueltige gespeicherte Antwort da ist.
 * Ein Ausfall schaltet nichts frei, was vorher nicht schon freigeschaltet war.
 */
public final class LicenseManager {
    private static LicenseStorage storage;
    private static LicenseResult result = LicenseResult.of(LicenseState.UNINITIALIZED, "");
    private static String machineCode;

    /** Ob {@link #machineCode} von der Bibliothek stammt und nicht vom Rueckfall. */
    private static boolean officialMachineCode;

    private LicenseManager() {}

    // ------------------------------------------------------------------ Zustand

    public static LicenseResult result() {
        return result;
    }

    public static LicenseState state() {
        return result.state();
    }

    public static boolean unlocked() {
        return result.unlocked();
    }

    // ------------------------------------------------------------------ Start

    /**
     * Prueft beim Start, was lokal vorliegt. Laeuft ohne Netz und ohne eigenen Faden - es
     * wird nur eine Datei gelesen und eine Signatur geprueft.
     */
    public static LicenseResult init(LicenseStorage licenseStorage) {
        storage = licenseStorage;

        if (!LicenseConfig.configured()) {
            result = LicenseResult.error(LicenseConfig.missing());
            Coconut.LOG.warn("Lizenzsystem unvollstaendig eingerichtet - der Client bleibt gesperrt.");
            return result;
        }

        result = checkStored();
        Coconut.LOG.info("Lizenzpruefung: {}", result.state());

        return result;
    }

    /** Die gespeicherte Antwort lesen und beurteilen. */
    private static LicenseResult checkStored() {
        Optional<String> stored = storage.load();
        if (stored.isEmpty()) return LicenseResult.needsActivation();

        LicenseKey license;
        try {
            license = LicenseKey.LoadFromString(LicenseConfig.rsaPublicKey(), stored.get(),
                LicenseConfig.SIGNATURE_MAX_AGE_DAYS);
        } catch (Exception e) {
            // Unlesbare oder veraenderte Datei - wegwerfen und neu aktivieren lassen
            Coconut.LOG.warn("Gespeicherte Lizenz ist unbrauchbar ({})", e.getClass().getSimpleName());
            storage.clear();
            return LicenseResult.needsActivation();
        }

        if (license == null) {
            Coconut.LOG.warn("Gespeicherte Lizenz hat die Signaturpruefung nicht bestanden.");
            storage.clear();
            return LicenseResult.needsActivation();
        }

        LicenseResult verified = verify(license, onRightMachine(license), LicenseState.OFFLINE_VALID);
        if (!verified.unlocked()) storage.clear();

        return verified;
    }

    // ------------------------------------------------------------------ Aktivierung

    /**
     * Aktiviert einen Schluessel. Laeuft auf einem Nebenlaeufer, damit der Render-Faden
     * nicht wartet; das Ergebnis kommt ueber den Rueckruf - dort selbst dafuer sorgen,
     * dass Oberflaechen-Arbeit wieder auf dem Render-Faden landet.
     */
    public static void activate(String licenseKey, Consumer<LicenseResult> callback) {
        String key = licenseKey == null ? "" : licenseKey.trim();

        if (key.isEmpty()) {
            deliver(LicenseResult.of(LicenseState.NEEDS_ACTIVATION, "Bitte einen Lizenzschluessel eingeben."), callback);
            return;
        }

        if (!LicenseConfig.configured()) {
            deliver(LicenseResult.error(LicenseConfig.missing()), callback);
            return;
        }

        result = LicenseResult.of(LicenseState.ACTIVATING, "Aktiviere ...");
        Async.execute(() -> deliver(requestActivation(key), callback));
    }

    /** Der eigentliche Aufruf beim Server, inklusive aller Pruefungen danach. */
    private static LicenseResult requestActivation(String key) {
        APIError error = new APIError();
        LicenseKey license;

        try {
            license = Key.Activate(LicenseConfig.accessToken(), LicenseConfig.rsaPublicKey(),
                new ActivateModel(LicenseConfig.PRODUCT_ID, key, machineCode()), error);
        } catch (Exception e) {
            // Kein Netz, Zeitueberschreitung, kaputte Antwort - alles dasselbe fuer den Nutzer
            Coconut.LOG.warn("Aktivierung fehlgeschlagen ({})", e.getClass().getSimpleName());
            return offlineFallback("Lizenzserver nicht erreichbar.");
        }

        if (license == null) return fromApiError(error);

        LicenseResult verified = verify(license, onRightMachine(license), LicenseState.VALID);
        if (!verified.unlocked()) return verified;

        // Erst jetzt, nach bestandener Pruefung, wird die Antwort fuer spaetere Starts abgelegt
        String signed = license.SaveAsString();
        if (!storage.save(signed)) {
            Coconut.LOG.warn("Lizenz konnte nicht gespeichert werden - beim naechsten Start ist wieder Netz noetig.");
        }

        return verified;
    }

    /**
     * Schlaegt die Anfrage fehl, zaehlt nur, was schon gespeichert war. Ein Ausfall darf
     * nichts freischalten, was vorher nicht gueltig war.
     */
    private static LicenseResult offlineFallback(String message) {
        LicenseResult stored = checkStored();
        if (stored.unlocked()) return stored;

        return LicenseResult.error(message);
    }

    // ------------------------------------------------------------------ Pruefung

    /**
     * Die eigentliche Beurteilung einer Lizenz - ohne Netz, ohne Dateien, ohne Oberflaeche.
     *
     * @param license   was Server oder Datei geliefert haben
     * @param machineOk ob dieser Rechner freigeschaltet ist
     * @param success   welcher Zustand bei Erfolg gilt: frisch geprueft oder offline
     */
    static LicenseResult verify(LicenseKey license, boolean machineOk, LicenseState success) {
        if (license == null) return LicenseResult.invalid("Lizenz konnte nicht geprueft werden.");

        if (license.ProductId != LicenseConfig.PRODUCT_ID) {
            return LicenseResult.invalid("Diese Lizenz gehoert zu einem anderen Produkt.");
        }

        if (license.Block) {
            return LicenseResult.invalid("Diese Lizenz wurde gesperrt.");
        }

        if (expired(license, Instant.now().getEpochSecond())) {
            return LicenseResult.expired();
        }

        if (!machineOk) {
            return LicenseResult.invalid("Diese Lizenz ist nicht fuer diesen Rechner freigeschaltet.");
        }

        return success == LicenseState.OFFLINE_VALID ? LicenseResult.offlineValid() : LicenseResult.valid();
    }

    /** Laufzeitende als Unix-Zeit; 0 heisst unbegrenzt. */
    static boolean expired(LicenseKey license, long nowEpochSeconds) {
        return license.Expires > 0 && license.Expires < nowEpochSeconds;
    }

    /**
     * Ist dieser Rechner freigeschaltet?
     *
     * <p>Zwei Feinheiten, auf die der Quick Start hinweist. Erstens: Hat die Lizenz gar
     * kein Maschinenlimit, gibt es nichts zu binden - die Pruefung wuerde dann immer nein
     * sagen und jede gueltige Lizenz abweisen. Zweitens: Solange die Bibliothek den
     * Maschinencode selbst bildet, soll auch sie ihn vergleichen; nur beim eigenen
     * Rueckfallcode wird die Fassung mit uebergebener Kennung genommen.
     */
    private static boolean onRightMachine(LicenseKey license) {
        if (!machineBindingRequired(license)) return true;

        try {
            String code = machineCode();

            return officialMachineCode
                ? Helpers.IsOnRightMachine(license, LicenseConfig.MACHINE_CODE_VERSION)
                : Helpers.IsOnRightMachine(license, code);
        } catch (Exception e) {
            Coconut.LOG.warn("Rechnerbindung liess sich nicht pruefen ({})", e.getClass().getSimpleName());
            return false;
        }
    }

    /** Ohne Maschinenlimit ist die Lizenz an keinen Rechner gebunden. */
    static boolean machineBindingRequired(LicenseKey license) {
        return license != null && license.MaxNoOfMachines > 0;
    }

    // ------------------------------------------------------------------ Rechnerkennung

    /**
     * Die Kennung dieses Rechners.
     *
     * <p>Zuerst die der Bibliothek - nur damit passen Aktivierung und spaetere Pruefung
     * zusammen. Sie braucht allerdings eine Zusatzbibliothek fuer die Hardware-Merkmale,
     * die in einem Mod-Jar nichts zu suchen hat; faellt sie aus, wird eine eigene, ebenso
     * gleichbleibende Kennung gebildet. Die Bibliothek sieht diesen Fall vor.
     */
    public static synchronized String machineCode() {
        if (machineCode != null) return machineCode;

        try {
            String official = Helpers.GetMachineCode(LicenseConfig.MACHINE_CODE_VERSION);
            if (official != null && !official.isBlank()) {
                machineCode = official;
                officialMachineCode = true;
                return machineCode;
            }
        } catch (Throwable t) {
            Coconut.LOG.info("Maschinencode der Bibliothek nicht verfuegbar, nutze eigenen.");
        }

        machineCode = fallbackMachineCode();
        officialMachineCode = false;

        return machineCode;
    }

    /** Gleichbleibend pro Rechner und Konto, ohne Zusatzbibliothek. */
    private static String fallbackMachineCode() {
        String raw = System.getProperty("os.name", "?")
            + "|" + System.getProperty("os.arch", "?")
            + "|" + System.getProperty("user.name", "?")
            + "|" + hostName();

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    private static String hostName() {
        String name = System.getenv("COMPUTERNAME");
        if (name == null || name.isBlank()) name = System.getenv("HOSTNAME");

        return name == null ? "?" : name;
    }

    // ------------------------------------------------------------------ Fehler uebersetzen

    /**
     * Die Meldung des Servers in einen Satz uebersetzen, den man zeigen kann. Die
     * Rohmeldung landet nur im Log - der Schluessel selbst nie, weder hier noch dort.
     */
    private static LicenseResult fromApiError(APIError error) {
        String raw = error == null || error.message == null ? "" : error.message;
        String lower = raw.toLowerCase(Locale.ROOT);

        Coconut.LOG.warn("Aktivierung abgelehnt: {}", raw.isBlank() ? "ohne Angabe" : raw);

        if (lower.contains("limit") && (lower.contains("machine") || lower.contains("device"))) {
            return LicenseResult.invalid("Die Lizenz ist bereits auf der erlaubten Zahl von Rechnern aktiv.");
        }
        if (lower.contains("blocked")) {
            return LicenseResult.invalid("Diese Lizenz wurde gesperrt.");
        }
        if (lower.contains("expired")) {
            return LicenseResult.expired();
        }
        if (lower.contains("could not be found") || lower.contains("not found") || lower.contains("does not exist")) {
            return LicenseResult.invalid("Diesen Lizenzschluessel gibt es nicht.");
        }
        if (lower.contains("product")) {
            return LicenseResult.invalid("Diese Lizenz gehoert zu einem anderen Produkt.");
        }
        // Der Server lehnt den Zugangstoken ab - das ist kein Problem des Nutzers, sondern
        // der Einrichtung. Die Bibliothek reicht solche Faelle als HTTP-Fehler durch.
        if (lower.contains("unable to authenticate") || lower.contains("unauthorized")
            || lower.contains("access token") || lower.contains("permission")
            || lower.contains("401") || lower.contains("403")) {
            return LicenseResult.error("Das Lizenzsystem ist falsch eingerichtet: der Zugangstoken wird abgelehnt.");
        }

        // Verbindungsprobleme melden sich als Ein-/Ausgabefehler ohne Statuscode
        if (lower.contains("unknownhost") || lower.contains("timed out") || lower.contains("connect")) {
            return LicenseResult.error("Lizenzserver nicht erreichbar.");
        }

        return LicenseResult.error("Die Lizenz konnte nicht geprueft werden.");
    }

    private static void deliver(LicenseResult value, Consumer<LicenseResult> callback) {
        result = value;
        if (callback != null) callback.accept(value);
    }
}

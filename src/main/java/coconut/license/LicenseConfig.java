package coconut.license;

import coconut.Coconut;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Alles, was die Lizenzpruefung an Einstellungen braucht - an einer Stelle.
 *
 * <p>Drei Dinge werden unterschieden:
 * <ul>
 *   <li><b>Produkt-Nummer</b> und <b>oeffentlicher Schluessel</b> sind keine Geheimnisse.
 *       Sie stehen hier im Quelltext, damit man sie beim Lesen sofort findet.</li>
 *   <li>Der <b>Access Token</b> ist eines. Er steht nirgends im Quelltext, sondern wird
 *       beim Bauen in {@code coconut-license.properties} geschrieben (aus einer lokalen
 *       Gradle-Eigenschaft oder der Umgebung). Fuer die Entwicklung laesst er sich
 *       zusaetzlich aus einer Datei neben der Konfiguration oder aus der Umgebung
 *       nachreichen, ohne neu zu bauen.</li>
 * </ul>
 *
 * <p>Der Token darf nur aktivieren duerfen und auf dieses Produkt beschnitten sein - mehr
 * Rechte haben in einer ausgelieferten Anwendung nichts verloren.
 */
public final class LicenseConfig {
    /** Produkt "CoconutClient". Keine geheime Angabe. */
    public static final int PRODUCT_ID = 33349;

    /**
     * Oeffentlicher RSA-Schluessel aus dem Devolens-Konto, gegen den signierte Antworten
     * geprueft werden. Ebenfalls kein Geheimnis - ohne ihn laesst sich nichts faelschen,
     * mit ihm nichts ausstellen.
     *
     * <p>Aus dem Quick Start uebernehmen und hier einsetzen. Leer heisst: keine Pruefung
     * moeglich, der Client bleibt zu.
     */
    private static final String RSA_PUBLIC_KEY =
        "<RSAKeyValue><Modulus>mB2pw7B9QeyPYg8KkGtdWKaOCbl6kXnR9Xt1YvXqV/3ltrGo1iDIaoBMUvecyTHHi04jLrMO5l5sumMU1xL0r5dF4/VaEKz5uGJFfyjnDhviCRSGpt+dC9zCiGDNFbW8gwOmxqPaFoE8/2wPb6nufbMIVVKIQV51jSi46oYsJrH1MXC+rZ5Bu824xNfG5t02nV9AQN8btxry9Y6MpV5JN2ajo4bslnHP+ABWiYDA0Mth2tRNxvb2BcEE5HOFejUlnBHsy9n8djAzISwMTPx4GW1h8pWFJ0wPvNYyx8vrxkXapHs3dXLSop+enfcVPkqh4CJDkmT4ym1z/LXs6Zcd3Q==</Modulus><Exponent>AQAB</Exponent></RSAKeyValue>";

    /**
     * Wie alt die gespeicherte Signatur hoechstens sein darf, in Tagen. Danach wird wieder
     * beim Server nachgefragt. Null schaltet die Frist ab.
     */
    public static final int SIGNATURE_MAX_AGE_DAYS = 30;

    /** Fassung des Maschinencodes, wie ihn die Bibliothek bildet. */
    public static final int MACHINE_CODE_VERSION = 2;

    private static final String RESOURCE = "/coconut-license.properties";
    private static final String TOKEN_ENV = "CRYPTOLENS_TOKEN";

    private static Properties loaded;

    private LicenseConfig() {}

    /** Der oeffentliche Schluessel, notfalls aus der Konfigurationsdatei nachgereicht. */
    public static String rsaPublicKey() {
        if (!RSA_PUBLIC_KEY.isBlank()) return RSA_PUBLIC_KEY;

        return properties().getProperty("rsa_public_key", "").trim();
    }

    /**
     * Der Access Token. Reihenfolge: beim Bauen eingesetzt, dann Umgebung, dann eine
     * lokale Datei im Mod-Ordner - so laesst sich in der Entwicklung nachbessern, ohne
     * dass der Wert je ins Repo wandert.
     */
    public static String accessToken() {
        String fromBuild = properties().getProperty("token", "").trim();
        if (!fromBuild.isBlank() && !fromBuild.startsWith("$")) return fromBuild;

        String fromEnv = System.getenv(TOKEN_ENV);
        if (fromEnv != null && !fromEnv.isBlank()) return fromEnv.trim();

        return fromFile();
    }

    public static boolean configured() {
        return !rsaPublicKey().isBlank() && !accessToken().isBlank();
    }

    /**
     * Was fehlt, im Klartext fuer die Anzeige - ohne den fehlenden Wert selbst zu nennen.
     */
    public static String missing() {
        boolean key = rsaPublicKey().isBlank();
        boolean token = accessToken().isBlank();

        if (key && token) return "Lizenzsystem nicht eingerichtet: oeffentlicher Schluessel und Zugangstoken fehlen.";
        if (key) return "Lizenzsystem nicht eingerichtet: oeffentlicher Schluessel fehlt.";
        if (token) return "Lizenzsystem nicht eingerichtet: Zugangstoken fehlt.";

        return "";
    }

    /** Entwicklungsweg: eine Datei neben der Konfiguration, die nicht im Repo liegt. */
    private static String fromFile() {
        Path path = Coconut.FOLDER == null ? null : Coconut.FOLDER.resolve("license.properties");
        if (path == null || !Files.exists(path)) return "";

        try {
            Properties file = new Properties();
            file.load(Files.newBufferedReader(path, StandardCharsets.UTF_8));
            return file.getProperty("token", "").trim();
        } catch (IOException e) {
            Coconut.LOG.warn("license.properties liess sich nicht lesen", e);
            return "";
        }
    }

    private static synchronized Properties properties() {
        if (loaded != null) return loaded;

        loaded = new Properties();
        try (InputStream in = LicenseConfig.class.getResourceAsStream(RESOURCE)) {
            if (in != null) loaded.load(in);
        } catch (IOException e) {
            Coconut.LOG.warn("Lizenz-Konfiguration liess sich nicht lesen", e);
        }

        return loaded;
    }
}

package coconut.util.misc;

import coconut.Coconut;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Was gerade auf dem Rechner laeuft - Titel, Kuenstler, Position, Laenge.
 *
 * <p>Windows fuehrt darueber Buch: jede Anwendung, die Musik oder Video abspielt, meldet
 * sich bei den Medien-Steuerelementen an, die auch das Lautstaerke-Fenster fuellen. Diese
 * Schnittstelle gibt es nur als WinRT-API, an die Java nicht herankommt - darum liest ein
 * kleines PowerShell-Skript sie aus und schreibt jede Aenderung als JSON-Zeile.
 *
 * <p>Der Vorteil gegenueber dem Fenstertitel: es gibt Position und Laenge, es funktioniert
 * fuer jeden Player, und es gibt kein Konto und keinen Schluessel.
 *
 * <p>Das Skript laeuft dauerhaft, nicht einmal pro Abfrage - ein Prozessstart pro Sekunde
 * waere teuer. Gelesen wird auf einem eigenen Faden, gezeichnet wird aus den Feldern hier.
 */
public class MediaSession {
    private static final String SCRIPT = "media.ps1";

    private Process process;
    private Thread pump;

    private volatile String title = "";
    private volatile String artist = "";
    private volatile boolean playing;
    private volatile boolean shuffle;
    private volatile boolean repeat;
    private volatile int length;

    /** Letzte gemeldete Position und wann sie kam - dazwischen wird gerechnet. */
    private volatile int anchor;
    private volatile long anchorAt;

    private volatile String error;

    public synchronized void start(String appFilter) {
        stop();

        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            error = "Nur unter Windows";
            return;
        }

        try {
            Path script = extract();

            process = new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", script.toString(), appFilter == null ? "" : appFilter)
                .redirectErrorStream(false)
                .start();

            error = null;
            pump = new Thread(this::read, "coconut-media");
            pump.setDaemon(true);
            pump.start();
        } catch (Exception e) {
            error = "Start fehlgeschlagen";
            Coconut.LOG.warn("Medien-Sitzung liess sich nicht starten", e);
        }
    }

    public synchronized void stop() {
        if (process != null) {
            process.destroy();
            process = null;
        }

        pump = null;
        title = "";
        artist = "";
        playing = false;
        length = 0;
        anchor = 0;
    }

    /** Das Skript steckt im Mod-Jar und muss als Datei vorliegen, damit PowerShell es startet. */
    private Path extract() throws IOException {
        Path target = Coconut.FOLDER.resolve(SCRIPT);
        Files.createDirectories(Coconut.FOLDER);

        try (InputStream in = MediaSession.class.getResourceAsStream("/assets/coconut/" + SCRIPT)) {
            if (in == null) throw new IOException(SCRIPT + " fehlt im Jar");
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }

        return target;
    }

    private void read() {
        Process own = process;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(own.getInputStream(), StandardCharsets.UTF_8))) {
            String line;

            while ((line = reader.readLine()) != null) {
                if (process != own) return;   // inzwischen neu gestartet
                if (line.startsWith("{")) apply(line);
            }
        } catch (IOException ignored) {
            // Prozess beendet - der naechste start() richtet es wieder ein
        }
    }

    private void apply(String json) {
        String newTitle = text(json, "title");
        String newArtist = text(json, "artist");
        boolean nowPlaying = flag(json, "playing");
        int reported = number(json, "position");

        boolean sameTrack = newTitle.equals(title) && newArtist.equals(artist);
        double running = position();
        boolean wasPlaying = playing;

        title = newTitle;
        artist = newArtist;
        playing = nowPlaying;
        shuffle = flag(json, "shuffle");
        repeat = flag(json, "repeat");
        length = number(json, "length");

        // Manche Player - Browser vor allem - melden immer 0 statt der echten Stelle.
        // Dann laeuft die Uhr hier einfach weiter, statt bei jeder Meldung zurueckzuspringen.
        if (!sameTrack || reported > 0) {
            anchor = reported;
            anchorAt = System.currentTimeMillis();
        } else if (wasPlaying != nowPlaying) {
            anchor = (int) running;
            anchorAt = System.currentTimeMillis();
        }
    }

    // ------------------------------------------------------------------ Zugriff

    public String title() {
        return title;
    }

    public String artist() {
        return artist;
    }

    public boolean playing() {
        return playing;
    }

    public boolean shuffle() {
        return shuffle;
    }

    public boolean repeat() {
        return repeat;
    }

    public int length() {
        return length;
    }

    public boolean active() {
        return !title.isEmpty();
    }

    public String error() {
        return error;
    }

    /** Position in Sekunden - zwischen zwei Meldungen laeuft die Uhr hier weiter. */
    public double position() {
        double pos = anchor;
        if (playing) pos += (System.currentTimeMillis() - anchorAt) / 1000.0;

        return length > 0 ? Math.min(pos, length) : pos;
    }

    // ------------------------------------------------------------------ Winziger JSON-Leser
    // Die Zeilen sind flach und kommen aus dem eigenen Skript - eine Bibliothek waere zu viel.

    private static String text(String json, String key) {
        int at = json.indexOf("\"" + key + "\":\"");
        if (at == -1) return "";

        StringBuilder out = new StringBuilder();
        for (int i = at + key.length() + 4; i < json.length(); i++) {
            char c = json.charAt(i);

            if (c == '\\' && i + 1 < json.length()) {
                out.append(json.charAt(++i));
                continue;
            }
            if (c == '"') break;

            out.append(c);
        }

        return out.toString();
    }

    private static boolean flag(String json, String key) {
        int at = json.indexOf("\"" + key + "\":");
        return at != -1 && json.startsWith("true", at + key.length() + 3);
    }

    private static int number(String json, String key) {
        int at = json.indexOf("\"" + key + "\":");
        if (at == -1) return 0;

        int i = at + key.length() + 3;
        int end = i;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) end++;

        try {
            return Integer.parseInt(json.substring(i, end));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}

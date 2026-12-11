package coconut.net.proxy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Die Proxy-Liste ({@code proxies.txt}, eine Zeile pro Proxy) und die feste Zuordnung Account -> Proxy
 * ({@code proxy-zuordnung.txt}). Jeder Account bekommt beim ersten Verbinden den ersten freien Proxy und behaelt ihn;
 * ein Proxy gehoert nie zwei Accounts. Mehrere Minecraft-Instanzen teilen sich die Dateien - Lesen und Vergeben laeuft
 * deshalb unter einer Datei-Sperre.
 */
public final class ProxyStore {
    public static final String LIST_FILE = "proxies.txt";
    public static final String ASSIGN_FILE = "proxy-zuordnung.txt";
    private static final String LOCK_FILE = "proxy.lock";
    /** Zuordnung "ohne Proxy": dieser Account verbindet direkt. */
    public static final String DIRECT = "direkt";

    private static final String HEADER = """
        # Coconut Proxy-Liste (SOCKS5) - ein Proxy pro Zeile:
        #   host:port
        #   host:port:benutzer:passwort
        #   benutzer:passwort@host:port
        # Jeder Account bekommt automatisch einen eigenen Proxy (1 Account pro Proxy).
        """;

    private final Path dir;

    public ProxyStore(Path dir) {
        this.dir = dir;
    }

    public Path listFile() {
        return dir.resolve(LIST_FILE);
    }

    /** Liste anlegen (mit Erklaerung), falls es sie noch nicht gibt. */
    public Path ensureListFile() throws IOException {
        Files.createDirectories(dir);
        Path f = listFile();
        if (!Files.exists(f)) Files.writeString(f, HEADER, StandardCharsets.UTF_8);
        return f;
    }

    /** Alle lesbaren Proxys (doppelte nur einmal). */
    public List<ProxyEntry> list() {
        List<ProxyEntry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String line : readLines(listFile())) {
            ProxyEntry e = ProxyEntry.parse(line);
            if (e != null && seen.add(e.key())) out.add(e);
        }
        return out;
    }

    /** Zeilen, die weder leer noch Kommentar sind und sich nicht lesen lassen. */
    public int unreadable() {
        int n = 0;
        for (String line : readLines(listFile())) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#") && ProxyEntry.parse(t) == null) n++;
        }
        return n;
    }

    /** Einen Proxy an die Liste anhaengen. */
    public synchronized void add(ProxyEntry e) throws IOException {
        ensureListFile();
        try (FileLock ignored = lock()) {
            if (list().stream().anyMatch(x -> x.key().equals(e.key()))) return;
            String line = e.hasLogin() ? e.host() + ":" + e.port() + ":" + e.user() + ":" + e.pass() : e.host() + ":" + e.port();
            String now = Files.readString(listFile(), StandardCharsets.UTF_8);
            String sep = now.isEmpty() || now.endsWith("\n") ? "" : System.lineSeparator();
            Files.writeString(listFile(), sep + line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
    }

    /**
     * Proxy fuer diesen Account: der schon zugeordnete, sonst der erste freie (wird gespeichert).
     * {@code null}, wenn die Liste leer ist oder alle Proxys anderen Accounts gehoeren.
     */
    public synchronized ProxyEntry assign(String account, String name) throws IOException {
        Files.createDirectories(dir);
        try (FileLock ignored = lock()) {
            List<ProxyEntry> proxies = list();
            Map<String, String[]> map = readAssign();
            String key = pick(map, proxies, account, name);
            writeAssign(map);
            if (key == null) return null;
            for (ProxyEntry e : proxies) if (e.key().equals(key)) return e;
            return null;
        }
    }

    /** Nur nachsehen (ohne zu vergeben): Schluessel des Proxys dieses Accounts oder {@code null}. */
    public String assigned(String account) {
        String[] a = readAssign().get(account);
        return a == null ? null : a[0];
    }

    /** Wie viele Proxys aus der Liste gerade einem Account gehoeren. */
    public int assignedCount() {
        Set<String> keys = new HashSet<>();
        for (ProxyEntry e : list()) keys.add(e.key());
        int n = 0;
        for (String[] a : readAssign().values()) if (keys.contains(a[0])) n++;
        return n;
    }

    /** Verbindet dieser Account ohne Proxy? */
    public boolean isDirect(String account) {
        return DIRECT.equals(assigned(account));
    }

    /** Account ohne Proxy verbinden lassen ({@code true}) bzw. wieder automatisch einen geben ({@code false}). */
    public synchronized void setDirect(String account, String name, boolean direct) throws IOException {
        Files.createDirectories(dir);
        try (FileLock ignored = lock()) {
            Map<String, String[]> map = readAssign();
            if (direct) map.put(account, new String[] {DIRECT, name == null ? "" : name});
            else map.remove(account);
            writeAssign(map);
        }
    }

    /** Zuordnung dieses Accounts loesen - beim naechsten Verbinden bekommt er den naechsten freien Proxy. */
    public synchronized void release(String account) throws IOException {
        Files.createDirectories(dir);
        try (FileLock ignored = lock()) {
            Map<String, String[]> map = readAssign();
            if (map.remove(account) != null) writeAssign(map);
        }
    }

    /**
     * Alle Proxys wieder freigeben: jede Zuordnung Account -> Proxy faellt weg, neue Accounts bekommen sie beim
     * naechsten Verbinden. "Ohne Proxy" bleibt (das ist eine Einstellung des Accounts, keine Bindung).
     *
     * @return wie viele Zuordnungen geloest wurden
     */
    public synchronized int releaseAll() throws IOException {
        Files.createDirectories(dir);
        try (FileLock ignored = lock()) {
            Map<String, String[]> map = readAssign();
            int before = map.size();
            map.values().removeIf(a -> !DIRECT.equals(a[0]));
            int released = before - map.size();
            if (released > 0) writeAssign(map);
            return released;
        }
    }

    /**
     * Die Vergaberegel (ohne Dateien): Zuordnungen zu Proxys, die nicht mehr in der Liste stehen, fallen weg; hat der
     * Account einen, bleibt er; sonst bekommt er den ersten, der keinem anderen gehoert. Aendert {@code map}.
     *
     * @param map Account -> {Proxy-Schluessel, Name}
     * @return Schluessel des Proxys oder {@code null}, wenn keiner frei ist
     */
    static String pick(Map<String, String[]> map, List<ProxyEntry> proxies, String account, String name) {
        Set<String> keys = new HashSet<>();
        for (ProxyEntry e : proxies) keys.add(e.key());
        map.values().removeIf(a -> !DIRECT.equals(a[0]) && !keys.contains(a[0]));
        String[] mine = map.get(account);
        if (mine != null && DIRECT.equals(mine[0])) return null;
        if (mine != null) {
            if (name != null && !name.equals(mine[1])) map.put(account, new String[] {mine[0], name});
            return mine[0];
        }
        Set<String> taken = new HashSet<>();
        for (String[] a : map.values()) taken.add(a[0]);
        for (ProxyEntry e : proxies) {
            if (taken.contains(e.key())) continue;
            map.put(account, new String[] {e.key(), name == null ? "" : name});
            return e.key();
        }
        return null;
    }

    // ------------------------------------------------------------------ Dateien

    private Map<String, String[]> readAssign() {
        Map<String, String[]> map = new LinkedHashMap<>();
        for (String line : readLines(dir.resolve(ASSIGN_FILE))) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] p = line.split("\t", -1);
            if (p.length >= 2 && !p[0].isBlank() && !p[1].isBlank()) map.put(p[0].trim(), new String[] {p[1].trim(), p.length > 2 ? p[2].trim() : ""});
        }
        return map;
    }

    private void writeAssign(Map<String, String[]> map) throws IOException {
        StringBuilder sb = new StringBuilder("# Account -> Proxy (wird von Coconut verwaltet)\n");
        for (Map.Entry<String, String[]> e : map.entrySet()) {
            sb.append(e.getKey()).append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\n');
        }
        Files.writeString(dir.resolve(ASSIGN_FILE), sb.toString(), StandardCharsets.UTF_8);
    }

    private static List<String> readLines(Path f) {
        try {
            return Files.exists(f) ? Files.readAllLines(f, StandardCharsets.UTF_8) : List.of();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Sperre ueber alle Minecraft-Instanzen hinweg (wird mit dem Kanal wieder frei). */
    private FileLock lock() throws IOException {
        FileChannel ch = FileChannel.open(dir.resolve(LOCK_FILE), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock l = ch.lock();
            return new FileLock(ch, 0, Long.MAX_VALUE, false) {
                @Override public boolean isValid() { return l.isValid(); }
                @Override public void release() throws IOException {
                    try {
                        l.release();
                    } finally {
                        ch.close();
                    }
                }
            };
        } catch (IOException | RuntimeException e) {
            ch.close();
            throw e;
        }
    }
}

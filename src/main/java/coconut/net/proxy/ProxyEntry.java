package coconut.net.proxy;

import java.util.Locale;

/**
 * Ein SOCKS5-Proxy aus der Liste. Erlaubte Schreibweisen (eine pro Zeile):
 * {@code host:port}, {@code host:port:benutzer:passwort}, {@code benutzer:passwort@host:port},
 * jeweils optional mit {@code socks5://} davor.
 */
public record ProxyEntry(String host, int port, String user, String pass) {

    /** Eindeutiger Schluessel fuer die Zuordnung (ohne Passwort). */
    public String key() {
        return (user == null ? "" : user + "@") + host.toLowerCase(Locale.ROOT) + ":" + port;
    }

    public boolean hasLogin() {
        return user != null && !user.isEmpty();
    }

    /** Fuer Anzeige und Log - nie mit Passwort. */
    @Override
    public String toString() {
        return host + ":" + port + (hasLogin() ? " (" + user + ")" : "");
    }

    /** Eine Zeile lesen; {@code null} bei Leerzeile, Kommentar ({@code #}) oder unlesbarem Eintrag. */
    public static ProxyEntry parse(String line) {
        if (line == null) return null;
        String s = line.trim();
        if (s.isEmpty() || s.startsWith("#")) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        for (String scheme : new String[] {"socks5h://", "socks5://", "socks://"}) {
            if (lower.startsWith(scheme)) {
                s = s.substring(scheme.length());
                break;
            }
        }
        String user = null, pass = null, hostPort = s;
        int at = s.lastIndexOf('@');
        if (at >= 0) {
            String login = s.substring(0, at);
            hostPort = s.substring(at + 1);
            int c = login.indexOf(':');
            if (c < 0) return null;
            user = login.substring(0, c);
            pass = login.substring(c + 1);
        }
        String[] parts = hostPort.split(":", -1);
        if (at < 0 && parts.length == 4) {
            user = parts[2];
            pass = parts[3];
        } else if (parts.length != 2) {
            return null;
        }
        String host = parts[0].trim();
        if (host.isEmpty() || host.contains(" ")) return null;
        int port;
        try {
            port = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (port < 1 || port > 65535) return null;
        if (user != null && (user.isEmpty() || user.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 255
            || pass.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 255)) return null;
        return new ProxyEntry(host, port, user, pass);
    }
}

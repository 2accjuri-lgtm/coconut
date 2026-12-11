package coconut.modules.player;

import coconut.module.Categories;
import coconut.module.Module;
import coconut.net.proxy.ProxyConnect;
import coconut.net.proxy.ProxyEntry;
import coconut.net.proxy.ProxyStore;
import coconut.setting.ActionSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Util;

import java.io.IOException;

/**
 * SOCKS5-Proxy fuer die Serververbindung. Die Proxys stehen in einer gespeicherten Liste ({@code coconut/proxies.txt});
 * jeder Account bekommt beim ersten Verbinden automatisch einen eigenen und behaelt ihn (1 Account pro Proxy).
 * Wirkt beim naechsten Verbinden - eine laufende Verbindung bleibt, wie sie ist.
 */
public class ProxyModule extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    final Setting<String> list = sgGeneral.add(new ActionSetting.Builder()
        .name("proxy-list")
        .description("Die gespeicherte Proxy-Liste (eine Zeile pro Proxy: host:port oder host:port:benutzer:passwort). Gilt für alle Minecraft-Fenster.")
        .summary(this::listSummary)
        .action(this::openList)
        .hint("Klick: Liste im Editor öffnen")
        .build());

    final Setting<String> input = sgGeneral.add(new StringSetting.Builder()
        .name("new-proxy")
        .description("Proxy eintragen (host:port oder host:port:benutzer:passwort), mehrere mit Leerzeichen getrennt - dann „Hinzufügen“ klicken.")
        .defaultValue("")
        .placeholder("1.2.3.4:1080:benutzer:passwort")
        .wide()
        .build());

    final Setting<String> add = sgGeneral.add(new ActionSetting.Builder()
        .name("add")
        .description("Die Proxys aus dem Feld darüber in die Liste übernehmen.")
        .summary(() -> "Hinzufügen")
        .action(this::addInput)
        .build());

    final Setting<String> mine = sgGeneral.add(new ActionSetting.Builder()
        .name("this-account")
        .description("Welcher Proxy zu diesem Account gehört. Links: diesen Account mit oder ohne Proxy verbinden lassen (gilt dauerhaft für diesen Account). Rechts: anderen Proxy nehmen.")
        .summary(this::mineSummary)
        .action(this::toggleDirect)
        .rightAction(this::releaseMine)
        .hint("Links: mit/ohne Proxy, Rechts: anderen Proxy")
        .build());

    /** Zeitpunkt des ersten Klicks auf "Alle freigeben" (zweiter Klick binnen 5 s bestaetigt). */
    private long resetArmedAt;

    final Setting<String> resetAll = sgGeneral.add(new ActionSetting.Builder()
        .name("release-all")
        .description("Löst alle Zuordnungen Account -> Proxy, damit neue Accounts die Proxys bekommen. Accounts, die gerade verbunden sind, behalten ihre Verbindung bis zum nächsten Verbinden. „Ohne Proxy“ bleibt.")
        .summary(this::resetSummary)
        .action(this::releaseAll)
        .hint("Zweimal klicken: alle Proxys freigeben")
        .build());

    public ProxyModule() {
        super(Categories.Player, "proxy",
            "Verbindet über SOCKS5-Proxys aus einer gespeicherten Liste – jeder Account bekommt automatisch seinen eigenen. Wirkt beim nächsten Verbinden.",
            "socks", "socks5");
    }

    @Override
    public void onActivate() {
        ProxyStore s = ProxyConnect.store();
        int n = s.list().size();
        if (n == 0) info("Die Proxy-Liste ist leer – ohne freien Proxy wird nicht verbunden. Proxys oben eintragen.");
        else info("%d Proxys in der Liste. Gilt ab dem nächsten Verbinden.", n);
    }

    private String listSummary() {
        ProxyStore s = ProxyConnect.store();
        int n = s.list().size();
        int bad = s.unreadable();
        return n + " Proxys, " + s.assignedCount() + " vergeben" + (bad > 0 ? ", " + bad + " Zeilen unlesbar" : "");
    }

    private String mineSummary() {
        var session = MinecraftClient.getInstance().getSession();
        String key = ProxyConnect.store().assigned(ProxyConnect.account(session));
        if (ProxyStore.DIRECT.equals(key)) return "ohne Proxy";
        return key == null ? "mit Proxy (bekommt beim Verbinden einen)" : key;
    }

    private void openList() {
        try {
            Util.getOperatingSystem().open(ProxyConnect.store().ensureListFile());
        } catch (IOException e) {
            error("Liste nicht anlegbar: %s", e.getMessage());
        }
    }

    private void addInput() {
        String text = input.get();
        if (text == null || text.isBlank()) {
            info("Erst einen Proxy ins Feld „new-proxy“ eintragen.");
            return;
        }
        int ok = 0, bad = 0;
        for (String part : text.trim().split("[\\s,;]+")) {
            ProxyEntry e = ProxyEntry.parse(part);
            if (e == null) {
                bad++;
                continue;
            }
            try {
                ProxyConnect.store().add(e);
                ok++;
            } catch (IOException ex) {
                error("Liste nicht speicherbar: %s", ex.getMessage());
                return;
            }
        }
        input.set("");
        if (bad > 0) warning("%d hinzugefügt, %d nicht lesbar (host:port oder host:port:benutzer:passwort).", ok, bad);
        else info("%d Proxy(s) hinzugefügt.", ok);
    }

    private void toggleDirect() {
        var session = MinecraftClient.getInstance().getSession();
        String account = ProxyConnect.account(session);
        boolean direct = !ProxyConnect.store().isDirect(account);
        try {
            ProxyConnect.store().setDirect(account, session.getUsername(), direct);
            info(direct ? "%s verbindet ab jetzt ohne Proxy." : "%s bekommt beim nächsten Verbinden wieder einen Proxy.", session.getUsername());
        } catch (IOException e) {
            error("Nicht speicherbar: %s", e.getMessage());
        }
    }

    private String resetSummary() {
        if (System.currentTimeMillis() - resetArmedAt < 5000) return "Nochmal klicken zum Bestätigen";
        return "Alle freigeben (" + ProxyConnect.store().assignedCount() + " vergeben)";
    }

    private void releaseAll() {
        long now = System.currentTimeMillis();
        if (now - resetArmedAt > 5000) {
            resetArmedAt = now;
            info("Nochmal klicken (binnen 5 s), um alle %d Proxy-Zuordnungen zu lösen.", ProxyConnect.store().assignedCount());
            return;
        }
        resetArmedAt = 0;
        try {
            int n = ProxyConnect.store().releaseAll();
            info("%d Zuordnung(en) gelöst – neue Accounts bekommen die Proxys beim nächsten Verbinden.", n);
        } catch (IOException e) {
            error("Zuordnung nicht speicherbar: %s", e.getMessage());
        }
    }

    private void releaseMine() {
        var session = MinecraftClient.getInstance().getSession();
        if (ProxyConnect.store().isDirect(ProxyConnect.account(session))) {
            info("%s verbindet ohne Proxy – Linksklick schaltet den Proxy wieder an.", session.getUsername());
            return;
        }
        try {
            ProxyConnect.store().release(ProxyConnect.account(session));
            info("Zuordnung gelöst – beim nächsten Verbinden bekommt %s den nächsten freien Proxy.", session.getUsername());
        } catch (IOException e) {
            error("Zuordnung nicht speicherbar: %s", e.getMessage());
        }
    }
}

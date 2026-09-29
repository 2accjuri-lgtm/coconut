package coconut.modules.player;

import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import coconut.util.misc.text.TextStyleSettings;
import coconut.util.render.color.SettingColor;
import net.minecraft.text.CharacterVisitor;
import net.minecraft.text.Style;
import net.minecraft.util.Formatting;

/**
 * Zeigt statt echter Namen selbst gewaehlte - nur bei dir, der Server merkt nichts.
 *
 * <p>Ersetzt wird ueberall, wo Minecraft Text zeichnet: Chat, Tabliste, Scoreboard,
 * Namensschilder und Menues. Der Haken sitzt dort, wo jeder Text in Zeichen zerlegt wird
 * ({@code TextVisitFactoryMixin}); Breiten und Zeilenumbrueche passen dadurch auch.
 * Eingabefelder laufen dort nicht durch - was man tippt, bleibt, wie es ist, und Befehle
 * wie {@code /msg} gehen an den echten Namen.
 *
 * <p>Farbcodes mit {@code &} sind erlaubt ({@code &cBob} wird rot). Ersetzt werden nur
 * ganze Namen: "Max" wird in "Maximal" nicht angefasst.
 */
public class NameProtect extends Module {
    private static final String NAME_CHAR = "[A-Za-z0-9_]";

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> name = sgGeneral.add(new StringSetting.Builder()
        .name("name")
        .description("Dein angezeigter Name. Farben mit & gehen, zum Beispiel &bCoconut.")
        .defaultValue("Coconut")
        .build());

    private final Setting<Boolean> showOwn = sgGeneral.add(new BoolSetting.Builder()
        .name("show-own-name")
        .description("Den eigenen Namen in der dritten Person ueber dir anzeigen.")
        .defaultValue(true)
        .build());

    private final Setting<String> others = sgGeneral.add(new StringSetting.Builder()
        .name("others")
        .description("Andere Spieler umbenennen: Echt=Neu, mehrere mit Komma. Zum Beispiel: Notch=Bob, jeb_=&aAlice")
        .defaultValue("")
        .build());

    // ------------------------------------------------------------------ Clan

    private final SettingGroup sgClan = settings.createGroup("Clan");

    private final Setting<String> clanReal = sgClan.add(new StringSetting.Builder()
        .name("clan-real")
        .description("Wie dein Clan wirklich heisst - so, wie er im Spiel steht (Chat, Tabliste, Namensschilder). Leer = Clan bleibt, wie er ist.")
        .defaultValue("")
        .build());

    private final Setting<String> clanName = sgClan.add(new StringSetting.Builder()
        .name("clan")
        .description("Wie er stattdessen heissen soll. Leer = der echte Name, nur im eingestellten Aussehen.")
        .defaultValue("")
        .build());

    private final TextStyleSettings clanStyle = new TextStyleSettings(sgClan, "clan", "des Clans",
        new SettingColor(255, 170, 0), new SettingColor(255, 85, 85));

    /**
     * Rahmen um den ersetzten Clan im Text. Beides sind Nicht-Zeichen - die kommen in echtem
     * Text nie vor, auch nicht in den Symbol-Schriften der Server. Gezeichnet werden sie nie:
     * {@link #wrap} faerbt die Zeichen dazwischen und laesst die Rahmen weg.
     */
    public static final char CLAN_START = '﷐';
    public static final char CLAN_END = '﷑';

    /** Sichtbare Zeichen des Clans, fuer den Farbverlauf. */
    private volatile int clanLength;

    private record Rule(String from, Pattern pattern, String to) {}

    /** Die fertigen Regeln - wird nur neu gebaut, wenn sich eine Einstellung aendert. */
    private volatile List<Rule> rules = List.of();
    private volatile String builtFrom = null;

    public NameProtect() {
        super(Categories.Player, "name-protect", "Zeigt deinen und andere Namen so, wie du willst - nur bei dir.", "name", "nick");
    }

    @Override
    public void onActivate() {
        refreshChat();
    }

    @Override
    public void onDeactivate() {
        refreshChat();
    }

    /**
     * Der Chat zerlegt jede Nachricht beim Eintreffen einmal in fertige Zeilen, die Coconut-GUI
     * haelt fertige Text-Objekte vor. Ohne neues Zerlegen stuenden dort noch die alten Namen.
     */
    private void refreshChat() {
        mc.execute(() -> {
            if (mc.inGameHud != null) mc.inGameHud.getChatHud().reset();
            coconut.gui.Theme.clearTextCache();
        });
    }

    /** Alle Namen im Text ersetzen. Wird fuer jeden gezeichneten Text aufgerufen - also schnell. */
    public String replace(String text) {
        if (text == null || text.isEmpty() || mc.getSession() == null) return text;

        List<Rule> current = rules();
        for (Rule rule : current) {
            if (text.contains(rule.from())) text = rule.pattern().matcher(text).replaceAll(rule.to());
        }
        return text;
    }

    /**
     * Fuer Stellen, die nicht ueber den Minecraft-Text laufen (eigene Schrift, zum Beispiel
     * bei den Nametags): ersetzt, aber ohne Farbcodes - die kann dort niemand lesen.
     */
    public String replacePlain(String text) {
        if (!isActive()) return text;
        String replaced = replace(text);
        return replaced == null ? null : Formatting.strip(replaced).replace(String.valueOf(CLAN_START), "").replace(String.valueOf(CLAN_END), "");
    }

    /** Wird der Clan gestaltet? Dann braucht das Zerlegen in Zeichen den Wrapper aus {@link #wrap}. */
    public boolean stylesClan() {
        return isActive() && !clanReal.get().isBlank() && clanStyle.styled();
    }

    /**
     * Gibt den Zeichen zwischen den Clan-Rahmen ihr Aussehen - fett, Farbe, Verlauf,
     * abwechselnd - und laesst die Rahmen selbst weg. Laeuft beim Zeichnen und beim
     * Vermessen, darum stimmen auch die Breiten (fett ist breiter).
     */
    public CharacterVisitor wrap(CharacterVisitor visitor) {
        int length = clanLength;

        return new CharacterVisitor() {
            private int pos = -1;

            @Override
            public boolean accept(int index, Style style, int codePoint) {
                if (codePoint == CLAN_START) {
                    pos = 0;
                    return true;
                }
                if (codePoint == CLAN_END) {
                    pos = -1;
                    return true;
                }
                if (pos >= 0) return visitor.accept(index, clanStyle.style(style, pos++, length), codePoint);
                return visitor.accept(index, style, codePoint);
            }
        };
    }

    /** Soll ueber einem selbst in der dritten Person der Name stehen? */
    public boolean showOwnName() {
        return isActive() && showOwn.get();
    }

    private List<Rule> rules() {
        String own = mc.getSession().getUsername();
        // Auch das Aussehen des Clans gehoert dazu: der Chat hat seine Zeilen fertig gefaerbt gespeichert
        String key = own + '\n' + name.get() + '\n' + others.get() + '\n' + clanReal.get() + '\n' + clanName.get()
            + '\n' + clanStyle.signature();
        if (key.equals(builtFrom)) return rules;

        List<Rule> built = new ArrayList<>();
        // Die anderen zuerst: heisst jemand wie dein neuer Name, soll der nicht gleich weiter ersetzt werden
        for (String pair : others.get().split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;

            String from = pair.substring(0, eq).trim();
            String to = pair.substring(eq + 1).trim();
            if (!from.isEmpty() && !to.isEmpty() && !from.equals(own)) built.add(rule(from, to));
        }

        // Der Clan: umbenannt und/oder gestaltet. Nur mit Aussehen bekommt er die Rahmen
        String realClan = clanReal.get().trim();
        if (!realClan.isEmpty()) {
            String shown = clanName.get().isBlank() ? realClan : clanName.get().trim();
            clanLength = shown.codePointCount(0, shown.length());

            String to = clanStyle.styled() ? CLAN_START + shown + CLAN_END : shown;
            if (!to.equals(realClan)) built.add(new Rule(realClan, boundedPattern(realClan), Matcher.quoteReplacement(to)));
        }

        if (!name.get().isBlank()) built.add(rule(own, name.get().trim()));

        boolean changed = builtFrom != null;
        rules = List.copyOf(built);
        builtFrom = key;
        if (changed) refreshChat();
        return rules;
    }

    private static Rule rule(String from, String to) {
        return new Rule(from, boundedPattern(from), Matcher.quoteReplacement(colorize(to)));
    }

    /** Nicht mitten in einem laengeren Namen - ein Farbcode direkt davor (§a) zaehlt aber nicht als Buchstabe. */
    private static Pattern boundedPattern(String from) {
        return Pattern.compile("(?<!(?<!§)" + NAME_CHAR + ")" + Pattern.quote(from) + "(?!" + NAME_CHAR + ")");
    }

    /** {@code &c} wird zum Farbcode; hinter einem gefaerbten Namen geht die alte Farbe weiter. */
    private static String colorize(String text) {
        String colored = text.replaceAll("&([0-9a-fk-orA-FK-OR])", "§$1");
        return colored.equals(text) ? text : colored + "§r";
    }
}

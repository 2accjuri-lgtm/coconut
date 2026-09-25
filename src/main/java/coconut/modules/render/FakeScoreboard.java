package coconut.modules.render;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render2DEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.misc.text.TextStyleSettings;
import coconut.util.render.color.SettingColor;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.network.packet.s2c.play.ScoreboardDisplayS2CPacket;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardDisplaySlot;
import net.minecraft.scoreboard.ScoreboardEntry;
import net.minecraft.scoreboard.ScoreboardObjective;
import net.minecraft.scoreboard.Team;
import net.minecraft.scoreboard.number.StyledNumberFormat;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.joml.Matrix3x2fStack;

/**
 * Eigenes Scoreboard: eine pixelgenaue Vorlage des echten Server-Scoreboards (Logo, Rahmen,
 * Icons und Labels sind Teil des Bildes), in die nur die Werte hineingeschrieben werden.
 *
 * <p>Einstellbar sind darum genau die Werte - Geld, Gems, Stars, Kills, Tode, Clan, Ping,
 * Keyall, Spielzeit und die Zahl im Footer - plus Lage und Groesse. Farben und Positionen
 * der Werte kommen aus der Vorlage.
 *
 * <p>In den Werten werden Platzhalter live ersetzt: {@code {ping}}, {@code {playtime}},
 * {@code {keyall}}, {@code {players}}, {@code {name}}, {@code {fps}}.
 */
public class FakeScoreboard extends Module {
    private static final Identifier TEMPLATE = Identifier.of("coconut", "textures/gui/scoreboard/scoreboard_template.png");

    private static final int TEMPLATE_W = 242, TEMPLATE_H = 310, TEMPLATE_DRAW_W = 121, TEMPLATE_DRAW_H = 155;
    private static final int PANEL_W = 108;
    // Die Deko unten links uebermalt 8x9 Pixel des Seitenrahmens. Der Patch nimmt
    // dieselbe ununterbrochene Rahmenstelle direkt darueber als Texturquelle.
    private static final int LEFT_FRAME_PATCH_X = 17, LEFT_FRAME_PATCH_WIDTH = 8, LEFT_FRAME_PATCH_HEIGHT = 9;
    private static final int LEFT_FRAME_PATCH_SOURCE_Y = 280, LEFT_FRAME_PATCH_TARGET_Y = 289;

    // Wo die Werte in der Vorlage stehen (Pixel der Vorlage, gezeichnet wird mit halber Groesse)
    private static final int[] VALUE_X = {98, 104, 111, 96, 104, 98, 96, 114, 134};
    private static final int[] VALUE_Y = {87, 103, 119, 136, 153, 169, 186, 203, 220};
    private static final int FOOTER_X = 32, FOOTER_Y = 266;

    // Farben der Werte, wie in der Vorlage
    private static final int[] VALUE_COLOR = {
        0xFF55FF55, 0xFFAA00AA, 0xFFFFFF55, 0xFFFFAA00, 0xFFFF5555, 0xFFFFFFAA, 0xFFFF55FF, 0xFF55FFFF, 0xFF00AA00,
    };
    private static final int FOOTER_COLOR = 0xFF55FF55;

    public enum Side { Rechts, Links }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // ------------------------------------------------------------------ Werte

    private final Setting<String> money = value("geld", "Kontostand hinter Geld.", "350");
    private final Setting<String> gems = value("gems", "Wert hinter Gems.", "0");
    private final Setting<String> stars = value("stars", "Wert hinter Stars.", "0");
    private final Setting<String> kills = value("kills", "Wert hinter Kills.", "0");
    private final Setting<String> deaths = value("tode", "Wert hinter Tode.", "3");
    private final Setting<String> clan = value("clan", "Wert hinter Clan.", "???");

    /** Aussehen des Clans - fett, Farbe, Farbverlauf, abwechselnd; dieselben Bausteine wie in Name Protect. */
    private final TextStyleSettings clanStyle = new TextStyleSettings(sgGeneral, "clan", "des Clans",
        new SettingColor(255, 255, 170), new SettingColor(255, 170, 0));

    private final Setting<String> ping = value("ping", "Wert hinter Ping. Hat das echte Scoreboard eine Ping-Zeile, wird deren Wert genommen - dieser nur, solange keine da ist.", "27ms");
    private final Setting<String> keyall = value("keyall", "Wert hinter Keyall. Hat das echte Scoreboard eine Keyall-Zeile, wird deren Wert genommen - dieser nur, solange keine da ist.", "52m 31s");
    private final Setting<String> playtime = value("spielzeit", "Wert hinter Spielzeit - {playtime} zaehlt live hoch.", "3h 3m");

    /** In der Reihenfolge der Zeilen der Vorlage. */
    private final Setting<String>[] values = array(money, gems, stars, kills, deaths, clan, ping, keyall, playtime);

    private final Setting<String> footer = sgGeneral.add(new StringSetting.Builder()
        .name("footer-bottom")
        .description("Die Zahl unter HUGOSMP.NET. Leer = aus.")
        .defaultValue("3992/8000")
        .build());

    // ------------------------------------------------------------------ Position

    private final SettingGroup sgPosition = settings.createGroup("Position", false);

    private final Setting<Boolean> hideVanilla = sgPosition.add(new BoolSetting.Builder()
        .name("hide-server-scoreboard")
        .description("Das Scoreboard des Servers ausblenden, solange dieses an ist.")
        .defaultValue(true)
        .build());

    private final Setting<Side> side = sgPosition.add(new EnumSetting.Builder<Side>()
        .name("side")
        .description("Rechts oder links am Bildschirmrand, senkrecht mittig - wie das echte Scoreboard.")
        .defaultValue(Side.Rechts)
        .build());

    private final Setting<Double> scale = sgPosition.add(new DoubleSetting.Builder()
        .name("scale")
        .description("Groesse des ganzen Scoreboards.")
        .defaultValue(1.0)
        .min(0.3)
        .max(3.0)
        .sliderRange(0.5, 2.0)
        .build());

    private final Setting<Integer> offsetX = sgPosition.add(new IntSetting.Builder()
        .name("offset-x")
        .description("Abstand zum Bildschirmrand.")
        .defaultValue(2)
        .min(-100)
        .max(400)
        .sliderRange(0, 100)
        .build());

    private final Setting<Integer> offsetY = sgPosition.add(new IntSetting.Builder()
        .name("offset-y")
        .description("Verschiebung nach oben (minus) oder unten (plus).")
        .defaultValue(0)
        .min(-300)
        .max(300)
        .sliderRange(-150, 150)
        .build());

    private final Setting<Boolean> shadow = sgPosition.add(new BoolSetting.Builder()
        .name("text-shadow")
        .description("Schatten unter den Werten.")
        .defaultValue(true)
        .build());

    // ------------------------------------------------------------------ Platzhalter

    private final SettingGroup sgLive = settings.createGroup("Platzhalter", false);

    private final Setting<Integer> keyallInterval = sgLive.add(new IntSetting.Builder()
        .name("keyall-interval")
        .description("Abstand zwischen zwei Keyalls in Minuten ({keyall}).")
        .defaultValue(60)
        .min(1)
        .max(1440)
        .sliderRange(5, 180)
        .build());

    private final Setting<String> keyallStart = sgLive.add(new StringSetting.Builder()
        .name("keyall-start")
        .description("Wo der Keyall-Countdown beim Betreten startet, z.B. 36m 35s. Leer = volles Intervall.")
        .defaultValue("52m 31s")
        .build());

    private final Setting<String> playtimeStart = sgLive.add(new StringSetting.Builder()
        .name("playtime-start")
        .description("Spielzeit, die beim Betreten schon da ist ({playtime}), z.B. 5h 9m.")
        .defaultValue("3h 3m")
        .build());

    private ClientWorld lastWorld;
    private long joinMillis = System.currentTimeMillis();

    // Zeilen des echten Scoreboards: Label, dahinter der Wert (Doppelpunkt, Pfeil o.ae. erlaubt)
    private static final Pattern SERVER_KEYALL = Pattern.compile("(?i)key\\s*-?\\s*all\\s*[:»>|\\-]*\\s*(.*)");
    private static final Pattern SERVER_PING = Pattern.compile("(?i)\\bping\\s*[:»>|\\-]*\\s*(.*)");

    /**
     * Die Sidebar-Objectives des Servers, die gerade ausgeblendet sind: Platz -> Name. Sie
     * bleiben im Scoreboard und werden vom Server weiter aktualisiert - nur angezeigt werden
     * sie nirgends, auch nicht von Mods mit eigenem Scoreboard-HUD.
     */
    private final Map<ScoreboardDisplaySlot, String> hidden = new ConcurrentHashMap<>();

    /** Was das echte Scoreboard gerade bei Keyall und Ping zeigt; {@code null}, solange es keine solche Zeile gibt. */
    private volatile String serverKeyall;
    private volatile String serverPing;


    public FakeScoreboard() {
        super(Categories.Render, "fake-scoreboard", "Eigenes Scoreboard - nur die Werte sind einstellbar.",
            "coconut-scoreboard", "scoreboard");
    }

    private Setting<String> value(String name, String description, String defaultValue) {
        return sgGeneral.add(new StringSetting.Builder()
            .name(name)
            .description(description + " Platzhalter: {ping} {playtime} {keyall} {players} {name} {fps}.")
            .defaultValue(defaultValue)
            .build());
    }

    @SafeVarargs
    private static Setting<String>[] array(Setting<String>... settings) {
        return settings;
    }

    /** Fuer den InGameHudMixin: das Server-Scoreboard gerade ausblenden? */
    public static boolean hidesServerScoreboard() {
        FakeScoreboard module = Modules.get(FakeScoreboard.class);
        return module != null && module.isActive() && module.hideVanilla.get();
    }

    @Override
    public void onActivate() {
        joinMillis = System.currentTimeMillis();
    }

    @Override
    public void onDeactivate() {
        restoreServerScoreboard();
        serverKeyall = null;
        serverPing = null;
    }

    // ------------------------------------------------------------------ Echtes Scoreboard

    /**
     * Stellt der Server ein Scoreboard in die Sidebar, kommt es gar nicht erst dort an - sonst
     * flackerte es fuer einen Tick auf. Gemerkt wird nur sein Name, zum Auslesen und fuer spaeter.
     */
    @EventHandler
    private void onPacket(PacketEvent.Receive event) {
        // Neue Verbindung oder Serverwechsel: was vorher ausgeblendet war, gibt es dort nicht. Das
        // Join-Paket kommt vor den Scoreboard-Paketen des neuen Servers - hier ist der richtige Moment.
        if (event.packet instanceof GameJoinS2CPacket) {
            hidden.clear();
            return;
        }

        if (!hideVanilla.get() || !(event.packet instanceof ScoreboardDisplayS2CPacket packet)) return;
        if (!isSidebar(packet.getSlot())) return;

        if (packet.getName().isEmpty()) hidden.remove(packet.getSlot());
        else hidden.put(packet.getSlot(), packet.getName());
        event.cancel();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        Scoreboard scoreboard = mc.world.getScoreboard();

        if (hideVanilla.get()) {
            // Was schon in der Sidebar steht (beim Einschalten, oder falls doch etwas durchkam), kommt raus
            for (ScoreboardDisplaySlot slot : ScoreboardDisplaySlot.values()) {
                if (!isSidebar(slot)) continue;

                ScoreboardObjective shown = scoreboard.getObjectiveForSlot(slot);
                if (shown == null) continue;

                hidden.put(slot, shown.getName());
                scoreboard.setObjectiveSlot(slot, null);
            }
        } else if (!hidden.isEmpty()) {
            restoreServerScoreboard();
        }

        readServerValues(scoreboard, serverObjective(scoreboard));
    }

    /** Das Scoreboard, das der Server gerade zeigen will - wie Vanilla: erst das der Teamfarbe, dann die Sidebar. */
    private ScoreboardObjective serverObjective(Scoreboard scoreboard) {
        ScoreboardDisplaySlot teamSlot = null;
        Team team = scoreboard.getScoreHolderTeam(mc.player.getNameForScoreboard());
        if (team != null && team.getColor() != null) teamSlot = ScoreboardDisplaySlot.fromFormatting(team.getColor());

        for (ScoreboardDisplaySlot slot : new ScoreboardDisplaySlot[] {teamSlot, ScoreboardDisplaySlot.SIDEBAR}) {
            if (slot == null) continue;

            String name = hidden.get(slot);
            ScoreboardObjective objective = name != null ? scoreboard.getNullableObjective(name) : scoreboard.getObjectiveForSlot(slot);
            if (objective != null) return objective;
        }
        return null;
    }

    /** Keyall und Ping aus den Zeilen des echten Scoreboards lesen. */
    private void readServerValues(Scoreboard scoreboard, ScoreboardObjective objective) {
        String keyallValue = null;
        String pingValue = null;

        if (objective != null) {
            for (ScoreboardEntry entry : scoreboard.getScoreboardEntries(objective)) {
                if (entry.hidden()) continue;

                Team team = scoreboard.getScoreHolderTeam(entry.owner());
                String line = clean(Team.decorateName(team, entry.name()).getString());
                // Manche Server schreiben den Wert in die rechte Spalte statt hinter das Label
                String right = clean(entry.formatted(objective.getNumberFormatOr(StyledNumberFormat.RED)).getString());

                if (keyallValue == null) keyallValue = valueAfter(SERVER_KEYALL, line, right);
                if (pingValue == null) pingValue = valueAfter(SERVER_PING, line, right);
            }
        }

        serverKeyall = keyallValue;
        serverPing = pingValue;
    }

    private static String valueAfter(Pattern label, String line, String right) {
        Matcher m = label.matcher(line);
        if (!m.find()) return null;

        String value = m.group(1).trim();
        if (value.isEmpty()) value = right;
        return value.isEmpty() ? null : value;
    }

    /** Farbcodes und Symbol-Zeichen (eigene Schriftarten der Server) raus, Leerraum zusammenfassen. */
    private static String clean(String text) {
        return text.replaceAll("§.", "")
            .replaceAll("[\\uE000-\\uF8FF\\p{So}\\p{Cntrl}]", " ")
            .replaceAll("\\s+", " ")
            .trim();
    }

    /** Die Sidebar und die Sidebars der Teamfarben - nicht Tabliste und Namensschild. */
    private static boolean isSidebar(ScoreboardDisplaySlot slot) {
        return slot != ScoreboardDisplaySlot.LIST && slot != ScoreboardDisplaySlot.BELOW_NAME;
    }

    /** Das echte Scoreboard wieder an seinen Platz. */
    private void restoreServerScoreboard() {
        if (mc.world != null) {
            Scoreboard scoreboard = mc.world.getScoreboard();
            hidden.forEach((slot, name) -> {
                ScoreboardObjective objective = scoreboard.getNullableObjective(name);
                if (objective != null) scoreboard.setObjectiveSlot(slot, objective);
            });
        }
        hidden.clear();
    }

    // ------------------------------------------------------------------ Zeichnen

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (mc.player == null || mc.world == null || mc.options.hudHidden) return;

        // Welt- oder Serverwechsel: die Uhren fangen neu an
        if (mc.world != lastWorld) {
            lastWorld = mc.world;
            joinMillis = System.currentTimeMillis();
        }

        draw(event.drawContext);
    }

    private void draw(DrawContext ctx) {
        TextRenderer tr = mc.textRenderer;
        double s = scale.get();

        int screenW = (int) (mc.getWindow().getScaledWidth() / s);
        int screenH = (int) (mc.getWindow().getScaledHeight() / s);
        int px = side.get() == Side.Links ? 6 + offsetX.get() : screenW - PANEL_W - 6 - offsetX.get();
        int top = (screenH - TEMPLATE_DRAW_H) / 2 + offsetY.get();
        int imageX = px - 5;

        Matrix3x2fStack matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.scale((float) s, (float) s);

        // Die Vorlage stammt pixelgenau aus dem echten Scoreboard; ausserhalb ist sie durchsichtig
        ctx.drawTexture(RenderPipelines.GUI_TEXTURED, TEMPLATE, imageX, top, 0, 0,
            TEMPLATE_DRAW_W, TEMPLATE_DRAW_H, TEMPLATE_W, TEMPLATE_H, TEMPLATE_W, TEMPLATE_H);
        drawLeftFramePatch(ctx, imageX, top);

        // Die Ausgangszahlen sind aus dem Bild entfernt - die Werte kommen an genau dieselbe Stelle
        for (int i = 0; i < values.length; i++) {
            String value = valueOf(values[i]);
            float x = imageX + VALUE_X[i] / 2.0F, y = top + VALUE_Y[i] / 2.0F;

            if (values[i] == clan && clanStyle.styled() && !value.isEmpty()) text(ctx, tr, clanStyle.build(value), x, y, VALUE_COLOR[i]);
            else text(ctx, tr, value, x, y, VALUE_COLOR[i]);
        }

        // HUGOSMP.NET ist Teil des Bildes; die Zahl darunter ist einstellbar
        text(ctx, tr, placeholders(footer.get()), imageX + FOOTER_X / 2.0F, top + FOOTER_Y / 2.0F, FOOTER_COLOR);

        matrices.popMatrix();
    }

    /** Zeichnet den vom unteren linken Gras ueberdeckten Teil des Seitenrahmens wieder frei. */
    private void drawLeftFramePatch(DrawContext ctx, int imageX, int top) {
        Matrix3x2fStack matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.translate(imageX + LEFT_FRAME_PATCH_X / 2.0F, top + LEFT_FRAME_PATCH_TARGET_Y / 2.0F);
        matrices.scale(0.5F, 0.5F);
        ctx.drawTexture(RenderPipelines.GUI_TEXTURED, TEMPLATE, 0, 0,
            LEFT_FRAME_PATCH_X, LEFT_FRAME_PATCH_SOURCE_Y,
            LEFT_FRAME_PATCH_WIDTH, LEFT_FRAME_PATCH_HEIGHT,
            LEFT_FRAME_PATCH_WIDTH, LEFT_FRAME_PATCH_HEIGHT,
            TEMPLATE_W, TEMPLATE_H);
        matrices.popMatrix();
    }

    /** Keyall und Ping kommen vom echten Scoreboard, solange es sie zeigt; sonst gilt, was eingetragen ist. */
    private String valueOf(Setting<String> setting) {
        String fromServer = setting == keyall ? serverKeyall : setting == ping ? serverPing : null;
        return fromServer != null ? fromServer : placeholders(setting.get());
    }

    private void text(DrawContext ctx, TextRenderer tr, String text, float x, float y, int color) {
        if (text.isEmpty()) return;

        Matrix3x2fStack matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.translate(x, y);
        ctx.drawText(tr, text, 0, 0, color, shadow.get());
        matrices.popMatrix();
    }

    /** Wie oben, fuer fertig gestalteten Text - jedes Zeichen bringt seine Farbe mit. */
    private void text(DrawContext ctx, TextRenderer tr, Text text, float x, float y, int color) {
        Matrix3x2fStack matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.translate(x, y);
        ctx.drawText(tr, text, 0, 0, color, shadow.get());
        matrices.popMatrix();
    }

    // ------------------------------------------------------------------ Platzhalter

    private String placeholders(String text) {
        if (text == null) return "";
        if (text.indexOf('{') < 0) return text;

        long elapsed = (System.currentTimeMillis() - joinMillis) / 1000L;

        if (text.contains("{ping}")) {
            int latency = 0;
            if (mc.getNetworkHandler() != null) {
                PlayerListEntry entry = mc.getNetworkHandler().getPlayerListEntry(mc.player.getUuid());
                if (entry != null) latency = entry.getLatency();
            }
            text = text.replace("{ping}", Integer.toString(latency));
        }
        if (text.contains("{players}")) {
            int count = mc.getNetworkHandler() != null ? mc.getNetworkHandler().getPlayerList().size() : 1;
            text = text.replace("{players}", Integer.toString(count));
        }
        if (text.contains("{name}")) text = text.replace("{name}", mc.player.getName().getString());
        if (text.contains("{fps}")) text = text.replace("{fps}", Integer.toString(mc.getCurrentFps()));

        if (text.contains("{keyall}")) {
            long interval = keyallInterval.get() * 60L;
            long start = seconds(keyallStart.get());
            long left = start > 0 ? Math.floorMod(start - elapsed, interval) : interval - elapsed % interval;
            text = text.replace("{keyall}", left >= 3600
                ? (left / 3600) + "h " + (left % 3600 / 60) + "m"
                : (left / 60) + "m " + (left % 60) + "s");
        }
        if (text.contains("{playtime}")) {
            long t = seconds(playtimeStart.get()) + elapsed;
            text = text.replace("{playtime}", (t / 3600) + "h " + (t % 3600 / 60) + "m");
        }

        return text;
    }

    private static final Pattern DURATION = Pattern.compile("(\\d+)\\s*([hms])");

    /** "5h 9m", "36m 35s", "90s" in Sekunden; eine blosse Zahl gilt als Minuten. */
    static long seconds(String text) {
        if (text == null || text.isBlank()) return 0;

        String trimmed = text.trim().toLowerCase(Locale.ROOT);
        if (trimmed.matches("\\d+")) return Long.parseLong(trimmed) * 60;

        long total = 0;
        Matcher m = DURATION.matcher(trimmed);
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            total += switch (m.group(2)) {
                case "h" -> n * 3600;
                case "m" -> n * 60;
                default -> n;
            };
        }
        return total;
    }
}

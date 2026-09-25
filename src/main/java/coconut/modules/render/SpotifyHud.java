package coconut.modules.render;

import coconut.event.EventHandler;
import coconut.event.events.render.Render2DEvent;
import coconut.gui.Theme;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.misc.CoverArt;
import coconut.util.misc.MediaSession;
import coconut.util.render.color.SettingColor;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;
import org.joml.Matrix3x2fStack;

/**
 * Zeigt den laufenden Titel als Karte im Stil der GUI.
 *
 * <p>Aufbau wie in einem Player: links das Albumbild, rechts Titel und Kuenstler, darunter
 * die Steuerungszeichen und ueber die ganze Breite der Fortschrittsbalken mit den Zeiten.
 *
 * <p>Die Zeichen sind Anzeige, keine Knoepfe - ein HUD bekommt keine Klicks. Sie zeigen,
 * was laeuft: Pause statt Abspielen, Zufall und Wiederholung leuchten im Akzent, wenn sie
 * an sind.
 *
 * <p>Woher die Daten kommen, steht in {@link MediaSession} und {@link CoverArt}.
 */
public class SpotifyHud extends Module {
    private enum Corner { Oben_links, Oben_rechts, Unten_links, Unten_rechts }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgColors = settings.createGroup("Farben", false);
    private final SettingGroup sgLayout = settings.createGroup("Erweitert", false);

    private final Setting<Corner> corner = sgGeneral.add(new EnumSetting.Builder<Corner>()
        .name("corner")
        .description("In welcher Ecke die Karte sitzt.")
        .defaultValue(Corner.Oben_links)
        .build());

    private final Setting<Integer> width = sgLayout.add(new IntSetting.Builder()
        .name("width")
        .description("Breite der Karte.")
        .defaultValue(200)
        .min(120)
        .max(400)
        .sliderRange(140, 280)
        .build());

    private final Setting<Boolean> hideWhenPaused = sgGeneral.add(new BoolSetting.Builder()
        .name("hide-when-paused")
        .description("Nichts zeigen, solange nichts laeuft.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> cover = sgGeneral.add(new BoolSetting.Builder()
        .name("cover")
        .description("Albumbild aus dem Netz holen - dafuer gehen Kuenstler und Titel an die Suche von iTunes.")
        .defaultValue(true)
        .build());

    private final Setting<String> app = sgLayout.add(new StringSetting.Builder()
        .name("app")
        .description("Auf welchen Player gehoert wird. Leer nimmt den, der gerade spielt.")
        .defaultValue("Spotify")
        .build());

    private final Setting<Boolean> guiColors = sgColors.add(new BoolSetting.Builder()
        .name("gui-colors")
        .description("Die Farben der GUI benutzen.")
        .defaultValue(true)
        .build());

    private final Setting<SettingColor> backgroundColor = sgColors.add(new ColorSetting.Builder()
        .name("background-color")
        .description("Farbe der Flaeche.")
        .defaultValue(new SettingColor(18, 20, 28, 190))
        .visible(() -> !guiColors.get())
        .build());

    private final Setting<SettingColor> borderColor = sgColors.add(new ColorSetting.Builder()
        .name("border-color")
        .description("Farbe des Rahmens.")
        .defaultValue(new SettingColor(255, 255, 255, 46))
        .visible(() -> !guiColors.get())
        .build());

    private final Setting<SettingColor> accentColor = sgColors.add(new ColorSetting.Builder()
        .name("accent-color")
        .description("Farbe des Balkens und der aktiven Zeichen.")
        .defaultValue(new SettingColor(30, 215, 96, 255))
        .visible(() -> !guiColors.get())
        .build());

    private final Setting<SettingColor> titleColor = sgColors.add(new ColorSetting.Builder()
        .name("title-color")
        .description("Farbe des Titels.")
        .defaultValue(new SettingColor(233, 234, 240, 255))
        .visible(() -> !guiColors.get())
        .build());

    private final Setting<SettingColor> artistColor = sgColors.add(new ColorSetting.Builder()
        .name("artist-color")
        .description("Farbe von Kuenstler und Zeiten.")
        .defaultValue(new SettingColor(154, 160, 173, 255))
        .visible(() -> !guiColors.get())
        .build());

    private final Setting<Double> scale = sgLayout.add(new DoubleSetting.Builder()
        .name("scale")
        .description("Groesse der Karte.")
        .defaultValue(1.0)
        .min(0.5)
        .max(3.0)
        .sliderRange(0.6, 2.0)
        .build());

    private final Setting<Integer> offsetX = sgLayout.add(new IntSetting.Builder()
        .name("offset-x")
        .description("Abstand zum Bildrand.")
        .defaultValue(8)
        .min(0)
        .sliderMax(200)
        .build());

    private final Setting<Integer> offsetY = sgLayout.add(new IntSetting.Builder()
        .name("offset-y")
        .description("Abstand zum Bildrand.")
        .defaultValue(8)
        .min(0)
        .sliderMax(200)
        .build());

    private final Setting<Boolean> showCover = sgLayout.add(new BoolSetting.Builder()
        .name("show-cover")
        .description("Das Albumbild zeigen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> showControls = sgLayout.add(new BoolSetting.Builder()
        .name("show-controls")
        .description("Die Steuerungszeichen zeigen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> showProgress = sgLayout.add(new BoolSetting.Builder()
        .name("show-progress")
        .description("Balken und Zeiten zeigen.")
        .defaultValue(true)
        .build());

    // ------------------------------------------------------------------ Masse in Karten-Einheiten

    private static final int PAD = 8;
    private static final int COVER = 46;
    private static final int GAP = 9;
    private static final int LINE = 11;
    private static final int BAR = 3;
    private static final int ICON = 9;

    private final MediaSession session = new MediaSession();
    private final CoverArt art = new CoverArt();

    private String startedWith;

    public SpotifyHud() {
        super(Categories.Player, "spotify-hud", "Zeigt den laufenden Titel als Karte im Stil der GUI.");
    }

    @Override
    public void onActivate() {
        startedWith = app.get();
        session.start(startedWith);
    }

    @Override
    public void onDeactivate() {
        session.stop();
        art.clear();
        startedWith = null;
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (mc.player == null || mc.options.hudHidden) return;

        // Auf eine geaenderte Player-Einstellung hin neu anklopfen
        if (!app.get().equals(startedWith)) {
            startedWith = app.get();
            session.start(startedWith);
            art.clear();
        }

        boolean playing = session.playing();
        if (!session.active() || (!playing && hideWhenPaused.get())) return;

        if (cover.get()) art.request(session.artist(), session.title());
        else art.clear();

        Theme.refresh();
        draw(event.drawContext, playing);
    }

    // ------------------------------------------------------------------ Zeichnen

    private void draw(DrawContext ctx, boolean playing) {
        int w = width.get();
        int h = height();
        double s = scale.get();

        int screenW = (int) (mc.getWindow().getScaledWidth() / s);
        int screenH = (int) (mc.getWindow().getScaledHeight() / s);

        int x = switch (corner.get()) {
            case Oben_links, Unten_links -> offsetX.get();
            case Oben_rechts, Unten_rechts -> screenW - w - offsetX.get();
        };
        int y = switch (corner.get()) {
            case Oben_links, Oben_rechts -> offsetY.get();
            case Unten_links, Unten_rechts -> screenH - h - offsetY.get();
        };

        Matrix3x2fStack matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.scale((float) s, (float) s);

        Theme.card(ctx, x, y, w, h, Theme.WINDOW_RADIUS, background(), border());

        int textX = x + PAD;
        int textW = w - PAD * 2;

        if (showCover.get()) {
            drawCover(ctx, x + PAD, y + PAD);
            textX += COVER + GAP;
            textW -= COVER + GAP;
        }

        Theme.text(ctx, Theme.trim(session.title(), textW), textX, y + PAD + 2, titleColour());
        Theme.text(ctx, Theme.trim(session.artist(), textW), textX, y + PAD + 2 + LINE, artistColour());

        if (showControls.get()) drawControls(ctx, textX, y + PAD + COVER - ICON - 2, textW, playing);
        if (showProgress.get()) drawProgress(ctx, x + PAD, y + PAD + COVER + 9, w - PAD * 2);

        matrices.popMatrix();
    }

    private int height() {
        int h = PAD * 2 + COVER;
        if (showProgress.get()) h += 9 + BAR + 6 + Theme.FONT_HEIGHT;

        return h;
    }

    /** Albumbild, sonst ein Platzhalter im Akzentton. */
    private void drawCover(DrawContext ctx, int x, int y) {
        Identifier texture = cover.get() ? art.texture() : null;

        if (texture != null) {
            ctx.drawTexture(RenderPipelines.GUI_TEXTURED, texture, x, y, 0, 0, COVER, COVER, COVER, COVER);
        } else {
            Theme.round(ctx, x, y, COVER, COVER, 4, Theme.fade(accentColour(), 0.22));
            note(ctx, x + COVER / 2 - 4, y + COVER / 2 - 7, titleColour());
        }

        Theme.roundOutline(ctx, x, y, COVER, COVER, 4, 1, border());
    }

    /** Kleine Note als Platzhalter, solange kein Bild da ist. */
    private void note(DrawContext ctx, int x, int y, int color) {
        Theme.rect(ctx, x + 4, y, 2, 9, color);
        Theme.circle(ctx, x + 2.5F, y + 9.5F, 2.5F, color);
    }

    private void drawControls(DrawContext ctx, int x, int y, int w, boolean playing) {
        int step = ICON + 9;
        int total = step * 4 + ICON;
        int cx = x + (w - total) / 2;
        int mid = y + ICON / 2;

        shuffle(ctx, cx, y, session.shuffle() ? accentColour() : artistColour());
        skip(ctx, cx + step, y, false, titleColour());

        if (playing) {
            Theme.rect(ctx, cx + step * 2 + 1, y, 2, ICON, titleColour());
            Theme.rect(ctx, cx + step * 2 + 6, y, 2, ICON, titleColour());
        } else {
            triangle(ctx, cx + step * 2 + 1, mid, ICON - 1, ICON, true, titleColour());
        }

        skip(ctx, cx + step * 3, y, true, titleColour());
        repeat(ctx, cx + step * 4, y, session.repeat() ? accentColour() : artistColour(), mid);
    }

    /** Zurueck und weiter: Dreieck mit Balken an der Seite. */
    private void skip(DrawContext ctx, int x, int y, boolean forward, int color) {
        int mid = y + ICON / 2;

        if (forward) {
            triangle(ctx, x, mid, ICON - 2, ICON, true, color);
            Theme.rect(ctx, x + ICON - 2, y, 2, ICON, color);
        } else {
            Theme.rect(ctx, x, y, 2, ICON, color);
            triangle(ctx, x + 2, mid, ICON - 2, ICON, false, color);
        }
    }

    /** Gekreuzte Pfeile. */
    private void shuffle(DrawContext ctx, int x, int y, int color) {
        Theme.line(ctx, x, y + 1, x + ICON - 3, y + ICON - 1, 1.6F, color);
        Theme.line(ctx, x, y + ICON - 1, x + ICON - 3, y + 1, 1.6F, color);
        triangle(ctx, x + ICON - 3, y + 2, 3, 5, true, color);
        triangle(ctx, x + ICON - 3, y + ICON - 2, 3, 5, true, color);
    }

    /** Ring mit Pfeilspitze. */
    private void repeat(DrawContext ctx, int x, int y, int color, int mid) {
        float r = ICON / 2f;
        Theme.ring(ctx, x + r, mid, r, 1.4F, color);
        triangle(ctx, x + ICON - 3, y + 2, 3, 5, true, color);
    }

    /** Gleichschenkliges Dreieck, Spitze rechts oder links - spaltenweise gefuellt. */
    private void triangle(DrawContext ctx, int x, int centerY, int w, int h, boolean right, int color) {
        for (int i = 0; i < w; i++) {
            double f = right ? 1.0 - (i + 0.5) / w : (i + 0.5) / w;
            int half = (int) Math.round(h / 2.0 * f);
            if (half > 0) Theme.rect(ctx, x + i, centerY - half, 1, half * 2, color);
        }
    }

    private void drawProgress(DrawContext ctx, int x, int y, int w) {
        int length = session.length();
        double position = session.position();
        double done = length > 0 ? Math.min(1.0, position / length) : 0.0;

        Theme.round(ctx, x, y, w, BAR, BAR / 2f, trackColour());
        Theme.roundOutline(ctx, x, y, w, BAR, BAR / 2f, 1, Theme.fade(border(), 0.7));
        if (done > 0) Theme.round(ctx, x, y, (int) Math.round(w * done), BAR, BAR / 2f, accentColour());
        Theme.circle(ctx, (float) (x + w * done), y + BAR / 2f, 3.5F, titleColour());

        int textY = y + BAR + 6;
        Theme.text(ctx, time(position), x, textY, artistColour());
        Theme.textRight(ctx, time(length), x + w, textY, artistColour());
    }

    private static String time(double seconds) {
        int total = (int) Math.max(0, seconds);
        return String.format("%02d:%02d", total / 60, total % 60);
    }

    // ------------------------------------------------------------------ Farben

    private int background() {
        return guiColors.get() ? Theme.WINDOW : backgroundColor.get().getPacked();
    }

    private int border() {
        return guiColors.get() ? Theme.BORDER : borderColor.get().getPacked();
    }

    private int accentColour() {
        return guiColors.get() ? Theme.ACCENT : accentColor.get().getPacked();
    }

    private int titleColour() {
        return guiColors.get() ? Theme.TEXT : titleColor.get().getPacked();
    }

    private int artistColour() {
        return guiColors.get() ? Theme.TEXT_DIM : artistColor.get().getPacked();
    }

    private int trackColour() {
        return guiColors.get() ? Theme.TRACK : Theme.fade(artistColor.get().getPacked(), 0.3);
    }

    @Override
    public String getInfoString() {
        if (session.error() != null) return session.error();

        return session.active() ? session.title() : null;
    }
}

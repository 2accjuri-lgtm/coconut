package coconut.gui;

import coconut.config.Config;
import coconut.util.render.color.SettingColor;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;

/**
 * Farben, Masse, Schrift und Grundformen der GUI - an einer Stelle.
 *
 * <p>Die Farben werden in {@link #refresh()} aus den GUI-Einstellungen der
 * {@link Config} berechnet (Akzent, Hintergrund, Transparenz) und nur neu
 * berechnet, wenn sich eine dieser Einstellungen geaendert hat. Bei hellem
 * Hintergrund drehen Text und Ueberlagerungen auf dunkel.
 *
 * <p>Das Design ({@link Config.GuiDesign}) greift ebenfalls hier: es verschiebt die Palette
 * (Deckkraft, Raender) und die Rundung aller Formen. Weil die ganze GUI ihre Farben und
 * Formen von hier holt, wechselt damit alles auf einmal - Liste, Einstellungen, Editoren.
 *
 * <p>Runde Formen werden in ganzen UI-Pixeln gezeichnet - ohne Matrix-Skalierung
 * pro Form. Das ist wichtig fuers Tempo: jeder Matrix-Wechsel bricht im
 * Render-System die Sammel-Batches auf, und Hunderte davon pro Frame kosten
 * spuerbar Bilder. Alle Koordinaten sind UI-Einheiten.
 */
public class Theme {
    // ------------------------------------------------------------------ Palette (aus refresh())

    public static int ACCENT = 0xFFA78BFA;
    public static int ACCENT_DARK = 0xFF6D5BB0;
    public static int ACCENT_SOFT = 0x40A78BFA;
    public static int TEXT_ACTIVE = ACCENT;

    public static int TEXT = 0xFFE9EAF0;
    public static int TEXT_DIM = 0xFF9AA0AD;
    public static int DANGER = 0xFFE06C75;

    public static int WINDOW = 0xB31E2028;
    public static int SURFACE = 0x14FFFFFF;
    public static int CARD = 0x0FFFFFFF;
    public static int CARD_HOVER = 0x1CFFFFFF;
    public static int BORDER = 0x2EFFFFFF;
    public static int BORDER_SOFT = 0x1AFFFFFF;
    public static int TRACK = 0x29FFFFFF;
    public static int TOOLTIP = 0xF0181A20;

    // Alte Namen - von den Editor-Screens noch benutzt
    public static int BACKGROUND = WINDOW;
    public static int HEADER = SURFACE;
    public static int OUTLINE = BORDER;
    public static int HOVER = CARD_HOVER;
    public static int SLIDER_BG = TRACK;

    public static boolean lightBackground;

    /** Das aktuelle Design - siehe {@link Config.GuiDesign}. */
    public static Config.GuiDesign design = Config.GuiDesign.Modern;

    /** Faktor fuer alle Rundungen: 0 = eckig, 1 = normal, mehr = runder. */
    private static float radiusScale = 1.0F;

    // ------------------------------------------------------------------ Masse (UI-Einheiten)

    public static final int PAD = 6;
    public static final int ROW_HEIGHT = 22;
    public static final int SETTING_HEIGHT = 20;
    public static final int RADIUS = 7;
    public static final int WINDOW_RADIUS = 12;
    public static final int FONT_HEIGHT = 8;

    private static final Identifier UI_FONT = Identifier.fromNamespaceAndPath("coconut", "ui");
    private static final Style CLEAN = Style.EMPTY.withFont(new FontDescription.Resource(UI_FONT));
    private static boolean cleanFont = false;

    /** Merkt sich, aus welchen Einstellungen die Palette zuletzt berechnet wurde. */
    private static long paletteKey = Long.MIN_VALUE;

    private Theme() {}

    // ------------------------------------------------------------------ Palette berechnen

    /** Rechnet die Palette nur neu, wenn sich eine der GUI-Einstellungen geaendert hat. */
    public static void refresh() {
        Config config = Config.get();
        SettingColor accentC = config.guiAccent.get();
        SettingColor bg = config.guiBackground.get();
        int trans = config.guiTransparency.get();
        boolean clean = config.guiFont.get() == Config.GuiFont.Clean;
        Config.GuiDesign style = config.guiDesign.get();

        long key = ((long) argb(accentC, 255)) * 31
            + (long) argb(bg, 255) * 131
            + trans * 977L
            + (clean ? 1 : 0)
            + style.ordinal() * 7_919_000L;
        if (key == paletteKey) return;
        paletteKey = key;

        int accent = argb(accentC, 255);
        double opacity = Math.max(0.08, Math.min(1.0, 1.0 - trans / 100.0));
        design = style;
        switch (style) {
            // Kantig: fast deckend, damit die klaren Kanten auch klar wirken
            case Kantig -> {
                opacity = Math.max(opacity, 0.9);
                radiusScale = 0.0F;
            }
            // Glas: deutlich durchsichtiger, weich gerundet
            case Glas -> {
                opacity = Math.max(0.08, opacity * 0.55);
                radiusScale = 1.6F;
            }
            default -> radiusScale = 1.0F;
        }
        lightBackground = luminance(bg.r, bg.g, bg.b) > 0.55;
        cleanFont = clean;

        ACCENT = accent;
        ACCENT_DARK = mix(accent, 0xFF000000, 0.35);
        ACCENT_SOFT = withAlpha(accent, 0x38);
        TEXT_ACTIVE = accent;

        int overlay = lightBackground ? 0x000000 : 0xFFFFFF;
        TEXT = lightBackground ? 0xFF1B1D22 : 0xFFE9EAF0;
        TEXT_DIM = lightBackground ? 0xFF5E6470 : 0xFF9AA0AD;

        // Liegt die Akzentfarbe nah am normalen Text - etwa ein helles Weiss -, saehen aktive
        // und inaktive Module gleich aus. Dann tritt der normale Text einen Schritt zurueck.
        if (colorDistance(accent, TEXT) < 60) TEXT = mix(TEXT, TEXT_DIM, 0.4);

        WINDOW = argb(bg, (int) Math.round(255 * opacity));
        SURFACE = overlay | alphaByte(0.06, opacity);
        CARD = overlay | alphaByte(0.055, opacity);
        CARD_HOVER = overlay | alphaByte(0.11, opacity);
        BORDER = overlay | alphaByte(0.18, Math.max(0.6, opacity));
        BORDER_SOFT = overlay | alphaByte(0.11, Math.max(0.6, opacity));
        TRACK = overlay | alphaByte(0.16, Math.max(0.6, opacity));
        TOOLTIP = withAlpha(mix(argb(bg, 255), 0xFF000000, lightBackground ? 0.0 : 0.25), 0xF2);

        if (style == Config.GuiDesign.Kantig) {
            // Kraeftige Linien statt weicher Flaechen
            SURFACE = mix(argb(bg, 255), 0xFF000000, lightBackground ? 0.06 : 0.3);
            CARD = overlay | alphaByte(0.035, 1.0);
            BORDER = overlay | alphaByte(0.3, 1.0);
            BORDER_SOFT = overlay | alphaByte(0.2, 1.0);
        } else if (style == Config.GuiDesign.Glas) {
            // Keine Raender, die Flaechen tragen die Form
            CARD = overlay | alphaByte(0.08, 1.0);
            CARD_HOVER = overlay | alphaByte(0.15, 1.0);
            BORDER = overlay | alphaByte(0.09, 1.0);
            BORDER_SOFT = 0;
        }

        BACKGROUND = WINDOW;
        HEADER = SURFACE;
        OUTLINE = BORDER;
        HOVER = CARD_HOVER;
        SLIDER_BG = TRACK;

        textCache.clear();
    }

    private static int alphaByte(double base, double opacity) {
        double a = base * (0.5 + 0.5 * opacity);
        return (int) Math.round(Math.max(0, Math.min(1, a)) * 255) << 24;
    }

    // ------------------------------------------------------------------ Farbhelfer

    public static int argb(SettingColor c, int alpha) {
        return (alpha & 0xFF) << 24 | (c.r & 0xFF) << 16 | (c.g & 0xFF) << 8 | (c.b & 0xFF);
    }

    public static int withAlpha(int color, int alpha) {
        return (alpha & 0xFF) << 24 | (color & 0xFFFFFF);
    }

    public static int fade(int color, double factor) {
        int a = (int) Math.round(((color >>> 24) & 0xFF) * Math.max(0, Math.min(1, factor)));
        return withAlpha(color, a);
    }

    public static int mix(int a, int b, double t) {
        t = Math.max(0, Math.min(1, t));
        int aa = (a >>> 24) & 0xFF, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return (int) Math.round(aa + (ba - aa) * t) << 24
            | (int) Math.round(ar + (br - ar) * t) << 16
            | (int) Math.round(ag + (bg - ag) * t) << 8
            | (int) Math.round(ab + (bb - ab) * t);
    }

    private static int colorDistance(int a, int b) {
        int dr = ((a >> 16) & 0xFF) - ((b >> 16) & 0xFF);
        int dg = ((a >> 8) & 0xFF) - ((b >> 8) & 0xFF);
        int db = (a & 0xFF) - (b & 0xFF);
        return (int) Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static double luminance(int r, int g, int b) {
        return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
    }

    public static int onAccent() {
        int r = (ACCENT >> 16) & 0xFF, g = (ACCENT >> 8) & 0xFF, b = ACCENT & 0xFF;
        return luminance(r, g, b) > 0.6 ? 0xFF15161A : 0xFFFFFFFF;
    }

    // ------------------------------------------------------------------ Text

    /** Fertige Text-Objekte pro String, damit nicht jeder Frame neue erzeugt werden. */
    private static final Map<String, Component> textCache = new LinkedHashMap<>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Component> eldest) {
            return size() > 512;
        }
    };

    private static Font tr() {
        return Minecraft.getInstance().font;
    }

    /**
     * Die gespeicherten Text-Objekte verwerfen. Minecraft merkt sich in jedem Text-Objekt die
     * fertig zerlegte Schrift - wer beim Zerlegen etwas ersetzt (Name Protect), muss danach
     * neue Objekte bekommen, sonst bleibt in der GUI der alte Name stehen. Nur im Render-Thread.
     */
    public static void clearTextCache() {
        textCache.clear();
    }

    public static Component ui(String text) {
        Component cached = textCache.get(text);
        if (cached != null) return cached;
        Component t = cleanFont ? Component.literal(text).setStyle(CLEAN) : Component.literal(text);
        textCache.put(text, t);
        return t;
    }

    public static void text(GuiGraphicsExtractor ctx, String text, int x, int y, int color) {
        ctx.drawString(tr(), ui(text), x, y, color, false);
    }

    public static void textCentered(GuiGraphicsExtractor ctx, String text, int x, int y, int h, int color) {
        text(ctx, text, x, y + (h - FONT_HEIGHT) / 2, color);
    }

    public static void textRight(GuiGraphicsExtractor ctx, String text, int right, int y, int color) {
        text(ctx, text, right - textWidth(text), y, color);
    }

    public static void textMiddle(GuiGraphicsExtractor ctx, String text, int centerX, int y, int color) {
        text(ctx, text, centerX - textWidth(text) / 2, y, color);
    }

    public static void textTrimmed(GuiGraphicsExtractor ctx, String text, int x, int y, int maxWidth, int color) {
        text(ctx, trim(text, maxWidth), x, y, color);
    }

    public static String trim(String text, int maxWidth) {
        if (maxWidth <= 0) return "";
        if (textWidth(text) <= maxWidth) return text;

        StringBuilder sb = new StringBuilder(text);
        while (sb.length() > 1 && textWidth(sb + "…") > maxWidth) sb.deleteCharAt(sb.length() - 1);

        return sb + "…";
    }

    public static String tail(String text, int maxWidth) {
        String s = text;
        while (s.length() > 1 && textWidth(s) > maxWidth) s = s.substring(1);
        return s;
    }

    public static int textWidth(String text) {
        return tr().width(ui(text));
    }

    // ------------------------------------------------------------------ Eckige Grundformen

    public static void rect(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0 || (color >>> 24) == 0) return;
        ctx.fill(x, y, x + w, y + h, color);
    }

    public static void outline(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int color) {
        ctx.fill(x, y, x + w, y + 1, color);
        ctx.fill(x, y + h - 1, x + w, y + h, color);
        ctx.fill(x, y + 1, x + 1, y + h - 1, color);
        ctx.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    public static boolean hovered(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    // ------------------------------------------------------------------ Runde Grundformen (Ganzpixel)

    private static int cornerInset(int r, int row) {
        double dy = r - row - 0.5;
        return (int) Math.round(r - Math.sqrt(Math.max(0, (double) r * r - dy * dy)));
    }

    /** Gefuelltes Rechteck mit runden Ecken - reine Ganzpixel-Fuellungen, keine Matrix. */
    public static void round(GuiGraphicsExtractor ctx, float fx, float fy, float fw, float fh, float fr, int color) {
        if (fw <= 0 || fh <= 0 || (color >>> 24) == 0) return;
        int x = Math.round(fx), y = Math.round(fy), w = Math.round(fw), h = Math.round(fh);
        int r = Math.max(0, Math.min(Math.round(fr * radiusScale), Math.min(w, h) / 2));

        if (r <= 0) {
            ctx.fill(x, y, x + w, y + h, color);
            return;
        }

        ctx.fill(x, y + r, x + w, y + h - r, color);
        for (int i = 0; i < r; i++) {
            int in = cornerInset(r, i);
            ctx.fill(x + in, y + i, x + w - in, y + i + 1, color);
            ctx.fill(x + in, y + h - 1 - i, x + w - in, y + h - i, color);
        }
    }

    /** Nur der Rand eines runden Rechtecks, {@code t} UI-Pixel dick. */
    public static void roundOutline(GuiGraphicsExtractor ctx, float fx, float fy, float fw, float fh, float fr, float ft, int color) {
        if (fw <= 0 || fh <= 0 || (color >>> 24) == 0) return;
        int x = Math.round(fx), y = Math.round(fy), w = Math.round(fw), h = Math.round(fh);
        int t = Math.max(1, Math.round(ft));
        int r = Math.min(Math.round(fr * radiusScale), Math.min(w, h) / 2);
        if (r < t) {
            // Eckig: vier gerade Kanten
            ctx.fill(x, y, x + w, y + t, color);
            ctx.fill(x, y + h - t, x + w, y + h, color);
            ctx.fill(x, y + t, x + t, y + h - t, color);
            ctx.fill(x + w - t, y + t, x + w, y + h - t, color);
            return;
        }
        int ri = Math.max(0, r - t);

        // Gerade Kanten zwischen den Ecken
        ctx.fill(x + r, y, x + w - r, y + t, color);
        ctx.fill(x + r, y + h - t, x + w - r, y + h, color);
        ctx.fill(x, y + r, x + t, y + h - r, color);
        ctx.fill(x + w - t, y + r, x + w, y + h - r, color);

        // Ecken: pro Zeile ein linkes und rechtes Ringsegment
        for (int i = 0; i < r; i++) {
            int lo = cornerInset(r, i);
            double dy = r - i - 0.5;
            double innerRoot = (double) ri * ri - dy * dy;
            int li = innerRoot > 0 ? (int) Math.round(r - Math.sqrt(innerRoot)) : r;

            segment(ctx, x + lo, x + li, y + i, color);
            segment(ctx, x + w - li, x + w - lo, y + i, color);
            segment(ctx, x + lo, x + li, y + h - 1 - i, color);
            segment(ctx, x + w - li, x + w - lo, y + h - 1 - i, color);
        }
    }

    private static void segment(GuiGraphicsExtractor ctx, int x1, int x2, int y, int color) {
        if (x2 > x1) ctx.fill(x1, y, x2, y + 1, color);
    }

    /** Karte: Flaeche plus duenner Rand. */
    public static void card(GuiGraphicsExtractor ctx, float x, float y, float w, float h, float r, int fill, int border) {
        round(ctx, x, y, w, h, r, fill);
        roundOutline(ctx, x, y, w, h, r, 1.0F, border);
    }

    public static void circle(GuiGraphicsExtractor ctx, float cx, float cy, float radius, int color) {
        round(ctx, cx - radius, cy - radius, radius * 2, radius * 2, radius, color);
    }

    public static void ring(GuiGraphicsExtractor ctx, float cx, float cy, float radius, float t, int color) {
        roundOutline(ctx, cx - radius, cy - radius, radius * 2, radius * 2, radius, t, color);
    }

    /** Gleichschenkliges Dreieck mit Spitze oben, zeilenweise. */
    public static void triangleUp(GuiGraphicsExtractor ctx, float cx, float top, float halfBase, float height, int color) {
        int h = Math.max(1, Math.round(height));
        int rowTop = Math.round(top);
        for (int i = 0; i < h; i++) {
            double half = halfBase * (i + 0.5) / h;
            int l = (int) Math.round(cx - half), rr = (int) Math.round(cx + half);
            segment(ctx, l, rr, rowTop + i, color);
        }
    }

    /** Linie beliebiger Richtung, als Kette kleiner Quadrate - fuer Icons. */
    public static void line(GuiGraphicsExtractor ctx, float x1, float y1, float x2, float y2, float thickness, int color) {
        float len = (float) Math.hypot(x2 - x1, y2 - y1);
        int steps = Math.max(1, (int) Math.ceil(len));
        float half = thickness / 2;
        for (int i = 0; i <= steps; i++) {
            float t = (float) i / steps;
            float px = x1 + (x2 - x1) * t, py = y1 + (y2 - y1) * t;
            ctx.fill(Math.round(px - half), Math.round(py - half),
                Math.round(px - half) + Math.max(1, Math.round(thickness)),
                Math.round(py - half) + Math.max(1, Math.round(thickness)), color);
        }
    }
}

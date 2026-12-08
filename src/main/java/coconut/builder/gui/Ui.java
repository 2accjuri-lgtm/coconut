package coconut.builder.gui;

import coconut.gui.Theme;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * Farben und Grundformen des Builder-Fensters. Alles kommt aus dem Coconut-Theme
 * (Akzentfarbe, Design, Schrift), damit das Fenster aussieht wie die Click-GUI.
 */
final class Ui {
    private Ui() {}

    // ------------------------------------------------------------------ Palette

    // Kommt aus dem Coconut-Theme (Akzentfarbe, Design, Deckkraft) - refresh() holt den aktuellen Stand.
    static int ACCENT, ACCENT_SOFT, ON_ACCENT, TEXT, TEXT_BRIGHT, TEXT_DIM, DANGER, SUCCESS;
    static int WINDOW, SURFACE, CARD, CARD_HOVER, BORDER, BORDER_SOFT, TRACK, TOOLTIP;

    static final int RADIUS = Theme.RADIUS;
    static final int WINDOW_RADIUS = Theme.WINDOW_RADIUS;
    static final int FONT_HEIGHT = Theme.FONT_HEIGHT;

    static {
        refresh();
    }

    /** Farben neu aus dem Coconut-Theme lesen (bei jedem Oeffnen und jedem Frame - billig). */
    static void refresh() {
        ACCENT = Theme.ACCENT;
        ACCENT_SOFT = Theme.ACCENT_SOFT;
        ON_ACCENT = Theme.onAccent();
        TEXT = Theme.TEXT;
        TEXT_BRIGHT = Theme.lightBackground ? Theme.TEXT : mix(Theme.TEXT, 0xFFFFFFFF, 0.35);
        TEXT_DIM = Theme.TEXT_DIM;
        DANGER = Theme.DANGER;
        SUCCESS = 0xFF7BD88F;
        WINDOW = Theme.WINDOW;
        SURFACE = Theme.SURFACE;
        CARD = Theme.CARD;
        CARD_HOVER = Theme.CARD_HOVER;
        BORDER = Theme.BORDER;
        BORDER_SOFT = Theme.BORDER_SOFT;
        TRACK = Theme.TRACK;
        TOOLTIP = Theme.TOOLTIP;
    }

    static int withAlpha(int color, int alpha) {
        return (alpha & 0xFF) << 24 | (color & 0xFFFFFF);
    }

    static int fade(int color, double factor) {
        int a = (int) Math.round(((color >>> 24) & 0xFF) * Math.max(0, Math.min(1, factor)));
        return withAlpha(color, a);
    }

    static int mix(int a, int b, double t) {
        t = Math.max(0, Math.min(1, t));
        int aa = (a >>> 24) & 0xFF, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return (int) Math.round(aa + (ba - aa) * t) << 24
            | (int) Math.round(ar + (br - ar) * t) << 16
            | (int) Math.round(ag + (bg - ag) * t) << 8
            | (int) Math.round(ab + (bb - ab) * t);
    }

    // ------------------------------------------------------------------ Text (Coconut-Schrift)

    static void text(DrawContext ctx, String text, int x, int y, int color) {
        Theme.text(ctx, text, x, y, color);
    }

    static void textCentered(DrawContext ctx, String text, int x, int y, int h, int color) {
        Theme.textCentered(ctx, text, x, y, h, color);
    }

    static void textRight(DrawContext ctx, String text, int right, int y, int color) {
        Theme.textRight(ctx, text, right, y, color);
    }

    static void textMiddle(DrawContext ctx, String text, int centerX, int y, int color) {
        Theme.textMiddle(ctx, text, centerX, y, color);
    }

    static void textTrimmed(DrawContext ctx, String text, int x, int y, int maxWidth, int color) {
        Theme.textTrimmed(ctx, text, x, y, maxWidth, color);
    }

    static int width(String text) {
        return Theme.textWidth(text);
    }

    static String trim(String text, int maxWidth) {
        return Theme.trim(text, maxWidth);
    }

    static String tail(String text, int maxWidth) {
        return Theme.tail(text, maxWidth);
    }

    /** Zeilenumbruch an Wortgrenzen. */
    static List<String> wrap(String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) return lines;
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (width(candidate) <= maxWidth || line.isEmpty()) {
                line.setLength(0);
                line.append(candidate);
            } else {
                lines.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (!line.isEmpty()) lines.add(line.toString());
        return lines;
    }

    // ------------------------------------------------------------------ Formen

    static void rect(DrawContext ctx, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0 || (color >>> 24) == 0) return;
        ctx.fill(x, y, x + w, y + h, color);
    }

    static boolean hovered(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private static int cornerInset(int r, int row) {
        double dy = r - row - 0.5;
        return (int) Math.round(r - Math.sqrt(Math.max(0, (double) r * r - dy * dy)));
    }

    /** Gefuelltes Rechteck mit runden Ecken. */
    static void round(DrawContext ctx, float fx, float fy, float fw, float fh, float fr, int color) {
        Theme.round(ctx, fx, fy, fw, fh, fr, color);
    }

    /** Nur der Rand eines runden Rechtecks. */
    static void roundOutline(DrawContext ctx, float fx, float fy, float fw, float fh, float fr, float ft, int color) {
        Theme.roundOutline(ctx, fx, fy, fw, fh, fr, ft, color);
    }

    private static void segment(DrawContext ctx, int x1, int x2, int y, int color) {
        if (x2 > x1) ctx.fill(x1, y, x2, y + 1, color);
    }

    /** Karte: Flaeche plus duenner Rand. */
    static void card(DrawContext ctx, float x, float y, float w, float h, float r, int fill, int border) {
        round(ctx, x, y, w, h, r, fill);
        roundOutline(ctx, x, y, w, h, r, 1.0F, border);
    }

    static void circle(DrawContext ctx, float cx, float cy, float radius, int color) {
        round(ctx, cx - radius, cy - radius, radius * 2, radius * 2, radius, color);
    }

    static void triangleUp(DrawContext ctx, float cx, float top, float halfBase, float height, int color) {
        int h = Math.max(1, Math.round(height));
        int rowTop = Math.round(top);
        for (int i = 0; i < h; i++) {
            double half = halfBase * (i + 0.5) / h;
            segment(ctx, (int) Math.round(cx - half), (int) Math.round(cx + half), rowTop + i, color);
        }
    }

    /** Haus-Icon (Brotkrumen), wie in Coconut. */
    static void home(DrawContext ctx, float cx, float cy, float size, int color) {
        float half = size / 2;
        triangleUp(ctx, cx, cy - half, half, size * 0.48f, color);
        round(ctx, cx - half * 0.66f, cy - size * 0.04f, half * 1.32f, half, size * 0.1f, color);
    }

    /** Kippschalter wie in Coconut. */
    static void toggle(DrawContext ctx, boolean on, int rightEdge, int centerY) {
        int w = 22, h = 12;
        int sx = rightEdge - w, sy = centerY - h / 2;
        round(ctx, sx, sy, w, h, h / 2f, on ? ACCENT : TRACK);
        float knobX = on ? sx + w - h / 2f : sx + h / 2f;
        circle(ctx, knobX, sy + h / 2f, h / 2f - 2, on ? ON_ACCENT : TEXT_DIM);
    }

    /** Regler-Leiste mit Griff. */
    static void track(DrawContext ctx, int tx, int ty, int tw, double fraction) {
        int filled = (int) Math.round(tw * Math.max(0, Math.min(1, fraction)));
        round(ctx, tx, ty, tw, 4, 2, TRACK);
        if (filled > 0) round(ctx, tx, ty, Math.max(4, filled), 4, 2, ACCENT);
        circle(ctx, tx + filled, ty + 2, 4.5f, ACCENT);
        circle(ctx, tx + filled, ty + 2, 2f, ON_ACCENT);
    }

    /** Kleine Marke mit Text, rechtsbuendig. Liefert ihre Breite. */
    static int pill(DrawContext ctx, String text, int rightEdge, int centerY, int textColor, int fill) {
        int w = width(text) + 12, h = 13;
        int px = rightEdge - w, py = centerY - h / 2;
        round(ctx, px, py, w, h, h / 2f, fill);
        text(ctx, text, px + 6, py + (h - FONT_HEIGHT) / 2 + 1, textColor);
        return w;
    }
}

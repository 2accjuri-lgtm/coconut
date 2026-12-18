package coconut.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3x2fStack;

/**
 * Kleine Vektor-Icons aus den runden Grundformen von {@link Theme}.
 * Alle Methoden bekommen die Mitte des Icons und seine Groesse in UI-Einheiten.
 */
public final class Icons {
    private Icons() {}

    /** Haus: Dach als Dreieck, darunter der Koerper. */
    public static void home(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float half = size / 2;
        Theme.triangleUp(ctx, cx, cy - half, half, size * 0.48f, color);
        Theme.round(ctx, cx - half * 0.66f, cy - size * 0.04f, half * 1.32f, half * 1.0f, size * 0.1f, color);
    }

    /** Zwei gestapelte Balken - Liste. */
    public static void bars(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float w = size, h = size * 0.36f;
        Theme.round(ctx, cx - w / 2, cy - h - size * 0.06f, w, h, size * 0.1f, color);
        Theme.round(ctx, cx - w / 2, cy + size * 0.06f, w, h, size * 0.1f, color);
    }

    /** Zwei Schieberegler - Aussehen. */
    public static void sliders(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float w = size, t = Math.max(1.0f, size * 0.12f);
        float y1 = cy - size * 0.22f, y2 = cy + size * 0.22f;
        Theme.round(ctx, cx - w / 2, y1 - t / 2, w, t, t / 2, Theme.fade(color, 0.6));
        Theme.round(ctx, cx - w / 2, y2 - t / 2, w, t, t / 2, Theme.fade(color, 0.6));
        Theme.circle(ctx, cx + size * 0.2f, y1, size * 0.17f, color);
        Theme.circle(ctx, cx - size * 0.22f, y2, size * 0.17f, color);
    }

    /** Wolke - Client-Einstellungen. */
    public static void cloud(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float base = size * 0.34f;
        Theme.round(ctx, cx - size / 2, cy, size, base, base / 2, color);
        Theme.circle(ctx, cx - size * 0.16f, cy + size * 0.02f, size * 0.22f, color);
        Theme.circle(ctx, cx + size * 0.12f, cy - size * 0.04f, size * 0.28f, color);
    }

    /** Lupe. */
    public static void search(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float r = size * 0.32f;
        float ox = cx - size * 0.1f, oy = cy - size * 0.1f;
        Theme.ring(ctx, ox, oy, r, Math.max(1.0f, size * 0.12f), color);
        Theme.line(ctx, ox + r * 0.75f, oy + r * 0.75f, cx + size * 0.42f, cy + size * 0.42f, size * 0.14f, color);
    }

    /** Rahmen mit Trennstrich - Seitenleiste ein/aus. */
    public static void sidebar(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float s = size;
        Theme.roundOutline(ctx, cx - s / 2, cy - s / 2, s, s, s * 0.22f, Math.max(1.0f, s * 0.1f), color);
        Theme.round(ctx, cx - s * 0.2f, cy - s * 0.3f, Math.max(1.0f, s * 0.1f), s * 0.6f, 0.5f, color);
    }

    /** Drei Punkte - mehr. */
    public static void dots(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float r = size * 0.1f;
        for (int i = -1; i <= 1; i++) Theme.circle(ctx, cx + i * size * 0.32f, cy, r, color);
    }

    /** Tastatur - Keybind-Uebersicht. */
    public static void keyboard(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float w = size * 1.15f, h = size * 0.78f;
        Theme.roundOutline(ctx, cx - w / 2, cy - h / 2, w, h, size * 0.16f, Math.max(1.0f, size * 0.1f), color);
        float k = Math.max(1.0f, size * 0.12f);
        // zwei Reihen kleiner Tasten
        for (int row = 0; row < 2; row++) {
            for (int col = -2; col <= 2; col++) {
                Theme.round(ctx, cx + col * size * 0.26f - k / 2, cy - h * 0.22f + row * size * 0.26f - k / 2, k, k, 0.5f, color);
            }
        }
    }

    /** Diskette - Configs speichern/laden. */
    public static void disk(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float s = size;
        Theme.roundOutline(ctx, cx - s / 2, cy - s / 2, s, s, s * 0.16f, Math.max(1.0f, s * 0.1f), color);
        // Schieber oben
        Theme.round(ctx, cx - s * 0.24f, cy - s / 2, s * 0.48f, s * 0.2f, s * 0.05f, color);
        // Etikett unten
        Theme.round(ctx, cx - s * 0.28f, cy + s * 0.02f, s * 0.56f, s * 0.28f, s * 0.05f, Theme.fade(color, 0.55));
    }

    /** Pfeil nach links - zurueck. */
    public static void back(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float t = Math.max(1.0f, size * 0.14f);
        Theme.line(ctx, cx + size * 0.15f, cy - size * 0.3f, cx - size * 0.15f, cy, t, color);
        Theme.line(ctx, cx - size * 0.15f, cy, cx + size * 0.15f, cy + size * 0.3f, t, color);
    }

    /** Pfeilspitze fuer Abschnitte: nach unten heisst offen, nach rechts zu. */
    public static void chevron(GuiGraphicsExtractor ctx, float cx, float cy, float size, boolean down, int color) {
        float t = Math.max(1.0F, size * 0.18f);

        if (down) {
            Theme.line(ctx, cx - size * 0.35f, cy - size * 0.15f, cx, cy + size * 0.2f, t, color);
            Theme.line(ctx, cx, cy + size * 0.2f, cx + size * 0.35f, cy - size * 0.15f, t, color);
        } else {
            Theme.line(ctx, cx - size * 0.15f, cy - size * 0.35f, cx + size * 0.2f, cy, t, color);
            Theme.line(ctx, cx + size * 0.2f, cy, cx - size * 0.15f, cy + size * 0.35f, t, color);
        }
    }

    /** Kreispfeil mit Luecke - auf Standard zuruecksetzen. */
    public static void reset(GuiGraphicsExtractor ctx, float cx, float cy, float size, int color) {
        float r = size * 0.36f;
        int t = Math.max(1, Math.round(size * 0.18f));
        int steps = 15;

        // Bogen von oben im Uhrzeigersinn, mit Luecke oben rechts
        for (int i = 0; i <= steps; i++) {
            double a = Math.toRadians(-70 + 290.0 * i / steps);
            int px = Math.round(cx + (float) Math.cos(a) * r);
            int py = Math.round(cy + (float) Math.sin(a) * r);
            ctx.fill(px - t / 2, py - t / 2, px - t / 2 + t, py - t / 2 + t, color);
        }

        // Pfeilspitze am Anfang des Bogens
        Theme.triangleUp(ctx, cx + r * 0.34f, cy - r - size * 0.14f, size * 0.22f, size * 0.26f, color);
    }

    /** Das Logo: eine Kokosnuss mit drei Keimporen. */
    public static void coconut(GuiGraphicsExtractor ctx, float cx, float cy, float size, int accent) {
        float r = size / 2;
        Theme.circle(ctx, cx, cy, r, accent);
        Theme.circle(ctx, cx, cy, r * 0.72f, Theme.mix(accent, 0xFF000000, 0.35));
        int eye = Theme.withAlpha(0xFFFFFF, 0xE6);
        float er = Math.max(0.8f, r * 0.13f);
        Theme.circle(ctx, cx - r * 0.24f, cy - r * 0.12f, er, eye);
        Theme.circle(ctx, cx + r * 0.24f, cy - r * 0.12f, er, eye);
        Theme.circle(ctx, cx, cy + r * 0.26f, er, eye);
    }

    /** Ein Item, auf {@code size} verkleinert und mittig gesetzt. */
    public static void item(GuiGraphicsExtractor ctx, ItemStack stack, float cx, float cy, float size) {
        if (stack == null || stack.isEmpty()) return;
        Matrix3x2fStack m = ctx.pose();
        m.pushMatrix();
        m.translate(cx - size / 2, cy - size / 2);
        m.scale(size / 16f, size / 16f);
        ctx.renderItem(stack, 0, 0);
        m.popMatrix();
    }
}

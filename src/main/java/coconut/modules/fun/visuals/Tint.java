package coconut.modules.fun.visuals;

import coconut.util.render.color.Color;

/** Farb-Helfer fuer Fun Visuals: alles als 0xRRGGBB plus Alpha. */
public final class Tint {
    private Tint() {}

    public static Color of(int rgb, int alpha) {
        return new Color((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, Math.max(0, Math.min(255, alpha)));
    }

    public static int mix(int a, int b, double t) {
        t = Math.max(0, Math.min(1, t));
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return (r << 16) | (g << 8) | bl;
    }

    public static int lighten(int rgb, double t) {
        return mix(rgb, 0xFFFFFF, t);
    }

    public static int darken(int rgb, double t) {
        return mix(rgb, 0x000000, t);
    }

    public static float[] floats(int rgb) {
        return new float[] {((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f};
    }
}

package coconut.modules.fun.visuals;

import coconut.util.render.color.Color;

/**
 * Farben eines Bildes: zwei gewaehlte Farben, daraus eine dritte und der Himmel (Zenit, Horizont,
 * Nebel, Sterne) abgeleitet. Effekte laufen weich durch primaer -> sekundaer -> tertiaer.
 */
public final class Palette {
    public final int primary;
    public final int secondary;
    public final int tertiary;
    public final int skyTop;
    public final int skyHorizon;
    public final int nebulaA;
    public final int nebulaB;
    public final int star;
    public final int dim;

    public Palette(int primary, int secondary, Design design) {
        this.primary = primary;
        this.secondary = secondary;
        this.tertiary = rgb(mix(lighten(primary, 0.35), lighten(secondary, 0.35), 0.5, 255));
        this.nebulaA = primary;
        this.nebulaB = secondary;
        this.star = lighten(mix2(primary, secondary), 0.8);
        if (design == Design.Synthwave) {
            this.skyTop = rgb(mix(secondary, 0x000000, 0.9, 255));
            this.skyHorizon = rgb(mix(primary, 0x000000, 0.25, 255));
        } else if (design == Design.Inferno) {
            this.skyTop = rgb(mix(primary, 0x000000, 0.94, 255));
            this.skyHorizon = rgb(mix(primary, 0x000000, 0.55, 255));
        } else if (design == Design.Void) {
            this.skyTop = 0x000000;
            this.skyHorizon = rgb(mix(primary, 0x000000, 0.85, 255));
        } else {
            this.skyTop = rgb(mix(secondary, 0x000000, 0.95, 255));
            this.skyHorizon = rgb(mix(primary, 0x000000, 0.8, 255));
        }
        this.dim = rgb(mix(mix2(primary, secondary), 0x000000, 0.88, 255));
    }

    /** Effektfarbe an Stelle {@code u} (0..1 wiederholt sich), weich durch alle drei Farben. */
    public Color cycle(double u, int alpha) {
        u = u - Math.floor(u);
        double x = u * 3;
        int seg = (int) x;
        double f = smooth(x - seg);
        int a = seg == 0 ? primary : seg == 1 ? secondary : tertiary;
        int b = seg == 0 ? secondary : seg == 1 ? tertiary : primary;
        return mix(a, b, f, alpha);
    }

    public static Color mix(int a, int b, double t, int alpha) {
        t = Math.max(0, Math.min(1, t));
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return new Color(r, g, bl, Math.max(0, Math.min(255, alpha)));
    }

    public static Color of(int rgb, int alpha) {
        return new Color((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, Math.max(0, Math.min(255, alpha)));
    }

    public static int lighten(int rgb, double t) {
        return rgb(mix(rgb, 0xFFFFFF, t, 255));
    }

    public static int darken(int rgb, double t) {
        return rgb(mix(rgb, 0x000000, t, 255));
    }

    public static int rgb(Color c) {
        return (c.r << 16) | (c.g << 8) | c.b;
    }

    private static int mix2(int a, int b) {
        return rgb(mix(a, b, 0.5, 255));
    }

    static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }
}

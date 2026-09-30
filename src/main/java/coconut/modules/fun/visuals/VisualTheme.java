package coconut.modules.fun.visuals;

import coconut.util.render.color.Color;

/**
 * Die fuenf Farbwelten von Fun Visuals: drei Effektfarben, die ineinander laufen, dazu der Himmel
 * (Zenit, Horizont, zwei Nebelfarben, Sterne) und das Himmelsobjekt.
 */
public enum VisualTheme {
    Neon(0x00F0FF, 0xFF2BD6, 0x7B5CFF, 0x02000F, 0x2A0060, 0xFF2BD6, 0x00F0FF, 0xCFF8FF, Celestial.RING_PLANET),
    Inferno(0xFF3D00, 0xFFB300, 0xFF0055, 0x120000, 0x6E1200, 0xFF4400, 0xFFB300, 0xFFD9A0, Celestial.BLAZE_SUN),
    Void(0xB026FF, 0x5D00FF, 0xFF4DF0, 0x000000, 0x16002B, 0x6A00FF, 0xFF00C8, 0xFFFFFF, Celestial.BLACK_HOLE),
    Aurora(0x00FF9C, 0x00C8FF, 0xB14DFF, 0x00040C, 0x00283A, 0x00FF9C, 0xB14DFF, 0xE0FFF4, Celestial.AURORA),
    Vaporwave(0xFF71CE, 0x01CDFE, 0xFFFB96, 0x14063A, 0xFF5FC8, 0xB967FF, 0x01CDFE, 0xFFF0FF, Celestial.STRIPED_SUN);

    /** Was am Himmel haengt. */
    public enum Celestial { RING_PLANET, BLAZE_SUN, BLACK_HOLE, AURORA, STRIPED_SUN }

    public final int primary;
    public final int secondary;
    public final int tertiary;
    public final int skyTop;
    public final int skyHorizon;
    public final int nebulaA;
    public final int nebulaB;
    public final int star;
    public final Celestial celestial;

    VisualTheme(int primary, int secondary, int tertiary, int skyTop, int skyHorizon, int nebulaA, int nebulaB, int star, Celestial celestial) {
        this.primary = primary;
        this.secondary = secondary;
        this.tertiary = tertiary;
        this.skyTop = skyTop;
        this.skyHorizon = skyHorizon;
        this.nebulaA = nebulaA;
        this.nebulaB = nebulaB;
        this.star = star;
        this.celestial = celestial;
    }

    /** Effektfarbe an Stelle {@code u} (0..1 wiederholt sich): primaer -> sekundaer -> tertiaer -> primaer, weich. */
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

    /** Farbe aufhellen: 0 = unveraendert, 1 = weiss. */
    public static int lighten(int rgb, double t) {
        return rgb(mix(rgb, 0xFFFFFF, t, 255));
    }

    public static int rgb(Color c) {
        return (c.r << 16) | (c.g << 8) | c.b;
    }

    static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }
}

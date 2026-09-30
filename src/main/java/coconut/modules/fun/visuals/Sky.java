package coconut.modules.fun.visuals;

import coconut.render.Renderer3D;
import coconut.util.render.color.Color;
import java.util.Random;
import net.minecraft.util.math.Vec3d;

/**
 * Der eigene Himmel: eine Kuppel um die Kamera, weiter weg als jede Welt, aber vor der hinteren
 * Schnittebene. Sie wird nach der Welt mit Tiefentest gezeichnet und faellt deshalb nur dorthin,
 * wo kein Block steht. Farbverlauf Horizont -> Zenit, wabernde Nebel, funkelnde Sterne,
 * Sternschnuppen und ein Himmelsobjekt pro Theme.
 */
public final class Sky {
    private static final int AZ = 48;
    private static final int EL = 18;
    private static final double EL_MIN = -0.45;
    private static final int STARS = 420;

    private final double[][] stars = new double[STARS][6];
    private double shootStart = -10;
    private double nextShoot;
    private final double[] shoot = new double[6];
    private final Random random = new Random();

    public Sky() {
        Random seeded = new Random(0xC0C0);
        for (double[] s : stars) {
            double az = seeded.nextDouble() * Math.PI * 2;
            double el = Math.asin(0.05 + seeded.nextDouble() * 0.95);
            s[0] = Math.cos(el) * Math.cos(az);
            s[1] = Math.sin(el);
            s[2] = Math.cos(el) * Math.sin(az);
            s[3] = 0.0016 + Math.pow(seeded.nextDouble(), 3) * 0.006; // Groesse relativ zum Radius
            s[4] = seeded.nextDouble() * Math.PI * 2;                // Funkel-Phase
            s[5] = 0.6 + seeded.nextDouble() * 2.4;                  // Funkel-Tempo
        }
    }

    /**
     * @param dome  normale Mischung, mit Tiefentest - die Kuppel und dunkle Scheiben
     * @param glow  additiv, mit Tiefentest - Sterne, Leuchten, Ringe
     * @param eye   Kameraposition
     * @param radius Kuppelradius (kleiner als die hintere Schnittebene)
     * @param time  Sekunden
     */
    public void render(Renderer3D dome, Renderer3D glow, VisualTheme theme, Vec3d eye, double radius, double time) {
        // --- Kuppel
        Vec3d[][] pts = new Vec3d[AZ + 1][EL + 1];
        Color[][] cols = new Color[AZ + 1][EL + 1];
        for (int i = 0; i <= AZ; i++) {
            double az = Math.PI * 2 * i / AZ;
            for (int j = 0; j <= EL; j++) {
                double el = EL_MIN + (Math.PI / 2 - EL_MIN) * j / EL;
                if (j == EL) el = Math.PI / 2 - 1e-4;
                Vec3d d = new Vec3d(Math.cos(el) * Math.cos(az), Math.sin(el), Math.cos(el) * Math.sin(az));
                pts[i][j] = eye.add(d.multiply(radius));
                cols[i][j] = skyColor(theme, d, time);
            }
        }
        for (int i = 0; i < AZ; i++) {
            for (int j = 0; j < EL; j++) {
                Draw.quad(dome, pts[i][j], pts[i][j + 1], pts[i + 1][j + 1], pts[i + 1][j], cols[i][j], cols[i][j + 1], cols[i + 1][j + 1], cols[i + 1][j]);
            }
        }

        // --- Sterne
        double starR = radius * 0.97;
        for (double[] s : stars) {
            Vec3d d = new Vec3d(s[0], s[1], s[2]);
            double twinkle = 0.45 + 0.55 * Math.sin(time * s[5] + s[4]);
            int a = (int) (60 + 195 * Math.max(0, twinkle) * Math.min(1, s[1] * 6));
            Vec3d p = eye.add(d.multiply(starR));
            Vec3d[] b = Draw.basis(eye, p);
            double size = s[3] * radius * (0.8 + 0.4 * twinkle);
            Draw.glowDot(glow, p, b, size * 2.6, VisualTheme.of(theme.star, a / 3), VisualTheme.of(theme.star, 0));
            Draw.billboard(glow, p, b, size * 0.6, VisualTheme.of(0xFFFFFF, a));
        }

        // --- Sternschnuppen: alle paar Sekunden eine, 0,9 s lang
        if (time >= nextShoot) {
            shootStart = time;
            nextShoot = time + 2.5 + random.nextDouble() * 4.5;
            shoot[0] = random.nextDouble() * Math.PI * 2;
            shoot[1] = 0.35 + random.nextDouble() * 0.7;
            shoot[2] = (random.nextBoolean() ? 1 : -1) * (0.5 + random.nextDouble() * 0.5); // Richtung im Azimut
            shoot[3] = -0.25 - random.nextDouble() * 0.3;                                        // sinkt
        }
        double age = time - shootStart;
        if (age >= 0 && age < 0.9) {
            double headAz = shoot[0] + shoot[2] * age, headEl = shoot[1] + shoot[3] * age;
            Vec3d head = eye.add(dir(headAz, headEl).multiply(radius * 0.95));
            Vec3d tail = eye.add(dir(headAz - shoot[2] * 0.22, headEl - shoot[3] * 0.22).multiply(radius * 0.95));
            int a = (int) (255 * Math.sin(Math.PI * age / 0.9));
            Vec3d[] b = Draw.basis(eye, head);
            Vec3d side = b[0].multiply(radius * 0.003);
            Draw.quad(glow, tail, head.add(side), head.subtract(side), tail,
                theme.cycle(0, 0), theme.cycle(0.1, a), theme.cycle(0.1, a), theme.cycle(0, 0));
            Draw.glowDot(glow, head, b, radius * 0.012, VisualTheme.of(0xFFFFFF, a), theme.cycle(0.2, 0));
        }

        // --- Himmelsobjekt
        switch (theme.celestial) {
            case RING_PLANET -> ringPlanet(dome, glow, theme, eye, radius, time);
            case BLAZE_SUN -> blazeSun(glow, theme, eye, radius, time);
            case BLACK_HOLE -> blackHole(dome, glow, theme, eye, radius, time);
            case AURORA -> aurora(glow, theme, eye, radius, time);
            case STRIPED_SUN -> stripedSun(dome, glow, theme, eye, radius, time);
        }
    }

    /** Horizontfarbe fuer den Nebel (0..1). */
    public static float[] fog(VisualTheme theme) {
        int c = theme.skyHorizon;
        return new float[] {((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f};
    }

    private static Color skyColor(VisualTheme theme, Vec3d d, double time) {
        double t = Math.max(0, d.y);
        t = Math.pow(t, 0.55);
        Color base = VisualTheme.mix(theme.skyHorizon, theme.skyTop, t, 255);
        // Nebel: langsam ziehendes Rauschen, am Horizont kraeftiger
        double n = fbm(d.x * 2.1 + time * 0.03, d.y * 2.1, d.z * 2.1 - time * 0.02);
        double m = fbm(d.x * 3.7 - time * 0.02, d.y * 3.7 + 11, d.z * 3.7);
        double amount = smoothstep(0.42, 0.78, n) * (0.35 + 0.65 * (1 - t)) * 0.85;
        Color neb = VisualTheme.mix(theme.nebulaA, theme.nebulaB, m, 255);
        // Leichtes Pulsieren am Horizont
        double pulse = 0.08 * (1 - t) * (0.5 + 0.5 * Math.sin(time * 0.7 + Math.atan2(d.z, d.x) * 3));
        int r = clamp(base.r + (int) (neb.r * amount) + (int) (neb.r * pulse));
        int g = clamp(base.g + (int) (neb.g * amount) + (int) (neb.g * pulse));
        int b = clamp(base.b + (int) (neb.b * amount) + (int) (neb.b * pulse));
        return new Color(r, g, b, 255);
    }

    // ------------------------------------------------------------------ Himmelsobjekte

    private static final double BODY_AZ = Math.toRadians(35);
    private static final double BODY_EL = Math.toRadians(24);

    private static void ringPlanet(Renderer3D dome, Renderer3D glow, VisualTheme theme, Vec3d eye, double radius, double time) {
        Vec3d c = eye.add(dir(BODY_AZ + time * 0.004, BODY_EL).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        double r = radius * 0.11;
        double tilt = Math.toRadians(-18);
        Vec3d u = b[0].multiply(Math.cos(tilt)).add(b[1].multiply(Math.sin(tilt)));
        Vec3d v = b[1].multiply(Math.cos(tilt)).subtract(b[0].multiply(Math.sin(tilt)));
        Draw.AngleFilter back = a -> Math.sin(a) > 0, front = a -> Math.sin(a) <= 0;
        Draw.ColorAt ringCol = (a, inner) -> theme.cycle(a / (Math.PI * 2) + time * 0.05, inner ? 150 : 40);
        Draw.ring(glow, c, u, v, r * 1.35, r * 2.3, 0.28, 96, ringCol, back);
        // Planet: Baender in zwei Farben, Rand dunkler
        int bands = 14;
        for (int i = 0; i < bands; i++) {
            double y0 = -1 + 2.0 * i / bands, y1 = -1 + 2.0 * (i + 1) / bands;
            double w0 = Math.sqrt(Math.max(0, 1 - y0 * y0)), w1 = Math.sqrt(Math.max(0, 1 - y1 * y1));
            Color col0 = VisualTheme.mix(theme.secondary, theme.tertiary, 0.5 + 0.5 * Math.sin(i * 1.7 + time * 0.3), 255);
            Color dark = Draw.darker(col0, 70);
            Vec3d l0 = c.add(u.multiply(-w0 * r)).add(v.multiply(y0 * r)), r0 = c.add(u.multiply(w0 * r)).add(v.multiply(y0 * r));
            Vec3d l1 = c.add(u.multiply(-w1 * r)).add(v.multiply(y1 * r)), r1 = c.add(u.multiply(w1 * r)).add(v.multiply(y1 * r));
            Vec3d m0 = c.add(v.multiply(y0 * r)), m1 = c.add(v.multiply(y1 * r));
            Draw.quad(dome, l0, l1, m1, m0, dark, dark, col0, col0);
            Draw.quad(dome, m0, m1, r1, r0, col0, col0, dark, dark);
        }
        Draw.ring(glow, c, u, v, r * 1.35, r * 2.3, 0.28, 96, ringCol, front);
        Draw.glowDot(glow, c, b, r * 2.2, VisualTheme.of(theme.primary, 40), VisualTheme.of(theme.primary, 0));
    }

    private static void blazeSun(Renderer3D glow, VisualTheme theme, Vec3d eye, double radius, double time) {
        Vec3d c = eye.add(dir(BODY_AZ, BODY_EL * 0.8).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        double r = radius * 0.1;
        // Strahlenkranz: pulsierende Zacken
        int rays = 36;
        for (int i = 0; i < rays; i++) {
            double a = Math.PI * 2 * i / rays + time * 0.05;
            double len = r * (1.6 + 0.9 * Math.abs(Math.sin(time * 1.3 + i * 2.1)));
            Vec3d dirA = b[0].multiply(Math.cos(a - 0.06)).add(b[1].multiply(Math.sin(a - 0.06)));
            Vec3d dirB = b[0].multiply(Math.cos(a + 0.06)).add(b[1].multiply(Math.sin(a + 0.06)));
            Vec3d tip = c.add(b[0].multiply(Math.cos(a) * len)).add(b[1].multiply(Math.sin(a) * len));
            Draw.tri(glow, c.add(dirA.multiply(r * 0.9)), c.add(dirB.multiply(r * 0.9)), tip,
                VisualTheme.of(theme.secondary, 160), VisualTheme.of(theme.secondary, 160), VisualTheme.of(theme.primary, 0));
        }
        Draw.glowDot(glow, c, b, r * 3.2, VisualTheme.of(theme.primary, 90), VisualTheme.of(theme.tertiary, 0));
        Draw.disc(glow, c, b[0], b[1], r, 32, VisualTheme.of(0xFFFFE0, 255), VisualTheme.of(theme.secondary, 230));
    }

    private static void blackHole(Renderer3D dome, Renderer3D glow, VisualTheme theme, Vec3d eye, double radius, double time) {
        Vec3d c = eye.add(dir(BODY_AZ, BODY_EL * 1.3).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        double r = radius * 0.07;
        double tilt = Math.toRadians(12);
        Vec3d u = b[0].multiply(Math.cos(tilt)).add(b[1].multiply(Math.sin(tilt)));
        Vec3d v = b[1].multiply(Math.cos(tilt)).subtract(b[0].multiply(Math.sin(tilt)));
        Draw.ColorAt disk = (a, inner) -> {
            double spin = 0.5 + 0.5 * Math.sin(a * 3 - time * 2.5);
            return inner ? VisualTheme.mix(0xFFFFFF, theme.tertiary, spin, 230) : VisualTheme.mix(theme.primary, theme.secondary, spin, 0);
        };
        Draw.ring(glow, c, u, v, r * 1.25, r * 3.4, 0.22, 120, disk, a -> Math.sin(a) > 0);
        Draw.glowDot(glow, c, b, r * 4.5, VisualTheme.of(theme.primary, 70), VisualTheme.of(theme.secondary, 0));
        Draw.disc(dome, c, b[0], b[1], r, 40, VisualTheme.of(0x000000, 255), VisualTheme.of(0x000000, 255));
        // Photonenring und die gebogene Rueckseite der Scheibe ueber dem Loch
        Draw.ring(glow, c, b[0], b[1], r * 1.0, r * 1.12, 1, 64, (a, inner) -> VisualTheme.of(0xFFFFFF, inner ? 255 : 0), null);
        Draw.ring(glow, c, u, v, r * 1.25, r * 3.4, 0.22, 120, disk, a -> Math.sin(a) <= 0);
        Draw.ring(glow, c, b[0], b[1], r * 1.15, r * 1.6, 1, 64,
            (a, inner) -> inner ? theme.cycle(a / (Math.PI * 2) - time * 0.1, 200) : theme.cycle(0, 0), a -> Math.sin(a) > 0.15);
    }

    private static void aurora(Renderer3D glow, VisualTheme theme, Vec3d eye, double radius, double time) {
        // Vorhaenge: drei Baender, deren Unterkante wellt; senkrechte Falten, unten hell, nach oben verglueht
        for (int band = 0; band < 3; band++) {
            int seg = 160;
            for (int i = 0; i < seg; i++) {
                double a0 = Math.PI * 2 * i / seg, a1 = Math.PI * 2 * (i + 1) / seg;
                double w0 = wave(a0, band, time), w1 = wave(a1, band, time);
                if (w0 < 0.03 && w1 < 0.03) continue;
                Vec3d[] c0 = curtain(eye, radius, a0, band, time, w0), c1 = curtain(eye, radius, a1, band, time, w1);
                double f0 = fold(a0, band, time), f1 = fold(a1, band, time);
                int p0 = (int) (230 * w0 * f0), p1 = (int) (230 * w1 * f1);
                Color[] k0 = {VisualTheme.of(theme.primary, 0), VisualTheme.of(VisualTheme.lighten(theme.primary, 0.35), p0),
                    VisualTheme.of(theme.secondary, (int) (p0 * 0.55)), VisualTheme.of(theme.tertiary, 0)};
                Color[] k1 = {VisualTheme.of(theme.primary, 0), VisualTheme.of(VisualTheme.lighten(theme.primary, 0.35), p1),
                    VisualTheme.of(theme.secondary, (int) (p1 * 0.55)), VisualTheme.of(theme.tertiary, 0)};
                for (int l = 0; l < 3; l++) Draw.quad(glow, c0[l], c0[l + 1], c1[l + 1], c1[l], k0[l], k0[l + 1], k1[l + 1], k1[l]);
            }
        }
        // Kleiner heller Mond
        Vec3d c = eye.add(dir(BODY_AZ + Math.PI, Math.toRadians(40)).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        Draw.glowDot(glow, c, b, radius * 0.06, VisualTheme.of(0xE8FFF8, 70), VisualTheme.of(theme.secondary, 0));
        Draw.disc(glow, c, b[0], b[1], radius * 0.022, 24, VisualTheme.of(0xFFFFFF, 255), VisualTheme.of(0xCFFFF0, 200));
    }

    /** Vier Hoehenstufen eines Vorhangs an Azimut {@code a}: Unterkante, hellste Stelle, Mitte, Spitze. */
    private static Vec3d[] curtain(Vec3d eye, double radius, double a, int band, double time, double w) {
        double base = Math.toRadians(10 + band * 8 + 7 * Math.sin(a * 2 + time * 0.15 + band * 1.7));
        double height = Math.toRadians(16 + 26 * w);
        double sway = 0.06 * Math.sin(a * 4 + time * 0.3 + band);
        double r = radius * 0.93;
        return new Vec3d[] {
            eye.add(dir(a + sway, base).multiply(r)),
            eye.add(dir(a + sway * 1.1, base + height * 0.12).multiply(r)),
            eye.add(dir(a + sway * 1.4, base + height * 0.5).multiply(r)),
            eye.add(dir(a + sway * 1.8, base + height).multiply(r))};
    }

    /** Senkrechte Falten: schnelles Auf und Ab der Helligkeit entlang des Vorhangs. */
    private static double fold(double a, int band, double time) {
        double s = Math.sin(a * 46 + time * 1.1 + band * 5);
        return 0.35 + 0.65 * s * s;
    }

    private static double wave(double a, int band, double time) {
        double w = Math.sin(a * (2 + band) + time * (0.25 + band * 0.08) + band * 2);
        w = Math.max(0, w);
        w *= w;
        w *= 0.7 + 0.3 * Math.sin(a * 9 - time * 0.7 + band);
        return Math.max(0, w);
    }

    private static void stripedSun(Renderer3D dome, Renderer3D glow, VisualTheme theme, Vec3d eye, double radius, double time) {
        Vec3d c = eye.add(dir(BODY_AZ, Math.toRadians(9)).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        double r = radius * 0.16;
        Draw.glowDot(glow, c, b, r * 2.4, VisualTheme.of(theme.primary, 110), VisualTheme.of(theme.primary, 0));
        int rows = 40;
        for (int i = 0; i < rows; i++) {
            double y0 = -1 + 2.0 * i / rows, y1 = -1 + 2.0 * (i + 1) / rows;
            // Untere Haelfte: Luecken, die nach unten breiter werden und langsam wandern
            if (y1 < 0.1) {
                double phase = ((y0 + 1) * 6 + time * 0.8) % 1.0;
                double gap = 0.15 + 0.55 * (0.1 - y1) / 1.1;
                if (phase < gap) continue;
            }
            double w0 = Math.sqrt(Math.max(0, 1 - y0 * y0)), w1 = Math.sqrt(Math.max(0, 1 - y1 * y1));
            Color c0 = VisualTheme.mix(theme.primary, theme.tertiary, (y0 + 1) / 2, 255);
            Color c1 = VisualTheme.mix(theme.primary, theme.tertiary, (y1 + 1) / 2, 255);
            Draw.quad(dome,
                c.add(b[0].multiply(-w0 * r)).add(b[1].multiply(y0 * r)), c.add(b[0].multiply(-w1 * r)).add(b[1].multiply(y1 * r)),
                c.add(b[0].multiply(w1 * r)).add(b[1].multiply(y1 * r)), c.add(b[0].multiply(w0 * r)).add(b[1].multiply(y0 * r)),
                c0, c1, c1, c0);
        }
        // Gitter am Horizont: leuchtende Linien, die auf dich zulaufen
        for (int i = 0; i < 16; i++) {
            double a = BODY_AZ - 0.9 + 1.8 * i / 15;
            Draw.line(glow, eye.add(dir(a, Math.toRadians(0.5)).multiply(radius * 0.92)), eye.add(dir(BODY_AZ + (a - BODY_AZ) * 0.3, Math.toRadians(-20)).multiply(radius * 0.4)),
                VisualTheme.of(theme.secondary, 200), VisualTheme.of(theme.secondary, 0));
        }
        for (int k = 0; k < 6; k++) {
            double f = ((k + time * 0.5) % 6) / 6.0;
            double el = Math.toRadians(-1 - 18 * f * f);
            Vec3d p0 = eye.add(dir(BODY_AZ - 0.9, el).multiply(radius * (0.9 - 0.5 * f)));
            Vec3d p1 = eye.add(dir(BODY_AZ + 0.9, el).multiply(radius * (0.9 - 0.5 * f)));
            Draw.line(glow, p0, p1, VisualTheme.of(theme.secondary, (int) (200 * (1 - f))), VisualTheme.of(theme.secondary, (int) (200 * (1 - f))));
        }
    }

    // ------------------------------------------------------------------ Mathe

    private static Vec3d dir(double az, double el) {
        return new Vec3d(Math.cos(el) * Math.cos(az), Math.sin(el), Math.cos(el) * Math.sin(az));
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static double smoothstep(double a, double b, double x) {
        double t = Math.max(0, Math.min(1, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }

    private static double fbm(double x, double y, double z) {
        double sum = 0, amp = 0.5, f = 1;
        for (int o = 0; o < 4; o++) {
            sum += amp * noise(x * f, y * f, z * f);
            f *= 2.03;
            amp *= 0.5;
        }
        return sum / 0.9375;
    }

    /** Wert-Rauschen 0..1. */
    private static double noise(double x, double y, double z) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y), zi = (int) Math.floor(z);
        double xf = x - xi, yf = y - yi, zf = z - zi;
        double u = VisualTheme.smooth(xf), v = VisualTheme.smooth(yf), w = VisualTheme.smooth(zf);
        double n000 = hash(xi, yi, zi), n100 = hash(xi + 1, yi, zi), n010 = hash(xi, yi + 1, zi), n110 = hash(xi + 1, yi + 1, zi);
        double n001 = hash(xi, yi, zi + 1), n101 = hash(xi + 1, yi, zi + 1), n011 = hash(xi, yi + 1, zi + 1), n111 = hash(xi + 1, yi + 1, zi + 1);
        double x00 = n000 + (n100 - n000) * u, x10 = n010 + (n110 - n010) * u, x01 = n001 + (n101 - n001) * u, x11 = n011 + (n111 - n011) * u;
        double y0 = x00 + (x10 - x00) * v, y1 = x01 + (x11 - x01) * v;
        return y0 + (y1 - y0) * w;
    }

    private static double hash(int x, int y, int z) {
        int h = x * 374761393 + y * 668265263 + z * 1274126177;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xFFFFFF) / (double) 0xFFFFFF;
    }
}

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
    public void render(Renderer3D dome, Renderer3D glow, Palette theme, Design design, Vec3d eye, double radius, double time) {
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
            Draw.glowDot(glow, p, b, size * 2.6, Palette.of(theme.star, a / 3), Palette.of(theme.star, 0));
            Draw.billboard(glow, p, b, size * 0.6, Palette.of(0xFFFFFF, a));
        }

        // --- Sternschnuppen: alle paar Sekunden eine, 0,9 s lang
        if (time >= nextShoot) {
            shootStart = time;
            nextShoot = time + 0.8 + random.nextDouble() * 2.2;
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
            Draw.glowDot(glow, head, b, radius * 0.012, Palette.of(0xFFFFFF, a), theme.cycle(0.2, 0));
        }

        atmosphere(glow, theme, design, eye, radius, time);

        // --- Himmelsobjekt
        switch (design) {
            case Cyber -> ringPlanet(dome, glow, theme, eye, radius, time);
            case Inferno -> blazeSun(glow, theme, eye, radius, time);
            case Void -> blackHole(dome, glow, theme, eye, radius, time);
            case Aurora -> aurora(glow, theme, eye, radius, time);
            case Synthwave -> stripedSun(dome, glow, theme, eye, radius, time);
        }
    }

    /**
     * Mehr Atmosphaere: Leuchtband am Horizont, Lichtstrahlen vom Himmelsobjekt und pro Design ein
     * eigenes Muster (Cyber: Gitter mit Scan-Linie, Void: Galaxie, Aurora: Lichtfunken, Inferno:
     * aufsteigende Glut, Synthwave: flimmernde Hitzestreifen).
     */
    private void atmosphere(Renderer3D glow, Palette theme, Design design, Vec3d eye, double radius, double time) {
        double r = radius * 0.96;
        // Leuchtband am Horizont, pulsierend
        int seg = 72;
        for (int i = 0; i < seg; i++) {
            double a0 = Math.PI * 2 * i / seg, a1 = Math.PI * 2 * (i + 1) / seg;
            double pulse0 = 0.7 + 0.3 * Math.sin(time * 0.8 + a0 * 2), pulse1 = 0.7 + 0.3 * Math.sin(time * 0.8 + a1 * 2);
            int al0 = (int) (150 * pulse0), al1 = (int) (150 * pulse1);
            Vec3d b0 = eye.add(dir(a0, Math.toRadians(-2)).multiply(r)), b1 = eye.add(dir(a1, Math.toRadians(-2)).multiply(r));
            Vec3d m0 = eye.add(dir(a0, Math.toRadians(2.5)).multiply(r)), m1 = eye.add(dir(a1, Math.toRadians(2.5)).multiply(r));
            Vec3d t0 = eye.add(dir(a0, Math.toRadians(16)).multiply(r)), t1 = eye.add(dir(a1, Math.toRadians(16)).multiply(r));
            Color c0 = theme.cycle(i / (double) seg + time * 0.02, al0), c1 = theme.cycle((i + 1) / (double) seg + time * 0.02, al1);
            Draw.quad(glow, b0, m0, m1, b1, Draw.alpha(c0, 0), c0, c1, Draw.alpha(c1, 0));
            Draw.quad(glow, m0, t0, t1, m1, c0, Draw.alpha(c0, 0), Draw.alpha(c1, 0), c1);
        }

        // Lichtstrahlen vom Himmelsobjekt
        Vec3d body = switch (design) {
            case Cyber -> dir(BODY_AZ + time * 0.004, BODY_EL);
            case Inferno -> dir(BODY_AZ, BODY_EL * 0.8);
            case Void -> dir(BODY_AZ, BODY_EL * 1.3);
            case Synthwave -> dir(BODY_AZ, Math.toRadians(9));
            case Aurora -> null;
        };
        if (body != null) {
            Vec3d c = eye.add(body.multiply(radius * 0.92));
            Vec3d[] b = Draw.basis(eye, c);
            int rays = 18;
            for (int i = 0; i < rays; i++) {
                double ang = Math.PI * 2 * i / rays + time * 0.03;
                double len = radius * (0.35 + 0.25 * (0.5 + 0.5 * Math.sin(time * 0.7 + i * 1.9)));
                double w = 0.05 + 0.03 * Math.sin(i * 2.7);
                Vec3d d0 = b[0].multiply(Math.cos(ang - w)).add(b[1].multiply(Math.sin(ang - w)));
                Vec3d d1 = b[0].multiply(Math.cos(ang + w)).add(b[1].multiply(Math.sin(ang + w)));
                int al = (int) (45 + 30 * Math.sin(time + i));
                Draw.tri(glow, c, c.add(d0.multiply(len)), c.add(d1.multiply(len)), theme.cycle(i / (double) rays, al), theme.cycle(i / (double) rays, 0), theme.cycle(i / (double) rays, 0));
            }
        }

        switch (design) {
            case Cyber -> {
                // Gitter auf der Kuppel und eine Scan-Linie, die nach oben laeuft
                for (int k = 0; k < 24; k++) {
                    double az = Math.PI * 2 * k / 24;
                    Vec3d prev = null;
                    for (int j = 0; j <= 12; j++) {
                        Vec3d p = eye.add(dir(az, Math.toRadians(90.0 * j / 12)).multiply(r * 0.99));
                        if (prev != null) Draw.line(glow, prev, p, theme.cycle(0, 28), theme.cycle(0, 28));
                        prev = p;
                    }
                }
                for (int j = 1; j < 6; j++) latitude(glow, eye, r * 0.99, Math.toRadians(15 * j), Palette.of(theme.primary, 26));
                double scan = Math.toRadians(80 * ((time * 0.08) % 1.0));
                latitude(glow, eye, r * 0.98, scan, Palette.of(Palette.lighten(theme.primary, 0.4), 170));
                latitude(glow, eye, r * 0.98, scan - 0.01, Palette.of(theme.secondary, 90));
            }
            case Void -> {
                // Galaxie: schraeg liegende Spiralscheibe aus Lichtpunkten, dreht sich langsam
                Vec3d gc = dir(BODY_AZ + Math.PI * 0.9, Math.toRadians(52));
                Vec3d[] gb = Draw.basis(Vec3d.ZERO, gc);
                for (int arm = 0; arm < 2; arm++) {
                    for (int i = 0; i < 160; i++) {
                        double f = i / 160.0;
                        double ang = arm * Math.PI + f * 9 + time * 0.03;
                        double rr = 0.02 + f * 0.42;
                        double jx = (hash3(i, arm, 1) - 0.5) * 0.05 * (0.3 + f), jy = (hash3(i, arm, 2) - 0.5) * 0.05 * (0.3 + f);
                        Vec3d d = gc.add(gb[0].multiply(Math.cos(ang) * rr + jx)).add(gb[1].multiply(Math.sin(ang) * rr * 0.45 + jy)).normalize();
                        Vec3d p = eye.add(d.multiply(r * 0.97));
                        int al = (int) (200 * (1 - f * 0.7));
                        Draw.billboard(glow, p, Draw.basis(eye, p), radius * (0.002 + 0.002 * hash3(i, arm, 3)), theme.cycle(f * 0.6 + arm * 0.3, al));
                    }
                }
                Vec3d core = eye.add(gc.multiply(r * 0.97));
                Draw.glowDot(glow, core, Draw.basis(eye, core), radius * 0.05, Palette.of(0xFFFFFF, 120), theme.cycle(0.3, 0));
            }
            case Aurora -> {
                // Lichtfunken, die ueber dem Horizont treiben
                for (int i = 0; i < 90; i++) {
                    double az = hash3(i, 0, 5) * Math.PI * 2 + time * 0.01 * (hash3(i, 0, 6) - 0.5);
                    double el = Math.toRadians(3 + 25 * hash3(i, 0, 7) + 2 * Math.sin(time * 0.5 + i));
                    Vec3d p = eye.add(dir(az, el).multiply(r * 0.95));
                    int al = (int) (160 * (0.5 + 0.5 * Math.sin(time * 1.5 + i * 1.3)));
                    Draw.glowDot(glow, p, Draw.basis(eye, p), radius * 0.006, theme.cycle(hash3(i, 0, 8), al), theme.cycle(0, 0));
                }
            }
            case Inferno -> {
                // Glut steigt ueber dem Horizont auf
                for (int i = 0; i < 80; i++) {
                    double ph = (time * 0.05 + hash3(i, 1, 1)) % 1.0;
                    double az = hash3(i, 1, 2) * Math.PI * 2 + Math.sin(time * 0.3 + i) * 0.02;
                    Vec3d p = eye.add(dir(az, Math.toRadians(ph * 45)).multiply(r * 0.95));
                    int al = (int) (220 * (1 - ph));
                    Draw.glowDot(glow, p, Draw.basis(eye, p), radius * 0.004, theme.cycle(0.3 + hash3(i, 1, 3) * 0.3, al), theme.cycle(0, 0));
                }
            }
            case Synthwave -> {
                // Waagrechte Hitzestreifen ueber dem Horizont, flimmernd
                for (int k = 0; k < 7; k++) {
                    double el = Math.toRadians(4 + k * 4.5 + Math.sin(time * 0.6 + k) * 0.6);
                    latitude(glow, eye, r * 0.97, el, theme.cycle(k / 7.0, (int) (40 + 30 * Math.sin(time * 2 + k))));
                }
            }
        }
    }

    private static void latitude(Renderer3D glow, Vec3d eye, double r, double el, Color c) {
        Vec3d prev = null;
        for (int i = 0; i <= 72; i++) {
            Vec3d p = eye.add(dir(Math.PI * 2 * i / 72, el).multiply(r));
            if (prev != null) Draw.line(glow, prev, p, c, c);
            prev = p;
        }
    }

    private static double hash3(int a, int b, int c) {
        return hash(a, b * 31 + 7, c * 131 + 3);
    }

    /** Horizontfarbe fuer den Nebel (0..1). */
    public static float[] fog(Palette theme) {
        int c = theme.skyHorizon;
        return new float[] {((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f};
    }

    private static Color skyColor(Palette theme, Vec3d d, double time) {
        double t = Math.max(0, d.y);
        t = Math.pow(t, 0.55);
        Color base = Palette.mix(theme.skyHorizon, theme.skyTop, t, 255);
        // Nebel: langsam ziehendes Rauschen, am Horizont kraeftiger
        double n = fbm(d.x * 2.1 + time * 0.03, d.y * 2.1, d.z * 2.1 - time * 0.02);
        double m = fbm(d.x * 3.7 - time * 0.02, d.y * 3.7 + 11, d.z * 3.7);
        double amount = smoothstep(0.42, 0.78, n) * (0.35 + 0.65 * (1 - t)) * 0.85;
        Color neb = Palette.mix(theme.nebulaA, theme.nebulaB, m, 255);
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

    private static void ringPlanet(Renderer3D dome, Renderer3D glow, Palette theme, Vec3d eye, double radius, double time) {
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
            Color col0 = Palette.mix(theme.secondary, theme.tertiary, 0.5 + 0.5 * Math.sin(i * 1.7 + time * 0.3), 255);
            Color dark = Draw.darker(col0, 70);
            Vec3d l0 = c.add(u.multiply(-w0 * r)).add(v.multiply(y0 * r)), r0 = c.add(u.multiply(w0 * r)).add(v.multiply(y0 * r));
            Vec3d l1 = c.add(u.multiply(-w1 * r)).add(v.multiply(y1 * r)), r1 = c.add(u.multiply(w1 * r)).add(v.multiply(y1 * r));
            Vec3d m0 = c.add(v.multiply(y0 * r)), m1 = c.add(v.multiply(y1 * r));
            Draw.quad(dome, l0, l1, m1, m0, dark, dark, col0, col0);
            Draw.quad(dome, m0, m1, r1, r0, col0, col0, dark, dark);
        }
        Draw.ring(glow, c, u, v, r * 1.35, r * 2.3, 0.28, 96, ringCol, front);
        Draw.glowDot(glow, c, b, r * 2.2, Palette.of(theme.primary, 40), Palette.of(theme.primary, 0));
    }

    private static void blazeSun(Renderer3D glow, Palette theme, Vec3d eye, double radius, double time) {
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
                Palette.of(theme.secondary, 160), Palette.of(theme.secondary, 160), Palette.of(theme.primary, 0));
        }
        Draw.glowDot(glow, c, b, r * 3.2, Palette.of(theme.primary, 90), Palette.of(theme.tertiary, 0));
        Draw.disc(glow, c, b[0], b[1], r, 32, Palette.of(0xFFFFE0, 255), Palette.of(theme.secondary, 230));
    }

    private static void blackHole(Renderer3D dome, Renderer3D glow, Palette theme, Vec3d eye, double radius, double time) {
        Vec3d c = eye.add(dir(BODY_AZ, BODY_EL * 1.3).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        double r = radius * 0.07;
        double tilt = Math.toRadians(12);
        Vec3d u = b[0].multiply(Math.cos(tilt)).add(b[1].multiply(Math.sin(tilt)));
        Vec3d v = b[1].multiply(Math.cos(tilt)).subtract(b[0].multiply(Math.sin(tilt)));
        Draw.ColorAt disk = (a, inner) -> {
            double spin = 0.5 + 0.5 * Math.sin(a * 3 - time * 2.5);
            return inner ? Palette.mix(0xFFFFFF, theme.tertiary, spin, 230) : Palette.mix(theme.primary, theme.secondary, spin, 0);
        };
        Draw.ring(glow, c, u, v, r * 1.25, r * 3.4, 0.22, 120, disk, a -> Math.sin(a) > 0);
        Draw.glowDot(glow, c, b, r * 4.5, Palette.of(theme.primary, 70), Palette.of(theme.secondary, 0));
        Draw.disc(dome, c, b[0], b[1], r, 40, Palette.of(0x000000, 255), Palette.of(0x000000, 255));
        // Photonenring und die gebogene Rueckseite der Scheibe ueber dem Loch
        Draw.ring(glow, c, b[0], b[1], r * 1.0, r * 1.12, 1, 64, (a, inner) -> Palette.of(0xFFFFFF, inner ? 255 : 0), null);
        Draw.ring(glow, c, u, v, r * 1.25, r * 3.4, 0.22, 120, disk, a -> Math.sin(a) <= 0);
        Draw.ring(glow, c, b[0], b[1], r * 1.15, r * 1.6, 1, 64,
            (a, inner) -> inner ? theme.cycle(a / (Math.PI * 2) - time * 0.1, 200) : theme.cycle(0, 0), a -> Math.sin(a) > 0.15);
    }

    private static void aurora(Renderer3D glow, Palette theme, Vec3d eye, double radius, double time) {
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
                Color[] k0 = {Palette.of(theme.primary, 0), Palette.of(Palette.lighten(theme.primary, 0.35), p0),
                    Palette.of(theme.secondary, (int) (p0 * 0.55)), Palette.of(theme.tertiary, 0)};
                Color[] k1 = {Palette.of(theme.primary, 0), Palette.of(Palette.lighten(theme.primary, 0.35), p1),
                    Palette.of(theme.secondary, (int) (p1 * 0.55)), Palette.of(theme.tertiary, 0)};
                for (int l = 0; l < 3; l++) Draw.quad(glow, c0[l], c0[l + 1], c1[l + 1], c1[l], k0[l], k0[l + 1], k1[l + 1], k1[l]);
            }
        }
        // Kleiner heller Mond
        Vec3d c = eye.add(dir(BODY_AZ + Math.PI, Math.toRadians(40)).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        Draw.glowDot(glow, c, b, radius * 0.06, Palette.of(0xE8FFF8, 70), Palette.of(theme.secondary, 0));
        Draw.disc(glow, c, b[0], b[1], radius * 0.022, 24, Palette.of(0xFFFFFF, 255), Palette.of(0xCFFFF0, 200));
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

    private static void stripedSun(Renderer3D dome, Renderer3D glow, Palette theme, Vec3d eye, double radius, double time) {
        Vec3d c = eye.add(dir(BODY_AZ, Math.toRadians(9)).multiply(radius * 0.9));
        Vec3d[] b = Draw.basis(eye, c);
        double r = radius * 0.16;
        Draw.glowDot(glow, c, b, r * 2.4, Palette.of(theme.primary, 110), Palette.of(theme.primary, 0));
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
            Color c0 = Palette.mix(theme.primary, theme.tertiary, (y0 + 1) / 2, 255);
            Color c1 = Palette.mix(theme.primary, theme.tertiary, (y1 + 1) / 2, 255);
            Draw.quad(dome,
                c.add(b[0].multiply(-w0 * r)).add(b[1].multiply(y0 * r)), c.add(b[0].multiply(-w1 * r)).add(b[1].multiply(y1 * r)),
                c.add(b[0].multiply(w1 * r)).add(b[1].multiply(y1 * r)), c.add(b[0].multiply(w0 * r)).add(b[1].multiply(y0 * r)),
                c0, c1, c1, c0);
        }
        // Gitter am Horizont: leuchtende Linien, die auf dich zulaufen
        for (int i = 0; i < 16; i++) {
            double a = BODY_AZ - 0.9 + 1.8 * i / 15;
            Draw.line(glow, eye.add(dir(a, Math.toRadians(0.5)).multiply(radius * 0.92)), eye.add(dir(BODY_AZ + (a - BODY_AZ) * 0.3, Math.toRadians(-20)).multiply(radius * 0.4)),
                Palette.of(theme.secondary, 200), Palette.of(theme.secondary, 0));
        }
        for (int k = 0; k < 6; k++) {
            double f = ((k + time * 0.5) % 6) / 6.0;
            double el = Math.toRadians(-1 - 18 * f * f);
            Vec3d p0 = eye.add(dir(BODY_AZ - 0.9, el).multiply(radius * (0.9 - 0.5 * f)));
            Vec3d p1 = eye.add(dir(BODY_AZ + 0.9, el).multiply(radius * (0.9 - 0.5 * f)));
            Draw.line(glow, p0, p1, Palette.of(theme.secondary, (int) (200 * (1 - f))), Palette.of(theme.secondary, (int) (200 * (1 - f))));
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
        double u = Palette.smooth(xf), v = Palette.smooth(yf), w = Palette.smooth(zf);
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

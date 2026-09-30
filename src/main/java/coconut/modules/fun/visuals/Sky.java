package coconut.modules.fun.visuals;

import coconut.render.Renderer3D;
import coconut.util.render.color.Color;
import java.util.Random;
import net.minecraft.util.math.Vec3d;

/**
 * Nachthimmel: eine Kuppel um die Kamera, weiter weg als jede Welt, aber vor der hinteren
 * Schnittebene. Nach der Welt mit Tiefentest gezeichnet, faellt sie nur dorthin, wo kein Block
 * steht. Fast schwarz, am Horizont ein Hauch der gewaehlten Farbe, runde Sterne, ab und zu eine
 * Sternschnuppe - wahlweise mit einem Gitter ueber den ganzen Himmel.
 */
public final class Sky {
    private static final int AZ = 48;
    private static final int EL = 16;
    private static final double EL_MIN = -0.45;
    private static final int STARS = 650;

    private final double[][] stars = new double[STARS][6];
    private final Random random = new Random();
    private final double[] shoot = new double[4];
    private double shootStart = -10;
    private double nextShoot;

    public Sky() {
        Random seeded = new Random(0x5747);
        for (double[] s : stars) {
            double az = seeded.nextDouble() * Math.PI * 2;
            double el = Math.asin(0.02 + seeded.nextDouble() * 0.98);
            s[0] = Math.cos(el) * Math.cos(az);
            s[1] = Math.sin(el);
            s[2] = Math.cos(el) * Math.sin(az);
            s[3] = 0.0012 + Math.pow(seeded.nextDouble(), 4) * 0.0055; // Groesse relativ zum Radius
            s[4] = seeded.nextDouble() * Math.PI * 2;
            s[5] = 0.5 + seeded.nextDouble() * 2.0;
        }
    }

    public static int horizon(int color) {
        return Tint.mix(0x05060B, color, 0.12);
    }

    /**
     * @param dome  normal gemischt, mit Tiefe - die Kuppel
     * @param glow  additiv, mit Tiefe - Sterne, Gitter
     */
    public void render(Renderer3D dome, Renderer3D glow, int color, boolean grid, Vec3d eye, double radius, double time) {
        int top = 0x010104, hor = horizon(color);
        Vec3d[][] pts = new Vec3d[AZ + 1][EL + 1];
        Color[][] cols = new Color[AZ + 1][EL + 1];
        for (int i = 0; i <= AZ; i++) {
            double az = Math.PI * 2 * i / AZ;
            for (int j = 0; j <= EL; j++) {
                double el = EL_MIN + (Math.PI / 2 - EL_MIN) * j / EL;
                if (j == EL) el = Math.PI / 2 - 1e-4;
                Vec3d d = dir(az, el);
                pts[i][j] = eye.add(d.multiply(radius));
                double t = Math.pow(Math.max(0, d.y), 0.45);
                // Ganz leiser Nebel in der Farbe, damit der Himmel nicht tot wirkt
                double n = noise(d.x * 2.4 + time * 0.01, d.y * 2.4, d.z * 2.4);
                int c = Tint.mix(hor, top, t);
                c = Tint.mix(c, Tint.darken(color, 0.75), Math.max(0, n - 0.55) * 0.5);
                cols[i][j] = Tint.of(c, 255);
            }
        }
        for (int i = 0; i < AZ; i++) {
            for (int j = 0; j < EL; j++) {
                Draw.quad(dome, pts[i][j], pts[i][j + 1], pts[i + 1][j + 1], pts[i + 1][j], cols[i][j], cols[i][j + 1], cols[i + 1][j + 1], cols[i + 1][j]);
            }
        }

        // Sterne: runde, weiche Punkte, die grossen mit Schein
        double starR = radius * 0.97;
        for (double[] s : stars) {
            Vec3d p = eye.add(new Vec3d(s[0], s[1], s[2]).multiply(starR));
            double tw = 0.6 + 0.4 * Math.sin(time * s[5] + s[4]);
            int a = (int) (255 * tw * Math.min(1, s[1] * 8));
            Vec3d[] b = Draw.basis(eye, p);
            double size = s[3] * radius;
            if (s[3] > 0.004) Draw.glowDot(glow, p, b, size * 3, Tint.of(0xFFFFFF, a / 5), Tint.of(0xFFFFFF, 0));
            Draw.disc(glow, p, b[0], b[1], size, 8, Tint.of(0xFFFFFF, a), Tint.of(0xFFFFFF, a / 3));
        }

        // Sternschnuppe alle paar Sekunden
        if (time >= nextShoot) {
            shootStart = time;
            nextShoot = time + 3 + random.nextDouble() * 6;
            shoot[0] = random.nextDouble() * Math.PI * 2;
            shoot[1] = 0.4 + random.nextDouble() * 0.6;
            shoot[2] = (random.nextBoolean() ? 1 : -1) * (0.4 + random.nextDouble() * 0.4);
            shoot[3] = -0.2 - random.nextDouble() * 0.25;
        }
        double age = time - shootStart;
        if (age >= 0 && age < 0.8) {
            double az = shoot[0] + shoot[2] * age, el = shoot[1] + shoot[3] * age;
            Vec3d head = eye.add(dir(az, el).multiply(radius * 0.95));
            Vec3d tail = eye.add(dir(az - shoot[2] * 0.18, el - shoot[3] * 0.18).multiply(radius * 0.95));
            int a = (int) (230 * Math.sin(Math.PI * age / 0.8));
            Draw.line(glow, tail, head, Tint.of(0xFFFFFF, 0), Tint.of(0xFFFFFF, a));
            Draw.glowDot(glow, head, Draw.basis(eye, head), radius * 0.006, Tint.of(0xFFFFFF, a), Tint.of(0xFFFFFF, 0));
        }

        if (grid) {
            // Gitter wie ein Kaefig um die Welt: Laengen- und Breitenlinien
            int gridColor = Tint.lighten(color, 0.2);
            double gr = radius * 0.985;
            for (int k = 0; k < 36; k++) {
                double az = Math.PI * 2 * k / 36;
                Vec3d prev = null;
                for (int j = 0; j <= 18; j++) {
                    Vec3d p = eye.add(dir(az, Math.toRadians(-6 + 96.0 * j / 18)).multiply(gr));
                    if (prev != null) Draw.line(glow, prev, p, Tint.of(gridColor, 70), Tint.of(gridColor, 70));
                    prev = p;
                }
            }
            for (int j = 0; j < 9; j++) {
                double el = Math.toRadians(j * 10);
                Vec3d prev = null;
                for (int i = 0; i <= 72; i++) {
                    Vec3d p = eye.add(dir(Math.PI * 2 * i / 72, el).multiply(gr));
                    if (prev != null) Draw.line(glow, prev, p, Tint.of(gridColor, 70), Tint.of(gridColor, 70));
                    prev = p;
                }
            }
        }

        // Hauch von Licht am Horizont
        int seg = 64;
        double hr = radius * 0.96;
        for (int i = 0; i < seg; i++) {
            double a0 = Math.PI * 2 * i / seg, a1 = Math.PI * 2 * (i + 1) / seg;
            Vec3d b0 = eye.add(dir(a0, Math.toRadians(-1)).multiply(hr)), b1 = eye.add(dir(a1, Math.toRadians(-1)).multiply(hr));
            Vec3d t0 = eye.add(dir(a0, Math.toRadians(9)).multiply(hr)), t1 = eye.add(dir(a1, Math.toRadians(9)).multiply(hr));
            Draw.quad(glow, b0, t0, t1, b1, Tint.of(color, 45), Tint.of(color, 0), Tint.of(color, 0), Tint.of(color, 45));
        }
    }

    private static Vec3d dir(double az, double el) {
        return new Vec3d(Math.cos(el) * Math.cos(az), Math.sin(el), Math.cos(el) * Math.sin(az));
    }

    private static double noise(double x, double y, double z) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y), zi = (int) Math.floor(z);
        double xf = x - xi, yf = y - yi, zf = z - zi;
        double u = xf * xf * (3 - 2 * xf), v = yf * yf * (3 - 2 * yf), w = zf * zf * (3 - 2 * zf);
        double x00 = lerp(hash(xi, yi, zi), hash(xi + 1, yi, zi), u), x10 = lerp(hash(xi, yi + 1, zi), hash(xi + 1, yi + 1, zi), u);
        double x01 = lerp(hash(xi, yi, zi + 1), hash(xi + 1, yi, zi + 1), u), x11 = lerp(hash(xi, yi + 1, zi + 1), hash(xi + 1, yi + 1, zi + 1), u);
        return lerp(lerp(x00, x10, v), lerp(x01, x11, v), w);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    static double hash(int x, int y, int z) {
        int h = x * 374761393 + y * 668265263 + z * 1274126177;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xFFFFFF) / (double) 0xFFFFFF;
    }
}

package coconut.modules.fun.visuals;

import coconut.render.Renderer3D;
import coconut.util.render.color.Color;
import java.util.Random;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Die Umgebung eines Themes: Einfaerbung der Welt, Himmelskuppel, was in der Luft schwebt und was
 * am Boden leuchtet. Die Kuppel liegt knapp hinter dem Nebel und hat am Horizont die Nebelfarbe -
 * die Welt verschwimmt nahtlos in den Himmel.
 */
public final class Env {
    private static final int AZ = 48;
    private static final int EL = 16;
    private static final int STARS = 700;

    public Renderer3D overlay;
    public Renderer3D dome;
    public Renderer3D glow;
    public Renderer3D solid;

    public Theme theme;
    public int primary;
    public int secondary;
    public int fog;
    public Vec3d eye;
    public double t;

    private final double[][] stars = new double[STARS][6];
    private final Random random = new Random();
    private final double[] shoot = new double[4];
    private double shootStart = -10;
    private double nextShoot;

    public Env() {
        Random seeded = new Random(0x5747);
        for (double[] s : stars) {
            double az = seeded.nextDouble() * Math.PI * 2;
            double el = Math.asin(0.02 + seeded.nextDouble() * 0.98);
            s[0] = Math.cos(el) * Math.cos(az);
            s[1] = Math.sin(el);
            s[2] = Math.cos(el) * Math.sin(az);
            s[3] = 0.0014 + Math.pow(seeded.nextDouble(), 4) * 0.006;
            s[4] = seeded.nextDouble() * Math.PI * 2;
            s[5] = 0.5 + seeded.nextDouble() * 2.0;
        }
    }

    /** Nebelfarbe aus der Hauptfarbe. */
    public static int fogColor(Theme theme, int primary) {
        return Tint.darken(primary, theme.fogDark);
    }

    // ================================================================== Einfaerbung

    /**
     * Schleier in der Nebelfarbe knapp vor der Kamera. Die Achsen kommen aus dem Blickwinkel direkt -
     * so bleibt er auch beim Blick senkrecht nach unten oder oben stabil.
     */
    public void tint(double strength, double yawDeg, double pitchDeg, double fovDeg, double aspect) {
        if (strength <= 0) return;
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        Vec3d f = new Vec3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        Vec3d r = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        Vec3d u = r.crossProduct(f).normalize();
        double d = 0.2;
        double halfH = d * Math.tan(Math.toRadians(Math.min(170, fovDeg * 1.3)) / 2) * 1.4, halfW = halfH * aspect;
        Vec3d c = eye.add(f.multiply(d));
        // Bei voller Staerke deckt der Schleier die Minecraft-Welt ganz ab - dann zaehlt nur noch die eigene Welt
        int col = strength >= 0.999 ? fog : Tint.mix(fog, primary, 0.08);
        double cover = strength >= 0.999 ? 1 : Math.max(theme.tint * strength, Math.pow(strength, 2.2));
        int a = (int) (255 * Math.min(1, cover));
        Color k = Tint.of(col, a);
        Vec3d p00 = c.subtract(r.multiply(halfW)).subtract(u.multiply(halfH)), p01 = c.subtract(r.multiply(halfW)).add(u.multiply(halfH));
        Vec3d p11 = c.add(r.multiply(halfW)).add(u.multiply(halfH)), p10 = c.add(r.multiply(halfW)).subtract(u.multiply(halfH));
        Draw.quad(overlay, p00, p01, p11, p10, k, k, k, k);
        // Vignette: Raender dunkler
        int n = 8;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double x0 = -1 + 2.0 * i / n, x1 = -1 + 2.0 * (i + 1) / n, y0 = -1 + 2.0 * j / n, y1 = -1 + 2.0 * (j + 1) / n;
                Draw.quad(overlay, at(c, r, u, halfW, halfH, x0, y0), at(c, r, u, halfW, halfH, x0, y1), at(c, r, u, halfW, halfH, x1, y1),
                    at(c, r, u, halfW, halfH, x1, y0), vig(x0, y0, strength), vig(x0, y1, strength), vig(x1, y1, strength), vig(x1, y0, strength));
            }
        }
    }

    private static Vec3d at(Vec3d c, Vec3d r, Vec3d u, double hw, double hh, double x, double y) {
        return c.add(r.multiply(x * hw)).add(u.multiply(y * hh));
    }

    private static Color vig(double x, double y, double strength) {
        double e = Math.max(0, (x * x + y * y) / 1.5 - 0.35);
        return Tint.of(0x000000, (int) (255 * Math.min(0.6, e * 0.7 * strength)));
    }

    // ================================================================== Himmel

    public void sky(double radius) {
        int top = Tint.darken(primary, Math.min(0.985, theme.fogDark + 0.1));
        if (theme.sky == Theme.Sky.STARS || theme.sky == Theme.Sky.STARS_BRIGHT) top = 0x010103;
        Vec3d[][] pts = new Vec3d[AZ + 1][EL + 1];
        Color[][] cols = new Color[AZ + 1][EL + 1];
        for (int i = 0; i <= AZ; i++) {
            double az = Math.PI * 2 * i / AZ;
            for (int j = 0; j <= EL; j++) {
                double el = -0.5 + (Math.PI / 2 + 0.5) * j / EL;
                if (j == EL) el = Math.PI / 2 - 1e-4;
                Vec3d d = dir(az, el);
                pts[i][j] = eye.add(d.multiply(radius));
                double h = Math.pow(Math.max(0, d.y), theme.sky == Theme.Sky.SUNSET ? 0.8 : 0.4);
                int c = Tint.mix(fog, top, h);
                if (theme.sky == Theme.Sky.NEBULA || theme.sky == Theme.Sky.WARM) {
                    double n = noise(d.x * 2.2 + t * 0.02, d.y * 2.2, d.z * 2.2);
                    c = Tint.mix(c, Tint.darken(theme.sky == Theme.Sky.NEBULA ? secondary : primary, 0.55), Math.max(0, n - 0.5) * 0.9);
                }
                cols[i][j] = Tint.of(c, 255);
            }
        }
        for (int i = 0; i < AZ; i++) {
            for (int j = 0; j < EL; j++) {
                Draw.quad(dome, pts[i][j], pts[i][j + 1], pts[i + 1][j + 1], pts[i + 1][j], cols[i][j], cols[i][j + 1], cols[i + 1][j + 1], cols[i + 1][j]);
            }
        }

        boolean bright = theme.sky == Theme.Sky.STARS_BRIGHT;
        int starCount = theme.sky == Theme.Sky.SUNSET ? 150 : STARS;
        double starR = radius * 0.97;
        for (int k = 0; k < starCount; k++) {
            double[] s = stars[k];
            Vec3d p = eye.add(new Vec3d(s[0], s[1], s[2]).multiply(starR));
            double tw = 0.6 + 0.4 * Math.sin(t * s[5] + s[4]);
            int a = (int) (255 * tw * Math.min(1, s[1] * 8));
            Vec3d[] b = Draw.basis(eye, p);
            double size = s[3] * radius * (bright ? 1.6 : 1);
            if (bright && s[3] > 0.0035) Draw.sparkle(glow, p, b, size * 3, Tint.of(0xFFFFFF, a));
            Draw.disc(glow, p, b[0], b[1], size, 8, Tint.of(0xFFFFFF, a), Tint.of(0xFFFFFF, a / 3));
        }

        if (t >= nextShoot) {
            shootStart = t;
            nextShoot = t + 2 + random.nextDouble() * 4;
            shoot[0] = random.nextDouble() * Math.PI * 2;
            shoot[1] = 0.4 + random.nextDouble() * 0.6;
            shoot[2] = (random.nextBoolean() ? 1 : -1) * (0.4 + random.nextDouble() * 0.4);
            shoot[3] = -0.2 - random.nextDouble() * 0.25;
        }
        double age = t - shootStart;
        if (age >= 0 && age < 0.8) {
            double az = shoot[0] + shoot[2] * age, el = shoot[1] + shoot[3] * age;
            Vec3d head = eye.add(dir(az, el).multiply(radius * 0.95));
            Vec3d tail = eye.add(dir(az - shoot[2] * 0.18, el - shoot[3] * 0.18).multiply(radius * 0.95));
            int a = (int) (230 * Math.sin(Math.PI * age / 0.8));
            Draw.line(glow, tail, head, Tint.of(primary, 0), Tint.of(0xFFFFFF, a));
        }

        double gr = radius * 0.985;
        switch (theme.sky) {
            case GRID -> {
                // Weiche Lichtwellen, die um den Himmel laufen
                for (int k = 0; k < 9; k++) {
                    double baseEl = 4 + k * 9;
                    int a = (int) (120 - k * 9);
                    Vec3d prev = null;
                    for (int i = 0; i <= 120; i++) {
                        double az = Math.PI * 2 * i / 120;
                        double el = Math.toRadians(baseEl + 3.5 * Math.sin(az * (2 + k % 3) + t * (0.3 + k * 0.05) + k));
                        Vec3d q = eye.add(dir(az, el).multiply(gr));
                        if (prev != null) Draw.line(glow, prev, q, Tint.of(Tint.lighten(primary, 0.5), a), Tint.of(Tint.lighten(primary, 0.5), a));
                        prev = q;
                    }
                }
                band(gr, 1.0, primary, 120, 18);
            }
            case SUNSET -> band(gr, 1.5, primary, 200, 26);
            case WARM -> band(gr, 1.0, primary, 90, 6);
            default -> band(gr, 1.0, primary, 50, 8);
        }
    }

    /** Leuchtband ueber dem Horizont. */
    private void band(double r, double width, int col, int alpha, double heightDeg) {
        int seg = 64;
        for (int i = 0; i < seg; i++) {
            double a0 = Math.PI * 2 * i / seg, a1 = Math.PI * 2 * (i + 1) / seg;
            Vec3d b0 = eye.add(dir(a0, Math.toRadians(-1)).multiply(r)), b1 = eye.add(dir(a1, Math.toRadians(-1)).multiply(r));
            Vec3d m0 = eye.add(dir(a0, Math.toRadians(width)).multiply(r)), m1 = eye.add(dir(a1, Math.toRadians(width)).multiply(r));
            Vec3d t0 = eye.add(dir(a0, Math.toRadians(heightDeg)).multiply(r)), t1 = eye.add(dir(a1, Math.toRadians(heightDeg)).multiply(r));
            Draw.quad(glow, b0, m0, m1, b1, Tint.of(col, alpha / 3), Tint.of(col, alpha), Tint.of(col, alpha), Tint.of(col, alpha / 3));
            Draw.quad(glow, m0, t0, t1, m1, Tint.of(col, alpha / 2), Tint.of(col, 0), Tint.of(col, 0), Tint.of(col, alpha / 2));
        }
    }

    // ================================================================== Luft

    /** Was in der Luft schwebt - an der Welt verankert (Raster), du laeufst daran vorbei. */
    public void air(Vec3d center) {
        double cell = theme.air == Theme.Air.SNOW ? 2.2 : theme.air == Theme.Air.PANELS ? 4.5 : 3.4;
        int reach = theme.air == Theme.Air.SNOW ? 6 : 4;
        int cx = (int) Math.floor(center.x / cell), cy = (int) Math.floor(center.y / cell), cz = (int) Math.floor(center.z / cell);
        double maxDist = cell * reach;
        for (int x = -reach; x <= reach; x++) {
            for (int y = -2; y <= 3; y++) {
                for (int z = -reach; z <= reach; z++) {
                    int gx = cx + x, gy = cy + y, gz = cz + z;
                    double h = hash(gx, gy, gz), h2 = hash(gx + 7, gy - 3, gz + 11), h3 = hash(gx - 5, gy + 9, gz - 2);
                    switch (theme.air) {
                        case SNOW -> snow(gx, gy, gz, cell, h, h2, h3, center, maxDist);
                        case THREADS -> threads(gx, gy, gz, cell, h, h2, h3, center, maxDist);
                        case WIRE_CUBES -> floatingCube(gx, gy, gz, cell, h, h2, h3, center, maxDist, false);
                        case GLASS_CUBES -> floatingCube(gx, gy, gz, cell, h, h2, h3, center, maxDist, true);
                        case PANELS -> panel(gx, gy, gz, cell, h, h2, h3, center, maxDist);
                    }
                }
            }
        }
    }

    private double fade(Vec3d p, Vec3d center, double maxDist) {
        double d = p.distanceTo(center);
        double near = MathHelper.clamp((eye.distanceTo(p) - 0.6) / 1.2, 0, 1);
        return MathHelper.clamp(1 - d / maxDist, 0, 1) * near;
    }

    private void snow(int gx, int gy, int gz, double cell, double h, double h2, double h3, Vec3d center, double maxDist) {
        for (int k = 0; k < 3; k++) {
            double hk = hash(gx * 3 + k, gy, gz * 5 - k);
            double fall = (t * (0.08 + 0.06 * hk) + hk) % 1.0;
            Vec3d p = new Vec3d((gx + hash(gx, k, gz)) * cell + Math.sin(t * 0.6 + hk * 30) * 0.3, (gy + 1 - fall) * cell,
                (gz + hash(gz, k, gx)) * cell + Math.cos(t * 0.5 + hk * 30) * 0.3);
            int a = (int) (255 * fade(p, center, maxDist));
            if (a <= 3) continue;
            Vec3d[] b = Draw.basis(eye, p);
            double s = 0.035 + 0.03 * hk;
            if (hk > 0.8) Draw.sparkle(glow, p, b, s * 3.5, Tint.of(0xFFFFFF, a));
            Draw.disc(glow, p, b[0], b[1], s, 8, Tint.of(0xFFFFFF, a), Tint.of(primary, a / 3));
        }
    }

    private void threads(int gx, int gy, int gz, double cell, double h, double h2, double h3, Vec3d center, double maxDist) {
        if (h < 0.35) return;
        Vec3d p = new Vec3d((gx + h2) * cell, (gy + h3) * cell, (gz + h) * cell);
        double len = 3 + 5 * h2;
        double drift = Math.sin(t * 0.3 + h * 20) * 0.3;
        Vec3d d = new Vec3d(0.25 * (h3 - 0.5) + drift * 0.1, 1, 0.25 * (h - 0.5)).normalize().multiply(len);
        int a = (int) (170 * fade(p, center, maxDist * 1.3) * (0.5 + 0.5 * Math.sin(t * 0.8 + h * 40)));
        if (a <= 3) return;
        Draw.line(glow, p.subtract(d.multiply(0.5)), p.add(d.multiply(0.5)), Tint.of(secondary, 0), Tint.of(Tint.lighten(primary, 0.5), a));
        if (h > 0.8) {
            Vec3d q = p.add(d.multiply(0.5));
            Vec3d[] b = Draw.basis(eye, q);
            Draw.glowDot(glow, q, b, 0.2, Tint.of(primary, a / 2), Tint.of(primary, 0));
        }
    }

    /** Lichtkugeln und Bokeh-Kreise: weiche, runde Lichter mit hauchduennem Rand. */
    private void floatingCube(int gx, int gy, int gz, double cell, double h, double h2, double h3, Vec3d center, double maxDist, boolean glass) {
        if (h < (glass ? 0.5 : 0.35)) return;
        Vec3d p = new Vec3d((gx + h2) * cell + Math.sin(t * 0.35 + h * 20) * 0.5, (gy + h3) * cell + Math.sin(t * 0.25 + h2 * 20) * 0.4,
            (gz + hash(gx, gy + 5, gz - 7)) * cell + Math.cos(t * 0.3 + h3 * 20) * 0.5);
        int a = (int) (255 * fade(p, center, maxDist) * (0.55 + 0.45 * Math.sin(t * 0.45 + h * 40)));
        if (a <= 3) return;
        Vec3d[] b = Draw.basis(eye, p);
        double s = glass ? 0.35 + 0.35 * h2 : 0.15 + 0.2 * h2;
        int col = h3 > 0.6 ? secondary : primary;
        Draw.glowDot(glow, p, b, s * 2.6, Tint.of(col, a / 6), Tint.of(col, 0));
        Draw.disc(glow, p, b[0], b[1], s, 24, Tint.of(Tint.lighten(col, 0.4), a / 5), Tint.of(col, a / 3));
        Draw.ring(glow, p, b[0], b[1], s * 0.94, s, 1, 32, (ang, inner) -> Tint.of(Tint.lighten(col, 0.6), inner ? a / 3 : a), null);
        if (glass) Draw.glowDot(glow, p.add(b[0].multiply(-s * 0.35)).add(b[1].multiply(s * 0.35)), b, s * 0.25, Tint.of(0xFFFFFF, a / 2), Tint.of(0xFFFFFF, 0));
    }

    /** Grosse, weiche Lichtscheiben (Bokeh), die langsam treiben. */
    private void panel(int gx, int gy, int gz, double cell, double h, double h2, double h3, Vec3d center, double maxDist) {
        if (h < 0.3) return;
        Vec3d p = new Vec3d((gx + h2) * cell, (gy + h3) * cell + Math.sin(t * 0.3 + h * 20) * 0.4, (gz + h) * cell);
        int a = (int) (255 * fade(p, center, maxDist * 1.2) * (0.5 + 0.5 * Math.sin(t * 0.4 + h * 40)));
        if (a <= 3) return;
        Vec3d[] b = Draw.basis(eye, p);
        double s = 0.7 + 1.1 * h2;
        Draw.disc(glow, p, b[0], b[1], s, 32, Tint.of(Tint.lighten(primary, 0.2), a / 7), Tint.of(primary, a / 5));
        Draw.ring(glow, p, b[0], b[1], s * 0.96, s, 1, 40, (ang, inner) -> Tint.of(Tint.lighten(primary, 0.5), inner ? a / 5 : a / 2), null);
        Draw.glowDot(glow, p, b, s * 1.8, Tint.of(primary, a / 12), Tint.of(primary, 0));
    }

    // ================================================================== Eigene Welt

    private static final int R = 16;
    /** Oberkante je Spalte um den Spieler (Integer.MIN_VALUE = keine gefunden), einmal pro Tick gelesen. */
    private final int[][] heights = new int[2 * R + 1][2 * R + 1];
    private int originX, originZ;
    private boolean scanned;

    /** Die Oberflaeche um dich einlesen - daraus wird der leuchtende Boden der eigenen Welt. */
    public void scanTerrain(net.minecraft.world.World world, Vec3d feet) {
        originX = (int) Math.floor(feet.x);
        originZ = (int) Math.floor(feet.z);
        int fy = (int) Math.floor(feet.y + 0.2);
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int i = 0; i <= 2 * R; i++) {
            for (int j = 0; j <= 2 * R; j++) {
                int x = originX + i - R, z = originZ + j - R;
                int top = Integer.MIN_VALUE;
                for (int y = fy + 4; y >= fy - 6; y--) {
                    pos.set(x, y - 1, z);
                    BlockState below = world.getBlockState(pos);
                    if (below.isAir() || !below.getFluidState().isEmpty() && below.isReplaceable()) continue;
                    pos.set(x, y, z);
                    if (!world.getBlockState(pos).isAir()) continue;
                    top = y;
                    break;
                }
                heights[i][j] = top;
            }
        }
        scanned = true;
    }

    /**
     * Der Boden der eigenen Welt: eine glatte, geschwungene Flaeche ueber der eingelesenen Oberflaeche
     * (Stufen weich ausgeglichen), in der Mitte kraeftig, zum Rand hin im Nebel verschwindend, mit
     * ziehenden Lichtflecken. Ohne Tiefentest von hinten nach vorn gezeichnet.
     */
    public void floor(Vec3d feet) {
        if (!scanned) return;
        int n = 2 * R + 1;
        double[][] hgt = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) hgt[i][j] = heights[i][j] == Integer.MIN_VALUE ? Double.NaN : heights[i][j];
        }
        double fallback = Math.floor(feet.y + 0.2);
        for (int pass = 0; pass < 3; pass++) {
            double[][] next = new double[n][n];
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    double sum = 0, w = 0;
                    for (int di = -1; di <= 1; di++) {
                        for (int dj = -1; dj <= 1; dj++) {
                            int a = i + di, b = j + dj;
                            if (a < 0 || b < 0 || a >= n || b >= n || Double.isNaN(hgt[a][b])) continue;
                            double k = di == 0 && dj == 0 ? 2 : 1;
                            sum += hgt[a][b] * k;
                            w += k;
                        }
                    }
                    next[i][j] = w > 0 ? sum / w : fallback;
                }
            }
            hgt = next;
        }
        Vec3d[][] v = new Vec3d[n][n];
        Color[][] c = new Color[n][n];
        int base = switch (theme) {
            case Glitzer, Engel -> Tint.mix(0x08080C, primary, 0.05);
            case Gold -> Tint.mix(0x120B02, primary, 0.1);
            case Sonne -> Tint.darken(primary, 0.5);
            default -> Tint.darken(primary, 0.82);
        };
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double x = originX + i - R + 0.5, z = originZ + j - R + 0.5;
                v[i][j] = new Vec3d(x, hgt[i][j] + 0.03, z);
                double d = Math.hypot(x - feet.x, z - feet.z) / R;
                double fade = MathHelper.clamp(1 - d, 0, 1);
                double pool = Math.max(0, noise(x * 0.18 + t * 0.12, t * 0.05, z * 0.18 - t * 0.08) - 0.45) / 0.55;
                int col = Tint.mix(base, primary, pool * 0.35 + 0.12 * Math.max(0, 1 - d * 2.2));
                c[i][j] = Tint.of(col, (int) (255 * Math.pow(fade, 0.8)));
            }
        }
        // Von hinten nach vorn: Zellen nach Abstand zur Kamera sortiert
        Integer[] order = new Integer[(n - 1) * (n - 1)];
        double[] dist = new double[order.length];
        for (int i = 0; i < n - 1; i++) {
            for (int j = 0; j < n - 1; j++) {
                int k = i * (n - 1) + j;
                order[k] = k;
                dist[k] = v[i][j].add(v[i + 1][j + 1]).multiply(0.5).squaredDistanceTo(eye);
            }
        }
        java.util.Arrays.sort(order, (a, b) -> Double.compare(dist[b], dist[a]));
        for (int k : order) {
            int i = k / (n - 1), j = k % (n - 1);
            if (c[i][j].a + c[i + 1][j].a + c[i][j + 1].a + c[i + 1][j + 1].a == 0) continue;
            Draw.quad(solid, v[i][j], v[i][j + 1], v[i + 1][j + 1], v[i + 1][j], c[i][j], c[i][j + 1], c[i + 1][j + 1], c[i + 1][j]);
        }
    }

    // ================================================================== Schleier

    /** Bodennebel: drei weiche, ziehende Dunstschichten um dich, in der Farbe des Themes. */
    public void mist(Vec3d feet) {
        int n = 18;
        double size = 22, cell = size / n;
        double bx = Math.floor(feet.x / cell) * cell - size / 2, bz = Math.floor(feet.z / cell) * cell - size / 2;
        int col = Tint.mix(Tint.lighten(fog, 0.25), primary, 0.35);
        double[] heights = {0.15, 0.7, 1.6};
        for (int layer = 0; layer < heights.length; layer++) {
            double y = feet.y + heights[layer] + 0.1 * Math.sin(t * 0.4 + layer);
            double[][] alpha = new double[n + 1][n + 1];
            for (int i = 0; i <= n; i++) {
                for (int j = 0; j <= n; j++) {
                    double x = bx + i * cell, z = bz + j * cell;
                    double d = Math.hypot(x - feet.x, z - feet.z) / (size / 2);
                    double nz = noise(x * 0.12 + t * 0.08 + layer * 7, layer * 3.1, z * 0.12 - t * 0.05);
                    double radial = MathHelper.clamp(1 - d, 0, 1);
                    double near = MathHelper.clamp((Math.hypot(x - eye.x, z - eye.z) - 1.0) / 2.5, 0, 1);
                    alpha[i][j] = Math.max(0, nz - 0.3) / 0.7 * radial * radial * near * (layer == 0 ? 110 : layer == 1 ? 70 : 40);
                }
            }
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (alpha[i][j] + alpha[i + 1][j] + alpha[i][j + 1] + alpha[i + 1][j + 1] < 2) continue;
                    double x0 = bx + i * cell, x1 = x0 + cell, z0 = bz + j * cell, z1 = z0 + cell;
                    Draw.quad(solid, new Vec3d(x0, y, z0), new Vec3d(x0, y, z1), new Vec3d(x1, y, z1), new Vec3d(x1, y, z0),
                        Tint.of(col, (int) alpha[i][j]), Tint.of(col, (int) alpha[i][j + 1]), Tint.of(col, (int) alpha[i + 1][j + 1]), Tint.of(col, (int) alpha[i + 1][j]));
                }
            }
        }
    }

    /** Lichtvorhaenge: grosse, weiche Schleier rund um dich, die langsam wehen und atmen. */
    public void curtains(Vec3d feet) {
        int seg = 96;
        for (int k = 0; k < 2; k++) {
            double r = 13 + k * 6;
            double base = feet.y - 1 + k * 2;
            Vec3d prevB = null, prevM = null, prevT = null;
            Color pb = null, pm = null, pt = null;
            for (int i = 0; i <= seg; i++) {
                double a = Math.PI * 2 * i / seg;
                double sway = 0.08 * Math.sin(a * 3 + t * 0.3 + k);
                double h = 7 + 5 * noise(Math.cos(a) * 2 + k * 5, t * 0.07, Math.sin(a) * 2);
                double s = Math.max(0, noise(Math.cos(a) * 2.5 + t * 0.05, k * 4.0, Math.sin(a) * 2.5 - t * 0.04) - 0.35) / 0.65;
                double folds = 0.6 + 0.4 * Math.sin(a * 23 + t * 0.9 + k * 3);
                int al = (int) (110 * s * folds);
                Vec3d b = feet.add(Math.cos(a + sway) * r, base - feet.y, Math.sin(a + sway) * r);
                Vec3d m = b.add(Math.cos(a) * 0.4, h * 0.3, Math.sin(a) * 0.4);
                Vec3d tp = b.add(Math.cos(a + sway * 2) * 1.2, h, Math.sin(a + sway * 2) * 1.2);
                int c0 = k == 0 ? primary : secondary;
                Color cb = Tint.of(c0, 0), cm = Tint.of(Tint.lighten(c0, 0.3), al), ct = Tint.of(c0, 0);
                if (prevB != null) {
                    Draw.quad(glow, prevB, prevM, m, b, pb, pm, cm, cb);
                    Draw.quad(glow, prevM, prevT, tp, m, pm, pt, ct, cm);
                }
                prevB = b;
                prevM = m;
                prevT = tp;
                pb = cb;
                pm = cm;
                pt = ct;
            }
        }
    }

    // ================================================================== Boden

    public void ground(Vec3d feet) {
        switch (theme.ground) {
            case RIPPLES -> {
                // Kreiswellen, die von dir weglaufen
                Vec3d g = feet.add(0, 0.03, 0);
                for (int i = 0; i < 6; i++) {
                    double f = (t * 0.35 + i / 6.0) % 1.0;
                    double r = 0.6 + f * 11;
                    int a = (int) (170 * (1 - f));
                    Draw.ringFlat(glow, g, r - 0.06, r, 96, Tint.of(primary, 0), Tint.of(Tint.lighten(primary, 0.4), a));
                }
                Draw.disc(glow, g, new Vec3d(1, 0, 0), new Vec3d(0, 0, 1), 2.2, 40, Tint.of(primary, 70), Tint.of(primary, 0));
            }
            case DOME -> {
                // Grosser Kreis um dich wie eine Kuppelgrenze, darueber ein schwacher Bogen
                Vec3d g = feet.add(0, 0.04, 0);
                double r = 9 + 0.3 * Math.sin(t * 0.8);
                Draw.ringFlat(glow, g, r - 0.08, r, 128, Tint.of(Tint.lighten(primary, 0.5), 200), Tint.of(Tint.lighten(primary, 0.5), 200));
                Draw.ringFlat(glow, g, r - 1.6, r - 0.08, 128, Tint.of(primary, 0), Tint.of(primary, 60));
                int seg = 64;
                for (int i = 0; i < seg; i++) {
                    double a0 = Math.PI * 2 * i / seg, a1 = Math.PI * 2 * (i + 1) / seg;
                    Vec3d b0 = g.add(Math.cos(a0) * r, 0, Math.sin(a0) * r), b1 = g.add(Math.cos(a1) * r, 0, Math.sin(a1) * r);
                    Draw.quad(glow, b0, b0.add(0, 2.5, 0), b1.add(0, 2.5, 0), b1, Tint.of(primary, 55), Tint.of(primary, 0), Tint.of(primary, 0), Tint.of(primary, 55));
                }
            }
            case TILES -> tiles(feet);
            default -> {
            }
        }
    }

    /** Weiche Lichtteiche am Boden, die aufgluehen und verblassen. */
    private void tiles(Vec3d feet) {
        for (int k = 0; k < 9; k++) {
            double cycle = t * 0.25 + hash(k, 3, 7);
            int gen = (int) Math.floor(cycle);
            double f = cycle - gen;
            double ang = hash(k, gen, 1) * Math.PI * 2, r = 1.5 + hash(k, gen, 2) * 7;
            Vec3d c = feet.add(Math.cos(ang) * r, 0.04, Math.sin(ang) * r);
            double size = 0.8 + 1.4 * hash(k, gen, 3);
            int a = (int) (150 * Math.sin(Math.PI * f));
            Draw.disc(glow, c, new Vec3d(1, 0, 0), new Vec3d(0, 0, 1), size, 36, Tint.of(Tint.lighten(primary, 0.3), a), Tint.of(primary, 0));
            Draw.ringFlat(glow, c, size * (0.6 + 0.5 * f), size * (0.64 + 0.5 * f), 48, Tint.of(primary, a), Tint.of(primary, a));
        }
    }

    // ================================================================== Mathe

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

    public static double hash(int x, int y, int z) {
        int h = x * 374761393 + y * 668265263 + z * 1274126177;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xFFFFFF) / (double) 0xFFFFFF;
    }
}

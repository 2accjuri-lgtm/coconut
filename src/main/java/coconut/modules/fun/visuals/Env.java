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
                // Kaefig aus Quadraten: Laengen- und Breitenlinien, einzelne Felder dunkel gefuellt
                int lat = 14, lon = 48;
                for (int i = 0; i < lon; i++) {
                    for (int j = 0; j < lat; j++) {
                        double a0 = Math.PI * 2 * i / lon, a1 = Math.PI * 2 * (i + 1) / lon;
                        double e0 = Math.toRadians(-4 + 94.0 * j / lat), e1 = Math.toRadians(-4 + 94.0 * (j + 1) / lat);
                        Vec3d q00 = eye.add(dir(a0, e0).multiply(gr)), q01 = eye.add(dir(a0, e1).multiply(gr)), q11 = eye.add(dir(a1, e1).multiply(gr)), q10 = eye.add(dir(a1, e0).multiply(gr));
                        if (j > 3 && hash(i, j, 3) < 0.55) {
                            Color dark = Tint.of(0x000000, 200);
                            Draw.quad(solid, q00, q01, q11, q10, dark, dark, dark, dark);
                        }
                        Color line = Tint.of(Tint.lighten(primary, 0.7), 110);
                        Draw.line(glow, q00, q01, line, line);
                        Draw.line(glow, q00, q10, line, line);
                    }
                }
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

    private void floatingCube(int gx, int gy, int gz, double cell, double h, double h2, double h3, Vec3d center, double maxDist, boolean glass) {
        if (h < (glass ? 0.55 : 0.35)) return;
        Vec3d p = new Vec3d((gx + h2) * cell + Math.sin(t * 0.35 + h * 20) * 0.5, (gy + h3) * cell + Math.sin(t * 0.25 + h2 * 20) * 0.4,
            (gz + hash(gx, gy + 5, gz - 7)) * cell + Math.cos(t * 0.3 + h3 * 20) * 0.5);
        int a = (int) (255 * fade(p, center, maxDist) * (0.55 + 0.45 * Math.sin(t * 0.45 + h * 40)));
        if (a <= 3) return;
        if (glass) {
            double s = 0.3 + 0.25 * h2;
            Draw.cube(glow, p, s, t * 0.3 + h * 9, t * 0.4 + h2 * 9, Tint.of(Tint.lighten(primary, 0.35), a / 4), Tint.of(Tint.lighten(primary, 0.6), a), glow);
            Draw.glowDot(glow, p, Draw.basis(eye, p), s * 2.8, Tint.of(primary, a / 6), Tint.of(primary, 0));
        } else if (h < 0.75) {
            double s = 0.12 + 0.14 * h2;
            Draw.cube(glow, p, s, t * 0.6 + h * 9, t * 0.8 + h2 * 9, Tint.of(primary, a / 12), Tint.of(0xFFFFFF, (int) (a * 0.8)), glow);
        } else {
            Vec3d[] b = Draw.basis(eye, p);
            Draw.glowDot(glow, p, b, 0.18, Tint.of(secondary, a / 3), Tint.of(secondary, 0));
            Draw.disc(glow, p, b[0], b[1], 0.04, 8, Tint.of(0xFFFFFF, a), Tint.of(secondary, a / 2));
        }
    }

    private void panel(int gx, int gy, int gz, double cell, double h, double h2, double h3, Vec3d center, double maxDist) {
        if (h < 0.3) return;
        Vec3d p = new Vec3d((gx + h2) * cell, (gy + h3) * cell + Math.sin(t * 0.3 + h * 20) * 0.4, (gz + h) * cell);
        int a = (int) (255 * fade(p, center, maxDist * 1.2) * (0.5 + 0.5 * Math.sin(t * 0.4 + h * 40)));
        if (a <= 3) return;
        double s = 0.8 + 1.2 * h2;
        double ry = t * 0.15 + h * 7, rx = 0.4 * Math.sin(t * 0.2 + h3 * 9);
        Vec3d u = Draw.rotateY(Draw.rotateX(new Vec3d(1, 0, 0), rx), ry).multiply(s);
        Vec3d v = Draw.rotateY(Draw.rotateX(new Vec3d(0, 1, 0), rx), ry).multiply(s);
        Vec3d q00 = p.subtract(u).subtract(v), q01 = p.subtract(u).add(v), q11 = p.add(u).add(v), q10 = p.add(u).subtract(v);
        Color fill = Tint.of(primary, a / 9);
        Draw.glowDot(glow, p, Draw.basis(eye, p), s * 1.6, Tint.of(primary, a / 10), Tint.of(primary, 0));
        Draw.quad(glow, q00, q01, q11, q10, fill, fill, fill, fill);
        Color edge = Tint.of(Tint.lighten(primary, 0.3), (int) (a * 0.45));
        Draw.line(glow, q00, q01, edge, edge);
        Draw.line(glow, q01, q11, edge, edge);
        Draw.line(glow, q11, q10, edge, edge);
        Draw.line(glow, q10, q00, edge, edge);
        if (h > 0.85) Draw.cube(glow, p.add(u.multiply(1.3)), 0.12, t + h, t * 1.3, Tint.of(primary, a / 3), Tint.of(0xFFFFFF, a), glow);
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
     * Der Boden der eigenen Welt: jede Blockoberflaeche um dich als Kachel im Stil des Themes, Stufen
     * als leuchtende Kanten und Waende - Minecraft-Texturen sieht man nicht mehr.
     */
    public void floor(Vec3d feet) {
        if (!scanned) return;
        boolean grid = theme.ground == Theme.Ground.DOME || theme.chams == Theme.Chams.ICE;
        int line = Tint.lighten(primary, 0.35);
        for (int i = 0; i <= 2 * R; i++) {
            for (int j = 0; j <= 2 * R; j++) {
                int y = heights[i][j];
                if (y == Integer.MIN_VALUE) continue;
                int x = originX + i - R, z = originZ + j - R;
                double d = Math.hypot(x + 0.5 - feet.x, z + 0.5 - feet.z);
                double fade = MathHelper.clamp(1 - d / (R + 0.5), 0, 1);
                fade *= fade;
                if (fade <= 0.01) continue;
                double top = y + 0.005;
                double h = hash(x, y, z);
                int base = switch (theme) {
                    case Glitzer, Engel -> Tint.mix(0x0A0A10, primary, 0.06 + 0.04 * h);
                    case Gold -> Tint.mix(0x100A02, primary, 0.08 + 0.06 * h);
                    case Sonne -> Tint.mix(Tint.darken(primary, 0.55), primary, 0.25 * h);
                    default -> Tint.mix(Tint.darken(primary, 0.85), primary, 0.08 * h);
                };
                Color fill = Tint.of(base, (int) (255 * fade));
                Draw.quad(solid, new Vec3d(x, top, z), new Vec3d(x, top, z + 1), new Vec3d(x + 1, top, z + 1), new Vec3d(x + 1, top, z), fill, fill, fill, fill);
                int la = (int) ((grid ? 150 : 45) * fade);
                Color l = Tint.of(line, la);
                if (grid || h > 0.5) {
                    Draw.line(glow, new Vec3d(x, top + 0.003, z), new Vec3d(x + 1, top + 0.003, z), l, l);
                    Draw.line(glow, new Vec3d(x, top + 0.003, z), new Vec3d(x, top + 0.003, z + 1), l, l);
                }
                if ((theme == Theme.Glitzer || theme == Theme.Engel) && h > 0.93) {
                    Vec3d sp = new Vec3d(x + hash(x, 1, z), top + 0.02, z + hash(z, 2, x));
                    double tw = Math.pow(Math.max(0, Math.sin(t * (1.5 + 2 * h) + h * 50)), 4);
                    if (tw > 0.05) Draw.sparkle(glow, sp, Draw.basis(eye, sp), 0.18 * tw, Tint.of(0xFFFFFF, (int) (255 * tw * fade)));
                }
                // Stufen zu tieferen Nachbarn: leuchtende Kante oben, weicher Schein an der Wand
                int[][] nb = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                for (int[] o : nb) {
                    int ni = i + o[0], nj = j + o[1];
                    if (ni < 0 || nj < 0 || ni > 2 * R || nj > 2 * R) continue;
                    int ny = heights[ni][nj];
                    if (ny == Integer.MIN_VALUE || ny >= y) continue;
                    double ex0 = o[0] == 1 ? x + 1 : x, ex1 = o[0] == -1 ? x : x + 1;
                    double ez0 = o[1] == 1 ? z + 1 : z, ez1 = o[1] == -1 ? z : z + 1;
                    if (o[0] != 0) {
                        ez0 = z;
                        ez1 = z + 1;
                    } else {
                        ex0 = x;
                        ex1 = x + 1;
                    }
                    Vec3d e0 = new Vec3d(ex0 + o[0] * 0.004, top + 0.004, ez0 + o[1] * 0.004), e1 = new Vec3d(ex1 + o[0] * 0.004, top + 0.004, ez1 + o[1] * 0.004);
                    Color edge = Tint.of(Tint.lighten(primary, 0.5), (int) (230 * fade));
                    Draw.line(glow, e0, e1, edge, edge);
                    double drop = Math.min(y - ny, 4);
                    Color wallTop = Tint.of(Tint.darken(primary, 0.4), (int) (200 * fade)), wallBot = Tint.of(base, (int) (230 * fade));
                    Draw.quad(solid, e0.add(0, -drop, 0), e0, e1, e1.add(0, -drop, 0), wallBot, wallTop, wallTop, wallBot);
                    Draw.quad(glow, e0.add(0, -drop * 0.5, 0), e0, e1, e1.add(0, -drop * 0.5, 0), Tint.of(primary, 0), Tint.of(primary, (int) (60 * fade)),
                        Tint.of(primary, (int) (60 * fade)), Tint.of(primary, 0));
                }
            }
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

    /** Leuchtende Bodenplatten: einzelne Bloecke um dich glimmen auf und verloeschen. */
    private void tiles(Vec3d feet) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null) return;
        int fx = (int) Math.floor(feet.x), fy = (int) Math.floor(feet.y + 0.2), fz = (int) Math.floor(feet.z);
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int x = -7; x <= 7; x++) {
            for (int z = -7; z <= 7; z++) {
                double d = Math.sqrt(x * x + z * z);
                if (d > 7.5) continue;
                double h = hash(fx + x, 0, fz + z);
                double pulse = Math.sin(t * (0.6 + h) + h * 30);
                if (pulse < 0.2) continue;
                int top = Integer.MIN_VALUE;
                for (int dy = 1; dy >= -3; dy--) {
                    pos.set(fx + x, fy + dy - 1, fz + z);
                    BlockState below = mc.world.getBlockState(pos);
                    pos.set(fx + x, fy + dy, fz + z);
                    if (!below.isAir() && below.isSolidBlock(mc.world, pos.down()) && mc.world.getBlockState(pos).isAir()) {
                        top = fy + dy;
                        break;
                    }
                }
                if (top == Integer.MIN_VALUE) continue;
                int a = (int) (150 * (pulse - 0.2) / 0.8 * (1 - d / 7.5));
                double y = top + 0.02;
                Color c = Tint.of(primary, a);
                glow.quadHorizontal(fx + x + 0.04, y, fz + z + 0.04, fx + x + 0.96, fz + z + 0.96, c);
                Color e = Tint.of(Tint.lighten(primary, 0.4), Math.min(255, a * 2));
                glow.boxLines(fx + x + 0.02, y, fz + z + 0.02, fx + x + 0.98, y, fz + z + 0.98, e, 0);
            }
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

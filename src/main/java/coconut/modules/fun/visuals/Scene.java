package coconut.modules.fun.visuals;

import coconut.render.Renderer3D;
import coconut.util.render.color.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Die Effekte von Fun Visuals im ruhigen Screenshot-Stil: eine Farbe (Standard Weiss), Glitzer,
 * feine Linien, weiche Lichtpunkte. Haelt, was ein Bild braucht: Renderer, Farbe, Kamera, Zeit.
 */
public final class Scene {
    /** Additiv, hinter Bloecken verdeckt. */
    public Renderer3D glow;
    /** Additiv, durch Waende. */
    public Renderer3D xray;
    /** Normal gemischt, mit Tiefe. */
    public Renderer3D solid;

    public int color;
    public Vec3d eye;
    public double t;
    public float td;

    private static final double TAU = Math.PI * 2;
    private static final Vec3d UP = new Vec3d(0, 1, 0);

    // ================================================================== Helfer

    public double near(Vec3d p) {
        return MathHelper.clamp((eye.distanceTo(p) - 0.7) / 1.0, 0, 1);
    }

    private static double hash(double x) {
        double s = Math.sin(x * 12.9898) * 43758.5453;
        return s - Math.floor(s);
    }

    private static double smooth(double x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    private Color white(int a) {
        return Tint.of(0xFFFFFF, a);
    }

    private Color col(int a) {
        return Tint.of(color, a);
    }

    // ================================================================== Schwebende Teilchen

    /**
     * Draht-Wuerfel und Lichtpunkte, die in der Luft um dich schweben. Sie haengen an der Welt (an
     * einem Raster), nicht an dir - laeufst du, ziehst du an ihnen vorbei.
     */
    public void ambient(Vec3d center) {
        double cell = 3.2;
        int cx = (int) Math.floor(center.x / cell), cy = (int) Math.floor(center.y / cell), cz = (int) Math.floor(center.z / cell);
        for (int x = -4; x <= 4; x++) {
            for (int y = -1; y <= 2; y++) {
                for (int z = -4; z <= 4; z++) {
                    int gx = cx + x, gy = cy + y, gz = cz + z;
                    double h = Sky.hash(gx, gy, gz);
                    if (h < 0.3) continue;
                    double h2 = Sky.hash(gx + 7, gy - 3, gz + 11), h3 = Sky.hash(gx - 5, gy + 9, gz - 2);
                    Vec3d p = new Vec3d((gx + h2) * cell + Math.sin(t * 0.35 + h * 20) * 0.6, (gy + h3) * cell + Math.sin(t * 0.25 + h2 * 20) * 0.4,
                        (gz + Sky.hash(gx, gy + 5, gz - 7)) * cell + Math.cos(t * 0.3 + h3 * 20) * 0.6);
                    double dist = p.distanceTo(center);
                    double life = 0.5 + 0.5 * Math.sin(t * 0.45 + h * 40);
                    int a = (int) (255 * life * MathHelper.clamp(1 - dist / 13, 0, 1) * near(p));
                    if (a <= 3) continue;
                    if (h < 0.55) {
                        double s = 0.08 + 0.1 * h2;
                        Draw.cube(glow, p, s, t * 0.6 + h * 9, t * 0.8 + h2 * 9, col(a / 10), white(a), glow);
                    } else {
                        Vec3d[] b = Draw.basis(eye, p);
                        Draw.glowDot(glow, p, b, 0.09 + 0.08 * h3, col(a / 3), col(0));
                        Draw.disc(glow, p, b[0], b[1], 0.025 + 0.02 * h3, 8, white(a), white(a / 3));
                    }
                }
            }
        }
    }

    // ================================================================== Spielerkoerper

    /** Ein Koerperteil: Quader in Blockmass (Fuesse bei 0, +z nach vorn, +x nach rechts) mit Drehpunkt. */
    private record Part(double x0, double y0, double z0, double x1, double y1, double z1, double px, double py, double pz, int kind) {}

    private static final Part[] PARTS = {
        new Part(-0.25, 0.75, -0.125, 0.25, 1.5, 0.125, 0, 0, 0, 0),         // Rumpf
        new Part(-0.25, 1.5, -0.25, 0.25, 2.0, 0.25, 0, 1.5, 0, 1),           // Kopf
        new Part(0.25, 0.75, -0.125, 0.5, 1.5, 0.125, 0.375, 1.375, 0, 2),    // rechter Arm
        new Part(-0.5, 0.75, -0.125, -0.25, 1.5, 0.125, -0.375, 1.375, 0, 3), // linker Arm
        new Part(0.0, 0.0, -0.125, 0.25, 0.75, 0.125, 0.125, 0.75, 0, 4),     // rechtes Bein
        new Part(-0.25, 0.0, -0.125, 0.0, 0.75, 0.125, -0.125, 0.75, 0, 5)    // linkes Bein
    };

    /** Zufaellige Punkte auf den Oberflaechen, einmal gewuerfelt: pro Teil (u, v, w, Phase, Tempo). */
    private static final double[][][] SURFACE = buildSurface();

    private static double[][][] buildSurface() {
        Random r = new Random(0x61177E);
        double[][][] out = new double[PARTS.length][][];
        for (int k = 0; k < PARTS.length; k++) {
            int n = k <= 1 ? 42 : 20;
            out[k] = new double[n][];
            for (int i = 0; i < n; i++) {
                double[] p = {r.nextDouble(), r.nextDouble(), r.nextDouble()};
                p[r.nextInt(3)] = r.nextBoolean() ? 0 : 1; // auf eine Flaeche legen
                out[k][i] = new double[] {p[0], p[1], p[2], r.nextDouble() * TAU, 1.5 + r.nextDouble() * 3};
            }
        }
        return out;
    }

    /** Pose eines Spielers fuer ein Bild. */
    private static final class Pose {
        Vec3d feet, right, fwd;
        double scale, headYaw, headPitch, rArm, lArm, rLeg, lLeg;
    }

    private Pose pose(LivingEntity e) {
        Pose p = new Pose();
        p.feet = e.getLerpedPos(td);
        double bodyYaw = MathHelper.lerpAngleDegrees(td, e.lastBodyYaw, e.bodyYaw);
        double headYaw = MathHelper.lerpAngleDegrees(td, e.lastHeadYaw, e.headYaw);
        double yaw = Math.toRadians(bodyYaw);
        p.fwd = new Vec3d(-Math.sin(yaw), 0, Math.cos(yaw));
        p.right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        p.scale = e.getHeight() / 1.8;
        p.headYaw = Math.toRadians(MathHelper.wrapDegrees(headYaw - bodyYaw));
        p.headPitch = Math.toRadians(e.getPitch(td));
        double pos = e.limbAnimator.getAnimationProgress(td), amp = Math.min(1, e.limbAnimator.getAmplitude(td));
        p.rArm = Math.cos(pos * 0.6662 + Math.PI) * amp;
        p.lArm = Math.cos(pos * 0.6662) * amp;
        p.rLeg = Math.cos(pos * 0.6662) * 1.4 * amp;
        p.lLeg = Math.cos(pos * 0.6662 + Math.PI) * 1.4 * amp;
        return p;
    }

    /** Punkt im Teil (Blockmass, lokal) in die Welt. */
    private static Vec3d world(Pose p, Part part, double x, double y, double z) {
        double qx = x - part.px(), qy = y - part.py(), qz = z - part.pz();
        switch (part.kind()) {
            case 1 -> {
                double c = Math.cos(p.headPitch), s = Math.sin(p.headPitch);
                double ny = qy * c + qz * s, nz = -qy * s + qz * c;
                qy = ny;
                qz = nz;
                double cy = Math.cos(-p.headYaw), sy = Math.sin(-p.headYaw);
                double nx = qx * cy + qz * sy;
                nz = -qx * sy + qz * cy;
                qx = nx;
                qz = nz;
            }
            case 2, 3, 4, 5 -> {
                double a = part.kind() == 2 ? p.rArm : part.kind() == 3 ? p.lArm : part.kind() == 4 ? p.rLeg : p.lLeg;
                double c = Math.cos(a), s = Math.sin(a);
                double ny = qy * c - qz * s, nz = qy * s + qz * c;
                qy = ny;
                qz = nz;
            }
            default -> {
            }
        }
        x = qx + part.px();
        y = qy + part.py();
        z = qz + part.pz();
        return p.feet.add(p.right.multiply(x * p.scale)).add(UP.multiply(y * p.scale)).add(p.fwd.multiply(z * p.scale));
    }

    /**
     * Glitzer-Chams: der Koerper wird silbrig ueberzogen (leicht aufgeblasene Quader, die sich mit
     * Armen, Beinen und Kopf bewegen), darauf funkeln kleine Sterne.
     */
    public void glitter(LivingEntity e) {
        Pose p = pose(e);
        int fill = Tint.mix(color, 0x5C5C66, 0.7);
        for (int k = 0; k < PARTS.length; k++) {
            Part part = PARTS[k];
            double g = 0.018;
            Vec3d[] v = new Vec3d[8];
            for (int i = 0; i < 8; i++) {
                double x = (i & 1) == 0 ? part.x0() - g : part.x1() + g;
                double y = (i & 2) == 0 ? part.y0() - g : part.y1() + g;
                double z = (i & 4) == 0 ? part.z0() - g : part.z1() + g;
                v[i] = world(p, part, x, y, z);
            }
            int[][] faces = {{0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}};
            for (int f = 0; f < 6; f++) {
                int shade = f == 3 ? 20 : f == 2 ? -30 : 0;
                Color c = Tint.of(Tint.mix(fill, shade > 0 ? 0xFFFFFF : 0x000000, Math.abs(shade) / 100.0), 215);
                Draw.quad(solid, v[faces[f][0]], v[faces[f][1]], v[faces[f][2]], v[faces[f][3]], c, c, c, c);
            }
            // Flimmernde Silberpunkte - jedes Bild neu gewuerfelt, wie Glitzer
            long frame = (long) (t * 24);
            int specks = k <= 1 ? 110 : 55;
            for (int i = 0; i < specks; i++) {
                double h1 = hash(k * 1000 + i + e.getId() * 7.13), h2 = hash(h1 * 91 + 3), h3 = hash(h2 * 57 + 11);
                int face = (int) (hash(h3 * 13) * 6);
                double x = part.x0() + (part.x1() - part.x0()) * (face == 0 ? -0.04 : face == 1 ? 1.04 : h1);
                double y = part.y0() + (part.y1() - part.y0()) * (face == 2 ? -0.04 : face == 3 ? 1.04 : h2);
                double z = part.z0() + (part.z1() - part.z0()) * (face == 4 ? -0.04 : face == 5 ? 1.04 : h3);
                double flick = hash(i * 3.7 + frame + k * 17);
                if (flick < 0.3) continue;
                Vec3d w = world(p, part, x, y, z);
                Vec3d[] bb = Draw.basis(eye, w);
                Draw.billboard(glow, w, bb, (0.01 + 0.01 * flick) * p.scale, white((int) (255 * flick)));
            }
            for (double[] s : SURFACE[k]) {
                double tw = Math.pow(Math.max(0, Math.sin(t * s[4] + s[3])), 3);
                if (tw < 0.05) continue;
                double x = part.x0() - 0.03 + (part.x1() - part.x0() + 0.06) * s[0];
                double y = part.y0() - 0.03 + (part.y1() - part.y0() + 0.06) * s[1];
                double z = part.z0() - 0.03 + (part.z1() - part.z0() + 0.06) * s[2];
                Vec3d w = world(p, part, x, y, z);
                Draw.sparkle(glow, w, Draw.basis(eye, w), 0.1 * p.scale * (0.5 + tw), white((int) (255 * tw)));
            }
        }
    }

    // ================================================================== Ziel

    /** Ziel-Markierung: gestrichelte Ringe, die sich drehen, und drei Geister mit Schweif - durch Waende. */
    public void target(Entity e, double fade) {
        Vec3d base = e.getLerpedPos(td);
        double h = e.getHeight(), w = e.getWidth();
        Vec3d c = base.add(0, h * 0.55, 0);
        int a = (int) (255 * fade);
        double r = Math.max(w, h * 0.45) + 0.35;
        for (int k = 0; k < 3; k++) {
            Vec3d u = Draw.rotateY(new Vec3d(1, 0, 0), t * (0.6 + k * 0.3) + k * 2.1);
            Vec3d v = Draw.rotateY(Draw.rotateX(new Vec3d(0, 0, 1), 0.3 + k * 0.55 + Math.sin(t * 0.7 + k) * 0.2), t * (0.6 + k * 0.3) + k * 2.1);
            double spin = t * (1.4 + k * 0.4) * (k % 2 == 0 ? 1 : -1);
            Draw.ring(xray, c, u, v, r - 0.035, r, 1, 72, (ang, inner) -> col(inner ? a / 2 : a),
                ang -> ((ang + spin) % (TAU / 3) + TAU / 3) % (TAU / 3) < TAU / 3 * 0.62);
        }
        for (int k = 0; k < 3; k++) {
            Vec3d u = Draw.rotateY(new Vec3d(1, 0, 0), k * TAU / 3);
            Vec3d v = Draw.rotateY(Draw.rotateX(new Vec3d(0, 0, 1), 0.5 + k * 0.4), k * TAU / 3);
            double orbit = r + 0.2;
            for (int i = 0; i < 22; i++) {
                double tau = t - i * 0.02;
                double ang = tau * 3.2 + k * TAU / 3;
                Vec3d p = c.add(u.multiply(Math.cos(ang) * orbit)).add(v.multiply(Math.sin(ang) * orbit)).add(0, Math.sin(tau * 2 + k) * 0.15, 0);
                double f = 1 - i / 22.0;
                Vec3d[] b = Draw.basis(eye, p);
                Draw.glowDot(xray, p, b, 0.16 * f + 0.02, col((int) (a * 0.45 * f)), col(0));
                if (i == 0) Draw.disc(xray, p, b[0], b[1], 0.045, 10, white(a), col(a));
            }
        }
    }

    // ================================================================== Cosmetics

    /** China-Hut: durchscheinender Kegel mit hellem Rand. */
    public void chinaHat(Vec3d headTop) {
        Vec3d apex = headTop.add(0, 0.34, 0);
        Vec3d rim = headTop.add(0, 0.03, 0);
        int seg = 48;
        for (int i = 0; i < seg; i++) {
            double a0 = TAU * i / seg, a1 = TAU * (i + 1) / seg;
            Vec3d r0 = rim.add(Math.cos(a0) * 0.6, 0, Math.sin(a0) * 0.6), r1 = rim.add(Math.cos(a1) * 0.6, 0, Math.sin(a1) * 0.6);
            Draw.tri(solid, apex, r0, r1, Tint.of(Tint.lighten(color, 0.35), 150), Tint.of(color, 110), Tint.of(color, 110));
            Draw.tri(glow, apex, r0, r1, white(60), col(25), col(25));
            Draw.line(glow, r0, r1, white(230), white(230));
        }
    }

    /** Fluegel: je Seite drei schlanke, durchscheinende Klingen mit weissem Rand, die langsam schlagen. */
    public void wings(Vec3d shoulder, Vec3d right, Vec3d fwd) {
        Vec3d back = fwd.multiply(-1);
        double flap = 0.18 + 0.12 * Math.sin(t * 2.2);
        double[][] blades = {{1.05, 1.45, 0.34}, {0.6, 1.35, 0.32}, {0.15, 1.1, 0.28}, {-0.3, 0.8, 0.22}}; // Winkel, Laenge, Breite
        for (int side = -1; side <= 1; side += 2) {
            Vec3d out = right.multiply(side);
            Vec3d root = shoulder.add(out.multiply(0.08)).add(back.multiply(0.02));
            for (double[] bl : blades) {
                double ang = bl[0] + 0.08 * Math.sin(t * 2.2 + bl[0]);
                Vec3d d = out.multiply(Math.cos(ang)).add(UP.multiply(Math.sin(ang)));
                d = d.multiply(Math.cos(flap)).add(back.multiply(Math.sin(flap))).normalize();
                Vec3d n = d.crossProduct(back).normalize();
                if (n.y > 0) n = n.multiply(-1);
                Vec3d tip = root.add(d.multiply(bl[1]));
                Vec3d rootLow = root.add(n.multiply(bl[2] * 0.6));
                Vec3d tipLow = root.add(d.multiply(bl[1] * 0.78)).add(n.multiply(bl[2]));
                Color fill = Tint.of(Tint.lighten(color, 0.6), 80);
                Draw.quad(solid, root, tip, tipLow, rootLow, fill, fill, fill, fill);
                Draw.quad(glow, root, tip, tipLow, rootLow, white(30), white(45), white(20), white(15));
                Draw.line(glow, root, tip, white(240), white(200));
                Draw.line(glow, tip, tipLow, white(200), white(200));
                Draw.line(glow, tipLow, rootLow, white(200), white(160));
            }
        }
    }

    // ================================================================== Momente

    /** Sprung-/Landering: feines Leuchtband, das sich ausbreitet. */
    public void jumpRing(Vec3d pos, double radius, double p) {
        int a = (int) (230 * Math.pow(1 - p, 1.3));
        Draw.ringFlat(glow, pos, radius * 0.86, radius, 64, col(0), col(a));
        Draw.ringFlat(glow, pos, radius * 0.97, radius * 1.02, 64, white(a), white(a));
        Draw.disc(glow, pos, new Vec3d(1, 0, 0), new Vec3d(0, 0, 1), radius * 0.86, 40, col(a / 10), col(a / 5));
    }

    /** Ein Glitzerteilchen (Treffer, Totem). */
    public void sparkleBit(Vec3d p, double size, double lifeF, boolean star) {
        int a = (int) (255 * Math.min(1, lifeF * 1.5));
        Vec3d[] b = Draw.basis(eye, p);
        if (star) Draw.sparkle(glow, p, b, size * (0.4 + 0.6 * lifeF), white(a));
        Draw.glowDot(glow, p, b, size * 0.6, col(a / 2), col(0));
    }

    /** Punkte eines stehenden Koerpers fuer die Kill-Animation. */
    private static final double[][] BODY = buildBody();

    private static double[][] buildBody() {
        List<double[]> pts = new ArrayList<>();
        for (Part part : PARTS) {
            double cell = 0.125;
            int nx = (int) Math.round((part.x1() - part.x0()) / cell), ny = (int) Math.round((part.y1() - part.y0()) / cell), nz = (int) Math.round((part.z1() - part.z0()) / cell);
            for (int i = 0; i < nx; i++) for (int j = 0; j < ny; j++) for (int k = 0; k < nz; k++) {
                if (i == 0 || j == 0 || k == 0 || i == nx - 1 || j == ny - 1 || k == nz - 1) {
                    pts.add(new double[] {part.x0() + (i + 0.5) * cell, part.y0() + (j + 0.5) * cell, part.z0() + (k + 0.5) * cell});
                }
            }
        }
        return pts.toArray(new double[0][]);
    }

    /** Kill: der Koerper zerfaellt in Glitzer, der aufsteigt; ein Ring laeuft ueber den Boden, ein Lichtstrahl steigt. */
    public void kill(Vec3d feet, double yawDeg, double scale, double seed, double p) {
        double yaw = Math.toRadians(yawDeg);
        double c = Math.cos(yaw), s = Math.sin(yaw);
        for (int i = 0; i < BODY.length; i++) {
            double h = hash(seed + i * 1.31);
            double q = Math.max(0, p - 0.08) / 0.92;
            double[] b = BODY[i];
            double x = b[0] * c - b[2] * s, z = b[0] * s + b[2] * c;
            Vec3d home = feet.add(x * scale, b[1] * scale, z * scale);
            Vec3d drift = new Vec3d(hash(h * 3) - 0.5, 0, hash(h * 7) - 0.5).multiply(q * 1.6);
            Vec3d pos = home.add(drift).add(0, q * q * (1.5 + 2.5 * h), 0);
            double tw = 0.5 + 0.5 * Math.sin(t * (4 + 4 * h) + h * 20);
            int a = (int) (255 * (1 - smooth((q - 0.4) / 0.6)) * (0.4 + 0.6 * tw));
            if (a <= 3) continue;
            Vec3d[] bb = Draw.basis(eye, pos);
            if (h > 0.6) Draw.sparkle(glow, pos, bb, 0.09 * scale, white(a));
            else Draw.disc(glow, pos, bb[0], bb[1], 0.025 * scale, 6, white(a), col(a / 2));
        }
        double rr = 0.3 + 4 * smooth(p / 0.6);
        int ra = (int) (220 * (1 - smooth(p)));
        Draw.ringFlat(glow, feet.add(0, 0.03, 0), rr * 0.9, rr, 64, col(0), col(ra));
        Draw.ringFlat(glow, feet.add(0, 0.03, 0), rr * 0.98, rr * 1.01, 64, white(ra), white(ra));
        int pa = (int) (55 * (1 - smooth(p)));
        for (int i = 0; i < 20; i++) {
            double a0 = TAU * i / 20, a1 = TAU * (i + 1) / 20;
            Vec3d b0 = feet.add(Math.cos(a0) * 0.28, 0, Math.sin(a0) * 0.28), b1 = feet.add(Math.cos(a1) * 0.28, 0, Math.sin(a1) * 0.28);
            int al = (int) (pa * near(b0.add(0, 1, 0)));
            Draw.quad(glow, b0, b0.add(0, 12, 0), b1.add(0, 12, 0), b1, col(al), col(0), col(0), col(al));
        }
    }

    /** Totem-Pop: zwei goldene Ringe wachsen um die Person (waagrecht und zur Kamera). */
    public void totem(Vec3d feet, double height, double p) {
        int gold = Tint.mix(color, 0xFFD24A, 0.65);
        Vec3d mid = feet.add(0, height * 0.55, 0);
        double r = 0.35 + 1.9 * smooth(p / 0.7);
        int a = (int) (240 * (1 - smooth(p)) * Math.max(0.3, near(mid)));
        Draw.ringFlat(glow, mid, r * 0.9, r, 64, Tint.of(gold, 0), Tint.of(gold, a));
        Draw.ringFlat(glow, feet.add(0, 0.03, 0), r * 1.1, r * 1.16, 64, white(a), white(a));
        Vec3d[] b = Draw.basis(eye, mid);
        Draw.ring(glow, mid, b[0], b[1], r * 0.93, r, 1, 64, (ang, inner) -> Tint.of(gold, inner ? a / 3 : a), null);
        if (p < 0.25) Draw.glowDot(glow, mid, b, 0.4 + p * 3, Tint.of(gold, (int) (200 * (1 - p / 0.25) * near(mid))), Tint.of(gold, 0));
    }
}

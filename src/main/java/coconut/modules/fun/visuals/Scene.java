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
 * Alles, was an Spielern haengt: Chams, Ziel-Markierung, Totem-Aura, Cosmetics und Momente
 * (Sprung, Treffer, Kill, Totem-Pop) - je nach Theme anders.
 */
public final class Scene {
    /** Additiv, hinter Bloecken verdeckt. */
    public Renderer3D glow;
    /** Additiv, durch Waende. */
    public Renderer3D xray;
    /** Normal gemischt, mit Tiefe. */
    public Renderer3D solid;

    public Theme theme;
    public int primary;
    public int secondary;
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

    private static Color white(int a) {
        return Tint.of(0xFFFFFF, a);
    }

    private Color prim(int a) {
        return Tint.of(primary, a);
    }

    private Color sec(int a) {
        return Tint.of(secondary, a);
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

    private static final int[][] FACES = {{0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}};
    private static final int[][] EDGES = {{0, 1}, {1, 3}, {3, 2}, {2, 0}, {4, 5}, {5, 7}, {7, 6}, {6, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};

    /** Glitzer: zufaellige Punkte auf den Oberflaechen, einmal gewuerfelt (u, v, w, Phase, Tempo). */
    private static final double[][][] SURFACE = buildSurface();

    private static double[][][] buildSurface() {
        Random r = new Random(0x61177E);
        double[][][] out = new double[PARTS.length][][];
        for (int k = 0; k < PARTS.length; k++) {
            int n = k <= 1 ? 42 : 20;
            out[k] = new double[n][];
            for (int i = 0; i < n; i++) {
                double[] p = {r.nextDouble(), r.nextDouble(), r.nextDouble()};
                p[r.nextInt(3)] = r.nextBoolean() ? 0 : 1;
                out[k][i] = new double[] {p[0], p[1], p[2], r.nextDouble() * TAU, 1.5 + r.nextDouble() * 3};
            }
        }
        return out;
    }

    private static final class Pose {
        Vec3d feet, right, fwd;
        double scale, headYaw, headPitch, rArm, lArm, rLeg, lLeg;
    }

    private Pose pose(Entity e) {
        Pose p = new Pose();
        p.feet = e.getLerpedPos(td);
        p.scale = e.getHeight() / 1.8;
        if (!(e instanceof LivingEntity l)) {
            double yaw = Math.toRadians(e.getYaw(td));
            p.fwd = new Vec3d(-Math.sin(yaw), 0, Math.cos(yaw));
            p.right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
            return p;
        }
        double bodyYaw = MathHelper.lerpAngleDegrees(td, l.lastBodyYaw, l.bodyYaw);
        double headYaw = MathHelper.lerpAngleDegrees(td, l.lastHeadYaw, l.headYaw);
        double yaw = Math.toRadians(bodyYaw);
        p.fwd = new Vec3d(-Math.sin(yaw), 0, Math.cos(yaw));
        p.right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        p.headYaw = Math.toRadians(MathHelper.wrapDegrees(headYaw - bodyYaw));
        p.headPitch = Math.toRadians(l.getPitch(td));
        double pos = l.limbAnimator.getAnimationProgress(td), amp = Math.min(1, l.limbAnimator.getAmplitude(td));
        p.rArm = Math.cos(pos * 0.6662 + Math.PI) * amp;
        p.lArm = Math.cos(pos * 0.6662) * amp;
        p.rLeg = Math.cos(pos * 0.6662) * 1.4 * amp;
        p.lLeg = Math.cos(pos * 0.6662 + Math.PI) * 1.4 * amp;
        return p;
    }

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
        return p.feet.add(p.right.multiply((qx + part.px()) * p.scale)).add(UP.multiply((qy + part.py()) * p.scale)).add(p.fwd.multiply((qz + part.pz()) * p.scale));
    }

    private static Vec3d[] corners(Pose p, Part part, double grow) {
        Vec3d[] v = new Vec3d[8];
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? part.x0() - grow : part.x1() + grow;
            double y = (i & 2) == 0 ? part.y0() - grow : part.y1() + grow;
            double z = (i & 4) == 0 ? part.z0() - grow : part.z1() + grow;
            v[i] = world(p, part, x, y, z);
        }
        return v;
    }

    private static void boxFill(Renderer3D r, Vec3d[] v, Color c, int shade) {
        for (int f = 0; f < 6; f++) {
            Color k = f == 3 ? Draw.brighter(c, shade) : f == 2 ? Draw.darker(c, shade) : c;
            Draw.quad(r, v[FACES[f][0]], v[FACES[f][1]], v[FACES[f][2]], v[FACES[f][3]], k, k, k, k);
        }
    }

    private static void boxEdges(Renderer3D r, Vec3d[] v, Color c) {
        for (int[] e : EDGES) Draw.line(r, v[e[0]], v[e[1]], c, c);
    }

    // ================================================================== Chams

    /** Ein weicher Koerperabschnitt: von a nach b mit Radius r. */
    private record Seg(Vec3d a, Vec3d b, double r) {}

    /** Der Koerper als runde Abschnitte (Rumpf, Kopf, Arme, Beine), die sich mit der Pose bewegen. */
    private List<Seg> segments(Pose p) {
        List<Seg> out = new ArrayList<>();
        Part torso = PARTS[0], head = PARTS[1];
        out.add(new Seg(world(p, torso, 0, 1.42, 0), world(p, torso, 0, 0.82, 0), 0.2 * p.scale));
        Vec3d hc = world(p, head, 0, 1.75, 0);
        out.add(new Seg(hc, hc, 0.25 * p.scale));
        for (int k = 2; k <= 5; k++) {
            Part limb = PARTS[k];
            double cx = (limb.x0() + limb.x1()) / 2;
            out.add(new Seg(world(p, limb, cx, limb.y1() - 0.08, 0), world(p, limb, cx, limb.y0() + 0.06, 0), (k <= 3 ? 0.1 : 0.115) * p.scale));
        }
        return out;
    }

    /** Weiche Leuchtfuellung eines Abschnitts: viele sanfte Lichtpunkte entlang der Achse. */
    private void softSeg(Renderer3D r, Seg s, int col, int alpha, double spread) {
        double len = s.a().distanceTo(s.b());
        int n = Math.max(1, (int) Math.ceil(len / (s.r() * 0.7)));
        for (int i = 0; i <= n; i++) {
            Vec3d q = s.a().lerp(s.b(), n == 0 ? 0 : i / (double) n);
            Vec3d[] b = Draw.basis(eye, q);
            Draw.glowDot(r, q, b, s.r() * spread, Tint.of(col, alpha), Tint.of(col, 0));
        }
    }

    /** Chams an einem Spieler - je Theme, alles rund und weich. */
    public void chams(LivingEntity e) {
        Pose p = pose(e);
        List<Seg> segs = segments(p);
        double f = near(p.feet.add(0, 1, 0));
        if (f <= 0) return;
        switch (theme.chams) {
            case GLITTER -> glitter(e, segs, f);
            case SKELETON -> skeleton(segs, f);
            case HOLOGRAM -> {
                for (Seg sg : segs) {
                    softSeg(glow, sg, primary, (int) (70 * f), 2.4);
                    softSeg(glow, sg, Tint.lighten(primary, 0.6), (int) (90 * f), 1.0);
                }
                double y = p.feet.y + ((t * 0.7) % 1.0) * 2 * p.scale;
                Draw.ringFlat(glow, new Vec3d(p.feet.x, y, p.feet.z), 0.45, 0.5, 48, prim((int) (200 * f)), prim(0));
            }
            case GOLDEN -> {
                for (Seg sg : segs) {
                    softSeg(glow, sg, primary, (int) (110 * f), 2.6);
                    softSeg(glow, sg, 0xFFFFFF, (int) (80 * f), 0.9);
                }
                for (int i = 0; i < 8; i++) {
                    double ph = (t * 0.8 + hash(i + e.getId())) % 1.0;
                    Vec3d q = p.feet.add((hash(i * 3.3) - 0.5) * 0.8, ph * 2.2 * p.scale, (hash(i * 7.1) - 0.5) * 0.8);
                    Draw.glowDot(glow, q, Draw.basis(eye, q), 0.08, white((int) (230 * (1 - ph) * f)), prim(0));
                }
            }
            case ICE -> {
                int ice = Tint.mix(secondary, 0xFFFFFF, 0.25);
                for (Seg sg : segs) {
                    softSeg(glow, sg, ice, (int) (90 * f), 2.3);
                    softSeg(glow, sg, 0xFFFFFF, (int) (70 * f), 0.8);
                }
            }
            case OUTLINE -> {
                for (Seg sg : segs) softSeg(glow, sg, 0xFFFFFF, (int) (55 * f), 2.8);
                for (Seg sg : segs) softSeg(glow, sg, 0xFFFFFF, (int) (40 * f), 1.1);
            }
        }
    }

    /** Glitzer: silbriger Nebelkoerper, darin flimmernde Punkte und funkelnde Sterne. */
    private void glitter(LivingEntity e, List<Seg> segs, double f) {
        long frame = (long) (t * 24);
        for (Seg sg : segs) softSeg(glow, sg, 0xB8B8C4, (int) (60 * f), 2.8);
        int k = 0;
        for (Seg sg : segs) {
            k++;
            int specks = sg.a() == sg.b() ? 60 : 50;
            for (int i = 0; i < specks; i++) {
                double h1 = hash(k * 1000 + i + e.getId() * 7.13), h2 = hash(h1 * 91 + 3), h3 = hash(h2 * 57 + 11), h4 = hash(h3 * 17 + 5);
                Vec3d axis = sg.a().lerp(sg.b(), h1);
                Vec3d dir = new Vec3d(h2 - 0.5, h3 - 0.5, h4 - 0.5);
                if (dir.lengthSquared() < 1e-4) continue;
                Vec3d q = axis.add(dir.normalize().multiply(sg.r() * Math.sqrt(hash(h4 * 29)) * 1.2));
                double flick = hash(i * 3.7 + frame + k * 17);
                if (flick < 0.35) continue;
                Vec3d[] b = Draw.basis(eye, q);
                if (flick > 0.97) Draw.sparkle(glow, q, b, 0.12, white((int) (255 * f)));
                else Draw.disc(glow, q, b[0], b[1], 0.012 + 0.012 * flick, 6, white((int) (255 * flick * f)), white((int) (80 * flick * f)));
            }
        }
    }

    /** Gold-Skelett: dunkler Nebelkoerper, leuchtende Knochen mit runden Gelenken. */
    private void skeleton(List<Seg> segs, double f) {
        for (Seg sg : segs) {
            double len = sg.a().distanceTo(sg.b());
            int n = Math.max(1, (int) Math.ceil(len / (sg.r() * 0.7)));
            for (int i = 0; i <= n; i++) {
                Vec3d q = sg.a().lerp(sg.b(), i / (double) n);
                Vec3d[] b = Draw.basis(eye, q);
                Draw.disc(solid, q, b[0], b[1], sg.r() * 1.5, 16, Tint.of(0x050302, (int) (200 * f)), Tint.of(0x050302, 0));
            }
        }
        Color bone = Tint.of(Tint.lighten(primary, 0.2), (int) (255 * f));
        for (Seg sg : segs) {
            if (sg.a() == sg.b()) {
                Vec3d[] b = Draw.basis(eye, sg.a());
                Draw.ring(glow, sg.a(), b[0], b[1], sg.r() * 0.8, sg.r() * 0.9, 1, 32, (ang, inner) -> bone, null);
                continue;
            }
            Draw.line(glow, sg.a(), sg.b(), bone, bone);
            for (Vec3d j : new Vec3d[] {sg.a(), sg.b(), sg.a().lerp(sg.b(), 0.5)}) {
                Draw.glowDot(glow, j, Draw.basis(eye, j), 0.07, bone, Draw.alpha(bone, 0));
            }
        }
        for (Seg sg : segs) softSeg(glow, sg, primary, (int) (35 * f), 2.6);
    }

    // ================================================================== Ziel

    public void target(Entity e, double fade) {
        int a = (int) (255 * fade);
        Vec3d base = e.getLerpedPos(td);
        double h = e.getHeight(), w = e.getWidth();
        Vec3d c = base.add(0, h * 0.55, 0);
        switch (theme.target) {
            case GHOSTS -> ghosts(c, Math.max(w, h * 0.45) + 0.35, a);
            case GIANT -> giant(e, a);
            case SPRING_RINGS -> springRings(c, Math.max(w, h * 0.5) + 0.9, a);
            case CARDS -> cards(base, h, w, a);
            case CROSSHAIR -> crosshair(c, h, a);
        }
    }

    private void ghosts(Vec3d c, double r, int a) {
        for (int k = 0; k < 3; k++) {
            Vec3d u = Draw.rotateY(new Vec3d(1, 0, 0), t * (0.6 + k * 0.3) + k * 2.1);
            Vec3d v = Draw.rotateY(Draw.rotateX(new Vec3d(0, 0, 1), 0.3 + k * 0.55 + Math.sin(t * 0.7 + k) * 0.2), t * (0.6 + k * 0.3) + k * 2.1);
            double spin = t * (1.4 + k * 0.4) * (k % 2 == 0 ? 1 : -1);
            Draw.ring(xray, c, u, v, r - 0.035, r, 1, 72, (ang, inner) -> prim(inner ? a / 2 : a),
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
                Draw.glowDot(xray, p, b, 0.16 * f + 0.02, prim((int) (a * 0.45 * f)), prim(0));
                if (i == 0) Draw.disc(xray, p, b[0], b[1], 0.045, 10, white(a), prim(a));
            }
        }
    }

    /** Riesen-Geist: das Ziel noch einmal, gut doppelt so gross, als weiche Leuchtfigur. */
    private void giant(Entity e, int a) {
        Pose p = pose(e);
        p.scale *= 2.2;
        for (Seg sg : segments(p)) {
            softSeg(xray, sg, primary, a / 5, 2.2);
            softSeg(xray, sg, Tint.lighten(primary, 0.5), a / 6, 0.9);
        }
    }

    /** Schwebende Ringscheiben (je drei Ringe), die das Ziel auf schiefen Bahnen umkreisen, dazu Funken. */
    private void springRings(Vec3d c, double r, int a) {
        for (int k = 0; k < 5; k++) {
            double ang = t * (0.9 + k * 0.12) + k * TAU / 5;
            double tilt = 0.4 + k * 0.5;
            Vec3d off = new Vec3d(Math.cos(ang) * r, Math.sin(ang * 1.3 + k) * 0.6, Math.sin(ang) * r);
            Vec3d p = c.add(Draw.rotateX(off, Math.sin(tilt) * 0.3));
            Vec3d n = p.subtract(c).normalize();
            Vec3d u = n.crossProduct(UP);
            if (u.lengthSquared() < 1e-4) u = new Vec3d(1, 0, 0);
            u = u.normalize();
            Vec3d v = n.crossProduct(u).normalize();
            u = Draw.rotateY(u, t * 2 + k).normalize();
            for (int ring = 0; ring < 3; ring++) {
                double rr = 0.18 + ring * 0.12;
                int ra = (int) (a * (1 - ring * 0.25));
                Draw.ring(xray, p, u, v, rr - 0.025, rr, 1, 40, (angle, inner) -> prim(inner ? ra / 3 : ra), null);
            }
            Draw.glowDot(glow, p, Draw.basis(eye, p), 0.5, prim(a / 5), prim(0));
        }
        for (int i = 0; i < 16; i++) {
            double ph = (t * 1.5 + hash(i)) % 1.0;
            Vec3d d = new Vec3d(hash(i * 3) - 0.5, hash(i * 5) - 0.3, hash(i * 7) - 0.5).normalize();
            Vec3d q = c.add(d.multiply(0.3 + ph * 1.6));
            Draw.sparkle(xray, q, Draw.basis(eye, q), 0.12, i % 2 == 0 ? sec((int) (a * (1 - ph))) : white((int) (a * (1 - ph))));
        }
    }

    /** Leuchtende Bluetenblaetter, die ums Ziel kreisen und sich wiegen, dazu weiche Ringe am Boden. */
    private void cards(Vec3d base, double h, double w, int a) {
        for (int k = 0; k < 7; k++) {
            double ang = t * 1.2 + k * TAU / 7;
            double r = w * 0.6 + 0.6;
            Vec3d p = base.add(Math.cos(ang) * r, h * (0.35 + 0.4 * (0.5 + 0.5 * Math.sin(t * 2 + k))), Math.sin(ang) * r);
            Vec3d out = new Vec3d(Math.cos(ang), 0, Math.sin(ang));
            Vec3d u = Draw.rotateY(out.crossProduct(UP).normalize(), Math.sin(t * 2.4 + k) * 0.7).multiply(0.13);
            Vec3d v = Draw.rotateX(UP, Math.sin(t * 2 + k) * 0.5).multiply(0.32);
            int seg = 20;
            for (int i = 0; i < seg; i++) {
                double a0 = TAU * i / seg, a1 = TAU * (i + 1) / seg;
                Vec3d q0 = p.add(u.multiply(Math.cos(a0))).add(v.multiply(Math.sin(a0))), q1 = p.add(u.multiply(Math.cos(a1))).add(v.multiply(Math.sin(a1)));
                Draw.tri(xray, p, q0, q1, white((int) (a * 0.5)), prim((int) (a * 0.35)), prim((int) (a * 0.35)));
                Draw.line(xray, q0, q1, prim(a), prim(a));
            }
            Draw.glowDot(xray, p, Draw.basis(eye, p), 0.35, prim(a / 6), prim(0));
        }
        for (int k = 0; k < 3; k++) {
            double r = w * 0.6 + 0.5 + k * 0.25 + 0.06 * Math.sin(t * 3 + k);
            Draw.ringFlat(xray, base.add(0, 0.05 + k * 0.03, 0), r - 0.12, r, 56, prim(0), prim((int) (a * (0.7 - k * 0.2))));
        }
    }

    /** Rundes Visier vor der Brust: Kreis, vier Boegen, die sich drehen, Punkt in der Mitte - durch Waende. */
    private void crosshair(Vec3d c, double h, int a) {
        Vec3d[] b = Draw.basis(eye, c);
        double s = Math.max(0.35, h * 0.25) + 0.04 * Math.sin(t * 5);
        Draw.ring(xray, c, b[0], b[1], s * 0.93, s, 1, 64, (ang, inner) -> white(inner ? a / 2 : a), null);
        double spin = t * 1.8;
        Draw.ring(xray, c, b[0], b[1], s * 1.18, s * 1.28, 1, 64, (ang, inner) -> prim(inner ? a / 2 : a),
            ang -> ((ang + spin) % (TAU / 4) + TAU / 4) % (TAU / 4) < TAU / 4 * 0.45);
        Draw.disc(xray, c, b[0], b[1], s * 0.12, 16, white(a), prim(a / 2));
        Draw.glowDot(xray, c, b, s * 1.8, prim(a / 5), prim(0));
    }

    // ================================================================== Totem-Aura

    /** Ein Totem-Teilchen: kleines Quadrat, das an der Welt haengt - so entsteht die Spur. */
    public static final class Speck {
        public Vec3d pos, prev, vel;
        public double size, spin, rot;
        public int color, life, maxLife;
    }

    /** Pro Tick neue Teilchen auf drei Spiralarmen um den Spieler. */
    public void emitAura(List<Speck> specks, Random random, Vec3d feet, double height, double time, int count) {
        for (int i = 0; i < count; i++) {
            int arm = i % 3;
            double ang = time * 4.2 + arm * TAU / 3 + random.nextDouble() * 0.25;
            double y = height * (0.15 + 0.75 * (0.5 + 0.5 * Math.sin(time * 1.7 + arm * 2.1)));
            double r = 0.75 + random.nextDouble() * 0.2;
            Speck s = new Speck();
            s.pos = feet.add(Math.cos(ang) * r, y, Math.sin(ang) * r);
            s.prev = s.pos;
            Vec3d tangent = new Vec3d(-Math.sin(ang), 0, Math.cos(ang));
            s.vel = tangent.multiply(0.02).add(Math.cos(ang) * 0.008, 0.004 + random.nextDouble() * 0.012, Math.sin(ang) * 0.008);
            s.size = 0.045 + random.nextDouble() * 0.045;
            s.rot = random.nextDouble() * TAU;
            s.spin = (random.nextDouble() - 0.5) * 0.3;
            double pick = random.nextDouble();
            s.color = pick < 0.45 ? primary : pick < 0.75 ? secondary : Tint.lighten(primary, 0.6);
            s.maxLife = s.life = 28 + random.nextInt(22);
            specks.add(s);
        }
    }

    /** Totem-Teilchen zeichnen: weicher Lichtpunkt mit hellem Kern - kein hartes Quadrat. */
    public void drawSpeck(Speck s) {
        Vec3d p = s.prev.lerp(s.pos, td);
        double lifeF = s.life / (double) s.maxLife;
        double close = MathHelper.clamp((eye.distanceTo(p) - 1.3) / 1.5, 0, 1);
        int a = (int) (255 * Math.min(1, lifeF * 2.2) * close);
        if (a <= 3) return;
        Vec3d[] b = Draw.basis(eye, p);
        double size = s.size * (0.6 + 0.4 * lifeF);
        Draw.glowDot(glow, p, b, size * 3.2, Tint.of(s.color, a / 4), Tint.of(s.color, 0));
        Draw.glowDot(glow, p, b, size * 1.1, Tint.of(Tint.lighten(s.color, 0.5), a), Tint.of(s.color, a / 5));
    }

    /**
     * Schleier: drei weiche, breite Seidenbaender, die um deine Spur kreisen und hinter dir
     * herwehen. {@code path} ist dein Weg der letzten Sekunde (aelteste zuerst, neueste zuletzt).
     */
    public void veils(List<Vec3d> path, double height) {
        int n = path.size();
        if (n < 3) return;
        for (int k = 0; k < 3; k++) {
            Vec3d prevLo = null, prevHi = null;
            Color prevC = null, prevE = null;
            for (int i = 0; i < n; i++) {
                double f = i / (double) (n - 1);
                double ang = t * 2.2 + k * TAU / 3 - (1 - f) * 2.6;
                double r = 0.65 + 0.25 * Math.sin(t * 1.3 + k * 2 + f * 3);
                double y = height * (0.35 + 0.25 * Math.sin(t * 1.1 + k * 2.4 - f * 2));
                double w = 0.35 + 0.35 * f;
                Vec3d c = path.get(i).add(Math.cos(ang) * r, y, Math.sin(ang) * r);
                Vec3d lo = c.add(0, -w, 0), hi = c.add(0, w, 0);
                double fade = Math.sin(Math.PI * f) * (0.4 + 0.6 * f) * near(c);
                int col = k == 1 ? secondary : primary;
                Color mid = Tint.of(Tint.lighten(col, 0.25), (int) (90 * fade));
                Color edge = Tint.of(col, 0);
                if (prevLo != null) {
                    Vec3d prevMid = prevLo.lerp(prevHi, 0.5), cMid = lo.lerp(hi, 0.5);
                    Draw.quad(glow, prevLo, prevMid, cMid, lo, prevE, prevC, mid, edge);
                    Draw.quad(glow, prevMid, prevHi, hi, cMid, prevC, prevE, edge, mid);
                }
                prevLo = lo;
                prevHi = hi;
                prevC = mid;
                prevE = edge;
            }
        }
    }

    // ================================================================== Cosmetics

    /** China-Hut: breiter, flacher Kegel, durchscheinend in der Farbe, heller Rand und Leuchtstreifen. */
    public void chinaHat(Vec3d headTop, double yaw) {
        Vec3d apex = headTop.add(0, 0.36, 0);
        Vec3d rim = headTop.add(0, 0.02, 0);
        double rr = 0.78;
        int seg = 56;
        for (int i = 0; i < seg; i++) {
            double a0 = TAU * i / seg + yaw, a1 = TAU * (i + 1) / seg + yaw;
            Vec3d r0 = rim.add(Math.cos(a0) * rr, 0, Math.sin(a0) * rr), r1 = rim.add(Math.cos(a1) * rr, 0, Math.sin(a1) * rr);
            boolean stripe = i % 4 == 0;
            Draw.tri(solid, apex, r0, r1, Tint.of(Tint.lighten(primary, 0.45), 190), prim(stripe ? 200 : 150), prim(stripe ? 200 : 150));
            Draw.tri(glow, apex, r0, r1, white(90), prim(stripe ? 70 : 25), prim(stripe ? 70 : 25));
            Draw.line(glow, r0, r1, white(255), white(255));
            if (stripe) Draw.line(glow, apex, r0, white(150), prim(80));
        }
        Draw.ringFlat(glow, rim, rr, rr + 0.12, seg, prim(120), prim(0));
        Draw.glowDot(glow, apex, Draw.basis(eye, apex), 0.35, white(120), prim(0));
    }

    /**
     * Engelsfluegel: je Seite drei grosse, runde Federflaechen (oben gross, dann mittel, unten klein),
     * durchscheinend weiss mit hellem Rand und weichem Schein, die langsam schlagen.
     */
    public void wings(Vec3d shoulder, Vec3d right, Vec3d fwd) {
        Vec3d back = fwd.multiply(-1);
        double flap = 0.25 + 0.2 * Math.sin(t * 2.0);
        // Winkel (nach oben), Laenge, Breite
        double[][] lobes = {{0.75, 1.35, 0.55}, {0.2, 1.15, 0.45}, {-0.35, 0.85, 0.35}};
        for (int side = -1; side <= 1; side += 2) {
            Vec3d out = right.multiply(side);
            Vec3d root = shoulder.add(out.multiply(0.1)).add(back.multiply(0.06));
            for (double[] lobe : lobes) {
                double ang = lobe[0] + 0.06 * Math.sin(t * 2.0 + lobe[0] * 3);
                Vec3d d = out.multiply(Math.cos(ang)).add(UP.multiply(Math.sin(ang)));
                d = d.multiply(Math.cos(flap)).add(back.multiply(Math.sin(flap))).normalize();
                Vec3d n = d.crossProduct(back).normalize();
                if (n.dotProduct(UP) < 0) n = n.multiply(-1);
                // Umriss: Tropfenform von der Wurzel zur Spitze
                int pts = 18;
                Vec3d[] edge = new Vec3d[pts + 1];
                for (int i = 0; i <= pts; i++) {
                    double f = i / (double) pts;
                    double along = lobe[1] * (0.5 - 0.5 * Math.cos(Math.PI * f));
                    double width = lobe[2] * Math.sin(Math.PI * f) * (0.55 + 0.45 * f);
                    edge[i] = root.add(d.multiply(along)).add(n.multiply(width * 0.9)).add(back.multiply(0.02 * Math.sin(Math.PI * f)));
                }
                Vec3d[] edge2 = new Vec3d[pts + 1];
                for (int i = 0; i <= pts; i++) {
                    double f = i / (double) pts;
                    double along = lobe[1] * (0.5 - 0.5 * Math.cos(Math.PI * f));
                    double width = lobe[2] * Math.sin(Math.PI * f) * (0.35 + 0.2 * f);
                    edge2[i] = root.add(d.multiply(along)).subtract(n.multiply(width * 0.9));
                }
                Color fillIn = Tint.of(Tint.lighten(primary, 0.7), 60), fillOut = Tint.of(Tint.lighten(primary, 0.85), 95);
                for (int i = 0; i < pts; i++) {
                    Draw.quad(solid, edge2[i], edge[i], edge[i + 1], edge2[i + 1], fillIn, fillOut, fillOut, fillIn);
                    Draw.quad(glow, edge2[i], edge[i], edge[i + 1], edge2[i + 1], white(10), white(28), white(28), white(10));
                    Draw.line(glow, edge[i], edge[i + 1], white(235), white(235));
                    Draw.line(glow, edge2[i], edge2[i + 1], white(160), white(160));
                }
                // Feder-Adern
                for (int k = 1; k < 5; k++) {
                    int i = k * pts / 5;
                    Draw.line(glow, root, edge[i], white(70), white(20));
                }
            }
        }
        Draw.glowDot(glow, shoulder.add(back.multiply(0.3)), Draw.basis(eye, shoulder), 1.3, prim(45), prim(0));
    }

    /** Heiligenschein: doppelter Ring ueber dem Kopf mit kreisenden Lichtern. */
    public void halo(Vec3d headTop) {
        Vec3d c = headTop.add(0, 0.3 + 0.04 * Math.sin(t * 2.2), 0);
        Draw.ringFlat(glow, c, 0.24, 0.31, 48, prim(80), white(255));
        Draw.ringFlat(glow, c, 0.31, 0.45, 48, prim(200), prim(0));
        for (int i = 0; i < 6; i++) {
            double ang = t * 1.5 + TAU * i / 6;
            Vec3d q = c.add(Math.cos(ang) * 0.38, Math.sin(t * 3 + i) * 0.05, Math.sin(ang) * 0.38);
            Draw.glowDot(glow, q, Draw.basis(eye, q), 0.06, white(230), prim(0));
        }
    }

    // ================================================================== Momente

    public void jumpRing(Vec3d pos, double radius, double p) {
        int a = (int) (230 * Math.pow(1 - p, 1.3));
        Draw.ringFlat(glow, pos, radius * 0.8, radius, 72, prim(0), prim(a));
        Draw.ringFlat(glow, pos, radius * 0.97, radius * 1.02, 72, white(a), white(a));
    }

    public void sparkleBit(Vec3d p, double size, double lifeF, boolean star, int col) {
        int a = (int) (255 * Math.min(1, lifeF * 1.5));
        Vec3d[] b = Draw.basis(eye, p);
        if (star) Draw.sparkle(glow, p, b, size * (0.4 + 0.6 * lifeF), white(a));
        Draw.glowDot(glow, p, b, size * 0.6, Tint.of(col, a / 2), Tint.of(col, 0));
    }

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

    /** Kill: der Koerper zerfaellt in leuchtende Quadrate, die aufsteigen; Ring am Boden, schmaler Lichtstrahl. */
    public void kill(Vec3d feet, double yawDeg, double scale, double seed, double p) {
        double yaw = Math.toRadians(yawDeg);
        double c = Math.cos(yaw), s = Math.sin(yaw);
        for (int i = 0; i < BODY.length; i++) {
            double h = hash(seed + i * 1.31);
            double q = Math.max(0, p - 0.08) / 0.92;
            double[] b = BODY[i];
            double x = b[0] * c - b[2] * s, z = b[0] * s + b[2] * c;
            Vec3d home = feet.add(x * scale, b[1] * scale, z * scale);
            Vec3d drift = new Vec3d(hash(h * 3) - 0.5, 0, hash(h * 7) - 0.5).multiply(q * 2.2);
            Vec3d pos = home.add(drift).add(0, q * q * (1.5 + 3 * h), 0);
            int a = (int) (255 * (1 - smooth((q - 0.4) / 0.6)));
            if (a <= 3) continue;
            Vec3d[] bb = Draw.basis(eye, pos);
            int col = h < 0.5 ? primary : secondary;
            if (h > 0.75) Draw.sparkle(glow, pos, bb, 0.1 * scale, white(a));
            else Draw.glowDot(glow, pos, bb, 0.06 * scale, Tint.of(Tint.lighten(col, 0.3), a), Tint.of(col, 0));
        }
        double rr = 0.3 + 5 * smooth(p / 0.6);
        int ra = (int) (230 * (1 - smooth(p)));
        Draw.ringFlat(glow, feet.add(0, 0.03, 0), rr * 0.85, rr, 72, prim(0), prim(ra));
        Draw.ringFlat(glow, feet.add(0, 0.03, 0), rr * 0.98, rr * 1.01, 72, white(ra), white(ra));
        int pa = (int) (70 * (1 - smooth(p)));
        for (int i = 0; i < 20; i++) {
            double a0 = TAU * i / 20, a1 = TAU * (i + 1) / 20;
            Vec3d b0 = feet.add(Math.cos(a0) * 0.3, 0, Math.sin(a0) * 0.3), b1 = feet.add(Math.cos(a1) * 0.3, 0, Math.sin(a1) * 0.3);
            int al = (int) (pa * near(b0.add(0, 1, 0)));
            Draw.quad(glow, b0, b0.add(0, 14, 0), b1.add(0, 14, 0), b1, prim(al), prim(0), prim(0), prim(al));
        }
    }

    /** Totem-Pop: Ringe wachsen um die Person (waagrecht und zur Kamera). */
    public void totem(Vec3d feet, double height, double p) {
        Vec3d mid = feet.add(0, height * 0.55, 0);
        double r = 0.35 + 2.2 * smooth(p / 0.7);
        int a = (int) (240 * (1 - smooth(p)) * Math.max(0.3, near(mid)));
        Draw.ringFlat(glow, mid, r * 0.88, r, 72, prim(0), prim(a));
        Draw.ringFlat(glow, feet.add(0, 0.03, 0), r * 1.1, r * 1.16, 72, white(a), white(a));
        Vec3d[] b = Draw.basis(eye, mid);
        Draw.ring(glow, mid, b[0], b[1], r * 0.93, r, 1, 72, (ang, inner) -> sec(inner ? a / 3 : a), null);
        if (p < 0.25) Draw.glowDot(glow, mid, b, 0.4 + p * 4, prim((int) (200 * (1 - p / 0.25) * near(mid))), prim(0));
    }
}

package coconut.modules.fun.visuals;

import coconut.render.Renderer3D;
import coconut.util.render.color.Color;
import java.util.List;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Alle Effekte von Fun Visuals, je Design anders gezeichnet. Ein Fx-Objekt haelt, was ein Bild
 * braucht: die Renderer (Leuchten mit/ohne Tiefe, feste Flaechen, Abdunkeln), Farben, Design,
 * Kamera und Zeit.
 */
public final class Fx {
    /** Additiv, hinter Bloecken verdeckt. */
    public Renderer3D glow;
    /** Additiv, durch Waende. */
    public Renderer3D xray;
    /** Normal gemischt, mit Tiefe - Cape, Fluegel, dunkle Scheiben. */
    public Renderer3D solid;
    /** Normal gemischt, ohne Tiefe - das Abdunkeln der Welt. */
    public Renderer3D overlay;

    public Palette pal;
    public Design design;
    public Vec3d eye;
    public double t;
    public float td;

    private static final Vec3d UP = new Vec3d(0, 1, 0);
    private static final double TAU = Math.PI * 2;

    // ================================================================== Umgebung

    /** Die Welt abdunkeln (und leicht einfaerben): ein Schleier vor der Kamera, zum Rand hin dunkler. */
    public void dim(double strength, double yawDeg, double pitchDeg, double fovDeg, double aspect) {
        if (strength <= 0) return;
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        Vec3d f = new Vec3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        Vec3d r = f.crossProduct(UP).normalize();
        Vec3d u = r.crossProduct(f).normalize();
        double d = 0.2;
        double halfH = d * Math.tan(Math.toRadians(Math.min(170, fovDeg * 1.25)) / 2) * 1.3;
        double halfW = halfH * aspect;
        Vec3d c = eye.add(f.multiply(d));
        int n = 8;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double x0 = -1 + 2.0 * i / n, x1 = -1 + 2.0 * (i + 1) / n, y0 = -1 + 2.0 * j / n, y1 = -1 + 2.0 * (j + 1) / n;
                Draw.quad(overlay, at(c, r, u, halfW, halfH, x0, y0), at(c, r, u, halfW, halfH, x0, y1), at(c, r, u, halfW, halfH, x1, y1),
                    at(c, r, u, halfW, halfH, x1, y0), veil(strength, x0, y0), veil(strength, x0, y1), veil(strength, x1, y1), veil(strength, x1, y0));
            }
        }
    }

    private static Vec3d at(Vec3d c, Vec3d r, Vec3d u, double hw, double hh, double x, double y) {
        return c.add(r.multiply(x * hw)).add(u.multiply(y * hh));
    }

    private Color veil(double strength, double x, double y) {
        double edge = Math.min(1, (x * x + y * y) / 1.6);
        double a = strength * (0.8 + 0.35 * edge);
        return Palette.of(pal.dim, (int) (255 * Math.min(0.97, a)));
    }

    // ================================================================== Ringe (Sprung / Landung)

    public void jumpRing(Vec3d pos, double radius, double p, double spin) {
        int a = (int) (255 * Math.pow(1 - p, 1.4));
        switch (design) {
            case Cyber -> {
                shapeBand(glow, pos, radius, 0.2, 6, spin, a, spin);
                shapeBand(glow, pos, radius * 0.6, 0.12, 6, -spin * 1.7, a, spin + 0.5);
                if (p < 0.4) pillar(pos, radius, 6, spin, (int) (180 * (1 - p / 0.4)), 0.9);
            }
            case Inferno -> {
                shapeBand(glow, pos, radius, 0.18, 0, spin, a, spin);
                for (int i = 0; i < 36; i++) {
                    double ang = TAU * i / 36 + spin;
                    Vec3d b = pos.add(Math.cos(ang) * radius * 0.92, 0, Math.sin(ang) * radius * 0.92);
                    double h = (0.25 + 0.45 * flicker(i * 3.1, t)) * (1 - p) * (0.6 + radius * 0.2);
                    flame(glow, b, h, 0.09 + radius * 0.02, a);
                }
            }
            case Void -> {
                for (int k = 0; k < 3; k++) shapeBand(glow, pos, radius * (1 - k * 0.25), 0.05, 0, spin, (int) (a * (1 - k * 0.2)), spin + k * 0.2);
                Draw.disc(solid, pos.add(0, 0.005, 0), new Vec3d(1, 0, 0), new Vec3d(0, 0, 1), radius * 0.45, 32,
                    Palette.of(0x000000, (int) (a * 0.7)), Palette.of(0x000000, 0));
            }
            case Aurora -> {
                flowerBand(pos, radius, 0.16, spin, a);
                star(glow, pos.add(0, 0.01, 0), radius * 0.75, 5, spin, a);
                if (p < 0.4) pillar(pos, radius * 0.9, 0, spin, (int) (150 * (1 - p / 0.4)), 1.4);
            }
            case Synthwave -> {
                shapeBand(glow, pos, radius, 0.16, 4, spin * 0.5, a, spin);
                shapeBand(glow, pos, radius * 0.66, 0.1, 4, -spin * 0.5 + Math.PI / 4, a, spin + 0.4);
                if (p < 0.4) pillar(pos, radius, 4, spin * 0.5, (int) (170 * (1 - p / 0.4)), 0.8);
            }
        }
    }

    /** Druckwelle um einen Treffer: Ring, der zur Kamera zeigt. */
    public void shock(Vec3d pos, double radius, double p, double shift) {
        int a = (int) (255 * Math.pow(1 - p, 1.4));
        Vec3d[] b = Draw.basis(eye, pos);
        Draw.ring(glow, pos, b[0], b[1], radius * 0.8, radius, 1, 48, (ang, inner) -> pal.cycle(ang / TAU + shift, inner ? 0 : a), null);
        Draw.ring(glow, pos, b[0], b[1], radius * 0.55, radius * 0.8, 1, 48, (ang, inner) -> Palette.of(0xFFFFFF, inner ? 0 : a / 2), null);
        if (design == Design.Void) Draw.disc(solid, pos, b[0], b[1], radius * 0.4 * (1 - p), 24, Palette.of(0, (int) (a * 0.8)), Palette.of(0, 0));
    }

    /** Band entlang eines Vielecks ({@code sides} = 0: Kreis) auf dem Boden. */
    private void shapeBand(Renderer3D r, Vec3d c, double radius, double width, int sides, double rot, int a, double colorShift) {
        int seg = sides == 0 ? 64 : sides * 8;
        for (int i = 0; i < seg; i++) {
            double a0 = TAU * i / seg, a1 = TAU * (i + 1) / seg;
            double r0 = radius * shape(a0, sides, rot), r1 = radius * shape(a1, sides, rot);
            Vec3d d0 = new Vec3d(Math.cos(a0 + rot), 0, Math.sin(a0 + rot)), d1 = new Vec3d(Math.cos(a1 + rot), 0, Math.sin(a1 + rot));
            Color ci0 = pal.cycle(i / (double) seg + colorShift, a), ci1 = pal.cycle((i + 1) / (double) seg + colorShift, a);
            Draw.quad(r, c.add(d0.multiply(r0 * (1 - width))), c.add(d0.multiply(r0)), c.add(d1.multiply(r1)), c.add(d1.multiply(r1 * (1 - width))),
                Draw.alpha(ci0, a / 3), ci0, ci1, Draw.alpha(ci1, a / 3));
        }
    }

    /** Radiusfaktor eines regelmaessigen Vielecks am Winkel {@code ang} (relativ zur Drehung). */
    private static double shape(double ang, int sides, double rot) {
        if (sides == 0) return 1;
        double sector = TAU / sides;
        double local = ((ang % sector) + sector) % sector - sector / 2;
        return Math.cos(Math.PI / sides) / Math.cos(local);
    }

    private void flowerBand(Vec3d c, double radius, double width, double rot, int a) {
        int seg = 90;
        for (int i = 0; i < seg; i++) {
            double a0 = TAU * i / seg, a1 = TAU * (i + 1) / seg;
            double r0 = radius * (0.8 + 0.2 * Math.cos(5 * (a0 + rot))), r1 = radius * (0.8 + 0.2 * Math.cos(5 * (a1 + rot)));
            Vec3d d0 = new Vec3d(Math.cos(a0), 0, Math.sin(a0)), d1 = new Vec3d(Math.cos(a1), 0, Math.sin(a1));
            Color c0 = pal.cycle(i / (double) seg + rot, a), c1 = pal.cycle((i + 1) / (double) seg + rot, a);
            Draw.quad(glow, c.add(d0.multiply(r0 * (1 - width))), c.add(d0.multiply(r0)), c.add(d1.multiply(r1)), c.add(d1.multiply(r1 * (1 - width))),
                Draw.alpha(c0, 0), c0, c1, Draw.alpha(c1, 0));
        }
    }

    /** Stern aus Linien ({@code points} Zacken) auf dem Boden. */
    private void star(Renderer3D r, Vec3d c, double radius, int points, double rot, int a) {
        for (int i = 0; i < points; i++) {
            double a0 = rot + TAU * i / points, a1 = rot + TAU * ((i + 2) % points) / points;
            Draw.line(r, c.add(Math.cos(a0) * radius, 0, Math.sin(a0) * radius), c.add(Math.cos(a1) * radius, 0, Math.sin(a1) * radius),
                pal.cycle(i / (double) points, a), pal.cycle((i + 2) / (double) points, a));
        }
    }

    /** Lichtwand entlang der Form, nach oben verblassend. */
    private void pillar(Vec3d c, double radius, int sides, double rot, int a, double height) {
        int seg = sides == 0 ? 32 : sides * 4;
        for (int i = 0; i < seg; i++) {
            double a0 = TAU * i / seg, a1 = TAU * (i + 1) / seg;
            double r0 = radius * 0.97 * shape(a0, sides, rot), r1 = radius * 0.97 * shape(a1, sides, rot);
            Vec3d b0 = c.add(Math.cos(a0 + rot) * r0, 0, Math.sin(a0 + rot) * r0), b1 = c.add(Math.cos(a1 + rot) * r1, 0, Math.sin(a1 + rot) * r1);
            Draw.quad(glow, b0, b0.add(0, height, 0), b1.add(0, height, 0), b1,
                pal.cycle(i / (double) seg, a), pal.cycle(i / (double) seg, 0), pal.cycle((i + 1) / (double) seg, 0), pal.cycle((i + 1) / (double) seg, a));
        }
    }

    // ================================================================== Flammen & Helfer

    /** Flackernde Flamme (zur Kamera gedreht) mit Fuss bei {@code base}. */
    public void flame(Renderer3D r, Vec3d base, double height, double width, int a) {
        if (height <= 0.01 || a <= 0) return;
        Vec3d[] b = Draw.basis(eye, base.add(0, height / 2, 0));
        Vec3d side = new Vec3d(b[0].x, 0, b[0].z);
        if (side.lengthSquared() < 1e-4) side = new Vec3d(1, 0, 0);
        side = side.normalize().multiply(width);
        double sway = Math.sin(t * 9 + base.x * 3 + base.z * 2) * width * 0.6;
        Vec3d mid = base.add(0, height * 0.45, 0).add(side.multiply(sway / width * 0.4));
        Vec3d tip = base.add(0, height, 0).add(side.normalize().multiply(sway));
        Color hot = Palette.of(Palette.lighten(pal.secondary, 0.4), a), warm = Palette.of(pal.secondary, (int) (a * 0.8)), cool = Palette.of(pal.primary, 0);
        Draw.quad(r, base.subtract(side), mid.subtract(side.multiply(0.8)), mid.add(side.multiply(0.8)), base.add(side), hot, warm, warm, hot);
        Draw.quad(r, mid.subtract(side.multiply(0.8)), tip, tip, mid.add(side.multiply(0.8)), warm, cool, cool, warm);
    }

    private static double flicker(double seed, double t) {
        return 0.5 + 0.25 * Math.sin(t * 13 + seed) + 0.25 * Math.sin(t * 7.3 + seed * 1.7);
    }

    /** Pseudo-Zufall 0..1 aus einer Zahl - fuer Teilchen ohne eigenen Zustand. */
    private static double hash(double x) {
        double s = Math.sin(x * 12.9898) * 43758.5453;
        return s - Math.floor(s);
    }

    /** 0 an der Kamera, 1 ab gut einem Block. */
    public double near(Vec3d p) {
        return MathHelper.clamp((eye.distanceTo(p) - 0.7) / 1.0, 0, 1);
    }

    private void orb(Renderer3D r, Vec3d p, double size, Color c, int a) {
        Vec3d[] b = Draw.basis(eye, p);
        Draw.glowDot(r, p, b, size * 3, Draw.alpha(c, a / 3), Draw.alpha(c, 0));
        Draw.glowDot(r, p, b, size, Palette.of(0xFFFFFF, a), Draw.alpha(c, a));
    }

    // ================================================================== Spur

    public record Sample(Vec3d pos, double time) {}

    public void trail(List<Sample> pts, double life) {
        if (pts.size() < 2) return;
        for (int i = 0; i < pts.size() - 1; i++) {
            Sample s0 = pts.get(i), s1 = pts.get(i + 1);
            double age0 = 1 - Math.min(1, (t - s0.time()) / life), age1 = 1 - Math.min(1, (t - s1.time()) / life);
            double f0 = near(s0.pos().add(0, 0.8, 0)), f1 = near(s1.pos().add(0, 0.8, 0));
            int a0 = (int) (230 * age0 * f0), a1 = (int) (230 * age1 * f1);
            double u0 = s0.time() * 0.6, u1 = s1.time() * 0.6;
            switch (design) {
                case Cyber -> {
                    Vec3d lo0 = s0.pos().add(0, 0.05, 0), lo1 = s1.pos().add(0, 0.05, 0);
                    Vec3d m0 = s0.pos().add(0, 0.55, 0), m1 = s1.pos().add(0, 0.55, 0);
                    Vec3d h0 = s0.pos().add(0, 1.3, 0), h1 = s1.pos().add(0, 1.3, 0);
                    Draw.quad(glow, lo0, m0, m1, lo1, pal.cycle(u0, a0 / 3), pal.cycle(u0, a0), pal.cycle(u1, a1), pal.cycle(u1, a1 / 3));
                    Draw.quad(glow, m0, h0, h1, m1, pal.cycle(u0, a0), pal.cycle(u0 + 0.2, 0), pal.cycle(u1 + 0.2, 0), pal.cycle(u1, a1));
                    Draw.line(glow, m0, m1, Palette.of(0xFFFFFF, a0), Palette.of(0xFFFFFF, a1));
                    Draw.line(glow, lo0, lo1, pal.cycle(u0 + 0.5, a0), pal.cycle(u1 + 0.5, a1));
                }
                case Inferno -> {
                    Vec3d lo0 = s0.pos().add(0, 0.03, 0), lo1 = s1.pos().add(0, 0.03, 0);
                    Draw.quad(glow, lo0, lo0.add(0, 0.25, 0), lo1.add(0, 0.25, 0), lo1, Palette.of(pal.secondary, a0 / 2), Palette.of(pal.primary, 0),
                        Palette.of(pal.primary, 0), Palette.of(pal.secondary, a1 / 2));
                    double j = hash(s0.time() * 91.7);
                    Vec3d base = s0.pos().add((j - 0.5) * 0.3, 0.02, (hash(j * 7) - 0.5) * 0.3);
                    flame(glow, base, (0.35 + 0.55 * age0) * (0.6 + 0.4 * flicker(j * 20, t)), 0.12 * (0.4 + 0.6 * age0), a0);
                }
                case Void -> {
                    for (int k = 0; k < 3; k++) {
                        double h = hash(s0.time() * 131.3 + k * 17);
                        double drift = (t - s0.time()) * 0.35;
                        Vec3d p = s0.pos().add((hash(h * 3) - 0.5) * 0.7, 0.1 + h * 1.4 + drift, (hash(h * 5) - 0.5) * 0.7);
                        orb(glow, p, 0.025 + 0.03 * hash(h * 11), pal.cycle(h, 255), (int) (a0 * 0.9));
                    }
                    Draw.quad(solid, s0.pos().add(0, 0.02, 0), s0.pos().add(0, 0.9, 0), s1.pos().add(0, 0.9, 0), s1.pos().add(0, 0.02, 0),
                        Palette.of(0, a0 / 5), Palette.of(0, 0), Palette.of(0, 0), Palette.of(0, a1 / 5));
                }
                case Aurora -> {
                    Vec3d dir = s1.pos().subtract(s0.pos());
                    Vec3d n = new Vec3d(-dir.z, 0, dir.x);
                    if (n.lengthSquared() < 1e-6) n = new Vec3d(1, 0, 0);
                    n = n.normalize();
                    for (int k = 0; k < 2; k++) {
                        double ph0 = s0.time() * 7 + k * Math.PI, ph1 = s1.time() * 7 + k * Math.PI;
                        Vec3d c0 = s0.pos().add(0, 0.9 + Math.sin(ph0) * 0.35, 0).add(n.multiply(Math.cos(ph0) * 0.4));
                        Vec3d c1 = s1.pos().add(0, 0.9 + Math.sin(ph1) * 0.35, 0).add(n.multiply(Math.cos(ph1) * 0.4));
                        Color k0 = pal.cycle(u0 + k * 0.5, a0), k1 = pal.cycle(u1 + k * 0.5, a1);
                        Draw.quad(glow, c0.add(0, -0.06, 0), c0.add(0, 0.06, 0), c1.add(0, 0.06, 0), c1.add(0, -0.06, 0), k0, k0, k1, k1);
                        Draw.line(glow, c0, c1, Palette.of(0xFFFFFF, a0), Palette.of(0xFFFFFF, a1));
                    }
                }
                case Synthwave -> {
                    for (int k = 0; k < 5; k++) {
                        double y = 0.2 + k * 0.26;
                        Color c0 = pal.cycle(k / 5.0, a0), c1 = pal.cycle(k / 5.0, a1);
                        Draw.quad(glow, s0.pos().add(0, y, 0), s0.pos().add(0, y + 0.09, 0), s1.pos().add(0, y + 0.09, 0), s1.pos().add(0, y, 0), c0, c0, c1, c1);
                    }
                }
            }
        }
    }

    // ================================================================== Teilchen (Treffer)

    public enum Kind { CUBE, SPARK, EMBER, SHARD, FEATHER, PIXEL }

    public void bit(Kind kind, Vec3d p, Vec3d vel, double size, double lifeF, double rotX, double rotY, double color) {
        int a = (int) (255 * Math.min(1, lifeF * 1.6));
        switch (kind) {
            case SPARK -> {
                Draw.line(glow, p.subtract(vel.multiply(2.5)), p, pal.cycle(color, 0), Palette.of(0xFFFFFF, a));
                orb(glow, p, 0.02, pal.cycle(color, 255), a);
            }
            case CUBE -> {
                double s = size * (0.4 + 0.6 * lifeF);
                Draw.cube(glow, p, s, rotX, rotY, pal.cycle(color, (int) (a * 0.75)), Palette.of(0xFFFFFF, a), glow);
                Draw.glowDot(glow, p, Draw.basis(eye, p), s * 3, pal.cycle(color, a / 4), pal.cycle(color, 0));
            }
            case EMBER -> flame(glow, p, size * 3 * (0.4 + 0.6 * lifeF), size, a);
            case SHARD -> {
                double s = size * (0.5 + 0.5 * lifeF);
                Vec3d[] v = new Vec3d[4];
                Vec3d[] base = {new Vec3d(0, s * 1.6, 0), new Vec3d(s, -s * 0.5, 0), new Vec3d(-s * 0.5, -s * 0.5, s * 0.86), new Vec3d(-s * 0.5, -s * 0.5, -s * 0.86)};
                for (int i = 0; i < 4; i++) v[i] = p.add(Draw.rotateY(Draw.rotateX(base[i], rotX), rotY));
                Color fill = pal.cycle(color, (int) (a * 0.7)), edge = Palette.of(0xFFFFFF, a);
                int[][] faces = {{0, 1, 2}, {0, 2, 3}, {0, 3, 1}, {1, 3, 2}};
                for (int[] f : faces) Draw.tri(glow, v[f[0]], v[f[1]], v[f[2]], fill, fill, Draw.darker(fill, 50));
                for (int i = 0; i < 4; i++) for (int j = i + 1; j < 4; j++) Draw.line(glow, v[i], v[j], edge, edge);
                Draw.disc(solid, p, Draw.basis(eye, p)[0], Draw.basis(eye, p)[1], s * 0.8, 10, Palette.of(0, a / 2), Palette.of(0, 0));
            }
            case FEATHER -> {
                Vec3d d = Draw.rotateY(Draw.rotateX(new Vec3d(0, 1, 0), rotX), rotY).multiply(size * 2.2);
                Vec3d n = d.crossProduct(Draw.basis(eye, p)[0].crossProduct(d)).normalize();
                if (!Double.isFinite(n.x)) n = new Vec3d(1, 0, 0);
                Vec3d w = d.crossProduct(p.subtract(eye)).normalize().multiply(size * 0.5);
                Vec3d root = p.subtract(d.multiply(0.5)), tip = p.add(d.multiply(0.5));
                Color c = pal.cycle(color, (int) (a * 0.8)), white = Palette.of(0xFFFFFF, a);
                Draw.quad(glow, root, p.add(w), tip, p.subtract(w), white, c, Draw.alpha(c, 0), c);
                Draw.line(glow, root, tip, white, Draw.alpha(white, 0));
            }
            case PIXEL -> {
                Vec3d[] b = Draw.basis(eye, p);
                double s = size * (0.6 + 0.4 * lifeF);
                Draw.billboard(glow, p, b, s, pal.cycle(color, a));
                Draw.billboard(glow, p.add(b[0].multiply(s * 2.2)), b, s * 0.5, pal.cycle(color + 0.3, a / 2));
            }
        }
    }

    // ================================================================== Aura (du)

    /** Die extreme Aura um dich - pro Design eine eigene Welt. */
    public void aura(Vec3d base, double height) {
        switch (design) {
            case Cyber -> auraCyber(base, height);
            case Inferno -> auraInferno(base, height);
            case Void -> auraVoid(base, height);
            case Aurora -> auraAurora(base, height);
            case Synthwave -> auraSynth(base, height);
        }
    }

    private void auraCyber(Vec3d base, double h) {
        // Drei Hologramm-Ringe mit Luecken, gegenlaeufig
        for (int k = 0; k < 3; k++) {
            double y = base.y + 0.15 + k * h * 0.45;
            double r = 0.95 + 0.15 * Math.sin(t * 1.5 + k);
            double rot = t * (k % 2 == 0 ? 1.2 : -1.6) + k;
            int seg = 48;
            for (int i = 0; i < seg; i++) {
                if (i % 8 >= 6) continue;
                double a0 = TAU * i / seg + rot, a1 = TAU * (i + 1) / seg + rot;
                Vec3d p0 = new Vec3d(base.x + Math.cos(a0) * r, y, base.z + Math.sin(a0) * r), p1 = new Vec3d(base.x + Math.cos(a1) * r, y, base.z + Math.sin(a1) * r);
                int a = (int) (220 * Math.min(near(p0), near(p1)));
                Color c0 = pal.cycle(i / (double) seg + k * 0.3, a), c1 = pal.cycle((i + 1) / (double) seg + k * 0.3, a);
                Draw.quad(glow, p0.add(0, -0.03, 0), p0.add(0, 0.03, 0), p1.add(0, 0.03, 0), p1.add(0, -0.03, 0), c0, c0, c1, c1);
                Draw.quad(glow, p0.add(0, 0.03, 0), p0.add(0, 0.25, 0), p1.add(0, 0.25, 0), p1.add(0, 0.03, 0), Draw.alpha(c0, a / 3), Draw.alpha(c0, 0), Draw.alpha(c1, 0), Draw.alpha(c1, a / 3));
            }
        }
        // Datenstroeme: senkrechte Linien mit hochlaufenden Lichtpaketen
        for (int i = 0; i < 14; i++) {
            double ang = TAU * i / 14 + t * 0.2;
            Vec3d b = new Vec3d(base.x + Math.cos(ang) * 1.45, base.y, base.z + Math.sin(ang) * 1.45);
            int a = (int) (160 * near(b.add(0, 1, 0)));
            Draw.line(glow, b, b.add(0, h + 0.6, 0), pal.cycle(i / 14.0, a / 2), pal.cycle(i / 14.0, 0));
            double ph = (t * 0.9 + hash(i)) % 1.0;
            Vec3d pk = b.add(0, ph * (h + 0.6), 0);
            Draw.line(glow, pk, pk.add(0, 0.3, 0), Palette.of(0xFFFFFF, a), pal.cycle(i / 14.0, 0));
        }
        // Kreisende Wuerfel
        for (int i = 0; i < 8; i++) {
            double ang = t * 1.4 + i * TAU / 8;
            Vec3d p = new Vec3d(base.x + Math.cos(ang) * 1.15, base.y + 1.0 + Math.sin(t * 2.1 + i * 1.3) * 0.7, base.z + Math.sin(ang) * 1.15);
            int a = (int) (230 * near(p));
            if (a <= 0) continue;
            Draw.cube(glow, p, 0.075, t * 2 + i, t * 2.6 + i, pal.cycle(i / 8.0 + t * 0.15, (int) (a * 0.7)), Palette.of(0xFFFFFF, a), glow);
        }
        // Hex-Gitter am Boden
        for (int q = -2; q <= 2; q++) {
            for (int r = -2; r <= 2; r++) {
                if (Math.abs(q + r) > 2) continue;
                double hx = 0.55 * 1.5 * q, hz = 0.55 * Math.sqrt(3) * (r + q / 2.0);
                double dist = Math.sqrt(hx * hx + hz * hz);
                double pulse = 0.5 + 0.5 * Math.sin(t * 3 - dist * 2.5);
                int a = (int) (200 * pulse * (1 - dist / 2.6));
                if (a <= 5) continue;
                Vec3d c = new Vec3d(base.x + hx, base.y + 0.03, base.z + hz);
                for (int s = 0; s < 6; s++) {
                    double a0 = TAU * s / 6, a1 = TAU * (s + 1) / 6;
                    Draw.line(glow, c.add(Math.cos(a0) * 0.5, 0, Math.sin(a0) * 0.5), c.add(Math.cos(a1) * 0.5, 0, Math.sin(a1) * 0.5),
                        pal.cycle(dist * 0.2 + t * 0.1, a), pal.cycle(dist * 0.2 + t * 0.1, a));
                }
            }
        }
    }

    private void auraInferno(Vec3d base, double h) {
        // Feuertornado: drei Spiralarme aus Flammen
        for (int arm = 0; arm < 3; arm++) {
            for (int i = 0; i < 14; i++) {
                double f = i / 13.0;
                double ang = t * 3.2 + arm * TAU / 3 + f * 4.5;
                double r = 0.45 + f * 0.9;
                Vec3d p = new Vec3d(base.x + Math.cos(ang) * r, base.y + f * (h + 0.8), base.z + Math.sin(ang) * r);
                int a = (int) (230 * (1 - f * 0.6) * near(p));
                flame(glow, p, 0.25 + 0.3 * flicker(i + arm * 5, t), 0.08 + f * 0.06, a);
            }
        }
        // Glut, die aufsteigt
        for (int i = 0; i < 40; i++) {
            double ph = (t * 0.45 + hash(i * 3.3)) % 1.0;
            double ang = hash(i) * TAU + t * 0.8;
            double r = 0.4 + ph * 1.3;
            Vec3d p = new Vec3d(base.x + Math.cos(ang) * r, base.y + ph * (h + 1.8), base.z + Math.sin(ang) * r);
            orb(glow, p, 0.02 + 0.02 * hash(i * 5), pal.cycle(0.2 + hash(i) * 0.3, 255), (int) (230 * (1 - ph) * near(p)));
        }
        // Feuerkreis am Boden
        shapeBand(glow, base.add(0, 0.03, 0), 1.35, 0.25, 0, t * 0.3, 170, t * 0.2);
        for (int i = 0; i < 28; i++) {
            double ang = TAU * i / 28 + t * 0.3;
            flame(glow, base.add(Math.cos(ang) * 1.3, 0.02, Math.sin(ang) * 1.3), 0.3 + 0.35 * flicker(i * 1.9, t), 0.09, 200);
        }
    }

    private void auraVoid(Vec3d base, double h) {
        // Wirbelscheibe am Boden: Spiralarme aus Lichtpunkten, die nach innen drehen
        for (int arm = 0; arm < 4; arm++) {
            for (int i = 0; i < 26; i++) {
                double f = i / 25.0;
                double r = 2.4 * (1 - f) + 0.25;
                double ang = arm * TAU / 4 + f * 5.5 - t * 1.6;
                Vec3d p = new Vec3d(base.x + Math.cos(ang) * r, base.y + 0.05 + f * 0.1, base.z + Math.sin(ang) * r);
                orb(glow, p, 0.03 + 0.03 * f, pal.cycle(f * 0.5 + arm * 0.1, 255), (int) (220 * f));
            }
        }
        Draw.disc(solid, base.add(0, 0.02, 0), new Vec3d(1, 0, 0), new Vec3d(0, 0, 1), 0.9, 32, Palette.of(0, 200), Palette.of(0, 0));
        // Gravitationsring um den Koerper
        Vec3d mid = base.add(0, h * 0.55, 0);
        Vec3d[] b = Draw.basis(eye, mid);
        int ra = (int) (220 * near(mid));
        Draw.ring(glow, mid, b[0], b[1], 1.05, 1.18, 1, 64, (ang, inner) -> pal.cycle(ang / TAU + t * 0.2, inner ? ra : 0), null);
        Draw.ring(glow, mid, b[0], b[1], 1.18, 1.6, 1, 64, (ang, inner) -> pal.cycle(ang / TAU + t * 0.2, inner ? ra / 3 : 0), null);
        // Dunkle Kugeln mit Leuchtrand auf schiefen Bahnen
        for (int i = 0; i < 5; i++) {
            double ang = t * (1.2 + i * 0.15) + i * TAU / 5;
            double tilt = 0.5 + i * 0.25;
            Vec3d off = new Vec3d(Math.cos(ang) * 1.2, Math.sin(ang) * Math.sin(tilt) * 0.8, Math.sin(ang) * Math.cos(tilt) * 1.2);
            Vec3d p = mid.add(Draw.rotateY(off, i * 1.1));
            int a = (int) (255 * near(p));
            Vec3d[] pb = Draw.basis(eye, p);
            Draw.glowDot(glow, p, pb, 0.28, pal.cycle(i / 5.0, a / 2), pal.cycle(i / 5.0, 0));
            Draw.disc(solid, p, pb[0], pb[1], 0.1, 16, Palette.of(0, a), Palette.of(0, a));
        }
        // Teilchen werden eingesogen
        for (int i = 0; i < 36; i++) {
            double ph = (t * 0.6 + hash(i * 1.7)) % 1.0;
            Vec3d from = new Vec3d((hash(i) - 0.5) * 6, (hash(i * 3) - 0.2) * 3, (hash(i * 7) - 0.5) * 6);
            Vec3d p = mid.add(from.multiply(1 - ph));
            orb(glow, p, 0.02, pal.cycle(hash(i * 9), 255), (int) (200 * ph * near(p)));
        }
    }

    private void auraAurora(Vec3d base, double h) {
        // Doppelhelix aus Lichtbaendern
        for (int k = 0; k < 2; k++) {
            Vec3d prev = null;
            for (int i = 0; i <= 40; i++) {
                double f = i / 40.0;
                double ang = t * 1.8 + k * Math.PI + f * TAU * 1.5;
                Vec3d p = new Vec3d(base.x + Math.cos(ang) * 0.85, base.y + f * (h + 0.5), base.z + Math.sin(ang) * 0.85);
                if (prev != null) {
                    int a = (int) (230 * Math.min(near(p), near(prev)) * Math.sin(Math.PI * f));
                    Color c0 = pal.cycle(f + k * 0.5 + t * 0.1, a);
                    Draw.quad(glow, prev.add(0, -0.07, 0), prev.add(0, 0.07, 0), p.add(0, 0.07, 0), p.add(0, -0.07, 0), c0, c0, c0, c0);
                    Draw.line(glow, prev, p, Palette.of(0xFFFFFF, a), Palette.of(0xFFFFFF, a));
                }
                prev = p;
            }
        }
        // Lichtstaub steigt auf
        for (int i = 0; i < 30; i++) {
            double ph = (t * 0.3 + hash(i * 2.1)) % 1.0;
            double ang = hash(i) * TAU;
            double r = 0.3 + hash(i * 5) * 1.4;
            Vec3d p = new Vec3d(base.x + Math.cos(ang) * r + Math.sin(t + i) * 0.1, base.y + ph * (h + 1.5), base.z + Math.sin(ang) * r);
            orb(glow, p, 0.025, pal.cycle(hash(i * 3), 255), (int) (220 * Math.sin(Math.PI * ph) * near(p)));
        }
        // Mandala am Boden: drei Sterne, gegenlaeufig
        Vec3d g = base.add(0, 0.03, 0);
        star(glow, g, 1.6, 7, t * 0.3, 200);
        star(glow, g, 1.15, 5, -t * 0.5, 200);
        star(glow, g, 0.7, 9, t * 0.8, 200);
        flowerBand(g, 1.8, 0.08, t * 0.2, 170);
        // Lichtsaeule
        for (int i = 0; i < 24; i++) {
            double a0 = TAU * i / 24, a1 = TAU * (i + 1) / 24;
            Vec3d b0 = base.add(Math.cos(a0) * 0.6, 0, Math.sin(a0) * 0.6), b1 = base.add(Math.cos(a1) * 0.6, 0, Math.sin(a1) * 0.6);
            int a = (int) (80 * near(b0.add(0, 1, 0)));
            Draw.quad(glow, b0, b0.add(0, h + 1.5, 0), b1.add(0, h + 1.5, 0), b1, pal.cycle(i / 24.0, a), pal.cycle(i / 24.0, 0), pal.cycle((i + 1) / 24.0, 0), pal.cycle((i + 1) / 24.0, a));
        }
    }

    private void auraSynth(Vec3d base, double h) {
        // Equalizer-Ring: Balken tanzen im Takt
        int bars = 36;
        for (int i = 0; i < bars; i++) {
            double ang = TAU * i / bars + t * 0.2;
            double lvl = 0.25 + 0.75 * Math.abs(Math.sin(t * 4 + i * 0.7) * Math.sin(t * 2.3 + i * 0.31));
            double hgt = 0.2 + lvl * 1.4;
            Vec3d c = new Vec3d(base.x + Math.cos(ang) * 1.25, base.y, base.z + Math.sin(ang) * 1.25);
            Vec3d side = new Vec3d(-Math.sin(ang), 0, Math.cos(ang)).multiply(0.09);
            int a = (int) (220 * near(c.add(0, hgt / 2, 0)));
            int steps = (int) (hgt / 0.12);
            for (int s = 0; s < steps; s++) {
                double y0 = s * 0.12, y1 = y0 + 0.09;
                Color col = pal.cycle(s / 14.0, a);
                Draw.quad(glow, c.add(side.multiply(-1)).add(0, y0, 0), c.add(side.multiply(-1)).add(0, y1, 0), c.add(side).add(0, y1, 0), c.add(side).add(0, y0, 0), col, col, col, col);
            }
        }
        // Drei Draht-Dreiecke kreisen
        for (int k = 0; k < 3; k++) {
            double ang = t * 1.1 + k * TAU / 3;
            Vec3d c = new Vec3d(base.x + Math.cos(ang) * 1.0, base.y + 1.2 + Math.sin(t * 2 + k) * 0.5, base.z + Math.sin(ang) * 1.0);
            int a = (int) (255 * near(c));
            Vec3d[] tri = new Vec3d[3];
            for (int i = 0; i < 3; i++) {
                Vec3d v = new Vec3d(Math.cos(TAU * i / 3) * 0.22, Math.sin(TAU * i / 3) * 0.22, 0);
                tri[i] = c.add(Draw.rotateY(Draw.rotateX(v, t * 2 + k), t * 3 + k));
            }
            for (int i = 0; i < 3; i++) Draw.line(glow, tri[i], tri[(i + 1) % 3], pal.cycle(k / 3.0, a), pal.cycle(k / 3.0 + 0.3, a));
            Draw.tri(glow, tri[0], tri[1], tri[2], pal.cycle(k / 3.0, a / 4), pal.cycle(k / 3.0, a / 4), pal.cycle(k / 3.0, a / 4));
        }
        // Retro-Gitter am Boden, laeuft durch
        double off = (t * 0.8) % 0.5;
        for (int i = -4; i <= 4; i++) {
            double x = i * 0.5;
            Draw.line(glow, base.add(x, 0.03, -2), base.add(x, 0.03, 2), pal.cycle(0.5, 0), pal.cycle(0.5, 0));
            Draw.line(glow, base.add(x, 0.03, -2), base.add(x, 0.03, 0), pal.cycle(0.5, 0), pal.cycle(0.5, 170));
            Draw.line(glow, base.add(x, 0.03, 0), base.add(x, 0.03, 2), pal.cycle(0.5, 170), pal.cycle(0.5, 0));
            double z = i * 0.5 + off;
            int a = (int) (170 * (1 - Math.abs(z) / 2.2));
            if (a > 0) Draw.line(glow, base.add(-2, 0.03, z), base.add(2, 0.03, z), pal.cycle(0.1, 0), pal.cycle(0.1, a));
            if (a > 0) Draw.line(glow, base.add(-2, 0.03, z), base.add(0, 0.03, z), pal.cycle(0.1, 0), pal.cycle(0.1, a));
        }
    }

    // ================================================================== Gegner

    /** Effekt an einem anderen Spieler - leiser als deine Aura, damit man ihn im Kampf sieht. */
    public void enemy(Entity e, Vec3d base) {
        double h = e.getHeight(), w = e.getWidth();
        switch (design) {
            case Cyber -> {
                Box box = new Box(base.x - w / 2 - 0.05, base.y, base.z - w / 2 - 0.05, base.x + w / 2 + 0.05, base.y + h + 0.05, base.z + w / 2 + 0.05);
                Color line = pal.cycle(0.5 + t * 0.1, 200);
                xray.boxLines(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, line, 0);
                double y = box.minY + (0.5 + 0.5 * Math.sin(t * 2.5 + e.getId())) * (box.maxY - box.minY);
                Color scan = pal.cycle(0.5, 120);
                xray.quadHorizontal(box.minX, y, box.minZ, box.maxX, box.maxZ, scan);
            }
            case Inferno -> {
                for (int i = 0; i < 14; i++) {
                    double ang = TAU * i / 14 + t;
                    flame(glow, base.add(Math.cos(ang) * (w * 0.7 + 0.1), 0.02, Math.sin(ang) * (w * 0.7 + 0.1)), 0.3 + 0.3 * flicker(i + e.getId(), t), 0.07, 210);
                }
            }
            case Void -> {
                Vec3d mid = base.add(0, h * 0.55, 0);
                for (int k = 0; k < 2; k++) {
                    final int kk = k;
                    double tilt = 0.9 + k * 1.4 + t * 0.3;
                    Vec3d u = new Vec3d(1, 0, 0), v = Draw.rotateX(new Vec3d(0, 0, 1), tilt);
                    Draw.ring(glow, mid, Draw.rotateY(u, t * 0.7 + k), Draw.rotateY(v, t * 0.7 + k), 0.75, 0.82, 1, 48,
                        (ang, inner) -> pal.cycle(ang / TAU + kk * 0.5, 200), null);
                    double ang = t * 3 + k * Math.PI;
                    Vec3d orbit = mid.add(Draw.rotateY(u, t * 0.7 + k).multiply(Math.cos(ang) * 0.8)).add(Draw.rotateY(v, t * 0.7 + k).multiply(Math.sin(ang) * 0.8));
                    orb(glow, orbit, 0.05, pal.cycle(k * 0.5, 255), 255);
                }
            }
            case Aurora -> {
                for (int i = 0; i < 20; i++) {
                    double a0 = TAU * i / 20, a1 = TAU * (i + 1) / 20;
                    Vec3d b0 = base.add(Math.cos(a0) * 0.55, 0, Math.sin(a0) * 0.55), b1 = base.add(Math.cos(a1) * 0.55, 0, Math.sin(a1) * 0.55);
                    Draw.quad(glow, b0, b0.add(0, h + 0.8, 0), b1.add(0, h + 0.8, 0), b1, pal.cycle(i / 20.0, 90), pal.cycle(i / 20.0, 0), pal.cycle((i + 1) / 20.0, 0), pal.cycle((i + 1) / 20.0, 90));
                }
                Vec3d top = base.add(0, h + 0.25 + 0.04 * Math.sin(t * 2), 0);
                Draw.ringFlat(glow, pal, top, 0.18, 0.26, 32, t * 0.2, 230, 230);
            }
            case Synthwave -> {
                int bars = 18;
                for (int i = 0; i < bars; i++) {
                    double ang = TAU * i / bars;
                    double hgt = 0.15 + 0.6 * Math.abs(Math.sin(t * 5 + i * 0.9 + e.getId()));
                    Vec3d c = base.add(Math.cos(ang) * 0.7, 0, Math.sin(ang) * 0.7);
                    Vec3d side = new Vec3d(-Math.sin(ang), 0, Math.cos(ang)).multiply(0.07);
                    Color col = pal.cycle(i / (double) bars, 210);
                    Draw.quad(glow, c.subtract(side), c.subtract(side).add(0, hgt, 0), c.add(side).add(0, hgt, 0), c.add(side), col, Draw.alpha(col, 60), Draw.alpha(col, 60), col);
                }
            }
        }
    }

    // ================================================================== Ziel

    /** Ziel-Markierung und Target-Block (durch Waende). {@code fade} blendet am Ende aus. */
    public void target(Entity e, Vec3d base, double fade) {
        double h = e.getHeight(), w = e.getWidth();
        int a = (int) (255 * fade);
        // Target-Block: pulsierender Leuchtkasten um die Hitbox, Ecken betont
        double grow = 0.08 + 0.05 * Math.sin(t * 4);
        Box box = new Box(base.x - w / 2, base.y, base.z - w / 2, base.x + w / 2, base.y + h, base.z + w / 2).expand(grow);
        Color side = pal.cycle(t * 0.2, (int) (55 * fade));
        xray.boxSides(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, side, 0);
        corners(box, pal.cycle(t * 0.2 + 0.3, a), 0.22);

        Vec3d c = base.add(0, h * 0.55, 0);
        Vec3d[] b = Draw.basis(eye, c);
        switch (design) {
            case Cyber -> {
                double size = Math.max(w, h * 0.5) * 0.8 + 0.06 * Math.sin(t * 5);
                for (int k = 0; k < 4; k++) {
                    double ang = t * 1.6 + k * Math.PI / 2;
                    Vec3d u = b[0].multiply(Math.cos(ang)).add(b[1].multiply(Math.sin(ang)));
                    Vec3d v = b[0].multiply(-Math.sin(ang)).add(b[1].multiply(Math.cos(ang)));
                    Vec3d corner = c.add(u.multiply(size)).add(v.multiply(size));
                    Color col = pal.cycle(k / 4.0 + t * 0.3, a);
                    Draw.quad(xray, corner, corner.subtract(u.multiply(size * 0.45)), corner.subtract(u.multiply(size * 0.45)).subtract(v.multiply(0.05)), corner.subtract(v.multiply(0.05)), col, col, col, col);
                    Draw.quad(xray, corner, corner.subtract(v.multiply(size * 0.45)), corner.subtract(v.multiply(size * 0.45)).subtract(u.multiply(0.05)), corner.subtract(u.multiply(0.05)), col, col, col, col);
                }
                orb(xray, c, 0.05, pal.cycle(t, 255), a);
            }
            case Inferno -> {
                Vec3d g = base.add(0, 0.03, 0);
                shapeBandXray(g, w + 0.9, 0.2, a);
                for (int i = 0; i < 5; i++) {
                    double a0 = t * 0.6 + TAU * i / 5, a1 = t * 0.6 + TAU * ((i + 2) % 5) / 5;
                    double r = w + 0.8;
                    Draw.line(xray, g.add(Math.cos(a0) * r, 0, Math.sin(a0) * r), g.add(Math.cos(a1) * r, 0, Math.sin(a1) * r), pal.cycle(0.1, a), pal.cycle(0.3, a));
                }
                for (int i = 0; i < 12; i++) {
                    double ang = TAU * i / 12 - t;
                    flame(glow, base.add(Math.cos(ang) * (w + 0.85), 0.02, Math.sin(ang) * (w + 0.85)), 0.5 + 0.4 * flicker(i * 2.3, t), 0.1, a);
                }
            }
            case Void -> {
                for (int k = 0; k < 3; k++) {
                    final int kk = k;
                    double tilt = k * Math.PI / 3 + t * 0.4;
                    Vec3d u = Draw.rotateY(new Vec3d(1, 0, 0), tilt), v = Draw.rotateY(Draw.rotateX(new Vec3d(0, 1, 0), 0.5 + k * 0.6), tilt);
                    double r = Math.max(w, h * 0.5) + 0.3;
                    Draw.ring(xray, c, u, v, r, r + 0.05, 1, 64, (ang, inner) -> pal.cycle(ang / TAU + kk / 3.0, a), null);
                    double ang = t * (2 + k * 0.5) + k * 2;
                    orb(xray, c.add(u.multiply(Math.cos(ang) * (r + 0.02))).add(v.multiply(Math.sin(ang) * (r + 0.02))), 0.06, pal.cycle(k / 3.0, 255), a);
                }
                orb(xray, c, 0.08, pal.cycle(0.5, 255), a);
            }
            case Aurora -> {
                // Lichtstrahl vom Himmel - blendet aus, wenn das Ziel direkt vor dir steht
                double r = w * 0.5 + 0.25;
                double beam = 0.35 * MathHelper.clamp((Math.hypot(base.x - eye.x, base.z - eye.z) - 1.5) / 2.5, 0, 1);
                for (int i = 0; i < 20; i++) {
                    double a0 = TAU * i / 20 + t, a1 = TAU * (i + 1) / 20 + t;
                    Vec3d b0 = base.add(Math.cos(a0) * r, 0, Math.sin(a0) * r), b1 = base.add(Math.cos(a1) * r, 0, Math.sin(a1) * r);
                    Draw.quad(xray, b0, b0.add(0, 14, 0), b1.add(0, 14, 0), b1, pal.cycle(i / 20.0, (int) (a * beam)), pal.cycle(i / 20.0, 0),
                        pal.cycle((i + 1) / 20.0, 0), pal.cycle((i + 1) / 20.0, (int) (a * beam)));
                }
                Draw.ringFlat(xray, pal, base.add(0, h + 0.3, 0), 0.2, 0.3, 32, t * 0.3, a, a);
                Draw.ringFlat(xray, pal, base.add(0, 0.03, 0), r + 0.2, r + 0.35, 48, t * 0.3, a, 0);
            }
            case Synthwave -> {
                // Drehendes umgedrehtes Dreieck (Pyramide) ueber dem Kopf
                Vec3d top = base.add(0, h + 0.45 + 0.08 * Math.sin(t * 3), 0);
                Vec3d tip = top.add(0, -0.28, 0);
                Vec3d[] ring = new Vec3d[3];
                for (int i = 0; i < 3; i++) {
                    double ang = t * 2 + TAU * i / 3;
                    ring[i] = top.add(Math.cos(ang) * 0.22, 0, Math.sin(ang) * 0.22);
                }
                for (int i = 0; i < 3; i++) {
                    Color col = pal.cycle(i / 3.0, (int) (a * 0.8));
                    Draw.tri(xray, ring[i], ring[(i + 1) % 3], tip, col, col, Palette.of(0xFFFFFF, a));
                    Draw.line(xray, ring[i], tip, Palette.of(0xFFFFFF, a), Palette.of(0xFFFFFF, a));
                }
                shapeBandXrayPoly(base.add(0, 0.03, 0), w + 0.8, 0.15, 4, t, a);
            }
        }
    }

    private void corners(Box b, Color c, double len) {
        double[] xs = {b.minX, b.maxX}, ys = {b.minY, b.maxY}, zs = {b.minZ, b.maxZ};
        for (double x : xs) for (double y : ys) for (double z : zs) {
            Vec3d p = new Vec3d(x, y, z);
            double sx = x == b.minX ? 1 : -1, sy = y == b.minY ? 1 : -1, sz = z == b.minZ ? 1 : -1;
            Draw.line(xray, p, p.add(sx * len, 0, 0), c, Draw.alpha(c, 0));
            Draw.line(xray, p, p.add(0, sy * len, 0), c, Draw.alpha(c, 0));
            Draw.line(xray, p, p.add(0, 0, sz * len), c, Draw.alpha(c, 0));
        }
    }

    private void shapeBandXray(Vec3d c, double radius, double width, int a) {
        shapeBand(xray, c, radius, width, 0, t * 0.5, a, t * 0.2);
    }

    private void shapeBandXrayPoly(Vec3d c, double radius, double width, int sides, double rot, int a) {
        shapeBand(xray, c, radius, width, sides, rot, a, rot * 0.2);
    }

    // ================================================================== Block-Highlight

    public void blockHighlight(Box box) {
        double pulse = 0.5 + 0.5 * Math.sin(t * 4);
        Box b = box.expand(0.004);
        glow.boxSides(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, pal.cycle(t * 0.2, (int) (35 + 35 * pulse)), 0);
        Color line = pal.cycle(t * 0.2 + 0.4, 255);
        glow.boxLines(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, line, 0);
        // Ein Lichtpunkt faehrt die Kanten entlang
        double f = (t * 0.8) % 1.0;
        Vec3d[] path = {new Vec3d(b.minX, b.maxY, b.minZ), new Vec3d(b.maxX, b.maxY, b.minZ), new Vec3d(b.maxX, b.maxY, b.maxZ), new Vec3d(b.minX, b.maxY, b.maxZ)};
        int seg = (int) (f * 4);
        Vec3d p = path[seg].lerp(path[(seg + 1) % 4], f * 4 - seg);
        orb(glow, p, 0.04, pal.cycle(t * 0.2, 255), 255);
    }

    // ================================================================== Cosmetics

    /**
     * Fluegel: Knochen (Oberarm, Unterarm, Hand) mit Schwungfedern an der Hand und Armfedern am
     * Unterarm, schlagen langsam. Feste Federn mit Leuchtkanten.
     */
    public void wings(Vec3d shoulderCenter, Vec3d right, Vec3d fwd) {
        Vec3d back = fwd.multiply(-1);
        double flap = 0.28 * Math.sin(t * 2.6);
        double fold = 0.45 + 0.12 * Math.sin(t * 2.6 + 0.8);
        for (int s = -1; s <= 1; s += 2) {
            final int side = s;
            java.util.function.Function<double[], Vec3d> local = v -> shoulderCenter.add(right.multiply(side * v[0])).add(UP.multiply(v[1])).add(back.multiply(v[2]));
            double[] shoulder = {0.12, 0, 0.1};
            double[] elbow = add(shoulder, dir(0.55 + flap, fold), 0.38);
            double[] wrist = add(elbow, dir(0.15 + flap * 1.3, fold + 0.15), 0.42);
            double[] hand = add(wrist, dir(0.35 + flap * 1.6, fold + 0.25), 0.36);
            // Armfedern am Unterarm: zeigen nach unten/hinten
            for (int k = 0; k < 7; k++) {
                double f = k / 6.0;
                double[] root = lerp(elbow, wrist, f);
                double len = 0.55 + 0.25 * f;
                feather(local, root, dir(-1.35 + 0.35 * f + flap * 0.5, fold + 0.35), len, 0.075, 0.25 + f * 0.25, k * 0.37);
            }
            // Schwungfedern an der Hand: faechern nach aussen
            for (int k = 0; k < 7; k++) {
                double f = k / 6.0;
                double[] root = lerp(wrist, hand, f);
                double len = 0.8 + 0.45 * Math.sin(Math.PI * (0.25 + f * 0.6));
                feather(local, root, dir(-0.95 + 1.15 * f + flap * 1.6, fold + 0.35 + 0.1 * f), len, 0.085, 0.55 + f * 0.4, k * 0.51 + 3);
            }
            // Deckfedern: kurze Reihe oben entlang des Oberarms
            for (int k = 0; k < 5; k++) {
                double f = k / 4.0;
                double[] root = lerp(shoulder, elbow, f);
                feather(local, root, dir(-0.9 + flap * 0.4, fold + 0.2), 0.35 + 0.1 * f, 0.07, 0.1, k * 0.9 + 7);
            }
            Draw.line(glow, local.apply(shoulder), local.apply(elbow), Palette.of(0xFFFFFF, 220), Palette.of(0xFFFFFF, 220));
            Draw.line(glow, local.apply(elbow), local.apply(wrist), Palette.of(0xFFFFFF, 220), Palette.of(0xFFFFFF, 220));
            Draw.line(glow, local.apply(wrist), local.apply(hand), Palette.of(0xFFFFFF, 220), Palette.of(0xFFFFFF, 120));
        }
    }

    private void feather(java.util.function.Function<double[], Vec3d> local, double[] root, double[] dir, double len, double width, double colorU, double seed) {
        double[] tip = add(root, dir, len);
        double[] mid = add(root, dir, len * 0.55);
        // Breite senkrecht zur Feder in der Fluegelebene (x/y), leicht nach hinten versetzt
        double[] n = {-dir[1], dir[0], 0.02};
        double[] ml = add(mid, n, width), mr = add(mid, n, -width);
        double[] rl = add(root, n, width * 0.5), rr = add(root, n, -width * 0.5);
        Vec3d R = local.apply(root), T = local.apply(tip), ML = local.apply(ml), MR = local.apply(mr), RL = local.apply(rl), RR = local.apply(rr);
        int shimmer = (int) (40 * (0.5 + 0.5 * Math.sin(t * 3 + seed)));
        Color base = pal.cycle(colorU, 225), tipCol = pal.cycle(colorU + 0.25, 200);
        Color dark = design == Design.Void ? Palette.of(0x0A0010, 235) : Draw.darker(base, 30);
        Draw.quad(solid, RL, ML, MR, RR, dark, base, base, dark);
        Draw.quad(solid, ML, T, T, MR, base, tipCol, tipCol, base);
        Draw.line(glow, R, T, Palette.of(0xFFFFFF, 150 + shimmer), pal.cycle(colorU, 60));
        Draw.line(glow, ML, T, pal.cycle(colorU, 200), pal.cycle(colorU + 0.25, 255));
        Draw.line(glow, MR, T, pal.cycle(colorU, 200), pal.cycle(colorU + 0.25, 255));
        Draw.quad(glow, ML, T, T, MR, pal.cycle(colorU, shimmer), pal.cycle(colorU + 0.25, shimmer * 2), pal.cycle(colorU + 0.25, shimmer * 2), pal.cycle(colorU, shimmer));
    }

    private static double[] dir(double angle, double fold) {
        return new double[] {Math.cos(angle) * Math.cos(fold), Math.sin(angle), Math.cos(angle) * Math.sin(fold)};
    }

    private static double[] add(double[] a, double[] d, double s) {
        return new double[] {a[0] + d[0] * s, a[1] + d[1] * s, a[2] + d[2] * s};
    }

    private static double[] lerp(double[] a, double[] b, double f) {
        return new double[] {a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f};
    }

    /**
     * Cape: haengt an den Schultern, weht mit der Bewegung nach hinten und flattert. Stoff mit
     * Verlauf, Leuchtrand und einem Muster pro Design.
     */
    public void cape(Vec3d top, Vec3d right, Vec3d fwd, double speed, double vy) {
        Vec3d back = fwd.multiply(-1);
        int cols = 8, rows = 14;
        double width = 0.62, length = 1.05;
        double lift = MathHelper.clamp(speed * 7 + Math.max(0, -vy) * 2, 0, 1.35);
        Vec3d[][] g = new Vec3d[cols + 1][rows + 1];
        for (int i = 0; i <= cols; i++) {
            double x = (i / (double) cols - 0.5) * width;
            Vec3d p = top.add(right.multiply(x));
            double ang = 0.08;
            g[i][0] = p;
            for (int j = 1; j <= rows; j++) {
                double f = j / (double) rows;
                ang = 0.08 + lift * f * 0.9 + 0.12 * Math.sin(t * 5.5 - j * 0.55 + i * 0.35) * f * (0.4 + lift);
                double seg = length / rows;
                p = p.add(UP.multiply(-Math.cos(ang) * seg)).add(back.multiply(Math.sin(ang) * seg))
                    .add(back.multiply(0.03 * Math.sin(t * 4 + i * 0.9 + j * 0.5) * f));
                g[i][j] = p;
            }
        }
        for (int i = 0; i < cols; i++) {
            for (int j = 0; j < rows; j++) {
                Color c00 = capeColor(i, j, cols, rows), c01 = capeColor(i, j + 1, cols, rows), c11 = capeColor(i + 1, j + 1, cols, rows), c10 = capeColor(i + 1, j, cols, rows);
                Draw.quad(solid, g[i][j], g[i][j + 1], g[i + 1][j + 1], g[i + 1][j], c00, c01, c11, c10);
            }
        }
        // Leuchtrand
        for (int j = 0; j < rows; j++) {
            Color c0 = pal.cycle(j / (double) rows + t * 0.2, 255), c1 = pal.cycle((j + 1) / (double) rows + t * 0.2, 255);
            Draw.line(glow, g[0][j], g[0][j + 1], c0, c1);
            Draw.line(glow, g[cols][j], g[cols][j + 1], c0, c1);
        }
        for (int i = 0; i < cols; i++) Draw.line(glow, g[i][rows], g[i + 1][rows], pal.cycle(i / (double) cols, 255), pal.cycle((i + 1) / (double) cols, 255));

        // Muster
        switch (design) {
            case Cyber -> {
                // Leiterbahnen mit laufenden Lichtpaketen
                for (int i = 1; i < cols; i += 2) {
                    for (int j = 1; j < rows; j++) Draw.line(glow, g[i][j], g[i][j + 1], pal.cycle(0.1, 90), pal.cycle(0.1, 90));
                    int pk = (int) ((t * 6 + i * 3) % rows);
                    Draw.line(glow, g[i][pk], g[i][Math.min(rows, pk + 1)], Palette.of(0xFFFFFF, 255), Palette.of(0xFFFFFF, 255));
                }
            }
            case Inferno -> {
                for (int i = 0; i <= cols; i++) flame(glow, g[i][rows], 0.18 + 0.2 * flicker(i * 1.7, t), 0.05, 220);
            }
            case Void -> {
                for (int k = 0; k < 18; k++) {
                    int i = (int) (hash(k * 3.1) * cols), j = 1 + (int) (hash(k * 7.7) * (rows - 1));
                    double tw = 0.5 + 0.5 * Math.sin(t * 3 + k);
                    orb(glow, g[i][j].lerp(g[i + 1][j], 0.5).add(back.multiply(0.01)), 0.012, pal.cycle(hash(k), 255), (int) (255 * tw));
                }
            }
            case Aurora -> {
                for (int j = 0; j < rows; j++) {
                    double wv = 0.5 + 0.5 * Math.sin(t * 2 + j * 0.6);
                    for (int i = 0; i < cols; i++) {
                        int a = (int) (70 * wv * (0.5 + 0.5 * Math.sin(i * 1.3 + t * 3)));
                        Draw.quad(glow, g[i][j], g[i][j + 1], g[i + 1][j + 1], g[i + 1][j], pal.cycle(j / 14.0, a), pal.cycle(j / 14.0, a), pal.cycle(j / 14.0, a), pal.cycle(j / 14.0, a));
                    }
                }
            }
            case Synthwave -> {
                // Streifen-Sonne im Cape
                Vec3d c = g[cols / 2][rows / 2];
                for (int j = rows / 2 - 3; j <= rows / 2 + 3; j++) {
                    if (j > rows / 2 && (j % 2 == 0)) continue;
                    Draw.line(glow, g[2][j].lerp(g[3][j], 0.5), g[cols - 2][j].lerp(g[cols - 3][j], 0.5),
                        Palette.mix(pal.secondary, pal.primary, (j - rows / 2.0 + 3) / 6, 255), Palette.mix(pal.secondary, pal.primary, (j - rows / 2.0 + 3) / 6, 255));
                }
                orb(glow, c, 0.02, pal.cycle(0, 255), 120);
            }
        }
    }

    private Color capeColor(int i, int j, int cols, int rows) {
        double f = j / (double) rows;
        if (design == Design.Void) return Palette.mix(0x05000A, pal.primary, f * 0.35, 245);
        Color c = Palette.mix(Palette.darken(pal.primary, 0.35), Palette.darken(pal.secondary, 0.2), f, 240);
        double shade = 0.85 + 0.15 * Math.sin(i * 1.1 + t * 2 + j * 0.3);
        return new Color((int) (c.r * shade), (int) (c.g * shade), (int) (c.b * shade), c.a);
    }

    public void halo(Vec3d top) {
        Vec3d c = top.add(0, 0.28 + 0.04 * Math.sin(t * 2.2), 0);
        Draw.ringFlat(glow, pal, c, 0.2, 0.3, 48, t * 0.3, 0, 230);
        Draw.ringFlat(glow, pal, c, 0.3, 0.42, 48, t * 0.3, 230, 0);
        Draw.ringFlat(glow, pal, c, 0.26, 0.3, 48, t * 0.3 + 0.5, 255, 255);
        for (int i = 0; i < 6; i++) {
            double ang = t * 1.5 + TAU * i / 6;
            orb(glow, c.add(Math.cos(ang) * 0.36, Math.sin(t * 3 + i) * 0.04, Math.sin(ang) * 0.36), 0.02, pal.cycle(i / 6.0, 255), 230);
        }
    }

    public void hat(Vec3d top) {
        Vec3d apex = top.add(0, 0.42, 0);
        Vec3d rimC = top.add(0, 0.02, 0);
        int seg = 40;
        for (int i = 0; i < seg; i++) {
            double a0 = TAU * i / seg + t * 0.5, a1 = TAU * (i + 1) / seg + t * 0.5;
            Vec3d r0 = rimC.add(Math.cos(a0) * 0.62, 0, Math.sin(a0) * 0.62), r1 = rimC.add(Math.cos(a1) * 0.62, 0, Math.sin(a1) * 0.62);
            Draw.tri(solid, apex, r0, r1, Palette.of(Palette.lighten(pal.primary, 0.3), 235), Palette.of(Palette.darken(pal.secondary, 0.3), 235), Palette.of(Palette.darken(pal.secondary, 0.3), 235));
            Draw.tri(glow, apex, r0, r1, Palette.of(0xFFFFFF, 90), pal.cycle(i / (double) seg, 60), pal.cycle((i + 1) / (double) seg, 60));
            Draw.line(glow, r0, r1, pal.cycle(i / (double) seg, 255), pal.cycle((i + 1) / (double) seg, 255));
            if (i % 5 == 0) Draw.line(glow, apex, r0, Palette.of(0xFFFFFF, 160), pal.cycle(i / (double) seg, 60));
        }
    }

    public void crown(Vec3d top) {
        Vec3d c = top.add(0, 0.02, 0);
        double spin = t * 0.6;
        int spikes = 8;
        Draw.ringFlat(glow, pal, c, 0.24, 0.3, 48, spin * 0.2, 220, 220);
        for (int i = 0; i < spikes; i++) {
            double a = TAU * i / spikes + spin;
            double hgt = i % 2 == 0 ? 0.26 : 0.16;
            Vec3d b0 = c.add(Math.cos(a - 0.3) * 0.27, 0, Math.sin(a - 0.3) * 0.27);
            Vec3d b1 = c.add(Math.cos(a + 0.3) * 0.27, 0, Math.sin(a + 0.3) * 0.27);
            Vec3d tip = c.add(Math.cos(a) * 0.29, hgt, Math.sin(a) * 0.29);
            Draw.tri(solid, b0, b1, tip, Palette.of(Palette.darken(pal.primary, 0.2), 240), Palette.of(Palette.darken(pal.primary, 0.2), 240), Palette.of(Palette.lighten(pal.secondary, 0.3), 240));
            Draw.tri(glow, b0, b1, tip, pal.cycle(i / 8.0, 90), pal.cycle(i / 8.0, 90), Palette.of(0xFFFFFF, 160));
            Draw.cube(glow, tip.add(0, 0.04, 0), 0.03, t * 3 + i, t * 2 + i, pal.cycle(i / 8.0 + 0.5, 220), Palette.of(0xFFFFFF, 255), glow);
        }
    }

    // ================================================================== Kill & Totem

    /** Punkte eines Spielerkoerpers (Beine, Rumpf, Arme, Kopf) in Blockmass, Fuesse bei 0, Blick nach +z. */
    private static final double[][] BODY = buildBody();

    private static double[][] buildBody() {
        java.util.List<double[]> pts = new java.util.ArrayList<>();
        double cell = 0.125;
        addBlock(pts, -0.25, 0.0, -0.125, 0.0, 0.75, 0.125, cell);
        addBlock(pts, 0.0, 0.0, -0.125, 0.25, 0.75, 0.125, cell);
        addBlock(pts, -0.25, 0.75, -0.125, 0.25, 1.5, 0.125, cell);
        addBlock(pts, -0.5, 0.75, -0.125, -0.25, 1.5, 0.125, cell);
        addBlock(pts, 0.25, 0.75, -0.125, 0.5, 1.5, 0.125, cell);
        addBlock(pts, -0.25, 1.5, -0.25, 0.25, 2.0, 0.25, cell);
        return pts.toArray(new double[0][]);
    }

    /** Nur die Oberflaeche eines Quaders als Punkte - innen sieht man eh nichts. */
    private static void addBlock(java.util.List<double[]> pts, double x0, double y0, double z0, double x1, double y1, double z1, double cell) {
        int nx = (int) Math.round((x1 - x0) / cell), ny = (int) Math.round((y1 - y0) / cell), nz = (int) Math.round((z1 - z0) / cell);
        for (int i = 0; i < nx; i++) for (int j = 0; j < ny; j++) for (int k = 0; k < nz; k++) {
            boolean surface = i == 0 || j == 0 || k == 0 || i == nx - 1 || j == ny - 1 || k == nz - 1;
            if (surface) pts.add(new double[] {x0 + (i + 0.5) * cell, y0 + (j + 0.5) * cell, z0 + (k + 0.5) * cell});
        }
    }

    /** Punkt {@code i} des Koerpers in der Welt (gedreht nach {@code yaw}, skaliert auf die Hoehe). */
    private static Vec3d bodyPoint(int i, Vec3d feet, double yawRad, double scale) {
        double[] p = BODY[i];
        double c = Math.cos(yawRad), s = Math.sin(yawRad);
        double x = p[0] * c - p[2] * s, z = p[0] * s + p[2] * c;
        return feet.add(x * scale, p[1] * scale, z * scale);
    }

    /**
     * Kill-Animation am Todesort, {@code p} = 0..1 ueber ihre Dauer. Jedes Design hat seinen eigenen
     * Abgang; dazu steigt bei allen ein Grabkreuz aus dem Boden.
     */
    public void kill(Vec3d feet, double yawDeg, double scale, double seed, double p) {
        double yaw = Math.toRadians(yawDeg);
        Vec3d mid = feet.add(0, 1.0 * scale, 0);
        int n = BODY.length;
        switch (design) {
            case Cyber -> {
                // Aufloesen in Voxel, die hochfliegen und sich drehen
                for (int i = 0; i < n; i++) {
                    double h = hash(seed + i * 1.37);
                    double q = Math.max(0, p - 0.12) / 0.88;
                    Vec3d home = bodyPoint(i, feet, yaw, scale);
                    Vec3d out = home.subtract(mid).normalize();
                    Vec3d pos = home.add(out.multiply(q * (0.8 + 1.8 * h))).add(0, q * q * (2 + 3 * h), 0);
                    int a = (int) (255 * (1 - smooth(Math.max(0, (q - 0.45) / 0.55))));
                    if (a <= 0) continue;
                    Draw.cube(glow, pos, 0.055 * scale, q * 8 * h, q * 6 * (1 - h), pal.cycle(h + t * 0.1, (int) (a * 0.8)), Palette.of(0xFFFFFF, a), glow);
                }
                shapeBand(glow, feet.add(0, 0.03, 0), 0.3 + 6 * smooth(Math.min(1, p / 0.5)), 0.08, 6, t * 0.5, (int) (255 * (1 - p)), t * 0.1);
                beam(feet, 0.45, 40, (int) (170 * (1 - p)));
            }
            case Inferno -> {
                // Explosion: Feuerball, Flammensaeule, Feuerring, Glutregen
                double fb = smooth(Math.min(1, p / 0.3));
                Vec3d[] b = Draw.basis(eye, mid);
                int fa = (int) (255 * (1 - smooth(Math.min(1, p / 0.6))));
                Draw.glowDot(glow, mid, b, 0.4 + 2.8 * fb, Palette.of(0xFFFFE0, fa), Palette.of(pal.primary, 0));
                Draw.glowDot(glow, mid, b, 0.2 + 1.6 * fb, Palette.of(0xFFFFFF, fa), Palette.of(pal.secondary, fa / 2));
                for (int i = 0; i < 26; i++) {
                    double ang = TAU * i / 26 + seed;
                    double r = 0.2 + hash(seed + i) * 0.6;
                    flame(glow, feet.add(Math.cos(ang) * r, 0, Math.sin(ang) * r), (1.2 + 2.5 * hash(i + seed * 3)) * (1 - p) * (0.7 + 0.3 * flicker(i, t)), 0.18, (int) (255 * (1 - p)));
                }
                double rr = 0.4 + 5.5 * smooth(Math.min(1, p / 0.6));
                shapeBand(glow, feet.add(0, 0.03, 0), rr, 0.15, 0, 0, (int) (230 * (1 - p)), 0.1);
                for (int i = 0; i < 36; i++) {
                    double ang = TAU * i / 36;
                    flame(glow, feet.add(Math.cos(ang) * rr, 0, Math.sin(ang) * rr), 0.5 * (1 - p) * (0.6 + 0.4 * flicker(i * 2.2, t)), 0.12, (int) (230 * (1 - p)));
                }
                for (int i = 0; i < 50; i++) {
                    double h = hash(seed * 7 + i);
                    double fall = (p * 1.6 + h) % 1.0;
                    Vec3d pt = feet.add((hash(h * 3) - 0.5) * 6, 5 * (1 - fall), (hash(h * 5) - 0.5) * 6);
                    orb(glow, pt, 0.03, pal.cycle(0.3 + h * 0.3, 255), (int) (220 * (1 - p)));
                }
            }
            case Void -> {
                // Einsaugen, Blitz, dann ein kleines schwarzes Loch mit Ring
                Vec3d[] b = Draw.basis(eye, mid);
                if (p < 0.4) {
                    double q = p / 0.4;
                    for (int i = 0; i < n; i += 2) {
                        Vec3d home = bodyPoint(i, feet, yaw, scale);
                        double h = hash(seed + i);
                        Vec3d pos = home.lerp(mid, smooth(Math.min(1, q * (0.8 + 0.4 * h))));
                        orb(glow, pos, 0.03, pal.cycle(h, 255), 230);
                    }
                    Draw.disc(solid, mid, b[0], b[1], 1.3 * smooth(q), 32, Palette.of(0, 240), Palette.of(0, 200));
                    Draw.ring(glow, mid, b[0], b[1], 1.3 * smooth(q), 1.3 * smooth(q) + 0.12, 1, 48, (ang, inner) -> pal.cycle(ang / TAU + t * 0.3, inner ? 255 : 0), null);
                } else {
                    double q = (p - 0.4) / 0.6;
                    int a = (int) (255 * (1 - q));
                    if (q < 0.2) Draw.glowDot(glow, mid, b, 3.5 * (1 - q * 5) + 0.3, Palette.of(0xFFFFFF, (int) (255 * (1 - q * 5))), pal.cycle(0.5, 0));
                    double hole = 0.6 * (1 - q);
                    Draw.disc(solid, mid, b[0], b[1], hole, 24, Palette.of(0, a), Palette.of(0, a));
                    Draw.ring(glow, mid, b[0], b[1], hole * 1.3, hole * 2.6, 0.25, 64, (ang, inner) -> pal.cycle(ang / TAU - t * 0.5, inner ? a : 0), null);
                    for (int k = 0; k < 3; k++) {
                        double rr = 0.5 + 7 * smooth(Math.min(1, q * (1 + k * 0.3)));
                        shapeBand(glow, feet.add(0, 0.03 + k * 0.01, 0), rr, 0.05, 0, 0, (int) (a * (1 - k * 0.25)), k * 0.2);
                    }
                }
            }
            case Aurora -> {
                // Die Seele steigt auf: leuchtende Silhouette mit Heiligenschein, Lichtstrahl, fallende Federn
                double rise = smooth(p) * 3.2;
                int a = (int) (255 * (1 - smooth(Math.max(0, (p - 0.5) / 0.5))));
                for (int i = 0; i < n; i++) {
                    Vec3d pos = bodyPoint(i, feet, yaw, scale).add(Math.sin(t * 3 + i) * 0.02, rise, 0);
                    Vec3d[] pb = Draw.basis(eye, pos);
                    Draw.billboard(glow, pos, pb, 0.05 * scale, Palette.mix(0xFFFFFF, pal.primary, hash(i), (int) (a * 0.6)));
                }
                Draw.ringFlat(glow, pal, feet.add(0, 2.25 * scale + rise, 0), 0.22, 0.32, 40, t * 0.3, a, a);
                beam(feet, 0.7, 30, (int) (200 * (1 - p)));
                for (int i = 0; i < 26; i++) {
                    double h = hash(seed * 3 + i);
                    double fall = (p * 1.3 + h) % 1.0;
                    double ang = h * TAU + fall * 4;
                    Vec3d pt = feet.add(Math.cos(ang) * (0.6 + h * 1.6), 4.5 * (1 - fall), Math.sin(ang) * (0.6 + h * 1.6));
                    bit(Kind.FEATHER, pt, Vec3d.ZERO, 0.08, 1 - p, fall * 3, ang, h);
                }
                flowerBand(feet.add(0, 0.03, 0), 1 + 3 * smooth(Math.min(1, p / 0.5)), 0.12, t * 0.3, (int) (220 * (1 - p)));
            }
            case Synthwave -> {
                // Glitch: Pixel-Silhouette zittert, zerfaellt und faellt; Quadrat-Wellen
                long frame = (long) (t * 14);
                double q = Math.max(0, p - 0.15) / 0.85;
                for (int i = 0; i < n; i++) {
                    double h = hash(seed + i * 0.7);
                    double jitter = (hash(i * 3.1 + frame) - 0.5) * 0.35 * Math.min(1, p * 5);
                    Vec3d home = bodyPoint(i, feet, yaw, scale);
                    Vec3d out = home.subtract(mid).multiply(1, 0, 1);
                    Vec3d pos = home.add(jitter, 0, 0).add(out.multiply(q * 3 * h)).add(0, -q * q * 2.2 * (0.4 + h) + q * 1.2 * h, 0);
                    if (pos.y < feet.y) pos = new Vec3d(pos.x, feet.y + 0.02, pos.z);
                    int a = (int) (255 * (1 - smooth(Math.max(0, (q - 0.5) / 0.5))));
                    Vec3d[] pb = Draw.basis(eye, pos);
                    Draw.billboard(glow, pos, pb, 0.06 * scale, pal.cycle(h + (hash(frame + i) > 0.9 ? 0.5 : 0), a));
                }
                for (int k = 0; k < 3; k++) {
                    double rr = 0.4 + 6 * smooth(Math.min(1, Math.max(0, p - k * 0.1) / 0.5));
                    shapeBand(glow, feet.add(0, 0.03, 0), rr, 0.06, 4, Math.PI / 4, (int) (230 * (1 - p)), k * 0.3);
                }
            }
        }
        graveCross(feet, yaw, scale, p);
    }

    /** Grabkreuz, das aus dem Boden steigt, steht und verblasst. */
    private void graveCross(Vec3d feet, double yaw, double scale, double p) {
        double up = smooth(MathHelper.clamp((p - 0.1) / 0.3, 0, 1));
        int a = (int) (255 * (1 - smooth(MathHelper.clamp((p - 0.75) / 0.25, 0, 1))));
        if (up <= 0 || a <= 0) return;
        double s = scale * 1.1;
        Vec3d base = feet.add(0, -2.6 * s * (1 - up), 0);
        double c = Math.cos(yaw), sn = Math.sin(yaw);
        crossBox(base, -0.18 * s, 0, -0.18 * s, 0.18 * s, 2.6 * s, 0.18 * s, c, sn, a);
        crossBox(base, -0.75 * s, 1.65 * s, -0.18 * s, 0.75 * s, 2.0 * s, 0.18 * s, c, sn, a);
    }

    private void crossBox(Vec3d o, double x0, double y0, double z0, double x1, double y1, double z1, double c, double s, int a) {
        Vec3d[] v = new Vec3d[8];
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? x0 : x1, y = (i & 2) == 0 ? y0 : y1, z = (i & 4) == 0 ? z0 : z1;
            v[i] = o.add(x * c - z * s, y, x * s + z * c);
        }
        int[][] faces = {{0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}};
        // Heller Stein-Ton, leicht in der Designfarbe
        int tone = Palette.rgb(Palette.mix(Palette.lighten(pal.primary, 0.55), 0xE8D2A8, 0.5, 255));
        Color fill = Palette.of(tone, (int) (a * 0.45));
        for (int[] f : faces) Draw.quad(solid, v[f[0]], v[f[1]], v[f[2]], v[f[3]], fill, fill, fill, fill);
        int[][] edges = {{0, 1}, {1, 3}, {3, 2}, {2, 0}, {4, 5}, {5, 7}, {7, 6}, {6, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        Color edge = pal.cycle(t * 0.2, a);
        for (int[] e : edges) Draw.line(glow, v[e[0]], v[e[1]], edge, edge);
    }

    /** Senkrechter Lichtstrahl bis {@code height} Bloecke hoch. */
    private void beam(Vec3d feet, double r, double height, int a) {
        if (a <= 0) return;
        for (int i = 0; i < 20; i++) {
            double a0 = TAU * i / 20 + t, a1 = TAU * (i + 1) / 20 + t;
            Vec3d b0 = feet.add(Math.cos(a0) * r, 0, Math.sin(a0) * r), b1 = feet.add(Math.cos(a1) * r, 0, Math.sin(a1) * r);
            double f = near(b0.add(0, 1, 0));
            int al = (int) (a * f);
            Draw.quad(glow, b0, b0.add(0, height, 0), b1.add(0, height, 0), b1, pal.cycle(i / 20.0, al), pal.cycle(i / 20.0, 0), pal.cycle((i + 1) / 20.0, 0), pal.cycle((i + 1) / 20.0, al));
        }
    }

    /**
     * Totem-Pop: drei Ringe (wie ein Gyroskop) wachsen um die Person, dazu je Design ein Extra.
     * {@code p} = 0..1.
     */
    public void totem(Vec3d feet, double height, double p) {
        Vec3d mid = feet.add(0, height * 0.55, 0);
        double r = 0.4 + 2.4 * smooth(Math.min(1, p / 0.7));
        int a = (int) (255 * (1 - smooth(p)));
        double spin = t * 2;
        Vec3d[] axesU = {new Vec3d(1, 0, 0), new Vec3d(1, 0, 0), new Vec3d(0, 0, 1)};
        Vec3d[] axesV = {new Vec3d(0, 0, 1), new Vec3d(0, 1, 0), new Vec3d(0, 1, 0)};
        for (int k = 0; k < 3; k++) {
            Vec3d u = Draw.rotateY(axesU[k], spin + k), v = Draw.rotateY(axesV[k], spin + k);
            final int kk = k;
            double f = near(mid.add(u.multiply(r)));
            int al = (int) (a * Math.max(0.35, f));
            if (design == Design.Synthwave) {
                for (int s = 0; s < 4; s++) {
                    double a0 = TAU * s / 4 + Math.PI / 4, a1 = TAU * (s + 1) / 4 + Math.PI / 4;
                    Vec3d p0 = mid.add(u.multiply(Math.cos(a0) * r)).add(v.multiply(Math.sin(a0) * r));
                    Vec3d p1 = mid.add(u.multiply(Math.cos(a1) * r)).add(v.multiply(Math.sin(a1) * r));
                    Draw.line(glow, p0, p1, pal.cycle(k / 3.0, al), pal.cycle(k / 3.0 + 0.3, al));
                }
            } else {
                Draw.ring(glow, mid, u, v, r * 0.92, r, 1, 56, (ang, inner) -> pal.cycle(ang / TAU + kk / 3.0, inner ? al / 3 : al), null);
            }
        }
        // Totem-Gold als Grundton, dann das Design-Extra
        Vec3d[] b = Draw.basis(eye, mid);
        if (p < 0.3) Draw.glowDot(glow, mid, b, 0.5 + 2 * p, Palette.of(0xFFE070, (int) (200 * (1 - p / 0.3) * near(mid))), Palette.of(0xFFB000, 0));
        switch (design) {
            case Cyber -> shapeBand(glow, feet.add(0, 0.03, 0), r * 1.2, 0.1, 6, spin * 0.3, a, 0);
            case Inferno -> {
                for (int i = 0; i < 20; i++) {
                    double ang = TAU * i / 20;
                    flame(glow, feet.add(Math.cos(ang) * r, 0, Math.sin(ang) * r), (0.4 + 0.5 * flicker(i, t)) * (1 - p), 0.12, a);
                }
            }
            case Void -> Draw.disc(solid, mid, b[0], b[1], 0.6 * (1 - p), 24, Palette.of(0, (int) (a * 0.8 * near(mid))), Palette.of(0, 0));
            case Aurora -> {
                Draw.ringFlat(glow, pal, feet.add(0, height + 0.3 + p * 1.5, 0), 0.25 + p, 0.35 + p, 40, t * 0.3, a, 0);
                beam(feet, 0.5, 8, (int) (a * 0.6));
            }
            case Synthwave -> shapeBand(glow, feet.add(0, 0.03, 0), r * 1.2, 0.1, 4, Math.PI / 4, a, 0);
        }
    }

    private static double smooth(double x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }
}

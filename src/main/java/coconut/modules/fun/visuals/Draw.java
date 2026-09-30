package coconut.modules.fun.visuals;

import coconut.render.Renderer3D;
import coconut.util.render.color.Color;
import net.minecraft.util.math.Vec3d;

/** Formen fuer Fun Visuals auf einem {@link Renderer3D}: Dreiecke, Ringe, Scheiben, Wuerfel, Billboards. */
public final class Draw {
    private Draw() {}

    public static void tri(Renderer3D r, Vec3d a, Vec3d b, Vec3d c, Color ca, Color cb, Color cc) {
        // Renderer3D.quad: Punkt 1 bekommt "unten links", 2 "oben links", 3 "oben rechts", 4 "unten rechts"
        r.quad(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, c.x, c.y, c.z, cb, cc, cc, ca);
    }

    public static void quad(Renderer3D r, Vec3d a, Vec3d b, Vec3d c, Vec3d d, Color ca, Color cb, Color cc, Color cd) {
        r.quad(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, d.x, d.y, d.z, cb, cc, cd, ca);
    }

    public static void line(Renderer3D r, Vec3d a, Vec3d b, Color ca, Color cb) {
        r.line(a.x, a.y, a.z, b.x, b.y, b.z, ca, cb);
    }

    /** Waagrechter Ring (Kreisband) um {@code center}, innen und aussen je eine Farbe. */
    public static void ringFlat(Renderer3D r, Vec3d center, double inner, double outer, int segments, Color innerColor, Color outerColor) {
        for (int i = 0; i < segments; i++) {
            double a0 = Math.PI * 2 * i / segments, a1 = Math.PI * 2 * (i + 1) / segments;
            quad(r,
                center.add(Math.cos(a0) * inner, 0, Math.sin(a0) * inner),
                center.add(Math.cos(a0) * outer, 0, Math.sin(a0) * outer),
                center.add(Math.cos(a1) * outer, 0, Math.sin(a1) * outer),
                center.add(Math.cos(a1) * inner, 0, Math.sin(a1) * inner),
                innerColor, outerColor, outerColor, innerColor);
        }
    }

    /** Vierzackiger Glitzerstern, zur Kamera gedreht. */
    public static void sparkle(Renderer3D r, Vec3d p, Vec3d[] basis, double size, Color core) {
        Color clear = alpha(core, 0);
        Vec3d u = basis[0].multiply(size), v = basis[1].multiply(size);
        Vec3d uw = basis[0].multiply(size * 0.18), vw = basis[1].multiply(size * 0.18);
        quad(r, p.subtract(u), p.add(vw), p.add(u), p.subtract(vw), clear, core, clear, core);
        quad(r, p.subtract(v), p.add(uw), p.add(v), p.subtract(uw), clear, core, clear, core);
    }

    /** Kreisband in einer beliebigen Ebene (Achsen {@code u}, {@code v}); {@code squash} staucht v (Ellipse). */
    public static void ring(Renderer3D r, Vec3d center, Vec3d u, Vec3d v, double inner, double outer, double squash, int segments,
                            ColorAt colorAt, AngleFilter filter) {
        for (int i = 0; i < segments; i++) {
            double a0 = Math.PI * 2 * i / segments, a1 = Math.PI * 2 * (i + 1) / segments;
            if (filter != null && !filter.keep((a0 + a1) / 2)) continue;
            Vec3d d0 = u.multiply(Math.cos(a0)).add(v.multiply(Math.sin(a0) * squash));
            Vec3d d1 = u.multiply(Math.cos(a1)).add(v.multiply(Math.sin(a1) * squash));
            quad(r, center.add(d0.multiply(inner)), center.add(d0.multiply(outer)), center.add(d1.multiply(outer)), center.add(d1.multiply(inner)),
                colorAt.at(a0, true), colorAt.at(a0, false), colorAt.at(a1, false), colorAt.at(a1, true));
        }
    }

    /** Gefuellte Scheibe (Faecher) mit Mitte- und Randfarbe. */
    public static void disc(Renderer3D r, Vec3d center, Vec3d u, Vec3d v, double radius, int segments, Color middle, Color edge) {
        for (int i = 0; i < segments; i++) {
            double a0 = Math.PI * 2 * i / segments, a1 = Math.PI * 2 * (i + 1) / segments;
            tri(r, center, center.add(u.multiply(Math.cos(a0) * radius)).add(v.multiply(Math.sin(a0) * radius)),
                center.add(u.multiply(Math.cos(a1) * radius)).add(v.multiply(Math.sin(a1) * radius)), middle, edge, edge);
        }
    }

    /** Quadrat, das zum Betrachter zeigt ({@code u}/{@code v} aus {@link #basis}). */
    public static void billboard(Renderer3D r, Vec3d p, Vec3d[] basis, double size, Color c) {
        Vec3d u = basis[0].multiply(size), v = basis[1].multiply(size);
        quad(r, p.subtract(u).subtract(v), p.subtract(u).add(v), p.add(u).add(v), p.add(u).subtract(v), c, c, c, c);
    }

    /** Leuchtpunkt: helle Mitte, weicher Rand (Faecher mit 8 Ecken). */
    public static void glowDot(Renderer3D r, Vec3d p, Vec3d[] basis, double size, Color core, Color rim) {
        disc(r, p, basis[0], basis[1], size, 10, core, rim);
    }

    /** Zwei Achsen senkrecht zur Blickrichtung von {@code eye} auf {@code p}. */
    public static Vec3d[] basis(Vec3d eye, Vec3d p) {
        Vec3d d = p.subtract(eye);
        if (d.lengthSquared() < 1e-6) d = new Vec3d(0, 0, 1);
        d = d.normalize();
        Vec3d up0 = Math.abs(d.y) > 0.98 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d right = d.crossProduct(up0).normalize();
        Vec3d up = right.crossProduct(d).normalize();
        return new Vec3d[] {right, up};
    }

    /** Gedrehter Wuerfel mit Kantenlaenge {@code 2*s}; Oberseite heller, fuer den Leucht-Look. */
    public static void cube(Renderer3D r, Vec3d c, double s, double rotX, double rotY, Color base, Color lines, Renderer3D lineTarget) {
        Vec3d[] v = new Vec3d[8];
        for (int i = 0; i < 8; i++) {
            Vec3d p = new Vec3d((i & 1) == 0 ? -s : s, (i & 2) == 0 ? -s : s, (i & 4) == 0 ? -s : s);
            p = rotateX(p, rotX);
            p = rotateY(p, rotY);
            v[i] = c.add(p);
        }
        int[][] faces = {{0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}};
        for (int f = 0; f < 6; f++) {
            int[] q = faces[f];
            Color col = f == 3 ? brighter(base, 60) : f == 2 ? darker(base, 40) : base;
            quad(r, v[q[0]], v[q[1]], v[q[2]], v[q[3]], col, col, col, col);
        }
        if (lineTarget != null && lines != null) {
            int[][] edges = {{0, 1}, {1, 3}, {3, 2}, {2, 0}, {4, 5}, {5, 7}, {7, 6}, {6, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
            for (int[] e : edges) line(lineTarget, v[e[0]], v[e[1]], lines, lines);
        }
    }

    public static Vec3d rotateX(Vec3d p, double a) {
        double c = Math.cos(a), s = Math.sin(a);
        return new Vec3d(p.x, p.y * c - p.z * s, p.y * s + p.z * c);
    }

    public static Vec3d rotateY(Vec3d p, double a) {
        double c = Math.cos(a), s = Math.sin(a);
        return new Vec3d(p.x * c + p.z * s, p.y, -p.x * s + p.z * c);
    }

    public static Color brighter(Color c, int by) {
        return new Color(Math.min(255, c.r + by), Math.min(255, c.g + by), Math.min(255, c.b + by), c.a);
    }

    public static Color darker(Color c, int by) {
        return new Color(Math.max(0, c.r - by), Math.max(0, c.g - by), Math.max(0, c.b - by), c.a);
    }

    public static Color alpha(Color c, int a) {
        return new Color(c.r, c.g, c.b, Math.max(0, Math.min(255, a)));
    }

    @FunctionalInterface
    public interface ColorAt {
        Color at(double angle, boolean inner);
    }

    @FunctionalInterface
    public interface AngleFilter {
        boolean keep(double angle);
    }
}

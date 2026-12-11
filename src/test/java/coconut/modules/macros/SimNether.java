package coconut.modules.macros;

import coconut.modules.macros.SimWorld.Kind;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.Random;

/**
 * Erzeugt einen Nether wie auf HugoSMP: Netherrack mit Basalt/Schwarzstein, Kies, Magma, Seelensand und Lavataschen,
 * Debris um Hoehe 15 - und darin Krater (Betten, TNT) und fremde Gaenge, deren Debris schon geholt ist. Der Luftanteil
 * auf Tunnelhoehe schwankt von Gegend zu Gegend (32x32-Felder) um einen Mittelwert.
 */
final class SimNether {
    /**
     * @param air mittlerer Luftanteil auf Tunnelhoehe (0,5 = die Haelfte des Netherracks weg)
     * @param spread so weit weicht eine Gegend davon ab (0,3: 20 % bis 80 %)
     * @param tunnels Anteil fremder Gaenge an der weggesprengten/gegrabenen Luft (Rest Krater)
     * @param lavaPockets Lavataschen je Chunk
     * @param lavaCraters Anteil Krater mit Lava am Boden
     * @param debrisPerChunk echtes Debris je Chunk (Adern 1-3)
     * @param fakeRate Anteil falscher Debris in verdeckten Bloecken
     */
    record Params(long seed, int size, int tunnelY, double air, double spread, double tunnels, double lavaPockets,
                  double lavaCraters, double soulSand, double gravel, double debrisPerChunk, double fakeRate) {
        static Params of(long seed, double air) {
            return new Params(seed, 256, 15, air, 0.3, 0.3, 0.6, 0.15, 0.6, 0.8, 2.2, 0.01);
        }

        Params air(double air, double spread) {
            return new Params(seed, size, tunnelY, air, spread, tunnels, lavaPockets, lavaCraters, soulSand, gravel, debrisPerChunk, fakeRate);
        }

        Params lava(double pockets, double craters) {
            return new Params(seed, size, tunnelY, air, spread, tunnels, pockets, craters, soulSand, gravel, debrisPerChunk, fakeRate);
        }

        Params tunnels(double tunnels) {
            return new Params(seed, size, tunnelY, air, spread, tunnels, lavaPockets, lavaCraters, soulSand, gravel, debrisPerChunk, fakeRate);
        }

        Params soulSand(double soulSand, double gravel) {
            return new Params(seed, size, tunnelY, air, spread, tunnels, lavaPockets, lavaCraters, soulSand, gravel, debrisPerChunk, fakeRate);
        }
    }

    static final int HEIGHT = 64;
    private static final int ZONE = 32;

    private SimNether() {}

    static SimWorld generate(Params p) {
        int half = p.size() / 2;
        SimWorld w = new SimWorld(-half, -half, p.size(), HEIGHT, p.size(), p.seed());
        Random r = new Random(p.seed());
        int x0 = -half, x1 = half - 1;
        for (int x = x0; x <= x1; x++) {
            for (int z = x0; z <= x1; z++) {
                for (int y = 0; y < HEIGHT; y++) {
                    boolean bedrock = y == 0 || y < 5 && r.nextInt(5) >= y;
                    w.put(x, y, z, bedrock ? Kind.BEDROCK : Kind.NETHERRACK);
                }
            }
        }
        int chunks = (p.size() / 16) * (p.size() / 16);
        for (int i = 0; i < chunks * 3; i++) blob(w, r, x0, x1, 5, 50, r.nextBoolean() ? Kind.BASALT : Kind.BLACKSTONE, 1.5 + r.nextDouble());
        for (int i = 0; i < chunks * p.gravel(); i++) blob(w, r, x0, x1, 5, 40, Kind.GRAVEL, 1 + r.nextDouble());
        for (int i = 0; i < chunks * 1.5; i++) blob(w, r, x0, x1, 5, 40, Kind.MAGMA, 0.8 + r.nextDouble() * 0.6);
        for (int i = 0; i < chunks * p.soulSand(); i++) blob(w, r, x0, x1, p.tunnelY() - 6, p.tunnelY() + 2, Kind.SOUL_SAND, 1.5 + r.nextDouble() * 1.5);
        for (int i = 0; i < chunks * p.lavaPockets(); i++) blob(w, r, x0, x1, 6, 32, Kind.LAVA, 0.8 + r.nextDouble() * 1.2);
        // Debris: Adern um Hoehe 15 (Dreieck 8..22)
        int debris = (int) Math.round(chunks * p.debrisPerChunk());
        for (int i = 0; i < debris; ) {
            int x = x0 + 2 + r.nextInt(p.size() - 4), z = x0 + 2 + r.nextInt(p.size() - 4);
            int y = 8 + (r.nextInt(8) + r.nextInt(8));
            int vein = 1 + r.nextInt(3);
            for (int k = 0; k < vein && i < debris; k++, i++) {
                if (w.truth(x, y, z) != Kind.LAVA) w.put(x, y, z, Kind.DEBRIS);
                Direction d = Direction.values()[r.nextInt(6)];
                x += d.getOffsetX();
                y = Math.max(6, Math.min(30, y + d.getOffsetY()));
                z += d.getOffsetZ();
            }
        }
        // Gegenden: je 32x32 ein eigener Luftanteil
        for (int zx = x0; zx <= x1; zx += ZONE) {
            for (int zz = x0; zz <= x1; zz += ZONE) {
                double target = Math.max(0, Math.min(0.85, p.air() + p.spread() * (r.nextDouble() * 2 - 1)));
                carveZone(w, r, p, zx, zz, Math.min(x1, zx + ZONE - 1), Math.min(x1, zz + ZONE - 1), target);
            }
        }
        spillLava(w, x0, x1);
        w.fakeRate = p.fakeRate();
        w.initialReveal();
        return w;
    }

    private static void blob(SimWorld w, Random r, int x0, int x1, int yMin, int yMax, Kind k, double radius) {
        int cx = x0 + r.nextInt(x1 - x0 + 1), cz = x0 + r.nextInt(x1 - x0 + 1);
        int cy = yMin + r.nextInt(Math.max(1, yMax - yMin + 1));
        int ri = (int) Math.ceil(radius);
        for (int dx = -ri; dx <= ri; dx++) {
            for (int dy = -ri; dy <= ri; dy++) {
                for (int dz = -ri; dz <= ri; dz++) {
                    if (dx * dx + dy * dy * 1.5 + dz * dz > radius * radius) continue;
                    Kind old = w.truth(cx + dx, cy + dy, cz + dz);
                    if (old == Kind.BEDROCK || old == Kind.DEBRIS) continue;
                    w.put(cx + dx, cy + dy, cz + dz, k);
                }
            }
        }
    }

    private static void carveZone(SimWorld w, Random r, SimNether.Params p, int minX, int minZ, int maxX, int maxZ, double target) {
        int y0 = p.tunnelY() - 2, y1 = p.tunnelY() + 3;
        for (int guard = 0; guard < 400 && w.airShare(minX, minZ, maxX, maxZ, y0, y1) < target; guard++) {
            int cx = minX + r.nextInt(maxX - minX + 1), cz = minZ + r.nextInt(maxZ - minZ + 1);
            if (r.nextDouble() < p.tunnels()) tunnel(w, r, cx, p.tunnelY() - 3 + r.nextInt(6), cz);
            else crater(w, r, p, cx, p.tunnelY() - 5 + r.nextInt(11), cz);
        }
    }

    /** Krater (Bett/TNT): Kugel mit rauem Rand; Debris haelt der Explosion stand, ist aber schon geholt. */
    private static void crater(SimWorld w, Random r, Params p, int cx, int cy, int cz) {
        double radius = 2.5 + r.nextDouble() * 2.8;
        int ri = (int) Math.ceil(radius + 1);
        boolean lava = r.nextDouble() < p.lavaCraters();
        for (int dx = -ri - 2; dx <= ri + 2; dx++) {
            for (int dy = -ri - 2; dy <= ri + 2; dy++) {
                for (int dz = -ri - 2; dz <= ri + 2; dz++) {
                    int x = cx + dx, y = cy + dy, z = cz + dz;
                    double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    Kind old = w.truth(x, y, z);
                    if (old == Kind.DEBRIS && d <= radius + 2.5) w.put(x, y, z, Kind.NETHERRACK);
                    if (d > radius + (r.nextDouble() - 0.5) * 1.2 || y < 1) continue;
                    if (old == Kind.BEDROCK || old == Kind.OBSIDIAN) continue;
                    w.put(x, y, z, lava && dy <= -radius * 0.45 ? Kind.LAVA : Kind.AIR);
                }
            }
        }
    }

    /** Fremder Gang: 1x2 (oder 2x2), gerade mit Knicken; was der Graeber dabei sah (2 Schritte), ist geholt. */
    private static void tunnel(SimWorld w, Random r, int x, int y, int z) {
        Direction d = Direction.fromHorizontalQuarterTurns(r.nextInt(4));
        int length = 10 + r.nextInt(35);
        boolean wide = r.nextInt(4) == 0;
        for (int i = 0; i < length; i++) {
            for (int h = 0; h < 2; h++) {
                dig(w, x, y + h, z);
                if (wide) dig(w, x + d.rotateYClockwise().getOffsetX(), y + h, z + d.rotateYClockwise().getOffsetZ());
            }
            x += d.getOffsetX();
            z += d.getOffsetZ();
            if (r.nextInt(12) == 0) d = r.nextBoolean() ? d.rotateYClockwise() : d.rotateYCounterclockwise();
        }
    }

    private static void dig(SimWorld w, int x, int y, int z) {
        Kind old = w.truth(x, y, z);
        if (old == Kind.BEDROCK || y < 1) return;
        w.put(x, y, z, Kind.AIR);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) <= 2 && w.truth(x + dx, y + dy, z + dz) == Kind.DEBRIS)
                        w.put(x + dx, y + dy, z + dz, Kind.NETHERRACK);
                }
            }
        }
    }

    /** Freigelegte Lava laeuft aus: nach unten beliebig, zur Seite bis 3 Bloecke (auf Boden). */
    private static void spillLava(SimWorld w, int x0, int x1) {
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        for (int x = x0; x <= x1; x++) {
            for (int z = x0; z <= x1; z++) {
                for (int y = 1; y < HEIGHT; y++) {
                    if (w.truth(x, y, z) != Kind.LAVA) continue;
                    for (Direction d : Direction.values()) {
                        if (d == Direction.UP) continue;
                        if (w.truth(x + d.getOffsetX(), y + d.getOffsetY(), z + d.getOffsetZ()) == Kind.AIR) {
                            queue.add(new int[] {x, y, z, 0});
                            break;
                        }
                    }
                }
            }
        }
        int guard = 0;
        while (!queue.isEmpty() && guard++ < 200_000) {
            int[] c = queue.poll();
            int x = c[0], y = c[1], z = c[2], spread = c[3];
            if (w.truth(x, y - 1, z) == Kind.AIR) {
                w.put(x, y - 1, z, Kind.LAVA);
                queue.add(new int[] {x, y - 1, z, 0});
                continue;
            }
            if (spread >= 3) continue;
            for (Direction d : Direction.Type.HORIZONTAL) {
                int nx = x + d.getOffsetX(), nz = z + d.getOffsetZ();
                if (w.truth(nx, y, nz) != Kind.AIR || !w.inside(nx, nz)) continue;
                w.put(nx, y, nz, Kind.LAVA);
                queue.add(new int[] {nx, y, nz, spread + 1});
            }
        }
    }

    /** Ein Platz zum Ankommen (/rtp): Fuss- und Kopffeld frei, fester Boden ohne Gefahr. */
    static BlockPos landing(SimWorld w, Random r, int tunnelY, int margin) {
        int span = w.sx - 2 * margin;
        for (int tries = 0; tries < 2000; tries++) {
            int x = w.x0 + margin + r.nextInt(span), z = w.z0 + margin + r.nextInt(span);
            for (int y = tunnelY + 14; y >= tunnelY - 4; y--) {
                if (standable(w, x, y, z)) return new BlockPos(x, y, z);
            }
        }
        int x = w.x0 + w.sx / 2, z = w.z0 + w.sz / 2, y = tunnelY + 6;
        w.put(x, y, z, Kind.AIR);
        w.put(x, y + 1, z, Kind.AIR);
        w.put(x, y - 1, z, Kind.NETHERRACK);
        w.set(new BlockPos(x, y, z), Kind.AIR);
        return new BlockPos(x, y, z);
    }

    static boolean standable(SimWorld w, int x, int y, int z) {
        if (w.truth(x, y, z) != Kind.AIR || w.truth(x, y + 1, z) != Kind.AIR) return false;
        Kind floor = w.truth(x, y - 1, z);
        if (!floor.collides() || floor == Kind.MAGMA || floor == Kind.GRAVEL) return false;
        for (Direction d : Direction.Type.HORIZONTAL) {
            if (w.truth(x + d.getOffsetX(), y, z + d.getOffsetZ()) == Kind.LAVA) return false;
            if (w.truth(x + d.getOffsetX(), y + 1, z + d.getOffsetZ()) == Kind.LAVA) return false;
        }
        return true;
    }
}

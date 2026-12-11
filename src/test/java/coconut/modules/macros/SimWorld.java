package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;

import java.util.BitSet;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Nachgebauter Nether fuer die Szenario-Tests: ein Gitter aus Blockarten, dazu die Sicht des Clients mit Anti-Xray.
 * <p>
 * Anti-Xray wie auf dem Server (so nimmt es auch DebrisTunnel an): echt sind Bloecke bis 2 Schritte von Luft/Lava, beim
 * Laden wie nach jedem Abbau. Alles Tiefere zeigt der Client falsch - meist Netherrack, manchmal ein falsches Debris
 * (oder Magma). Abgleich mit den echten Logs: 57 Erzfunde/h bei 20-37 Debris/h - falsches Debris kommt also kaum
 * in Sicht.
 */
final class SimWorld {
    enum Kind {
        AIR(0, false), NETHERRACK(0.4f, true), BASALT(1.25f, true), BLACKSTONE(1.5f, true), SOUL_SAND(0.5f, false),
        GRAVEL(0.6f, false), MAGMA(0.5f, true), LAVA(100, false), DEBRIS(30, true), BEDROCK(-1, false),
        OBSIDIAN(50, true), COBBLE(2, true);

        final float hardness;
        final boolean pickaxe;

        Kind(float hardness, boolean pickaxe) {
            this.hardness = hardness;
            this.pickaxe = pickaxe;
        }

        boolean transparent() {
            return this == AIR || this == LAVA;
        }

        boolean collides() {
            return this != AIR && this != LAVA;
        }

        double top() {
            return this == SOUL_SAND ? 0.875 : collides() ? 1 : 0;
        }

        String id() {
            return "minecraft:" + switch (this) {
                case DEBRIS -> "ancient_debris";
                case MAGMA -> "magma_block";
                case COBBLE -> "cobblestone";
                default -> name().toLowerCase();
            };
        }
    }

    private static final Kind[] KINDS = Kind.values();

    final int x0, z0, sx, sy, sz;
    private final byte[] truth;
    private final BitSet revealed;
    private final long seed;
    /** Anteil falscher Debris in verdeckten Bloecken (Anti-Xray). */
    double fakeRate = 0.01;
    /** Anteil falscher Magmabloecke in verdeckten Bloecken (Anti-Xray zeigt Magma, wo Netherrack ist). */
    double fakeMagma = 0;
    /**
     * Lavafluss wie im Nether: fliessende Lava hat eine Stufe 1-7 (Quelle: kein Eintrag). Nur was neben frisch
     * geoeffneten Feldern liegt, fliesst - die erzeugte Welt gilt als ausgeflossen.
     */
    private final Map<Long, Integer> lavaLevel = new HashMap<>();
    /** Lava, die fliessen soll, und ab welchem Schritt (wie im Spiel: 10 Ticks nach der Aenderung nebenan). */
    private final Map<Long, Integer> lavaDue = new HashMap<>();
    private int flowClock;
    int lavaFlowed;

    SimWorld(int x0, int z0, int sx, int sy, int sz, long seed) {
        this.x0 = x0;
        this.z0 = z0;
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        this.seed = seed;
        truth = new byte[sx * sy * sz];
        revealed = new BitSet(sx * sy * sz);
    }

    int index(int x, int y, int z) {
        int ix = x - x0, iz = z - z0;
        if (ix < 0 || iz < 0 || y < 0 || ix >= sx || iz >= sz || y >= sy) return -1;
        return (ix * sz + iz) * sy + y;
    }

    boolean inside(int x, int z) {
        int ix = x - x0, iz = z - z0;
        return ix >= 0 && iz >= 0 && ix < sx && iz < sz;
    }

    Kind truth(int x, int y, int z) {
        int i = index(x, y, z);
        if (i >= 0) return KINDS[truth[i]];
        return y < 0 || !inside(x, z) ? Kind.BEDROCK : Kind.NETHERRACK;
    }

    Kind truth(BlockPos p) {
        return truth(p.getX(), p.getY(), p.getZ());
    }

    /** Was der Client sieht. */
    Kind view(int x, int y, int z) {
        int i = index(x, y, z);
        if (i < 0) return truth(x, y, z);
        if (revealed.get(i)) return KINDS[truth[i]];
        return fake(x, y, z);
    }

    Kind view(BlockPos p) {
        return view(p.getX(), p.getY(), p.getZ());
    }

    boolean revealed(BlockPos p) {
        int i = index(p.getX(), p.getY(), p.getZ());
        return i >= 0 && revealed.get(i);
    }

    private Kind fake(int x, int y, int z) {
        long h = seed ^ BlockPos.asLong(x, y, z) * 0x9E3779B97F4A7C15L;
        h ^= h >>> 31;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 29;
        double u = (h >>> 11) * 0x1.0p-53;
        return u < fakeRate ? Kind.DEBRIS : u < fakeRate + fakeMagma ? Kind.MAGMA : Kind.NETHERRACK;
    }

    /** Beim Erzeugen: ohne Anti-Xray-Folgen setzen. */
    void put(int x, int y, int z, Kind k) {
        int i = index(x, y, z);
        if (i >= 0) truth[i] = (byte) k.ordinal();
    }

    /** Im Spiel: setzen, und wird es durchsichtig, die Umgebung (2 Schritte) echt zeigen. */
    void set(BlockPos p, Kind k) {
        int i = index(p.getX(), p.getY(), p.getZ());
        if (i < 0) return;
        truth[i] = (byte) k.ordinal();
        revealed.set(i);
        if (k != Kind.LAVA) lavaLevel.remove(p.asLong());
        if (k.transparent()) reveal(p.getX(), p.getY(), p.getZ(), 2);
        if (k == Kind.AIR) {
            for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.values()) {
                if (d == net.minecraft.util.math.Direction.DOWN) continue; // Lava darunter steigt nicht
                BlockPos n = p.offset(d);
                if (truth(n) == Kind.LAVA) lavaDue.putIfAbsent(n.asLong(), flowClock + 10);
            }
        }
    }

    private void settleLava() {
        for (int x = x0; x < x0 + sx; x++) {
            for (int z = z0; z < z0 + sz; z++) {
                for (int y = 0; y < sy; y++) {
                    if (truth(x, y, z) != Kind.LAVA) continue;
                    BlockPos p = new BlockPos(x, y, z);
                    for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.values()) {
                        if (d != net.minecraft.util.math.Direction.UP && truth(p.offset(d)) == Kind.AIR) {
                            lavaDue.putIfAbsent(p.asLong(), flowClock);
                            break;
                        }
                    }
                }
            }
        }
        for (int i = 0; i < 4000 && !lavaDue.isEmpty(); i++) flowTick();
        lavaFlowed = 0;
    }

    /** Zehn Ticks weiter (Test: ein ganzer Fluss-Schritt). */
    int flowStep() {
        int added = 0;
        for (int i = 0; i < 10; i++) added += flowTick();
        return added;
    }

    /**
     * Ein Tick Lavafluss (Nether: 10 Ticks je Schritt, gezaehlt ab der Aenderung nebenan). Kann sie nach unten, fliesst
     * sie nur nach unten (frisch, Stufe 1); sonst zur Seite mit Stufe+1 bis Stufe 7.
     * @return neu geflutete Felder
     */
    int flowTick() {
        flowClock++;
        if (lavaDue.isEmpty()) return 0;
        List<Long> now = new ArrayList<>();
        for (var e : lavaDue.entrySet()) if (e.getValue() <= flowClock) now.add(e.getKey());
        if (now.isEmpty()) return 0;
        for (long key : now) lavaDue.remove(key);
        int added = 0;
        for (long key : now) {
            BlockPos c = BlockPos.fromLong(key);
            if (truth(c) != Kind.LAVA) continue;
            int level = lavaLevel.getOrDefault(key, 0);
            BlockPos below = c.down();
            if (truth(below) == Kind.AIR && index(below.getX(), below.getY(), below.getZ()) >= 0) {
                added += flood(below, 1);
                continue;
            }
            if (level >= 7) continue;
            for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.Type.HORIZONTAL) {
                BlockPos n = c.offset(d);
                if (truth(n) == Kind.AIR && index(n.getX(), n.getY(), n.getZ()) >= 0) added += flood(n, level + 1);
            }
        }
        lavaFlowed += added;
        return added;
    }

    private int flood(BlockPos p, int level) {
        set(p, Kind.LAVA);
        lavaLevel.put(p.asLong(), level);
        lavaDue.put(p.asLong(), flowClock + 10);
        return 1;
    }

    private void reveal(int x, int y, int z, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius + Math.abs(dx); dy <= radius - Math.abs(dx); dy++) {
                int rest = radius - Math.abs(dx) - Math.abs(dy);
                for (int dz = -rest; dz <= rest; dz++) {
                    int i = index(x + dx, y + dy, z + dz);
                    if (i >= 0) revealed.set(i);
                }
            }
        }
    }

    /**
     * Nach dem Erzeugen: Lava neben offenen Feldern laeuft aus, bis alles ruht - im echten Nether liegt sie nie still
     * neben Luft, wenn man ankommt. Danach zeigt der Server, was bis 2 Schritte an Luft/Lava liegt, echt.
     */
    void initialReveal() {
        settleLava();
        revealed.clear();
        for (int x = x0; x < x0 + sx; x++) {
            for (int z = z0; z < z0 + sz; z++) {
                for (int y = 0; y < sy; y++) {
                    if (truth(x, y, z).transparent()) reveal(x, y, z, 2);
                }
            }
        }
    }

    /** Ein Abschnitt (16er-Wuerfel) zeigt dem Client irgendwo Debris. */
    boolean sectionHasDebris(int cx, int sy, int cz) {
        for (int x = cx << 4; x < (cx << 4) + 16; x++) {
            for (int z = cz << 4; z < (cz << 4) + 16; z++) {
                if (!inside(x, z)) continue;
                for (int y = Math.max(0, sy << 4); y < Math.min(this.sy, (sy << 4) + 16); y++) {
                    if (view(x, y, z) == Kind.DEBRIS) return true;
                }
            }
        }
        return false;
    }

    /** Luftanteil auf Hoehe {@code y0..y1} im Rechteck. */
    double airShare(int minX, int minZ, int maxX, int maxZ, int y0, int y1) {
        long air = 0, all = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = y0; y <= y1; y++) {
                    all++;
                    if (truth(x, y, z) == Kind.AIR) air++;
                }
            }
        }
        return all == 0 ? 0 : (double) air / all;
    }

    /** Echtes Debris im Rechteck. */
    int debrisCount(int minX, int minZ, int maxX, int maxZ, int y0, int y1) {
        int n = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = y0; y <= y1; y++) if (truth(x, y, z) == Kind.DEBRIS) n++;
            }
        }
        return n;
    }
}

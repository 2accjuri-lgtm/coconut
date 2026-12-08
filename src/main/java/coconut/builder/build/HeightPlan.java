package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.path.PathFinder;
import coconut.builder.schematic.Schematic;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Hoehenplan (Nutzer-Entscheidung "Saeulen + auf dem Bau stehen, vorab geplant"). Fuer die hohen Bloecke eines
 * Bandes ({@link SectionPlan#BAND} Ebenen), an die er von keinem zu Fuss erreichbaren Platz herankommt (Boden oder
 * schon Gebautes, das er begehen kann), werden vorab wenige Saeulen gewaehlt: gierig die, von deren Spitze aus
 * am meisten der noch nicht abgedeckten Bloecke gehen, je Aufwand (Hoehe, Weg). Jeder hohe Block gehoert danach
 * zu genau einer Saeule. Braucht der Planer ihn, baut der Builder genau diese Saeule und setzt oben alle ihre
 * Bloecke, bevor er absteigt - statt fuer jeden Block eine eigene Saeule zu suchen.
 *
 * <p>Die Abdeckung ist eine Schaetzung aus der Geometrie: ein Block geht von einem Platz aus, wenn ein tragender
 * Nachbar da ist, dessen Flaeche zum Block hin vom Auge aus zu sehen und in Reichweite ist. Tragend ist nur, was
 * verankert ist: steht schon, gehoert zu einem tieferen Band (kommt vorher), ist die Saeulenspitze - oder wird vom
 * selben Platz bzw. vom Boden aus vorher gesetzt (Kette, schrittweise gerechnet). Ob es wirklich geht (Ausrichtung,
 * Verdeckung), entscheidet oben der echte Loeser.
 */
final class HeightPlan {
    /** Nur zum Vergleich in Selbsttests: {@code AB_HEIGHTPLAN=0} plant Saeulen wie frueher je Block. */
    static final boolean ACTIVE = !"0".equals(System.getenv("AB_HEIGHTPLAN"));

    /** Geplant wird um den angefragten Block herum (waagerecht so weit) - grosse Bauten bleiben billig. */
    static final int WINDOW = 12;
    /** Eine Saeule lohnt sich erst ab so vielen Bloecken - einzelne nimmt die bisherige Suche (mit Loeser). */
    private static final int MIN_GAIN = 2;
    /** Hoechstens so viele Saeulen je Plan. */
    private static final int MAX_STANDS = 10;
    /** Etwas Abstand zur echten Reichweite (Schaetzung). */
    private static final double REACH_MARGIN = 0.15;
    /** So weit (waagerecht) um eine Saeule herum zaehlen Bloecke. */
    private static final int COVER_RADIUS = 5;
    /** Ketten (Block haelt sich am vorher gesetzten) werden hoechstens so viele Schritte weit gerechnet. */
    private static final int CHAIN_PASSES = 8;
    /** Aufwand in Ticks: fest je Saeule (hin, Anfang, Ende), je Block Hoehe (hoch und wieder herunter), je Laufschritt. */
    private static final double COST_FIXED = 80, COST_PER_HEIGHT = 30, COST_PER_WALK = 5;
    /** Aufschlag je Saeulenzelle in einer noch leeren Bauplan-Zelle (wird danach nachgebaut) - Saeulen daneben gewinnen. */
    private static final double COST_PLAN_CELL = 40;

    /** Eine geplante Saeule: Fusszelle unten, Hoehe, die ihr zugeordneten Bloecke (in Setz-Reihenfolge). */
    record Stand(int id, BlockPos base, int height, List<BlockPos> blocks) {
        int feetY() { return base.getY() + height; }
    }

    final int band;
    final long createdAt;
    /** Mitte des Fensters (der Block, fuer den zuerst geplant wurde). */
    final BlockPos center;
    private final Map<BlockPos, Stand> owner = new HashMap<>();
    private final List<Stand> stands = new ArrayList<>();
    private String summary = "";

    private HeightPlan(int band, long now, BlockPos center) {
        this.band = band;
        this.createdAt = now;
        this.center = center;
    }

    Stand owner(BlockPos p) { return owner.get(p); }
    String summary() { return summary; }
    boolean inWindow(BlockPos p) {
        return Math.abs(p.getX() - center.getX()) <= WINDOW - 3 && Math.abs(p.getZ() - center.getZ()) <= WINDOW - 3;
    }

    /** Diese Saeule ist erledigt bzw. ging nicht: ihre Bloecke gehoeren keiner Saeule mehr. */
    void release(Stand s) {
        stands.remove(s);
        for (BlockPos p : s.blocks()) owner.remove(p, s);
    }

    /** Dieser Block gehoert keiner Saeule mehr (ging von ihr aus doch nicht). */
    void drop(BlockPos p) {
        Stand s = owner.remove(p);
        if (s != null) s.blocks().remove(p);
    }

    /** Eine Flaeche eines Blocks, an der er sich festhalten kann: Richtung zum Nachbarn und dieser Nachbar. */
    private record Face(Direction dir, BlockPos n, boolean anchored) {}

    /**
     * Plan fuer das Band von {@code around} rechnen.
     *
     * @param flood   Laufkosten ab dem Spieler (wo er zu Fuss hinkommt), am Boden gerechnet
     * @param full    ganze Schematic (Saeulenzellen duerfen keine Bauplan-Zellen sein)
     * @param badBase Saeulenplaetze, die nicht gehen (schon gescheitert)
     * @param skip    Bloecke, die von einer Saeule aus schon einmal nicht gingen - nicht noch einmal planen
     * @param cellBlocked Saeulenzelle verboten (Bauplan-Zelle, die sie nicht kurz belegen darf)
     */
    static HeightPlan compute(World world, TargetIndex index, Schematic full, SectionPlan sections, BlockPos around,
                              PathFinder.Flood flood, double reach, int maxHeight, Predicate<BlockPos> badBase,
                              Predicate<BlockPos> skip, Predicate<BlockPos> cellBlocked, long now) {
        long t0 = System.nanoTime();
        int band = sections.band(around.getY());
        int y0 = sections.bandY0(band), y1 = sections.bandY1(band);
        HeightPlan hp = new HeightPlan(band, now, around);
        double r = reach - REACH_MARGIN;

        // 1. Offene Bloecke des Bandes im Fenster
        Set<BlockPos> window = new HashSet<>();
        index.forEachRemaining(p -> {
            if (p.getY() < y0 || p.getY() > y1) return;
            if (Math.abs(p.getX() - around.getX()) > WINDOW || Math.abs(p.getZ() - around.getZ()) > WINDOW) return;
            if (index.waitsForMaterial(p) || skip.test(p)) return;
            BlockState cur = world.getBlockState(p);
            if (!cur.isAir() && !cur.isReplaceable()) return;
            window.add(p.toImmutable());
        });
        // Flaechen, an denen sich jeder Block festhalten koennte (haengt nicht vom Standplatz ab)
        Map<BlockPos, List<Face>> faces = new HashMap<>();
        for (BlockPos t : window) {
            List<Face> fs = new ArrayList<>();
            for (Direction d : Direction.values()) {
                BlockPos n = t.offset(d);
                BlockState now0 = world.getBlockState(n);
                if (!now0.isAir() && !now0.isReplaceable() && now0.blocksMovement()) { fs.add(new Face(d, n, true)); continue; }
                BlockState want = full.stateAt(n);
                if (want == null || !want.blocksMovement()) continue;
                if (n.getY() < y0) fs.add(new Face(d, n, true));          // tieferes Band: steht vorher
                else if (window.contains(n)) fs.add(new Face(d, n, false)); // nur, wenn er vorher gesetzt wird
            }
            faces.put(t, fs);
        }

        // 2. Was geht zu Fuss (Boden oder begehbares Gebautes)? Schrittweise: zuerst an Verankertem, dann an dem,
        // was zu Fuss schon gesetzt werden kann.
        Map<BlockPos, List<Vec3d>> footEyes = new HashMap<>();
        for (BlockPos t : window) footEyes.put(t, footEyes(flood, t, r));
        Set<BlockPos> foot = new HashSet<>();
        for (int pass = 0; pass < CHAIN_PASSES; pass++) {
            boolean grew = false;
            for (BlockPos t : window) {
                if (foot.contains(t)) continue;
                for (Vec3d eye : footEyes.get(t)) {
                    if (sees(world, faces.get(t), foot, null, t, eye, r, null, 0)) { foot.add(t); grew = true; break; }
                }
            }
            if (!grew) break;
        }
        List<BlockPos> high = new ArrayList<>();
        for (BlockPos t : window) if (!foot.contains(t)) high.add(t);
        if (high.isEmpty()) {
            hp.summary = String.format("Hoehenplan Band %d: %d Bloecke im Fenster, alle zu Fuss erreichbar (%d ms)",
                band + 1, window.size(), (System.nanoTime() - t0) / 1_000_000);
            return hp;
        }

        // 3. Saeulen-Kandidaten: Spalten rund um die hohen Bloecke, Fuesse oben auf Hoehe y0-1 .. y0+5 (bis +5, damit
        // auch ein schwebender Block in der obersten Ebene des Bandes seitlich an die Saeule gesetzt werden kann)
        Map<Long, List<BlockPos>> highByColumn = new HashMap<>();
        for (BlockPos t : high) highByColumn.computeIfAbsent(colKey(t.getX(), t.getZ()), k -> new ArrayList<>()).add(t);
        Set<Long> columns = new HashSet<>();
        for (BlockPos t : high) {
            for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) columns.add(colKey(t.getX() + dx, t.getZ() + dz));
        }
        record Cand(BlockPos base, int height, List<BlockPos> cov, double cost) {}
        List<Cand> cands = new ArrayList<>();
        for (long key : columns) {
            int x = (int) (key >> 32), z = (int) key;
            List<BlockPos> near = nearHigh(highByColumn, x, z, COVER_RADIUS);
            for (int feet = y0 + 5; feet >= y0 - 1; feet--) {
                BlockPos base = Tower.groundBelow(world, x, feet - 1, z);
                if (base == null) continue;
                int h = feet - base.getY();
                if (h < 1 || h > maxHeight) continue;
                if (!flood.reached(base) || badBase.test(base)) continue;
                if (Tower.columnBlocked(world, base, feet, null, cellBlocked) != 0) continue;
                if (fluidIn(world, base, feet)) continue;
                List<BlockPos> cov = pillarCover(world, faces, foot, near, base, feet, r);
                if (cov.size() < MIN_GAIN) continue;
                int planCells = 0;
                for (int y = base.getY(); y < feet; y++) if (full.stateAt(new BlockPos(x, y, z)) != null) planCells++;
                double cost = COST_FIXED + COST_PER_HEIGHT * h + COST_PER_WALK * Math.min(flood.cost(base), 200) + COST_PLAN_CELL * planCells;
                cands.add(new Cand(base, h, cov, cost));
            }
        }

        // 4. Gierig: jeweils die Saeule mit dem meisten Neuen je Aufwand (bei Gleichstand die niedrigere)
        Set<BlockPos> covered = new HashSet<>();
        Set<Long> usedColumns = new HashSet<>();
        int id = 0;
        while (hp.stands.size() < MAX_STANDS) {
            Cand best = null;
            double bestScore = 0;
            for (Cand c : cands) {
                if (usedColumns.contains(colKey(c.base().getX(), c.base().getZ()))) continue;
                int gain = 0;
                for (BlockPos t : c.cov()) if (!covered.contains(t)) gain++;
                if (gain < MIN_GAIN) continue;
                double score = gain / c.cost();
                if (score > bestScore || score == bestScore && best != null && c.height() < best.height()) {
                    best = c;
                    bestScore = score;
                }
            }
            if (best == null) break;
            // In der Reihenfolge, in der die Kette sie erreichbar macht (Halt zuerst)
            List<BlockPos> mine = new ArrayList<>();
            for (BlockPos t : best.cov()) if (covered.add(t)) mine.add(t);
            Stand s = new Stand(++id, best.base(), best.height(), mine);
            hp.stands.add(s);
            for (BlockPos t : mine) hp.owner.put(t, s);
            usedColumns.add(colKey(best.base().getX(), best.base().getZ()));
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("Hoehenplan Band %d: %d hohe von %d Bloecken, %d Saeulen decken %d, Rest %d wie bisher (%d Kandidaten, %d ms)",
            band + 1, high.size(), window.size(), hp.stands.size(), covered.size(), high.size() - covered.size(),
            cands.size(), (System.nanoTime() - t0) / 1_000_000));
        for (Stand s : hp.stands) {
            sb.append(String.format("; S%d %s h%d: %d", s.id(), s.base().toShortString(), s.height(), s.blocks().size()));
        }
        hp.summary = sb.toString();
        return hp;
    }

    private static long colKey(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }

    private static List<BlockPos> nearHigh(Map<Long, List<BlockPos>> byColumn, int x, int z, int r) {
        List<BlockPos> out = new ArrayList<>();
        for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
            List<BlockPos> l = byColumn.get(colKey(x + dx, z + dz));
            if (l != null) out.addAll(l);
        }
        return out;
    }

    private static boolean fluidIn(World world, BlockPos base, int feet) {
        for (int y = base.getY(); y <= feet + 1; y++) {
            if (!world.getFluidState(new BlockPos(base.getX(), y, base.getZ())).isEmpty()) return true;
        }
        return false;
    }

    /** Augen (aufrecht, Mitte) aller zu Fuss erreichten Plaetze, von denen aus {@code t} in Reichweite sein kann. */
    private static List<Vec3d> footEyes(PathFinder.Flood flood, BlockPos t, double r) {
        List<Vec3d> out = new ArrayList<>();
        int ri = (int) Math.ceil(r) + 1;
        Vec3d tc = Vec3d.ofCenter(t);
        for (int dy = -7; dy <= 1; dy++) {
            for (int dx = -ri; dx <= ri; dx++) {
                for (int dz = -ri; dz <= ri; dz++) {
                    BlockPos c = t.add(dx, dy, dz);
                    if (c.equals(t) || c.up().equals(t) || !flood.reached(c)) continue;
                    Vec3d eye = new Vec3d(c.getX() + 0.5, c.getY() + PlacementSolver.STAND_EYE, c.getZ() + 0.5);
                    if (eye.squaredDistanceTo(tc) <= (r + 0.9) * (r + 0.9)) out.add(eye);
                }
            }
        }
        return out;
    }

    /**
     * Welche hohen Bloecke gehen von der Spitze dieser Saeule aus (Mitte aufrecht oder geduckt an einer der vier
     * Kanten)? Schrittweise: zuerst was an Verankertem, an der Saeulenspitze oder an zu Fuss Gesetztem haelt, dann
     * was am so Gesetzten haelt. Ergebnis in dieser Reihenfolge.
     */
    private static List<BlockPos> pillarCover(World world, Map<BlockPos, List<Face>> faces, Set<BlockPos> foot,
                                              List<BlockPos> near, BlockPos base, int feet, double r) {
        BlockPos colTop = new BlockPos(base.getX(), feet - 1, base.getZ());
        Vec3d center = new Vec3d(base.getX() + 0.5, feet, base.getZ() + 0.5);
        Vec3d centerEye = center.add(0, PlacementSolver.STAND_EYE, 0);
        List<Vec3d> eyes = new ArrayList<>();
        List<BlockPos> sides = new ArrayList<>();
        eyes.add(centerEye);
        sides.add(null);
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos side = new BlockPos(base.getX() + d.getOffsetX(), feet, base.getZ() + d.getOffsetZ());
            if (world.getBlockState(side).blocksMovement() || world.getBlockState(side.up()).blocksMovement()) continue;
            eyes.add(center.add(d.getOffsetX() * PlacementSolver.EDGE_OFFSET, PlacementSolver.CROUCH_EYE, d.getOffsetZ() * PlacementSolver.EDGE_OFFSET));
            sides.add(side);
        }
        // nur, was ueberhaupt in Reichweite liegen kann (und nicht in der Saeule oder ihrem Kopfraum)
        List<BlockPos> cand = new ArrayList<>();
        double lim = (r + 1.3) * (r + 1.3);
        for (BlockPos t : near) {
            if (t.getX() == base.getX() && t.getZ() == base.getZ() && t.getY() >= base.getY() && t.getY() <= feet + 1) continue;
            if (centerEye.squaredDistanceTo(Vec3d.ofCenter(t)) > lim) continue;
            cand.add(t);
        }
        List<BlockPos> cov = new ArrayList<>();
        Set<BlockPos> got = new HashSet<>();
        for (int pass = 0; pass < CHAIN_PASSES && !cand.isEmpty(); pass++) {
            boolean grew = false;
            for (var it = cand.iterator(); it.hasNext(); ) {
                BlockPos t = it.next();
                for (int i = 0; i < eyes.size(); i++) {
                    BlockPos side = sides.get(i);
                    if (side != null && (side.equals(t) || side.up().equals(t))) continue; // dort stuende er mit dem Koerper
                    if (sees(world, faces.get(t), foot, got, t, eyes.get(i), r, colTop, feet)) {
                        cov.add(t);
                        got.add(t);
                        it.remove();
                        grew = true;
                        break;
                    }
                }
            }
            if (!grew) break;
        }
        return cov;
    }

    /**
     * Hat {@code t} eine Flaeche zum Festhalten (verankert, zu Fuss bzw. vom selben Platz schon gesetzt, oder die
     * Saeulenspitze), die vom Auge aus zu sehen und in Reichweite ist? Mit Saeule darf der Blick nicht durch sie gehen,
     * und auch nicht durch schon stehende Bloecke (Waende, enge Schaechte).
     */
    private static boolean sees(World world, List<Face> fs, Set<BlockPos> foot, Set<BlockPos> got, BlockPos t, Vec3d eye, double r,
                                BlockPos colTop, int feet) {
        List<Face> list = fs;
        if (colTop != null) {
            // die Saeulenspitze als Halt (z.B. erster Block einer schwebenden Plattform direkt daneben)
            for (Direction d : Direction.values()) {
                if (t.offset(d).equals(colTop)) {
                    list = new ArrayList<>(fs);
                    list.add(new Face(d, colTop, true));
                    break;
                }
            }
        }
        for (Face f : list) {
            if (!f.anchored() && !foot.contains(f.n()) && (got == null || !got.contains(f.n()))) continue;
            Direction d = f.dir();
            // Flaeche zwischen t und n: das Auge muss auf der Seite von t liegen
            double px = t.getX() + 0.5 + 0.5 * d.getOffsetX(), py = t.getY() + 0.5 + 0.5 * d.getOffsetY(), pz = t.getZ() + 0.5 + 0.5 * d.getOffsetZ();
            double side = (eye.x - px) * d.getOffsetX() + (eye.y - py) * d.getOffsetY() + (eye.z - pz) * d.getOffsetZ();
            if (side > -0.05) continue;
            // naechster Punkt der (auf 0,2..0,8 verkleinerten) Flaeche
            double qx = d.getOffsetX() != 0 ? px : clamp(eye.x, t.getX() + 0.2, t.getX() + 0.8);
            double qy = d.getOffsetY() != 0 ? py : clamp(eye.y, t.getY() + 0.2, t.getY() + 0.8);
            double qz = d.getOffsetZ() != 0 ? pz : clamp(eye.z, t.getZ() + 0.2, t.getZ() + 0.8);
            Vec3d q = new Vec3d(qx, qy, qz);
            if (eye.squaredDistanceTo(q) > r * r) continue;
            if (colTop != null) {
                Box col = new Box(colTop.getX(), colTop.getY() - 64, colTop.getZ(), colTop.getX() + 1, feet, colTop.getZ() + 1);
                var hit = col.raycast(eye, q);
                if (hit.isPresent() && hit.get().squaredDistanceTo(q) > 1e-4) continue;
            }
            if (blockedView(world, eye, q, d, f.n())) continue;
            return true;
        }
        return false;
    }

    /** Steht zwischen Auge und Klickpunkt schon etwas (ausser dem angeklickten Nachbarn selbst)? */
    private static boolean blockedView(World world, Vec3d eye, Vec3d q, Direction d, BlockPos n) {
        Vec3d end = q.add(d.getOffsetX() * 0.05, d.getOffsetY() * 0.05, d.getOffsetZ() * 0.05); // knapp in den Nachbarn hinein
        net.minecraft.util.hit.BlockHitResult hit = world.raycast(new net.minecraft.world.RaycastContext(eye, end,
            net.minecraft.world.RaycastContext.ShapeType.OUTLINE, net.minecraft.world.RaycastContext.FluidHandling.NONE,
            net.minecraft.block.ShapeContext.absent()));
        return hit.getType() != net.minecraft.util.hit.HitResult.Type.MISS && !hit.getBlockPos().equals(n);
    }

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : Math.min(v, hi); }
}

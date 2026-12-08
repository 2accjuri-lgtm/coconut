package coconut.builder.build;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.path.PathFinder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * Waehlt, wo er sich hinstellt: unter allen erreichbaren Standplaetzen rund um einen Block
 * (aus einer {@link PathFinder.Flood}, also mit echten Laufkosten statt Luftlinie) den
 * guenstigsten, von dem aus die Aufgabe klappt. Der Aufrufer kann Auf- und Abschlaege geben -
 * z.B. einen Bonus fuer Plaetze, von denen aus viele weitere offene Bloecke erreichbar sind
 * (dann baut er dort mehr und muss seltener weiterlaufen).
 *
 * <p>Vorher wurde fuer bis zu zehn Plaetze nacheinander je ein eigener Weg gesucht und der
 * erste erreichbare genommen - nach Luftlinie sortiert, also oft ein Umweg.
 */
final class SpotPlanner {
    private SpotPlanner() {}

    /** Gewaehlter Platz, der Weg dorthin (leer = steht schon dort) und seine Bewertung. */
    record Choice(PlacementSolver.Stand stand, List<BlockPos> path, double score) {}

    /** Aufschlag fuer einen Kantenplatz (geduckt anrutschen dauert). */
    private static final double EDGE_COST = 1.0;
    /** Feld-Suche um den Block: waagerecht so weit, senkrecht so weit darunter/darueber. */
    private static final int BELOW = 4;
    private static final int ABOVE = 2;

    private record Cand(PlacementSolver.Stand stand, double score) {}

    /** VORUEBERGEHEND: Diagnose ins Log. */
    static boolean DEBUG = false;

    /**
     * Ergebnis der letzten Suche ohne Treffer: gab es Plaetze in der Naehe, und wurden alle geprueft?
     * Dann steht fest, dass es von keinem erreichbaren Platz aus direkt geht (Hilfsblock/Saeule noetig).
     */
    static int lastCandidates;
    static boolean lastAllChecked;

    /**
     * @param eyeHeight  Augenhoehe fuer die Reichweiten-Vorauswahl
     * @param edges      auch Plaetze geduckt an einer Kante (Bridgen)
     * @param ok         klappt die Aufgabe von diesem Platz aus? (wird nur fuer die besten geprueft)
     * @param extra      Auf-/Abschlag je Platz (kleiner = besser), darf null sein
     * @param skipStart  den Platz, auf dem er gerade steht, nicht nehmen (es ging dort ja nicht)
     */
    static Choice choose(World world, PathFinder.Flood flood, BlockPos target, double reach, double eyeHeight,
                         boolean edges, Predicate<PlacementSolver.Stand> ok, ToDoubleFunction<PlacementSolver.Stand> extra,
                         int maxChecks, boolean skipStart) {
        return choose(world, flood, target, reach, eyeHeight, edges, ok, extra, maxChecks, skipStart, Integer.MAX_VALUE);
    }

    /**
     * @param trapFloor ab dieser Fusshoehe darf ein Platz auch ohne Rueckweg sein (Abbau: Grube/Tunnel der
     *                  jetzigen Schicht), darunter nie
     */
    static Choice choose(World world, PathFinder.Flood flood, BlockPos target, double reach, double eyeHeight,
                         boolean edges, Predicate<PlacementSolver.Stand> ok, ToDoubleFunction<PlacementSolver.Stand> extra,
                         int maxChecks, boolean skipStart, int trapFloor) {
        return choose(world, flood, target, reach, eyeHeight, edges, ok, extra, maxChecks, skipStart, trapFloor, null);
    }

    /** Wie viele gueltige Plaetze (beste zuerst) noch genauer verglichen werden (siehe {@code doable}). */
    private static final int COMPARE_VALID = 4;
    /** So viel (Bloecke Weg) ist jeder Block wert, der sich vom Platz aus wirklich setzen laesst. */
    private static final double DOABLE_WEIGHT = 2.5;

    /**
     * @param doable wie viele offene Bloecke sich vom Platz aus wirklich setzen lassen (Loeser) - darf null sein. Dann
     *               gewinnt unter den besten gueltigen Plaetzen der, von dem aus er am meisten erledigt (nicht fuer
     *               jeden Block einzeln umstellen).
     */
    static Choice choose(World world, PathFinder.Flood flood, BlockPos target, double reach, double eyeHeight,
                         boolean edges, Predicate<PlacementSolver.Stand> ok, ToDoubleFunction<PlacementSolver.Stand> extra,
                         int maxChecks, boolean skipStart, int trapFloor, java.util.function.ToIntFunction<PlacementSolver.Stand> doable) {
        int r = (int) Math.ceil(reach + 1.2);
        double maxSq = (reach + 1.2) * (reach + 1.2);
        Vec3d tc = Vec3d.ofCenter(target);
        List<Cand> cands = new ArrayList<>();
        for (BlockPos s : flood.reachedIn(target.getX() - r, target.getY() - BELOW, target.getZ() - r,
                target.getX() + r, target.getY() + ABOVE, target.getZ() + r)) {
            if (s.equals(target) || s.up().equals(target)) continue; // nicht im Zielblock stehen
            double feet = flood.feet(s);
            if (Double.isNaN(feet)) continue;
            Vec3d pos = new Vec3d(s.getX() + 0.5, feet, s.getZ() + 0.5);
            if (PlacementSolver.bodyHits(pos, target)) continue; // tief in einer Mulde: Kopf im Ziel
            if (pos.add(0, eyeHeight, 0).squaredDistanceTo(tc) > maxSq) continue;
            double cost = flood.cost(s);
            boolean atStart = s.equals(flood.start());
            if (!(skipStart && atStart)) {
                PlacementSolver.Stand st = new PlacementSolver.Stand(s, pos, false);
                cands.add(new Cand(st, cost + (extra == null ? 0 : extra.applyAsDouble(st))));
            }
            if (edges) {
                for (int[] d : PlacementSolver.EDGE_DIRS) {
                    if (!PlacementSolver.edgeFree(world, s, d, target)) continue;
                    PlacementSolver.Stand st = new PlacementSolver.Stand(s,
                        pos.add(d[0] * PlacementSolver.EDGE_OFFSET, 0, d[1] * PlacementSolver.EDGE_OFFSET), true);
                    cands.add(new Cand(st, cost + EDGE_COST + (extra == null ? 0 : extra.applyAsDouble(st))));
                }
            }
        }
        cands.sort(Comparator.comparingDouble(Cand::score));
        lastCandidates = cands.size();
        lastAllChecked = cands.size() <= maxChecks;
        int checked = 0;
        Choice best = null;
        double bestValue = Double.MAX_VALUE;
        int valid = 0;
        for (Cand c : cands) {
            if (++checked > maxChecks) break;
            if (!ok.test(c.stand())) continue;
            List<BlockPos> path = flood.path(c.stand().feet());
            if (path == null) continue;
            // Nur per Hinabspringen erreichbar (Grube, Becken unter einem Deckel)? Dann muss es auch
            // wieder zurueckgehen - sonst saesse er dort fest.
            if (c.stand().feet().getY() < trapFloor && descends(flood.start(), path)
                && PathFinder.findTo(world, c.stand().feet(), flood.start()) == null) continue;
            Choice ch = new Choice(c.stand(), path, c.score());
            if (doable == null) return ch;
            double value = c.score() - DOABLE_WEIGHT * doable.applyAsInt(c.stand());
            if (value < bestValue) { bestValue = value; best = ch; }
            if (++valid >= COMPARE_VALID) break;
        }
        if (best != null) return best;
        if (DEBUG) coconut.builder.BuilderCore.LOG.info("[Builder] DIAG Standplatz fuer {}: {} Kandidaten, {} geprueft, Flutung {} Zellen ab {}, erste: {}",
            target.toShortString(), cands.size(), Math.min(checked, cands.size()), flood.size(), flood.start().toShortString(),
            cands.stream().limit(6).map(c -> c.stand().feet().toShortString() + (c.stand().edge() ? "K" : "") + "=" + String.format("%.1f", c.score()))
                .collect(java.util.stream.Collectors.joining(" ")));
        return null;
    }

    /** Geht der Weg irgendwo hinunter (ein Fall laesst sich nicht immer zurueckgehen)? */
    private static boolean descends(BlockPos start, List<BlockPos> path) {
        int y = start.getY();
        for (BlockPos p : path) {
            if (p.getY() < y) return true;
            y = p.getY();
        }
        return false;
    }
}

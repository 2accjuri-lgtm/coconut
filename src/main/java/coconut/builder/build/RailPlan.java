package coconut.builder.build;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.enums.RailShape;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Reihenfolge fuer Schienen, die eng nebeneinander liegen (Gleisfelder, parallele Gleise, U-Schleifen). Eine neue
 * Schiene verbindet sich in Minecraft mit jeder Nachbarschiene, die noch keine zwei Verbindungen hat - liegt neben einem
 * Gleis ein anderes, darf es erst kommen, wenn das erste "voll" ist (seine Gleisnachbarn liegen), sonst biegt es sich
 * dorthin. Darum bekommt jedes Gleis (zusammenhaengende Schienen laut Plan) einen Rang: gelegt wird Gleis fuer Gleis,
 * und eine Schiene wartet, bis jede beruehrte Schiene eines frueheren Gleises samt deren Gleisnachbarn liegt.
 *
 * <p>Innerhalb eines Gleises zaehlt die Reihenfolge ab einem Ende ({@code seq}): beruehren sich zwei Schienen desselben
 * Gleises ohne gewollte Verbindung (Schenkel einer Serpentine, eines Ovals, Wendeschleife), kommt die spaetere erst,
 * wenn die fruehere voll ist.
 *
 * <p>Eine Schiene darf auch schon als "Vorstufe" liegen ({@link #partialOk}): nur mit gewollten Nachbarn verbunden,
 * und ihre fehlenden Gleisnachbarn liegen noch nicht - sie biegt sich dann von selbst richtig, wenn die kommen.
 *
 * <p>Im Offline-Modell (Minecrafts RailPlacementHelper nachgerechnet, {@code devtest/tools/railmodel/javadiff.py})
 * ergab das zusammen mit Hilfsschienen an den Gleisenden 0 falsche Schienen in allen legbaren Faellen (Gleisfeld,
 * Fungus-U-Gleise, Serpentine, Ovale, Rampen, Test I).
 */
final class RailPlan {
    /** Gewollte Verbindungen (beide Schienen zeigen laut Plan zueinander). */
    private final Map<BlockPos, Set<BlockPos>> links = new HashMap<>();
    /** Benachbarte Schienen ohne gewollte Verbindung (die sich ungewollt verbinden koennten). */
    private final Map<BlockPos, Set<BlockPos>> contacts = new HashMap<>();
    private final Map<BlockPos, Integer> track = new HashMap<>();
    private final Map<BlockPos, Boolean> curves = new HashMap<>();
    /** Reihenfolge im Gleis, ab einem Gleisende gezaehlt. */
    private final Map<BlockPos, Integer> seq = new HashMap<>();
    private int[] rank = new int[0];

    static RailPlan of(TargetIndex index) {
        RailPlan rp = new RailPlan();
        Map<BlockPos, BlockState> rails = new HashMap<>();
        for (var e : index.schematic().blocks().entrySet()) {
            if (RailSim.isRail(e.getValue())) rails.put(e.getKey().toImmutable(), e.getValue());
        }
        if (rails.isEmpty()) return rp;
        for (var e : rails.entrySet()) {
            BlockPos p = e.getKey();
            rp.curves.put(p, !((AbstractRailBlock) e.getValue().getBlock()).cannotMakeCurves());
            Set<BlockPos> l = new LinkedHashSet<>();
            for (Direction d : RailSim.ends(RailSim.shape(e.getValue()))) {
                BlockPos q = railAt(rails, p.offset(d));
                if (q == null) continue;
                for (Direction b : RailSim.ends(RailSim.shape(rails.get(q)))) if (b == d.getOpposite()) { l.add(q); break; }
            }
            rp.links.put(p, l);
        }
        for (BlockPos p : rails.keySet()) {
            Set<BlockPos> c = new LinkedHashSet<>();
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos q = railAt(rails, p.offset(d));
                if (q != null && !rp.links.get(p).contains(q)) c.add(q);
            }
            rp.contacts.put(p, c);
        }
        // Gleise: zusammenhaengend ueber gewollte Verbindungen
        List<List<BlockPos>> cells = new ArrayList<>();
        List<BlockPos> sorted = new ArrayList<>(rails.keySet());
        sorted.sort(ORDER);
        for (BlockPos p : sorted) {
            if (rp.track.containsKey(p)) continue;
            int t = cells.size();
            List<BlockPos> mine = new ArrayList<>();
            ArrayDeque<BlockPos> st = new ArrayDeque<>();
            st.add(p);
            rp.track.put(p, t);
            while (!st.isEmpty()) {
                BlockPos a = st.pop();
                mine.add(a);
                for (BlockPos b : rp.links.get(a)) if (rp.track.putIfAbsent(b, t) == null) st.add(b);
            }
            cells.add(mine);
        }
        rp.rank = rp.ranks(cells);
        for (List<BlockPos> mine : cells) rp.numberTrack(mine);
        return rp;
    }

    private boolean touchesOwnTrack(BlockPos p) {
        for (BlockPos q : contacts.getOrDefault(p, Set.of())) if (track.get(q).equals(track.get(p))) return true;
        return false;
    }

    /** Reihenfolge im Gleis: ab dem ersten Gleisende (ohne Ende, z.B. Ring: ab der ersten Schiene) den Verbindungen nach. */
    private void numberTrack(List<BlockPos> mine) {
        BlockPos cur = null;
        // Ein stumpfes Ende, das seitlich am eigenen Gleis endet (Wendeschleife), kommt zuletzt - also an einem anderen Ende anfangen
        for (BlockPos p : mine) if (deg(p) < 2 && !touchesOwnTrack(p) && (cur == null || ORDER.compare(p, cur) < 0)) cur = p;
        if (cur == null) for (BlockPos p : mine) if (deg(p) < 2 && (cur == null || ORDER.compare(p, cur) < 0)) cur = p;
        if (cur == null) for (BlockPos p : mine) if (cur == null || ORDER.compare(p, cur) < 0) cur = p;
        int i = 0;
        while (cur != null && !seq.containsKey(cur)) {
            seq.put(cur, i++);
            BlockPos next = null;
            for (BlockPos q : links(cur)) if (!seq.containsKey(q) && (next == null || ORDER.compare(q, next) < 0)) next = q;
            cur = next;
        }
        for (BlockPos p : mine) seq.putIfAbsent(p, i);
    }

    /** Wie Minecraft die Nachbarschiene findet: gleiche Hoehe, eins hoeher, eins tiefer. */
    private static BlockPos railAt(Map<BlockPos, BlockState> rails, BlockPos m) {
        if (rails.containsKey(m)) return m;
        if (rails.containsKey(m.up())) return m.up();
        if (rails.containsKey(m.down())) return m.down();
        return null;
    }

    private static final Comparator<BlockPos> ORDER = Comparator.<BlockPos>comparingInt(BlockPos::getY)
        .thenComparingInt(BlockPos::getZ).thenComparingInt(BlockPos::getX);

    /**
     * Rangfolge der Gleise: zuerst eines mit wenig offenen Enden neben anderen Gleisen, danach immer ein Gleis, das an
     * schon gereihte grenzt, und davon das, an dessen Nachbarn am wenigsten offene Enden liegen (die sich zu ihm
     * biegen koennten).
     */
    private int[] ranks(List<List<BlockPos>> cells) {
        int n = cells.size();
        List<Set<Integer>> adj = new ArrayList<>();
        for (int t = 0; t < n; t++) adj.add(new HashSet<>());
        for (var e : contacts.entrySet()) for (BlockPos q : e.getValue()) adj.get(track.get(e.getKey())).add(track.get(q));
        int[] r = new int[n];
        boolean[] done = new boolean[n];
        for (int k = 0; k < n; k++) {
            int best = -1;
            boolean anyFront = false;
            for (int t = 0; t < n; t++) {
                if (done[t]) continue;
                for (int a : adj.get(t)) if (done[a]) { anyFront = true; break; }
                if (anyFront) break;
            }
            long bestScore = Long.MAX_VALUE, bestKey = Long.MAX_VALUE;
            for (int t = 0; t < n; t++) {
                if (done[t]) continue;
                boolean front = false;
                for (int a : adj.get(t)) if (done[a]) { front = true; break; }
                if (anyFront && !front) continue;
                long score = anyFront ? cost(cells.get(t), done) : selfEnds(cells.get(t));
                long k2 = key(cells.get(t));
                if (score < bestScore || score == bestScore && k2 < bestKey) { bestScore = score; bestKey = k2; best = t; }
            }
            done[best] = true;
            r[best] = k;
        }
        return r;
    }

    /** Schienen dieses Gleises (kurvenfaehig), die an ein offenes Ende eines schon gereihten Gleises grenzen. */
    private long cost(List<BlockPos> mine, boolean[] done) {
        long c = 0;
        for (BlockPos p : mine) {
            if (!curves.get(p)) continue;
            for (BlockPos q : contacts.get(p)) if (done[track.get(q)] && deg(q) < 2) c++;
        }
        return c;
    }

    /** Offene Enden dieses Gleises neben anderen (normalen) Gleisen. */
    private long selfEnds(List<BlockPos> mine) {
        long c = 0;
        for (BlockPos p : mine) {
            if (deg(p) >= 2) continue;
            for (BlockPos q : contacts.get(p)) if (!track.get(q).equals(track.get(p)) && curves.get(q)) c++;
        }
        return c;
    }

    private static long key(List<BlockPos> mine) {
        long best = Long.MAX_VALUE;
        for (BlockPos p : mine) best = Math.min(best, ((long) (p.getY() + 512) << 40) | ((long) (p.getZ() + 524288) << 20) | (p.getX() + 524288));
        return best;
    }

    boolean isEmpty() { return links.isEmpty(); }
    int deg(BlockPos p) { Set<BlockPos> l = links.get(p); return l == null ? 0 : l.size(); }
    Set<BlockPos> links(BlockPos p) { return links.getOrDefault(p, Set.of()); }
    /** Benachbarte Schienen laut Plan ohne gewollte Verbindung. */
    Set<BlockPos> contacts(BlockPos p) { return contacts.getOrDefault(p, Set.of()); }

    /**
     * Darf die Schiene bei {@code p} vorerst so liegen ("Vorstufe")? {@code m}: ihre Verbindungen jetzt (siehe
     * {@link RailSim#connections}). Ja, wenn sie nur mit gewollten Gleisnachbarn verbunden ist, noch nicht alle hat
     * (dann verbindet sie sich mit jeder neuen) und jeder fehlende noch aussteht ({@code pending}) - und wenn die
     * Soll-Form aus den gewollten Verbindungen ueberhaupt entsteht (eine Kurve mit nur einem Gleisnachbarn nie).
     * Verglichen wird waagerecht wie in Minecraft (die Nachbarschiene kann eine Stufe hoeher oder tiefer liegen).
     */
    boolean partialOk(BlockPos p, List<BlockPos> m, Predicate<BlockPos> pending, RailShape want) {
        Set<BlockPos> l = links(p);
        if (m.size() >= l.size()) return false;
        for (BlockPos c : m) if (sameColumn(l, c) == null) return false;
        for (BlockPos n : l) {
            boolean have = false;
            for (BlockPos c : m) if (c.getX() == n.getX() && c.getZ() == n.getZ()) { have = true; break; }
            if (!have && !pending.test(n)) return false;
        }
        if (l.size() == 1) {
            // Mit nur einem Gleisnachbarn wird sie gerade (zu ihm hin) - eine Soll-Kurve kaeme nie; eine Steigung nur,
            // wenn der Nachbar oben liegt.
            BlockPos n = l.iterator().next();
            switch (want) {
                case SOUTH_EAST, SOUTH_WEST, NORTH_EAST, NORTH_WEST -> { return false; }
                case ASCENDING_EAST, ASCENDING_WEST, ASCENDING_NORTH, ASCENDING_SOUTH -> { if (n.getY() <= p.getY()) return false; }
                default -> {}
            }
        }
        return true;
    }

    private static BlockPos sameColumn(Set<BlockPos> l, BlockPos c) {
        for (BlockPos n : l) if (n.getX() == c.getX() && n.getZ() == c.getZ()) return n;
        return null;
    }

    /**
     * Darf die Schiene bei {@code p} jetzt kommen? Jede beruehrte Schiene eines frueheren Gleises (bzw. weiter vorn im
     * selben Gleis) muss liegen, und deren Gleisnachbarn auch (dann ist sie "voll" und biegt sich nicht zu {@code p}).
     */
    boolean gate(BlockPos p, Predicate<BlockPos> done) {
        Integer tp = track.get(p);
        if (tp == null) return true;
        int sp = seq.getOrDefault(p, 0);
        for (BlockPos q : contacts.getOrDefault(p, Set.of())) {
            // Beide nicht kurvenfaehig (Antriebs-, Melde-, Aktivierungsschiene): die neue biegt den Nachbarn nur, wenn sie
            // selbst noch keinen Gleisnachbarn hat - das prueft railReady. Eine Sperre hiesse nur Warten (Bambus-
            // Maschinenteil: 8 parallele Antriebsschienen-Gleise, mit Sperre fehlten 31 Schienen, ohne 0 falsch).
            if (!curves.get(p) && !curves.get(q)) continue;
            int rq = rank[track.get(q)];
            if (rq > rank[tp] || rq == rank[tp] && seq.getOrDefault(q, 0) >= sp) continue;
            if (!done.test(q)) return false;
            for (BlockPos n : links(q)) if (!done.test(n)) return false;
        }
        return true;
    }

    /** Schienen, deren Sperre sich oeffnen kann, wenn {@code r} fertig wird. */
    Set<BlockPos> dependents(BlockPos r) {
        Set<BlockPos> out = new HashSet<>(contacts.getOrDefault(r, Set.of()));
        for (BlockPos n : links(r)) out.addAll(contacts.getOrDefault(n, Set.of()));
        return out;
    }
}

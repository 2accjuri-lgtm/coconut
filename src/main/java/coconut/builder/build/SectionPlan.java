package coconut.builder.build;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import coconut.builder.schematic.Schematic;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Systematisch bauen - Abschnitt fuer Abschnitt statt "ueberall ein bisschen".
 *
 * <p>Die Grundflaeche wird in Abschnitte von {@value #SIZE} x {@value #SIZE} Bloecken geteilt, die Hoehe in
 * Baender von {@value #BAND} Ebenen (so viel, wie er vom jeweiligen Boden bzw. Stockwerk aus erreicht).
 * Gearbeitet wird Band fuer Band von unten, im Band Abschnitt fuer Abschnitt in Schlangenlinien entlang der
 * laengeren Seite - beginnend an der Ecke, an der er steht; jedes naechste Band beginnt dort, wo das vorige
 * endete (kein Rueckweg).
 *
 * <p>Der aktuelle Abschnitt ist der erste in dieser Reihenfolge, in dem noch etwas offen und gerade baubar
 * ist. Erst wenn darin nichts mehr geht, kommt der naechste dran. Wartet dort etwas auf einen Block aus einem
 * spaeteren Abschnitt (Wand fuer die Fackel, Auflage fuer einen schwebenden Block), wird dieser vorgezogen -
 * so wird der Abschnitt wirklich fertig und er muss nicht zurueck.
 */
public final class SectionPlan {
    /** Nur zum Vergleich in Selbsttests: {@code AB_SECTIONS=0} plant wie frueher (ohne Abschnitte). */
    static final boolean ACTIVE = !"0".equals(System.getenv("AB_SECTIONS"));

    /** Abschnitt: so breit und lang (von ein, zwei Plaetzen aus erreichbar). */
    static final int SIZE = 6;
    /**
     * Ebenenweise (Nutzerwunsch 2026-10-10): ein Band = eine Ebene, ein Abschnitt = eine Bahn von {@value #SIZE}
     * Breite ueber die ganze lange Seite; erst die ganze Ebene fertig, dann die naechste. {@code AB_LAYERS=0} =
     * Baender zu 5 Ebenen mit 6x6-Abschnitten (nur Vergleich).
     */
    static final boolean LAYERS = !"0".equals(System.getenv("AB_LAYERS"));
    /** Hoehenband: so viele Ebenen. */
    static final int BAND = LAYERS ? 1 : 5;
    /** So oft (Ticks) wird der aktuelle Abschnitt neu bestimmt, auch wenn er nicht leer wurde. */
    static final int REFRESH_TICKS = 20;

    private final boolean alongX;
    private final int aLo, aHi, cLo, cHi, yLo;
    private final int along, across, bands;
    /** Abschnittslaenge entlang der langen Seite (ebenenweise: ganze Seite) und Breite quer dazu. */
    private final int sizeA, sizeC;
    /** Startecke: Bit 1 = Reihen von der anderen Seite, Bit 2 = erste Reihe rueckwaerts. */
    private final int start;

    /** Rang des aktuellen Abschnitts (Reihenfolge), -1 = noch nicht bestimmt. */
    private int current = -1;
    private long refreshedAt = Long.MIN_VALUE;
    /** Vorgezogen: Bloecke aus spaeteren Abschnitten, auf die im aktuellen etwas wartet. */
    private final Set<BlockPos> pulled = new HashSet<>();
    /** Abschnitte, in denen ueberhaupt etwas zu bauen ist (Raenge) - fuer die Anzeige. */
    private final java.util.TreeSet<Integer> used = new java.util.TreeSet<>();

    SectionPlan(Schematic s, BlockPos player) {
        alongX = s.maxX() - s.minX() >= s.maxZ() - s.minZ();
        aLo = alongX ? s.minX() : s.minZ();
        aHi = alongX ? s.maxX() : s.maxZ();
        cLo = alongX ? s.minZ() : s.minX();
        cHi = alongX ? s.maxZ() : s.maxX();
        yLo = s.minY();
        sizeA = LAYERS ? aHi - aLo + 1 : SIZE;
        sizeC = SIZE;
        along = (aHi - aLo) / sizeA + 1;
        across = (cHi - cLo) / sizeC + 1;
        bands = (s.maxY() - yLo) / BAND + 1;
        // Ecke beim Spieler
        double pa = alongX ? player.getX() : player.getZ();
        double pc = alongX ? player.getZ() : player.getX();
        start = (pc > (cLo + cHi) / 2.0 ? 1 : 0) | (pa > (aLo + aHi) / 2.0 ? 2 : 0);
        for (BlockPos p : s.blocks().keySet()) used.add(rank(p));
    }

    /**
     * Rang (Arbeitsreihenfolge) des Abschnitts, zu dem {@code p} gehoert: Band, darin Reihe quer zur langen
     * Seite, darin Abschnitt entlang - in Schlangenlinien, jedes Band in Gegenrichtung zum vorigen.
     */
    public int rank(BlockPos p) {
        int b = Math.max(0, Math.min(bands - 1, Math.floorDiv(p.getY() - yLo, BAND)));
        int c = Math.max(0, Math.min(across - 1, Math.floorDiv((alongX ? p.getZ() : p.getX()) - cLo, sizeC)));
        int a = Math.max(0, Math.min(along - 1, Math.floorDiv((alongX ? p.getX() : p.getZ()) - aLo, sizeA)));
        if ((start & 1) != 0) c = across - 1 - c;
        boolean forward = (c % 2 == 0) == ((start & 2) == 0);
        int inBand = c * along + (forward ? a : along - 1 - a);
        int perBand = along * across;
        if (b % 2 == 1) inBand = perBand - 1 - inBand; // naechstes Band dort beginnen, wo das vorige endete
        return b * perBand + inBand;
    }

    int current() { return current; }

    /** Hoehenband, in dem die Ebene {@code y} liegt (0 = unterstes). */
    int band(int y) { return Math.max(0, Math.min(bands - 1, Math.floorDiv(y - yLo, BAND))); }

    /** Oberste Ebene von Band {@code b}. */
    int bandY1(int b) { return bandY0(b) + BAND - 1; }

    /** Unterste Ebene von Band {@code b}. */
    int bandY0(int b) { return yLo + b * BAND; }

    /** Gehoert {@code p} zur jetzt erlaubten Arbeit: aktueller Abschnitt, ein frueherer (Nachzuegler) oder vorgezogen? */
    boolean allowed(BlockPos p) {
        return current < 0 || rank(p) <= current || pulled.contains(p);
    }

    /**
     * Ebenenweise: Bloecke einer hoeheren Ebene als die des aktuellen Abschnitts sind tabu (auch in Reichweite),
     * ausser vorgezogen. Tiefere Ebenen (Nachzuegler) und andere Bahnen derselben Ebene gehen mit.
     */
    boolean layerOk(BlockPos p) {
        if (!LAYERS || current < 0 || pulled.contains(p)) return true;
        return band(p.getY()) <= current / (along * across);
    }

    /** Ebene (Band) des aktuellen Abschnitts, -1 = noch keiner. */
    int currentLayer() { return current < 0 ? -1 : current / (along * across); }

    boolean inCurrent(BlockPos p) {
        return current < 0 || rank(p) == current || pulled.contains(p);
    }

    /** Vorgezogene Bloecke (aus spaeteren Abschnitten), auf die im aktuellen etwas wartet. */
    Set<BlockPos> pulled() { return pulled; }

    /** Faellig neu zu bestimmen? */
    boolean stale(long now) {
        return current < 0 || now - refreshedAt >= REFRESH_TICKS;
    }

    /**
     * Aktuellen Abschnitt bestimmen - nur vorwaerts: der erste ab dem bisherigen, in dem noch etwas offen und
     * gerade baubar ist (Zurueckgestelltes in frueheren Abschnitten setzt er, wenn er in Reichweite ist; zurueck
     * gelaufen wird erst, wenn danach nichts mehr kommt). Dazu, was im aktuellen Abschnitt fehlt, damit er fertig
     * wird: die Kette offener Nachbarn bis zu einem Block, der jetzt schon geht (Auflage, Halt fuer Fackel & Co.).
     */
    void refresh(TargetIndex index, net.minecraft.world.World world, long now) {
        refreshedAt = now;
        int from = Math.max(0, current);
        int nextActive = Integer.MAX_VALUE, minActive = Integer.MAX_VALUE, minAny = Integer.MAX_VALUE;
        List<BlockPos> waiting = new ArrayList<>();
        List<BlockPos> open = new ArrayList<>();
        index.forEachRemaining(open::add);
        for (BlockPos p : open) {
            int r = rank(p);
            minAny = Math.min(minAny, r);
            if (index.contains(p)) {
                minActive = Math.min(minActive, r);
                if (r >= from) nextActive = Math.min(nextActive, r);
            }
        }
        // Den Abschnitt erst verlassen, wenn auch sein Zurueckgestelltes erledigt ist ("gerade kein Weg", "spaeter",
        // "wartet auf Nachbarn" ...) - sonst kaeme er spaeter dafuer zurueck. Ausnahmen: es fehlt Material, oder es
        // wartet auf einen Block eines spaeteren Abschnitts. Nur solange es dabei vorangeht (sonst haengt er fest).
        if (current >= 0 && nextActive > current) {
            List<BlockPos> leftovers = new ArrayList<>();
            for (BlockPos p : open) {
                if (rank(p) != current || !index.isDeferred(p) || index.waitsForMaterial(p)) continue;
                if (index.waitsOnNeighbor(p) && waitsOnLater(index, p)) continue;
                leftovers.add(p);
            }
            if (!leftovers.isEmpty() && stayAllowed(leftovers.size(), now)) {
                if (now - lastRelease >= RELEASE_GAP) {
                    for (BlockPos p : leftovers) index.release(p);
                    lastRelease = now;
                }
                nextActive = current;
            }
        }
        int before = current;
        current = nextActive != Integer.MAX_VALUE ? nextActive
            : minActive != Integer.MAX_VALUE ? minActive
            : minAny == Integer.MAX_VALUE ? -1 : minAny;
        // Ebenenweise: geht in der aktuellen Ebene seit LAYER_STUCK nichts mehr voran (Bloecke, die immer wieder nicht
        // gehen), die naechste Ebene freigeben - sonst wartet er bis zum Ende. Die Reste bleiben erlaubt (tiefer).
        if (LAYERS && current >= 0) {
            int perBand = along * across;
            int layer = current / perBand;
            int left = 0;
            int nextUp = Integer.MAX_VALUE;
            for (BlockPos p : open) {
                int r = rank(p);
                if (r / perBand == layer) left++;
                else if (r / perBand > layer && index.contains(p)) nextUp = Math.min(nextUp, r);
            }
            if (layer != stuckLayer || left < stuckLeft) { stuckLayer = layer; stuckLeft = left; stuckSince = now; }
            else if (now - stuckSince >= LAYER_STUCK && nextUp != Integer.MAX_VALUE) {
                coconut.builder.BuilderCore.LOG.info("[Builder] Ebene {}: seit {} Ticks kein Fortschritt ({} offen) - naechste Ebene frei",
                    layer + 1, now - stuckSince, left);
                current = nextUp;
                stuckLayer = nextUp / perBand; stuckLeft = Integer.MAX_VALUE; stuckSince = now;
            }
        }
        if (current != before) { stayRank = -1; }
        pulled.clear();
        if (current < 0) return;
        for (BlockPos p : open) if (rank(p) == current && index.waitsOnNeighbor(p)) waiting.add(p);
        pullChains(index, world, waiting);
    }

    /** Ebenenweise: so lange (Ticks) ohne einen fertigen Block der aktuellen Ebene, dann ist die naechste frei. */
    private static final int LAYER_STUCK = 600;
    private int stuckLayer = -1, stuckLeft;
    private long stuckSince;

    /** So lange (Ticks) ohne Fortschritt bleibt er fuer Zurueckgestelltes im Abschnitt, dann geht es weiter. */
    private static final int STAY_NO_PROGRESS = 900;
    /** Zurueckgestelltes des Abschnitts hoechstens so oft (Ticks) wieder aufnehmen. */
    private static final int RELEASE_GAP = 80;
    private int stayRank = -1;
    private int stayLeft;
    private long stayProgressAt;
    private long lastRelease = Long.MIN_VALUE / 2;

    /** Darf er (weiter) im Abschnitt bleiben? Ja, solange die Zahl der Reste in letzter Zeit gesunken ist. */
    private boolean stayAllowed(int left, long now) {
        if (stayRank != current) { stayRank = current; stayLeft = left; stayProgressAt = now; return true; }
        if (left < stayLeft) { stayLeft = left; stayProgressAt = now; }
        return now - stayProgressAt < STAY_NO_PROGRESS;
    }

    /** Wartet dieser Block auf einen offenen Nachbarn aus einem spaeteren Abschnitt? */
    private boolean waitsOnLater(TargetIndex index, BlockPos p) {
        for (Direction d : Direction.values()) {
            BlockPos n = p.offset(d);
            if (index.isOpen(n) && rank(n) > current) return true;
        }
        return false;
    }

    /** So weit (Schritte ueber offene Nachbarn) wird eine fehlende Auflage zurueckverfolgt. */
    private static final int CHAIN_DEPTH = 8;

    /**
     * Von den wartenden Bloecken des aktuellen Abschnitts ueber offene Schematic-Nachbarn suchen, bis ein Block
     * kommt, der jetzt schon geht (fester Nachbar in der Welt): ihn und alles auf dem Weg dorthin vorziehen.
     */
    private void pullChains(TargetIndex index, net.minecraft.world.World world, List<BlockPos> waiting) {
        java.util.Map<BlockPos, BlockPos> parent = new java.util.HashMap<>();
        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.Map<BlockPos, Integer> depth = new java.util.HashMap<>();
        for (BlockPos w : waiting) { parent.put(w, null); depth.put(w, 0); queue.add(w); }
        while (!queue.isEmpty()) {
            BlockPos c = queue.poll();
            int d = depth.get(c);
            if (d >= CHAIN_DEPTH) continue;
            for (Direction dir : Direction.values()) {
                BlockPos n = c.offset(dir);
                if (parent.containsKey(n) || !index.isOpen(n)) continue;
                parent.put(n, c);
                depth.put(n, d + 1);
                if (index.contains(n) && BuildPlanner.hasSolidNeighbor(world, n)) {
                    // geht jetzt: den ganzen Weg zurueck bis zum Wartenden vorziehen (spaetere Abschnitte)
                    for (BlockPos q = n; q != null; q = parent.get(q)) if (rank(q) > current) pulled.add(q);
                } else {
                    queue.add(n);
                }
            }
        }
    }

    /** Bounding-Box des aktuellen Abschnitts {x0, y0, z0, x1, y1, z1} (fuer die Suche im Index), null ohne. */
    int[] currentBox() {
        if (current < 0) return null;
        int perBand = along * across;
        int b = current / perBand;
        int inBand = current % perBand;
        if (b % 2 == 1) inBand = perBand - 1 - inBand;
        int c = inBand / along;
        int ai = inBand % along;
        boolean forward = (c % 2 == 0) == ((start & 2) == 0);
        int a = forward ? ai : along - 1 - ai;
        if ((start & 1) != 0) c = across - 1 - c;
        int a0 = aLo + a * sizeA, a1 = Math.min(aHi, a0 + sizeA - 1);
        int c0 = cLo + c * sizeC, c1 = Math.min(cHi, c0 + sizeC - 1);
        int y0 = yLo + b * BAND, y1 = y0 + BAND - 1;
        return alongX ? new int[] {a0, y0, c0, a1, y1, c1} : new int[] {c0, y0, a0, c1, y1, a1};
    }

    /** Fuer Meldungen: "Abschnitt 3 von 12". */
    String describe() {
        if (current < 0 || used.isEmpty()) return "";
        return "Abschnitt " + (used.headSet(current, true).size()) + " von " + used.size();
    }
}

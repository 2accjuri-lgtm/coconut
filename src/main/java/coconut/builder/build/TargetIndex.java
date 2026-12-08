package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.schematic.Schematic;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Raeumlicher Index der noch offenen Zielbloecke (Weltkoordinaten).
 *
 * <p>Aufbau: Ebene (Y) -> 8x8-Zelle (X/Z) -> Positionen. So muss der Planner nur
 * die Zellen um den Spieler anfassen statt die ganze Schematic. Bestaetigt
 * korrekte Bloecke fliegen raus (wie Baritones {@code observedCompleted}),
 * gerade nicht baubare werden fuer eine Weile zurueckgestellt, und ein Sweep
 * mit festem Budget pro Tick raeumt bereits fertige Bloecke nach und nach aus -
 * ohne Baritones Lag-Spitze durch einen kompletten Rescan.
 *
 * <p>Wer nur auf einen Nachbarn wartet (Auflage, Halt fuer Fackel/Tuer/Pflanze), kommt
 * sofort wieder dran, sobald ein Nachbar fertig ist - nicht erst nach Ablauf eines Timers.
 */
final class TargetIndex {
    static final int CELL_SHIFT = 3; // 8 Bloecke je Zelle

    /**
     * NO_SUPPORT: nichts zum Anklicken da (nach ein paar Wartezeiten gibt es einen Hilfsblock).
     * DEPENDS: braucht einen bestimmten Nachbarn, der noch gebaut wird (Wand fuer die Fackel,
     * Boden fuer Tuer oder Pflanze, Block unter Sand) - kein Hilfsblock, einfach warten.
     * ELSEWHERE: von der jetzigen Stelle (z.B. oben auf einer Saeule) aus nicht - zaehlt nicht als Fehlversuch.
     * LATER: bewusst spaeter (z.B. Wasser erst, wenn ringsum alles steht) - kein Fehlversuch.
     */
    enum Reason { NO_SUPPORT, DEPENDS, NO_MATERIAL, WRONG_BLOCK, NO_PATH, NO_PLAN, ELSEWHERE, LATER }

    private record Deferred(BlockPos pos, long until) {}

    private static final int MAX_DEFERRALS = 4; // danach endgueltig ueberspringen (ausser Material)

    private final Schematic schematic;
    private final BlockPos origin;
    private final boolean identity;

    private final TreeMap<Integer, Map<Long, Set<BlockPos>>> layers = new TreeMap<>();
    private final PriorityQueue<Deferred> deferred = new PriorityQueue<>(Comparator.comparingLong(Deferred::until));
    private final Set<BlockPos> deferredSet = new HashSet<>();
    private final Map<BlockPos, Integer> deferCount = new HashMap<>();
    /** Nur wegen fehlendem Material zurueckgestellt - Ausloeser fuer den Restock. */
    private final Set<BlockPos> materialDeferred = new HashSet<>();
    private final ArrayDeque<BlockPos> sweep = new ArrayDeque<>();
    private final Set<BlockPos> droppedSet = new HashSet<>();
    /** Letzter Grund, warum eine Position zurueckgestellt wurde - fuer die Endmeldung. */
    private final Map<BlockPos, Reason> lastReason = new HashMap<>();
    /** Nur mangels Auflage zurueckgestellt - sobald ein Nachbar fertig ist, sofort wieder dran. */
    private final Set<BlockPos> supportDeferred = new HashSet<>();
    /** Wartet auf einen bestimmten Nachbarn (siehe {@link Reason#DEPENDS}) - ebenfalls sofort frei. */
    private final Set<BlockPos> dependDeferred = new HashSet<>();
    private final Set<BlockPos> elsewhereDeferred = new HashSet<>();
    /** Wie oft eine Position schon mangels Auflage gewartet hat. */
    private final Map<BlockPos, Integer> supportWaits = new HashMap<>();
    /** Wann eine Position zuletzt zurueckgestellt wurde. */
    private final Map<BlockPos, Long> deferredAt = new HashMap<>();

    /** Alle Positionen, reihum nachgeprueft (siehe {@link #verify}). */
    private final List<BlockPos> all = new ArrayList<>();
    private int verifyCursor;

    private int active;
    private int confirmed;
    private int dropped;

    /** Die Schematic samt Fliesswasser & Co. (fuer die Wasserplanung), darf null sein. */
    private final Schematic full;

    TargetIndex(Schematic schematic, BlockPos origin) {
        this(schematic, origin, null);
    }

    TargetIndex(Schematic schematic, BlockPos origin, Schematic full) {
        this.schematic = schematic;
        this.full = full;
        this.origin = origin;
        this.identity = origin.equals(BlockPos.ORIGIN);
        for (List<BlockPos> layer : schematic.byLayer().values()) {
            for (BlockPos rel : layer) {
                BlockPos world = identity ? rel : origin.add(rel);
                add(world);
                sweep.add(world);
                all.add(world);
            }
        }
    }

    static long cellKey(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }

    BlockState stateAt(BlockPos world) {
        return schematic.stateAt(identity ? world : world.subtract(origin));
    }

    /**
     * Steht laut Schematic an {@code world} Fluessigkeit derselben Art wie {@code fluid} (Quelle,
     * Fliessendes, Blasensaeule, Wasser in Kelp/Seegras/durchnaessten Bloecken)?
     */
    boolean fluidAt(BlockPos world, net.minecraft.fluid.Fluid fluid) {
        Schematic s = full != null ? full : schematic;
        BlockState st = s.stateAt(identity ? world : world.subtract(origin));
        return st != null && !st.getFluidState().isEmpty() && st.getFluidState().getFluid().matchesType(fluid);
    }

    // ------------------------------------------------------------------ Grundoperationen

    private void add(BlockPos p) {
        Set<BlockPos> cell = layers.computeIfAbsent(p.getY(), y -> new HashMap<>())
            .computeIfAbsent(cellKey(p.getX() >> CELL_SHIFT, p.getZ() >> CELL_SHIFT), k -> new LinkedHashSet<>());
        if (cell.add(p)) active++;
    }

    private boolean remove(BlockPos p) {
        Map<Long, Set<BlockPos>> layer = layers.get(p.getY());
        if (layer == null) return false;
        long key = cellKey(p.getX() >> CELL_SHIFT, p.getZ() >> CELL_SHIFT);
        Set<BlockPos> cell = layer.get(key);
        if (cell == null || !cell.remove(p)) return false;
        active--;
        if (cell.isEmpty()) layer.remove(key);
        if (layer.isEmpty()) layers.remove(p.getY());
        return true;
    }

    /** Aktiv offen (nicht zurueckgestellt)? */
    boolean contains(BlockPos p) {
        Map<Long, Set<BlockPos>> layer = layers.get(p.getY());
        if (layer == null) return false;
        Set<BlockPos> cell = layer.get(cellKey(p.getX() >> CELL_SHIFT, p.getZ() >> CELL_SHIFT));
        return cell != null && cell.contains(p);
    }

    private void forgetDeferral(BlockPos p) {
        materialDeferred.remove(p);
        supportDeferred.remove(p);
        dependDeferred.remove(p);
        elsewhereDeferred.remove(p);
    }

    /** Position steht korrekt -> endgueltig raus. */
    /** Nur Messung: wird beim endgueltigen Fertigmelden eines Blocks gerufen (Ebenen-Pruefung). */
    java.util.function.Consumer<BlockPos> confirmHook;

    void markCorrect(BlockPos p) {
        if (remove(p) | deferredSet.remove(p)) { confirmed++; if (confirmHook != null) confirmHook.accept(p); }
        deferCount.remove(p);
        forgetDeferral(p);
        supportAppeared(p);
    }

    /** Bei {@code p} steht jetzt ein Block: Nachbarn, die nur auf ihn (eine Auflage/einen Halt) gewartet haben, sind wieder dran. */
    void supportAppeared(BlockPos p) {
        if (supportDeferred.isEmpty() && dependDeferred.isEmpty()) return;
        for (Direction d : Direction.values()) {
            BlockPos n = p.offset(d);
            boolean waiting = supportDeferred.remove(n) | dependDeferred.remove(n);
            if (waiting && deferredSet.remove(n)) add(n);
        }
    }

    /** Position endgueltig ueberspringen. */
    void drop(BlockPos p) {
        if (remove(p) | deferredSet.remove(p)) dropped++;
        droppedSet.add(p);
        deferCount.remove(p);
        forgetDeferral(p);
    }

    /**
     * Position fuer {@code ticks} zurueckstellen. Nur unerreichbare Bloecke
     * ({@code NO_PATH}/{@code NO_PLAN}) werden nach zu vielen Versuchen endgueltig
     * aussortiert - fehlende Auflage/Material sind voruebergehend (kommen beim Weiterbauen)
     * und duerfen NIE zu einem Loch fuehren.
     */
    void defer(BlockPos p, int ticks, long now, Reason reason) {
        lastReason.put(p, reason);
        deferredAt.put(p, now);
        if (reason == Reason.NO_PATH || reason == Reason.NO_PLAN) {
            int n = deferCount.merge(p, 1, Integer::sum);
            if (n > MAX_DEFERRALS) { drop(p); return; }
        }
        if (remove(p)) {
            deferred.add(new Deferred(p, now + ticks));
            deferredSet.add(p);
            switch (reason) {
                case NO_MATERIAL -> materialDeferred.add(p);
                case NO_SUPPORT -> { supportDeferred.add(p); supportWaits.merge(p, 1, Integer::sum); }
                case DEPENDS -> dependDeferred.add(p);
                case ELSEWHERE -> elsewhereDeferred.add(p);
                default -> {}
            }
        }
    }

    /** Eine zurueckgestellte Position sofort wieder aufnehmen (z.B. weil sie von hier aus doch geht). */
    boolean release(BlockPos p) {
        if (!deferredSet.remove(p)) return false;
        forgetDeferral(p);
        add(p);
        return true;
    }

    /**
     * Eine als korrekt ausgetragene Position wieder aufnehmen - z.B. weil der Server
     * das Setzen abgelehnt hat und der Block wieder weg ist.
     */
    void reopen(BlockPos p) {
        railPartial.remove(p);
        railPartialBad.remove(p);
        if (isOpen(p) || droppedSet.contains(p) || held.containsKey(p) || stateAt(p) == null) return;
        add(p);
        if (confirmed > 0) confirmed--;
    }

    /**
     * Durchgang fuer alles Aufgegebene, das noch nicht stimmt: wieder aufnehmen, mit frischen
     * Zaehlern - oft ging es nur zu frueh nicht (Auflage kam erst spaeter). Wie oft das
     * passiert, entscheidet der Builder (nur solange der letzte Durchgang etwas gebracht hat).
     */
    int retryDropped(World world) {
        int n = 0;
        for (BlockPos p : new ArrayList<>(droppedSet)) {
            BlockState want = stateAt(p);
            if (want == null || !world.isPosLoaded(p) || WorldScanner.done(world, p, want)) continue;
            droppedSet.remove(p);
            deferCount.remove(p);
            supportWaits.remove(p);
            lastChance.remove(p);
            if (dropped > 0) dropped--;
            add(p);
            n++;
        }
        return n;
    }

    /** Einen aufgegebenen Block wieder aufnehmen (mit frischen Zaehlern) - z.B. weil sein Zugang jetzt frei wird. */
    boolean revive(BlockPos p) {
        if (!droppedSet.remove(p)) return false;
        deferCount.remove(p);
        supportWaits.remove(p);
        lastChance.remove(p);
        if (dropped > 0) dropped--;
        add(p);
        return true;
    }

    /**
     * Fertige Bloecke, die kurz weg sind, damit ein anderer Block gesetzt werden kann (Wert: der
     * Block, fuer den) - solange der noch offen ist, werden sie nicht wieder aufgebaut.
     */
    private final Map<BlockPos, BlockPos> held = new HashMap<>();

    void hold(BlockPos p, BlockPos forTarget) { held.put(p, forTarget); }
    boolean isHeld(BlockPos p) { return held.containsKey(p); }

    /**
     * Festgehaltene Bloecke, deren Zielblock steht (oder doch aufgegeben ist), wieder aufnehmen -
     * {@code onlyFor} != null: nur die fuer diesen Zielblock, egal wie es um ihn steht.
     */
    int releaseHolds(World world, BlockPos onlyFor) {
        int n = 0;
        for (var it = held.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            BlockPos t = e.getValue();
            if (onlyFor != null ? !onlyFor.equals(t) : isOpen(t)) continue; // wartet noch auf ihn
            it.remove();
            BlockState want = stateAt(e.getKey());
            if (want != null && !WorldScanner.done(world, e.getKey(), want)) { reopen(e.getKey()); n++; }
        }
        return n;
    }

    /**
     * Kandidaten fuer einen freigemachten Zugang in der Naehe von {@code eye}: aufgegebene Bloecke, die
     * noch fehlen, und zurueckgestellte, die schon mehrmals an Klick/Blickwinkel scheiterten.
     */
    List<BlockPos> accessCandidates(World world, Vec3d eye, double r) {
        List<BlockPos> out = new ArrayList<>();
        double r2 = r * r;
        for (BlockPos p : droppedSet) {
            if (eye.squaredDistanceTo(Vec3d.ofCenter(p)) > r2) continue;
            BlockState want = stateAt(p);
            if (want != null && !WorldScanner.done(world, p, want)) out.add(p);
        }
        for (BlockPos p : deferredSet) {
            Reason why = lastReason.get(p);
            if (why != Reason.NO_PLAN && why != Reason.ELSEWHERE) continue;
            if (deferCount.getOrDefault(p, 0) < 2 || eye.squaredDistanceTo(Vec3d.ofCenter(p)) > r2) continue;
            out.add(p);
        }
        out.sort(Comparator.comparingDouble(p -> eye.squaredDistanceTo(Vec3d.ofCenter(p))));
        return out;
    }

    /**
     * Eine Hilfsschiene bei {@code at}, damit die Schiene {@code forRail} richtig herauskommt (siehe BuildPlanner).
     * {@code support}: Stuetzblock darunter, der zuerst hin muss (Gleisfeld in der Luft) - sonst null.
     */
    record RailHelp(BlockPos at, BlockPos forRail, BlockState state, BlockPos support) {}

    /** Gewuenschte Hilfsschienen (der Builder setzt sie, wenn er dazu kommt). */
    private final Map<BlockPos, RailHelp> railHelps = new java.util.LinkedHashMap<>();

    void requestRailHelper(RailHelp h) { if (h != null) railHelps.putIfAbsent(h.forRail(), h); }

    private final Map<BlockPos, Integer> railWaits = new HashMap<>();
    int railWaits(BlockPos p) { return railWaits.getOrDefault(p, 0); }

    /**
     * Eine vergebliche Wartezeit der Schiene zaehlen - nur, wenn Warten nicht mehr helfen kann ({@code waitHelps} false:
     * ringsum steht keine Gleisschiene mehr aus). Sonst weckt jeder fertige Nachbar sie, und sie waere nach 6 Weckrufen
     * "lose" (Fungus: U-Gleise falsch); auch eine Zeitgrenze war zu frueh (Fungus Lauf 10: Schenkel-Ende nach ~2400 Ticks
     * lose gelegt, der fehlende Gleisnachbar kam erst spaeter - zwei Nachbarn verbogen). Ausweg bei echtem Stillstand:
     * die letzte Chance (dann lose).
     */
    void countRailWait(BlockPos p, boolean waitHelps, long now, int gap) {
        if (!waitHelps) railWaits.merge(p.toImmutable(), 1, Integer::sum);
        // Jede vergebliche Runde (auch mit Aussicht), hoechstens eine je gap Ticks - fuer den kurzen Abbau bei Verklemmung
        Long last = railStallAt.get(p);
        if (last == null || now - last >= gap) {
            railStallAt.put(p.toImmutable(), now);
            railStalls.merge(p.toImmutable(), 1, Integer::sum);
        }
    }

    private final Map<BlockPos, Integer> railStalls = new HashMap<>();
    private final Map<BlockPos, Long> railStallAt = new HashMap<>();
    /** Vergebliche Runden der Schiene (hoechstens eine je DEPEND_WAIT), auch solange Warten noch helfen koennte. */
    int railStalls(BlockPos p) { return railStalls.getOrDefault(p, 0); }

    /** Schienen, die vorerst als Vorstufe liegen (siehe {@link RailPlan#partialOk}) - gelten als gelegt. */
    private final Set<BlockPos> railPartial = new HashSet<>();
    /** Vorstufe, die gerade nicht mehr passt - seit wann (erst nach {@link #RAIL_BAD_WAIT} wieder aufnehmen). */
    private final Map<BlockPos, Long> railPartialBad = new HashMap<>();
    /** So lange darf eine Vorstufe unpassend aussehen (Server-Update der Nachbarn steht noch aus), bevor sie neu kommt. */
    static final int RAIL_BAD_WAIT = 40;

    boolean isRailPartial(BlockPos p) { return railPartial.contains(p); }

    /**
     * Eine fertige Schiene sieht gerade falsch aus (z.B. Nachkontrolle kurz nach einem Klick nebenan, das Server-Update
     * fehlt noch): nicht sofort neu legen, sondern wie eine Vorstufe beobachten - {@link #checkRailPartials} nimmt sie
     * erst nach {@link #RAIL_BAD_WAIT} Ticks wieder auf, wenn sie dann noch nicht passt.
     */
    void railSuspect(BlockPos p, long now) {
        BlockPos k = p.toImmutable();
        railPartial.add(k);
        railPartialBad.putIfAbsent(k, now);
    }

    /** Die Schiene liegt als Vorstufe: wie fertig austragen (die Gleis-Sperre sieht sie als gelegt) und merken. */
    void markRailPartial(BlockPos p) {
        markCorrect(p);
        railPartial.add(p.toImmutable());
        railPartialBad.remove(p);
        wakeRail(p);
    }

    /** Eine Schiene liegt (Endform oder Vorstufe): wer per Gleis-Sperre auf sie gewartet hat, ist gleich wieder dran. */
    void wakeRail(BlockPos r) {
        RailPlan rp = BuildPlanner.railPlan;
        if (rp == null) return;
        for (BlockPos q : rp.dependents(r)) if (isDeferred(q) && !waitsForMaterial(q)) release(q);
    }

    /**
     * Vorstufen nachpruefen: Endform erreicht -> austragen; passt eine nicht mehr (weder Endform noch gueltige Vorstufe)
     * und das schon {@link #RAIL_BAD_WAIT} Ticks lang -> wieder aufnehmen (wird neu gelegt). Liefert die wieder
     * aufgenommenen.
     */
    List<BlockPos> checkRailPartials(World world, long now) {
        List<BlockPos> out = new ArrayList<>();
        if (railPartial.isEmpty()) return out;
        for (BlockPos p : new ArrayList<>(railPartial)) {
            if (!world.isPosLoaded(p)) continue;
            switch (BuildPlanner.railFit(world, this, p, null)) {
                case FINAL -> { railPartial.remove(p); railPartialBad.remove(p); supportAppeared(p); } // z.B. Observer davor
                case PARTIAL -> railPartialBad.remove(p);
                case WRONG -> {
                    Long since = railPartialBad.putIfAbsent(p, now);
                    if (since == null || now - since < RAIL_BAD_WAIT) continue;
                    railPartial.remove(p);
                    railPartialBad.remove(p);
                    if (reopenCount.merge(p, 1, Integer::sum) > MAX_REOPEN) { railLoose.add(p); continue; } // bleibt so, Endmeldung nennt sie
                    reopen(p);
                    out.add(p);
                }
            }
        }
        return out;
    }

    /** Schienen, die am Ende anders liegen als geplant (lose gelegt oder Vorstufe, die sich nie fertig bog). */
    List<BlockPos> railMisshaped(World world) {
        List<BlockPos> out = new ArrayList<>();
        Set<BlockPos> all = new HashSet<>(railLoose);
        all.addAll(railPartial);
        for (BlockPos p : all) {
            BlockState want = stateAt(p);
            if (want != null && world.isPosLoaded(p) && world.getBlockState(p).isOf(want.getBlock())
                && !WorldScanner.matches(world.getBlockState(p), want)) out.add(p);
        }
        out.sort(Comparator.comparingInt(BlockPos::getY).thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ));
        return out;
    }

    /** Schienen, deren Form sich so nicht legen laesst - werden trotzdem gelegt (jede Form zaehlt). */
    private final Set<BlockPos> railLoose = new HashSet<>();
    boolean isRailLoose(BlockPos p) { return railLoose.contains(p); }
    void setRailLoose(BlockPos p) { railLoose.add(p.toImmutable()); }

    private final Set<BlockPos> railRemoved = new HashSet<>();
    boolean railRemovalAllowed(BlockPos p) { return !railRemoved.contains(p); }
    void noteRailRemoval(BlockPos p) { railRemoved.add(p.toImmutable()); }

    private final Map<BlockPos, Integer> railRebuilds = new HashMap<>();
    int railRebuilds(BlockPos p) { return railRebuilds.getOrDefault(p, 0); }
    void countRailRebuild(BlockPos p) { railRebuilds.merge(p, 1, Integer::sum); }

    /** Die gewuenschten Hilfsschienen (Kopie, aelteste zuerst). */
    List<RailHelp> railHelpList() { return new ArrayList<>(railHelps.values()); }

    /** Den Wunsch fuer diese Schiene vergessen (erledigt oder nicht mehr moeglich). */
    void forgetRailHelp(BlockPos forRail) { railHelps.remove(forRail); }

    /** Positionen, die schon eine letzte Chance bekommen haben. */
    private final Set<BlockPos> lastChance = new HashSet<>();

    /**
     * Es kommt nichts mehr voran: was noch wartet, bekommt eine letzte Chance (sofort wieder
     * aufgenommen - oft ist die Auflage inzwischen da), wer sie schon hatte, wird aufgegeben.
     * Liefert die Anzahl aufgegebener Positionen.
     */
    int giveUpDeferred() {
        List<BlockPos> list = new ArrayList<>(deferredSet);
        int n = 0;
        for (BlockPos p : list) {
            if (lastChance.add(p)) {
                deferredSet.remove(p);
                forgetDeferral(p);
                add(p);
            } else {
                drop(p);
                n++;
            }
        }
        return n;
    }

    /** Bis zu {@code max} Positionen, die gerade nur auf eine Auflage warten - die naechsten zuerst. */
    List<BlockPos> supportDeferredNear(BlockPos c, int max) {
        List<BlockPos> out = new ArrayList<>(supportDeferred);
        out.sort(Comparator.comparingDouble(p -> p.getSquaredDistance(c)));
        return out.size() > max ? out.subList(0, max) : out;
    }

    /** Wasserquellen, deren Wasser nach dem Setzen auslief: wie oft, und bis wann sie warten. */
    private final Map<BlockPos, Integer> spills = new HashMap<>();
    private final Map<BlockPos, Long> spillUntil = new HashMap<>();
    static final int SPILL_WAIT = 2400;

    /** Quelle lief aus (wird wieder aufgenommen) - liefert, zum wievielten Mal. */
    int markSpill(BlockPos p, long now) {
        spillUntil.put(p, now + SPILL_WAIT);
        return spills.merge(p, 1, Integer::sum);
    }

    int spills(BlockPos p) { return spills.getOrDefault(p, 0); }

    /** Wartet die Quelle noch nach dem letzten Auslaufen? */
    boolean spillWait(BlockPos p, long now) {
        Long u = spillUntil.get(p);
        return u != null && now < u;
    }

    /** Hatte {@code p} schon die letzte Chance (Stillstand)? Dann nicht mehr auf Schoeneres warten. */
    boolean hadLastChance(BlockPos p) { return lastChance.contains(p); }

    /** Kommt laut Schematic Wasser neben {@code p}? */
    boolean waterNear(BlockPos p) {
        for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.values()) {
            if (fluidAt(p.offset(d), net.minecraft.fluid.Fluids.WATER)) return true;
        }
        return false;
    }

    /** Wie oft {@code p} schon auf eine Auflage gewartet hat. */
    int supportWaits(BlockPos p) { return supportWaits.getOrDefault(p, 0); }

    /** Nach dem Abstieg von einer Saeule: was "von oben nicht ging", sofort wieder aufnehmen. */
    void releaseElsewhere() {
        for (BlockPos p : new ArrayList<>(elsewhereDeferred)) release(p);
        elsewhereDeferred.clear();
    }

    /** Leerlauf: alles Zurueckgestellte (ausser Material) sofort wieder aufnehmen. */
    void releaseAllNow() {
        for (BlockPos p : new ArrayList<>(deferredSet)) {
            if (materialDeferred.contains(p)) continue;
            release(p);
        }
    }

    /** Nach dem Nachfuellen: alle Material-Zurueckstellungen sofort wieder aufnehmen. */
    void releaseMaterial() {
        for (BlockPos p : new ArrayList<>(materialDeferred)) release(p);
        materialDeferred.clear();
    }

    /** Abgelaufene Zurueckstellungen wieder aufnehmen. */
    void releaseExpired(long now) {
        while (!deferred.isEmpty() && deferred.peek().until() <= now) {
            BlockPos p = deferred.poll().pos();
            if (!deferredSet.contains(p)) continue; // schon vorher freigegeben
            // Warten auf einen Nachbarn endet mit dem Nachbarn, nicht mit der Zeit - ausser er
            // steht inzwischen (dann hat supportAppeared es schon erledigt) oder der Timer ist lang.
            release(p);
        }
    }

    /** Budgetierter Sweep: bereits korrekte Bloecke austragen (1 Lookup je Position). */
    void sweep(World world, int budget) {
        while (budget-- > 0 && !sweep.isEmpty()) {
            BlockPos p = sweep.poll();
            if (!contains(p)) continue;
            BlockState want = stateAt(p);
            if (want == null) { drop(p); continue; }
            if (WorldScanner.done(world, p, want)) markCorrect(p);
        }
    }

    /** Zuletzt bei {@link #verify} wieder aufgenommene Position (fuer das Log). */
    BlockPos lastReopened;
    /**
     * Wie oft eine Position schon repariert wurde. Geht ein Block immer wieder kaputt (laufende
     * Redstone-Uhr, Kolben ...), wird er irgendwann nicht mehr repariert - sonst kreiste der Bot ewig.
     */
    private final Map<BlockPos, Integer> reopenCount = new HashMap<>();
    private static final int MAX_REOPEN = 6;

    /**
     * Nachkontrolle fertiger Bloecke, reihum mit festem Budget: stimmt einer nicht mehr
     * (zertrampelter Ackerboden, abgefallener Stiel, vom Server zurueckgesetzt ...), kommt
     * er wieder auf die Liste. Liefert die Zahl wieder aufgenommener Positionen.
     */
    int verify(World world, int budget) {
        if (all.isEmpty() || !sweep.isEmpty()) return 0;
        int reopened = 0;
        while (budget-- > 0) {
            BlockPos p = all.get(verifyCursor);
            verifyCursor = (verifyCursor + 1) % all.size();
            if (isOpen(p) || droppedSet.contains(p) || held.containsKey(p) || !world.isPosLoaded(p)) continue;
            BlockState want = stateAt(p);
            if (want != null && !WorldScanner.done(world, p, want)) {
                if (railLoose.contains(p) && world.getBlockState(p).isOf(want.getBlock())) continue; // Form geht so nicht - liegt
                if (RailSim.isRail(want)) {
                    if (railPartial.contains(p)) continue; // Vorstufe: prueft checkRailPartials
                    if (BuildPlanner.railFit(world, this, p, null) == BuildPlanner.RailFit.PARTIAL) {
                        railPartial.add(p.toImmutable()); // biegt sich noch richtig (z.B. als Endform bestaetigt, Server bog anders)
                        continue;
                    }
                }
                if (reopenCount.merge(p, 1, Integer::sum) > MAX_REOPEN) continue;
                reopen(p);
                lastReopened = p;
                reopened++;
            }
        }
        return reopened;
    }

    // ------------------------------------------------------------------ Abfragen

    Integer lowestLayer() { return layers.isEmpty() ? null : layers.firstKey(); }
    Integer higherLayer(int y) { return layers.higherKey(y); }

    /** Ebenen mit aktiven Positionen von {@code from} bis {@code to} (inklusive), aufsteigend. */
    NavigableSet<Integer> layersBetween(int from, int to) {
        if (to < from) return new java.util.TreeSet<>();
        return layers.subMap(from, true, to, true).navigableKeySet();
    }

    Set<BlockPos> cell(int layer, int cx, int cz) {
        Map<Long, Set<BlockPos>> l = layers.get(layer);
        return l == null ? null : l.get(cellKey(cx, cz));
    }

    /** Zell-Schluessel einer Ebene (fuer die Ausdehnung der Ringsuche). */
    Collection<Long> cellKeys(int layer) {
        Map<Long, Set<BlockPos>> l = layers.get(layer);
        return l == null ? List.of() : l.keySet();
    }

    /** Aktive (nicht zurueckgestellte) Positionen im Wuerfel mit Radius {@code r} um {@code c} - als Kopie. */
    List<BlockPos> activeNear(BlockPos c, int r) {
        return activeIn(c.getX() - r, c.getY() - r, c.getZ() - r, c.getX() + r, c.getY() + r, c.getZ() + r);
    }

    /** Aktive Positionen im Quader (inklusive) - als Kopie. */
    List<BlockPos> activeIn(int x0, int y0, int z0, int x1, int y1, int z1) {
        List<BlockPos> out = new ArrayList<>();
        int cx0 = x0 >> CELL_SHIFT, cx1 = x1 >> CELL_SHIFT;
        int cz0 = z0 >> CELL_SHIFT, cz1 = z1 >> CELL_SHIFT;
        for (Map<Long, Set<BlockPos>> layer : layers.subMap(y0, true, y1, true).values()) {
            for (int cx = cx0; cx <= cx1; cx++) {
                for (int cz = cz0; cz <= cz1; cz++) {
                    Set<BlockPos> cell = layer.get(cellKey(cx, cz));
                    if (cell == null) continue;
                    for (BlockPos p : cell) {
                        if (p.getX() >= x0 && p.getX() <= x1 && p.getZ() >= z0 && p.getZ() <= z1) out.add(p);
                    }
                }
            }
        }
        return out;
    }

    /** Wie {@link #activeNear}, aber auch zurueckgestellte (ausser wegen Material). */
    List<BlockPos> openNear(BlockPos c, int r) {
        List<BlockPos> out = activeNear(c, r);
        for (BlockPos p : deferredSet) {
            if (materialDeferred.contains(p)) continue;
            if (Math.abs(p.getX() - c.getX()) <= r && Math.abs(p.getY() - c.getY()) <= r && Math.abs(p.getZ() - c.getZ()) <= r) out.add(p);
        }
        return out;
    }

    /**
     * Zurueckgestellte Positionen in Reichweite des Auges, die man vor dem Weggehen nochmal
     * versuchen kann (nicht: Material fehlt, wartet auf Nachbarn, bewusst spaeter) - die naechsten zuerst.
     */
    List<BlockPos> retryableNear(Vec3d eye, double r, long now, int minAge) {
        List<BlockPos> out = new ArrayList<>();
        double r2 = r * r;
        for (BlockPos p : deferredSet) {
            if (materialDeferred.contains(p) || supportDeferred.contains(p) || dependDeferred.contains(p)) continue;
            if (lastReason.get(p) == Reason.LATER) continue;
            if (now - deferredAt.getOrDefault(p, Long.MIN_VALUE / 2) < minAge) continue; // eben erst gescheitert
            if (eye.squaredDistanceTo(Vec3d.ofCenter(p)) <= r2) out.add(p);
        }
        out.sort(Comparator.comparingDouble(p -> eye.squaredDistanceTo(Vec3d.ofCenter(p))));
        return out;
    }

    boolean isEmpty() { return active == 0 && deferredSet.isEmpty() && held.isEmpty(); }
    boolean hasMaterialDeferred() { return !materialDeferred.isEmpty(); }
    /** Wartet gerade etwas nur auf eine Auflage (z.B. ein schwebender Bau)? */
    boolean hasSupportDeferred() { return !supportDeferred.isEmpty(); }
    /** Positionen, die gerade nur auf Material warten. */
    Set<BlockPos> materialDeferred() { return materialDeferred; }
    /** Noch offen (aktiv oder zurueckgestellt)? */
    boolean isOpen(BlockPos p) { return contains(p) || deferredSet.contains(p); }
    boolean isDropped(BlockPos p) { return droppedSet.contains(p); }

    /** Alle noch offenen Positionen (aktiv + zurueckgestellt), z.B. fuer den Materialbedarf. */
    void forEachRemaining(Consumer<BlockPos> action) {
        for (Map<Long, Set<BlockPos>> layer : layers.values()) {
            for (Set<BlockPos> cell : layer.values()) cell.forEach(action);
        }
        deferredSet.forEach(action);
    }
    boolean hasDeferred() { return !deferredSet.isEmpty(); }
    /** Zurueckgestellt (nicht aktiv, nicht aufgegeben)? */
    boolean isDeferred(BlockPos p) { return deferredSet.contains(p); }

    /** Warum {@code p} gerade zurueckgestellt ist - null, wenn es nicht zurueckgestellt ist. */
    Reason deferReason(BlockPos p) { return deferredSet.contains(p) ? lastReason.get(p) : null; }
    /** Wartet auf einen bestimmten Nachbarn ({@link Reason#DEPENDS}: Gleis-Sperre, Dach ueber offener Schiene ...)? */
    boolean waitsOnDepend(BlockPos p) { return dependDeferred.contains(p); }
    /** Wartet nur auf Material? */
    boolean waitsForMaterial(BlockPos p) { return materialDeferred.contains(p); }
    /** Wartet {@code p} gerade auf einen Nachbarn (Auflage bzw. Halt, siehe {@link Reason#DEPENDS})? */
    boolean waitsOnNeighbor(BlockPos p) { return supportDeferred.contains(p) || dependDeferred.contains(p); }
    /** Die Schematic dieses Index (Weltkoordinaten, falls ohne Versatz angelegt). */
    Schematic schematic() { return schematic; }
    int active() { return active; }
    int deferredCount() { return deferredSet.size(); }
    int confirmed() { return confirmed; }
    int dropped() { return dropped; }
    /** Warum eine aufgegebene Position nicht klappte (Klartext). */
    String why(BlockPos p) {
        Reason r = lastReason.get(p);
        if (r == null) return "zu viele Fehlversuche";
        return switch (r) {
            case NO_PATH -> "kein Weg hin";
            case NO_PLAN -> "kein erlaubter Klick (Blickwinkel/Ausrichtung)";
            case NO_SUPPORT -> "keine Auflage";
            case DEPENDS -> "der Block, an dem er haengt, fehlt";
            case NO_MATERIAL -> "kein Material";
            case WRONG_BLOCK -> "falscher Block ging nicht weg";
            case ELSEWHERE -> "von keiner Stelle aus erreichbar";
            case LATER -> "wartete auf die Bloecke ringsum";
        };
    }

    /** Aufgegebene Positionen, die noch nicht stimmen (z.B. nicht erreichbar) - fuer die Endmeldung. */
    List<BlockPos> unfinished(World world) {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos p : droppedSet) {
            BlockState want = stateAt(p);
            if (want != null && !WorldScanner.done(world, p, want)) out.add(p);
        }
        out.sort(Comparator.comparingInt(BlockPos::getY).thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ));
        return out;
    }
    int total() { return schematic.size(); }
    boolean sweepDone() { return sweep.isEmpty(); }
}

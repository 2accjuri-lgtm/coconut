package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FluidBlock;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.schematic.Schematic;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * "Mine Out": alle Bloecke im Bereich der Schematic, die dort laut Schematic
 * Luft sein sollen, von oben nach unten abbauen.
 *
 * <p>Die Welt wird mit festem Budget pro Tick abgetastet (oberste Ebene zuerst),
 * gefundene Bloecke landen in einem Zellen-Index wie beim {@link TargetIndex}.
 * Positionen in nicht geladenen Chunks werden in einem spaeteren Durchlauf
 * nachgeholt. Lava und Wasser, die ins Loch liefen, werden vorher zugebaut (sealFluids); geht das nicht, bleibt der Block neben Lava stehen.
 */
public final class ClearIndex {
    private record Deferred(BlockPos pos, long until) {}

    private static final int MAX_DEFERRALS = 4;
    private static final int RESCAN_DELAY = 100;
    private static final int MAX_RADIUS = 8;

    /** Schematic, deren Bloecke stehen bleiben (null beim freien Abbau eines Bereichs). */
    private final Schematic placed;
    private final int minX, minY, minZ, maxX, maxY, maxZ;
    /**
     * 3x3-Spitzhacke: der Server baut beim Abbau eines Blocks die 3x3-Flaeche um ihn herum mit ab
     * (in der Ebene der angeklickten Flaeche). Angeklickt wird dann nur die Mitte jedes 3x3-Feldes
     * eines festen Rasters im Bereich (von oben) - so bleibt jede Flaeche im Bereich.
     */
    private final boolean grid3;

    private int cx, cy, cz;
    private boolean scanning = true;
    private boolean sawUnloaded;
    private int passes;
    private long rescanAt;

    private final TreeMap<Integer, Map<Long, Set<BlockPos>>> layers = new TreeMap<>();
    private final PriorityQueue<Deferred> deferred = new PriorityQueue<>(Comparator.comparingLong(Deferred::until));
    private final Set<BlockPos> deferredSet = new HashSet<>();
    private final Map<BlockPos, Integer> deferCount = new HashMap<>();
    private final Set<BlockPos> droppedSet = new HashSet<>();
    /** Hilfsbloecke des Builders - die gehoeren nicht zum Aushub. */
    private final Set<BlockPos> protectedSet = new HashSet<>();

    private int active;
    private int done;

    public ClearIndex(Schematic placed) {
        this.placed = placed;
        this.minX = placed.minX(); this.maxX = placed.maxX();
        this.minY = placed.minY(); this.maxY = placed.maxY();
        this.minZ = placed.minZ(); this.maxZ = placed.maxZ();
        this.grid3 = false;
        restartScan();
    }

    /** Freier Abbau: alles zwischen den Ecken {@code a} und {@code b} (inklusive). */
    public ClearIndex(BlockPos a, BlockPos b, boolean grid3) {
        this.placed = null;
        this.minX = Math.min(a.getX(), b.getX()); this.maxX = Math.max(a.getX(), b.getX());
        this.minY = Math.min(a.getY(), b.getY()); this.maxY = Math.max(a.getY(), b.getY());
        this.minZ = Math.min(a.getZ(), b.getZ()); this.maxZ = Math.max(a.getZ(), b.getZ());
        this.grid3 = grid3;
        restartScan();
    }

    /** Gehoert die Position zum Bereich? */
    public boolean contains(BlockPos p) {
        return p.getX() >= minX && p.getX() <= maxX && p.getY() >= minY && p.getY() <= maxY
            && p.getZ() >= minZ && p.getZ() <= maxZ;
    }

    public boolean grid3() { return grid3; }

    /** Der ganze Bereich als Box (Weltkoordinaten). */
    public net.minecraft.util.math.Box box() {
        return new net.minecraft.util.math.Box(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
    }

    /** Mitte des 3x3-Rasterfeldes, zu dem {@code p} gehoert (am Rand nach innen geschoben, damit die Flaeche im Bereich bleibt). */
    public BlockPos gridCenter(BlockPos p) {
        return new BlockPos(gridCoord(p.getX(), minX, maxX), p.getY(), gridCoord(p.getZ(), minZ, maxZ));
    }

    private static int gridCoord(int v, int lo, int hi) {
        if (hi - lo < 2) return v; // schmaler als 3: kein Raster moeglich
        return Math.min(lo + 1 + 3 * Math.floorDiv(v - lo, 3), hi - 1);
    }

    /** Bliebe die waagerechte 3x3-Flaeche um {@code p} ganz im Bereich? */
    public boolean patchFits(BlockPos p) {
        return p.getX() - 1 >= minX && p.getX() + 1 <= maxX && p.getZ() - 1 >= minZ && p.getZ() + 1 <= maxZ;
    }

    /**
     * Wie viele Bloecke ausserhalb des Bereichs naehme die 3x3-Flaeche um {@code p} mit, wenn die Flaeche
     * mit der Achse {@code axis} angeklickt wird (die 3x3-Ebene liegt quer dazu)? Luft zaehlt nicht.
     */
    public int patchDamage(World world, BlockPos p, Direction.Axis axis) {
        int n = 0;
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                BlockPos q = switch (axis) {
                    case Y -> p.add(a, 0, b);
                    case X -> p.add(0, a, b);
                    case Z -> p.add(a, b, 0);
                };
                if (contains(q)) continue;
                BlockState s = world.getBlockState(q);
                if (!isClear(s) && s.getHardness(world, q) >= 0) n++;
            }
        }
        return n;
    }

    /**
     * Tunnel: wie viele Bloecke der naechsten Scheibe (unter der von {@code p}) naehme die 3x3-Flaeche mit?
     * Angebrochene Querschnitte hinterlassen Reste am Rand, die dann nur noch ueber den Bereich hinaus gehen.
     */
    private int intrusion(World world, BlockPos p, Direction.Axis axis) {
        if (placed != null || !grid3 || p.getY() < minY || p.getY() > maxY) return 0;
        int s = slabOf(p.getY());
        // Gang: nichts unter seiner Sohle; Schicht fuer Schicht (zu flache/schmale Scheibe): nichts aus der Schicht darunter.
        int floor = tunnelSlab(s) ? slabBottom(s) : p.getY();
        int n = 0;
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                BlockPos q = switch (axis) {
                    case Y -> p.add(a, 0, b);
                    case X -> p.add(0, a, b);
                    case Z -> p.add(a, b, 0);
                };
                if (q.getY() < floor && contains(q) && !isClear(world.getBlockState(q))) n++;
            }
        }
        return n;
    }

    /** Wie schlecht waere diese Flaeche: Bloecke ausserhalb wiegen schwer, angebrochene naechste Scheibe leicht. */
    public int faceCost(World world, BlockPos p, Direction.Axis axis) {
        return 10 * patchDamage(world, p, axis) + intrusion(world, p, axis);
    }

    /** Wie viele weitere Bloecke der 3x3-Flaeche um {@code p} (quer zu {@code axis}) sind Spitzhacken-Material? */
    public int planePick(World world, BlockPos p, Direction.Axis axis) {
        int n = 0;
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                if (a == 0 && b == 0) continue;
                BlockPos q = switch (axis) {
                    case Y -> p.add(a, 0, b);
                    case X -> p.add(0, a, b);
                    case Z -> p.add(a, b, 0);
                };
                if (world.getBlockState(q).isIn(net.minecraft.registry.tag.BlockTags.PICKAXE_MINEABLE)) n++;
            }
        }
        return n;
    }

    /**
     * Flaechen von {@code p}, deren 3x3-Abbau nichts ausserhalb des Bereichs mitnimmt: zuerst von
     * oben/unten (waagerecht, Schicht fuer Schicht), sonst eine Seitenflaeche (senkrecht, z.B. entlang
     * einer Kante oder wo draussen schon Luft ist). Leer = keine - dann besser ein normales Werkzeug.
     */
    public List<Direction> cleanFaces3x3(World world, BlockPos p) {
        List<Direction> out = new ArrayList<>(6);
        for (Direction.Axis axis : new Direction.Axis[] {Direction.Axis.Y, Direction.Axis.X, Direction.Axis.Z}) {
            if (patchDamage(world, p, axis) > 0 || intrusion(world, p, axis) > 0) continue;
            out.add(Direction.from(axis, Direction.AxisDirection.POSITIVE));
            out.add(Direction.from(axis, Direction.AxisDirection.NEGATIVE));
        }
        return out;
    }

    /**
     * Sind die sauberen Flaechen {@code faces} nur verdeckt, weil davor noch ein Block aus dem Bereich
     * steht (keine liegt frei)? Dann lohnt Warten: der kommt ohnehin weg.
     */
    public boolean coveredInside(World world, BlockPos p, List<Direction> faces) {
        boolean covered = false;
        for (Direction f : faces) {
            BlockPos q = p.offset(f);
            if (isClear(world.getBlockState(q))) return false; // liegt frei - Umstellen hilft
            if (contains(q) && !droppedSet.contains(q)) covered = true;
        }
        return covered;
    }

    /** Wie oft {@code p} schon zurueckgestellt wurde. */
    public int deferrals(BlockPos p) { return deferCount.getOrDefault(p, 0); }

    public int minY() { return minY; }
    public int maxY() { return maxY; }

    /** Gilt als ausgehoben: Luft, oder eine Fluessigkeit (die man nicht abbauen kann). */
    public static boolean isClear(BlockState s) {
        return s.isAir() || s.getBlock() instanceof FluidBlock;
    }

    private void restartScan() {
        cx = minX; cz = minZ; cy = maxY;
        scanning = true;
        sawUnloaded = false;
        doneAtPassStart = done;
        addedInPass = 0;
    }

    // ------------------------------------------------------------------ Abtasten

    public void scan(World world, int budget, long now) {
        if (!scanning) {
            // Nachholen, was beim letzten Durchlauf in ungeladenen Chunks lag - und zum Schluss gegenpruefen,
            // bis ein ganzer Durchgang nach dem letzten Abbau nichts Neues mehr findet (nachgerutschter Kies,
            // Sand, der waehrend des Abbaus an eine schon leere Stelle gefallen ist).
            boolean recheck = sawUnloaded
                || (active == 0 && deferredSet.isEmpty() && cleanAtDone != done && this.now - lastDoneAt >= FALL_SETTLE);
            if (recheck && now >= rescanAt) restartScan();
            else return;
        }
        BlockPos.Mutable pos = new BlockPos.Mutable();
        while (budget-- > 0 && scanning) {
            pos.set(cx, cy, cz);
            if (!world.isPosLoaded(pos)) {
                sawUnloaded = true;
            } else if ((placed == null || placed.stateAt(pos) == null) && !isClear(world.getBlockState(pos))) {
                BlockPos p = pos.toImmutable();
                int before = active;
                if (!droppedSet.contains(p) && !deferredSet.contains(p) && !protectedSet.contains(p)) add(p);
                if (active > before) addedInPass++;
            }
            advance(now);
        }
    }

    /**
     * Nachgerutschtes in der Naehe sofort aufnehmen: Kies/Sand, der beim Abbau in schon leere Zellen (den eigenen Gang)
     * fiel, stand bisher bis zur Schlusskontrolle nicht auf der Liste - lag aber vor den Steinflaechen, die darauf
     * warteten ("Erst den Block davor"), bis sie aufgegeben wurden. Nur Rieselbloecke: eigene Weg-/Fuellbloecke nie.
     */
    public void rescanNear(World world, BlockPos c, int r) {
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int y = Math.max(minY, c.getY() - r); y <= Math.min(maxY, c.getY() + r); y++) {
            for (int x = Math.max(minX, c.getX() - r); x <= Math.min(maxX, c.getX() + r); x++) {
                for (int z = Math.max(minZ, c.getZ() - r); z <= Math.min(maxZ, c.getZ() + r); z++) {
                    p.set(x, y, z);
                    if (!world.isPosLoaded(p)) continue;
                    BlockState s = world.getBlockState(p);
                    if (!(s.getBlock() instanceof net.minecraft.block.FallingBlock)) continue;
                    if (placed != null && placed.stateAt(p) != null) continue;
                    BlockPos q = p.toImmutable();
                    if (active(q) || deferredSet.contains(q) || droppedSet.contains(q) || protectedSet.contains(q)) continue;
                    add(q);
                }
            }
        }
    }

    private void advance(long now) {
        if (++cx <= maxX) return;
        cx = minX;
        if (++cz <= maxZ) return;
        cz = minZ;
        if (--cy >= minY) return;
        scanning = false;
        passes++;
        if (addedInPass == 0 && done == doneAtPassStart) cleanAtDone = done;
        rescanAt = passes == 1 ? now + RESCAN_DELAY : now;
    }

    /** Stand von {@link #done} zu Beginn des laufenden Durchgangs und was er neu fand. */
    private int doneAtPassStart;
    private int addedInPass;
    /** Bei diesem {@link #done}-Stand fand ein ganzer Durchgang nichts Neues (-1 = noch nie). */
    private int cleanAtDone = -1;
    /** Wann zuletzt ein Block abgebaut war - danach kurz warten, bis Rieselndes gelandet ist. */
    private long lastDoneAt;
    private static final int FALL_SETTLE = 20;

    // ------------------------------------------------------------------ Index

    private static long cellKey(BlockPos p) {
        return TargetIndex.cellKey(p.getX() >> TargetIndex.CELL_SHIFT, p.getZ() >> TargetIndex.CELL_SHIFT);
    }

    private void add(BlockPos p) {
        Set<BlockPos> cell = layers.computeIfAbsent(p.getY(), y -> new HashMap<>())
            .computeIfAbsent(cellKey(p), k -> new LinkedHashSet<>());
        if (cell.add(p)) active++;
    }

    private boolean remove(BlockPos p) {
        Map<Long, Set<BlockPos>> layer = layers.get(p.getY());
        if (layer == null) return false;
        long key = cellKey(p);
        Set<BlockPos> cell = layer.get(key);
        if (cell == null || !cell.remove(p)) return false;
        active--;
        if (cell.isEmpty()) layer.remove(key);
        if (layer.isEmpty()) layers.remove(p.getY());
        return true;
    }

    public void markDone(BlockPos p) {
        if (remove(p) | deferredSet.remove(p)) { done++; lastDoneAt = now; }
        deferCount.remove(p);
    }

    public void protect(BlockPos p) {
        protectedSet.add(p);
        remove(p);
        deferredSet.remove(p);
    }

    public void unprotect(BlockPos p) {
        protectedSet.remove(p);
    }

    public void drop(BlockPos p) {
        remove(p);
        deferredSet.remove(p);
        deferCount.remove(p);
        droppedSet.add(p);
    }

    /**
     * Aufgegebene Bloecke wieder auf die Liste (Durchgang am Ende). Unzerstoerbares bleibt aufgegeben, schon Leeres
     * wird vergessen. Liefert, wie viele wieder dran sind.
     */
    public int retryDropped(World world) {
        int n = 0;
        for (var it = droppedSet.iterator(); it.hasNext(); ) {
            BlockPos p = it.next();
            if (!world.isPosLoaded(p)) continue;
            BlockState s = world.getBlockState(p);
            if (isClear(s)) { it.remove(); continue; }
            if (s.getHardness(world, p) < 0 || protectedSet.contains(p)) continue;
            it.remove();
            deferCount.remove(p);
            add(p);
            n++;
        }
        if (n > 0) cleanAtDone = -1;
        return n;
    }

    /** Unerreichbar: eine Weile zurueckstellen, nach mehreren Versuchen aufgeben. */
    public void defer(BlockPos p, int ticks, long now) {
        int n = deferCount.merge(p, 1, Integer::sum);
        if (n > MAX_DEFERRALS) { drop(p); return; }
        if (remove(p)) {
            deferred.add(new Deferred(p, now + ticks));
            deferredSet.add(p);
        }
    }

    public void releaseExpired(long now) {
        while (!deferred.isEmpty() && deferred.peek().until() <= now) {
            BlockPos p = deferred.poll().pos();
            if (deferredSet.remove(p)) add(p);
        }
    }

    // ------------------------------------------------------------------ Abfragen

    /** Erster Durchlauf noch nicht fertig - so lange wird noch nicht gebaut. */
    public boolean firstPassRunning() { return passes == 0; }
    public boolean hasTargets() { return active > 0; }
    public boolean isDone() {
        return passes > 0 && !scanning && !sawUnloaded && active == 0 && deferredSet.isEmpty() && cleanAtDone == done;
    }
    public int remaining() { return active + deferredSet.size(); }
    public int done() { return done; }
    /** Aufgegeben (Lava daneben, unzerstoerbar, unerreichbar). */
    public int dropped() { return droppedSet.size(); }

    public void forEachNear(Vec3d center, double range, Consumer<BlockPos> action) {
        double r2 = range * range;
        for (Map<Long, Set<BlockPos>> layer : layers.values()) {
            for (Set<BlockPos> cell : layer.values()) {
                for (BlockPos p : cell) {
                    if (center.squaredDistanceTo(Vec3d.ofCenter(p)) <= r2) action.accept(p);
                }
            }
        }
    }

    // ------------------------------------------------------------------ Planer

    /**
     * Naechster Abbau-Kandidat: oberste offene Ebene, wachsende Zell-Ringe um den
     * Spieler. Den Block direkt unter den eigenen Fuessen nimmt er nur, wenn in
     * Reichweite sonst nichts liegt.
     */
    public Optional<BuildPlanner.Candidate> next(World world, PlayerEntity player, double reach) {
        while (!layers.isEmpty()) {
            int layer = workLayer(player);
            int slab = slabOf(layer);
            Optional<BuildPlanner.Candidate> c = placed == null && tunnelSlab(slab)
                ? searchTunnel(world, player, reach, slab)
                : searchLayer(world, player, reach, layer);
            if (c.isPresent()) return c;
            if (layers.containsKey(layer) && workLayer(player) == layer) return Optional.empty();
        }
        return Optional.empty();
    }

    /** So wenige Bloecke in einer Ebene gelten als Rest (Rand, den ein frueherer Lauf nicht erreichte). */
    private static final int LEFTOVER_MAX = 64;
    /** Ebene, an der gerade gearbeitet wird (fuer {@link #workFloor}); MIN_VALUE = noch keine. */
    private int lastWorkLayer = Integer.MIN_VALUE;

    /**
     * Oberste Ebene, an der jetzt gearbeitet wird: normalerweise die oberste offene. Liegen ganz oben nur noch ein paar
     * Restbloecke hoch ueber ihm (Neustart in der halb abgebauten Grube: der Rand oben, den er schon einmal nicht
     * erreichte), dann zuerst darunter weiter - die Reste kommen zum Schluss. Sonst baute er sich nach dem Start erst
     * lange Wege zu den Ecken oben, statt einfach anzufangen (Nutzer 2026-12-08).
     */
    private int workLayer(PlayerEntity player) {
        int feet = player == null ? Integer.MAX_VALUE : player.getBlockY();
        Integer layer = layers.lastKey();
        while (layer != null && layer >= feet + 3 && layerSize(layer) <= LEFTOVER_MAX) {
            Integer lower = layers.lowerKey(layer);
            if (lower == null) break;
            layer = lower;
        }
        lastWorkLayer = layer;
        return layer;
    }

    private int layerSize(int y) {
        Map<Long, Set<BlockPos>> layer = layers.get(y);
        if (layer == null) return 0;
        int n = 0;
        for (Set<BlockPos> cell : layer.values()) n += cell.size();
        return n;
    }

    /**
     * Unterste Fusshoehe, auf der er beim freien Abbau auch ohne Rueckweg stehen darf: die Sohle des
     * jetzigen Tunnels bzw. die jetzige Schicht (dort gehoert er hin - tiefer, z.B. in eine Hoehle, nicht).
     */
    public int workFloor() {
        if (placed != null || layers.isEmpty()) return Integer.MAX_VALUE;
        int layer = lastWorkLayer != Integer.MIN_VALUE && layers.containsKey(lastWorkLayer) ? lastWorkLayer : layers.lastKey();
        int s = slabOf(layer);
        return tunnelSlab(s) ? slabBottom(s) : layer;
    }

    // ------------------------------------------------------------------ Schlangenlinien (freier Abbau)

    /** Breite einer Bahn: normal eine Reihe, mit der 3x3-Spitzhacke eine Reihe von 3x3-Feldern. */
    private int bandWidth() { return grid3 ? 3 : 1; }

    private boolean alongX() { return (maxX - minX) >= (maxZ - minZ); }

    /**
     * Je Schicht (bzw. Tunnel-Scheibe, {@link #slabKey}) die Ecke, an der die Schlange beginnt
     * (Bit 1: Bahnen von der anderen Seite, Bit 2: erste Bahn rueckwaerts).
     */
    private final Map<Integer, Integer> snakeStart = new HashMap<>();
    /** Die offenen Ziele der letzten Suche in Abbau-Reihenfolge (fuer die Standplatzwahl). */
    private List<BlockPos> order = List.of();
    /** Tunnel: mit welcher Flaeche (Achse) die Ziele der letzten Suche angeschlagen werden sollen. */
    private final Map<BlockPos, Direction.Axis> intent = new HashMap<>();

    /**
     * Stelle in der Schlangenlinie: Bahnen von {@link #bandWidth} Bloecken entlang der laengeren Seite,
     * jede zweite in Gegenrichtung - so geht er die Schicht einmal ab, ohne zurueck zu muessen.
     */
    private long snakeKey(BlockPos p, int start) {
        boolean alongX = alongX();
        int w = bandWidth();
        int across = alongX ? p.getZ() - minZ : p.getX() - minX;
        int bands = Math.floorDiv(alongX ? maxZ - minZ : maxX - minX, w) + 1;
        int band = Math.floorDiv(across, w);
        if ((start & 1) != 0) band = bands - 1 - band; // Bahngrenzen bleiben am Raster, nur die Reihenfolge kehrt sich um
        int along = alongX ? p.getX() - minX : p.getZ() - minZ;
        int len = alongX ? maxX - minX : maxZ - minZ;
        boolean forward = (band % 2 == 0) == ((start & 2) == 0);
        return (long) band * 1_000_000L + (forward ? along : len - along);
    }

    private long bandOf(long key) { return key / 1_000_000L; }

    /**
     * Die naechsten {@code n} offenen Ziele ab {@code from} (einschliesslich) in Abbau-Reihenfolge - fuer
     * die Standplatzwahl: ein Platz, von dem aus moeglichst viele davon gehen, spart das naechste Laufen.
     */
    public List<BlockPos> snakeAhead(BlockPos from, int n) {
        int i = order.indexOf(from);
        if (i < 0) return List.of();
        return new ArrayList<>(order.subList(i, Math.min(order.size(), i + n)));
    }

    /** Jede Schicht beginnt an der Ecke, die ihm beim Erreichen der Schicht am naechsten ist (= wo die letzte endete). */
    private int snakeStart(int key, PlayerEntity player) {
        return snakeStart.computeIfAbsent(key, l -> {
            boolean alongX = alongX();
            double cxm = (minX + maxX + 1) / 2.0, czm = (minZ + maxZ + 1) / 2.0;
            double across = alongX ? player.getZ() - czm : player.getX() - cxm;
            double along = alongX ? player.getX() - cxm : player.getZ() - czm;
            int nearest = (across > 0 ? 1 : 0) | (along > 0 ? 2 : 0);
            // Schicht: dort weiter, wo die Schlange der Schicht darueber geendet hat (Ecke gegenueber vom Start) -
            // ausser er steht weit weg davon (dort war oben nichts mehr), dann die Ecke bei ihm.
            boolean slab = key < minY || key > maxY;
            if (slab && key == slabKey(0)) return nearest; // erste Scheibe (key - 1 liefe ueber)
            // Gang-Scheiben: Schluessel slabKey(s); die vorige ist s-1, s-2 ... (Bahnen von 3 wie die Schicht-Schlange)
            // Nach Scheiben-Nummer zaehlen, nicht ueber die Schluessel: die liegen bei Integer.MIN_VALUE, und
            // "y >= slabKey(0)" war immer wahr - ohne Eintrag darueber (Neustart, obere Scheiben schon leer) lief
            // die Schleife ueber MIN_VALUE hinaus durch alle 4 Mrd. Werte (Spiel fror ein, 2026-12-08).
            if (slab) {
                for (int s = key - slabKey(0) - 1; s >= 0; s--) {
                    Integer above = snakeStart.get(slabKey(s));
                    if (above == null) continue;
                    int end = snakeEnd(above);
                    return cornerDist(end, player) <= CORNER_KEEP ? end : nearest;
                }
                return nearest;
            }
            for (int y = key + 1; y <= maxY; y++) {
                Integer above = snakeStart.get(y);
                if (above == null) continue;
                int end = snakeEnd(above);
                return cornerDist(end, player) <= CORNER_KEEP ? end : nearest;
            }
            return nearest;
        });
    }

    /** So nah (waagerecht) muss er an der Endecke der Schicht darueber stehen, damit die neue dort beginnt. */
    private static final double CORNER_KEEP = 8;

    /** Ecke, an der eine Schicht-Schlange mit Startecke {@code start} endet. */
    private int snakeEnd(int start) {
        boolean alongX = alongX();
        int bands = Math.floorDiv(alongX ? maxZ - minZ : maxX - minX, bandWidth()) + 1;
        boolean lastForward = ((bands - 1) % 2 == 0) == ((start & 2) == 0);
        int across = bands > 1 ? (start & 1) ^ 1 : (start & 1);
        return across | (lastForward ? 2 : 0);
    }

    /** Waagerechter Abstand des Spielers zur Ecke {@code corner} (Bits wie {@link #snakeStart}). */
    private double cornerDist(int corner, PlayerEntity player) {
        boolean alongX = alongX();
        boolean hiAcross = (corner & 1) != 0, hiAlong = (corner & 2) != 0;
        double x = alongX ? (hiAlong ? maxX + 1 : minX) : (hiAcross ? maxX + 1 : minX);
        double z = alongX ? (hiAcross ? maxZ + 1 : minZ) : (hiAlong ? maxZ + 1 : minZ);
        double dx = player.getX() - x, dz = player.getZ() - z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** Ziele nach Rang, bei gleichem Rang das naehere zuerst. */
    private static List<BlockPos> ordered(Map<BlockPos, Long> keys, Vec3d eye) {
        List<BlockPos> out = new ArrayList<>(keys.keySet());
        out.sort(Comparator.<BlockPos>comparingLong(keys::get).thenComparingDouble(t -> eye.squaredDistanceTo(Vec3d.ofCenter(t))));
        return out;
    }

    /**
     * Freier Abbau: Schicht fuer Schicht in Schlangenlinien. Naechster ist der erste offene Block der
     * Linie; liegen in Reichweite weitere derselben Bahn, zuerst der vorderste davon - nie ein Block
     * aus einer spaeteren Bahn, solange in dieser noch etwas offen ist (sonst muesste er zurueck).
     */
    private Optional<BuildPlanner.Candidate> searchSnake(World world, PlayerEntity player, double reach, int layer) {
        Vec3d eye = player.getEyePos();
        double reachSq = reach * reach;
        BlockPos feet = player.getBlockPos().down();
        Map<Long, Set<BlockPos>> cells = layers.get(layer);
        if (cells == null) return Optional.empty();
        List<BlockPos> all = new ArrayList<>();
        for (Set<BlockPos> cell : cells.values()) all.addAll(cell);

        int start = snakeStart(layer, player);
        BlockPos first = null;
        long firstKey = Long.MAX_VALUE;
        List<BlockPos> targets = new ArrayList<>();
        Map<BlockPos, Long> keys = new HashMap<>();
        intent.clear();
        fillWanted.clear();
        for (BlockPos pos : all) {
            BlockState s = world.getBlockState(pos);
            if (isClear(s)) { markDone(pos); continue; }
            if (s.getHardness(world, pos) < 0 || lavaBlocks(world, pos)) { drop(pos); continue; }
            BlockPos t = pos;
            if (grid3) {
                // 3x3: immer die Mitte des Feldes anschlagen (von oben) - ein Schlag daneben nimmt nur ein 2x2-Stueck
                // des Feldes mit und reisst die Nachbarfelder an.
                BlockPos c = gridCenter(pos);
                if (!c.equals(pos)) {
                    // Mitte eben angeschlagen: die Nachbarn verschwinden erst mit den Server-Updates - diese Bloecke
                    // auslassen (nicht als "Mitte fehlt" behandeln), aber mit dem naechsten Feld gleich weitermachen.
                    if (settling(c) && planePick(world, c, Direction.Axis.Y) > 0) continue;
                    if (active(c)) t = c;
                    // Mitte nur zurueckgestellt (stand darauf, verdeckt): auf sie warten statt daneben zu schlagen.
                    else if (deferredSet.contains(c)) continue;
                    // Mitte fehlt (Erde/Kies mit der Schaufel weg, Hoehle, Randreihe): Stein hineinsetzen, den anschlagen.
                    else if (fillWorth(world, c, Direction.Axis.Y)) { fillWanted.add(c); t = c; }
                }
                if (t.equals(c)) intent.put(t, Direction.Axis.Y);
            }
            targets.add(t);
            long k = snakeKey(t, start);
            keys.merge(t, k, Math::min);
            if (k < firstKey) { firstKey = k; first = t; }
        }
        order = ordered(keys, eye);
        if (first == null) return Optional.empty();
        long band = bandOf(firstKey);
        BlockPos best = null;
        long bestKey = Long.MAX_VALUE;
        boolean feetOpen = false;
        for (BlockPos t : targets) {
            long k = snakeKey(t, start);
            if (bandOf(k) != band || k >= bestKey) continue;
            if (eye.squaredDistanceTo(Vec3d.ofCenter(t)) > reachSq) continue;
            if (t.equals(feet)) { feetOpen = true; continue; } // den unter sich erst, wenn sonst nichts mehr geht
            best = t;
            bestKey = k;
        }
        if (best == null && feetOpen) best = feet;
        return best != null ? Optional.of(candidate(best, true)) : Optional.of(candidate(first, false));
    }

    // ------------------------------------------------------------------ Tunnel (Scheiben von oben)

    /**
     * Freier Abbau in Scheiben von oben, jede als Gang in Schlangenlinien:
     * <ul>
     *   <li>3x3-Spitzhacke: je 3 Schichten. An der Startecke 3 runter (waagerechte 3x3-Flaechen von oben),
     *       dann vor sich her je ein senkrechter Querschnitt 3 breit, 3 hoch - Bahnen von 3. In die naechste
     *       Bahn geht es von der Seite (3 senkrechte Flaechen quer), eine Restbahn (1-2 Reihen) ganz von der
     *       Seite.</li>
     *   <li>normale Spitzhacke: je 2 Schichten als Gang 1 breit, 2 hoch. An der Startecke 2 runter, dann je
     *       Feld erst oben, dann unten.</li>
     * </ul>
     */
    /**
     * Nutzer 2026-12-07: ohne 3x3 Schicht fuer Schicht, jede Schicht eine Schlange von einer Ecke zur gegenueberliegenden
     * ({@link #searchSnake}, Bahnen von 1). Mit 3x3 "eine 3x3-Linie graben": Gang 3 breit, 3 hoch in Schlangenlinien
     * ({@link #searchTunnel}), immer auf die Mitte. {@code false} = normale Spitzhacke ebenfalls als Gang 2 hoch.
     */
    private static final boolean LAYERS_ONLY = true;

    private int slabH() { return grid3 ? 3 : 2; }
    private int slabOf(int y) { return Math.floorDiv(maxY - y, slabH()); }
    private int slabTop(int s) { return maxY - slabH() * s; }
    private int slabBottom(int s) { return Math.max(minY, maxY - slabH() * s - (slabH() - 1)); }
    /** Schluessel fuer die Startecke einer Scheibe (neben denen der Schichten). */
    private static int slabKey(int s) { return Integer.MIN_VALUE + s; }

    /**
     * Wird diese Scheibe als Gang abgebaut? Der normale Gang geht immer. Mit der 3x3-Spitzhacke braucht es
     * 3 Schichten - oder 2, wenn darueber schon ausgehoben ist (der Querschnitt reicht dann eine Schicht
     * hoch ins Leere) - und mindestens 3x3 Grundflaeche. Sonst Schicht fuer Schicht von oben.
     */
    private boolean tunnelSlab(int s) {
        if (!grid3) return !LAYERS_ONLY;
        int h = slabTop(s) - slabBottom(s) + 1;
        return maxX - minX >= 2 && maxZ - minZ >= 2 && (h == 3 || (h == 2 && s > 0));
    }

    /** 3x3-Tunnel: Mitten, die fehlen und vor dem Anschlagen mit einem Stein gefuellt werden sollen (letzte Suche). */
    private final Set<BlockPos> fillWanted = new HashSet<>();
    /** Hier ging das Fuellen nicht (kein Stein, kein Klick) - dann die Bloecke einzeln. */
    private final Set<BlockPos> noFill = new HashSet<>();
    /** Ab so vielen Stein-Bloecken in der 3x3-Flaeche lohnt es, eine fehlende Mitte zu fuellen. */
    private static final int FILL_MIN_STONE = 2;

    /** Soll in die (leere) Mitte {@code p} erst ein Stein gesetzt werden? */
    public boolean needsFill(World world, BlockPos p) {
        return fillWanted.contains(p) && !noFill.contains(p) && world.getBlockState(p).isAir();
    }

    public void noFill(BlockPos p) {
        noFill.add(p);
        fillWanted.remove(p);
    }

    /** Selbst gesetzter Block, der zum Aushub gehoert (gefuellte Mitte, Boden ueber einer Luecke): abbauen. */
    public void track(BlockPos p) {
        protectedSet.remove(p);
        droppedSet.remove(p);
        deferCount.remove(p);
        if (deferredSet.remove(p)) deferred.removeIf(d -> d.pos().equals(p));
        if (contains(p)) add(p);
    }

    /**
     * Wann (Builder-Tick) welcher Block zuletzt mit der 3x3-Spitzhacke abgebaut wurde: der Client bricht nur
     * ihn selbst, die Nachbarn der Flaeche verschwinden erst mit den Server-Updates einen Moment spaeter.
     * Bis dahin nicht neu planen (sonst: Mitte "fehlt", Stein drumherum -> unnoetig fuellen).
     */
    private final Map<BlockPos, Long> brokeAt = new HashMap<>();
    private long now;
    private static final int SETTLE_TICKS = 8;

    public void tickClock(long now) { this.now = now; }
    public void broke(BlockPos p) { brokeAt.put(p, now); }

    private boolean settling(BlockPos t) {
        Long b = brokeAt.get(t);
        if (b == null) return false;
        if (now - b < SETTLE_TICKS) return true;
        brokeAt.remove(t);
        return false;
    }

    private boolean fillWorth(World world, BlockPos t, Direction.Axis axis) {
        return grid3 && axis != null && contains(t) && !noFill.contains(t) && world.getBlockState(t).isAir()
            && planePick(world, t, axis) >= FILL_MIN_STONE;
    }

    /** Lage einer Tunnel-Scheibe, gerechnet ab ihrer Startecke (Bahnen und Richtung relativ dazu). */
    private final class Tunnel {
        final boolean alongX = alongX();
        final boolean flipC;
        final boolean forwardFirst;
        final int aLo, aHi, cLo, cHi, width, len, lo, hi, mid;

        Tunnel(int s, int start) {
            flipC = (start & 1) != 0;
            forwardFirst = (start & 2) == 0;
            aLo = alongX ? minX : minZ; aHi = alongX ? maxX : maxZ;
            cLo = alongX ? minZ : minX; cHi = alongX ? maxZ : maxX;
            width = cHi - cLo + 1;
            len = aHi - aLo + 1;
            lo = slabBottom(s);
            hi = slabTop(s);
            mid = lo + 1;
        }

        int cRel(BlockPos p) { int c = alongX ? p.getZ() : p.getX(); return flipC ? cHi - c : c - cLo; }
        int cAbs(int rel) { return flipC ? cHi - rel : cLo + rel; }
        boolean forward(int band) { return (band % 2 == 0) == forwardFirst; }
        int aRel(BlockPos p, int band) { int a = alongX ? p.getX() : p.getZ(); return forward(band) ? a - aLo : aHi - a; }
        int aAbs(int rel, int band) { return forward(band) ? aLo + rel : aHi - rel; }
        boolean full(int band) { return 3 * band + 2 < width; }
        BlockPos at(int a, int c, int y) { return alongX ? new BlockPos(a, y, c) : new BlockPos(c, y, a); }
        Direction.Axis alongAxis() { return alongX ? Direction.Axis.X : Direction.Axis.Z; }
        Direction.Axis acrossAxis() { return alongX ? Direction.Axis.Z : Direction.Axis.X; }
    }

    private record Work(BlockPos target, Direction.Axis axis, long key) {}

    /** Normale Spitzhacke: Gang 1 breit, 2 hoch - je Feld erst oben, dann unten; an der Startecke 2 runter. */
    private Work lineWork(Tunnel g, BlockPos p) {
        int band = g.cRel(p);
        int aRel = g.aRel(p, band);
        int fromTop = g.hi - p.getY();
        long sub = band == 0 && aRel == 0 ? fromTop : 10 + 2L * aRel + fromTop;
        return new Work(p, null, (long) band * 1_000_000L + sub);
    }

    /**
     * Welcher Anschlag nimmt {@code p} mit, mit welcher Flaeche, und wann ist er dran? Bei der 3x3-Spitzhacke
     * ist das Ziel die Mitte der Flaeche - auch wenn sie fehlt (dann entscheidet {@link #searchTunnel}).
     */
    private Work tunnelWork(Tunnel g, BlockPos p) {
        if (!grid3) return lineWork(g, p);
        int cRel = g.cRel(p);
        int band = cRel / 3;
        int row = cRel - 3 * band;
        int aRel = g.aRel(p, band);
        long base = (long) band * 1_000_000L;
        BlockPos t;
        Direction.Axis axis;
        long sub;
        if (!g.full(band)) {
            // Restbahn: von der fertigen Bahn aus seitlich, Reihe fuer Reihe, je 3 entlang
            int aC = Math.min(1 + 3 * (aRel / 3), g.len - 2);
            t = g.at(g.aAbs(aC, band), g.cAbs(cRel), g.mid);
            axis = g.acrossAxis();
            sub = 10 + 3L * aC + row;
        } else if (aRel <= 2 && band == 0) {
            // Einstieg: an der Startecke 3 runter
            t = g.at(g.aAbs(1, band), g.cAbs(1), p.getY());
            axis = Direction.Axis.Y;
            sub = g.hi - p.getY();
        } else if (aRel <= 2) {
            // Einstieg in die naechste Bahn: von der fertigen aus seitlich, Reihe fuer Reihe
            t = g.at(g.aAbs(1, band), g.cAbs(cRel), g.mid);
            axis = g.acrossAxis();
            sub = row;
        } else {
            // Querschnitt vor ihm: 3 breit, 3 hoch
            t = g.at(alongX() ? p.getX() : p.getZ(), g.cAbs(3 * band + 1), g.mid);
            axis = g.alongAxis();
            sub = 10 + aRel;
        }
        return new Work(t, axis, base + sub);
    }

    /**
     * Tunnel-Scheibe: streng der Reihe nach - jeder Anschlag legt erst die Flaeche fuer den naechsten frei.
     */
    private Optional<BuildPlanner.Candidate> searchTunnel(World world, PlayerEntity player, double reach, int slab) {
        Tunnel g = new Tunnel(slab, snakeStart(slabKey(slab), player));
        Vec3d eye = player.getEyePos();
        Map<BlockPos, Long> keys = new HashMap<>();
        intent.clear();
        fillWanted.clear();
        List<BlockPos> all = new ArrayList<>();
        for (Map<Long, Set<BlockPos>> cells : layers.subMap(g.lo, true, g.hi, true).values()) {
            for (Set<BlockPos> cell : cells.values()) all.addAll(cell);
        }
        for (BlockPos pos : all) {
            BlockState s = world.getBlockState(pos);
            if (isClear(s)) { markDone(pos); continue; }
            if (s.getHardness(world, pos) < 0 || lavaBlocks(world, pos)) { drop(pos); continue; }
            Work w = tunnelWork(g, pos);
            // Flaeche des letzten Schlags verschwindet gerade (Server-Updates): ihre Bloecke auslassen, nicht warten -
            // der naechste Querschnitt haengt nicht daran (Nutzer: "stoppt zwischen jedem Abbauen").
            if (!w.target().equals(pos) && w.axis() != null && settling(w.target())
                && planePick(world, w.target(), w.axis()) > 0) continue;
            if (!w.target().equals(pos) && !active(w.target())) {
                // Mitte fehlt (Hoehle, mit der Schaufel weg): lohnt es, einen Stein hineinzusetzen und den
                // anzuschlagen? Sonst den Block selbst, wenn seine Flaeche dran ist.
                if (fillWorth(world, w.target(), w.axis())) fillWanted.add(w.target());
                else w = new Work(pos, null, w.key());
            }
            keys.merge(w.target(), w.key(), Math::min);
            if (w.axis() != null) intent.put(w.target(), w.axis());
        }
        order = ordered(keys, eye);
        if (order.isEmpty()) return Optional.empty();
        BlockPos first = order.get(0);
        return Optional.of(candidate(first, eye.squaredDistanceTo(Vec3d.ofCenter(first)) <= reach * reach));
    }

    /**
     * In der Linie mitlaufen: das Fussfeld direkt hinter {@code t} in der schon abgebauten Linie - im Tunnel
     * auf der Sohle hinter dem Querschnitt (beim seitlichen Einstieg in der Reihe daneben), beim normalen
     * Abbau in der Reihe hinter dem Block (am Reihenanfang in der Reihe daneben). Null = frei waehlen
     * (Grube, einzelne Reste, noch nichts ausgehoben).
     */
    public BlockPos lineStand(World world, BlockPos t) {
        if (placed != null || !contains(t)) return null;
        int slab = slabOf(t.getY());
        if (!tunnelSlab(slab)) return null;
        Integer start = snakeStart.get(slabKey(slab));
        if (start == null) return null;
        Tunnel g = new Tunnel(slab, start);
        BlockPos s;
        if (!grid3) {
            // Gang: im Feld dahinter, am Reihenanfang im Feld daneben (Ende der vorigen Reihe)
            int band = g.cRel(t);
            int aRel = g.aRel(t, band);
            if (aRel > 0) s = g.at(g.aAbs(aRel - 1, band), g.cAbs(band), g.lo);
            else if (band > 0) s = g.at(g.alongX ? t.getX() : t.getZ(), g.cAbs(band - 1), g.lo);
            else return null; // 2 runter an der Startecke: von oben
        } else {
            Direction.Axis a = intent.get(t);
            if (a == null || a == Direction.Axis.Y) return null;
            int cRel = g.cRel(t);
            int band = cRel / 3;
            s = a == g.alongAxis()
                ? g.at(g.aAbs(g.aRel(t, band) - 1, band), g.cAbs(cRel), g.lo)
                : g.at(g.alongX ? t.getX() : t.getZ(), g.cAbs(cRel - 1), g.lo);
        }
        return open(world, s) ? s : null;
    }

    /** Frei zum Stehen: Fuss- und Kopffeld leer. */
    private static boolean open(World world, BlockPos feet) {
        return isClear(world.getBlockState(feet)) && isClear(world.getBlockState(feet.up()));
    }

    /**
     * Die geplante Flaeche fuer {@code p} (Tunnel: Querschnitt, Grube von oben, Einstieg von der Seite),
     * sofern ihre 3x3-Ebene draussen nichts mitnimmt. Leer = keine Vorgabe.
     */
    public List<Direction> plannedFaces(World world, BlockPos p) {
        Direction.Axis a = intent.get(p);
        if (a == null || faceCost(world, p, a) > 0) return List.of();
        return List.of(Direction.from(a, Direction.AxisDirection.POSITIVE), Direction.from(a, Direction.AxisDirection.NEGATIVE));
    }

    private Optional<BuildPlanner.Candidate> searchLayer(World world, PlayerEntity player, double reach, int layer) {
        if (placed == null) return searchSnake(world, player, reach, layer);
        Vec3d eye = player.getEyePos();
        double reachSq = reach * reach;
        BlockPos feet = player.getBlockPos().down();
        int pcx = player.getBlockX() >> TargetIndex.CELL_SHIFT;
        int pcz = player.getBlockZ() >> TargetIndex.CELL_SHIFT;

        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        BlockPos nearest = null;
        double nearestD = Double.MAX_VALUE;

        Map<Long, Set<BlockPos>> cells = layers.get(layer);
        if (cells == null) return Optional.empty();
        int radius = 0;
        for (long key : cells.keySet()) {
            int dx = Math.abs((int) (key >> 32) - pcx), dz = Math.abs((int) key - pcz);
            radius = Math.max(radius, Math.max(dx, dz));
        }
        radius = Math.min(radius, MAX_RADIUS * 4);

        for (int r = 0; r <= radius; r++) {
            for (int[] c : ring(pcx, pcz, r)) {
                Map<Long, Set<BlockPos>> l = layers.get(layer);
                if (l == null) return Optional.empty();
                Set<BlockPos> cell = l.get(TargetIndex.cellKey(c[0], c[1]));
                if (cell == null || cell.isEmpty()) continue;
                for (BlockPos pos : new ArrayList<>(cell)) {
                    BlockState s = world.getBlockState(pos);
                    if (isClear(s)) { markDone(pos); continue; }
                    if (s.getHardness(world, pos) < 0 || lavaBlocks(world, pos)) { drop(pos); continue; }
                    // 3x3: statt des Blocks selbst die Mitte seines Rasterfeldes anklicken (nimmt ihn mit)
                    BlockPos t = grid3 ? gridTarget(world, pos) : pos;
                    double d = eye.squaredDistanceTo(Vec3d.ofCenter(t));
                    if (d < nearestD) { nearestD = d; nearest = t; }
                    if (d <= reachSq) {
                        double score = d + (t.equals(feet) ? 100 : 0);
                        if (score < bestScore) { bestScore = score; best = t; }
                    }
                }
            }
            if (r >= 1 && best != null) break;
        }
        if (best != null) return Optional.of(candidate(best, true));
        if (nearest != null) return Optional.of(candidate(nearest, false));
        // Alles weiter weg als die Ringsuche reicht (Baustelle weit entfernt): naechste Zelle
        // direkt nehmen - sonst stuende er mit "Räumt frei" still und liefe nie hin.
        Map<Long, Set<BlockPos>> l = layers.get(layer);
        if (l == null || l.isEmpty()) return Optional.empty();
        long bestKey = 0;
        long bestCellD = Long.MAX_VALUE;
        for (long key : l.keySet()) {
            long dx = (int) (key >> 32) - pcx, dz = (int) key - pcz;
            if (dx * dx + dz * dz < bestCellD) { bestCellD = dx * dx + dz * dz; bestKey = key; }
        }
        for (BlockPos pos : l.get(bestKey)) {
            double d = eye.squaredDistanceTo(Vec3d.ofCenter(pos));
            if (d < nearestD) { nearestD = d; nearest = pos; }
        }
        return nearest == null ? Optional.empty() : Optional.of(candidate(nearest, false));
    }

    /**
     * Welcher Block fuer {@code pos} angeklickt wird: die Mitte seines 3x3-Feldes, solange die noch
     * steht (und abgebaut werden soll) - sonst {@code pos} selbst (Hoehle in der Mitte, Rand).
     */
    private BlockPos gridTarget(World world, BlockPos pos) {
        BlockPos c = gridCenter(pos);
        if (c.equals(pos) || !active(c)) return pos;
        return c;
    }

    /** Offen und nicht zurueckgestellt/geschuetzt? */
    private boolean active(BlockPos p) {
        Map<Long, Set<BlockPos>> layer = layers.get(p.getY());
        if (layer == null) return false;
        Set<BlockPos> cell = layer.get(cellKey(p));
        return cell != null && cell.contains(p);
    }

    private static BuildPlanner.Candidate candidate(BlockPos pos, boolean reachable) {
        return new BuildPlanner.Candidate(new TargetBlock(pos, Blocks.AIR.getDefaultState()), reachable);
    }

    // ------------------------------------------------------------------ Lava/Wasser zubauen

    /** Fluessigkeits-Zellen, die sich nicht zubauen liessen (kein Block, kein Klick) - nicht nochmal. */
    private final Set<BlockPos> sealFailed = new HashSet<>();
    private final Map<BlockPos, Integer> sealTries = new HashMap<>();
    private static final int MAX_SEAL_TRIES = 3;

    /** Neben Lava nur dann stehen lassen, wenn das Zubauen aus ist oder dort schon scheiterte. */
    private boolean lavaBlocks(World world, BlockPos pos) {
        if (!nearLava(world, pos)) return false;
        if (!coconut.builder.config.BuilderConfig.get().sealFluids) return true;
        for (Direction d : Direction.values()) {
            BlockPos n = pos.offset(d);
            if (world.getFluidState(n).isIn(FluidTags.LAVA) && (sealFailed.contains(n) || !sealable(world, n))) return true;
        }
        return false;
    }

    /** Laesst sich die Fluessigkeit bei {@code n} durch einen Block ersetzen (Quelle oder fliessend, kein durchnaesster Block)? */
    private static boolean sealable(World world, BlockPos n) {
        return world.getBlockState(n).getBlock() instanceof FluidBlock;
    }

    /**
     * Bloecke, die das Anschlagen von {@code t} wegnimmt: mit der 3x3-Spitzhacke die Flaeche um die Mitte
     * (sofern im Bereich und nicht schon leer), sonst nur {@code t}.
     */
    private List<BlockPos> breakSet(World world, BlockPos t) {
        List<BlockPos> out = new ArrayList<>();
        out.add(t);
        Direction.Axis axis = grid3 ? intent.get(t) : null;
        if (axis == null) return out;
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                if (a == 0 && b == 0) continue;
                BlockPos p = switch (axis) {
                    case Y -> t.add(a, 0, b);
                    case X -> t.add(0, a, b);
                    case Z -> t.add(a, b, 0);
                };
                if (contains(p) && !isClear(world.getBlockState(p))) out.add(p);
            }
        }
        return out;
    }

    /**
     * Lava/Wasser, das in das Loch von {@code t} liefe (seitlich oder von oben; Lava auch darunter):
     * die erste noch nicht aufgegebene Zelle, sonst null.
     */
    public BlockPos leakToSeal(World world, BlockPos t) {
        List<BlockPos> set = breakSet(world, t);
        for (BlockPos b : set) {
            for (Direction d : Direction.values()) {
                BlockPos n = b.offset(d);
                if (set.contains(n) || sealFailed.contains(n)) continue;
                FluidState f = world.getFluidState(n);
                if (f.isEmpty() || !sealable(world, n)) continue;
                // Unten liegendes Wasser laeuft nicht hoch; Lava darunter aber auch zu (sonst stuende er bald darin)
                if (d == Direction.DOWN && !f.isIn(FluidTags.LAVA)) continue;
                return n;
            }
        }
        return null;
    }

    /** Ein Zubau-Versuch fuer {@code n}; nach zu vielen gilt die Zelle als nicht zubaubar. */
    public void sealAttempt(BlockPos n) {
        if (sealTries.merge(n, 1, Integer::sum) > MAX_SEAL_TRIES) sealFailed.add(n);
    }

    public void sealFailed(BlockPos n) {
        sealFailed.add(n);
    }

    /** Abbau neben Lava wuerde sie freilegen - solche Stellen bleiben stehen. */
    static boolean nearLava(World world, BlockPos pos) {
        for (Direction d : Direction.values()) {
            FluidState f = world.getFluidState(pos.offset(d));
            if (f.isIn(FluidTags.LAVA)) return true;
        }
        return false;
    }

    private static List<int[]> ring(int pcx, int pcz, int r) {
        List<int[]> out = new ArrayList<>();
        if (r == 0) { out.add(new int[] {pcx, pcz}); return out; }
        for (int x = pcx - r; x <= pcx + r; x++) {
            out.add(new int[] {x, pcz - r});
            out.add(new int[] {x, pcz + r});
        }
        for (int z = pcz - r + 1; z <= pcz + r - 1; z++) {
            out.add(new int[] {pcx - r, z});
            out.add(new int[] {pcx + r, z});
        }
        return out;
    }
}

package coconut.modules.macros;

import coconut.modules.macros.SimWorld.Kind;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Laesst {@link DebrisTunnel} im nachgebauten Nether laufen - mit dem, was der Farmer drumherum tut: Grund zum
 * Verlassen -> erst Drops aufheben (bis 5 s), dann /rtp (10 s Wartezeit, neue Stelle >= 64 weg, reset()); Farmer-Waechter
 * (90 s gleicher Block + gleiches Inventar -> reset()); Fortschritts-Waechter (3 min -> reset(), nochmal binnen 10 min -> /rtp).
 * Misst Ertrag, Hänger, Gruende und Rechenzeit.
 */
final class SimRun {
    static final class Scenario {
        final String name;
        final SimNether.Params params;
        int minutes = 60;
        int radius = 10;
        /** Startplatz; null = wie nach /rtp. */
        BlockPos start;
        Consumer<SimWorld> shape = w -> {};
        Consumer<SimEnv> rules = e -> {};

        Scenario(String name, SimNether.Params params) {
            this.name = name;
            this.params = params;
        }
    }

    static final class Result {
        String name;
        int ticks, rtps, farmerResets, progressResets, workResets, workLeaves, unsticks;
        int debrisMined, debrisCollected, seenReal, missed, missedNearLava;
        /** Verpasstes Debris nach Grund (letzter Abbruch des Bots) und Lage. */
        final Map<String, Integer> missedWhy = new TreeMap<>();
        int blocksBroken, serverResets, lavaTicks, lavaEntries, hardFalls, placed, gravelFalls, lavaFlowed;
        double maxFall, maxTickMs, avgTickMs;
        int longestIdle, hangs60, hangs120, hangTicks;
        final Map<String, Integer> reasons = new TreeMap<>();
        final Map<String, Integer> events = new TreeMap<>();
        final List<String> notes = new ArrayList<>();
        final Map<String, Integer> slowTicks = new TreeMap<>();

        double perHour() {
            return debrisCollected * 72000.0 / Math.max(1, ticks);
        }

        @Override
        public String toString() {
            StringBuilder b = new StringBuilder();
            b.append(String.format(Locale.ROOT, "== %s: %.1f min, Debris %d abgebaut / %d aufgehoben (%.1f/h), echt gesehen %d, verpasst %d (davon neben Lava %d)%n",
                name, ticks / 1200.0, debrisMined, debrisCollected, perHour(), seenReal, missed, missedNearLava));
            b.append(String.format(Locale.ROOT, "   Haenger: laengste Pause %.0f s, >=60 s: %d, >=120 s: %d (zusammen %.0f s)%n",
                longestIdle / 20.0, hangs60, hangs120, hangTicks / 20.0));
            b.append(String.format(Locale.ROOT, "   rtp %d, Farmer-Reset %d, Fortschritts-Reset %d, Waechter Reset %d / Weg %d, unstick %d%n",
                rtps, farmerResets, progressResets, workResets, workLeaves, unsticks));
            b.append(String.format(Locale.ROOT, "   Bloecke %d, vom Server zurueck %d, gesetzt %d, Kies fiel %d, Lava %d Ticks / %d mal, harte Stuerze %d (max %.1f), Lava geflossen %d%n",
                blocksBroken, serverResets, placed, gravelFalls, lavaTicks, lavaEntries, hardFalls, maxFall, lavaFlowed));
            b.append(String.format(Locale.ROOT, "   Tick: max %.1f ms, Schnitt %.3f ms%n", maxTickMs, avgTickMs));
            if (!slowTicks.isEmpty()) b.append("   Ticks ueber 20 ms je Taetigkeit: ").append(slowTicks).append('\n');
            if (!missedWhy.isEmpty()) b.append("   Verpasst, warum: ").append(missedWhy).append('\n');
            b.append("   Gruende: ").append(reasons).append('\n');
            b.append("   Ereignisse: ").append(events).append('\n');
            for (String n : notes) b.append("   * ").append(n).append('\n');
            return b.toString();
        }
    }

    private static final int STUCK_TICKS = 1800, PROGRESS_TICKS = 3600, PROGRESS_RADIUS = 4, PICKUP_DELAY = 100, RTP_WAIT = 200;
    private static final long PROGRESS_REPEAT_TICKS = 12000;

    private final Scenario sc;
    private final SimWorld world;
    private final SimEnv env;
    private final DebrisTunnel tunnel;
    private final AncientFarmerTrace trace = new AncientFarmerTrace();
    private final Random random;
    private final Result result = new Result();
    private final ArrayDeque<String> lastInfo = new ArrayDeque<>();
    private final ArrayDeque<String> lastEvents = new ArrayDeque<>();
    private final Set<BlockPos> seenReal = new HashSet<>();
    private final Map<BlockPos, String> lastTry = new HashMap<>();
    private final Set<BlockPos> scanned = new HashSet<>();
    private final Map<BlockPos, String> lastFeet = new HashMap<>();
    /** -Dsim.finder: off, oder der feste Anteil, den ein Kasten braucht (1 = komplett fest wie bisher, 0.9 = fast fest). */
    private static final String FINDER_MODE = System.getProperty("sim.finder", "1");
    private static final boolean FINDER = !FINDER_MODE.equals("off");
    /** -Dsim.trace=true: beim ersten Stillstand ab 30 s zehn Sekunden Tick fuer Tick ausgeben. */
    private static final boolean TRACE = Boolean.getBoolean("sim.trace");
    private static final boolean MISSDUMP = Boolean.getBoolean("sim.missdump");
    /** -Dsim.traceAt=Tick: ab diesem Tick 120 Ticks lang alles ausgeben (nur mit sim.seeds=1 sinnvoll). */
    private static final int TRACE_AT = Integer.getInteger("sim.traceAt", 0);
    private int lavaSeen;
    private int traced;
    private final coconut.modules.render.SimSpotFinder finder = new coconut.modules.render.SimSpotFinder();
    private final coconut.modules.render.SimSpotFinder.View finderView = new coconut.modules.render.SimSpotFinder.View() {
        @Override public boolean open(int x, int y, int z) {
            SimWorld.Kind k = world.view(x, y, z);
            return k == SimWorld.Kind.AIR || k == SimWorld.Kind.LAVA;
        }
        @Override public boolean lava(int x, int y, int z) { return world.view(x, y, z) == SimWorld.Kind.LAVA; }
        @Override public boolean loaded(int cx, int cz) { return env.loadedChunk(cx, cz); }
    };

    SimRun(Scenario sc) {
        this.sc = sc;
        if (FINDER) coconut.modules.render.SimSpotFinder.solidShare(Double.parseDouble(FINDER_MODE));
        world = SimNether.generate(sc.params);
        sc.shape.accept(world);
        env = new SimEnv(world, sc.params.seed() + 7);
        sc.rules.accept(env);
        random = new Random(sc.params.seed() + 11);
        trace.tap(this::event);
        tunnel = new DebrisTunnel(env, trace, new DebrisTunnel.Host() {
            @Override public boolean selectTool(BlockPos target, boolean allowArea) { env.selectSlot(0); return true; }
            @Override public boolean areaEnabled() { return false; }
            // Finder wie im Spiel (Standard: Umweg 64, mindestens 1 Kasten); -Dsim.finder=off schaltet ihn ab
            @Override public int spotDetour() { return FINDER ? 64 : 0; }
            @Override public int minimumNearbySpots() { return FINDER ? 1 : 0; }
            @Override public boolean spotSurveyReady() { return !FINDER || finder.ready(); }
            @Override public List<Box> spots() { return FINDER ? finder.spots() : List.of(); }
            @Override public int buildSlot() { return env.buildBlocks ? 8 : -1; }
            @Override public void info(String msg) { remember(lastInfo, env.age + " " + msg, 12); }
        });
        result.name = sc.name;
    }

    SimWorld world() {
        return world;
    }

    SimEnv env() {
        return env;
    }

    private static void remember(ArrayDeque<String> q, String s, int max) {
        q.addLast(s);
        while (q.size() > max) q.removeFirst();
    }

    private void event(String name, Map<String, ?> fields) {
        if (name.equals("sample")) return;
        Object reason = fields.get("reason");
        if (name.equals("work_stall")) reason = fields.get("stage");
        // Lava: aus welchem Weg heraus (debris, frontier, up, ...) - fuer die Auswertung der Lava-Stuerze
        if (name.equals("lava_escape") && "started".equals(fields.get("state"))) reason = "von_" + fields.get("path_kind");
        String key = reason == null ? name : name + ":" + reason;
        if ((name.equals("target_dropped") || name.equals("block_target")) && fields.get("position") instanceof List<?> l && l.size() == 3) {
            BlockPos at = new BlockPos(((Number) l.get(0)).intValue(), ((Number) l.get(1)).intValue(), ((Number) l.get(2)).intValue());
            lastTry.put(at, name.equals("block_target") ? "angefangen" : String.valueOf(reason));
            lastFeet.put(at, env.blockPos().toShortString());
        }
        result.events.merge(key, 1, Integer::sum);
        remember(lastEvents, env.age + " " + key, 8);
    }

    Result run() {
        int tunnelY = sc.params.tunnelY();
        env.teleport(sc.start != null ? sc.start : SimNether.landing(world, random, tunnelY, 64));
        long total = 0, maxNs = 0;
        int ticks = sc.minutes * 1200;
        int pickupDelay = 0, rtpWait = 0;
        BlockPos watchPos = null, progressAnchor = null;
        int watchInv = -1, watchTicks = 0, progressInv = -1, progressTicks = 0;
        long progressResetAt = -PROGRESS_REPEAT_TICKS - 1;
        long lastWork = -1;
        int idleStart = 0;
        String idleNote = null;
        for (int t = 0; t < ticks; t++) {
            if (rtpWait > 0) {
                rtpWait--;
                env.physics();
                if (rtpWait == 0) arrive();
                idleStart = t;
                continue;
            }
            if (FINDER) finder.tick(finderView, env.box());
            long t0 = System.nanoTime();
            long startedAt = trace.beginTick();
            String reason = tunnel.tick(tunnelY, sc.radius);
            if (MISSDUMP && env.lavaEntries != lavaSeen && result.notes.size() < 40) {
                lavaSeen = env.lavaEntries;
                result.notes.add(String.format(Locale.ROOT, "Lava #%d t=%d feet=%s y=%.2f %s", lavaSeen, env.age(),
                    env.blockPos().toShortString(), env.pos().y, tunnel.debugState()));
            }
            if (reason != null) {
                String cause = reason.replaceAll("[0-9]+", "#");
                boolean lava = reason.startsWith("Lava");
                if (!lava && tunnel.looseDebris() && ++pickupDelay < PICKUP_DELAY) tunnel.collectOnly();
                else {
                    pickupDelay = 0;
                    result.reasons.merge(cause, 1, Integer::sum);
                    rtpWait = rtp();
                }
            } else pickupDelay = 0;
            trace.finishTick(startedAt, "FARM", Map::of);
            long ns = System.nanoTime() - t0;
            total += ns;
            if (ns > maxNs) maxNs = ns;
            if (ns > 20_000_000L) result.slowTicks.merge(trace.activityOr("FARM"), 1, Integer::sum);
            // Farmer-Waechter: gleicher Block, gleiches Inventar
            BlockPos pos = env.blockPos();
            int inv = env.blocksBroken + env.debrisCollected * 1000;
            if (!pos.equals(watchPos) || inv != watchInv) {
                watchPos = pos;
                watchInv = inv;
                watchTicks = 0;
            } else if (++watchTicks >= STUCK_TICKS) {
                watchTicks = 0;
                result.farmerResets++;
                tunnel.reset();
            }
            boolean moved = progressAnchor == null || Math.abs(pos.getX() - progressAnchor.getX()) > PROGRESS_RADIUS
                || Math.abs(pos.getZ() - progressAnchor.getZ()) > PROGRESS_RADIUS || Math.abs(pos.getY() - progressAnchor.getY()) > PROGRESS_RADIUS;
            if (moved || inv != progressInv) {
                progressAnchor = pos;
                progressInv = inv;
                progressTicks = 0;
            } else if (++progressTicks >= PROGRESS_TICKS) {
                progressTicks = 0;
                result.progressResets++;
                boolean again = t - progressResetAt < PROGRESS_REPEAT_TICKS;
                progressResetAt = t;
                tunnel.reset();
                if (again) {
                    result.reasons.merge("Fortschritts-Waechter", 1, Integer::sum);
                    rtpWait = rtp();
                }
            }
            env.physics();
            if (t % 20 == 0) lookAround();
            if (TRACE_AT > 0 && t >= TRACE_AT && t < TRACE_AT + 120) {
                BlockPos f = env.blockPos();
                if ((t - TRACE_AT) % 20 == 0) {
                    StringBuilder m = new StringBuilder("     Umgebung " + f.toShortString() + " (x -2..2 je Zeile, z -2..2, y +2..-1):");
                    for (int oy = 2; oy >= -1; oy--) {
                        m.append("\n       y").append(oy).append(' ');
                        for (int oz = -2; oz <= 2; oz++) {
                            for (int ox = -2; ox <= 2; ox++) m.append(world.truth(f.add(ox, oy, oz)).name().charAt(0));
                            m.append(' ');
                        }
                    }
                    System.out.println(m);
                }
                System.out.printf(Locale.ROOT, "%d pos=%.2f,%.2f,%.2f g=%s keys=%s under=%s,%s,%s | %s | %s%n", t, env.pos().x, env.pos().y,
                    env.pos().z, env.onGround, env.debugKeys(), world.truth(f.down()), world.truth(f.down(2)), world.truth(f.down(3)),
                    tunnel.debugState() + " work=" + trace.activityOr("-"), String.join(" / ", lastEvents));
            }
            // Arbeit = neues Gestein gesehen oder Debris; Pausen messen
            long work = tunnel.revealedRock() + env.debrisMined * 100L + env.debrisCollected * 100L;
            if (work != lastWork || env.inLava) {
                closeIdle(t - idleStart, idleNote);
                lastWork = work;
                idleStart = t;
                idleNote = null;
            } else if (TRACE && traced < 200 && t - idleStart >= 600) {
                if (traced++ == 0) System.out.println("---- Mitschnitt " + result.name + " ab Tick " + t);
                System.out.printf(Locale.ROOT, "%d pos=%.2f,%.2f,%.2f g=%s yaw=%.0f pitch=%.0f keys=%s | %s%n", t, env.pos().x, env.pos().y,
                    env.pos().z, env.onGround, env.yaw, env.pitch, env.debugKeys(), tunnel.debugState());
                if (traced == 200) System.out.println("     Ereignisse: " + String.join(" / ", lastEvents) + " | Info: " + String.join(" / ", lastInfo));
            } else if (t - idleStart == 1200) {
                idleNote = String.format(Locale.ROOT, "Pause ab %.1f min bei %s (Boden %s, steht auf %s), Tunnel %d | Info: %s | Ereignisse: %s",
                    idleStart / 1200.0, env.blockPos().toShortString(), env.onGround, env.blockId(env.blockPos().down()), tunnelY,
                    String.join(" / ", lastInfo), String.join(" / ", lastEvents));
            }
        }
        closeIdle(ticks - idleStart, idleNote);
        result.ticks = ticks;
        result.maxTickMs = maxNs / 1e6;
        result.avgTickMs = total / 1e6 / ticks;
        finish();
        return result;
    }

    private void closeIdle(int length, String note) {
        if (length > result.longestIdle) result.longestIdle = length;
        if (length >= 1200) {
            result.hangs60++;
            result.hangTicks += length;
            if (length >= 2400) result.hangs120++;
            if (note != null && result.notes.size() < 12) result.notes.add(String.format(Locale.ROOT, "%.0f s: %s", length / 20.0, note));
        }
    }

    private int rtp() {
        result.rtps++;
        return RTP_WAIT;
    }

    private void arrive() {
        BlockPos old = env.blockPos(), to = null;
        for (int i = 0; i < 40 && to == null; i++) {
            BlockPos c = SimNether.landing(world, random, sc.params.tunnelY(), 48);
            if (c.getSquaredDistance(old) >= 64 * 64) to = c;
        }
        env.teleport(to != null ? to : SimNether.landing(world, random, sc.params.tunnelY(), 48));
        finder.clear();
        tunnel.reset();
    }

    /** Echtes Debris, das der Client in Erzreichweite schon echt sieht (nicht gefaelscht). */
    private void lookAround() {
        BlockPos feet = env.blockPos();
        int r = Math.min(sc.radius, DebrisTunnel.MAX_ORE_RADIUS);
        for (BlockPos p : BlockPos.iterate(feet.add(-r, -r, -r), feet.add(r, r, r))) {
            if (world.truth(p) == Kind.DEBRIS && world.revealed(p) && DebrisTunnel.inOreRange(feet, p, r)) seenReal.add(p.toImmutable());
        }
        scanned.addAll(tunnel.scannedDebris());
    }

    private void finish() {
        result.debrisMined = env.debrisMined;
        result.debrisCollected = env.debrisCollected;
        result.blocksBroken = env.blocksBroken;
        result.serverResets = env.serverResets;
        result.lavaTicks = env.lavaTicks;
        result.lavaEntries = env.lavaEntries;
        result.hardFalls = env.hardFalls;
        result.maxFall = env.maxFall;
        result.placed = env.placed;
        result.gravelFalls = env.gravelFalls;
        result.lavaFlowed = world.lavaFlowed;
        result.workResets = result.events.getOrDefault("work_stall:1", 0);
        result.workLeaves = result.events.getOrDefault("work_stall:2", 0);
        result.unsticks = result.events.entrySet().stream().filter(e -> e.getKey().startsWith("unstick")).mapToInt(Map.Entry::getValue).sum();
        result.seenReal = seenReal.size();
        if (Boolean.getBoolean("sim.missdump")) result.notes.addAll(env.lostDrops());
        for (BlockPos p : seenReal) {
            if (world.truth(p) != Kind.DEBRIS) continue; // abgebaut
            result.missed++;
            boolean lava = false;
            for (BlockPos n : BlockPos.iterate(p.add(-1, -1, -1), p.add(1, 1, 1))) lava |= world.truth(n) == Kind.LAVA;
            if (lava) result.missedNearLava++;
            boolean gravel = world.truth(p.up()) == Kind.GRAVEL;
            int dy = p.getY() - sc.params.tunnelY();
            String why = lastTry.getOrDefault(p, scanned.contains(p) ? "gescannt_nie_versucht" : "nie_gescannt") + (lava ? "+lava" : "") + (gravel ? "+kies" : "")
                + (dy != 0 ? (dy > 0 ? "+hoeher" : "+tiefer") : "");
            result.missedWhy.merge(why, 1, Integer::sum);
            if (Boolean.getBoolean("sim.missdump")) {
                StringBuilder n = new StringBuilder();
                for (int oy = 2; oy >= -2; oy--) {
                    n.append(" y").append(oy).append(':');
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) n.append(world.truth(p.add(dx, oy, dz)).name().charAt(0));
                        n.append('/');
                    }
                }
                result.notes.add("verpasst " + p.toShortString() + " " + why + " lastFeet=" + lastFeet.get(p) + n);
            }
        }
    }
}

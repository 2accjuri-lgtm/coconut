package coconut.modules.macros;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * Farmer, Sorte Debris: graebt im Nether einen 1x2-Tunnel auf fester Hoehe und baut jedes Ancient Debris ab,
 * das dabei sichtbar wird.
 *
 * <p>Anti-ESP: der Server schickt echte Bloecke nur bis einen Block hinter Luft (also bis 2 Schritte von Luft
 * entfernt) und nur im Umkreis von 2 Chunks. Debris tiefer im Gestein kann gefaelscht sein und zaehlt nicht. Jeder
 * Block, der im Tunnel wegkommt, deckt die Nachbarn auf - der Tunnel sieht so ein 5 breites, 6 hohes Band.
 * Verschwindet ein Debris auf dem Weg dorthin (war doch falsch), wird der Weg verworfen.
 *
 * <p>Lava: nie einen Block abbauen, an dem Fluessigkeit liegt, nie neben Lava stehen, nichts unter den eigenen
 * Fuessen. Kies ueber einem Block: nicht abbauen. Fehlt vorn der Boden (zersprengte Gegend, Hoehle), wird ein
 * Block hingesetzt - nie ueber Leere gelaufen.
 */
final class DebrisTunnel {
    /** Was der Tunnel vom Farmer braucht. */
    interface Host {
        /** Spitzhacke in die Hand - false = keine da (dann nicht abbauen). */
        boolean selectTool(BlockPos target, boolean allowArea);
        boolean areaEnabled();
        int spotDetour();
        int minimumNearbySpots();
        boolean spotSurveyReady();
        List<Box> spots();
        int buildSlot();
        void info(String msg);
    }

    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    static final int MAX_ORE_RADIUS = 10;
    private static final int SCAN_EVERY = 6;
    private static final long EXPOSURE_CONFIRM_NANOS = 500_000_000L;
    /** Wegsuche: hoechstens so viele Felder je Ziel, so viele Ziele je Tick; ein Block, der weg muss, kostet so viel mehr. */
    private static final int ROUTE_NODES = 12000;
    private static final int ROUTES_PER_TICK = 2;
    /** Wegsuche: so weit ueber/unter Start und Ziel hinaus. */
    private static final int ROUTE_DY = 6;
    /** Ab so vielen ms gilt eine Wegsuche als teuer (Diagnose "route_slow"). */
    private static final long SLOW_ROUTE_MS = 15;
    /** Ein Frontier-Ziel ohne Weg so lange (ms) nicht wieder suchen. */
    private static final long FRONTIER_FAIL_MS = 60_000;
    /**
     * Debris an Lava: so viele Ticks auf das Aufheben des Drops warten, bevor das Loch zugesetzt wird (Aufheben geht ab
     * 10 Ticks; Nether-Lava fliesst 10 Ticks nach dem Abbau ins Loch und weitere 10 Ticks spaeter zu ihm), und
     * hoechstens so lange zielen, dann zurueckweichen.
     */
    private static final int SEAL_WAIT = 12, SEAL_LIMIT = 30;
    /** Staende auf Abstand zum Debris: so weit zur Seite, so weit darunter, hoechstens so viele. */
    private static final int REACH_STAND_SIDE = 3, REACH_STAND_DOWN = 4, REACH_STANDS = 12;
    private static final double EYE_HEIGHT = 1.62;
    /** So tief darf er neben dem Weg abstuerzen koennen, ohne zu schleichen. */
    private static final int EDGE_DROP = 4;
    /** So lange (Ticks) ohne Bewegung auf einer Kante, bevor er auf die Mitte des tragenden Blocks zuruecktritt. */
    private static final int RECENTER_STILL = 40;
    /** Frontier-Wegsuchen je Tick und Knoten je Suche (Ziele liegen hoechstens 40 Felder weit). */
    private static final int FRONTIER_SEARCHES_PER_TICK = 1, FRONTIER_NODES = 6000;
    /** Kein Weg zu einem Debris/Drop: nicht aufgeben, nach so langer Zeit (ms) nochmal versuchen. */
    private static final long RETRY_MS = 15_000;
    /**
     * Springen: so tief immer (kein Schaden), mit Totem in der Nebenhand bis so tief. Frueher 40 - jeder tiefe Sturz
     * kostet ein Totem und landet oft in einer fremden Grube; 12 reicht fuer jeden Krater.
     */
    private static final int SAFE_DROP = 3;
    private static final int TOTEM_DROP = 12;
    private static final int DIG_COST = 2;
    /** Ein langsamer Block (siehe slowDig) zaehlt beim Wegeplanen wie so viele normale. */
    private static final int SLOW_DIG = 4;
    /** Haerter als das (Obsidian, Bedrock) wird nicht gegraben - Debris selbst schon. */
    private static final float MAX_HARDNESS = 10;
    /** Jeden Block hoechstens so oft versuchen (dazwischen 0,7 s Pause) - danach endgueltig meiden, auch Debris. */
    private static final int BLOCK_FAILS = 5;
    /**
     * Debris wird erst nach so vielen Fehlversuchen insgesamt aufgegeben (Nutzer: jedes Debris abbauen). Nach je
     * {@link #BLOCK_FAILS} schnellen Versuchen kommt es auf die Spaeter-Liste und wird von anderswo neu angegangen.
     */
    private static final int DEBRIS_FAILS = 20;
    /** So lange (Ticks) haelt wartendes Debris ein /rtp hoechstens auf. */
    private static final int PENDING_LIMIT = 1200;
    /**
     * Gemiedene Bloecke gelten so lange (ms), dann wird neu geprueft: der Server setzt manchmal nur zeitweise zurueck,
     * Lava kann weg sein. Nichts wird fuer immer gesperrt (2026-12: Sperrlisten wuchsen, bis nichts mehr ging).
     */
    private static final long AVOID_MS = 120_000;
    /** So oft hintereinander zurueck in den alten Tunnel statt in neues Gestein: festgefahren - /rtp. */
    private static final int MAX_TURNS = 12;
    /** So viele Bloecke hintereinander ueber Leere bruecken, dann lieber abbiegen. */
    private static final int MAX_BRIDGE = 8;
    private static final int BRIDGE_TIMEOUT = 100;
    private static final int WALK_STUCK = 40;
    /** So lange (Ticks) nicht vom Fleck und nichts abgebaut/gesetzt: festgefahren - andere Richtung (kein /rtp). */
    private static final int STILL_LIMIT = 120;
    private static final float AIM_TOLERANCE = 4;
    /** Zielpunkte auf einer Blockseite (Versatz von der Mitte) - nicht ganz an der Kante. */
    private static final double[] AIM_GRID = {-0.25, 0, 0.25};
    /** Tunnel: so viele Felder geradeaus auf einmal planen; im Laufen bis so viele Felder voraus graben. */
    private static final int TUNNEL_AHEAD = 4;
    /**
     * Streifen: die naechsten {@link #LOOK_STEPS} Schritte in eine Richtung muessen zusammen mindestens so viele noch
     * ungesehene Bloecke aufdecken (frisch geradeaus 72, nach dem Versetzen in Gegenrichtung 64, neben einem alten Gang
     * mit 3 Abstand 56, mit 1 Abstand 24) - sonst wird um {@link #LANE_GAP} versetzt und in Gegenrichtung gegraben.
     */
    private static final int LOOK_STEPS = 4;
    private static final int MIN_LOOK_GAIN = 60;
    /** Ein einzelnes Feld lohnt ab so viel Neuem (Ziel beim Suchen nach neuem Gestein, Ende eines Geradeaus-Stuecks). */
    private static final int MIN_GAIN = 16;
    /** Streifen-Abstand: 5 = 4 Bloecke Gestein dazwischen (jeder Gang zeigt 2 Bloecke zu jeder Seite). */
    private static final int LANE_GAP = 5;
    /** Ein Streifen ist hoechstens so lang - dann versetzen und zurueck: so wird ein Bereich abgesucht, nicht nur ein Gang. */
    private static final int LANE_LENGTH = 20;
    /** Hier alles abgesucht: bis so weit nach neuem Gestein suchen und hingraben. */
    private static final int FRONTIER_RANGE = 40;
    /** Neues Gestein suchen nur dort, wo rundherum noch so viel ungesehen ist - sonst lieber weiter weg. */
    private static final double FRESH_SHARE = 0.7;
    private static final int DIG_AHEAD = 2;
    /** Debris-Drops so weit weg noch einsammeln. */
    private static final int ITEM_RANGE = 24;
    /** ... und so weit hoch/runter (heruntergefallene Drops, Krater). */
    private static final int ITEM_DY = 48;
    /** Debris-Drop gerade nicht erreichbar: schon nach so kurzer Zeit (ms) wieder versuchen - jedes Debris wird aufgehoben. */
    private static final long ITEM_RETRY_MS = 5_000;
    /** Block ging nach einem Versuch nicht kaputt: so lange Pause (0,7 s), dann nochmal - danach andere Richtung. */
    private static final int RETRY_PAUSE = 14;
    /**
     * Gerade gelandet: so viele Ticks am Boden warten, bevor ein Block angefangen wird. Im Landetick haelt der Server
     * den Spieler oft noch fuer "in der Luft" (5x langsamer) und setzt den schon abgebauten Block zurueck.
     */
    private static final int LAND_SETTLE = 3;
    /** Zu einem Debris hoechstens so oft einen Weg planen. */
    private static final int MAX_PLANS = 8;
    /** Ueber der Tunnelhoehe und so lange (Ticks) nicht tiefer gekommen, obwohl jeder Weg probiert wurde: /rtp. */
    private static final int DOWN_LIMIT = 900;
    /** Kein Weg nach unten gefunden: so lange (ms) nicht neu suchen (die Suche ist teuer). */
    private static final long DOWN_RETRY_MS = 3_000;
    /**
     * Gute Gegend (wird bevorzugt, ist aber keine Pflicht - der HugoSMP-Nether ist ueberall zersprengt): so viele
     * Bloecke zu jeder Seite des Tunnels ohne Hoehle (Luft) und ohne Lava. Was im Gestein steckt, zaehlt nicht - das
     * zeigt der Anti-Xray falsch (Magma, Erze).
     */
    private static final int SIDE_CLEAR = 1;

    private final TunnelEnv env;
    private final Host host;

    private Direction lane;
    /** Block, der gerade abgebaut wird; einmal auf einen Block davor umgeschwenkt. */
    private BlockPos target;
    private int targetTicks, blockedTicks;
    private boolean retargeted;
    /**
     * So viele Ticks hintereinander liegt das Fadenkreuz schon auf dem Ziel. Abgebaut wird erst ab dem zweiten: dann
     * hat der Server den Blick schon (er kommt mit dem Bewegungspaket des Ticks) - sonst sieht der Anti-Cheat einen
     * Abbau mit dem alten Blick und setzt den Block zurueck.
     */
    private int aimTicks;
    /** Abbau im Laufen: W bleibt gedrueckt, solange das naechste Feld schon frei ist. */
    private boolean walking;
    /** Weg (Fusshoehe); wofuer: ein Debris oder ein Drop (beides null = Tunnelschritt). */
    private final ArrayDeque<BlockPos> path = new ArrayDeque<>();
    private BlockPos pathFor;
    private TunnelEnv.Drop pathItem;
    /** Brueckenblock, der gerade gesetzt wird, und in welche Richtung; so viele hintereinander. */
    private BlockPos bridge;
    private Direction bridgeDir;
    private int bridgeTicks, bridged;
    /** Gemiedene Bloecke, je bis zu diesem Zeitpunkt ({@link TunnelEnv#millis}). */
    private final Map<BlockPos, Long> avoid = new HashMap<>();
    /**
     * Felder, deren Schritt das Weg-Folgen schon zweimal verworfen hat (Planen und Ausfuehren sind sich uneinig): die
     * Planung meidet sie bis zum Zeitpunkt (2 min). Dazu je Feld: letzter Verwurf, Anzahl.
     */
    private final Map<BlockPos, Long> noStep = new HashMap<>();
    private final Map<BlockPos, long[]> stepDrops = new HashMap<>();
    /** Wie oft setzt der Server hier Abbauten zurueck (geschuetztes Gebiet)? */
    private final AncientResetWatch resetWatch = new AncientResetWatch();
    private final Set<BlockPos> mined = new HashSet<>();
    private final Set<BlockPos> walked = new HashSet<>();
    /** Bloecke, die er schon gesehen hat (hoechstens 2 Schritte von einem Platz, an dem er stand). */
    private final Set<Long> revealed = new HashSet<>();
    /** Versetzen zum naechsten Streifen: Richtung, noch so viele Schritte, danach diese Richtung. */
    private Direction shiftDir, afterShift;
    /** Bereich: hierhin wird immer versetzt (Schlangenlinie), Anfang des laufenden Streifens. */
    private Direction sweepSide;
    private BlockPos laneStart;
    private Direction laneStartDir;
    /** Schon angesteuerte Stellen mit neuem Gestein - dort nicht nochmal hin (sonst Hin und Her zwischen Restflaechen). */
    private final List<BlockPos> frontierTried = new ArrayList<>();
    /** Ziel des laufenden Wegs zu neuem Gestein - bricht der Weg ab, wird dasselbe Ziel wieder angesteuert. */
    private BlockPos frontier;
    private int shiftLeft;
    private final Map<BlockPos, Integer> fails = new HashMap<>();
    /** Debris bzw. Drops, zu denen gerade kein Weg ging: erst ab diesem Zeitpunkt wieder versuchen. */
    private final Map<BlockPos, Long> debrisLater = new HashMap<>();
    /** So lange haelt wartendes Debris das Weggehen schon auf. */
    private int pendingTicks;
    /** So oft schon einen Weg zu diesem Debris geplant - kommt er nie an, irgendwann lassen. */
    private final Map<BlockPos, Integer> plans = new HashMap<>();
    private final Map<Integer, Long> itemLater = new HashMap<>();
    private List<BlockPos> seen = List.of();
    private int turns, scanAge = SCAN_EVERY, walkStuck;
    private Vec3d lastPos;
    /** Fortschritts-Waechter: letzter Standblock und wie lange schon dort ohne abgebauten/gesetzten Block. */
    private BlockPos stillAt;
    private int stillTicks;
    /** Pause nach einem Fehlversuch; senkrechter Schacht: dieser Block unter den Fuessen darf weg. */
    private int pause;
    /** Wie viele Ticks am Stueck er schon auf dem Boden steht (fuer {@link #LAND_SETTLE}). */
    private int groundTicks;
    /** Lava: letzter sicherer Stand (dorthin zurueck) und das Ziel beim Rausschwimmen. */
    private BlockPos lastSafe, escapeTo;
    private int lavaTicks;
    /** Gerade Debris abgebaut: bis dahin (ms) erst den Drop einsammeln, bevor es weitergeht. */
    private long collectUntil;
    private boolean targetDebris;
    /** Runter auf Tunnelhoehe: tiefster erreichter Platz, wie lange schon nicht tiefer, wo zuletzt ein Weg gesucht wurde. */
    private int bestY = Integer.MAX_VALUE, downTicks;
    private long downNext, upNext;
    private BlockPos shaftDig;
    /** Zielpunkt fuer den Block, der gerade abgebaut wird. */
    private BlockPos aimFor;
    private Vec3d aimAt;
    private int aimAge;

    private final AncientFarmerTrace diagnostics;
    private final AncientSpotSurvey spotSurvey = new AncientSpotSurvey();
    private final Set<Box> enteredSpots = new HashSet<>();
    private final Map<Box, Long> spotRetryAfter = new HashMap<>();
    private Box workingSpot;
    private Box approachSpot;
    private int nextTerrainSurvey;
    private BlockPos lastDebrisBreak;
    private Direction.Axis attemptedAreaAxis;
    private long waitForAreaUntil;
    private BlockPos exposureTarget;
    private String targetBlockId = "unknown";
    private Map<BlockPos, LongOpenHashSet> targetExposure = Map.of();
    private final BlockPos.Mutable exposurePos = new BlockPos.Mutable();
    private final BlockPos.Mutable openingPos = new BlockPos.Mutable();
    private final LongOpenHashSet countedExposure = new LongOpenHashSet();
    private enum MiningWork { MAIN, SIDE, ACCESS, SPOT_ACCESS, HEIGHT, ORE }
    private record PendingExposure(Map<BlockPos, LongOpenHashSet> openings, Box spot,
                                   MiningWork work, long confirmAfter) {}
    private final ArrayDeque<PendingExposure> pendingExposure = new ArrayDeque<>();
    private final Map<MiningWork, Long> coverageByWork = new EnumMap<>(MiningWork.class);
    private long rockRevealed;
    private long rockRevealedInSpot;
    /** Woher der laufende Weg kommt (Diagnose: welcher Planer plant Wege, die gleich wieder verworfen werden). */
    private String pathKind = "";
    /** Wofuer die naechste Wegsuche ist (nur Diagnose). */
    private String routeTag = "";
    private final Map<BlockPos, Long> frontierFail = new HashMap<>();
    /** Debris an Lava: nach dem Abbau dieses Feld zusetzen (null = nichts zu tun). */
    private BlockPos sealCell;
    private int sealTicks;
    /** Auf das Aufheben des Drops warten (das Loch selbst wird zugesetzt, Lava fliesst hinein). */
    private boolean sealWait;
    /** steer() schleicht gerade wegen einer Kante. */
    private boolean edgeSneak;
    private int frontierSearches;
    /** Abgebautes Debris (Arbeit fuer den Waechter); wird bei reset() nicht geloescht. */
    private long debrisBroken;
    /** Arbeits-Waechter: ueberlebt reset() (der alte 90-s-Waechter setzt sonst jedes Mal die Frist zurueck). */
    private final AncientWorkWatch workWatch = new AncientWorkWatch();
    /** Finder-Umfrage wartet gerade (zaehlt nicht als Stillstand). */
    private boolean surveyWaiting;
    /** Diagnose-Drossel je Ereignis+Grund: {letzter Tick, unterdrueckte Wiederholungen}. */
    private final Map<String, int[]> throttle = new HashMap<>();
    private int oreScans;
    /** Tunnelhoehe aus dem letzten tick() (fuer die Diagnose). */
    private int tunnelYSeen = Integer.MIN_VALUE;

    DebrisTunnel(TunnelEnv env, AncientFarmerTrace diagnostics, Host host) {
        this.env = env;
        this.diagnostics = diagnostics;
        this.host = host;
    }

    void reset() {
        lane = null;
        target = null;
        path.clear();
        pathFor = null;
        pathItem = null;
        bridge = null;
        bridged = 0;
        avoid.clear();
        mined.clear();
        walked.clear();
        revealed.clear();
        frontierTried.clear();
        frontierFail.clear();
        sealCell = null;
        frontier = null;
        shiftLeft = 0;
        sweepSide = null;
        laneStart = null;
        fails.clear();
        debrisLater.clear();
        plans.clear();
        itemLater.clear();
        seen = List.of();
        resetWatch.clear();
        noStep.clear();
        stepDrops.clear();
        turns = 0;
        scanAge = SCAN_EVERY;
        walkStuck = 0;
        lastPos = null;
        stillAt = null;
        stillTicks = 0;
        pause = 0;
        shaftDig = null;
        bestY = Integer.MAX_VALUE;
        downTicks = 0;
        downNext = 0;
        upNext = 0;
        lavaTicks = 0;
        lastSafe = null;
        escapeTo = null;
        collectUntil = 0;
        lastDebrisBreak = null;
        workingSpot = null;
        approachSpot = null;
        spotSurvey.reset();
        enteredSpots.clear();
        spotRetryAfter.clear();
        nextTerrainSurvey = 0;
        waitForAreaUntil = 0;
        clearExposureSnapshot();
        pendingExposure.clear();
        countedExposure.clear();
        coverageByWork.clear();
        rockRevealed = 0;
        rockRevealedInSpot = 0;
    }

    /** Liegt noch Debris auf dem Boden, das er aufheben koennte? */
    boolean looseDebris() {
        if (!env.ready()) return false;
        BlockPos feet = env.blockPos();
        for (TunnelEnv.Drop e : env.debrisDrops(new Box(feet).expand(ITEM_RANGE, ITEM_DY, ITEM_RANGE))) {
            if (!later(itemLater, e.id()) && !e.inFluid()) return true;
        }
        return false;
    }

    /** Nur einsammeln (vor einem /rtp): zum naechsten Debris-Drop laufen bzw. graben. */
    void collectOnly() {
        countGround();
        BlockPos feet = standPos();
        if (lavaEscape(feet)) return;
        if (target != null) {
            mineTick(feet);
            return;
        }
        if (!path.isEmpty() && pathItem != null && env.dropAlive(pathItem.id())) {
            followPath(feet);
            return;
        }
        path.clear();
        releaseMovement();
        if (env.onGround()) planToItem(feet);
    }

    /**
     * Ein Tick im Nether.
     * @param tunnelY Fusshoehe des Tunnels
     * @param radius so weit wird nach Debris geschaut (hoechstens 2 Chunks)
     * @return Grund fuer ein /rtp, sonst null
     */
    String tick(int tunnelY, int radius) {
        frontierSearches = 0;
        countGround();
        BlockPos feet = standPos();
        tunnelYSeen = tunnelY;
        boolean exempt = lavaTicks > 0 || pendingTicks > 0 || surveyWaiting || env.nanos() < waitForAreaUntil;
        surveyWaiting = false;
        var verdict = workWatch.tick(rockRevealed + debrisBroken * AncientWorkWatch.DEBRIS_WORK, exempt,
            feet.getX(), feet.getY(), feet.getZ());
        if (verdict == AncientWorkWatch.Verdict.RESET) {
            workStall(feet, 1);
            return null;
        }
        if (verdict == AncientWorkWatch.Verdict.LEAVE) {
            workStall(feet, 2);
            return "Kommt hier seit 3 min nicht voran (kein neues Gestein, kein Debris)";
        }
        if (workingSpot != null && !AncientMiningPlan.containsStand(workingSpot, feet)) workingSpot = null;
        if (approachSpot != null && AncientMiningPlan.containsStand(approachSpot, feet)) {
            workingSpot = approachSpot;
            enteredSpots.add(workingSpot);
            approachSpot = null;
        } else if (path.isEmpty()) approachSpot = null;
        surveyTerrain(feet);
        if (lavaEscape(feet)) {
            diagnostics.work("lava_escape");
            return lavaTicks > 240 ? "Lava-Flucht ohne sicheren Fortschritt" : null;
        }
        settleExposure();
        if (sealCell != null && sealTick(feet)) {
            diagnostics.work("debris_seal");
            return null;
        }
        if (env.nanos() < waitForAreaUntil) {
            diagnostics.work("area_settle");
            releaseMovement();
            return null;
        }
        if (pathFor != null && !inOreRange(feet, pathFor, radius)) dropPath("debris_out_of_range");
        if (resetWatch.protectedArea(env.millis())) return "Der Server laesst hier nichts abbauen (geschuetzt?)";
        // Kommt nicht voran (plant und verwirft immer wieder dasselbe): diese Richtung lassen, andere nehmen
        if (env.onGround() && !feet.equals(stillAt)) {
            stillAt = feet;
            stillTicks = 0;
            reveal(feet);
        } else if (!feet.equals(stillAt) && !env.onGround() && env.fallDistance() > 2) {
            stillTicks = 0; // faellt gerade (Sprung in die Tiefe)
        } else if (++stillTicks > STILL_LIMIT) {
            unstick(feet);
            return null;
        }
        if (pause > 0) {
            pause--;
            stillTicks = 0;
            releaseMovement();
            return null;
        }
        // Kommt er ueberhaupt runter? Nur Zeit zaehlen, in der er nicht gerade Debris/Drops holt
        if (feet.getY() <= tunnelY) {
            bestY = Integer.MAX_VALUE;
            downTicks = 0;
        } else if (env.onGround() && feet.getY() < bestY) {
            bestY = feet.getY();
            downTicks = 0;
        } else if (pathFor == null && pathItem == null && (target == null || !isDebris(target)) && ++downTicks > DOWN_LIMIT) {
            downTicks = 0;
            return String.format("Komme nicht auf Hoehe %d runter (nirgends ein sicherer Weg)", tunnelY);
        }
        if (target != null) {
            mineTick(feet);
            return null;
        }
        if (bridge != null) {
            bridgeTick(feet);
            return null;
        }
        // Unterwegs im Tunnel weiter nach Debris schauen - nur wenn es wirklich einen Weg dorthin gibt, umschwenken
        // (sonst bricht unerreichbares Debris, z. B. hinter Lava, den Tunnel immer wieder ab)
        if (!path.isEmpty() && pathFor == null && pathItem == null && ++scanAge >= SCAN_EVERY) {
            scanAge = 0;
            // Debris-Drops gehen immer vor
            if (env.onGround() && planToItem(feet)) return null;
            seen = scanDebris(feet, Math.min(radius, MAX_ORE_RADIUS));
            if (!seen.isEmpty() && env.onGround() && target == null && bridge == null && planToDebris(feet, radius)) return null;
        }
        if (!path.isEmpty()) {
            if (pathFor != null && !isDebris(pathFor) || pathItem != null && !env.dropAlive(pathItem.id())) {
                pathDropped(pathFor != null ? "debris_gone" : "item_gone", pathFor != null ? pathFor : path.peekFirst());
                path.clear(); // Debris war falsch (Anti-ESP) oder schon weg, Drop aufgehoben
            } else {
                followPath(feet);
                return null;
            }
        }
        releaseMovement();
        if (!env.onGround()) return null;
        pathItem = null;
        // Am Debris angekommen: abbauen
        if (pathFor != null) {
            BlockPos d = pathFor;
            pathFor = null;
            if (isDebris(d) && inReach(d)) {
                startMining(d);
                return null;
            }
        }
        if (++scanAge >= SCAN_EVERY) {
            scanAge = 0;
            seen = scanDebris(feet, Math.min(radius, MAX_ORE_RADIUS));
        }
        if (planToItem(feet)) return null;
        // Drop des eben abgebauten Debris faellt noch / liegt gleich da: warten statt weggraben
        if (env.millis() < collectUntil && looseDebris()) return null;
        if (planToDebris(feet, radius)) return null;
        String leave = null;
        if (feet.getY() == tunnelY && host.spotDetour() > 0) {
            String surveyResult = chooseFinderSpot(feet, tunnelY);
            if (surveyResult != null) {
                if (surveyResult.isEmpty()) return null;
                leave = surveyResult;
            }
        }
        if (leave == null) {
            diagnostics.work("legacy_tunnel");
            leave = tunnelStep(feet, tunnelY);
        }
        // Nicht weg (/rtp), solange hier noch Debris auf einen neuen Versuch wartet - erst das holen
        if (leave == null || !debrisPending(feet, radius)) pendingTicks = 0;
        else if (++pendingTicks <= PENDING_LIMIT) {
            diagnostics.work("debris_pending");
            if (diagnostics.recording()) diagnostics.event("leave_blocked_by_debris", Map.of("reason", leave));
            releaseMovement();
            return null;
        }
        return leave;
    }

    /** Liegt in Reichweite noch Debris, das nur auf einen spaeteren Versuch wartet (nicht aufgegeben)? */
    private boolean debrisPending(BlockPos feet, int radius) {
        for (BlockPos d : seen) {
            if (inOreRange(feet, d, radius) && !avoiding(d) && isDebris(d)) return true;
        }
        return false;
    }

    private String chooseFinderSpot(BlockPos feet, int tunnelY) {
        List<Box> boxes = host.spots();
        int minimum = host.minimumNearbySpots();
        if (minimum > 0 && !spotSurvey.accepted()) {
            var decision = spotSurvey.assess(env.age(), host.spotSurveyReady(),
                AncientSpotSurvey.nearby(feet, boxes), minimum);
            if (decision == AncientSpotSurvey.Decision.RELOCATE) {
                diagnosticAt("finder_decision", feet, Map.of("decision", "relocate", "nearby", AncientSpotSurvey.nearby(feet, boxes),
                    "visible", boxes.size(), "minimum", minimum));
                return "Nur wenige Finder-Kästen in dieser Gegend";
            }
            if (decision == AncientSpotSurvey.Decision.WAIT) {
                stillTicks = 0;
                surveyWaiting = true;
                diagnostics.work("spot_survey");
                return "";
            }
        }
        if (workingSpot != null && AncientMiningPlan.containsStand(workingSpot, feet)) return null;
        workingSpot = null;
        long now = env.millis();
        int budget = host.spotDetour();
        var candidates = boxes.stream().filter(box -> !enteredSpots.contains(box))
            .filter(box -> spotRetryAfter.getOrDefault(box, 0L) <= now)
            .filter(box -> AncientMiningPlan.distanceScore(box, feet) <= AncientFinderApproach.travelLimit(budget) / 3.0)
            .sorted(Comparator.comparingDouble(box -> AncientMiningPlan.distanceScore(box, feet)))
            .limit(3).toList();
        for (Box box : candidates) {
            var plan = AncientFinderApproach.find(feet, tunnelY, box, budget,
                (from, to) -> {
                    int digs = edge(from, to, true);
                    return digs < 0 ? -1 : 1 + digs * DIG_COST;
                }, this::openAt, this::hiddenRock, cell -> !walked.contains(cell) || cell.equals(feet), cell -> 0);
            if (plan == null) {
                spotRetryAfter.put(box, now + 3000);
                continue;
            }
            if (!plan.steps().isEmpty()) {
                setPath(plan.steps(), "spot");
                approachSpot = box;
                spotRetryAfter.put(box, now + 3000);
                diagnosticAt("spot_access", plan.entrance(), Map.of("steps", plan.steps().size()));
                return "";
            }
            workingSpot = box;
            enteredSpots.add(box);
            break;
        }
        return null;
    }

    // ------------------------------------------------------------------ Lava

    /**
     * In Lava gefallen: alles liegen lassen, springen (in Lava steigt man so auf) und zum naechsten sicheren Stand am
     * Ufer - am liebsten dahin, wo er zuletzt sicher stand. Die Totems halten ihn so lange am Leben.
     * @return true, solange er rausschwimmt
     */
    private boolean lavaEscape(BlockPos feet) {
        boolean inLava = env.inLava();
        // Erst fertig, wenn er wieder fest auf sicherem Boden steht - an der Oberflaeche taucht er sonst kurz auf und
        // wieder ein (dann liesse er jedes Mal los)
        if (!inLava && (lavaTicks == 0 || env.onGround() && standable(feet))) {
            if (lavaTicks > 0) {
                diagnosticAt("lava_escape", feet, Map.of("state", "ended", "ticks", lavaTicks));
                escapeTo = null;
                releaseMovement();
                host.info("Aus der Lava raus.");
            }
            lavaTicks = 0;
            if (env.onGround() && standable(feet)) lastSafe = feet;
            return false;
        }
        if (lavaTicks++ == 0) {
            diagnosticAt("lava_escape", feet, Map.of("state", "started", "path_kind", pathKind, "had_target", target != null));
            host.info("In Lava gefallen - schwimme raus.");
            env.cancelBreaking();
            target = null;
            bridge = null;
            path.clear();
            pathFor = null;
            pathItem = null;
            escapeTo = null;
        }
        // Ziel alle paar Ticks neu waehlen (man treibt ab, der Rand ist erst im Schwimmen zu sehen)
        if (escapeTo == null || lavaTicks % 20 == 0 || !standable(escapeTo)) escapeTo = findEscape(feet);
        env.press(TunnelEnv.Key.SNEAK, false);
        env.press(TunnelEnv.Key.SPRINT, false);
        env.press(TunnelEnv.Key.JUMP, true);
        if (escapeTo == null) {
            env.press(TunnelEnv.Key.FORWARD, false);
            return true;
        }
        Vec3d goal = Vec3d.ofBottomCenter(escapeTo), pos = env.pos();
        env.look((float) Math.toDegrees(Math.atan2(-(goal.x - pos.x), goal.z - pos.z)), 0);
        steerTo(goal);
        return true;
    }

    /** So lange (Ticks) schwimmt er schon in Lava (0 = nicht drin). */
    int lavaTicks() {
        return lavaTicks;
    }

    /** Hier kann man sicher stehen: Fuss- und Kopffeld frei, fester Boden, keine Lava im Feld oder daneben. */
    private boolean standable(BlockPos c) {
        if (!open(c) || !open(c.up()) || !floorSolid(c)) return false;
        for (BlockPos p : new BlockPos[] {c, c.up()}) {
            for (Direction d : HORIZONTAL) if (env.lava(p.offset(d))) return false;
        }
        return true;
    }

    /** Naechster sichere Stand am Lavaufer (bis 8 Bloecke, bis 3 hoeher) - der letzte sichere zuerst, wenn nah. */
    private BlockPos findEscape(BlockPos feet) {
        if (lastSafe != null && lastSafe.getSquaredDistance(feet) <= 64 && standable(lastSafe)) return lastSafe;
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (int dx = -8; dx <= 8; dx++) for (int dz = -8; dz <= 8; dz++) for (int dy = -1; dy <= 3; dy++) {
            BlockPos c = feet.add(dx, dy, dz);
            double d = dx * dx + dz * dz + dy * dy * 2;
            if (d >= bestD || !standable(c)) continue;
            best = c;
            bestD = d;
        }
        return best;
    }

    // ------------------------------------------------------------------ Debris finden

    private boolean isDebris(BlockPos b) {
        return env.debris(b);
    }

    static boolean inOreRange(BlockPos feet, BlockPos ore, int radius) {
        int limit = Math.min(radius, MAX_ORE_RADIUS);
        return ore.getSquaredDistance(feet) <= limit * limit;
    }

    /** Sucht nur in geladenen Chunks, im räumlichen Radius um den Spieler. */
    private List<BlockPos> scanDebris(BlockPos feet, int r) {
        long startedAt = diagnostics.recording() ? System.nanoTime() : 0;
        int sections = 0;
        int candidateSections = 0;
        int outside = 0, covered = 0, blocked = 0, exposed = 0;
        List<BlockPos> out = new ArrayList<>();
        int minY = Math.max(env.bottomY(), feet.getY() - r);
        int maxY = Math.min(env.topY(), feet.getY() + r);
        BlockPos.Mutable m = new BlockPos.Mutable();
        int minX = feet.getX() - r, maxX = feet.getX() + r;
        int minZ = feet.getZ() - r, maxZ = feet.getZ() + r;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                if (!env.loadedChunk(cx, cz)) continue;
                for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
                    sections++;
                    if (!env.sectionHasDebris(cx, sy, cz)) continue;
                    candidateSections++;
                    for (int x = Math.max(minX, cx << 4); x <= Math.min(maxX, (cx << 4) + 15); x++) {
                        for (int z = Math.max(minZ, cz << 4); z <= Math.min(maxZ, (cz << 4) + 15); z++) {
                            for (int y = Math.max(minY, sy << 4); y <= Math.min(maxY, (sy << 4) + 15); y++) {
                                m.set(x, y, z);
                                if (!env.debris(m)) continue;
                                if (!inOreRange(feet, m, r)) outside++;
                                else if (avoiding(m)) blocked++;
                                else if (visibleWithOneBlockCover(m)) {
                                    exposed++;
                                    out.add(m.toImmutable());
                                } else if (rayCanHit(m)) out.add(m.toImmutable());
                                else covered++;
                            }
                        }
                    }
                }
            }
        }
        out.sort(Comparator.comparingDouble(b -> b.getSquaredDistance(feet)));
        if (startedAt != 0 && (!out.isEmpty() || ++oreScans % 10 == 0)) diagnostics.event("ore_scan", Map.ofEntries(
            Map.entry("duration_us", (System.nanoTime() - startedAt) / 1000), Map.entry("sections", sections),
            Map.entry("candidate_sections", candidateSections), Map.entry("ores", out.size()), Map.entry("radius", r),
            Map.entry("in_spot", workingSpot != null), Map.entry("outside_radius", outside), Map.entry("no_open_face", covered),
            Map.entry("avoided", blocked), Map.entry("visible_or_one_cover", exposed), Map.entry("direct_line_only", out.size() - exposed)));
        return out;
    }

    private void surveyTerrain(BlockPos feet) {
        if (!diagnostics.recording() || env.age() < nextTerrainSurvey) return;
        nextTerrainSurvey = env.age() + 25;
        long start = System.nanoTime();
        var sample = new LinkedHashMap<>(AncientTerrainSurvey.sample(feet, this::terrainCell, this::standable));
        sample.put("y", feet.getY());
        sample.put("in_spot", workingSpot != null);
        sample.put("duration_us", (System.nanoTime() - start) / 1000);
        diagnosticAt("terrain_scan", feet, sample);
    }

    private AncientTerrainSurvey.Cell terrainCell(BlockPos cell) {
        if (!env.loadedChunk(cell.getX() >> 4, cell.getZ() >> 4)) return AncientTerrainSurvey.Cell.UNLOADED;
        if (env.lava(cell)) return AncientTerrainSurvey.Cell.LAVA;
        if (env.fluid(cell)) return AncientTerrainSurvey.Cell.FLUID;
        if (!env.collides(cell)) return AncientTerrainSurvey.Cell.OPEN;
        return useful(cell) ? AncientTerrainSurvey.Cell.ROCK : AncientTerrainSurvey.Cell.SOLID;
    }

    private boolean rayCanHit(BlockPos ore) {
        double reach = env.reach() + 0.8;
        return env.eyePos().squaredDistanceTo(Vec3d.ofCenter(ore)) <= reach * reach
            && sees(aimPoint(ore), ore);
    }

    private boolean seeThrough(BlockPos p) {
        return !env.collides(p) || env.fluid(p);
    }

    /** Hier stehend ist Debris {@code d} abzubauen: daneben auf Fuss- oder Kopfhoehe, schraeg darunter, oder darueber. */
    private Set<BlockPos> stands(BlockPos d) {
        Set<BlockPos> out = new LinkedHashSet<>();
        for (Direction h : HORIZONTAL) {
            out.add(d.offset(h));
            out.add(d.offset(h).down());
            out.add(d.offset(h).up());
        }
        // Direkt darunter nur, wenn nichts nachkommt (Kies faellt, Lava fliesst durch das Loch auf den Kopf)
        if (!needsSeal(d) && !fallsOn(d)) out.add(d.down(2));
        // Auf Abstand nur ohne Lava daran: dort muss er direkt daneben stehen, den Drop sofort aufheben und zusetzen
        if (!needsSeal(d) && !env.fluid(d.down())) out.addAll(reachStands(d));
        out.removeIf(this::avoiding);
        // Lava daran: nur Staende, von denen aus er das Loch nach dem Abbau auch zusetzen kann
        BlockPos seal = sealCellFor(d);
        if (seal != null) out.removeIf(s -> !canSealFrom(new Vec3d(s.getX() + 0.5, s.getY() + EYE_HEIGHT, s.getZ() + 0.5), seal, d, s));
        return out;
    }

    /** Welches Feld nach dem Abbau von Debris {@code d} zugesetzt werden muss (null = keins). */
    private BlockPos sealCellFor(BlockPos d) {
        return needsSeal(d) ? d : env.fluid(d.down()) ? d.down() : null;
    }

    /**
     * Kann er von {@code eye} aus nach dem Abbau von {@code mined} einen Block ins Feld {@code cell} setzen? Dazu muss er
     * eine Seite eines festen Nachbarn von {@code cell} sehen - durch das dann offene {@code mined} hindurch.
     */
    private boolean canSealFrom(Vec3d eye, BlockPos cell, BlockPos mined) {
        return canSealFrom(eye, cell, mined, null);
    }

    /** Wie oben; {@code stand}: dieser Stand wird erst noch freigegraben (seine zwei Felder zaehlen als offen). */
    private boolean canSealFrom(Vec3d eye, BlockPos cell, BlockPos mined, BlockPos stand) {
        double reach = env.reach() - 0.2;
        for (Direction dir : Direction.values()) {
            BlockPos n = cell.offset(dir);
            if (n.equals(mined) || !solid(n) || env.fluid(n) || env.falling(n)) continue;
            Vec3d center = Vec3d.ofCenter(cell).add(dir.getOffsetX() * 0.5, dir.getOffsetY() * 0.5, dir.getOffsetZ() * 0.5);
            for (double u : new double[] {0, -0.3, 0.3}) {
                for (double v : new double[] {0, -0.3, 0.3}) {
                    Vec3d pt = facePoint(center, dir.getOpposite(), u, v);
                    if (eye.distanceTo(pt) > reach) continue;
                    Vec3d step = pt.subtract(eye).normalize().multiply(0.05), from = eye;
                    for (int i = 0; stand != null && i < 60; i++) {
                        BlockPos in = BlockPos.ofFloored(from);
                        if (!in.equals(stand) && !in.equals(stand.up())) break;
                        from = from.add(step);
                    }
                    BlockHitResult hit = env.raycast(from, pt.add(step));
                    if (hit.getType() != HitResult.Type.BLOCK) continue;
                    if (hit.getBlockPos().equals(mined) || hit.getBlockPos().equals(n) && hit.getSide() == dir.getOpposite()) return true;
                }
            }
        }
        return false;
    }

    /**
     * Staende auf Abstand: freie Felder mit festem Boden, von denen aus {@code d} in Reichweite und frei zu sehen ist.
     * Fuer Debris, das nach Sprengungen in der Luft haengt (kein Feld daneben hat Boden) - von unten oder schraeg
     * daneben abbauen statt hinbauen.
     */
    private List<BlockPos> reachStands(BlockPos d) {
        List<BlockPos> out = new ArrayList<>();
        double reach = env.reach() - 0.3;
        Vec3d center = Vec3d.ofCenter(d);
        BlockPos.Mutable c = new BlockPos.Mutable();
        for (int dy = -REACH_STAND_DOWN; dy <= 1; dy++) {
            for (int dx = -REACH_STAND_SIDE; dx <= REACH_STAND_SIDE; dx++) {
                for (int dz = -REACH_STAND_SIDE; dz <= REACH_STAND_SIDE; dz++) {
                    if (Math.abs(dx) + Math.abs(dz) <= 1 && dy >= -2) continue; // die nahen Staende kommen schon oben
                    c.set(d.getX() + dx, d.getY() + dy, d.getZ() + dz);
                    Vec3d eye = new Vec3d(c.getX() + 0.5, c.getY() + EYE_HEIGHT, c.getZ() + 0.5);
                    if (eye.distanceTo(center) > reach || !env.loadedChunk(c.getX() >> 4, c.getZ() >> 4)) continue;
                    if (!standable(c) || fallsOn(c) || !seesFrom(eye, d)) continue;
                    out.add(c.toImmutable());
                    if (out.size() >= REACH_STANDS) return out;
                }
            }
        }
        return out;
    }

    /** Von {@code eye} aus trifft ein Strahl die Mitte einer zugewandten Seite von {@code b}. */
    private boolean seesFrom(Vec3d eye, BlockPos b) {
        for (Direction side : Direction.values()) {
            Vec3d pt = Vec3d.ofCenter(b).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            if (eye.subtract(pt).dotProduct(Vec3d.of(side.getVector())) <= 0.1) continue;
            BlockHitResult hit = env.raycast(eye, pt.add(pt.subtract(eye).normalize().multiply(0.05)));
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(b)) return true;
        }
        return false;
    }

    private boolean planToDebris(BlockPos feet, int radius) {
        int routes = 0;
        for (BlockPos d : seen) {
            if (!inOreRange(feet, d, radius) || avoiding(d) || later(debrisLater, d) || !isDebris(d)) continue;
            // Wuerde an Lava/Wasser aufmachen und laesst sich danach nicht zusetzen: liegen lassen
            if (!debrisDiggable(d, null)) {
                // Lava daneben, Kies darueber: spaeter nochmal (vielleicht war es ein falscher Block) - nach 5x lassen
                boolean last = fails.merge(d, 1, Integer::sum) >= BLOCK_FAILS;
                targetDropped(d, "liquid_or_gravel_next_to_it", last);
                if (last) avoid(d);
                else debrisLater.put(d, env.millis() + RETRY_MS);
                continue;
            }
            Set<BlockPos> goals = stands(d);
            if (goals.contains(feet) && inReach(d)) {
                startMining(d);
                return true;
            }
            if (routes++ >= ROUTES_PER_TICK) return false; // Rest im naechsten Tick
            routeTag = "debris";
            List<BlockPos> r = route(feet, goals, d);
            if (r == null) {
                // gerade kein Weg - spaeter nochmal, aber nicht endlos
                boolean last = fails.merge(d, 1, Integer::sum) >= DEBRIS_FAILS;
                targetDropped(d, "no_route", last);
                if (last) avoid(d);
                else debrisLater.put(d, env.millis() + RETRY_MS);
                continue;
            }
            if (r.isEmpty()) {
                startMining(d);
                return true;
            }
            if (plans.merge(d, 1, Integer::sum) > MAX_PLANS) {
                host.info(String.format("Debris bei %d %d %d - komme nach %d Versuchen nicht hin, lasse es.", d.getX(), d.getY(), d.getZ(), MAX_PLANS));
                targetDropped(d, "too_many_plans", true);
                avoid(d);
                continue;
            }
            host.info(String.format("Debris bei %d %d %d - grabe hin (%d Schritte).", d.getX(), d.getY(), d.getZ(), r.size()));
            setPath(r, "debris");
            pathFor = d;
            return true;
        }
        return false;
    }

    /** Steht {@code key} auf der Spaeter-Liste (Zeit noch nicht um)? */
    private <K> boolean later(Map<K, Long> map, K key) {
        Long t = map.get(key);
        return t != null && env.millis() < t;
    }

    /** Debris-Drops, die nicht von selbst aufgehoben wurden (Nische, Grube, Kraterboden): hinlaufen bzw. hinspringen. */
    private boolean planToItem(BlockPos feet) {
        Box grab = env.box().expand(1, 0.5, 1);
        List<TunnelEnv.Drop> items = new ArrayList<>();
        for (TunnelEnv.Drop e : env.debrisDrops(new Box(feet).expand(ITEM_RANGE, ITEM_DY, ITEM_RANGE))) {
            // Auf Lava schwimmt Netherit-Zeug oben (brennt nicht): vom Ufer aus aufheben
            if ((e.onGround() || e.inFluid()) && !later(itemLater, e.id()) && !grab.intersects(e.box())) items.add(e);
        }
        if (items.isEmpty()) return false;
        Vec3d me = env.pos();
        items.sort(Comparator.comparingDouble(e -> e.pos().squaredDistanceTo(me)));
        for (TunnelEnv.Drop e : items) {
            BlockPos at = e.blockPos();
            Set<BlockPos> goals = new LinkedHashSet<>();
            if (!e.inFluid()) goals.add(at);
            for (Direction h : HORIZONTAL) {
                BlockPos n = at.offset(h);
                if (Math.hypot(n.getX() + 0.5 - e.pos().x, n.getZ() + 0.5 - e.pos().z) > 1.2) continue;
                if (!e.inFluid()) goals.add(n);
                // Ufer: gleich hoch wie die Lava oder einen hoeher (der Drop schwimmt oben im Lavablock)
                else for (BlockPos c : new BlockPos[] {n, n.up()}) if (!env.fluid(c) && !env.fluid(c.up()) && floorSolid(c)) goals.add(c);
            }
            if (goals.isEmpty()) {
                itemLater.put(e.id(), env.millis() + ITEM_RETRY_MS);
                continue;
            }
            routeTag = "item";
            List<BlockPos> r = route(feet, goals, at);
            if (r == null || r.isEmpty()) {
                itemLater.put(e.id(), env.millis() + ITEM_RETRY_MS);
                continue;
            }
            setPath(r, "item");
            pathItem = e;
            return true;
        }
        return false;
    }

    /** Festgefahren: alles an dieser Stelle verwerfen, die Richtung voraus als erledigt merken und abbiegen. */
    private void unstick(BlockPos feet) {
        diagnosticAt("unstick", feet, Map.of("path_kind", pathKind, "path_steps", path.size(), "had_target", target != null,
            "lane", lane == null ? "" : lane.asString(), "walked", walked.size(), "avoid", avoid.size(), "turns", turns,
            "below_tunnel", tunnelYSeen != Integer.MIN_VALUE && feet.getY() < tunnelYSeen));
        stillTicks = 0;
        env.cancelBreaking();
        if (pathFor != null) debrisLater.put(pathFor, env.millis() + RETRY_MS);
        if (pathItem != null) itemLater.put(pathItem.id(), env.millis() + RETRY_MS);
        BlockPos next = path.peekFirst();
        if (next != null) walked.add(next);
        if (target != null) {
            // Debris spaeter nochmal - aber hoechstens BLOCK_FAILS Versuche insgesamt; anderen Block meiden
            if (isDebris(target) && fails.merge(target, 1, Integer::sum) < DEBRIS_FAILS) {
                targetDropped(target, "stuck_while_mining", false);
                debrisLater.put(target, env.millis() + RETRY_MS);
            } else {
                if (isDebris(target)) targetDropped(target, "stuck_while_mining", true);
                avoid(target);
            }
        }
        target = null;
        bridge = null;
        path.clear();
        pathFor = null;
        pathItem = null;
        if (lane != null) {
            walked.add(feet.offset(lane));
            lane = lane.rotateYClockwise();
        }
        releaseMovement();
        host.info("Komme hier nicht weiter - nehme eine andere Richtung.");
    }

    // ------------------------------------------------------------------ Tunnel

    /** Ein Block ist weg: alles hoechstens 2 Schritte darum zeigt der Server jetzt echt. */
    private void revealAround(BlockPos b) {
        for (int dx = -2; dx <= 2; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) {
            if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) <= 2) revealed.add(BlockPos.asLong(b.getX() + dx, b.getY() + dy, b.getZ() + dz));
        }
    }

    /** Von hier aus gesehen: alles hoechstens 2 Schritte um Fuss- und Kopfhoehe. */
    private void reveal(BlockPos feet) {
        for (BlockPos c : new BlockPos[] {feet, feet.up()}) {
            for (int dx = -2; dx <= 2; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) {
                if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) <= 2) revealed.add(BlockPos.asLong(c.getX() + dx, c.getY() + dy, c.getZ() + dz));
            }
        }
    }

    /** So viele noch ungesehene feste Bloecke deckt ein Platz hier auf. */
    private int gain(BlockPos feet) {
        return gain(feet, new HashSet<>());
    }

    /** So viel Neues zeigen die naechsten {@link #LOOK_STEPS} Schritte geradeaus in Richtung {@code d}. */
    private int lookGain(BlockPos feet, Direction d) {
        Set<Long> seenNow = new HashSet<>();
        int n = 0;
        for (int k = 1; k <= LOOK_STEPS; k++) n += gain(feet.offset(d, k), seenNow);
        return n;
    }

    /** Wie {@link #gain(BlockPos)}, ohne was in {@code seenNow} schon gezaehlt ist (das wird ergaenzt). */
    private int gain(BlockPos feet, Set<Long> seenNow) {
        int n = 0;
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (BlockPos c : new BlockPos[] {feet, feet.up()}) {
            for (int dx = -2; dx <= 2; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) {
                if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 2) continue;
                long k = BlockPos.asLong(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                if (revealed.contains(k) || !seenNow.add(k)) continue;
                m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                // Auch Waende an fremden Kratern zaehlen: sie nicht zu zaehlen (B3) halbierte im Simulator den Ertrag
                // bei 50 % Luft und kostete das Zehnfache an Rechenzeit (fast jedes Ziel grenzt dort an Luft)
                if (useful(m)) n++;
            }
        }
        return n;
    }

    /** Lohnt es, diesen Block zu sehen? Fest und abbaubar (Debris kann darin stecken) - nicht Luft, Lava, Obsidian, Bedrock. */
    private boolean useful(BlockPos p) {
        if (seeThrough(p)) return false;
        float h = env.hardness(p);
        return h >= 0 && h <= MAX_HARDNESS || env.debris(p);
    }

    /**
     * Rundherum ist alles gesehen: das naechste Feld auf Tunnelhoehe suchen, das noch genug Neues zeigt (Ring um Ring
     * nach aussen, bis {@link #FRONTIER_RANGE}), und dorthin graben - statt neben alten Gaengen herzulaufen.
     */
    /** @return 1 = Weg gesetzt, 0 = kein Ziel mehr, -1 = Such-Budget dieses Ticks verbraucht (naechster Tick weiter) */
    private int goToFrontier(BlockPos feet, int tunnelY, boolean strict) {
        // Schon unterwegs zu neuem Gestein: dasselbe Ziel weiter (nicht jedes Mal ein anderes - das waere im Kreis)
        if (frontier != null) {
            BlockPos f = frontier;
            frontier = null;
            if (!walked.contains(f) && !f.equals(feet) && gain(f) >= MIN_GAIN) {
                routeTag = "frontier_near";
                List<BlockPos> r0 = route(feet, Set.of(f), f);
                frontierSearches++;
                if (r0 != null && !r0.isEmpty()) {
                    setPath(r0, "frontier");
                    frontier = f;
                    return 1;
                }
            }
        }
        if (frontierFail.size() > 4000) {
            long now = env.millis();
            frontierFail.values().removeIf(until -> until <= now);
        }
        for (int r = LANE_GAP; r <= FRONTIER_RANGE; r += 3) {
            Set<BlockPos> goals = new LinkedHashSet<>();
            BlockPos nearest = null;
            double nearestD = Double.MAX_VALUE;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    BlockPos c = new BlockPos(feet.getX() + dx, tunnelY, feet.getZ() + dz);
                    if (walked.contains(c) || later(frontierFail, c) || triedNear(c) || gain(c) < MIN_GAIN || unseenShare(c) < FRESH_SHARE || !laneStarts(c, strict)) continue;
                    goals.add(c);
                    double d = c.getSquaredDistance(feet);
                    if (d < nearestD) {
                        nearestD = d;
                        nearest = c;
                    }
                }
            }
            if (nearest == null) continue;
            // Eine Suche je Tick (sonst bis zu 6 x 12000 Knoten = bis 900 ms in einem Tick): Rest im naechsten Tick
            if (frontierSearches >= FRONTIER_SEARCHES_PER_TICK) return -1;
            frontierSearches++;
            routeTag = "frontier";
            List<BlockPos> r2 = route(feet, goals, nearest, FRONTIER_NODES);
            if (r2 == null) {
                // Kein Weg zu diesem Ring: 60 s nicht nochmal - sonst sucht er jeden Tick dieselben Wege (bis 300 ms)
                long until = env.millis() + FRONTIER_FAIL_MS;
                for (BlockPos g : goals) frontierFail.put(g, until);
                continue;
            }
            if (r2 == null || r2.isEmpty()) continue;
            frontier = r2.get(r2.size() - 1);
            frontierTried.add(frontier);
            host.info(String.format("Hier ist alles abgesucht - grabe zu neuem Gestein (%d Schritte).", r2.size()));
            setPath(r2, "frontier");
            return 1;
        }
        return 0;
    }

    /** Anteil noch ungesehener Plaetze rund um {@code c} (Stichproben, 12 Bloecke weit) - 1 = ganz neue Gegend. */
    private double unseenShare(BlockPos c) {
        int total = 0, unseen = 0;
        for (int dx = -12; dx <= 12; dx += 3) for (int dz = -12; dz <= 12; dz += 3) for (int dy = -1; dy <= 1; dy++) {
            total++;
            if (!revealed.contains(BlockPos.asLong(c.getX() + dx, c.getY() + dy, c.getZ() + dz))) unseen++;
        }
        return unseen / (double) total;
    }

    private boolean triedNear(BlockPos c) {
        for (BlockPos t : frontierTried) if (t.getManhattanDistance(c) <= LANE_GAP) return true;
        return false;
    }

    /** Von hier aus laesst sich ein neuer Streifen graben (eine Richtung zeigt genug Neues) - kein Rest zwischen Streifen. */
    private boolean laneStarts(BlockPos c, boolean strict) {
        for (Direction d : HORIZONTAL) if (lookGain(c, d) >= MIN_LOOK_GAIN && (!strict || goodArea(c, d))) return true;
        return false;
    }

    /**
     * Gute Gegend fuer die naechsten {@link #LOOK_STEPS} Schritte in Richtung {@code d}: links und rechts je
     * {@link #SIDE_CLEAR} Bloecke (dazu eine Lage darueber und darunter) ohne Hoehle, Lava oder fremden (schon
     * abgebauten) Gang. Welcher Block im Gestein steckt, ist egal (Anti-Xray zeigt dort falsche).
     */
    private boolean goodArea(BlockPos feet, Direction d) {
        Direction perp = d.rotateYClockwise();
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int k = 1; k <= LOOK_STEPS; k++) {
            BlockPos cell = feet.offset(d, k);
            for (int side = -SIDE_CLEAR; side <= SIDE_CLEAR; side++) {
                for (int h = -1; h <= 2; h++) {
                    if (side == 0 && (h == 0 || h == 1)) continue; // der Tunnel selbst
                    m.set(cell.getX() + perp.getOffsetX() * side, cell.getY() + h, cell.getZ() + perp.getOffsetZ() * side);
                    if (walked.contains(m) || mined.contains(m)) continue; // eigener Gang
                    if (!env.collides(m) || env.fluid(m)) return false;
                }
            }
        }
        return true;
    }

    /**
     * Ein Schritt senkrecht nach unten: mittig stellen, dann den Block unter den Fuessen abbauen. Nur wenn sicher:
     * Block darunter fest und ohne Fluessigkeit an irgendeiner Seite, darunter fester Boden oder eine Landung, die
     * nicht zu tief ist (ohne Lava), und kein Kies/Sand ueber dem Kopf, der nachrutschen wuerde.
     * @return true = laeuft (hingestellt oder Abbau begonnen)
     */
    private boolean shaftStep(BlockPos feet) {
        if (!env.onGround()) return false;
        BlockPos b = feet.down();
        if (open(b) || !shaftSafe(feet, b)) return false;
        Vec3d center = Vec3d.ofBottomCenter(feet), pos = env.pos();
        if (Math.hypot(center.x - pos.x, center.z - pos.z) > 0.15) {
            env.look(env.yaw(), 70);
            steerTo(center);
            return true;
        }
        releaseMovement();
        shaftDig = b.toImmutable();
        startMining(b);
        return true;
    }

    private boolean shaftSafe(BlockPos feet, BlockPos b) {
        if (avoiding(b)) return false;
        float h = env.hardness(b);
        if (h < 0 || h > MAX_HARDNESS && !env.debris(b) || env.blockEntity(b) || env.fluid(b) || hurts(b)) return false;
        for (Direction d : Direction.values()) if (d != Direction.UP && env.fluid(b.offset(d))) return false;
        // Nachrutschendes ueber dem Kopf
        if (env.falling(feet.up(2)) && exposed(feet.up(2))) return false;
        // Was kommt darunter: fester Boden, oder eine sichere Landung
        BlockPos below = b.down();
        if (!open(below)) {
            return !env.fluid(below) && !hurts(below);
        }
        int limit = maxDrop();
        for (int k = 1; k <= limit + 1; k++) {
            BlockPos c = b.down(k);
            if (env.fluid(c) || hurts(c)) return false;
            if (open(c)) continue;
            BlockPos land = c.up();
            if (!floorSolid(land)) return false;
            for (Direction d : HORIZONTAL) if (hurts(land.offset(d)) || env.hazard(land.up().offset(d))) return false;
            return true;
        }
        return false;
    }

    /**
     * Weg zu irgendeinem Platz auf Tunnelhoehe suchen (A*, darf graben, springen). Ohne Erfolg erst nach
     * {@link #DOWN_RETRY_MS} wieder.
     */
    private boolean planDown(BlockPos feet, int tunnelY) {
        long now = env.millis();
        if (now < downNext) return false;
        downNext = now + DOWN_RETRY_MS;
        BlockPos toward = new BlockPos(feet.getX(), tunnelY, feet.getZ());
        routeTag = "down";
        List<BlockPos> r = route(feet, p -> p.getY() == tunnelY, toward, p -> Math.max(0, p.getY() - tunnelY) * 4);
        if (r == null || r.isEmpty()) return false;
        downNext = now + 500; // gefunden - erst laufen
        // Nur die ersten Felder - unten angekommen wird neu geschaut (dort ist mehr zu sehen)
        while (r.size() > 24) r.remove(r.size() - 1);
        setPath(r, "down");
        return true;
    }

    /**
     * Unter der Tunnelhoehe (Krater, Grube): Weg hinauf suchen wie {@link #planDown} (A*, darf graben, Stufen). Frueher
     * gab es aufwaerts nur die oertliche Treppe - ging die nicht, blieb er unten (A16).
     */
    private boolean planUp(BlockPos feet, int tunnelY) {
        long now = env.millis();
        if (now < upNext) return false;
        upNext = now + DOWN_RETRY_MS;
        BlockPos toward = new BlockPos(feet.getX(), tunnelY, feet.getZ());
        routeTag = "up";
        List<BlockPos> r = route(feet, p -> p.getY() == tunnelY, toward, p -> Math.max(0, tunnelY - p.getY()) * 2);
        if (r == null || r.isEmpty()) return false;
        upNext = now + 500;
        while (r.size() > 24) r.remove(r.size() - 1);
        setPath(r, "up");
        return true;
    }

    /** Geht ein Schritt in Richtung {@code d} (laufen/graben, oder bruecken)? */
    private boolean canStep(BlockPos feet, Direction d) {
        BlockPos to = feet.offset(d);
        if (edge(feet, to, true) >= 0) return true;
        return canBridge(feet, to);
    }

    /**
     * Eine Bruecke nach {@code to} geht. Auf Seelensand (niedriger Block) liegt das Brueckenfeld in Hoehe der Fuesse -
     * mit Ueberhang laesst es sich nicht setzen, ohne Ueberhang sieht er nur die Oberseite darunter: dort nur mit festem
     * Block darunter.
     */
    private boolean canBridge(BlockPos feet, BlockPos to) {
        if (!(bridged < MAX_BRIDGE && edge(feet, to, false) >= 0 && bridgeable(to.down()) && host.buildSlot() >= 0)) return false;
        return !partial(feet.down()) || solid(to.down(2));
    }

    /** Einen Schritt in Richtung {@code d} anfangen (mehrere geradeaus, wenn {@code ahead}); false = geht nicht. */
    private boolean step(BlockPos feet, Direction d, int tunnelY, boolean ahead) {
        BlockPos to = feet.offset(d);
        if (edge(feet, to, true) >= 0) {
            bridged = 0;
            setPath(ahead ? straight(to, d, tunnelY) : List.of(to), ahead ? "lane" : "step");
            return true;
        }
        if (!canBridge(feet, to)) return false;
        // Erst das Feld freigraben - sonst versperrt die Wand Kante und Sicht auf die Setzflaeche
        for (BlockPos c : clearance(feet, to)) {
            if (!open(c)) {
                startMining(c);
                return true;
            }
        }
        bridge = to.down();
        bridgeDir = d;
        bridgeTicks = 0;
        return true;
    }

    /**
     * Ein Schritt Tunnel. Auf Tunnelhoehe wie beim Streifenabbau: der Schritt, der am meisten Neues zeigt (geradeaus
     * bevorzugt); bringt keiner genug, um {@link #LANE_GAP} zur Seite versetzen und in Gegenrichtung weiter - nie direkt
     * neben einem alten Gang her. Fehlt der Boden, wird gebrueckt. Sonst (Treppe zur Hoehe, alles zu) wie bisher.
     */
    private String tunnelStep(BlockPos feet, int tunnelY) {
        if (lane == null) lane = env.facing();
        // Steht nur noch mit der Kante auf dem Nachbarblock (die Mitte ist ueber dem Loch) und kommt seit 2 s nicht weiter:
        // erst zurueck auf dessen Mitte - von dort aus geht weder Bruecke noch Schritt (sonst nicht eingreifen: ueber
        // Loecher im Gang laeuft er sonst ganz normal)
        if (stillTicks > RECENTER_STILL && env.onGround() && !floorSolid(feet) && !partial(feet.down())) {
            BlockPos on = supportCell(feet);
            if (on != null) {
                diagnostics.work("recenter");
                steer(on);
                return null;
            }
        }
        int dy = Integer.signum(tunnelY - feet.getY());
        // Zu hoch: senkrecht nach unten graben, solange das sicher ist (sonst wie bisher per Treppe)
        if (dy < 0 && shaftStep(feet)) return null;
        // Schacht geht nicht (Lava, Kies, Leere darunter): einen Weg nach unten planen - Treppe, Umweg, Sprung
        if (dy < 0 && planDown(feet, tunnelY)) return null;
        // Zu tief (Krater, Grube): einen Weg hinauf planen
        if (dy > 0 && planUp(feet, tunnelY)) return null;
        Direction[] order = {lane, lane.rotateYClockwise(), lane.rotateYCounterclockwise(), lane.getOpposite()};
        if (dy == 0) {
            // Versetzen zum naechsten Streifen laeuft
            if (shiftLeft > 0) {
                if (step(feet, shiftDir, tunnelY, false)) {
                    if (--shiftLeft == 0) lane = afterShift;
                    return null;
                }
                shiftLeft = 0; // versperrt - normal weiter
                lane = afterShift;
                order = new Direction[] {lane, lane.rotateYClockwise(), lane.rotateYCounterclockwise(), lane.getOpposite()};
            }
            // Bereich absuchen: nach LANE_LENGTH Feldern zur Seite versetzen und parallel zurueck
            if (laneStart == null || laneStartDir != lane) {
                laneStart = feet;
                laneStartDir = lane;
            }
            int along = Math.abs((feet.getX() - laneStart.getX()) * lane.getOffsetX() + (feet.getZ() - laneStart.getZ()) * lane.getOffsetZ());
            if (along >= LANE_LENGTH && startShift(feet, tunnelY)) return null;
            Direction best = null;
            int bestGain = -1, bestRaw = 0;
            // Erst nur Richtungen in guter Gegend; gibt es keine, jede (nicht gleich /rtp)
            for (int strict = 1; strict >= 0 && (best == null || bestRaw < MIN_LOOK_GAIN); strict--) {
                best = null;
                bestGain = -1;
                bestRaw = 0;
                for (Direction d : order) {
                    if (!canStep(feet, d) || strict == 1 && !goodArea(feet, d)) continue;
                    int raw = lookGain(feet, d);
                    int g = raw + (d == lane ? 8 : 0); // geradeaus (bzw. nach dem Versetzen die Gegenrichtung) bevorzugt
                    if (g > bestGain) {
                        bestGain = g;
                        bestRaw = raw;
                        best = d;
                    }
                }
            }
            if (best != null && bestRaw >= MIN_LOOK_GAIN) {
                turns = 0;
                lane = best;
                if (step(feet, best, tunnelY, true)) return null;
            }
            // Hier ist alles schon gesehen: zum naechsten Streifen versetzen
            if (startShift(feet, tunnelY)) return null;
            // Auch daneben schon gesehen: weiter weg neues Gestein suchen (erst gute Gegend, dann jede)
            int good = goToFrontier(feet, tunnelY, true);
            int any = good == 0 ? goToFrontier(feet, tunnelY, false) : good;
            if (any != 0) {
                // Gefunden, oder die eine Suche dieses Ticks ist verbraucht: stehen bleiben, naechster Tick sucht weiter
                if (any < 0) {
                    releaseMovement();
                    stillTicks = 0;
                }
                return null;
            }
        }
        int[] heights = dy == 0 ? new int[] {0} : new int[] {dy, 0};
        for (int pass = 0; pass < 2; pass++) {
            for (Direction d : order) {
                for (int y : heights) {
                    BlockPos to = feet.offset(d).up(y);
                    if (pass == 0 && walked.contains(to)) continue;
                    if (edge(feet, to, true) >= 0) {
                        if (pass == 0) turns = 0;
                        else if (++turns > MAX_TURNS) return "Der Tunnel kommt hier nicht weiter (Lava, Leere)";
                        if (d != lane) lane = d;
                        bridged = 0;
                        setPath(straight(to, d, tunnelY), dy == 0 ? "turn" : "stair");
                        return null;
                    }
                    // Runter zur Tunnelhoehe: lieber springen als ueber die Leere bruecken (nicht tiefer als knapp darunter)
                    if (dy < 0 && y == dy) {
                        BlockPos land = dropLanding(feet, d);
                        if (land != null && land.getY() >= tunnelY - 2 && dropDigs(feet, land) >= 0) {
                            lane = d;
                            setPath(List.of(land), "drop_to_tunnel");
                            return null;
                        }
                    }
                    if (y == 0 && step(feet, d, tunnelY, false)) {
                        lane = d;
                        return null;
                    }
                }
            }
        }
        // Nirgends weiter: runterspringen (tief nur mit Totem)
        for (Direction d : order) {
            BlockPos land = dropLanding(feet, d);
            if (land != null && dropDigs(feet, land) >= 0) {
                host.info(String.format("Kein Weg - springe %d Bloecke runter.", feet.getY() - land.getY()));
                lane = d;
                setPath(List.of(land), "drop_last_resort");
                return null;
            }
        }
        return "Der Tunnel kommt hier nicht weiter (Lava, Leere)";
    }

    /**
     * Zum naechsten Streifen versetzen ({@link #LANE_GAP} zur Seite, dann in Gegenrichtung): immer zur selben Seite wie
     * zuletzt (Schlangenlinie ueber den Bereich), geht das nicht, zur anderen. Nur wenn der neue Streifen Neues zeigt.
     */
    private boolean startShift(BlockPos feet, int tunnelY) {
        Direction first = sweepSide != null && sweepSide.getAxis() != lane.getAxis() ? sweepSide : lane.rotateYClockwise();
        for (Direction s2 : new Direction[] {first, first.getOpposite()}) {
            if (!canStep(feet, s2)) continue;
            if (lookGain(feet.offset(s2, LANE_GAP).offset(lane), lane.getOpposite()) < MIN_LOOK_GAIN) continue;
            sweepSide = s2;
            shiftDir = s2;
            afterShift = lane.getOpposite();
            shiftLeft = LANE_GAP;
            laneStart = null;
            step(feet, s2, tunnelY, false);
            shiftLeft--;
            return true;
        }
        return false;
    }

    /** Ab {@code first} geradeaus in Richtung {@code d} weiter (auf die Tunnelhoehe zu) - bis {@link #TUNNEL_AHEAD} Felder. */
    private List<BlockPos> straight(BlockPos first, Direction d, int tunnelY) {
        List<BlockPos> cells = new ArrayList<>();
        cells.add(first);
        BlockPos prev = first;
        while (cells.size() < TUNNEL_AHEAD) {
            int dy = Integer.signum(tunnelY - prev.getY());
            BlockPos n = prev.offset(d).up(dy);
            if (walked.contains(n) || edge(prev, n, true) < 0) {
                if (dy == 0) break;
                n = prev.offset(d);
                if (walked.contains(n) || edge(prev, n, true) < 0) break;
            }
            // Auf Tunnelhoehe nur so weit, wie es Neues zu sehen gibt
            if (n.getY() == tunnelY && gain(n) < MIN_GAIN) break;
            cells.add(n);
            prev = n;
        }
        return cells;
    }

    /** Hier laesst sich ein Bodenblock setzen: frei, keine Fluessigkeit. */
    private boolean bridgeable(BlockPos p) {
        return env.replaceable(p) && !env.fluid(p) && !hurts(p);
    }

    /**
     * Bodenblock setzen wie ein Spieler beim Bruecken: geduckt an die Kante, nach unten schauen und den Block an eine
     * Seite setzen, die er wirklich sieht - das Fadenkreuz muss genau diese Seite dieses Blocks treffen (nie durch einen
     * Block hindurch, das erkennt der Anti-Cheat). Gesetzt wird mit genau diesem Treffer, und erst wenn der Blick schon
     * einen Tick dort liegt (der Server hat ihn dann).
     */
    private void bridgeTick(BlockPos feet) {
        if (!bridgeable(bridge)) {
            // Steht - jetzt darauf
            BlockPos to = bridge.up();
            bridge = null;
            bridged++;
            stillTicks = 0;
            env.press(TunnelEnv.Key.SNEAK, false);
            setPath(List.of(to), "bridge");
            return;
        }
        int slot = host.buildSlot();
        BlockPos support = bridge.offset(bridgeDir.getOpposite());
        // Gefallen = Fuesse unter der Oberkante des Stuetzblocks. Nicht "unter +0,9": auf Seelensand (0,875) galt jeder
        // Versuch sofort als Sturz - er plante jeden Tick die naechste Bruecke, stundenlang (A16, im Simulator nachgestellt)
        double supportTop = env.collisionTop(support);
        boolean fell = env.pos().y < support.getY() + (supportTop > 0 ? supportTop : 1) - 0.2;
        if (slot < 0 || ++bridgeTicks > BRIDGE_TIMEOUT || fell || !solid(support)) {
            diagnosticAt("bridge_failed", bridge, Map.of("reason", slot < 0 ? "no_block" : fell ? "fell" : !solid(support) ? "no_support" : "timeout"));
            avoid(bridge.up());
            bridge = null;
            aimTicks = 0;
            env.press(TunnelEnv.Key.SNEAK, false);
            releaseMovement();
            return;
        }
        env.press(TunnelEnv.Key.SNEAK, true);
        env.press(TunnelEnv.Key.SPRINT, false);
        if (env.selectedSlot() != slot) env.selectSlot(slot);
        // Der Koerper ragt ins Brueckenfeld (Minecraft setzt dort nichts): geduckt zurueck auf die Stuetze
        if (env.box().intersects(new Box(bridge))) {
            Vec3d aim = visibleFace();
            if (aim != null) env.lookAt(aim);
            steerTo(Vec3d.ofCenter(support));
            env.press(TunnelEnv.Key.SNEAK, true);
            aimTicks = 0;
            return;
        }
        // Trifft das Fadenkreuz schon eine Seite, an die der Block kaeme? Dann (nach einem Tick) setzen
        BlockHitResult hit = env.crosshair();
        if (hit != null && hit.getBlockPos().offset(hit.getSide()).equals(bridge) && solid(hit.getBlockPos())) {
            releaseMovement();
            env.press(TunnelEnv.Key.SNEAK, true);
            if (++aimTicks >= 2 && env.place(hit)) aimTicks = 0;
            return;
        }
        aimTicks = 0;
        // Eine sichtbare Seite suchen und hinschauen; sieht er keine, geduckt bis an die Kante ran
        Vec3d aim = visibleFace();
        if (aim != null) {
            releaseMovement();
            env.press(TunnelEnv.Key.SNEAK, true);
            env.lookAt(aim);
            return;
        }
        Vec3d edge = Vec3d.ofBottomCenter(support.up()).add(bridgeDir.getOffsetX() * 0.9, 0, bridgeDir.getOffsetZ() * 0.9);
        env.lookAt(Vec3d.ofCenter(support).add(bridgeDir.getOffsetX() * 0.5, -0.3, bridgeDir.getOffsetZ() * 0.5));
        steerTo(edge);
        env.press(TunnelEnv.Key.JUMP, false);
        env.press(TunnelEnv.Key.SPRINT, false);
        env.press(TunnelEnv.Key.SNEAK, true);
    }

    /** Fester Block, an den man etwas setzen kann. */
    private boolean solid(BlockPos p) {
        return env.collides(p) && !env.fluid(p);
    }

    /**
     * Ein Punkt auf einer Seite eines festen Nachbarn des Brueckenfeldes, den er von hier aus wirklich sieht (der
     * Sichtstrahl trifft genau diese Seite) und erreicht. null = keiner.
     */
    private Vec3d visibleFace() {
        return visibleFace(bridge, false);
    }

    /** Wie oben fuer das Feld {@code cell}; {@code underside}: auch die Unterseite des Blocks darueber. */
    private Vec3d visibleFace(BlockPos cell, boolean underside) {
        Vec3d eye = env.eyePos();
        double reach = env.reach() - 0.2;
        for (Direction d : Direction.values()) {
            if (d == Direction.UP && !underside) continue;
            BlockPos n = cell.offset(d);
            if (!solid(n)) continue;
            Direction side = d.getOpposite();
            Vec3d center = Vec3d.ofCenter(n).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            for (double u : new double[] {0, -0.3, 0.3}) {
                for (double v : new double[] {0, -0.3, 0.3}) {
                    Vec3d pt = facePoint(center, side, u, v);
                    if (eye.distanceTo(pt) > reach) continue;
                    BlockHitResult hit = env.raycast(eye, pt.add(pt.subtract(eye).normalize().multiply(0.05)));
                    if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(n) && hit.getSide() == side) return pt;
                }
            }
        }
        return null;
    }

    /** Punkt auf einer Blockseite: {@code u}, {@code v} = Versatz in der Seite (Mitte = 0). */
    private static Vec3d facePoint(Vec3d center, Direction side, double u, double v) {
        return switch (side.getAxis()) {
            case X -> center.add(0, u, v);
            case Y -> center.add(u, 0, v);
            case Z -> center.add(u, v, 0);
        };
    }

    /** Tasten zu einem Punkt hin, relativ zum aktuellen Blick. */
    private void steerTo(Vec3d goal) {
        Vec3d pos = env.pos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        double rad = Math.toRadians(env.yaw());
        double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -Math.cos(rad), rz = -Math.sin(rad);
        double along = dx * fx + dz * fz, side = dx * rx + dz * rz;
        env.press(TunnelEnv.Key.FORWARD, along > 0.05);
        env.press(TunnelEnv.Key.BACK, along < -0.05);
        env.press(TunnelEnv.Key.RIGHT, side > 0.05);
        env.press(TunnelEnv.Key.LEFT, side < -0.05);
    }

    // ------------------------------------------------------------------ Wege

    private void setPath(List<BlockPos> cells, String kind) {
        pathKind = kind;
        path.clear();
        path.addAll(cells);
        pathFor = null;
        pathItem = null;
        lastPos = env.pos();
        walkStuck = 0;
    }

    /**
     * Das Feld, in dem er steht. Auf Seelensand, Schlamm oder einer Stufe (Block niedriger als 1) liegt sein Block-Platz
     * IM Block darunter (Fuesse bei y+0,875) - gemeint ist das Feld darueber. Sonst sieht der Weg so aus, als steckte
     * er im Block: Feld verworfen, zurueck, wieder hoch - endloses Pendeln (2026-12-10: bis 84 min auf Seelensand).
     */
    private BlockPos standPos() {
        BlockPos b = env.blockPos();
        // Fuesse in der oberen Haelfte: er steht auf einem niedrigen Block - in dieser Zelle, oder (ueber die Kante
        // geragt, die Zelle selbst frei) auf dem Seelensand daneben. Beides heisst: eine Lage hoeher.
        double frac = env.pos().y - b.getY();
        return frac >= 0.5 && (partial(b) || env.onGround() && !env.collides(b)) ? b.up() : b;
    }

    /** Im Platz selbst steckt ein niedriger Block (Seelensand, Stufe, Schnee) - man steht darauf, also hoeher. */
    private boolean partial(BlockPos p) {
        double top = env.collisionTop(p);
        return top > 0 && top < 1;
    }

    /** Bloecke, die fuer den Schritt {@code from} -> {@code to} frei sein muessen - von oben nach unten. */
    private BlockPos[] clearance(BlockPos from, BlockPos to) {
        int dy = to.getY() - from.getY();
        // Steht er auf Seelensand, Stufe o. ae. (Platz selbst nicht ganz frei): der Kopf ragt eine Lage hoeher
        if (dy == 0 && partial(from)) return new BlockPos[] {to.up(2), to.up(), to};
        if (dy > 0) return new BlockPos[] {from.up(2), to.up(), to};
        if (dy < -1) {
            // Sprung: nur das Feld an der Kante (Fuss- und Kopfhoehe) - darunter ist es frei
            BlockPos edge = new BlockPos(to.getX(), from.getY(), to.getZ());
            return new BlockPos[] {edge.up(), edge};
        }
        if (dy < 0) return new BlockPos[] {to.up(2), to.up(), to};
        return new BlockPos[] {to.up(), to};
    }

    /**
     * Schritt auf das Nachbarfeld (bis 1 hoch/runter): -1 = geht nicht, sonst wie viele Bloecke dafuer weg muessen.
     * {@code needFloor}: unter dem Ziel muss fester Boden sein (sonst wird gebrueckt).
     */
    private int edge(BlockPos from, BlockPos to, boolean needFloor) {
        if (stepBlocked(to)) return -1;
        int digs = 0;
        for (BlockPos c : clearance(from, to)) {
            if (open(c)) {
                if (hurts(c)) return -1;
                continue;
            }
            if (!digSafe(c, from)) return -1;
            digs += slowDig(c) ? SLOW_DIG : 1;
        }
        if (needFloor && !floorSolid(to)) return -1;
        // Neben dem neuen Platz keine Lava und kein Feuer
        for (BlockPos c : new BlockPos[] {to, to.up()}) {
            for (Direction d : HORIZONTAL) if (hurts(c.offset(d))) return -1;
        }
        return digs;
    }

    /**
     * Dauert mit der Spitzhacke lange (Seelensand, Kies - Schaufelbloecke - oder harte Erze mit Abklingzeit danach):
     * der Weg geht lieber drumherum.
     */
    private boolean slowDig(BlockPos p) {
        float h = env.hardness(p);
        return h >= 3 || h > 0.1f && !env.pickaxeMineable(p);
    }

    /** So tief darf er springen: ohne Schaden immer, tiefer nur mit Totem in der Nebenhand (der faengt den Sturz ab). */
    private int maxDrop() {
        return env.totemInOffhand() ? TOTEM_DROP : SAFE_DROP;
    }

    /**
     * Ueber die Kante in Richtung {@code d} springen: der Landeplatz (mindestens 2 tiefer) oder null. Die Fallstrecke
     * muss frei sein (keine Fluessigkeit), unten fester Boden, keine Lava daneben - die Landung grenzt an Luft, ist also
     * echt (kein Anti-ESP-Gelaende).
     */
    private BlockPos dropLanding(BlockPos from, Direction d) {
        BlockPos edge = from.offset(d);
        int limit = maxDrop();
        for (int k = 1; k <= limit + 1; k++) {
            BlockPos c = edge.down(k);
            if (env.fluid(c) || hurts(c)) return null;
            if (open(c)) continue;
            if (k <= 2) return null; // Boden da oder nur 1 tiefer: normaler Schritt
            BlockPos land = edge.down(k - 1);
            if (!floorSolid(land) || stepBlocked(land)) return null;
            for (BlockPos n : new BlockPos[] {land, land.up()}) {
                for (Direction h : HORIZONTAL) if (hurts(n.offset(h))) return null;
            }
            return land;
        }
        return null;
    }

    /** Sprung von {@code from} nach {@code land}: so viele Bloecke muessen an der Kante weg, -1 = geht nicht. */
    private int dropDigs(BlockPos from, BlockPos land) {
        int digs = 0;
        for (BlockPos c : clearance(from, land)) {
            if (open(c)) {
                if (hurts(c)) return -1;
                continue;
            }
            if (!digSafe(c, from)) return -1;
            digs++;
        }
        return digs;
    }

    /** Fester Boden unter diesem Platz - kein Magma, keine Lava, kein Kies ueber Leere. */
    private boolean floorSolid(BlockPos at) {
        BlockPos f = at.down();
        if (!env.collides(f) || hurts(f)) return false;
        return !env.falling(f) || !open(f.down());
    }

    /**
     * Kuerzester Weg (A*, auch durch Gestein - jeder Block, der weg muss, kostet mehr) zu einem der Felder
     * {@code goals}. Leer = schon da, null = keiner.
     */
    private List<BlockPos> route(BlockPos start, Set<BlockPos> goals, BlockPos toward) {
        return route(start, goals::contains, toward, p -> guess(p, toward));
    }

    /** Wie oben, Ziel als Bedingung, eigene Schaetzung der Restkosten. */
    private List<BlockPos> route(BlockPos start, java.util.function.Predicate<BlockPos> goals, BlockPos toward,
                                 java.util.function.ToIntFunction<BlockPos> guess) {
        return route(start, goals, toward, guess, ROUTE_NODES);
    }

    private List<BlockPos> route(BlockPos start, Set<BlockPos> goals, BlockPos toward, int maxNodes) {
        return route(start, goals::contains, toward, p -> guess(p, toward), maxNodes);
    }

    private List<BlockPos> route(BlockPos start, java.util.function.Predicate<BlockPos> goals, BlockPos toward,
                                 java.util.function.ToIntFunction<BlockPos> guess, int maxNodes) {
        if (goals.test(start)) return List.of();
        long began = System.nanoTime();
        Map<BlockPos, Integer> visited = new HashMap<>();
        List<BlockPos> found = search(start, goals, toward, guess, visited, maxNodes);
        long ms = (System.nanoTime() - began) / 1_000_000;
        // Teure Suche (meist: kein Weg, alle Knoten verbraucht) - fuer die Rechenzeit-Auswertung
        if (ms >= SLOW_ROUTE_MS && diagnostics.recording()) diagnosticAt("route_slow", start, Map.of("reason", routeTag,
            "ms", ms, "nodes", visited.size(), "found", found != null));
        return found;
    }

    private List<BlockPos> search(BlockPos start, java.util.function.Predicate<BlockPos> goals, BlockPos toward,
                                  java.util.function.ToIntFunction<BlockPos> guess, Map<BlockPos, Integer> cost, int maxNodes) {
        int minY = Math.min(start.getY(), toward.getY()) - ROUTE_DY, maxY = Math.max(start.getY(), toward.getY()) + ROUTE_DY;
        Map<BlockPos, BlockPos> prev = new HashMap<>();
        PriorityQueue<long[]> queue = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));
        prev.put(start, start);
        cost.put(start, 0);
        queue.add(new long[] {guess.applyAsInt(start), start.asLong()});
        while (!queue.isEmpty() && cost.size() < maxNodes) {
            long[] top = queue.poll();
            BlockPos cur = BlockPos.fromLong(top[1]);
            int c = cost.get(cur);
            if (top[0] > c + guess.applyAsInt(cur)) continue;
            if (goals.test(cur)) {
                ArrayDeque<BlockPos> out = new ArrayDeque<>();
                for (BlockPos p = cur; !p.equals(start); p = prev.get(p)) out.addFirst(p);
                return new ArrayList<>(out);
            }
            for (Direction d : HORIZONTAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos n = cur.offset(d).up(dy);
                    if (n.getY() < minY || n.getY() > maxY) continue;
                    int digs = edge(cur, n, true);
                    if (digs < 0) continue;
                    int nc = c + 1 + digs * DIG_COST + (dy != 0 ? 1 : 0);
                    Integer old = cost.get(n);
                    if (old != null && old <= nc) continue;
                    cost.put(n, nc);
                    prev.put(n, cur);
                    queue.add(new long[] {nc + guess.applyAsInt(n), n.asLong()});
                }
                // Springen, wenn es anders nicht geht - teuer, damit ein Weg zu Fuss immer vorgeht
                BlockPos land = dropLanding(cur, d);
                if (land == null || land.getY() < minY) continue;
                int digs = dropDigs(cur, land);
                if (digs < 0) continue;
                int fall = cur.getY() - land.getY();
                int nc = c + 6 + fall * 2 + digs * DIG_COST + (fall > SAFE_DROP ? 30 : 0);
                Integer old = cost.get(land);
                if (old != null && old <= nc) continue;
                cost.put(land, nc);
                prev.put(land, cur);
                queue.add(new long[] {nc + guess.applyAsInt(land), land.asLong()});
            }
        }
        return null;
    }

    /** Schaetzung fuer A*: die Ziele liegen hoechstens 3 Schritte um {@code toward}. */
    private static int guess(BlockPos p, BlockPos toward) {
        return Math.max(0, p.getManhattanDistance(toward) - 3);
    }

    /**
     * Weg laufen und dabei graben: der erste Block, der auf den naechsten {@link #DIG_AHEAD} Feldern noch im Weg
     * ist, wird abgebaut - ist das naechste Feld schon frei, bleibt W gedrueckt (graben im Laufen, wie ein Spieler
     * mit Effizienz V). Jeder Block wird direkt vor dem Abbau neu geprueft: erst dann sind seine Nachbarn echt.
     */
    private void followPath(BlockPos feet) {
        while (!path.isEmpty() && reached(path.peekFirst())) walked.add(path.removeFirst());
        if (path.isEmpty()) {
            releaseMovement();
            return;
        }
        BlockPos next = path.peekFirst();
        boolean ground = env.onGround();
        int flat = Math.abs(next.getX() - feet.getX()) + Math.abs(next.getZ() - feet.getZ());
        // Schon im naechsten Feld (noch nicht in der Mitte) oder halb ueber der Stufe/Kante nach unten: weiter hinein,
        // nicht neu planen - sonst verwirft er bei jedem Feld den Weg und sucht sich ein neues Ziel (laeuft im Kreis)
        boolean inside = flat == 0 && next.getY() <= feet.getY();
        // Schraeg daneben (abgerutscht, Ecke geschnitten): ueber das freie Eckfeld zurueck, statt neu zu planen (A14)
        if (ground && flat == 2 && next.getX() != feet.getX() && next.getZ() != feet.getZ() && Math.abs(next.getY() - feet.getY()) <= 1) {
            BlockPos corner = backToPath(feet, next);
            if (corner != null) {
                path.addFirst(corner);
                next = corner;
                flat = 1;
            }
        }
        if (ground && !inside && (flat != 1 || next.getY() - feet.getY() > 1)) {
            pathDropped("off_path", next);
            path.clear(); // nicht mehr direkt daneben (abgerutscht, geschubst): neu planen
            releaseMovement();
            return;
        }
        // Faellt gerade (Sprung): nur weiter Richtung Landeplatz, nichts abbauen
        if (!ground && env.fallDistance() > 1.5) {
            steer(next);
            return;
        }
        BlockPos dig = null;
        boolean nextClear = true;
        BlockPos from = feet;
        int k = 0;
        for (BlockPos cell : new ArrayList<>(path)) {
            if (k >= DIG_AHEAD) break;
            boolean bad = false;
            BlockPos cellDig = null;
            for (BlockPos c : clearance(from, cell)) {
                if (open(c)) {
                    if (hurts(c)) bad = true;
                    continue;
                }
                if (!digSafe(c, from)) {
                    avoid(c.toImmutable());
                    bad = true;
                    break;
                }
                if (k == 0) nextClear = false;
                // Nicht unter den eigenen Fuessen (der Weg fuehrt erst weg und dann dort runter): spaeter, von dort aus
                if (cellDig == null && inReach(c) && digSafe(c, feet)) cellDig = c.toImmutable();
            }
            if (bad) {
                if (k == 0) {
                    dropPath("unsafe_next");
                    return;
                }
                // Weiter vorn Lava o. ae.: der Weg endet davor
                while (path.size() > k) path.removeLast();
                break;
            }
            if (dig == null) dig = cellDig;
            from = cell;
            k++;
        }
        if (ground && nextClear && !floorSolid(next)) {
            dropPath("no_floor");
            return;
        }
        if (dig != null) {
            startMining(dig);
            walking = nextClear;
            if (nextClear) steer(next);
            else releaseMovement();
            return;
        }
        if (!nextClear) {
            dropPath("next_blocked_cannot_dig");
            return;
        }
        Vec3d goal = Vec3d.ofBottomCenter(next), pos = env.pos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        // Treppe runter: schon beim Laufen nach unten schauen (dort wird gleich gegraben) - kein Hoch-Runter-Schwenken
        float pitch = next.getY() < feet.getY() ? 50 : next.getY() > feet.getY() ? 5 : 20;
        if (Math.hypot(dx, dz) > 0.25) env.look((float) Math.toDegrees(Math.atan2(-dx, dz)), pitch);
        steer(next);
        if (lastPos != null && pos.squaredDistanceTo(lastPos) < 0.0004) {
            if (++walkStuck > WALK_STUCK) dropPath("walk_stuck");
        } else {
            walkStuck = 0;
        }
        lastPos = pos;
    }

    /** Eckfeld zwischen {@code feet} und dem schraeg liegenden {@code next}, ueber das es ohne Graben weitergeht; null = keins. */
    private BlockPos backToPath(BlockPos feet, BlockPos next) {
        for (BlockPos corner : new BlockPos[] {new BlockPos(next.getX(), feet.getY(), feet.getZ()), new BlockPos(feet.getX(), feet.getY(), next.getZ())}) {
            if (edge(feet, corner, true) == 0 && edge(corner, next, true) == 0) return corner;
        }
        return null;
    }

    /** Das Nachbarfeld mit festem Boden, auf dessen Kante er gerade steht (das naechste zu seiner Mitte); null = keins. */
    private BlockPos supportCell(BlockPos feet) {
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        Vec3d pos = env.pos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos n = feet.add(dx, 0, dz);
                if (dx == 0 && dz == 0 || !open(n) || !open(n.up()) || !floorSolid(n)) continue;
                double d = Vec3d.ofBottomCenter(n).squaredDistanceTo(pos);
                if (d < bestD && d < 1.5 * 1.5) {
                    best = n;
                    bestD = d;
                }
            }
        }
        return best;
    }

    /**
     * Ein Nachbarfeld (auch schraeg), in das er hineinlaufen koennte, ohne Boden: darunter Lava oder mehr als
     * {@link #EDGE_DROP} Bloecke frei.
     */
    private boolean dangerousDropNear(BlockPos feet) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos n = feet.add(dx, 0, dz);
                if (!open(n) || env.fluid(n) || floorSolid(n)) continue;
                for (int k = 1; ; k++) {
                    BlockPos c = n.down(k);
                    if (env.lava(c)) return true;
                    if (solid(c)) break;
                    if (k > EDGE_DROP) return true;
                }
            }
        }
        return false;
    }

    /** Tasten zum Feld hin, relativ zum aktuellen Blick (der Kopf kann dabei woanders hinschauen); Sprint geradeaus. */
    private void steer(BlockPos next) {
        Vec3d goal = Vec3d.ofBottomCenter(next), pos = env.pos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        double rad = Math.toRadians(env.yaw());
        double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -Math.cos(rad), rz = -Math.sin(rad);
        double along = dx * fx + dz * fz, side = dx * rx + dz * rz;
        env.press(TunnelEnv.Key.FORWARD, along > 0.1);
        env.press(TunnelEnv.Key.BACK, along < -0.1);
        env.press(TunnelEnv.Key.RIGHT, side > 0.1);
        env.press(TunnelEnv.Key.LEFT, side < -0.1);
        int rise = next.getY() - standPos().getY();
        boolean up = rise > 0;
        // Neben einem Loch mit Lava darunter oder tiefem Absturz: schleichen (faellt nicht ueber die Kante), nicht springen
        // (auch neben dem Zielfeld: mit Schwung geht es leicht ein Feld zu weit)
        // Nicht, wenn das Zielfeld selbst keinen Boden hat (geplanter Sprung hinunter) - Schleichen wuerde ihn festhalten
        boolean edge = rise >= 0 && env.onGround() && floorSolid(next)
            && (dangerousDropNear(standPos()) || dangerousDropNear(next));
        if (edge || edgeSneak) env.press(TunnelEnv.Key.SNEAK, edge);
        edgeSneak = edge;
        // Abwaerts nie springen oder sprinten: mit Schwung geht es ueber die Stufe hinaus (dahinter kann eine Grube sein)
        env.press(TunnelEnv.Key.JUMP, env.onGround() && (up && Math.hypot(dx, dz) < 1.3 || rise == 0 && !edge && env.horizontalCollision()));
        env.press(TunnelEnv.Key.SPRINT, along > 0.5 && Math.abs(side) < 0.3 && rise == 0 && !edge && env.food() > 6);
    }

    /** Der Block liegt im Weg der naechsten Felder (wird ohnehin gleich abgebaut). */
    private boolean plannedDig(BlockPos b) {
        BlockPos from = standPos();
        int k = 0;
        for (BlockPos cell : path) {
            if (k++ >= DIG_AHEAD) break;
            for (BlockPos c : clearance(from, cell)) if (c.equals(b)) return true;
            from = cell;
        }
        return false;
    }

    /** Der Block ist Boden unter dem eigenen Platz oder unter den naechsten Feldern des Weges. */
    private boolean pathFloor(BlockPos b, BlockPos feet) {
        if (b.equals(feet.down())) return true;
        int k = 0;
        for (BlockPos cell : path) {
            if (k++ > DIG_AHEAD) break;
            if (b.equals(cell.down())) return true;
        }
        return false;
    }

    /** Weg aufgeben - das Ziel (Debris oder Drop) erst spaeter wieder ansteuern. */
    private void dropPath(String reason) {
        pathDropped(reason, path.peekFirst());
        if (pathFor != null) debrisLater.put(pathFor, env.millis() + RETRY_MS);
        if (pathItem != null) itemLater.put(pathItem.id(), env.millis() + RETRY_MS);
        path.clear();
        pathFor = null;
        pathItem = null;
        walkStuck = 0;
        releaseMovement();
    }

    private boolean reached(BlockPos cell) {
        Vec3d c = Vec3d.ofBottomCenter(cell), p = env.pos();
        return Math.hypot(c.x - p.x, c.z - p.z) < 0.3 && Math.abs(p.y - cell.getY()) < 0.6;
    }

    // ------------------------------------------------------------------ Abbauen

    private void countGround() {
        groundTicks = env.onGround() ? Math.min(groundTicks + 1, 1000) : 0;
    }

    /**
     * Statt des geplanten Ziels den Block im Fadenkreuz nehmen. War der schon einmal abgebaut und ist wieder da, hat der
     * Server ihn zurueckgesetzt: das zaehlt als Fehlversuch fuer diesen Block (sonst endlos: Ziel - Block davor - Ziel).
     */
    private void retarget(BlockPos in) {
        if (mined.remove(in)) {
            serverReset(in);
            failed(in);
            return;
        }
        target = in;
        targetDebris = isDebris(in);
        clearExposureSnapshot();
        targetTicks = 0;
        aimTicks = 1; // liegt schon im Fadenkreuz
    }

    private void startMining(BlockPos b) {
        // Schon einmal abgebaut und wieder da: der Server hat ihn zurueckgesetzt - Fehlversuch
        if (mined.remove(b)) {
            serverReset(b);
            failed(b.toImmutable());
            return;
        }
        target = b.toImmutable();
        clearExposureSnapshot();
        targetDebris = isDebris(target);
        diagnosticAt("block_target", target, Map.of("debris", targetDebris));
        walking = false;
        targetTicks = 0;
        blockedTicks = 0;
        aimTicks = 0;
        retargeted = false;
    }

    private void mineTick(BlockPos feet) {
        // Im Laufen: weiter Richtung naechstes Feld, solange es frei ist - sonst stehen
        while (!path.isEmpty() && reached(path.peekFirst())) walked.add(path.removeFirst());
        BlockPos next = path.peekFirst();
        if (walking && next != null && cellClear(feet, next)) steer(next);
        else releaseMovement();
        if (open(target)) {
            brokeTarget(feet);
            return;
        }
        // Jetzt (neu aufgedeckt) Lava daneben: sofort aufhoeren (Debris nur, wenn er das Loch nicht zusetzen kann)
        if (targetDebris ? !debrisDiggable(target, null) : !digSafe(target, null)) {
            env.cancelBreaking();
            if (targetDebris) targetDropped(target, "liquid_revealed_next_to_it", true);
            avoid(target);
            target = null;
            dropPath("target_unsafe");
            return;
        }
        // Liegt (noch) unter den eigenen Fuessen: erst weitergehen, der Weg bleibt. Debris an Lava: nur, wenn er das Loch
        // von hier aus zusetzen kann
        BlockPos sealHere = targetDebris && !env.breaking() ? sealCellFor(target) : null;
        if (sealHere != null && !canSealFrom(env.eyePos(), sealHere, target)) {
            // Nicht jeden Tick neu: spaeter nochmal von einem anderen Stand, nach BLOCK_FAILS lassen
            boolean last = fails.merge(target, 1, Integer::sum) >= BLOCK_FAILS;
            targetDropped(target, "cannot_seal_from_here", last);
            if (last) avoid(target);
            else debrisLater.put(target, env.millis() + RETRY_MS);
            env.cancelBreaking();
            target = null;
            return;
        }
        if (targetDebris ? !debrisDiggable(target, feet) : !digSafe(target, feet)) {
            env.cancelBreaking();
            target = null;
            return;
        }
        env.lookAt(aimPoint(target));
        BlockHitResult hit = env.crosshair();
        if (hit == null || !hit.getBlockPos().equals(target)) {
            aimTicks = 0;
            if (!env.aligned(AIM_TOLERANCE)) {
                if (++blockedTicks > 60) giveUp(target); // kommt nie hin
                return;
            }
            BlockPos in = hit == null ? null : hit.getBlockPos().toImmutable();
            // Schaut schon auf einen Block, der ohnehin weg muss: den zuerst (kein Warten aufs genaue Zielen)
            if (in != null && !open(in) && plannedDig(in) && digSafe(in, feet)) {
                retarget(in);
                return;
            }
            // Ein Block davor (Kante, Nische, Stufe ueber dem Weg) verdeckt das Ziel: den zuerst - sonst zielt er immer
            // wieder vergeblich. Beim Debris nur einmal; nie den Boden unter dem Weg.
            if (in != null && (plannedDig(target) || !retargeted) && in.getManhattanDistance(target) <= 3 && !open(in)
                && digSafe(in, feet) && !pathFloor(in, feet)) {
                retargeted = true;
                retarget(in);
                return;
            }
            if (++blockedTicks > 20) {
                // Verdeckt von einem Block, der nicht weg darf (Kies darueber, Lava daneben): von hier aus nie zu
                // treffen - nicht 5x vergeblich zielen, sondern gleich einen anderen Weg
                if (in != null && !open(in) && !digSafe(in, feet)) unreachable(target);
                else giveUp(target);
            }
            return;
        }
        // Erst muss der Server den Blick haben - hat er ihn schon (letztes Bewegungspaket trifft den Block), sofort los
        BlockHitResult sent = serverLook();
        boolean serverHas = sent != null && sent.getBlockPos().equals(target);
        if (++aimTicks < 2 && !serverHas) return;
        if (serverHas) hit = sent;
        boolean allowArea = host.areaEnabled() && safeArea(target, feet, hit.getSide().getAxis());
        if (!betterHotbarTool(target) && !host.selectTool(target, allowArea)) {
            diagnostics.work("missing_usable_tool");
            env.cancelBreaking();
            unreachable(target);
            return;
        }
        Direction.Axis axis = allowArea && env.holdingAreaTool() ? hit.getSide().getAxis() : null;
        if (!target.equals(exposureTarget) || axis != attemptedAreaAxis) captureExposure(axis);
        diagnostics.work(targetDebris ? "ore" : "mining");
        // Gerade gelandet: kurz stehen, sonst rechnet der Server noch mit "in der Luft" und setzt den Block zurueck
        if (env.onGround() && groundTicks < LAND_SETTLE && !env.breaking()) return;
        float delta = env.breakDelta(target);
        int expected = delta > 0 ? (int) Math.ceil(1 / delta) : 600;
        if (++targetTicks > expected * 3 / 2 + 40) {
            giveUp(target);
            return;
        }
        env.breakStep(target, hit.getSide());
        if (open(target)) brokeTarget(standPos());
    }

    /** Prüft die volle 3×3-Fläche, bevor der Farmer eine Flächenhacke auswählt. */
    private boolean safeArea(BlockPos center, BlockPos feet, Direction.Axis axis) {
        boolean shaft = axis == Direction.Axis.Y && center.equals(shaftDig);
        return AncientMiningPlan.safeArea(center, axis, block -> {
            if (!env.loadedChunk(block.getX() >> 4, block.getZ() >> 4)) return rejectArea("unloaded", block);
            if (hurts(block)) return rejectArea("hazard", block);
            if (block.getY() < feet.getY()) {
                if (!shaft || (!block.equals(center) && !floorSolid(block))) return rejectArea("below_feet", block);
            }
            if (open(block)) return true;
            boolean plannedShaft = shaft && block.equals(center);
            if (!plannedShaft && pathFloor(block, feet)) return rejectArea("path_floor", block);
            return digSafe(block, shaft ? null : feet) || rejectArea("unsafe_neighbor", block);
        });
    }

    private boolean rejectArea(String reason, BlockPos block) {
        diagnosticAt("area_rejected", block, Map.of("reason", reason));
        return false;
    }

    /**
     * Seelensand, Kies & Co. gehen mit der Spitzhacke sehr langsam: liegt eine Schaufel (o. ae.) in der Schnellleiste,
     * die den Block deutlich schneller abbaut, die nehmen. true = genommen.
     */
    private boolean betterHotbarTool(BlockPos b) {
        int best = env.fasterHotbarToolSlot(b);
        if (best < 0) return false;
        if (env.selectedSlot() != best) env.selectSlot(best);
        return true;
    }

    /** Was der Server sieht: Strahl mit dem zuletzt gesendeten Blick. */
    private BlockHitResult serverLook() {
        return env.serverLook();
    }

    /**
     * Wohin schauen, um {@code b} abzubauen: der sichtbare Punkt auf einer zugewandten Seite, der dem jetzigen Blick am
     * naechsten liegt (nicht stur die Mitte) - so dreht der Kopf viel weniger und trifft frueher. Sieht er keinen: Mitte.
     */
    private Vec3d aimPoint(BlockPos b) {
        // Einmal pro Block festlegen (alle paar Ticks pruefen, ob noch sichtbar) - ein Punkt, der jedem Tick dem Blick
        // nachlaeuft, landet auf der Kante, und das Fadenkreuz springt zwischen Block und dem dahinter
        if (b.equals(aimFor) && aimAt != null && (++aimAge % 5 != 0 || sees(aimAt, b))) return aimAt;
        aimFor = b.toImmutable();
        aimAge = 0;
        aimAt = findAim(b);
        return aimAt;
    }

    private boolean sees(Vec3d pt, BlockPos b) {
        Vec3d eye = env.eyePos();
        if (eye.distanceTo(pt) > env.reach() - 0.2) return false;
        BlockHitResult hit = env.raycast(eye, pt.add(pt.subtract(eye).normalize().multiply(0.05)));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(b);
    }

    private Vec3d findAim(BlockPos b) {
        Vec3d eye = env.eyePos(), look = env.rotationVector();
        double reach = env.reach() - 0.2;
        Vec3d best = null;
        double bestDot = -2;
        for (Direction side : Direction.values()) {
            Vec3d center = Vec3d.ofCenter(b).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            Vec3d normal = Vec3d.of(side.getVector());
            if (eye.subtract(center).dotProduct(normal) <= 0) continue; // abgewandt
            for (double u : AIM_GRID) {
                for (double v : AIM_GRID) {
                    Vec3d pt = facePoint(center, side, u, v);
                    if (eye.distanceTo(pt) > reach) continue;
                    Vec3d dir = pt.subtract(eye).normalize();
                    // Nah am jetzigen Blick, aber nicht flach ueber eine Seite streifen (sonst rutscht der Strahl ab)
                    double incidence = -dir.dotProduct(normal);
                    if (incidence < 0.2) continue;
                    double dot = dir.dotProduct(look) + 0.15 * incidence;
                    if (dot <= bestDot) continue;
                    BlockHitResult hit = env.raycast(eye, pt.add(pt.subtract(eye).normalize().multiply(0.05)));
                    if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(b)) {
                        best = pt;
                        bestDot = dot;
                    }
                }
            }
        }
        return best == null ? Vec3d.ofCenter(b) : best;
    }

    /** Block weg: merken und - wenn ein Weg laeuft - im selben Tick den naechsten anfangen (kein leerer Tick). */
    private void brokeTarget(BlockPos feet) {
        // Nur echter Fortschritt setzt den Waechter zurueck - ein Block, den der Server immer wieder zuruecksetzt, nicht
        if (mined.add(target)) {
            stillTicks = 0;
            resetWatch.broke(env.millis(), target);
        }
        if (target.equals(shaftDig)) shaftDig = null;
        revealAround(target);
        boolean area = attemptedAreaAxis != null;
        if (!targetExposure.isEmpty()) {
            MiningWork work = targetDebris ? MiningWork.ORE : target.getY() < feet.getY() ? MiningWork.HEIGHT
                : approachSpot != null ? MiningWork.SPOT_ACCESS : frontier != null ? MiningWork.ACCESS
                : shiftLeft > 0 ? MiningWork.SIDE : MiningWork.MAIN;
            pendingExposure.addLast(new PendingExposure(targetExposure, workingSpot != null ? workingSpot : approachSpot,
                work, env.nanos() + EXPOSURE_CONFIRM_NANOS));
        }
        if (area) waitForAreaUntil = env.nanos() + AncientMiningPlan.areaWaitNanos(env.ping());
        diagnosticAt("block_finished", target, Map.of("block", targetBlockId, "debris", targetDebris, "area", area,
            "wall_branch", shiftLeft > 0, "mining_ticks", targetTicks, "aim_ticks", aimTicks));
        clearExposureSnapshot();
        if (targetDebris) {
            debrisBroken++;
            // Lava daneben/darueber: Drop holen, dann das Loch zusetzen, bevor sie zu ihm fliesst. Lava nur darunter:
            // sofort einen Block hinein - sonst schwimmt der Drop dort, einen Block zu tief zum Aufheben
            BlockPos seal = sealCellFor(target);
            if (seal != null && host.buildSlot() >= 0) {
                sealCell = seal;
                sealWait = seal.equals(target);
                sealTicks = 0;
                aimTicks = 0;
            }
            // Debris weg: zuerst den Drop holen (faellt er runter, hinterher) - nicht weitergraben
            lastDebrisBreak = target;
            collectUntil = env.millis() + 4000;
            target = null;
            walking = false;
            path.clear();
            pathFor = null;
            releaseMovement();
            return;
        }
        target = null;
        walking = false;
        if (!area && !path.isEmpty()) {
            followPath(feet);
            if (target != null) env.lookAt(aimPoint(target));
        }
    }

    /** Fuer den Schritt {@code from} -> {@code to} ist nichts mehr im Weg. */
    private boolean cellClear(BlockPos from, BlockPos to) {
        if (Math.abs(to.getX() - from.getX()) + Math.abs(to.getZ() - from.getZ()) != 1) return false;
        for (BlockPos c : clearance(from, to)) if (!open(c)) return false;
        return true;
    }

    /** Ziel von hier aus nicht zu treffen: meiden und neu planen (zaehlt nicht als geschuetzter Block). */
    private void unreachable(BlockPos b) {
        env.cancelBreaking();
        target = null;
        // Debris nur von hier nicht zu treffen: spaeter von einem anderen Platz aus nochmal, nicht fuer immer meiden
        if (isDebris(b) && fails.merge(b.toImmutable(), 1, Integer::sum) < DEBRIS_FAILS) {
            targetDropped(b, "cannot_hit_from_here", false);
            debrisLater.put(b.toImmutable(), env.millis() + RETRY_MS);
        } else {
            if (isDebris(b)) targetDropped(b, "cannot_hit_from_here", true);
            avoid(b.toImmutable());
        }
        if (b.equals(shaftDig)) shaftDig = null;
        dropPath("target_unreachable");
        host.info(String.format("Block bei %d %d %d von hier nicht zu treffen - anderer Weg.", b.getX(), b.getY(), b.getZ()));
    }

    private void giveUp(BlockPos b) {
        failed(b);
    }

    /**
     * Ein Block ging nach einem Versuch nicht kaputt (zu lange, nicht zu treffen, oder der Server hat ihn
     * zurueckgesetzt): beim ersten Mal 0,7 s Pause und nochmal (der Weg bleibt), beim zweiten Mal den Block meiden und
     * in eine andere Richtung weiter. Debris wird nie aufgegeben - nur spaeter nochmal.
     */
    private void failed(BlockPos b) {
        env.cancelBreaking();
        target = null;
        releaseMovement();
        int n = fails.merge(b, 1, Integer::sum);
        if (n < BLOCK_FAILS) {
            pause = RETRY_PAUSE;
            host.info(String.format("Block bei %d %d %d nicht abgebaut (Versuch %d/%d) - 0,7 s Pause, dann nochmal.",
                b.getX(), b.getY(), b.getZ(), n, BLOCK_FAILS));
            return;
        }
        path.clear();
        if (isDebris(b)) {
            if (n < DEBRIS_FAILS) {
                // Debris nicht aufgeben: gleich anderes erledigen und es danach (anderer Weg, anderer Platz) nochmal
                targetDropped(b, "not_broken", false);
                debrisLater.put(b.toImmutable(), env.millis() + RETRY_MS);
                host.info(String.format("Debris bei %d %d %d %d-mal nicht abgebaut - gleich nochmal von woanders.", b.getX(), b.getY(), b.getZ(), n));
                return;
            }
            host.info(String.format("Debris bei %d %d %d %d-mal nicht abgebaut - lasse es.", b.getX(), b.getY(), b.getZ(), n));
            targetDropped(b, "not_broken", true);
            avoid(b.toImmutable()); // nicht ewig versuchen (z. B. geschuetzt)
            return;
        }
        host.info(String.format("Block bei %d %d %d %d-mal nicht abgebaut - lasse ihn.", b.getX(), b.getY(), b.getZ(), BLOCK_FAILS));
        avoidBlock(b);
        if (b.equals(shaftDig)) {
            shaftDig = null;
            return; // Schacht geht nicht weiter - die Treppe nimmt einen anderen Weg
        }
        if (lane != null) {
            walked.add(standPos().offset(lane));
            lane = lane.rotateYClockwise();
        }
        host.info("Block laesst sich nicht abbauen - andere Richtung.");
    }

    private void avoidBlock(BlockPos b) {
        avoid(b);
    }

    /** Block meiden (fuer {@link #AVOID_MS}); true = war noch nicht gemieden. */
    private boolean avoid(BlockPos b) {
        Long old = avoid.put(b.toImmutable(), env.millis() + AVOID_MS);
        return old == null || old <= env.millis();
    }

    private boolean avoiding(BlockPos b) {
        Long until = avoid.get(b);
        if (until == null) return false;
        if (until > env.millis()) return true;
        avoid.remove(b);
        return false;
    }

    /** Ein schon abgebauter Block ist wieder da: der Server hat ihn zurueckgesetzt. */
    private void serverReset(BlockPos b) {
        resetWatch.reset(env.millis(), b);
        if (diagnostics.recording() && throttled("server_reset")) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("block", env.blockId(b));
            fields.put("resets_3min", resetWatch.resets());
            diagnostics.position(fields, "position", b);
            diagnostics.event("server_reset", fields);
        }
    }

    private boolean inReach(BlockPos b) {
        return env.eyePos().distanceTo(Vec3d.ofCenter(b)) <= env.reach() - 0.3;
    }

    /**
     * Darf weg: nicht zu hart (Debris schon), kein Behaelter/Spawner, nichts unter den eigenen Fuessen, kein Kies
     * darueber - und an keiner Seite Fluessigkeit (sonst laeuft Lava in den Tunnel).
     */
    private boolean digSafe(BlockPos b, BlockPos feet) {
        if (avoiding(b)) return false;
        float h = env.hardness(b);
        if (h < 0 || h > MAX_HARDNESS && !env.debris(b) || env.blockEntity(b)) return false;
        if (env.fluid(b)) return false;
        if (feet != null && b.getX() == feet.getX() && b.getZ() == feet.getZ() && b.getY() < feet.getY() && !b.equals(shaftDig)) return false;
        if (fallsOn(b)) return false;
        for (Direction d : Direction.values()) {
            if (env.fluid(b.offset(d))) return false;
        }
        return true;
    }

    /**
     * Debris abbauen? Wie {@link #digSafe}, aber Kies darueber ist egal (er steht nie darunter, siehe {@link #stands})
     * und Lava/Wasser seitlich oder darueber auch - wenn er danach das Loch zusetzen kann. Lava darunter steigt nicht.
     */
    private boolean debrisDiggable(BlockPos d, BlockPos feet) {
        if (digSafe(d, feet)) return true;
        if (avoiding(d) || !env.debris(d) || env.fluid(d) || env.blockEntity(d)) return false;
        if (feet != null && d.getX() == feet.getX() && d.getZ() == feet.getZ() && d.getY() < feet.getY()) return false;
        // Lava darunter steigt nicht, nimmt aber den Drop: auch dann Bloecke zum Zusetzen noetig
        return !needsSeal(d) && !env.fluid(d.down()) || host.buildSlot() >= 0;
    }

    /** Fluessigkeit seitlich oder darueber: fliesst nach dem Abbau ins Loch und weiter. */
    private boolean needsSeal(BlockPos d) {
        for (Direction dir : Direction.values()) {
            if (dir != Direction.DOWN && env.fluid(d.offset(dir))) return true;
        }
        return false;
    }

    /**
     * Nach dem Abbau von Debris an Lava: stehen bleiben, bis der Drop aufgehoben ist (hoechstens {@link #SEAL_WAIT}),
     * dabei schon auf eine Setzflaeche im Loch zielen, dann einen Block hineinsetzen. Geht das nicht, zurueckweichen.
     * @return true, solange er damit beschaeftigt ist
     */
    private boolean sealTick(BlockPos feet) {
        BlockPos c = sealCell;
        sealTicks++;
        releaseMovement();
        if (!open(c) && !env.fluid(c)) {
            sealCell = null; // schon zu (Kies nachgerutscht, Block gesetzt)
            return false;
        }
        int slot = host.buildSlot();
        Vec3d aim = slot >= 0 ? visibleFace(c, true) : null;
        if (aim != null && sealTicks <= SEAL_LIMIT) {
            if (env.selectedSlot() != slot) env.selectSlot(slot);
            BlockHitResult hit = env.crosshair();
            boolean onFace = hit != null && hit.getBlockPos().offset(hit.getSide()).equals(c) && solid(hit.getBlockPos());
            if (!onFace) {
                aimTicks = 0;
                env.lookAt(aim);
                return true;
            }
            // Drop noch nicht aufgehoben und die Lava noch nicht im Loch: warten (er zielt schon)
            if (sealWait && looseDebris() && sealTicks < SEAL_WAIT && !env.fluid(c)) return true;
            if (++aimTicks >= 2 && env.place(hit)) {
                aimTicks = 0;
                sealCell = null;
                diagnosticAt("debris_sealed", c, Map.of("ticks", sealTicks));
                return true;
            }
            return true;
        }
        // Keine Setzflaeche (oder keine Bloecke): weg vom Loch, die Lava-Flucht faengt den Rest ab
        sealCell = null;
        diagnosticAt("debris_seal_failed", c, Map.of("ticks", sealTicks, "blocks", slot >= 0));
        Direction away = Direction.getFacing(feet.getX() - c.getX(), 0, feet.getZ() - c.getZ());
        List<BlockPos> back = new ArrayList<>();
        BlockPos at = feet;
        for (int i = 0; i < 3 && away.getAxis() != Direction.Axis.Y; i++) {
            BlockPos n = at.offset(away);
            if (edge(at, n, false) != 0) break;
            back.add(n);
            at = n;
        }
        if (!back.isEmpty()) setPath(back, "retreat");
        return !back.isEmpty();
    }

    /** Ueber {@code b} liegt Kies/Sand, der nachrutschen wuerde - nur echter (an Luft), im Gestein zeigt der Anti-Xray falsche. */
    private boolean fallsOn(BlockPos b) {
        BlockPos up = b.up();
        return env.falling(up) && exposed(up);
    }

    /** Grenzt an Luft oder Fluessigkeit - nur solche Bloecke zeigt der Server echt. */
    private boolean exposed(BlockPos p) {
        for (Direction d : Direction.values()) if (seeThrough(p.offset(d))) return true;
        return false;
    }

    /** Begehbar: keine Kollision, keine Fluessigkeit. */
    private boolean open(BlockPos p) {
        return !env.collides(p) && !env.fluid(p);
    }

    /**
     * Tut weh - Lava und Feuer immer (die sind echt); Magma nur, wenn es an Luft grenzt: im festen Gestein zeigt der
     * Anti-Xray falsche Bloecke, darunter Magma - wird dort gegraben, zeigt der Server den echten Block.
     */
    private boolean hurts(BlockPos p) {
        if (!env.hazard(p)) return false;
        return !env.magma(p) || exposed(p);
    }

    private void clearExposureSnapshot() {
        exposureTarget = null;
        targetExposure = Map.of();
        attemptedAreaAxis = null;
    }

    private void captureExposure(Direction.Axis axis) {
        exposureTarget = target;
        attemptedAreaAxis = axis;
        targetBlockId = env.blockId(target);
        var openings = new LinkedHashMap<BlockPos, LongOpenHashSet>();
        java.util.function.Predicate<BlockPos> capture = block -> {
            var hidden = AncientCoverage.hiddenBefore(block, this::openAt, this::hiddenRock);
            if (!hidden.isEmpty()) openings.put(block, hidden);
            return true;
        };
        if (axis == null) capture.test(target);
        else AncientMiningPlan.safeArea(target, axis, capture);
        targetExposure = openings;
    }

    private boolean hiddenRock(long key) {
        BlockPos block = exposurePos.set(BlockPos.unpackLongX(key), BlockPos.unpackLongY(key), BlockPos.unpackLongZ(key));
        return !countedExposure.contains(key) && env.loadedChunk(block.getX() >> 4, block.getZ() >> 4)
            && coverageUseful(block) && !AncientCoverage.visibleFrom(block, this::openAt);
    }

    void settleExposure() {
        if (!env.ready()) return;
        long now = env.nanos();
        while (!pendingExposure.isEmpty() && pendingExposure.peekFirst().confirmAfter() <= now) {
            var shot = pendingExposure.removeFirst();
            int added = 0;
            for (var entry : shot.openings().entrySet()) {
                added += AncientCoverage.confirmExposure(entry.getKey(), entry.getValue(), this::openAt,
                    key -> coverageUseful(
                        exposurePos.set(BlockPos.unpackLongX(key), BlockPos.unpackLongY(key), BlockPos.unpackLongZ(key))),
                    key -> {
                        if (!countedExposure.add(key)) return false;
                        if (shot.spot() != null && AncientMiningPlan.containsBlock(shot.spot(), exposurePos)) rockRevealedInSpot++;
                        return true;
                    });
            }
            rockRevealed += added;
            if (added > 0) coverageByWork.merge(shot.work(), (long) added, Long::sum);
        }
    }

    void acknowledgePickup(int amount) {
        if (lastDebrisBreak != null) {
            diagnosticAt("ore_pickup_confirmed", lastDebrisBreak, Map.of("items", amount));
            lastDebrisBreak = null;
            collectUntil = 0;
        }
    }

    /** Wie {@link AncientCoverage#useful}: mit der Spitzhacke abbaubar, keine Fluessigkeit, nicht zu hart (Debris schon). */
    private boolean coverageUseful(BlockPos p) {
        if (!env.pickaxeMineable(p) || env.fluid(p)) return false;
        float h = env.hardness(p);
        return h >= 0 && h <= AncientCoverage.MAX_HARDNESS || env.debris(p);
    }

    private boolean visibleWithOneBlockCover(BlockPos ore) {
        return AncientCoverage.revealedFrom(ore, this::openAt);
    }

    private boolean openAt(long position) {
        openingPos.set(BlockPos.unpackLongX(position), BlockPos.unpackLongY(position), BlockPos.unpackLongZ(position));
        return env.loadedChunk(openingPos.getX() >> 4, openingPos.getZ() >> 4) && open(openingPos);
    }

    /** Nur fuer den Simulator: was der letzte Erz-Scan gefunden hat. */
    List<BlockPos> scannedDebris() {
        return seen;
    }

    /** Nur fuer den Simulator-Mitschnitt: der innere Zustand in einer Zeile. */
    String debugState() {
        return String.format(Locale.ROOT, "kind=%s next=%s len=%d target=%s%s bridge=%s/%s still=%d frontier=%s shaft=%s seal=%s",
            pathKind, path.isEmpty() ? "-" : path.peekFirst().toShortString(), path.size(),
            target == null ? "-" : target.toShortString(), targetDebris ? "(D)" : "", bridge == null ? "-" : bridge.toShortString(),
            bridgeDir, stillTicks, frontier == null ? "-" : frontier.toShortString(), shaftDig == null ? "-" : shaftDig.toShortString(),
            sealCell == null ? "-" : sealCell.toShortString());
    }

    long revealedRock() {
        return rockRevealed;
    }

    long revealedRockInSpot() {
        return rockRevealedInSpot;
    }

    void addDiagnosticState(Map<String, Object> fields) {
        fields.put("path_steps", path.size());
        fields.put("ore_candidates", seen.size());
        fields.put("revealed_rock", rockRevealed);
        fields.put("revealed_rock_in_spot", rockRevealedInSpot);
        if (diagnostics.recording()) fields.put("revealed_by_work", diagnosticCoverage());
        fields.put("in_spot", workingSpot != null);
        fields.put("heading_to_spot", approachSpot != null);
        fields.put("target_age", targetTicks);
        fields.put("still_ticks", stillTicks);
        fields.put("lava_ticks", lavaTicks);
        if (target != null) fields.put("target_is_debris", targetDebris);
        diagnostics.position(fields, "target", target);
    }

    void addDiagnosticMotion(Map<String, Object> fields) {
        fields.put("walk_stuck_ticks", walkStuck);
        fields.put("aim_blocked_ticks", blockedTicks);
        fields.put("mining_target_active", target != null);
        BlockPos waypoint = path.peekFirst();
        if (waypoint != null) {
            Vec3d delta = Vec3d.ofBottomCenter(waypoint).subtract(env.pos());
            fields.put("waypoint_distance", AncientFarmerMotion.rounded(delta.length()));
            fields.put("waypoint_height_delta", AncientFarmerMotion.rounded(delta.y));
            if (delta.horizontalLengthSquared() > 0.0001) {
                double heading = Math.toDegrees(Math.atan2(-delta.x, delta.z));
                fields.put("waypoint_yaw", AncientFarmerMotion.rounded(heading));
                fields.put("waypoint_yaw_error",
                    AncientFarmerMotion.rounded(AncientFarmerMotion.angleDelta(heading, env.yaw())));
            }
            diagnostics.position(fields, "waypoint", waypoint);
        }
    }

    Map<String, Long> diagnosticCoverage() {
        var breakdown = new LinkedHashMap<String, Long>();
        for (var entry : coverageByWork.entrySet()) breakdown.put(entry.getKey().name(), entry.getValue());
        return breakdown;
    }

    /**
     * Arbeits-Waechter hat ausgeloest. Stufe 1: oertlichen Plan verwerfen (Weg, Ziel, Streifen, Brücke) - die Erinnerung,
     * wo er schon war, bleibt. Stufe 2: nur aufzeichnen, der Aufrufer geht weg.
     */
    private void workStall(BlockPos feet, int stage) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("stage", stage);
        fields.put("path_kind", pathKind);
        fields.put("path_steps", path.size());
        fields.put("target", target != null);
        fields.put("bridge", bridge != null);
        fields.put("still_ticks", stillTicks);
        fields.put("turns", turns);
        fields.put("walked", walked.size());
        fields.put("avoid", avoid.size());
        fields.put("in_spot", workingSpot != null);
        fields.put("on_ground", env.onGround());
        fields.put("standing_on", env.blockId(feet.down()));
        fields.put("below_tunnel", tunnelYSeen != Integer.MIN_VALUE && feet.getY() < tunnelYSeen);
        diagnosticAt("work_stall", feet, fields);
        host.info(stage == 1 ? "Komme seit 2 min nicht voran - verwerfe den Plan hier und schaue neu."
            : "Komme hier auch danach nicht voran - an eine andere Stelle.");
        if (stage != 1) return;
        env.cancelBreaking();
        if (pathFor != null) debrisLater.put(pathFor, env.millis() + RETRY_MS);
        target = null;
        bridge = null;
        path.clear();
        pathFor = null;
        pathItem = null;
        frontier = null;
        shiftLeft = 0;
        laneStart = null;
        lane = null;
        stillTicks = 0;
        env.press(TunnelEnv.Key.SNEAK, false);
        releaseMovement();
    }

    /** Ein Weg wird verworfen (gedrosselt: je Grund hoechstens einmal pro Sekunde, Wiederholungen mitgezaehlt). */
    private void pathDropped(String reason, BlockPos first) {
        if (first != null && !reason.endsWith("_gone") && !reason.equals("debris_out_of_range")) noteStepDrop(first, reason);
        if (!diagnostics.recording() || !throttled("path_dropped:" + reason)) return;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("reason", reason);
        fields.put("path_kind", pathKind);
        fields.put("path_steps", path.size());
        fields.put("repeats", throttle.get("path_dropped:" + reason)[1]);
        throttle.get("path_dropped:" + reason)[1] = 0;
        if (first != null) {
            fields.put("first_block", env.blockId(first));
            fields.put("first_dy", first.getY() - env.blockPos().getY());
            diagnostics.position(fields, "first", first);
        }
        diagnostics.position(fields, "feet", env.blockPos());
        diagnostics.event("path_dropped", fields);
    }

    /** Derselbe erste Schritt zum zweiten Mal binnen 60 s verworfen: 2 min nicht mehr dorthin planen. */
    private void noteStepDrop(BlockPos first, String reason) {
        long now = env.millis();
        long[] d = stepDrops.computeIfAbsent(first.toImmutable(), k -> new long[] {0, 0});
        d[1] = now - d[0] <= 60_000 ? d[1] + 1 : 1;
        d[0] = now;
        if (d[1] < 2) return;
        d[1] = 0;
        noStep.put(first.toImmutable(), now + AVOID_MS);
        diagnosticAt("step_blocked", first, Map.of("reason", reason, "path_kind", pathKind));
    }

    private boolean stepBlocked(BlockPos to) {
        if (noStep.isEmpty()) return false;
        Long until = noStep.get(to);
        if (until == null) return false;
        if (until > env.millis()) return true;
        noStep.remove(to);
        return false;
    }

    /** Ein Debris-Ziel wird zurueckgestellt ({@code last} = false) oder aufgegeben ({@code last} = true). */
    private void targetDropped(BlockPos d, String reason, boolean last) {
        if (!diagnostics.recording()) return;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("reason", reason);
        fields.put("final", last);
        fields.put("fails", fails.getOrDefault(d, 0));
        fields.put("plans", plans.getOrDefault(d, 0));
        fields.put("block", env.blockId(d));
        fields.put("distance", Math.round(Math.sqrt(d.getSquaredDistance(env.blockPos())) * 10) / 10.0);
        diagnosticAt("target_dropped", d, fields);
    }

    /** true = dieses Ereignis jetzt schreiben; sonst nur mitzaehlen (hoechstens einmal je 20 Ticks). */
    private boolean throttled(String key) {
        int[] t = throttle.computeIfAbsent(key, k -> new int[] {Integer.MIN_VALUE / 2, 0});
        if (env.age() - t[0] < 20) {
            t[1]++;
            return false;
        }
        t[0] = env.age();
        return true;
    }

    private void diagnosticAt(String event, BlockPos point, Map<String, ?> values) {
        if (!diagnostics.recording()) return;
        Map<String, Object> fields = new LinkedHashMap<>(values);
        diagnostics.position(fields, "position", point);
        diagnostics.event(event, fields);
    }

    private void releaseMovement() {
        env.press(TunnelEnv.Key.FORWARD, false);
        env.press(TunnelEnv.Key.BACK, false);
        env.press(TunnelEnv.Key.LEFT, false);
        env.press(TunnelEnv.Key.RIGHT, false);
        env.press(TunnelEnv.Key.JUMP, false);
        env.press(TunnelEnv.Key.SPRINT, false);
        if (bridge == null) env.press(TunnelEnv.Key.SNEAK, false);
    }
}

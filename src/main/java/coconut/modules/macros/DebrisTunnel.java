package coconut.modules.macros;

import coconut.util.player.MacroScreens;
import coconut.util.player.SmoothLook;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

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
        boolean selectTool();
        /** Block zum Bruecken in der Schnellleiste, -1 = keiner. */
        int buildSlot();
        void info(String msg);
    }

    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    /** So weit (Chunks) schickt der Server echte Bloecke; Debris weiter weg zaehlt nicht. */
    private static final int TRUST_CHUNKS = 2;
    /** Debris-Suche: so weit hoch/runter vom Standort, so oft (Ticks). */
    private static final int SCAN_DY = 20;
    private static final int SCAN_EVERY = 10;
    /** Wegsuche: hoechstens so viele Felder je Ziel, so viele Ziele je Tick; ein Block, der weg muss, kostet so viel mehr. */
    private static final int ROUTE_NODES = 12000;
    private static final int ROUTES_PER_TICK = 2;
    /** Wegsuche: so weit ueber/unter Start und Ziel hinaus. */
    private static final int ROUTE_DY = 6;
    /** Kein Weg zu einem Debris/Drop: nicht aufgeben, nach so langer Zeit (ms) nochmal versuchen. */
    private static final long RETRY_MS = 15_000;
    /** Springen: so tief immer (kein Schaden), mit Totem in der Nebenhand bis so tief. */
    private static final int SAFE_DROP = 3;
    private static final int TOTEM_DROP = 40;
    private static final int DIG_COST = 2;
    /** Ein langsamer Block (siehe slowDig) zaehlt beim Wegeplanen wie so viele normale. */
    private static final int SLOW_DIG = 4;
    /** Haerter als das (Obsidian, Bedrock) wird nicht gegraben - Debris selbst schon. */
    private static final float MAX_HARDNESS = 10;
    /** Jeden Block hoechstens so oft versuchen (dazwischen 0,7 s Pause) - danach endgueltig meiden, auch Debris. */
    private static final int BLOCK_FAILS = 5;
    /** So viele gemiedene Bloecke (Server setzt sie zurueck): Gebiet geschuetzt - /rtp. */
    private static final int PROTECTED_LIMIT = 8;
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

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final SmoothLook head;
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
    private ItemEntity pathItem;
    /** Brueckenblock, der gerade gesetzt wird, und in welche Richtung; so viele hintereinander. */
    private BlockPos bridge;
    private Direction bridgeDir;
    private int bridgeTicks, bridged;
    private final Set<BlockPos> avoid = new HashSet<>();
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
    /** So oft schon einen Weg zu diesem Debris geplant - kommt er nie an, irgendwann lassen. */
    private final Map<BlockPos, Integer> plans = new HashMap<>();
    private final Map<Integer, Long> itemLater = new HashMap<>();
    private List<BlockPos> seen = List.of();
    private int avoided, turns, scanAge = SCAN_EVERY, walkStuck;
    private Vec3d lastPos;
    /** Fortschritts-Waechter: letzter Standblock und wie lange schon dort ohne abgebauten/gesetzten Block. */
    private BlockPos stillAt;
    private int stillTicks;
    /** Pause nach einem Fehlversuch; senkrechter Schacht: dieser Block unter den Fuessen darf weg. */
    private int pause;
    /** Lava: letzter sicherer Stand (dorthin zurueck) und das Ziel beim Rausschwimmen. */
    private BlockPos lastSafe, escapeTo;
    private int lavaTicks;
    /** Gerade Debris abgebaut: bis dahin (ms) erst den Drop einsammeln, bevor es weitergeht. */
    private long collectUntil;
    private boolean targetDebris;
    /** Runter auf Tunnelhoehe: tiefster erreichter Platz, wie lange schon nicht tiefer, wo zuletzt ein Weg gesucht wurde. */
    private int bestY = Integer.MAX_VALUE, downTicks;
    private long downNext;
    private BlockPos shaftDig;
    /** Zielpunkt fuer den Block, der gerade abgebaut wird. */
    private BlockPos aimFor;
    private Vec3d aimAt;
    private int aimAge;

    DebrisTunnel(SmoothLook head, Host host) {
        this.head = head;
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
        frontier = null;
        shiftLeft = 0;
        sweepSide = null;
        laneStart = null;
        fails.clear();
        debrisLater.clear();
        plans.clear();
        itemLater.clear();
        seen = List.of();
        avoided = 0;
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
    }

    /** Liegt noch Debris auf dem Boden, das er aufheben koennte? */
    boolean looseDebris() {
        if (mc.player == null) return false;
        BlockPos feet = mc.player.getBlockPos();
        return !mc.world.getEntitiesByClass(ItemEntity.class, new Box(feet).expand(ITEM_RANGE, ITEM_DY, ITEM_RANGE),
            e -> e.getStack().isOf(Items.ANCIENT_DEBRIS) && !later(itemLater, e.getId()) && e.getBlockStateAtPos().getFluidState().isEmpty()).isEmpty();
    }

    /** Nur einsammeln (vor einem /rtp): zum naechsten Debris-Drop laufen bzw. graben. */
    void collectOnly() {
        BlockPos feet = mc.player.getBlockPos();
        if (lavaEscape(feet)) return;
        if (target != null) {
            mineTick(feet);
            return;
        }
        if (!path.isEmpty() && pathItem != null && pathItem.isAlive()) {
            followPath(feet);
            return;
        }
        path.clear();
        releaseMovement();
        if (mc.player.isOnGround()) planToItem(feet);
    }

    /**
     * Ein Tick im Nether.
     * @param tunnelY Fusshoehe des Tunnels
     * @param radius so weit wird nach Debris geschaut (hoechstens 2 Chunks)
     * @return Grund fuer ein /rtp, sonst null
     */
    String tick(int tunnelY, int radius) {
        BlockPos feet = mc.player.getBlockPos();
        if (lavaEscape(feet)) return null;
        if (avoided >= PROTECTED_LIMIT) return "Der Server laesst hier nichts abbauen (geschuetzt?)";
        // Kommt nicht voran (plant und verwirft immer wieder dasselbe): diese Richtung lassen, andere nehmen
        if (mc.player.isOnGround() && !feet.equals(stillAt)) {
            stillAt = feet;
            stillTicks = 0;
            reveal(feet);
        } else if (!feet.equals(stillAt) && !mc.player.isOnGround() && mc.player.fallDistance > 2) {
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
        } else if (mc.player.isOnGround() && feet.getY() < bestY) {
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
            if (mc.player.isOnGround() && planToItem(feet)) return null;
            seen = scanDebris(feet, Math.min(radius, TRUST_CHUNKS * 16 + 8));
            if (!seen.isEmpty() && mc.player.isOnGround() && target == null && bridge == null && planToDebris(feet)) return null;
        }
        if (!path.isEmpty()) {
            if (pathFor != null && !isDebris(pathFor) || pathItem != null && !pathItem.isAlive()) {
                path.clear(); // Debris war falsch (Anti-ESP) oder schon weg, Drop aufgehoben
            } else {
                followPath(feet);
                return null;
            }
        }
        releaseMovement();
        if (!mc.player.isOnGround()) return null;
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
            seen = scanDebris(feet, Math.min(radius, TRUST_CHUNKS * 16 + 8));
        }
        if (planToItem(feet)) return null;
        // Drop des eben abgebauten Debris faellt noch / liegt gleich da: warten statt weggraben
        if (System.currentTimeMillis() < collectUntil && looseDebris()) return null;
        if (planToDebris(feet)) return null;
        return tunnelStep(feet, tunnelY);
    }

    // ------------------------------------------------------------------ Lava

    /**
     * In Lava gefallen: alles liegen lassen, springen (in Lava steigt man so auf) und zum naechsten sicheren Stand am
     * Ufer - am liebsten dahin, wo er zuletzt sicher stand. Die Totems halten ihn so lange am Leben.
     * @return true, solange er rausschwimmt
     */
    private boolean lavaEscape(BlockPos feet) {
        boolean inLava = mc.player.isInLava();
        // Erst fertig, wenn er wieder fest auf sicherem Boden steht - an der Oberflaeche taucht er sonst kurz auf und
        // wieder ein (dann liesse er jedes Mal los)
        if (!inLava && (lavaTicks == 0 || mc.player.isOnGround() && standable(feet))) {
            if (lavaTicks > 0) {
                escapeTo = null;
                releaseMovement();
                host.info("Aus der Lava raus.");
            }
            lavaTicks = 0;
            if (mc.player.isOnGround() && standable(feet)) lastSafe = feet;
            return false;
        }
        if (lavaTicks++ == 0) {
            host.info("In Lava gefallen - schwimme raus.");
            mc.interactionManager.cancelBlockBreaking();
            target = null;
            bridge = null;
            path.clear();
            pathFor = null;
            pathItem = null;
            escapeTo = null;
        }
        // Ziel alle paar Ticks neu waehlen (man treibt ab, der Rand ist erst im Schwimmen zu sehen)
        if (escapeTo == null || lavaTicks % 20 == 0 || !standable(escapeTo)) escapeTo = findEscape(feet);
        mc.options.sneakKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.jumpKey.setPressed(true);
        if (escapeTo == null) {
            mc.options.forwardKey.setPressed(false);
            return true;
        }
        Vec3d goal = Vec3d.ofBottomCenter(escapeTo), pos = mc.player.getEntityPos();
        head.look((float) Math.toDegrees(Math.atan2(-(goal.x - pos.x), goal.z - pos.z)), 0);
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
            for (Direction d : HORIZONTAL) if (mc.world.getFluidState(p.offset(d)).isIn(FluidTags.LAVA)) return false;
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
        return mc.world.getBlockState(b).isOf(Blocks.ANCIENT_DEBRIS);
    }

    /**
     * Alles Debris im Umkreis (hoechstens 2 Chunks weg) - das naechste zuerst. Der Anti-Xray zeigt falsche Bloecke
     * im Gestein, aber nie falsches Debris: jedes sichtbare ist echt, auch tief im Stein.
     */
    private List<BlockPos> scanDebris(BlockPos feet, int r) {
        List<BlockPos> out = new ArrayList<>();
        int pcx = feet.getX() >> 4, pcz = feet.getZ() >> 4;
        int minY = Math.max(mc.world.getBottomY(), feet.getY() - SCAN_DY);
        int maxY = Math.min(mc.world.getTopYInclusive(), feet.getY() + SCAN_DY);
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int x = feet.getX() - r; x <= feet.getX() + r; x++) {
            if (Math.abs((x >> 4) - pcx) > TRUST_CHUNKS) continue;
            for (int z = feet.getZ() - r; z <= feet.getZ() + r; z++) {
                if (Math.abs((z >> 4) - pcz) > TRUST_CHUNKS) continue;
                if (!mc.world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) continue;
                for (int y = minY; y <= maxY; y++) {
                    m.set(x, y, z);
                    if (!mc.world.getBlockState(m).isOf(Blocks.ANCIENT_DEBRIS) || avoid.contains(m) || later(debrisLater, m)) continue;
                    out.add(m.toImmutable());
                }
            }
        }
        out.sort(Comparator.comparingDouble(b -> b.getSquaredDistance(feet)));
        return out;
    }

    private boolean seeThrough(BlockPos p) {
        BlockState st = mc.world.getBlockState(p);
        return st.getCollisionShape(mc.world, p).isEmpty() || !st.getFluidState().isEmpty();
    }

    /** Hier stehend ist Debris {@code d} abzubauen: daneben auf Fuss- oder Kopfhoehe, schraeg darunter, oder darueber. */
    private Set<BlockPos> stands(BlockPos d) {
        Set<BlockPos> out = new LinkedHashSet<>();
        for (Direction h : HORIZONTAL) {
            out.add(d.offset(h));
            out.add(d.offset(h).down());
            out.add(d.offset(h).up());
        }
        out.add(d.down(2));
        out.removeIf(avoid::contains);
        return out;
    }

    private boolean planToDebris(BlockPos feet) {
        int routes = 0;
        for (BlockPos d : seen) {
            if (avoid.contains(d) || later(debrisLater, d) || !isDebris(d)) continue;
            // Wuerde an Lava/Wasser aufmachen: liegen lassen
            if (!digSafe(d, null)) {
                // Lava daneben, Kies darueber: spaeter nochmal (vielleicht war es ein falscher Block) - nach 5x lassen
                if (fails.merge(d, 1, Integer::sum) >= BLOCK_FAILS) avoid.add(d);
                else debrisLater.put(d, System.currentTimeMillis() + RETRY_MS);
                continue;
            }
            Set<BlockPos> goals = stands(d);
            if (goals.contains(feet) && inReach(d)) {
                startMining(d);
                return true;
            }
            if (routes++ >= ROUTES_PER_TICK) return false; // Rest im naechsten Tick
            List<BlockPos> r = route(feet, goals, d);
            if (r == null) {
                debrisLater.put(d, System.currentTimeMillis() + RETRY_MS); // gerade kein Weg - spaeter nochmal
                continue;
            }
            if (r.isEmpty()) {
                startMining(d);
                return true;
            }
            if (plans.merge(d, 1, Integer::sum) > MAX_PLANS) {
                host.info(String.format("Debris bei %d %d %d - komme nach %d Versuchen nicht hin, lasse es.", d.getX(), d.getY(), d.getZ(), MAX_PLANS));
                avoid.add(d);
                continue;
            }
            host.info(String.format("Debris bei %d %d %d - grabe hin (%d Schritte).", d.getX(), d.getY(), d.getZ(), r.size()));
            setPath(r);
            pathFor = d;
            return true;
        }
        return false;
    }

    /** Steht {@code key} auf der Spaeter-Liste (Zeit noch nicht um)? */
    private static <K> boolean later(Map<K, Long> map, K key) {
        Long t = map.get(key);
        return t != null && System.currentTimeMillis() < t;
    }

    /** Debris-Drops, die nicht von selbst aufgehoben wurden (Nische, Grube, Kraterboden): hinlaufen bzw. hinspringen. */
    private boolean planToItem(BlockPos feet) {
        Box grab = mc.player.getBoundingBox().expand(1, 0.5, 1);
        List<ItemEntity> items = mc.world.getEntitiesByClass(ItemEntity.class, new Box(feet).expand(ITEM_RANGE, ITEM_DY, ITEM_RANGE),
            e -> e.getStack().isOf(Items.ANCIENT_DEBRIS) && e.isOnGround() && !later(itemLater, e.getId())
                && !grab.intersects(e.getBoundingBox()) && e.getBlockStateAtPos().getFluidState().isEmpty());
        if (items.isEmpty()) return false;
        items.sort(Comparator.comparingDouble(e -> e.squaredDistanceTo(mc.player)));
        for (ItemEntity e : items) {
            BlockPos at = e.getBlockPos();
            Set<BlockPos> goals = new LinkedHashSet<>();
            goals.add(at);
            for (Direction h : HORIZONTAL) {
                BlockPos n = at.offset(h);
                if (Math.hypot(n.getX() + 0.5 - e.getX(), n.getZ() + 0.5 - e.getZ()) <= 1.2) goals.add(n);
            }
            List<BlockPos> r = route(feet, goals, at);
            if (r == null || r.isEmpty()) {
                itemLater.put(e.getId(), System.currentTimeMillis() + ITEM_RETRY_MS);
                continue;
            }
            setPath(r);
            pathItem = e;
            return true;
        }
        return false;
    }

    /** Festgefahren: alles an dieser Stelle verwerfen, die Richtung voraus als erledigt merken und abbiegen. */
    private void unstick(BlockPos feet) {
        stillTicks = 0;
        mc.interactionManager.cancelBlockBreaking();
        if (pathFor != null) debrisLater.put(pathFor, System.currentTimeMillis() + RETRY_MS);
        if (pathItem != null) itemLater.put(pathItem.getId(), System.currentTimeMillis() + RETRY_MS);
        BlockPos next = path.peekFirst();
        if (next != null) walked.add(next);
        if (target != null) {
            // Debris spaeter nochmal - aber hoechstens BLOCK_FAILS Versuche insgesamt; anderen Block meiden
            if (isDebris(target) && fails.merge(target, 1, Integer::sum) < BLOCK_FAILS) debrisLater.put(target, System.currentTimeMillis() + RETRY_MS);
            else avoid.add(target);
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
                if (useful(m)) n++;
            }
        }
        return n;
    }

    /** Lohnt es, diesen Block zu sehen? Fest und abbaubar (Debris kann darin stecken) - nicht Luft, Lava, Obsidian, Bedrock. */
    private boolean useful(BlockPos p) {
        if (seeThrough(p)) return false;
        BlockState st = mc.world.getBlockState(p);
        float h = st.getHardness(mc.world, p);
        return h >= 0 && h <= MAX_HARDNESS || st.isOf(Blocks.ANCIENT_DEBRIS);
    }

    /**
     * Rundherum ist alles gesehen: das naechste Feld auf Tunnelhoehe suchen, das noch genug Neues zeigt (Ring um Ring
     * nach aussen, bis {@link #FRONTIER_RANGE}), und dorthin graben - statt neben alten Gaengen herzulaufen.
     */
    private boolean goToFrontier(BlockPos feet, int tunnelY, boolean strict) {
        // Schon unterwegs zu neuem Gestein: dasselbe Ziel weiter (nicht jedes Mal ein anderes - das waere im Kreis)
        if (frontier != null) {
            BlockPos f = frontier;
            frontier = null;
            if (!walked.contains(f) && !f.equals(feet) && gain(f) >= MIN_GAIN) {
                List<BlockPos> r0 = route(feet, Set.of(f), f);
                if (r0 != null && !r0.isEmpty()) {
                    setPath(r0);
                    frontier = f;
                    return true;
                }
            }
        }
        int routes = 0;
        for (int r = LANE_GAP; r <= FRONTIER_RANGE; r += 3) {
            Set<BlockPos> goals = new LinkedHashSet<>();
            BlockPos nearest = null;
            double nearestD = Double.MAX_VALUE;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    BlockPos c = new BlockPos(feet.getX() + dx, tunnelY, feet.getZ() + dz);
                    if (walked.contains(c) || triedNear(c) || gain(c) < MIN_GAIN || unseenShare(c) < FRESH_SHARE || !laneStarts(c, strict)) continue;
                    goals.add(c);
                    double d = c.getSquaredDistance(feet);
                    if (d < nearestD) {
                        nearestD = d;
                        nearest = c;
                    }
                }
            }
            if (nearest == null) continue;
            if (++routes > 3) return false; // Wegsuche ist teuer - naechstes Mal weiter
            List<BlockPos> r2 = route(feet, goals, nearest);
            if (r2 == null || r2.isEmpty()) continue;
            frontier = r2.get(r2.size() - 1);
            frontierTried.add(frontier);
            host.info(String.format("Hier ist alles abgesucht - grabe zu neuem Gestein (%d Schritte).", r2.size()));
            setPath(r2);
            return true;
        }
        return false;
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
                    BlockState st = mc.world.getBlockState(m);
                    if (st.getCollisionShape(mc.world, m).isEmpty() || !st.getFluidState().isEmpty()) return false;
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
        if (!mc.player.isOnGround()) return false;
        BlockPos b = feet.down();
        if (open(b) || !shaftSafe(feet, b)) return false;
        Vec3d center = Vec3d.ofBottomCenter(feet), pos = mc.player.getEntityPos();
        if (Math.hypot(center.x - pos.x, center.z - pos.z) > 0.15) {
            head.look(mc.player.getYaw(), 70);
            steerTo(center);
            return true;
        }
        releaseMovement();
        shaftDig = b.toImmutable();
        startMining(b);
        return true;
    }

    private boolean shaftSafe(BlockPos feet, BlockPos b) {
        if (avoid.contains(b)) return false;
        BlockState st = mc.world.getBlockState(b);
        float h = st.getHardness(mc.world, b);
        if (h < 0 || h > MAX_HARDNESS && !st.isOf(Blocks.ANCIENT_DEBRIS) || st.hasBlockEntity() || !st.getFluidState().isEmpty() || hurts(b)) return false;
        for (Direction d : Direction.values()) if (d != Direction.UP && !mc.world.getFluidState(b.offset(d)).isEmpty()) return false;
        // Nachrutschendes ueber dem Kopf
        if (mc.world.getBlockState(feet.up(2)).getBlock() instanceof FallingBlock && exposed(feet.up(2))) return false;
        // Was kommt darunter: fester Boden, oder eine sichere Landung
        BlockPos below = b.down();
        if (!open(below)) {
            BlockState bs = mc.world.getBlockState(below);
            return bs.getFluidState().isEmpty() && !hurts(below);
        }
        int limit = maxDrop();
        for (int k = 1; k <= limit + 1; k++) {
            BlockPos c = b.down(k);
            BlockState cs = mc.world.getBlockState(c);
            if (!cs.getFluidState().isEmpty() || hurts(c)) return false;
            if (open(c)) continue;
            BlockPos land = c.up();
            if (!floorSolid(land)) return false;
            for (Direction d : HORIZONTAL) if (hurts(land.offset(d)) || hurts(mc.world.getBlockState(land.up().offset(d)))) return false;
            return true;
        }
        return false;
    }

    /**
     * Weg zu irgendeinem Platz auf Tunnelhoehe suchen (A*, darf graben, springen). Ohne Erfolg erst nach
     * {@link #DOWN_RETRY_MS} wieder.
     */
    private boolean planDown(BlockPos feet, int tunnelY) {
        long now = System.currentTimeMillis();
        if (now < downNext) return false;
        downNext = now + DOWN_RETRY_MS;
        BlockPos toward = new BlockPos(feet.getX(), tunnelY, feet.getZ());
        List<BlockPos> r = route(feet, p -> p.getY() == tunnelY, toward, p -> Math.max(0, p.getY() - tunnelY) * 4);
        if (r == null || r.isEmpty()) return false;
        downNext = now + 500; // gefunden - erst laufen
        // Nur die ersten Felder - unten angekommen wird neu geschaut (dort ist mehr zu sehen)
        while (r.size() > 24) r.remove(r.size() - 1);
        setPath(r);
        return true;
    }

    /** Geht ein Schritt in Richtung {@code d} (laufen/graben, oder bruecken)? */
    private boolean canStep(BlockPos feet, Direction d) {
        BlockPos to = feet.offset(d);
        if (edge(feet, to, true) >= 0) return true;
        return bridged < MAX_BRIDGE && edge(feet, to, false) >= 0 && bridgeable(to.down()) && host.buildSlot() >= 0;
    }

    /** Einen Schritt in Richtung {@code d} anfangen (mehrere geradeaus, wenn {@code ahead}); false = geht nicht. */
    private boolean step(BlockPos feet, Direction d, int tunnelY, boolean ahead) {
        BlockPos to = feet.offset(d);
        if (edge(feet, to, true) >= 0) {
            bridged = 0;
            setPath(ahead ? straight(to, d, tunnelY) : List.of(to));
            return true;
        }
        if (!(bridged < MAX_BRIDGE && edge(feet, to, false) >= 0 && bridgeable(to.down()) && host.buildSlot() >= 0)) return false;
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
        if (lane == null) lane = mc.player.getHorizontalFacing();
        int dy = Integer.signum(tunnelY - feet.getY());
        // Zu hoch: senkrecht nach unten graben, solange das sicher ist (sonst wie bisher per Treppe)
        if (dy < 0 && shaftStep(feet)) return null;
        // Schacht geht nicht (Lava, Kies, Leere darunter): einen Weg nach unten planen - Treppe, Umweg, Sprung
        if (dy < 0 && planDown(feet, tunnelY)) return null;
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
                step(feet, best, tunnelY, true);
                return null;
            }
            // Hier ist alles schon gesehen: zum naechsten Streifen versetzen
            if (startShift(feet, tunnelY)) return null;
            // Auch daneben schon gesehen: weiter weg neues Gestein suchen (erst gute Gegend, dann jede)
            if (goToFrontier(feet, tunnelY, true) || goToFrontier(feet, tunnelY, false)) return null;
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
                        setPath(straight(to, d, tunnelY));
                        return null;
                    }
                    // Runter zur Tunnelhoehe: lieber springen als ueber die Leere bruecken (nicht tiefer als knapp darunter)
                    if (dy < 0 && y == dy) {
                        BlockPos land = dropLanding(feet, d);
                        if (land != null && land.getY() >= tunnelY - 2 && dropDigs(feet, land) >= 0) {
                            lane = d;
                            setPath(List.of(land));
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
                setPath(List.of(land));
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
        BlockState st = mc.world.getBlockState(p);
        return st.isReplaceable() && st.getFluidState().isEmpty() && !hurts(p);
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
            mc.options.sneakKey.setPressed(false);
            setPath(List.of(to));
            return;
        }
        int slot = host.buildSlot();
        BlockPos support = bridge.offset(bridgeDir.getOpposite());
        boolean fell = mc.player.getY() < support.getY() + 0.9;
        if (slot < 0 || ++bridgeTicks > BRIDGE_TIMEOUT || fell || !solid(support)) {
            avoid.add(bridge.up());
            bridge = null;
            aimTicks = 0;
            mc.options.sneakKey.setPressed(false);
            releaseMovement();
            return;
        }
        mc.options.sneakKey.setPressed(true);
        mc.options.sprintKey.setPressed(false);
        if (mc.player.getInventory().getSelectedSlot() != slot) mc.player.getInventory().setSelectedSlot(slot);
        // Trifft das Fadenkreuz schon eine Seite, an die der Block kaeme? Dann (nach einem Tick) setzen
        BlockHitResult hit = MacroScreens.look(mc);
        if (hit != null && hit.getBlockPos().offset(hit.getSide()).equals(bridge) && solid(hit.getBlockPos())) {
            releaseMovement();
            mc.options.sneakKey.setPressed(true);
            if (++aimTicks >= 2 && mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit).isAccepted()) {
                mc.player.swingHand(Hand.MAIN_HAND);
                aimTicks = 0;
            }
            return;
        }
        aimTicks = 0;
        // Eine sichtbare Seite suchen und hinschauen; sieht er keine, geduckt bis an die Kante ran
        Vec3d aim = visibleFace();
        if (aim != null) {
            releaseMovement();
            mc.options.sneakKey.setPressed(true);
            head.lookAt(mc.player, aim);
            return;
        }
        Vec3d edge = Vec3d.ofBottomCenter(support.up()).add(bridgeDir.getOffsetX() * 0.9, 0, bridgeDir.getOffsetZ() * 0.9);
        head.lookAt(mc.player, Vec3d.ofCenter(support).add(bridgeDir.getOffsetX() * 0.5, -0.3, bridgeDir.getOffsetZ() * 0.5));
        steerTo(edge);
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.sneakKey.setPressed(true);
    }

    /** Fester Block, an den man etwas setzen kann. */
    private boolean solid(BlockPos p) {
        BlockState st = mc.world.getBlockState(p);
        return !st.getCollisionShape(mc.world, p).isEmpty() && st.getFluidState().isEmpty();
    }

    /**
     * Ein Punkt auf einer Seite eines festen Nachbarn des Brueckenfeldes, den er von hier aus wirklich sieht (der
     * Sichtstrahl trifft genau diese Seite) und erreicht. null = keiner.
     */
    private Vec3d visibleFace() {
        Vec3d eye = mc.player.getEyePos();
        double reach = mc.player.getBlockInteractionRange() - 0.2;
        for (Direction d : Direction.values()) {
            if (d == Direction.UP) continue;
            BlockPos n = bridge.offset(d);
            if (!solid(n)) continue;
            Direction side = d.getOpposite();
            Vec3d center = Vec3d.ofCenter(n).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            for (double u : new double[] {0, -0.3, 0.3}) {
                for (double v : new double[] {0, -0.3, 0.3}) {
                    Vec3d pt = facePoint(center, side, u, v);
                    if (eye.distanceTo(pt) > reach) continue;
                    BlockHitResult hit = mc.world.raycast(new RaycastContext(eye, pt.add(pt.subtract(eye).normalize().multiply(0.05)),
                        RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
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
        Vec3d pos = mc.player.getEntityPos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        double rad = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -Math.cos(rad), rz = -Math.sin(rad);
        double along = dx * fx + dz * fz, side = dx * rx + dz * rz;
        mc.options.forwardKey.setPressed(along > 0.05);
        mc.options.backKey.setPressed(along < -0.05);
        mc.options.rightKey.setPressed(side > 0.05);
        mc.options.leftKey.setPressed(side < -0.05);
    }

    // ------------------------------------------------------------------ Wege

    private void setPath(List<BlockPos> cells) {
        path.clear();
        path.addAll(cells);
        pathFor = null;
        pathItem = null;
        lastPos = mc.player.getEntityPos();
        walkStuck = 0;
    }

    /** Im Platz selbst steckt ein niedriger Block (Seelensand, Stufe, Schnee) - man steht darauf, also hoeher. */
    private boolean partial(BlockPos p) {
        BlockState st = mc.world.getBlockState(p);
        var shape = st.getCollisionShape(mc.world, p);
        return !shape.isEmpty() && shape.getMax(Direction.Axis.Y) < 1;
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
        BlockState st = mc.world.getBlockState(p);
        float h = st.getHardness(mc.world, p);
        return h >= 3 || h > 0.1f && !st.isIn(BlockTags.PICKAXE_MINEABLE);
    }

    /** So tief darf er springen: ohne Schaden immer, tiefer nur mit Totem in der Nebenhand (der faengt den Sturz ab). */
    private int maxDrop() {
        return mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) ? TOTEM_DROP : SAFE_DROP;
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
            BlockState st = mc.world.getBlockState(c);
            if (!st.getFluidState().isEmpty() || hurts(c)) return null;
            if (open(c)) continue;
            if (k <= 2) return null; // Boden da oder nur 1 tiefer: normaler Schritt
            BlockPos land = edge.down(k - 1);
            if (!floorSolid(land)) return null;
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
        BlockState st = mc.world.getBlockState(f);
        if (st.getCollisionShape(mc.world, f).isEmpty() || hurts(f)) return false;
        return !(st.getBlock() instanceof FallingBlock) || !open(f.down());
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
        if (goals.test(start)) return List.of();
        int minY = Math.min(start.getY(), toward.getY()) - ROUTE_DY, maxY = Math.max(start.getY(), toward.getY()) + ROUTE_DY;
        Map<BlockPos, BlockPos> prev = new HashMap<>();
        Map<BlockPos, Integer> cost = new HashMap<>();
        PriorityQueue<long[]> queue = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));
        prev.put(start, start);
        cost.put(start, 0);
        queue.add(new long[] {guess.applyAsInt(start), start.asLong()});
        while (!queue.isEmpty() && cost.size() < ROUTE_NODES) {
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
        boolean ground = mc.player.isOnGround();
        int flat = Math.abs(next.getX() - feet.getX()) + Math.abs(next.getZ() - feet.getZ());
        // Schon im naechsten Feld (noch nicht in der Mitte) oder halb ueber der Stufe/Kante nach unten: weiter hinein,
        // nicht neu planen - sonst verwirft er bei jedem Feld den Weg und sucht sich ein neues Ziel (laeuft im Kreis)
        boolean inside = flat == 0 && next.getY() <= feet.getY();
        if (ground && !inside && (flat != 1 || next.getY() - feet.getY() > 1)) {
            path.clear(); // nicht mehr direkt daneben (abgerutscht, geschubst): neu planen
            releaseMovement();
            return;
        }
        // Faellt gerade (Sprung): nur weiter Richtung Landeplatz, nichts abbauen
        if (!ground && mc.player.fallDistance > 1.5) {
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
                    avoid.add(c.toImmutable());
                    bad = true;
                    break;
                }
                if (k == 0) nextClear = false;
                // Nicht unter den eigenen Fuessen (der Weg fuehrt erst weg und dann dort runter): spaeter, von dort aus
                if (cellDig == null && inReach(c) && digSafe(c, feet)) cellDig = c.toImmutable();
            }
            if (bad) {
                if (k == 0) {
                    dropPath();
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
            dropPath();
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
            dropPath();
            return;
        }
        Vec3d goal = Vec3d.ofBottomCenter(next), pos = mc.player.getEntityPos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        // Treppe runter: schon beim Laufen nach unten schauen (dort wird gleich gegraben) - kein Hoch-Runter-Schwenken
        float pitch = next.getY() < feet.getY() ? 50 : next.getY() > feet.getY() ? 5 : 20;
        if (Math.hypot(dx, dz) > 0.25) head.look((float) Math.toDegrees(Math.atan2(-dx, dz)), pitch);
        steer(next);
        if (lastPos != null && pos.squaredDistanceTo(lastPos) < 0.0004) {
            if (++walkStuck > WALK_STUCK) dropPath();
        } else {
            walkStuck = 0;
        }
        lastPos = pos;
    }

    /** Tasten zum Feld hin, relativ zum aktuellen Blick (der Kopf kann dabei woanders hinschauen); Sprint geradeaus. */
    private void steer(BlockPos next) {
        Vec3d goal = Vec3d.ofBottomCenter(next), pos = mc.player.getEntityPos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        double rad = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -Math.cos(rad), rz = -Math.sin(rad);
        double along = dx * fx + dz * fz, side = dx * rx + dz * rz;
        mc.options.forwardKey.setPressed(along > 0.1);
        mc.options.backKey.setPressed(along < -0.1);
        mc.options.rightKey.setPressed(side > 0.1);
        mc.options.leftKey.setPressed(side < -0.1);
        boolean up = next.getY() > mc.player.getBlockPos().getY();
        mc.options.jumpKey.setPressed(mc.player.isOnGround() && (up && Math.hypot(dx, dz) < 1.3 || mc.player.horizontalCollision));
        mc.options.sprintKey.setPressed(along > 0.5 && Math.abs(side) < 0.3 && !up && mc.player.getHungerManager().getFoodLevel() > 6);
    }

    /** Der Block liegt im Weg der naechsten Felder (wird ohnehin gleich abgebaut). */
    private boolean plannedDig(BlockPos b) {
        BlockPos from = mc.player.getBlockPos();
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
    private void dropPath() {
        if (pathFor != null) debrisLater.put(pathFor, System.currentTimeMillis() + RETRY_MS);
        if (pathItem != null) itemLater.put(pathItem.getId(), System.currentTimeMillis() + RETRY_MS);
        path.clear();
        pathFor = null;
        pathItem = null;
        walkStuck = 0;
        releaseMovement();
    }

    private boolean reached(BlockPos cell) {
        Vec3d c = Vec3d.ofBottomCenter(cell), p = mc.player.getEntityPos();
        return Math.hypot(c.x - p.x, c.z - p.z) < 0.3 && Math.abs(p.y - cell.getY()) < 0.6;
    }

    // ------------------------------------------------------------------ Abbauen

    private void startMining(BlockPos b) {
        // Schon einmal abgebaut und wieder da: der Server hat ihn zurueckgesetzt - Fehlversuch
        if (mined.remove(b)) {
            failed(b.toImmutable());
            return;
        }
        target = b.toImmutable();
        targetDebris = isDebris(target);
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
        // Jetzt (neu aufgedeckt) Lava daneben: sofort aufhoeren
        if (!digSafe(target, null)) {
            mc.interactionManager.cancelBlockBreaking();
            avoid.add(target);
            target = null;
            dropPath();
            return;
        }
        // Liegt (noch) unter den eigenen Fuessen: erst weitergehen, der Weg bleibt
        if (!digSafe(target, feet)) {
            mc.interactionManager.cancelBlockBreaking();
            target = null;
            return;
        }
        if (!betterHotbarTool(target) && !host.selectTool()) return;
        head.lookAt(mc.player, aimPoint(target));
        BlockHitResult hit = MacroScreens.look(mc);
        if (hit == null || !hit.getBlockPos().equals(target)) {
            aimTicks = 0;
            if (!head.aligned(mc.player, AIM_TOLERANCE)) {
                if (++blockedTicks > 60) giveUp(target); // kommt nie hin
                return;
            }
            BlockPos in = hit == null ? null : hit.getBlockPos().toImmutable();
            // Schaut schon auf einen Block, der ohnehin weg muss: den zuerst (kein Warten aufs genaue Zielen)
            if (in != null && !open(in) && plannedDig(in) && digSafe(in, feet)) {
                target = in;
                targetTicks = 0;
                aimTicks = 1; // liegt schon im Fadenkreuz
                return;
            }
            // Ein Block davor (Kante, Nische, Stufe ueber dem Weg) verdeckt das Ziel: den zuerst - sonst zielt er immer
            // wieder vergeblich. Beim Debris nur einmal; nie den Boden unter dem Weg.
            if (in != null && (plannedDig(target) || !retargeted) && in.getManhattanDistance(target) <= 3 && !open(in)
                && digSafe(in, feet) && !pathFloor(in, feet)) {
                retargeted = true;
                target = in;
                targetTicks = 0;
                aimTicks = 1;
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
        BlockState st = mc.world.getBlockState(target);
        float delta = st.calcBlockBreakingDelta(mc.player, mc.world, target);
        int expected = delta > 0 ? (int) Math.ceil(1 / delta) : 600;
        if (++targetTicks > expected * 3 / 2 + 40) {
            giveUp(target);
            return;
        }
        Direction side = hit.getSide();
        if (mc.interactionManager.updateBlockBreakingProgress(target, side)) {
            mc.world.spawnBlockBreakingParticle(target, side);
            mc.player.swingHand(Hand.MAIN_HAND);
        }
        if (open(target)) brokeTarget(mc.player.getBlockPos());
    }

    /**
     * Seelensand, Kies & Co. gehen mit der Spitzhacke sehr langsam: liegt eine Schaufel (o. ae.) in der Schnellleiste,
     * die den Block deutlich schneller abbaut, die nehmen. true = genommen.
     */
    private boolean betterHotbarTool(BlockPos b) {
        BlockState st = mc.world.getBlockState(b);
        if (st.isIn(BlockTags.PICKAXE_MINEABLE) || st.getHardness(mc.world, b) <= 0.1f) return false;
        var inv = mc.player.getInventory();
        int best = -1;
        float bestSpeed = 1.5f; // Spitzhacke/Hand: 1 - erst deutlich schneller lohnt der Wechsel
        for (int i = 0; i < 9; i++) {
            var stack = inv.getStack(i);
            if (stack.isEmpty() || stack.isDamageable() && stack.getMaxDamage() - stack.getDamage() <= 2) continue;
            float speed = stack.getMiningSpeedMultiplier(st);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                best = i;
            }
        }
        if (best < 0) return false;
        if (inv.getSelectedSlot() != best) inv.setSelectedSlot(best);
        return true;
    }

    /** Was der Server sieht: Strahl mit dem zuletzt gesendeten Blick. */
    private BlockHitResult serverLook() {
        var acc = (coconut.mixin.ClientPlayerEntityAccessor) mc.player;
        Vec3d eye = mc.player.getEyePos();
        Vec3d end = eye.add(Vec3d.fromPolar(acc.coconut$lastPitchClient(), acc.coconut$lastYawClient()).multiply(mc.player.getBlockInteractionRange()));
        BlockHitResult h = mc.world.raycast(new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
        return h.getType() == HitResult.Type.BLOCK ? h : null;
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
        Vec3d eye = mc.player.getEyePos();
        if (eye.distanceTo(pt) > mc.player.getBlockInteractionRange() - 0.2) return false;
        BlockHitResult hit = mc.world.raycast(new RaycastContext(eye, pt.add(pt.subtract(eye).normalize().multiply(0.05)),
            RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(b);
    }

    private Vec3d findAim(BlockPos b) {
        Vec3d eye = mc.player.getEyePos(), look = mc.player.getRotationVector();
        double reach = mc.player.getBlockInteractionRange() - 0.2;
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
                    BlockHitResult hit = mc.world.raycast(new RaycastContext(eye, pt.add(pt.subtract(eye).normalize().multiply(0.05)),
                        RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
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
        stillTicks = 0;
        if (target.equals(shaftDig)) shaftDig = null;
        mined.add(target);
        revealAround(target);
        if (targetDebris) {
            // Debris weg: zuerst den Drop holen (faellt er runter, hinterher) - nicht weitergraben
            collectUntil = System.currentTimeMillis() + 4000;
            target = null;
            walking = false;
            path.clear();
            pathFor = null;
            releaseMovement();
            return;
        }
        target = null;
        walking = false;
        if (!path.isEmpty()) {
            followPath(feet);
            if (target != null) head.lookAt(mc.player, aimPoint(target));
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
        mc.interactionManager.cancelBlockBreaking();
        target = null;
        avoid.add(b.toImmutable());
        if (b.equals(shaftDig)) shaftDig = null;
        dropPath();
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
        mc.interactionManager.cancelBlockBreaking();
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
        host.info(String.format("Block bei %d %d %d %d-mal nicht abgebaut - lasse ihn.", b.getX(), b.getY(), b.getZ(), BLOCK_FAILS));
        if (isDebris(b)) {
            avoid.add(b.toImmutable()); // auch Debris nicht ewig versuchen
            return;
        }
        avoidBlock(b);
        if (b.equals(shaftDig)) {
            shaftDig = null;
            return; // Schacht geht nicht weiter - die Treppe nimmt einen anderen Weg
        }
        if (lane != null) {
            walked.add(mc.player.getBlockPos().offset(lane));
            lane = lane.rotateYClockwise();
        }
        host.info("Block laesst sich nicht abbauen - andere Richtung.");
    }

    private void avoidBlock(BlockPos b) {
        if (avoid.add(b.toImmutable())) avoided++;
    }

    private boolean inReach(BlockPos b) {
        return mc.player.getEyePos().distanceTo(Vec3d.ofCenter(b)) <= mc.player.getBlockInteractionRange() - 0.3;
    }

    /**
     * Darf weg: nicht zu hart (Debris schon), kein Behaelter/Spawner, nichts unter den eigenen Fuessen, kein Kies
     * darueber - und an keiner Seite Fluessigkeit (sonst laeuft Lava in den Tunnel).
     */
    private boolean digSafe(BlockPos b, BlockPos feet) {
        if (avoid.contains(b)) return false;
        BlockState st = mc.world.getBlockState(b);
        float h = st.getHardness(mc.world, b);
        if (h < 0 || h > MAX_HARDNESS && !st.isOf(Blocks.ANCIENT_DEBRIS) || st.hasBlockEntity()) return false;
        if (!st.getFluidState().isEmpty()) return false;
        if (feet != null && b.getX() == feet.getX() && b.getZ() == feet.getZ() && b.getY() < feet.getY() && !b.equals(shaftDig)) return false;
        if (fallsOn(b)) return false;
        for (Direction d : Direction.values()) {
            if (!mc.world.getFluidState(b.offset(d)).isEmpty()) return false;
        }
        return true;
    }

    /** Ueber {@code b} liegt Kies/Sand, der nachrutschen wuerde - nur echter (an Luft), im Gestein zeigt der Anti-Xray falsche. */
    private boolean fallsOn(BlockPos b) {
        BlockPos up = b.up();
        return mc.world.getBlockState(up).getBlock() instanceof FallingBlock && exposed(up);
    }

    /** Grenzt an Luft oder Fluessigkeit - nur solche Bloecke zeigt der Server echt. */
    private boolean exposed(BlockPos p) {
        for (Direction d : Direction.values()) if (seeThrough(p.offset(d))) return true;
        return false;
    }

    /** Begehbar: keine Kollision, keine Fluessigkeit. */
    private boolean open(BlockPos p) {
        BlockState st = mc.world.getBlockState(p);
        return st.getCollisionShape(mc.world, p).isEmpty() && st.getFluidState().isEmpty();
    }

    private static boolean hurts(BlockState s) {
        return s.isIn(BlockTags.FIRE) || s.isIn(BlockTags.CAMPFIRES) || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.WITHER_ROSE)
            || s.isOf(Blocks.POINTED_DRIPSTONE) || s.getFluidState().isIn(FluidTags.LAVA);
    }

    /**
     * Tut weh - Lava und Feuer immer (die sind echt); Magma nur, wenn es an Luft grenzt: im festen Gestein zeigt der
     * Anti-Xray falsche Bloecke, darunter Magma - wird dort gegraben, zeigt der Server den echten Block.
     */
    private boolean hurts(BlockPos p) {
        BlockState st = mc.world.getBlockState(p);
        if (!hurts(st)) return false;
        return !st.isOf(Blocks.MAGMA_BLOCK) || exposed(p);
    }

    private void releaseMovement() {
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        if (bridge == null) mc.options.sneakKey.setPressed(false);
    }
}

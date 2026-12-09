package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import coconut.builder.config.BuilderConfig;
import coconut.builder.path.LocalPather;
import coconut.builder.restock.RestockTrip;
import coconut.builder.schematic.Schematic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Steuer-Loop des Builders (State-Machine auf dem Client-Tick).
 *
 * <p>Pro Tick: fertige Bloecke nachraeumen -> ggf. Restock-Tour -> ggf. laufen ->
 * ggf. Block wegbrechen -> sonst (gedrosselt) naechsten Kandidaten waehlen,
 * hinschauen und setzen/bearbeiten. Mit "Mine Out" wird der Schematic-Bereich
 * zuerst von oben nach unten ausgehoben, danach gebaut.
 *
 * <p>Platzierung: die geladene Schematic bleibt in Schematic-Koordinaten; Ursprung,
 * Drehung und Spiegelung erzeugen daraus eine Kopie in Weltkoordinaten
 * ({@link #placed()}), mit der Index, Planer und Vorschau arbeiten.
 */
public final class Builder {
    public static final Builder INSTANCE = new Builder();
    private Builder() {}

    /**
     * Mindestabstand zwischen zwei Klicks (Setzen/Bearbeiten) in Ticks - so schnell wie
     * ein Spieler, der die rechte Maustaste gedrueckt haelt. Alles andere (Abhaken,
     * naechsten Block waehlen, Zielen) laeuft dazwischen ohne Wartezeit.
     */
    private static final int PLACE_INTERVAL = 4;
    /** Hat er gerade nichts zu tun, erst nach so vielen Ticks wieder suchen (spart Rechenzeit). */
    private static final int IDLE_PICK_DELAY = 5;
    /**
     * Nach so vielen Ticks wird ein gesetzter Block nochmal angeschaut. Lehnt der Server
     * ein Setzen ab, verschwindet der Block beim Client wieder - dann kommt er zurueck
     * auf die Liste, statt als Loch zu bleiben.
     */
    private static final int RECHECK_DELAY = 40;
    private static final int MAX_RETRIES = 6;        // Setz-/Abbau-Versuche je Position
    private static final int SWEEP_BUDGET = 64;      // fertige Bloecke je Tick nachraeumen
    private static final int VERIFY_BUDGET = 32;     // fertige Bloecke je Tick nachkontrollieren
    private static final int CLEAR_SCAN_BUDGET = 16384; // Mine-Out: Positionen je Tick abtasten
    private static final int BREAK_TIMEOUT = 600;    // Ticks, danach gilt ein Block als "geht nicht ab"
    private static final int DIG_TIMEOUT = 200;      // Wegraeumen fuer einen Weg: schneller aufgeben
    private static final int RESTOCK_COOLDOWN = 200;
    /** So viele volle Eimer hat er nach einer Kistentour hoechstens dabei. */
    private static final int MAX_WATER_BUCKETS = 4;
    /** So weit laeuft er hoechstens zu einer Kiste - auch ausser Sichtweite, in Etappen. */
    private static final int RESTOCK_WALK_DISTANCE = 512;
    private static final int MAX_SPOT_TRIES = 2;     // so oft fuer einen Block den Standplatz wechseln
    private static final int SPOT_CANDIDATES = 10;   // so viele Standplaetze je Versuch auf Erreichbarkeit pruefen

    // Quelle + Platzierung
    private Schematic source;
    private boolean worldAnchored; // Quelle liegt schon in Weltkoordinaten (Litematica)
    private BlockPos origin;
    private BlockRotation rotation = BlockRotation.NONE;
    private BlockMirror mirror = BlockMirror.NONE;
    private Schematic placed;
    /** Wie {@link #placed}, aber mit allem, was von selbst entsteht (Fliesswasser, Blasensaeulen). */
    private Schematic placedFull;
    private int placementVersion;

    private boolean running;

    private TargetIndex index;
    private ClearIndex clear;
    /**
     * Area-Miner: ein frei gewaehlter Bereich wird abgebaut (statt eine Schematic zu bauen). Die
     * Schematic-Platzierung wird solange beiseitegelegt und danach wiederhergestellt.
     */
    private boolean mining;
    private record SavedPlacement(Schematic source, BlockPos origin, BlockRotation rotation, BlockMirror mirror, boolean anchored) {}
    private SavedPlacement savedPlacement;
    private final coconut.builder.mine.AutoMend mend = new coconut.builder.mine.AutoMend();
    private long lastJunkDrop;
    private long ticks;
    private double reach = 4.2;
    /**
     * Reichweite fuers Aussuchen und Hinlaufen: kleiner als die Klick-Reichweite,
     * weil die anzuklickende Nachbarflaeche bis zu ~0,8 Bloecke weiter weg liegt
     * als die Blockmitte. Sonst steht er am Rand und muss sich dauernd umstellen.
     */
    private double workReach = 3.4;

    /** Was gerade bearbeitet wird: Schematic-Block, Aushub, Hilfsblock-Abbau oder Hilfsbruecke. */
    private enum Job { BUILD, CLEAR, HELPER, SCAFFOLD, STEP, DIG }

    /** Geplanter, noch nicht gesetzter Hilfsblock fuer {@code target}. */
    private record PendingHelper(BlockPos pos, PlacePlan plan, BlockPos target) {}

    private final LocalPather walker = new LocalPather();
    /**
     * Laufkosten von hier aus zu allen Zellen in der Naehe (Dijkstra). Daraus werden Standplaetze
     * gewaehlt - einmal rechnen, beliebig viele Plaetze vergleichen. Gilt, bis er sich bewegt oder
     * selbst etwas an der Welt aendert (bzw. hoechstens {@value #FLOOD_MAX_AGE} Ticks).
     */
    private coconut.builder.path.PathFinder.Flood flood;
    private long floodTick;
    private int floodVersion = -1;
    private static final double FLOOD_COST = 28;
    private static final int FLOOD_NODES = 5000;
    private static final int FLOOD_MAX_AGE = 40;
    /** Zaehlt bei jedem eigenen Klick/Abbau hoch - Caches (Flutung, "geht von hier") verfallen damit. */
    private int worldVersion;
    /** "Laesst sich von hier aus setzen?" je Position - fuer den jetzigen Standort und Weltstand. */
    private final Map<BlockPos, BuildPlanner.Click> doableCache = new HashMap<>();
    private Vec3d doablePos;
    private int doableVersion = -1;
    private long doableTick;
    /**
     * Standplatzwahl: je offenem Block, den er vom Platz aus zusaetzlich erreicht, gilt der Weg
     * dorthin als so viel kuerzer (hoechstens {@value #COVER_CAP} Bloecke) - so stellt er sich dahin,
     * wo er viel auf einmal bauen kann, statt an den Rand der Reichweite.
     */
    private static final double COVER_WEIGHT = 0.25;
    private static final int COVER_CAP = 30;
    /** Abbau: so viele der naechsten Ziele der Schlangenlinie zaehlen bei der Standplatzwahl mit, je einer so viel wie ein Block Weg. */
    private static final int SNAKE_AHEAD = 12;
    private static final double SNAKE_COVER_WEIGHT = 1.0;
    /** Standplatzwahl: so viele der besten Plaetze werden mit dem Loeser geprueft. */
    private static final int SPOT_CHECKS = 40;
    /**
     * Ging unter den {@link #SPOT_CHECKS} billigsten Plaetzen keiner, prueft walkTo beim Setzen bis zu so viele: erst dann ist
     * sicher, ob es von irgendeinem erreichbaren Platz aus geht (mit Kantenplaetzen gibt es fast immer mehr als 40 - vorher lief
     * er dann "blind" bis an die Reichweite und merkte erst dort, dass es nur mit Hilfe geht: lauf15/16 57 Laeufe, 2010 Ticks).
     */
    private static final int SPOT_CHECKS_FULL = 200;
    /** Weiter weg als das: erst normal hinlaufen, den Platz dort waehlen. */
    private static final double SPOT_RANGE = 24;
    /** Einmauer-Pruefung: so viele Standzellen zaehlen hoechstens (mehr = "frei"). */
    private static final int TRAP_CAP = 256;
    /** Knotengrenze fuer "kommt er noch aus dem Bau heraus" (siehe {@link #wouldTrap}). */
    private static final int OUTSIDE_NODES = 6000;
    private BlockPos trapPos;
    private BlockPos trapFeet;
    private int trapVersion = -1;
    private boolean trapResult;
    private BlockPos walkGoal;
    private Job walkGoalJob = Job.BUILD;
    /** Laeuft gerade genau auf einen Standplatz (nicht nur "in Reichweite"). */
    private boolean walkExact;
    private int spotTries;

    private PendingHelper pendingHelper;
    /** Wo er stand, als der Hilfsblock geplant wurde. */
    private Vec3d pendingFrom;
    /**
     * Zugang freimachen: fertige Bloecke, die kurz weg muessen -> der Block, fuer den (siehe
     * {@link #tryOpenAccess}). Danach setzt er den Block und baut sie wieder hin.
     */
    private final Map<BlockPos, BlockPos> accessDig = new LinkedHashMap<>();
    /**
     * Zugangssuche je Block: wie oft schon, und beim wievielten fertigen Block zuletzt. Nochmal nur, wenn
     * seitdem etwas fertig wurde (z.B. der Block darueber, gegen den er klicken muss) - hoechstens 4-mal.
     */
    private final Map<BlockPos, int[]> accessTries = new HashMap<>();
    private static final int MAX_ACCESS_TRIES = 4;
    /** Der genaue Platz (angelehnt bzw. in der Mulde), von dem aus ein solcher Block geht. */
    private final Map<BlockPos, PlacementSolver.Stand> accessStand = new HashMap<>();
    /** Ausgehobene Mulden -> der Naturblock, der vorher dort war (wird danach wieder aufgefuellt). */
    private final Map<BlockPos, BlockState> pitFill = new LinkedHashMap<>();
    /** ... und fuer welchen Block die Mulde da ist. */
    private final Map<BlockPos, BlockPos> pitFor = new HashMap<>();
    /** Gesetzte Hilfsbloecke -> der Zielblock, fuer den sie da sind. */
    private final Map<BlockPos, BlockPos> helpers = new LinkedHashMap<>();
    /** Seit wann der Zielblock eines Hilfsblocks fertig ist (erst danach abbauen). */
    private final Map<BlockPos, Long> helperReadyAt = new HashMap<>();
    /** Seit wann ein Hilfsblock (clientseitig) weg ist - erst nach der Nachkontrolle vergessen. */
    private final Map<BlockPos, Long> helperGoneAt = new HashMap<>();
    private final Map<BlockPos, Integer> helperAttempts = new HashMap<>();
    /** Hilfsbloecke, die der Server trotz mehrerer Versuche nicht abbauen liess. */
    private final List<BlockPos> stuckHelpers = new ArrayList<>();
    /**
     * Hilfsblock erst abbauen, wenn der Zielblock so lange steht: dann hat der Server
     * das Setzen sicher verarbeitet (manche Server lassen frisch Gesetztes nicht sofort los).
     */
    private static final int HELPER_DELAY = 20;
    /** So lange nach dem Abbau pruefen, ob der Hilfsblock wirklich weg bleibt. */
    private static final int HELPER_CONFIRM = 60;
    private static final int HELPER_MAX_ATTEMPTS = 8;

    private final RestockTrip restock = new RestockTrip();
    /** Abbau mit vollem Inventar: Unnoetiges per /sell verkaufen (HugoSMP) - Geld fuer XP-Flaschen & Co. */
    private final coconut.builder.mine.SellTrip sell = new coconut.builder.mine.SellTrip();
    /** Abbau: keine XP-Flaschen mehr fuers Reparieren - im /shop nachkaufen. */
    private final coconut.builder.mine.XpBuy xpBuy = new coconut.builder.mine.XpBuy();
    /** Leere Eimer an einer Wasserquelle fuellen (oder selbst eine Quelle bauen). */
    private final coconut.builder.restock.WaterRefill water = new coconut.builder.restock.WaterRefill();
    private long refillCooldownUntil;
    /** Letzter Eimer-Klick (Wasser in einen Block): Ergebnis abwarten, Daneben-Gegangenes wieder aufnehmen. */
    private BlockPos waterClickPos;
    private long waterClickAt;
    private int waterAimTries;
    private final java.util.Set<BlockPos> waterBefore = new java.util.HashSet<>();
    private static final int WATER_RESULT_WAIT = 12;
    /** Zuletzt gesetzte Wasserquelle: eine Weile beobachten, ob ihr Wasser irgendwo hinauslaeuft. */
    private BlockPos sourceWatch;
    private long sourceWatchAt;
    private static final int SPILL_WATCH = 80;
    /** Quelle bauen nur einmal je Bau versuchen. */
    private boolean springTried;

    /**
     * Gebauter Weg: Wo der normale Fussweg nicht reicht, setzt er Boden in Luecken und raeumt
     * Hindernisse weg (siehe {@link coconut.builder.path.PathFinder#findRoute}) - Schritt fuer Schritt,
     * danach laeuft er normal zum Ziel.
     */
    private final java.util.ArrayDeque<coconut.builder.path.PathFinder.RouteAction> route = new java.util.ArrayDeque<>();
    private BlockPos routeGoal;
    private final Map<BlockPos, Integer> routeTries = new HashMap<>();
    private static final int MAX_ROUTE_TRIES = 3;
    private static final int MAX_ROUTE_ACTIONS = 40;
    /** So lange muss ein gesetzter Weg-/Brueckenblock stehen, bevor er als sicher gilt. */
    private static final int SCAFFOLD_SETTLE = 8;
    private final Map<BlockPos, Long> scaffoldSeen = new HashMap<>();

    /**
     * Hilfsbruecke zu einem Bau, der frei in der Luft haengt ({@link Scaffold}). Die
     * Brueckenbloecke bleiben bis zum Schluss stehen (sonst saesse er auf dem Bau fest)
     * und werden erst abgebaut, wenn alles andere fertig ist.
     */
    private final java.util.Set<BlockPos> scaffold = new java.util.HashSet<>();
    private final java.util.Set<BlockPos> scaffoldBad = new java.util.HashSet<>();
    /** Wo er stand, als alles gebaut war - die Hilfsbruecke wird von dort aus gesehen von hinten abgebaut. */
    private BlockPos removalAnchor;
    private boolean stuckRetried;
    private BlockPos scaffoldTarget;
    private long scaffoldTriedAt = -SCAFFOLD_RETRY;
    private static final int SCAFFOLD_RETRY = 40;
    private static final int MAX_SCAFFOLD = 64;
    /** Wann zuletzt ein Warte-Zustand ins Log ging (damit Haenger im Log zu sehen sind). */
    private long idleLoggedAt = -IDLE_LOG_EVERY;
    private static final int IDLE_LOG_EVERY = 600; // 30 s

    /** Hochbauen (Saeule unter sich), wenn ein Block zu hoch liegt. */
    private final Tower tower = new Tower();
    /** Wann fuer eine Position zuletzt ueber eine Saeule nachgedacht wurde (nicht jeden Tick). */
    private final Map<BlockPos, Long> towerTried = new HashMap<>();
    /** Wann fuer eine Position zuletzt ein erreichbarer Standplatz statt einer Saeule gesucht wurde. */
    private final Map<BlockPos, Long> spotWalkTried = new HashMap<>();
    private static final int TOWER_RETRY = 200;
    /** Saeulen, von denen aus der Zielblock doch nicht ging - danach fuer ihn keine mehr. */
    private final Map<BlockPos, Integer> towerFails = new HashMap<>();
    private static final int MAX_TOWER_FAILS = 1;
    /** Laufsteg oben: hoechstens so viele Bloecke / Schritte je Saeule, Suchradius fuer naechste Bloecke. */
    private static final int MAX_WALKWAY = 16;
    private static final int MAX_TOP_MOVES = 40;
    private static final int STEP_RADIUS = 7;
    private final java.util.Set<BlockPos> stepBad = new java.util.HashSet<>();
    /** Fallengelassene Items: so weit weg aufheben, so oft je Item versuchen. */
    private static final double DROP_RADIUS = 16;
    private static final int MAX_DROP_TRIES = 3;
    private final Map<Integer, Integer> dropTries = new HashMap<>();
    /** Saeulenplaetze, von denen aus schon einmal nichts ging - dort nicht wieder hochbauen. */
    private final java.util.Set<BlockPos> badTowerBases = new java.util.HashSet<>();
    /** Hoehenplan des jetzigen Bandes (Saeulen vorab gewaehlt, siehe {@link HeightPlan}); null = noch keiner. */
    private HeightPlan heightPlan;
    /** Die geplante Saeule, auf der er gerade steht bzw. die er gerade baut (sonst null). */
    private HeightPlan.Stand towerStand;
    /** Von der geplanten Saeule aus gesetzte Bloecke (fuer die Meldung "erledigt"). */
    private int towerStandPlaced;
    /** So lange darf ein geplanter Hilfsblock auf seinen Klick warten. */
    private int pendingTicks;
    private static final int PENDING_TIMEOUT = 60;
    /** Saeulen-Kandidaten, fuer die gezaehlt wird, wie viel von oben aus geht. */
    private static final int TOWER_SCORE_PLANS = 8;
    private static final int TOWER_SCORE_CHECKS = 30;
    /** Oben auf der Saeule: so viele offene Bloecke pruefen, bevor er absteigt. */
    private static final int TOP_CHECKS = 48;
    /** Wo er zuletzt zu einem Ziel losgelaufen ist - kommt er nicht vom Fleck, bringt Laufen nichts. */
    private final Map<BlockPos, Vec3d> walkFrom = new HashMap<>();
    private final Map<BlockPos, Integer> walkVain = new HashMap<>();
    private static final int MAX_VAIN_WALKS = 2;
    /**
     * Letzte Sicherung gegen jede Art von Endlosschleife: so oft darf ein Block angegangen
     * werden, ohne dass er fertig wird (Anlaeufe, bei denen er naeher kam, zaehlen nicht).
     * Danach wird er aufgegeben - die Endmeldung nennt ihn. So endet jeder Bau.
     */
    private static final int MAX_TOUCHES = 25;
    private record Touch(int count, double dist) {}
    private final Map<BlockPos, Touch> touches = new HashMap<>();
    private static final int TOWER_BREAK_TIMEOUT = 400;
    private static final int TOWER_MAX_FAILED_JUMPS = 6;
    private long restockCooldownUntil;

    private TargetBlock current;
    private Job job = Job.BUILD;
    private PlacePlan plan;
    private int retries;
    private int sidesteps;
    private static final int MAX_SIDESTEPS = 3;

    private BlockPos breakingPos;
    private boolean breakStarted;
    private int breakTicks;

    private long lastClickTick = -PLACE_INTERVAL;
    /** Wann zuletzt ein Block fertig wurde - fuer das Aufgeben, wenn nichts mehr vorangeht. */
    private long lastProgress;
    /**
     * Wann zuletzt wirklich ein Block fertig wurde. Anders als {@link #lastProgress} setzen Aufgabe und Waechter
     * das nicht zurueck - sonst hungert die Leerlauf-Aufgabe (alle paar Sekunden) den Notausgang aus.
     */
    private long lastConfirmTick;
    private int lastConfirmed = -1;
    private static final int GIVE_UP_TICKS = 1200;
    private static final int NO_PROGRESS_LIMIT = 1800; // 90 s ohne fertigen Block trotz Material
    /** So lange (ohne Laufen) darf ein einzelner Block dauern, dann kommt erst etwas anderes dran. */
    private static final int TARGET_BUDGET = 600;
    private BlockPos budgetPos;
    private Job budgetJob;
    private int budgetTicks;
    /** Hochbauen: so viele Ticks je Block Hoehe (plus Grundzeit), dann abbrechen. */
    private static final int CLIMB_TICKS_PER_BLOCK = 80;
    /** Solange darf er auf Material warten, das nirgends zu holen ist - dann haelt er an. */
    private static final int MATERIAL_WAIT = 900;
    private long materialWaitSince = -1;
    /** Stand von confirmed beim letzten Durchgang fuer Aufgegebenes (-1 = noch keiner). */
    private int retryMark = -1;
    private int retryPasses;
    /** Abbau: Durchgaenge fuer aufgegebene Bloecke - nur, solange seit dem letzten etwas abging. */
    private int clearRetryPasses;
    private int clearRetryMark = -1;
    /** Leerlauf: Zurueckgestelltes hoechstens so oft vorzeitig freigeben. */
    private long lastEarlyRelease;
    private static final int EARLY_RELEASE = 10;
    /** Freigabe-Durchgaenge im Leerlauf hintereinander, ohne dass ein Block fertig wurde. */
    private int idleReleases;
    private int idleMark = -1;
    private static final int IDLE_RELEASES_BEFORE_GIVE_UP = 4;
    private static final int MAX_RETRY_PASSES = 8;
    private Vec3d wdPos;
    private long wdSince;
    private int wdDone = -1;
    private static final int STUCK_LIMIT = 900; // 45 s
    /** Einstellen per Rechtsklick: letzter Klick (Position, Zustand davor, Zeitpunkt), Klicks je Position. */
    private BlockPos adjustPos;
    private BlockState adjustBefore;
    private long adjustAt;
    private final Map<BlockPos, Integer> adjustTries = new HashMap<>();
    /** Wie oft ein Block schon zurueckgestellt wurde, weil er den Bot eingemauert haette. */
    private final Map<BlockPos, Integer> trapWaits = new HashMap<>();
    private static final int MAX_TRAP_WAITS = 4;
    private static final int ADJUST_WAIT = 10;
    private static final int MAX_ADJUST_CLICKS = 40;
    private int poseWait;
    private static final int POSE_TIMEOUT = 20;
    private long nextPickAt;
    /** Soll direkt als Naechstes drankommen (z.B. Pflanze auf frisch gepfluegtem Ackerboden). */
    private BlockPos followUp;
    /**
     * Der Block, zu dem er gerade laeuft: angekommen kommt genau der dran (solange er noch geht) - nicht
     * von der neuen Stelle aus etwas anderes waehlen und wieder loslaufen.
     */
    private BlockPos walkCommit;

    private record Placed(BlockPos pos, long due) {}
    /** Selbst gesetzte Bloecke, die nach {@link #RECHECK_DELAY} nochmal geprueft werden. */
    private final java.util.ArrayDeque<Placed> recheck = new java.util.ArrayDeque<>();
    private String info = "Bereit";

    // ------------------------------------------------------------------ Laden & Platzierung

    /** Schematic aus Datei (Schematic-Koordinaten). Drehung/Spiegelung werden zurueckgesetzt. */
    public void setSchematic(Schematic s) {
        layerMode = false;
        this.source = s;
        this.worldAnchored = false;
        this.rotation = BlockRotation.NONE;
        this.mirror = BlockMirror.NONE;
        rebuildPlacement();
        info = s == null ? "Keine Schematic" : s.name() + " geladen – jetzt platzieren";
    }

    /** Schematic, deren Positionen schon Weltkoordinaten sind (Litematica-Platzierung). */
    public void setWorldSchematic(Schematic s) {
        this.source = s;
        this.worldAnchored = true;
        this.origin = BlockPos.ORIGIN;
        this.rotation = BlockRotation.NONE;
        this.mirror = BlockMirror.NONE;
        rebuildPlacement();
        info = "Von Litematica übernommen (" + s.size() + " Blöcke)";
    }

    /** Liefert eine Fehlermeldung oder null. */
    public String setOrigin(BlockPos o) {
        if (worldAnchored) return "Die Position kommt aus Litematica – nur Verschieben geht hier";
        this.origin = o.toImmutable();
        rebuildPlacement();
        info = "Platziert bei " + o.toShortString() + " – bereit zum Bauen";
        return null;
    }

    public String nudge(int dx, int dy, int dz) {
        if (origin == null) return "Erst platzieren";
        origin = origin.add(dx, dy, dz);
        rebuildPlacement();
        info = "Verschoben, beginnt jetzt bei " + origin.toShortString();
        return null;
    }

    public String rotate(BlockRotation by) {
        if (worldAnchored) return "Die Drehung kommt aus Litematica – dort drehen";
        rotation = rotation.rotate(by);
        rebuildPlacement();
        info = "Gedreht auf " + rotationName(rotation) + "°";
        return null;
    }

    public String setMirror(BlockMirror m) {
        if (worldAnchored) return "Die Spiegelung kommt aus Litematica – dort spiegeln";
        mirror = m;
        rebuildPlacement();
        info = "Spiegelung: " + mirrorName(mirror);
        return null;
    }

    private void rebuildPlacement() {
        reset();
        homeY = Integer.MIN_VALUE;
        Schematic world = (source == null || origin == null) ? null
            : worldAnchored && origin.equals(BlockPos.ORIGIN) ? source
            : source.transformed(origin, mirror, rotation);
        // Fliesswasser, Blasensaeulen & Co. entstehen von selbst - nicht bauen. Die vollstaendige
        // Fassung bleibt fuer die Wasserplanung (wohin fliesst eine Quelle?) erhalten.
        placedFull = world;
        placed = world == null ? null : world.mapped(SpecialBlocks::toBuild);
        placementVersion++;
    }

    // ------------------------------------------------------------------ Steuerung

    /**
     * Neuer Auto Builder (Ebenen und Flaechen, {@link coconut.builder.layer.LayerBuilder}). Der alte Ablauf bleibt nur fuer
     * den Abbau zustaendig; zum Vergleich laesst er sich mit {@code AB_OLD_BUILDER=1} noch zum Bauen nutzen.
     */
    private static final boolean OLD_BUILD = "1".equals(System.getenv("AB_OLD_BUILDER"));
    private final coconut.builder.layer.LayerBuilder layered = new coconut.builder.layer.LayerBuilder();
    /** Baut gerade (bzw. zuletzt) der neue Ablauf? Dann kommen Anzeige und Fortschritt von dort. */
    private boolean layerMode;
    private long layeredTicks;

    public void start() {
        if (!OLD_BUILD && !mining) {
            if (source == null) { info = "Erst eine Schematic auswählen"; return; }
            if (placed == null) { info = "Erst die Schematic platzieren"; return; }
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.player == null || mc.world == null) return;
            layerMode = true;
            teamKey = coconut.builder.team.Team.key();
            String err = layered.start(coconut.builder.team.Team.partOf(placed), placed.minY(), mc.world, mc.player);
            running = layered.isRunning();
            if (err != null) info = err;
            return;
        }
        stuckHelpers.clear();
        lastProgress = ticks;
        lastConfirmTick = ticks;
        retryMark = -1;
        retryPasses = 0;
        clearRetryMark = -1;
        clearRetryPasses = 0;
        materialWaitSince = -1;
        removalAnchor = null;
        stuckRetried = false;
        accessDig.clear();
        accessTries.clear();
        railHelperFor.clear();
        accessStand.clear();
        pitFill.clear();
        pitFor.clear();
        springTried = false;
        if (source == null) { info = "Erst eine Schematic auswählen"; return; }
        if (placed == null) { info = "Erst die Schematic platzieren"; return; }
        running = true;
        info = "Baut (" + modeName() + ")";
        Map<String, Integer> skipped = new java.util.TreeMap<>();
        for (BlockState st : source.blocks().values()) {
            if (SpecialBlocks.toBuild(st) == null) skipped.merge(st.getBlock().getName().getString(), 1, Integer::sum);
        }
        if (!skipped.isEmpty()) coconut.builder.BuilderCore.LOG.info("[Builder] Wird nicht gebaut (entsteht von selbst bzw. kein Item): {}", skipped);
        coconut.builder.BuilderCore.LOG.info("[Builder] Start: {} - {} Bloecke, Ursprung {}, Drehung {}, Modus {}",
            source.name(), placed.size(), origin == null ? "-" : origin.toShortString(), rotationName(rotation), modeName());
    }

    public void stop() {
        layered.stop();
        running = false;
        stopNudge();
        walker.stop();
        standUp();
        tower.reset();
        towerStand = null;
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        restock.stop();
        sell.stop(MinecraftClient.getInstance().player);
        xpBuy.stop();
        water.stop();
        mend.stop(MinecraftClient.getInstance().player);
        route.clear();
        cancelBreak();
        Aim.clear();
        walkGoal = null;
        setCurrent(null);
        info = "Gestoppt";
        endMining();
    }

    // ------------------------------------------------------------------ Area-Miner

    /** Laeuft gerade der Abbau eines Bereichs (statt Bauen)? */
    public boolean isMining() { return mining; }

    /**
     * Den Bereich zwischen den Ecken aus {@link coconut.builder.mine.MineSelection} abbauen - von oben nach
     * unten, im 3x3-Modus nur die Mitte jedes 3x3-Feldes (von oben angeklickt). Liefert eine
     * Fehlermeldung oder null.
     */
    public String startMining() {
        if (!coconut.builder.mine.MineSelection.complete()) return "Erst beide Ecken des Abbaubereichs setzen";
        if (running) stop();
        layerMode = false;
        savedPlacement = new SavedPlacement(source, origin, rotation, mirror, worldAnchored);
        BuilderConfig cfg = BuilderConfig.get();
        source = new Schematic("Abbau");
        worldAnchored = true;
        origin = BlockPos.ORIGIN;
        rotation = BlockRotation.NONE;
        mirror = BlockMirror.NONE;
        rebuildPlacement(); // leere Schematic: nichts zu bauen, nur abzubauen
        mining = true;
        boolean grid3 = cfg.mineMode == BuilderConfig.MineMode.GRID_3X3;
        BlockPos[] box = mineBox();
        clear = new ClearIndex(box[0], box[1], grid3);
        sell.reset(); // /sell wieder versuchen (anderer Server?), Abgelehntes vergessen
        xpBuy.reset();
        minedCarry = 0;
        teamKey = coconut.builder.team.Team.key();
        stuckHelpers.clear();
        lastProgress = ticks;
        lastConfirmTick = ticks;
        retryMark = -1;
        retryPasses = 0;
        clearRetryMark = -1;
        clearRetryPasses = 0;
        materialWaitSince = -1;
        removalAnchor = null;
        stuckRetried = false;
        springTried = true;
        running = true;
        int[] s = coconut.builder.mine.MineSelection.size();
        String team = coconut.builder.team.Team.describe();
        info = "Baut ab (" + cfg.mineMode.label + "): " + s[0] + " × " + s[1] + " × " + s[2] + (team.isEmpty() ? "" : " – " + team);
        coconut.builder.BuilderCore.LOG.info("[Builder] Abbau: {} bis {} ({}x{}x{}), Modus {}", coconut.builder.mine.MineSelection.pos1().toShortString(),
            coconut.builder.mine.MineSelection.pos2().toShortString(), s[0], s[1], s[2], cfg.mineMode.label);
        return null;
    }

    /** Beim Abbau schon abgebaut, bevor das Team neu aufgeteilt wurde (der neue Index zaehlt von vorn). */
    private int minedCarry;
    /** Aufteilung, mit der Index bzw. Abbaubereich zuletzt gebaut wurden (null = neu aufteilen). */
    private String teamKey;

    /** Eigener Teil des Abbaubereichs: im Team ein Streifen entlang der laengeren Seite, sonst alles. */
    private static BlockPos[] mineBox() {
        BlockPos a = coconut.builder.mine.MineSelection.pos1(), b = coconut.builder.mine.MineSelection.pos2();
        int[] part = coconut.builder.team.Team.part();
        if (part[1] <= 1) return new BlockPos[] {a, b};
        int x0 = Math.min(a.getX(), b.getX()), x1 = Math.max(a.getX(), b.getX());
        int y0 = Math.min(a.getY(), b.getY()), y1 = Math.max(a.getY(), b.getY());
        int z0 = Math.min(a.getZ(), b.getZ()), z1 = Math.max(a.getZ(), b.getZ());
        if (x1 - x0 >= z1 - z0) {
            int[] st = coconut.builder.team.Team.strip(x0, x1, part[0], part[1]);
            return new BlockPos[] {new BlockPos(st[0], y0, z0), new BlockPos(st[1], y1, z1)};
        }
        int[] st = coconut.builder.team.Team.strip(z0, z1, part[0], part[1]);
        return new BlockPos[] {new BlockPos(x0, y0, st[0]), new BlockPos(x1, y1, st[1])};
    }

    /** Team-Liste geaendert: beim naechsten Tick neu aufteilen. */
    public void teamChanged() {
        teamKey = null;
    }

    /**
     * Neu aufteilen (jemand aus dem Team kam oder ging): beim Abbau den eigenen Streifen neu nehmen (schon
     * Ausgehobenes ist Luft und zaehlt nicht mehr), beim Bauen den Index aus dem neuen Teil neu aufbauen.
     */
    private void resplit() {
        teamKey = coconut.builder.team.Team.key();
        cancelBreak();
        stopNudge();
        walker.stop();
        walkGoal = null;
        clearCurrent();
        String now = coconut.builder.team.Team.describe();
        if (mining) {
            if (clear != null) minedCarry += clear.done();
            BlockPos[] box = mineBox();
            clear = new ClearIndex(box[0], box[1], clear != null && clear.grid3());
        } else {
            index = null;
        }
        info = "Team neu aufgeteilt – " + (now.isEmpty() ? "arbeitet allein" : now);
        coconut.builder.BuilderCore.LOG.info("[Builder] {}", info);
    }

    /** Abbau beenden: die vorher geladene Schematic wieder herstellen. */
    private void endMining() {
        if (!mining) return;
        mining = false;
        SavedPlacement s = savedPlacement;
        savedPlacement = null;
        String keep = info;
        if (s != null) {
            source = s.source();
            origin = s.origin();
            rotation = s.rotation();
            mirror = s.mirror();
            worldAnchored = s.anchored();
        } else {
            source = null;
            origin = null;
        }
        rebuildPlacement();
        info = keep;
    }

    /**
     * Die 3x3-Flaeche um {@code p} (von oben abgebaut) nimmt ihm den Boden unter den Fuessen - und
     * darunter ist nichts (Hoehle)? Dann erst woanders hinstellen, sonst faellt er hinein.
     */
    private boolean patchDropsPlayer(ClientWorld world, ClientPlayerEntity player, BlockPos p, Direction face) {
        net.minecraft.util.math.Box b = player.getBoundingBox();
        int y = (int) Math.floor(b.minY - 0.01);
        for (double x : new double[] {b.minX + 0.01, b.maxX - 0.01}) {
            for (double z : new double[] {b.minZ + 0.01, b.maxZ - 0.01}) {
                BlockPos s = BlockPos.ofFloored(x, y, z);
                int dx = Math.abs(s.getX() - p.getX()), dy = Math.abs(s.getY() - p.getY()), dz = Math.abs(s.getZ() - p.getZ());
                // Liegt der Block unter ihm in der 3x3-Flaeche (waagerecht bzw. senkrecht quer zur Flaeche)?
                boolean inPlane = switch (face.getAxis()) {
                    case Y -> dy == 0 && dx <= 1 && dz <= 1;
                    case X -> dx == 0 && dy <= 1 && dz <= 1;
                    case Z -> dz == 0 && dx <= 1 && dy <= 1;
                };
                if (!inPlane) continue;
                BlockPos below = s.down();
                if (world.getBlockState(below).getCollisionShape(world, below).isEmpty()) return true;
            }
        }
        return false;
    }

    /** So oft wartet ein 3x3-Block hoechstens darauf, dass der Block vor seiner sauberen Flaeche weg ist. */
    private static final int CLEAN_WAITS = 3;

    /** Beim 3x3-Abbau schon versucht, sich fuer eine saubere Flaeche anders hinzustellen. */
    private final java.util.Set<BlockPos> cleanViewTried = new java.util.HashSet<>();

    /** Zu einem Platz, von dem aus eine der Flaechen {@code faces} von {@code pos} sichtbar ist. */
    private boolean moveToFaces(ClientWorld world, ClientPlayerEntity player, BlockPos pos, List<Direction> faces) {
        return moveToFaces(world, player, pos, faces, Job.CLEAR);
    }

    private boolean moveToFaces(ClientWorld world, ClientPlayerEntity player, BlockPos pos, List<Direction> faces, Job forJob) {
        if (semi() || tower.active()) return false;
        SpotPlanner.Choice ch = chooseSpot(world, player, pos, PlacementSolver.STAND_EYE, false, mining, facesCheck(world, player, pos, faces));
        if (ch == null || !walkChoice(player, ch, pos, forJob)) return false;
        info = forJob == Job.CLEAR ? "Stellt sich so hin, dass die 3x3-Fläche im Bereich bleibt"
            : "Stellt sich so hin, dass er die richtige Fläche von " + pos.toShortString() + " sieht";
        return true;
    }

    /** Abbau: fuer diese Bloecke schon einmal in die Linie gelaufen (bzw. ging es nicht) - kein zweites Mal. */
    private final java.util.Set<BlockPos> lineTried = new java.util.HashSet<>();

    /**
     * In der Linie mitlaufen: steht er nicht schon auf dem Feld direkt hinter {@code target}
     * ({@link ClearIndex#lineStand}), dorthin gehen - ein Schritt je Block bzw. Querschnitt, wie ein Spieler,
     * der vor sich her abbaut. Nur wenn das Feld zu Fuss erreichbar ist und er von dort die Flaeche sieht.
     */
    private boolean followLine(ClientWorld world, ClientPlayerEntity player, BlockPos target) {
        if (tower.active() || walker.isActive()) return false;
        BlockPos ideal = clear.lineStand(world, target);
        if (ideal == null || player.getBlockPos().equals(ideal) || !lineTried.add(target)) return false;
        coconut.builder.path.PathFinder.Flood f = flood(world, player);
        double fy = f.feet(ideal);
        List<BlockPos> path = Double.isNaN(fy) ? null : f.path(ideal);
        if (path == null) return false;
        PlacementSolver.Stand st = new PlacementSolver.Stand(ideal, new Vec3d(ideal.getX() + 0.5, fy, ideal.getZ() + 0.5), false);
        List<Direction> planned = clear.plannedFaces(world, target);
        boolean sees = planned.isEmpty() ? viewCheck(world, player, target).test(st) : facesCheck(world, player, target, planned).test(st);
        if (!sees || !walkChoice(player, new SpotPlanner.Choice(st, path, 0), target, Job.CLEAR)) return false;
        info = "Läuft in der Linie mit";
        return true;
    }

    /** Sieht er von diesem Platz aus (aufrecht) eine der Flaechen {@code faces} von {@code pos}, ohne darauf zu stehen? */
    private Predicate<PlacementSolver.Stand> facesCheck(ClientWorld world, ClientPlayerEntity player, BlockPos pos, List<Direction> faces) {
        return st -> {
            if (st.feet().down().equals(pos)) return false;
            for (Direction f : faces) {
                if (Sight.visibleHit(world, player, st.eye(PlacementSolver.STAND_EYE), pos, reach, f).isPresent()) return true;
            }
            return false;
        };
    }

    /** Keine saubere Flaeche zu sehen: die sichtbare, deren 3x3-Flaeche am wenigsten ausserhalb mitnimmt. */
    private Optional<BlockHitResult> leastDamageFace(ClientWorld world, ClientPlayerEntity player, BlockPos p, double reach) {
        Optional<BlockHitResult> best = Optional.empty();
        int bestDamage = Integer.MAX_VALUE;
        for (Direction f : Direction.values()) {
            int d = clear.faceCost(world, p, f.getAxis());
            if (d >= bestDamage) continue;
            Optional<BlockHitResult> h = Sight.visibleHit(world, player, player.getEyePos(), p, reach, f);
            if (h.isPresent()) { best = h; bestDamage = d; }
        }
        return best;
    }

    /** Index neu aufbauen lassen, z.B. nach Umschalten von Mine Out. */
    public void invalidate() {
        boolean was = running;
        boolean lm = layerMode && !mining;
        reset();
        if (was && lm) start();
        else running = was;
    }

    private void reset() {
        layered.stop();
        running = false;
        eta.reset();
        walker.stop();
        restock.stop();
        water.stop();
        route.clear();
        accessDig.clear();
        walkCommit = null;
        routeTries.clear();
        routeBadNodes.clear();
        fillTries.clear();
        fillPlaced.clear();
        cancelBreak();
        Aim.clear();
        walkGoal = null;
        index = null;
        clear = null;
        setCurrent(null);
        recheck.clear();
        adjustTries.clear();
        lineTried.clear();
        gapTried.clear();
        fillForMining.clear();
        sealForMining.clear();
        trapWaits.clear();
        tower.reset();
        towerStand = null;
        towerTried.clear();
        spotWalkTried.clear();
        towerFails.clear();
        badTowerBases.clear();
        heightPlan = null;
        planMiss.clear();
        escapeOpened.clear();
        escapeExit = null;
        stepBad.clear();
        walkFrom.clear();
        walkVain.clear();
        touches.clear();
        scaffoldBad.clear();
        railHelpCells.clear();
        railHelpFails.clear();
        railHelpTriedFrom.clear();
        railHelpTopFailed.clear();
        railSupportFor.clear();
        railHelperFor.clear();
        railHelpStanding.retainAll(helpers.keySet()); // stehende bleiben markiert
        scaffoldTarget = null;
        scaffoldTriedAt = -SCAFFOLD_RETRY;
        pendingHelper = null;
        plan = null;
        retries = 0;
        flood = null;
        doableCache.clear();
        doablePos = null;
        trapPos = null;
        hardDefers.clear();
        strandRefusals.clear();
        roamTries.clear();
        roamTarget = null;
        cleanViewTried.clear();
        worldVersion++;
    }

    public boolean isRunning() { return running; }
    public String info() { return layerMode && !mining ? layered.info() : info; }
    public Schematic schematic() { return source; }
    /** Schematic in Weltkoordinaten (null ohne Ursprung). */
    public Schematic placed() { return placed; }
    /** Zaehlt bei jeder Aenderung der Platzierung hoch (fuer Caches). */
    public int placementVersion() { return placementVersion; }
    public BlockPos origin() { return origin; }
    public boolean worldAnchored() { return worldAnchored; }
    public BlockRotation rotation() { return rotation; }
    public BlockMirror mirror() { return mirror; }
    public ClearIndex clearIndex() { return clear; }
    /** Abschnitte (systematisch bauen), null ohne Index. */
    private SectionPlan sections;

    /** Rang des Abschnitts von {@code p} in der Arbeitsreihenfolge (-1 ohne Plan) - fuer Selbsttests/Anzeige. */
    public int sectionRank(BlockPos p) { return sections == null ? -1 : sections.rank(p); }

    /** Rang des Abschnitts, an dem er gerade arbeitet (-1 ohne Plan). */
    public int currentSectionRank() { return sections == null || mining ? -1 : sections.current(); }

    /** "Abschnitt 3 von 12" (leer ohne Plan). */
    public String sectionText() {
        if (layerMode && !mining) return layered.describe();
        return sections == null || mining ? "" : sections.describe();
    }

    /** Timer: Arbeitszeit und geschaetzte Restzeit. */
    public Eta eta() { return layerMode && !mining ? layered.eta() : eta; }
    private final Eta eta = new Eta();
    public boolean restocking() { return layerMode && !mining ? layered.restocking() : restock.isActive(); }
    /** Kurzprotokoll der letzten Restock-Touren (warum Kisten uebersprungen wurden). */
    public java.util.List<String> restockLog() { return restock.log(); }

    /** {korrekt, gesamt} - O(1) aus dem Index (der Sweep haelt es aktuell); beim Abbau: {abgebaut, gesamt}. */
    public int[] progress(ClientWorld world) {
        if (mining && clear != null) return new int[] {minedCarry + clear.done(), minedCarry + clear.done() + clear.remaining()};
        if (layerMode && layered.progress()[1] > 0) return layered.progress();
        if (index == null) return new int[] {0, placed == null ? 0 : placed.size()};
        return new int[] {index.confirmed(), index.total()};
    }

    public static String rotationName(BlockRotation r) {
        return switch (r) {
            case NONE -> "0";
            case CLOCKWISE_90 -> "90";
            case CLOCKWISE_180 -> "180";
            case COUNTERCLOCKWISE_90 -> "270";
        };
    }

    public static String mirrorName(BlockMirror m) {
        return switch (m) {
            case NONE -> "keine";
            case LEFT_RIGHT -> "links/rechts";
            case FRONT_BACK -> "vorne/hinten";
        };
    }

    private static String modeName() {
        return BuilderConfig.get().buildMode.label;
    }

    private static boolean semi() {
        return BuilderConfig.get().buildMode == BuilderConfig.BuildMode.SEMI_AUTO;
    }

    // ------------------------------------------------------------------ Tick-Loop

    public void tick() {
        PlacementEngine.noteInput();
        if (layerMode && !mining && layered.isRunning()) {
            // Team: kommt jemand dazu oder geht, mit dem neuen eigenen Streifen neu beginnen (alle 5 s pruefen).
            if (teamKey == null || (++layeredTicks % 100 == 0 && !BuilderConfig.get().team.isEmpty()
                && !coconut.builder.team.Team.key().equals(teamKey))) { start(); return; }
            try {
                layered.tick();
            } catch (RuntimeException e) {
                // Ein Fehler im Builder darf nie das Spiel abstuerzen lassen: anhalten und melden.
                coconut.builder.BuilderCore.LOG.error("[LayerBuilder] Fehler, angehalten", e);
                layered.stop();
                PlacementEngine.releaseAttack();
                ClientPlayerEntity pl = MinecraftClient.getInstance().player;
                if (pl != null) pl.sendMessage(net.minecraft.text.Text.literal("§6[Auto Builder] §cFehler – angehalten: §f"
                    + e.getClass().getSimpleName()), false);
            }
            if (!layered.isRunning()) running = false;
            return;
        }
        tickInner();
        fallGuard();
        // Auf/in einem Geruest heisst Ducken hinuntersinken - nie, egal wer die Taste gedrueckt hat.
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (running && p != null && coconut.builder.path.PathFinder.onScaffolding(p)) MinecraftClient.getInstance().options.sneakKey.setPressed(false);
    }

    /**
     * Letzte Sicherung gegen Runterfallen - egal, was ihn gerade bewegt (Laufen, Nachruecken, Kistentour,
     * Wasser ...): druecken Lauftasten ihn auf eine Kante zu, hinter der es tiefer geht als eine Stufe (und
     * nicht der gewollte Abstieg des Weges), jetzt ducken - geduckt geht Minecraft nicht ueber die Kante.
     * Im Stand nicht: dort faellt er nicht, und Ducken wuerde die geplanten Klicks verschieben.
     */
    /** So knapp an einer Kante (Rutschweg bis zum Abgrund) bleibt er sicherheitshalber geduckt. */
    private static final double EDGE_SLIDE = 0.15;

    private void fallGuard() {
        if (!running) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity player = mc.player;
        if (player == null || !player.isOnGround() || player.isTouchingWater() || player.getAbilities().flying) return;
        if (tower.phase == Tower.Phase.CLIMB || tower.phase == Tower.Phase.DESCEND) return; // dort gewollt senkrecht
        if (walker.openingDoor()) return; // steht still vor der Tuer; geduckt ginge sie nicht auf
        net.minecraft.client.option.GameOptions o = mc.options;
        boolean moving = o.forwardKey.isPressed() || o.backKey.isPressed() || o.leftKey.isPressed() || o.rightKey.isPressed()
            || player.getVelocity().horizontalLengthSquared() > 0.0004;
        BlockPos next = walker.isActive() ? walker.nextNode() : null;
        boolean descending = next != null && next.getY() < player.getBlockPos().getY();
        // Laeuft er auf eine Kante zu - oder steht er so knapp daran, dass schon ein kleines Rutschen (Restschwung,
        // Nachruecken auf den genauen Punkt) ihn hinunterbraechte: ducken (nicht beim gewollten Abstieg).
        if ((moving && LocalPather.wouldFall(player, next)) || (!descending && LocalPather.nearEdge(player, EDGE_SLIDE))) {
            o.sneakKey.setPressed(true);
        }
    }

    private void tickInner() {
        if (!running || placed == null) { eta.pause(); return; }
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity player = mc.player;
        ClientWorld world = mc.world;
        if (player == null || world == null) { eta.pause(); return; }
        int[] pr = progress(world);
        eta.update(pr[0], pr[1]);
        BuilderConfig cfg = BuilderConfig.get();

        if (index == null) {
            // Im Team nur der eigene Streifen; die ganze Schematic bleibt fuer Pruefungen (placed/placedFull)
            index = new TargetIndex(mining ? placed : coconut.builder.team.Team.partOf(placed), BlockPos.ORIGIN, placedFull);
            if (!mining) teamKey = coconut.builder.team.Team.key();
            // Systematisch: Abschnitt fuer Abschnitt, beginnend an der Ecke beim Spieler
            sections = index.schematic().isEmpty() ? null : new SectionPlan(index.schematic(), player.getBlockPos());
            { final SectionPlan lg = sections; BuildPlanner.layerGate = lg == null ? p -> true : lg::layerOk; }
            if (sections != null && SectionPlan.LAYERS) {
                final SectionPlan sp = sections;
                index.confirmHook = p -> {
                    int cl = sp.currentLayer();
                    if (cl < 0 || sp.band(p.getY()) == cl) return;
                    StringBuilder who = new StringBuilder();
                    int n = 0;
                    for (StackTraceElement e : new Throwable().getStackTrace()) {
                        if (e.getClassName().endsWith("TargetIndex") || e.getMethodName().startsWith("lambda")) continue;
                        who.append(e.getMethodName()).append(':').append(e.getLineNumber()).append(' ');
                        if (++n >= 4) break;
                    }
                    coconut.builder.BuilderCore.LOG.info("[Builder] EBENE: Block {} (Ebene {}) fertig waehrend Ebene {} aktuell - {}",
                        p.toShortString(), sp.band(p.getY()) + 1, cl + 1, who);
                };
            }
            if (homeY == Integer.MIN_VALUE) homeY = LocalPather.startNode(world, player).getY();
        }
        // Team: kommt jemand dazu oder geht, neu aufteilen (alle 5 s pruefen; nicht mitten auf einer Saeule)
        boolean teamCheck = teamKey == null || (ticks % 100 == 0 && !BuilderConfig.get().team.isEmpty());
        if (teamCheck && !tower.active() && !coconut.builder.team.Team.key().equals(teamKey)) {
            resplit();
            return;
        }
        if (!mining) { // beim Abbau eines Bereichs gehoert der Index dem Miner
            if (cfg.mineOut && clear == null) clear = new ClearIndex(placed);
            if (!cfg.mineOut && clear != null) { clear = null; if (job == Job.CLEAR) clearCurrent(); }
        }

        ticks++;
        if (clear != null) clear.tickClock(ticks);
        // Abbau: nachgerutschten Kies/Sand in der Naehe gleich auf die Liste (nicht erst bei der Schlusskontrolle)
        if (mining && clear != null && ticks % 10 == 0) clear.rescanNear(world, player.getBlockPos(), 7);
        // Nachruecken beim Abbau nur, solange der Abbau es jeden Tick erneuert (Essen, Laufen, Ende: loslassen).
        if (nudging && nudgeTick < ticks - 1) stopNudge();
        if (index.confirmed() != lastConfirmed) {
            if (index.confirmed() > lastConfirmed) { lastProgress = ticks; lastConfirmTick = ticks; }
            lastConfirmed = index.confirmed();
        }
        watchdog(player);
        progressGuard(world, player);
        if (ticks % 100 == 0 && !mining) diagDescent(world, player);
        // Gestorben: nicht vom Spawn aus "weiterbauen" (das Inventar liegt am Todesort) - anhalten.
        if (player.isDead() || player.getHealth() <= 0f) {
            stop();
            info = "Angehalten – der Spieler ist gestorben";
            coconut.builder.BuilderCore.LOG.info("[Builder] {} ({} von {} fertig)", info, index.confirmed(), index.total());
            return;
        }
        // Einkauf der XP-Flaschen im /shop laeuft (Menues offen): erst zu Ende
        if (xpBuy.isActive()) {
            xpBuy.tick(player);
            info = xpBuy.info();
            return;
        }
        // Ein Behaelter-Fenster ist offen, das nicht von der Nachschub-Tour stammt (z.B. Rechtsklick auf ein Fass):
        // schliessen - sonst laufen alle Inventar-Klicks ins Leere ("mismatching container") und er haengt.
        if (mc.currentScreen instanceof net.minecraft.client.gui.screen.ingame.HandledScreen<?>
            && !(mc.currentScreen instanceof net.minecraft.client.gui.screen.ingame.InventoryScreen)
            && !(mc.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen)
            && !restock.isActive() && !sell.isActive()) {
            coconut.builder.BuilderCore.LOG.info("[Builder] Fenster {} war offen - schliesst es (letzter Klick: {})",
                mc.currentScreen.getClass().getSimpleName(), PlacementEngine.lastInteract);
            player.closeHandledScreen();
            return;
        }
        // Verkauf per /sell laeuft (Fenster offen): erst zu Ende, sonst gingen Klicks ins Leere.
        if (sell.isActive()) {
            sell.tick(player, ticks);
            info = sell.info();
            return;
        }
        // Notfall vor allem anderen: unter Wasser wird die Luft knapp - erst ins Trockene.
        if (escapeWater(world, player)) return;
        // Hunger: zwischendurch essen, bevor Sprinten und Heilen aufhoeren.
        if (eatIfHungry(player)) return;
        // Auto-Mend: fast verbrauchtes Werkzeug mit Mending per XP-Flaschen reparieren (zwischen zwei Aktionen).
        if (mend.isActive()) {
            mend.tick(player);
            info = mend.info();
            return;
        }
        if (cfg.autoMend && ticks % 20 == 0 && breakingPos == null && !walker.isActive() && !tower.active()
            && player.isOnGround() && mend.start(player)) {
            clearCurrent();
            info = mend.info();
            return;
        }
        // Abbau: Werkzeug muss repariert werden, aber keine Flaschen mehr da - im /shop nachkaufen
        if (cfg.autoMend && mining && ticks % 20 == 0 && breakingPos == null && !walker.isActive() && !tower.active()
            && player.isOnGround() && needsXpBuy(player) && startXpBuy(player)) {
            cancelBreak();
            clearCurrent();
            return;
        }
        // Nach dem Setzen eines Schilds oeffnet sich der Text-Editor - leer lassen und schliessen.
        if (mc.currentScreen instanceof net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen) mc.setScreen(null);
        // Im Kreativmodus kann schnelles Springen beim Laufen das Fliegen einschalten -
        // im Flug duckt man sich nicht und steht nie still. Dann erst landen.
        if (player.getAbilities().flying) {
            player.getAbilities().flying = false;
            player.sendAbilitiesUpdate();
        }
        reach = PlacementSolver.reach(player);
        workReach = Math.max(2.5, reach - 0.8);
        index.releaseExpired(ticks);
        index.sweep(world, SWEEP_BUDGET);
        int broken = index.verify(world, VERIFY_BUDGET);
        if (broken > 0) {
            BlockPos r = index.lastReopened;
            coconut.builder.BuilderCore.LOG.info("[Builder] Fertiger Block stimmt nicht mehr, wird repariert: {} ist {} statt {}", r.toShortString(),
                world.getBlockState(r), index.stateAt(r));
        }
        recheckPlaced(world);
        if (ticks % RAIL_PARTIAL_CHECK == 0) {
            for (BlockPos r : index.checkRailPartials(world, ticks)) {
                coconut.builder.BuilderCore.LOG.info("[Builder] Vorstufe bei {} biegt sich nicht richtig: ist {} statt {} - wird neu gelegt",
                    r.toShortString(), world.getBlockState(r), index.stateAt(r));
            }
        }
        if (clear != null) {
            clear.releaseExpired(ticks);
            clear.scan(world, CLEAR_SCAN_BUDGET, ticks);
        }

        // 0) Nachschub-Tour hat Vorrang
        if (restock.isActive()) {
            restock.tick(world, player, reach);
            info = restock.info();
            if (!restock.isActive()) {
                index.releaseMaterial();
                if (!restock.stillMissing().isEmpty()) restockCooldownUntil = ticks + RESTOCK_COOLDOWN;
            }
            return;
        }

        // 0a) Wasser holen / Quelle bauen
        if (water.isActive()) {
            water.tick(world, player, reach);
            info = water.info();
            if (!water.isActive()) {
                index.releaseMaterial();
                if (water.failed()) refillCooldownUntil = ticks + 400;
                nextPickAt = 0;
            }
            return;
        }

        // 0a') Verschuettetes Wasser (Eimer-Klick daneben) sofort wieder aufnehmen
        if (checkSpill(world, player)) return;

        // 0b) Hochbauen: hinlaufen, klettern, wieder herunter
        if (tower.phase == Tower.Phase.WALK || tower.phase == Tower.Phase.CLIMB || tower.phase == Tower.Phase.DESCEND
            || tower.phase == Tower.Phase.RETRACT) {
            towerTick(world, player);
            return;
        }

        // 1) Laufen (jeden Tick)
        if (walker.isFailed() && roamTarget != null) {
            // Der Weg oben ueber das Gebaute ging doch nicht - diesen Block nicht nochmal so anlaufen.
            roamTries.put(roamTarget, MAX_ROAM_TRIES); // Weg ging nicht - fuer diesen Block nicht nochmal
            roamTarget = null;
        }
        if (walker.isFailed()) {
            if (walkGoal != null) {
                // Kein Weg dorthin - liegt der Block zu hoch, baut er sich vielleicht hoch.
                BlockState wantHere = walkGoalJob == Job.BUILD ? index.stateAt(walkGoal) : null;
                // Abbau: ueber Schluchten/Hoehlen im Boden einen Weg bauen statt aufzugeben.
                if (wantHere != null || walkGoalJob == Job.HELPER || (mining && walkGoalJob == Job.CLEAR)) {
                    BlockPos goal = walkGoal;
                    Job goalJob = walkGoalJob;
                    walker.stop();
                    walkGoal = null;
                    // Kein Fussweg: einen Weg bauen (Luecke ueberbruecken, Hindernis weg), sonst hochbauen.
                    if (tryRoute(world, player, goal, goalJob != Job.HELPER)) return;
                    if (wantHere != null && tryStartTower(world, player, new TargetBlock(goal, wantHere))) return;
                    walkGoal = goal;
                    walkGoalJob = goalJob;
                }
                switch (walkGoalJob) {
                    case CLEAR -> { if (clear != null) clear.defer(walkGoal, 80, ticks); }
                    case HELPER -> helperWalkFailed(walkGoal); // spaeter nochmal, nach ein paar Anlaeufen stehen lassen
                    case BUILD -> index.defer(walkGoal, 80, ticks, TargetIndex.Reason.NO_PATH);
                    case SCAFFOLD -> scaffoldFailed(walkGoal);
                    case STEP -> stepBad.add(walkGoal);
                    case DIG -> digFailed(walkGoal, "kein Weg zur Stelle");
                }
                info = "Kein Weg zu " + walkGoal.toShortString() + " – später nochmal";
            }
            walker.stop();
            walkGoal = null;
            walkCommit = null;
            clearCurrent();
            return;
        }
        if (walker.isActive()) {
            if (walkGoal != null && !walkExact && walker.targetReached(player, walkGoal, workReach) && !occupies(player, walkGoal)) {
                walker.stop();
                walkGoal = null;
            } else if (earlyStop && walkGoal != null && walkGoalJob == Job.BUILD && (ticks & 1) == 0
                && inClickReach(player, walkGoal) && !occupies(player, walkGoal) && player.isOnGround()
                && index.stateAt(walkGoal) != null && doableHere(world, player, new TargetBlock(walkGoal, index.stateAt(walkGoal)))) {
                // Um das Ziel ist kaum weitere Arbeit: nicht erst bis zum gewaehlten Platz laufen,
                // sondern gleich hier, sobald der Block von hier aus legal geht.
                walker.stop();
                walkGoal = null;
            } else {
                walker.step(player);
                return;
            }
        }

        // Zeitgrenze je Block: haengt er an einem einzelnen Schritt fest (Blick passt nie,
        // Item kommt nicht in die Hand, Haltung klappt nicht ...), weiter mit etwas anderem.
        if (current != null) {
            if (!current.pos().equals(budgetPos) || job != budgetJob) {
                budgetPos = current.pos();
                budgetJob = job;
                budgetTicks = 0;
            } else if (++budgetTicks > TARGET_BUDGET) {
                giveUpCurrent(player);
                return;
            }
        }

        // 2) Block wegbrechen (jeden Tick, fluessig)
        if (breakingPos != null) {
            handleBreaking(world, player);
            return;
        }

        // 3) Naechste Aktion. Hat ein Schritt nur abgehakt ("steht schon richtig",
        // "spaeter nochmal"), geht es im selben Tick mit dem naechsten Block weiter.
        if (current == null && ticks < nextPickAt) return;
        for (int n = 0; n < 3; n++) {
            if (current == null && !pickNext(world, player, cfg)) {
                if (!walker.isActive() && !restock.isActive()) nextPickAt = ticks + IDLE_PICK_DELAY;
                return;
            }
            switch (job) {
                case CLEAR -> clearStep(world, player);
                case HELPER -> helperStep(world, player);
                case BUILD -> buildStep(world, player);
                case SCAFFOLD -> scaffoldStep(world, player);
                case STEP -> stepStep(world, player);
                case DIG -> digStep(world, player);
            }
            if (current != null || !running || walker.isActive() || breakingPos != null || restock.isActive()) return;
        }
    }

    /**
     * Waechter: Ist er beschaeftigt (Ziel, Laufen, Abbau, Saeule, Kiste), bewegt sich aber
     * {@value #STUCK_LIMIT} Ticks lang nicht und kommt nicht voran, haengt er irgendwo. Dann
     * den Zustand ins Log schreiben (zur Fehlersuche) und mit etwas anderem weitermachen.
     */
    private void watchdog(ClientPlayerEntity player) {
        boolean busy = current != null || walker.isActive() || breakingPos != null || restock.isActive()
            || water.isActive() || (tower.active() && !tower.onTop());
        Vec3d p = player.getEntityPos();
        int done = index == null ? 0 : index.confirmed();
        if (!busy || wdPos == null || p.squaredDistanceTo(wdPos) > 0.25 || done != wdDone) {
            wdPos = p;
            wdSince = ticks;
            wdDone = done;
            return;
        }
        if (ticks - wdSince < STUCK_LIMIT) return;
        coconut.builder.BuilderCore.LOG.info("[Builder] Haengt seit {} s: '{}' bei {} - Ziel {} ({}), laeuft={} ({}), baut ab={}, Saeule={}, Kiste={}",
            STUCK_LIMIT / 20, info, p, current == null ? "-" : current.pos().toShortString(),
            current == null ? "-" : current.state().getBlock().getName().getString(), walker.isActive(), walker.failReason(),
            breakingPos == null ? "-" : breakingPos.toShortString(), tower.phase, restock.isActive());
        walker.stop();
        cancelBreak();
        if (restock.isActive()) restock.stop();
        if (water.isActive()) { water.stop(); refillCooldownUntil = ticks + 400; }
        if (current != null && job == Job.DIG) digFailed(current.pos(), "hing fest");
        if (tower.phase == Tower.Phase.WALK || tower.phase == Tower.Phase.CLIMB) abortTower("hing fest");
        else if (tower.phase == Tower.Phase.DESCEND || tower.phase == Tower.Phase.RETRACT) finishTower();
        if (current != null && job == Job.BUILD && index.isOpen(current.pos())) {
            index.defer(current.pos(), 200, ticks, TargetIndex.Reason.ELSEWHERE);
        }
        if (current != null && job == Job.SCAFFOLD) scaffoldFailed(current.pos());
        clearCurrent();
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        standUp();
        info = "Hing fest – macht mit etwas anderem weiter";
        wdPos = p;
        wdSince = ticks;
    }

    /**
     * Letzte Sicherung gegen Kreisen: {@value #NO_PROGRESS_LIMIT} Ticks lang kein Block fertig,
     * obwohl weder Material fehlt noch eine Kistentour laeuft? Dann alles Laufende abbrechen und
     * die Bloecke aufgeben, an denen er sich festgebissen hat (mehrfach angegangen). So endet
     * jede Schleife nach spaetestens 90 s, und jedes Mal faellt mindestens ein Block weg.
     */
    private void progressGuard(ClientWorld world, ClientPlayerEntity player) {
        if (ticks - lastProgress < NO_PROGRESS_LIMIT || restock.isActive() || water.isActive() || index.isEmpty()) return;
        // Wartet er nur ruhig auf Material, ist das kein Kreisen.
        boolean busy = current != null || walker.isActive() || breakingPos != null || tower.active();
        if (index.hasMaterialDeferred() && !busy) { lastProgress = ticks; return; }
        lastProgress = ticks;
        List<BlockPos> stuck = new ArrayList<>();
        for (Map.Entry<BlockPos, Touch> e : touches.entrySet()) {
            if (e.getValue().count() >= 2 && index.isOpen(e.getKey())) stuck.add(e.getKey());
        }
        if (current != null && job == Job.BUILD && index.isOpen(current.pos()) && !stuck.contains(current.pos())) stuck.add(current.pos());
        coconut.builder.BuilderCore.LOG.info("[Builder] Seit {} s kein Block fertig ('{}', steht bei {}) - bricht ab und gibt {} Bloecke auf: {}",
            NO_PROGRESS_LIMIT / 20, info, player.getBlockPos().toShortString(), stuck.size(), positions(stuck, 6));
        walker.stop();
        cancelBreak();
        if (tower.phase == Tower.Phase.WALK || tower.phase == Tower.Phase.CLIMB) abortTower("kein Fortschritt");
        else if (tower.active()) startDescend();
        for (BlockPos p : stuck) index.drop(p);
        route.clear();
        touches.clear();
        walkGoal = null;
        clearCurrent();
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        standUp();
    }

    /** Der aktuelle Block braucht zu lange: zurueckstellen (bzw. Weg/Bruecke abbrechen) und weiter. */
    private void giveUpCurrent(ClientPlayerEntity player) {
        BlockPos p = current.pos();
        coconut.builder.BuilderCore.LOG.info("[Builder] {} bei {} dauert zu lange ('{}') - macht erst mit anderem weiter",
            job, p.toShortString(), info);
        switch (job) {
            case BUILD -> { if (index.isOpen(p)) index.defer(p, 200, ticks, TargetIndex.Reason.NO_PLAN); }
            case CLEAR -> { if (clear != null) clear.defer(p, 200, ticks); }
            case HELPER -> {} // Versuche zaehlen dort ohnehin mit
            case SCAFFOLD -> scaffoldFailed(p);
            case STEP -> stepBad.add(p);
            case DIG -> digFailed(p, "dauert zu lange");
        }
        pendingHelper = null;
        walker.stop();
        walkGoal = null;
        cancelBreak();
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        standUp();
        clearCurrent();
        budgetPos = null;
    }

    /** Ab diesem Hungerwert (von 20) isst er, wenn er gerade nichts Heikles tut. */
    private static final int EAT_BELOW = 14;
    private boolean eating;
    private int eatTicks;

    /**
     * Essen, wenn der Hunger merklich ist und gerade nichts Heikles laeuft (kein Abbau, kein Laufen,
     * nicht in der Luft oder auf der Saeule beim Klettern). Das Essen wird direkt benutzt (kein
     * Rechtsklick auf einen Block - der koennte eine Kiste oeffnen). true = isst gerade.
     */
    private boolean eatIfHungry(ClientPlayerEntity player) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (eating) {
            if (player.isUsingItem() && ++eatTicks < 80) {
                mc.options.useKey.setPressed(true);
                info = "Isst etwas";
                return true;
            }
            mc.options.useKey.setPressed(false);
            eating = false;
            nextPickAt = 0;
            return false;
        }
        if (player.getAbilities().creativeMode || player.getHungerManager().getFoodLevel() > EAT_BELOW) return false;
        if (breakingPos != null || walker.isActive() || !player.isOnGround() || restock.isActive() || water.isActive()) return false;
        if (tower.phase == Tower.Phase.WALK || tower.phase == Tower.Phase.CLIMB || tower.phase == Tower.Phase.DESCEND) return false;
        Item food = bestFood(player);
        if (food == null) return false;
        // Waehrend des Essens ist die Benutzen-Taste gedrueckt. Ist der Bissen fertig, benutzt Vanilla noch im selben
        // Tick den Block im Fadenkreuz (Fass, Kiste, Hebel ...) - also vorher ins Leere schauen.
        float[] away = lookIntoAir(mc.world, player);
        if (away == null) return false; // ringsum Bloecke: spaeter essen
        Aim.set(away[0], away[1]);
        if (!Aim.settled()) { info = "Schaut zum Essen ins Leere"; return true; }
        if (!PlacementEngine.prepareHeld(food)) return true; // aus dem Inventar geholt - im naechsten Tick essen
        if (mc.interactionManager == null) return false;
        mc.interactionManager.interactItem(player, net.minecraft.util.Hand.MAIN_HAND);
        if (!player.isUsingItem()) return false;
        eating = true;
        eatTicks = 0;
        mc.options.useKey.setPressed(true);
        info = "Isst etwas";
        return true;
    }

    /** Eine Blickrichtung, in der bis 6 Bloecke weit nichts zum Anklicken ist (erst nach oben) - oder null. */
    private static float[] lookIntoAir(ClientWorld world, ClientPlayerEntity player) {
        if (world == null) return null;
        Vec3d eye = player.getEyePos();
        float yaw = player.getYaw();
        float[][] tries = {{yaw, -90f}, {yaw, -50f}, {yaw + 90f, -50f}, {yaw + 180f, -50f}, {yaw - 90f, -50f},
            {yaw, -10f}, {yaw + 90f, -10f}, {yaw + 180f, -10f}, {yaw - 90f, -10f}};
        for (float[] t : tries) {
            Vec3d to = eye.add(Vec3d.fromPolar(t[1], t[0]).multiply(6.0));
            var hit = world.raycast(new net.minecraft.world.RaycastContext(eye, to, net.minecraft.world.RaycastContext.ShapeType.OUTLINE,
                net.minecraft.world.RaycastContext.FluidHandling.NONE, player));
            if (hit.getType() == net.minecraft.util.hit.HitResult.Type.MISS) return t;
        }
        return null;
    }

    /** Das naechst beste unbedenkliche Essen im Inventar (meiste Saettigung), oder null. */
    private static Item bestFood(ClientPlayerEntity player) {
        Item best = null;
        int bestValue = 0;
        var main = player.getInventory().getMainStacks();
        for (int i = 0; i < main.size(); i++) {
            ItemStack st = main.get(i);
            net.minecraft.component.type.FoodComponent f = st.get(DataComponentTypes.FOOD);
            if (f == null || BAD_FOOD.contains(st.getItem())) continue;
            if (f.nutrition() > bestValue) {
                bestValue = f.nutrition();
                best = st.getItem();
            }
        }
        return best;
    }

    /** Macht krank, teleportiert oder hat Nebenwirkungen - wird nicht gegessen. */
    private static final java.util.Set<Item> BAD_FOOD = java.util.Set.of(Items.ROTTEN_FLESH, Items.SPIDER_EYE,
        Items.POISONOUS_POTATO, Items.PUFFERFISH, Items.CHORUS_FRUIT, Items.SUSPICIOUS_STEW, Items.CHICKEN);

    /** Laeuft gerade die Flucht aus dem Wasser (Luft knapp)? */
    private boolean escapingWater;

    /**
     * Ist er unter Wasser und hat nur noch zwei Drittel Luft oder weniger, laesst er alles liegen,
     * schwimmt nach oben und geht zum naechsten Platz mit dem Kopf im Trockenen. true = das laeuft.
     */
    private boolean escapeWater(ClientWorld world, ClientPlayerEntity player) {
        net.minecraft.client.option.GameOptions o = MinecraftClient.getInstance().options;
        // Im Wasser ohne Standfeld (tiefer als ein Block, Kopf unter Wasser oder treibend): von dort aus
        // findet keine Wegsuche etwas - sofort ans naechste Ufer schwimmen, nicht erst, wenn die Luft knapp wird.
        boolean adrift = player.isSubmergedInWater()
            || player.isTouchingWater() && !coconut.builder.path.PathFinder.standable(world, LocalPather.startNode(world, player));
        if (!adrift) {
            if (escapingWater) {
                escapingWater = false;
                swimTarget = null;
                o.jumpKey.setPressed(false);
                o.forwardKey.setPressed(false);
                o.sprintKey.setPressed(false);
                walker.stop();
                nextPickAt = 0;
            }
            return false;
        }
        if (!escapingWater) {
            escapingWater = true;
            escapeStart = ticks;
            coconut.builder.BuilderCore.LOG.info("[Builder] Im Wasser ohne Stand (Luft {} von {}) - schwimmt ans Ufer", player.getAir(), player.getMaxAir());
            cancelBreak();
            walker.stop();
            walkGoal = null;
            clearCurrent();
            if (tower.phase == Tower.Phase.WALK || tower.phase == Tower.Phase.CLIMB) abortTower("im Wasser");
            swimTarget = null;
        }
        // Ziel: das naechste Standfeld mit dem Kopf ueber Wasser; alle 2 s neu (Stroemung, anderes Ufer naeher).
        if (swimTarget == null || (ticks - escapeStart) % 40 == 0 || !coconut.builder.path.PathFinder.standable(world, swimTarget)) {
            swimTarget = nearestDry(world, player.getBlockPos());
        }
        o.sneakKey.setPressed(false);
        o.jumpKey.setPressed(true); // oben bleiben bzw. auftauchen; an der Kante hebt es ihn hinaus
        if (swimTarget != null) {
            Vec3d c = Vec3d.ofBottomCenter(swimTarget);
            double dx = c.x - player.getX(), dz = c.z - player.getZ();
            float yaw = (float) net.minecraft.util.math.MathHelper.wrapDegrees(Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            Aim.set(yaw, 0f);
            boolean facing = Aim.yawError() < 45f;
            o.forwardKey.setPressed(facing);
            o.sprintKey.setPressed(facing && dx * dx + dz * dz > 4); // Schwimmen ist schneller als Waten
            info = "Schwimmt ans Ufer bei " + swimTarget.toShortString();
        } else {
            o.forwardKey.setPressed(false);
            info = "Taucht auf";
        }
        return true;
    }

    /** Ufer, zu dem er gerade schwimmt (null = keins in der Naehe). */
    private BlockPos swimTarget;
    private long escapeStart;

    /**
     * Naechste Standzelle mit dem Kopf ueber Wasser (bis 8 Bloecke weit), oder null. Trockene Felder
     * zaehlen mehr als seichte (dort waere er gleich wieder langsam), und hoeher als ein Block ueber
     * den Fuessen kommt man aus dem Wasser nicht hinaus.
     */
    private static BlockPos nearestDry(ClientWorld world, BlockPos from) {
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.iterate(from.add(-8, -3, -8), from.add(8, 1, 8))) {
            double d = p.getSquaredDistance(from);
            if (!world.getFluidState(p).isEmpty()) d += 9;
            if (d >= bestD || !coconut.builder.path.PathFinder.standable(world, p)) continue;
            bestD = d;
            best = p.toImmutable();
        }
        return best;
    }

    /** Darf jetzt geklickt werden? (Mindestabstand wie bei gedrueckter Maustaste) */
    private boolean clickReady() {
        return ticks - lastClickTick >= PLACE_INTERVAL;
    }

    /** Selbst gesetzte Bloecke nachpruefen: hat der Server abgelehnt, zurueck auf die Liste. */
    private void recheckPlaced(ClientWorld world) {
        while (!recheck.isEmpty() && recheck.peek().due() <= ticks) {
            BlockPos p = recheck.poll().pos();
            if (!world.isPosLoaded(p)) continue;
            BlockState want = index.stateAt(p);
            if (want == null || WorldScanner.matches(world.getBlockState(p), want)) continue;
            if (RailSim.isRail(want)) {
                // Vorstufe: liegt (biegt sich, wenn ihre Gleisnachbarn kommen); lose: jede Form zaehlt
                if (BuildPlanner.railFit(world, index, p, null) == BuildPlanner.RailFit.PARTIAL) { index.markRailPartial(p); continue; }
                if (index.isRailLoose(p) && world.getBlockState(p).isOf(want.getBlock())) continue;
                // Liegt eine Schiene, die gerade falsch aussieht (Server-Update eines Nachbarn fehlt noch?): erst beobachten
                if (!index.isOpen(p) && world.getBlockState(p).isOf(want.getBlock())) { index.railSuspect(p, ticks); continue; }
            }
            index.reopen(p);
        }
    }

    /** So oft (Ticks) werden die Vorstufen-Schienen nachgeprueft. */
    private static final int RAIL_PARTIAL_CHECK = 10;

    /** Waehlt den naechsten Kandidaten. false = in diesem Tick nichts zu tun. */
    private boolean pickNext(ClientWorld world, ClientPlayerEntity player, BuilderConfig cfg) {
        if (index != null) index.releaseHolds(world, null); // Zielblock steht -> kurz Abgebautes wieder aufbauen
        PlacementSolver.railGuard = (t, after) -> BuildPlanner.railNeighborsOk(world, index, t, after, null, after);
        PlacementSolver.railStarts = p -> BuildPlanner.railStarts(world, index, p);
        PlacementSolver.railFallbackStarts = p -> BuildPlanner.railFallbackStarts(world, index, p);
        BuildPlanner.helperFailed = p -> railHelpFails.getOrDefault(p, 0) >= RAIL_HELP_TRIES;
        BuildPlanner.ownHelper = helpers::containsKey;
        BuildPlanner.floodSource = () -> plannerFlood(world, player);
        BuildPlanner.walkReach = workReach;
        groundedNow = mining || groundState(world, LocalPather.startNode(world, player)) != 0;
        BuildPlanner.canLeave = c -> canLeaveFrom(world, c);
        if (railPlanIndex != index) { BuildPlanner.railPlan = RailPlan.of(index); railPlanIndex = index; }
        if (BuildPlanner.railPlan != null && BuildPlanner.railPlan.isEmpty()) BuildPlanner.railPlan = null;
        BuildPlanner.helperHeld = p -> {
            if (tower.active() && tower.blocks.contains(p)) return true; // Saeule (auch in einer Bauplan-Zelle)
            BlockPos forTarget = helpers.get(p);
            return forTarget != null && !forTarget.equals(p) && index.isOpen(forTarget);
        };
        if (escapeIfStuck(world, player)) return false;    // sitzt fest (oben auf dem Bau, eingesperrt): erst hinaus
        if (routeWalkToStep(world, player)) return false; // erst zur Wegstelle, von der der naechste Schritt geplant ist
        if (routeNext(world, player)) return true;
        // Nach dem Freiraeumen (Notausgang) wirklich hinaus, bevor wieder gebaut wird
        if (route.isEmpty() && escapeExit != null && !walker.isActive()) {
            BlockPos ex = escapeExit;
            escapeExit = null;
            walker.startTo(world, player, ex);
            if (!walker.isFailed()) { info = "Geht aus dem geöffneten Gang hinaus"; return false; }
            walker.stop();
        }
        if (accessNext(world)) return true;
        if (pitNext(world, player)) return true;
        if (railHelperNext(world, player)) return true;
        if (walkCommit != null && !walker.isActive()) {
            BlockPos w = walkCommit;
            walkCommit = null;
            BlockState want = index.stateAt(w);
            if (want != null && !tower.active() && inClickReach(player, w)
                && BuildPlanner.stillWanted(world, index, MaterialManager.snapshot(player), ticks, w)) {
                setCurrent(new TargetBlock(w, want));
                job = Job.BUILD;
                plan = null;
                retries = 0;
                return true;
            }
        }
        if (followUp != null && RailSim.isRail(index.stateAt(followUp) == null ? net.minecraft.block.Blocks.AIR.getDefaultState() : index.stateAt(followUp))) {
            // Naechste Schiene im Gleisverlauf: wenn sie jetzt richtig herauskommt, sofort - sonst entscheidet der Planer.
            BlockPos f = followUp;
            followUp = null;
            BlockState want = index.stateAt(f);
            index.release(f);
            if (index.isOpen(f) && !tower.active()
                && BuildPlanner.stillWanted(world, index, MaterialManager.snapshot(player), ticks, f)) {
                if (!inClickReach(player, f)) {
                    // Ausser Reichweite: das Gleis entlang hingehen und dort weiterlegen.
                    walkTo(world, player, f, Job.BUILD);
                    if (walker.isActive()) { walkCommit = f; return false; }
                } else {
                    setCurrent(new TargetBlock(f, want));
                    job = Job.BUILD;
                    plan = null;
                    retries = 0;
                    return true;
                }
            }
        }
        if (followUp != null) {
            BlockPos f = followUp;
            followUp = null;
            BlockState want = index.stateAt(f);
            if (want != null && index.isOpen(f) && inClickReach(player, f) && !tower.active()
                && MaterialManager.snapshot(player).canBuild(SpecialBlocks.recipeFor(want))
                && !(BuildPlanner.isFluid(want) && BuildPlanner.waterMustWait(world, index, f, want, ticks))) {
                index.release(f);
                setCurrent(new TargetBlock(f, want));
                job = Job.BUILD;
                plan = null;
                retries = 0;
                return true;
            }
        }
        BlockPos helper = helperToRemove(world, player);
        if (helper != null && tower.active() && !inClickReach(player, helper)) helper = null; // vom Turm aus nicht laufen
        // Ein faelliger Hilfsblock weiter weg: erst hin, wenn hier nichts mehr zu tun ist und er
        // nicht weiter weg liegt als das naechste Bauziel - kein Extra-Weg hin und wieder zurueck.
        BlockPos farHelper = null;
        if (helper != null && !inClickReach(player, helper)) {
            farHelper = helper;
            helper = null;
        }
        if (helper != null) {
            setCurrent(new TargetBlock(helper, net.minecraft.block.Blocks.AIR.getDefaultState()));
            job = Job.HELPER;
            helperAttempts.merge(helper, 1, Integer::sum);
            plan = null;
            retries = 0;
            return true;
        }

        // Inventar voll beim Ausheben -> beim Abbau zuerst Unnoetiges per /sell verkaufen (Geld fuer XP-Flaschen),
        // sonst Ueberschuss in die Kisten, sonst Bruchstein & Co. wegwerfen
        if (clear != null && clear.hasTargets() && inventoryFull(player)) {
            if (mining && cfg.sellWhenFull && !semi() && sell.start(player, ticks)) {
                info = sell.info();
                return false;
            }
            if (tryStockpile(world, player, cfg)) return false;
            if (mining && cfg.dropJunk && ticks - lastJunkDrop >= 4 && coconut.builder.mine.MineTools.dropOneJunk(player)) {
                lastJunkDrop = ticks;
                info = "Inventar voll – wirft Bruchstein, Erde & Co. weg";
                return false;
            }
        }

        // Abbau: Erze & Co., die liegen geblieben sind (nicht beim Mitlaufen eingesammelt), aufheben
        if (mining && clear != null && clear.hasTargets() && collectOres(world, player, false)) return false;

        // Warten schon viele Bloecke auf Material: jetzt Nachschub holen (er steht noch irgendwo, von wo es geht) -
        // nicht erst, wenn sonst nichts mehr zu tun ist und er womoeglich oben auf dem Bau steht.
        if (!mining && !tower.active() && ticks - lastEarlyRestock >= EARLY_RESTOCK_GAP && sectionWaitsForMaterial()) {
            lastEarlyRestock = ticks;
            if (tryRestock(world, player, cfg)) return false;
        }

        Optional<BuildPlanner.Candidate> next = Optional.empty();
        boolean isClear = false;
        if (clear != null && clear.hasTargets()) {
            next = clear.next(world, player, workReach);
            isClear = next.isPresent();
        }
        boolean clearing = clear != null && (clear.hasTargets() || clear.firstPassRunning());
        if (next.isEmpty() && !clearing) {
            MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
            next = BuildPlanner.next(world, player, index, inv, ticks, reach, t -> clickHere(world, player, t), SectionPlan.ACTIVE ? sections : null);
        }

        // Ein faelliger Hilfsblock ist naeher als das naechste Ziel (oder es gibt keins): erst ihn.
        if (farHelper != null && !isClear && (next.isEmpty() || !next.get().reachable())) {
            if (semi()) { info = "Geh näher ran – Hilfsblock bei " + farHelper.toShortString() + " muss weg"; return false; }
            // Jetzt kommt er an ihn heran (ein erreichbarer Platz sieht ihn): dann jetzt - spaeter,
            // z.B. wenn er vom Bau herunter ist, vielleicht nicht mehr.
            SpotPlanner.Choice hc = chooseSpot(world, player, farHelper, PlacementSolver.STAND_EYE, false, false,
                viewCheck(world, player, farHelper));
            if (hc != null && walkChoice(player, hc, farHelper, Job.HELPER)) {
                info = "Geht zum Hilfsblock bei " + farHelper.toShortString();
                return false;
            }
            double dh = player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(farHelper));
            double dt = next.isEmpty() ? Double.MAX_VALUE : player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(next.get().target().pos()));
            if (next.isEmpty() || Math.sqrt(dh) <= Math.sqrt(dt) + 2) {
                walkTo(world, player, farHelper, Job.HELPER);
                return false;
            }
        }

        // Oben auf der Saeule: nur, was von hier aus geht. Sonst hoeher bauen oder herunter.
        boolean topStuck = tower.onTop() && next.isPresent() && next.get().reachable() && !isClear
            && !doableHere(world, player, next.get().target());
        if (tower.onTop() && (next.isEmpty() || !next.get().reachable() || topStuck)) {
            // Bevor er absteigt: alles, was sich von hier oben noch setzen laesst (nicht nur der
            // naechste Kandidat des Planers) - sonst geht es fuer jeden Block runter und wieder hoch.
            // Zuerst der Block, fuer den die Saeule gebaut wurde (ggf. mit Hilfsblock).
            if (!tower.targetTried && tower.target != null && index.isOpen(tower.target)) {
                tower.targetTried = true;
                setCurrent(new TargetBlock(tower.target, index.stateAt(tower.target)));
                job = Job.BUILD;
                plan = null;
                retries = 0;
                return true;
            }
            // Eben oben zu einem Block gelaufen: der ist jetzt dran (wie walkCommit am Boden) - nicht neu waehlen
            // und gleich zum naechsten laufen. Geht der Klick nicht genau, rueckt buildStep erst nach (fineAdjust).
            if (roamTarget != null && !walker.isActive()) {
                BlockPos rt = roamTarget;
                roamTarget = null;
                BlockState want = index.stateAt(rt);
                if (want != null && index.isOpen(rt) && inClickReach(player, rt)
                    && topWanted(world, MaterialManager.snapshot(player), rt)) {
                    setCurrent(new TargetBlock(rt, want));
                    job = Job.BUILD;
                    plan = null;
                    retries = 0;
                    return true;
                }
            }
            TargetBlock here = plannedFromHere(world, player);
            if (here == null) here = doableFromHere(world, player);
            if (here != null) {
                setCurrent(here);
                job = Job.BUILD;
                plan = null;
                retries = 0;
                return true;
            }
            if (next.isPresent() && !isClear) {
                TargetBlock t = next.get().target();
                // Liegt er ausserhalb der vorsichtigen Arbeits-Reichweite, aber in Klick-Reichweite
                // und laesst er sich von hier setzen: dann von hier (sonst ginge es auf und ab).
                if (inClickReach(player, t.pos()) && PlacementSolver.solve(world, player, t).isPresent()) {
                    setCurrent(t);
                    job = Job.BUILD;
                    plan = null;
                    retries = 0;
                    return true;
                }
                // Erst auf dem schon Gebauten weiter (kein Hilfsblock, kein Hoch/Runter), dann hoeher.
                if (roamOnBuild(world, player)) return false;
                if (extendTower(world, player, t)) return false;
            }
            // Auf das schon Gebaute gehen, wenn von dort aus etwas geht - statt herunter und daneben
            // wieder hoch.
            if (!isClear && roamOnBuild(world, player)) return false;
            // Hoeher statt herunter: macht ein Verlaengern der Saeule weitere offene Bloecke erreichbar
            // (z.B. die naechste Reihe einer Mauer)? Dann das - Herunter und wieder Hoch kostet viel mehr.
            if (!isClear && extendForAny(world, player)) return false;
            // Ein Hilfsblock hier oben wird gleich frei - erst abbauen, von unten kaeme er nicht mehr ran.
            if (helperDueNear(world, player)) { info = "Entfernt gleich den Hilfsblock hier oben"; return false; }
            // Oben bleiben: auf ein Stegfeld wechseln oder einen neuen Stegblock setzen, von dem aus
            // der naechste Block geht - statt herunter und fuer ihn wieder hoch.
            if (stepAlongTop(world, player)) return current != null;
            // Vom Steg aus geht nichts mehr, ueber der Saeule aber noch etwas: zurueck auf die Saeule
            // und dort hoeher bauen.
            if (!isClear && backToColumnForMore(world, player)) return false;
            startDescend();
            return false;
        }

        if (next.isEmpty()) {
            if (clearing) { info = clear.firstPassRunning() ? "Schaut sich den Bauplatz an …" : "Räumt frei – noch " + clear.remaining() + " Blöcke"; return false; }
            // Wasser fehlt und leere Eimer sind da: auffuellen (meist naeher als die Kisten).
            if (tryRefill(world, player)) return false;
            if (tryRestock(world, player, cfg)) return false;
            // Vor dem Schluss: Aufgegebenes nochmal - so lange, wie ein Durchgang etwas bringt.
            boolean allDone = index.isEmpty() && (clear == null || clear.isDone());
            if ((allDone || index.hasMaterialDeferred()) && !regularHelpersPending() && retryPass(world)) return false;
            if (allDone && !regularHelpersPending() && retryClearPass(world)) return false;
            // Hilfsbloecke, die nicht abgingen, bekommen vor der Endmeldung einen zweiten Durchgang - auch, wenn nur noch
            // Material fehlt (eine stehengebliebene Hilfsschiene haelt womoeglich genau das: Bambus-Modul "es fehlt 2x Rail").
            boolean onlyMaterial = !allDone && index.hasMaterialDeferred() && !regularHelpersPending();
            if ((allDone && !helpersPending() || onlyMaterial) && !stuckHelpers.isEmpty() && !stuckRetried) {
                stuckRetried = true;
                for (BlockPos h : stuckHelpers) {
                    if (!ClearIndex.isClear(world.getBlockState(h))) helpers.put(h, h);
                }
                stuckHelpers.clear();
                if (helpersPending()) {
                    coconut.builder.BuilderCore.LOG.info("[Builder] Versucht stehengebliebene Hilfsbloecke nochmal abzubauen");
                    return false;
                }
            }
            if (index.isEmpty() && !helpersPending() && (clear == null || clear.isDone())) {
                // Abbau fertig: vorher alles Wertvolle aus dem Bereich einsammeln
                if (mining && collectOres(world, player, true)) return false;
                // Bau: was nur an der Reihenfolge scheiterte (Blick zugebaut), mit kurzem Rueckbau nachholen
                if (!mining && tryOpenAccess(world, player, false)) return false;
                running = false;
                walker.stop();
                standUp();
                if (mining) {
                    int left = clear == null ? 0 : clear.dropped();
                    String team = coconut.builder.team.Team.describe();
                    info = "Abbau fertig" + (team.isEmpty() ? "" : " (" + team + ")") + "! " + (minedCarry + (clear == null ? 0 : clear.done()))
                        + " Blöcke abgebaut in " + Eta.format(eta.elapsedMs())
                        + (left > 0 ? ", " + left + " kam er nicht ran (Lava daneben, unerreichbar)" : "");
                    player.sendMessage(net.minecraft.text.Text.literal("§6[Auto Builder] §f" + info), false);
                    coconut.builder.BuilderCore.LOG.info("[Builder] {}", info);
                    endMining();
                    return false;
                }
                info = finishMessage(world);
                reportFinish(world, player);
                return false;
            }
            if (index.isEmpty() && helpersPending()) {
                if (removalAnchor == null) removalAnchor = groundAnchor(world, player);
                info = "Prüft, ob die Hilfsblöcke wirklich weg sind …";
                return false;
            }
            // Haengt der Bau frei in der Luft (nichts hat eine Auflage)? Dann eine Bruecke hinbauen.
            if (index.hasSupportDeferred() && tryScaffold(world, player)) return true;
            // Zu hoch fuer eine Bruecke vom Boden (schwebende Plattform): daneben hochbauen, den ersten
            // Block an die Saeule setzen und von oben bzw. auf dem Gebauten weiter.
            if (index.hasSupportDeferred() && tryTowerForFloating(world, player)) return false; // laeuft/baut hoch, kein Ziel
            // Nichts zu tun und seit einer Minute kein Block fertig geworden: was noch wartet
            // (z.B. schwebende Teile ohne Auflage), aufgeben - die Endmeldung nennt es. Haben mehrere
            // Freigabe-Durchgaenge hintereinander nichts Neues gebracht (die Wartenden warten nur
            // noch aufeinander), aendert weiteres Warten nichts - dann schon frueher.
            // Wartet eine Schiene auf eine Hilfsschiene/Stuetze, an die zu Fuss nicht heranzukommen ist: Saeule dafuer
            if (railHelpTower(world, player)) return false;
            boolean deadlocked = idleReleases >= IDLE_RELEASES_BEFORE_GIVE_UP && !tower.active() && route.isEmpty();
            if (!index.hasMaterialDeferred() && !regularHelpersPending() && (ticks - lastProgress > GIVE_UP_TICKS || deadlocked)) {
                idleReleases = 0;
                int n = index.giveUpDeferred();
                coconut.builder.BuilderCore.LOG.info("[Builder] Seit {} s kein Fortschritt - {} wartende Bloecke aufgegeben", GIVE_UP_TICKS / 20, n);
                lastProgress = ticks;
                return false;
            }
            if (index.hasMaterialDeferred() && collectDrops(world, player)) return false;
            // Nur noch Material fehlt, keine Kiste, kein Wasser und nichts am Boden hilft: aufhoeren
            // (nicht ewig warten) - mit Meldung, was fehlt.
            if (index.hasMaterialDeferred()) {
                if (materialWaitSince < 0) materialWaitSince = ticks;
                if (ticks - materialWaitSince > MATERIAL_WAIT && !regularHelpersPending()) {
                    stopForMaterial(world, player);
                    return false;
                }
            }
            // Nichts anderes zu tun: Zurueckgestelltes gleich wieder versuchen statt auf jeden Timer zu warten.
            if (!index.hasMaterialDeferred() && index.hasDeferred() && ticks - lastEarlyRelease >= EARLY_RELEASE) {
                lastEarlyRelease = ticks;
                // Zaehlen, wie oft das hintereinander ohne jeden Fortschritt passiert (siehe oben).
                idleReleases = index.confirmed() == idleMark ? idleReleases + 1 : 0;
                idleMark = index.confirmed();
                index.releaseAllNow();
                return false;
            }
            info = index.hasMaterialDeferred()
                ? "Es fehlt: " + MaterialManager.describe(missingForWaiting(player), 2)
                : "Wartet – " + index.deferredCount() + " Blöcke gehen gerade nicht";
            logIdle(player);
            return false;
        }

        BuildPlanner.Candidate c = next.get();
        materialWaitSince = -1;
        // Bevor er weitergeht: was hier noch geht (Zurueckgestelltes, gleich faellige Hilfsbloecke),
        // jetzt erledigen - sonst muesste er spaeter extra dafuer zurueckkommen.
        if (!c.reachable() && !isClear && !semi() && !tower.active() && finishHereFirst(world, player)) return current != null;
        if (overTouched(player, c.target().pos())) {
            BlockPos p = c.target().pos();
            coconut.builder.BuilderCore.LOG.info("[Builder] Gibt {} bei {} auf - {} Anlaeufe ohne Erfolg",
                isClear ? "Abbau" : c.target().state().getBlock().getName().getString(), p.toShortString(), MAX_TOUCHES);
            if (isClear) clear.drop(p);
            else index.drop(p);
            touches.remove(p);
            return false;
        }
        // Abbau: liegt der naechste Block noch nicht in Reichweite, in der Linie hinter ihn laufen. In
        // Reichweite baut er gleich ab und rueckt dabei nach (lineNudge) - durchgehend, ohne Anhalten.
        // Steht er noch oben (2 und mehr ueber dem Gang, z.B. nach dem Einstieg), erst hinunter in den Gang.
        boolean aboveLine = false;
        if (isClear && mining) {
            BlockPos ideal = clear.lineStand(world, c.target().pos());
            aboveLine = ideal != null && player.getBlockPos().getY() - ideal.getY() >= 2;
        }
        if (isClear && mining && !semi() && (!c.reachable() || aboveLine) && followLine(world, player, c.target().pos())) return false;
        if (!c.reachable()) {
            if (semi()) { info = "Geh näher ran (nächster Block bei " + c.target().pos().toShortString() + ")"; return false; }
            // Schon in echter Klick-Reichweite (nur ausserhalb der vorsichtigen Arbeits-Reichweite):
            // nicht laufen - der Bauschritt setzt von hier oder sucht sich gezielt einen Standplatz.
            // Sonst endet der Weg sofort und der Planer schickt ihn endlos wieder los.
            if (inClickReach(player, c.target().pos())) {
                setCurrent(c.target());
                job = isClear ? Job.CLEAR : Job.BUILD;
                plan = null;
                retries = 0;
                return true;
            }
            // Der Planer kennt den echten Weg: genau zur Standzelle laufen, von der aus der Block in Reichweite ist
            // (der Weg dorthin existiert). Fuehrt sicher kein Fussweg hin: gleich Saeule bzw. Weg bauen.
            // Vorher einmal mit dem Loeser pruefen, ob der Block von dort wirklich geht (das Planer-Modell kennt nur
            // den Abstand) - sonst kaeme nach der Ankunft gleich das naechste "Stellt sich anders hin". Geht es von
            // dort nicht, waehlt walkTo gleich einen geprueften Platz (Flutung + Loeser + Abdeckung).
            if (!isClear && c.stand() != null) {
                PlacementSolver.Stand st = new PlacementSolver.Stand(c.stand(), coconut.builder.path.PathFinder.standPos(world, c.stand()), false);
                if (PlacementSolver.solveAt(world, player, c.target(), null, st.pos(), true, reach).isEmpty()) {
                    walkTo(world, player, c.target().pos(), Job.BUILD);
                    if (walker.isActive()) { walkCommit = c.target().pos(); return false; }
                    // Zurueckgestellt, Saeule/Weg begonnen oder ein anderes Ziel gewaehlt - sonst (kein besserer
                    // Platz gefunden) wie bisher zur Standzelle des Planers.
                    if (walkGoal == null || current != null || tower.active() || !route.isEmpty()) return false;
                }
                if (walkToSpot(world, player, st, c.target().pos(), Job.BUILD)) {
                    walkCommit = c.target().pos();
                    info = "Läuft zu " + c.target().pos().toShortString();
                    return false;
                }
            }
            if (!isClear && c.noFootPath() && !tower.active()) {
                if (tryStartTower(world, player, c.target())) return false;
                if (tryRoute(world, player, c.target().pos(), true)) return false;
                // Weder Fussweg noch Saeule noch gebauter Weg (z.B. keine Bloecke zum Hochbauen): nicht vergeblich
                // loslaufen - zurueckstellen, der Planer nimmt etwas, das geht.
                index.defer(c.target().pos(), 100, ticks, TargetIndex.Reason.NO_PATH);
                info = "Kommt an " + c.target().pos().toShortString() + " gerade nicht heran – erst etwas anderes";
                return false;
            }
            // Zu hoch fuer jeden Standplatz am Boden? Dann gleich hochbauen statt vergeblich zu laufen.
            if (!isClear && tooHighToWalk(world, player, c.target()) && tryStartTower(world, player, c.target())) return false;
            walkTo(world, player, c.target().pos(), isClear ? Job.CLEAR : Job.BUILD);
            if (!isClear && walker.isActive()) walkCommit = c.target().pos();
            return false;
        }
        // In Reichweite, aber von hier geht keiner (der Planer nahm den nach Punkten besten): den nahen Platz waehlen, von dem
        // aus die meisten der nahen Bloecke gehen - nicht einen Platz fuer genau diesen einen (Offener Punkt 2).
        if (!isClear && GROUND_STANDS && !semi() && !tower.active() && !BuildPlanner.lastUnclickable.isEmpty()
            && BuildPlanner.lastUnclickable.get(0) == c.target() && localStandMove(world, player)) return false;
        setCurrent(c.target());
        job = isClear ? Job.CLEAR : Job.BUILD;
        plan = null;
        retries = 0;
        return true;
    }

    /**
     * Stuende er hier auf (oder in) einer eigenen Hilfsschiene bzw. ihrer Stuetze? Die stehen in der Luft neben dem Gleisfeld
     * (Bambus-Modul lauf15: auf der Stuetzenreihe x=47, 6 hoch, 5x "Sitzt fest", danach Stillstand und lose Schienen).
     */
    private boolean onRailHelp(BlockPos feet) {
        return railHelpStanding.contains(feet.down()) || railHelpStanding.contains(feet) || railSupportFor.containsKey(feet.down());
    }

    /** Vergleichsschalter (nur Tests): {@code AB_GROUNDSTAND=0} = Platz fuer genau den besten Block wie frueher. */
    static final boolean GROUND_STANDS = !"0".equals(System.getenv("AB_GROUNDSTAND"));
    /** Stand von worldVersion (eigene Klicks) beim letzten Umstellen nach Abdeckung (-1 = keins), Fehlschlaege, Pause bis. */
    private int localMoveConfirmed = -1;
    private int localMoveFails;
    private long localMovePauseUntil;
    private static final int LOCAL_MOVE_FAILS = 2, LOCAL_MOVE_PAUSE = 400;

    /**
     * Von hier geht keiner der nahen Bloecke: statt eines Platzes fuer genau den nach Punkten besten (dessen Seite dann
     * bestimmt, wohin er laeuft) den nahen Platz waehlen, von dem aus die meisten gehen - mit Kette: ein dort gesetzter Block
     * macht den naechsten anklickbar (Reihen, die aneinander haengen). 23a55c: 60 % der Umstellungen brachten hoechstens einen
     * Block; in der Kolben-Doppelreihe lief er fuer jeden Kolben auf die andere Seite statt einen Schritt auf derselben.
     * true = laeuft los (danach kommt genau der erste Block dran, siehe walkCommit).
     */
    private boolean localStandMove(ClientWorld world, ClientPlayerEntity player) {
        // Brachte das letzte Umstellen keinen fertigen Block (Weg ging nicht, Platz passte doch nicht)? Zweimal hintereinander:
        // eine Weile wie frueher - sonst stellte er sich endlos um, ohne voranzukommen (23a55c lauf13: 4000 Ticks auf der Stelle)
        if (ticks < localMovePauseUntil) return false;
        int conf = worldVersion; // jeder eigene Klick zaehlt (auch Hilfsschiene, Brueckenblock)
        if (localMoveConfirmed >= 0 && conf <= localMoveConfirmed) {
            if (++localMoveFails >= LOCAL_MOVE_FAILS) {
                localMovePauseUntil = ticks + LOCAL_MOVE_PAUSE;
                localMoveFails = 0;
                localMoveConfirmed = -1;
                coconut.builder.BuilderCore.LOG.info("[Builder] Umstellen nach Abdeckung brachte {}-mal nichts - {} Ticks wie bisher",
                    LOCAL_MOVE_FAILS, LOCAL_MOVE_PAUSE);
                return false;
            }
        } else {
            localMoveFails = 0;
        }
        localMoveConfirmed = conf;
        List<TargetBlock> cands = BuildPlanner.lastUnclickable;
        Map<PlacementSolver.Stand, TargetBlock> firstOf = new HashMap<>();
        SpotPlanner.Choice ch = chooseSpot(world, player, cands.get(0).pos(), PlacementSolver.CROUCH_EYE, true, true,
            st -> {
                // Hoch oben nur, wenn er von dort zu Fuss wieder auf den Boden kommt - sonst baute er sich oben ein
                // (Bambus-Modul lauf13: 8x "Sitzt fest" und Notausgang, vorher 0)
                if (homeY != Integer.MIN_VALUE && st.feet().getY() > homeY + 1 && groundState(world, st.feet()) != 1) return false;
                // Nicht im oder ueber Wasser (dort schwimmt er, Wege und Standplaetze stimmen nicht - 23a55c: Wasserspalte)
                if (!world.getFluidState(st.feet()).isEmpty() || !world.getFluidState(st.feet().down()).isEmpty()) return false;
                TargetBlock f = firstDoable(world, player, st, cands);
                if (f == null) return false;
                firstOf.put(st, f);
                return true;
            },
            st -> chainCover(world, player, st, cands));
        if (ch == null) return false;
        TargetBlock first = firstOf.get(ch.stand());
        if (first == null || !walkChoice(player, ch, first.pos(), Job.BUILD)) return false;
        walkCommit = first.pos();
        info = "Stellt sich anders hin, um " + first.pos().toShortString() + " und die Nachbarn zu setzen";
        return true;
    }

    /** Der erste der Kandidaten, der sich von diesem Platz aus jetzt setzen laesst - oder null. */
    private TargetBlock firstDoable(ClientWorld world, ClientPlayerEntity player, PlacementSolver.Stand st, List<TargetBlock> cands) {
        Vec3d eye = st.pos().add(0, st.edge() ? PlacementSolver.CROUCH_EYE : PlacementSolver.STAND_EYE, 0);
        double r2 = (reach + 0.6) * (reach + 0.6);
        for (TargetBlock t : cands) {
            if (eye.squaredDistanceTo(Vec3d.ofCenter(t.pos())) > r2) continue;
            if (PlacementSolver.solveAt(world, player, t, null, st.pos(), !st.edge(), reach).isPresent()) return t;
        }
        return null;
    }

    /**
     * Wie viele der Kandidaten gingen von diesem Platz aus, wenn er sie der Reihe nach setzt: was jetzt geht, und was danach
     * an einem dort gesetzten Nachbarn angeklickt werden kann (zwei Runden, der Nachbar gilt als fester Block).
     */
    private int chainCover(ClientWorld world, ClientPlayerEntity player, PlacementSolver.Stand st, List<TargetBlock> cands) {
        Vec3d eye = st.pos().add(0, st.edge() ? PlacementSolver.CROUCH_EYE : PlacementSolver.STAND_EYE, 0);
        double r2 = (reach + 0.6) * (reach + 0.6);
        java.util.Set<BlockPos> got = new java.util.HashSet<>();
        for (int pass = 0; pass < 2; pass++) {
            boolean added = false;
            for (TargetBlock t : cands) {
                if (got.contains(t.pos()) || eye.squaredDistanceTo(Vec3d.ofCenter(t.pos())) > r2) continue;
                BlockPos assume = null;
                if (pass > 0) {
                    for (Direction d : Direction.values()) if (got.contains(t.pos().offset(d))) { assume = t.pos().offset(d); break; }
                    if (assume == null) continue;
                }
                if (PlacementSolver.solveAt(world, player, t, assume, st.pos(), !st.edge(), reach).isPresent()) {
                    got.add(t.pos());
                    added = true;
                }
            }
            if (!added) break;
        }
        return got.size();
    }

    // ------------------------------------------------------------------ Phasen

    private void clearStep(ClientWorld world, ClientPlayerEntity player) {
        BlockPos pos = current.pos();
        BlockState cur = world.getBlockState(pos);
        // 3x3-Tunnel: die Mitte fehlt - erst einen Stein hineinsetzen, dann den anschlagen.
        if (mining && clear.needsFill(world, pos)) { startFill(player, pos); return; }
        if (ClearIndex.isClear(cur)) { clear.markDone(pos); clearCurrent(); return; }
        if (retries > MAX_RETRIES || cur.getHardness(world, pos) < 0) { clear.drop(pos); clearCurrent(); return; }
        // Lava/Wasser, das ins Loch liefe: erst zubauen (Seen und Hoehlen trocknen so aus)
        if (mining && BuilderConfig.get().sealFluids && sealLeak(world, player, pos)) return;
        if (mining && BuilderConfig.get().sealFluids && ClearIndex.nearLava(world, pos)) { clear.drop(pos); clearCurrent(); return; }
        if (!inClickReach(player, pos)) {
            if (semi()) { clearCurrent(); return; }
            walkTo(world, player, pos, Job.CLEAR);
            return;
        }
        startBreak(pos);
    }

    /** Hilfsblock wieder abbauen. */
    private void helperStep(ClientWorld world, ClientPlayerEntity player) {
        BlockPos pos = current.pos();
        BlockState cur = world.getBlockState(pos);
        // Weg (vorerst) oder zu viele Versuche am Stueck: freigeben - die Nachkontrolle in
        // helperToRemove entscheidet, ob er wirklich weg ist oder nochmal dran kommt.
        if (ClearIndex.isClear(cur) || cur.isReplaceable() || retries > MAX_RETRIES) {
            clearCurrent();
            return;
        }
        if (cellBuiltRight(world, pos)) { // dort steht schon der Bauplan-Block (siehe dueHelpers)
            helpers.remove(pos);
            cleanupHelper(pos);
            clearCurrent();
            return;
        }
        if (!inClickReach(player, pos)) {
            if (semi()) { clearCurrent(); return; }
            // Gezielt an einen Platz, von dem aus er den Hilfsblock sieht - sonst allgemein hin.
            if (moveToView(world, player, pos, Job.HELPER)) return;
            walkTo(world, player, pos, Job.HELPER);
            return;
        }
        // Nie einen Hilfs-/Brueckenblock abbauen, der ihm den Rueckweg nimmt (auch nicht beim Abbau
        // der Bruecke am Schluss) - dann spaeter, wenn er auf der anderen Seite steht. Bei jedem Anlauf
        // neu pruefen: musste er erst vom Block herunter, steht er jetzt vielleicht auf der falschen Seite.
        if (removalStrands(world, player, pos, !index.isEmpty())) {
            if (strandRefusals.merge(pos, 1, Integer::sum) > MAX_STRAND_REFUSALS) {
                forgetHelper(pos); // lieber stehen lassen (Endmeldung nennt ihn) als sich abschneiden
            } else {
                helperReadyAt.put(pos, ticks + HELPER_STRAND_WAIT);
                helperAttempts.merge(pos, -1, Integer::sum);
            }
            clearCurrent();
            return;
        }
        startBreak(pos);
    }

    private void buildStep(ClientWorld world, ClientPlayerEntity player) {
        BlockPos pos = current.pos();
        BlockState desired = current.state();
        BlockState cur = world.getBlockState(pos);

        // Eben gesetzte Schiene: der Client zeigt erst die rohe Setz-Form (nach Blickrichtung), die echte Form (Kurve,
        // Steigung, verbunden) kommt mit dem Server-Update - bis dahin weder bestaetigen noch abbauen.
        boolean railJustSet = pos.equals(railSettlePos) && ticks < railSettleUntil && RailSim.isRail(desired) && cur.isOf(desired.getBlock());
        if (railJustSet && railSettleWait && RailSim.shape(cur) == railSettleRaw && ticks < railSettleUntil - RAIL_KEEP + RAIL_SETTLE) {
            info = "Wartet auf die Form der Schiene bei " + pos.toShortString();
            return;
        }
        // schon korrekt? Dann ggf. noch einstellen (Verzoegerung, Modus, Ton, Hebel, Tuer ...)
        if (WorldScanner.matches(cur, desired)) {
            int clicks = WorldScanner.adjustClicks(cur, desired);
            if (clicks == 0) {
                index.markCorrect(pos);
                if (RailSim.isRail(desired)) wakeRailDependents(pos);
                // Schiene: gleich die naechste im Verlauf des Gleises - sie verbindet sich direkt mit dieser.
                if (RailSim.isRail(desired)) {
                    for (BlockPos q : BuildPlanner.trackNeighbors(index, pos, desired)) {
                        if (index.isOpen(q)) { followUp = q; break; }
                    }
                }
                clearCurrent();
                return;
            }
            adjustStep(world, player, pos, cur, desired, clicks);
            return;
        }
        if (RailSim.isRail(desired) && cur.isOf(desired.getBlock())) {
            // Vorstufe: nur mit gewollten Nachbarn verbunden, die fehlenden kommen noch - liegt; gleich weiter im Gleis
            if (BuildPlanner.railFit(world, index, pos, null) == BuildPlanner.RailFit.PARTIAL) {
                index.markRailPartial(pos);
                coconut.builder.BuilderCore.LOG.info("[Builder] Schiene bei {} liegt vorerst als {} (Vorstufe, wird {}, wenn ihre Gleisnachbarn kommen)",
                    pos.toShortString(), RailSim.shape(cur), RailSim.shape(desired));
                for (BlockPos q : BuildPlanner.trackNeighbors(index, pos, desired)) {
                    if (index.isOpen(q)) { followUp = q; break; }
                }
                clearCurrent();
                return;
            }
            // "Trotzdem gelegt": jede Form zaehlt - nicht als falschen Block wieder abbauen
            if (index.isRailLoose(pos)) {
                index.markCorrect(pos);
                wakeRailDependents(pos);
                clearCurrent();
                return;
            }
        }
        // im eigenen Zielblock stehen -> erst zur Seite gehen (begrenzt, sonst spaeter nochmal)
        if (occupies(player, pos)) {
            if (semi()) { info = "Geh einen Schritt zur Seite – du stehst im Weg"; clearCurrent(); return; }
            if (++sidesteps > MAX_SIDESTEPS) { index.defer(pos, 60, ticks, TargetIndex.Reason.NO_PATH); clearCurrent(); return; }
            walkTo(world, player, pos, Job.BUILD);
            return;
        }
        // zu viele Versuche -> in Ruhe lassen (kein Endlos-Kreis)
        if (retries > MAX_RETRIES) { block(pos); return; }
        // zwischenzeitlich ausser Reichweite?
        // Nur hinlaufen, wenn der Block ausserhalb der echten Klick-Reichweite liegt. Liegt er
        // drin, entscheidet der Solver (ggf. mit Standplatz-Suche), ob es von hier aus geht -
        // sonst schickte die vorsichtigere Arbeits-Reichweite ihn vom gewaehlten Platz weg.
        if (!inClickReach(player, pos)) {
            if (semi()) { clearCurrent(); return; }
            walkTo(world, player, pos, Job.BUILD);
            return;
        }

        SpecialBlocks.Post post = SpecialBlocks.recipeFor(desired).post();
        boolean baseOk = post != SpecialBlocks.Post.NONE && baseIsExpected(cur, desired, post);

        // Wasserquelle dort, wo etwas Trockenes hin soll (Schild/Falltuer/Stufe als Wassersperre): gesetzt wuerde
        // es durchnaesst und liesse Wasser heraus - nie richtig. Erst mit einem leeren Eimer schoepfen.
        if (isWaterSource(world, pos) && !BuildPlanner.isFluid(desired) && desired.contains(net.minecraft.state.property.Properties.WATERLOGGED)
            && !desired.get(net.minecraft.state.property.Properties.WATERLOGGED) && coconut.builder.restock.WaterRefill.count(player, Items.BUCKET) > 0) {
            scoopStep(world, player, pos);
            return;
        }

        // Eben selbst gelegte Schiene sieht falsch aus: nicht gleich abbauen (bei Verzug kommt die Server-Form spaeter;
        // mit schnellem Werkzeug waere sie sonst weg, obwohl sie auf dem Server richtig liegt) - kurz abwarten
        if (railJustSet) {
            info = "Wartet auf die Form der Schiene bei " + pos.toShortString();
            return;
        }
        // Falscher Block im Weg -> erst wegbrechen (ausser unzerstoerbar)
        if (!cur.isAir() && !cur.isReplaceable() && !baseOk) {
            if (cur.getHardness(world, pos) < 0) { block(pos); return; }
            if (RailSim.isRail(desired) && cur.isOf(desired.getBlock()) && !railRebuildCounted) { // Schiene neu legen (einmal je Anlauf)
                index.countRailRebuild(pos);
                railRebuildCounted = true;
            }
            startBreak(pos);
            return;
        }

        // Folgeaktion (Farmland/Path/Waterlog) auf vorhandenem Grundblock
        if (post != SpecialBlocks.Post.NONE && baseOk) {
            Optional<BlockHitResult> vis = Sight.visibleHit(world, player, player.getEyePos(), pos, reach);
            boolean usable = vis.isPresent() && (post != SpecialBlocks.Post.HOE && post != SpecialBlocks.Post.SHOVEL
                || vis.get().getSide() != Direction.DOWN);
            if (!usable) {
                if (!moveToView(world, player, pos, Job.BUILD)) {
                    index.defer(pos, 60, ticks, TargetIndex.Reason.NO_PLAN);
                    clearCurrent();
                }
                return;
            }
            if (post == SpecialBlocks.Post.WATERLOG && maybeBuildSpring(world, player)) return;
            SpecialBlocks.Recipe recipe = SpecialBlocks.recipeFor(desired);
            if (!MaterialManager.snapshot(player).hasFor(recipe)) {
                // Keine Hacke/Schaufel/kein Wassereimer: nicht ewig "in die Hand nehmen", sondern
                // als fehlendes Material zurueckstellen - das loest den Restock aus.
                index.defer(pos, 120, ticks, TargetIndex.Reason.NO_MATERIAL);
                clearCurrent();
                return;
            }
            if (post == SpecialBlocks.Post.WATERLOG) {
                // Das Wasser im Block laeuft wie aus einer Quelle heraus: erst wenn sein Bereich eingefasst
                // ist (sonst z.B. durch die Nachbar-Falltuer, die noch fehlt, nach unten weg).
                if (!pos.equals(waterClickPos) && BuildPlanner.waterMustWait(world, index, pos, desired, ticks)) {
                    clearCurrent();
                    return;
                }
                waterlogStep(world, player, pos, vis.get());
                return;
            }
            // Kessel fuellen / Topf bestuecken ist ein Block-Klick - geduckt wuerde stattdessen gesetzt.
            if ((post == SpecialBlocks.Post.FILL || post == SpecialBlocks.Post.POT) && !pose(player, false)) { info = "Richtet sich auf"; return; }
            aimAt(player, vis.get().getPos());
            if (!PlacementEngine.preparePost(recipe)) {
                if (!MaterialManager.snapshot(player).hasFor(recipe)) { index.defer(pos, 120, ticks, TargetIndex.Reason.NO_MATERIAL); clearCurrent(); }
                else info = "Nimmt Werkzeug in die Hand";
                return;
            }
            if (Aim.settled() && clickReady()) {
                info = "Bearbeitet Block bei " + pos.toShortString();
                PlacementEngine.doPost(post, vis.get());
                lastClickTick = ticks; worldVersion++;
                // Frischer Ackerboden ohne Pflanze und ohne Wasser trocknet schnell wieder zu Erde aus -
                // soll darauf etwas wachsen, das gleich als Naechstes setzen.
                if (post == SpecialBlocks.Post.HOE && index.isOpen(pos.up())) followUp = pos.up();
                recheck.add(new Placed(pos, ticks + RECHECK_DELAY));
                retries++;
            }
            return;
        }

        // Nicht einmauern: nahm dieser Block ihm den letzten Ausweg, erst anderes bauen und ihn
        // spaeter von aussen setzen (nach ein paar Versuchen trotzdem).
        boolean trap = wouldTrap(world, player, pos, desired);
        if (!trap) escapeOpened.remove(pos);
        if (trap && (tower.active() || escapeOpened.contains(pos) || trapWaits.merge(pos, 1, Integer::sum) <= MAX_TRAP_WAITS)) {
            info = "Würde sich einmauern – setzt " + pos.toShortString() + " später von außen";
            index.defer(pos, 100, ticks, TargetIndex.Reason.ELSEWHERE);
            clearCurrent();
            return;
        }

        // Grundblock setzen
        placeBase(world, player, pos);
    }

    /**
     * Schnitte der Block ihn vom Rest ab? Verglichen wird, wie viele Standzellen er von hier aus
     * erreicht (bis {@value #TRAP_CAP}), vorher und nachher. Faellt die Zahl deutlich - der Block
     * schliesst die letzte Luecke einer Mauer, eines Raums, eines Schachts um ihn herum -, setzt
     * er ihn spaeter von der anderen Seite. Bloecke, die keine Standzelle beruehren, koennen
     * nichts abschneiden und werden gar nicht erst gerechnet.
     */
    private boolean wouldTrap(ClientWorld world, ClientPlayerEntity player, BlockPos pos, BlockState state) {
        BlockPos feet = LocalPather.startNode(world, player);
        if (tower.active()) {
            // Oben auf der Saeule ist sie selbst der Abstieg. Unterwegs auf dem Gebauten: der Weg zurueck zur Saeule
            // muss bleiben (sonst steht er ohne Abstieg oben).
            if (tower.phase != Tower.Phase.TOP || tower.base == null) return false;
            BlockPos colFeet = tower.columnTop().up();
            if (feet.equals(colFeet) || tower.walkway.contains(feet.down())) return false;
            if (BuildPlanner.isFluid(state) || state.getCollisionShape(world, pos).isEmpty()) return false;
            return coconut.builder.path.PathFinder.findTo(world, feet, colFeet) != null
                && coconut.builder.path.PathFinder.findTo(withBlock(world, pos, state), feet, colFeet) == null;
        }
        if (pos.equals(trapPos) && feet.equals(trapFeet) && trapVersion == worldVersion) return trapResult;
        boolean result = false;
        boolean touchesWalk = false;
        // Wasser: zaehlt wie eine Wand fuer alles, was laut Schematic von hier aus nass wird (mit dem Kopf unter
        // Wasser ist kein Standfeld) - sonst wassert er sich in einem Kanal selbst ein.
        if (BuildPlanner.isFluid(state)) return wouldFlood(world, pos, feet);
        for (int dy = 0; dy <= 3 && !touchesWalk; dy++) touchesWalk = coconut.builder.path.PathFinder.standable(world, pos.down(dy));
        if (touchesWalk && state.getCollisionShape(world, pos).isEmpty()) touchesWalk = false; // Teppich-/Pflanzen-artig: blockiert nicht
        if (touchesWalk) {
            int before = coconut.builder.path.PathFinder.regionSize(world, feet, TRAP_CAP);
            int after = coconut.builder.path.PathFinder.regionSize(withBlock(world, pos, state), feet, TRAP_CAP);
            // Ein Block nimmt selbst bis zu drei Standzellen weg (Fuesse, Kopf, Sprungraum) - mehr heisst abgeschnitten.
            result = after < TRAP_CAP && after < before - 3;
            // Steht er schon in einer kleinen Tasche ohne Ausgang: jede weitere Verkleinerung mauert ihn ein (sonst
            // schrumpft sie Block fuer Block auf eine einzige Zelle)
            if (!result && before <= POCKET_MAX && placed != null
                && !coconut.builder.path.PathFinder.reachesOutside(world, feet, placed.minX(), placed.minZ(), placed.maxX(), placed.maxZ(), OUTSIDE_NODES)
                && after < before) result = true;
            // Steht er in der Grundflaeche des Baus: auch ein grosser Innenraum ist eine Falle, wenn dieser Block den
            // letzten Weg hinaus schliesst (zu den Kisten, zum Rest des Baus). Kam er vorher hinaus und nachher nicht.
            // Kam er bisher auf echten Boden (neben dem Bau) und mit diesem Block nicht mehr: ebenfalls eine Falle.
            if (!result && placed != null && groundState(world, feet) == 1
                && coconut.builder.path.PathFinder.reachesGround(withBlock(world, pos, state), feet, placed.minX(), placed.minZ(),
                    placed.maxX(), placed.maxZ(), this::naturalFloor, OUTSIDE_NODES) == 0) result = true;
            if (!result && placed != null) {
                int x0 = placed.minX() - 1, x1 = placed.maxX() + 1, z0 = placed.minZ() - 1, z1 = placed.maxZ() + 1;
                if (feet.getX() > x0 && feet.getX() < x1 && feet.getZ() > z0 && feet.getZ() < z1
                    && !coconut.builder.path.PathFinder.reachesOutside(withBlock(world, pos, state), feet, x0 + 1, z0 + 1, x1 - 1, z1 - 1, OUTSIDE_NODES)
                    && coconut.builder.path.PathFinder.reachesOutside(world, feet, x0 + 1, z0 + 1, x1 - 1, z1 - 1, OUTSIDE_NODES)) {
                    result = true;
                }
            }
        }
        trapPos = pos;
        trapFeet = feet;
        trapVersion = worldVersion;
        trapResult = result;
        return result;
    }

    /**
     * Wassert er sich mit dieser Quelle ein? Alle Zellen, die laut Schematic zusammenhaengend Wasser werden (bis 6
     * weit), gelten als versperrt; kam er vorher aus dem Bau hinaus und dann nicht mehr, setzt er sie von aussen.
     * Steht er selbst in einer kuenftig nassen Zelle: erst heraus.
     */
    private boolean wouldFlood(ClientWorld world, BlockPos pos, BlockPos feet) {
        if (placed == null || index == null) return false;
        java.util.Set<BlockPos> wet = new java.util.HashSet<>();
        java.util.ArrayDeque<BlockPos> q = new java.util.ArrayDeque<>();
        q.add(pos);
        wet.add(pos);
        while (!q.isEmpty() && wet.size() < 64) {
            BlockPos c = q.poll();
            for (Direction d : Direction.values()) {
                BlockPos n = c.offset(d);
                if (wet.contains(n) || n.getManhattanDistance(pos) > 6) continue;
                if (index.fluidAt(n, net.minecraft.fluid.Fluids.WATER) || index.fluidAt(n, net.minecraft.fluid.Fluids.LAVA)) {
                    wet.add(n);
                    q.add(n);
                }
            }
        }
        if (wet.contains(feet) || wet.contains(feet.up())) return true;
        boolean near = false;
        for (BlockPos w : wet) if (w.getSquaredDistance(feet) <= 16) near = true;
        if (!near) return false; // weit weg vom kuenftigen Wasser: kann ihn nicht einschliessen
        BlockState wall = net.minecraft.block.Blocks.STONE.getDefaultState();
        net.minecraft.world.BlockView view = new net.minecraft.world.BlockView() {
            @Override public net.minecraft.block.entity.BlockEntity getBlockEntity(BlockPos p) { return world.getBlockEntity(p); }
            @Override public BlockState getBlockState(BlockPos p) { return wet.contains(p) ? wall : world.getBlockState(p); }
            @Override public net.minecraft.fluid.FluidState getFluidState(BlockPos p) { return world.getFluidState(p); }
            @Override public int getHeight() { return world.getHeight(); }
            @Override public int getBottomY() { return world.getBottomY(); }
        };
        int x0 = placed.minX(), z0 = placed.minZ(), x1 = placed.maxX(), z1 = placed.maxZ();
        return coconut.builder.path.PathFinder.reachesOutside(world, feet, x0, z0, x1, z1, OUTSIDE_NODES)
            && !coconut.builder.path.PathFinder.reachesOutside(view, feet, x0, z0, x1, z1, OUTSIDE_NODES);
    }

    /** Die Welt, als stuende bei {@code pos} schon {@code state}. */
    private static net.minecraft.world.BlockView withBlock(ClientWorld world, BlockPos pos, BlockState state) {
        return new net.minecraft.world.BlockView() {
            @Override public net.minecraft.block.entity.BlockEntity getBlockEntity(BlockPos p) { return world.getBlockEntity(p); }
            @Override public BlockState getBlockState(BlockPos p) { return p.equals(pos) ? state : world.getBlockState(p); }
            @Override public net.minecraft.fluid.FluidState getFluidState(BlockPos p) {
                return p.equals(pos) ? state.getFluidState() : world.getFluidState(p);
            }
            @Override public int getHeight() { return world.getHeight(); }
            @Override public int getBottomY() { return world.getBottomY(); }
        };
    }

    /** Den gesetzten Block per Rechtsklick einstellen - ein Klick je Aufruf, dann auf das Ergebnis warten. */
    private void adjustStep(ClientWorld world, ClientPlayerEntity player, BlockPos pos, BlockState cur, BlockState desired, int clicks) {
        int tries = adjustTries.getOrDefault(pos, 0);
        if (tries > MAX_ADJUST_CLICKS) {
            coconut.builder.BuilderCore.LOG.info("[Builder] {} bei {} laesst sich nicht einstellen (z.B. von Redstone gesteuert)",
                desired.getBlock().getName().getString(), pos.toShortString());
            index.markCorrect(pos); // Block steht; Einstellung aufgegeben
            clearCurrent();
            return;
        }
        // Nach einem Klick erst das Ergebnis abwarten (bei Notenblock/Hebel kommt es vom Server).
        if (pos.equals(adjustPos) && cur.equals(adjustBefore) && ticks - adjustAt < ADJUST_WAIT) {
            info = "Stellt " + desired.getBlock().getName().getString() + " ein …";
            return;
        }
        if (!inClickReach(player, pos)) {
            if (semi()) { clearCurrent(); return; }
            walkTo(world, player, pos, Job.BUILD);
            return;
        }
        // Aufrecht klicken - geduckt wuerde mit einem Block in der Hand gesetzt statt eingestellt.
        if (!PlacementSolver.canStand(world, player)) { index.defer(pos, 60, ticks, TargetIndex.Reason.ELSEWHERE); clearCurrent(); return; }
        // Zweite Stufenhaelfte: nur ueber die richtige Flaeche (untere Haelfte von oben, obere von unten)
        Direction addFace = WorldScanner.slabAddFace(cur, desired);
        Optional<BlockHitResult> vis = addFace != null
            ? Sight.visibleHit(world, player, player.getEyePos(), pos, reach, addFace)
            : Sight.visibleHit(world, player, player.getEyePos(), pos, reach);
        if (vis.isEmpty()) {
            if (addFace != null ? moveToFaces(world, player, pos, List.of(addFace), Job.BUILD) : moveToView(world, player, pos, Job.BUILD)) return;
            index.defer(pos, 60, ticks, tower.active() ? TargetIndex.Reason.ELSEWHERE : TargetIndex.Reason.NO_PLAN);
            clearCurrent();
            return;
        }
        if (!pose(player, false)) { info = "Richtet sich auf"; return; }
        aimAt(player, vis.get().getPos());
        if (WorldScanner.adjustByAdding(desired)) {
            // Mehr Stueck in denselben Block: dasselbe Item nochmal hineinsetzen.
            Item item = SpecialBlocks.recipeFor(desired).placeItem();
            if (!MaterialManager.has(player, item)) {
                index.defer(pos, 120, ticks, TargetIndex.Reason.NO_MATERIAL);
                clearCurrent();
                return;
            }
            if (!PlacementEngine.prepareHeld(item)) { info = "Nimmt " + item.getName().getString() + " in die Hand"; return; }
        } else {
            PlacementEngine.selectNonBlockHand();
        }
        if (!Aim.settled() || !clickReady() || movingForClick(player)) { info = "Zielt auf " + pos.toShortString(); return; }
        PlacementEngine.useBlock(vis.get());
        lastClickTick = ticks; worldVersion++;
        adjustTries.merge(pos, 1, Integer::sum);
        adjustPos = pos;
        adjustBefore = cur;
        adjustAt = WorldScanner.adjustPredicted(desired) ? ticks - ADJUST_WAIT : ticks; // vorhergesagt: nicht warten
        info = "Stellt " + desired.getBlock().getName().getString() + " bei " + pos.toShortString() + " ein (noch " + (clicks - 1) + ")";
    }

    private void startBreak(BlockPos pos) {
        retries++;
        breakingPos = pos;
        breakStarted = false;
        breakTicks = 0;
    }

    private void handleBreaking(ClientWorld world, ClientPlayerEntity player) {
        BlockPos p = breakingPos;
        if (current == null || !p.equals(current.pos())) { cancelBreak(); return; }

        BlockState cur = world.getBlockState(p);
        boolean gone = switch (job) {
            case CLEAR -> ClearIndex.isClear(cur);
            case HELPER -> ClearIndex.isClear(cur) || cur.isReplaceable();
            case BUILD -> cur.isAir() || cur.isReplaceable() || WorldScanner.matches(cur, current.state())
                || RailSim.isRail(current.state()) && cur.isOf(current.state().getBlock())
                   && BuildPlanner.railFit(world, index, p, null) != BuildPlanner.RailFit.WRONG;
            case SCAFFOLD, STEP -> true; // wird nie abgebaut
            case DIG -> ClearIndex.isClear(cur) || cur.isReplaceable();
        };
        if (gone) {
            // Mit der Spitzhacke im 3x3-Modus: die Nachbarn verschwinden erst mit den Server-Updates
            if (mining && job == Job.CLEAR && clear != null && clear.grid3()
                && player.getMainHandStack().isIn(net.minecraft.registry.tag.ItemTags.PICKAXES)) clear.broke(p);
            cancelBreak(); // weg -> naechste Aktion setzt bzw. hakt ab
            return;
        }
        if (++breakTicks > (job == Job.DIG ? DIG_TIMEOUT : BREAK_TIMEOUT)) {
            cancelBreak();
            info = "Block bei " + p.toShortString() + " geht nicht ab";
            if (job == Job.DIG) { digFailed(p, "Block geht nicht ab"); clearCurrent(); }
            return;
        }
        if (!inClickReach(player, p)) {
            cancelBreak();
            if (!semi()) walkTo(world, player, p, job);
            else clearCurrent();
            return;
        }
        // Nie den Block abbauen, auf dem er steht - erst zur Seite gehen.
        if (standsOn(player, p)) {
            cancelBreak();
            if (moveToView(world, player, p, job)) { info = "Geht vom Block herunter, bevor er ihn abbaut"; return; }
            switch (job) {
                case CLEAR -> { if (clear != null) clear.defer(p, 80, ticks); }
                case HELPER -> helperWalkFailed(p);
                case BUILD -> index.defer(p, 60, ticks, TargetIndex.Reason.NO_PATH);
                case DIG -> digFailed(p, "steht darauf");
                default -> {}
            }
            info = "Steht auf " + p.toShortString() + " – später nochmal";
            clearCurrent();
            return;
        }
        // Nur eine Flaeche anschlagen, die man wirklich sieht - nicht durch andere Bloecke. Beim
        // 3x3-Abbau eine, deren 3x3-Flaeche im Bereich bleibt (innen von oben, an der Kante seitlich).
        // Erde, Kies & Co. nimmt die 3x3-Spitzhacke nicht mit - die gehen einzeln mit der Schaufel (jede Flaeche recht).
        List<Direction> clean = mining && job == Job.CLEAR && clear != null && clear.grid3()
            && !coconut.builder.mine.MineTools.shovelFor(player.getInventory(), cur) ? clear.cleanFaces3x3(world, p) : null;
        Optional<BlockHitResult> vis = Optional.empty();
        if (clean != null) {
            // Tunnel: zuerst die geplante Flaeche (Querschnitt vor ihm, Grube von oben, Einstieg von der
            // Seite); sieht er sie nicht, einmal dorthin, wo er sie sieht.
            List<Direction> planned = clear.plannedFaces(world, p);
            for (Direction f : planned) {
                vis = Sight.visibleHit(world, player, player.getEyePos(), p, reach, f);
                if (vis.isPresent()) break;
            }
            if (vis.isEmpty() && !planned.isEmpty() && cleanViewTried.add(p) && moveToFaces(world, player, p, planned)) {
                info = "Stellt sich für den nächsten 3x3-Schlag hin";
                cancelBreak();
                return;
            }
            for (int i = 0; vis.isEmpty() && i < clean.size(); i++) {
                vis = Sight.visibleHit(world, player, player.getEyePos(), p, reach, clean.get(i));
            }
            // Die sauberen Flaechen verdeckt noch ein Block aus dem Bereich (z.B. Kies davor, der einzeln
            // mit der Schaufel geht): erst den abbauen, dieser kommt gleich wieder dran.
            if (vis.isEmpty() && clear.coveredInside(world, p, clean) && clear.deferrals(p) < CLEAN_WAITS) {
                cancelBreak();
                clear.defer(p, 30, ticks);
                info = "Erst den Block davor – sonst ginge die 3x3-Fläche aus dem Bereich";
                clearCurrent();
                return;
            }
            // Von hier sieht er keine saubere Flaeche: einmal gezielt dorthin, wo er eine sieht.
            if (vis.isEmpty() && !clean.isEmpty() && cleanViewTried.add(p) && moveToFaces(world, player, p, clean)) {
                cancelBreak();
                return;
            }
            if (vis.isEmpty()) vis = leastDamageFace(world, player, p, reach);
        }
        if (vis.isEmpty()) vis = Sight.visibleHit(world, player, player.getEyePos(), p, reach);
        boolean cleanClick = clean != null && vis.isPresent() && clean.contains(vis.get().getSide());
        // 3x3-Abbau: nie so, dass die Flaeche ihm den Boden ueber einer Hoehle wegnimmt.
        if (cleanClick && patchDropsPlayer(world, player, p, vis.get().getSide())) {
            cancelBreak();
            if (moveToView(world, player, p, job)) { info = "Stellt sich woanders hin – darunter ist eine Höhle"; return; }
            clear.defer(p, 80, ticks);
            clearCurrent();
            return;
        }
        if (vis.isEmpty()) {
            cancelBreak();
            if (fineAdjust(player, p)) return;
            if (moveToView(world, player, p, job)) return;
            switch (job) {
                case CLEAR -> { if (clear != null) clear.defer(p, 80, ticks); }
                case HELPER -> { if (!tower.active()) helperWalkFailed(p); }
                case BUILD -> index.defer(p, 60, ticks, tower.active() ? TargetIndex.Reason.ELSEWHERE : TargetIndex.Reason.NO_PATH);
                case DIG -> digFailed(p, "Block verdeckt");
                default -> {}
            }
            info = "Block bei " + p.toShortString() + " ist verdeckt – später nochmal";
            clearCurrent();
            return;
        }
        aimAt(player, vis.get().getPos());
        if (!breakStarted) {
            boolean held;
            if (mining && job == Job.CLEAR && clear != null) {
                // Erst reparieren: braucht ein Mending-Werkzeug es (und sind XP-Flaschen da), jetzt - nicht auf eine andere
                // Spitzhacke ausweichen (Nutzer: nahm ab wenig Haltbarkeit die normale statt die 3x3 zu reparieren).
                // Die Pruefung zwischen zwei Aktionen griff beim Dauer-Abbau kaum (er baut fast immer gerade etwas ab).
                if (BuilderConfig.get().autoMend && mend.start(player)) {
                    PlacementEngine.releaseAttack();
                    cancelBreak();
                    clearCurrent();
                    info = mend.info();
                    return;
                }
                // 3x3-Spitzhacke zu abgenutzt: reparieren statt auf die normale auszuweichen (Nutzer 2026-12-08: "anstatt
                // seine 3x3 pickaxe zu reparieren die normale genutzt obwohl das da nicht ging")
                if (clear.grid3() && cleanClick && hold3x3ForMend(player, cur)) {
                    PlacementEngine.releaseAttack();
                    cancelBreak();
                    clearCurrent();
                    return;
                }
                // Abbau: 3x3-Spitzhacke fuer die Rasterfelder, Schaufel fuer Erde/Sand/Kies, sonst das beste
                int slot = coconut.builder.mine.MineTools.chooseSlot(player.getInventory(), cur, clear.grid3(), cleanClick);
                if (slot < 0 && cur.isToolRequired()) {
                    PlacementEngine.releaseAttack();
                    // Werkzeug fast verbraucht: erst reparieren, wenn XP-Flaschen da sind.
                    if (BuilderConfig.get().autoMend && mend.start(player)) {
                        cancelBreak();
                        clearCurrent();
                        info = mend.info();
                        return;
                    }
                    if (BuilderConfig.get().autoMend && needsXpBuy(player) && startXpBuy(player)) {
                        cancelBreak();
                        clearCurrent();
                        return;
                    }
                    // Ohne passendes Werkzeug droppte der Block nichts (und dauerte ewig): anhalten.
                    stop();
                    info = "Angehalten – kein brauchbares Werkzeug für " + cur.getBlock().getName().getString()
                        + " (fast kaputte Werkzeuge nimmt er nicht; mit Mending und XP-Flaschen repariert er sie selbst)";
                    MinecraftClient.getInstance().player.sendMessage(net.minecraft.text.Text.literal("§6[Auto Builder] §f" + info), false);
                    return;
                }
                // Kein passendes Werkzeug, aber auch keins noetig (Kies ohne Schaufel): mit der Hand - nicht mit dem, was
                // gerade in der Hand liegt (3x3-Spitzhacke naehme Stein ringsum mit, ein fast verbrauchtes Werkzeug sperrt
                // der Haltbarkeits-Schutz).
                // Selbst gesetzte Mitte ohne 3x3-Schlag (andere Flaeche, anderes Werkzeug): dann ist sie nur ein Block -
                // nicht wieder fuellen, sonst setzt und baut er sie im Kreis (Nutzer 2026-12-08)
                if (fillPlaced.remove(p)) {
                    boolean strikes3x3 = clear.grid3() && cleanClick && slot >= 0
                        && slot == coconut.builder.mine.MineTools.find3x3(player.getInventory(), cur);
                    if (!strikes3x3) {
                        clear.noFill(p);
                        coconut.builder.BuilderCore.LOG.info("[Builder] Abbau: Mitte {} geht nicht mit dem 3x3-Schlag - nicht wieder fuellen", p.toShortString());
                    }
                }
                if (slot < 0) slot = coconut.builder.mine.MineTools.handSlot(player.getInventory());
                held = PlacementEngine.prepareSlot(slot);
            } else if (mining) {
                // Abbau, aber kein Rasterfeld (Weg freiraeumen, Zugang, Hilfsblock): nie die 3x3-Spitzhacke - sie naehme den
                // Boden der naechsten Wegstelle mit (Log 2026-12-08: "Wegstelle ... nicht erreichbar", 25 Anlaeufe).
                int slot = coconut.builder.mine.MineTools.chooseSlot(player.getInventory(), cur, false, false);
                if (slot >= 0 && coconut.builder.mine.MineTools.looks3x3(player.getInventory().getStack(slot)) && !cur.isToolRequired()) slot = -1;
                if (slot < 0) slot = coconut.builder.mine.MineTools.handSlot(player.getInventory());
                held = slot < 0 ? PlacementEngine.prepareBestTool(cur) : PlacementEngine.prepareSlot(slot);
            } else {
                held = PlacementEngine.prepareBestTool(cur);
            }
            if (!held) {
                PlacementEngine.releaseAttack();
                info = "Nimmt Werkzeug in die Hand";
                return;
            }
        }
        Direction side = vis.get().getSide();
        boolean aimed = Aim.settled();
        boolean exactFace = clean != null;
        if (mining && job == Job.CLEAR) {
            // Abbauen im Laufen: der Blick folgt dem Block, rastet also nie ganz ein. Anschlagen darf er,
            // wenn das Fadenkreuz schon im Tick davor auf dieser Flaeche lag (die Blickrichtung kennt der
            // Server dann); danach weiter halten, solange es auf dem Block bleibt (Flaeche dann egal).
            boolean on = PlacementEngine.crosshairOn(player, p, exactFace ? side : null);
            boolean steady = on && p.equals(crossPos) && crossTick == ticks - 1 && (!exactFace || side == crossFace);
            crossPos = on ? p : null;
            crossFace = side;
            crossTick = ticks;
            MinecraftClient mc = MinecraftClient.getInstance();
            boolean digging = breakStarted && mc.interactionManager != null && mc.interactionManager.isBreakingBlock();
            aimed = aimed || steady || digging;
            if (digging) exactFace = false;
            lineNudge(world, player, p);
        }
        PlacementEngine.BreakMode mode = PlacementEngine.breakTick(p, side, aimed, exactFace);
        if (aimed) {
            breakStarted = true;
            info = mode == PlacementEngine.BreakMode.BLOCKED
                ? "Zum Abbauen einmal ins Spielfenster klicken (Maus ist nicht im Spiel)"
                : (job == Job.CLEAR ? "Räumt frei: " : job == Job.HELPER ? "Entfernt Hilfsblock bei " : "Baut falschen Block ab bei ") + p.toShortString();
        }
    }

    /** Fadenkreuz im letzten Tick: auf welchem Block/welcher Flaeche (fuer das Anschlagen im Laufen). */
    private BlockPos crossPos;
    private Direction crossFace;
    private long crossTick = -10;
    /** Rueckt er gerade beim Abbauen nach (Lauftasten gehoeren dann dem Builder)? */
    private boolean nudging;
    private long nudgeTick;
    /** Ab diesem Abstand zur Feldmitte hinter dem Block rueckt er nach. */
    private static final double NUDGE_TOLERANCE = 0.3;

    /**
     * Abbau in der Linie: waehrend des Schlags schon auf das Feld hinter dem Block nachruecken - mit den
     * Lauftasten relativ zum Blick, ohne sich umzudrehen (der Blick bleibt auf dem Block). Nur auf ein
     * nahes, freies Feld auf gleicher Hoehe oder eine Stufe tiefer.
     */
    private void lineNudge(ClientWorld world, ClientPlayerEntity player, BlockPos target) {
        net.minecraft.client.option.GameOptions o = MinecraftClient.getInstance().options;
        BlockPos ideal = clear.lineStand(world, target);
        double dx = 0, dz = 0;
        boolean go = false;
        if (ideal != null && player.isOnGround() && !player.isTouchingWater()) {
            int dy = ideal.getY() - player.getBlockPos().getY();
            Vec3d pos = player.getEntityPos();
            dx = ideal.getX() + 0.5 - pos.x;
            dz = ideal.getZ() + 0.5 - pos.z;
            double d = Math.hypot(dx, dz);
            if ((dy == 0 || dy == -1) && d > NUDGE_TOLERANCE && d < 2.6 && !ideal.equals(target)) {
                // Fehlt auf dem Weg dorthin der Boden (Schlucht, Hoehle, weggerutschter Kies): nicht
                // hineinlaufen, sondern gleich nach diesem Block die Luecke zubauen.
                BlockPos gap = floorGap(world, player, ideal);
                if (gap != null) { stopNudge(); bridgeGap(gap); return; }
                go = coconut.builder.path.PathFinder.standable(world, ideal);
            }
        }
        if (!go) { stopNudge(); return; }
        nudging = true;
        nudgeTick = ticks;
        double yaw = Math.toRadians(player.getYaw());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double rx = -fz, rz = fx;
        double len = Math.hypot(dx, dz);
        double f = (dx * fx + dz * fz) / len, s = (dx * rx + dz * rz) / len;
        o.forwardKey.setPressed(f > 0.38);
        o.backKey.setPressed(f < -0.38);
        o.rightKey.setPressed(s > 0.38);
        o.leftKey.setPressed(s < -0.38);
        o.sneakKey.setPressed(LocalPather.wouldFall(player, ideal.getY() < player.getBlockPos().getY() ? ideal : null));
    }

    /**
     * Erstes Feld auf dem Weg von hier nach {@code ideal} (einschliesslich), das frei ist, aber keinen Boden
     * hat: dessen Bodenblock (die Luecke), sonst null.
     */
    private static BlockPos floorGap(ClientWorld world, ClientPlayerEntity player, BlockPos ideal) {
        BlockPos c = player.getBlockPos();
        for (int n = 0; n < 4 && !(c.getX() == ideal.getX() && c.getZ() == ideal.getZ()); n++) {
            int sx = Integer.signum(ideal.getX() - c.getX()), sz = Integer.signum(ideal.getZ() - c.getZ());
            c = new BlockPos(c.getX() + (sx != 0 ? sx : 0), ideal.getY(), c.getZ() + (sx != 0 ? 0 : sz));
            BlockPos below = c.down();
            boolean open = ClearIndex.isClear(world.getBlockState(c)) && ClearIndex.isClear(world.getBlockState(c.up()));
            if (open && world.getBlockState(below).getCollisionShape(world, below).isEmpty()) return below;
        }
        return null;
    }

    /** Abbau: fuer diese Luecken im Boden schon einen Block angefordert. */
    private final java.util.Set<BlockPos> gapTried = new java.util.HashSet<>();
    /**
     * Abbau: Bloecke, die nur gesetzt werden, damit der Abbau weitergeht (Boden ueber einer Luecke im
     * Bereich, fehlende Mitte fuer die 3x3-Spitzhacke). Sie gehoeren danach zum Aushub - kein Hilfsblock.
     */
    private final java.util.Set<BlockPos> fillForMining = new java.util.HashSet<>();

    /** Luecke im Boden zubauen (als naechster Schritt, sobald der jetzige Block ab ist). */
    private void bridgeGap(BlockPos gap) {
        if (!route.isEmpty() || !gapTried.add(gap)) return;
        if (clear.contains(gap)) fillForMining.add(gap);
        route.add(new coconut.builder.path.PathFinder.RouteAction(gap, true));
        routeGoal = gap;
        coconut.builder.BuilderCore.LOG.info("[Builder] Abbau: Luecke im Boden bei {} - wird zugebaut", gap.toShortString());
    }

    /**
     * 3x3-Tunnel: die Mitte des naechsten Schlags fehlt (Hoehle, schon mit der Schaufel weg) - einen
     * Stein hineinsetzen und dann anschlagen, damit die 3x3-Spitzhacke den Rest der Flaeche mitnimmt.
     */
    private void startFill(ClientPlayerEntity player, BlockPos pos) {
        if (!route.isEmpty()) { clearCurrent(); return; } // erst der angefangene Weg, dann das hier
        // Schon zweimal gefuellt und die Mitte ist wieder leer: der 3x3-Schlag klappt hier nicht - die Bloecke einzeln
        // (sonst setzt er den Block endlos neu und baut ihn wieder ab)
        if (fillTries.merge(pos, 1, Integer::sum) > MAX_FILLS) {
            coconut.builder.BuilderCore.LOG.info("[Builder] Abbau: Mitte {} schon {}x gefuellt - baut die Bloecke einzeln ab", pos.toShortString(), MAX_FILLS);
            clear.noFill(pos);
            clearCurrent();
            return;
        }
        if (coconut.builder.mine.MineTools.fillItem(player.getInventory()) == null) {
            clear.noFill(pos); // kein Bruchstein & Co. dabei: die Bloecke einzeln
            clearCurrent();
            return;
        }
        fillForMining.add(pos);
        route.add(new coconut.builder.path.PathFinder.RouteAction(pos, true));
        routeGoal = pos;
        clearCurrent();
        nextPickAt = 0;
        info = "Setzt einen Block in die Lücke, damit die 3x3-Spitzhacke greift";
    }

    /** Wie oft dieselbe Mitte schon gefuellt wurde. */
    private final Map<BlockPos, Integer> fillTries = new HashMap<>();
    private static final int MAX_FILLS = 2;
    /** Selbst gesetzte Mittel-Bloecke, die noch stehen: nur mit dem 3x3-Schlag abbauen, sonst nicht wieder fuellen. */
    private final java.util.Set<BlockPos> fillPlaced = new java.util.HashSet<>();

    /**
     * Abbau: Lava/Wasser neben {@code pos} (seitlich, oben) mit einem Block zubauen, bevor {@code pos} weg ist.
     * Im Bereich gehoert der Block danach zum Aushub (wird mit abgebaut, dann wird das naechste Stueck See zugebaut),
     * ausserhalb bleibt er als Wand stehen. true = dieser Tick ist damit erledigt.
     */
    private boolean sealLeak(ClientWorld world, ClientPlayerEntity player, BlockPos pos) {
        BlockPos leak = clear.leakToSeal(world, pos);
        if (leak == null) return false;
        if (!route.isEmpty()) { clearCurrent(); return true; } // erst der angefangene Weg
        boolean inside = clear.contains(leak);
        Item item = coconut.builder.mine.MineTools.fillItem(player.getInventory());
        if (item == null) item = helperItem(player);
        if (item == null) {
            clear.sealFailed(leak);
            info = "Kein Bruchstein & Co. zum Zubauen dabei";
            clearCurrent();
            return true;
        }
        clear.sealAttempt(leak);
        if (inside) fillForMining.add(leak);
        else sealForMining.add(leak);
        route.add(new coconut.builder.path.PathFinder.RouteAction(leak, true));
        routeGoal = pos;
        clearCurrent();
        nextPickAt = 0;
        boolean lava = world.getFluidState(leak).isIn(net.minecraft.registry.tag.FluidTags.LAVA);
        info = lava ? "Baut Lava zu" : "Baut Wasser zu";
        return true;
    }

    /** Abbau: ausserhalb des Bereichs gesetzte Bloecke, die Lava/Wasser abhalten - bleiben stehen, kein Hilfsblock. */
    private final java.util.Set<BlockPos> sealForMining = new java.util.HashSet<>();

    private void stopNudge() {
        if (!nudging) return;
        nudging = false;
        net.minecraft.client.option.GameOptions o = MinecraftClient.getInstance().options;
        o.forwardKey.setPressed(false);
        o.backKey.setPressed(false);
        o.rightKey.setPressed(false);
        o.leftKey.setPressed(false);
        o.sneakKey.setPressed(false);
    }

    private void placeBase(ClientWorld world, ClientPlayerEntity player, BlockPos pos) {
        if (pendingHelper != null && !pendingHelper.target().equals(pos)) pendingHelper = null;
        if (pendingHelper != null) {
            BlockState hs = world.getBlockState(pendingHelper.pos());
            if ((hs.isAir() || hs.isReplaceable()) && ++pendingTicks > PENDING_TIMEOUT) {
                // Der Klick fuer den Hilfsblock kommt nicht zustande (Plan nicht mehr gueltig o.ae.).
                pendingHelper = null;
                index.defer(pos, 60, ticks, tower.active() ? TargetIndex.Reason.ELSEWHERE : TargetIndex.Reason.NO_PLAN);
                clearCurrent();
                return;
            }
            // Seit dem Planen gefallen oder weggerutscht (lauf15/16: 6x je ~55 Ticks stumm gewartet, alle nach einem Sturz):
            // der Klick gilt nicht mehr - neu planen statt bis zur Zeitgrenze warten.
            if ((hs.isAir() || hs.isReplaceable()) && pendingFrom != null && player.isOnGround()
                && player.getEntityPos().squaredDistanceTo(pendingFrom) > 0.5 * 0.5) {
                pendingHelper = null;
                plan = null;
                return;
            }
            if (hs.isAir() || hs.isReplaceable()) {
                Aim.set(pendingHelper.plan().yaw(), pendingHelper.plan().pitch());
                if (!PlacementEngine.prepareHeld(pendingHelper.plan().placeItem())) {
                    if (!MaterialManager.has(player, pendingHelper.plan().placeItem())) { pendingHelper = null; clearCurrent(); }
                    return;
                }
                if (!pose(player, pendingHelper.plan().sneak())) {
                    if (++poseWait > POSE_TIMEOUT) { // Haltung klappt nicht -> Block spaeter nochmal
                        poseWait = 0;
                        index.defer(pos, 60, ticks, TargetIndex.Reason.NO_PLAN);
                        clearCurrent();
                        return;
                    }
                    info = pendingHelper.plan().sneak() ? "Duckt sich" : "Richtet sich auf";
                    return;
                }
                poseWait = 0;
                if (Aim.settled() && clickReady() && !movingForClick(player) && !PlacementSolver.stillValid(world, player, pendingHelper.plan())) {
                    // Passt nicht (mehr): wie bei clickPlan neu planen, wiederholt - spaeter von woanders statt bis zur Zeitgrenze.
                    pendingHelper = null;
                    plan = null;
                    if (++invalidPlans >= MAX_INVALID_PLANS) {
                        index.defer(pos, 60, ticks, tower.active() ? TargetIndex.Reason.ELSEWHERE : TargetIndex.Reason.NO_PLAN);
                        clearCurrent();
                    }
                    return;
                }
                if (Aim.settled() && clickReady() && !movingForClick(player) && PlacementSolver.stillValid(world, player, pendingHelper.plan())) {
                    invalidPlans = 0;
                    info = "Setzt Hilfsblock bei " + pendingHelper.pos().toShortString();
                    PlacementEngine.interactBase(pendingHelper.plan());
                    lastClickTick = ticks; worldVersion++;
                    retries++;
                }
                return;
            }
            helpers.put(pendingHelper.pos(), pos); // steht -> gleich normal gegen ihn setzen
            pendingHelper = null;
            plan = null;
        }
        if (plan == null) {
            Optional<PlacePlan> solved = PlacementSolver.solve(world, player, current);
            if (solved.isEmpty()) {
                // 0) Gezielt hergelaufen, aber nicht ganz genau angekommen? Erst genau hinruecken.
                if (fineAdjust(player, pos)) return;
                // 0b) Die Zugangssuche hat einen genauen Platz gefunden (angelehnt, in der Mulde): genau dorthin.
                if (moveToAccessStand(world, player)) return;
                // 1) Von einem anderen Standplatz aus geht es legal (sichtbar, richtig herum)? Nur
                // sinnvoll, wenn es ueberhaupt etwas zum Anklicken gibt - sonst hilft nur ein Hilfsblock.
                BlockState here = world.getBlockState(pos);
                boolean clickable = BuildPlanner.hasSolidNeighbor(world, pos) || (!here.isAir() && here.isReplaceable());
                if (clickable && moveToPlace(world, player)) return;
                // Bevor ein Hilfsblock oder eine Saeule kommt: ist tiefer noch normale Arbeit offen?
                // Dann erst die - oft entsteht dabei die fehlende Auflage, und eine Saeule deckt
                // danach mehr ab. (Je Block nur ein paar Mal, damit nichts ewig liegen bleibt.)
                if (!tower.active() && lowerWorkOpen(pos) && hardDefers.merge(pos, 1, Integer::sum) <= MAX_HARD_DEFERS) {
                    index.defer(pos, 100, ticks, TargetIndex.Reason.ELSEWHERE);
                    info = "Setzt " + pos.toShortString() + " später – erst das, was ohne Hilfe geht";
                    clearCurrent();
                    return;
                }
                // 2) Es fehlt ein Nachbar zum Anklicken -> Hilfsblock (hoechstens eine Kette aus zwei: der erste
                // gibt dem zweiten Halt, an den zweiten kommt das Ziel)
                if (standingHelpersFor(world, pos) < MAX_HELPER_CHAIN) {
                    if (planHelper(world, player)) return;
                    if (moveToHelperSpot(world, player)) return; // von woanders aus ginge ein Hilfsblock
                }
                // 3) Hochbauen: von einer Saeule daneben aus geht es? Steht er schon oben: hoeher.
                if (tower.onTop() && extendTower(world, player, current)) { clearCurrent(); return; }
                if (tryStartTower(world, player, current)) return;
                if (tower.onTop() && pos.equals(tower.target)) {
                    coconut.builder.BuilderCore.LOG.info("[Builder] Saeule fuer {} bringt nichts: Fuesse {}, Hilfsblock {}", pos.toShortString(),
                        player.getEntityPos(), helperItem(player) == null ? "keins" : PlacementSolver.findHelper(world, player, current,
                            q -> placed.stateAt(q) != null, helperItem(player), reach).map(h -> h.pos().toShortString()).orElse("geht nicht"));
                }
                // 4) Spaeter nochmal: oft entsteht der passende Nachbar erst beim Weiterbauen.
                index.defer(pos, 60, ticks, tower.onTop() ? TargetIndex.Reason.ELSEWHERE : TargetIndex.Reason.NO_PLAN);
                clearCurrent();
                return;
            }
            plan = solved.get();
            poseWait = 0;
        }
        clickPlan(world, player, pos);
    }

    /** Den geplanten Klick ausfuehren: Haltung, Item in die Hand, Blick einrasten lassen, klicken. */
    private void clickPlan(ClientWorld world, ClientPlayerEntity player, BlockPos pos) {
        Aim.set(plan.yaw(), plan.pitch());
        // Erst das Item (ein Tausch aus dem Inventar geht nur aufrecht und im Stand), dann die Haltung.
        if (!PlacementEngine.prepareHeld(plan.placeItem())) {
            if (!MaterialManager.has(player, plan.placeItem())) {
                // Inzwischen aufgebraucht (z.B. letzter Eimer) - nicht warten, sondern als fehlend zurueckstellen.
                if (job == Job.SCAFFOLD) scaffoldFailed(pos);
                else index.defer(pos, 120, ticks, TargetIndex.Reason.NO_MATERIAL);
                clearCurrent();
                return;
            }
            info = "Nimmt " + plan.placeItem().getName().getString() + " in die Hand";
            return;
        }
        // Geduckt auf einem Geruest saenke er hindurch: dieser Klick geht von hier nicht (wie ein ungueltiger Plan).
        if (plan.sneak() && coconut.builder.path.PathFinder.onScaffolding(player)) {
            plan = null;
            if (++invalidPlans >= MAX_INVALID_PLANS) {
                index.defer(pos, 60, ticks, tower.active() ? TargetIndex.Reason.ELSEWHERE : TargetIndex.Reason.NO_PLAN);
                clearCurrent();
            }
            return;
        }
        // Ducken nur, wenn der Plan es braucht (Kante, oder angeklickter Block reagiert selbst).
        if (!pose(player, plan.sneak())) {
            if (++poseWait > POSE_TIMEOUT) { // z.B. kein Platz zum Aufrichten
                if (job == Job.SCAFFOLD) scaffoldFailed(pos);
                else index.defer(pos, 60, ticks, TargetIndex.Reason.NO_PLAN);
                clearCurrent();
                return;
            }
            info = plan.sneak() ? "Duckt sich" : "Richtet sich auf";
            return;
        }
        if (Aim.settled()) {
            if (movingForClick(player)) { info = "Wartet, bis er stillsteht"; return; }
            if (!clickReady()) return;
            // Eimer: erst abwarten, ob das Wasser vom letzten Klick ankommt - ein zweiter Klick ins schon volle Feld
            // traefe sonst den Nachbarblock dahinter (Falltuer/Stufe wird durchnaesst und laesst Wasser heraus).
            if (pos.equals(waterClickPos) && ticks - waterClickAt < WATER_RESULT_WAIT) { info = "Wartet, ob das Wasser drin ist"; return; }
            if (!PlacementSolver.stillValid(world, player, plan)) { // verrutscht -> neu planen
                plan = null;
                // Immer wieder (Reichweitengrenze, Haltung): nicht bis zur Zeitgrenze zielen, sondern "von hier nicht"
                // (Test J lauf13: 600 Ticks "Zielt auf" fuer einen Flieder, dann erst die Zeitgrenze je Block)
                if (++invalidPlans >= MAX_INVALID_PLANS) {
                    coconut.builder.BuilderCore.LOG.info("[Builder] Klick fuer {} passt beim Zielen {}-mal nicht - spaeter von woanders",
                        pos.toShortString(), invalidPlans);
                    if (job == Job.SCAFFOLD) scaffoldFailed(pos);
                    else index.defer(pos, 60, ticks, TargetIndex.Reason.NO_PLAN);
                    clearCurrent();
                }
                return;
            }
            invalidPlans = 0;
            // Blick stand schon einen Tick genau auf dem Klickpunkt -> der Server kennt ihn
            info = (job == Job.SCAFFOLD ? "Setzt Brückenblock bei " : "Setzt " + plan.placeItem().getName().getString() + " bei ")
                + pos.toShortString();
            PlacementEngine.interactBase(plan);
            lastClickTick = ticks; worldVersion++;
            BuildPlanner.railStartsChanged();
            if (job == Job.BUILD) recheck.add(new Placed(pos, ticks + RECHECK_DELAY));
            if (job == Job.BUILD) noteRailClick(world, pos, plan);
            if ((job == Job.BUILD || job == Job.SCAFFOLD) && tower.active()) { tower.stepsSincePlace = 0; tower.placedHere++; if (towerStand != null) towerStandPlaced++; } // der Steg hat etwas gebracht
            BlockState placedWant = job == Job.BUILD ? index.stateAt(pos) : null;
            if (placedWant != null && BuildPlanner.isFluid(placedWant)) {
                sourceWatch = pos;
                sourceWatchAt = ticks;
                waterClickPos = pos;
                waterClickAt = ticks;
            }
            // Koralle ohne Wasser daran: das Wasser sofort hinterher, bevor sie nach 3-5 s abstirbt.
            if (placedWant != null && SpecialBlocks.needsWater(placedWant) && !SpecialBlocks.touchesWater(world, pos)) {
                BlockPos w = BuildPlanner.waterAfterCoral(world, index, pos, ticks);
                if (w != null) followUp = w;
            }
            retries++;
            plan = null; // naechster Versuch plant neu (falls der Server doch ablehnt)
        } else {
            info = "Zielt auf " + pos.toShortString();
        }
    }

    /**
     * Hat die letzte Standplatzsuche fuer {@code target} alle Plaetze in der Naehe geprueft und keinen
     * gefunden, und reichte die Flutung sicher um den Block herum? Dann geht er nur mit Hilfe.
     */
    private boolean provenHard(ClientPlayerEntity player, BlockPos target) {
        if (SpotPlanner.lastCandidates == 0 || !SpotPlanner.lastAllChecked || flood == null) return false;
        return flood.complete() || player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(target)) <= 16 * 16;
    }

    /**
     * Gibt es unterhalb von {@code pos} in der Naehe noch aktive (nicht zurueckgestellte) offene Bloecke? Nur in der
     * Naehe: tiefere Arbeit am anderen Ende des Baus ist kein Grund, hier etwas stehen zu lassen und hinzulaufen
     * (dann muesste er spaeter dafuer zurueck).
     */
    private boolean lowerWorkOpen(BlockPos pos) {
        Integer low = index.lowestLayer();
        if (low == null || low >= pos.getY()) return false;
        List<BlockPos> lower = index.activeIn(pos.getX() - LOWER_WORK_RADIUS, low, pos.getZ() - LOWER_WORK_RADIUS,
            pos.getX() + LOWER_WORK_RADIUS, pos.getY() - 1, pos.getZ() + LOWER_WORK_RADIUS);
        if (lower.isEmpty()) return false;
        // Nur tiefere Arbeit, an die er von hier aus zu Fuss herankommt - sonst warten oben und unten aufeinander.
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) return true;
        coconut.builder.path.PathFinder.Flood f = plannerFlood(mc.world, mc.player);
        int checks = 0;
        for (BlockPos t : lower) {
            if (++checks > 16) return true; // viel offen: lieber erst das
            if (footReachable(f, t)) return true;
        }
        return false;
    }

    /** Gibt es eine zu Fuss erreichbare Standzelle, von der aus {@code t} in Reichweite ist? */
    private boolean footReachable(coconut.builder.path.PathFinder.Flood f, BlockPos t) {
        int r = (int) Math.ceil(workReach);
        Vec3d tc = Vec3d.ofCenter(t);
        for (int dy = -r - 2; dy <= r; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos c = t.add(dx, dy, dz);
                    if (!f.reached(c)) continue;
                    if (new Vec3d(c.getX() + 0.5, c.getY() + 1.62, c.getZ() + 0.5).squaredDistanceTo(tc) <= workReach * workReach) return true;
                }
            }
        }
        return false;
    }

    /** So weit (waagerecht) zaehlt tiefere offene Arbeit als "erst die" (siehe {@link #lowerWorkOpen}). */
    private static final int LOWER_WORK_RADIUS = 6;

    /** Wie oft ein Block, der Hilfsblock/Saeule braucht, schon zugunsten einfacherer Arbeit warten musste. */
    private final Map<BlockPos, Integer> hardDefers = new HashMap<>();
    private static final int MAX_HARD_DEFERS = 3;

    /** Zu einem Standplatz laufen, von dem aus der aktuelle Block legal gesetzt werden kann. */
    private boolean moveToPlace(ClientWorld world, ClientPlayerEntity player) {
        if (semi() || spotTries >= MAX_SPOT_TRIES) return false;
        if (tower.active()) {
            // Oben auf der Saeule nicht laufen - aber geduckt an die Kante des eigenen Feldes, um seitlich an
            // die Saeule zu setzen (erster Block einer schwebenden Plattform), wie beim Bridgen.
            PlacementSolver.Stand spot = PlacementSolver.findEdgeHere(world, player, current, reach);
            if (spot == null) return false;
            spotTries++;
            if (!walkToSpot(world, player, spot, current.pos(), job)) return false;
            info = "Stellt sich oben geduckt an die Kante, um " + current.pos().toShortString() + " zu setzen";
            return true;
        }
        spotTries++;
        PlacementSolver.Stand spot = walkToReachableSpot(world, player, current);
        if (spot == null) return false;
        if (spot.edge()) {
            info = "Stellt sich geduckt an die Kante, um " + current.pos().toShortString() + " zu setzen";
            return true;
        }
        info = "Stellt sich anders hin, um " + current.pos().toShortString() + " richtig zu setzen";
        return true;
    }

    /**
     * Den besten erreichbaren Standplatz (auch oben auf schon Gebautem), von dem aus {@code t} geht,
     * waehlen und hinlaufen: nach echten Laufkosten aus der Flutung, mit Bonus fuer Plaetze, von
     * denen aus noch viel mehr offen in Reichweite liegt. Plaetze ausserhalb der Flutung werden
     * wie frueher einzeln gesucht. Liefert den Platz oder null.
     */
    private PlacementSolver.Stand walkToReachableSpot(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        SpotPlanner.Choice ch = chooseSpot(world, player, t.pos(), PlacementSolver.CROUCH_EYE, true, true,
            st -> PlacementSolver.solveAt(world, player, t, null, st.pos(), !st.edge(), reach).isPresent());
        if (ch != null && walkChoice(player, ch, t.pos(), Job.BUILD)) return ch.stand();
        // Rueckfall: Plaetze einzeln suchen (auch ausserhalb der Flutung bzw. jenseits der Pruefgrenze).
        boolean grounded = groundState(world, LocalPather.startNode(world, player)) == 1;
        for (PlacementSolver.Stand spot : PlacementSolver.findPlaceSpots(world, player, t, reach, SPOT_CANDIDATES)) {
            if (spot.feet().equals(player.getBlockPos()) && !spot.edge()) continue; // hier ging es ja nicht
            if (grounded && groundState(world, spot.feet()) == 0) continue; // dort oben kaeme er nicht mehr herunter
            if (walkToSpot(world, player, spot, t.pos(), Job.BUILD)) return spot;
        }
        return null;
    }

    /** Zu einem Standplatz laufen, von dem aus ein Hilfsblock fuer den aktuellen Block klappt. */
    private boolean moveToHelperSpot(ClientWorld world, ClientPlayerEntity player) {
        if (semi() || tower.active() || spotTries >= MAX_SPOT_TRIES) return false;
        Item item = helperItem(player);
        if (item == null) return false;
        TargetBlock t = current;
        Predicate<BlockPos> blocked = openCellHelperOk(world, t) ? this::helperBlockedOpen : this::helperBlocked;
        Predicate<PlacementSolver.Stand> ok = st ->
            PlacementSolver.findHelperAt(world, player, t, blocked, item, reach, st.pos(), !st.edge()).isPresent();
        SpotPlanner.Choice ch = chooseSpot(world, player, t.pos(), PlacementSolver.CROUCH_EYE, true, false, ok);
        if (ch != null) {
            spotTries++;
            if (!walkChoice(player, ch, t.pos(), Job.BUILD)) return false;
            info = "Stellt sich für einen Hilfsblock hin";
            return true;
        }
        PlacementSolver.Stand spot = PlacementSolver.findStandSpot(world, player, t.pos(), reach, PlacementSolver.CROUCH_EYE, true, ok);
        if (spot == null) return false;
        spotTries++;
        if (!walkToSpot(world, player, spot, t.pos(), Job.BUILD)) return false;
        info = "Stellt sich für einen Hilfsblock hin";
        return true;
    }

    /** Zu einem Standplatz laufen, von dem aus {@code pos} sichtbar ist. */
    private boolean moveToView(ClientWorld world, ClientPlayerEntity player, BlockPos pos, Job forJob) {
        if (semi() || tower.active() || spotTries >= MAX_SPOT_TRIES) return false;
        SpotPlanner.Choice ch = chooseSpot(world, player, pos, PlacementSolver.STAND_EYE, false, false, viewCheck(world, player, pos));
        if (ch != null) {
            spotTries++;
            if (!walkChoice(player, ch, pos, forJob)) return false;
            info = "Geht um den Block herum, um ihn zu sehen";
            return true;
        }
        PlacementSolver.Stand spot = PlacementSolver.findViewSpot(world, player, pos, reach);
        if (spot == null || spot.feet().equals(player.getBlockPos())) return false;
        spotTries++;
        if (!walkToSpot(world, player, spot, pos, forJob)) return false;
        info = "Geht um den Block herum, um ihn zu sehen";
        return true;
    }

    /** Sieht er {@code pos} von diesem Platz aus (aufrecht), ohne darauf zu stehen? */
    private Predicate<PlacementSolver.Stand> viewCheck(ClientWorld world, ClientPlayerEntity player, BlockPos pos) {
        return st -> !st.feet().down().equals(pos)
            && Sight.visibleHit(world, player, st.eye(PlacementSolver.STAND_EYE), pos, reach).isPresent();
    }

    private coconut.builder.path.PathFinder.Flood plannerFlood;
    private long plannerFloodTick = Long.MIN_VALUE;
    private int plannerFloodVersion = -1;

    /**
     * Groessere Flutung fuer die Wahl des naechsten Laufziels (echte Laufkosten statt Luftlinie) - wiederverwendet,
     * solange er am selben Fleck steht und sich nichts getan hat.
     */
    private coconut.builder.path.PathFinder.Flood plannerFlood(ClientWorld world, ClientPlayerEntity player) {
        BlockPos start = LocalPather.startNode(world, player);
        if (plannerFlood == null || !plannerFlood.start().equals(start) || plannerFloodVersion != worldVersion
            || ticks - plannerFloodTick > FLOOD_MAX_AGE) {
            plannerFlood = coconut.builder.path.PathFinder.flood(world, start, PLANNER_FLOOD_COST, PLANNER_FLOOD_NODES);
            plannerFloodTick = ticks;
            plannerFloodVersion = worldVersion;
        }
        return plannerFlood;
    }

    /** Kommt er von {@code c} aus zu Fuss aus der Grundflaeche des Baus heraus (keine Falle)? Mit kleinem Speicher. */
    private boolean canLeaveFrom(ClientWorld world, BlockPos c) {
        if (placed == null) return true;
        // Hoch oben (ueber der Starthoehe): von dort auch wirklich wieder auf den Boden - ein Treppenrest oder Dach
        // ausserhalb der Grundflaeche reicht nicht (schliesst "hinaus" ein). Nur, solange er selbst gerade auf den Boden
        // kommt (steht er schon oben fest, darf er oben weiterarbeiten).
        if (groundedNow && homeY != Integer.MIN_VALUE && c.getY() > homeY + 1) return groundState(world, c) != 0;
        if (leaveVersion != worldVersion) { leaveCache.clear(); leaveVersion = worldVersion; }
        return leaveCache.computeIfAbsent(c, k -> coconut.builder.path.PathFinder.reachesOutside(world, k,
            placed.minX(), placed.minZ(), placed.maxX(), placed.maxZ(), OUTSIDE_NODES));
    }

    /** Kommt er von seinem jetzigen Platz aus auf den Boden? (je Planung einmal bestimmt, siehe {@link #canLeaveFrom}) */
    private boolean groundedNow = true;

    private final Map<BlockPos, Boolean> leaveCache = new HashMap<>();
    private int leaveVersion = -1;

    /** Fusshoehe beim Start (steht er schon dort hoch, z.B. auf einem Steg, ist das kein "oben ohne Rueckweg"). */
    private int homeY = Integer.MIN_VALUE;

    /**
     * Kommt er von {@code c} aus zu Fuss auf echten Boden neben dem Bau? 1 ja, 0 nein, -1 unklar (Suchgrenze).
     * Echter Boden: weder Bau- noch Hilfs-, Bruecken- oder Saeulenblock.
     */
    private int groundState(ClientWorld world, BlockPos c) {
        if (placed == null) return 1;
        if (groundVersion != worldVersion) { groundCache.clear(); groundVersion = worldVersion; }
        return groundCache.computeIfAbsent(c, k -> coconut.builder.path.PathFinder.reachesGround(world, k,
            placed.minX(), placed.minZ(), placed.maxX(), placed.maxZ(), this::naturalFloor, OUTSIDE_NODES));
    }

    private final Map<BlockPos, Integer> groundCache = new HashMap<>();
    private int groundVersion = -1;

    private boolean naturalFloor(BlockPos p) {
        return placed.stateAt(p) == null && !helpers.containsKey(p) && !scaffold.contains(p) && !stuckHelpers.contains(p)
            && !tower.blocks.contains(p) && !tower.walkway.contains(p);
    }

    /** Nur Messung: steht er hoch oben, ohne zu Fuss wieder auf den Boden zu kommen? (zaehlt die Folgen) */
    private void diagDescent(ClientWorld world, ClientPlayerEntity player) {
        if (placed == null || homeY == Integer.MIN_VALUE || tower.active()) { strandedSince = -1; return; }
        BlockPos feet = LocalPather.startNode(world, player);
        boolean stranded = feet.getY() > homeY + 1 && groundState(world, feet) == 0;
        if (stranded && strandedSince < 0) {
            strandedSince = ticks;
            coconut.builder.BuilderCore.LOG.info("[Builder] DIAG Abstieg: steht hoch ohne Weg nach unten bei {} ('{}')", feet.toShortString(), info);
        } else if (!stranded && strandedSince >= 0) {
            coconut.builder.BuilderCore.LOG.info("[Builder] DIAG Abstieg: wieder unten/mit Weg nach {} Ticks", ticks - strandedSince);
            strandedSince = -1;
        }
    }

    private long strandedSince = -1;

    private static final double PLANNER_FLOOD_COST = 48;
    private static final int PLANNER_FLOOD_NODES = 20000;

    /** Flutung vom jetzigen Standort (wiederverwendet, solange er dort steht und sich an der Welt nichts tat). */
    private coconut.builder.path.PathFinder.Flood flood(ClientWorld world, ClientPlayerEntity player) {
        BlockPos start = LocalPather.startNode(world, player);
        if (flood == null || !flood.start().equals(start) || floodVersion != worldVersion || ticks - floodTick > FLOOD_MAX_AGE) {
            flood = coconut.builder.path.PathFinder.flood(world, start, FLOOD_COST, FLOOD_NODES);
            floodTick = ticks;
            floodVersion = worldVersion;
        }
        return flood;
    }

    /**
     * Bester erreichbarer Standplatz um {@code target}, von dem aus {@code ok} gilt - nach
     * Laufkosten plus Auf-/Abschlaegen ({@link #standExtra}). null, wenn keiner in der Naehe.
     */
    private SpotPlanner.Choice chooseSpot(ClientWorld world, ClientPlayerEntity player, BlockPos target, double eyeH,
                                          boolean edges, boolean cover, Predicate<PlacementSolver.Stand> ok) {
        return chooseSpot(world, player, target, eyeH, edges, cover, ok, null);
    }

    /** Wie oben; {@code coverFn}: eigene Zaehlung, was vom Platz aus geht (null = {@link #doableFrom}). */
    private SpotPlanner.Choice chooseSpot(ClientWorld world, ClientPlayerEntity player, BlockPos target, double eyeH,
                                          boolean edges, boolean cover, Predicate<PlacementSolver.Stand> ok,
                                          java.util.function.ToIntFunction<PlacementSolver.Stand> coverFn) {
        return chooseSpot(world, player, target, eyeH, edges, cover, ok, coverFn, SPOT_CHECKS);
    }

    /** Wie oben mit eigener Pruefgrenze ({@code maxChecks} Kandidaten, billigste zuerst). */
    private SpotPlanner.Choice chooseSpot(ClientWorld world, ClientPlayerEntity player, BlockPos target, double eyeH,
                                          boolean edges, boolean cover, Predicate<PlacementSolver.Stand> ok,
                                          java.util.function.ToIntFunction<PlacementSolver.Stand> coverFn, int maxChecks) {
        SpotPlanner.lastCandidates = 0;
        SpotPlanner.lastAllChecked = false;
        if (semi() || tower.active()) return null;
        if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(target)) > SPOT_RANGE * SPOT_RANGE) return null;
        coconut.builder.path.PathFinder.Flood f = flood(world, player);
        // Beim Abbau gehoert er in die Grube/den Tunnel der jetzigen Schicht - dort auch ohne Rueckweg.
        int trapFloor = mining && clear != null ? clear.workFloor() : Integer.MAX_VALUE;
        // Nicht dorthin, wo gerade ein anderer Spieler steht (z.B. ein Bot aus dem Team am Streifenrand).
        Predicate<PlacementSolver.Stand> free = st -> !otherPlayerAt(world, player, st.feet()) && !onRailHelp(st.feet());
        // Beim Bauen nie auf einen Platz, von dem er nicht mehr aus dem Bau herauskommt (Kanal, in den man nur
        // hinunterspringt) - geprueft erst fuer Plaetze, von denen der Block ohnehin geht.
        Predicate<PlacementSolver.Stand> leave = st -> mining || canLeaveFrom(world, st.feet());
        // Beim Bauen: unter den besten Plaetzen den, von dem aus er am meisten wirklich setzen kann.
        java.util.function.ToIntFunction<PlacementSolver.Stand> doable = !cover || mining ? null
            : coverFn != null ? coverFn : st -> doableFrom(world, player, st);
        return SpotPlanner.choose(world, f, target, reach, eyeH, edges, free.and(ok).and(leave), standExtra(world, target, cover),
            maxChecks, true, trapFloor, doable);
    }

    /** So viele offene Bloecke prueft {@link #doableFrom} hoechstens (naechste zuerst). */
    private static final int DOABLE_SAMPLE = 16;

    /** Wie viele offene, jetzt dran seiende Bloecke liessen sich von diesem Platz aus wirklich setzen (Loeser)? */
    private int doableFrom(ClientWorld world, ClientPlayerEntity player, PlacementSolver.Stand st) {
        Vec3d eye = st.pos().add(0, st.edge() ? PlacementSolver.CROUCH_EYE : PlacementSolver.STAND_EYE, 0);
        List<BlockPos> near = index.activeNear(st.feet(), (int) Math.ceil(reach) + 1);
        near.removeIf(p -> eye.squaredDistanceTo(Vec3d.ofCenter(p)) > (reach + 0.5) * (reach + 0.5)
            || (sections != null && SectionPlan.ACTIVE && !sections.allowed(p)));
        near.sort(java.util.Comparator.comparingDouble(p -> eye.squaredDistanceTo(Vec3d.ofCenter(p))));
        int n = 0, checked = 0;
        for (BlockPos p : near) {
            if (++checked > DOABLE_SAMPLE) break;
            BlockState want = index.stateAt(p);
            if (want == null) continue;
            if (PlacementSolver.solveAt(world, player, new TargetBlock(p, want), null, st.pos(), !st.edge(), reach).isPresent()) n++;
        }
        return n;
    }

    /** Steht (mit der Hitbox) ein anderer Spieler in diesem Fussfeld oder im Kopffeld darueber? */
    private static boolean otherPlayerAt(ClientWorld world, ClientPlayerEntity self, BlockPos feet) {
        net.minecraft.util.math.Box cell = new net.minecraft.util.math.Box(feet).stretch(0, 1, 0);
        for (net.minecraft.entity.player.PlayerEntity p : world.getPlayers()) {
            if (p != self && !p.isSpectator() && p.getBoundingBox().intersects(cell)) return true;
        }
        return false;
    }

    /**
     * Auf- und Abschlaege fuer Standplaetze (in Bloecken Weg): nicht in einem noch offenen
     * Schematic-Feld stehen (dort muesste er gleich wieder weg), nicht auf einem Hilfsblock, der
     * abgebaut werden soll. Mit {@code cover} ein Bonus je offenem Block in Reichweite des Platzes.
     */
    private java.util.function.ToDoubleFunction<PlacementSolver.Stand> standExtra(ClientWorld world, BlockPos target, boolean cover) {
        // Abbau: die naechsten Bloecke der Schlangenlinie zaehlen (voll, je einer = ein Block Weg), und
        // nicht auf einen davon stellen - sonst muesste er gleich wieder herunter.
        boolean snake = cover && mining && clear != null;
        List<BlockPos> found = !cover ? List.of()
            : snake ? clear.snakeAhead(target, SNAKE_AHEAD)
            : index.activeNear(target, (int) Math.ceil(2 * reach + 2));
        // Systematisch: nur zaehlen, was jetzt dran ist (aktueller Abschnitt, Nachzuegler, Vorgezogenes) -
        // Bloecke spaeterer Abschnitte darf er von dort ja noch nicht setzen.
        if (!snake && cover && sections != null && SectionPlan.ACTIVE) {
            List<BlockPos> now = new ArrayList<>();
            for (BlockPos p : found) if (sections.allowed(p)) now.add(p);
            found = now;
        }
        final List<BlockPos> open = found;
        java.util.Set<BlockPos> soon = snake ? new java.util.HashSet<>(open) : java.util.Set.of();
        double weight = snake ? SNAKE_COVER_WEIGHT : COVER_WEIGHT;
        double r2 = reach * reach;
        BlockState tw = index.stateAt(target);
        boolean fluidTarget = tw != null && (BuildPlanner.isFluid(tw) || SpecialBlocks.recipeFor(tw).post() == SpecialBlocks.Post.WATERLOG);
        return st -> {
            double extra = 0;
            BlockPos f = st.feet();
            if (index.isOpen(f) || index.isOpen(f.up())) extra += 4;
            // Auf einem normalen Hilfsblock (der bald wieder weg soll) nur ungern - auf der Bruecke
            // bzw. dem gebauten Weg dagegen gern, dafuer sind sie da.
            if (helpers.containsKey(f.down()) && !scaffold.contains(f.down())) extra += 2;
            // Im Wasser treibt er (fliessendes schiebt sogar weg) - genaues Stehen und Klicken leiden.
            net.minecraft.fluid.FluidState wet = world.getFluidState(f);
            if (!wet.isEmpty()) extra += wet.isStill() ? 2 : 6;
            // Wasser setzen: nicht mitten in dem Becken stehen, das gleich vollaeuft.
            else if (fluidTarget && index.fluidAt(f, net.minecraft.fluid.Fluids.WATER)) extra += 6;
            if (soon.contains(f.down())) extra += 3;
            if (open.isEmpty()) return extra;
            Vec3d eye = st.eye(PlacementSolver.STAND_EYE);
            int c = 0;
            for (BlockPos p : open) {
                if (eye.squaredDistanceTo(Vec3d.ofCenter(p)) <= r2 && ++c >= COVER_CAP) break;
            }
            return extra - weight * c;
        };
    }

    /**
     * Der Platz, zu dem er zuletzt gezielt gelaufen ist, weil von dort aus {@code plannedFor}
     * geht (Klick vorausberechnet). Klappt es nach der Ankunft doch nicht, rueckt er einmal genau
     * auf diesen Punkt nach, bevor er anderes versucht ({@link #fineAdjust}).
     */
    private PlacementSolver.Stand plannedStand;
    private BlockPos plannedFor;
    private boolean fineAdjusted;
    /** Laufen zu einem Platz fuer einen einzelnen Block: anhalten, sobald er von unterwegs aus geht. */
    private boolean earlyStop;
    private static final int EARLY_STOP_RADIUS = 5;
    private static final int EARLY_STOP_MAX_OPEN = 2;

    private void planned(PlacementSolver.Stand stand, BlockPos target) {
        plannedStand = stand;
        plannedFor = target;
        fineAdjusted = false;
    }

    /**
     * Der vorausberechnete Klick fuer {@code pos} geht nach dem Hinlaufen nicht: steht er nur ein
     * Stueck neben dem geplanten Punkt (der Laeufer haelt nicht millimetergenau), einmal geduckt
     * genau dorthin ruecken - statt einen anderen Platz, einen Hilfsblock oder gar eine Saeule.
     */
    private boolean fineAdjust(ClientPlayerEntity player, BlockPos pos) {
        if (plannedStand == null || fineAdjusted || !pos.equals(plannedFor) || walker.isActive()) return false;
        Vec3d p = player.getEntityPos();
        Vec3d want = plannedStand.pos();
        double off = Math.hypot(p.x - want.x, p.z - want.z);
        if (off < 0.09 || off > 1.2 || Math.abs(p.y - want.y) > 0.6) return false;
        fineAdjusted = true;
        walker.setAvoid(pos);
        // Ueber das Feld des Standplatzes (nicht die Zelle, in der die Mitte gerade haengt - an einer
        // Kante laege die ueber Luft). Kantenplatz: geduckt genau auf den Punkt; Feldmitte: aufrecht
        // mit kurzen Stoessen (Ducken waere dort unnoetig).
        walker.follow(player, player.getBlockPos().equals(plannedStand.feet()) ? List.of() : List.of(plannedStand.feet()), want);
        if (walker.isFailed()) { walker.stop(); return false; }
        walkGoal = pos;
        walkGoalJob = job;
        walkExact = true;
        info = "Rückt genau auf den geplanten Platz";
        return true;
    }

    /** Einen gewaehlten Platz auf dem schon berechneten Weg anlaufen. */
    private boolean walkChoice(ClientPlayerEntity player, SpotPlanner.Choice ch, BlockPos target, Job forJob) {
        walker.setAvoid(target);
        walker.setPrecise(true);
        // Einzelner Block (kaum andere offene in der Naehe): unterwegs anhalten, sobald er geht.
        earlyStop = forJob == Job.BUILD && !ch.stand().edge() && index.activeNear(target, EARLY_STOP_RADIUS).size() <= EARLY_STOP_MAX_OPEN;
        walker.follow(player, ch.path(), ch.stand().edge() ? ch.stand().pos() : null);
        if (walker.isFailed()) {
            walker.stop();
            return false;
        }
        planned(ch.stand(), target);
        walkGoal = target;
        walkGoalJob = forJob;
        walkExact = true;
        return true;
    }

    private boolean walkToSpot(ClientWorld world, ClientPlayerEntity player, PlacementSolver.Stand spot, BlockPos target, Job forJob) {
        // Nie von einem Platz mit Ausgang auf einen ohne (Bambus-Farm: ueber eine Mauer in eine Tasche gefallen)
        if (!mining && !tower.active() && canLeaveFrom(world, LocalPather.startNode(world, player)) && !canLeaveFrom(world, spot.feet())) {
            return false;
        }
        walker.setAvoid(target);
        walker.setPrecise(true);
        if (spot.edge()) walker.startTo(world, player, spot.feet(), spot.pos());
        else walker.startTo(world, player, spot.feet());
        if (walker.isFailed()) {
            walker.stop();
            return false;
        }
        planned(spot, target);
        walkGoal = target;
        walkGoalJob = forJob;
        walkExact = true;
        return true;
    }

    /** Zum Zielblock laufen - startet keinen neuen Weg, wenn schon fast dahin unterwegs. */
    private void walkTo(ClientWorld world, ClientPlayerEntity player, BlockPos target, Job forJob) {
        if (tower.active()) {
            // Oben auf der Saeule wird nicht gelaufen - der Block kommt spaeter dran.
            if (forJob == Job.BUILD && index.isOpen(target)) index.defer(target, 60, ticks, TargetIndex.Reason.ELSEWHERE);
            clearCurrent();
            return;
        }
        if (walker.isActive() && walkGoal != null && walkGoal.getSquaredDistance(target) <= 4) return;
        if (walkedInVain(player, target)) { gaveUpWalking(world, player, target, forJob); return; }
        // In der Naehe: gezielt den besten Platz, von dem aus es wirklich geht (und von dem aus
        // moeglichst viel anderes auch geht) - nicht bloss an den Rand der Reichweite.
        BlockState cur = world.getBlockState(target);
        TargetBlock place = null;
        if (cur.isAir() || cur.isReplaceable()) {
            if (forJob == Job.BUILD && index.stateAt(target) != null) place = new TargetBlock(target, index.stateAt(target));
            else if ((forJob == Job.SCAFFOLD || forJob == Job.STEP) && current != null && current.pos().equals(target)) place = current;
        }
        boolean placing = place != null;
        boolean viewJob = !placing && forJob != Job.SCAFFOLD && forJob != Job.STEP && !(cur.isAir() || cur.isReplaceable());
        if (placing || viewJob) {
            final TargetBlock t = place;
            // Abbau im Tunnel: gleich dorthin, von wo die geplante Flaeche zu sehen ist
            List<Direction> planned = mining && forJob == Job.CLEAR && clear != null ? clear.plannedFaces(world, target) : List.of();
            Predicate<PlacementSolver.Stand> ok = placing
                ? st -> PlacementSolver.solveAt(world, player, t, null, st.pos(), !st.edge(), reach).isPresent()
                : !planned.isEmpty() ? facesCheck(world, player, target, planned) : viewCheck(world, player, target);
            double eyeH = placing ? PlacementSolver.CROUCH_EYE : PlacementSolver.STAND_EYE;
            boolean cover = forJob == Job.BUILD || (mining && forJob == Job.CLEAR);
            SpotPlanner.Choice ch = chooseSpot(world, player, target, eyeH, placing, cover, ok);
            if (ch == null && placing && forJob == Job.BUILD && SpotPlanner.lastCandidates > SPOT_CHECKS && !SpotPlanner.lastAllChecked) {
                ch = chooseSpot(world, player, target, eyeH, true, true, ok, null, SPOT_CHECKS_FULL);
            }
            if (ch != null && walkChoice(player, ch, target, forJob)) {
                info = "Läuft zu " + target.toShortString();
                return;
            }
            // Von keinem erreichbaren Platz aus direkt setzbar (alle Plaetze geprueft) - dafuer braucht
            // es Hilfsblock oder Saeule. Ist tiefer noch normale Arbeit offen, gar nicht erst hinlaufen.
            if (placing && forJob == Job.BUILD && provenHard(player, target) && lowerWorkOpen(target)
                && hardDefers.merge(target, 1, Integer::sum) <= MAX_HARD_DEFERS) {
                index.defer(target, 100, ticks, TargetIndex.Reason.ELSEWHERE);
                info = "Setzt " + target.toShortString() + " später – erst das, was ohne Hilfe geht";
                walkGoal = null;
                clearCurrent();
                return;
            }
            // Bewiesen schwer und tiefer nichts mehr offen: gleich zum Platz fuer den Hilfsblock bzw. zur Saeule - nicht
            // erst blind bis an die Reichweite laufen und es dort feststellen.
            if (placing && forJob == Job.BUILD && current == null && provenHard(player, target)) {
                setCurrent(place);
                job = Job.BUILD;
                plan = null;
                retries = 0;
                if (standingHelpersFor(world, target) < MAX_HELPER_CHAIN && moveToHelperSpot(world, player)) return;
                clearCurrent();
                if (tryStartTower(world, player, place)) return;
            }
        }
        walkGoal = target;
        walkGoalJob = forJob;
        walkExact = false;
        plannedStand = null;
        walker.setAvoid(target);
        walker.start(world, player, target, workReach);
        info = walker.isFailed()
            ? "Kein Weg zu " + target.toShortString()
            : "Läuft zu " + target.toShortString();
    }

    /**
     * Durchgang fuer alles Aufgegebene. Den ersten gibt es immer, jeden weiteren nur, wenn seit
     * dem letzten Durchgang Bloecke fertig geworden sind - so baut er, solange es vorangeht,
     * und hoert auf, wenn wirklich nichts mehr geht.
     */
    /**
     * Abbau: Bloecke, die er unterwegs aufgab (gerade nicht erreichbar, verdeckt, zu oft zurueckgestellt), am Ende
     * nochmal - inzwischen ist ringsum ausgehoben und er kommt oft von anderswo heran. Vorher blieben sie einfach
     * stehen (Nutzer 2026-12-08: "laesst manchmal ohne Grund Bloecke aus").
     */
    /**
     * Ist die 3x3-Spitzhacke so abgenutzt, dass sie nicht mehr benutzt wird? Dann erst reparieren (Mending + XP-Flaschen)
     * - oder anhalten und melden, statt mit der normalen Spitzhacke weiterzumachen. true = jetzt nicht abbauen.
     */
    /** Abbau: ein Werkzeug mit Mending muss repariert werden, aber es sind keine XP-Flaschen da. */
    private boolean needsXpBuy(ClientPlayerEntity player) {
        return mining && coconut.builder.mine.AutoMend.bottles(player) == 0
            && coconut.builder.mine.AutoMend.damagedMendingTool(player) >= 0;
    }

    /**
     * XP-Flaschen im /shop kaufen - vorher das Inventar per /sell leeren, damit Platz (und Geld) da ist. Laeuft der
     * Verkauf, kommt der Einkauf beim naechsten Durchgang dran (dann ist nichts Unnoetiges mehr da oder der /sell-Abstand
     * laeuft). true = Verkauf oder Einkauf laeuft jetzt.
     */
    private boolean startXpBuy(ClientPlayerEntity player) {
        if (xpBuy.blocked()) return false;
        if (BuilderConfig.get().sellWhenFull && !semi() && sell.start(player, ticks)) {
            info = "Vor dem XP-Kauf: verkauft Unnötiges per /sell";
            coconut.builder.BuilderCore.LOG.info("[Builder] Auto-Mend: erst /sell, dann XP-Flaschen kaufen");
            return true;
        }
        if (!xpBuy.start(player)) return false;
        info = xpBuy.info();
        return true;
    }

    private boolean hold3x3ForMend(ClientPlayerEntity player, BlockState cur) {
        if (!cur.isIn(net.minecraft.registry.tag.BlockTags.PICKAXE_MINEABLE) || cur.isIn(net.minecraft.registry.tag.BlockTags.SHOVEL_MINEABLE)) return false;
        net.minecraft.entity.player.PlayerInventory inv = player.getInventory();
        int t = coconut.builder.mine.MineTools.find3x3Any(inv, cur);
        if (t < 0) return false;
        net.minecraft.item.ItemStack pick = inv.getStack(t);
        if (coconut.builder.mine.MineTools.usable(pick)) return false;
        String name = pick.getName().getString();
        boolean canMend = BuilderConfig.get().autoMend && coconut.builder.mine.AutoMend.hasMending(pick);
        if (canMend && coconut.builder.mine.AutoMend.bottles(player) > 0) {
            if (mend.start(player)) { info = mend.info(); return true; }
            info = "Wartet, um die " + name + " gleich nochmal zu reparieren";
            logIdle(player);
            return true;
        }
        // Keine Flaschen: im /shop nachkaufen
        if (canMend && mining && startXpBuy(player)) return true;
        stop();
        info = "Angehalten – die " + name + " ist fast kaputt" + (canMend ? " und es sind keine XP-Flaschen da (Nachkauf im /shop klappte nicht)" : " (ohne Reparatur)")
            + ". Mit der normalen Spitzhacke geht der 3x3-Abbau nicht.";
        MinecraftClient.getInstance().player.sendMessage(net.minecraft.text.Text.literal("§6[Area Miner] §f" + info), false);
        return true;
    }

    private boolean retryClearPass(ClientWorld world) {
        if (clear == null || clearRetryPasses >= MAX_RETRY_PASSES || clear.done() <= clearRetryMark) return false;
        clearRetryPasses++;
        clearRetryMark = clear.done();
        int again = clear.retryDropped(world);
        if (again == 0) return false;
        touches.clear();
        cleanViewTried.clear();
        scaffoldBad.clear();
        stepBad.clear();
        walkFrom.clear();
        walkVain.clear();
        routeTries.clear();
        routeBadNodes.clear();
        coconut.builder.BuilderCore.LOG.info("[Builder] Abbau: neuer Durchgang fuer {} aufgegebene Bloecke", again);
        return true;
    }

    private boolean retryPass(ClientWorld world) {
        if (index.confirmed() <= retryMark || retryPasses >= MAX_RETRY_PASSES) return false;
        retryPasses++;
        int again = index.retryDropped(world);
        retryMark = index.confirmed();
        if (again == 0) return false;
        touches.clear();
        towerFails.clear();
        badTowerBases.clear();
        heightPlan = null;
        planMiss.clear();
        escapeOpened.clear();
        escapeExit = null;
        stepBad.clear();
        scaffoldBad.clear();
        railHelpCells.clear();
        railHelpFails.clear();
        railHelpTriedFrom.clear();
        railHelpTopFailed.clear();
        railSupportFor.clear();
        railHelperFor.clear();
        railHelpStanding.retainAll(helpers.keySet()); // stehende bleiben markiert
        walkFrom.clear();
        walkVain.clear();
        routeTries.clear();
        routeBadNodes.clear();
        coconut.builder.BuilderCore.LOG.info("[Builder] Neuer Durchgang: versucht {} aufgegebene Bloecke nochmal", again);
        return true;
    }

    /** Material ist alle (und nirgends mehr zu holen): Bau anhalten und melden, was fehlt. */
    private void stopForMaterial(ClientWorld world, ClientPlayerEntity player) {
        Map<Item, Integer> missing = missingForWaiting(player);
        running = false;
        walker.stop();
        standUp();
        info = "Angehalten – es fehlt: " + MaterialManager.describe(missing, 4) + " (" + index.confirmed() + " von " + index.total() + " fertig)";
        player.sendMessage(net.minecraft.text.Text.literal("§6[Auto Builder] §f" + info), false);
        coconut.builder.BuilderCore.LOG.info("[Builder] {}", info);
    }

    /** Noch ein Anlauf fuer {@code pos} - zu viele ohne Annaeherung? */
    private boolean overTouched(ClientPlayerEntity player, BlockPos pos) {
        double d = player.getEyePos().distanceTo(Vec3d.ofCenter(pos));
        Touch t = touches.get(pos);
        if (t != null && d < t.dist() - 2) { touches.put(pos, new Touch(t.count(), d)); return false; } // kam naeher
        int n = t == null ? 1 : t.count() + 1;
        touches.put(pos, new Touch(n, t == null ? d : Math.min(t.dist(), d)));
        return n > MAX_TOUCHES;
    }

    /**
     * Soll er zum wiederholten Mal von (fast) derselben Stelle aus zu {@code target} laufen?
     * Dann hat das Laufen nichts gebracht (Weg endet sofort, Ziel bleibt ausser Reichweite).
     */
    private boolean walkedInVain(ClientPlayerEntity player, BlockPos target) {
        Vec3d here = player.getEntityPos();
        Vec3d from = walkFrom.put(target, here);
        if (from == null || from.squaredDistanceTo(here) > 1.0) {
            walkVain.remove(target);
            return false;
        }
        return walkVain.merge(target, 1, Integer::sum) >= MAX_VAIN_WALKS;
    }

    /** Laufen hilft nicht: hochbauen, sonst zurueckstellen - aber nie immer wieder losrennen. */
    private void gaveUpWalking(ClientWorld world, ClientPlayerEntity player, BlockPos target, Job forJob) {
        walkFrom.remove(target);
        walkVain.remove(target);
        walker.stop();
        walkGoal = null;
        BlockState want = forJob == Job.BUILD ? index.stateAt(target) : null;
        if ((want != null || forJob == Job.HELPER) && tryRoute(world, player, target, forJob != Job.HELPER)) return;
        if (forJob == Job.HELPER) {
            PlacementSolver.Stand spot = PlacementSolver.findViewSpot(world, player, target, reach);
            if (spot != null && walkToSpot(world, player, spot, target, Job.HELPER)) { info = "Geht zum Hilfsblock bei " + target.toShortString(); return; }
        }
        if (want != null && tryStartTower(world, player, new TargetBlock(target, want))) return;
        switch (forJob) {
            case BUILD -> index.defer(target, 100, ticks, TargetIndex.Reason.NO_PATH);
            case CLEAR -> { if (clear != null) clear.defer(target, 100, ticks); }
            case HELPER -> {
                // Hoch oben stehengebliebener Hilfsblock: zu Fuss nicht erreichbar - einen Weg (Stufen) hinbauen,
                // statt ihn nach ein paar Anlaeufen stehen zu lassen.
                // Geht auch das nicht (Rest einer Weg-Treppe hoch in der Luft): eine Saeule daneben, von oben abbauen.
                if (!tryRoute(world, player, target, true) && !tryTowerForHelper(world, player, target)) helperWalkFailed(target);
            }
            case SCAFFOLD -> scaffoldFailed(target);
            case STEP -> stepBad.add(target);
            case DIG -> digFailed(target, "kommt nicht hin");
        }
        info = "Kommt nicht näher an " + target.toShortString() + " – später nochmal";
        clearCurrent();
    }

    /**
     * Naechster zu Fuss erreichbarer Platz auf echtem Boden (nicht auf einem eigenen Hilfsblock).
     * Von dort aus gesehen wird die Hilfsbruecke von hinten abgebaut - so endet er nie auf
     * einem einzelnen Block in der Luft.
     */
    private BlockPos groundAnchor(ClientWorld world, ClientPlayerEntity player) {
        BlockPos start = LocalPather.startNode(world, player);
        java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        open.add(start);
        seen.add(start);
        while (!open.isEmpty() && seen.size() < 600) {
            BlockPos c = open.poll();
            // Echter Boden: weder Hilfs-/Brueckenblock noch ein Block des Baus (das Dach ist kein Boden - sonst baut
            // er die Treppe vom Boden her ab und bleibt oben stehen).
            if (!helpers.containsKey(c.down()) && !scaffold.contains(c.down()) && (placed == null || placed.stateAt(c.down()) == null)) return c;
            for (Direction d : Direction.Type.HORIZONTAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos n = c.offset(d).up(dy);
                    if (seen.add(n) && coconut.builder.path.PathFinder.standable(world, n)) open.add(n);
                }
            }
        }
        return player.getBlockPos();
    }

    /** So viele neue Stegbloecke ohne gesetzten Schematic-Block, dann wird der Steg nicht weiter verlaengert. */
    private static final int MAX_USELESS_STEPS = 2;

    /** So viele Hilfsbloecke darf ein Zielblock hoechstens bekommen (Kette: Boden -> Hilfsblock -> Ziel). */
    private static final int MAX_HELPER_CHAIN = 2;

    /** Wie viele (normale) Hilfsbloecke stehen schon fuer diesen Zielblock? */
    private int standingHelpersFor(ClientWorld world, BlockPos target) {
        int n = 0;
        for (Map.Entry<BlockPos, BlockPos> e : helpers.entrySet()) {
            if (!e.getValue().equals(target) || scaffold.contains(e.getKey())) continue;
            if (!ClearIndex.isClear(world.getBlockState(e.getKey()))) n++;
        }
        return n;
    }

    /** Steht fuer diesen Zielblock schon ein (normaler) Hilfsblock? Alte Eintraege fuer abgebaute zaehlen nicht. */
    private boolean standingHelperFor(ClientWorld world, BlockPos target) {
        for (Map.Entry<BlockPos, BlockPos> e : helpers.entrySet()) {
            if (!e.getValue().equals(target) || scaffold.contains(e.getKey())) continue;
            if (!ClearIndex.isClear(world.getBlockState(e.getKey()))) return true;
        }
        return false;
    }

    /** Steht in Reichweite ein Hilfsblock, dessen Zielblock fertig ist (gleich an der Reihe zum Abbauen)? */
    private boolean helperDueNear(ClientWorld world, ClientPlayerEntity player) {
        for (Map.Entry<BlockPos, BlockPos> e : helpers.entrySet()) {
            BlockPos h = e.getKey();
            if (scaffold.contains(h) || tower.blocks.contains(h) || !inClickReach(player, h)) continue;
            if (ClearIndex.isClear(world.getBlockState(h))) continue;
            if (helperAttempts.getOrDefault(h, 0) >= HELPER_MAX_ATTEMPTS) continue;
            // Bewusst verschoben (der Abbau naehme ihm den Weg nach unten): nicht darauf warten - sonst steht er
            // bis zu 5 x 200 Ticks oben und wartet auf einen Abbau, der gar nicht kommen darf.
            Long ready = helperReadyAt.get(h);
            if (ready != null && ready > ticks) {
                boolean onCol = tower.base != null && tower.baseGrounded && tower.onColumn(player.getBlockPos());
                if (!onCol || Sight.visibleHit(world, player, player.getEyePos(), h, reach).isEmpty()) continue;
                helperReadyAt.put(h, ticks - HELPER_DELAY); // jetzt faellig - die Saeule ist sein Abstieg
            }
            BlockState want = placed.stateAt(e.getValue());
            if (want == null || !index.isOpen(e.getValue()) || WorldScanner.matches(world.getBlockState(e.getValue()), want)) return true;
        }
        return false;
    }

    /**
     * Hier ist fuer den Planer nichts mehr zu tun - bevor er weitergeht, noch erledigen, wofuer er
     * sonst zurueckkommen muesste: ein Hilfsblock in Reichweite wird gleich frei (kurz warten und
     * ihn abbauen), oder ein zurueckgestellter Block in Reichweite laesst sich inzwischen von hier
     * aus setzen. true = etwas davon laeuft (current gesetzt) bzw. er wartet kurz (current null).
     */
    private boolean finishHereFirst(ClientWorld world, ClientPlayerEntity player) {
        if (helperDueSoonNear(world, player)) {
            info = "Wartet kurz, um den Hilfsblock hier gleich abzubauen";
            return true;
        }
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        int checks = 0;
        for (BlockPos p : index.retryableNear(player.getEyePos(), reach + 0.5, ticks, RETRY_MIN_AGE)) {
            if (trapWaits.containsKey(p)) continue; // wuerde ihn einmauern - bleibt fuer spaeter von aussen
            if (++checks > RETRY_HERE_CHECKS) break;
            BlockState want = index.stateAt(p);
            if (want == null || !inv.canBuild(SpecialBlocks.recipeFor(want))) continue;
            BlockState cur = world.getBlockState(p);
            if (WorldScanner.done(world, p, want)) { index.markCorrect(p); continue; }
            if (RailSim.isRail(want) && BuildPlanner.railFit(world, index, p, null) == BuildPlanner.RailFit.PARTIAL) {
                index.markRailPartial(p);
                continue;
            }
            TargetBlock t = new TargetBlock(p, want);
            if (!doableHere(world, player, t)) continue;
            index.release(p);
            if (!BuildPlanner.stillWanted(world, index, inv, ticks, p)) continue;
            setCurrent(t);
            job = Job.BUILD;
            plan = null;
            retries = 0;
            return true;
        }
        // Aufgegebenes hier, das nur zugebaut ist: jetzt mit kurzem Rueckbau, nicht erst ganz am Schluss.
        return tryOpenAccess(world, player, true);
    }

    /** So viele zurueckgestellte Bloecke in Reichweite prueft er vor dem Weggehen hoechstens. */
    private static final int RETRY_HERE_CHECKS = 8;
    /** ... und nur solche, die nicht eben erst gescheitert sind. */
    private static final int RETRY_MIN_AGE = 40;

    /** Steht in Reichweite ein Hilfsblock, dessen Zielblock fertig ist, der aber noch nicht abgebaut werden darf? */
    private boolean helperDueSoonNear(ClientWorld world, ClientPlayerEntity player) {
        for (Map.Entry<BlockPos, Long> e : helperReadyAt.entrySet()) {
            BlockPos h = e.getKey();
            if (!helpers.containsKey(h) || scaffold.contains(h) || tower.blocks.contains(h)) continue;
            if (ticks - e.getValue() >= HELPER_DELAY) continue; // schon faellig - kommt ohnehin gleich dran
            if (e.getValue() > ticks) continue;                  // bewusst verschoben (wuerde ihn abschneiden)
            if (helperAttempts.getOrDefault(h, 0) >= HELPER_MAX_ATTEMPTS) continue;
            if (!inClickReach(player, h) || ClearIndex.isClear(world.getBlockState(h))) continue;
            return true;
        }
        return false;
    }

    /** Oben auf der Saeule: ein offener Block, der sich von genau hier aus setzen laesst (naechster zuerst). */
    private TargetBlock doableFromHere(ClientWorld world, ClientPlayerEntity player) {
        Vec3d eye = player.getEyePos();
        double r2 = (reach + 0.5) * (reach + 0.5);
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        List<BlockPos> near = index.activeNear(player.getBlockPos(), (int) Math.ceil(reach + 1));
        near.removeIf(p -> eye.squaredDistanceTo(Vec3d.ofCenter(p)) > r2);
        // Unten zuerst, in einer Ebene die fernen zuerst (nahe verdeckten sonst ihre Klickflaechen).
        near.sort(java.util.Comparator.<BlockPos>comparingInt(BlockPos::getY)
            .thenComparingDouble(p -> -eye.squaredDistanceTo(Vec3d.ofCenter(p))));
        int checks = 0;
        for (BlockPos p : near) {
            BlockState want = index.stateAt(p);
            if (want == null) continue;
            BlockState cur = world.getBlockState(p);
            if (!cur.isAir() && !cur.isReplaceable()) continue;
            if (!inv.canBuild(SpecialBlocks.recipeFor(want))) continue;
            if (++checks > TOP_CHECKS) break;
            TargetBlock t = new TargetBlock(p, want);
            // Erst der (billigere) Klick von hier, dann alle Regeln des Planers (Gleis-Sperre, Wasser dicht, Ausloeser ...)
            if (PlacementSolver.solve(world, player, t).isPresent() && BuildPlanner.stillWanted(world, index, inv, ticks, p)) return t;
        }
        return null;
    }

    /**
     * Wie viele offene Bloecke liessen sich von der Spitze dieser Saeule aus setzen? Die
     * Saeule mit der besten Ausbeute spart das Runter-und-wieder-Hoch fuer jeden Block.
     */
    private int towerCoverage(ClientWorld world, ClientPlayerEntity player, Tower.Plan p, MaterialManager.InvSnapshot inv) {
        int topY = p.base().getY() + p.height();
        Vec3d feet = new Vec3d(p.base().getX() + 0.5, topY, p.base().getZ() + 0.5);
        Vec3d eye = feet.add(0, 1.62, 0);
        BlockPos columnTop = new BlockPos(p.base().getX(), topY - 1, p.base().getZ());
        double r2 = (reach + 0.5) * (reach + 0.5);
        int count = 0, checks = 0;
        for (BlockPos q : index.activeNear(BlockPos.ofFloored(eye), (int) Math.ceil(reach + 1))) {
            if (eye.squaredDistanceTo(Vec3d.ofCenter(q)) > r2) continue;
            BlockState want = index.stateAt(q);
            if (want == null) continue;
            BlockState cur = world.getBlockState(q);
            if (!cur.isAir() && !cur.isReplaceable()) continue;
            if (!inv.canBuild(SpecialBlocks.recipeFor(want))) continue;
            if (++checks > TOWER_SCORE_CHECKS) break;
            final Vec3d f = feet;
            if (PlacementSolver.solveAt(world, player, new TargetBlock(q, want), columnTop, feet, true, reach)
                .map(pp -> Tower.clearOfColumn(pp, f, p.base(), topY)).orElse(false)) count++;
        }
        return count;
    }

    // ------------------------------------------------------------------ Weg bauen

    /**
     * Ein gebauter Weg wird so gegangen, wie er geplant ist: jeder Bau-Schritt von der Wegstelle aus, fuer
     * die er gedacht ist - nicht von irgendwo, wo er dann nicht anzuklicken ist. Steht er noch nicht dort,
     * erst hingehen (die vorigen Schritte haben den Fussweg dorthin geschaffen). true = laeuft hin.
     */
    private boolean routeWalkToStep(ClientWorld world, ClientPlayerEntity player) {
        if (route.isEmpty() || walker.isActive() || tower.active() || semi()) return false;
        coconut.builder.path.PathFinder.RouteAction a = null;
        for (coconut.builder.path.PathFinder.RouteAction r : route) {
            BlockState s = world.getBlockState(r.pos());
            boolean done = r.place() ? (!s.isAir() && !s.isReplaceable()) : (s.isAir() || s.isReplaceable());
            if (!done) { a = r; break; }
        }
        if (a == null || a.from() == null) return false;
        BlockPos at = player.getBlockPos();
        if (at.equals(a.from()) || (at.getX() == a.from().getX() && at.getZ() == a.from().getZ() && Math.abs(at.getY() - a.from().getY()) <= 1)) return false;
        if (a.from().equals(routeStepWalked)) return false; // schon einmal hingegangen - dann von hier aus versuchen
        routeStepWalked = a.from();
        walker.setPrecise(true);
        walker.startTo(world, player, a.from());
        if (walker.isFailed()) {
            walker.stop();
            routeBadNodes.add(a.from()); // derselbe Weg kaeme sonst gleich wieder (Log: 11x hintereinander)
            abandonRoute("Wegstelle " + a.from().toShortString() + " nicht erreichbar");
            return false;
        }
        info = "Geht auf dem Weg zu " + a.from().toShortString() + " (nächster Schritt: " + (a.place() ? "Block setzen" : "wegräumen") + ")";
        return true;
    }

    /** Wegstelle, zu der er fuer den naechsten Schritt zuletzt gegangen ist (je Stelle nur einmal). */
    private BlockPos routeStepWalked;
    /** Wegstellen, die sich als nicht erreichbar zeigten: Wege ueber sie werden nicht mehr genommen. */
    private final java.util.Set<BlockPos> routeBadNodes = new java.util.HashSet<>();

    /** Naechster Schritt eines gebauten Weges (Boden setzen / Block wegraeumen). true = angefangen. */
    private boolean routeNext(ClientWorld world, ClientPlayerEntity player) {
        while (!route.isEmpty()) {
            coconut.builder.path.PathFinder.RouteAction a = route.peek();
            BlockState s = world.getBlockState(a.pos());
            boolean done = a.place() ? (!s.isAir() && !s.isReplaceable()) : (s.isAir() || s.isReplaceable());
            if (done) { route.poll(); continue; }
            if (a.place()) {
                // Abbau: gefuellte Mitte bzw. Boden im Bereich - ein Block, den die 3x3-Spitzhacke mitnimmt
                Item fill = fillForMining.contains(a.pos()) ? coconut.builder.mine.MineTools.fillItem(player.getInventory()) : null;
                Item item = fill != null ? fill : helperItem(player);
                if (item == null) { abandonRoute("keine Hilfsbloecke"); return false; }
                setCurrent(new TargetBlock(a.pos(), net.minecraft.block.Block.getBlockFromItem(item).getDefaultState()));
                job = Job.SCAFFOLD;
                scaffoldTarget = routeGoal;
                if (clear != null) clear.protect(a.pos());
                info = "Baut sich einen Weg: Block bei " + a.pos().toShortString() + " (noch " + route.size() + ")";
            } else {
                setCurrent(new TargetBlock(a.pos(), net.minecraft.block.Blocks.AIR.getDefaultState()));
                job = Job.DIG;
                info = "Räumt den Weg frei bei " + a.pos().toShortString() + " (noch " + route.size() + ")";
            }
            plan = null;
            retries = 0;
            spotTries = 0;
            return true;
        }
        return false;
    }

    /**
     * Kein Fussweg zu {@code goal}: einen Weg mit Bau-Schritten suchen (Luecken mit Hilfsbloecken
     * ueberbruecken, natuerliche Hindernisse wegraeumen). true = Weg wird gebaut.
     */
    private boolean tryRoute(ClientWorld world, ClientPlayerEntity player, BlockPos goal) {
        return tryRoute(world, player, goal, true);
    }

    /** {@code mayPlace}: darf der Weg Bloecke setzen? (Zum Abbauen von Hilfsbloecken nicht - sonst entstehen neue.) */
    private boolean tryRoute(ClientWorld world, ClientPlayerEntity player, BlockPos goal, boolean mayPlace) {
        return tryRoute(world, player, goal, mayPlace, MAX_ROUTE_ACTIONS);
    }

    /** Wie oben, aber nur Wege mit hoechstens {@code maxActions} Bau-Schritten. */
    private boolean tryRoute(ClientWorld world, ClientPlayerEntity player, BlockPos goal, boolean mayPlace, int maxActions) {
        if (semi() || tower.active() || !route.isEmpty()) return false;
        if (routeTries.getOrDefault(goal, 0) >= MAX_ROUTE_TRIES) return false;
        routeTries.merge(goal, 1, Integer::sum);
        Item item = helperItem(player);
        int blocks = item == null ? 0 : MaterialManager.available(player).getOrDefault(item, 0);
        coconut.builder.path.PathFinder.Route r = coconut.builder.path.PathFinder.findRoute(world,
            LocalPather.startNode(world, player), goal, workReach,
            p -> mayPlace && item != null && placed.stateAt(p) == null && !helpers.containsKey(p) && !scaffoldBad.contains(p),
            p -> breakableForRoute(world, p));
        if (r == null || r.actions().isEmpty() || r.actions().size() > maxActions) return false;
        if (r.nodes().stream().anyMatch(routeBadNodes::contains)) return false;
        long places = r.actions().stream().filter(coconut.builder.path.PathFinder.RouteAction::place).count();
        if (places > blocks) return false;
        route.clear();
        route.addAll(r.actions());
        routeGoal = goal;
        routeStepWalked = null;
        walker.stop();
        walkGoal = null;
        clearCurrent();
        info = "Baut sich einen Weg zu " + goal.toShortString() + " (" + r.actions().size() + " Schritte)";
        coconut.builder.BuilderCore.LOG.info("[Builder] Kein Fussweg zu {} - baut sich einen Weg: {} Bloecke setzen, {} wegraeumen: {}",
            goal.toShortString(), places, r.actions().size() - places,
            r.actions().stream().map(a -> (a.place() ? "+" : "-") + a.pos().toShortString()).collect(java.util.stream.Collectors.joining(" ")));
        return true;
    }

    /** So lange (Ticks) ohne fertigen Block, bevor er prueft, ob er festsitzt. */
    private static final int STUCK_ESCAPE_TICKS = 300;
    private long lastEscapeTry = Long.MIN_VALUE / 2;

    /**
     * Allgemeine Feststeck-Erkennung: kommt er eine Weile nicht voran und von hier aus nicht mehr aus der
     * Grundflaeche des Baus heraus (oben ohne Rueckweg, in einem Kanal eingesperrt ...), dann den Notausgang
     * nach draussen suchen (eigene Hilfsbloecke wegraeumen, notfalls tiefer springen). true = laeuft.
     */
    private boolean escapeIfStuck(ClientWorld world, ClientPlayerEntity player) {
        if (mining || semi() || tower.active() || !route.isEmpty() || placed == null || walker.isActive()) return false;
        if (!escapeNow && (ticks - lastConfirmTick < STUCK_ESCAPE_TICKS || ticks - lastEscapeTry < STUCK_ESCAPE_TICKS)) return false;
        escapeNow = false;
        lastEscapeTry = ticks;
        BlockPos feet = LocalPather.startNode(world, player);
        if (canLeaveFrom(world, feet) && groundState(world, feet) != 0) return false;
        // Ziel: knapp ausserhalb der Grundflaeche, auf der naechsten Seite, unten
        int x0 = placed.minX(), x1 = placed.maxX(), z0 = placed.minZ(), z1 = placed.maxZ();
        int dxl = feet.getX() - x0, dxh = x1 - feet.getX(), dzl = feet.getZ() - z0, dzh = z1 - feet.getZ();
        int m = Math.min(Math.min(dxl, dxh), Math.min(dzl, dzh));
        BlockPos goal = m == dxl ? new BlockPos(x0 - 3, placed.minY(), feet.getZ())
            : m == dxh ? new BlockPos(x1 + 3, placed.minY(), feet.getZ())
            : m == dzl ? new BlockPos(feet.getX(), placed.minY(), z0 - 3)
            : new BlockPos(feet.getX(), placed.minY(), z1 + 3);
        coconut.builder.BuilderCore.LOG.info("[Builder] Sitzt fest bei {} (kommt nicht aus dem Bau) - sucht einen Weg hinaus nach {}",
            feet.toShortString(), goal.toShortString());
        if (tryEscapeRoute(world, player, goal)) return true;
        return tryRoute(world, player, goal, true);
    }

    /**
     * Notausgang: kein Weg (auch kein gebauter) zur Kiste - meist hat er sich mit eigenen Hilfs-/Wegbloecken
     * eingesperrt. Dann darf der Weg auch die wegraeumen (sie sind ohnehin nur voruebergehend).
     */
    private boolean tryEscapeRoute(ClientWorld world, ClientPlayerEntity player, BlockPos goal) {
        if (semi() || tower.active() || !route.isEmpty()) return false;
        // Erst ohne Sprung (Nutzerentscheidung 2026-10-03: "erst Treppe, sonst springen"): eigene Bloecke wegraeumen und
        // notfalls eine Treppe an der Wand hinunter bauen (PathFinder "Stufe hinunter"). Geht das nicht: bei fast vollem
        // Leben ein Fall bis 5 Bloecke (kostet hoechstens ein Herz) - sonst saesse er oben fest.
        int blocks = helperBlockCount(player);
        Predicate<BlockPos> mayPlace = p -> blocks > 0 && placed.stateAt(p) == null && !helpers.containsKey(p) && !scaffoldBad.contains(p);
        Predicate<BlockPos> mayBreak = p -> breakableForRoute(world, p)
            || ((helpers.containsKey(p) || scaffold.contains(p) || ownBlock(world, p)) && !tower.blocks.contains(p));
        coconut.builder.path.PathFinder.Route r = coconut.builder.path.PathFinder.findRoute(world,
            LocalPather.startNode(world, player), goal, workReach, mayPlace, mayBreak);
        if (r != null && r.actions().stream().filter(coconut.builder.path.PathFinder.RouteAction::place).count() > blocks) r = null;
        if (r != null && r.actions().size() > MAX_ROUTE_ACTIONS) r = null;
        boolean jump = false;
        if (r == null && player.getHealth() >= 16f) {
            coconut.builder.path.PathFinder.escapeFall = 5;
            try {
                r = coconut.builder.path.PathFinder.findRoute(world, LocalPather.startNode(world, player), goal, workReach, p -> false, mayBreak);
            } finally {
                coconut.builder.path.PathFinder.escapeFall = 0;
            }
            // Wegraeumen nur VOR dem tiefen Fall (danach kaeme er mit normaler Wegsuche nicht mehr an die Stelle) und
            // hoechstens ein Herz Schaden auf dem ganzen Weg.
            if (r != null && !r.actions().isEmpty()) {
                java.util.Set<BlockPos> before = new java.util.HashSet<>();
                BlockPos prevNode = LocalPather.startNode(world, player);
                before.add(prevNode);
                for (BlockPos n : r.nodes()) {
                    if (prevNode.getY() - n.getY() > 3) break; // erster tiefer Fall
                    before.add(n);
                    prevNode = n;
                }
                for (var a : r.actions()) if (a.from() != null && !before.contains(a.from())) { r = null; break; }
            }
            if (r != null) {
                double prev = coconut.builder.path.PathFinder.feetY(world, LocalPather.startNode(world, player));
                int dmg = 0;
                for (BlockPos n : r.nodes()) {
                    double f = coconut.builder.path.PathFinder.feetY(world, n);
                    if (Double.isNaN(f)) continue;
                    if (prev - f > 3.0) dmg += (int) Math.ceil(prev - f - 3.0);
                    prev = f;
                }
                if (dmg > 2 || player.getHealth() - dmg < 12f) r = null;
            }
            jump = r != null;
        }
        // Letzte Stufe: eingeklemmt zwischen fertigen Bloecken des Baus (z.B. unter Gittern in einem 1,5 hohen Kanal) -
        // hoechstens 3 schlichte Bauplan-Bloecke kurz abbauen; sie fehlen danach und werden normal neu gesetzt.
        java.util.List<BlockPos> opened = new java.util.ArrayList<>();
        if (r == null) {
            MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
            coconut.builder.path.PathFinder.Route r2 = coconut.builder.path.PathFinder.findRoute(world, LocalPather.startNode(world, player),
                goal, workReach, mayPlace, mayBreak.or(q -> escapeOpenOk(world, q, inv)));
            if (r2 != null) {
                long places2 = r2.actions().stream().filter(coconut.builder.path.PathFinder.RouteAction::place).count();
                for (var a : r2.actions()) if (!a.place() && placed.stateAt(a.pos()) != null) opened.add(a.pos());
                if (opened.size() <= 3 && places2 <= blocks && r2.actions().size() <= MAX_ROUTE_ACTIONS) r = r2;
                else opened.clear();
            }
        }
        coconut.builder.BuilderCore.LOG.info("[Builder] Notausgang zu {}: {}", goal.toShortString(),
            r == null ? "kein Weg" : r.actions().size() + " Schritte, " + r.nodes().size() + " Wegpunkte");
        if (r == null || r.actions().size() > MAX_ROUTE_ACTIONS) return false;
        if (r.actions().isEmpty()) {
            // Nichts wegzuraeumen, nur ein tiefer Sprung (oben auf dem Bau ohne Rueckweg): dem Weg genau folgen.
            if (r.nodes().isEmpty()) return false;
            walker.follow(player, r.nodes(), null);
            info = jump ? "Sitzt oben fest – keine Treppe möglich, springt hinunter (kostet etwas Leben)"
                : "Sitzt fest – geht über einen Abstieg hinunter";
            coconut.builder.BuilderCore.LOG.info("[Builder] {}", info);
            return true;
        }
        for (var a : r.actions()) {
            if (helpers.containsKey(a.pos())) { helpers.remove(a.pos()); scaffold.remove(a.pos()); }
        }
        // Erst wegraeumen, dann gleich der Sprung (naechster Notausgang ohne Wartezeit, dann ohne Hindernis)
        escapeNow = jump;
        route.clear();
        route.addAll(r.actions());
        routeGoal = goal;
        routeStepWalked = null;
        walker.stop();
        walkGoal = null;
        clearCurrent();
        if (!opened.isEmpty()) {
            escapeOpened.addAll(opened);
            trapWaits.keySet().removeAll(opened);
            escapeExit = goal;
            coconut.builder.BuilderCore.LOG.info("[Builder] Eingesperrt zwischen fertigen Bloecken - baut kurz {} ab (werden danach neu gesetzt)",
                opened.stream().map(BlockPos::toShortString).collect(java.util.stream.Collectors.joining(" | ")));
        }
        coconut.builder.BuilderCore.LOG.info("[Builder] Eingesperrt - raeumt sich einen Weg hinaus frei: {}",
            r.actions().stream().map(a -> "-" + a.pos().toShortString()).collect(java.util.stream.Collectors.joining(" ")));
        return true;
    }

    /**
     * Darf der Notausgang diesen fertigen Bauplan-Block kurz abbauen? Wie beim Zugang freimachen (zaeh, Wasser,
     * Material zum Neusetzen), dazu: keine Schiene, kein Redstone, und nichts daneben, das an ihm haengt (nur volle
     * Bloecke daneben, ausser darunter).
     */
    private boolean escapeOpenOk(ClientWorld world, BlockPos p, MaterialManager.InvSnapshot inv) {
        if (!mayOpenFor(world, p, inv)) return false;
        BlockState want = index.stateAt(p);
        if (want == null || RailSim.isRail(want) || redstoneSensitive(want)) return false;
        for (Direction d : Direction.values()) {
            BlockPos np = p.offset(d);
            BlockState n = world.getBlockState(np);
            if (n.isAir()) continue;
            // Sand/Kies darueber fiele in die Luecke; Observer, Kolben & Co. reagieren auf sie
            if (n.getBlock() instanceof net.minecraft.block.FallingBlock) { if (d == Direction.UP) return false; continue; }
            if (redstoneSensitive(n)) return false;
            // darunter darf nur etwas sein, das nicht an ihm haengt (Laterne, Glocke, Ranken, Deckenknopf ...)
            if (d == Direction.DOWN ? hangsBelow(n) : !n.isFullCube(world, np)) return false;
        }
        return true;
    }

    /** Haengt dieser Block an der Unterseite des Blocks darueber? */
    private static boolean hangsBelow(BlockState s) {
        net.minecraft.block.Block b = s.getBlock();
        if (s.contains(net.minecraft.state.property.Properties.BLOCK_FACE)
            && s.get(net.minecraft.state.property.Properties.BLOCK_FACE) == net.minecraft.block.enums.BlockFace.CEILING) return true;
        if (s.contains(net.minecraft.state.property.Properties.HANGING) && s.get(net.minecraft.state.property.Properties.HANGING)) return true;
        return b instanceof net.minecraft.block.BellBlock || b instanceof net.minecraft.block.HangingSignBlock
            || b instanceof net.minecraft.block.SporeBlossomBlock || b instanceof net.minecraft.block.AbstractPlantPartBlock
            || b instanceof net.minecraft.block.PointedDripstoneBlock || b instanceof net.minecraft.block.HangingRootsBlock;
    }

    /** Ein einfacher Block, der nicht zur Schematic gehoert (z.B. ein vergessener eigener Hilfsblock aus Erde/Bruchstein)? */
    private boolean ownBlock(ClientWorld world, BlockPos p) {
        if (placed.stateAt(p) != null) return false;
        return HELPER_ITEMS.contains(world.getBlockState(p).getBlock().asItem());
    }

    /** Nach dem Wegraeumen fuer einen Sprung-Notausgang: gleich weiter (siehe {@link #tryEscapeRoute}). */
    private boolean escapeNow;
    /** Vom Notausgang kurz abgebaute Bauplan-Bloecke: nie von innen wieder zumauern (keine Wartezeit-Grenze). */
    private final java.util.Set<BlockPos> escapeOpened = new java.util.HashSet<>();
    /** Nach dem Freiraeumen dorthin hinaus (sonst stuende er im geoeffneten Gang und baute ihn von innen zu). */
    private BlockPos escapeExit;

    private void abandonRoute(String why) {
        escapeNow = false;
        if (route.isEmpty()) return;
        coconut.builder.BuilderCore.LOG.info("[Builder] Weg zu {} abgebrochen: {}", routeGoal == null ? "-" : routeGoal.toShortString(), why);
        route.clear();
    }

    /** Ein Abbau fuer einen Weg oder einen Zugang klappt nicht: Weg verwerfen bzw. den Zugang aufgeben. */
    private void digFailed(BlockPos pos, String why) {
        BlockPos forTarget = pos == null ? null : accessDig.get(pos);
        if (forTarget == null) { abandonRoute(why); return; }
        coconut.builder.BuilderCore.LOG.info("[Builder] Zugang fuer {} aufgegeben ({} bei {}) - baut das Abgebaute wieder auf",
            forTarget.toShortString(), why, pos.toShortString());
        accessDig.values().removeIf(forTarget::equals);
        index.releaseHolds(MinecraftClient.getInstance().world, forTarget);
    }

    // ------------------------------------------------------------------ Zugang freimachen

    /** So viele Bloecke prueft die Zugangssuche je Tick hoechstens. */
    private static final int ACCESS_CHECKS_PER_TICK = 2;

    /** Naechster Block, der fuer einen Zugang kurz weg muss. true = angefangen. */
    private boolean accessNext(ClientWorld world) {
        for (var it = accessDig.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<BlockPos, BlockPos> e = it.next();
            BlockState s = world.getBlockState(e.getKey());
            if (s.isAir() || s.isReplaceable()) { it.remove(); index.release(e.getValue()); continue; } // weg: der Block dafuer ist dran
            BlockState forState = index.stateAt(e.getValue());
            setCurrent(new TargetBlock(e.getKey(), net.minecraft.block.Blocks.AIR.getDefaultState()));
            job = Job.DIG;
            info = "Macht Platz für " + (forState == null ? "einen Block" : forState.getBlock().getName().getString())
                + ": baut " + s.getBlock().getName().getString() + " bei " + e.getKey().toShortString() + " kurz ab";
            plan = null;
            retries = 0;
            spotTries = 0;
            return true;
        }
        return false;
    }

    /**
     * Am Schluss, fuer jeden noch fehlenden Block: steht er nur deshalb nicht, weil schon fertige Bloecke
     * jeden passenden Blick versperren (Reihenfolge - z.B. ein Deckenknopf, der nach Norden zeigen soll,
     * in einem Kanal, dessen Suedwand schon steht)? Dann genau diese kurz abbauen, den Block setzen und
     * sie danach wieder hinsetzen. {@code here}: nur Bloecke hier in der Naehe, bevor er weitergeht (so
     * bleibt der Abschnitt wirklich fertig) - sonst alle, am Schluss. true = es geht damit weiter.
     */
    private boolean tryOpenAccess(ClientWorld world, ClientPlayerEntity player, boolean here) {
        if (semi() || index == null) return false;
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        Vec3d eye = player.getEyePos();
        int budget = ACCESS_CHECKS_PER_TICK; // die Suche ist nicht billig - der Rest kommt in den naechsten Ticks
        coconut.builder.path.PathFinder.Flood[] reach0 = {null}; // erst bei Bedarf fluten
        for (BlockPos t : here ? index.accessCandidates(world, eye, reach + 3) : index.unfinished(world)) {
            int[] tried = accessTries.get(t);
            if (tried != null && (tried[0] >= MAX_ACCESS_TRIES || tried[1] == index.confirmed())) continue;
            if (budget-- <= 0) return !here; // am Schluss: weiter suchen statt fertig melden
            accessTries.put(t, new int[] {tried == null ? 1 : tried[0] + 1, index.confirmed()});
            BlockState want = index.stateAt(t);
            BlockState cur = world.getBlockState(t);
            if (want == null || !(cur.isAir() || cur.isReplaceable())) continue; // anderer Block im Weg: anderes Problem
            // Wasser/Lava kommt ohnehin zuletzt und braucht keinen Blickwinkel - Rueckbau daneben liesse es nur auslaufen.
            if (BuildPlanner.isFluid(want) || SpecialBlocks.recipeFor(want).post() == SpecialBlocks.Post.WATERLOG) continue;
            if (!inv.canBuild(SpecialBlocks.recipeFor(want))) continue;
            if (reach0[0] == null) reach0[0] = coconut.builder.path.PathFinder.flood(world, LocalPather.startNode(world, player), 80, 20000);
            coconut.builder.path.PathFinder.Flood fl = reach0[0];
            // Zugangs-Standplaetze nur mit Weg zurueck auf den Boden (23a55c: Hinlehnen oben auf dem Bau, danach 2500
            // Ticks oben fest)
            Optional<PlacementSolver.Access> a = PlacementSolver.accessPlan(world, player, new TargetBlock(t, want),
                p -> mayOpenFor(world, p, inv), p -> pitAllowed(world, player, p), fl::reached, p -> canLeaveFrom(world, p), reach);
            if (a.isEmpty()) continue;
            PlacementSolver.Access acc = a.get();
            if (!acc.dig().isEmpty() && helperItem(player) == null) continue; // die Mulde liesse sich nicht wieder fuellen
            if (!index.revive(t)) index.release(t);
            for (BlockPos b : acc.remove()) {
                index.hold(b, t);
                accessDig.put(b, t);
            }
            for (BlockPos d : acc.dig()) {
                pitFill.put(d, world.getBlockState(d));
                pitFor.put(d, t);
                accessDig.put(d, t);
            }
            accessStand.put(t, acc.stand());
            touches.remove(t);
            coconut.builder.BuilderCore.LOG.info("[Builder] {} bei {} geht so nicht - {}{}setzt ihn dann von {} aus",
                want.getBlock().getName().getString(), t.toShortString(),
                acc.remove().isEmpty() ? "" : "baut dafuer kurz " + positions(new ArrayList<>(acc.remove()), 6) + " ab, ",
                acc.dig().isEmpty() ? "" : "hebt eine Mulde bei " + positions(acc.dig(), 2) + " aus, ",
                String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", acc.stand().pos().x, acc.stand().pos().y, acc.stand().pos().z));
            return true;
        }
        return false;
    }

    /**
     * Darf dieser fertige Block fuer einen Zugang kurz weg? Nur Schematic-Bloecke, die stimmen, sich
     * abbauen lassen, nichts enthalten (keine Kiste, kein Ofen ...), kein Wasser halten und fuer die
     * Material da ist - er wird ja gleich wieder gesetzt.
     */
    private boolean mayOpenFor(ClientWorld world, BlockPos p, MaterialManager.InvSnapshot inv) {
        BlockState want = index.stateAt(p);
        if (want == null || index.isOpen(p) || index.isHeld(p) || accessDig.containsKey(p)) return false;
        BlockState s = world.getBlockState(p);
        if (!WorldScanner.done(world, p, want) || s.hasBlockEntity() || !s.getFluidState().isEmpty()) return false;
        // Haelt er Wasser/Lava zurueck? Dann nie - die Luecke liesse es auslaufen (neue Quellen, gefluteter Bau).
        for (Direction d : Direction.values()) {
            if (!world.getFluidState(p.offset(d)).isEmpty() || index.fluidAt(p.offset(d), net.minecraft.fluid.Fluids.WATER)
                || index.fluidAt(p.offset(d), net.minecraft.fluid.Fluids.LAVA)) return false;
        }
        float h = s.getHardness(world, p);
        if (h < 0 || h > 5f || SpecialBlocks.recipeFor(want).placeItem() == null) return false; // nichts Zaehes (Obsidian ...)
        if (tower.blocks.contains(p) || helpers.containsKey(p) || scaffold.contains(p)) return false;
        return inv.canBuild(SpecialBlocks.recipeFor(want));
    }

    /** Gesetzte bzw. geplante Hilfsschienen -> die Schiene, fuer die sie da sind. */
    private final Map<BlockPos, BlockPos> railHelperFor = new HashMap<>();

    /**
     * Eine Hilfsschiene setzen, die der Planer sich gewuenscht hat (siehe {@link BuildPlanner#railHelperFor}):
     * sie macht ein Gleisende daneben "voll", damit sich die eigentliche Schiene nicht damit verbindet.
     * true = angefangen.
     */
    private boolean railHelperNext(ClientWorld world, ClientPlayerEntity player) {
        if (semi()) return false;
        // Oben auf Saeule/Bau: nur, was von genau hier aus geht (auch geduckt von der Kante des eigenen Feldes). Am Boden nur,
        // was zu Fuss erreichbar ist. Sonst bleibt der Wunsch stehen - eine Stuetze in der Luft neben einem Gleisfeld geht
        // oft nur von oben (Bambus-Modul, Lauf 9d: vom Boden aus "kein Weg", danach wartete die Schiene ewig).
        boolean up = tower.active();
        for (TargetIndex.RailHelp h : index.railHelpList()) {
            BlockState fw = index.stateAt(h.forRail());
            // Veraltet? (Ziel liegt schon, oder es kaeme jetzt ohne Abhilfe richtig heraus)
            if (fw == null || !index.isOpen(h.forRail()) || BuildPlanner.railReady(world, index, h.forRail(), fw, null)) {
                index.forgetRailHelp(h.forRail());
                continue;
            }
            // Passt der Wunsch noch zur Lage von jetzt? Sonst durch den aktuellen ersetzen (Bambus-Modul lauf14: ein alter
            // Wunsch ging von nirgends mehr, die Schiene kam beim Stillstand lose)
            TargetIndex.RailHelp fresh = BuildPlanner.railFix(world, index, h.forRail(), fw);
            if (fresh == null || !fresh.at().equals(h.at()) || !java.util.Objects.equals(fresh.support(), h.support())
                || fresh.state().isAir() != h.state().isAir()) {
                index.forgetRailHelp(h.forRail());
                if (fresh != null) index.requestRailHelper(fresh);
                continue;
            }
            BlockState hs = world.getBlockState(h.at());
            if (h.state().isAir()) {
                if (up) continue; // kurz abbauen nur vom Boden aus
                if (!RailSim.isRail(hs) || accessDig.containsKey(h.at()) || !index.railRemovalAllowed(h.at())) {
                    index.forgetRailHelp(h.forRail());
                    continue;
                }
                if (!footReachable(flood(world, player), h.at())) continue; // von oben spaeter bzw. gar nicht
                index.forgetRailHelp(h.forRail());
                index.noteRailRemoval(h.at()); // jede Schiene hoechstens einmal - sonst pendelt es zwischen zwei Gleisen
                // Eine fertige Schiene, die zu frueh kam, kurz abbauen - danach kommt die andere richtig heraus,
                // und sie selbst wird wieder gesetzt (zurueckgehalten, bis die andere liegt).
                index.hold(h.at(), h.forRail());
                accessDig.put(h.at(), h.forRail());
                coconut.builder.BuilderCore.LOG.info("[Builder] Schiene bei {} kam zu frueh - baut sie kurz ab, damit {} richtig liegt",
                    h.at().toShortString(), h.forRail().toShortString());
                return accessNext(world);
            }
            TargetBlock step = railHelpStep(world, player, h);
            if (step == null) { index.forgetRailHelp(h.forRail()); continue; }
            BlockPos cell = step.pos();
            if (railHelpFails.getOrDefault(cell, 0) >= RAIL_HELP_TRIES) { index.forgetRailHelp(h.forRail()); continue; }
            if (up) {
                // Vom Gebauten aus schon gescheitert: nur noch von einer Saeule, die genau dafuer steht
                if (railHelpTopFailed.contains(cell) && !(tower.base != null && tower.onColumn(player.getBlockPos()))) continue;
                double near = reach + 1.5; // auch geduckt an der Kante (bis ~0,4 weiter) - weiter weg gar nicht erst rechnen
                if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(cell)) > near * near) continue;
                boolean here = inClickReach(player, cell) && PlacementSolver.solve(world, player, step).isPresent();
                if (!here && PlacementSolver.findEdgeHere(world, player, step, reach) == null) {
                    // Nah dran und doch kein Klick: von 3 verschiedenen Feldern aus nicht - dann gilt die Stelle als gescheitert
                    // (sonst wartete die Schiene ewig auf eine Abhilfe, die nie kommt)
                    if (inClickReach(player, cell)) {
                        java.util.Set<BlockPos> from = railHelpTriedFrom.computeIfAbsent(cell.toImmutable(), k -> new java.util.HashSet<>());
                        // (auf einer Saeule, die genau dafuer gebaut wurde, zaehlt jedes Feld; sonst nur fuer den Weg von oben)
                        if (from.add(player.getBlockPos().toImmutable()) && from.size() >= 3 && railHelpTopFailed.add(cell.toImmutable())) {
                            coconut.builder.BuilderCore.LOG.info("[Builder] Hilfsschiene/Stuetze bei {} geht nicht vom Gebauten aus - spaeter eine Saeule dafuer",
                                cell.toShortString());
                        }
                    }
                    continue;
                }
            } else if (!footReachable(flood(world, player), cell)) {
                continue;
            }
            boolean support = !cell.equals(h.at());
            if (support) {
                railSupportFor.put(cell, h.forRail()); // der Wunsch bleibt stehen: danach die Hilfsschiene darauf
                info = "Setzt eine Stütze bei " + cell.toShortString() + " für eine Hilfsschiene, damit die Schiene bei "
                    + h.forRail().toShortString() + " nicht falsch abbiegt";
            } else {
                index.forgetRailHelp(h.forRail());
                railHelperFor.put(cell, h.forRail());
                info = "Setzt eine Hilfsschiene bei " + cell.toShortString() + ", damit die Schiene bei "
                    + h.forRail().toShortString() + " nicht falsch abbiegt";
            }
            railHelpCells.add(cell);
            idleReleases = 0; // Arbeit fuer eine wartende Schiene - sonst hielte die Verklemmungs-Erkennung (4 Leerlauf-Runden) das fuer Stillstand
            coconut.builder.BuilderCore.LOG.info("[Builder] {}{}", info, up ? " (von oben)" : "");
            setCurrent(step);
            job = Job.SCAFFOLD;
            scaffoldTarget = h.forRail();
            plan = null;
            retries = 0;
            spotTries = 0;
            return true;
        }
        return false;
    }

    /**
     * Naechster Schritt eines Hilfsschienen-Wunsches: erst die Stuetze (falls eine hin soll und noch keine steht), dann die
     * Hilfsschiene. null = geht nicht (Zelle belegt, kein Material).
     */
    private TargetBlock railHelpStep(ClientWorld world, ClientPlayerEntity player, TargetIndex.RailHelp h) {
        BlockState hs = world.getBlockState(h.at());
        if (!(hs.isAir() || hs.isReplaceable()) || helpers.containsKey(h.at())) return null;
        Item item = railItem(player, h.state());
        if (item == null) return null;
        if (h.support() != null) {
            BlockState ss = world.getBlockState(h.support());
            if (ss.isAir() || ss.isReplaceable()) {
                Item block = helperItem(player);
                if (block == null || helpers.containsKey(h.support())) return null;
                return new TargetBlock(h.support(), net.minecraft.block.Block.getBlockFromItem(block).getDefaultState());
            }
        }
        return new TargetBlock(h.at(), RailSim.withShape(net.minecraft.block.Block.getBlockFromItem(item).getDefaultState(), RailSim.shape(h.state())));
    }

    /**
     * Nichts anderes zu tun, aber eine Schiene wartet auf eine Hilfsschiene/Stuetze ohne Fussweg (Gleisfeld in der Luft):
     * eine Saeule, von deren Spitze aus sie geht - oben setzt railHelperNext sie dann. true = laeuft/baut.
     */
    private boolean railHelpTower(ClientWorld world, ClientPlayerEntity player) {
        if (semi() || tower.active() || !route.isEmpty()) return false;
        for (TargetIndex.RailHelp h : index.railHelpList()) {
            if (h.state().isAir() || !index.isOpen(h.forRail())) continue;
            TargetBlock step = railHelpStep(world, player, h);
            if (step == null || railHelpFails.getOrDefault(step.pos(), 0) >= RAIL_HELP_TRIES) continue;
            if (footReachable(flood(world, player), step.pos())) continue; // geht zu Fuss - macht railHelperNext
            if (tryStartTower(world, player, step, true)) {
                railHelpCells.add(step.pos()); // Scheitern der Saeule zaehlt (startDescend)
                idleReleases = 0; // Arbeit fuer eine wartende Schiene - kein Stillstand
                lastProgress = ticks;
                coconut.builder.BuilderCore.LOG.info("[Builder] Saeule fuer die Hilfsschiene/Stuetze bei {} (Schiene {})",
                    step.pos().toShortString(), h.forRail().toShortString());
                return true;
            }
        }
        return false;
    }

    /** Eine Schiene fuer die Hilfsschiene: am liebsten eine normale, sonst irgendeine, die da ist. */
    private static Item railItem(ClientPlayerEntity player, BlockState want) {
        for (Item i : List.of(Items.RAIL, Items.POWERED_RAIL, Items.DETECTOR_RAIL, Items.ACTIVATOR_RAIL)) {
            if (!MaterialManager.has(player, i)) continue;
            // Gerade Schienen (angetrieben, Melder, Aktivierung) koennen keine Kurven - fuer ein gerades Stueck reichen sie.
            return i;
        }
        return null;
    }

    /** Darf hier eine Mulde hin? Nur in Naturboden, den auch ein Weg wegraeumen duerfte - und nicht unter ihm selbst. */
    private boolean pitAllowed(ClientWorld world, ClientPlayerEntity player, BlockPos p) {
        if (!breakableForRoute(world, p) || index.isOpen(p) || pitFill.containsKey(p)) return false;
        if (world.getBlockState(p).getBlock() instanceof net.minecraft.block.FallingBlock) return false;
        return !p.equals(player.getBlockPos().down());
    }

    /**
     * Fuer den aktuellen Block gibt es einen genauen Platz aus der Zugangssuche (angelehnt, in der Mulde) -
     * und er steht noch nicht dort? Dann genau dorthin. true = laeuft.
     */
    private boolean moveToAccessStand(ClientWorld world, ClientPlayerEntity player) {
        PlacementSolver.Stand st = accessStand.get(current.pos());
        if (st == null || semi() || tower.active()) return false;
        if (player.getEntityPos().squaredDistanceTo(st.pos()) < 0.05 * 0.05 || spotTries >= MAX_SPOT_TRIES) return false;
        for (BlockPos d : pitFill.keySet()) {
            BlockState ds = world.getBlockState(d);
            if (current.pos().equals(pitFor.get(d)) && !ds.isAir() && !ds.isReplaceable()) return false; // Mulde noch nicht offen
        }
        spotTries++;
        if (!walkToSpot(world, player, st, current.pos(), Job.BUILD)) return false;
        info = "Stellt sich genau hin, um " + current.pos().toShortString() + " zu setzen";
        return true;
    }

    /**
     * Eine Mulde, deren Block steht (oder aufgegeben ist), wieder auffuellen - steht er noch darin, erst
     * heraus. true = laeuft.
     */
    private boolean pitNext(ClientWorld world, ClientPlayerEntity player) {
        if (pitFill.isEmpty() || semi()) return false;
        for (var it = pitFill.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<BlockPos, BlockState> e = it.next();
            BlockPos d = e.getKey();
            BlockPos t = pitFor.get(d);
            if (accessDig.containsKey(d)) continue;           // noch gar nicht ausgehoben
            if (t != null && index.isOpen(t)) continue;      // wird noch gebraucht
            BlockState ds = world.getBlockState(d);
            if (!ds.isAir() && !ds.isReplaceable()) { it.remove(); pitFor.remove(d); continue; } // schon wieder zu
            if (occupies(player, d)) {
                // Erst aus der Mulde heraus - auf ein freies Feld daneben.
                for (Direction dir : Direction.Type.HORIZONTAL) {
                    BlockPos out = d.up().offset(dir);
                    if (!coconut.builder.path.PathFinder.standable(world, out)) continue;
                    if (walkToSpot(world, player, new PlacementSolver.Stand(out, coconut.builder.path.PathFinder.standPos(world, out), false), d, Job.SCAFFOLD)) {
                        info = "Steigt aus der Mulde bei " + d.toShortString();
                        return false;
                    }
                }
                it.remove();
                pitFor.remove(d);
                continue;
            }
            Item item = e.getValue().getBlock().asItem();
            if (item == Items.AIR || !MaterialManager.has(player, item)) item = Items.DIRT;
            if (!MaterialManager.has(player, item)) item = helperItem(player);
            if (item == null) { it.remove(); pitFor.remove(d); continue; }
            setCurrent(new TargetBlock(d, net.minecraft.block.Block.getBlockFromItem(item).getDefaultState()));
            job = Job.SCAFFOLD;
            scaffoldTarget = d;
            info = "Füllt die Mulde bei " + d.toShortString() + " wieder auf";
            plan = null;
            retries = 0;
            spotTries = 0;
            return true;
        }
        return false;
    }

    /**
     * Darf dieser Block fuer einen Weg weg? Nur Natuerliches und Einfaches: nicht Teil der
     * Schematic, kein eigener Hilfsblock, keine Kiste/kein Ofen, nicht zu hart, nichts Rieselndes
     * darueber und keine Fluessigkeit daneben (sonst laeuft etwas aus).
     */
    private boolean breakableForRoute(ClientWorld world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        if (s.isAir() || s.isReplaceable() || !s.getFluidState().isEmpty()) return false;
        if (placed.stateAt(p) != null || helpers.containsKey(p) || scaffold.contains(p) || tower.blocks.contains(p)) return false;
        if (s.getBlock() instanceof net.minecraft.block.BlockWithEntity) return false;
        float h = s.getHardness(world, p);
        if (h < 0 || h > 3.0f) return false;
        if (world.getBlockState(p.up()).getBlock() instanceof net.minecraft.block.FallingBlock) return false;
        for (Direction d : Direction.values()) {
            if (!world.getFluidState(p.offset(d)).isEmpty()) return false;
        }
        return true;
    }

    /** Einen Block fuer den Weg wegraeumen. */
    private void digStep(ClientWorld world, ClientPlayerEntity player) {
        BlockPos pos = current.pos();
        BlockState cur = world.getBlockState(pos);
        if (cur.isAir() || cur.isReplaceable()) { clearCurrent(); nextPickAt = 0; return; }
        if (retries > MAX_RETRIES || cur.getHardness(world, pos) < 0) { digFailed(pos, "Block geht nicht ab"); clearCurrent(); return; }
        if (!inClickReach(player, pos)) {
            // Zugang: vom gefundenen Platz aus - genau von dort liegen die abzubauenden Bloecke auf dem Blick.
            BlockPos forT = accessDig.get(pos);
            PlacementSolver.Stand st = forT == null ? null : accessStand.get(forT);
            if (st != null && !pitFor.containsKey(pos) && spotTries < 1) {
                spotTries++;
                if (walkToSpot(world, player, st, pos, Job.DIG)) { info = "Geht zum Platz, von dem aus er Platz macht"; return; }
            }
            walkTo(world, player, pos, Job.DIG);
            return;
        }
        startBreak(pos);
    }

    // ------------------------------------------------------------------ Wasser

    /** Wo nicht geschoepft und nicht gegraben werden darf: der Bauplatz (plus 1 Rand). */
    private Predicate<BlockPos> waterForbidden() {
        int x0 = placed.minX() - 1, x1 = placed.maxX() + 1, y0 = placed.minY() - 1, y1 = placed.maxY() + 1;
        int z0 = placed.minZ() - 1, z1 = placed.maxZ() + 1;
        return p -> (p.getX() >= x0 && p.getX() <= x1 && p.getY() >= y0 && p.getY() <= y1 && p.getZ() >= z0 && p.getZ() <= z1)
            || helpers.containsKey(p);
    }

    /** Fehlt Wasser und sind leere Eimer da? Dann zur naechsten Quelle und auffuellen. */
    private boolean tryRefill(ClientWorld world, ClientPlayerEntity player) {
        if (semi() || ticks < refillCooldownUntil || !index.hasMaterialDeferred()) return false;
        if (coconut.builder.restock.WaterRefill.count(player, Items.BUCKET) == 0) return false;
        if (!missingForWaiting(player).containsKey(Items.WATER_BUCKET)) return false;
        if (!water.start(world, player, waterForbidden())) {
            refillCooldownUntil = ticks + 200;
            return false;
        }
        walker.stop();
        walkGoal = null;
        clearCurrent();
        info = water.info();
        return true;
    }

    /**
     * Gleich werden die letzten beiden Wassereimer verbraucht, es wird aber noch mehr Wasser
     * gebraucht und in der Naehe gibt es keins: vorher damit eine endlose Quelle bauen.
     */
    private boolean maybeBuildSpring(ClientWorld world, ClientPlayerEntity player) {
        if (springTried || semi() || tower.active()) return false;
        int full = coconut.builder.restock.WaterRefill.count(player, Items.WATER_BUCKET);
        if (full != 2) return false;
        int[] need = {0};
        index.forEachRemaining(p -> {
            BlockState w = index.stateAt(p);
            if (w != null && SpecialBlocks.recipeFor(w).post() == SpecialBlocks.Post.WATERLOG) need[0]++;
        });
        if (need[0] <= full) return false;
        if (water.hasSourceNearby(world, player, waterForbidden())) return false;
        springTried = true;
        if (!water.startSpring(world, player, waterForbidden())) return false;
        walker.stop();
        walkGoal = null;
        clearCurrent();
        info = water.info();
        return true;
    }

    /**
     * Wasser in einen Block (Laub, Stufe ...) giessen. Der Server zielt beim Eimer selbst - mit
     * seiner Sicht auf Blick und Augenhoehe. Deshalb: aufrecht, stillstehend, auf die Mitte der
     * Flaeche zielen und nur klicken, wenn der Strahl aus Steh- UND Duckhoehe den Block trifft.
     * Danach das Ergebnis abwarten, bevor erneut geklickt wird (sonst landet Wasser daneben).
     */
    private void waterlogStep(ClientWorld world, ClientPlayerEntity player, BlockPos pos, BlockHitResult vis) {
        if (pos.equals(waterClickPos) && ticks - waterClickAt < WATER_RESULT_WAIT) { info = "Wartet, ob das Wasser drin ist"; return; }
        if (!pose(player, false)) { info = "Richtet sich auf"; return; }
        Direction side = vis.getSide();
        Vec3d faceCenter = Vec3d.ofCenter(pos).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
        aimAt(player, waterAimTries < 10 ? faceCenter : vis.getPos());
        if (!PlacementEngine.preparePost(SpecialBlocks.Post.WATERLOG)) { info = "Nimmt einen Wassereimer in die Hand"; return; }
        if (!Aim.settled() || !clickReady() || movingForClick(player)) { info = "Zielt auf " + pos.toShortString(); return; }
        if (!bucketRayHits(world, player, pos)) {
            if (++waterAimTries > 20) {
                waterAimTries = 0;
                if (!moveToView(world, player, pos, Job.BUILD)) {
                    index.defer(pos, 60, ticks, TargetIndex.Reason.NO_PLAN);
                    clearCurrent();
                }
            }
            return;
        }
        waterAimTries = 0;
        waterBefore.clear();
        for (BlockPos q : BlockPos.iterate(pos.add(-2, -2, -2), pos.add(2, 2, 2))) {
            if (isWaterSource(world, q)) waterBefore.add(q.toImmutable());
        }
        info = "Füllt Wasser in den Block bei " + pos.toShortString();
        PlacementEngine.doPost(SpecialBlocks.Post.WATERLOG, vis);
        lastClickTick = ticks; worldVersion++;
        waterClickPos = pos;
        waterClickAt = ticks;
        sourceWatch = pos; // auch aus einem durchnaessten Block laeuft Wasser heraus
        sourceWatchAt = ticks;
        recheck.add(new Placed(pos, ticks + RECHECK_DELAY));
        retries++;
    }

    /** Eine Wasserquelle an {@code pos} mit einem leeren Eimer schoepfen (siehe buildStep). */
    private void scoopStep(ClientWorld world, ClientPlayerEntity player, BlockPos pos) {
        if (pos.equals(waterClickPos) && ticks - waterClickAt < WATER_RESULT_WAIT) { info = "Wartet, ob das Wasser weg ist"; return; }
        if (retries > MAX_RETRIES) { index.defer(pos, 100, ticks, TargetIndex.Reason.NO_PLAN); clearCurrent(); return; }
        if (!inClickReach(player, pos)) { walkTo(world, player, pos, Job.BUILD); return; }
        if (!pose(player, false)) { info = "Richtet sich auf"; return; }
        aimAt(player, Vec3d.ofCenter(pos));
        if (!PlacementEngine.prepareHeld(Items.BUCKET)) { info = "Nimmt einen leeren Eimer in die Hand"; return; }
        if (!Aim.settled() || !clickReady() || movingForClick(player)) { info = "Zielt auf das Wasser bei " + pos.toShortString(); return; }
        Vec3d eye = player.getEyePos();
        BlockHitResult h = world.raycast(new net.minecraft.world.RaycastContext(eye, eye.add(player.getRotationVec(1f).multiply(reach)),
            net.minecraft.world.RaycastContext.ShapeType.OUTLINE, net.minecraft.world.RaycastContext.FluidHandling.SOURCE_ONLY, player));
        if (h.getType() != net.minecraft.util.hit.HitResult.Type.BLOCK || !h.getBlockPos().equals(pos)) {
            if (!moveToView(world, player, pos, Job.BUILD)) { index.defer(pos, 60, ticks, TargetIndex.Reason.NO_PLAN); clearCurrent(); }
            return;
        }
        info = "Schöpft das Wasser bei " + pos.toShortString() + " ab – dort soll es trocken sein";
        PlacementEngine.doPost(SpecialBlocks.Post.WATERLOG, h); // Eimer benutzen (Item-Klick)
        lastClickTick = ticks; worldVersion++;
        waterClickPos = pos;
        waterClickAt = ticks;
        retries++;
    }

    /** Trifft ein Eimer-Klick mit dem jetzigen Blick (aus Steh- und aus Duckhoehe) genau diesen Block? */
    private static boolean bucketRayHits(ClientWorld world, ClientPlayerEntity player, BlockPos target) {
        Vec3d dir = player.getRotationVec(1f);
        double range = player.getBlockInteractionRange();
        for (double eyeH : new double[] {PlacementSolver.STAND_EYE, PlacementSolver.CROUCH_EYE}) {
            Vec3d eye = new Vec3d(player.getX(), player.getY() + eyeH, player.getZ());
            BlockHitResult h = world.raycast(new net.minecraft.world.RaycastContext(eye, eye.add(dir.multiply(range)),
                net.minecraft.world.RaycastContext.ShapeType.OUTLINE, net.minecraft.world.RaycastContext.FluidHandling.NONE, player));
            if (h.getType() != net.minecraft.util.hit.HitResult.Type.BLOCK || !h.getBlockPos().equals(target)) return false;
        }
        return true;
    }

    private static boolean isWaterSource(ClientWorld world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        return s.isOf(net.minecraft.block.Blocks.WATER) && s.getFluidState().isStill();
    }

    /**
     * Kurz nach einem Eimer-Klick: ist neben dem Ziel eine neue Wasserquelle entstanden (Klick
     * ging daneben)? Dann sofort mit dem leeren Eimer wieder aufnehmen - auslaufendes Wasser
     * spuelt sonst Pflanzen weg. true = Aufnehmen laeuft.
     */
    private boolean checkSpill(ClientWorld world, ClientPlayerEntity player) {
        if (sourceWatch != null && checkSourceSpill(world, player)) return true;
        if (waterClickPos == null || ticks - waterClickAt < 4) return false;
        BlockPos c = waterClickPos;
        if (ticks - waterClickAt > 60) { waterClickPos = null; return false; }
        for (BlockPos q : BlockPos.iterate(c.add(-2, -2, -2), c.add(2, 2, 2))) {
            if (!isWaterSource(world, q) || waterBefore.contains(q)) continue;
            BlockState want = placed.stateAt(q);
            if (want != null && want.isOf(net.minecraft.block.Blocks.WATER)) continue; // gehoert zur Schematic
            BlockPos spill = q.toImmutable();
            waterClickPos = null;
            coconut.builder.BuilderCore.LOG.info("[Builder] Wasser daneben gegangen bei {} - nimmt es wieder auf", spill.toShortString());
            if (water.startScoop(world, player, spill)) {
                walker.stop();
                walkGoal = null;
                clearCurrent();
                info = water.info();
                return true;
            }
            return false;
        }
        return false;
    }

    /**
     * Kurz nach dem Setzen einer Quelle: laeuft ihr Wasser irgendwohin, wo laut Schematic keins hin
     * soll (ein Rand fehlt doch, die Schematic endet mitten im Becken ...)? Dann die Quelle sofort
     * wieder aufnehmen - wie ein Spieler, bevor es Redstone, Schienen oder Fackeln wegspuelt - und
     * erst viel spaeter noch einmal versuchen; laeuft sie dann wieder aus, bleibt sie weg.
     */
    private boolean checkSourceSpill(ClientWorld world, ClientPlayerEntity player) {
        long age = ticks - sourceWatchAt;
        if (age > SPILL_WATCH) { sourceWatch = null; return false; }
        if (age < 6 || age % 3 != 0) return false;
        BlockPos src = sourceWatch;
        net.minecraft.fluid.FluidState here = world.getFluidState(src);
        if (!here.isStill() || !here.isIn(net.minecraft.registry.tag.FluidTags.WATER)) return false; // noch nicht da bzw. schon wieder weg
        BlockPos spill = findSpill(world, src);
        if (spill == null) return false;
        sourceWatch = null;
        int n = index.markSpill(src, ticks);
        coconut.builder.BuilderCore.LOG.info("[Builder] Wasser von {} laeuft bei {} aus - nimmt die Quelle wieder auf{}",
            src.toShortString(), spill.toShortString(), n >= 2 ? " und laesst sie weg" : "");
        if (water.startScoop(world, player, src)) {
            walker.stop();
            walkGoal = null;
            clearCurrent();
            info = water.info();
            return true;
        }
        return false;
    }

    /** Fliessendes Wasser, das von {@code src} aus erreichbar ist und laut Schematic nicht dorthin gehoert. */
    private BlockPos findSpill(ClientWorld world, BlockPos src) {
        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        queue.add(src);
        seen.add(src);
        while (!queue.isEmpty() && seen.size() < 600) {
            BlockPos c = queue.poll();
            for (Direction d : Direction.values()) {
                if (d == Direction.UP) continue; // Wasser laeuft nicht nach oben
                BlockPos n = c.offset(d);
                if (Math.abs(n.getX() - src.getX()) > 9 || Math.abs(n.getZ() - src.getZ()) > 9 || src.getY() - n.getY() > 16) continue;
                if (!seen.add(n)) continue;
                net.minecraft.fluid.FluidState fs = world.getFluidState(n);
                if (!fs.isIn(net.minecraft.registry.tag.FluidTags.WATER)) continue;
                queue.add(n);
                if (fs.isStill() || index.fluidAt(n, net.minecraft.fluid.Fluids.WATER)) continue;
                BlockState nw = index.stateAt(n);
                if (nw != null && SpecialBlocks.needsWater(nw) && index.isOpen(n)) continue; // dort kommt die Koralle hinein
                return n.toImmutable();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ Hilfsbruecke

    /**
     * Nichts hat eine Auflage: kuerzeste Bruecke aus Hilfsbloecken vom Boden beim Spieler zu
     * einem offenen Block suchen, fuer den Material da ist, und ihren ersten Block angehen.
     */
    private boolean tryScaffold(ClientWorld world, ClientPlayerEntity player) {
        if (semi() || tower.active() || ticks - scaffoldTriedAt < SCAFFOLD_RETRY) return false;
        scaffoldTriedAt = ticks;
        if (scaffold.size() >= MAX_SCAFFOLD) return false;
        Item item = helperItem(player);
        if (item == null) return false;
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        Predicate<BlockPos> isSchematic = pos -> placed.stateAt(pos) != null;
        Predicate<BlockPos> wanted = pos -> index.isOpen(pos) && !BuildPlanner.hasSolidNeighbor(world, pos)
            && inv.canBuild(SpecialBlocks.recipeFor(index.stateAt(pos)));
        // Erst um den Spieler herum, dann um die naechsten schwebenden Bloecke herum suchen.
        Scaffold.Plan p = Scaffold.find(world, player, isSchematic, wanted, scaffold, scaffoldBad);
        for (BlockPos t : index.supportDeferredNear(player.getBlockPos(), 4)) {
            if (p != null) break;
            if (!wanted.test(t)) continue;
            p = Scaffold.find(world, player, t, isSchematic, wanted, scaffold, scaffoldBad);
        }
        if (p == null) return false;
        setCurrent(new TargetBlock(p.first(), net.minecraft.block.Block.getBlockFromItem(item).getDefaultState()));
        job = Job.SCAFFOLD;
        scaffoldTarget = p.target();
        plan = null;
        retries = 0;
        if (clear != null) clear.protect(p.first());
        info = "Baut eine Hilfsbrücke zu " + p.target().toShortString() + " (noch " + p.length() + " Blöcke)";
        if (scaffold.isEmpty()) {
            coconut.builder.BuilderCore.LOG.info("[Builder] Bau haengt in der Luft - Hilfsbruecke zu {} ({} Bloecke, beginnt bei {})",
                p.target().toShortString(), p.length(), p.first().toShortString());
        }
        return true;
    }

    private long floatTowerTriedAt = -SCAFFOLD_RETRY;

    /**
     * Schwebender Bau ohne jede Auflage, den keine Bruecke vom Boden erreicht (hoeher als 2 ueber den
     * Fuessen): wie ein Spieler neben dem niedrigsten, naechsten Block hochbauen und ihn an die Saeule
     * setzen - danach haben seine Nachbarn Auflage, der Rest geht von oben bzw. auf dem Gebauten.
     */
    private boolean tryTowerForFloating(ClientWorld world, ClientPlayerEntity player) {
        if (semi() || tower.active() || ticks - floatTowerTriedAt < SCAFFOLD_RETRY) return false;
        floatTowerTriedAt = ticks;
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        List<BlockPos> floating = new ArrayList<>(index.supportDeferredNear(player.getBlockPos(), 64));
        floating.removeIf(t -> t.getY() <= player.getBlockY() + 2 || BuildPlanner.hasSolidNeighbor(world, t));
        if (floating.isEmpty()) return false;
        int lowest = floating.stream().mapToInt(BlockPos::getY).min().getAsInt();
        floating.removeIf(t -> t.getY() > lowest);
        int tries = 0;
        for (BlockPos t : floating) {
            BlockState want = index.stateAt(t);
            if (want == null || !inv.canBuild(SpecialBlocks.recipeFor(want))) continue;
            if (++tries > FLOAT_TOWER_TRIES) break;
            if (tryStartTower(world, player, new TargetBlock(t, want))) {
                coconut.builder.BuilderCore.LOG.info("[Builder] Schwebender Bau - Saeule zu {}", t.toShortString());
                return true;
            }
        }
        return false;
    }

    /** So viele der naechsten schwebenden Bloecke werden auf eine Saeule hin geprueft. */
    private static final int FLOAT_TOWER_TRIES = 6;

    /** Einen Brueckenblock setzen. */
    private void scaffoldStep(ClientWorld world, ClientPlayerEntity player) {
        BlockPos pos = current.pos();
        BlockState cur = world.getBlockState(pos);
        if (!cur.isAir() && !cur.isReplaceable()) {
            // Erst kurz warten, ob der Server den Block wirklich stehen laesst - sonst tritt er
            // womoeglich auf einen "Geisterblock" und faellt.
            if (retries > 0) {
                Long seen = scaffoldSeen.putIfAbsent(pos, ticks);
                if (seen == null || ticks - seen < SCAFFOLD_SETTLE) { info = "Wartet, ob der Block bei " + pos.toShortString() + " stehen bleibt"; return; }
                scaffoldSeen.remove(pos);
            }
            // Steht. Nur selbst gesetzte Bloecke spaeter wieder abbauen - beim Abbau gehoeren Fuellbloecke
            // im Bereich (Mitte, Boden ueber einer Luecke) einfach zum Aushub.
            BlockPos railFor = railHelperFor.remove(pos);
            BlockPos supportFor = railSupportFor.remove(pos);
            if (railFor != null) {
                helpers.put(pos, railFor); // Hilfsschiene: weg, sobald die Schiene daneben richtig liegt
                railHelpStanding.add(pos);
                index.release(railFor);
                followUp = railFor;
            } else if (supportFor != null) {
                helpers.put(pos, supportFor); // Stuetze der Hilfsschiene: geht mit ihr weg
                railHelpStanding.add(pos);
            } else if (pitFill.remove(pos) != null) {
                pitFor.remove(pos); // Mulde wieder zu: bleibt so (Boden wie vorher)
            } else if (fillForMining.remove(pos)) {
                if (clear != null) { clear.unprotect(pos); clear.track(pos); }
                fillPlaced.add(pos);
            } else if (sealForMining.remove(pos)) {
                if (clear != null) clear.unprotect(pos); // Wand gegen Lava/Wasser: bleibt stehen
            } else if (retries > 0 && cur.isOf(current.state().getBlock())) {
                scaffold.add(pos);
                helpers.put(pos, scaffoldTarget);
            } else if (clear != null) {
                clear.unprotect(pos);
            }
            index.supportAppeared(pos);
            lastProgress = ticks;
            scaffoldTriedAt = -SCAFFOLD_RETRY; // gleich weiter
            nextPickAt = 0;
            clearCurrent();
            return;
        }
        // Eine Schiene hat keine Kollision - sie geht auch in die Zelle, in der er steht (Hilfsschiene neben dem Gleis).
        boolean solidCell = !RailSim.isRail(current.state());
        // Ragt er nur mit dem Koerper in die Zelle (steht am Rand des Nachbarfelds)? Erst in die Mitte seines Feldes.
        if (retries <= MAX_RETRIES && solidCell && occupies(player, pos) && !player.getBlockPos().equals(pos) && spotTries < 1) {
            spotTries++;
            BlockPos own = player.getBlockPos();
            if (coconut.builder.path.PathFinder.standable(world, own)
                && walkToSpot(world, player, new PlacementSolver.Stand(own, coconut.builder.path.PathFinder.standPos(world, own), false), pos, Job.SCAFFOLD)) {
                info = "Tritt zur Seite, um den Wegblock bei " + pos.toShortString() + " zu setzen";
                return;
            }
        }
        if (retries > MAX_RETRIES || solidCell && occupies(player, pos)) {
            coconut.builder.BuilderCore.LOG.info("[Builder] Wegblock {}: {}", pos.toShortString(), retries > MAX_RETRIES ? "zu viele Versuche" : "steht darin");
            scaffoldFailed(pos); clearCurrent(); return;
        }
        // Oben nicht laufen: der Loeser entscheidet (sonst geduckt an die Kante des eigenen Feldes, sonst gescheitert)
        if (!inClickReach(player, pos) && !tower.active()) {
            walkTo(world, player, pos, Job.SCAFFOLD);
            return;
        }
        if (plan == null) {
            Optional<PlacePlan> solved = PlacementSolver.solve(world, player, current);
            if (solved.isEmpty()) {
                if (fineAdjust(player, pos)) return;
                if (moveToPlace(world, player)) return;
                coconut.builder.BuilderCore.LOG.info("[Builder] Wegblock {}: kein Klick von {} aus, kein Standplatz (Versuche {})",
                    pos.toShortString(), player.getEntityPos(), spotTries);
                scaffoldFailed(pos);
                clearCurrent();
                return;
            }
            plan = solved.get();
            poseWait = 0;
        }
        clickPlan(world, player, pos);
    }

    /** Diese Brueckenzelle geht nicht - die naechste Suche nimmt eine andere. */
    private void scaffoldFailed(BlockPos pos) {
        railHelperFor.remove(pos);
        railSupportFor.remove(pos);
        if (railHelpCells.contains(pos)) railHelpFails.merge(pos, 1, Integer::sum);
        if (!route.isEmpty() && route.peek().pos().equals(pos)) abandonRoute("Wegblock geht nicht");
        if (fillForMining.remove(pos) && clear != null) clear.noFill(pos); // dann die Bloecke einzeln
        sealForMining.remove(pos);
        scaffoldBad.add(pos);
        if (clear != null && !scaffold.contains(pos)) clear.unprotect(pos);
    }

    /** Warte-Zustaende gelegentlich ins Log schreiben - sonst sieht man dort nicht, woran es haengt. */
    private void logIdle(ClientPlayerEntity player) {
        if (ticks - idleLoggedAt < IDLE_LOG_EVERY) return;
        idleLoggedAt = ticks;
        coconut.builder.BuilderCore.LOG.info("[Builder] {} ({} von {} fertig, steht bei {})",
            info, index.confirmed(), index.total(), player.getBlockPos().toShortString());
    }

    // ------------------------------------------------------------------ Hochbauen

    /**
     * Liegt der Block so hoch, dass kein Standplatz am Boden taugt? (Suche nur alle
     * {@value #TOWER_RETRY} Ticks je Position - die Standplatz-Suche ist nicht billig.)
     */
    private boolean tooHighToWalk(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        if (t.pos().getY() <= player.getBlockY() + 2) return false;
        Long last = towerTried.get(t.pos());
        if (last != null && ticks - last < TOWER_RETRY) return false;
        return PlacementSolver.findPlaceSpot(world, player, t, reach) == null;
    }

    /** So alt (Ticks) darf ein Hoehenplan werden, bevor er fuer einen nicht zugeordneten Block neu gerechnet wird. */
    private static final int HEIGHT_REPLAN = 200;

    /**
     * Hoehenplan fuer den Block {@code t} (neu rechnen, wenn keiner da ist, das Band wechselte, {@code t} ausserhalb
     * des Fensters liegt oder der Plan fuer einen nicht zugeordneten Block zu alt ist). Nur am Boden gerechnet.
     */
    private HeightPlan heightPlanFor(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        if (!HeightPlan.ACTIVE || sections == null || placed == null || tower.active() || mining) return null;
        HeightPlan hp = heightPlan;
        boolean fresh = hp != null && hp.band == sections.band(t.pos().getY()) && hp.inWindow(t.pos());
        if (fresh && hp.owner(t.pos()) == null && ticks - hp.createdAt > HEIGHT_REPLAN) fresh = false;
        if (fresh) return hp;
        Item item = helperItem(player);
        int have = item == null ? 0 : MaterialManager.available(player).getOrDefault(item, 0);
        if (have <= 0) return null;
        hp = HeightPlan.compute(world, index, placed, sections, t.pos(), plannerFlood(world, player), reach,
            Math.min(Tower.MAX_HEIGHT, have), badTowerBases::contains,
            p -> towerFails.getOrDefault(p, 0) >= MAX_TOWER_FAILS || planMiss.getOrDefault(p, 0) >= MAX_PLAN_MISS,
            p -> pillarCellBlocked(world, p), ticks);
        heightPlan = hp;
        coconut.builder.BuilderCore.LOG.info("[Builder] {}", hp.summary());
        return hp;
    }

    /** Die geplante Saeule fuer {@code t} bauen (hinlaufen und hoch). false = keine geplant oder geht gerade nicht. */
    private boolean tryPlannedAccess(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        // Ging der Block von einer Saeule aus schon einmal nicht: nicht noch eine (wie bei der Einzelsuche)
        if (towerFails.getOrDefault(t.pos(), 0) >= MAX_TOWER_FAILS) return false;
        HeightPlan hp = heightPlanFor(world, player, t);
        if (hp == null) return false;
        HeightPlan.Stand s = hp.owner(t.pos());
        if (s == null) return false;
        // Die Abdeckung ist nur geschaetzt - fuer den angefragten Block genau pruefen (Loeser von der geplanten Spitze:
        // Mitte oder geduckt an einer Kante, wie bei der Einzelsuche). Geht er so nicht, gehoert er nicht zu dieser Saeule.
        if (!plannedTopWorks(world, player, s, t)) {
            hp.drop(t.pos());
            return false;
        }
        Item item = helperItem(player);
        int have = item == null ? 0 : MaterialManager.available(player).getOrDefault(item, 0);
        Tower.Plan tp = new Tower.Plan(s.base(), s.height());
        if (have < s.height() || badTowerBases.contains(s.base()) || fluidInColumn(world, tp) || otherPlayerAt(world, player, s.base())
            || Tower.columnBlocked(world, s.base(), s.feetY(), t.pos(), p -> pillarCellBlocked(world, p)) != 0) {
            hp.release(s);
            return false;
        }
        walker.setPrecise(true);
        walker.startTo(world, player, s.base());
        if (walker.isFailed()) {
            walker.stop();
            coconut.builder.BuilderCore.LOG.info("[Builder] Geplante Saeule S{} bei {}: kein Weg dorthin", s.id(), s.base().toShortString());
            badTowerBases.add(s.base());
            hp.release(s);
            return false;
        }
        clearCurrent();
        walkGoal = null;
        tower.start(tp, item, t.pos());
        tower.baseGrounded = groundState(world, tp.base()) == 1;
        towerStand = s;
        towerStandPlaced = 0;
        standTries.clear();
        info = "Baut sich " + s.height() + " Blöcke hoch (geplante Säule " + s.id() + " für " + s.blocks().size() + " Blöcke)";
        coconut.builder.BuilderCore.LOG.info("[Builder] Geplante Saeule S{} bei {}, {} hoch, fuer {} Bloecke (angefragt von {})",
            s.id(), s.base().toShortString(), s.height(), s.blocks().size(), t.pos().toShortString());
        return true;
    }

    /** Laesst sich {@code t} von der Spitze der geplanten Saeule aus setzen (Mitte aufrecht oder geduckt an der Kante)? */
    private boolean plannedTopWorks(ClientWorld world, ClientPlayerEntity player, HeightPlan.Stand s, TargetBlock t) {
        Vec3d feet = new Vec3d(s.base().getX() + 0.5, s.feetY(), s.base().getZ() + 0.5);
        BlockPos colTop = new BlockPos(s.base().getX(), s.feetY() - 1, s.base().getZ());
        if (PlacementSolver.solveAt(world, player, t, colTop, feet, true, reach)
            .map(p -> Tower.clearOfColumn(p, feet, s.base(), s.feetY())).orElse(false)) return true;
        for (Direction d : Direction.Type.HORIZONTAL) {
            Vec3d edge = feet.add(d.getOffsetX() * PlacementSolver.EDGE_OFFSET, 0, d.getOffsetZ() * PlacementSolver.EDGE_OFFSET);
            if (PlacementSolver.solveAt(world, player, t, colTop, edge, false, reach)
                .map(p -> Tower.clearOfColumn(p, edge, s.base(), s.feetY())).orElse(false)) return true;
        }
        return false;
    }

    /**
     * Oben auf einer geplanten Saeule: der naechste ihrer Bloecke, der sich von hier aus jetzt setzen laesst (unten
     * zuerst). Zurueckgestellte ("gerade kein Weg") gehoeren dazu - fuer genau die steht er ja hier oben.
     */
    private TargetBlock plannedFromHere(ClientWorld world, ClientPlayerEntity player) {
        if (towerStand == null) return null;
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        int checks = 0;
        for (BlockPos p : towerStand.blocks()) {
            if (!index.isOpen(p) || index.waitsForMaterial(p)) continue;
            if (standTries.getOrDefault(p, 0) >= STAND_TRIES) continue; // ging von hier schon mehrmals nicht
            BlockState want = index.stateAt(p);
            if (want == null) continue;
            BlockState cur = world.getBlockState(p);
            if (!cur.isAir() && !cur.isReplaceable()) continue;
            if (!inv.canBuild(SpecialBlocks.recipeFor(want))) continue;
            if (!inClickReach(player, p)) continue;
            if (++checks > TOP_CHECKS) break;
            TargetBlock tb = new TargetBlock(p, want);
            // Von der Mitte aus - oder geduckt von der Kante des Saeulenkopfes (erster Block seitlich an die Saeule)
            if (PlacementSolver.solve(world, player, tb).isEmpty() && PlacementSolver.findEdgeHere(world, player, tb, reach) == null) continue;
            // Zurueckgestellt? Wieder aufnehmen und wie der Planer pruefen (Abhaengigkeiten, Wasser ...).
            index.release(p);
            if (!BuildPlanner.stillWanted(world, index, inv, ticks, p)) continue;
            standTries.merge(p, 1, Integer::sum);
            return tb;
        }
        return null;
    }

    /** Fuer welchen Index die Gleis-Reihenfolge berechnet ist (bei neuem Index neu). */
    private TargetIndex railPlanIndex;

    /** Eine Schiene liegt: Schienen, die auf sie (bzw. ihr Gleis) gewartet haben, gleich wieder aufnehmen. */
    private void wakeRailDependents(BlockPos r) {
        index.wakeRail(r);
    }

    /** Eben gesetzte Bauplan-Schiene: rohe Setz-Form (nach Blickrichtung), solange der Server die echte noch nicht schickte. */
    private BlockPos railSettlePos;
    private net.minecraft.block.enums.RailShape railSettleRaw;
    private long railSettleUntil;
    /** Weicht die nachgerechnete Form von der rohen ab (dann bis RAIL_SETTLE auf die Server-Form warten)? */
    private boolean railSettleWait;
    /** So lange hoechstens wird nach dem Klick auf die Server-Form einer Schiene gewartet. */
    private static final int RAIL_SETTLE = 20;
    /** So lange nach dem eigenen Klick wird eine Schiene nie als falscher Block abgebaut (wie die Nachkontrolle). */
    private static final int RAIL_KEEP = 40;

    /** Stellen, an denen railHelperNext eine Hilfsschiene oder Stuetze setzen wollte, und wie oft das scheiterte. */
    private final java.util.Set<BlockPos> railHelpCells = new java.util.HashSet<>();
    /** Stehende Hilfsschienen und ihre Stuetzen (in helpers) - halten die letzte Chance nicht auf. */
    private final java.util.Set<BlockPos> railHelpStanding = new java.util.HashSet<>();
    /** Oben von 3 Feldern aus nicht gegangen: oben nicht mehr versuchen (eine Saeule dafuer darf es noch). */
    private final java.util.Set<BlockPos> railHelpTopFailed = new java.util.HashSet<>();
    private final Map<BlockPos, Integer> railHelpFails = new HashMap<>();
    /** So oft darf eine Hilfsschiene/Stuetze an derselben Stelle scheitern, dann bietet der Planer sie nicht mehr an. */
    private static final int RAIL_HELP_TRIES = 2;
    /** Gesetzte bzw. geplante Stuetzen -> die Schiene, fuer die die Hilfsschiene darauf da ist. */
    private final Map<BlockPos, BlockPos> railSupportFor = new HashMap<>();
    /** Von welchen Fussfeldern oben eine Hilfsschiene/Stuetze in Reichweite schon nicht ging (3 verschiedene = gescheitert). */
    private final Map<BlockPos, java.util.Set<BlockPos>> railHelpTriedFrom = new HashMap<>();

    /**
     * Nach dem Klick auf eine Bauplan-Schiene: kommt laut Nachrechnung eine andere Form heraus als die rohe Setz-Form,
     * zeigt der Client bis zum Server-Update die falsche - dann kurz darauf warten (siehe buildStep).
     */
    private void noteRailClick(ClientWorld world, BlockPos pos, PlacePlan plan) {
        railSettlePos = null;
        BlockState want = index.stateAt(pos);
        if (want == null || !RailSim.isRail(want)) return;
        net.minecraft.block.enums.RailShape raw = Direction.fromHorizontalDegrees(plan.yaw()).getAxis() == Direction.Axis.X
            ? net.minecraft.block.enums.RailShape.EAST_WEST : net.minecraft.block.enums.RailShape.NORTH_SOUTH;
        BlockState expect = RailSim.place(world, pos, RailSim.withShape(want.getBlock().getDefaultState(), raw), null).get(pos);
        railSettlePos = pos;
        railSettleRaw = raw;
        railSettleUntil = ticks + RAIL_KEEP;
        railSettleWait = expect != null && RailSim.shape(expect) != raw;
    }

    /** So oft wird ein Block der geplanten Saeule von oben angegangen, dann bleibt er fuer die Einzelsuche. */
    private static final int STAND_TRIES = 2;
    private final Map<BlockPos, Integer> standTries = new HashMap<>();
    /** Wie oft ein Block einer geplanten Saeule zugeordnet war und von dort doch nicht ging - ab 2 nicht mehr planen. */
    private final Map<BlockPos, Integer> planMiss = new HashMap<>();
    private static final int MAX_PLAN_MISS = 2;

    /** Die geplante Saeule ist fertig benutzt (Abstieg) - Bilanz loggen, Reste wieder freigeben. */
    private void standFinished(boolean failed) {
        HeightPlan.Stand s = towerStand;
        towerStand = null;
        if (s == null) return;
        int open = 0;
        for (BlockPos p : s.blocks()) {
            if (!index.isOpen(p)) continue;
            open++;
            planMiss.merge(p, 1, Integer::sum); // geplant, aber von dort nicht gesetzt
        }
        coconut.builder.BuilderCore.LOG.info("[Builder] Geplante Saeule S{} {}: {} von {} Bloecken gesetzt, {} offen",
            s.id(), failed ? "abgebrochen" : "erledigt", towerStandPlaced, s.blocks().size(), open);
        // Von hier ging gar nichts (abgebrochen, bevor etwas gesetzt war): diese Stelle nicht noch einmal planen
        if (failed && towerStandPlaced == 0) badTowerBases.add(s.base());
        if (heightPlan != null) {
            heightPlan.release(s);
            if (open > 0) heightPlan = null; // Reste neu verteilen (die Welt sieht jetzt anders aus)
        }
    }

    /**
     * Darf eine Saeulenzelle hier NICHT hin? Ausserhalb des Bauplans immer erlaubt; in einer Bauplan-Zelle nur, wenn
     * sie noch leer und offen ist und kurz belegt werden darf (Nutzerentscheidung 2026-10-02: lieber ein kurzes Loch,
     * das er danach selbst schliesst, als "kein Platz" in dichten Maschinen). Siehe {@link #pillarCellOk}.
     */
    private boolean pillarCellBlocked(ClientWorld world, BlockPos p) {
        return placed.stateAt(p) != null && !pillarCellOk(world, p);
    }

    /**
     * Leere Bauplan-Zelle, die eine Saeule kurz belegen darf: kein Wasser in oder neben ihr (liefe beim Abbau aus),
     * kein Redstone daneben (Observer & Co. wuerden ausloesen), nichts daneben, das sich an ihr festhalten koennte
     * (Fackel, Knopf, Leiter ... - nur volle Bloecke), und spaeter wieder zu fuellen (vom Boden aus erreichbar oder
     * ein voller Nachbar zum Anklicken).
     */
    private boolean pillarCellOk(ClientWorld world, BlockPos c) {
        if (index == null || !index.isOpen(c)) return false;
        BlockState want = placed.stateAt(c);
        if (want == null || BuildPlanner.isFluid(want) || !want.getFluidState().isEmpty()) return false;
        // Nur Zellen fuer volle, schlichte Bloecke - Schilder, Fackeln, Stufen & Co. haengen an ihrer Umgebung und
        // kommen nachgebaut leicht falsch heraus (Test C: Standschild wurde zum Wandschild).
        if (!want.isFullCube(world, c) || want.hasBlockEntity() || redstoneSensitive(want)) return false;
        boolean refill = homeY != Integer.MIN_VALUE && c.getY() <= homeY + 4;
        boolean openSide = false;
        for (Direction d : Direction.Type.HORIZONTAL) if (placed.stateAt(c.offset(d)) == null) { openSide = true; break; }
        if (!openSide) return false;
        for (Direction d : Direction.values()) {
            BlockPos n = c.offset(d);
            if (!world.getFluidState(n).isEmpty() || redstoneSensitive(world.getBlockState(n))) return false;
            BlockState nw = placed.stateAt(n);
            if (nw == null) continue;
            if (BuildPlanner.isFluid(nw) || !nw.getFluidState().isEmpty() || redstoneSensitive(nw)) return false;
            boolean full = nw.isFullCube(world, n);
            if (d != Direction.DOWN && !full) return false;
            if (d.getAxis().isHorizontal() && full) refill = true;
        }
        return refill;
    }

    /** Bloecke, die auf Nachbar-Aenderungen reagieren (Puls, Ausfahren) - neben ihnen keine Saeule. */
    private static boolean redstoneSensitive(BlockState s) {
        if (s.isAir()) return false;
        net.minecraft.block.Block b = s.getBlock();
        return b instanceof net.minecraft.block.ObserverBlock || b instanceof net.minecraft.block.PistonBlock
            || b instanceof net.minecraft.block.PistonHeadBlock || b instanceof net.minecraft.block.RedstoneWireBlock
            || b instanceof net.minecraft.block.AbstractRedstoneGateBlock || b instanceof net.minecraft.block.RedstoneTorchBlock
            || b instanceof net.minecraft.block.DispenserBlock || b instanceof net.minecraft.block.TntBlock
            || b instanceof net.minecraft.block.NoteBlock || b instanceof net.minecraft.block.CrafterBlock
            || b instanceof net.minecraft.block.AbstractRailBlock || b instanceof net.minecraft.block.FallingBlock;
    }

    /**
     * Ein stehengebliebener Hilfsblock hoch oben, an den kein Weg fuehrt (z.B. Rest einer Weg-Treppe in die Luft):
     * daneben eine Saeule bauen, von deren Spitze aus er zu sehen ist - oben baut der normale Ablauf ihn ab
     * (faellige Hilfsbloecke in Reichweite kommen zuerst), dann geht es wieder herunter. Niedrigste, naechste zuerst.
     */
    private boolean tryTowerForHelper(ClientWorld world, ClientPlayerEntity player, BlockPos h) {
        if (semi() || tower.active() || placed == null) return false;
        Long last = towerTried.get(h);
        if (last != null && ticks - last < TOWER_RETRY) return false;
        if (towerFails.getOrDefault(h, 0) >= MAX_TOWER_FAILS) return false;
        towerTried.put(h, ticks);
        Item item = helperItem(player);
        int have = item == null ? 0 : MaterialManager.available(player).getOrDefault(item, 0);
        if (have <= 0) return false;
        coconut.builder.path.PathFinder.Flood fl = flood(world, player);
        Tower.Plan best = null;
        double bestCost = Double.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dh : new int[] {-1, 0, -2, 1}) {
                    int feetY = h.getY() + dh;
                    BlockPos base = Tower.groundBelow(world, h.getX() + dx, feetY - 1, h.getZ() + dz);
                    if (base == null) continue;
                    int height = feetY - base.getY();
                    if (height < 1 || height > Math.min(Tower.MAX_HEIGHT, have)) continue;
                    if (!fl.reached(base) || badTowerBases.contains(base)) continue;
                    Tower.Plan tp = new Tower.Plan(base, height);
                    if (Tower.columnBlocked(world, base, feetY, h, p -> pillarCellBlocked(world, p)) != 0 || fluidInColumn(world, tp)) continue;
                    Vec3d eye = new Vec3d(base.getX() + 0.5, feetY + PlacementSolver.STAND_EYE, base.getZ() + 0.5);
                    if (Sight.visibleHit(world, player, eye, h, reach).isEmpty()) continue;
                    double cost = 30.0 * height + 5 * Math.min(fl.cost(base), 200);
                    if (cost < bestCost) { bestCost = cost; best = tp; }
                    break; // je Spalte die erste passende Hoehe
                }
            }
        }
        if (best == null) return false;
        walker.setPrecise(true);
        walker.startTo(world, player, best.base());
        if (walker.isFailed()) { walker.stop(); badTowerBases.add(best.base()); return false; }
        clearCurrent();
        walkGoal = null;
        tower.start(best, item, h);
        tower.baseGrounded = groundState(world, best.base()) == 1;
        info = "Baut sich " + best.height() + " Blöcke hoch, um den Hilfsblock bei " + h.toShortString() + " abzubauen";
        coconut.builder.BuilderCore.LOG.info("[Builder] Saeule fuer den Hilfsblock {} bei {}, {} hoch", h.toShortString(),
            best.base().toShortString(), best.height());
        return true;
    }

    /** Wasser/Lava irgendwo in den Saeulenzellen oder im Kopfraum oben (dort schwimmt er statt zu springen)? */
    private static boolean fluidInColumn(ClientWorld world, Tower.Plan p) {
        for (int y = 0; y <= p.height() + 1; y++) {
            if (!world.getFluidState(p.base().up(y)).isEmpty()) return true;
        }
        return false;
    }

    /** Saeule fuer {@code t} suchen und hinlaufen. false = keine passende Saeule (oder keine Bloecke). */
    private boolean tryStartTower(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        return tryStartTower(world, player, t, false);
    }

    /**
     * Wie {@link #tryStartTower(ClientWorld, ClientPlayerEntity, TargetBlock)}; {@code direct}: gleich eine Saeule (keine geplante
     * Saeule, kein Platz auf dem Gebauten, keine Treppe) - fuer Hilfsschiene/Stuetze in der Luft, wo es das alles nicht gibt
     * (Bambus-Modul, lauf11: mehrfach "Kein Weg" und abgebrochene Wege, bis die Stillstands-Erkennung zuschlug).
     */
    private boolean tryStartTower(ClientWorld world, ClientPlayerEntity player, TargetBlock t, boolean direct) {
        if (semi() || tower.active()) return false;
        // Gehoert der Block zu einer vorab geplanten Saeule: genau die bauen (sie deckt mehrere hohe Bloecke ab).
        if (!direct && tryPlannedAccess(world, player, t)) return true;
        // Erst schauen, ob er von einem erreichbaren Platz (z.B. oben auf dem schon Gebauten) herankommt.
        Long lastSpot = spotWalkTried.get(t.pos());
        if (!direct && (lastSpot == null || ticks - lastSpot >= TOWER_RETRY)) {
            spotWalkTried.put(t.pos(), ticks);
            PlacementSolver.Stand spot = walkToReachableSpot(world, player, t);
            if (spot != null) {
                clearCurrent();
                walkGoal = t.pos();
                info = "Stellt sich auf das schon Gebaute, um an " + t.pos().toShortString() + " zu kommen";
                return true;
            }
        }
        Long last = towerTried.get(t.pos());
        if (last != null && ticks - last < TOWER_RETRY) return false;
        if (towerFails.getOrDefault(t.pos(), 0) >= MAX_TOWER_FAILS) return false; // zweimal umsonst hochgebaut
        towerTried.put(t.pos(), ticks);
        // Mit ein, zwei Stufen aufs schon Gebaute - von dort geht es oben zu Fuss weiter - statt
        // einer Saeule, die fuer jede Stelle neu hoch und wieder herunter muss.
        if (!direct && tryRoute(world, player, t.pos(), true, STEP_ROUTE_MAX)) {
            info = "Steigt über Stufen auf das schon Gebaute, um an " + t.pos().toShortString() + " zu kommen";
            return true;
        }
        Item item = helperItem(player);
        if (item == null) { coconut.builder.BuilderCore.LOG.info("[Builder] Keine Saeule fuer {}: keine Hilfsbloecke", t.pos().toShortString()); return false; }
        int have = MaterialManager.available(player).getOrDefault(item, 0);
        if (have <= 0) return false;
        // Zurueckgestelltes ("von hier aus nicht") zaehlt fuer die Wahl der Saeule mit - sonst steht sie
        // so, dass genau diese Bloecke danach eine zweite Saeule brauchen.
        index.releaseElsewhere();
        Predicate<BlockPos> helperRule = openCellHelperOk(world, t) ? this::helperBlockedOpen : this::helperBlocked;
        List<Tower.Plan> plans = new ArrayList<>(Tower.find(world, player, t, p -> pillarCellBlocked(world, p), helperRule, have, reach, item));
        // Im Wasser klappt das Hochspringen nicht (man schwimmt) - dort keine Saeule.
        int foundPlans = plans.size();
        plans.removeIf(p -> badTowerBases.contains(p.base()) || fluidInColumn(world, p));
        // Zu Fuss erreichbare Saeulenplaetze zuerst (dann niedrigste, dann kuerzester echter Weg) - ein
        // Platz auf einem Vorsprung, zu dem kein Weg fuehrt, endet sonst in "kein Weg zur Saeule".
        coconut.builder.path.PathFinder.Flood fl = flood(world, player);
        // Aufsatz auf dem Gebauten (Fuss auf Zielhoehe): nur, wenn er dort zu Fuss hinkommt und von dort auch wieder
        // herunter - oder ohnehin schon so hoch steht.
        int standY = player.getBlockPos().getY();
        plans.removeIf(p -> p.base().getY() >= t.pos().getY()
            && (!fl.reached(p.base()) || (standY < p.base().getY() && groundState(world, p.base()) == 0)));
        plans.sort(java.util.Comparator.comparingInt((Tower.Plan p) -> fl.reached(p.base()) ? 0 : 1)
            .thenComparingInt(Tower.Plan::height)
            .thenComparingDouble(p -> Math.min(fl.cost(p.base()), 1e6) + p.base().getSquaredDistance(player.getBlockPos()) * 1e-3));
        if (plans.size() > 1) {
            // Unter den niedrigsten/naechsten die Saeule, von der aus am meisten geht (bei Gleichstand wie bisher).
            MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
            int n = Math.min(TOWER_SCORE_PLANS, plans.size());
            Map<Tower.Plan, Integer> score = new HashMap<>();
            // Grenzt die Spitze an begehbares Gebautes, kann er oben weitergehen statt spaeter eine
            // zweite Saeule zu bauen - das zaehlt wie mehrere zusaetzlich erreichbare Bloecke.
            for (int i = 0; i < n; i++) {
                Tower.Plan tp = plans.get(i);
                score.put(tp, towerCoverage(world, player, tp, inv) + (topConnects(world, tp) ? TOP_CONNECT_BONUS : 0));
            }
            List<Tower.Plan> head = new ArrayList<>(plans.subList(0, n));
            head.sort((a, b) -> Integer.compare(score.get(b), score.get(a))); // stabil: sonst alte Reihenfolge
            for (int i = 0; i < n; i++) plans.set(i, head.get(i));
        }
        if (plans.isEmpty()) {
            coconut.builder.BuilderCore.LOG.info("[Builder] Keine Saeule fuer {}: kein Platz (Hilfsbloecke {} {}; Stellen: {})",
                t.pos().toShortString(), have, item.getName().getString(),
                Tower.rejectSummary() + (foundPlans > 0 ? ", gesperrt/nass " + foundPlans : ""));
        }
        List<String> noWay = new ArrayList<>();
        for (int i = 0; i < Math.min(4, plans.size()); i++) {
            Tower.Plan p = plans.get(i);
            walker.setPrecise(true);
            walker.startTo(world, player, p.base());
            if (walker.isFailed()) {
                noWay.add(p.base().toShortString());
                walker.stop();
                continue;
            }
            clearCurrent();
            walkGoal = null;
            tower.start(p, item, t.pos());
            tower.baseGrounded = groundState(world, p.base()) == 1;
            info = "Baut sich " + p.height() + " Blöcke hoch, um an " + t.pos().toShortString() + " zu kommen";
            return true;
        }
        if (!noWay.isEmpty()) {
            coconut.builder.BuilderCore.LOG.info("[Builder] Saeule fuer {}: kein Weg zu {} von {} Stellen ({})", t.pos().toShortString(),
                noWay.size(), plans.size(), String.join(" ", noWay));
        }
        return false;
    }

    /**
     * Oben auf der Saeule: laesst sich fuer irgendeinen offenen Block darueber die Saeule
     * verlaengern (unterste zuerst)? Schlaegt es fuer alle fehl, merkt sich die Saeule das fuer
     * diese Hoehe - dann lohnt auch kein Rueckweg vom Steg dafuer.
     */
    private boolean extendForAny(ClientWorld world, ClientPlayerEntity player) {
        if (tower.item == null || !tower.onColumn(player.getBlockPos()) || tower.noExtendTop == tower.topY) return false;
        for (BlockPos p : openAbove(world, player, TOWER_EXTEND_CHECKS)) {
            BlockState want = index.stateAt(p);
            if (want != null && extendTower(world, player, new TargetBlock(p, want))) return true;
        }
        tower.noExtendTop = tower.topY;
        return false;
    }

    private static final int TOWER_EXTEND_CHECKS = 8;

    /** Vom Steg zurueck auf die Saeule, wenn darueber noch Offenes wartet und Verlaengern noch nicht gescheitert ist. */
    private boolean backToColumnForMore(ClientWorld world, ClientPlayerEntity player) {
        if (tower.item == null || tower.onColumn(player.getBlockPos()) || tower.moves >= MAX_TOP_MOVES) return false;
        if (tower.noExtendTop == tower.topY || openAbove(world, player, 1).isEmpty()) return false;
        walker.startTo(world, player, tower.columnTop().up());
        if (walker.isFailed()) { walker.stop(); return false; }
        tower.moves++;
        walkGoal = null;
        info = "Geht zur Säule zurück, um höher zu bauen";
        return true;
    }

    /**
     * Offene, baubare Bloecke ueber dem, was von hier oben noch geht (ab Fusshoehe + 1), in der
     * Naehe der Saeule - deren Block darunter schon steht. Unterste zuerst, dann die naechsten.
     */
    private List<BlockPos> openAbove(ClientWorld world, ClientPlayerEntity player, int max) {
        BlockPos feet = player.getBlockPos();
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        List<BlockPos> out = index.openNear(feet, STEP_RADIUS);
        // Von der verlaengerten Saeule aus muss er waagerecht herankommen (sonst verdraengen ferne Bloecke die
        // passenden aus den wenigen Pruefungen von extendForAny).
        double cx = tower.base == null ? feet.getX() + 0.5 : tower.base.getX() + 0.5;
        double cz = tower.base == null ? feet.getZ() + 0.5 : tower.base.getZ() + 0.5;
        double h2 = (reach + 1) * (reach + 1);
        out.removeIf(p -> {
            BlockState want = index.stateAt(p);
            if (want == null || p.getY() < feet.getY() + 1 || index.isOpen(p.down()) || topHeld(p)) return true;
            double dx = p.getX() + 0.5 - cx, dz = p.getZ() + 0.5 - cz;
            if (dx * dx + dz * dz > h2) return true;
            BlockState cur = world.getBlockState(p);
            return (!cur.isAir() && !cur.isReplaceable()) || !inv.canBuild(SpecialBlocks.recipeFor(want));
        });
        out.sort(java.util.Comparator.<BlockPos>comparingInt(BlockPos::getY).thenComparingDouble(p -> p.getSquaredDistance(feet)));
        List<BlockPos> keep = new ArrayList<>();
        for (BlockPos p : out) {
            if (keep.size() >= max) break;
            if (topWanted(world, inv, p)) keep.add(p);
        }
        return keep;
    }

    private static final int TOP_CONNECT_BONUS = 3;
    private static final int MAX_RETRACT_TRIES = 3;
    /** Statt einer Saeule: Weg mit hoechstens so vielen Bau-Schritten (Stufen) aufs Gebaute. */
    private static final int STEP_ROUTE_MAX = 3;

    /** Kann man von der Spitze dieser Saeule aus seitlich auf etwas schon Gebautes treten? */
    private static boolean topConnects(ClientWorld world, Tower.Plan p) {
        BlockPos top = p.base().up(p.height());
        for (Direction d : Direction.Type.HORIZONTAL) {
            if (coconut.builder.path.PathFinder.standable(world, top.offset(d))) return true;
        }
        return false;
    }

    /** Oben auf der Saeule: fuer {@code t} noch ein paar Bloecke hoeher? */
    private boolean extendTower(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        if (tower.item == null || !tower.onColumn(player.getBlockPos())) return false; // vom Steg aus nicht
        int have = MaterialManager.available(player).getOrDefault(tower.item, 0);
        for (int extra = 1; extra <= 4 && extra <= have; extra++) {
            int top = tower.topY + extra;
            if (top - tower.base.getY() > Tower.MAX_HEIGHT) break;
            BlockPos from = new BlockPos(tower.base.getX(), tower.topY, tower.base.getZ());
            if (!Tower.columnFree(world, from, top, t.pos(), p -> pillarCellBlocked(world, p))) break;
            Vec3d feet = new Vec3d(tower.base.getX() + 0.5, top, tower.base.getZ() + 0.5);
            if (!PlacementSolver.solveAt(world, player, t, null, feet, true, reach)
                .map(p -> Tower.clearOfColumn(p, feet, tower.base, top)).orElse(false)) continue;
            tower.topY = top;
            tower.phase = Tower.Phase.CLIMB;
            tower.failedJumps = 0;
            tower.climbTicks = 0;
            info = "Baut sich noch " + extra + " höher für " + t.pos().toShortString();
            return true;
        }
        return false;
    }

    private void startDescend() {
        standFinished(false);
        if (tower.target != null && index.isOpen(tower.target)) {
            towerFails.merge(tower.target, 1, Integer::sum);
            // Die Stelle sperren nur, wenn von dort gar nichts ging - sonst taugt sie fuer andere Bloecke noch.
            if (tower.base != null && tower.placedHere == 0) badTowerBases.add(tower.base);
        } else if (tower.target != null && index.stateAt(tower.target) == null && railHelpCells.contains(tower.target)
            && !helpers.containsKey(tower.target)) {
            // Saeule fuer eine Hilfsschiene/Stuetze, die doch nicht gesetzt wurde: zaehlt als Fehlschlag der Stelle
            railHelpFails.merge(tower.target, 1, Integer::sum);
            towerFails.merge(tower.target, 1, Integer::sum);
            if (tower.base != null && tower.placedHere == 0) badTowerBases.add(tower.base);
        }
        clearCurrent();
        // Steht er nicht auf der Saeule (Steg oder schon Gebautes), erst zurueck - abgebaut wird von oben.
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        boolean onColumn = p != null && tower.base != null && tower.onColumn(p.getBlockPos());
        tower.phase = tower.walkway.isEmpty() && onColumn ? Tower.Phase.DESCEND : Tower.Phase.RETRACT;
        tower.breakStarted = false;
        tower.breakTicks = 0;
        info = tower.phase == Tower.Phase.DESCEND ? "Baut sich wieder herunter" : "Geht zur Säule zurück";
    }

    private void towerTick(ClientWorld world, ClientPlayerEntity player) {
        switch (tower.phase) {
            case WALK -> {
                if (walker.isFailed()) {
                    walker.stop();
                    if (tower.base != null) badTowerBases.add(tower.base);
                    abortTower("kein Weg zur Säule");
                    return;
                }
                if (walker.isActive()) { walker.step(player); return; }
                tower.phase = Tower.Phase.CLIMB;
            }
            case CLIMB -> climbStep(world, player);
            case DESCEND -> descendStep(world, player);
            case RETRACT -> retractStep(world, player);
            default -> {}
        }
    }

    /** Springen und im Sprung einen Block unter sich setzen - bis die Fuesse oben sind. */
    private void climbStep(ClientWorld world, ClientPlayerEntity player) {
        net.minecraft.client.option.GameOptions o = MinecraftClient.getInstance().options;
        if (++tower.climbTicks > 100 + CLIMB_TICKS_PER_BLOCK * tower.height()) {
            o.jumpKey.setPressed(false);
            abortTower("Hochbauen dauert zu lange");
            return;
        }
        int feetY = (int) Math.floor(player.getY() + 1e-3);
        if (player.isOnGround() && feetY >= tower.topY) {
            o.jumpKey.setPressed(false);
            tower.phase = Tower.Phase.TOP;
            tower.airborne = false;
            // Was vorher "von hier aus nicht" ging, von hier oben nochmal pruefen.
            index.releaseElsewhere();
            nextPickAt = 0;
            info = "Steht oben – baut von hier";
            // Zuerst der Block, fuer den die Saeule steht: er kann waehrend des Kletterns zurueckgestellt
            // worden sein, und setzt er erst die naeheren, verdecken die ihm oft die Sicht darauf.
            if (tower.target != null && index.isOpen(tower.target)) {
                index.release(tower.target);
                TargetBlock t = new TargetBlock(tower.target, index.stateAt(tower.target));
                if (t.state() != null && doableHere(world, player, t)) {
                    tower.targetTried = true;
                    setCurrent(t);
                    job = Job.BUILD;
                    plan = null;
                    retries = 0;
                }
            }
            return;
        }
        // Steht die Saeule auf einem Block mit Funktion (Spender, Kiste, Trichter ...), oeffnete der Klick auf
        // seine Oberseite ihn nur - dann geduckt springen und setzen (geduckt springt man genauso hoch).
        BlockPos clicked = new BlockPos(tower.base.getX(), (int) Math.floor(player.getY() + 1e-3) - 1, tower.base.getZ());
        boolean onReacting = PlacementSolver.reactsToClick(world, clicked, world.getBlockState(clicked));
        if (!PlacementEngine.prepareHeld(tower.item)) {
            o.jumpKey.setPressed(false);
            if (MaterialManager.available(player).getOrDefault(tower.item, 0) == 0) { abortTower("keine Blöcke mehr zum Hochbauen"); return; }
            info = "Nimmt " + tower.item.getName().getString() + " in die Hand";
            return;
        }
        pose(player, onReacting);
        Aim.set(player.getYaw(), 90f); // senkrecht nach unten
        if (!Aim.settled()) { o.jumpKey.setPressed(false); info = "Schaut nach unten"; return; }
        if (player.isOnGround()) {
            if (tower.airborne) { // gelandet
                tower.airborne = false;
                if (!tower.placedThisJump && ++tower.failedJumps > TOWER_MAX_FAILED_JUMPS) {
                    o.jumpKey.setPressed(false);
                    if (tower.blocks.isEmpty()) badTowerBases.add(tower.base);
                    abortTower("Säule klappt hier nicht");
                    return;
                }
            }
            if (moving(player)) { o.jumpKey.setPressed(false); return; }
            tower.jumpFromY = feetY;
            tower.placedThisJump = false;
            tower.airborne = true;
            o.jumpKey.setPressed(true); // springt im naechsten Tick
            info = "Baut sich hoch (" + (feetY - tower.base.getY()) + "/" + tower.height() + ")";
            return;
        }
        o.jumpKey.setPressed(false);
        BlockPos cell = new BlockPos(tower.base.getX(), tower.jumpFromY, tower.base.getZ());
        // Erst setzen, wenn die Fuesse ueber der Zelle sind - sonst stuende er im neuen Block.
        if (tower.placedThisJump || player.getY() < tower.jumpFromY + 1.02 || !clickReady()) return;
        if (!world.getBlockState(cell).isReplaceable()) return;
        net.minecraft.util.hit.HitResult h = player.raycast(reach, 1f, false);
        if (!(h instanceof BlockHitResult b) || h.getType() != net.minecraft.util.hit.HitResult.Type.BLOCK
            || !b.getBlockPos().equals(cell.down()) || b.getSide() != Direction.UP) return;
        PlacePlan p = new PlacePlan(cell.down(), Direction.UP, b.getPos(), player.getYaw(), 90f, tower.item, SpecialBlocks.Post.NONE, false);
        PlacementEngine.interactBase(p);
        lastClickTick = ticks; worldVersion++;
        tower.placedThisJump = true;
        tower.blocks.add(cell);
        if (helpers.remove(cell) != null) cleanupHelper(cell); // frueherer Eintrag an derselben Stelle
        if (clear != null) clear.protect(cell);
    }

    /** Den Saeulenblock unter sich abbauen, einen Block tiefer fallen, wiederholen. */
    private void descendStep(ClientWorld world, ClientPlayerEntity player) {
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        pose(player, false);
        // Abgebaute Saeulenbloecke austragen - auch den letzten, nach dem er gleich unten steht.
        tower.blocks.removeIf(b -> {
            BlockState s = world.getBlockState(b);
            boolean gone = s.isAir() || s.isReplaceable();
            if (gone && clear != null) clear.unprotect(b);
            if (gone && placed.stateAt(b) != null) index.reopen(b);
            return gone;
        });
        // Faellt er noch, bleibt die Angriffstaste auf dem naechsten Saeulenblock gedrueckt wie bei einem
        // Spieler: Minecraft zaehlt die Abbau-Pause (5 Ticks) nur bei gehaltener Taste herunter - so laeuft sie
        // im Fall ab statt erst nach der Landung (13 -> ~8 Ticks je Block).
        if (!player.isOnGround()) { holdOnNextColumnBlock(player); return; } // faellt noch
        BlockPos under = BlockPos.ofFloored(player.getX(), player.getY() - 0.5, player.getZ());
        if (!tower.blocks.contains(under)) { finishTower(); return; }
        BlockState st = world.getBlockState(under);
        if (st.isAir() || st.isReplaceable()) {
            tower.blocks.remove(under);
            if (clear != null) clear.unprotect(under);
            if (placed.stateAt(under) != null) index.reopen(under);
            tower.breakStarted = false;
            tower.breakTicks = 0;
            holdOnNextColumnBlock(player);
            return;
        }
        if (++tower.breakTicks > TOWER_BREAK_TIMEOUT) {
            PlacementEngine.releaseAttack();
            info = "Säulenblock bei " + under.toShortString() + " geht nicht ab";
            finishTower();
            return;
        }
        Aim.set(player.getYaw(), 90f);
        if (!tower.breakStarted && !PlacementEngine.prepareBestTool(st)) { PlacementEngine.releaseAttack(); return; }
        boolean aimed = Aim.settled();
        PlacementEngine.BreakMode mode = PlacementEngine.breakTick(under, Direction.UP, aimed);
        if (aimed) {
            tower.breakStarted = true;
            info = mode == PlacementEngine.BreakMode.BLOCKED
                ? "Zum Abbauen einmal ins Spielfenster klicken (Maus ist nicht im Spiel)"
                : "Baut sich wieder herunter (noch " + tower.blocks.size() + ")";
        }
    }

    /**
     * Im Fall beim Herunterbauen: die Angriffstaste auf dem Saeulenblock halten, auf dem er gleich landet (nur wenn
     * das Fadenkreuz genau ihn trifft, sonst losgelassen). Ist darunter kein Saeulenblock mehr, loslassen.
     */
    private void holdOnNextColumnBlock(ClientPlayerEntity player) {
        int x = (int) Math.floor(player.getX()), z = (int) Math.floor(player.getZ());
        BlockPos next = null;
        for (BlockPos b : tower.blocks) {
            if (b.getX() != x || b.getZ() != z || b.getY() + 1 > player.getY() + 1e-3) continue;
            if (next == null || b.getY() > next.getY()) next = b;
        }
        if (next == null) { PlacementEngine.releaseAttack(); return; }
        Aim.set(player.getYaw(), 90f);
        PlacementEngine.breakTick(next, Direction.UP, Aim.settled());
    }

    // ------------------------------------------------------------------ Oben auf dem Gebauten

    /** So weit (Laufkosten) geht er oben auf dem Gebauten hoechstens zu einem neuen Platz. */
    private static final double ROAM_MAX_COST = 14;
    private static final int ROAM_TARGETS = 8;
    /** Ziel des laufenden Weges oben und Ziele, fuer die der Weg oben schon einmal scheiterte. */
    private BlockPos roamTarget;
    private final Map<BlockPos, Integer> roamTries = new HashMap<>();
    /** So oft je Block oben zu einem neuen Platz (bzw. aufs Stegfeld) - danach nicht mehr. */
    private static final int MAX_ROAM_TRIES = 2;

    private boolean roamBlocked(BlockPos p) { return roamTries.getOrDefault(p, 0) >= MAX_ROAM_TRIES; }

    /**
     * Haelt der Planer diesen Block gerade bewusst zurueck (Ausloeser zuletzt, wartet auf Nachbarn oder Auflage,
     * Material fehlt)? Dann bringt oben Hinlaufen oder Verlaengern dafuer nichts (lauf15/16: 132 Gaenge oben ohne
     * einen Block, Fungus allein 694 Ticks; 34 von 92 Verlaengerungen fuer Bloecke, die danach nicht kamen).
     */
    private boolean topHeld(BlockPos p) {
        TargetIndex.Reason r = index.deferReason(p);
        return r == TargetIndex.Reason.LATER || r == TargetIndex.Reason.DEPENDS || r == TargetIndex.Reason.NO_SUPPORT
            || r == TargetIndex.Reason.NO_MATERIAL;
    }

    /**
     * Nimmt der Planer diesen Block oben jetzt an? Wie {@link #plannedFromHere}: "von hier nicht"/"kein Plan"
     * wieder aufnehmen und mit allen Planer-Regeln pruefen (auch Ausloeser, die noch nicht zurueckgestellt sind).
     */
    private boolean topWanted(ClientWorld world, MaterialManager.InvSnapshot inv, BlockPos p) {
        if (topHeld(p)) return false;
        index.release(p);
        return BuildPlanner.stillWanted(world, index, inv, ticks, p);
    }

    /**
     * Oben auf dem Bau: Stellen gewuenschter Hilfsschienen bzw. Stuetzen in der Naehe, die von oben gesetzt werden
     * muessen (neben einem Gleisfeld in der Luft geht das nur von einem Kantenplatz auf dem Gebauten aus) - zuerst,
     * denn auf sie warten die Schienen.
     */
    private List<TargetBlock> railHelpTargets(ClientPlayerEntity player, BlockPos feet) {
        List<TargetBlock> out = new ArrayList<>();
        ClientWorld world = (ClientWorld) player.getEntityWorld();
        int r = STEP_RADIUS + 3;
        for (TargetIndex.RailHelp h : index.railHelpList()) {
            if (h.state().isAir()) continue; // kurzer Abbau: nur vom Boden
            TargetBlock tb = railHelpStep(world, player, h);
            if (tb == null || roamBlocked(tb.pos()) || railHelpFails.getOrDefault(tb.pos(), 0) >= RAIL_HELP_TRIES
                || railHelpTopFailed.contains(tb.pos())) continue;
            BlockPos c = tb.pos();
            if (Math.abs(c.getX() - feet.getX()) > r || Math.abs(c.getZ() - feet.getZ()) > r
                || c.getY() < tower.topY - 4 || c.getY() > tower.topY + 3) continue;
            out.add(tb);
        }
        out.sort(java.util.Comparator.comparingDouble(tb -> tb.pos().getSquaredDistance(feet)));
        return out.size() > 4 ? out.subList(0, 4) : out;
    }

    /**
     * Oben (Saeule, Steg oder schon auf dem Bau): Gibt es einen zu Fuss erreichbaren Platz auf dem
     * schon Gebauten - etwa auf gleicher Hoehe, von dem aus ein offener Block hier oben geht? Dann
     * dorthin, statt herunter und daneben wieder hoch. Der Rueckweg zur Saeule muss moeglich sein
     * (dort geht es spaeter wieder herunter). true = er laeuft los.
     */
    private boolean roamOnBuild(ClientWorld world, ClientPlayerEntity player) {
        roamTarget = null;
        if (tower.base == null || tower.moves >= MAX_TOP_MOVES) return false;
        BlockPos feet = player.getBlockPos();
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        List<BlockPos> targets = index.openNear(feet, STEP_RADIUS + 3);
        targets.removeIf(p -> {
            if (roamBlocked(p)) return true;
            // Wartet auf einen Nachbarn (Gleis-Sperre, Dach ueber offener Schiene ...): dort hinlaufen bringt nichts
            // (Bambus-Modul, Lauf 9d: ~800 Ticks oben zu gesperrten Schienen gelaufen, ohne etwas zu setzen)
            if (index.waitsOnDepend(p) || topHeld(p)) return true;
            BlockState want = index.stateAt(p);
            if (want == null || p.getY() < tower.topY - 4 || p.getY() > tower.topY + 3) return true;
            if (index.isOpen(p.down()) && index.stateAt(p.down()) != null && p.getY() > tower.topY - 4) {
                BlockState below = world.getBlockState(p.down());
                if (below.isAir() || below.isReplaceable()) return true; // Spaltenregel: erst der darunter
            }
            BlockState cur = world.getBlockState(p);
            return (!cur.isAir() && !cur.isReplaceable()) || !inv.canBuild(SpecialBlocks.recipeFor(want));
        });
        targets.sort(java.util.Comparator.<BlockPos>comparingInt(BlockPos::getY).thenComparingDouble(p -> p.getSquaredDistance(feet)));
        List<TargetBlock> tbs = new ArrayList<>(railHelpTargets(player, feet));
        int wanted = 0;
        for (BlockPos t : targets) {
            if (wanted >= ROAM_TARGETS) break;
            if (!topWanted(world, inv, t)) continue;
            wanted++;
            tbs.add(new TargetBlock(t, index.stateAt(t)));
        }
        if (tbs.isEmpty()) return false;
        coconut.builder.path.PathFinder.Flood f = flood(world, player);
        BlockPos columnFeet = tower.columnTop().up();
        for (TargetBlock tb : tbs) {
            BlockPos t = tb.pos();
            // Unter den gueltigen Plaetzen auf dem Gebauten der, von dem aus am meisten geht (nicht der erstbeste)
            SpotPlanner.Choice ch = SpotPlanner.choose(world, f, t, reach, PlacementSolver.CROUCH_EYE, true,
                st -> st.feet().getY() >= tower.topY - 1 && !(st.feet().equals(feet) && !st.edge()) && !onRailHelp(st.feet())
                    && PlacementSolver.solveAt(world, player, tb, null, st.pos(), !st.edge(), reach).isPresent(),
                st -> 0, SPOT_CHECKS, false, Integer.MAX_VALUE, st -> doableFrom(world, player, st));
            if (ch == null || f.cost(ch.stand().feet()) > ROAM_MAX_COST) continue;
            // Oben bleiben: kein Weg, der unterwegs mehr als eine Stufe hinuntergeht - das waere von der Saeule
            // bzw. vom Bau herunterfallen (auch wenn der Wegplaner bis 3 Bloecke Fall erlaubt).
            if (ch.path().stream().anyMatch(n -> n.getY() < feet.getY() - 1)) continue;
            // Zurueck zur Saeule muss es gehen - sonst kaeme er oben nicht mehr weg.
            if (!ch.stand().feet().equals(columnFeet)
                && coconut.builder.path.PathFinder.findTo(world, ch.stand().feet(), columnFeet) == null) continue;
            walker.setAvoid(t);
            walker.setPrecise(true);
            walker.follow(player, ch.path(), ch.stand().edge() ? ch.stand().pos() : null);
            if (walker.isFailed()) { walker.stop(); continue; }
            tower.moves++;
            walkGoal = null;
            roamTarget = t;
            roamTries.merge(t, 1, Integer::sum); // begrenzt: geht es dort doch nicht, kein Kreisen
            planned(ch.stand(), t);
            info = "Geht oben auf dem schon Gebauten zu " + t.toShortString();
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ Laufsteg oben

    /**
     * Oben nichts mehr zu tun: gibt es in der Naehe noch offene Bloecke, die von einem Feld
     * neben ihm (gleiche Hoehe) aus gingen? Vorhandenes Stegfeld: hingehen. Sonst dort einen
     * Stegblock setzen (Job STEP) und danach darauf treten. true = etwas angefangen.
     */
    private boolean stepAlongTop(ClientWorld world, ClientPlayerEntity player) {
        if (tower.item == null || tower.moves >= MAX_TOP_MOVES) return false;
        BlockPos feet = player.getBlockPos();
        BlockPos under = feet.down();
        if (!under.equals(tower.columnTop()) && !tower.walkway.contains(under)) return false;
        MaterialManager.InvSnapshot inv = MaterialManager.snapshot(player);
        List<BlockPos> targets = index.openNear(feet, STEP_RADIUS);
        targets.removeIf(p -> {
            BlockState want = index.stateAt(p);
            if (want == null || p.getY() < tower.topY - 3 || p.getY() > tower.topY + 3 || topHeld(p)) return true;
            BlockState cur = world.getBlockState(p);
            return (!cur.isAir() && !cur.isReplaceable()) || !inv.canBuild(SpecialBlocks.recipeFor(want));
        });
        targets.sort(java.util.Comparator.comparingDouble(p -> p.getSquaredDistance(feet)));
        List<BlockPos> keep = new ArrayList<>();
        for (BlockPos p : targets) {
            if (keep.size() >= 10) break;
            if (topWanted(world, inv, p)) keep.add(p);
        }
        targets = keep;

        // 1) Ein schon vorhandenes Feld (Saeule oder Steg), von dem aus einer der Bloecke geht?
        List<BlockPos> cells = new ArrayList<>(tower.walkway);
        cells.add(tower.columnTop());
        for (BlockPos t : targets) {
            if (roamBlocked(t)) continue; // schon oft genug oben dafuer umgestiegen
            TargetBlock tb = new TargetBlock(t, index.stateAt(t));
            for (BlockPos c : cells) {
                if (c.equals(under)) continue;
                Vec3d f = new Vec3d(c.getX() + 0.5, c.getY() + 1, c.getZ() + 0.5);
                if (PlacementSolver.solveAt(world, player, tb, null, f, true, reach).isEmpty()) continue;
                walker.setPrecise(true);
                walker.startTo(world, player, c.up());
                if (walker.isFailed()) { walker.stop(); continue; }
                tower.moves++;
                roamTries.merge(t, 1, Integer::sum);
                planned(new PlacementSolver.Stand(c.up(), f, false), t);
                walkGoal = null;
                info = "Geht oben über den Steg zu " + t.toShortString();
                return true;
            }
        }
        // 2) Neuer Stegblock neben dem jetzigen Feld (gleiche Hoehe) - aber nicht ins Blaue: kam vom letzten
        // neuen Stegblock aus kein Schematic-Block dazu, hoechstens noch einer, dann zurueck.
        if (tower.walkway.size() >= MAX_WALKWAY || tower.stepsSincePlace >= MAX_USELESS_STEPS) return false;
        if (MaterialManager.available(player).getOrDefault(tower.item, 0) <= 0) return false;
        for (BlockPos t : targets) {
            TargetBlock tb = new TargetBlock(t, index.stateAt(t));
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos c = under.offset(d);
                if (stepBad.contains(c) || placed.stateAt(c) != null || placed.stateAt(c.up()) != null) continue;
                if (!freeCell(world, c) || !freeCell(world, c.up()) || !freeCell(world, c.up(2))) continue;
                Vec3d f = new Vec3d(c.getX() + 0.5, c.getY() + 1, c.getZ() + 0.5);
                if (PlacementSolver.solveAt(world, player, tb, c, f, true, reach).isEmpty()) continue;
                tower.moves++;
                tower.stepsSincePlace++;
                setCurrent(new TargetBlock(c, net.minecraft.block.Block.getBlockFromItem(tower.item).getDefaultState()));
                job = Job.STEP;
                plan = null;
                retries = 0;
                spotTries = 0;
                if (clear != null) clear.protect(c);
                info = "Baut oben einen Steg Richtung " + t.toShortString();
                return true;
            }
        }
        return false;
    }

    private static boolean freeCell(ClientWorld world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        return (s.isAir() || s.isReplaceable()) && s.getFluidState().isEmpty();
    }

    /** Einen Stegblock setzen (ggf. geduckt an der Kante) und danach darauf treten. */
    private void stepStep(ClientWorld world, ClientPlayerEntity player) {
        BlockPos c = current.pos();
        BlockState cur = world.getBlockState(c);
        if (!cur.isAir() && !cur.isReplaceable()) {
            if (retries > 0 && cur.isOf(current.state().getBlock())) {
                tower.walkway.add(c);
                walker.startTo(world, player, c.up());
                if (walker.isFailed()) walker.stop();
                walkGoal = null;
                info = "Tritt auf den Steg";
            } else {
                stepBad.add(c);
                if (clear != null) clear.unprotect(c);
            }
            nextPickAt = 0;
            clearCurrent();
            return;
        }
        if (retries > MAX_RETRIES || occupies(player, c)) { stepBad.add(c); if (clear != null) clear.unprotect(c); clearCurrent(); return; }
        if (plan == null) {
            Optional<PlacePlan> solved = PlacementSolver.solve(world, player, current);
            if (solved.isEmpty()) {
                // An die Kante des eigenen Feldes schieben (geduckt) und von dort die Seite anklicken.
                if (spotTries < MAX_SPOT_TRIES) {
                    PlacementSolver.Stand spot = PlacementSolver.findEdgeHere(world, player, current, reach);
                    if (spot != null) {
                        spotTries++;
                        if (walkToSpot(world, player, spot, c, Job.STEP)) { info = "Stellt sich geduckt an die Kante für den Steg"; return; }
                    }
                }
                stepBad.add(c);
                if (clear != null) clear.unprotect(c);
                clearCurrent();
                return;
            }
            plan = solved.get();
            poseWait = 0;
        }
        clickPlan(world, player, c);
    }

    /** Vom Steg zur Saeule zurueck, dabei den Steg von hinten her abbauen; dann absteigen. */
    private void retractStep(ClientWorld world, ClientPlayerEntity player) {
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        if (tower.walkway.isEmpty()) {
            PlacementEngine.releaseAttack();
            if (walker.isActive()) { walker.step(player); return; }
            if (!tower.onColumn(player.getBlockPos())) {
                // Hoechstens ein paar Anlaeufe zurueck zur Saeule - sonst bleibt die Saeule als
                // Hilfsbloecke stehen (werden spaeter von dort abgebaut, wo er herankommt).
                if (++tower.retractTries > MAX_RETRACT_TRIES) { walker.stop(); finishTower(); return; }
                walker.setPrecise(true);
                walker.startTo(world, player, tower.columnTop().up());
                if (walker.isFailed()) { walker.stop(); finishTower(); return; }
                return;
            }
            tower.phase = Tower.Phase.DESCEND;
            tower.breakStarted = false;
            tower.breakTicks = 0;
            info = "Baut sich wieder herunter";
            return;
        }
        BlockPos last = tower.walkway.get(tower.walkway.size() - 1);
        BlockState s = world.getBlockState(last);
        if (s.isAir() || s.isReplaceable()) {
            tower.walkway.remove(tower.walkway.size() - 1);
            if (clear != null) clear.unprotect(last);
            PlacementEngine.releaseAttack();
            tower.breakStarted = false;
            tower.breakTicks = 0;
            return;
        }
        if (walker.isActive()) { walker.step(player); return; }
        // Steht er weder auf der Saeule noch auf dem Steg (vom Gebauten aus): erst zurueck auf den Steg - der Steg
        // ist sein Weg zur Saeule.
        BlockPos under = LocalPather.startNode(world, player).down();
        if (!tower.onColumn(player.getBlockPos()) && !tower.walkway.contains(under) && tower.retractTries <= MAX_RETRACT_TRIES) {
            tower.retractTries++;
            walker.setPrecise(true);
            walker.startTo(world, player, last.up());
            if (walker.isFailed()) walker.stop();
            else { info = "Geht zum Steg zurück"; return; }
        }
        if (standsOn(player, last)) {
            BlockPos prev = tower.walkway.size() >= 2 ? tower.walkway.get(tower.walkway.size() - 2) : tower.columnTop();
            PlacementEngine.releaseAttack();
            walker.startTo(world, player, prev.up());
            if (walker.isFailed()) { walker.stop(); finishTower(); }
            return;
        }
        Optional<BlockHitResult> vis = Sight.visibleHit(world, player, player.getEyePos(), last, reach);
        if (vis.isEmpty() || ++tower.breakTicks > TOWER_BREAK_TIMEOUT) {
            // Geht nicht ab: wie einen Hilfsblock spaeter entfernen lassen.
            PlacementEngine.releaseAttack();
            helpers.put(last, last);
            tower.walkway.remove(tower.walkway.size() - 1);
            tower.breakStarted = false;
            tower.breakTicks = 0;
            return;
        }
        aimAt(player, vis.get().getPos());
        if (!tower.breakStarted && !PlacementEngine.prepareBestTool(s)) { PlacementEngine.releaseAttack(); return; }
        boolean aimed = Aim.settled();
        PlacementEngine.breakTick(last, vis.get().getSide(), aimed);
        if (aimed) {
            tower.breakStarted = true;
            info = "Baut den Steg ab (noch " + tower.walkway.size() + ")";
        }
    }

    /** Saeule fertig abgebaut (oder aufgegeben): normal weiterbauen. */
    private void finishTower() {
        PlacementEngine.releaseAttack();
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        // uebrig gebliebene Saeulenbloecke (z.B. ging einer nicht ab) wie Hilfsbloecke spaeter entfernen
        ClientWorld w = MinecraftClient.getInstance().world;
        for (BlockPos b : tower.blocks) {
            if (w != null && !ClearIndex.isClear(w.getBlockState(b))) helpers.put(b, b);
        }
        for (BlockPos b : tower.walkway) {
            if (w != null && !ClearIndex.isClear(w.getBlockState(b))) helpers.put(b, b);
        }
        if (towerStand != null) standFinished(true);
        tower.reset();
        roamTries.clear();
        roamTarget = null;
        index.releaseElsewhere();
        nextPickAt = 0;
    }

    private void abortTower(String why) {
        info = "Hochbauen abgebrochen: " + why;
        MinecraftClient.getInstance().options.jumpKey.setPressed(false);
        if (tower.blocks.isEmpty()) { standFinished(true); tower.reset(); index.releaseElsewhere(); return; }
        startDescend();
    }

    // ------------------------------------------------------------------ Hilfsbloecke

    /**
     * Darf bei {@code p} kein Hilfsblock hin? In Schematic-Zellen nicht - ausser dort soll eine
     * Wasserquelle hin, die noch fehlt: der Hilfsblock steht nur kurz (z.B. damit ein Trichter nach
     * Sueden zeigt, muss man die Zelle anklicken, in die spaeter das Wasser kommt) und ist weg,
     * bevor das Wasser gesetzt wird.
     */
    private boolean helperBlocked(BlockPos p) {
        BlockState w = placed.stateAt(p);
        return w != null && !(BuildPlanner.isFluid(w) && index.isOpen(p));
    }

    /**
     * Wie {@link #helperBlocked}, erlaubt aber auch eine noch leere Zelle des Bauplans (nur als letzte Moeglichkeit,
     * siehe {@link #openCellHelperOk}).
     */
    private boolean helperBlockedOpen(BlockPos p) {
        BlockState w = placed.stateAt(p);
        return w != null && (!index.isOpen(p) || RailSim.isRail(w));
    }

    /**
     * Darf fuer dieses Ziel ein Hilfsblock in einer leeren Bauplan-Zelle stehen? Nur, wenn das Ziel ohne ihn haelt
     * (keine Fackel, kein Knopf daran - die fielen beim Abbau mit herunter).
     */
    /** Nur zum Vergleich in Selbsttests: {@code AB_OPENCELL=0} schaltet Hilfsbloecke in leeren Bauplan-Zellen ab. */
    private static final boolean OPEN_CELL_HELPERS = !"0".equals(System.getenv("AB_OPENCELL"));

    private boolean openCellHelperOk(ClientWorld world, TargetBlock t) {
        if (!OPEN_CELL_HELPERS) return false;
        BlockState base = SpecialBlocks.baseState(t.state());
        return base.canPlaceAt(world, t.pos()) && !BuildPlanner.isFluid(t.state());
    }

    /** Hilfsblock fuer den aktuellen Zielblock einplanen. false = keiner moeglich. */
    private boolean planHelper(ClientWorld world, ClientPlayerEntity player) {
        Item item = helperItem(player);
        if (item == null) return false;
        net.minecraft.block.BlockState helperState = net.minecraft.block.Block.getBlockFromItem(item).getDefaultState();
        // Auch ein Hilfsblock darf ihm nicht den letzten Weg hinaus nehmen (er bleibt stehen, bis sein Ziel fertig ist).
        Optional<PlacementSolver.HelperPlan> hp = PlacementSolver.findHelper(
            world, player, current, p -> helperBlocked(p) || wouldTrap(world, player, p, helperState), item, reach);
        if (hp.isEmpty() && openCellHelperOk(world, current)) {
            // Notfalls kurz in eine Zelle des Bauplans, die noch leer ist (z.B. senkrechte Endstaebe ueber Wasser:
            // der unterste zeigt nur nach unten, wenn man die Unterseite der Zelle darueber anklickt). Der Hilfsblock
            // geht weg, sobald sein Ziel steht - dann kommt dort der richtige Block hin.
            hp = PlacementSolver.findHelper(world, player, current,
                p -> helperBlockedOpen(p) || wouldTrap(world, player, p, helperState), item, reach);
            hp.ifPresent(h -> coconut.builder.BuilderCore.LOG.info("[Builder] Hilfsblock fuer {} kurz in der Bauplan-Zelle {}",
                current.pos().toShortString(), h.pos().toShortString()));
        }
        if (hp.isEmpty()) return false;
        pendingHelper = new PendingHelper(hp.get().pos(), hp.get().place(), current.pos());
        pendingFrom = player.getEntityPos();
        pendingTicks = 0;
        if (clear != null) clear.protect(hp.get().pos());
        info = "Braucht einen Hilfsblock bei " + hp.get().pos().toShortString();
        return true;
    }

    /**
     * Ein Hilfsblock, dessen Zielblock fertig (oder aufgegeben) ist - oder null. Von den normalen
     * Hilfsbloecken kommt einer in Reichweite zuerst (kein Weg dafuer), die Bruecke in ihrer Reihenfolge.
     */
    private BlockPos helperToRemove(ClientWorld world, ClientPlayerEntity player) {
        BlockPos first = null;
        for (BlockPos h : dueHelpers(world)) {
            if (first == null) first = h;
            if (scaffold.contains(h)) break; // Bruecke: nur in ihrer Reihenfolge
            if (inClickReach(player, h)) return h;
        }
        return first;
    }

    /** Alle faelligen Hilfsbloecke in Abbau-Reihenfolge (pflegt dabei die Nachkontrolle). */
    private List<BlockPos> dueHelpers(ClientWorld world) {
        List<BlockPos> due = new ArrayList<>();
        // Erst normale Hilfsbloecke, dann die Hilfsbruecke - zuletzt gebaut zuerst weg, damit er
        // sich den Rueckweg (den Anfang der Bruecke) nicht selbst abbaut.
        List<Map.Entry<BlockPos, BlockPos>> order = new ArrayList<>();
        List<Map.Entry<BlockPos, BlockPos>> bridge = new ArrayList<>();
        for (Map.Entry<BlockPos, BlockPos> e : helpers.entrySet()) (scaffold.contains(e.getKey()) ? bridge : order).add(e);
        // Sobald alles gebaut ist, gleich den Anker bestimmen - sonst ginge der erste Abbau noch nach
        // der Bau-Reihenfolge und koennte ihm die Bruecke unter dem Rueckweg wegnehmen.
        if (index.isEmpty() && removalAnchor == null && !bridge.isEmpty()) {
            ClientPlayerEntity p = MinecraftClient.getInstance().player;
            if (p != null) removalAnchor = groundAnchor(world, p);
            // Wartezeiten aus der Bauphase ("schneidet ab") gelten nicht mehr - jetzt zaehlt nur noch die
            // Reihenfolge vom fernen Ende her, sonst kaeme ein naher Brueckenblock vor dem fernen dran.
            for (Map.Entry<BlockPos, BlockPos> e : bridge) helperReadyAt.remove(e.getKey());
        }
        if (index.isEmpty() && removalAnchor != null) {
            // Die Bruecke vom fernen Ende her abbauen: er geht darueber hin und baut sie beim
            // Zuruecklaufen hinter sich ab - so bleibt er immer auf der Seite, wo er fertig wurde.
            final BlockPos a = removalAnchor;
            bridge.sort((x, y) -> Double.compare(y.getKey().getSquaredDistance(a), x.getKey().getSquaredDistance(a)));
        } else {
            java.util.Collections.reverse(bridge);
        }
        order.addAll(bridge);
        for (var it = order.iterator(); it.hasNext(); ) {
            Map.Entry<BlockPos, BlockPos> e = it.next();
            BlockPos h = e.getKey();
            if (tower.blocks.contains(h)) continue; // gehoert zur Saeule, auf der er gerade steht
            // Stuetze: erst die Hilfsschiene darauf (sonst ist sie von oben verdeckt, und die Schiene faellt herunter)
            if (helpers.containsKey(h.up()) && RailSim.isRail(world.getBlockState(h.up()))) continue;
            BlockState hs = world.getBlockState(h);
            if (ClearIndex.isClear(hs) || hs.isReplaceable()) {
                // Sieht weg aus - aber erst nach der Nachkontrolle vergessen: nimmt der Server
                // den Abbau nicht an, taucht der Block wieder auf und wird erneut abgebaut.
                Long since = helperGoneAt.putIfAbsent(h, ticks);
                if (since != null && ticks - since >= HELPER_CONFIRM) {
                    helpers.remove(h);
                    cleanupHelper(h);
                }
                continue;
            }
            helperGoneAt.remove(h); // (wieder) da
            // Stand der Hilfsblock in einer Bauplan-Zelle und steht dort inzwischen der richtige Block (nach dem
            // Abbau gleich gesetzt, bevor die Nachkontrolle ihn vergass): kein Hilfsblock mehr - nie abbauen.
            if (cellBuiltRight(world, h)) {
                helpers.remove(h);
                cleanupHelper(h);
                continue;
            }
            BlockPos target = e.getValue();
            BlockState want = placed.stateAt(target);
            // Bruecke: wenn alles fertig ist - oder schon vorher, sobald rundherum nichts mehr zu bauen
            // ist (sonst steht sie am Ende hoch oben, und er kommt nicht mehr hinauf).
            boolean done = scaffold.contains(h) ? index.isEmpty() || (bridgeObsolete(h) && (target == null || bridgeObsolete(target)))
                : want == null || target.equals(h) || WorldScanner.matches(world.getBlockState(target), want) || !index.isOpen(target);
            if (!done) { helperReadyAt.remove(h); continue; }
            Long ready = helperReadyAt.putIfAbsent(h, ticks);
            if (ready == null || ticks - ready < HELPER_DELAY) continue; // Server Zeit geben
            if (helperAttempts.getOrDefault(h, 0) >= HELPER_MAX_ATTEMPTS) {
                helpers.remove(h);
                cleanupHelper(h);
                stuckHelpers.add(h);
                continue;
            }
            due.add(h);
        }
        return due;
    }

    /**
     * Wird dieser Brueckenblock noch gebraucht? Nein, wenn im Umkreis, den man von der Bruecke aus
     * erreicht, kein offener Schematic-Block mehr liegt (Material-Wartende zaehlen mit - fuer die
     * kommt er zurueck).
     */
    private boolean bridgeObsolete(BlockPos h) {
        return index.openNear(h, BRIDGE_KEEP_RADIUS).isEmpty() && noMaterialWaitNear(h);
    }

    private boolean noMaterialWaitNear(BlockPos h) {
        for (BlockPos p : index.materialDeferred()) {
            if (Math.abs(p.getX() - h.getX()) <= BRIDGE_KEEP_RADIUS && Math.abs(p.getY() - h.getY()) <= BRIDGE_KEEP_RADIUS
                && Math.abs(p.getZ() - h.getZ()) <= BRIDGE_KEEP_RADIUS) return false;
        }
        return true;
    }

    private static final int BRIDGE_KEEP_RADIUS = 5;
    /** Haette der Abbau ihn abgeschnitten: so lange spaeter nochmal. */
    private static final int HELPER_STRAND_WAIT = 200;

    /**
     * Nimmt der Abbau von {@code h} ihm den Weg zurueck (er stuende danach auf einem kleinen,
     * abgeschnittenen Stueck)? Gleiche Pruefung wie beim Einmauern, nur mit Luft statt Block.
     */
    private boolean removalStrands(ClientWorld world, ClientPlayerEntity player, BlockPos h, boolean duringBuild) {
        // Oben auf der eigenen Saeule: sie ist der Abstieg - der Hilfsblock daneben nimmt ihm nichts.
        if (tower.active() && tower.base != null && tower.baseGrounded && tower.onColumn(player.getBlockPos())
            && !tower.blocks.contains(h)) return false;
        BlockPos feet = LocalPather.startNode(world, player);
        // Kam er bisher auf echten Boden und danach nicht mehr (die Treppe/Bruecke war sein Abstieg): nicht abbauen -
        // auch nicht am Schluss (sonst steht er oben auf dem fertigen Bau fest).
        if (placed != null && groundState(world, feet) == 1
            && coconut.builder.path.PathFinder.reachesGround(withBlock(world, h, net.minecraft.block.Blocks.AIR.getDefaultState()), feet,
                placed.minX(), placed.minZ(), placed.maxX(), placed.maxZ(), this::naturalFloor, OUTSIDE_NODES) == 0) return true;
        int before = coconut.builder.path.PathFinder.regionSize(world, feet, TRAP_CAP);
        int after = coconut.builder.path.PathFinder.regionSize(withBlock(world, h, net.minecraft.block.Blocks.AIR.getDefaultState()), feet, TRAP_CAP);
        // Waehrend des Baus: nie vom Rest abschneiden. Am Schluss darf er ruhig auf einer Insel enden
        // (dort steht der Bau) - nur nicht auf einem winzigen Rest aus Brueckenbloecken.
        if (duringBuild) {
            if (after < TRAP_CAP && after < before - 3) return true;
            // Oben auf einem grossen Bau zaehlt die Zahl der Felder nicht - aber kaeme er danach noch herunter
            // (aus der Grundflaeche hinaus)? Sonst steht er oben fest (die Stufe war sein Rueckweg).
            if (placed != null) {
                int x0 = placed.minX(), z0 = placed.minZ(), x1 = placed.maxX(), z1 = placed.maxZ();
                return coconut.builder.path.PathFinder.reachesOutside(world, feet, x0, z0, x1, z1, OUTSIDE_NODES)
                    && !coconut.builder.path.PathFinder.reachesOutside(withBlock(world, h, net.minecraft.block.Blocks.AIR.getDefaultState()),
                        feet, x0, z0, x1, z1, OUTSIDE_NODES);
            }
            return false;
        }
        return after <= STRAND_TINY && after < before;
    }

    private static final int STRAND_TINY = 4;
    /** So klein (Standzellen) ist eine "Tasche", in der jeder weitere Block zaehlt (siehe {@link #wouldTrap}). */
    private static final int POCKET_MAX = 16;
    /** So oft wird der Abbau eines Hilfsblocks wegen "schneidet ab" verschoben, dann bleibt er stehen. */
    private static final int MAX_STRAND_REFUSALS = 5;
    private final Map<BlockPos, Integer> strandRefusals = new HashMap<>();

    /** "Fertig!" - plus was offen blieb (nicht erreichbare Bloecke, stehengebliebene Hilfsbloecke). */
    private String finishMessage(ClientWorld world) {
        List<BlockPos> missing = index.unfinished(world);
        List<String> parts = new ArrayList<>();
        if (!missing.isEmpty()) {
            parts.add(missing.size() + (missing.size() == 1 ? " Block kam er nicht ran: " : " Blöcke kam er nicht ran: ")
                + positions(missing, 4) + " – bitte selbst setzen");
        }
        if (!stuckHelpers.isEmpty()) {
            parts.add(stuckHelpers.size() + (stuckHelpers.size() == 1 ? " Hilfsblock konnte er nicht entfernen: " : " Hilfsblöcke konnte er nicht entfernen: ")
                + positions(stuckHelpers, 4) + " – bitte selbst abbauen");
        }
        List<BlockPos> rails = index.railMisshaped(world);
        if (!rails.isEmpty()) {
            parts.add(rails.size() + (rails.size() == 1 ? " Schiene liegt anders als geplant: " : " Schienen liegen anders als geplant: ")
                + positions(rails, 4));
        }
        String took = " (" + Eta.format(eta.elapsedMs()) + ")";
        return parts.isEmpty() ? "Fertig!" + took : "Fertig" + took + " – " + String.join("; ", parts);
    }

    /** Endmeldung in Chat und Log - im Log mit jedem offenen Block samt Grund. */
    private void reportFinish(ClientWorld world, ClientPlayerEntity player) {
        player.sendMessage(net.minecraft.text.Text.literal("§6[Auto Builder] §f" + info), false);
        var log = coconut.builder.BuilderCore.LOG;
        log.info("[Builder] {} ({} von {} Bloecken richtig)", info, index.confirmed(), index.total());
        for (BlockPos p : index.unfinished(world)) {
            BlockState want = index.stateAt(p);
            log.info("[Builder]   fehlt {}: {} - {}", p.toShortString(),
                want == null ? "?" : want.getBlock().getName().getString(), index.why(p));
        }
        for (BlockPos p : stuckHelpers) log.info("[Builder]   Hilfsblock steht noch: {}", p.toShortString());
        for (BlockPos p : index.railMisshaped(world)) {
            log.info("[Builder]   Schiene {}: ist {}, soll {}", p.toShortString(), RailSim.shape(world.getBlockState(p)),
                RailSim.shape(index.stateAt(p)));
        }
    }

    private static String positions(List<BlockPos> list, int max) {
        String s = list.stream().limit(max).map(BlockPos::toShortString).collect(java.util.stream.Collectors.joining(" | "));
        return list.size() > max ? s + " …" : s;
    }

    /** Wartet noch ein Hilfsblock auf Abbau oder Nachkontrolle? */
    private boolean helpersPending() {
        return !helpers.isEmpty();
    }

    /** Wie {@link #helpersPending()}, aber ohne die Hilfsbruecke (die bleibt bis zum Schluss). */
    private boolean regularHelpersPending() {
        // Hilfsschienen und ihre Stuetzen warten auf ihre Schiene - die darf bei Stillstand ihre letzte Chance bekommen
        for (BlockPos h : helpers.keySet()) if (!scaffold.contains(h) && !railHelpStanding.contains(h)) return true;
        return false;
    }

    /**
     * Gehoert {@code p} zum Bauplan und steht dort schon dessen Block (Art genuegt - eine Kiste ist erst "einzeln",
     * bis die zweite Haelfte steht, eine Schiene biegt sich erst mit den Nachbarn)? Dann ist es kein Hilfsblock mehr.
     * Bruecken-/Weg- und Saeulenbloecke nie.
     */
    private boolean cellBuiltRight(ClientWorld world, BlockPos p) {
        if (placed == null || scaffold.contains(p) || tower.blocks.contains(p)) return false;
        BlockState want = placed.stateAt(p);
        return want != null && world.getBlockState(p).isOf(want.getBlock());
    }

    private void cleanupHelper(BlockPos h) {
        scaffold.remove(h);
        helperGoneAt.remove(h);
        helperReadyAt.remove(h);
        helperAttempts.remove(h);
        if (clear != null) {
            clear.unprotect(h);
            // Abbau: ein eigener Weg-/Stufenblock im Bereich, der nicht abging, gehoert zum Aushub - sonst bliebe er stehen
            if (mining && !ClearIndex.isClear(MinecraftClient.getInstance().world.getBlockState(h))) clear.track(h);
        }
    }

    /**
     * Kam nicht an den Hilfsblock heran (kein Weg, verdeckt, steht darauf): nicht gleich stehen lassen -
     * spaeter nochmal, oft von einer anderen Stelle aus. Erst nach mehreren Anlaeufen aufgeben.
     */
    private void helperWalkFailed(BlockPos pos) {
        if (pos == null) return;
        int n = helperAttempts.merge(pos, 2, Integer::sum);
        if (n >= HELPER_MAX_ATTEMPTS) { forgetHelper(pos); return; }
        helperReadyAt.put(pos, ticks + HELPER_STRAND_WAIT / 2);
    }

    private void forgetHelper(BlockPos pos) {
        worldVersion++; // Boden-/Wegpruefungen neu (der Block zaehlt jetzt anders)
        if (helpers.remove(pos) != null && !ClearIndex.isClear(MinecraftClient.getInstance().world.getBlockState(pos))) {
            stuckHelpers.add(pos); // kommt nicht hin - am Ende melden
        }
        cleanupHelper(pos);
    }

    /** Wie viele Hilfsbloecke er insgesamt dabei hat (alle Sorten aus {@link #HELPER_ITEMS}, sonst die Ersatzsorte). */
    private int helperBlockCount(ClientPlayerEntity player) {
        Map<Item, Integer> have = MaterialManager.available(player);
        int n = 0;
        for (Item it : HELPER_ITEMS) n += have.getOrDefault(it, 0);
        if (n > 0) return n;
        Item item = helperItem(player);
        return item == null ? 0 : have.getOrDefault(item, 0);
    }

    /** Guenstige volle Bloecke, die sich als Hilfsblock anbieten (in dieser Reihenfolge). */
    static final java.util.List<Item> HELPER_ITEMS = java.util.List.of(
        Items.DIRT, Items.COBBLESTONE, Items.NETHERRACK, Items.COBBLED_DEEPSLATE, Items.STONE,
        Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF);

    private static Item helperItem(ClientPlayerEntity player) {
        PlayerInventory inv = player.getInventory();
        for (Item item : HELPER_ITEMS) {
            for (int i = 0; i < inv.getMainStacks().size(); i++) if (inv.getStack(i).isOf(item)) return item;
        }
        // sonst irgendein voller, einfacher Block (keine Kiste, kein Sand/Kies)
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack st = inv.getStack(i);
            if (!(st.getItem() instanceof BlockItem bi)) continue;
            net.minecraft.block.Block b = bi.getBlock();
            if (b instanceof net.minecraft.block.BlockWithEntity || b instanceof net.minecraft.block.FallingBlock) continue;
            if (b.getDefaultState().isFullCube(player.getEntityWorld(), BlockPos.ORIGIN)) return st.getItem();
        }
        return null;
    }

    // ------------------------------------------------------------------ Restock

    /** Liegen fehlende Items in der Naehe auf dem Boden (z.B. nach einem Abbau)? Dann hinlaufen und aufheben. */
    private boolean collectDrops(ClientWorld world, ClientPlayerEntity player) {
        if (semi() || tower.active()) return false;
        Map<Item, Integer> missing = missingForWaiting(player);
        if (missing.isEmpty()) return false;
        net.minecraft.entity.ItemEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (net.minecraft.entity.ItemEntity e : world.getEntitiesByClass(net.minecraft.entity.ItemEntity.class,
                player.getBoundingBox().expand(DROP_RADIUS), e -> missing.containsKey(MaterialManager.key(e.getStack())))) {
            if (dropTries.getOrDefault(e.getId(), 0) >= MAX_DROP_TRIES) continue;
            double d = e.squaredDistanceTo(player);
            if (d < bestD) { bestD = d; best = e; }
        }
        if (best == null) return false;
        dropTries.merge(best.getId(), 1, Integer::sum);
        walker.startTo(world, player, best.getBlockPos());
        if (walker.isFailed()) {
            walker.stop();
            dropTries.put(best.getId(), MAX_DROP_TRIES);
            return false;
        }
        walkGoal = null;
        info = "Hebt " + best.getStack().getName().getString() + " vom Boden auf";
        return true;
    }

    /** Abbau: so weit weg liegen Drops, die er zwischendurch holt (weiter weg erst am Ende). */
    private static final double ORE_RADIUS = 5;
    /** Frische Drops erst liegen lassen - beim Mitlaufen sammelt er die meisten ohnehin ein. */
    private static final int ORE_MIN_AGE = 40;

    /**
     * Abbau: wertvolle Drops (alles ausser Muell wie Bruchstein, Erde, Kies) aufheben - zwischendurch die
     * in der Naehe, die schon eine Weile liegen, am Ende ({@code sweep}) alles im Bereich. Nur mit Platz
     * im Inventar und wenn ein Fussweg hinfuehrt.
     */
    private boolean collectOres(ClientWorld world, ClientPlayerEntity player, boolean sweep) {
        if (semi() || tower.active() || walker.isActive()) return false;
        net.minecraft.util.math.Box area = sweep && clear != null ? clear.box().expand(2) : player.getBoundingBox().expand(ORE_RADIUS);
        net.minecraft.entity.ItemEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (net.minecraft.entity.ItemEntity e : world.getEntitiesByClass(net.minecraft.entity.ItemEntity.class, area,
                e -> !coconut.builder.mine.MineTools.isJunk(e.getStack()))) {
            if (!sweep && e.getItemAge() < ORE_MIN_AGE) continue;
            if (dropTries.getOrDefault(e.getId(), 0) >= MAX_DROP_TRIES || !roomFor(player, e.getStack())) continue;
            double d = e.squaredDistanceTo(player);
            if (d < 1.5 * 1.5) continue; // liegt schon in Aufhebe-Reichweite
            if (d < bestD) { bestD = d; best = e; }
        }
        if (best == null) return false;
        dropTries.merge(best.getId(), 1, Integer::sum);
        stopNudge();
        walker.startTo(world, player, best.getBlockPos());
        if (walker.isFailed()) {
            walker.stop();
            dropTries.put(best.getId(), MAX_DROP_TRIES);
            return false;
        }
        walkGoal = null;
        clearCurrent();
        info = "Hebt " + best.getStack().getName().getString() + " auf";
        return true;
    }

    /** Passt {@code stack} noch ins Inventar (auf einen Stapel oder in einen freien Platz)? */
    private static boolean roomFor(ClientPlayerEntity player, ItemStack stack) {
        PlayerInventory inv = player.getInventory();
        return inv.getEmptySlot() >= 0 || inv.getOccupiedSlotWithRoomForStack(stack) >= 0;
    }

    /** Material fehlt und nichts anderes ist zu tun -> Tour zu den markierten Kisten. */
    private boolean tryRestock(ClientWorld world, ClientPlayerEntity player, BuilderConfig cfg) {
        if (semi() || !cfg.restockWhenEmpty || !index.hasMaterialDeferred()) return false;
        if (ticks < restockCooldownUntil) return false;
        Map<Item, Integer> remaining = remainingNeed();
        Map<Item, Integer> need = subtractInventory(remaining, player);
        // Eimer stapeln nicht: jeder volle Eimer kostet einen ganzen Platz im Inventar. Nie mehr als ein
        // paar mitnehmen - leere werden an einer Quelle nachgefuellt (so macht es auch ein Spieler).
        int buckets = coconut.builder.restock.WaterRefill.count(player, Items.WATER_BUCKET);
        need.computeIfPresent(Items.WATER_BUCKET, (k, v) -> Math.min(v, MAX_WATER_BUCKETS - buckets) <= 0 ? null : Math.min(v, MAX_WATER_BUCKETS - buckets));
        if (need.isEmpty()) { index.releaseMaterial(); return false; }
        // Dringend ist, worauf gerade Bloecke warten; dafuer darf spaeter Gebrauchtes zurueck in die Kiste.
        java.util.Set<Item> urgent = new java.util.HashSet<>(missingForWaiting(player).keySet());
        Predicate<ItemStack> roomFor = stack -> stack.getItem() instanceof BlockItem
            && !HELPER_ITEMS.contains(stack.getItem())
            && !urgent.contains(MaterialManager.key(stack))
            && !stack.contains(DataComponentTypes.TOOL)
            && !stack.contains(DataComponentTypes.FOOD);
        boolean started = restock.start(world, player, need, urgent, roomFor, surplusFilter(remaining),
            cfg.stockpileInChests, RESTOCK_WALK_DISTANCE, reach);
        if (!started) {
            restockCooldownUntil = ticks + RESTOCK_COOLDOWN;
            info = "Es fehlt: " + MaterialManager.describe(need, 2);
            // Von hier aus kein Fussweg zu einer Kiste (z.B. oben auf dem Bau): einen Weg dorthin bauen (Stufen,
            // wegraeumen) - wie zu einem Bauziel. Danach klappt die Tour.
            List<BlockPos> chests = new ArrayList<>(coconut.builder.restock.RestockManager.near(player.getEyePos(), RESTOCK_WALK_DISTANCE));
            chests.removeIf(c -> { // nur Kisten mit Gebrauchtem (oder noch unbekanntem Inhalt)
                Map<Item, Integer> known = coconut.builder.restock.RestockManager.known(c);
                return known != null && known.entrySet().stream().noneMatch(e -> e.getValue() > 0 && need.containsKey(e.getKey()));
            });
            coconut.builder.BuilderCore.LOG.info("[Builder] Nachschub-Tour ging nicht los - Kisten mit Gebrauchtem: {}, Saeule: {}",
                chests.size(), tower.active());
            if (!chests.isEmpty() && !tower.active()) {
                BlockPos chest = java.util.Collections.min(chests, java.util.Comparator.comparingDouble(c -> c.getSquaredDistance(player.getBlockPos())));
                if (tryRoute(world, player, chest, true) || tryEscapeRoute(world, player, chest)) {
                    restockCooldownUntil = ticks; // sobald der Weg steht, gleich nochmal
                    info = "Baut sich einen Weg zur Kiste bei " + chest.toShortString();
                    return true;
                }
            }
            return false;
        }
        walker.stop();
        walkGoal = null;
        clearCurrent();
        info = restock.info();
        return true;
    }

    /** Setzt das aktuelle Ziel; meldet (nur Messung), wenn es eine andere Ebene ist als die des aktuellen Abschnitts. */
    private void setCurrent(TargetBlock t) {
        current = t;
        if (t == null || sections == null || !SectionPlan.LAYERS || index == null) return;
        BlockPos q = t.pos();
        if (!index.isOpen(q) || sections.layerOk(q)) return;
        StringBuilder who = new StringBuilder();
        int k = 0;
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            if (e.getMethodName().equals("setCurrent")) continue;
            who.append(e.getMethodName()).append(':').append(e.getLineNumber()).append(' ');
            if (++k >= 3) break;
        }
        coconut.builder.BuilderCore.LOG.info("[Builder] EBENE-ZIEL: {} (Ebene {}) gewaehlt waehrend Ebene {} aktuell - {}",
            q.toShortString(), sections.band(q.getY()) + 1, sections.currentLayer() + 1, who);
    }

    /** Zwischendurch-Nachschub hoechstens so oft (Ticks) - bei vielen Sorten fehlt immer irgendetwas. */
    private static final int EARLY_RESTOCK_GAP = 1200;
    private long lastEarlyRestock = -EARLY_RESTOCK_GAP;

    /**
     * Wartet im aktuellen Abschnitt etwas auf Material? Dann wuerde der Abschnitt ohne Nachschub nicht fertig -
     * er muesste spaeter dafuer zurueck. Nur dann holt er schon zwischendurch Nachschub.
     */
    private boolean sectionWaitsForMaterial() {
        if (sections == null || !SectionPlan.ACTIVE || !index.hasMaterialDeferred()) return false;
        int[] b = sections.currentBox();
        if (b == null) return false;
        for (BlockPos p : index.materialDeferred()) {
            if (p.getX() >= b[0] && p.getY() >= b[1] && p.getZ() >= b[2] && p.getX() <= b[3] && p.getY() <= b[4] && p.getZ() <= b[5]) return true;
        }
        return false;
    }

    /** Inventar voll beim Ausheben -> Ueberschuss wegbringen. */
    private boolean tryStockpile(ClientWorld world, ClientPlayerEntity player, BuilderConfig cfg) {
        if (semi() || !cfg.stockpileInChests || ticks < restockCooldownUntil) return false;
        boolean started = restock.start(world, player, Map.of(), surplusFilter(remainingNeed()),
            true, RESTOCK_WALK_DISTANCE, reach);
        if (!started) {
            restockCooldownUntil = ticks + RESTOCK_COOLDOWN;
            info = "Inventar voll – keine markierte Kiste in der Nähe";
            return false;
        }
        walker.stop();
        walkGoal = null;
        clearCurrent();
        return true;
    }

    /** Was den gerade wartenden Bloecken fehlt (Bedarf minus Inventar). */
    private Map<Item, Integer> missingForWaiting(ClientPlayerEntity player) {
        Map<Item, Integer> need = new HashMap<>();
        for (BlockPos pos : index.materialDeferred()) {
            BlockState want = index.stateAt(pos);
            if (want != null) MaterialManager.countNeed(want, need);
        }
        return subtractInventory(need, player);
    }

    /** Material fuer alle noch offenen Bloecke der Schematic. */
    private Map<Item, Integer> remainingNeed() {
        Map<Item, Integer> out = new HashMap<>();
        index.forEachRemaining(pos -> {
            BlockState want = index.stateAt(pos);
            if (want != null) MaterialManager.countNeed(want, out);
        });
        return out;
    }

    private static Map<Item, Integer> subtractInventory(Map<Item, Integer> need, ClientPlayerEntity player) {
        Map<Item, Integer> have = MaterialManager.available(player);
        Map<Item, Integer> out = new HashMap<>();
        for (Map.Entry<Item, Integer> e : need.entrySet()) {
            int missing = e.getValue() - have.getOrDefault(e.getKey(), 0);
            if (missing > 0) out.put(e.getKey(), missing);
        }
        return out;
    }

    /**
     * Einlagern darf nur, was ein Block ist und von der Schematic nicht mehr
     * gebraucht wird - Werkzeuge, Waffen, Ruestung, Essen und Eimer bleiben.
     */
    private static Predicate<ItemStack> surplusFilter(Map<Item, Integer> stillNeeded) {
        return stack -> stack.getItem() instanceof BlockItem
            && !stillNeeded.containsKey(stack.getItem())
            && !HELPER_ITEMS.contains(stack.getItem())
            && !stack.contains(DataComponentTypes.TOOL)
            && !stack.contains(DataComponentTypes.WEAPON)
            && !stack.contains(DataComponentTypes.EQUIPPABLE)
            && !stack.contains(DataComponentTypes.FOOD);
    }

    private static boolean inventoryFull(ClientPlayerEntity player) {
        PlayerInventory inv = player.getInventory();
        return inv.getEmptySlot() < 0;
    }

    // ------------------------------------------------------------------ Helfer

    /** Ducken bzw. aufrichten (Taste). true, sobald die Haltung stimmt. */
    private static boolean pose(ClientPlayerEntity player, boolean sneak) {
        MinecraftClient.getInstance().options.sneakKey.setPressed(sneak);
        return player.isInSneakingPose() == sneak;
    }

    /** Wieder aufrichten (z.B. vor dem Oeffnen einer Kiste oder am Ende). */
    private static void standUp() {
        MinecraftClient.getInstance().options.sneakKey.setPressed(false);
    }

    /** Laesst sich dieser Block von hier aus legal bearbeiten (setzen bzw. falschen Block abbauen)? */
    private boolean doableHere(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        return clickHere(world, player, t) != null;
    }

    /**
     * Wie der Block von hier aus geklickt wuerde (Trefferpunkt, geduckt?) - oder null. Ergebnis
     * gemerkt, solange er an derselben Stelle steht und sich an der Welt nichts getan hat: der
     * Planer fragt dieselben Bloecke nach jedem gesetzten Block erneut.
     */
    private BuildPlanner.Click clickHere(ClientWorld world, ClientPlayerEntity player, TargetBlock t) {
        Vec3d p = player.getEntityPos();
        if (doablePos == null || doablePos.squaredDistanceTo(p) > 1e-4 || doableVersion != worldVersion || ticks - doableTick > FLOOD_MAX_AGE) {
            doableCache.clear();
            doablePos = p;
            doableVersion = worldVersion;
            doableTick = ticks;
        }
        if (doableCache.containsKey(t.pos())) return doableCache.get(t.pos());
        BlockState cur = world.getBlockState(t.pos());
        BuildPlanner.Click c;
        if (!cur.isAir() && !cur.isReplaceable()) {
            c = Sight.visibleHit(world, player, player.getEyePos(), t.pos(), reach)
                .map(h -> new BuildPlanner.Click(h.getPos(), false)).orElse(null);
        } else {
            c = PlacementSolver.solve(world, player, t).map(pp -> new BuildPlanner.Click(pp.hit(), pp.sneak())).orElse(null);
        }
        doableCache.put(t.pos(), c);
        return c;
    }

    /** Rutscht der Spieler noch (z.B. nach dem Laufen)? Dann stimmt der berechnete Blick nicht mehr. */
    private static boolean moving(ClientPlayerEntity player) {
        return player.getVelocity().horizontalLengthSquared() > 0.0004 || !player.isOnGround() && !player.getAbilities().flying;
    }

    /**
     * Fuer Klicks: wie {@link #moving}, nur im Wasser nicht - dort treibt man immer etwas und stuende
     * nie still. Ob der Klick vom jetzigen Auge aus noch stimmt, prueft ohnehin {@code stillValid}.
     */
    private static boolean movingForClick(ClientPlayerEntity player) {
        if (player.isTouchingWater()) return player.getVelocity().horizontalLengthSquared() > 0.04;
        return moving(player);
    }

    /** Steht der Spieler (auch nur teilweise) auf dem Block {@code pos}? */
    private static boolean standsOn(ClientPlayerEntity player, BlockPos pos) {
        net.minecraft.util.math.Box b = player.getBoundingBox();
        return b.minY >= pos.getY() + 0.4 && b.minY <= pos.getY() + 1.05
            && b.minX < pos.getX() + 1 && b.maxX > pos.getX()
            && b.minZ < pos.getZ() + 1 && b.maxZ > pos.getZ();
    }

    /** Steckt der Spieler (Hitbox) im Block {@code pos}? Dann kann dort nichts gesetzt werden. */
    private static boolean occupies(ClientPlayerEntity player, BlockPos pos) {
        return player.getBoundingBox().intersects(new net.minecraft.util.math.Box(pos));
    }

    private boolean inClickReach(ClientPlayerEntity player, BlockPos pos) {
        return player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) <= (reach + 0.5) * (reach + 0.5);
    }

    private boolean inReach(ClientPlayerEntity player, BlockPos pos) {
        return player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) <= workReach * workReach;
    }

    private static void aimAt(ClientPlayerEntity player, Vec3d point) {
        float[] look = PlacementSolver.lookAt(player.getEyePos(), point);
        Aim.set(look[0], look[1]);
    }


    /** Ist der (Grund-)Block fuer die Folgeaktion schon da? */
    private boolean baseIsExpected(BlockState cur, BlockState desired, SpecialBlocks.Post post) {
        return switch (post) {
            case HOE, SHOVEL -> cur.isOf(net.minecraft.block.Blocks.DIRT);
            case WATERLOG -> WorldScanner.matches(cur, desired, true);
            case FILL -> cur.isOf(net.minecraft.block.Blocks.CAULDRON);
            case POT -> cur.isOf(net.minecraft.block.Blocks.FLOWER_POT);
            case NONE -> false;
        };
    }

    private void cancelBreak() {
        if (breakingPos != null) worldVersion++;
        breakingPos = null;
        breakStarted = false;
        breakTicks = 0;
        PlacementEngine.releaseAttack();
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
    }

    private void block(BlockPos pos) {
        if (index != null) index.drop(pos);
        clearCurrent();
    }

    /** Fuer das aktuelle Ziel schon ein Neulegen gezaehlt (siehe buildStep)? */
    private boolean railRebuildCounted;
    /** So oft hintereinander passte der fertig gezielte Klick nicht mehr (stillValid) - je Ziel. */
    private int invalidPlans;
    private static final int MAX_INVALID_PLANS = 4;

    private void clearCurrent() {
        railRebuildCounted = false;
        invalidPlans = 0;
        if (pendingHelper != null) {
            // Falls der Hilfsblock schon steht, trotzdem wieder abbauen lassen.
            ClientWorld w = MinecraftClient.getInstance().world;
            if (w != null && !ClearIndex.isClear(w.getBlockState(pendingHelper.pos()))) {
                helpers.put(pendingHelper.pos(), pendingHelper.target());
            }
            pendingHelper = null;
        }
        setCurrent(null);
        job = Job.BUILD;
        sidesteps = 0;
        spotTries = 0;
        plan = null;
        retries = 0;
        cancelBreak();
    }
}

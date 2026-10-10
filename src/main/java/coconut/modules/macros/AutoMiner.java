package coconut.modules.macros;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.iface.IClientPlayerInteractionManager;
import coconut.market.KitEntry;
import coconut.market.Money;
import coconut.market.mc.KitRun;
import coconut.market.mc.SellRun;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.player.InvUtils;
import coconut.util.player.MacroScreens;
import coconut.util.player.SmoothLook;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.FallingBlockEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.entity.projectile.thrown.ExperienceBottleEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Graebt einen 1x1-Tunnel geradeaus auf der Hoehe, auf der du startest, in die Richtung, in die du
 * schaust. In den 1 hohen Gang kommt er mit einer Enderperle: Einstiegsfeld 2 hoch graben,
 * hineinstellen, zwei Felder 1 hoch davor, Perle auf deren Boden werfen - nach dem Teleport passt
 * er nur noch kriechend hinein und graebt kriechend weiter. Ohne {@code crawl}: 2 hoch, aufrecht.
 *
 * <p>Geradeaus bleiben Laufen und Abbauen durchgehend gedrueckt wie bei einem Spieler mit W + Maustaste:
 * der naechste Block voraus wird im Laufen abgebaut, angehalten wird nur fuer eine Gefahr. Der Kopf
 * dreht weich wie mit der Maus ({@link SmoothLook}); abgebaut, gesetzt und geworfen wird erst, wenn
 * der Blick angekommen ist. Von der Startlinie entfernt er sich hoechstens {@link #MAX_DRIFT} Bloecke
 * auf Dauer - nach einem Umweg geht er zurueck, sobald es sicher geht.
 *
 * <p>Gefahren: geprueft werden nur die naechsten 3 Bloecke vor dir - die Welt ist obfuskiert, weiter
 * weg zeigt der Server falsche Bloecke. Kies/Sand (auch ueber dem Kopf), Lava und Wasser (auch
 * daneben, darueber, darunter) und Hoehlen (Luft daneben, darueber, kein Boden) werden umgangen:
 * er sucht einen Weg (bis 24 Bloecke zur Seite, notfalls ein Stueck zurueck) auf eine sichere Spur
 * und graebt dort weiter. Findet er keinen, haelt er an.
 *
 * <p>Grenzzone: setzt der Server den Block vor dir immer wieder zurueck (Abbauverbot), baut er in der
 * letzten freien Saeule senkrecht nach oben, laeuft oben ueber die Grenze (Ladescreen = anderer
 * Server), laeuft dahinter so weit, wie die Zone davor breit war, und graebt wieder auf die
 * Tunnelhoehe - nie mehr als einen Block fallend, also nie in eine Hoehle. Beim Hochbauen achtet er
 * auf Kies/Sand: liegt er ueber der naechsten Decke, sucht er eine andere Saeule; rutscht er doch
 * nach, macht er die Decke wieder zu bzw. graebt sich frei (Schaufel, falls da).
 *
 * <p>Isst von selbst und repariert die Spitzhacke (Reparatur-Verzauberung + Erfahrungsflaschen, oder
 * ein Server-Befehl). Ist das Essen alle oder fehlen Flaschen zum Reparieren, kauft er im {@code /shop}
 * nach (Ablauf wie beim Kit-Einkauf, {@link KitRun}), ebenso Enderperlen (fuer den Einstieg in den
 * 1x1-Gang) und ein Totem, falls keins da ist. Ist das Inventar voll oder fuer den Nachkauf zu wenig frei,
 * verkauft er vorher alles Unnoetige per {@code /sell} ({@link SellRun}) - das macht Platz und bringt das Geld.
 *
 * <p>Bleibt an, bis du es selbst ausschaltest - auch ueber einen Kick und Reconnect: steht man danach
 * wieder an der alten Stelle, geht es dort weiter; sonst wartet er, bis man dort ist (oder du ihn aus-
 * und wieder einschaltest, dann startet er an der neuen Stelle). Der Spieler-Melder loggt aus, sobald ein anderer Spieler geladen wird, und
 * schickt "(Spieler) found by (Account)" an eine Discord-Webhook.
 */
public class AutoMiner extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgDetector = settings.createGroup("Player Detector");

    private final Setting<Boolean> crawl = sgGeneral.add(new BoolSetting.Builder()
        .name("crawl")
        .description("1x1-Tunnel: mit einer Enderperle in den Gang springen und kriechend graben. Aus: 2 hoch, aufrecht.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> crossBorder = sgGeneral.add(new BoolSetting.Builder()
        .name("cross-border")
        .description("Sperrt der Server den Abbau vor dir (Grenzzone): senkrecht hochbauen, oben drueberlaufen, dahinter wieder auf die Tunnelhoehe graben. Braucht Bruchstein o. ae. zum Hochbauen.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> eatAt = sgGeneral.add(new IntSetting.Builder()
        .name("eat-at")
        .description("Essen, sobald der Hunger so tief ist (20 = voll). Nimmt normales Essen aus dem Inventar.")
        .defaultValue(14)
        .range(1, 19)
        .sliderRange(1, 19)
        .build());

    private final Setting<Integer> repairAt = sgGeneral.add(new IntSetting.Builder()
        .name("repair-at")
        .description("Spitzhacke reparieren, wenn nur noch so viel Prozent Haltbarkeit uebrig sind.")
        .defaultValue(20)
        .range(1, 90)
        .sliderRange(1, 90)
        .build());

    private final Setting<String> repairCommand = sgGeneral.add(new StringSetting.Builder()
        .name("repair-command")
        .description("Leer: Erfahrungsflaschen werfen (Spitzhacke braucht Reparatur). Sonst dieser Befehl, z. B. /repair.")
        .defaultValue("")
        .build());

    private final Setting<Boolean> buyInShop = sgGeneral.add(new BoolSetting.Builder()
        .name("buy-in-shop")
        .description("Im /shop nachkaufen, wenn es fehlt: Essen und Erfahrungsflaschen (je 64), Enderperlen (fuer den Einstieg in den 1x1-Gang) und ein Totem. Essen nimmt er das, was am meisten satt macht pro Dollar.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> sellWhenFull = sgGeneral.add(new BoolSetting.Builder()
        .name("sell-when-full")
        .description("Inventar voll oder kein Platz fuer den Nachkauf: alles Unnoetige per /sell verkaufen (Geld fuer Erfahrungsflaschen & Co.). Bleibt: Werkzeug, Ruestung, Essen, Erfahrungsflaschen, Perlen, Totems, Shulkerkisten, Verzaubertes, Umbenanntes und ein Stapel Bruchstein o. ae. zum Hochbauen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> detector = sgDetector.add(new BoolSetting.Builder()
        .name("player-detector")
        .description("Sobald ein anderer Spieler in Sichtweite geladen wird: ausloggen und an die Webhook melden.")
        .defaultValue(true)
        .build());

    private final Setting<String> webhook = sgDetector.add(new StringSetting.Builder()
        .name("webhook")
        .description("Discord-Webhook-URL fuer die Meldung \"(Spieler) found by (Account)\". Leer = nur ausloggen.")
        .defaultValue("")
        .visible(detector::get)
        .build());

    /** So viele Bloecke vor dir werden geprueft - weiter weg luegt die obfuskierte Welt. */
    private static final int LOOKAHEAD = 3;
    /** So weit sucht er hoechstens seitlich einen Weg um eine Hoehle herum. */
    private static final int MAX_DETOUR = 24;
    /** So weit darf ein Umweg zurueck (liegt die Hoehle direkt vorne, geht es nur mit Abstand an ihr vorbei). */
    private static final int DETOUR_BACK = 4;
    private static final int DETOUR_AHEAD = 4;
    private static final int MAX_REPLANS = 40;
    /** So weit darf die Spur auf Dauer neben der Startlinie liegen; weiter weg geht er zurueck, sobald es sicher ist. */
    private static final int MAX_DRIFT = 2;
    /** Ein Block Abstand zur Startlinie zaehlt beim Umweg so viel wie so viele Schritte mehr. */
    private static final int DRIFT_WEIGHT = 2;
    /** Abbauen erst, wenn der Blick so genau auf dem Block ist (Grad) - oder das Fadenkreuz ihn trifft. */
    private static final float AIM_TOLERANCE = 6;
    /** Geradeaus wird hoechstens so viele Felder voraus abgebaut - der Rest passiert im Laufen. */
    private static final int MINE_AHEAD = 2;
    private static final int STUCK_TICKS = 200;
    private static final int EAT_TIMEOUT = 80;
    private static final int REPAIR_TIMEOUT = 400;
    private static final int COMMAND_COOLDOWN = 600;
    /** So lange auf die Landung der Perle warten, bevor er es nochmal versucht. */
    private static final int PEARL_WAIT = 50;
    private static final int PEARL_TRIES = 3;
    /** Ging ein Block nach einem Versuch nicht kaputt: so lange Pause, dann neu (1 s). */
    private static final int RETRY_PAUSE = 20;
    /** So oft hintereinander zurueckgesetzt, genau vor dir auf der Spur: Abbauverbot (Grenzzone) - oben drueber. */
    private static final int ZONE_FAILS = 5;
    /** Ohne Server-Wechsel wird so weit hinter dem ersten gesperrten Block oben getestet, ob man wieder graben darf. */
    private static final int NO_TRANSFER_WALK = 24;
    private static final int MAX_SHIFTS = 16;
    private static final int SURFACE_DETOUR = 16;
    private static final int SURFACE_STUCK = 400;
    private static final int CROSS_IDLE = 600;
    /** So lange muss der Testblock oben weg bleiben (Server-Antwort abwarten), bevor es dort runter geht. */
    private static final int TEST_HOLD = 6;
    /** Nach jedem Deckenblock so lange schauen, ob von oben Kies/Sand nachkommt, bevor gesprungen wird. */
    private static final int SETTLE_TICKS = 5;
    /** So weit (je Richtung) wird eine Saeule ohne Kies/Sand darueber gesucht. */
    private static final int SHIFT_RADIUS = 6;
    /** Runtergraben: so tief darf er in eine trockene Hoehle fallen (bis 3 Bloecke kein Fallschaden). */
    private static final int MAX_DROP = 3;
    /** Nach jedem Block abwaerts kurz warten, bis der Server die echten Bloecke darunter geschickt hat. */
    private static final int DESCEND_SETTLE = 4;
    /** Nach dem Server-Wechsel so lange stehen bleiben (Gegend laedt), und so lange oben einen Weg suchen, bevor aufgegeben wird. */
    private static final int TRANSFER_WAIT = 40;
    private static final int NO_PATH_WAIT = 60;
    /** Will er oben laufen, kommt aber so lange nicht vom Fleck: haengt fest (Blatt, Ast, Zaun). */
    private static final int WALK_STUCK = 30;
    /** Nachkauf im /shop: so viele Stueck, hoechstens so teuer pro Stueck, Klick-Pause, nach einem Fehlschlag so lange warten (5 min). */
    private static final int SHOP_AMOUNT = 64;
    private static final double FOOD_MAX_PRICE = 500;
    private static final double XP_MAX_PRICE = 500;
    private static final int SHOP_CLICK_DELAY = 4;
    private static final int SHOP_RETRY = 2400;
    /** Zwischen zwei Shop-Gaengen mindestens so viel Ruhe (Ticks). */
    private static final int SHOP_GAP = 100;
    /** /sell: Klick-Pause; nach einem Verkauf so lange Ruhe (10 s), ohne Verkaufsfenster so lange (5 min). */
    private static final int SELL_CLICK_DELAY = 2;
    private static final int SELL_GAP = 200;
    private static final int SELL_RETRY = 6000;
    /** Nie verkaufen (zusaetzlich zu Werkzeug, Ruestung, Essen, Verzaubertem ...). */
    private static final Set<Item> SELL_KEEP = Set.of(Items.EXPERIENCE_BOTTLE, Items.ENDER_PEARL, Items.TOTEM_OF_UNDYING,
        Items.ENCHANTED_BOOK, Items.TORCH, Items.BUCKET, Items.WATER_BUCKET, Items.LAVA_BUCKET);
    /** Nach dem Reparieren hoechstens so lange warten, bis alle Erfahrung eingesammelt ist. */
    private static final int ORB_WAIT = 120;
    private static final int PEARL_STOCK = 8;
    private static final int TOTEM_STOCK = 2;
    private static final double PEARL_MAX_PRICE = 1000;
    private static final double TOTEM_MAX_PRICE = 1000;
    private static final double PICK_MAX_PRICE = 5000;
    /** Sackgasse: so viele Felder auf einmal zurueck, so oft hintereinander. */
    private static final int RETREAT_STEP = 5;
    private static final int MAX_RETREATS = 5;
    /** So viele zuletzt betretene Felder werden fuer den Rueckzug gemerkt. */
    private static final int TRAIL_LENGTH = 64;
    /** Nach einem Reconnect: so nah an der alten Stelle geht es dort weiter (Bloecke), so lange erst warten (Ticks). */
    private static final double RESUME_RADIUS = 10;
    private static final int RESUME_SETTLE = 40;
    private static final long RESUME_WINDOW_NS = 30L * 60 * 1_000_000_000L;
    /** Weitermachen nach einem Problem: so lange kurz stehen; nach so vielen in 2 min eine Minute Pause. */
    private static final int RECOVER_SETTLE = 40;
    private static final int RECOVER_PAUSE_AFTER = 6;
    private static final int RECOVER_PAUSE = 1200;
    private static final long RECOVER_WINDOW_NS = 120L * 1_000_000_000L;
    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    /** Damit wird hochgebaut: einfache Bloecke, die beim Graben anfallen - nichts Wertvolles, nichts, was rutscht. */
    private static final Set<Item> BUILD_BLOCKS = Set.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.STONE, Items.DEEPSLATE,
        Items.DIRT, Items.COARSE_DIRT, Items.NETHERRACK, Items.TUFF, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.BLACKSTONE,
        Items.CALCITE, Items.END_STONE, Items.SMOOTH_STONE, Items.STONE_BRICKS, Items.MOSSY_COBBLESTONE, Items.DRIPSTONE_BLOCK, Items.BASALT);

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private enum State { MINE, EAT, REPAIR, SHOP, SELL, ASCEND, SURFACE, DESCEND }

    private State state = State.MINE;
    /** Dahin geht es nach dem Essen/Reparieren/Einkaufen zurueck. */
    private State afterBreak = State.MINE;
    private final KitRun shopRun = new KitRun(this::shopSay, line -> {}, Coconut.FOLDER.resolve("market").resolve("gui"));
    private int shopCooldown;
    /** Sperre je Ware nach einem fehlgeschlagenen Nachkauf - die anderen Waren werden trotzdem gekauft. */
    private final Map<String, Integer> needCooldown = new HashMap<>();
    /** Reparieren in der Nebenhand: aus welchem Schnellleisten-Platz die Spitzhacke kam (-1 = nicht getauscht), Tausch-Schritte. */
    private int repairSwapSlot = -1;
    /**
     * Wueste/Ozean: ringsum Sand/Kies (und darueber evtl. Wasser) - Versetzen hilft nicht. Dann wird durchgegraben:
     * nachrutschender Sand landet auf dir und wird sofort weggegraben, Wasser wird nach oben durchschwommen.
     */
    private boolean drainUp;
    /** Runter im Wasser: erst zum Grund tauchen; danach ist der Schacht geflutet, bis er oben zugemacht ist. */
    private boolean diving;
    private boolean wetShaft;
    private int wetStartY = Integer.MIN_VALUE;
    /** Luft holen: senkrecht hochschwimmen, dann wieder in denselben Schacht tauchen. */
    private boolean airBreak;
    /** Wartet mit der Perle auf Leben - dafuer satt essen (Minecraft heilt erst ab 18 Hunger). */
    private boolean healWait;
    /** Gerade erst beigetreten (Position und Gegend noch nicht da): erst danach richtig starten. */
    private boolean deferredStart;
    /** Nie aufhoeren: so oft hintereinander neu angefangen; nach Einstiegsproblemen 2 hoch statt 1x1. */
    private int recoveries;
    private long lastRecover;
    private boolean noCrawl;
    private boolean xpEmptyTold;
    private int swapStage;
    /** Totem gerade in die Nebenhand getauscht: so lange warten. */
    private int totemWait;
    /** Zuletzt betretene Felder auf der Tunnelhoehe - der Rueckzug aus einer Sackgasse laeuft sie zurueck. */
    private final ArrayDeque<BlockPos> trail = new ArrayDeque<>();
    private final SellRun sellRun = new SellRun();
    private int sellCooldown;
    /** Sorten, die /sell nicht nahm - nicht nochmal hineinlegen (bis zum naechsten Einschalten). */
    private final Set<Item> sellRefused = new HashSet<>();
    private Direction dir;
    private int laneY;
    /** Felder (Fusshoehe), die als naechstes betreten werden - nur auf Umwegen (geradeaus laeuft er durch). */
    private final ArrayDeque<BlockPos> route = new ArrayDeque<>();
    /** Selbst gegrabene Luft - zaehlt nicht als Hoehle. */
    private final Set<BlockPos> dug = new HashSet<>();
    private int stuck;
    private BlockPos lastFeet;
    private int timer;
    private int foodBefore;
    private int commandCooldown;
    private boolean sideLeftFirst;
    /** Einstieg in den 1x1-Gang: von hier aus wird geplant (null = kein Einstieg im Gang). */
    private BlockPos entry;
    private int pearlWait;
    private int pearlTries;
    /** Block, an dem gerade gegraben wird, und wie lange schon. */
    private BlockPos breaking;
    private int breakingTicks;
    private int retryPause;
    /** Fehlversuche je Block - nach 5 gilt er als nicht abbaubar und wird umgangen. */
    private final Map<BlockPos, Integer> fails = new HashMap<>();
    /** Weicher Kopf; Startlinie (quer zur Grabrichtung). */
    private final SmoothLook head = new SmoothLook();
    private int homeLane;
    /** Zurueck zur Startlinie erst hinter dieser Stelle (entlang) - sonst landet er wieder vor derselben Gefahr. */
    private int returnAfter = Integer.MIN_VALUE;
    /** Sackgasse: Rueckzug laeuft, danach von dort neu planen; so oft schon, wie weit die Gefahr voraus lag. */
    private int retreats;
    private int retreatHazard = Integer.MIN_VALUE;
    private boolean retreating;
    private boolean replanAfterRoute;
    private Integer hazardOverride;

    // Reconnect
    private boolean manualOff;
    private boolean resumable;
    private boolean awaitingPlace;
    private int settleTicks;
    private long savedAt;
    private String savedServer = "";
    private Vec3d savedPos;
    /** Davon die, bei denen der Server den Block zurueckgesetzt hat - nur die zeigen eine Sperrzone an. */
    private final Map<BlockPos, Integer> resets = new HashMap<>();
    private int orbWait;
    /** Umweg: Stand vor der Gefahr (fuer Neuplanung), wie oft neu geplant, Seite des letzten Umwegs. */
    private BlockPos detourStand;
    private int replans;
    private Direction lastDetourSide;

    // Grenze ueberqueren
    /** Erster gesperrter Block, Grenze (wo der Server wechselte) und ab wo es oben wieder runter geht - entlang der Grabrichtung. */
    private int zoneAlong;
    private Integer borderAlong;
    private int descendAlong;
    /** Saeule fuers Hoch-/Runtergraben; versetzt = erst frei graben und hinein. */
    private BlockPos shaft;
    /** Hochbauen: zuletzt geoeffneter Deckenblock und wie lange schon offen; Kies ist in die Saeule gefallen. */
    private BlockPos opening;
    private int settle;
    private boolean buried;
    private int transferWait;
    private int noPath;
    /** Oben: Felder (x/z), an denen er festhing - werden umgangen; Blatt, das gerade weggemacht wird. */
    private final Set<BlockPos> surfaceBlocked = new HashSet<>();
    private BlockPos clearLeaf;
    private int moveStuck;
    private int shifts;
    /** Hochbauen: Hoehe, von der gesprungen wurde (null = steht), Block gesetzt, Ticks in der Luft. */
    private Integer pillarBase;
    private boolean placed;
    private int airTicks;
    private int jumpWait;
    private int pillarFails;
    private int buildSlot;
    private int idleY;
    private int idleTicks;
    private int surfaceBest;
    private int surfaceStuck;
    private int testHeld;
    /** Server-Wechsel erkennen: Welt beim letzten Tick bzw. beim Pausieren (Coconut startet Module dabei neu). */
    private ClientWorld knownWorld, pausedWorld;
    private Vec3d lastPos, pausedPos;
    private long pausedAt;

    public AutoMiner() {
        super(Categories.Macros, "auto-miner", "Graebt einen Tunnel geradeaus, umgeht Kies, Lava und Hoehlen, isst, repariert, meldet Spieler.",
            "miner", "tunnel", "strip mining", "auto mine");
    }

    /** Von Hand (oder durch stop/Melder) aus- bzw. eingeschaltet - dann wird nach einem Reconnect nichts fortgesetzt. */
    @Override
    public void toggle() {
        deferredStart = false;
        manualOff = isActive();
        resumable = false;
        awaitingPlace = false;
        super.toggle();
        manualOff = false;
    }

    private String serverKey() {
        var entry = mc.getCurrentServerEntry();
        return entry == null ? "local" : entry.address;
    }

    @Override
    public void onActivate() {
        if (mc.player == null) {
            toggle();
            return;
        }
        // Server-Wechsel mitten beim Ueberqueren (Ladescreen): Coconut startet Module dabei neu - weitermachen.
        // Kommt vor dem Reconnect: auch der Grenzwechsel sieht fuer das Modul wie Verlassen + Beitreten aus.
        if (crossing() && pausedWorld != null && mc.world != pausedWorld && System.nanoTime() - pausedAt < 120_000_000_000L) {
            resumable = false;
            awaitingPlace = false;
            knownWorld = mc.world;
            head.reset();
            breaking = null;
            retryPause = 0;
            onTransfer(pausedPos);
            return;
        }
        // Wieder drin nach Kick/Reconnect (das Modul blieb an): an der alten Stelle weitermachen, sonst warten
        if (resumable && dir != null && serverKey().equals(savedServer) && System.nanoTime() - savedAt < RESUME_WINDOW_NS) {
            resumable = false;
            knownWorld = mc.world;
            if (nearSavedPlace()) {
                resumeHere();
            } else {
                awaitingPlace = true;
                info("Reconnect - du bist nicht mehr an der Stelle im Tunnel. Ich warte; geh zurueck oder schalte mich aus und wieder ein, dann starte ich hier.");
            }
            return;
        }
        resumable = false;
        awaitingPlace = false;
        // Direkt nach dem Beitreten steht der Spieler noch bei 0/0/0 bzw. die Gegend fehlt - sonst "Hoehe 0", "Gefallen"
        if (mc.player.age < 40 || !areaLoaded(mc.player.getBlockPos())) {
            deferredStart = true;
            return;
        }
        deferredStart = false;
        noCrawl = false;
        recoveries = 0;
        initRun(mc.player.getHorizontalFacing());
        commandCooldown = 0;
        shopCooldown = 0;
        sellCooldown = 0;
        needCooldown.clear();
        sellRefused.clear();
        info("Grabe nach %s auf Hoehe %d (%s).", dirName(dir), laneY, crawlMode() ? "1x1, kriechend" : "2 hoch");
    }

    /** Neuer Lauf an der aktuellen Stelle: Richtung {@code d}, Hoehe und Startlinie von hier. */
    private void initRun(Direction d) {
        dir = d;
        laneY = mc.player.getBlockPos().getY();
        homeLane = lateral(mc.player.getBlockPos());
        returnAfter = Integer.MIN_VALUE;
        retreats = 0;
        retreatHazard = Integer.MIN_VALUE;
        retreating = false;
        replanAfterRoute = false;
        hazardOverride = null;
        settleTicks = 0;
        head.reset();
        route.clear();
        dug.clear();
        BlockPos feet = mc.player.getBlockPos();
        dug.add(feet);
        dug.add(feet.up());
        state = State.MINE;
        afterBreak = State.MINE;
        detourStand = null;
        replans = 0;
        lastDetourSide = null;
        borderAlong = null;
        pillarBase = null;
        opening = null;
        buried = false;
        knownWorld = mc.world;
        pausedWorld = null;
        stuck = 0;
        lastFeet = feet;
        trail.clear();
        repairSwapSlot = -1;
        swapStage = 0;
        entry = null;
        pearlWait = 0;
        pearlTries = 0;
        breaking = null;
        retryPause = 0;
        fails.clear();
        resets.clear();
        healWait = false;
        orbWait = 0;
    }

    @Override
    public void onDeactivate() {
        shopRun.abort(mc, "Auto Miner aus");
        sellRun.abort(mc);
        head.reset();
        // Nicht von Hand ausgeschaltet (Verbindung weg, Welt gewechselt): merken, wo es aufhoerte
        if (!manualOff && dir != null) {
            resumable = true;
            savedAt = System.nanoTime();
            savedServer = serverKey();
            savedPos = mc.player != null ? mc.player.getEntityPos() : lastPos;
        }
        releaseKeys();
        if (mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
        // Fuer einen Server-Wechsel beim Ueberqueren merken, wo und in welcher Welt es aufhoerte
        pausedWorld = mc.world;
        pausedPos = mc.player != null ? mc.player.getEntityPos() : lastPos;
        pausedAt = System.nanoTime();
    }

    private boolean nearSavedPlace() {
        if (savedPos == null) return false;
        Vec3d p = mc.player.getEntityPos();
        return Math.hypot(p.x - savedPos.x, p.z - savedPos.z) <= RESUME_RADIUS && Math.abs(p.y - savedPos.y) <= 4;
    }

    /** Nach dem Reconnect im Tunnel weitermachen: Richtung, Hoehe und Startlinie bleiben, alles Laufende wird neu angefangen. */
    private void resumeHere() {
        awaitingPlace = false;
        route.clear();
        breaking = null;
        retryPause = 0;
        stuck = 0;
        lastFeet = mc.player.getBlockPos();
        pearlWait = 0;
        entry = null;
        pillarBase = null;
        opening = null;
        buried = false;
        replanAfterRoute = false;
        retreating = false;
        hazardOverride = null;
        if (state == State.EAT || state == State.REPAIR || state == State.SHOP || state == State.SELL) state = afterBreak;
        head.reset();
        settleTicks = RESUME_SETTLE;
        info("Reconnect - mache nach %s auf Hoehe %d weiter.", dirName(dir), laneY);
    }

    private void releaseKeys() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.useKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
    }

    /** Fuer Auto Totem: die Nebenhand gehoert gerade dem Reparieren - nichts hineinlegen. */
    public boolean holdsOffhand() {
        return isActive() && state == State.REPAIR && (repairSwapSlot >= 0 || swapStage > 0);
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        if (deferredStart) {
            if (mc.player.age >= 40 && MacroScreens.passive(mc.currentScreen) && areaLoaded(mc.player.getBlockPos())) onActivate();
            return;
        }
        // Neue Welt ohne Modul-Neustart (Server schickt nur einen Respawn): auch ein Server-Wechsel
        if (mc.world != knownWorld) {
            if (knownWorld != null) onTransfer(lastPos);
            knownWorld = mc.world;
        }
        lastPos = mc.player.getEntityPos();
        head.update(mc.player);
        if (commandCooldown > 0) commandCooldown--;
        if (shopCooldown > 0) shopCooldown--;
        needCooldown.replaceAll((k, v) -> Math.max(0, v - 1));
        if (sellCooldown > 0) sellCooldown--;

        if (detector.get() && checkPlayers()) return;

        // Verkauf per /sell: braucht das Verkaufsfenster, also ebenfalls vor dem "Fenster offen"-Halt
        if (state == State.SELL) {
            sellRun.tick(mc);
            if (!sellRun.running()) finishSelling();
            return;
        }

        // Einkauf im /shop: der Ablauf braucht die Menues, also vor dem "Fenster offen"-Halt
        if (state == State.SHOP) {
            shopRun.tick(mc);
            if (!shopRun.running()) finishShopping();
            return;
        }

        if (!MacroScreens.passive(mc.currentScreen)) {
            releaseKeys();
            return;
        }
        if (awaitingPlace) {
            releaseKeys();
            if (nearSavedPlace()) resumeHere();
            return;
        }
        // Gerade beigetreten: warten, bis die Gegend da ist - vorher ist ringsum alles Luft
        if (settleTicks > 0 || !areaLoaded(mc.player.getBlockPos())) {
            if (settleTicks > 0) settleTicks--;
            releaseKeys();
            stuck = 0;
            return;
        }
        if (mc.player.getBlockPos().getY() < laneY - 1) {
            stop("Gefallen - Tunnel verlassen.");
            return;
        }

        switch (state) {
            case EAT -> eatTick();
            case REPAIR -> repairTick();
            default -> {
                // Essen/Reparieren nur im Stehen (nicht mitten im Sprung beim Hochbauen)
                boolean canPause = (state == State.MINE || mc.player.isOnGround() && pillarBase == null) && !mc.player.isSubmergedInWater();
                // Kein Platz (Inventar voll, oder zu wenig frei fuer den Nachkauf): erst Unnoetiges per /sell verkaufen
                if (state == State.MINE && pearlWait == 0 && sellCooldown == 0 && sellWhenFull.get() && needsRoom() && hasSellable()) {
                    startSelling();
                    return;
                }
                // Essen alle / keine Flaschen zum Reparieren: im /shop nachkaufen - auch mitten im Lauf (beim Hochbauen,
                // oben, beim Runtergraben), nur nicht mitten im Sprung oder Perlenwurf
                if (canPause && pearlWait == 0 && shopCooldown == 0 && shopNeeded()) {
                    startShopping();
                    return;
                }
                // Gekauftes Totem in die leere Nebenhand
                if (canPause && state == State.MINE && equipTotem()) {
                    releaseKeys();
                    return;
                }
                if (canPause && needsFood()) {
                    startEating();
                    return;
                }
                if (canPause && needsRepair()) {
                    startRepair();
                    return;
                }
                switch (state) {
                    case ASCEND -> ascendTick();
                    case SURFACE -> surfaceTick();
                    case DESCEND -> descendTick();
                    default -> mineTick();
                }
            }
        }
    }

    /** Jedes Bild ein Stueck weiterdrehen - so ist die Kopfbewegung glatt statt in Tick-Schritten. */
    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player != null) head.update(mc.player);
    }

    // ------------------------------------------------------------------ Graben

    private void mineTick() {
        BlockPos feet = new BlockPos(mc.player.getBlockPos().getX(), laneY, mc.player.getBlockPos().getZ());
        if (feet.equals(lastFeet)) {
            if (++stuck > STUCK_TICKS) {
                stop("Kommt seit 10 s nicht weiter.");
                return;
            }
        } else {
            stuck = 0;
            lastFeet = feet;
            // Spur fuer den Rueckzug aus einer Sackgasse (beim Rueckzug selbst nicht - der laeuft sie ja zurueck)
            if (!retreating && (trail.isEmpty() || !trail.peekLast().equals(feet))) {
                trail.addLast(feet);
                while (trail.size() > TRAIL_LENGTH) trail.removeFirst();
            }
        }

        if (crawlMode() && !crawling()) {
            entryTick(feet);
            return;
        }
        entry = null;

        // Erreichtes Feld aus der Route nehmen - ist das naechste schon frei, nicht in der Mitte anhalten
        while (!route.isEmpty() && (reached(route.peekFirst()) || route.size() > 1 && near(route.peekFirst(), 0.35) && open(cells(nextAfterFirst())))) {
            route.removeFirst();
        }

        // Umweg: Feld fuer Feld erst frei graben (2 hoch: oben zuerst), dann hineinlaufen bzw. -kriechen
        if (!route.isEmpty()) {
            BlockPos target = route.peekFirst();
            // Beim Graben ist auf dem Weg mehr von der Hoehle (oder Lava) aufgetaucht: von hier neu planen
            if (!open(cells(target)) && !safeSpot(target)) {
                route.clear();
                if (detourStand == null) return; // Schritt zurueck zur Startlinie geht hier nicht - geradeaus weiter
                if (++replans > MAX_REPLANS) {
                    stop("Kein sicherer Weg um die Gefahr herum.");
                    return;
                }
                planDetour(detourStand);
                return;
            }
            if (dig(false, cells(target))) return;
            walkTo(target);
            return;
        }
        retreating = false;
        if (replanAfterRoute) {
            replanAfterRoute = false;
            planDetour(laneFeet());
            return;
        }
        detourStand = null;
        replans = 0;
        runStraight(feet);
    }

    /**
     * Geradeaus: W und Abbauen bleiben gedrueckt - das naechste noch geschlossene Feld (hoechstens
     * {@link #MINE_AHEAD} voraus) wird im Laufen abgebaut. Angehalten wird nur fuer eine Gefahr:
     * dann vor dem Feld stehen bleiben und seitlich ausweichen.
     */
    private void runStraight(BlockPos feet) {
        // Zu weit von der Startlinie weg (nach Umwegen): ein Feld zurueck zur Linie, sobald dort geradeaus alles sicher ist
        if (retreats > 0 && along(feet) > retreatHazard + 2) retreats = 0; // Sackgasse hinter sich
        int off = lateral(feet) - homeLane;
        if (Math.abs(off) > MAX_DRIFT && along(feet) > returnAfter) {
            BlockPos back = feet.offset(off > 0 ? dir.rotateYCounterclockwise() : dir.rotateYClockwise());
            if ((open(cells(back)) || safeSpot(back)) && laneClear(back, along(back))) {
                mc.interactionManager.cancelBlockBreaking();
                breaking = null;
                route.add(back);
                return;
            }
        }
        for (int k = 1; k <= MINE_AHEAD; k++) {
            BlockPos cell = feet.offset(dir, k);
            BlockPos stand = cell.offset(dir.getOpposite());
            BlockPos[] cells = cells(cell);
            if (open(cells)) {
                // Schon frei: weiter, solange beim Graben nichts Gefaehrliches daneben aufgetaucht ist
                if (safeCell(cell, dir, !crawlMode())) continue;
                evade(stand);
                return;
            }
            if (!safeAhead(stand, dir)) {
                evade(stand);
                return;
            }
            holdForward(feet);
            dig(true, cells);
            return;
        }
        holdForward(feet);
    }

    /** Fuss- und (aufrecht) Kopfblock eines Feldes - oben zuerst, damit der Kopf frei ist. */
    private BlockPos[] cells(BlockPos cell) {
        return crawlMode() ? new BlockPos[] {cell} : new BlockPos[] {cell.up(), cell};
    }

    /** Selbst frei gegraben (fremde Luft zaehlt nicht - das ist eine Hoehle). */
    private boolean open(BlockPos... cells) {
        for (BlockPos c : cells) {
            BlockState s = mc.world.getBlockState(c);
            if (!(s.isAir() || s.getCollisionShape(mc.world, c).isEmpty()) || !dug.contains(c)) return false;
        }
        return true;
    }

    /** Gefahr hinter {@code stand}: den Abbau abbrechen und einen Weg drumherum suchen. */
    private void evade(BlockPos stand) {
        mc.interactionManager.cancelBlockBreaking();
        breaking = null;
        replans = 0;
        planDetour(stand);
    }

    /**
     * Geradeaus laufen, Blick dreht weich in Grabrichtung. Die Tasten richten sich nach dem aktuellen
     * Blick - dreht der Kopf noch, laeuft er trotzdem schon richtig. Seitliches Abdriften wird erst ab
     * einem Stueck ausgeglichen (sonst zappelt er).
     */
    private void holdForward(BlockPos feet) {
        head.yaw(dir.getPositiveHorizontalDegrees());
        Vec3d center = Vec3d.ofBottomCenter(feet), pos = mc.player.getEntityPos();
        Direction right = dir.rotateYClockwise();
        double side = (center.x - pos.x) * right.getOffsetX() + (center.z - pos.z) * right.getOffsetZ();
        double pull = Math.abs(side) > 0.15 ? MathHelper.clamp(side * 2, -1, 1) : 0;
        press(dir.getOffsetX() + right.getOffsetX() * pull, dir.getOffsetZ() + right.getOffsetZ() * pull, 0.3, 0.3);
    }

    /** Tasten so druecken, dass es in Richtung (wx, wz) geht - bezogen auf die aktuelle Blickrichtung. */
    private void press(double wx, double wz, double forwardMin, double sideMin) {
        double rad = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -Math.cos(rad), rz = -Math.sin(rad);
        double a = wx * fx + wz * fz, s = wx * rx + wz * rz;
        mc.options.forwardKey.setPressed(a > forwardMin);
        mc.options.backKey.setPressed(a < -forwardMin);
        mc.options.rightKey.setPressed(s > sideMin);
        mc.options.leftKey.setPressed(s < -sideMin);
    }

    /**
     * Die Felder frei graben. {@code walking}: dabei weiterlaufen (geradeaus), sonst stehen bleiben.
     * @return true, solange noch gegraben wird (oder abgebrochen wurde).
     * Ein unzerstoerbarer Block loescht die Route - dann wird neu geplant (und ausgewichen).
     */
    private boolean dig(boolean walking, BlockPos... cells) {
        if (retryPause > 0) {
            retryPause--;
            releaseKeys();
            return true;
        }
        for (BlockPos cell : cells) {
            BlockState s = mc.world.getBlockState(cell);
            if (s.isAir() || s.getCollisionShape(mc.world, cell).isEmpty()) {
                dug.add(cell.toImmutable());
                continue;
            }
            // Schon einmal als abgebaut gesehen, jetzt wieder da: der Server hat den Versuch nicht angenommen
            if (dug.remove(cell)) {
                resets.merge(cell.toImmutable(), 1, Integer::sum);
                failedAttempt(cell, "Server hat den Block zurueckgesetzt");
                return true;
            }
            if (!walking) {
                mc.options.forwardKey.setPressed(false);
                mc.options.backKey.setPressed(false);
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(false);
            }
            if (s.getHardness(mc.world, cell) < 0) {
                route.clear();
                return true;
            }
            if (!selectTool(s)) {
                // Nur noch eine abgenutzte Spitzhacke mit Reparatur: auf den Nachkauf der Flaschen warten statt aufzuhoeren
                if (buyInShop.get() && repairCommand.get().isBlank() && mendingLowPick() >= 0) {
                    releaseKeys();
                    if (stuck % 200 == 0) info("Spitzhacke fast kaputt - warte auf Erfahrungsflaschen aus dem Shop.");
                    stuck = 0;
                    return true;
                }
                if (buyInShop.get()) {
                    releaseKeys();
                    if (stuck % 200 == 0) info("Keine brauchbare Spitzhacke - warte auf den Nachkauf im /shop.");
                    stuck = 0;
                    return true;
                }
                stop("Keine brauchbare Spitzhacke mehr.");
                return true;
            }
            Direction face = aimAt(cell);
            // Erst abbauen, wenn der Blick auf dem Block ist - der Kopf dreht weich dorthin
            if (!crosshairOn(cell) && !head.aligned(mc.player, AIM_TOLERANCE)) return true;
            if (!cell.equals(breaking)) {
                breaking = cell.toImmutable();
                breakingTicks = 0;
            }
            // Dauert es deutlich laenger als es duerfte, war der Versuch erfolglos
            float delta = s.calcBlockBreakingDelta(mc.player, mc.world, cell);
            int expected = delta > 0 ? (int) Math.ceil(1 / delta) : 200;
            if (++breakingTicks > expected * 3 / 2 + 10) {
                failedAttempt(cell, "nach " + breakingTicks + " Ticks nicht kaputt");
                return true;
            }
            // Wie Vanilla bei gehaltener Maustaste: Fortschritt, Partikel, Schwung
            if (mc.interactionManager.updateBlockBreakingProgress(cell, face)) {
                mc.world.spawnBlockBreakingParticle(cell, face);
                mc.player.swingHand(Hand.MAIN_HAND);
            }
            stuck = Math.max(0, stuck - 1);
            if (mc.world.getBlockState(cell).isAir()) dug.add(cell.toImmutable());
            return true;
        }
        return false;
    }

    /** Ein Versuch ist fehlgeschlagen: abbrechen, 1 s warten, dann denselben Block neu anfangen. */
    private void failedAttempt(BlockPos cell, String why) {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        breaking = null;
        int n = fails.merge(cell.toImmutable(), 1, Integer::sum);
        // Immer wieder vom Server zurueckgesetzt, genau da, wo der Tunnel weiter muss: Abbauverbot (Grenzzone) - oben drueber.
        // Nur echte Ruecksetzer zaehlen - "dauert zu lange" kommt auch von Erfahrung, die die Spitzhacke mitten im Abbau repariert.
        if (resets.getOrDefault(cell, 0) >= ZONE_FAILS && state == State.MINE && crossBorder.get() && route.isEmpty() && aheadOnLane(cell)) {
            startCrossing(cell);
            return;
        }
        if (n >= 5) {
            info("Block bei %d %d %d laesst sich nicht abbauen - wird umgangen.", cell.getX(), cell.getY(), cell.getZ());
            route.clear();
            return;
        }
        retryPause = RETRY_PAUSE;
        stuck = Math.max(0, stuck - RETRY_PAUSE);
        info("Block bei %d %d %d: %s - 1 s Pause, dann neu.", cell.getX(), cell.getY(), cell.getZ(), why);
    }

    /**
     * Zur Mitte des Feldes laufen bzw. kriechen. Der Blick dreht weich in die Schrittrichtung (fester
     * Gierwinkel, kein Kopfwackeln); die Tasten richten sich nach dem aktuellen Blick.
     */
    private void walkTo(BlockPos target) {
        Vec3d goal = Vec3d.ofBottomCenter(target);
        Vec3d pos = mc.player.getEntityPos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        if (Math.hypot(dx, dz) > 0.3) {
            Direction step = Direction.getFacing(dx, 0, dz);
            // Rueckzug im Tunnel: rueckwaerts gehen, den Kopf nicht umdrehen
            head.yaw((retreating && step == dir.getOpposite() ? dir : step).getPositiveHorizontalDegrees());
        }
        double rad = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -Math.cos(rad), rz = -Math.sin(rad);
        double along = dx * fx + dz * fz, side = dx * rx + dz * rz;
        mc.options.forwardKey.setPressed(along > 0.12);
        mc.options.backKey.setPressed(along < -0.12);
        mc.options.rightKey.setPressed(side > 0.1);
        mc.options.leftKey.setPressed(side < -0.1);
    }

    /** Waagerecht hoechstens {@code r} von der Feldmitte entfernt? */
    private boolean near(BlockPos cell, double r) {
        Vec3d c = Vec3d.ofBottomCenter(cell), p = mc.player.getEntityPos();
        return Math.hypot(c.x - p.x, c.z - p.z) < r;
    }

    /** Das zweite Feld der Route. */
    private BlockPos nextAfterFirst() {
        var it = route.iterator();
        it.next();
        return it.next();
    }

    /**
     * Auf den Block zielen, ohne den Kopf unnoetig zu bewegen: trifft das Fadenkreuz ihn schon, bleibt
     * alles wie es ist. Sonst geradeaus in Blockrichtung (fester Gierwinkel) und nur die Neigung so,
     * dass die zugewandte Flaeche getroffen wird.
     * @return die Seite, an der abgebaut wird
     */
    private Direction aimAt(BlockPos cell) {
        BlockHitResult look = MacroScreens.look(mc);
        if (look != null && look.getBlockPos().equals(cell)) {
            // Schon drauf: weiter zum bisherigen Ziel drehen lassen statt anzuhalten (sonst Stop-and-go beim Laufen)
            return look.getSide();
        }
        Direction face = facing(cell);
        Vec3d point = Vec3d.ofCenter(cell).add(face.getOffsetX() * 0.5, face.getOffsetY() * 0.5, face.getOffsetZ() * 0.5);
        Vec3d d = point.subtract(mc.player.getEyePos());
        Direction horizontal = Direction.getFacing(d.x, 0, d.z);
        head.look(horizontal.getPositiveHorizontalDegrees(), (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z))));
        return face;
    }

    /** Trifft das Fadenkreuz diesen Block? */
    private boolean crosshairOn(BlockPos cell) {
        BlockHitResult look = MacroScreens.look(mc);
        return look != null && look.getBlockPos().equals(cell);
    }

    private boolean crawling() {
        return mc.player.getPose() == EntityPose.SWIMMING && !mc.player.isTouchingWater();
    }

    /**
     * Einstieg in den 1x1-Gang: E = wo du stehst, Feld 1 davor 2 hoch graben und hineinstellen,
     * Felder 2 und 3 nur 1 hoch graben, dann die Perle auf den Boden von Feld 2 werfen. Nach der
     * Landung passt nur noch die Kriech-Haltung - ab da wird normal (kriechend) gegraben.
     */
    private void entryTick(BlockPos feet) {
        if (entry == null) {
            entry = feet;
            pearlTries = 0;
            pearlWait = 0;
            BlockPos c1 = entry.offset(dir), c2 = entry.offset(dir, 2), c3 = entry.offset(dir, 3);
            if (!safeCell(c1, dir, true) || !safeCell(c2, dir, false) || !safeCell(c3, dir, false)) {
                stop("Einstieg nicht sicher (Kies, Lava oder Hoehle direkt vor dir) - stell dich woanders hin.");
                return;
            }
            if (findPearl() < 0) {
                // Der Nachkauf holt welche - so lange warten statt aufzuhoeren
                if (buyInShop.get()) {
                    entry = null;
                    releaseKeys();
                    if (stuck % 200 == 0) info("Keine Enderperle fuer den Einstieg - warte auf den Nachkauf.");
                    stuck = 0;
                    return;
                }
                stop("Keine Enderperle fuer den Einstieg in den 1x1-Gang.");
                return;
            }
            info("Einstieg: graben, dann mit der Perle in den Gang.");
        }
        BlockPos c1 = entry.offset(dir), c2 = entry.offset(dir, 2), c3 = entry.offset(dir, 3);

        // Perle unterwegs: auf die Landung warten
        if (pearlWait > 0) {
            mc.options.forwardKey.setPressed(false);
            if (--pearlWait == 0 && ++pearlTries >= PEARL_TRIES) stop("Perle ist %d-mal nicht im Gang gelandet.".formatted(PEARL_TRIES));
            return;
        }

        if (dig(false, c1.up(), c1)) return;
        if (!reached(c1)) {
            walkTo(c1);
            return;
        }
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        if (dig(false, c2, c3)) return;

        // Die Landung kostet Herzen - mit wenig Leben nicht werfen, erst warten. Geheilt wird nur satt (ab 18 Hunger),
        // also dafuer essen - sonst wartet er zwischen eat-at und 18 Hunger ewig.
        if (mc.player.getHealth() < 8) {
            if (!healWait) {
                healWait = true;
                info("Warte mit der Perle, bis du mehr Leben hast - esse mich dafuer satt.");
            }
            stuck = 0;
            return;
        }
        healWait = false;

        // Werfen: steil auf den Boden in der Mitte von Feld 2
        int pearl = findPearl();
        if (pearl < 0) {
            stop("Keine Enderperle mehr.");
            return;
        }
        int pick = mc.player.getInventory().getSelectedSlot();
        if (pearl >= 9) {
            int spare = pick == 8 ? 7 : 8;
            InvUtils.move().from(pearl).toHotbar(spare);
            pearl = spare;
        }
        // Erst werfen, wenn der Blick genau stimmt - der Server nimmt die Wurfrichtung aus dem Blick
        head.lookAt(mc.player, Vec3d.ofBottomCenter(c2).add(0, -0.05, 0));
        if (!head.aligned(mc.player, 0.5f)) return;
        mc.player.getInventory().setSelectedSlot(pearl);
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        mc.player.swingHand(Hand.MAIN_HAND);
        mc.player.getInventory().setSelectedSlot(pick);
        pearlWait = PEARL_WAIT;
    }

    private int findPearl() {
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isOf(Items.ENDER_PEARL)) return i;
        return -1;
    }

    private boolean reached(BlockPos cell) {
        Vec3d c = Vec3d.ofBottomCenter(cell);
        Vec3d p = mc.player.getEntityPos();
        return Math.hypot(c.x - p.x, c.z - p.z) < 0.25;
    }

    /**
     * Umweg um die Gefahr vor {@code stand}: Breitensuche ueber die Felder der Tunnelhoehe, bis
     * {@link #MAX_DETOUR} zur Seite und {@link #DETOUR_BACK} zurueck. Ziel ist das naechste Feld auf
     * einer anderen Spur, von dem aus es geradeaus sicher weitergeht (bis hinter die Gefahr) - dort
     * geht es auf der neuen Spur weiter. Unbekanntes zaehlt als sicher; taucht beim Graben mehr von
     * der Hoehle auf, wird neu geplant. Zuerst wird zur Seite des letzten Umwegs gesucht - so folgt
     * er einer grossen Hoehle an ihrer Wand entlang.
     * @return false = kein Weg, gestoppt
     */
    private boolean planDetour(BlockPos stand) {
        detourStand = stand;
        int laneP = lateral(stand), standA = along(stand);
        int hazardA = standA + 1;
        for (int k = 1; k <= LOOKAHEAD; k++) {
            if (!safeCell(stand.offset(dir, k), dir, !crawlMode())) {
                hazardA = standA + k;
                break;
            }
        }
        Direction left = dir.rotateYCounterclockwise(), right = dir.rotateYClockwise();
        Direction first = lastDetourSide != null ? lastDetourSide : sideLeftFirst ? left : right;
        Direction[] order = {first, first.getOpposite(), dir.getOpposite(), dir};

        if (hazardOverride != null) {
            hazardA = Math.max(hazardA, hazardOverride);
            hazardOverride = null;
        }
        // Alle erreichbaren Ziele ansehen; genommen wird das mit dem kuerzesten Weg - Abstand zur Startlinie zaehlt mit,
        // damit die Spur nicht immer weiter abwandert
        BlockPos start = laneFeet();
        Map<BlockPos, BlockPos> parent = new HashMap<>();
        Map<BlockPos, Integer> depth = new HashMap<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        parent.put(start, start);
        depth.put(start, 0);
        queue.add(start);
        BlockPos goal = null;
        int bestScore = Integer.MAX_VALUE;
        while (!queue.isEmpty()) {
            BlockPos c = queue.poll();
            int dist = depth.get(c);
            if (dist >= bestScore) break; // weiter weg wird es nicht besser
            if (lateral(c) != laneP && laneClear(c, hazardA)) {
                int score = dist + DRIFT_WEIGHT * Math.abs(lateral(c) - homeLane);
                if (score < bestScore) {
                    bestScore = score;
                    goal = c;
                }
                continue;
            }
            for (Direction d : order) {
                BlockPos n = c.offset(d);
                if (parent.containsKey(n)) continue;
                if (Math.abs(lateral(n) - laneP) > MAX_DETOUR || along(n) < standA - DETOUR_BACK || along(n) > hazardA + DETOUR_AHEAD) continue;
                if (!open(cells(n)) && !safeSpot(n)) continue;
                parent.put(n, c);
                depth.put(n, dist + 1);
                queue.add(n);
            }
        }
        if (goal == null) {
            if (retreat(hazardA)) return true;
            stop("Gefahr voraus und kein sicherer Weg daneben.");
            return false;
        }
        returnAfter = Math.max(returnAfter, hazardA);
        retreating = false;
        route.clear();
        for (BlockPos c = goal; !c.equals(start); c = parent.get(c)) route.addFirst(c);
        Direction side = lateral(goal) > laneP ? right : left;
        lastDetourSide = side;
        sideLeftFirst = side == right;
        info("Gefahr voraus - Umweg %d nach %s.", Math.abs(lateral(goal) - laneP), side == left ? "links" : "rechts");
        return true;
    }

    /**
     * Sackgasse: ein Stueck durch den eigenen Tunnel zurueck und von dort einen Weg drumherum suchen
     * (weiter hinten sind die Seiten oft noch frei, weiter vorn schliesst die Hoehle sie ein).
     * @return false = geht nicht mehr zurueck oder schon zu oft versucht
     */
    private boolean retreat(int hazardA) {
        if (retreats >= MAX_RETREATS) return false;
        // Den eigenen Weg zurueck (auch um Ecken, wenn er von einem Umweg kam) - nicht stur geradeaus
        BlockPos here = laneFeet();
        while (!trail.isEmpty() && trail.peekLast().equals(here)) trail.removeLast();
        List<BlockPos> path = new ArrayList<>();
        BlockPos last = here;
        while (path.size() < RETREAT_STEP && !trail.isEmpty()) {
            BlockPos b = trail.peekLast();
            if (b.getManhattanDistance(last) != 1 || !open(cells(b))) break;
            path.add(trail.removeLast());
            last = b;
        }
        if (path.isEmpty()) {
            // Keine Spur (gerade erst gestartet): geradeaus zurueck durch den eigenen Gang
            for (int k = 1; k <= RETREAT_STEP; k++) {
                BlockPos b = here.offset(dir.getOpposite(), k);
                if (!open(cells(b))) break;
                path.add(b);
            }
        }
        if (path.size() < 2) return false;
        retreats++;
        retreatHazard = Math.max(retreatHazard, hazardA);
        route.clear();
        route.addAll(path);
        hazardOverride = hazardA;
        replanAfterRoute = true;
        retreating = true;
        info("Sackgasse - gehe %d Felder zurueck und suche von dort einen Weg.", path.size());
        return true;
    }

    /** Geht es von {@code from} geradeaus sicher weiter - mindestens {@link #LOOKAHEAD} Felder und bis hinter die Gefahr? */
    private boolean laneClear(BlockPos from, int hazardA) {
        int until = Math.max(LOOKAHEAD, hazardA + 1 - along(from));
        for (int k = 1; k <= until; k++) {
            if (!safeCell(from.offset(dir, k), dir, !crawlMode())) return false;
        }
        return true;
    }

    /** Wie {@link #safeCell}, aber in alle vier Richtungen geprueft - fuer Umwege, die abbiegen. */
    private boolean safeSpot(BlockPos pos) {
        return safeCell(pos, null, !crawlMode());
    }

    /** Position entlang der Grabrichtung bzw. quer dazu (nach rechts positiv). */
    private int along(BlockPos p) {
        return p.getX() * dir.getOffsetX() + p.getZ() * dir.getOffsetZ();
    }

    private int lateral(BlockPos p) {
        Direction r = dir.rotateYClockwise();
        return p.getX() * r.getOffsetX() + p.getZ() * r.getOffsetZ();
    }

    /** Dein Feld auf der Tunnelhoehe. */
    private BlockPos laneFeet() {
        return new BlockPos(mc.player.getBlockX(), laneY, mc.player.getBlockZ());
    }

    private boolean safeAhead(BlockPos feet, Direction d) {
        for (int k = 1; k <= LOOKAHEAD; k++) {
            if (!safeCell(feet.offset(d, k), d, !crawlMode())) return false;
        }
        return true;
    }

    /**
     * Ist das Feld sicher zu graben und zu betreten ({@code tall}: Fuss + Kopf, sonst nur 1 hoch)?
     * Unsicher: Kies/Sand im Feld oder darueber, Fluessigkeit im Feld oder daneben/darueber/darunter,
     * Luft daneben/darueber (Hoehle) oder kein Boden darunter, unzerstoerbare Bloecke.
     */
    private boolean safeCell(BlockPos pos, Direction moving, boolean tall) {
        // moving == null: alle vier Seiten pruefen (Umwege), sonst nur links/rechts der Laufrichtung
        BlockPos head = tall ? pos.up() : pos;
        for (BlockPos c : tall ? new BlockPos[] {pos, head} : new BlockPos[] {pos}) {
            BlockState s = mc.world.getBlockState(c);
            if (!s.getFluidState().isEmpty()) return false;
            if (s.getBlock() instanceof FallingBlock) return false;
            if (!s.isAir() && s.getHardness(mc.world, c) < 0) return false;
            if (fails.getOrDefault(c, 0) >= 5) return false;
            if (s.isAir() && !dug.contains(c)) return false; // fremde Luft = Hoehle
        }
        BlockState above = mc.world.getBlockState(head.up());
        if (!above.getFluidState().isEmpty() || above.getBlock() instanceof FallingBlock) return false;
        if (above.isAir() && !dug.contains(head.up())) return false;

        BlockState floor = mc.world.getBlockState(pos.down());
        if (!floor.getFluidState().isEmpty() || floor.isAir() || !floor.isSideSolidFullSquare(mc.world, pos.down(), Direction.UP)) return false;

        Direction[] sides = moving == null ? HORIZONTAL : new Direction[] {moving.rotateYCounterclockwise(), moving.rotateYClockwise()};
        for (Direction side : sides) {
            for (BlockPos c : tall ? new BlockPos[] {pos.offset(side), head.offset(side)} : new BlockPos[] {pos.offset(side)}) {
                BlockState s = mc.world.getBlockState(c);
                if (!s.getFluidState().isEmpty()) return false;
                if (s.isAir() && !dug.contains(c)) return false;
            }
        }
        return true;
    }

    private Direction facing(BlockPos cell) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d d = Vec3d.ofCenter(cell).subtract(eye);
        return Direction.getFacing(-d.x, -d.y, -d.z);
    }


    // ------------------------------------------------------------------ Grenze ueberqueren

    /** Gehoert der Zustand (auch beim Essen/Reparieren zwischendurch) zum Ueberqueren der Grenze? */
    private boolean crossing() {
        State s = state == State.EAT || state == State.REPAIR ? afterBreak : state;
        return s == State.ASCEND || s == State.SURFACE || s == State.DESCEND;
    }

    /** Liegt der Block genau vor dir auf deiner Spur - da, wo der Tunnel weiter muss? */
    private boolean aheadOnLane(BlockPos cell) {
        BlockPos feet = laneFeet();
        int a = along(cell) - along(feet);
        return lateral(cell) == lateral(feet) && a >= 1 && a <= MINE_AHEAD && cell.getY() >= laneY && cell.getY() <= laneY + 1;
    }

    /**
     * Abbau vor dir gesperrt (Grenzzone): in der letzten freien Saeule davor senkrecht hochbauen,
     * oben drueberlaufen und hinter der Grenze wieder auf die Tunnelhoehe graben.
     */
    private void startCrossing(BlockPos blocked) {
        route.clear();
        retryPause = 0;
        if (findBuildBlock() < 0) {
            stop("Abbau voraus gesperrt (Grenzzone?) - keine Bloecke zum Hochbauen im Inventar.");
            return;
        }
        zoneAlong = along(blocked);
        borderAlong = null;
        descendAlong = zoneAlong + NO_TRANSFER_WALK;
        shaft = new BlockPos(blocked.getX(), laneY, blocked.getZ()).offset(dir.getOpposite());
        opening = null;
        buried = false;
        shifts = 0;
        pillarBase = null;
        pillarFails = 0;
        idleY = Integer.MIN_VALUE;
        state = State.ASCEND;
        drainUp = false;
        info("Abbau voraus gesperrt (Grenzzone) - baue nach oben und laufe oben drueber.");
    }

    /**
     * Senkrecht hochbauen: Decke ueber dem Kopf abbauen, springen, im Sprung einen Block unter sich
     * setzen. Rutscht danach Kies/Sand nach oder laeuft Fluessigkeit herein, wird die Saeule ein Feld
     * versetzt (nie Richtung Grenze). Oben ist es, wenn darueber nur noch Himmel ist.
     */
    private void ascendTick() {
        ClientPlayerEntity p = mc.player;
        if (pillarBase != null) {
            if (!p.isOnGround()) {
                airTicks++;
                mc.options.jumpKey.setPressed(false);
                if (!placed && p.getY() >= pillarBase + 1 && p.getPitch() >= 75) placePillar();
                if (airTicks > 60) pillarBase = null; // haengt irgendwo fest
                return;
            }
            if (airTicks == 0) {
                // Sprung noch nicht losgegangen (Abklingzeit) - Taste weiter halten
                if (++jumpWait > 20) {
                    pillarBase = null;
                    mc.options.jumpKey.setPressed(false);
                }
                return;
            }
            mc.options.jumpKey.setPressed(false);
            boolean up = p.getBlockPos().getY() > pillarBase;
            pillarBase = null;
            if (up) {
                pillarFails = 0;
            } else if (++pillarFails > 5) {
                stop("Hochbauen klappt nicht - der Block unter dir wird nicht gesetzt.");
                return;
            }
        }
        if (idle(p)) return;

        BlockPos me = p.getBlockPos();
        BlockPos at = new BlockPos(shaft.getX(), me.getY(), shaft.getZ());
        // Im Wasser (Ozean ueber dem Schacht): nach oben schwimmen, Decke darueber abbauen, oben weiter
        if (p.isTouchingWater()) {
            swimUp(p, me);
            return;
        }
        // Doch Kies/Sand in die Saeule gefallen: erst Kopf, dann Fuesse frei graben (sonst erstickst du), dann woanders hoch
        for (BlockPos c : new BlockPos[] {me.up(), me}) {
            if (mc.world.getBlockState(c).getBlock() instanceof FallingBlock) {
                opening = null;
                buried = true;
                dig(false, c);
                return;
            }
        }
        if (buried) {
            buried = false;
            // Beim Durchgraben (Wueste/Ozean) einfach weiter - sonst von da aus, wo du wirklich stehst, woanders hoch
            if (!drainUp) {
                shiftColumn(me, true);
                return;
            }
        }
        if (followShift(me)) return;
        if (!reached(at)) {
            walkTo(at);
            return;
        }
        releaseKeys();
        // Frisch geoeffnete Decke: kurz schauen, ob von oben etwas nachrutscht - manches zeigt der Server erst jetzt
        if (opening != null && passable(opening)) {
            if (drainUp) {
                // Durchgraben: fallenden Sand erst landen lassen (dann graebt ihn der Abschnitt oben weg)
                Box column = new Box(at.getX(), at.getY(), at.getZ(), at.getX() + 1, at.getY() + 12, at.getZ() + 1);
                if (!mc.world.getEntitiesByClass(FallingBlockEntity.class, column, e -> true).isEmpty()) return;
                opening = null;
            } else if (gravelThreat(at)) {
                opening = null;
                closeCeiling(at);
                shiftColumn(at, true);
                return;
            }
            if (++settle < SETTLE_TICKS) return;
            opening = null;
        }
        if (surfaceReached(at)) {
            startSurface();
            return;
        }
        BlockPos above = at.up(), ceil = at.up(2);
        for (BlockPos c : new BlockPos[] {above, ceil}) {
            if (passable(c)) continue;
            if (!safeToOpen(c)) {
                shiftColumn(at, true);
                return;
            }
            if (!c.equals(opening)) {
                opening = c;
                settle = 0;
            }
            dig(false, c);
            return;
        }
        if (!dry(above) || !dry(ceil)) {
            if (drainUp && !lava(above) && !lava(ceil)) {
                swimUp(p, me); // Wasser von oben: hochschwimmen
                return;
            }
            shiftColumn(at, true);
            return;
        }
        // Baublock im Stehen in die Schnellleiste (im Sprung verwirft der Server Inventarklicks), dann springen
        buildSlot = hotbarBuildBlock();
        if (buildSlot < 0) {
            stop("Keine Bloecke mehr zum Hochbauen.");
            return;
        }
        // Blick weich nach unten; gesprungen wird ab halbem Weg, gesetzt erst mit Blick nach unten (placePillar)
        head.pitch(90);
        if (mc.player.getPitch() < 45) return;
        pillarBase = at.getY();
        placed = false;
        airTicks = 0;
        jumpWait = 0;
        mc.options.jumpKey.setPressed(true);
    }

    /** Im Sprung: Baublock auf den Block setzen, von dem gesprungen wurde (Blick senkrecht nach unten). */
    private void placePillar() {
        placed = true;
        if (buildSlot < 0 || !BUILD_BLOCKS.contains(mc.player.getInventory().getStack(buildSlot).getItem())) return;
        mc.player.getInventory().setSelectedSlot(buildSlot);
        BlockPos below = new BlockPos(shaft.getX(), pillarBase - 1, shaft.getZ());
        BlockHitResult hit = new BlockHitResult(new Vec3d(below.getX() + 0.5, below.getY() + 1, below.getZ() + 0.5), Direction.UP, below, false);
        if (mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit).isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
    }

    private int findBuildBlock() {
        for (int i = 0; i < 36; i++) if (BUILD_BLOCKS.contains(mc.player.getInventory().getStack(i).getItem())) return i;
        return -1;
    }

    /** Baublock in die Schnellleiste holen (nur im Stehen aufrufen). @return Schnellleisten-Slot oder -1 */
    private int hotbarBuildBlock() {
        int slot = findBuildBlock();
        if (slot < 9) return slot;
        int spare = mc.player.getInventory().getSelectedSlot() == 8 ? 7 : 8;
        InvUtils.move().from(slot).toHotbar(spare);
        return spare;
    }

    /** Kommt von oben etwas? Fallender Block ueber dir in der Saeule oder Kies/Sand direkt ueber der frisch geoeffneten Decke. */
    private boolean gravelThreat(BlockPos at) {
        Box column = new Box(at.getX(), at.getY(), at.getZ(), at.getX() + 1, at.getY() + 12, at.getZ() + 1);
        if (!mc.world.getEntitiesByClass(FallingBlockEntity.class, column, e -> true).isEmpty()) return true;
        return mc.world.getBlockState(at.up(3)).getBlock() instanceof FallingBlock || mc.world.getBlockState(at.up(2)).getBlock() instanceof FallingBlock;
    }

    /** Kies kommt: die frisch geoeffnete Decke sofort wieder zumachen - der Kies bleibt oben liegen bzw. landet auf dem Block. */
    private void closeCeiling(BlockPos at) {
        BlockPos ceil = at.up(2);
        if (!passable(ceil) || !mc.world.getEntitiesByClass(FallingBlockEntity.class, new Box(ceil), e -> true).isEmpty()) return;
        int slot = hotbarBuildBlock();
        if (slot < 0) return;
        for (Direction d : HORIZONTAL) {
            BlockPos wall = ceil.offset(d);
            if (passable(wall)) continue;
            Direction face = d.getOpposite();
            Vec3d hitPos = Vec3d.ofCenter(wall).add(face.getOffsetX() * 0.5, 0, face.getOffsetZ() * 0.5);
            head.snap(mc.player, hitPos); // Notfall - keine Zeit fuer weiches Drehen
            mc.player.getInventory().setSelectedSlot(slot);
            if (mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(hitPos, face, wall, false)).isAccepted()) {
                mc.player.swingHand(Hand.MAIN_HAND);
            }
            info("Kies/Sand ueber dir - Decke wieder zu, Saeule wird versetzt.");
            return;
        }
    }

    /** Darf dieser Block ueber dir weg? Nicht, wenn danach Kies/Sand nachrutscht oder Fluessigkeit hereinlaeuft. */
    private boolean safeToOpen(BlockPos c) {
        // Durchgraben (Wueste/Ozean): Sand/Kies darueber und Wasser sind erlaubt - nur Lava nie
        if (drainUp) {
            if (lava(c) || lava(c.up()) || mc.world.getBlockState(c).getHardness(mc.world, c) < 0 || fails.getOrDefault(c, 0) >= ZONE_FAILS) return false;
            for (Direction d : HORIZONTAL) if (lava(c.offset(d))) return false;
            return true;
        }
        BlockState s = mc.world.getBlockState(c);
        if (!s.getFluidState().isEmpty() || s.getHardness(mc.world, c) < 0 || fails.getOrDefault(c, 0) >= ZONE_FAILS) return false;
        BlockState above = mc.world.getBlockState(c.up());
        if (above.getBlock() instanceof FallingBlock || !above.getFluidState().isEmpty()) return false;
        for (Direction d : HORIZONTAL) {
            if (!mc.world.getBlockState(c.offset(d)).getFluidState().isEmpty()) return false;
        }
        return true;
    }

    private boolean lava(BlockPos pos) {
        return mc.world.getBlockState(pos).getFluidState().isIn(FluidTags.LAVA);
    }

    /**
     * Im Wasser nach oben: Sprungtaste halten (schwimmen), ist ueber dem Kopf noch Fester Block, den abbauen.
     * Ist der Kopf ueber Wasser und darueber Himmel, geht es oben weiter.
     */
    private void swimUp(ClientPlayerEntity p, BlockPos me) {
        releaseKeys();
        if (!p.isSubmergedInWater() && openSky(me.up())) {
            startSurface();
            return;
        }
        BlockPos block = BlockPos.ofFloored(p.getEyePos()).up();
        if (!passable(block) && !lava(block) && !lava(block.up())) {
            dig(false, block);
            return;
        }
        head.pitch(-30);
        mc.options.jumpKey.setPressed(true);
    }

    /** Oben: ueber dir nur noch Himmel (Blaetter zaehlen nicht) und man kommt zur Seite heraus, steckt also nicht in einem Loch. */
    private boolean surfaceReached(BlockPos at) {
        if (!passable(at.up()) || !openSky(at.up(2))) return false;
        // Ausgang nur dorthin, wo auch Himmel ist - nicht in ein Loch daneben (z. B. eine verlassene Saeule)
        for (Direction d : new Direction[] {dir, dir.rotateYCounterclockwise(), dir.rotateYClockwise()}) {
            BlockPos n = at.offset(d);
            Integer y = standY(n, at);
            if (y != null && openSky(new BlockPos(n.getX(), y + 2, n.getZ()))) return true;
        }
        return false;
    }

    /** Ab hier nach oben nur noch Himmel (Blaetter zaehlen nicht, Fluessigkeit schon)? */
    private boolean openSky(BlockPos from) {
        for (int y = from.getY(); y <= mc.world.getTopYInclusive(); y++) {
            BlockPos c = new BlockPos(from.getX(), y, from.getZ());
            BlockState s = mc.world.getBlockState(c);
            if (!s.getFluidState().isEmpty()) return false;
            if (!s.getCollisionShape(mc.world, c).isEmpty() && !s.isIn(BlockTags.LEAVES)) return false;
        }
        return true;
    }

    private void startSurface() {
        state = State.SURFACE;
        route.clear();
        releaseKeys();
        head.pitch(0);
        surfaceBest = along(mc.player.getBlockPos());
        surfaceStuck = 0;
        testHeld = 0;
        noPath = 0;
        transferWait = 0;
        surfaceBlocked.clear();
        clearLeaf = null;
        moveStuck = 0;
        info("Oben angekommen - laufe ueber die Grenze.");
    }

    /**
     * Oben in Grabrichtung laufen: Stufen hochspringen, bis 3 Bloecke runter, durch Wasser schwimmen;
     * geht es geradeaus nicht weiter, aussen herum. Hinter der Grenze (Server-Wechsel) so weit, wie die
     * Sperrzone davor breit war - dann wieder runter.
     */
    private void surfaceTick() {
        ClientPlayerEntity p = mc.player;
        BlockPos feet = p.getBlockPos();
        // Nach dem Server-Wechsel erst warten, bis die Gegend da ist - vorher ist ringsum alles Luft
        if (transferWait > 0 || !areaLoaded(feet)) {
            if (transferWait > 0) transferWait--;
            releaseKeys();
            surfaceStuck = 0;
            return;
        }
        int a = along(feet);
        if (a > surfaceBest) {
            surfaceBest = a;
            surfaceStuck = 0;
        } else if (++surfaceStuck > SURFACE_STUCK) {
            stop("Oben seit 20 s kein Weiterkommen.");
            return;
        }

        boolean standing = p.isOnGround() && !p.isTouchingWater();
        if (a >= descendAlong && route.isEmpty() && standing && tryDescent(feet)) return;
        // Ueber Wasser (Ozean, See): zum Grund tauchen und dort runtergraben
        if (a >= descendAlong && route.isEmpty() && p.isTouchingWater()) {
            startDive(feet);
            return;
        }

        while (!route.isEmpty() && (reached(route.peekFirst()) || route.size() > 1 && near(route.peekFirst(), 0.45))) route.removeFirst();
        BlockPos next = route.isEmpty() ? feet.offset(dir) : route.peekFirst();
        // Haengt fest, obwohl der Weg frei aussah: blockierendes Blatt weg (geht ausserhalb der Sperrzone), sonst das Feld meiden
        if (walkingStuck(p)) {
            BlockPos leaf = blockingLeaf(feet, next);
            if (leaf != null && fails.getOrDefault(leaf, 0) < 2) {
                clearLeaf = leaf;
            } else {
                surfaceBlocked.add(new BlockPos(next.getX(), 0, next.getZ()));
                route.clear();
                info("Oben haengt er fest - gehe aussen herum.");
            }
        }
        if (clearLeaf != null) {
            if (passable(clearLeaf) || fails.getOrDefault(clearLeaf, 0) >= 2) {
                clearLeaf = null;
            } else {
                dig(false, clearLeaf);
                return;
            }
        }
        if (!route.isEmpty()) {
            walkTo(route.peekFirst());
            jumpIfNeeded(p);
            return;
        }
        if (!p.isOnGround() && !p.isTouchingWater()) return; // in der Luft: Tasten bleiben wie sie sind
        if (standY(feet.offset(dir), feet) != null) {
            holdForward(feet);
            jumpIfNeeded(p);
            return;
        }
        if (planSurfaceDetour(feet)) {
            noPath = 0;
            return;
        }
        // Kein Weg: kurz warten und nochmal suchen (Gegend laedt noch, Tier im Weg), dann aufgeben
        releaseKeys();
        if (++noPath > NO_PATH_WAIT) stop("Oben kein Weg ueber die Grenze.");
    }

    /** Sind die Chunks um dich geladen? */
    private boolean areaLoaded(BlockPos pos) {
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!mc.world.getChunkManager().isChunkLoaded(cx + dx, cz + dz)) return false;
            }
        }
        return true;
    }

    /** Will er laufen (Taste gedrueckt), kommt aber seit {@link #WALK_STUCK} Ticks nicht vom Fleck? */
    private boolean walkingStuck(ClientPlayerEntity p) {
        boolean pressing = mc.options.forwardKey.isPressed() || mc.options.backKey.isPressed()
            || mc.options.leftKey.isPressed() || mc.options.rightKey.isPressed();
        Vec3d v = p.getVelocity();
        if (pressing && Math.hypot(v.x, v.z) < 0.01) {
            if (++moveStuck <= WALK_STUCK) return false;
            moveStuck = 0;
            return true;
        }
        moveStuck = 0;
        return false;
    }

    /** Blatt im Weg: im naechsten Feld auf Kopf-/Fusshoehe bzw. knapp darueber, oder ueber dir (blockiert den Sprung). */
    private BlockPos blockingLeaf(BlockPos feet, BlockPos next) {
        BlockPos col = new BlockPos(next.getX(), feet.getY(), next.getZ());
        for (BlockPos c : new BlockPos[] {col.up(), col, col.up(2), feet.up(2)}) {
            if (mc.world.getBlockState(c).isIn(BlockTags.LEAVES)) return c;
        }
        return null;
    }

    private void jumpIfNeeded(ClientPlayerEntity p) {
        mc.options.jumpKey.setPressed(p.isTouchingWater() || (p.horizontalCollision && p.isOnGround()));
    }

    /** Oben geht es geradeaus nicht weiter (Wand, Schlucht, Lava): Breitensuche ueber begehbare Felder bis 2 Felder weiter. */
    private boolean planSurfaceDetour(BlockPos feet) {
        int laneP = lateral(feet), startA = along(feet);
        Direction first = lastDetourSide != null ? lastDetourSide : dir.rotateYClockwise();
        Direction[] order = {dir, first, first.getOpposite(), dir.getOpposite()};
        Map<BlockPos, BlockPos> parent = new HashMap<>();
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        parent.put(feet, feet);
        seen.add(new BlockPos(feet.getX(), 0, feet.getZ()));
        queue.add(feet);
        BlockPos goal = null;
        while (!queue.isEmpty()) {
            BlockPos c = queue.poll();
            if (along(c) >= startA + 2) {
                goal = c;
                break;
            }
            for (Direction d : order) {
                BlockPos col = c.offset(d);
                if (Math.abs(lateral(col) - laneP) > SURFACE_DETOUR || along(col) < startA - 6 || along(col) > startA + 6) continue;
                if (seen.contains(new BlockPos(col.getX(), 0, col.getZ()))) continue;
                Integer y = standY(col, c);
                if (y == null) continue;
                BlockPos n = new BlockPos(col.getX(), y, col.getZ());
                seen.add(new BlockPos(col.getX(), 0, col.getZ()));
                parent.put(n, c);
                queue.add(n);
            }
        }
        if (goal == null) return false;
        route.clear();
        for (BlockPos c = goal; !c.equals(feet); c = parent.get(c)) route.addFirst(c);
        info("Oben im Weg - gehe aussen herum.");
        return true;
    }

    /**
     * Wo man in dieser Saeule stehen kann, von {@code from} aus erreichbar: hoechstens 1 hoch (Sprung -
     * dafuer muss ueber dir Platz sein, ein Blatt 2 ueber dem Boden reicht zum Blockieren), hoechstens
     * 3 runter (kein Fallschaden). Wasser zaehlt als begehbar (schwimmen).
     * @return Fusshoehe oder null
     */
    private Integer standY(BlockPos column, BlockPos from) {
        int x = column.getX(), z = column.getZ(), fromY = from.getY();
        if (surfaceBlocked.contains(new BlockPos(x, 0, z))) return null;
        for (int y = fromY + 1; y >= fromY - 3; y--) {
            BlockPos at = new BlockPos(x, y, z);
            if (!freeSpace(at) || !freeSpace(at.up())) continue;
            if (y > fromY && !freeSpace(from.up(2))) continue; // kein Platz zum Springen
            // Runter nur, wenn man auf eigener Hoehe hineinlaufen kann
            if (y < fromY && (!freeSpace(new BlockPos(x, fromY, z)) || !freeSpace(new BlockPos(x, fromY + 1, z)))) return null;
            BlockPos below = at.down();
            BlockState ground = mc.world.getBlockState(below);
            if (ground.getFluidState().isIn(FluidTags.WATER) || mc.world.getBlockState(at).getFluidState().isIn(FluidTags.WATER)) return y;
            if (!ground.getCollisionShape(mc.world, below).isEmpty() && ground.getFluidState().isEmpty() && !hurts(ground)) return y;
        }
        return null;
    }

    /** Frei zum Durchlaufen (Luft, Gras, Wasser) und nichts, was weh tut oder festhaelt. */
    private boolean freeSpace(BlockPos pos) {
        BlockState s = mc.world.getBlockState(pos);
        if (!s.getCollisionShape(mc.world, pos).isEmpty() || s.getFluidState().isIn(FluidTags.LAVA)) return false;
        return !hurts(s) && !s.isOf(Blocks.COBWEB) && !s.isOf(Blocks.POWDER_SNOW);
    }

    private static boolean hurts(BlockState s) {
        return s.isIn(BlockTags.FIRE) || s.isIn(BlockTags.CAMPFIRES) || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.CACTUS)
            || s.isOf(Blocks.SWEET_BERRY_BUSH) || s.isOf(Blocks.WITHER_ROSE) || s.isOf(Blocks.POINTED_DRIPSTONE);
    }

    /**
     * Hier wieder runter? Getestet wird am Boden des Feldes vor dir, nicht unter den Fuessen (setzt der
     * Server ihn zurueck, steckte man sonst darin): bleibt er weg, geht es dort hinein und runter.
     * Setzt der Server ihn zurueck, ist hier noch Sperrzone - dann 2 Felder weiter nochmal.
     * @return true, solange hier getestet wird
     */
    private boolean tryDescent(BlockPos feet) {
        BlockPos col = feet.offset(dir), test = col.down();
        // Schon selbst abgebaut: das ist das eigene Testloch, keine Stufe im Gelaende
        boolean ours = passable(test) && dug.contains(test);
        if (!ours) {
            Integer y = standY(col, feet);
            if (y == null || y != feet.getY() || !descendSafe(col)) {
                testHeld = 0;
                return false; // Stufe, Wasser oder Hoehle - ein Feld weiter
            }
            if (fails.getOrDefault(test, 0) >= 2) {
                descendAlong = along(feet) + 2;
                testHeld = 0;
                info("Hier ist Graben noch gesperrt - ein Stueck weiter.");
                return false;
            }
        }
        if (!reached(feet)) {
            walkTo(feet);
            return true;
        }
        releaseKeys();
        if (ours) {
            // Abgebaut und der Server laesst es so: hinein und runter
            if (++testHeld >= TEST_HOLD) startDescent(col);
            return true;
        }
        testHeld = 0;
        dig(false, test);
        return true;
    }

    private void startDive(BlockPos feet) {
        state = State.DESCEND;
        route.clear();
        releaseKeys();
        shaft = feet;
        shifts = 0;
        idleY = Integer.MIN_VALUE;
        diving = true;
        wetShaft = false;
        airBreak = false;
        wetStartY = Integer.MIN_VALUE;
        info("Ueber Wasser - tauche zum Grund und grabe dort runter.");
    }

    /**
     * Den gefluteten Schacht oben zumachen: einen Block ueber den Kopf setzen (in das Wasser, gegen die Schachtwand).
     * Danach laeuft das Wasser darunter ab. @return true, solange noch gesetzt wird
     */
    private boolean sealAbove(BlockPos at) {
        BlockPos cell = at.up(2);
        if (mc.world.getBlockState(cell).getFluidState().isEmpty()) return false;
        int slot = hotbarBuildBlock();
        if (slot < 0) return false;
        for (Direction d : HORIZONTAL) {
            BlockPos wall = cell.offset(d);
            if (passable(wall)) continue;
            Direction face = d.getOpposite();
            Vec3d hitPos = Vec3d.ofCenter(wall).add(face.getOffsetX() * 0.5, 0, face.getOffsetZ() * 0.5);
            head.lookAt(mc.player, hitPos);
            if (!head.aligned(mc.player, 4)) return true;
            mc.player.getInventory().setSelectedSlot(slot);
            if (mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(hitPos, face, wall, false)).isAccepted()) {
                mc.player.swingHand(Hand.MAIN_HAND);
            }
            return true;
        }
        return false;
    }

    private void startDescent(BlockPos col) {
        state = State.DESCEND;
        route.clear();
        releaseKeys();
        shaft = col;
        shifts = 0;
        idleY = Integer.MIN_VALUE;
        diving = false;
        wetShaft = false;
        info("Grabe wieder runter auf Hoehe %d.", laneY);
    }

    /**
     * Wieder runter auf die Tunnelhoehe, Block fuer Block unter den Fuessen. Gegraben wird nur, wenn
     * darunter fester Boden ist - so faellt er nie mehr als einen Block und nie in eine Hoehle. Ist
     * darunter Luft oder Fluessigkeit, wird der Schacht ein Feld versetzt.
     */
    private void descendTick() {
        ClientPlayerEntity p = mc.player;
        if (diving) {
            if (!p.isOnGround()) {
                // Abtauchen: Schleichen laesst im Wasser sinken
                releaseKeys();
                mc.options.sneakKey.setPressed(true);
                head.pitch(70);
                if (idle(p)) return;
                return;
            }
            mc.options.sneakKey.setPressed(false);
            diving = false;
            wetShaft = p.isTouchingWater();
            // Der Meeresgrund zaehlt beim ersten Abtauchen - nach dem Luftholen landet man im eigenen Schacht
            if (wetStartY == Integer.MIN_VALUE) wetStartY = p.getBlockPos().getY();
            shaft = p.getBlockPos();
        }
        // Gefluteter Schacht und die Luft wird knapp: senkrecht hoch, Luft holen, wieder runter in denselben Schacht
        if (wetShaft && !airBreak && p.getAir() < 90) {
            airBreak = true;
            mc.interactionManager.cancelBlockBreaking();
            info("Luft wird knapp - kurz hoch zum Luftholen.");
        }
        if (airBreak) {
            releaseKeys();
            head.pitch(-60);
            if (!p.isSubmergedInWater() && p.getAir() >= p.getMaxAir()) {
                airBreak = false;
                diving = true;
                return;
            }
            mc.options.jumpKey.setPressed(true);
            return;
        }
        if (!p.isOnGround()) return; // faellt gerade ein Feld tiefer
        if (idle(p)) return;
        BlockPos me = p.getBlockPos();
        BlockPos at = new BlockPos(shaft.getX(), me.getY(), shaft.getZ());
        if (followShift(me)) return;
        if (!reached(at)) {
            walkTo(at);
            return;
        }
        releaseKeys();
        // Nach jedem Block kurz warten: unter Y 32 schickt der Server erst nahe am Spieler die echten Bloecke
        if (idleTicks < DESCEND_SETTLE) return;
        if (at.getY() <= laneY) {
            finishCrossing(at);
            return;
        }
        // Drei Bloecke unter dem Meeresgrund: den Schacht im Boden zumachen (dort hat er Waende, im Wasser darueber nicht),
        // dann laeuft das Wasser darunter ab
        if (wetShaft && at.getY() <= wetStartY - 3) {
            if (sealAbove(at)) return;
            wetShaft = false;
            wetStartY = Integer.MIN_VALUE;
        }
        BlockPos below = at.down();
        // Am Meeresgrund noch Sperrzone: hoch und ein Stueck weiter nochmal
        if (wetShaft && at.getY() >= wetStartY && fails.getOrDefault(below, 0) >= 2) {
            wetShaft = false;
            wetStartY = Integer.MIN_VALUE;
            state = State.SURFACE;
            descendAlong = along(at) + 2;
            info("Hier ist Graben noch gesperrt - ein Stueck weiter.");
            return;
        }
        if (fails.getOrDefault(below, 0) >= ZONE_FAILS) {
            stop("Unter der Oberflaeche ist das Graben gesperrt.");
            return;
        }
        if (!descendSafe(at)) {
            shiftColumn(at, false);
            return;
        }
        dig(false, below);
    }

    /** Darf der Block unter {@code at} weg? Darunter muss fester Boden sein (sonst Hoehle), nirgends Fluessigkeit. */
    private boolean descendSafe(BlockPos at) {
        BlockPos b = at.down(), land = b.down();
        BlockState bs = mc.world.getBlockState(b), ls = mc.world.getBlockState(land);
        // Unter Wasser (gefluteter Schacht) ist Wasser normal - Lava nie
        if (wetShaft) {
            if (lava(b) || bs.getHardness(mc.world, b) < 0) return false;
            if (lava(land) || !ls.getFluidState().isEmpty() || ls.getCollisionShape(mc.world, land).isEmpty()) return false;
            for (Direction d : HORIZONTAL) if (lava(b.offset(d))) return false;
            return true;
        }
        if (!bs.getFluidState().isEmpty() || bs.getHardness(mc.world, b) < 0) return false;
        for (Direction d : HORIZONTAL) {
            if (!mc.world.getBlockState(b.offset(d)).getFluidState().isEmpty()) return false;
        }
        // Darunter trockene Hoehle: bis MAX_DROP Bloecke tief fallen ist ok (kein Fallschaden), aber nicht unter die Tunnelhoehe
        int drop = 1;
        while (ls.getCollisionShape(mc.world, land).isEmpty() && ls.getFluidState().isEmpty() && drop < MAX_DROP) {
            for (Direction d : HORIZONTAL) if (lava(land.offset(d))) return false;
            land = land.down();
            ls = mc.world.getBlockState(land);
            drop++;
        }
        if (!ls.getFluidState().isEmpty() || ls.getCollisionShape(mc.world, land).isEmpty() || hurts(ls)) return false;
        return land.getY() + 1 >= laneY;
    }

    private void finishCrossing(BlockPos at) {
        state = State.MINE;
        route.clear();
        entry = null;
        detourStand = null;
        lastDetourSide = null;
        borderAlong = null;
        dug.add(at);
        dug.add(at.up());
        lastFeet = at;
        stuck = 0;
        info("Wieder auf Hoehe %d - grabe weiter.", laneY);
    }

    /**
     * Saeule versetzen: im Umkreis von {@link #SHIFT_RADIUS} Feldern auf derselben Hoehe die naechste
     * Stelle suchen, an der es sicher weitergeht - hoch: 2 Bloecke darueber kein Kies/Sand, nie Richtung
     * Grenze; runter: fester Boden darunter, nie zurueck. Der Weg dorthin wird 2 hoch frei gegraben.
     */
    private void shiftColumn(BlockPos at, boolean up) {
        String fail = up ? "Kein sicherer Weg nach oben (Kies/Sand oder Fluessigkeit ringsum)." : "Kein sicherer Weg nach unten (Hoehle oder Fluessigkeit ringsum).";
        if (++shifts > MAX_SHIFTS) {
            stop(fail);
            return;
        }
        Direction left = dir.rotateYCounterclockwise(), right = dir.rotateYClockwise();
        Direction[] order = up ? new Direction[] {dir.getOpposite(), left, right, dir} : new Direction[] {dir, left, right, dir.getOpposite()};
        int startA = along(at), startP = lateral(at);
        Map<BlockPos, BlockPos> parent = new HashMap<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        parent.put(at, at);
        queue.add(at);
        BlockPos goal = null;
        while (!queue.isEmpty()) {
            BlockPos c = queue.poll();
            if (!c.equals(at) && (up ? climbSafe(c) : descendSafe(c))) {
                goal = c;
                break;
            }
            for (Direction d : order) {
                BlockPos n = c.offset(d);
                if (parent.containsKey(n)) continue;
                if (Math.abs(along(n) - startA) > SHIFT_RADIUS || Math.abs(lateral(n) - startP) > SHIFT_RADIUS) continue;
                if (up ? along(n) >= zoneAlong : along(n) < startA) continue; // hoch nie in die Zone, runter nie zurueck
                if (!shiftSafe(n)) continue;
                parent.put(n, c);
                queue.add(n);
            }
        }
        if (goal == null) {
            // Ringsum Sand/Kies oder Wasser darueber (Wueste, Ozean): nicht aufgeben, sondern hier durchgraben
            if (up && !drainUp) {
                drainUp = true;
                info("Ringsum Sand/Kies oder Wasser ueber dir - grabe mich hier durch (nachrutschenden Sand grabe ich weg, Wasser durchschwimme ich).");
                return;
            }
            stop(fail);
            return;
        }
        route.clear();
        for (BlockPos c = goal; !c.equals(at); c = parent.get(c)) route.addFirst(c);
        shaft = goal;
        opening = null;
        info("%s: Saeule um %s versetzt.", up ? "Hochbauen" : "Runtergraben", route.size() == 1 ? "1 Feld" : route.size() + " Felder");
    }

    /** Versetzen: Weg Feld fuer Feld 2 hoch frei graben und hinein. @return true, solange unterwegs */
    private boolean followShift(BlockPos me) {
        while (!route.isEmpty() && reached(route.peekFirst())) route.removeFirst();
        if (route.isEmpty()) return false;
        BlockPos t = route.peekFirst();
        BlockPos at = new BlockPos(t.getX(), me.getY(), t.getZ());
        if (!dig(false, at.up(), at)) walkTo(at);
        return true;
    }

    /** Hier laesst sich hochbauen: 2 hoch hinein und auch ueber der naechsten Decke kein Kies/Sand. */
    private boolean climbSafe(BlockPos n) {
        return shiftSafe(n) && !(mc.world.getBlockState(n.up(3)).getBlock() instanceof FallingBlock);
    }

    /** Kann man hier 2 hoch hineingraben und stehen - ohne Fluessigkeit, ohne nachrutschenden Kies/Sand? */
    private boolean shiftSafe(BlockPos n) {
        for (BlockPos c : new BlockPos[] {n, n.up()}) {
            BlockState s = mc.world.getBlockState(c);
            if (!s.getFluidState().isEmpty() || s.getHardness(mc.world, c) < 0 || fails.getOrDefault(c, 0) >= ZONE_FAILS) return false;
            for (Direction d : HORIZONTAL) {
                if (!mc.world.getBlockState(c.offset(d)).getFluidState().isEmpty()) return false;
            }
        }
        BlockState above = mc.world.getBlockState(n.up(2));
        if (above.getBlock() instanceof FallingBlock || !above.getFluidState().isEmpty()) return false;
        BlockState floor = mc.world.getBlockState(n.down());
        return floor.getFluidState().isEmpty() && !floor.getCollisionShape(mc.world, n.down()).isEmpty();
    }

    /** Haengt das Hoch-/Runtergraben seit 30 s auf derselben Hoehe? Dann aufhoeren. */
    private boolean idle(ClientPlayerEntity p) {
        int y = p.getBlockPos().getY();
        if (y != idleY) {
            idleY = y;
            idleTicks = 0;
            return false;
        }
        if (++idleTicks > CROSS_IDLE) {
            stop("Kommt seit 30 s nicht weiter.");
            return true;
        }
        return false;
    }

    /**
     * Server-Wechsel (Ladescreen) beim Ueberqueren: hier war die Grenze. Dahinter ist die Sperrzone
     * vermutlich so breit wie davor - so weit wird oben noch gelaufen.
     */
    private void onTransfer(Vec3d pos) {
        State s = state == State.EAT || state == State.REPAIR ? afterBreak : state;
        if (s != State.SURFACE || borderAlong != null || pos == null) return;
        borderAlong = along(BlockPos.ofFloored(pos));
        int width = MathHelper.clamp(borderAlong - zoneAlong, 4, 64);
        descendAlong = borderAlong + width + 1;
        route.clear();
        surfaceStuck = 0;
        noPath = 0;
        transferWait = TRANSFER_WAIT;
        surfaceBlocked.clear(); // andere Welt
        clearLeaf = null;
        info("Ueber die Grenze - nach %d Bloecken geht es wieder runter.", width + 1);
    }

    private boolean passable(BlockPos pos) {
        return mc.world.getBlockState(pos).getCollisionShape(mc.world, pos).isEmpty();
    }

    private boolean dry(BlockPos pos) {
        return mc.world.getBlockState(pos).getFluidState().isEmpty();
    }

    // ------------------------------------------------------------------ Spitzhacke

    private static boolean isPickaxe(ItemStack s) {
        return !s.isEmpty() && s.isIn(ItemTags.PICKAXES);
    }

    private static double durability(ItemStack s) {
        return s.isDamageable() ? 1 - s.getDamage() / (double) s.getMaxDamage() : 1;
    }

    /** Beste Spitzhacke, die noch ueber der Reparaturgrenze liegt (oder, falls keine, irgendeine ueber 3 %). */
    private int bestPickaxe(boolean allowLow) {
        int best = -1;
        double bestScore = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!isPickaxe(s)) continue;
            double d = durability(s);
            if (d < (allowLow ? 0.03 : repairAt.get() / 100.0)) continue;
            double score = s.getItem() == Items.NETHERITE_PICKAXE ? 5 : s.getItem() == Items.DIAMOND_PICKAXE ? 4 : s.getItem() == Items.IRON_PICKAXE ? 3 : 1;
            score += d * 0.5;
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    /**
     * Kies, Sand, Erde mit der Schaufel, falls eine da ist (viel schneller - wichtig, wenn Kies
     * nachrutscht), sonst die Spitzhacke. Aus dem Inventar holen nur im Stehen, nicht im Tunnel-Lauf.
     */
    private boolean selectTool(BlockState s) {
        if (s.isIn(BlockTags.SHOVEL_MINEABLE)) {
            int shovel = -1;
            for (int i = 0; i < (state == State.MINE ? 9 : 36) && shovel < 0; i++) {
                if (mc.player.getInventory().getStack(i).isIn(ItemTags.SHOVELS)) shovel = i;
            }
            if (shovel >= 9) {
                int spare = mc.player.getInventory().getSelectedSlot() == 8 ? 7 : 8;
                InvUtils.move().from(shovel).toHotbar(spare);
                shovel = spare;
            }
            if (shovel >= 0) {
                mc.player.getInventory().setSelectedSlot(shovel);
                return true;
            }
        }
        return selectPickaxe();
    }

    private boolean selectPickaxe() {
        int slot = bestPickaxe(false);
        if (slot < 0) slot = bestPickaxe(true);
        if (slot < 0) return false;
        if (slot >= 9) {
            int hotbar = mc.player.getInventory().getSelectedSlot();
            InvUtils.move().from(slot).toHotbar(hotbar);
            slot = hotbar;
        }
        mc.player.getInventory().setSelectedSlot(slot);
        return true;
    }

    private boolean needsRepair() {
        if (!repairCommand.get().isBlank()) {
            ItemStack held = mc.player.getMainHandStack();
            if (!isPickaxe(held) || durability(held) >= repairAt.get() / 100.0) return false;
            // Eine andere gute Spitzhacke? Dann einfach die nehmen
            if (bestPickaxe(false) >= 0) return false;
            return canRepair(held);
        }
        return mendingLowPick() >= 0 && findXp() >= 0;
    }

    /**
     * Die Spitzhacke, die repariert werden muss: mit Reparatur-Verzauberung, unter repair-at, und es gibt keine
     * andere gute. Gesucht im ganzen Inventar samt Nebenhand - nicht nur in der Hand.
     * @return Inventarplatz oder -1
     */
    private int mendingLowPick() {
        if (bestPickaxe(false) >= 0) return -1;
        int best = -1;
        double lowest = 2;
        for (int i = 0; i <= KitEntry.OFFHAND; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!isPickaxe(s) || durability(s) >= repairAt.get() / 100.0 || !hasMending(s)) continue;
            if (durability(s) < lowest) {
                lowest = durability(s);
                best = i;
            }
        }
        return best;
    }

    private static boolean hasMending(ItemStack s) {
        return s.getEnchantments().getEnchantmentEntries().stream().anyMatch(e -> e.getKey().matchesKey(Enchantments.MENDING));
    }

    /**
     * Ein Totem im Inventar, die Nebenhand leer: hinein damit (wie Taste F, ohne Inventarklick). Belegte
     * Nebenhand wird nie ueberschrieben. Danach kurz warten, bis der Server getauscht hat.
     * @return true, wenn gerade getauscht wird
     */
    private boolean equipTotem() {
        if (totemWait > 0) {
            totemWait--;
            return true;
        }
        if (!mc.player.getOffHandStack().isEmpty()) return false;
        int t = -1;
        for (int i = 0; i < 36 && t < 0; i++) if (mc.player.getInventory().getStack(i).isOf(Items.TOTEM_OF_UNDYING)) t = i;
        if (t < 0) return false;
        mc.interactionManager.cancelBlockBreaking();
        if (t >= 9) {
            int spare = mc.player.getInventory().getSelectedSlot() == 8 ? 7 : 8;
            InvUtils.move().from(t).toHotbar(spare);
            t = spare;
        }
        mc.player.getInventory().setSelectedSlot(t);
        swapHands();
        totemWait = 4;
        info("Totem in die Nebenhand.");
        return true;
    }

    /** Taste F: Hand und Nebenhand tauschen (wie Vanilla, ohne Inventar-Klick). */
    private void swapHands() {
        ((IClientPlayerInteractionManager) mc.interactionManager).coconut$syncSelected();
        mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
    }

    private boolean canRepair(ItemStack pick) {
        if (!repairCommand.get().isBlank()) return commandCooldown == 0;
        boolean mending = pick.getEnchantments().getEnchantmentEntries().stream().anyMatch(e -> e.getKey().matchesKey(Enchantments.MENDING));
        return mending && findXp() >= 0;
    }

    private int findXp() {
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isOf(Items.EXPERIENCE_BOTTLE)) return i;
        return -1;
    }

    private void startRepair() {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        if (!repairCommand.get().isBlank()) {
            String cmd = repairCommand.get().trim();
            if (cmd.startsWith("/")) cmd = cmd.substring(1);
            mc.getNetworkHandler().sendChatCommand(cmd);
            commandCooldown = COMMAND_COOLDOWN;
            info("Spitzhacke: /%s", cmd);
            return;
        }
        info("Repariere die Spitzhacke mit Erfahrungsflaschen (Spitzhacke in der Nebenhand).");
        afterBreak = state;
        state = State.REPAIR;
        timer = REPAIR_TIMEOUT;
        // Spitzhacke in die Nebenhand: dann bleiben die Flaschen in der Hand, die Erfahrung repariert sie trotzdem
        repairSwapSlot = -1;
        swapStage = 0;
        xpEmptyTold = false;
        int pick = mendingLowPick();
        if (pick >= 0 && pick != KitEntry.OFFHAND) {
            if (pick >= 9) {
                int spare = mc.player.getInventory().getSelectedSlot() == 8 ? 7 : 8;
                InvUtils.move().from(pick).toHotbar(spare);
                pick = spare;
            }
            mc.player.getInventory().setSelectedSlot(pick);
            swapHands();
            repairSwapSlot = pick;
            swapStage = 4; // kurz warten, bis der Server getauscht hat
        }
    }

    /**
     * Nach unten schauen und Flaschen werfen. Die Spitzhacke liegt dabei in der Nebenhand (die Erfahrung repariert
     * sie dort); klappte der Tausch nicht, bleibt sie in der Hand und es wird fuer jeden Wurf kurz gewechselt.
     */
    private void repairTick() {
        if (swapStage > 0) {
            swapStage--;
            return;
        }
        boolean inOffhand = isPickaxe(mc.player.getOffHandStack());
        ItemStack pick = inOffhand ? mc.player.getOffHandStack() : mc.player.getMainHandStack();
        int xp = findXp();
        if (!isPickaxe(pick) || durability(pick) >= 0.97 || --timer <= 0 || xp < 0) {
            if (xp < 0 && !xpEmptyTold) {
                xpEmptyTold = true;
                info("Keine Erfahrungsflaschen mehr.");
            }
            // Erst weiter, wenn alle Erfahrung eingesammelt ist: jede Kugel repariert die Spitzhacke, das aendert sie
            // und Minecraft faengt den Block, an dem gerade gegraben wird, von vorn an
            if (xpFlying() && ++orbWait < ORB_WAIT) return;
            orbWait = 0;
            // Spitzhacke zurueck in die Hand (auf ihren alten Platz), die Nebenhand bekommt wieder, was vorher drin war
            if (repairSwapSlot >= 0) {
                mc.player.getInventory().setSelectedSlot(repairSwapSlot);
                swapHands();
                repairSwapSlot = -1;
                swapStage = 4;
                return;
            }
            state = afterBreak;
            return;
        }
        int keep = inOffhand ? repairSwapSlot : mc.player.getInventory().getSelectedSlot();
        if (xp >= 9) {
            int spare = 8;
            while (spare == keep || spare == mc.player.getInventory().getSelectedSlot() && !inOffhand) spare--;
            InvUtils.move().from(xp).toHotbar(spare);
            xp = spare;
        }
        head.pitch(90);
        if (mc.player.getPitch() >= 80 && timer % 2 == 0) {
            int before = mc.player.getInventory().getSelectedSlot();
            mc.player.getInventory().setSelectedSlot(xp);
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            if (!inOffhand) mc.player.getInventory().setSelectedSlot(before);
        }
    }

    /** Fliegen noch Flaschen oder liegen Erfahrungskugeln in der Naehe? */
    private boolean xpFlying() {
        var box = mc.player.getBoundingBox().expand(8);
        return !mc.world.getEntitiesByClass(ExperienceOrbEntity.class, box, e -> true).isEmpty()
            || !mc.world.getEntitiesByClass(ExperienceBottleEntity.class, box, e -> true).isEmpty();
    }

    // ------------------------------------------------------------------ Essen

    private boolean needsFood() {
        return hungry() && findFood() >= 0;
    }

    /** Hungrig - oder beim Warten aufs Leben nicht ganz satt (geheilt wird erst ab 18). */
    private boolean hungry() {
        int food = mc.player.getHungerManager().getFoodLevel();
        return food <= eatAt.get() || healWait && food < 20;
    }

    private static boolean goodFood(ItemStack s) {
        if (s.isEmpty() || s.get(DataComponentTypes.FOOD) == null) return false;
        return !s.isOf(Items.ROTTEN_FLESH) && !s.isOf(Items.SPIDER_EYE) && !s.isOf(Items.POISONOUS_POTATO) && !s.isOf(Items.PUFFERFISH)
            && !s.isOf(Items.CHICKEN) && !s.isOf(Items.SUSPICIOUS_STEW) && !s.isOf(Items.CHORUS_FRUIT)
            && !s.isOf(Items.ENCHANTED_GOLDEN_APPLE) && !s.isOf(Items.GOLDEN_APPLE);
    }

    private int findFood() {
        for (int i = 0; i < 36; i++) if (goodFood(mc.player.getInventory().getStack(i))) return i;
        return -1;
    }

    private void startEating() {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        int food = findFood();
        if (food >= 9) {
            int spare = mc.player.getInventory().getSelectedSlot() == 8 ? 7 : 8;
            InvUtils.move().from(food).toHotbar(spare);
            food = spare;
        }
        mc.player.getInventory().setSelectedSlot(food);
        foodBefore = mc.player.getHungerManager().getFoodLevel();
        timer = EAT_TIMEOUT;
        afterBreak = state;
        state = State.EAT;
    }

    private void eatTick() {
        boolean done = mc.player.getHungerManager().getFoodLevel() > foodBefore || --timer <= 0 || !goodFood(mc.player.getMainHandStack());
        if (done) {
            mc.options.useKey.setPressed(false);
            state = afterBreak;
            return;
        }
        mc.options.useKey.setPressed(true);
        if (!mc.player.isUsingItem()) mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
    }

    // ------------------------------------------------------------------ Nachkauf im /shop

    /** Hungrig und kein Essen mehr dabei? */
    private boolean shopFoodNeeded() {
        return buyInShop.get() && hungry() && findFood() < 0;
    }

    /** Eine Spitzhacke (irgendwo im Inventar) muss repariert werden (Reparatur-Verzauberung, kein Befehl), aber keine Flaschen dabei? */
    private boolean shopXpNeeded() {
        return buyInShop.get() && repairCommand.get().isBlank() && findXp() < 0 && mendingLowPick() >= 0;
    }

    /** Faellig und nicht gerade nach einem Fehlschlag gesperrt? */
    private boolean due(String ware, boolean needed) {
        return needed && needCooldown.getOrDefault(ware, 0) == 0;
    }

    /** Keine Enderperle fuer den Einstieg in den 1x1-Gang? (Beim Kriechen wird keine gebraucht.) */
    private boolean shopPearlNeeded() {
        return buyInShop.get() && crawlMode() && !crawling() && findPearl() < 0;
    }

    /** Keine Spitzhacke mehr (auch keine, die sich reparieren liesse)? */
    private boolean shopPickNeeded() {
        return buyInShop.get() && bestPickaxe(true) < 0 && mendingLowPick() < 0;
    }

    private static boolean shopPick(String key) {
        Item item = itemOf(key);
        return item != null && new ItemStack(item).isIn(ItemTags.PICKAXES);
    }

    /** Was eine Spitzhacke taugt: Haltbarkeit mal Abbautempo. */
    private static double pickWorth(String key) {
        Item item = itemOf(key);
        if (item == null) return 0;
        double speed = item == Items.NETHERITE_PICKAXE ? 9 : item == Items.DIAMOND_PICKAXE ? 8 : item == Items.IRON_PICKAXE ? 6
            : item == Items.GOLDEN_PICKAXE ? 12 : item == Items.STONE_PICKAXE ? 4 : 2;
        return speed * Math.max(1, new ItemStack(item).getMaxDamage());
    }

    /** Kein Totem im Inventar und nicht in der Nebenhand? */
    private boolean shopTotemNeeded() {
        if (!buyInShop.get()) return false;
        for (int i = 0; i <= KitEntry.OFFHAND; i++) if (mc.player.getInventory().getStack(i).isOf(Items.TOTEM_OF_UNDYING)) return false;
        return true;
    }

    private boolean shopNeeded() {
        return due("food", shopFoodNeeded()) || due("xp", shopXpNeeded()) || due("pearl", shopPearlNeeded()) || due("totem", shopTotemNeeded())
            || due("pick", shopPickNeeded());
    }

    private void startShopping() {
        boolean food = due("food", shopFoodNeeded()), xp = due("xp", shopXpNeeded()), pearl = due("pearl", shopPearlNeeded()),
            totem = due("totem", shopTotemNeeded()), pick = due("pick", shopPickNeeded());
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        MacroScreens.closePassive(mc); // der Einkauf braucht ein freies Fenster
        List<KitEntry> kit = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (xp) {
            kit.add(new KitEntry(-1, "minecraft:experience_bottle", SHOP_AMOUNT, XP_MAX_PRICE));
            names.add("Erfahrungsflaschen");
        }
        if (pearl) {
            kit.add(new KitEntry(-1, "minecraft:ender_pearl", PEARL_STOCK, PEARL_MAX_PRICE));
            names.add("Enderperlen");
        }
        if (totem) {
            kit.add(new KitEntry(-1, "minecraft:totem_of_undying", TOTEM_STOCK, TOTEM_MAX_PRICE));
            names.add("Totem");
        }
        List<KitRun.AnyOf> any = new ArrayList<>();
        if (food) {
            any.add(new KitRun.AnyOf("Essen", AutoMiner::shopFood, AutoMiner::foodWorth, SHOP_AMOUNT, FOOD_MAX_PRICE));
            names.add(0, "Essen");
        }
        if (pick) {
            any.add(new KitRun.AnyOf("Spitzhacke", AutoMiner::shopPick, AutoMiner::pickWorth, 1, PICK_MAX_PRICE));
            names.add("Spitzhacke");
        }
        info("Es fehlt: %s - kaufe im /shop nach.", String.join(", ", names));
        afterBreak = state;
        state = State.SHOP;
        shopRun.start(mc, new KitRun.Plan(kit, any, true, false, 0, SHOP_CLICK_DELAY, mc.player.getGameProfile().name(), true));
        if (!shopRun.running()) finishShopping();
    }

    private void finishShopping() {
        state = afterBreak;
        if (shopRun.spent() > 0) info("Im Shop ausgegeben: %s.", Money.format(shopRun.spent()));
        shopCooldown = SHOP_GAP;
        // Was nicht geklappt hat (kein Geld, ausverkauft, Shop anders), erst in 2 min wieder versuchen - nur diese Ware
        List<String> failed = new ArrayList<>();
        if (due("food", shopFoodNeeded())) failed.add("food");
        if (due("xp", shopXpNeeded())) failed.add("xp");
        if (due("pearl", shopPearlNeeded())) failed.add("pearl");
        if (due("totem", shopTotemNeeded())) failed.add("totem");
        if (due("pick", shopPickNeeded())) failed.add("pick");
        for (String w : failed) needCooldown.put(w, SHOP_RETRY);
        if (!failed.isEmpty()) info("Nachkauf hat nicht ganz geklappt - neuer Versuch in 2 min.");
    }

    private void shopSay(String line) {
        info("%s", line.startsWith("Shop") ? line : "Shop: " + line);
    }

    /** Essen aus dem Shop: alles, was er auch isst (kein Gammelfleisch, keine Goldaepfel ...). */
    private static boolean shopFood(String key) {
        Item item = itemOf(key);
        return item != null && goodFood(new ItemStack(item));
    }

    /** Wie satt ein Stueck macht: Hunger + Saettigung. */
    private static double foodWorth(String key) {
        Item item = itemOf(key);
        var food = item == null ? null : item.getComponents().get(DataComponentTypes.FOOD);
        return food == null ? 0 : food.nutrition() + food.saturation();
    }

    private static Item itemOf(String key) {
        Identifier id = Identifier.tryParse(key);
        return id != null && Registries.ITEM.containsId(id) ? Registries.ITEM.get(id) : null;
    }

    // ------------------------------------------------------------------ Verkauf per /sell

    private int freeSlots() {
        int n = 0;
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    /** So viele freie Plaetze braucht der anstehende Nachkauf (einer Reserve, weil der Shop beim Kaufen umraeumt). */
    private int shopSlotsNeeded() {
        int n = 1;
        if (shopFoodNeeded()) n++;
        if (shopXpNeeded()) n++;
        if (shopPearlNeeded()) n++;
        if (shopTotemNeeded()) n += TOTEM_STOCK;
        return n;
    }

    /** Inventar voll (Drops blieben liegen) oder fuer den faelligen Nachkauf zu wenig frei? */
    private boolean needsRoom() {
        int free = freeSlots();
        return free == 0 || (buyInShop.get() && shopCooldown == 0 && shopNeeded() && free < shopSlotsNeeded());
    }

    private boolean hasSellable() {
        PlayerInventory inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) if (sellable(inv, i)) return true;
        return false;
    }

    /**
     * Darf der Stapel auf Platz {@code i} per /sell weg? Nein bei: gehaltenem Platz, Werkzeug/Waffe (alles mit Haltbarkeit),
     * Ruestung und Anziehbarem, Essen, Erfahrungsflaschen, Perlen, Totems, Fackeln, Eimern, Shulkerkisten, Verzaubertem,
     * Umbenanntem, dem groessten Stapel Baublock (Hochbauen an der Grenze) und dem, was /sell schon einmal nicht nahm.
     */
    private boolean sellable(PlayerInventory inv, int i) {
        ItemStack s = inv.getStack(i);
        if (s.isEmpty() || i == inv.getSelectedSlot() || sellRefused.contains(s.getItem()) || SELL_KEEP.contains(s.getItem())) return false;
        if (s.isDamageable() || s.contains(DataComponentTypes.TOOL) || s.contains(DataComponentTypes.EQUIPPABLE)) return false;
        if (s.get(DataComponentTypes.FOOD) != null || s.hasEnchantments() || s.contains(DataComponentTypes.CUSTOM_NAME)) return false;
        if (net.minecraft.block.Block.getBlockFromItem(s.getItem()) instanceof net.minecraft.block.ShulkerBoxBlock) return false;
        return !BUILD_BLOCKS.contains(s.getItem()) || i != largestBuildStack(inv);
    }

    private static int largestBuildStack(PlayerInventory inv) {
        int best = -1, count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (BUILD_BLOCKS.contains(s.getItem()) && s.getCount() > count) { best = i; count = s.getCount(); }
        }
        return best;
    }

    private void startSelling() {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        info(freeSlots() == 0 ? "Inventar voll - verkaufe Unnoetiges per /sell." : "Zu wenig Platz fuer den Nachkauf - verkaufe Unnoetiges per /sell.");
        afterBreak = state;
        state = State.SELL;
        MacroScreens.closePassive(mc);
        sellRun.start(mc, this::sellable, SELL_CLICK_DELAY);
        if (!sellRun.running()) finishSelling();
    }

    private void finishSelling() {
        state = afterBreak;
        if (sellRun.noWindow()) {
            sellCooldown = SELL_RETRY;
            info("/sell oeffnet kein Fenster - neuer Versuch in 5 min.");
            return;
        }
        sellRefused.addAll(sellRun.refused());
        sellCooldown = SELL_GAP;
        if (sellRun.sold() > 0) {
            info("Per /sell verkauft: %d Teile.", sellRun.sold());
            shopCooldown = 0; // jetzt mit Platz und Geld gleich nochmal nachkaufen
            needCooldown.clear();
        } else {
            info("/sell hat nichts genommen.");
        }
    }

    // ------------------------------------------------------------------ Spieler-Melder

    /** @return true, wenn ausgeloggt wurde */
    private boolean checkPlayers() {
        List<String> found = new ArrayList<>();
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p == mc.player || p.getUuid().equals(mc.player.getUuid())) continue;
            found.add(p.getGameProfile().name());
        }
        if (found.isEmpty()) return false;

        String account = mc.getSession().getUsername();
        String names = String.join(", ", found);
        sendWebhook(names + " found by " + account);
        releaseKeys();
        mc.interactionManager.cancelBlockBreaking();
        toggle();
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().getConnection().disconnect(Text.literal("Auto Miner: " + names + " gefunden - ausgeloggt."));
        }
        return true;
    }

    private void sendWebhook(String message) {
        String url = webhook.get().trim();
        if (url.isEmpty()) return;
        String json = "{\"content\":\"" + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
            HTTP.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        } catch (IllegalArgumentException e) {
            warning("Webhook-URL ungueltig.");
        }
    }

    // ------------------------------------------------------------------ Helfer

    /**
     * Ein Problem, bei dem es frueher aufhoerte - jetzt geht es anders weiter (Nutzerwunsch: nie stoppen):
     * <ul>
     *   <li>Runtergraben (Wasser-/Hoehle darunter, gesperrt): auf der aktuellen Hoehe weitergraben.</li>
     *   <li>Hochbauen/oben (kein Weg, keine Bloecke): die Grenze lassen, wieder runter und 90 Grad gedreht weiter.</li>
     *   <li>Im Tunnel (kein Weg, festgefahren, gefallen, Einstieg): hier neu anfangen, 90 Grad gedreht. Nach
     *       wiederholten Einstiegsproblemen 2 hoch statt 1x1 (braucht keine Perle).</li>
     * </ul>
     * Viele Probleme kurz hintereinander: erst eine Minute warten.
     */
    private void stop(String why) {
        releaseKeys();
        mc.interactionManager.cancelBlockBreaking();
        breaking = null;
        retryPause = 0;
        route.clear();
        long now = System.nanoTime();
        if (now - lastRecover > RECOVER_WINDOW_NS) recoveries = 0;
        lastRecover = now;
        recoveries++;
        BlockPos feet = mc.player.getBlockPos();
        Direction turned = dir == null ? mc.player.getHorizontalFacing() : dir.rotateYClockwise();
        switch (state == State.EAT || state == State.REPAIR || state == State.SHOP || state == State.SELL ? afterBreak : state) {
            case DESCEND -> {
                warning("%s - grabe auf Hoehe %d weiter.", why, feet.getY());
                laneY = feet.getY();
                diving = false;
                wetShaft = false;
                airBreak = false;
                finishCrossing(feet);
            }
            case ASCEND -> {
                warning("%s - lasse die Grenze, grabe wieder runter und dann nach %s.", why, dirName(turned));
                dir = turned;
                drainUp = false;
                pillarBase = null;
                startDescent(feet);
            }
            case SURFACE -> {
                warning("%s - grabe hier wieder runter und dann nach %s.", why, dirName(turned));
                dir = turned;
                descendAlong = Integer.MIN_VALUE;
                surfaceStuck = 0;
                noPath = 0;
            }
            default -> {
                if (crawlMode() && recoveries >= 3) {
                    noCrawl = true;
                    info("Mehrmals Probleme mit dem 1x1-Einstieg - grabe vorerst 2 hoch.");
                }
                warning("%s - fange hier neu an, nach %s.", why, dirName(turned));
                initRun(turned);
            }
        }
        settleTicks = recoveries >= RECOVER_PAUSE_AFTER ? RECOVER_PAUSE : RECOVER_SETTLE;
        if (settleTicks == RECOVER_PAUSE) info("Viele Probleme hintereinander - warte eine Minute.");
    }

    /** 1x1-Kriechgang - ausser er musste nach Einstiegsproblemen auf 2 hoch ausweichen. */
    private boolean crawlMode() {
        return crawl.get() && !noCrawl;
    }

    private static String dirName(Direction d) {
        return switch (d) {
            case NORTH -> "Norden";
            case SOUTH -> "Sueden";
            case EAST -> "Osten";
            default -> "Westen";
        };
    }

    @Override
    public String getInfoString() {
        if (dir == null) return null;
        return dirName(dir) + " y" + laneY + (crossing() ? " (Grenze)" : "");
    }
}

package coconut.modules.macros;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.market.BuyOrder;
import coconut.iface.IClientPlayerInteractionManager;
import coconut.market.GuiParser;
import coconut.market.KitEntry;
import coconut.market.Money;
import coconut.market.mc.ItemRecognizer;
import coconut.market.mc.KitRun;
import coconut.util.player.SlotUtils;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.modules.combat.AutoTotem;
import coconut.modules.player.DurabilityGuard;
import coconut.modules.render.AncientSpotFinder;
import coconut.util.entity.EntityUtils;
import coconut.util.player.AreaPickaxe;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.StringSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.player.InvUtils;
import coconut.util.player.MacroScreens;
import coconut.util.player.SmoothLook;
import coconut.util.misc.Reconnector;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.SnowBlock;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.projectile.thrown.ExperienceBottleEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import net.minecraft.network.packet.s2c.play.GameMessageS2CPacket;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.Heightmap;

/**
 * Farmt Sand (HugoSMP): per {@code /rtp} in die normale Welt, dort im kleinen Umkreis nach Sand
 * schauen - ist zu wenig da, gleich das naechste {@code /rtp}. Sonst baut er den Sand mit der
 * Schaufel ab wie ein Spieler (weicher Kopf, Abbauen erst mit dem Fadenkreuz auf dem Block), laeuft
 * zu den naechsten Bloecken und sammelt die Drops ein. Ist das Inventar voll, liefert er den Sand per
 * {@code /order sand} an die Order, die am meisten pro Stueck zahlt ("Ganzes Inventar liefern") - nur echter Sand,
 * verdaechtiger Sand und andere Sorten in der Suche werden uebersprungen.
 *
 * <p>Isst von selbst und repariert die Schaufel (Reparatur-Verzauberung + Erfahrungsflaschen, Schaufel dafuer in der
 * Nebenhand). Fehlt Essen, fehlen Flaschen oder gibt es keine Schaufel mehr, kauft er im {@code /shop} nach (wie der
 * Kit-Einkauf, {@link KitRun}).
 *
 * <p>Wasser: Sand, an dem Wasser liegt (auch weiter oben im Stapel, der nachrutscht), baut er nicht ab -
 * sonst laeuft das Wasser in die Grube, und er steht schwimmend in einer Gegend, die er nicht mehr
 * versteht. Er laeuft auch nie durch Wasser; faellt er doch hinein, schwimmt er hoch und sucht neu,
 * und haengt er zu lange darin, geht es per {@code /rtp} weiter.
 *
 * <p>Nie abgebaut: Sand unter den eigenen Fuessen oder ueber dem Kopf (Fallsand erstickt). Bloecke, die
 * der Server zuruecksetzt (geschuetztes Gebiet), werden gemieden; kommen davon zu viele, geht es per
 * {@code /rtp} woanders hin. Der Server-Wechsel beim {@code /rtp} und ein Reconnect halten ihn nicht
 * auf - er bleibt an, bis du ihn ausschaltest.
 *
 * <p>Debris: per {@code /rtp} in den Nether, dort ein Tunnel auf {@code debris-y} ({@link DebrisTunnel}) - nur
 * Debris, das der Anti-ESP echt zeigt, wird abgebaut; voll per {@code /order ancient debris}.
 */
public class Farmer extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgDiagnostics = settings.createGroup("Diagnose", false);

    private final Setting<Boolean> diagnosticsEnabled = sgDiagnostics.add(new BoolSetting.Builder()
        .name("diagnose-aufnahme")
        .description("Schreibt einen lokalen Ancient-Farmer-Lauf nach coconut/diagnostics.")
        .defaultValue(false).visible(this::isAncient).build());

    private final Setting<Boolean> diagnosticsMovement = sgDiagnostics.add(new BoolSetting.Builder()
        .name("diagnose-bewegung-und-blick")
        .description("Erfasst Bewegungsabsicht, tatsächliche Bewegung, Blickrichtung und Festhänger.")
        .defaultValue(true).visible(() -> isAncient() && diagnosticsEnabled.get()).build());

    private final Setting<Boolean> diagnosticsCoordinates = sgDiagnostics.add(new BoolSetting.Builder()
        .name("diagnose-koordinaten")
        .description("Fügt die eigenen Stand- und Zielkoordinaten zur Diagnose hinzu.")
        .defaultValue(false).visible(() -> isAncient() && diagnosticsEnabled.get()).build());

    /** Was gefarmt wird. Holz = Eiche, Fichte und Schwarzeiche zusammen. */
    public enum Crop { Sand, Holz }

    public enum PickaxeMode {
        Auto, Normal, Area;
        @Override public String toString() { return this == Area ? "3×3" : name(); }
    }

    private final boolean ancient;
    private long startedFarmingAt;
    private final AncientHarvestRate ancientHarvestRate = new AncientHarvestRate();

    private boolean isAncient() { return ancient; }

    private final Setting<Crop> crop = sgGeneral.add(new EnumSetting.Builder<Crop>()
        .name("farm")
        .description("Sand oder Holz (Eiche, Fichte und Schwarzeiche).")
        .visible(() -> !isAncient())
        .defaultValue(Crop.Sand)
        .build());

    private final Setting<Integer> debrisY = sgGeneral.add(new IntSetting.Builder()
        .name("debris-y")
        .description("Fußhöhe für die parallelen Abbaustreifen im Nether.")
        .defaultValue(15)
        .range(AncientRockSearch.PREFERRED_MIN_Y, AncientRockSearch.PREFERRED_MAX_Y)
        .sliderRange(AncientRockSearch.PREFERRED_MIN_Y, AncientRockSearch.PREFERRED_MAX_Y)
        .visible(this::isAncient)
        .build());

    private final Setting<PickaxeMode> pickaxeMode = sgGeneral.add(new EnumSetting.Builder<PickaxeMode>()
        .name("pickaxe-mode").description("Auto wählt nach Tempo. 3×3 nutzt eine normale Ersatzhacke, wenn die Fläche riskant ist.")
        .defaultValue(PickaxeMode.Auto).visible(this::isAncient).build());

    private final Setting<String> areaMarker = sgGeneral.add(new StringSetting.Builder()
        .name("3x3-marker").description("Zusätzlicher Text im Itemnamen oder in der Beschreibung. 3×3 wird automatisch erkannt.")
        .defaultValue("").visible(this::isAncient).build());

    private final Setting<Integer> debrisRadius = sgGeneral.add(new IntSetting.Builder()
        .name("debris-radius").description("Suchradius für aufgedecktes Ancient Debris in alle Richtungen.")
        .defaultValue(DebrisTunnel.MAX_ORE_RADIUS).range(8, DebrisTunnel.MAX_ORE_RADIUS)
        .sliderRange(8, DebrisTunnel.MAX_ORE_RADIUS).visible(this::isAncient).build());

    private final Setting<Integer> spotDetour = sgGeneral.add(new IntSetting.Builder()
        .name("spot-detour").description("Wie weit der Farmer direkt zu einem Finder-Kasten geht. Graben kostet mehr als Laufen. 0 = aus.")
        .defaultValue(64).range(0, 120).sliderRange(0, 120).visible(this::isAncient).build());

    private final Setting<Integer> minimumNearbySpots = sgGeneral.add(new IntSetting.Builder()
        .name("min-nearby-spots").description("Wie viele Finder-Kästen auf Y14–16 im Umkreis von 48 Blöcken eine neue Gegend braucht. 0 = aus.")
        .defaultValue(AncientSpotSurvey.DEFAULT_MINIMUM).range(0, 12).sliderRange(0, 12).visible(() -> isAncient() && spotBudget() > 0).build());

    private final Setting<Integer> ancientSellAt = sgGeneral.add(new IntSetting.Builder()
        .name("sell-debris-at").description("Ab dieser Menge per /order liefern. 0 = erst bei vollem Inventar.")
        .defaultValue(10).range(0, 256).sliderRange(0, 128).visible(this::isAncient).build());

    private final Setting<Integer> radius = sgGeneral.add(new IntSetting.Builder()
        .name("radius")
        .description("So weit (Bloecke) sucht er Sand und laeuft fuer den Abbau - auch auf Duenen und Haengen ueber oder unter ihm.")
        .defaultValue(64)
        .visible(() -> !isAncient())
        .range(8, 64)
        .sliderRange(8, 64)
        .build());

    private final Setting<Integer> minSand = sgGeneral.add(new IntSetting.Builder()
        .name("min-sand")
        .description("Weniger sicherer Sand im Umkreis: gar nicht erst anfangen, gleich das naechste /rtp.")
        .defaultValue(1000)
        .range(1, Integer.MAX_VALUE)
        .sliderRange(1, 1000)
        .visible(() -> !isAncient())
        .build());

    private final Setting<Integer> spotMin = sgGeneral.add(new IntSetting.Builder()
        .name("sand-per-3min")
        .description("Sand/Holz: so viel muss an einer Stelle alle 3 Minuten reinkommen - sonst /rtp zur naechsten. 0 = aus.")
        .defaultValue(64)
        .range(0, Integer.MAX_VALUE)
        .sliderRange(0, 640)
        .visible(() -> !isAncient())
        .build());

    private final Setting<Integer> repairAt = sgGeneral.add(new IntSetting.Builder()
        .name("repair-at")
        .description("Werkzeug mit Reparatur-Verzauberung bei dieser verbleibenden Haltbarkeit in Prozent reparieren.")
        .defaultValue(20)
        .range(1, 90)
        .sliderRange(1, 90)
        .build());

    private final Setting<Boolean> buyInShop = sgGeneral.add(new BoolSetting.Builder()
        .name("buy-in-shop")
        .description("Fehlende Vorräte im /shop nachkaufen. Ancient Farmer hat eine eigene Einstellung für Erfahrungsflaschen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> buyRepairXp = sgGeneral.add(new BoolSetting.Builder()
        .name("buy-xp-for-repair")
        .description("Bei einer reparaturbedürftigen Spitzhacke mit Reparatur-Verzauberung fehlende Erfahrungsflaschen im /shop kaufen.")
        .defaultValue(true).visible(this::isAncient).build());

    private final Setting<Boolean> buyTotems = sgGeneral.add(new BoolSetting.Builder()
        .name("buy-totems")
        .description("Fehlende Totems unabhängig vom Einkauf anderer Vorräte nachkaufen.")
        .defaultValue(true).visible(this::isAncient).build());

    private final Setting<Boolean> flee = sgGeneral.add(new BoolSetting.Builder()
        .name("flee")
        .description("Ein anderer Spieler in der Naehe: /spawn, dann per /rtp woanders weiter.")
        .defaultValue(true)
        .build());

    private final Setting<String> shovelPrice = sgGeneral.add(new StringSetting.Builder()
        .name("shovel-price")
        .description("Kein Werkzeug mehr (Schaufel bzw. Axt): im /ah das billigste mit Effizienz V, Reparatur und Haltbarkeit III kaufen - hoechstens fuer so viel (z. B. 500k, 1m).")
        .defaultValue("1m")
        .build());

    /**
     * Eine Farm-Sorte: welche Bloecke/Items, Werkzeug (Tag, Name, /ah-Suche, erlaubte Sorten im /ah), ab wie vielen
     * zusammenhaengenden Bloecken sich ein Fleck lohnt, wie tief unter der Oberflaeche gesucht wird, ob in Bahnen
     * abgetragen wird (Sand), ob nachrutschender Stapel nicht an Wasser darf (Sand), und Baeume (Holz): durch Laub
     * sehen und es weghauen, Stamm auch direkt ueber sich abbauen. {@code nether}: im Nether per Tunnel ({@link DebrisTunnel}).
     */
    private record Kind(String unit, Set<Block> blocks, Set<Item> items, TagKey<Item> tool, String toolName, String ahQuery,
                        List<String> ahTools, int minCluster, int surfaceDepth, boolean lanes, boolean fluidSafe, boolean trees,
                        boolean nether) {}

    private static final Kind SAND = new Kind("Sand", Set.of(Blocks.SAND), Set.of(Items.SAND), ItemTags.SHOVELS, "Schaufel",
        "shovel effi 5 mending unbreaking 3", List.of("minecraft:diamond_shovel#", "minecraft:netherite_shovel#"),
        16, 8, true, true, false, false);
    private static final Kind LOGS = new Kind("Holz", Set.of(Blocks.OAK_LOG, Blocks.SPRUCE_LOG, Blocks.DARK_OAK_LOG),
        Set.of(Items.OAK_LOG, Items.SPRUCE_LOG, Items.DARK_OAK_LOG), ItemTags.AXES, "Axt",
        "axe effi 5 mending unbreaking 3", List.of("minecraft:diamond_axe#", "minecraft:netherite_axe#"),
        1, 24, false, false, true, false);
    private static final Kind DEBRIS = new Kind("Debris", Set.of(Blocks.ANCIENT_DEBRIS), Set.of(Items.ANCIENT_DEBRIS), ItemTags.PICKAXES,
        "Spitzhacke", "pickaxe effi 5 mending unbreaking 3", List.of("minecraft:diamond_pickaxe#", "minecraft:netherite_pickaxe#"),
        1, 0, false, false, false, true);

    private static final int EAT_AT = 14;
    private static final int EAT_TIMEOUT = 80;
    /** So weit hoch/runter vom Standort wird gesucht. */
    private static final int SCAN_UP = 6;
    private static final int SCAN_DOWN = 8;
    /** Reichweite fuer einen Block von einem geplanten Standplatz aus (etwas unter der echten 4.5). */
    private static final double PLAN_REACH = 4.2;
    /** Wegsuche: hoechstens so viele Felder, so tief darf ein Schritt runter gehen (kein Fallschaden). */
    private static final int MAX_NODES = 25000;
    /** Sandsuche: je Saeule so tief unter die Oberflaeche, und so weit um einen herum zusaetzlich alles. */
    private static final int SURFACE_DEPTH = 8;
    private static final int NEAR_SCAN = 6;
    /** Bahn: so weit voraus wird nach Sand geschaut; so weit wird am Ende versetzt (= Bahnbreite). */
    private static final int LANE_AHEAD = 5;
    private static final int LANE_WIDTH = 3;
    /** Wegplanung: so viele naechste Sandbloecke werden durchgerechnet. */
    private static final int PLAN_CANDIDATES = 60;
    private static final int MAX_LANE_TURNS = 4;
    /** So lange (Ticks) darf ein einzelner Block dauern, dann wird er aufgegeben. */
    private static final int TARGET_LIMIT = 60;
    /** Nur zusammenhaengender Sand ab so vielen Bloecken zaehlt - einzelne Bloecke sind den Weg nicht wert. */
    private static final int MIN_CLUSTER = 16;
    /** So lange (Ticks) gilt das gemerkte Ergebnis "grosse Flaeche oder kleiner Fleck". */
    private static final int PATCH_CACHE_TICKS = 40;
    /** Wegsuche: ein Schritt kostet 1, ein Sandblock, der dafuer weg muss, so viel mehr. */
    private static final int DIG_COST = 3;
    /** So weit ist ein anderer Spieler "in der Naehe" (Bloecke); nach /spawn so lange auf den Teleport warten. */
    private static final double PLAYER_RANGE = 64;
    private static final int SPAWN_WAIT = 300;
    /** Ab so vielen Plaetzen Muell: gleich wegwerfen (vor jedem /rtp fliegt ohnehin alles raus). */
    private static final int TRASH_SLOTS = 3;
    /**
     * Debris: so viele Plaetze bleiben immer ganz leer. Der Server zaehlt nur leere Plaetze - ohne sie geht kein
     * /order ("Dein Inventar ist voll"), kein XP-Kauf ("Kein Platz") und damit keine Reparatur, und /rtp klappte
     * auch nicht mehr (2026-12-12: 20 Stapel Netherrack, kein leerer Platz, ein angefangener Debris-Stapel).
     */
    private static final int KEEP_FREE = 3;
    /** Wegwerfen: so steil nach oben (Grad, negativ = hoch), hoechstens so lange darauf warten. */
    private static final float DROP_PITCH = -40;
    private static final int DROP_AIM_TICKS = 30;
    /** So lange (Ticks) nach dem Tod, dann "Wiederbeleben". */
    private static final int DEATH_RESPAWN = 20;
    /** Holz: nach dem letzten Stamm so lange (Ticks) auf landende Drops warten, bevor es zum naechsten Baum geht. */
    private static final int TREE_COLLECT_WAIT = 30;
    /**
     * Waechter: so lange (Ticks) ohne jeden Fortschritt (Position, Phase, Inventar) gilt er als festgehangen und
     * wird zurueckgesetzt - vor Ort, ohne /rtp (es wird hier neu geschaut und weitergemacht).
     */
    private static final int STUCK_TICKS = 1800;
    /**
     * Ancient Farmer, Fortschritts-Waechter: so lange (Ticks, 3 min) ohne echten Fortschritt - nichts geerntet, das
     * Inventar unveraendert und nicht mehr als {@value #PROGRESS_RADIUS} Bloecke weitergekommen - gilt er als haengend,
     * auch wenn er dabei zwischen ein paar Bloecken hin- und herlaeuft (das sieht {@link #STUCK_TICKS} nicht).
     */
    private static final int PROGRESS_TICKS = 3600;
    private static final int PROGRESS_RADIUS = 4;
    /** Haengt er innerhalb dieser Zeit (ms) nach einem Zuruecksetzen wieder: nicht nochmal hier, sondern per /rtp weg. */
    private static final long PROGRESS_REPEAT_MS = 10 * 60_000L;
    /** Nach dem Liefern so lange jedes Server-Menue schliessen, das noch aufgeht (der Server oeffnet die Liste neu). */
    private static final int CLOSE_GUARD = 60;
    /** Drei Totems im Inventar (dazu eins in der Nebenhand): nach einem Ausloesen liegen sofort die naechsten bereit. */
    private static final int TOTEM_STOCK = 3;
    /** Debris: mindestens so viele Totems im Inventar (Nether - Lava, Piglins, Stuerze); fehlen welche, nachkaufen. */
    private static final int DEBRIS_TOTEMS = 15;
    /** Debris: Block ESP nur bis so weit (Bloecke). */
    private static final int DEBRIS_ESP = 20;
    /** So viele Totems in so kurzer Zeit: weg hier (/rtp), bevor das letzte faellt. */
    private static final int POP_LIMIT = 3;
    private static final long POP_WINDOW_MS = 20_000;
    /** Debris-Drops liegen noch: so lange (Ticks) wird ein /rtp aufgeschoben, um sie aufzuheben. */
    private static final int PICKUP_DELAY = 100;
    private static final double TOTEM_MAX_PRICE = 1000;
    private static final int MAX_STEP_DOWN = 3;
    /** Abbauen erst, wenn der Blick so genau auf dem Block ist (Grad) - oder das Fadenkreuz ihn trifft. */
    private static final float AIM_TOLERANCE = 4;
    /** Kommt beim Laufen so lange nicht vom Fleck: Ziel verwerfen. */
    private static final int WALK_STUCK = 40;
    /**
     * So lange (echte Zeit, ms) ohne eingesammelten Sand: anderes Ziel nehmen. Zaehlt immer, auch beim Laufen und
     * Neuplanen - nur auf dem Weg zu weit entferntem Sand nicht, solange er dabei vorankommt.
     */
    private static final long IDLE_MS = 10_000;
    /** So lange ohne Sand/Holz (Zielwechsel zaehlen nicht als Neuanfang): /rtp. */
    private static final long RTP_NO_SAND_MS = 30_000;
    /** Wueste: so viele der 256 Saeulen eines Chunks muessen Sand an der Oberflaeche haben. */
    private static final int DESERT_COLUMNS = 128;
    private static final int VIEW_WAIT = 200;
    /** Sand/Holz: an einer Stelle alle 3 min (Ticks beim Farmen) mindestens sand-per-3min - sonst weiter. */
    private static final int SPOT_TICKS = 3600;
    /** Hochbauen: hoechstens so viele Bloecke, so lange (Ticks). */
    private static final int MAX_CLIMB = 8;
    private static final int CLIMB_TIMEOUT = 400;
    /** Wegsuche: ein Block Hochbauen kostet so viel wie so viele Schritte. */
    private static final int CLIMB_COST = 5;
    /** Damit wird hochgebaut (vor Sand, der beim Farmen ohnehin reichlich da ist). */
    private static final Set<Item> PILLAR_BLOCKS = Set.of(Items.COBBLESTONE, Items.DIRT, Items.STONE, Items.COBBLED_DEEPSLATE,
        Items.NETHERRACK, Items.SANDSTONE, Items.RED_SANDSTONE, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.DEEPSLATE, Items.TUFF);
    /** Im Wasser: so lange schwimmen, dann /rtp. */
    private static final int WATER_LIMIT = 200;
    /** Wie oft ein Block zurueckgesetzt werden darf, bevor er gemieden wird; so viele gemiedene: Gebiet geschuetzt. */
    private static final int BLOCK_FAILS = 2;
    private static final int PROTECTED_LIMIT = 6;
    /** So viele Drops liegen herum: erst einsammeln, dann weiter abbauen. */
    private static final int COLLECT_AT = 6;

    // /rtp
    /** So lange (5 s) auf das /rtp-Menue warten. Es kommt sonst nach 0,2 s (laengstens 1,5 s gemessen). */
    private static final int MENU_TIMEOUT = 100;
    /**
     * Kein /rtp-Menue: nach 15 s neu senden. Ohne Menue kam fast nie ein Teleport (18 von 922 Mal) - auf HugoSMP
     * gehen dann fuer ein Konto oft 5-80 min gar keine Menues auf. Warten bringt nichts, alle 15 s neu versuchen.
     */
    private static final int NO_MENU_GAP = 300;
    /** So viele Menues (/rtp, /order) hintereinander nicht aufgegangen: neu verbinden (hoechstens alle 5 min). */
    private static final int MENU_MISSES_RECONNECT = 3;
    /** HugoSMP: "... weil dein Inventar gerade gespeichert oder geladen wird" - nach 3 s nochmal (303-mal in den Logs). */
    private static final String INVENTORY_BUSY = "gespeichert oder geladen";
    private static final int INVENTORY_BUSY_GAP = 60;
    /**
     * So lange (45 s) nach dem Klick im /rtp-Menue auf den Teleport warten. Gemessen: meist unter 2 s, hoechstens 20 s
     * (813 Teleports); 45 s lassen Luft, falls der Server mal laenger braucht.
     */
    private static final int TELEPORT_TIMEOUT = 900;
    /** /rtp hat keine Abklingzeit: nach einem Fehlschlag nur kurz warten (2 s). */
    private static final int RTP_GAP = 40;
    private static final int MAX_RTP_FAILS = 30;
    /** Wartezeit aus einer Server-Antwort ("noch 18s", "18 Sekunden"); hoechstens so lange (2 min). */
    private static final Pattern WAIT_SECONDS = Pattern.compile("(\\d+)\\s*(?:s\\b|sek|sekunde)", Pattern.CASE_INSENSITIVE);
    private static final int MAX_RTP_WAIT = 2400;
    // Reparieren und Nachkauf
    private static final int REPAIR_TIMEOUT = 400;
    private static final int REPAIR_RETRY = 100;
    private static final int ORB_WAIT = 120;
    private static final int SHOP_AMOUNT = 64;
    private static final double FOOD_MAX_PRICE = 500;
    private static final double XP_MAX_PRICE = 500;
    private static final int SHOP_CLICK_DELAY = 4;
    /** Nachkauf fehlgeschlagen: diese Ware erst nach 2 min wieder; zwischen zwei Shop-Gaengen mindestens 5 s. */
    private static final int SHOP_RETRY = 2400;
    /** XP-Kauf gescheitert, und ohne Reparatur geht keine Spitzhacke mehr: schon nach 30 s wieder. */
    private static final int XP_BLOCKED_RETRY = 600;
    private static final int TOTEM_RETRY = 600;
    private static final int SHOP_GAP = 100;
    /** Keine Schaufel: so oft (Ticks) neu im /ah suchen, bis eine da ist. */
    private static final int SHOVEL_RETRY = 600;
    /** So viele freie Plaetze braucht ein Nachkauf - sonst erst den Sand liefern. */
    private static final int SHOP_ROOM = 3;
    /** So weit muss es gehen, damit es als Teleport zaehlt (ohne Weltwechsel). */
    private static final double TELEPORT_DISTANCE = 64;
    /** Nach dem Teleport so lange stehen, bis die Gegend da ist. */
    private static final int SETTLE_TICKS = 40;
    /** Ankunft nach /rtp hoechstens so lange (5 s) - faellt er oder liegt in Lava, geht es trotzdem weiter (Lava-Flucht). */
    private static final int SETTLE_LIMIT = 100;
    /** /spawn hat nicht teleportiert: so oft nochmal, dann per /rtp weg (die Stelle gilt nie als Spawn). */
    private static final int SPAWN_TRIES = 3;
    /** Ancient: Inventar so lange (ms, 3 min) voll - die Order klappt technisch nicht: /rtp, dort neuer Versuch. */
    private static final long FULL_LIMIT_MS = 180_000;
    /** Ancient: so lange (ms, 5 min) ohne Totem bzw. brauchbares Werkzeug gestanden - Modul haelt mit Meldung an. */
    private static final long MISSING_LIMIT_MS = 300_000;
    /** Heilen am Spawn hoechstens so lange (ms) - ohne Essen geht es danach trotzdem weiter. */
    private static final long HEAL_LIMIT_MS = 60_000;

    // /order
    /** Befehle bei offenem Menue fuehrt HugoSMP nicht aus: erst schliessen, dann so lange warten. */
    private static final int AFTER_CLOSE = 6;
    /** Nach einem neuen Menue so lange warten, bis der Inhalt da ist. */
    private static final int STABLE = 3;
    private static final int ORDER_TIMEOUT = 100;
    private static final int ORDER_PAGES = 3;
    private static final int MAX_DELIVERIES = 8;
    /** Keine Order gefunden (nach mehreren Versuchen): nach 5 s nochmal; nach einem Fehler so lange (30 s). */
    private static final int NO_ORDER_WAIT = 100;
    /** Debris: keine offene Order - erst nach 2 min wieder fragen (C1), bis dahin weiter abbauen statt alle 5 s ins Menue. */
    private static final int NO_ANCIENT_ORDER_WAIT = 2400;
    /** Debris: Totems erst unter so vielen nachkaufen (C2; frueher die Haelfte von 15 = 7). */
    private static final int ANCIENT_TOTEM_REBUY = 4;
    /** So oft wird die Order-Liste neu geoeffnet, bevor "keine Order" gilt (der Inhalt kommt manchmal spaet). */
    private static final int ORDER_LIST_TRIES = 3;
    /** Menue-Fehler beim Liefern: so oft gleich nochmal (nach {@link #ORDER_RETRY_WAIT}), erst dann 30 s Pause. */
    private static final int ORDER_RETRIES = 2;
    private static final int ORDER_RETRY_WAIT = 40;
    /**
     * Unter so viel Leben und gerade von einem Mob/Spieler getroffen (innerhalb {@link #MOB_HIT_MS}): zum Spawn, dort
     * heilen bis {@link #HEALED}. Anderer Schaden (Sand, Ersticken, Fall) zaehlt nicht - da rettet notfalls das Totem.
     */
    private static final float LOW_HEALTH = 8;
    private static final long MOB_HIT_MS = 10_000;
    private static final float HEALED = 18;
    private static final int ORDER_ERROR_WAIT = 600;
    private static final int SLOT_FILTER = 49;
    private static final int SLOT_NEXT = 50;
    private static final int SLOT_CONFIRM = 8;
    private static final Pattern DELIVERED_CHAT = Pattern.compile("G(?:e)?liefer(?:e)?t:\\s*(\\d[\\d.,]*?)\\.?\\s+\\p{L}+:\\s*(\\$?\\d[\\d.,]*\\d|\\$?\\d)", Pattern.CASE_INSENSITIVE);

    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private enum Phase { START, RTP, RTP_MENU, RTP_WAIT, SETTLE, SCAN, FARM, EAT, REPAIR, SHOP, ORDER, SPAWN, DROP }
    private enum OrderStep { CLOSE, LIST, DELIVER_MENU, CONFIRM, RESULT }

    private Phase phase = Phase.START;
    /** Schneller als beim Auto Miner: beim Sand kommt es auf jeden Tick an. */
    private final SmoothLook head = new SmoothLook(0.045, 900);
    /** Debris: Tunnel im Nether - Abbau, Wege und Lava-Schutz unter Tage. */
    private final AncientFarmerTrace diagnostics = new AncientFarmerTrace();
    private final AncientFarmerMotion diagnosticMotion = new AncientFarmerMotion();
    private final DebrisTunnel debris = new DebrisTunnel(new McTunnelEnv(head, stack -> isAreaPickaxe(stack)), diagnostics, new DebrisTunnel.Host() {
        @Override
        public boolean selectTool(BlockPos target, boolean allowArea) {
            boolean ok = equipPickaxe(bestAncientTool(mc.world.getBlockState(target), allowArea));
            // Bleibt das so (keine Spitzhacke greift), haelt die Notbremse nach 5 min an
            long now = System.currentTimeMillis();
            if (ok) toolFailSince = 0;
            else {
                if (toolFailSince == 0 || now - toolFailAt > 30_000) toolFailSince = now;
                toolFailAt = now;
            }
            return ok;
        }

        @Override public int buildSlot() { return pillarSlot(); }

        @Override public boolean areaEnabled() { return pickaxeMode.get() != PickaxeMode.Normal; }

        @Override public int spotDetour() { return spotBudget(); }

        @Override public int minimumNearbySpots() { return minimumNearbySpots.get(); }

        @Override
        public boolean spotSurveyReady() {
            AncientSpotFinder finder = Modules.get(AncientSpotFinder.class);
            return finder != null && finder.surveyReady(mc.world, mc.player.getChunkPos());
        }

        @Override
        public List<Box> spots() {
            AncientSpotFinder finder = Modules.get(AncientSpotFinder.class);
            return finder == null ? List.of() : finder.spots(mc.world);
        }

        @Override
        public void info(String msg) {
            Farmer.this.info("%s", msg);
        }
    });
    /** Von einem Lebewesen getroffen (Paket-Thread setzt, Tick liest); Server-Menue nach dem Liefern noch schliessen. */
    private volatile long entityHitAt;
    /** Muell wird gerade weggeworfen; so lange schon dafuer gezielt; wohin geworfen wird (hinter sich). */
    private boolean dropTrash;
    private int dropAim;
    /** Sorte beim letzten Tick (Wechsel: Merklisten leeren); /order: gerade gelieferte Sorte, die danach. */
    private Crop lastCrop;
    private Item orderItem = Items.SAND;
    private final ArrayDeque<Item> orderQueue = new ArrayDeque<>();
    /** Holz: der Baum, der gerade gefaellt wird (alle seine Stammbloecke); danach erst die Drops, dann der naechste. */
    private Set<BlockPos> tree;
    private boolean collectTree;
    /** Holz: unterste Lage des Baums; schon im Stamm gestanden; untere Bloecke sind von nirgends zu erreichen. */
    private int treeFloor;
    private boolean treeEntered, treeNoBottomPath;
    private int collectTicks;
    /** Waechter: letzter Stand und wie lange er schon gleich ist; Zeitpunkte der letzten Resets. */
    private BlockPos watchPos;
    private Phase watchPhase;
    private int watchInv;
    private int watchTicks;
    /** Fortschritts-Waechter: Bezugspunkt, Stand bei der letzten Bewegung nach vorn, Ticks seitdem, letzter Eingriff. */
    private BlockPos progressAnchor;
    private int progressHarvest;
    private int progressInv;
    private int progressTicks;
    private long progressResetAt;
    private float dropYaw;
    /** Todesbildschirm: so lange schon offen (dann wiederbeleben). */
    private int deathTicks;
    /** Steckt gerade im Block - einmal melden. */
    private boolean buriedTold;
    /** Gemerkt: gehoert der Sandblock zu einer grossen Flaeche? Wird regelmaessig geleert (es wird ja abgebaut). */
    private final Map<BlockPos, Boolean> patchCache = new HashMap<>();
    private int patchCacheAge;
    /** Letzte Server-Antwort (Aktionsleiste/[HugoSMP]) und wann; wann zuletzt /rtp geschickt wurde. */
    private volatile String serverText;
    private volatile long serverTextAt;
    private long rtpSentAt;
    /** Wegen eines Spielers zum Spawn: dort sind immer Spieler - die zaehlen nicht, bis er per /rtp weg ist. */
    private ClientWorld spawnWorld;
    private Vec3d spawnPos;
    /** Nach /spawn: so lange stehen, bis er wirklich da ist (Serverwechsel, Gegend geladen). */
    private int spawnSettle;
    private int spawnTries;
    private int settleTicks;
    /** Seit wann (ms) das Inventar voll ist bzw. Totem/Werkzeug fehlt (0 = nicht); fehlt in diesem Tick etwas? */
    private long fullSince, missingSince, missingSeenAt, toolFailSince, toolFailAt, healSince;
    private String missingWhat, missingLast;
    /** Inventar voll und keine Order: am Spawn warten (dort greift nichts an), nach dem Liefern per /rtp weiter. */
    private boolean waitAtSpawn;
    /** Wohin es nach dem Essen bzw. dem Einkauf zurueckgeht (am Spawn: weiter mit dem Spawn-Ablauf). */
    private Phase eatReturn = Phase.FARM;
    private Phase shopReturn = Phase.FARM;
    private boolean healTold, noShovelSpawnTold;
    /** Auto Totem hat der Farmer eingeschaltet (beim Ausschalten wieder aus). */
    private boolean autoTotemByUs;
    /** Eigene Totem-Pops (Zeitpunkte, Paket-Thread schreibt); wann zuletzt per /rtp angekommen; Aufschub fuers Einsammeln. */
    private final java.util.concurrent.ConcurrentLinkedDeque<Long> pops = new java.util.concurrent.ConcurrentLinkedDeque<>();
    private int pickupDelay;
    private int closeGuard;

    // Ein-/Ausschalten, Reconnect
    private boolean manualOff;
    private boolean resume;
    private int timer;

    // /rtp
    private int rtpFails;
    private int rtpGap;
    /** Menues hintereinander, die nicht aufgingen - ein offenes Menue setzt zurueck. */
    private int menuMisses;
    private ClientWorld rtpWorld;
    private Vec3d rtpPos;

    // Farmen
    private BlockPos target;
    private int breakingTicks;
    /** Ticks am aktuellen Ziel (egal warum es nicht bricht) und von welchem Ziel einmal umgeschwenkt wurde - nie zurueck. */
    private int targetTicks;
    private BlockPos retargetedFrom;
    private final ArrayDeque<BlockPos> path = new ArrayDeque<>();
    /** Das Ziel des Weges: ein Block zum Abbauen (null = ein Drop zum Einsammeln). */
    private BlockPos pathFor;
    private ItemEntity pathItem;
    private final Set<Integer> ignoredItems = new HashSet<>();
    private final Map<BlockPos, Integer> fails = new HashMap<>();
    private final Set<BlockPos> avoid = new HashSet<>();
    /** Selbst abgebaut - taucht der Block wieder auf, ohne dass Sand von oben kam, hat der Server ihn zurueckgesetzt. */
    private final Set<BlockPos> mined = new HashSet<>();
    private int avoidedHere;
    /** Bahn-Richtung; beim Versetzen: noch so viele Schritte, danach diese Richtung. */
    private Direction lane;
    private int shiftSteps;
    private Direction afterShift;
    /** Wendungen hintereinander ohne Abbau oder Schritt - dann lieber einen Weg planen. */
    private int laneTurns;
    private Vec3d lastPos;
    private int walkStuck;
    /** Wann zuletzt Fortschritt war (Sand bekommen, neu angefangen); Weg zu weit entferntem Sand und wo er dabei zuletzt war. */
    private long progressAt;
    /** Wann zuletzt wirklich Sand/Holz kam (oder es frisch losging) - nach 30 s ohne: /rtp. */
    private long sandAt;
    private boolean farWalk;
    private BlockPos farWalkFrom;
    /** Hochbauen: bis zu dieser Fusshoehe (MIN = nicht); nach dem Weg dorthin so hoch; Sprung-Basis; Ticks. */
    private int climbY = Integer.MIN_VALUE;
    private int climbAfterPath = Integer.MIN_VALUE;
    private int climbBase = Integer.MIN_VALUE;
    private int climbTicks;
    private int inWater;
    private int harvested;
    /** Wueste in Sichtweite, zu der er gerade laeuft (null = keine); er ist auf dem Weg dorthin; Wuesten ohne Weg. */
    private BlockPos desertGoal;
    private boolean desertWalk;
    /** Naechster Abstand zur Wueste auf diesem Weg - nur wer naeher kommt, haelt die Uhren an. */
    private double desertBest;
    private long desertCheckAt;
    /** Ticks gewartet, bis die Sichtweite geladen ist (vor der Wuestensuche nach dem Ankommen). */
    private int viewWait;
    private final List<BlockPos> desertFailed = new ArrayList<>();
    /** Ticks an dieser Stelle (nur beim Farmen gezaehlt) und Ernte zu Beginn des Zeitfensters. */
    private int spotTicks, spotHarvest;
    private int lastSandCount;
    private boolean noShovelTold, noFoodTold, xpEmptyTold;
    private int foodBefore;

    // Reparieren (Schaufel in der Nebenhand, Flaschen werfen) und Nachkauf im /shop
    private int repairSwapSlot = -1;
    private int swapStage;
    private int repairSelectedSlot = -1;
    private ItemStack repairTool = ItemStack.EMPTY;
    private ItemStack repairPreviousOffhand = ItemStack.EMPTY;
    private boolean repairConfirmed;
    private boolean repairFinishing;
    private int repairCooldown;
    private Phase repairReturn = Phase.FARM;
    /** Totem gerade in die Nebenhand getauscht: so lange warten. */
    private int totemWait;
    private int orbWait;
    private final KitRun shopRun = new KitRun(this::shopSay, line -> {}, Coconut.FOLDER.resolve("market").resolve("gui"));
    private int shopCooldown;
    private final Map<String, Integer> needCooldown = new HashMap<>();
    /** Totem-Nachkaeufe hintereinander ohne Erfolg (meist kein Geld): die Pause dazwischen waechst. */
    private int totemFails;
    /** Welche Waren beim laufenden Einkauf dran sind. */
    private final Set<String> shopWares = new HashSet<>();

    // /order
    private OrderStep orderStep;
    private int orderWait;
    private int orderCooldown;
    private int lastSync;
    private int stable;
    private int filterClicks;
    private int page;
    private String lastPageSig;
    private int deliveries;
    /** So oft wurde die Order-Liste bei dieser Lieferung schon ohne Treffer geoeffnet. */
    private int listTries;
    private int sandBefore;
    private int sandSeen;
    private int sandQuiet;
    private BuyOrder chosen;
    /** Orders, die bei dieser Lieferung schon voll wurden - fuer den Rest dieser Lieferung ueberspringen. */
    private final Set<String> skipOrders = new HashSet<>();
    private volatile String deliveredChat;
    /** Der Server meldet "Diese Order ist nicht mehr offen" - die gewaehlte Order ueberspringen. */
    private volatile boolean orderClosed;
    /** Schnelle Wiederholungen nach einem Menue-Fehler bei dieser Lieferung. */
    private int orderRetries;
    /** Inhalt des Menues beim letzten Klick - baut der Server im selben Fenster neu auf, zaehlt ein neuer Inhalt. */
    private String clickSig;
    private long earned;

    public Farmer() {
        this(false, "farmer", "Farmt Sand und Holz: /rtp, abbauen und liefern.", "farm", "sand", "auto farm", "holz", "logs", "wood");
    }

    protected Farmer(boolean ancient, String name, String description, String... aliases) {
        super(Categories.Macros, name, description, aliases);
        this.ancient = ancient;
    }

    public static Farmer activeFarmer() {
        Farmer ancient = Modules.get(AncientFarmer.class);
        if (ancient != null && ancient.isActive()) return ancient;
        Farmer regular = Modules.get(Farmer.class);
        return regular != null && regular.isActive() ? regular : null;
    }

    protected int spotBudget() { return spotDetour.get(); }

    protected int harvestedItems() { return harvested; }

    protected AncientHarvestRate.Rates ancientRates(long now) {
        return ancientHarvestRate.rates(now, now - startedFarmingAt, harvested);
    }

    /** Von Hand aus- bzw. eingeschaltet - dann wird nach einem Server-Wechsel nichts fortgesetzt. */
    @Override
    public void toggle() {
        if (!isActive()) {
            Farmer other = activeFarmer();
            if (other != null) other.disable();
        }
        manualOff = isActive();
        resume = false;
        super.toggle();
        manualOff = false;
    }

    @Override
    public void onActivate() {
        if (mc.player == null) {
            toggle();
            return;
        }
        diagnosticMotion.reset();
        if (diagnostics.recording()) diagnostics.event("world_joined", Map.of());
        head.reset();
        resetFarm();
        fullSince = missingSince = missingSeenAt = toolFailSince = toolFailAt = 0;
        missingWhat = null;
        // Server-Wechsel beim /rtp oder Reconnect: das Modul blieb an - weitermachen
        if (resume) {
            resume = false;
            if (phase == Phase.RTP_MENU || phase == Phase.RTP_WAIT) {
                phase = Phase.RTP_WAIT;
                if (timer < 100) timer = 100;
            } else if (phase == Phase.SPAWN) {
                spawnSettle = SETTLE_TICKS;
            } else if (phase == Phase.EAT || phase == Phase.ORDER || phase == Phase.FARM || phase == Phase.SCAN
                || phase == Phase.REPAIR || phase == Phase.SHOP) {
                beginSettle();
            }
            return;
        }
        rtpFails = 0;
        rtpGap = 0;
        watchTicks = 0;
        progressAnchor = null;
        progressTicks = 0;
        progressResetAt = 0;
        orderCooldown = 0;
        harvested = 0;
        startedFarmingAt = System.nanoTime();
        ancientHarvestRate.reset();
        spotTicks = 0;
        spotHarvest = 0;
        earned = 0;
        skipOrders.clear();
        pops.clear();
        pickupDelay = 0;
        waitAtSpawn = false;
        eatReturn = Phase.FARM;
        shopReturn = Phase.FARM;
        noShovelTold = false;
        noFoodTold = false;
        shopCooldown = 0;
        needCooldown.clear();
        totemFails = 0;
        dropTrash = false;
        dropAim = 0;
        repairSwapSlot = -1;
        swapStage = 0;
        repairReturn = Phase.FARM;
        repairCooldown = 0;
        phase = Phase.START;
        info("Farme " + kind().unit() + " - schaue zuerst hier, sonst /rtp.");
    }

    @Override
    public void onDeactivate() {
        diagnosticMotion.reset();
        if (manualOff && phase == Phase.REPAIR) restoreRepairTool();
        if (diagnostics.started()) {
            if (manualOff) diagnostics.stop("module_disabled", diagnosticSnapshot());
            else diagnostics.event("world_left", Map.of());
        }
        // Auto Totem wieder aus, wenn der Farmer es eingeschaltet hat - nur beim echten Ausschalten
        if (manualOff && autoTotemByUs) {
            AutoTotem at = Modules.get(AutoTotem.class);
            if (at != null && at.isActive()) at.toggle();
            autoTotemByUs = false;
        }
        shopRun.abort(mc, "Farmer aus");
        releaseKeys();
        if (mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
        head.reset();
        if (!manualOff) {
            resume = true; // Verbindung weg / Server-Wechsel: beim Beitreten weiter
        } else if (phase == Phase.ORDER && mc.player != null && isContainer(mc.currentScreen)) {
            mc.player.closeHandledScreen();
        }
    }

    private void resetFarm() {
        if (diagnostics.recording()) diagnostics.event("farm_reset", Map.of("phase", phase.name()));
        debris.reset();
        desertGoal = null;
        desertWalk = false;
        tree = null;
        collectTree = false;
        lane = null;
        shiftSteps = 0;
        afterShift = null;
        laneTurns = 0;
        climbY = Integer.MIN_VALUE;
        climbAfterPath = Integer.MIN_VALUE;
        target = null;
        breakingTicks = 0;
        path.clear();
        pathFor = null;
        pathItem = null;
        ignoredItems.clear();
        fails.clear();
        avoid.clear();
        mined.clear();
        avoidedHere = 0;
        walkStuck = 0;
        freshSand();
        inWater = 0;
        lastPos = null;
    }

    private void releaseKeys() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
        mc.options.useKey.setPressed(false);
    }

    /** Fuer den Mixin: solange er abbaut, darf Vanilla den Abbau nicht jeden Tick abbrechen. */
    public boolean mining() {
        return isActive() && phase == Phase.FARM;
    }

    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        // Schaden mit Verursacher (Mob, Pfeil, Spieler) - Fall, Kaktus, Hunger haben keinen
        if (event.packet instanceof EntityDamageS2CPacket dmg && mc.player != null && dmg.entityId() == mc.player.getId()
            && (dmg.sourceCauseId() >= 0 || dmg.sourceDirectId() >= 0)) {
            entityHitAt = System.currentTimeMillis();
            return;
        }
        // Eigener Totem-Pop (Status 35)
        if (event.packet instanceof net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket st && st.getStatus() == 35
            && mc.player != null && mc.world != null && st.getEntity(mc.world) == mc.player) {
            pops.add(System.currentTimeMillis());
            return;
        }
        if (!(event.packet instanceof GameMessageS2CPacket msg)) return;
        String text = msg.content().getString();
        // Antwort des Servers (Aktionsleiste oder [HugoSMP]-Meldung) - z. B. warum /rtp nicht teleportiert
        if (msg.overlay() || text.startsWith("[HugoSMP]")) {
            serverText = text;
            serverTextAt = System.currentTimeMillis();
        }
        // Der Server sagt, dass hier Spawn ist (Droppen verboten): merken - dann wird hier nichts mehr gedroppt
        if (text.contains("keine Items droppen")) {
            mc.execute(() -> {
                if (mc.player == null) return;
                spawnWorld = mc.world;
                spawnPos = mc.player.getEntityPos();
                dropTrash = false;
                dropAim = 0;
            });
        }
        if (msg.overlay()) return;
        if (text.contains("Geliefert") || text.contains("Glieferet")) deliveredChat = text;
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("order") && (lower.contains("nicht mehr offen") || lower.contains("nümme offe"))) orderClosed = true;
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player != null) head.update(mc.player);
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        // Verbindung wird gerade neu aufgebaut: nichts mehr senden, bis man wieder drin ist
        if (Reconnector.pending()) {
            releaseKeys();
            return;
        }
        if (isContainer(mc.currentScreen)) menuMisses = 0;
        if (!ancient) {
            tickFarmer();
            return;
        }

        syncDiagnostics();
        long startedAt = diagnostics.beginTick();
        if (startedAt == 0) {
            tickFarmer();
            return;
        }
        try {
            tickFarmer();
        } catch (RuntimeException error) {
            diagnostics.failure(error);
            diagnostics.stop("exception", Map.of("phase", phase.name(), "harvested", harvested));
            throw error;
        } finally {
            diagnostics.finishTick(startedAt, phase.name(), this::diagnosticSnapshot);
            if (diagnostics.recording() && diagnosticsMovement.get()) {
                diagnosticMotion.capture(mc, head, diagnostics, phase.name(), debris::addDiagnosticMotion);
            } else diagnosticMotion.reset();
        }
    }

    private void syncDiagnostics() {
        if (!diagnosticsEnabled.get()) {
            if (diagnostics.started()) diagnostics.stop("recording_disabled", diagnosticSnapshot());
            diagnosticMotion.reset();
            return;
        }

        if (diagnostics.started()) {
            diagnostics.coordinates(diagnosticsCoordinates.get());
            return;
        }
        if (mc.player == null || mc.world == null) return;

        var path = diagnostics.start(Coconut.FOLDER.resolve("diagnostics"), diagnosticsCoordinates.get(), Map.of(
            "source", "farmer", "client_version", Coconut.VERSION, "pickaxe_mode", pickaxeMode.get().toString(),
            "tunnel_y", debrisY.get(), "search_radius", debrisRadius.get(), "spot_detour", spotBudget(),
            "harvested_at_start", harvested, "flee_enabled", flee.get(), "auto_buy", buyInShop.get(),
            "movement_enabled", diagnosticsMovement.get()),
            error -> Coconut.LOG.warn("Ancient-Farmer-Diagnose fehlgeschlagen ({})", error.getClass().getSimpleName()));
        diagnostics.event("coverage_baseline", Map.of(
            "coverage_metric", AncientCoverage.METRIC,
            "revealed_rock", debris.revealedRock(), "revealed_rock_in_spot", debris.revealedRockInSpot(),
            "revealed_by_work", debris.diagnosticCoverage()));
        info("Diagnose läuft: coconut/diagnostics/%s", path.getFileName());
    }

    private Map<String, Object> diagnosticSnapshot() {
        debris.settleExposure();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("phase", phase.name());
        fields.put("screen", mc.currentScreen == null ? "" : mc.currentScreen.getClass().getSimpleName());
        fields.put("harvested", harvested);
        fields.put("rtp_fails", rtpFails);
        fields.put("spot_detour", spotBudget());
        fields.put("pickaxe_mode", pickaxeMode.get().toString());
        if (mc.player != null && mc.world != null) {
            ItemStack hand = mc.player.getMainHandStack();
            fields.put("held_item", Registries.ITEM.getId(hand.getItem()).toString());
            fields.put("held_durability", hand.isDamageable() ? usesLeft(hand) : -1);
            fields.put("health", mc.player.getHealth());
            fields.put("food", mc.player.getHungerManager().getFoodLevel());
            fields.put("ping_ms", EntityUtils.getPing(mc.player));
            fields.put("in_world", true);
            fields.put("xp_bottles", countItem(Items.EXPERIENCE_BOTTLE)
                + (mc.player.getOffHandStack().isOf(Items.EXPERIENCE_BOTTLE) ? mc.player.getOffHandStack().getCount() : 0));
            fields.put("held_mending", hasMending(hand));
            fields.put("repair_candidate", mendingLowShovel() >= 0);
            fields.put("buy_repair_xp", purchaseRepairXp());
            diagnostics.position(fields, "feet", mc.player.getBlockPos());
            debris.addDiagnosticState(fields);
        } else fields.put("in_world", false);
        return fields;
    }

    protected final void shutdownDiagnosticLog() {
        diagnostics.shutdown();
    }

    private void tickFarmer() {
        if (mc.player == null || mc.world == null || mc.interactionManager == null || mc.getNetworkHandler() == null) {
            diagnostics.work("waiting_world");
            return;
        }
        // Im Nether (Treppe, Tunnel) ruhiger drehen - beim Sand kommt es auf jeden Tick an
        if (kind().nether()) head.tempo(0.07, 540);
        else head.tempo(0.045, 900);
        head.update(mc.player);
        if (crop.get() != lastCrop) {
            lastCrop = crop.get();
            debris.reset();
            tree = null;
            collectTree = false;
            patchCache.clear();
            avoid.clear();
            fails.clear();
            lane = null;
        }
        if (orderCooldown > 0) orderCooldown--;
        if (rtpGap > 0) rtpGap--;
        if (++patchCacheAge >= PATCH_CACHE_TICKS) {
            patchCacheAge = 0;
            patchCache.clear();
        }
        if (shopCooldown > 0) shopCooldown--;
        needCooldown.replaceAll((k, v) -> Math.max(0, v - 1));
        if (repairCooldown > 0) repairCooldown--;
        // Nach dem Liefern oeffnet der Server die Order-Liste nochmal - zumachen
        if (closeGuard > 0) {
            closeGuard--;
            if (phase == Phase.FARM && isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
        }
        // Gestorben: wiederbeleben - danach steht er am Spawn (viele Spieler) und macht per /rtp weiter
        if (mc.currentScreen instanceof net.minecraft.client.gui.screen.DeathScreen) {
            diagnostics.work("death_screen");
            if (deathTicks == 0 && diagnostics.recording()) diagnostics.event("death_screen", Map.of());
            releaseKeys();
            if (++deathTicks == DEATH_RESPAWN) {
                warning("Gestorben - wiederbeleben, dann per /rtp weiter.");
                mc.player.requestRespawn();
            }
            if (deathTicks > DEATH_RESPAWN * 5) deathTicks = 0; // nochmal versuchen
            return;
        }
        if (deathTicks > 0) {
            deathTicks = 0;
            mc.interactionManager.cancelBlockBreaking();
            target = null;
            path.clear();
            mc.options.useKey.setPressed(false);
            phase = Phase.SPAWN;
            timer = SPAWN_WAIT;
            spawnSettle = SETTLE_TICKS; // schon am Spawn - nur ankommen lassen
            return;
        }
        // Auto Totem immer an (beim Reparieren laesst es die Nebenhand von selbst in Ruhe - holdsOffhand)
        AutoTotem autoTotem = Modules.get(AutoTotem.class);
        if (autoTotem != null && !autoTotem.isActive()) {
            autoTotem.toggle();
            autoTotemByUs = true;
            info("Auto Totem eingeschaltet.");
        }
        // Auto Totem auf "always" - Totem dauerhaft in der Nebenhand, nicht erst bei wenig Leben
        if (autoTotem != null && !ancient) {
            @SuppressWarnings("unchecked")
            Setting<Boolean> always = (Setting<Boolean>) autoTotem.settings.get("always");
            if (always != null && !always.get()) always.set(true);
        }
        // Beim Ancient Farmer darf Auto Totem aus dem Vorrat weiter nachlegen.
        long nowMs = System.currentTimeMillis();
        while (!pops.isEmpty() && nowMs - pops.peekFirst() > POP_WINDOW_MS) pops.pollFirst();
        if (pops.size() >= POP_LIMIT && (!ancient || totems() == 0 && !mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING))
            && (!mc.player.isInLava() || debris.lavaTicks() > 200)
            && phase != Phase.RTP && phase != Phase.RTP_MENU && phase != Phase.RTP_WAIT && !atSpawn()) {
            pops.clear();
            if (diagnostics.recording()) diagnostics.event("rtp_trigger", Map.of("cause", "totem_pressure"));
            startRtp(POP_LIMIT + " Totems in 20 s");
            return;
        }
        // Immer ein Totem in der Nebenhand - in jeder Phase, nur beim Reparieren nicht
        if ((!ancient || autoTotem == null) && phase != Phase.REPAIR && MacroScreens.passive(mc.currentScreen) && equipTotem()) {
            diagnostics.work("equip_totem");
            releaseKeys();
            return;
        }
        // Wenig Leben durch einen Mob draussen (nicht nur beim Farmen): zum Spawn, dort heilen
        if (mobDanger() && (phase == Phase.SCAN || phase == Phase.EAT || phase == Phase.REPAIR
            || phase == Phase.DROP || phase == Phase.SETTLE)) {
            startSpawn(String.format(Locale.ROOT, "Nur noch %.0f Leben", mc.player.getHealth()));
            return;
        }
        if (ancient && deadlines()) return;
        missingWhat = null;
        // Waechter: haengt er irgendwo fest (keine Bewegung, keine neue Phase, nichts im Inventar), alles zuruecksetzen
        if (watchdog()) {
            diagnostics.work("watchdog");
            return;
        }
        // Ancient Farmer: kein echter Fortschritt (auch wenn er zwischen ein paar Bloecken pendelt) - neu anfangen
        if (ancient && progressWatchdog()) {
            diagnostics.work("progress_watchdog");
            return;
        }
        // Im Block steckend (Sand drauf gerutscht): erst freigraben - alles andere wartet
        if (phase != Phase.START && digFree()) {
            diagnostics.work("digging_free");
            return;
        }
        // Spieler in der Naehe: weg hier
        if (flee.get() && (phase == Phase.FARM || phase == Phase.SCAN || phase == Phase.EAT)) {
            String threat = threat();
            if (threat != null) {
                if (diagnostics.recording()) diagnostics.event("rtp_trigger", Map.of("cause", "nearby_player"));
                if (kind().nether()) startRtp(threat); // Debris: Spieler gesehen = sofort woanders hin
                else startSpawn(threat);
                return;
            }
        }

        switch (phase) {
            case START -> {
                if (mc.player.age < 40 || !areaLoaded(mc.player.getBlockPos())) return;
                phase = Phase.SCAN;
            }
            case RTP -> rtpTick();
            case RTP_MENU -> rtpMenuTick();
            case RTP_WAIT -> rtpWaitTick();
            case SETTLE -> settleTick();
            case SCAN -> scanTick();
            case EAT -> eatTick();
            case REPAIR -> repairTick();
            case SHOP -> {
                shopRun.tick(mc);
                if (!shopRun.running()) finishShopping();
            }
            case ORDER -> orderTick();
            case FARM -> farmTick();
            case SPAWN -> spawnTick();
            case DROP -> {
                if (!dropTrashTick()) {
                    freshSand();
                    phase = Phase.FARM;
                }
            }
        }
    }

    // ------------------------------------------------------------------ Sorte

    private Kind kind() {
        if (ancient) return DEBRIS;
        return crop.get() == Crop.Holz ? LOGS : SAND;
    }

    private boolean farmBlock(BlockState st) {
        return kind().blocks().contains(st.getBlock());
    }

    private boolean farmItem(ItemStack s) {
        return kind().items().contains(s.getItem());
    }

    private int countFarm() {
        int n = 0;
        for (Item it : kind().items()) n += countItem(it);
        return n;
    }

    private boolean leaves(BlockPos c) {
        return mc.world.getBlockState(c).isIn(BlockTags.LEAVES);
    }

    private static String itemPath(Item it) {
        return Registries.ITEM.getId(it).getPath();
    }

    /** Suchwort und Schluessel der Sorte, die gerade geliefert wird (oak_log -> "oak log"). */
    private String orderWord() {
        return itemPath(orderItem).replace('_', ' ');
    }

    private String orderKey() {
        return "minecraft:" + itemPath(orderItem);
    }

    /** Holz: alle Stammbloecke dieses Baums - auch schraeg verbunden (Aeste der Schwarzeiche). */
    private Set<BlockPos> treeOf(BlockPos start) {
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        seen.add(start.toImmutable());
        queue.add(start.toImmutable());
        while (!queue.isEmpty() && seen.size() < 256) {
            BlockPos c = queue.poll();
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                BlockPos nb = c.add(dx, dy, dz);
                if (!seen.contains(nb) && farmBlock(mc.world.getBlockState(nb))) {
                    seen.add(nb);
                    queue.add(nb);
                }
            }
        }
        return seen;
    }

    private void setTree(BlockPos start) {
        tree = treeOf(start);
        treeFloor = tree.stream().mapToInt(BlockPos::getY).min().orElse(start.getY());
        treeEntered = false;
        treeNoBottomPath = false;
    }

    /** Holz: der naechste Baum im Umkreis (sein naechster Stamm), mit allem, was dazugehoert. */
    private void pickTree() {
        BlockPos feet = mc.player.getBlockPos();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos b : sandAround(feet, radius.get())) {
            double d = b.getSquaredDistance(feet);
            if (d < bestD) {
                bestD = d;
                best = b;
            }
        }
        if (best != null) setTree(best);
    }

    /** Die unteren beiden Lagen des Baums, die noch stehen. */
    private List<BlockPos> treeBottoms() {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos b : tree) if (b.getY() <= treeFloor + 1 && farmBlock(mc.world.getBlockState(b)) && !avoid.contains(b)) out.add(b);
        return out;
    }

    /**
     * Holz wie ein Spieler faellen: die unteren beiden Stamm-Bloecke direkt neben einem abbauen (Fuss, dann Kopf),
     * in das Loch gehen und von dort weiter - bei dicken Staemmen (2x2, 4x4) von Loch zu Loch, bis unten alles weg
     * ist. Danach im Stamm stehend nach oben (der Rest per Hochbauen unter dem Stamm).
     * @return true, wenn etwas angefangen wurde
     */
    private boolean treeStep() {
        BlockPos feet = mc.player.getBlockPos();
        if (tree.contains(feet)) treeEntered = true;
        List<BlockPos> bottoms = treeBottoms();
        // 1. Untere Stamm-Bloecke direkt neben einem (was zu sehen ist - meist erst Kopfhoehe, dann Fusshoehe)
        boolean besideBottom = false;
        for (int h = 0; h <= 1; h++) {
            for (Direction d : HORIZONTAL) {
                BlockPos b = feet.offset(d).up(h);
                if (!bottoms.contains(b)) continue;
                besideBottom = true;
                if (candidate(b, feet) && reachableNow(b)) {
                    startMining(b);
                    return true;
                }
            }
        }
        // Steht schon daneben, ist aber noch nicht gelandet (Schritt, Sprung): erst landen - nicht weglaufen
        if (besideBottom && !mc.player.isOnGround()) return true;
        if (!bottoms.isEmpty()) {
            if (treeNoBottomPath) return false;
            // 2. Zu einem Platz neben den naechsten unteren Bloecken - am liebsten in ein schon gegrabenes Loch im Stamm
            Explore ex = explore(feet, radius.get() + 4);
            BlockPos best = null;
            int bestCost = Integer.MAX_VALUE;
            for (BlockPos c : ex.prev().keySet()) {
                if (c.getY() != treeFloor || c.equals(feet)) continue;
                boolean next = false;
                for (Direction d : HORIZONTAL) {
                    if (bottoms.contains(c.offset(d)) || bottoms.contains(c.offset(d).up(1))) next = true;
                }
                if (!next) continue;
                int cost = ex.cost().getOrDefault(c, Integer.MAX_VALUE / 2) - (tree.contains(c) ? 2 : 0);
                if (cost < bestCost) {
                    bestCost = cost;
                    best = c;
                }
            }
            if (best == null) {
                treeNoBottomPath = true; // unten nicht hinzukommen - normal weiter (von aussen, hochbauen)
                return false;
            }
            walkTo(ex, best);
            return true;
        }
        // 3. Unten ist alles weg: in den Stamm stellen - von dort geht es nach oben weiter (nur einmal versuchen)
        if (!treeEntered) {
            treeEntered = true;
            Explore ex = explore(feet, radius.get() + 4);
            BlockPos best = null;
            int bestCost = Integer.MAX_VALUE;
            for (BlockPos c : ex.prev().keySet()) {
                if (!tree.contains(c) || c.getY() != treeFloor) continue;
                int cost = ex.cost().getOrDefault(c, Integer.MAX_VALUE / 2);
                if (cost < bestCost) {
                    bestCost = cost;
                    best = c;
                }
            }
            if (best != null && !best.equals(feet)) {
                walkTo(ex, best);
                return true;
            }
        }
        return false;
    }

    /**
     * Holz: nach dem Baum steht er oft oben auf seinem Turm (hochgebaut fuer die oberen Staemme). Von dort findet
     * kein Weg hinunter - also den eigenen Turm Block fuer Block unter sich abbauen, bis er wieder unten ist.
     * Nur eigene Turmbloecke (Erde, Bruchstein ...), nie Gelaende.
     * @return true, solange er nach unten graebt
     */
    private boolean descendPillar() {
        BlockPos feet = mc.player.getBlockPos();
        if (feet.getY() <= treeFloor) return false;
        BlockPos below = feet.down();
        if (!PILLAR_BLOCKS.contains(mc.world.getBlockState(below).getBlock().asItem())) return false;
        if (!mc.player.isOnGround()) return true; // faellt gerade eine Stufe
        if (!selectShovel()) return false;
        releaseMovement();
        head.lookAt(mc.player, Vec3d.ofCenter(below));
        if (mc.interactionManager.updateBlockBreakingProgress(below, Direction.UP)) mc.player.swingHand(Hand.MAIN_HAND);
        progress();
        return true;
    }

    private void walkTo(Explore ex, BlockPos cell) {
        buildPath(ex.prev(), cell);
        pathFor = null;
        pathItem = null;
        walkStuck = 0;
    }

    /** Steht vom aktuellen Baum noch ein Stamm, der nicht gemieden wird? */
    private boolean treeLeft() {
        for (BlockPos b : tree) if (farmBlock(mc.world.getBlockState(b)) && !avoid.contains(b)) return true;
        return false;
    }

    // ------------------------------------------------------------------ Waechter

    /**
     * Fristen fuer das Warten, das kein Waechter sieht (L3): Inventar 3 min voll (die Order scheitert technisch) - per
     * /rtp neu versuchen; 5 min ohne Totem oder Werkzeug gestanden (im letzten Tick gemeldet) - anhalten mit Meldung,
     * statt still im Nether zu stehen.
     * @return true, wenn gerade eingegriffen wurde
     */
    private boolean deadlines() {
        long now = System.currentTimeMillis();
        // Spitzhacke: seit 5 min schlaegt jede Wahl fehl (zuletzt vor hoechstens 30 s - keine alte Einzelpanne)
        if (toolFailSince > 0 && now - toolFailSince > MISSING_LIMIT_MS && now - toolFailAt < 30_000) {
            toolFailSince = 0;
            if (kind().nether()) {
                keepGoing("tool", "Seit 5 min keine brauchbare Spitzhacke (XP-Kauf scheitert, Server-Menüs?)");
                return true;
            }
            stop("Seit 5 min keine brauchbare Spitzhacke (Reparatur?) - Farmer angehalten.");
            return true;
        }
        // Ein einzelner Tick ohne Meldung (Waechter-Eingriff, kurzer Shop-Gang) setzt die Uhr nicht zurueck - erst 15 s
        if (missingWhat != null) {
            missingLast = missingWhat;
            if (missingSince == 0) missingSince = now;
            missingSeenAt = now;
        } else if (now - missingSeenAt > 15_000) missingSince = 0;
        if (missingSince > 0 && now - missingSince > MISSING_LIMIT_MS && now - missingSeenAt < 15_000) {
            missingSince = 0;
            String what = missingWhat != null ? missingWhat : missingLast;
            if (kind().nether()) {
                keepGoing("missing", "Seit 5 min " + what);
                return true;
            }
            stop("Seit 5 min " + what + " - Farmer angehalten.");
            return true;
        }
        boolean waiting = phase == Phase.FARM || phase == Phase.SCAN;
        if (!inventoryFull() || !waiting) fullSince = waiting ? 0 : fullSince;
        else if (fullSince == 0) fullSince = now;
        else if (now - fullSince > FULL_LIMIT_MS) {
            fullSince = 0;
            if (diagnostics.recording()) diagnostics.event("rtp_trigger", Map.of("cause", "inventory_full_too_long"));
            startRtp("Inventar seit 3 min voll, die Order klappt nicht - neuer Versuch nach /rtp");
            return true;
        }
        return false;
    }

    /**
     * Sicherheitsnetz gegen jedes Festhaengen: aendert sich {@link #STUCK_TICKS} lang nichts - er steht auf demselben
     * Block, in derselben Phase, das Inventar bleibt gleich -, wird alles zurueckgesetzt (Menue zu, Tasten los,
     * Einkauf abgebrochen, Weg und Ziel vergessen) und per /rtp neu angefangen. Wiederholt sich das, per /spawn.
     * Ausgenommen ist nur echtes Warten: auf den /rtp-Teleport und mit vollem Inventar auf eine Sand-Order.
     * @return true, wenn gerade zurueckgesetzt wurde
     */
    private boolean watchdog() {
        BlockPos pos = mc.player.getBlockPos();
        int inv = inventorySignature();
        // Jedes /rtp-Warten zaehlt (auch die Pause vor dem naechsten Versuch, bis 2 min) - es wiederholt sich selbst
        boolean waiting = phase == Phase.RTP || phase == Phase.RTP_MENU || phase == Phase.RTP_WAIT
            || inventoryFull() && orderCooldown > 0;
        if (waiting || !pos.equals(watchPos) || phase != watchPhase || inv != watchInv) {
            watchPos = pos;
            watchPhase = phase;
            watchInv = inv;
            watchTicks = 0;
            return false;
        }
        if (++watchTicks < STUCK_TICKS) return false;
        watchTicks = 0;
        if (phase == Phase.REPAIR) restoreRepairTool();
        warning("Haengt seit %d s fest (%s) - setze zurueck und mache hier weiter.", STUCK_TICKS / 20, phase.name().toLowerCase());
        if (phase == Phase.SHOP) shopCooldown = SHOP_RETRY; // sonst startet derselbe Einkauf sofort wieder
        shopRun.abort(mc, "Farmer hing fest");
        closeStuckScreen();
        mc.interactionManager.cancelBlockBreaking();
        mc.options.useKey.setPressed(false);
        releaseKeys();
        head.reset();
        resetFarm();
        dropTrash = false;
        dropAim = 0;
        phase = Phase.SCAN;
        return true;
    }

    /**
     * Fortschritts-Waechter (nur Ancient Farmer): Fortschritt ist etwas geerntet, ein veraendertes Inventar (abgebaute
     * Bloecke, aufgehobene Erze, gegessen) oder mehr als {@value #PROGRESS_RADIUS} Bloecke vom Bezugspunkt weg. Bleibt
     * das {@value #PROGRESS_TICKS} Ticks lang aus, wird zurueckgesetzt und hier neu geschaut; haengt er danach binnen
     * {@value #PROGRESS_REPEAT_MS} ms wieder, geht es per /rtp an eine neue Stelle. Teleport-Warten und das Warten mit
     * vollem Inventar auf eine Order zaehlen nicht.
     * @return true, wenn gerade eingegriffen wurde
     */
    private boolean progressWatchdog() {
        BlockPos pos = mc.player.getBlockPos();
        int inv = inventorySignature();
        boolean waiting = phase == Phase.RTP || phase == Phase.RTP_MENU || phase == Phase.RTP_WAIT || phase == Phase.SPAWN
            || inventoryFull() && orderCooldown > 0;
        boolean moved = progressAnchor == null || Math.abs(pos.getX() - progressAnchor.getX()) > PROGRESS_RADIUS
            || Math.abs(pos.getZ() - progressAnchor.getZ()) > PROGRESS_RADIUS
            || Math.abs(pos.getY() - progressAnchor.getY()) > PROGRESS_RADIUS;
        if (waiting || moved || harvested != progressHarvest || inv != progressInv) {
            progressAnchor = pos;
            progressHarvest = harvested;
            progressInv = inv;
            progressTicks = 0;
            return false;
        }
        if (++progressTicks < PROGRESS_TICKS) return false;
        progressTicks = 0;
        long now = System.currentTimeMillis();
        boolean again = progressResetAt > 0 && now - progressResetAt < PROGRESS_REPEAT_MS;
        progressResetAt = now;
        if (diagnostics.recording()) diagnostics.event("progress_watchdog", Map.of("phase", phase.name(), "rtp", again));
        if (phase == Phase.REPAIR) restoreRepairTool();
        if (phase == Phase.SHOP) shopCooldown = SHOP_RETRY; // sonst startet derselbe Einkauf sofort wieder
        shopRun.abort(mc, "Farmer hing fest");
        closeStuckScreen();
        mc.interactionManager.cancelBlockBreaking();
        mc.options.useKey.setPressed(false);
        releaseKeys();
        head.reset();
        resetFarm();
        dropTrash = false;
        dropAim = 0;
        if (again) {
            progressResetAt = 0;
            startRtp(String.format(Locale.ROOT, "Kommt seit %d min nicht voran (zum zweiten Mal)", PROGRESS_TICKS / 1200));
        } else {
            warning("Kommt seit %d min nicht voran (%s) - setze zurück und schaue hier neu.", PROGRESS_TICKS / 1200, phase.name().toLowerCase());
            phase = Phase.SCAN;
        }
        return true;
    }

    /** Fingerabdruck des Inventars: Sorte und Menge jedes Platzes. */
    private int inventorySignature() {
        int h = 1;
        for (int i = 0; i <= 40; i++) {
            var st = mc.player.getInventory().getStack(i);
            h = h * 31 + (st.isEmpty() ? 0 : st.getItem().hashCode() * 67 + st.getCount());
        }
        return h;
    }

    // ------------------------------------------------------------------ Weg vor Spielern und Mobs

    /** Unter {@link #LOW_HEALTH} Leben und gerade von einem Mob/Spieler getroffen? */
    private boolean mobDanger() {
        return mc.player.getHealth() < LOW_HEALTH && System.currentTimeMillis() - entityHitAt < MOB_HIT_MS && !atSpawn();
    }

    /** Grund zum Fliehen: ein anderer echter Spieler (steht in der Tab-Liste) in der Naehe. */
    private String threat() {
        // Am Spawn (nach der Flucht dorthin) sind immer Spieler - erst wieder zaehlen, wenn er weg ist
        if (spawnWorld != null) {
            if (mc.world == spawnWorld && mc.player.getEntityPos().distanceTo(spawnPos) < 150) return null;
            spawnWorld = null;
        }
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p == mc.player || mc.getNetworkHandler().getPlayerListEntry(p.getUuid()) == null) continue;
            if (p.squaredDistanceTo(mc.player) <= PLAYER_RANGE * PLAYER_RANGE) return "Spieler " + p.getName().getString() + " in der Naehe";
        }
        return null;
    }

    /** Steht er am Spawn (dorthin geschickt, noch nicht weg)? */
    private boolean atSpawn() {
        return spawnWorld != null && mc.world == spawnWorld && spawnPos != null && mc.player.getEntityPos().distanceTo(spawnPos) < 150;
    }

    /** /spawn schicken und stillhalten (Bewegung bricht den Teleport ab), dann per /rtp woanders weiter. */
    private void startSpawn(String why) {
        if (phase == Phase.REPAIR) restoreRepairTool();
        mc.interactionManager.cancelBlockBreaking();
        mc.options.useKey.setPressed(false);
        releaseKeys();
        target = null;
        path.clear();
        if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
        warning("%s - /spawn, dann woanders weiter.", why);
        rtpWorld = mc.world;
        rtpPos = mc.player.getEntityPos();
        mc.getNetworkHandler().sendChatCommand("spawn");
        phase = Phase.SPAWN;
        timer = SPAWN_WAIT;
        spawnSettle = 0;
        spawnTries = 1;
    }

    private void spawnTick() {
        releaseKeys();
        if (spawnSettle == 0) {
            if (!teleported() && --timer > 0) return;
            // Kein Teleport (im Kampf, abgelehnt): diese Stelle ist nicht der Spawn - nochmal, dann per /rtp weg
            if (!teleported() && !atSpawn()) {
                if (diagnostics.recording()) diagnostics.event("spawn_failed", Map.of("attempt", spawnTries));
                if (spawnTries++ < SPAWN_TRIES) {
                    info("/spawn hat nicht teleportiert - nochmal (%d/%d).", spawnTries, SPAWN_TRIES);
                    rtpPos = mc.player.getEntityPos();
                    rtpWorld = mc.world;
                    mc.getNetworkHandler().sendChatCommand("spawn");
                    timer = SPAWN_WAIT;
                    return;
                }
                startRtp("/spawn klappt nicht");
                return;
            }
            spawnSettle = SETTLE_TICKS;
        }
        // Angekommen? Ladescreen weg, Gegend geladen, ein paar Ticks im Spiel - sonst geht das /rtp verloren
        if (!MacroScreens.passive(mc.currentScreen) || !areaLoaded(mc.player.getBlockPos()) || mc.player.age < 40) return;
        if (--spawnSettle > 0) return;
        spawnWorld = mc.world;
        spawnPos = mc.player.getEntityPos();
        spawnSettle = 1; // angekommen - jeder weitere Tick prueft nur noch, was vor dem /rtp fehlt
        // Am Spawn liefern bzw. auf eine Order warten (sicher) - danach per /rtp weiter
        if (waitAtSpawn || inventoryFull() && countFarm() > 0) {
            waitAtSpawn = true;
            phase = Phase.FARM;
            return;
        }
        // Vor dem /rtp alles kaufen, was fehlt (nach dem Tod: Schaufel, Steak, Totem) - nie ohne Schaufel los
        if (tryUrgentTotemRefill(Phase.SPAWN)) return;
        if (tryRepair(Phase.SPAWN)) return;
        if (shopCooldown == 0 && shopNeeded()) {
            shopReturn = Phase.SPAWN;
            startShopping(false);
            return;
        }
        if (waitForTotem()) return;
        if (bestShovel() < 0) {
            missingWhat = "kein brauchbares Werkzeug (Reparatur?)";
            if (ancient && pickaxeMode.get() == PickaxeMode.Area && !hasAreaPickaxe()) {
                stop("Keine brauchbare 3×3-Spitzhacke. Prüfe den 3×3-Marker oder wähle Auto.");
                return;
            }
            if (!buyInShop.get() && !kind().nether()) {
                stop("Keine " + kind().toolName() + " im Inventar.");
                return;
            }
            if (!noShovelSpawnTold) {
                noShovelSpawnTold = true;
                info("Keine " + kind().toolName() + " - warte am Spawn, bis der Kauf klappt (nie ohne abbauen).");
            }
            return;
        }
        noShovelSpawnTold = false;
        // Wenig Leben: hier heilen (satt essen, dann regeneriert es) - erst dann weiter
        // Heilen hoechstens 60 s (ohne Essen regeneriert er nicht - dann trotzdem weiter, statt am Spawn zu stehen)
        if (mc.player.getHealth() < HEALED && (healSince == 0 || System.currentTimeMillis() - healSince < HEAL_LIMIT_MS)) {
            if (!healTold) {
                healTold = true;
                healSince = System.currentTimeMillis();
                info("Heile am Spawn (%.0f Leben).", mc.player.getHealth());
            }
            if (mc.player.getHungerManager().getFoodLevel() < 20 && findFood() >= 0) {
                eatReturn = Phase.SPAWN;
                startEating();
            }
            return;
        }
        healTold = false;
        healSince = 0;
        startRtp(null);
    }

    // ------------------------------------------------------------------ /rtp

    private void startRtp(String why) {
        if (phase == Phase.REPAIR) restoreRepairTool();
        if (diagnostics.recording()) diagnostics.event("rtp_requested", Map.of("phase", phase.name(), "has_trigger", why != null));
        releaseKeys();
        mc.interactionManager.cancelBlockBreaking();
        target = null;
        path.clear();
        if (why != null) info("%s - /rtp.", why);
        phase = Phase.RTP;
        spotTicks = 0;
        spotHarvest = harvested;
        timer = 0;
    }

    private void rtpTick() {
        releaseKeys();
        if (rtpGap > 0) return;
        // Befehle bei offenem Menue fuehrt HugoSMP nicht aus. Ladescreen (gerade beigetreten): abwarten, nicht wegklicken
        if (mc.currentScreen != null) {
            if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
            else if (MacroScreens.passive(mc.currentScreen)) MacroScreens.closePassive(mc);
            else return;
            timer = AFTER_CLOSE;
            return;
        }
        if (mc.player.age < 40 || !areaLoaded(mc.player.getBlockPos())) return;
        if (timer > 0) {
            timer--;
            return;
        }
        rtpWorld = mc.world;
        rtpPos = mc.player.getEntityPos();
        // Vor dem /rtp: allen Muell wegwerfen - nicht am Spawn (dort verbietet der Server das Droppen)
        if (!dropTrash && dropAim == 0 && trashSlots() > 0 && !atSpawn() && (!kind().nether() || needRoom())) dropTrash = true;
        if (dropTrashTick()) return;
        stable = 0;
        rtpSentAt = System.currentTimeMillis();
        mc.getNetworkHandler().sendChatCommand("rtp");
        if (diagnostics.recording()) diagnostics.event("rtp_sent", Map.of("attempt", rtpFails + 1));
        phase = Phase.RTP_MENU;
        timer = MENU_TIMEOUT;
    }

    private void rtpMenuTick() {
        // Manche Server teleportieren ohne Menue
        if (teleported()) {
            beginSettle();
            return;
        }
        if (mc.currentScreen instanceof HandledScreen<?> screen && isContainer(screen)) {
            if (stable < STABLE) {
                stable++;
                return;
            }
            ScreenHandler h = screen.getScreenHandler();
            for (Slot s : h.slots) {
                if (s.inventory instanceof PlayerInventory || s.getStack().isEmpty()) continue;
                String name = ItemRecognizer.plain(s.getStack().getName()).toLowerCase(Locale.ROOT);
                boolean want = kind().nether() ? name.contains("nether")
                    : name.contains("normale welt") || name.contains("overworld") || name.contains("oberwelt");
                if (want) {
                    mc.interactionManager.clickSlot(h.syncId, s.id, 0, SlotActionType.PICKUP, mc.player);
                    stable = 0;
                    phase = Phase.RTP_WAIT;
                    timer = TELEPORT_TIMEOUT;
                    return;
                }
            }
            mc.player.closeHandledScreen();
            rtpFailed(kind().nether() ? "Im /rtp-Menue gibt es keinen Nether" : "Im /rtp-Menue gibt es keine normale Welt");
            return;
        }
        stable = 0;
        // "Inventar gerade gespeichert oder geladen": gleich nochmal (3 s), nicht erst das Menue abwarten
        String busy = replyToRtp();
        if (busy != null && busy.contains(INVENTORY_BUSY)) {
            rtpFailed("Server speichert gerade das Inventar");
            return;
        }
        if (--timer <= 0) {
            // Kein Menue: dann kommt auch kein Teleport (Server-Menues gehen gerade nicht auf) - nicht warten, bald neu senden
            if (diagnostics.recording()) diagnostics.event("rtp_no_menu", Map.of("attempt", rtpFails + 1));
            boolean answered = replyToRtp() != null;
            rtpFailed("Kein /rtp-Menue (Server-Menues gehen gerade nicht auf)");
            if (!answered && phase == Phase.RTP && rtpGap < NO_MENU_GAP) rtpGap = NO_MENU_GAP;
            if (!answered && menuMissed() && phase == Phase.RTP) {
                // Nach dem Wiederverbinden gleich das naechste /rtp
                rtpGap = 0;
                rtpFails = 0;
                timer = 0;
            }
        }
    }

    /**
     * Ein Menue ging nicht auf. Nach {@link #MENU_MISSES_RECONNECT} hintereinander neu verbinden - auf HugoSMP oeffnet
     * der Server einem Konto sonst oft 5-80 min lang gar keine Menues. Der Farmer bleibt an und macht danach weiter.
     *
     * @return true, wenn jetzt neu verbunden wird
     */
    private boolean menuMissed() {
        if (++menuMisses < MENU_MISSES_RECONNECT || !Reconnector.canReconnect(System.currentTimeMillis())) return false;
        int misses = menuMisses;
        menuMisses = 0;
        if (diagnostics.recording()) diagnostics.event("reconnect", Map.of("phase", phase.name(), "menu_misses", misses));
        warning("%d Server-Menues hintereinander gingen nicht auf - verbinde neu.", misses);
        return Reconnector.reconnect(misses + " Menues gingen nicht auf");
    }

    private void rtpWaitTick() {
        releaseKeys();
        if (teleported()) {
            if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
            beginSettle();
            return;
        }
        // Lange warten lohnt nur, solange der Server nicht schon abgelehnt hat ("Inventar wird gespeichert")
        String reply = replyToRtp();
        if (reply != null && reply.contains(INVENTORY_BUSY)) {
            if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
            rtpFailed("Server speichert gerade das Inventar");
            return;
        }
        if (--timer <= 0) {
            if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
            rtpFailed("Kein Teleport nach /rtp (45 s gewartet)");
        }
    }

    private void rtpFailed(String why) {
        if (++rtpFails > MAX_RTP_FAILS) {
            if (!kind().nether()) {
                stop(why + " - " + MAX_RTP_FAILS + "x hintereinander.");
                return;
            }
            // Debris: nie aufhoeren - eine Minute Pause, dann wieder von vorn versuchen
            info("%s - %dx hintereinander, versuche es in 60 s wieder.", why, MAX_RTP_FAILS);
            rtpFails = 0;
            rtpGap = 1200;
            phase = Phase.RTP;
            timer = 0;
            return;
        }
        // Hat der Server geantwortet (z. B. "noch 18s im Kampf", Wartezeit)? Dann genau so lange warten
        String reply = replyToRtp();
        rtpGap = RTP_GAP;
        if (reply != null && reply.contains(INVENTORY_BUSY)) {
            rtpGap = INVENTORY_BUSY_GAP;
            if (diagnostics.recording()) diagnostics.event("rtp_inventory_busy", Map.of("attempt", rtpFails));
        } else if (reply != null) {
            java.util.regex.Matcher m = WAIT_SECONDS.matcher(reply);
            if (m.find()) rtpGap = Math.min(MAX_RTP_WAIT, (Integer.parseInt(m.group(1)) + 1) * 20);
            info("%s - Server: \"%s\" - nochmal in %d s.", why, reply.trim(), rtpGap / 20);
        } else {
            info("%s - nochmal.", why);
        }
        phase = Phase.RTP;
        timer = 0;
    }

    /** Was der Server seit dem letzten /rtp geantwortet hat (null = nichts). */
    private String replyToRtp() {
        String t = serverText;
        return t != null && !t.isBlank() && serverTextAt >= rtpSentAt && rtpSentAt > 0 ? t : null;
    }

    private boolean teleported() {
        if (rtpWorld == null || rtpPos == null) return false;
        if (mc.world != rtpWorld) return true;
        return mc.player.getEntityPos().distanceTo(rtpPos) > TELEPORT_DISTANCE;
    }

    private void beginSettle() {
        releaseKeys();
        phase = Phase.SETTLE;
        timer = SETTLE_TICKS;
        stable = 0;
        settleTicks = 0;
    }

    private void settleTick() {
        releaseKeys();
        if (!MacroScreens.passive(mc.currentScreen) && !isContainer(mc.currentScreen)) return; // Ladescreen
        // In Lava gelandet oder faellt laenger: nicht warten - im Farmen laeuft die Lava-Flucht
        boolean late = ++settleTicks > SETTLE_LIMIT || mc.player.isInLava();
        if (!late) {
            if (!areaLoaded(mc.player.getBlockPos()) || mc.player.age < 20) {
                timer = SETTLE_TICKS;
                return;
            }
            if (!mc.player.isOnGround() && !mc.player.isTouchingWater()) return;
            if (--timer > 0) return;
        } else if (diagnostics.recording()) {
            diagnostics.event("settle_deadline", Map.of("in_lava", mc.player.isInLava(), "on_ground", mc.player.isOnGround()));
        }
        rtpFails = 0;
        resetFarm();
        phase = Phase.SCAN;
    }

    // ------------------------------------------------------------------ Umschauen

    private void scanTick() {
        releaseKeys();
        if (!rightWorld()) {
            startRtp(wrongWorld());
            return;
        }
        if (inventoryFull()) {
            phase = Phase.FARM; // liefert dort (oder wartet auf eine Order)
            return;
        }
        // Debris: nichts zu zaehlen (versteckt) - gleich den Tunnel anfangen
        if (kind().nether()) {
            BlockPos p = mc.player.getBlockPos();
            info("Im Nether bei %d %d %d. Suche auf Y14–16 nach Debris (Zielhöhe %d).", p.getX(), p.getY(), p.getZ(), debrisY.get());
            resetFarm();
            lastSandCount = countFarm();
            phase = Phase.FARM;
            return;
        }
        int n = countSand();
        if (n < minSand.get()) {
            // Eine Wueste in Sichtweite: hinlaufen statt /rtp - erst die Sichtweite laden lassen (bis 10 s)
            if (kind() == SAND) {
                if (loadedShare() < 0.9 && ++viewWait < VIEW_WAIT) return;
                viewWait = 0;
                resetFarm();
                desertCheckAt = 0;
                if (planDesert()) {
                    lastSandCount = countFarm();
                    phase = Phase.FARM;
                    return;
                }
            }
            startRtp(n == 0 ? "Kein " + kind().unit() + " in der Naehe" : "Nur " + n + " " + kind().unit() + " in der Naehe");
            return;
        }
        BlockPos p = mc.player.getBlockPos();
        info("%d " + kind().unit() + " bei %d %d %d - baue ab.", n, p.getX(), p.getY(), p.getZ());
        resetFarm();
        lastSandCount = countFarm();
        phase = Phase.FARM;
    }

    /**
     * Sand: eine Wueste in Sichtweite (geladene Chunks) anlaufen. Wueste = ein Chunk, dessen Oberflaeche zu mindestens
     * {@link #DESERT_COLUMNS} von 256 Saeulen Sand ist - die naechste ausserhalb des abgesuchten Umkreises. Gelaufen wird
     * in Etappen ueber die normale Wegsuche (jeweils so nah heran wie moeglich); geht es nicht weiter, gilt diese Wueste
     * als unerreichbar und die naechste wird genommen.
     * @return true, wenn ein Weg dorthin laeuft
     */
    private boolean planDesert() {
        if (kind() != SAND) return false;
        BlockPos feet = mc.player.getBlockPos();
        if (desertGoal == null) {
            long now = System.currentTimeMillis();
            if (now < desertCheckAt) return false;
            desertCheckAt = now + 5_000;
            desertGoal = findDesert(feet);
            if (desertGoal == null) return false;
            info("Wueste in Sichtweite bei %d %d (%d Bloecke) - laufe hin.", desertGoal.getX(), desertGoal.getZ(), (int) flatDistance(feet, desertGoal));
            spotTicks = 0;
            spotHarvest = harvested;
        }
        // Angekommen (der Rest ist normales Farmen)
        if (flatDistance(feet, desertGoal) <= Math.max(8, radius.get() / 2)) {
            desertGoal = null;
            desertWalk = false;
            return false;
        }
        Explore ex = explore(feet, radius.get() + 4);
        BlockPos best = null;
        double bestD = flatDistance(feet, desertGoal) - 3; // muss spuerbar naeher heranfuehren
        for (BlockPos c : ex.prev().keySet()) {
            double d = flatDistance(c, desertGoal);
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        if (best == null) {
            info("Zur Wueste bei %d %d komme ich nicht - naechste.", desertGoal.getX(), desertGoal.getZ());
            desertFailed.add(desertGoal);
            desertGoal = null;
            desertWalk = false;
            desertCheckAt = 0;
            return false;
        }
        // Neuer Weg dorthin (oder nach Sand unterwegs weiter): ab hier messen. Weitere Etappen setzen die Uhren
        // nicht zurueck - das tut nur desertProgress(), wenn er wirklich naeher kommt.
        if (!desertWalk) {
            desertBest = flatDistance(feet, desertGoal);
            freshSand();
            spotTicks = 0;
            spotHarvest = harvested;
        }
        desertWalk = true;
        farWalk = true;
        farWalkFrom = feet;
        buildPath(ex.prev(), best);
        pathFor = null;
        pathItem = null;
        walkStuck = 0;
        lane = null;
        return true;
    }

    /** Die naechste Wueste in den geladenen Chunks ausserhalb des Umkreises (Mitte, Oberflaeche); null = keine. */
    private BlockPos findDesert(BlockPos feet) {
        int vd = viewChunks();
        int pcx = feet.getX() >> 4, pcz = feet.getZ() >> 4;
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (int cx = pcx - vd; cx <= pcx + vd; cx++) {
            for (int cz = pcz - vd; cz <= pcz + vd; cz++) {
                if (!mc.world.getChunkManager().isChunkLoaded(cx, cz)) continue;
                int x = (cx << 4) + 8, z = (cz << 4) + 8;
                BlockPos center = new BlockPos(x, mc.world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z), z);
                double d = flatDistance(feet, center);
                if (d <= radius.get() || d >= bestD) continue;
                boolean failed = false;
                for (BlockPos f : desertFailed) if (flatDistance(f, center) < 24) failed = true;
                if (failed || sandColumns(cx, cz) < DESERT_COLUMNS) continue;
                bestD = d;
                best = center;
            }
        }
        return best;
    }

    /** So viele Saeulen dieses Chunks haben Sand an der Oberflaeche (auch unter Kaktus, totem Busch, Schnee). */
    private int sandColumns(int cx, int cz) {
        int n = 0;
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                int x = (cx << 4) + dx, z = (cz << 4) + dz;
                int top = mc.world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z) - 1;
                for (int y = top; y >= top - 2; y--) {
                    m.set(x, y, z);
                    BlockState st = mc.world.getBlockState(m);
                    if (st.isOf(Blocks.SAND)) {
                        n++;
                        break;
                    }
                    if (!st.getCollisionShape(mc.world, m).isEmpty() && !st.isOf(Blocks.CACTUS)) break;
                }
            }
        }
        return n;
    }

    /** Sichtweite in Chunks (Einstellung, vom Server gedeckelt). */
    private int viewChunks() {
        return Math.max(2, mc.options.getClampedViewDistance());
    }

    /** Anteil der Chunks in Sichtweite, die schon geladen sind. */
    private double loadedShare() {
        int vd = viewChunks(), pcx = mc.player.getBlockX() >> 4, pcz = mc.player.getBlockZ() >> 4, n = 0, all = 0;
        for (int cx = pcx - vd; cx <= pcx + vd; cx++) {
            for (int cz = pcz - vd; cz <= pcz + vd; cz++) {
                all++;
                if (mc.world.getChunkManager().isChunkLoaded(cx, cz)) n++;
            }
        }
        return all == 0 ? 1 : n / (double) all;
    }

    private static double flatDistance(BlockPos a, BlockPos b) {
        return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
    }

    private int countSand() {
        return sandAround(mc.player.getBlockPos(), radius.get()).size();
    }

    /**
     * Normale Welt? Am Namen ist das nicht zu erkennen - HugoSMP nennt seine Welten anders als
     * {@code minecraft:overworld}. Also an den Eigenschaften: Himmelslicht und keine Decke (Nether hat
     * eine Decke, das End kein Himmelslicht).
     */
    private boolean overworld() {
        var dim = mc.world.getDimension();
        return dim.hasSkyLight() && !dim.hasCeiling();
    }

    /** In der Welt dieser Sorte: Debris im Nether (Decke, kein Himmelslicht), sonst die normale Welt. */
    private boolean rightWorld() {
        var dim = mc.world.getDimension();
        return kind().nether() ? dim.hasCeiling() && !dim.hasSkyLight() : overworld();
    }

    private String wrongWorld() {
        return kind().nether() ? "Nicht im Nether" : "Nicht in der normalen Welt";
    }

    /**
     * Aller abbaubare Sand im Umkreis: jede Saeule von ihrer Oberflaeche aus bis {@link #SURFACE_DEPTH} tief
     * (so wird auch Sand auf Duenen und Haengen weit ueber oder unter einem gefunden), dazu alles nah um
     * einen herum (Ueberhaenge, Gruben).
     */
    private List<BlockPos> sandAround(BlockPos feet, int r) {
        Set<BlockPos> found = new HashSet<>();
        BlockPos.Mutable m = new BlockPos.Mutable();
        int bottom = mc.world.getBottomY();
        for (int x = feet.getX() - r; x <= feet.getX() + r; x++) {
            for (int z = feet.getZ() - r; z <= feet.getZ() + r; z++) {
                int top = mc.world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z);
                for (int y = top - 1; y >= Math.max(bottom, top - 1 - kind().surfaceDepth()); y--) {
                    m.set(x, y, z);
                    if (candidate(m, null)) found.add(m.toImmutable());
                }
            }
        }
        int n = NEAR_SCAN;
        for (BlockPos b : BlockPos.iterate(feet.add(-n, -SCAN_DOWN, -n), feet.add(n, SCAN_UP, n))) {
            if (candidate(b, null)) found.add(b.toImmutable());
        }
        return clusters(found);
    }

    /** Nur Sand aus zusammenhaengenden Flaechen ab {@link #MIN_CLUSTER} Bloecken - einzelne Bloecke und Flecken lohnen den Weg nicht. */
    private List<BlockPos> clusters(Set<BlockPos> found) {
        List<BlockPos> keep = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        for (BlockPos start : found) {
            if (!seen.add(start)) continue;
            List<BlockPos> part = new ArrayList<>();
            ArrayDeque<BlockPos> queue = new ArrayDeque<>();
            queue.add(start);
            while (!queue.isEmpty()) {
                BlockPos c = queue.poll();
                part.add(c);
                for (Direction d : Direction.values()) {
                    BlockPos nb = c.offset(d);
                    if (found.contains(nb) && seen.add(nb)) queue.add(nb);
                }
            }
            if (part.size() >= kind().minCluster()) keep.addAll(part);
        }
        return keep;
    }

    // ------------------------------------------------------------------ Farmen

    private void farmTick() {
        if (!MacroScreens.passive(mc.currentScreen)) {
            diagnostics.work("waiting_screen");
            releaseKeys();
            return;
        }
        // Am Spawn auf eine Order warten: liefern, sobald es eine gibt - dann per /rtp weiter
        if (waitAtSpawn) {
            releaseKeys();
            mc.interactionManager.cancelBlockBreaking();
            if (!inventoryFull() || countFarm() == 0) {
                waitAtSpawn = false;
                startRtp("Geliefert");
                return;
            }
            if (orderCooldown == 0) startOrder();
            else if (orderCooldown % 600 == 0) info("Inventar voll - warte am Spawn auf eine " + kind().unit() + "-Order (%d s).", orderCooldown / 20);
            return;
        }
        if (!rightWorld()) {
            startRtp(wrongWorld());
            return;
        }
        // Wenig Leben durch einen Mob: nicht riskieren - zum Spawn, dort heilen
        if (mobDanger()) {
            startSpawn(String.format(Locale.ROOT, "Nur noch %.0f Leben", mc.player.getHealth()));
            return;
        }
        // In Lava: nur rausschwimmen - kein Shop, kein Essen, kein Liefern (ein Menue in der Lava waere der Tod)
        if (kind().nether() && (mc.player.isInLava() || debris.lavaTicks() > 0)) {
            tickAncientTunnel();
            return;
        }
        // Drops zaehlen als Fortschritt
        int sand = countFarm();
        if (sand > lastSandCount) {
            int amount = sand - lastSandCount;
            harvested += amount;
            if (kind().nether()) {
                ancientHarvestRate.collected(System.nanoTime(), amount);
                debris.acknowledgePickup(amount);
            }
            if (diagnostics.recording()) diagnostics.event("inventory_gain", Map.of("items", amount, "harvested", harvested));
            sandAt = System.currentTimeMillis(); // nur die 30-s-/rtp-Uhr - der Zielwechsel zaehlt den Abbau
            desertWalk = false; // angekommen: es gibt Sand
            avoidedHere = 0;
        }
        lastSandCount = sand;
        desertProgress();

        boolean standing = mc.player.isOnGround() && !mc.player.isTouchingWater();
        if (standing && tryUrgentTotemRefill(Phase.FARM)) return;
        if (standing && tryRepair(Phase.FARM)) return;

        // Debris: Inventar voll mit Muell - erst wegwerfen (Platz fuers Debris), nicht gleich liefern
        if (kind().nether() && inventoryFull() && trashSlots() > 0 && mc.player.isOnGround() && !atSpawn()) {
            mc.interactionManager.cancelBlockBreaking();
            releaseKeys();
            info("Kein Platz mehr fuer Debris - werfe %d Plaetze Muell weg.", trashSlots());
            dropTrash = true;
            phase = Phase.DROP;
            return;
        }
        // Voll, aber nichts zu liefern (und nichts zu werfen): einfach weiter - nie stehen bleiben
        if (inventoryFull() && countFarm() > 0) {
            mc.interactionManager.cancelBlockBreaking();
            releaseKeys();
            if (orderCooldown > 0) {
                // Kurz warten und hier nochmal versuchen (nicht zum Spawn) - es gibt immer eine Order
                if (orderCooldown % 100 == 0) info("Inventar voll - suche die " + kind().unit() + "-Order gleich nochmal (%d s).", orderCooldown / 20);
                return;
            }
            startOrder();
            return;
        }
        // 3 Plaetze Muell: wegwerfen (hinter sich und schraeg hoch - nicht dahin, wo er weiter abbaut)
        // Debris: nur wegwerfen, wenn Platz gebraucht wird (Debris, Totem-Nachkauf) - sonst bleibt alles drin
        boolean wantDrop = kind().nether() ? trashSlots() > 0 && needRoom() : trashSlots() >= TRASH_SLOTS || extraTotems();
        if (standing && wantDrop && !atSpawn()) {
            mc.interactionManager.cancelBlockBreaking();
            releaseKeys();
            target = null;
            path.clear();
            info("%d Plaetze Muell - werfe ihn weg.", trashSlots());
            dropTrash = true;
            phase = Phase.DROP;
            return;
        }
        // Essen, Flaschen oder Schaufel fehlen: im /shop nachkaufen - braucht Platz, sonst erst den Sand liefern
        if (standing && shopCooldown == 0 && shopNeeded()) {
            if (freeSlots() < SHOP_ROOM && countFarm() > 0 && !due("totem", shopTotemNeeded())) {
                if (orderCooldown == 0) {
                    info("Zu wenig Platz fuer den Nachkauf - liefere erst den " + kind().unit() + ".");
                    startOrder();
                    return;
                }
            } else {
                startShopping(false);
                return;
            }
        }
        // Essen vor dem Warten aufs Totem: wer ohne Totem stehen bleibt, darf dabei nicht verhungern
        if (mc.player.getHungerManager().getFoodLevel() <= EAT_AT && mc.player.isOnGround()) {
            if (findFood() >= 0) {
                startEating();
                return;
            }
            if (!noFoodTold && !shopFoodEnabled()) {
                noFoodTold = true;
                warning("Kein Essen dabei.");
            }
        }
        if (waitForTotem()) return;

        // Keine Schaufel: nicht farmen (auch kein /rtp) - stehen bleiben, bis der Kauf im /ah klappt
        if ((buyInShop.get() || ancient) && bestShovel() < 0 && !mc.player.isTouchingWater()) {
            missingWhat = "kein brauchbares Werkzeug (Reparatur?)";
            mc.interactionManager.cancelBlockBreaking();
            releaseKeys();
            target = null;
            path.clear();
            selectShovel(); // meldet einmal
            spotTicks = 0; // ohne Werkzeug zaehlt die Uhr nicht
            spotHarvest = harvested;
            return;
        }
        // Sand/Holz: alle 3 min mindestens sand-per-3min - sonst lohnt die Stelle nicht, weiter (Debris ist dafuer zu selten)
        if (!kind().nether() && ++spotTicks >= SPOT_TICKS) {
            int got = harvested - spotHarvest;
            spotTicks = 0;
            spotHarvest = harvested;
            if (got < spotMin.get()) {
                startRtp("In 3 min nur " + got + " " + kind().unit() + " (unter " + spotMin.get() + ")");
                return;
            }
        }
        // Ins Wasser gefallen: hochschwimmen, raus - und haengt er zu lange drin, woanders hin
        if (mc.player.isTouchingWater()) {
            if (++inWater > WATER_LIMIT) {
                startRtp("Haengt im Wasser fest");
                return;
            }
            mc.options.jumpKey.setPressed(true);
        } else {
            inWater = 0;
        }

        // Debris: Tunnel im Nether - eigene Logik (Anti-ESP, Lava, gesprengte Gegend)
        if (kind().nether()) {
            if (ancientSellAt.get() > 0 && countFarm() >= ancientSellAt.get() && orderCooldown == 0 && standing) {
                mc.interactionManager.cancelBlockBreaking();
                releaseKeys();
                info("%d Debris dabei - liefere an die hoechste Order.", countFarm());
                startOrder();
                return;
            }
            tickAncientTunnel();
            return;
        }

        if (System.currentTimeMillis() - sandAt > RTP_NO_SAND_MS) {
            startRtp("Seit 30 s kein " + kind().unit());
            return;
        }
        if (System.currentTimeMillis() - progressAt > IDLE_MS) {
            switchTarget();
            return;
        }

        // Aktuelles Ziel abbauen
        if (target != null) {
            if (!stillMinable(target)) {
                target = null;
                mc.interactionManager.cancelBlockBreaking();
            } else {
                mineTarget();
                return;
            }
        }

        // Hochbauen laeuft
        if (climbY != Integer.MIN_VALUE) {
            climbTick();
            return;
        }
        // Weg laufen (zu einem Block oder einem Drop)
        if (!path.isEmpty()) {
            if (pathFor != null && !candidate(pathFor, null) || pathItem != null && !pathItem.isAlive()) {
                path.clear();
            } else {
                // Unterwegs schon in Reichweite: gleich abbauen
                if (pathFor != null && reachableNow(pathFor)) {
                    path.clear();
                    startMining(pathFor);
                    return;
                }
                followPath();
                return;
            }
        }
        pathFor = null;
        pathItem = null;
        farWalk = false;
        releaseMovement();
        // Am Fuss der Kante angekommen: jetzt hochbauen
        if (climbAfterPath != Integer.MIN_VALUE) {
            startClimb(climbAfterPath);
            climbAfterPath = Integer.MIN_VALUE;
            return;
        }

        // Holz: Baum fertig (kein Stamm mehr) - erst alle Drops einsammeln, dann der naechste Baum
        if (kind().trees()) {
            if (tree != null && !treeLeft()) {
                tree = null;
                collectTree = true;
                collectTicks = TREE_COLLECT_WAIT;
            }
            if (collectTree) {
                if (descendPillar()) return;
                if (planToItem()) return;
                if (--collectTicks > 0) return; // Drops fliegen noch
                collectTree = false;
                info("Baum fertig und eingesammelt - naechster.");
            }
            // Naechster Baum: unten anfangen, ins Loch gehen, von dort weiter
            if (tree == null) pickTree();
            if (tree != null && treeStep()) return;
        }
        // Viele Drops liegen herum: erst einsammeln (sonst liegen sie in den Gruben und verschwinden nach 5 min) - beim Holz erst nach dem Baum
        if (!kind().trees() && looseItems(mc.player.getBlockPos()).size() >= COLLECT_AT && planToItem()) return;
        // Bahn: 3 breit in Blickrichtung abtragen, dann einen Schritt vor
        if (lane == null && kind().lanes()) lane = bestLane(mc.player.getBlockPos(), null);
        if (lane != null && kind().lanes() && laneTurns <= MAX_LANE_TURNS) {
            BlockPos next = stripTarget();
            if (next != null) {
                laneTurns = 0;
                startMining(next);
                return;
            }
            if (stepForward()) {
                laneTurns = 0;
                return;
            }
            if (turnLane()) {
                laneTurns++;
                return;
            }
        }
        laneTurns = 0;
        // Reste in Reichweite (ausserhalb der Bahn)
        BlockPos here = bestReachable();
        if (here != null) {
            startMining(here);
            return;
        }
        // Drops in der Naehe einsammeln (Holz: erst wenn der Baum fertig ist)
        if ((tree == null || !kind().trees()) && planToItem()) return;
        // Zum naechsten Sand laufen
        if (planToSand()) return;
        // Sand zu hoch oben (Kante, Hang): hinlaufen und hochbauen
        if (planClimb()) return;
        // Weiter weg (doppelter Umkreis) noch viel Sand: hinlaufen statt /rtp
        if (planFar()) return;
        // Wueste in Sichtweite: hinlaufen statt /rtp
        if (planDesert()) return;
        // Holz: der Rest dieses Baums ist nicht zu erreichen - liegen lassen, einsammeln, naechster Baum
        if (kind().trees() && tree != null) {
            for (BlockPos b : tree) if (farmBlock(mc.world.getBlockState(b))) avoid.add(b);
            tree = null;
            collectTree = true;
            collectTicks = TREE_COLLECT_WAIT;
            info("Rest vom Baum nicht erreichbar - lasse ihn stehen.");
            return;
        }
        startRtp(harvested > 0 ? "Hier ist kein erreichbarer " + kind().unit() + " mehr" : "Kein erreichbarer " + kind().unit());
    }

    /**
     * Seit 10 s kein Sand ins Inventar: aktuelles Ziel und Weg aufgeben (und meiden), neue Bahn in eine
     * andere Richtung - die Suche nimmt dann den naechsten Sand.
     */
    private void tickAncientTunnel() {
        String reason = debris.tick(debrisY.get(), debrisRadius.get());
        if (reason == null) {
            pickupDelay = 0;
            return;
        }
        boolean lavaStalled = reason.startsWith("Lava");
        if (diagnostics.recording() && pickupDelay == 0) diagnostics.event("tunnel_exit", Map.of("reason", reason,
            "cause", lavaStalled ? "lava_stalled" : reason.startsWith("Kommt hier") ? "work_stall" : reason.startsWith("Komme") ? "depth_unreachable"
                : reason.startsWith("Nur ") ? "sparse_spot_survey" : reason.startsWith("Kein sicher erreichbarer, ergiebiger Finder")
                    ? "spot_cluster_exhausted" : reason.contains("geschuetzt") ? "blocked_breaks" : "no_tunnel_route"));
        if (!lavaStalled && debris.looseDebris() && ++pickupDelay < PICKUP_DELAY) {
            if (pickupDelay == 1) info("%s - hebe erst das Debris auf.", reason);
            diagnostics.work("pickup_before_rtp");
            debris.collectOnly();
            return;
        }
        pickupDelay = 0;
        startRtp(reason);
    }

    private void switchTarget() {
        progress();
        mc.interactionManager.cancelBlockBreaking();
        if (target != null) avoid.add(target);
        if (pathFor != null) avoid.add(pathFor);
        if (pathItem != null) ignoredItems.add(pathItem.getId());
        target = null;
        path.clear();
        pathFor = null;
        pathItem = null;
        Direction old = lane;
        lane = null;
        shiftSteps = 0;
        afterShift = null;
        laneTurns = 0;
        climbY = Integer.MIN_VALUE;
        climbAfterPath = Integer.MIN_VALUE;
        releaseMovement();
        BlockPos feet = mc.player.getBlockPos();
        Direction other = bestLane(feet, old);
        if (other != null) lane = other;
        info("Seit 10 s kein " + kind().unit() + " - nehme ein anderes Ziel.");
    }

    /**
     * Auf dem Weg zur Wueste: jeder Block naeher heran zaehlt wie Sand - die 30-s-/rtp-Uhr, der 10-s-Zielwechsel und
     * das 3-min-Fenster fangen von vorn an. Haengt er fest oder laeuft im Kreis, kommt er nicht naeher und die Uhren
     * laufen normal ab.
     */
    private void desertProgress() {
        if (!desertWalk || desertGoal == null) return;
        double d = flatDistance(mc.player.getBlockPos(), desertGoal);
        if (d < desertBest - 1) {
            desertBest = d;
            freshSand();
            spotTicks = 0;
            spotHarvest = harvested;
        }
    }

    /** Fortschritt: die 10 s ohne Sand fangen von vorn an. */
    private void progress() {
        progressAt = System.currentTimeMillis();
    }

    /** Sand bekommen oder frisch angefangen: beide Uhren von vorn (10 s Zielwechsel, 30 s /rtp). */
    private void freshSand() {
        progress();
        sandAt = progressAt;
    }

    private void releaseMovement() {
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        if (!mc.player.isTouchingWater()) mc.options.jumpKey.setPressed(false);
    }

    private void startMining(BlockPos b) {
        // Schon einmal abgebaut, ohne dass Sand von oben nachrutschen konnte, und wieder da: der Server hat ihn zurueckgesetzt
        if (mined.remove(b)) {
            if (fails.merge(b.toImmutable(), 1, Integer::sum) >= BLOCK_FAILS) {
                avoid.add(b.toImmutable());
                if (++avoidedHere >= PROTECTED_LIMIT) startRtp("Der Server laesst hier nichts abbauen (geschuetzt?)");
                return;
            }
        }
        if (kind().trees() && tree == null) setTree(b);
        target = b.toImmutable();
        breakingTicks = 0;
        targetTicks = 0;
        retargetedFrom = null;
    }

    private void mineTarget() {
        releaseMovement();
        if (!selectShovel()) return;
        // Bricht seit 3 s nicht (Blick kommt nicht hin, zwei Bloecke verdecken sich gegenseitig ...): aufgeben, naechster
        if (++targetTicks > TARGET_LIMIT) {
            giveUp(target);
            return;
        }
        Vec3d center = Vec3d.ofCenter(target);
        head.lookAt(mc.player, center);
        // Nachgerutschter Sand liegt jetzt vor dem Ziel: den nehmen, den man ohnehin anschaut
        BlockHitResult hit = MacroScreens.look(mc);
        if (hit != null && !hit.getBlockPos().equals(target) && !hit.getBlockPos().equals(retargetedFrom) && retargetedFrom == null && candidate(hit.getBlockPos(), mc.player.getBlockPos())
            && hit.getBlockPos().getSquaredDistance(target) <= 3) {
            // Nur einmal umschwenken und nie zurueck - sonst springt er zwischen zwei Bloecken hin und her,
            // und ohne Effizienz faengt der Abbau jedes Mal von vorn an
            retargetedFrom = target;
            target = hit.getBlockPos().toImmutable();
            breakingTicks = 0;
        }
        // Schnee/Gras auf dem Ziel: erst die Decke weg (geht mit der Schaufel sofort)
        BlockHitResult aim = MacroScreens.look(mc);
        if (aim != null && aim.getType() == HitResult.Type.BLOCK && !aim.getBlockPos().equals(target)
            && (aim.getBlockPos().getManhattanDistance(target) == 1 && cover(aim.getBlockPos()) || kind().trees() && leaves(aim.getBlockPos()))) {
            if (mc.interactionManager.updateBlockBreakingProgress(aim.getBlockPos(), MacroScreens.look(mc).getSide())) mc.player.swingHand(Hand.MAIN_HAND);
            breakingTicks = 0;
            return;
        }
        if (!crosshairOn(target)) {
            if (head.aligned(mc.player, AIM_TOLERANCE)) {
                // Blick ist da, trifft aber etwas anderes: von hier aus nicht sichtbar
                if (++breakingTicks > 20) giveUp(target);
            }
            return;
        }
        BlockState s = mc.world.getBlockState(target);
        float delta = s.calcBlockBreakingDelta(mc.player, mc.world, target);
        int expected = delta > 0 ? (int) Math.ceil(1 / delta) : 100;
        if (++breakingTicks > expected * 3 / 2 + 20) {
            giveUp(target);
            return;
        }
        Direction side = MacroScreens.look(mc).getSide();
        if (mc.interactionManager.updateBlockBreakingProgress(target, side)) {
            mc.world.spawnBlockBreakingParticle(target, side);
            mc.player.swingHand(Hand.MAIN_HAND);
        }
        if (mc.world.getBlockState(target).isAir()) {
            progress(); // Zielwechsel richtet sich nach dem Abbau, nicht nach dem Aufsammeln
            if (!(mc.world.getBlockState(target.up()).getBlock() instanceof FallingBlock)) mined.add(target);
            target = null;
            // Gleich weiter zum naechsten Block der Bahn - kein leerer Tick dazwischen
            if (lane != null && kind().lanes() && path.isEmpty()) {
                BlockPos next = stripTarget();
                if (next != null) {
                    startMining(next);
                    if (target != null) head.lookAt(mc.player, Vec3d.ofCenter(target));
                }
            }
        }
    }

    /** Ging nicht kaputt oder ist nicht zu treffen: nach {@link #BLOCK_FAILS} Versuchen meiden. */
    private void giveUp(BlockPos b) {
        mc.interactionManager.cancelBlockBreaking();
        target = null;
        if (fails.merge(b, 1, Integer::sum) >= BLOCK_FAILS) {
            avoid.add(b);
            if (++avoidedHere >= PROTECTED_LIMIT) startRtp("Der Server laesst hier nichts abbauen (geschuetzt?)");
        }
    }

    private boolean stillMinable(BlockPos b) {
        return farmBlock(mc.world.getBlockState(b)) && !avoid.contains(b) && safeToMine(b, mc.player.getBlockPos());
    }

    /**
     * Von der aktuellen Stelle aus abbaubar - der, zu dem der Kopf am wenigsten drehen muss (so faellt
     * nachrutschender Sand immer wieder in dasselbe Feld und der Blick bleibt fast stehen), bei Gleichstand
     * der hoehere und naehere.
     */
    private BlockPos bestReachable() {
        BlockPos feet = mc.player.getBlockPos();
        Vec3d eye = mc.player.getEyePos();
        double reach = mc.player.getBlockInteractionRange() - 0.3;
        int r = (int) Math.ceil(reach);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockPos b : BlockPos.iterate(feet.add(-r, -r, -r), feet.add(r, r + 1, r))) {
            if (!candidate(b, feet)) continue;
            double d = eye.distanceTo(Vec3d.ofCenter(b));
            if (d > reach) continue;
            double score = turn(eye, b) + d * 3 - (b.getY() - feet.getY()) * 2;
            if (score >= bestScore || !visible(eye, b)) continue;
            bestScore = score;
            best = b.toImmutable();
        }
        return best;
    }

    // ------------------------------------------------------------------ Bahn-Muster

    /**
     * Naechster Block der Bahn - wie ein Spieler, der eine Duene abtraegt: die Saeule direkt vor einem
     * zuerst, dann links und rechts neben einem, dann die beiden schraeg vorn. In jeder Saeule von den
     * Fuessen an aufwaerts (unten weg, der Rest rutscht ins selbe Feld nach - der Kopf bleibt fast stehen),
     * zuletzt der Boden. Alles liegt direkt neben einem, die Drops fallen in Greifweite.
     */
    private BlockPos stripTarget() {
        BlockPos s = mc.player.getBlockPos();
        Direction left = lane.rotateYCounterclockwise(), right = lane.rotateYClockwise();
        BlockPos f = s.offset(lane);
        int[] heights = {0, 1, 2, 3, -1};
        Vec3d eye = mc.player.getEyePos();
        double reach = mc.player.getBlockInteractionRange() - 0.3;
        // Zuerst die Saeule vorn - dann von den vier daneben die, zu der der Kopf am wenigsten drehen muss
        BlockPos front = columnTarget(f, heights, s, eye, reach);
        if (front != null) return front;
        BlockPos best = null;
        double bestTurn = Double.MAX_VALUE;
        for (BlockPos col : new BlockPos[] {s.offset(left), s.offset(right), f.offset(left), f.offset(right)}) {
            BlockPos b = columnTarget(col, heights, s, eye, reach);
            if (b == null) continue;
            double t = turn(eye, b);
            if (t < bestTurn) {
                bestTurn = t;
                best = b;
            }
        }
        return best;
    }

    /** Der unterste abbaubare Block dieser Saeule (Fuesse, Kopf, darueber, zuletzt Boden), der zu sehen und zu erreichen ist. */
    private BlockPos columnTarget(BlockPos col, int[] heights, BlockPos s, Vec3d eye, double reach) {
        for (int h : heights) {
            BlockPos b = col.up(h);
            if (!candidate(b, s) || eye.distanceTo(Vec3d.ofCenter(b)) > reach || !visible(eye, b)) continue;
            return b.toImmutable();
        }
        return null;
    }

    /** Die Saeule vor einem ist frei: einen Schritt vor (auch eine Stufe hoch oder runter) - solange vorn noch Sand ist. */
    private boolean stepForward() {
        BlockPos s = mc.player.getBlockPos();
        if (laneSand(s, lane) == 0) return false;
        BlockPos f = s.offset(lane), next = null;
        if (standable(f)) next = f;
        else if (standable(f.down()) && free(f.up())) next = f.down();
        else if (standable(f.up()) && free(s.up(2))) next = f.up();
        if (next == null) return false;
        path.clear();
        path.add(next);
        pathFor = null;
        pathItem = null;
        lastPos = mc.player.getEntityPos();
        walkStuck = 0;
        if (shiftSteps > 0 && --shiftSteps == 0 && afterShift != null) {
            // Versetzt: jetzt in Gegenrichtung zurueck (wie beim Rasenmaehen)
            lane = afterShift;
            afterShift = null;
        }
        return true;
    }

    /**
     * Bahn zu Ende (vorn kein Sand oder kein Durchkommen): 3 zur Seite versetzen und in Gegenrichtung
     * zurueck - zur Seite mit mehr Sand. Sonst irgendeine Richtung mit Sand.
     */
    private boolean turnLane() {
        BlockPos s = mc.player.getBlockPos();
        Direction old = lane;
        Direction side = null;
        int best = 0;
        for (Direction d : new Direction[] {old.rotateYClockwise(), old.rotateYCounterclockwise()}) {
            int n = laneSand(s, d);
            if (n > best && canGo(s, d)) {
                best = n;
                side = d;
            }
        }
        if (side != null) {
            lane = side;
            shiftSteps = LANE_WIDTH;
            afterShift = old.getOpposite();
            return true;
        }
        Direction other = bestLane(s, old);
        if (other != null) {
            lane = other;
            shiftSteps = 0;
            afterShift = null;
            return true;
        }
        return false;
    }

    /** Richtung mit dem meisten Sand voraus (ohne {@code not}); null = nirgends. */
    private Direction bestLane(BlockPos s, Direction not) {
        Direction best = null;
        int bestN = 0;
        for (Direction d : HORIZONTAL) {
            if (d == not) continue;
            int n = laneSand(s, d);
            if (n > bestN && canGo(s, d)) {
                bestN = n;
                best = d;
            }
        }
        return best;
    }

    /** Vorn frei, abbaubar oder eine Stufe - also kommt man in diese Richtung weiter. */
    private boolean canGo(BlockPos s, Direction d) {
        BlockPos f = s.offset(d);
        for (BlockPos c : new BlockPos[] {f, f.up()}) {
            if (!free(c) && !candidate(c, s)) return false;
        }
        return true;
    }

    /** Sand in der Bahn voraus: {@link #LANE_AHEAD} Felder weit, 3 breit, vom Boden bis 3 ueber den Fuessen (so hoch reicht er). */
    private int laneSand(BlockPos s, Direction d) {
        Direction side = d.rotateYClockwise();
        int n = 0;
        for (int a = 1; a <= LANE_AHEAD; a++) {
            for (int w = -1; w <= 1; w++) {
                BlockPos col = s.offset(d, a).offset(side, w);
                for (int h = -1; h <= 3; h++) { // hoeher kommt er vom Boden nicht ran - das waere eine Bahn ohne Ernte
                    if (candidate(col.up(h), null)) n++;
                }
            }
        }
        return n;
    }

    /** So weit (Grad) muesste der Kopf zum Block drehen. */
    private double turn(Vec3d eye, BlockPos b) {
        Vec3d d = Vec3d.ofCenter(b).subtract(eye);
        double yaw = Math.toDegrees(Math.atan2(-d.x, d.z)), pitch = -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        return Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(yaw - mc.player.getYaw())) + Math.abs(pitch - mc.player.getPitch());
    }

    private boolean reachableNow(BlockPos b) {
        Vec3d eye = mc.player.getEyePos();
        return mc.player.isOnGround() && eye.distanceTo(Vec3d.ofCenter(b)) <= mc.player.getBlockInteractionRange() - 0.3
            && safeToMine(b, mc.player.getBlockPos()) && visible(eye, b);
    }

    /**
     * Ein Sandblock, den man gefahrlos abbauen darf. {@code stand}: von dort aus wird abgebaut - dann
     * nichts in der eigenen Saeule (unter den Fuessen faellt man, darueber erstickt einen der Fallsand).
     */
    private boolean candidate(BlockPos b, BlockPos stand) {
        // Holz: erst diesen Baum fertig machen - andere Baeume zaehlen so lange nicht
        if (tree != null && kind().trees() && !tree.contains(b)) return false;
        if (!farmBlock(mc.world.getBlockState(b)) || avoid.contains(b)) return false;
        // Nur Sand aus einer Flaeche ab MIN_CLUSTER Bloecken - einzelne Bloecke und kleine Flecken sind kein Ziel
        if (!bigPatch(b)) return false;
        return safeToMine(b, stand);
    }

    /**
     * Gehoert der Sandblock zu einer zusammenhaengenden Flaeche von mindestens {@link #MIN_CLUSTER} Bloecken?
     * Gezaehlt wird nur bis dahin; das Ergebnis gilt fuer den ganzen Fleck und wird kurz gemerkt.
     */
    private boolean bigPatch(BlockPos b) {
        Boolean known = patchCache.get(b);
        if (known != null) return known;
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        BlockPos start = b.toImmutable();
        seen.add(start);
        queue.add(start);
        boolean big = seen.size() >= kind().minCluster(); // Holz: schon ein einzelner Stamm zaehlt
        while (!queue.isEmpty()) {
            BlockPos c = queue.poll();
            for (Direction d : Direction.values()) {
                BlockPos nb = c.offset(d);
                if (seen.contains(nb) || !farmBlock(mc.world.getBlockState(nb))) continue;
                seen.add(nb);
                queue.add(nb);
                if (seen.size() >= kind().minCluster()) {
                    big = true;
                    break;
                }
            }
            if (big) break;
        }
        for (BlockPos c : seen) patchCache.put(c, big);
        return big;
    }

    private boolean safeToMine(BlockPos b, BlockPos stand) {
        if (stand != null && b.getX() == stand.getX() && b.getZ() == stand.getZ() && (!kind().trees() || b.getY() < stand.getY())) return false;
        // Hoechstens einen Block unter den Fuessen: so bleibt jede Grube 1 tief - man kommt immer wieder heraus,
        // steht nie auf einer Saeule, und die Drops liegen erreichbar
        if (stand != null && b.getY() < stand.getY() - 1) return false;
        if (kind().fluidSafe()) {
        // Der Stapel, der nachrutscht, darf nirgends an Wasser oder Lava liegen - sonst laeuft es in die Grube
        BlockPos c = b;
        for (int i = 0; i < 64; i++) {
            for (Direction d : Direction.values()) {
                if (d == Direction.DOWN && i > 0) continue;
                if (!mc.world.getBlockState(c.offset(d)).getFluidState().isEmpty()) return false;
            }
            BlockPos up = c.up();
            if (!(mc.world.getBlockState(up).getBlock() instanceof FallingBlock)) break;
            if (stand != null && up.getX() == stand.getX() && up.getZ() == stand.getZ()) return false;
            c = up;
        }
        }
        // Mindestens eine Seite frei - sonst ist er eingeschlossen und nicht zu sehen
        for (Direction d : Direction.values()) {
            BlockPos n = b.offset(d);
            if (mc.world.getBlockState(n).getCollisionShape(mc.world, n).isEmpty() || cover(n)) return true;
        }
        return false;
    }

    private boolean visible(Vec3d eye, BlockPos b) {
        Vec3d from = eye, to = Vec3d.ofCenter(b);
        for (int k = 0; k < 6; k++) {
            BlockHitResult hit = mc.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.OUTLINE,
                RaycastContext.FluidHandling.NONE, mc.player));
            if (hit.getType() != HitResult.Type.BLOCK) return false;
            if (hit.getBlockPos().equals(b)) return true;
            // Schnee (oder Gras, ein toter Busch) liegt direkt auf/an dem Sand: zaehlt als sichtbar - die Decke wird zuerst weggehauen
            if (hit.getBlockPos().getManhattanDistance(b) == 1 && cover(hit.getBlockPos())) return true;
            // Holz: Laub davor wird beim Abbau weggehauen - dahinter weiterschauen
            if (!kind().trees() || !leaves(hit.getBlockPos())) return false;
            Vec3d step = to.subtract(hit.getPos()).normalize().multiply(0.1);
            from = hit.getPos();
            for (int n = 0; n < 20 && BlockPos.ofFloored(from).equals(hit.getBlockPos()); n++) from = from.add(step);
        }
        return false;
    }

    /** Duenne Decke auf dem Sand, die sofort weggeht: Schnee (nicht der volle Block), Gras, tote Bueschen. */
    private boolean cover(BlockPos c) {
        BlockState st = mc.world.getBlockState(c);
        if (kind().trees() && st.isIn(BlockTags.LEAVES)) return true;
        return lowSnow(st) || st.isReplaceable() && st.getFluidState().isEmpty() && !(st.getBlock() instanceof FallingBlock);
    }

    /** Schneeschicht, die kein voller Block ist - man geht darauf/durch, sie ist kein Boden. */
    private static boolean lowSnow(BlockState st) {
        return st.isOf(Blocks.SNOW) && st.get(SnowBlock.LAYERS) < 8;
    }

    private boolean crosshairOn(BlockPos b) {
        BlockHitResult hit = MacroScreens.look(mc);
        return hit != null && hit.getBlockPos().equals(b);
    }

    // ------------------------------------------------------------------ Freigraben

    /**
     * Steckt er in einem Block (Sand/Kies ist auf ihn gerutscht - Erstickungsschaden): sofort freigraben, vor allem
     * anderen. Abgebaut wird, worin Kopf oder Fuesse stecken - ohne auf das Fadenkreuz zu warten, er steht ja drin.
     * @return true, solange gegraben wird
     */
    private boolean digFree() {
        if (!mc.player.isInsideWall()) {
            if (buriedTold) mc.interactionManager.cancelBlockBreaking();
            buriedTold = false;
            return false;
        }
        BlockPos head = BlockPos.ofFloored(mc.player.getEyePos()), feet = mc.player.getBlockPos();
        BlockPos block = null;
        for (BlockPos c : new BlockPos[] {head, feet}) {
            BlockState st = mc.world.getBlockState(c);
            if (!st.getCollisionShape(mc.world, c).isEmpty() && st.getHardness(mc.world, c) >= 0) {
                block = c;
                break;
            }
        }
        if (block == null) return false;
        if (!buriedTold) {
            buriedTold = true;
            warning("Steckt im Block (Erstickungsgefahr) - grabe mich frei.");
        }
        releaseMovement();
        // Nie ohne Schaufel abbauen: ohne geht es normal weiter (Kauf im /ah), statt mit der Hand zu graben
        if (!selectShovel()) return false;
        this.head.lookAt(mc.player, Vec3d.ofCenter(block));
        if (mc.interactionManager.updateBlockBreakingProgress(block, Direction.DOWN)) mc.player.swingHand(Hand.MAIN_HAND);
        return true;
    }

    // ------------------------------------------------------------------ Muell: /sell, sonst vor dem /rtp wegwerfen

    /**
     * Muell auf Platz {@code i}: alles, was er zum Farmen nicht braucht. Bleibt nur: Sand, Schaufeln, Essen,
     * Erfahrungsflaschen (Reparatur), Totems und der groesste Stapel Bloecke zum Hochbauen.
     */
    private boolean trash(PlayerInventory inv, int i) {
        ItemStack s = inv.getStack(i);
        // Auch die normale Ersatzhacke fuer riskante 3×3-Flaechen behalten.
        if (ancient && s.isIn(ItemTags.PICKAXES)) return false;
        // Debris: Platz gebraucht und sonst nichts zu werfen - auch doppelte Vorraete (nie stehen bleiben)
        if (kind().nether() && spare(inv, i) && needRoom()) return true;
        if (s.isEmpty() || farmItem(s) || isTool(s) || goodFood(s)) return false;
        // Totems: nur so viele im Inventar behalten (dazu das in der Nebenhand) - mehr nimmt dem Sand den Platz
        if (s.isOf(Items.TOTEM_OF_UNDYING)) return !keptTotem(inv, i, totemStock());
        if (s.isOf(Items.EXPERIENCE_BOTTLE)) return false;
        return !(PILLAR_BLOCKS.contains(s.getItem()) && i == pillarStack(inv));
    }

    /**
     * Entbehrlich, wenn Platz gebraucht wird: Essen und Erfahrungsflaschen ausser dem groessten Stapel, Spitzhacken
     * ausser den zwei besten (sonst sammeln sich abgenutzte an, bis nichts mehr passt).
     */
    private boolean spare(PlayerInventory inv, int i) {
        ItemStack s = inv.getStack(i);
        if (s.isEmpty() || farmItem(s)) return false;
        if (goodFood(s)) return i != biggest(inv, Farmer::goodFood);
        if (s.isOf(Items.EXPERIENCE_BOTTLE)) return i != biggest(inv, st -> st.isOf(Items.EXPERIENCE_BOTTLE));
        if (isTool(s)) {
            int better = 0;
            for (int j = 0; j < 36; j++) {
                if (j == i || !isTool(inv.getStack(j))) continue;
                double a = toolScore(inv.getStack(j)), b = toolScore(s);
                if (a > b || a == b && j < i) better++;
            }
            return better >= 2;
        }
        return false;
    }

    /** Platz des groessten Stapels, auf den {@code what} passt; -1 = keiner. */
    private static int biggest(PlayerInventory inv, java.util.function.Predicate<ItemStack> what) {
        int best = -1, most = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (what.test(s) && s.getCount() > most) {
                most = s.getCount();
                best = i;
            }
        }
        return best;
    }

    /** Gehoert das Totem auf Platz {@code i} zu den ersten {@link #TOTEM_STOCK} im Inventar (Schnellleiste zuerst)? */
    private static boolean keptTotem(PlayerInventory inv, int i, int stock) {
        int before = 0;
        for (int j = 0; j < i; j++) if (inv.getStack(j).isOf(Items.TOTEM_OF_UNDYING)) before += inv.getStack(j).getCount();
        return before < stock;
    }

    /** Mehr Totems im Inventar als erlaubt? */
    private boolean extraTotems() {
        return totems() > totemStock();
    }

    /** Der groesste Stapel Bloecke zum Hochbauen - der bleibt. -1 = keiner. */
    private static int pillarStack(PlayerInventory inv) {
        int best = -1, most = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (PILLAR_BLOCKS.contains(s.getItem()) && s.getCount() > most) {
                most = s.getCount();
                best = i;
            }
        }
        return best;
    }

    /**
     * Debris: wird gerade Platz gebraucht? Kein Platz mehr fuer Debris (voll), weniger als {@link #KEEP_FREE} leere
     * Plaetze, oder es fehlen Totems und fuer den
     * Nachkauf ist zu wenig frei (Totems stapeln nicht - jedes braucht einen Platz).
     */
    private boolean needRoom() {
        if (inventoryFull() || freeSlots() < KEEP_FREE) return true;
        if (freeSlots() == 0 && due("xp", shopXpNeeded())) return true;
        return due("totem", totemRestockEnabled() && totems() < totemRefillThreshold())
            && freeSlots() <= totemStock() - totems();
    }

    private int trashSlots() {
        PlayerInventory inv = mc.player.getInventory();
        int n = 0;
        for (int i = 0; i < 36; i++) if (trash(inv, i)) n++;
        return n;
    }

    /**
     * Muell wegwerfen - ein Stapel pro Tick. Erst hinter sich und schraeg nach oben schauen: die Sachen fliegen
     * ein paar Bloecke weit weg von da, wo er weiter abbaut, und er sammelt sie nicht wieder auf.
     * @return true, solange geworfen wird
     */
    private boolean dropTrashTick() {
        if (!dropTrash) return false;
        // Am Spawn nichts droppen (der Server verbietet es) - der Muell fliegt spaeter draussen raus
        if (atSpawn()) {
            dropTrash = false;
            dropAim = 0;
            return false;
        }
        // Schraeg nach oben werfen: die Sachen fliegen ein paar Bloecke weit und landen nicht vor seinen Fuessen,
        // wo er sie beim Warten auf den Teleport wieder aufsaugen wuerde (Sand-Drops sammelt er nur ein, wenn es Sand ist)
        if (dropAim == 0) dropYaw = (lane != null ? lane.getPositiveHorizontalDegrees() : mc.player.getYaw()) + 180;
        if (dropAim < DROP_AIM_TICKS && (dropAim < 2 || !head.aligned(mc.player, 8))) {
            releaseKeys();
            head.look(dropYaw, DROP_PITCH);
            dropAim++;
            return true;
        }
        PlayerInventory inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            if (!trash(inv, i)) continue;
            mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, SlotUtils.indexToId(i), 1, SlotActionType.THROW, mc.player);
            return true;
        }
        dropTrash = false;
        dropAim = 0;
        info("Muell weggeworfen.");
        return false;
    }

    // ------------------------------------------------------------------ Hochbauen

    /**
     * Sand liegt zu hoch (Duenenkante, Hang - mehr als 3 ueber den Fuessen) und sonst ist nichts erreichbar:
     * so nah wie moeglich hinlaufen, dann wie ein Spieler hochbauen (springen, Block unter sich setzen), bis
     * der Sand in Reichweite ist.
     */
    private boolean planClimb() {
        BlockPos feet = mc.player.getBlockPos();
        if (pillarSlot() < 0) return false;
        List<BlockPos> high = new ArrayList<>();
        for (BlockPos b : sandAround(feet, radius.get())) if (b.getY() >= feet.getY() + 3 && b.getY() <= feet.getY() + MAX_CLIMB + 1) high.add(b);
        if (high.isEmpty()) return false;
        high.sort(Comparator.comparingDouble(b -> Math.hypot(b.getX() - feet.getX(), b.getZ() - feet.getZ())));
        Explore ex = explore(feet, radius.get() + 4);
        for (int k = 0; k < Math.min(20, high.size()); k++) {
            BlockPos b = high.get(k);
            BlockPos best = null;
            double bestD = Double.MAX_VALUE;
            for (BlockPos c : ex.prev().keySet()) {
                if (c.getX() == b.getX() && c.getZ() == b.getZ() && !kind().trees()) continue; // nie unter den Sand selbst (Holz: genau da, wo der Stamm war)
                double d = Math.hypot(c.getX() - b.getX(), c.getZ() - b.getZ());
                if (d > 2.5 || d >= bestD || b.getY() - c.getY() > MAX_CLIMB + 1) continue;
                if (!climbable(c, climbTo(b))) continue;
                bestD = d;
                best = c;
            }
            if (best == null) continue;
            info(kind().unit() + " %d Bloecke hoeher - laufe hin und baue mich hoch.", b.getY() - feet.getY());
            if (best.equals(feet)) {
                startClimb(climbTo(b));
            } else {
                buildPath(ex.prev(), best);
                pathFor = null;
                pathItem = null;
                walkStuck = 0;
                climbAfterPath = climbTo(b);
            }
            return true;
        }
        return false;
    }

    /** So hoch hinauf: Sand bis knapp darunter; Holz nur, bis der schwebende Stamm in Reichweite ist (unter ihm hoch). */
    private int climbTo(BlockPos b) {
        return kind().trees() ? b.getY() - 3 : b.getY() - 1;
    }

    /** Hier laesst sich bis {@code toY} hochbauen: darueber frei, kein Wasser, kein Fallsand ueber dem Kopf. */
    private boolean climbable(BlockPos c, int toY) {
        for (int y = c.getY() + 2; y <= toY + 2; y++) {
            BlockPos p = new BlockPos(c.getX(), y, c.getZ());
            if (!free(p) || mc.world.getBlockState(p.up()).getBlock() instanceof FallingBlock) return false;
        }
        return true;
    }

    private void startClimb(int toY) {
        climbY = toY;
        climbTicks = 0;
        progress();
        climbBase = Integer.MIN_VALUE;
        releaseKeys();
    }

    /** Hochbauen: nach unten schauen, springen, im Sprung den Block unter sich setzen - bis die Hoehe erreicht ist. */
    private void climbTick() {
        BlockPos feet = mc.player.getBlockPos();
        if (feet.getY() >= climbY && mc.player.isOnGround() || ++climbTicks > CLIMB_TIMEOUT) {
            climbY = Integer.MIN_VALUE;
            releaseKeys();
            return;
        }
        int slot = pillarSlot();
        if (slot < 0 || !free(feet.up(2))) {
            climbY = Integer.MIN_VALUE;
            releaseKeys();
            return;
        }
        releaseMovement();
        if (mc.player.getInventory().getSelectedSlot() != slot) mc.player.getInventory().setSelectedSlot(slot);
        head.pitch(90);
        if (mc.player.isOnGround()) {
            climbBase = feet.getY();
            mc.options.jumpKey.setPressed(head.aligned(mc.player, 10));
            return;
        }
        mc.options.jumpKey.setPressed(false);
        if (climbBase == Integer.MIN_VALUE) return;
        BlockPos cell = new BlockPos(feet.getX(), climbBase, feet.getZ());
        if (!free(cell) || mc.player.getY() < climbBase + 1.0) return;
        BlockPos support = cell.down();
        BlockHitResult hit = new BlockHitResult(new Vec3d(support.getX() + 0.5, support.getY() + 1.0, support.getZ() + 0.5), Direction.UP, support, false);
        if (mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit).isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
        climbBase = Integer.MIN_VALUE;
    }

    /** Ein Block zum Hochbauen in der Schnellleiste (holt ihn sonst dorthin): normale Bloecke zuerst, notfalls Sand. -1 = keiner. */
    private int pillarSlot() {
        int best = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isEmpty()) continue;
            if (PILLAR_BLOCKS.contains(s.getItem())) {
                best = i;
                break;
            }
            if (best < 0 && (s.isOf(Items.SAND) || s.isOf(Items.RED_SAND))) best = i;
        }
        if (best >= 9) {
            int spare = mc.player.getInventory().getSelectedSlot() == 7 ? 6 : 7;
            InvUtils.move().from(best).toHotbar(spare);
            best = spare;
        }
        return best;
    }

    // ------------------------------------------------------------------ Wege

    /**
     * Hier laesst sich ein Block hoeher bauen: Fuesse, Kopf und darueber frei, kein Fallsand darueber. (Fester Boden ist
     * garantiert: Felder kommen entweder vom Laufen - mit Boden - oder vom Hochbauen - auf dem gesetzten Block.)
     */
    private boolean pillarStep(BlockPos feet) {
        if (!free(feet) || !free(feet.up()) || !free(feet.up(2))) return false;
        return !(mc.world.getBlockState(feet.up(3)).getBlock() instanceof FallingBlock);
    }

    /** Bloecke zum Hochbauen dabei (normale Bloecke oder Sand). */
    private boolean hasPillarBlocks() {
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (PILLAR_BLOCKS.contains(st.getItem()) || st.isOf(Items.SAND) || st.isOf(Items.RED_SAND)) return true;
        }
        return false;
    }

    /** Ergebnis der Wegsuche: Vorgaenger und Kosten je Feld (Fusshoehe). */
    private record Explore(Map<BlockPos, BlockPos> prev, Map<BlockPos, Integer> cost) {}

    private Map<BlockPos, BlockPos> explore(BlockPos start) {
        return explore(start, radius.get() + 4).prev();
    }

    /**
     * Wegsuche (kuerzester Weg nach Kosten) ueber begehbare Felder bis {@code r} weit. Durch Sand darf er
     * sich graben - das kostet {@link #DIG_COST} je Block mehr, so laeuft er lieber aussen herum, kommt aber
     * auch durch Duenenwaende und aus Mulden, die 2 hoch sind.
     */
    private Explore explore(BlockPos start, int r) {
        Map<BlockPos, BlockPos> prev = new HashMap<>();
        Map<BlockPos, Integer> cost = new HashMap<>();
        PriorityQueue<long[]> queue = new PriorityQueue<>((x, y) -> Long.compare(x[0], y[0]));
        prev.put(start, start);
        cost.put(start, 0);
        queue.add(new long[] {0, start.asLong()});
        boolean canPillar = hasPillarBlocks();
        while (!queue.isEmpty() && cost.size() < MAX_NODES) {
            long[] top = queue.poll();
            BlockPos cur = BlockPos.fromLong(top[1]);
            int c = cost.get(cur);
            if (top[0] > c) continue;
            // Hochbauen: Block unter sich setzen, eins hoeher - teuer, nur wenn es zu Fuss nicht geht
            if (canPillar && cur.getY() < start.getY() + MAX_CLIMB && pillarStep(cur)) {
                BlockPos n = cur.up();
                int nc = c + CLIMB_COST;
                Integer old = cost.get(n);
                if (old == null || old > nc) {
                    cost.put(n, nc);
                    prev.put(n, cur);
                    queue.add(new long[] {nc, n.asLong()});
                }
            }
            for (Direction d : HORIZONTAL) {
                for (int dy = 1; dy >= -MAX_STEP_DOWN; dy--) {
                    BlockPos n = cur.offset(d).up(dy);
                    if (Math.abs(n.getX() - start.getX()) > r || Math.abs(n.getZ() - start.getZ()) > r) continue;
                    int digs = enterable(cur, n);
                    if (digs < 0) continue;
                    int nc = c + 1 + digs * DIG_COST;
                    Integer old = cost.get(n);
                    if (old != null && old <= nc) break;
                    cost.put(n, nc);
                    prev.put(n, cur);
                    queue.add(new long[] {nc, n.asLong()});
                    break; // ein Feld pro Richtung: das hoechste erreichbare
                }
            }
        }
        return new Explore(prev, cost);
    }

    /**
     * Kann man von {@code from} nach {@code to} (Nachbarfeld, bis 1 hoch, bis 3 runter)? -1 = nein, sonst
     * wie viele Sandbloecke dafuer weg muessen (Fuss- und Kopfhoehe des Ziels).
     */
    private int enterable(BlockPos from, BlockPos to) {
        BlockState floor = mc.world.getBlockState(to.down());
        if (floor.getCollisionShape(mc.world, to.down()).isEmpty() || lowSnow(floor) || !floor.getFluidState().isEmpty() || hurts(floor)) return -1;
        int digs = 0;
        for (BlockPos c : new BlockPos[] {to, to.up()}) {
            if (free(c)) continue;
            if (!diggable(c)) return -1;
            digs++;
        }
        for (Direction d : HORIZONTAL) {
            if (hurts(mc.world.getBlockState(to.offset(d))) || hurts(mc.world.getBlockState(to.up().offset(d)))) return -1;
        }
        if (to.getY() > from.getY()) return free(from.up(2)) ? digs : -1; // Sprung: ueber dem Kopf muss frei sein (Sand dort wuerde auf einen fallen)
        if (to.getY() < from.getY() && digs > 0) return -1; // runter nur in Freies
        for (int y = to.getY() + 2; y <= from.getY() + 1; y++) {
            if (!free(new BlockPos(to.getX(), y, to.getZ()))) return -1;
        }
        return digs;
    }

    /** Darf auf dem Weg weg: Sand, der nirgends an Fluessigkeit grenzt. */
    private boolean diggable(BlockPos c) {
        return farmBlock(mc.world.getBlockState(c)) && !avoid.contains(c) && safeToMine(c, null);
    }

    /** Hier kann man stehen: Fuesse und Kopf frei und trocken, fester Boden, nichts Verletzendes daneben. */
    private boolean standable(BlockPos p) {
        if (!free(p) || !free(p.up())) return false;
        BlockState floor = mc.world.getBlockState(p.down());
        if (floor.getCollisionShape(mc.world, p.down()).isEmpty() || lowSnow(floor) || !floor.getFluidState().isEmpty() || hurts(floor)) return false;
        for (Direction d : HORIZONTAL) {
            if (hurts(mc.world.getBlockState(p.offset(d))) || hurts(mc.world.getBlockState(p.up().offset(d)))) return false;
        }
        return true;
    }

    /** Begehbar: keine Kollision, kein Wasser/Lava, nichts Verletzendes, kein Spinnennetz. */
    private boolean free(BlockPos p) {
        BlockState s = mc.world.getBlockState(p);
        return (s.getCollisionShape(mc.world, p).isEmpty() || lowSnow(s)) && s.getFluidState().isEmpty() && !hurts(s)
            && !s.isOf(Blocks.COBWEB) && !s.isOf(Blocks.POWDER_SNOW);
    }

    /** Hoch: Platz zum Springen ueber dem Kopf. Runter: die Saeule bis dahin frei. */
    private boolean stepClear(BlockPos from, BlockPos to) {
        if (to.getY() > from.getY()) return free(from.up(2)) && free(to.up());
        for (int y = to.getY() + 2; y <= from.getY() + 1; y++) {
            if (!free(new BlockPos(to.getX(), y, to.getZ()))) return false;
        }
        return true;
    }

    private static boolean hurts(BlockState s) {
        return s.isIn(BlockTags.FIRE) || s.isIn(BlockTags.CAMPFIRES) || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.CACTUS)
            || s.isOf(Blocks.SWEET_BERRY_BUSH) || s.isOf(Blocks.WITHER_ROSE) || s.isOf(Blocks.POINTED_DRIPSTONE)
            || !s.getFluidState().isEmpty() && s.getFluidState().isIn(net.minecraft.registry.tag.FluidTags.LAVA);
    }

    /** Sand-Drops am Boden, die noch nicht in Greifweite liegen. */
    private List<ItemEntity> looseItems(BlockPos feet) {
        int r = radius.get();
        Box grab = mc.player.getBoundingBox().expand(1, 0.5, 1);
        return mc.world.getEntitiesByClass(ItemEntity.class, new Box(feet).expand(r, 6, r),
            e -> farmItem(e.getStack()) && !ignoredItems.contains(e.getId()) && e.isOnGround() && !grab.intersects(e.getBoundingBox()));
    }

    /**
     * Naechsten Drop einsammeln, der zu Fuss erreichbar ist: aufgehoben wird alles bis gut einen Block
     * neben einem auf derselben Hoehe - also reicht das Feld des Drops oder eins daneben.
     */
    private boolean planToItem() {
        BlockPos feet = mc.player.getBlockPos();
        List<ItemEntity> items = looseItems(feet);
        if (items.isEmpty()) return false;
        Map<BlockPos, BlockPos> prev = explore(feet);
        items.sort(Comparator.comparingDouble(e -> e.squaredDistanceTo(mc.player)));
        for (ItemEntity e : items) {
            BlockPos at = e.getBlockPos();
            BlockPos cell = null;
            if (prev.containsKey(at)) {
                cell = at;
            } else {
                for (BlockPos n : BlockPos.iterate(at.add(-1, 0, -1), at.add(1, 0, 1))) {
                    if (!prev.containsKey(n)) continue;
                    if (Math.hypot(n.getX() + 0.5 - e.getX(), n.getZ() + 0.5 - e.getZ()) > 1.2) continue;
                    cell = n.toImmutable();
                    break;
                }
            }
            if (cell == null) {
                ignoredItems.add(e.getId());
                continue;
            }
            if (cell.equals(feet)) continue; // liegt schon hier - wird aufgehoben, sobald er darf
            buildPath(prev, cell);
            pathFor = null;
            pathItem = e;
            walkStuck = 0;
            return true;
        }
        return false;
    }

    /**
     * Zum naechsten Sand laufen: vom Sand aus gesucht - die naechsten {@link #PLAN_CANDIDATES} Sandbloecke,
     * fuer jeden der Standplatz in Reichweite mit dem kuerzesten Weg. Dort beginnt eine neue Bahn Richtung Sand.
     */
    private boolean planToSand() {
        BlockPos feet = mc.player.getBlockPos();
        List<BlockPos> sand = sandAround(feet, radius.get());
        if (sand.isEmpty()) return false;
        sand.sort(Comparator.comparingDouble(b -> b.getSquaredDistance(feet)));
        Explore ex = explore(feet, radius.get() + 4);
        Map<BlockPos, BlockPos> prev = ex.prev();
        Map<BlockPos, Integer> dist = ex.cost();
        BlockPos bestStand = null, bestSand = null;
        int bestCost = Integer.MAX_VALUE;
        int reach = (int) Math.ceil(PLAN_REACH);
        for (int k = 0; k < Math.min(PLAN_CANDIDATES, sand.size()); k++) {
            BlockPos b = sand.get(k);
            for (BlockPos stand : BlockPos.iterate(b.add(-reach, -3, -reach), b.add(reach, 2, reach))) {
                Integer cost = dist.get(stand);
                if (cost == null || cost >= bestCost || stand.equals(feet)) continue;
                Vec3d eye = new Vec3d(stand.getX() + 0.5, stand.getY() + 1.62, stand.getZ() + 0.5);
                if (eye.squaredDistanceTo(Vec3d.ofCenter(b)) > PLAN_REACH * PLAN_REACH) continue;
                if (!safeToMine(b, stand) || !visible(eye, b)) continue;
                bestCost = cost;
                bestStand = stand.toImmutable();
                bestSand = b;
            }
        }
        if (bestStand == null) return false;
        buildPath(prev, bestStand);
        pathFor = bestSand;
        pathItem = null;
        walkStuck = 0;
        // Neue Bahn in Richtung des Sandes
        lane = Direction.getFacing(bestSand.getX() - bestStand.getX(), 0, bestSand.getZ() - bestStand.getZ());
        shiftSteps = 0;
        afterShift = null;
        return true;
    }

    /**
     * Im doppelten Umkreis (bis 64) noch genug Sand: so nah wie moeglich hinlaufen (auch durch Sand) - dort
     * geht es normal weiter. Nur wenn das spuerbar naeher heranfuehrt, sonst /rtp.
     */
    private boolean planFar() {
        BlockPos feet = mc.player.getBlockPos();
        int r = Math.min(radius.get() * 2, 64);
        List<BlockPos> sand = sandAround(feet, r);
        if (sand.size() < minSand.get()) return false;
        BlockPos goalSand = sand.stream().min(Comparator.comparingDouble(b -> b.getSquaredDistance(feet))).orElse(null);
        Explore ex = explore(feet, r + 4);
        BlockPos best = null;
        double bestD = Math.sqrt(feet.getSquaredDistance(goalSand)) - 3;
        for (BlockPos c : ex.prev().keySet()) {
            double d = Math.sqrt(c.getSquaredDistance(goalSand));
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        if (best == null) return false;
        info("Hier ist der " + kind().unit() + " weg - laufe zu %d " + kind().unit() + " weiter weg (%d %d %d).", sand.size(), goalSand.getX(), goalSand.getY(), goalSand.getZ());
        farWalk = true;
        farWalkFrom = feet;
        progress();
        buildPath(ex.prev(), best);
        pathFor = null;
        pathItem = null;
        walkStuck = 0;
        lane = Direction.getFacing(goalSand.getX() - best.getX(), 0, goalSand.getZ() - best.getZ());
        shiftSteps = 0;
        afterShift = null;
        return true;
    }

    private void buildPath(Map<BlockPos, BlockPos> prev, BlockPos goal) {
        path.clear();
        BlockPos c = goal;
        while (true) {
            BlockPos b = prev.get(c);
            if (b == null || b.equals(c)) break;
            path.addFirst(c);
            c = b;
        }
        lastPos = mc.player.getEntityPos();
    }

    private void followPath() {
        // Erreichte Felder abhaken (auch hochgebaute: dieselbe Saeule, nicht hoeher als jetzt)
        BlockPos at = mc.player.getBlockPos();
        while (!path.isEmpty() && (reached(path.peekFirst()) || mc.player.isOnGround() && path.peekFirst().getX() == at.getX()
            && path.peekFirst().getZ() == at.getZ() && path.peekFirst().getY() <= at.getY())) path.removeFirst();
        if (path.isEmpty()) {
            releaseMovement();
            return;
        }
        BlockPos next = path.peekFirst();
        // Hochbau-Feld (in der Luft ueber einer Saeule): erst genau in diese Saeule stellen, dann so hoch hochbauen
        boolean pillarCell = next.getY() > at.getY() && (next.getY() - at.getY() >= 2 || free(next.down()));
        if (pillarCell) {
            BlockPos column = new BlockPos(next.getX(), at.getY(), next.getZ());
            if (!at.equals(column) || !reached(column)) {
                path.addFirst(column); // dorthin laufen (gleiche Hoehe), dann geht es hier weiter
                next = column;
            } else if (mc.player.isOnGround()) {
                int topY = next.getY();
                for (BlockPos c : path) {
                    if (c.getX() != at.getX() || c.getZ() != at.getZ()) break;
                    topY = c.getY();
                }
                releaseMovement();
                startClimb(topY);
                return;
            }
        }
        // Zur Wueste zaehlt nur echtes Naeherkommen (desertProgress) - sonst hielte Im-Kreis-Laufen die Uhren an
        if (farWalk && !desertWalk && !mc.player.getBlockPos().equals(farWalkFrom)) {
            farWalkFrom = mc.player.getBlockPos();
            progress();
        }
        // Sand auf dem Weg (die Wegsuche graebt sich durch): erst weg damit, Fuesse zuerst - der Rest rutscht nach
        for (BlockPos c : new BlockPos[] {next, next.up()}) {
            if (!free(c) && diggable(c) && mc.player.isOnGround()) {
                releaseMovement();
                startMining(c);
                return;
            }
        }
        Vec3d goal = Vec3d.ofBottomCenter(next), pos = mc.player.getEntityPos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        if (Math.hypot(dx, dz) > 0.25) head.look((float) Math.toDegrees(Math.atan2(-dx, dz)), 25);
        double rad = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -Math.cos(rad), rz = -Math.sin(rad);
        double along = dx * fx + dz * fz, side = dx * rx + dz * rz;
        mc.options.forwardKey.setPressed(along > 0.1);
        mc.options.backKey.setPressed(along < -0.1);
        mc.options.rightKey.setPressed(side > 0.1);
        mc.options.leftKey.setPressed(side < -0.1);
        boolean up = next.getY() > mc.player.getBlockPos().getY();
        mc.options.jumpKey.setPressed(mc.player.isTouchingWater() || mc.player.isOnGround() && (up && Math.hypot(dx, dz) < 1.3 || mc.player.horizontalCollision));

        // Haengt fest (Zaun, Ast, unsichtbare Kante): Ziel verwerfen
        if (lastPos != null && pos.squaredDistanceTo(lastPos) < 0.0004) {
            if (++walkStuck > WALK_STUCK) {
                if (pathFor != null) {
                    avoid.add(pathFor);
                    avoidedHere++;
                }
                if (pathItem != null) ignoredItems.add(pathItem.getId());
                path.clear();
                walkStuck = 0;
                releaseMovement();
            }
        } else {
            walkStuck = 0;
        }
        lastPos = pos;
    }

    private boolean reached(BlockPos cell) {
        Vec3d c = Vec3d.ofBottomCenter(cell), p = mc.player.getEntityPos();
        return Math.hypot(c.x - p.x, c.z - p.z) < 0.3 && Math.abs(p.y - cell.getY()) < 0.6;
    }

    private boolean areaLoaded(BlockPos pos) {
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        int r = Math.min((radius.get() >> 4) + 1, 2); // mehr schickt mancher Server gar nicht
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (!mc.world.getChunkManager().isChunkLoaded(cx + dx, cz + dz)) return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ Schaufel, Essen, Inventar

    private boolean isTool(ItemStack stack) {
        if (!ancient) return !stack.isEmpty() && stack.isIn(kind().tool());
        if (!isAncientPickaxe(stack)) return false;
        return switch (pickaxeMode.get()) {
            case Auto -> true;
            case Normal -> !isAreaPickaxe(stack);
            case Area -> isAreaPickaxe(stack);
        };
    }

    private boolean isAncientPickaxe(ItemStack stack) {
        return stack.isIn(ItemTags.PICKAXES) && stack.isSuitableFor(Blocks.ANCIENT_DEBRIS.getDefaultState());
    }

    private boolean isAreaPickaxe(ItemStack stack) {
        return AreaPickaxe.matches(stack, areaMarker.get());
    }

    /** Irgendeine 3×3-Spitzhacke dabei, auch eine, die gerade repariert werden muss? */
    private boolean hasAreaPickaxe() {
        for (int i = 0; i < 36; i++) if (isAreaPickaxe(mc.player.getInventory().getStack(i))) return true;
        return isAreaPickaxe(mc.player.getOffHandStack());
    }

    private int bestAncientTool(BlockState block, boolean allowArea) {
        PlayerInventory inventory = mc.player.getInventory();
        int best = -1;
        double bestScore = -1;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!isAncientPickaxe(stack) || DurabilityGuard.blocks(stack)) continue;
            boolean area = isAreaPickaxe(stack);
            if (area && (!allowArea || pickaxeMode.get() == PickaxeMode.Normal)) continue;
            if (!area && allowArea && pickaxeMode.get() == PickaxeMode.Area) continue;
            if (usesLeft(stack) <= (area ? 9 : 2)) continue;

            double speed = stack.getMiningSpeedMultiplier(block);
            int efficiency = efficiency(stack);
            if (speed > 1 && efficiency > 0) speed += efficiency * efficiency + 1;
            double score = speed * (area ? 2 : 1);
            if (slot == inventory.getSelectedSlot()) score += 0.1;
            if (slot >= 9) score -= 0.25;
            if (score > bestScore) {
                best = slot;
                bestScore = score;
            }
        }
        return best;
    }

    private boolean equipPickaxe(int slot) {
        if (slot < 0) return false;
        PlayerInventory inventory = mc.player.getInventory();
        if (diagnostics.recording() && slot != inventory.getSelectedSlot()) {
            ItemStack next = inventory.getStack(slot);
            diagnostics.event("tool_changed", Map.of("item", Registries.ITEM.getId(next.getItem()).toString(),
                "durability", next.isDamageable() ? usesLeft(next) : -1, "area", isAreaPickaxe(next),
                "from_inventory", slot >= 9, "efficiency", efficiency(next)));
        }
        if (slot >= 9) {
            int hotbar = inventory.getSelectedSlot();
            InvUtils.move().from(slot).toHotbar(hotbar);
            slot = hotbar;
        }
        if (inventory.getSelectedSlot() != slot) inventory.setSelectedSlot(slot);
        return true;
    }

    /** Stufe der Effizienz-Verzauberung (0 = keine). */
    private static int efficiency(ItemStack s) {
        for (var e : s.getEnchantments().getEnchantmentEntries()) {
            if (e.getKey().matchesKey(Enchantments.EFFICIENCY)) return e.getIntValue();
        }
        return 0;
    }

    private static int usesLeft(ItemStack s) {
        return s.isDamageable() ? s.getMaxDamage() - s.getDamage() : Integer.MAX_VALUE;
    }

    private static double durability(ItemStack s) {
        return s.isDamageable() ? 1 - s.getDamage() / (double) s.getMaxDamage() : 1;
    }

    /** Beste Schaufel im Inventar: erst die ueber repair-at, sonst jede, die nicht gleich kaputt geht. -1 = keine. */
    private int bestShovel() {
        if (ancient) return bestAncientTool(Blocks.NETHERRACK.getDefaultState(), true);
        PlayerInventory inv = mc.player.getInventory();
        int best = -1;
        double bestScore = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (!isTool(s) || usesLeft(s) <= 2) continue; // nicht kaputt machen
            double score = toolScore(s);
            if (score > bestScore || i == inv.getSelectedSlot() && score == bestScore) {
                best = i;
                bestScore = score;
            }
        }
        return best;
    }

    /** Je hoeher, desto lieber: ueber repair-at, Netherite (baut schneller ab), dann die meisten Nutzungen. */
    private double toolScore(ItemStack s) {
        return (durability(s) >= repairAt.get() / 100.0 ? 2_000_000 : 0) + (s.isOf(Items.NETHERITE_PICKAXE) ? 1_000_000 : 0)
            + Math.min(usesLeft(s), 999_999);
    }

    private boolean selectShovel() {
        PlayerInventory inv = mc.player.getInventory();
        int best = bestShovel();
        // Gar keine 3×3-Spitzhacke dabei: Einstellung falsch, Warten hilft nicht. Nur beschaedigt: reparieren wie sonst
        if (best < 0 && ancient && pickaxeMode.get() == PickaxeMode.Area && !hasAreaPickaxe()) {
            stop("Keine brauchbare 3×3-Spitzhacke. Prüfe den 3×3-Marker oder wähle Auto.");
            return false;
        }
        if (best < 0) {
            releaseKeys();
            // Gleich kaputte Schaufel mit Reparatur (Flaschen kommen aus dem Shop) oder eine neue Schaufel: warten
            // (Debris: auch ohne buy-in-shop - ganz ohne Spitzhacke geht es nicht, stehen bleiben aber auch nicht)
            if (buyInShop.get() || kind().nether()) {
                // Ohne Schaufel wird nicht gefarmt - kaufen, bis eine da ist
                if (!noShovelTold) {
                    noShovelTold = true;
                    int repairable = mendingLowShovel();
                    if (repairable >= 0) {
                        info(purchaseRepairXp() ? "Werkzeug braucht Reparatur. Warte auf Erfahrungsflaschen oder den nächsten XP-Kauf."
                            : "Werkzeug braucht Reparatur. Lege Erfahrungsflaschen ins Inventar oder aktiviere den XP-Nachkauf.");
                    } else {
                        info("Keine brauchbare %s mit Reparatur-Verzauberung. Suche ein Ersatzwerkzeug.", kind().toolName());
                    }
                }
                freshSand();
                return false;
            }
            stop("Keine (heile) " + kind().toolName() + " im Inventar.");
            return false;
        }
        noShovelTold = false;
        if (best >= 9) {
            int hotbar = inv.getSelectedSlot();
            InvUtils.move().from(best).toHotbar(hotbar);
            best = hotbar;
        }
        if (inv.getSelectedSlot() != best) inv.setSelectedSlot(best);
        return true;
    }

    // ------------------------------------------------------------------ Reparieren

    /** Gibt es eine gute Schaufel (ueber repair-at)? */
    private boolean goodShovel() {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (isTool(s) && !repairDue(s)) return true;
        }
        return false;
    }

    private boolean repairDue(ItemStack tool) {
        return FarmerRepairPlan.due(durability(tool), repairAt.get(), ancient && (DurabilityGuard.blocks(tool)
            || usesLeft(tool) <= (isAreaPickaxe(tool) ? 9 : 2)));
    }

    private boolean repairCandidate(ItemStack stack) {
        return isTool(stack) && stack.isDamaged() && hasMending(stack) && repairDue(stack);
    }

    /** Bevorzugt das verwendete Werkzeug; sonst eine defekte Alternative, wenn kein Ersatz bereitsteht. */
    private int mendingLowShovel() {
        var inv = mc.player.getInventory();
        if (ancient && repairCandidate(mc.player.getMainHandStack())) return inv.getSelectedSlot();
        if (ancient && repairCandidate(mc.player.getOffHandStack())) return KitEntry.OFFHAND;
        if (goodShovel()) return -1;
        int best = -1;
        double lowest = 2;
        for (int i = 0; i <= KitEntry.OFFHAND; i++) {
            ItemStack s = inv.getStack(i);
            if (!repairCandidate(s)) continue;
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

    private int findXp() {
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isOf(Items.EXPERIENCE_BOTTLE)) return i;
        return mc.player.getOffHandStack().isOf(Items.EXPERIENCE_BOTTLE) ? KitEntry.OFFHAND : -1;
    }

    private boolean tryRepair(Phase resumePhase) {
        int tool = mendingLowShovel();
        if (tool < 0 || repairCooldown > 0) return false;
        if (findXp() >= 0) return startRepair(tool, resumePhase);
        if (!FarmerRepairPlan.canBuyXp(due("xp", purchaseRepairXp()), shopCooldown, freeSlots())) return false;
        shopReturn = resumePhase;
        startShopping(true);
        return true;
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
        // Totem schon drin, oder gerade beim Reparieren (dann gehoert die Schaufel in die Nebenhand)
        if (mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) || phase == Phase.REPAIR) return false;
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

    private boolean startRepair(int tool, Phase resumePhase) {
        if (!canSwapRepairSlot()) return false;
        mc.interactionManager.cancelBlockBreaking();
        target = null;
        path.clear();
        releaseKeys();
        var inv = mc.player.getInventory();
        repairTool = inv.getStack(tool).copy();
        repairPreviousOffhand = mc.player.getOffHandStack().copy();
        repairSelectedSlot = inv.getSelectedSlot();
        repairConfirmed = false;
        repairFinishing = false;
        repairReturn = resumePhase;
        info("Repariere %s mit Erfahrungsflaschen.", kind().toolName());
        phase = Phase.REPAIR;
        timer = REPAIR_TIMEOUT;
        repairSwapSlot = -1;
        swapStage = 0;
        orbWait = 0;
        xpEmptyTold = false;
        if (tool != KitEntry.OFFHAND) {
            repairSwapSlot = tool;
            swapRepairSlot(tool);
            swapStage = 4;
        }
        if (diagnostics.recording()) diagnostics.event("repair_started", Map.of("durability", usesLeft(repairTool),
            "tool", Registries.ITEM.getId(repairTool.getItem()).toString()));
        return true;
    }

    private boolean canSwapRepairSlot() {
        return mc.player != null && mc.interactionManager != null
            && mc.player.currentScreenHandler == mc.player.playerScreenHandler
            && mc.player.currentScreenHandler.getCursorStack().isEmpty();
    }

    private void swapRepairSlot(int slot) {
        mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, SlotUtils.indexToId(slot),
            SlotUtils.OFFHAND, SlotActionType.SWAP, mc.player);
    }

    private void restoreRepairTool() {
        if (repairSwapSlot >= 0 && canSwapRepairSlot()) {
            ItemStack offhand = mc.player.getOffHandStack();
            ItemStack previous = mc.player.getInventory().getStack(repairSwapSlot);
            boolean reservedSlot = ItemStack.areItemsAndComponentsEqual(previous, repairPreviousOffhand)
                || previous.isEmpty() && repairPreviousOffhand.isOf(Items.EXPERIENCE_BOTTLE);
            if (offhand.isOf(repairTool.getItem()) && hasMending(offhand) && reservedSlot) swapRepairSlot(repairSwapSlot);
        }
        repairSwapSlot = -1;
        if (mc.player != null && repairSelectedSlot >= 0) mc.player.getInventory().setSelectedSlot(repairSelectedSlot);
        repairSelectedSlot = -1;
    }

    /** Nach unten schauen und Flaschen werfen, bis die Schaufel (fast) heil ist; danach zurueck in die Hand. */
    private void repairTick() {
        releaseKeys();
        if (!MacroScreens.passive(mc.currentScreen)) return;
        if (swapStage > 0) {
            swapStage--;
            return;
        }
        if (repairFinishing) {
            freshSand();
            phase = repairReturn;
            return;
        }
        ItemStack tool = mc.player.getOffHandStack();
        if (!repairConfirmed) {
            if (!ItemStack.areItemsAndComponentsEqual(tool, repairTool)) {
                warning("Das Reparaturwerkzeug konnte nicht in die Nebenhand gewechselt werden.");
                finishRepair("offhand_swap_failed", tool);
                return;
            }
            repairConfirmed = true;
        }
        if (!tool.isOf(repairTool.getItem()) || !hasMending(tool)) {
            finishRepair("offhand_tool_changed", tool);
            return;
        }
        int xp = findXp();
        if (durability(tool) >= 0.97 || --timer <= 0 || xp < 0) {
            if (xp < 0 && !xpEmptyTold) {
                xpEmptyTold = true;
                info("Keine Erfahrungsflaschen mehr.");
            }
            // Erst weiter, wenn alle Erfahrung eingesammelt ist
            if (xpFlying() && ++orbWait < ORB_WAIT) return;
            orbWait = 0;
            finishRepair(durability(tool) >= 0.97 ? "repaired" : xp < 0 ? "xp_empty" : "timeout", tool);
            return;
        }
        if (xp >= 9) {
            int spare = 8;
            if (spare == repairSwapSlot) spare--;
            InvUtils.move().from(xp).toHotbar(spare);
            xp = spare;
            if (!mc.player.getInventory().getStack(xp).isOf(Items.EXPERIENCE_BOTTLE)) return;
        }
        head.pitch(90);
        if (mc.player.getPitch() >= 80 && timer % 2 == 0) {
            mc.player.getInventory().setSelectedSlot(xp);
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        }
    }

    private void finishRepair(String reason, ItemStack tool) {
        if (diagnostics.recording()) diagnostics.event("repair_finished", Map.of("reason", reason,
            "durability", tool.isDamageable() ? usesLeft(tool) : -1));
        restoreRepairTool();
        if (reason.equals("offhand_swap_failed") || reason.equals("offhand_tool_changed") || reason.equals("timeout")) {
            repairCooldown = REPAIR_RETRY;
        }
        repairFinishing = true;
        swapStage = 4;
    }

    /** Fliegen noch Flaschen oder liegen Erfahrungskugeln in der Naehe? */
    private boolean xpFlying() {
        Box box = mc.player.getBoundingBox().expand(8);
        return !mc.world.getEntitiesByClass(ExperienceOrbEntity.class, box, e -> true).isEmpty()
            || !mc.world.getEntitiesByClass(ExperienceBottleEntity.class, box, e -> true).isEmpty();
    }

    /** Fuer Auto Totem: die Nebenhand gehoert gerade dem Reparieren - nichts hineinlegen. */
    public boolean holdsOffhand() {
        return isActive() && phase == Phase.REPAIR;
    }

    // ------------------------------------------------------------------ Nachkauf im /shop

    /** Hungrig und kein Essen mehr dabei? */
    private boolean shopFoodNeeded() {
        return shopFoodEnabled() && findFood() < 0;
    }

    /** Ancient Farmer kauft Essen immer nach (wie Schaufel und Totems) - sonst verhungert er beim Debris-Farmen. */
    private boolean shopFoodEnabled() {
        return buyInShop.get() || ancient;
    }

    /** Schaufel mit Reparatur muss repariert werden, aber keine Flaschen dabei? */
    private boolean shopXpNeeded() {
        return purchaseRepairXp() && findXp() < 0 && mendingLowShovel() >= 0;
    }

    private boolean purchaseRepairXp() {
        return ancient ? buyRepairXp.get() : buyInShop.get();
    }

    /** Keine brauchbare Schaufel mehr - und keine, die sich reparieren liesse? */
    private boolean shopShovelNeeded() {
        if (bestShovel() >= 0 || mendingLowShovel() >= 0) return false;
        if (ancient && pickaxeMode.get() == PickaxeMode.Area) return false;
        return buyInShop.get() || ancient;
    }

    private boolean due(String ware, boolean needed) {
        return needed && needCooldown.getOrDefault(ware, 0) == 0;
    }

    private boolean shopNeeded() {
        return due("food", shopFoodNeeded()) || due("shovel", shopShovelNeeded()) || due("totem", shopTotemNeeded());
    }

    private boolean shopTotemNeeded() {
        return totemRestockEnabled() && freeSlots() > 0 && totems() < totemRefillThreshold();
    }

    private boolean totemRestockEnabled() {
        return ancient ? buyTotems.get() : buyInShop.get();
    }

    private int totemRefillThreshold() {
        return ancient ? ANCIENT_TOTEM_REBUY : totemStock();
    }

    private boolean tryUrgentTotemRefill(Phase returnTo) {
        if (!ancient || totems() > 0 || !due("totem", shopTotemNeeded())) return false;
        shopReturn = returnTo;
        startShopping(false);
        return true;
    }

    private boolean waitForTotem() {
        if (!ancient || !buyTotems.get() || mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING)
            || totems() > 0) return false;
        missingWhat = "kein Totem (Geld fuer den Kauf?)";
        releaseKeys();
        mc.interactionManager.cancelBlockBreaking();
        diagnostics.work("waiting_totem");
        return true;
    }

    /** So viele Totems gehoeren ins Inventar: beim Debris mindestens 15, sonst 3. */
    private int totemStock() {
        return kind().nether() ? DEBRIS_TOTEMS : TOTEM_STOCK;
    }

    /** Fuer Block ESP: Debris-Farmer an - dann nur bis so weit zeichnen (0 = keine Grenze). */
    public static int espLimit() {
        return Modules.isActive(AncientFarmer.class) ? DEBRIS_ESP : 0;
    }

    /** Totems im Inventar (ohne das in der Nebenhand - das kommt dazu). */
    private int totems() {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (st.isOf(Items.TOTEM_OF_UNDYING)) n += st.getCount();
        }
        return n;
    }

    private void startShopping(boolean xp) {
        boolean food = !xp && due("food", shopFoodNeeded()), shovel = !xp && due("shovel", shopShovelNeeded()),
            totem = !xp && due("totem", shopTotemNeeded());
        MacroScreens.closePassive(mc); // der Einkauf braucht ein freies Fenster
        // Schaufel gibt es im /shop nicht (HugoSMP) - zuerst im Auktionshaus die billigste gute kaufen, der Rest danach
        if (shovel && !(ancient && totem)) {
            startAhShovel();
            return;
        }
        shopWares.clear();
        if (food) shopWares.add("food");
        if (xp) shopWares.add("xp");
        if (totem) shopWares.add("totem");
        mc.interactionManager.cancelBlockBreaking();
        target = null;
        path.clear();
        releaseKeys();
        List<KitEntry> kit = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (food) {
            kit.add(new KitEntry(-1, "minecraft:cooked_beef", SHOP_AMOUNT, FOOD_MAX_PRICE));
            names.add("Steak");
        }
        if (xp) {
            kit.add(new KitEntry(-1, "minecraft:experience_bottle", SHOP_AMOUNT, XP_MAX_PRICE));
            names.add("Erfahrungsflaschen");
            if (diagnostics.recording()) diagnostics.event("repair_xp_shop_started", Map.of("target", SHOP_AMOUNT, "max_price_per_bottle", XP_MAX_PRICE));
        }
        if (totem) {
            // Totems stapeln nicht: hoechstens so viele, wie Platz ist (einer bleibt frei)
            // Der Einkauf will die Gesamtmenge (er zaehlt, was schon da ist - auch die Nebenhand): vorhanden + was fehlt
            int have = totems() + (mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) ? 1 : 0);
            int buy = Math.min(totemStock() - totems(), Math.max(1, freeSlots() - 1));
            kit.addFirst(new KitEntry(-1, "minecraft:totem_of_undying", have + buy, TOTEM_MAX_PRICE));
            names.add("Totem");
            if (diagnostics.recording()) diagnostics.event("totem_shop_started", Map.of(
                "on_hand", have, "requested", buy, "max_price_per_totem", TOTEM_MAX_PRICE));
        }
        info("Es fehlt: %s - kaufe im /shop nach.", String.join(", ", names));
        phase = Phase.SHOP;
        shopRun.start(mc, new KitRun.Plan(kit, List.of(), true, false, 0, SHOP_CLICK_DELAY, mc.player.getGameProfile().name(), true));
        if (!shopRun.running()) finishShopping();
    }

    /** Im /ah die billigste Schaufel mit Effizienz V, Reparatur und Haltbarkeit III (Diamant oder Netherite, mehr Verzauberungen erlaubt). */
    private void startAhShovel() {
        shopWares.clear();
        shopWares.add("shovel");
        double max = Money.parse(shovelPrice.get());
        if (max <= 0) max = 1_000_000;
        info("Keine " + kind().toolName() + " mehr - suche im /ah die billigste mit Effizienz V, Reparatur, Haltbarkeit III (bis %s).", Money.format(max));
        phase = Phase.SHOP;
        shopRun.start(mc, new KitRun.Plan(List.of(), List.of(), true, false, 0, SHOP_CLICK_DELAY, mc.player.getGameProfile().name(), false,
            List.of(new KitRun.AhWant(kind().toolName() + " (Effi V, Reparatur, Haltbarkeit III)", this::goodAhTool, List.of(kind().ahQuery()), 1, max))));
        if (!shopRun.running()) finishShopping();
    }

    /** Diamant- oder Netherite-Schaufel mit mindestens Effizienz V, Reparatur und Haltbarkeit III. */
    private boolean goodAhTool(String key) {
        if (kind().ahTools().stream().noneMatch(key::startsWith)) return false;
        return key.contains("minecraft:efficiency=5") && key.contains("minecraft:mending=1") && key.contains("minecraft:unbreaking=3");
    }

    private void finishShopping() {
        if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
        if (shopRun.spent() > 0) info("Im Shop ausgegeben: %s.", Money.format(shopRun.spent()));
        shopCooldown = SHOP_GAP;
        // Was nicht geklappt hat (kein Geld, ausverkauft), erst in 2 min wieder - nur diese Ware
        List<String> failed = new ArrayList<>();
        // Nur was bei diesem Einkauf dran war (der Schaufel-Kauf im /ah kauft z. B. kein Totem)
        if (shopWares.contains("food") && due("food", shopFoodNeeded())) failed.add("food");
        if (shopWares.contains("xp")) {
            boolean bought = findXp() >= 0;
            if (diagnostics.recording()) diagnostics.event("repair_xp_shop_finished", Map.of("bottles", countItem(Items.EXPERIENCE_BOTTLE), "bought", bought));
            if (!bought) failed.add("xp");
        }
        if (shopWares.contains("shovel") && due("shovel", shopShovelNeeded())) failed.add("shovel");
        if (shopWares.contains("totem")) {
            int reserve = totems();
            if (diagnostics.recording()) diagnostics.event("totem_shop_finished", Map.of(
                "reserve", reserve, "offhand", mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING)));
            if (reserve < totemRefillThreshold()) failed.add("totem");
        }
        // Totems: klappt es mehrmals nicht (kein Geld), nicht alle 30 s den Shop aufmachen - Pause verdoppeln bis 4 min
        int totemRetry = TOTEM_RETRY;
        if (shopWares.contains("totem")) {
            if (failed.contains("totem")) totemFails++;
            else totemFails = 0;
            totemRetry = TOTEM_RETRY << Math.min(3, Math.max(0, totemFails - 1));
        }
        // XP und keine Spitzhacke mehr frei: ohne Reparatur steht er - darum schon nach 30 s wieder versuchen
        boolean xpBlocks = ancient && failed.contains("xp") && bestShovel() < 0;
        for (String w : failed) needCooldown.put(w, w.equals("shovel") ? SHOVEL_RETRY : w.equals("totem") && ancient ? totemRetry
            : w.equals("xp") && xpBlocks ? XP_BLOCKED_RETRY : SHOP_RETRY);
        if (failed.contains("shovel")) info("Keine passende " + kind().toolName() + " gekauft - neuer Versuch in %d s.", SHOVEL_RETRY / 20);
        else if (failed.contains("totem") && ancient && totemFails >= 3) warning("Totems lassen sich seit %d Versuchen nicht kaufen (Geld?) - neuer Versuch in %d s.", totemFails, totemRetry / 20);
        else if (failed.contains("totem") && ancient) info("Totem-Vorrat noch zu niedrig - neuer Versuch in %d s.", totemRetry / 20);
        else if (!failed.isEmpty()) info("Nachkauf hat nicht ganz geklappt - neuer Versuch in 2 min.");
        lastSandCount = countFarm();
        freshSand();
        noShovelTold = false;
        phase = shopReturn;
        shopReturn = Phase.FARM;
    }

    private void shopSay(String line) {
        info("%s", line.startsWith("Shop") ? line : "Shop: " + line);
    }

    private static Item itemOf(String key) {
        Identifier id = Identifier.tryParse(key);
        return id != null && Registries.ITEM.containsId(id) ? Registries.ITEM.get(id) : null;
    }

    private static boolean shopFood(String key) {
        Item item = itemOf(key);
        return item != null && goodFood(new ItemStack(item));
    }

    private static double foodWorth(String key) {
        Item item = itemOf(key);
        var food = item == null ? null : item.getComponents().get(DataComponentTypes.FOOD);
        return food == null ? 0 : food.nutrition() + food.saturation();
    }

    private int freeSlots() {
        int n = 0;
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isEmpty()) n++;
        return n;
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
        target = null;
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
        phase = Phase.EAT;
    }

    private void eatTick() {
        if (!MacroScreens.passive(mc.currentScreen)) return;
        boolean done = mc.player.getHungerManager().getFoodLevel() > foodBefore || --timer <= 0 || !goodFood(mc.player.getMainHandStack());
        if (done) {
            mc.options.useKey.setPressed(false);
            phase = eatReturn;
            eatReturn = Phase.FARM;
            return;
        }
        mc.options.useKey.setPressed(true);
        if (!mc.player.isUsingItem()) mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
    }

    private int countItem(Item item) {
        int n = 0;
        PlayerInventory inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isOf(item)) n += s.getCount();
        }
        return n;
    }

    /** Kein freier Platz und kein angefangener Sandstapel mehr. */
    private boolean inventoryFull() {
        PlayerInventory inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isEmpty() || farmItem(s) && s.getCount() < s.getMaxCount()) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ /order sand

    private void startOrder() {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        target = null;
        path.clear();
        if (countFarm() == 0) {
            // Nie ausgehen: nichts zu liefern und nichts zu werfen - weiterfarmen, spaeter nochmal schauen
            info("Inventar voll, aber kein " + kind().unit() + " darin und nichts entbehrlich - farme weiter.");
            orderCooldown = 600;
            phase = Phase.FARM;
            return;
        }
        // Volle Orders nur fuer diese Lieferung ueberspringen - die grosse Order ist beim naechsten Mal wieder dran
        skipOrders.clear();
        // Jede Sorte einzeln liefern (Holz: Eiche, Fichte, Schwarzeiche) - die groesste Menge zuerst
        orderQueue.clear();
        kind().items().stream().filter(it -> countItem(it) > 0).sorted(Comparator.comparingInt(it -> -countItem(it))).forEach(orderQueue::add);
        orderItem = orderQueue.poll();
        listTries = 0;
        orderRetries = 0;
        info("Inventar voll - liefere %d " + kind().unit() + " per /order %s.", countFarm(), orderWord());
        phase = Phase.ORDER;
        deliveries = 0;
        beginOrderCommand();
    }

    private void beginOrderCommand() {
        orderStep = OrderStep.CLOSE;
        orderWait = AFTER_CLOSE;
        filterClicks = 0;
        page = 1;
        lastPageSig = null;
        chosen = null;
        stable = 0;
        clickSig = null;
        orderClosed = false;
    }

    /**
     * Ein Schritt beim Liefern ging schief (Menue kam nicht, Server hat abgelehnt ...): erst ein paar Mal gleich nochmal
     * von vorn, erst danach 30 s Pause. Haelt fest, was offen war - damit sich die Ursache spaeter finden laesst.
     */
    private void orderFailed(String problem) {
        if (diagnostics.recording()) {
            Screen sc = mc.currentScreen;
            ScreenHandler open = sc instanceof HandledScreen<?> hs ? hs.getScreenHandler() : null;
            diagnostics.event("order_failed", Map.of("step", orderStep.name(), "problem", problem,
                "screen", sc == null ? "none" : sc.getClass().getSimpleName(),
                "title", sc == null ? "" : ItemRecognizer.plain(sc.getTitle()),
                "sync", open == null ? -1 : open.syncId, "last_sync", lastSync,
                "slots", open == null ? 0 : open.slots.size(), "retry", orderRetries,
                "server", serverText == null ? "" : serverText));
        }
        if (mc.currentScreen instanceof HandledScreen<?> hs && isContainer(hs)) dumpOrderMenu(hs.getScreenHandler(), "fehler-" + orderStep.name().toLowerCase(Locale.ROOT));
        if (mc.currentScreen == null && "Menue ging nicht auf".equals(problem) && menuMissed()) {
            // Nach dem Wiederverbinden die Lieferung von vorn
            orderRetries = 0;
            return;
        }
        if (orderRetries < ORDER_RETRIES) {
            orderRetries++;
            info("%s (%s) - gleich nochmal (%d/%d).", problem, orderStep.name().toLowerCase(Locale.ROOT).replace('_', ' '), orderRetries, ORDER_RETRIES);
            beginOrderCommand();
            orderWait = ORDER_RETRY_WAIT;
            return;
        }
        finishOrder(problem, ORDER_ERROR_WAIT);
    }

    private void orderTick() {
        releaseKeys();
        // Die gewaehlte Order wurde gerade voll ("Diese Order ist nicht mehr offen"): ueberspringen, gleich die naechste
        if (orderClosed) {
            orderClosed = false;
            if (chosen != null && orderStep != OrderStep.CLOSE && orderStep != OrderStep.LIST) {
                skipOrders.add(orderId(chosen));
                info("Order von %s ist schon voll - nehme die naechste.", chosen.owner());
                if (diagnostics.recording()) diagnostics.event("order_closed", Map.of("step", orderStep.name()));
                beginOrderCommand();
                return;
            }
        }
        switch (orderStep) {
            case CLOSE -> {
                if (mc.currentScreen != null) {
                    if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
                    else mc.setScreen(null);
                    orderWait = AFTER_CLOSE;
                    return;
                }
                if (--orderWait > 0) return;
                lastSync = -1;
                mc.getNetworkHandler().sendChatCommand("order " + orderWord());
                orderStep = OrderStep.LIST;
                orderWait = ORDER_TIMEOUT;
            }
            case LIST -> {
                ScreenHandler h = freshMenu(45);
                if (h == null) return;
                // Sortieren nach "Am meisten Geld pro Item"
                ItemStack filter = h.getSlot(SLOT_FILTER).getStack();
                if (!filter.isEmpty() && filterClicks < 4 && ItemRecognizer.plain(filter.getName()).equalsIgnoreCase("Filter")) {
                    String marked = GuiParser.marked(ItemRecognizer.snapshot(SLOT_FILTER, filter).lore()).toLowerCase(Locale.ROOT);
                    if (!marked.contains("geld pro item") && !marked.contains("gäld pro item")) {
                        filterClicks++;
                        click(h, SLOT_FILTER);
                        return;
                    }
                }
                BuyOrder best = null;
                int bestSlot = -1;
                StringBuilder sig = new StringBuilder();
                for (int i = 0; i < 45; i++) {
                    ItemStack s = h.getSlot(i).getStack();
                    if (s.isEmpty()) continue;
                    sig.append(i).append(ItemRecognizer.plain(s.getName())).append(';');
                    BuyOrder o = GuiParser.parseOrder(ItemRecognizer.snapshot(i, s), System.currentTimeMillis());
                    if (o == null || !o.itemKey().equals(orderKey()) || o.remaining() <= 0 || skipOrders.contains(orderId(o))) continue;
                    if (best == null || o.unitPrice() > best.unitPrice()) {
                        best = o;
                        bestSlot = i;
                    }
                }
                // Nichts lesbar, aber eine fremde Order mit der Ware liegt da (unbekanntes Format): die nehmen
                if (best == null) {
                    for (int i = 0; i < 45; i++) {
                        ItemStack s = h.getSlot(i).getStack();
                        if (s.isEmpty() || !orderKey().equals(Registries.ITEM.getId(s.getItem()).toString())) continue;
                        String name = ItemRecognizer.plain(s.getName()).toLowerCase(Locale.ROOT);
                        if (!name.startsWith("order vo")) continue;
                        String owner = name.replaceFirst("^order von?\\s*", "").trim();
                        best = new BuyOrder(orderKey(), name, owner, 0, 0, 1, System.currentTimeMillis());
                        bestSlot = i;
                        info("Order nur am Namen erkannt (Tooltip unlesbar) - liefere trotzdem.");
                        dumpOrderMenu(h, "fallback");
                        break;
                    }
                }
                if (best != null) {
                    chosen = best;
                    click(h, bestSlot);
                    orderStep = OrderStep.DELIVER_MENU;
                    return;
                }
                // Naechste Seite, solange sie etwas anderes zeigt
                String pageSig = sig.toString();
                ItemStack next = h.getSlot(SLOT_NEXT).getStack();
                if (page < ORDER_PAGES && !next.isEmpty() && !pageSig.equals(lastPageSig)
                    && ItemRecognizer.plain(next.getName()).toLowerCase(Locale.ROOT).contains("chst")) { // "Nächste" / "Nächsti Siite"
                    lastPageSig = pageSig;
                    page++;
                    click(h, SLOT_NEXT);
                    return;
                }
                // Nichts gefunden: Liste neu oeffnen (Inhalt kam evtl. spaet) - erst nach mehreren Versuchen aufgeben
                if (deliveries == 0 && ++listTries < ORDER_LIST_TRIES) {
                    beginOrderCommand();
                    return;
                }
                if (deliveries == 0) dumpOrderMenu(h, "keine-order");
                finishOrder(deliveries > 0 ? "Keine weitere " + kind().unit() + "-Order" : "Keine offene " + kind().unit() + "-Order", ancient && !inventoryFull() ? NO_ANCIENT_ORDER_WAIT : NO_ORDER_WAIT);
            }
            case DELIVER_MENU -> {
                ScreenHandler h = freshMenu(9);
                if (h == null) return;
                // "Ganzes Inventar liefern" (Schweizerdeutsch evtl. "Ganzes Inventar liefere")
                int slot = slotNamed(h, "ganzes inventar");
                if (slot < 0) slot = slotNamed(h, "inventar liefer");
                if (slot < 0) {
                    // Noch die alte Liste im selben Fenster (der Server hat nur Kleinigkeiten aufgefrischt): weiter warten
                    if (h.syncId == lastSync && --orderWait > 0) return;
                    orderFailed("Im Order-Menue fehlt \"Ganzes Inventar liefern\"");
                    return;
                }
                click(h, slot);
                orderStep = OrderStep.CONFIRM;
            }
            case CONFIRM -> {
                ScreenHandler h = freshMenu(9);
                if (h == null) return;
                ItemStack confirm = h.getSlot(SLOT_CONFIRM).getStack();
                List<String> lore = ItemRecognizer.snapshot(SLOT_CONFIRM, confirm).lore();
                boolean ours = lore.stream().anyMatch(l -> l.toLowerCase(Locale.ROOT).contains("du liefer")); // "Du lieferst" / "Du lieferisch"
                if (confirm.isEmpty() || !ours) {
                    if (h.syncId == lastSync && --orderWait > 0) return;
                    orderFailed("Lieferung nicht bestaetigbar (kein \"Du lieferst\")");
                    return;
                }
                sandBefore = countItem(orderItem);
                sandSeen = sandBefore;
                sandQuiet = 0;
                deliveredChat = null;
                click(h, SLOT_CONFIRM);
                orderStep = OrderStep.RESULT;
                orderWait = ORDER_TIMEOUT;
            }
            case RESULT -> {
                String chat = deliveredChat;
                int now = countItem(orderItem);
                // Erst wenn der Sand aus dem Inventar ist (die Meldung kann vorher kommen) und es sich nicht mehr aendert
                if (now >= sandBefore) {
                    if (--orderWait <= 0) orderFailed("Keine Lieferung angekommen");
                    return;
                }
                if (now != sandSeen) {
                    sandSeen = now;
                    sandQuiet = 0;
                    return;
                }
                if (++sandQuiet < STABLE) return;
                deliveries++;
                String pay = "";
                long count = sandBefore - now; // ungefaehr - waehrenddessen kann er Drops aufgehoben haben
                if (chat != null) {
                    Matcher m = DELIVERED_CHAT.matcher(chat);
                    if (m.find()) {
                        pay = ", " + m.group(2);
                        // HugoSMP schreibt "$474.264" - Punkt und Komma sind hier Tausendertrenner
                        String digits = m.group(2).replaceAll("[^0-9]", "");
                        long v = digits.isEmpty() ? 0 : Long.parseLong(digits);
                        if (v > 0) earned += v;
                        long n = (long) Money.parse(m.group(1));
                        if (n > 0) count = n;
                    }
                }
                info("%d " + kind().unit() + " an %s geliefert (%s/Stk%s).", count, chosen.owner(), Money.format(chosen.unitPrice()), pay);
                orderRetries = 0;
                // Blieb Sand uebrig, ist die Order jetzt voll - beim naechsten Mal ueberspringen. Sonst nahm sie alles und hat noch Platz.
                if (now > 0) skipOrders.add(orderId(chosen));
                if (now > 0 && deliveries < MAX_DELIVERIES) {
                    beginOrderCommand();
                    return;
                }
                finishOrder(null, 0);
            }
        }
    }

    /**
     * Mitschnitt der Order-Liste (Namen + Tooltips aller Plaetze) nach coconut/market/gui - damit sich ein unbekanntes
     * Format spaeter nachvollziehen laesst.
     */
    private void dumpOrderMenu(ScreenHandler h, String why) {
        try {
            StringBuilder sb = new StringBuilder("/order ").append(orderWord()).append(" - ").append(why).append('\n');
            for (int i = 0; i < Math.min(54, h.slots.size()); i++) {
                ItemStack st = h.getSlot(i).getStack();
                if (st.isEmpty()) continue;
                var snap = ItemRecognizer.snapshot(i, st);
                sb.append(i).append(": ").append(snap.itemKey()).append(" x").append(st.getCount()).append(" | ").append(snap.name()).append('\n');
                for (String l : snap.lore()) sb.append("    ").append(l).append('\n');
            }
            java.nio.file.Path dir = Coconut.FOLDER.resolve("market").resolve("gui");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Files.writeString(dir.resolve("order-" + why + "-" + System.currentTimeMillis() + ".txt"), sb.toString());
        } catch (Exception ignored) {
            // nur Hilfe zur Fehlersuche
        }
    }

    /** Ein neues Menue (andere Sync-ID) mit mindestens {@code size} eigenen Plaetzen, Inhalt schon da - sonst null. */
    private ScreenHandler freshMenu(int size) {
        if (!(mc.currentScreen instanceof HandledScreen<?> screen) || !isContainer(screen)) {
            stable = 0;
            if (--orderWait <= 0) orderFailed("Menue ging nicht auf");
            return null;
        }
        ScreenHandler h = screen.getScreenHandler();
        // Gleiche Sync-ID: meist das alte Menue. Manche Menues baut der Server aber im selben Fenster neu auf - dann zaehlt,
        // dass sich der Inhalt seit dem Klick geaendert hat.
        boolean sameWindow = h.syncId == lastSync && (clickSig == null || clickSig.equals(menuSig(h)));
        if (sameWindow || h.slots.size() - 36 < size) {
            stable = 0;
            if (--orderWait <= 0) orderFailed("Menue kam nicht");
            return null;
        }
        if (stable < STABLE) {
            stable++;
            return null;
        }
        return h;
    }

    private void click(ScreenHandler h, int slot) {
        clickSig = menuSig(h);
        mc.interactionManager.clickSlot(h.syncId, slot, 0, SlotActionType.PICKUP, mc.player);
        lastSync = h.syncId;
        stable = 0;
        orderWait = ORDER_TIMEOUT;
    }

    /**
     * Fingerabdruck des Menue-Inhalts: Namen aller Plaetze, bei Knoepfen (Papier) auch der Tooltip - der zeigt z. B. den
     * gewaehlten Filter. Tooltips der Orders selbst nicht: deren Zaehler frischt der Server laufend auf.
     */
    private static String menuSig(ScreenHandler h) {
        StringBuilder sb = new StringBuilder();
        for (Slot s : h.slots) {
            if (s.inventory instanceof PlayerInventory || s.getStack().isEmpty()) continue;
            ItemStack st = s.getStack();
            sb.append(s.id).append(':').append(ItemRecognizer.plain(st.getName()));
            if (st.isOf(Items.PAPER)) sb.append(ItemRecognizer.snapshot(s.id, st).lore());
            sb.append(';');
        }
        return sb.toString();
    }

    private static int slotNamed(ScreenHandler h, String part) {
        for (Slot s : h.slots) {
            if (s.inventory instanceof PlayerInventory || s.getStack().isEmpty()) continue;
            if (ItemRecognizer.plain(s.getStack().getName()).toLowerCase(Locale.ROOT).contains(part)) return s.id;
        }
        return -1;
    }

    private static String orderId(BuyOrder o) {
        return o.owner().toLowerCase(Locale.ROOT) + "|" + o.unitPrice() + "|" + o.target();
    }

    private void finishOrder(String problem, int cooldown) {
        // Noch eine Sorte uebrig (Holz): gleich hinterher liefern
        if (phase == Phase.ORDER && !orderQueue.isEmpty()) {
            if (problem != null) info("%s (%s).", problem, orderWord());
            orderItem = orderQueue.poll();
            deliveries = 0;
            beginOrderCommand();
            return;
        }
        if (mc.currentScreen != null) {
            if (isContainer(mc.currentScreen)) mc.player.closeHandledScreen();
            else mc.setScreen(null);
        }
        if (problem != null) info("%s - neuer Versuch in %d s.", problem, cooldown / 20);
        if (deliveries > 0 && earned > 0) info("Bisher %s verdient.", Money.format(earned));
        orderCooldown = cooldown;
        lastSandCount = countFarm();
        freshSand();
        closeGuard = CLOSE_GUARD;
        phase = Phase.FARM;
    }

    /**
     * Waechter: ein Fenster, das ihn anhaelt, zumachen. Server-Menues ordentlich (Paket an den Server), alle anderen
     * (z. B. ein Mod-Fenster) auch - sonst wartet er davor endlos (2026-12-09: 2 h). Tod und Ladebildschirm bleiben.
     */
    private void closeStuckScreen() {
        Screen s = mc.currentScreen;
        if (s == null || MacroScreens.passive(s) && !(s instanceof InventoryScreen)) return;
        if (s instanceof net.minecraft.client.gui.screen.DeathScreen || s instanceof net.minecraft.client.gui.screen.world.LevelLoadingScreen) return;
        if (diagnostics.recording()) diagnostics.event("stuck_screen_closed", Map.of("screen", s.getClass().getName(), "phase", phase.name()));
        info("Schliesse das Fenster %s - es hielt ihn an.", s.getClass().getSimpleName());
        if (s instanceof HandledScreen<?>) mc.player.closeHandledScreen();
        else mc.setScreen(null);
    }

    /** Ein fremdes Behaelter-Fenster (Server-Menue) - nicht das eigene Inventar. */
    private static boolean isContainer(Screen s) {
        return s instanceof HandledScreen<?> && !(s instanceof InventoryScreen) && !(s instanceof CreativeInventoryScreen);
    }

    /**
     * Debris: nie abschalten. Statt der Notbremse ein /rtp - die Server-Menues (/order, /shop) bleiben manchmal
     * 20-40 min stumm und kommen oft nach einem Weltwechsel wieder. Danach Einkauf sofort neu versuchen.
     */
    private void keepGoing(String cause, String why) {
        if (diagnostics.recording()) diagnostics.event("keep_going", Map.of("phase", phase.name(), "cause", cause));
        warning("%s - der Farmer bleibt an und versucht es nach /rtp weiter.", why);
        needCooldown.remove("xp");
        needCooldown.remove("totem");
        if (phase == Phase.SHOP && shopRun.running()) return; // laufender Einkauf darf erst fertig werden
        startRtp(null);
    }

    private void stop(String why) {
        if (diagnostics.recording()) diagnostics.event("module_stop", Map.of("phase", phase.name(),
            "cause", why.startsWith("Keine") ? "missing_tool" : "automation_stopped"));
        warning("Gestoppt: %s", why);
        releaseKeys();
        if (mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
        phase = Phase.START;
        toggle();
    }

    @Override
    public String getInfoString() {
        return switch (phase) {
            case RTP, RTP_MENU, RTP_WAIT, SETTLE -> "rtp";
            case ORDER -> "order";
            case SPAWN -> "spawn";
            case DROP -> "drop";
            case SHOP -> "shop";
            case REPAIR -> "repariert";
            default -> {
                long seconds = (System.nanoTime() - startedFarmingAt) / 1_000_000_000L;
                String count = harvested + " " + kind().unit();
                yield ancient && isActive() && seconds >= 60
                    ? count + " · " + Math.round(3600.0 * harvested / seconds) + "/h" : count;
            }
        };
    }
}

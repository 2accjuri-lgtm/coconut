package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.util.entity.EntityUtils;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.entity.EntityType;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
import net.minecraft.network.packet.s2c.play.WorldTimeUpdateS2CPacket;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.lwjgl.glfw.GLFW;

/**
 * Pearl Catch: eine Enderperle werfen und die Windkugel so hinterher, dass die Perle in
 * die Windkugel fliegt. Die Perle "landet" dann dort, mitten in der Luft, und man wird an
 * diese Stelle teleportiert.
 *
 * <p>Warum es so herum sein muss (aus dem Spielcode): eine Windkugel trifft nur Projektile
 * aus {@code #redirectable_projectile}, Perlen gehoeren nicht dazu. Die Perle dagegen trifft
 * die Windkugel, denn die ist trefferbar. Also muss die Windkugel genau dann auf der Bahn
 * der Perle stehen, wenn die dort vorbeikommt.
 *
 * <p>Die Physik, mit der gerechnet wird ({@code ThrownEntity.tick} bzw.
 * {@code ExplosiveProjectileEntity.tick}):
 * <ul>
 *   <li>Perle: Start 0,1 unter Augenhoehe, Tempo 1,5 plus eigene Bewegung. Je Tick erst
 *       Schwerkraft 0,03, dann Luftbremse 0,99, dann bewegen.</li>
 *   <li>Windkugel: Start auf Augenhoehe, Tempo 1,5 plus eigene Bewegung, dann schnurgerade:
 *       keine Schwerkraft, keine Bremse ({@code accelerationPower} 0, Drag 1).</li>
 *   <li>Treffer: der Weg der Perle in einem Tick schneidet die Hitbox der Windkugel
 *       (0,3125 Bloecke) plus Toleranz, die mit dem Alter der Perle von 0 auf 0,3 waechst.
 *       Die Perle ist zuerst geworfen und wird im Tick vor der Windkugel bewegt.</li>
 * </ul>
 *
 * <p><b>Ablauf:</b> Beim Druecken wird die Perle geplant: ihre Bahn vorausgerechnet und fuer
 * die Wartezeit, die der Ping vorgibt, Richtung und Treffpunkt der Windkugel exakt geloest.
 * Geworfen wird die Perle nur in eine Richtung, fuer die es - auch mit der Perle um 0,7 Grad
 * gestreut und auch einen Tick spaeter - noch einen sicheren Wurf der Windkugel gibt. Die
 * Windkugel selbst geht erst raus, wenn das Spawn-Paket der Perle da ist: sofort (nicht erst im
 * naechsten Tick), gerechnet auf die echte Startstelle und das echte Tempo der Perle. Das
 * Wurfpaket bringt die Richtung selbst mit, es braucht kein Bewegungspaket dafuer.
 *
 * <p><b>Timing:</b> Wie viele Server-Ticks nach der Perle die Windkugel ankommt, ergibt sich
 * aus Ping, Frame-Zeit und der Dauer des Server-Ticks (unbekannt). Gerechnet wird mit dem
 * fruehesten Fall; der Plan muss auch einen Tick spaeter sitzen, und wer einen Tick frueher
 * ankaeme, darf nicht direkt vor einem treffen. Vorher (Windkugel im naechsten Client-Tick)
 * war es Zufall, ob sie einen oder zwei Ticks spaeter ankam - bei flachen Wuerfen der
 * Unterschied zwischen Catch und Landung.
 *
 * <p><b>Gemessen</b> (2026-09-27, Superflat, integrierter Server, Latenz im Test simuliert):
 * ohne Latenz 31 von 31 (stehend, Sprint, Sprung, Fallen, Decke, Wand, -90 bis 80 Grad) und
 * 21 von 21 (seitlich laufen, Maus schwenken, beides mit Sprint oder Sprung); mit 40 ms
 * 21 von 21 und 25 von 31 - die Fehlwuerfe flache Wuerfe im Sprint und beim Fallen. Frueher
 * Laeufe mit 70 und 120 ms: rund 90 %. Unter einer niedrigen Decke geht ab etwa 70 ms Ping
 * physikalisch kein Catch mehr - dann kommt eine Warnung, und nichts wird geworfen.
 *
 * <p><b>Niedrige TPS:</b> gerechnet wird mit der gemessenen Dauer eines Server-Ticks (aus den
 * Zeit-Paketen, alle 20 Ticks), nicht mit festen 50 ms - sonst kaeme die Windkugel in weniger
 * Ticks an als gedacht, und der Catch saesse zu frueh. Test 2026-09-27: Server-Tick kuenstlich
 * 80 ms (gemessen 84) 36 von 36, {@code /tick rate 10} (gemessen 100) 12 von 12.
 *
 * <p><b>Jede Richtung:</b> ist die Blickrichtung nicht fangbar (flach oder nach unten - die
 * Perle landet, bevor eine spaeter geworfene Windkugel sie einholen kann -, Decke, Wand), wird
 * die Perle in dieselbe Richtung, aber so wenig wie moeglich steiler oder flacher geworfen, bis
 * der Catch sicher ist. Die eigene Bewegung (Gehen, Sprinten, Springen, Fallen, Aufkommen,
 * Elytren) wird fuer den Moment jedes Wurfs vorausgesagt.
 *
 * <p>Die Perle geht mit dem Bewegungspaket raus, das in ihre Richtung schaut ({@link Rotations});
 * die Windkugel nimmt die Richtung aus ihrem eigenen Wurfpaket. Die Kamera bleibt, wo sie ist -
 * Maus schwenken und seitlich laufen stoeren nicht. Geworfen wird direkt ({@code interactItem}) - eine Truhe im
 * Blick wird nicht geoeffnet.
 *
 * <p>Erste Vorlage war das Modul aus {@code silk-id-1.0.0.jar} (warf beides in Blickrichtung
 * und traf dadurch nur zufaellig). Das Corz-Modul liess sich nicht auslesen: alle Konstanten
 * und Aufrufe loest dort die Lizenz-DLL zur Laufzeit auf.
 */
public class PearlCatch extends Module {
    private static final double PEARL_GRAVITY = 0.03;
    private static final double PEARL_DRAG = 0.99;
    private static final double PEARL_DRAG_WATER = 0.8;
    private static final double SPEED = 1.5;

    /** Halbe Kantenlaenge und Hoehe der Windkugel. */
    private static final double WIND_HALF = 0.15625;
    private static final double WIND_SIZE = 0.3125;

    private static final int MAX_TICKS = 60;

    /** Hoechstens so viele Server-Ticks nach der Perle kann die Windkugel ankommen (sehr hoher Ping). */
    private static final int MAX_WAIT = 8;

    /** So lange (Ticks) wird auf das Spawn-Paket der Perle gewartet, dann nach Plan geworfen. */
    private static final int SPAWN_TIMEOUT = 10;

    /** So viele Treffpunkte je Wurfrichtung werden durchgeprueft, die vielversprechendsten zuerst. */
    private static final int MAX_CANDIDATES = 12;


    /**
     * Die volle Streuung der Windkugel ({@code setVelocity}: je Achse bis 0,0172 = 1 Grad).
     * Plaene, die sie aushalten, werden bis TIGHT_RANGE Grad neben dem Blick bevorzugt.
     */
    private static final float WIND_SPREAD_FULL = 1.0F;
    private static final float TIGHT_RANGE = 60.0F;
    private static final int TIGHT_FLIGHT = 14;

    /** So viele Ticks muss die Perle nach dem Treffer noch in der Luft sein koennen. */
    private static final int AIR_TICKS = 4;

    /**
     * Wie streng ein Plan geprueft wird. STRICT: auch einen Tick frueher und spaeter weit weg
     * gefangen, volle Streuung. TIGHT: einen Tick spaeter, volle Streuung. NORMAL: einen Tick
     * spaeter, uebliche Streuung. MINIMAL: einen Tick spaeter, halbe Streuung. BARE: nur wie
     * geplant, halbe Streuung - der letzte Ausweg.
     */
    private static final int STRICT = 3;
    private static final int TIGHT = 2;
    private static final int NORMAL = 1;
    private static final int MINIMAL = 0;
    private static final int BARE = -1;
    private static final int ROTATION_PRIORITY = 90;

    /**
     * So weit (Grad) darf jeder Wurf verzogen sein, und der Catch muss trotzdem sitzen - Perle
     * und Windkugel gegeneinander, also bis zum Doppelten zwischen beiden.
     */
    private static final float SPREAD = 0.7F;

    /** So weit (Bloecke) darf die vorausgesagte eigene Hoehe daneben liegen. */
    private static final double POSITION_SLACK = 0.12;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> catchKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("catch-key")
        .description("Taste: Perle werfen und die Windkugel so hinterher, dass die Perle sie in der Luft trifft.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Boolean> leftClick = sgGeneral.add(new BoolSetting.Builder()
        .name("left-click")
        .description("Mit einer Enderperle in der Hand: Linksklick macht den Catch, Rechtsklick wirft sie ganz normal.")
        .defaultValue(true)
        .build());

    private final Setting<Double> minDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("min-distance")
        .description("So viele Bloecke fliegt die Perle mindestens, bevor sie gefangen wird. Naeher faengt es nie - auch nicht, wenn die Windkugel frueher ankommt.")
        .defaultValue(8.0)
        .min(3.0)
        .max(30.0)
        .sliderRange(3.0, 20.0)
        .build());

    private final Setting<Integer> switchDelay = sgGeneral.add(new IntSetting.Builder()
        .name("switch-delay")
        .description("Ticks nach der Windkugel, bis zurueck auf den alten Slot gewechselt wird.")
        .defaultValue(1)
        .range(0, 10)
        .sliderRange(0, 5)
        .build());

    /**
     * Ein Catch: die Perle in Richtung {@code pearlYaw/pearlPitch}, {@code delay} Ticks spaeter die
     * Windkugel in Richtung {@code yaw/pitch}; Treffpunkt {@code meet} im Tick {@code meetTick}.
     */
    public record Plan(int delay, float pearlYaw, float pearlPitch, float yaw, float pitch, Vec3d meet, int meetTick, int robust) {}

    /** Wo man nach der Bewegung eines kommenden Ticks steht und wie weit man sich darin bewegt hat. */
    private record Motion(Vec3d pos, Vec3d move, boolean onGround) {}

    /** Slot vor dem Wurf, -1 = nichts zurueckzustellen. */
    private int originalSlot = -1;

    /** Auf Tastendruck bestellt - geworfen wird am Anfang des naechsten Ticks. */
    private boolean requested;

    /** Der Plan fuer die Windkugel, solange sie noch aussteht. */
    private Plan plan;

    /** Ticks bis zur Windkugel, -1 = keine geplant. */
    private int windIn = -1;

    /** Die Windkugel geht mit dem naechsten Bewegungspaket raus. */
    private boolean windQueued;

    /** Die Perle geht mit dem naechsten Bewegungspaket raus. */
    private boolean pearlQueued;

    /** Die Perle ist geworfen, jetzt wird auf ihr Spawn-Paket gewartet. */
    private boolean awaitingSpawn;
    private int awaitTicks;

    /** Wie der Server die Perle gespawnt hat - aus ihrem Spawn-Paket (Netzwerk-Thread). */
    private volatile Vec3d spawnPos;
    private volatile Vec3d spawnVelocity;
    private volatile long spawnAt;

    /** Gemessene Dauer eines Server-Ticks (ms) und das letzte Zeit-Paket dazu. */
    private volatile double tickMs = 50.0;
    private long lastGameTime = -1;
    private long lastTimeAt;

    /** Ticks bis zum Zurueckwechseln, -1 = keins geplant. */
    private int backIn = -1;

    public PearlCatch() {
        super(Categories.Combat, "pearl-catch", "Wirft eine Perle und die Windkugel so, dass die Perle sie in der Luft trifft.", "pearl", "perle", "wind");
    }

    @Override
    public void onDeactivate() {
        restore();
        requested = false;
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press && mc.currentScreen == null && catchKey.get().matches(event.input)) requested = true;
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action != KeyAction.Press || mc.currentScreen != null || mc.player == null) return;
        if (catchKey.get().matches(event.input)) {
            requested = true;
            return;
        }

        // Linksklick mit Perle in der Hand: Catch statt Schlag (der Klick kommt beim Spiel nicht an)
        if (leftClick.get() && event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT && mc.player.getMainHandStack().isOf(Items.ENDER_PEARL)) {
            requested = true;
            event.cancel();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            tickMs = 50.0;
            lastGameTime = -1;
            originalSlot = -1;
            windIn = backIn = -1;
            windQueued = requested = pearlQueued = awaitingSpawn = false;
            plan = null;
            return;
        }

        // Menue offen: nichts mehr werfen, aber den Slot zurueckstellen
        if (mc.currentScreen != null) {
            requested = false;
            if (windIn >= 0 || backIn >= 0) restore();
            return;
        }

        if (awaitingSpawn && spawnPos == null && ++awaitTicks > SPAWN_TIMEOUT) {
            // Kein Spawn-Paket (sehr hoher Ping?): mit dem vorausberechneten Plan werfen
            awaitingSpawn = false;
            throwWind();
        }

        // Erst herunterzaehlen, dann neu starten: sonst liefe die Windkugel schon im Tick der
        // Perle los, und der gerechnete Abstand stimmte nicht mehr
        if (windIn > 0 && --windIn == 0) throwWind();
        if (backIn > 0 && --backIn == 0) restore();

        if (requested) {
            requested = false;
            start();
        }
    }

    /**
     * Am Anfang eines Ticks: den Catch planen, dann die Perle bestellen - sie geht nach dem
     * Bewegungspaket dieses Ticks raus, das schon in ihre Richtung schaut; die Windkugel
     * {@code delay} Ticks spaeter ebenso. Beide Wuerfe kommen so im selben Takt beim Server an,
     * und ihr Abstand ist genau der gerechnete.
     */
    private void start() {
        if (mc.interactionManager == null || windIn >= 0 || windQueued || pearlQueued || awaitingSpawn) return;

        FindItemResult pearl = InvUtils.findInHotbar(Items.ENDER_PEARL);
        if (!pearl.found()) {
            warning("Keine Enderperle in der Hotbar.");
            return;
        }
        FindItemResult wind = InvUtils.findInHotbar(Items.WIND_CHARGE);
        if (!wind.found()) {
            warning("Keine Windkugel in der Hotbar.");
            return;
        }
        if (coolingDown(Items.ENDER_PEARL)) return;
        if (coolingDown(Items.WIND_CHARGE)) {
            warning("Windkugel laedt noch - kein Catch.");
            return;
        }

        Plan found = search();
        if (found == null) {
            warning("Hier ist kein Catch moeglich - die Perle schlaegt in jede Richtung vor %.0f Bloecken auf (Decke oder Wand direkt vor dir?).", minDistance.get());
            return;
        }

        if (originalSlot == -1) originalSlot = mc.player.getInventory().getSelectedSlot();
        backIn = -1;
        plan = found;
        pearlQueued = true;
        Rotations.rotate(found.pearlYaw(), found.pearlPitch(), ROTATION_PRIORITY, this::pearlNow);
    }

    private void pearlNow() {
        pearlQueued = false;
        if (mc.player == null || mc.interactionManager == null || plan == null) return;

        FindItemResult pearl = InvUtils.findInHotbar(Items.ENDER_PEARL);
        if (!pearl.found() || coolingDown(Items.ENDER_PEARL)) {
            restore();
            return;
        }
        spawnPos = null;
        use(pearl.slot());
        awaitingSpawn = true;
        awaitTicks = 0;
    }

    /**
     * Das Spawn-Paket der eigenen Perle: ihre echte Startstelle und ihr echtes Tempo, samt der
     * Streuung, die der Server gewuerfelt hat. Die Windkugel wird darauf gerechnet.
     */
    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (event.packet instanceof WorldTimeUpdateS2CPacket time) {
            measureTick(time.time());
            return;
        }
        if (!awaitingSpawn || spawnPos != null || mc.player == null) return;
        if (!(event.packet instanceof EntitySpawnS2CPacket packet) || packet.getEntityType() != EntityType.ENDER_PEARL) return;
        if (packet.getEntityData() != mc.player.getId()) return;

        spawnVelocity = packet.getVelocity();
        spawnAt = System.nanoTime();
        spawnPos = new Vec3d(packet.getX(), packet.getY(), packet.getZ());

        // Nicht auf den naechsten Tick warten: der kaeme irgendwann in den naechsten 50 ms, und
        // ob die Windkugel dann noch vor dem naechsten Server-Tick ankommt, waere Zufall (Tests:
        // mal einer, mal zwei Ticks nach der Perle - bei flachen Wuerfen der Unterschied zwischen
        // Catch und Landung). Sofort geworfen ist der Abstand fest.
        mc.execute(this::onSpawn);
    }

    /**
     * Wie lange ein Server-Tick gerade wirklich dauert: der Server schickt alle 20 Ticks seine
     * Spielzeit, die Zeit zwischen zwei solchen Paketen durch die vergangenen Ticks. Bei 20 TPS
     * 50 ms, bei 10 TPS 100 ms. Ohne das kaeme die Windkugel auf Servern mit niedrigen TPS
     * in weniger Ticks an als gerechnet - der Catch saesse zu frueh.
     */
    private void measureTick(long gameTime) {
        long now = System.nanoTime();
        if (lastGameTime >= 0) {
            long ticks = gameTime - lastGameTime;
            double ms = (now - lastTimeAt) / 1_000_000.0;
            if (ticks > 0 && ticks <= 200 && ms > 0) {
                double sample = MathHelper.clamp(ms / ticks, 25.0, 1000.0);
                // Schnell folgen, aber das Zittern der Paketlaufzeit glaetten
                tickMs += (sample - tickMs) * 0.5;
            }
        }
        lastGameTime = gameTime;
        lastTimeAt = now;
    }

    /** Gleich nach dem Spawn-Paket, auf dem Spiel-Thread, noch vor dem naechsten Tick. */
    private void onSpawn() {
        Vec3d pos = spawnPos;
        if (!awaitingSpawn || pos == null || mc.player == null || mc.interactionManager == null) return;
        awaitingSpawn = false;
        throwWindOnPearl(pos, spawnVelocity);
    }

    /**
     * Die Windkugel auf die echte Perle rechnen und werfen. Weil erst nach dem Spawn-Paket
     * geworfen wird, kann sie beim Server nie im selben Tick wie die Perle ankommen - vorher kam
     * das bei Lag oder niedriger TPS vor: beide Pakete im selben Tick, die Windkugel startete
     * direkt neben der Perle, und man wurde dorthin teleportiert, wo man schon stand.
     *
     * <p>Wie viele Server-Ticks nach dem Spawn sie ankommt: das Spawn-Paket brauchte eine halbe
     * Ping-Zeit zu uns, die Windkugel braucht eine halbe zurueck, dazu die Zeit bis zum naechsten
     * Bewegungspaket. Einen Tick mehr oder weniger haelt der Plan aus.
     */
    private void throwWindOnPearl(Vec3d pos, Vec3d velocity) {
        double oneWay = EntityUtils.getPing(mc.player) / 2.0;
        double sinceSpawn = (System.nanoTime() - spawnAt) / 1_000_000.0;
        // Wann die Windkugel ankommt, haengt auch davon ab, wie lange der Server-Tick dauerte, in
        // dem die Perle gespawnt ist (das Spawn-Paket geht erst an seinem Ende raus) - unbekannt,
        // 2 bis 45 ms. Gerechnet wird mit dem fruehesten Fall; die Plaene muessen auch einen Tick
        // spaeter noch sitzen (Tests mit 40 und 120 ms Ping: sonst fast die Haelfte daneben).
        int expected = MathHelper.clamp((int) Math.floor((2 * oneWay + sinceSpawn + 2) / tickMs) + 1, 1, MAX_WAIT);

        Plan windPlan = null;
        for (int[] attempt : new int[][] {{expected, STRICT}, {expected, TIGHT}, {expected, NORMAL}, {expected, MINIMAL}, {expected, BARE}, {expected + 1, BARE}}) {
            if (windPlan != null || attempt[0] < 1) continue;
            windPlan = solveWind(pos, velocity, attempt[0], attempt[1]);
        }
        if (windPlan != null) plan = windPlan;
        windImmediately();
    }

    /**
     * Die Windkugel sofort werfen, ohne Bewegungspaket: das Wurfpaket bringt die Richtung
     * selbst mit, und der Server dreht den Spieler danach ({@code onPlayerInteractItem}).
     */
    private void windImmediately() {
        Plan p = plan;
        plan = null;
        if (p == null || mc.player == null || mc.interactionManager == null) {
            restore();
            return;
        }

        FindItemResult wind = InvUtils.findInHotbar(Items.WIND_CHARGE);
        if (wind.found() && !coolingDown(Items.WIND_CHARGE)) {
            float yaw = mc.player.getYaw();
            float pitch = mc.player.getPitch();
            mc.player.setYaw(p.yaw());
            mc.player.setPitch(p.pitch());
            use(wind.slot());
            mc.player.setYaw(yaw);
            mc.player.setPitch(pitch);
        }

        backIn = switchDelay.get();
        if (backIn == 0) restore();
    }

    /** Die Windkugel bestellen: sie geht nach dem Bewegungspaket raus, das in ihre Richtung schaut. */
    private void throwWind() {
        windIn = -1;
        if (plan == null) return;

        windQueued = true;
        Rotations.rotate(plan.yaw(), plan.pitch(), ROTATION_PRIORITY, this::windNow);
    }

    private void windNow() {
        windQueued = false;
        plan = null;
        if (mc.player == null || mc.interactionManager == null) return;

        FindItemResult wind = InvUtils.findInHotbar(Items.WIND_CHARGE);
        if (wind.found() && !coolingDown(Items.WIND_CHARGE)) use(wind.slot());

        backIn = switchDelay.get();
        if (backIn == 0) restore();
    }

    // ------------------------------------------------------------------ Treffpunkt

    /**
     * Den Catch suchen: zuerst mit der Perle genau in Blickrichtung. Geht das nicht (flach oder
     * nach unten gezielt, Decke, zu nah an einer Wand), wird die Perle in dieselbe Richtung, aber
     * so wenig wie moeglich steiler oder flacher geworfen, dass sie sicher gefangen wird.
     */
    public Plan search() {
        float yaw = mc.player.getYaw();
        float look = mc.player.getPitch();
        int wait = pingWait();
        Motion[] motion = predict(wait);

        // Bis TIGHT_RANGE Grad neben dem Blick wird ein Plan gesucht, der auch die volle Streuung
        // der Windkugel aushaelt (weite, flache Treffpunkte schaffen das oft nicht - dort
        // verfehlte sonst jeder vierte Wurf). Gibt es keinen, der erste, der die uebliche aushaelt.
        Plan loose = null;
        for (int i = 0; i <= 120; i++) {
            // 0, dann abwechselnd steiler (nach oben zuerst) und flacher, in 1,5-Grad-Schritten
            for (int sign : i == 0 ? new int[] {0} : new int[] {-1, 1}) {
                float pitch = look + sign * i * 1.5F;
                if (pitch < -89.9F || pitch > 89.9F) continue;
                boolean tryTight = i * 1.5F <= TIGHT_RANGE;
                if (tryTight) {
                    Plan plan = solve(yaw, pitch, motion, wait, TIGHT);
                    if (plan != null) return plan;
                }
                if (loose == null) {
                    loose = solve(yaw, pitch, motion, wait, NORMAL);
                    if (loose != null && !tryTight) return loose;
                }
            }
            if (loose != null && i * 1.5F >= TIGHT_RANGE) return loose;
        }
        return loose;
    }

    /**
     * Den besten Plan fuer eine Perle in diese Richtung: fuer jede Wartezeit alle Treffpunkte
     * exakt loesen, jeden gegen einen Tick Verschiebung pruefen, den robustesten nehmen.
     */
    Plan solve(float yaw, float pitch) {
        int wait = pingWait();
        return solve(yaw, pitch, predict(wait), wait, NORMAL);
    }

    /**
     * So viele Server-Ticks nach der Perle kommt die Windkugel an: ihr Spawn-Paket braucht einen
     * halben Ping zu uns, die Windkugel geht sofort zurueck und braucht noch einen halben, dazu
     * etwas Zeit fuer den Server-Tick selbst. Die Windkugel wird spaeter auf die echte Ankunft
     * gerechnet; der Vorplan waehlt damit nur die Wurfrichtung der Perle.
     */
    private int pingWait() {
        double ping = EntityUtils.getPing(mc.player);
        return MathHelper.clamp((int) Math.floor((ping + 7) / tickMs) + 1, 1, MAX_WAIT);
    }

    private Plan solve(float yaw, float pitch, Motion[] motion, int onlyWait, int level) {
        double eye = mc.player.getEyeY() - mc.player.getY();
        Vec3d start = motion[0].pos().add(0, eye - 0.1, 0);
        List<Vec3d> pearl = pearlPath(start, look(yaw, pitch).multiply(SPEED).add(shooterMove(motion[0])));
        if (pearl.size() < 3) return null;

        // 1. Alle exakten Treffpunkte: fuer jede Wartezeit und jeden Tick der Perle
        List<Candidate> exact = new ArrayList<>();
        for (int wait = onlyWait; wait <= onlyWait; wait++) {
            // Wo die Windkugel startet: Augen nach der Bewegung des Ticks, in dem sie geworfen wird
            Vec3d eyes = motion[wait].pos().add(0, eye, 0);
            Vec3d move = shooterMove(motion[wait]);

            // Mindestens zwei Ticks vor dem Aufschlag treffen: kurz ueber dem Boden entscheidet sonst
            // die kleine Streuung der Wuerfe, ob die Perle zuerst die Windkugel oder den Boden trifft
            for (int m = wait; m + 3 < pearl.size(); m++) {
                Vec3d meet = meetOnSegment(pearl.get(m), pearl.get(m + 1), eyes, move, m - wait);
                if (meet == null || meet.distanceTo(start) < minDistance.get() || !clearPath(eyes, meet)) continue;

                // Die Windkugel startet an der Unterkante auf Augenhoehe; ihre Mitte soll auf die Perle
                Vec3d velocity = meet.subtract(0, WIND_SIZE / 2, 0).subtract(eyes).multiply(1.0 / (m - wait));
                Vec3d direction = velocity.subtract(move);
                if (direction.lengthSquared() < 1e-6) continue;

                Candidate c = new Candidate(wait, m, eyes, direction.normalize(), meet, move);
                c.score = score(pearl, c.spawn, c.direction, move, wait, m);
                exact.add(c);
            }
        }
        if (exact.isEmpty()) return null;

        // 2. Der Reihe nach, die vielversprechendsten zuerst: fein nachzielen, dann alle
        //    Sicherheitspruefungen. Der erste, der alle besteht, wird geworfen.
        exact.sort((a, b) -> Double.compare(b.score, a.score));
        for (int i = 0; i < Math.min(MAX_CANDIDATES, exact.size()); i++) {
            Candidate c = refine(pearl, exact.get(i));
            int robust = safety(c, pearl, start, level);
            if (robust < 0) continue;

            // Die Windkugel passt sich spaeter der echten Perle an - aber prallt die gestreute Perle
            // vorher an Decke oder Wand, ist nichts mehr zu retten. Also muss auch die verzogene
            // Perle frei bis hinter den Treffpunkt fliegen.
            if (!spreadClear(start, yaw, pitch, shooterMove(motion[0]), c.meetTick)) continue;

            // Die Windkugel wird spaeter auf die echte, gestreute Perle neu gerechnet. Auch fuer
            // jede um SPREAD Grad verzogene Perle muss es dann noch einen Wurf geben, der einen Tick
            // Verspaetung aushaelt - sonst bleibt nur ein Plan, der auf den Tick genau sitzen muss
            // (Tests mit Ping: das waren fast alle restlichen Fehlwuerfe).
            if (level >= NORMAL && !windAdapts(start, yaw, pitch, motion, c.wait)) continue;

            // Streng: auch wenn das Spawn-Paket spaet verarbeitet wird (langsamer Frame, langer
            // Server-Tick) und die Windkugel erst einen Tick spaeter ankommen kann, muss es fuer
            // die Perle in diese Richtung noch einen Wurf geben
            if (level >= TIGHT && c.wait + 1 <= MAX_WAIT && !windAdapts(start, yaw, pitch, predict(c.wait + 1), c.wait + 1)) continue;

            float windYaw = (float) Math.toDegrees(Math.atan2(-c.direction.x, c.direction.z));
            float windPitch = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(c.direction.y, -1.0, 1.0)));
            float current = mc.player.getYaw();
            return new Plan(c.wait, current + MathHelper.wrapDegrees(yaw - current), pitch,
                current + MathHelper.wrapDegrees(windYaw - current), windPitch, c.meet, c.meetTick, robust);
        }
        return null;
    }

    /**
     * Haelt dieser Wurf allem stand, was beim Server anders laufen kann? Gibt zurueck, bei wie
     * vielen der drei Zeitverschiebungen der Catch sitzt, oder -1, wenn er nicht sicher ist.
     */
    private int safety(Candidate best, List<Vec3d> pearl, Vec3d start, int level) {
        boolean strict = level >= STRICT;
        float windSpread = level >= TIGHT ? WIND_SPREAD_FULL : level == NORMAL ? SPREAD : SPREAD / 2;
        boolean later = level >= MINIMAL;

        // Weite Treffpunkte streuen am meisten (Tests: die letzten Fehlwuerfe lagen alle ueber
        // 25 Bloecke weit) - die strengen Stufen wollen einen kuerzeren Flug der Windkugel
        if (level >= TIGHT && best.meetTick - best.wait > TIGHT_FLIGHT) return -1;
        if (depth(pearl, best.spawn, best.direction.multiply(SPEED).add(best.move), best.wait) < 0.05) return -1;

        // Zeitlich: wie geplant und mit einem Tick Verspaetung der Windkugel (Lag) muss der Catch
        // sitzen, und zwar weit genug weg. Kommen beide Wuerfe dagegen im selben Server-Tick an
        // (selten, braucht eine Schwankung ueber 50 ms), startet die Windkugel direkt neben der
        // Perle: dann darf sie ruhig verfehlt werden - die Perle fliegt normal weiter -, aber sie
        // darf nicht sofort hineinfliegen, sonst wird man dorthin teleportiert, wo man schon steht.
        Vec3d windVelocity = best.direction.multiply(SPEED).add(best.move);
        int robust = 0;
        for (int shift = -1; shift <= 1; shift++) {
            // Frueher als einen Tick nach der Perle kann die Windkugel nicht ankommen (sie wartet auf deren Spawn)
            if (best.wait + shift < 1) continue;
            int hit = firstHit(pearl, best.spawn, windVelocity, best.wait + shift);
            // Ein Catch zaehlt nur weit genug weg und hoch genug in der Luft: trifft die Windkugel
            // erst kurz vor dem Aufschlag, landet man praktisch auf dem Boden. Das passierte bei
            // flachen Wuerfen, wenn die Windkugel einen Tick spaeter ankam als gerechnet.
            boolean far = hit >= 0 && hit + AIR_TICKS < pearl.size() && pearl.get(hit).distanceTo(start) >= minDistance.get();
            if (far) robust++;
            // Streng: auch einen Tick frueher muss es sitzen (die Ankunft kann nach beiden Seiten abweichen)
            if ((shift == 0 || shift > 0 && later || strict) && !far) return -1;
            // Einen Tick frueher darf die Windkugel ruhig verfehlen oder tief treffen - aber nie
            // naeher als die Mindestdistanz (sonst ist die Perle gefangen, bevor sie geflogen ist)
            if (shift < 0 && hit >= 0 && pearl.get(hit).distanceTo(start) < minDistance.get()) return -1;
        }

        // Der Server streut jeden Wurf ein wenig ({@code setVelocity}: je Achse bis 0,0172, also
        // bis gut 1 Grad) - die Perle und die Windkugel, unabhaengig voneinander. Auch mit beiden
        // um SPREAD Grad gegeneinander verzogen muss der Treffer sitzen (Tests: Treffpunkte
        // 20 Bloecke weg verfehlten sonst jedes fuenfte Mal). Die verzogenen Perlenbahnen pruefen
        // auch, ob die Perle vorher an Decke oder Wand kommt.
        float windYawDeg = (float) Math.toDegrees(Math.atan2(-best.direction.x, best.direction.z));
        float windPitchDeg = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(best.direction.y, -1.0, 1.0)));
        // Die Streuung der Perle faellt weg: die Windkugel wird auf die echte Perle gerechnet
        // (Spawn-Paket). Bleibt die Streuung der Windkugel selbst.
        float w = windSpread;
        float diagonal = Math.min(w, SPREAD);
        for (float[] d : new float[][] {{0, 0}, {w, 0}, {-w, 0}, {0, w}, {0, -w},
            {diagonal, diagonal}, {diagonal, -diagonal}, {-diagonal, diagonal}, {-diagonal, -diagonal}}) {
            Vec3d scattered = look(windYawDeg + d[1], windPitchDeg + d[0]).multiply(SPEED).add(best.move);
            if (depth(pearl, best.spawn, scattered, best.wait) <= 0) return -1;

            // Die Windkugel ist gut einen Drittelblock gross: mit ihrer ganzen Breite frei bis zum
            // Treffpunkt, sonst zerplatzt sie vorher an einer Kante (Wand, Decke)
            if (!windClear(best.spawn, scattered, best.meetTick - best.wait + 1)) return -1;
        }

        // Die eigene Position ist nur vorausgesagt - beim Springen und Fallen liegt sie leicht
        // daneben. Auch mit der Windkugel ein Stueck hoeher oder tiefer muss es sitzen.
        for (double dy : new double[] {POSITION_SLACK, -POSITION_SLACK}) {
            if (level >= NORMAL && depth(pearl, best.spawn.add(0, dy, 0), windVelocity, best.wait) <= 0) return -1;
        }
        return robust;
    }

    /**
     * Die Windkugel auf eine bekannte Perle rechnen: sie startet {@code wait} Server-Ticks nach
     * ihr, von den Augen nach der Bewegung dieses Ticks. Treffpunkte wie im Vorplan, gleiche
     * Pruefungen - nur die Streuung der Perle faellt weg, die steht ja schon fest.
     */
    private Plan solveWind(Vec3d pearlStart, Vec3d pearlVelocity, int wait, int level) {
        List<Vec3d> pearl = pearlPath(pearlStart, pearlVelocity);
        // Geworfen wird sofort, zwischen zwei Ticks: vom Stand jetzt, mit der Bewegung des
        // letzten Ticks (die hat der Server mit dem letzten Bewegungspaket bekommen)
        Vec3d now = mc.player.getEntityPos();
        Motion motion = new Motion(now, now.subtract(mc.player.lastX, mc.player.lastY, mc.player.lastZ), mc.player.isOnGround());
        Vec3d eyes = now.add(0, mc.player.getEyeY() - mc.player.getY(), 0);

        Candidate c = windCandidate(pearl, pearlStart, eyes, shooterMove(motion), wait, level);
        if (c == null) return null;

        float windYaw = (float) Math.toDegrees(Math.atan2(-c.direction.x, c.direction.z));
        float windPitch = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(c.direction.y, -1.0, 1.0)));
        float current = mc.player.getYaw();
        return new Plan(c.wait, plan.pearlYaw(), plan.pearlPitch(), current + MathHelper.wrapDegrees(windYaw - current), windPitch,
            c.meet, c.meetTick, c.robust);
    }

    /** Der beste Wurf der Windkugel auf diese Perlenbahn, der die Pruefungen der Stufe besteht. */
    private Candidate windCandidate(List<Vec3d> pearl, Vec3d pearlStart, Vec3d eyes, Vec3d move, int wait, int level) {
        List<Candidate> exact = new ArrayList<>();
        for (int m = wait; m + 3 < pearl.size(); m++) {
            Vec3d meet = meetOnSegment(pearl.get(m), pearl.get(m + 1), eyes, move, m - wait);
            // Erst fangen, wenn die Perle ein Stueck geflogen ist
            if (meet == null || meet.distanceTo(pearlStart) < minDistance.get() || !clearPath(eyes, meet)) continue;

            Vec3d velocity = meet.subtract(0, WIND_SIZE / 2, 0).subtract(eyes).multiply(1.0 / (m - wait));
            Vec3d direction = velocity.subtract(move);
            if (direction.lengthSquared() < 1e-6) continue;

            Candidate c = new Candidate(wait, m, eyes, direction.normalize(), meet, move);
            c.score = score(pearl, c.spawn, c.direction, move, wait, m);
            exact.add(c);
        }

        exact.sort((a, b) -> Double.compare(b.score, a.score));
        for (int i = 0; i < Math.min(MAX_CANDIDATES, exact.size()); i++) {
            Candidate c = refine(pearl, exact.get(i));
            c.robust = safety(c, pearl, pearlStart, level);
            if (c.robust >= 0) return c;
        }
        return null;
    }

    /** Ein moeglicher Wurf der Windkugel, noch ohne Blickwinkel. */
    private static final class Candidate {
        final int wait;
        final int meetTick;
        final Vec3d spawn;
        final Vec3d direction;
        final Vec3d meet;
        final Vec3d move;
        double score;
        int robust;

        Candidate(int wait, int meetTick, Vec3d spawn, Vec3d direction, Vec3d meet, Vec3d move) {
            this.wait = wait;
            this.meetTick = meetTick;
            this.spawn = spawn;
            this.direction = direction;
            this.meet = meet;
            this.move = move;
        }
    }

    /**
     * Wie gut ein Wurf ist: wie tief die Perle beim geplanten Abstand durch die Windkugel
     * geht, dazu die Haelfte des schlechteren Falls mit einem Tick Verschiebung, und ein
     * wenig Abzug fuer spaete Treffpunkte (dort streuen beide Wuerfe weiter).
     */
    private static double score(List<Vec3d> pearl, Vec3d spawn, Vec3d direction, Vec3d move, int wait, int meetTick) {
        Vec3d velocity = direction.multiply(SPEED).add(move);
        double planned = depth(pearl, spawn, velocity, wait);
        if (planned <= 0) return planned - 10;

        double shifted = Math.min(depth(pearl, spawn, velocity, wait - 1), depth(pearl, spawn, velocity, wait + 1));
        return planned + 0.5 * Math.max(-0.5, shifted) - 0.01 * meetTick;
    }

    /** Um den exakten Wurf herum in kleinen Schritten nachzielen und das Beste behalten. */
    private static Candidate refine(List<Vec3d> pearl, Candidate start) {
        Vec3d move = start.move;
        double yaw = Math.atan2(-start.direction.x, start.direction.z);
        double pitch = -Math.asin(MathHelper.clamp(start.direction.y, -1.0, 1.0));
        Candidate best = start;

        double step = Math.toRadians(0.25);
        for (int dy = -8; dy <= 8; dy++) {
            for (int dp = -8; dp <= 8; dp++) {
                if (dy == 0 && dp == 0) continue;
                double y = yaw + dy * step;
                double p = pitch + dp * step;
                Vec3d direction = new Vec3d(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p));

                double s = score(pearl, start.spawn, direction, move, start.wait, start.meetTick);
                if (s > best.score) {
                    Candidate c = new Candidate(start.wait, start.meetTick, start.spawn, direction, start.meet, move);
                    c.score = s;
                    best = c;
                }
            }
        }
        return best;
    }

    /**
     * Wie tief die Perle durch die Windkugel geht, wenn die {@code wait} Ticks nach ihr startet
     * - positiv heisst Treffer. Je Tick {@code n}: der Weg der Perle gegen die Kugel, wie sie am
     * Anfang dieses Ticks steht (die aeltere Perle wird vor ihr bewegt). Gemessen gegen die
     * Mitte der Kugel mit ihrer halben Breite plus der Toleranz, die mit dem Alter der Perle
     * von 0 auf 0,3 waechst.
     */
    private static double depth(List<Vec3d> pearl, Vec3d spawn, Vec3d windVelocity, int wait) {
        if (wait < 0) return -1;

        double best = -1;
        for (int n = wait; n + 1 < pearl.size(); n++) {
            Vec3d center = spawn.add(windVelocity.multiply(n - wait)).add(0, WIND_SIZE / 2, 0);
            double margin = MathHelper.clamp((n - 2) / 20.0, 0.0, 0.3);
            double reach = WIND_HALF + margin;
            best = Math.max(best, reach - distanceToSegment(center, pearl.get(n), pearl.get(n + 1)));
        }
        return best;
    }

    /** Kommt die Windkugel mit ihrer ganzen Breite ohne Block bis {@code ticks} Ticks weit? */
    private boolean windClear(Vec3d spawn, Vec3d velocity, int ticks) {
        Vec3d end = spawn.add(velocity.multiply(ticks));
        for (double[] o : new double[][] {{0, WIND_HALF, 0}, {WIND_HALF, 0, WIND_HALF}, {-WIND_HALF, 0, WIND_HALF},
            {WIND_HALF, 0, -WIND_HALF}, {-WIND_HALF, 0, -WIND_HALF}, {WIND_HALF, WIND_SIZE, WIND_HALF}, {-WIND_HALF, WIND_SIZE, WIND_HALF},
            {WIND_HALF, WIND_SIZE, -WIND_HALF}, {-WIND_HALF, WIND_SIZE, -WIND_HALF}}) {
            Vec3d offset = new Vec3d(o[0], o[1], o[2]);
            if (!clearPath(spawn.add(offset), end.add(offset))) return false;
        }
        return true;
    }

    /** Findet die Windkugel auch fuer die gestreute Perle noch einen Wurf (Stufe MINIMAL)? */
    private boolean windAdapts(Vec3d start, float yaw, float pitch, Motion[] motion, int wait) {
        Vec3d eyes = motion[wait].pos().add(0, mc.player.getEyeY() - mc.player.getY(), 0);
        Vec3d move = shooterMove(motion[wait]);
        for (float[] d : new float[][] {{SPREAD, 0}, {-SPREAD, 0}, {0, SPREAD}, {0, -SPREAD}}) {
            List<Vec3d> pearl = pearlPath(start, look(yaw + d[1], pitch + d[0]).multiply(SPEED).add(shooterMove(motion[0])));
            if (windCandidate(pearl, start, eyes, move, wait, MINIMAL) == null) return false;
        }
        return true;
    }

    /** Fliegt die Perle auch um SPREAD Grad verzogen frei bis nach dem Treffpunkt? */
    private boolean spreadClear(Vec3d start, float yaw, float pitch, Vec3d move, int meetTick) {
        for (float[] d : new float[][] {{SPREAD, 0}, {-SPREAD, 0}, {0, SPREAD}, {0, -SPREAD}}) {
            if (pearlPath(start, look(yaw + d[1], pitch + d[0]).multiply(SPEED).add(move)).size() < meetTick + 3) return false;
        }
        return true;
    }

    /** Der erste Tick, in dem die Perle die Windkugel trifft, oder -1. */
    private static int firstHit(List<Vec3d> pearl, Vec3d spawn, Vec3d windVelocity, int wait) {
        if (wait < 0) return -1;
        for (int n = wait; n + 1 < pearl.size(); n++) {
            Vec3d center = spawn.add(windVelocity.multiply(n - wait)).add(0, WIND_SIZE / 2, 0);
            double margin = MathHelper.clamp((n - 2) / 20.0, 0.0, 0.3);
            if (distanceToSegment(center, pearl.get(n), pearl.get(n + 1)) < WIND_HALF + margin) return n;
        }
        return -1;
    }

    private static double distanceToSegment(Vec3d point, Vec3d a, Vec3d b) {
        Vec3d ab = b.subtract(a);
        double length = ab.lengthSquared();
        double t = length < 1e-9 ? 0 : MathHelper.clamp(point.subtract(a).dotProduct(ab) / length, 0.0, 1.0);
        return point.distanceTo(a.add(ab.multiply(t)));
    }

    /**
     * Die eigene Bewegung der naechsten Ticks vorhersagen; Eintrag {@code k} ist der Stand nach
     * der Bewegung von Tick {@code T+k} (T = jetzt). Waagerecht bleibt die Bewegung des letzten
     * Ticks (Gehen, Sprinten, Rutschen aendern sich in 1-3 Ticks kaum); senkrecht zaehlt die
     * Schwerkraft ({@code LivingEntity.travel}: -0,08, dann *0,98), ein Sprung am Boden (0,42) und
     * das Aufkommen auf einem Block. Mit Elytren, im Kreativflug, im Wasser und an Leitern bleibt
     * die Bewegung, wie sie ist.
     */
    private Motion[] predict(int ticks) {
        Motion[] out = new Motion[ticks + 1];
        Vec3d last = mc.player.getEntityPos().subtract(mc.player.lastX, mc.player.lastY, mc.player.lastZ);
        boolean steady = mc.player.isGliding() || mc.player.getAbilities().flying || mc.player.isTouchingWater() || mc.player.isClimbing();
        boolean ground = mc.player.isOnGround();

        double dy;
        if (steady) dy = last.y;
        else if (ground) dy = mc.options.jumpKey.isPressed() ? 0.42 : 0.0;
        else dy = mc.player.getVelocity().y;

        Vec3d pos = mc.player.getEntityPos();
        for (int k = 0; k <= ticks; k++) {
            Vec3d offset = pos.subtract(mc.player.getEntityPos());
            if (!steady && dy != 0 && !mc.world.isSpaceEmpty(mc.player, mc.player.getBoundingBox().offset(offset).offset(last.x, dy, last.z))) {
                // Aufgekommen (oder an der Decke): senkrecht nichts mehr
                if (dy < 0) ground = true;
                dy = 0;
            } else if (dy != 0) {
                ground = false;
            }

            Vec3d move = new Vec3d(last.x, dy, last.z);
            pos = pos.add(move);
            out[k] = new Motion(pos, move, ground);

            if (!steady) dy = ground ? 0 : (dy - 0.08) * 0.98;
        }
        return out;
    }

    /** Was der Server einem Wurf an eigener Bewegung mitgibt: die des letzten Ticks, senkrecht nur in der Luft. */
    private static Vec3d shooterMove(Motion motion) {
        return new Vec3d(motion.move().x, motion.onGround() ? 0.0 : motion.move().y, motion.move().z);
    }

    /** Die Perle Tick fuer Tick bis zum Aufschlag: Punkte ihrer Position (Unterkante). */
    private List<Vec3d> pearlPath(Vec3d start, Vec3d velocity) {
        List<Vec3d> points = new ArrayList<>();
        Vec3d pos = start;
        Vec3d v = velocity;
        points.add(pos);

        for (int tick = 0; tick < MAX_TICKS; tick++) {
            boolean water = mc.world.getFluidState(BlockPos.ofFloored(pos)).isIn(FluidTags.WATER);
            v = v.add(0.0, -PEARL_GRAVITY, 0.0).multiply(water ? PEARL_DRAG_WATER : PEARL_DRAG);
            Vec3d next = pos.add(v);

            HitResult block = mc.world.raycast(new RaycastContext(pos, next, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player));
            if (block.getType() != HitResult.Type.MISS) {
                points.add(block.getPos());
                break;
            }
            points.add(next);
            pos = next;
            if (pos.y < mc.world.getBottomY()) break;
        }
        return points;
    }

    /**
     * Ein Punkt auf der Strecke der Perle in Tick {@code m}, den die Windkugel nach
     * {@code windTicks} Ticks ihres Flugs genau erreicht - oder {@code null}. Ihr Weg ist
     * {@code windTicks * (1,5 * Richtung + Bewegung)}; gesucht ist also der Punkt, dessen
     * Abstand (ohne den Bewegungsanteil) genau {@code windTicks * 1,5} ist.
     */
    private static Vec3d meetOnSegment(Vec3d a, Vec3d b, Vec3d eyes, Vec3d move, int windTicks) {
        if (windTicks < 1) return null;
        Vec3d origin = eyes.add(move.multiply(windTicks)).add(0, WIND_SIZE / 2, 0);
        double reach = SPEED * windTicks;

        double da = a.distanceTo(origin) - reach;
        double db = b.distanceTo(origin) - reach;
        if (da > 0 == db > 0 && Math.abs(da) > 1e-9 && Math.abs(db) > 1e-9) return null;

        double lo = 0;
        double hi = 1;
        for (int i = 0; i < 30; i++) {
            double mid = (lo + hi) / 2;
            double d = a.lerp(b, mid).distanceTo(origin) - reach;
            if (d > 0 == da > 0) lo = mid;
            else hi = mid;
        }
        return a.lerp(b, (lo + hi) / 2);
    }

    /** Ist der Weg der Windkugel frei? Sonst zerplatzt sie vorher an einem Block. */
    private boolean clearPath(Vec3d from, Vec3d to) {
        return mc.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player))
            .getType() == HitResult.Type.MISS;
    }

    private static Vec3d look(float yaw, float pitch) {
        double rad = Math.PI / 180.0;
        return new Vec3d(
            -MathHelper.sin((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad)),
            -MathHelper.sin((float) (pitch * rad)),
            MathHelper.cos((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad))).normalize();
    }

    // ------------------------------------------------------------------ Werfen

    /** Slot waehlen und werfen - der Slotwechsel geht im selben Paket-Tick vor dem Wurf raus. */
    private void use(int slot) {
        InvUtils.swap(slot, false);
        if (mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND).isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
    }

    private boolean coolingDown(Item item) {
        return mc.player.getItemCooldownManager().isCoolingDown(item.getDefaultStack());
    }

    private void restore() {
        if (originalSlot != -1 && mc.player != null) InvUtils.swap(originalSlot, false);

        originalSlot = -1;
        windIn = backIn = -1;
        windQueued = pearlQueued = awaitingSpawn = false;
        plan = null;
    }

    @Override
    public String getInfoString() {
        return windIn >= 0 || windQueued || pearlQueued || awaitingSpawn ? "wirft" : null;
    }
}

package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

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
 * <p>Beim Druecken wird die Perlenbahn vorausgerechnet, dann fuer eine Wartezeit von 1 bis 3
 * Ticks Richtung und Treffpunkt der Windkugel exakt geloest. Bevorzugt wird eine Loesung, die
 * auch mit einem Tick mehr oder weniger Abstand noch trifft (der Ping verschiebt die Pakete),
 * dann die fruehere - beide Wuerfe streuen leicht, und je kuerzer die Strecke, desto weniger.
 * Geworfen wird nur, wenn der Plan auch mit einem Tick Verschiebung trifft; sonst (flach
 * oder nach unten gezielt, die Perle schlaegt zu frueh auf) kommt eine Warnung und nichts geht
 * raus. Gemessen im Test (2026-09-26, Superflat, stehend und sprintend, -90 bis -5 Grad):
 * letzter Lauf 18 von 18 geworfenen Perlen gefangen (davor 17 von 19, als noch Plaene mit nur
 * 2 von 3 Verschiebungen geworfen wurden), 1,4 bis 13,8 Bloecke ueber dem Boden; -5 Grad lehnt
 * es ab.
 *
 * <p>Die Windkugel geht mit der berechneten Richtung raus: das Bewegungspaket davor schaut
 * dorthin ({@link Rotations}), und der Server nimmt die Wurfrichtung ohnehin aus dem Wurfpaket.
 * Die Kamera bleibt, wo sie ist. Geworfen wird direkt ({@code interactItem}) - eine Truhe im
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
    private static final int MAX_WAIT = 3;
    private static final int ROTATION_PRIORITY = 90;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> catchKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("catch-key")
        .description("Taste: Perle werfen und die Windkugel so hinterher, dass die Perle sie in der Luft trifft.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Integer> switchDelay = sgGeneral.add(new IntSetting.Builder()
        .name("switch-delay")
        .description("Ticks nach der Windkugel, bis zurueck auf den alten Slot gewechselt wird.")
        .defaultValue(1)
        .range(0, 10)
        .sliderRange(0, 5)
        .build());

    /** Ein Treffpunkt: so viele Ticks nach der Perle die Windkugel, in diese Richtung. */
    public record Plan(int delay, float yaw, float pitch, Vec3d meet, int meetTick, int robust) {}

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
        if (event.action == KeyAction.Press && mc.currentScreen == null && catchKey.get().matches(event.input)) requested = true;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            originalSlot = -1;
            windIn = backIn = -1;
            windQueued = requested = false;
            plan = null;
            return;
        }

        // Menue offen: nichts mehr werfen, aber den Slot zurueckstellen
        if (mc.currentScreen != null) {
            requested = false;
            if (windIn >= 0 || backIn >= 0) restore();
            return;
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
     * Am Anfang eines Ticks: Treffpunkt ausrechnen, Perle werfen, Windkugel einplanen.
     * Die Perle geht vor dem Bewegungspaket dieses Ticks raus, die Windkugel nach dem
     * Bewegungspaket {@code wait} Ticks spaeter - so passt der Abstand zur Rechnung.
     */
    private void start() {
        if (mc.interactionManager == null || windIn >= 0 || windQueued) return;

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

        Plan found = solve(mc.player.getYaw(), mc.player.getPitch());
        if (found == null) {
            warning("Kein sicherer Treffpunkt - die Perle schlaegt zu frueh auf. Etwas hoeher zielen (ab etwa 10 Grad nach oben).");
            return;
        }

        if (originalSlot == -1) originalSlot = mc.player.getInventory().getSelectedSlot();
        backIn = -1;

        use(pearl.slot());
        plan = found;
        windIn = found.delay();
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
     * Den besten Plan fuer eine Perle in diese Richtung: fuer jede Wartezeit alle Treffpunkte
     * exakt loesen, jeden gegen einen Tick Verschiebung pruefen, den robustesten und dann
     * fruehesten nehmen.
     */
    Plan solve(float yaw, float pitch) {
        Vec3d start = new Vec3d(mc.player.getX(), mc.player.getEyeY() - 0.1, mc.player.getZ());
        Vec3d moved = mc.player.getEntityPos().subtract(mc.player.lastX, mc.player.lastY, mc.player.lastZ);
        Vec3d move = new Vec3d(moved.x, mc.player.isOnGround() ? 0.0 : moved.y, moved.z);
        List<Vec3d> pearl = pearlPath(start, look(yaw, pitch).multiply(SPEED).add(move));
        if (pearl.size() < 3) return null;

        // 1. Alle exakten Treffpunkte: fuer jede Wartezeit und jeden Tick der Perle
        List<Candidate> exact = new ArrayList<>();
        for (int wait = 1; wait <= MAX_WAIT; wait++) {
            // Wo die Windkugel startet: Augen nach den Bewegungen bis zu ihrem Wurf
            Vec3d eyes = mc.player.getEyePos().add(move.multiply(wait + 1));

            // Mindestens zwei Ticks vor dem Aufschlag treffen: kurz ueber dem Boden entscheidet sonst
            // die kleine Streuung der Wuerfe, ob die Perle zuerst die Windkugel oder den Boden trifft
            for (int m = wait; m + 3 < pearl.size(); m++) {
                Vec3d meet = meetOnSegment(pearl.get(m), pearl.get(m + 1), eyes, move, m - wait);
                if (meet == null || !clearPath(eyes, meet)) continue;

                // Die Windkugel startet an der Unterkante auf Augenhoehe; ihre Mitte soll auf die Perle
                Vec3d velocity = meet.subtract(0, WIND_SIZE / 2, 0).subtract(eyes).multiply(1.0 / (m - wait));
                Vec3d direction = velocity.subtract(move);
                if (direction.lengthSquared() < 1e-6) continue;

                Candidate c = new Candidate(wait, m, eyes, direction.normalize(), meet);
                c.score = score(pearl, c.spawn, c.direction, move, wait, m);
                exact.add(c);
            }
        }
        if (exact.isEmpty()) return null;

        // 2. Die besten davon fein nachzielen: so, dass auch ein Tick mehr oder weniger Abstand
        //    (der Ping schiebt die Pakete) noch trifft
        exact.sort((a, b) -> Double.compare(b.score, a.score));
        Candidate best = null;
        for (int i = 0; i < Math.min(4, exact.size()); i++) {
            Candidate c = refine(pearl, exact.get(i), move);
            if (best == null || c.score > best.score) best = c;
        }
        if (best == null || depth(pearl, best.spawn, best.direction.multiply(SPEED).add(move), best.wait) < 0.05) return null;

        int robust = 0;
        for (int shift = -1; shift <= 1; shift++) {
            if (depth(pearl, best.spawn, best.direction.multiply(SPEED).add(move), best.wait + shift) > 0) robust++;
        }

        // Nur werfen, was auch mit einem Tick Verschiebung noch trifft - sonst lieber gar nicht,
        // statt eine Perle zu verschenken
        if (robust < 3) return null;

        float windYaw = (float) Math.toDegrees(Math.atan2(-best.direction.x, best.direction.z));
        float windPitch = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(best.direction.y, -1.0, 1.0)));
        return new Plan(best.wait, yaw + MathHelper.wrapDegrees(windYaw - yaw), windPitch, best.meet, best.meetTick, robust);
    }

    /** Ein moeglicher Wurf der Windkugel, noch ohne Blickwinkel. */
    private static final class Candidate {
        final int wait;
        final int meetTick;
        final Vec3d spawn;
        final Vec3d direction;
        final Vec3d meet;
        double score;

        Candidate(int wait, int meetTick, Vec3d spawn, Vec3d direction, Vec3d meet) {
            this.wait = wait;
            this.meetTick = meetTick;
            this.spawn = spawn;
            this.direction = direction;
            this.meet = meet;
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
    private static Candidate refine(List<Vec3d> pearl, Candidate start, Vec3d move) {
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
                    Candidate c = new Candidate(start.wait, start.meetTick, start.spawn, direction, start.meet);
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

    private static double distanceToSegment(Vec3d point, Vec3d a, Vec3d b) {
        Vec3d ab = b.subtract(a);
        double length = ab.lengthSquared();
        double t = length < 1e-9 ? 0 : MathHelper.clamp(point.subtract(a).dotProduct(ab) / length, 0.0, 1.0);
        return point.distanceTo(a.add(ab.multiply(t)));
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
        windQueued = false;
        plan = null;
    }

    @Override
    public String getInfoString() {
        return windIn >= 0 || windQueued ? "wirft" : null;
    }
}

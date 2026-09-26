package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.render.ShapeMode;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.Utils;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.mixin.ClientPlayerEntityAccessor;
import coconut.setting.IntSetting;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import coconut.util.player.SlotUtils;
import coconut.util.render.color.Color;
import coconut.util.world.BlockUtils;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.entity.vehicle.TntMinecartEntity;
import net.minecraft.item.BowItem;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/**
 * Schiene und TNT-Lore setzen - per Taste oder beim Bogenschuss.
 *
 * <p><b>Taste:</b> Schiene und Lore kommen auf den Block, den man ansieht (schaut man auf eine
 * Schiene, nur die Lore). Danach liegt der Bogen in der Hand - am liebsten einer mit Flame -, und
 * nach dem Schuss geht es zurueck auf den alten Slot.
 *
 * <p><b>Bogen:</b> Solange man spannt, wird der Pfeil vorausgerechnet und gezeigt, wo die Lore
 * hinkaeme. Laesst man los, kommen Schiene und Lore genau dorthin, wo der Pfeil durchfliegt -
 * noch bevor er dort ist. Die Idee stammt aus Hugons AutoCart; die Silk- und Vie-Module legten
 * nur auf das Fadenkreuz.
 *
 * <p>Warum Flame: eine TNT-Lore geht durch einen Pfeil nur hoch, wenn er brennt
 * ({@code TntMinecartEntity.damage} fragt {@code isOnFire()}). Im Wasser und im Regen
 * erlischt der Pfeil.
 *
 * <p>Gesetzt wird mit festen Trefferpunkten auf die gemerkte Stelle, nicht ueber das
 * Fadenkreuz - wer zwischen Schiene und Lore die Maus bewegt, trifft trotzdem. Beide Klicks
 * gehen im selben Tick raus; der Server arbeitet sie der Reihe nach ab, die Schiene liegt also,
 * wenn die Lore kommt. Waehrend des Spannens wird nicht umgeschaltet: ein Slotwechsel bricht
 * das Spannen beim Server ab. Darum kommt die Lore beim Bogen erst nach dem Loslassen.
 *
 * <p>Pfeilbahn wie im Spiel ({@code PersistentProjectileEntity.tick}): erst bewegen, dann
 * bremsen (Luft 0,99, Wasser 0,6), dann Schwerkraft 0,05. Start 0,1 unter Augenhoehe, Tempo
 * Spannkraft x 3, dazu die eigene Bewegung des letzten Ticks.
 */
public class AutoCart extends Module {
    private static final double GRAVITY = 0.05;
    private static final double DRAG_AIR = 0.99;
    private static final double DRAG_WATER = 0.6;
    private static final double ARROW_SPEED = 3.0;
    private static final int MAX_TICKS = 40;

    /** Hitbox einer Lore auf einer Schiene: 0,98 breit, 0,7 hoch, auf Schienenhoehe. */
    private static final double CART_HALF_WIDTH = 0.49;
    private static final double CART_BOTTOM = 0.0625;
    private static final double CART_HEIGHT = 0.7;

    /** Nach dem Setzen so lange auf den Schuss warten, dann trotzdem zurueckwechseln. */
    private static final int BOW_WINDOW = 80;

    /** Pause nach dem Setzen - gegen doppelte Loren. */
    private static final int COOLDOWN = 10;

    private static final int ROTATION_PRIORITY = 80;

    private static final Color PATH_COLOR = new Color(255, 150, 40, 200);
    private static final Color SPOT_SIDES = new Color(255, 60, 40, 50);
    private static final Color SPOT_LINES = new Color(255, 60, 40, 230);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> placeKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("place-key")
        .description("Taste: Schiene und TNT-Lore auf den Block, den du ansiehst - danach den Bogen in die Hand.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Keybind> doubleKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("double-key")
        .description("Taste: Double Cart - zweimal der normale Ablauf (Schiene + Lore, Schuss), Spannen und Schiessen macht das Modul. Braucht einen Flame-Bogen und zwei Loren (oder Refill).")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Integer> drawTicks = sgGeneral.add(new IntSetting.Builder()
        .name("draw-ticks")
        .description("Double Cart: so viele Ticks wird der Bogen gespannt, bevor er schiesst. Weniger = schneller, der Pfeil fliegt dafuer langsamer (wird eingerechnet).")
        .defaultValue(8)
        .range(3, 20)
        .sliderRange(3, 20)
        .build());

    private final Setting<Boolean> onBow = sgGeneral.add(new BoolSetting.Builder()
        .name("on-bow")
        .description("Beim Bogenschuss: Schiene und Lore genau dorthin, wo der Pfeil durchfliegt.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> onlyFlame = sgGeneral.add(new BoolSetting.Builder()
        .name("only-flame")
        .description("Beim Bogenschuss nur mit Flame-Bogen - sonst zuendet der Pfeil die Lore nicht, und sie liegt nur rum.")
        .defaultValue(true)
        .visible(onBow::get)
        .build());

    private final Setting<Boolean> preview = sgGeneral.add(new BoolSetting.Builder()
        .name("preview")
        .description("Beim Spannen die Pfeilbahn und die Stelle der Lore zeigen.")
        .defaultValue(true)
        .visible(onBow::get)
        .build());

    private final Setting<Double> minDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("min-distance")
        .description("So weit muss die Lore beim Bogenschuss mindestens weg sein. 0 = auch direkt vor dir - dann trifft die Explosion dich mit.")
        .defaultValue(0.0)
        .range(0.0, 4.5)
        .sliderRange(0.0, 4.5)
        .visible(onBow::get)
        .build());

    private final Setting<Boolean> switchToBow = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-to-bow")
        .description("Nach dem Setzen per Taste den Bogen in die Hand nehmen (Flame zuerst).")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> switchBack = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-back")
        .description("Nach dem Schuss (oder nach 4 Sekunden ohne Schuss) zurueck auf den alten Slot.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Zum Setzen zur Stelle schauen (fuer strenge Anti-Cheats). Kostet beim Bogenschuss einen Tick - der Pfeil kann dann schon vorbei sein.")
        .defaultValue(false)
        .build());

    // --- Nachfuellen

    private final SettingGroup sgRefill = settings.createGroup("Refill");

    private final Setting<Boolean> refill = sgRefill.add(new BoolSetting.Builder()
        .name("refill")
        .description("Verbrauchte TNT-Loren aus dem Inventar in die Hotbar nachlegen. Loren stapeln nicht - jede braucht ihren eigenen Slot.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> refillCarts = sgRefill.add(new IntSetting.Builder()
        .name("carts-in-hotbar")
        .description("So viele Loren sollen in der Hotbar liegen. Nachgelegt wird nur in leere Slots - am liebsten dorthin, wo vorher eine Lore lag.")
        .defaultValue(2)
        .range(1, 9)
        .sliderRange(1, 5)
        .visible(() -> refill.get() && this.cartSlot.get() == 0 && this.cartSlot2.get() == 0)
        .build());

    private final Setting<Integer> cartSlot = sgRefill.add(new IntSetting.Builder()
        .name("cart-slot")
        .description("Fester Hotbar-Slot (1-9) fuer die Lore. Liegt dort etwas anderes, wird es ins Inventar getauscht und die Lore kommt hin. 0 = automatisch (carts-in-hotbar).")
        .defaultValue(0)
        .range(0, 9)
        .sliderRange(0, 9)
        .visible(refill::get)
        .build());

    private final Setting<Integer> cartSlot2 = sgRefill.add(new IntSetting.Builder()
        .name("cart-slot-2")
        .description("Zweiter fester Slot (1-9) fuer eine Lore - fuer Double Cart. 0 = keiner.")
        .defaultValue(0)
        .range(0, 9)
        .sliderRange(0, 9)
        .visible(refill::get)
        .build());

    private final Setting<Boolean> refillRails = sgRefill.add(new BoolSetting.Builder()
        .name("refill-rails")
        .description("Sind keine Schienen mehr in der Hotbar, einen Stapel aus dem Inventar nachlegen.")
        .defaultValue(true)
        .visible(refill::get)
        .build());

    private final Setting<Integer> refillDelay = sgRefill.add(new IntSetting.Builder()
        .name("refill-delay")
        .description("Ticks zwischen zwei Nachlege-Klicks. 0 = jeden Tick.")
        .defaultValue(0)
        .range(0, 20)
        .sliderRange(0, 10)
        .visible(refill::get)
        .build());

    /** Hotbar-Slots, in denen zuletzt eine Lore bzw. Schiene lag - dorthin wird nachgelegt. */
    private final boolean[] cartSlots = new boolean[9];
    private final boolean[] railSlots = new boolean[9];

    private int refillWait;

    /** Wo Schiene und Lore hinkommen. */
    private record Spot(BlockPos pos, boolean needsRail, int arrowTick) {}

    /** Die vorausgerechnete Pfeilbahn und die Stelle, die sie trifft. */
    private record Plan(List<Vec3d> path, Spot spot) {}

    /** Slot vor dem Ablauf, -1 = nichts zurueckzustellen. */
    private int originalSlot = -1;

    /** Ticks, die noch auf den Schuss gewartet wird; -1 = kein Warten. */
    private int bowWait = -1;

    /** Der Bogen-Slot, den das Modul gewaehlt hat - schaltet man selbst um, wird nichts zurueckgestellt. */
    private int bowSlot = -1;

    /** Nach dem Schuss einen Tick warten, dann zurueck. */
    private boolean backNextTick;

    private int cooldown;
    private boolean warnedFlame;

    public AutoCart() {
        super(Categories.Combat, "auto-cart", "Setzt Schiene und TNT-Lore - per Taste oder genau in die Bahn deines Pfeils.", "cart", "tnt", "lore");
    }

    @Override
    public void onActivate() {
        reset();
        warnedFlame = false;
    }

    @Override
    public void onDeactivate() {
        if (run != null) stopDouble(null);
        if (switchBack.get()) restore();
        reset();
    }

    private void reset() {
        originalSlot = -1;
        bowWait = -1;
        bowSlot = -1;
        backNextTick = false;
        cooldown = 0;
    }

    // ------------------------------------------------------------------ Ausloeser

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press || mc.currentScreen != null) return;
        if (placeKey.get().matches(event.input)) placeOnCrosshair();
        else if (doubleKey.get().matches(event.input)) placeDouble();
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action != KeyAction.Press || mc.currentScreen != null) return;
        if (placeKey.get().matches(event.input)) placeOnCrosshair();
        else if (doubleKey.get().matches(event.input)) placeDouble();
    }

    /**
     * Der Schuss: das Loslassen-Paket geht raus, solange der Spieler noch spannt - die Spannzeit
     * stimmt also noch. Gesetzt wird am Ende desselben Ticks ({@link #onPostTick}), nicht
     * mittendrin: sonst ginge der Slotwechsel vor dem Schuss raus.
     */
    @EventHandler
    private void onSend(PacketEvent.Send event) {
        if (!(event.packet instanceof PlayerActionC2SPacket packet) || mc.player == null || mc.world == null) return;
        if (packet.getAction() != PlayerActionC2SPacket.Action.RELEASE_USE_ITEM || !drawingBow()) return;

        // Der eigene Schuss beim Double Cart - der ist schon verplant
        if (run != null) return;

        // Nach dem Setzen per Taste ist dies der Schuss auf die schon liegende Lore
        if (bowWait >= 0) {
            bowWait = -1;
            backNextTick = true;
            return;
        }

        if (!onBow.get() || cooldown > 0) return;
        if (onlyFlame.get() && !Utils.hasEnchantment(mc.player.getActiveItem(), Enchantments.FLAME)) {
            if (!warnedFlame) {
                warnedFlame = true;
                warning("Bogen ohne Flame - der Pfeil zuendet die Lore nicht (only-flame).");
            }
            return;
        }

        Plan plan = plan(mc.player.getItemUseTime());
        if (plan == null || plan.spot() == null) return;

        // Nicht hier setzen: das Paket ist noch nicht raus. mc.execute liefe auf dem Spiel-Thread
        // sofort - der Slotwechsel kaeme vor dem Schuss beim Server an, und der bricht dann das
        // Spannen ab: kein Pfeil. Also am Ende dieses Ticks, dann ist der Schuss unterwegs.
        pendingShot = plan.spot();
    }

    /** Die Stelle fuer die Lore nach dem Schuss - gesetzt am Ende des Ticks. */
    private Spot pendingShot;

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        Spot spot = pendingShot;
        pendingShot = null;
        if (spot == null || mc.player == null || mc.world == null) return;

        // Danach zurueck auf den Bogen - man will gleich weiterschiessen
        int before = mc.player.getInventory().getSelectedSlot();
        place(spot, () -> {
            if (switchBack.get()) InvUtils.swap(before, false);
        });
    }

    /** Taste: Schiene und Lore auf den Block im Fadenkreuz, danach der Bogen. */
    private void placeOnCrosshair() {
        if (mc.player == null || mc.world == null || cooldown > 0) return;

        Spot spot = crosshairSpot();
        if (spot == null) {
            if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK && isRail(hit.getBlockPos()) && hasCart(hit.getBlockPos())) {
                warning("Da steht schon eine Lore.");
            } else {
                warning("Dafuer auf einen Block schauen, auf dem eine Schiene liegen kann (in Reichweite).");
            }
            return;
        }

        placeThenBow(spot, 1);
    }

    // ------------------------------------------------------------------ Double Cart

    /** Wo der Double-Cart-Ablauf gerade steht. */
    private enum Stage { PLACE, DRAW, RELEASING, WAIT_BOOM }

    /** Ein laufender Double Cart: zweimal Schiene + Lore setzen und selbst schiessen. */
    private static final class DoubleRun {
        BlockPos spot;
        int round = 1;
        Stage stage = Stage.PLACE;
        int ticks;
        int bowSlot = -1;
        int original;
    }

    /** So lange wird nach dem Schuss auf die Explosion gewartet, dann geht es trotzdem weiter. */
    private static final int BOOM_TIMEOUT = 30;
    private static final int AIM_PRIORITY = 95;

    private DoubleRun run;

    /**
     * Double Cart: zweimal hintereinander der normale Ablauf - Schiene (falls noetig) und
     * Lore setzen, dann schiesst das Modul selbst: Flame-Bogen spannen, unsichtbar auf die
     * Lore zielen (die Drehung geht mit dem Bewegungspaket vor dem Loslassen raus), loslassen.
     * Nach der ersten Explosion wird die Stelle neu gesucht - meist ist die Schiene weg und
     * ein Krater da, dann kommt die zweite Lore einen Block tiefer.
     */
    private void placeDouble() {
        if (mc.player == null || mc.world == null || run != null) return;

        Spot spot = doubleSpot();
        if (spot == null) {
            warning("Dafuer auf einen Block, eine Schiene oder eine Lore schauen (in Reichweite).");
            return;
        }
        FindItemResult bow = findBow();
        if (!bow.found()) {
            warning("Kein Bogen in der Hotbar.");
            return;
        }
        if (!Utils.hasEnchantment(mc.player.getInventory().getStack(bow.slot()), Enchantments.FLAME)) {
            warning("Bogen ohne Flame - der Pfeil zuendet die Lore nicht.");
            return;
        }
        if (!mc.player.isCreative() && mc.player.getProjectileType(mc.player.getInventory().getStack(bow.slot())).isEmpty()) {
            warning("Keine Pfeile im Inventar.");
            return;
        }

        run = new DoubleRun();
        run.spot = spot.pos();
        run.bowSlot = bow.slot();
        run.original = mc.player.getInventory().getSelectedSlot();
        bowWait = -1;
        doubleTick();
    }

    /** Ein Schritt des Double Carts - am Anfang jedes Ticks. */
    private void doubleTick() {
        if (mc.currentScreen != null || !mc.player.isAlive()) {
            stopDouble("Double Cart abgebrochen.");
            return;
        }

        switch (run.stage) {
            case PLACE -> {
                Spot spot = run.round == 1 ? spotAt(run.spot, 0) : secondSpot();
                if (spot == null) {
                    stopDouble("Double Cart: fuer die " + run.round + ". Lore keine Stelle in Reichweite, die der Pfeil trifft (Krater zu tief oder zu weit weg).");
                    return;
                }
                run.spot = spot.pos();
                run.stage = Stage.DRAW;   // bis das Setzen durch ist (mit rotate kommt es erst mit der Drehung)
                run.ticks = -1;
                if (!place(spot, 1, this::startDraw)) stopDouble(null);
            }
            case DRAW -> {
                if (run.ticks < 0) return;   // Setzen laeuft noch
                if (!drawingBow()) {
                    stopDouble("Double Cart: der Bogen liess sich nicht spannen.");
                    return;
                }
                if (++run.ticks < drawTicks.get()) return;

                float pull = BowItem.getPullProgress(mc.player.getItemUseTime());
                float[] aim = aimAt(cartCenter(run.spot), pull);
                if (aim == null) {
                    stopDouble("Double Cart: kein Schusswinkel auf die Lore gefunden.");
                    return;
                }
                run.stage = Stage.RELEASING;
                Rotations.rotate(aim[0], aim[1], AIM_PRIORITY, this::release);
            }
            case RELEASING -> {
                // wartet auf das Bewegungspaket mit der Drehung
            }
            case WAIT_BOOM -> {
                run.ticks++;
                boolean gone = tntCartsNear(run.spot) == 0;
                // Explodiert (und kurz Zeit fuer die Blockupdates) - oder der Pfeil ging daneben
                if (gone && run.ticks >= 2 || run.ticks > BOOM_TIMEOUT) {
                    if (run.round >= 2) {
                        stopDouble(null);
                        return;
                    }
                    run.round = 2;
                    run.stage = Stage.PLACE;
                    run.ticks = 0;
                }
            }
        }
    }

    /** Nach dem Setzen: Bogen in die Hand und spannen - die Benutzen-Taste bleibt gedrueckt, sonst laesst Vanilla sofort los. */
    private void startDraw() {
        if (run == null) return;
        InvUtils.swap(run.bowSlot, false);
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        mc.options.useKey.setPressed(true);
        run.stage = Stage.DRAW;
        run.ticks = 0;
    }

    /** Loslassen - nach dem Bewegungspaket, das schon auf die Lore schaut. */
    private void release() {
        if (run == null) return;
        mc.interactionManager.stopUsingItem(mc.player);
        mc.options.useKey.setPressed(false);
        run.stage = Stage.WAIT_BOOM;
        run.ticks = 0;
    }

    private void stopDouble(String message) {
        if (run == null) return;
        if (mc.player != null && mc.player.isUsingItem() && mc.interactionManager != null) mc.interactionManager.stopUsingItem(mc.player);
        mc.options.useKey.setPressed(false);
        if (switchBack.get() && mc.player != null) InvUtils.swap(run.original, false);
        run = null;
        cooldown = COOLDOWN;
        if (message != null) warning(message);
    }

    /**
     * Stelle fuer die zweite Lore: die Schiene von vorhin, wenn sie noch liegt (auch mit einer
     * Lore darauf - dann stehen eben zwei da). Sonst hat die Explosion sie weggesprengt:
     * dieselbe Stelle oder ein, zwei Bloecke tiefer im Krater.
     */
    private Spot secondSpot() {
        if (isRail(run.spot) && inReach(run.spot) && cartsAt(run.spot) < 2) return new Spot(run.spot, false, 0);

        // Die naechste Stelle um die alte herum (2 Bloecke zur Seite, 4 tief), die in Reichweite
        // ist und die der Pfeil mit der eingestellten Spannkraft auch trifft
        float pull = BowItem.getPullProgress(drawTicks.get());
        Spot best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dy = 1; dy >= -4; dy--) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos pos = run.spot.add(dx, dy, dz);
                    double distance = pos.getSquaredDistance(run.spot);
                    if (distance >= bestDistance) continue;

                    Spot spot = spotAt(pos, 0);
                    if (spot == null || aimAt(cartCenter(pos), pull) == null) continue;
                    best = spot;
                    bestDistance = distance;
                }
            }
        }
        return best;
    }

    private Spot spotAt(BlockPos base, int down) {
        BlockPos pos = base.down(down);
        if (isRail(pos)) return inReach(pos) && cartsAt(pos) < 2 ? new Spot(pos, false, 0) : null;
        return canHostCart(pos) ? new Spot(pos, true, 0) : null;
    }

    private Vec3d cartCenter(BlockPos pos) {
        return new Vec3d(pos.getX() + 0.5, pos.getY() + CART_BOTTOM + CART_HEIGHT / 2, pos.getZ() + 0.5);
    }

    private int tntCartsNear(BlockPos pos) {
        return mc.world.getEntitiesByClass(TntMinecartEntity.class, new Box(pos).expand(1.0), entity -> true).size();
    }

    /**
     * Wohin schiessen, damit der Pfeil mit dieser Spannkraft durch die Mitte der Lore geht:
     * Gierwinkel direkt auf sie, Neigung per Suche gegen die nachgerechnete Pfeilbahn
     * (bewegen, bremsen 0,99, Schwerkraft 0,05 - wie im Spiel). {@code null}, wenn nichts
     * nah genug vorbeikommt.
     */
    private float[] aimAt(Vec3d target, float pull) {
        double dx = target.x - mc.player.getX();
        double dz = target.z - mc.player.getZ();
        float yaw = mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F - mc.player.getYaw());

        float bestPitch = 0;
        double best = Double.MAX_VALUE;
        for (float pitch = -60; pitch <= 80; pitch += 1.0F) {
            double miss = missDistance(yaw, pitch, pull, target);
            if (miss < best) {
                best = miss;
                bestPitch = pitch;
            }
        }
        for (float pitch = bestPitch - 1; pitch <= bestPitch + 1; pitch += 0.05F) {
            double miss = missDistance(yaw, pitch, pull, target);
            if (miss < best) {
                best = miss;
                bestPitch = pitch;
            }
        }
        // Die Lore ist 0,98 breit und 0,7 hoch, der Server rechnet noch 0,3 Rand dazu
        return best < 0.35 ? new float[] {yaw, bestPitch} : null;
    }

    /** Wie nah die Pfeilbahn an {@code target} vorbeigeht, bis sie auf einen Block trifft. */
    private double missDistance(float yaw, float pitch, float pull, Vec3d target) {
        double rad = Math.PI / 180.0;
        Vec3d look = new Vec3d(
            -MathHelper.sin((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad)),
            -MathHelper.sin((float) (pitch * rad)),
            MathHelper.cos((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad)));
        Vec3d movement = mc.player.getEntityPos().subtract(mc.player.lastX, mc.player.lastY, mc.player.lastZ);
        Vec3d v = look.normalize().multiply(pull * ARROW_SPEED).add(movement.x, mc.player.isOnGround() ? 0.0 : movement.y, movement.z);
        Vec3d pos = new Vec3d(mc.player.getX(), mc.player.getEyeY() - 0.1, mc.player.getZ());

        double best = Double.MAX_VALUE;
        for (int tick = 0; tick < MAX_TICKS; tick++) {
            Vec3d next = pos.add(v);
            BlockHitResult block = mc.world.raycast(new RaycastContext(pos, next,
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player));
            Vec3d end = block.getType() != HitResult.Type.MISS ? block.getPos() : next;

            Vec3d ab = end.subtract(pos);
            double length = ab.lengthSquared();
            double t = length < 1e-9 ? 0 : MathHelper.clamp(target.subtract(pos).dotProduct(ab) / length, 0.0, 1.0);
            best = Math.min(best, target.distanceTo(pos.add(ab.multiply(t))));

            if (block.getType() != HitResult.Type.MISS) break;
            pos = next;
            v = v.multiply(DRAG_AIR).add(0.0, -GRAVITY, 0.0);
        }
        return best;
    }

    /** Setzen, danach den Bogen in die Hand (oder zurueck auf den alten Slot). */
    private void placeThenBow(Spot spot, int carts) {
        int before = mc.player.getInventory().getSelectedSlot();
        place(spot, carts, () -> {
            if (originalSlot == -1) originalSlot = before;

            FindItemResult bow = findBow();
            if (switchToBow.get() && bow.found()) {
                InvUtils.swap(bow.slot(), false);
                bowSlot = bow.slot();
                bowWait = BOW_WINDOW;
            } else if (switchBack.get()) {
                restore();
            } else {
                originalSlot = -1;
            }
        });
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            reset();
            return;
        }
        if (cooldown > 0) cooldown--;
        refillTick();

        if (run != null) {
            doubleTick();
            return;
        }

        if (backNextTick) {
            backNextTick = false;
            finishBow();
            return;
        }

        if (bowWait < 0) return;

        // Selbst umgeschaltet: das gilt, nichts zurueckstellen
        if (mc.player.getInventory().getSelectedSlot() != bowSlot) {
            originalSlot = -1;
            bowWait = -1;
            return;
        }

        // Spannt man gerade, wartet die Uhr - der Schuss kommt ueber das Loslassen-Paket
        if (!drawingBow() && --bowWait <= 0) finishBow();
    }

    private void finishBow() {
        bowWait = -1;
        if (switchBack.get() && mc.player.getInventory().getSelectedSlot() == bowSlot) restore();
        originalSlot = -1;
        bowSlot = -1;
    }

    private void restore() {
        if (originalSlot != -1 && mc.player != null) InvUtils.swap(originalSlot, false);
        originalSlot = -1;
    }

    // ------------------------------------------------------------------ Nachfuellen

    /**
     * Pro Durchgang hoechstens ein Klick: eine Lore (oder ein Schienenstapel) aus dem Inventar in
     * einen leeren Hotbar-Slot tauschen.
     *
     * <p>Wie beim Inventory Shield: Sprint aus, ein SWAP-Klick auf das Spielerinventar, sofort
     * "Inventar zu" hinterher - alles vor dem Bewegungspaket des Ticks. Ohne das verwirft der
     * Anti-Cheat auf HugoSMP Inventarklicks im Laufen. Nicht beim Spannen (der Server koennte
     * das Spannen abbrechen), nicht direkt nach dem Setzen und nicht mit offenem Menue.
     */
    private void refillTick() {
        rememberSlots();

        if (!refill.get()) return;
        if (refillWait > 0) {
            refillWait--;
            return;
        }
        if (mc.currentScreen != null || mc.player.isUsingItem() || cooldown > 0 || pendingShot != null) return;
        if (!mc.player.currentScreenHandler.getCursorStack().isEmpty()) return;

        if (hasFixedCartSlots()) {
            // Feste Slots: dort muss eine Lore liegen - was sonst dort liegt, wird weggetauscht
            for (int slot : new int[] {cartSlot.get(), cartSlot2.get()}) {
                if (slot <= 0 || mc.player.getInventory().getStack(slot - 1).isOf(Items.TNT_MINECART)) continue;
                if (swapInto(stack -> stack.isOf(Items.TNT_MINECART), slot - 1)) return;
            }
        } else if (count(Items.TNT_MINECART) < refillCarts.get() && moveIntoHotbar(stack -> stack.isOf(Items.TNT_MINECART), cartSlots)) {
            return;
        }
        if (refillRails.get() && !findRail().found()) moveIntoHotbar(AutoCart::isRailItem, railSlots);
    }

    private boolean hasFixedCartSlots() {
        return cartSlot.get() > 0 || cartSlot2.get() > 0;
    }

    /** Ist dieser Hotbar-Slot als fester Loren-Slot eingestellt? */
    private boolean isFixedCartSlot(int index) {
        return cartSlot.get() == index + 1 || cartSlot2.get() == index + 1;
    }

    /** Merken, wo Loren und Schienen liegen - dorthin kommen sie auch wieder. */
    private void rememberSlots() {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isOf(Items.TNT_MINECART)) {
                cartSlots[i] = true;
                railSlots[i] = false;
            } else if (isRailItem(stack)) {
                railSlots[i] = true;
                cartSlots[i] = false;
            } else if (!stack.isEmpty()) {
                // Liegt dort jetzt etwas anderes, gehoert der Slot nicht mehr der Lore
                cartSlots[i] = false;
                railSlots[i] = false;
            }
        }
    }

    /** Das erste passende Item aus dem Inventar (9-35) in einen leeren Hotbar-Slot; true, wenn geklickt. */
    private boolean moveIntoHotbar(java.util.function.Predicate<ItemStack> item, boolean[] preferred) {
        int target = emptyHotbarSlot(preferred);
        return target != -1 && swapInto(item, target);
    }

    /**
     * Das erste passende Item aus dem Inventar (9-35) in genau diesen Hotbar-Slot tauschen;
     * was dort lag, landet an der Stelle im Inventar, von der das Item kam. true, wenn geklickt.
     */
    private boolean swapInto(java.util.function.Predicate<ItemStack> item, int target) {
        FindItemResult source = InvUtils.find(item, 9, 35);
        if (!source.found()) return false;

        if (mc.player.isSprinting()) {
            mc.player.setSprinting(false);
            ((ClientPlayerEntityAccessor) mc.player).coconut$sendSprintingPacket();
        }

        int syncId = mc.player.playerScreenHandler.syncId;
        mc.interactionManager.clickSlot(syncId, SlotUtils.indexToId(source.slot()), target, SlotActionType.SWAP, mc.player);
        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(syncId));

        refillWait = refillDelay.get();
        return true;
    }

    /** Ein leerer Hotbar-Slot - zuerst einer, in dem so ein Item lag. Nie einer, der anderen gehoert. */
    private int emptyHotbarSlot(boolean[] preferred) {
        int fallback = -1;
        for (int i = 0; i < 9; i++) {
            if (!mc.player.getInventory().getStack(i).isEmpty() || isFixedCartSlot(i)) continue;
            if (preferred[i]) return i;
            // Leere Slots, die einmal Lore/Schiene waren, sind fuer die andere Sorte reserviert
            if (fallback == -1 && !cartSlots[i] && !railSlots[i]) fallback = i;
        }
        return fallback;
    }

    private int count(Item item) {
        int n = 0;
        for (int i = 0; i < 9; i++) if (mc.player.getInventory().getStack(i).isOf(item)) n++;
        return n;
    }

    private static boolean isRailItem(ItemStack stack) {
        return stack.isOf(Items.RAIL) || stack.isOf(Items.DETECTOR_RAIL) || stack.isOf(Items.ACTIVATOR_RAIL) || stack.isOf(Items.POWERED_RAIL);
    }

    // ------------------------------------------------------------------ Setzen

    /**
     * Schiene (falls noetig) und Lore im selben Tick - mit festen Trefferpunkten. {@code after}
     * laeuft direkt danach; mit {@code rotate} kommt beides erst mit der Drehung.
     */
    private void place(Spot spot, Runnable after) {
        place(spot, 1, after);
    }

    /**
     * Wie {@link #place(Spot, Runnable)}, aber mit {@code carts} Loren auf dieselbe Schiene.
     * Loren stapeln nicht - jede kommt aus einem eigenen Hotbar-Slot. Der Server prueft beim
     * Setzen nur, ob dort eine Schiene liegt, nicht ob schon eine Lore darauf steht.
     */
    private boolean place(Spot spot, int carts, Runnable after) {
        List<Integer> cartSlots = new ArrayList<>();
        for (int i = 0; i < 9 && cartSlots.size() < carts; i++) {
            if (mc.player.getInventory().getStack(i).isOf(Items.TNT_MINECART)) cartSlots.add(i);
        }
        if (cartSlots.isEmpty()) {
            warning("Keine TNT-Lore in der Hotbar.");
            return false;
        }
        if (cartSlots.size() < carts) warning("Nur %d Lore%s in der Hotbar - fuer Double Cart zwei Slots mit Loren belegen.",
            cartSlots.size(), cartSlots.size() == 1 ? "" : "n");

        FindItemResult rail = spot.needsRail() ? findRail() : null;
        if (rail != null && !rail.found()) {
            warning("Keine Schiene in der Hotbar.");
            return false;
        }

        BlockPos pos = spot.pos();
        BlockHitResult railHit = new BlockHitResult(new Vec3d(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5), Direction.UP, pos.down(), false);
        BlockHitResult cartHit = new BlockHitResult(new Vec3d(pos.getX() + 0.5, pos.getY() + CART_BOTTOM, pos.getZ() + 0.5), Direction.UP, pos, false);

        Runnable action = () -> {
            if (rail != null) {
                InvUtils.swap(rail.slot(), false);
                BlockUtils.interact(railHit, Hand.MAIN_HAND, true);
            }
            for (int slot : cartSlots) {
                InvUtils.swap(slot, false);
                BlockUtils.interact(cartHit, Hand.MAIN_HAND, true);
            }
            after.run();
        };

        if (rotate.get()) {
            Vec3d at = railHit.getPos();
            Rotations.rotate(Rotations.getYaw(at), Rotations.getPitch(at), ROTATION_PRIORITY, action);
        } else {
            action.run();
        }

        cooldown = COOLDOWN;
        return true;
    }

    // ------------------------------------------------------------------ Stellen finden

    /** Die Stelle im Fadenkreuz: auf einer Schiene nur die Lore, sonst Schiene obendrauf. */
    private Spot crosshairSpot() {
        if (!(mc.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return null;

        BlockPos looked = hit.getBlockPos();
        if (mc.world.getBlockState(looked).isIn(BlockTags.RAILS)) {
            return inReach(looked) && !hasCart(looked) ? new Spot(looked, false, 0) : null;
        }

        // Oben drauf, oder - schaut man seitlich auf einen Block - davor
        BlockPos pos = hit.getSide() == Direction.UP ? looked.up() : looked.offset(hit.getSide());
        return canHostCart(pos) ? new Spot(pos, !isRail(pos), 0) : null;
    }

    /**
     * Die Stelle fuer Double Cart: wie im Fadenkreuz, aber eine Schiene mit schon einer Lore
     * darauf gilt auch - und schaut man die Lore selbst an, zaehlt die Schiene unter ihr.
     */
    private Spot doubleSpot() {
        if (mc.crosshairTarget instanceof EntityHitResult hit && hit.getEntity() instanceof AbstractMinecartEntity cart) {
            BlockPos pos = cart.getBlockPos();
            return isRail(pos) && inReach(pos) ? new Spot(pos, false, 0) : null;
        }
        if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK && isRail(hit.getBlockPos())) {
            return inReach(hit.getBlockPos()) ? new Spot(hit.getBlockPos(), false, 0) : null;
        }
        return crosshairSpot();
    }

    /** Wie viele Loren schon auf dieser Schiene stehen. */
    private int cartsAt(BlockPos pos) {
        return mc.world.getEntitiesByClass(AbstractMinecartEntity.class, new Box(pos), entity -> true).size();
    }

    /**
     * Den Pfeil Tick fuer Tick nachrechnen und die beste Stelle fuer die Lore in seiner Bahn
     * suchen - in Reichweite, mit Abstand zu einem selbst.
     *
     * <p>Die Spannzeit, mit der der Server rechnet, kann um einen Tick von der eigenen abweichen;
     * bei kurz gespanntem Bogen aendert das die Bahn deutlich. Darum wird jede Stelle auch gegen
     * die Bahnen mit einem Tick mehr und weniger geprueft und die genommen, die am meisten davon
     * aushaelt - bei Gleichstand die weiter entfernte.
     */
    private Plan plan(int useTicks) {
        float pull = BowItem.getPullProgress(useTicks);
        if (pull < 0.1F) return null;   // so schwach gespannt geht kein Pfeil raus

        List<Vec3d> path = arrowPath(pull);
        List<List<Vec3d>> variants = List.of(arrowPath(BowItem.getPullProgress(Math.max(0, useTicks - 1))),
            arrowPath(BowItem.getPullProgress(useTicks + 1)));

        Vec3d eyes = mc.player.getEyePos();
        double reach = mc.player.getBlockInteractionRange();
        Set<BlockPos> checked = new HashSet<>();
        Spot best = null;
        int bestScore = -1;

        for (int tick = 0; tick + 1 < path.size(); tick++) {
            Vec3d from = path.get(tick);
            Vec3d to = path.get(tick + 1);
            int steps = Math.max(1, (int) Math.ceil(from.distanceTo(to) / 0.25));

            for (int i = 0; i <= steps; i++) {
                BlockPos inside = BlockPos.ofFloored(from.lerp(to, (double) i / steps));
                for (BlockPos pos : new BlockPos[] {inside, inside.down()}) {
                    if (!checked.add(pos)) continue;

                    Vec3d center = Vec3d.ofCenter(pos);
                    if (center.distanceTo(eyes) > reach) continue;
                    if (center.distanceTo(mc.player.getEntityPos()) < minDistance.get()) continue;
                    if (!canHostCart(pos)) continue;

                    int hitTick = firstHit(path, pos);
                    if (hitTick < 0) continue;

                    int score = 1;
                    for (List<Vec3d> variant : variants) if (firstHit(variant, pos) >= 0) score++;
                    // Gleich sicher: die weiter entfernte - weniger Explosion fuer einen selbst,
                    // und die Lore steht laenger, bevor der Pfeil kommt
                    if (score > bestScore || score == bestScore
                        && center.squaredDistanceTo(eyes) > Vec3d.ofCenter(best.pos()).squaredDistanceTo(eyes)) {
                        best = new Spot(pos, !isRail(pos), hitTick);
                        bestScore = score;
                    }
                }
            }
        }

        return new Plan(path, best);
    }

    /** Die Bahn des Pfeils: bewegen, bremsen 0,99, Schwerkraft 0,05 - bis Block, Wasser oder weit hinter der Reichweite. */
    private List<Vec3d> arrowPath(float pull) {
        Vec3d pos = new Vec3d(mc.player.getX(), mc.player.getEyeY() - 0.1, mc.player.getZ());
        Vec3d v = arrowVelocity(pull);
        Vec3d eyes = mc.player.getEyePos();
        double reach = mc.player.getBlockInteractionRange();

        List<Vec3d> path = new ArrayList<>();
        path.add(pos);
        for (int tick = 0; tick < MAX_TICKS; tick++) {
            Vec3d next = pos.add(v);
            BlockHitResult block = mc.world.raycast(new RaycastContext(pos, next,
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player));
            boolean blocked = block.getType() != HitResult.Type.MISS;
            Vec3d end = blocked ? block.getPos() : next;
            path.add(end);

            // Hinter der Reichweite kommt keine Stelle mehr in Frage, im Wasser erlischt der Pfeil
            if (blocked || end.distanceTo(eyes) > reach + 2.0) break;
            if (mc.world.getFluidState(BlockPos.ofFloored(end)).isIn(FluidTags.WATER)) break;

            pos = next;
            v = v.multiply(DRAG_AIR).add(0.0, -GRAVITY, 0.0);
        }
        return path;
    }

    /**
     * In welchem Tick der Pfeil eine Lore an dieser Stelle trifft, -1 wenn nie. Der Server gibt
     * Pfeilen mit dem Alter wachsenden Spielraum ({@code ProjectileUtil.getEntityCollision}:
     * 0 in den ersten Ticks, dann je Tick 0,05 mehr bis 0,3) - genau so wird hier gerechnet.
     */
    private static int firstHit(List<Vec3d> path, BlockPos pos) {
        for (int tick = 0; tick + 1 < path.size(); tick++) {
            Box box = cartBox(pos, MathHelper.clamp((tick - 2) / 20.0, 0.0, 0.3));
            Vec3d from = path.get(tick);
            if (box.contains(from) || box.raycast(from, path.get(tick + 1)).isPresent()) return tick;
        }
        return -1;
    }

    /** Kann hier eine Lore stehen - auf einer vorhandenen Schiene oder auf einer, die man legen kann? */
    private boolean canHostCart(BlockPos pos) {
        if (!inReach(pos) || hasCart(pos)) return false;
        if (isRail(pos)) return true;

        BlockState state = mc.world.getBlockState(pos);
        return state.isReplaceable() && state.getFluidState().isEmpty() && Block.hasTopRim(mc.world, pos.down());
    }

    private boolean isRail(BlockPos pos) {
        return mc.world.getBlockState(pos).isIn(BlockTags.RAILS);
    }

    private boolean inReach(BlockPos pos) {
        return mc.player.getEyePos().distanceTo(Vec3d.ofCenter(pos)) <= mc.player.getBlockInteractionRange();
    }

    private boolean hasCart(BlockPos pos) {
        return !mc.world.getEntitiesByClass(AbstractMinecartEntity.class, new Box(pos), entity -> true).isEmpty();
    }

    /** Hitbox einer Lore auf einer Schiene an dieser Stelle, um {@code margin} vergroessert. */
    private static Box cartBox(BlockPos pos, double margin) {
        double x = pos.getX() + 0.5;
        double z = pos.getZ() + 0.5;
        double w = CART_HALF_WIDTH + margin;
        return new Box(x - w, pos.getY() + CART_BOTTOM - margin, z - w,
            x + w, pos.getY() + CART_BOTTOM + CART_HEIGHT + margin, z + w);
    }

    /** Wie der Server den Pfeil losschickt - Blickrichtung mal Tempo, dazu die eigene Bewegung. */
    private Vec3d arrowVelocity(float pull) {
        float yaw = mc.player.getYaw();
        float pitch = mc.player.getPitch();
        double rad = Math.PI / 180.0;
        Vec3d look = new Vec3d(
            -MathHelper.sin((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad)),
            -MathHelper.sin((float) (pitch * rad)),
            MathHelper.cos((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad)));

        Vec3d movement = mc.player.getEntityPos().subtract(mc.player.lastX, mc.player.lastY, mc.player.lastZ);
        return look.normalize().multiply(pull * ARROW_SPEED)
            .add(movement.x, mc.player.isOnGround() ? 0.0 : movement.y, movement.z);
    }

    // ------------------------------------------------------------------ Gegenstaende

    private boolean drawingBow() {
        return mc.player.isUsingItem() && mc.player.getActiveItem().isOf(Items.BOW);
    }

    /** Ein Bogen in der Hotbar - einer mit Flame zuerst. */
    private FindItemResult findBow() {
        FindItemResult flame = InvUtils.findInHotbar(stack -> stack.isOf(Items.BOW) && Utils.hasEnchantment(stack, Enchantments.FLAME));
        return flame.found() ? flame : InvUtils.findInHotbar(Items.BOW);
    }

    /** Eine Schiene - die normale zuerst, die anderen tun es auch. */
    private FindItemResult findRail() {
        for (Item item : new Item[] {Items.RAIL, Items.DETECTOR_RAIL, Items.ACTIVATOR_RAIL, Items.POWERED_RAIL}) {
            FindItemResult found = InvUtils.findInHotbar(item);
            if (found.found()) return found;
        }
        return InvUtils.findInHotbar(Items.RAIL);   // nicht gefunden
    }

    // ------------------------------------------------------------------ Vorschau

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!onBow.get() || !preview.get() || mc.player == null || mc.world == null || !drawingBow()) return;
        if (onlyFlame.get() && !Utils.hasEnchantment(mc.player.getActiveItem(), Enchantments.FLAME)) return;

        Plan plan = plan(mc.player.getItemUseTime());
        if (plan == null) return;

        List<Vec3d> path = plan.path();
        for (int i = 1; i < path.size(); i++) {
            Vec3d a = path.get(i - 1);
            Vec3d b = path.get(i);
            event.renderer.line(a.x, a.y, a.z, b.x, b.y, b.z, PATH_COLOR);
        }

        if (plan.spot() != null) {
            BlockPos p = plan.spot().pos();
            event.renderer.box(p.getX(), p.getY(), p.getZ(), p.getX() + 1, p.getY() + CART_BOTTOM + CART_HEIGHT, p.getZ() + 1,
                SPOT_SIDES, SPOT_LINES, ShapeMode.Both, 0);
        }
    }

    @Override
    public String getInfoString() {
        return bowWait >= 0 ? "Bogen" : null;
    }
}

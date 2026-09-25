package coconut.modules.render;

import coconut.event.EventHandler;
import coconut.event.events.render.Render3DEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.render.ShapeMode;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.render.color.Color;
import coconut.util.render.color.SettingColor;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Arm;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Zeigt, wohin Enderperlen fliegen.
 *
 * <p>Fuer einen selbst, solange man eine Perle in der Hand haelt: die Kurve, die ein Wurf
 * jetzt naehme. Fuer alle anderen erst, wenn ihre Perle wirklich fliegt - dann ihr Rest-Weg
 * bis zum Aufschlag, dort wo sie landen werden.
 *
 * <p>Gerechnet wird genau wie im Spiel. Die Perle startet 0,1 unter Augenhoehe mit Tempo 1,5
 * in Blickrichtung, dazu kommt die eigene Bewegung (die senkrechte nur, wenn man nicht am
 * Boden steht). Jeden Tick: erst Schwerkraft 0,03 abziehen, dann bremsen (Luft 0,99, Wasser
 * 0,8), dann pruefen, ob auf dem Weg etwas im Weg ist, und weiter. Nur die kleine Streuung
 * beim Wurf - hoechstens ein paar Hundertstel - bleibt unberechenbar.
 */
public class PearlPrediction extends Module {
    private static final double GRAVITY = 0.03;
    private static final double DRAG_AIR = 0.99;
    private static final double DRAG_WATER = 0.8;
    private static final float THROW_SPEED = 1.5F;

    /** Laenger fliegt keine Perle, die man sinnvoll wirft - danach wird nicht weitergerechnet. */
    private static final int MAX_TICKS = 300;

    /**
     * Ueber so viele Ticks laeuft die eigene Kurve von der Hand in die echte Bahn ueber. Die
     * Perle startet genau unter den Augen - in der Ich-Ansicht waere das ein senkrechter Strich
     * mitten durchs Fadenkreuz. Also beginnt die gezeichnete Linie an der Hand und laeuft erst
     * nach ein paar Bloecken in die wirkliche Bahn ein; gerechnet wird weiter mit der echten.
     */
    private static final int HAND_BLEND_TICKS = 6;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgColors = settings.createGroup("Farben", false);

    private final Setting<Boolean> own = sgGeneral.add(new BoolSetting.Builder()
        .name("own")
        .description("Die eigene Flugkurve zeigen, solange man eine Perle in der Hand haelt.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> others = sgGeneral.add(new BoolSetting.Builder()
        .name("others")
        .description("Geworfene Perlen aller Spieler zeigen - bis zu der Stelle, an der sie landen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> landing = sgGeneral.add(new BoolSetting.Builder()
        .name("landing")
        .description("Die Landestelle mit einem Kasten markieren.")
        .defaultValue(true)
        .build());

    private final Setting<SettingColor> ownColor = sgColors.add(new ColorSetting.Builder()
        .name("own-color")
        .description("Farbe der eigenen Kurve.")
        .defaultValue(new SettingColor(226, 228, 233, 220))
        .build());

    private final Setting<Boolean> highlightOwn = sgGeneral.add(new BoolSetting.Builder()
        .name("highlight-own")
        .description("Eigene geworfene Perlen auffaellig zeichnen: eigene Farbe, dicker, gestreift und mit pulsierender Landestelle - so von fremden sofort zu unterscheiden.")
        .defaultValue(true)
        .build());

    private final Setting<SettingColor> ownThrownColor = sgColors.add(new ColorSetting.Builder()
        .name("own-thrown-color")
        .description("Farbe fuer die eigenen geworfenen Perlen.")
        .defaultValue(new SettingColor(40, 255, 90, 255))
        .visible(highlightOwn::get)
        .build());

    private final Setting<SettingColor> othersColor = sgColors.add(new ColorSetting.Builder()
        .name("others-color")
        .description("Farbe fuer geworfene Perlen.")
        .defaultValue(new SettingColor(190, 90, 255, 230))
        .build());

    private final Setting<SettingColor> landingColor = sgColors.add(new ColorSetting.Builder()
        .name("landing-color")
        .description("Farbe der Landestelle.")
        .defaultValue(new SettingColor(190, 90, 255, 60))
        .visible(landing::get)
        .build());

    public PearlPrediction() {
        super(Categories.Render, "pearl-prediction", "Zeigt die Flugkurve von Enderperlen und wo sie landen.", "pearl", "perle");
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player == null || mc.world == null) return;

        if (own.get() && holdsPearl()) drawOwn(event);

        if (others.get()) {
            for (Entity entity : mc.world.getEntities()) {
                if (entity instanceof EnderPearlEntity pearl && !pearl.isRemoved()) drawFlying(event, pearl);
            }
        }
    }

    private boolean holdsPearl() {
        return mc.player.getMainHandStack().isOf(Items.ENDER_PEARL) || mc.player.getOffHandStack().isOf(Items.ENDER_PEARL);
    }

    /** Die Kurve, die ein Wurf jetzt naehme - aus der Blickrichtung dieses Bildes. */
    private void drawOwn(Render3DEvent event) {
        Path path = trace(ownStart(), ownVelocity(), mc.player);
        if (mc.options.getPerspective().isFirstPerson()) path = fromHand(path, event.tickDelta);
        draw(event, path, ownColor.get());
    }

    /** Die ersten Punkte zur Hand hin verschieben - siehe {@link #HAND_BLEND_TICKS}. */
    private Path fromHand(Path path, float delta) {
        double yaw = Math.toRadians(mc.player.getYaw(delta));
        boolean rightHand = mc.player.getMainArm() == Arm.RIGHT;
        if (!mc.player.getMainHandStack().isOf(Items.ENDER_PEARL)) rightHand = !rightHand;

        // Rechts von der Blickrichtung (-sin, cos) liegt (-cos, -sin)
        double side = rightHand ? 1.0 : -1.0;
        Vec3d hand = new Vec3d(-Math.cos(yaw) * 0.35 * side, -0.25, -Math.sin(yaw) * 0.35 * side)
            // Die Kamera gleitet zwischen zwei Ticks - die Hand soll mitgleiten
            .add(mc.player.getLerpedPos(delta).subtract(mc.player.getEntityPos()));

        List<Vec3d> points = new ArrayList<>(path.points().size());
        for (int i = 0; i < path.points().size(); i++) {
            double weight = Math.max(0.0, 1.0 - (double) i / HAND_BLEND_TICKS);
            // Weich auslaufen statt geknickt
            weight = weight * weight * (3.0 - 2.0 * weight);
            points.add(path.points().get(i).add(hand.multiply(weight)));
        }

        return new Path(points, path.hit());
    }

    /** Wo eine jetzt geworfene eigene Perle aufschlagen wuerde; {@code null}, wenn nirgends. */
    public Vec3d predictOwnLanding() {
        if (mc.player == null || mc.world == null) return null;

        return trace(ownStart(), ownVelocity(), mc.player).hit();
    }

    /**
     * Wo die Perle startet: an der echten Stelle des Spielers, nicht an der zwischen zwei
     * Ticks geglaetteten - der Server wirft von der echten.
     */
    private Vec3d ownStart() {
        return new Vec3d(mc.player.getX(), mc.player.getEyeY() - 0.1, mc.player.getZ());
    }

    private Vec3d ownVelocity() {
        float yaw = mc.player.getYaw();
        float pitch = mc.player.getPitch();
        double rad = Math.PI / 180.0;
        Vec3d look = new Vec3d(
            -MathHelper.sin((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad)),
            -MathHelper.sin((float) (pitch * rad)),
            MathHelper.cos((float) (yaw * rad)) * MathHelper.cos((float) (pitch * rad)));

        // Der Server gibt der Perle die Bewegung mit, die er vom Spieler zuletzt gesehen hat:
        // die Strecke des letzten Ticks. getVelocity() ist dagegen schon der Schwung fuer den
        // naechsten - nach einem Sprung mit Absprung-Schub und Schwerkraft verrechnet. Genau
        // das liess die Kurve beim Springen wild nach oben und unten springen.
        Vec3d movement = mc.player.getEntityPos().subtract(mc.player.lastX, mc.player.lastY, mc.player.lastZ);
        return look.normalize().multiply(THROW_SPEED)
            .add(movement.x, mc.player.isOnGround() ? 0.0 : movement.y, movement.z);
    }

    /** Eine Perle in der Luft: von ihrer jetzigen Stelle aus weiter. */
    private void drawFlying(Render3DEvent event, EnderPearlEntity pearl) {
        Vec3d start = pearl.getLerpedPos(event.tickDelta);
        Path path = trace(start, pearl.getVelocity(), pearl.getOwner());

        if (highlightOwn.get() && pearl.getOwner() == mc.player) drawHighlighted(event, path, ownThrownColor.get());
        else draw(event, path, othersColor.get());
    }

    /**
     * Die eigene Perle, auf den ersten Blick zu erkennen: dreifach nebeneinander gezogen (wirkt
     * dick), abwechselnd Farbe und Weiss gestreift, und die Streifen laufen in Flugrichtung mit.
     * Die Landestelle ist groesser und pulsiert. Fremde Perlen bleiben eine duenne, glatte Linie.
     */
    private void drawHighlighted(Render3DEvent event, Path path, SettingColor color) {
        long time = System.currentTimeMillis();
        // Streifen wandern zwei Segmente pro Sekunde weiter
        int phase = (int) (time / 500 % 2);
        Color stripe = new Color(255, 255, 255, color.a);
        double w = 0.025;

        List<Vec3d> points = path.points();
        for (int i = 1; i < points.size(); i++) {
            Vec3d a = points.get(i - 1);
            Vec3d b = points.get(i);
            Color c = (i + phase) % 2 == 0 ? color : stripe;

            event.renderer.line(a.x, a.y, a.z, b.x, b.y, b.z, c);
            event.renderer.line(a.x, a.y + w, a.z, b.x, b.y + w, b.z, c);
            event.renderer.line(a.x, a.y - w, a.z, b.x, b.y - w, b.z, c);
        }

        if (!landing.get() || path.hit() == null) return;

        double pulse = 0.5 + 0.5 * Math.sin(time / 150.0);
        double size = 0.35 + 0.1 * pulse;
        Vec3d at = path.hit();
        Color side = new Color(color.r, color.g, color.b, (int) (50 + 70 * pulse));
        event.renderer.box(at.x - size, at.y - size, at.z - size, at.x + size, at.y + size, at.z + size,
            side, color, ShapeMode.Both, 0);
    }

    /** Die Bahn als Punkte, dazu der Aufschlag - oder {@code null}, wenn sie ins Leere geht. */
    private record Path(List<Vec3d> points, Vec3d hit) {}

    /** Tick fuer Tick nachrechnen, bis etwas getroffen wird. */
    private Path trace(Vec3d start, Vec3d velocity, Entity ignore) {
        List<Vec3d> points = new ArrayList<>();
        Vec3d pos = start;
        Vec3d v = velocity;
        int bottom = mc.world.getBottomY();
        points.add(pos);

        for (int tick = 0; tick < MAX_TICKS; tick++) {
            boolean water = mc.world.getFluidState(BlockPos.ofFloored(pos)).isIn(FluidTags.WATER);

            v = v.add(0.0, -GRAVITY, 0.0).multiply(water ? DRAG_WATER : DRAG_AIR);
            Vec3d next = pos.add(v);

            Vec3d hit = collision(pos, next, ignore);
            if (hit != null) {
                points.add(hit);
                return new Path(points, hit);
            }

            points.add(next);
            pos = next;

            if (pos.y < bottom) break;
        }

        return new Path(points, null);
    }

    private void draw(Render3DEvent event, Path path, SettingColor color) {
        List<Vec3d> points = path.points();
        for (int i = 1; i < points.size(); i++) {
            Vec3d a = points.get(i - 1);
            Vec3d b = points.get(i);
            event.renderer.line(a.x, a.y, a.z, b.x, b.y, b.z, color);
        }

        if (landing.get() && path.hit() != null) marker(event, path.hit(), color);
    }

    /**
     * Trifft die Strecke einen Block oder einen Spieler? Die Perle ist ein Viertelblock gross,
     * darum wird bei Spielern ein Stueck um die Hitbox mitgezaehlt - so wie im Spiel.
     */
    private Vec3d collision(Vec3d from, Vec3d to, Entity ignore) {
        BlockHitResult block = mc.world.raycast(new RaycastContext(
            from, to, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player));

        Vec3d end = block.getType() == HitResult.Type.MISS ? to : block.getPos();
        Vec3d found = block.getType() == HitResult.Type.MISS ? null : block.getPos();

        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == ignore || player.isSpectator()) continue;

            Box box = player.getBoundingBox().expand(0.3);
            Optional<Vec3d> point = box.raycast(from, end);
            if (point.isPresent() && (found == null || from.squaredDistanceTo(point.get()) < from.squaredDistanceTo(found))) {
                found = point.get();
            }
        }

        return found;
    }

    private void marker(Render3DEvent event, Vec3d at, SettingColor line) {
        event.renderer.box(at.x - 0.25, at.y - 0.25, at.z - 0.25, at.x + 0.25, at.y + 0.25, at.z + 0.25,
            landingColor.get(), line, ShapeMode.Both, 0);
    }
}

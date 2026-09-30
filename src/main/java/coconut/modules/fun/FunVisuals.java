package coconut.modules.fun;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.mixin.PlayerInteractEntityC2SPacketAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.modules.fun.visuals.Draw;
import coconut.modules.fun.visuals.HandGlow;
import coconut.modules.fun.visuals.Scene;
import coconut.modules.fun.visuals.Sky;
import coconut.modules.fun.visuals.Tint;
import coconut.render.Pipelines;
import coconut.render.Renderer3D;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.render.color.Color;
import coconut.util.render.color.SettingColor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.block.enums.CameraSubmersionType;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Fun Visuals im Stil der Vorlagen: eine Farbe (Standard Weiss), Nachthimmel mit Sternen oder
 * Gitter, schwebende Draht-Wuerfel und Lichtpunkte, Hand-Glow mit weissem Rand, Glitzer- oder
 * Umriss-Chams an Spielern, Ziel-Ringe mit Geistern, China-Hut und Fluegel, dazu feine Ringe
 * beim Springen und Glitzer bei Treffern, Kills und Totem-Pops. Alles nur bei dir zu sehen.
 *
 * <p>Gezeichnet wird nach der Welt ({@link Scene}, {@link Sky}); der Hand-Glow kommt direkt nach
 * der Hand ({@link HandGlow}, aus dem GameRendererMixin). Die Umriss-Chams nutzen den Vanilla-
 * Leucht-Umriss (MinecraftClientMixin/EntityMixin fragen {@link #outlineColor}).
 */
public class FunVisuals extends Module {
    public enum SkyMode { Aus, Sterne, Gitter }

    public enum Chams { Aus, Glitzer, Umriss }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgSelf = settings.createGroup("Du");
    private final SettingGroup sgPlayers = settings.createGroup("Spieler");

    private final Setting<SettingColor> color = sgGeneral.add(new ColorSetting.Builder()
        .name("color")
        .description("Die Farbe fuer alles - Weiss wie auf den Vorlagen, oder z. B. Gold oder Cyan.")
        .defaultValue(new SettingColor(255, 255, 255))
        .build());

    private final Setting<Integer> worldDim = sgGeneral.add(new IntSetting.Builder()
        .name("world-dim")
        .description("Welt abdunkeln (Prozent), damit Glow und Sterne mehr wirken. 0 = aus.")
        .defaultValue(35)
        .range(0, 90)
        .sliderRange(0, 90)
        .build());

    private final Setting<SkyMode> sky = sgGeneral.add(new EnumSetting.Builder<SkyMode>()
        .name("sky")
        .description("Nachthimmel mit Sternen, oder zusaetzlich mit einem Gitter ueber dem Himmel. Vanilla-Wolken sind dann aus.")
        .defaultValue(SkyMode.Sterne)
        .build());

    private final Setting<Boolean> particles = sgGeneral.add(new BoolSetting.Builder()
        .name("particles")
        .description("Draht-Wuerfel und Lichtpunkte schweben in der Luft um dich.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> handGlow = sgSelf.add(new BoolSetting.Builder()
        .name("hand-glow")
        .description("Weisser Rand und weicher Schein um Hand und Item.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> glowLag = sgSelf.add(new BoolSetting.Builder()
        .name("glow-lag")
        .description("Der Schein schwingt beim Bewegen und Drehen leicht hinterher.")
        .defaultValue(true)
        .visible(handGlow::get)
        .build());

    private final Setting<Boolean> chinaHat = sgSelf.add(new BoolSetting.Builder()
        .name("china-hat")
        .description("Durchscheinender Kegelhut (dritte Person).")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> wings = sgSelf.add(new BoolSetting.Builder()
        .name("wings")
        .description("Weisse Fluegel (dritte Person).")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> jumpCircles = sgSelf.add(new BoolSetting.Builder()
        .name("jump-circles")
        .description("Feiner Leuchtring beim Abspringen und Landen - auch bei anderen.")
        .defaultValue(true)
        .build());

    private final Setting<Chams> chams = sgPlayers.add(new EnumSetting.Builder<Chams>()
        .name("chams")
        .description("Glitzer: Spieler silbrig mit funkelnden Sternen. Umriss: leuchtende Kontur in der Farbe. Du selbst in der dritten Person auch.")
        .defaultValue(Chams.Glitzer)
        .build());

    private final Setting<Boolean> target = sgPlayers.add(new BoolSetting.Builder()
        .name("target")
        .description("Wen du schlaegst: sich drehende Ringe und drei Geister mit Schweif, auch durch Waende.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> hitEffects = sgPlayers.add(new BoolSetting.Builder()
        .name("hit-effects")
        .description("Treffer spruehen Glitzer.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> killEffects = sgPlayers.add(new BoolSetting.Builder()
        .name("kill-effects")
        .description("Stirbt ein Spieler (oder wen du gerade geschlagen hast): er zerfaellt in Glitzer, der aufsteigt.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> totemEffects = sgPlayers.add(new BoolSetting.Builder()
        .name("totem-effects")
        .description("Totem-Pop: goldene Ringe und Glitzer - bei dir und bei anderen.")
        .defaultValue(true)
        .build());

    private record Ring(Vec3d pos, double start, double duration, double size) {}

    private record Kill(Vec3d feet, double yaw, double scale, double seed, double start) {}

    private record Totem(int entityId, Vec3d feet, double height, double start) {}

    private static final class Bit {
        Vec3d pos, prev, vel;
        double size;
        boolean star;
        int life, maxLife;
    }

    private static final double TARGET_TIME = 4.0;
    private static final double KILL_TIME = 2.6;
    private static final double TOTEM_TIME = 1.3;

    private final Random random = new Random();
    private final Sky skyPainter = new Sky();
    private final Scene scene = new Scene();
    private final HandGlow hand = new HandGlow();
    private final List<Ring> rings = new ArrayList<>();
    private final List<Bit> bits = new ArrayList<>();
    private final List<Kill> kills = new ArrayList<>();
    private final List<Totem> totems = new ArrayList<>();
    private final Set<Integer> dead = new HashSet<>();
    private final Map<Integer, Boolean> onGround = new HashMap<>();
    private final Map<Integer, Integer> lastHurt = new HashMap<>();
    private final long startNanos = System.nanoTime();

    private Renderer3D overlay;
    private Renderer3D skyRenderer;
    private Renderer3D solid;
    private Renderer3D glow;
    private Renderer3D xray;
    private boolean handWasShown;

    private int targetId = -1;
    private double targetTime = -100;

    public FunVisuals() {
        super(Categories.Fun, "fun-visuals", "Glow, Glitzer, Sternenhimmel, Ziel-Ringe, Hut und Fluegel - im Stil der Vorlagen.",
            "visuals", "sky", "chams", "glitter", "hand glow", "china hat", "wings", "target", "jump circles");
    }

    @Override
    public void onDeactivate() {
        rings.clear();
        bits.clear();
        kills.clear();
        totems.clear();
        dead.clear();
        onGround.clear();
        lastHurt.clear();
        hand.reset();
    }

    private double now() {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    private int rgb() {
        SettingColor c = color.get();
        return (c.r << 16) | (c.g << 8) | c.b;
    }

    // ------------------------------------------------------------------ Schnittstellen fuer Mixins

    /** Nebel und Hintergrund in der Horizontfarbe des Nachthimmels (nicht unter Wasser). */
    public float[] fogColor(Camera camera) {
        if (sky.get() == SkyMode.Aus || camera.getSubmersionType() != CameraSubmersionType.NONE) return null;
        return Tint.floats(Sky.horizon(rgb()));
    }

    public boolean hidesClouds() {
        return sky.get() != SkyMode.Aus;
    }

    /**
     * Farbe des Vanilla-Umrisses fuer diese Entity, oder -1, wenn Fun Visuals sie nicht umrandet.
     * Glitzer bekommt einen hellgrauen Schein, Umriss die gewaehlte Farbe.
     */
    public int outlineColor(Entity e) {
        if (!(e instanceof PlayerEntity) || e.isInvisible() || chams.get() == Chams.Aus) return -1;
        if (e == mc.player && mc.options.getPerspective().isFirstPerson()) return -1;
        return chams.get() == Chams.Umriss ? rgb() : 0xC8C8D2;
    }

    /** Aus dem GameRendererMixin, direkt nach der Hand. */
    public void afterHand() {
        boolean show = handGlow.get() && mc.options.getPerspective().isFirstPerson() && mc.player != null && !mc.options.hudHidden;
        if (!show) {
            if (handWasShown) hand.reset();
            handWasShown = false;
            return;
        }
        handWasShown = true;
        hand.render(rgb(), glowLag.get(), now());
    }

    // ------------------------------------------------------------------ Ereignisse

    @EventHandler
    private void onSend(PacketEvent.Send event) {
        if (!(event.packet instanceof PlayerInteractEntityC2SPacket packet)) return;
        PlayerInteractEntityC2SPacketAccessor acc = (PlayerInteractEntityC2SPacketAccessor) packet;
        if (acc.coconut$getType().getType() != PlayerInteractEntityC2SPacket.InteractType.ATTACK) return;
        targetId = acc.coconut$getEntityId();
        targetTime = now();
    }

    /** Totem-Pop (Status 35); das Paket laeuft auf dem Netzwerk-Thread. */
    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (!(event.packet instanceof EntityStatusS2CPacket packet) || packet.getStatus() != 35) return;
        mc.execute(() -> {
            if (mc.world == null || !totemEffects.get()) return;
            Entity e = packet.getEntity(mc.world);
            if (e == null) return;
            totems.add(new Totem(e.getId(), e.getEntityPos(), e.getHeight(), now()));
            burst(e.getEntityPos().add(0, e.getHeight() * 0.6, 0), 22);
        });
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;
        double t = now();

        for (Entity e : mc.world.getEntities()) {
            if (e.squaredDistanceTo(mc.player) > 48 * 48) continue;

            if (e instanceof PlayerEntity p && jumpCircles.get()) {
                boolean ground = p.isOnGround();
                Boolean was = onGround.put(p.getId(), ground);
                if (was != null && was != ground) rings.add(new Ring(p.getEntityPos().add(0, 0.02, 0), t, ground ? 0.9 : 0.7, ground ? 1.7 : 1.2));
            }

            if (!(e instanceof LivingEntity living) || e == mc.player) continue;
            if (hitEffects.get()) {
                int hurt = living.hurtTime;
                if (hurt > lastHurt.getOrDefault(e.getId(), 0)) burst(e.getEntityPos().add(0, e.getHeight() * 0.6, 0), 14);
                lastHurt.put(e.getId(), hurt);
            }
            if (killEffects.get() && (living.isDead() || living.getHealth() <= 0) && dead.add(e.getId())
                && (e instanceof PlayerEntity || e.getId() == targetId && t - targetTime < 5)) {
                kills.add(new Kill(e.getEntityPos(), living.bodyYaw, e.getHeight() / 1.8, random.nextDouble() * 100, t));
            }
        }

        for (Iterator<Bit> it = bits.iterator(); it.hasNext(); ) {
            Bit b = it.next();
            b.prev = b.pos;
            b.vel = b.vel.multiply(0.88).add(0, -0.004, 0);
            b.pos = b.pos.add(b.vel);
            if (--b.life <= 0) it.remove();
        }
        rings.removeIf(r -> t - r.start() > r.duration());
        kills.removeIf(k -> t - k.start() > KILL_TIME);
        totems.removeIf(k -> t - k.start() > TOTEM_TIME);
        dead.removeIf(id -> mc.world.getEntityById(id) == null);
        if (onGround.size() > 512) onGround.clear();
        if (lastHurt.size() > 512) lastHurt.clear();
    }

    private void burst(Vec3d center, int count) {
        for (int i = 0; i < count; i++) {
            Bit b = new Bit();
            double yaw = random.nextDouble() * Math.PI * 2;
            Vec3d dir = new Vec3d(Math.cos(yaw), -0.4 + random.nextDouble() * 1.2, Math.sin(yaw)).normalize();
            b.vel = dir.multiply(0.08 + random.nextDouble() * 0.14);
            b.pos = center.add(dir.multiply(0.2));
            b.prev = b.pos;
            b.size = 0.08 + random.nextDouble() * 0.1;
            b.star = random.nextDouble() < 0.6;
            b.maxLife = b.life = 12 + random.nextInt(14);
            bits.add(b);
        }
        if (bits.size() > 600) bits.subList(0, bits.size() - 600).clear();
    }

    // ------------------------------------------------------------------ Zeichnen

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.world == null || mc.player == null) return;
        if (overlay == null) {
            overlay = new Renderer3D(Pipelines.WORLD_COLORED_LINES, Pipelines.WORLD_COLORED);
            skyRenderer = new Renderer3D(Pipelines.WORLD_COLORED_LINES_DEPTH, Pipelines.WORLD_COLORED_DEPTH);
            solid = new Renderer3D(Pipelines.WORLD_COLORED_LINES_DEPTH, Pipelines.WORLD_COLORED_DEPTH);
            glow = new Renderer3D(Pipelines.WORLD_GLOW_LINES, Pipelines.WORLD_GLOW);
            xray = new Renderer3D(Pipelines.WORLD_GLOW_XRAY_LINES, Pipelines.WORLD_GLOW_XRAY);
        }
        Camera camera = mc.gameRenderer.getCamera();
        double t = now();
        float td = event.tickDelta;
        int col = rgb();
        scene.glow = glow;
        scene.xray = xray;
        scene.solid = solid;
        scene.color = col;
        scene.eye = camera.getCameraPos();
        scene.t = t;
        scene.td = td;

        overlay.begin();
        skyRenderer.begin();
        solid.begin();
        glow.begin();
        xray.begin();

        if (worldDim.get() > 0) dim(camera, worldDim.get() / 100.0, col);
        if (sky.get() != SkyMode.Aus) {
            double radius = Math.max(160, mc.gameRenderer.getFarPlaneDistance() * 0.55);
            skyPainter.render(skyRenderer, glow, col, sky.get() == SkyMode.Gitter, scene.eye, radius, t);
        }
        if (particles.get()) scene.ambient(mc.player.getLerpedPos(td).add(0, 1, 0));

        if (chams.get() == Chams.Glitzer) {
            for (PlayerEntity p : mc.world.getPlayers()) {
                if (p.isInvisible() || p.squaredDistanceTo(mc.player) > 64 * 64) continue;
                if (p == mc.player && mc.options.getPerspective().isFirstPerson()) continue;
                scene.glitter(p);
            }
        }
        if (target.get() && t - targetTime < TARGET_TIME) {
            Entity e = mc.world.getEntityById(targetId);
            if (e instanceof LivingEntity living && living.isAlive()) scene.target(e, Math.min(1, (TARGET_TIME - (t - targetTime)) / 0.6));
        }

        for (Ring r : rings) {
            double p = (t - r.start()) / r.duration();
            if (p >= 0 && p <= 1) scene.jumpRing(r.pos(), 0.15 + r.size() * (1 - Math.pow(1 - p, 3)), p);
        }
        for (Bit b : bits) scene.sparkleBit(b.prev.lerp(b.pos, td), b.size, b.life / (double) b.maxLife, b.star);
        for (Kill k : kills) scene.kill(k.feet(), k.yaw(), k.scale(), k.seed(), Math.min(1, (t - k.start()) / KILL_TIME));
        for (Totem k : totems) {
            Entity e = mc.world.getEntityById(k.entityId());
            scene.totem(e != null ? e.getLerpedPos(td) : k.feet(), k.height(), Math.min(1, (t - k.start()) / TOTEM_TIME));
        }

        if (!mc.options.getPerspective().isFirstPerson() && !mc.player.isInvisible()) {
            PlayerEntity p = mc.player;
            Vec3d base = p.getLerpedPos(td);
            double yaw = Math.toRadians(MathHelper.lerpAngleDegrees(td, p.lastBodyYaw, p.bodyYaw));
            Vec3d fwd = new Vec3d(-Math.sin(yaw), 0, Math.cos(yaw));
            Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
            if (chinaHat.get()) scene.chinaHat(new Vec3d(base.x, base.y + p.getHeight(), base.z));
            if (wings.get()) scene.wings(new Vec3d(base.x, base.y + p.getHeight() * 0.74, base.z).subtract(fwd.multiply(0.18)), right, fwd);
        }

        overlay.render(event.matrices);
        skyRenderer.render(event.matrices);
        solid.render(event.matrices);
        glow.render(event.matrices);
        xray.render(event.matrices);
    }

    /** Welt abdunkeln: ein Schleier knapp vor der Kamera, zum Rand hin etwas dunkler. */
    private void dim(Camera camera, double strength, int col) {
        double yaw = Math.toRadians(camera.getYaw()), pitch = Math.toRadians(camera.getPitch());
        Vec3d f = new Vec3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        Vec3d r = f.crossProduct(new Vec3d(0, 1, 0)).normalize();
        Vec3d u = r.crossProduct(f).normalize();
        double d = 0.2;
        double aspect = mc.getWindow().getFramebufferWidth() / (double) Math.max(1, mc.getWindow().getFramebufferHeight());
        double halfH = d * Math.tan(Math.toRadians(Math.min(170, mc.options.getFov().getValue() * 1.25)) / 2) * 1.3, halfW = halfH * aspect;
        Vec3d c = scene.eye.add(f.multiply(d));
        int tint = Tint.mix(0x000003, col, 0.04);
        int n = 8;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double x0 = -1 + 2.0 * i / n, x1 = -1 + 2.0 * (i + 1) / n, y0 = -1 + 2.0 * j / n, y1 = -1 + 2.0 * (j + 1) / n;
                Draw.quad(overlay, at(c, r, u, halfW, halfH, x0, y0), at(c, r, u, halfW, halfH, x0, y1), at(c, r, u, halfW, halfH, x1, y1),
                    at(c, r, u, halfW, halfH, x1, y0), veil(tint, strength, x0, y0), veil(tint, strength, x0, y1), veil(tint, strength, x1, y1), veil(tint, strength, x1, y0));
            }
        }
    }

    private static Vec3d at(Vec3d c, Vec3d r, Vec3d u, double hw, double hh, double x, double y) {
        return c.add(r.multiply(x * hw)).add(u.multiply(y * hh));
    }

    private static Color veil(int tint, double strength, double x, double y) {
        double edge = Math.min(1, (x * x + y * y) / 1.6);
        return Tint.of(tint, (int) (255 * Math.min(0.95, strength * (0.85 + 0.3 * edge))));
    }
}

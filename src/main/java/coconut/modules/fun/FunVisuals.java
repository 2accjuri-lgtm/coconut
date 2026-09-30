package coconut.modules.fun;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.mixin.PlayerInteractEntityC2SPacketAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.modules.fun.visuals.Design;
import coconut.modules.fun.visuals.Fx;
import coconut.modules.fun.visuals.Palette;
import coconut.modules.fun.visuals.Sky;
import coconut.render.Pipelines;
import coconut.render.Renderer3D;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.render.color.SettingColor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.block.BlockState;
import net.minecraft.block.enums.CameraSubmersionType;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;

/**
 * Uebertriebene Optik, nur bei dir zu sehen. Fuenf Designs (Cyber, Inferno, Void, Aurora,
 * Synthwave) zeichnen alles auf ihre Art - Himmel, extreme Aura, Spur, Sprung-Ringe, Treffer,
 * Effekte an Gegnern, Ziel-Markierung mit Target-Block, Block-Highlight, Fluegel und Cape. Die
 * Farben sind frei waehlbar; die Welt kann dazu abgedunkelt werden, damit alles leuchtet.
 *
 * <p>Gezeichnet wird nach der Welt: erst der Schleier, dann der Himmel (Kuppel hinter allen
 * Bloecken, Nebel in Horizontfarbe ueber {@code FogRendererMixin}), dann feste Flaechen und
 * additives Licht. Einzelheiten in {@link Fx} und {@link Sky}.
 */
public class FunVisuals extends Module {
    public enum Cosmetic { Aus, Fluegel, Heiligenschein, Hut, Krone }

    private final SettingGroup sgDesign = settings.getDefaultGroup();
    private final SettingGroup sgSelf = settings.createGroup("Du");
    private final SettingGroup sgOthers = settings.createGroup("Gegner & Welt");

    private final Setting<Design> design = sgDesign.add(new EnumSetting.Builder<Design>()
        .name("design")
        .description("Cyber (Hologramme), Inferno (Feuer), Void (schwarze Materie), Aurora (Licht), Synthwave (Retro) - jedes sieht komplett anders aus.")
        .defaultValue(Design.Cyber)
        .build());

    private final Setting<Boolean> customColors = sgDesign.add(new BoolSetting.Builder()
        .name("custom-colors")
        .description("Eigene Farben statt der Farben des Designs.")
        .defaultValue(false)
        .build());

    private final Setting<SettingColor> color = sgDesign.add(new ColorSetting.Builder()
        .name("color")
        .description("Hauptfarbe.")
        .defaultValue(new SettingColor(0, 240, 255))
        .visible(customColors::get)
        .build());

    private final Setting<SettingColor> color2 = sgDesign.add(new ColorSetting.Builder()
        .name("color-2")
        .description("Zweite Farbe - Effekte laufen zwischen beiden hin und her.")
        .defaultValue(new SettingColor(255, 43, 214))
        .visible(customColors::get)
        .build());

    private final Setting<Integer> worldDim = sgDesign.add(new IntSetting.Builder()
        .name("world-dim")
        .description("Welt abdunkeln (Prozent) - dann leuchtet alles noch mehr. 0 = aus.")
        .defaultValue(55)
        .range(0, 90)
        .sliderRange(0, 90)
        .build());

    private final Setting<Boolean> sky = sgDesign.add(new BoolSetting.Builder()
        .name("sky")
        .description("Eigener Himmel mit Nebel, Sternen, Lichtstrahlen und Himmelsobjekt; Vanilla-Wolken aus.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> aura = sgSelf.add(new BoolSetting.Builder()
        .name("aura")
        .description("Extreme Aura um dich (Hologramme, Feuertornado, Wirbel, Lichthelix oder Equalizer).")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> trail = sgSelf.add(new BoolSetting.Builder()
        .name("trail")
        .description("Spur hinter dir.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> jumpCircles = sgSelf.add(new BoolSetting.Builder()
        .name("jump-circles")
        .description("Ringe beim Abspringen und Landen - auch bei anderen Spielern.")
        .defaultValue(true)
        .build());

    private final Setting<Cosmetic> cosmetic = sgSelf.add(new EnumSetting.Builder<Cosmetic>()
        .name("cosmetic")
        .description("Was du in der dritten Person traegst.")
        .defaultValue(Cosmetic.Fluegel)
        .build());

    private final Setting<Boolean> cape = sgSelf.add(new BoolSetting.Builder()
        .name("cape")
        .description("Ein Cape, das beim Laufen weht.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> handGlow = sgSelf.add(new BoolSetting.Builder()
        .name("hand-glow")
        .description("Leuchtender Umriss um Hand und Item in der ersten Person.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> glowTrail = sgSelf.add(new BoolSetting.Builder()
        .name("glow-trail")
        .description("Der Hand-Glow zieht beim Drehen und Bewegen nach wie eine Leuchtspur.")
        .defaultValue(true)
        .visible(handGlow::get)
        .build());

    private final Setting<Boolean> enemyEffects = sgOthers.add(new BoolSetting.Builder()
        .name("enemy-effects")
        .description("Effekte an anderen Spielern in der Naehe.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> hitEffects = sgOthers.add(new BoolSetting.Builder()
        .name("hit-effects")
        .description("Treffer explodieren (Wuerfel, Glut, Splitter, Federn oder Pixel) mit Druckwelle.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> target = sgOthers.add(new BoolSetting.Builder()
        .name("target")
        .description("Wen du schlaegst, bekommt eine Markierung und einen leuchtenden Target-Block - auch durch Waende.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> killEffects = sgOthers.add(new BoolSetting.Builder()
        .name("kill-effects")
        .description("Stirbt ein Spieler (oder wen du gerade geschlagen hast): Abgang je Design und ein Grabkreuz steigt aus dem Boden.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> totemEffects = sgOthers.add(new BoolSetting.Builder()
        .name("totem-effects")
        .description("Totem-Pop: drei Ringe wie ein Gyroskop, goldener Blitz und Teilchen - bei dir und bei anderen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> blockHighlight = sgOthers.add(new BoolSetting.Builder()
        .name("block-highlight")
        .description("Der Block, auf den du schaust, leuchtet.")
        .defaultValue(true)
        .build());

    private record Kill(Vec3d feet, double yaw, double scale, double seed, double start) {}

    private record Totem(int entityId, Vec3d feet, double height, double start) {}

    private record Ring(Vec3d pos, double start, double duration, double size, double shift, boolean shock) {}

    private static final class Bit {
        Fx.Kind kind;
        Vec3d pos, prev, vel;
        double size, rotX, rotY, spinX, spinY, color, gravity, drag;
        int life, maxLife;
    }

    private static final double TRAIL_LIFE = 1.3;
    private static final double TARGET_TIME = 4.0;
    private static final double KILL_TIME = 2.8;
    private static final double TOTEM_TIME = 1.4;

    private final Random random = new Random();
    private final Sky skyPainter = new Sky();
    private final Fx fx = new Fx();
    private final coconut.modules.fun.visuals.HandGlow hand = new coconut.modules.fun.visuals.HandGlow();
    private boolean handWasShown;
    private final List<Ring> rings = new ArrayList<>();
    private final List<Bit> bits = new ArrayList<>();
    private final List<Kill> kills = new ArrayList<>();
    private final List<Totem> totems = new ArrayList<>();
    private final Set<Integer> dead = new HashSet<>();
    private final ArrayDeque<Fx.Sample> samples = new ArrayDeque<>();
    private final Map<Integer, Boolean> onGround = new HashMap<>();
    private final Map<Integer, Double> airPeak = new HashMap<>();
    private final Map<Integer, Integer> lastHurt = new HashMap<>();
    private final long startNanos = System.nanoTime();

    private Renderer3D overlay;
    private Renderer3D skyRenderer;
    private Renderer3D solid;
    private Renderer3D glow;
    private Renderer3D xray;

    private int targetId = -1;
    private double targetTime = -100;

    public FunVisuals() {
        super(Categories.Fun, "fun-visuals", "Uebertriebene Optik: 5 Designs mit eigenem Himmel, extremer Aura, Spuren, Treffern, Cape und Fluegeln.",
            "visuals", "sky", "trail", "jump circles", "cosmetics", "wings", "cape", "aura", "target");
    }

    @Override
    public void onDeactivate() {
        rings.clear();
        bits.clear();
        kills.clear();
        totems.clear();
        dead.clear();
        samples.clear();
        onGround.clear();
        airPeak.clear();
        lastHurt.clear();
    }

    private double now() {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    private Palette palette() {
        Design d = design.get();
        if (!customColors.get()) return new Palette(d.primary, d.secondary, d);
        SettingColor a = color.get(), b = color2.get();
        return new Palette((a.r << 16) | (a.g << 8) | a.b, (b.r << 16) | (b.g << 8) | b.b, d);
    }

    /** Fuer den Nebel: die Horizontfarbe, wenn der eigene Himmel an ist und die Kamera nicht im Wasser steckt. */
    public float[] fogColor(Camera camera) {
        if (!sky.get() || camera.getSubmersionType() != CameraSubmersionType.NONE) return null;
        return Sky.fog(palette());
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
        Palette p = palette();
        hand.render(p.primary, p.secondary, glowTrail.get(), now());
    }

    public boolean hidesClouds() {
        return sky.get();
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

    /** Totem-Pop (Status 35) kommt als Entity-Status; das Paket laeuft auf dem Netzwerk-Thread. */
    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (!(event.packet instanceof EntityStatusS2CPacket packet) || packet.getStatus() != 35) return;
        mc.execute(() -> {
            if (mc.world == null || !totemEffects.get()) return;
            Entity e = packet.getEntity(mc.world);
            if (e == null) return;
            totems.add(new Totem(e.getId(), e.getEntityPos(), e.getHeight(), now()));
            burst(e.getEntityPos().add(0, e.getHeight() * 0.6, 0), 10, 16, false);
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
                if (was != null) {
                    if (was && !ground) {
                        rings.add(new Ring(p.getEntityPos().add(0, 0.02, 0), t, 0.9, 1.9, random.nextDouble(), false));
                        airPeak.put(p.getId(), p.getY());
                    } else if (!was && ground) {
                        double fall = Math.max(0, airPeak.getOrDefault(p.getId(), p.getY()) - p.getY());
                        double size = 2.2 + Math.min(3.5, fall * 0.5);
                        rings.add(new Ring(p.getEntityPos().add(0, 0.02, 0), t, 1.1, size, random.nextDouble(), false));
                        rings.add(new Ring(p.getEntityPos().add(0, 0.03, 0), t + 0.15, 1.1, size * 0.6, random.nextDouble(), false));
                        if (fall > 2.5) burst(p.getEntityPos().add(0, 0.2, 0), 6, 8, true);
                    } else if (!ground) {
                        airPeak.merge(p.getId(), p.getY(), Math::max);
                    }
                }
            }

            if (e instanceof LivingEntity living && e != mc.player && hitEffects.get()) {
                int hurt = living.hurtTime;
                int before = lastHurt.getOrDefault(e.getId(), 0);
                if (hurt > before) {
                    boolean mine = e.getId() == targetId && t - targetTime < 1.0;
                    Vec3d center = e.getEntityPos().add(0, e.getHeight() * 0.6, 0);
                    burst(center, mine ? 14 : 8, mine ? 22 : 12, false);
                    rings.add(new Ring(center, t, 0.45, mine ? 1.9 : 1.3, random.nextDouble(), true));
                }
                lastHurt.put(e.getId(), hurt);
            }

            // Tod: Spieler immer, sonst nur wen du gerade geschlagen hast
            if (e instanceof LivingEntity living && e != mc.player && killEffects.get() && (living.isDead() || living.getHealth() <= 0)
                && dead.add(e.getId()) && (e instanceof PlayerEntity || e.getId() == targetId && t - targetTime < 5)) {
                kills.add(new Kill(e.getEntityPos(), living.bodyYaw, e.getHeight() / 1.8, random.nextDouble() * 100, t));
                Vec3d center = e.getEntityPos().add(0, e.getHeight() * 0.6, 0);
                burst(center, 16, 24, false);
                rings.add(new Ring(center, t, 0.6, 2.6, random.nextDouble(), true));
            }
        }

        for (Iterator<Bit> it = bits.iterator(); it.hasNext(); ) {
            Bit b = it.next();
            b.prev = b.pos;
            b.vel = b.vel.multiply(b.drag).add(0, -b.gravity, 0);
            if (b.kind == Fx.Kind.FEATHER) b.vel = b.vel.add(Math.sin(t * 4 + b.color * 20) * 0.006, 0, Math.cos(t * 3 + b.color * 20) * 0.006);
            b.pos = b.pos.add(b.vel);
            b.rotX += b.spinX;
            b.rotY += b.spinY;
            if (--b.life <= 0) it.remove();
        }
        rings.removeIf(r -> t - r.start() > r.duration());
        kills.removeIf(k -> t - k.start() > KILL_TIME);
        totems.removeIf(k -> t - k.start() > TOTEM_TIME);
        dead.removeIf(id -> mc.world.getEntityById(id) == null);

        if (trail.get()) {
            Vec3d pos = mc.player.getEntityPos();
            if (samples.isEmpty() || samples.peekLast().pos().squaredDistanceTo(pos) > 0.0025) samples.addLast(new Fx.Sample(pos, t));
        }
        while (!samples.isEmpty() && t - samples.peekFirst().time() > TRAIL_LIFE) samples.removeFirst();

        if (onGround.size() > 512) onGround.clear();
        if (lastHurt.size() > 512) lastHurt.clear();
    }

    /** Teilchen einer Explosion - welche Art, entscheidet das Design. */
    private void burst(Vec3d center, int pieces, int sparks, boolean ground) {
        Fx.Kind main = switch (design.get()) {
            case Cyber -> Fx.Kind.CUBE;
            case Inferno -> Fx.Kind.EMBER;
            case Void -> Fx.Kind.SHARD;
            case Aurora -> Fx.Kind.FEATHER;
            case Synthwave -> Fx.Kind.PIXEL;
        };
        for (int i = 0; i < pieces + sparks; i++) {
            Bit b = new Bit();
            b.kind = i < pieces ? main : Fx.Kind.SPARK;
            double yaw = random.nextDouble() * Math.PI * 2;
            double up = ground ? 0.2 + random.nextDouble() * 0.5 : -0.3 + random.nextDouble() * 1.0;
            boolean spark = b.kind == Fx.Kind.SPARK;
            double speed = spark ? 0.25 + random.nextDouble() * 0.3 : 0.08 + random.nextDouble() * 0.18;
            b.vel = new Vec3d(Math.cos(yaw), up, Math.sin(yaw)).normalize().multiply(speed);
            b.pos = center.add(b.vel.multiply(0.5));
            b.prev = b.pos;
            b.size = spark ? 0.03 : 0.05 + random.nextDouble() * 0.08;
            b.rotX = random.nextDouble() * 6;
            b.rotY = random.nextDouble() * 6;
            b.spinX = (random.nextDouble() - 0.5) * 0.6;
            b.spinY = (random.nextDouble() - 0.5) * 0.6;
            b.color = random.nextDouble();
            switch (b.kind) {
                case SPARK -> { b.gravity = 0.02; b.drag = 0.9; }
                case EMBER -> { b.gravity = -0.006; b.drag = 0.9; }
                case FEATHER -> { b.gravity = 0.002; b.drag = 0.85; b.spinX *= 0.3; b.spinY *= 0.3; }
                case PIXEL -> { b.gravity = 0.015; b.drag = 0.92; }
                default -> { b.gravity = 0.012; b.drag = 0.93; }
            }
            int base = switch (b.kind) {
                case SPARK -> 8;
                case FEATHER -> 45;
                case EMBER -> 20;
                default -> 22;
            };
            b.maxLife = b.life = base + random.nextInt(base / 2 + 8);
            bits.add(b);
        }
        if (bits.size() > 900) bits.subList(0, bits.size() - 900).clear();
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
        fx.overlay = overlay;
        fx.solid = solid;
        fx.glow = glow;
        fx.xray = xray;
        fx.pal = palette();
        fx.design = design.get();
        fx.eye = camera.getCameraPos();
        fx.t = now();
        fx.td = event.tickDelta;
        double t = fx.t;
        float td = fx.td;

        overlay.begin();
        skyRenderer.begin();
        solid.begin();
        glow.begin();
        xray.begin();

        if (worldDim.get() > 0) {
            double aspect = mc.getWindow().getFramebufferWidth() / (double) Math.max(1, mc.getWindow().getFramebufferHeight());
            fx.dim(worldDim.get() / 100.0, camera.getYaw(), camera.getPitch(), mc.options.getFov().getValue(), aspect);
        }
        if (sky.get()) {
            double radius = Math.max(160, mc.gameRenderer.getFarPlaneDistance() * 0.55);
            skyPainter.render(skyRenderer, glow, fx.pal, fx.design, fx.eye, radius, t);
        }

        for (Ring r : rings) {
            double p = (t - r.start()) / r.duration();
            if (p < 0 || p > 1) continue;
            double radius = 0.15 + r.size() * (1 - Math.pow(1 - p, 3));
            if (r.shock()) {
                if (hitEffects.get()) fx.shock(r.pos(), radius, p, r.shift());
            } else if (jumpCircles.get()) {
                fx.jumpRing(r.pos(), radius, p, t * 0.4 + r.shift());
            }
        }

        if (trail.get()) {
            List<Fx.Sample> pts = new ArrayList<>(samples);
            pts.add(new Fx.Sample(mc.player.getLerpedPos(td), t));
            fx.trail(pts, TRAIL_LIFE);
        }
        if (hitEffects.get()) {
            for (Bit b : bits) {
                fx.bit(b.kind, b.prev.lerp(b.pos, td), b.vel, b.size, b.life / (double) b.maxLife, b.rotX + b.spinX * td, b.rotY + b.spinY * td, b.color);
            }
        }
        if (enemyEffects.get()) {
            for (PlayerEntity p : mc.world.getPlayers()) {
                if (p == mc.player || p.isInvisible() || p.squaredDistanceTo(mc.player) > 40 * 40) continue;
                fx.enemy(p, p.getLerpedPos(td));
            }
        }
        if (target.get() && t - targetTime < TARGET_TIME) {
            Entity e = mc.world.getEntityById(targetId);
            if (e instanceof LivingEntity living && living.isAlive()) {
                fx.target(e, e.getLerpedPos(td), Math.min(1, (TARGET_TIME - (t - targetTime)) / 0.6));
            }
        }
        if (blockHighlight.get() && mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = hit.getBlockPos();
            BlockState state = mc.world.getBlockState(pos);
            VoxelShape shape = state.getOutlineShape(mc.world, pos);
            if (!shape.isEmpty()) fx.blockHighlight(shape.getBoundingBox().offset(pos));
        }

        if (killEffects.get()) {
            for (Kill k : kills) fx.kill(k.feet(), k.yaw(), k.scale(), k.seed(), Math.min(1, (t - k.start()) / KILL_TIME));
        }
        if (totemEffects.get()) {
            for (Totem k : totems) {
                Entity e = mc.world.getEntityById(k.entityId());
                Vec3d feet = e != null ? e.getLerpedPos(td) : k.feet();
                fx.totem(feet, k.height(), Math.min(1, (t - k.start()) / TOTEM_TIME));
            }
        }

        Vec3d base = mc.player.getLerpedPos(td);
        if (aura.get()) fx.aura(base, mc.player.getHeight());

        boolean thirdPerson = !mc.options.getPerspective().isFirstPerson() && !mc.player.isInvisible();
        if (thirdPerson && (cosmetic.get() != Cosmetic.Aus || cape.get())) drawCosmetics(base, td);

        overlay.render(event.matrices);
        skyRenderer.render(event.matrices);
        solid.render(event.matrices);
        glow.render(event.matrices);
        xray.render(event.matrices);
    }

    private void drawCosmetics(Vec3d base, float td) {
        PlayerEntity p = mc.player;
        double top = base.y + p.getHeight();
        double yaw = Math.toRadians(MathHelper.lerpAngleDegrees(td, p.lastBodyYaw, p.bodyYaw));
        Vec3d fwd = new Vec3d(-Math.sin(yaw), 0, Math.cos(yaw));
        Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        Vec3d headTop = new Vec3d(base.x, top, base.z);

        if (cape.get()) {
            Vec3d vel = p.getVelocity();
            double speed = Math.max(0, vel.x * fwd.x + vel.z * fwd.z);
            Vec3d capeTop = new Vec3d(base.x, base.y + p.getHeight() * 0.8, base.z).subtract(fwd.multiply(0.17));
            fx.cape(capeTop, right, fwd, speed, vel.y);
        }
        switch (cosmetic.get()) {
            case Fluegel -> fx.wings(new Vec3d(base.x, base.y + p.getHeight() * 0.72, base.z).subtract(fwd.multiply(0.2)), right, fwd);
            case Heiligenschein -> fx.halo(headTop);
            case Hut -> fx.hat(headTop);
            case Krone -> fx.crown(headTop);
            default -> {
            }
        }
    }
}

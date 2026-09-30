package coconut.modules.fun;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.mixin.PlayerInteractEntityC2SPacketAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.modules.fun.visuals.Draw;
import coconut.modules.fun.visuals.Sky;
import coconut.modules.fun.visuals.VisualTheme;
import coconut.render.Pipelines;
import coconut.render.Renderer3D;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.render.color.Color;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.block.enums.CameraSubmersionType;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Uebertriebene Optik, nur bei dir zu sehen: ein eigener Himmel, leuchtende Ringe beim Springen und
 * Landen, eine Lichtspur, Treffer-Explosionen aus Leuchtwuerfeln und Funken, eine Ziel-Markierung,
 * kreisende Wuerfel um dich und ein Cosmetic. Alles in einer von fuenf Farbwelten.
 *
 * <p>Gezeichnet wird mit additivem Licht nach der Welt; der Himmel ist eine Kuppel hinter allen
 * Bloecken, der Nebel bekommt dazu die Horizontfarbe ({@code FogRendererMixin}).
 */
public class FunVisuals extends Module {
    public enum Cosmetic { Aus, Fluegel, Heiligenschein, Hut, Krone }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<VisualTheme> theme = sgGeneral.add(new EnumSetting.Builder<VisualTheme>()
        .name("theme")
        .description("Farbwelt fuer alles: Neon (Cyan/Pink), Inferno (Glut), Void (Violett/Schwarz), Aurora (Nordlicht), Vaporwave (Retro).")
        .defaultValue(VisualTheme.Neon)
        .build());

    private final Setting<Boolean> sky = sgGeneral.add(new BoolSetting.Builder()
        .name("sky")
        .description("Eigener Himmel: Farbverlauf, ziehende Nebel, Sterne, Sternschnuppen und ein Himmelsobjekt pro Theme.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> jumpCircles = sgGeneral.add(new BoolSetting.Builder()
        .name("jump-circles")
        .description("Leuchtende Ringe, wenn du oder andere Spieler abspringen und landen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> trail = sgGeneral.add(new BoolSetting.Builder()
        .name("trail")
        .description("Ein Lichtband, das hinter dir herzieht.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> hitEffects = sgGeneral.add(new BoolSetting.Builder()
        .name("hit-effects")
        .description("Treffer explodieren in Leuchtwuerfel, Funken und eine Druckwelle; dein Ziel bekommt eine Markierung.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> aura = sgGeneral.add(new BoolSetting.Builder()
        .name("aura")
        .description("Leuchtwuerfel kreisen um dich, dazu ein Lichtring am Boden.")
        .defaultValue(true)
        .build());

    private final Setting<Cosmetic> cosmetic = sgGeneral.add(new EnumSetting.Builder<Cosmetic>()
        .name("cosmetic")
        .description("Was du in der dritten Person traegst.")
        .defaultValue(Cosmetic.Fluegel)
        .build());

    /** Ein Ring am Boden (Sprung/Landung) oder eine Druckwelle um einen Treffer. */
    private record Ring(Vec3d pos, double start, double duration, double size, double shift, boolean shock) {}

    /** Ein Teilchen einer Treffer-Explosion. */
    private static final class Bit {
        Vec3d pos, prev, vel;
        double size, rotX, rotY, spinX, spinY, color;
        int life, maxLife;
        boolean spark;
    }

    private record Flash(int entityId, double start) {}

    private record Sample(Vec3d pos, double time) {}

    private static final double TRAIL_LIFE = 1.3;
    private static final double TARGET_TIME = 4.0;

    private final Random random = new Random();
    private final Sky skyPainter = new Sky();
    private final List<Ring> rings = new ArrayList<>();
    private final List<Bit> bits = new ArrayList<>();
    private final List<Flash> flashes = new ArrayList<>();
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private final Map<Integer, Boolean> onGround = new HashMap<>();
    private final Map<Integer, Double> airPeak = new HashMap<>();
    private final Map<Integer, Integer> lastHurt = new HashMap<>();

    private Renderer3D skyRenderer;
    private Renderer3D glow;
    private Renderer3D xray;
    private final long startNanos = System.nanoTime();

    private int targetId = -1;
    private double targetTime = -100;

    public FunVisuals() {
        super(Categories.Fun, "fun-visuals", "Uebertriebene Optik: eigener Himmel, Sprung-Ringe, Spuren, Treffer-Effekte, Aura und Cosmetics.",
            "visuals", "sky", "trail", "jump circles", "cosmetics", "wings", "hat", "halo");
    }

    @Override
    public void onDeactivate() {
        rings.clear();
        bits.clear();
        flashes.clear();
        samples.clear();
        onGround.clear();
        airPeak.clear();
        lastHurt.clear();
    }

    private double now() {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    /** Mit eigenem Himmel keine Vanilla-Wolken. */
    public boolean hidesClouds() {
        return sky.get();
    }

    /** Fuer den Nebel: die Horizontfarbe, wenn der eigene Himmel an ist und die Kamera nicht im Wasser steckt. */
    public float[] fogColor(Camera camera) {
        if (!sky.get() || camera.getSubmersionType() != CameraSubmersionType.NONE) return null;
        return Sky.fog(theme.get());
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
                    flashes.add(new Flash(e.getId(), t));
                }
                lastHurt.put(e.getId(), hurt);
            }
        }

        // Teilchen weiterrechnen
        for (Iterator<Bit> it = bits.iterator(); it.hasNext(); ) {
            Bit b = it.next();
            b.prev = b.pos;
            b.vel = b.vel.multiply(b.spark ? 0.9 : 0.93).add(0, b.spark ? -0.02 : -0.012, 0);
            b.pos = b.pos.add(b.vel);
            b.rotX += b.spinX;
            b.rotY += b.spinY;
            if (--b.life <= 0) it.remove();
        }
        rings.removeIf(r -> t - r.start() > r.duration());
        flashes.removeIf(f -> t - f.start() > 0.35);

        // Spur: Fusspunkte sammeln, nur wenn du dich bewegst
        if (trail.get()) {
            Vec3d pos = mc.player.getEntityPos();
            if (samples.isEmpty() || samples.peekLast().pos().squaredDistanceTo(pos) > 0.0025) samples.addLast(new Sample(pos, t));
        }
        while (!samples.isEmpty() && t - samples.peekFirst().time() > TRAIL_LIFE) samples.removeFirst();

        if (onGround.size() > 512) onGround.clear();
        if (lastHurt.size() > 512) lastHurt.clear();
    }

    private void burst(Vec3d center, int cubes, int sparks, boolean ground) {
        for (int i = 0; i < cubes + sparks; i++) {
            Bit b = new Bit();
            b.spark = i >= cubes;
            double yaw = random.nextDouble() * Math.PI * 2;
            double up = ground ? 0.2 + random.nextDouble() * 0.5 : -0.3 + random.nextDouble() * 1.0;
            double speed = b.spark ? 0.25 + random.nextDouble() * 0.3 : 0.08 + random.nextDouble() * 0.18;
            b.vel = new Vec3d(Math.cos(yaw), up, Math.sin(yaw)).normalize().multiply(speed);
            b.pos = center.add(b.vel.multiply(0.5));
            b.prev = b.pos;
            b.size = b.spark ? 0.03 : 0.05 + random.nextDouble() * 0.08;
            b.rotX = random.nextDouble() * 6;
            b.rotY = random.nextDouble() * 6;
            b.spinX = (random.nextDouble() - 0.5) * 0.6;
            b.spinY = (random.nextDouble() - 0.5) * 0.6;
            b.color = random.nextDouble();
            b.maxLife = b.life = b.spark ? 8 + random.nextInt(8) : 22 + random.nextInt(18);
            bits.add(b);
        }
        if (bits.size() > 900) bits.subList(0, bits.size() - 900).clear();
    }

    // ------------------------------------------------------------------ Zeichnen

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.world == null || mc.player == null) return;
        if (skyRenderer == null) {
            skyRenderer = new Renderer3D(Pipelines.WORLD_COLORED_LINES_DEPTH, Pipelines.WORLD_COLORED_DEPTH);
            glow = new Renderer3D(Pipelines.WORLD_GLOW_LINES, Pipelines.WORLD_GLOW);
            xray = new Renderer3D(Pipelines.WORLD_GLOW_XRAY_LINES, Pipelines.WORLD_GLOW_XRAY);
        }
        VisualTheme th = theme.get();
        double t = now();
        float td = event.tickDelta;
        Vec3d eye = mc.gameRenderer.getCamera().getCameraPos();

        skyRenderer.begin();
        glow.begin();
        xray.begin();

        if (sky.get()) {
            double radius = Math.max(160, mc.gameRenderer.getFarPlaneDistance() * 0.55);
            skyPainter.render(skyRenderer, glow, th, eye, radius, t);
        }
        if (jumpCircles.get() || hitEffects.get()) drawRings(th, eye, t);
        if (trail.get()) drawTrail(th, eye, t, td);
        if (hitEffects.get()) {
            drawBits(th, eye, td);
            drawFlashes(th, t, td);
            drawTarget(th, eye, t, td);
        }
        if (aura.get()) drawAura(th, eye, t, td);
        if (cosmetic.get() != Cosmetic.Aus && !mc.options.getPerspective().isFirstPerson() && !mc.player.isInvisible()) {
            drawCosmetic(th, t, td);
        }

        skyRenderer.render(event.matrices);
        glow.render(event.matrices);
        xray.render(event.matrices);
    }

    private void drawRings(VisualTheme th, Vec3d eye, double t) {
        for (Ring r : rings) {
            double p = (t - r.start()) / r.duration();
            if (p < 0 || p > 1) continue;
            double ease = 1 - Math.pow(1 - p, 3);
            double radius = 0.15 + r.size() * ease;
            int a = (int) (255 * Math.pow(1 - p, 1.4));
            if (r.shock()) {
                Vec3d[] b = Draw.basis(eye, r.pos());
                Draw.ring(glow, r.pos(), b[0], b[1], radius * 0.8, radius, 1, 48,
                    (ang, inner) -> th.cycle(ang / (Math.PI * 2) + r.shift(), inner ? 0 : a), null);
                Draw.ring(glow, r.pos(), b[0], b[1], radius * 0.55, radius * 0.8, 1, 48,
                    (ang, inner) -> VisualTheme.of(0xFFFFFF, inner ? 0 : a / 2), null);
                continue;
            }
            double spin = t * 0.4 + r.shift();
            Draw.ringFlat(glow, th, r.pos(), radius * 0.78, radius, 72, spin, a, 0);
            Draw.ringFlat(glow, th, r.pos(), radius * 0.9, radius * 0.97, 72, spin + 0.5, (int) (a * 0.9), (int) (a * 0.9));
            Draw.disc(glow, r.pos(), new Vec3d(1, 0, 0), new Vec3d(0, 0, 1), radius * 0.78, 40,
                th.cycle(spin, a / 6), th.cycle(spin + 0.3, a / 3));
            // Lichtsaeule, die schnell verblasst
            if (p < 0.4) {
                int pa = (int) (160 * (1 - p / 0.4));
                for (int i = 0; i < 24; i++) {
                    double a0 = Math.PI * 2 * i / 24, a1 = Math.PI * 2 * (i + 1) / 24;
                    double rr = radius * 0.95;
                    Vec3d b0 = r.pos().add(Math.cos(a0) * rr, 0, Math.sin(a0) * rr), b1 = r.pos().add(Math.cos(a1) * rr, 0, Math.sin(a1) * rr);
                    Draw.quad(glow, b0, b0.add(0, 0.7, 0), b1.add(0, 0.7, 0), b1,
                        th.cycle(i / 24.0 + spin, pa), th.cycle(i / 24.0 + spin, 0), th.cycle((i + 1) / 24.0 + spin, 0), th.cycle((i + 1) / 24.0 + spin, pa));
                }
            }
        }
    }

    private void drawTrail(VisualTheme th, Vec3d eye, double t, float td) {
        List<Sample> pts = new ArrayList<>(samples);
        pts.add(new Sample(mc.player.getLerpedPos(td), t));
        if (pts.size() < 2) return;
        for (int i = 0; i < pts.size() - 1; i++) {
            Sample s0 = pts.get(i), s1 = pts.get(i + 1);
            double age0 = 1 - Math.min(1, (t - s0.time()) / TRAIL_LIFE), age1 = 1 - Math.min(1, (t - s1.time()) / TRAIL_LIFE);
            double f0 = near(eye, s0.pos().add(0, 0.8, 0)), f1 = near(eye, s1.pos().add(0, 0.8, 0));
            int a0 = (int) (220 * age0 * f0), a1 = (int) (220 * age1 * f1);
            double u0 = s0.time() * 0.6, u1 = s1.time() * 0.6;
            Vec3d lo0 = s0.pos().add(0, 0.05, 0), lo1 = s1.pos().add(0, 0.05, 0);
            Vec3d mid0 = s0.pos().add(0, 0.55, 0), mid1 = s1.pos().add(0, 0.55, 0);
            Vec3d hi0 = s0.pos().add(0, 1.3, 0), hi1 = s1.pos().add(0, 1.3, 0);
            Draw.quad(glow, lo0, mid0, mid1, lo1, th.cycle(u0, a0 / 3), th.cycle(u0, a0), th.cycle(u1, a1), th.cycle(u1, a1 / 3));
            Draw.quad(glow, mid0, hi0, hi1, mid1, th.cycle(u0, a0), th.cycle(u0 + 0.2, 0), th.cycle(u1 + 0.2, 0), th.cycle(u1, a1));
            Draw.line(glow, mid0, mid1, VisualTheme.of(0xFFFFFF, a0), VisualTheme.of(0xFFFFFF, a1));
        }
    }

    private void drawBits(VisualTheme th, Vec3d eye, float td) {
        for (Bit b : bits) {
            Vec3d p = b.prev.lerp(b.pos, td);
            double lifeF = b.life / (double) b.maxLife;
            int a = (int) (255 * Math.min(1, lifeF * 1.6));
            if (b.spark) {
                Vec3d tail = p.subtract(b.vel.multiply(2.5));
                Draw.line(glow, tail, p, th.cycle(b.color, 0), VisualTheme.of(0xFFFFFF, a));
                Draw.glowDot(glow, p, Draw.basis(eye, p), 0.05, th.cycle(b.color, a), th.cycle(b.color, 0));
            } else {
                double s = b.size * (0.4 + 0.6 * lifeF);
                Color c = th.cycle(b.color, (int) (a * 0.75));
                Draw.cube(glow, p, s, b.rotX + b.spinX * td, b.rotY + b.spinY * td, c, VisualTheme.of(0xFFFFFF, a), glow);
                Draw.glowDot(glow, p, Draw.basis(eye, p), s * 3, th.cycle(b.color, a / 4), th.cycle(b.color, 0));
            }
        }
    }

    private void drawFlashes(VisualTheme th, double t, float td) {
        for (Flash f : flashes) {
            Entity e = mc.world.getEntityById(f.entityId());
            if (e == null) continue;
            double p = (t - f.start()) / 0.35;
            int a = (int) (170 * (1 - p));
            Vec3d at = e.getLerpedPos(td);
            Box box = e.getBoundingBox().offset(at.subtract(e.getEntityPos())).expand(0.05 + 0.15 * p);
            Color c = VisualTheme.of(VisualTheme.lighten(th.primary, 0.6), a);
            glow.box(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, c, c, coconut.render.ShapeMode.Both, 0);
        }
    }

    private void drawTarget(VisualTheme th, Vec3d eye, double t, float td) {
        if (t - targetTime > TARGET_TIME) return;
        Entity e = mc.world.getEntityById(targetId);
        if (!(e instanceof LivingEntity living) || !living.isAlive()) return;
        double fade = Math.min(1, (TARGET_TIME - (t - targetTime)) / 0.6);
        Vec3d base = e.getLerpedPos(td);
        Vec3d c = base.add(0, e.getHeight() * 0.55, 0);
        Vec3d[] b = Draw.basis(eye, c);
        double size = Math.max(e.getWidth(), e.getHeight() * 0.5) * 0.75 + 0.06 * Math.sin(t * 5);
        double spin = t * 1.6;
        int a = (int) (255 * fade);
        // Vier Ecken [ ], die sich drehen
        for (int k = 0; k < 4; k++) {
            double ang = spin + k * Math.PI / 2;
            Vec3d u = b[0].multiply(Math.cos(ang)).add(b[1].multiply(Math.sin(ang)));
            Vec3d v = b[0].multiply(-Math.sin(ang)).add(b[1].multiply(Math.cos(ang)));
            Vec3d corner = c.add(u.multiply(size)).add(v.multiply(size));
            Color col = th.cycle(k / 4.0 + t * 0.3, a);
            Draw.quad(xray, corner, corner.subtract(u.multiply(size * 0.45)), corner.subtract(u.multiply(size * 0.45)).subtract(v.multiply(0.05)), corner.subtract(v.multiply(0.05)), col, col, col, col);
            Draw.quad(xray, corner, corner.subtract(v.multiply(size * 0.45)), corner.subtract(v.multiply(size * 0.45)).subtract(u.multiply(0.05)), corner.subtract(u.multiply(0.05)), col, col, col, col);
        }
        // Mitte: kleines Fadenkreuz
        Draw.glowDot(xray, c, b, 0.08, VisualTheme.of(0xFFFFFF, a), th.cycle(t, 0));
        // Drei Lichtkugeln kreisen um die Huefte, mit kurzem Schweif
        double r = e.getWidth() * 0.9 + 0.35;
        for (int k = 0; k < 3; k++) {
            for (int s = 0; s < 8; s++) {
                double ang = t * 3.2 + k * Math.PI * 2 / 3 - s * 0.09;
                double y = base.y + e.getHeight() * (0.3 + 0.35 * (0.5 + 0.5 * Math.sin(t * 2 + k * 2)));
                Vec3d p = new Vec3d(base.x + Math.cos(ang) * r, y, base.z + Math.sin(ang) * r);
                int sa = (int) (a * (1 - s / 8.0));
                Draw.glowDot(glow, p, Draw.basis(eye, p), s == 0 ? 0.13 : 0.08, th.cycle(k / 3.0 + t * 0.2, sa), th.cycle(k / 3.0, 0));
            }
        }
    }

    private void drawAura(VisualTheme th, Vec3d eye, double t, float td) {
        Vec3d base = mc.player.getLerpedPos(td);
        for (int i = 0; i < 6; i++) {
            double ang = t * 1.4 + i * Math.PI / 3;
            double y = base.y + 0.9 + Math.sin(t * 2.1 + i * 1.3) * 0.55;
            Vec3d p = new Vec3d(base.x + Math.cos(ang) * 0.95, y, base.z + Math.sin(ang) * 0.95);
            double f = near(eye, p);
            if (f <= 0) continue;
            int a = (int) (230 * f);
            Draw.cube(glow, p, 0.07, t * 2 + i, t * 2.6 + i, th.cycle(i / 6.0 + t * 0.15, (int) (a * 0.7)), VisualTheme.of(0xFFFFFF, a), glow);
            Draw.glowDot(glow, p, Draw.basis(eye, p), 0.25, th.cycle(i / 6.0 + t * 0.15, a / 4), th.cycle(0, 0));
        }
        double pulse = 0.5 + 0.5 * Math.sin(t * 3);
        Draw.ringFlat(glow, th, base.add(0, 0.03, 0), 0.55, 0.72 + 0.06 * pulse, 48, t * 0.25, 0, (int) (120 + 80 * pulse));
        Draw.ringFlat(glow, th, base.add(0, 0.03, 0), 0.72 + 0.06 * pulse, 0.9 + 0.06 * pulse, 48, t * 0.25, (int) (120 + 80 * pulse), 0);
    }

    // ------------------------------------------------------------------ Cosmetics

    private void drawCosmetic(VisualTheme th, double t, float td) {
        PlayerEntity p = mc.player;
        Vec3d base = p.getLerpedPos(td);
        double top = base.y + p.getHeight();
        float bodyYaw = MathHelper.lerpAngleDegrees(td, p.lastBodyYaw, p.bodyYaw);
        double yaw = Math.toRadians(bodyYaw);
        Vec3d fwd = new Vec3d(-Math.sin(yaw), 0, Math.cos(yaw));
        Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        Vec3d up = new Vec3d(0, 1, 0);

        switch (cosmetic.get()) {
            case Fluegel -> {
                Vec3d shoulder = new Vec3d(base.x, base.y + p.getHeight() * 0.72, base.z).subtract(fwd.multiply(0.2));
                double flap = 0.35 + 0.4 * Math.sin(t * 3.4);
                for (int side = -1; side <= 1; side += 2) {
                    Vec3d root = shoulder.add(right.multiply(side * 0.08));
                    for (int k = 0; k < 7; k++) {
                        double lift = -0.35 + 0.27 * k;
                        double len = 0.75 + 0.55 * Math.sin(Math.PI * (k + 1) / 8.0);
                        Vec3d d = right.multiply(side * Math.cos(lift)).add(up.multiply(Math.sin(lift)));
                        d = d.multiply(Math.cos(flap)).subtract(fwd.multiply(Math.sin(flap))).normalize();
                        Vec3d tip = root.add(d.multiply(len));
                        Vec3d w = d.crossProduct(fwd).normalize().multiply(0.07 + 0.02 * k / 6.0);
                        Vec3d mid = root.add(d.multiply(len * 0.45));
                        Color cr = th.cycle(k / 14.0 + t * 0.1, 210), cm = th.cycle(k / 14.0 + 0.3 + t * 0.1, 160), ct = th.cycle(k / 14.0 + 0.6, 0);
                        Draw.quad(glow, root, mid.add(w), tip, mid.subtract(w), cr, cm, ct, cm);
                        Draw.line(glow, root, tip, VisualTheme.of(0xFFFFFF, 200), VisualTheme.of(0xFFFFFF, 0));
                    }
                }
            }
            case Heiligenschein -> {
                Vec3d c = new Vec3d(base.x, top + 0.28 + 0.04 * Math.sin(t * 2.2), base.z);
                Draw.ringFlat(glow, th, c, 0.2, 0.3, 48, t * 0.3, 0, 230);
                Draw.ringFlat(glow, th, c, 0.3, 0.42, 48, t * 0.3, 230, 0);
                Draw.ringFlat(glow, th, c, 0.26, 0.3, 48, t * 0.3 + 0.5, 255, 255);
            }
            case Hut -> {
                Vec3d apex = new Vec3d(base.x, top + 0.42, base.z);
                Vec3d rimC = new Vec3d(base.x, top + 0.02, base.z);
                int seg = 40;
                for (int i = 0; i < seg; i++) {
                    double a0 = Math.PI * 2 * i / seg + t * 0.5, a1 = Math.PI * 2 * (i + 1) / seg + t * 0.5;
                    Vec3d r0 = rimC.add(Math.cos(a0) * 0.62, 0, Math.sin(a0) * 0.62), r1 = rimC.add(Math.cos(a1) * 0.62, 0, Math.sin(a1) * 0.62);
                    Draw.tri(glow, apex, r0, r1, VisualTheme.of(0xFFFFFF, 200), th.cycle(i / (double) seg, 120), th.cycle((i + 1) / (double) seg, 120));
                    Draw.line(glow, r0, r1, th.cycle(i / (double) seg, 255), th.cycle((i + 1) / (double) seg, 255));
                }
            }
            case Krone -> {
                Vec3d c = new Vec3d(base.x, top + 0.02, base.z);
                double spin = t * 0.6;
                int spikes = 8;
                Draw.ringFlat(glow, th, c, 0.24, 0.3, 48, spin * 0.2, 220, 220);
                for (int i = 0; i < spikes; i++) {
                    double a = Math.PI * 2 * i / spikes + spin;
                    double h = i % 2 == 0 ? 0.26 : 0.16;
                    Vec3d b0 = c.add(Math.cos(a - 0.3) * 0.27, 0, Math.sin(a - 0.3) * 0.27);
                    Vec3d b1 = c.add(Math.cos(a + 0.3) * 0.27, 0, Math.sin(a + 0.3) * 0.27);
                    Vec3d tip = c.add(Math.cos(a) * 0.29, h, Math.sin(a) * 0.29);
                    Draw.tri(glow, b0, b1, tip, th.cycle(i / 8.0, 200), th.cycle(i / 8.0, 200), VisualTheme.of(0xFFFFFF, 230));
                    Draw.cube(glow, tip.add(0, 0.04, 0), 0.03, t * 3 + i, t * 2 + i, th.cycle(i / 8.0 + 0.5, 220), VisualTheme.of(0xFFFFFF, 255), glow);
                }
            }
            default -> {
            }
        }
    }

    /** 0 direkt an der Kamera, 1 ab gut einem Block - damit nichts ins Gesicht leuchtet. */
    private static double near(Vec3d eye, Vec3d p) {
        double d = eye.distanceTo(p);
        return MathHelper.clamp((d - 0.7) / 1.0, 0, 1);
    }
}

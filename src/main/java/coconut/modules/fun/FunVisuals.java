package coconut.modules.fun;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.mixin.PlayerInteractEntityC2SPacketAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.modules.fun.visuals.Env;
import coconut.modules.fun.visuals.HandGlow;
import coconut.modules.fun.visuals.Scene;
import coconut.modules.fun.visuals.Theme;
import coconut.modules.fun.visuals.Tint;
import coconut.render.Pipelines;
import coconut.render.Renderer3D;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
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
 * Themes nach den Vorlagen des Nutzers: Glitzer, Gold, Cyber, Sonne, Engel, Amethyst. Jedes Theme
 * gestaltet die ganze Umgebung (Nebel nah und eingefaerbt, Himmel, was in der Luft schwebt, Boden),
 * die Spieler (Chams, Ziel-Markierung) und dich (Totem-Aura mit Spur, Cosmetics, Hand-Glow). Nur
 * bei dir zu sehen.
 *
 * <p>Umgebung in {@link Env}, Spieler in {@link Scene}, Hand in {@link HandGlow}. Nebel ueber den
 * FogRendererMixin, Wolken aus ueber den WorldRendererCloudsMixin, der Umriss um Spieler ueber das
 * Vanilla-Leuchten (MinecraftClientMixin/EntityMixin fragen {@link #outlineColor}).
 */
public class FunVisuals extends Module {
    public enum Cosmetic { Theme, Aus, Hut, Fluegel, Fluegel_und_Hut, Heiligenschein }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgParts = settings.createGroup("Teile");

    private final Setting<Theme> theme = sgGeneral.add(new EnumSetting.Builder<Theme>()
        .name("theme")
        .description("Glitzer, Gold, Cyber, Sonne, Engel oder Amethyst - jedes gestaltet Umgebung, Spieler und dich komplett anders.")
        .defaultValue(Theme.Cyber)
        .build());

    private final Setting<Boolean> customColor = sgGeneral.add(new BoolSetting.Builder()
        .name("custom-color")
        .description("Eigene Farbe statt der Farbe des Themes - Nebel, Himmel und Effekte richten sich danach.")
        .defaultValue(false)
        .build());

    private final Setting<SettingColor> color = sgGeneral.add(new ColorSetting.Builder()
        .name("color")
        .description("Hauptfarbe.")
        .defaultValue(new SettingColor(47, 230, 208))
        .visible(customColor::get)
        .build());

    private final Setting<SettingColor> color2 = sgGeneral.add(new ColorSetting.Builder()
        .name("color-2")
        .description("Zweite Farbe (Akzente, Totem-Teilchen).")
        .defaultValue(new SettingColor(255, 95, 210))
        .visible(customColor::get)
        .build());

    private final Setting<Integer> environment = sgGeneral.add(new IntSetting.Builder()
        .name("environment")
        .description("Wie stark die Welt ersetzt wird. 100 = Minecraft ist weg, nur noch die eigene Welt des Themes. 0 = normale Welt.")
        .defaultValue(100)
        .range(0, 100)
        .sliderRange(0, 100)
        .build());

    private final Setting<Boolean> aura = sgParts.add(new BoolSetting.Builder()
        .name("aura")
        .description("Totem-Teilchen kreisen um dich und bleiben als Spur hinter dir in der Luft.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> veils = sgParts.add(new BoolSetting.Builder()
        .name("veils")
        .description("Schleier: Seidenbaender wehen hinter dir, Bodennebel zieht, grosse Lichtvorhaenge rund um dich.")
        .defaultValue(true)
        .build());

    private final Setting<Cosmetic> cosmetic = sgParts.add(new EnumSetting.Builder<Cosmetic>()
        .name("cosmetic")
        .description("Was du in der dritten Person traegst. Theme = was zum Theme gehoert.")
        .defaultValue(Cosmetic.Theme)
        .build());

    private final Setting<Boolean> chams = sgParts.add(new BoolSetting.Builder()
        .name("chams")
        .description("Spieler im Stil des Themes: Glitzer, Gold-Skelett, Hologramm, Gold, Umriss oder Eis.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> target = sgParts.add(new BoolSetting.Builder()
        .name("target")
        .description("Wen du schlaegst, wird markiert (Geister, Riese, Ringscheiben, Karten oder Fadenkreuz) - auch durch Waende.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> handGlow = sgParts.add(new BoolSetting.Builder()
        .name("hand-glow")
        .description("Weisser Rand und Schein um Hand und Item, schwingt beim Bewegen nach.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> moments = sgParts.add(new BoolSetting.Builder()
        .name("effects")
        .description("Ringe beim Springen, Glitzer bei Treffern, Zerfall bei Kills, Ringe und Teilchen bei Totem-Pops.")
        .defaultValue(true)
        .build());

    private record Ring(Vec3d pos, double start, double duration, double size) {}

    private record Kill(Vec3d feet, double yaw, double scale, double seed, double start) {}

    private record Totem(int entityId, Vec3d feet, double height, double start) {}

    private static final class Bit {
        Vec3d pos, prev, vel;
        double size;
        boolean star;
        int life, maxLife, color;
    }

    private static final double TARGET_TIME = 4.0;
    private static final double KILL_TIME = 2.6;
    private static final double TOTEM_TIME = 1.3;
    private static final int MAX_SPECKS = 900;

    private final Random random = new Random();
    private final Env env = new Env();
    private final Scene scene = new Scene();
    private final HandGlow hand = new HandGlow();
    private final List<Ring> rings = new ArrayList<>();
    private final List<Bit> bits = new ArrayList<>();
    private final List<Scene.Speck> specks = new ArrayList<>();
    private final List<Kill> kills = new ArrayList<>();
    /** Dein Weg der letzten Sekunde - die Schleier wehen daran entlang. */
    private final java.util.ArrayDeque<Vec3d> path = new java.util.ArrayDeque<>();
    private final List<Totem> totems = new ArrayList<>();
    private final Set<Integer> dead = new HashSet<>();
    private final Map<Integer, Boolean> onGround = new HashMap<>();
    private final Map<Integer, Integer> lastHurt = new HashMap<>();
    private final long startNanos = System.nanoTime();

    private Renderer3D overlay;
    /** Die eigene Welt ohne Tiefentest - deckt auch Haeuser und Berge ab (volle Umgebung). */
    private Renderer3D back;
    private Renderer3D backGlow;
    private Renderer3D dome;
    private Renderer3D solid;
    private Renderer3D glow;
    private Renderer3D xray;
    private boolean handWasShown;

    private int targetId = -1;
    private double targetTime = -100;

    public FunVisuals() {
        super(Categories.Fun, "fun-visuals", "Themes: Umgebung, Totem-Aura, Chams, Ziel, Cosmetics und Hand-Glow im Stil der Vorlagen.",
            "visuals", "theme", "sky", "chams", "glitter", "hand glow", "china hat", "wings", "target", "aura", "totem");
    }

    @Override
    public void onDeactivate() {
        rings.clear();
        bits.clear();
        specks.clear();
        path.clear();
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

    private int primary() {
        if (!customColor.get()) return theme.get().primary;
        SettingColor c = color.get();
        return (c.r << 16) | (c.g << 8) | c.b;
    }

    private int secondary() {
        if (!customColor.get()) return theme.get().secondary;
        SettingColor c = color2.get();
        return (c.r << 16) | (c.g << 8) | c.b;
    }

    // ------------------------------------------------------------------ Schnittstellen fuer Mixins

    /** Nebel in der Theme-Farbe (nicht unter Wasser/Lava). */
    public float[] fogColor(Camera camera) {
        if (environment.get() <= 0 || camera.getSubmersionType() != CameraSubmersionType.NONE) return null;
        return Tint.floats(Env.fogColor(theme.get(), primary()));
    }

    /** Wie weit man sieht: bei voller Staerke 24 Bloecke, bei 0 normal. */
    public float fogEnd() {
        if (environment.get() <= 0 || mc.gameRenderer == null) return -1;
        if (mc.gameRenderer.getCamera().getSubmersionType() != CameraSubmersionType.NONE) return -1;
        double f = environment.get() / 100.0;
        double normal = mc.gameRenderer.getViewDistanceBlocks();
        return (float) (normal + (24 - normal) * f);
    }

    public boolean hidesClouds() {
        return environment.get() > 0;
    }

    /** Farbe des Vanilla-Umrisses, oder -1 - nicht mehr benutzt: der Umriss folgt dem kantigen Modell. */
    public int outlineColor(Entity e) {
        return -1;
    }

    /** Spieler mit weicher Leuchtfigur (Chams) zeigen kein kantiges Modell - bei voller Umgebung auch keine Mobs/Items. */
    public boolean hidesModel(Entity e) {
        if (e instanceof PlayerEntity) return chams.get() && !e.isInvisible();
        return environment.get() >= 100 && !(e instanceof net.minecraft.entity.projectile.ProjectileEntity);
    }

    public void afterHand() {
        boolean show = handGlow.get() && mc.options.getPerspective().isFirstPerson() && mc.player != null && !mc.options.hudHidden;
        if (!show) {
            if (handWasShown) hand.reset();
            handWasShown = false;
            return;
        }
        handWasShown = true;
        int glowColor = theme.get().chams == Theme.Chams.GLITTER || theme.get() == Theme.Engel ? 0xFFFFFF : primary();
        hand.render(glowColor, true, now());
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
            if (mc.world == null || !moments.get()) return;
            Entity e = packet.getEntity(mc.world);
            if (e == null) return;
            totems.add(new Totem(e.getId(), e.getEntityPos(), e.getHeight(), now()));
            scene.primary = primary();
            scene.secondary = secondary();
            for (int i = 0; i < 4; i++) scene.emitAura(specks, random, e.getEntityPos(), e.getHeight(), now() + i * 0.4, 18);
            for (Scene.Speck s : specks.subList(Math.max(0, specks.size() - 72), specks.size())) s.vel = s.vel.multiply(6).add(0, 0.05, 0);
            burst(e.getEntityPos().add(0, e.getHeight() * 0.6, 0), 20);
        });
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;
        double t = now();

        if (aura.get()) {
            scene.primary = primary();
            scene.secondary = secondary();
            scene.emitAura(specks, random, mc.player.getEntityPos(), mc.player.getHeight(), t, 6);
        }
        for (Iterator<Scene.Speck> it = specks.iterator(); it.hasNext(); ) {
            Scene.Speck s = it.next();
            s.prev = s.pos;
            s.vel = s.vel.multiply(0.95).add(0, -0.0015, 0);
            s.pos = s.pos.add(s.vel);
            s.rot += s.spin;
            if (--s.life <= 0) it.remove();
        }
        if (specks.size() > MAX_SPECKS) specks.subList(0, specks.size() - MAX_SPECKS).clear();
        path.addLast(mc.player.getEntityPos());
        if (environment.get() > 0) env.scanTerrain(mc.world, mc.player.getEntityPos());
        while (path.size() > 22) path.removeFirst();

        if (moments.get()) {
            for (Entity e : mc.world.getEntities()) {
                if (e.squaredDistanceTo(mc.player) > 48 * 48) continue;
                if (e instanceof PlayerEntity p) {
                    boolean ground = p.isOnGround();
                    Boolean was = onGround.put(p.getId(), ground);
                    if (was != null && was != ground) rings.add(new Ring(p.getEntityPos().add(0, 0.02, 0), t, ground ? 0.9 : 0.7, ground ? 1.8 : 1.2));
                }
                if (!(e instanceof LivingEntity living) || e == mc.player) continue;
                int hurt = living.hurtTime;
                if (hurt > lastHurt.getOrDefault(e.getId(), 0)) burst(e.getEntityPos().add(0, e.getHeight() * 0.6, 0), 14);
                lastHurt.put(e.getId(), hurt);
                if ((living.isDead() || living.getHealth() <= 0) && dead.add(e.getId())
                    && (e instanceof PlayerEntity || e.getId() == targetId && t - targetTime < 5)) {
                    kills.add(new Kill(e.getEntityPos(), living.bodyYaw, e.getHeight() / 1.8, random.nextDouble() * 100, t));
                }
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
            b.color = random.nextBoolean() ? primary() : secondary();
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
            back = new Renderer3D(Pipelines.WORLD_COLORED_LINES, Pipelines.WORLD_COLORED);
            backGlow = new Renderer3D(Pipelines.WORLD_GLOW_XRAY_LINES, Pipelines.WORLD_GLOW_XRAY);
            dome = new Renderer3D(Pipelines.WORLD_COLORED_LINES_DEPTH, Pipelines.WORLD_COLORED_DEPTH);
            solid = new Renderer3D(Pipelines.WORLD_COLORED_LINES_DEPTH, Pipelines.WORLD_COLORED_DEPTH);
            glow = new Renderer3D(Pipelines.WORLD_GLOW_LINES, Pipelines.WORLD_GLOW);
            xray = new Renderer3D(Pipelines.WORLD_GLOW_XRAY_LINES, Pipelines.WORLD_GLOW_XRAY);
        }
        Camera camera = mc.gameRenderer.getCamera();
        double t = now();
        float td = event.tickDelta;
        Theme th = theme.get();
        int prim = primary(), sec = secondary();
        Vec3d eye = camera.getCameraPos();

        // Volle Umgebung: die eigene Welt liegt ueber allem von Minecraft (keine Tiefe) - Haeuser und Berge verschwinden
        boolean full = environment.get() >= 100;
        env.overlay = overlay;
        env.dome = full ? back : dome;
        env.glow = full ? backGlow : glow;
        env.solid = full ? back : solid;
        env.theme = th;
        env.primary = prim;
        env.secondary = sec;
        env.fog = Env.fogColor(th, prim);
        env.eye = eye;
        env.t = t;
        scene.glow = glow;
        scene.xray = xray;
        scene.solid = solid;
        scene.theme = th;
        scene.primary = prim;
        scene.secondary = sec;
        scene.eye = eye;
        scene.t = t;
        scene.td = td;

        overlay.begin();
        back.begin();
        backGlow.begin();
        dome.begin();
        solid.begin();
        glow.begin();
        xray.begin();

        boolean underwater = camera.getSubmersionType() != CameraSubmersionType.NONE;
        if (environment.get() > 0 && !underwater) {
            double aspect = mc.getWindow().getFramebufferWidth() / (double) Math.max(1, mc.getWindow().getFramebufferHeight());
            env.tint(environment.get() / 100.0, camera.getYaw(), camera.getPitch(), mc.options.getFov().getValue(), aspect);
            double radius = Math.min(mc.gameRenderer.getFarPlaneDistance() * 0.9, Math.max(fogEnd() * 2.5, 60));
            env.sky(radius);
            Vec3d feet = mc.player.getLerpedPos(td);
            if (full) env.floor(feet);
            env.air(feet.add(0, 1, 0));
            env.ground(feet);
            if (veils.get()) {
                env.mist(feet);
                env.curtains(feet);
            }
        }

        if (chams.get()) {
            for (PlayerEntity p : mc.world.getPlayers()) {
                if (p.isInvisible() || p.squaredDistanceTo(mc.player) > 64 * 64) continue;
                if (p == mc.player && mc.options.getPerspective().isFirstPerson()) continue;
                scene.chams(p);
            }
        }
        if (target.get() && t - targetTime < TARGET_TIME) {
            Entity e = mc.world.getEntityById(targetId);
            if (e instanceof LivingEntity living && living.isAlive()) scene.target(e, Math.min(1, (TARGET_TIME - (t - targetTime)) / 0.6));
        }
        for (Scene.Speck s : specks) scene.drawSpeck(s);
        if (veils.get() && !path.isEmpty()) {
            List<Vec3d> pts = new ArrayList<>(path);
            pts.set(pts.size() - 1, mc.player.getLerpedPos(td));
            scene.veils(pts, mc.player.getHeight());
        }

        for (Ring r : rings) {
            double p = (t - r.start()) / r.duration();
            if (p >= 0 && p <= 1) scene.jumpRing(r.pos(), 0.15 + r.size() * (1 - Math.pow(1 - p, 3)), p);
        }
        for (Bit b : bits) scene.sparkleBit(b.prev.lerp(b.pos, td), b.size, b.life / (double) b.maxLife, b.star, b.color);
        for (Kill k : kills) scene.kill(k.feet(), k.yaw(), k.scale(), k.seed(), Math.min(1, (t - k.start()) / KILL_TIME));
        for (Totem k : totems) {
            Entity e = mc.world.getEntityById(k.entityId());
            scene.totem(e != null ? e.getLerpedPos(td) : k.feet(), k.height(), Math.min(1, (t - k.start()) / TOTEM_TIME));
        }

        if (!mc.options.getPerspective().isFirstPerson() && !mc.player.isInvisible()) drawCosmetics(th, td);

        overlay.render(event.matrices);
        back.render(event.matrices);
        backGlow.render(event.matrices);
        dome.render(event.matrices);
        solid.render(event.matrices);
        glow.render(event.matrices);
        xray.render(event.matrices);
    }

    private void drawCosmetics(Theme th, float td) {
        Cosmetic c = cosmetic.get();
        boolean hat, wings, halo = c == Cosmetic.Heiligenschein;
        if (c == Cosmetic.Theme) {
            hat = th.look != Theme.Look.NONE;
            wings = th.look == Theme.Look.WINGS_HAT;
        } else {
            hat = c == Cosmetic.Hut || c == Cosmetic.Fluegel_und_Hut;
            wings = c == Cosmetic.Fluegel || c == Cosmetic.Fluegel_und_Hut;
        }
        if (!hat && !wings && !halo) return;
        PlayerEntity p = mc.player;
        Vec3d base = p.getLerpedPos(td);
        double yaw = Math.toRadians(MathHelper.lerpAngleDegrees(td, p.lastBodyYaw, p.bodyYaw));
        Vec3d fwd = new Vec3d(-Math.sin(yaw), 0, Math.cos(yaw));
        Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        Vec3d headTop = new Vec3d(base.x, base.y + p.getHeight(), base.z);
        if (hat) scene.chinaHat(headTop, yaw);
        if (halo) scene.halo(headTop);
        if (wings) scene.wings(new Vec3d(base.x, base.y + p.getHeight() * 0.74, base.z).subtract(fwd.multiply(0.18)), right, fwd);
    }
}

package coconut.modules.render;

import coconut.event.EventHandler;
import coconut.event.events.render.Render3DEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.render.ShapeMode;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.entity.EntityUtils;
import coconut.util.player.PlayerUtils;
import coconut.util.render.RenderUtils;
import coconut.util.render.color.Color;
import coconut.util.render.color.SettingColor;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;

/**
 * Gemeinsamer Unterbau der beiden ESP-Module: Modus (Box oder Glow), Tracer, Reichweite,
 * Farben und das eigentliche Zeichnen.
 *
 * <p>Was angemalt wird, entscheidet allein {@link #isTargetType(Entity)} in der
 * Unterklasse - {@link PlayerESP} nimmt Spieler, {@link EntityESP} alles andere.
 */
public abstract class EspBase extends Module {
    /** Ab dieser Naehe wird die Markierung blasser - sonst verdeckt sie das Ziel direkt vor einem. */
    private static final double FADE_DISTANCE = 3.0;

    protected final SettingGroup sgGeneral = this.settings.getDefaultGroup();
    private final SettingGroup sgColors = this.settings.createGroup("Farben", false);

    public final Setting<EspBase.Mode> mode = this.sgGeneral.add(new EnumSetting.Builder<EspBase.Mode>()
        .name("mode")
        .description("Box: Kasten um die Hitbox. Glow: der Umriss leuchtet.")
        .defaultValue(EspBase.Mode.Box)
        .build());

    public final Setting<Boolean> tracers = this.sgGeneral.add(new BoolSetting.Builder()
        .name("tracers")
        .description("Linie vom Bildschirmmittelpunkt zu jedem Ziel.")
        .defaultValue(false)
        .build());

    public final Setting<Double> renderDistance = this.sgGeneral.add(new DoubleSetting.Builder()
        .name("render-distance")
        .description("Bis zu welcher Entfernung markiert wird.")
        .defaultValue(256.0)
        .min(0.0)
        .sliderMax(1024.0)
        .build());

    // ------------------------------------------------------------------ Farben

    public final Setting<ShapeMode> shapeMode = this.sgColors.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("Kanten, Flaechen oder beides.")
        .visible(() -> this.mode.get() == EspBase.Mode.Box)
        .defaultValue(ShapeMode.Both)
        .build());

    public final Setting<Double> fillOpacity = this.sgColors.add(new DoubleSetting.Builder()
        .name("fill-opacity")
        .description("Deckkraft der Flaechen.")
        .visible(() -> this.shapeMode.get() != ShapeMode.Lines && this.mode.get() == EspBase.Mode.Box)
        .defaultValue(0.3)
        .range(0.0, 1.0)
        .sliderMax(1.0)
        .build());

    public final Setting<EspBase.ESPColorMode> colorMode = this.sgColors.add(new EnumSetting.Builder<EspBase.ESPColorMode>()
        .name("color-mode")
        .description("Farbe nach Art der Entity, nach ihrem Leben oder nach der Entfernung.")
        .defaultValue(EspBase.ESPColorMode.EntityType)
        .build());

    private final Setting<SettingColor> nonLivingEntityColor = this.sgColors.add(new ColorSetting.Builder()
        .name("non-living-entity-color")
        .description("Farbe fuer Dinge ohne Leben, etwa Items auf dem Boden.")
        .defaultValue(new SettingColor(25, 25, 25))
        .visible(() -> this.colorMode.get() == EspBase.ESPColorMode.Health)
        .build());

    private final Setting<SettingColor> playersColor = this.sgColors.add(new ColorSetting.Builder()
        .name("players-color")
        .description("Farbe fuer Spieler.")
        .defaultValue(new SettingColor(255, 255, 255))
        .visible(() -> this.colorMode.get() == EspBase.ESPColorMode.EntityType)
        .build());

    private final Setting<SettingColor> animalsColor = this.sgColors.add(new ColorSetting.Builder()
        .name("animals-color")
        .description("Farbe fuer Tiere.")
        .defaultValue(new SettingColor(25, 255, 25, 255))
        .visible(() -> this.colorMode.get() == EspBase.ESPColorMode.EntityType)
        .build());

    private final Setting<SettingColor> waterAnimalsColor = this.sgColors.add(new ColorSetting.Builder()
        .name("water-animals-color")
        .description("Farbe fuer Wassertiere.")
        .defaultValue(new SettingColor(25, 25, 255, 255))
        .visible(() -> this.colorMode.get() == EspBase.ESPColorMode.EntityType)
        .build());

    private final Setting<SettingColor> monstersColor = this.sgColors.add(new ColorSetting.Builder()
        .name("monsters-color")
        .description("Farbe fuer Monster.")
        .defaultValue(new SettingColor(255, 25, 25, 255))
        .visible(() -> this.colorMode.get() == EspBase.ESPColorMode.EntityType)
        .build());

    private final Setting<SettingColor> ambientColor = this.sgColors.add(new ColorSetting.Builder()
        .name("ambient-color")
        .description("Farbe fuer Umgebungs-Mobs wie Fledermaeuse.")
        .defaultValue(new SettingColor(25, 25, 25, 255))
        .visible(() -> this.colorMode.get() == EspBase.ESPColorMode.EntityType)
        .build());

    private final Setting<SettingColor> miscColor = this.sgColors.add(new ColorSetting.Builder()
        .name("misc-color")
        .description("Farbe fuer alles andere.")
        .defaultValue(new SettingColor(175, 175, 175, 255))
        .visible(() -> this.colorMode.get() == EspBase.ESPColorMode.EntityType)
        .build());

    private final Color tracerColor = new Color();
    private final Color lineColor = new Color();
    private final Color sideColor = new Color();
    private final Color baseColor = new Color();
    private int count;

    protected EspBase(String name, String description) {
        super(Categories.Render, name, description);
    }

    /** Ist diese Entity ueberhaupt eine, die dieses Modul anmalt? */
    protected abstract boolean isTargetType(Entity entity);

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        this.count = 0;

        for (Entity entity : this.mc.world.getEntities()) {
            if (this.shouldSkip(entity)) continue;

            if (this.mode.get() == EspBase.Mode.Box) this.drawBoundingBox(event, entity);
            if (this.tracers.get()) this.drawTracer(event, entity);
            this.count++;
        }
    }

    /** Linie vom Blickmittelpunkt zur Mitte des Ziels, in dessen Farbe. */
    private void drawTracer(Render3DEvent event, Entity entity) {
        Color color = this.getColor(entity);
        if (color == null || RenderUtils.center == null) return;

        this.tracerColor.set(color);
        if (this.tracerColor.a <= 0) return;

        Box box = this.worldBox(entity, event.tickDelta);
        double x = (box.minX + box.maxX) / 2.0;
        double y = (box.minY + box.maxY) / 2.0;
        double z = (box.minZ + box.maxZ) / 2.0;

        event.renderer.line(RenderUtils.center.x, RenderUtils.center.y, RenderUtils.center.z, x, y, z, this.tracerColor);
    }

    private void drawBoundingBox(Render3DEvent event, Entity entity) {
        Color color = this.getColor(entity);
        if (color == null) return;

        this.lineColor.set(color);
        this.sideColor.set(color).a((int) (this.sideColor.a * this.fillOpacity.get()));

        Box box = this.worldBox(entity, event.tickDelta);
        event.renderer.box(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
            this.sideColor, this.lineColor, this.shapeMode.get(), 0);
    }

    /**
     * Kasten in Weltkoordinaten, fluessig zwischen zwei Ticks. Standard ist die Hitbox;
     * Unterklassen duerfen etwas anderes liefern (Display-Entities haben keine Hitbox).
     */
    protected Box worldBox(Entity entity, double tickDelta) {
        double x = MathHelper.lerp(tickDelta, entity.lastRenderX, entity.getX()) - entity.getX();
        double y = MathHelper.lerp(tickDelta, entity.lastRenderY, entity.getY()) - entity.getY();
        double z = MathHelper.lerp(tickDelta, entity.lastRenderZ, entity.getZ()) - entity.getZ();
        return entity.getBoundingBox().offset(x, y, z);
    }

    public boolean shouldSkip(Entity entity) {
        if (!this.isTargetType(entity) || entity == this.mc.player) return true;
        if (entity == this.mc.getCameraEntity() && this.mc.options.getPerspective().isFirstPerson()) return true;

        return this.mc.player.distanceTo(entity) > this.renderDistance.get();
    }

    public Color getColor(Entity entity) {
        if (!this.isTargetType(entity)) return null;

        double alpha = this.getFadeAlpha(entity);
        if (alpha == 0.0) return null;

        Color color = this.getEntityTypeColor(entity);
        return this.baseColor.set(color.r, color.g, color.b, (int) (color.a * alpha));
    }

    private double getFadeAlpha(Entity entity) {
        double dist = PlayerUtils.squaredDistanceToCamera(entity.getX(), entity.getY() + entity.getEyeHeight(entity.getPose()), entity.getZ());
        double fadeDist = FADE_DISTANCE * FADE_DISTANCE;
        double alpha = 1.0;
        if (dist <= fadeDist * fadeDist) alpha = (float) (Math.sqrt(dist) / fadeDist);

        return alpha <= 0.075 ? 0.0 : alpha;
    }

    public Color getEntityTypeColor(Entity entity) {
        if (this.colorMode.get() == EspBase.ESPColorMode.EntityType) {
            if (entity instanceof PlayerEntity player) return PlayerUtils.getPlayerColor(player, this.playersColor.get());

            return switch (entity.getType().getSpawnGroup()) {
                case CREATURE -> this.animalsColor.get();
                case WATER_AMBIENT, WATER_CREATURE, UNDERGROUND_WATER_CREATURE, AXOLOTLS -> this.waterAnimalsColor.get();
                case MONSTER -> this.monstersColor.get();
                case AMBIENT -> this.ambientColor.get();
                default -> this.miscColor.get();
            };
        }

        return this.colorMode.get() == EspBase.ESPColorMode.Health
            ? EntityUtils.getColorFromHealth(entity, this.nonLivingEntityColor.get())
            : EntityUtils.getColorFromDistance(entity);
    }

    @Override
    public String getInfoString() {
        return Integer.toString(this.count);
    }

    public boolean isGlow() {
        return this.isActive() && this.mode.get() == EspBase.Mode.Glow;
    }

    public enum ESPColorMode {
        EntityType,
        Distance,
        Health;

        @Override
        public String toString() {
            return this == EntityType ? "Entity Type" : super.toString();
        }
    }

    public enum Mode {
        Box,
        Glow
    }
}

package coconut.modules.render;

import coconut.event.EventHandler;
import coconut.event.events.render.Render2DEvent;
import coconut.event.events.world.TickEvent;
import coconut.render.Renderer2D;
import coconut.render.text.TextRenderer;
import coconut.setting.BoolSetting;
import coconut.setting.Setting;
import coconut.setting.StringSetting;
import coconut.util.render.NametagUtils;
import coconut.util.render.color.Color;
import com.mojang.math.Transformation;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Findet Dinge, die es im normalen Minecraft so nicht gibt: Server bauen eigene "Mobs"
 * (laufende Lebkuchen, Geschenke, Bosse) aus Display-Entities, Koepfen mit eigener Textur
 * oder Items mit eigenem Modell aus dem Ressourcenpaket. Fuer den Client sind das immer
 * Vanilla-Typen - erkennbar sind sie nur an diesen Merkmalen.
 *
 * <p>Ueber jedem Treffer steht, was er ist (Typ, Item, Modell, Name), und "list" schreibt
 * alle gefundenen Arten mit Anzahl in den Chat. So findet man heraus, wie die gesuchten
 * Dinger heissen, und traegt das dann bei "search" ein.
 */
public class CustomESP extends EspBase {
    /** So weit muss sich etwas bewegen, damit es als "bewegt sich" zaehlt. */
    private static final double MOVE_STEP = 0.15;
    /** So lange gilt etwas nach der letzten Bewegung noch als beweglich (Ticks). */
    private static final int MOVE_MEMORY = 60;
    /** Mindestgroesse des Kastens - Display-Entities haben gar keine Hitbox. */
    private static final double MIN_HALF = 0.2;

    private final Setting<Boolean> onlyMoving = sgGeneral.add(1, new BoolSetting.Builder()
        .name("only-moving")
        .description("Nur Dinge, die sich gerade bewegen (z. B. herumlaufende Lebkuchen). Aus: auch stillstehende Deko.")
        .defaultValue(true)
        .build());

    private final Setting<String> search = sgGeneral.add(2, new StringSetting.Builder()
        .name("search")
        .description("Nur Treffer, deren Beschriftung diesen Text enthaelt (z. B. gingerbread). Leer = alles Besondere. Mit Suchtext werden alle Entities durchsucht, auch normale Mobs mit Namen.")
        .defaultValue("")
        .build());

    private final Setting<Boolean> labels = sgGeneral.add(3, new BoolSetting.Builder()
        .name("labels")
        .description("Schrift ueber jedem Treffer: was es ist (Typ, Item, Modell, Name, Entfernung).")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> list = sgGeneral.add(4, new BoolSetting.Builder()
        .name("list")
        .description("Knopf: schreibt alle gerade gefundenen Arten mit Anzahl in den Chat.")
        .defaultValue(false)
        .onChanged(on -> {
            if (on) this.printList();
        })
        .build());

    private final Map<Integer, Motion> motion = new HashMap<>();
    private final Map<Integer, String> describeCache = new HashMap<>();
    private final Vector3d pos = new Vector3d();
    private final Color textColor = new Color(255, 255, 255);
    private final Color dimColor = new Color(170, 170, 170);
    private final Color background = new Color(0, 0, 0, 110);
    private int ticks;

    public CustomESP() {
        super("custom-esp", "Markiert Server-eigene Dinge (eigene Modelle, Koepfe, Display-Entities) und zeigt, was sie sind.");
    }

    @Override
    public void onActivate() {
        this.motion.clear();
        this.describeCache.clear();
        if (this.list.get()) this.list.set(false);
    }

    @Override
    public void onDeactivate() {
        this.motion.clear();
        this.describeCache.clear();
    }

    // ------------------------------------------------------------------ Bewegung

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (this.mc.level == null) return;
        this.ticks++;
        this.describeCache.clear();

        for (Entity entity : this.mc.level.entitiesForRendering()) {
            Vec3 p = this.visualCenter(entity, 1.0F);
            Motion m = this.motion.get(entity.getId());
            if (m == null) {
                this.motion.put(entity.getId(), new Motion(p, -MOVE_MEMORY - 1));
            } else if (m.anchor.distanceToSqr(p) > MOVE_STEP * MOVE_STEP) {
                m.anchor = p;
                m.lastMoved = this.ticks;
            }
        }

        // Verschwundene vergessen
        if (this.ticks % 100 == 0) this.motion.keySet().removeIf(id -> this.mc.level.getEntity(id) == null);
    }

    private boolean isMoving(Entity entity) {
        // Mitfahrer bewegen sich mit ihrem Traeger (Display auf unsichtbarem Mob)
        Entity root = entity.getRootVehicle();
        return this.movedRecently(entity) || (root != entity && this.movedRecently(root));
    }

    private boolean movedRecently(Entity entity) {
        Motion m = this.motion.get(entity.getId());
        return m != null && this.ticks - m.lastMoved <= MOVE_MEMORY;
    }

    // ------------------------------------------------------------------ Auswahl

    @Override
    protected boolean isTargetType(Entity entity) {
        if (entity instanceof Player) return false;

        String query = this.search.get().trim().toLowerCase(Locale.ROOT);
        if (!query.isEmpty()) {
            if (!this.describe(entity).toLowerCase(Locale.ROOT).contains(query)) return false;
        } else if (!this.isCustom(entity)) {
            return false;
        }

        return !this.onlyMoving.get() || this.isMoving(entity);
    }

    /** Sieht das nach etwas aus, das der Server selbst gebaut hat? */
    private boolean isCustom(Entity entity) {
        if (entity instanceof Display.ItemDisplay || entity instanceof Display.BlockDisplay) return true;
        // Schrift-Displays sind meist Hologramme - nur wenn sie sich bewegen (Glyphen aus dem Ressourcenpaket)
        if (entity instanceof Display.TextDisplay) return this.isMoving(entity);
        if (entity.getType() == EntityTypes.INTERACTION) return true;
        if (entity instanceof ItemEntity item) return isSpecial(item.getItem());
        if (entity instanceof ItemFrame frame) return isSpecial(frame.getItem());

        if (entity instanceof LivingEntity living) {
            for (EquipmentSlot slot : EquipmentSlot.VALUES) {
                if (isSpecial(living.getItemBySlot(slot))) return true;
            }
            // Unsichtbare Traeger mit Mitfahrern = typischer Unterbau eigener Mobs
            return living.isInvisible() && living.isVehicle();
        }

        return false;
    }

    /** Eigenes Modell, eigene Modell-Daten oder ein Kopf mit eigener Textur. */
    private static boolean isSpecial(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.has(DataComponents.CUSTOM_MODEL_DATA)) return true;
        if (stack.has(DataComponents.PROFILE)) return true;

        Identifier model = stack.get(DataComponents.ITEM_MODEL);
        Identifier normal = stack.getPrototype().get(DataComponents.ITEM_MODEL);
        return model != null && !model.equals(normal);
    }

    // ------------------------------------------------------------------ Beschreibung

    /** Kurzer Text, was das ist - fuer die Schrift, die Suche und die Chat-Liste. */
    private String describe(Entity entity) {
        return this.describeCache.computeIfAbsent(entity.getId(), id -> buildDescription(entity));
    }

    private static String buildDescription(Entity entity) {
        StringBuilder sb = new StringBuilder(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath());

        ItemStack stack = mainStack(entity);
        if (stack != null && !stack.isEmpty()) sb.append(' ').append(describe(stack));

        if (entity instanceof Display.BlockDisplay block && block.blockRenderState() != null) {
            sb.append(' ').append(BuiltInRegistries.BLOCK.getKey(block.blockRenderState().blockState().getBlock()).getPath());
        }
        if (entity instanceof Display.TextDisplay text && text.textRenderState() != null) {
            sb.append(" \"").append(shorten(text.textRenderState().text().getString())).append('"');
        }

        Component name = entity.getCustomName();
        if (name != null && !name.getString().isBlank()) sb.append(" \"").append(shorten(name.getString())).append('"');
        if (entity.isPassenger()) sb.append(" auf ").append(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getRootVehicle().getType()).getPath());

        return sb.toString();
    }

    /** Das Item, das die Entity "ist" oder sichtbar traegt. */
    private static ItemStack mainStack(Entity entity) {
        if (entity instanceof Display.ItemDisplay display) {
            return display.itemRenderState() != null ? display.itemRenderState().itemStack() : display.getSlot(0).get();
        }
        if (entity instanceof ItemEntity item) return item.getItem();
        if (entity instanceof ItemFrame frame) return frame.getItem();
        if (entity instanceof LivingEntity living) {
            ItemStack fallback = null;
            for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.CHEST}) {
                ItemStack s = living.getItemBySlot(slot);
                if (isSpecial(s)) return s;
                if (fallback == null && !s.isEmpty()) fallback = s;
            }
            return fallback;
        }
        return null;
    }

    private static String describe(ItemStack stack) {
        StringBuilder sb = new StringBuilder(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath());

        Identifier model = stack.get(DataComponents.ITEM_MODEL);
        Identifier normal = stack.getPrototype().get(DataComponents.ITEM_MODEL);
        if (model != null && !model.equals(normal)) sb.append(" model=").append(model);

        CustomModelData cmd = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        if (cmd != null) {
            if (!cmd.strings().isEmpty()) sb.append(" cmd=").append(cmd.strings().getFirst());
            else if (!cmd.floats().isEmpty()) sb.append(" cmd=").append(cmd.floats().getFirst().intValue());
            else sb.append(" cmd");
        }

        ResolvableProfile profile = stack.get(DataComponents.PROFILE);
        if (profile != null) {
            String head = profile.name().orElse("");
            sb.append(head.isEmpty() ? " kopf#" + Integer.toHexString(profile.hashCode() & 0xFFFF) : " kopf=" + head);
        }

        Component name = stack.get(DataComponents.CUSTOM_NAME);
        if (name == null) name = stack.get(DataComponents.ITEM_NAME);
        if (name != null && stack.has(DataComponents.CUSTOM_NAME)) sb.append(" \"").append(shorten(name.getString())).append('"');

        return sb.toString();
    }

    private static String shorten(String s) {
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 32 ? s.substring(0, 31) + "…" : s;
    }

    // ------------------------------------------------------------------ Kasten

    @Override
    protected AABB worldBox(Entity entity, double tickDelta) {
        if (!(entity instanceof Display display)) return super.worldBox(entity, tickDelta);

        Vec3 c = this.visualCenter(entity, (float) tickDelta);
        double half = MIN_HALF;
        Display.RenderState state = display.renderState();
        if (state != null) {
            Vector3fc scale = state.transformation().get((float) tickDelta).scale();
            double s = Math.max(Math.abs(scale.x()), Math.max(Math.abs(scale.y()), Math.abs(scale.z())));
            double size = entity instanceof Display.BlockDisplay ? 0.5 : 0.3;
            half = Mth.clamp(s * size, MIN_HALF, 4.0);
        }
        return new AABB(c.x - half, c.y - half, c.z - half, c.x + half, c.y + half, c.z + half);
    }

    /**
     * Wo das Ding wirklich zu sehen ist. Bei Display-Entities steckt die Bewegung oft nur
     * in der Transformation (Animation), der Entity-Punkt bleibt stehen.
     */
    private Vec3 visualCenter(Entity entity, float tickDelta) {
        double x = Mth.lerp(tickDelta, entity.xOld, entity.getX());
        double y = Mth.lerp(tickDelta, entity.yOld, entity.getY());
        double z = Mth.lerp(tickDelta, entity.zOld, entity.getZ());

        if (entity instanceof Display display) {
            Display.RenderState state = display.renderState();
            if (state == null) return new Vec3(x, y, z);

            Transformation t = state.transformation().get(tickDelta);
            Vector3f local = entity instanceof Display.BlockDisplay ? new Vector3f(0.5F, 0.5F, 0.5F) : new Vector3f();
            t.getMatrix().transformPosition(local);

            // Feste Displays drehen sich mit Blick der Entity (wie im Vanilla-Renderer)
            if (state.billboardConstraints() == Display.BillboardConstraints.FIXED) {
                new Quaternionf()
                    .rotateY((float) Math.toRadians(-entity.getViewYRot(tickDelta)))
                    .rotateX((float) Math.toRadians(entity.getViewXRot(tickDelta)))
                    .transform(local);
            }
            return new Vec3(x + local.x, y + local.y, z + local.z);
        }

        double h = entity.getBoundingBox().getYsize();
        return new Vec3(x, y + h / 2.0, z);
    }

    // ------------------------------------------------------------------ Schrift

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (!this.labels.get() || this.mc.level == null) return;

        for (Entity entity : this.mc.level.entitiesForRendering()) {
            if (this.shouldSkip(entity)) continue;

            AABB box = this.worldBox(entity, event.tickDelta);
            this.pos.set((box.minX + box.maxX) / 2.0, box.maxY + 0.25, (box.minZ + box.maxZ) / 2.0);
            if (!NametagUtils.to2D(this.pos, 1.0)) continue;

            String line = this.describe(entity);
            String dist = " " + Math.round(this.mc.player.distanceTo(entity)) + "m";
            TextRenderer text = TextRenderer.get();
            NametagUtils.begin(this.pos, event.drawContext);
            double w = text.getWidth(line) + text.getWidth(dist);
            double h = text.getHeight();
            Renderer2D.COLOR.begin();
            Renderer2D.COLOR.quad(-w / 2.0 - 1.0, -h - 1.0, w + 2.0, h + 2.0, this.background);
            Renderer2D.COLOR.render();
            text.beginBig(event.drawContext);
            double x = text.render(line, -w / 2.0, -h, this.textColor);
            text.render(dist, x, -h, this.dimColor);
            text.end();
            NametagUtils.end(event.drawContext);
        }
    }

    // ------------------------------------------------------------------ Liste

    private void printList() {
        if (this.mc.level == null || this.mc.player == null) {
            this.list.set(false);
            return;
        }

        // Ohne only-moving/Suche: alles Besondere zaehlen, Bewegliche markieren
        Map<String, int[]> kinds = new LinkedHashMap<>();
        for (Entity entity : this.mc.level.entitiesForRendering()) {
            if (entity instanceof Player) continue;
            boolean custom = this.isCustom(entity);
            boolean searched = !this.search.get().isBlank()
                && this.describe(entity).toLowerCase(Locale.ROOT).contains(this.search.get().trim().toLowerCase(Locale.ROOT));
            if (!custom && !searched) continue;
            if (this.mc.player.distanceTo(entity) > this.renderDistance.get()) continue;

            int[] c = kinds.computeIfAbsent(this.describe(entity), k -> new int[2]);
            c[0]++;
            if (this.isMoving(entity)) c[1]++;
        }

        if (kinds.isEmpty()) {
            this.info("Nichts Besonderes in Reichweite.");
        } else {
            this.info("%d Arten gefunden (Anzahl / davon in Bewegung):", kinds.size());
            kinds.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue()[1], a.getValue()[1]))
                .limit(30)
                .forEach(e -> this.info("%dx (%d bew.) %s", e.getValue()[0], e.getValue()[1], e.getKey()));
        }

        this.list.set(false);
    }

    private static final class Motion {
        Vec3 anchor;
        int lastMoved;

        Motion(Vec3 anchor, int lastMoved) {
            this.anchor = anchor;
            this.lastMoved = lastMoved;
        }
    }
}

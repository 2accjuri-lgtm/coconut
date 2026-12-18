package coconut.util;

import org.joml.Matrix4f;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import coconut.Coconut;
import coconut.event.events.world.TickEvent;
import coconut.mixin.MinecraftClientAccessor;
import coconut.setting.StatusEffectAmplifierMapSetting;
import coconut.util.misc.Names;
import coconut.util.render.RenderUtils;
import coconut.util.render.color.Color;
import coconut.util.world.BlockEntityIterator;
import coconut.util.world.ChunkIterator;
import it.unimi.dsi.fastutil.objects.Object2IntArrayMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;
import it.unimi.dsi.fastutil.objects.Reference2IntArrayMap;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap.Entry;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Random;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.Vec3;
import coconut.event.EventHandler;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Range;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

public class Utils {
    public static final Pattern FILE_NAME_INVALID_CHARS_PATTERN = Pattern.compile("[\\s\\\\/:*?\"<>|]");
    public static final Color WHITE = new Color(255, 255, 255);
    public static final Color ECHEST_COLOR = new Color(133, 0, 163);
    private static final Random random = new Random();
    public static boolean isReleasingTrident;
    public static boolean rendering3D = true;
    public static double frameTime;
    public static Screen screenToOpen;
    private static final ProjectionMatrixBuffer matrixBuffer = new ProjectionMatrixBuffer("coconut-projection-matrix");

    private Utils() {
    }

    public static void init() {
        Coconut.EVENTS.subscribe(Utils.class);
    }

    @EventHandler
    private static void onTick(TickEvent.Post post) {
        if (screenToOpen != null && Coconut.mc.screen == null) {
            Coconut.mc.setScreen(screenToOpen);
            screenToOpen = null;
        }
    }

    public static Iterable<ChunkAccess> chunks(boolean bl) {
        return () -> new ChunkIterator(bl);
    }

    public static Iterable<ChunkAccess> chunks() {
        return chunks(false);
    }

    public static Iterable<BlockEntity> blockEntities() {
        return BlockEntityIterator::new;
    }

    public static void getEnchantments(ItemStack itemStack, Object2IntMap<Holder<Enchantment>> object2IntMap) {
        object2IntMap.clear();
        if (!itemStack.isEmpty()) {
            for (Entry var3 : itemStack.getItem() == Items.ENCHANTED_BOOK
                ? itemStack.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY).entrySet()
                : itemStack.getEnchantments().entrySet()) {
                object2IntMap.put((Holder)var3.getKey(), var3.getIntValue());
            }
        }
    }

    public static int getEnchantmentLevel(ItemStack itemStack, ResourceKey<Enchantment> registryKey) {
        if (itemStack.isEmpty()) {
            return 0;
        }

        Object2IntArrayMap var2 = new Object2IntArrayMap();
        getEnchantments(itemStack, var2);
        return getEnchantmentLevel(var2, registryKey);
    }

    public static int getEnchantmentLevel(Object2IntMap<Holder<Enchantment>> object2IntMap, ResourceKey<Enchantment> registryKey) {
        for (Entry var3 : Object2IntMaps.fastIterable(object2IntMap)) {
            if (((Holder)var3.getKey()).is(registryKey)) {
                return var3.getIntValue();
            }
        }

        return 0;
    }

    public static boolean hasEnchantment(ItemStack itemStack, ResourceKey<Enchantment> registryKey) {
        if (itemStack.isEmpty()) {
            return false;
        }

        Object2IntArrayMap var2 = new Object2IntArrayMap();
        getEnchantments(itemStack, var2);
        return hasEnchantment(var2, registryKey);
    }

    private static boolean hasEnchantment(Object2IntMap<Holder<Enchantment>> object2IntMap, ResourceKey<Enchantment> registryKey) {
        for (Holder var3 : object2IntMap.keySet()) {
            if (var3.is(registryKey)) {
                return true;
            }
        }

        return false;
    }

    public static void unscaledProjection() {
        setOrthoProjection(Coconut.mc.getWindow().getWidth(), Coconut.mc.getWindow().getHeight(), ProjectionType.ORTHOGRAPHIC);
        rendering3D = false;
    }

    public static void scaledProjection() {
        float width = (float) (Coconut.mc.getWindow().getWidth() / Coconut.mc.getWindow().getGuiScale());
        float height = (float) (Coconut.mc.getWindow().getHeight() / Coconut.mc.getWindow().getGuiScale());
        setOrthoProjection(width, height, ProjectionType.PERSPECTIVE);
        rendering3D = true;
    }

    private static void setOrthoProjection(float width, float height, ProjectionType type) {
        Projection proj = new Projection();
        proj.setupOrtho(-10.0F, 100.0F, width, height, true);
        Matrix4f projection = proj.getMatrix(new Matrix4f());
        RenderSystem.setProjectionMatrix(matrixBuffer.getBuffer(projection), type);
        RenderUtils.projection.set(projection);
    }

    public static Color getShulkerColor(ItemStack itemStack) {
        if (itemStack.getItem() instanceof BlockItem var2) {
            Block var3 = var2.getBlock();
            if (var3 == Blocks.ENDER_CHEST) {
                return ECHEST_COLOR;
            }

            if (var3 instanceof ShulkerBoxBlock var4) {
                DyeColor var5 = var4.getColor();
                if (var5 == null) {
                    return WHITE;
                }

                int var6 = var5.getTextureDiffuseColor();
                return new Color(var6 >> 16 & 0xFF, var6 >> 8 & 0xFF, var6 & 0xFF, 255);
            }
        }

        return WHITE;
    }

    public static Reference2IntMap<MobEffect> createStatusEffectMap() {
        return new Reference2IntArrayMap<>(StatusEffectAmplifierMapSetting.EMPTY_STATUS_EFFECT_MAP);
    }

    public static String getEnchantSimpleName(Holder<Enchantment> registryEntry, int i) {
        String var2 = Names.get(registryEntry);
        return var2.length() > i ? var2.substring(0, i) : var2;
    }

    public static double squaredDistance(double d, double e, double f, double g, double h, double i) {
        double var12 = g - d;
        double var14 = h - e;
        double var16 = i - f;
        return var12 * var12 + var14 * var14 + var16 * var16;
    }

    public static double distance(double d, double e, double f, double g, double h, double i) {
        double var12 = g - d;
        double var14 = h - e;
        double var16 = i - f;
        return Math.sqrt(var12 * var12 + var14 * var14 + var16 * var16);
    }

    public static String nameToTitle(String string) {
        return Arrays.stream(string.split("-")).<CharSequence>map(StringUtils::capitalize).collect(Collectors.joining(" "));
    }

    public static String getKeyName(int i) {
        return switch (i) {
            case -1 -> "Unknown";
            case 32 -> "Space";
            case 39 -> "Apostrophe";
            case 96 -> "Grave Accent";
            case 161 -> "World 1";
            case 162 -> "World 2";
            case 256 -> "Esc";
            case 257 -> "Enter";
            case 258 -> "Tab";
            case 259 -> "Backspace";
            case 260 -> "Insert";
            case 261 -> "Delete";
            case 262 -> "Arrow Right";
            case 263 -> "Arrow Left";
            case 264 -> "Arrow Down";
            case 265 -> "Arrow Up";
            case 266 -> "Page Up";
            case 267 -> "Page Down";
            case 268 -> "Home";
            case 269 -> "End";
            case 280 -> "Caps Lock";
            case 281 -> "Scroll Lock";
            case 282 -> "Num Lock";
            case 283 -> "Print Screen";
            case 284 -> "Pause";
            case 290 -> "F1";
            case 291 -> "F2";
            case 292 -> "F3";
            case 293 -> "F4";
            case 294 -> "F5";
            case 295 -> "F6";
            case 296 -> "F7";
            case 297 -> "F8";
            case 298 -> "F9";
            case 299 -> "F10";
            case 300 -> "F11";
            case 301 -> "F12";
            case 302 -> "F13";
            case 303 -> "F14";
            case 304 -> "F15";
            case 305 -> "F16";
            case 306 -> "F17";
            case 307 -> "F18";
            case 308 -> "F19";
            case 309 -> "F20";
            case 310 -> "F21";
            case 311 -> "F22";
            case 312 -> "F23";
            case 313 -> "F24";
            case 314 -> "F25";
            case 335 -> "Numpad Enter";
            case 340 -> "Left Shift";
            case 341 -> "Left Control";
            case 342 -> "Left Alt";
            case 343 -> "Left Super";
            case 344 -> "Right Shift";
            case 345 -> "Right Control";
            case 346 -> "Right Alt";
            case 347 -> "Right Super";
            case 348 -> "Menu";
            default -> {
                String var2 = GLFW.glfwGetKeyName(i, 0);
                yield var2 == null ? "Unknown" : StringUtils.capitalize(var2);
            }
        };
    }

    public static String getButtonName(int i) {
        return switch (i) {
            case -1 -> "Unknown";
            case 0 -> "Mouse Left";
            case 1 -> "Mouse Right";
            case 2 -> "Mouse Middle";
            default -> "Mouse " + i;
        };
    }

    public static boolean canUpdate() {
        return Coconut.mc != null && Coconut.mc.level != null && Coconut.mc.player != null;
    }

    /**
     * Tippt der Spieler gerade - im Chat, auf einem Schild, in einem Buch oder am Amboss?
     *
     * <p>Dann darf nichts von selbst einen Befehl schicken: antwortet der Server mit einem
     * Menue ({@code /invsee}, {@code /ah sell}), ersetzt es den offenen Chat, und das
     * Geschriebene ist weg.
     */
    public static boolean typing() {
        Screen screen = Coconut.mc == null ? null : Coconut.mc.screen;
        return screen instanceof net.minecraft.client.gui.screens.ChatScreen
            || screen instanceof net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
            || screen instanceof net.minecraft.client.gui.screens.inventory.BookEditScreen
            || screen instanceof net.minecraft.client.gui.screens.inventory.AnvilScreen;
    }

    public static int random(int i, int j) {
        return random.nextInt(j - i) + i;
    }

    public static double random(double d, double e) {
        return d + (e - d) * random.nextDouble();
    }

    public static void leftClick() {
        int var0 = ((MinecraftClientAccessor)Coconut.mc).coconut$getAttackCooldown();
        if (var0 == 10000) {
            ((MinecraftClientAccessor)Coconut.mc).coconut$setAttackCooldown(0);
        }

        Coconut.mc.options.keyAttack.setDown(true);
        ((MinecraftClientAccessor)Coconut.mc).coconut$leftClick();
        Coconut.mc.options.keyAttack.setDown(false);
    }

    public static Color lerp(Color color, Color color2, @Range(from = 0L, to = 1L) float f) {
        return new Color((int)(color.r * (1.0F - f) + color2.r * f), (int)(color.g * (1.0F - f) + color2.g * f), (int)(color.b * (1.0F - f) + color2.b * f));
    }

    public static int parsePort(String string) {
        if (string != null && !string.isBlank() && string.contains(":")) {
            int var1;
            try {
                var1 = Integer.parseInt(string.substring(string.lastIndexOf(58) + 1, string.length() - 1));
            } catch (NumberFormatException var3) {
                var1 = -1;
            }

            return var1;
        } else {
            return -1;
        }
    }

    public static String parseAddress(String string) {
        return string != null && !string.isBlank() && string.contains(":") ? string.substring(0, string.lastIndexOf(58)) : string;
    }

    public static boolean resolveAddress(String string) {
        if (string != null && !string.isBlank()) {
            int var1 = parsePort(string);
            if (var1 == -1) {
                var1 = 25565;
            } else {
                string = parseAddress(string);
            }

            return resolveAddress(string, var1);
        } else {
            return false;
        }
    }

    public static boolean resolveAddress(String string, int i) {
        if (i > 0 && i <= 65535 && string != null && !string.isBlank()) {
            InetSocketAddress var2 = new InetSocketAddress(string, i);
            return !var2.isUnresolved();
        } else {
            return false;
        }
    }

    public static Vector3d set(Vector3d vector3d, Vec3 vec3d) {
        vector3d.x = vec3d.x;
        vector3d.y = vec3d.y;
        vector3d.z = vec3d.z;
        return vector3d;
    }

    public static Vector3d set(Vector3d vector3d, Entity entity, double d) {
        vector3d.x = Mth.lerp(d, entity.xOld, entity.getX());
        vector3d.y = Mth.lerp(d, entity.yOld, entity.getY());
        vector3d.z = Mth.lerp(d, entity.zOld, entity.getZ());
        return vector3d;
    }

}

package coconut.builder.input;

import coconut.Coconut;
import coconut.builder.gui.BuilderScreen;
import coconut.builder.restock.RestockManager;
import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.module.Modules;
import coconut.modules.builder.AutoBuilder;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

/**
 * Die beiden Builder-Tasten. Sie liegen als Einstellungen im Modul {@link AutoBuilder}
 * (in der Click-GUI belegbar) und wirken auch, wenn das Modul aus ist.
 */
public final class Keys {
    private Keys() {}

    public static void init() {
        Coconut.EVENTS.subscribe(Keys.class);
    }

    @EventHandler
    private static void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press) return;
        handle(kb -> kb.matches(event.input));
    }

    @EventHandler
    private static void onMouse(MouseClickEvent event) {
        if (event.action != KeyAction.Press) return;
        handle(kb -> kb.matches(event.input));
    }

    private static void handle(java.util.function.Predicate<Keybind> hit) {
        MinecraftClient mc = MinecraftClient.getInstance();
        AutoBuilder ab = Modules.get(AutoBuilder.class);
        if (ab == null || mc.currentScreen != null || mc.player == null) return;
        if (hit.test(ab.windowKey.get())) {
            // F3+B (Hitboxen) liegt auch auf B - dann nicht das Fenster oeffnen
            if (!InputUtil.isKeyPressed(mc.getWindow(), GLFW.GLFW_KEY_F3)) mc.setScreen(new BuilderScreen());
        } else if (hit.test(ab.chestKey.get())) {
            markLookedAt(mc);
        }
    }

    /** Anzeigename der Taste, die das Fenster oeffnet, z.B. "B". */
    public static String openKeyName() {
        AutoBuilder ab = Modules.get(AutoBuilder.class);
        return ab == null ? "B" : ab.windowKey.get().toString();
    }

    /** Anzeigename der Markier-Taste, z.B. "R". */
    public static String markRestockKeyName() {
        AutoBuilder ab = Modules.get(AutoBuilder.class);
        return ab == null ? "R" : ab.chestKey.get().toString();
    }

    /** Ist {@code keyCode} die Taste zum Oeffnen des Fensters? (dann schliesst sie es auch) */
    public static boolean isOpenKey(int keyCode) {
        AutoBuilder ab = Modules.get(AutoBuilder.class);
        if (ab == null) return false;
        Keybind kb = ab.windowKey.get();
        return kb.isSet() && kb.isKey() && kb.getValue() == keyCode;
    }

    private static void markLookedAt(MinecraftClient mc) {
        if (mc.world == null || !(mc.crosshairTarget instanceof BlockHitResult hit)
            || hit.getType() != HitResult.Type.BLOCK) {
            say(mc, "Schau auf eine Kiste, ein Fass oder eine Shulker-Kiste.");
            return;
        }
        BlockPos pos = hit.getBlockPos();
        if (!RestockManager.isContainer(mc.world.getBlockState(pos))) {
            say(mc, "Das ist keine Kiste (Kiste, Truhe mit Falle, Fass oder Shulker-Kiste).");
            return;
        }
        boolean marked = RestockManager.toggle(pos);
        say(mc, (marked ? "Kiste markiert: " : "Markierung entfernt: ") + pos.toShortString()
            + " (" + RestockManager.marks().size() + " markiert)");
    }

    private static void say(MinecraftClient mc, String msg) {
        if (mc.player != null) mc.player.sendMessage(Text.literal("[Auto Builder] " + msg), false);
    }
}

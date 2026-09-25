package coconut.util.misc.input;

import coconut.Coconut;
import coconut.mixin.KeyBindingAccessor;
import coconut.util.misc.CursorStyle;
import net.minecraft.client.option.KeyBinding;
import org.lwjgl.glfw.GLFW;

public class Input {
    private static final boolean[] keys = new boolean[512];
    private static final boolean[] buttons = new boolean[16];
    private static CursorStyle lastCursorStyle = CursorStyle.Default;

    private Input() {
    }

    public static void setKeyState(int key, boolean pressed) {
        if (key >= 0 && key < keys.length) {
            keys[key] = pressed;
        }
    }

    public static void setButtonState(int button, boolean pressed) {
        if (button >= 0 && button < buttons.length) {
            buttons[button] = pressed;
        }
    }

    public static int getKey(KeyBinding bind) {
        return ((KeyBindingAccessor)bind).coconut$getKey().getCode();
    }

    public static void setKeyState(KeyBinding bind, boolean pressed) {
        setKeyState(getKey(bind), pressed);
    }

    public static boolean isPressed(KeyBinding bind) {
        return isKeyPressed(getKey(bind)) || isButtonPressed(getKey(bind));
    }

    public static boolean isKeyPressed(int key) {
        return key != -1 && key < keys.length && keys[key];
    }

    public static boolean isButtonPressed(int button) {
        return button == -1 ? false : button < buttons.length && buttons[button];
    }

    public static void setCursorStyle(CursorStyle style) {
        if (lastCursorStyle != style) {
            GLFW.glfwSetCursor(Coconut.mc.getWindow().getHandle(), style.getGlfwCursor());
            lastCursorStyle = style;
        }
    }

    public static int getModifier(int key) {
        return switch (key) {
            case 340, 344 -> 1;
            case 341, 345 -> 2;
            case 342, 346 -> 4;
            case 343, 347 -> 8;
            default -> 0;
        };
    }
}

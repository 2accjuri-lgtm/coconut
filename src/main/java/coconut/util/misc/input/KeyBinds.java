package coconut.util.misc.input;

import coconut.Coconut;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.option.KeyBinding.Category;
import net.minecraft.client.util.InputUtil.Type;
import org.lwjgl.glfw.GLFW;

/** Tastenbelegung des Clients - taucht in den Minecraft-Steuerungsoptionen auf. */
public class KeyBinds {
    private static final Category CATEGORY = Category.create(Coconut.identifier("coconut"));

    public static final KeyBinding OPEN_GUI =
        new KeyBinding("key.coconut.open-gui", Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, CATEGORY);

    private KeyBinds() {
    }

    /** Wird vom GameOptionsMixin aufgerufen, um die Binds anzuhaengen. */
    public static KeyBinding[] apply(KeyBinding[] binds) {
        KeyBinding[] out = new KeyBinding[binds.length + 1];
        System.arraycopy(binds, 0, out, 0, binds.length);
        out[binds.length] = OPEN_GUI;
        return out;
    }
}

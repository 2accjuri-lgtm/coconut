package coconut.gui;

import coconut.util.misc.Keybind;
import net.minecraft.client.input.KeyInput;
import org.lwjgl.glfw.GLFW;

/**
 * Nimmt die naechste Taste oder Maustaste entgegen und schreibt sie in ein {@link Keybind}.
 *
 * <p>Es gibt genau eine Belegung zur Zeit, und sie laeuft ueber die Screen-Eingaben -
 * dadurch schluckt der Belegungsmodus auch ESC und schliesst die GUI nicht versehentlich.
 */
public class Binder {
    private static Keybind target;

    /**
     * Die belegte Taste schickt direkt nach ihrem Tastendruck noch ein Zeichen
     * hinterher. Das gehoert zur Belegung und darf nicht in der Suche landen.
     */
    private static boolean swallowNextChar;

    private Binder() {
    }

    public static void start(Keybind keybind) {
        target = keybind;
        swallowNextChar = false;
    }

    public static void cancel() {
        target = null;
        swallowNextChar = false;
    }

    public static boolean isBinding(Keybind keybind) {
        return target != null && target == keybind;
    }

    public static boolean isBinding() {
        return target != null;
    }

    /** true, wenn die Taste als Belegung verbraucht wurde. */
    public static boolean keyPressed(KeyInput input) {
        if (target == null) {
            // Ein anderer Tastendruck - das naechste Zeichen gehoert wieder der Suche
            swallowNextChar = false;
            return false;
        }

        if (input.key() == GLFW.GLFW_KEY_ESCAPE) target.reset();
        else if (target.canBindTo(true, input.key(), input.modifiers())) target.set(true, input.key(), input.modifiers());
        else return true;   // reine Modifiertaste: weiter warten

        target = null;
        swallowNextChar = true;
        return true;
    }

    /** true, wenn dieses Zeichen noch zur gerade gesetzten Taste gehoert. */
    public static boolean consumeChar() {
        if (!swallowNextChar) return false;

        swallowNextChar = false;
        return true;
    }

    /**
     * true, wenn der Klick als Belegung verbraucht wurde. Maustasten, die sich nicht
     * belegen lassen (links/rechts), brechen die Belegung ab, statt durchzufallen.
     */
    public static boolean mouseClicked(int button) {
        if (target == null) return false;

        if (target.canBindTo(false, button, 0)) target.set(false, button, 0);
        target = null;
        return true;
    }
}

package coconut.util.player;

import coconut.Coconut;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.util.Formatting;
import org.jetbrains.annotations.Nullable;

/**
 * Chatmeldungen des Clients: immer mit Prefix, optional mit dem Modulnamen davor.
 *
 * <pre>{@code [Coconut] [Freecam] Toggled off because you died.}</pre>
 */
public class ChatUtils {
    private static final Text PREFIX = Text.empty()
        .setStyle(Style.EMPTY.withFormatting(Formatting.GRAY))
        .append(Text.literal(Coconut.NAME).setStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x57C7A3))))
        .append(" ");

    private ChatUtils() {}

    public static void info(@Nullable String title, String message, Object... args) {
        send(title, Formatting.GRAY, message, args);
    }

    public static void warning(@Nullable String title, String message, Object... args) {
        send(title, Formatting.YELLOW, message, args);
    }

    public static void error(@Nullable String title, String message, Object... args) {
        send(title, Formatting.RED, message, args);
    }

    public static void send(@Nullable String title, Formatting color, String message, Object... args) {
        send(title, Text.literal(args.length == 0 ? message : String.format(message, args)).formatted(color));
    }

    public static void send(@Nullable String title, Text message) {
        if (Coconut.mc.world == null) return;

        MutableText line = Text.empty().append(PREFIX);
        if (title != null) line.append(titlePrefix(title));
        line.append(message);

        Coconut.mc.execute(() -> Coconut.mc.inGameHud.getChatHud().addMessage(line));
    }

    private static Text titlePrefix(String title) {
        return Text.empty()
            .setStyle(Style.EMPTY.withFormatting(Formatting.GRAY))
            .append("[")
            .append(Text.literal(title).formatted(Formatting.LIGHT_PURPLE))
            .append("] ");
    }
}

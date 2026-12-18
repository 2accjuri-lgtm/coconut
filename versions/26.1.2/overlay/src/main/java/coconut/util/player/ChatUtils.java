package coconut.util.player;

import coconut.Coconut;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.jetbrains.annotations.Nullable;

/**
 * Chatmeldungen des Clients: immer mit Prefix, optional mit dem Modulnamen davor.
 *
 * <pre>{@code [Coconut] [Freecam] Toggled off because you died.}</pre>
 */
public class ChatUtils {
    private static final Component PREFIX = Component.empty()
        .setStyle(Style.EMPTY.applyFormat(ChatFormatting.GRAY))
        .append(Component.literal(Coconut.NAME).setStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x57C7A3))))
        .append(" ");

    private ChatUtils() {}

    public static void info(@Nullable String title, String message, Object... args) {
        send(title, ChatFormatting.GRAY, message, args);
    }

    public static void warning(@Nullable String title, String message, Object... args) {
        send(title, ChatFormatting.YELLOW, message, args);
    }

    public static void error(@Nullable String title, String message, Object... args) {
        send(title, ChatFormatting.RED, message, args);
    }

    public static void send(@Nullable String title, ChatFormatting color, String message, Object... args) {
        send(title, Component.literal(args.length == 0 ? message : String.format(message, args)).withStyle(color));
    }

    public static void send(@Nullable String title, Component message) {
        if (Coconut.mc.level == null) return;

        MutableComponent line = Component.empty().append(PREFIX);
        if (title != null) line.append(titlePrefix(title));
        line.append(message);

        Coconut.mc.execute(() -> Coconut.mc.gui.getChat().addClientSystemMessage(line));
    }

    private static Component titlePrefix(String title) {
        return Component.empty()
            .setStyle(Style.EMPTY.applyFormat(ChatFormatting.GRAY))
            .append("[")
            .append(Component.literal(title).withStyle(ChatFormatting.LIGHT_PURPLE))
            .append("] ");
    }
}

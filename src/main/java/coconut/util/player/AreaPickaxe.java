package coconut.util.player;

import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;

import java.util.Locale;
import java.util.regex.Pattern;

public final class AreaPickaxe {
    private static final Pattern THREE_BY_THREE = Pattern.compile("(?<!\\d)3\\s*[x×*]\\s*3(?!\\d)", Pattern.CASE_INSENSITIVE);

    private AreaPickaxe() {}

    public static boolean matches(ItemStack stack, String extraMarker) {
        String marker = extraMarker.strip().toLowerCase(Locale.ROOT);
        if (matchesText(stack.getName().getString(), marker)) return true;
        var lore = stack.get(DataComponentTypes.LORE);
        return lore != null && lore.lines().stream().anyMatch(line -> matchesText(line.getString(), marker));
    }

    private static boolean matchesText(String text, String marker) {
        return THREE_BY_THREE.matcher(text).find() || (!marker.isEmpty() && text.toLowerCase(Locale.ROOT).contains(marker));
    }
}

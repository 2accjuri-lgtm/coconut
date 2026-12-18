package coconut.module;

import coconut.util.render.DisplayItemUtils;
import java.util.List;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Eine Kategorie der ClickGUI. Sie kann in Abschnitte unterteilt sein (Render: Esp, Player,
 * Scoreboard) - die Reihenfolge hier ist die Reihenfolge in der Liste. Module ohne
 * Abschnitt stehen davor.
 */
public class Category {
    public final String name;
    private final Item iconItem;
    private ItemStack icon;
    public final List<String> sections;

    public Category(String name, Item icon, String... sections) {
        this.name = name;
        this.iconItem = icon == null ? Items.AIR : icon;
        this.sections = List.of(sections);
    }

    /**
     * Das Symbol entsteht erst beim ersten Zeichnen: seit 26.1 sind die Item-Komponenten beim
     * Start des Clients noch nicht gebunden, ein ItemStack liesse sich da noch nicht bauen.
     */
    public ItemStack icon() {
        if (icon == null) icon = DisplayItemUtils.toStack(iconItem);
        return icon;
    }

    public Category(String name) {
        this(name, null);
    }

    /** Position eines Abschnitts in der Liste; ohne Abschnitt ganz vorne. */
    public int sectionIndex(String section) {
        return section == null ? -1 : sections.indexOf(section);
    }

    @Override
    public String toString() {
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Category c && c.name.equals(name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }
}

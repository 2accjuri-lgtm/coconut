package coconut.module;

import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;

import java.util.List;

/**
 * Eine Kategorie der ClickGUI. Sie kann in Abschnitte unterteilt sein (Render: Esp, Player,
 * Scoreboard) - die Reihenfolge hier ist die Reihenfolge in der Liste. Module ohne
 * Abschnitt stehen davor.
 */
public class Category {
    public final String name;
    public final ItemStack icon;
    public final List<String> sections;

    public Category(String name, ItemStack icon, String... sections) {
        this.name = name;
        this.icon = icon == null ? Items.AIR.getDefaultStack() : icon;
        this.sections = List.of(sections);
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

package coconut.module;

import java.util.List;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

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
        this.icon = icon == null ? Items.AIR.getDefaultInstance() : icon;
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

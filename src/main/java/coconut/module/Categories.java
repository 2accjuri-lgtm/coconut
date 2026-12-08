package coconut.module;

import net.minecraft.item.Items;

/**
 * Die Kategorien der ClickGUI. Eine neue Kategorie: hier eine Konstante anlegen
 * und in {@link #ALL} eintragen - die GUI baut ihre Spalten daraus.
 */
public class Categories {
    public static final Category Render = new Category("Render", Items.ENDER_EYE.getDefaultStack(), "Esp", "Player", "Scoreboard");
    public static final Category Combat = new Category("Combat", Items.NETHERITE_SWORD.getDefaultStack(), "Cave", "General");
    public static final Category Player = new Category("Player", Items.DIAMOND_PICKAXE.getDefaultStack());
    public static final Category Macros = new Category("Macros", Items.GOLD_INGOT.getDefaultStack());
    public static final Category Builder = new Category("Builder", Items.BRICKS.getDefaultStack());
    public static final Category Fun = new Category("Fun", Items.FIREWORK_ROCKET.getDefaultStack());

    public static final Category[] ALL = {Render, Combat, Player, Macros, Builder, Fun};
}

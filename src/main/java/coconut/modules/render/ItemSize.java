package coconut.modules.render;

import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.ItemScaleSetting;
import coconut.setting.SettingGroup;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/**
 * Stellt fuer einzelne Items ein, wie gross sie auf dem Boden dargestellt werden.
 *
 * <p>Jedes eingetragene Item hat seinen eigenen Wert; alles andere bleibt in
 * Originalgroesse. Das Item waechst von seiner Bodenposition aus, sitzt also auch
 * vergroessert noch auf dem Boden. Rein clientseitig - die Hitbox zum Aufheben
 * bleibt unveraendert.
 *
 * <p>Eingestellt wird im Editor hinter dem Setting "Items": oben suchen und
 * hinzufuegen, darunter pro Item ein Regler. Den Hook dazu liefert
 * {@code ItemEntityRendererMixin}.
 */
public class ItemSize extends Module {
    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();

    private final ItemScaleSetting items = sgGeneral.add(new ItemScaleSetting.Builder()
        .name("items")
        .description("Items mit eigener Größe auf dem Boden.")
        .range(0.1, 5.0)
        .step(0.05)
        .initial(1.0)
        .build());

    public ItemSize() {
        super(Categories.Render, "item-size", "Eigene Größe für Items auf dem Boden, pro Item einstellbar.");
    }

    /** Groesse fuer ein Item, 1 wenn es nicht eingetragen ist. */
    public float scaleFor(Item item) {
        return (float) items.valueFor(item, 1.0);
    }

    /** Fuer den Mixin: 1, solange das Modul aus ist oder das Item nicht eingetragen. */
    public static float scaleOf(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !Modules.isReady()) return 1.0F;

        ItemSize module = Modules.get(ItemSize.class);
        if (module == null || !module.isActive()) return 1.0F;

        return module.scaleFor(stack.getItem());
    }
}

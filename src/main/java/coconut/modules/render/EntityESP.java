package coconut.modules.render;

import coconut.setting.EntityTypeListSetting;
import coconut.setting.Setting;
import java.util.Set;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.player.PlayerEntity;

/**
 * Malt alles an, was kein Spieler ist - welche Typen genau, steht in der Liste
 * {@code entities}. Spieler bleiben aussen vor, dafuer gibt es {@link PlayerESP} mit
 * eigenen Farben und Modi.
 */
public class EntityESP extends EspBase {
    // Gleich hinter den Modus - so steht es in der GUI dort, wo man es sucht
    private final Setting<Set<EntityType<?>>> entities = sgGeneral.add(1, new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Welche Entities angemalt werden.")
        .defaultValue(EntityType.ITEM, EntityType.ARMOR_STAND, EntityType.ITEM_FRAME)
        .build());

    public EntityESP() {
        super("entity-esp", "Zeigt ausgewaehlte Entities durch Waende.");
    }

    @Override
    protected boolean isTargetType(Entity entity) {
        return !(entity instanceof PlayerEntity) && entities.get().contains(entity.getType());
    }

    @Override
    public String getInfoString() {
        return String.valueOf(entities.get().size());
    }
}

package coconut.modules.render;

import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;

/**
 * Zeigt unsichtbare Entities trotzdem an - und zwar richtig.
 *
 * <p>Das Sichtbarmachen passiert im {@code EntityMixin}. Dort reicht es nicht,
 * {@code isInvisibleTo} umzudrehen: der Renderer nimmt dann zwar wieder ein Modell, aber
 * das durchscheinende. Wer wirklich so aussehen soll, als haette er nie getrunken, muss
 * auch bei {@code isInvisible} ein Nein bekommen.
 *
 * <p>Ist das Modul aus, bleibt alles wie in Vanilla: andere sind weg, man selbst schimmert
 * durchscheinend. Ist es an, steht man wieder voll da.
 */
public class AntiInvis extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> showSelf = sgGeneral.add(new BoolSetting.Builder()
        .name("show-self")
        .description("Sich selbst voll zeigen, als haette man den Unsichtbarkeitstrank nicht.")
        .defaultValue(true)
        .build());

    public AntiInvis() {
        super(Categories.Render, "anti-invis", "Macht unsichtbare Spieler wieder sichtbar.");
    }

    public boolean shows(Entity entity) {
        if (!isActive()) return false;
        if (entity == mc.player) return showSelf.get();

        return entity instanceof PlayerEntity;
    }
}

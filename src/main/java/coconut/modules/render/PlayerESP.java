package coconut.modules.render;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;

/**
 * Malt Spieler durch Waende an. Alles Weitere - Modi, Farben, Reichweite - steht in
 * {@link EspBase}; hier bleibt nur die Entscheidung, wen es betrifft.
 */
public class PlayerESP extends EspBase {
    public PlayerESP() {
        super("player-esp", "Zeigt Spieler durch Waende.");
    }

    @Override
    protected boolean isTargetType(Entity entity) {
        return entity instanceof PlayerEntity;
    }
}

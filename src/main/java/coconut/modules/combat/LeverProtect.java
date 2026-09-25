package coconut.modules.combat;

import coconut.module.Categories;
import coconut.module.Module;

/**
 * Nimmt Hebeln die Hitbox - der Strahl geht durch sie hindurch, als waeren sie Luft.
 *
 * <p>Damit klickt und schlaegt man immer den Block dahinter, statt aus Versehen eine
 * Falle auszuloesen oder den Hebel abzureissen. Die Arbeit macht der
 * {@code LeverBlockMixin}, der die Umrissform leer zurueckgibt.
 */
public class LeverProtect extends Module {
    public LeverProtect() {
        super(Categories.Combat, "lever-protect", "Hebel bekommen keine Hitbox - man klickt durch sie hindurch.");
    }
}

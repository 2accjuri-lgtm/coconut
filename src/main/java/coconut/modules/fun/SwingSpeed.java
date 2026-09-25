package coconut.modules.fun;

import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;

/**
 * Aendert, wie schnell die Hand ausholt.
 *
 * <p>Rein die Animation: Vanilla braucht sechs Ticks fuer einen Schwung, und diese Zahl
 * wird hier ersetzt. Wie oft wirklich geschlagen wird, haengt am Angriffs-Cooldown der
 * Waffe und bleibt unberuehrt - schneller wedeln heisst nicht schneller treffen.
 *
 * <p>Dass der Server davon nichts mitbekommt, ist Absicht: es wird nur gezeichnet.
 */
public class SwingSpeed extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> ticks = sgGeneral.add(new IntSetting.Builder()
        .name("ticks")
        .description("Ticks pro Schwung. Vanilla sind 6 - weniger ist schneller.")
        .defaultValue(2)
        .min(1)
        .max(100)
        .sliderRange(1, 40)
        .build());

    private final Setting<Boolean> onlySelf = sgGeneral.add(new BoolSetting.Builder()
        .name("only-self")
        .description("Nur die eigene Hand, nicht die der anderen.")
        .defaultValue(true)
        .build());

    public SwingSpeed() {
        super(Categories.Fun, "swing-speed", "Aendert die Geschwindigkeit der Schlaganimation.");
    }

    /** Kommt aus dem {@code LivingEntityMixin}, sobald Vanilla die Dauer eines Schwungs braucht. */
    public int duration(int vanilla, boolean self) {
        if (onlySelf.get() && !self) return vanilla;

        return ticks.get();
    }

    @Override
    public String getInfoString() {
        return ticks.get() + " Ticks";
    }
}

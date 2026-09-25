package coconut.util.misc.text;

import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.EnumSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.render.color.SettingColor;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;

/**
 * Aussehen eines kurzen Texts, etwa eines Clan-Namens: fett, eine Farbe, ein Farbverlauf von
 * einer Farbe zur anderen oder beide Farben abwechselnd Buchstabe fuer Buchstabe.
 *
 * <p>Legt seine Einstellungen selbst in eine Gruppe; Name Protect und Fake Scoreboard nutzen
 * dieselben Bausteine, darum sehen beide gleich aus.
 */
public class TextStyleSettings {
    public enum Mode { Normal, Farbe, Farbverlauf, Abwechselnd }

    private final Setting<Boolean> bold;
    private final Setting<Mode> mode;
    private final Setting<SettingColor> color1;
    private final Setting<SettingColor> color2;

    /**
     * @param prefix vorn an jedem Einstellungsnamen, etwa {@code clan} fuer {@code clan-bold}
     * @param what   wofuer, fuer die Beschreibungen - etwa "des Clans"
     */
    public TextStyleSettings(SettingGroup group, String prefix, String what, SettingColor first, SettingColor second) {
        bold = group.add(new BoolSetting.Builder()
            .name(prefix + "-bold")
            .description("Den Text " + what + " fett schreiben.")
            .defaultValue(false)
            .build());

        mode = group.add(new EnumSetting.Builder<Mode>()
            .name(prefix + "-style")
            .description("Normal: wie er ist. Farbe: eine Farbe. Farbverlauf: von Farbe 1 zu Farbe 2. Abwechselnd: Buchstabe fuer Buchstabe Farbe 1, Farbe 2.")
            .defaultValue(Mode.Normal)
            .build());

        color1 = group.add(new ColorSetting.Builder()
            .name(prefix + "-color-1")
            .description("Farbe " + what + " - beim Verlauf die Anfangsfarbe.")
            .defaultValue(first)
            .visible(() -> mode.get() != Mode.Normal)
            .build());

        color2 = group.add(new ColorSetting.Builder()
            .name(prefix + "-color-2")
            .description("Zweite Farbe - Ende des Verlaufs oder die zweite beim Abwechseln.")
            .defaultValue(second)
            .visible(() -> mode.get() == Mode.Farbverlauf || mode.get() == Mode.Abwechselnd)
            .build());
    }

    /** Alle Werte in einem Text - aendert er sich, hat sich das Aussehen geaendert. */
    public String signature() {
        return bold.get() + "|" + mode.get() + "|" + color1.get().getPacked() + "|" + color2.get().getPacked();
    }

    /** Aendert das Aussehen ueberhaupt etwas? */
    public boolean styled() {
        return bold.get() || mode.get() != Mode.Normal;
    }

    /**
     * Das Aussehen fuer ein Zeichen: {@code index} von {@code length} sichtbaren Zeichen.
     * Was {@code base} sonst mitbringt (kursiv, unterstrichen ...), bleibt.
     */
    public Style style(Style base, int index, int length) {
        Style style = base;
        if (bold.get()) style = style.withBold(true);

        Integer rgb = color(index, length);
        return rgb == null ? style : style.withColor(rgb);
    }

    /** Fertiger Text mit einer Farbe je Zeichen - fuer Stellen, die selbst zeichnen. */
    public MutableText build(String text) {
        MutableText out = Text.empty();
        int length = text.codePointCount(0, text.length());

        int index = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            out.append(Text.literal(new String(Character.toChars(cp))).setStyle(style(Style.EMPTY, index++, length)));
            i += Character.charCount(cp);
        }
        return out;
    }

    /** Farbe des Zeichens als RGB, {@code null} fuer "nicht umfaerben". */
    private Integer color(int index, int length) {
        int a = color1.get().getPacked() & 0xFFFFFF;
        int b = color2.get().getPacked() & 0xFFFFFF;

        return switch (mode.get()) {
            case Normal -> null;
            case Farbe -> a;
            case Abwechselnd -> index % 2 == 0 ? a : b;
            case Farbverlauf -> length <= 1 ? a : mix(a, b, index / (double) (length - 1));
        };
    }

    private static int mix(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
        int g = (int) Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
        int bl = (int) Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        return (r << 16) | (g << 8) | bl;
    }
}

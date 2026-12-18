package coconut.render.text;

import coconut.render.Fonts;
import coconut.config.Config;
import coconut.util.render.color.Color;

public interface TextRenderer {
    static TextRenderer get() {
        return Config.get().customFont.get() ? Fonts.RENDERER : VanillaTextRenderer.INSTANCE;
    }

    void setAlpha(double d);

    void begin(double d, boolean bl, boolean bl2);

    default void begin(double scale) {
        this.begin(scale, false, false);
    }

    default void begin() {
        this.begin(1.0, false, false);
    }

    default void beginBig() {
        this.begin(1.0, false, true);
    }

    double getWidth(String string, int i, boolean bl);

    default double getWidth(String text, boolean shadow) {
        return this.getWidth(text, text.length(), shadow);
    }

    default double getWidth(String text) {
        return this.getWidth(text, text.length(), false);
    }

    double getHeight(boolean bl);

    default double getHeight() {
        return this.getHeight(false);
    }

    double render(String string, double d, double e, Color color, boolean bl);

    default double render(String text, double x, double y, Color color) {
        return this.render(text, x, y, color, false);
    }

    boolean isBuilding();

    void end();
}

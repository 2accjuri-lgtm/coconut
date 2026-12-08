package coconut.gui;

import coconut.Coconut;
import coconut.setting.BlockDataSetting;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.GenericSetting;
import coconut.setting.IntSetting;
import coconut.setting.ItemScaleSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.RangeSetting;
import coconut.setting.Setting;
import coconut.setting.StringSetting;
import coconut.util.misc.Keybind;
import coconut.util.misc.Range;
import coconut.util.render.color.SettingColor;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Baut zu einem Setting das passende Widget.
 *
 * <p>Neuen Settingtyp anbinden: unten eine Klasse ergaenzen und in
 * {@link #create(Setting)} eine Zeile dazu. Alles andere bleibt unveraendert.
 */
public class SettingWidgets {
    private SettingWidgets() {}

    public static SettingWidget create(Setting<?> setting) {
        // Diese Typen lassen sich in der GUI nicht sinnvoll bearbeiten
        // (roher Klassenname bzw. "{}") - lieber ganz weglassen.
        if (setting instanceof GenericSetting<?> || setting instanceof BlockDataSetting<?>) return null;
        if (setting instanceof BoolSetting s) return new Bool(s);
        if (setting instanceof IntSetting s) return new IntSlider(s);
        if (setting instanceof DoubleSetting s) return new DoubleSlider(s);
        if (setting instanceof RangeSetting s) return new RangeSlider(s);
        if (setting instanceof EnumSetting<?> s) return new EnumCycle(s);
        if (setting instanceof StringSetting s) return new Text(s);
        if (setting instanceof ColorSetting s) return new ColorPicker(s);
        if (setting instanceof KeybindSetting s) return new Bind(s);
        if (setting instanceof ItemScaleSetting s) return new ItemScaleButton(s);
        if (setting instanceof coconut.setting.WareListSetting s) return new WareButton(s);
        if (setting instanceof coconut.setting.KitSetting s) return new KitButton(s);
        if (setting instanceof coconut.setting.ActionSetting s) return new ActionButton(s);
        if (isList(setting)) return new ListButton(setting);
        return new ReadOnly(setting);
    }

    /** Alle Listen-Settings speichern ihren Wert als NbtList aus Strings - daran erkennt man sie. */
    private static boolean isList(Setting<?> setting) {
        try {
            return setting.toTag().get("value") instanceof NbtList;
        } catch (RuntimeException e) {
            // Ein Setting, das sich gerade nicht serialisieren laesst, ist jedenfalls keine Liste
            return false;
        }
    }

    /** Aktuelle Eintraege eines Listen-Settings als Strings. */
    public static List<String> entries(Setting<?> setting) {
        List<String> out = new ArrayList<>();

        if (setting.toTag().get("value") instanceof NbtList list) {
            for (NbtElement element : list) out.add(element.asString().orElse(""));
        }

        return out;
    }

    // ================================================================= Bool

    private static class Bool extends SettingWidget {
        private final BoolSetting setting;

        Bool(BoolSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            drawName(ctx, 32);
            drawSwitch(ctx, setting.get(), right());
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (button != 0 || !hovered(mx, my)) return false;
            setting.set(!setting.get());
            return true;
        }
    }

    // ================================================================= Slider

    /**
     * Regler mit Wert-Pille. Ein Klick auf die Pille macht sie zum Eingabefeld -
     * dann kann man die Zahl direkt tippen (auch negative). Der sichtbare
     * Reglerbereich schliesst immer den aktuellen Wert und den Standardwert mit
     * ein, damit ein Wert wie -60 nicht faelschlich auf 0 klemmt.
     */
    private abstract static class Slider extends SettingWidget {
        private boolean dragging;
        private boolean editing;
        private String buffer = "";
        private int pillX, pillW;

        Slider(Setting<?> setting) {
            super(setting);
        }

        protected abstract double value();

        protected abstract double sliderMin();

        protected abstract double sliderMax();

        protected abstract void setFromFraction(double fraction);

        protected abstract String label();

        /** Startinhalt des Eingabefelds. */
        protected abstract String editSeed();

        /** Uebernimmt getippten Text (mit Clamp auf die Grenzen). */
        protected abstract void applyTyped(String text);

        private int trackX() {
            return left() + 2;
        }

        private int trackWidth() {
            return width - INSET * 2 - 4;
        }

        private int trackY() {
            return y + Theme.SETTING_HEIGHT + 1;
        }

        @Override
        public int height() {
            return Theme.SETTING_HEIGHT + 12;
        }

        @Override
        public boolean hasFocus() {
            return editing;
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            String shown = editing ? buffer : label();
            drawName(ctx, Theme.textWidth(shown) + 10);

            pillW = drawPill(ctx, shown, right(), y + Theme.SETTING_HEIGHT / 2,
                editing ? Theme.ACCENT : Theme.TEXT, editing ? Theme.ACCENT_SOFT : Theme.CARD_HOVER);
            pillX = right() - pillW;
            if (editing && (System.currentTimeMillis() / 500) % 2 == 0) {
                int cx = pillX + 6 + Theme.textWidth(shown);
                Theme.rect(ctx, cx, y + Theme.SETTING_HEIGHT / 2 - 4, 1, 8, Theme.ACCENT);
            }

            double span = sliderMax() - sliderMin();
            double f = span == 0 ? 0 : MathHelper.clamp((value() - sliderMin()) / span, 0.0, 1.0);
            drawTrack(ctx, trackX(), trackY(), trackWidth(), f);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (button != 0) {
                if (editing) editing = false;
                return false;
            }
            // Klick auf die Pille -> tippen
            if (Theme.hovered(mx, my, pillX - 2, y, pillW + 4, Theme.SETTING_HEIGHT)) {
                editing = true;
                buffer = editSeed();
                return true;
            }
            if (!hovered(mx, my)) {
                editing = false;
                return false;
            }
            editing = false;
            dragging = true;
            apply(mx);
            return true;
        }

        @Override
        public void mouseDragged(double mx, double my) {
            if (dragging) apply(mx);
        }

        @Override
        public void mouseReleased(double mx, double my, int button) {
            dragging = false;
        }

        @Override
        public boolean keyPressed(KeyInput input) {
            if (!editing) return false;
            switch (input.key()) {
                case GLFW.GLFW_KEY_BACKSPACE -> {
                    if (!buffer.isEmpty()) buffer = buffer.substring(0, buffer.length() - 1);
                    return true;
                }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    commit();
                    return true;
                }
                case GLFW.GLFW_KEY_ESCAPE -> {
                    editing = false;
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        @Override
        public boolean charTyped(CharInput input) {
            if (!editing) return false;
            char c = (char) input.codepoint();
            boolean ok = (c >= '0' && c <= '9')
                || (c == '-' && buffer.isEmpty())
                || (c == '.' && !buffer.contains("."));
            if (ok && buffer.length() < 12) buffer += c;
            return true;
        }

        private void commit() {
            try {
                applyTyped(buffer.trim());
            } catch (NumberFormatException ignored) {
                // ungueltige Eingabe verwerfen
            }
            editing = false;
        }

        private void apply(double mx) {
            setFromFraction(MathHelper.clamp((mx - trackX()) / trackWidth(), 0.0, 1.0));
        }
    }

    private static class IntSlider extends Slider {
        private final IntSetting setting;

        IntSlider(IntSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override protected double value() { return setting.get(); }

        @Override protected double sliderMin() {
            int lo = Math.min(setting.sliderMin, Math.min(setting.get(), setting.getDefaultValue()));
            return Math.max(setting.min, lo);
        }

        @Override protected double sliderMax() {
            int hi = Math.max(setting.sliderMax, Math.max(setting.get(), setting.getDefaultValue()));
            return Math.min(setting.max, hi);
        }

        @Override protected String label() { return String.valueOf(setting.get()); }
        @Override protected String editSeed() { return String.valueOf(setting.get()); }

        @Override
        protected void setFromFraction(double f) {
            int v = (int) Math.round(sliderMin() + (sliderMax() - sliderMin()) * f);
            setting.set(MathHelper.clamp(v, setting.min, setting.max));
        }

        @Override
        protected void applyTyped(String text) {
            int v = (int) Math.round(Double.parseDouble(text));
            setting.set(MathHelper.clamp(v, setting.min, setting.max));
        }
    }

    private static class DoubleSlider extends Slider {
        private final DoubleSetting setting;

        DoubleSlider(DoubleSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override protected double value() { return setting.get(); }

        @Override protected double sliderMin() {
            double lo = Math.min(setting.sliderMin, Math.min(setting.get(), setting.getDefaultValue()));
            return Math.max(setting.min, lo);
        }

        @Override protected double sliderMax() {
            double hi = Math.max(setting.sliderMax, Math.max(setting.get(), setting.getDefaultValue()));
            return Math.min(setting.max, hi);
        }

        @Override protected String label() { return String.format(Locale.ROOT, "%.2f", setting.get()); }
        @Override protected String editSeed() { return String.format(Locale.ROOT, "%.2f", setting.get()); }

        @Override
        protected void setFromFraction(double f) {
            double v = sliderMin() + (sliderMax() - sliderMin()) * f;
            setting.set(MathHelper.clamp(Math.round(v * 100.0) / 100.0, setting.min, setting.max));
        }

        @Override
        protected void applyTyped(String text) {
            double v = Math.round(Double.parseDouble(text) * 100.0) / 100.0;
            setting.set(MathHelper.clamp(v, setting.min, setting.max));
        }
    }

    // ================================================================= Range

    /** Zwei Griffe auf einer Leiste; gezogen wird der, der naeher am Zeiger liegt. */
    private static class RangeSlider extends SettingWidget {
        private final RangeSetting setting;
        private int dragging = -1; // 0 = untere Grenze, 1 = obere, -1 = keine

        RangeSlider(RangeSetting setting) {
            super(setting);
            this.setting = setting;
        }

        private int trackX() {
            return left() + 2;
        }

        private int trackWidth() {
            return width - INSET * 2 - 4;
        }

        private int trackY() {
            return y + Theme.SETTING_HEIGHT + 1;
        }

        private double fraction(double value) {
            double span = setting.max - setting.min;
            return span == 0 ? 0 : MathHelper.clamp((value - setting.min) / span, 0.0, 1.0);
        }

        @Override
        public int height() {
            return Theme.SETTING_HEIGHT + 12;
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            Range range = setting.get();
            String value = range.toString();
            drawName(ctx, Theme.textWidth(value) + 8);
            drawPill(ctx, value, right(), y + Theme.SETTING_HEIGHT / 2, Theme.TEXT, Theme.CARD_HOVER);

            int tx = trackX(), ty = trackY(), tw = trackWidth();
            int lo = (int) Math.round(tw * fraction(range.min));
            int hi = (int) Math.round(tw * fraction(range.max));

            Theme.round(ctx, tx, ty, tw, 4, 2, Theme.TRACK);
            Theme.round(ctx, tx + lo, ty, Math.max(4, hi - lo), 4, 2, Theme.ACCENT);
            for (int knob : new int[] {lo, hi}) {
                Theme.circle(ctx, tx + knob, ty + 2, 4.5f, Theme.ACCENT);
                Theme.circle(ctx, tx + knob, ty + 2, 2f, Theme.onAccent());
            }
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (button != 0 || !hovered(mx, my)) return false;
            Range range = setting.get();
            double f = MathHelper.clamp((mx - trackX()) / trackWidth(), 0.0, 1.0);
            dragging = Math.abs(f - fraction(range.min)) <= Math.abs(f - fraction(range.max)) ? 0 : 1;
            apply(mx);
            return true;
        }

        @Override
        public void mouseDragged(double mx, double my) {
            if (dragging >= 0) apply(mx);
        }

        @Override
        public void mouseReleased(double mx, double my, int button) {
            dragging = -1;
        }

        private void apply(double mx) {
            double f = MathHelper.clamp((mx - trackX()) / trackWidth(), 0.0, 1.0);
            double v = setting.min + (setting.max - setting.min) * f;
            if (dragging == 0) setting.setMin(v);
            else setting.setMax(v);
        }
    }

    // ================================================================= Enum

    private static class EnumCycle extends SettingWidget {
        @SuppressWarnings("rawtypes")
        private final EnumSetting setting;

        EnumCycle(EnumSetting<?> setting) {
            super(setting);
            this.setting = setting;
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            String value = "‹  " + setting.get() + "  ›";
            drawName(ctx, Theme.textWidth(value) + 18);
            drawPill(ctx, value, right(), y + Theme.SETTING_HEIGHT / 2, Theme.ACCENT, Theme.ACCENT_SOFT);
        }

        @Override
        public String tooltip() {
            String base = super.tooltip();
            return (base == null ? "" : base + "  ·  ") + "Links: weiter, Rechts: zurück";
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean mouseClicked(double mx, double my, int button) {
            if (!hovered(mx, my) || (button != 0 && button != 1)) return false;

            Enum<?> current = (Enum<?>) setting.get();
            Object[] values = current.getDeclaringClass().getEnumConstants();
            int next = current.ordinal() + (button == 0 ? 1 : -1);
            if (next >= values.length) next = 0;
            if (next < 0) next = values.length - 1;

            setting.set(values[next]);
            return true;
        }
    }

    // ================================================================= String

    private static class Text extends SettingWidget {
        private final StringSetting setting;
        private boolean focused;
        /** Strg+A: alles markiert - Tippen, Einfuegen oder Loeschen ersetzt dann den ganzen Text. */
        private boolean allSelected;

        Text(StringSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override
        public int height() {
            return Theme.SETTING_HEIGHT + 18;
        }

        @Override
        public boolean hasFocus() {
            return focused;
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            drawName(ctx, 0);

            int bx = left(), by = y + Theme.SETTING_HEIGHT - 2, bw = width - INSET * 2, bh = 15;
            Theme.round(ctx, bx, by, bw, bh, 5, Theme.TRACK);
            if (focused) Theme.roundOutline(ctx, bx, by, bw, bh, 5, 1, Theme.ACCENT);

            String value = setting.get();
            if (focused && allSelected && !value.isEmpty()) {
                Theme.rect(ctx, bx + 4, by + 3, Math.min(bw - 8, Theme.textWidth(Theme.tail(value, bw - 12)) + 2), bh - 6, 0x553D7BFF);
            }
            boolean empty = value.isEmpty();
            String shown = Theme.tail(empty && !focused ? "…" : value, bw - 12);
            Theme.text(ctx, shown, bx + 5, by + (bh - Theme.FONT_HEIGHT) / 2 + 1, empty ? Theme.TEXT_DIM : Theme.TEXT);

            if (focused && (System.currentTimeMillis() / 500) % 2 == 0) {
                int cx = bx + 5 + (empty ? 0 : Theme.textWidth(shown)) + 1;
                Theme.rect(ctx, cx, by + 3, 1, bh - 6, Theme.ACCENT);
            }
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            focused = hovered(mx, my) && button == 0;
            allSelected = false;
            return focused;
        }

        @Override
        public boolean keyPressed(KeyInput input) {
            if (!focused) return false;

            // Strg+V / Strg+C / Strg+X / Strg+A wie in normalen Textfeldern (z. B. Webhook-Adresse einfuegen)
            if (input.isPaste()) {
                String clip = Coconut.mc.keyboard.getClipboard();
                StringBuilder text = new StringBuilder(allSelected ? "" : setting.get());
                for (char c : clip.toCharArray()) {
                    if (c < ' ' || c == 127) continue; // Zeilenumbrueche und Steuerzeichen weg
                    if (setting.filter != null && !setting.filter.filter(text.toString(), c)) continue;
                    text.append(c);
                }
                setting.set(text.toString());
                allSelected = false;
                return true;
            }
            if (input.isCopy()) {
                Coconut.mc.keyboard.setClipboard(setting.get());
                return true;
            }
            if (input.isCut()) {
                Coconut.mc.keyboard.setClipboard(setting.get());
                setting.set("");
                allSelected = false;
                return true;
            }
            if (input.isSelectAll()) {
                allSelected = true;
                return true;
            }

            if (input.key() == GLFW.GLFW_KEY_BACKSPACE || input.key() == GLFW.GLFW_KEY_DELETE) {
                String v = setting.get();
                if (allSelected || input.hasCtrl()) setting.set("");
                else if (!v.isEmpty() && input.key() == GLFW.GLFW_KEY_BACKSPACE) setting.set(v.substring(0, v.length() - 1));
                allSelected = false;
                return true;
            }

            if (input.key() == GLFW.GLFW_KEY_ENTER || input.key() == GLFW.GLFW_KEY_ESCAPE) {
                focused = false;
                return true;
            }

            return false;
        }

        @Override
        public boolean charTyped(CharInput input) {
            if (!focused) return false;

            char c = (char) input.codepoint();
            String base = allSelected ? "" : setting.get();
            if (setting.filter != null && !setting.filter.filter(base, c)) return true;

            setting.set(base + c);
            allSelected = false;
            return true;
        }
    }

    // ================================================================= Farbe

    /**
     * Vollwertige Farbwahl. Aufgeklappt gibt es eine Flaeche fuer Saettigung und
     * Helligkeit, darunter Farbton, Alpha, ein Hex-Feld und den
     * Regenbogen-Schalter. Damit ist jede Farbe einstellbar - auch Grautoene,
     * Schwarz, Weiss und halbdurchsichtige Farben.
     *
     * <p>Farbton und Saettigung liegen im Widget und werden nicht jedes Mal aus
     * dem RGB-Wert zurueckgerechnet: aus Schwarz oder Grau liessen sie sich nicht
     * wiederherstellen, die Regler wuerden beim Ziehen wegspringen.
     */
    private static class ColorPicker extends SettingWidget {
        private static final int SV_HEIGHT = 46;
        private static final int BAR_ROW = 16;
        private static final int BAR_HEIGHT = 7;
        private static final int FIELD_ROW = 20;
        private static final int FIELD_HEIGHT = 16;
        private static final int FIELD_WIDTH = 74;
        private static final int GAP = 4;

        private static final int CHECKER_LIGHT = 0xFFBFBFBF;
        private static final int CHECKER_DARK = 0xFF7A7A7A;

        private enum Drag { NONE, SV, HUE, ALPHA }

        private final ColorSetting setting;
        private boolean open;
        private Drag drag = Drag.NONE;

        private float hue, sat, val;
        private int synced = -1;

        private boolean editing;
        private String buffer = "";

        ColorPicker(ColorSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override
        public int height() {
            if (!open) return Theme.SETTING_HEIGHT;
            return Theme.SETTING_HEIGHT + SV_HEIGHT + GAP + BAR_ROW * 2 + FIELD_ROW + GAP;
        }

        @Override
        public boolean hasFocus() {
            return editing;
        }

        // -------------------------------------------------------------- Geometrie

        private int contentX() {
            return left();
        }

        private int contentWidth() {
            return width - INSET * 2;
        }

        private int svY() {
            return y + Theme.SETTING_HEIGHT;
        }

        private int hueY() {
            return svY() + SV_HEIGHT + GAP;
        }

        private int alphaY() {
            return hueY() + BAR_ROW;
        }

        private int fieldY() {
            return alphaY() + BAR_ROW;
        }

        // -------------------------------------------------------------- HSV und RGB

        /** Holt Farbton, Saettigung und Helligkeit nach, wenn sich das RGB von aussen geaendert hat. */
        private void sync() {
            SettingColor c = setting.get();
            int rgb = (c.r << 16) | (c.g << 8) | c.b;
            if (rgb == synced) return;

            float[] hsb = java.awt.Color.RGBtoHSB(c.r, c.g, c.b, null);
            if (hsb[1] > 0.001f) hue = hsb[0];
            if (hsb[2] > 0.001f) sat = hsb[1];
            val = hsb[2];
            synced = rgb;
        }

        /** Schreibt den eingestellten HSV-Wert zurueck ins Setting. */
        private void write() {
            int rgb = java.awt.Color.HSBtoRGB(hue, sat, val) & 0xFFFFFF;
            SettingColor c = setting.get();
            c.r = (rgb >> 16) & 0xFF;
            c.g = (rgb >> 8) & 0xFF;
            c.b = rgb & 0xFF;
            c.validate();
            synced = rgb;
            setting.onChanged();
        }

        private int rgb() {
            SettingColor c = setting.get();
            return (c.r << 16) | (c.g << 8) | c.b;
        }

        private static String hexOf(SettingColor c) {
            return c.a >= 255
                ? String.format(Locale.ROOT, "#%02X%02X%02X", c.r, c.g, c.b)
                : String.format(Locale.ROOT, "#%02X%02X%02X%02X", c.r, c.g, c.b, c.a);
        }

        // -------------------------------------------------------------- Render

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            sync();
            SettingColor c = setting.get();
            String hex = hexOf(c);

            drawName(ctx, Theme.textWidth(hex) + 26);

            int cy = y + Theme.SETTING_HEIGHT / 2;
            Theme.textRight(ctx, hex, right() - 20, cy - Theme.FONT_HEIGHT / 2, Theme.TEXT_DIM);
            drawSwatch(ctx, right() - 15, cy - 7, 15, 14, c);

            if (!open) return;

            drawSvArea(ctx);

            int hy = hueY() + (BAR_ROW - BAR_HEIGHT) / 2;
            drawHueBar(ctx, contentX(), hy, contentWidth(), BAR_HEIGHT);
            drawKnob(ctx, contentX() + Math.round(hue * (contentWidth() - 1)), hy + BAR_HEIGHT / 2f,
                0xFF000000 | (java.awt.Color.HSBtoRGB(hue, 1f, 1f) & 0xFFFFFF));

            int ay = alphaY() + (BAR_ROW - BAR_HEIGHT) / 2;
            drawAlphaBar(ctx, contentX(), ay, contentWidth(), BAR_HEIGHT, rgb());
            drawKnob(ctx, contentX() + Math.round(c.a / 255f * (contentWidth() - 1)), ay + BAR_HEIGHT / 2f,
                0xFF000000 | rgb());

            drawField(ctx, hex);

            int rowCenter = fieldY() + FIELD_HEIGHT / 2;
            Theme.text(ctx, "Regenbogen", contentX() + FIELD_WIDTH + 10, rowCenter - Theme.FONT_HEIGHT / 2,
                c.rainbow ? Theme.TEXT : Theme.TEXT_DIM);
            drawSwitch(ctx, c.rainbow, fullRight(), rowCenter);
        }

        /** Farbkaestchen mit Karomuster darunter, damit man den Alphakanal sieht. */
        private static void drawSwatch(DrawContext ctx, int sx, int sy, int w, int h, SettingColor c) {
            drawChecker(ctx, sx, sy, w, h);
            Theme.rect(ctx, sx, sy, w, h, (c.a & 0xFF) << 24 | (c.r << 16) | (c.g << 8) | c.b);
            Theme.outline(ctx, sx, sy, w, h, Theme.BORDER);
        }

        private static void drawChecker(DrawContext ctx, int cx, int cy, int w, int h) {
            int size = 4;
            for (int ry = 0; ry < h; ry += size) {
                for (int rx = 0; rx < w; rx += size) {
                    boolean light = ((rx / size) + (ry / size)) % 2 == 0;
                    Theme.rect(ctx, cx + rx, cy + ry, Math.min(size, w - rx), Math.min(size, h - ry),
                        light ? CHECKER_LIGHT : CHECKER_DARK);
                }
            }
        }

        /**
         * Saettigung waagrecht, Helligkeit senkrecht. Jede Spalte ist ein Verlauf
         * von der vollen Farbe nach Schwarz - das trifft die HSV-Flaeche genau und
         * kostet nur eine Handvoll Zeichenaufrufe.
         */
        private void drawSvArea(DrawContext ctx) {
            int ax = contentX(), aw = contentWidth(), ay = svY();
            int step = 3;

            for (int i = 0; i < aw; i += step) {
                float s = aw <= 1 ? 0 : (float) i / (aw - 1);
                int top = 0xFF000000 | (java.awt.Color.HSBtoRGB(hue, s, 1f) & 0xFFFFFF);
                ctx.fillGradient(ax + i, ay, ax + Math.min(i + step, aw), ay + SV_HEIGHT, top, 0xFF000000);
            }

            Theme.outline(ctx, ax, ay, aw, SV_HEIGHT, Theme.BORDER_SOFT);

            int mx = ax + Math.round(sat * (aw - 1));
            int my = ay + Math.round((1 - val) * (SV_HEIGHT - 1));
            Theme.ring(ctx, mx, my, 4.5f, 1.5f, 0xFFFFFFFF);
            Theme.ring(ctx, mx, my, 6, 1, 0x66000000);
        }

        /** Farbverlauf in schmalen Streifen - guenstig genug fuer jeden Frame. */
        private static void drawHueBar(DrawContext ctx, int bx, int by, int bw, int bh) {
            int step = 2;
            for (int i = 0; i < bw; i += step) {
                int rgb = java.awt.Color.HSBtoRGB((float) i / bw, 1f, 1f) & 0xFFFFFF;
                Theme.rect(ctx, bx + i, by, Math.min(step, bw - i), bh, 0xFF000000 | rgb);
            }
        }

        /** Von durchsichtig nach deckend, mit Karomuster dahinter. */
        private static void drawAlphaBar(DrawContext ctx, int bx, int by, int bw, int bh, int rgb) {
            drawChecker(ctx, bx, by, bw, bh);

            int step = 2;
            for (int i = 0; i < bw; i += step) {
                int a = Math.round(255f * i / Math.max(1, bw - 1));
                Theme.rect(ctx, bx + i, by, Math.min(step, bw - i), bh, (a << 24) | rgb);
            }
        }

        private static void drawKnob(DrawContext ctx, float kx, float ky, int color) {
            Theme.circle(ctx, kx, ky, 5, 0xFFFFFFFF);
            Theme.circle(ctx, kx, ky, 3.5f, color);
        }

        private void drawField(DrawContext ctx, String hex) {
            int fx = contentX(), fy = fieldY();
            Theme.round(ctx, fx, fy, FIELD_WIDTH, FIELD_HEIGHT, 5, Theme.TRACK);
            if (editing) Theme.roundOutline(ctx, fx, fy, FIELD_WIDTH, FIELD_HEIGHT, 5, 1, Theme.ACCENT);

            String shown = editing ? "#" + buffer : hex;
            int ty = fy + (FIELD_HEIGHT - Theme.FONT_HEIGHT) / 2 + 1;
            Theme.text(ctx, shown, fx + 6, ty, editing ? Theme.ACCENT : Theme.TEXT);

            if (editing && (System.currentTimeMillis() / 500) % 2 == 0) {
                Theme.rect(ctx, fx + 6 + Theme.textWidth(shown) + 1, fy + 4, 1, FIELD_HEIGHT - 8, Theme.ACCENT);
            }
        }

        @Override
        public String tooltip() {
            String base = super.tooltip();
            if (!open) return base;
            return (base == null || base.isBlank() ? "" : base + "  ·  ") + "Hex-Feld: 3, 6 oder 8 Stellen (mit Alpha)";
        }

        // -------------------------------------------------------------- Eingabe

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (Theme.hovered(mx, my, x, y, width, Theme.SETTING_HEIGHT)) {
                if (button != 0) return false;
                open = !open;
                editing = false;
                return true;
            }

            if (!open) return false;
            sync();

            if (Theme.hovered(mx, my, contentX(), svY(), contentWidth(), SV_HEIGHT)) {
                editing = false;
                if (button != 0) return false;
                drag = Drag.SV;
                applySv(mx, my);
                return true;
            }

            if (Theme.hovered(mx, my, contentX(), hueY(), contentWidth(), BAR_ROW)) {
                editing = false;
                if (button != 0) return false;
                drag = Drag.HUE;
                applyHue(mx);
                return true;
            }

            if (Theme.hovered(mx, my, contentX(), alphaY(), contentWidth(), BAR_ROW)) {
                editing = false;
                if (button != 0) return false;
                drag = Drag.ALPHA;
                applyAlpha(mx);
                return true;
            }

            if (Theme.hovered(mx, my, contentX(), fieldY(), FIELD_WIDTH, FIELD_HEIGHT)) {
                if (button != 0) return false;
                editing = true;
                buffer = hexOf(setting.get()).substring(1);
                return true;
            }

            if (Theme.hovered(mx, my, contentX() + FIELD_WIDTH, fieldY(), contentWidth() - FIELD_WIDTH, FIELD_ROW)) {
                editing = false;
                if (button != 0) return false;
                SettingColor c = setting.get();
                c.rainbow = !c.rainbow;
                setting.onChanged();
                return true;
            }

            editing = false;
            return false;
        }

        @Override
        public void mouseDragged(double mx, double my) {
            switch (drag) {
                case SV -> applySv(mx, my);
                case HUE -> applyHue(mx);
                case ALPHA -> applyAlpha(mx);
                default -> {
                }
            }
        }

        @Override
        public void mouseReleased(double mx, double my, int button) {
            drag = Drag.NONE;
        }

        @Override
        public boolean keyPressed(KeyInput input) {
            if (!editing) return false;

            switch (input.key()) {
                case GLFW.GLFW_KEY_BACKSPACE -> {
                    if (!buffer.isEmpty()) buffer = buffer.substring(0, buffer.length() - 1);
                    return true;
                }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    applyHex(buffer);
                    editing = false;
                    return true;
                }
                case GLFW.GLFW_KEY_ESCAPE -> {
                    editing = false;
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        @Override
        public boolean charTyped(CharInput input) {
            if (!editing) return false;

            char c = Character.toUpperCase((char) input.codepoint());
            boolean hexDigit = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F');
            if (hexDigit && buffer.length() < 8) buffer += c;
            return true;
        }

        private void applySv(double mx, double my) {
            sat = (float) MathHelper.clamp((mx - contentX()) / Math.max(1, contentWidth() - 1), 0.0, 1.0);
            val = 1f - (float) MathHelper.clamp((my - svY()) / Math.max(1, SV_HEIGHT - 1), 0.0, 1.0);
            write();
        }

        private void applyHue(double mx) {
            hue = (float) MathHelper.clamp((mx - contentX()) / Math.max(1, contentWidth() - 1), 0.0, 1.0);
            write();
        }

        private void applyAlpha(double mx) {
            double f = MathHelper.clamp((mx - contentX()) / Math.max(1, contentWidth() - 1), 0.0, 1.0);
            SettingColor c = setting.get();
            c.a = (int) Math.round(f * 255);
            c.validate();
            setting.onChanged();
        }

        /** Nimmt 3, 6 oder 8 Hexstellen; bei 8 ist die letzte Gruppe der Alphakanal. */
        private void applyHex(String text) {
            String s = text.trim();
            if (s.startsWith("#")) s = s.substring(1);

            int r, g, b;
            int a = setting.get().a;
            try {
                if (s.length() == 3) {
                    r = Integer.parseInt(s.substring(0, 1).repeat(2), 16);
                    g = Integer.parseInt(s.substring(1, 2).repeat(2), 16);
                    b = Integer.parseInt(s.substring(2, 3).repeat(2), 16);
                } else if (s.length() == 6 || s.length() == 8) {
                    r = Integer.parseInt(s.substring(0, 2), 16);
                    g = Integer.parseInt(s.substring(2, 4), 16);
                    b = Integer.parseInt(s.substring(4, 6), 16);
                    if (s.length() == 8) a = Integer.parseInt(s.substring(6, 8), 16);
                } else {
                    return;
                }
            } catch (NumberFormatException ignored) {
                return;
            }

            SettingColor c = setting.get();
            c.r = r;
            c.g = g;
            c.b = b;
            c.a = a;
            c.validate();

            synced = -1;
            sync();
            setting.onChanged();
        }
    }

    // ================================================================= Keybind

    private static class Bind extends SettingWidget {
        private final Setting<Keybind> setting;

        @SuppressWarnings("unchecked")
        Bind(KeybindSetting setting) {
            super(setting);
            this.setting = (Setting<Keybind>) (Setting<?>) setting;
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            boolean binding = Binder.isBinding(setting.get());
            String label = binding ? "Taste drücken…" : setting.get().toString();

            drawName(ctx, Theme.textWidth(label) + 16);
            drawPill(ctx, label, right(), y + Theme.SETTING_HEIGHT / 2,
                binding ? Theme.ACCENT : Theme.TEXT, binding ? Theme.ACCENT_SOFT : Theme.CARD_HOVER);
        }

        @Override
        public String tooltip() {
            return "Linksklick: Taste belegen · Rechtsklick: Belegung löschen";
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (!hovered(mx, my)) return false;

            if (button == 0) Binder.start(setting.get());
            else if (button == 1) setting.get().reset();

            setting.onChanged();
            return true;
        }
    }

    // ================================================================= Listen

    /** Knopf mit Zaehler, der einen Editor oeffnet. */
    private abstract static class EditorButton extends SettingWidget {
        EditorButton(Setting<?> setting) {
            super(setting);
        }

        protected abstract String summary();

        protected abstract void open();

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            String value = summary() + "  ›";
            drawName(ctx, Theme.textWidth(value) + 16);
            drawPill(ctx, value, right(), y + Theme.SETTING_HEIGHT / 2, Theme.ACCENT, Theme.ACCENT_SOFT);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (button != 0 || !hovered(mx, my)) return false;
            open();
            return true;
        }
    }

    /** Oeffnet den Editor mit einem Regler pro Item. */
    private static class ItemScaleButton extends EditorButton {
        private final ItemScaleSetting setting;

        ItemScaleButton(ItemScaleSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override
        protected String summary() {
            return setting.get().size() + " Items";
        }

        @Override
        protected void open() {
            Coconut.mc.setScreen(new ItemScaleScreen(setting, Coconut.mc.currentScreen));
        }
    }

    /** Oeffnet den Waren-Editor (Items mit Trank-Varianten und Verzauberungen). */
    private static class WareButton extends EditorButton {
        private final coconut.setting.WareListSetting setting;

        WareButton(coconut.setting.WareListSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override
        protected String summary() {
            return setting.get().size() + (setting.get().size() == 1 ? " Ware" : " Waren");
        }

        @Override
        protected void open() {
            Coconut.mc.setScreen(new WareEditScreen(setting, Coconut.mc.currentScreen));
        }
    }

    /** Oeffnet den Kit-Editor (Platz, Menge, Hoechstpreis je Teil). */
    private static class KitButton extends EditorButton {
        private final coconut.setting.KitSetting setting;

        KitButton(coconut.setting.KitSetting setting) {
            super(setting);
            this.setting = setting;
        }

        @Override
        protected String summary() {
            return setting.get().size() + (setting.get().size() == 1 ? " Teil" : " Teile");
        }

        @Override
        protected void open() {
            Coconut.mc.setScreen(new KitEditScreen(setting, Coconut.mc.currentScreen));
        }
    }

    /** Knopf ohne Wert: zeigt einen kurzen Stand und fuehrt beim Links-/Rechtsklick eine Aktion aus. */
    private static class ActionButton extends SettingWidget {
        private final coconut.setting.ActionSetting setting;

        ActionButton(coconut.setting.ActionSetting setting) {
            super(setting);
            this.setting = setting;
        }

        private String label() {
            String v = setting.summary();
            return setting.cycle() ? "‹  " + v + "  ›" : v + "  ›";
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            String value = Theme.trim(label(), width / 2 + 20);
            drawName(ctx, Theme.textWidth(value) + 18);
            drawPill(ctx, value, right(), y + Theme.SETTING_HEIGHT / 2, Theme.ACCENT, Theme.ACCENT_SOFT);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (!hovered(mx, my) || (button != 0 && button != 1)) return false;
            if (button == 1 && !setting.hasRight()) return false;
            setting.click(button);
            return true;
        }

        @Override
        public String tooltip() {
            String base = super.tooltip();
            String hint = setting.hint();
            if (hint == null || hint.isBlank()) return base;
            return (base == null ? "" : base + "  ·  ") + hint;
        }
    }

    /** Oeffnet den generischen Listeneditor. */
    private static class ListButton extends EditorButton {
        ListButton(Setting<?> setting) {
            super(setting);
        }

        @Override
        protected String summary() {
            return entries(setting).size() + " Einträge";
        }

        @Override
        protected void open() {
            Coconut.mc.setScreen(new ListEditScreen(setting, Coconut.mc.currentScreen));
        }
    }

    /** Zeigt den Wert nur an - fuer Settingtypen ohne eigenen Editor. */
    private static class ReadOnly extends SettingWidget {
        ReadOnly(Setting<?> setting) {
            super(setting);
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            Object raw = setting.get();
            String value = Theme.trim(raw == null ? "Standard" : String.valueOf(raw), width / 2);
            drawName(ctx, Theme.textWidth(value) + 8);
            Theme.textRight(ctx, value, right(), textY(), Theme.TEXT_DIM);
        }
    }
}

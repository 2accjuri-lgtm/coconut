package coconut.gui;

import coconut.setting.Setting;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;

/**
 * Zeichnet und bedient genau ein {@link Setting}.
 *
 * <p>Ein neuer Settingtyp braucht nur eine Unterklasse davon plus eine Zeile in
 * {@link SettingWidgets#create}. Die Settings selbst wissen nichts von der GUI.
 *
 * <p>Den Kartenhintergrund zeichnet die {@link SettingsView}; ein Widget zeichnet
 * nur seinen Inhalt. Alle Koordinaten sind UI-Einheiten.
 */
public abstract class SettingWidget {
    /** Innenabstand links und rechts innerhalb der Karte. */
    protected static final int INSET = 10;

    /** Kantenlaenge des kleinen Reset-Knopfes rechts in der ersten Zeile. */
    protected static final int RESET_SIZE = 13;

    /** Abstand zwischen Bedienelement und Reset-Knopf. */
    private static final int RESET_GAP = 5;

    protected final Setting<?> setting;

    /** Von der View vor dem Zeichnen gesetzt. */
    protected int x, y, width;

    protected SettingWidget(Setting<?> setting) {
        this.setting = setting;
    }

    public Setting<?> setting() {
        return setting;
    }

    public int height() {
        return Theme.SETTING_HEIGHT;
    }

    public void place(int x, int y, int width) {
        this.x = x;
        this.y = y;
        this.width = width;
    }

    public abstract void render(DrawContext ctx, int mouseX, int mouseY);

    public boolean mouseClicked(double mx, double my, int button) {
        return false;
    }

    public void mouseReleased(double mx, double my, int button) {
    }

    public void mouseDragged(double mx, double my) {
    }

    public boolean keyPressed(KeyInput input) {
        return false;
    }

    public boolean charTyped(CharInput input) {
        return false;
    }

    /** Hat das Widget gerade die Tastatur? Dann bekommt die Suche nichts. */
    public boolean hasFocus() {
        return false;
    }

    /** Zeilen ohne Setting (z.B. die Tastenbelegung) sind immer sichtbar. */
    public boolean isVisible() {
        return setting == null || setting.isVisible();
    }

    /** Text fuer den Tooltip - standardmaessig die Beschreibung des Settings. */
    public String tooltip() {
        return setting != null ? setting.description : null;
    }

    /** Tooltip an einer bestimmten Stelle - ueber dem Reset-Knopf ein eigener. */
    public String tooltipAt(double mx, double my) {
        if (canReset() && overReset(mx, my)) {
            String value = defaultLabel();
            if (!isChanged()) return "Steht auf dem Standard";
            return value == null ? "Auf Standard zurücksetzen" : "Auf Standard zurücksetzen: " + value;
        }
        return tooltip();
    }

    public boolean hovered(double mx, double my) {
        return Theme.hovered(mx, my, x, y, width, height());
    }

    protected int left() {
        return x + INSET;
    }

    /** Rechte Kante fuer die erste Zeile - der Reset-Knopf bleibt frei. */
    protected int right() {
        return x + width - INSET - (canReset() ? RESET_SIZE + RESET_GAP : 0);
    }

    /** Rechte Kante der Karte, ohne Ruecksicht auf den Reset-Knopf - fuer Zeilen darunter. */
    protected int fullRight() {
        return x + width - INSET;
    }

    // ------------------------------------------------------------------ Reset-Knopf

    /** Laesst sich dieses Widget zuruecksetzen? */
    public boolean canReset() {
        return setting != null;
    }

    /** Weicht der Wert gerade vom Standard ab? */
    public boolean isChanged() {
        return setting != null && setting.wasChanged();
    }

    /** Setzt auf den Standard zurueck. */
    public void resetValue() {
        if (setting != null) setting.reset();
    }

    /** Standardwert als kurzer Text fuer den Tooltip; {@code null} laesst ihn weg. */
    protected String defaultLabel() {
        if (setting == null || setting.getDefaultValue() == null) return null;
        String s = String.valueOf(setting.getDefaultValue());
        return s.isEmpty() || s.length() > 40 ? null : s;
    }

    protected int resetX() {
        return x + width - INSET - RESET_SIZE;
    }

    protected int resetY() {
        return y + (Theme.SETTING_HEIGHT - RESET_SIZE) / 2;
    }

    public boolean overReset(double mx, double my) {
        return canReset() && Theme.hovered(mx, my, resetX(), resetY(), RESET_SIZE, RESET_SIZE);
    }

    /** Zeichnet die View nach {@link #render} - der Knopf liegt immer ganz rechts. */
    public void drawReset(DrawContext ctx, int mouseX, int mouseY) {
        if (!canReset()) return;

        boolean changed = isChanged();
        boolean hover = changed && overReset(mouseX, mouseY);
        if (hover) Theme.round(ctx, resetX(), resetY(), RESET_SIZE, RESET_SIZE, 4, Theme.CARD_HOVER);

        Icons.reset(ctx, resetX() + RESET_SIZE / 2f, resetY() + RESET_SIZE / 2f, 10,
            hover ? Theme.ACCENT : changed ? Theme.TEXT_DIM : Theme.fade(Theme.TEXT_DIM, 0.3));
    }

    /**
     * Klick auf den Reset-Knopf? Dann zuruecksetzen und den Klick schlucken -
     * auch wenn der Wert schon auf dem Standard steht, sonst wuerde der Klick
     * die Zeile darunter treffen und etwa einen Schalter umlegen.
     */
    public boolean resetClicked(double mx, double my, int button) {
        if (button != 0 || !overReset(mx, my)) return false;
        if (isChanged()) resetValue();
        return true;
    }

    /** Name links, vertikal mittig in der ersten Zeile; {@code reserved} bleibt rechts frei. */
    protected void drawName(DrawContext ctx, String name, int reserved) {
        Theme.textTrimmed(ctx, name, left(), textY(), right() - left() - reserved, Theme.TEXT);
    }

    protected void drawName(DrawContext ctx, int reserved) {
        drawName(ctx, setting.title, reserved);
    }

    protected void drawName(DrawContext ctx) {
        drawName(ctx, 30);
    }

    /** Y-Position fuer Text in der ersten Zeile. */
    protected int textY() {
        return y + (Theme.SETTING_HEIGHT - Theme.FONT_HEIGHT) / 2;
    }

    // ------------------------------------------------------------------ gemeinsame Bauteile

    /** Kippschalter wie in iOS/Android, rechtsbuendig in der ersten Zeile. */
    protected void drawSwitch(DrawContext ctx, boolean on, int rightEdge) {
        drawSwitch(ctx, on, rightEdge, y + Theme.SETTING_HEIGHT / 2);
    }

    /** Wie oben, aber auf einer beliebigen Zeile. */
    protected void drawSwitch(DrawContext ctx, boolean on, int rightEdge, int centerY) {
        int w = 22, h = 12;
        int sx = rightEdge - w;
        int sy = centerY - h / 2;

        Theme.round(ctx, sx, sy, w, h, h / 2f, on ? Theme.ACCENT : Theme.TRACK);
        float knobX = on ? sx + w - h / 2f : sx + h / 2f;
        Theme.circle(ctx, knobX, sy + h / 2f, h / 2f - 2, on ? Theme.onAccent() : Theme.TEXT_DIM);
    }

    /** Waagrechte Leiste mit Fuellung und rundem Griff. */
    protected static void drawTrack(DrawContext ctx, int tx, int ty, int tw, double fraction) {
        int filled = (int) Math.round(tw * Math.max(0, Math.min(1, fraction)));
        Theme.round(ctx, tx, ty, tw, 4, 2, Theme.TRACK);
        if (filled > 0) Theme.round(ctx, tx, ty, Math.max(4, filled), 4, 2, Theme.ACCENT);
        Theme.circle(ctx, tx + filled, ty + 2, 4.5f, Theme.ACCENT);
        Theme.circle(ctx, tx + filled, ty + 2, 2f, Theme.onAccent());
    }

    /** Kleine abgerundete Marke mit Text, rechtsbuendig. Liefert ihre Breite. */
    protected static int drawPill(DrawContext ctx, String text, int rightEdge, int centerY, int textColor, int fill) {
        int w = Theme.textWidth(text) + 12;
        int h = 13;
        int px = rightEdge - w;
        int py = centerY - h / 2;
        Theme.round(ctx, px, py, w, h, h / 2f, fill);
        Theme.text(ctx, text, px + 6, py + (h - Theme.FONT_HEIGHT) / 2 + 1, textColor);
        return w;
    }
}

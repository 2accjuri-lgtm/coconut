package coconut.gui;

import coconut.config.Config;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.text.Text;
import org.joml.Matrix3x2fStack;

/**
 * Grundlage aller Coconut-Screens: kuemmert sich um die GUI-Groesse.
 *
 * <p>Gezeichnet wird in UI-Einheiten. Der Screen skaliert die Matrix mit der
 * eingestellten GUI-Groesse und rechnet die Mauskoordinaten zurueck, bevor sie
 * an {@link #onClick} und Co. gehen - Unterklassen muessen sich um die
 * Skalierung also nie kuemmern. Passt das Fenster bei der gewuenschten Groesse
 * nicht auf den Bildschirm, wird automatisch verkleinert.
 */
public abstract class CoconutScreen extends Screen {
    private float scale = 1.0F;

    protected CoconutScreen(Text title) {
        super(title);
    }

    /** Breite und Hoehe, die das Fenster in UI-Einheiten gern haette. */
    protected abstract int preferredWidth();

    protected abstract int preferredHeight();

    /** Verfuegbare Flaeche in UI-Einheiten. */
    protected int uiWidth() {
        return (int) (width / scale);
    }

    protected int uiHeight() {
        return (int) (height / scale);
    }

    protected float scale() {
        return scale;
    }

    private void updateScale() {
        Theme.refresh();
        float wanted = (float) (double) Config.get().guiScale.get();
        float fitX = (width - 16) / (float) Math.max(1, preferredWidth());
        float fitY = (height - 16) / (float) Math.max(1, preferredHeight());
        scale = Math.max(0.35F, Math.min(wanted, Math.min(fitX, fitY)));
    }

    // ------------------------------------------------------------------ Render

    @Override
    public final void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        updateScale();
        super.render(ctx, mouseX, mouseY, delta);

        Matrix3x2fStack m = ctx.getMatrices();
        m.pushMatrix();
        m.scale(scale, scale);
        renderUi(ctx, (int) (mouseX / scale), (int) (mouseY / scale), delta);
        m.popMatrix();
    }

    protected abstract void renderUi(DrawContext ctx, int mouseX, int mouseY, float delta);

    @Override
    public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
        if (Config.get().guiBlur.get() || client == null || client.world == null) {
            super.renderBackground(ctx, mouseX, mouseY, delta);
        } else {
            renderInGameBackground(ctx);
        }
    }

    // ------------------------------------------------------------------ Eingabe

    protected boolean onClick(double mx, double my, int button) {
        return false;
    }

    protected void onRelease(double mx, double my, int button) {
    }

    protected void onDrag(double mx, double my) {
    }

    protected boolean onScroll(double mx, double my, double amount) {
        return false;
    }

    protected boolean onKey(KeyInput input) {
        return false;
    }

    protected boolean onChar(CharInput input) {
        return false;
    }

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        updateScale();
        if (onClick(click.x() / scale, click.y() / scale, click.button())) return true;
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseReleased(Click click) {
        onRelease(click.x() / scale, click.y() / scale, click.button());
        return super.mouseReleased(click);
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        onDrag(click.x() / scale, click.y() / scale);
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (onScroll(mouseX / scale, mouseY / scale, vertical)) return true;
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        if (onKey(input)) return true;
        return super.keyPressed(input);
    }

    @Override
    public boolean charTyped(CharInput input) {
        if (onChar(input)) return true;
        return super.charTyped(input);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}

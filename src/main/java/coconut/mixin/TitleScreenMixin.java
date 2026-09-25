package coconut.mixin;

import coconut.Coconut;
import coconut.gui.ClickGuiScreen;
import coconut.license.LicenseManager;
import coconut.license.LicenseScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Setzt einen Knopf ins Hauptmenue, der die GUI oeffnet.
 *
 * <p>Der Knopf kommt unter die breite Reihe aus Einzelspieler, Mehrspieler und Realms.
 * Gesucht wird dafuer der unterste breite Knopf, statt feste Koordinaten zu raten - die
 * Reihe wandert je nach Fenstergroesse und Ausgabe.
 *
 * <p>Alles, was darunter liegt, rueckt eine Zeile nach unten. Ohne das schoebe sich der
 * neue Knopf ueber Optionen und Beenden - die sind schmaler und zaehlen nicht zur Reihe,
 * stehen aber direkt darunter.
 *
 * <p>Wird es dafuer zu eng oder findet sich keine Reihe, landet der Knopf oben links.
 * Lieber an ungewohnter Stelle als gar nicht.
 */
@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin extends Screen {
    private static final int ROW = 24;

    protected TitleScreenMixin(Text title) {
        super(title);
    }

    /** Ohne Lizenz fuehrt der Knopf zur Aktivierung, mit Lizenz in die GUI. */
    @Unique
    private void open() {
        if (LicenseManager.unlocked()) this.client.setScreen(new ClickGuiScreen(this));
        else this.client.setScreen(new LicenseScreen(this, Coconut::startFeatures));
    }

    /** Steht das Widget in der mittleren Spalte des Menues? */
    private static boolean inColumn(ClickableWidget widget, int rowX, int rowWidth) {
        int center = widget.getX() + widget.getWidth() / 2;

        return center >= rowX && center <= rowX + rowWidth;
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void coconut$addButton(CallbackInfo ci) {
        int rowX = this.width / 2 - 100;
        int rowWidth = 200;
        int rowY = -1;
        int lowest = 0;

        for (var element : this.children()) {
            if (!(element instanceof ClickableWidget widget)) continue;

            // Zur Reihe zaehlt nur, was breit und mittig ist
            if (widget.getWidth() < 150) continue;
            if (Math.abs(widget.getX() + widget.getWidth() / 2 - this.width / 2) > 4) continue;

            if (widget.getY() > rowY) {
                rowX = widget.getX();
                rowWidth = widget.getWidth();
                rowY = widget.getY();
            }
        }

        // Nur die mittlere Spalte zaehlt: die Knoepfe in den Ecken bleiben, wo sie sind,
        // und wuerden die Platzfrage sonst immer verneinen
        for (var element : this.children()) {
            if (element instanceof ClickableWidget widget && inColumn(widget, rowX, rowWidth)) {
                lowest = Math.max(lowest, widget.getY() + widget.getHeight());
            }
        }

        int x = rowX;
        int y = 8;

        if (rowY >= 0 && lowest + ROW <= this.height - 4) {
            y = rowY + ROW;

            for (var element : this.children()) {
                if (element instanceof ClickableWidget widget && widget.getY() >= y && inColumn(widget, rowX, rowWidth)) {
                    widget.setY(widget.getY() + ROW);
                }
            }
        }

        boolean unlocked = LicenseManager.unlocked();
        Text label = Text.literal(unlocked ? Coconut.NAME : Coconut.NAME + " aktivieren");

        this.addDrawableChild(ButtonWidget.builder(label, button -> open())
            .dimensions(x, y, rowWidth, 20)
            .build());

    }
}

package coconut.license;

import coconut.Coconut;
import coconut.gui.CoconutScreen;
import coconut.gui.Theme;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/**
 * Eingabe des Lizenzschluessels, im Stil der uebrigen Oberflaeche.
 *
 * <p>Bewusst schlicht: ein Feld, ein Knopf, eine Zeile Rueckmeldung. Der Bildschirm
 * entscheidet nichts selbst - er reicht die Eingabe an den {@link LicenseManager} und
 * zeigt, was zurueckkommt. Waehrend die Anfrage laeuft, bleibt er bedienbar, weil sie auf
 * einem Nebenlaeufer liegt; das Ergebnis wird auf den Render-Faden zurueckgeholt.
 */
public class LicenseScreen extends CoconutScreen {
    private static final int WINDOW_W = 320;
    private static final int WINDOW_H = 150;
    private static final int PAD = 14;
    private static final int FIELD_H = 22;
    private static final int BUTTON_H = 22;

    private final Screen parent;
    private final Runnable onUnlocked;

    private String key = "";
    private boolean fieldFocused = true;
    private boolean busy;
    private String status;
    private int statusColor;

    public LicenseScreen(Screen parent, Runnable onUnlocked) {
        super(Text.literal(Coconut.NAME));
        this.parent = parent;
        this.onUnlocked = onUnlocked;

        LicenseResult current = LicenseManager.result();
        this.status = current.message().isBlank() ? "Bitte Lizenzschluessel eingeben." : current.message();
        this.statusColor = current.state() == LicenseState.ERROR || current.state() == LicenseState.INVALID
            ? Theme.DANGER : Theme.TEXT_DIM;
    }

    @Override
    protected int preferredWidth() {
        return WINDOW_W;
    }

    @Override
    protected int preferredHeight() {
        return WINDOW_H;
    }

    // ------------------------------------------------------------------ Zeichnen

    @Override
    protected void renderUi(DrawContext ctx, int mouseX, int mouseY, float delta) {
        Theme.refresh();

        int x = (uiWidth() - WINDOW_W) / 2;
        int y = (uiHeight() - WINDOW_H) / 2;

        Theme.card(ctx, x, y, WINDOW_W, WINDOW_H, Theme.WINDOW_RADIUS, Theme.WINDOW, Theme.BORDER);

        Theme.text(ctx, Coconut.NAME + " aktivieren", x + PAD, y + PAD, Theme.TEXT);
        Theme.text(ctx, "Lizenzschluessel", x + PAD, y + PAD + 20, Theme.TEXT_DIM);

        // Eingabefeld
        int fieldY = y + PAD + 32;
        int fieldW = WINDOW_W - PAD * 2;
        Theme.card(ctx, x + PAD, fieldY, fieldW, FIELD_H, 5,
            Theme.SURFACE, fieldFocused ? Theme.ACCENT : Theme.BORDER_SOFT);

        String shown = Theme.tail(key.isEmpty() && !fieldFocused ? "XXXXX-XXXXX-XXXXX-XXXXX" : key, fieldW - 14);
        int textColor = key.isEmpty() && !fieldFocused ? Theme.TEXT_DIM : Theme.TEXT;
        Theme.textCentered(ctx, shown + (fieldFocused && blink() ? "_" : ""), x + PAD + 7, fieldY, FIELD_H, textColor);

        // Knopf
        int buttonY = fieldY + FIELD_H + 12;
        boolean hovered = !busy && Theme.hovered(mouseX, mouseY, x + PAD, buttonY, fieldW, BUTTON_H);
        int fill = busy ? Theme.CARD : hovered ? Theme.ACCENT : Theme.ACCENT_SOFT;
        Theme.round(ctx, x + PAD, buttonY, fieldW, BUTTON_H, 5, fill);
        Theme.textMiddle(ctx, busy ? "Aktiviere ..." : "Aktivieren", x + WINDOW_W / 2,
            buttonY + (BUTTON_H - Theme.FONT_HEIGHT) / 2, busy ? Theme.TEXT_DIM : Theme.onAccent());

        // Rueckmeldung, notfalls zweizeilig - Fehlersaetze sind laenger als das Fenster
        int maxWidth = WINDOW_W - PAD * 2;
        int statusY = buttonY + BUTTON_H + 12;

        if (Theme.textWidth(status) <= maxWidth) {
            Theme.text(ctx, status, x + PAD, statusY, statusColor);
        } else {
            int split = wrapPoint(status, maxWidth);
            Theme.text(ctx, status.substring(0, split).trim(), x + PAD, statusY, statusColor);
            Theme.text(ctx, Theme.trim(status.substring(split).trim(), maxWidth), x + PAD, statusY + 10, statusColor);
        }
    }

    /** Letztes Leerzeichen, das noch in die Zeile passt. */
    private static int wrapPoint(String text, int maxWidth) {
        int best = text.length();

        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != ' ') continue;
            if (Theme.textWidth(text.substring(0, i)) > maxWidth) return best;
            best = i;
        }

        return best;
    }

    private boolean blink() {
        return System.currentTimeMillis() % 1000 < 500;
    }

    // ------------------------------------------------------------------ Eingabe

    @Override
    protected boolean onClick(double mx, double my, int button) {
        int x = (uiWidth() - WINDOW_W) / 2;
        int y = (uiHeight() - WINDOW_H) / 2;
        int fieldY = y + PAD + 32;
        int fieldW = WINDOW_W - PAD * 2;
        int buttonY = fieldY + FIELD_H + 12;

        if (Theme.hovered(mx, my, x + PAD, fieldY, fieldW, FIELD_H)) {
            fieldFocused = true;
            return true;
        }

        if (Theme.hovered(mx, my, x + PAD, buttonY, fieldW, BUTTON_H)) {
            activate();
            return true;
        }

        fieldFocused = false;
        return false;
    }

    @Override
    protected boolean onChar(CharInput input) {
        if (!fieldFocused || busy) return false;

        char c = input.codepoint() > 0xFFFF ? 0 : (char) input.codepoint();
        if (c == 0 || Character.isISOControl(c) || key.length() >= 64) return false;

        key += c;
        return true;
    }

    @Override
    protected boolean onKey(KeyInput input) {
        if (busy) return false;

        return switch (input.key()) {
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (fieldFocused && !key.isEmpty()) key = key.substring(0, key.length() - 1);
                yield fieldFocused;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                activate();
                yield true;
            }
            case GLFW.GLFW_KEY_V -> {
                // Schluessel werden praktisch immer eingefuegt, nicht getippt
                if (!fieldFocused || (input.modifiers() & GLFW.GLFW_MOD_CONTROL) == 0) yield false;

                String clip = client == null ? null : client.keyboard.getClipboard();
                if (clip != null && !clip.isBlank()) {
                    key = (key + clip.trim());
                    if (key.length() > 64) key = key.substring(0, 64);
                }
                yield true;
            }
            default -> false;
        };
    }

    // ------------------------------------------------------------------ Ablauf

    private void activate() {
        if (busy) return;

        if (key.isBlank()) {
            show(LicenseResult.of(LicenseState.NEEDS_ACTIVATION, "Bitte einen Lizenzschluessel eingeben."));
            return;
        }

        busy = true;
        show(LicenseResult.of(LicenseState.ACTIVATING, "Aktiviere ..."));

        // Die Anfrage laeuft nebenlaeufig; die Antwort muss zurueck auf den Render-Faden
        LicenseManager.activate(key, value -> {
            if (client == null) return;

            client.execute(() -> {
                busy = false;
                show(value);

                if (value.unlocked()) {
                    key = "";
                    if (onUnlocked != null) onUnlocked.run();
                    close();
                }
            });
        });
    }

    private void show(LicenseResult value) {
        status = value.message();
        statusColor = switch (value.state()) {
            case VALID, OFFLINE_VALID -> Theme.ACCENT;
            case INVALID, EXPIRED, ERROR -> Theme.DANGER;
            default -> Theme.TEXT_DIM;
        };
    }

    @Override
    public void close() {
        if (client != null && parent != null) client.setScreen(parent);
        else super.close();
    }
}

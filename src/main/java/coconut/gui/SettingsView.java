package coconut.gui;

import coconut.setting.SettingGroup;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.util.math.MathHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Scrollbare Liste von Settings, nach Abschnitten gruppiert, jedes Setting als
 * eigene Karte.
 *
 * <p>{@link #render} legt einmal pro Frame alle Positionen fest; Klicks,
 * Tooltips und Tastatur benutzen danach dieselben Koordinaten.
 */
public class SettingsView {
    /**
     * Ein Abschnitt der Liste. Haengt eine {@link SettingGroup} daran, laesst sich der
     * Abschnitt zuklappen - der Zustand steht in der Gruppe und wird mitgespeichert.
     */
    public record Section(String title, List<SettingWidget> widgets, SettingGroup group) {
        public Section(String title, List<SettingWidget> widgets) {
            this(title, widgets, null);
        }

        boolean expanded() {
            return group == null || group.sectionExpanded;
        }

        void toggle() {
            if (group != null) group.sectionExpanded = !group.sectionExpanded;
        }
    }

    /** Kopfzeilen, die sich anklicken lassen - pro Frame neu gesammelt. */
    private record Header(Section section, int y) {}

    private static final int SECTION_TITLE = 16;
    private static final int GAP = 4;
    private static final int SECTION_GAP = 10;

    private final List<Section> sections;

    private int x, y, width, height;
    private int contentHeight;
    private int scroll;
    private final List<SettingWidget> placed = new ArrayList<>();
    private final List<Header> headers = new ArrayList<>();

    public SettingsView(List<Section> sections) {
        this.sections = sections;
    }

    private boolean inside(double mx, double my) {
        return Theme.hovered(mx, my, x, y, width, height);
    }

    // ------------------------------------------------------------------ Render

    public void render(DrawContext ctx, int x, int y, int width, int height, int mouseX, int mouseY) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;

        int cardWidth = width - 8;

        // Hoehe zuerst, damit der Scrollwert gueltig ist
        int total = 0;
        for (Section section : sections) {
            int visible = visibleCount(section);
            if (visible == 0) continue;
            if (total > 0) total += SECTION_GAP;
            if (section.title() != null) total += SECTION_TITLE;
            if (!section.expanded()) continue;

            for (SettingWidget widget : section.widgets()) {
                if (widget.isVisible()) total += widget.height() + GAP;
            }
        }
        contentHeight = total;
        scroll = MathHelper.clamp(scroll, 0, Math.max(0, contentHeight - height));

        placed.clear();
        headers.clear();
        ctx.enableScissor(x, y, x + width, y + height);

        int cy = y - scroll;
        boolean first = true;
        for (Section section : sections) {
            if (visibleCount(section) == 0) continue;
            if (!first) cy += SECTION_GAP;
            first = false;

            if (section.title() != null) {
                boolean clickable = section.group() != null;
                boolean hover = clickable && inside(mouseX, mouseY) && Theme.hovered(mouseX, mouseY, x, cy, cardWidth, SECTION_TITLE);
                int color = hover ? Theme.TEXT : Theme.TEXT_DIM;

                int textX = x + 4;
                if (clickable) {
                    Icons.chevron(ctx, x + 8, cy + 8, 7, section.expanded(), color);
                    textX = x + 15;
                    headers.add(new Header(section, cy));
                }

                Theme.text(ctx, section.title().toUpperCase(), textX, cy + 4, color);
                cy += SECTION_TITLE;
            }

            if (!section.expanded()) continue;

            for (SettingWidget widget : section.widgets()) {
                if (!widget.isVisible()) continue;

                int h = widget.height();
                widget.place(x, cy, cardWidth);

                if (cy + h >= y && cy <= y + height) {
                    boolean hover = inside(mouseX, mouseY) && widget.hovered(mouseX, mouseY);
                    Theme.card(ctx, x, cy, cardWidth, h, Theme.RADIUS,
                        hover ? Theme.CARD_HOVER : Theme.CARD, widget.hasFocus() ? Theme.ACCENT : Theme.BORDER_SOFT);
                    widget.render(ctx, mouseX, mouseY);
                    widget.drawReset(ctx, mouseX, mouseY);
                    placed.add(widget);
                }

                cy += h + GAP;
            }
        }

        ctx.disableScissor();

        if (contentHeight > height) {
            int bar = Math.max(16, height * height / contentHeight);
            int barY = y + (height - bar) * scroll / Math.max(1, contentHeight - height);
            Theme.round(ctx, x + width - 3, barY, 3, bar, 1.5f, Theme.BORDER);
        }
    }

    private static int visibleCount(Section section) {
        int n = 0;
        for (SettingWidget widget : section.widgets()) {
            if (widget.isVisible()) n++;
        }
        return n;
    }

    public String tooltip(int mouseX, int mouseY) {
        if (!inside(mouseX, mouseY)) return null;
        for (SettingWidget widget : placed) {
            if (widget.hovered(mouseX, mouseY)) return widget.tooltipAt(mouseX, mouseY);
        }
        return null;
    }

    // ------------------------------------------------------------------ Eingabe

    public boolean mouseClicked(double mx, double my, int button) {
        boolean inView = inside(mx, my);
        boolean handled = false;

        if (inView && button == 0) {
            for (Header header : headers) {
                if (!Theme.hovered(mx, my, x, header.y(), width - 8, SECTION_TITLE)) continue;

                header.section().toggle();
                return true;
            }
        }

        for (SettingWidget widget : placed) {
            // Auch ausserhalb klicken, damit Textfelder den Fokus verlieren
            if (!inView && !widget.hasFocus()) continue;
            // Der Reset-Knopf liegt ueber der Zeile und geht vor
            if (inView && widget.resetClicked(mx, my, button)) {
                handled = true;
                continue;
            }
            if (widget.mouseClicked(mx, my, button) && inView) handled = true;
        }

        return handled;
    }

    public void mouseReleased(double mx, double my, int button) {
        for (Section section : sections) {
            for (SettingWidget widget : section.widgets()) widget.mouseReleased(mx, my, button);
        }
    }

    public void mouseDragged(double mx, double my) {
        for (SettingWidget widget : placed) widget.mouseDragged(mx, my);
    }

    public boolean mouseScrolled(double mx, double my, double amount) {
        if (!inside(mx, my)) return false;
        scroll = MathHelper.clamp(scroll - (int) (amount * 18), 0, Math.max(0, contentHeight - height));
        return true;
    }

    public boolean keyPressed(KeyInput input) {
        for (SettingWidget widget : placed) {
            if (widget.keyPressed(input)) return true;
        }
        return false;
    }

    public boolean charTyped(CharInput input) {
        for (SettingWidget widget : placed) {
            if (widget.charTyped(input)) return true;
        }
        return false;
    }

    public boolean hasFocus() {
        for (SettingWidget widget : placed) {
            if (widget.hasFocus()) return true;
        }
        return false;
    }
}

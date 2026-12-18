package coconut.gui;

import coconut.util.render.DisplayItemUtils;
import coconut.setting.ItemScaleSetting;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Editor fuer {@link ItemScaleSetting}: oben ein Suchfeld, ueber das Items
 * hinzugefuegt werden, darunter jedes eingetragene Item mit einem eigenen Regler.
 *
 * <ul>
 *   <li>Tippen sucht nach Name oder ID, Klick oder Enter fuegt hinzu</li>
 *   <li>Regler ziehen stellt den Wert ein, Rechtsklick setzt ihn zurueck</li>
 *   <li>Das × entfernt das Item wieder</li>
 * </ul>
 *
 * Render und Klickerkennung rechnen mit denselben Hilfsmethoden, damit nichts
 * auseinanderlaeuft.
 */
public class ItemScaleScreen extends CoconutScreen {
    private static final int W = 300;
    private static final int MAX_H = 340;
    private static final int SUGGESTION_HEIGHT = 18;
    private static final int MAX_SUGGESTIONS = 6;
    private static final int ROW_HEIGHT = 26;
    private static final int SLIDER_WIDTH = 96;

    private final ItemScaleSetting setting;
    private final Screen parent;

    /** Alle Items einmal vorbereitet: Name und ID klein geschrieben fuer die Suche. */
    private final List<Candidate> catalog = new ArrayList<>();
    private final Map<Item, ItemStack> stacks = new HashMap<>();

    private final List<Candidate> suggestions = new ArrayList<>();
    private String query = "";
    private int scroll;
    private Item dragging;

    private int x, y, h;

    private record Candidate(Item item, String id, String name, String search) {}

    public ItemScaleScreen(ItemScaleSetting setting, Screen parent) {
        super(Component.literal(setting.title));
        this.setting = setting;
        this.parent = parent;

        for (Item item : BuiltInRegistries.ITEM) {
            if (item == Items.AIR) continue;
            String id = BuiltInRegistries.ITEM.getKey(item).toString();
            String name = net.minecraft.network.chat.Component.translatable(item.getDescriptionId()).getString();
            catalog.add(new Candidate(item, id, name, (name + " " + id).toLowerCase(Locale.ROOT)));
        }
    }

    @Override
    protected int preferredWidth() {
        return W;
    }

    @Override
    protected int preferredHeight() {
        return 220;
    }

    // ------------------------------------------------------------------ Geometrie

    private void layout() {
        h = Math.min(MAX_H, uiHeight() - 20);
        x = (uiWidth() - W) / 2;
        y = (uiHeight() - h) / 2;
    }

    private int inner() {
        return x + 10;
    }

    private int innerWidth() {
        return W - 20;
    }

    private int searchY() {
        return y + 34;
    }

    private int suggestionsTop() {
        return searchY() + 24;
    }

    private boolean noMatches() {
        return !query.isBlank() && suggestions.isEmpty();
    }

    private int listTop() {
        if (noMatches()) return suggestionsTop() + SUGGESTION_HEIGHT + 4;
        return suggestionsTop() + suggestions.size() * SUGGESTION_HEIGHT + (suggestions.isEmpty() ? 0 : 8);
    }

    private int listBottom() {
        return y + h - 22;
    }

    private int rowY(int index) {
        return listTop() + (index - scroll) * ROW_HEIGHT;
    }

    private int removeX() {
        return inner() + innerWidth() - 16;
    }

    private int valueRight() {
        return removeX() - 6;
    }

    private int sliderX() {
        return valueRight() - 36 - SLIDER_WIDTH;
    }

    private int visibleRows() {
        return Math.max(1, (listBottom() - listTop()) / ROW_HEIGHT);
    }

    private List<Item> entries() {
        return new ArrayList<>(setting.get().keySet());
    }

    private ItemStack stackOf(Item item) {
        return stacks.computeIfAbsent(item, DisplayItemUtils::toStack);
    }

    // ------------------------------------------------------------------ Suche

    private void updateSuggestions() {
        suggestions.clear();
        String q = query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return;

        // Treffer am Wortanfang zuerst, danach alles andere
        List<Candidate> later = new ArrayList<>();
        for (Candidate c : catalog) {
            if (setting.contains(c.item()) || !c.search().contains(q)) continue;

            boolean startsWith = c.name().toLowerCase(Locale.ROOT).startsWith(q)
                || c.id().substring(c.id().indexOf(':') + 1).startsWith(q);
            if (startsWith) {
                suggestions.add(c);
                if (suggestions.size() >= MAX_SUGGESTIONS) break;
            } else {
                later.add(c);
            }
        }

        for (Candidate c : later) {
            if (suggestions.size() >= MAX_SUGGESTIONS) break;
            suggestions.add(c);
        }
    }

    private void add(Item item) {
        setting.add(item);
        query = "";
        updateSuggestions();
        scroll = Math.max(0, entries().size() - visibleRows());
    }

    // ------------------------------------------------------------------ Render

    @Override
    protected void renderUi(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        layout();
        List<Item> items = entries();

        Theme.card(ctx, x, y, W, h, Theme.WINDOW_RADIUS, Theme.WINDOW, Theme.BORDER);

        boolean backHover = Theme.hovered(mouseX, mouseY, x + 8, y + 8, 20, 20);
        Theme.card(ctx, x + 8, y + 8, 20, 20, 6, backHover ? Theme.CARD_HOVER : Theme.CARD, Theme.BORDER_SOFT);
        Icons.back(ctx, x + 18, y + 18, 10, backHover ? Theme.TEXT : Theme.TEXT_DIM);
        Theme.textTrimmed(ctx, setting.title, x + 36, y + 14, W - 130, Theme.TEXT);

        // Auf Standard zuruecksetzen
        boolean changed = setting.wasChanged();
        boolean resetHover = changed && Theme.hovered(mouseX, mouseY, x + W - 30, y + 8, 22, 20);
        if (resetHover) Theme.round(ctx, x + W - 30, y + 8, 22, 20, 6, Theme.CARD_HOVER);
        Icons.reset(ctx, x + W - 19, y + 18, 11,
            resetHover ? Theme.ACCENT : changed ? Theme.TEXT_DIM : Theme.fade(Theme.TEXT_DIM, 0.3));

        Theme.textRight(ctx, items.size() + " Items", x + W - 36, y + 14, Theme.TEXT_DIM);

        renderSearch(ctx);
        renderSuggestions(ctx, mouseX, mouseY);
        renderRows(ctx, mouseX, mouseY, items);

        Theme.text(ctx, "Rechtsklick auf den Regler: 1×  ·  ESC: zurück", x + 12, y + h - 15, Theme.TEXT_DIM);
    }

    private void renderSearch(GuiGraphicsExtractor ctx) {
        int ix = inner(), iw = innerWidth(), iy = searchY();
        Theme.card(ctx, ix, iy, iw, 20, 7, Theme.CARD, Theme.ACCENT);
        Icons.search(ctx, ix + 11, iy + 10, 8, Theme.ACCENT);

        boolean empty = query.isEmpty();
        String shown = empty ? "Item suchen (Name oder ID)" : Theme.tail(query, iw - 34);
        Theme.textCentered(ctx, shown, ix + 22, iy, 20, empty ? Theme.TEXT_DIM : Theme.TEXT);

        if ((System.currentTimeMillis() / 500) % 2 == 0) {
            Theme.rect(ctx, ix + 23 + (empty ? 0 : Theme.textWidth(shown)), iy + 6, 1, 8, Theme.ACCENT);
        }
    }

    private void renderSuggestions(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int ix = inner(), iw = innerWidth();

        if (noMatches()) {
            Theme.text(ctx, "Kein weiteres Item passt zu „" + query.trim() + "“", ix + 6, suggestionsTop() + 5, Theme.TEXT_DIM);
            return;
        }

        for (int i = 0; i < suggestions.size(); i++) {
            Candidate c = suggestions.get(i);
            int sy = suggestionsTop() + i * SUGGESTION_HEIGHT;

            boolean hover = Theme.hovered(mouseX, mouseY, ix, sy, iw, SUGGESTION_HEIGHT);
            if (hover) Theme.round(ctx, ix, sy, iw, SUGGESTION_HEIGHT, 5, Theme.CARD_HOVER);

            Icons.item(ctx, stackOf(c.item()), ix + 11, sy + SUGGESTION_HEIGHT / 2f, 12);
            Theme.textTrimmed(ctx, c.name(), ix + 22, sy + 5, iw - 110, Theme.TEXT);
            Theme.textRight(ctx, hover ? "+ hinzufügen" : Theme.trim(c.id(), 80), ix + iw - 6, sy + 5,
                hover ? Theme.ACCENT : Theme.TEXT_DIM);
        }
    }

    private void renderRows(GuiGraphicsExtractor ctx, int mouseX, int mouseY, List<Item> items) {
        int top = listTop();
        int bottom = listBottom();
        int ix = inner(), iw = innerWidth();

        if (items.isEmpty()) {
            Theme.textMiddle(ctx, "Noch keine Items - oben suchen und hinzufügen", x + W / 2, top + 10, Theme.TEXT_DIM);
            return;
        }

        scroll = Mth.clamp(scroll, 0, Math.max(0, items.size() - visibleRows()));
        ctx.enableScissor(x, top, x + W, bottom);

        for (int i = scroll; i < items.size(); i++) {
            int ry = rowY(i);
            if (ry >= bottom) break;

            Item item = items.get(i);
            double value = setting.valueFor(item, setting.initial);
            boolean hover = Theme.hovered(mouseX, mouseY, ix, ry, iw, ROW_HEIGHT - 4) && mouseY < bottom;

            Theme.card(ctx, ix, ry, iw, ROW_HEIGHT - 4, 7, hover ? Theme.CARD_HOVER : Theme.CARD, Theme.BORDER_SOFT);
            int mid = ry + (ROW_HEIGHT - 4) / 2;

            Icons.item(ctx, stackOf(item), ix + 13, mid, 14);
            Theme.textTrimmed(ctx, net.minecraft.network.chat.Component.translatable(item.getDescriptionId()).getString(), ix + 26, mid - Theme.FONT_HEIGHT / 2,
                sliderX() - 8 - (ix + 26), Theme.TEXT);

            // Regler mit Marke bei Originalgroesse
            int sx = sliderX();
            SettingWidget.drawTrack(ctx, sx, mid - 2, SLIDER_WIDTH, fraction(value));
            if (1.0 >= setting.min && 1.0 <= setting.max) {
                Theme.rect(ctx, sx + (int) Math.round(SLIDER_WIDTH * fraction(1.0)), mid + 4, 1, 3, Theme.TEXT_DIM);
            }

            Theme.textRight(ctx, String.format(Locale.ROOT, "%.2f×", value), valueRight(), mid - Theme.FONT_HEIGHT / 2,
                value == 1.0 ? Theme.TEXT_DIM : Theme.ACCENT);

            boolean overRemove = Theme.hovered(mouseX, mouseY, removeX() - 2, ry + 2, 14, ROW_HEIGHT - 8);
            Theme.text(ctx, "×", removeX() + 2, mid - Theme.FONT_HEIGHT / 2, overRemove ? Theme.DANGER : Theme.TEXT_DIM);
        }

        ctx.disableScissor();

        if (items.size() > visibleRows()) {
            int track = bottom - top;
            int bar = Math.max(16, track * visibleRows() / items.size());
            int barY = top + (track - bar) * scroll / Math.max(1, items.size() - visibleRows());
            Theme.round(ctx, x + W - 5, barY, 3, bar, 1.5f, Theme.BORDER);
        }
    }

    private double fraction(double value) {
        double span = setting.max - setting.min;
        return span <= 0 ? 0 : Mth.clamp((value - setting.min) / span, 0.0, 1.0);
    }

    // ------------------------------------------------------------------ Eingabe

    @Override
    protected boolean onClick(double mx, double my, int button) {
        if (button == 0 && Theme.hovered(mx, my, x + 8, y + 8, 20, 20)) {
            onClose();
            return true;
        }

        if (button == 0 && setting.wasChanged() && Theme.hovered(mx, my, x + W - 30, y + 8, 22, 20)) {
            setting.reset();
            updateSuggestions();
            scroll = 0;
            return true;
        }

        int ix = inner(), iw = innerWidth();
        for (int i = 0; i < suggestions.size(); i++) {
            int sy = suggestionsTop() + i * SUGGESTION_HEIGHT;
            if (button == 0 && Theme.hovered(mx, my, ix, sy, iw, SUGGESTION_HEIGHT)) {
                add(suggestions.get(i).item());
                return true;
            }
        }

        if (my < listTop() || my >= listBottom()) return false;

        List<Item> items = entries();
        for (int i = scroll; i < items.size(); i++) {
            int ry = rowY(i);
            if (ry >= listBottom()) break;
            if (my < ry || my >= ry + ROW_HEIGHT - 4) continue;

            Item item = items.get(i);

            if (button == 0 && Theme.hovered(mx, my, removeX() - 2, ry + 2, 14, ROW_HEIGHT - 8)) {
                setting.remove(item);
                updateSuggestions();
                return true;
            }

            if (Theme.hovered(mx, my, sliderX() - 6, ry, SLIDER_WIDTH + 12, ROW_HEIGHT - 4)) {
                if (button == 1) {
                    setting.put(item, 1.0);
                } else if (button == 0) {
                    dragging = item;
                    applySlider(mx);
                }
                return true;
            }
            return true;
        }

        return false;
    }

    @Override
    protected void onDrag(double mx, double my) {
        if (dragging != null) applySlider(mx);
    }

    @Override
    protected void onRelease(double mx, double my, int button) {
        dragging = null;
    }

    private void applySlider(double mx) {
        if (dragging == null || !setting.contains(dragging)) {
            dragging = null;
            return;
        }
        double f = Mth.clamp((mx - sliderX()) / SLIDER_WIDTH, 0.0, 1.0);
        setting.put(dragging, setting.min + (setting.max - setting.min) * f);
    }

    @Override
    protected boolean onScroll(double mx, double my, double amount) {
        int max = Math.max(0, entries().size() - visibleRows());
        scroll = Mth.clamp(scroll - (int) Math.signum(amount), 0, max);
        return true;
    }

    @Override
    protected boolean onKey(KeyEvent input) {
        switch (input.key()) {
            case GLFW.GLFW_KEY_ESCAPE -> {
                if (!query.isEmpty()) {
                    query = "";
                    updateSuggestions();
                } else {
                    onClose();
                }
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                if (!suggestions.isEmpty()) add(suggestions.get(0).item());
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (!query.isEmpty()) {
                    query = query.substring(0, query.length() - 1);
                    updateSuggestions();
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @Override
    protected boolean onChar(CharacterEvent input) {
        char c = (char) input.codepoint();
        if (c < ' ') return false;

        query += c;
        updateSuggestions();
        return true;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}

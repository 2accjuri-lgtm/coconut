package coconut.gui;

import coconut.util.render.DisplayItemUtils;
import coconut.setting.Setting;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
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
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;

/**
 * Editor fuer alle Listen-Settings.
 *
 * <p>Funktioniert fuer jeden Listentyp ohne Sonderfaelle: gespeichert wird immer die ID,
 * angezeigt der lesbare Name mit Symbol davor. Zurueckgeschrieben wird mit
 * {@link Setting#parse(String)} - genau das Format, das die Settings ohnehin zum Speichern
 * benutzen.
 *
 * <p>Gesucht wird ueber einen zusammengeschriebenen Schluessel: aus "Diamond Sword" und
 * "minecraft:diamond_sword" wird beides Mal "diamondsword". Dadurch findet
 * {@code diamondsword}, {@code diamond sword} und {@code diamond_sword} dasselbe Item.
 */
public class ListEditScreen extends CoconutScreen {
    private static final int W = 280;
    private static final int MAX_H = 320;
    private static final int ROW = 18;
    private static final int SUGGESTION = 17;
    private static final int MAX_SUGGESTIONS = 7;
    private static final int ICON = 12;

    /** {@code id} wird gespeichert, {@code label} angezeigt, {@code search} durchsucht. */
    private record Entry(String id, String label, String search) {}

    private final Setting<?> setting;
    private final Screen parent;

    private final List<Entry> entries = new ArrayList<>();
    private final List<Entry> suggestions = new ArrayList<>();
    private final List<Entry> shown = new ArrayList<>();

    /** Symbole erst bauen, wenn sie gebraucht werden - die Vorschlagsliste ist lang. */
    private final Map<String, ItemStack> icons = new HashMap<>();

    private String input = "";
    private int scroll;

    // Geometrie des Frames
    private int x, y, h;

    public ListEditScreen(Setting<?> setting, Screen parent) {
        super(Component.literal(setting.title));
        this.setting = setting;
        this.parent = parent;

        for (String id : SettingWidgets.entries(setting)) entries.add(entry(id));

        Iterable<Identifier> ids = setting.getIdentifierSuggestions();
        if (ids != null) {
            for (Identifier id : ids) suggestions.add(entry(id.toString()));
        } else {
            for (String s : setting.getSuggestions()) suggestions.add(entry(s));
        }
    }

    @Override
    protected int preferredWidth() {
        return W;
    }

    @Override
    protected int preferredHeight() {
        return 200;
    }

    // ------------------------------------------------------------------ Eintraege und Suche

    private static Entry entry(String id) {
        String label = labelFor(id);
        // Ohne den Namespace: sonst wuerden die Buchstaben von "minecraft" in jedem
        // Eintrag stecken und die Suche mit Luecken faende ueberall etwas
        return new Entry(id, label, normalize(label) + " " + normalize(path(id)));
    }

    private static String path(String id) {
        return id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
    }

    /** Alles klein und ohne Trennzeichen - damit ist die Schreibweise egal. */
    private static String normalize(String text) {
        StringBuilder sb = new StringBuilder(text.length());

        for (char c : text.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }

        return sb.toString();
    }

    private static String labelFor(String id) {
        Item item = itemFor(id);
        if (item != null) return net.minecraft.network.chat.Component.translatable(item.getDescriptionId()).getString();

        return coconut.util.Utils.nameToTitle(path(id));
    }

    private static Item itemFor(String id) {
        Identifier identifier = Identifier.tryParse(id.contains(":") ? id : "minecraft:" + id);
        if (identifier == null) return null;

        return BuiltInRegistries.ITEM.containsKey(identifier) ? BuiltInRegistries.ITEM.getValue(identifier) : null;
    }

    /** Das Item selbst, sonst das passende Spawn-Ei, sonst nichts. */
    private ItemStack icon(Entry entry) {
        return icons.computeIfAbsent(entry.id(), id -> {
            Item item = itemFor(id);
            if (item != null && item != Items.AIR) return DisplayItemUtils.toStack(item);

            Identifier identifier = Identifier.tryParse(id.contains(":") ? id : "minecraft:" + id);
            if (identifier != null && BuiltInRegistries.ENTITY_TYPE.containsKey(identifier)) {
                EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(identifier);
                var egg = SpawnEggItem.byId(type);
                if (egg.isPresent()) return DisplayItemUtils.toStack(egg.get().value());
            }

            return ItemStack.EMPTY;
        });
    }

    /**
     * Drei Stufen, in dieser Reihenfolge: was vorne passt, was irgendwo vorkommt, und
     * zuletzt Eingaben mit Luecken - {@code nethstar} findet so den Nether Star.
     */
    private void updateSuggestions() {
        shown.clear();

        String q = normalize(input);
        if (q.isEmpty()) return;

        List<Entry> front = new ArrayList<>();
        List<Entry> middle = new ArrayList<>();
        List<Entry> loose = new ArrayList<>();

        for (Entry entry : suggestions) {
            if (contains(entry)) continue;

            if (startsWith(entry, q)) front.add(entry);
            else if (entry.search().contains(q)) middle.add(entry);
            else if (q.length() >= 4 && subsequence(entry.search(), q)) loose.add(entry);
        }

        // Je kuerzer der Name, desto genauer der Treffer: "nethstar" meint den Nether Star,
        // nicht die Nether Brick Stairs
        for (List<Entry> stage : List.of(front, middle, loose)) {
            stage.sort(Comparator.comparingInt(e -> e.label().length()));

            for (Entry entry : stage) {
                if (shown.size() >= MAX_SUGGESTIONS) return;
                shown.add(entry);
            }
        }
    }

    private static boolean startsWith(Entry entry, String q) {
        for (String part : entry.search().split(" ")) {
            if (part.startsWith(q)) return true;
        }

        return false;
    }

    /** Kommen alle Zeichen der Eingabe der Reihe nach vor, auch mit Luecken dazwischen? */
    private static boolean subsequence(String haystack, String needle) {
        int i = 0;

        for (int j = 0; j < haystack.length() && i < needle.length(); j++) {
            if (haystack.charAt(j) == needle.charAt(i)) i++;
        }

        return i == needle.length();
    }

    private boolean contains(Entry entry) {
        for (Entry e : entries) {
            if (e.id().equals(entry.id())) return true;
        }

        return false;
    }

    // ------------------------------------------------------------------ Geometrie

    private void layout() {
        h = Math.min(MAX_H, uiHeight() - 20);
        x = (uiWidth() - W) / 2;
        y = (uiHeight() - h) / 2;
    }

    private int inputY() {
        return y + 34;
    }

    private int suggestionsTop() {
        return inputY() + 24;
    }

    private int listTop() {
        return suggestionsTop() + shown.size() * SUGGESTION + (shown.isEmpty() ? 0 : 8);
    }

    private int listBottom() {
        return y + h - 22;
    }

    private int visibleRows() {
        return Math.max(1, (listBottom() - listTop()) / ROW);
    }

    // ------------------------------------------------------------------ Render

    @Override
    protected void renderUi(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        layout();

        Theme.card(ctx, x, y, W, h, Theme.WINDOW_RADIUS, Theme.WINDOW, Theme.BORDER);

        // Kopf
        boolean backHover = Theme.hovered(mouseX, mouseY, x + 8, y + 8, 20, 20);
        Theme.card(ctx, x + 8, y + 8, 20, 20, 6, backHover ? Theme.CARD_HOVER : Theme.CARD, Theme.BORDER_SOFT);
        Icons.back(ctx, x + 18, y + 18, 10, backHover ? Theme.TEXT : Theme.TEXT_DIM);
        Theme.textTrimmed(ctx, setting.title, x + 36, y + 14, W - 120, Theme.TEXT);

        // Auf Standard zuruecksetzen
        boolean changed = setting.wasChanged();
        boolean resetHover = changed && Theme.hovered(mouseX, mouseY, x + W - 30, y + 8, 22, 20);
        if (resetHover) Theme.round(ctx, x + W - 30, y + 8, 22, 20, 6, Theme.CARD_HOVER);
        Icons.reset(ctx, x + W - 19, y + 18, 11,
            resetHover ? Theme.ACCENT : changed ? Theme.TEXT_DIM : Theme.fade(Theme.TEXT_DIM, 0.3));

        String count = entries.size() + (entries.size() == 1 ? " Eintrag" : " Einträge");
        Theme.textRight(ctx, count, x + W - 36, y + 14, Theme.TEXT_DIM);

        renderInput(ctx);
        renderSuggestions(ctx, mouseX, mouseY);
        renderEntries(ctx, mouseX, mouseY);

        Theme.text(ctx, "× entfernt einen Eintrag  ·  ESC: zurück", x + 12, y + h - 15, Theme.TEXT_DIM);
    }

    private void renderInput(GuiGraphicsExtractor ctx) {
        int ix = x + 10, iw = W - 20, iy = inputY();

        Theme.card(ctx, ix, iy, iw, 20, 7, Theme.CARD, Theme.ACCENT);
        Icons.search(ctx, ix + 11, iy + 10, 8, Theme.ACCENT);

        boolean empty = input.isEmpty();
        String text = empty ? "Name oder ID - Schreibweise egal" : Theme.tail(input, iw - 34);
        Theme.textCentered(ctx, text, ix + 22, iy, 20, empty ? Theme.TEXT_DIM : Theme.TEXT);

        if ((System.currentTimeMillis() / 500) % 2 == 0) {
            Theme.rect(ctx, ix + 23 + (empty ? 0 : Theme.textWidth(text)), iy + 6, 1, 8, Theme.ACCENT);
        }
    }

    private void renderSuggestions(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int ix = x + 10, iw = W - 20;

        for (int i = 0; i < shown.size(); i++) {
            Entry entry = shown.get(i);
            int sy = suggestionsTop() + i * SUGGESTION;
            boolean hover = Theme.hovered(mouseX, mouseY, ix, sy, iw, SUGGESTION);

            if (hover) Theme.round(ctx, ix, sy, iw, SUGGESTION, 5, Theme.CARD_HOVER);

            Icons.item(ctx, icon(entry), ix + 12, sy + SUGGESTION / 2f, ICON);
            int textY = sy + (SUGGESTION - Theme.FONT_HEIGHT) / 2;
            Theme.textTrimmed(ctx, entry.label(), ix + 22, textY, iw - 110, hover ? Theme.TEXT : Theme.TEXT_DIM);
            Theme.textRight(ctx, hover ? "+ hinzufügen" : Theme.trim(shortId(entry), 80), ix + iw - 6, textY,
                hover ? Theme.ACCENT : Theme.fade(Theme.TEXT_DIM, 0.7));
        }
    }

    private void renderEntries(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int ix = x + 10, iw = W - 20;
        int top = listTop(), bottom = listBottom();
        scroll = Mth.clamp(scroll, 0, Math.max(0, entries.size() - visibleRows()));

        if (entries.isEmpty()) Theme.textMiddle(ctx, "Noch leer", x + W / 2, top + 10, Theme.TEXT_DIM);

        ctx.enableScissor(x, top, x + W, bottom);
        for (int i = scroll; i < entries.size(); i++) {
            int ey = top + (i - scroll) * ROW;
            if (ey >= bottom) break;

            Entry entry = entries.get(i);
            boolean hover = Theme.hovered(mouseX, mouseY, ix, ey, iw, ROW - 2) && mouseY < bottom;
            Theme.round(ctx, ix, ey, iw, ROW - 2, 5, hover ? Theme.CARD_HOVER : Theme.CARD);

            Icons.item(ctx, icon(entry), ix + 12, ey + (ROW - 2) / 2f, ICON);
            Theme.textTrimmed(ctx, entry.label(), ix + 22, ey + (ROW - 2 - Theme.FONT_HEIGHT) / 2, iw - 40, Theme.TEXT);

            boolean overRemove = hover && mouseX >= ix + iw - 18;
            Theme.text(ctx, "×", ix + iw - 12, ey + (ROW - 2 - Theme.FONT_HEIGHT) / 2, overRemove ? Theme.DANGER : Theme.TEXT_DIM);
        }
        ctx.disableScissor();
    }

    /** "minecraft:diamond_sword" zeigt sich als "diamond_sword". */
    private static String shortId(Entry entry) {
        return entry.id().startsWith("minecraft:") ? path(entry.id()) : entry.id();
    }

    // ------------------------------------------------------------------ Eingabe

    @Override
    protected boolean onClick(double mx, double my, int button) {
        if (button != 0) return false;

        if (Theme.hovered(mx, my, x + 8, y + 8, 20, 20)) {
            onClose();
            return true;
        }

        if (setting.wasChanged() && Theme.hovered(mx, my, x + W - 30, y + 8, 22, 20)) {
            setting.reset();
            entries.clear();
            for (String id : SettingWidgets.entries(setting)) entries.add(entry(id));
            updateSuggestions();
            scroll = 0;
            return true;
        }

        int ix = x + 10, iw = W - 20;
        for (int i = 0; i < shown.size(); i++) {
            int sy = suggestionsTop() + i * SUGGESTION;
            if (Theme.hovered(mx, my, ix, sy, iw, SUGGESTION)) {
                add(shown.get(i));
                return true;
            }
        }

        if (my >= listTop() && my < listBottom() && mx >= ix + iw - 18 && mx < ix + iw) {
            int index = scroll + (int) ((my - listTop()) / ROW);
            if (index >= 0 && index < entries.size()) {
                entries.remove(index);
                apply();
                updateSuggestions();
                return true;
            }
        }

        return false;
    }

    private void apply() {
        List<String> ids = new ArrayList<>(entries.size());
        for (Entry entry : entries) ids.add(entry.id());

        setting.parse(String.join(",", ids));

        entries.clear();
        for (String id : SettingWidgets.entries(setting)) entries.add(entry(id));
    }

    private void add(Entry entry) {
        if (entry != null && !entry.id().isBlank() && !contains(entry)) {
            entries.add(entry);
            apply();
            scroll = Math.max(0, entries.size() - visibleRows());
        }

        input = "";
        updateSuggestions();
    }

    @Override
    protected boolean onScroll(double mx, double my, double amount) {
        scroll = Mth.clamp(scroll - (int) Math.signum(amount), 0, Math.max(0, entries.size() - visibleRows()));
        return true;
    }

    @Override
    protected boolean onKey(KeyEvent key) {
        switch (key.key()) {
            case GLFW.GLFW_KEY_ESCAPE -> {
                if (!input.isEmpty()) {
                    input = "";
                    updateSuggestions();
                } else {
                    onClose();
                }
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                // Enter nimmt den obersten Vorschlag, sonst die Eingabe so wie sie ist
                add(!shown.isEmpty() ? shown.get(0) : entry(input.trim()));
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (!input.isEmpty()) {
                    input = input.substring(0, input.length() - 1);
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
    protected boolean onChar(CharacterEvent chr) {
        char c = (char) chr.codepoint();
        if (c < ' ') return false;

        input += c;
        updateSuggestions();
        return true;
    }

    @Override
    public void onClose() {
        apply();
        minecraft.gui.setScreen(parent);
    }
}

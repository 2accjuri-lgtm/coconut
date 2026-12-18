package coconut.gui;

import coconut.Coconut;
import coconut.market.mc.ItemSpec;
import coconut.setting.WareListSetting;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.lwjgl.glfw.GLFW;

/**
 * Editor fuer Warenlisten: Items suchen wie im normalen Listeneditor - und bei Traenken und
 * verzauberbaren Items gleich die Eigenschaften waehlen.
 *
 * <ul>
 *   <li>Trank, Wurf-, Verweiltrank, getraenkter Pfeil: alle Varianten mit Stufe und Dauer, ein Klick
 *       fuegt die Variante hinzu.</li>
 *   <li>Verzaubertes Buch und alles Verzauberbare: jede passende Verzauberung mit Stufen-Knoepfen,
 *       dann "Hinzufuegen" (bei Ausruestung auch "Ohne Verzauberung").</li>
 * </ul>
 *
 * <p>Gespeichert wird die feste Textform von {@link ItemSpec#encode}; die Namen kommen aus
 * {@link ItemSpec#decode} und zeigen alle Eigenschaften.
 */
public class WareEditScreen extends CoconutScreen {
    private static final int W = 300;
    private static final int MAX_H = 340;
    private static final int ROW = 18;
    private static final int SUGGESTION = 17;
    private static final int MAX_SUGGESTIONS = 7;
    private static final int ICON = 12;
    private static final int CHIP = 16;

    private enum Mode { LIST, POTION, ENCHANT }

    private record Entry(String raw, String label, ItemStack icon, boolean ok) {}

    private record Suggestion(Item item, String label, String search, boolean variants) {}

    /** Eine Zeile der Detail-Auswahl: Trank-Variante oder Verzauberung. */
    private record Row(String label, String search, ItemStack icon, Holder<Potion> potion,
                       Holder<Enchantment> enchantment, int maxLevel) {}

    private final WareListSetting setting;
    private final Screen parent;

    private final List<Entry> entries = new ArrayList<>();
    private final List<Suggestion> suggestions = new ArrayList<>();
    private final List<Suggestion> shown = new ArrayList<>();

    private Mode mode = Mode.LIST;
    private Item detailItem;
    private final List<Row> rows = new ArrayList<>();
    private final List<Row> rowsShown = new ArrayList<>();
    private final Map<Holder<Enchantment>, Integer> chosen = new LinkedHashMap<>();
    private final Map<String, Boolean> added = new HashMap<>();

    private String input = "";
    private int scroll;
    private int x, y, h;

    public WareEditScreen(WareListSetting setting, Screen parent) {
        super(Component.literal(setting.title));
        this.setting = setting;
        this.parent = parent;

        for (Item item : BuiltInRegistries.ITEM) {
            if (item == Items.AIR) continue;
            String label = net.minecraft.network.chat.Component.translatable(item.getDescriptionId()).getString();
            String path = BuiltInRegistries.ITEM.getKey(item).getPath();
            suggestions.add(new Suggestion(item, label, normalize(label) + " " + normalize(path), hasVariants(item)));
        }
        reloadEntries();
    }

    @Override
    protected int preferredWidth() {
        return W;
    }

    @Override
    protected int preferredHeight() {
        return 220;
    }

    // ------------------------------------------------------------------ Daten

    private static boolean isPotion(Item item) {
        return item == Items.POTION || item == Items.SPLASH_POTION || item == Items.LINGERING_POTION || item == Items.TIPPED_ARROW;
    }

    private static boolean hasVariants(Item item) {
        return isPotion(item) || item == Items.ENCHANTED_BOOK || new ItemStack(item).isEnchantable();
    }

    private void reloadEntries() {
        entries.clear();
        added.clear();
        for (String raw : setting.get()) {
            ItemSpec.Parsed p = ItemSpec.decode(raw, Coconut.mc);
            if (p.spec() != null) {
                entries.add(new Entry(raw, p.spec().name(), p.spec().stack(), true));
                added.put(p.spec().key(), true);
            } else {
                entries.add(new Entry(raw, raw, ItemStack.EMPTY, false));
            }
        }
    }

    private void addWare(ItemStack stack) {
        String raw = ItemSpec.encode(stack);
        List<String> list = new ArrayList<>(setting.get());
        if (!list.contains(raw)) list.add(raw);
        setting.set(list);
        reloadEntries();
    }

    private static String normalize(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toLowerCase(Locale.ROOT).toCharArray()) if (Character.isLetterOrDigit(c)) sb.append(c);
        return sb.toString();
    }

    private void updateShown() {
        String q = normalize(input);
        if (mode == Mode.LIST) {
            shown.clear();
            if (q.isEmpty()) return;
            List<Suggestion> front = new ArrayList<>();
            List<Suggestion> middle = new ArrayList<>();
            for (Suggestion s : suggestions) {
                boolean starts = false;
                for (String part : s.search().split(" ")) if (part.startsWith(q)) starts = true;
                if (starts) front.add(s);
                else if (s.search().contains(q)) middle.add(s);
            }
            for (List<Suggestion> stage : List.of(front, middle)) {
                stage.sort(Comparator.comparingInt(s -> s.label().length()));
                for (Suggestion s : stage) {
                    if (shown.size() >= MAX_SUGGESTIONS) return;
                    shown.add(s);
                }
            }
            return;
        }

        rowsShown.clear();
        for (Row r : rows) if (q.isEmpty() || r.search().contains(q)) rowsShown.add(r);
        scroll = 0;
    }

    /** Ein Item mit Eigenschaften gewaehlt: die Auswahl dafuer aufbauen. */
    private void openDetail(Item item) {
        detailItem = item;
        rows.clear();
        chosen.clear();
        input = "";
        scroll = 0;

        if (isPotion(item)) {
            mode = Mode.POTION;
            for (Holder.Reference<Potion> p : BuiltInRegistries.POTION.listElements().toList()) {
                if (p.value().getEffects().isEmpty()) continue;
                ItemStack stack = new ItemStack(item);
                stack.set(DataComponents.POTION_CONTENTS, new PotionContents(p));
                String label = ItemSpec.fromStack("", stack).name();
                StringBuilder search = new StringBuilder(normalize(label) + " " + normalize(p.key().identifier().getPath()));
                p.value().getEffects().forEach(e -> e.getEffect().unwrapKey().ifPresent(k ->
                    search.append(' ').append(normalize(ItemSpec.germanNames(k.identifier().getPath())))));
                rows.add(new Row(label, search.toString(), stack, p, null, 0));
            }
        } else {
            mode = Mode.ENCHANT;
            if (Coconut.mc.level != null) {
                ItemStack probe = new ItemStack(item == Items.ENCHANTED_BOOK ? Items.BOOK : item);
                var registry = Coconut.mc.level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
                for (Holder.Reference<Enchantment> e : registry.listElements().toList()) {
                    if (item != Items.ENCHANTED_BOOK && !e.value().isSupportedItem(probe)) continue;
                    String label = e.value().description().getString();
                    String id = e.key().identifier().getPath();
                    rows.add(new Row(label, normalize(label) + " " + normalize(id) + " " + normalize(ItemSpec.germanNames(id)),
                        ItemStack.EMPTY, null, e, e.value().getMaxLevel()));
                }
                rows.sort(Comparator.comparing(Row::label));
            }
        }
        updateShown();
    }

    private void backToList() {
        mode = Mode.LIST;
        detailItem = null;
        input = "";
        scroll = 0;
        updateShown();
    }

    private void addEnchanted(boolean withEnchantments) {
        ItemStack stack = new ItemStack(detailItem);
        if (withEnchantments && !chosen.isEmpty()) {
            ItemEnchantments.Mutable builder = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
            chosen.forEach(builder::set);
            stack.set(detailItem == Items.ENCHANTED_BOOK ? DataComponents.STORED_ENCHANTMENTS : DataComponents.ENCHANTMENTS, builder.toImmutable());
        }
        addWare(stack);
        backToList();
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
        if (mode != Mode.LIST) return inputY() + 26;
        return suggestionsTop() + shown.size() * SUGGESTION + (shown.isEmpty() ? 0 : 8);
    }

    private int listBottom() {
        return y + h - (mode == Mode.ENCHANT ? 46 : 22);
    }

    private int visibleRows() {
        return Math.max(1, (listBottom() - listTop()) / ROW);
    }

    private int listSize() {
        return mode == Mode.LIST ? entries.size() : rowsShown.size();
    }

    // ------------------------------------------------------------------ Zeichnen

    @Override
    protected void renderUi(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        layout();
        Theme.card(ctx, x, y, W, h, Theme.WINDOW_RADIUS, Theme.WINDOW, Theme.BORDER);

        boolean backHover = Theme.hovered(mouseX, mouseY, x + 8, y + 8, 20, 20);
        Theme.card(ctx, x + 8, y + 8, 20, 20, 6, backHover ? Theme.CARD_HOVER : Theme.CARD, Theme.BORDER_SOFT);
        Icons.back(ctx, x + 18, y + 18, 10, backHover ? Theme.TEXT : Theme.TEXT_DIM);

        String title = switch (mode) {
            case LIST -> setting.title;
            case POTION -> net.minecraft.network.chat.Component.translatable(detailItem.getDescriptionId()).getString() + ": Variante wählen";
            case ENCHANT -> net.minecraft.network.chat.Component.translatable(detailItem.getDescriptionId()).getString() + ": Verzauberungen";
        };
        Theme.textTrimmed(ctx, title, x + 36, y + 14, W - 110, Theme.TEXT);
        if (mode == Mode.LIST) {
            String count = entries.size() + (entries.size() == 1 ? " Ware" : " Waren");
            Theme.textRight(ctx, count, x + W - 12, y + 14, Theme.TEXT_DIM);
        }

        renderInput(ctx);
        scroll = Mth.clamp(scroll, 0, Math.max(0, listSize() - visibleRows()));
        switch (mode) {
            case LIST -> {
                renderSuggestions(ctx, mouseX, mouseY);
                renderEntries(ctx, mouseX, mouseY);
                Theme.text(ctx, "× entfernt  ·  Tränke/Verzaubertes: Eigenschaften wählen", x + 12, y + h - 15, Theme.TEXT_DIM);
            }
            case POTION -> {
                renderPotions(ctx, mouseX, mouseY);
                Theme.text(ctx, "Klick fügt die Variante hinzu  ·  ESC: zurück", x + 12, y + h - 15, Theme.TEXT_DIM);
            }
            case ENCHANT -> renderEnchantments(ctx, mouseX, mouseY);
        }
    }

    private void renderInput(GuiGraphicsExtractor ctx) {
        int ix = x + 10, iw = W - 20, iy = inputY();
        Theme.card(ctx, ix, iy, iw, 20, 7, Theme.CARD, Theme.ACCENT);
        Icons.search(ctx, ix + 11, iy + 10, 8, Theme.ACCENT);

        boolean empty = input.isEmpty();
        String hint = mode == Mode.LIST ? "Item suchen - z. B. splash potion, enchanted book" : "Filtern - z. B. strength, sharpness";
        String text = empty ? hint : Theme.tail(input, iw - 34);
        Theme.textCentered(ctx, text, ix + 22, iy, 20, empty ? Theme.TEXT_DIM : Theme.TEXT);
        if ((System.currentTimeMillis() / 500) % 2 == 0) Theme.rect(ctx, ix + 23 + (empty ? 0 : Theme.textWidth(text)), iy + 6, 1, 8, Theme.ACCENT);
    }

    private void renderSuggestions(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int ix = x + 10, iw = W - 20;
        for (int i = 0; i < shown.size(); i++) {
            Suggestion s = shown.get(i);
            int sy = suggestionsTop() + i * SUGGESTION;
            boolean hover = Theme.hovered(mouseX, mouseY, ix, sy, iw, SUGGESTION);
            if (hover) Theme.round(ctx, ix, sy, iw, SUGGESTION, 5, Theme.CARD_HOVER);
            Icons.item(ctx, new ItemStack(s.item()), ix + 12, sy + SUGGESTION / 2f, ICON);
            int textY = sy + (SUGGESTION - Theme.FONT_HEIGHT) / 2;
            Theme.textTrimmed(ctx, s.label(), ix + 22, textY, iw - 120, hover ? Theme.TEXT : Theme.TEXT_DIM);
            String right = s.variants() ? "Eigenschaften ›" : hover ? "+ hinzufügen" : "";
            Theme.textRight(ctx, right, ix + iw - 6, textY, hover || s.variants() ? Theme.ACCENT : Theme.TEXT_DIM);
        }
    }

    private void renderEntries(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int ix = x + 10, iw = W - 20, top = listTop(), bottom = listBottom();
        if (entries.isEmpty()) Theme.textMiddle(ctx, "Noch leer", x + W / 2, top + 10, Theme.TEXT_DIM);

        ctx.enableScissor(x, top, x + W, bottom);
        for (int i = scroll; i < entries.size(); i++) {
            int ey = top + (i - scroll) * ROW;
            if (ey >= bottom) break;
            Entry e = entries.get(i);
            boolean hover = Theme.hovered(mouseX, mouseY, ix, ey, iw, ROW - 2) && mouseY < bottom;
            Theme.round(ctx, ix, ey, iw, ROW - 2, 5, hover ? Theme.CARD_HOVER : Theme.CARD);
            Icons.item(ctx, e.icon(), ix + 12, ey + (ROW - 2) / 2f, ICON);
            Theme.textTrimmed(ctx, e.label(), ix + 22, ey + (ROW - 2 - Theme.FONT_HEIGHT) / 2, iw - 40, e.ok() ? Theme.TEXT : Theme.DANGER);
            boolean overRemove = hover && mouseX >= ix + iw - 18;
            Theme.text(ctx, "×", ix + iw - 12, ey + (ROW - 2 - Theme.FONT_HEIGHT) / 2, overRemove ? Theme.DANGER : Theme.TEXT_DIM);
        }
        ctx.disableScissor();
    }

    private void renderPotions(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int ix = x + 10, iw = W - 20, top = listTop(), bottom = listBottom();
        if (rowsShown.isEmpty()) Theme.textMiddle(ctx, "Nichts gefunden", x + W / 2, top + 10, Theme.TEXT_DIM);

        ctx.enableScissor(x, top, x + W, bottom);
        for (int i = scroll; i < rowsShown.size(); i++) {
            int ey = top + (i - scroll) * ROW;
            if (ey >= bottom) break;
            Row r = rowsShown.get(i);
            boolean has = added.containsKey(coconut.market.mc.ItemRecognizer.key(r.icon()));
            boolean hover = Theme.hovered(mouseX, mouseY, ix, ey, iw, ROW - 2) && mouseY < bottom;
            Theme.round(ctx, ix, ey, iw, ROW - 2, 5, hover ? Theme.CARD_HOVER : Theme.CARD);
            Icons.item(ctx, r.icon(), ix + 12, ey + (ROW - 2) / 2f, ICON);
            int ty = ey + (ROW - 2 - Theme.FONT_HEIGHT) / 2;
            Theme.textTrimmed(ctx, r.label(), ix + 22, ty, iw - 90, has ? Theme.ACCENT : Theme.TEXT);
            Theme.textRight(ctx, has ? "✓ drin" : hover ? "+ hinzufügen" : "", ix + iw - 6, ty, Theme.ACCENT);
        }
        ctx.disableScissor();
    }

    private void renderEnchantments(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int ix = x + 10, iw = W - 20, top = listTop(), bottom = listBottom();
        if (Coconut.mc.level == null) {
            Theme.textMiddle(ctx, "Verzauberungen erst in einer Welt wählbar", x + W / 2, top + 10, Theme.TEXT_DIM);
        } else if (rowsShown.isEmpty()) {
            Theme.textMiddle(ctx, "Nichts gefunden", x + W / 2, top + 10, Theme.TEXT_DIM);
        }

        ctx.enableScissor(x, top, x + W, bottom);
        for (int i = scroll; i < rowsShown.size(); i++) {
            int ey = top + (i - scroll) * ROW;
            if (ey >= bottom) break;
            Row r = rowsShown.get(i);
            Integer level = chosen.get(r.enchantment());
            Theme.round(ctx, ix, ey, iw, ROW - 2, 5, level != null ? Theme.ACCENT_SOFT : Theme.CARD);
            int ty = ey + (ROW - 2 - Theme.FONT_HEIGHT) / 2;
            Theme.textTrimmed(ctx, r.label(), ix + 8, ty, iw - 20 - r.maxLevel() * (CHIP + 3), Theme.TEXT);

            for (int l = 1; l <= r.maxLevel(); l++) {
                int cx = chipX(r, l);
                boolean on = level != null && level == l;
                boolean hover = Theme.hovered(mouseX, mouseY, cx, ey + 1, CHIP, ROW - 4) && mouseY < bottom;
                Theme.round(ctx, cx, ey + 1, CHIP, ROW - 4, 4, on ? Theme.ACCENT : hover ? Theme.CARD_HOVER : Theme.WINDOW);
                String roman = roman(l);
                Theme.text(ctx, roman, cx + (CHIP - Theme.textWidth(roman)) / 2, ty, on ? Theme.WINDOW : Theme.TEXT_DIM);
            }
        }
        ctx.disableScissor();

        // Knoepfe unten
        int by = y + h - 40;
        boolean canAdd = !chosen.isEmpty();
        boolean addHover = canAdd && Theme.hovered(mouseX, mouseY, addX(), by, 100, 18);
        Theme.round(ctx, addX(), by, 100, 18, 6, canAdd ? addHover ? Theme.ACCENT : Theme.ACCENT_SOFT : Theme.CARD);
        Theme.textMiddle(ctx, "Hinzufügen" + (canAdd ? " (" + chosen.size() + ")" : ""), addX() + 50, by + 5, canAdd ? Theme.TEXT : Theme.TEXT_DIM);

        if (detailItem != Items.ENCHANTED_BOOK) {
            boolean plainHover = Theme.hovered(mouseX, mouseY, x + 10, by, 120, 18);
            Theme.round(ctx, x + 10, by, 120, 18, 6, plainHover ? Theme.CARD_HOVER : Theme.CARD);
            Theme.textMiddle(ctx, "Ohne Verzauberung", x + 70, by + 5, Theme.TEXT_DIM);
        }
        Theme.text(ctx, "Stufe anklicken wählt, nochmal klicken abwählt", x + 12, y + h - 15, Theme.TEXT_DIM);
    }

    private int addX() {
        return x + W - 110;
    }

    private int chipX(Row r, int level) {
        int right = x + 10 + (W - 20) - 4;
        return right - (r.maxLevel() - level + 1) * (CHIP + 3);
    }

    private static String roman(int n) {
        return switch (n) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            default -> Integer.toString(n);
        };
    }

    // ------------------------------------------------------------------ Eingabe

    @Override
    protected boolean onClick(double mx, double my, int button) {
        if (button != 0) return false;

        if (Theme.hovered(mx, my, x + 8, y + 8, 20, 20)) {
            if (mode == Mode.LIST) onClose();
            else backToList();
            return true;
        }

        int ix = x + 10, iw = W - 20;
        switch (mode) {
            case LIST -> {
                for (int i = 0; i < shown.size(); i++) {
                    if (!Theme.hovered(mx, my, ix, suggestionsTop() + i * SUGGESTION, iw, SUGGESTION)) continue;
                    pick(shown.get(i));
                    return true;
                }
                if (my >= listTop() && my < listBottom() && mx >= ix + iw - 18 && mx < ix + iw) {
                    int index = scroll + (int) ((my - listTop()) / ROW);
                    if (index >= 0 && index < entries.size()) {
                        List<String> list = new ArrayList<>(setting.get());
                        list.remove(entries.get(index).raw());
                        setting.set(list);
                        reloadEntries();
                        return true;
                    }
                }
            }
            case POTION -> {
                if (my >= listTop() && my < listBottom()) {
                    int index = scroll + (int) ((my - listTop()) / ROW);
                    if (index >= 0 && index < rowsShown.size()) {
                        addWare(rowsShown.get(index).icon());
                        return true;
                    }
                }
            }
            case ENCHANT -> {
                int by = y + h - 40;
                if (!chosen.isEmpty() && Theme.hovered(mx, my, addX(), by, 100, 18)) {
                    addEnchanted(true);
                    return true;
                }
                if (detailItem != Items.ENCHANTED_BOOK && Theme.hovered(mx, my, x + 10, by, 120, 18)) {
                    addEnchanted(false);
                    return true;
                }
                if (my >= listTop() && my < listBottom()) {
                    int index = scroll + (int) ((my - listTop()) / ROW);
                    if (index < 0 || index >= rowsShown.size()) return false;
                    Row r = rowsShown.get(index);
                    for (int l = 1; l <= r.maxLevel(); l++) {
                        if (mx < chipX(r, l) || mx >= chipX(r, l) + CHIP) continue;
                        Integer now = chosen.get(r.enchantment());
                        if (now != null && now == l) chosen.remove(r.enchantment());
                        else chosen.put(r.enchantment(), l);
                        return true;
                    }
                    // Klick auf den Namen: hoechste Stufe an/aus
                    if (chosen.containsKey(r.enchantment())) chosen.remove(r.enchantment());
                    else chosen.put(r.enchantment(), r.maxLevel());
                    return true;
                }
            }
        }
        return false;
    }

    private void pick(Suggestion s) {
        if (s.variants()) {
            openDetail(s.item());
            return;
        }
        addWare(new ItemStack(s.item()));
        input = "";
        updateShown();
    }

    @Override
    protected boolean onScroll(double mx, double my, double amount) {
        scroll = Mth.clamp(scroll - (int) Math.signum(amount), 0, Math.max(0, listSize() - visibleRows()));
        return true;
    }

    @Override
    protected boolean onKey(KeyEvent key) {
        switch (key.key()) {
            case GLFW.GLFW_KEY_ESCAPE -> {
                if (!input.isEmpty()) {
                    input = "";
                    updateShown();
                } else if (mode != Mode.LIST) {
                    backToList();
                } else {
                    onClose();
                }
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                if (mode == Mode.LIST && !shown.isEmpty()) pick(shown.getFirst());
                else if (mode == Mode.POTION && rowsShown.size() == 1) addWare(rowsShown.getFirst().icon());
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (!input.isEmpty()) {
                    input = input.substring(0, input.length() - 1);
                    updateShown();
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
        updateShown();
        return true;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}

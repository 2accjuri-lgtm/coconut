package coconut.gui;

import coconut.Coconut;
import coconut.market.KitEntry;
import coconut.market.Money;
import coconut.market.mc.ItemSpec;
import coconut.setting.KitSetting;
import coconut.setting.WareListSetting;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

/**
 * Editor fuer ein Kit: aus dem Inventar uebernehmen, Waren (mit Traenken und Verzauberungen)
 * hinzufuegen, pro Zeile Menge und Hoechstpreis pro Stueck eintragen.
 *
 * <p>Menge und Preis werden angeklickt und getippt; Enter oder ein Klick woanders uebernimmt. Preise
 * verstehen Kurzformen (50k, 1.5m). Ohne Preis (0) wird die Zeile nicht gekauft.
 */
public class KitEditScreen extends CoconutScreen {
    private static final int W = 380;
    private static final int MAX_H = 340;
    private static final int ROW = 20;
    private static final int ICON = 12;
    private static final int COUNT_W = 36;
    private static final int PRICE_W = 64;
    private static final int SLOT_W = 58;

    private enum Field { NONE, COUNT, PRICE }

    private record Row(KitEntry entry, String label, ItemStack icon, boolean ok) {}

    private final KitSetting setting;
    private final Screen parent;
    private final List<Row> rows = new ArrayList<>();

    /** Waren, die ueber "+ Item" im Waren-Editor gewaehlt werden - kommen beim Zurueckkehren dazu. */
    private final WareListSetting picker = new WareListSetting.Builder().name("Item hinzufügen").description("").build();
    private int pickerSeen;

    private Field field = Field.NONE;
    private int editRow = -1;
    private String input = "";
    private int scroll;
    private int x, y, h;

    public KitEditScreen(KitSetting setting, Screen parent) {
        super(Text.literal(setting.title));
        this.setting = setting;
        this.parent = parent;
        reload();
    }

    @Override
    protected int preferredWidth() {
        return W;
    }

    @Override
    protected int preferredHeight() {
        return 240;
    }

    /** Zurueck aus dem Waren-Editor: neu gewaehlte Waren als Zeilen anhaengen. */
    @Override
    protected void init() {
        super.init();
        List<String> picked = picker.get();
        if (picked.size() > pickerSeen) {
            List<String> list = new ArrayList<>(setting.get());
            for (String ware : picked.subList(pickerSeen, picked.size())) list.add(new KitEntry(-1, ware, 1, 0).encode());
            setting.set(list);
            reload();
        }
        pickerSeen = picked.size();
    }

    // ------------------------------------------------------------------ Daten

    private void reload() {
        rows.clear();
        for (String raw : setting.get()) {
            KitEntry e = KitEntry.decode(raw);
            if (e == null) continue;
            ItemSpec.Parsed p = ItemSpec.decode(e.ware(), Coconut.mc);
            if (p.spec() != null) rows.add(new Row(e, p.spec().name(), p.spec().stack(), true));
            else rows.add(new Row(e, e.ware(), ItemStack.EMPTY, false));
        }
    }

    private void save() {
        List<String> list = new ArrayList<>();
        for (Row r : rows) list.add(r.entry().encode());
        setting.set(list);
        reload();
    }

    /** Das Inventar wie es ist als Kit - Hoechstpreise gleicher Waren bleiben erhalten. */
    private void capture() {
        if (Coconut.mc.player == null) return;
        Map<String, Double> prices = new HashMap<>();
        for (Row r : rows) if (r.entry().maxUnit() > 0) prices.put(r.entry().ware(), r.entry().maxUnit());

        List<String> list = new ArrayList<>();
        var inv = Coconut.mc.player.getInventory();
        for (int i = 0; i <= KitEntry.OFFHAND; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty()) continue;
            String ware = ItemSpec.encode(stack);
            list.add(new KitEntry(i, ware, stack.getCount(), prices.getOrDefault(ware, 0.0)).encode());
        }
        setting.set(list);
        reload();
        scroll = 0;
    }

    private void commit() {
        if (editRow < 0 || editRow >= rows.size() || field == Field.NONE) {
            field = Field.NONE;
            return;
        }
        KitEntry e = rows.get(editRow).entry();
        if (field == Field.COUNT) {
            try {
                e = e.withCount(Integer.parseInt(input.trim()));
            } catch (NumberFormatException ignored) {
                // alte Menge bleibt
            }
        } else {
            double v = input.isBlank() ? 0 : Money.parse(input.trim().toLowerCase(Locale.ROOT));
            if (v >= 0) e = e.withMax(v);
        }
        rows.set(editRow, new Row(e, rows.get(editRow).label(), rows.get(editRow).icon(), rows.get(editRow).ok()));
        // Ein Preis gilt fuer die Ware - gleiche Teile auf anderen Plaetzen bekommen ihn mit
        if (field == Field.PRICE) {
            for (int i = 0; i < rows.size(); i++) {
                Row r = rows.get(i);
                if (i != editRow && r.entry().ware().equals(e.ware())) rows.set(i, new Row(r.entry().withMax(e.maxUnit()), r.label(), r.icon(), r.ok()));
            }
        }
        field = Field.NONE;
        editRow = -1;
        save();
    }

    // ------------------------------------------------------------------ Geometrie

    private void layout() {
        h = Math.min(MAX_H, uiHeight() - 20);
        x = (uiWidth() - W) / 2;
        y = (uiHeight() - h) / 2;
    }

    private int buttonsY() {
        return y + 34;
    }

    private int listTop() {
        return buttonsY() + 38;
    }

    private int listBottom() {
        return y + h - 34;
    }

    private int visibleRows() {
        return Math.max(1, (listBottom() - listTop()) / ROW);
    }

    private int countX() {
        return x + W - 12 - 14 - PRICE_W - 6 - COUNT_W;
    }

    private int priceX() {
        return x + W - 12 - 14 - PRICE_W;
    }

    private int slotX() {
        return countX() - 6 - SLOT_W;
    }

    // ------------------------------------------------------------------ Zeichnen

    @Override
    protected void renderUi(DrawContext ctx, int mouseX, int mouseY, float delta) {
        layout();
        Theme.card(ctx, x, y, W, h, Theme.WINDOW_RADIUS, Theme.WINDOW, Theme.BORDER);

        boolean backHover = Theme.hovered(mouseX, mouseY, x + 8, y + 8, 20, 20);
        Theme.card(ctx, x + 8, y + 8, 20, 20, 6, backHover ? Theme.CARD_HOVER : Theme.CARD, Theme.BORDER_SOFT);
        Icons.back(ctx, x + 18, y + 18, 10, backHover ? Theme.TEXT : Theme.TEXT_DIM);
        Theme.textTrimmed(ctx, setting.title, x + 36, y + 14, W - 150, Theme.TEXT);
        Theme.textRight(ctx, rows.size() + (rows.size() == 1 ? " Teil" : " Teile"), x + W - 12, y + 14, Theme.TEXT_DIM);

        button(ctx, mouseX, mouseY, x + 10, buttonsY(), 170, "Aus Inventar übernehmen");
        button(ctx, mouseX, mouseY, x + 186, buttonsY(), 90, "+ Item");

        // Spaltenkoepfe
        int headY = listTop() - 12;
        Theme.text(ctx, "Platz", slotX(), headY, Theme.TEXT_DIM);
        Theme.text(ctx, "Menge", countX(), headY, Theme.TEXT_DIM);
        Theme.text(ctx, "max / Stück", priceX(), headY, Theme.TEXT_DIM);

        renderRows(ctx, mouseX, mouseY);

        double total = 0;
        int missing = 0;
        for (Row r : rows) {
            if (r.entry().maxUnit() > 0) total += r.entry().maxUnit() * r.entry().count();
            else missing++;
        }
        String foot = "Höchstens zusammen: " + Money.format(total) + (missing > 0 ? "  ·  " + missing + " ohne Preis (werden nicht gekauft)" : "");
        Theme.textTrimmed(ctx, foot, x + 12, y + h - 28, W - 24, missing > 0 ? Theme.DANGER : Theme.TEXT_DIM);
        Theme.text(ctx, "Menge/Preis anklicken und tippen (50k, 1.5m)  ·  × entfernt", x + 12, y + h - 15, Theme.TEXT_DIM);
    }

    private void button(DrawContext ctx, int mouseX, int mouseY, int bx, int by, int bw, String label) {
        boolean hover = Theme.hovered(mouseX, mouseY, bx, by, bw, 20);
        Theme.card(ctx, bx, by, bw, 20, 7, hover ? Theme.ACCENT_SOFT : Theme.CARD, Theme.ACCENT);
        Theme.textMiddle(ctx, label, bx + bw / 2, by + 6, Theme.TEXT);
    }

    private void renderRows(DrawContext ctx, int mouseX, int mouseY) {
        int ix = x + 10, iw = W - 20, top = listTop(), bottom = listBottom();
        scroll = MathHelper.clamp(scroll, 0, Math.max(0, rows.size() - visibleRows()));
        if (rows.isEmpty()) Theme.textMiddle(ctx, "Noch leer - Kit anziehen und \"Aus Inventar übernehmen\"", x + W / 2, top + 10, Theme.TEXT_DIM);

        ctx.enableScissor(x, top, x + W, bottom);
        for (int i = scroll; i < rows.size(); i++) {
            int ey = top + (i - scroll) * ROW;
            if (ey >= bottom) break;
            Row r = rows.get(i);
            boolean hover = Theme.hovered(mouseX, mouseY, ix, ey, iw, ROW - 2) && mouseY < bottom;
            Theme.round(ctx, ix, ey, iw, ROW - 2, 5, hover ? Theme.CARD_HOVER : Theme.CARD);
            int ty = ey + (ROW - 2 - Theme.FONT_HEIGHT) / 2;

            Icons.item(ctx, r.icon(), ix + 12, ey + (ROW - 2) / 2f, ICON);
            Theme.textTrimmed(ctx, r.label(), ix + 22, ty, slotX() - ix - 28, r.ok() ? Theme.TEXT : Theme.DANGER);
            Theme.textTrimmed(ctx, r.entry().slotName(), slotX(), ty, SLOT_W, Theme.TEXT_DIM);

            boolean editCount = field == Field.COUNT && editRow == i;
            boolean editPrice = field == Field.PRICE && editRow == i;
            box(ctx, countX(), ey + 2, COUNT_W, editCount ? input + cursor() : Integer.toString(r.entry().count()), editCount, false);
            String price = r.entry().maxUnit() > 0 ? Money.format(r.entry().maxUnit()) : "–";
            box(ctx, priceX(), ey + 2, PRICE_W, editPrice ? input + cursor() : price, editPrice, r.entry().maxUnit() <= 0);

            boolean overRemove = hover && mouseX >= ix + iw - 14;
            Theme.text(ctx, "×", ix + iw - 10, ty, overRemove ? Theme.DANGER : Theme.TEXT_DIM);
        }
        ctx.disableScissor();
    }

    private void box(DrawContext ctx, int bx, int by, int bw, String text, boolean focus, boolean warn) {
        Theme.card(ctx, bx, by, bw, ROW - 6, 4, Theme.WINDOW, focus ? Theme.ACCENT : Theme.BORDER_SOFT);
        Theme.textTrimmed(ctx, text, bx + 4, by + (ROW - 6 - Theme.FONT_HEIGHT) / 2, bw - 6, warn ? Theme.DANGER : Theme.TEXT);
    }

    private static String cursor() {
        return (System.currentTimeMillis() / 500) % 2 == 0 ? "|" : "";
    }

    // ------------------------------------------------------------------ Eingabe

    @Override
    protected boolean onClick(double mx, double my, int button) {
        if (button != 0) return false;
        if (field != Field.NONE) commit();

        if (Theme.hovered(mx, my, x + 8, y + 8, 20, 20)) {
            close();
            return true;
        }
        if (Theme.hovered(mx, my, x + 10, buttonsY(), 170, 20)) {
            capture();
            return true;
        }
        if (Theme.hovered(mx, my, x + 186, buttonsY(), 90, 20)) {
            pickerSeen = picker.get().size();
            client.setScreen(new WareEditScreen(picker, this));
            return true;
        }

        if (my >= listTop() && my < listBottom()) {
            int index = scroll + (int) ((my - listTop()) / ROW);
            if (index < 0 || index >= rows.size()) return false;
            int ix = x + 10, iw = W - 20;
            if (mx >= ix + iw - 14 && mx < ix + iw) {
                rows.remove(index);
                save();
                return true;
            }
            if (mx >= countX() && mx < countX() + COUNT_W) {
                field = Field.COUNT;
                editRow = index;
                input = Integer.toString(rows.get(index).entry().count());
                return true;
            }
            if (mx >= priceX() && mx < priceX() + PRICE_W) {
                field = Field.PRICE;
                editRow = index;
                double m = rows.get(index).entry().maxUnit();
                input = m > 0 ? (m == Math.floor(m) ? Long.toString((long) m) : Double.toString(m)) : "";
                return true;
            }
        }
        return false;
    }

    @Override
    protected boolean onScroll(double mx, double my, double amount) {
        scroll = MathHelper.clamp(scroll - (int) Math.signum(amount), 0, Math.max(0, rows.size() - visibleRows()));
        return true;
    }

    @Override
    protected boolean onKey(KeyInput key) {
        switch (key.key()) {
            case GLFW.GLFW_KEY_ESCAPE -> {
                if (field != Field.NONE) field = Field.NONE;
                else close();
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_TAB -> {
                commit();
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (field != Field.NONE && !input.isEmpty()) input = input.substring(0, input.length() - 1);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @Override
    protected boolean onChar(CharInput chr) {
        if (field == Field.NONE) return false;
        char c = (char) chr.codepoint();
        boolean ok = field == Field.COUNT ? Character.isDigit(c) : Character.isDigit(c) || ".,kmbKMB".indexOf(c) >= 0;
        if (ok && input.length() < 12) input += c;
        return true;
    }

    @Override
    public void close() {
        commit();
        client.setScreen(parent);
    }
}

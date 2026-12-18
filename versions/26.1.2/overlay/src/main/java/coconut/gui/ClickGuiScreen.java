package coconut.gui;

import coconut.Coconut;
import coconut.config.Config;
import coconut.config.ConfigManager;
import coconut.module.Categories;
import coconut.module.Category;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.modules.player.NameProtect;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

/**
 * Die ClickGUI: ein Fenster mit Seitenleiste fuer die Kategorien, oben ein
 * Breadcrumb, drei Knoepfe (Allgemeine Einstellungen, Configs, Keybinds) und die
 * Suche, darunter die Module als Zeilen.
 *
 * <ul>
 *   <li>Linksklick auf ein Modul schaltet es um</li>
 *   <li>Rechtsklick oder "…" oeffnet seine Settings</li>
 *   <li>Mittelklick startet die Tastenbelegung</li>
 *   <li>Tippen sucht sofort ueber alle Kategorien</li>
 *   <li>ESC leert die Suche, geht aus den Settings zurueck und schliesst erst dann</li>
 * </ul>
 *
 * Waehrend eine Taste belegt wird, wird nichts in die Suche getippt.
 */
public class ClickGuiScreen extends CoconutScreen {
    private enum View { CATEGORY, GENERAL, CONFIGS, KEYBINDS, MODULE, BUILDER, MINER }
    private enum Focus { SEARCH, CONFIG_NAME, NONE }

    private static final int WINDOW_W = 540;
    private static final int WINDOW_H = 330;
    private static final int PAD = 10;
    private static final int SIDEBAR_W = 122;
    private static final int SIDEBAR_COLLAPSED_W = 38;
    private static final int TOP_H = 24;
    private static final int ROW_H = 24;
    private static final int ROW_GAP = 6;
    private static final int SECTION_H = 20;
    private static final int SEARCH_W = 150;

    private static final Identifier STEVE = Identifier.fromNamespaceAndPath("coconut", "textures/steve.png");
    private static final Identifier LOGO = Identifier.fromNamespaceAndPath("coconut", "textures/gui/logo.png");

    // gespeicherter Zustand
    private static String savedCategory = null;
    private static boolean savedCollapsed = false;

    private Category category;
    private boolean collapsed;
    private View view = View.CATEGORY;
    private Module openModule;
    private SettingsView settingsView;
    private final coconut.builder.gui.BuilderView builderView = new coconut.builder.gui.BuilderView(false);
    private final coconut.builder.gui.BuilderView minerView = new coconut.builder.gui.BuilderView(true);

    private Focus focus = Focus.SEARCH;
    private String search = "";
    private String configName = "";
    private String configMessage = "";
    private int listScroll;
    private int listContentHeight;

    // Geometrie des aktuellen Frames - Render und Klicks rechnen damit
    private int wx, wy, ww, wh;
    private int sx, sy, sw, sh;
    private int cx, cy, cw;
    private int bodyY, bodyH;
    private final List<RowHit> rows = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();

    private record RowHit(Module module, int x, int y, int w, int h, int actionX, Keybind key, Runnable clear) {
        RowHit(Module module, int x, int y, int w, int h, int actionX) {
            this(module, x, y, w, h, actionX, null, null);
        }
    }

    /** Eine Zeile der Tastenuebersicht: die Aktivierungstaste eines Moduls oder eine Taste aus seinen Einstellungen. */
    private record KeyEntry(Module module, Keybind keybind, String label, Runnable clear) {}

    private record Hit(int x, int y, int w, int h, Runnable left, Runnable right, String tooltip) {
        Hit(int x, int y, int w, int h, Runnable left, String tooltip) {
            this(x, y, w, h, left, null, tooltip);
        }

        boolean contains(double mx, double my) {
            return Theme.hovered(mx, my, x, y, w, h);
        }
    }

    /** Wohin es beim Schliessen zurueckgeht - im Spiel niemand, im Hauptmenue das Menue. */
    private final Screen parent;

    public ClickGuiScreen() {
        this(null);
    }

    public ClickGuiScreen(Screen parent) {
        super(Component.literal(Coconut.NAME));
        this.parent = parent;
        collapsed = savedCollapsed;
        category = findCategory(savedCategory);
    }


    private static Category findCategory(String name) {
        Category first = null;
        for (Category c : Categories.ALL) {
            if (Modules.getGroup(c).isEmpty() || c == Categories.Builder) continue; // Builder hat eigene Tabs
            if (first == null) first = c;
            if (c.name.equals(name)) return c;
        }
        return first;
    }

    @Override
    protected int preferredWidth() {
        return WINDOW_W;
    }

    @Override
    protected int preferredHeight() {
        return WINDOW_H;
    }

    // ------------------------------------------------------------------ Navigation

    private void showCategory(Category c) {
        category = c;
        view = View.CATEGORY;
        openModule = null;
        settingsView = null;
        search = "";
        focus = Focus.SEARCH;
        listScroll = 0;
    }

    private void showView(View v) {
        if (view == v && v != View.CATEGORY) {
            showCategory(category);
            return;
        }
        view = v;
        openModule = null;
        search = "";
        listScroll = 0;
        configMessage = "";
        focus = v == View.CONFIGS ? Focus.CONFIG_NAME
            : isBuilderView(v) ? Focus.NONE : Focus.SEARCH;
        settingsView = v == View.GENERAL ? new SettingsView(generalSections()) : null;
        if (v == View.BUILDER) builderView.opened();
        if (v == View.MINER) minerView.opened();
    }

    private void openModule(Module module) {
        openModule = module;
        view = View.MODULE;
        category = module.category;
        search = "";
        focus = Focus.SEARCH;

        List<SettingsView.Section> sections = new ArrayList<>();
        List<SettingWidget> head = new ArrayList<>();
        head.add(new ModuleWidgets.Enabled(module));
        head.add(new ModuleWidgets.Bind(module));
        head.add(new ModuleWidgets.Hold(module));
        sections.add(new SettingsView.Section(null, head));

        for (SettingGroup group : module.settings) {
            List<SettingWidget> widgets = new ArrayList<>();
            for (Setting<?> setting : group) {
                SettingWidget w = SettingWidgets.create(setting);
                if (w != null) widgets.add(w);
            }
            if (!widgets.isEmpty()) sections.add(new SettingsView.Section(group.name, widgets, group));
        }

        settingsView = new SettingsView(sections);
    }

    /**
     * Allgemeine Einstellungen - ein Abschnitt pro Settinggruppe der {@link Config}.
     * Eine neue globale Option braucht deshalb keine Zeile hier.
     */
    private static List<SettingsView.Section> generalSections() {
        List<SettingsView.Section> sections = new ArrayList<>();

        for (SettingGroup group : Config.get().settings) {
            if (group == Config.get().statisticsSettings) continue;
            SettingsView.Section section = settingSection(group);
            if (!section.widgets().isEmpty()) sections.add(section);
        }
        return sections;
    }

    private static SettingsView.Section settingSection(SettingGroup group) {
        List<SettingWidget> widgets = new ArrayList<>();
        for (Setting<?> setting : group) {
            SettingWidget widget = SettingWidgets.create(setting);
            if (widget != null) widgets.add(widget);
        }
        return new SettingsView.Section(group.name, widgets, group);
    }

    private static boolean isBuilderView(View v) {
        return v == View.BUILDER || v == View.MINER;
    }

    /** Die gerade offene Builder-Ansicht (Auto Builder oder Abbau), sonst null. */
    private coconut.builder.gui.BuilderView activeBuilder() {
        return view == View.BUILDER ? builderView : view == View.MINER ? minerView : null;
    }

    private boolean builderHasFocus() {
        coconut.builder.gui.BuilderView b = activeBuilder();
        return b != null && b.hasFocus();
    }

    private void goBack() {
        if (view != View.CATEGORY) showCategory(category);
    }

    private List<Module> listedModules() {
        List<Module> out = new ArrayList<>();
        String q = search.trim().toLowerCase(Locale.ROOT);

        if (!q.isEmpty()) {
            for (Module m : Modules.getAll()) {
                if (m.title.toLowerCase(Locale.ROOT).contains(q)
                    || m.name.toLowerCase(Locale.ROOT).contains(q)
                    || (m.description != null && m.description.toLowerCase(Locale.ROOT).contains(q))) {
                    out.add(m);
                }
            }
            out.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
            return out;
        }

        if (category != null) out.addAll(Modules.getGroup(category));
        return out;
    }

    private boolean showsModuleList() {
        return !search.isBlank() || view == View.CATEGORY;
    }

    // ------------------------------------------------------------------ Layout

    private void layout() {
        ww = WINDOW_W;
        wh = WINDOW_H;
        wx = (uiWidth() - ww) / 2;
        wy = (uiHeight() - wh) / 2;

        sw = collapsed ? SIDEBAR_COLLAPSED_W : SIDEBAR_W;
        sx = wx + PAD;
        sy = wy + PAD;
        sh = wh - PAD * 2;

        cx = sx + sw + PAD;
        cy = wy + PAD;
        cw = wx + ww - PAD - cx;

        bodyY = cy + TOP_H + PAD;
        bodyH = wy + wh - PAD - bodyY;
    }

    // ------------------------------------------------------------------ Render

    @Override
    protected void renderUi(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        layout();
        hits.clear();
        rows.clear();

        Theme.card(ctx, wx, wy, ww, wh, Theme.WINDOW_RADIUS, Theme.WINDOW, Theme.BORDER);
        // Kantig: eine Akzentlinie als Kopfkante des Fensters
        if (Theme.design == Config.GuiDesign.Kantig) Theme.rect(ctx, wx, wy, ww, 2, Theme.ACCENT);

        renderSidebar(ctx, mouseX, mouseY);
        renderTopBar(ctx, mouseX, mouseY);

        switch (view) {
            case CONFIGS -> renderConfigs(ctx, mouseX, mouseY);
            case KEYBINDS -> renderKeybinds(ctx, mouseX, mouseY);
            case BUILDER -> builderView.render(ctx, cx, bodyY, cw, bodyH, mouseX, mouseY);
            case MINER -> minerView.render(ctx, cx, bodyY, cw, bodyH, mouseX, mouseY);
            default -> {
                if (showsModuleList()) {
                    renderModuleList(ctx, mouseX, mouseY);
                } else if (settingsView != null) {
                    if (view == View.MODULE && openModule != null) renderModuleHeader(ctx, mouseX, mouseY);
                    int top = view == View.MODULE ? bodyY + 30 : bodyY;
                    settingsView.render(ctx, cx, top, cw, wy + wh - PAD - top, mouseX, mouseY);
                }
            }
        }

        String tooltip = tooltipAt(mouseX, mouseY);
        if (tooltip != null && !tooltip.isBlank()) renderTooltip(ctx, tooltip, mouseX, mouseY);
    }

    private void renderSidebar(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        Theme.card(ctx, sx, sy, sw, sh, 10, Theme.SURFACE, Theme.BORDER_SOFT);

        // Marke: das Logo-Bild
        int brandY = sy + 16;
        int logo = 18;
        ctx.blit(RenderPipelines.GUI_TEXTURED, LOGO, sx + 10, brandY - logo / 2, 0, 0, logo, logo, logo, logo);
        if (!collapsed) Theme.text(ctx, spaced(Coconut.NAME.toUpperCase()), sx + 33, brandY - 4, Theme.TEXT);

        // Kategorien
        int iy = sy + 36;
        for (Category c : Categories.ALL) {
            if (Modules.getGroup(c).isEmpty() || c == Categories.Builder) continue; // Builder hat eigene Tabs

            int ix = sx + 6, iw = sw - 12, ih = 20;
            boolean selected = c.equals(category) && (view == View.CATEGORY || view == View.MODULE) && search.isBlank();
            boolean hover = Theme.hovered(mouseX, mouseY, ix, iy, iw, ih);

            if (selected) {
                switch (Theme.design) {
                    case Kantig -> {
                        Theme.rect(ctx, ix, iy, iw, ih, Theme.CARD_HOVER);
                        Theme.rect(ctx, ix, iy, 2, ih, Theme.ACCENT);
                    }
                    case Glas -> Theme.round(ctx, ix, iy, iw, ih, 7, Theme.ACCENT_SOFT);
                    default -> Theme.card(ctx, ix, iy, iw, ih, 7, Theme.CARD_HOVER, Theme.BORDER);
                }
            } else if (hover) {
                Theme.round(ctx, ix, iy, iw, ih, 7, Theme.CARD);
            }

            // Kategorie-Icons bleiben in der Seitenleiste
            Icons.item(ctx, c.icon(), ix + 12, iy + ih / 2f, 11);
            if (!collapsed) {
                int active = countActive(c);
                Theme.textCentered(ctx, c.name, ix + 23, iy, ih, selected ? Theme.TEXT : Theme.TEXT_DIM);
                if (active > 0) {
                    String n = String.valueOf(active);
                    int bw = Theme.textWidth(n) + 8;
                    Theme.round(ctx, ix + iw - bw - 4, iy + 5, bw, 10, 5, Theme.ACCENT_SOFT);
                    Theme.text(ctx, n, ix + iw - bw, iy + 6, Theme.ACCENT);
                }
            }

            final Category target = c;
            hits.add(new Hit(ix, iy, iw, ih, () -> showCategory(target), collapsed ? c.name : null));
            iy += ih + 3;
        }

        // Builder-Werkzeuge: eigene Tabs, aufgebaut wie das alte Builder-Fenster
        Theme.rect(ctx, sx + 12, iy + 4, sw - 24, 1, Theme.BORDER_SOFT);
        renderToolLink(ctx, sx + 6, iy + 9, sw - 12, mouseX, mouseY, View.BUILDER, "Auto Builder",
            net.minecraft.world.item.Items.BRICKS.getDefaultInstance());
        renderToolLink(ctx, sx + 6, iy + 32, sw - 12, mouseX, mouseY, View.MINER, "Abbau",
            net.minecraft.world.item.Items.DIAMOND_PICKAXE.getDefaultInstance());

        // Unten: Seitenleiste einklappen und Spieler
        int toggleY = sy + sh - 50;
        int toggleX = sx + 8;
        boolean toggleHover = Theme.hovered(mouseX, mouseY, toggleX, toggleY, 20, 20);
        if (toggleHover) Theme.round(ctx, toggleX, toggleY, 20, 20, 6, Theme.CARD_HOVER);
        Icons.sidebar(ctx, toggleX + 10, toggleY + 10, 10, toggleHover ? Theme.TEXT : Theme.TEXT_DIM);
        hits.add(new Hit(toggleX, toggleY, 20, 20, () -> collapsed = !collapsed,
            collapsed ? "Seitenleiste ausklappen" : "Seitenleiste einklappen"));

        int py = sy + sh - 26;
        int head = 18;
        Theme.round(ctx, sx + 8, py - 1, head + 2, head + 2, 5, Theme.BORDER_SOFT);
        drawHead(ctx, sx + 9, py, head);
        if (!collapsed) {
            // Name Protect gilt auch hier - die GUI zeichnet mit eigener Schrift, am Minecraft-Text vorbei
            String name = Modules.get(NameProtect.class).replacePlain(minecraft.getUser().getName());
            Theme.textTrimmed(ctx, name, sx + 34, py + (head - Theme.FONT_HEIGHT) / 2, sw - 42, Theme.TEXT);
        }
    }

    private void renderToolLink(GuiGraphicsExtractor ctx, int x, int y, int width, int mouseX, int mouseY,
                                View target, String label, net.minecraft.world.item.ItemStack icon) {
        boolean selected = view == target;
        boolean hover = Theme.hovered(mouseX, mouseY, x, y, width, 20);
        if (selected) {
            switch (Theme.design) {
                case Kantig -> {
                    Theme.rect(ctx, x, y, width, 20, Theme.CARD_HOVER);
                    Theme.rect(ctx, x, y, 2, 20, Theme.ACCENT);
                }
                case Glas -> Theme.round(ctx, x, y, width, 20, 7, Theme.ACCENT_SOFT);
                default -> Theme.card(ctx, x, y, width, 20, 7, Theme.CARD_HOVER, Theme.BORDER);
            }
        } else if (hover) {
            Theme.round(ctx, x, y, width, 20, 7, Theme.CARD);
        }
        Icons.item(ctx, icon, x + 12, y + 10f, 11);
        if (!collapsed) Theme.textCentered(ctx, label, x + 23, y, 20, selected ? Theme.TEXT : Theme.TEXT_DIM);
        hits.add(new Hit(x, y, width, 20, () -> showView(target), collapsed ? label : null));
    }

    private void drawHead(GuiGraphicsExtractor ctx, int x, int y, int size) {
        if (minecraft.player != null) {
            PlayerFaceExtractor.extractRenderState(ctx, minecraft.player.getSkin(), x, y, size);
        } else {
            ctx.blit(RenderPipelines.GUI_TEXTURED, STEVE, x, y, 0, 0, size, size, size, size);
        }
    }

    private void renderTopBar(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int x = cx;
        int y = cy;

        boolean stats = isBuilderView(view);
        int searchX = cx + cw - (stats ? 0 : SEARCH_W);
        if (!stats) {
            boolean searching = !search.isBlank();
            boolean searchFocus = focus == Focus.SEARCH && !Binder.isBinding();
            Theme.card(ctx, searchX, y, SEARCH_W, TOP_H, 8, Theme.CARD, searching || searchFocus ? Theme.ACCENT : Theme.BORDER);
            Icons.search(ctx, searchX + 13, y + TOP_H / 2f, 9, searching ? Theme.ACCENT : Theme.TEXT_DIM);
            String shown = search.isEmpty() ? "Suchen" : Theme.tail(search, SEARCH_W - 44);
            Theme.textCentered(ctx, shown, searchX + 26, y, TOP_H, search.isEmpty() ? Theme.TEXT_DIM : Theme.TEXT);
            if (searchFocus && (System.currentTimeMillis() / 500) % 2 == 0) {
                int caret = search.isEmpty() ? searchX + 24 : searchX + 26 + Theme.textWidth(shown) + 1;
                Theme.rect(ctx, caret, y + 7, 1, TOP_H - 14, Theme.fade(Theme.TEXT, 0.8));
            }
            if (searching) {
                int clearX = searchX + SEARCH_W - 18;
                boolean over = Theme.hovered(mouseX, mouseY, clearX - 2, y + 4, 16, 16);
                Theme.textCentered(ctx, "×", clearX + 2, y, TOP_H, over ? Theme.TEXT : Theme.TEXT_DIM);
                hits.add(new Hit(clearX - 2, y + 4, 16, 16, () -> { search = ""; focus = Focus.SEARCH; }, "Suche leeren"));
            } else {
                hits.add(new Hit(searchX, y, SEARCH_W, TOP_H, () -> focus = Focus.SEARCH, null));
            }
        }

        // Drei Knoepfe links neben der Suche: Allgemein, Configs, Keybinds
        int bSize = TOP_H;
        int bx = searchX - (stats ? 0 : PAD) - 3 * bSize - 2 * 6;
        iconButton(ctx, bx, y, bSize, mouseX, mouseY, view == View.GENERAL, "Allgemeine Einstellungen",
            c -> Icons.sliders(ctx, bx + bSize / 2f, y + bSize / 2f, 12, c), () -> showView(View.GENERAL));
        int bx2 = bx + bSize + 6;
        iconButton(ctx, bx2, y, bSize, mouseX, mouseY, view == View.CONFIGS, "Configs speichern und laden",
            c -> Icons.disk(ctx, bx2 + bSize / 2f, y + bSize / 2f, 11, c), () -> showView(View.CONFIGS));
        int bx3 = bx2 + bSize + 6;
        iconButton(ctx, bx3, y, bSize, mouseX, mouseY, view == View.KEYBINDS, "Alle Tastenbelegungen",
            c -> Icons.keyboard(ctx, bx3 + bSize / 2f, y + bSize / 2f, 12, c), () -> showView(View.KEYBINDS));

        // Breadcrumb links
        List<String> parts = breadcrumb();
        int maxW = bx - PAD - x;
        int crumbW = 32;
        for (String part : parts) crumbW += Theme.textWidth(part) + 14;
        crumbW = Math.min(crumbW, maxW);

        Theme.card(ctx, x, y, crumbW, TOP_H, 8, Theme.CARD, Theme.BORDER);
        boolean homeHover = Theme.hovered(mouseX, mouseY, x, y, 26, TOP_H);
        Icons.home(ctx, x + 14, y + TOP_H / 2f, 10, homeHover ? Theme.TEXT : Theme.ACCENT);
        hits.add(new Hit(x, y, 26, TOP_H, () -> showCategory(category), "Zurück zur Kategorie"));

        int tx = x + 26;
        int limit = x + crumbW - 8;
        for (int i = 0; i < parts.size(); i++) {
            if (tx >= limit) break;
            Theme.textCentered(ctx, "›", tx, y, TOP_H, Theme.TEXT_DIM);
            tx += 9;
            boolean last = i == parts.size() - 1;
            String part = Theme.trim(parts.get(i), limit - tx);
            int pw = Theme.textWidth(part);
            Theme.textCentered(ctx, part, tx, y, TOP_H, last ? Theme.TEXT : Theme.TEXT_DIM);
            if (!last && view == View.MODULE) hits.add(new Hit(tx - 2, y, pw + 4, TOP_H, () -> showCategory(category), null));
            tx += pw + 5;
        }
    }

    private interface IconPainter {
        void paint(int color);
    }

    private void iconButton(GuiGraphicsExtractor ctx, int x, int y, int size, int mouseX, int mouseY, boolean active,
                            String tooltip, IconPainter icon, Runnable action) {
        boolean hover = Theme.hovered(mouseX, mouseY, x, y, size, size);
        Theme.card(ctx, x, y, size, size, 8,
            active ? Theme.ACCENT_SOFT : hover ? Theme.CARD_HOVER : Theme.CARD,
            active ? Theme.ACCENT : Theme.BORDER);
        icon.paint(active ? Theme.ACCENT : hover ? Theme.TEXT : Theme.TEXT_DIM);
        hits.add(new Hit(x, y, size, size, action, tooltip));
    }

    private List<String> breadcrumb() {
        List<String> parts = new ArrayList<>();
        if (!search.isBlank()) {
            parts.add("Suche");
            return parts;
        }
        switch (view) {
            case GENERAL -> parts.add("Allgemein");
            case CONFIGS -> parts.add("Configs");
            case KEYBINDS -> parts.add("Keybinds");
            case BUILDER -> parts.add("Auto Builder");
            case MINER -> parts.add("Abbau");
            case MODULE -> {
                parts.add(category.name);
                parts.add(openModule.title);
            }
            default -> parts.add(category == null ? "" : category.name);
        }
        return parts;
    }

    // ------------------------------------------------------------------ Modulliste

    private void renderModuleList(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        List<Module> modules = listedModules();
        boolean showCat = !search.isBlank();
        // Abschnitte nur in der Kategorie - in der Suche stehen Module aus allen durcheinander
        boolean sections = !showCat;

        listContentHeight = modules.size() * (ROW_H + ROW_GAP) - ROW_GAP + sectionCount(modules, sections) * SECTION_H;
        listScroll = Mth.clamp(listScroll, 0, Math.max(0, listContentHeight - bodyH));

        if (modules.isEmpty()) {
            String msg = !search.isBlank() ? "Keine Module für „" + search.trim() + "“" : "Keine Module";
            Theme.textMiddle(ctx, msg, cx + cw / 2, bodyY + bodyH / 2 - 4, Theme.TEXT_DIM);
            return;
        }

        int listW = cw - (listContentHeight > bodyH ? 8 : 0);
        ctx.enableScissor(cx, bodyY, cx + cw, bodyY + bodyH);

        int y = bodyY - listScroll;
        String currentSection = null;
        for (Module module : modules) {
            if (sections && module.section != null && !module.section.equals(currentSection)) {
                currentSection = module.section;
                if (y + SECTION_H >= bodyY && y <= bodyY + bodyH) renderSectionHeader(ctx, currentSection, cx, y, listW);
                y += SECTION_H;
            }
            if (y + ROW_H >= bodyY && y <= bodyY + bodyH) renderRow(ctx, module, cx, y, listW, mouseX, mouseY, showCat);
            y += ROW_H + ROW_GAP;
        }

        ctx.disableScissor();
        scrollbar(ctx, listContentHeight);
    }

    /** Wie viele Abschnittsueberschriften die Liste bekommt. */
    private static int sectionCount(List<Module> modules, boolean sections) {
        if (!sections) return 0;
        int count = 0;
        String last = null;
        for (Module m : modules) {
            if (m.section != null && !m.section.equals(last)) count++;
            last = m.section;
        }
        return count;
    }

    /** Ueberschrift eines Abschnitts: Name in Akzentfarbe, dahinter eine feine Linie. */
    private void renderSectionHeader(GuiGraphicsExtractor ctx, String section, int x, int y, int w) {
        int textY = y + SECTION_H - Theme.FONT_HEIGHT - 5;
        Theme.text(ctx, section.toUpperCase(Locale.ROOT), x + 4, textY, Theme.ACCENT);
        int lineX = x + 4 + Theme.textWidth(section.toUpperCase(Locale.ROOT)) + 6;
        Theme.rect(ctx, lineX, textY + Theme.FONT_HEIGHT / 2, x + w - lineX, 1, Theme.BORDER_SOFT == 0 ? Theme.BORDER : Theme.BORDER_SOFT);
    }

    private void renderRow(GuiGraphicsExtractor ctx, Module module, int x, int y, int w, int mouseX, int mouseY, boolean showCat) {
        boolean inBody = mouseY >= bodyY && mouseY < bodyY + bodyH;
        boolean hover = inBody && Theme.hovered(mouseX, mouseY, x, y, w, ROW_H);
        boolean active = module.isActive();

        int fill = active ? Theme.mix(Theme.CARD, Theme.ACCENT_SOFT, 0.7) : hover ? Theme.CARD_HOVER : Theme.CARD;
        int border = active ? Theme.fade(Theme.ACCENT, 0.85) : hover ? Theme.BORDER : Theme.BORDER_SOFT;
        int nameColor = active ? Theme.ACCENT : Theme.TEXT;
        int sideColor = Theme.TEXT;
        int sideDim = Theme.TEXT_DIM;

        switch (Theme.design) {
            // Kantig: aktive Module voll in der Akzentfarbe, Schrift darauf in Kontrast
            case Kantig -> {
                if (active) {
                    fill = hover ? Theme.mix(Theme.ACCENT, 0xFFFFFFFF, 0.12) : Theme.ACCENT;
                    border = Theme.ACCENT_DARK;
                    nameColor = sideColor = Theme.onAccent();
                    sideDim = Theme.fade(Theme.onAccent(), 0.7);
                }
            }
            // Glas: kein Rand, aktive Module leuchten sanft
            case Glas -> {
                if (active) fill = hover ? Theme.mix(Theme.ACCENT_SOFT, Theme.ACCENT, 0.15) : Theme.ACCENT_SOFT;
                border = 0;
            }
            default -> {
            }
        }
        Theme.card(ctx, x, y, w, ROW_H, 8, fill, border);

        int nameX = x + 13;

        // rechts: Einstellungen / Taste
        int moreW = 22;
        int moreX = x + w - 6 - moreW;
        boolean overMore = inBody && Theme.hovered(mouseX, mouseY, moreX, y + 3, moreW, ROW_H - 6);
        if (overMore) Theme.round(ctx, moreX, y + 4, moreW, ROW_H - 8, 5, Theme.CARD_HOVER);
        if (module.keybind.isSet()) {
            String key = Theme.trim(module.keybind.toString(), moreW + 16);
            Theme.textMiddle(ctx, key, moreX + moreW / 2, y + (ROW_H - Theme.FONT_HEIGHT) / 2, sideColor);
        } else {
            Icons.dots(ctx, moreX + moreW / 2f, y + ROW_H / 2f, 11, overMore ? sideColor : sideDim);
        }

        int rightLimit = moreX - 8;

        // Zusatzinfo bzw. Kategorie (bei Suche)
        String extra = showCat ? module.category.name : module.getInfoString();
        if (extra != null && !extra.isEmpty()) {
            String e = Theme.trim(extra, 80);
            int ew = Theme.textWidth(e) + 10;
            int ex = rightLimit - ew;
            Theme.round(ctx, ex, y + 6, ew, ROW_H - 12, (ROW_H - 12) / 2f, Theme.CARD_HOVER);
            Theme.text(ctx, e, ex + 5, y + (ROW_H - Theme.FONT_HEIGHT) / 2, sideDim);
            rightLimit = ex - 6;
        }

        Theme.textTrimmed(ctx, module.title, nameX, y + (ROW_H - Theme.FONT_HEIGHT) / 2,
            rightLimit - nameX, nameColor);

        rows.add(new RowHit(module, x, y, w, ROW_H, moreX));
    }

    private void renderModuleHeader(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int x = cx, y = bodyY;

        // Reset-Knopf rechts oben: setzt alle Settings des Moduls auf Standard
        String label = "Reset";
        int rw = Theme.textWidth(label) + 14;
        int rh = 14;
        int rx = x + cw - rw;
        boolean rhov = Theme.hovered(mouseX, mouseY, rx, y, rw, rh);
        Theme.round(ctx, rx, y, rw, rh, rh / 2f, rhov ? Theme.ACCENT_SOFT : Theme.CARD_HOVER);
        Theme.textMiddle(ctx, label, rx + rw / 2, y + (rh - Theme.FONT_HEIGHT) / 2 + 1, rhov ? Theme.ACCENT : Theme.TEXT);
        Module m = openModule;
        hits.add(new Hit(rx, y, rw, rh, () -> {
            m.settings.reset();
            openModule(m);
        }, "Auf Standard zurücksetzen"));

        Theme.textTrimmed(ctx, openModule.title, x + 4, y + 2, cw - 12 - rw, openModule.isActive() ? Theme.ACCENT : Theme.TEXT);
        if (openModule.description != null) {
            Theme.textTrimmed(ctx, openModule.description, x + 4, y + 14, cw - 8, Theme.TEXT_DIM);
        }
    }

    // ------------------------------------------------------------------ Configs

    private void renderConfigs(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int x = cx, top = bodyY;

        // Namensfeld + Speichern
        int saveW = 78;
        int fieldW = cw - saveW - 6;
        boolean nameFocus = focus == Focus.CONFIG_NAME && !Binder.isBinding();
        Theme.card(ctx, x, top, fieldW, TOP_H, 8, Theme.CARD, nameFocus ? Theme.ACCENT : Theme.BORDER);
        boolean empty = configName.isEmpty();
        String nameShown = empty ? "Name des Profils…" : Theme.tail(configName, fieldW - 20);
        Theme.textCentered(ctx, nameShown, x + 10, top, TOP_H, empty ? Theme.TEXT_DIM : Theme.TEXT);
        if (nameFocus && (System.currentTimeMillis() / 500) % 2 == 0) {
            Theme.rect(ctx, x + 10 + (empty ? 0 : Theme.textWidth(nameShown)) + 1, top + 7, 1, TOP_H - 14, Theme.ACCENT);
        }
        hits.add(new Hit(x, top, fieldW, TOP_H, () -> focus = Focus.CONFIG_NAME, null));

        int saveX = x + fieldW + 6;
        boolean canSave = !ConfigManager.sanitize(configName).isEmpty();
        boolean saveHover = canSave && Theme.hovered(mouseX, mouseY, saveX, top, saveW, TOP_H);
        Theme.card(ctx, saveX, top, saveW, TOP_H, 8, canSave ? (saveHover ? Theme.ACCENT : Theme.ACCENT_SOFT) : Theme.CARD,
            canSave ? Theme.ACCENT : Theme.BORDER_SOFT);
        Theme.textCentered(ctx, "Speichern", saveX + saveW / 2 - Theme.textWidth("Speichern") / 2, top, TOP_H,
            canSave ? (saveHover ? Theme.onAccent() : Theme.ACCENT) : Theme.TEXT_DIM);
        if (canSave) hits.add(new Hit(saveX, top, saveW, TOP_H, this::saveConfig, "Aktuellen Stand unter diesem Namen speichern"));

        // Liste der gespeicherten Profile
        int listTop = top + TOP_H + 8;
        List<String> names = ConfigManager.listSaved();

        if (!configMessage.isEmpty()) {
            Theme.text(ctx, configMessage, x + 2, wy + wh - PAD - 12, Theme.TEXT_DIM);
        }

        int rowH = 22;
        int listBottom = wy + wh - PAD - (configMessage.isEmpty() ? 2 : 16);
        listContentHeight = names.size() * (rowH + 5);
        int viewH = listBottom - listTop;
        listScroll = Mth.clamp(listScroll, 0, Math.max(0, listContentHeight - viewH));

        if (names.isEmpty()) {
            Theme.textMiddle(ctx, "Noch keine gespeicherten Profile", x + cw / 2, listTop + viewH / 2 - 4, Theme.TEXT_DIM);
            return;
        }

        ctx.enableScissor(x, listTop, x + cw, listBottom);
        int rowW = cw - (listContentHeight > viewH ? 8 : 0);
        int ry = listTop - listScroll;
        for (String name : names) {
            if (ry + rowH >= listTop && ry <= listBottom) {
                boolean hover = Theme.hovered(mouseX, mouseY, x, ry, rowW, rowH) && mouseY >= listTop && mouseY < listBottom;
                Theme.card(ctx, x, ry, rowW, rowH, 7, hover ? Theme.CARD_HOVER : Theme.CARD, Theme.BORDER_SOFT);
                Theme.textTrimmed(ctx, name, x + 10, ry + (rowH - Theme.FONT_HEIGHT) / 2, rowW - 130, Theme.TEXT);

                int delX = x + rowW - 26;
                int loadX = delX - 58;
                boolean loadHover = hover && Theme.hovered(mouseX, mouseY, loadX, ry + 3, 54, rowH - 6);
                Theme.round(ctx, loadX, ry + 3, 54, rowH - 6, 5, loadHover ? Theme.ACCENT_SOFT : Theme.CARD_HOVER);
                Theme.textCentered(ctx, "Laden", loadX + 27 - Theme.textWidth("Laden") / 2, ry + 3, rowH - 6, Theme.ACCENT);

                boolean delHover = hover && Theme.hovered(mouseX, mouseY, delX, ry + 3, 20, rowH - 6);
                Theme.textCentered(ctx, "×", delX + 8, ry + 3, rowH - 6, delHover ? Theme.DANGER : Theme.TEXT_DIM);

                if (mouseY >= listTop && mouseY < listBottom) {
                    final String n = name;
                    hits.add(new Hit(loadX, ry + 3, 54, rowH - 6, () -> loadConfig(n), "Dieses Profil laden"));
                    hits.add(new Hit(delX, ry + 3, 20, rowH - 6, () -> deleteConfig(n), "Profil löschen"));
                }
            }
            ry += rowH + 5;
        }
        ctx.disableScissor();

        if (listContentHeight > viewH) {
            int bar = Math.max(16, viewH * viewH / listContentHeight);
            int barY = listTop + (viewH - bar) * listScroll / Math.max(1, listContentHeight - viewH);
            Theme.round(ctx, x + cw - 3, barY, 3, bar, 1.5f, Theme.BORDER);
        }
    }

    private void saveConfig() {
        if (ConfigManager.saveAs(configName)) {
            configMessage = "Gespeichert: " + ConfigManager.sanitize(configName);
            configName = "";
        } else {
            configMessage = "Speichern fehlgeschlagen";
        }
    }

    private void loadConfig(String name) {
        configMessage = ConfigManager.loadNamed(name) ? "Geladen: " + name : "Laden fehlgeschlagen";
    }

    private void deleteConfig(String name) {
        ConfigManager.delete(name);
        configMessage = "Gelöscht: " + name;
        listScroll = 0;
    }

    // ------------------------------------------------------------------ Keybinds

    /**
     * Alle belegten Tasten - nicht nur die, die ein Modul an- und ausschalten, sondern auch
     * die aus seinen Einstellungen (etwa die Blick-Taste von Auto Invsee). Die stehen dann
     * als "Modul › Taste" in der Liste.
     */
    private List<KeyEntry> boundKeys() {
        List<KeyEntry> out = new ArrayList<>();

        for (Module m : Modules.getAll()) {
            if (m.keybind.isSet()) out.add(new KeyEntry(m, m.keybind, m.title, m.keybind::reset));

            for (SettingGroup group : m.settings) {
                for (Setting<?> setting : group) {
                    if (setting instanceof KeybindSetting key && key.get().isSet()) {
                        out.add(new KeyEntry(m, key.get(), m.title + " › " + key.title, key::reset));
                    }
                }
            }
        }

        out.sort((a, b) -> a.label().compareToIgnoreCase(b.label()));
        return out;
    }

    private void renderKeybinds(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        int x = cx;
        List<KeyEntry> bound = boundKeys();

        if (bound.isEmpty()) {
            Theme.textMiddle(ctx, "Noch keine Tastenbelegung", x + cw / 2, bodyY + bodyH / 2 - 12, Theme.TEXT);
            Theme.textMiddle(ctx, "Im Modul mit Mittelklick eine Taste belegen", x + cw / 2, bodyY + bodyH / 2 + 2, Theme.TEXT_DIM);
            return;
        }

        listContentHeight = bound.size() * (ROW_H + ROW_GAP) - ROW_GAP;
        listScroll = Mth.clamp(listScroll, 0, Math.max(0, listContentHeight - bodyH));

        int listW = cw - (listContentHeight > bodyH ? 8 : 0);
        ctx.enableScissor(x, bodyY, x + cw, bodyY + bodyH);

        int y = bodyY - listScroll;
        for (KeyEntry entry : bound) {
            if (y + ROW_H >= bodyY && y <= bodyY + bodyH) renderKeybindRow(ctx, entry, x, y, listW, mouseX, mouseY);
            y += ROW_H + ROW_GAP;
        }
        ctx.disableScissor();
        scrollbar(ctx, listContentHeight);
    }

    private void renderKeybindRow(GuiGraphicsExtractor ctx, KeyEntry entry, int x, int y, int w, int mouseX, int mouseY) {
        Module module = entry.module();
        boolean inBody = mouseY >= bodyY && mouseY < bodyY + bodyH;
        boolean hover = inBody && Theme.hovered(mouseX, mouseY, x, y, w, ROW_H);
        Theme.card(ctx, x, y, w, ROW_H, 8, hover ? Theme.CARD_HOVER : Theme.CARD, hover ? Theme.BORDER : Theme.BORDER_SOFT);

        boolean binding = Binder.isBinding(entry.keybind());
        Theme.textTrimmed(ctx, entry.label(), x + 13, y + (ROW_H - Theme.FONT_HEIGHT) / 2, w - 130,
            module.isActive() ? Theme.ACCENT : Theme.TEXT);
        Theme.textTrimmed(ctx, module.category.name, x + 13 + Theme.textWidth(Theme.trim(entry.label(), w - 130)) + 8,
            y + (ROW_H - Theme.FONT_HEIGHT) / 2, 70, Theme.TEXT_DIM);

        // Taste als Pille rechts
        String key = binding ? "Taste drücken…" : entry.keybind().toString();
        int pillW = Theme.textWidth(key) + 16;
        int pillX = x + w - 8 - pillW;
        boolean pillHover = inBody && Theme.hovered(mouseX, mouseY, pillX, y + 4, pillW, ROW_H - 8);
        Theme.round(ctx, pillX, y + 4, pillW, ROW_H - 8, (ROW_H - 8) / 2f,
            binding ? Theme.ACCENT_SOFT : pillHover ? Theme.CARD_HOVER : Theme.TRACK);
        Theme.textCentered(ctx, key, pillX + 8, y, ROW_H, binding ? Theme.ACCENT : Theme.TEXT);

        rows.add(new RowHit(module, x, y, w, ROW_H, pillX, entry.keybind(), entry.clear()));
    }

    // ------------------------------------------------------------------ gemeinsame Teile

    private void scrollbar(GuiGraphicsExtractor ctx, int contentHeight) {
        if (contentHeight <= bodyH) return;
        int bar = Math.max(16, bodyH * bodyH / contentHeight);
        int barY = bodyY + (bodyH - bar) * listScroll / Math.max(1, contentHeight - bodyH);
        Theme.round(ctx, cx + cw - 3, barY, 3, bar, 1.5f, Theme.BORDER);
    }

    private void renderTooltip(GuiGraphicsExtractor ctx, String text, int mouseX, int mouseY) {
        int maxW = 200;
        List<String> lines = wrap(text, maxW - 12);
        int w = 0;
        for (String line : lines) w = Math.max(w, Theme.textWidth(line));
        w += 12;
        int h = lines.size() * 10 + 8;

        int x = Math.min(mouseX + 10, uiWidth() - w - 4);
        int y = Math.min(mouseY + 10, uiHeight() - h - 4);
        Theme.card(ctx, x, y, w, h, 6, Theme.TOOLTIP, Theme.BORDER);
        for (int i = 0; i < lines.size(); i++) Theme.text(ctx, lines.get(i), x + 6, y + 5 + i * 10, Theme.TEXT);
    }

    private static List<String> wrap(String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (Theme.textWidth(candidate) > maxWidth && !line.isEmpty()) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(candidate);
            }
            if (lines.size() >= 4) break;
        }
        if (!line.isEmpty() && lines.size() < 5) lines.add(line.toString());
        return lines;
    }

    private String tooltipAt(int mouseX, int mouseY) {
        for (Hit hit : hits) {
            if (hit.tooltip() != null && hit.contains(mouseX, mouseY)) return hit.tooltip();
        }
        if (view == View.KEYBINDS) {
            for (RowHit row : rows) {
                if (Theme.hovered(mouseX, mouseY, row.x(), row.y(), row.w(), row.h())) {
                    return mouseX >= row.actionX() ? "Linksklick: neu belegen · Rechtsklick: löschen" : row.module().description;
                }
            }
        } else if (showsModuleList()) {
            if (mouseY < bodyY || mouseY >= bodyY + bodyH) return null;
            for (RowHit row : rows) {
                if (!Theme.hovered(mouseX, mouseY, row.x(), row.y(), row.w(), row.h())) continue;
                if (mouseX >= row.actionX()) return "Settings öffnen · Mittelklick: Taste belegen";
                return row.module().description;
            }
        } else if (settingsView != null) {
            return settingsView.tooltip(mouseX, mouseY);
        }
        return null;
    }

    private int countActive(Category c) {
        int n = 0;
        for (Module m : Modules.getGroup(c)) if (m.isActive()) n++;
        return n;
    }

    private static String spaced(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(c);
        }
        return sb.toString();
    }

    private boolean settingsHasFocus() {
        return settingsView != null && settingsView.hasFocus();
    }

    // ------------------------------------------------------------------ Eingabe

    @Override
    protected boolean onClick(double mx, double my, int button) {
        if (Binder.mouseClicked(button)) return true;

        if (button == 0) {
            for (Hit hit : hits) {
                if (hit.contains(mx, my)) {
                    hit.left().run();
                    return true;
                }
            }
        } else if (button == 1) {
            for (Hit hit : hits) {
                if (hit.contains(mx, my) && hit.right() != null) {
                    hit.right().run();
                    return true;
                }
            }
        }

        if (activeBuilder() != null) return activeBuilder().mouseClicked(mx, my, button);

        if (view == View.KEYBINDS) {
            for (RowHit row : rows) {
                if (!Theme.hovered(mx, my, row.x(), row.y(), row.w(), row.h())) continue;
                Module module = row.module();
                if (mx >= row.actionX()) {
                    if (button == 0) Binder.start(row.key());
                    else if (button == 1) row.clear().run();
                } else if (button == 0) {
                    openModule(module);
                }
                return true;
            }
            return false;
        }

        if (showsModuleList()) {
            if (my < bodyY || my >= bodyY + bodyH) return false;
            for (RowHit row : rows) {
                if (!Theme.hovered(mx, my, row.x(), row.y(), row.w(), row.h())) continue;
                Module module = row.module();

                if (button == 2) {
                    Binder.start(module.keybind);
                } else if (button == 1 || (button == 0 && mx >= row.actionX())) {
                    openModule(module);
                } else if (button == 0) {
                    module.toggle();
                    module.sendToggledMsg();
                }
                return true;
            }
            return false;
        }

        return settingsView != null && settingsView.mouseClicked(mx, my, button);
    }

    @Override
    protected void onRelease(double mx, double my, int button) {
        if (activeBuilder() != null) activeBuilder().mouseReleased();
        if (settingsView != null) settingsView.mouseReleased(mx, my, button);
    }

    @Override
    protected void onDrag(double mx, double my) {
        if (activeBuilder() != null) activeBuilder().mouseDragged(mx, my);
        if (settingsView != null) settingsView.mouseDragged(mx, my);
    }

    @Override
    protected boolean onScroll(double mx, double my, double amount) {
        if (activeBuilder() != null) return activeBuilder().mouseScrolled(mx, my, amount);
        if (view == View.CONFIGS || view == View.KEYBINDS) {
            listScroll = Mth.clamp(listScroll - (int) (amount * 18), 0, Math.max(0, listContentHeight - bodyH));
            return true;
        }
        if (showsModuleList()) {
            if (!Theme.hovered(mx, my, cx, bodyY, cw, bodyH)) return false;
            listScroll = Mth.clamp(listScroll - (int) (amount * 18), 0, Math.max(0, listContentHeight - bodyH));
            return true;
        }
        return settingsView != null && settingsView.mouseScrolled(mx, my, amount);
    }

    @Override
    protected boolean onKey(KeyEvent input) {
        if (Binder.keyPressed(input)) return true;

        if (settingsHasFocus() && settingsView.keyPressed(input)) return true;
        if (builderHasFocus() && activeBuilder().keyPressed(input)) return true;

        switch (input.key()) {
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                if (view == View.CONFIGS && !ConfigManager.sanitize(configName).isEmpty()) {
                    saveConfig();
                    return true;
                }
                return false;
            }
            case GLFW.GLFW_KEY_ESCAPE -> {
                if (!search.isEmpty()) {
                    search = "";
                    return true;
                }
                if (view != View.CATEGORY) {
                    goBack();
                    return true;
                }
                return false;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (focus == Focus.CONFIG_NAME && view == View.CONFIGS) {
                    if (!configName.isEmpty()) configName = configName.substring(0, configName.length() - 1);
                    return true;
                }
                if (!search.isEmpty()) {
                    search = search.substring(0, search.length() - 1);
                    listScroll = 0;
                    return true;
                }
                if (view == View.MODULE) {
                    goBack();
                    return true;
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    @Override
    protected boolean onChar(CharacterEvent input) {
        // Waehrend eine Taste belegt wird, wird nichts getippt - und das Zeichen der
        // gerade belegten Taste kommt erst nach dem Tastendruck an, gehoert aber dazu
        if (Binder.isBinding() || Binder.consumeChar()) return true;

        if (settingsHasFocus()) return settingsView.charTyped(input);
        if (builderHasFocus()) return activeBuilder().charTyped(input);

        char c = (char) input.codepoint();
        if (c < ' ') return false;

        if (view == View.CONFIGS && focus == Focus.CONFIG_NAME) {
            if (configName.length() < 40) configName += c;
            return true;
        }

        if (focus == Focus.SEARCH) {
            if (search.isEmpty() && c == ' ') return true;
            search += c;
            listScroll = 0;
            return true;
        }
        return false;
    }

    /**
     * Ohne den Rueckweg landet man aus dem Hauptmenue heraus im Nichts: Vanilla schliesst
     * einen Screen, indem es gar keinen mehr setzt - im Spiel stimmt das, davor nicht.
     */
    @Override
    public void onClose() {
        Binder.cancel();
        remember();

        if (minecraft != null && parent != null) minecraft.setScreen(parent);
        else super.onClose();
    }

    @Override
    public void removed() {
        remember();
    }

    private void remember() {
        if (category != null) savedCategory = category.name;
        savedCollapsed = collapsed;
    }

    // ------------------------------------------------------------------ Config

    public static CompoundTag toTag() {
        CompoundTag tag = new CompoundTag();
        if (savedCategory != null) tag.putString("category", savedCategory);
        tag.putBoolean("collapsed", savedCollapsed);
        return tag;
    }

    public static void fromTag(CompoundTag tag) {
        savedCategory = tag.getStringOr("category", null);
        savedCollapsed = tag.getBooleanOr("collapsed", false);
    }
}

package coconut.builder.gui;

import org.joml.Matrix3x2fStack;
import org.lwjgl.glfw.GLFW;
import coconut.builder.build.Builder;
import coconut.builder.config.BuilderConfig;
import coconut.builder.store.BuilderStore;
import coconut.builder.litematica.LitematicaSource;
import coconut.builder.mine.MineSelection;
import coconut.builder.restock.RestockManager;
import coconut.builder.schematic.CaptureSelection;
import coconut.builder.schematic.Schematic;
import coconut.builder.schematic.SchematicFiles;
import coconut.builder.schematic.SchematicLoader;
import coconut.builder.schematic.SchematicWriter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Die Tabs "Auto Builder" und "Abbau" der Coconut-ClickGUI - aufgebaut wie das fruehere
 * Builder-Fenster (Karten, Abschnitte, Schalter), gezeichnet mit dem Coconut-Theme in den
 * Inhaltsbereich der ClickGUI. Gezeichnet wird "sofort": jedes Element merkt sich beim
 * Zeichnen seine Klickflaeche, Klicks laufen danach ueber diese Liste.
 *
 * <p>Der Tab "Auto Builder" hat oben eine Reiterleiste (Schematic, Material, Einstellungen,
 * Kisten, Speichern) und rechts Starten/Stoppen; der Tab "Abbau" zeigt nur den Abbau.
 */
public class BuilderView {
    private enum Tab {
        SCHEMATIC("Schematic", Items.BRICKS),
        MATERIAL("Material", Items.BUNDLE),
        SETTINGS("Einstellungen", Items.COMPARATOR),
        CHESTS("Kisten", Items.CHEST),
        MINE("Abbau", Items.DIAMOND_PICKAXE),
        SAVE("Speichern", Items.WRITABLE_BOOK);

        final String title;
        final ItemStack icon;

        Tab(String title, Item icon) {
            this.title = title;
            this.icon = new ItemStack(icon);
        }
    }

    private enum Style { NORMAL, ACCENT, DANGER, DISABLED }

    private record Hit(int x, int y, int w, int h, Runnable action, String tooltip) {}
    private record SliderHit(int x, int y, int w, int h, int min, int max, IntConsumer set) {}

    private static Tab lastTab = Tab.SCHEMATIC;
    private static final Tab[] BUILD_TABS = {Tab.SCHEMATIC, Tab.MATERIAL, Tab.SETTINGS, Tab.CHESTS, Tab.SAVE};

    private static final int WINDOW_W = 470;
    private static final int WINDOW_H = 300;
    private static final int PAD = 10;
    private static final int SIDEBAR_W = 118;
    private static final int TOP_H = 24;
    private static final int ROW_H = 20;
    private static final int GAP = 5;
    private static final int SECTION_H = 18;
    private static final int INSET = 10;
    private static final double LOOK_RANGE = 64.0;

    private final List<Hit> hits = new ArrayList<>();
    private final List<SliderHit> sliders = new ArrayList<>();
    private SliderHit dragging;
    private boolean inBody;

    private Tab tab;
    private final Minecraft client = Minecraft.getInstance();
    private final boolean mineOnly;
    private int vx, vy, vw, vh, cx, cy, cw, bodyY, bodyH;
    private int scroll;
    private int contentH;

    private List<String> files = List.of();
    private String captureName = "";
    private boolean nameFocus;
    private String message;
    private boolean messageBad;
    private long messageUntil;

    /** {@code mineOnly}: Tab "Abbau", sonst Tab "Auto Builder". */
    public BuilderView(boolean mineOnly) {
        this.mineOnly = mineOnly;
        this.tab = mineOnly ? Tab.MINE : lastTab;
        this.files = SchematicFiles.list();
    }

    /** Beim Oeffnen des Tabs: Dateiliste neu einlesen. */
    public void opened() {
        files = SchematicFiles.list();
        nameFocus = false;
    }

    public boolean hasFocus() {
        return nameFocus;
    }

    private void layout(int x, int y, int w, int h) {
        vx = x;
        vy = y;
        vw = w;
        vh = h;
        cx = x;
        cy = y;
        cw = w;
        bodyY = mineOnly ? y : y + TOP_H + PAD;
        bodyH = y + h - bodyY;
    }

    // ------------------------------------------------------------------ Render

    /** In den Inhaltsbereich der ClickGUI zeichnen (Koordinaten der ClickGUI). */
    public void render(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int mx, int my) {
        Ui.refresh();
        layout(x, y, w, h);
        hits.clear();
        sliders.clear();

        if (!mineOnly) renderTopBar(ctx, mx, my);

        // Inhalt des Reiters: scrollbar, auf den Koerper beschnitten
        scroll = Mth.clamp(scroll, 0, Math.max(0, contentH - bodyH));
        ctx.enableScissor(cx, bodyY, cx + cw, bodyY + bodyH);
        inBody = true;
        int top = bodyY - scroll;
        int bw = cw - (contentH > bodyH ? 8 : 0);
        int end = switch (tab) {
            case SCHEMATIC -> renderSchematicTab(ctx, cx, top, bw, mx, my);
            case MATERIAL -> renderMaterialTab(ctx, cx, top, bw, mx, my);
            case SETTINGS -> renderSettingsTab(ctx, cx, top, bw, mx, my);
            case CHESTS -> renderChestsTab(ctx, cx, top, bw, mx, my);
            case MINE -> renderMineTab(ctx, cx, top, bw, mx, my);
            case SAVE -> renderSaveTab(ctx, cx, top, bw, mx, my);
        };
        inBody = false;
        ctx.disableScissor();
        contentH = end - top;
        if (contentH > bodyH) {
            int bar = Math.max(16, bodyH * bodyH / contentH);
            int barY = bodyY + (bodyH - bar) * scroll / Math.max(1, contentH - bodyH);
            Ui.round(ctx, cx + cw - 3, barY, 3, bar, 1.5f, Ui.BORDER);
        }

        renderMessage(ctx);
        String tip = tooltipAt(mx, my);
        if (tip != null) renderTooltip(ctx, tip, mx, my);
    }

    /** Reiterleiste links (wie die Kategorien der ClickGUI), Starten/Stoppen rechts. */
    private void renderTopBar(GuiGraphicsExtractor ctx, int mx, int my) {
        Builder b = Builder.INSTANCE;
        boolean running = b.isRunning() && !b.isMining();
        String label = running ? "Stoppen" : "Starten";
        int bw = Ui.width(label) + 28;
        int bx = cx + cw - bw;
        boolean canStart = running || b.placed() != null;
        button(ctx, bx, cy, bw, TOP_H, label, running ? Style.DANGER : canStart ? Style.ACCENT : Style.DISABLED, mx, my,
            () -> {
                if (running) b.stop();
                else {
                    if (b.isRunning()) b.stop();
                    b.start();
                    if (!b.isRunning()) say(b.info(), true);
                }
            }, canStart ? null : "Erst eine Schematic auswählen und platzieren");

        // Fortschritt links neben dem Knopf
        int[] p = progress();
        String time = b.eta().text();
        String prog = p[1] == 0 ? "" : p[0] + " / " + p[1] + (time.isEmpty() ? "" : "  ·  " + time);

        int tx = cx;
        int stripEnd = bx - PAD - (prog.isEmpty() ? 0 : Ui.width(prog) + 8);
        Ui.card(ctx, cx, cy, Math.max(40, stripEnd - cx), TOP_H, 8, Ui.CARD, Ui.BORDER);
        tx += 3;
        for (Tab t : BUILD_TABS) {
            int tw = Ui.width(t.title) + 30;
            if (tx + tw > stripEnd - 3) break;
            boolean selected = t == tab;
            boolean hover = Ui.hovered(mx, my, tx, cy + 3, tw, TOP_H - 6);
            if (selected) Ui.card(ctx, tx, cy + 3, tw, TOP_H - 6, 6, Ui.CARD_HOVER, Ui.BORDER);
            else if (hover) Ui.round(ctx, tx, cy + 3, tw, TOP_H - 6, 6, Ui.CARD);
            drawItemIcon(ctx, t.icon, tx + 5, cy + 6);
            Ui.textCentered(ctx, t.title, tx + 22, cy, TOP_H, selected ? Ui.TEXT_BRIGHT : Ui.TEXT_DIM);
            hits.add(new Hit(tx, cy + 3, tw, TOP_H - 6, () -> switchTab(t), null));
            tx += tw + 2;
        }
        if (!prog.isEmpty()) Ui.textRight(ctx, prog, bx - PAD, cy + (TOP_H - Ui.FONT_HEIGHT) / 2, Ui.TEXT_DIM);
    }

    // ------------------------------------------------------------------ Reiter: Schematic

    private int renderSchematicTab(GuiGraphicsExtractor ctx, int x, int y, int w, int mx, int my) {
        Builder b = Builder.INSTANCE;
        Schematic s = b.schematic();

        // Statuskarte
        int h = 46;
        Ui.card(ctx, x, y, w, h, Ui.RADIUS, Ui.CARD, Ui.BORDER_SOFT);
        if (s == null) {
            Ui.text(ctx, "Noch keine Schematic ausgewählt", x + INSET, y + 10, Ui.TEXT_BRIGHT);
            Ui.text(ctx, "Unten eine Datei anklicken.", x + INSET, y + 24, Ui.TEXT_DIM);
        } else {
            String size = s.width() + " × " + s.height() + " × " + s.length() + "  ·  " + s.size() + " Blöcke";
            int rw = textButtonWidth("Entfernen");
            smallButton(ctx, x + w - INSET - rw, y + 2, "Entfernen", mx, my, () -> {
                if (b.isRunning()) b.stop();
                b.setSchematic(null);
                say("Schematic entfernt", false);
            }, "Schematic und Platzierung entfernen – auch die Vorschau verschwindet");
            Ui.textRight(ctx, size, x + w - INSET * 2 - rw, y + 8, Ui.TEXT_DIM);
            Ui.textTrimmed(ctx, s.name(), x + INSET, y + 8, w - INSET * 4 - rw - Ui.width(size), Ui.TEXT_BRIGHT);
            int[] p = progress();
            double f = p[1] == 0 ? 0 : (double) p[0] / p[1];
            Ui.round(ctx, x + INSET, y + 21, w - INSET * 2, 4, 2, Ui.TRACK);
            if (p[0] > 0) Ui.round(ctx, x + INSET, y + 21, Math.max(4, (int) Math.round((w - INSET * 2) * f)), 4, 2, Ui.ACCENT);
            String state = b.placed() == null ? "Noch nicht platziert – unten „Hier platzieren“ drücken." : b.info();
            boolean lacking = state.startsWith("Es fehlt");
            Ui.textTrimmed(ctx, state, x + INSET, y + 31, w - INSET * 2, lacking ? Ui.DANGER : Ui.TEXT_DIM);
            if (lacking) hit(x, y, w, h, () -> switchTab(Tab.MATERIAL), "Anklicken: ganze Materialliste");
        }
        y += h + GAP + 4;

        // Platzieren
        y = section(ctx, "Platzieren", x, y, w);
        if (s == null) {
            Ui.text(ctx, "Erst eine Schematic auswählen.", x + 4, y + 2, Ui.TEXT_DIM);
            y += 16;
        } else {
            boolean anchored = b.worldAnchored();
            int half = (w - GAP) / 2;
            button(ctx, x, y, half, ROW_H, "Hier platzieren", anchored ? Style.DISABLED : Style.NORMAL, mx, my,
                () -> placeAt(false), anchored ? "Die Position kommt aus Litematica" : "Die Schematic beginnt an deiner Position");
            button(ctx, x + half + GAP, y, w - half - GAP, ROW_H, "Wo ich hinschaue", anchored ? Style.DISABLED : Style.NORMAL, mx, my,
                () -> placeAt(true), anchored ? "Die Position kommt aus Litematica" : "Die Schematic beginnt vor dem Block, den du anschaust");
            y += ROW_H + GAP;

            // Verschieben: X Y Z je - und +
            int ch = 26;
            Ui.card(ctx, x, y, w, ch, Ui.RADIUS, Ui.CARD, Ui.BORDER_SOFT);
            Ui.textCentered(ctx, "Verschieben", x + INSET, y, ch, Ui.TEXT);
            int bx = x + w - INSET;
            String[] axes = {"Z", "Y", "X"};
            String[] tipsPlus = {"1 Block nach Süden", "1 Block nach oben", "1 Block nach Osten"};
            String[] tipsMinus = {"1 Block nach Norden", "1 Block nach unten", "1 Block nach Westen"};
            for (int i = 0; i < 3; i++) {
                final int axis = 2 - i;
                bx -= 18;
                button(ctx, bx, y + 4, 18, ch - 8, "+", Style.NORMAL, mx, my, () -> nudge(axis, 1), tipsPlus[i]);
                bx -= 19;
                button(ctx, bx, y + 4, 18, ch - 8, "−", Style.NORMAL, mx, my, () -> nudge(axis, -1), tipsMinus[i]);
                bx -= 12;
                Ui.textCentered(ctx, axes[i], bx + 3, y, ch, Ui.TEXT_DIM);
                bx -= 8;
            }
            y += ch + GAP;

            String rot = "Drehen: " + Builder.rotationName(b.rotation()) + "°";
            String mir = "Spiegeln: " + mirrorLabel(b.mirror());
            button(ctx, x, y, half, ROW_H, rot, anchored ? Style.DISABLED : Style.NORMAL, mx, my,
                () -> result(b.rotate(Rotation.CLOCKWISE_90)), anchored ? "In Litematica drehen" : "Um 90° im Uhrzeigersinn drehen");
            button(ctx, x + half + GAP, y, w - half - GAP, ROW_H, mir, anchored ? Style.DISABLED : Style.NORMAL, mx, my,
                () -> result(b.setMirror(nextMirror(b.mirror()))), anchored ? "In Litematica spiegeln" : "Wechselt: keine → links/rechts → vorne/hinten");
            y += ROW_H + GAP;
            if (b.origin() != null) {
                String where = anchored ? "Position aus Litematica" : "Beginnt bei " + b.origin().toShortString();
                Ui.text(ctx, where, x + 4, y + 1, Ui.TEXT_DIM);
                y += 13;
            }
        }
        y += 4;

        // Ebenen: alle oder nur von - bis
        if (s != null) {
            BuilderConfig c = BuilderConfig.get();
            y = section(ctx, "Ebenen", x, y, w);
            int layers = Math.max(1, s.height());
            int from = Math.min(Math.max(1, c.layerNumber), layers);
            int to = Math.min(Math.max(from, c.layerTo), layers);
            String desc = c.singleLayer
                ? (from == to ? "Baut nur Ebene " + from + " von " + layers + "." : "Baut Ebene " + from + " bis " + to + " von " + layers + ".")
                : "Baut alle " + layers + " Ebenen, von unten nach oben.";
            y = toggleCard(ctx, x, y, w, "Nur bestimmte Ebenen", desc, c.singleLayer, mx, my,
                v -> { c.singleLayer = v; c.save(); restartIfBuilding(); });
            if (c.singleLayer && layers > 1) {
                y = sliderCard(ctx, x, y, w, "Von Ebene", "Erste Ebene, die gebaut wird – 1 ist die unterste.",
                    from, 1, layers, "", mx, my,
                    v -> { c.layerNumber = v; if (c.layerTo < v) c.layerTo = v; c.save(); });
                y = sliderCard(ctx, x, y, w, "Bis Ebene", "Letzte Ebene, die gebaut wird. Gleich „Von“ = nur eine Ebene.",
                    to, 1, layers, "", mx, my,
                    v -> { c.layerTo = v; if (c.layerNumber > v) c.layerNumber = v; c.save(); });
            }
            y += 4;
        }

        // Gespeicherte Platzierungen (pro Server und Dimension)
        int pby = y;
        y = section(ctx, "Gespeicherte Platzierungen", x, y, w);
        int pbw = textButtonWidth("Platzierung speichern");
        smallButton(ctx, x + w - pbw, pby, "Platzierung speichern", mx, my, () -> say(BuilderStore.savePlacement(), false),
            "Datei, Ort, Drehung und Spiegelung merken – bleibt auch nach Neustart, für diesen Server und diese Dimension");
        List<BuilderStore.Placement> placements = BuilderStore.placements();
        if (placements.isEmpty()) {
            Ui.text(ctx, "Noch keine. Die letzte Platzierung wird ohnehin gemerkt.", x + 4, y + 2, Ui.TEXT_DIM);
            y += 16;
        }
        for (BuilderStore.Placement p : List.copyOf(placements)) {
            boolean current = b.schematic() != null && !b.worldAnchored() && b.origin() != null
                && p.originPos() != null && p.originPos().equals(b.origin());
            y = savedRow(ctx, x, y, w, p.name, current, mx, my, () -> {
                String err = BuilderStore.apply(p);
                say(err == null ? "Geladen: " + p.name : err, err != null);
            }, () -> BuilderStore.deletePlacement(p), "Anklicken: Schematic laden und genau so platzieren");
        }
        y += 4;

        // Dateien
        boolean lite = LitematicaSource.available();
        int by = y;
        y = section(ctx, "Dateien", x, y, w);
        int rx = x + w;
        rx -= textButtonWidth("Neu laden");
        smallButton(ctx, rx, by, "Neu laden", mx, my, () -> { files = SchematicFiles.list(); say(files.size() + " Datei(en) gefunden", false); }, "Ordner neu einlesen");
        rx -= textButtonWidth("Ordner öffnen") + 4;
        smallButton(ctx, rx, by, "Ordner öffnen", mx, my, this::openFolder, "Den Ordner „schematics“ öffnen");
        if (lite) {
            rx -= textButtonWidth("Von Litematica") + 4;
            smallButton(ctx, rx, by, "Von Litematica", mx, my, this::fromLitematica, "Die in Litematica platzierte Schematic übernehmen");
        }

        if (files.isEmpty()) {
            List<String> lines = Ui.wrap("Keine Dateien gefunden. Lege .litematic-Dateien in den Ordner „schematics“ und drücke „Neu laden“.", w - 8);
            for (String l : lines) {
                Ui.text(ctx, l, x + 4, y + 2, Ui.TEXT_DIM);
                y += 11;
            }
            return y + 4;
        }
        String loaded = s == null ? null : s.name();
        for (String name : files) {
            boolean isLoaded = name.equals(loaded) && !b.worldAnchored();
            boolean hover = visible(y, ROW_H) && Ui.hovered(mx, my, x, y, w, ROW_H);
            int fill = isLoaded ? Ui.mix(Ui.CARD, Ui.ACCENT_SOFT, 0.7) : hover ? Ui.CARD_HOVER : Ui.CARD;
            int border = isLoaded ? Ui.fade(Ui.ACCENT, 0.85) : hover ? Ui.BORDER : Ui.BORDER_SOFT;
            Ui.card(ctx, x, y, w, ROW_H, 7, fill, border);
            if (isLoaded) Ui.pill(ctx, "ausgewählt", x + w - 6, y + ROW_H / 2, Ui.ON_ACCENT, Ui.ACCENT);
            Ui.textTrimmed(ctx, name, x + INSET, y + (ROW_H - Ui.FONT_HEIGHT) / 2, w - INSET * 2 - (isLoaded ? 70 : 0),
                isLoaded ? Ui.TEXT_BRIGHT : Ui.TEXT);
            hit(x, y, w, ROW_H, () -> load(name), isLoaded ? null : "Anklicken zum Auswählen");
            y += ROW_H + 3;
        }
        return y + 4;
    }

    // ------------------------------------------------------------------ Reiter: Material

    /** Eine Zeile der Materialliste. */
    private record MaterialRow(Item item, int need, int have) {
        int missing() {
            return Math.max(0, need - have);
        }
    }

    private List<MaterialRow> materialRows = List.of();
    private long materialComputed;
    private int materialVersion = -1;

    /** Materialliste hoechstens einmal pro Sekunde neu rechnen (bei grossen Schematics teuer). */
    private void refreshMaterials() {
        Builder b = Builder.INSTANCE;
        long now = System.currentTimeMillis();
        if (now - materialComputed < 1000 && materialVersion == b.placementVersion()) return;
        materialComputed = now;
        materialVersion = b.placementVersion();
        Schematic target = b.placed() != null ? b.placed() : b.schematic();
        if (target == null || client == null || client.player == null) {
            materialRows = List.of();
            return;
        }
        // Platziert: nur was in der Welt noch nicht stimmt. Sonst alles.
        Map<Item, Integer> need = coconut.builder.build.MaterialManager.remaining(target, b.placed() != null ? client.level : null);
        Map<Item, Integer> have = coconut.builder.build.MaterialManager.available(client.player);
        List<MaterialRow> rows = new ArrayList<>();
        for (Map.Entry<Item, Integer> e : need.entrySet()) {
            rows.add(new MaterialRow(e.getKey(), e.getValue(), have.getOrDefault(e.getKey(), 0)));
        }
        rows.sort((a, c) -> a.missing() != c.missing() ? Integer.compare(c.missing(), a.missing())
            : net.minecraft.network.chat.Component.translatable(a.item().getDescriptionId()).getString().compareToIgnoreCase(net.minecraft.network.chat.Component.translatable(c.item().getDescriptionId()).getString()));
        materialRows = rows;
    }

    private int renderMaterialTab(GuiGraphicsExtractor ctx, int x, int y, int w, int mx, int my) {
        if (Builder.INSTANCE.schematic() == null) {
            Ui.text(ctx, "Erst im Reiter „Schematic“ eine Datei auswählen.", x + 4, y + 4, Ui.TEXT_DIM);
            return y + 20;
        }
        refreshMaterials();
        int blocks = 0, missingKinds = 0, missingTotal = 0;
        for (MaterialRow r : materialRows) {
            blocks += r.need();
            if (r.missing() > 0) {
                missingKinds++;
                missingTotal += r.missing();
            }
        }

        // Zusammenfassung
        int h = 36;
        boolean done = materialRows.isEmpty();
        boolean enough = missingKinds == 0;
        Ui.card(ctx, x, y, w, h, Ui.RADIUS, enough ? Ui.CARD : Ui.withAlpha(Ui.DANGER, 0x22), enough ? Ui.BORDER_SOFT : Ui.fade(Ui.DANGER, 0.6));
        String head = done ? "Alles gebaut – nichts mehr nötig"
            : enough ? "Du hast alles, was noch gebraucht wird"
            : "Dir fehlen " + missingTotal + " Blöcke (" + missingKinds + (missingKinds == 1 ? " Sorte)" : " Sorten)");
        Ui.text(ctx, head, x + INSET, y + 8, enough ? Ui.TEXT_BRIGHT : Ui.DANGER);
        String sub = Builder.INSTANCE.placed() != null
            ? "Noch zu bauen: " + blocks + " Blöcke · gezählt wird dein Inventar"
            : "Noch nicht platziert – gezählt wird die ganze Schematic.";
        Ui.textTrimmed(ctx, sub, x + INSET, y + 21, w - INSET * 2, Ui.TEXT_DIM);
        y += h + GAP + 4;

        if (done) return y;
        y = section(ctx, "Liste", x, y, w);
        for (MaterialRow r : materialRows) {
            boolean ok = r.missing() == 0;
            Ui.card(ctx, x, y, w, ROW_H, 7, Ui.CARD, Ui.BORDER_SOFT);
            drawItemIcon(ctx, new ItemStack(r.item()), x + 7, y + 4);
            String right = ok ? "genug" : "fehlt " + r.missing();
            int rw = Ui.pill(ctx, right, x + w - 6, y + ROW_H / 2, ok ? Ui.ON_ACCENT : Ui.TEXT_BRIGHT,
                ok ? Ui.withAlpha(Ui.SUCCESS, 0xCC) : Ui.withAlpha(Ui.DANGER, 0x90));
            String counts = r.have() + " / " + r.need();
            int cxr = x + w - 6 - rw - 8;
            Ui.textRight(ctx, counts, cxr, y + (ROW_H - Ui.FONT_HEIGHT) / 2, Ui.TEXT_DIM);
            Ui.textTrimmed(ctx, net.minecraft.network.chat.Component.translatable(r.item().getDescriptionId()).getString(), x + 26, y + (ROW_H - Ui.FONT_HEIGHT) / 2,
                cxr - Ui.width(counts) - 8 - (x + 26), ok ? Ui.TEXT : Ui.TEXT_BRIGHT);
            hit(x, y, w, ROW_H, () -> {}, "Du hast " + r.have() + ", gebraucht werden noch " + r.need());
            y += ROW_H + 3;
        }
        return y + 4;
    }

    // ------------------------------------------------------------------ Reiter: Einstellungen

    private int renderSettingsTab(GuiGraphicsExtractor ctx, int x, int y, int w, int mx, int my) {
        BuilderConfig c = BuilderConfig.get();
        y = section(ctx, "Bauen", x, y, w);
        String modeDesc = c.buildMode == BuilderConfig.BuildMode.FULL_AUTO
            ? "Er läuft selbst zu den Blöcken, holt Material und räumt auf."
            : "Du läufst selbst herum – er setzt alles, was du gerade erreichst.";
        y = choiceCard(ctx, x, y, w, "Modus", modeDesc,
            c.buildMode.label, mx, my, () -> {
                c.buildMode = c.buildMode == BuilderConfig.BuildMode.FULL_AUTO
                    ? BuilderConfig.BuildMode.SEMI_AUTO : BuilderConfig.BuildMode.FULL_AUTO;
                c.save();
            });
        y = toggleCard(ctx, x, y, w, "Falsche Blöcke ersetzen",
            "Steht irgendwo der falsche Block, baut er ihn ab und setzt den richtigen.", c.replaceWrong, mx, my,
            v -> { c.replaceWrong = v; c.save(); });
        y = toggleCard(ctx, x, y, w, "Bauplatz vorher freiräumen",
            "Baut zuerst alles im Bauplatz ab, was dort nicht hingehört.", c.mineOut, mx, my,
            v -> { c.mineOut = v; c.save(); Builder.INSTANCE.invalidate(); });

        y += 4;
        y = section(ctx, "Vorschau", x, y, w);
        y = toggleCard(ctx, x, y, w, "Vorschau anzeigen",
            "Zeigt in der Welt, was fehlt (blau) und was falsch ist (rot, orange).", c.showPreview, mx, my,
            v -> { c.showPreview = v; c.save(); });
        y = toggleCard(ctx, x, y, w, "Nur aktuelle Ebene",
            "Zeigt nur die unterste Ebene, an der noch etwas fehlt.", c.onlyCurrentLayer, mx, my,
            v -> { c.onlyCurrentLayer = v; c.save(); });
        y = toggleCard(ctx, x, y, w, "Durch Wände sehen",
            "Fehlende Blöcke sieht man auch hinter anderen Blöcken.", c.seeThroughWalls, mx, my,
            v -> { c.seeThroughWalls = v; c.save(); });
        y = sliderCard(ctx, x, y, w, "Reichweite der Vorschau", "Wie weit um dich herum die Vorschau gezeigt wird.",
            c.previewRange, BuilderConfig.PREVIEW_RANGE_MIN, BuilderConfig.PREVIEW_RANGE_MAX, " Blöcke", mx, my,
            v -> { c.previewRange = v; c.save(); });
        return y + 4;
    }

    // ------------------------------------------------------------------ Reiter: Kisten

    private int renderChestsTab(GuiGraphicsExtractor ctx, int x, int y, int w, int mx, int my) {
        BuilderConfig c = BuilderConfig.get();
        y = section(ctx, "Material", x, y, w);
        y = toggleCard(ctx, x, y, w, "Material aus Kisten holen",
            "Fehlt etwas, läuft er zu deinen markierten Kisten und holt es.", c.restockWhenEmpty, mx, my,
            v -> { c.restockWhenEmpty = v; c.save(); });
        y = toggleCard(ctx, x, y, w, "Übriges in Kisten legen",
            "Beim Besuch legt er Blöcke ab, die nicht mehr gebraucht werden.", c.stockpileInChests, mx, my,
            v -> { c.stockpileInChests = v; c.save(); });

        y += 4;
        var marks = RestockManager.marks();
        int by = y;
        y = section(ctx, "Markierte Kisten", x, y, w);
        if (!marks.isEmpty()) {
            int bw = textButtonWidth("Alle entfernen");
            smallButton(ctx, x + w - bw, by, "Alle entfernen", mx, my, () -> { RestockManager.clear(); say("Alle Markierungen entfernt", false); }, null);
        }

        String key = chestKeyName();
        List<String> hint = Ui.wrap("Schau eine Kiste, ein Fass oder eine Shulker-Kiste an und drück [" + key + "]. Nochmal drücken entfernt die Markierung.", w - INSET * 2);
        int hh = 10 + hint.size() * 10;
        Ui.card(ctx, x, y, w, hh, Ui.RADIUS, Ui.ACCENT_SOFT, Ui.fade(Ui.ACCENT, 0.4));
        for (int i = 0; i < hint.size(); i++) Ui.text(ctx, hint.get(i), x + INSET, y + 6 + i * 10, Ui.TEXT_BRIGHT);
        y += hh + GAP;

        if (marks.isEmpty()) {
            Ui.text(ctx, "Noch keine Kiste markiert.", x + 4, y + 2, Ui.TEXT_DIM);
            return y + 16;
        }
        Vec3 eye = client != null && client.player != null ? client.player.getEyePosition() : null;
        for (BlockPos p : marks) {
            boolean hover = visible(y, ROW_H) && Ui.hovered(mx, my, x, y, w, ROW_H);
            Ui.card(ctx, x, y, w, ROW_H, 7, hover ? Ui.CARD_HOVER : Ui.CARD, hover ? Ui.BORDER : Ui.BORDER_SOFT);
            Ui.textCentered(ctx, "Kiste bei " + p.toShortString(), x + INSET, y, ROW_H, Ui.TEXT);

            int delX = x + w - 20;
            boolean overDel = visible(y, ROW_H) && Ui.hovered(mx, my, delX, y + 3, 16, ROW_H - 6);
            Ui.textCentered(ctx, "×", delX + 5, y, ROW_H, overDel ? Ui.DANGER : Ui.TEXT_DIM);
            hit(delX, y + 3, 16, ROW_H - 6, () -> RestockManager.toggle(p), "Markierung entfernen");

            Map<Item, Integer> known = RestockManager.known(p);
            String info = (eye == null ? "" : (int) Math.round(eye.distanceTo(Vec3.atCenterOf(p))) + " m  ·  ")
                + (known == null ? "noch nicht geöffnet" : known.isEmpty() ? "leer" : known.size() + " Sorten");
            Ui.textRight(ctx, info, delX - 6, y + (ROW_H - Ui.FONT_HEIGHT) / 2, Ui.TEXT_DIM);
            y += ROW_H + 3;
        }
        return y + 4;
    }

    // ------------------------------------------------------------------ Reiter: Abbau

    private int renderMineTab(GuiGraphicsExtractor ctx, int x, int y, int w, int mx, int my) {
        Builder b = Builder.INSTANCE;
        BuilderConfig c = BuilderConfig.get();
        boolean mining = b.isRunning() && b.isMining();

        // Status
        int h = 34;
        Ui.card(ctx, x, y, w, h, Ui.RADIUS, Ui.CARD, Ui.BORDER_SOFT);
        if (mining) {
            ClearIndexView v = mineProgress();
            Ui.textTrimmed(ctx, coconut.builder.hud.Hud.clean(b.info()), x + INSET, y + 7, w - INSET * 2, Ui.TEXT_BRIGHT);
            String time = b.eta().text();
            Ui.text(ctx, v.done + " abgebaut  ·  noch " + v.left + (time.isEmpty() ? "" : "  ·  " + time), x + INSET, y + 20, Ui.TEXT_DIM);
        } else {
            Ui.text(ctx, "Baut einen Bereich komplett ab – von oben nach unten.", x + INSET, y + 7, Ui.TEXT_BRIGHT);
            Ui.text(ctx, "Zwei gegenüberliegende Ecken setzen, dann starten.", x + INSET, y + 20, Ui.TEXT_DIM);
        }
        y += h + GAP;

        boolean ready = MineSelection.complete();
        if (mining) {
            button(ctx, x, y, w, ROW_H + 2, "Abbau stoppen", Style.DANGER, mx, my, b::stop, null);
        } else {
            button(ctx, x, y, w, ROW_H + 2, "Abbau starten", ready ? Style.ACCENT : Style.DISABLED, mx, my, () -> {
                String err = b.startMining();
                if (err != null) say(err, true);
            }, ready ? "Isst und repariert zwischendurch selbst; über Höhlen baut er sich einen Weg" : "Erst beide Ecken setzen");
        }
        y += ROW_H + 2 + GAP;

        y = section(ctx, "Bereich", x, y, w);
        y = cornerCard(ctx, x, y, w, "Ecke 1", MineSelection.pos1(), mx, my, MineSelection::setPos1, true);
        y = cornerCard(ctx, x, y, w, "Ecke 2", MineSelection.pos2(), mx, my, MineSelection::setPos2, true);
        int[] s = MineSelection.size();
        if (s != null) {
            Ui.text(ctx, "Größe: " + s[0] + " × " + s[1] + " × " + s[2] + "  (" + ((long) s[0] * s[1] * s[2]) + " Blöcke)",
                x + 4, y + 2, Ui.TEXT);
            y += 16;
        }

        // Gespeicherte Bereiche (pro Server und Dimension)
        int sby = y;
        y = section(ctx, "Gespeicherte Bereiche", x, y, w);
        if (MineSelection.complete()) {
            int bw = textButtonWidth("Bereich speichern");
            smallButton(ctx, x + w - bw, sby, "Bereich speichern", mx, my, () -> say(BuilderStore.saveArea(), false),
                "Die beiden Ecken unter einem Namen merken – bleibt auch nach Neustart, für diesen Server und diese Dimension");
        }
        List<BuilderStore.Area> areas = BuilderStore.areas();
        if (areas.isEmpty()) {
            Ui.text(ctx, "Noch keiner – Ecken setzen und „Bereich speichern“.", x + 4, y + 2, Ui.TEXT_DIM);
            y += 16;
        }
        for (BuilderStore.Area a : List.copyOf(areas)) {
            boolean current = a.pos1().equals(MineSelection.pos1()) && a.pos2().equals(MineSelection.pos2());
            y = savedRow(ctx, x, y, w, a.name, current, mx, my, () -> say(BuilderStore.loadArea(a), false),
                () -> BuilderStore.deleteArea(a), "Anklicken: diese Ecken übernehmen");
        }
        y += 4;

        y = section(ctx, "Abbau", x, y, w);
        String modeDesc = c.mineMode == BuilderConfig.MineMode.GRID_3X3
            ? "Gräbt an einer Ecke 3 runter und baut dann vor sich je 3 breit und 3 hoch ab, in 3 breiten Schlangenlinien. Erde, Sand und Kies mit der Schaufel."
            : "Je 2 Schichten als Gang in einer 1 breiten Schlangenlinie von Ecke zu Ecke, mit dem jeweils besten Werkzeug (Schaufel für Erde, Sand und Kies).";
        y = choiceCard(ctx, x, y, w, "Art", modeDesc, c.mineMode.label, mx, my, () -> {
            c.mineMode = c.mineMode == BuilderConfig.MineMode.GRID_3X3 ? BuilderConfig.MineMode.NORMAL : BuilderConfig.MineMode.GRID_3X3;
            c.save();
        });
        y = toggleCard(ctx, x, y, w, "Werkzeug reparieren (Auto-Mend)",
            "Fast verbrauchte Werkzeuge mit Mending repariert er mit XP-Flaschen aus dem Inventar. Kaputt geht nie eins.",
            c.autoMend, mx, my, v -> { c.autoMend = v; c.save(); });
        y = toggleCard(ctx, x, y, w, "Bei vollem Inventar per /sell verkaufen",
            "Legt alles Unnötige in /sell – auch vor jedem XP-Flaschen-Kauf, für Platz und Geld. Werkzeuge, Rüstung, Essen, XP-Flaschen, Verzaubertes und ein Stapel Bruchstein bleiben.",
            c.sellWhenFull, mx, my, v -> { c.sellWhenFull = v; c.save(); });
        y = toggleCard(ctx, x, y, w, "Bei vollem Inventar Müll wegwerfen",
            "Was /sell nicht nimmt (oder ohne /sell): Bruchstein, Erde, Kies & Co. fliegen raus, ein Stapel bleibt. Markierte Kisten gehen vor.",
            c.dropJunk, mx, my, v -> { c.dropJunk = v; c.save(); });
        y = toggleCard(ctx, x, y, w, "Lava und Wasser zubauen",
            "Lava und Wasser, die in das Loch laufen würden, baut er erst mit Bruchstein & Co. zu. Im Bereich baut er den Block danach mit ab – so trocknen Lavaseen und Wasserhöhlen Schicht für Schicht aus.",
            c.sealFluids, mx, my, v -> { c.sealFluids = v; c.save(); });

        if (MineSelection.pos1() != null || MineSelection.pos2() != null) {
            smallButton(ctx, x, y, "Ecken zurücksetzen", mx, my, MineSelection::clear, null);
            y += 18;
        }
        return y + 4;
    }

    /** Eine Zeile einer gespeicherten Liste: Name (anklicken = laden), rechts × zum Loeschen. */
    private int savedRow(GuiGraphicsExtractor ctx, int x, int y, int w, String name, boolean current, int mx, int my,
                         Runnable load, Runnable delete, String tip) {
        boolean hover = visible(y, ROW_H) && Ui.hovered(mx, my, x, y, w - 22, ROW_H);
        Ui.card(ctx, x, y, w, ROW_H, 7, current ? Ui.ACCENT_SOFT : hover ? Ui.CARD_HOVER : Ui.CARD,
            current ? Ui.fade(Ui.ACCENT, 0.5) : hover ? Ui.BORDER : Ui.BORDER_SOFT);
        Ui.textCentered(ctx, Ui.trim(name, w - INSET - 30), x + INSET, y, ROW_H, current ? Ui.TEXT_BRIGHT : Ui.TEXT);
        hit(x, y, w - 22, ROW_H, load, tip);
        int delX = x + w - 20;
        boolean overDel = visible(y, ROW_H) && Ui.hovered(mx, my, delX, y + 3, 16, ROW_H - 6);
        Ui.textCentered(ctx, "×", delX + 5, y, ROW_H, overDel ? Ui.DANGER : Ui.TEXT_DIM);
        hit(delX, y + 3, 16, ROW_H - 6, delete, "Aus der Liste löschen");
        return y + ROW_H + 3;
    }

    private record ClearIndexView(int done, int left) {}

    private static ClearIndexView mineProgress() {
        var ci = Builder.INSTANCE.clearIndex();
        return ci == null ? new ClearIndexView(0, 0) : new ClearIndexView(ci.done(), ci.remaining());
    }

    // ------------------------------------------------------------------ Reiter: Speichern

    private int renderSaveTab(GuiGraphicsExtractor ctx, int x, int y, int w, int mx, int my) {
        List<String> intro = Ui.wrap("Speichert einen Teil der Welt als Schematic-Datei – zum Beispiel, um ein Haus zu kopieren. "
            + "Setze dafür zwei gegenüberliegende Ecken.", w - 8);
        for (String l : intro) {
            Ui.text(ctx, l, x + 4, y + 2, Ui.TEXT_DIM);
            y += 11;
        }
        y += 6;

        y = cornerCard(ctx, x, y, w, "Ecke 1", CaptureSelection.pos1(), mx, my, CaptureSelection::setPos1);
        y = cornerCard(ctx, x, y, w, "Ecke 2", CaptureSelection.pos2(), mx, my, CaptureSelection::setPos2);

        if (CaptureSelection.complete()) {
            BlockPos a = CaptureSelection.pos1(), b = CaptureSelection.pos2();
            int dx = Math.abs(a.getX() - b.getX()) + 1, dy = Math.abs(a.getY() - b.getY()) + 1, dz = Math.abs(a.getZ() - b.getZ()) + 1;
            Ui.text(ctx, "Größe: " + dx + " × " + dy + " × " + dz + "  (" + ((long) dx * dy * dz) + " Blöcke)", x + 4, y + 2, Ui.TEXT);
            y += 16;
        }

        // Name
        int ch = 42;
        Ui.card(ctx, x, y, w, ch, Ui.RADIUS, Ui.CARD, nameFocus ? Ui.ACCENT : Ui.BORDER_SOFT);
        Ui.text(ctx, "Name der Datei", x + INSET, y + 7, Ui.TEXT);
        int fx = x + INSET, fy = y + 20, fw = w - INSET * 2, fh = 15;
        Ui.round(ctx, fx, fy, fw, fh, 5, Ui.TRACK);
        if (nameFocus) Ui.roundOutline(ctx, fx, fy, fw, fh, 5, 1, Ui.ACCENT);
        boolean empty = captureName.isEmpty();
        String shown = empty && !nameFocus ? "zum Beispiel: mein_haus" : Ui.tail(captureName, fw - 12);
        Ui.text(ctx, shown, fx + 5, fy + (fh - Ui.FONT_HEIGHT) / 2 + 1, empty ? Ui.TEXT_DIM : Ui.TEXT_BRIGHT);
        if (nameFocus && (System.currentTimeMillis() / 500) % 2 == 0) {
            Ui.rect(ctx, fx + 5 + (empty ? 0 : Ui.width(shown)) + 1, fy + 3, 1, fh - 6, Ui.ACCENT);
        }
        hit(fx, fy, fw, fh, () -> nameFocus = true, null);
        y += ch + GAP;

        boolean ready = CaptureSelection.complete() && !SchematicFiles.safeName(captureName).isEmpty();
        button(ctx, x, y, w, ROW_H + 2, "Als Schematic speichern", ready ? Style.ACCENT : Style.DISABLED, mx, my, this::save,
            ready ? "Speichert in den Ordner „schematics“" : "Erst beide Ecken setzen und einen Namen eingeben");
        y += ROW_H + 2 + GAP;
        if (CaptureSelection.pos1() != null || CaptureSelection.pos2() != null) {
            smallButton(ctx, x, y, "Ecken zurücksetzen", mx, my, CaptureSelection::clear, null);
            y += 18;
        }
        return y + 4;
    }

    private int cornerCard(GuiGraphicsExtractor ctx, int x, int y, int w, String title, BlockPos value, int mx, int my, Consumer<BlockPos> set) {
        return cornerCard(ctx, x, y, w, title, value, mx, my, set, false);
    }

    /** {@code ground}: "Hier" meint den Block unter den Fuessen (Abbau), sonst die Fussposition. */
    private int cornerCard(GuiGraphicsExtractor ctx, int x, int y, int w, String title, BlockPos value, int mx, int my, Consumer<BlockPos> set,
                           boolean ground) {
        int ch = 26;
        Ui.card(ctx, x, y, w, ch, Ui.RADIUS, Ui.CARD, Ui.BORDER_SOFT);
        Ui.textCentered(ctx, title, x + INSET, y, ch, Ui.TEXT);
        Ui.textCentered(ctx, value == null ? "nicht gesetzt" : value.toShortString(), x + INSET + 46, y, ch,
            value == null ? Ui.TEXT_DIM : Ui.TEXT_BRIGHT);
        int bw2 = Ui.width("Anschauen") + 16, bw1 = Ui.width("Hier") + 16;
        int bx = x + w - INSET + 4 - bw2;
        button(ctx, bx, y + 4, bw2, ch - 8, "Anschauen", Style.NORMAL, mx, my, () -> {
            BlockHitResult hit = lookedAt();
            if (hit == null) say("Du schaust auf keinen Block", true);
            else set.accept(hit.getBlockPos());
        }, "Der Block, den du gerade anschaust");
        bx -= bw1 + 4;
        button(ctx, bx, y + 4, bw1, ch - 8, "Hier", Style.NORMAL, mx, my, () -> {
            if (client != null && client.player != null) set.accept(ground ? client.player.blockPosition().below() : client.player.blockPosition());
        }, ground ? "Der Block, auf dem du stehst" : "Deine Position");
        return y + ch + GAP;
    }

    // ------------------------------------------------------------------ Bausteine

    private int section(GuiGraphicsExtractor ctx, String title, int x, int y, int w) {
        String t = title.toUpperCase(java.util.Locale.ROOT);
        int textY = y + SECTION_H - Ui.FONT_HEIGHT - 5;
        Ui.text(ctx, t, x + 4, textY, Ui.ACCENT);
        int lineX = x + 4 + Ui.width(t) + 6;
        Ui.rect(ctx, lineX, textY + Ui.FONT_HEIGHT / 2, x + w - lineX, 1, Ui.BORDER_SOFT);
        return y + SECTION_H;
    }

    /** Karte: eine Zeile mit Titel links und Bedienelement rechts; die Erklaerung kommt beim Drueberfahren. */
    private static final int CARD_H = 24;

    private int cardHeight(String desc, int w, int reserved) {
        return CARD_H;
    }

    private void drawCardText(GuiGraphicsExtractor ctx, int x, int y, int w, String title, String desc, int reserved) {
        Ui.textCentered(ctx, Ui.trim(title, w - INSET * 2 - reserved), x + INSET, y, CARD_H, Ui.TEXT);
    }

    private int toggleCard(GuiGraphicsExtractor ctx, int x, int y, int w, String title, String desc, boolean value,
                           int mx, int my, Consumer<Boolean> set) {
        int reserved = 34;
        int h = cardHeight(desc, w, reserved);
        boolean hover = visible(y, h) && Ui.hovered(mx, my, x, y, w, h);
        Ui.card(ctx, x, y, w, h, Ui.RADIUS, hover ? Ui.CARD_HOVER : Ui.CARD, value ? Ui.fade(Ui.ACCENT, 0.5) : Ui.BORDER_SOFT);
        drawCardText(ctx, x, y, w, title, desc, reserved);
        Ui.toggle(ctx, value, x + w - INSET, y + h / 2);
        hit(x, y, w, h, () -> set.accept(!value), desc);
        return y + h + GAP;
    }

    private int choiceCard(GuiGraphicsExtractor ctx, int x, int y, int w, String title, String desc, String value,
                           int mx, int my, Runnable next) {
        int reserved = Ui.width(value) + 22;
        int h = cardHeight(desc, w, reserved);
        boolean hover = visible(y, h) && Ui.hovered(mx, my, x, y, w, h);
        Ui.card(ctx, x, y, w, h, Ui.RADIUS, hover ? Ui.CARD_HOVER : Ui.CARD, Ui.BORDER_SOFT);
        drawCardText(ctx, x, y, w, title, desc, reserved);
        Ui.pill(ctx, value + "  ›", x + w - INSET, y + h / 2, Ui.ACCENT, Ui.ACCENT_SOFT);
        hit(x, y, w, h, next, desc + "  (Klick: wechseln)");
        return y + h + GAP;
    }

    private int sliderCard(GuiGraphicsExtractor ctx, int x, int y, int w, String title, String desc, int value, int min, int max,
                           String unit, int mx, int my, IntConsumer set) {
        String shown = value + unit;
        int reserved = Ui.width(shown) + 16;
        int h = cardHeight(desc, w, reserved) + 10;
        boolean hover = visible(y, h) && Ui.hovered(mx, my, x, y, w, h);
        Ui.card(ctx, x, y, w, h, Ui.RADIUS, hover ? Ui.CARD_HOVER : Ui.CARD, Ui.BORDER_SOFT);
        drawCardText(ctx, x, y, w, title, desc, reserved);
        Ui.pill(ctx, shown, x + w - INSET, y + CARD_H / 2, Ui.TEXT_BRIGHT, Ui.CARD_HOVER);
        hit(x, y, w, CARD_H, () -> {}, desc);
        int tx = x + INSET + 2, tw = w - INSET * 2 - 4, ty = y + h - 9;
        Ui.track(ctx, tx, ty, tw, (double) (value - min) / (max - min));
        if (visible(y, h)) sliders.add(new SliderHit(tx - 4, ty - 6, tw + 8, 16, min, max, set));
        return y + h + GAP;
    }

    private void button(GuiGraphicsExtractor ctx, int x, int y, int w, int h, String label, Style style, int mx, int my,
                        Runnable action, String tooltip) {
        boolean hover = style != Style.DISABLED && (!inBody || visible(y, h)) && Ui.hovered(mx, my, x, y, w, h);
        int fill, border, text;
        switch (style) {
            case ACCENT -> { fill = hover ? Ui.mix(Ui.ACCENT, 0xFFFFFFFF, 0.15) : Ui.ACCENT; border = Ui.ACCENT; text = Ui.ON_ACCENT; }
            case DANGER -> { fill = hover ? Ui.withAlpha(Ui.DANGER, 0x70) : Ui.withAlpha(Ui.DANGER, 0x45); border = Ui.DANGER; text = Ui.TEXT_BRIGHT; }
            case DISABLED -> { fill = Ui.CARD; border = Ui.BORDER_SOFT; text = Ui.fade(Ui.TEXT_DIM, 0.6); }
            default -> { fill = hover ? Ui.CARD_HOVER : Ui.CARD; border = hover ? Ui.BORDER : Ui.BORDER_SOFT; text = Ui.TEXT; }
        }
        Ui.card(ctx, x, y, w, h, Math.min(8, h / 2f), fill, border);
        Ui.textMiddle(ctx, Ui.trim(label, w - 8), x + w / 2, y + (h - Ui.FONT_HEIGHT) / 2 + 1, text);
        if (style != Style.DISABLED) hit(x, y, w, h, action, tooltip);
        else if (tooltip != null) hit(x, y, w, h, () -> {}, tooltip);
    }

    private int textButtonWidth(String label) {
        return Ui.width(label) + 14;
    }

    /** Kleiner runder Knopf in Abschnitts-Kopfzeilen. */
    private void smallButton(GuiGraphicsExtractor ctx, int x, int y, String label, int mx, int my, Runnable action, String tooltip) {
        int w = textButtonWidth(label), h = 14;
        int yy = y + 2;
        boolean hover = visible(yy, h) && Ui.hovered(mx, my, x, yy, w, h);
        Ui.round(ctx, x, yy, w, h, h / 2f, hover ? Ui.ACCENT_SOFT : Ui.CARD_HOVER);
        Ui.textMiddle(ctx, label, x + w / 2, yy + (h - Ui.FONT_HEIGHT) / 2 + 1, hover ? Ui.ACCENT : Ui.TEXT);
        hit(x, yy, w, h, action, tooltip);
    }

    private void drawItemIcon(GuiGraphicsExtractor ctx, ItemStack stack, int x, int y) {
        Matrix3x2fStack m = ctx.pose();
        m.pushMatrix();
        m.translate(x, y);
        m.scale(0.75f, 0.75f);
        ctx.item(stack, 0, 0);
        m.popMatrix();
    }

    /** Liegt ein Element (teilweise) im sichtbaren Koerper? */
    private boolean visible(int y, int h) {
        return !inBody || (y + h > bodyY && y < bodyY + bodyH);
    }

    /** Klickflaeche merken - im Koerper auf den sichtbaren Teil beschnitten. */
    private void hit(int x, int y, int w, int h, Runnable action, String tooltip) {
        if (inBody) {
            int top = Math.max(y, bodyY), bottom = Math.min(y + h, bodyY + bodyH);
            if (bottom <= top) return;
            y = top;
            h = bottom - top;
        }
        hits.add(new Hit(x, y, w, h, action, tooltip));
    }

    private void renderTooltip(GuiGraphicsExtractor ctx, String text, int mx, int my) {
        List<String> lines = Ui.wrap(text, 200);
        int w = 0;
        for (String l : lines) w = Math.max(w, Ui.width(l));
        w += 12;
        int h = lines.size() * 10 + 8;
        int x = Math.min(mx + 10, vx + vw - w), y = Math.min(my + 10, vy + vh - h);
        Ui.card(ctx, x, y, w, h, 5, Ui.TOOLTIP, Ui.BORDER);
        for (int i = 0; i < lines.size(); i++) Ui.text(ctx, lines.get(i), x + 6, y + 5 + i * 10, Ui.TEXT_BRIGHT);
    }

    private String tooltipAt(int mx, int my) {
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            if (Ui.hovered(mx, my, h.x(), h.y(), h.w(), h.h())) return h.tooltip();
        }
        return null;
    }

    private void renderMessage(GuiGraphicsExtractor ctx) {
        if (message == null || System.currentTimeMillis() > messageUntil) return;
        int w = Math.min(vw - 40, Ui.width(message) + 20), h = 18;
        int x = vx + (vw - w) / 2, y = vy + vh - h - 6;
        Ui.card(ctx, x, y, w, h, 9, Ui.TOOLTIP, messageBad ? Ui.DANGER : Ui.ACCENT);
        Ui.textMiddle(ctx, Ui.trim(message, w - 12), x + w / 2, y + (h - Ui.FONT_HEIGHT) / 2 + 1, messageBad ? Ui.DANGER : Ui.TEXT_BRIGHT);
    }

    // ------------------------------------------------------------------ Aktionen

    private void switchTab(Tab t) {
        tab = t;
        if (!mineOnly) lastTab = t;
        scroll = 0;
        nameFocus = false;
        if (t == Tab.SCHEMATIC) files = SchematicFiles.list();
    }

    /** Laeuft der Bau, mit den neuen Ebenen-Einstellungen neu beginnen. */
    private static void restartIfBuilding() {
        Builder b = Builder.INSTANCE;
        if (!b.isRunning() || b.isMining()) return;
        b.stop();
        b.start();
    }

    private void say(String msg, boolean bad) {
        message = msg;
        messageBad = bad;
        messageUntil = System.currentTimeMillis() + 3500;
    }

    private void result(String err) {
        if (err != null) say(err, true);
    }

    private static int[] progress() {
        Builder b = Builder.INSTANCE;
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (b.placed() == null || mc.level == null) return new int[] {0, 0};
        return b.progress(mc.level);
    }

    private void load(String name) {
        Path file = SchematicFiles.resolve(name);
        if (file == null) {
            say("Datei nicht gefunden: " + name, true);
            files = SchematicFiles.list();
            return;
        }
        try {
            Schematic s = SchematicLoader.load(file);
            Builder.INSTANCE.setSchematic(s);
            BuilderStore.noteFile(name, s);
            say(s.name() + " geladen (" + s.size() + " Blöcke)", false);
        } catch (Exception e) {
            say("Konnte nicht geladen werden: " + e.getMessage(), true);
        }
    }

    private void fromLitematica() {
        Schematic s = LitematicaSource.snapshot();
        if (s == null) {
            say("In Litematica ist nichts platziert", true);
            return;
        }
        Builder.INSTANCE.setWorldSchematic(s);
        say("Von Litematica übernommen (" + s.size() + " Blöcke)", false);
    }

    private void openFolder() {
        try {
            SchematicFiles.openFolder();
        } catch (Exception e) {
            say("Ordner lässt sich nicht öffnen", true);
        }
    }

    private void placeAt(boolean look) {
        if (client == null || client.player == null) return;
        BlockPos pos;
        if (look) {
            BlockHitResult hit = lookedAt();
            if (hit == null) {
                say("Du schaust auf keinen Block", true);
                return;
            }
            pos = hit.getBlockPos().relative(hit.getDirection());
        } else {
            pos = client.player.blockPosition();
        }
        String err = Builder.INSTANCE.setOrigin(pos);
        if (err != null) say(err, true);
        else say("Platziert bei " + pos.toShortString(), false);
    }

    private void nudge(int axis, int amount) {
        result(Builder.INSTANCE.nudge(axis == 0 ? amount : 0, axis == 1 ? amount : 0, axis == 2 ? amount : 0));
    }

    private static Mirror nextMirror(Mirror m) {
        return switch (m) {
            case NONE -> Mirror.LEFT_RIGHT;
            case LEFT_RIGHT -> Mirror.FRONT_BACK;
            case FRONT_BACK -> Mirror.NONE;
        };
    }

    private static String mirrorLabel(Mirror m) {
        return switch (m) {
            case NONE -> "keine";
            case LEFT_RIGHT -> "links/rechts";
            case FRONT_BACK -> "vorne/hinten";
        };
    }

    private BlockHitResult lookedAt() {
        if (client == null || client.player == null) return null;
        HitResult hit = client.player.pick(LOOK_RANGE, 1f, false);
        return hit instanceof BlockHitResult bhr && hit.getType() == HitResult.Type.BLOCK ? bhr : null;
    }

    private void save() {
        if (client == null || client.level == null) return;
        String name = SchematicFiles.safeName(captureName);
        BlockPos a = CaptureSelection.pos1(), b = CaptureSelection.pos2();
        if (!client.level.isLoaded(a) || !client.level.isLoaded(b)) {
            say("Eine Ecke ist zu weit weg – geh näher ran", true);
            return;
        }
        try {
            SchematicWriter.Result r = SchematicWriter.write(SchematicFiles.target(name), name,
                client.getUser().getName(), client.level, a, b);
            if (r.blocks() == 0) {
                say("Achtung: im gewählten Bereich ist nichts – Ecken prüfen (gespeichert als " + name + ")", true);
            } else {
                say("Gespeichert: " + name + " – " + r.blocks() + " Blöcke, " + r.kinds() + " Sorten, davon "
                    + r.withStates() + " mit Einstellungen (Richtung, Verzögerung …)", false);
            }
            coconut.builder.BuilderCore.LOG.info("[Builder] Gespeichert: {} - {}x{}x{}, {} Bloecke, {} Sorten ({} mit Eigenschaften), Ecken {} / {}",
                name, r.sizeX(), r.sizeY(), r.sizeZ(), r.blocks(), r.kinds(), r.withStates(), a.toShortString(), b.toShortString());
            files = SchematicFiles.list();
        } catch (Exception e) {
            say("Speichern fehlgeschlagen: " + e.getMessage(), true);
        }
    }

    // ------------------------------------------------------------------ Eingabe

    /** Klick im Tab. Liefert true, wenn er verbraucht wurde. */
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0) {
            boolean wasFocus = nameFocus;
            nameFocus = false;
            for (SliderHit s : sliders) {
                if (Ui.hovered(mx, my, s.x(), s.y(), s.w(), s.h())) {
                    dragging = s;
                    applySlider(mx);
                    return true;
                }
            }
            for (int i = hits.size() - 1; i >= 0; i--) {
                Hit h = hits.get(i);
                if (Ui.hovered(mx, my, h.x(), h.y(), h.w(), h.h())) {
                    h.action().run();
                    return true;
                }
            }
            return wasFocus;
        }
        return false;
    }

    public void mouseDragged(double mx, double my) {
        if (dragging != null) applySlider(mx);
    }

    public void mouseReleased() {
        dragging = null;
    }

    private void applySlider(double mx) {
        SliderHit s = dragging;
        double f = Mth.clamp((mx - (s.x() + 4)) / (double) Math.max(1, s.w() - 8), 0, 1);
        s.set().accept((int) Math.round(s.min() + f * (s.max() - s.min())));
    }

    public boolean mouseScrolled(double mx, double my, double vertical) {
        if (Ui.hovered(mx, my, cx, bodyY, cw, bodyH)) {
            scroll -= (int) Math.round(vertical * 22);
            return true;
        }
        return false;
    }

    public boolean keyPressed(KeyEvent input) {
        if (!nameFocus) return false;
        switch (input.key()) {
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (!captureName.isEmpty()) captureName = captureName.substring(0, captureName.length() - 1);
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                nameFocus = false;
                if (CaptureSelection.complete() && !SchematicFiles.safeName(captureName).isEmpty()) save();
            }
            case GLFW.GLFW_KEY_ESCAPE -> nameFocus = false;
            default -> {}
        }
        return true;
    }

    public boolean charTyped(CharacterEvent input) {
        if (!nameFocus) return false;
        int cp = input.codepoint();
        if (cp >= 32 && captureName.length() < 48) captureName += new String(Character.toChars(cp));
        return true;
    }

    private static String chestKeyName() {
        coconut.modules.builder.AutoBuilder ab = coconut.module.Modules.get(coconut.modules.builder.AutoBuilder.class);
        return ab == null ? "R" : ab.chestKey.get().toString();
    }
}

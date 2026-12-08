package coconut.modules.builder;

import coconut.builder.build.Builder;
import coconut.builder.config.BuilderConfig;
import coconut.builder.schematic.CaptureSelection;
import coconut.builder.store.BuilderStore;
import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.ActionSetting;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.misc.Keybind;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Baut eine Litematica-Schematic selbst nach. Alles wird hier in der Click-GUI eingestellt:
 * Datei waehlen, platzieren, verschieben, drehen, Kisten, Vorschau und "als Schematic speichern".
 *
 * <p>Die eigentliche Arbeit macht {@link Builder}. Das Modul ist der Schalter: an = bauen,
 * aus = stoppen; ist der Bau fertig, geht es von selbst aus.
 */
public class AutoBuilder extends Module {
    private final SettingGroup sgSchematic = settings.getDefaultGroup();
    private final SettingGroup sgPlace = settings.createGroup("Platzieren");
    private final SettingGroup sgSaved = settings.createGroup("Gespeicherte Platzierungen", false);
    private final SettingGroup sgBuild = settings.createGroup("Bauen");
    private final SettingGroup sgChests = settings.createGroup("Kisten");
    private final SettingGroup sgPreview = settings.createGroup("Vorschau", false);
    private final SettingGroup sgCapture = settings.createGroup("Als Schematic speichern", false);

    // ------------------------------------------------------------------ Schematic

    final Setting<String> file = sgSchematic.add(new ActionSetting.Builder()
        .name("schematic")
        .description("Welche Datei aus dem Ordner „schematics“ gebaut wird.")
        .summary(BuilderActions::fileSummary)
        .action(() -> BuilderActions.cycleFile(1, this::say))
        .rightAction(() -> BuilderActions.cycleFile(-1, this::say))
        .hint("Links: nächste Datei, Rechts: vorige")
        .cycle()
        .build());

    final Setting<String> litematica = sgSchematic.add(new ActionSetting.Builder()
        .name("from-litematica")
        .description("Die in Litematica platzierte Schematic übernehmen – Ort und Drehung kommen dann von dort.")
        .summary(() -> "Übernehmen")
        .action(() -> BuilderActions.fromLitematica(this::say))
        .build());

    final Setting<String> folder = sgSchematic.add(new ActionSetting.Builder()
        .name("open-folder")
        .description("Den Ordner „schematics“ öffnen, um .litematic-Dateien hineinzulegen.")
        .summary(() -> "Öffnen")
        .action(() -> BuilderActions.openFolder(this::say))
        .build());

    final Setting<String> material = sgSchematic.add(new ActionSetting.Builder()
        .name("material")
        .description("Was dir für den Rest des Baus noch fehlt.")
        .summary(BuilderActions::materialSummary)
        .action(() -> BuilderActions.listMaterial(this::say))
        .hint("Klick: Liste in den Chat")
        .build());

    // ------------------------------------------------------------------ Platzieren

    final Setting<String> place = sgPlace.add(new ActionSetting.Builder()
        .name("place")
        .description("Wo die Schematic beginnt (ihre untere Ecke).")
        .summary(BuilderActions::originSummary)
        .action(() -> BuilderActions.place(true, this::say))
        .rightAction(() -> BuilderActions.place(false, this::say))
        .hint("Links: vor dem Block, den du anschaust, Rechts: wo du stehst")
        .build());

    final Setting<String> moveX = sgPlace.add(axis("move-x", "X", 0));
    final Setting<String> moveY = sgPlace.add(axis("move-y", "Y (Höhe)", 1));
    final Setting<String> moveZ = sgPlace.add(axis("move-z", "Z", 2));

    final Setting<String> rotate = sgPlace.add(new ActionSetting.Builder()
        .name("rotate")
        .description("Die Schematic um 90° drehen.")
        .summary(BuilderActions::rotationSummary)
        .action(() -> BuilderActions.rotate(true, this::say))
        .rightAction(() -> BuilderActions.rotate(false, this::say))
        .hint("Links: rechts herum, Rechts: links herum")
        .cycle()
        .build());

    final Setting<String> mirror = sgPlace.add(new ActionSetting.Builder()
        .name("mirror")
        .description("Die Schematic spiegeln.")
        .summary(BuilderActions::mirrorSummary)
        .action(() -> BuilderActions.mirror(1, this::say))
        .rightAction(() -> BuilderActions.mirror(-1, this::say))
        .hint("Links: weiter, Rechts: zurück")
        .cycle()
        .build());

    // ------------------------------------------------------------------ Gespeicherte Platzierungen

    final Setting<String> saved = sgSaved.add(new ActionSetting.Builder()
        .name("saved")
        .description("Gespeicherte Platzierungen dieses Servers und dieser Dimension. Auswählen lädt Datei, Ort, Drehung und Spiegelung. Die letzte Platzierung wird ohnehin gemerkt.")
        .summary(BuilderActions::placementSummary)
        .action(() -> BuilderActions.cyclePlacement(1, this::say))
        .rightAction(() -> BuilderActions.cyclePlacement(-1, this::say))
        .hint("Links: nächste laden, Rechts: vorige")
        .cycle()
        .build());

    final Setting<String> savePlacement = sgSaved.add(new ActionSetting.Builder()
        .name("save-placement")
        .description("Die aktuelle Platzierung in die Liste aufnehmen – bleibt auch nach einem Neustart.")
        .summary(() -> "Speichern")
        .action(() -> say(BuilderStore.savePlacement()))
        .build());

    final Setting<String> deletePlacement = sgSaved.add(new ActionSetting.Builder()
        .name("delete-placement")
        .description("Die gerade ausgewählte gespeicherte Platzierung aus der Liste löschen.")
        .summary(() -> "Löschen")
        .action(() -> BuilderActions.deletePlacement(this::say))
        .build());

    // ------------------------------------------------------------------ Bauen

    final Setting<BuilderConfig.BuildMode> mode = sgBuild.add(new EnumSetting.Builder<BuilderConfig.BuildMode>()
        .name("mode")
        .description("Alles automatisch: läuft selbst, holt Material, räumt auf. Nur setzen: du läufst, er setzt, was in Reichweite liegt.")
        .defaultValue(BuilderConfig.BuildMode.FULL_AUTO)
        .build());

    final Setting<Boolean> replaceWrong = sgBuild.add(new BoolSetting.Builder()
        .name("replace-wrong")
        .description("Falsche Blöcke an Bauplan-Stellen abbauen und richtig neu setzen.")
        .defaultValue(true)
        .build());

    final Setting<Boolean> singleLayer = sgBuild.add(new BoolSetting.Builder()
        .name("single-layer")
        .description("Nur bestimmte Ebenen bauen (von – bis) und danach aufhören.")
        .defaultValue(false)
        .build());

    final Setting<Integer> layerNumber = sgBuild.add(new IntSetting.Builder()
        .name("layer")
        .description("Erste Ebene, die gebaut wird. 1 = unterste Ebene der Schematic.")
        .defaultValue(1)
        .range(1, 512)
        .sliderRange(1, 64)
        .visible(singleLayer::get)
        .build());

    final Setting<Integer> layerTo = sgBuild.add(new IntSetting.Builder()
        .name("layer-to")
        .description("Letzte Ebene, die gebaut wird. Gleich der ersten = nur eine Ebene.")
        .defaultValue(1)
        .range(1, 512)
        .sliderRange(1, 64)
        .visible(singleLayer::get)
        .build());

    final Setting<Boolean> clearSite = sgBuild.add(new BoolSetting.Builder()
        .name("clear-site")
        .description("Vor dem Bauen alles im Bereich abbauen, was dort nicht hingehört.")
        .defaultValue(false)
        .build());

    final Setting<String> team = sgBuild.add(new StringSetting.Builder()
        .name("team")
        .description("Namen der Mitspieler, die sich Bau und Abbau teilen (mit Komma getrennt, auf jedem Client gleich). Leer = allein.")
        .defaultValue("")
        .build());

    // ------------------------------------------------------------------ Kisten

    final Setting<String> chests = sgChests.add(new ActionSetting.Builder()
        .name("chests")
        .description("Markierte Nachschub-Kisten (pro Server und Dimension gespeichert). Markieren: Kiste anschauen und die Kisten-Taste drücken.")
        .summary(BuilderActions::chestSummary)
        .action(() -> BuilderActions.listChests(this::say))
        .hint("Klick: Liste in den Chat")
        .build());

    final Setting<String> clearChests = sgChests.add(new ActionSetting.Builder()
        .name("clear-chests")
        .description("Alle Kisten-Markierungen auf diesem Server und in dieser Dimension entfernen.")
        .summary(() -> "Alle entfernen")
        .action(() -> BuilderActions.clearChests(this::say))
        .build());

    /** Markiert die Kiste im Fadenkreuz als Nachschub-Kiste - geht auch, wenn das Modul aus ist. */
    public final Setting<Keybind> chestKey = sgChests.add(new KeybindSetting.Builder()
        .name("chest-key")
        .description("Kiste im Fadenkreuz als Nachschub-Kiste markieren oder die Markierung entfernen. Geht auch, wenn das Modul aus ist.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_R))
        .build());

    final Setting<Boolean> restock = sgChests.add(new BoolSetting.Builder()
        .name("restock")
        .description("Fehlt Material, zu den markierten Kisten laufen und nachfüllen.")
        .defaultValue(true)
        .build());

    final Setting<Boolean> stockpile = sgChests.add(new BoolSetting.Builder()
        .name("stockpile")
        .description("Dabei alles, was nicht mehr gebraucht wird, in die Kiste legen.")
        .defaultValue(true)
        .build());

    // ------------------------------------------------------------------ Vorschau

    final Setting<Boolean> preview = sgPreview.add(new BoolSetting.Builder()
        .name("preview")
        .description("Fehlende Blöcke als Geister in der Welt zeigen.")
        .defaultValue(true)
        .build());

    final Setting<Boolean> currentLayer = sgPreview.add(new BoolSetting.Builder()
        .name("current-layer")
        .description("Nur die unterste Ebene zeigen, auf der noch etwas fehlt.")
        .defaultValue(false)
        .build());

    final Setting<Boolean> throughWalls = sgPreview.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Fehlende Blöcke auch durch Wände sehen.")
        .defaultValue(false)
        .build());

    final Setting<Integer> previewRange = sgPreview.add(new IntSetting.Builder()
        .name("preview-range")
        .description("Bis zu dieser Entfernung (Blöcke) wird die Vorschau gezeigt.")
        .defaultValue(48)
        .range(BuilderConfig.PREVIEW_RANGE_MIN, BuilderConfig.PREVIEW_RANGE_MAX)
        .sliderRange(BuilderConfig.PREVIEW_RANGE_MIN, BuilderConfig.PREVIEW_RANGE_MAX)
        .build());

    // ------------------------------------------------------------------ Als Schematic speichern

    final Setting<String> capture1 = sgCapture.add(corner("corner-1", "Erste Ecke des Bereichs, der als Schematic gespeichert wird.",
        CaptureSelection::pos1, CaptureSelection::setPos1));
    final Setting<String> capture2 = sgCapture.add(corner("corner-2", "Gegenüberliegende Ecke.",
        CaptureSelection::pos2, CaptureSelection::setPos2));

    final Setting<String> captureName = sgCapture.add(new StringSetting.Builder()
        .name("file-name")
        .description("Name der neuen Datei im Ordner „schematics“, z. B. mein_haus.")
        .defaultValue("")
        .placeholder("mein_haus")
        .build());

    final Setting<String> captureSave = sgCapture.add(new ActionSetting.Builder()
        .name("save-schematic")
        .description("Den Bereich zwischen den Ecken als .litematic-Datei speichern.")
        .summary(() -> {
            int[] s = captureSize();
            return s == null ? "Ecken fehlen" : "Speichern · " + BuilderActions.sizeSummary(s);
        })
        .action(() -> BuilderActions.capture(captureName.get(), this::say))
        .build());

    final Setting<String> captureClear = sgCapture.add(new ActionSetting.Builder()
        .name("clear-corners")
        .description("Beide Ecken zurücksetzen.")
        .summary(() -> "Zurücksetzen")
        .action(() -> { CaptureSelection.clear(); say("Ecken zurückgesetzt"); })
        .build());

    public AutoBuilder() {
        super(Categories.Builder, "auto-builder",
            "Baut eine Litematica-Schematic selbst nach: läuft, holt Material aus Kisten, baut Säulen und Wege. Schematic oben auswählen und platzieren.",
            "schematic", "builder", "printer");
    }

    // ------------------------------------------------------------------ Bausteine

    private ActionSetting axis(String name, String label, int axis) {
        return new ActionSetting.Builder()
            .name(name)
            .description("Die Platzierung um einen Block entlang " + label + " verschieben.")
            .summary(() -> BuilderActions.axisSummary(axis))
            .action(() -> BuilderActions.nudge(axis, 1, this::say))
            .rightAction(() -> BuilderActions.nudge(axis, -1, this::say))
            .hint("Links: +1, Rechts: −1")
            .cycle()
            .build();
    }

    private ActionSetting corner(String name, String description, Supplier<BlockPos> get, Consumer<BlockPos> set) {
        return new ActionSetting.Builder()
            .name(name)
            .description(description)
            .summary(() -> BuilderActions.cornerSummary(get.get()))
            .action(() -> BuilderActions.setCorner(set, true, false, this::say))
            .rightAction(() -> BuilderActions.setCorner(set, false, false, this::say))
            .hint("Links: der Block, den du anschaust, Rechts: wo du stehst")
            .build();
    }

    private static int[] captureSize() {
        if (!CaptureSelection.complete()) return null;
        BlockPos a = CaptureSelection.pos1();
        BlockPos b = CaptureSelection.pos2();
        return new int[] {Math.abs(a.getX() - b.getX()) + 1, Math.abs(a.getY() - b.getY()) + 1, Math.abs(a.getZ() - b.getZ()) + 1};
    }

    private void say(String msg) {
        if (msg != null && !msg.isBlank()) info(msg);
    }

    // ------------------------------------------------------------------ An/Aus

    @Override
    public void onActivate() {
        Builder b = Builder.INSTANCE;
        if (b.isRunning() && !b.isMining()) return;
        if (b.isRunning()) b.stop();
        BuilderSettings.push();
        b.start();
        if (!b.isRunning()) {
            info(b.info() + " – oben in den Einstellungen von Auto Builder.");
            toggle();
        }
    }

    @Override
    public void onDeactivate() {
        Builder b = Builder.INSTANCE;
        if (b.isRunning() && !b.isMining()) b.stop();
    }

    private boolean seenRunning;

    @EventHandler
    private void onTick(TickEvent.Post event) {
        Builder b = Builder.INSTANCE;
        if (!b.isRunning() || b.isMining()) {
            // Nur melden, wenn wirklich etwas lief (nicht beim Wiederherstellen nach dem Neustart)
            String why = seenRunning ? b.info() : null;
            seenRunning = false;
            toggle();
            if (why != null && !why.isBlank()) info(why);
        } else {
            seenRunning = true;
        }
    }

    @Override
    public String getInfoString() {
        if (mc.world == null) return null;
        int[] p = Builder.INSTANCE.progress(mc.world);
        return p == null ? null : p[0] + "/" + p[1];
    }
}

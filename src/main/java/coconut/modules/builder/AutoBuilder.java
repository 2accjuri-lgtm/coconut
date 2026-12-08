package coconut.modules.builder;

import coconut.builder.build.Builder;
import coconut.builder.config.BuilderConfig;
import coconut.builder.gui.BuilderScreen;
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
import org.lwjgl.glfw.GLFW;

/**
 * Baut die platzierte Schematic (Litematica-Datei oder Litematica-Platzierung) selbst nach.
 *
 * <p>Die eigentliche Arbeit macht {@link Builder} - dieses Modul ist nur der Schalter und
 * haelt die Einstellungen. Schematic waehlen, platzieren und drehen geht im Builder-Fenster
 * ({@link #windowKey}, Standard B). Das Modul spiegelt den Zustand des Builders: wird im
 * Fenster gestartet, geht es an; ist der Bau fertig oder gestoppt, geht es aus.
 */
public class AutoBuilder extends Module {
    private final SettingGroup sgBuild = settings.getDefaultGroup();
    private final SettingGroup sgChests = settings.createGroup("Kisten");
    private final SettingGroup sgPreview = settings.createGroup("Vorschau");
    private final SettingGroup sgControl = settings.createGroup("Bedienung");

    /** Knopf: Builder-Fenster auf dem Reiter "Schematic" oeffnen (Datei waehlen, platzieren, drehen). */
    final Setting<String> schematic = sgBuild.add(new ActionSetting.Builder()
        .name("schematic")
        .description("Schematic auswählen, platzieren, drehen und spiegeln – öffnet das Builder-Fenster.")
        .summary(AutoBuilder::schematicSummary)
        .action(() -> mc().setScreen(BuilderScreen.schematic(mc().currentScreen)))
        .build());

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

    /** Knopf: Reiter "Kisten" (markierte Nachschub-Kisten ansehen/entfernen). */
    final Setting<String> chests = sgChests.add(new ActionSetting.Builder()
        .name("chests")
        .description("Markierte Nachschub-Kisten ansehen und entfernen. Markieren: Kiste anschauen und die Kisten-Taste drücken.")
        .summary(() -> {
            int n = coconut.builder.restock.RestockManager.marks().size();
            return n == 0 ? "keine markiert" : n + (n == 1 ? " Kiste" : " Kisten");
        })
        .action(() -> mc().setScreen(BuilderScreen.chests(mc().currentScreen)))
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

    /** Oeffnet das Builder-Fenster - geht auch, wenn das Modul aus ist (siehe {@code coconut.builder.input.Keys}). */
    public final Setting<Keybind> windowKey = sgControl.add(new KeybindSetting.Builder()
        .name("window-key")
        .description("Öffnet das Builder-Fenster (Schematic wählen, platzieren, Abbau-Bereich, Kisten). Geht auch, wenn das Modul aus ist.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_B))
        .build());

    /** Markiert die Kiste im Fadenkreuz als Nachschub-Kiste - geht auch, wenn das Modul aus ist. */
    public final Setting<Keybind> chestKey = sgControl.add(new KeybindSetting.Builder()
        .name("chest-key")
        .description("Kiste im Fadenkreuz als Nachschub-Kiste markieren oder die Markierung entfernen.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_R))
        .build());

    private static String schematicSummary() {
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null) return "keine gewählt";
        String name = b.schematic().name();
        if (name.length() > 18) name = name.substring(0, 17) + "…";
        return b.placed() == null ? name + " – nicht platziert" : name;
    }

    public AutoBuilder() {
        super(Categories.Builder, "auto-builder",
            "Baut eine Litematica-Schematic selbst nach: läuft, holt Material aus Kisten, baut Säulen und Wege. Platzieren im Builder-Fenster.",
            "schematic", "builder", "printer");
    }

    @Override
    public void onActivate() {
        Builder b = Builder.INSTANCE;
        if (b.isRunning() && !b.isMining()) return; // im Fenster gestartet - nur nachziehen
        if (b.isRunning()) b.stop();
        BuilderSettings.push();
        b.start();
        if (!b.isRunning()) {
            info(b.info() + " – dafür geht jetzt das Builder-Fenster auf.");
            toggle();
            // Gleich dorthin, wo man Schematic auswaehlt und platziert
            mc.execute(() -> mc.setScreen(BuilderScreen.schematic(mc.currentScreen)));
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

    /** Fenster oeffnen (Klick in der Click-GUI ist nicht noetig - die Taste reicht). */
    public static void openWindow() {
        mc().setScreen(new BuilderScreen());
    }

    private static net.minecraft.client.MinecraftClient mc() {
        return net.minecraft.client.MinecraftClient.getInstance();
    }
}

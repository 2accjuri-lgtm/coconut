package coconut.modules.builder;

import coconut.builder.build.Builder;
import coconut.builder.config.BuilderConfig;
import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.ActionSetting;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.builder.mine.MineSelection;
import coconut.builder.store.BuilderStore;
import net.minecraft.util.math.BlockPos;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Baut einen markierten Bereich ab - Schicht fuer Schicht, mit 3x3-Spitzhacke als 3x3-Gang.
 *
 * <p>Die Ecken werden hier in der Click-GUI gesetzt und pro Server und Dimension gespeichert. Wie {@link AutoBuilder} spiegelt das Modul nur den Zustand des {@link Builder}.
 */
public class AreaMiner extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    final Setting<String> corner1 = sgGeneral.add(corner("corner-1", "Erste Ecke des Bereichs, der abgebaut wird.",
        MineSelection::pos1, MineSelection::setPos1));
    final Setting<String> corner2 = sgGeneral.add(corner("corner-2", "Gegenüberliegende Ecke (oben oder unten, egal).",
        MineSelection::pos2, MineSelection::setPos2));

    final Setting<String> size = sgGeneral.add(new ActionSetting.Builder()
        .name("size")
        .description("Größe des Bereichs in Blöcken (Breite × Höhe × Tiefe). Klick setzt beide Ecken zurück.")
        .summary(() -> BuilderActions.sizeSummary(MineSelection.size()))
        .action(() -> { MineSelection.clear(); say("Ecken zurückgesetzt"); })
        .hint("Klick: Ecken zurücksetzen")
        .build());

    final Setting<BuilderConfig.MineMode> mode = sgGeneral.add(new EnumSetting.Builder<BuilderConfig.MineMode>()
        .name("mode")
        .description("3x3-Spitzhacke: gräbt je drei Schichten als 3x3-Gang (Server baut 3x3 ab). Block für Block: jeder Block mit dem besten Werkzeug.")
        .defaultValue(BuilderConfig.MineMode.GRID_3X3)
        .build());

    final Setting<Boolean> autoMend = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-mend")
        .description("Werkzeug vor dem Kaputtgehen mit XP-Flaschen reparieren (Mending). Sind keine Flaschen mehr da, kauft er 64 im /shop nach.")
        .defaultValue(true)
        .build());

    final Setting<Boolean> sellWhenFull = sgGeneral.add(new BoolSetting.Builder()
        .name("sell-when-full")
        .description("Bei vollem Inventar und vor dem XP-Flaschen-Kauf Unnötiges per /sell verkaufen (HugoSMP).")
        .defaultValue(true)
        .build());

    final Setting<Boolean> dropJunk = sgGeneral.add(new BoolSetting.Builder()
        .name("drop-junk")
        .description("Was /sell nicht nimmt: Bruchstein, Erde, Kies & Co. wegwerfen, ein Stapel bleibt zum Überbrücken.")
        .defaultValue(true)
        .build());

    final Setting<Boolean> sealFluids = sgGeneral.add(new BoolSetting.Builder()
        .name("seal-fluids")
        .description("Lava und Wasser, die in das Loch laufen würden, erst mit Bruchstein & Co. zubauen. So trocknen Lavaseen und Wasserhöhlen aus, statt dass Blöcke daneben stehen bleiben.")
        .defaultValue(true)
        .build());

    private final SettingGroup sgSaved = settings.createGroup("Gespeicherte Bereiche");

    final Setting<String> saved = sgSaved.add(new ActionSetting.Builder()
        .name("saved")
        .description("Gespeicherte Bereiche dieses Servers und dieser Dimension. Auswählen übernimmt die Ecken. Die zuletzt gesetzten Ecken werden ohnehin gemerkt.")
        .summary(BuilderActions::areaSummary)
        .action(() -> BuilderActions.cycleArea(1, this::say))
        .rightAction(() -> BuilderActions.cycleArea(-1, this::say))
        .hint("Links: nächsten laden, Rechts: vorigen")
        .cycle()
        .build());

    final Setting<String> saveArea = sgSaved.add(new ActionSetting.Builder()
        .name("save-area")
        .description("Den aktuellen Bereich in die Liste aufnehmen – bleibt auch nach einem Neustart.")
        .summary(() -> "Speichern")
        .action(() -> say(BuilderStore.saveArea()))
        .build());

    final Setting<String> deleteArea = sgSaved.add(new ActionSetting.Builder()
        .name("delete-area")
        .description("Den gerade ausgewählten gespeicherten Bereich aus der Liste löschen.")
        .summary(() -> "Löschen")
        .action(() -> BuilderActions.deleteArea(this::say))
        .build());

    public AreaMiner() {
        super(Categories.Builder, "area-miner",
            "Baut den markierten Bereich ab: Schicht für Schicht, isst, repariert, verkauft. Ecken oben in den Einstellungen setzen.",
            "mine-area", "excavate");
    }

    @Override
    public void onActivate() {
        Builder b = Builder.INSTANCE;
        if (b.isRunning() && b.isMining()) return; // laeuft schon - nur nachziehen
        BuilderSettings.push();
        String err = b.startMining();
        if (err != null || !b.isRunning()) {
            info((err != null ? err : b.info()) + " – oben in den Einstellungen von Area Miner.");
            toggle();
        }
    }

    private ActionSetting corner(String name, String description, Supplier<BlockPos> get, Consumer<BlockPos> set) {
        return new ActionSetting.Builder()
            .name(name)
            .description(description)
            .summary(() -> BuilderActions.cornerSummary(get.get()))
            .action(() -> BuilderActions.setCorner(set, true, true, this::say))
            .rightAction(() -> BuilderActions.setCorner(set, false, true, this::say))
            .hint("Links: der Block, den du anschaust, Rechts: der Block, auf dem du stehst")
            .build();
    }

    private void say(String msg) {
        if (msg != null && !msg.isBlank()) info(msg);
    }

    @Override
    public void onDeactivate() {
        Builder b = Builder.INSTANCE;
        if (b.isRunning() && b.isMining()) b.stop();
    }

    private boolean seenRunning;

    @EventHandler
    private void onTick(TickEvent.Post event) {
        Builder b = Builder.INSTANCE;
        if (!b.isRunning() || !b.isMining()) {
            // Nur melden, wenn wirklich etwas lief (nicht beim Wiederherstellen nach dem Neustart)
            String why = seenRunning ? b.info() : null;
            seenRunning = false;
            toggle();
            if (why != null && !why.isBlank()) info(why);
        } else {
            seenRunning = true;
        }
    }
}

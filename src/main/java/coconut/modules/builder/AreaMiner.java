package coconut.modules.builder;

import coconut.builder.build.Builder;
import coconut.builder.config.BuilderConfig;
import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.ActionSetting;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;

/**
 * Baut einen markierten Bereich ab - Schicht fuer Schicht, mit 3x3-Spitzhacke als 3x3-Gang.
 *
 * <p>Die Ecken werden im Builder-Fenster (Reiter "Abbau") gesetzt und pro Server und Dimension
 * gespeichert. Wie {@link AutoBuilder} spiegelt das Modul nur den Zustand des {@link Builder}.
 */
public class AreaMiner extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    /** Knopf: Builder-Fenster auf dem Reiter "Abbau" oeffnen (Ecken setzen, gespeicherte Bereiche). */
    final Setting<String> area = sgGeneral.add(new ActionSetting.Builder()
        .name("area")
        .description("Die zwei Ecken des Abbaubereichs setzen oder einen gespeicherten Bereich laden – öffnet das Builder-Fenster.")
        .summary(() -> {
            int[] s = coconut.builder.mine.MineSelection.size();
            if (s != null) return s[0] + "×" + s[1] + "×" + s[2];
            return coconut.builder.mine.MineSelection.pos1() == null && coconut.builder.mine.MineSelection.pos2() == null
                ? "keine Ecken" : "eine Ecke fehlt";
        })
        .action(() -> {
            var mc = net.minecraft.client.MinecraftClient.getInstance();
            mc.setScreen(coconut.builder.gui.BuilderScreen.mine(mc.currentScreen));
        })
        .build());

    final Setting<BuilderConfig.MineMode> mode = sgGeneral.add(new EnumSetting.Builder<BuilderConfig.MineMode>()
        .name("mode")
        .description("3x3-Spitzhacke: gräbt je drei Schichten als 3x3-Gang (Server baut 3x3 ab). Block für Block: jeder Block mit dem besten Werkzeug.")
        .defaultValue(BuilderConfig.MineMode.GRID_3X3)
        .build());

    final Setting<Boolean> autoMend = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-mend")
        .description("Werkzeug vor dem Kaputtgehen mit XP-Flaschen reparieren (Mending).")
        .defaultValue(true)
        .build());

    final Setting<Boolean> sellWhenFull = sgGeneral.add(new BoolSetting.Builder()
        .name("sell-when-full")
        .description("Bei vollem Inventar Unnötiges per /sell verkaufen (HugoSMP).")
        .defaultValue(true)
        .build());

    final Setting<Boolean> dropJunk = sgGeneral.add(new BoolSetting.Builder()
        .name("drop-junk")
        .description("Was /sell nicht nimmt: Bruchstein, Erde, Kies & Co. wegwerfen, ein Stapel bleibt zum Überbrücken.")
        .defaultValue(true)
        .build());

    public AreaMiner() {
        super(Categories.Builder, "area-miner",
            "Baut den markierten Bereich ab: Schicht für Schicht, isst, repariert, verkauft. Ecken im Builder-Fenster setzen.",
            "mine-area", "excavate");
    }

    @Override
    public void onActivate() {
        Builder b = Builder.INSTANCE;
        if (b.isRunning() && b.isMining()) return; // im Fenster gestartet - nur nachziehen
        BuilderSettings.push();
        String err = b.startMining();
        if (err != null || !b.isRunning()) {
            info((err != null ? err : b.info()) + " – dafür geht jetzt das Builder-Fenster auf.");
            toggle();
            // Gleich dorthin, wo man die Ecken setzt
            mc.execute(() -> mc.setScreen(coconut.builder.gui.BuilderScreen.mine(mc.currentScreen)));
        }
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

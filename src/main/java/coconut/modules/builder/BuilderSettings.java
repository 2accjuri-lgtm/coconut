package coconut.modules.builder;

import coconut.builder.build.Builder;
import coconut.builder.config.BuilderConfig;
import coconut.module.Modules;

import java.util.ArrayList;
import java.util.List;

/**
 * Bruecke zwischen den Coconut-Einstellungen der Builder-Module und {@link BuilderConfig}.
 *
 * <p>Gespeichert wird nur in den Coconut-Einstellungen (config.nbt, Profile). Der Builder-Code
 * liest weiter seine {@code BuilderConfig}-Felder: {@link #push()} kopiert jeden Tick die
 * Einstellungen hinein, {@link #pull()} schreibt Werte zurueck, die der Builder selbst setzt (z. B. alte autobuilder.json).
 */
public final class BuilderSettings {
    private BuilderSettings() {}

    /** Einstellungen -> BuilderConfig. Billig (ein paar Zuweisungen), laeuft jeden Tick. */
    public static void push() {
        AutoBuilder ab = Modules.get(AutoBuilder.class);
        AreaMiner am = Modules.get(AreaMiner.class);
        if (ab == null || am == null) return;
        BuilderConfig c = BuilderConfig.get();
        c.buildMode = ab.mode.get();
        c.replaceWrong = ab.replaceWrong.get();
        c.singleLayer = ab.singleLayer.get();
        c.layerNumber = ab.layerNumber.get();
        c.layerTo = ab.layerTo.get();
        if (c.mineOut != ab.clearSite.get()) {
            c.mineOut = ab.clearSite.get();
            Builder.INSTANCE.invalidate();
        }
        List<String> team = parseTeam(ab.team.get());
        if (!team.equals(c.team)) {
            c.team = team;
            Builder.INSTANCE.teamChanged();
        }
        c.restockWhenEmpty = ab.restock.get();
        c.stockpileInChests = ab.stockpile.get();
        c.showPreview = ab.preview.get();
        c.onlyCurrentLayer = ab.currentLayer.get();
        c.seeThroughWalls = ab.throughWalls.get();
        c.previewRange = ab.previewRange.get();
        c.mineMode = am.mode.get();
        c.autoMend = am.autoMend.get();
        c.sellWhenFull = am.sellWhenFull.get();
        c.dropJunk = am.dropJunk.get();
        c.sealFluids = am.sealFluids.get();
    }

    /** BuilderConfig -> Einstellungen (nach der Uebernahme der alten autobuilder.json). */
    public static void pull() {
        AutoBuilder ab = Modules.get(AutoBuilder.class);
        AreaMiner am = Modules.get(AreaMiner.class);
        if (ab == null || am == null) return;
        BuilderConfig c = BuilderConfig.get();
        setIfChanged(ab.mode, c.buildMode);
        setIfChanged(ab.replaceWrong, c.replaceWrong);
        setIfChanged(ab.singleLayer, c.singleLayer);
        setIfChanged(ab.layerNumber, c.layerNumber);
        setIfChanged(ab.layerTo, c.layerTo);
        setIfChanged(ab.clearSite, c.mineOut);
        setIfChanged(ab.team, String.join(", ", c.team));
        setIfChanged(ab.restock, c.restockWhenEmpty);
        setIfChanged(ab.stockpile, c.stockpileInChests);
        setIfChanged(ab.preview, c.showPreview);
        setIfChanged(ab.currentLayer, c.onlyCurrentLayer);
        setIfChanged(ab.throughWalls, c.seeThroughWalls);
        setIfChanged(ab.previewRange, c.previewRange);
        setIfChanged(am.mode, c.mineMode);
        setIfChanged(am.autoMend, c.autoMend);
        setIfChanged(am.sellWhenFull, c.sellWhenFull);
        setIfChanged(am.dropJunk, c.dropJunk);
        setIfChanged(am.sealFluids, c.sealFluids);
    }

    private static <T> void setIfChanged(coconut.setting.Setting<T> s, T value) {
        if (value != null && !value.equals(s.get())) s.set(value);
    }

    static List<String> parseTeam(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String n : raw.split("[\\s,;]+")) if (!n.isBlank() && !out.contains(n)) out.add(n);
        return out;
    }
}

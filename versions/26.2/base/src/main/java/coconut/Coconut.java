package coconut;

import coconut.config.ConfigManager;
import coconut.stats.Statistics;
import coconut.event.EventBus;
import coconut.event.EventHandler;
import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.gui.ClickGuiScreen;
import coconut.module.Modules;
import coconut.modules.macros.AncientFarmer;
import coconut.modules.macros.AncientSearchRecording;
import coconut.render.Fonts;
import coconut.render.FullScreenRenderer;
import coconut.render.Renderer2D;
import coconut.util.Utils;
import coconut.util.misc.Names;
import coconut.util.misc.input.KeyAction;
import coconut.util.misc.input.KeyBinds;
import coconut.util.network.Async;
import coconut.util.player.Rotations;
import coconut.util.render.RenderUtils;
import coconut.util.render.color.RainbowColors;
import coconut.util.world.BlockUtils;
import coconut.util.world.OwnWater;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Einstiegspunkt.
 *
 * <p>Der Client besteht aus vier Schichten, die nur nach unten zeigen:
 * <ol>
 *   <li>{@code modules} - die eigentlichen Features</li>
 *   <li>{@code module}, {@code setting}, {@code event}, {@code config} - der Kern</li>
 *   <li>{@code util}, {@code render} - Werkzeuge</li>
 *   <li>{@code mixin} - die Haken in Minecraft, die Events feuern</li>
 * </ol>
 * Die {@code gui} liest den Kern, aber niemand liest die GUI.
 */
public class Coconut implements ClientModInitializer {
    public static final String MOD_ID = "coconut";
    public static final String NAME = "Coconut";
    public static final String VERSION = "26.1.2";

    public static final Logger LOG = LoggerFactory.getLogger(NAME);
    public static final EventBus EVENTS = new EventBus();

    public static Minecraft mc;
    public static Path FOLDER;

    /** Ob die Features bereits initialisiert wurden. */
    private static boolean started;

    public static Identifier identifier(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    /**
     * Laeuft, bevor es einen MinecraftClient gibt - hier darf noch fast nichts passieren.
     * Die eigentliche Initialisierung macht {@link #lateInit()}, aufgerufen vom
     * MinecraftClientMixin am Ende des MinecraftClient-Konstruktors.
     */
    @Override
    public void onInitializeClient() {
        LOG.info("{} {}", NAME, VERSION);
    }

    /** Initialisiert die gemeinsamen Helfer und startet den Client. */
    public static void lateInit() {
        mc = Minecraft.getInstance();
        FOLDER = FabricLoader.getInstance().getGameDir().resolve(MOD_ID);

        // Statische Helfer in Abhaengigkeitsreihenfolge hochfahren.
        Async.init();
        Utils.init();
        Names.init();
        Renderer2D.init();
        FullScreenRenderer.init();
        Fonts.refresh();
        BlockUtils.init();
        Rotations.init();
        RenderUtils.init();

        startFeatures();
    }

    private static synchronized void startFeatures() {
        if (started) return;

        started = true;

        Modules.init();
        RainbowColors.init();
        OwnWater.init();
        Statistics.init();
        AncientSearchRecording.init();
        coconut.util.misc.NoRiskHudCache.init();
        coconut.util.misc.InventoryCloseSync.init();

        EVENTS.subscribe(Coconut.class);

        ConfigManager.load();
        coconut.builder.BuilderCore.init();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            AncientFarmer.flushDiagnosticsAtShutdown();
            AncientSearchRecording.flushAtShutdown();
            coconut.builder.store.BuilderStore.flush();
            ConfigManager.save();
        }, "coconut-save"));

        LOG.info("{} bereit - GUI mit {} oeffnen", NAME, KeyBinds.OPEN_GUI.getTranslatedKeyMessage().getString());
    }

    @EventHandler
    private static void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press && KeyBinds.OPEN_GUI.matches(event.input)) openGui();
    }

    @EventHandler
    private static void onMouseClick(MouseClickEvent event) {
        if (event.action == KeyAction.Press && KeyBinds.OPEN_GUI.matchesMouse(event.click)) openGui();
    }

    /**
     * Die GUI oeffnen - im Spiel und im Hauptmenue.
     *
     * <p>Im Menue gibt es weder Welt noch Spieler; die Einstellungen liegen trotzdem schon
     * bereit, und wer vor dem Beitritt etwas umstellen will, soll das koennen. Aus dem
     * Menue heraus wird der Rueckweg mitgegeben, damit das Schliessen wieder dort landet.
     */
    private static void openGui() {
        if (mc.gui.screen() == null && Utils.canUpdate()) {
            mc.gui.setScreen(new ClickGuiScreen());
        } else if (mc.gui.screen() instanceof TitleScreen menu) {
            mc.gui.setScreen(new ClickGuiScreen(menu));
        }
    }

    /** Beim Verlassen einer Welt sichern - der Shutdown-Hook faengt nur den Programmende-Fall. */
    @EventHandler
    private static void onGameLeft(GameLeftEvent event) {
        coconut.builder.store.BuilderStore.flush();
        ConfigManager.save();
    }

}

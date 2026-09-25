package coconut;

import coconut.config.ConfigManager;
import coconut.event.EventBus;
import coconut.event.EventHandler;
import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.gui.ClickGuiScreen;
import coconut.license.LicenseManager;
import coconut.license.LicenseResult;
import coconut.license.LicenseStorage;
import net.minecraft.client.gui.screen.TitleScreen;
import coconut.module.Modules;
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
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Identifier;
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
    public static final String VERSION = "1.0.0";

    public static final Logger LOG = LoggerFactory.getLogger(NAME);
    public static final EventBus EVENTS = new EventBus();

    public static MinecraftClient mc;
    public static Path FOLDER;

    /** Ob die Features schon laufen - die Lizenz gibt sie genau einmal frei. */
    private static boolean started;

    public static Identifier identifier(String path) {
        return Identifier.of(MOD_ID, path);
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

    /**
     * Faehrt die Grundlagen hoch und prueft die Lizenz.
     *
     * <p>Was hier laeuft, ist nur das Geruest: Faden-Pool, Zeichenwerkzeug, Schriften. Die
     * eigentlichen Features kommen erst in {@link #startFeatures()}, und das ruft nur, wer
     * eine gueltige Lizenz hat. Ohne sie bleibt der Client ein Minecraft mit einem
     * Aktivierungsfenster - keine Module, keine Haken in den Events, keine Konfiguration.
     */
    public static void lateInit() {
        mc = MinecraftClient.getInstance();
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

        LicenseResult license = LicenseManager.init(LicenseStorage.shared(FOLDER));
        if (license.unlocked()) startFeatures();
        else LOG.info("{} wartet auf die Aktivierung.", NAME);
    }

    /**
     * Schaltet den Client scharf. Laeuft entweder gleich beim Start oder direkt nach einer
     * erfolgreichen Aktivierung - und in jedem Fall nur einmal.
     */
    public static synchronized void startFeatures() {
        if (started) return;
        if (!LicenseManager.unlocked()) return;

        started = true;

        Modules.init();
        RainbowColors.init();
        OwnWater.init();

        EVENTS.subscribe(Coconut.class);

        ConfigManager.load();
        Runtime.getRuntime().addShutdownHook(new Thread(ConfigManager::save, "coconut-save"));

        LOG.info("{} bereit - GUI mit {} oeffnen", NAME, KeyBinds.OPEN_GUI.getBoundKeyLocalizedText().getString());
    }

    public static boolean started() {
        return started;
    }

    @EventHandler
    private static void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press && KeyBinds.OPEN_GUI.matchesKey(event.input)) openGui();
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
        if (mc.currentScreen == null && Utils.canUpdate()) {
            mc.setScreen(new ClickGuiScreen());
        } else if (mc.currentScreen instanceof TitleScreen menu) {
            mc.setScreen(new ClickGuiScreen(menu));
        }
    }

    /** Beim Verlassen einer Welt sichern - der Shutdown-Hook faengt nur den Programmende-Fall. */
    @EventHandler
    private static void onGameLeft(GameLeftEvent event) {
        ConfigManager.save();
    }

}

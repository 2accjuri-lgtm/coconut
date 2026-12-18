package coconut.builder;

import coconut.builder.build.Aim;
import coconut.builder.build.Builder;
import coconut.builder.config.BuilderConfig;
import coconut.builder.hud.Hud;
import coconut.builder.input.Keys;
import coconut.builder.render.GhostRenderer;
import coconut.builder.store.BuilderStore;
import coconut.module.Modules;
import coconut.modules.builder.AreaMiner;
import coconut.modules.builder.AutoBuilder;
import coconut.modules.builder.BuilderSettings;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Der Autobuilder (frueher eigene Mod "Auto Builder") als Teil von Coconut.
 *
 * <p>Verdrahtet Tick-Loop, Welt-Vorschau, HUD und Tasten. Der Builder-Code selbst ist
 * unveraendert uebernommen und bewusst mixin-frei; bedient wird er ueber die Module
 * {@link AutoBuilder} und {@link AreaMiner} - komplett in der Click-GUI.
 */
public final class BuilderCore {
    private BuilderCore() {}

    public static final Logger LOG = LoggerFactory.getLogger("Coconut Builder");

    private static boolean started;

    /** Nach {@code Modules.init()} und dem Laden der Config aufrufen. */
    public static void init() {
        if (started) return;
        started = true;
        BuilderConfig.migrateLegacy();
        BuilderSettings.push();
        Keys.init();
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            Watchdog.beat();
            BuilderSettings.push();
            BuilderStore.tick();
            // Erst der Builder (entscheidet, wohin geschaut wird), dann der Blick: ein neues Ziel wird so noch im selben
            // Tick angedreht und geht mit dem naechsten Bewegungspaket an den Server (siehe Aim.settled).
            Builder.INSTANCE.tick();
            Aim.tick();
            GhostRenderer.tick();
            mirrorModules();
        });
        LevelRenderEvents.END_EXTRACTION.register(context -> GhostRenderer.render());
        HudElementRegistry.addLast(net.minecraft.resources.Identifier.fromNamespaceAndPath("coconut", "builder_hud"), (ctx, tickCounter) -> Hud.render(ctx));
    }

    /** Laeuft der Builder, ohne dass das Modul an ist -> Modul anzeigen (das Ausschalten machen die Module selbst). */
    private static void mirrorModules() {
        Builder b = Builder.INSTANCE;
        if (!b.isRunning()) return;
        AutoBuilder ab = Modules.get(AutoBuilder.class);
        AreaMiner am = Modules.get(AreaMiner.class);
        if (b.isMining()) {
            if (am != null && !am.isActive()) am.toggle();
        } else if (ab != null && !ab.isActive()) {
            ab.toggle();
        }
    }
}

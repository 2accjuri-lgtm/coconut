package coconut.builder.build;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.math.BlockPos;

/**
 * Pathfinding-Anbindung an Baritone - <b>vollstaendig ueber Reflection</b>.
 *
 * <p>Wichtig: Baritone darf hier nicht direkt (per {@code import baritone.*})
 * referenziert werden. Sonst scheitert bereits das Verifizieren dieser Klasse
 * mit {@code NoClassDefFoundError}, wenn Baritone nicht installiert ist - und
 * das faengt kein try/catch im Methodenrumpf ab. Ueber Reflection wird nichts
 * hart gelinkt; ohne Baritone ist alles ein harmloser No-op.
 */
public final class Pather {
    private Pather() {}

    private static boolean unavailable;

    public static boolean available() {
        if (unavailable) return false;
        try {
            return FabricLoader.getInstance().isModLoaded("baritone");
        } catch (Throwable t) {
            unavailable = true;
            return false;
        }
    }

    /** In Reichweite (Radius) von {@code pos} laufen. */
    public static void pathNear(BlockPos pos, int range) {
        if (!available()) return;
        try {
            Object process = customGoalProcess();
            Class<?> goalClass = Class.forName("baritone.api.pathing.goals.Goal");
            Object goal = Class.forName("baritone.api.pathing.goals.GoalNear")
                .getConstructor(BlockPos.class, int.class).newInstance(pos, range);
            process.getClass().getMethod("setGoalAndPath", goalClass).invoke(process, goal);
        } catch (Throwable t) {
            unavailable = true;
        }
    }

    public static boolean isPathing() {
        if (!available()) return false;
        try {
            Object behavior = primaryBaritone().getClass().getMethod("getPathingBehavior")
                .invoke(primaryBaritone());
            return (boolean) behavior.getClass().getMethod("isPathing").invoke(behavior);
        } catch (Throwable t) {
            unavailable = true;
            return false;
        }
    }

    public static void stop() {
        if (!available()) return;
        try {
            Object behavior = primaryBaritone().getClass().getMethod("getPathingBehavior")
                .invoke(primaryBaritone());
            behavior.getClass().getMethod("cancelEverything").invoke(behavior);
        } catch (Throwable t) {
            unavailable = true;
        }
    }

    // ------------------------------------------------------------------ Reflection-Helfer

    private static Object primaryBaritone() throws Exception {
        Object provider = Class.forName("baritone.api.BaritoneAPI").getMethod("getProvider").invoke(null);
        return provider.getClass().getMethod("getPrimaryBaritone").invoke(provider);
    }

    private static Object customGoalProcess() throws Exception {
        Object baritone = primaryBaritone();
        return baritone.getClass().getMethod("getCustomGoalProcess").invoke(baritone);
    }
}

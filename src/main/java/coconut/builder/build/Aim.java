package coconut.builder.build;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;

/**
 * Weicher Blick-Controller: statt Yaw/Pitch jeden Tick hart auf den Zielwert zu
 * setzen, dreht der Spieler pro Tick nur um einen begrenzten Betrag Richtung Ziel.
 * Liegt er nah genug, rastet er genau ein.
 *
 * <p>Wichtig fuer Server mit Anti-Cheat: Die Blickrichtung erreicht den Server erst
 * mit dem Bewegungspaket des NAECHSTEN Ticks. Geklickt wird deshalb erst, wenn der
 * Server den Blick schon kennt ({@link #settled()}) - sonst prueft er den Klick gegen
 * die alte Blickrichtung und lehnt ihn ab.
 *
 * <p>Ablauf je Tick: Bewegungspaket (mit dem Blick vom Ende des letzten Ticks), dann
 * {@code Builder.tick} (klickt, setzt neue Ziele), zuletzt {@link #tick} (dreht). Zur
 * Zeit des Builders ist der Blick also genau der eben gesendete.
 */
public final class Aim {
    private Aim() {}

    private static final float MAX_YAW_STEP = 20f;   // Grad/Tick
    private static final float MAX_PITCH_STEP = 15f;
    private static final float SNAP = 6f;            // ab hier genau einrasten

    private static boolean active;
    private static float targetYaw;
    private static float targetPitch;

    public static void set(float yaw, float pitch) {
        targetYaw = yaw;
        targetPitch = pitch;
        active = true;
    }

    public static void clear() {
        active = false;
    }

    /** Winkelabstand Yaw zum Ziel (Grad), oder 999 wenn kein Ziel/Spieler. */
    public static float yawError() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (!active || p == null) return 999f;
        return Math.abs(MathHelper.wrapDegrees(targetYaw - p.getYaw()));
    }

    /** Grob ausgerichtet (fuers Laufen). */
    public static boolean aligned(float tolerance) {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (!active || p == null) return false;
        return yawError() <= tolerance && Math.abs(targetPitch - p.getPitch()) <= tolerance;
    }

    /**
     * Blick steht genau auf dem Ziel, und der Server kennt diese Richtung schon - jetzt darf geklickt werden. Gilt, weil
     * {@link #tick} erst nach dem Builder dreht: der Blick jetzt ist der, der in diesem Tick gesendet wurde. (Frueher drehte
     * tick vor dem Builder und eingerastet hiess "einen Tick lang unveraendert" - ein Tick mehr je Klick.)
     */
    public static boolean settled() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        return active && p != null && Math.abs(MathHelper.wrapDegrees(targetYaw - p.getYaw())) < 1e-3f
            && Math.abs(targetPitch - p.getPitch()) < 1e-3f;
    }

    /** Jeden Client-Tick aufrufen: dreht den Spieler ein Stueck Richtung Ziel. */
    public static void tick() {
        if (!active) return;
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (p == null) return;

        float dy = MathHelper.wrapDegrees(targetYaw - p.getYaw());
        float dp = targetPitch - p.getPitch();
        if (Math.abs(dy) <= SNAP && Math.abs(dp) <= SNAP) {
            if (Math.abs(dy) >= 1e-3f || Math.abs(dp) >= 1e-3f) {
                p.setYaw(p.getYaw() + dy);
                p.setPitch(MathHelper.clamp(targetPitch, -90f, 90f));
            }
            return;
        }
        p.setYaw(p.getYaw() + clamp(dy, MAX_YAW_STEP));
        p.setPitch(MathHelper.clamp(p.getPitch() + clamp(dp, MAX_PITCH_STEP), -90f, 90f));
    }

    private static float clamp(float value, float max) {
        return Math.max(-max, Math.min(max, value));
    }
}

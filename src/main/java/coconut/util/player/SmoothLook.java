package coconut.util.player;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Weiche Kopfbewegung fuer Makros: statt den Blick hart zu setzen, dreht er Stueck fuer Stueck zum
 * Ziel - wie bei der Maus, so bleiben Kamera und Bewegung glatt. Grosse Winkel
 * schnell, zum Ende hin sanft. {@link #update} so oft wie moeglich aufrufen (jedes Bild und jeden
 * Tick) - es rechnet mit der verstrichenen Zeit, laeuft also auch ohne Bilder (minimiert) weiter.
 */
public final class SmoothLook {
    /** Zeitkonstante des Annaeherns (s) und Hoechstgeschwindigkeit (Grad/s). */
    private static final double TAU = 0.08;
    private static final double MAX_SPEED = 480;

    private double tau;
    private double maxSpeed;
    private Float yaw;
    private Float pitch;
    private long last;

    public SmoothLook() {
        this(TAU, MAX_SPEED);
    }

    /** Eigenes Tempo: Zeitkonstante (s) und Hoechstgeschwindigkeit (Grad/s). */
    public SmoothLook(double tau, double maxSpeed) {
        this.tau = tau;
        this.maxSpeed = maxSpeed;
    }

    /** Tempo aendern: Zeitkonstante (s) und Hoechstgeschwindigkeit (Grad/s). */
    public void tempo(double tau, double maxSpeed) {
        this.tau = tau;
        this.maxSpeed = maxSpeed;
    }

    public void yaw(float target) {
        yaw = target;
    }

    public void pitch(float target) {
        pitch = MathHelper.clamp(target, -90, 90);
    }

    public void look(float yaw, float pitch) {
        yaw(yaw);
        pitch(pitch);
    }

    /** Auf einen Punkt schauen (genau, z. B. fuer einen Wurf). */
    public void lookAt(ClientPlayerEntity p, Vec3d point) {
        Vec3d d = point.subtract(p.getEyePos());
        look((float) Math.toDegrees(Math.atan2(-d.x, d.z)), (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z))));
    }

    public Float targetYaw() {
        return yaw;
    }

    public Float targetPitch() {
        return pitch;
    }

    /** Ziel vergessen - der Kopf bleibt, wo er ist. */
    public void reset() {
        yaw = null;
        pitch = null;
        last = 0;
    }

    /** Bleib, wo du gerade hinschaust. */
    public void hold(ClientPlayerEntity p) {
        yaw = p.getYaw();
        pitch = p.getPitch();
    }

    /** Blick sofort setzen - nur fuer Notfaelle (z. B. Kies faellt). */
    public void snap(ClientPlayerEntity p, Vec3d point) {
        lookAt(p, point);
        p.setYaw(yaw);
        p.setPitch(pitch);
        p.lastYaw = yaw;
        p.lastPitch = pitch;
    }

    /** Ein Stueck weiter zum Ziel drehen. */
    public void update(ClientPlayerEntity p) {
        long now = System.nanoTime();
        double dt = last == 0 ? 0.05 : Math.min(0.1, (now - last) / 1e9);
        last = now;
        if (p == null || dt <= 0) return;
        double dy = yaw == null ? 0 : MathHelper.wrapDegrees(yaw - p.getYaw());
        double dp = pitch == null ? 0 : pitch - p.getPitch();
        if (dy == 0 && dp == 0) return;
        double k = 1 - Math.exp(-dt / tau), max = maxSpeed * dt;
        double sy = Math.abs(dy) < 0.05 ? dy : MathHelper.clamp(dy * k, -max, max);
        double sp = Math.abs(dp) < 0.05 ? dp : MathHelper.clamp(dp * k, -max, max);
        // Den Spieler direkt drehen (wie die Maus, auch das Vorbild fuer die Bild-Zwischenstufe) - nicht ueber
        // changeLookDirection: das leiten Freecam und Freelook auf ihre Kamera um
        p.setYaw(p.getYaw() + (float) sy);
        p.setPitch(MathHelper.clamp(p.getPitch() + (float) sp, -90, 90));
        p.lastYaw += (float) sy;
        p.lastPitch = MathHelper.clamp(p.lastPitch + (float) sp, -90, 90);
    }

    /** Ist der Blick bis auf {@code tolerance} Grad am Ziel? Ohne Ziel gilt er als angekommen. */
    public boolean aligned(ClientPlayerEntity p, float tolerance) {
        return (yaw == null || Math.abs(MathHelper.wrapDegrees(yaw - p.getYaw())) <= tolerance)
            && (pitch == null || Math.abs(pitch - p.getPitch()) <= tolerance);
    }
}

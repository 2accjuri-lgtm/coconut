package coconut.modules.render;

import coconut.event.EventHandler;
import coconut.event.events.world.ChunkOcclusionEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import net.minecraft.client.CameraType;
import net.minecraft.util.Mth;

/**
 * Dreht die Kamera, ohne den Spieler mitzudrehen - man laeuft weiter geradeaus und
 * schaut sich dabei um.
 *
 * <p>Die Maus landet im {@code EntityMixin} hier statt beim Spieler, die gedrehte
 * Kamera setzt der {@code CameraMixin}. Am besten mit "Nur halten" auf eine Taste legen.
 */
public class Freelook extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> throughWalls = sgGeneral.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Kamera rutscht nicht an Waenden heran - Blick geht durch.")
        .defaultValue(false)
        .build());

    private final Setting<Double> sensitivity = sgGeneral.add(new DoubleSetting.Builder()
        .name("sensitivity")
        .description("Mausempfindlichkeit der freien Kamera.")
        .defaultValue(1.0)
        .min(0.1)
        .sliderRange(0.1, 3.0)
        .build());

    private float yaw;
    private float pitch;
    private CameraType previous;

    public Freelook() {
        super(Categories.Render, "freelook", "Kamera frei drehen, Spieler bleibt stehen wie er steht.");
    }

    @Override
    public void onActivate() {
        if (mc.player == null) return;

        yaw = mc.player.getYRot();
        pitch = mc.player.getXRot();
        previous = mc.options.getCameraType();
        mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        // Wie Freecam: Chunks neu bauen, damit die Hoehlen-Ausblendung keine Bloecke verschluckt
        mc.levelExtractor.allChanged();
    }

    @Override
    public void onDeactivate() {
        if (previous != null) mc.options.setCameraType(previous);
        previous = null;
        if (mc.levelExtractor != null) mc.execute(mc.levelExtractor::allChanged);
    }

    /** Wie Freecam: keine Hoehlen-Ausblendung - die Kamera steht woanders als der Spieler (auch in Waenden). */
    @EventHandler
    private void onChunkOcclusion(ChunkOcclusionEvent event) {
        event.cancel();
    }

    /** Kommt aus dem {@code EntityMixin}, solange das Modul laeuft. */
    public void changeLookDirection(double deltaX, double deltaY) {
        double factor = sensitivity.get();
        yaw += (float) (deltaX * factor);
        pitch = Mth.clamp(pitch + (float) (deltaY * factor), -90.0F, 90.0F);
    }

    public boolean throughWalls() {
        return isActive() && throughWalls.get();
    }

    public float getYaw() {
        return yaw;
    }

    public float getPitch() {
        return pitch;
    }
}

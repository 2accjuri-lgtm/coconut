package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.fun.FunVisuals;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fun Visuals: Nebel in der Farbe des Themes und nah an der Kamera - die Welt verschwimmt nach ein
 * paar Dutzend Bloecken im Theme-Nebel.
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
    /** 26.x: die Farbe wird in den uebergebenen Vektor geschrieben. */
    @Inject(method = "computeFogColor", at = @At("RETURN"))
    private void coconut$skyFog(Camera camera, float tickDelta, ClientLevel world, int viewDistance, float skyDarkness, Vector4f out,
                                CallbackInfo ci) {
        FunVisuals visuals = Modules.get(FunVisuals.class);
        if (visuals == null || !visuals.isActive()) return;
        float[] fog = visuals.fogColor(camera);
        if (fog != null) out.set(fog[0], fog[1], fog[2], out.w);
    }

    /** Umwelt- und Sichtweiten-Nebel nah heranziehen (26.x: alles steht in FogData). */
    @Inject(method = "setupFog", at = @At("RETURN"))
    private void coconut$fogDistance(Camera camera, int viewDistance, DeltaTracker tickCounter, float skyDarkness, ClientLevel world,
                                     CallbackInfoReturnable<FogData> cir) {
        FunVisuals visuals = Modules.get(FunVisuals.class);
        if (visuals == null || !visuals.isActive()) return;
        float end = visuals.fogEnd();
        if (end <= 0) return;
        float start = end * 0.05f;
        FogData fog = cir.getReturnValue();
        fog.environmentalStart = Math.min(fog.environmentalStart, start);
        fog.environmentalEnd = Math.min(fog.environmentalEnd, end);
        fog.renderDistanceStart = Math.min(fog.renderDistanceStart, start);
        fog.renderDistanceEnd = Math.min(fog.renderDistanceEnd, end);
    }
}

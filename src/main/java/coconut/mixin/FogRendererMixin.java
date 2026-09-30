package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.fun.FunVisuals;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.fog.FogRenderer;
import net.minecraft.client.world.ClientWorld;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Fun Visuals: Nebel und Hintergrund in der Horizontfarbe des eigenen Himmels - sonst endet die Welt in Vanilla-Blau. */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
    @Inject(method = "getFogColor", at = @At("RETURN"))
    private void coconut$skyFog(Camera camera, float tickDelta, ClientWorld world, int viewDistance, float skyDarkness,
                                CallbackInfoReturnable<Vector4f> cir) {
        FunVisuals visuals = Modules.get(FunVisuals.class);
        if (visuals == null || !visuals.isActive()) return;
        float[] fog = visuals.fogColor(camera);
        if (fog != null) cir.getReturnValue().set(fog[0], fog[1], fog[2], cir.getReturnValue().w);
    }
}

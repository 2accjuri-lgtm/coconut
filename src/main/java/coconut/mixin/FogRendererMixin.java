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
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/**
 * Fun Visuals: Nebel in der Farbe des Themes und nah an der Kamera - die Welt verschwimmt nach ein
 * paar Dutzend Bloecken im Theme-Nebel.
 */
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

    /** Argumente 3..8: Umwelt-Start/-Ende, Sichtweite-Start/-Ende, Himmel-Ende, Wolken-Ende. */
    @ModifyArgs(
        method = "applyFog(Lnet/minecraft/client/render/Camera;ILnet/minecraft/client/render/RenderTickCounter;FLnet/minecraft/client/world/ClientWorld;)Lorg/joml/Vector4f;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/fog/FogRenderer;applyFog(Ljava/nio/ByteBuffer;ILorg/joml/Vector4f;FFFFFF)V")
    )
    private void coconut$fogDistance(Args args) {
        FunVisuals visuals = Modules.get(FunVisuals.class);
        if (visuals == null || !visuals.isActive()) return;
        float end = visuals.fogEnd();
        if (end <= 0) return;
        float start = end * 0.05f;
        args.set(3, Math.min(args.<Float>get(3), start));
        args.set(4, Math.min(args.<Float>get(4), end));
        args.set(5, Math.min(args.<Float>get(5), start));
        args.set(6, Math.min(args.<Float>get(6), end));
    }
}

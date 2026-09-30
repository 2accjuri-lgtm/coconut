package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.fun.FunVisuals;
import net.minecraft.client.option.CloudRenderMode;
import net.minecraft.client.render.FrameGraphBuilder;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fun Visuals: mit dem eigenen Himmel keine Vanilla-Wolken - die lagen sonst als weisse Kloetze davor. */
@Mixin(WorldRenderer.class)
public abstract class WorldRendererCloudsMixin {
    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void coconut$hideClouds(FrameGraphBuilder builder, CloudRenderMode mode, Vec3d cameraPos, long ticks, float tickDelta,
                                    int color, float cloudHeight, CallbackInfo ci) {
        FunVisuals visuals = Modules.get(FunVisuals.class);
        if (visuals != null && visuals.isActive() && visuals.hidesClouds()) ci.cancel();
    }
}

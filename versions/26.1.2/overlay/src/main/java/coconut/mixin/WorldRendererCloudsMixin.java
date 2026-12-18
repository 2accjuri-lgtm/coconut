package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.fun.FunVisuals;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fun Visuals: mit dem eigenen Himmel keine Vanilla-Wolken - die lagen sonst als weisse Kloetze davor. */
@Mixin(LevelRenderer.class)
public abstract class WorldRendererCloudsMixin {
    @Inject(method = "addCloudsPass", at = @At("HEAD"), cancellable = true)
    private void coconut$hideClouds(FrameGraphBuilder builder, CloudStatus mode, Vec3 cameraPos, long ticks, float tickDelta,
                                    int color, float cloudHeight, int cloudRange, CallbackInfo ci) {
        FunVisuals visuals = Modules.get(FunVisuals.class);
        if (visuals != null && visuals.isActive() && visuals.hidesClouds()) ci.cancel();
    }
}

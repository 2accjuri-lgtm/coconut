package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.fun.FunVisuals;
import net.minecraft.client.render.Frustum;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Fun Visuals: kantige Minecraft-Modelle ausblenden, wenn an ihrer Stelle eine weiche Leuchtfigur steht. */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererHideMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void coconut$hide(Entity entity, Frustum frustum, double x, double y, double z, CallbackInfoReturnable<Boolean> cir) {
        FunVisuals visuals = Modules.get(FunVisuals.class);
        if (visuals != null && visuals.isActive() && visuals.hidesModel(entity)) cir.setReturnValue(false);
    }
}

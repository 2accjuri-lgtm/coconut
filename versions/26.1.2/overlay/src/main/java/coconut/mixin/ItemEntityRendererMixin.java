package coconut.mixin;

import coconut.iface.IItemEntityRenderState;
import coconut.modules.render.ItemSize;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skaliert Items auf dem Boden fuer {@link ItemSize}.
 *
 * <p>Die Groesse wird beim Update des Render-States aus dem ItemStack bestimmt,
 * weil der State beim Zeichnen das Item nicht mehr kennt. Skaliert wird direkt
 * nach Vanillas eigenem {@code matrices.push()}: so nimmt Vanillas {@code pop()}
 * die Skalierung wieder mit, der fruehe Return bei leeren Items bleibt unberuehrt,
 * und das Namensschild danach wird nicht mitskaliert. Weil Vanillas Anheben und
 * Wippen erst danach kommt, sitzt auch ein vergroessertes Item auf dem Boden.
 */
@Mixin(ItemEntityRenderer.class)
public abstract class ItemEntityRendererMixin {
    @Inject(
        method = "extractRenderState(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;F)V",
        at = @At("TAIL")
    )
    private void coconut$storeItemScale(ItemEntity entity, ItemEntityRenderState state, float tickDelta, CallbackInfo ci) {
        ((IItemEntityRenderState) state).coconut$setItemScale(ItemSize.scaleOf(entity.getItem()));
    }

    @Inject(
        method = "submit(Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
        at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V", shift = At.Shift.AFTER),
        require = 0
    )
    private void coconut$applyItemScale(ItemEntityRenderState state, PoseStack matrices,
                                        SubmitNodeCollector queue, CameraRenderState camera, CallbackInfo ci) {
        float scale = ((IItemEntityRenderState) state).coconut$getItemScale();
        if (scale != 1.0F) matrices.scale(scale, scale, scale);
    }
}

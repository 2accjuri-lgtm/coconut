package coconut.mixin;

import coconut.iface.IItemEntityRenderState;
import coconut.modules.render.ItemSize;
import net.minecraft.client.render.command.OrderedRenderCommandQueue;
import net.minecraft.client.render.entity.ItemEntityRenderer;
import net.minecraft.client.render.entity.state.ItemEntityRenderState;
import net.minecraft.client.render.state.CameraRenderState;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.ItemEntity;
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
        method = "updateRenderState(Lnet/minecraft/entity/ItemEntity;Lnet/minecraft/client/render/entity/state/ItemEntityRenderState;F)V",
        at = @At("TAIL")
    )
    private void coconut$storeItemScale(ItemEntity entity, ItemEntityRenderState state, float tickDelta, CallbackInfo ci) {
        ((IItemEntityRenderState) state).coconut$setItemScale(ItemSize.scaleOf(entity.getStack()));
    }

    @Inject(
        method = "render(Lnet/minecraft/client/render/entity/state/ItemEntityRenderState;Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;Lnet/minecraft/client/render/state/CameraRenderState;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/math/MatrixStack;push()V", shift = At.Shift.AFTER),
        require = 0
    )
    private void coconut$applyItemScale(ItemEntityRenderState state, MatrixStack matrices,
                                        OrderedRenderCommandQueue queue, CameraRenderState camera, CallbackInfo ci) {
        float scale = ((IItemEntityRenderState) state).coconut$getItemScale();
        if (scale != 1.0F) matrices.scale(scale, scale, scale);
    }
}

package coconut.mixin;

import coconut.render.MeshUniforms;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Leert am Ende jedes Frames den Uniform-Puffer der eigenen Zeichnungen ({@link MeshUniforms}).
 *
 * <p>Fehlte bisher: {@code MeshUniforms.flipFrame()} gab es, aber niemand rief es auf. Der
 * Puffer wuchs dadurch jedes Frame weiter (im Log "Resizing Coconut Mesh UBO" bis 262144
 * pro Frame), und die Overlays - ESP, Nametags, Boxen, HUD-Meshes - verrutschten und flackerten.
 * Vanilla leert seine eigenen Puffer an genau dieser Stelle.
 */
@Mixin(Minecraft.class)
public abstract class RenderSystemMixin {
    // 26.2 hat kein RenderSystem.flipFrame mehr - Vanilla leert seine Puffer in renderFrame
    @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/DynamicUniforms;reset()V", shift = At.Shift.AFTER))
    private void coconut$flipFrame(CallbackInfo info) {
        MeshUniforms.flipFrame();
    }
}

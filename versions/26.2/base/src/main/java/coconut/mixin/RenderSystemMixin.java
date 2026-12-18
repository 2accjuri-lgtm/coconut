package coconut.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import coconut.render.MeshUniforms;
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
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
    @Inject(method = "flipFrame", at = @At("TAIL"))
    private static void coconut$flipFrame(CallbackInfo info) {
        MeshUniforms.flipFrame();
    }
}

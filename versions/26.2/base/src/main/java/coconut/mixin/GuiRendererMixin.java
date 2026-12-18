package coconut.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import coconut.Coconut;
import coconut.event.events.render.Render2DEvent;
import coconut.util.Utils;
import coconut.util.render.CoconutGuiRenderer;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.util.profiling.Profiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Feuert {@link Render2DEvent}. Ohne offenen Screen liegt das Overlay ueber dem HUD, mit offenem
 * Screen darunter - wie frueher am Ende des HUD-Zeichnens.
 */
@Mixin(GuiRenderer.class)
public abstract class GuiRendererMixin {
    @Unique
    private GuiRenderState coconut$renderState;
    @Unique
    private CoconutGuiRenderer coconut$renderer;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void coconut$init(GuiRenderState renderState, MultiBufferSource.BufferSource bufferSource, SubmitNodeCollector submitNodeCollector,
                              FeatureRenderDispatcher featureRenderDispatcher, List<PictureInPictureRenderer<?>> pictureInPictureRenderers, CallbackInfo ci) {
        if ((Object) this instanceof CoconutGuiRenderer) return;
        coconut$renderState = new GuiRenderState();
        coconut$renderer = new CoconutGuiRenderer(coconut$renderState, bufferSource, submitNodeCollector, featureRenderDispatcher, pictureInPictureRenderers);
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void coconut$preGui(CallbackInfo ci) {
        if ((Object) this instanceof CoconutGuiRenderer) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null) coconut$render2D(mc);
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void coconut$postGui(CallbackInfo ci) {
        if ((Object) this instanceof CoconutGuiRenderer) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() == null) {
            RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(mc.gameRenderer.mainRenderTarget().getDepthTexture(), 1.0);
            coconut$render2D(mc);
        }
        coconut$renderer.endFrame();
    }

    @Unique
    private void coconut$render2D(Minecraft mc) {
        if (!Utils.canUpdate()) return;

        Profiler.get().push("coconut_render_2d");
        Utils.unscaledProjection();

        int mouseX = (int) mc.mouseHandler.getScaledXPos(mc.getWindow());
        int mouseY = (int) mc.mouseHandler.getScaledYPos(mc.getWindow());
        GuiGraphicsExtractor graphics = new GuiGraphicsExtractor(mc, coconut$renderState, mouseX, mouseY);
        float tickDelta = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);

        Coconut.EVENTS.post(Render2DEvent.get(graphics, graphics.guiWidth(), graphics.guiHeight(), tickDelta));
        coconut$renderer.render(((GameRendererAccessor) mc.gameRenderer).coconut$fogRenderer().getBuffer(FogRenderer.FogMode.NONE));

        Utils.scaledProjection();
        Profiler.get().pop();
    }
}

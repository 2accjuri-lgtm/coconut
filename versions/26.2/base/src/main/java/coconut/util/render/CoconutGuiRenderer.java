package coconut.util.render;

import java.util.List;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.gui.GuiRenderState;

/**
 * Zweiter GuiRenderer nur fuer {@link coconut.event.events.render.Render2DEvent}. Seit 26.1 wird
 * die GUI erst gesammelt und dann am Stueck gezeichnet - eigene 2D-Overlays laufen darum ueber
 * einen eigenen Renderzustand, statt sich in den des Spiels zu mischen.
 */
public class CoconutGuiRenderer extends GuiRenderer {
    public CoconutGuiRenderer(GuiRenderState renderState, MultiBufferSource.BufferSource bufferSource, SubmitNodeCollector submitNodeCollector,
                              FeatureRenderDispatcher featureRenderDispatcher, List<PictureInPictureRenderer<?>> pictureInPictureRenderers) {
        super(renderState, bufferSource, submitNodeCollector, featureRenderDispatcher, pictureInPictureRenderers);
    }
}

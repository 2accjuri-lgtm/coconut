package coconut.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline.Builder;
import com.mojang.blaze3d.pipeline.RenderPipeline.Snippet;
import coconut.iface.IRenderPipeline;

public class ExtendedRenderPipelineBuilder extends Builder {
    private boolean lineSmooth;

    public ExtendedRenderPipelineBuilder(Snippet... snippets) {
        for (Snippet snippet : snippets) {
            this.withSnippet(snippet);
        }
    }

    public ExtendedRenderPipelineBuilder withLineSmooth() {
        this.lineSmooth = true;
        return this;
    }

    @Override
    public RenderPipeline build() {
        RenderPipeline pipeline = super.build();
        ((IRenderPipeline)pipeline).coconut$setLineSmooth(this.lineSmooth);
        return pipeline;
    }
}

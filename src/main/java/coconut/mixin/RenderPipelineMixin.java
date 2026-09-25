package coconut.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import coconut.iface.IRenderPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(RenderPipeline.class)
public abstract class RenderPipelineMixin implements IRenderPipeline {
    @Unique
    private boolean lineSmooth;

    @Override
    public void coconut$setLineSmooth(boolean lineSmooth) {
        this.lineSmooth = lineSmooth;
    }

    @Override
    public boolean coconut$getLineSmooth() {
        return this.lineSmooth;
    }
}

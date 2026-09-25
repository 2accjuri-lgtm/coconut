package coconut.mixin;

import coconut.iface.IItemEntityRenderState;
import net.minecraft.client.render.entity.state.ItemEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ItemEntityRenderState.class)
public abstract class ItemEntityRenderStateMixin implements IItemEntityRenderState {
    @Unique
    private float coconut$itemScale = 1.0F;

    @Override
    public float coconut$getItemScale() {
        return coconut$itemScale;
    }

    @Override
    public void coconut$setItemScale(float scale) {
        coconut$itemScale = scale;
    }
}

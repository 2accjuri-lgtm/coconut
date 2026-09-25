package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.combat.LeverProtect;
import coconut.util.world.LeverWater;
import net.minecraft.block.BlockState;
import net.minecraft.block.LeverBlock;
import net.minecraft.block.ShapeContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.BlockView;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Leere Umrissform fuer Hebel, solange
 * {@link LeverProtect} laeuft - dann trifft kein Strahl mehr darauf.
 */
@Mixin(LeverBlock.class)
public abstract class LeverBlockMixin {
    @Inject(method = "getOutlineShape", at = @At("HEAD"), cancellable = true)
    private void onGetOutlineShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context, CallbackInfoReturnable<VoxelShape> cir) {
        // Nur der eigene Client sieht durch - der Server (auch der im Einzelspieler) rechnet echt
        if (world instanceof World w && !w.isClient()) return;

        // Einzelne Rechnungen duerfen die Form erzwingen (siehe LeverWater)
        Boolean forced = LeverWater.SHAPE_OVERRIDE.get();
        if (forced != null) {
            if (forced) cir.setReturnValue(VoxelShapes.empty());
            return;
        }

        if (!Modules.isReady()) return;

        LeverProtect module = Modules.get(LeverProtect.class);
        if (module == null || !module.isActive()) return;

        cir.setReturnValue(VoxelShapes.empty());
    }
}

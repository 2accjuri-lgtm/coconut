package coconut.mixin;

import coconut.event.events.world.BlockUpdateEvent;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Markiert Block-Updates, mit denen der Server eine Vorhersage des Clients berichtigt. Hier
 * landet ein abgelehnter Klick: der vorhergesagte Block verschwindet wieder - das darf kein
 * Modul fuer einen Abbau halten.
 */
@Mixin(ClientWorld.class)
public abstract class ClientWorldMixin {
    @Inject(method = "processPendingUpdate", at = @At("HEAD"))
    private void onPendingUpdateHead(BlockPos pos, BlockState state, Vec3d playerPos, CallbackInfo ci) {
        BlockUpdateEvent.correcting = true;
    }

    @Inject(method = "processPendingUpdate", at = @At("RETURN"))
    private void onPendingUpdateReturn(BlockPos pos, BlockState state, Vec3d playerPos, CallbackInfo ci) {
        BlockUpdateEvent.correcting = false;
    }
}

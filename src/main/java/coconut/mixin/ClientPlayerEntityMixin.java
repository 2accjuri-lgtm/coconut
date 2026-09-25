package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.entity.SendMovementPacketsEvent;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Feuert {@link SendMovementPacketsEvent} - zu Fuss und auf einem Reittier. */
@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {
    @Inject(method = "sendMovementPackets", at = @At("HEAD"))
    private void onSendMovementPacketsHead(CallbackInfo info) {
        Coconut.EVENTS.post(SendMovementPacketsEvent.Pre.get());
    }

    @Inject(method = "sendMovementPackets", at = @At("TAIL"))
    private void onSendMovementPacketsTail(CallbackInfo info) {
        Coconut.EVENTS.post(SendMovementPacketsEvent.Post.get());
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/network/ClientPlayNetworkHandler;sendPacket(Lnet/minecraft/network/packet/Packet;)V",
            ordinal = 1
        )
    )
    private void onTickHasVehicleBeforeSendPackets(CallbackInfo info) {
        Coconut.EVENTS.post(SendMovementPacketsEvent.Pre.get());
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/network/ClientPlayNetworkHandler;sendPacket(Lnet/minecraft/network/packet/Packet;)V",
            ordinal = 1,
            shift = Shift.AFTER
        )
    )
    private void onTickHasVehicleAfterSendPackets(CallbackInfo info) {
        Coconut.EVENTS.post(SendMovementPacketsEvent.Post.get());
    }
}

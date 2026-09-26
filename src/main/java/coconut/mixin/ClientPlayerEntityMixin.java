package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.entity.SendMovementPacketsEvent;
import coconut.modules.combat.AntiTrap;
import java.util.function.Predicate;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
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

    /**
     * Anti Trap: Ruestungsstaender sind fuer das Fadenkreuz Luft. Steht man in einem, beginnt
     * der Strahl in seiner Hitbox und traefe ihn sofort - Rechtsklick ginge dann an ihn statt
     * ans Essen. So zielt man durch ihn hindurch; sichtbar bleibt er.
     */
    @ModifyArg(
        method = "getCrosshairTarget(Lnet/minecraft/entity/Entity;DDF)Lnet/minecraft/util/hit/HitResult;",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/entity/projectile/ProjectileUtil;raycast(Lnet/minecraft/entity/Entity;Lnet/minecraft/util/math/Vec3d;Lnet/minecraft/util/math/Vec3d;Lnet/minecraft/util/math/Box;Ljava/util/function/Predicate;D)Lnet/minecraft/util/hit/EntityHitResult;"
        ),
        index = 4
    )
    private static Predicate<Entity> coconut$passThroughArmorStands(Predicate<Entity> original) {
        return AntiTrap.passThroughArmorStands() ? original.and(entity -> !(entity instanceof ArmorStandEntity)) : original;
    }
}

package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.entity.SendMovementPacketsEvent;
import coconut.modules.combat.AntiTrap;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Feuert {@link SendMovementPacketsEvent} - zu Fuss und auf einem Reittier. */
@Mixin(LocalPlayer.class)
public abstract class ClientPlayerEntityMixin {
    @Inject(method = "sendPosition", at = @At("HEAD"))
    private void onSendMovementPacketsHead(CallbackInfo info) {
        Coconut.EVENTS.post(SendMovementPacketsEvent.Pre.get());
    }

    @Inject(method = "sendPosition", at = @At("TAIL"))
    private void onSendMovementPacketsTail(CallbackInfo info) {
        Coconut.EVENTS.post(SendMovementPacketsEvent.Post.get());
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;sendPacket(Lnet/minecraft/network/protocol/Packet;)V",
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
            target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;sendPacket(Lnet/minecraft/network/protocol/Packet;)V",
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
        method = "pick(Lnet/minecraft/world/entity/Entity;DDF)Lnet/minecraft/world/phys/HitResult;",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/ProjectileUtil;getEntityHitResult(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;D)Lnet/minecraft/world/phys/EntityHitResult;"
        ),
        index = 4
    )
    private static Predicate<Entity> coconut$passThroughArmorStands(Predicate<Entity> original) {
        return AntiTrap.passThroughArmorStands() ? original.and(entity -> !(entity instanceof ArmorStand)) : original;
    }
}

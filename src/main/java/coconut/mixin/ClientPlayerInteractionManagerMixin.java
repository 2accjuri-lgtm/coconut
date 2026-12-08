package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.entity.InteractBlockEvent;
import coconut.event.events.entity.InteractEntityEvent;
import coconut.event.events.entity.StartBreakingBlockEvent;
import coconut.iface.IClientPlayerInteractionManager;
import coconut.modules.macros.AncientSearchRecording;
import coconut.modules.player.DurabilityGuard;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Meldet Klicks auf Bloecke und Entities und den ersten Schlag auf einen Block als Events -
 * alle abbrechbar - und gibt
 * {@code syncSelectedSlot} nach aussen, fuer den Slotwechsel ohne Verzug.
 */
@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin implements IClientPlayerInteractionManager {
    @Shadow
    protected abstract void syncSelectedSlot();

    @Shadow
    private BlockPos currentBreakingPos;

    @Shadow
    public abstract void cancelBlockBreaking();

    @Shadow
    private boolean isCurrentlyBreaking(BlockPos pos) {
        throw new AssertionError();
    }

    @Inject(method = "interactBlock", at = @At("HEAD"), cancellable = true)
    private void onInteractBlock(ClientPlayerEntity player, Hand hand, BlockHitResult hitResult, CallbackInfoReturnable<ActionResult> cir) {
        if (DurabilityGuard.blocks(player.getStackInHand(hand))) {
            cir.setReturnValue(ActionResult.PASS);
            return;
        }

        Hand used = player.getMainHandStack().isEmpty() ? Hand.OFF_HAND : hand;
        if (Coconut.EVENTS.post(InteractBlockEvent.get(used, hitResult)).isCancelled()) cir.setReturnValue(ActionResult.FAIL);
    }

    /** Auto Trident: der Riptide-Schuss ist raus, jetzt das Wasser wieder aufnehmen. */
    @Inject(method = "stopUsingItem", at = @At("TAIL"))
    private void onStopUsingItem(PlayerEntity player, CallbackInfo ci) {
        coconut.modules.player.AutoTrident.afterRelease();
    }

    @Inject(method = "attackBlock", at = @At("HEAD"), cancellable = true)
    private void onAttackBlock(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        boolean cancelled = Coconut.EVENTS.post(StartBreakingBlockEvent.get(pos, direction)).isCancelled();
        // Auto Tool may have selected another stack while handling the event.
        if (coconut$blocksMainHand()) {
            cancelBlockBreaking();
            cir.setReturnValue(false);
        } else if (cancelled) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "breakBlock", at = @At("HEAD"))
    private void coconut$prepareSearchRecording(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        AncientSearchRecording.beforeLocalBreak(pos);
    }

    @Inject(method = "updateBlockBreakingProgress", at = @At("HEAD"), cancellable = true)
    private void coconut$guardBreakingProgress(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        // When vanilla starts a different block it calls attackBlock, which can run Auto Tool first.
        if (coconut$blocksMainHand() && (Coconut.mc.player.isCreative() || isCurrentlyBreaking(pos))) {
            cancelBlockBreaking();
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "attackEntity", at = @At("HEAD"), cancellable = true)
    private void coconut$guardAttack(PlayerEntity player, Entity entity, CallbackInfo ci) {
        if (DurabilityGuard.blocks(player.getMainHandStack())) ci.cancel();
    }

    @Inject(method = "attackWithPiercingWeapon", at = @At("HEAD"), cancellable = true)
    private void coconut$guardPiercingAttack(CallbackInfo ci) {
        if (coconut$blocksMainHand()) ci.cancel();
    }

    @Inject(method = "interactItem", at = @At("HEAD"), cancellable = true)
    private void coconut$guardItemUse(PlayerEntity player, Hand hand, CallbackInfoReturnable<ActionResult> cir) {
        if (DurabilityGuard.blocks(player.getStackInHand(hand))) cir.setReturnValue(ActionResult.PASS);
    }

    @Unique
    private boolean coconut$blocksMainHand() {
        return Coconut.mc.player != null && DurabilityGuard.blocks(Coconut.mc.player.getMainHandStack());
    }

    @Inject(method = "interactEntity", at = @At("HEAD"), cancellable = true)
    private void onInteractEntity(PlayerEntity player, Entity entity, Hand hand, CallbackInfoReturnable<ActionResult> cir) {
        if (DurabilityGuard.blocks(player.getStackInHand(hand))) {
            cir.setReturnValue(ActionResult.PASS);
            return;
        }
        if (Coconut.EVENTS.post(InteractEntityEvent.get(entity, hand)).isCancelled()) cir.setReturnValue(ActionResult.FAIL);
    }

    /** Armor Stands laufen ueber diesen Weg, nicht ueber interactEntity. */
    @Inject(method = "interactEntityAtLocation", at = @At("HEAD"), cancellable = true)
    private void onInteractEntityAtLocation(
        PlayerEntity player, Entity entity, EntityHitResult hitResult, Hand hand, CallbackInfoReturnable<ActionResult> cir
    ) {
        if (DurabilityGuard.blocks(player.getStackInHand(hand))) {
            cir.setReturnValue(ActionResult.PASS);
            return;
        }
        if (Coconut.EVENTS.post(InteractEntityEvent.get(entity, hand)).isCancelled()) cir.setReturnValue(ActionResult.FAIL);
    }

    @Override
    public void coconut$syncSelected() {
        syncSelectedSlot();
    }

    @Override
    public BlockPos coconut$breakingPos() {
        return currentBreakingPos;
    }
}

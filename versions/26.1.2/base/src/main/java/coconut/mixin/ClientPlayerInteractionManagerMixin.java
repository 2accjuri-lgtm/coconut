package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.entity.InteractBlockEvent;
import coconut.event.events.entity.InteractEntityEvent;
import coconut.event.events.entity.StartBreakingBlockEvent;
import coconut.iface.IClientPlayerInteractionManager;
import coconut.modules.macros.AncientSearchRecording;
import coconut.modules.player.DurabilityGuard;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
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
@Mixin(MultiPlayerGameMode.class)
public abstract class ClientPlayerInteractionManagerMixin implements IClientPlayerInteractionManager {
    @Shadow
    protected abstract void ensureHasSentCarriedItem();

    @Shadow
    private BlockPos destroyBlockPos;

    @Shadow
    public abstract void stopDestroyBlock();

    @Shadow
    private boolean sameDestroyTarget(BlockPos pos) {
        throw new AssertionError();
    }

    @Inject(method = "useItemOn", at = @At("HEAD"), cancellable = true)
    private void onInteractBlock(LocalPlayer player, InteractionHand hand, BlockHitResult hitResult, CallbackInfoReturnable<InteractionResult> cir) {
        if (DurabilityGuard.blocks(player.getItemInHand(hand))) {
            cir.setReturnValue(InteractionResult.PASS);
            return;
        }

        InteractionHand used = player.getMainHandItem().isEmpty() ? InteractionHand.OFF_HAND : hand;
        if (Coconut.EVENTS.post(InteractBlockEvent.get(used, hitResult)).isCancelled()) cir.setReturnValue(InteractionResult.FAIL);
    }

    /** Auto Trident: der Riptide-Schuss ist raus, jetzt das Wasser wieder aufnehmen. */
    @Inject(method = "releaseUsingItem", at = @At("TAIL"))
    private void onStopUsingItem(Player player, CallbackInfo ci) {
        coconut.modules.player.AutoTrident.afterRelease();
    }

    @Inject(method = "startDestroyBlock", at = @At("HEAD"), cancellable = true)
    private void onAttackBlock(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        boolean cancelled = Coconut.EVENTS.post(StartBreakingBlockEvent.get(pos, direction)).isCancelled();
        // Auto Tool may have selected another stack while handling the event.
        if (coconut$blocksMainHand()) {
            stopDestroyBlock();
            cir.setReturnValue(false);
        } else if (cancelled) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "destroyBlock", at = @At("HEAD"))
    private void coconut$prepareSearchRecording(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        AncientSearchRecording.beforeLocalBreak(pos);
    }

    @Inject(method = "continueDestroyBlock", at = @At("HEAD"), cancellable = true)
    private void coconut$guardBreakingProgress(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        // When vanilla starts a different block it calls attackBlock, which can run Auto Tool first.
        if (coconut$blocksMainHand() && (Coconut.mc.player.isCreative() || sameDestroyTarget(pos))) {
            stopDestroyBlock();
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "attack", at = @At("HEAD"), cancellable = true)
    private void coconut$guardAttack(Player player, Entity entity, CallbackInfo ci) {
        if (DurabilityGuard.blocks(player.getMainHandItem())) ci.cancel();
    }

    @Inject(method = "piercingAttack", at = @At("HEAD"), cancellable = true)
    private void coconut$guardPiercingAttack(CallbackInfo ci) {
        if (coconut$blocksMainHand()) ci.cancel();
    }

    @Inject(method = "useItem", at = @At("HEAD"), cancellable = true)
    private void coconut$guardItemUse(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (DurabilityGuard.blocks(player.getItemInHand(hand))) cir.setReturnValue(InteractionResult.PASS);
    }

    @Unique
    private boolean coconut$blocksMainHand() {
        return Coconut.mc.player != null && DurabilityGuard.blocks(Coconut.mc.player.getMainHandItem());
    }

    @Inject(method = "interact", at = @At("HEAD"), cancellable = true)
    private void onInteractEntity(Player player, Entity entity, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (DurabilityGuard.blocks(player.getItemInHand(hand))) {
            cir.setReturnValue(InteractionResult.PASS);
            return;
        }
        if (Coconut.EVENTS.post(InteractEntityEvent.get(entity, hand)).isCancelled()) cir.setReturnValue(InteractionResult.FAIL);
    }

    /** Armor Stands laufen ueber diesen Weg, nicht ueber interactEntity. */
    @Inject(method = "interactAt", at = @At("HEAD"), cancellable = true)
    private void onInteractEntityAtLocation(
        Player player, Entity entity, EntityHitResult hitResult, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir
    ) {
        if (DurabilityGuard.blocks(player.getItemInHand(hand))) {
            cir.setReturnValue(InteractionResult.PASS);
            return;
        }
        if (Coconut.EVENTS.post(InteractEntityEvent.get(entity, hand)).isCancelled()) cir.setReturnValue(InteractionResult.FAIL);
    }

    @Override
    public void coconut$syncSelected() {
        ensureHasSentCarriedItem();
    }

    @Override
    public BlockPos coconut$breakingPos() {
        return destroyBlockPos;
    }
}

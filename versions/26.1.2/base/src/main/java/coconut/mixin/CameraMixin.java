package coconut.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import coconut.module.Modules;
import coconut.modules.render.Freecam;
import coconut.modules.render.Freelook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/** Setzt die Kamera im Freecam auf die frei bewegte Position statt auf den Spieler. */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow
    private boolean detached;

    @ModifyVariable(method = "getMaxZoom", at = @At("HEAD"), ordinal = 0, argsOnly = true)
    private float modifyClipToSpace(float distance) {
        return Modules.isActive(Freecam.class) ? 0.0F : distance;
    }

    /** Im Freelook darf die Kamera auf Wunsch in der Wand stehen bleiben. */
    @Inject(method = "getMaxZoom", at = @At("HEAD"), cancellable = true)
    private void onClipToSpace(float distance, CallbackInfoReturnable<Float> cir) {
        Freelook freelook = Modules.get(Freelook.class);
        if (freelook != null && freelook.throughWalls()) cir.setReturnValue(distance);
    }

    /** Freecam und Freelook zeigen den Spieler - beide brauchen die dritte Person. */
    @Inject(method = "setup", at = @At("TAIL"))
    private void onUpdateTail(Level area, Entity focusedEntity, boolean thirdPerson, boolean inverseView, float tickProgress, CallbackInfo ci) {
        Freelook freelook = Modules.get(Freelook.class);
        if (Modules.isActive(Freecam.class) || freelook != null && freelook.isActive()) this.detached = true;
    }

    @ModifyArgs(method = "setup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setPosition(DDD)V"))
    private void onUpdateSetPosArgs(Args args, @Local(argsOnly = true) float tickDelta) {
        Freecam freecam = Modules.get(Freecam.class);
        if (freecam == null || !freecam.isActive()) return;

        args.set(0, freecam.getX(tickDelta));
        args.set(1, freecam.getY(tickDelta));
        args.set(2, freecam.getZ(tickDelta));
    }

    @ModifyArgs(method = "setup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setRotation(FF)V"))
    private void onUpdateSetRotationArgs(Args args, @Local(argsOnly = true) float tickDelta) {
        Freecam freecam = Modules.get(Freecam.class);
        if (freecam != null && freecam.isActive()) {
            args.set(0, (float) freecam.getYaw(tickDelta));
            args.set(1, (float) freecam.getPitch(tickDelta));
            return;
        }

        Freelook freelook = Modules.get(Freelook.class);
        if (freelook != null && freelook.isActive()) {
            args.set(0, freelook.getYaw());
            args.set(1, freelook.getPitch());
        }
    }
}

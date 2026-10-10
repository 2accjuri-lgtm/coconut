package coconut.mixin;

import coconut.util.player.MacroMovement;
import net.minecraft.client.input.KeyboardInput;
import net.minecraft.client.option.GameOptions;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Siehe {@link MacroMovement} - hier schon beim Auswerten der Tasten, {@link MacroMovementMixin} noch einmal direkt davor. */
@Mixin(value = KeyboardInput.class, priority = 2000)
public abstract class KeyboardInputMixin {
    @Shadow
    @Final
    private GameOptions settings;

    @Inject(method = "tick", at = @At("TAIL"))
    private void coconut$macroInput(CallbackInfo ci) {
        if (MacroMovement.active()) MacroMovement.apply((KeyboardInput) (Object) this, settings);
    }
}

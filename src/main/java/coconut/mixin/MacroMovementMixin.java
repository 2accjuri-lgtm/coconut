package coconut.mixin;

import coconut.util.player.MacroMovement;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Bewegung der Makros direkt bevor der Spieler die Eingabe uebernimmt - egal, welche Eingabe-Klasse eine Mod eingesetzt hat. */
@Mixin(value = ClientPlayerEntity.class, priority = 2000)
public abstract class MacroMovementMixin {
    @Shadow
    public Input input;

    @Inject(method = "tickMovementInput", at = @At("HEAD"))
    private void coconut$macroMovement(CallbackInfo ci) {
        if (input != null && MacroMovement.active()) MacroMovement.apply(input, MinecraftClient.getInstance().options);
    }
}

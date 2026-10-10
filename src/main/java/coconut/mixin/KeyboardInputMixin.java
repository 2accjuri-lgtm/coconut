package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.macros.AutoMiner;
import coconut.modules.macros.Farmer;
import net.minecraft.client.input.Input;
import net.minecraft.client.input.KeyboardInput;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.math.Vec2f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Auto Miner / Farmer laufen, indem sie die Bewegungstasten "druecken". Mods wie Snap Tap (snappy_tappy),
 * Sprint-Fixes oder Tasten-Mods werten die Bewegung aber selbst aus - dann bewegte sich der Spieler
 * nicht, obwohl das Makro laufen wollte. Solange ein Makro laeuft, wird die Bewegung am Ende des Ticks
 * deshalb neu aus den gedrueckten Tasten gebildet (direkt aus dem Feld, nicht ueber isPressed, das andere
 * Mods umleiten koennten) - genau wie Vanilla es tut.
 */
@Mixin(value = KeyboardInput.class, priority = 2000)
public abstract class KeyboardInputMixin extends Input {
    @Shadow
    @Final
    private GameOptions settings;

    @Inject(method = "tick", at = @At("TAIL"))
    private void coconut$macroInput(CallbackInfo ci) {
        if (!Modules.isActive(AutoMiner.class) && !Modules.isActive(Farmer.class)) return;
        boolean forward = coconut$down(settings.forwardKey), back = coconut$down(settings.backKey);
        boolean left = coconut$down(settings.leftKey), right = coconut$down(settings.rightKey);
        playerInput = new PlayerInput(forward, back, left, right, coconut$down(settings.jumpKey), coconut$down(settings.sneakKey),
            coconut$down(settings.sprintKey));
        float f = forward == back ? 0 : forward ? 1 : -1;
        float s = left == right ? 0 : left ? 1 : -1;
        movementVector = new Vec2f(s, f).normalize();
    }

    @Unique
    private static boolean coconut$down(KeyBinding key) {
        return ((KeyBindingAccessor) key).coconut$isDownRaw();
    }
}

package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.render.Freecam;
import coconut.util.misc.input.KeyBinds;
import java.io.File;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.option.Perspective;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Haengt die eigenen Tastenbelegungen in die Optionen und sperrt die Perspektive im Freecam. */
@Mixin(GameOptions.class)
public abstract class GameOptionsMixin {
    @Shadow
    @Final
    @Mutable
    public KeyBinding[] allKeys;

    @Inject(
        method = "<init>",
        at = @At(
            value = "FIELD",
            target = "Lnet/minecraft/client/option/GameOptions;allKeys:[Lnet/minecraft/client/option/KeyBinding;",
            opcode = 181,
            shift = Shift.AFTER
        )
    )
    private void onInitAfterKeysAll(MinecraftClient client, File optionsFile, CallbackInfo info) {
        this.allKeys = KeyBinds.apply(this.allKeys);
    }

    @Inject(method = "setPerspective", at = @At("HEAD"), cancellable = true)
    private void setPerspective(Perspective perspective, CallbackInfo info) {
        if (Modules.isReady() && Modules.isActive(Freecam.class)) info.cancel();
    }
}

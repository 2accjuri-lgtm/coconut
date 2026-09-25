package coconut.mixin;

import coconut.Coconut;
import coconut.module.Modules;
import coconut.modules.combat.CobwebCrit;
import coconut.modules.fun.SwingSpeed;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zwei Eingriffe am Lebewesen: der eigene Absprung wird gemeldet, und die Dauer eines
 * Handschwungs darf ueberschrieben werden.
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
    @Inject(method = "jump", at = @At("TAIL"))
    private void onJump(CallbackInfo ci) {
        if ((Object) this != Coconut.mc.player) return;

        CobwebCrit module = Modules.get(CobwebCrit.class);
        if (module != null && module.isActive()) module.onJump();
    }

    @ModifyReturnValue(method = "getHandSwingDuration", at = @At("RETURN"))
    private int coconutSwingDuration(int original) {
        SwingSpeed module = Modules.get(SwingSpeed.class);
        if (module == null || !module.isActive()) return original;

        return module.duration(original, (Object) this == Coconut.mc.player);
    }
}

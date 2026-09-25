package coconut.mixin;

import coconut.Coconut;
import coconut.module.Modules;
import coconut.modules.player.NameProtect;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.entity.PlayerLikeEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vanilla zeigt ueber einem selbst nie ein Namensschild, auch nicht in der dritten Person.
 * Mit {@link NameProtect} schon - dort steht dann der gewaehlte Name.
 */
@Mixin(PlayerEntityRenderer.class)
public abstract class PlayerEntityRendererMixin {
    @ModifyReturnValue(method = "hasLabel(Lnet/minecraft/entity/PlayerLikeEntity;D)Z", at = @At("RETURN"))
    private boolean showOwnName(boolean original, PlayerLikeEntity entity, double distance) {
        if (original || entity != Coconut.mc.player || !Modules.isReady()) return original;
        if (Coconut.mc.options.getPerspective().isFirstPerson() || Coconut.mc.options.hudHidden) return original;

        NameProtect module = Modules.get(NameProtect.class);
        return module != null && module.showOwnName();
    }
}

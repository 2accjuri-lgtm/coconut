package coconut.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import coconut.module.Modules;
import coconut.modules.render.FakeScoreboard;
import coconut.modules.render.Freecam;
import coconut.modules.render.HideScoreboard;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** HUD-Eingriffe. Das 2D-Overlay selbst feuert {@link GuiRendererMixin}. */
@Mixin(Hud.class)
public abstract class InGameHudMixin {
    /** Blendet nur die Anzeige aus. Die Statistik kann das Server-Scoreboard weiter lesen. */
    @Inject(method = "extractScoreboardSidebar", at = @At("HEAD"), cancellable = true)
    private void onRenderScoreboard(GuiGraphicsExtractor context, DeltaTracker tickCounter, CallbackInfo ci) {
        if (FakeScoreboard.hidesServerScoreboard() || Modules.isActive(HideScoreboard.class)) ci.cancel();
    }

    @ModifyExpressionValue(method = "extractCrosshair", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/CameraType;isFirstPerson()Z"))
    private boolean alwaysRenderCrosshairInFreecam(boolean firstPerson) {
        return Modules.isActive(Freecam.class) || firstPerson;
    }
}

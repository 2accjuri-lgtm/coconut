package coconut.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import coconut.Coconut;
import coconut.event.events.render.Render2DEvent;
import coconut.iface.IGameRenderer;
import coconut.module.Modules;
import coconut.modules.render.FakeScoreboard;
import coconut.modules.render.Freecam;
import coconut.modules.render.HideScoreboard;
import coconut.util.Utils;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.util.profiler.Profilers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Feuert {@link Render2DEvent} ueber dem HUD. */
@Mixin(InGameHud.class)
public abstract class InGameHudMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void onRender(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        ((IGameRenderer) Coconut.mc.gameRenderer).coconut$flushGuiState();
        context.createNewRootLayer();
        Profilers.get().push("coconut_render_2d");
        Utils.unscaledProjection();
        Coconut.EVENTS
            .post(Render2DEvent.get(context, context.getScaledWindowWidth(), context.getScaledWindowHeight(), tickCounter.getTickProgress(true)));
        context.createNewRootLayer();
        Utils.scaledProjection();
        Profilers.get().pop();
    }

    /** Blendet nur die Anzeige aus. Die Statistik kann das Server-Scoreboard weiter lesen. */
    @Inject(method = "renderScoreboardSidebar(Lnet/minecraft/client/gui/DrawContext;Lnet/minecraft/client/render/RenderTickCounter;)V",
        at = @At("HEAD"), cancellable = true)
    private void onRenderScoreboard(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (FakeScoreboard.hidesServerScoreboard() || Modules.isActive(HideScoreboard.class)) ci.cancel();
    }

    @ModifyExpressionValue(method = "renderCrosshair", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/option/Perspective;isFirstPerson()Z"))
    private boolean alwaysRenderCrosshairInFreecam(boolean firstPerson) {
        return Modules.isActive(Freecam.class) || firstPerson;
    }
}

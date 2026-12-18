package coconut.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.profiling.Profiler;
import coconut.Coconut;
import coconut.event.events.render.Render2DEvent;
import coconut.iface.IGameRenderer;
import coconut.module.Modules;
import coconut.modules.render.FakeScoreboard;
import coconut.modules.render.Freecam;
import coconut.modules.render.HideScoreboard;
import coconut.util.Utils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Feuert {@link Render2DEvent} ueber dem HUD. */
@Mixin(Gui.class)
public abstract class InGameHudMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void onRender(GuiGraphicsExtractor context, DeltaTracker tickCounter, CallbackInfo ci) {
        ((IGameRenderer) Coconut.mc.gameRenderer).coconut$flushGuiState();
        context.nextStratum();
        Profiler.get().push("coconut_render_2d");
        Utils.unscaledProjection();
        Coconut.EVENTS
            .post(Render2DEvent.get(context, context.guiWidth(), context.guiHeight(), tickCounter.getGameTimeDeltaPartialTick(true)));
        context.nextStratum();
        Utils.scaledProjection();
        Profiler.get().pop();
    }

    /** Blendet nur die Anzeige aus. Die Statistik kann das Server-Scoreboard weiter lesen. */
    @Inject(method = "renderScoreboardSidebar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V",
        at = @At("HEAD"), cancellable = true)
    private void onRenderScoreboard(GuiGraphicsExtractor context, DeltaTracker tickCounter, CallbackInfo ci) {
        if (FakeScoreboard.hidesServerScoreboard() || Modules.isActive(HideScoreboard.class)) ci.cancel();
    }

    @ModifyExpressionValue(method = "renderCrosshair", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/CameraType;isFirstPerson()Z"))
    private boolean alwaysRenderCrosshairInFreecam(boolean firstPerson) {
        return Modules.isActive(Freecam.class) || firstPerson;
    }
}

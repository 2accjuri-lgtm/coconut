package coconut.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import coconut.Coconut;
import coconut.config.Config;
import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.game.OpenScreenEvent;
import coconut.event.events.game.ResourcePacksReloadedEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Modules;
import coconut.license.LicenseGate;
import coconut.modules.combat.AutoMace;
import coconut.modules.macros.AutoMiner;
import coconut.modules.render.Freecam;
import coconut.modules.render.EntityESP;
import coconut.modules.render.EspBase;
import coconut.modules.render.PlayerESP;
import coconut.util.Utils;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.util.profiler.Profilers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Der Herzschlag: Init, Tick-Events, Bildschirmwechsel und der Fenstertitel. */
@Mixin(value = MinecraftClient.class, priority = 1001)
public abstract class MinecraftClientMixin {
    @Shadow
    public ClientWorld world;

    @Unique
    private long lastTime;
    @Unique
    private boolean firstFrame;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void onInit(CallbackInfo info) {
        Coconut.lateInit();
        this.firstFrame = true;
    }

    @Inject(at = @At("HEAD"), method = "tick")
    private void onPreTick(CallbackInfo info) {
        // Ohne Lizenz laeuft sonst nichts vom Client - der Bildschirm dafuer kommt hierueber
        LicenseGate.tick();

        Profilers.get().push("coconut_pre_update");
        Coconut.EVENTS.post(TickEvent.Pre.get());
        Profilers.get().pop();
    }

    @Inject(at = @At("TAIL"), method = "tick")
    private void onTick(CallbackInfo info) {
        Profilers.get().push("coconut_post_update");
        Coconut.EVENTS.post(TickEvent.Post.get());
        Profilers.get().pop();
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void onRender(CallbackInfo info) {
        long time = System.currentTimeMillis();
        if (firstFrame) {
            lastTime = time;
            firstFrame = false;
        }

        Utils.frameTime = (time - lastTime) / 1000.0;
        lastTime = time;
    }

    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screen/Screen;ZZ)V", at = @At("HEAD"))
    private void onDisconnect(Screen screen, boolean transferring, boolean stopSound, CallbackInfo info) {
        if (world != null) Coconut.EVENTS.post(GameLeftEvent.get());
    }

    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void onSetScreen(Screen screen, CallbackInfo info) {
        if (Coconut.EVENTS.post(OpenScreenEvent.get(screen)).isCancelled()) info.cancel();
    }

    @ModifyReturnValue(
        method = "reloadResources(ZLnet/minecraft/client/MinecraftClient$LoadingContext;)Ljava/util/concurrent/CompletableFuture;",
        at = @At("RETURN")
    )
    private CompletableFuture<Void> onReloadResources(CompletableFuture<Void> original) {
        return original.thenRun(() -> Coconut.EVENTS.post(ResourcePacksReloadedEvent.get()));
    }

    @ModifyArg(method = "updateWindowTitle", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/Window;setTitle(Ljava/lang/String;)V"))
    private String setTitle(String original) {
        return Config.get().customWindowTitle.get() ? Config.get().customWindowTitleText.get() : original;
    }

    /** Das Glow-ESP faerbt Entities ueber den Vanilla-Umriss - Spieler- und Entity-ESP. */
    @ModifyReturnValue(method = "hasOutline", at = @At("RETURN"))
    private boolean hasOutline(boolean original, Entity entity) {
        for (EspBase esp : new EspBase[] {Modules.get(PlayerESP.class), Modules.get(EntityESP.class), Modules.get(coconut.modules.render.CustomESP.class)}) {
            if (esp != null && esp.isGlow() && !esp.shouldSkip(entity) && esp.getColor(entity) != null) return true;
        }
        coconut.modules.fun.FunVisuals visuals = Modules.get(coconut.modules.fun.FunVisuals.class);
        if (visuals != null && visuals.isActive() && visuals.outlineColor(entity) >= 0) return true;

        return original;
    }

    /** Wasser setzen, waehrend der Kopf im Hebel steckt - siehe {@link coconut.util.world.LeverWater}. */
    @Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true)
    private void onItemUse(CallbackInfo info) {
        if (coconut.util.world.LeverWater.tryUse()) info.cancel();
    }

    @Inject(method = "doAttack", at = @At("HEAD"), cancellable = true)
    private void onAttack(CallbackInfoReturnable<Boolean> cir) {
        if (Modules.isActive(Freecam.class)) {
            cir.setReturnValue(false);
            return;
        }

        // Waehrend Auto Mace den Ablauf fuehrt, wuerde ein gewoehnlicher Schlag nur den
        // Cooldown zuruecksetzen, auf den dort gewartet wird.
        AutoMace mace = Modules.get(AutoMace.class);
        if (mace != null && mace.handlesAttack()) cir.setReturnValue(false);
    }

    @WrapWithCondition(method = "handleInputEvents", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MinecraftClient;handleBlockBreaking(Z)V"))
    private boolean wrapHandleBlockBreaking(MinecraftClient instance, boolean breaking) {
        // Auto Miner und Farmer bauen selbst ab wie mit gehaltener Maustaste - ohne gedrueckte Angriffstaste wuerde
        // Vanilla den Abbau sonst jeden Tick abbrechen (ABORT zwischen START und STOP)
        coconut.modules.macros.Farmer farmer = Modules.get(coconut.modules.macros.Farmer.class);
        return !Modules.isActive(Freecam.class) && !Modules.isActive(AutoMiner.class) && (farmer == null || !farmer.mining());
    }
}

package coconut.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import coconut.Coconut;
import coconut.config.Config;
import coconut.iface.IVec3d;
import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.game.OpenScreenEvent;
import coconut.event.events.game.ResourcePacksReloadedEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Modules;
import coconut.modules.combat.AutoMace;
import coconut.modules.macros.AutoMiner;
import coconut.modules.render.Freecam;
import coconut.modules.render.EntityESP;
import coconut.modules.render.EspBase;
import coconut.modules.render.PlayerESP;
import coconut.util.Utils;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Der Herzschlag: Init, Tick-Events, Bildschirmwechsel und der Fenstertitel. */
@Mixin(value = Minecraft.class, priority = 1001)
public abstract class MinecraftClientMixin {
    @Shadow
    public ClientLevel level;

    @Unique
    private long lastTime;
    @Unique
    private boolean firstFrame;
    @Unique
    private boolean freecamSet;

    @Shadow
    protected abstract void pick(float partialTicks);

    @Shadow
    public abstract Entity getCameraEntity();

    @Inject(method = "<init>", at = @At("TAIL"))
    private void onInit(CallbackInfo info) {
        Coconut.lateInit();
        this.firstFrame = true;
    }

    /** Auto Miner / Farmer laufen: beim Verlassen des Fensters kein Pausenmenue - es wuerde die Shop-/Order-Menues stoeren. */
    @Inject(method = "pauseIfInactive", at = @At("HEAD"), cancellable = true)
    private void coconut$noAutoPause(CallbackInfo ci) {
        if (Modules.isActive(coconut.modules.macros.AutoMiner.class) || coconut.modules.macros.Farmer.activeFarmer() != null) ci.cancel();
    }

    @Inject(at = @At("HEAD"), method = "tick")
    private void onPreTick(CallbackInfo info) {
        Profiler.get().push("coconut_pre_update");
        Coconut.EVENTS.post(TickEvent.Pre.get());
        Profiler.get().pop();
    }

    @Inject(at = @At("TAIL"), method = "tick")
    private void onTick(CallbackInfo info) {
        Profiler.get().push("coconut_post_update");
        Coconut.EVENTS.post(TickEvent.Post.get());
        Profiler.get().pop();
    }

    @Inject(method = "runTick", at = @At("HEAD"))
    private void onRender(CallbackInfo info) {
        long time = System.currentTimeMillis();
        if (firstFrame) {
            lastTime = time;
            firstFrame = false;
        }

        Utils.frameTime = (time - lastTime) / 1000.0;
        lastTime = time;
    }

    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
    private void onDisconnect(Screen screen, boolean transferring, boolean stopSound, CallbackInfo info) {
        if (level != null) Coconut.EVENTS.post(GameLeftEvent.get());
    }

    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void onSetScreen(Screen screen, CallbackInfo info) {
        if (Coconut.EVENTS.post(OpenScreenEvent.get(screen)).isCancelled()) info.cancel();
    }

    @ModifyReturnValue(
        method = "reloadResourcePacks(ZLnet/minecraft/client/Minecraft$GameLoadCookie;)Ljava/util/concurrent/CompletableFuture;",
        at = @At("RETURN")
    )
    private CompletableFuture<Void> onReloadResources(CompletableFuture<Void> original) {
        return original.thenRun(() -> Coconut.EVENTS.post(ResourcePacksReloadedEvent.get()));
    }

    @ModifyArg(method = "updateTitle", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;setTitle(Ljava/lang/String;)V"))
    private String setTitle(String original) {
        return Config.get().customWindowTitle.get() ? Config.get().customWindowTitleText.get() : original;
    }

    /** Das Glow-ESP faerbt Entities ueber den Vanilla-Umriss - Spieler- und Entity-ESP. */
    @ModifyReturnValue(method = "shouldEntityAppearGlowing", at = @At("RETURN"))
    private boolean hasOutline(boolean original, Entity entity) {
        for (EspBase esp : new EspBase[] {Modules.get(PlayerESP.class), Modules.get(EntityESP.class), Modules.get(coconut.modules.render.CustomESP.class)}) {
            if (esp != null && esp.isGlow() && !esp.shouldSkip(entity) && esp.getColor(entity) != null) return true;
        }
        coconut.modules.fun.FunVisuals visuals = Modules.get(coconut.modules.fun.FunVisuals.class);
        if (visuals != null && visuals.isActive() && visuals.outlineColor(entity) >= 0) return true;

        return original;
    }

    /** Wasser setzen, waehrend der Kopf im Hebel steckt - siehe {@link coconut.util.world.LeverWater}. */
    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void onItemUse(CallbackInfo info) {
        if (coconut.util.world.LeverWater.tryUse()) info.cancel();
    }

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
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

    @WrapWithCondition(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;continueAttack(Z)V"))
    private boolean wrapHandleBlockBreaking(Minecraft instance, boolean breaking) {
        // Auto Miner und Farmer bauen selbst ab wie mit gehaltener Maustaste - ohne gedrueckte Angriffstaste wuerde
        // Vanilla den Abbau sonst jeden Tick abbrechen (ABORT zwischen START und STOP)
        coconut.modules.macros.Farmer farmer = coconut.modules.macros.Farmer.activeFarmer();
        return !Modules.isActive(Freecam.class) && !Modules.isActive(AutoMiner.class) && (farmer == null || !farmer.mining());
    }

    /** Im Freecam zielt der Fadenkreuz-Strahl von der Kamera, nicht vom Spieler. */
    @Inject(method = "pick", at = @At("HEAD"), cancellable = true)
    private void updateTargetedEntityInvoke(float tickDelta, CallbackInfo info) {
        Freecam freecam = Modules.get(Freecam.class);
        if (freecam == null || !freecam.isActive() || getCameraEntity() == null || freecamSet) return;

        info.cancel();
        Entity cameraE = getCameraEntity();

        double x = cameraE.getX(), y = cameraE.getY(), z = cameraE.getZ();
        double lastX = cameraE.xo, lastY = cameraE.yo, lastZ = cameraE.zo;
        float yaw = cameraE.getYRot(), pitch = cameraE.getXRot();
        float lastYaw = cameraE.yRotO, lastPitch = cameraE.xRotO;

        float eye = cameraE.getEyeHeight(cameraE.getPose());
        ((IVec3d) cameraE.position()).coconut$set(freecam.pos.x, freecam.pos.y - eye, freecam.pos.z);
        cameraE.xo = freecam.prevPos.x;
        cameraE.yo = freecam.prevPos.y - eye;
        cameraE.zo = freecam.prevPos.z;
        cameraE.setYRot(freecam.yaw);
        cameraE.setXRot(freecam.pitch);
        cameraE.yRotO = freecam.lastYaw;
        cameraE.xRotO = freecam.lastPitch;

        freecamSet = true;
        pick(tickDelta);
        freecamSet = false;

        ((IVec3d) cameraE.position()).coconut$set(x, y, z);
        cameraE.xo = lastX;
        cameraE.yo = lastY;
        cameraE.zo = lastZ;
        cameraE.setYRot(yaw);
        cameraE.setXRot(pitch);
        cameraE.yRotO = lastYaw;
        cameraE.xRotO = lastPitch;
    }
}

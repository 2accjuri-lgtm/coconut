package coconut.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import coconut.Coconut;
import coconut.event.events.render.Render3DEvent;
import coconut.iface.IGameRenderer;
import coconut.iface.IVec3d;
import coconut.module.Modules;
import coconut.modules.render.Freecam;
import coconut.render.Pipelines;
import coconut.render.Renderer3D;
import coconut.util.Utils;
import coconut.util.render.NametagUtils;
import coconut.util.render.RenderUtils;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.fog.FogRenderer;
import net.minecraft.client.render.fog.FogRenderer.FogType;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.util.profiler.Profilers;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Der 3D-Zeichenpunkt: hier wird {@link Render3DEvent} gefeuert, nachdem die Welt
 * steht. Dazu die beiden Freecam-Sonderfaelle (Zielerfassung und Hand).
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin implements IGameRenderer {
    @Shadow
    @Final
    private MinecraftClient client;
    @Shadow
    @Final
    private Camera camera;
    @Shadow
    @Final
    private GuiRenderer guiRenderer;
    @Shadow
    @Final
    private FogRenderer fogRenderer;

    @Unique
    private Renderer3D renderer;
    @Unique
    private Renderer3D depthRenderer;
    @Unique
    private final MatrixStack matrices = new MatrixStack();
    @Unique
    private boolean freecamSet = false;

    @Shadow
    public abstract void updateCrosshairTarget(float f);

    @Shadow
    protected abstract void bobView(MatrixStack matrixStack, float f);

    @Shadow
    protected abstract void tiltViewWhenHurt(MatrixStack matrixStack, float f);

    @Inject(
        method = "renderWorld",
        at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiler/Profiler;swap(Ljava/lang/String;)V", args = "ldc=hand")
    )
    private void onRenderWorld(
        RenderTickCounter tickCounter,
        CallbackInfo ci,
        @Local(ordinal = 0) Matrix4f projection,
        @Local(ordinal = 1) Matrix4f position,
        @Local(ordinal = 0) float tickDelta,
        @Local MatrixStack matrixStack
    ) {
        if (!Utils.canUpdate()) return;

        Profilers.get().push("coconut_render");

        if (renderer == null) renderer = new Renderer3D(Pipelines.WORLD_COLORED_LINES, Pipelines.WORLD_COLORED);
        if (depthRenderer == null) depthRenderer = new Renderer3D(Pipelines.WORLD_COLORED_LINES_DEPTH, Pipelines.WORLD_COLORED_DEPTH);

        Render3DEvent event = Render3DEvent.get(
            matrixStack,
            renderer,
            depthRenderer,
            tickDelta,
            camera.getCameraPos().x,
            camera.getCameraPos().y,
            camera.getCameraPos().z
        );

        // Kopfwackeln aus der Matrix rechnen, damit die Linien ruhig stehen
        RenderSystem.getModelViewStack().pushMatrix().mul(position);
        matrices.push();
        tiltViewWhenHurt(matrices, camera.getLastTickProgress());
        if (client.options.getBobView().getValue()) bobView(matrices, camera.getLastTickProgress());
        RenderSystem.getModelViewStack().mul(new Matrix4f(matrices.peek().getPositionMatrix()).invert());
        matrices.pop();

        RenderUtils.updateScreenCenter(projection, position);
        NametagUtils.onRender(position);

        renderer.begin();
        depthRenderer.begin();
        Coconut.EVENTS.post(event);
        renderer.render(matrixStack);
        depthRenderer.render(matrixStack);

        RenderSystem.getModelViewStack().popMatrix();
        Profilers.get().pop();
    }

    /** Fun Visuals: direkt nach der Hand steht nur ihre Tiefe im Puffer - daraus wird der Hand-Glow. */
    @Inject(
        method = "renderWorld",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/GameRenderer;renderHand(FZLorg/joml/Matrix4f;)V", shift = At.Shift.AFTER)
    )
    private void coconut$afterHand(RenderTickCounter tickCounter, CallbackInfo ci) {
        if (!Utils.canUpdate()) return;
        coconut.modules.fun.FunVisuals visuals = Modules.get(coconut.modules.fun.FunVisuals.class);
        if (visuals != null && visuals.isActive()) visuals.afterHand();
    }

    /** Im Freecam zielt der Fadenkreuz-Strahl von der Kamera, nicht vom Spieler. */
    @Inject(method = "updateCrosshairTarget", at = @At("HEAD"), cancellable = true)
    private void updateTargetedEntityInvoke(float tickDelta, CallbackInfo info) {
        Freecam freecam = Modules.get(Freecam.class);
        if (freecam == null || !freecam.isActive() || client.getCameraEntity() == null || freecamSet) return;

        info.cancel();
        Entity cameraE = client.getCameraEntity();

        double x = cameraE.getX(), y = cameraE.getY(), z = cameraE.getZ();
        double lastX = cameraE.lastX, lastY = cameraE.lastY, lastZ = cameraE.lastZ;
        float yaw = cameraE.getYaw(), pitch = cameraE.getPitch();
        float lastYaw = cameraE.lastYaw, lastPitch = cameraE.lastPitch;

        float eye = cameraE.getEyeHeight(cameraE.getPose());
        ((IVec3d) cameraE.getEntityPos()).coconut$set(freecam.pos.x, freecam.pos.y - eye, freecam.pos.z);
        cameraE.lastX = freecam.prevPos.x;
        cameraE.lastY = freecam.prevPos.y - eye;
        cameraE.lastZ = freecam.prevPos.z;
        cameraE.setYaw(freecam.yaw);
        cameraE.setPitch(freecam.pitch);
        cameraE.lastYaw = freecam.lastYaw;
        cameraE.lastPitch = freecam.lastPitch;

        freecamSet = true;
        updateCrosshairTarget(tickDelta);
        freecamSet = false;

        ((IVec3d) cameraE.getEntityPos()).coconut$set(x, y, z);
        cameraE.lastX = lastX;
        cameraE.lastY = lastY;
        cameraE.lastZ = lastZ;
        cameraE.setYaw(yaw);
        cameraE.setPitch(pitch);
        cameraE.lastYaw = lastYaw;
        cameraE.lastPitch = lastPitch;
    }

    @Override
    public void coconut$flushGuiState() {
        guiRenderer.render(fogRenderer.getFogBuffer(FogType.NONE));
        guiRenderer.incrementFrame();
    }

    /** Auto Miner / Farmer laufen: beim Verlassen des Fensters kein Pausenmenue - es wuerde die Shop-/Order-Menues stoeren. */
    @com.llamalad7.mixinextras.injector.v2.WrapWithCondition(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MinecraftClient;openGameMenu(Z)V"))
    private boolean coconut$noAutoPause(MinecraftClient client, boolean pauseOnly) {
        return !Modules.isActive(coconut.modules.macros.AutoMiner.class) && !Modules.isActive(coconut.modules.macros.Farmer.class);
    }
}

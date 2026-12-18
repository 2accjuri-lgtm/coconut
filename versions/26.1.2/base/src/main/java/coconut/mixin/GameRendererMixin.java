package coconut.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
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
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.fog.FogRenderer.FogMode;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.Entity;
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
    private Minecraft minecraft;
    @Shadow
    @Final
    private Camera mainCamera;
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
    private final PoseStack matrices = new PoseStack();
    @Unique
    private boolean freecamSet = false;

    @Shadow
    public abstract void pick(float f);

    @Shadow
    protected abstract void bobView(PoseStack matrixStack, float f);

    @Shadow
    protected abstract void bobHurt(PoseStack matrixStack, float f);

    @Inject(
        method = "renderLevel",
        at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", args = "ldc=hand")
    )
    private void onRenderWorld(
        DeltaTracker tickCounter,
        CallbackInfo ci,
        @Local(ordinal = 0) Matrix4f projection,
        @Local(ordinal = 1) Matrix4f position,
        @Local(ordinal = 0) float tickDelta,
        @Local PoseStack matrixStack
    ) {
        if (!Utils.canUpdate()) return;

        Profiler.get().push("coconut_render");

        if (renderer == null) renderer = new Renderer3D(Pipelines.WORLD_COLORED_LINES, Pipelines.WORLD_COLORED);
        if (depthRenderer == null) depthRenderer = new Renderer3D(Pipelines.WORLD_COLORED_LINES_DEPTH, Pipelines.WORLD_COLORED_DEPTH);

        Render3DEvent event = Render3DEvent.get(
            matrixStack,
            renderer,
            depthRenderer,
            tickDelta,
            mainCamera.position().x,
            mainCamera.position().y,
            mainCamera.position().z
        );

        // Kopfwackeln aus der Matrix rechnen, damit die Linien ruhig stehen
        RenderSystem.getModelViewStack().pushMatrix().mul(position);
        matrices.pushPose();
        bobHurt(matrices, mainCamera.getPartialTickTime());
        if (minecraft.options.bobView().get()) bobView(matrices, mainCamera.getPartialTickTime());
        RenderSystem.getModelViewStack().mul(new Matrix4f(matrices.last().pose()).invert());
        matrices.popPose();

        RenderUtils.updateScreenCenter(projection, position);
        NametagUtils.onRender(position);

        renderer.begin();
        depthRenderer.begin();
        Coconut.EVENTS.post(event);
        renderer.render(matrixStack);
        depthRenderer.render(matrixStack);

        RenderSystem.getModelViewStack().popMatrix();
        Profiler.get().pop();
    }

    /** Fun Visuals: direkt nach der Hand steht nur ihre Tiefe im Puffer - daraus wird der Hand-Glow. */
    @Inject(
        method = "renderLevel",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(FZLorg/joml/Matrix4f;)V", shift = At.Shift.AFTER)
    )
    private void coconut$afterHand(DeltaTracker tickCounter, CallbackInfo ci) {
        if (!Utils.canUpdate()) return;
        coconut.modules.fun.FunVisuals visuals = Modules.get(coconut.modules.fun.FunVisuals.class);
        if (visuals != null && visuals.isActive()) visuals.afterHand();
    }

    /** Im Freecam zielt der Fadenkreuz-Strahl von der Kamera, nicht vom Spieler. */
    @Inject(method = "pick", at = @At("HEAD"), cancellable = true)
    private void updateTargetedEntityInvoke(float tickDelta, CallbackInfo info) {
        Freecam freecam = Modules.get(Freecam.class);
        if (freecam == null || !freecam.isActive() || minecraft.getCameraEntity() == null || freecamSet) return;

        info.cancel();
        Entity cameraE = minecraft.getCameraEntity();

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

    @Override
    public void coconut$flushGuiState() {
        guiRenderer.render(fogRenderer.getBuffer(FogMode.NONE));
        guiRenderer.incrementFrameNumber();
    }

    /** Auto Miner / Farmer laufen: beim Verlassen des Fensters kein Pausenmenue - es wuerde die Shop-/Order-Menues stoeren. */
    @com.llamalad7.mixinextras.injector.v2.WrapWithCondition(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;pauseGame(Z)V"))
    private boolean coconut$noAutoPause(Minecraft client, boolean pauseOnly) {
        return !Modules.isActive(coconut.modules.macros.AutoMiner.class) && coconut.modules.macros.Farmer.activeFarmer() == null;
    }
}

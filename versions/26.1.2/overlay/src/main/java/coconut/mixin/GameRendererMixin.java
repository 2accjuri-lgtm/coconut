package coconut.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import coconut.Coconut;
import coconut.event.events.render.Render3DEvent;
import coconut.render.Pipelines;
import coconut.render.Renderer3D;
import coconut.util.Utils;
import coconut.util.render.NametagUtils;
import coconut.util.render.RenderUtils;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.profiling.Profiler;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Der 3D-Zeichenpunkt: hier wird {@link Render3DEvent} gefeuert, nachdem die Welt
 * steht. Der Freecam-Zielstrahl sitzt seit 26.1 in {@link MinecraftClientMixin}.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Shadow
    @Final
    private Minecraft minecraft;
    @Shadow
    @Final
    private Camera mainCamera;
    @Shadow
    @Final
    private GameRenderState gameRenderState;

    @Unique
    private Renderer3D renderer;
    @Unique
    private Renderer3D depthRenderer;
    @Unique
    private final PoseStack matrices = new PoseStack();

    @Shadow
    protected abstract void bobView(CameraRenderState cameraState, PoseStack poseStack);

    @Shadow
    protected abstract void bobHurt(CameraRenderState cameraState, PoseStack poseStack);

    @Inject(
        method = "renderLevel",
        at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", args = "ldc=hand")
    )
    private void onRenderWorld(
        DeltaTracker tickCounter,
        CallbackInfo ci,
        @Local(name = "projectionMatrix") Matrix4f projection,
        @Local(name = "modelViewMatrix") Matrix4fc position,
        @Local(name = "worldPartialTicks") float tickDelta,
        @Local(name = "bobStack") PoseStack matrixStack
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
        CameraRenderState cameraState = gameRenderState.levelRenderState.cameraRenderState;
        RenderSystem.getModelViewStack().pushMatrix().mul(position);
        matrices.pushPose();
        bobHurt(cameraState, matrices);
        if (minecraft.options.bobView().get()) bobView(cameraState, matrices);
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
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;FLorg/joml/Matrix4fc;)V", shift = At.Shift.AFTER)
    )
    private void coconut$afterHand(DeltaTracker tickCounter, CallbackInfo ci) {
        if (!Utils.canUpdate()) return;
        coconut.modules.fun.FunVisuals visuals = coconut.module.Modules.get(coconut.modules.fun.FunVisuals.class);
        if (visuals != null && visuals.isActive()) visuals.afterHand();
    }
}

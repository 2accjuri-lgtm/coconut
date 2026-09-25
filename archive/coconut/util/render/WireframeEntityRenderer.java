package coconut.util.render;

import coconut.Coconut;
import coconut.event.events.render.Render3DEvent;
import coconut.mixin.RenderLayerAccessor;
import coconut.render.Renderer3D;
import coconut.render.ShapeMode;
import coconut.util.render.color.Color;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.client.render.OutputTarget;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider.Immediate;
import net.minecraft.client.render.command.OrderedRenderCommandQueueImpl;
import net.minecraft.client.render.command.RenderDispatcher;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.state.EntityRenderState;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

public class WireframeEntityRenderer {
    private static final MatrixStack matrices = new MatrixStack();
    private static Renderer3D renderer;
    private static final OrderedRenderCommandQueueImpl renderCommandQueue = new OrderedRenderCommandQueueImpl();
    private static final RenderDispatcher renderDispatcher = new RenderDispatcher(
        renderCommandQueue,
        Coconut.mc.getBlockRenderManager(),
        WireframeEntityRenderer.MyVertexConsumerProvider.INSTANCE,
        Coconut.mc.getAtlasManager(),
        NoopOutlineVertexConsumerProvider.INSTANCE,
        NoopImmediateVertexConsumerProvider.INSTANCE,
        Coconut.mc.textRenderer
    );
    private static Color sideColor;
    private static Color lineColor;
    private static ShapeMode shapeMode;
    private static double offsetX;
    private static double offsetY;
    private static double offsetZ;

    private WireframeEntityRenderer() {
    }

    public static void render(Render3DEvent event, Entity entity, double scale, Color sideColor, Color lineColor, ShapeMode shapeMode) {
        WireframeEntityRenderer.renderer = event.renderer;
        WireframeEntityRenderer.sideColor = sideColor;
        WireframeEntityRenderer.lineColor = lineColor;
        WireframeEntityRenderer.shapeMode = shapeMode;
        float tickDelta = Coconut.mc.world.getTickManager().isFrozen() ? 1.0F : event.tickDelta;
        offsetX = MathHelper.lerp(tickDelta, entity.lastRenderX, entity.getX());
        offsetY = MathHelper.lerp(tickDelta, entity.lastRenderY, entity.getY());
        offsetZ = MathHelper.lerp(tickDelta, entity.lastRenderZ, entity.getZ());
        EntityRenderer<Entity, EntityRenderState> renderer = (EntityRenderer<Entity, EntityRenderState>)Coconut.mc
            .getEntityRenderDispatcher()
            .getRenderer(entity);
        EntityRenderState state = renderer.getAndUpdateRenderState(entity, tickDelta);
        Vec3d entityOffset = renderer.getPositionOffset(state);
        offsetX = offsetX + entityOffset.x;
        offsetY = offsetY + entityOffset.y;
        offsetZ = offsetZ + entityOffset.z;
        matrices.push();
        matrices.scale((float)scale, (float)scale, (float)scale);
        renderer.render(state, matrices, renderCommandQueue, Coconut.mc.gameRenderer.getEntityRenderStates().cameraRenderState);
        matrices.pop();
        renderDispatcher.render();
        renderCommandQueue.onNextFrame();
    }

    private static class MyVertexConsumer implements VertexConsumer {
        private final float[] xs = new float[4];
        private final float[] ys = new float[4];
        private final float[] zs = new float[4];
        private int i = 0;

        @Override
        public VertexConsumer vertex(float x, float y, float z) {
            this.xs[this.i] = x;
            this.ys[this.i] = y;
            this.zs[this.i] = z;
            this.i++;
            if (this.i == 4) {
                WireframeEntityRenderer.renderer
                    .side(
                        WireframeEntityRenderer.offsetX + this.xs[0],
                        WireframeEntityRenderer.offsetY + this.ys[0],
                        WireframeEntityRenderer.offsetZ + this.zs[0],
                        WireframeEntityRenderer.offsetX + this.xs[1],
                        WireframeEntityRenderer.offsetY + this.ys[1],
                        WireframeEntityRenderer.offsetZ + this.zs[1],
                        WireframeEntityRenderer.offsetX + this.xs[2],
                        WireframeEntityRenderer.offsetY + this.ys[2],
                        WireframeEntityRenderer.offsetZ + this.zs[2],
                        WireframeEntityRenderer.offsetX + this.xs[3],
                        WireframeEntityRenderer.offsetY + this.ys[3],
                        WireframeEntityRenderer.offsetZ + this.zs[3],
                        WireframeEntityRenderer.sideColor,
                        WireframeEntityRenderer.lineColor,
                        WireframeEntityRenderer.shapeMode
                    );
                this.i = 0;
            }

            return this;
        }

        @Override
        public VertexConsumer color(int red, int green, int blue, int alpha) {
            return this;
        }

        @Override
        public VertexConsumer color(int argb) {
            return this;
        }

        @Override
        public VertexConsumer texture(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer overlay(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer light(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer normal(float x, float y, float z) {
            return this;
        }

        @Override
        public VertexConsumer lineWidth(float width) {
            return this;
        }
    }

    private static class MyVertexConsumerProvider extends Immediate {
        public static final WireframeEntityRenderer.MyVertexConsumerProvider INSTANCE = new WireframeEntityRenderer.MyVertexConsumerProvider();
        private final Object2ObjectOpenHashMap<RenderLayer, WireframeEntityRenderer.MyVertexConsumer> buffers = new Object2ObjectOpenHashMap<>();

        protected MyVertexConsumerProvider() {
            super(null, null);
        }

        @Override
        public VertexConsumer getBuffer(RenderLayer layer) {
            if (((RenderLayerAccessor)layer).getRenderSetup().outputTarget == OutputTarget.ITEM_ENTITY_TARGET) {
                return NoopVertexConsumer.INSTANCE;
            }

            WireframeEntityRenderer.MyVertexConsumer vertexConsumer = this.buffers.get(layer);
            if (vertexConsumer == null) {
                vertexConsumer = new WireframeEntityRenderer.MyVertexConsumer();
                this.buffers.put(layer, vertexConsumer);
            }

            return vertexConsumer;
        }

        @Override
        public void draw() {
            throw new RuntimeException();
        }

        @Override
        public void draw(RenderLayer layer) {
            throw new RuntimeException();
        }
    }
}

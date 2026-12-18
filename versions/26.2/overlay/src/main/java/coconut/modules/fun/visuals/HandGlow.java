package coconut.modules.fun.visuals;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import coconut.render.MeshRenderer;
import coconut.render.Pipelines;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniformStorage;

/**
 * Hand-Glow wie auf den Vorlagen: scharfer weisser Rand um Hand und Item, darum ein weicher Schein,
 * der beim Bewegen und Drehen federnd hinterherschwingt.
 *
 * <p>Direkt nach der Hand steht nur ihre Tiefe im Puffer (Vanilla loescht ihn davor): alles unter 1
 * ist Hand. Daraus wird jedes Bild eine Maske (r), dazu eine nachgezogene Kopie (g), die sich nur
 * langsam an die Hand annaehert und beim Drehen an der Welt haengen bleibt. Zwei Puffer im Wechsel.
 */
public final class HandGlow {
    private static final int SIZE = new Std140SizeCalculator().putVec4().putVec4().putVec2().putVec2().putFloat().putFloat().putFloat().putFloat().get();

    /** Wie schnell der Schein der Hand folgt (pro Sekunde) - kleiner = mehr Nachschwingen. */
    private static final double FOLLOW_RATE = 12;

    private final DynamicUniformStorage<Data> storage = new DynamicUniformStorage<>("Coconut HandGlow UBO", SIZE, 4);
    private final Data data = new Data();
    private RenderTarget a;
    private RenderTarget b;
    private boolean fresh = true;
    private long lastNanos;
    private float lastYaw;
    private float lastPitch;

    public void render(int glowColor, boolean lag, double time) {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.gameRenderer.mainRenderTarget();
        int w = main.width, h = main.height;
        if (w <= 0 || h <= 0) return;
        if (a == null) {
            a = new TextureTarget("Coconut hand glow A", w, h, false, com.mojang.blaze3d.GpuFormat.RGBA8_UNORM);
            b = new TextureTarget("Coconut hand glow B", w, h, false, com.mojang.blaze3d.GpuFormat.RGBA8_UNORM);
            fresh = true;
        } else if (a.width != w || a.height != h) {
            a.resize(w, h);
            b.resize(w, h);
            fresh = true;
        }

        long now = System.nanoTime();
        double dt = lastNanos == 0 ? 0.016 : Math.min(0.2, (now - lastNanos) / 1e9);
        lastNanos = now;
        float yaw = mc.gameRenderer.mainCamera().yRot(), pitch = mc.gameRenderer.mainCamera().xRot();
        float dYaw = fresh ? 0 : wrap(yaw - lastYaw), dPitch = fresh ? 0 : pitch - lastPitch;
        lastYaw = yaw;
        lastPitch = pitch;

        double vFov = mc.options.fov().get();
        double hFov = Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(vFov) / 2) * (w / (double) h)));
        // Der Schein bleibt beim Drehen kurz an der Welt haengen - pro Bild hoechstens ein kleines Stueck
        double sx = lag ? dYaw / hFov : 0, sy = lag ? -dPitch / vFov : 0;
        double len = Math.hypot(sx, sy), max = 0.01;
        if (len > max) {
            sx *= max / len;
            sy *= max / len;
        }

        data.glow = glowColor;
        data.texelX = 1f / w;
        data.texelY = 1f / h;
        data.shiftX = (float) sx;
        data.shiftY = (float) sy;
        data.radius = (float) (34 * h / 1080.0);
        data.time = (float) time;
        data.follow = fresh || !lag ? 1f : (float) (1 - Math.exp(-dt * FOLLOW_RATE));
        data.edge = (float) Math.max(2.5, 4.5 * h / 1080.0);

        storage.endFrame();
        GpuBufferSlice slice = storage.writeUniform(data);
        GpuSampler nearest = RenderSystem.getSamplerCache().getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.NEAREST, false);
        GpuSampler linear = RenderSystem.getSamplerCache().getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, false);

        MeshRenderer.begin()
            .attachments(a.getColorTextureView(), null)
            .pipeline(Pipelines.HAND_MASK)
            .fullscreen()
            .uniform("HandGlowData", slice)
            .sampler("u_Depth", main.getDepthTextureView(), nearest)
            .sampler("u_Prev", b.getColorTextureView(), linear)
            .end();

        MeshRenderer.begin()
            .attachments(main.getColorTextureView(), null)
            .pipeline(Pipelines.HAND_GLOW)
            .fullscreen()
            .uniform("HandGlowData", slice)
            .sampler("u_Depth", main.getDepthTextureView(), nearest)
            .sampler("u_Mask", a.getColorTextureView(), linear)
            .end();

        RenderTarget swap = a;
        a = b;
        b = swap;
        fresh = false;
    }

    /** Nach einer Pause (dritte Person, Modul aus) nicht mit einem alten Schein anfangen. */
    public void reset() {
        fresh = true;
        lastNanos = 0;
    }

    private static float wrap(float deg) {
        deg %= 360;
        if (deg > 180) deg -= 360;
        if (deg < -180) deg += 360;
        return deg;
    }

    private static final class Data implements DynamicUniformStorage.DynamicUniform {
        int glow;
        float texelX, texelY, shiftX, shiftY, radius, time, follow, edge;

        @Override
        public void write(ByteBuffer buffer) {
            float[] g = Tint.floats(glow);
            Std140Builder.intoBuffer(buffer)
                .putVec4(g[0], g[1], g[2], 0.85f)
                .putVec4(1f, 1f, 1f, 1f)
                .putVec2(texelX, texelY)
                .putVec2(shiftX, shiftY)
                .putFloat(radius)
                .putFloat(time)
                .putFloat(follow)
                .putFloat(edge);
        }

        @Override
        public boolean equals(Object o) {
            return false;
        }
    }
}

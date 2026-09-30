package coconut.modules.fun.visuals;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import coconut.render.MeshRenderer;
import coconut.render.Pipelines;
import java.nio.ByteBuffer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.DynamicUniformStorage;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gl.GpuSampler;
import net.minecraft.client.gl.SimpleFramebuffer;

/**
 * Leuchtender Umriss um Hand und Item in der ersten Person, der beim Drehen und Bewegen nachzieht.
 *
 * <p>Direkt nach der Hand steht deren Tiefe allein im Tiefenpuffer (Vanilla loescht ihn davor):
 * alles unter 1 ist Hand. Daraus wird jedes Bild eine Maske, die mit dem verschobenen, verblassten
 * Bild vom letzten Frame verschmilzt (zwei Puffer im Wechsel). Um diese Maske herum zeichnet ein
 * zweiter Durchgang den Glow additiv aufs Bild - dort, wo die Hand gerade nicht ist.
 */
public final class HandGlow {
    private static final int SIZE = new Std140SizeCalculator().putVec4().putVec4().putVec2().putVec2().putFloat().putFloat().putFloat().putFloat().get();

    /** Halbwertszeit der Nachleucht-Spur (s). */
    private static final double TRAIL_HALF_LIFE = 0.1;

    private final DynamicUniformStorage<Data> storage = new DynamicUniformStorage<>("Coconut HandGlow UBO", SIZE, 4);
    private final Data data = new Data();
    private Framebuffer a;
    private Framebuffer b;
    private boolean fresh = true;
    private long lastNanos;
    private float lastYaw;
    private float lastPitch;

    public void render(int color1, int color2, boolean trail, double time) {
        MinecraftClient mc = MinecraftClient.getInstance();
        Framebuffer main = mc.getFramebuffer();
        int w = main.textureWidth, h = main.textureHeight;
        if (w <= 0 || h <= 0) return;
        if (a == null) {
            a = new SimpleFramebuffer("Coconut hand glow A", w, h, false);
            b = new SimpleFramebuffer("Coconut hand glow B", w, h, false);
            fresh = true;
        } else if (a.textureWidth != w || a.textureHeight != h) {
            a.resize(w, h);
            b.resize(w, h);
            fresh = true;
        }

        long now = System.nanoTime();
        double dt = lastNanos == 0 ? 0.016 : Math.min(0.2, (now - lastNanos) / 1e9);
        lastNanos = now;
        float yaw = mc.gameRenderer.getCamera().getYaw(), pitch = mc.gameRenderer.getCamera().getPitch();
        float dYaw = fresh ? 0 : wrap(yaw - lastYaw), dPitch = fresh ? 0 : pitch - lastPitch;
        lastYaw = yaw;
        lastPitch = pitch;

        double vFov = mc.options.getFov().getValue();
        double aspect = w / (double) h;
        double hFov = Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(vFov) / 2) * aspect));

        data.c1 = color1;
        data.c2 = color2;
        data.texelX = 1f / w;
        data.texelY = 1f / h;
        // Die Spur haengt an der Welt: dreht die Kamera nach rechts, rutscht sie nach links weg
        // Pro Bild hoechstens ein kleines Stueck - sonst zieht ein schneller Flick die Spur ueber den ganzen Schirm
        double sx = trail ? dYaw / hFov : 0, sy = trail ? -dPitch / vFov : 0;
        double len = Math.hypot(sx, sy), max = 0.012;
        if (len > max) {
            sx *= max / len;
            sy *= max / len;
        }
        data.shiftX = (float) sx;
        data.shiftY = (float) sy;
        data.radius = (float) (22 * h / 1080.0);
        data.time = (float) time;
        data.decay = fresh || !trail ? 0f : (float) Math.pow(0.5, dt / TRAIL_HALF_LIFE);
        data.intensity = 1.0f;

        storage.clear();
        GpuBufferSlice slice = storage.write(data);
        GpuSampler nearest = RenderSystem.getSamplerCache().get(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.NEAREST, false);
        GpuSampler linear = RenderSystem.getSamplerCache().get(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, false);

        // 1. Maske: Hand jetzt + verschobene alte Maske
        MeshRenderer.begin()
            .attachments(a.getColorAttachmentView(), null)
            .pipeline(Pipelines.HAND_MASK)
            .fullscreen()
            .uniform("HandGlowData", slice)
            .sampler("u_Depth", main.getDepthAttachmentView(), nearest)
            .sampler("u_Prev", b.getColorAttachmentView(), linear)
            .end();

        // 2. Glow um die Maske aufs Bild
        MeshRenderer.begin()
            .attachments(main.getColorAttachmentView(), null)
            .pipeline(Pipelines.HAND_GLOW)
            .fullscreen()
            .uniform("HandGlowData", slice)
            .sampler("u_Depth", main.getDepthAttachmentView(), nearest)
            .sampler("u_Mask", a.getColorAttachmentView(), linear)
            .end();

        Framebuffer swap = a;
        a = b;
        b = swap;
        fresh = false;
    }

    /** Nach einer Pause (Modul aus, dritte Person) nicht mit einer alten Spur anfangen. */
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

    private static final class Data implements DynamicUniformStorage.Uploadable {
        int c1, c2;
        float texelX, texelY, shiftX, shiftY, radius, time, decay, intensity;

        @Override
        public void write(ByteBuffer buffer) {
            Std140Builder.intoBuffer(buffer)
                .putVec4(((c1 >> 16) & 255) / 255f, ((c1 >> 8) & 255) / 255f, (c1 & 255) / 255f, 1f)
                .putVec4(((c2 >> 16) & 255) / 255f, ((c2 >> 8) & 255) / 255f, (c2 & 255) / 255f, 1f)
                .putVec2(texelX, texelY)
                .putVec2(shiftX, shiftY)
                .putFloat(radius)
                .putFloat(time)
                .putFloat(decay)
                .putFloat(intensity);
        }

        @Override
        public boolean equals(Object o) {
            return false;
        }
    }
}

package coconut.render;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline.Snippet;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat.Mode;
import coconut.Coconut;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.apache.commons.io.IOUtils;

public abstract class Pipelines {
    private static final List<RenderPipeline> PIPELINES = new ArrayList<>();
    private static final Snippet MESH_UNIFORMS = RenderPipeline.builder().withUniform("MeshData", UniformType.UNIFORM_BUFFER).buildSnippet();
    public static final RenderPipeline WORLD_COLORED = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/world_colored"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline WORLD_COLORED_LINES = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLineSmooth()
            .withLocation(Coconut.identifier("pipeline/world_colored_lines"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.DEBUG_LINES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline WORLD_COLORED_DEPTH = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/world_colored_depth"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline WORLD_COLORED_LINES_DEPTH = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLineSmooth()
            .withLocation(Coconut.identifier("pipeline/world_colored_lines_depth"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.DEBUG_LINES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );
    /** Leuchten: addiert Licht (Quell-Alpha, eins), hinter Bloecken verdeckt - fuer Fun Visuals. */
    public static final RenderPipeline WORLD_GLOW = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/world_glow"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.LIGHTNING)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline WORLD_GLOW_LINES = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLineSmooth()
            .withLocation(Coconut.identifier("pipeline/world_glow_lines"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.DEBUG_LINES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.LIGHTNING)
            .withCull(false)
            .build()
    );
    /** Leuchten durch Waende - fuer die Ziel-Markierung. */
    public static final RenderPipeline WORLD_GLOW_XRAY = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/world_glow_xray"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.LIGHTNING)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline WORLD_GLOW_XRAY_LINES = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLineSmooth()
            .withLocation(Coconut.identifier("pipeline/world_glow_xray_lines"))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, Mode.DEBUG_LINES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.LIGHTNING)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline UI_COLORED = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/ui_colored"))
            .withVertexFormat(CoconutVertexFormats.POS2_COLOR, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(true)
            .build()
    );
    public static final RenderPipeline UI_COLORED_LINES = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/ui_colored_lines"))
            .withVertexFormat(CoconutVertexFormats.POS2_COLOR, Mode.DEBUG_LINES)
            .withVertexShader(Coconut.identifier("shaders/pos_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_color.fsh"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(true)
            .build()
    );
    public static final RenderPipeline UI_TEXTURED = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/ui_textured"))
            .withVertexFormat(CoconutVertexFormats.POS2_TEXTURE_COLOR, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/pos_tex_color.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/pos_tex_color.fsh"))
            .withSampler("u_Texture")
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(true)
            .build()
    );
    public static final RenderPipeline UI_TEXT = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/ui_text"))
            .withVertexFormat(CoconutVertexFormats.POS2_TEXTURE_COLOR, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/text.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/text.fsh"))
            .withSampler("u_Texture")
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(true)
            .build()
    );
    public static final RenderPipeline POST_IMAGE = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/post/image"))
            .withVertexFormat(CoconutVertexFormats.POS2, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/post-process/base.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/post-process/image.fsh"))
            .withSampler("u_Texture")
            .withSampler("u_TextureI")
            .withUniform("PostData", UniformType.UNIFORM_BUFFER)
            .withUniform("ImageData", UniformType.UNIFORM_BUFFER)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline BLUR_DOWN = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/blur/down"))
            .withVertexFormat(CoconutVertexFormats.POS2, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/blur.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/blur_down.fsh"))
            .withSampler("u_Texture")
            .withUniform("BlurData", UniformType.UNIFORM_BUFFER)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline BLUR_UP = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/blur/up"))
            .withVertexFormat(CoconutVertexFormats.POS2, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/blur.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/blur_up.fsh"))
            .withSampler("u_Texture")
            .withUniform("BlurData", UniformType.UNIFORM_BUFFER)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );
    public static final RenderPipeline BLUR_PASSTHROUGH = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/blur/up"))
            .withVertexFormat(CoconutVertexFormats.POS2, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/passthrough.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/passthrough.fsh"))
            .withSampler("u_Texture")
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .withCull(false)
            .build()
    );

    /** Fun Visuals Hand-Glow: Maske von Hand/Item, nachleuchtend (kein Mischen - ersetzt). */
    public static final RenderPipeline HAND_MASK = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/hand_mask"))
            .withVertexFormat(CoconutVertexFormats.POS2, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/blur.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/hand_mask.fsh"))
            .withSampler("u_Depth")
            .withSampler("u_Prev")
            .withUniform("HandGlowData", UniformType.UNIFORM_BUFFER)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withoutBlend()
            .withCull(false)
            .build()
    );
    /** Fun Visuals Hand-Glow: leuchtender Umriss um die Maske, additiv auf das Bild. */
    public static final RenderPipeline HAND_GLOW = add(
        new ExtendedRenderPipelineBuilder(MESH_UNIFORMS)
            .withLocation(Coconut.identifier("pipeline/hand_glow"))
            .withVertexFormat(CoconutVertexFormats.POS2, Mode.TRIANGLES)
            .withVertexShader(Coconut.identifier("shaders/blur.vsh"))
            .withFragmentShader(Coconut.identifier("shaders/hand_glow.fsh"))
            .withSampler("u_Depth")
            .withSampler("u_Mask")
            .withUniform("HandGlowData", UniformType.UNIFORM_BUFFER)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withBlend(BlendFunction.LIGHTNING)
            .withCull(false)
            .build()
    );

    private static RenderPipeline add(RenderPipeline pipeline) {
        PIPELINES.add(pipeline);
        return pipeline;
    }

    public static void precompile() {
        GpuDevice device = RenderSystem.getDevice();
        ResourceManager resources = Minecraft.getInstance().getResourceManager();

        for (RenderPipeline pipeline : PIPELINES) {
            device.precompilePipeline(pipeline, (identifier, shaderType) -> {
                Resource resource = resources.getResource(identifier).get();

                try (InputStream in = resource.open()) {
                    return IOUtils.toString(in, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }

    private Pipelines() {
    }
}

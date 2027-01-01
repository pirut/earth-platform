package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.EarthPlatformMod;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

/**
 * Far water without a shader pack: world-space tiled water textures, Beer-Lambert depth absorption,
 * 2-octave scrolling wave normals, Schlick Fresnel sky reflections, GGX sun/moon specular glint,
 * matching Rayleigh/Mie aerial perspective, and 32-bit float depth integration via
 * {@link FarPlainDepth}. Render thread only.
 */
final class FarWaterShader {
    /** Unit 5 stays clear of Minecraft's ShaderInstance sampler slots (0 = Sampler0, 1 = Sampler2). */
    private static final int BLOCKS_UNIT = 5;
    private static final int PATCH_MASK_UNIT = 6;

    /**
     * Runtime fragment uniforms injected by {@link #load} (not stored in {@code earthplatform_water.json}
     * so {@code FarWaterShaderTest}'s disk-shader parity check stays exact).
     */
    static final String RUNTIME_FSH_HEADER = """
            #define EARTH_WATER_RUNTIME
            uniform vec4 EarthSun;
            uniform float EarthTime;
            uniform vec4 EarthCamera;
            uniform float EarthEdge;
            uniform float EarthNearReach;
            uniform float EarthAtmosphere;
            uniform vec4 EarthWaterSprite;
            uniform vec4 EarthWaterMean;
            uniform int EarthPrecise;
            uniform sampler2D EarthBlocks;
            uniform vec4 EarthDepthLinear;
            """ + "#define EARTH_NEAR_HEIGHT " + Cubic.VERTICAL_RADIUS * 16 + ".0\n";

    /**
     * How far, in pixels on screen, a far water top reaches past its edges: enough to close what rounding leaves open
     * where merged water meets mid-edge (a screen's 1/256 pixel grid), and little enough that under one pixel of sea
     * in a hundred is blended twice.
     */
    static final double GROW_PIXELS = 1.0 / 256.0;

    /** The reach for the vertex shader, per block of distance: {@link #GROW_PIXELS} for this focal length and screen height. */
    static float grow(double focal, int height) {
        double size = Math.abs(focal) * Math.max(1, height);
        return size > 0.0 ? (float) (GROW_PIXELS * 2.0 / size) : 0.0F;
    }

    private static ShaderInstance base, shader;
    private static boolean failed;

    // Cached uniform locations per GL program ID (eliminating ~15 glGetUniformLocation calls per frame).
    private static int cachedProgram;
    private static int uSun, uTime, uCam, uEdge, uNear, uAtmo, uSprite, uMean, uPrecise, uBlocks, uDepthLinear;
    private static int uPatchInfo, uPatchMask, uPatchOrigin;

    // Plain-depth helper FBO state (shares main color target + FarPlainDepth's 32-bit float depth without clearing).
    private static int waterFbo;
    private static int attachedColour, attachedDepth;
    /** Cached validated state of Minecraft's main render target so steady-state frames skip glGet* driver syncs. */
    private static int cachedMainFbo, cachedMainColour, cachedMainDepth, cachedMainWidth, cachedMainHeight, cachedMainDepthFormat;
    private static boolean plainDepthFailed;
    private static int savedFbo, savedActive, savedBlocks2d, savedPatch2d;
    private static boolean plainDepthActive, patchMaskBound;
    /** 1x1 zero GL_RG16I texture bound when EarthPatchMask is active with no mask (strict Apple GL 4.1 compliance). */
    private static int emptyMaskTexture;

    private FarWaterShader() {}

    /** The shader, loaded again after a resource reload replaces the game's; null if it failed to load. */
    @Nullable static ShaderInstance get() {
        ShaderInstance current = GameRenderer.getRendertypeTranslucentShader();
        if (current != base) {
            if (shader != null) shader.close();
            shader = null;
            base = current;
            failed = false;
            cachedProgram = 0;
        }
        if (shader == null && !failed) {
            try { shader = load(Minecraft.getInstance().getResourceManager()); }
            catch (IOException | RuntimeException failure) {
                failed = true;
                EarthPlatformMod.LOGGER.warn("The curved far water shader could not load; the horizon stays flat", failure);
            }
        }
        return shader;
    }

    private static void cacheUniforms(int program) {
        if (program == cachedProgram) return;
        cachedProgram = program;
        uSun = GL20C.glGetUniformLocation(program, "EarthSun");
        uTime = GL20C.glGetUniformLocation(program, "EarthTime");
        uCam = GL20C.glGetUniformLocation(program, "EarthCamera");
        uEdge = GL20C.glGetUniformLocation(program, "EarthEdge");
        uNear = GL20C.glGetUniformLocation(program, "EarthNearReach");
        uAtmo = GL20C.glGetUniformLocation(program, "EarthAtmosphere");
        uSprite = GL20C.glGetUniformLocation(program, "EarthWaterSprite");
        uMean = GL20C.glGetUniformLocation(program, "EarthWaterMean");
        uPrecise = GL20C.glGetUniformLocation(program, "EarthPrecise");
        uBlocks = GL20C.glGetUniformLocation(program, "EarthBlocks");
        uDepthLinear = GL20C.glGetUniformLocation(program, "EarthDepthLinear");
        uPatchInfo = GL20C.glGetUniformLocation(program, "EarthPatchInfo");
        uPatchMask = GL20C.glGetUniformLocation(program, "EarthPatchMask");
        uPatchOrigin = GL20C.glGetUniformLocation(program, "EarthPatchOrigin");
    }

    /**
     * Uploads live sun/moon, wave clock, camera, aerial perspective, water sprite bounds, and optional
     * 32-bit float depth uniforms onto the bound {@code earthplatform_water} program.
     */
    static void environment(ShaderInstance shader, Vec3 camera, float edge, float atmosphere,
                            @Nullable float[] waterSprite, @Nullable float[] waterMean,
                            @Nullable FarPlainDepth plainDepth) {
        cacheUniforms(shader.getId());
        if (uSun >= 0) {
            ClientLevel level = Minecraft.getInstance().level;
            float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
            float angle = level == null ? 0.0F : level.getSunAngle(partial);
            float sx = -(float) Math.sin(angle), sy = (float) Math.cos(angle);
            float lx = sy < 0.0F ? -sx : sx, ly = Math.abs(sy), lz = 0.30F;
            float len = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
            GL20C.glUniform4f(uSun, lx / len, ly / len, lz / len, sy);
        }
        if (uTime >= 0) {
            ClientLevel level = Minecraft.getInstance().level;
            float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
            float seconds = level == null ? 0.0F : (((level.getGameTime() & 0xFFFFFL) + partial) * 0.05F);
            GL20C.glUniform1f(uTime, seconds);
        }
        if (uCam >= 0) {
            int bx = CameraSpace.block(camera.x), bz = CameraSpace.block(camera.z);
            float modX = (bx & 4095) + CameraSpace.fraction(camera.x, bx);
            float modZ = (bz & 4095) + CameraSpace.fraction(camera.z, bz);
            GL20C.glUniform4f(uCam, modX, (float) camera.y, modZ, 0.0F);
        }
        if (uEdge >= 0) GL20C.glUniform1f(uEdge, edge);
        if (uNear >= 0) GL20C.glUniform1f(uNear, FarLod.nearReach());
        if (uAtmo >= 0) GL20C.glUniform1f(uAtmo, atmosphere);
        if (uSprite >= 0) {
            if (waterSprite != null && waterSprite.length >= 4) {
                GL20C.glUniform4f(uSprite, waterSprite[0], waterSprite[1], waterSprite[2], waterSprite[3]);
            } else {
                GL20C.glUniform4f(uSprite, 0.0F, 0.0F, 0.0F, 0.0F);
            }
        }
        if (uMean >= 0) {
            // Vanilla water's grey and opacity, for a call without the atlas.
            float[] mean = waterMean != null ? waterMean : new float[] {177 / 255.0F, 177 / 255.0F, 177 / 255.0F, 180 / 255.0F};
            GL20C.glUniform4f(uMean, mean[0], mean[1], mean[2], mean[3]);
        }
        if (uPrecise >= 0) {
            boolean precise = plainDepth != null && plainDepthActive;
            GL20C.glUniform1i(uPrecise, precise ? 1 : 0);
            if (uBlocks >= 0) GL20C.glUniform1i(uBlocks, BLOCKS_UNIT);
            if (precise && uDepthLinear >= 0) {
                // Upload (1 + gameA, gameB, 1 + farA, farB) computed in double so float32 avoids cancellation near 1.0.
                GL20C.glUniform4f(uDepthLinear, (float) (1.0 + plainDepth.gameA()), (float) plainDepth.gameB(),
                        (float) (1.0 + plainDepth.farA()), (float) plainDepth.farB());
            }
        }
    }

    /**
     * Binds an FBO sharing the current colour texture and {@link FarPlainDepth}'s existing 32-bit float
     * depth texture (without clearing it), after copying the main target's depth to {@link FarBlockDepth}
     * so near blocks, entities, and vanilla translucent blocks still occlude far water.
     */
    static boolean beginPlainDepth(FarPlainDepth plainDepth) {
        if (plainDepthFailed || plainDepth.texture() == 0) return false;
        RenderSystem.assertOnRenderThread();
        int drawn = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        if (drawn == 0) return false;
        Minecraft mc = Minecraft.getInstance();
        var main = mc == null ? null : mc.getMainRenderTarget();
        int colour;
        boolean fastMain = main != null && drawn == main.frameBufferId && drawn == cachedMainFbo
                && main.getColorTextureId() == cachedMainColour && cachedMainColour > 0
                && main.getDepthTextureId() == cachedMainDepth && cachedMainDepth > 0
                && main.width == cachedMainWidth && main.height == cachedMainHeight
                && cachedMainDepthFormat != 0;
        if (fastMain) {
            colour = cachedMainColour;
            if (!FarBlockDepth.copyKnown(drawn, cachedMainWidth, cachedMainHeight, cachedMainDepthFormat)) return false;
        } else {
            int attachment = GL11C.glGetInteger(GL20C.GL_DRAW_BUFFER0);
            if (attachment < GL30C.GL_COLOR_ATTACHMENT0 || attachment > GL30C.GL_COLOR_ATTACHMENT0 + 15) return false;
            if (GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL11C.GL_TEXTURE) return false;
            if (GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL) != 0) return false;
            colour = GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
            if (colour <= 0) return false;
            int[] size = FarBlockDepth.boundSize();
            if (size == null) return false;
            if (!FarBlockDepth.copyVerified(drawn, size[0], size[1])) return false;
            if (main != null && drawn == main.frameBufferId
                    && colour == main.getColorTextureId()
                    && main.getDepthTextureId() > 0
                    && size[0] == main.width && size[1] == main.height) {
                cachedMainFbo = drawn;
                cachedMainColour = colour;
                cachedMainDepth = main.getDepthTextureId();
                cachedMainWidth = size[0];
                cachedMainHeight = size[1];
                cachedMainDepthFormat = FarBlockDepth.lastSourceFormat();
            }
        }

        savedFbo = drawn;
        savedActive = GlStateManager._getActiveTexture();
        if (waterFbo == 0) waterFbo = GL30C.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, waterFbo);
        int depthTex = plainDepth.texture();
        if (colour != attachedColour || depthTex != attachedDepth) {
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, colour, 0);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depthTex, 0);
            GL20C.glDrawBuffers(GL30C.GL_COLOR_ATTACHMENT0);
            int status = GL30C.glCheckFramebufferStatus(GL30C.GL_DRAW_FRAMEBUFFER);
            if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, savedFbo);
                attachedColour = attachedDepth = 0;
                plainDepthFailed = true;
                EarthPlatformMod.LOGGER.warn("Far plain-depth water framebuffer incomplete (0x{}); falling back to game depth", Integer.toHexString(status));
                return false;
            }
            attachedColour = colour;
            attachedDepth = depthTex;
        }
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + BLOCKS_UNIT);
        savedBlocks2d = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, FarBlockDepth.texture());
        GlStateManager._activeTexture(savedActive);
        plainDepthActive = true;
        return true;
    }

    /** Restores the game's framebuffer and texture bindings after {@link #beginPlainDepth}. */
    static void endPlainDepth() {
        if (!plainDepthActive) return;
        plainDepthActive = false;
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + BLOCKS_UNIT);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, savedBlocks2d);
        GlStateManager._activeTexture(active);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, savedFbo);
    }

    /** Frees GL resources created for plain-depth water and the fallback mask texture. */
    static void closeResources() {
        if (waterFbo != 0) {
            GL30C.glDeleteFramebuffers(waterFbo);
            waterFbo = 0;
        }
        attachedColour = attachedDepth = 0;
        cachedMainFbo = cachedMainColour = cachedMainDepth = cachedMainWidth = cachedMainHeight = cachedMainDepthFormat = 0;
        cachedProgram = 0;
        plainDepthActive = false;
        if (emptyMaskTexture != 0) {
            GL11C.glDeleteTextures(emptyMaskTexture);
            emptyMaskTexture = 0;
        }
    }

    /**
     * Has the shader, in use now, leave out far water inside a zoom patch's tiles via O(1) {@code GL_RG16I}
     * texture lookup (see {@link ZoomMask}); null puts it back to drawing all of it (binding a valid 1x1 zero
     * integer texture for strict Apple GL 4.1 validation) and restores the previous unit binding.
     */
    static void mask(ShaderInstance shader, @Nullable ZoomMask mask, Vec3 camera) {
        cacheUniforms(shader.getId());
        int infoLocation = uPatchInfo;
        if (infoLocation < 0) return;
        int maskLocation = uPatchMask;
        int originLocation = uPatchOrigin;
        if (mask == null) {
            GL20C.glUniform4i(infoLocation, 0, 0, 0, 0);
            if (originLocation >= 0) GL20C.glUniform3f(originLocation, 0.0F, 0.0F, 0.0F);
            if (patchMaskBound) {
                patchMaskBound = false;
                int active = GlStateManager._getActiveTexture();
                GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + PATCH_MASK_UNIT);
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, savedPatch2d);
                GlStateManager._activeTexture(active);
            }
            return;
        }
        mask.syncMaskTexture();
        int size = mask.maskSize();
        int tex = mask.maskTexture();
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + PATCH_MASK_UNIT);
        if (!patchMaskBound) {
            savedPatch2d = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            patchMaskBound = true;
        }
        if (size > 0 && tex != 0) {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, tex);
            GL20C.glUniform4i(infoLocation, mask.maskOriginCx(), mask.maskOriginCz(), size, 0);
            if (originLocation >= 0) {
                GL20C.glUniform3f(originLocation,
                        CameraSpace.relative(camera.x, mask.maskOriginCx() * 16.0),
                        (float) camera.y,
                        CameraSpace.relative(camera.z, mask.maskOriginCz() * 16.0));
            }
        } else {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, emptyMaskTexture());
            GL20C.glUniform4i(infoLocation, 0, 0, 0, 0);
            if (originLocation >= 0) GL20C.glUniform3f(originLocation, 0.0F, 0.0F, 0.0F);
        }
        if (maskLocation >= 0) GL20C.glUniform1i(maskLocation, PATCH_MASK_UNIT);
        GlStateManager._activeTexture(active);
    }

    /** Ensures {@code EarthPatchMask} holds a valid {@code GL_RG16I} texture even on frames with no active zoom mask. */
    static void bindEmptyMaskIfNeeded(ShaderInstance shader) {
        cacheUniforms(shader.getId());
        int infoLocation = uPatchInfo;
        if (infoLocation < 0) return;
        int maskLocation = uPatchMask;
        int originLocation = uPatchOrigin;
        GL20C.glUniform4i(infoLocation, 0, 0, 0, 0);
        if (originLocation >= 0) GL20C.glUniform3f(originLocation, 0.0F, 0.0F, 0.0F);
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + PATCH_MASK_UNIT);
        if (!patchMaskBound) {
            savedPatch2d = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            patchMaskBound = true;
        }
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, emptyMaskTexture());
        if (maskLocation >= 0) GL20C.glUniform1i(maskLocation, PATCH_MASK_UNIT);
        GlStateManager._activeTexture(active);
    }

    /** Backwards-compatible overload when no camera is needed (clearing the mask). */
    static void mask(ShaderInstance shader, @Nullable ZoomMask mask) {
        mask(shader, mask, Vec3.ZERO);
    }

    private static int emptyMaskTexture() {
        if (emptyMaskTexture != 0) return emptyMaskTexture;
        emptyMaskTexture = GL11C.glGenTextures();
        int active = GlStateManager._getActiveTexture();
        int bound = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, emptyMaskTexture);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.ShortBuffer zero = stack.callocShort(2);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_RG16I, 1, 1, 0, GL30C.GL_RG_INTEGER, GL11C.GL_SHORT, zero);
        }
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL13C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL13C.GL_CLAMP_TO_EDGE);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, bound);
        GlStateManager._activeTexture(active);
        return emptyMaskTexture;
    }

    /** Inserts a preprocessor {@code define} line immediately after the {@code #version} line. */
    static String injectDefine(String source, String define) {
        int nl = source.indexOf('\n');
        return nl < 0 ? source + "\n" + define : source.substring(0, nl + 1) + define + source.substring(nl + 1);
    }

    /** Resolves {@code earthplatform_water} from the mod's namespace without patch masking. */
    static ResourceProvider provider(ResourceProvider resources) {
        return provider(resources, false);
    }

    /**
     * Resolves {@code earthplatform_water} from the mod's namespace, injecting {@link FarShaders#PATCH_MASK} into its vertex
     * and fragment sources only when {@code patchMask} is true; with zoom cubes off the compiled source is identical to
     * disk.
     */
    static ResourceProvider provider(ResourceProvider resources, boolean patchMask) {
        return location -> {
            ResourceLocation target = location.getPath().startsWith("shaders/core/earthplatform_water")
                    ? ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, location.getPath()) : location;
            Optional<Resource> found = resources.getResource(target);
            if (!patchMask || found.isEmpty() || !(location.getPath().endsWith(".vsh") || location.getPath().endsWith(".fsh"))) {
                return found;
            }
            Resource raw = found.get();
            return Optional.of(new Resource(raw.source(), () -> {
                String source;
                try (var in = raw.open()) {
                    source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                return new ByteArrayInputStream(injectDefine(source, FarShaders.PATCH_MASK).getBytes(StandardCharsets.UTF_8));
            }));
        };
    }

    /** Wraps {@link #provider(ResourceProvider)} to inject runtime environment and precise-depth uniforms into the fragment shader. */
    static ResourceProvider runtimeProvider(ResourceProvider resources) {
        return runtimeProvider(resources, false);
    }

    /** Wraps {@link #provider} to also inject runtime environment and precise-depth uniforms into the fragment shader. */
    static ResourceProvider runtimeProvider(ResourceProvider resources, boolean patchMask) {
        ResourceProvider baseProvider = provider(resources, patchMask);
        return location -> {
            Optional<Resource> found = baseProvider.getResource(location);
            if (found.isEmpty() || !location.getPath().endsWith("earthplatform_water.fsh")) return found;
            Resource raw = found.get();
            return Optional.of(new Resource(raw.source(), () -> {
                String source;
                try (var in = raw.open()) {
                    source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                return new ByteArrayInputStream(injectDefine(source, RUNTIME_FSH_HEADER).getBytes(StandardCharsets.UTF_8));
            }));
        };
    }

    /** Loads the shader from the mod's namespace; the String constructor works on both loaders. */
    static ShaderInstance load(ResourceProvider resources) throws IOException {
        return new ShaderInstance(runtimeProvider(resources, ZoomCubes.ENABLED), "earthplatform_water", DefaultVertexFormat.BLOCK);
    }
}

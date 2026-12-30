package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.platform.Loader;
import java.nio.FloatBuffer;
import java.util.Arrays;
import com.google.common.collect.ImmutableSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;

/**
 * Far terrain's own depth buffer under a shader pack, offered to the pack the way Voxy offers its
 * level-of-detail terrain: the pack is compiled with {@code VOXY} defined, reads the depth as
 * {@code vxDepthTexOpaque} and {@code vxDepthTexTrans} with the projection {@code vxProj}, and
 * leaves pixels its own terrain covers to that terrain. Far terrain then keeps its depth in a
 * 32-bit float buffer with a near plane of {@link #NEAR} blocks rather than in the game's 24-bit
 * one whose near plane is 1/20 block, which at a few kilometres can only tell depths about ten
 * blocks apart; screen-space effects such as Photon's shadows marched that coarse depth and drew
 * contour bands across far hillsides.
 *
 * <p>Far water still goes through the pack's own water shader and the game's depth buffer. So
 * that far hills hide the water behind them, {@link #beginWater} gives that draw a scratch depth
 * buffer holding the nearer of the game's depth and the far terrain's with its water floors laid in
 * (in the game's projection),
 * and {@link #endWater} draws the water's surfaces once more into the game's depth, where far
 * terrain's own depth shows them. (In the game's depth a far lake's surface and its bed fall on the
 * same value, so telling where the water drew by comparing the two missed every other row, and
 * Photon then left clouds over far water out on those rows.) Packs judge
 * how deep water is from far terrain's depth, so {@link #beginDeepen} first lays far water's bed
 * in there as its floor, as the pack finds it under its own water up close, and pushes it back
 * at kilometres off, so the game's coarse depth there still puts the surface in front of it.
 *
 * <p>Everything here runs on the render thread; Iris reads it through {@link FarLodIris}.
 */
public final class FarLod {
    /** Off with {@code -Dearthplatform.far.lodDepth=false}: far terrain then shares the game's depth buffer. */
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("earthplatform.far.lodDepth", "true"));
    /** Far terrain's near plane, in blocks; closer far voxels are only ever ones whose cubes are still loading. */
    static final float NEAR = 8.0F;
    private static final int VANILLA_UNIT = 6, SCRATCH_UNIT = 7, MARK_UNIT = 5;

    /** Whether the pack in use was compiled with {@code VOXY} defined by us. */
    private static volatile boolean defined;

    private static int width, height, shadowWidth, shadowHeight;
    private static int depth, framebuffer, clearFramebuffer, depthFramebuffer;
    private static int faces, scratch, waterFramebuffer, restoreFramebuffer, vao;
    /** The scratch depth as it was before the far water drew into it (see {@link #endWater}). */
    private static int before, beforeFramebuffer, beforeWidth, beforeHeight;
    /** Where {@link FarLodShaders#DRAWN_SURFACE} wrote a depth, and the framebuffer it writes that and the depth in; made with {@link #before}. */
    private static int mark, markFramebuffer;
    /** Whether this pass's {@link #endWater} takes the water's depth from what drew, and the depth test to put back then. */
    private static boolean keepDrawn;
    private static int colourDepthFunc;
    /** {@code -Dearthplatform.far.waterDrawnDepth=false} draws Photon's far water depth a second time, as other packs' is. */
    private static final boolean DRAWN_DEPTH = !"false".equals(System.getProperty("earthplatform.far.waterDrawnDepth"));
    private static int shadows, shadowFramebuffer;
    private static final float[] NO_MARK = {0.0F, 0.0F, 0.0F, 0.0F};
    @Nullable private static Program merge, surface, smooth, deepen, sun, drawnSurface, drawnRest;
    /** {@link #drawnSurface} moved with the pack's jitter, and the pipeline it was built for; null where it doesn't build. */
    @Nullable private static Program jitteredSurface;
    @Nullable private static Object jitterPipeline;
    /** The pack moves its water by a jitter, and the depth draw with it doesn't build. */
    private static boolean jitterMissing, jitterWarned;
    /** The water depth pass under way, which {@link #offset} sets the next column's place on. */
    @Nullable private static Program drawing;
    private static boolean failed;
    private static int drawnFrom, gameDepth, waterFrom, waterDepth, previousActive;
    private static final State saved = new State();
    private static final int[] previous2d = new int[8];
    /** The sampler object that was on {@link #MARK_UNIT}, which a pack may keep one on. */
    private static int previousMarkSampler;

    private static final Matrix4f projection = new Matrix4f(), inverse = new Matrix4f(), previous = new Matrix4f(), vanilla = new Matrix4f();
    private static final Matrix4d scratchInverse = new Matrix4d();
    private static final double[] passDepthBounds = new double[2];
    private static double passClearance;
    private static float passFar;
    private static float currentNear = NEAR;
    private static float currentFar;
    /**
     * Each pass of a frame's last projection, for the pack's history (see {@link LevelPasses}): a VR
     * mod draws one pass per eye, and each eye's history is its own one a frame ago, not the other eye's.
     */
    private static final Matrix4f[] history = new Matrix4f[LevelPasses.TRACKED];
    /** The projection {@link #shadows} were drawn with, which the next pass looks them up through. */
    private static final Matrix4f shadowProjection = new Matrix4f();
    private static boolean projected;

    /** How much light far terrain in its own hills' shadow keeps, as a share of its colour. */
    private static final float SHADE = 0.65F;
    /** How much of the sky's light far terrain loses where its own hills close in all round. */
    private static final float OCCLUSION = 0.8F;
    /** Blanket sky-light darkening disabled: per-corner baked AO and depth-validated occlusion preserve bright sunlit plains. */
    private static final float DETAIL = 0.0F;
    private static final Matrix4f modelView = new Matrix4f(), shadowFrame = new Matrix4f(), lastView = new Matrix4f();
    private static final Vector3f sunView = new Vector3f(), sunWorld = new Vector3f(), upView = new Vector3f();
    private static double cameraX, cameraY, cameraZ, lastX, lastY, lastZ;
    /** Whether {@link #shadows} holds last frame's far shadows, which this frame's far terrain reads. */
    private static boolean shadowsReady, sunUp;
    /** Whether the pack was compiled with {@code DISTANT_HORIZONS} for far terrain (see {@link #lodDefine}). */
    private static boolean dh;

    private FarLod() {}

    // The pack's side ---------------------------------------------------------------------------

    /**
     * The define a pack about to be compiled should get for far terrain: {@code VOXY}, or
     * {@code DISTANT_HORIZONS} for a pack with a Distant Horizons terrain program and no Voxy code
     * (see {@link FarDhPack}). Neither when Distant Horizons is installed, as packs give it its own
     * path and refuse both at once. Remembers the answer. Only called by Iris.
     */
    @Nullable public static String lodDefine() {
        // Iris loads its pack before the mod list is up, so ask the loader.
        defined = ENABLED && !Loader.INSTANCE.isModLoaded("distanthorizons");
        dh = defined && FarDhPack.wanted();
        return !defined ? null : dh ? "DISTANT_HORIZONS" : "VOXY";
    }

    /**
     * Minimum Iris render target count ({@code colortex0..31}) needed by Voxy-capable packs such as
     * Complementary r5.10, which requests {@code colortex18} and {@code colortex19} when {@code VOXY}
     * is defined. Matches Iris 1.10.5+.
     */
    static final int MIN_IRIS_RENDER_TARGETS = 32;

    /**
     * Expands Iris's baseline render-target set to at least {@link #MIN_IRIS_RENDER_TARGETS}
     * contiguous indices ({@code 0..31}). Preserves any larger set if a newer Iris or another mod
     * already expanded it.
     */
    @Nullable public static Set<Integer> expandRenderTargets(@Nullable Set<Integer> baseline) {
        if (baseline == null || baseline.size() >= MIN_IRIS_RENDER_TARGETS) return baseline;
        ImmutableSet.Builder<Integer> expanded = ImmutableSet.builder();
        expanded.addAll(baseline);
        for (int i = 0; i < MIN_IRIS_RENDER_TARGETS; i++) expanded.add(i);
        return expanded.build();
    }

    static boolean voxyDefined() { return defined; }

    /** True when the pack was compiled to read far terrain's depth under Distant Horizons' names rather than Voxy's. */
    public static boolean dhDefined() { return dh; }

    /** True while far terrain is drawn with the pack's Distant Horizons terrain program. */
    public static boolean dhActive() {
        if (!dh || !ShaderBlocks.packInUse()) return false;
        FarShaders.PackPatch patch = ShaderBlocks.voxyPatch();
        return patch != null && patch.dh();
    }

    /** Far terrain's depth range and reach in blocks, as a pack reads Distant Horizons' ({@code dhNearPlane}, {@code dhFarPlane}, {@code dhRenderDistance}). */
    public static float dhNearPlane() { return currentNear; }
    public static float dhFarPlane() { return currentFar > 0.0F ? currentFar : FarRenderer.depthFar(); }
    public static int dhRenderDistance() { return (int) FarRenderer.edge(); }

    /** True when far terrain draws into its own depth: a pack with Voxy support or a Distant Horizons program, compiled for it. */
    static boolean active() {
        FarShaders.PackPatch patch = ShaderBlocks.voxyPatch();
        return defined && ShaderBlocks.packInUse() && patch != null && patch.ownDepth();
    }

    /** True when the pack fades and fogs far terrain by {@link #renderDistance} rather than the {@code far} uniform. */
    public static boolean replacesFar() { return active(); }

    /** The depth texture, created on first use; all far (1.0) until far terrain draws into it. */
    static int depthTexture() {
        if (depth == 0) resize(1, 1);
        return depth;
    }

    static Matrix4fc projection() { return projection; }
    static Matrix4fc projectionInverse() { return inverse; }
    static Matrix4fc previousProjection() { return previous; }

    /**
     * Far terrain's reach in chunks, which packs fade it out by: almost to the coarsest level's
     * nearest edge (half the depth range). Not the haze over the lowlands, which a pack such as
     * Photon draws itself, thinning with height, so distant ranges still stand clear of it.
     */
    static int renderDistance() {
        if (ClientCubeWorld.current() == null) return Minecraft.getInstance().options.getEffectiveRenderDistance();
        return (int) Math.ceil(FarRenderer.edge() / 16.0F);
    }

    /** How far out from the camera, in blocks, the game's blocks reach before far terrain takes over. */
    public static float nearReach() {
        return Math.min(io.earthplatform.minecraft.cubic.Cubic.MAX_HORIZONTAL_RADIUS, Minecraft.getInstance().options.getEffectiveRenderDistance()) * 16.0F;
    }

    // Each frame ---------------------------------------------------------------------------------

    /**
     * Clears far terrain's depth each time the level is drawn and keeps it the size of the game's
     * targets: per pass, not per frame, as a VR mod's second eye otherwise drew over the first's depth.
     */
    static void beginPass() {
        projected = false;
        refreshPassDepthRange();
        // With the pack turned off or changed, no far water pass comes to free what Photon's needed.
        if ((jitterPipeline != null || jitteredSurface != null || before != 0) && !drawnDepthWanted()) releaseDrawn();
        if (!defined || depth == 0) return;
        var target = Minecraft.getInstance().getMainRenderTarget();
        if (target.width != width || target.height != height) resize(target.width, target.height);
        int bound = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, clearFramebuffer);
        clear();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, bound);
    }

    /** Latches a conservative altitude-safe depth range before Iris reads per-frame Voxy/DH uniforms. */
    private static void refreshPassDepthRange() {
        passClearance = 0.0;
        passFar = FarRenderer.depthFar();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gameRenderer != null) {
            ClientCubeWorld world = ClientCubeWorld.current();
            if (world != null) {
                var pos = mc.gameRenderer.getMainCamera().getPosition();
                world.far().altitudeDepthRange(pos.x, pos.y, pos.z, passDepthBounds);
                passClearance = passDepthBounds[0];
                passFar = (float) passDepthBounds[1];
            }
        }
        currentNear = NEAR;
        currentFar = passFar;
    }

    /** Dynamic altitude-safe near plane for {@link #project}, keeping {@link #NEAR} as floor. */
    static float nearFor(Matrix4f game, double clearance) {
        if (!Double.isFinite(clearance) || clearance <= NEAR) return NEAR;
        double share = FarPlainDepth.depthShare(game);
        if (!(share > 0.0)) return NEAR;
        return Math.max(NEAR, (float) (FarPlainDepth.SAFETY * clearance * share));
    }

    /** Clears far terrain's depth and face depth to far; its framebuffer must be bound. */
    private static void clear() {
        boolean[] mask = colourMask();
        GL11C.glColorMask(true, true, true, true);
        RenderSystem.depthMask(true);
        GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, new float[] {1.0F});
        GL30C.glClearBufferfv(GL11C.GL_COLOR, 1, new float[] {1.0F, 1.0F, 1.0F, 1.0F});
        colourMask(mask);
    }

    /** Each draw buffer's colour mask, four to a buffer: a pack may have them differ. */
    static boolean[] colourMask() {
        boolean[] masks = new boolean[maxDrawBuffers() * 4];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            for (int buffer = 0; buffer * 4 < masks.length; buffer++) {
                GL30C.glGetBooleani_v(GL11C.GL_COLOR_WRITEMASK, buffer, mask);
                for (int i = 0; i < 4; i++) masks[buffer * 4 + i] = mask.get(i) != 0;
            }
        }
        return masks;
    }

    /** Puts {@link #colourMask()}'s back, each on its own draw buffer. */
    static void colourMask(boolean[] masks) {
        for (int buffer = 0; buffer * 4 < masks.length; buffer++) {
            GL30C.glColorMaski(buffer, masks[buffer * 4], masks[buffer * 4 + 1], masks[buffer * 4 + 2], masks[buffer * 4 + 3]);
        }
    }

    /** Which draw buffers blend: a pack may have them differ too. */
    static boolean[] blending() {
        boolean[] on = new boolean[maxDrawBuffers()];
        for (int buffer = 0; buffer < on.length; buffer++) on[buffer] = GL30C.glIsEnabledi(GL11C.GL_BLEND, buffer);
        return on;
    }

    /** Puts {@link #blending()}'s back, each on its own draw buffer. */
    static void blending(boolean[] on) {
        for (int buffer = 0; buffer < on.length; buffer++) {
            if (on[buffer]) GL30C.glEnablei(GL11C.GL_BLEND, buffer);
            else GL30C.glDisablei(GL11C.GL_BLEND, buffer);
        }
    }

    /** Projects from the game's projection if far terrain hasn't this frame, so the pack always gets a current one. */
    static void projectIfNeeded(Matrix4fc game) {
        if (!projected) project(new Matrix4f(game));
    }

    /** Far terrain's projection for this frame: the game's, with far terrain's own near and far planes. */
    static Matrix4f project(Matrix4f game) {
        return project(game, nearFor(game, passClearance), passFar > 0.0F ? passFar : FarRenderer.depthFar());
    }

    static Matrix4f project(Matrix4f game, float near, float farPlane) {
        vanilla.set(game);
        float safeNear = Math.max(NEAR, near);
        float safeFar = Math.max(Math.max(FarRenderer.depthFar(), farPlane), safeNear * 2.0F);
        currentNear = safeNear;
        currentFar = safeFar;
        Matrix4f remade = FarPlainDepth.projection(game, safeNear, safeFar);
        if (remade != null) {
            projection.set(remade);
        } else {
            double a = ((double) safeFar + safeNear) / ((double) safeNear - safeFar);
            double b = 2.0 * safeFar * safeNear / ((double) safeNear - safeFar);
            projection.set(game).m22((float) a).m32((float) b);
        }
        inverse.set(scratchInverse.set(projection).invert());
        Matrix4f last = history[LevelPasses.inFrame()];
        if (!projected) {
            // A zero "previous" projection would reproject the pack's history to NaN, which never clears.
            previous.set(last != null ? last : projection);
            projected = true;
        }
        if (last == null) history[LevelPasses.inFrame()] = new Matrix4f(projection);
        else last.set(projection);
        return new Matrix4f(projection);
    }

    /**
     * Points far terrain's draw at the pack's terrain targets and at far terrain's own depth,
     * after the pack's terrain program has bound its buffers. The game's depth is bound on a unit
     * the far shader reads, so far terrain stays behind whatever the game drew.
     */
    static void beginDraw(Matrix4fc view, double x, double y, double z, @Nullable FarShaders.PackPatch patch, List<Integer> voxyBuffers) {
        var target = Minecraft.getInstance().getMainRenderTarget();
        if (depth == 0 || target.width != width || target.height != height) resize(target.width, target.height);
        drawnFrom = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int colour = attached(GL11C.glGetInteger(GL20C.GL_DRAW_BUFFER0));
        gameDepth = attached(GL30C.GL_DEPTH_ATTACHMENT);
        packTargets = dhActive() ? FarDhPack.targets() : null;
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, framebuffer);
        dhDraw = packTargets != null;
        faceLocation = patch == null ? 1 : patch.faceDepthLocation();
        if (dhDraw) {
            dhBlend = blending();
            GL11C.glDisable(GL11C.GL_BLEND);
        } else if (voxyBuffers.size() > 1 && faceLocation >= voxyBuffers.size()
                && faceLocation < maxDrawBuffers() && voxyBuffers.size() < maxColorAttachments()) {
            int[] textures = FarLodIris.voxyTargets(voxyBuffers, width, height);
            if (textures != null && textures[0] == colour) packTargets = textures;
        }
        if (packTargets == null) {
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, colour, 0);
        } else {
            for (int i = 0; i < packTargets.length; i++) {
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, packAttachment(i), GL11C.GL_TEXTURE_2D, packTargets[i], 0);
            }
        }
        GL20C.glDrawBuffers(targets(true, true));
        previousActive = GlStateManager._getActiveTexture();
        bind(VANILLA_UNIT, gameDepth);
        bind(SCRATCH_UNIT, shadows);
        GlStateManager._activeTexture(previousActive);
        // Last frame's shadows are looked up from where this frame's camera now stands.
        shadowFrame.set(shadowProjection).mul(lastView).translate((float) (x - lastX), (float) (y - lastY), (float) (z - lastZ));
        modelView.set(view);
        cameraX = x;
        cameraY = y;
        cameraZ = z;
        sun();
    }

    /** The far terrain shader's uniforms for its sun shadows; {@code location} finds one in the bound program. */
    static void shadowUniforms(ToIntFunction<String> location) {
        GL20C.glUniform1i(location.applyAsInt("earth_SunShadows"), SCRATCH_UNIT);
        GL20C.glUniform1f(location.applyAsInt("earth_ShadowShade"), shadowsReady && sunUp ? 1.0F - SHADE : 0.0F);
        GL20C.glUniform1f(location.applyAsInt("earth_Occlusion"), shadowsReady ? OCCLUSION : 0.0F);
        GL20C.glUniform1f(location.applyAsInt("earth_Detail"), DETAIL);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GL20C.glUniformMatrix4fv(location.applyAsInt("earth_ShadowFrame"), false, shadowFrame.get(stack.mallocFloat(16)));
        }
    }

    /** The sun's direction this frame, as the pack places it (its sun path tilt included). */
    private static void sun() {
        var level = Minecraft.getInstance().level;
        if (level == null) { sunUp = false; return; }
        float day = level.getTimeOfDay(Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false));
        float tilt = ShaderBlocks.IRIS ? FarLodIris.sunPathRotation() : 0.0F;
        // The sky turns about the east-west axis; a pack can tilt that path about the north-south one.
        sunWorld.set(0.0F, 1.0F, 0.0F).rotateX((float) Math.toRadians(day * 360.0F))
                .rotateZ((float) Math.toRadians(tilt)).rotateY((float) Math.toRadians(-90.0F));
        sunUp = sunWorld.y > 0.02F;
        modelView.transformDirection(sunWorld, sunView).normalize();
        modelView.transformDirection(upView.set(0.0F, 1.0F, 0.0F)).normalize();
    }

    static int vanillaUnit() { return VANILLA_UNIT; }

    /** The faces' own depth the depth pre-pass leaves (see {@link #beginPrepass}), and its size. */
    static int facesTexture() { return faces; }
    static int width() { return width; }
    static int height() { return height; }

    private static int maxDrawBuffers, maxColorAttachments, faceLocation;
    /** Color textures for the pack's fragment outputs on this draw, or null for the original first target. */
    @Nullable private static int[] packTargets;
    private static boolean dhDraw;
    /** The pack's blending, for each draw buffer, while its Distant Horizons program draws without any. */
    private static boolean[] dhBlend;

    /** Attachment 1 is held for far terrain's face depth, whichever output writes it. */
    private static int packAttachment(int output) {
        return output == 0 ? GL30C.GL_COLOR_ATTACHMENT0 : GL30C.GL_COLOR_ATTACHMENT1 + output;
    }

    private static int maxDrawBuffers() {
        if (maxDrawBuffers == 0) maxDrawBuffers = Math.max(2, GL11C.glGetInteger(GL20C.GL_MAX_DRAW_BUFFERS));
        return maxDrawBuffers;
    }

    private static int maxColorAttachments() {
        if (maxColorAttachments == 0) maxColorAttachments = GL11C.glGetInteger(GL30C.GL_MAX_COLOR_ATTACHMENTS);
        return maxColorAttachments;
    }

    /**
     * Whether a pack's Distant Horizons program with this many outputs can be drawn: each needs a
     * draw buffer and an attachment, and far terrain's faces' depth one more of each.
     */
    static boolean dhFits(int outputs) {
        return outputs + 1 <= Math.min(maxDrawBuffers(), maxColorAttachments());
    }

    private static int[] targets(boolean colour, boolean faces) {
        return drawBuffers(packTargets == null ? 1 : packTargets.length, faceLocation, maxDrawBuffers(), colour, faces);
    }

    /** Maps fragment output locations to the attached pack colors and face depth for this pass. */
    static int[] drawBuffers(int packOutputs, int faceLocation, int limit, boolean colour, boolean faces) {
        int face = Math.min(faceLocation, limit - 1);
        int[] buffers = new int[Math.min(Math.max(packOutputs, face + 1), limit)];
        Arrays.fill(buffers, GL11C.GL_NONE);
        if (colour) for (int i = 0; i < packOutputs && i < buffers.length; i++) buffers[i] = packAttachment(i);
        if (faces) buffers[face] = GL30C.GL_COLOR_ATTACHMENT1;
        return buffers;
    }

    // Depth pre-pass (see FarGpu#DEPTH_PREPASS) -------------------------------------------------

    @Nullable private static Program faceDepth;
    private static boolean faceDepthFailed;

    /** Whether the copy the shading pass after a depth pre-pass needs builds. */
    static boolean prepassReady() {
        if (faceDepth != null) return true;
        if (faceDepthFailed) return false;
        try {
            faceDepth = Program.link(FarLodShaders.FULL_SCREEN, FarLodShaders.FACE_DEPTH, "far terrain face depth copy");
            return true;
        } catch (IllegalStateException failure) {
            faceDepthFailed = true;
            EarthPlatformMod.LOGGER.warn("Far terrain's depth pre-pass can't copy its depth; far terrain draws in one pass", failure);
            return false;
        }
    }

    /** After {@link #beginDraw}: the pre-pass writes far terrain's depth and faces' depth, but no colour. */
    static void beginPrepass() {
        GL20C.glDrawBuffers(targets(false, true));
    }

    /**
     * After the pre-pass: copies the faces' own depth it left into the scratch depth buffer and
     * puts that in place of far terrain's depth for the shading pass, which tests against it and
     * writes only colour. {@link #endShade} puts far terrain's depth back.
     */
    static void beginShade() {
        int program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        boolean depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        int depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        boolean depthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        int active = GlStateManager._getActiveTexture();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, waterFramebuffer);
        GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(GL11C.GL_ALWAYS);
        GL11C.glDepthMask(true);
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + SCRATCH_UNIT);
        int held = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, faces);
        GL20C.glUseProgram(faceDepth.id);
        long timer = FarGpuTimers.begin("far face depth copy");
        try { fullScreen(); } finally { FarGpuTimers.end(timer); }
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, held);
        GlStateManager._activeTexture(active);
        GL20C.glUseProgram(program);
        if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(depthFunc);
        GL11C.glDepthMask(depthMask);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, framebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, scratch, 0);
        GL20C.glDrawBuffers(targets(true, false));
    }

    /** After the shading pass: far terrain's own depth and both targets back, as {@link #beginDraw} left them. */
    static void endShade() {
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        GL20C.glDrawBuffers(targets(true, true));
    }

    static void endDraw() {
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, framebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
        if (packTargets != null) {
            for (int i = 1; i < packTargets.length; i++) {
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, packAttachment(i), GL11C.GL_TEXTURE_2D, 0, 0);
            }
        }
        if (dhDraw) blending(dhBlend);
        packTargets = null;
        unbind(SCRATCH_UNIT);
        unbind(VANILLA_UNIT);
        try {
            smooth();
            // A pack's Distant Horizons program takes no shadows from far terrain's own pass; it shades far terrain itself.
            if (dhDraw) shadowsReady = false;
            else shadows();
        } finally {
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawnFrom);
            GlStateManager._activeTexture(previousActive);
        }
    }

    /**
     * Far terrain's shadows from its own hills, for the next frame's far terrain to darken by: from
     * each far pixel, steps towards the sun through far terrain's depth, out to kilometres. Packs'
     * own screen-space shadows only look a few blocks deep, which at the game's coarse depth caught
     * far walls by chance (as stripes) and at this fine one catches almost nothing.
     */
    private static void shadows() {
        lastView.set(modelView);
        shadowProjection.set(projection);
        lastX = cameraX;
        lastY = cameraY;
        lastZ = cameraZ;
        if (!programs()) { shadowsReady = false; return; }
        saved.save();
        boolean[] mask = colourMask();
        int vp0, vp1, vp2, vp3;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var vp = stack.mallocInt(4);
            GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, vp);
            vp0 = vp.get(0); vp1 = vp.get(1); vp2 = vp.get(2); vp3 = vp.get(3);
        }
        // Blending is per draw buffer, and a pack may differ between them: only buffer 0's is read, changed and put back.
        boolean blend = GL30C.glIsEnabledi(GL11C.GL_BLEND, 0), vanillaBound = false;
        try {
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, shadowFramebuffer);
            GL11C.glViewport(0, 0, shadowWidth, shadowHeight);
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glColorMask(true, true, true, true);
            GL30C.glDisablei(GL11C.GL_BLEND, 0);
            bind(VANILLA_UNIT, depth);
            vanillaBound = true;
            GL20C.glUseProgram(sun.id);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer matrix = stack.mallocFloat(16);
                if (sun.projection >= 0) GL20C.glUniformMatrix4fv(sun.projection, false, projection.get(matrix));
                if (sun.inverse >= 0) GL20C.glUniformMatrix4fv(sun.inverse, false, inverse.get(matrix));
            }
            if (sun.nearFar >= 0) GL20C.glUniform2f(sun.nearFar, currentNear, dhFarPlane());
            if (sun.sun >= 0) GL20C.glUniform3f(sun.sun, sunView.x, sunView.y, sunView.z);
            if (sun.sunUp >= 0) GL20C.glUniform1i(sun.sunUp, sunUp ? 1 : 0);
            if (sun.up >= 0) GL20C.glUniform3f(sun.up, upView.x, upView.y, upView.z);
            if (sun.focal >= 0) GL20C.glUniform2f(sun.focal, projection.m00() * 0.5F * width, projection.m11() * 0.5F * height);
            long timer = FarGpuTimers.begin("sun+occlusion");
            try { fullScreen(); } finally { FarGpuTimers.end(timer); }
        } finally {
            // Whatever throws, the pack gets its state back.
            GL11C.glViewport(vp0, vp1, vp2, vp3);
            if (vanillaBound) unbind(VANILLA_UNIT);
            if (blend) GL30C.glEnablei(GL11C.GL_BLEND, 0);
            colourMask(mask);
            saved.restore();
        }
        shadowsReady = true;
    }

    /**
     * Blurs far terrain's depth a few pixels each way, across voxel steps but not across real
     * edges (where depth jumps by more than a few percent), so a pack's screen-space shadows
     * march over a hillside rather than a staircase whose every step shades the next.
     */
    private static void smooth() {
        if (!programs()) return;
        int program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        boolean depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        int depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        boolean depthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(GL11C.GL_ALWAYS);
        GL11C.glDepthMask(true);
        GL20C.glUseProgram(smooth.id);
        if (smooth.nearFar >= 0) GL20C.glUniform2f(smooth.nearFar, currentNear, dhFarPlane());
        if (smooth.focal >= 0) GL20C.glUniform1f(smooth.focal, projection.m11() * 0.5F * height);
        if (smooth.nearReach >= 0) GL20C.glUniform1f(smooth.nearReach, nearReach());
        for (int pass = 0; pass < 2; pass++) {
            int from = pass == 0 ? depth : scratch;
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, pass == 0 ? waterFramebuffer : depthFramebuffer);
            bind(VANILLA_UNIT, from);
            if (smooth.step >= 0) GL20C.glUniform2i(smooth.step, pass == 0 ? 1 : 0, pass == 0 ? 0 : 1);
            long timer = FarGpuTimers.begin(pass == 0 ? "depth smooth x" : "depth smooth y");
            try { fullScreen(); } finally { FarGpuTimers.end(timer); }
            unbind(VANILLA_UNIT);
        }
        GL20C.glUseProgram(program);
        if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(depthFunc);
        GL11C.glDepthMask(depthMask);
    }

    /**
     * After far terrain and before the pack lights it, sets up drawing far water's surfaces into
     * far terrain's depth as a floor: the bed under them, or a few depth steps of the game's
     * projection behind them where that lies nearer. A pack measures water's depth from this
     * buffer, so far water reads as deep as the same water does up close. (A least depth of 24
     * blocks once kept shallow far rivers dark, but then a shallow sea seen from above was a dark
     * ring around the blocks' lighter disk.) The caller draws the water, setting {@link #offset}
     * per column, then calls {@link #endDeepen}.
     */
    static boolean beginDeepen(Matrix4fc modelView) {
        if (!programs()) return false;
        saved.save();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, depthFramebuffer);
        GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(GL11C.GL_ALWAYS);
        GL11C.glDepthMask(true);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        bind(VANILLA_UNIT, gameDepth);
        float steps = depthSteps(gameDepth);
        bind(SCRATCH_UNIT, faces);
        GL20C.glUseProgram(deepen.id);
        drawing = deepen;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer matrix = stack.mallocFloat(16);
            if (deepen.modelView >= 0) GL20C.glUniformMatrix4fv(deepen.modelView, false, modelView.get(matrix));
            if (deepen.projection >= 0) GL20C.glUniformMatrix4fv(deepen.projection, false, projection.get(matrix));
            if (deepen.game >= 0) GL20C.glUniformMatrix4fv(deepen.game, false, vanilla.get(matrix));
        }
        if (deepen.gameSteps >= 0) GL20C.glUniform1f(deepen.gameSteps, steps);
        if (deepen.gameNear >= 0) GL20C.glUniform1f(deepen.gameNear, vanilla.m32() / (vanilla.m22() - 1.0F));
        if (deepen.nearFar >= 0) GL20C.glUniform2f(deepen.nearFar, currentNear, dhFarPlane());
        if (deepen.gameDepthShift >= 0) {
            double[] gameLin = FarPlainDepth.depthLinear(vanilla);
            if (gameLin != null) GL20C.glUniform2f(deepen.gameDepthShift, (float) (1.0 + gameLin[0]), (float) gameLin[1]);
            else GL20C.glUniform2f(deepen.gameDepthShift, 0.0F, 0.0F);
        }
        return true;
    }

    /** Where the next column's water sits relative to the camera, for the water depth pass under way. */
    static void offset(float x, float y, float z) {
        if (drawing.offset >= 0) GL20C.glUniform3f(drawing.offset, x, y, z);
    }

    static void endDeepen() {
        unbind(SCRATCH_UNIT);
        unbind(VANILLA_UNIT);
        saved.restore();
    }

    /**
     * Before far water: after the pack's water program has bound its buffers, swaps their depth for
     * a scratch buffer holding the nearer of the game's depth and far terrain's. Returns false (and
     * changes nothing) when that can't be set up, and the water then draws as before.
     */
    static boolean beginWater() {
        keepDrawn = false;
        boolean drawnDepth = drawnDepthWanted();
        if (!programs()) return false;
        if (drawnDepth) jitterProgram();
        else releaseDrawn();
        waterFrom = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        waterDepth = attached(GL30C.GL_DEPTH_ATTACHMENT);
        if (waterFrom == 0 || waterDepth == 0) return false;
        int program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        previousActive = GlStateManager._getActiveTexture();
        boolean depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        int depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        boolean depthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);

        // Scratch depth = min(game depth, far terrain's depth seen through the game's projection).
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, waterFramebuffer);
        GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(GL11C.GL_ALWAYS);
        GL11C.glDepthMask(true);
        bind(VANILLA_UNIT, waterDepth);
        waterSteps = depthSteps(waterDepth);
        // Far terrain's depth with the water floors laid in, so far water always lies in front.
        bind(SCRATCH_UNIT, depth);
        GL20C.glUseProgram(merge.id);
        merge.matrices();
        long timer = FarGpuTimers.begin("water depth merge");
        try { fullScreen(); } finally { FarGpuTimers.end(timer); }
        keepDrawn = drawnDepth;
        if (keepDrawn) {
            beforeTexture();
            int read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, waterFramebuffer);
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, beforeFramebuffer);
            GL30C.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
        }

        // The pack's water then tests and writes that instead of the game's depth.
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, waterFrom);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, scratch, 0);
        GL20C.glUseProgram(program);
        unbind(SCRATCH_UNIT);
        unbind(VANILLA_UNIT);
        GlStateManager._activeTexture(previousActive);
        if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        // Where the water drew is where the depth changed, so it must only pass where it comes strictly nearer.
        colourDepthFunc = depthFunc;
        GL11C.glDepthFunc(keepDrawn ? GL11C.GL_LESS : depthFunc);
        GL11C.glDepthMask(depthMask);
        return true;
    }

    /**
     * After far water: gives the pack its depth buffer back, then has {@code water} draw the far
     * water once more (setting {@link #offset} per column) into it where far terrain shows it, so
     * the pack finds the water's surface in front of what lies behind it.
     *
     * <p>Under Photon the depth goes in instead for the pixels the water's colour drew, all of them
     * and no others. Photon puts clouds over a pixel after the water only where it finds the
     * water's depth. The colour test, in the game's depth, is some steps coarse (30 blocks each at
     * 5 km), so it drew along shores and narrow rivers where the second draw, within two blocks of
     * far terrain and without the pack's jitter, did not: dark lines over the clouds. So {@code
     * water} draws there against what the colour draw changed ({@link FarLodShaders#DRAWN_SURFACE}),
     * tested against the game's depth, and marks what it writes in {@link #mark}. What it did not
     * mark takes the colour draw's depth, moved back ({@link FarLodShaders#DRAWN_REST}). So neither
     * comes over the other, and neither over a block in front of the water.
     */
    static void endWater(Matrix4fc modelView, Runnable water) {
        if (keepDrawn) GL11C.glDepthFunc(colourDepthFunc);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, waterFrom);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, waterDepth, 0);
        saved.save();
        boolean[] colourMask = colourMask();

        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, restoreFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, waterDepth, 0);
        GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(GL11C.GL_LESS);
        GL11C.glDepthMask(true);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glColorMask(false, false, false, false);
        // The mark is written as it is, whatever the pack's water blends.
        boolean blend = GL30C.glIsEnabledi(GL11C.GL_BLEND, 0);
        boolean vanillaBound = false, scratchBound = false, markBound = false;
        try {
            if (keepDrawn) {
                bind(VANILLA_UNIT, scratch);
                vanillaBound = true;
                bind(SCRATCH_UNIT, before);
                scratchBound = true;
                bind(MARK_UNIT, mark);
                markBound = true;
                GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, markFramebuffer);
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, waterDepth, 0);
                GL30C.glColorMaski(0, true, true, true, true);
                GL30C.glDisablei(GL11C.GL_BLEND, 0);
                GL30C.glClearBufferfv(GL11C.GL_COLOR, 0, NO_MARK);
                // Without the jitter it needs, the draw could put the water nearer than it is: nothing is then marked.
                if (!jitterMissing) surfaceDepth(jitteredSurface != null ? jitteredSurface : drawnSurface, modelView, water);
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, 0, 0);
                GL30C.glColorMaski(0, false, false, false, false);
                // The mark is read from here on, from a framebuffer without it.
                GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, restoreFramebuffer);
                GL20C.glUseProgram(drawnRest.id);
                GL20C.glUniform1f(drawnRest.gameSteps, waterSteps);
                fullScreen();
            } else {
                bind(SCRATCH_UNIT, depth);
                scratchBound = true;
                surfaceDepth(surface, modelView, water);
            }
        } finally {
            // The depth test and the rest go back even when the water's draw throws.
            if (keepDrawn) {
                GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, markFramebuffer);
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, 0, 0);
                GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, restoreFramebuffer);
                if (blend) GL30C.glEnablei(GL11C.GL_BLEND, 0);
            }
            if (markBound) unbind(MARK_UNIT);
            if (vanillaBound) unbind(VANILLA_UNIT);
            if (scratchBound) unbind(SCRATCH_UNIT);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, 0, 0);
            saved.restore();
            colourMask(colourMask);
        }
    }

    /** The far water drawn once more, its depth only, with {@code program}, whose textures are bound. */
    private static void surfaceDepth(Program program, Matrix4fc modelView, Runnable water) {
        GL20C.glUseProgram(program.id);
        drawing = program;
        if (program.irisUniforms != null) program.irisUniforms.apply();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer matrix = stack.mallocFloat(16);
            if (program.modelView >= 0) GL20C.glUniformMatrix4fv(program.modelView, false, modelView.get(matrix));
            if (program.projection >= 0) GL20C.glUniformMatrix4fv(program.projection, false, vanilla.get(matrix));
            if (program.game >= 0) GL20C.glUniformMatrix4fv(program.game, false, vanilla.get(matrix));
        }
        if (program.gameSteps >= 0) GL20C.glUniform1f(program.gameSteps, waterSteps);
        if (program.nearFar >= 0) GL20C.glUniform2f(program.nearFar, currentNear, dhFarPlane());
        long timer = FarGpuTimers.begin("water depth restore");
        try { water.run(); } finally {
            FarGpuTimers.end(timer);
            if (program.irisUniforms != null) program.irisUniforms.done();
        }
    }

    /**
     * Builds {@link #jitteredSurface} for the pack's pipeline, with the jitter far terrain moves
     * by (see {@link FarGpu}). A pack with no jitter draws with the plain program.
     */
    private static void jitterProgram() {
        Object pipeline = FarIrisUniforms.pipeline();
        if (pipeline != null && pipeline == jitterPipeline) return;
        jitterPipeline = pipeline;
        if (jitteredSurface != null) jitteredSurface.close();
        jitteredSurface = null;
        jitterMissing = false;
        FarShaders.PackPatch patch = ShaderBlocks.voxyPatch();
        // A Distant Horizons patch names no jitter, yet the pack's own vertex shader may move its water by one.
        if (patch == null || patch.taaOffset() == null && !patch.dh()) return;
        String jitter = FarIrisUniforms.jitter(patch.taaOffset());
        jitterMissing = true;
        Program built = null;
        IllegalStateException failure = null;
        if (jitter != null) try {
            built = Program.link(FarLodShaders.jittered(jitter), FarLodShaders.DRAWN_SURFACE, "far water drawn surface depth");
            built.irisUniforms = FarIrisUniforms.create(built.id, "far water drawn surface depth", false);
        } catch (IllegalStateException thrown) {
            failure = thrown;
        }
        if (built != null && built.irisUniforms != null) {
            jitteredSurface = built;
            jitterMissing = false;
            return;
        }
        if (built != null) built.close();
        if (!jitterWarned) EarthPlatformMod.LOGGER.warn("The shader pack's TAA jitter can't go into far water's depth draw; far water takes its colour draw's depth, moved back", failure);
        jitterWarned = true;
    }

    private static boolean drawnDepthWanted() {
        return DRAWN_DEPTH && ShaderBlocks.IRIS && ShaderBlocks.packInUse() && FarLodIris.photon();
    }

    /** Frees what only Photon's far water depth needs, and lets go of its pipeline. */
    private static void releaseDrawn() {
        if (jitteredSurface != null) jitteredSurface.close();
        jitteredSurface = null;
        drawing = null;
        jitterPipeline = null;
        jitterMissing = false;
        if (before != 0) GlStateManager._deleteTexture(before);
        if (beforeFramebuffer != 0) GlStateManager._glDeleteFramebuffers(beforeFramebuffer);
        if (mark != 0) GlStateManager._deleteTexture(mark);
        if (markFramebuffer != 0) GlStateManager._glDeleteFramebuffers(markFramebuffer);
        before = beforeFramebuffer = beforeWidth = beforeHeight = mark = markFramebuffer = 0;
    }

    /** {@link #before}, {@link #mark} and their framebuffers at the targets' size, made only once a pass needs them. */
    private static void beforeTexture() {
        if (before != 0 && beforeWidth == width && beforeHeight == height) return;
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        int bound2d = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        if (before == 0) before = GL11C.glGenTextures();
        storage(before, GL30C.GL_DEPTH_COMPONENT32F, GL11C.GL_DEPTH_COMPONENT, width, height);
        if (mark == 0) mark = GL11C.glGenTextures();
        storage(mark, GL30C.GL_R8, GL30C.GL_RED, width, height);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, bound2d);
        GlStateManager._activeTexture(active);
        int draw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING), read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        if (beforeFramebuffer == 0) beforeFramebuffer = GL30C.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, beforeFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, before, 0);
        GL20C.glDrawBuffers(GL11C.GL_NONE);
        // Depth only: a strict driver below 4.1 calls it incomplete while it names a colour to read.
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, beforeFramebuffer);
        GL11C.glReadBuffer(GL11C.GL_NONE);
        if (markFramebuffer == 0) markFramebuffer = GL30C.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, markFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, mark, 0);
        GL20C.glDrawBuffers(GL30C.GL_COLOR_ATTACHMENT0);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, markFramebuffer);
        GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, draw);
        beforeWidth = width;
        beforeHeight = height;
    }

    // GL -----------------------------------------------------------------------------------------

    private static int stepsOf = -1;
    private static float stepsFound, waterSteps;

    /**
     * How many steps a fixed-point depth texture splits 0 to 1 into, or 0 for a float one, which
     * keeps a written depth as it is. Asked of the texture bound on the active unit.
     */
    private static float depthSteps(int texture) {
        if (texture != stepsOf) {
            stepsOf = texture;
            int type = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_TEXTURE_DEPTH_TYPE);
            int bits = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL14C.GL_TEXTURE_DEPTH_SIZE);
            stepsFound = type == GL30C.GL_UNSIGNED_NORMALIZED && bits > 0 && bits <= 24 ? (float) ((1 << bits) - 1) : 0.0F;
        }
        return stepsFound;
    }

    private static int attached(int attachment) {
        if (attachment == GL11C.GL_NONE) return 0;
        int type = GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (type != GL11C.GL_TEXTURE) return 0;
        return GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
    }

    private static void bind(int unit, int texture) {
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
        previous2d[unit] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
        if (ShaderBlocks.IRIS) {
            if (unit == MARK_UNIT) previousMarkSampler = GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING);
            FarLodIris.unbindSampler(unit);
        }
    }

    private static void unbind(int unit) {
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, previous2d[unit]);
        if (ShaderBlocks.IRIS && unit == MARK_UNIT) FarLodIris.bindSampler(unit, previousMarkSampler);
    }

    private static void resize(int newWidth, int newHeight) {
        RenderSystem.assertOnRenderThread();
        width = newWidth;
        height = newHeight;
        shadowWidth = Math.max(1, newWidth / 2);
        shadowHeight = Math.max(1, newHeight / 2);
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        int bound2d = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        if (depth == 0) depth = GL11C.glGenTextures();
        if (scratch == 0) scratch = GL11C.glGenTextures();
        if (faces == 0) faces = GL11C.glGenTextures();
        if (shadows == 0) shadows = GL11C.glGenTextures();
        storage(depth, GL30C.GL_DEPTH_COMPONENT32F, GL11C.GL_DEPTH_COMPONENT, width, height);
        storage(scratch, GL30C.GL_DEPTH_COMPONENT32F, GL11C.GL_DEPTH_COMPONENT, width, height);
        storage(faces, GL30C.GL_R32F, GL30C.GL_RED, width, height);
        storage(shadows, GL11C.GL_RGBA8, GL11C.GL_RGBA, shadowWidth, shadowHeight);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        shadowsReady = false;
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, bound2d);
        GlStateManager._activeTexture(active);

        int bound = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        if (framebuffer == 0) framebuffer = GL30C.glGenFramebuffers();
        if (clearFramebuffer == 0) clearFramebuffer = GL30C.glGenFramebuffers();
        if (depthFramebuffer == 0) depthFramebuffer = GL30C.glGenFramebuffers();
        if (waterFramebuffer == 0) waterFramebuffer = GL30C.glGenFramebuffers();
        if (restoreFramebuffer == 0) restoreFramebuffer = GL30C.glGenFramebuffers();
        if (shadowFramebuffer == 0) shadowFramebuffer = GL30C.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, shadowFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, shadows, 0);
        GL20C.glDrawBuffers(GL30C.GL_COLOR_ATTACHMENT0);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, framebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, faces, 0);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, clearFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, faces, 0);
        GL20C.glDrawBuffers(new int[] {GL11C.GL_NONE, GL30C.GL_COLOR_ATTACHMENT1});
        clear();
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, depthFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        GL20C.glDrawBuffers(GL11C.GL_NONE);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, depthFramebuffer);
        GL11C.glReadBuffer(GL11C.GL_NONE);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, waterFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, scratch, 0);
        GL20C.glDrawBuffers(GL11C.GL_NONE);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, waterFramebuffer);
        GL11C.glReadBuffer(GL11C.GL_NONE);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, restoreFramebuffer);
        GL20C.glDrawBuffers(GL11C.GL_NONE);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, restoreFramebuffer);
        GL11C.glReadBuffer(GL11C.GL_NONE);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, bound);
    }

    /** Releases all GL framebuffers, textures, VAO and programs owned by {@link FarLod}. */
    static void close() {
        if (framebuffer != 0) { GL30C.glDeleteFramebuffers(framebuffer); framebuffer = 0; }
        if (clearFramebuffer != 0) { GL30C.glDeleteFramebuffers(clearFramebuffer); clearFramebuffer = 0; }
        if (depthFramebuffer != 0) { GL30C.glDeleteFramebuffers(depthFramebuffer); depthFramebuffer = 0; }
        if (waterFramebuffer != 0) { GL30C.glDeleteFramebuffers(waterFramebuffer); waterFramebuffer = 0; }
        if (restoreFramebuffer != 0) { GL30C.glDeleteFramebuffers(restoreFramebuffer); restoreFramebuffer = 0; }
        if (shadowFramebuffer != 0) { GL30C.glDeleteFramebuffers(shadowFramebuffer); shadowFramebuffer = 0; }
        if (depth != 0) { GL11C.glDeleteTextures(depth); depth = 0; }
        if (scratch != 0) { GL11C.glDeleteTextures(scratch); scratch = 0; }
        if (faces != 0) { GL11C.glDeleteTextures(faces); faces = 0; }
        if (shadows != 0) { GL11C.glDeleteTextures(shadows); shadows = 0; }
        if (vao != 0) { GL30C.glDeleteVertexArrays(vao); vao = 0; }
        if (merge != null) { merge.close(); merge = null; }
        if (surface != null) { surface.close(); surface = null; }
        if (smooth != null) { smooth.close(); smooth = null; }
        if (deepen != null) { deepen.close(); deepen = null; }
        if (sun != null) { sun.close(); sun = null; }
        if (drawnSurface != null) { drawnSurface.close(); drawnSurface = null; }
        if (drawnRest != null) { drawnRest.close(); drawnRest = null; }
        releaseDrawn();
        jitterWarned = false;
        keepDrawn = false;
        maxDrawBuffers = 0;
        if (faceDepth != null) { faceDepth.close(); faceDepth = null; }
        drawing = null;
        width = height = shadowWidth = shadowHeight = 0;
        shadowsReady = false;
        stepsOf = -1;
        failed = false;
        faceDepthFailed = false;
    }

    private static void storage(int texture, int format, int pixelFormat, int w, int h) {
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
        if (format == GL11C.GL_RGBA8) {
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, format, w, h, 0, pixelFormat, GL11C.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        } else {
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, format, w, h, 0, pixelFormat, GL11C.GL_FLOAT, (FloatBuffer) null);
        }
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL13C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL13C.GL_CLAMP_TO_EDGE);
        if (pixelFormat == GL11C.GL_DEPTH_COMPONENT) GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, GL11C.GL_NONE);
    }

    private static void fullScreen() {
        int boundVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        if (vao == 0) vao = GL30C.glGenVertexArrays();
        GL30C.glBindVertexArray(vao);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
        GL30C.glBindVertexArray(boundVao);
    }

    private static boolean programs() {
        if (merge != null) return true;
        if (failed) return false;
        // All or none: with the first kept and a later one failed, the test above passed on the next frame
        // and the passes used the programs that were never made, ending the game as soon as a shader pack was on.
        Program[] linked = new Program[7];
        try {
            linked[0] = Program.link(FarLodShaders.FULL_SCREEN, FarLodShaders.MERGE, "far water depth");
            linked[1] = Program.link(FarLodShaders.DEEPEN_VERTEX, FarLodShaders.SURFACE, "far water surface depth");
            linked[2] = Program.link(FarLodShaders.FULL_SCREEN, FarLodShaders.SMOOTH, "far terrain depth smoothing");
            linked[3] = Program.link(FarLodShaders.DEEPEN_VERTEX, FarLodShaders.DEEPEN, "far water depth floor");
            linked[4] = Program.link(FarLodShaders.FULL_SCREEN, FarLodShaders.SUN, "far terrain sun shadows");
            linked[5] = Program.link(FarLodShaders.DEEPEN_VERTEX, FarLodShaders.DRAWN_SURFACE, "far water drawn surface depth");
            linked[6] = Program.link(FarLodShaders.FULL_SCREEN, FarLodShaders.DRAWN_REST, "far water drawn rest depth");
            surface = linked[1];
            drawnSurface = linked[5];
            drawnRest = linked[6];
            smooth = linked[2];
            deepen = linked[3];
            sun = linked[4];
            merge = linked[0];
            return true;
        } catch (IllegalStateException failure) {
            for (Program each : linked) if (each != null) each.close();
            failed = true;
            EarthPlatformMod.LOGGER.error("Far water can't be hidden behind far terrain under shaders; far water may show through far hills", failure);
            return false;
        }
    }

    /** The GL state a pass here changes, kept to put back afterwards. */
    private static final class State {
        private int program, framebuffer, active, depthFunc;
        private boolean depthTest, depthMask, cull;

        void save() {
            program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
            framebuffer = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
            active = GlStateManager._getActiveTexture();
            depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
            depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
            depthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
            cull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        }

        void restore() {
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, framebuffer);
            GL20C.glUseProgram(program);
            GlStateManager._activeTexture(active);
            if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthFunc(depthFunc);
            GL11C.glDepthMask(depthMask);
            if (cull) GL11C.glEnable(GL11C.GL_CULL_FACE); else GL11C.glDisable(GL11C.GL_CULL_FACE);
        }
    }

    /** A full-screen or water-depth program with all uniform locations cached once at link time. */
    private static final class Program {
        final int id;
        final int inverse, game, offset;
        final int modelView, projection, gameSteps, gameNear, gameDepthShift, depthShift, nearFar;
        final int focal, nearReach, step, sun, sunUp, up;
        /** The pack's uniforms, on a program that reads them for its jitter. */
        @Nullable FarIrisUniforms irisUniforms;

        private Program(int id) {
            this.id = id;
            offset = GL20C.glGetUniformLocation(id, "earth_Offset");
            inverse = GL20C.glGetUniformLocation(id, "earth_FarInverse");
            game = GL20C.glGetUniformLocation(id, "earth_GameProjection");
            modelView = GL20C.glGetUniformLocation(id, "earth_ModelView");
            projection = GL20C.glGetUniformLocation(id, "earth_Projection");
            gameSteps = GL20C.glGetUniformLocation(id, "earth_GameSteps");
            gameNear = GL20C.glGetUniformLocation(id, "earth_GameNear");
            gameDepthShift = GL20C.glGetUniformLocation(id, "earth_GameDepthShift");
            depthShift = GL20C.glGetUniformLocation(id, "earth_DepthShift");
            nearFar = GL20C.glGetUniformLocation(id, "earth_NearFar");
            focal = GL20C.glGetUniformLocation(id, "earth_Focal");
            nearReach = GL20C.glGetUniformLocation(id, "earth_NearReach");
            step = GL20C.glGetUniformLocation(id, "earth_Step");
            sun = GL20C.glGetUniformLocation(id, "earth_Sun");
            sunUp = GL20C.glGetUniformLocation(id, "earth_SunUp");
            up = GL20C.glGetUniformLocation(id, "earth_Up");
            int previous = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
            GL20C.glUseProgram(id);
            int uGame = GL20C.glGetUniformLocation(id, "earth_Game");
            if (uGame >= 0) GL20C.glUniform1i(uGame, VANILLA_UNIT);
            int uFar = GL20C.glGetUniformLocation(id, "earth_Far");
            if (uFar >= 0) GL20C.glUniform1i(uFar, SCRATCH_UNIT);
            int uMark = GL20C.glGetUniformLocation(id, "earth_Mark");
            if (uMark >= 0) GL20C.glUniform1i(uMark, MARK_UNIT);
            GL20C.glUseProgram(previous);
        }

        void matrices() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer matrix = stack.mallocFloat(16);
                if (inverse >= 0) GL20C.glUniformMatrix4fv(inverse, false, FarLod.inverse.get(matrix));
                if (game >= 0) GL20C.glUniformMatrix4fv(game, false, vanilla.get(matrix));
            }
            if (depthShift >= 0) {
                double[] gameLin = FarPlainDepth.depthLinear(vanilla);
                double[] farLin = FarPlainDepth.depthLinear(FarLod.projection);
                if (gameLin != null && farLin != null) {
                    GL20C.glUniform4f(depthShift, (float) (1.0 + gameLin[0]), (float) gameLin[1],
                            (float) (1.0 + farLin[0]), (float) farLin[1]);
                } else {
                    GL20C.glUniform4f(depthShift, 0.0F, 0.0F, 0.0F, 0.0F);
                }
            }
        }

        static Program link(String vertexSource, String fragmentSource, String name) {
            return new Program(GlShaders.link(vertexSource, fragmentSource, name));
        }

        void close() {
            if (irisUniforms != null) irisUniforms.close();
            GL20C.glDeleteProgram(id);
        }
    }
}

package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.Cubic;
import java.nio.FloatBuffer;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector4d;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

/**
 * Far terrain without a shader pack, drawn in a depth of its own: 32-bit float, with a near plane
 * as far out as the view allows (see {@link #near}). The game's depth, with its 0.05-block near plane,
 * gives a whole depth step to 30 blocks at 5 km and 480 at 20 km, so two far faces a block or ten
 * apart land on one depth and fight each other, most visibly zoomed in; a near plane hundreds of
 * times farther gives steps hundreds of times finer, with no {@code ARB_clip_control} (macOS stops at
 * OpenGL 4.1). The colour goes straight into the game's target, and once far terrain has drawn its
 * depth is merged into the game's, for the water and clouds after it. Every frame without a shader
 * pack or the camera under a fluid, unless {@code far.plainDepth} is off, and only where it is safe
 * (see {@link #begin}); anywhere it is not, far terrain draws in the game's depth as before. The
 * layered clouds clip against {@link #texture}. Render thread only; one per far renderer.
 */
final class FarPlainDepth {
    /**
     * The least near plane, in blocks, worth the extra copy and merge: nearer than this the depth is hardly finer than
     * the game's, so far terrain stays in the game's.
     */
    static final float NEAR = 8;
    /**
     * How much of the nearest view depth far terrain can show at the near plane may take, as a margin for what
     * {@link #near} does not count: the camera's bob moves the eye up to a block off the view's origin, and a column
     * is cut to the whole block.
     */
    static final float SAFETY = 0.8F;
    /** The game's depth: 24 bits, so a step is 2^-24 of the range. */
    static final double STEP = 1.0 / (1 << 24);
    private int texture, framebuffer, vao, seed, merge, width, height, drawnFrom;
    /** Cached FBO attachment state so we only re-attach and call glCheckFramebufferStatus when target/colour/size changes. */
    private int attachedFbo, attachedColour, attachedDepth;
    /** Cached validated state of Minecraft's main render target so steady-state frames skip glGet* driver syncs. */
    private int cachedMainFbo, cachedMainColour, cachedMainDepth, cachedMainWidth, cachedMainHeight, cachedMainDepthFormat;
    private int seedGameUnit, seedDepthShift, seedGameSteps;
    private int gameUnit, farUnit, mergeDepthShift, gameSteps;
    private boolean seedUnitsSet, unitsSet;
    private boolean failed;
    private final Matrix4f game = new Matrix4f(), far = new Matrix4f(), inverse = new Matrix4f();
    private final double[] linearParams = new double[4];
    private final Matrix4d scratchInvert = new Matrix4d();
    private final boolean[] savedColours = new boolean[4];
    private final int[] savedTextures = new int[2];
    private final int[] savedViewport = new int[4];

    /**
     * The nearest any far terrain on screen can be from the eye, in blocks. Far terrain nearer than the game's
     * blocks' reach is cut away under them, so it starts at the reach sideways; up and down the blocks reach only
     * {@link Cubic#VERTICAL_RADIUS} cubes, so the ground below a flyer past that, within the reach sideways, shows.
     */
    static float nearest(float blocksReach) { return Math.min(blocksReach, Cubic.VERTICAL_RADIUS * 16.0F); }

    /**
     * How deep, in the projection's own depth (its clip {@code w}), a point at one block from the eye lies at its
     * least anywhere on screen. {@code w} is the view depth the game's own depth is made from, for any projection the
     * game folds its view bobbing, hurt tilt and nausea distortion into: not the distance along one fixed axis. It is
     * smallest along the screen's corners (the set of directions in view is a convex cone, and the share of a
     * direction that counts as depth is largest at the cone's middle and falls away from it), so those four rays tell
     * it for any field of view and aspect. NaN for a projection where it is not positive and finite.
     */
    static double depthShare(Matrix4f projection) {
        Matrix4d unproject = new Matrix4d(projection).invert();
        double least = Double.POSITIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            double x = (corner & 1) == 0 ? -1 : 1, y = (corner & 2) == 0 ? -1 : 1;
            // Use z = 0 (mid-NDC, w = 2*near) instead of z = +1 so an extreme far plane whose float32
            // m22 rounds to -1.0 never hits a w = 0 singularity while still defining the exact corner ray.
            Vector4d from = unproject.transform(new Vector4d(x, y, -1, 1)), to = unproject.transform(new Vector4d(x, y, 0, 1));
            double dx = to.x / to.w - from.x / from.w, dy = to.y / to.w - from.y / from.w, dz = to.z / to.w - from.z / from.w;
            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double share = (projection.m03() * dx + projection.m13() * dy + projection.m23() * dz) / length;
            if (!(share > 0) || Double.isInfinite(share)) return Double.NaN;
            least = Math.min(least, share);
        }
        return least;
    }

    /**
     * Far terrain's near plane, in the projection's own depth: {@link #SAFETY} of the least depth far terrain can show
     * at on screen, {@link #nearest} out along the screen's most sideways ray. Far terrain nearer than the plane
     * clips, so it comes from the view's own projection (the field of view and aspect the game has this frame, a zoom
     * and an ultrawide screen included), never from an assumed one: at 110 degrees on 32:9 the corner of the screen
     * sees a point 199 blocks off at 40 blocks of depth. 0 where there is no safe plane.
     */
    static float near(Matrix4f projection, float blocksReach) {
        return near(projection, blocksReach, 0.0);
    }

    /**
     * As {@link #near(Matrix4f, float)}, raising the near plane cleanly when every visible far column lies
     * strictly farther than {@link #nearest} (e.g. high-altitude flight at Y = 20,000+ or 1,000,000+).
     * {@code sceneMinW} is a conservative lower bound on clip {@code w} across all visible far geometry.
     */
    static float near(Matrix4f projection, float blocksReach, double sceneMinW) {
        double share = depthShare(projection);
        if (!(share > 0)) return 0;
        double base = nearest(blocksReach) * share;
        double effective = Double.isFinite(sceneMinW) && sceneMinW > base ? sceneMinW : base;
        return (float) (SAFETY * effective);
    }

    /**
     * Computes conservative view-depth bounds {@code out[0] = minW, out[1] = maxW} across {@code shown}
     * visible far column AABBs for the given camera and matrices. Every visible point inside each column's
     * expanded AABB satisfies both {@code w >= minDist * depthShare} and {@code w >= wMinBox}, so
     * {@code max(minDist * depthShare, wMinBox)} is guaranteed never to exceed any rasterized fragment's clip {@code w}.
     */
    static void sceneDepthBounds(Matrix4f projection, Matrix4f modelView, double camX, double camY, double camZ,
            double[] drawnBoxes, int[] shownDrawn, int shown, float cullCurvature, double moveMargin, double[] out) {
        out[0] = 0.0;
        out[1] = 0.0;
        if (shown <= 0) return;
        double share = depthShare(projection);
        if (!(share > 0.0)) return;
        Matrix4d viewProj = new Matrix4d(projection).mul(new Matrix4d(modelView));
        double wx = viewProj.m03(), wy = viewProj.m13(), wz = viewProj.m23(), w0 = viewProj.m33();
        // Pad each box slightly so water surfaces, voxel drops and float rounding never cross the near/far planes.
        final double pad = 4.0;
        double minW = Double.POSITIVE_INFINITY, maxW = 0.0;
        for (int i = 0; i < shown; i++) {
            int box = shownDrawn[i] * 6;
            double minX = drawnBoxes[box], minY = drawnBoxes[box + 1], minZ = drawnBoxes[box + 2];
            double maxX = drawnBoxes[box + 3], maxY = drawnBoxes[box + 4], maxZ = drawnBoxes[box + 5];
            if (cullCurvature > 0.0F) {
                minY -= EarthView.drop(minX, maxX, minZ, maxZ, camX, camZ, moveMargin, cullCurvature);
            }
            double x0 = minX - camX - pad, x1 = maxX - camX + pad;
            double y0 = minY - camY - pad, y1 = maxY - camY + pad;
            double z0 = minZ - camZ - pad, z1 = maxZ - camZ + pad;
            double dx = x0 > 0.0 ? x0 : (x1 < 0.0 ? -x1 : 0.0);
            double dy = y0 > 0.0 ? y0 : (y1 < 0.0 ? -y1 : 0.0);
            double dz = z0 > 0.0 ? z0 : (z1 < 0.0 ? -z1 : 0.0);
            double minDist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double wMinBox = (wx >= 0.0 ? wx * x0 : wx * x1)
                    + (wy >= 0.0 ? wy * y0 : wy * y1)
                    + (wz >= 0.0 ? wz * z0 : wz * z1) + w0;
            double wMaxBox = (wx >= 0.0 ? wx * x1 : wx * x0)
                    + (wy >= 0.0 ? wy * y1 : wy * y0)
                    + (wz >= 0.0 ? wz * z1 : wz * z0) + w0;
            double boxMinW = Math.max(minDist * share, wMinBox);
            if (boxMinW < minW) minW = boxMinW;
            if (wMaxBox > maxW) maxW = wMaxBox;
        }
        if (Double.isFinite(minW) && minW > 0.0) out[0] = minW;
        if (Double.isFinite(maxW) && maxW > 0.0) out[1] = maxW;
    }

    /**
     * Whether the game's projection is a perspective one that far terrain's depth can be remade for: its clip {@code z}
     * row must be {@code A * (depth) + B} of its clip {@code w} row, as the game's is for a view of any rotation, shear
     * or scale. Not an orthographic one, a reversed one, or one with an oblique near plane, whose depth another mod
     * has bent; far terrain stays in the game's depth for those.
     */
    static boolean remappable(Matrix4f projection) {
        double wx = projection.m03(), wy = projection.m13(), wz = projection.m23();
        double ww = wx * wx + wy * wy + wz * wz;
        if (!(ww > 0)) return false;
        double a = -(projection.m02() * wx + projection.m12() * wy + projection.m22() * wz) / ww;
        // The standard orientation: the near plane at -1 and the far plane at 1, which puts A below -1.
        if (!(a <= -0.99) || !(projection.m32() + a * projection.m33() < 0)) return false;
        double scale = Math.sqrt(ww) * Math.max(1, Math.abs(a));
        return Math.abs(projection.m02() + a * wx) <= 1e-4 * scale && Math.abs(projection.m12() + a * wy) <= 1e-4 * scale
                && Math.abs(projection.m22() + a * wz) <= 1e-4 * scale;
    }

    /**
     * The game's projection with far terrain's own near plane and the far plane the far terrain has: every pixel keeps
     * its place and its ray, and only the depth is remade. Clip {@code w} is the view depth for any projection the game
     * hands us (rotated, sheared and scaled by its bobbing and nausea), so the depth row is made from the original's own
     * {@code w} row, {@code z = -A' w + B'}, rather than by overwriting two entries of the original's: that left the rest
     * of the old depth row in, and with a view tilted a few degrees a point tens of kilometres off was clipped. Null
     * where {@link #remappable} says no, or the near plane is not under the far.
     */
    @Nullable static Matrix4f projection(Matrix4f game, float near) {
        return projection(game, near, FarRenderer.depthFar());
    }

    /** As {@link #projection(Matrix4f, float)} with an explicit far clip plane {@code farPlane}. */
    @Nullable static Matrix4f projection(Matrix4f game, float near, float farPlane) {
        if (!remappable(game) || !(near > 0) || !(farPlane > near)) return null;
        double a = ((double) farPlane + near) / ((double) near - farPlane), b = 2.0 * farPlane * near / ((double) near - farPlane);
        return new Matrix4f(game).m02((float) (-a * game.m03())).m12((float) (-a * game.m13())).m22((float) (-a * game.m23()))
                .m32((float) (-a * game.m33() + b));
    }

    /** Returns {@code (A, B)} for {@code w = B / (z_ndc + A)}, or null if {@code projection} is not remappable. */
    @Nullable static double[] depthLinear(Matrix4f projection) {
        if (!remappable(projection)) return null;
        double[] out = new double[2];
        linearDepth(projection, out, 0);
        return out;
    }

    /**
     * Exact double-precision linear view-depth parameters {@code (a, b)} for a remappable perspective projection:
     * {@code z_ndc = -a + b / w}, so {@code w = b / (z_ndc + a)} with {@code a <= -0.99} and {@code b < 0}.
     * Exact for any rotated, bobbed, or sheared perspective projection whose depth row is a linear combination
     * of its {@code w} row. Writes {@code (a, b)} into {@code out[offset..offset+1]}.
     */
    static void linearDepth(Matrix4f projection, double[] out, int offset) {
        double wx = projection.m03(), wy = projection.m13(), wz = projection.m23();
        double ww = wx * wx + wy * wy + wz * wz;
        if (!(ww > 0)) {
            out[offset] = 0.0;
            out[offset + 1] = 0.0;
            return;
        }
        double a = -(projection.m02() * wx + projection.m12() * wy + projection.m22() * wz) / ww;
        double b = projection.m32() + a * projection.m33();
        out[offset] = a;
        out[offset + 1] = b;
    }

    /** The game's projection this frame's far terrain was drawn against. */
    Matrix4f gameProjection() { return game; }

    /** Exact double-precision linear view-depth parameters for the game and far projections: {@code w = B / (z_ndc + A)}. */
    double gameA() { return linearParams[0]; }
    double gameB() { return linearParams[1]; }
    double farA() { return linearParams[2]; }
    double farB() { return linearParams[3]; }

    /** The inverse of {@link #projection}, which takes a pixel's own depth back to where it lies (the merge, and a far fragment's test against the blocks). */
    Matrix4f inverse() { return inverse; }

    /** Far terrain's own depth, of this frame's draw. */
    int texture() { return texture; }

    /** The projection {@link #texture}'s depth was drawn with. */
    Matrix4f projection() { return far; }

    /**
     * Has far terrain draw in its own depth, in the framebuffer now drawn into, for the game's blocks' reach
     * {@code blocksReach}; false leaves it in the game's depth for this pass. That is so whenever it could not be
     * right: the game's projection is not one the depth can be remade for, the view's nearest far terrain is too
     * near for the plane to be worth it ({@link #NEAR}), or the framebuffer is not one it can copy and draw
     * into at its own size (a mod drawing the world into a larger or multisampled target, or a depth it cannot
     * copy). Only a driver that rejects its own target stops it for good.
     */
    boolean begin(Matrix4f projection, float blocksReach) {
        return begin(projection, blocksReach, 0.0, FarRenderer.depthFar());
    }

    /**
     * As {@link #begin(Matrix4f, float)}, dynamically fitting the near and far clip planes to the
     * visible far scene bounds {@code (sceneMinW, sceneMaxFar)} so 32-bit float depth keeps sub-block
     * precision at arbitrary altitudes (20 km, 100 km, 1,000+ km) without far-clipping the terrain.
     */
    boolean begin(Matrix4f projection, float blocksReach, double sceneMinW, float sceneMaxFar) {
        if (failed) return false;
        RenderSystem.assertOnRenderThread();
        float near = near(projection, blocksReach, sceneMinW);
        float farPlane = Math.max(FarRenderer.depthFar(), sceneMaxFar);
        if (near >= farPlane * 0.9F) farPlane = near * 2.0F;
        Matrix4f remade = near >= NEAR ? projection(projection, near, farPlane) : null;
        if (remade == null) return false;
        drawnFrom = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        if (drawnFrom == 0) return false;
        Minecraft mc = Minecraft.getInstance();
        var main = mc == null ? null : mc.getMainRenderTarget();
        int colour, targetWidth, targetHeight;
        boolean fastMain = main != null && drawnFrom == main.frameBufferId && drawnFrom == cachedMainFbo
                && main.getColorTextureId() == cachedMainColour && cachedMainColour > 0
                && main.getDepthTextureId() == cachedMainDepth && cachedMainDepth > 0
                && main.width == cachedMainWidth && main.height == cachedMainHeight
                && cachedMainDepthFormat != 0;
        if (fastMain) {
            colour = cachedMainColour;
            targetWidth = cachedMainWidth;
            targetHeight = cachedMainHeight;
            if (!FarBlockDepth.copyKnown(drawnFrom, targetWidth, targetHeight, cachedMainDepthFormat)) return false;
        } else {
            int attachment = GL11C.glGetInteger(GL20C.GL_DRAW_BUFFER0);
            if (attachment < GL30C.GL_COLOR_ATTACHMENT0 || attachment > GL30C.GL_COLOR_ATTACHMENT0 + 15) return false;
            if (GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL11C.GL_TEXTURE) return false;
            if (GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL) != 0) return false;
            colour = GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, attachment,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
            // The framebuffer's own size and sampling, not the game's main target's.
            int[] size = FarBlockDepth.boundSize();
            if (size == null) return false;
            targetWidth = size[0];
            targetHeight = size[1];
            // The game's blocks, which far terrain tests itself against (see FarShaders#BEHIND_BLOCKS) and is merged with at the end.
            if (!FarBlockDepth.copyVerified(drawnFrom, targetWidth, targetHeight)) return false;
            if (main != null && drawnFrom == main.frameBufferId
                    && colour == main.getColorTextureId() && colour > 0
                    && main.getDepthTextureId() > 0
                    && targetWidth == main.width && targetHeight == main.height) {
                cachedMainFbo = drawnFrom;
                cachedMainColour = colour;
                cachedMainDepth = main.getDepthTextureId();
                cachedMainWidth = targetWidth;
                cachedMainHeight = targetHeight;
                cachedMainDepthFormat = FarBlockDepth.lastSourceFormat();
            }
        }
        game.set(projection);
        far.set(remade);
        linearDepth(game, linearParams, 0);
        linearDepth(far, linearParams, 2);
        inverse.set(scratchInvert.set(far).invert());
        boolean resized = texture == 0 || width != targetWidth || height != targetHeight;
        try {
            if (seed == 0) {
                seed = GlShaders.link(FarLodShaders.FULL_SCREEN, FarLodShaders.SEED_DEPTH, "far terrain's own depth pre-seed");
                seedGameUnit = GL20C.glGetUniformLocation(seed, "earth_Game");
                seedDepthShift = GL20C.glGetUniformLocation(seed, "earth_DepthShift");
                seedGameSteps = GL20C.glGetUniformLocation(seed, "earth_GameSteps");
                seedUnitsSet = false;
            }
            if (merge == 0) {
                merge = GlShaders.link(FarLodShaders.FULL_SCREEN, FarLodShaders.PLAIN_MERGE, "far terrain's own depth merge");
                gameUnit = GL20C.glGetUniformLocation(merge, "earth_Game");
                farUnit = GL20C.glGetUniformLocation(merge, "earth_Far");
                mergeDepthShift = GL20C.glGetUniformLocation(merge, "earth_DepthShift");
                gameSteps = GL20C.glGetUniformLocation(merge, "earth_GameSteps");
                unitsSet = false;
            }
            if (resized) {
                int active = GlStateManager._getActiveTexture();
                GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
                int bound = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
                try {
                    if (texture == 0) texture = GL11C.glGenTextures();
                    width = targetWidth;
                    height = targetHeight;
                    GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
                    GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_DEPTH_COMPONENT32F, width, height, 0,
                            GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, (FloatBuffer) null);
                    GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
                    GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
                    GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, GL11C.GL_NONE);
                } finally {
                    GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, bound);
                    GlStateManager._activeTexture(active);
                }
            }
            if (framebuffer == 0) framebuffer = GL30C.glGenFramebuffers();
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, framebuffer);
            if (resized || attachedFbo != drawnFrom || attachedColour != colour || attachedDepth != texture) {
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, colour, 0);
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, texture, 0);
                GL20C.glDrawBuffers(GL30C.GL_COLOR_ATTACHMENT0);
                if (GL30C.glCheckFramebufferStatus(GL30C.GL_DRAW_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE)
                    throw new IllegalStateException("Far terrain's own depth target is incomplete");
                attachedFbo = drawnFrom;
                attachedColour = colour;
                attachedDepth = texture;
            }
            // Pre-seed the 32-bit float depth texture from FarBlockDepth in one fullscreen pass so plain-mode
            // far terrain keeps 100% hardware Early-Z / Apple HSR with zero per-fragment block depth discards.
            int prevProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
            int prevActive = GlStateManager._getActiveTexture();
            int prevVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
            int prevDepthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
            boolean prevDepthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
            boolean prevDepthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
            boolean prevCull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
            boolean prevScissor = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
            boolean[] colours = savedColours;
            int[] vp = savedViewport;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var bits = stack.malloc(4);
                GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, bits);
                for (int i = 0; i < 4; i++) colours[i] = bits.get(i) != 0;
                var vpBuf = stack.mallocInt(4);
                GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, vpBuf);
                for (int i = 0; i < 4; i++) vp[i] = vpBuf.get(i);
            }
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
            int prevTex0 = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            try {
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, FarBlockDepth.texture());
                GL11C.glViewport(0, 0, width, height);
                GL11C.glColorMask(false, false, false, false);
                if (prevScissor) GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
                GL11C.glDisable(GL11C.GL_CULL_FACE);
                GL11C.glEnable(GL11C.GL_DEPTH_TEST);
                GL11C.glDepthFunc(GL11C.GL_ALWAYS);
                GL11C.glDepthMask(true);
                GlStateManager._glUseProgram(seed);
                if (!seedUnitsSet) {
                    GL20C.glUniform1i(seedGameUnit, 0);
                    seedUnitsSet = true;
                }
                GL20C.glUniform4f(seedDepthShift, (float) (1.0 + linearParams[0]), (float) linearParams[1],
                        (float) (1.0 + linearParams[2]), (float) linearParams[3]);
                GL20C.glUniform1f(seedGameSteps, FarBlockDepth.steps());
                if (vao == 0) vao = GL30C.glGenVertexArrays();
                GL30C.glBindVertexArray(vao);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
            } finally {
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevTex0);
                GlStateManager._activeTexture(prevActive);
                GL30C.glBindVertexArray(prevVao);
                GlStateManager._glUseProgram(prevProgram);
                GL11C.glViewport(vp[0], vp[1], vp[2], vp[3]);
                GL11C.glColorMask(colours[0], colours[1], colours[2], colours[3]);
                GL11C.glDepthFunc(prevDepthFunc);
                GL11C.glDepthMask(prevDepthMask);
                if (prevDepthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
                if (prevCull) GL11C.glEnable(GL11C.GL_CULL_FACE); else GL11C.glDisable(GL11C.GL_CULL_FACE);
                if (prevScissor) GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
            }
            return true;
        } catch (IllegalStateException error) {
            failed = true;
            attachedFbo = attachedColour = attachedDepth = cachedMainFbo = 0;
            if (GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING) == framebuffer)
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawnFrom);
            EarthPlatformMod.LOGGER.warn("Far terrain can't draw in its own depth; it stays in the game's", error);
            return false;
        }
    }

    /** Merges far terrain's depth into the game's, where it is nearer, and draws on in the game's target again. */
    void end() {
        int program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM), active = GlStateManager._getActiveTexture();
        int heldVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING), depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        boolean depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST), cull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        boolean mask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        boolean[] colours = savedColours;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var bits = stack.malloc(4);
            GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, bits);
            for (int i = 0; i < 4; i++) colours[i] = bits.get(i) != 0;
        }
        int[] textures = savedTextures;
        for (int i = 0; i < 2; i++) {
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + i);
            textures[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, i == 0 ? FarBlockDepth.texture() : texture);
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawnFrom);
        try {
            // A sampled D24 value can round one step farther away when written back.
            // Keep the original depth unless the merge actually brings it closer.
            GL11C.glColorMask(false, false, false, false);
            GL11C.glEnable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthFunc(GL11C.GL_LESS);
            GL11C.glDepthMask(true);
            GL11C.glDisable(GL11C.GL_CULL_FACE);
            GlStateManager._glUseProgram(merge);
            if (!unitsSet) {
                GL20C.glUniform1i(gameUnit, 0);
                GL20C.glUniform1i(farUnit, 1);
                unitsSet = true;
            }
            GL20C.glUniform4f(mergeDepthShift, (float) (1.0 + linearParams[0]), (float) linearParams[1],
                    (float) (1.0 + linearParams[2]), (float) linearParams[3]);
            GL20C.glUniform1f(gameSteps, FarBlockDepth.steps());
            if (vao == 0) vao = GL30C.glGenVertexArrays();
            GL30C.glBindVertexArray(vao);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
        } finally {
            for (int i = 0; i < 2; i++) {
                GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + i);
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, textures[i]);
            }
            GlStateManager._activeTexture(active);
            GL30C.glBindVertexArray(heldVao);
            GlStateManager._glUseProgram(program);
            GL11C.glColorMask(colours[0], colours[1], colours[2], colours[3]);
            GL11C.glDepthFunc(depthFunc);
            GL11C.glDepthMask(mask);
            if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            if (cull) GL11C.glEnable(GL11C.GL_CULL_FACE); else GL11C.glDisable(GL11C.GL_CULL_FACE);
        }
    }

    /** The inverse of a projection, worked out in double: its entries span a few orders of magnitude, which a float inverse loses a good part of. */
    static Matrix4f invert(Matrix4f matrix, Matrix4f into) { return into.set(new Matrix4d(matrix).invert()); }

    void close() {
        if (texture != 0) GL11C.glDeleteTextures(texture);
        if (framebuffer != 0) GL30C.glDeleteFramebuffers(framebuffer);
        if (vao != 0) GL30C.glDeleteVertexArrays(vao);
        if (seed != 0) GL20C.glDeleteProgram(seed);
        if (merge != 0) GL20C.glDeleteProgram(merge);
        texture = framebuffer = vao = seed = merge = width = height = 0;
        attachedFbo = attachedColour = attachedDepth = 0;
        cachedMainFbo = cachedMainColour = cachedMainDepth = cachedMainWidth = cachedMainHeight = cachedMainDepthFormat = 0;
        seedUnitsSet = unitsSet = false;
    }
}

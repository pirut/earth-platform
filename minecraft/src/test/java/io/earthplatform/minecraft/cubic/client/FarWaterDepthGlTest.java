package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/**
 * Far water's depth under Photon on the real driver, with {@code EARTH_GL_TESTS=1}. Every pixel that shows the water's
 * colour must get its depth, or Photon leaves its clouds off that pixel; and that depth must not be nearer than the
 * water, or a cloud just in front of it counts as behind it. The passes are {@link FarLod}'s, in its order.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarWaterDepthGlTest {
    /** The window and its vertical field of view; a test that sets another puts these back. */
    private static int WIDTH = 960, HEIGHT = 1080, PIXELS = WIDTH * HEIGHT;
    private static float FOV = 70;
    /** Whether the surface draw leaves out half the lake, as one that misses pixels would. */
    private static boolean HALF;
    /** The game's 24-bit depth steps, its near plane, and far terrain's. */
    private static final float STEPS = (1 << 24) - 1, GAME_NEAR = 0.05F, FAR_NEAR = 8.0F;
    private static final String FLAT = "#version 330 core\nout vec4 colour; void main() { colour = vec4(1.0); }";
    /** The colour draw's own depth, polygon offset and all, for comparing: nearer than the water. */
    private static final String OFFSET_DEPTH = "#version 330 core\nuniform sampler2D earth_Game;\nuniform sampler2D earth_Far;\n"
            + FarLodShaders.GAME_DEPTH + """
            void main() {
                ivec2 texel = ivec2(gl_FragCoord.xy);
                float after = texelFetch(earth_Game, texel, 0).r;
                if (!(after < texelFetch(earth_Far, texel, 0).r)) discard;
                gl_FragDepth = earth_storedDepth(after);
            }
            """;

    /** The jitter a pack would declare, set by the test. */
    private static final String JITTER = "uniform vec2 testJitter;\nvec2 earth_taaOffset() { return testJitter; }\n";

    private static long window;
    private static int plain, colouring, deepen, merge, surface, drawnSurface, jitteredSurface, drawnRest, offsetDepth;

    @BeforeAll static void open() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(16, 16, "Far water depth check", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        GL30C.glBindVertexArray(GL30C.glGenVertexArrays());
        plain = GlShaders.link(FarLodShaders.DEEPEN_VERTEX, "#version 330 core\nvoid main() {}", "far terrain");
        colouring = GlShaders.link(FarLodShaders.DEEPEN_VERTEX, FLAT, "water colour");
        deepen = GlShaders.link(FarLodShaders.DEEPEN_VERTEX, FarLodShaders.DEEPEN, "floor");
        merge = GlShaders.link(FarLodShaders.FULL_SCREEN, FarLodShaders.MERGE, "merge");
        surface = GlShaders.link(FarLodShaders.DEEPEN_VERTEX, FarLodShaders.SURFACE, "surface");
        drawnSurface = GlShaders.link(FarLodShaders.DEEPEN_VERTEX, FarLodShaders.DRAWN_SURFACE, "drawn surface");
        jitteredSurface = GlShaders.link(FarLodShaders.jittered(JITTER), FarLodShaders.DRAWN_SURFACE, "jittered surface");
        drawnRest = GlShaders.link(FarLodShaders.FULL_SCREEN, FarLodShaders.DRAWN_REST, "drawn rest");
        offsetDepth = GlShaders.link(FarLodShaders.FULL_SCREEN, OFFSET_DEPTH, "offset depth");
    }

    @AfterAll static void close() {
        GL.setCapabilities(null);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    /** A lake 3 to 6 km off behind a bank, from 2.5 km up. */
    @Test void farWaterBehindABankGetsItsDepthWhereItsColourDrew() {
        for (boolean jitter : new boolean[] {false, true}) {
            Frame frame = new Frame(new Scene(2487, 30, 3000, 6000, 3200, 0, true), jitter ? 0.3F : 0, jitter ? 0.3F : 0, true);
            int wet = 0, oldMissed = 0, missed = 0, dry = 0, filled = 0;
            float nearest = 0, offsetNearest = 0;
            float step = 1.0F / STEPS;
            for (int i = 0; i < PIXELS; i++) {
                if (!frame.wet[i]) {
                    if (frame.kept[i] < 1.0F) dry++;
                    continue;
                }
                wet++;
                if (frame.again[i] >= 1.0F) oldMissed++;
                if (frame.surfaceOnly[i] >= 1.0F) filled++;
                if (frame.kept[i] >= 1.0F) { missed++; continue; }
                // Never nearer than the jittered water by more than a step, and never far behind what drew.
                if (frame.truth[i] < 1.0F) assertTrue(frame.kept[i] >= frame.truth[i] - step, "nearer than the water");
                assertTrue(frame.kept[i] <= frame.after[i] + 16 * step, "moved back past the offset");
                assertTrue(frame.kept[i] <= frame.before[i] + 16 * step, "behind what was there before");
                if (frame.truth[i] < 1.0F) {
                    nearest = Math.max(nearest, (frame.truth[i] - frame.kept[i]) * STEPS);
                    offsetNearest = Math.max(offsetNearest, (frame.truth[i] - frame.offset[i]) * STEPS);
                }
            }
            System.out.printf("FAR_WATER_DEPTH shore jitter %s: %d water pixels; without depth: %d drawn twice, %d now; "
                            + "nearer than the water at most: %.0f steps from the colour draw's depth, %.0f now; "
                            + "later water passes %d pixels, %d over the colour draw's depth, %d now; %d filled by the rest pass%n",
                    jitter, wet, oldMissed, missed, offsetNearest, nearest,
                    frame.passAgain, frame.passOffset, frame.passKept, filled);
            assertTrue(wet > 10_000, "the lake shows");
            assertTrue(oldMissed > 500, "drawn twice, the shore has water colour and no depth");
            assertEquals(0, missed);
            assertEquals(0, dry, "no depth without water colour");
            assertTrue(nearest <= 1.0F, "nearer than the water");
            assertEquals(0, frame.lostPasses, "water on the same plane passes wherever it did");
        }
    }

    /** A cloud 200 blocks above a lake 12 to 18 km off, seen from 6 km up, stays in front of it. */
    @Test void aCloudJustOverAHighViewedLakeStaysInFrontOfIt() {
        for (boolean jitter : new boolean[] {false, true}) {
            Frame frame = new Frame(new Scene(6000, 22, 12_000, 18_000, 0, 0, true), jitter ? 0.3F : 0, jitter ? 0.3F : 0, true);
            Matrix4f inverse = new Matrix4f(frame.game).invert(), back = new Matrix4f(frame.view).invert();
            int wet = 0, before = 0, offset = 0, now = 0;
            for (int i = 0; i < PIXELS; i++) {
                if (!frame.wet[i]) continue;
                wet++;
                Vector4f point = new Vector4f((i % WIDTH + 0.5F) / WIDTH * 2 - 1, (i / WIDTH + 0.5F) / HEIGHT * 2 - 1, 0, 1).mul(inverse);
                Vector3f ray = new Vector3f(point.x, point.y, point.z).div(point.w);
                double along = -frame.height / back.transformDirection(new Vector3f(ray)).y;
                double cloud = -ray.z * along * (frame.height - 200) / frame.height;
                if (cloud < frame.distance(frame.again[i])) before++;
                if (cloud < frame.distance(frame.offset[i])) offset++;
                if (cloud < frame.distance(frame.kept[i])) now++;
            }
            System.out.printf("FAR_WATER_DEPTH cloud jitter %s: cloud in front of %d water pixels: %d drawn twice, "
                    + "%d with the colour draw's depth, %d now%n", jitter, wet, before, offset, now);
            assertTrue(wet > 10_000, "the lake shows");
            assertEquals(wet, now);
            assertEquals(0, frame.lostPasses, "water on the same plane passes wherever it did");
        }
    }

    /**
     * The slope of the water's depth per pixel grows as the window gets smaller, past any fixed move back. The water's
     * own depth must stand all the same: here the moved-back depth is nearer than the water, or once was.
     */
    @Test void aSmallWindowKeepsTheWatersOwnDepth() {
        try {
            small(1280, 720, 90, new Scene(0.05F, 0, 4, 4096, 0, 0, true), 0, 0);
            // One row of pixels.
            small(854, 480, 70, new Scene(0.05F, 0, 128, 4096, 0, 0, true), 0.3F, -0.4F);
        } finally {
            size(960, 1080, 70);
        }
    }

    private static void small(int width, int height, float fov, Scene scene, float jx, float jy) {
        size(width, height, fov);
        Frame frame = new Frame(scene, jx, jy, true);
        int wet = 0, missed = 0;
        float nearer = 0, behind = 0;
        for (int i = 0; i < PIXELS; i++) {
            if (!frame.wet[i]) continue;
            wet++;
            if (frame.kept[i] >= 1.0F) { missed++; continue; }
            nearer = Math.max(nearer, (frame.truth[i] - frame.kept[i]) * STEPS);
            behind = Math.max(behind, (frame.kept[i] - frame.truth[i]) * STEPS);
        }
        System.out.printf("FAR_WATER_DEPTH window %dx%d: %d water pixels; %d without depth; nearer than the water %.0f steps, "
                + "behind %.0f; %d later water pixels lost%n", width, height, wet, missed, nearer, behind, frame.lostPasses);
        assertTrue(wet >= width, "the water shows");
        assertEquals(0, missed);
        assertTrue(nearer <= 1.0F, "nearer than the water by " + nearer);
        assertTrue(behind <= 2.0F, "behind the water by " + behind);
        assertEquals(0, frame.lostPasses);
    }

    /** Two waters a few depth steps apart, the nearer drawn first: it stays, though both may write. */
    @Test void ofTwoWatersInOneWindowTheNearerStays() {
        Frame frame = new Frame(new Scene(2487, 30, 3000, 6000, 0, 0, true, 40), 0, 0, true);
        int wet = 0;
        float nearer = 0, behind = 0;
        for (int i = 0; i < PIXELS; i++) {
            if (!frame.wet[i]) continue;
            wet++;
            nearer = Math.max(nearer, (frame.truth[i] - frame.kept[i]) * STEPS);
            behind = Math.max(behind, (frame.kept[i] - frame.truth[i]) * STEPS);
        }
        System.out.printf("FAR_WATER_DEPTH two waters: %d water pixels; nearer than the nearest water %.0f steps, behind %.0f%n",
                wet, nearer, behind);
        assertTrue(wet > 10_000, "the water shows");
        assertTrue(nearer <= 1.0F, "nearer than the water by " + nearer);
        assertTrue(behind <= 1.5F, "behind the nearer water by " + behind);
        assertEquals(0, frame.lostPasses);
    }

    /**
     * A block just in front of the water, where the colour draw's polygon offset let the water show over it: neither
     * pass may move that pixel's depth back past the block, or a face behind the block draws through it.
     */
    @Test void aBlockInFrontOfTheWaterKeepsItsDepth() {
        try {
            size(854, 480, 70);
            Scene scene = new Scene(0.05F, 0, 128, 4096, 0, 0, true, 0, 164);
            for (boolean drawn : new boolean[] {true, false}) {
                Frame frame = new Frame(scene, 0.3F, -0.4F, drawn);
                System.out.printf("FAR_WATER_DEPTH block, %s: %d water pixels over the block; %d with its depth moved, "
                        + "%d where a face behind it draws through%n", drawn ? "drawn" : "rest only", frame.hidden, frame.moved, frame.through);
                assertTrue(frame.hidden > 300, "the offset lets the water over the block");
                assertEquals(0, frame.moved);
                assertEquals(0, frame.through);
            }
        } finally {
            size(960, 1080, 70);
        }
    }

    /** What the surface draw misses takes the moved-back depth, and what it wrote stays. */
    @Test void theRestPassFillsWhatTheSurfaceDrawMisses() {
        try {
            HALF = true;
            Frame frame = new Frame(new Scene(2487, 30, 3000, 6000, 0, 0, true), 0, 0, true);
            int surfaced = 0, filled = 0, missed = 0;
            float nearer = 0, behind = 0;
            for (int i = 0; i < PIXELS; i++) {
                if (!frame.wet[i]) continue;
                if (frame.kept[i] >= 1.0F) { missed++; continue; }
                nearer = Math.max(nearer, (frame.truth[i] - frame.kept[i]) * STEPS);
                if (frame.surfaceOnly[i] >= 1.0F) filled++;
                else {
                    surfaced++;
                    behind = Math.max(behind, (frame.kept[i] - frame.truth[i]) * STEPS);
                }
            }
            System.out.printf("FAR_WATER_DEPTH half: %d pixels from the surface draw, %d filled; %d without depth; "
                    + "nearer %.0f steps, the surface draw's behind %.0f%n", surfaced, filled, missed, nearer, behind);
            assertTrue(surfaced > 10_000 && filled > 10_000, "both passes have pixels");
            assertEquals(0, missed);
            assertTrue(nearer <= 1.0F, "nearer than the water by " + nearer);
            assertTrue(behind <= 2.0F, "moved over the surface draw by " + behind);
        } finally {
            HALF = false;
        }
    }

    private static void size(int width, int height, float fov) {
        WIDTH = width;
        HEIGHT = height;
        PIXELS = width * height;
        FOV = fov;
    }

    private static final float[][] JITTERS = {{0, 0}, {0.5F, 0.5F}, {0.5F, -0.5F}, {-0.5F, 0.5F}, {-0.5F, -0.5F}};

    /**
     * From low over the water, where its depth changes fast from pixel to pixel and both the colour draw's polygon
     * offset and half a pixel of jitter come to many depth steps.
     */
    @Test void waterSeenFromLowDownKeepsItsOwnDistance() {
        for (float height : new float[] {0.5F, 1.0F, 1.62F, 5, 50, 100}) low("height " + height, new Scene(height, 0, 16, 4096, 0, 0, true));
        // Swimming, the eye just over the water.
        for (float height : new float[] {0.05F, 0.075F}) low("height " + height, new Scene(height, 0, 4, 4096, 0, 0, true));
        low("height 1.5 from 256", new Scene(1.5F, 0, 256, 4096, 0, 0, true));
        low("height 30 to 18 km", new Scene(30, 0, 3000, 18_000, 0, 0, true));
    }

    /** A steep water face half a block to the side, alone and standing in a lake. */
    @Test void aSteepWaterWallKeepsItsOwnDistance() {
        low("wall", new Scene(1.62F, 0, 16, 4096, 0, 0.5F, false));
        low("wall in a lake", new Scene(1.62F, 0, 16, 4096, 0, 0.5F, true));
        // The wall meeting the lake beside a bank and the sky.
        low("wall in a lake with a bank", new Scene(1.62F, 0, 16, 4096, 64, 0.5F, true));
    }

    /** The scene at every jitter, with the depth draw and, as where its jitter doesn't build, without it. */
    private static void low(String name, Scene scene) {
        for (boolean drawn : new boolean[] {true, false}) {
            float offset = 0, behind = 0, behindRest = 0;
            int wet = 0, rest = 0, missed = 0, lost = 0;
            float nearer = 0, behindInside = 0;
            for (float[] jitter : JITTERS) {
                Frame frame = new Frame(scene, jitter[0], jitter[1], drawn);
                lost += frame.lostPasses;
                for (int i = 0; i < PIXELS; i++) {
                    if (!frame.wet[i]) continue;
                    wet++;
                    boolean filled = frame.surfaceOnly[i] >= 1.0F;
                    if (filled) rest++;
                    if (frame.kept[i] >= 1.0F) { missed++; continue; }
                    offset = Math.max(offset, (frame.truth[i] - frame.after[i]) * STEPS);
                    nearer = Math.max(nearer, (frame.truth[i] - frame.kept[i]) * STEPS);
                    float back = (frame.kept[i] - frame.truth[i]) * STEPS;
                    if (filled) behindRest = Math.max(behindRest, back);
                    else behind = Math.max(behind, back);
                    boolean inside = i % WIDTH > 0 && i % WIDTH < WIDTH - 1 && i >= WIDTH && i < PIXELS - WIDTH
                            && frame.wet[i - 1] && frame.wet[i + 1] && frame.wet[i - WIDTH] && frame.wet[i + WIDTH];
                    if (filled && inside) behindInside = Math.max(behindInside, back);
                }
            }
            System.out.printf("FAR_WATER_DEPTH low %s, %s: %d water pixels over 5 jitters, offset up to %.0f steps; "
                            + "%d without depth, %d filled by the rest pass; nearer than the water %.0f steps, behind %.0f (rest %.0f, inside the water %.0f); "
                            + "%d later water pixels lost%n", name, drawn ? "drawn" : "rest only", wet, offset, missed, rest, nearer,
                    behind, behindRest, behindInside, lost);
            assertTrue(wet > 4_000, "the water shows");
            assertEquals(0, missed, name);
            assertEquals(0, lost, name);
            assertTrue(nearer <= 1.0F, name + ": nearer than the water by " + nearer);
            assertTrue(behind <= 2.0F, name + ": the draw's depth behind by " + behind);
            // At the water's edges the moved-back depth goes as far back as depth goes; inside it, by the slope.
            if (scene.wall() == 0) assertTrue(behindInside <= 400.0F, name + ": inside the water behind by " + behindInside);
            if (drawn) assertTrue(rest * 100 <= wet, name + ": the rest pass fills more than edges, " + rest);
        }
    }

    /** What a frame looks at: the camera's height over the lake, its pitch, the lake, a bank, a water wall to the side. */
    /**
     * With {@code under} above 0, a second water that many blocks below the first, drawn after it; with {@code block}
     * above 0, one of the game's blocks facing the camera that far off, over the left half.
     */
    private record Scene(float height, float pitch, float from, float to, float bank, float wall, boolean lake, float under, float block) {
        Scene(float height, float pitch, float from, float to, float bank, float wall, boolean lake) {
            this(height, pitch, from, to, bank, wall, lake, 0, 0);
        }

        Scene(float height, float pitch, float from, float to, float bank, float wall, boolean lake, float under) {
            this(height, pitch, from, to, bank, wall, lake, under, 0);
        }
    }

    /** One frame's passes, and what they left. */
    private static final class Frame {
        final float height;
        final Matrix4f view, game;
        final boolean[] wet;
        /** Depths: the game's as it was, merged; the colour draw's; the water's own; the old second draw's; the offset one; ours. */
        final float[] before, after, truth, again, offset, surfaceOnly, kept;
        /** Pixels where water drawn afterwards on the same plane passes, by which depth is under it. */
        final int passAgain, passOffset, passKept, lostPasses;
        /** Water pixels behind the block; of those, ones whose depth moved, and ones a face behind the block draws at. */
        final int hidden, moved, through;

        /** The scene with the pack's jitter of {@code jx, jy} pixels; {@code drawn} is false where its depth draw doesn't build. */
        Frame(Scene scene, float jx, float jy, boolean drawn) {
            height = scene.height();
            float pitch = scene.pitch(), from = scene.from(), to = scene.to(), bank = scene.bank();
            view = new Matrix4f().rotateX((float) Math.toRadians(pitch));
            game = new Matrix4f().perspective((float) Math.toRadians(FOV), (float) WIDTH / HEIGHT, GAME_NEAR, FarRenderer.depthFar());
            Matrix4f far = FarPlainDepth.projection(game, FAR_NEAR, FarRenderer.depthFar());
            // Photon moves what it draws by under a pixel each frame.
            Matrix4f moved = new Matrix4f().translation(2 * jx / WIDTH, 2 * jy / HEIGHT, 0).mul(game);

            float water = -height, bed = water - 20, side = 2 * to;
            FloatBuffer points = BufferUtils.createFloatBuffer(36 * 3);
            float wall = scene.wall();
            if (scene.lake()) quad(points, -side, water, -from, side, water, -to);
            if (wall != 0) points.put(new float[] {wall, water, -4, wall, water, -400, wall, 20, -400,
                    wall, water, -4, wall, 20, -400, wall, 20, -4});
            if (scene.under() > 0) quad(points, -side, water - scene.under(), -from, side, water - scene.under(), -to);
            int wetCount = points.position() / 3;
            if (scene.lake() && wall == 0 && scene.under() == 0) quad(points, -side, bed, -from, side, bed, -to);
            // The bed under the lake, and the bank: a wall as high as 120 blocks over the water, on the lake's near shore.
            if (bank > 0) points.put(new float[] {-side, bed, -bank, side, bed, -bank, side, water + 120, -bank,
                    -side, bed, -bank, side, water + 120, -bank, -side, water + 120, -bank});
            int count = points.position() / 3;
            // The block's face, and the face of something 4 blocks behind it.
            float block = scene.block();
            if (block > 0) for (float at : new float[] {block, block + 4}) points.put(new float[] {-side, water - 20, -at,
                    5, water - 20, -at, 5, 20, -at, -side, water - 20, -at, 5, 20, -at, -side, 20, -at});
            int buffer = GL15C.glGenBuffers();
            GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, buffer);
            GL15C.glBufferData(GL15C.GL_ARRAY_BUFFER, points.flip(), GL15C.GL_STATIC_DRAW);
            GL20C.glEnableVertexAttribArray(0);
            GL20C.glVertexAttribPointer(0, 3, GL11C.GL_FLOAT, false, 0, 0);

            int gameDepth = depth(GL14C.GL_DEPTH_COMPONENT24), farDepth = depth(GL30C.GL_DEPTH_COMPONENT32F);
            int faces = depth(GL30C.GL_DEPTH_COMPONENT32F), scratch = depth(GL30C.GL_DEPTH_COMPONENT32F);
            int held = depth(GL30C.GL_DEPTH_COMPONENT32F), empty = depth(GL30C.GL_DEPTH_COMPONENT32F);
            int own = depth(GL14C.GL_DEPTH_COMPONENT24), second = depth(GL14C.GL_DEPTH_COMPONENT24);
            int moved24 = depth(GL14C.GL_DEPTH_COMPONENT24), ours = depth(GL14C.GL_DEPTH_COMPONENT24);
            int alone = depth(GL14C.GL_DEPTH_COMPONENT24);
            int mark = GL11C.glGenTextures();
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, mark);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_R8, WIDTH, HEIGHT, 0, GL11C.GL_RED, GL11C.GL_FLOAT, 0L);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            int colour = GL11C.glGenTextures();
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, colour);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, WIDTH, HEIGHT, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, 0L);
            int target = GL30C.glGenFramebuffers(), copy = GL30C.glGenFramebuffers();
            GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, target);
            GL11C.glViewport(0, 0, WIDTH, HEIGHT);
            GL11C.glEnable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(true);
            for (int cleared : new int[] {gameDepth, farDepth, faces, scratch, empty, own, second, moved24, ours, alone}) {
                attach(cleared, 0);
                GL11C.glClearDepth(1.0);
                GL11C.glClear(GL11C.GL_DEPTH_BUFFER_BIT);
            }
            // The game's block, in its depth and in every copy of it the water's depth goes into.
            if (block > 0) for (int each : new int[] {gameDepth, own, second, moved24, ours, alone}) {
                attach(each, 0);
                GL11C.glDepthFunc(GL11C.GL_LESS);
                place(plain, view, game);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, count, 6);
            }
            // Far terrain: the bed and the bank, in its own depth; the same again as the faces' depth.
            for (int each : new int[] {farDepth, faces}) {
                attach(each, 0);
                GL11C.glDepthFunc(GL11C.GL_LESS);
                place(plain, view, far);
                if (count > wetCount) GL11C.glDrawArrays(GL11C.GL_TRIANGLES, wetCount, count - wetCount);
            }
            // The water's floor laid into far terrain's depth.
            attach(farDepth, 0);
            GL11C.glDepthFunc(GL11C.GL_ALWAYS);
            place(deepen, view, far);
            matrix(deepen, "earth_GameProjection", game);
            uniform(deepen, "earth_GameSteps", STEPS);
            uniform(deepen, "earth_GameNear", GAME_NEAR);
            GL20C.glUniform2f(GL20C.glGetUniformLocation(deepen, "earth_NearFar"), FAR_NEAR, FarRenderer.depthFar());
            double[] gameLinear = FarPlainDepth.depthLinear(game), farLinear = FarPlainDepth.depthLinear(far);
            GL20C.glUniform2f(GL20C.glGetUniformLocation(deepen, "earth_GameDepthShift"),
                    (float) (1.0 + gameLinear[0]), (float) gameLinear[1]);
            textures(deepen, gameDepth, faces);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, wetCount);
            // The nearer of the game's depth and far terrain's, then copied as it is before the water.
            attach(scratch, 0);
            GL20C.glUseProgram(merge);
            matrix(merge, "earth_FarInverse", new Matrix4f(far).invert());
            matrix(merge, "earth_GameProjection", game);
            uniform(merge, "earth_GameSteps", STEPS);
            GL20C.glUniform4f(GL20C.glGetUniformLocation(merge, "earth_DepthShift"), (float) (1.0 + gameLinear[0]),
                    (float) gameLinear[1], (float) (1.0 + farLinear[0]), (float) farLinear[1]);
            textures(merge, gameDepth, farDepth);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, copy);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, held, 0);
            GL20C.glDrawBuffers(GL11C.GL_NONE);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, copy);
            GL11C.glReadBuffer(GL11C.GL_NONE);
            assertEquals(GL30C.GL_FRAMEBUFFER_COMPLETE, GL30C.glCheckFramebufferStatus(GL30C.GL_DRAW_FRAMEBUFFER));
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, target);
            GL30C.glBlitFramebuffer(0, 0, WIDTH, HEIGHT, 0, 0, WIDTH, HEIGHT, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
            GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, target);
            before = read(held);
            // The water's colour, as FarRenderer draws it under a pack.
            attach(scratch, colour);
            GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
            GL11C.glDepthFunc(GL11C.GL_LESS);
            GL11C.glEnable(GL11C.GL_POLYGON_OFFSET_FILL);
            GL11C.glPolygonOffset(-0.01F, -2.0F);
            place(colouring, view, moved);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, wetCount);
            GL11C.glDisable(GL11C.GL_POLYGON_OFFSET_FILL);
            wet = drawn();
            after = read(scratch);

            // The jittered water as it rasterizes, without the offset: what a later draw on the same plane brings.
            int exact = depth(GL30C.GL_DEPTH_COMPONENT32F);
            attach(exact, 0);
            GL11C.glClear(GL11C.GL_DEPTH_BUFFER_BIT);
            place(colouring, view, moved);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, wetCount);
            truth = read(exact);
            GL11C.glDeleteTextures(exact);
            // The water's own depth everywhere, then the old second draw, which leaves out what lies behind far terrain.
            for (int[] pass : new int[][] {{own, empty}, {second, farDepth}}) {
                attach(pass[0], 0);
                place(surface, view, game);
                surfaceUniforms(surface, game);
                textures(surface, gameDepth, pass[1]);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, wetCount);
            }
            again = read(second);
            attach(moved24, 0);
            GL20C.glUseProgram(offsetDepth);
            uniform(offsetDepth, "earth_GameSteps", STEPS);
            textures(offsetDepth, scratch, held);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
            offset = read(moved24);
            // What the surface draw covers by itself, for counting what the moved-back depth is left to fill.
            attach(alone, 0);
            if (drawn) surfaceDraw(view, game, scratch, held, wetCount, jx, jy);
            surfaceOnly = read(alone);
            // As FarLod.endWater does under Photon.
            attach(ours, mark);
            GL30C.glClearBufferfv(GL11C.GL_COLOR, 0, new float[4]);
            if (drawn) surfaceDraw(view, game, scratch, held, wetCount, jx, jy);
            attach(ours, 0);
            textures(drawnRest, scratch, held);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE2);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, mark);
            GL20C.glUniform1i(GL20C.glGetUniformLocation(drawnRest, "earth_Mark"), 2);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
            uniform(drawnRest, "earth_GameSteps", STEPS);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
            kept = read(ours);

            // Water drawn afterwards on the same plane, as the near water and the zoom patch are.
            boolean[][] passes = new boolean[3][];
            int[] under = {second, moved24, ours};
            GL11C.glDepthFunc(GL11C.GL_LEQUAL);
            GL11C.glDepthMask(false);
            for (int i = 0; i < under.length; i++) {
                attach(under[i], colour);
                GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
                place(colouring, view, moved);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, wetCount);
                passes[i] = drawn();
            }
            int behindBlock = 0, shifted = 0, drewThrough = 0;
            if (block > 0) {
                float[] blockDepth = read(gameDepth);
                attach(ours, colour);
                GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
                place(colouring, view, moved);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, count + 6, 6);
                boolean[] face = drawn();
                for (int i = 0; i < PIXELS; i++) {
                    if (!wet[i] || !(truth[i] > blockDepth[i])) continue;
                    behindBlock++;
                    if (kept[i] != blockDepth[i]) shifted++;
                    if (face[i]) drewThrough++;
                }
            }
            hidden = behindBlock;
            this.moved = shifted;
            through = drewThrough;
            GL11C.glDepthMask(true);
            int a = 0, o = 0, k = 0, lost = 0;
            for (int i = 0; i < PIXELS; i++) {
                if (passes[0][i]) a++;
                if (passes[1][i]) o++;
                if (passes[2][i]) k++;
                if (passes[0][i] && !passes[2][i]) lost++;
            }
            passAgain = a;
            passOffset = o;
            passKept = k;
            lostPasses = lost;
            assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());

            for (int texture : new int[] {gameDepth, farDepth, faces, scratch, held, empty, own, second, moved24, ours, alone, mark, colour})
                GL11C.glDeleteTextures(texture);
            GL30C.glDeleteFramebuffers(target);
            GL30C.glDeleteFramebuffers(copy);
            GL15C.glDeleteBuffers(buffer);
        }

        /** Blocks ahead of the camera that a stored depth stands for. */
        double distance(float depth) { return game.m32() / (2.0 * depth - 1.0 + game.m22()); }
    }

    private static void surfaceDraw(Matrix4f view, Matrix4f game, int scratch, int held, int count, float jx, float jy) {
        textures(jitteredSurface, scratch, held);
        place(jitteredSurface, view, game);
        surfaceUniforms(jitteredSurface, game);
        GL20C.glUniform2f(GL20C.glGetUniformLocation(jitteredSurface, "testJitter"), 2 * jx / WIDTH, 2 * jy / HEIGHT);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, HALF ? 3 : count);
    }

    private static void surfaceUniforms(int program, Matrix4f game) {
        matrix(program, "earth_GameProjection", game);
        uniform(program, "earth_GameSteps", STEPS);
        GL20C.glUniform2f(GL20C.glGetUniformLocation(program, "earth_NearFar"), FAR_NEAR, FarRenderer.depthFar());
    }

    private static boolean[] drawn() {
        ByteBuffer pixels = BufferUtils.createByteBuffer(PIXELS * 4);
        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        boolean[] drawn = new boolean[PIXELS];
        for (int i = 0; i < PIXELS; i++) drawn[i] = pixels.get(i * 4) != 0;
        return drawn;
    }

    private static void quad(FloatBuffer out, float x0, float y, float z0, float x1, float y1, float z1) {
        out.put(new float[] {x0, y, z0, x1, y, z0, x1, y1, z1, x0, y, z0, x1, y1, z1, x0, y1, z1});
    }

    private static int depth(int format) {
        int texture = GL11C.glGenTextures();
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, format, WIDTH, HEIGHT, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, 0L);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        return texture;
    }

    private static void attach(int depth, int colour) {
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, colour, 0);
        GL20C.glDrawBuffers(colour == 0 ? GL11C.GL_NONE : GL30C.GL_COLOR_ATTACHMENT0);
        GL11C.glReadBuffer(colour == 0 ? GL11C.GL_NONE : GL30C.GL_COLOR_ATTACHMENT0);
    }

    private static void place(int program, Matrix4f view, Matrix4f projection) {
        GL20C.glUseProgram(program);
        matrix(program, "earth_ModelView", view);
        matrix(program, "earth_Projection", projection);
    }

    private static void matrix(int program, String name, Matrix4f value) {
        GL20C.glUniformMatrix4fv(GL20C.glGetUniformLocation(program, name), false, value.get(new float[16]));
    }

    private static void uniform(int program, String name, float value) {
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, name), value);
    }

    private static void textures(int program, int game, int far) {
        GL20C.glUseProgram(program);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE1);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, far);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, game);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(program, "earth_Game"), 0);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(program, "earth_Far"), 1);
    }

    private static float[] read(int depth) {
        attach(depth, 0);
        float[] values = new float[PIXELS];
        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, values);
        return values;
    }
}

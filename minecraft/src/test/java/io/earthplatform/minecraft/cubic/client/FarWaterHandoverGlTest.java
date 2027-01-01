package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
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
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;

/**
 * Far water against near water where the game's blocks end, without a shader pack, on the real driver
 * ({@code EARTH_GL_TESTS=1}). A disc of water drawn as the game draws it (the sprite times the biome tint, at the
 * sprite's opacity) lies in far water drawn with {@code earthplatform_water}, as the game loads its blocks in a circle: across
 * the edge no step may show, over a deep, dark bed or a bright shallow one. From high up, where no blocks' water is
 * loaded, far water must not look like near water under the camera.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarWaterHandoverGlTest {
    private static final int WIDTH = 960, HEIGHT = 540;
    /** Vanilla's water sprite: an even grey, as opaque as this everywhere. */
    private static final int GREY = 177, ALPHA = 180;
    /** The default ocean tint. */
    private static final float[] TINT = {63 / 255.0F, 118 / 255.0F, 228 / 255.0F};
    private static final float FAR = 4096;
    private static long window;

    @BeforeAll static void open() {
        far = near = 0;
        assertTrue(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(16, 16, "Far water hand-over check", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        GL30C.glBindVertexArray(GL30C.glGenVertexArrays());
    }

    @AfterAll static void close() {
        GL.setCapabilities(null);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    static String source(String name) throws IOException {
        try (InputStream in = FarWaterHandoverGlTest.class.getResourceAsStream("/assets/earthplatform/shaders/core/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static final String NEAR_VERTEX = """
            #version 330 core
            layout(location = 0) in vec3 at;
            uniform mat4 view;
            void main() { gl_Position = view * vec4(at, 1.0); }
            """;
    private static final String NEAR_FRAGMENT = """
            #version 330 core
            uniform vec4 water;
            out vec4 colour;
            void main() { colour = water; }
            """;

    /** A deep bed, unlit, and a bright shallow one; far water's vertex alpha says how deep it is. */
    private static final float[][] BEDS = {{0.02F, 0.02F, 0.02F, 252}, {0.85F, 0.79F, 0.60F, 192}};
    private static final String[] NAMES = {"deep", "shallow"};

    private static int far, near;

    private static void programs() throws IOException {
        if (far != 0) return;
        far = GlShaders.link(source("earthplatform_water.vsh"),
                FarWaterShader.injectDefine(source("earthplatform_water.fsh"), FarWaterShader.RUNTIME_FSH_HEADER), "far water");
        near = GlShaders.link(NEAR_VERTEX, NEAR_FRAGMENT, "near water");
        int target = GL30C.glGenFramebuffers();
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, target);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D,
                texture(WIDTH, HEIGHT, null), 0);
        GL11C.glViewport(0, 0, WIDTH, HEIGHT);
    }

    /** Looking down and ahead, or straight down, from over the middle of the disc. */
    private static Matrix4f view(float pitch) {
        return new Matrix4f().perspective((float) Math.toRadians(70), (float) WIDTH / HEIGHT, 0.5F, 8192)
                .rotateX((float) Math.toRadians(pitch));
    }

    /**
     * One frame from {@code up} blocks over the water: near water out to {@code reach}, when any is loaded, far water
     * beyond it (everywhere when none is), over a bed, with a water sprite of the given opacity.
     */
    private static ByteBuffer frame(Matrix4f view, float up, float reach, boolean loaded, float[] bed, int alpha) throws IOException {
        programs();
        int texel = alpha << 24 | GREY << 16 | GREY << 8 | GREY;
        int mean = FarFaces.waterMean((x, y) -> texel, 1, 1);
        float[] spriteMean = {(mean >> 16 & 255) / 255.0F, (mean >> 8 & 255) / 255.0F, (mean & 255) / 255.0F, (mean >>> 24) / 255.0F};
        int sprite = texture(1, 1, new int[] {GREY, GREY, GREY, alpha}), light = texture(1, 1, new int[] {255, 255, 255, 255});
        GL11C.glClearColor(bed[0], bed[1], bed[2], 1);
        GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
        GL11C.glEnable(GL11C.GL_BLEND);
        GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
        if (loaded) {
            float[] disc = ring(0, reach, up);
            int buffer = buffer(disc);
            GL20C.glUseProgram(near);
            matrix(near, "view", view);
            float grey = GREY / 255.0F;
            GL20C.glUniform4f(GL20C.glGetUniformLocation(near, "water"), grey * TINT[0], grey * TINT[1], grey * TINT[2], alpha / 255.0F);
            attribute(0, buffer);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, disc.length / 3);
            GL20C.glDisableVertexAttribArray(0);
            GL15C.glDeleteBuffers(buffer);
        }
        float[] around = ring(loaded ? reach : 0, FAR, up);
        int buffer = buffer(around);
        uniforms(far, view, sprite, light, up, reach, spriteMean);
        int position = GL20C.glGetAttribLocation(far, "Position");
        attribute(position, buffer);
        constants(far, spriteMean, bed[3] / 255.0F);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, around.length / 3);
        GL20C.glDisableVertexAttribArray(position);
        GL15C.glDeleteBuffers(buffer);
        GL11C.glDeleteTextures(sprite);
        GL11C.glDeleteTextures(light);
        ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        return pixels;
    }

    /** How far off the camera's foot the water under each pixel lies, or -1 where none shows. */
    private static float[] across(Matrix4f view, float up) {
        Matrix4f back = new Matrix4f(view).invert();
        float[] across = new float[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
            Vector4f point = new Vector4f((x + 0.5F) / WIDTH * 2 - 1, (y + 0.5F) / HEIGHT * 2 - 1, 1, 1).mul(back);
            Vector3f ray = new Vector3f(point.x, point.y, point.z).div(point.w);
            across[y * WIDTH + x] = ray.y >= 0 ? -1 : (float) Math.hypot(ray.x, ray.z) * (-up / ray.y);
        }
        return across;
    }

    private static int off(ByteBuffer pixels, int i, float[] bed, int alpha) {
        int step = 0;
        for (int c = 0; c < 3; c++) {
            float expected = GREY / 255.0F * TINT[c] * (alpha / 255.0F) + bed[c] * (1 - alpha / 255.0F);
            step = Math.max(step, Math.abs((pixels.get(i * 4 + c) & 255) - Math.round(expected * 255)));
        }
        return step;
    }

    /** At the edge the water matches near water; well beyond it, unless seen from so low that it is all in a few rows of pixels, it has taken on the sky. */
    private static void edge(float up, int alpha, String name) throws IOException { edge(up, 128, alpha, 4, name); }

    private static void edge(float up, float reach, int alpha, int most, String name) throws IOException {
        Matrix4f view = view(22);
        float[] across = across(view, up);
        for (int b = 0; b < BEDS.length; b++) {
            ByteBuffer pixels = frame(view, up, reach, true, BEDS[b], alpha);
            if (name != null) picture(pixels, name + "-" + NAMES[b]);
            int edge = 0, outer = 0, worst = 0, farthest = 0;
            for (int i = 0; i < WIDTH * HEIGHT; i++) {
                if (across[i] > reach + 0.5F && across[i] < reach + 16) {
                    edge++;
                    worst = Math.max(worst, off(pixels, i, BEDS[b], alpha));
                } else if (across[i] > 640 && across[i] < 1536) {
                    outer++;
                    farthest = Math.max(farthest, off(pixels, i, BEDS[b], alpha));
                }
            }
            System.out.printf("FAR_WATER_HANDOVER %s bed, %.0f up, sprite opacity %d: far water differs from near water by at most "
                    + "%d/255 in %d pixels at the edge, %d/255 in %d pixels well beyond%n", NAMES[b], up, alpha, worst, edge, farthest, outer);
            assertTrue(edge > 500 && outer > 500, "both distances show");
            assertTrue(worst <= most, NAMES[b] + " water steps by " + worst + " at the edge");
            if (up >= 40) assertTrue(farthest > 20, "far out the water still takes on the sky");
        }
    }

    @Test void noStepShowsWhereTheGamesWaterEnds() throws IOException {
        edge(40, ALPHA, "water");
        edge(4, ALPHA, null);
    }

    /** The blocks end at a distance across, so from higher up their edge is further off: the far look had begun there, and a ring showed. */
    @Test void noStepShowsFromAbove() throws IOException {
        for (float reach : new float[] {64, 128, 192}) edge(HIGHEST, reach, ALPHA, 1, reach == 128 ? "water-above" : null);
    }

    private static final float HIGHEST = io.earthplatform.minecraft.cubic.Cubic.VERTICAL_RADIUS * 16;

    /** A cube stays until the eye is more than one past the reach from it, so climbing away its water lies there up to two cubes further: a ring of far look had begun round it. */
    @Test void noStepShowsWhileClimbingAway() throws IOException {
        for (float up : new float[] {HIGHEST + 8, HIGHEST + 16, HIGHEST + 32}) for (float reach : new float[] {96, 192}) edge(up, reach, ALPHA, 1, null);
    }

    /** A resource pack's clear water stays as clear up to the edge. */
    @Test void noStepShowsInClearWater() throws IOException {
        edge(4, 80, null);
        edge(40, 80, null);
    }

    @Test void fromHighUpTheWaterUnderTheCameraIsFarWater() throws IOException {
        float up = 400, reach = 192;
        Matrix4f view = view(90);
        float[] across = across(view, up);
        ByteBuffer pixels = frame(view, up, reach, false, BEDS[0], ALPHA);
        picture(pixels, "water-high");
        double[] middle = mean(pixels, across, 0, 60), rim = mean(pixels, across, 2 * reach - 30, 2 * reach + 30);
        System.out.printf("FAR_WATER_HANDOVER %.0f up: under the camera %.0f,%.0f,%.0f, at %.0f blocks %.0f,%.0f,%.0f%n",
                up, middle[0], middle[1], middle[2], 2 * reach, rim[0], rim[1], rim[2]);
        for (int c = 0; c < 3; c++) assertEquals(rim[c], middle[c], 8, "a patch of other water follows the camera");
    }

    /** Over a bright bank from a height no blocks' water reaches up to: a gray-green disc in near water's colour lay under the camera, in turquoise. */
    @Test void noDiscLiesUnderTheCameraOverABank() throws IOException {
        Matrix4f view = view(90);
        double[] higher = mean(frame(view, 400, 192, false, BEDS[1], ALPHA), across(view, 400), 0, 40);
        for (float up : new float[] {150, 200, 288}) {
            double[] middle = mean(frame(view, up, 192, false, BEDS[1], ALPHA), across(view, up), 0, 40);
            System.out.printf("FAR_WATER_HANDOVER over a bank: under the camera %.0f,%.0f,%.0f from %.0f up, %.0f,%.0f,%.0f from 400%n",
                    middle[0], middle[1], middle[2], up, higher[0], higher[1], higher[2]);
            for (int c = 0; c < 3; c++) assertEquals(higher[c], middle[c], 8, "a disc follows the camera");
        }
    }

    private static double[] mean(ByteBuffer pixels, float[] across, float from, float to) {
        double[] sum = new double[3];
        int count = 0;
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            if (across[i] < from || across[i] > to) continue;
            count++;
            for (int c = 0; c < 3; c++) sum[c] += pixels.get(i * 4 + c) & 255;
        }
        assertTrue(count > 100, "the water shows");
        for (int c = 0; c < 3; c++) sum[c] /= count;
        return sum;
    }

    @Test void theZoomPatchsShaderLinks() {
        GL20C.glDeleteProgram(GlShaders.link(ZoomPatchShader.vertex("#version 330 core\n"), ZoomPatchShader.fragment("#version 330 core\n", true), "zoom patch"));
    }

    /** What the shader costs a frame: 200 screenfuls of far water. */
    @Test void timesAScreenfulOfFarWater() throws IOException {
        Matrix4f view = view(22);
        frame(view, 40, 128, false, BEDS[0], ALPHA);
        float[] full = ring(0, FAR, 40);
        int buffer = buffer(full), position = GL20C.glGetAttribLocation(far, "Position");
        int sprite = texture(1, 1, new int[] {GREY, GREY, GREY, ALPHA}), light = texture(1, 1, new int[] {255, 255, 255, 255});
        uniforms(far, view, sprite, light, 40, 128, new float[] {GREY / 255.0F, GREY / 255.0F, GREY / 255.0F, ALPHA / 255.0F});
        attribute(position, buffer);
        int query = GL33C.glGenQueries();
        long best = Long.MAX_VALUE;
        for (int round = 0; round < 5; round++) {
            GL33C.glBeginQuery(GL33C.GL_TIME_ELAPSED, query);
            for (int i = 0; i < 200; i++) GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, full.length / 3);
            GL33C.glEndQuery(GL33C.GL_TIME_ELAPSED);
            best = Math.min(best, GL33C.glGetQueryObjectui64(query, GL33C.GL_QUERY_RESULT));
        }
        GL20C.glDisableVertexAttribArray(position);
        System.out.printf("FAR_WATER_HANDOVER 200 screenfuls %.2f ms%n", best / 1e6);
    }

    private static void uniforms(int program, Matrix4f view, int sprite, int light, float up, float reach, float[] mean) {
        GL20C.glUseProgram(program);
        matrix(program, "ModelViewMat", new Matrix4f());
        matrix(program, "ProjMat", view);
        set(program, "ChunkOffset", 0, 0, 0);
        set(program, "ColorModulator", 1, 1, 1, 1);
        set(program, "FogStart", 1e8F);
        set(program, "FogEnd", 2e8F);
        set(program, "FogColor", 0.72F, 0.82F, 1.0F, 1);
        set(program, "EarthFlat", 1e8F);
        set(program, "EarthHaze", 2.5F / FAR);
        set(program, "VerticalView", -1e7F, -1e7F, 1e7F, 1e7F);
        set(program, "EarthSun", 0.35F, 0.88F, 0.32F, 0.85F);
        set(program, "EarthCamera", 0, 62 + up, 0, 0);
        set(program, "EarthEdge", FAR);
        set(program, "EarthNearReach", reach);
        set(program, "EarthWaterSprite", 0, 0, 1, 1);
        set(program, "EarthWaterMean", mean[0], mean[1], mean[2], mean[3]);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE2);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, light);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, sprite);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(program, "Sampler0"), 0);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(program, "Sampler2"), 2);
    }

    /** The vertex data every far water vertex here shares: the mesher's colour (the sprite's mean times the tint), and full sky light. */
    private static void constants(int program, float[] mean, float depth) {
        int at = GL20C.glGetAttribLocation(program, "Color");
        if (at >= 0) GL20C.glVertexAttrib4f(at, mean[0] * TINT[0], mean[1] * TINT[1], mean[2] * TINT[2], depth);
        at = GL20C.glGetAttribLocation(program, "UV2");
        if (at >= 0) GL30C.glVertexAttribI2i(at, 240, 240);
        at = GL20C.glGetAttribLocation(program, "Normal");
        if (at >= 0) GL20C.glVertexAttrib3f(at, 0, 1, 0);
    }

    static void set(int program, String name, float... v) {
        int at = GL20C.glGetUniformLocation(program, name);
        if (at < 0) return;
        if (v.length == 1) GL20C.glUniform1f(at, v[0]);
        else if (v.length == 3) GL20C.glUniform3f(at, v[0], v[1], v[2]);
        else GL20C.glUniform4f(at, v[0], v[1], v[2], v[3]);
    }

    static void matrix(int program, String name, Matrix4f m) {
        GL20C.glUniformMatrix4fv(GL20C.glGetUniformLocation(program, name), false, m.get(BufferUtils.createFloatBuffer(16)));
    }

    /** Triangles on the water's plane, {@code up} below the camera, between two circles round its foot. */
    static float[] ring(float inner, float outer, float up) {
        int sides = 360;
        float[] out = new float[sides * 18];
        for (int i = 0, at = 0; i < sides; i++) {
            double a = i * 2 * Math.PI / sides, b = (i + 1) * 2 * Math.PI / sides;
            float[][] corners = {{inner, (float) a}, {outer, (float) a}, {outer, (float) b}, {inner, (float) a}, {outer, (float) b}, {inner, (float) b}};
            for (float[] corner : corners) {
                out[at++] = corner[0] * (float) Math.cos(corner[1]);
                out[at++] = -up;
                out[at++] = corner[0] * (float) Math.sin(corner[1]);
            }
        }
        return out;
    }

    static int buffer(float[] data) {
        int buffer = GL15C.glGenBuffers();
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, buffer);
        GL15C.glBufferData(GL15C.GL_ARRAY_BUFFER, data, GL15C.GL_STATIC_DRAW);
        return buffer;
    }

    static void attribute(int at, int buffer) {
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, buffer);
        GL20C.glEnableVertexAttribArray(at);
        GL20C.glVertexAttribPointer(at, 3, GL11C.GL_FLOAT, false, 0, 0);
    }

    static int texture(int width, int height, int[] texel) {
        int texture = GL11C.glGenTextures();
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
        ByteBuffer data = null;
        if (texel != null) {
            data = BufferUtils.createByteBuffer(4);
            for (int v : texel) data.put((byte) v);
            data.flip();
        }
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, width, height, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, data);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        return texture;
    }

    /** Writes the frame to the folder named by {@code EARTH_WATER_PICTURES}, when set. */
    private static void picture(ByteBuffer pixels, String name) throws IOException {
        String folder = System.getenv("EARTH_WATER_PICTURES");
        if (folder == null) return;
        var image = new java.awt.image.BufferedImage(WIDTH, HEIGHT, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
            int i = (y * WIDTH + x) * 4;
            image.setRGB(x, HEIGHT - 1 - y, (pixels.get(i) & 255) << 16 | (pixels.get(i + 1) & 255) << 8 | pixels.get(i + 2) & 255);
        }
        javax.imageio.ImageIO.write(image, "png", new java.io.File(folder, name + ".png"));
    }
}

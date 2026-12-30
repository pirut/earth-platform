package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Matrix4f;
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
import org.lwjgl.opengl.GL31C;

/** How far a far face reaches past its edges, drawn by the real vertex shader on the driver, with {@code EARTH_GL_TESTS=1}. */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarFaceGrowGlTest {
    /** Pixels across the view, which is as many blocks, so a pixel is a block; and how many blocks a face here reaches out. */
    private static final int SIZE = 64;
    private static final float GROWN = 3.0F;
    private static long window;

    @BeforeAll static void open() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(SIZE, SIZE, "Far face check", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    @AfterAll static void close() {
        GL.setCapabilities(null);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    /** The pixels a face covers, as {first column, last column, first row, last row}, seen square on. */
    private static int[] drawn(int face, int[] quad, Matrix4f view) {
        String fragment = "#version 330 core\nout vec4 colour; void main() { colour = vec4(1.0); }";
        int program = GlShaders.link("#version 330 core\n" + FarShaders.VERTEX, fragment, "far face");
        int vao = GL30C.glGenVertexArrays();
        GL30C.glBindVertexArray(vao);
        int quads = GL15C.glGenBuffers(), columns = GL15C.glGenBuffers();
        int quadTexture = GL11C.glGenTextures(), columnTexture = GL11C.glGenTextures();
        texels(GL13C.GL_TEXTURE0, quads, quadTexture, GL30C.GL_RGBA32UI, quad);
        // The column slot: its corner in the world, and its level.
        texels(GL13C.GL_TEXTURE1, columns, columnTexture, GL30C.GL_RGBA32I, new int[] {0, 0, 0, 0});
        GL20C.glUseProgram(program);
        GL20C.glUniform1i(at(program, "earth_Quads"), 0);
        GL20C.glUniform1i(at(program, "earth_Columns"), 1);
        GL20C.glUniformMatrix4fv(at(program, "earth_ModelView"), false, view.get(new float[16]));
        float half = SIZE / 2.0F;
        GL20C.glUniformMatrix4fv(at(program, "earth_Projection"), false, new Matrix4f().ortho(-half, half, -half, half, -1000, 1000).get(new float[16]));
        GL30C.glUniform3i(at(program, "earth_CameraBlock"), 0, 0, 0);
        // As far as earth_Grow times the distance to the corner: the corners lie about 30 blocks off.
        GL20C.glUniform1f(at(program, "earth_Grow"), GROWN / 30.0F);
        GL20C.glUniform1f(at(program, "earth_GrowUp"), GROWN / 32.0F / 30.0F);
        GL11C.glViewport(0, 0, SIZE, SIZE);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glClearColor(0, 0, 0, 0);
        GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 6);
        java.nio.ByteBuffer pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
        GL11C.glReadPixels(0, 0, SIZE, SIZE, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        int[] box = {SIZE, -1, SIZE, -1};
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) if (pixels.get((y * SIZE + x) * 4) != 0) {
            box[0] = Math.min(box[0], x);
            box[1] = Math.max(box[1], x);
            box[2] = Math.min(box[2], y);
            box[3] = Math.max(box[3], y);
        }
        GL20C.glUseProgram(0);
        GL30C.glDeleteVertexArrays(vao);
        GL15C.glDeleteBuffers(quads);
        GL15C.glDeleteBuffers(columns);
        GL11C.glDeleteTextures(quadTexture);
        GL11C.glDeleteTextures(columnTexture);
        GL20C.glDeleteProgram(program);
        assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError(), "face " + face);
        return box;
    }

    private static void texels(int unit, int buffer, int texture, int format, int[] data) {
        GL13C.glActiveTexture(unit);
        GL15C.glBindBuffer(GL31C.GL_TEXTURE_BUFFER, buffer);
        GL15C.glBufferData(GL31C.GL_TEXTURE_BUFFER, data, GL15C.GL_STATIC_DRAW);
        GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, texture);
        GL31C.glTexBuffer(GL31C.GL_TEXTURE_BUFFER, format, buffer);
    }

    private static int at(int program, String uniform) {
        int location = GL20C.glGetUniformLocation(program, uniform);
        assertNotEquals(-1, location, uniform);
        return location;
    }

    /** A face 16 blocks wide from column voxel (0, 0), its foot at height 0: {@code extent} as the face keeps it. */
    private static int[] quad(int face, int extent) { return new int[] {face << 10 | 15 << 13, 0, extent, 0}; }

    @Test void aSideReachesPastItsEndsAndFootButNotAboveItsTop() {
        // Seen from the south and from the east: x, or z, across the view and height up it, the face in the middle.
        Matrix4f south = new Matrix4f().translation(-8, -8, 0);
        Matrix4f east = new Matrix4f().rotationY((float) (-Math.PI / 2)).translate(0, -8, -8);
        for (int face = 2; face < 6; face++) {
            int[] box = drawn(face, quad(face, 16 * 16), face < 4 ? south : east);
            // 16 blocks of face in the middle 16 pixels of 64 are pixels 24 to 39.
            assertEquals(39, box[3], "the top row of face " + face);
            assertTrue(box[2] <= 22, "face " + face + " still reaches below: " + box[2]);
            assertTrue(box[0] <= 22 && box[1] >= 41, "face " + face + " still reaches sideways: " + box[0] + " to " + box[1]);
        }
    }

    @Test void theGroundReachesPastAllItsEdges() {
        Matrix4f above = new Matrix4f().rotationX((float) (Math.PI / 2)).translate(-8, 0, -8);
        int[] box = drawn(1, quad(1, 15), above);
        assertTrue(box[0] <= 22 && box[1] >= 41 && box[2] <= 22 && box[3] >= 41, java.util.Arrays.toString(box));
    }

    /**
     * A wall and the ground above it, seen all but level with that ground, where the ground's own reach has no height
     * on screen. The top is 64 blocks wide and the wall under it four faces of 16, so vertex snapping puts their edges
     * apart by a little, and without enough upward reach the pixel between is left to the sky. The last two views are
     * small targets with a wide field of view, where the reach past an edge is held at its cap.
     */
    @Test void noPinholeWhereTheGroundIsSeenAlmostLevel() {
        assertNoPinhole(1920, 1080, 70, 20, 890.89, 1.5);
        assertNoPinhole(640, 360, 110, 24, 449, 0.5);
        assertNoPinhole(320, 240, 110, 24, 449, 0.5);
    }

    /**
     * The camera centred on the wall, {@code distance} blocks off it, at the heights that put the edge {@code below}
     * pixels under the horizon (a pixel row's centre) and a little to each side of that.
     */
    private static void assertNoPinhole(int width, int height, int fov, int yaw, double distance, double below) {
        int row = (int) Math.floor(height / 2.0 - below), slots = 50;
        int program = GlShaders.link("#version 330 core\n" + FarShaders.VERTEX,
                "#version 330 core\nout vec4 colour; void main() { colour = vec4(1.0); }", "far face");
        int vao = GL30C.glGenVertexArrays();
        GL30C.glBindVertexArray(vao);
        // Slots of 16 by 16 voxels running away from the edge, far enough that the ground reaches up past the row.
        int[] columns = new int[slots * 4];
        for (int i = 0; i < slots; i++) {
            columns[i * 4 + 2] = -64 * (i + 1);
            columns[i * 4 + 3] = 2;
        }
        int[] quads = new int[(slots + 4) * 4];
        for (int i = 0; i < slots; i++) {
            quads[i * 4] = 1 << 10 | 15 << 13 | i << 25;
            quads[i * 4 + 2] = 15;
        }
        for (int i = 0; i < 4; i++) {
            // On the near edge of the first slot: 4 voxels wide, 16 blocks high, its top at the ground's height.
            quads[(slots + i) * 4] = i * 4 | 16 << 5 | 2 << 10 | 3 << 13;
            quads[(slots + i) * 4 + 1] = -16 * 16;
            quads[(slots + i) * 4 + 2] = 16 * 16;
        }
        int quadBuffer = GL15C.glGenBuffers(), columnBuffer = GL15C.glGenBuffers();
        int quadTexture = GL11C.glGenTextures(), columnTexture = GL11C.glGenTextures();
        texels(GL13C.GL_TEXTURE0, quadBuffer, quadTexture, GL30C.GL_RGBA32UI, quads);
        texels(GL13C.GL_TEXTURE1, columnBuffer, columnTexture, GL30C.GL_RGBA32I, columns);
        int target = GL30C.glGenFramebuffers(), colour = GL30C.glGenRenderbuffers();
        GL30C.glBindRenderbuffer(GL30C.GL_RENDERBUFFER, colour);
        GL30C.glRenderbufferStorage(GL30C.GL_RENDERBUFFER, GL11C.GL_RGBA8, width, height);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, target);
        GL30C.glFramebufferRenderbuffer(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_RENDERBUFFER, colour);
        GL20C.glUseProgram(program);
        GL20C.glUniform1i(at(program, "earth_Quads"), 0);
        GL20C.glUniform1i(at(program, "earth_Columns"), 1);
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(fov), (float) width / height, 0.05F, 10000);
        GL20C.glUniformMatrix4fv(at(program, "earth_Projection"), false, projection.get(new float[16]));
        GL20C.glUniformMatrix4fv(at(program, "earth_ModelView"), false,
                new Matrix4f().rotationY((float) Math.toRadians(yaw)).get(new float[16]));
        GL20C.glUniform1f(at(program, "earth_Grow"), FarGpu.grow(projection.m11(), height));
        GL20C.glUniform1f(at(program, "earth_GrowUp"), FarGpu.growUp(projection.m11(), height));
        int away = (int) Math.ceil(distance);
        GL30C.glUniform3i(at(program, "earth_CameraBlock"), 32, 1, away);
        // Blocks of camera height to a pixel of the edge's place on screen.
        double blocks = distance * Math.cos(Math.toRadians(yaw)) / (projection.m11() * height / 2.0);
        GL11C.glViewport(0, 0, width, height);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glClearColor(0, 0, 0, 0);
        java.nio.ByteBuffer pixels = BufferUtils.createByteBuffer(width * 4);
        int holes = 0, seen = 0;
        // The camera's height in steps that move the edge under a fifth of a thousandth of a pixel, across the row's centre.
        for (int step = 0; step <= 500; step++) {
            double camera = (below + (step - 250) * 0.00016) * blocks;
            GL30C.glUniform3f(at(program, "earth_CameraFraction"), 0.0F, (float) (camera - 1.0), (float) (distance - away));
            GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, quads.length / 4 * 6);
            GL11C.glReadPixels(0, row, width, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
            int first = -1, last = -1;
            for (int x = 0; x < width; x++) if (pixels.get(x * 4) != 0) {
                if (first < 0) first = x;
                last = x;
            }
            for (int x = first + 2; first >= 0 && x <= last - 2; x++) {
                seen++;
                if (pixels.get(x * 4) == 0) holes++;
            }
        }
        GL20C.glUseProgram(0);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
        GL30C.glDeleteFramebuffers(target);
        GL30C.glDeleteRenderbuffers(colour);
        GL30C.glDeleteVertexArrays(vao);
        GL15C.glDeleteBuffers(quadBuffer);
        GL15C.glDeleteBuffers(columnBuffer);
        GL11C.glDeleteTextures(quadTexture);
        GL11C.glDeleteTextures(columnTexture);
        GL20C.glDeleteProgram(program);
        assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
        String view = width + "x" + height + " at " + fov + " degrees";
        assertTrue(seen > 501 * 8, "the edge is on screen, " + view + ": " + seen);
        assertEquals(0, holes, "pixels of " + seen + " left open between the wall and the ground, " + view);
    }
}

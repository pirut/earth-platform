package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/**
 * Far water merged into rectangles of every size, drawn by the real water vertex shader on the driver, with
 * {@code EARTH_GL_TESTS=1}: no pixel of the sea shows what lies under it where rectangles meet mid-edge.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarWaterPinholeGlTest {
    private static final int WIDTH = 1920, HEIGHT = 1080;
    /** A level 3 column: 16 voxels of 8 blocks. */
    private static final int VOXEL = 8, COLUMN = 16 * VOXEL, ACROSS = 48, ALONG = 48;
    private static long window;

    @BeforeAll static void open() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(64, 64, "Far water check", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    @AfterAll static void close() {
        GL.setCapabilities(null);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    /** One column's sea, its voxels of a few depths, merged as {@link FarFaceMerger} merges: corners as {x, z} pairs. */
    private static List<float[]> column(Random random) {
        int[] ids = new int[256];
        for (int i = 0; i < 256; i++) ids[i] = 1 + (random.nextInt(6) == 0 ? random.nextInt(3) : 0);
        List<float[]> quads = new ArrayList<>();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int id = ids[z * 16 + x];
            if (id == 0) continue;
            int width = 1;
            while (x + width < 16 && ids[z * 16 + x + width] == id) width++;
            int depth = 1;
            rows:
            while (z + depth < 16) {
                for (int k = 0; k < width; k++) if (ids[(z + depth) * 16 + x + k] != id) break rows;
                depth++;
            }
            for (int t = 0; t < depth; t++) for (int k = 0; k < width; k++) ids[(z + t) * 16 + x + k] = 0;
            float x0 = x * VOXEL, z0 = z * VOXEL, x1 = x0 + width * VOXEL, z1 = z0 + depth * VOXEL;
            // Corners in the order FarColumnMesh#face writes a top.
            quads.add(new float[] {x0, z0, x0, z1, x1, z1, x1, z0});
        }
        return quads;
    }

    /** Pixels showing the red behind the sea, among those {@code near} to {@code far} blocks off. */
    private static int holes(float height, float yaw, float near, float far) throws IOException {
        String vertex;
        try (var in = FarWaterPinholeGlTest.class.getClassLoader().getResourceAsStream("assets/earthplatform/shaders/core/earthplatform_water.vsh")) {
            vertex = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int program = GlShaders.link(vertex, "#version 150\nout vec4 colour; void main() { colour = vec4(1.0); }", "far water");
        int framebuffer = GL30C.glGenFramebuffers(), colour = GL30C.glGenRenderbuffers();
        GL30C.glBindRenderbuffer(GL30C.GL_RENDERBUFFER, colour);
        GL30C.glRenderbufferStorage(GL30C.GL_RENDERBUFFER, GL11C.GL_RGBA8, WIDTH, HEIGHT);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        GL30C.glFramebufferRenderbuffer(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_RENDERBUFFER, colour);
        int vao = GL30C.glGenVertexArrays(), vertices = GL15C.glGenBuffers(), elements = GL15C.glGenBuffers();
        GL30C.glBindVertexArray(vao);
        GL20C.glUseProgram(program);
        GL11C.glViewport(0, 0, WIDTH, HEIGHT);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glClearColor(1, 0, 0, 1);
        GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), (float) WIDTH / HEIGHT, 0.05F, 20000.0F);
        Matrix4f view = new Matrix4f().rotationY(yaw);
        GL20C.glUniformMatrix4fv(GL20C.glGetUniformLocation(program, "ProjMat"), false, projection.get(new float[16]));
        GL20C.glUniformMatrix4fv(GL20C.glGetUniformLocation(program, "ModelViewMat"), false, view.get(new float[16]));
        // The same share of a pixel the game asks for.
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, "EarthGrow"), FarWaterShader.grow(projection.m11(), HEIGHT));
        int position = GL20C.glGetAttribLocation(program, "Position"), normal = GL20C.glGetAttribLocation(program, "Normal");
        int offset = GL20C.glGetUniformLocation(program, "ChunkOffset");
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, vertices);
        GL20C.glEnableVertexAttribArray(position);
        GL20C.glVertexAttribPointer(position, 3, GL11C.GL_FLOAT, false, 12, 0L);
        if (normal >= 0) GL20C.glVertexAttrib3f(normal, 0, 1, 0);
        GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, elements);
        Random random = new Random(7);
        // A camera a little off the blocks' corners, as a player stands.
        float cameraX = 37.31F, cameraZ = 11.77F;
        for (int cz = -ALONG; cz < ALONG; cz++) for (int cx = -ACROSS; cx < ACROSS; cx++) {
            List<float[]> quads = column(random);
            float[] data = new float[quads.size() * 12];
            int[] indices = new int[quads.size() * 6];
            for (int q = 0; q < quads.size(); q++) {
                for (int corner = 0; corner < 4; corner++) {
                    data[q * 12 + corner * 3] = quads.get(q)[corner * 2];
                    data[q * 12 + corner * 3 + 2] = quads.get(q)[corner * 2 + 1];
                }
                int[] order = {0, 1, 2, 2, 3, 0};
                for (int i = 0; i < 6; i++) indices[q * 6 + i] = q * 4 + order[i];
            }
            GL15C.glBufferData(GL15C.GL_ARRAY_BUFFER, data, GL15C.GL_STREAM_DRAW);
            GL15C.glBufferData(GL15C.GL_ELEMENT_ARRAY_BUFFER, indices, GL15C.GL_STREAM_DRAW);
            GL20C.glUniform3f(offset, cx * COLUMN - cameraX, -height, cz * COLUMN - cameraZ);
            GL11C.glDrawElements(GL11C.GL_TRIANGLES, indices.length, GL11C.GL_UNSIGNED_INT, 0L);
        }
        ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
        int holes = 0;
        // Rows below the horizon where the sea in the middle of the view lies between near and far blocks off.
        int top = (int) (HEIGHT / 2.0F - projection.m11() * height / far * HEIGHT / 2.0F);
        int bottom = (int) Math.max(0, HEIGHT / 2.0F - projection.m11() * height / near * HEIGHT / 2.0F);
        for (int y = bottom; y < top; y++) for (int x = 0; x < WIDTH; x++) {
            if ((pixels.get((y * WIDTH + x) * 4 + 1) & 255) < 128) holes++;
        }
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
        GL30C.glDeleteFramebuffers(framebuffer);
        GL30C.glDeleteRenderbuffers(colour);
        GL30C.glDeleteVertexArrays(vao);
        GL15C.glDeleteBuffers(vertices);
        GL15C.glDeleteBuffers(elements);
        GL20C.glDeleteProgram(program);
        return holes;
    }

    @Test void noPinholeWhereMergedWaterMeetsMidEdge() throws IOException {
        int total = 0;
        StringBuilder found = new StringBuilder();
        for (float height : new float[] {12, 40, 300, 1400}) for (float yaw : new float[] {0, 0.3F, 0.785F, 1.4F}) {
            int holes = holes(height, yaw, height * 2, 2500);
            total += holes;
            found.append(height).append(" up, yaw ").append(yaw).append(": ").append(holes).append("; ");
        }
        System.out.println("far water pinholes " + total + ": " + found);
        assertEquals(0, total, found.toString());
    }
}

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
 * {@code EARTH_GL_TESTS=1}: no pixel of the sea shows what lies under it where rectangles meet mid-edge, and no long line of it is drawn twice.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarWaterPinholeGlTest {
    private static final int WIDTH = 1920, HEIGHT = 1080;
    /** A level 3 column: 16 voxels of 8 blocks. */
    private static final int VOXEL = 8, ACROSS = 48, ALONG = 48;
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
    private static List<float[]> column(Random random, int voxel) {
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
            float x0 = x * voxel, z0 = z * voxel, x1 = x0 + width * voxel, z1 = z0 + depth * voxel;
            // Corners in the order FarColumnMesh#face writes a top.
            quads.add(new float[] {x0, z0, x0, z1, x1, z1, x1, z0});
        }
        return quads;
    }

    /** A camera over a sea of one detail level, and the ground it looks at. */
    private static final class Scene {
        int width = WIDTH, height = HEIGHT, voxel = VOXEL, across = ACROSS, from = -ALONG, to = ALONG;
        float up, yaw, pitch, fov = 70.0F, near = 0.05F, far = 20000.0F, curve;
        /** Where the camera stands within the sea's blocks. */
        float cameraZ = 11.77F;
        /** The sea between these distances ahead is checked, by the row of pixels; all of the screen with no far one. */
        float nearest, farthest;

        Scene(float up, float yaw) {
            this.up = up;
            this.yaw = yaw;
        }

        Scene between(float nearest, float farthest) {
            this.nearest = nearest;
            this.farthest = farthest;
            return this;
        }
    }

    /**
     * @param holes pixels showing the red behind the sea
     * @param rows  rows of pixels checked
     * @param twice the longest run along a row of pixels drawn twice
     */
    private record Seen(int holes, int rows, int twice) {}

    private static Seen draw(Scene scene) throws IOException {
        String vertex;
        try (var in = FarWaterPinholeGlTest.class.getClassLoader().getResourceAsStream("assets/earthplatform/shaders/core/earthplatform_water.vsh")) {
            vertex = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int program = GlShaders.link(vertex, "#version 150\nout vec4 colour; void main() { colour = vec4(0.0, 0.25, 0.0, 1.0); }", "far water");
        int framebuffer = GL30C.glGenFramebuffers(), colour = GL30C.glGenRenderbuffers();
        GL30C.glBindRenderbuffer(GL30C.GL_RENDERBUFFER, colour);
        GL30C.glRenderbufferStorage(GL30C.GL_RENDERBUFFER, GL11C.GL_RGBA8, scene.width, scene.height);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        GL30C.glFramebufferRenderbuffer(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_RENDERBUFFER, colour);
        int vao = GL30C.glGenVertexArrays(), vertices = GL15C.glGenBuffers(), elements = GL15C.glGenBuffers();
        GL30C.glBindVertexArray(vao);
        GL20C.glUseProgram(program);
        GL11C.glViewport(0, 0, scene.width, scene.height);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glEnable(GL11C.GL_BLEND);
        GL11C.glBlendFunc(GL11C.GL_ONE, GL11C.GL_ONE);
        GL11C.glClearColor(1, 0, 0, 1);
        GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(scene.fov), (float) scene.width / scene.height, scene.near, scene.far);
        Matrix4f view = new Matrix4f().rotationX(scene.pitch).rotateY(scene.yaw);
        GL20C.glUniformMatrix4fv(GL20C.glGetUniformLocation(program, "ProjMat"), false, projection.get(new float[16]));
        GL20C.glUniformMatrix4fv(GL20C.glGetUniformLocation(program, "ModelViewMat"), false, view.get(new float[16]));
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, "EarthCurvature"), scene.curve);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, "EarthFlat"), (float) EarthView.FLAT);
        // The same share of a pixel the game asks for.
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, "EarthGrow"), FarWaterShader.grow(projection.m11(), scene.height));
        int position = GL20C.glGetAttribLocation(program, "Position"), normal = GL20C.glGetAttribLocation(program, "Normal");
        int offset = GL20C.glGetUniformLocation(program, "ChunkOffset");
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, vertices);
        GL20C.glEnableVertexAttribArray(position);
        GL20C.glVertexAttribPointer(position, 3, GL11C.GL_FLOAT, false, 12, 0L);
        if (normal >= 0) GL20C.glVertexAttrib3f(normal, 0, 1, 0);
        GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, elements);
        Random random = new Random(7);
        // A camera a little off the blocks' corners, as a player stands.
        float cameraX = 37.31F, cameraZ = scene.cameraZ;
        for (int cz = scene.from; cz < scene.to; cz++) for (int cx = -scene.across; cx < scene.across; cx++) {
            List<float[]> quads = column(random, scene.voxel);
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
            GL20C.glUniform3f(offset, cx * 16 * scene.voxel - cameraX, -scene.up, cz * 16 * scene.voxel - cameraZ);
            GL11C.glDrawElements(GL11C.GL_TRIANGLES, indices.length, GL11C.GL_UNSIGNED_INT, 0L);
        }
        ByteBuffer pixels = BufferUtils.createByteBuffer(scene.width * scene.height * 4);
        GL11C.glReadPixels(0, 0, scene.width, scene.height, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
        GL11C.glDisable(GL11C.GL_BLEND);
        int holes = 0, rows = 0, twice = 0;
        for (int y = 0; y < scene.height; y++) {
            if (scene.farthest > 0) {
                // How far off flat sea is at the middle of this row of a level view.
                double below = scene.height / 2.0 - (y + 0.5);
                double distance = below > 0 ? projection.m11() * scene.up * scene.height / 2.0 / below : -1;
                if (distance < scene.nearest || distance > scene.farthest) continue;
            }
            rows++;
            int run = 0;
            for (int x = 0; x < scene.width; x++) {
                int green = pixels.get((y * scene.width + x) * 4 + 1) & 255;
                if (green < 32) holes++;
                run = green > 96 ? run + 1 : 0;
                twice = Math.max(twice, run);
            }
        }
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
        GL30C.glDeleteFramebuffers(framebuffer);
        GL30C.glDeleteRenderbuffers(colour);
        GL30C.glDeleteVertexArrays(vao);
        GL15C.glDeleteBuffers(vertices);
        GL15C.glDeleteBuffers(elements);
        GL20C.glDeleteProgram(program);
        return new Seen(holes, rows, twice);
    }

    @Test void noPinholeWhereMergedWaterMeetsMidEdge() throws IOException {
        List<Scene> scenes = new ArrayList<>();
        for (float yaw : new float[] {0, 0.3F, 0.785F, 1.4F}) {
            for (float up : new float[] {12, 40, 300, 1400}) scenes.add(new Scene(up, yaw).between(up * 2, Math.max(2500, up * 2 + 400)));
            // A player on the shore, out to the first row of sea under the horizon.
            scenes.add(new Scene(1.62F, yaw).between(20, 6000));
        }
        int total = 0;
        StringBuilder found = new StringBuilder();
        for (Scene scene : scenes) {
            Seen seen = draw(scene);
            assertTrue(seen.rows > 0, "nothing checked " + scene.up + " up");
            total += seen.holes;
            found.append(scene.up).append(" up, yaw ").append(scene.yaw).append(": ").append(seen.holes).append("; ");
        }
        System.out.println("far water pinholes " + total + ": " + found);
        assertEquals(0, total, found.toString());
    }

    /**
     * A hair off due north or south, edges slope too little to see on screen and still have to be reached over. Each view
     * left holes with a level-edge limit of 1e-6: the first on an Apple M6, the second on an NVIDIA RTX 2080 Ti.
     */
    @Test void noPinholeAHairOffDueNorthOrSouth() throws IOException {
        for (float[] at : new float[][] {{0.000075F, 11.231005F}, {3.1417627F, 11.77F}}) {
            Scene scene = new Scene(1.62F, at[0]).between(20, 6000);
            scene.cameraZ = at[1];
            Seen seen = draw(scene);
            assertTrue(seen.rows > 0);
            assertEquals(0, seen.holes, "holes at yaw " + at[0]);
        }
    }

    /** From 6,500 blocks up through a narrow view, level 6 water bent by the Earth's curve. */
    @Test void noPinholeInCurvedWaterThroughANarrowView() throws IOException {
        Scene scene = new Scene(6500, 0);
        scene.width = 2 * WIDTH;
        scene.height = 2 * HEIGHT;
        scene.fov = 7.0F;
        scene.pitch = 0.16F;
        scene.near = 2000;
        scene.far = 300000;
        scene.voxel = 64;
        scene.across = 10;
        scene.from = -72;
        scene.to = -20;
        scene.curve = EarthView.full(1.0);
        Seen seen = draw(scene);
        assertEquals(scene.height, seen.rows);
        assertEquals(0, seen.holes, "curved water holes");
    }

    /** Looking exactly north, east, south or west, level edges are not reached over: no long line of water drawn twice. */
    @Test void noLongLineDrawnTwiceLookingDueNorthOrEast() throws IOException {
        int longest = 0;
        for (float up : new float[] {1.62F, 12, 300}) {
            for (int quarter = 0; quarter < 4; quarter++) longest = Math.max(longest, draw(new Scene(up, (float) (quarter * Math.PI / 2))).twice);
        }
        System.out.println("far water longest row drawn twice " + longest);
        assertTrue(longest < WIDTH / 2, "a line of " + longest + " pixels drawn twice");
    }
}

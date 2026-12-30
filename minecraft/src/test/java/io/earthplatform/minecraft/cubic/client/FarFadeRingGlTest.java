package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.far.Far;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/** Which pixels the far terrain's own fade keeps, on the real driver, with {@code EARTH_GL_TESTS=1}. */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarFadeRingGlTest {
    private static final int SIZE = 64;
    private static long window;

    @BeforeAll static void open() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(SIZE, SIZE, "Far fade check", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    @AfterAll static void close() {
        GL.setCapabilities(null);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    /** The share of pixels the coarser level keeps of a column in the ring that is {@code arrived} of the way in. */
    private static double coarseShare(float hole, float arrived) {
        String source = FarShaders.FRAGMENT;
        int from = source.indexOf("in vec2 earth_band;"), to = source.indexOf("discard;", from);
        String fade = source.substring(from, source.indexOf("#endif", to));
        String vertex = "#version 330 core\nout vec2 earth_band; flat out float earth_arrived; flat out float earth_merging;\n"
                + "uniform float band; uniform float arrived;\n"
                + "void main() { vec2 at = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 4.0 - 1.0; earth_band = vec2(band, 0.0);\n"
                + "earth_arrived = arrived; earth_merging = 0.0; gl_Position = vec4(at, 0.0, 1.0); }";
        String fragment = "#version 330 core\n#define EARTH_FADE 2\n" + fade + "out vec4 colour; void main() { earth_fade(); colour = vec4(1.0); }";
        int program = GlShaders.link(vertex, fragment, "far fade");
        int vao = GL30C.glGenVertexArrays();
        GL30C.glBindVertexArray(vao);
        GL20C.glUseProgram(program);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, "earth_FadeHole"), hole);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, "band"), Far.hole() + 0.25F);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(program, "arrived"), arrived);
        GL11C.glViewport(0, 0, SIZE, SIZE);
        GL11C.glClearColor(0, 0, 0, 0);
        GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
        byte[] rgba = new byte[SIZE * SIZE * 4];
        java.nio.ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(rgba.length);
        GL11C.glReadPixels(0, 0, SIZE, SIZE, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        pixels.get(rgba);
        int kept = 0;
        for (int i = 0; i < rgba.length; i += 4) if (rgba[i] != 0) kept++;
        GL20C.glUseProgram(0);
        GL30C.glDeleteVertexArrays(vao);
        GL20C.glDeleteProgram(program);
        assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
        return kept / (double) (SIZE * SIZE);
    }

    @Test void withTheRingOffAnArrivalFadeGoesByTimeAlone() {
        float off = FarGpu.fadeHole(false);
        assertEquals(0.5, coarseShare(off, 0.5F), 0.05, "half way");
        assertEquals(0.05, coarseShare(off, 0.95F), 0.03, "nearly in");
        assertEquals(0.0, coarseShare(off, 1.0F), "in: nothing left to jump away");
    }

    @Test void withTheRingOnTheColumnKeepsItsShare() {
        assertEquals(0.84, coarseShare(FarGpu.fadeHole(true), 1.0F), 0.05);
    }
}

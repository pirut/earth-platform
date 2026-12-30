package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

/** A pack's colour masks and blending, one for each draw buffer, come back as they were, with {@code EARTH_GL_TESTS=1}. */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarColourMaskGlTest {
    private static long window;

    @BeforeAll static void open() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 1);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(16, 16, "Far terrain colour masks", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    @AfterAll static void close() {
        GL.setCapabilities(null);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    @Test void masksThatDifferPerDrawBufferComeBack() {
        GL30C.glColorMaski(0, true, false, true, false);
        GL30C.glColorMaski(1, false, true, false, true);
        boolean[] before = FarLod.colourMask();
        assertArrayEquals(new boolean[] {true, false, true, false, false, true, false, true},
                java.util.Arrays.copyOf(before, 8));
        GL11C.glColorMask(false, false, false, false);
        FarLod.colourMask(before);
        assertArrayEquals(before, FarLod.colourMask());
        assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
    }

    /** As around a pack's Distant Horizons program, which draws with blending off on every buffer. */
    @Test void blendingThatDiffersPerDrawBufferComesBack() {
        for (boolean first : new boolean[] {true, false}) {
            set(0, first);
            set(1, !first);
            boolean[] before = FarLod.blending();
            assertEquals(first, before[0]);
            assertEquals(!first, before[1]);
            GL11C.glDisable(GL11C.GL_BLEND);
            FarLod.blending(before);
            assertArrayEquals(before, FarLod.blending());
        }
        assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
    }

    private static void set(int buffer, boolean on) {
        if (on) GL30C.glEnablei(GL11C.GL_BLEND, buffer);
        else GL30C.glDisablei(GL11C.GL_BLEND, buffer);
    }
}

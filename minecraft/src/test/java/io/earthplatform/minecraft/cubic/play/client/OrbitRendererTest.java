package io.earthplatform.minecraft.cubic.play.client;

import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL32C.*;

@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class OrbitRendererTest {
    private static long window;
    private static int target;
    private static final int SIZE = 129;

    @BeforeAll static void open() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 2);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(16, 16, "Earth orbit check", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        target = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, target);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, SIZE, SIZE, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
    }

    @AfterAll static void close() {
        glDeleteTextures(target);
        GL.setCapabilities(null);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    private int[] pixels() {
        int[] output = new int[SIZE*SIZE];
        glBindTexture(GL_TEXTURE_2D, target);
        glGetTexImage(GL_TEXTURE_2D, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, output);
        assertEquals(GL_NO_ERROR, glGetError());
        return output;
    }

    @Test void northIsUpWestIsLeftAndSeamWraps() {
        try (var r = new OrbitRenderer(new int[]{0xFFFF0000,0xFF00FF00,0xFF0000FF,0xFFFFFFFF}, 2, 2)) {
            for (int lon : new int[]{-90,90,270}) {
                r.draw(target,SIZE,SIZE,45,lon,60,0,List.of(),null);
                var image = pixels();
                assertEquals(lon == 90 ? 0xFF00FF00 : 0xFFFF0000, image[64*SIZE+64]);
                assertTrue((image[96*SIZE+64]&255) > (image[32*SIZE+64]&255));
                assertTrue((image[0]&255) < 150);
            }
        }
    }

    @Test void sharperTilesReplaceParentAndMissingTilesReturnToMarble() {
        int[] coarse = new int[65536], fine = new int[65536];
        Arrays.fill(coarse,0xFF0033FF);
        Arrays.fill(fine,0xFFEE3311);
        try (var r = new OrbitRenderer(new int[]{0xFF113355},1,1)) {
            var cells = List.of(GlobeImagery.key(4,8,8));
            r.draw(target,SIZE,SIZE,-2,2,60,4,cells,(z,x,y) -> z==3 && x==4 && y==4 ? coarse : null);
            assertEquals(coarse[0],pixels()[64*SIZE+64]);
            r.draw(target,SIZE,SIZE,-2,2,60,4,cells,(z,x,y) -> fine);
            assertEquals(fine[0],pixels()[64*SIZE+64]);
            r.draw(target,SIZE,SIZE,-2,-2,60,4,cells,(z,x,y) -> null);
            assertEquals(0xFF113355,pixels()[64*SIZE+64]);
        }
    }

    @Test void closeZoomKeepsPinsOverTheCorrectTexelAtHighLatitudes() {
        int[] grid = new int[65536];
        for (int i=0;i<grid.length;i++) grid[i]=0xFF000000 | i;
        try (var r = new OrbitRenderer(new int[]{0},1,1)) {
            for (int zoom : new int[]{13,19})
            for (double lat : new double[]{26.7153, -47.12, 79.9356, -79.9712, 67.234, 37.741}) {
                double lon = 179.9678;
                double x = (lon/360 + .5)*(1<<zoom);
                double s = Math.sin(Math.toRadians(lat));
                double y = (.5 - Math.log((1+s)/(1-s))/(4*Math.PI))*(1<<zoom);
                var cells = List.of(GlobeImagery.key(zoom,(int)x,(int)y));
                r.draw(target,SIZE,SIZE,lat,lon,500000,zoom,cells,(z,tx,ty) -> grid);
                int at = pixels()[64*SIZE+64];
                assertEquals((x-(int)x)*256-.5,at & 255,1,"longitude at "+lat);
                assertEquals((y-(int)y)*256-.5,(at>>8) & 255,1,"latitude at "+lat);
            }
        }
    }

    @Test void buildingZoomMatchesCpuProjectionOffCentreAcrossTheDateLine() {
        int[] grid = new int[65536];
        for (int i=0;i<grid.length;i++) grid[i]=0xFF000000 | i;
        double radius = 25_000_000, longitude = 179.9999;
        int zoom = 19;
        try (var r = new OrbitRenderer(new int[]{0},1,1)) {
            for (double latitude : new double[]{0,26.7153,79.9356,-79.9712}) {
                var cells = List.copyOf(OrbitCoverage.visible(SIZE,SIZE,radius,latitude,longitude,zoom));
                for (int frame=0;frame<30;frame++)
                    if (!r.draw(target,SIZE,SIZE,latitude,longitude,radius,zoom,cells,(z,x,y)->grid)) break;
                var image = pixels();
                double sin = Math.sin(Math.toRadians(latitude)), cos = Math.cos(Math.toRadians(latitude));
                for (int py : new int[]{50,64,78}) for (int px : new int[]{50,64,78}) {
                    double x = (px-64)/radius, y = (64-py)/radius, front = Math.sqrt(1-x*x-y*y);
                    double lat = Math.toDegrees(Math.asin(front*sin+y*cos));
                    double lon = longitude+Math.toDegrees(Math.atan2(x,front*cos-y*sin));
                    double mx = io.earthplatform.geography.globe.MapPixels.x(lon,zoom);
                    double my = io.earthplatform.geography.globe.MapPixels.y(lat,zoom);
                    int at = image[py*SIZE+px];
                    assertEquals(Math.clamp((mx-Math.floor(mx))*256-.5,0,255),at&255,1.1,"east at "+latitude);
                    assertEquals(Math.clamp((my-Math.floor(my))*256-.5,0,255),(at>>8)&255,1.1,"north at "+latitude);
                }
            }
        }
    }

    @Test void switchingLayerInvalidatesResidentPixelsAndReplacedTilesUploadAgain() {
        int[] first = new int[65536], second = new int[65536];
        Arrays.fill(first,0xABEE3311); // Alpha is an elevation residual, not opacity.
        Arrays.fill(second,0xCD0033FF);
        try (var r = new OrbitRenderer(new int[]{0xFF113355},1,1)) {
            var cells = List.of(GlobeImagery.key(19,262144,262144));
            r.draw(target,SIZE,SIZE,0,0,25_000_000,19,cells,(z,x,y)->first);
            assertEquals(0xFFEE3311,pixels()[64*SIZE+64]);
            r.draw(target,SIZE,SIZE,0,0,25_000_000,19,cells,(z,x,y)->second);
            assertEquals(0xFF0033FF,pixels()[64*SIZE+64]);
            r.invalidate();
            r.draw(target,SIZE,SIZE,0,0,25_000_000,19,cells,(z,x,y)->null);
            assertEquals(0xFF113355,pixels()[64*SIZE+64]);
        }
    }

    @Test void uploadsAreBoundedAndEvictionConverges() {
        try (var r = new OrbitRenderer(new int[]{0},1,1)) {
            int[] tile = new int[65536];
            for (int pass=0; pass<3; pass++) {
                int start = 96*pass;
                List<Long> cells = IntStream.range(start,start+96).mapToObj(x -> GlobeImagery.key(9,x,0)).toList();
                for (int frame=1; frame<=24; frame++)
                    assertEquals(frame<24, r.draw(target,SIZE,SIZE,0,0,60,9,cells,(z,x,y)->tile));
            }
            assertEquals(GL_NO_ERROR,glGetError());
        }
    }

    @Test void restoreGameStateEvenWhenAnUploadThrows() {
        glActiveTexture(GL_TEXTURE5);
        glEnable(GL_SCISSOR_TEST);
        glColorMask(false,true,false,true);
        glViewport(2,3,4,5);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 17);
        try (var r = new OrbitRenderer(new int[]{0},1,1)) {
            assertThrows(IllegalArgumentException.class, () -> r.draw(target,SIZE,SIZE,0,0,60,3,
                    List.of(GlobeImagery.key(3,4,4)), (z,x,y)->{throw new IllegalArgumentException();}));
            int[] data = new int[4];
            glGetIntegerv(GL_VIEWPORT,data);
            assertArrayEquals(new int[]{2,3,4,5},data);
            glGetIntegerv(GL_COLOR_WRITEMASK,data);
            assertArrayEquals(new int[]{0,1,0,1},data);
            assertEquals(GL_TEXTURE5,glGetInteger(GL_ACTIVE_TEXTURE));
            assertEquals(0,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            assertEquals(17,glGetInteger(GL_UNPACK_ROW_LENGTH));
            assertTrue(glIsEnabled(GL_SCISSOR_TEST));
            assertEquals(GL_NO_ERROR,glGetError());
        } finally {
            glActiveTexture(GL_TEXTURE0);
            glDisable(GL_SCISSOR_TEST);
            glColorMask(true,true,true,true);
            glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
        }
    }
}

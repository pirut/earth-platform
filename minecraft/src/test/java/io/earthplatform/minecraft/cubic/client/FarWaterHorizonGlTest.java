package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/**
 * Water out to the horizon as a player low over it sees it, without a shader pack, on the real driver
 * ({@code EARTH_GL_TESTS=1}). The game's water reflects nothing and far water reflects the sky, and from low down all of
 * far water lies in a few rows of pixels: there the two met in a pale band across the whole picture. So this counts in
 * rows of a 1080p picture, from before the game's water ends to the horizon, how much the colour changes from one row
 * to the next.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_GL_TESTS", matches = "1")
class FarWaterHorizonGlTest {
    private static final int WIDTH = 128, HEIGHT = 1080, WAYS = 8;
    private static final float GREY = 177 / 255.0F, ALPHA = 180 / 255.0F, FOV = 70, EDGE = 16384;
    /** How far the game's blocks reach. */
    private static float reach = 192;

    /** A time of day: the sky's colour at the horizon, how the light falls on the sea, and the sun (or moon) as the game gives it. */
    private record Hour(String name, float[] fog, float[] light, float[] sun) {}
    private static final Hour NOON = new Hour("noon", new float[] {0.72F, 0.82F, 1.0F}, new float[] {1, 1, 1}, new float[] {0.30F, 0.91F, 0.29F, 0.95F});
    private static final Hour DUSK = new Hour("dusk", new float[] {0.66F, 0.47F, 0.42F}, new float[] {0.62F, 0.60F, 0.66F}, new float[] {0.95F, 0.06F, 0.29F, 0.06F});
    private static final Hour NIGHT = new Hour("night", new float[] {0.035F, 0.045F, 0.08F}, new float[] {0.17F, 0.18F, 0.27F}, new float[] {0.55F, 0.78F, 0.29F, -0.81F});

    /** A sea: its biome's tint, its bed, how far down that lies, and what far water's vertex alpha says of that. */
    private record Sea(String name, float[] tint, float[] bed, float depth, float alpha) {}
    private static final Sea DEEP = new Sea("deep", rgb(0x25467F), new float[] {0.10F, 0.11F, 0.13F}, 20, 0.69F + 0.30F * 0.79F);
    private static final Sea SHALLOW = new Sea("shallow", rgb(0x43D5EE), new float[] {0.85F, 0.79F, 0.60F}, 3, 0.69F + 0.30F * 0.31F);

    private static int far, plain;

    @BeforeAll static void open() throws IOException {
        FarWaterHandoverGlTest.open();
        far = GlShaders.link(FarWaterHandoverGlTest.source("earthplatform_water.vsh"),
                FarWaterShader.injectDefine(FarWaterHandoverGlTest.source("earthplatform_water.fsh"), FarWaterShader.RUNTIME_FSH_HEADER), "far water");
        plain = GlShaders.link(PLAIN_VERTEX, PLAIN_FRAGMENT, "near water and the bed");
        int target = GL30C.glGenFramebuffers();
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, target);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D,
                FarWaterHandoverGlTest.texture(WIDTH, HEIGHT, null), 0);
        GL11C.glViewport(0, 0, WIDTH, HEIGHT);
    }

    @AfterAll static void close() { FarWaterHandoverGlTest.close(); }

    private static final String PLAIN_VERTEX = """
            #version 330 core
            layout(location = 0) in vec3 at;
            uniform mat4 view;
            out vec3 from;
            void main() { from = at; gl_Position = view * vec4(at, 1.0); }
            """;
    /** One colour, which pales in the haze with distance as far terrain does. */
    private static final String PLAIN_FRAGMENT = """
            #version 330 core
            uniform vec4 water;
            uniform vec3 air;
            uniform float haze;
            in vec3 from;
            out vec4 colour;
            void main() { colour = vec4(mix(air, water.rgb, exp(-length(from) * haze * vec3(0.000065, 0.000097, 0.000161))), water.a); }
            """;

    private static float[] rgb(int c) { return new float[] {(c >> 16 & 255) / 255.0F, (c >> 8 & 255) / 255.0F, (c & 255) / 255.0F}; }

    private static void draw(float[] ring, int at) {
        int buffer = FarWaterHandoverGlTest.buffer(ring);
        FarWaterHandoverGlTest.attribute(at, buffer);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, ring.length / 3);
        GL20C.glDisableVertexAttribArray(at);
        org.lwjgl.opengl.GL15C.glDeleteBuffers(buffer);
    }

    /** Row by row from the bottom, the mean colour of a picture whose middle row is the horizon; looking several ways, as single waves are no band. */
    private static double[][] rows(float up, Sea sea, Hour hour) {
        double[][] rows = new double[HEIGHT][3];
        for (int way = 0; way < WAYS; way++) rows(rows, (float) (0.3 + way * 2 * Math.PI / WAYS), up, sea, hour);
        return rows;
    }

    private static void rows(double[][] rows, float yaw, float up, Sea sea, Hour hour) {
        Matrix4f view = new Matrix4f().perspective((float) Math.toRadians(FOV), 0.5F, 0.25F, 65536).rotateY(yaw);
        GL11C.glClearColor(hour.fog[0], hour.fog[1], hour.fog[2], 1);
        GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
        GL11C.glEnable(GL11C.GL_BLEND);
        GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
        GL20C.glUseProgram(plain);
        FarWaterHandoverGlTest.matrix(plain, "view", view);
        // The bed, seen through the water: on the water's own plane, so that it ends at the same horizon.
        FarWaterHandoverGlTest.set(plain, "air", hour.fog[0] * 0.9F, hour.fog[1] * 0.95F, hour.fog[2]);
        FarWaterHandoverGlTest.set(plain, "haze", 1);
        FarWaterHandoverGlTest.set(plain, "water", sea.bed[0] * hour.light[0], sea.bed[1] * hour.light[1], sea.bed[2] * hour.light[2], 1);
        draw(FarWaterHandoverGlTest.ring(0, EDGE, up), 0);
        boolean loaded = up <= io.earthplatform.minecraft.cubic.Cubic.VERTICAL_RADIUS * 16;
        if (loaded) {
            FarWaterHandoverGlTest.set(plain, "haze", 0);
            FarWaterHandoverGlTest.set(plain, "water", GREY * sea.tint[0] * hour.light[0], GREY * sea.tint[1] * hour.light[1], GREY * sea.tint[2] * hour.light[2], ALPHA);
            draw(FarWaterHandoverGlTest.ring(0, reach, up), 0);
        }
        int white = FarWaterHandoverGlTest.texture(1, 1, new int[] {177, 177, 177, 180});
        int light = FarWaterHandoverGlTest.texture(1, 1, new int[] {Math.round(hour.light[0] * 255), Math.round(hour.light[1] * 255), Math.round(hour.light[2] * 255), 255});
        uniforms(view, white, light, up, hour);
        int at = GL20C.glGetAttribLocation(far, "Color");
        GL20C.glVertexAttrib4f(at, GREY * sea.tint[0], GREY * sea.tint[1], GREY * sea.tint[2], sea.alpha);
        if ((at = GL20C.glGetAttribLocation(far, "UV2")) >= 0) GL30C.glVertexAttribI2i(at, 240, 240);
        if ((at = GL20C.glGetAttribLocation(far, "Normal")) >= 0) GL20C.glVertexAttrib3f(at, 0, 1, 0);
        draw(FarWaterHandoverGlTest.ring(loaded ? reach : 0, EDGE, up), GL20C.glGetAttribLocation(far, "Position"));
        GL11C.glDeleteTextures(white);
        GL11C.glDeleteTextures(light);
        ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) for (int c = 0; c < 3; c++)
            rows[y][c] += (pixels.get((y * WIDTH + x) * 4 + c) & 255) / (double) (WIDTH * WAYS);
    }

    private static void uniforms(Matrix4f view, int sprite, int light, float up, Hour hour) {
        GL20C.glUseProgram(far);
        FarWaterHandoverGlTest.matrix(far, "ModelViewMat", new Matrix4f());
        FarWaterHandoverGlTest.matrix(far, "ProjMat", view);
        FarWaterHandoverGlTest.set(far, "ChunkOffset", 0, 0, 0);
        FarWaterHandoverGlTest.set(far, "ColorModulator", 1, 1, 1, 1);
        FarWaterHandoverGlTest.set(far, "FogStart", 0.7F * EDGE);
        FarWaterHandoverGlTest.set(far, "FogEnd", EDGE);
        FarWaterHandoverGlTest.set(far, "FogColor", hour.fog[0], hour.fog[1], hour.fog[2], 1);
        FarWaterHandoverGlTest.set(far, "EarthFlat", 1e8F);
        FarWaterHandoverGlTest.set(far, "EarthHaze", 2.5F / EDGE);
        FarWaterHandoverGlTest.set(far, "VerticalView", -1e7F, -1e7F, 1e7F, 1e7F);
        FarWaterHandoverGlTest.set(far, "EarthSun", hour.sun);
        FarWaterHandoverGlTest.set(far, "EarthCamera", 0, 62 + up, 0, 0);
        FarWaterHandoverGlTest.set(far, "EarthEdge", EDGE);
        FarWaterHandoverGlTest.set(far, "EarthNearReach", reach);
        FarWaterHandoverGlTest.set(far, "EarthWaterSprite", 0, 0, 1, 1);
        FarWaterHandoverGlTest.set(far, "EarthWaterMean", GREY, GREY, GREY, ALPHA);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE2);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, light);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, sprite);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(far, "Sampler0"), 0);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(far, "Sampler2"), 2);
    }

    /** How many blocks away the water in this row lies, and how many rows one radian is under the horizon. */
    private static double away(float up, int row) { return up * FOCAL / (HEIGHT / 2 - row - 0.5); }
    private static final double FOCAL = HEIGHT / 2 / Math.tan(Math.toRadians(FOV / 2));

    /** The last rows under the horizon, which are its line: kilometres of sea lie in each from low down, and the haze over them. */
    private static final int LINE = 6;

    private static double step(double[] a, double[] b) {
        double step = 0;
        for (int c = 0; c < 3; c++) step = Math.max(step, Math.abs(a[c] - b[c]));
        return step;
    }

    /** The largest step between two rows from well inside the game's water to the horizon, the largest but for the last rows, and the last one's from the sky. */
    private static double[] steps(float up, Sea sea, Hour hour) throws IOException {
        double[][] rows = rows(up, sea, hour);
        picture(rows, up, sea, hour);
        double worst = 0, band = 0;
        int where = 0;
        // Out to where the haze at the far edge hides the sea in the sky: that is the line of the horizon.
        int end = 0;
        while (end < HEIGHT / 2 - 2 && away(up, end) < 0.7F * EDGE) end++;
        for (int y = 0; y < end - 1; y++) {
            double step = step(rows[y], rows[y + 1]);
            if (step > worst) { worst = step; where = y; }
            if (HEIGHT / 2 - 1 - y > LINE) band = Math.max(band, step);
        }
        double[] last = rows[end - 1], sky = rows[HEIGHT / 2 + 4];
        double line = step(last, sky);
        StringBuilder along = new StringBuilder();
        for (int under : new int[] {400, 200, 100, 70, 50, 35, 25, 15, 10, 6, 3, 1}) {
            double[] r = rows[HEIGHT / 2 - 1 - under];
            along.append(String.format(" %d:%.0f,%.0f,%.0f", under, r[0], r[1], r[2]));
        }
        System.out.printf("FAR_WATER_HORIZON" + (reach == 192 ? "" : "_" + (int) reach) + " %s %s, %.0f up: largest step %.1f/255 a row, %d rows under the horizon (%.0f blocks off); sea against sky %.0f/255;%s%n",
                hour.name, sea.name, up, worst, HEIGHT / 2 - 1 - where, away(up, where), line, along);
        return new double[] {band, worst, line};
    }

    @Test void noBandShowsUnderTheHorizon() throws IOException {
        reach = 192;
        noBand();
    }

    @Test void noBandShowsWhereFewBlocksAreLoaded() throws IOException {
        reach = 96;
        noBand();
    }

    private static void noBand() throws IOException {
        StringBuilder wrong = new StringBuilder();
        for (Hour hour : new Hour[] {NOON, DUSK, NIGHT}) for (Sea sea : new Sea[] {DEEP, SHALLOW}) for (float up : new float[] {2, 5, 10, 20, 40, 60, 90, 120, 150, 300}) {
            double[] steps = steps(up, sea, hour);
            if (steps[0] > 3.5 || steps[1] > 6) wrong.append(String.format("%n%s %s from %.0f up: a step of %.1f, %.1f at the horizon", hour.name, sea.name, up, steps[0], steps[1]));
            if (hour != NIGHT && steps[2] < 15) wrong.append(String.format("%n%s %s from %.0f up: the sea ends in the sky without a line, %.0f", hour.name, sea.name, up, steps[2]));
        }
        assertEquals("", wrong.toString());
    }

    /** The rows as a picture, {@code EARTH_WATER_PICTURES} naming the folder. */
    private static void picture(double[][] rows, float up, Sea sea, Hour hour) throws IOException {
        String folder = System.getenv("EARTH_WATER_PICTURES");
        if (folder == null || reach != 192) return;
        var image = new java.awt.image.BufferedImage(200, HEIGHT, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < 200; x++) {
            double[] r = rows[HEIGHT - 1 - y];
            image.setRGB(x, y, (int) Math.round(r[0]) << 16 | (int) Math.round(r[1]) << 8 | (int) Math.round(r[2]));
        }
        javax.imageio.ImageIO.write(image, "png", new java.io.File(folder, String.format("%s-%s-%03.0f.png", hour.name, sea.name, up)));
    }
}

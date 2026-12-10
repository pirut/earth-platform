package io.earthplatform.minecraft.cubic.play.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.client.ClientCubeWorld;
import io.earthplatform.minecraft.cubic.client.LevelPasses;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import io.earthplatform.minecraft.platform.Loader;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import java.util.Arrays;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

/**
 * Clouds for the Earth, where the ground is real height: vanilla's cloud deck at Y 192 would sit a
 * hundred metres over the lowlands and below most hills. Here the deck floats at a set height above
 * sea level (2500 m by default), and at least {@value #ABOVE_GROUND} m over the ground you stand on,
 * so high plateaus and mountains get a sky too; it follows the ground slowly, like weather, not like
 * a ceiling. Cells are scaled up to match and the edges fade into the sky, so it reads as weather
 * kilometres overhead. Two layers of the texture, turned and sized apart, are blurred together: one
 * layer of hard squares a hundred metres wide read as paper cut-outs, and its diagonal streaks as a
 * deck tilted toward the horizon. Wherever the far terrain reaches up near the deck (Aconcagua from its foot,
 * the Himalaya) the cloud thins away around the slopes, so peaks stand above the clouds rather than
 * being sliced by them. Other worlds keep vanilla clouds, and a shader pack keeps its own. With
 * {@code earthplatform.clouds.layered} three thick banks draw instead (see {@link CloudVolume}).
 */
public final class EarthClouds {
    private static final ResourceLocation TEXTURE = ResourceLocation.withDefaultNamespace("textures/environment/clouds.png");
    /** Vanilla's cloud texture made white throughout, so blurring it doesn't darken the edges (its clear pixels are black). */
    private static final ResourceLocation SOFT = ResourceLocation.fromNamespaceAndPath("earthplatform", "earth_clouds");
    private static ResourceLocation softTexture;
    private static final boolean IRIS = Loader.INSTANCE.isModLoaded("iris");
    /** Sea level: 0 m is the water surface at Y 63. */
    private static final double SEA = 63;
    /** One cloud texture pixel, in metres (vanilla's is 12 blocks). */
    private static final double CELL = 96;
    /** Wind, in metres per tick. */
    private static final double WIND = 0.5;
    static final int GRID = 32;
    /** Least height of the deck over the player's ground, in metres. */
    private static final double ABOVE_GROUND = 1200;
    /** Seconds for the deck to settle after the ground under the player changes height. */
    private static final double SETTLE = 60;
    /** Cloud fades out where the ground below comes within this many metres of it... */
    private static final double CLEAR = 150;
    /** ...over this much more height, so mountains rise through the deck instead of cutting it. */
    private static final double CLEAR_FADE = 450;
    private static double ground = Double.NaN;
    private static long lastNanos;

    /**
     * Where the Earth's sky starts to darken: vanilla turns the lower sky black below Y 63 and fogs
     * everything below Y 32, which in a world with real heights blacks out Death Valley, the Dead Sea
     * shore and the Caspian. Here that only happens a kilometre below sea level, deeper than any dry
     * land on Earth.
     */
    public static final double HORIZON_Y = SEA - 1000;

    private EarthClouds() {}

    /**
     * The horizon height for the Earth's sky this frame: {@link #HORIZON_Y}, or just below the
     * camera when it is under water deeper than that, so the trench floors (Challenger Deep at
     * -10.9 km) see water-tinted sky past the loaded terrain rather than a black band.
     */
    public static double horizon() {
        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        if (camera.isInitialized() && camera.getFluidInCamera() == FogType.WATER) return Math.min(HORIZON_Y, camera.getPosition().y - 1);
        return HORIZON_Y;
    }

    /** The white cloud texture, made from vanilla's on first use; vanilla's itself if that fails. */
    private static ResourceLocation soft() {
        if (softTexture != null) return softTexture;
        softTexture = TEXTURE;
        var minecraft = Minecraft.getInstance();
        try (var in = minecraft.getResourceManager().open(TEXTURE)) {
            NativeImage image = NativeImage.read(in);
            for (int y = 0; y < image.getHeight(); y++)
                for (int x = 0; x < image.getWidth(); x++)
                    image.setPixelRGBA(x, y, image.getPixelRGBA(x, y) | 0x00FFFFFF);
            minecraft.getTextureManager().register(SOFT, new DynamicTexture(image));
            softTexture = SOFT;
        } catch (java.io.IOException | RuntimeException failure) {
            // Keep vanilla's texture.
        }
        return softTexture;
    }

    /** True for the cubic dimension, whose sky follows real heights. */
    public static boolean earthSky(Object level) {
        return level instanceof ClientLevel client && Cubic.isCubic(client.dimension());
    }

    /** Whether the layered clouds are on, with a cloud height to draw them at (see {@link CloudVolume}). */
    public static boolean layered() {
        return Boolean.getBoolean("earthplatform.clouds.layered") && EarthConfig.CLOUD_HEIGHT.get() > 0;
    }

    /** The level pass the layered clouds last drew in (see {@link LevelPasses}). */
    private static int layeredPass;
    private static boolean layeredDrew;

    /**
     * Whether the layered clouds are on and drew in one of the last few level passes: not when their
     * shader failed and the plain deck draws instead, nor while clouds are off in the game's settings.
     */
    public static boolean layeredDrawing() { return layered() && drewLately(layeredDrew, layeredPass, LevelPasses.current()); }

    /** Whether a draw in pass {@code drawn}, if there was one, is among the last {@link LevelPasses#TRACKED} before {@code now}. */
    static boolean drewLately(boolean drew, int drawn, int now) { return drew && now - drawn >= 0 && now - drawn <= LevelPasses.TRACKED; }

    /** Draws the Earth's clouds instead of vanilla's; false leaves the frame to vanilla. */
    public static boolean render(ClientLevel level, Matrix4f view, Matrix4f projection, float partialTick, double camX, double camY, double camZ) {
        if (level == null || !Cubic.isCubic(level.dimension())) return false;
        int height = EarthConfig.CLOUD_HEIGHT.get();
        if (height <= 0) return false;
        if (IRIS && net.irisshaders.iris.Iris.isPackInUseQuick()) return false;
        // This deck isn't fogged, so from under water, lava or powder snow it would show through
        // as a white speckled sheet far overhead; nothing that high can be seen from there anyway.
        if (Minecraft.getInstance().gameRenderer.getMainCamera().getFluidInCamera() != FogType.NONE) return true;
        if (layered() && CloudVolume.draw(level, view, projection, partialTick, camX, camY, camZ, height)) {
            layeredDrew = true;
            layeredPass = LevelPasses.current();
            return true;
        }

        double under = followGround(level);
        double deck = Double.isNaN(under) ? SEA + height : Math.max(SEA + height, under + ABOVE_GROUND);
        double y = deck - camY;
        // Far enough that the faded rim sits low on the horizon, near enough to keep cells visible.
        double radius = Math.max(8_000, 6 * Math.abs(y));
        double drift = (level.getGameTime() + partialTick) * WIND;
        Vec3 colour = level.getCloudColor(partialTick);
        float r = (float) colour.x, g = (float) colour.y, b = (float) colour.z;

        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
        // The vertices carry the camera's turn (view); the game's model-view already holds it during
        // the level's render, and applying it twice tilted the deck by the camera's pitch.
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        modelView.identity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        ResourceLocation texture = soft();
        RenderSystem.setShaderTexture(0, texture);
        Minecraft.getInstance().getTextureManager().getTexture(texture).bind();
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);

        BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        double step = 2 * radius / GRID;
        float[] clear = clearance(deck, camX, camZ, radius, step);
        // Transform the (GRID + 1)^2 grid corners by view ONCE (shared across both layers: 1,089 transforms vs 8,192).
        int corners = GRID + 1;
        float fy = (float) y;
        Vector3f tmp = CORNER_TMP;
        for (int i = 0; i < corners; i++) {
            float wx = (float) (UNIT_COORD[i] * radius);
            int row = i * corners;
            for (int j = 0; j < corners; j++) {
                tmp.set(wx, fy, (float) (UNIT_COORD[j] * radius));
                view.transformPosition(tmp);
                int idx = row + j;
                CORNER_X[idx] = tmp.x;
                CORNER_Y[idx] = tmp.y;
                CORNER_Z[idx] = tmp.z;
            }
        }
        for (Layer layer : LAYERS) {
            double period = 256 * CELL * layer.size;
            double cos = layer.cos, sin = layer.sin;
            double worldX = camX + drift, worldZ = camZ;
            float baseU = (float) frac((cos * worldX - sin * worldZ) / period + layer.shift);
            float baseV = (float) frac((sin * worldX + cos * worldZ) / period);
            float uvScale = (float) (radius / period);
            float opacity = (float) layer.opacity;
            float[] rotU = layer.rotU, rotV = layer.rotV;
            for (int k = 0; k < CORNER_COUNT; k++) {
                CORNER_U[k] = baseU + rotU[k] * uvScale;
                CORNER_V[k] = baseV + rotV[k] * uvScale;
                CORNER_A[k] = opacity * UNIT_FADE[k] * clear[k];
            }
            for (int i = 0; i < GRID; i++) {
                int row0 = i * corners, row1 = row0 + corners;
                for (int j = 0; j < GRID; j++) {
                    int k00 = row0 + j, k01 = k00 + 1, k11 = row1 + j + 1, k10 = row1 + j;
                    buffer.addVertex(CORNER_X[k00], CORNER_Y[k00], CORNER_Z[k00]).setUv(CORNER_U[k00], CORNER_V[k00]).setColor(r, g, b, CORNER_A[k00]);
                    buffer.addVertex(CORNER_X[k01], CORNER_Y[k01], CORNER_Z[k01]).setUv(CORNER_U[k01], CORNER_V[k01]).setColor(r, g, b, CORNER_A[k01]);
                    buffer.addVertex(CORNER_X[k11], CORNER_Y[k11], CORNER_Z[k11]).setUv(CORNER_U[k11], CORNER_V[k11]).setColor(r, g, b, CORNER_A[k11]);
                    buffer.addVertex(CORNER_X[k10], CORNER_Y[k10], CORNER_Z[k10]).setUv(CORNER_U[k10], CORNER_V[k10]).setColor(r, g, b, CORNER_A[k10]);
                }
            }
        }
        BufferUploader.drawWithShader(buffer.buildOrThrow());

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
        modelView.popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.restoreProjectionMatrix();
        return true;
    }

    /**
     * The last clearance worked out and what it was worked out from: the far columns held, the deck,
     * and the camera's place. Standing still it stays as it is, and working it out again from tens
     * of thousands of far columns every frame took most of the render thread without a shader pack.
     */
    private static float[] lastClear;
    private static Object lastFar;

    /** Lets go of the world left behind, which this would otherwise keep in memory until clouds draw in another. */
    public static void forget() {
        lastFar = null;
        lastClear = null;
    }
    private static int lastTops;
    private static long lastAt;
    private static final long REFRESH_NANOS = 250_000_000L;
    private static double lastDeck, lastX, lastZ, lastRadius;
    private static final int[] HIGH_SCRATCH = new int[GRID * GRID];
    private static final float[] CLEAR_SCRATCH = new float[(GRID + 1) * (GRID + 1)];
    private static final float[] ALL_CLEAR = new float[(GRID + 1) * (GRID + 1)];
    static { Arrays.fill(ALL_CLEAR, 1f); }

    /**
     * For each grid corner, how much cloud the ground lets through: 1 where the far terrain in the
     * cells around it stays well below the deck, down to 0 where it reaches the deck. Every held far
     * column reaching high enough to thin the clouds counts toward each cell it overlaps.
     */
    private static float[] clearance(double deck, double camX, double camZ, double radius, double step) {
        ClientCubeWorld world = ClientCubeWorld.current();
        if (world == null) return ALL_CLEAR;
        var far = world.far();
        int topsVersion = far.topsVersion();
        double moveTol = step * 0.25;
        if (lastClear != null && lastFar == far && lastTops == topsVersion
                && Math.abs(lastDeck - deck) < 1.0 && Math.abs(lastX - camX) < moveTol
                && Math.abs(lastZ - camZ) < moveTol && Math.abs(lastRadius - radius) < moveTol) {
            return lastClear;
        }
        long now = System.nanoTime();
        boolean jumped = Math.abs(lastX - camX) >= radius || Math.abs(lastZ - camZ) >= radius || Math.abs(lastDeck - deck) >= CLEAR;
        if (!jumped && lastClear != null && lastFar == far && now - lastAt < REFRESH_NANOS) return lastClear;
        float[] clear = CLEAR_SCRATCH;
        Arrays.fill(clear, 1f);
        int[] high = HIGH_SCRATCH;
        Arrays.fill(high, Integer.MIN_VALUE);
        double left = camX - radius, near = camZ - radius;
        double invStep = 1.0 / step, past = (GRID + 1) * step;
        // Any column whose top lies below deck - (CLEAR + CLEAR_FADE) evaluates to clear = 1.0 and cannot thin clouds.
        int minTop = (int) Math.floor(deck - CLEAR - CLEAR_FADE);
        boolean[] anyHigh = {false};
        far.forEachTop((x0, z0, width, top) -> {
            if (top > minTop && Cells.raiseFiltered(high, left, near, invStep, past, x0, z0, width, top)) anyHigh[0] = true;
        });
        if (anyHigh[0]) {
            for (int i = 0; i <= GRID; i++) {
                for (int j = 0; j <= GRID; j++) {
                    int top = Integer.MIN_VALUE;
                    for (int ci = i - 1; ci <= i; ci++)
                        for (int cj = j - 1; cj <= j; cj++)
                            if (ci >= 0 && cj >= 0 && ci < GRID && cj < GRID) top = Math.max(top, high[ci * GRID + cj]);
                    if (top != Integer.MIN_VALUE) clear[i * (GRID + 1) + j] = (float) smooth((deck - top - CLEAR) / CLEAR_FADE);
                }
            }
        }
        lastClear = clear;
        lastAt = now;
        lastFar = far;
        lastTops = topsVersion;
        lastDeck = deck;
        lastX = camX;
        lastZ = camZ;
        lastRadius = radius;
        return clear;
    }

    /** The deck's grid of cells as far columns raise them; apart, so it loads without the game. */
    static final class Cells {
        private Cells() {}

        /**
         * Raises the grid cells a far column overlaps (its square from x0, z0, the grid's corner at
         * left, near) to its top, where it stands higher.
         */
        static void raise(int[] high, double left, double near, double step, int x0, int z0, int width, int top) {
            // A column wholly off the grid overlaps no cell, as the floors below would find: most of the
            // coarser levels' columns are, and skipping them skips their divisions.
            double past = (GRID + 1) * step;
            if (x0 + width - left < 0 || x0 - left >= past || z0 + width - near < 0 || z0 - near >= past) return;
            int i0 = Math.max(0, (int) Math.floor((x0 - left) / step)), i1 = Math.min(GRID - 1, (int) Math.floor((x0 + width - left) / step));
            int j0 = Math.max(0, (int) Math.floor((z0 - near) / step)), j1 = Math.min(GRID - 1, (int) Math.floor((z0 + width - near) / step));
            for (int i = i0; i <= i1; i++)
                for (int j = j0; j <= j1; j++)
                    if (top > high[i * GRID + j]) high[i * GRID + j] = top;
        }

        /** Fast filtered raise using precomputed reciprocal step; returns true if any grid cell was raised. */
        static boolean raiseFiltered(int[] high, double left, double near, double invStep, double past, int x0, int z0, int width, int top) {
            if (x0 + width - left < 0 || x0 - left >= past || z0 + width - near < 0 || z0 - near >= past) return false;
            int i0 = Math.max(0, (int) Math.floor((x0 - left) * invStep)), i1 = Math.min(GRID - 1, (int) Math.floor((x0 + width - left) * invStep));
            int j0 = Math.max(0, (int) Math.floor((z0 - near) * invStep)), j1 = Math.min(GRID - 1, (int) Math.floor((z0 + width - near) * invStep));
            boolean raised = false;
            for (int i = i0; i <= i1; i++) {
                int row = i * GRID;
                for (int j = j0; j <= j1; j++) {
                    if (top > high[row + j]) { high[row + j] = top; raised = true; }
                }
            }
            return raised;
        }
    }

    /**
     * The ground height the deck keeps clear of: where the player last stood, eased over time, or NaN
     * before they have stood anywhere (a spectator, or someone arriving in the air).
     */
    private static double followGround(ClientLevel level) {
        var player = Minecraft.getInstance().player;
        long now = System.nanoTime();
        double seconds = lastNanos == 0 ? 0 : Math.min(1, (now - lastNanos) / 1e9);
        lastNanos = now;
        if (player == null || player.level() != level) return ground;
        double feet = player.getY();
        // Jumps to the first spot and after travel; otherwise eases toward wherever the player stands.
        // Only standing counts: flying up to the jet stream must not lift the deck along.
        if (!player.onGround()) return ground;
        if (Double.isNaN(ground) || Math.abs(feet - ground) > 3000) ground = feet;
        else ground += (feet - ground) * (1 - Math.exp(-seconds / SETTLE));
        return ground;
    }

    /** Precomputed unit-grid geometry and radial fade (zero per-vertex trig or sqrt per frame). */
    private static final int CORNER_COUNT = (GRID + 1) * (GRID + 1);
    private static final double[] UNIT_COORD = new double[GRID + 1];
    private static final float[] UNIT_FADE = new float[CORNER_COUNT];
    private static final float[] CORNER_X = new float[CORNER_COUNT];
    private static final float[] CORNER_Y = new float[CORNER_COUNT];
    private static final float[] CORNER_Z = new float[CORNER_COUNT];
    private static final float[] CORNER_U = new float[CORNER_COUNT];
    private static final float[] CORNER_V = new float[CORNER_COUNT];
    private static final float[] CORNER_A = new float[CORNER_COUNT];
    private static final Vector3f CORNER_TMP = new Vector3f();
    static {
        for (int i = 0; i <= GRID; i++) UNIT_COORD[i] = -1.0 + 2.0 * i / GRID;
        for (int i = 0; i <= GRID; i++) {
            double ux = UNIT_COORD[i];
            for (int j = 0; j <= GRID; j++) {
                double uz = UNIT_COORD[j];
                double distance = Math.sqrt(ux * ux + uz * uz);
                UNIT_FADE[i * (GRID + 1) + j] = (float) (1.0 - smooth((distance - 0.45) / 0.55));
            }
        }
    }

    /** One layer of the deck with hoisted trig and precomputed rotated unit-grid UVs. */
    private static final class Layer {
        final double size, shift, opacity, cos, sin;
        final float[] rotU = new float[CORNER_COUNT];
        final float[] rotV = new float[CORNER_COUNT];

        Layer(double size, double turn, double shift, double opacity) {
            this.size = size;
            this.shift = shift;
            this.opacity = opacity;
            this.cos = Math.cos(turn);
            this.sin = Math.sin(turn);
            for (int i = 0; i <= GRID; i++) {
                double ux = UNIT_COORD[i];
                for (int j = 0; j <= GRID; j++) {
                    double uz = UNIT_COORD[j];
                    int k = i * (GRID + 1) + j;
                    rotU[k] = (float) (cos * ux - sin * uz);
                    rotV[k] = (float) (sin * ux + cos * uz);
                }
            }
        }
    }

    private static final Layer[] LAYERS = {new Layer(1.0, 0.0, 0.0, 0.55), new Layer(0.7, 1.9, 0.37, 0.5)};

    private static double smooth(double t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    private static double frac(double value) { return value - Math.floor(value); }
}

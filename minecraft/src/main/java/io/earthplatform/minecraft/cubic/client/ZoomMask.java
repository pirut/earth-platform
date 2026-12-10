package io.earthplatform.minecraft.cubic.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL30C;

/**
 * The zoom patch's tiles far terrain leaves out this frame, exposed both as:
 * <ul>
 *   <li>An O(1) {@code 64x64} {@code GL_RG16I} 2D texture covering up to 4,096 columns (1024x1024 blocks)
 *       centered on the active patch ({@link #syncMaskTexture}, {@link #maskTexture}, {@link #maskOriginCx},
 *       {@link #maskOriginCz}, {@link #maskSize}). Exact texel encoding:
 *       <ul>
 *         <li>{@code r == 0 && g == 0}: column is unmasked.</li>
 *         <li>Otherwise: {@code minCubeY = r - 16384}, {@code maxCubeYExclusive = g - 16384} (i.e. {@code maxCubeY + 1}).
 *             Because {@code maxCubeYExclusive > minCubeY} for every valid tile, {@code (0, 0)} can never collide with
 *             a masked column even when a tile starts or ends at {@code cy == 0}.</li>
 *       </ul>
 *   </li>
 *   <li>Legacy per-tile uniform-array data ({@link #count}, {@link #tiles}, {@link #bounds}, capped at {@link #MAX})
 *       kept intact for fallback shaders and tests.</li>
 * </ul>
 */
final class ZoomMask {
    /** Legacy uniform-array cap (64 tiles). */
    static final int MAX = 64;
    /** Dimension of the square 2D {@code GL_RG16I} mask texture (64x64 = 4,096 columns = 1024x1024 blocks). */
    static final int MASK_SIZE = 64;
    /**
     * Signed 16-bit bias added to cube-Y bounds in the {@code GL_RG16I} mask texture so {@code (0, 0)} unambiguously
     * means unmasked: {@code r == 0 && g == 0} => unmasked; otherwise {@code minCubeY = r - Y_BIAS},
     * {@code maxCubeYExclusive = g - Y_BIAS}.
     */
    static final int Y_BIAS = 16384;

    /** A tile: cube column {@code cx}, {@code cz}, cube Y {@code minY} to {@code maxY}, drawn {@code drop} blocks low. */
    record Box(int cx, int cz, int minY, int maxY, double drop) {}

    private int count;
    private int activeCount;
    private float[] tiles = new float[0];
    private final float[] bounds = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};

    private int originCx;
    private int originCz;
    private final short[] texels = new short[MASK_SIZE * MASK_SIZE * 2];
    private final short[] uploaded = new short[MASK_SIZE * MASK_SIZE * 2];
    private int uploadedOriginCx = Integer.MIN_VALUE;
    private int uploadedOriginCz = Integer.MIN_VALUE;
    private boolean texDirty = true;
    private int glTexture;
    @Nullable private ShortBuffer staging;

    ZoomMask() {}

    int count() { return count; }

    float[] tiles() { return tiles; }

    float[] bounds() { return bounds; }

    int max() { return MAX; }

    /** GL {@code GL_RG16I} 2D texture ID, or {@code 0} when empty or not yet synced on the render thread. */
    int maskTexture() { return activeCount == 0 ? 0 : glTexture; }

    /** World cube-column X corresponding to texel {@code (0, 0)} of {@link #maskTexture}. */
    int maskOriginCx() { return originCx; }

    /** World cube-column Z corresponding to texel {@code (0, 0)} of {@link #maskTexture}. */
    int maskOriginCz() { return originCz; }

    /** Dimension of the square {@code GL_RG16I} mask texture ({@value #MASK_SIZE}). */
    int maskSize() { return MASK_SIZE; }

    /**
     * Render thread: creates (on first use) and uploads/updates the {@code 64x64} {@code GL_RG16I} 2D mask texture
     * with {@code (minCubeY + 16384, maxCubeY + 1 + 16384)} per active tile and {@code (0, 0)} for unmasked columns.
     * Skips GPU upload on frames whose masked columns and Y ranges did not change.
     */
    void syncMaskTexture() {
        if (activeCount == 0) return;
        if (glTexture != 0 && !texDirty) return;
        if (staging == null) {
            staging = ByteBuffer.allocateDirect(MASK_SIZE * MASK_SIZE * 4)
                    .order(ByteOrder.nativeOrder())
                    .asShortBuffer();
        }
        staging.clear();
        staging.put(texels);
        staging.flip();

        int prevBinding = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        int prevAlign = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        int prevRowLen = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
        int prevSkipRows = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS);
        int prevSkipPixels = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS);
        try {
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 4);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
            if (glTexture == 0) {
                glTexture = GL11C.glGenTextures();
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexture);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
                GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_RG16I, MASK_SIZE, MASK_SIZE, 0,
                        GL30C.GL_RG_INTEGER, GL11C.GL_SHORT, staging);
            } else {
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexture);
                GL11C.glTexSubImage2D(GL11C.GL_TEXTURE_2D, 0, 0, 0, MASK_SIZE, MASK_SIZE,
                        GL30C.GL_RG_INTEGER, GL11C.GL_SHORT, staging);
            }
            System.arraycopy(texels, 0, uploaded, 0, texels.length);
            uploadedOriginCx = originCx;
            uploadedOriginCz = originCz;
            texDirty = false;
        } finally {
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, prevAlign);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, prevRowLen);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevBinding);
        }
    }

    /** Render thread: deletes the {@code GL_RG16I} mask texture cleanly when {@link ZoomPatch} closes. */
    void close() {
        if (glTexture != 0) {
            GL11C.glDeleteTextures(glTexture);
            glTexture = 0;
        }
        clearData();
        staging = null;
    }

    /** Clears active tile data without releasing the reusable GL texture handle. */
    void clearData() {
        count = 0;
        activeCount = 0;
        bounds[0] = Float.POSITIVE_INFINITY;
        bounds[1] = Float.POSITIVE_INFINITY;
        bounds[2] = Float.NEGATIVE_INFINITY;
        bounds[3] = Float.NEGATIVE_INFINITY;
        Arrays.fill(texels, (short) 0);
        texDirty = true;
    }

    /**
     * Updates this mask in-place from {@code boxes} relative to {@code (camX, camY, camZ)}, reusing the underlying
     * {@code GL_RG16I} texture across frames. Returns {@code false} if {@code boxes} is empty.
     */
    boolean update(List<Box> boxes, double camX, double camY, double camZ) {
        int total = boxes.size();
        if (total == 0) {
            clearData();
            return false;
        }
        int legacyCount = Math.min(MAX, total);
        if (tiles.length < legacyCount * 4) tiles = new float[legacyCount * 4];
        count = legacyCount;
        activeCount = total;
        bounds[0] = Float.POSITIVE_INFINITY;
        bounds[1] = Float.POSITIVE_INFINITY;
        bounds[2] = Float.NEGATIVE_INFINITY;
        bounds[3] = Float.NEGATIVE_INFINITY;

        int minCx = Integer.MAX_VALUE, maxCx = Integer.MIN_VALUE;
        int minCz = Integer.MAX_VALUE, maxCz = Integer.MIN_VALUE;
        for (int i = 0; i < total; i++) {
            Box box = boxes.get(i);
            if (box.cx < minCx) minCx = box.cx;
            if (box.cx > maxCx) maxCx = box.cx;
            if (box.cz < minCz) minCz = box.cz;
            if (box.cz > maxCz) maxCz = box.cz;
            if (i < legacyCount) {
                float x = CameraSpace.relative(box.cx * 16.0, camX), z = CameraSpace.relative(box.cz * 16.0, camZ);
                tiles[i * 4] = x;
                tiles[i * 4 + 1] = z;
                tiles[i * 4 + 2] = CameraSpace.relative(box.minY * 16.0 - box.drop, camY);
                tiles[i * 4 + 3] = CameraSpace.relative((box.maxY + 1) * 16.0 - box.drop, camY);
                bounds[0] = Math.min(bounds[0], x);
                bounds[1] = Math.min(bounds[1], z);
                bounds[2] = Math.max(bounds[2], x + 16);
                bounds[3] = Math.max(bounds[3], z + 16);
            }
        }

        // Center the 64x64 column grid on the midpoint of all active tiles.
        int centerCx = minCx + ((maxCx - minCx) >>> 1);
        int centerCz = minCz + ((maxCz - minCz) >>> 1);
        originCx = centerCx - (MASK_SIZE >> 1);
        originCz = centerCz - (MASK_SIZE >> 1);
        Arrays.fill(texels, (short) 0);
        for (int i = 0; i < total; i++) {
            Box box = boxes.get(i);
            int tx = box.cx - originCx;
            int tz = box.cz - originCz;
            if (tx < 0 || tx >= MASK_SIZE || tz < 0 || tz >= MASK_SIZE) continue;
            short r = encodeCubeY(box.minY);
            short g = encodeCubeY(box.maxY + 1);
            if (r == 0 && g == 0) g = 1;
            int idx = (tz * MASK_SIZE + tx) * 2;
            short curR = texels[idx], curG = texels[idx + 1];
            if (curR == 0 && curG == 0) {
                texels[idx] = r;
                texels[idx + 1] = g;
            } else {
                texels[idx] = (short) Math.min(curR, r);
                texels[idx + 1] = (short) Math.max(curG, g);
            }
        }
        texDirty = glTexture == 0
                || originCx != uploadedOriginCx
                || originCz != uploadedOriginCz
                || !Arrays.equals(texels, uploaded);
        return true;
    }

    static short encodeCubeY(int cubeY) {
        return (short) Math.clamp((long) cubeY + Y_BIAS, Short.MIN_VALUE, Short.MAX_VALUE);
    }

    /**
     * Whether the patch draws, and so masks far terrain, this frame (non-shader-pack gate): only with the flag on,
     * far terrain in its own depth, no shader pack, and the patch's shader built.
     */
    static boolean gate(boolean enabled, boolean precise, boolean pack, boolean shaderReady) {
        return enabled && precise && !pack && shaderReady;
    }

    /** The mask for these tiles from a camera at {@code camX}, {@code camY}, {@code camZ}; null for no tiles. */
    @Nullable static ZoomMask of(List<Box> boxes, double camX, double camY, double camZ) {
        if (boxes.isEmpty()) return null;
        ZoomMask mask = new ZoomMask();
        mask.update(boxes, camX, camY, camZ);
        return mask;
    }

    /**
     * Where a cube's corner is drawn from the camera: subtracted in double, then made a float, so a patch twenty million
     * blocks out is placed as finely as one at the origin (see {@link CameraSpace}); {@code drop} lowers it for the curve.
     */
    static float[] origin(int cubeX, int cubeY, int cubeZ, double camX, double camY, double camZ, double drop) {
        return new float[] {CameraSpace.relative(cubeX * 16.0, camX), CameraSpace.relative(cubeY * 16.0 - drop, camY), CameraSpace.relative(cubeZ * 16.0, camZ)};
    }

    /**
     * Chains two depth hooks without replacing what was set before, asking {@code ours} first.
     */
    static BooleanSupplier chain(BooleanSupplier before, BooleanSupplier ours) {
        return () -> ours.getAsBoolean() || before.getAsBoolean();
    }

    /**
     * Whether a point drawn at {@code x}, {@code y}, {@code z} from the camera lies in a tile of the legacy mask, as
     * the shader tests the voxel behind a face: for the tests.
     */
    boolean hides(float x, float y, float z) {
        if (count == 0 || x < bounds[0] || z < bounds[1] || x > bounds[2] || z > bounds[3]) return false;
        for (int i = 0; i < count; i++) {
            float tx = tiles[i * 4], tz = tiles[i * 4 + 1];
            if (x >= tx && x <= tx + 16 && z >= tz && z <= tz + 16 && y >= tiles[i * 4 + 2] && y <= tiles[i * 4 + 3]) return true;
        }
        return false;
    }

    /** CPU-side test helper matching the GLSL {@code isampler2D} lookup on the 64x64 {@code GL_RG16I} mask texture. */
    boolean hidesInMaskGrid(int cx, int cz, int cubeY) {
        if (activeCount == 0) return false;
        int tx = cx - originCx, tz = cz - originCz;
        if (tx < 0 || tx >= MASK_SIZE || tz < 0 || tz >= MASK_SIZE) return false;
        int idx = (tz * MASK_SIZE + tx) * 2;
        short r = texels[idx], g = texels[idx + 1];
        if (r == 0 && g == 0) return false;
        int minCubeY = r - Y_BIAS;
        int maxCubeYExclusive = g - Y_BIAS;
        return cubeY >= minCubeY && cubeY < maxCubeYExclusive;
    }

    /** CPU-side test helper returning raw encoded {@code (r, g)} shorts for column {@code (cx, cz)}. */
    short[] rawTexel(int cx, int cz) {
        int tx = cx - originCx, tz = cz - originCz;
        if (activeCount == 0 || tx < 0 || tx >= MASK_SIZE || tz < 0 || tz >= MASK_SIZE) return new short[] {0, 0};
        int idx = (tz * MASK_SIZE + tx) * 2;
        return new short[] {texels[idx], texels[idx + 1]};
    }
}

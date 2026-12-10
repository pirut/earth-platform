package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import io.earthplatform.minecraft.platform.ClientPlatform;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryUtil;

/**
 * Mipmapped, anisotropically filtered {@code GL_TEXTURE_2D_ARRAY} holding every block sprite shown
 * by far terrain as its own {@code 16x16} tile slice with hardware {@code GL_REPEAT} wrapping.
 *
 * <p>Each sprite gets a full 5-level mip chain ({@code 16x16} down to {@code 1x1}) computed on the
 * CPU in linear light space ({@code sRGB -> linear -> box -> linear -> sRGB}) with transparent-pixel
 * colour bleeding and cutout alpha-coverage preservation. Distant terrain therefore tiles cleanly at
 * 1-block scale with zero atlas bleeding, zero darkening/muddying, and zero shimmer on both plain
 * Minecraft and Iris/Photon shader packs while using only a single texture image unit.
 *
 * <p>Layer {@code 0} is always opaque white. Real sprites occupy layers {@code 1..MAX_LAYERS-1}.
 * {@link #register} is thread-safe for mesher workers; {@link #uploadPending} and {@link #close}
 * run on the render thread.
 */
final class FarTextureArray {
    /** Base tile resolution in texels and full mip chain depth (16, 8, 4, 2, 1). */
    static final int SIZE = 16;
    static final int MIP_LEVELS = 5;
    /** Total texels across all 5 mip levels: 256 + 64 + 16 + 4 + 1 = 341. */
    private static final int MIP_TEXELS = 341;
    private static final int LAYER_BYTES = MIP_TEXELS * 4;
    /** Soft upper bound on distinct sprites; further clamped to GL_MAX_ARRAY_TEXTURE_LAYERS on upload. */
    static final int MAX_LAYERS = 2048;
    private static final int INITIAL_CAPACITY = 256;

    private static final float[] SRGB_TO_LINEAR = new float[256];
    static {
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            SRGB_TO_LINEAR[i] = (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
    }

    private final ConcurrentHashMap<TextureAtlasSprite, Integer> spriteLayers = new ConcurrentHashMap<>();
    private final List<byte[]> layers = new ArrayList<>();
    private final Object lock = new Object();
    private volatile int generation;

    // Render-thread GL state.
    private int texture;
    private int capacity;
    private int uploaded;
    private int uploadedGeneration;
    private int maxGpuLayers;

    FarTextureArray() {
        layers.add(whiteLayer());
    }

    /**
     * Registers a block atlas sprite and returns its 1-based layer index, or {@code 0} if the sprite
     * cannot be read or the layer table is full. Safe to call from mesher worker threads.
     */
    int register(TextureAtlasSprite sprite) {
        Integer existing = spriteLayers.get(sprite);
        if (existing != null) return existing;
        byte[] mips = buildMipChain(sprite);
        if (mips == null) return 0;
        synchronized (lock) {
            Integer again = spriteLayers.get(sprite);
            if (again != null) return again;
            if (layers.size() >= MAX_LAYERS) return 0;
            int id = layers.size();
            layers.add(mips);
            spriteLayers.put(sprite, id);
            return id;
        }
    }

    /** Drops all registered sprites (e.g. after a resource pack reload); GPU texture refreshes on next draw. */
    void clear() {
        synchronized (lock) {
            spriteLayers.clear();
            layers.clear();
            layers.add(whiteLayer());
            generation++;
        }
    }

    /** Render thread: uploads any newly registered sprites and grows or recreates the GL texture as needed. */
    void uploadPending() {
        RenderSystem.assertOnRenderThread();
        int gen;
        int total;
        List<byte[]> toUpload = null;
        int uploadFrom;
        boolean reuploadAll;
        synchronized (lock) {
            gen = generation;
            total = layers.size();
            if (texture != 0 && gen == uploadedGeneration && total <= uploaded) return;
            if (maxGpuLayers == 0) {
                maxGpuLayers = Math.min(MAX_LAYERS, Math.max(INITIAL_CAPACITY, GL11C.glGetInteger(GL30C.GL_MAX_ARRAY_TEXTURE_LAYERS)));
            }
            int limit = Math.min(total, maxGpuLayers);
            reuploadAll = texture == 0 || gen != uploadedGeneration || limit > capacity;
            uploadFrom = reuploadAll ? 0 : uploaded;
            if (limit > uploadFrom) {
                toUpload = new ArrayList<>(limit - uploadFrom);
                for (int i = uploadFrom; i < limit; i++) toUpload.add(layers.get(i));
            }
        }
        if (toUpload == null || toUpload.isEmpty()) return;

        int limit = uploadFrom + toUpload.size();
        int active = GlStateManager._getActiveTexture();
        int prevArray = GL11C.glGetInteger(GL30C.GL_TEXTURE_BINDING_2D_ARRAY);
        int prevUnpackBuf = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int prevRowLength = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
        int prevSkipRows = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS);
        int prevSkipPixels = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS);
        int prevAlignment = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        try {
            if (prevUnpackBuf != 0) GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 4);

            if (reuploadAll) {
                int newCap = Math.max(INITIAL_CAPACITY, capacity);
                while (newCap < limit && newCap < maxGpuLayers) newCap = Math.min(maxGpuLayers, newCap * 2);
                if (gen != uploadedGeneration) {
                    newCap = INITIAL_CAPACITY;
                    while (newCap < limit && newCap < maxGpuLayers) newCap = Math.min(maxGpuLayers, newCap * 2);
                }
                if (texture == 0) texture = GL11C.glGenTextures();
                GL11C.glBindTexture(GL30C.GL_TEXTURE_2D_ARRAY, texture);
                for (int mip = 0; mip < MIP_LEVELS; mip++) {
                    int dim = SIZE >> mip;
                    GL12C.glTexImage3D(GL30C.GL_TEXTURE_2D_ARRAY, mip, GL11C.GL_RGBA8, dim, dim, newCap, 0,
                            GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
                }
                GL11C.glTexParameteri(GL30C.GL_TEXTURE_2D_ARRAY, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR_MIPMAP_LINEAR);
                GL11C.glTexParameteri(GL30C.GL_TEXTURE_2D_ARRAY, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
                GL11C.glTexParameteri(GL30C.GL_TEXTURE_2D_ARRAY, GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_REPEAT);
                GL11C.glTexParameteri(GL30C.GL_TEXTURE_2D_ARRAY, GL11C.GL_TEXTURE_WRAP_T, GL11C.GL_REPEAT);
                GL11C.glTexParameteri(GL30C.GL_TEXTURE_2D_ARRAY, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
                GL11C.glTexParameteri(GL30C.GL_TEXTURE_2D_ARRAY, GL12C.GL_TEXTURE_MAX_LEVEL, MIP_LEVELS - 1);
                if (GL.getCapabilities().GL_EXT_texture_filter_anisotropic) {
                    float maxAniso = GL11C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
                    GL11C.glTexParameterf(GL30C.GL_TEXTURE_2D_ARRAY, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                            Math.min(16.0F, Math.max(1.0F, maxAniso)));
                }
                capacity = newCap;
                uploaded = 0;
                uploadedGeneration = gen;
            } else {
                GL11C.glBindTexture(GL30C.GL_TEXTURE_2D_ARRAY, texture);
            }

            int batchCount = toUpload.size();
            ByteBuffer staging = MemoryUtil.memAlloc(SIZE * SIZE * 4 * batchCount);
            try {
                int mipOffset = 0;
                for (int mip = 0; mip < MIP_LEVELS; mip++) {
                    int dim = SIZE >> mip;
                    int sliceBytes = dim * dim * 4;
                    staging.clear();
                    for (int i = 0; i < batchCount; i++) {
                        staging.put(toUpload.get(i), mipOffset, sliceBytes);
                    }
                    staging.flip();
                    GL12C.glTexSubImage3D(GL30C.GL_TEXTURE_2D_ARRAY, mip, 0, 0, uploadFrom, dim, dim, batchCount,
                            GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, staging);
                    mipOffset += sliceBytes;
                }
            } finally {
                MemoryUtil.memFree(staging);
            }
            uploaded = limit;
        } finally {
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, prevRowLength);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, prevAlignment);
            if (prevUnpackBuf != 0) GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, prevUnpackBuf);
            GL11C.glBindTexture(GL30C.GL_TEXTURE_2D_ARRAY, prevArray);
            GlStateManager._activeTexture(active);
        }
    }

    /** True once at least one block sprite (beyond white layer 0) is uploaded on the GPU. */
    boolean ready() { return texture != 0 && uploaded > 1; }

    /** The GL_TEXTURE_2D_ARRAY handle, or 0 before upload. */
    int texture() { return texture; }

    /** Number of layers currently uploaded on the GPU (including white layer 0). */
    int uploadedLayers() { return uploaded; }

    /** Render thread: frees the GL texture and clears CPU copies. */
    void close() {
        RenderSystem.assertOnRenderThread();
        if (texture != 0) {
            GL11C.glDeleteTextures(texture);
            texture = 0;
        }
        capacity = 0;
        uploaded = 0;
        synchronized (lock) {
            spriteLayers.clear();
            layers.clear();
            layers.add(whiteLayer());
            generation++;
        }
    }

    /** Builds a 5-level linear-space mip chain for one sprite (frame 0), resampled to 16x16 if needed. */
    static byte[] buildMipChain(TextureAtlasSprite sprite) {
        try {
            NativeImage image = ClientPlatform.INSTANCE.originalImage(sprite.contents());
            int srcW = sprite.contents().width();
            int srcH = sprite.contents().height();
            if (srcW <= 0 || srcH <= 0) return null;

            // Decode frame 0 into linear RGB + alpha and compute opaque mean RGB for transparent bleed fill.
            float[] srcR = new float[srcW * srcH];
            float[] srcG = new float[srcW * srcH];
            float[] srcB = new float[srcW * srcH];
            float[] srcA = new float[srcW * srcH];
            double sumR = 0.0, sumG = 0.0, sumB = 0.0;
            int opaqueCount = 0;
            double anyR = 0.0, anyG = 0.0, anyB = 0.0;
            int anyCount = 0;

            for (int y = 0; y < srcH; y++) {
                int row = y * srcW;
                for (int x = 0; x < srcW; x++) {
                    int abgr = image.getPixelRGBA(x, y);
                    int ri = abgr & 255, gi = (abgr >> 8) & 255, bi = (abgr >> 16) & 255, ai = abgr >>> 24;
                    float lr = SRGB_TO_LINEAR[ri], lg = SRGB_TO_LINEAR[gi], lb = SRGB_TO_LINEAR[bi];
                    float a = ai / 255.0F;
                    int idx = row + x;
                    srcR[idx] = lr;
                    srcG[idx] = lg;
                    srcB[idx] = lb;
                    srcA[idx] = a;
                    if (ai >= 128) {
                        sumR += lr; sumG += lg; sumB += lb;
                        opaqueCount++;
                    }
                    if (ai > 0) {
                        anyR += lr; anyG += lg; anyB += lb;
                        anyCount++;
                    }
                }
            }
            float bleedR, bleedG, bleedB;
            if (opaqueCount > 0) {
                bleedR = (float) (sumR / opaqueCount);
                bleedG = (float) (sumG / opaqueCount);
                bleedB = (float) (sumB / opaqueCount);
            } else if (anyCount > 0) {
                bleedR = (float) (anyR / anyCount);
                bleedG = (float) (anyG / anyCount);
                bleedB = (float) (anyB / anyCount);
            } else {
                bleedR = bleedG = bleedB = 1.0F;
            }

            // Resample frame 0 to 16x16 in linear space with alpha-weighted colour and bleed fill.
            float[] curR = new float[SIZE * SIZE];
            float[] curG = new float[SIZE * SIZE];
            float[] curB = new float[SIZE * SIZE];
            float[] curA = new float[SIZE * SIZE];
            if (srcW == SIZE && srcH == SIZE) {
                for (int i = 0; i < SIZE * SIZE; i++) {
                    if (srcA[i] < 0.0625F) {
                        curR[i] = bleedR; curG[i] = bleedG; curB[i] = bleedB;
                    } else {
                        curR[i] = srcR[i]; curG[i] = srcG[i]; curB[i] = srcB[i];
                    }
                    curA[i] = srcA[i];
                }
            } else {
                for (int dy = 0; dy < SIZE; dy++) {
                    int y0 = (dy * srcH) / SIZE;
                    int y1 = Math.max(y0 + 1, ((dy + 1) * srcH) / SIZE);
                    for (int dx = 0; dx < SIZE; dx++) {
                        int x0 = (dx * srcW) / SIZE;
                        int x1 = Math.max(x0 + 1, ((dx + 1) * srcW) / SIZE);
                        double rAcc = 0.0, gAcc = 0.0, bAcc = 0.0, aWeight = 0.0, aAcc = 0.0;
                        int n = 0;
                        for (int sy = y0; sy < y1; sy++) {
                            int row = sy * srcW;
                            for (int sx = x0; sx < x1; sx++) {
                                int si = row + sx;
                                float a = srcA[si];
                                aAcc += a;
                                if (a > 0.0F) {
                                    rAcc += srcR[si] * a;
                                    gAcc += srcG[si] * a;
                                    bAcc += srcB[si] * a;
                                    aWeight += a;
                                }
                                n++;
                            }
                        }
                        int di = dy * SIZE + dx;
                        if (aWeight > 1.0E-5) {
                            curR[di] = (float) (rAcc / aWeight);
                            curG[di] = (float) (gAcc / aWeight);
                            curB[di] = (float) (bAcc / aWeight);
                        } else {
                            curR[di] = bleedR;
                            curG[di] = bleedG;
                            curB[di] = bleedB;
                        }
                        curA[di] = (float) (aAcc / Math.max(1, n));
                    }
                }
            }

            // Measure base alpha coverage to preserve cutout silhouettes (leaves, grass-side overlays).
            int covered = 0, binary = 0;
            for (int i = 0; i < SIZE * SIZE; i++) {
                float a = curA[i];
                if (a >= 0.5F) covered++;
                if (a <= 0.1F || a >= 0.9F) binary++;
            }
            float baseCoverage = covered / (float) (SIZE * SIZE);
            boolean cutout = binary >= (SIZE * SIZE * 4) / 5 && baseCoverage > 0.04F && baseCoverage < 0.98F;

            byte[] out = new byte[LAYER_BYTES];
            int outOffset = 0;
            int dim = SIZE;
            for (int mip = 0; mip < MIP_LEVELS; mip++) {
                int count = dim * dim;
                for (int i = 0; i < count; i++) {
                    out[outOffset++] = linearToSrgbByte(curR[i]);
                    out[outOffset++] = linearToSrgbByte(curG[i]);
                    out[outOffset++] = linearToSrgbByte(curB[i]);
                    out[outOffset++] = clampByte(curA[i]);
                }
                if (mip + 1 == MIP_LEVELS) break;

                int nextDim = dim >> 1;
                float[] nextR = new float[nextDim * nextDim];
                float[] nextG = new float[nextDim * nextDim];
                float[] nextB = new float[nextDim * nextDim];
                float[] nextA = new float[nextDim * nextDim];
                for (int ny = 0; ny < nextDim; ny++) {
                    int r0 = (ny * 2) * dim;
                    int r1 = r0 + dim;
                    for (int nx = 0; nx < nextDim; nx++) {
                        int c0 = nx * 2;
                        int i00 = r0 + c0, i10 = i00 + 1, i01 = r1 + c0, i11 = i01 + 1;
                        float a00 = curA[i00], a10 = curA[i10], a01 = curA[i01], a11 = curA[i11];
                        float aSum = a00 + a10 + a01 + a11;
                        int ni = ny * nextDim + nx;
                        nextA[ni] = aSum * 0.25F;
                        if (aSum > 1.0E-5F) {
                            float inv = 1.0F / aSum;
                            nextR[ni] = (curR[i00] * a00 + curR[i10] * a10 + curR[i01] * a01 + curR[i11] * a11) * inv;
                            nextG[ni] = (curG[i00] * a00 + curG[i10] * a10 + curG[i01] * a01 + curG[i11] * a11) * inv;
                            nextB[ni] = (curB[i00] * a00 + curB[i10] * a10 + curB[i01] * a01 + curB[i11] * a11) * inv;
                        } else {
                            nextR[ni] = bleedR;
                            nextG[ni] = bleedG;
                            nextB[ni] = bleedB;
                        }
                    }
                }
                if (cutout) {
                    if (nextDim == 1) {
                        nextA[0] = baseCoverage;
                    } else {
                        preserveAlphaCoverage(nextA, baseCoverage);
                    }
                }
                curR = nextR;
                curG = nextG;
                curB = nextB;
                curA = nextA;
                dim = nextDim;
            }
            return out;
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /** Scales a cutout mip's alphas so the fraction >= 0.5 stays close to {@code targetCoverage}. */
    private static void preserveAlphaCoverage(float[] alphas, float targetCoverage) {
        int n = alphas.length;
        int target = Math.max(1, Math.min(n - 1, Math.round(targetCoverage * n)));
        float lo = 0.5F, hi = 2.5F;
        for (int iter = 0; iter < 8; iter++) {
            float mid = 0.5F * (lo + hi);
            int pass = 0;
            for (float a : alphas) if (a * mid >= 0.5F) pass++;
            if (pass < target) lo = mid;
            else hi = mid;
        }
        float scale = 0.5F * (lo + hi);
        for (int i = 0; i < n; i++) {
            alphas[i] = Math.min(1.0F, alphas[i] * scale);
        }
    }

    private static byte[] whiteLayer() {
        byte[] white = new byte[LAYER_BYTES];
        Arrays.fill(white, (byte) 0xFF);
        return white;
    }

    private static byte linearToSrgbByte(float linear) {
        if (linear <= 0.0F) return 0;
        if (linear >= 1.0F) return (byte) 0xFF;
        double srgb = linear <= 0.0031308 ? linear * 12.92 : 1.055 * Math.pow(linear, 1.0 / 2.4) - 0.055;
        return clampByte((float) srgb);
    }

    private static byte clampByte(float v) {
        int i = Math.round(v * 255.0F);
        return (byte) (i < 0 ? 0 : Math.min(255, i));
    }
}

package io.earthplatform.minecraft.cubic.client;

/** Keep mapped writes and water vertex translation bounded, always ending on a full texel or quad. */
final class UploadSlice {
    static final int BYTES = Math.clamp(Integer.getInteger("earthplatform.far.uploadSliceKb", 64), 1, 256) * 1024;

    static int count(int remaining, int stride) {
        return Math.min(remaining, Math.max(1, BYTES / stride));
    }

    private UploadSlice() {}
}

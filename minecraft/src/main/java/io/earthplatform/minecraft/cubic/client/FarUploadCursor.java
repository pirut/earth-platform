package io.earthplatform.minecraft.cubic.client;

/** Advances one private allocation through faces, grid, water and four walls.
 * The renderer installs it only after the last part, or discards it when its owner changes. */
abstract class FarUploadCursor<C> {
    private static final int PARTS = 7;
    private int part, offset;

    abstract void begin();
    abstract int units(int part);
    abstract int stride(int part);
    abstract void write(C owner, int part, int offset, int count);
    abstract void discard();

    final boolean finished() { return part == PARTS; }

    final long advance(boolean live, C owner) {
        if (!live) {
            discard();
            part = PARTS;
            return 0;
        }
        if (part == 0 && offset == 0) begin();
        while (!finished()) {
            int remaining = units(part) - offset;
            if (remaining > 0) {
                int stride = stride(part);
                int count = UploadSlice.count(remaining, stride);
                write(owner, part, offset, count);
                offset += count;
                if (count == remaining) { part++; offset = 0; }
                return (long) count * stride;
            }
            part++;
            offset = 0;
        }
        return 0;
    }
}

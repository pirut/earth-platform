package io.earthplatform.geography.globe;

import java.io.IOException;
import java.util.Arrays;

/**
 * Decodes lossless WebP images (VP8L), written from their published specification, RFC 9649. Java
 * has no reader for them, and elevation tiles come in them.
 *
 * <p>The caller says how large the image must be, and anything else is refused before its pixels
 * are allocated. Lossy, animated, cut short or damaged files are an {@link IOException}. Every
 * step of the work either reads bits, of which there are only so many, or fills pixels, so no file
 * can keep it busy or make it hold more than a few times the image's own size.
 */
final class LosslessWebp {
    private static final int LENGTHS = 24, DISTANCES = 40, MAX_CODE_BITS = 15;
    /** Codes no longer than this are read with one look into a table; the longer ones take a second. */
    private static final int ROOT_BITS = 8;
    /** Code table entries one image may hold. Real tiles of 512 pixels use well under a tenth of it. */
    private static final int MAX_TABLE_ENTRIES = 1 << 22;
    private static final int BLACK = 0xFF000000;

    /** The order code length code lengths are stored in (section 3.7.2.1.2). */
    private static final int[] LENGTH_ORDER = {17, 18, 0, 1, 2, 3, 4, 5, 16, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};

    /** The first 120 distances: columns to the left, then rows up (section 3.6.2.2.1). */
    private static final byte[] NEAR = {
            0, 1, 1, 0, 1, 1, -1, 1, 0, 2, 2, 0, 1, 2, -1, 2, 2, 1, -2, 1, 2, 2, -2, 2, 0, 3, 3, 0, 1, 3, -1, 3,
            3, 1, -3, 1, 2, 3, -2, 3, 3, 2, -3, 2, 0, 4, 4, 0, 1, 4, -1, 4, 4, 1, -4, 1, 3, 3, -3, 3, 2, 4, -2, 4,
            4, 2, -4, 2, 0, 5, 3, 4, -3, 4, 4, 3, -4, 3, 5, 0, 1, 5, -1, 5, 5, 1, -5, 1, 2, 5, -2, 5, 5, 2, -5, 2,
            4, 4, -4, 4, 3, 5, -3, 5, 5, 3, -5, 3, 0, 6, 6, 0, 1, 6, -1, 6, 6, 1, -6, 1, 2, 6, -2, 6, 6, 2, -6, 2,
            4, 5, -4, 5, 5, 4, -5, 4, 3, 6, -3, 6, 6, 3, -6, 3, 0, 7, 7, 0, 1, 7, -1, 7, 5, 5, -5, 5, 7, 1, -7, 1,
            4, 6, -4, 6, 6, 4, -6, 4, 2, 7, -2, 7, 7, 2, -7, 2, 3, 7, -3, 7, 7, 3, -7, 3, 5, 6, -5, 6, 6, 5, -6, 5,
            8, 0, 4, 7, -4, 7, 7, 4, -7, 4, 8, 1, 8, 2, 6, 6, -6, 6, 8, 3, 5, 7, -5, 7, 7, 5, -7, 5, 8, 4, 6, 7,
            -6, 7, 7, 6, -7, 6, 8, 5, 7, 7, -7, 7, 8, 6, 8, 7};

    private final byte[] data;
    private final int end;
    private int next;
    private long bits;
    private int held;
    private int tableEntries;

    private LosslessWebp(byte[] data, int from, int to) {
        this.data = data;
        this.next = from;
        this.end = to;
    }

    /** The image's pixels as ARGB, row by row from the top. */
    static int[] decode(byte[] file, int width, int height) throws IOException {
        if (width < 1 || height < 1 || (long) width * height > 1 << 24) throw new IllegalArgumentException("Unsupported size " + width + "x" + height);
        if (file.length < 20 || !named(file, 0, "RIFF") || !named(file, 8, "WEBP")) throw new IOException("Not a WebP file");
        long whole = 8 + size(file, 4);
        if (whole > file.length) throw new IOException("WebP file cut short");
        for (long at = 12; at + 8 <= whole; ) {
            int chunk = (int) at;
            long size = size(file, chunk + 4);
            if (at + 8 + size > whole) throw new IOException("WebP chunk past the end of the file");
            if (named(file, chunk, "VP8L")) return new LosslessWebp(file, chunk + 8, (int) (at + 8 + size)).image(width, height);
            if (named(file, chunk, "VP8 ")) throw new IOException("Lossy WebP");
            if (named(file, chunk, "ANIM") || named(file, chunk, "ANMF")) throw new IOException("Animated WebP");
            at += 8 + size + (size & 1);
        }
        throw new IOException("WebP file without an image");
    }

    private static boolean named(byte[] file, int at, String name) {
        for (int i = 0; i < 4; i++) if (file[at + i] != name.charAt(i)) return false;
        return true;
    }

    private static long size(byte[] file, int at) {
        return (file[at] & 0xFF) | (file[at + 1] & 0xFF) << 8 | (file[at + 2] & 0xFF) << 16 | (file[at + 3] & 0xFFL) << 24;
    }

    // Bits, least significant first.

    /** Tops the held bits up to at least 56, or to all there are. */
    private void fill() {
        while (held <= 56 && next < end) {
            bits |= (data[next++] & 0xFFL) << held;
            held += 8;
        }
    }

    private void drop(int count) throws IOException {
        if (count > held) throw new IOException("WebP image cut short");
        bits >>>= count;
        held -= count;
    }

    private int bits(int count) throws IOException {
        if (held < count) fill();
        int value = (int) (bits & (1L << count) - 1);
        drop(count);
        return value;
    }

    // Prefix codes. A table's entry holds a symbol shifted left by 4 with its code's length below it. Entries of the
    // first 256 whose codes are longer hold instead, negated, where their second table starts and how many bits it takes.

    private int symbol(int[] table) throws IOException {
        if (table.length == 1) return table[0];
        if (held < MAX_CODE_BITS) fill();
        int entry = table[(int) bits & (1 << ROOT_BITS) - 1];
        if (entry < 0) {
            int second = -entry;
            entry = table[(second >> 4) + ((int) (bits >>> ROOT_BITS) & (1 << (second & 15)) - 1)];
        }
        drop(entry & 15);
        return entry >> 4;
    }

    /** The table for codes of these lengths, which must use up every code there is; one entry, the symbol, for a lone code. */
    private int[] table(int[] lengths, int symbols) throws IOException {
        int[] count = new int[MAX_CODE_BITS + 1];
        int used = 0, last = 0, longest = 0;
        for (int s = 0; s < symbols; s++) {
            int length = lengths[s];
            if (length == 0) continue;
            count[length]++;
            used++;
            last = s;
            longest = Math.max(longest, length);
        }
        if (used == 0) throw new IOException("WebP code without symbols");
        if (used == 1) {
            // RFC 9649 gives a lone code the length 1 and reads no bits for it.
            if (longest != 1) throw new IOException("WebP code incomplete");
            return kept(new int[]{last});
        }
        int left = 1;
        int[] code = new int[MAX_CODE_BITS + 2];
        for (int length = 1; length <= MAX_CODE_BITS; length++) {
            left = (left << 1) - count[length];
            if (left < 0) throw new IOException("WebP code with too many symbols");
            code[length + 1] = (code[length] + count[length]) << 1;
        }
        if (left != 0) throw new IOException("WebP code incomplete");

        // Codes are handed out by length and then symbol, and stand in the stream first bit first.
        int root = 1 << ROOT_BITS, size = root;
        int[] deepest = new int[longest > ROOT_BITS ? root : 0], reversed = new int[symbols];
        for (int s = 0; s < symbols; s++) {
            int length = lengths[s];
            if (length == 0) continue;
            reversed[s] = Integer.reverse(code[length]++) >>> 32 - length;
            if (length > ROOT_BITS) {
                int start = reversed[s] & root - 1;
                deepest[start] = Math.max(deepest[start], length - ROOT_BITS);
            }
        }
        for (int deep : deepest) if (deep > 0) size += 1 << deep;
        int[] table = new int[size];
        int free = root;
        for (int start = 0; start < deepest.length; start++) {
            if (deepest[start] == 0) continue;
            table[start] = -(free << 4 | deepest[start]);
            free += 1 << deepest[start];
        }
        for (int s = 0; s < symbols; s++) {
            int length = lengths[s];
            if (length == 0) continue;
            int entry = s << 4 | length;
            if (length <= ROOT_BITS) {
                for (int at = reversed[s]; at < root; at += 1 << length) table[at] = entry;
            } else {
                int second = -table[reversed[s] & root - 1], from = second >> 4, to = from + (1 << (second & 15));
                for (int at = from + (reversed[s] >> ROOT_BITS); at < to; at += 1 << length - ROOT_BITS) table[at] = entry;
            }
        }
        return kept(table);
    }

    private int[] kept(int[] table) throws IOException {
        tableEntries += table.length;
        if (tableEntries > MAX_TABLE_ENTRIES) throw new IOException("WebP image with too many codes");
        return table;
    }

    /** Reads one code over an alphabet of {@code symbols}. */
    private int[] code(int symbols, int[] lengths) throws IOException {
        Arrays.fill(lengths, 0);
        if (bits(1) == 1) {
            boolean two = bits(1) == 1;
            int first = bits(bits(1) == 1 ? 8 : 1);
            int second = two ? bits(8) : first;
            if (first >= symbols || second >= symbols) throw new IOException("WebP code for an unknown symbol");
            lengths[first] = lengths[second] = 1;
            return table(lengths, symbols);
        }
        int[] own = new int[LENGTH_ORDER.length];
        int stored = 4 + bits(4);
        for (int i = 0; i < stored; i++) own[LENGTH_ORDER[i]] = bits(3);
        int limit = symbols;
        if (bits(1) == 1) {
            limit = 2 + bits(2 + 2 * bits(3));
            if (limit > symbols) throw new IOException("WebP code with too many symbols");
        }
        int before = tableEntries;
        int[] table = table(own, own.length);
        tableEntries = before;
        int previous = 8;
        for (int at = 0; at < symbols && limit > 0; limit--) {
            int read = symbol(table);
            if (read < 16) {
                lengths[at++] = read;
                if (read != 0) previous = read;
                continue;
            }
            int run = read == 16 ? 3 + bits(2) : read == 17 ? 3 + bits(3) : 11 + bits(7);
            if (at + run > symbols) throw new IOException("WebP code with too many symbols");
            Arrays.fill(lengths, at, at + run, read == 16 ? previous : 0);
            at += run;
        }
        return table(lengths, symbols);
    }

    // Images.

    /** A step to undo once the pixels are read, with what it needs for that. */
    private record Transform(int type, int blockBits, int width, int[] pixels) {}

    private int[] image(int width, int height) throws IOException {
        if (bits(8) != 0x2F) throw new IOException("Not a lossless WebP image");
        int across = bits(14) + 1, down = bits(14) + 1;
        if (across != width || down != height) throw new IOException("Unexpected WebP size " + across + "x" + down);
        bits(1);
        if (bits(3) != 0) throw new IOException("Unknown lossless WebP version");

        Transform[] transforms = new Transform[4];
        int count = 0, seen = 0;
        while (bits(1) == 1) {
            int type = bits(2);
            if ((seen & 1 << type) != 0) throw new IOException("WebP transform used twice");
            seen |= 1 << type;
            switch (type) {
                case 0, 1 -> {
                    int blockBits = bits(3) + 2;
                    transforms[count++] = new Transform(type, blockBits, across, pixels(blocks(across, blockBits), blocks(height, blockBits), false));
                }
                case 2 -> transforms[count++] = new Transform(type, 0, across, null);
                default -> {
                    int colours = bits(8) + 1;
                    int[] stored = pixels(colours, 1, false);
                    for (int i = 1; i < colours; i++) stored[i] = add(stored[i], stored[i - 1]);
                    int packing = colours <= 2 ? 3 : colours <= 4 ? 2 : colours <= 16 ? 1 : 0;
                    // An index past the last colour is transparent black.
                    transforms[count++] = new Transform(type, packing, across, Arrays.copyOf(stored, 256));
                    across = blocks(across, packing);
                }
            }
        }
        int[] pixels = pixels(across, height, true);
        while (count-- > 0) {
            Transform transform = transforms[count];
            switch (transform.type) {
                case 0 -> unpredict(pixels, transform, height);
                case 1 -> uncolour(pixels, transform, height);
                case 2 -> {
                    for (int i = 0; i < pixels.length; i++) {
                        int p = pixels[i], green = p >> 8 & 0xFF;
                        pixels[i] = p & 0xFF00FF00 | (p & 0xFF00FF) + (green << 16 | green) & 0xFF00FF;
                    }
                }
                default -> pixels = unindex(pixels, transform, height);
            }
        }
        return pixels;
    }

    private static int blocks(int pixels, int bits) { return pixels + (1 << bits) - 1 >> bits; }

    /** One stored image: its codes, then its pixels. Only the main one may use different codes in different blocks. */
    private int[] pixels(int width, int height, boolean main) throws IOException {
        int cacheBits = 0;
        if (bits(1) == 1) {
            cacheBits = bits(4);
            if (cacheBits < 1 || cacheBits > 11) throw new IOException("Unsupported WebP colour cache");
        }
        int[] blocks = null;
        int blockBits = 0, across = 0, groups = 1;
        if (main && bits(1) == 1) {
            blockBits = bits(3) + 2;
            across = blocks(width, blockBits);
            blocks = pixels(across, blocks(height, blockBits), false);
            for (int i = 0; i < blocks.length; i++) {
                blocks[i] = blocks[i] >> 8 & 0xFFFF;
                groups = Math.max(groups, blocks[i] + 1);
            }
        }
        // Groups no block names are read past, not kept.
        boolean[] wanted = new boolean[groups];
        if (blocks == null) wanted[0] = true;
        else for (int block : blocks) wanted[block] = true;
        int greens = 256 + LENGTHS + (cacheBits == 0 ? 0 : 1 << cacheBits);
        int[] lengths = new int[greens];
        int[][][] codes = new int[groups][][];
        for (int g = 0; g < groups; g++) {
            int before = tableEntries;
            int[][] group = {code(greens, lengths), code(256, lengths), code(256, lengths), code(256, lengths), code(DISTANCES, lengths)};
            if (wanted[g]) codes[g] = group;
            else tableEntries = before;
        }

        int[] out = new int[width * height];
        int[] cache = cacheBits == 0 ? null : new int[1 << cacheBits];
        int cached = 0, mask = blocks == null ? -1 : (1 << blockBits) - 1;
        int[][] group = codes[0];
        for (int at = 0, x = 0, y = 0; at < out.length; ) {
            if (blocks != null && (x & mask) == 0) group = codes[blocks[(y >> blockBits) * across + (x >> blockBits)]];
            int green = symbol(group[0]);
            if (green < 256) {
                int red = symbol(group[1]), blue = symbol(group[2]), alpha = symbol(group[3]);
                out[at++] = alpha << 24 | red << 16 | green << 8 | blue;
                if (++x == width) { x = 0; y++; }
            } else if (green < 256 + LENGTHS) {
                int length = number(green - 256), distance = number(symbol(group[4]));
                if (distance > 120) distance -= 120;
                else distance = Math.max(1, NEAR[2 * distance - 2] + NEAR[2 * distance - 1] * width);
                if (distance > at || length > out.length - at) throw new IOException("WebP copy from outside the image");
                for (int to = at + length; at < to; at++) out[at] = out[at - distance];
                x += length;
                y += x / width;
                x %= width;
                if (blocks != null && at < out.length) group = codes[blocks[(y >> blockBits) * across + (x >> blockBits)]];
            } else {
                // The cache is brought up to date only when it is read.
                for (; cached < at; cached++) cache[out[cached] * 0x1E35A7BD >>> 32 - cacheBits] = out[cached];
                out[at++] = cache[green - 256 - LENGTHS];
                if (++x == width) { x = 0; y++; }
            }
        }
        return out;
    }

    /** A length or distance from its prefix and the extra bits after it. */
    private int number(int prefix) throws IOException {
        if (prefix < 4) return prefix + 1;
        int extra = prefix - 2 >> 1;
        return ((2 + (prefix & 1)) << extra) + bits(extra) + 1;
    }

    // Undoing the transforms.

    /** Adds each of the four channels, keeping the low 8 bits. */
    private static int add(int a, int b) {
        return (a & 0xFF00FF00) + (b & 0xFF00FF00) & 0xFF00FF00 | (a & 0xFF00FF) + (b & 0xFF00FF) & 0xFF00FF;
    }

    /** The mean of each of the four channels, rounded down. */
    private static int mean(int a, int b) { return (a & b) + ((a ^ b) >>> 1 & 0x7F7F7F7F); }

    private static void unpredict(int[] pixels, Transform transform, int height) throws IOException {
        int width = transform.width, bits = transform.blockBits, across = blocks(width, bits);
        pixels[0] = add(pixels[0], BLACK);
        for (int x = 1; x < width; x++) pixels[x] = add(pixels[x], pixels[x - 1]);
        for (int y = 1; y < height; y++) {
            int row = y * width;
            pixels[row] = add(pixels[row], pixels[row - width]);
            for (int x = 1; x < width; ) {
                int mode = transform.pixels[(y >> bits) * across + (x >> bits)] >> 8 & 0xFF;
                int to = row + Math.min(width, (x >> bits) + 1 << bits);
                // Past the right edge, the pixel up and to the right is the next in memory: this row's first.
                for (int at = row + x, up = at - width; at < to; at++, up++) {
                    int left = pixels[at - 1], top = pixels[up];
                    pixels[at] = add(pixels[at], switch (mode) {
                        case 0 -> BLACK;
                        case 1 -> left;
                        case 2 -> top;
                        case 3 -> pixels[up + 1];
                        case 4 -> pixels[up - 1];
                        case 5 -> mean(mean(left, pixels[up + 1]), top);
                        case 6 -> mean(left, pixels[up - 1]);
                        case 7 -> mean(left, top);
                        case 8 -> mean(pixels[up - 1], top);
                        case 9 -> mean(top, pixels[up + 1]);
                        case 10 -> mean(mean(left, pixels[up - 1]), mean(top, pixels[up + 1]));
                        case 11 -> nearer(left, top, pixels[up - 1]);
                        case 12 -> gradient(left, top, pixels[up - 1]);
                        case 13 -> halfway(mean(left, top), pixels[up - 1]);
                        default -> throw new IOException("Unknown WebP predictor " + mode);
                    });
                }
                x = to - row;
            }
        }
    }

    /** Whichever of left and top lies closer to left + top - corner; top when neither does. */
    private static int nearer(int left, int top, int corner) {
        int fromLeft = 0, fromTop = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int c = corner >>> shift & 0xFF;
            fromLeft += Math.abs((top >>> shift & 0xFF) - c);
            fromTop += Math.abs((left >>> shift & 0xFF) - c);
        }
        return fromLeft < fromTop ? left : top;
    }

    private static int clamp(int value) { return value < 0 ? 0 : Math.min(value, 255); }

    private static int gradient(int left, int top, int corner) {
        return clamp((left >>> 24) + (top >>> 24) - (corner >>> 24)) << 24
                | clamp((left >> 16 & 0xFF) + (top >> 16 & 0xFF) - (corner >> 16 & 0xFF)) << 16
                | clamp((left >> 8 & 0xFF) + (top >> 8 & 0xFF) - (corner >> 8 & 0xFF)) << 8
                | clamp((left & 0xFF) + (top & 0xFF) - (corner & 0xFF));
    }

    private static int halfway(int a, int b) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int from = a >>> shift & 0xFF;
            out |= clamp(from + (from - (b >>> shift & 0xFF)) / 2) << shift;
        }
        return out;
    }

    private static void uncolour(int[] pixels, Transform transform, int height) {
        int width = transform.width, bits = transform.blockBits, across = blocks(width, bits);
        for (int y = 0, at = 0; y < height; y++) {
            for (int x = 0; x < width; ) {
                int element = transform.pixels[(y >> bits) * across + (x >> bits)];
                int redToBlue = (byte) (element >> 16), greenToBlue = (byte) (element >> 8), greenToRed = (byte) element;
                for (int to = Math.min(width, (x >> bits) + 1 << bits); x < to; x++, at++) {
                    int p = pixels[at], green = (byte) (p >> 8);
                    int red = (p >> 16) + (greenToRed * green >> 5) & 0xFF;
                    int blue = p + (greenToBlue * green >> 5) + (redToBlue * (byte) red >> 5) & 0xFF;
                    pixels[at] = p & 0xFF00FF00 | red << 16 | blue;
                }
            }
        }
    }

    /** Looks each pixel's colour up; small colour tables pack several pixels' indices into one. */
    private static int[] unindex(int[] packed, Transform transform, int height) {
        int width = transform.width, packing = transform.blockBits, across = blocks(width, packing);
        int each = 8 >> packing, mask = (1 << each) - 1;
        int[] out = new int[width * height];
        for (int y = 0, at = 0; y < height; y++)
            for (int x = 0; x < width; x++)
                out[at++] = transform.pixels[packed[y * across + (x >> packing)] >> 8 + (x & (1 << packing) - 1) * each & mask];
        return out;
    }
}

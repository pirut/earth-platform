package io.earthplatform.geography.globe;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;

/** Writes small tiled GeoTIFFs of heights for {@link BuildingHeightSourceTest}. */
final class HeightFixture {
    static final double WEST = 10, NORTH = 50, CELL = 0.01;

    int width = 40, height = 24, tile = 16;
    /** 16 writes signed shorts, 8 unsigned bytes. */
    int bits = 16;
    boolean big = true, lzw = true, sparseLast = false;
    double west = WEST, cell = CELL;
    /** Replaces the GDAL metadata written for {@link #scale}. */
    String metadata;
    int modelType = 2;
    /** Written as a 64-bit BitsPerSample when not 0. */
    long wideBits;
    /** Replaces where the directory says the offset table is, when not 0. */
    long offsetPointer;
    /** Directory entries written with another type and count than their bytes have: tag to {type, count}. */
    final Map<Integer, long[]> mislabelled = new HashMap<>();
    String scale = "0.100000000000000006";
    String noData = "-32767";
    /** Raw sample at a column and row. */
    IntBinaryOperator sample = (x, y) -> y * 100 + x;

    /** Where each tile's bytes ended up, filled by {@link #build}. */
    final List<long[]> blocks = new ArrayList<>();
    long offsetTable, countTable;

    private record Entry(int tag, int type, int count, byte[] value) {}

    byte[] build() {
        blocks.clear();
        int across = Math.ceilDiv(width, tile), down = Math.ceilDiv(height, tile), tiles = across * down;
        List<byte[]> data = new ArrayList<>();
        for (int t = 0; t < tiles; t++) {
            if (sparseLast && t == tiles - 1) {
                data.add(new byte[0]);
                continue;
            }
            ByteBuffer raw = ByteBuffer.allocate(tile * tile * bits / 8).order(ByteOrder.LITTLE_ENDIAN);
            for (int y = 0; y < tile; y++) {
                for (int x = 0; x < tile; x++) {
                    int gx = t % across * tile + x, gy = t / across * tile + y;
                    int value = gx < width && gy < height ? sample.applyAsInt(gx, gy) : (int) Double.parseDouble(noData);
                    if (bits == 16) raw.putShort((short) value);
                    else raw.put((byte) value);
                }
            }
            data.add(lzw ? compress(raw.array()) : raw.array());
        }

        // The header, then room enough that the tables and tiles are outside the first header block.
        long at = 40000;
        offsetTable = at;
        at += tiles * (big ? 8L : 4L);
        countTable = at;
        at += tiles * 4L;
        long[] offsets = new long[tiles], counts = new long[tiles];
        for (int t = 0; t < tiles; t++) {
            counts[t] = data.get(t).length;
            offsets[t] = counts[t] == 0 ? 0 : at;
            // DLR's file leaves 8 bytes between one tile and the next.
            at += counts[t] + 8;
            blocks.add(new long[] {offsets[t], counts[t]});
        }
        long end = at;

        List<Entry> entries = new ArrayList<>();
        entries.add(shorts(256, width));
        entries.add(shorts(257, height));
        entries.add(wideBits == 0 ? shorts(258, bits)
                : new Entry(258, 16, 1, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(wideBits).array()));
        entries.add(shorts(259, lzw ? 5 : 1));
        entries.add(shorts(277, 1));
        entries.add(shorts(317, 1));
        entries.add(shorts(322, tile));
        entries.add(shorts(323, tile));
        entries.add(new Entry(324, big ? 16 : 4, tiles, null));
        entries.add(new Entry(325, 4, tiles, null));
        entries.add(shorts(339, bits == 16 ? 2 : 1));
        entries.add(doubles(33550, cell, cell, 0));
        entries.add(doubles(33922, 0, 0, 0, west, NORTH, 0));
        entries.add(shorts(34735, 1, 1, 0, 3, 1024, 0, 1, modelType, 1025, 0, 1, 1, 2048, 0, 1, 4326));
        if (metadata != null) entries.add(ascii(42112, metadata));
        else if (scale != null) entries.add(ascii(42112, "<GDALMetadata>\n <Item name=\"SCALE\" sample=\"0\" role=\"scale\">" + scale
                + "</Item>\n <Item name=\"OFFSET\" sample=\"0\" role=\"offset\">0</Item>\n</GDALMetadata>\n"));
        entries.add(ascii(42113, noData));

        int entrySize = big ? 20 : 12, inline = big ? 8 : 4;
        // A BigTIFF has its directory at the start, a classic one here has it after the data.
        long directory = big ? 16 : end + (end & 1);
        long extra = directory + (big ? 8 : 2) + (long) entries.size() * entrySize + (big ? 8 : 4);
        long extraSize = 0;
        for (Entry entry : entries) if (entry.value != null && entry.value.length > inline) extraSize += entry.value.length;
        ByteBuffer out = ByteBuffer.allocate((int) Math.max(end, extra + extraSize)).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'I').put((byte) 'I');
        if (big) out.putShort((short) 43).putShort((short) 8).putShort((short) 0).putLong(directory);
        else out.putShort((short) 42).putInt((int) directory);
        out.position((int) directory);
        if (big) out.putLong(entries.size());
        else out.putShort((short) entries.size());
        for (Entry entry : entries) {
            long[] label = mislabelled.getOrDefault(entry.tag, new long[] {entry.type, entry.count});
            out.putShort((short) entry.tag).putShort((short) label[0]);
            if (big) out.putLong(label[1]);
            else out.putInt((int) label[1]);
            int field = out.position();
            if (entry.value == null) {
                long table = entry.tag != 324 ? countTable : offsetPointer != 0 ? offsetPointer : offsetTable;
                long[] values = entry.tag == 324 ? offsets : counts;
                if (tiles * typeSize(entry.type) <= inline) {
                    for (long value : values) put(out, entry.type, value);
                } else if (big) out.putLong(table);
                else out.putInt((int) table);
            } else if (entry.value.length <= inline) {
                out.put(entry.value);
            } else {
                if (big) out.putLong(extra);
                else out.putInt((int) extra);
                out.put((int) extra, entry.value);
                extra += entry.value.length;
            }
            out.position(field + inline);
        }
        for (int t = 0; t < tiles; t++) {
            if (big) out.putLong((int) offsetTable + t * 8, offsets[t]);
            else out.putInt((int) offsetTable + t * 4, (int) offsets[t]);
            out.putInt((int) countTable + t * 4, (int) counts[t]);
            out.put((int) offsets[t], data.get(t));
        }
        return out.array();
    }

    private static int typeSize(int type) { return type == 3 ? 2 : type == 4 ? 4 : 8; }

    private static void put(ByteBuffer out, int type, long value) {
        if (type == 3) out.putShort((short) value);
        else if (type == 4) out.putInt((int) value);
        else out.putLong(value);
    }

    private static Entry shorts(int tag, int... values) {
        ByteBuffer out = ByteBuffer.allocate(values.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) out.putShort((short) value);
        return new Entry(tag, 3, values.length, out.array());
    }

    private static Entry doubles(int tag, double... values) {
        ByteBuffer out = ByteBuffer.allocate(values.length * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (double value : values) out.putDouble(value);
        return new Entry(tag, 12, values.length, out.array());
    }

    private static Entry ascii(int tag, String text) {
        byte[] value = (text + "\0").getBytes(StandardCharsets.US_ASCII);
        return new Entry(tag, 2, value.length, value);
    }

    /** TIFF LZW: most significant bit first, code widths changing one code early. */
    static byte[] compress(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Map<Long, Integer> table = new HashMap<>();
        long[] pending = {0, 0};
        int next = 258, width = 9, code = -1;
        write(out, pending, 256, width);
        for (byte b : in) {
            int value = b & 0xFF;
            if (code < 0) {
                code = value;
                continue;
            }
            Integer known = table.get((long) code << 8 | value);
            if (known != null) {
                code = known;
                continue;
            }
            write(out, pending, code, width);
            table.put((long) code << 8 | value, next++);
            if (next >= 1 << width && width < 12) width++;
            if (next >= 4094) {
                write(out, pending, 256, width);
                table.clear();
                next = 258;
                width = 9;
            }
            code = value;
        }
        write(out, pending, code, width);
        // The decoder adds one more entry for that last code, so the end code may be wider.
        if (next + 1 >= 1 << width && width < 12) width++;
        write(out, pending, 257, width);
        if (pending[1] > 0) out.write((int) (pending[0] << (8 - pending[1])) & 0xFF);
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, long[] pending, int code, int width) {
        pending[0] = pending[0] << width | code;
        pending[1] += width;
        while (pending[1] >= 8) {
            pending[1] -= 8;
            out.write((int) (pending[0] >>> pending[1]) & 0xFF);
        }
        pending[0] &= (1L << pending[1]) - 1;
    }
}

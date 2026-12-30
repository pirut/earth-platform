package io.earthplatform.geography.globe;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Zstandard decompression (RFC 8878) of one frame whose size is known beforehand, as a block of a GeoTIFF is. Written for
 * this mod, which ships no libraries, and for bytes from the network: nothing is allocated by a size the input states beyond
 * the output's own, everything is read and written through bounds-checked arrays, and damaged input is an
 * {@link IOException}, noticed by the frame's checksum where it has one. Dictionaries are not supported.
 */
final class Zstd {
    private static final int MAGIC = 0xFD2FB528, MAX_BLOCK = 128 << 10, MAX_HUFFMAN_BITS = 11;
    private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private static final int[] LITERAL_BASE = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 18, 20, 22, 24, 28, 32, 40, 48, 64,
            128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536};
    private static final int[] LITERAL_BITS = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    private static final int[] MATCH_BASE = {3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34,
            35, 37, 39, 41, 43, 47, 51, 59, 67, 83, 99, 131, 259, 515, 1027, 2051, 4099, 8195, 16387, 32771, 65539};
    private static final int[] MATCH_BITS = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    private static final Table LITERAL_LENGTHS = new Table(6, 4, 3, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 2, 1, 1, 1, 1, 1, -1, -1, -1, -1);
    private static final Table MATCH_LENGTHS = new Table(6, 1, 4, 3, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1, -1, -1);
    private static final Table OFFSETS = new Table(5, 1, 1, 1, 1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1);

    private final byte[] in, out;
    private int at, done;
    /** The Huffman table for literals, a symbol and its length in bits by the next bits; the last block's stays for the next. */
    private short[] huffman;
    private int huffmanBits;
    private Table literalLengths, offsets, matchLengths;
    private int offset1 = 1, offset2 = 4, offset3 = 8;
    private byte[] literals = new byte[0];
    private int literalCount;

    private Zstd(byte[] in, int size) {
        this.in = in;
        this.out = new byte[size];
    }

    /** The {@code size} bytes a frame holds; anything else is damage. */
    static byte[] decompress(byte[] in, int size) throws IOException {
        Zstd frame = new Zstd(in, size);
        try {
            frame.read();
        } catch (IndexOutOfBoundsException cut) {
            throw new IOException("Damaged Zstandard data", cut);
        }
        return frame.out;
    }

    private static IOException damaged(String why) { return new IOException("Damaged Zstandard data: " + why); }

    /** {@code count} bytes, up to 8, least significant first. */
    private long little(int count) {
        long value = 0;
        for (int i = 0; i < count; i++) value |= (in[at++] & 0xFFL) << (8 * i);
        return value;
    }

    private void read() throws IOException {
        if ((int) little(4) != MAGIC) throw damaged("not a frame");
        int descriptor = in[at++] & 0xFF;
        boolean single = (descriptor & 0x20) != 0;
        if ((descriptor & 0x18) != 0) throw damaged("reserved bits");
        if (!single) at++;
        if (little(new int[] {0, 1, 2, 4}[descriptor & 3]) != 0) throw new IOException("Zstandard dictionaries are not supported");
        int sizeBytes = new int[] {single ? 1 : 0, 2, 4, 8}[descriptor >>> 6];
        if (sizeBytes != 0) {
            long stated = little(sizeBytes) + (sizeBytes == 2 ? 256 : 0);
            if (stated != out.length) throw damaged("holds " + stated + " bytes, not " + out.length);
        }
        boolean last;
        do {
            int header = (int) little(3), type = header >>> 1 & 3, size = header >>> 3;
            last = (header & 1) != 0;
            if (size > MAX_BLOCK) throw damaged("oversized block");
            switch (type) {
                case 0 -> {
                    System.arraycopy(in, at, out, done, size);
                    at += size;
                    done += size;
                }
                case 1 -> {
                    Arrays.fill(out, done, done + size, in[at++]);
                    done += size;
                }
                case 2 -> {
                    int end = Math.addExact(at, size);
                    if (end > in.length) throw damaged("cut short");
                    block(end);
                    at = end;
                }
                default -> throw damaged("reserved block type");
            }
        } while (!last);
        if (done != out.length) throw damaged("only " + done + " of " + out.length + " bytes");
        if ((descriptor & 4) != 0 && (int) little(4) != (int) hash(out)) throw damaged("checksum");
        if (at != in.length) throw damaged("bytes after the frame");
    }

    // The checksum is the low half of XXH64, of seed 0.
    private static final long P1 = 0x9E3779B185EBCA87L, P2 = 0xC2B2AE3D27D4EB4FL, P3 = 0x165667B19E3779F9L, P4 = 0x85EBCA77C2B2AE63L, P5 = 0x27D4EB2F165667C5L;

    private static long hash(byte[] data) {
        int at = 0;
        long hash = P5;
        if (data.length >= 32) {
            long a = P1 + P2, b = P2, c = 0, d = -P1;
            for (; at <= data.length - 32; at += 32) {
                a = round(a, (long) LONGS.get(data, at));
                b = round(b, (long) LONGS.get(data, at + 8));
                c = round(c, (long) LONGS.get(data, at + 16));
                d = round(d, (long) LONGS.get(data, at + 24));
            }
            hash = Long.rotateLeft(a, 1) + Long.rotateLeft(b, 7) + Long.rotateLeft(c, 12) + Long.rotateLeft(d, 18);
            for (long lane : new long[] {a, b, c, d}) hash = (hash ^ round(0, lane)) * P1 + P4;
        }
        hash += data.length;
        for (; at <= data.length - 8; at += 8) hash = Long.rotateLeft(hash ^ round(0, (long) LONGS.get(data, at)), 27) * P1 + P4;
        if (at <= data.length - 4) {
            long word = data[at] & 0xFFL | (data[at + 1] & 0xFFL) << 8 | (data[at + 2] & 0xFFL) << 16 | (data[at + 3] & 0xFFL) << 24;
            hash = Long.rotateLeft(hash ^ word * P1, 23) * P2 + P3;
            at += 4;
        }
        for (; at < data.length; at++) hash = Long.rotateLeft(hash ^ (data[at] & 0xFF) * P5, 11) * P1;
        hash = (hash ^ hash >>> 33) * P2;
        hash = (hash ^ hash >>> 29) * P3;
        return hash ^ hash >>> 32;
    }

    private static long round(long lane, long word) { return Long.rotateLeft(lane + word * P2, 31) * P1; }

    private void block(int end) throws IOException {
        readLiterals(end);
        int start = done, count = in[at++] & 0xFF;
        if (count >= 255) count = (int) little(2) + 0x7F00;
        else if (count >= 128) count = (count - 128 << 8) + (in[at++] & 0xFF);
        int literal = 0;
        if (count > 0) {
            int modes = in[at++] & 0xFF;
            if ((modes & 3) != 0) throw damaged("reserved modes");
            literalLengths = table(modes >>> 6, LITERAL_LENGTHS, literalLengths, 9, LITERAL_BASE.length, end);
            offsets = table(modes >>> 4 & 3, OFFSETS, offsets, 8, 31, end);
            matchLengths = table(modes >>> 2 & 3, MATCH_LENGTHS, matchLengths, 9, MATCH_BASE.length, end);
            literal = sequences(count, end);
        } else if (at != end) throw damaged("bytes after the literals");
        copyLiterals(literal, literalCount - literal);
        if (done - start > MAX_BLOCK) throw damaged("oversized block");
    }

    private void copyLiterals(int from, int length) throws IOException {
        if (length < 0 || length > literalCount - from) throw damaged("more literals used than there are");
        System.arraycopy(literals, from, out, done, length);
        done += length;
    }

    /** Runs a block's sequences, each some literals and then a copy from earlier output; returns the literals used. */
    private int sequences(int count, int end) throws IOException {
        Bits bits = new Bits(in, at, end);
        Table lengths = literalLengths, distances = offsets, matches = matchLengths;
        int lengthState = (int) bits.read(lengths.log), distanceState = (int) bits.read(distances.log), matchState = (int) bits.read(matches.log), literal = 0;
        for (int s = 0; s < count; s++) {
            int distanceCode = distances.symbol[distanceState], matchCode = matches.symbol[matchState], lengthCode = lengths.symbol[lengthState];
            long distance = (1L << distanceCode) + bits.read(distanceCode);
            int match = MATCH_BASE[matchCode] + (int) bits.read(MATCH_BITS[matchCode]);
            int length = LITERAL_BASE[lengthCode] + (int) bits.read(LITERAL_BITS[lengthCode]);
            if (s < count - 1) {
                lengthState = lengths.next(lengthState, bits);
                matchState = matches.next(matchState, bits);
                distanceState = distances.next(distanceState, bits);
            }
            if (bits.left < 0) throw damaged("sequences cut short");
            copyLiterals(literal, length);
            literal += length;
            copyMatch(offset(distance, length == 0), match);
        }
        if (bits.left != 0) throw damaged("bits after the sequences");
        return literal;
    }

    /** The distance a sequence copies from: its own, or by values 1 to 3 one of the last three. */
    private int offset(long value, boolean noLiterals) throws IOException {
        int distance;
        if (value > 3) {
            if (value - 3 > done) throw damaged("copy from before the start");
            distance = (int) (value - 3);
        } else {
            int which = (int) value - 1 + (noLiterals ? 1 : 0);
            if (which == 0) return offset1;
            distance = which == 1 ? offset2 : which == 2 ? offset3 : offset1 - 1;
            if (which == 1) {
                offset2 = offset1;
                return offset1 = distance;
            }
        }
        offset3 = offset2;
        offset2 = offset1;
        return offset1 = distance;
    }

    private void copyMatch(int distance, int length) throws IOException {
        if (distance <= 0 || distance > done) throw damaged("copy from before the start");
        if (length > out.length - done) throw damaged("too long");
        if (distance >= length) System.arraycopy(out, done - distance, out, done, length);
        else if (distance == 1) Arrays.fill(out, done, done + length, out[done - 1]);
        else for (int i = done, to = done + length; i < to; i++) out[i] = out[i - distance];
        done += length;
    }

    // Literals -----------------------------------------------------------------------------------

    private void readLiterals(int end) throws IOException {
        int first = in[at] & 0xFF, type = first & 3, format = first >>> 2 & 3;
        if (type < 2) {
            int bytes = format == 1 ? 2 : format == 3 ? 3 : 1;
            literalCount = (int) little(bytes) >>> (bytes == 1 ? 3 : 4);
            room();
            if (type == 0) {
                if (literalCount > end - at) throw damaged("literals cut short");
                System.arraycopy(in, at, literals, 0, literalCount);
                at += literalCount;
            } else Arrays.fill(literals, 0, literalCount, in[at++]);
            return;
        }
        int bytes = Math.max(3, format + 2), width = bytes == 3 ? 10 : bytes == 4 ? 14 : 18;
        long header = little(bytes);
        literalCount = (int) (header >>> 4) & (1 << width) - 1;
        int stop = at + ((int) (header >>> 4 + width) & (1 << width) - 1);
        room();
        if (stop > end) throw damaged("literals cut short");
        if (type == 2) readHuffman(stop);
        else if (huffman == null) throw damaged("no earlier Huffman table");
        if (format == 0) stream(at, stop, 0, literalCount);
        else {
            int a = (int) little(2), b = (int) little(2), c = (int) little(2), quarter = (literalCount + 3) / 4;
            int second = at + a, third = second + b, fourth = third + c;
            if (fourth > stop || 3 * quarter > literalCount) throw damaged("literal streams");
            stream(at, second, 0, quarter);
            stream(second, third, quarter, 2 * quarter);
            stream(third, fourth, 2 * quarter, 3 * quarter);
            stream(fourth, stop, 3 * quarter, literalCount);
        }
        at = stop;
    }

    private void room() throws IOException {
        if (literalCount > MAX_BLOCK) throw damaged("oversized literals");
        if (literals.length < literalCount) literals = new byte[literalCount];
    }

    private void stream(int from, int to, int first, int end) throws IOException {
        Bits bits = new Bits(in, from, to);
        short[] table = huffman;
        int width = huffmanBits;
        for (int i = first; i < end; i++) {
            int entry = table[(int) bits.peek(width)];
            literals[i] = (byte) (entry >>> 8);
            bits.left -= entry & 0xFF;
        }
        if (bits.left != 0) throw damaged("a literal stream ends elsewhere");
    }

    private void readHuffman(int stop) throws IOException {
        int header = in[at++] & 0xFF, count = 0;
        int[] weights = new int[256];
        if (header >= 128) {
            count = header - 127;
            for (int i = 0; i < count; i++) weights[i] = i % 2 == 0 ? (in[at + i / 2] & 0xFF) >>> 4 : in[at + i / 2] & 15;
            at += (count + 1) / 2;
        } else {
            int end = at + header;
            if (end > stop) throw damaged("Huffman table cut short");
            Table table = readTable(6, MAX_HUFFMAN_BITS + 1, end);
            Bits bits = new Bits(in, at, end);
            // Two states take turns until the bits run out; the other then holds the last weight.
            int state = (int) bits.read(table.log), other = (int) bits.read(table.log);
            while (true) {
                if (count >= 254) throw damaged("too many Huffman weights");
                weights[count++] = table.symbol[state];
                state = table.next(state, bits);
                if (bits.left < 0) {
                    weights[count++] = table.symbol[other];
                    break;
                }
                int turn = state;
                state = other;
                other = turn;
            }
            at = end;
        }
        // The last symbol's weight is what fills the table to a power of two.
        int sum = 0;
        for (int i = 0; i < count; i++) {
            if (weights[i] > MAX_HUFFMAN_BITS) throw damaged("Huffman weight");
            sum += 1 << weights[i] >> 1;
        }
        if (sum == 0) throw damaged("empty Huffman table");
        int log = 32 - Integer.numberOfLeadingZeros(sum), rest = (1 << log) - sum;
        if (log > MAX_HUFFMAN_BITS || Integer.bitCount(rest) != 1) throw damaged("Huffman table");
        weights[count++] = Integer.numberOfTrailingZeros(rest) + 1;
        short[] table = new short[1 << log];
        int from = 0;
        for (int weight = 1; weight <= log; weight++) for (int symbol = 0; symbol < count; symbol++) {
            if (weights[symbol] != weight) continue;
            Arrays.fill(table, from, from += 1 << weight - 1, (short) (symbol << 8 | log + 1 - weight));
        }
        huffman = table;
        huffmanBits = log;
    }

    // Finite state entropy -----------------------------------------------------------------------

    private Table table(int mode, Table standard, Table before, int maxLog, int symbols, int end) throws IOException {
        return switch (mode) {
            case 0 -> standard;
            case 1 -> {
                int symbol = in[at++] & 0xFF;
                if (symbol >= symbols) throw damaged("code " + symbol);
                yield new Table(0, new int[symbol + 1], symbol);
            }
            case 2 -> readTable(maxLog, symbols, end);
            default -> {
                if (before == null) throw damaged("no earlier table");
                yield before;
            }
        };
    }

    /** A table from its symbols' shares, each written in as few bits as what is left to share out needs. */
    private Table readTable(int maxLog, int symbols, int end) throws IOException {
        long bit = (long) at * 8;
        int log = (int) forward(bit, 4, end) + 5, left = 1 << log, symbol = 0;
        bit += 4;
        if (log > maxLog) throw damaged("table of " + log + " bits");
        int[] shares = new int[symbols];
        while (left > 0) {
            if (symbol >= symbols) throw damaged("too many symbols");
            int width = 32 - Integer.numberOfLeadingZeros(left + 1), value = (int) forward(bit, width, end);
            int low = (1 << width - 1) - 1, spare = (1 << width) - 2 - left;
            if ((value & low) < spare) {
                value &= low;
                bit += width - 1;
            } else {
                if (value > low) value -= spare;
                bit += width;
            }
            int share = value - 1;
            left -= Math.abs(share);
            shares[symbol++] = share;
            if (share == 0) {
                int skip;
                do {
                    skip = (int) forward(bit, 2, end);
                    bit += 2;
                    symbol += skip;
                } while (skip == 3);
            }
        }
        if (left != 0) throw damaged("table shares");
        at = (int) (bit + 7 >>> 3);
        if (at > end) throw damaged("table cut short");
        return new Table(log, shares);
    }

    /** Bits read forward from the least significant of each byte, those past the end 0; a table that uses them is refused. */
    private long forward(long bit, int count, int end) {
        long value = 0;
        int from = (int) (bit >>> 3);
        for (int i = 0; i < 3 && from + i < end; i++) value |= (in[from + i] & 0xFFL) << (8 * i);
        return value >>> (bit & 7) & (1L << count) - 1;
    }

    /** A decoding table: each state's symbol, and the bits to read and add to a base for the state after it. */
    private static final class Table {
        final int log;
        final byte[] symbol, bits;
        final short[] base;

        /** The table of one symbol, which takes no bits. */
        Table(int log, int[] unused, int only) {
            this.log = log;
            symbol = new byte[] {(byte) only};
            bits = new byte[1];
            base = new short[1];
        }

        /** @param shares each symbol's share of the states, -1 for less than one */
        Table(int log, int... shares) {
            this.log = log;
            int size = 1 << log, high = size, step = (size >> 1) + (size >> 3) + 3, position = 0;
            symbol = new byte[size];
            bits = new byte[size];
            base = new short[size];
            int[] next = new int[shares.length];
            for (int s = 0; s < shares.length; s++) {
                next[s] = Math.abs(shares[s]);
                if (shares[s] == -1) symbol[--high] = (byte) s;
            }
            for (int s = 0; s < shares.length; s++) for (int i = 0; i < shares[s]; i++) {
                symbol[position] = (byte) s;
                do position = position + step & size - 1; while (position >= high);
            }
            for (int state = 0; state < size; state++) {
                int n = next[symbol[state]]++, width = log - 31 + Integer.numberOfLeadingZeros(n);
                bits[state] = (byte) width;
                base[state] = (short) ((n << width) - size);
            }
        }

        int next(int state, Bits in) { return base[state] + (int) in.read(bits[state]); }
    }

    /** Bits read backward from the highest set bit of the last byte, which only marks the end; those before the start are 0. */
    private static final class Bits {
        final byte[] in;
        final int start;
        /** Bits not read yet, below 0 once more were read than there were. */
        long left;

        Bits(byte[] in, int start, int end) throws IOException {
            if (end <= start || in[end - 1] == 0) throw damaged("empty bit stream");
            this.in = in;
            this.start = start;
            left = (end - start) * 8L - 1 - (Integer.numberOfLeadingZeros(in[end - 1] & 0xFF) - 24);
        }

        long read(int count) {
            long value = peek(count);
            left -= count;
            return value;
        }

        /** The next {@code count} bits, up to 32. */
        long peek(int count) {
            long from = left - count;
            if (from >= 0) return at(from) & (1L << count) - 1;
            return left <= 0 ? 0 : (at(0) & (1L << left) - 1) << -from;
        }

        private long at(long bit) {
            int from = start + (int) (bit >>> 3), shift = (int) (bit & 7);
            if (from + 8 <= in.length) return (long) LONGS.get(in, from) >>> shift;
            long value = 0;
            for (int i = 0; from + i < in.length; i++) value |= (in[from + i] & 0xFFL) << (8 * i);
            return value >>> shift;
        }
    }
}

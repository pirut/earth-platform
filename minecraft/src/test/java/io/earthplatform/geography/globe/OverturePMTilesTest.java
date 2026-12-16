package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

class OverturePMTilesTest {
    private static final int FIRST = 89478485, WILLIS = 124437369, LAST = 357913940;
    private static final long LEAVES = 181345510410L, TILES = 16384;
    private static final byte[] TILE = {26, 2, 120, 2};
    private static final OverturePMTiles.Ranges NO_READ = (offset, length) -> fail("Unexpected range at " + offset);

    @Test
    void hilbertOrderRunsGapsAndContiguousOffsets() throws Exception {
        byte[] root = numbers(4, FIRST, 2, WILLIS - FIRST - 2, LAST - WILLIS,
                2, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0);
        byte[] prefix = prefix(root, 0, 4, false);
        header(prefix).putLong(72, 5).putLong(80, 4).putLong(88, 4);
        AtomicInteger reads = new AtomicInteger();
        var archive = OverturePMTiles.open(prefix, LEAVES, (offset, length) -> {
            reads.incrementAndGet();
            assertEquals(1, length);
            return new byte[]{(byte) (offset - TILES + 1)};
        });
        assertEquals(1, archive.tile(0, 0)[0]);
        assertEquals(1, archive.tile(1, 0)[0]);
        assertEquals(2, archive.tile(1, 1)[0]);
        assertEquals(0, archive.tile(0, 1).length);
        assertEquals(3, archive.tile(4203, 6089)[0]);
        assertEquals(4, archive.tile(16383, 0)[0]);
        assertThrows(IOException.class, () -> archive.tile(16384, 0));
        assertThrows(IOException.class, () -> archive.tile(0, -1));
        assertEquals(5, reads.get());
    }

    @Test
    void highOffsetsGzipLeafReuseAndMissingBeforeFirstEntry() throws Exception {
        long offset = 8952720255L;
        byte[] tile = gzip(TILE);
        byte[] leaf = gzip(numbers(1, WILLIS, 1, tile.length, offset + 1));
        byte[] root = gzip(numbers(1, WILLIS, 0, leaf.length, 6500034));
        byte[] prefix = prefix(root, 6500033 + leaf.length, offset + tile.length, true);
        AtomicInteger leaves = new AtomicInteger();
        var archive = OverturePMTiles.open(prefix, LEAVES + 6500033 + leaf.length, (start, length) -> {
            if (start == LEAVES + 6500033) {
                leaves.incrementAndGet();
                return leaf;
            }
            assertEquals(TILES + offset, start);
            return tile;
        });
        assertEquals(0, archive.tile(0, 0).length);
        assertEquals(0, leaves.get());
        assertArrayEquals(TILE, archive.tile(4203, 6089));
        assertArrayEquals(TILE, archive.tile(4203, 6089));
        assertEquals(0, archive.tile(16383, 0).length);
        assertEquals(1, leaves.get());
    }

    @Test
    void shortArchiveAndRootSplitAcrossPrefix() throws Exception {
        byte[] root = numbers(1, FIRST, 1, 1, 1);
        byte[] tiny = Arrays.copyOf(prefix(root, 0, 1, false), 128 + root.length);
        header(tiny).putLong(40, 0).putLong(56, tiny.length - 1);
        assertEquals(0, OverturePMTiles.open(tiny, tiny.length, NO_READ).tile(0, 1).length);
        byte[] split = prefix(root, 0, 1, false);
        header(split).putLong(8, 16382).putLong(56, 16384 + root.length);
        System.arraycopy(root, 0, split, 16382, 2);
        OverturePMTiles.open(split, LEAVES, (offset, length) -> {
            assertEquals(16384, offset);
            assertEquals(root.length - 2, length);
            return Arrays.copyOfRange(root, 2, root.length);
        });
        assertThrows(IOException.class, () -> OverturePMTiles.open(split, LEAVES, (o, n) -> new byte[n - 1]));
    }

    @Test
    void rejectsBadHeadersBeforeReadingAnyRanges() {
        byte[] good = prefix(numbers(1, FIRST, 1, 1, 1), 0, 1, false);
        for (int pos : new int[]{0, 7, 96, 97, 98, 99, 100, 101, 118}) {
            byte[] bad = good.clone();
            bad[pos] = -1;
            assertThrows(IOException.class, () -> OverturePMTiles.open(bad, LEAVES, NO_READ), "byte " + pos);
        }
        for (long[] field : new long[][]{{8, 126}, {16, 0}, {16, 1 << 20}, {32, 5}, {48, 1}, {56, 127},
                {56, Long.MIN_VALUE}, {64, Long.MAX_VALUE}, {72, -1}, {80, 2}, {88, 2}, {102, 1}, {119, Integer.MAX_VALUE}}) {
            byte[] bad = good.clone();
            header(bad).putLong((int) field[0], field[1]);
            assertThrows(IOException.class, () -> OverturePMTiles.open(bad, LEAVES, NO_READ), "field " + field[0]);
        }
        good[101] = 13;
        assertThrows(IOException.class, () -> OverturePMTiles.open(good, LEAVES, NO_READ));
        assertThrows(IOException.class, () -> OverturePMTiles.open(new byte[126], 126, NO_READ));
        assertThrows(IOException.class, () -> OverturePMTiles.open(Arrays.copyOf(good, 16383), LEAVES, NO_READ));
    }

    @Test
    void malformedDirectoriesCannotBecomeMissingTiles() throws Exception {
        for (byte[] bad : new byte[][]{
                numbers(0), numbers(65536), new byte[]{(byte) 128, 0}, new byte[0],
                numbers(1, FIRST, 1, 1), numbers(1, FIRST, 1, 1, 0), numbers(1, FIRST, 1, 1, 1, 0),
                numbers(1, LAST + 1, 1, 1, 1), numbers(1, LAST, 2, 1, 1), numbers(1, FIRST, 1, 0, 1),
                numbers(1, FIRST, 1, 1, Long.MAX_VALUE), numbers(1, FIRST, 1, Long.MAX_VALUE, 2),
                numbers(2, FIRST, 0, 1, 1, 1, 1, 1, 0), numbers(2, FIRST, 1, 2, 1, 1, 1, 1, 0),
                numbers(2, FIRST, 2, 1, 1, 1, 1, 2, 0), numbers(1, FIRST, 0, 1, 1),
                numbers(1, FIRST, 1, 1, -1)}) {
            assertThrows(IOException.class, () -> OverturePMTiles.open(prefix(bad, 0, 2, false), LEAVES, NO_READ),
                    Arrays.toString(bad));
        }
        byte[] compressed = gzip(numbers(1, FIRST, 1, 1, 1));
        compressed[compressed.length - 8] ^= 1;
        assertThrows(IOException.class, () -> OverturePMTiles.open(prefix(compressed, 0, 2, true), LEAVES, NO_READ));
        byte[] bomb = gzip(new byte[(1 << 20) + 1]);
        assertThrows(IOException.class, () -> OverturePMTiles.open(prefix(bomb, 0, 2, true), LEAVES, NO_READ));
    }

    @Test
    void rejectsCyclesDepthAndLeavesOutsideTheirParent() throws Exception {
        byte[] pointer = numbers(1, FIRST, 0, 8, 1);
        assertEquals(8, pointer.length);
        byte[] root = numbers(2, FIRST, 2, 0, 1, 8, 1, 1, 1);
        for (byte[] leaf : new byte[][]{pointer, numbers(1, FIRST + 1, 1, 1, 1), numbers(1, FIRST, 3, 1, 1)}) {
            var archive = OverturePMTiles.open(prefix(root, 8, 1, false), LEAVES + 8, (o, n) -> leaf);
            assertThrows(IOException.class, () -> archive.tile(0, 0));
        }
        AtomicInteger reads = new AtomicInteger();
        var deep = OverturePMTiles.open(prefix(pointer, 80, 1, false), LEAVES + 80,
                (o, n) -> numbers(1, FIRST, 0, 8, reads.incrementAndGet() * 8 + 1));
        assertThrows(IOException.class, () -> deep.tile(0, 0));
        assertEquals(3, reads.get());
    }

    @Test
    void nestedLeafIsReusedAcrossTilesWithoutLosingTheParentBoundary() throws Exception {
        byte[] root = numbers(2, FIRST, 2, 0, 1, 8, TILE.length, 1, 1);
        byte[] child = numbers(1, FIRST, 0, 8, 9);
        byte[] leaf = numbers(1, FIRST, 2, TILE.length, 1);
        AtomicInteger reads = new AtomicInteger();
        var archive = OverturePMTiles.open(prefix(root, 16, TILE.length, false), LEAVES + 16, (offset, length) -> {
            if (offset == TILES) return TILE;
            reads.incrementAndGet();
            return offset == LEAVES ? child : leaf;
        });
        assertArrayEquals(TILE, archive.tile(0, 0));
        assertArrayEquals(TILE, archive.tile(1, 0));
        assertArrayEquals(TILE, archive.tile(1, 1));
        assertEquals(2, reads.get());
    }

    @Test
    void badOrOversizedPayloadIsDistinctFromTransportFailure() throws Exception {
        byte[] valid = gzip(TILE);
        byte[] badCrc = valid.clone();
        badCrc[badCrc.length - 8] ^= 1;
        byte[] forgedSize = valid.clone();
        header(forgedSize).putInt(valid.length - 4, TILE.length - 1);
        byte[] badFlags = valid.clone();
        badFlags[3] |= (byte) 128;
        for (byte[] payload : new byte[][]{badCrc, badFlags, forgedSize, new byte[2], Arrays.copyOf(valid, valid.length + 1),
                Arrays.copyOf(valid, valid.length - 1), gzip(new byte[0]), gzip(new byte[(24 << 20) + 1])}) {
            assertNull(gzipArchive(payload.length, (o, n) -> payload).tile(0, 0));
        }
        byte[] atLimit = gzip(new byte[24 << 20]);
        assertEquals(24 << 20, gzipArchive(atLimit.length, (o, n) -> atLimit).tile(0, 0).length);
        assertNull(gzipArchive((8 << 20) + 1, NO_READ).tile(0, 0));
        assertThrows(IOException.class, () -> gzipArchive(1, (o, n) -> new byte[2]).tile(0, 0));
        IOException retired = new IOException("retired");
        assertSame(retired, assertThrows(IOException.class, () -> gzipArchive(1, (o, n) -> { throw retired; }).tile(0, 0)));
    }

    @Test
    void failedLeafIsRetriedAndRangeExceptionsSurvive() throws Exception {
        IOException retired = new IOException("retired");
        InterruptedException stopped = new InterruptedException();
        AtomicInteger reads = new AtomicInteger();
        var archive = oneLeaf((o, n) -> {
            if (o == TILES) return TILE;
            return switch (reads.incrementAndGet()) {
                case 1 -> throw retired;
                case 2 -> throw stopped;
                default -> numbers(1, FIRST, 1, TILE.length, 1);
            };
        });
        assertSame(retired, assertThrows(IOException.class, () -> archive.tile(0, 0)));
        assertSame(stopped, assertThrows(InterruptedException.class, () -> archive.tile(0, 0)));
        assertArrayEquals(TILE, archive.tile(0, 0));
        assertEquals(3, reads.get());
    }

    @Test
    void interruptingAWaiterDoesNotCancelSharedLeaf() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), waiting = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        var archive = oneLeaf((offset, length) -> {
            if (offset == TILES) return TILE;
            reads.incrementAndGet();
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return numbers(1, FIRST, 1, TILE.length, 1);
        });
        FutureTask<byte[]> leader = new FutureTask<>(() -> archive.tile(0, 0));
        Thread.startVirtualThread(leader);
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            FutureTask<Void> follower = new FutureTask<>(() -> {
                DataWaits.watch(active -> { if (active) waiting.countDown(); });
                try {
                    assertThrows(InterruptedException.class, () -> archive.tile(0, 0));
                } finally {
                    DataWaits.watch(null);
                }
                return null;
            });
            Thread thread = Thread.startVirtualThread(follower);
            assertTrue(waiting.await(5, TimeUnit.SECONDS));
            thread.interrupt();
            follower.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        assertArrayEquals(TILE, leader.get(5, TimeUnit.SECONDS));
        assertArrayEquals(TILE, archive.tile(0, 0));
        assertEquals(1, reads.get());
    }

    private static OverturePMTiles oneLeaf(OverturePMTiles.Ranges ranges) throws Exception {
        byte[] root = numbers(1, FIRST, 0, 8, 1);
        return OverturePMTiles.open(prefix(root, 8, TILE.length, false), LEAVES + 8, ranges);
    }

    private static OverturePMTiles gzipArchive(int length, OverturePMTiles.Ranges ranges) throws Exception {
        byte[] root = gzip(numbers(1, FIRST, 1, length, 1));
        return OverturePMTiles.open(prefix(root, 0, length, true), LEAVES, ranges);
    }

    private static ByteBuffer header(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static byte[] prefix(byte[] root, long leaves, long tiles, boolean gzip) {
        byte codec = (byte) (gzip ? 2 : 1);
        byte[] bytes = new byte[16384];
        ByteBuffer b = header(bytes);
        b.put(new byte[]{'P', 'M', 'T', 'i', 'l', 'e', 's', 3}).putLong(127).putLong(root.length);
        b.position(40).putLong(LEAVES).putLong(leaves).putLong(TILES).putLong(tiles);
        b.position(97).put(codec).put(codec).put((byte) 1).put((byte) 14).put((byte) 14);
        b.position(127).put(root);
        return bytes;
    }

    private static byte[] numbers(long... values) {
        var out = new ByteArrayOutputStream();
        for (long value : values) {
            while ((value & ~127L) != 0) {
                out.write((int) value | 128);
                value >>>= 7;
            }
            out.write((int) value);
        }
        return out.toByteArray();
    }

    private static byte[] gzip(byte[] bytes) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(out)) { gzip.write(bytes); }
        return out.toByteArray();
    }
}

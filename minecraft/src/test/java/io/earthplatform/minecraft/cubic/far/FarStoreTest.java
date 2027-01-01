package io.earthplatform.minecraft.cubic.far;

import io.earthplatform.minecraft.cubic.net.CubePayloads;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FarStoreTest {
    private static FarStore open(Path directory, String stamp, long limit) {
        FarStore store = new FarStore(directory, stamp, limit, message -> {});
        store.flush();
        return store;
    }

    private static byte[] column(int seed, int size) {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static List<Path> files(Path directory) throws Exception {
        try (Stream<Path> all = Files.walk(directory)) { return all.filter(file -> file.toString().endsWith(".far")).sorted().toList(); }
    }

    @Test void columnsComeBackAfterAReopenAtEveryLevelAndSign(@TempDir Path directory) throws Exception {
        long[] keys = {Far.key(1, 0, 0), Far.key(1, -1, -1), Far.key(4, 31, 32), Far.key(8, -4000, 77), Far.key(8, -4001, 77)};
        FarStore store = open(directory, "a", 0);
        for (int i = 0; i < keys.length; i++) store.put(keys[i], 0, column(i, 100 + 3000 * i));
        store.flush();
        for (int i = 0; i < keys.length; i++) assertArrayEquals(column(i, 100 + 3000 * i), store.get(keys[i]));
        assertNull(store.get(Far.key(2, 0, 0)));
        store.close();

        FarStore again = open(directory, "a", 0);
        for (int i = 0; i < keys.length; i++) assertArrayEquals(column(i, 100 + 3000 * i), again.get(keys[i]), "key " + i);
        again.close();
    }

    @Test void theLastColumnPutCountsAndARemovedOneIsGoneAtOnce(@TempDir Path directory) {
        long key = Far.key(3, 5, -9);
        FarStore store = open(directory, "a", 0);
        store.put(key, 0, column(1, 500));
        store.put(key, 0, column(2, 700));
        store.flush();
        assertArrayEquals(column(2, 700), store.get(key));
        store.remove(key);
        assertNull(store.get(key), "absent before its record is written");
        store.flush();
        assertNull(store.get(key));
        store.close();
        FarStore again = open(directory, "a", 0);
        assertNull(again.get(key));
        again.close();
    }

    @Test void aColumnMadeFromGroundThatChangedMeanwhileIsNotKept(@TempDir Path directory) {
        long key = Far.key(2, 1, 1);
        FarStore store = open(directory, "a", 0);
        long before = store.epoch(key);
        store.remove(key);
        store.put(key, before, column(1, 300));
        store.flush();
        assertNull(store.get(key), "made before the change");
        store.put(key, store.epoch(key), column(2, 300));
        store.flush();
        assertArrayEquals(column(2, 300), store.get(key));
        store.close();
    }

    @Test void anotherStampEmptiesTheStore(@TempDir Path directory) throws Exception {
        long key = Far.key(2, 1, 1);
        FarStore store = open(directory, "build 70", 0);
        store.put(key, 0, column(1, 300));
        store.close();
        FarStore next = open(directory, "build 71", 0);
        assertNull(next.get(key));
        assertTrue(files(directory).isEmpty());
        next.put(key, 0, column(2, 300));
        next.close();
        FarStore same = open(directory, "build 71", 0);
        assertArrayEquals(column(2, 300), same.get(key));
        same.close();
    }

    @Test void aRecordCutShortEndsTheFileThereAndTheRestStays(@TempDir Path directory) throws Exception {
        long first = Far.key(2, 1, 1), second = Far.key(2, 2, 1);
        FarStore store = open(directory, "a", 0);
        store.put(first, 0, column(1, 4000));
        store.put(second, 0, column(2, 4000));
        store.close();
        Path file = files(directory).get(0);
        byte[] whole = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(whole, whole.length - 100));

        FarStore again = open(directory, "a", 0);
        assertArrayEquals(column(1, 4000), again.get(first));
        assertNull(again.get(second));
        again.put(second, 0, column(3, 4000));
        again.flush();
        assertArrayEquals(column(3, 4000), again.get(second), "written after the cut");
        again.close();
    }

    @Test void damagedBytesFailTheirChecksumAndDropOnlyThatFile(@TempDir Path directory) throws Exception {
        long bad = Far.key(2, 1, 1), good = Far.key(3, 1, 1);
        FarStore store = open(directory, "a", 0);
        store.put(bad, 0, column(1, 4000));
        store.put(good, 0, column(2, 4000));
        store.close();
        Path file = directory.resolve("2").resolve("0.0.far");
        byte[] whole = Files.readAllBytes(file);
        whole[whole.length - 50] ^= 0x55;
        Files.write(file, whole);

        List<String> told = new ArrayList<>();
        FarStore again = new FarStore(directory, "a", 0, told::add);
        again.flush();
        assertNull(again.get(bad));
        assertEquals(1, told.size(), "told " + told);
        assertFalse(Files.exists(file));
        assertArrayEquals(column(2, 4000), again.get(good));
        again.close();
    }

    @Test void aFileOfMostlyDeadRecordsIsWrittenOutAfresh(@TempDir Path directory) throws Exception {
        long key = Far.key(2, 1, 1), other = Far.key(2, 3, 3);
        FarStore store = open(directory, "a", 0);
        store.put(other, 0, column(9, 2000));
        for (int i = 0; i < 40; i++) store.put(key, 0, column(i, 100_000));
        store.flush();
        long size = Files.size(files(directory).get(0));
        assertTrue(size < 1_500_000, "size " + size);
        assertArrayEquals(column(39, 100_000), store.get(key));
        assertArrayEquals(column(9, 2000), store.get(other));
        store.close();
        FarStore again = open(directory, "a", 0);
        assertArrayEquals(column(39, 100_000), again.get(key));
        assertArrayEquals(column(9, 2000), again.get(other));
        again.close();
    }

    @Test void theFilesUsedLongestAgoGoFirstWhenTheStoreIsOverItsLimit(@TempDir Path directory) throws Exception {
        long old = Far.key(2, 1, 1), recent = Far.key(3, 1, 1);
        FarStore store = open(directory, "a", 0);
        store.put(old, 0, column(1, 300_000));
        store.put(recent, 0, column(2, 300_000));
        store.close();
        Files.setLastModifiedTime(directory.resolve("2").resolve("0.0.far"), java.nio.file.attribute.FileTime.fromMillis(1_000_000));

        FarStore limited = open(directory, "a", 400_000);
        assertNull(limited.get(old));
        assertArrayEquals(column(2, 300_000), limited.get(recent));
        limited.close();
    }

    @Test void liveWritesDuringASingleSessionTrimOldRegionsToStayNearTheLimit(@TempDir Path directory) throws Exception {
        long limit = 400_000;
        FarStore store = open(directory, "a", limit);
        long[] keys = new long[8];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = Far.key(2, i * 64 + 1, 1); // distinct region files
            store.put(keys[i], 0, column(i + 1, 150_000));
            store.flush();
        }
        long total = 0;
        for (Path file : files(directory)) total += Files.size(file);
        assertTrue(total <= limit + limit / 8 + 200_000, "live trim should bound total bytes near limit, got " + total);
        assertNull(store.get(keys[0]), "oldest region should have been evicted during the session");
        assertArrayEquals(column(keys.length, 150_000), store.get(keys[keys.length - 1]), "most recent region must stay intact");
        store.close();
    }

    @Test void emptyingTakesEverythingOutAndTheStoreGoesOn(@TempDir Path directory) throws Exception {
        long key = Far.key(2, 1, 1);
        FarStore store = open(directory, "a", 0);
        store.put(key, 0, column(1, 300));
        store.flush();
        store.empty();
        store.flush();
        assertNull(store.get(key));
        store.put(key, store.epoch(key), column(2, 300));
        store.flush();
        assertArrayEquals(column(2, 300), store.get(key));
        store.close();
    }

    @Test void aColumnMadeBeforeTheStoreWasEmptiedIsNotKept(@TempDir Path directory) {
        long key = Far.key(2, 1, 1), edited = Far.key(2, 2, 2);
        FarStore store = open(directory, "a", 0);
        store.remove(edited);
        long before = store.epoch(key), beforeEdited = store.epoch(edited);
        store.empty();
        store.flush();
        store.put(key, before, column(1, 300));
        store.put(edited, beforeEdited, column(2, 300));
        store.flush();
        assertNull(store.get(key), "made from ground that was lost");
        assertNull(store.get(edited), "nor one whose key had an epoch of its own");
        store.close();
    }

    @Test void aStaleColumnDoesNotTakeThePlaceOfANewerOneStillWaiting(@TempDir Path directory) throws Exception {
        long key = Far.key(2, 1, 1);
        FarStore store = open(directory, "a", 0);
        CountDownLatch writing = new CountDownLatch(1), go = new CountDownLatch(1);
        store.put(Far.key(2, 9, 9), 0, () -> {
            writing.countDown();
            try { go.await(); } catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
            return column(9, 300);
        });
        writing.await();
        long before = store.epoch(key);
        store.remove(key);
        store.put(key, store.epoch(key), column(2, 300));
        store.put(key, before, column(1, 300));
        store.put(key, before, () -> column(1, 300)); // encoded by the writer, so not checked before it is queued
        go.countDown();
        store.flush();
        assertArrayEquals(column(2, 300), store.get(key));
        store.close();
    }

    @Test void aColumnWhoseGroundChangesWhileItIsEncodedIsNotKept(@TempDir Path directory) {
        long key = Far.key(2, 1, 1);
        FarStore store = open(directory, "a", 0);
        store.put(key, store.epoch(key), () -> { store.remove(key); return column(1, 300); });
        store.flush();
        assertNull(store.get(key));
        store.close();
        FarStore again = open(directory, "a", 0);
        assertNull(again.get(key), "nor is it on disk");
        again.close();
    }

    @Test void aColumnTakenOutInTheBatchThatWritesItIsGone(@TempDir Path directory) throws Exception {
        long a = Far.key(2, 1, 1), b = Far.key(2, 2, 2);
        FarStore store = open(directory, "a", 0);
        CountDownLatch writing = new CountDownLatch(1), go = new CountDownLatch(1);
        // Holds the writer inside a batch until both columns wait, so that batch takes them and the removal.
        store.put(Far.key(2, 9, 9), 0, () -> {
            writing.countDown();
            try { go.await(); } catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
            return column(9, 300);
        });
        writing.await();
        store.put(a, 0, column(1, 300));
        store.put(b, 0, () -> { store.remove(a); return column(2, 300); });
        go.countDown();
        store.flush();
        assertNull(store.get(a), "taken out after it was prepared");
        assertArrayEquals(column(2, 300), store.get(b));
        store.close();
        FarStore again = open(directory, "a", 0);
        assertNull(again.get(a), "nor does it come back from disk");
        assertArrayEquals(column(2, 300), again.get(b));
        again.close();
    }

    /** Java's old file API opens without sharing deletes on Windows, as backup programs and virus scanners do. */
    @Test @EnabledOnOs(OS.WINDOWS) void aFileAnotherProgramHoldsStillCountsAndTheNextOldestGoes(@TempDir Path directory) throws Exception {
        FarStore store = open(directory, "a", 400_000);
        for (int i = 0; i < 2; i++) {
            store.put(Far.key(2, i * 64 + 1, 1), 0, column(i + 1, 150_000));
            store.flush();
        }
        try (var held = new java.io.RandomAccessFile(directory.resolve("2").resolve("0.0.far").toFile(), "r")) {
            for (int i = 2; i < 8; i++) {
                store.put(Far.key(2, i * 64 + 1, 1), 0, column(i + 1, 150_000));
                store.flush();
            }
            long total = 0;
            for (Path file : files(directory)) total += Files.size(file);
            assertTrue(total <= 650_000, "got " + total);
            assertArrayEquals(column(1, 150_000), store.get(Far.key(2, 1, 1)), "the held file is still used");
            assertNull(store.get(Far.key(2, 65, 1)), "the next oldest went in its place");
        }
        store.close();
        // Held while the world opens, over the limit: the store still works.
        try (var held = new java.io.RandomAccessFile(directory.resolve("2").resolve("0.0.far").toFile(), "r")) {
            Files.setLastModifiedTime(directory.resolve("2").resolve("0.0.far"), java.nio.file.attribute.FileTime.fromMillis(1_000_000));
            FarStore again = open(directory, "a", 200_000);
            assertArrayEquals(column(1, 150_000), again.get(Far.key(2, 1, 1)));
            again.close();
        }
    }

    @Test void aColumnRoundTripsThroughItsStoredForm() {
        short[] drops = new short[256];
        for (int i = 0; i < 256; i++) drops[i] = (short) (i * 251 - 30000);
        var column = new CubePayloads.FarColumnData(Far.key(4, -3, 9), -12, List.of(column(1, 900), new byte[0], column(2, 17)), drops);
        var back = FarServer.stored(column.key(), FarServer.stored(column));
        assertEquals(column.key(), back.key());
        assertEquals(column.bottom(), back.bottom());
        assertEquals(3, back.sections().size());
        for (int i = 0; i < 3; i++) assertArrayEquals(column.sections().get(i), back.sections().get(i));
        assertArrayEquals(drops, back.drops());
        byte[] bytes = FarServer.stored(column);
        assertThrows(RuntimeException.class, () -> FarServer.stored(column.key(), java.util.Arrays.copyOf(bytes, bytes.length - 3)));
    }

    @Test void aColumnKeptBeforeThereWereDepthsReadsAsOneWithout() {
        byte[] depths = new byte[256];
        for (int i = 0; i < 256; i++) depths[i] = (byte) (255 - i);
        long key = Far.key(4, -3, 9);
        for (boolean runs : new boolean[] {false, true}) {
            List<byte[]> sections = runs ? List.of() : List.of(column(1, 900), new byte[0]);
            byte[] packet = runs ? column(3, 700) : new byte[0];
            byte[] older = FarServer.stored(new CubePayloads.FarColumnData(key, -12, sections, new short[256], packet, false));
            byte[] now = FarServer.stored(new CubePayloads.FarColumnData(key, -12, sections, new short[256], packet, false, depths));
            assertArrayEquals(older, java.util.Arrays.copyOf(now, now.length - 256), "the same, and then the depths");
            assertFalse(FarServer.stored(key, older).deep());
            assertArrayEquals(depths, FarServer.stored(key, now).depths());
            assertThrows(RuntimeException.class, () -> FarServer.stored(key, java.util.Arrays.copyOf(now, now.length - 3)));
        }
    }

    @Test void aPlayerMayQueueOnlySoManyColumns() {
        assertTrue(FarServer.mayQueue(0));
        assertTrue(FarServer.mayQueue(FarServer.QUEUED - 1));
        assertFalse(FarServer.mayQueue(FarServer.QUEUED));
    }

    @Test void aChangedStampEmptiesTheStoreAndTheLogSaysWhichPartChanged(@TempDir Path directory) throws Exception {
        long key = Far.key(3, 5, -9);
        FarStore store = open(directory, "0.1.0-beta.81|abc|earth-v1|blocks=aa/10,biomes=bb/5", 0);
        store.put(key, 0, column(1, 500));
        store.flush();
        store.close();

        List<String> messages = new ArrayList<>();
        FarStore again = new FarStore(directory, "0.1.0-beta.81|abc|earth-v1|blocks=cc/11,biomes=bb/5", 0, messages::add);
        again.flush();
        assertNull(again.get(key));
        assertEquals(1, messages.size(), messages.toString());
        // Only the part that differs is named.
        assertTrue(messages.get(0).contains("(blocks aa/10 -> cc/11)"), messages.get(0));
        again.close();
    }

    @Test void theSameStampKeepsTheColumnsAndSaysNothing(@TempDir Path directory) throws Exception {
        long key = Far.key(3, 5, -9);
        String stamp = "0.1.0-beta.82|abc|earth-v1|blocks=aa/10,biomes=bb/5";
        FarStore store = open(directory, stamp, 0);
        store.put(key, 0, column(1, 500));
        store.flush();
        store.close();
        List<String> messages = new ArrayList<>();
        FarStore again = new FarStore(directory, stamp, 0, messages::add);
        again.flush();
        assertArrayEquals(column(1, 500), again.get(key));
        assertTrue(messages.isEmpty(), messages.toString());
        again.close();
    }

    @Test void changedNamesOnlyTheDifferingParts() {
        assertEquals("version 1 -> 2", FarStore.changed("1|1|abc|earth-v1|blocks=a/1,biomes=b/2", "1|2|abc|earth-v1|blocks=a/1,biomes=b/2"));
        assertEquals("biomes b/2 -> c/3", FarStore.changed("1|1|abc|earth-v1|blocks=a/1,biomes=b/2", "1|1|abc|earth-v1|blocks=a/1,biomes=c/3"));
    }

    @Test void epochsStayBoundedWhileRejectingStalePuts(@TempDir Path directory) {
        FarStore store = open(directory, "a", 0);
        try {
            long firstKey = Far.key(2, 0, 0);
            long beforeFirst = store.epoch(firstKey);
            for (int i = 0; i < FarStore.MAX_EPOCHS + 50; i++) {
                store.remove(Far.key(2, i, 0));
            }
            assertTrue(store.trackedEpochs() <= FarStore.MAX_EPOCHS,
                    "epoch map must remain bounded, got " + store.trackedEpochs());
            // Any put captured before the epoch floor advanced is still rejected.
            store.put(firstKey, beforeFirst, column(1, 300));
            store.flush();
            assertNull(store.get(firstKey), "stale put from before epoch prune must be rejected");
            // A fresh put using the current epoch succeeds.
            store.put(firstKey, store.epoch(firstKey), column(2, 300));
            store.flush();
            assertArrayEquals(column(2, 300), store.get(firstKey));
        } finally {
            store.close();
        }
    }
}

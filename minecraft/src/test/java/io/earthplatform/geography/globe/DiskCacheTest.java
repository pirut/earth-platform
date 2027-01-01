package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiskCacheTest {
    @TempDir Path cache;

    private Path file(String name, int kib, long time) throws Exception {
        Path path = cache.resolve(name);
        Files.createDirectories(path.getParent());
        Files.write(path, new byte[kib << 10]);
        Files.setLastModifiedTime(path, FileTime.fromMillis(time));
        return path;
    }

    @Test
    void vanishedPartDuringTraversalDoesNotPreventEvictionOfLaterEntries() throws Exception {
        Path oldest = file("oldest", 100, 1_000);
        Path newer = file("newer", 100, 2_000);
        Path recent = file("recent", 100, 12_000);
        Path part = file("download.part", 1, 3_000);
        DiskCache.trim(cache, 150 << 10, 4_000, 10_000, (folder, visitor) -> {
            visitor.visitFile(oldest, Files.readAttributes(oldest, BasicFileAttributes.class));
            Files.delete(part);
            assertEquals(FileVisitResult.CONTINUE,
                    visitor.visitFileFailed(part, new NoSuchFileException(part.toString())));
            visitor.visitFile(newer, Files.readAttributes(newer, BasicFileAttributes.class));
            visitor.visitFile(recent, Files.readAttributes(recent, BasicFileAttributes.class));
        });
        assertFalse(Files.exists(oldest));
        assertFalse(Files.exists(newer), "traversal must continue beyond the vanished entry");
        assertTrue(Files.exists(recent), "recent grace window still applies");
    }

    @Test
    void nonMissingTraversalFailuresAbortBeforeAnyEviction() throws Exception {
        Path oldest = file("oldest", 100, 1_000);
        Path newer = file("newer", 100, 2_000);
        var previousLog = DiskCache.log;
        List<String> messages = new java.util.ArrayList<>();
        DiskCache.log = messages::add;
        try {
            for (IOException failure : List.of(new AccessDeniedException("unreadable"),
                    new FileSystemException("broken", null, "I/O error"))) {
                DiskCache.trim(cache, 50 << 10, Long.MAX_VALUE, Long.MAX_VALUE, (folder, visitor) -> {
                    visitor.visitFile(oldest, Files.readAttributes(oldest, BasicFileAttributes.class));
                    visitor.visitFileFailed(newer, failure);
                });
                assertTrue(Files.exists(oldest), "partial measurements must never evict");
                assertTrue(Files.exists(newer));
            }
            DiskCache.trim(cache, 50 << 10, Long.MAX_VALUE, Long.MAX_VALUE, (folder, visitor) -> {
                visitor.visitFile(oldest, Files.readAttributes(oldest, BasicFileAttributes.class));
                visitor.postVisitDirectory(folder, new IOException("directory iteration failed"));
            });
            assertTrue(Files.exists(oldest));
            assertTrue(Files.exists(newer));
            assertEquals(3, messages.size());
            assertTrue(messages.stream().allMatch(message -> message.startsWith("Could not measure")));
        } finally { DiskCache.log = previousLog; }
    }

    @Test
    void trimDoesNotFollowFileOrDirectorySymlinks() throws Exception {
        Path outside = Files.createTempDirectory("earth-cache-outside-");
        try {
            Path data = Files.write(outside.resolve("data"), new byte[100 << 10]);
            Files.setLastModifiedTime(data, FileTime.fromMillis(1_000));
            Path fileLink = Files.createSymbolicLink(cache.resolve("file-link"), data);
            Files.createSymbolicLink(cache.resolve("directory-link"), outside);
            Path local = file("local", 1, 2_000);
            DiskCache.trim(cache, 2 << 10, Long.MAX_VALUE);
            assertTrue(Files.exists(local), "linked data must not count against the cache limit");
            assertTrue(Files.isSymbolicLink(fileLink));
            assertTrue(Files.exists(data));
            DiskCache.trim(cache.resolve("directory-link"), 1, Long.MAX_VALUE);
            assertTrue(Files.exists(data), "a symlink root must not be traversed");
        } finally {
            Files.deleteIfExists(outside.resolve("data"));
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void deletesTheLeastRecentlyUsedFilesUntilTheCacheFitsInNinetyPercent() throws Exception {
        Path oldest = file("a/1", 100, 1_000), older = file("b/2", 100, 2_000), newer = file("a/3", 100, 3_000), newest = file("c/4", 100, 4_000);
        DiskCache.trim(cache, 300 << 10, Long.MAX_VALUE);
        assertFalse(Files.exists(oldest));
        assertFalse(Files.exists(older));
        assertTrue(Files.exists(newer));
        assertTrue(Files.exists(newest));
    }

    @Test
    void leavesTheCacheAloneUnderItsLimit() throws Exception {
        Path a = file("a", 100, 1_000), b = file("b", 100, 2_000);
        DiskCache.trim(cache, 200 << 10, Long.MAX_VALUE);
        assertTrue(Files.exists(a));
        assertTrue(Files.exists(b));
    }

    @Test
    void neverDeletesFilesThisSessionUsed() throws Exception {
        Path before = file("before", 100, 1_000), during = file("during", 100, 5_000), later = file("later", 100, 6_000);
        DiskCache.trim(cache, 100 << 10, 5_000);
        assertFalse(Files.exists(before));
        assertTrue(Files.exists(during));
        assertTrue(Files.exists(later));
    }

    @Test
    void trimsOlderCurrentSessionFilesOutsideGraceWindowWhenOverLimit() throws Exception {
        Path oldSession = file("old-session", 100, 1_000);
        Path earlierThisSession = file("earlier", 100, 5_000);
        Path recentThisSession = file("recent", 100, 12_000);
        DiskCache.trim(cache, 150 << 10, 4_000, 10_000);
        assertFalse(Files.exists(oldSession));
        assertFalse(Files.exists(earlierThisSession));
        assertTrue(Files.exists(recentThisSession));
    }

    @Test
    void hardCapEvictsEvenRecentBurstFilesWhenExceedingTwiceTheLimit() throws Exception {
        Path a = file("a", 80, 10_000);
        Path b = file("b", 80, 11_000);
        Path c = file("c", 80, 12_000);
        DiskCache.trim(cache, 100 << 10, 5_000, 9_000);
        assertFalse(Files.exists(a));
        assertFalse(Files.exists(b));
        assertTrue(Files.exists(c));
    }

    @Test
    void readingAFileMarksItUsed() throws Exception {
        Path read = file("read", 1, 1_000);
        DiskCache.read(read);
        assertTrue(Files.getLastModifiedTime(read).toMillis() > 1_000);
    }

    @Test
    void manyWritersOfOneFileAllFinishWithOneWholeFile() throws Exception {
        Path target = cache.resolve("rows/5538.z");
        byte[] bytes = new byte[64 << 10];
        java.util.Arrays.fill(bytes, (byte) 7);
        List<Thread> writers = new java.util.ArrayList<>();
        List<Throwable> failed = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        for (int i = 0; i < 8; i++) writers.add(Thread.ofPlatform().start(() -> {
            try {
                for (int j = 0; j < 20; j++) {
                    DiskCache.write(target, bytes);
                    assertArrayEquals(bytes, Files.readAllBytes(target));
                }
            } catch (Throwable e) { failed.add(e); }
        }));
        for (Thread writer : writers) writer.join();
        assertEquals(List.of(), failed);
        try (var left = Files.list(target.getParent())) { assertEquals(List.of(target), left.toList(), "no .part files left behind"); }
    }

    @Test
    void aLockedMoveIsRetriedThenReplacedPlainly() throws Exception {
        Path target = cache.resolve("rows/5538.z");
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "part", ".part");
        byte[] bytes = "climate".getBytes();
        Files.write(temp, bytes);
        int[] atomic = {0}, plain = {0};
        long saved = DiskCache.retryWaitMs;
        DiskCache.retryWaitMs = 0;
        try {
            DiskCache.moveIntoPlace(temp, target, (from, to, atom) -> {
                if (atom) {
                    atomic[0]++;
                    throw new AccessDeniedException(from.toString(), to.toString(), "Access is denied");
                }
                plain[0]++;
                Files.move(from, to);
            });
        } finally { DiskCache.retryWaitMs = saved; }
        assertEquals(5, atomic[0]);
        assertEquals(1, plain[0]);
        assertArrayEquals(bytes, Files.readAllBytes(target));
    }

    @Test
    void aSharingViolationKeepsAFileAnotherWriterAlreadyFinished() throws Exception {
        Path target = cache.resolve("kept.z");
        byte[] existing = new byte[] {1, 2, 3, 4};
        Files.write(target, existing);
        Path temp = Files.createTempFile(cache, "part", ".part");
        Files.write(temp, new byte[] {9, 9, 9});
        DiskCache.retryWaitMs = 0;
        try {
            DiskCache.moveIntoPlace(temp, target, (from, to, atom) -> {
                throw new FileSystemException(from.toString(), to.toString(),
                        "The process cannot access the file because it is being used by another process");
            });
        } finally { DiskCache.retryWaitMs = 5; }
        assertArrayEquals(existing, Files.readAllBytes(target));
        assertTrue(DiskCache.locked(new FileSystemException("a", "b", "The process cannot access the file because it is being used by another process")));
        assertFalse(DiskCache.locked(new FileSystemException("a", "b", "No space left on device")));
    }

    @Test
    void anEmptyFileDoesNotCountAsTheBytesBeingSaved() throws Exception {
        Path target = cache.resolve("empty.z");
        Files.write(target, new byte[0]);
        Path temp = Files.createTempFile(cache, "part", ".part");
        byte[] bytes = new byte[] {8, 8};
        Files.write(temp, bytes);
        DiskCache.retryWaitMs = 0;
        try {
            DiskCache.moveIntoPlace(temp, target, (from, to, atom) -> {
                throw new AccessDeniedException(from.toString(), to.toString(), null);
            });
        } finally { DiskCache.retryWaitMs = 5; }
        assertArrayEquals(bytes, Files.readAllBytes(target));
    }

    @Test
    void aLockWithNoFileYetIsCopiedIntoPlace() throws Exception {
        Path target = cache.resolve("copied.z");
        Path temp = Files.createTempFile(cache, "part", ".part");
        byte[] bytes = new byte[] {5, 6, 7};
        Files.write(temp, bytes);
        DiskCache.retryWaitMs = 0;
        try {
            DiskCache.moveIntoPlace(temp, target, (from, to, atom) -> {
                throw new AccessDeniedException(from.toString(), to.toString(), null);
            });
        } finally { DiskCache.retryWaitMs = 5; }
        assertArrayEquals(bytes, Files.readAllBytes(target));
    }

    @Test
    void aMissingFileIsNotRetriedAsALock() {
        Path temp = cache.resolve("missing-temp");
        Path target = cache.resolve("missing-target");
        assertThrows(NoSuchFileException.class, () -> DiskCache.moveIntoPlace(temp, target, (from, to, atom) -> {
            throw new NoSuchFileException(from.toString());
        }));
    }

    @Test
    void moveReplacingOverwritesExistingMutableFileEvenAfterLockRetries() throws Exception {
        Path target = cache.resolve("save/region.dat");
        Files.createDirectories(target.getParent());
        Files.write(target, "old-save".getBytes());
        Path temp = Files.createTempFile(target.getParent(), "save", ".tmp");
        byte[] fresh = "new-save-payload".getBytes();
        Files.write(temp, fresh);
        int[] atomic = {0}, plain = {0};
        long saved = DiskCache.retryWaitMs;
        DiskCache.retryWaitMs = 0;
        try {
            DiskCache.moveReplacing(temp, target, (from, to, atom) -> {
                if (atom) {
                    atomic[0]++;
                    throw new AccessDeniedException(from.toString(), to.toString(), "Access is denied");
                }
                plain[0]++;
                throw new FileSystemException(from.toString(), to.toString(),
                        "The process cannot access the file because it is being used by another process");
            });
        } finally { DiskCache.retryWaitMs = saved; }
        assertEquals(5, atomic[0]);
        assertEquals(5, plain[0]);
        assertArrayEquals(fresh, Files.readAllBytes(target), "mutable move must overwrite target with new bytes, never keeping stale data");
        assertFalse(Files.exists(temp), "source temp cleaned up after copy fallback");
    }

    /** What must not replace a file does not do so after many tries either. */
    @Test
    void moveFirstNeverReplacesAFile() throws Exception {
        Path target = cache.resolve("save/survey.gz");
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "survey", ".part");
        Files.write(temp, new byte[] {2});
        long saved = DiskCache.retryWaitMs;
        DiskCache.retryWaitMs = 0;
        int[] tries = {0};
        try {
            assertThrows(AccessDeniedException.class, () -> DiskCache.moveFirst(temp, target, (from, to, atomic) -> {
                // Somebody else's comes meanwhile.
                if (++tries[0] == 3) Files.write(to, new byte[] {1});
                throw new AccessDeniedException(from.toString(), to.toString(), "Access is denied");
            }));
            assertEquals(5, tries[0]);
            assertArrayEquals(new byte[] {1}, Files.readAllBytes(target));
            assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> DiskCache.moveFirst(temp, target));
            assertArrayEquals(new byte[] {1}, Files.readAllBytes(target));
            Files.delete(target);
            tries[0] = 0;
            DiskCache.moveFirst(temp, target, (from, to, atomic) -> {
                if (++tries[0] < 3) throw new AccessDeniedException(from.toString(), to.toString(), "Access is denied");
                Files.move(from, to);
            });
            assertArrayEquals(new byte[] {2}, Files.readAllBytes(target));
        } finally { DiskCache.retryWaitMs = saved; }
    }

    /** Of several that save the same file at once one is first, and all but that one are told. */
    @Test
    void onlyOneOfManyAtOnceIsFirst() throws Exception {
        int many = 8;
        var ready = new java.util.concurrent.CyclicBarrier(many);
        try (var threads = java.util.concurrent.Executors.newFixedThreadPool(many)) {
            for (int round = 0; round < 300; round++) {
                Path folder = Files.createDirectories(cache.resolve("at once/" + round)), target = folder.resolve("survey.gz");
                List<java.util.concurrent.Future<Boolean>> all = new java.util.ArrayList<>();
                for (int i = 0; i < many; i++) {
                    Path temp = folder.resolve(i + ".part");
                    Files.write(temp, new byte[] {(byte) i});
                    all.add(threads.submit(() -> {
                        ready.await(20, java.util.concurrent.TimeUnit.SECONDS);
                        try { DiskCache.moveFirst(temp, target); }
                        catch (java.nio.file.FileAlreadyExistsException another) { return false; }
                        return true;
                    }));
                }
                int first = -1;
                for (int i = 0; i < many; i++) if (all.get(i).get(30, java.util.concurrent.TimeUnit.SECONDS)) {
                    assertEquals(-1, first, "two were first in round " + round);
                    first = i;
                }
                assertArrayEquals(new byte[] {(byte) first}, Files.readAllBytes(target));
                assertFalse(Files.exists(folder.resolve(first + ".part")), "its own name stays behind");
            }
        }
    }

    /** A disk that knows no second names for a file gets it all the same, and still never in place of another. */
    @Test
    void moveFirstGoesWithoutLinks() throws Exception {
        Path target = cache.resolve("save/survey.gz"), temp = cache.resolve("save/survey.part");
        Files.createDirectories(target.getParent());
        List<DiskCache.Placer> without = List.of((from, to, atomic) -> { throw new UnsupportedOperationException(); },
                (from, to, atomic) -> { throw new java.nio.file.FileSystemException(to.toString(), from.toString(), "Operation not permitted"); });
        for (DiskCache.Placer link : without) {
            Files.write(temp, new byte[] {2});
            DiskCache.first(temp, target, link);
            assertArrayEquals(new byte[] {2}, Files.readAllBytes(target));
            assertFalse(Files.exists(temp));
            Files.write(temp, new byte[] {3});
            assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> DiskCache.first(temp, target, link));
            assertArrayEquals(new byte[] {2}, Files.readAllBytes(target));
            Files.delete(target);
        }
    }
}

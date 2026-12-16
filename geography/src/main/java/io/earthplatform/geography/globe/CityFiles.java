package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Save files are write-once. All V5 writers, including hard-link writers, take the same lock
 * before checking for a winner: a plain no-replace move may itself use check-then-rename. */
final class CityFiles {
    private static final ReentrantLock[] LOCKS = new ReentrantLock[32];
    static {
        for (int i = 0; i < LOCKS.length; i++) LOCKS[i] = new ReentrantLock();
    }

    @FunctionalInterface interface Writer { void write(Path temp) throws IOException; }
    @FunctionalInterface interface Link { void create(Path file, Path temp) throws IOException; }

    private CityFiles() {}

    static void publish(Path file, Writer writer) throws IOException, InterruptedException {
        publish(file, writer, Files::createLink);
    }

    static void publish(Path file, Writer writer, Link link) throws IOException, InterruptedException {
        checkInterrupted();
        Path dir = Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(dir, "city-", ".part");
        try {
            writer.write(temp);
            try (var channel = FileChannel.open(temp, WRITE)) { channel.force(true); }

            var lock = LOCKS[Math.floorMod(dir.toRealPath().hashCode(), LOCKS.length)];
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            if (!lock.tryLock(3, TimeUnit.SECONDS)) throw new IOException("Busy saving " + file);
            // Keep the lock file: unlinking it could let another process lock a different inode.
            try (var channel = FileChannel.open(dir.resolve(".city.lock"), CREATE, WRITE);
                 var ignored = acquire(channel, end, file)) {
                checkInterrupted();
                if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return;
                try {
                    link.create(file, temp);
                } catch (FileSystemException | UnsupportedOperationException unsupported) {
                    checkInterrupted();
                    if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return;
                    try {
                        Files.move(temp, file);
                    } catch (FileAlreadyExistsException won) {
                        // A winner outside this lock will also be re-read by the caller.
                    }
                }
            } finally {
                lock.unlock();
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException | SecurityException cleanup) {
                // Windows may still have the temp open. Preserve the publication result.
                System.getLogger("earthplatform").log(System.Logger.Level.WARNING,
                        "Could not remove temporary city file " + temp, cleanup);
            }
        }
    }

    private static FileLock acquire(FileChannel channel, long end, Path file) throws IOException, InterruptedException {
        do {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) return lock;
            } catch (OverlappingFileLockException busy) {
                // The same directory can be reachable through an alias.
            }
            Thread.sleep(10);
        } while (System.nanoTime() < end);
        throw new IOException("Busy saving " + file);
    }

    static void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }
}

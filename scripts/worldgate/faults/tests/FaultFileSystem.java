package io.earthplatform.minecraft.cubic;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.WatchService;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Test-only pass-through file system that tells a {@link Hook} about every region-file operation just before and
 * just after it happens, so a test can inject an {@link IOException} or stop the process at that exact point.
 * It wraps the default file system and changes nothing about what the production class does with the paths.
 *
 * <p>Points reported, always with the file name the operation is on:
 * {@code read.open.before}, {@code read.bytes.before}, {@code write.open.before}, {@code write.open.after},
 * {@code write.bytes.before}, {@code write.bytes.after}, {@code write.close.after}, {@code forcechannel.open.before}, {@code force.before},
 * {@code force.after}, {@code move.before}, {@code move.after}, {@code delete.before}, {@code mkdir.before},
 * {@code list.before}.
 */
final class FaultFileSystem {
    private FaultFileSystem() {}

    /** Called at each point; may throw to inject an I/O failure or never return to simulate a stopped process. */
    @FunctionalInterface interface Hook { void at(String point, Path path) throws IOException; }

    /** The default-file-system directory wrapped so that everything beneath it reports to {@code hook}. */
    static Path wrap(Path real, Hook hook) {
        Fs fs = new Fs(real.getFileSystem(), hook);
        return new P(fs, real);
    }

    static Path unwrap(Path path) { return path instanceof P wrapped ? wrapped.real : path; }

    private static final class Fs extends FileSystem {
        final FileSystem real;
        final Hook hook;
        final Provider provider;
        Fs(FileSystem real, Hook hook) { this.real = real; this.hook = hook; this.provider = new Provider(this); }
        @Override public FileSystemProvider provider() { return provider; }
        @Override public void close() {}
        @Override public boolean isOpen() { return true; }
        @Override public boolean isReadOnly() { return false; }
        @Override public String getSeparator() { return real.getSeparator(); }
        @Override public Iterable<Path> getRootDirectories() { return List.of(); }
        @Override public Iterable<FileStore> getFileStores() { return real.getFileStores(); }
        @Override public Set<String> supportedFileAttributeViews() { return real.supportedFileAttributeViews(); }
        @Override public Path getPath(String first, String... more) { return new P(this, real.getPath(first, more)); }
        @Override public PathMatcher getPathMatcher(String syntaxAndPattern) { return real.getPathMatcher(syntaxAndPattern); }
        @Override public UserPrincipalLookupService getUserPrincipalLookupService() { return real.getUserPrincipalLookupService(); }
        @Override public WatchService newWatchService() { throw new UnsupportedOperationException(); }
    }

    private static final class P implements Path {
        final Fs fs;
        final Path real;
        P(Fs fs, Path real) { this.fs = fs; this.real = real; }
        private Path wrap(Path other) { return other == null ? null : new P(fs, other); }
        private static Path un(Path other) { return other instanceof P p ? p.real : other; }
        @Override public FileSystem getFileSystem() { return fs; }
        @Override public boolean isAbsolute() { return real.isAbsolute(); }
        @Override public Path getRoot() { return wrap(real.getRoot()); }
        @Override public Path getFileName() { return wrap(real.getFileName()); }
        @Override public Path getParent() { return wrap(real.getParent()); }
        @Override public int getNameCount() { return real.getNameCount(); }
        @Override public Path getName(int index) { return wrap(real.getName(index)); }
        @Override public Path subpath(int begin, int end) { return wrap(real.subpath(begin, end)); }
        @Override public boolean startsWith(Path other) { return real.startsWith(un(other)); }
        @Override public boolean endsWith(Path other) { return real.endsWith(un(other)); }
        @Override public Path normalize() { return wrap(real.normalize()); }
        @Override public Path resolve(Path other) { return wrap(real.resolve(un(other))); }
        @Override public Path relativize(Path other) { return wrap(real.relativize(un(other))); }
        @Override public URI toUri() { return real.toUri(); }
        @Override public Path toAbsolutePath() { return wrap(real.toAbsolutePath()); }
        @Override public Path toRealPath(LinkOption... options) throws IOException { return wrap(real.toRealPath(options)); }
        @Override public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) { throw new UnsupportedOperationException(); }
        @Override public int compareTo(Path other) { return real.compareTo(un(other)); }
        @Override public boolean equals(Object other) { return other instanceof P p && p.real.equals(real); }
        @Override public int hashCode() { return real.hashCode(); }
        @Override public String toString() { return real.toString(); }
        @Override public Iterator<Path> iterator() {
            Iterator<Path> inner = real.iterator();
            return new Iterator<>() { public boolean hasNext() { return inner.hasNext(); } public Path next() { return wrap(inner.next()); } };
        }
    }

    private static final class Provider extends FileSystemProvider {
        final Fs fs;
        final FileSystemProvider real;
        Provider(Fs fs) { this.fs = fs; this.real = fs.real.provider(); }

        private Path un(Path path) { return P.un(path); }
        private Path wrap(Path path) { return new P(fs, path); }
        private void point(String point, Path path) throws IOException { fs.hook.at(point, path); }

        @Override public String getScheme() { return "faultfs"; }
        @Override public FileSystem newFileSystem(URI uri, Map<String, ?> env) { throw new UnsupportedOperationException(); }
        @Override public FileSystem getFileSystem(URI uri) { return fs; }
        @Override public Path getPath(URI uri) { throw new UnsupportedOperationException(); }

        @Override public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException {
            boolean writing = options.contains(StandardOpenOption.WRITE) || options.contains(StandardOpenOption.APPEND);
            point(writing ? "write.open.before" : "read.open.before", path);
            SeekableByteChannel channel = real.newByteChannel(un(path), options, attrs);
            if (writing) point("write.open.after", path);
            return new Channel(channel, path, writing);
        }

        @Override public FileChannel newFileChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException {
            point("forcechannel.open.before", path);
            return new Forced(real.newFileChannel(un(path), options, attrs), path);
        }

        @Override public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) throws IOException {
            point("list.before", dir);
            DirectoryStream<Path> inner = real.newDirectoryStream(un(dir), entry -> true);
            return new DirectoryStream<>() {
                public Iterator<Path> iterator() {
                    Iterator<Path> it = inner.iterator();
                    return new Iterator<>() { public boolean hasNext() { return it.hasNext(); } public Path next() { return wrap(it.next()); } };
                }
                public void close() throws IOException { inner.close(); }
            };
        }

        @Override public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException { point("mkdir.before", dir); real.createDirectory(un(dir), attrs); }
        @Override public void delete(Path path) throws IOException { point("delete.before", path); real.delete(un(path)); }
        @Override public void copy(Path source, Path target, CopyOption... options) throws IOException { real.copy(un(source), un(target), options); }

        @Override public void move(Path source, Path target, CopyOption... options) throws IOException {
            point("move.before", target);
            real.move(un(source), un(target), options);
            point("move.after", target);
        }

        @Override public boolean isSameFile(Path a, Path b) throws IOException { return real.isSameFile(un(a), un(b)); }
        @Override public boolean isHidden(Path path) throws IOException { return real.isHidden(un(path)); }
        @Override public FileStore getFileStore(Path path) throws IOException { return real.getFileStore(un(path)); }
        @Override public void checkAccess(Path path, AccessMode... modes) throws IOException { real.checkAccess(un(path), modes); }
        @Override public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) { return real.getFileAttributeView(un(path), type, options); }
        @Override public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options) throws IOException { return real.readAttributes(un(path), type, options); }
        @Override public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) throws IOException { return real.readAttributes(un(path), attributes, options); }
        @Override public void setAttribute(Path path, String attribute, Object value, LinkOption... options) throws IOException { real.setAttribute(un(path), attribute, value, options); }

        private final class Channel implements SeekableByteChannel {
            final SeekableByteChannel inner;
            final Path path;
            final boolean writing;
            Channel(SeekableByteChannel inner, Path path, boolean writing) { this.inner = inner; this.path = path; this.writing = writing; }
            @Override public int read(ByteBuffer dst) throws IOException { point("read.bytes.before", path); return inner.read(dst); }
            @Override public int write(ByteBuffer src) throws IOException {
                point("write.bytes.before", path);
                int written = inner.write(src);
                point("write.bytes.after", path);
                return written;
            }
            @Override public long position() throws IOException { return inner.position(); }
            @Override public SeekableByteChannel position(long position) throws IOException { inner.position(position); return this; }
            @Override public long size() throws IOException { return inner.size(); }
            @Override public SeekableByteChannel truncate(long size) throws IOException { inner.truncate(size); return this; }
            @Override public boolean isOpen() { return inner.isOpen(); }
            @Override public void close() throws IOException { inner.close(); if (writing) point("write.close.after", path); }
        }

        /** The channel the production {@code force(true)} call is made on. */
        private final class Forced extends FileChannel {
            final FileChannel inner;
            final Path path;
            Forced(FileChannel inner, Path path) { this.inner = inner; this.path = path; }
            @Override public int read(ByteBuffer dst) throws IOException { return inner.read(dst); }
            @Override public long read(ByteBuffer[] dsts, int offset, int length) throws IOException { return inner.read(dsts, offset, length); }
            @Override public int write(ByteBuffer src) throws IOException { return inner.write(src); }
            @Override public long write(ByteBuffer[] srcs, int offset, int length) throws IOException { return inner.write(srcs, offset, length); }
            @Override public long position() throws IOException { return inner.position(); }
            @Override public FileChannel position(long newPosition) throws IOException { inner.position(newPosition); return this; }
            @Override public long size() throws IOException { return inner.size(); }
            @Override public FileChannel truncate(long size) throws IOException { inner.truncate(size); return this; }
            @Override public void force(boolean metaData) throws IOException {
                point("force.before", path);
                inner.force(metaData);
                point("force.after", path);
            }
            @Override public long transferTo(long position, long count, WritableByteChannel target) throws IOException { return inner.transferTo(position, count, target); }
            @Override public long transferFrom(ReadableByteChannel src, long position, long count) throws IOException { return inner.transferFrom(src, position, count); }
            @Override public int read(ByteBuffer dst, long position) throws IOException { return inner.read(dst, position); }
            @Override public int write(ByteBuffer src, long position) throws IOException { return inner.write(src, position); }
            @Override public MappedByteBuffer map(MapMode mode, long position, long size) throws IOException { return inner.map(mode, position, size); }
            @Override public FileLock lock(long position, long size, boolean shared) throws IOException { return inner.lock(position, size, shared); }
            @Override public FileLock tryLock(long position, long size, boolean shared) throws IOException { return inner.tryLock(position, size, shared); }
            @Override protected void implCloseChannel() throws IOException { inner.close(); }
        }
    }
}

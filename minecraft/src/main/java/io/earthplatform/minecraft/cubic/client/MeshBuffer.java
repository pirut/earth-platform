package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.annotation.Nullable;

/**
 * A finished mesh and the {@link BufferBuilder} holding it, which {@link #close} puts back for the next mesh.
 *
 * <p>Minecraft 1.20.1's builder owns its native memory for good (it is never freed), where 1.21's {@code MeshData} and
 * {@code ByteBufferBuilder} were closed after each mesh. A worker therefore takes a builder from a pool for each mesh it
 * builds, keeps it until the mesh is uploaded and closed, and only then lets the next worker have it, so memory is
 * bounded by the meshes in flight and no builder is ever given up. Never share the global tesselator for this: a worker's
 * mesh outlives the call that built it.
 */
final class MeshBuffer implements AutoCloseable {
    private static final ConcurrentLinkedQueue<BufferBuilder> POOL = new ConcurrentLinkedQueue<>();

    private final BufferBuilder builder;
    private final BufferBuilder.RenderedBuffer rendered;
    private boolean closed;

    private MeshBuffer(BufferBuilder builder, BufferBuilder.RenderedBuffer rendered) {
        this.builder = builder;
        this.rendered = rendered;
    }

    /**
     * A builder from the pool, started on {@code mode} and {@code format}; hand it back through {@link #finish} (or
     * {@link #abandon}) and never keep it after. {@code bytes} is how much room it opens with if a new one is made.
     */
    static BufferBuilder begin(int bytes, VertexFormat.Mode mode, VertexFormat format) {
        BufferBuilder builder = POOL.poll();
        // A BufferBuilder's capacity argument is in sixths of the bytes it takes.
        if (builder == null) builder = new BufferBuilder(Math.max(256, bytes / 6));
        builder.begin(mode, format);
        return builder;
    }

    /** Ends a builder begun with {@link #begin}: its mesh, or null (and the builder put back) if it holds no vertices. */
    @Nullable
    static MeshBuffer finish(BufferBuilder builder) {
        BufferBuilder.RenderedBuffer rendered = builder.endOrDiscardIfEmpty();
        if (rendered == null) {
            recycle(builder);
            return null;
        }
        return new MeshBuffer(builder, rendered);
    }

    /** Like {@link #finish}, after sorting its quads farthest first from the point (see {@link VertexSorting#byDistance}). */
    @Nullable
    static MeshBuffer finishSorted(BufferBuilder builder, float x, float y, float z) {
        builder.setQuadSorting(VertexSorting.byDistance(x, y, z));
        return finish(builder);
    }

    /** Puts a builder back without a mesh, as after an error part way through filling it. */
    static void abandon(@Nullable BufferBuilder builder) {
        if (builder == null) return;
        if (builder.building()) {
            try {
                builder.end().release();
            } catch (RuntimeException ignored) {
                // A builder that cannot be reset is let go rather than reused.
                return;
            }
        }
        recycle(builder);
    }

    private static void recycle(BufferBuilder builder) {
        builder.discard();
        POOL.add(builder);
    }

    BufferBuilder.DrawState drawState() { return rendered.drawState(); }

    /** The vertices, written in place. */
    ByteBuffer vertexBuffer() { return rendered.vertexBuffer(); }

    /** The sorted indices of its own, or null where the mesh draws with the shared quad indices. */
    @Nullable
    ByteBuffer indexBuffer() { return rendered.drawState().sequentialIndex() ? null : rendered.indexBuffer(); }

    /** Lets go of the mesh and puts its builder back; a second call does nothing. */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        rendered.release();
        POOL.add(builder);
    }

    /** Where a vertex's position lies in it, in bytes. */
    static int positionOffset(VertexFormat format) {
        int offset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.Usage.POSITION) return offset;
            offset += element.getByteSize();
        }
        throw new IllegalArgumentException("Vertex format " + format + " has no position");
    }

    /** Where an element lies in a vertex of the format, in bytes. */
    static int offsetOf(VertexFormat format, VertexFormatElement target) {
        int offset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element == target || element.equals(target)) return offset;
            offset += element.getByteSize();
        }
        throw new IllegalArgumentException("Vertex format " + format + " has no " + target);
    }
}

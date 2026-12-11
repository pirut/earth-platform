package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileAssembler;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import io.earthplatform.minecraft.cubic.zoom.ZoomTiles;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Unit tests for ZoomPatch: real byte counting, close/upload cleanup, gate enforcement, bounds, translucent order and defensive flag parsing. */
class ZoomPatchTest {

    /** Tracks close() calls on a ByteBufferBuilder without leaking native memory. */
    private static final class TrackedMemory extends ByteBufferBuilder {
        int closes;
        TrackedMemory() { this(4096); }
        TrackedMemory(int initialCapacity) { super(initialCapacity); }
        @Override public void close() {
            closes++;
            super.close();
        }
    }

    private static CubeMesher.Layer sampleLayer(int index, boolean sorted) {
        TrackedMemory memory = new TrackedMemory();
        BufferBuilder builder = new BufferBuilder(memory, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        builder.addVertex(0, 0, 0).setColor(255, 255, 255, 255).setUv(0, 0).setLight(0).setNormal(0, 1, 0);
        builder.addVertex(1, 0, 0).setColor(255, 255, 255, 255).setUv(1, 0).setLight(0).setNormal(0, 1, 0);
        builder.addVertex(1, 0, 1).setColor(255, 255, 255, 255).setUv(1, 1).setLight(0).setNormal(0, 1, 0);
        builder.addVertex(0, 0, 1).setColor(255, 255, 255, 255).setUv(0, 1).setLight(0).setNormal(0, 1, 0);
        MeshData mesh = builder.buildOrThrow();
        if (sorted) mesh.sortQuads(memory, VertexSorting.DISTANCE_TO_ORIGIN);
        return new CubeMesher.Layer(index, mesh, memory);
    }

    private static int closes(CubeMesher.Layer layer) { return ((TrackedMemory) layer.memory()).closes; }

    @Test void meshBytesCountsBothVertexAndIndexBuffers() {
        CubeMesher.Layer opaque = sampleLayer(0, false);
        CubeMesher.Layer translucent = sampleLayer(3, true);
        int expectedVertex = opaque.mesh().vertexBuffer().remaining() + translucent.mesh().vertexBuffer().remaining();
        int expectedIndex = translucent.mesh().indexBuffer().remaining();
        assertTrue(expectedVertex > 0);
        assertTrue(expectedIndex > 0, "sorted translucent layer carries an index buffer");
        CubeMesher.Built built = new CubeMesher.Built(0L, 0, List.of(opaque, translucent), new byte[0], 0L);
        try {
            assertEquals((long) expectedVertex + expectedIndex, ZoomPatch.meshBytes(built));
        } finally {
            built.free();
        }
    }

    @Test void publishAfterCloseFreesBuiltImmediately() {
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(16 << 20));
        patch.close();
        CubeMesher.Layer layer = sampleLayer(0, false);
        CubeMesher.Built built = new CubeMesher.Built(0L, 0, List.of(layer), new byte[0], 0L);
        assertFalse(patch.publish(new ZoomPatch.Meshed(CubeKey.column(0, 0), 1L, 4, built, false)));
        assertEquals(0, patch.queuedMeshes());
        assertEquals(1, closes(layer), "late Built freed immediately after close");
    }

    @Test void staleRevisionIsFreedBeforeUploadWithoutTouchingGl() {
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(16 << 20));
        CubeMesher.Layer layer = sampleLayer(0, false);
        CubeMesher.Built built = new CubeMesher.Built(0L, 0, List.of(layer), new byte[0], 0L);
        long bytes = ZoomPatch.nativeBytes(built);
        assertTrue(bytes >= ZoomPatch.meshBytes(built));
        assertTrue(patch.publish(new ZoomPatch.Meshed(CubeKey.column(5, 5), 99L, 4, built, false)));
        assertEquals(bytes, patch.memory().queued(), "queued native capacity charged until freed");
        // Revision 99 does not stand in the store -> upload() drops and frees it without allocating CubeBuffers.
        patch.upload();
        assertEquals(0, patch.queuedMeshes());
        assertEquals(0, patch.memory().queued(), "queued native bytes released after free");
        assertEquals(1, closes(layer), "stale Built freed before GPU upload");
        patch.close();
    }

    @Test void uploadFailureFreesEarlierBuffersAndRemainingLayerMemory() {
        CubeMesher.Layer l0 = sampleLayer(0, false);
        CubeMesher.Layer l1 = sampleLayer(1, false);
        CubeMesher.Layer l2 = sampleLayer(2, false);
        List<String> closedBuffers = new ArrayList<>();
        String[] out = new String[5];
        assertThrows(IllegalStateException.class, () -> ZoomPatch.uploadLayers(List.of(l0, l1, l2), out, layer -> {
            if (layer.index() == 1) {
                layer.mesh().close();
                throw new IllegalStateException("gl error");
            }
            layer.mesh().close();
            return "buf-" + layer.index();
        }, closedBuffers::add));
        assertEquals(List.of("buf-0"), closedBuffers, "earlier buffer closed");
        assertEquals(1, closes(l0), "layer 0 memory closed once");
        assertEquals(1, closes(l1), "failing layer 1 memory closed once");
        assertEquals(1, closes(l2), "remaining layer 2 memory closed once");
    }

    @Test void gatingOffFreesTilesAndQueuedMeshesAndDisablesRing() {
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(16 << 20));
        long col = CubeKey.column(10, 10);
        LongArrayList want = new LongArrayList(new long[] {col});
        ZoomTileStore.Ask ask = patch.store().want(want, 0).get(0);
        assertTrue(patch.store().sourced(col, ask.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
        assertTrue(patch.store().meshed(col, ask.revision(), 4, new ZoomPatch.CubeMeshes(4, new CubeBuffer[0]), 128, 0));
        // Before drawsThisFrame(null), ring() is null; after drawsThisFrame(null) with active tile, drawing is enabled.
        assertNull(patch.ring(), "no ring before drawing");
        patch.drawsThisFrame(null);
        assertFalse(patch.isGated());
        assertNotNull(patch.ring(), "ring active once patch drew");

        // Enqueue a meshed result, then gate off for a shader pack.
        CubeMesher.Layer layer = sampleLayer(0, false);
        CubeMesher.Built built = new CubeMesher.Built(0L, 0, List.of(layer), new byte[0], 0L);
        assertTrue(patch.publish(new ZoomPatch.Meshed(col, 999L, 4, built, false)));

        patch.drawsThisFrame("shader pack");
        assertTrue(patch.isGated());
        assertNull(patch.ring(), "gated off -> FarZoom sees null ring");
        assertEquals(0, patch.store().size());
        assertEquals(0, patch.memory().used());
        assertEquals(0, patch.memory().reserved());
        assertEquals(0, patch.memory().queued());
        assertEquals(0, patch.queuedMeshes());
        assertEquals(1, closes(layer), "queued Built freed on gate off");
        assertEquals("Zoom patch: off (shader pack)", patch.info());

        // A mesher finishing while gated off has its Built freed immediately.
        CubeMesher.Layer late = sampleLayer(0, false);
        CubeMesher.Built lateBuilt = new CubeMesher.Built(0L, 0, List.of(late), new byte[0], 0L);
        assertFalse(patch.publish(new ZoomPatch.Meshed(col, 1000L, 4, lateBuilt, false)));
        assertEquals(1, closes(late), "late Built freed while gated off");

        // Underwater gate status.
        patch.drawsThisFrame("camera in a fluid");
        assertEquals("Zoom patch: off (camera in a fluid)", patch.info());
        assertNull(patch.ring());
        patch.close();
    }

    @Test void radiusClampingAndWantedCapKeepTileSetWithinBounds() {
        for (double[] offset : new double[][] {{0, 0}, {8, 8}, {8, 0}, {0.5, 15.5}}) {
            assertTrue(ZoomTiles.spiral(offset[0], offset[1], 64).size() <= ZoomMask.MAX,
                    "radius 64 fits within ZoomMask.MAX at " + offset[0] + "," + offset[1]);
            assertTrue(ZoomTiles.spiral(offset[0], offset[1], 128).size() <= CubePayloads.ZoomPlan.MAX_COLUMNS,
                    "radius 128 fits within ZoomPlan.MAX_COLUMNS at " + offset[0] + "," + offset[1]);
        }
        LongArrayList bounded = ZoomPatch.wantedFor(new Vec3(1000, 70, 1000), new Vec3(0, 70, 0), 0, 128, ZoomMask.MAX);
        assertEquals(ZoomMask.MAX, bounded.size());
    }

    @Test void translucentOrderSortsByCameraDistanceFarthestFirst() {
        // Camera at (0, 80, 0). Aim at (1000, 64, 0), tiles at cx=62 (x~1000, aim), cx=65 (x~1048, farther), cx=59 (x~952, nearer).
        // Input in aim-spiral order: aim (62), then nearer (59), then farther (65).
        ZoomTileStore.Tile<String> aim = tileAt(62, 0, 4, 5);
        ZoomTileStore.Tile<String> nearer = tileAt(59, 0, 4, 5);
        ZoomTileStore.Tile<String> farther = tileAt(65, 0, 4, 5);
        List<ZoomTileStore.Tile<String>> ordered = ZoomPatch.farthestFirst(List.of(aim, nearer, farther), new Vec3(0, 80, 0), 0);
        assertEquals(List.of(farther, aim, nearer), ordered, "farthest from camera first, not reverse aim spiral");
    }

    private static ZoomTileStore.Tile<String> tileAt(int cx, int cz, int minY, int maxY) {
        ZoomTileStore.Tile<String> tile = new ZoomTileStore.Tile<>(CubeKey.column(cx, cz));
        ZoomTileStore.Build<String> build = new ZoomTileStore.Build<>(1L, 0L);
        build.minY = minY;
        build.maxY = maxY;
        tile.live = build;
        return tile;
    }

    @Test void defensiveNumberParsingHandlesMalformedAndNonFiniteValues() {
        assertEquals(48, ZoomPatch.parseInt(null, 48, 16, 64));
        assertEquals(48, ZoomPatch.parseInt("abc", 48, 16, 64));
        assertEquals(48, ZoomPatch.parseInt("", 48, 16, 64));
        assertEquals(64, ZoomPatch.parseInt("128", 48, 16, 64));
        assertEquals(16, ZoomPatch.parseInt(" 4 ", 48, 16, 64));

        assertEquals(64L, ZoomPatch.parseLong("not-a-long", 64L, 8L, 2048L));
        assertEquals(2048L, ZoomPatch.parseLong("99999", 64L, 8L, 2048L));

        assertEquals(2.0, ZoomPatch.parseDouble(null, 2.0, 0.1, 50.0));
        assertEquals(2.0, ZoomPatch.parseDouble("not-a-number", 2.0, 0.1, 50.0));
        assertEquals(2.0, ZoomPatch.parseDouble("NaN", 2.0, 0.1, 50.0));
        assertEquals(2.0, ZoomPatch.parseDouble("Infinity", 2.0, 0.1, 50.0));
        assertEquals(2.0, ZoomPatch.parseDouble("-Infinity", 2.0, 0.1, 50.0));
        assertEquals(0.1, ZoomPatch.parseDouble("0.01", 2.0, 0.1, 50.0));
        assertEquals(50.0, ZoomPatch.parseDouble("200", 2.0, 0.1, 50.0));
        assertEquals(3.5, ZoomPatch.parseDouble(" 3.5 ", 2.0, 0.1, 50.0));
        assertTrue(ZoomCubes.ENABLED, "zoom cubes default on");
        assertTrue(ZoomCubes.isEnabled(null));
        assertTrue(ZoomCubes.isEnabled("true"));
        assertFalse(ZoomCubes.isEnabled("false"));
        assertFalse(ZoomCubes.isEnabled(" FALSE "));
    }

    private static void emitQuad(BufferBuilder builder) {
        builder.addVertex(0, 0, 0).setColor(255, 255, 255, 255).setUv(0, 0).setLight(0).setNormal(0, 1, 0);
        builder.addVertex(1, 0, 0).setColor(255, 255, 255, 255).setUv(1, 0).setLight(0).setNormal(0, 1, 0);
        builder.addVertex(1, 0, 1).setColor(255, 255, 255, 255).setUv(1, 1).setLight(0).setNormal(0, 1, 0);
        builder.addVertex(0, 0, 1).setColor(255, 255, 255, 255).setUv(0, 1).setLight(0).setNormal(0, 1, 0);
    }

    private static CubeMesher.Layer sampleLayer(int index, int quads) {
        TrackedMemory memory = new TrackedMemory();
        BufferBuilder builder = new BufferBuilder(memory, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        for (int q = 0; q < quads; q++) emitQuad(builder);
        MeshData mesh = builder.buildOrThrow();
        return new CubeMesher.Layer(index, mesh, memory);
    }

    @Test void buildLayersClosesAllocatedBuildersWhenRenderThrowsMidCube() {
        List<TrackedMemory> allocated = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> CubeMesher.buildLayers(5, (builders, memory) -> {
            BufferBuilder solid = CubeMesher.builder(builders, memory, 0, i -> {
                TrackedMemory m = new TrackedMemory();
                allocated.add(m);
                return m;
            });
            emitQuad(solid);
            BufferBuilder translucent = CubeMesher.builder(builders, memory, 3, i -> {
                TrackedMemory m = new TrackedMemory();
                allocated.add(m);
                return m;
            });
            emitQuad(translucent);
            throw new IllegalStateException("block renderer failure mid-cube");
        }, (i, mesh, mem) -> {}));
        assertEquals(2, allocated.size());
        for (TrackedMemory mem : allocated) {
            assertEquals(1, mem.closes, "every allocated ByteBufferBuilder closed once on mid-cube failure");
        }
    }

    @Test void buildLayersClosesEarlierBuiltLayersAndRemainingBuildersWhenFinishThrows() {
        List<TrackedMemory> allocated = new ArrayList<>();
        List<MeshData> seenMeshes = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> CubeMesher.buildLayers(5, (builders, memory) -> {
            for (int layer : new int[] {0, 2, 3}) {
                BufferBuilder b = CubeMesher.builder(builders, memory, layer, i -> {
                    TrackedMemory m = new TrackedMemory();
                    allocated.add(m);
                    return m;
                });
                emitQuad(b);
            }
        }, (index, mesh, mem) -> {
            seenMeshes.add(mesh);
            if (index == 2) throw new IllegalStateException("sort failure on layer 2");
        }));
        assertEquals(3, allocated.size());
        assertEquals(2, seenMeshes.size(), "layer 0 finished and layer 2 threw");
        for (TrackedMemory mem : allocated) {
            assertEquals(1, mem.closes, "earlier finished, failing and remaining layer builders each closed once");
        }
    }

    @Test void publishEnforcesMemoryBudgetForQueuedNativeMeshesAndFailsOverCap() {
        // Compute exact store estimates using a probe patch.
        ZoomPatch probePatch = new ZoomPatch(null, new ZoomMemory(64L << 20));
        long wantReserve = probePatch.store().estimate(12);
        long reserve2 = probePatch.store().estimate(2);
        probePatch.close();

        // Build two heavy cubes large enough that reserve2 + b1 + b2 > wantReserve.
        int heavyQuads = 12_000; // 12000 * 4 * 32 = 1_536_000 bytes (~1.46 MiB each)
        CubeMesher.Layer l1 = sampleLayer(0, heavyQuads);
        CubeMesher.Built b1 = new CubeMesher.Built(0L, 0, List.of(l1), new byte[0], 0L);
        CubeMesher.Layer l2 = sampleLayer(0, heavyQuads);
        CubeMesher.Built b2 = new CubeMesher.Built(0L, 0, List.of(l2), new byte[0], 0L);
        long b1Bytes = ZoomPatch.nativeBytes(b1);
        long b2Bytes = ZoomPatch.nativeBytes(b2);
        assertEquals(b1Bytes, b2Bytes);
        assertTrue(b1Bytes > ZoomPatch.meshBytes(b1), "retained ByteBufferBuilder capacity exceeds vertex payload");

        // Budget fits wantReserve and fits reserve2 + b1Bytes, but NOT reserve2 + b1Bytes + b2Bytes.
        long budget = reserve2 + b1Bytes + b2Bytes - 1;
        assertTrue(budget >= wantReserve, "budget fits initial tile reservation");

        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(budget));
        long col = CubeKey.column(1, 1);
        ZoomTileStore.Ask ask = patch.store().want(new LongArrayList(new long[] {col}), 0).get(0);
        assertTrue(patch.store().sourced(col, ask.revision(), ZoomTileData.Status.READY, 4, 5, false, 0));
        assertEquals(reserve2, patch.memory().reserved());

        assertTrue(patch.publish(new ZoomPatch.Meshed(col, ask.revision(), 4, b1, false)));
        assertEquals(b1Bytes, patch.memory().queued());
        assertTrue(patch.memory().total() <= budget, "total memory stays within budget");

        // Second heavy cube pushes used + reserved + queued + bytes over budget -> rejected & freed immediately.
        assertFalse(patch.publish(new ZoomPatch.Meshed(col, ask.revision(), 5, b2, false)));
        assertEquals(1, closes(l2), "over-budget Built freed immediately outside queue");
        assertEquals(b1Bytes, patch.memory().queued(), "rejected Built adds nothing to queued bytes");
        assertTrue(patch.memory().total() <= budget, "total memory never exceeds budget");

        // Verify close() frees the queued first cube and zeroes queued memory.
        patch.close();
        assertEquals(0, patch.memory().queued(), "queued native bytes released on close");
        assertEquals(1, closes(l1), "first queued cube freed on close");

        // Now verify that when publish() rejects an over-budget cube at the head of the queue, upload() processes the
        // enqueued 0-byte failure marker and cancels the build (no GL calls required).
        long tightBudget = wantReserve + b1Bytes / 2;
        ZoomPatch patch2 = new ZoomPatch(null, new ZoomMemory(tightBudget));
        long col2 = CubeKey.column(2, 2);
        ZoomTileStore.Ask ask2 = patch2.store().want(new LongArrayList(new long[] {col2}), 0).get(0);
        assertTrue(patch2.store().sourced(col2, ask2.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
        long held = tightBudget - patch2.memory().reserved() - b1Bytes / 2;
        patch2.memory().hold(held);
        CubeMesher.Layer over = sampleLayer(0, heavyQuads);
        CubeMesher.Built overBuilt = new CubeMesher.Built(0L, 0, List.of(over), new byte[0], 0L);
        assertFalse(patch2.publish(new ZoomPatch.Meshed(col2, ask2.revision(), 4, overBuilt, false)));
        assertEquals(1, closes(over), "over-budget Built freed immediately");
        assertEquals(0, patch2.memory().queued());
        assertEquals(1, patch2.queuedMeshes(), "0-byte failure marker queued for render thread");
        patch2.upload();
        assertEquals(0, patch2.queuedMeshes());
        assertEquals(0, patch2.memory().reserved(), "upload() cancelled build via failure marker");
        assertEquals(ZoomTileData.Status.FAILED, patch2.store().tile(col2).outcome);
        patch2.memory().free(held);
        patch2.close();
    }

    @Test void queuedNativeBytesApplyBackpressureAgainstNewReservationsAfterCancellation() {
        ZoomPatch probePatch = new ZoomPatch(null, new ZoomMemory(64L << 20));
        long wantReserve = probePatch.store().estimate(12);
        probePatch.close();

        long budget = wantReserve + 400_000L; // room for 1 tile reserve + 400 KiB headroom
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(budget));
        long col1 = CubeKey.column(0, 0), col2 = CubeKey.column(1, 0);

        ZoomTileStore.Ask ask1 = patch.store().want(new LongArrayList(new long[] {col1}), 0).get(0);
        assertTrue(patch.store().sourced(col1, ask1.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));

        // Publish a heavy ~512 KiB mesh for col1; total stays <= budget.
        CubeMesher.Layer heavy = sampleLayer(0, 4096); // 4096 * 128 = 524_288 bytes
        CubeMesher.Built built = new CubeMesher.Built(0L, 0, List.of(heavy), new byte[0], 0L);
        long queuedBytes = ZoomPatch.nativeBytes(built);
        assertTrue(queuedBytes > 400_000L);
        assertTrue(patch.publish(new ZoomPatch.Meshed(col1, ask1.revision(), 4, built, false)));
        assertEquals(queuedBytes, patch.memory().queued());

        // Cancel col1 (simulating aim move / eviction) BEFORE upload() drains the queue.
        // Its reservation is released, but the native mesh is still alive in the queue!
        patch.store().fail(col1, ask1.revision(), 0);
        assertEquals(0, patch.memory().reserved());
        assertEquals(queuedBytes, patch.memory().queued(), "queued native charge kept until native buffer is freed");

        // Asking for col2 must NOT reserve past budget while col1's queued native bytes are still unfreed.
        assertTrue(patch.store().want(new LongArrayList(new long[] {col2}), 1).isEmpty(),
                "store cannot reserve new tile past budget while unfreed queued native bytes are held");
        assertTrue(patch.memory().total() <= budget);

        // Once upload() drains and frees the stale queued buffer, col2 fits and can be asked for.
        patch.upload();
        assertEquals(1, closes(heavy), "stale queued buffer freed on upload()");
        assertEquals(0, patch.memory().queued());
        assertEquals(1, patch.store().want(new LongArrayList(new long[] {col2}), 2).size(),
                "new tile reserves cleanly once queued native bytes are freed");
        patch.close();
    }

    @Test void admitTransfersQueuedBytesWithoutDoubleCounting() {
        // cap=4, sectionBytes=100, meshBytes=150 -> estimate(4) = 4*(900+150) = 4200, estimate(1) = 1050.
        ZoomMemory memory = new ZoomMemory(5000);
        ZoomTileStore<String> store = new ZoomTileStore<>(memory, s -> {}, 4, 4, 100, 150, 64);
        long col = CubeKey.column(3, 3);
        ZoomTileStore.Ask ask = store.want(new LongArrayList(new long[] {col}), 0).get(0);
        assertTrue(store.sourced(col, ask.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
        // Reserve for 1 cube is 1050; charge 3500 queued native bytes -> total = 4550 <= 5000.
        assertTrue(memory.reserveQueued(3500));
        assertEquals(4550, memory.total());
        // Admitting the 3500-byte cube with queuedBytes=3500 transfers queued -> used without double-counting.
        assertTrue(store.admit(col, ask.revision(), 4, 3500, 3500, 0),
                "admit must account for queuedBytes being released on upload");
        assertTrue(store.meshed(col, ask.revision(), 4, "mesh", 3500, 3500, 0));
        assertEquals(3500, memory.used());
        assertEquals(0, memory.reserved());
        assertEquals(0, memory.queued());
    }

    private static CubeMesher.Layer sampleLayerWithCapacity(int index, int initialCapacity) {
        TrackedMemory memory = new TrackedMemory(initialCapacity);
        BufferBuilder builder = new BufferBuilder(memory, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        emitQuad(builder);
        MeshData mesh = builder.buildOrThrow();
        return new CubeMesher.Layer(index, mesh, memory);
    }

    @Test void publishRejectsSmallPayloadWithLargeBackingCapacityNearCapAndCommitsGpuBytes() {
        int backingCapacity = 2 << 20; // 2 MiB native allocation backing a single 128-byte quad
        CubeMesher.Layer overLayer = sampleLayerWithCapacity(0, backingCapacity);
        CubeMesher.Built overBuilt = new CubeMesher.Built(0L, 0, List.of(overLayer), new byte[0], 0L);
        long gpuBytes = ZoomPatch.meshBytes(overBuilt);
        long nativeBytes = ZoomPatch.nativeBytes(overBuilt);
        assertEquals(128L, gpuBytes, "single BLOCK quad payload is 4 * 32 = 128 bytes");
        assertEquals((long) backingCapacity, nativeBytes, "retained native capacity reflects full ByteBufferBuilder allocation");

        ZoomPatch probePatch = new ZoomPatch(null, new ZoomMemory(64L << 20));
        long wantReserve = probePatch.store().estimate(12);
        long reserve1 = probePatch.store().estimate(1);
        probePatch.close();

        // Near the cap: payload (128 B) would easily fit, but retained 2 MiB backing capacity exceeds budget.
        long nearCapBudget = Math.max(wantReserve, reserve1 + gpuBytes + 64_000L);
        assertTrue(reserve1 + nativeBytes > nearCapBudget, "retained native allocation must exceed near-cap budget");

        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(nearCapBudget));
        long col = CubeKey.column(7, 7);
        ZoomTileStore.Ask ask = patch.store().want(new LongArrayList(new long[] {col}), 0).get(0);
        assertTrue(patch.store().sourced(col, ask.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
        assertFalse(patch.publish(new ZoomPatch.Meshed(col, ask.revision(), 4, overBuilt, false)),
                "publication must reject when retained ByteBufferBuilder capacity exceeds budget");
        assertEquals(1, closes(overLayer), "rejected large-capacity Built freed immediately");
        assertEquals(0L, patch.memory().queued(), "rejected Built leaves zero queued bytes");
        patch.upload();
        assertEquals(0L, patch.memory().queued());
        assertEquals(0L, patch.memory().reserved());
        assertEquals(0L, patch.memory().used());
        assertEquals(ZoomTileData.Status.FAILED, patch.store().tile(col).outcome);
        patch.close();

        // Within cap: publication charges full 2 MiB retained native capacity, and close() frees & releases exact capacity.
        long roomyBudget = Math.max(wantReserve, reserve1 + nativeBytes);
        ZoomPatch patch2 = new ZoomPatch(null, new ZoomMemory(roomyBudget));
        long col2 = CubeKey.column(8, 8);
        ZoomTileStore.Ask ask2 = patch2.store().want(new LongArrayList(new long[] {col2}), 0).get(0);
        assertTrue(patch2.store().sourced(col2, ask2.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));

        CubeMesher.Layer fitLayer = sampleLayerWithCapacity(0, backingCapacity);
        CubeMesher.Built fitBuilt = new CubeMesher.Built(0L, 0, List.of(fitLayer), new byte[0], 0L);
        assertTrue(patch2.publish(new ZoomPatch.Meshed(col2, ask2.revision(), 4, fitBuilt, false)));
        assertEquals(nativeBytes, patch2.memory().queued(), "queued memory charges full backing native capacity");
        assertTrue(patch2.memory().total() <= roomyBudget);
        patch2.close();
        assertEquals(0L, patch2.memory().queued(), "close releases exact queued backing capacity with zero drift");
        assertEquals(1, closes(fitLayer));

        // Upload handoff within cap: full 2 MiB queued capacity is released atomically while only the 128-byte GPU payload
        // remains charged to used().
        ZoomMemory uploadMem = new ZoomMemory(roomyBudget);
        ZoomTileStore<String> uploadStore = new ZoomTileStore<>(uploadMem, m -> {}, 12, 12, 4096, 8192, 64);
        long col3 = CubeKey.column(9, 9);
        ZoomTileStore.Ask ask3 = uploadStore.want(new LongArrayList(new long[] {col3}), 0).get(0);
        assertTrue(uploadStore.sourced(col3, ask3.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
        CubeMesher.Layer uploadLayer = sampleLayerWithCapacity(0, backingCapacity);
        CubeMesher.Built uploadBuilt = new CubeMesher.Built(0L, 0, List.of(uploadLayer), new byte[0], 0L);
        assertTrue(uploadMem.reserveQueued(ZoomPatch.nativeBytes(uploadBuilt)));
        assertEquals(nativeBytes, uploadMem.queued());
        assertTrue(uploadStore.admit(col3, ask3.revision(), 4, gpuBytes, nativeBytes, 1));
        uploadBuilt.free();
        assertTrue(uploadStore.meshed(col3, ask3.revision(), 4, "uploaded", gpuBytes, nativeBytes, 1));
        assertEquals(0L, uploadMem.queued(), "full queued backing capacity released on commit");
        assertEquals(0L, uploadMem.reserved(), "tile reservation released on commit");
        assertEquals(gpuBytes, uploadMem.used(), "only actual GPU payload bytes remain charged after upload");
        assertEquals(1, closes(uploadLayer));
    }

    @Test void clientNeverSendsAimWithoutEnabledServerCapsAndSendsClearOnUnzoom() {
        List<CubePayloads.ZoomAim> sent = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), sent::add);
        Vec3 eye = new Vec3(0, 80, 0), look = new Vec3(1, -0.05, 0).normalize();

        // Older server: no ZoomCaps received -> stays LOD cleanly, zero ZoomAim packets sent.
        patch.tick(true, eye, look, 10.0F, 0.0F, 64.0);
        assertTrue(sent.isEmpty(), "must not send ZoomAim before ZoomCaps");
        assertTrue(patch.info().contains("server has no zoom support"));

        // Server with unsupported generator -> still zero ZoomAim packets.
        patch.receiveCaps(new CubePayloads.ZoomCaps(false, false, 48, 12, 1));
        patch.tick(true, eye, look, 10.0F, 0.0F, 64.0);
        assertTrue(sent.isEmpty());
        assertTrue(patch.info().contains("unsupported generator"));

        // Server admin toggle off -> still zero ZoomAim packets.
        patch.receiveCaps(new CubePayloads.ZoomCaps(false, true, 48, 12, 2));
        patch.tick(true, eye, look, 10.0F, 0.0F, 64.0);
        assertTrue(sent.isEmpty());
        assertTrue(patch.info().contains("disabled by server"));

        // Server enables zoom with ceiling radius 32 -> sends clamped ZoomAim when zoomed, and clear when unzoomed.
        patch.receiveCaps(new CubePayloads.ZoomCaps(true, true, 32, 12, 3));
        patch.tick(true, eye, look, 10.0F, 0.0F, 64.0);
        assertEquals(1, sent.size());
        assertTrue(sent.get(0).active());
        assertTrue(sent.get(0).requestedRadius() <= 32, "client clamps requestedRadius to server maxPatchRadius");

        // Unzooming sends clear packet once.
        patch.tick(false, eye, look, 1.0F, 0.0F, 64.0);
        assertEquals(2, sent.size());
        assertFalse(sent.get(1).active());
        patch.tick(false, eye, look, 1.0F, 0.0F, 64.0);
        assertEquals(2, sent.size(), "clear sent only once");
        patch.close();
    }

    @Test void oneFrameGateBlinkClearsServerAimAndResendsOnUngate() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        List<CubePayloads.ZoomRetry> retries = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, retries::add);
        Vec3 eye = new Vec3(0, 80, 0), look = new Vec3(1, -0.05, 0).normalize();

        patch.receiveCaps(new CubePayloads.ZoomCaps(true, true, 64, 12, 1));
        patch.tick(true, eye, look, 10.0F, 0.0F, 64.0);
        assertEquals(1, aims.size());
        assertTrue(aims.get(0).active());

        // 1-frame gate blink -> purge(true) MUST clear server aim immediately so server resets sentRevision!
        long genBefore = patch.generation();
        patch.drawsThisFrame("temporary gate");
        assertTrue(patch.generation() > genBefore, "purge bumps generation");
        assertEquals(2, aims.size(), "gate-off immediately sends clear ZoomAim");
        assertFalse(aims.get(1).active());

        // Ungate on next frame -> next tick MUST re-send active ZoomAim (never stuck blind)!
        patch.drawsThisFrame(null);
        patch.tick(true, eye, look, 10.0F, 0.0F, 64.0);
        assertEquals(3, aims.size(), "ungate re-sends active ZoomAim");
        assertTrue(aims.get(2).active());
        assertTrue(aims.get(2).sequence() > aims.get(0).sequence());
        patch.close();
    }

    @Test void backgroundWindowReopensForNoHitOrAnUnsupportedTile() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add);
        assertFalse(patch.filling());
        long col = CubeKey.column(12, 34);
        int sequence = planned(patch, aims, col);
        assertTrue(patch.filling());
        patch.store().acceptServerTile(col, 2, ZoomTileData.Status.TALL, 0, 0, false, 2);
        assertFalse(patch.filling());
        patch.receivePlan(new CubePayloads.ZoomPlan(sequence, 1, false,
                0, 0, 0, 0, new long[0]));
        assertFalse(patch.filling());
        patch.close();
    }

    @Test void capsGenerationDiscardsStaleWorkAndFailedTileSchedulesRateLimitedRetry() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        List<CubePayloads.ZoomRetry> retries = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, retries::add);
        Vec3 eye = new Vec3(0, 80, 0), look = new Vec3(1, -0.05, 0).normalize();

        patch.receiveCaps(new CubePayloads.ZoomCaps(true, true, 64, 12, 1));
        patch.tick(true, eye, look, 20.0F, 0.0F, 64.0);
        long col = CubeKey.column(12, 34);
        patch.receivePlan(new CubePayloads.ZoomPlan(1, 1, true, 200, 64, 550, 48, new long[] {col}));

        // Stale Meshed built under an older generation is rejected & freed cleanly on publish!
        long oldGen = patch.generation();
        patch.receiveCaps(new CubePayloads.ZoomCaps(true, true, 48, 12, 2)); // caps change bumps generation!
        assertTrue(patch.generation() > oldGen);
        CubeMesher.Layer staleLayer = sampleLayerWithCapacity(0, 1024);
        CubeMesher.Built staleBuilt = new CubeMesher.Built(0L, 0, List.of(staleLayer), new byte[0], 0L);
        assertFalse(patch.publish(new ZoomPatch.Meshed(col, 1L, oldGen, 4, staleBuilt, false, 0L)),
                "stale generation Meshed rejected by publish");
        assertEquals(1, closes(staleLayer), "rejected stale-generation Built freed immediately");

        // The caps change purged and fenced every earlier aim: a fresh aim goes out, and only its plan is taken.
        assertEquals(aims.get(aims.size() - 1).sequence(), patch.lastClearSequence(), "the purge's clear is the fence");
        patch.tick(true, eye, look, 20.0F, 0.0F, 64.0);
        int planSequence = aims.get(aims.size() - 1).sequence();
        assertTrue(aims.get(aims.size() - 1).active());
        assertTrue(planSequence > patch.lastClearSequence());
        patch.receivePlan(new CubePayloads.ZoomPlan(planSequence, 2, true, 200, 64, 550, 48, new long[] {col}));
        // STATUS_FAILED on wire schedules rate-limited client retry for the active plan column.
        patch.receiveTile(CubePayloads.ZoomTile.statusOnly(12, 34, 1L, CubePayloads.ZoomTile.STATUS_FAILED));
        for (int t = 0; t < 35; t++) {
            patch.tick(true, eye, look, 20.0F, 0.0F, 64.0);
        }
        assertFalse(retries.isEmpty(), "client self-heals dropped/failed active-plan tile via rate-limited ZoomRetry");
        assertEquals(planSequence, retries.get(0).planSequence());
        assertEquals(col, retries.get(0).columns()[0]);

        // Unzooming clears retries & pending assembler state cleanly.
        patch.tick(false, eye, look, 1.0F, 0.0F, 64.0);
        assertEquals(0, patch.assembler().pendingCount());
        patch.close();
    }

    // Round 2: retry targets, plan fencing, decode slots -------------------------------------------------------------

    private static final Vec3 EYE = new Vec3(0, 80, 0), LOOK = new Vec3(1, -0.05, 0).normalize();

    /** A patch with zoom on, aimed deeply enough to fill the screen, and holding a plan for {@code col}; returns the plan's sequence. */
    private static int planned(ZoomPatch patch, List<CubePayloads.ZoomAim> aims, long col) {
        patch.receiveCaps(new CubePayloads.ZoomCaps(true, true, 64, 12, 1));
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        int seq = aims.get(aims.size() - 1).sequence();
        patch.receivePlan(new CubePayloads.ZoomPlan(seq, 1, true, 200, 64, 550, 48, new long[] {col}));
        assertEquals(1, patch.store().wanted().size());
        return seq;
    }

    private static ZoomPatch.CubeMeshes emptyMesh() { return new ZoomPatch.CubeMeshes(4, new CubeBuffer[0]); }

    @Test void fullMeshCacheMakesRoomForTheRetargetBeforeDecode() {
        ZoomMemory memory = new ZoomMemory(4L << 20);
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, memory, aims::add, retry -> {});
        long old = CubeKey.column(1, 2), next = CubeKey.column(3, 4);
        int seq = planned(patch, aims, old);
        var store = patch.store();
        long rev = store.acceptServerTile(old, 1, ZoomTileData.Status.READY, 4, 4, false, 0);
        assertTrue(store.meshed(old, rev, 4, emptyMesh(), memory.budget(), 0));
        patch.receivePlan(new CubePayloads.ZoomPlan(seq, 1, true, 48, 64, 64, 16, new long[] {next}));
        patch.receiveTile(new CubePayloads.ZoomTile(3, 4, 2,
                CubePayloads.ZoomTile.STATUS_READY, 0, 1, new byte[1]));
        assertNull(store.tile(old));
        assertFalse(patch.retryScheduled(next));
        long accepted = store.acceptServerTile(next, 2, ZoomTileData.Status.READY, 4, 4, false, 1);
        assertTrue(store.meshed(next, accepted, 4, emptyMesh(), 100, 1));
        patch.close();
    }

    @Test void uploadRefusalPrecedesGpuAllocationAndRetriesTheReplacement() {
        ZoomMemory memory = new ZoomMemory(4L << 20);
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, memory, aims::add, retry -> {});
        long col = CubeKey.column(1, 2);
        planned(patch, aims, col);
        var store = patch.store();
        long first = store.acceptServerTile(col, 1, ZoomTileData.Status.READY, 4, 4, false, 0);
        assertTrue(store.meshed(col, first, 4, emptyMesh(), 100, 0));
        long next = store.acceptServerTile(col, 2, ZoomTileData.Status.READY, 4, 4, false, 1);
        CubeMesher.Layer layer = sampleLayer(0, false);
        var built = new CubeMesher.Built(0L, 0, List.of(layer), new byte[0], 0L);
        assertTrue(patch.publish(new ZoomPatch.Meshed(col, next, 4, built, false)));
        // Model pressure after publication so even the native-to-GPU trade cannot fit.
        memory.hold(memory.budget());
        int[] uploads = {0};
        patch.upload(l -> { uploads[0]++; return null; });
        assertEquals(0, uploads[0]);
        assertEquals(1, closes(layer));
        assertEquals(0, memory.queued());
        assertEquals(0, memory.reserved());
        assertEquals(1, store.heldServerRevision(col));
        assertEquals(2, patch.retryTarget(col));
        assertTrue(patch.retryScheduled(col));
        memory.free(memory.budget());
        patch.close();
    }

    @Test void aFailedRevisionTwoReplacementOverALiveRevisionOneStillRetriesRevisionTwo() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        List<CubePayloads.ZoomRetry> retries = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, retries::add);
        long col = CubeKey.column(3, 9);
        int seq = planned(patch, aims, col);
        ZoomTileStore<ZoomPatch.CubeMeshes> store = patch.store();
        long local1 = store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, 4, 4, false, 0);
        assertTrue(store.meshed(col, local1, 4, emptyMesh(), 100, 0));
        long local2 = store.acceptServerTile(col, 2L, ZoomTileData.Status.READY, 4, 4, false, 0);
        assertTrue(local2 > local1);
        assertFalse(patch.installMesh(new ZoomPatch.Meshed(col, local2, 4, null, false, 0L), emptyMesh(), 1L << 40, 2L),
                "the GPU commit cannot fit");
        assertEquals(1, store.active().size(), "rev 1 keeps drawing");
        assertEquals(2L, patch.retryTarget(col));
        assertTrue(patch.retryScheduled(col));
        for (int t = 0; t < 35; t++) patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertFalse(retries.isEmpty(), "an older live revision on screen is not success");
        assertEquals(seq, retries.get(0).planSequence());
        assertArrayEquals(new long[] {col}, retries.get(0).columns());
        patch.close();
    }

    @Test void aRetryIsMootOnceTheTileHoldsTheTargetRevision() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        List<CubePayloads.ZoomRetry> retries = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, retries::add);
        long col = CubeKey.column(4, 9);
        planned(patch, aims, col);
        ZoomTileStore<ZoomPatch.CubeMeshes> store = patch.store();
        long local1 = store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, 4, 4, false, 0);
        assertFalse(patch.installMesh(new ZoomPatch.Meshed(col, local1, 4, null, false, 0L), emptyMesh(), 1L << 40, 1L));
        assertTrue(patch.retryScheduled(col));
        // The server's own retry lands rev 1 before the client's backoff is due.
        long again = store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, 4, 4, false, 1);
        assertTrue(store.meshed(col, again, 4, emptyMesh(), 100, 1));
        for (int t = 0; t < 35; t++) patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertTrue(retries.isEmpty(), "held at the target revision: no retry");
        assertFalse(patch.retryScheduled(col));
        patch.close();
    }

    @Test void anAssemblerDropOfAWantedPartialSchedulesARetryForItsRevision() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        List<CubePayloads.ZoomRetry> retries = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, retries::add);
        long col = CubeKey.column(5, 9);
        planned(patch, aims, col);
        patch.receiveTile(new CubePayloads.ZoomTile(5, 9, 6L,
                CubePayloads.ZoomTile.STATUS_READY, 0, 2, new byte[64]));
        assertEquals(1, patch.assembler().pendingCount());
        assertFalse(patch.retryScheduled(col));
        patch.assembler().prune(null, System.nanoTime() + 2 * ZoomTileAssembler.TIMEOUT_NANOS);
        assertEquals(0, patch.assembler().pendingCount());
        assertTrue(patch.retryScheduled(col), "a lost frame no longer waits for a whole new aim");
        assertEquals(6L, patch.retryTarget(col));
        for (int t = 0; t < 160; t++) patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertTrue(retries.size() >= 2, "an ignored early retry does not strand the tile");
        patch.close();
    }

    @Test void aFailedStatusThenReadyAtTheSameRevisionEndsTheRetryLoop() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        List<CubePayloads.ZoomRetry> retries = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, retries::add);
        long col = CubeKey.column(6, 9);
        planned(patch, aims, col);
        patch.receiveTile(CubePayloads.ZoomTile.statusOnly(6, 9, 3L,
                CubePayloads.ZoomTile.STATUS_FAILED));
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertTrue(patch.retryScheduled(col));
        // The server re-makes rev 3 and sends READY at the same revision: taken, not refused as already retired.
        long local = patch.store().acceptServerTile(col, 3L, ZoomTileData.Status.READY, 4, 4, false, 2);
        assertTrue(local > 0);
        assertTrue(patch.store().meshed(col, local, 4, emptyMesh(), 100, 2));
        for (int t = 0; t < 60; t++) patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertTrue(retries.isEmpty(), "no ZoomRetry loop once rev 3 is held");
        assertFalse(patch.retryScheduled(col));
        patch.close();
    }

    @Test void aPlanForAnAimWithdrawnByAGateBlinkIsRefused() {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, r -> {});
        long col = CubeKey.column(7, 9);
        patch.receiveCaps(new CubePayloads.ZoomCaps(true, true, 64, 12, 1));
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        int stale = aims.get(0).sequence();
        patch.drawsThisFrame("blink");
        patch.drawsThisFrame(null);
        assertTrue(patch.lastClearSequence() >= stale);
        // The server's late answer to the withdrawn aim arrives: it must not repopulate the wanted set.
        patch.receivePlan(new CubePayloads.ZoomPlan(stale, 1, true, 200, 64, 550, 48, new long[] {col}));
        assertTrue(patch.store().wanted().isEmpty(), "stale plan refused");
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        int fresh = aims.get(aims.size() - 1).sequence();
        assertTrue(aims.get(aims.size() - 1).active());
        assertTrue(fresh > patch.lastClearSequence());
        patch.receivePlan(new CubePayloads.ZoomPlan(fresh, 1, true, 200, 64, 550, 48, new long[] {col}));
        assertEquals(1, patch.store().wanted().size(), "the new aim's plan is taken");
        // Unzooming fences again.
        patch.tick(false, EYE, LOOK, 1.0F, 0.0F, 64.0);
        assertTrue(patch.lastClearSequence() >= fresh);
        patch.close();
    }

    private static void awaitQueued(ZoomPatch patch, int n) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (patch.queuedSourced() < n) {
            assertTrue(System.nanoTime() < deadline, "decode never finished");
            Thread.sleep(2);
        }
    }

    @Test void aFinishedDecodeHoldsItsSlotUntilConsumedOrDiscarded() throws InterruptedException {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, r -> {});
        long col = CubeKey.column(8, 9);
        planned(patch, aims, col);
        ZoomTileData failed = ZoomTileData.empty(8, 9, 0, -1, ZoomTileData.Status.FAILED, 0L);
        byte ready = CubePayloads.ZoomTile.STATUS_READY;

        patch.decodeAsync(col, 1L, ready, patch.generation(), System.nanoTime(), () -> failed);
        awaitQueued(patch, 1);
        assertEquals(1, patch.pendingDecodes(), "the worker is done, but the result is not yet consumed");
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertEquals(0, patch.pendingDecodes(), "consumed by the tick");
        assertEquals(0, patch.queuedSourced());

        // Unzoom discards a finished decode and releases its slot.
        patch.decodeAsync(col, 2L, ready, patch.generation(), System.nanoTime(), () -> failed);
        awaitQueued(patch, 1);
        assertEquals(1, patch.pendingDecodes());
        patch.tick(false, EYE, LOOK, 1.0F, 0.0F, 64.0);
        assertEquals(0, patch.pendingDecodes(), "discarded on unzoom");

        // A purge (gate off) does too.
        planned(patch, aims, col);
        patch.decodeAsync(col, 3L, ready, patch.generation(), System.nanoTime(), () -> failed);
        awaitQueued(patch, 1);
        patch.drawsThisFrame("gate");
        assertEquals(0, patch.pendingDecodes(), "discarded on purge");
        patch.close();
    }

    @Test void fullBuildQueueKeepsTheDecodedTileUntilAnUploadFreesASlot() throws InterruptedException {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(64L << 20), aims::add, retry -> {});
        long[] columns = new long[ZoomPatch.IN_FLIGHT + 1];
        for (int i = 0; i < columns.length; i++) columns[i] = CubeKey.column(i, 0);
        int seq = planned(patch, aims, columns[0]);
        patch.receivePlan(new CubePayloads.ZoomPlan(seq, 1, true, 200, 64, 550, 48, columns));
        long first = 0;
        for (int i = 0; i < columns.length - 1; i++) {
            long local = patch.store().acceptServerTile(columns[i], 1L, ZoomTileData.Status.READY, 4, 4, false, 0);
            assertTrue(local > 0);
            if (i == 0) first = local;
        }
        long last = columns[columns.length - 1];
        patch.decodeAsync(last, 1L, CubePayloads.ZoomTile.STATUS_READY,
                patch.generation(), System.nanoTime(), () -> ZoomTileData.empty(columns.length - 1, 0, 4, 4, ZoomTileData.Status.READY, 0L));
        awaitQueued(patch, 1);
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertEquals(1, patch.pendingDecodes());
        assertFalse(patch.retryScheduled(last));
        assertTrue(patch.store().meshed(columns[0], first, 4, emptyMesh(), 100, 1));
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertEquals(0, patch.pendingDecodes());
        assertEquals(1L, patch.store().heldServerRevision(last));
        patch.close();
    }

    @Test void aDecodeThatThrowsStillReleasesItsSlotAndSchedulesARetry() throws InterruptedException {
        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, r -> {});
        long col = CubeKey.column(9, 9);
        planned(patch, aims, col);
        patch.decodeAsync(col, 4L, CubePayloads.ZoomTile.STATUS_READY, patch.generation(),
                System.nanoTime(), () -> { throw new IllegalStateException("corrupt"); });
        awaitQueued(patch, 1);
        assertEquals(1, patch.pendingDecodes());
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        assertEquals(0, patch.pendingDecodes());
        assertTrue(patch.retryScheduled(col));
        assertEquals(4L, patch.retryTarget(col));
        patch.close();
    }

    @Test void fullViewportCoverageGatePreventsVisibleCircleAndShaderPackDefaultsOff() {
        assertEquals(96, ZoomPatch.RADIUS, "default plain-mode patch radius raised to 96");
        assertTrue(ZoomPatch.coversFullViewport(500.0, 0.08, 96), "halfViewportWidth=40 <= 96*0.9=86.4");
        assertFalse(ZoomPatch.coversFullViewport(500.0, 0.20, 96), "halfViewportWidth=100 > 96*0.9=86.4");

        List<CubePayloads.ZoomAim> aims = new ArrayList<>();
        ZoomPatch patch = new ZoomPatch(null, new ZoomMemory(4L << 20), aims::add, r -> {});
        assertFalse(patch.supportsShaderPack(), "shader-pack ZoomPatch defaults off for seamless Voxy Level-0 zoom");
        long col = CubeKey.column(12, 34);
        patch.receiveCaps(new CubePayloads.ZoomCaps(true, true, 64, 12, 1));

        // Moderate zoom (10x) at dist ~585 with radius 48: halfViewportWidth ~72.9 > 48*0.9=43.2 -> suppressed cleanly.
        patch.tick(true, EYE, LOOK, 10.0F, 0.0F, 64.0);
        int seq1 = aims.get(aims.size() - 1).sequence();
        patch.receivePlan(new CubePayloads.ZoomPlan(seq1, 1, true, 200, 64, 550, 48, new long[] {col}));
        assertTrue(patch.store().wanted().isEmpty(), "partial-screen circle plan must be rejected under fullScreenOnly");
        assertTrue(patch.info().contains("viewport wider than patch"), "got: " + patch.info());

        // Further ticks at the same zoom level must NOT loop re-sending ZoomAim.
        int aimsAfterSuppress = aims.size();
        for (int t = 0; t < 10; t++) patch.tick(true, EYE, LOOK, 10.0F, 0.0F, 64.0);
        assertEquals(aimsAfterSuppress, aims.size(), "must not re-aim in a loop while waiting for deeper zoom");

        // Zooming deeper (20x: halfViewportWidth ~36.4 <= 43.2) re-engages and accepts the plan.
        patch.tick(true, EYE, LOOK, 20.0F, 0.0F, 64.0);
        int seq2 = aims.get(aims.size() - 1).sequence();
        assertTrue(aims.get(aims.size() - 1).active());
        patch.receivePlan(new CubePayloads.ZoomPlan(seq2, 1, true, 200, 64, 550, 48, new long[] {col}));
        assertEquals(1, patch.store().wanted().size(), "full-screen zoom engages cleanly");

        // Zooming back out to 10x drops the active patch immediately so no circle ever appears.
        patch.tick(true, EYE, LOOK, 10.0F, 0.0F, 64.0);
        assertTrue(patch.store().wanted().isEmpty(), "zooming back out drops patch before circle becomes visible");

        // Explicit fullScreenOnly=false override allows the partial plan for debugging/tests.
        patch.setFullScreenOnly(false);
        patch.tick(true, EYE, LOOK, 10.0F, 0.0F, 64.0);
        int seq3 = aims.get(aims.size() - 1).sequence();
        patch.receivePlan(new CubePayloads.ZoomPlan(seq3, 1, true, 200, 64, 550, 48, new long[] {col}));
        assertEquals(1, patch.store().wanted().size());
        patch.close();
    }
}

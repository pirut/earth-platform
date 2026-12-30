package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Regression tests for {@link FarLooks} 14-bit look-id overflow protection and tint quantization. */
class FarLooksTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void quantizeTintPreservesBlackWhiteAndQuantizesToFiveBitsPerChannel() {
        assertEquals(0xFFFFFF, FarLooks.quantizeTint(0xFFFFFF));
        assertEquals(0x000000, FarLooks.quantizeTint(0x000000));
        // Nearby 8-bit tints in the same 5-bit bucket map to the exact same quantized value.
        int a = FarLooks.quantizeTint(0x7898B8);
        int b = FarLooks.quantizeTint(0x7F9FBF);
        assertEquals(a, b);
        assertNotEquals(a, FarLooks.quantizeTint(0x80A0C0));
    }

    @Test void lookCapacityMatchesFourteenBitMask() {
        assertEquals(16_384, FarLooks.MAX_IDS);
        assertEquals(FarMesher.VOXEL_LOOK_MASK + 1, FarLooks.MAX_IDS);
        assertTrue(FarLooks.QUANTIZE_THRESHOLD > 0 && FarLooks.QUANTIZE_THRESHOLD < FarLooks.MAX_IDS);
    }
    @Test void renderReadsDoNotWaitForWriterMonitorAndSeeIdsBeforeWriterUnlocks() throws Exception {
        FarLooks looks = new FarLooks();
        FarFaces.Face face = new FarFaces.Face(0, 0, 1, 1, 0xFF44AA33, 0);
        var executor = Executors.newSingleThreadExecutor();
        try {
            synchronized (looks) {
                var empty = executor.submit(() -> looks.read().count());
                assertEquals(0, empty.get(2, TimeUnit.SECONDS));
                int id = looks.id(Blocks.STONE.defaultBlockState(), Direction.UP, face, 0x123456, 0x654321, true);
                var read = executor.submit(() -> {
                    assertEquals(1, looks.count());
                    assertEquals(0, looks.rebinds());
                    assertEquals(0x123456, looks.copy(id, id + 1)[5]);
                    return looks.read();
                }).get(2, TimeUnit.SECONDS);
                assertEquals(id + 1, read.count());
                assertEquals(0x654321, read.copy(id, id + 1)[9]);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test void snapshotsKeepTheirBoundsAndBytesAcrossGrowthRebindAndReload() throws Exception {
        FarLooks looks = new FarLooks();
        BlockState stone = Blocks.STONE.defaultBlockState();
        FarFaces.Face original = new FarFaces.Face(0, 0, 1, 1, 0xFF44AA33, 0);
        looks.id(stone, Direction.UP, original, 0x123456, 0x654321, true);
        FarLooks.Read first = looks.read();
        int[] expected = first.copy(0, 1);
        for (int i = 1; i < 1030; i++) looks.id(stone, Direction.UP, original, i, 0xFFFFFF, true);
        assertEquals(1030, looks.read().count());
        assertEquals(1, first.count());
        assertThrows(IndexOutOfBoundsException.class, () -> first.copy(0, 2));
        var ids = new Object2IntOpenHashMap<BlockState>();
        ids.put(stone, 71);
        FarLooks.Read grown = looks.read();
        looks.rebind(ids);
        FarLooks.Read rebound = looks.read();
        assertEquals(grown.rebinds() + 1, rebound.rebinds());
        assertEquals(0, grown.copy(0, 1)[6]);
        assertEquals(71, rebound.copy(0, 1)[6]);

        // Seed the face cache so reload exercises the production rewrite without a GL atlas.
        FarFaces faces = new FarFaces();
        var cache = FarFaces.class.getDeclaredField("faces");
        cache.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<BlockState, FarFaces.Face[]> cached = (Map<BlockState, FarFaces.Face[]>) cache.get(faces);
        FarFaces.Face changed = new FarFaces.Face(.25F, .5F, .75F, 1, 0xFFABCDEF, 0, true, 8, 9, 0, 0xFF112233);
        FarFaces.Face[] sides = new FarFaces.Face[6];
        java.util.Arrays.fill(sides, changed);
        cached.put(stone, sides);
        looks.reload(faces);
        FarLooks.Read reloaded = looks.read();
        assertEquals(rebound.rebinds() + 1, reloaded.rebinds());
        int[] row = reloaded.copy(0, 1);
        assertEquals(Float.floatToIntBits(.25F), row[0]);
        assertEquals(0xABCDEF, row[4]);
        assertEquals(0x123456, row[5]); // Existing mesh tint keeps its id until remeshed.
        assertEquals(71, row[6]);
        assertEquals(0, row[7] & FarLooks.TEXTURED);
        assertEquals(8 | 9 << 16, row[8]);
        assertEquals(0x654321, row[9]);
        assertEquals(0xFF112233, row[10]);
        assertEquals(Float.floatToIntBits(0), rebound.copy(0, 1)[0]);
        assertArrayEquals(expected, first.copy(0, 1));
        int fresh = looks.id(stone, Direction.UP, changed, 0xABC123, 0xDEF456, true);
        assertEquals(1030, fresh);
        assertEquals(fresh + 1, looks.read().count());
        assertEquals(0xABC123, looks.read().copy(fresh, fresh + 1)[5]);
        looks.rebind(null);
        assertEquals(0, looks.read().copy(fresh, fresh + 1)[6]);
        assertEquals(71, reloaded.copy(0, 1)[6]);
    }

    @Test void renderReadsDoNotWaitForWriterMonitorAndSeeIdsBeforeWriterUnlocks() throws Exception {
        FarLooks looks = new FarLooks();
        FarFaces.Face face = new FarFaces.Face(0, 0, 1, 1, 0xFF44AA33, 0);
        var executor = Executors.newSingleThreadExecutor();
        try {
            synchronized (looks) {
                var empty = executor.submit(() -> looks.read().count());
                assertEquals(0, empty.get(2, TimeUnit.SECONDS));
                int id = looks.id(Blocks.STONE.defaultBlockState(), Direction.UP, face, 0x123456, 0x654321, true);
                var read = executor.submit(() -> {
                    assertEquals(1, looks.count());
                    assertEquals(0, looks.rebinds());
                    assertEquals(0x123456, looks.copy(id, id + 1)[5]);
                    return looks.read();
                }).get(2, TimeUnit.SECONDS);
                assertEquals(id + 1, read.count());
                assertEquals(0x654321, read.copy(id, id + 1)[9]);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test void snapshotsKeepTheirBoundsAndBytesAcrossGrowthRebindAndReload() throws Exception {
        FarLooks looks = new FarLooks();
        BlockState stone = Blocks.STONE.defaultBlockState();
        FarFaces.Face original = new FarFaces.Face(0, 0, 1, 1, 0xFF44AA33, 0);
        looks.id(stone, Direction.UP, original, 0x123456, 0x654321, true);
        FarLooks.Read first = looks.read();
        int[] expected = first.copy(0, 1);
        for (int i = 1; i < 1030; i++) looks.id(stone, Direction.UP, original, i, 0xFFFFFF, true);
        assertEquals(1030, looks.read().count());
        assertEquals(1, first.count());
        assertThrows(IndexOutOfBoundsException.class, () -> first.copy(0, 2));
        var ids = new Object2IntOpenHashMap<BlockState>();
        ids.put(stone, 71);
        FarLooks.Read grown = looks.read();
        looks.rebind(ids);
        FarLooks.Read rebound = looks.read();
        assertEquals(grown.rebinds() + 1, rebound.rebinds());
        assertEquals(0, grown.copy(0, 1)[6]);
        assertEquals(71, rebound.copy(0, 1)[6]);

        // Seed the face cache so reload exercises the production rewrite without a GL atlas.
        FarFaces faces = new FarFaces();
        var cache = FarFaces.class.getDeclaredField("faces");
        cache.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<BlockState, FarFaces.Face[]> cached = (Map<BlockState, FarFaces.Face[]>) cache.get(faces);
        FarFaces.Face changed = new FarFaces.Face(.25F, .5F, .75F, 1, 0xFFABCDEF, 0, true, 8, 9, 0, 0xFF112233);
        FarFaces.Face[] sides = new FarFaces.Face[6];
        java.util.Arrays.fill(sides, changed);
        cached.put(stone, sides);
        looks.reload(faces);
        FarLooks.Read reloaded = looks.read();
        assertEquals(rebound.rebinds() + 1, reloaded.rebinds());
        int[] row = reloaded.copy(0, 1);
        assertEquals(Float.floatToIntBits(.25F), row[0]);
        assertEquals(0xABCDEF, row[4]);
        assertEquals(0x123456, row[5]); // Existing mesh tint keeps its id until remeshed.
        assertEquals(71, row[6]);
        assertEquals(0, row[7] & FarLooks.TEXTURED);
        assertEquals(8 | 9 << 16, row[8]);
        assertEquals(0x654321, row[9]);
        assertEquals(0xFF112233, row[10]);
        assertEquals(Float.floatToIntBits(0), rebound.copy(0, 1)[0]);
        assertArrayEquals(expected, first.copy(0, 1));
        int fresh = looks.id(stone, Direction.UP, changed, 0xABC123, 0xDEF456, true);
        assertEquals(1030, fresh);
        assertEquals(fresh + 1, looks.read().count());
        assertEquals(0xABC123, looks.read().copy(fresh, fresh + 1)[5]);
        looks.rebind(null);
        assertEquals(0, looks.read().copy(fresh, fresh + 1)[6]);
        assertEquals(71, reloaded.copy(0, 1)[6]);
    }
}

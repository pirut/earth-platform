package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The benches size their workers as the game does, and their fingerprints cover everything a column holds. */
class BenchSupportTest {
    @Test
    void workerCountsFollowTheGameAtManyCoreCounts() {
        // cores, cube workers, far at work, far at once, stand-in workers
        int[][] expected = {
                {2, 2, 2, 38, 2}, {4, 2, 2, 38, 2}, {8, 6, 6, 42, 6}, {9, 5, 5, 41, 7}, {12, 8, 8, 44, 8},
                {16, 12, 12, 48, 12}, {24, 16, 20, 56, 20}, {32, 16, 20, 56, 20}, {64, 16, 20, 56, 20}};
        for (int[] row : expected) {
            int cores = row[0], busy = BenchSupport.farBusy(cores);
            assertArrayEquals(row, new int[] {cores, BenchSupport.cubeThreads(cores), busy, BenchSupport.farMost(busy),
                    BenchSupport.previewThreads(cores, busy)}, cores + " cores");
        }
    }

    @Test
    void workerCountsMatchTheServerOnThisMachine() throws Exception {
        int cores = Runtime.getRuntime().availableProcessors(), busy = BenchSupport.farBusy(cores);
        Class<?> server = io.earthplatform.minecraft.cubic.far.FarServer.class;
        for (var check : new Object[][] {{"WORKERS", busy}, {"MOST_WORKERS", BenchSupport.farMost(busy)},
                {"PREVIEW_WORKERS", BenchSupport.previewThreads(cores, busy)}}) {
            var field = server.getDeclaredField((String) check[0]);
            field.setAccessible(true);
            assertEquals(check[1], field.getInt(null), (String) check[0]);
        }
    }

    /** The cube formula is inline in ServerCubeWorld, so the copy is checked against its source. */
    @Test
    void cubeWorkerFormulaIsStillTheServersOwn() throws Exception {
        Path source = Path.of(System.getProperty("earthplatform.test.projectDirectory"),
                "src/main/java/io/earthplatform/minecraft/cubic/ServerCubeWorld.java");
        assertTrue(Files.readString(source).contains("int defaultThreads = cores <= 8 ? Math.max(2, cores - 2) : Math.clamp(cores - 4, 2, 16);"),
                "ServerCubeWorld sizes its cube workers differently now: update BenchSupport.cubeThreads");
    }

    @Test
    void farFingerprintCoversAllSixteenBitsOfADrop() throws Exception {
        FarColumn column = new FarColumn();
        String before = print(column);
        column.drops[7] = 0x0100; // the low byte is unchanged
        String after = print(column);
        assertNotEquals(before, after);
        column.drops[7] = 0x0200;
        assertNotEquals(after, print(column));
    }

    @Test
    void farFingerprintCoversAPacketsEdits() throws Exception {
        var game = BenchSupport.game(false);
        var ids = game.biomes().asHolderIdMap();
        var biome = ids.byIdOrThrow(0);
        var stone = java.util.List.of(new FarSurfacePacket.Run(16, Blocks.STONE.defaultBlockState()));
        var base = new FarSurfacePacket(3, 0, 16, new short[256], biome, java.util.Collections.nCopies(16, biome),
                java.util.Collections.nCopies(256, stone));
        FarColumn dirt = new FarColumn(), sand = new FarColumn();
        dirt.packet = base.withEdits(0, 1, java.util.List.of(new FarSurfacePacket.Edit(1, 2, 3, Blocks.DIRT.defaultBlockState())));
        sand.packet = base.withEdits(0, 1, java.util.List.of(new FarSurfacePacket.Edit(1, 2, 3, Blocks.SAND.defaultBlockState())));
        assertNotEquals(print(dirt, ids), print(sand, ids));
    }

    @Test
    void aSaveWhoseWriteFailsFailsTheRun(@TempDir Path folder) throws Exception {
        String message = lost(new CubeStorage(folder, 30_000_000_000L, file -> {
            throw new java.io.UncheckedIOException(new java.io.IOException("disk full"));
        }));
        assertTrue(message.contains("disk full"), message);
    }

    /** A folder stands where the region file should be: the storage drops edits there and does not list them as unsaved. */
    @Test
    void aSaveWithARegionThatCannotBeReadFailsTheRun(@TempDir Path folder) throws Exception {
        Files.createDirectory(folder.resolve("r.0.0.0.nbt"));
        String message = lost(new CubeStorage(folder));
        assertTrue(message.contains("Could not read region file"), message);
    }

    @Test
    void aSaveWithADamagedRegionFailsTheRun(@TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("r.0.0.0.nbt"), "not a region");
        String message = lost(new CubeStorage(folder));
        assertTrue(message.contains("set aside"), message);
    }

    /** Saves one cube as the bench does and returns why the run does not count. */
    private static String lost(CubeStorage storage) throws Exception {
        BenchSupport.game(false);
        BenchSupport.Save save = BenchSupport.Save.of(storage);
        storage.put(CubeKey.pack(0, 0, 0), new net.minecraft.nbt.CompoundTag());
        var failure = assertThrows(java.io.IOException.class, save::closeSaved);
        assertTrue(failure.getMessage().startsWith("The save is incomplete"), failure.getMessage());
        return failure.getMessage();
    }

    private static String print(FarColumn column) throws Exception {
        return print(column, null);
    }

    private static String print(FarColumn column, IdMap<Holder<Biome>> biomeIds) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        BenchSupport.fingerprint(digest, column, biomeIds);
        return HexFormat.of().formatHex(digest.digest());
    }
}

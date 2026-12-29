package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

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

    private static String print(FarColumn column) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        BenchSupport.fingerprint(digest, column);
        return HexFormat.of().formatHex(digest.digest());
    }
}

package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The far columns kept in memory: what they are counted as, and that none made before a change comes in after it. */
class FarServerCacheTest {
    private static IdMap<Holder<Biome>> ids;
    private static final List<FarColumn> COLUMNS = new ArrayList<>();

    @BeforeAll static void columns() {
        ids = SurfacePacketFixtures.biomes().asHolderIdMap();
        var country = new SurfacePacketFixtures.Country(0);
        for (int level = 3; level <= 8; level++) for (int x = 0; x < 2; x++) {
            FarColumn runs = new FarColumn();
            country.farColumnCompact(level, x, 0, runs);
            COLUMNS.add(runs);
            COLUMNS.add(country.column(level, x, 0, false));
        }
        for (int i = 0; i < COLUMNS.size(); i++) assertEquals(i % 2 == 0, entry(0, i).packet != null, "runs and sections in turn, " + i);
    }

    /** A column not encoded yet, of runs or of sections in turn. */
    private static FarServer.Entry entry(long key, int seed) {
        FarColumn column = COLUMNS.get(Math.floorMod(seed, COLUMNS.size()));
        return column.packet != null
                ? FarServer.Entry.ofPacket(key, column.bottom, column.drops, column.depths, column.packet, false)
                : FarServer.Entry.ofSections(key, column.bottom, column.drops, column.depths, column.sections.stream().map(FarServerCacheTest::own).toArray(LevelChunkSection[]::new), false);
    }

    /** A section belongs to one column: two of them must not be encoded at once. */
    private static LevelChunkSection own(LevelChunkSection section) {
        return section == null ? null : new LevelChunkSection(section.getStates().copy(), ((PalettedContainer<Holder<Biome>>) section.getBiomes()).copy());
    }

    private static void encode(FarServer.Recent cache, FarServer.Entry entry) {
        entry.wire(ids);
        cache.recharge(entry);
    }

    /** The running total is what the columns held are charged, and that is their size as they are now. */
    private static long check(FarServer.Recent cache, String when) {
        long[] sums = cache.audit();
        assertEquals(sums[1], sums[0], "running total against charges, " + when);
        assertEquals(sums[2], sums[0], "running total against sizes now, " + when);
        return sums[0];
    }

    @Test void theTotalIsTheSumOfTheChargesThroughEncodeReplaceRemoveAndClear() {
        var cache = new FarServer.Recent(1L << 30);
        List<FarServer.Entry> held = new ArrayList<>();
        for (int i = 0; i < 96; i++) {
            long key = Far.key(3, i, 0);
            held.add(entry(key, i));
            cache.put(key, held.get(i), 0);
        }
        long estimated = check(cache, "after put");
        for (int i = 0; i < 48; i++) encode(cache, held.get(i));
        assertNotEquals(estimated, check(cache, "after encode"), "precondition: encoding changes a column's size");
        cache.put(held.get(3).key, held.get(3), 0);
        check(cache, "after putting the same column again");
        for (int i = 0; i < 24; i++) cache.put(Far.key(3, i, 0), entry(Far.key(3, i, 0), i + 7), 0);
        check(cache, "after replace");
        long before = check(cache, "before a replaced column is encoded");
        encode(cache, held.get(50));
        encode(cache, held.get(0));
        FarServer.Entry replaced = entry(Far.key(3, 60, 0), 1);
        cache.put(replaced.key, replaced, 0);
        cache.put(replaced.key, entry(replaced.key, 2), 0);
        before = check(cache, "after replace");
        encode(cache, replaced);
        assertEquals(before, check(cache, "after a column no longer held was encoded"));
        for (int i = 0; i < 96; i += 2) cache.remove(Far.key(3, i, 0));
        check(cache, "after remove");
        assertEquals(48, cache.size());
        cache.clear();
        assertEquals(0, check(cache, "after clear"));
        assertEquals(0, cache.size());
    }

    @Test void aLongSessionNeitherOutgrowsItsLimitNorShrinksBelowIt() {
        long limit = 16 * 200_000;
        var cache = new FarServer.Recent(limit);
        int largest = 0;
        for (int i = 0; i < 20_000; i++) {
            FarServer.Entry entry = entry(Far.key(3, i, 1), i);
            cache.put(entry.key, entry, 0);
            encode(cache, entry);
            largest = Math.max(largest, entry.size());
        }
        long total = check(cache, "after 20,000 columns");
        assertTrue(total <= limit, "held " + total + " of " + limit);
        assertTrue(total >= limit - 16L * 2 * largest, "held only " + total + " of " + limit);
    }

    @Test void anEvictedColumnNoLongerCountsWhenItIsEncoded() {
        var cache = new FarServer.Recent(1);
        // One stripe: with room for nothing each keeps its newest column.
        FarServer.Entry first = entry(Far.key(3, 0, 0), 0);
        cache.put(first.key, first, 0);
        assertSame(first, cache.get(first.key));
        for (int i = 1; i < 400; i++) cache.put(Far.key(3, i, 0), entry(Far.key(3, i, 0), i), 0);
        assertNull(cache.get(first.key));
        assertEquals(16, cache.size());
        long before = check(cache, "after evict");
        encode(cache, first);
        assertEquals(before, check(cache, "after an evicted column was encoded"));
    }

    @Test void theTotalHoldsWithManyThreads() throws Exception {
        var cache = new FarServer.Recent(16 * 150_000);
        int threads = 8, keys = 700;
        ExecutorService pool = Executors.newFixedThreadPool(threads + 1);
        AtomicBoolean done = new AtomicBoolean();
        try {
            Future<Integer> watcher = pool.submit(() -> {
                int looks = 0;
                do {
                    long[] sums = cache.audit();
                    assertEquals(sums[1], sums[0], "running total against charges while in use");
                    looks++;
                    Thread.sleep(1);
                } while (!done.get());
                return looks;
            });
            List<Future<?>> work = new ArrayList<>();
            var shared = new java.util.concurrent.atomic.AtomicReferenceArray<FarServer.Entry>(keys);
            for (int t = 0; t < threads; t++) {
                Random random = new Random(t);
                work.add(pool.submit(() -> {
                    for (int i = 0; i < 4_000; i++) {
                        int at = random.nextInt(keys), what = random.nextInt(100);
                        long key = Far.key(3, at, 0);
                        if (what < 45) {
                            long epoch = cache.epoch(key);
                            FarServer.Entry made = entry(key, random.nextInt(1000));
                            shared.set(at, made);
                            cache.put(key, made, epoch);
                        } else if (what < 85) {
                            FarServer.Entry made = shared.get(at);
                            if (made != null) encode(cache, made);
                        } else if (what < 95) cache.get(key);
                        else if (what < 99) cache.remove(key);
                        else if (random.nextInt(20) == 0) cache.clear();
                        else cache.shed();
                    }
                }));
            }
            for (Future<?> each : work) each.get(120, TimeUnit.SECONDS);
            done.set(true);
            assertTrue(watcher.get(10, TimeUnit.SECONDS) > 0);
            long total = check(cache, "once all threads are done");
            assertTrue(total > 0 && total <= 16 * 150_000, "held " + total);
            cache.clear();
            assertEquals(0, check(cache, "after clear"));
        } finally {
            done.set(true);
            pool.shutdownNow();
        }
    }

    /** Runs {@link #during} once, between reading the ground and finishing the column. */
    private static final class Changing extends SurfacePacketFixtures.Country {
        volatile Runnable during;
        Changing() { super(0); }
        @Override public void farColumnCompact(int level, int columnX, int columnZ, FarColumn out) {
            super.farColumnCompact(level, columnX, columnZ, out);
            Runnable now = during;
            during = null;
            if (now != null) now.run();
        }
    }

    private static void settle(FarServer server) throws Exception {
        var field = FarServer.class.getDeclaredField("summarizer");
        field.setAccessible(true);
        ((ExecutorService) field.get(server)).submit(() -> {}).get(10, TimeUnit.SECONDS);
    }

    private static FarServer open(Path world, Changing generator) throws Exception {
        var biomes = SurfacePacketFixtures.biomes();
        // Nothing saved before to read: that scan has a thread of its own, which could still write as the folder is deleted.
        new FarBuilds(world.resolve("builds")).markScanned();
        return new FarServer(generator, new CubeStorage(world.resolve("cubes")), new CubeCodec(biomes), biomes);
    }

    @Test void aColumnWhoseGroundChangesWhileItIsMadeDoesNotEnterTheCache(@TempDir Path world) throws Exception {
        Changing generator = new Changing();
        FarServer server = open(world, generator);
        try {
            settle(server);
            for (int level : new int[]{Far.FINEST_LEVEL, 2, Far.EDIT_LEVELS}) {
                long key = Far.key(level, 0, 0);
                generator.during = () -> server.edited(0, 0);
                FarServer.Entry stale = server.make(key, true, false);
                assertFalse(server.cache.containsKey(key), "made before the edit, level " + level);
                FarServer.Entry fresh = server.make(key, true, false);
                assertSame(fresh, server.cache.get(key), "made after it, level " + level);
                assertTrue(stale != fresh);
            }
            long key = Far.key(3, 5, 5);
            generator.during = () -> server.edited(0, 0);
            server.make(key, true, false);
            assertTrue(server.cache.containsKey(key), "an edit elsewhere takes nothing from it");
            check(server.cache, "after stale columns were turned away");
        } finally { server.close(); }
    }

    @Test void columnsMadeBeforeSavesWereLostAreGoneAndDoNotComeBack(@TempDir Path world) throws Exception {
        Changing generator = new Changing();
        FarServer server = open(world, generator);
        try {
            settle(server);
            long held = Far.key(3, 1, 1), making = Far.key(3, 2, 2);
            server.make(held, true, false);
            generator.during = server::savesLost;
            server.make(making, true, false);
            assertFalse(server.cache.containsKey(held));
            assertFalse(server.cache.containsKey(making));
            assertEquals(0, check(server.cache, "after the saves were lost"));
        } finally { server.close(); }
    }

    @Test void encodingAColumnToSendItCorrectsWhatItCountsAs(@TempDir Path world) throws Exception {
        FarServer server = open(world, new Changing());
        try {
            settle(server);
            FarServer.Entry entry = server.make(Far.key(5, 0, 0), true, false);
            long before = check(server.cache, "as made");
            int wire = server.wire(entry).size();
            assertEquals(entry.size(), check(server.cache, "once encoded"));
            assertTrue(entry.size() >= before + wire - 1024, "both forms are held, and counted");
        } finally { server.close(); }
    }

    @Test void aColumnForARemotePlayerIsEncodedByTheWorkerThatMakesIt(@TempDir Path world) throws Exception {
        FarServer server = open(world, new Changing());
        try {
            settle(server);
            FarServer.Entry local = server.make(Far.key(5, 0, 0), true, false), remote = server.make(Far.key(5, 1, 0), true, true);
            assertFalse(local.encoded(), "nobody needs its bytes");
            assertTrue(remote.encoded());
            check(server.cache, "with one of each");
            assertSame(local, server.make(local.key, true, true));
            assertTrue(local.encoded(), "one already made is encoded when a remote player comes to want it");
            check(server.cache, "with both encoded");
        } finally { server.close(); }
    }

    @Test void encodingForTheDiskKeepsNothingAndGivesTheSameBytes() {
        for (int i = 0; i < COLUMNS.size(); i++) {
            FarServer.Entry disk = entry(Far.key(3, i, 0), i), sent = entry(Far.key(3, i, 0), i);
            int before = disk.size();
            byte[] stored = FarServer.stored(disk.encode(ids));
            assertFalse(disk.encoded());
            assertEquals(before, disk.size());
            assertArrayEquals(FarServer.stored(sent.wire(ids)), stored, "column " + i);
            assertArrayEquals(stored, FarServer.stored(disk.encode(ids)), "again, column " + i);
        }
    }

    /** A column read from disk for a local player drops its bytes; a remote player's are encoded from it again. */
    @Test void aColumnReadFromDiskEncodesAgainToTheSameBytes() throws Exception {
        for (int i = 0; i < COLUMNS.size(); i++) {
            var wire = entry(Far.key(3, i, 0), i).wire(ids);
            FarSurfacePacket packet = wire.compact() ? FarSurfacePacket.decode(wire.packet(), ids) : null;
            LevelChunkSection[] sections = null;
            if (packet == null) {
                sections = new LevelChunkSection[wire.sections().size()];
                for (int s = 0; s < sections.length; s++) if (wire.sections().get(s).length > 0)
                    sections[s] = CubeCodec.readSection(wire.sections().get(s), SurfacePacketFixtures.biomes());
            }
            FarServer.Entry back = FarServer.Entry.fromWire(wire, packet, sections, false);
            assertFalse(back.encoded());
            assertArrayEquals(FarServer.stored(wire), FarServer.stored(back.wire(ids)), "column " + i);
            assertTrue(FarServer.Entry.fromWire(wire, null, null, false).encoded(), "its only form is kept");
        }
    }

    @Test void aColumnOfRunsCountsItsLongsAndOffsets() {
        FarColumn column = COLUMNS.get(0);
        FarServer.Entry entry = entry(Far.key(3, 0, 0), 0);
        int arrays = column.packet.rawRuns().length * 8 + 257 * 4 + 2 * 256 * 2 + (column.depths == null ? 0 : 256);
        assertTrue(entry.size() >= arrays && entry.size() <= arrays + 512, entry.size() + " for " + arrays + " bytes of arrays");
    }
}

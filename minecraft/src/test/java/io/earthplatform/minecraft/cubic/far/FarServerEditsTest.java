package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Recovery of saved builds must preserve later live edits, including demolition. */
class FarServerEditsTest {
    private static Registry<Biome> biomes;
    private static Holder<Biome> forest;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> registry.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        biomes = registry.freeze();
        forest = biomes.getHolderOrThrow(Biomes.FOREST);
    }

    private static final int GROUND = 63;

    /** Flat grass up to {@link #GROUND} beneath the saved builds. */
    private record Forest(String mode) implements CubeGenerator {
        @Override public String id() { return "forest-test"; }
        @Override public LevelChunkSection generate(int cubeX, int cubeY, int cubeZ) { return section(); }
        @Override public int surfaceY(int x, int z) { return GROUND; }
        @Override public int seaLevel() { return 0; }
        @Override public String farFingerprint() { return mode; }
        @Override public void farColumn(int level, int columnX, int columnZ, FarColumn out) {
            int voxel = 1 << level, groundTop = Math.floorDiv(GROUND + 1, voxel) - 1;
            out.bottom = 0;
            for (int sy = 0; sy <= groundTop >> 4; sy++) out.sections.add(section());
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) for (int y = 0; y <= groundTop; y++)
                out.sections.get(y >> 4).setBlockState(x, y & 15, z, y == groundTop ? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.DIRT.defaultBlockState(), false);
            for (LevelChunkSection section : out.sections) section.recalcBlockCounts();
        }
    }

    private static LevelChunkSection section() {
        return new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES),
                new PalettedContainer<>(biomes.asHolderIdMap(), forest, PalettedContainer.Strategy.SECTION_BIOMES));
    }

    private static LocalPipe.FarColumn generate(FarServer server, long key) throws Exception {
        var make = FarServer.class.getDeclaredMethod("make", long.class, boolean.class);
        make.setAccessible(true);
        var entry = make.invoke(server, key, false);
        var local = entry.getClass().getDeclaredMethod("toLocal", io.earthplatform.minecraft.cubic.net.CubePayloads.FarAsOf.class);
        local.setAccessible(true);
        return (LocalPipe.FarColumn) local.invoke(entry, (Object) null);
    }

    private static void settle(FarServer server) throws Exception {
        var field = FarServer.class.getDeclaredField("summarizer");
        field.setAccessible(true);
        ((java.util.concurrent.ExecutorService) field.get(server)).submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test void undergroundEditsStayOutOfSurfaceWorkButHighBuildsSurvive(@TempDir Path world) throws Exception {
        var registry = SurfacePacketFixtures.biomes();
        var storage = new CubeStorage(world.resolve("cubes"));
        var codec = new CubeCodec(registry);
        var server = new FarServer(new SurfacePacketFixtures.Country(5), storage, codec, registry);
        long key = Far.key(0, 0, 0);
        try {
            settle(server);
            var cube = new LevelChunkSection(registry);
            cube.setBlockState(2, 7, 4, Blocks.GOLD_BLOCK.defaultBlockState(), false);
            var deep = codec.writeGenerated(0, -12000, 0, cube, java.util.List.of());
            deep.remove(CubeCodec.UNTOUCHED);
            storage.put(CubeKey.pack(0, -12000, 0), deep);
            var ground = generate(server, key);
            assertTrue(ground.packet() != null);
            int y = ground.bottom() + Far.MAX_SECTIONS - 1;
            var tower = codec.writeGenerated(0, y, 0, cube, java.util.List.of());
            tower.remove(CubeCodec.UNTOUCHED);
            storage.put(CubeKey.pack(0, y, 0), tower);
            var built = generate(server, key);
            assertEquals(Far.MAX_SECTIONS, built.sections().length);
            assertTrue(built.sections()[Far.MAX_SECTIONS - 1].getBlockState(2, 7, 4).is(Blocks.GOLD_BLOCK));
            assertTrue(built.sections()[0] != null && !built.sections()[0].hasOnlyAir());
        } finally {
            server.close();
            storage.close();
        }
    }

    /** A solid 16-cube at height 144: large enough to fill one coarse voxel's eighth-volume threshold. */
    private static LevelChunkSection solid(BlockState state) {
        LevelChunkSection cube = section();
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
            cube.setBlockState(x, y, z, state, false);
        cube.recalcBlockCounts();
        return cube;
    }

    private static boolean contains(LocalPipe.FarColumn column, BlockState state) {
        for (LevelChunkSection section : column.sections()) {
            if (section == null) continue;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                if (section.getBlockState(x, y, z) == state) return true;
        }
        return false;
    }

    private static void save(CubeStorage storage, CubeCodec codec, long key, LevelChunkSection cube) throws Exception {
        var tag = codec.writeGenerated(CubeKey.x(key), CubeKey.y(key), CubeKey.z(key), cube, java.util.List.of());
        tag.remove(CubeCodec.UNTOUCHED);
        storage.put(key, tag);
    }

    private static void scanOldSaves(FarServer server) throws Exception {
        var method = FarServer.class.getDeclaredMethod("scanOldSaves");
        method.setAccessible(true);
        method.invoke(server);
    }

    @Test void oldSaveScanKeepsAnUnchangedBuildAfterReopening(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3), coarse = Far.key(5, -1, 0);
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, cubeKey, solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        storage.close();
        // Invoke migration directly, so this test need not race its constructor-started thread.
        new FarBuilds(world.resolve("builds")).markScanned();
        storage = new CubeStorage(world.resolve("cubes"));
        FarServer server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            scanOldSaves(server);
            assertTrue(contains(generate(server, coarse), Blocks.GOLD_BLOCK.defaultBlockState()), "migration still records unchanged saved builds");
        } finally { server.close(); storage.close(); }
        storage = new CubeStorage(world.resolve("cubes"));
        server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            assertTrue(contains(generate(server, coarse), Blocks.GOLD_BLOCK.defaultBlockState()), "migrated summary survives reopening");
        } finally { server.close(); storage.close(); }
    }

    @Test void oldSaveScanCannotResurrectADemolishedBuildAfterReopening(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3), coarse = Far.key(5, -1, 0), fine = Far.key(0, -2, 3);
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, cubeKey, solid(Blocks.STONE.defaultBlockState()));
        storage.close();
        // Drive the real scanner explicitly so its old snapshot can be paused without sleeps.
        new FarBuilds(world.resolve("builds")).markScanned();
        var reading = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
        CubeGenerator generator = new CubeGenerator() {
            final Forest forest = new Forest("");
            @Override public String id() { return forest.id(); }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) { forest.farColumn(level, x, z, out); }
            @Override public int surfaceY(int x, int z) {
                if (first.compareAndSet(true, false)) {
                    reading.countDown();
                    try { assertTrue(resume.await(10, java.util.concurrent.TimeUnit.SECONDS), "scanner released"); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
                }
                return GROUND;
            }
        };
        storage = new CubeStorage(world.resolve("cubes"));
        FarServer server = new FarServer(generator, storage, codec, biomes);
        var scanner = java.util.concurrent.Executors.newSingleThreadExecutor();
        FarServer scanningServer = server;
        try {
            var scan = scanner.submit(() -> {
                scanOldSaves(scanningServer);
                return null;
            });
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS), "scanner captured the old build");
            LevelChunkSection empty = section();
            save(storage, codec, cubeKey, empty);
            server.edited(CubeKey.x(cubeKey), CubeKey.z(cubeKey));
            server.summarize(cubeKey, empty.getStates().copy());
            settle(server);
            resume.countDown();
            scan.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(contains(generate(server, coarse), Blocks.STONE.defaultBlockState()), "old snapshot must not restore the coarse build");
            assertFalse(contains(generate(server, fine), Blocks.STONE.defaultBlockState()));
        } finally {
            resume.countDown();
            scanner.shutdownNow();
            assertTrue(scanner.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
            server.close();
            storage.close();
        }
        storage = new CubeStorage(world.resolve("cubes"));
        server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            assertFalse(contains(generate(server, coarse), Blocks.STONE.defaultBlockState()), "demolition survives saving and reopening");
            assertFalse(contains(generate(server, fine), Blocks.STONE.defaultBlockState()));
            assertEquals(0, new FarBuilds(world.resolve("builds")).in(-2, -2, 3, 3).size());
        } finally { server.close(); storage.close(); }
    }

    private static final int POOL = 62, BED = POOL - 8;

    /** Water eight blocks deep everywhere, unless told otherwise. */
    private static class Pool extends io.earthplatform.minecraft.cubic.gen.SurfaceGenerator {
        private static final BlockState SAND = Blocks.SAND.defaultBlockState();
        static int dry() { return DRY; }
        private final int bed, water;
        Pool() { this(BED, POOL); }
        Pool(int bed, int water) { super(1, SurfacePacketFixtures.biomes(), net.minecraft.util.RandomSource.create(1)); this.bed = bed; this.water = water; }
        @Override protected void ground(int x, int z, int[] out) { out[0] = bed; out[1] = water; }
        @Override protected Surface surface(int x, int z, int h, int w, int slope) {
            return new Surface(SurfacePacketFixtures.biomes().getHolderOrThrow(Biomes.OCEAN), SAND, SAND, 0, 0, 0, 0, 0, false);
        }
        @Override public String id() { return "pool-test"; }
        @Override public int seaLevel() { return POOL; }
        @Override protected int shoreLevel() { return POOL; }
        @Override protected boolean emeralds(int maxGround) { return false; }
    }

    private static LevelChunkSection pool(int cubeY, int bed, int water) {
        LevelChunkSection cube = section();
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int at = cubeY * 16 + y;
            cube.setBlockState(x, y, z, (at <= bed ? Blocks.SAND : at <= water ? Blocks.WATER : Blocks.AIR).defaultBlockState(), false);
        }
        cube.recalcBlockCounts();
        return cube;
    }

    /** The depth a far column says its water has (see {@link FarColumn#depths}) is taken back where a pool was filled in, dug deeper or built over. */
    @Test void theDepthOfWaterIsTakenBackWhereItWasFilledInOrDugOut(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        FarServer server = new FarServer(new Pool(), storage, codec, biomes);
        try {
            server.settle();
            // The lower five blocks filled in; dug into the cube below, which is saved too; filled to the top; and saved with no change but a lamp under water, which the coarsest level does not see.
            save(storage, codec, CubeKey.pack(0, 3, 0), pool(3, BED + 5, POOL));
            save(storage, codec, CubeKey.pack(1, 3, 0), pool(3, 0, POOL));
            save(storage, codec, CubeKey.pack(1, 2, 0), pool(2, 40, POOL));
            save(storage, codec, CubeKey.pack(0, 3, 1), pool(3, POOL, POOL));
            LevelChunkSection lit = pool(3, BED, POOL);
            lit.setBlockState(5, 10, 5, Blocks.SEA_LANTERN.defaultBlockState(), false);
            save(storage, codec, CubeKey.pack(1, 3, 1), lit);
            for (int level = 1; level <= Far.EDIT_LEVELS; level++) {
                byte[] depths = generate(server, Far.key(level, 0, 0)).depths();
                int cube = 16 >> level;
                for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    boolean lamp = level < 4 && x == 16 + 5 >> level && z == 16 + 5 >> level;
                    int expected = lamp || x < 2 * cube && z < cube || x < cube && z < 2 * cube ? 0 : 8;
                    assertEquals(expected, depths[z << 4 | x], "level " + level + ", voxel column " + x + ", " + z);
                }
            }
            // Coarser, builds stand on the ground as their summaries say.
            FarColumn coarse = new FarColumn();
            new Pool().farColumn(6, 0, 0, coarse);
            var builds = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<FarBuilds.Summary>();
            for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) for (int y = 3; y < 9; y++) {
                byte[] tops = new byte[256];
                java.util.Arrays.fill(tops, (byte) 15);
                builds.put(CubeKey.pack(x, y, z), new FarBuilds.Summary(tops, 0, Blocks.BRICKS.defaultBlockState()));
            }
            assertEquals(8, coarse.depths[0]);
            assertTrue(FarBuilds.fold(6, 0, 0, builds, coarse, (column, index) -> {
                while (column.sections.size() <= index) column.sections.add(section());
                return column.sections.get(index);
            }) > 0);
            assertEquals(0, coarse.depths[0]);
            assertEquals(8, coarse.depths[1]);
        } finally { server.close(); storage.close(); }
    }

    /** What was changed in a saved cube; null for what is as it was made. */
    private interface Stack { net.minecraft.world.level.block.Block at(int x, int y, int z); }

    /** The depths of the far columns over cube 0, 0 at levels 1 to 4, with the cubes of that one column saved from {@code low} to {@code high} as told. */
    private static byte[][] depths(Path world, CubeGenerator generator, int low, int high, Stack stack) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        FarServer server = new FarServer(generator, storage, codec, biomes);
        try {
            server.settle();
            // The lowest first: the order they are saved in does not matter.
            for (int y = low; y <= high; y++) {
                LevelChunkSection cube = section(), made = generator.generate(0, y, 0);
                for (int i = 0; i < 4096; i++) {
                    Block changed = stack.at(i & 15, y * 16 + (i >> 8), i >> 4 & 15);
                    cube.setBlockState(i & 15, i >> 8, i >> 4 & 15, changed == null ? made.getBlockState(i & 15, i >> 8, i >> 4 & 15) : changed.defaultBlockState(), false);
                }
                save(storage, codec, CubeKey.pack(0, y, 0), cube);
            }
            byte[][] depths = new byte[Far.EDIT_LEVELS + 1][];
            for (int level = 1; level <= Far.EDIT_LEVELS; level++) depths[level] = generate(server, Far.key(level, 0, 0)).depths();
            return depths;
        } finally { server.close(); storage.close(); }
    }

    /** The depths as the generator makes them, at levels 1 to 4. */
    private static byte[][] made(CubeGenerator generator) {
        byte[][] depths = new byte[Far.EDIT_LEVELS + 1][];
        for (int level = 1; level <= Far.EDIT_LEVELS; level++) {
            FarColumn column = new FarColumn();
            generator.farColumn(level, 0, 0, column);
            depths[level] = column.depths;
        }
        return depths;
    }

    /** That the saved cubes are {@code deep} blocks deep, and all round them is as it was. */
    private static void everywhere(int deep, Path world, CubeGenerator generator, int low, int high, Stack stack) throws Exception {
        byte[][] made = made(generator), depths = depths(world, generator, low, high, stack);
        for (int level = 1; level <= Far.EDIT_LEVELS; level++) for (int cell = 0; cell < 256; cell++) {
            boolean saved = (cell & 15) < 16 >> level && cell >> 4 < 16 >> level;
            assertEquals(saved ? deep : made[level] == null ? 0 : made[level][cell] & 0xFF, depths[level] == null ? 0 : depths[level][cell] & 0xFF, "level " + level + ", voxel column " + cell);
        }
    }

    private static Block sea(int y, int bed, int water) { return y <= bed ? Blocks.SAND : y <= water ? Blocks.WATER : Blocks.AIR; }

    /** Water changed in any way in saved cubes has no depth any more, and the client goes by its voxels there; all round it nothing changes. */
    @Test void waterAPlayerChangedHasNoDepth(@TempDir Path world) throws Exception {
        everywhere(0, world.resolve("lowered"), new Pool(), 3, 3, (x, y, z) -> sea(y, BED, POOL - 4));
        everywhere(0, world.resolve("drained"), new Pool(), 3, 3, (x, y, z) -> sea(y, BED, BED));
        everywhere(0, world.resolve("drained in part"), new Pool(), 3, 3, (x, y, z) -> x % 4 < 3 ? sea(y, BED, BED) : null);
        // By one block, in the cube the water is in and into the next one up.
        everywhere(0, world.resolve("raised"), new Pool(), 3, 3, (x, y, z) -> sea(y, BED, POOL + 1));
        everywhere(0, world.resolve("raised far"), new Pool(), 3, 4, (x, y, z) -> sea(y, BED, POOL + 5));
        everywhere(0, world.resolve("raised over the cube's border"), new Pool(POOL - 7, POOL + 1), 3, 4, (x, y, z) -> sea(y, POOL - 7, POOL + 2));
        everywhere(0, world.resolve("bed raised"), new Pool(POOL - 30, POOL), 1, 3, (x, y, z) -> sea(y, POOL - 2, POOL));
        everywhere(0, world.resolve("bed raised under a bridge"), new Pool(POOL - 30, POOL), 1, 4, (x, y, z) -> y == POOL + 3 ? Blocks.STONE_BRICKS : sea(y, POOL - 2, POOL));
        everywhere(0, world.resolve("filled"), new Pool(), 3, 3, (x, y, z) -> sea(y, POOL, POOL));
        everywhere(0, world.resolve("dug"), new Pool(), 2, 3, (x, y, z) -> sea(y, 40, POOL));
        // Dug down to the cube's border, with the cube below as it was made.
        everywhere(0, world.resolve("dug to the border"), new Pool(56, POOL), 3, 3, (x, y, z) -> sea(y, 47, POOL));
        for (int deep : new int[] {255, 400}) everywhere(0, world.resolve("reef" + deep), new Pool(POOL - deep, POOL), 3, 3, (x, y, z) -> y <= POOL - 4 ? Blocks.SAND : null);
    }

    @Test void waterBuiltInHasNoDepth(@TempDir Path world) throws Exception {
        Pool deep = new Pool(POOL - 14, POOL);
        everywhere(0, world.resolve("dock"), deep, 2, 3, (x, y, z) -> y == POOL ? Blocks.OAK_PLANKS : null);
        // A ship ten blocks deep in the water, the piles of a bridge, and two layers of ice.
        everywhere(0, world.resolve("hull"), deep, 2, 4, (x, y, z) -> y > POOL - 10 && y <= POOL + 4 ? Blocks.OAK_PLANKS : null);
        everywhere(0, world.resolve("piles"), deep, 2, 4, (x, y, z) -> y == POOL + 3 || y <= POOL + 3 && (x % 4 == 1 || x % 4 == 2) ? Blocks.STONE_BRICKS : null);
        everywhere(0, world.resolve("ice"), deep, 2, 3, (x, y, z) -> y == POOL || y == POOL - 1 ? Blocks.ICE : null);
        // What stands clear of the water changes nothing about it.
        everywhere(14, world.resolve("bridge"), deep, 2, 4, (x, y, z) -> y == POOL + 3 ? Blocks.STONE : null);
    }

    /** One changed place among a voxel column's sixteen is enough. */
    @Test void aShaftInPartOfAVoxelColumnTakesItsDepthBack(@TempDir Path world) throws Exception {
        byte[][] depths = depths(world, new Pool(), -14, 3, (x, y, z) -> x >= 4 && x < 8 && z >= 4 && z < 8 ? sea(y, -200, POOL) : sea(y, BED, POOL));
        for (int level = 1; level <= 4; level++) for (int cell = 0; cell < 256; cell++) {
            int step = 1 << level, x = (cell & 15) * step, z = (cell >> 4) * step;
            boolean shaft = x < 8 && x + step > 4 && z < 8 && z + step > 4;
            assertEquals(shaft ? 0 : 8, depths[level][cell] & 0xFF, "level " + level + ", voxel column " + cell);
        }
    }

    /** Where the generator has dry land, or ice, or does not say, no depth is made up: none is sent at all. */
    @Test void depthsTheGeneratorDoesNotSayStayUnsaid(@TempDir Path world) throws Exception {
        int dry = Pool.dry();
        Pool silent = new Pool() {
            @Override public void farColumn(int level, int x, int z, FarColumn out) { super.farColumn(level, x, z, out); out.depths = null; }
            @Override public void farColumnCompact(int level, int x, int z, FarColumn out) { super.farColumnCompact(level, x, z, out); out.depths = null; }
        };
        Pool frozen = new Pool() {
            @Override protected Surface surface(int x, int z, int h, int w, int slope) {
                return new Surface(SurfacePacketFixtures.biomes().getHolderOrThrow(Biomes.SNOWY_PLAINS), Pool.SAND, Pool.SAND, 0, 0, 0, 0, 0, false);
            }
        };
        none(depths(world.resolve("silent"), silent, 3, 3, (x, y, z) -> y == BED + 1 ? Blocks.SAND : null));
        none(depths(world.resolve("pool"), new Pool(POOL, dry), 3, 3, (x, y, z) -> sea(y, POOL - 4, POOL)));
        none(depths(world.resolve("edge"), new Pool(64, dry), 3, 4, (x, y, z) -> sea(y, 58, 62)));
        none(depths(world.resolve("frozen"), frozen, 3, 3, (x, y, z) -> null));
        none(depths(world.resolve("opened"), frozen, 3, 3, (x, y, z) -> y == POOL ? Blocks.WATER : null));
    }

    private static void none(byte[][] depths) { for (byte[] none : depths) org.junit.jupiter.api.Assertions.assertNull(none); }

    /** Water pouring in from beside stands over a column's own and is counted in its depth; a cube saved there as it was made does not take it back. */
    @Test void waterPouredOverAStepKeepsItsDepth(@TempDir Path world) throws Exception {
        Pool steps = new Pool() { @Override protected void ground(int x, int z, int[] out) { out[0] = BED; out[1] = x < 8 ? POOL : POOL + 20; } };
        FarColumn column = new FarColumn();
        steps.farColumn(2, 0, 0, column);
        assertEquals(20, column.poured[1]);
        assertEquals(28, column.depths[1]);
        byte[][] as = made(steps), saved = depths(world, steps, 2, 6, (x, y, z) -> y == POOL + 24 ? Blocks.STONE : null);
        for (int level = 1; level <= 3; level++) org.junit.jupiter.api.Assertions.assertArrayEquals(as[level], saved[level], "level " + level);
    }

    /** Ice that came on open water since is no change to its depth. */
    @Test void newIceKeepsTheDepth(@TempDir Path world) throws Exception {
        for (int deep : new int[] {1, 3, 9, 25}) everywhere(deep, world.resolve("ice" + deep), new Pool(POOL - deep, POOL), 1, 3, (x, y, z) -> y == POOL ? Blocks.ICE : null);
    }

    /** A cube of ordinary sea saved as it was made, with what grows on its floor, changes nothing. */
    @Test void anUntouchedCubeOfSeaDoesNotStandOut(@TempDir Path world) throws Exception {
        for (int round = 0; round < 12; round++) {
            int deep = new int[] {3, 9, 25}[round % 3], salt = round;
            Pool sea = new Pool() {
                @Override protected void ground(int x, int z, int[] out) {
                    out[0] = POOL - deep + (int) Math.round(Math.sin((x + salt) * 0.3) + Math.cos(z * 0.23));
                    out[1] = POOL;
                }
            };
            int[] ground = new int[2];
            // Seagrass, kelp, and coral up to three blocks high on a third of the floor.
            byte[][] as = made(sea), saved = depths(world.resolve("sea" + round), sea, 1, 3, (x, y, z) -> {
                sea.ground(x, z, ground);
                int over = y - ground[0], grows = Math.floorMod(x * 7 + z * 13, 9);
                if (over <= 0 || y >= POOL) return null;
                return grows < 3 && over <= grows + 1 ? Blocks.FIRE_CORAL_BLOCK : grows == 4 && over == 1 ? Blocks.SEAGRASS : grows == 5 ? Blocks.KELP_PLANT : Blocks.WATER;
            });
            for (int level = 1; level <= Far.EDIT_LEVELS; level++) org.junit.jupiter.api.Assertions.assertArrayEquals(as[level], saved[level], deep + " deep, level " + level);
        }
    }

    /** A shelf a block deep beside water 31 deep: half way between them lies far under the shelf, but its voxel column's middle is the shelf's own, and that was dug away. */
    @Test void aShelfDugDownBesideTheDeepHasNoDepth(@TempDir Path world) throws Exception {
        Pool shelf = new Pool() { @Override protected void ground(int x, int z, int[] out) { out[0] = POOL - (x < 16 ? 1 : 31); out[1] = POOL; } };
        everywhere(1, world.resolve("as it was"), shelf, 2, 3, (x, y, z) -> null);
        // All sixteen blocks of the one saved cube, over the untouched one below.
        everywhere(0, world.resolve("dug"), shelf, 3, 3, (x, y, z) -> sea(y, 47, POOL));
    }

    /** A bed that falls away to both sides at once is as far off at a voxel column's corner as both slopes together. */
    @Test void anUntouchedSlopeAcrossTheGridKeepsItsDepths(@TempDir Path world) throws Exception {
        Pool slope = new Pool() { @Override protected void ground(int x, int z, int[] out) { out[0] = POOL - 1 - Math.floorDiv(x + z, 2); out[1] = POOL; } };
        byte[][] as = made(slope), saved = depths(world, slope, 2, 3, (x, y, z) -> null);
        for (int level = 1; level <= Far.EDIT_LEVELS; level++) {
            int v = 1 << level;
            assertEquals(1 + v / 2, as[level][0], "the depth at the middle, level " + level);
            org.junit.jupiter.api.Assertions.assertArrayEquals(as[level], saved[level], "level " + level);
        }
    }

    /** The world closes while the last saved cube is read, and that one holds no build: the scan comes to its end as if all were well. */
    @Test void aScanCutShortByTheWorldClosingIsNotMarkedDone(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, CubeKey.pack(-2, 9, 3), solid(Blocks.STONE.defaultBlockState()));
        storage.close();
        FarBuilds builds = new FarBuilds(world.resolve("builds"));
        FarServer[] opened = new FarServer[1];
        boolean[] closes = {true};
        Forest forest = new Forest("");
        CubeGenerator generator = new CubeGenerator() {
            @Override public String id() { return forest.id(); }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) { forest.farColumn(level, x, z, out); }
            @Override public int surfaceY(int x, int z) {
                if (closes[0]) {
                    closes[0] = false;
                    opened[0].close();
                }
                // The cube is all ground: nothing built in it.
                return 1000;
            }
        };
        // Told it is done while the server opens, so its own scan does not run beside this one.
        builds.markScanned();
        storage = new CubeStorage(world.resolve("cubes"));
        try {
            opened[0] = new FarServer(generator, storage, codec, biomes);
            try (var files = java.nio.file.Files.list(world.resolve("builds"))) { for (Path file : files.toList()) java.nio.file.Files.delete(file); }
            scanOldSaves(opened[0]);
            assertFalse(closes[0], "the world closed during the scan");
            assertFalse(builds.scanned(), "the next opening reads the saves again");
        } finally { storage.close(); }
        storage = new CubeStorage(world.resolve("cubes"));
        builds.markScanned();
        opened[0] = new FarServer(generator, storage, codec, biomes);
        try {
            try (var files = java.nio.file.Files.list(world.resolve("builds"))) { for (Path file : files.toList()) java.nio.file.Files.delete(file); }
            scanOldSaves(opened[0]);
            assertTrue(builds.scanned(), "one that ran to its end is");
        } finally { opened[0].close(); storage.close(); }
    }

    @Test void aScanWhoseBuildsCouldNotBeWrittenIsNotMarkedDone(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3);
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, cubeKey, solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        FarBuilds builds = new FarBuilds(world.resolve("builds"));
        builds.markScanned();
        FarServer server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            java.nio.file.Files.delete(world.resolve("builds/scanned-v2"));
            // A folder with something in it stands where the build's file goes.
            Path blocked = world.resolve("builds/b.-1.0.nbt");
            java.nio.file.Files.createDirectories(blocked.resolve("in the way"));
            scanOldSaves(server);
            assertFalse(builds.scanned());
            java.nio.file.Files.delete(blocked.resolve("in the way"));
            java.nio.file.Files.delete(blocked);
            scanOldSaves(server);
            assertTrue(builds.scanned());
            assertTrue(java.nio.file.Files.isRegularFile(blocked), "written at the next try");
        } finally { server.close(); storage.close(); }
    }

    @Test void closingWaitsForTheScanAndNothingItReadsLaterIsKept(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        for (int x = 0; x < 50; x++) save(storage, codec, CubeKey.pack(x, 9, 3), solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        var reading = new java.util.concurrent.CountDownLatch(1);
        var detached = new java.util.concurrent.atomic.AtomicBoolean();
        var after = new java.util.concurrent.atomic.AtomicInteger();
        Forest forest = new Forest("");
        CubeGenerator generator = new CubeGenerator() {
            @Override public String id() { return forest.id(); }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) { forest.farColumn(level, x, z, out); }
            @Override public int surfaceY(int x, int z) {
                reading.countDown();
                if (detached.get()) after.incrementAndGet();
                if ((x & 15) == 0 && (z & 15) == 0) try { Thread.sleep(20); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                return GROUND;
            }
        };
        FarServer server = new FarServer(generator, storage, codec, biomes);
        assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
        // As the world closes: the saves, then the generator, then this.
        server.stopScan();
        storage.close();
        server.awaitScan();
        detached.set(true);
        server.close();
        assertEquals(0, after.get(), "the scan had ended before the generator went");
        assertFalse(new FarBuilds(world.resolve("builds")).scanned());
    }

    /** The world waits for the scan before it lets go of the generator, and closing the far server after that does not wait anew. */
    @Test void aScanThatHangsIsWaitedForOnce(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, CubeKey.pack(0, 9, 0), solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        var reading = new java.util.concurrent.CountDownLatch(1);
        var hung = new java.util.concurrent.CountDownLatch(1);
        FarServer server = new FarServer(new CubeGenerator() {
            @Override public String id() { return "hangs"; }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) {}
            @Override public int surfaceY(int x, int z) {
                reading.countDown();
                try { hung.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                return GROUND;
            }
        }, storage, codec, biomes);
        try {
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
            long start = System.nanoTime();
            server.awaitScan();
            server.close();
            long seconds = (System.nanoTime() - start) / 1_000_000_000;
            assertTrue(seconds >= 9 && seconds < 15, "waited " + seconds + " s in all");
        } finally {
            hung.countDown();
            storage.close();
        }
    }

    @Test void savedBuildAndItsRemovalSurviveReopeningWithoutATick(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3), coarse = Far.key(5, -1, 0), fine = Far.key(0, -2, 3);
        CubeCodec codec = new CubeCodec(biomes);
        // Avoid the migration scan: this exercises current saves and the final-save summary path.
        new FarBuilds(world.resolve("builds")).markScanned();
        for (boolean built : new boolean[] {true, false}) {
            CubeStorage storage = new CubeStorage(world.resolve("cubes"));
            FarServer server = new FarServer(new Forest(""), storage, codec, biomes);
            try {
                LevelChunkSection cube = built ? solid(Blocks.GOLD_BLOCK.defaultBlockState()) : section();
                save(storage, codec, cubeKey, cube);
                server.edited(CubeKey.x(cubeKey), CubeKey.z(cubeKey));
                server.summarize(cubeKey, cube.getStates().copy());
                // No tick: close must flush the final summary even after a demolition.
            } finally { server.close(); storage.close(); }
            storage = new CubeStorage(world.resolve("cubes"));
            server = new FarServer(new Forest(""), storage, codec, biomes);
            try {
                assertEquals(built, contains(generate(server, coarse), Blocks.GOLD_BLOCK.defaultBlockState()), "coarse saved build");
                assertEquals(built, contains(generate(server, fine), Blocks.GOLD_BLOCK.defaultBlockState()), "fine saved build");
            } finally { server.close(); storage.close(); }
        }
    }

}

package io.earthplatform.minecraft.cubic.gen;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import io.earthplatform.geography.MissingTerrainException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A world that has a say in which ground surface structures take: what it is asked, when, and what its answer changes. */
class VanillaStructureSitesTest {
    private static final long SEED = 1;
    private static RandomSpreadStructurePlacement grid;
    private static Holder<Biome> plains;
    private static RandomState randomState;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        grid = new RandomSpreadStructurePlacement(24, 8, RandomSpreadType.LINEAR, 12345);
        var lookup = VanillaRegistries.createLookup();
        plains = lookup.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        randomState = RandomState.create(lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value(),
                lookup.lookupOrThrow(Registries.NOISE), SEED);
    }

    @Test void aRefusedStructureLeavesNoTraceAndLocateFindsTheNextOne() {
        ChunkPos refused = grid.getPotentialStructureChunk(SEED, 0, 0);
        TestStructure hut = surface();
        VanillaStructures any = structures("minecraft:test", hut, null);
        assertNotNull(any.startOf(hut, refused.x, refused.z));
        assertTrue(any.clears(refused.getMiddleBlockX(), refused.getMiddleBlockZ()));
        assertEquals(refused, chunkAt(any.locate(s -> s == hut, refused.getMiddleBlockX(), refused.getMiddleBlockZ(), 100)));

        VanillaStructures ruled = structures("minecraft:test", hut, except(refused));
        assertNull(ruled.startOf(hut, refused.x, refused.z));
        for (int cz = refused.z-9; cz <= refused.z+9; cz++) for (int cx = refused.x-9; cx <= refused.x+9; cx++)
            assertTrue(ruled.startsAt(cx, cz).isEmpty(), "a start for mob spawns and advancements");
        assertFalse(ruled.clears(refused.getMiddleBlockX(), refused.getMiddleBlockZ()), "trees cleared for nothing");
        assertEquals("No structures here.", ruled.describe(refused.getMiddleBlockX(), 100, refused.getMiddleBlockZ()));
        // The nearest of the others, as a world that never had this one has it.
        BlockPos next = ruled.locate(s -> s == hut, refused.getMiddleBlockX(), refused.getMiddleBlockZ(), 100);
        assertNotNull(next);
        double nearest = Double.POSITIVE_INFINITY;
        for (int rz = -3; rz <= 3; rz++) for (int rx = -3; rx <= 3; rx++) {
            ChunkPos other = grid.getPotentialStructureChunk(SEED, rx*24, rz*24);
            if (!other.equals(refused)) nearest = Math.min(nearest, Math.hypot(other.x-refused.x, other.z-refused.z));
        }
        ChunkPos found = chunkAt(next);
        assertEquals(nearest, Math.hypot(found.x-refused.x, found.z-refused.z), 1e-9);
        assertNotNull(ruled.startOf(hut, found.x, found.z));
        assertFalse(ruled.startsAt(found.x, found.z).isEmpty());
        // Another chunk on the same grid keeps its own.
        assertTrue(ruled.clears(found.getMiddleBlockX(), found.getMiddleBlockZ()));
    }

    @Test void everythingRefusedEndsTheSearch() {
        TestStructure hut = surface();
        AtomicInteger asked = new AtomicInteger();
        VanillaStructures none = structures("minecraft:test", hut, ground -> { asked.incrementAndGet(); return false; });
        assertNull(none.locate(s -> s == hut, 0, 0, 100));
        int once = asked.get();
        assertTrue(once > 30 && once < 90, "one question for each place in reach, not " + once);
        assertNull(none.locate(s -> s == hut, 0, 0, 100));
        assertEquals(once, asked.get(), "the answer is kept");
    }

    /** What stands on the surface is asked about by what it is, whoever made it. What is under it, or at vanilla's depths, is not. */
    @Test void onlyWhatShowsOnTheSurfaceIsAskedAbout() {
        for (GenerationStep.Decoration step : GenerationStep.Decoration.values()) {
            boolean under = step == GenerationStep.Decoration.UNDERGROUND_STRUCTURES || step == GenerationStep.Decoration.STRONGHOLDS
                    || step == GenerationStep.Decoration.UNDERGROUND_DECORATION;
            TestStructure standing = new TestStructure(step, TerrainAdjustment.NONE, 12, 0, 8);
            assertFalse(stands("minecraft:test", standing), step + " shows, so it is asked about");
            // Another mod's that says nothing but that it is made under the ground counts as one at vanilla's depths.
            assertEquals(under, stands("somemod:tower", standing), step.toString());
            if (under) assertTrue(stands("minecraft:test", new TestStructure(step, TerrainAdjustment.NONE, 12, -30, 8)), step + " wholly under the ground");
            if (under) assertFalse(stands("minecraft:test", new TestStructure(step, TerrainAdjustment.BURY, 12, -5, 8)), step + " with its top over the ground");
        }
        for (String deep : List.of("minecraft:mineshafts", "minecraft:strongholds", "minecraft:ancient_cities", "minecraft:trial_chambers"))
            assertTrue(stands(deep, new TestStructure(GenerationStep.Decoration.UNDERGROUND_STRUCTURES, TerrainAdjustment.NONE, 12, 0, 8)), deep);
        // Buried by its own rules: a portal under the ground.
        assertTrue(stands("minecraft:ruined_portals", new TestStructure(GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE, 12, -30, 8)));
        assertFalse(stands("minecraft:ruined_portals", new TestStructure(GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE, 12, 0, 8)));
    }

    private boolean stands(String id, TestStructure structure) {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        return structures(id, structure, ground -> false).startOf(structure, at.x, at.z) != null;
    }

    @Test void theQuestionIsAboutTheGroundWithWhatIsLevelledRoundIt() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        BoundingBox piece = new BoundingBox(at.getMinBlockX(), 101, at.getMinBlockZ(), at.getMinBlockX()+12, 109, at.getMinBlockZ()+12);
        for (TerrainAdjustment how : TerrainAdjustment.values()) {
            List<List<BoundingBox>> asked = Collections.synchronizedList(new ArrayList<>());
            TestStructure hut = new TestStructure(GenerationStep.Decoration.SURFACE_STRUCTURES, how, 12, 0, 8);
            structures("minecraft:test", hut, ground -> asked.add(ground)).startOf(hut, at.x, at.z);
            boolean levels = how == TerrainAdjustment.BEARD_THIN || how == TerrainAdjustment.BEARD_BOX;
            assertEquals(List.of(List.of(levels ? piece.inflatedBy(12, 0, 12) : piece)), asked, how.toString());
        }
    }

    @Test void nothingIsDecidedOrKeptUntilTheMapIsThere() {
        ChunkPos near = grid.getPotentialStructureChunk(SEED, 0, 0), far = grid.getPotentialStructureChunk(SEED, 24, 0);
        for (boolean free : new boolean[]{true, false}) {
            TestStructure hut = surface();
            AtomicBoolean arrived = new AtomicBoolean();
            VanillaStructures late = structures("minecraft:test", hut, ground -> {
                if (!arrived.get() && holds(ground, near)) throw new MissingTerrainException("map on its way");
                return free;
            });
            int x = near.getMiddleBlockX(), z = near.getMiddleBlockZ();
            for (int i = 0; i < 10; i++) assertThrows(MissingTerrainException.class, () -> late.clears(x, z), "ground made without the map");
            LevelChunkSection section = new LevelChunkSection(SurfacePacketFixtures.biomes());
            assertThrows(MissingTerrainException.class, () -> late.place(section, near.x, 6, near.z, new ArrayList<>(), new ArrayList<>()));
            assertNull(late.startOf(hut, near.x, near.z));
            assertTrue(late.startsAt(near.x, near.z).isEmpty());
            assertEquals(free, late.startOf(hut, far.x, far.z) != null, "elsewhere nobody waits for it");
            assertFalse(late.laidOut(near.x, near.z), "kept without the map");
            arrived.set(true);
            assertEquals(free, late.clears(x, z), "the first answer with the map is the right one");
            assertEquals(free, late.startOf(hut, near.x, near.z) != null);
            assertEquals(free, !late.startsAt(near.x, near.z).isEmpty());
        }
    }

    /** The answer can take as long as a download. Only who needs that one place waits, and no lock is held meanwhile. */
    @Test void waitingForTheMapOfOnePlaceHoldsUpNoOther() throws Exception {
        ChunkPos slow = grid.getPotentialStructureChunk(SEED, 0, 0), other = grid.getPotentialStructureChunk(SEED, 48, 0);
        TestStructure hut = surface();
        CountDownLatch waiting = new CountDownLatch(1), release = new CountDownLatch(1);
        VanillaStructures structures = structures("minecraft:test", hut, ground -> {
            if (holds(ground, slow)) {
                waiting.countDown();
                try { assertTrue(release.await(60, TimeUnit.SECONDS)); } catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
            }
            return true;
        });
        var workers = Executors.newFixedThreadPool(2);
        try {
            var held = workers.submit(() -> structures.startOf(hut, slow.x, slow.z));
            assertTrue(waiting.await(30, TimeUnit.SECONDS));
            assertNotNull(workers.submit(() -> structures.startOf(hut, other.x, other.z)).get(30, TimeUnit.SECONDS));
            assertFalse(held.isDone());
            release.countDown();
            assertNotNull(held.get(30, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test void theServerThreadIsToldNoUntilAWorkerKnows() throws Exception {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        TestStructure hut = surface();
        Thread server = Thread.currentThread();
        AtomicInteger known = new AtomicInteger();
        VanillaStructures structures = structures("minecraft:test", hut, ground -> {
            // As the map does: from memory at once, or not at all on this thread.
            if (Thread.currentThread() == server) { if (known.get() == 0) throw new MissingTerrainException("not in memory"); }
            else known.incrementAndGet();
            return holds(ground, at);
        });
        structures.serverThread(() -> Thread.currentThread() == server);
        assertNull(structures.locate(s -> s == hut, at.getMiddleBlockX(), at.getMiddleBlockZ(), 4), "one nobody has checked");
        BlockPos found = null;
        for (long until = System.currentTimeMillis()+20_000; found == null && System.currentTimeMillis() < until; Thread.sleep(10))
            found = structures.locate(s -> s == hut, at.getMiddleBlockX(), at.getMiddleBlockZ(), 4);
        assertEquals(at, chunkAt(found), "a worker finds out for the next time");
        StructureStart start = null;
        for (long until = System.currentTimeMillis()+20_000; start == null && System.currentTimeMillis() < until; Thread.sleep(10))
            start = structures.startOf(hut, at.x, at.z);
        assertNotNull(start);
    }

    /** A start laid out for something else, whose ground is then found taken: the server thread's quick way past the layout must see it too. */
    @Test void aLaidOutButRefusedStartIsNotGivenOnTheServerThread() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        TestStructure hut = surface();
        AtomicBoolean tick = new AtomicBoolean();
        VanillaStructures structures = structures("minecraft:test", hut, except(at));
        assertNull(structures.startOf(hut, at.x, at.z));
        structures.serverThread(tick::get);
        tick.set(true);
        assertNull(structures.startOf(hut, at.x, at.z));
        assertTrue(structures.startsAt(at.x, at.z).isEmpty());
    }

    @Test void theSameStandWhateverTheOrderAndTheThread() throws Exception {
        TestStructure hut = surface();
        Predicate<List<BoundingBox>> rule = ground -> (ground.getFirst().getCenter().getX() >> 4) % 3 != 0;
        List<ChunkPos> columns = new ArrayList<>();
        for (int cz = -40; cz < 40; cz += 5) for (int cx = -40; cx < 40; cx += 5) columns.add(new ChunkPos(cx, cz));
        Set<Object> outcomes = ConcurrentHashMap.newKeySet();
        for (int round = 0; round < 6; round++) {
            Collections.shuffle(columns, new java.util.Random(round));
            VanillaStructures structures = structures("minecraft:test", hut, rule);
            Map<ChunkPos, Set<ChunkPos>> found = new ConcurrentHashMap<>();
            var workers = Executors.newFixedThreadPool(round % 2 == 0 ? 1 : 8);
            try {
                List<java.util.concurrent.Callable<Object>> work = new ArrayList<>();
                for (ChunkPos column : columns) work.add(() -> {
                    Set<ChunkPos> here = ConcurrentHashMap.newKeySet();
                    for (StructureStart start : structures.startsAt(column.x, column.z)) here.add(start.getChunkPos());
                    return found.put(column, here);
                });
                for (var done : workers.invokeAll(work)) done.get();
            } finally { workers.shutdownNow(); }
            assertTrue(found.values().stream().anyMatch(here -> !here.isEmpty()));
            for (var here : found.values()) for (ChunkPos start : here) assertNotEquals(0, start.x % 3);
            outcomes.add(found);
        }
        assertEquals(1, outcomes.size());
    }

    private static TestStructure surface() { return new TestStructure(GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.BEARD_THIN, 12, 0, 8); }
    private static ChunkPos chunkAt(BlockPos middle) { return new ChunkPos(middle); }
    private static boolean holds(List<BoundingBox> ground, ChunkPos chunk) {
        return ground.stream().anyMatch(box -> box.intersects(chunk.getMinBlockX(), chunk.getMinBlockZ(), chunk.getMaxBlockX(), chunk.getMaxBlockZ()));
    }
    private static Predicate<List<BoundingBox>> except(ChunkPos chunk) { return ground -> !holds(ground, chunk); }

    private static VanillaStructures structures(String id, Structure structure, @Nullable Predicate<List<BoundingBox>> sites) {
        ResourceLocation name = ResourceLocation.parse(id);
        MappedRegistry<Structure> structures = new MappedRegistry<>(Registries.STRUCTURE, Lifecycle.stable());
        Holder.Reference<Structure> holder = structures.register(ResourceKey.create(Registries.STRUCTURE, name), structure, RegistrationInfo.BUILT_IN);
        structures.freeze();
        MappedRegistry<StructureSet> sets = new MappedRegistry<>(Registries.STRUCTURE_SET, Lifecycle.stable());
        sets.register(ResourceKey.create(Registries.STRUCTURE_SET, name), new StructureSet(List.of(StructureSet.entry(holder)), grid), RegistrationInfo.BUILT_IN);
        sets.freeze();
        RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(structures, sets)).freeze();
        return new VanillaStructures(null, registries, randomState, true, new VanillaStructures.Host() {
            @Override public int ground(int x, int z) { return 100; }
            @Override public int water(int x, int z) { return 62; }
            @Override public Holder<Biome> biome(int x, int y, int z) { return plains; }
            @Override public int floor(int x, int z) { return 100; }
            @Nullable @Override public LevelChunkSection cube(int cx, int cy, int cz) { return null; }
            @Override public BlockState fill(int x, int y, int z, int depth) { return Blocks.STONE.defaultBlockState(); }
            @Override public int seaLevel() { return 63; }
            @Override public Stream<Holder<Biome>> possibleBiomes() { return Stream.of(plains); }
            @Override public Predicate<List<BoundingBox>> sites() { return sites; }
        }, SEED);
    }

    /** One box of a size, that many blocks off the ground of the place it starts at. */
    private static final class TestStructure extends Structure {
        private final int size, over, high;

        TestStructure(GenerationStep.Decoration step, TerrainAdjustment adaptation, int size, int over, int high) {
            super(new StructureSettings(HolderSet.direct(plains), Map.of(), step, adaptation));
            this.size = size;
            this.over = over;
            this.high = high;
        }

        @Override protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
            int x = context.chunkPos().getMinBlockX(), z = context.chunkPos().getMinBlockZ();
            int y = over + context.chunkGenerator().getBaseHeight(x, z, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG,
                    context.heightAccessor(), context.randomState());
            BoundingBox box = new BoundingBox(x, y, z, x+size, y+high, z+size);
            return Optional.of(new GenerationStub(new BlockPos(x, y, z), builder -> builder.addPiece(new BoxPiece(box))));
        }

        @Override public StructureType<?> type() { return () -> MapCodec.unit(this); }
    }

    private static final class BoxPiece extends StructurePiece {
        BoxPiece(BoundingBox box) { super(StructurePieceType.JIGSAW, 0, box); }
        @Override protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}
        @Override public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                          RandomSource random, BoundingBox box, ChunkPos chunk, BlockPos pos) {}
    }
}

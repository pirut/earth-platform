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
import org.junit.jupiter.api.AfterAll;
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
    @AfterAll static void giveBack() { VanillaData.giveBack(); }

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

    /** Whether a village stands can take a map from the network. Until a worker knows, the server thread is told that it is not known. */
    @Test void aSearchOnTheServerThreadReadsNothingAndWaitsForNobody() throws Exception {
        ChunkPos nearest = grid.getPotentialStructureChunk(SEED, 0, 0);
        int x = nearest.getMiddleBlockX(), z = nearest.getMiddleBlockZ();
        TestStructure hut = surface();
        Thread server = Thread.currentThread();
        CountDownLatch release = new CountDownLatch(1), reading = new CountDownLatch(1);
        // Ground, water, biomes: whatever the server thread asks for is a failure, and workers are held up by a slow disk.
        VanillaStructures structures = structures("minecraft:test", hut, except(nearest), () -> {
            if (Thread.currentThread() == server) throw new AssertionError("read on the server thread");
            reading.countDown();
            try { assertTrue(release.await(60, TimeUnit.SECONDS)); } catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
        });
        structures.serverThread(() -> Thread.currentThread() == server);
        for (int i = 0; i < 3; i++) {
            long began = System.nanoTime();
            assertEquals(new SurfaceGenerator.Located(null, null, false, true), structures.search(s -> s == hut, x, z, 200));
            assertTrue(System.nanoTime() - began < 5_000_000_000L);
            assertTrue(reading.await(30, TimeUnit.SECONDS), "laid out aside, and the next search does not wait for that");
        }
        release.countDown();
        SurfaceGenerator.Located found = null;
        for (long until = System.currentTimeMillis()+30_000; (found == null || !found.complete()) && System.currentTimeMillis() < until; Thread.sleep(10))
            found = structures.search(s -> s == hut, x, z, 200);
        assertTrue(found.complete());
        assertSame(hut, found.structure());
        assertNotEquals(nearest, chunkAt(found.at()));
        structures.serverThread(() -> false);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var theirs = worker.submit(() -> structures.search(s -> s == hut, x, z, 200)).get(30, TimeUnit.SECONDS);
            assertEquals(chunkAt(theirs.at()), chunkAt(found.at()), "as a worker finds it");
            assertTrue(theirs.complete());
        } finally { worker.shutdownNow(); }
    }

    @Test void aSearchOnTheServerThreadHasOnlyTheNearestLaidOutAside() throws Exception {
        Set<ChunkPos> laid = ConcurrentHashMap.newKeySet();
        TestStructure hut = surface();
        VanillaStructures structures = structures("minecraft:test", hut, ground -> laid.add(chunkAt(ground.getFirst().getCenter())));
        Thread server = Thread.currentThread();
        structures.serverThread(() -> Thread.currentThread() == server);
        assertNull(structures.locate(s -> s == hut, 0, 0, 400));
        for (long until = System.currentTimeMillis()+30_000; laid.size() < 64 && System.currentTimeMillis() < until;) Thread.sleep(10);
        Thread.sleep(300);
        assertEquals(64, laid.size());
        double reach = laid.stream().mapToDouble(c -> Math.hypot(c.x, c.z)).max().orElseThrow();
        for (int rz = -6; rz <= 6; rz++) for (int rx = -6; rx <= 6; rx++) {
            ChunkPos other = grid.getPotentialStructureChunk(SEED, rx*24, rz*24);
            if (Math.hypot(other.x, other.z) < reach) assertTrue(laid.contains(other), "nearer than one that was laid out: " + other);
        }
    }

    /** What the world has no say in is searched for as ever: the first eye of ender flies, and a map from a chest is no blank. */
    @Test void withoutASayTheServerThreadSearchesAsEver() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        TestStructure hut = surface(), deep = new TestStructure(GenerationStep.Decoration.STRONGHOLDS, TerrainAdjustment.NONE, 12, 0, 8);
        for (var world : List.of(Map.entry(hut, structures("minecraft:test", hut, null)), Map.entry(deep, structures("minecraft:ancient_cities", deep, ground -> false)))) {
            world.getValue().serverThread(() -> true);
            var found = world.getValue().search(s -> s == world.getKey(), at.getMiddleBlockX(), at.getMiddleBlockZ(), 100);
            assertEquals(at, chunkAt(found.at()));
            assertTrue(found.complete());
            assertSame(world.getKey(), found.structure());
        }
    }

    /** None, and none that could be found, are two answers. So are the nearest, and the nearest of those that could be judged. */
    @Test void aSearchSaysWhetherItCouldLookEverywhere() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        int x = at.getMiddleBlockX(), z = at.getMiddleBlockZ();
        TestStructure hut = surface();
        Predicate<List<BoundingBox>> missing = ground -> { throw new MissingTerrainException("no map"); };
        assertEquals(new SurfaceGenerator.Located(null, null, true, false), structures("minecraft:test", hut, ground -> false).search(s -> s == hut, x, z, 100));
        assertEquals(new SurfaceGenerator.Located(null, null, false, false), structures("minecraft:test", hut, missing).search(s -> s == hut, x, z, 100));
        // The nearest is unknown: a farther one is given, but not as the nearest.
        var farther = structures("minecraft:test", hut, ground -> holds(ground, at) ? missing.test(ground) : true).search(s -> s == hut, x, z, 100);
        assertNotNull(farther.at());
        assertNotEquals(at, chunkAt(farther.at()));
        assertFalse(farther.complete());
        // A farther one is unknown, which is nothing to the nearest.
        var nearest = structures("minecraft:test", hut, ground -> holds(ground, at) || missing.test(ground)).search(s -> s == hut, x, z, 100);
        assertEquals(at, chunkAt(nearest.at()));
        assertTrue(nearest.complete());
        // Ground that is missing, before the world was even asked.
        VanillaStructures bare = structures("minecraft:test", hut, ground -> true, () -> { throw new MissingTerrainException("no ground"); });
        assertEquals(new SurfaceGenerator.Located(null, null, false, false), bare.search(s -> s == hut, x, z, 100));
        // A world that closes ends a search, and what it had not looked at stays unknown.
        VanillaStructures closing = structures("minecraft:test", hut, ground -> true);
        closing.close();
        assertEquals(new SurfaceGenerator.Located(null, null, false, false), closing.search(s -> s == hut, x, z, 100));
    }

    /** A wreck on the beach or in a harbour lies among whoever lives there. One in deeper water does not, and none moves in a world without a say. */
    @Test void aWreckIsAskedAboutUnlessDeepWaterCoversIt() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        for (boolean beached : new boolean[]{true, false}) for (int floor : new int[]{32, 31}) {
            Structure wreck = new Wreck(beached);
            assertEquals(beached || floor == 32, structures("minecraft:shipwrecks", wreck, ground -> false, () -> {}, (x, z) -> floor).startOf(wreck, at.x, at.z) == null);
            StructureStart with = structures("minecraft:shipwrecks", wreck, ground -> true).startOf(wreck, at.x, at.z), without = structures("minecraft:shipwrecks", wreck, null).startOf(wreck, at.x, at.z);
            assertEquals(without.getBoundingBox(), with.getBoundingBox());
        }
    }

    /** A sea shallower than vanilla's leaves out what would stand out of it, where the world says so. A wreck on the beach may. */
    @Test void aWreckTheWaterDoesNotCoverIsLeftOut() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        for (boolean beached : new boolean[]{true, false}) for (boolean drowns : new boolean[]{true, false}) for (int floor : new int[]{52, 53, 54, 100}) {
            Structure wreck = new Wreck(beached);
            // Nine blocks high, from the one on the floor: on a floor at 53 its top is where the water's topmost block was.
            var host = new Forwarding(host(null, () -> {}, (x, z) -> floor)) { @Override public boolean drowns() { return drowns; } };
            assertEquals(beached || !drowns || floor == 52, over("minecraft:shipwrecks", wreck, host).startOf(wreck, at.x, at.z) != null, "floor at " + floor);
        }
    }

    /** Vanilla sets a wreck on the mean of all the floor under it. Nine places of that are no measure of it: these three rows are low, and all between them high. */
    @Test void aWreckIsJudgedByAllTheFloorVanillaSetsItOn() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        Structure wreck = new Wreck(false);
        for (boolean low : new boolean[]{true, false}) {
            java.util.function.IntBinaryOperator floor = (x, z) -> { int row = z - at.getMinBlockZ(); return row == 0 || row == 6 || row == 12 ? 53 : low ? 51 : 58; };
            var host = new Forwarding(host(null, () -> {}, floor)) { @Override public boolean drowns() { return true; } };
            // Its lowest blocks would be at 57, its top at 65, and the water ends at 62; on the lower floor they are at 52 and 60.
            assertEquals(low, over("minecraft:shipwrecks", wreck, host).startOf(wreck, at.x, at.z) != null);
        }
    }

    /** Vanilla's own wrecks and ruins, turned each way, over uneven ground: where they are found to end up is where vanilla puts them. */
    @Test void wrecksAndRuinsEndUpWhereVanillaSetsThem() throws Exception {
        VanillaData data = VanillaData.get();
        Holder<Biome> ocean = data.registries.registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.OCEAN);
        int moved = 0, higher = 0;
        for (String id : List.of("minecraft:shipwreck", "minecraft:ocean_ruin_cold", "minecraft:ocean_ruin_warm")) {
            Structure structure = data.registries.registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.parse(id));
            for (int seed = 0; seed < 24; seed++) {
                int roll = seed;
                // Steps, holes and a slope, other ones for each.
                java.util.function.IntBinaryOperator floor = (x, z) -> 30 + Math.floorMod(x * 7 + z * 13 + roll, 5) + Math.floorMod(x + roll, 29) / (roll % 3 + 2) - (Math.floorMod(x / 5 + z / 3, 7) == 0 ? 4 : 0);
                var host = new Forwarding(host(null, () -> {}, floor)) {
                    @Override public Holder<Biome> biome(int x, int y, int z) { return ocean; }
                    @Override public Stream<Holder<Biome>> possibleBiomes() { return data.registries.registryOrThrow(Registries.BIOME).holders().map(h -> h); }
                };
                VanillaStructures structures = new VanillaStructures(null, data.registries, data.randomState(roll), true, host, roll);
                structures.templates(data.templates);
                StructureStart start = null;
                for (int k = 0; start == null && k < 4; k++) start = structures.placed(structure, new ChunkPos(3 * roll + k, -5 * roll));
                assertNotNull(start, id);
                for (StructurePiece piece : start.getPieces()) {
                    int settled = (int) call(structures, "settled", structure, piece), highest = (int) call(structures, "highest", structure, piece);
                    BoundingBox box = piece.getBoundingBox();
                    boolean again = (box.minX() >> 4 != box.maxX() >> 4 || box.minZ() >> 4 != box.maxZ() >> 4);
                    int tall = box.getYSpan();
                    AtomicBoolean stands = new AtomicBoolean();
                    var level = new StructureLevel(null, data.registries.registryOrThrow(Registries.BIOME), new StructureLevel.Terrain() {
                        @Override public BlockState block(int x, int y, int z) { return (stands.get() && y >= settled && y < settled + tall || y <= floor.applyAsInt(x, z) ? Blocks.STONE : y <= 62 ? Blocks.WATER : Blocks.AIR).defaultBlockState(); }
                        @Override public int ground(int x, int z) { return floor.applyAsInt(x, z); }
                        @Override public int water(int x, int z) { return 62; }
                        @Override public Holder<Biome> biome(int x, int y, int z) { return ocean; }
                    }, 0, -64, 384, 63, piece.getBoundingBox().getCenter(), -64, roll, RandomSource.create(roll));
                    var at = ((net.minecraft.world.level.levelgen.structure.TemplateStructurePiece) piece).templatePosition();
                    try { piece.postProcess(level, null, structures.view(), RandomSource.create(roll), new BoundingBox(0, 0, 0, 0, 0, 0), start.getChunkPos(), at); }
                    catch (RuntimeException | LinkageError needsLevel) { /* it is set down before its blocks are placed */ }
                    assertEquals(((net.minecraft.world.level.levelgen.structure.TemplateStructurePiece) piece).templatePosition().getY(), settled, id + " " + roll);
                    moved++;
                    if (!again) {
                        assertEquals(settled, highest, id + " " + roll);
                        continue;
                    }
                    // In the next chunk it is set down again, among the blocks it has by then.
                    stands.set(true);
                    try { piece.postProcess(level, null, structures.view(), RandomSource.create(roll), new BoundingBox(0, 0, 0, 0, 0, 0), start.getChunkPos(), at); }
                    catch (RuntimeException | LinkageError needsLevel) { /* as above */ }
                    int then = ((net.minecraft.world.level.levelgen.structure.TemplateStructurePiece) piece).templatePosition().getY();
                    assertEquals(Math.max(settled, then), highest, id + " " + roll);
                    if (then > settled) higher++;
                }
            }
        }
        assertTrue(moved > 72, "no cluster of ruins among them: " + moved);
        assertTrue(higher > 0, "no ruin ends up higher in its second chunk");
    }

    /** Ruins lie in clusters. Each is asked about for itself: how deep the water over it is, and what is built there. */
    @Test void eachRuinOfAClusterIsAskedAboutForItself() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        int x0 = at.getMinBlockX();
        Structure ruins = new Ruins();
        // The first of three lies under 30 blocks of water, the others, and the middle of all, under far more.
        java.util.function.IntBinaryOperator floor = (x, z) -> x < x0 + 16 ? 32 : 10;
        List<List<BoundingBox>> asked = Collections.synchronizedList(new ArrayList<>());
        assertNotNull(structures("minecraft:ocean_ruins", ruins, asked::add, () -> {}, floor).startOf(ruins, at.x, at.z));
        assertEquals(1, asked.size());
        assertEquals(List.of(x0), asked.getFirst().stream().map(BoundingBox::minX).toList());
        assertNull(structures("minecraft:ocean_ruins", ruins, ground -> false, () -> {}, floor).startOf(ruins, at.x, at.z));
        assertNotNull(structures("minecraft:ocean_ruins", ruins, ground -> false, () -> {}, (x, z) -> 10).startOf(ruins, at.x, at.z), "deep water covers all of them");
        // The last one alone stands out of the water.
        var host = new Forwarding(host(null, () -> {}, (x, z) -> x < x0 + 60 ? 32 : 60)) { @Override public boolean drowns() { return true; } };
        assertNull(over("minecraft:ocean_ruins", ruins, host).startOf(ruins, at.x, at.z));
    }

    /** A wreck judged by ground that was made without some data is judged again once that is there, as the ground itself is made again, and so are the columns it reaches. */
    @Test void aWreckJudgedByProvisionalGroundIsJudgedAgain() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        for (boolean covered : new boolean[]{true, false}) {
            Structure wreck = new Wreck(false);
            AtomicBoolean there = new AtomicBoolean();
            AtomicInteger read = new AtomicInteger();
            long[] lacks = {0};
            // Without the data the floor is the wrong one.
            var host = new Forwarding(host(null, () -> {}, (x, z) -> 100)) {
                @Override public int ground(int x, int z) {
                    read.incrementAndGet();
                    if (!there.get()) lacks[0]++;
                    return there.get() == covered ? 40 : 60;
                }
                @Override public boolean drowns() { return true; }
                @Override public long lackMark() { return lacks[0]; }
                @Nullable @Override public java.util.function.BooleanSupplier lackedSince(long mark) {
                    if (lacks[0] == mark) return null;
                    return () -> {
                        if (there.get()) return false;
                        lacks[0]++;
                        return true;
                    };
                }
            };
            VanillaStructures structures = over("minecraft:shipwrecks", wreck, host);
            assertEquals(!covered, structures.startOf(wreck, at.x, at.z) != null);
            assertEquals(covered, structures.startsAt(at.x, at.z).isEmpty());
            int once = read.get();
            assertEquals(!covered, structures.startOf(wreck, at.x, at.z) != null);
            assertEquals(covered, structures.startsAt(at.x, at.z).isEmpty());
            assertEquals(once, read.get(), "kept while the data is away");
            long mark = lacks[0];
            structures.startsAt(at.x, at.z);
            assertTrue(lacks[0] > mark, "whatever is made with it lacks the same");
            there.set(true);
            assertEquals(covered, structures.startOf(wreck, at.x, at.z) != null);
            assertEquals(!covered, structures.startsAt(at.x, at.z).isEmpty());
            int then = read.get();
            for (int i = 0; i < 3; i++) structures.startsAt(at.x, at.z);
            assertEquals(then, read.get(), "kept for good");
        }
    }

    /** A floor that hides a wreck once its data is there, and until then is so high that the wreck stands out of the water and is left out. */
    private static Forwarding lacking(AtomicBoolean there, java.util.concurrent.atomic.AtomicLong lacks) {
        return new Forwarding(host(null, () -> {}, (x, z) -> 100)) {
            @Override public int ground(int x, int z) {
                if (there.get()) return 40;
                lacks.incrementAndGet();
                return 60;
            }
            @Override public boolean drowns() { return true; }
            @Override public long lackMark() { return lacks.get(); }
            @Nullable @Override public java.util.function.BooleanSupplier lackedSince(long mark) {
                if (lacks.get() == mark) return null;
                return () -> {
                    if (there.get()) return false;
                    lacks.incrementAndGet();
                    return true;
                };
            }
        };
    }

    /** A thread has laid out a start without the data and told those who wait for it, but not yet taken it off the list, when the data comes. */
    @Test void whoeverWaitedForAStartThatNoLongerHoldsLaysItOutAnew() throws Exception {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        Structure wreck = new Wreck(false);
        AtomicBoolean there = new AtomicBoolean();
        CountDownLatch reading = new CountDownLatch(1), read = new CountDownLatch(1), told = new CountDownLatch(1), on = new CountDownLatch(1);
        var host = new Forwarding(lacking(there, new java.util.concurrent.atomic.AtomicLong())) {
            @Override public int ground(int x, int z) {
                if (!there.get()) {
                    reading.countDown();
                    try { read.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
                }
                return super.ground(x, z);
            }
        };
        VanillaStructures structures = over("minecraft:shipwrecks", wreck, host);
        var field = VanillaStructures.class.getDeclaredField("computingStarts");
        field.setAccessible(true);
        var flights = (Map<?, ?>) field.get(structures);
        var threads = Executors.newFixedThreadPool(2);
        try {
            var first = threads.submit(() -> structures.startOf(wreck, at.x, at.z));
            assertTrue(reading.await(30, TimeUnit.SECONDS));
            // Runs as the first thread says that it is done, before it goes on.
            ((java.util.concurrent.CompletableFuture<?>) flights.values().iterator().next()).thenRun(() -> {
                there.set(true);
                told.countDown();
                try { on.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
            });
            read.countDown();
            assertTrue(told.await(30, TimeUnit.SECONDS));
            assertFalse(flights.isEmpty(), "still on the list");
            assertNotNull(threads.submit(() -> structures.startOf(wreck, at.x, at.z)).get(30, TimeUnit.SECONDS), "by the floor as it is");
            on.countDown();
            first.get(30, TimeUnit.SECONDS);
            assertTrue(flights.isEmpty());
            assertNotNull(structures.startOf(wreck, at.x, at.z), "kept");
        } finally {
            read.countDown();
            on.countDown();
            threads.shutdownNow();
        }
    }

    /** A wreck left out because of a floor that lacks data may be there after all, so a search does not say that there is none. */
    @Test void aWreckLeftOutForWantOfDataIsNotTakenForNone() throws Exception {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        int x = at.getMiddleBlockX(), z = at.getMiddleBlockZ();
        for (boolean server : new boolean[]{false, true}) {
            Structure wreck = new Wreck(false);
            AtomicBoolean there = new AtomicBoolean(), onServer = new AtomicBoolean();
            VanillaStructures structures = over("minecraft:shipwrecks", wreck, lacking(there, new java.util.concurrent.atomic.AtomicLong()));
            structures.serverThread(onServer::get);
            assertNull(structures.startOf(wreck, at.x, at.z));
            onServer.set(server);
            assertEquals(new SurfaceGenerator.Located(null, null, false, true), structures.search(s -> s == wreck, x, z, 1), "on the server's thread: " + server);
            there.set(true);
            onServer.set(false);
            assertNotNull(structures.startOf(wreck, at.x, at.z));
            onServer.set(server);
            SurfaceGenerator.Located found = structures.search(s -> s == wreck, x, z, 1);
            assertSame(wreck, found.structure());
            assertTrue(found.complete());
        }
    }

    /** Whether the water covers a wreck takes the floor under all of it, so a search on the server thread does not wait for that, in a world without cities too. */
    @Test void aSearchForWrecksOnTheServerThreadReadsNoGround() throws Exception {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        int x = at.getMiddleBlockX(), z = at.getMiddleBlockZ();
        Thread server = Thread.currentThread();
        for (Structure structure : List.of(new Wreck(false), new Ruins())) {
            var host = new Forwarding(host(null, () -> { if (Thread.currentThread() == server) throw new AssertionError("read on the server thread"); }, (i, j) -> 32)) { @Override public boolean drowns() { return true; } };
            VanillaStructures structures = over("minecraft:ocean_ruins", structure, host);
            structures.serverThread(() -> Thread.currentThread() == server);
            assertEquals(new SurfaceGenerator.Located(null, null, false, true), structures.search(s -> s == structure, x, z, 100));
            SurfaceGenerator.Located found = null;
            for (long until = System.currentTimeMillis()+30_000; (found == null || found.at() == null) && System.currentTimeMillis() < until; Thread.sleep(10))
                found = structures.search(s -> s == structure, x, z, 100);
            assertNotNull(found.at());
            assertSame(structure, found.structure());
        }
    }

    /** Vanilla's own chest, which it lays at Y 90 whatever the beach is, and moves under the sand only as its blocks are placed. */
    @Test void buriedTreasureIsNeverAskedAbout() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        Structure treasure = new net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure(
                new Structure.StructureSettings(HolderSet.direct(plains), Map.of(), GenerationStep.Decoration.UNDERGROUND_STRUCTURES, TerrainAdjustment.NONE));
        for (int beach : new int[]{64, 100}) for (boolean server : new boolean[]{false, true}) {
            VanillaStructures structures = structures("minecraft:buried_treasures", treasure, ground -> { throw new AssertionError("asked about a chest under the sand"); }, () -> {}, (x, z) -> beach);
            assertTrue(server || structures.startOf(treasure, at.x, at.z).getPieces().getFirst() instanceof net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces.BuriedTreasurePiece);
            structures.serverThread(() -> server);
            var found = structures.search(s -> s == treasure, at.getMiddleBlockX(), at.getMiddleBlockZ(), 100);
            assertEquals(at, chunkAt(found.at()));
            assertTrue(found.complete());
        }
    }

    /** Another mod's that stands on the bottom of the sea has the sea over it, not a town. */
    @Test void whatStandsOnTheSeaBedIsNotAskedAbout() throws Exception {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        Holder<Biome> ocean = VanillaData.get().registries.registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.OCEAN);
        TestStructure hut = new TestStructure(HolderSet.direct(ocean), GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE, 12, 0, 8, () -> {});
        for (int water : new int[]{140, 62}) {
            var host = new Forwarding(host(ground -> false, () -> {}, (x, z) -> 100)) {
                @Override public int water(int x, int z) { return water; }
                @Override public Holder<Biome> biome(int x, int y, int z) { return ocean; }
                @Override public Stream<Holder<Biome>> possibleBiomes() { return Stream.of(ocean); }
            };
            assertEquals(water == 140, over("minecraft:test", hut, host).startOf(hut, at.x, at.z) != null, "water at " + water);
        }
    }

    /**
     * What a search on the server thread goes by, the set, and what a start goes by, the structure and where it lies, are
     * one rule for all that vanilla has: a structure that nobody would ask about is never in a set that waits for an answer
     * for its sake alone, and one that is asked about always is.
     */
    @Test void aSetWaitsForAnAnswerExactlyIfOneOfItsStructuresCanBeAskedAbout() throws Exception {
        VanillaData data = VanillaData.get();
        VanillaStructures structures = new VanillaStructures(null, data.registries, data.randomState(SEED), true, new Forwarding(host(ground -> true, () -> {}, (x, z) -> 100)) {
            @Override public Stream<Holder<Biome>> possibleBiomes() { return data.registries.registryOrThrow(Registries.BIOME).holders().map(h -> h); }
        }, SEED);
        var sets = VanillaStructures.class.getDeclaredField("kinds");
        sets.setAccessible(true);
        Set<Structure> seen = new java.util.HashSet<>();
        List<String> asking = new ArrayList<>(), quiet = new ArrayList<>();
        for (Object kind : (List<?>) sets.get(structures)) {
            boolean asks = (boolean) call(structures, "asksForGround", kind), any = false;
            var set = (Holder<?>) call(kind, "set");
            for (var entry : ((StructureSet) set.value()).structures()) {
                Structure structure = entry.structure().value();
                seen.add(structure);
                boolean shows = false;
                // Buried, half out of the ground, and high over it.
                for (int y : new int[]{40, 95, 101, 200}) {
                    var pieces = new net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer(List.of(new BoxPiece(new BoundingBox(0, y, 0, 12, y+8, 12))));
                    shows |= (boolean) call(structures, "shows", kind, new StructureStart(structure, new ChunkPos(0, 0), 0, pieces), 0);
                }
                any |= shows;
                assertTrue(asks || !shows, set.getRegisteredName() + " " + entry.structure().getRegisteredName());
            }
            assertEquals(any, asks, set.getRegisteredName());
            (asks ? asking : quiet).add(set.getRegisteredName().replace("minecraft:", ""));
        }
        assertTrue(quiet.containsAll(List.of("buried_treasures", "ocean_monuments", "mineshafts", "strongholds", "ancient_cities", "trial_chambers")), quiet.toString());
        assertTrue(asking.containsAll(List.of("villages", "woodland_mansions", "pillager_outposts", "shipwrecks", "ocean_ruins", "ruined_portals", "trail_ruins")), asking.toString());
        Set<Structure> overworld = new java.util.HashSet<>();
        data.registries.registryOrThrow(Registries.STRUCTURE_SET).forEach(s -> s.structures().forEach(e -> overworld.add(e.structure().value())));
        overworld.removeAll(seen);
        assertTrue(overworld.stream().map(s -> data.registries.registryOrThrow(Registries.STRUCTURE).getKey(s).getPath()).allMatch(n -> n.matches("(.*nether.*|fortress|bastion_remnant|end_city)")), "not looked at: " + overworld);
    }

    private static Object call(Object of, String name, Object... with) throws Exception {
        for (var method : of.getClass().getDeclaredMethods()) if (method.getName().equals(name) && method.getParameterCount() == with.length) {
            method.setAccessible(true);
            return method.invoke(of, with);
        }
        throw new AssertionError(name);
    }

    /** Whether villages stand is asked aside for a search. Their blocks are another matter, and nobody is near. */
    @Test void aSearchPlacesNoBlocksAside() throws Exception {
        AtomicInteger placed = new AtomicInteger();
        TestStructure hut = new TestStructure(GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.BEARD_THIN, 12, 0, 8, placed::incrementAndGet);
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        VanillaStructures structures = structures("minecraft:test", hut, ground -> true);
        Thread server = Thread.currentThread();
        structures.serverThread(() -> Thread.currentThread() == server);
        BlockPos found = null;
        for (long until = System.currentTimeMillis()+20_000; found == null && System.currentTimeMillis() < until; Thread.sleep(10))
            found = structures.locate(s -> s == hut, at.getMiddleBlockX(), at.getMiddleBlockZ(), 100);
        for (int i = 0; i < 20; i++, Thread.sleep(20)) assertNotNull(structures.locate(s -> s == hut, at.getMiddleBlockX(), at.getMiddleBlockZ(), 100));
        assertEquals(0, placed.get());
        // A lookup at the place itself still has them placed, so the count means something.
        for (long until = System.currentTimeMillis()+20_000; placed.get() == 0 && System.currentTimeMillis() < until; Thread.sleep(10)) structures.startOf(hut, at.x, at.z);
        assertTrue(placed.get() > 0);
    }

    /** Two as near as each other, and one of them unknown: the other may not be the nearest. */
    @Test void oneAsNearAsTheAnswerLeavesItUnsure() {
        ChunkPos a = grid.getPotentialStructureChunk(SEED, 0, 0);
        TestStructure hut = surface();
        // A chunk between two places, as near to one as to the other.
        for (int rz = -6; rz <= 6; rz++) for (int rx = -6; rx <= 6; rx++) {
            ChunkPos b = grid.getPotentialStructureChunk(SEED, rx*24, rz*24);
            if (b.equals(a) || (a.x + b.x & 1) != 0 || (a.z + b.z & 1) != 0 || Math.hypot(a.x - b.x, a.z - b.z) > 40) continue;
            int x = (a.x + b.x)/2, z = (a.z + b.z)/2;
            ChunkPos known = chunkAt(structures("minecraft:test", hut, ground -> holds(ground, a) || holds(ground, b)).search(s -> s == hut, x << 4, z << 4, 100).at());
            for (ChunkPos unknown : List.of(a, b)) {
                VanillaStructures structures = structures("minecraft:test", hut, ground -> {
                    if (holds(ground, a) || holds(ground, b)) { if (holds(ground, unknown)) throw new MissingTerrainException("no map"); return true; }
                    return false;
                });
                var found = structures.search(s -> s == hut, x << 4, z << 4, 100);
                assertEquals(unknown.equals(a) ? b : a, chunkAt(found.at()));
                assertEquals(chunkAt(found.at()).equals(known), found.complete(), "sure of one that is not the answer once all is known");
            }
            return;
        }
        fail("no two places with a chunk in their middle");
    }

    /** A monument is looked for on the server thread as ever, so one whose ground is missing is not to be asked for over and over. */
    @Test void onlyAPlaceTheWorldHasASayInIsWorthAskingForAgain() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        int x = at.getMiddleBlockX(), z = at.getMiddleBlockZ();
        Runnable missing = () -> { throw new MissingTerrainException("no ground"); };
        TestStructure hut = surface(), deep = new TestStructure(GenerationStep.Decoration.UNDERGROUND_STRUCTURES, TerrainAdjustment.NONE, 12, 0, 8);
        for (var world : List.of(Map.entry(deep, structures("minecraft:trial_chambers", deep, ground -> true, missing)), Map.entry(hut, structures("minecraft:test", hut, ground -> true, missing)))) {
            world.getValue().serverThread(() -> true);
            var found = world.getValue().search(s -> s == world.getKey(), x, z, 100);
            assertNull(found.at());
            assertFalse(found.complete());
            assertEquals(world.getKey() == hut, found.waiting());
            world.getValue().close();
            assertEquals(world.getKey() == hut, world.getValue().search(s -> s == world.getKey(), x, z, 100).waiting(), "a world that closes saves its villagers");
        }
    }

    /** The worker's answer comes between the server thread's two looks at it. */
    @Test void aPlaceFoundFreeMeanwhileIsNotTakenForNone() throws Exception {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        int x = at.getMiddleBlockX(), z = at.getMiddleBlockZ();
        Thread server = Thread.currentThread();
        for (boolean free : new boolean[]{true, false}) {
            TestStructure hut = surface();
            var worker = Executors.newSingleThreadExecutor();
            VanillaStructures[] world = {null};
            AtomicBoolean arrived = new AtomicBoolean();
            try {
                world[0] = structures("minecraft:test", hut, ground -> {
                    if (!holds(ground, at)) return false;
                    if (Thread.currentThread() != server) {
                        if (!arrived.get()) throw new MissingTerrainException("no map");
                        return free;
                    }
                    // The server thread has no tile, and before it can say so the worker has it and is done.
                    arrived.set(true);
                    try { assertEquals(free, worker.submit(() -> world[0].startOf(hut, at.x, at.z)).get(30, TimeUnit.SECONDS) != null); }
                    catch (InterruptedException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException broken) { throw new AssertionError(broken); }
                    throw new MissingTerrainException("not in memory");
                });
                world[0].serverThread(() -> Thread.currentThread() == server);
                // Laid out before, all of them judged but this one.
                assertFalse(worker.submit(() -> world[0].search(s -> s == hut, x, z, 100)).get(30, TimeUnit.SECONDS).complete());
                var first = world[0].search(s -> s == hut, x, z, 100);
                assertNull(first.at());
                assertEquals(free, first.waiting(), "free, so there is one, whatever the server thread was told");
                assertEquals(!free, first.complete());
                var next = world[0].search(s -> s == hut, x, z, 100);
                assertEquals(free, next.at() != null);
                assertTrue(next.complete());
                assertFalse(next.waiting(), "nothing is unknown for ever");
            } finally { worker.shutdownNow(); }
        }
    }

    /** Steep ground turns a house away and never turned away a wreck, so in saved worlds none may go. */
    @Test void aBeachedWreckOnSteepGroundStays() {
        ChunkPos at = grid.getPotentialStructureChunk(SEED, 0, 0);
        TestStructure hut = surface();
        java.util.function.IntBinaryOperator steep = (x, z) -> 100 + 6*(x & 15);
        assertNull(structures("minecraft:test", hut, null, () -> {}, steep).startOf(hut, at.x, at.z), "too steep for a house");
        for (Predicate<List<BoundingBox>> sites : new ArrayList<Predicate<List<BoundingBox>>>(java.util.Arrays.asList(null, ground -> true))) {
            Structure wreck = new Wreck(true);
            assertNotNull(structures("minecraft:shipwrecks", wreck, sites, () -> {}, steep).startOf(wreck, at.x, at.z));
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

    private static VanillaStructures structures(String id, Structure structure, @Nullable Predicate<List<BoundingBox>> sites) { return structures(id, structure, sites, () -> {}); }
    private static VanillaStructures structures(String id, Structure structure, @Nullable Predicate<List<BoundingBox>> sites, Runnable reads) { return structures(id, structure, sites, reads, (x, z) -> 100); }
    /** @param reads run before anything of the ground is read */
    private static VanillaStructures structures(String id, Structure structure, @Nullable Predicate<List<BoundingBox>> sites, Runnable reads, java.util.function.IntBinaryOperator height) { return over(id, structure, host(sites, reads, height)); }
    private static VanillaStructures over(String id, Structure structure, VanillaStructures.Host host) {
        ResourceLocation name = ResourceLocation.parse(id);
        MappedRegistry<Structure> structures = new MappedRegistry<>(Registries.STRUCTURE, Lifecycle.stable());
        Holder.Reference<Structure> holder = structures.register(ResourceKey.create(Registries.STRUCTURE, name), structure, RegistrationInfo.BUILT_IN);
        structures.freeze();
        MappedRegistry<StructureSet> sets = new MappedRegistry<>(Registries.STRUCTURE_SET, Lifecycle.stable());
        sets.register(ResourceKey.create(Registries.STRUCTURE_SET, name), new StructureSet(List.of(StructureSet.entry(holder)), grid), RegistrationInfo.BUILT_IN);
        sets.freeze();
        RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(structures, sets)).freeze();
        return new VanillaStructures(null, registries, randomState, true, host, SEED);
    }

    private static class Forwarding implements VanillaStructures.Host {
        private final VanillaStructures.Host to;
        Forwarding(VanillaStructures.Host to) { this.to = to; }
        @Override public int ground(int x, int z) { return to.ground(x, z); }
        @Override public int water(int x, int z) { return to.water(x, z); }
        @Override public Holder<Biome> biome(int x, int y, int z) { return to.biome(x, y, z); }
        @Override public int floor(int x, int z) { return to.floor(x, z); }
        @Nullable @Override public LevelChunkSection cube(int cx, int cy, int cz) { return to.cube(cx, cy, cz); }
        @Override public BlockState fill(int x, int y, int z, int depth) { return to.fill(x, y, z, depth); }
        @Override public int seaLevel() { return to.seaLevel(); }
        @Override public Stream<Holder<Biome>> possibleBiomes() { return to.possibleBiomes(); }
        @Override public Predicate<List<BoundingBox>> sites() { return to.sites(); }
        @Override public boolean drowns() { return to.drowns(); }
        @Override public long lackMark() { return to.lackMark(); }
        @Nullable @Override public java.util.function.BooleanSupplier lackedSince(long mark) { return to.lackedSince(mark); }
    }

    private static VanillaStructures.Host host(@Nullable Predicate<List<BoundingBox>> sites, Runnable reads, java.util.function.IntBinaryOperator height) {
        return new VanillaStructures.Host() {
            @Override public int ground(int x, int z) { reads.run(); return height.applyAsInt(x, z); }
            @Override public int water(int x, int z) { reads.run(); return 62; }
            @Override public Holder<Biome> biome(int x, int y, int z) { reads.run(); return plains; }
            @Override public int floor(int x, int z) { return ground(x, z); }
            @Nullable @Override public LevelChunkSection cube(int cx, int cy, int cz) { return null; }
            @Override public BlockState fill(int x, int y, int z, int depth) { return Blocks.STONE.defaultBlockState(); }
            @Override public int seaLevel() { return 63; }
            @Override public Stream<Holder<Biome>> possibleBiomes() { return Stream.of(plains); }
            @Override public Predicate<List<BoundingBox>> sites() { return sites; }
        };
    }

    /** One box of a size, that many blocks off the ground of the place it starts at. */
    private static final class TestStructure extends Structure {
        private final int size, over, high;
        private final Runnable placed;

        TestStructure(GenerationStep.Decoration step, TerrainAdjustment adaptation, int size, int over, int high) { this(step, adaptation, size, over, high, () -> {}); }
        /** @param placed run whenever its blocks are placed */
        TestStructure(GenerationStep.Decoration step, TerrainAdjustment adaptation, int size, int over, int high, Runnable placed) { this(HolderSet.direct(plains), step, adaptation, size, over, high, placed); }
        TestStructure(HolderSet<Biome> biomes, GenerationStep.Decoration step, TerrainAdjustment adaptation, int size, int over, int high, Runnable placed) {
            super(new StructureSettings(biomes, Map.of(), step, adaptation));
            this.size = size;
            this.over = over;
            this.high = high;
            this.placed = placed;
        }

        @Override protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
            int x = context.chunkPos().getMinBlockX(), z = context.chunkPos().getMinBlockZ();
            int y = over + context.chunkGenerator().getBaseHeight(x, z, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG,
                    context.heightAccessor(), context.randomState());
            BoundingBox box = new BoundingBox(x, y, z, x+size, y+high, z+size);
            return Optional.of(new GenerationStub(new BlockPos(x, y, z), builder -> builder.addPiece(new BoxPiece(box, placed))));
        }

        @Override public StructureType<?> type() { return () -> MapCodec.unit(this); }
    }

    /** Vanilla's own kind, but for its shape. */
    private static final class Wreck extends net.minecraft.world.level.levelgen.structure.structures.ShipwreckStructure {
        Wreck(boolean beached) { super(new StructureSettings(HolderSet.direct(plains), Map.of(), GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE), beached); }
        @Override public Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
            int x = context.chunkPos().getMinBlockX(), z = context.chunkPos().getMinBlockZ();
            BoundingBox box = new BoundingBox(x, 100, z, x+12, 108, z+12);
            return Optional.of(new GenerationStub(new BlockPos(x, 100, z), builder -> builder.addPiece(new BoxPiece(box))));
        }
    }

    /** Three in a row, each seven blocks wide: two near each other, and the last farther off. */
    private static final class Ruins extends net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure {
        Ruins() {
            super(new StructureSettings(HolderSet.direct(plains), Map.of(), GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE),
                    net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure.Type.COLD, 0, 0);
        }
        @Override public Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
            int x = context.chunkPos().getMinBlockX(), z = context.chunkPos().getMinBlockZ();
            return Optional.of(new GenerationStub(new BlockPos(x, 90, z), builder -> {
                for (int dx : new int[]{0, 20, 70}) builder.addPiece(new BoxPiece(new BoundingBox(x+dx, 90, z, x+dx+6, 95, z+6)));
            }));
        }
    }

    private static final class BoxPiece extends StructurePiece {
        private final Runnable placed;
        BoxPiece(BoundingBox box) { this(box, () -> {}); }
        BoxPiece(BoundingBox box, Runnable placed) { super(StructurePieceType.JIGSAW, 0, box); this.placed = placed; }
        @Override protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}
        @Override public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                          RandomSource random, BoundingBox box, ChunkPos chunk, BlockPos pos) { placed.run(); }
    }
}

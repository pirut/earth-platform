package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.net.WirePalettes;
import io.earthplatform.minecraft.cubic.zoom.ZoomReducedHalo;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import io.earthplatform.minecraft.cubic.zoom.ZoomWire;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Zoom patch snapshots (see {@link ZoomSource}) against a world that records what is asked of it: ground and water
 * from Y 64 to 70 everywhere (cubes 4 to 5 with the headroom), each cube marked by where it came from.
 */
class ZoomSourceTest {
    private static Registry<Biome> biomes;

    @BeforeAll static void registries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> registry.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        registry.bindTags(Map.of(
                BiomeTags.IS_FOREST, List.of(registry.getHolderOrThrow(Biomes.FOREST)),
                BiomeTags.IS_JUNGLE, List.of(registry.getHolderOrThrow(Biomes.JUNGLE)),
                BiomeTags.IS_TAIGA, List.of(registry.getHolderOrThrow(Biomes.TAIGA))
        ));
        biomes = registry.freeze();
    }

    private static final BlockState LIVE = Blocks.GOLD_BLOCK.defaultBlockState(), SAVED = Blocks.IRON_BLOCK.defaultBlockState(),
            GENERATED = Blocks.DIAMOND_BLOCK.defaultBlockState();

    /** A cube of air with one marker block at its corner, which air beside it keeps from the anti-xray filter. */
    private static LevelChunkSection marked(BlockState marker) {
        LevelChunkSection section = new LevelChunkSection(biomes);
        section.setBlockState(0, 0, 0, marker);
        return section;
    }

    private static class Fake implements ZoomSource.World {
        final Map<Long, Cube> live = new HashMap<>();
        final Map<Long, CompoundTag> saved = new HashMap<>();
        final Map<Long, LevelChunkSection> savedSections = new HashMap<>();
        int generated;
        @Nullable RuntimeException failure;
        @Nullable Holder<Biome> surfaceBiome;
        final Map<Long, RuntimeException> corruptSaved = new HashMap<>();

        void save(int x, int y, int z, LevelChunkSection section, boolean untouched) {
            long key = CubeKey.pack(x, y, z);
            CompoundTag tag = new CompoundTag();
            tag.putLong("key", key);
            if (untouched) tag.putBoolean(CubeCodec.UNTOUCHED, true);
            saved.put(key, tag);
            savedSections.put(key, section);
        }

        @Override public int lowestTop(int cx, int cz) { return 64; }
        @Override public int highestTop(int cx, int cz) { return 70; }
        @Override public LongList savedIn(int minX, int maxX, int minZ, int maxZ) {
            LongArrayList keys = new LongArrayList();
            for (long key : saved.keySet()) {
                if (CubeKey.x(key) >= minX && CubeKey.x(key) <= maxX && CubeKey.z(key) >= minZ && CubeKey.z(key) <= maxZ) keys.add(key);
            }
            return keys;
        }
        @Override public LongList liveEditedIn(int minX, int maxX, int minZ, int maxZ) {
            LongArrayList keys = new LongArrayList();
            for (Cube cube : live.values()) {
                if (cube.edited && cube.x >= minX && cube.x <= maxX && cube.z >= minZ && cube.z <= maxZ) keys.add(cube.key);
            }
            return keys;
        }
        @Nullable @Override public CompoundTag read(long key) { return saved.get(key); }
        @Override public LevelChunkSection decode(CompoundTag tag) {
            long key = tag.getLong("key");
            RuntimeException corrupt = corruptSaved.get(key);
            if (corrupt != null) throw corrupt;
            LevelChunkSection section = savedSections.get(key);
            return new LevelChunkSection(section.getStates().copy(), section.getBiomes());
        }
        /** Generation fails at and above this cube Y (null: never). */
        @Nullable Integer failAtY;

        @Override public LevelChunkSection generate(int x, int y, int z) {
            if (failure != null) throw failure;
            if (failAtY != null && y >= failAtY) throw new IllegalStateException("no generation at " + y);
            generated++;
            return marked(GENERATED);
        }
        @Override public int skyTop(int x, int z) { return 70; }
        @Nullable @Override public Holder<Biome> biome(int x, int y, int z) { return surfaceBiome; }
        @Nullable @Override public Cube live(long key) { return live.get(key); }
        @Nullable @Override public int[] liveTops(int cx, int cz) { return null; }
        @Override public void onServerThread(Runnable task) { task.run(); }
    }

    private static ZoomTileData tile(Fake world, int cap) throws Exception {
        CompletableFuture<ZoomTileData> future = ZoomSource.tile(world, 0, 0, cap);
        return future.get(30, TimeUnit.SECONDS);
    }

    private static BlockState marker(ZoomTileData data, int y, int dx, int dz) {
        return data.states()[ZoomTileData.index(data.minY(), y, dx, dz)].get(0, 0, 0);
    }

    @Test void eachCubeComesLiveThenSavedThenGenerated() throws Exception {
        Fake world = new Fake();
        Cube live = new Cube(0, 4, 0, marked(LIVE));
        world.live.put(live.key, live);
        world.save(0, 4, 0, marked(SAVED), true);
        world.save(1, 4, 0, marked(SAVED), true);
        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status());
        assertEquals(4, data.minY());
        assertEquals(5, data.maxY());
        assertEquals(LIVE, marker(data, 4, 0, 0), "a loaded cube, unsaved edits and all");
        assertEquals(SAVED, marker(data, 4, 1, 0), "a saved one");
        assertEquals(GENERATED, marker(data, 4, -1, 0), "the rest generated");
        // 3x3 columns of two cubes, less the two that were had, plus the 3x3 roof cubes at maxY + 1 for the anti-xray
        // filter's top boundary (nothing live or saved there either, so they are generated too).
        assertEquals(25, world.generated);
    }

    @Test void overlappingHalosReusePristineGenerationAndStillPreferWorldEdits() throws Exception {
        var cache = new ZoomSource.GeneratedTerrain(128);
        Fake world = new Fake() {
            @Override public LevelChunkSection generate(int x, int y, int z) {
                return cache.section(CubeKey.pack(x, y, z), () -> super.generate(x, y, z));
            }
        };
        var firstTile = tile(world, 12);
        assertEquals(27, world.generated);
        world.save(0, 4, 0, marked(SAVED), false);
        Cube live = new Cube(1, 4, 0, marked(LIVE));
        world.live.put(live.key, live);
        var next = ZoomSource.tile(world, 1, 0, 12).get(30, TimeUnit.SECONDS);
        assertNotSame(firstTile.biomes()[ZoomTileData.index(4, 5, 0, 0)], next.biomes()[ZoomTileData.index(4, 5, -1, 0)]);
        assertEquals(36, world.generated, "only the new strip of three columns and their roofs");
        assertEquals(LIVE, marker(next, 4, 0, 0));
        assertEquals(SAVED, marker(next, 4, -1, 0));
        int[] first = cache.skyTops(0, () -> new int[256]);
        first[0] = 100;
        assertEquals(0, cache.skyTops(0, () -> { throw new AssertionError("cached"); })[0]);
    }

    @Test void aSnapshotNeverTouchesTheWorldsCubes() throws Exception {
        Fake world = new Fake();
        Cube live = new Cube(0, 4, 0, marked(LIVE));
        world.live.put(live.key, live);
        ZoomTileData data = tile(world, 12);
        // A copy: the loaded cube is never shared, and nothing was put in the world or saved (the World can't).
        assertNotSame(live.section.getStates(), data.states()[ZoomTileData.index(4, 4, 0, 0)]);
        assertEquals(1, world.live.size());
        assertTrue(world.saved.isEmpty());
        live.section.setBlockState(0, 0, 0, Blocks.AIR.defaultBlockState());
        assertEquals(LIVE, marker(data, 4, 0, 0));
    }

    @Test void editedCubesAboveRaiseTheRangeAndUntouchedOnesDoNot() throws Exception {
        Fake world = new Fake();
        world.save(0, 9, 0, marked(SAVED), true);
        assertEquals(5, tile(world, 12).maxY(), "untouched");
        world.save(1, 9, 0, marked(SAVED), false);
        assertEquals(5, tile(world, 12).maxY(), "neighbor build does not inflate column (0,0)'s own range");
        world.save(0, 9, 0, marked(SAVED), false);
        assertEquals(9, tile(world, 12).maxY(), "a saved build in the column raises its range");
        Fake live = new Fake();
        Cube tower = new Cube(0, 8, 0, marked(LIVE));
        tower.edited = true;
        live.live.put(tower.key, tower);
        assertEquals(8, tile(live, 12).maxY(), "a live build in the column raises its range");
        assertEquals(LIVE, marker(tile(live, 12), 8, 0, 0));
    }

    @Test void aTilePastTheCapClampsVerticallyInsteadOfLeavingTallHole() throws Exception {
        Fake world = new Fake();
        world.save(0, 30, 0, marked(SAVED), false);
        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status(), "tall column clamps vertically instead of returning TALL");
        assertEquals(12, data.height(), "clamped height matches cap");
        assertNotNull(data.topHalo(), "clamped top carries reduced halo for seamless lighting");
    }

    @Test void pendingDataIsAskedForAgainLater() throws Exception {
        Fake world = new Fake();
        world.failure = new MissingTerrainException("downloading tile");
        assertEquals(ZoomTileData.Status.PENDING, tile(world, 12).status());
        world.failure = new IllegalStateException("broken");
        assertEquals(ZoomTileData.Status.FAILED, tile(world, 12).status());
    }

    @Test void oresNoFaceShowsTakeTheRocksIdAndTopsFoldInBuilds() throws Exception {
        Fake world = new Fake();
        // A cube of stone with an ore sealed in its middle, and a build reaching Y 79 in the next column.
        LevelChunkSection rock = new LevelChunkSection(biomes);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) rock.setBlockState(x, y, z, Blocks.STONE.defaultBlockState());
        rock.setBlockState(8, 8, 8, Blocks.DIAMOND_ORE.defaultBlockState());
        rock.setBlockState(8, 15, 3, Blocks.DIAMOND_ORE.defaultBlockState());
        Cube live = new Cube(0, 4, 0, rock);
        world.live.put(live.key, live);
        LevelChunkSection build = new LevelChunkSection(biomes);
        build.setBlockState(5, 15, 5, Blocks.OAK_PLANKS.defaultBlockState());
        world.save(1, 4, 0, build, false);
        ZoomTileData data = tile(world, 12);
        var cube = data.states()[ZoomTileData.index(4, 4, 0, 0)];
        assertEquals(Blocks.STONE.defaultBlockState(), cube.get(8, 8, 8), "sealed in");
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), cube.get(8, 15, 3), "air above it shows it");
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), live.section.getBlockState(8, 8, 8), "the world's own cube keeps it");
        assertTrue(data.hidden() > 0);
        // The east column's tops: 70 from the generator, 79 where the build stands.
        int[] east = data.tops()[1 * 3 + 2];
        assertEquals(79, east[5 << 4 | 5]);
        assertEquals(70, east[3 << 4 | 3]);
    }

    @Test void slabsStairsFencesAndRoofBlocksKeepExposedBlocksVisible() throws Exception {
        Fake world = new Fake();
        // Fill cubes 4 and 5 (the whole tile range) with stone; place real partial blocks beside/over ores and a roof at localY 15.
        LevelChunkSection lower = new LevelChunkSection(biomes);
        LevelChunkSection upper = new LevelChunkSection(biomes);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            lower.setBlockState(x, y, z, Blocks.STONE.defaultBlockState());
            upper.setBlockState(x, y, z, Blocks.STONE.defaultBlockState());
        }
        // Beside/under real non-full-cube blocks that still return canOcclude() == true:
        lower.setBlockState(2, 8, 2, Blocks.DIAMOND_ORE.defaultBlockState());
        lower.setBlockState(2, 9, 2, Blocks.OAK_SLAB.defaultBlockState());
        lower.setBlockState(4, 8, 2, Blocks.DIAMOND_ORE.defaultBlockState());
        lower.setBlockState(4, 9, 2, Blocks.OAK_STAIRS.defaultBlockState());
        lower.setBlockState(6, 8, 2, Blocks.DIAMOND_ORE.defaultBlockState());
        lower.setBlockState(6, 9, 2, Blocks.OAK_FENCE.defaultBlockState());
        lower.setBlockState(8, 8, 2, Blocks.DIAMOND_ORE.defaultBlockState());
        lower.setBlockState(8, 9, 2, Blocks.OAK_FENCE_GATE.defaultBlockState());
        // Truly sealed ore in stone:
        lower.setBlockState(10, 8, 2, Blocks.DIAMOND_ORE.defaultBlockState());
        // Roof block at localY 15 of the top cube (cube 5):
        upper.setBlockState(5, 15, 5, Blocks.DIAMOND_ORE.defaultBlockState());
        world.live.put(CubeKey.pack(0, 4, 0), new Cube(0, 4, 0, lower));
        world.live.put(CubeKey.pack(0, 5, 0), new Cube(0, 5, 0, upper));

        ZoomTileData data = tile(world, 12);
        var lowCube = data.states()[ZoomTileData.index(4, 4, 0, 0)];
        var highCube = data.states()[ZoomTileData.index(4, 5, 0, 0)];
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), lowCube.get(2, 8, 2), "under a slab");
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), lowCube.get(4, 8, 2), "under stairs");
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), lowCube.get(6, 8, 2), "under a fence");
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), lowCube.get(8, 8, 2), "under a fence gate");
        assertEquals(Blocks.STONE.defaultBlockState(), lowCube.get(10, 8, 2), "sealed in full stone");
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), highCube.get(5, 15, 5), "roof at localY 15 opens to sky");
    }

    @Test void liveBiomesAreCopiedWithoutFlattening() throws Exception {
        Fake world = new Fake();
        Holder<Biome> plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        Holder<Biome> desert = biomes.getHolderOrThrow(Biomes.DESERT);
        PalettedContainer<Holder<Biome>> biomeContainer = new PalettedContainer<>(biomes.asHolderIdMap(), plains, PalettedContainer.Strategy.SECTION_BIOMES);
        biomeContainer.set(2, 1, 3, desert);
        LevelChunkSection section = new LevelChunkSection(marked(LIVE).getStates().copy(), biomeContainer);
        Cube live = new Cube(0, 4, 0, section);
        world.live.put(live.key, live);

        ZoomTileData data = tile(world, 12);
        var copied = data.biomes()[ZoomTileData.index(4, 4, 0, 0)];
        assertEquals(plains, copied.get(0, 0, 0));
        assertEquals(desert, copied.get(2, 1, 3), "second biome preserved");
        // Mutating the live cube afterwards must not alter the snapshot.
        biomeContainer.set(2, 1, 3, plains);
        assertEquals(desert, copied.get(2, 1, 3), "snapshot is an independent copy");
    }

    @Test void corruptSavedTagsAboveAndInsideRangeAreSkipped() throws Exception {
        Fake world = new Fake();
        world.save(0, 9, 0, marked(SAVED), false);
        world.corruptSaved.put(CubeKey.pack(0, 9, 0), new IllegalArgumentException("corrupt above"));
        world.save(1, 4, 0, marked(SAVED), false);
        world.corruptSaved.put(CubeKey.pack(1, 4, 0), new IllegalArgumentException("corrupt inside"));

        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status());
        assertEquals(5, data.maxY(), "corrupt tag above did not raise range");
        assertEquals(GENERATED, marker(data, 4, 1, 0), "corrupt tag inside fell back to generator");
    }

    @Test void forestAndJungleBiomesGetTwoCanopyCubesWhenCapAllows() throws Exception {
        Fake plainsWorld = new Fake();
        plainsWorld.surfaceBiome = biomes.getHolderOrThrow(Biomes.PLAINS);
        assertEquals(5, tile(plainsWorld, 12).maxY(), "plains: 1 canopy cube");

        Fake forestWorld = new Fake();
        forestWorld.surfaceBiome = biomes.getHolderOrThrow(Biomes.FOREST);
        assertEquals(6, tile(forestWorld, 12).maxY(), "forest: 2 canopy cubes");
        assertEquals(5, tile(forestWorld, 2).maxY(), "tight cap keeps tile READY at 1 canopy cube");

        Fake jungleWorld = new Fake();
        jungleWorld.surfaceBiome = biomes.getHolderOrThrow(Biomes.JUNGLE);
        assertEquals(6, tile(jungleWorld, 12).maxY(), "jungle: 2 canopy cubes");

        Fake taigaWorld = new Fake();
        taigaWorld.surfaceBiome = biomes.getHolderOrThrow(Biomes.TAIGA);
        assertEquals(6, tile(taigaWorld, 12).maxY(), "taiga: 2 canopy cubes");
    }

    @Test void outsideRangeLiveHalosAreReducedToOpacityAndLightWithoutRealBlockIds() throws Exception {
        Fake world = new Fake();
        // Place diamond ore and glowstone in live cube ABOVE maxY (y = 6) and BELOW minY (y = 3).
        LevelChunkSection above = new LevelChunkSection(biomes);
        above.setBlockState(4, 0, 4, Blocks.DIAMOND_ORE.defaultBlockState(), false);
        above.setBlockState(5, 0, 5, Blocks.GLOWSTONE.defaultBlockState(), false);
        Cube liveAbove = new Cube(0, 6, 0, above);
        // Leave liveAbove.edited = false so it stays outside [minY=4, maxY=5] as topHalo!
        world.live.put(liveAbove.key, liveAbove);

        LevelChunkSection below = new LevelChunkSection(biomes);
        below.setBlockState(4, 15, 4, Blocks.DIAMOND_ORE.defaultBlockState(), false);
        Cube liveBelow = new Cube(0, 3, 0, below);
        world.live.put(liveBelow.key, liveBelow);

        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status());
        assertEquals(4, data.minY());
        assertEquals(5, data.maxY());
        assertNotNull(data.topHalo());
        assertNotNull(data.bottomHalo());

        // Center column index in 3x3 is 4: reduced halos are lossless packed (opacity<<4 | emission) byte arrays.
        byte[] topCenter = data.topHalo()[4];
        assertNotNull(topCenter);
        assertTrue(ZoomReducedHalo.isValid(topCenter));
        byte[] topDecoded = ZoomReducedHalo.decode(topCenter);
        int idxOre = (0 << 8) | (4 << 4) | 4;
        int idxGlow = (0 << 8) | (5 << 4) | 5;
        assertEquals(15, ZoomReducedHalo.opacity(topDecoded[idxOre]), "opacity preserved");
        assertEquals(0, ZoomReducedHalo.emission(topDecoded[idxOre]));
        assertEquals(15, ZoomReducedHalo.opacity(topDecoded[idxGlow]), "glowstone opacity preserved alongside emission");
        assertEquals(15, ZoomReducedHalo.emission(topDecoded[idxGlow]), "block light preserved");

        byte[] bottomCenter = data.bottomHalo()[4];
        assertNotNull(bottomCenter);
        byte[] bottomDecoded = ZoomReducedHalo.decode(bottomCenter);
        int idxBottomOre = (15 << 8) | (4 << 4) | 4;
        assertEquals(15, ZoomReducedHalo.opacity(bottomDecoded[idxBottomOre]));
    }

    @Test void retargetDuringSkylineStopsBeforeAnotherRowOrRoofAndDoesNotCachePartialTops() throws Exception {
        var samples = new java.util.concurrent.atomic.AtomicInteger();
        var cache = new ZoomSource.GeneratedTerrain(8);
        Fake world = new Fake() {
            @Override public int skyTop(int x, int z) { samples.incrementAndGet(); return 70; }
            @Override public int[] skyTops(int cx, int cz, java.util.function.BooleanSupplier cancelled) {
                return cache.skyTops(CubeKey.column(cx, cz), () -> super.skyTops(cx, cz, cancelled));
            }
        };
        var result = ZoomSource.tile(world, 0, 0, 12, () -> samples.get() > 0, () -> 1L, Runnable::run)
                .get(5, TimeUnit.SECONDS);
        assertEquals(ZoomTileData.Status.FAILED, result.data().status());
        assertEquals(16, samples.get());
        int[] fresh = world.skyTops(-1, -1, () -> false);
        assertEquals(256 + 16, samples.get());
        assertEquals(70, fresh[255]);
    }

    @Test void cancelledSnapshotSkipsLiveCopyAndGeneration() throws Exception {
        Fake world = new Fake();
        int[] copies = {0};
        var result = ZoomSource.tile(world, 0, 0, 12, () -> true, () -> 42L, r -> { copies[0]++; r.run(); })
                .get(5, TimeUnit.SECONDS);
        assertEquals(ZoomTileData.Status.FAILED, result.data().status());
        assertEquals(0, copies[0], "cancelled snapshot must not consume server-thread copy budget");
        assertEquals(0, world.generated, "cancelled snapshot must not generate cubes");
    }

    @Test void liveCubeWithUniformOrFullPaletteGrowthDuringAntiXrayLeavesLiveContainerUntouched() throws Exception {
        Fake world = new Fake();
        // Cube 4 (lower): uniform single-value palette filled entirely with DIAMOND_ORE!
        // Replacing buried ore with STONE forces palette growth (single-value -> linear -> ...) if mutated in place.
        PalettedContainer<BlockState> uniformOre = new PalettedContainer<>(
                net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY,
                Blocks.DIAMOND_ORE.defaultBlockState(),
                PalettedContainer.Strategy.SECTION_STATES);
        LevelChunkSection lower = new LevelChunkSection(uniformOre, new PalettedContainer<>(biomes.asHolderIdMap(), biomes.getHolderOrThrow(Biomes.PLAINS), PalettedContainer.Strategy.SECTION_BIOMES));
        Cube liveLower = new Cube(0, 4, 0, lower);
        world.live.put(liveLower.key, liveLower);
        // Surround center column (0,0) with solid stone cubes at y=4,5 so outer faces of liveLower are genuinely buried.
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            if (dx == 0 && dz == 0) continue;
            for (int cy = 4; cy <= 5; cy++) {
                PalettedContainer<BlockState> solid = new PalettedContainer<>(
                        net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY,
                        Blocks.STONE.defaultBlockState(),
                        PalettedContainer.Strategy.SECTION_STATES);
                LevelChunkSection sec = new LevelChunkSection(solid, new PalettedContainer<>(biomes.asHolderIdMap(), biomes.getHolderOrThrow(Biomes.PLAINS), PalettedContainer.Strategy.SECTION_BIOMES));
                world.live.put(CubeKey.pack(dx, cy, dz), new Cube(dx, cy, dz, sec));
            }
        }

        // Cube 5 (upper): 16 distinct solid blocks (full 4-bit linear palette!) + buried DIAMOND_ORE so adding STONE would resize to 5-bit HashMapPalette!
        BlockState[] sixteen = {
                Blocks.GRANITE.defaultBlockState(), Blocks.DIORITE.defaultBlockState(), Blocks.ANDESITE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(), Blocks.COBBLED_DEEPSLATE.defaultBlockState(), Blocks.POLISHED_GRANITE.defaultBlockState(),
                Blocks.POLISHED_DIORITE.defaultBlockState(), Blocks.POLISHED_ANDESITE.defaultBlockState(), Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(), Blocks.SPRUCE_PLANKS.defaultBlockState(), Blocks.BIRCH_PLANKS.defaultBlockState(),
                Blocks.JUNGLE_PLANKS.defaultBlockState(), Blocks.ACACIA_PLANKS.defaultBlockState(), Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                Blocks.DIAMOND_ORE.defaultBlockState()
        };
        LevelChunkSection upper = new LevelChunkSection(biomes);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            upper.setBlockState(x, y, z, sixteen[(x + z) & 15], false);
        }
        upper.setBlockState(8, 8, 8, Blocks.DIAMOND_ORE.defaultBlockState(), false);
        Cube liveUpper = new Cube(0, 5, 0, upper);
        world.live.put(liveUpper.key, liveUpper);

        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status());

        // Live containers MUST be completely untouched and uncorrupted!
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), liveLower.section.getBlockState(x, y, z),
                    "uniform live cube untouched at " + x + "," + y + "," + z);
        }
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), liveUpper.section.getBlockState(8, 8, 8),
                "full-palette live cube untouched");

        // Filtered output containers must hide the sealed diamond ore AND must not retain DIAMOND_ORE in the fresh palette!
        PalettedContainer<BlockState> outLower = data.states()[ZoomTileData.index(4, 4, 0, 0)];
        PalettedContainer<BlockState> outUpper = data.states()[ZoomTileData.index(4, 5, 0, 0)];
        assertEquals(Blocks.STONE.defaultBlockState(), outLower.get(8, 8, 8));
        assertEquals(Blocks.STONE.defaultBlockState(), outUpper.get(8, 8, 8));
        assertFalse(outLower.maybeHas(st -> st.is(Blocks.DIAMOND_ORE)),
                "freshly built output palette must not retain unused hidden DIAMOND_ORE entries");
    }

    @Test void unsavedLiveHighBuildMatchesSavedHighBuildClampParity() throws Exception {
        Fake world = new Fake();
        // Unsaved live edited cube at y=30 (well above minY=4 + cap=12).
        Cube highLive = new Cube(0, 30, 0, marked(LIVE));
        highLive.edited = true;
        world.live.put(highLive.key, highLive);

        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status(), "unsaved live high build clamps cleanly just like saved high build");
        assertEquals(12, data.height());
        assertNotNull(data.topHalo());
    }

    @Test void solidOverhangAboveMaxYOccludesRoofOreWhileOpenSkyExposesIt() throws Exception {
        Fake world = new Fake();
        LevelChunkSection lower = new LevelChunkSection(biomes);
        LevelChunkSection upper = new LevelChunkSection(biomes);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            lower.setBlockState(x, y, z, Blocks.STONE.defaultBlockState(), false);
            upper.setBlockState(x, y, z, Blocks.STONE.defaultBlockState(), false);
        }
        // Two ores at localY=15 of top cube (y=5): (4,15,4) under a solid overhang at y=6 localY=0, (8,15,8) under open sky!
        upper.setBlockState(4, 15, 4, Blocks.DIAMOND_ORE.defaultBlockState(), false);
        upper.setBlockState(8, 15, 8, Blocks.DIAMOND_ORE.defaultBlockState(), false);
        world.live.put(CubeKey.pack(0, 4, 0), new Cube(0, 4, 0, lower));
        world.live.put(CubeKey.pack(0, 5, 0), new Cube(0, 5, 0, upper));

        LevelChunkSection overhang = new LevelChunkSection(biomes);
        overhang.setBlockState(4, 0, 4, Blocks.STONE.defaultBlockState(), false);
        // Leave overhang.edited = false so it stays as topHalo above maxY=5!
        world.live.put(CubeKey.pack(0, 6, 0), new Cube(0, 6, 0, overhang));

        ZoomTileData data = tile(world, 12);
        var topCube = data.states()[ZoomTileData.index(4, 5, 0, 0)];
        assertEquals(Blocks.STONE.defaultBlockState(), topCube.get(4, 15, 4), "solid overhang in topHalo occludes roof ore");
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), topCube.get(8, 15, 8), "open sky above topHalo exposes roof ore");
    }

    @Test void slicedLiveCopyYieldsOnBudgetExpiryAndAbortsOnMidCopyEdit() throws Exception {
        Fake world = new Fake();
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            world.live.put(CubeKey.pack(dx, 4, dz), new Cube(dx, 4, dz, marked(LIVE)));
            world.live.put(CubeKey.pack(dx, 5, dz), new Cube(dx, 5, dz, marked(LIVE)));
        }

        // Part 1: budget expires after 1 cube per call -> requires multiple ticks, then succeeds!
        java.util.concurrent.BlockingQueue<ZoomSource.LiveCopyTask> q = new java.util.concurrent.LinkedBlockingQueue<>();
        var future1 = ZoomSource.tile(world, 0, 0, 12, 5L, () -> false, () -> 5L, q::add);
        ZoomSource.LiveCopyTask task1 = q.poll(5, TimeUnit.SECONDS);
        assertNotNull(task1);
        int steps = 0;
        while (!task1.step(() -> false)) {
            steps++;
            assertTrue(steps < 200, "bounded number of slices");
        }
        assertTrue(steps > 1, "sliced live copy yielded across multiple budget windows: steps=" + steps);
        var res1 = future1.get(5, TimeUnit.SECONDS);
        assertEquals(ZoomTileData.Status.READY, res1.data().status());
        assertEquals(5L, res1.revision());

        // Part 2: edit fires mid-copy (revision bumps 5 -> 6 between slices) -> aborts without torn snapshot!
        long[] rev = {5L};
        var future2 = ZoomSource.tile(world, 0, 0, 12, 5L, () -> false, () -> rev[0], q::add);
        ZoomSource.LiveCopyTask task2 = q.poll(5, TimeUnit.SECONDS);
        assertNotNull(task2);
        assertFalse(task2.step(() -> false), "first slice yields before finishing");
        rev[0] = 6L; // live edit fires mid-copy!
        assertTrue(task2.step(() -> true), "mid-copy revision change aborts immediately");
        var res2 = future2.get(5, TimeUnit.SECONDS);
        assertEquals(ZoomTileData.Status.FAILED, res2.data().status(), "torn mid-copy snapshot rejected cleanly");
    }

    private static LevelChunkSection stone() {
        LevelChunkSection section = new LevelChunkSection(biomes);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            section.setBlockState(x, y, z, Blocks.STONE.defaultBlockState(), false);
        }
        return section;
    }

    @Test void aSavedHighCubeWhoseLoadedCopyIsNowAirDoesNotRaiseTheRange() throws Exception {
        Fake world = new Fake();
        world.save(0, 30, 0, marked(SAVED), false);
        ZoomTileData staleTall = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, staleTall.status());
        assertEquals(12, staleTall.height(), "the stale save alone raises the range to the cap");
        // The build was mined away: loaded, edited, and all air now. Its live contents win over the stale save.
        Cube mined = new Cube(0, 30, 0, new LevelChunkSection(biomes));
        mined.edited = true;
        world.live.put(mined.key, mined);
        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status());
        assertEquals(5, data.maxY());
    }

    @Test void aSavedHighBuildRaisesTheRangeLoadedOrNot() throws Exception {
        Fake world = new Fake();
        world.save(0, 8, 0, marked(SAVED), false);
        assertEquals(8, tile(world, 12).maxY());
        // Loaded again (edited is restored from the save) and still built: the live copy decides, and it still counts.
        Cube loaded = new Cube(0, 8, 0, marked(LIVE));
        loaded.edited = true;
        world.live.put(loaded.key, loaded);
        ZoomTileData data = tile(world, 12);
        assertEquals(8, data.maxY());
        assertEquals(LIVE, marker(data, 8, 0, 0), "served from the loaded copy");
    }

    /** Stone cubes 4 and 5 in the middle column, with a diamond ore at the top face of cube 5 under (8, 16, 8). */
    private static Fake roofWorld() {
        Fake world = new Fake();
        LevelChunkSection upper = stone();
        upper.setBlockState(8, 15, 8, Blocks.DIAMOND_ORE.defaultBlockState(), false);
        world.live.put(CubeKey.pack(0, 4, 0), new Cube(0, 4, 0, stone()));
        world.live.put(CubeKey.pack(0, 5, 0), new Cube(0, 5, 0, upper));
        return world;
    }

    private static BlockState roofOre(ZoomTileData data) {
        return data.states()[ZoomTileData.index(data.minY(), 5, 0, 0)].get(8, 15, 8);
    }

    @Test void theRoofAboveTheTileIsTheAuthoritativeCubeLiveSavedOrGenerated() throws Exception {
        // Generated air above: genuinely open, so the ore shows.
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), roofOre(tile(roofWorld(), 12)));

        // A solid saved (untouched, so not raising the range) cube above: the ore is sealed and hidden.
        Fake saved = roofWorld();
        saved.save(0, 6, 0, stone(), true);
        ZoomTileData data = tile(saved, 12);
        assertEquals(5, data.maxY(), "an untouched save never raises the range");
        assertEquals(Blocks.STONE.defaultBlockState(), roofOre(data), "a saved solid roof occludes");

        saved.corruptSaved.put(CubeKey.pack(0, 6, 0), new IllegalArgumentException("unreadable roof"));
        assertEquals(Blocks.STONE.defaultBlockState(), roofOre(tile(saved, 12)), "generated air cannot replace an unreadable save");

        // The cube above can't be had (generation fails there): unknown counts as occluding.
        Fake unknown = roofWorld();
        unknown.failAtY = 6;
        ZoomTileData blind = tile(unknown, 12);
        assertEquals(ZoomTileData.Status.READY, blind.status());
        assertEquals(Blocks.STONE.defaultBlockState(), roofOre(blind), "an unknown roof occludes");

        // Loaded and empty above: all air, so the ore shows (no generation needed).
        Fake loadedAir = roofWorld();
        loadedAir.failAtY = 6;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            loadedAir.live.put(CubeKey.pack(dx, 6, dz), new Cube(dx, 6, dz, new LevelChunkSection(biomes)));
        }
        assertEquals(Blocks.DIAMOND_ORE.defaultBlockState(), roofOre(tile(loadedAir, 12)), "loaded air above is open");
    }

    @Test void aRealTilesWirePaletteNeverCarriesAHiddenOreId() throws Exception {
        Fake world = new Fake();
        LevelChunkSection rock = stone();
        rock.setBlockState(8, 8, 8, Blocks.DIAMOND_ORE.defaultBlockState(), false);
        world.live.put(CubeKey.pack(0, 4, 0), new Cube(0, 4, 0, rock));
        world.live.put(CubeKey.pack(0, 5, 0), new Cube(0, 5, 0, stone()));
        ZoomTileData data = tile(world, 12);
        assertEquals(ZoomTileData.Status.READY, data.status());
        byte[] body = ZoomWire.encodeTile(data, 1L).body();
        int ore = net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.getId(Blocks.DIAMOND_ORE.defaultBlockState());
        int rockId = net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.getId(Blocks.STONE.defaultBlockState());
        List<java.util.Set<Integer>> sections = WirePalettes.sections(body);
        assertFalse(sections.isEmpty());
        boolean sawRock = false;
        for (int i = 0; i < sections.size(); i++) {
            assertFalse(sections.get(i).contains(ore), "section " + i + " leaks the hidden ore's id on the wire");
            sawRock |= sections.get(i).contains(rockId);
        }
        assertTrue(sawRock, "the parser does see the served stone");
    }

    @Test void unloadedNeighborhoodSkipsServerThreadLiveCopyHop() throws Exception {
        Fake world = new Fake() {
            @Override public boolean hasLoadedIn(int minX, int maxX, int minZ, int maxZ) { return false; }
        };
        int[] serverHops = {0};
        ZoomSource.SnapshotResult res = ZoomSource.tile(world, 0, 0, 12, 4, 7L,
                () -> false, () -> 7L, task -> {
                    serverHops[0]++;
                    while (!task.step(() -> true)) {}
                }).get(10, TimeUnit.SECONDS);

        assertEquals(0, serverHops[0], "unloaded 3x3 neighborhood skips the server-thread LiveCopyJob hop completely");
        assertEquals(7L, res.revision());
        assertEquals(ZoomTileData.Status.READY, res.data().status());
        assertEquals(4, res.data().minY());
        assertEquals(5, res.data().maxY());
        assertEquals(GENERATED, marker(res.data(), 4, 0, 0));
    }

    @Test void sheerCliffClampsAroundFocusCyWithoutInflatingFlatNeighbor() throws Exception {
        Fake world = new Fake() {
            @Override public int lowestTop(int cx, int cz) { return (cx == 0 && cz == 0) ? 0 : 64; }
            @Override public int highestTop(int cx, int cz) { return (cx == 0 && cz == 0) ? 320 : 70; }
            @Override public boolean hasLoadedIn(int minX, int maxX, int minZ, int maxZ) { return false; }
        };

        // Sheer 320-block cliff at (0, 0) focused at cy=10 (Y=160): clamps to [4, 15] (12 cubes) with both reduced halos!
        ZoomTileData cliff = ZoomSource.tile(world, 0, 0, 12, 10).get(10, TimeUnit.SECONDS);
        assertEquals(ZoomTileData.Status.READY, cliff.status());
        assertEquals(12, cliff.height());
        assertEquals(4, cliff.minY());
        assertEquals(15, cliff.maxY());
        assertNotNull(cliff.topHalo(), "top clamped edge produces reduced top halo");
        assertNotNull(cliff.bottomHalo(), "bottom clamped edge produces reduced bottom halo");

        // Adjacent flat column (1, 0) keeps its own compact [4, 5] range instead of inheriting the neighbor cliff!
        ZoomTileData flatNeighbor = ZoomSource.tile(world, 1, 0, 12, 4).get(10, TimeUnit.SECONDS);
        assertEquals(ZoomTileData.Status.READY, flatNeighbor.status());
        assertEquals(4, flatNeighbor.minY());
        assertEquals(5, flatNeighbor.maxY());
    }
}

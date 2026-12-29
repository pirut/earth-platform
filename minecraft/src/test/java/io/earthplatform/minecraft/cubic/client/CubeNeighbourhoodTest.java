package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;
import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.compat.GrassierGrassCompat;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a mod that meshes a cube's blocks itself, such as Grassier Grass, reads of a cube far above the chunk's own sections. */
class CubeNeighbourhoodTest {
    /** A cube at Y 1600, with its ground on its fourth layer. */
    private static final int CY = 100, GROUND = (CY << 4) + 3;
    private static final ColorResolver TINT = (biome, x, z) -> biome == biome(Biomes.PLAINS).value() ? 0x204060 : 0xA0C0E0;

    private ClientLevel level;
    private ClientCubeWorld world;

    @BeforeAll static void bootstrap() { SurfacePacketFixtures.biomes(); }

    private static Holder<Biome> biome(ResourceKey<Biome> key) { return SurfacePacketFixtures.biomes().getHolderOrThrow(key); }

    @BeforeEach void worldWithoutAGame() throws Exception {
        level = hollow(ClientLevel.class);
        set(ClientLevel.class, level, "effects", new DimensionSpecialEffects.OverworldEffects());
        // The constructors were skipped: no columns are kept in chunks.
        ((CubicLevel) level).earthplatform$keepInChunks(1, 1, 0, 0);
        world = hollow(ClientCubeWorld.class);
        set(CubeWorld.class, world, "level", level);
        set(CubeWorld.class, world, "owner", Thread.currentThread());
        set(CubeWorld.class, world, "cubes", new Long2ObjectOpenHashMap<Cube>());
        set(CubeWorld.class, world, "tops", new Long2ObjectOpenHashMap<int[]>());
        set(CubeWorld.class, world, "sharedTops", new ConcurrentHashMap<Long, int[]>());
        set(ClientCubeWorld.class, world, "client", level);
        set(ClientCubeWorld.class, world, "renderer", new CubeRenderer(world));
        ((CubicLevel) level).earthplatform$setCubes(world);
    }

    @SuppressWarnings("unchecked") private static <T> T hollow(Class<T> type) throws Exception {
        Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (T) ((sun.misc.Unsafe) field.get(null)).allocateInstance(type);
    }

    private static Object get(Class<?> owner, Object target, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @SuppressWarnings("unchecked") private Cube load(int x, int y, int z, ResourceKey<Biome> biome, boolean ground) throws Exception {
        LevelChunkSection section = new LevelChunkSection(SurfacePacketFixtures.biomes());
        section.fillBiomesFromNoise((qx, qy, qz, sampler) -> biome(biome), null, 0, 0, 0);
        if (ground) for (int by = 0; by <= 3; by++) for (int bz = 0; bz < 16; bz++) for (int bx = 0; bx < 16; bx++)
            section.setBlockState(bx, by, bz, (by == 3 ? Blocks.GRASS_BLOCK : Blocks.STONE).defaultBlockState(), false);
        Cube cube = new Cube(x, y, z, section);
        ((Long2ObjectOpenHashMap<Cube>) get(CubeWorld.class, world, "cubes")).put(cube.key, cube);
        int[] tops = new int[256];
        Arrays.fill(tops, GROUND);
        ((Long2ObjectOpenHashMap<int[]>) get(CubeWorld.class, world, "tops")).put(CubeKey.column(x, z), tops);
        return cube;
    }

    private static BlockState state(Cube cube, int x, int y, int z) { return cube.section.getBlockState(x, y, z); }

    @Test void aWorkerReadsTheCubesBlocksLightAndTint() throws Exception {
        load(0, CY, 0, Biomes.PLAINS, true);
        load(1, CY, 0, Biomes.DESERT, true).section.setBlockState(0, 4, 8, Blocks.TORCH.defaultBlockState(), false);
        Supplier<BlockAndTintGetter> blocks = world.renderer.neighbourhood(CubeKey.pack(0, CY, 0));
        assertNotNull(blocks);
        CompletableFuture.runAsync(() -> {
            BlockAndTintGetter view = blocks.get();
            assertTrue(view.getBlockState(new BlockPos(5, GROUND, 8)).is(Blocks.GRASS_BLOCK));
            assertTrue(view.getBlockState(new BlockPos(5, GROUND + 1, 8)).isAir());
            assertTrue(view.getBlockState(new BlockPos(16, GROUND + 1, 8)).is(Blocks.TORCH), "the cube beside it");
            assertEquals(15, view.getBrightness(LightLayer.SKY, new BlockPos(5, GROUND + 1, 8)));
            assertEquals(0, view.getBrightness(LightLayer.SKY, new BlockPos(5, GROUND - 1, 8)));
            assertEquals(13, view.getBrightness(LightLayer.BLOCK, new BlockPos(15, GROUND + 1, 8)), "a torch one block off");
            assertEquals(0x204060, view.getBlockTint(new BlockPos(3, GROUND, 8), TINT), "plains alone");
            int border = view.getBlockTint(new BlockPos(15, GROUND, 8), TINT) >> 16 & 255;
            assertTrue(border > 0x20 && border < 0xA0, "blended at the border: " + border);
        }).get();
    }

    @Test void theBlocksAreThoseOfTheMomentItWasAskedFor() throws Exception {
        Cube cube = load(0, CY, 0, Biomes.PLAINS, true);
        long key = CubeKey.pack(0, CY, 0);
        BlockPos pos = new BlockPos(5, GROUND, 8);
        Supplier<BlockAndTintGetter> before = world.renderer.neighbourhood(key);
        BlockState old = cube.set(5, 3, 8, Blocks.DIRT.defaultBlockState(), false);
        world.renderer.blockChanged(pos, old, state(cube, 5, 3, 8));
        assertTrue(before.get().getBlockState(pos).is(Blocks.GRASS_BLOCK));
        assertTrue(world.renderer.neighbourhood(key).get().getBlockState(pos).is(Blocks.DIRT));
        assertNull(world.renderer.neighbourhood(CubeKey.pack(7, CY, 7)), "no cube there");
    }

    @Test void grassierGrassIsHandedTheCubeInsteadOfTheChunk() throws Exception {
        load(0, CY, 0, Biomes.PLAINS, true);
        SectionPos section = SectionPos.of(0, CY, 0);
        assertTrue(GrassierGrassCompat.inCubes(level, section));
        assertNull(GrassierGrassCompat.region(level, section), "the mod is not here, so nothing would read it");
        RenderChunkRegion region = GrassierGrassCompat.region(level, world.renderer.neighbourhood(CubeKey.pack(0, CY, 0)));
        assertNotNull(region);
        BlockAndTintGetter view = GrassierGrassCompat.view(region);
        assertNotSame(region, view);
        assertTrue(view.getBlockState(new BlockPos(5, GROUND, 8)).is(Blocks.GRASS_BLOCK));
        assertNull(world.renderer.neighbourhood(CubeKey.pack(7, CY, 7)), "a cube that is gone is asked for again");
    }

    @Test void columnsKeptInChunksAndOrdinaryLevelsAreLeftToTheMod() throws Exception {
        ((CubicLevel) level).earthplatform$keepInChunks(0, 0, 0, 0);
        assertFalse(GrassierGrassCompat.inCubes(level, SectionPos.of(0, CY, 0)));
        assertNull(GrassierGrassCompat.mayHaveGrass(level, SectionPos.asLong(0, CY, 0)));
        ((CubicLevel) level).earthplatform$keepInChunks(1, 1, 0, 0);
        assertEquals(false, GrassierGrassCompat.mayHaveGrass(level, SectionPos.asLong(0, CY, 0)), "no cube, no grass, and no crash");
        ((CubicLevel) level).earthplatform$setCubes(null);
        assertFalse(GrassierGrassCompat.inCubes(level, SectionPos.of(0, CY, 0)));
        assertNull(GrassierGrassCompat.mayHaveGrass(level, SectionPos.asLong(0, CY, 0)));
    }
}

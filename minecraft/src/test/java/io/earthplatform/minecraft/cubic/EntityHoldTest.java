package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import javax.annotation.Nullable;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Issue 275: a Create Aeronautics plane ignored its control surfaces in the cubic level. A bearing's moving
 * sails are a contraption entity in the ship's Sable plot, a column kept in real chunks with no cubes. The hold for
 * entities in unloaded cubes caught it every tick, so it never ran the first server tick where Sable adds its sails
 * to the ship's lift and drag. Kept columns are never held; cubic columns still are.
 */
class EntityHoldTest {
    private static final int PLOT_CHUNK = 1_280_000;
    private static Registry<Biome> biomes;

    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> registry.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        biomes = registry.freeze();
    }

    /** A level with these cubes whose columns from chunk 1,280,000 on both axes are kept in real chunks, as Sable's plots are. */
    private static CubicLevel level(@Nullable CubeWorld cubes) {
        return new CubicLevel() {
            @Override public CubeWorld earthplatform$cubes() { return cubes; }
            @Override public void earthplatform$setCubes(CubeWorld c) {}
            @Override public void earthplatform$keepInChunks(int minX, int minZ, int maxX, int maxZ) {}
            @Override public boolean earthplatform$keptInChunks(int chunkX, int chunkZ) { return chunkX >= PLOT_CHUNK && chunkZ >= PLOT_CHUNK; }
        };
    }

    @Test void plotEntitiesTickWhileUnloadedCubesStillHold() {
        CubeWorld cubes = new CubeWorld(null) {
            @Override protected int baselineTop(int x, int z) { return 0; }
            @Override public void blockChanged(BlockPos pos) {}
        };
        CubicLevel cubic = level(cubes);
        int plot = PLOT_CHUNK << 4;

        // A ship's contraption in its plot, at the plot's mid height: no cube there, and there never will be one.
        assertFalse(EntityHold.waits(cubic, plot + 34, 131, plot + 34));

        // Over the Earth's own columns an entity waits until its cube and the one under it are loaded.
        assertTrue(EntityHold.waits(cubic, 34, 128, 34));
        cubes.adopt(new Cube(2, 8, 2, new LevelChunkSection(biomes)));
        assertTrue(EntityHold.waits(cubic, 34, 128, 34), "the cube under it is still missing");
        cubes.adopt(new Cube(2, 7, 2, new LevelChunkSection(biomes)));
        assertFalse(EntityHold.waits(cubic, 34, 128, 34));
    }

    @Test void nonCubicLevelsNeverHold() {
        assertFalse(EntityHold.waits(level(null), 34, 131, 34));
    }
}

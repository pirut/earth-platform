package io.earthplatform.minecraft.cubic.gen;

import io.earthplatform.minecraft.EarthPlatformMod;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Lets other mods add to cubes as they are generated, so what they add is part of the terrain from the first time
 * anyone sees it, instead of being placed after the cube loads. Engine copy of Chunks3's {@code CubeDecorators}
 * (pirut/mc-mods#158); mods use it through {@link io.earthplatform.api.EarthPlaces#decorateCubes}.
 *
 * <p>A decorator runs on the cube workers, once for every cube generated (never for a cube read from the save), right
 * after the generator made it and before it is in the level. It must be fast, thread-safe and deterministic: an
 * unedited cube is not saved but made again the same way the next time it is needed.
 */
public final class CubeDecorators {
    /** Adds to one freshly generated cube. */
    @FunctionalInterface
    public interface Decorator {
        void decorate(ServerLevel level, int cubeX, int cubeY, int cubeZ, LevelChunkSection section, List<CompoundTag> blockEntities, Ground ground);
    }

    /** Generated ground heights. */
    @FunctionalInterface
    public interface Ground {
        /** The top solid block of a column's generated ground. May wait for map data (cube workers only). */
        int surfaceY(int x, int z);
    }

    private static final List<Decorator> DECORATORS = new CopyOnWriteArrayList<>();

    private CubeDecorators() {}

    /** Adds a decorator for every Earth world from now on. Call it once, during mod setup. */
    public static void register(Decorator decorator) {
        DECORATORS.add(java.util.Objects.requireNonNull(decorator, "decorator"));
    }

    /** Whether any decorator is registered. */
    public static boolean any() {
        return !DECORATORS.isEmpty();
    }

    /** Engine: runs every decorator on a freshly generated cube; a decorator's failure is logged and skipped. */
    public static void apply(ServerLevel level, int cubeX, int cubeY, int cubeZ, LevelChunkSection section, List<CompoundTag> blockEntities, Ground ground) {
        for (Decorator decorator : DECORATORS) {
            try {
                decorator.decorate(level, cubeX, cubeY, cubeZ, section, blockEntities, ground);
            } catch (RuntimeException failure) {
                EarthPlatformMod.LOGGER.error("Cube decorator {} failed on cube {} {} {}; skipping it", decorator.getClass().getName(),
                        cubeX, cubeY, cubeZ, failure);
            }
        }
    }
}

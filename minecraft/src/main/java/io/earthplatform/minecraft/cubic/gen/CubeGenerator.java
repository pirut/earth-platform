package io.earthplatform.minecraft.cubic.gen;

import io.earthplatform.minecraft.cubic.CubeCodec;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluid;

/**
 * Deterministic cube source. Implementations are called from several worker threads at once and
 * must return identical cubes for the same seed, so unedited cubes never need saving.
 */
public interface CubeGenerator {
    String id();
    LevelChunkSection generate(int cubeX, int cubeY, int cubeZ);
    /**
     * The same cube, adding what it starts with beyond blocks: block entity tags (spawners, loot
     * chests) to {@code blockEntities} and entity tags (chest minecarts) to {@code entities}, both
     * at absolute positions inside the cube.
     */
    default LevelChunkSection generate(int cubeX, int cubeY, int cubeZ, List<CompoundTag> blockEntities, List<CompoundTag> entities) {
        return generate(cubeX, cubeY, cubeZ);
    }
    /**
     * The same cube, also collecting scheduled block and fluid ticks emitted by generated structures
     * (at absolute real positions inside the cube) so the server can dispatch them once neighbors load.
     */
    default LevelChunkSection generate(int cubeX, int cubeY, int cubeZ, List<CompoundTag> blockEntities, List<CompoundTag> entities,
                                       List<CubeCodec.PendingTick<Block>> blockTicks, List<CubeCodec.PendingTick<Fluid>> fluidTicks) {
        return generate(cubeX, cubeY, cubeZ, blockEntities, entities);
    }
    /** The nearest generated structure of a kind (a structure id) within {@code radius} chunks, or null. Slow; call off-thread. */
    default @javax.annotation.Nullable net.minecraft.core.BlockPos locate(java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> structure, int x, int z, int radius) { return null; }
    /** Starts of this world's structures reaching a chunk column, at real heights. */
    default List<net.minecraft.world.level.levelgen.structure.StructureStart> structureStarts(int chunkX, int chunkZ) { return List.of(); }
    /** The same, only of wanted structures; laying out only the structures that could be wanted where it can. */
    default List<net.minecraft.world.level.levelgen.structure.StructureStart> structureStarts(int chunkX, int chunkZ,
            java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> wanted) {
        return structureStarts(chunkX, chunkZ).stream().filter(start -> wanted.test(start.getStructure())).toList();
    }
    /** The same, as a mob spawn's probe (true) or a lookup for a structure (false), which share the work queued aside differently. */
    default List<net.minecraft.world.level.levelgen.structure.StructureStart> structureStarts(int chunkX, int chunkZ,
            java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> wanted, boolean probe) {
        return structureStarts(chunkX, chunkZ, wanted);
    }
    /** One structure's start in a chunk at real heights, or null. */
    default @javax.annotation.Nullable net.minecraft.world.level.levelgen.structure.StructureStart structureStart(net.minecraft.world.level.levelgen.structure.Structure structure, int chunkX, int chunkZ) { return null; }
    /** The same, as a mob spawn's probe (true) or a lookup for a structure (false), which share the work queued aside differently. */
    default @javax.annotation.Nullable net.minecraft.world.level.levelgen.structure.StructureStart structureStart(net.minecraft.world.level.levelgen.structure.Structure structure, int chunkX, int chunkZ, boolean probe) {
        return structureStart(structure, chunkX, chunkZ);
    }
    /** Server thread: whether a chunk column's structures are known, so lookups there answer right; asks for them aside until they are. */
    default boolean structuresReady(int chunkX, int chunkZ) { return true; }
    /** A start of a structure in a chunk as /place structure makes one, in any biome, at real heights; null where it cannot start. */
    default @javax.annotation.Nullable net.minecraft.world.level.levelgen.structure.StructureStart placedStructure(net.minecraft.world.level.levelgen.structure.Structure structure, int chunkX, int chunkZ) { return null; }
    /** The chunk generator vanilla structure code sees this world through, at real heights, or null where it has none. */
    default @javax.annotation.Nullable net.minecraft.world.level.chunk.ChunkGenerator structureView() { return null; }
    /**
     * The nearest biome passing a test, searched as vanilla's /locate biome does: columns every {@code step} blocks
     * spiralling out to {@code radius}, the ground's biome first, then the caves under it. Null where there is none.
     */
    default @javax.annotation.Nullable com.mojang.datafixers.util.Pair<net.minecraft.core.BlockPos, net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>> findBiome(
            java.util.function.Predicate<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>> biomes, net.minecraft.core.BlockPos from, int radius, int step) { return null; }
    /** What structures reach a block, for checking. */
    default String structuresAt(int x, int y, int z) { return ""; }
    /** The biome generated at a block, worked out without generating its cube, or null if unknown. */
    default @javax.annotation.Nullable net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome(int x, int y, int z) { return null; }
    /** Called once the server level the cubes are for exists, before any cube generates there. */
    default void attach(ServerLevel level) {}
    /** The world closes: drop work queued for it. */
    default void detach() {}
    /** A cube was read from the save rather than generated. */
    default void loaded(int cubeX, int cubeY, int cubeZ) {}
    /** Generated ground height (top solid block) for a column. */
    int surfaceY(int x, int z);

    /** What {@link #surfaceYIfKnown} answers for a column whose ground is not worked out yet. */
    int UNKNOWN_Y = Integer.MIN_VALUE;

    /**
     * {@link #surfaceY} where it can be answered without waiting, else {@link #UNKNOWN_Y}. For the
     * server thread: a generator that reads map data for {@link #surfaceY} may wait on a download
     * there, and must override this to answer only from what it already holds.
     */
    default int surfaceYIfKnown(int x, int z) { return surfaceY(x, z); }
    /**
     * Lowest generated ground of a 16 by 16 cube column, for telling which cubes lie buried under it. Slow the first
     * time for a column; call off-thread.
     */
    default int lowestGround(int cubeX, int cubeZ) {
        int low = Integer.MAX_VALUE;
        for (int i = 0; i < 256; i++) low = Math.min(low, surfaceY((cubeX << 4) + (i & 15), (cubeZ << 4) + (i >> 4)));
        return low;
    }
    /** Lowest ground or water top of a cube column: the sea, not its bed. Slow on first use; call off-thread. */
    default int lowestSurface(int cubeX, int cubeZ) {
        int low = Integer.MAX_VALUE;
        for (int i = 0; i < 256; i++) {
            int x = (cubeX << 4) + (i & 15), z = (cubeZ << 4) + (i >> 4);
            low = Math.min(low, Math.max(surfaceY(x, z), waterY(x, z)));
        }
        return low;
    }
    /** Highest ground or water top of a cube column. Slow on first use; call off-thread. */
    default int highestSurface(int cubeX, int cubeZ) {
        int high = Integer.MIN_VALUE;
        for (int i = 0; i < 256; i++) {
            int x = (cubeX << 4) + (i & 15), z = (cubeZ << 4) + (i >> 4);
            high = Math.max(high, Math.max(surfaceY(x, z), waterY(x, z)));
        }
        return high;
    }
    /** Top generated water block of a column, or {@link Integer#MIN_VALUE} where it is dry. */
    default int waterY(int x, int z) { return Integer.MIN_VALUE; }
    /** Highest generated block that blocks skylight in a column, used as the initial sky top. */
    default int skyTopY(int x, int z) { return surfaceY(x, z); }
    /**
     * Optional height above terrain and water along a zoom sightline. A distant probe can
     * return {@link #UNKNOWN_Y} to avoid loading extra data. The target and lighting still
     * use the exact {@link #skyTopY}.
     */
    default int zoomRayTopY(int x, int z) { return skyTopY(x, z); }
    /**
     * Fills a far-terrain column at a level: 16^3-voxel sections whose voxels are 2^level blocks,
     * covering every height the column's surface (and anything on it) can reach. Called from
     * worker threads.
     */
    void farColumn(int level, int columnX, int columnZ, FarColumn out);

    /**
     * The same column, which a generator that can may leave as runs alone: {@link FarColumn#packet} set and
     * no sections. The runs then hold exactly what {@link #farColumn} would have filled.
     */
    default void farColumnCompact(int level, int columnX, int columnZ, FarColumn out) { farColumn(level, columnX, columnZ, out); }

    /**
     * Whether what was guessed for a column made {@link FarColumn#provisional} is there now, asked every few seconds
     * while a player holds it. Called on the server thread: never block or download there, though it may ask for the
     * data in the background. It may stay false for the whole session, as offline or with a server that refuses. X and Z
     * count columns, as in {@link #farColumn}.
     */
    default boolean farDataReady(int level, int x, int z) { return true; }

    /**
     * What sets this generator's far columns apart beyond its {@link #id}, such as whether they carry trees
     * guessed from the seed: far columns kept on disk are used again only while it is the same. Empty by default.
     */
    default String farFingerprint() { return ""; }

    /**
     * Places in this world to draw finer from afar than the ground round them, such as landmarks; empty by default. Asked once for
     * each player whose far terrain starts, and not to wait for any data.
     */
    default java.util.List<io.earthplatform.minecraft.cubic.far.Far.Sight> sights() { return java.util.List.of(); }

    /** Top block of the sea: players arrive on ground above it. */
    int seaLevel();
    /** Ground too cold or high for a new arrival to start on. */
    default boolean barren(int x, int z, int y) { return false; }
    /**
     * Whether a ground-level arrival is allowed here, for instance outside a generated enclosure.
     * Search runs on workers. Final placement can run on the server thread and must never block.
     */
    default boolean allowsLanding(int x, int z) { return true; }
    /** Height to keep loaded for an arrival. If the entire search is enclosed, try the roof. */
    default int landingY(int x, int z) {
        int ground = Math.max(surfaceY(x, z), waterY(x, z));
        return allowsLanding(x, z) ? ground : Math.max(ground, skyTopY(x, z));
    }
    /** Block X and Z around which new players arrive. */
    default int[] arrival() { return new int[]{0, 0}; }
    /**
     * Whether a failure while generating only asks to be asked again in a moment: what the cube needs is on its way, and
     * was not waited for (a generator does not hold up the server thread). Asked of each failure in the cause chain. A
     * load that must have the cube now ({@code ServerCubeWorld.loadNow}) then tries again up to 19 times, running the
     * server's own tasks in between, for a second at most; workers ask again later, as after any failure.
     * Answer false for data that may not come.
     */
    default boolean askAgain(Throwable failure) { return false; }
    /** Where a block column is in the generator's own terms (such as latitude and longitude), or empty. */
    default String place(int x, int z) { return ""; }
    /** Credits for the data the world is made from, shown to players entering it, or empty. */
    default String credits() { return ""; }
    /**
     * Whether {@link #farPreview} makes quick stand-ins for a far level's columns: columns of the
     * same form made in a fraction of the time from a little coarse data, to show at once and be
     * replaced by the ones {@link #farColumn} makes.
     */
    default boolean farPreviews(int level) { return false; }
    /**
     * Whether {@link #farColumn} also makes level {@link io.earthplatform.minecraft.cubic.far.Far#FINEST_LEVEL}, columns of
     * single blocks for zoomed views: true where the generator's far ground is sharp down to one block.
     */
    default boolean farBlocks() { return false; }
    /**
     * A saved, edited cube as far terrain should see it, before it is folded into a far column: for a generator whose
     * far ground stands something in for what near cubes hold. The cube is the caller's own copy and may be changed. Where
     * it cannot say what stands there yet, it runs {@code lacking}, which marks the column {@link FarColumn#provisional}.
     */
    default net.minecraft.world.level.chunk.LevelChunkSection savedForFar(net.minecraft.world.level.chunk.LevelChunkSection cube,
            int cubeX, int cubeY, int cubeZ, Runnable lacking) { return cube; }
    /**
     * Whether {@link #generate(int, int, int)} is safe and non-mutating to call on dedicated zoom snapshot worker
     * threads without touching live level state, for read-only distant zoom patches.
     */
    default boolean zoomSnapshotsOffThread() { return false; }
    /** Highest cube Y this generator produces content in (inclusive). */
    default int highestGenerated() { return io.earthplatform.minecraft.cubic.CubeWorld.MAX_Y; }
    /** Fills a quick stand-in for a far column; only for levels {@link #farPreviews} answers for. */
    default void farPreview(int level, int columnX, int columnZ, FarColumn out) { farColumn(level, columnX, columnZ, out); }
    /** Loads the little that {@link #farPreview} reads as far as the far levels reach round a point. Blocks; call off-thread. */
    default void preparePreview(int x, int z) { preparePreview(x, z, io.earthplatform.minecraft.cubic.far.Far.PREVIEW_LEVEL); }

    /** The same for the levels from {@code finest} up only: the coarsest levels' few pieces come ahead of a player's arrival, the rest once the ground round the player is in. */
    default void preparePreview(int x, int z, int finest) {}
    /** Loads whatever generating near a point will need, so the server thread never waits on it. Blocks; call off-thread. */
    default void prepare(int x, int z) {}
    /** Loads what the cubes about a point and the first far columns there need: a place got ready with nothing to follow. Blocks; call off-thread. */
    default void prepareNear(int x, int z) { prepareNear(x, z, false); }
    /**
     * As {@link #prepareNear(int, int)}. With {@code awaited}, someone waits for the landing there and {@link #prepareFar}
     * follows: only what the landing itself reads.
     */
    default void prepareNear(int x, int z, boolean awaited) { prepare(x, z); }
    /** Loads what {@link #prepare} does and what the far levels read as far as they reach, for a player arriving. Blocks; call off-thread. */
    default void prepareFar(int x, int z) { prepare(x, z); }
}

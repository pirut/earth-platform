package io.earthplatform.minecraft.cubic.gen;

import io.earthplatform.minecraft.cubic.earth.ModdedBiomes;
import io.earthplatform.minecraft.cubic.far.Far;
import java.util.ArrayList;
import java.util.Arrays;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.List;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * A world made from a height and water level per block column: subclasses say how high the ground
 * is, where water stands and what covers each column, and this class turns that into cubes with
 * caves, ores, trees and plants, and into far-terrain voxel columns that follow the same rules.
 */
public abstract class SurfaceGenerator implements CubeGenerator {
    /** Water level of a dry column. */
    public static final int DRY = Integer.MIN_VALUE;
    protected static final BlockState AIR = Blocks.AIR.defaultBlockState(), STONE = Blocks.STONE.defaultBlockState(),
            DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState(), DIRT = Blocks.DIRT.defaultBlockState(),
            GRASS = Blocks.GRASS_BLOCK.defaultBlockState(), SAND = Blocks.SAND.defaultBlockState(),
            GRAVEL = Blocks.GRAVEL.defaultBlockState(), WATER = Blocks.WATER.defaultBlockState(),
            FALLING_WATER = Blocks.WATER.defaultBlockState().setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 8),
            SNOW_BLOCK = Blocks.SNOW_BLOCK.defaultBlockState(), SNOW = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1),
            LAVA = Blocks.LAVA.defaultBlockState(), MUD = Blocks.MUD.defaultBlockState();

    /**
     * Tree kinds, grown by {@link Trees} with vanilla's tree features: oak (with fancy oak and
     * birch as the biome has them), birch, spruce and pine, jungle trees, acacia, mangrove, dark
     * oak, cherry and azalea. Sequoia marks a giant sequoia grove: giants stand among its spruces.
     */
    public enum Tree { OAK, BIRCH, SPRUCE, JUNGLE, ACACIA, MANGROVE, DARK_OAK, CHERRY, AZALEA, SEQUOIA }

    /**
     * What covers a column. {@code trees} is the percent of 7-block cells holding a tree, whose kind
     * is spruce for a roll under {@code spruce} tenths, then birch for the next {@code birch}
     * tenths, else {@code broadleaf}. Plants: a roll in thousandths under {@code grass} gives grass
     * (or a fern when {@code ferns}), else under {@code flowers} a flower; on sand they are dead
     * bushes and cacti. {@code scrub} marks bare dirt that was coarse dirt in a world made without it, so
     * dry-scrub plants still grow there as they would have on coarse dirt. No plant reads it under water; there Earth's
     * generator marks with it a column of a lake or river that has a floe on it.
     */
    public record Surface(Holder<Biome> biome, BlockState top, BlockState under, int trees, int spruce, int birch,
                          int grass, int flowers, boolean ferns, Tree broadleaf, boolean scrub, int stand) {
        public Surface(Holder<Biome> biome, BlockState top, BlockState under, int trees, int spruce, int birch, int grass, int flowers, boolean ferns) {
            this(biome, top, under, trees, spruce, birch, grass, flowers, ferns, Tree.OAK, false);
        }
        public Surface(Holder<Biome> biome, BlockState top, BlockState under, int trees, int spruce, int birch, int grass, int flowers, boolean ferns, Tree broadleaf, boolean scrub) {
            this(biome, top, under, trees, spruce, birch, grass, flowers, ferns, broadleaf, scrub, 0);
        }
        public Surface(Holder<Biome> biome, BlockState top, BlockState under, int trees, int spruce, int birch, int grass, int flowers, boolean ferns, Tree broadleaf) {
            this(biome, top, under, trees, spruce, birch, grass, flowers, ferns, broadleaf, false);
        }
        public Tree tree(int roll) { return roll < spruce ? Tree.SPRUCE : roll < spruce + birch ? Tree.BIRCH : broadleaf; }
    }

    protected final long seed;
    protected final IdMap<Holder<Biome>> biomeIds;
    private final Registry<Biome> biomeRegistry;
    private final Underground below;
    /** Vanilla's structures, once a server level is attached; until then cubes are terrain only. */
    @Nullable private volatile VanillaStructures vanilla;
    /** Base cubes (before vanilla structures) that structure layout reads, by section key. */
    private final ConcurrentHashMap<Long, LevelChunkSection> bases = new ConcurrentHashMap<>();
    private final RotatingCache<Long, Column> columns = new RotatingCache<>(8192);
    private final ConcurrentHashMap<Long, CompletableFuture<Column>> columnInflight = new ConcurrentHashMap<>();
    private final Vegetation vegetation = new Vegetation(this);
    @Nullable private volatile TerrainSlabs terrainSlabs;
    /** Whether coarse dirt may generate; worlds keep it unless they pinned it off. */
    private volatile boolean coarseDirt = true;
    /** Blocks under sea level (or under a lower floor) below which caves fill with lava; worlds keep vanilla's depth unless they pinned another. */
    private volatile int caveLavaDepth = Underground.LAVA_DEPTH;
    /** Vanilla's cave lava depth, in blocks under sea level (or under a lower floor): Y -56 under a sea at Y 62. */
    public static final int DEFAULT_LAVA_DEPTH = Underground.LAVA_DEPTH;
    /** The shallowest and deepest cave lava a world may pin, in blocks under its lava floor. */
    public static final int LEAST_LAVA_DEPTH = Underground.LEAST_LAVA_DEPTH, MOST_LAVA_DEPTH = Underground.MOST_LAVA_DEPTH;
    /** A cave lava depth within the range a world may pin. */
    public static int lavaDepth(int depth) { return Underground.lavaDepth(depth); }

    /** Cave noise is drawn from {@code random} after whatever the subclass drew from it. */
    protected SurfaceGenerator(long seed, Registry<Biome> biomes, RandomSource random) {
        this.seed = seed;
        this.biomeIds = biomes.asHolderIdMap();
        this.biomeRegistry = biomes;
        below = new Underground(this, seed, biomes, random);
    }
    Underground underground() { return below; }

    /** Pinned in a new Earth world's settings when it is made with vanilla's caves. */
    public static final String VANILLA_CAVES = "vanilla-1.21";

    /** Keeps the caves worlds made before vanilla's caves were made with; call before any cube is made. */
    public final void legacyCaves() { below.vanillaCaves(false); }
    /** Adds optional half-block steps to a world that pinned them before its first cube. */
    public final void enableTerrainSlabs() { terrainSlabs = TerrainSlabs.load(); }
    /** Leaves coarse dirt out of a world that pinned it off before its first cube: natural soil, grass and podzol take its place. */
    public final void disableCoarseDirt() { coarseDirt = false; onCoarseDirtOff(); }
    /** Whether this world generates coarse dirt (it does unless pinned off). */
    public final boolean coarseDirt() { return coarseDirt; }
    /** Lets a subclass reach its own parts when coarse dirt is turned off. */
    protected void onCoarseDirtOff() {}
    /**
     * Sets how many blocks under sea level (or under the local floor, where that is lower) caves fill with lava, for a
     * world that pinned it before its first cube; clamped to {@link #LEAST_LAVA_DEPTH}..{@link #MOST_LAVA_DEPTH}.
     */
    public final void caveLavaDepth(int depth) { caveLavaDepth = Underground.lavaDepth(depth); }
    /** Blocks under sea level (or a lower floor) below which this world's caves hold lava. */
    public final int caveLavaDepth() { return caveLavaDepth; }
    protected static Holder<Biome> holder(Registry<Biome> registry, ResourceKey<Biome> key) { return registry.getHolderOrThrow(key); }

    /** Fractal noise: {@code octaves} layers of {@code noise}, each half as strong and 2.03x as fine, averaged by weight. */
    protected static double fbm(SimplexNoise noise, double x, double z, int octaves) {
        double sum = 0, amplitude = 1, norm = 0;
        for (int i = 0; i < octaves; i++) { sum += noise.getValue(x, z) * amplitude; norm += amplitude; amplitude *= 0.5; x *= 2.03; z *= 2.03; }
        return sum / norm;
    }

    // What subclasses provide -------------------------------------------------------------------

    /** Ground height (top solid block) in {@code out[0]} and the top water block in {@code out[1]}, or {@link #DRY}. */
    protected abstract void ground(int x, int z, int[] out);

    /** The same at a far level's voxel centre; levels with big voxels may use coarser, cheaper data. */
    protected void farGround(int level, int x, int z, int[] out) { ground(x, z, out); }

    /** The cover of a column, from its ground, water and slope (summed block steps across it). */
    protected abstract Surface surface(int x, int z, int ground, int water, int slope);

    /** Cover for generated columns and tree roots. Biome searches need only the underlying surface. */
    protected Surface placementSurface(int x, int z, int ground, int water, int slope) {
        return surface(x, z, ground, water, slope);
    }

    /** The cover of a column being made for near cubes, which keep it: {@link #placementSurface}, unless more is asked of them. */
    protected Surface nearSurface(int x, int z, int ground, int water, int slope) {
        return placementSurface(x, z, ground, water, slope);
    }

    /**
     * Whether a far column may go on after this failure, without what it says is missing: a level 0 column samples its
     * own ground where the near column could not be made, and the trees of a chunk that could not be listed are left
     * out. A generator that says so must mark the column {@link FarColumn#provisional}.
     */
    protected boolean farWithout(RuntimeException failure) { return false; }

    /** A mark on what the calling thread has lacked so far, for {@link #lackedSince}. */
    protected long lackMark() { return 0; }

    /**
     * For a generator that makes ground without data it will have later: null where this thread lacked nothing since the
     * mark, and what it made is kept as usual. Otherwise a test asked before each later use of it: whether it may still
     * be used, noting then that the caller's work lacks it too. Where it says no, the thing is made again.
     */
    @Nullable protected java.util.function.BooleanSupplier lackedSince(long mark) { return null; }

    /** The cover {@link #wooded} goes by; {@code kept} is the near column's, where one is in memory. */
    protected Surface woodedSurface(int x, int z, int ground, int water, @Nullable Surface kept) {
        if (kept != null) return kept;
        return surface(x, z, ground, water, Math.abs(surfaceY(x + 1, z) - surfaceY(x - 1, z)) + Math.abs(surfaceY(x, z + 1) - surfaceY(x, z - 1)));
    }

    /** A near column's cover as a level 0 far column, which draws no plants, shows it. */
    protected Surface farCover(Surface near, int x, int z) { return near; }

    private @Nullable Column nearColumnForFar(int cx, int cz) {
        try {
            return column(cx, cz);
        } catch (RuntimeException failure) {
            if (!farWithout(failure)) throw failure;
            return null;
        }
    }

    /** The same for a far level's voxel centre; levels with big voxels may use coarser, cheaper data. */
    protected Surface farSurface(int level, int x, int z, int ground, int water, int slope) { return surface(x, z, ground, water, slope); }

    /** Horizontal reach in blocks of any tree crown from its origin. */
    protected static final int TREE_REACH = Trees.REACH;

    /**
     * Optional cheap upper bound on {@code surface.trees() * Trees.full(kind) * 256 / 100} at {@code (x, z)}
     * without reading neighbour heights for slope; returns {@code -1} if unavailable.
     */
    protected int maxTreeRoll(int x, int z, int ground, int water) { return -1; }

    /**
     * Whether any tree might grow in the chunks reaching {@code [x0..x0+width-1, z0..z0+width-1]} when all
     * interior surface cells have {@code trees() == 0}. Defaults to {@code true} for conservative subclasses.
     */
    protected boolean mayHaveTreesNear(int x0, int z0, int width) { return true; }

    /** Columns at most two above this level keep caves well under the ground, so seabeds and shores hold their water. */
    protected abstract int shoreLevel();

    /** Whether a cube column whose highest ground is {@code maxGround} is mountainous enough for emeralds. */
    protected abstract boolean emeralds(int maxGround);

    /** Whether giant sequoia groves may be near a column; their trees stand far taller than any other. */
    protected boolean giants(int x, int z) { return false; }

    /**
     * Whether giant sequoia groves should be rasterised at a far terrain voxel of width {@code voxel}.
     * Defaults to {@link #giants(int, int)}.
     */
    protected boolean farGiants(int x, int z, int voxel) { return giants(x, z); }

    /**
     * How tall the real trees round a column stand, in metres, where the generator knows; -1 where it does not,
     * and trees grow to the heights vanilla gives them.
     */
    protected int canopy(int x, int z) { return -1; }

    /**
     * Canopy height in metres for a far terrain voxel of width {@code voxel}, or -1 when unknown or skipped
     * at coarse distances. Defaults to {@link #canopy(int, int)}.
     */
    protected int farCanopy(int x, int z, int voxel) { return canopy(x, z); }

    /**
     * Which form a giant tree rooted at a column takes: {@link Giants#SEQUOIA}, {@link Giants#REDWOOD} or
     * {@link Giants#FIR}; or -1 for the one sequoia worlds made before build 70 have.
     */
    protected int giantForm(int x, int z) { return -1; }

    /** Optional {@code {bark, furrow, leaves}} override for giant conifers (0 sequoia, 1 redwood, 2 fir), or null for vanilla blocks. */
    @Nullable protected BlockState[] giantBlocks(int form) { return null; }

    /** Whether trees' bare log ends at the top of their crowns are covered with leaves; worlds made before build 70 keep vanilla's. */
    protected boolean cappedCrowns() { return false; }

    /** Whether palms that other mods add to a biome may grow at a column; true unless the generator knows it is too cold. */
    protected boolean palmsGrow(int x, int z, int y) { return true; }

    /**
     * Whether a generator has set one tree at this column itself, rather than leaving it to the trees' chances.
     * Only such a column is asked {@link #certainTree}; answering true skips the early tests of its roll.
     */
    protected boolean certainColumn(int x, int z) { return false; }

    /**
     * Whether a surface carries a tree that always stands: on a {@link #certainColumn} it is planted whatever its
     * cover and the forest's height say, and far terrain draws every voxel of it as crown. A surface's {@code stand}
     * is the generator's own mark for telling such surfaces. Soil, water and footing are checked as for any tree.
     */
    protected boolean certainTree(Surface surface) { return false; }

    /** A kind's planting attempts in a chunk at full cover, as tree placement and far crowns count them. */
    public static int attempts(Tree kind) { return Trees.full(kind); }

    /**
     * How many blocks above its ground the tree planted at a column would stand, were the forest there {@code canopy}
     * blocks tall (-1 for unknown): the shape tree placement would choose for this kind and {@code roll}, without the
     * tests of where trees may stand. -1 where no tree of the kind grows. For {@link #crownHeight}.
     */
    protected final int plantedHeight(Surface surface, Tree kind, int x, int ground, int z, long roll, int canopy) {
        return vegetation.treeHeight(surface, kind, x, ground, z, roll, canopy);
    }

    /** Whether custom regional tree shapes are grown where the world chooses them, rather than vanilla shapes alone. */
    protected boolean customTrees() { return false; }

    /**
     * A custom regional tree species to grow at (x, z) for a column whose cover chose {@code kind},
     * or null to grow vanilla's tree for that family. Called only when {@link #customTrees()} is true.
     */
    @Nullable protected RegionalTrees.Species regionalTree(int x, int z, int y, Surface surface, Tree kind, long roll) { return null; }

    /**
     * Whether a regional species grows only those of its shapes that have its kind's leaves, so that a tree near and its
     * crown in far terrain are one colour. Worlds made before that rule grow any.
     */
    protected boolean regionalLeavesByKind() { return false; }

    /**
     * Whether only the kinds of tree a column's cover names may grow on it: none that vanilla mixes among a kind, such as
     * birch among a dark forest's oaks, and none that another mod adds.
     */
    protected boolean onlyNamedTrees(int x, int z) { return false; }

    /** What grows on the ground of a column with soil in place of its biome's own grass and flowers, or null for those. */
    @Nullable protected Undergrowth undergrowth(Surface surface, int x, int z) { return null; }

    /** Whether no plant two blocks tall may be left with one half where a tree takes the other. Older worlds leave such halves. */
    protected boolean wholePlants() { return false; }

    /** Whether cacti may grow naturally at a column. */
    protected boolean cacti(int x, int z) { return true; }

    /** Whether pumpkins may grow wild in the grass at a column. */
    protected boolean pumpkins(int x, int z) { return true; }

    /** Whether the water over a column is iced over: by default wherever its biome freezes. */
    protected boolean iced(Surface surface, int x, int z) { return surface.biome().value().getBaseTemperature() < 0.15f; }
    /** Whether submerged plants grow in open water; frozen oceans stay bare even between ice floes. */
    protected boolean underwaterPlants(Surface surface, int x, int z) {
        return !surface.biome().is(Biomes.FROZEN_OCEAN) && !surface.biome().is(Biomes.DEEP_FROZEN_OCEAN);
    }

    /**
     * The corals, seagrass and kelp on a column under {@code depth} blocks of water up to {@code water}, for generators that shape them ({@link SeaLife}),
     * or null to strew them evenly: coral in squares of four blocks, seagrass and kelp over every sea bed, as in worlds made so far.
     */
    @Nullable protected SeaLife.Growth seaLife(Surface surface, int x, int z, int depth, int water) { return null; }

    /** The rock layers a column shows in its cliff faces, or null for plain stone. */
    protected Strata.Layers layers(int x, int z) { return null; }

    /**
     * Whether open air at height {@code y} of column {@code i} of an 18-wide grid lies beside higher
     * water, where water steps down: there it pours over the edge as falling water, rather than
     * standing as a still wall at the edge.
     */
    private static boolean falls(int[] water, int i, int y) {
        return water[i - 1] >= y || water[i + 1] >= y || water[i - 18] >= y || water[i + 18] >= y;
    }

    /**
     * Whether a column's under block is the country rock itself, so its cliff faces show it all the way
     * down rather than plain stone, near and far. Sandstone and terracotta by default: desert cliffs and
     * monoliths such as Uluru otherwise stood as grey stone walls under a few blocks of red. A generator
     * adds its own rocks by overriding this. The answer must be safe to ask from any thread. A column
     * with {@link #layers} shows those instead.
     */
    protected boolean cliffRock(BlockState under) {
        return ModdedBiomes.isSandstone(under) || under.is(BlockTags.TERRACOTTA);
    }

    // Columns ------------------------------------------------------------------------------------

    /** Cached per-chunk cave floor/roof/ceiling geometry, computed lazily on the first non-sky cube in the column. */
    private static final class CaveInfo {
        final int[] floor, roof, baseCeiling;
        final int minFloor, maxFloor, minNear, maxNear;
        final boolean needsCliffCheck;
        @Nullable volatile int[] cliffCeiling;

        CaveInfo(int[] floor, int[] roof, int[] baseCeiling, int minFloor, int maxFloor, int minNear, int maxNear, boolean needsCliffCheck) {
            this.floor = floor;
            this.roof = roof;
            this.baseCeiling = baseCeiling;
            this.minFloor = minFloor;
            this.maxFloor = maxFloor;
            this.minNear = minNear;
            this.maxNear = maxNear;
            this.needsCliffCheck = needsCliffCheck;
        }
    }

    /** Heights and water for a cube column with a one-block border, plus per-column cover and lazy cave info. */
    private static final class Column {
        final int[] height, water;
        final Surface[] surface;
        final Strata.Layers[] layers;
        final int min, max, maxWater;
        /** Null, or the test of {@link SurfaceGenerator#lackedSince} for a column that lacks data. */
        @Nullable final java.util.function.BooleanSupplier passing;
        @Nullable volatile CaveInfo caveInfo;

        Column(int[] height, int[] water, Surface[] surface, Strata.Layers[] layers, int min, int max, int maxWater,
               @Nullable java.util.function.BooleanSupplier passing) {
            this.passing = passing;
            this.height = height;
            this.water = water;
            this.surface = surface;
            this.layers = layers;
            this.min = min;
            this.max = max;
            this.maxWater = maxWater;
        }

        long groundAndWater(int x, int z) {
            int gi = ((z & 15) + 1) * 18 + (x & 15) + 1;
            return (long) height[gi] << 32 | (water[gi] & 0xFFFFFFFFL);
        }
    }

    /**
     * Keys of the generators' caches go through a mix: a boxed Long hashes as x ^ z, so nearby
     * cells shared a handful of buckets, and lookups crawled through the bins' trees.
     */
    private static long columnKey(int cx, int cz) { return it.unimi.dsi.fastutil.HashCommon.mix(((long) cx << 32) | (cz & 0xFFFFFFFFL)); }

    final boolean hasColumnCached(int cx, int cz) { return columns.containsKey(columnKey(cx, cz)); }

    /** A cached column that may be used: its heights and its water as much as its cover, as what is lacking may be the ground's data. */
    private @Nullable Column kept(long key) {
        Column column = columns.get(key);
        return column == null || column.passing == null || column.passing.getAsBoolean() ? column : null;
    }

    private Column column(int cx, int cz) {
        long key = columnKey(cx, cz);
        Column cached = kept(key);
        if (cached != null) return cached;
        for (int flight = 0; flight < FLIGHTS; flight++) {
            boolean[] mine = {false};
            Column shared = RotatingCache.singleFlight(columnInflight, key, () -> {
                mine[0] = true;
                return makeColumn(cx, cz, key);
            }, () -> joining(cx, cz));
            // Another thread may have made it: what it lacks, this one's work lacks too. Where that may no longer be used,
            // because what was lacking has come since, it is made again.
            if (mine[0] || shared.passing == null || shared.passing.getAsBoolean()) return shared;
        }
        // Made on this thread, so that whatever it lacks is noted here.
        return makeColumn(cx, cz, key);
    }

    /** How often a thread takes another's work that may no longer be used before it makes its own. */
    static final int FLIGHTS = 3;

    /**
     * The calling thread is about to wait for what another is making for this chunk column. A generator whose making
     * may wait for loads overrides this to throw on a thread that must not wait.
     */
    protected void joining(int chunkX, int chunkZ) {}

    private Column makeColumn(int cx, int cz, long key) {
        Column again = kept(key);
        if (again != null) return again;
        long mark = lackMark();
        int[] h = new int[18 * 18], w = new int[18 * 18], sample = new int[2];
        int x0 = cx << 4, z0 = cz << 4;
        for (int dz = -1; dz <= 16; dz++) for (int dx = -1; dx <= 16; dx++) {
            ground(x0 + dx, z0 + dz, sample);
            h[(dz + 1) * 18 + dx + 1] = sample[0];
            w[(dz + 1) * 18 + dx + 1] = sample[1];
        }
        Surface[] surface = new Surface[256];
        Strata.Layers[] layers = new Strata.Layers[256];
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE, maxWater = DRY;
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            int i = (dz + 1) * 18 + dx + 1, y = h[i];
            min = Math.min(min, y); max = Math.max(max, y); maxWater = Math.max(maxWater, w[i]);
            int slope = Math.abs(h[i + 1] - h[i - 1]) + Math.abs(h[i + 18] - h[i - 18]);
            surface[dz * 16 + dx] = nearSurface(x0 + dx, z0 + dz, y, w[i], slope);
            layers[dz * 16 + dx] = layers(x0 + dx, z0 + dz);
        }
        // Water falling over a chunk boundary reads the four cardinal 1-block border strips in falls()
        // (excluding the four diagonal corners, which falls() never inspects).
        for (int d = 1; d <= 16; d++) {
            maxWater = Math.max(maxWater, Math.max(Math.max(w[d], w[17 * 18 + d]), Math.max(w[d * 18], w[d * 18 + 17])));
        }
        Column made = new Column(h, w, surface, layers, min, max, maxWater, lackedSince(mark));
        columns.put(key, made);
        keepMaxGround(key, max, made.passing);
        return made;
    }

    /** The cube column's own lowest ground, from the column its cubes are made from. */
    @Override public final int lowestGround(int cubeX, int cubeZ) { return column(cubeX, cubeZ).min; }

    @Override public final int lowestSurface(int cubeX, int cubeZ) {
        Column column = column(cubeX, cubeZ);
        int low = Integer.MAX_VALUE;
        for (int z = 1; z <= 16; z++) for (int x = 1; x <= 16; x++) {
            int i = z * 18 + x;
            low = Math.min(low, Math.max(column.height[i], column.water[i]));
        }
        return low;
    }

    /** Absolute top Y of any extra content a subclass adds after terrain, or no extra content. */
    protected int extraColumnTop(int cubeX, int cubeZ) { return Integer.MIN_VALUE; }

    @Override public final int highestSurface(int cubeX, int cubeZ) {
        Column column = column(cubeX, cubeZ);
        return Math.max(Math.max(column.max, column.maxWater), extraColumnTop(cubeX, cubeZ));
    }

    /**
     * Batch 16x16 initial sky-blocking block Y for cube column {@code (cx, cz)}, matching the default
     * {@link #skyTopY(int, int)} ({@link #surfaceY}) while sharing one {@link #column} evaluation.
     */
    public int[] skyTopsColumn(int cx, int cz) {
        Column col = column(cx, cz);
        int[] tops = new int[256];
        for (int z = 0; z < 16; z++) System.arraycopy(col.height, (z + 1) * 18 + 1, tops, z << 4, 16);
        return tops;
    }

    /**
     * Whether cube {@code (cx, cy, cz)} is guaranteed all air by this generator (strictly above terrain,
     * water, local and overhanging trees, and any structure reaching this column).
     */
    public final boolean isPureSky(int cx, int cy, int cz) {
        Column col = column(cx, cz);
        int y0 = cy << 4;
        if (y0 <= Math.max(col.max + vegetation.tallest(cx, cz), col.maxWater)) return false;
        if (y0 <= extraColumnTop(cx, cz) || vegetation.hasOverhangingTrees(cx, cz, y0, col.max)) return false;
        VanillaStructures structures = vanilla;
        return structures == null || (structures.laidOut(cx, cz) && structures.startsAt(cx, cz).isEmpty());
    }

    @Override public final int surfaceY(int x, int z) {
        Column cached = kept(columnKey(x >> 4, z >> 4));
        if (cached != null) return cached.height[((z & 15) + 1) * 18 + (x & 15) + 1];
        return (int) (groundOf(x, z) >> 32);
    }

    /** Any thread; never reads map data, so it never waits on a download. */
    @Override public final int surfaceYIfKnown(int x, int z) {
        long key = columnKey(x >> 4, z >> 4);
        Column cached = kept(key);
        if (cached != null) return cached.height[((z & 15) + 1) * 18 + (x & 15) + 1];
        int i = (z & 15) << 4 | x & 15;
        java.util.concurrent.atomic.AtomicLongArray known = grounds.get(key);
        long packed = known == null ? UNKNOWN : known.get(i);
        if (packed == UNKNOWN) {
            LackingGrounds lacking = lackingGrounds.get(key);
            if (lacking == null) return UNKNOWN_Y;
            packed = lacking.get(i);
            if (packed == UNKNOWN || !lacking.passing.getAsBoolean()) return UNKNOWN_Y;
        }
        return (int) (packed >> 32);
    }

    /** Ground and water of columns asked about before their cube column is made, packed as ground << 32 | water. */
    private final RotatingCache<Long, java.util.concurrent.atomic.AtomicLongArray> grounds = new RotatingCache<>(8192);
    /** Exact maximum ground height per chunk, used as a cheap neighbour bound for sky cubes. */
    private final RotatingCache<Long, Integer> maxGrounds = new RotatingCache<>(32768);

    /**
     * What stands in for the two above where it was made without some data ({@link #lackedSince}), used until its test
     * says the data has come. Apart from them, so that nothing in them needs a test and a look at them costs no more.
     */
    private final ConcurrentHashMap<Long, LackingGrounds> lackingGrounds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Highest> lackingMaxGrounds = new ConcurrentHashMap<>();

    /**
     * A chunk's ground and water made without some data, {@link #UNKNOWN} where not asked yet or complete. One test
     * stands for all of it. A height goes in after the test that covers it, and is read before that test.
     */
    private static final class LackingGrounds extends java.util.concurrent.atomic.AtomicLongArray {
        private static final long serialVersionUID = 1;
        transient volatile java.util.function.BooleanSupplier passing;

        LackingGrounds(java.util.function.BooleanSupplier passing) {
            super(256);
            for (int i = 0; i < 256; i++) setPlain(i, UNKNOWN);
            this.passing = passing;
        }

        /** Puts {@code next}, which covers what {@code seen} did, in its place, unless another thread changed it meanwhile. */
        synchronized boolean cover(java.util.function.BooleanSupplier seen, java.util.function.BooleanSupplier next) {
            if (passing != seen) return false;
            passing = next;
            return true;
        }
    }

    private record Highest(int y, java.util.function.BooleanSupplier passing) {}

    /** Exact maximum ground height in chunk (cx, cz), scanning all 256 columns without generating surface cover. */
    final int maxGround(int cx, int cz) {
        long key = columnKey(cx, cz);
        Column col = kept(key);
        if (col != null) return col.max;
        Integer known = maxGrounds.get(key);
        if (known != null) return known;
        return workOutMaxGround(cx, cz, key);
    }

    private int workOutMaxGround(int cx, int cz, long key) {
        Highest lacking = lackingMaxGrounds.get(key);
        if (lacking != null) {
            if (lacking.passing.getAsBoolean()) return lacking.y;
            lackingMaxGrounds.remove(key, lacking);
        }
        // Worked out outside the map: inside computeIfAbsent the map's bin stayed locked across the terrain reads
        // (a download, at worst), holding up other workers and the thread that sheds caches when memory is short.
        long mark = lackMark();
        int x0 = cx << 4, z0 = cz << 4, max = Integer.MIN_VALUE;
        int[] sample = new int[2];
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            ground(x0 + dx, z0 + dz, sample);
            max = Math.max(max, sample[0]);
        }
        keepMaxGround(key, max, lackedSince(mark));
        return max;
    }

    private void keepMaxGround(long key, int max, @Nullable java.util.function.BooleanSupplier passing) {
        if (passing == null) {
            maxGrounds.putIfAbsent(key, max);
        } else {
            if (lackingMaxGrounds.size() > MemoryPressure.scaled(32768)) lackingMaxGrounds.clear();
            lackingMaxGrounds.put(key, new Highest(max, passing));
        }
    }

    /** Drops column caches that are over the short cap. Called when memory runs short, from the watcher thread. */
    private void shedCaches() {
        if (!MemoryPressure.high()) return;
        columns.shed();
        grounds.shed();
        maxGrounds.shed();
        if (lackingGrounds.size() > MemoryPressure.scaled(8192)) lackingGrounds.clear();
        if (lackingMaxGrounds.size() > MemoryPressure.scaled(32768)) lackingMaxGrounds.clear();
        if (bases.size() > MemoryPressure.scaled(4096)) bases.clear();
        vegetation.shedCaches();
    }
    /** Keeps {@link #shedCaches} registered for as long as this generator is alive. */
    @SuppressWarnings("unused")
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(this::shedCaches);
    private static final long UNKNOWN = Long.MIN_VALUE;

    /**
     * A column's ground and water, remembered: dungeons and cave roofs ask about the columns round a cube
     * before those columns' cubes are made, many times over, and each answer reads the whole survey.
     */
    private long groundOf(int x, int z) {
        long key = columnKey(x >> 4, z >> 4);
        java.util.concurrent.atomic.AtomicLongArray known = grounds.get(key);
        int i = (z & 15) << 4 | x & 15;
        if (known != null) {
            long packed = known.get(i);
            if (packed != UNKNOWN) return packed;
        }
        LackingGrounds lacking = lackingGrounds.get(key);
        if (lacking != null) return groundOf(x, z, key, i, lacking);
        int[] sample = new int[2];
        long mark = lackMark();
        ground(x, z, sample);
        long packed = (long) sample[0] << 32 | sample[1] & 0xFFFFFFFFL;
        if (lackMark() == mark) keepGround(key, i, packed);
        else keepLacking(key, i, packed, lackedSince(mark));
        return packed;
    }

    /** {@link #groundOf(int, int)} in a chunk some of whose heights lack data. */
    private long groundOf(int x, int z, long key, int i, LackingGrounds lacking) {
        long mark = lackMark(), packed = lacking.get(i);
        java.util.function.BooleanSupplier passing = lacking.passing;
        if (!passing.getAsBoolean()) {
            lackingGrounds.remove(key, lacking);
            return groundOf(x, z);
        }
        if (packed != UNKNOWN) return packed;
        long before = lackMark();
        int[] sample = new int[2];
        ground(x, z, sample);
        packed = (long) sample[0] << 32 | sample[1] & 0xFFFFFFFFL;
        // The test above noted what the chunk lacks, so the one since the first mark covers that too. Where another
        // thread changed it meanwhile, the height is left out and read again when next asked.
        if (lackMark() == before) keepGround(key, i, packed);
        else if (lacking.cover(passing, lackedSince(mark))) lacking.set(i, packed);
        return packed;
    }

    /** Keeps a complete height. Its array is made only now, so that a read that fails leaves no empty one. */
    private void keepGround(long key, int i, long packed) {
        java.util.concurrent.atomic.AtomicLongArray known = grounds.get(key);
        if (known == null) {
            java.util.concurrent.atomic.AtomicLongArray fresh = new java.util.concurrent.atomic.AtomicLongArray(256);
            for (int k = 0; k < 256; k++) fresh.set(k, UNKNOWN);
            known = grounds.putIfAbsent(key, fresh);
            if (known == null) known = fresh;
        }
        known.set(i, packed);
    }

    /** Keeps a chunk's first height that lacks data, unless another thread was first. */
    private void keepLacking(long key, int i, long packed, java.util.function.BooleanSupplier passing) {
        LackingGrounds fresh = new LackingGrounds(passing);
        fresh.set(i, packed);
        if (lackingGrounds.size() > MemoryPressure.scaled(8192)) lackingGrounds.clear();
        lackingGrounds.putIfAbsent(key, fresh);
    }

    /** A column's cover, from the cube column cache when it holds the column. */
    final Surface coverAt(int x, int z, int ground, int water) {
        return coverAt(x, z, ground, water, false);
    }

    final Surface treeCoverAt(int x, int z, int ground, int water) {
        return coverAt(x, z, ground, water, true);
    }

    private Surface coverAt(int x, int z, int ground, int water, boolean placement) {
        Column cached = kept(columnKey(x >> 4, z >> 4));
        if (cached != null) return cached.surface[(z & 15) * 16 + (x & 15)];
        int slope = Math.abs(surfaceY(x + 1, z) - surfaceY(x - 1, z)) + Math.abs(surfaceY(x, z + 1) - surfaceY(x, z - 1));
        return placement ? placementSurface(x, z, ground, water, slope) : surface(x, z, ground, water, slope);
    }

    /** Whether trees grow in a column (the same rule tree placement uses), for callers outside generation. */
    public final boolean wooded(int x, int z) {
        // All from one column, or none of it: one that comes in between may stand on other ground.
        Column cached = kept(columnKey(x >> 4, z >> 4));
        long both = cached != null ? cached.groundAndWater(x, z) : groundOf(x, z);
        int ground = (int) (both >> 32), water = (int) both;
        if (water >= ground) return false;
        Surface surface = woodedSurface(x, z, ground, water, cached == null ? null : cached.surface[(z & 15) * 16 + (x & 15)]);
        return surface.trees() > 0 && (surface.top() == GRASS || surface.top() == MUD || surface.top().is(Blocks.PODZOL) || surface.top().is(Blocks.MOSS_BLOCK));
    }

    /** Ground and water packed as {@code (long) ground << 32 | (water & 0xFFFFFFFFL)} in a single lookup. */
    final long groundAndWater(int x, int z) {
        Column cached = kept(columnKey(x >> 4, z >> 4));
        return cached != null ? cached.groundAndWater(x, z) : groundOf(x, z);
    }

    @Override public final int waterY(int x, int z) {
        Column cached = kept(columnKey(x >> 4, z >> 4));
        if (cached != null) return cached.water[((z & 15) + 1) * 18 + (x & 15) + 1];
        return (int) groundOf(x, z);
    }

    // Far terrain: voxel columns sampled from the same height, cover and tree rules -------------

    @Override public void farColumn(int level, int columnX, int columnZ, FarColumn out) {
        farColumn(level, columnX, columnZ, out, false, true, true, false);
    }

    /**
     * The column comes as runs alone ({@link FarColumn#packet}, no sections), which is far less to make, send and
     * keep, trees and rock layers included; one too broken up to fit a packet comes as {@link #farColumn} makes it.
     */
    @Override public void farColumnCompact(int level, int columnX, int columnZ, FarColumn out) {
        farColumn(level, columnX, columnZ, out, true, false, true, false);
    }

    /** Explicit control for the dense oracle; never changes near cube generation. */
    final void farColumn(int level, int columnX, int columnZ, FarColumn out, boolean packets) {
        farColumn(level, columnX, columnZ, out, packets, true, true, false);
    }

    /** The column as runs, or null where only the dense form can hold it. */
    @Nullable public final FarSurfacePacket surfacePacket(int level, int columnX, int columnZ) {
        if (level < Far.FINEST_LEVEL || level > Far.MAX_LEVEL) throw new IllegalArgumentException("Unsupported far level");
        FarColumn out = new FarColumn();
        farColumn(level, columnX, columnZ, out, true, false, false, false);
        return out.packet;
    }

    /**
     * A quick stand-in for a far column: the same voxels built from {@link #previewGround} and
     * {@link #previewSurface} in place of the full ground and surface, with no rock layers.
     */
    @Override public void farPreview(int level, int columnX, int columnZ, FarColumn out) {
        previewing(level);
        try { farColumn(level, columnX, columnZ, out, true, false, true, true); }
        finally { previewing(0); }
    }

    /** Told the level as this thread starts a quick stand-in and 0 as it ends, for rules that read less while one is made. */
    protected void previewing(int level) {}
    /** A column's ground and water for a quick stand-in, as {@link #farGround} gives them. */
    protected void previewGround(int level, int x, int z, int[] out) { farGround(level, x, z, out); }
    /** A column's surface for a quick stand-in, as {@link #farSurface} gives it. */
    protected Surface previewSurface(int level, int x, int z, int ground, int water, int slope) { return farSurface(level, x, z, ground, water, slope); }

    /**
     * Blocks a far forest's top stands above its ground at one voxel: about the height of that kind of tree, varied from
     * voxel to voxel. A generator that plants trees of its own heights on a surface answers with those, so near and far join.
     */
    protected int crownHeight(Surface surface, BlockState leaves, int wx, int ground, int wz, int voxel) {
        int roll = (int) Math.floorMod(mix(wx, 0x43524F574EL, wz) >>> 20, 100);
        Block block = leaves.getBlock();
        if (block == Blocks.JUNGLE_LEAVES) return 7 + roll % 8;
        if (block == Blocks.SPRUCE_LEAVES || block == Blocks.SNOW_BLOCK || block == Blocks.DARK_OAK_LEAVES) return 6 + roll % 7;
        return 4 + roll % 5;
    }

    /** Blocks a forest's crowns stand above the ground where trees are not drawn one by one: a voxel of the 8-block level. */
    private static final int CROWN = 8;
    /** Solid rock kept below the lowest ground in fine far columns, so cave mouths do not immediately reach {@code vy = 0}. */
    private static final int CAVE_DEPTH = 32;

    /** A surface worker reuses only fixed horizontal grids. No world, biome or strata references
     * survive a job, and a nested generator call gets independent scratch. */
    private static final class FarGrid {
        final SurfaceRuns runs = new SurfaceRuns();
        final int[] ground = new int[18 * 18], water = new int[18 * 18];
        @SuppressWarnings("unchecked") final Holder<Biome>[] biome = new Holder[256];
        final BlockState[] top = new BlockState[256], under = new BlockState[256], crown = new BlockState[256];
        final boolean[] ice = new boolean[256], isBedrock = new boolean[256];
        final Strata.Layers[] rock = new Strata.Layers[256];
        final int[] lift = new int[256], tall = new int[256], pours = new int[256];
        boolean busy;

        @Nullable FarSurfacePacket encode(int level, int bottom, short[] drops) {
            int v = 1 << level, base = bottom * 16 * v, half = v >> 1;
            int baseRow = bottom * 16;
            for (int cell = 0; cell < 256; cell++) {
                if (runs.full()) return null;
                int g = ((cell >> 4) + 1) * 18 + (cell & 15) + 1;
                int h = ground[g], w = water[g];
                boolean wet = w != DRY && w > h;
                int ceiling = wet ? (w >> level) - baseRow : Integer.MAX_VALUE;
                // Even a fraction of water in the top voxel owns that voxel.
                int groundRow = Math.min((h >> level) - baseRow, ceiling - 1);
                int pour = pours[cell] == DRY ? 0 : (pours[cell] >> level) - baseRow + 1;
                runs.start(cell);
                if (rock[cell] != null) rock[cell].emit(runs, base + half, v, (h >> level) - baseRow);
                runs.until(groundRow - 1, isBedrock[cell] ? under[cell] : STONE);
                runs.until(groundRow, under[cell] == AIR && pour >= groundRow ? WATER : under[cell]);
                BlockState cap = top[cell];
                if (isBedrock[cell] && cap == STONE && groundRow < (h >> level) - baseRow) cap = under[cell];
                runs.until(groundRow + 1, cap == AIR && pour > groundRow ? WATER : cap);
                if (wet) {
                    runs.until(ceiling, WATER);
                    runs.until(ceiling + 1, ice[cell] ? Blocks.ICE.defaultBlockState() : WATER);
                } else if (crown[cell] != null) {
                    int crownEnd = ((h + Math.max(v, tall[cell])) >> level) - baseRow + 1;
                    runs.until(crownEnd, crown[cell]);
                }
                runs.until(pour, WATER);
                runs.finish();
            }
            return runs.packet(level, bottom, drops, biome);
        }

        void release() {
            Arrays.fill(biome, null);
            Arrays.fill(rock, null);
            Arrays.fill(crown, null);
            Arrays.fill(lift, 0);
            Arrays.fill(tall, 0);
            busy = false;
        }
    }

    private static final ThreadLocal<FarGrid> FAR_GRID = ThreadLocal.withInitial(FarGrid::new);

    private void farColumn(int level, int columnX, int columnZ, FarColumn out, boolean packets, boolean materialize, boolean dense, boolean preview) {
        FarGrid grid = FAR_GRID.get();
        if (grid.busy) grid = new FarGrid();
        grid.busy = true;
        try {
            fillFarColumn(level, columnX, columnZ, out, packets, materialize, dense, preview, grid);
        } finally {
            grid.release();
        }
    }

    private void fillFarColumn(int level, int columnX, int columnZ, FarColumn out, boolean packets,
                               boolean materialize, boolean dense, boolean preview, FarGrid grid) {
        out.packet = null;
        out.depths = null;
        out.poured = null;
        out.provisional = false;
        int v = 1 << level, width = 16 * v, x0 = columnX * width, z0 = columnZ * width, half = v >> 1;
        // Level 0 shares the exact 18x18 ground + 16x16 surface + layers cache with near cubes.
        Column cachedL0 = !preview && level == 0 ? nearColumnForFar(columnX, columnZ) : null;
        int[] ground = grid.ground, water = grid.water;
        if (cachedL0 != null) {
            System.arraycopy(cachedL0.water, 0, water, 0, water.length);
            for (int i = 0; i < 18 * 18; i++) {
                int w = water[i];
                int floor = w == DRY ? Integer.MIN_VALUE : w - Math.max(width, FarColumn.DEEPEST);
                ground[i] = Math.max(cachedL0.height[i], floor);
            }
        } else {
            int[] sample = new int[2];
            for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                if (preview) previewGround(level, x0 + (i - 1) * v + half, z0 + (j - 1) * v + half, sample);
                else farGround(level, x0 + (i - 1) * v + half, z0 + (j - 1) * v + half, sample);
                // Far below a water surface nothing shows, so deep seabeds are raised to save sections, but not to where the
                // water over them would look shallower than it does a level further out.
                int floor = sample[1] == DRY ? Integer.MIN_VALUE : sample[1] - Math.max(width, FarColumn.DEEPEST);
                ground[j * 18 + i] = Math.max(sample[0], floor);
                water[j * 18 + i] = sample[1];
            }
        }
        // Room for giant sequoias out to 16-block voxels (when farGiants allows).
        boolean giants = !preview && v <= 16 && farGiants(x0 + width / 2, z0 + width / 2, v);
        Holder<Biome>[] biome = grid.biome;
        BlockState[] top = grid.top, under = grid.under, crown = grid.crown;
        boolean[] ice = grid.ice, isBedrock = grid.isBedrock;
        Strata.Layers[] rock = grid.rock;
        int[] lift = grid.lift, tall = grid.tall, pours = grid.pours;
        Arrays.fill(pours, DRY);
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        boolean anyRock = false, anyBedrockUnder = false, anyTrees = false;
        boolean checkTrees = v <= 4 && !preview && !giants;
        for (int cz = 0; cz < 16; cz++) for (int cx = 0; cx < 16; cx++) {
            int g = (cz + 1) * 18 + cx + 1, h = ground[g], cell = cz * 16 + cx;
            int wx = x0 + cx * v + half, wz = z0 + cz * v + half;
            Surface surface;
            Strata.Layers cellRock;
            if (cachedL0 != null) {
                surface = farCover(cachedL0.surface[cell], wx, wz);
                cellRock = cachedL0.layers[cell];
            } else {
                int slope = (Math.abs(ground[g + 1] - ground[g - 1]) + Math.abs(ground[g + 18] - ground[g - 18])) / v;
                surface = preview ? previewSurface(level, wx, wz, h, water[g], slope) : farSurface(level, wx, wz, h, water[g], slope);
                cellRock = preview ? null : layers(wx, wz);
            }
            biome[cell] = surface.biome();
            top[cell] = surface.top();
            ice[cell] = water[g] > h && iced(surface, wx, wz);
            // Cold dry ground under the snow Vegetation lays on it nearer.
            if (water[g] <= h && Trees.snowy(surface) && !top[cell].is(Blocks.ICE) && !top[cell].is(Blocks.PACKED_ICE)
                    && !top[cell].is(Blocks.POWDER_SNOW)) top[cell] = SNOW_BLOCK;
            boolean cellBedrock = cliffRock(surface.under());
            isBedrock[cell] = cellBedrock;
            if (cellBedrock) anyBedrockUnder = true;
            under[cell] = v > 2 && !cellBedrock ? STONE : surface.under();
            rock[cell] = cellRock;
            if (cellRock != null) anyRock = true;
            if (checkTrees && !anyTrees && (surface.trees() > 0 || ModdedBiomes.isModdedBiome(surface.biome()))) {
                anyTrees = true;
            }
            // Voxels wider than a tree show forests as leaves. The ground voxel turns to leaves and its top rises by a
            // tree's height, each 8-block square or wider voxel by its own, so a far forest stands above the ground
            // round it with an uneven top, as the trees nearer do, instead of as one flat slab of leaves.
            if (v >= 8) {
                BlockState leaves = water[g] > h ? null : canopy(surface, wx, wz, v);
                if (leaves != null) {
                    top[cell] = leaves;
                    lift[cell] = crownHeight(surface, leaves, wx, h, wz, v);
                }
            } else if (preview && water[g] <= h) {
                // A quick stand-in rasterises no trees: forests stand as the crowns the 8-block level draws, one to
                // each 8-block square, until the real column brings the trees themselves.
                int sx = (wx & ~7) + 4, sz = (wz & ~7) + 4;
                crown[cell] = canopy(surface, sx, sz, 8);
                if (crown[cell] != null) {
                    tall[cell] = crownHeight(surface, crown[cell], sx, h, sz, 8);
                    max = Math.max(max, h + Math.max(v, tall[cell]));
                }
            }
            min = Math.min(min, h);
            max = Math.max(max, Math.max(h, water[g]));
            // Where water steps down beside this column it pours over the edge here, as it does up close, rather
            // than leaving a dark slot under the higher water's lip.
            int beside = Math.max(Math.max(water[g - 1], water[g + 1]), Math.max(water[g - 18], water[g + 18]));
            if (beside != DRY && beside > Math.max(h, water[g]) && (v <= 8 || water[g] > h)) {
                pours[cell] = Math.floorDiv(beside, v) * v;
                max = Math.max(max, beside);
            }
        }
        for (int cell = 0; cell < 256; cell++) if (lift[cell] != 0) {
            int g = ((cell >> 4) + 1) * 18 + (cell & 15) + 1;
            ground[g] += lift[cell];
            max = Math.max(max, ground[g]);
        }
        int surfaceMax = max;
        // Room for trees: drawn as they are out to 4-block voxels, sequoias out to 16 (when farGiants allows).
        if (giants) max += Sequoia.TALLEST + 2;
        else if (v <= 4) max += preview ? 2 * CROWN : Trees.TALLEST + 2;
        else if (v == 8) max += v;
        int depth = level <= Far.EDIT_LEVELS ? Math.max(v, CAVE_DEPTH) : v;
        int bottom = (min - depth) >> (level + 4), highest = max >> (level + 4);
        // Columns taller than the section budget keep their top, where the view is.
        bottom = Math.max(bottom, highest - Far.MAX_SECTIONS + 1);
        int sections = highest - bottom + 1, base = bottom * width;
        out.bottom = bottom;
        for (int cz = 0; cz < 16; cz++) for (int cx = 0; cx < 16; cx++) {
            int g = (cz + 1) * 18 + cx + 1;
            out.drops[cz * 16 + cx] = drop(ground[g], water[g], base, v);
            // At one block to a voxel the voxels say it themselves.
            if (v > 1 && water[g] != DRY && water[g] > ground[g] && !ice[cz * 16 + cx]) {
                if (out.depths == null) out.depths = new byte[256];
                // From the top that is drawn: water pouring in from beside stands whole voxels over this column's own.
                int pour = grid.pours[cz * 16 + cx], over = pour == DRY ? 0 : Math.max(0, (pour >> level) - (water[g] >> level)) * v;
                out.depths[cz * 16 + cx] = (byte) Math.min(255L, (long) water[g] - ground[g] + over);
                if (over > 0) (out.poured == null ? out.poured = new int[256] : out.poured)[cz * 16 + cx] = over;
            }
        }
        boolean ranTrees = !preview && (giants || (v <= 4 && (anyTrees || mayHaveTreesNear(x0, z0, width))));
        // Sample the surface and its material boundaries. Exceptionally fragmented columns
        // that exceed the wire budget fall back to the section generator below.
        if (packets) {
            SurfaceRuns runs = grid.runs;
            runs.reset(sections * 16);
            if (ranTrees) rasterizeTrees(level, x0, z0, bottom, sections * 16, v > 4, runs::tree);
            out.packet = grid.encode(level, bottom, out.drops);
            if (out.packet != null) {
                if (materialize) out.sections.addAll(out.packet.materialize(biomeIds));
                return;
            }
        }
        if (dense) fillSections(grid, out, level, x0, z0, sections, min, surfaceMax, ranTrees,
                giants, anyRock, anyBedrockUnder);
    }

    /** Reference, opt-out and exceptionally fragmented columns. Keep section writes out of the surface loop. */
    private void fillSections(FarGrid grid, FarColumn out, int level, int x0, int z0, int sections,
                              int min, int surfaceMax, boolean ranTrees, boolean giants, boolean anyRock,
                              boolean anyBedrockUnder) {
        int v = 1 << level, width = 16 * v, half = v >> 1, bottom = out.bottom;
        int[] ground = grid.ground, water = grid.water, tall = grid.tall, pours = grid.pours;
        Holder<Biome>[] biome = grid.biome;
        BlockState[] top = grid.top, under = grid.under, crown = grid.crown;
        boolean[] ice = grid.ice, isBedrock = grid.isBedrock;
        Strata.Layers[] rock = grid.rock;
        boolean canPacket = v >= 8 && !giants && !anyRock;
        Holder<Biome> centerBiome = biome[8 * 16 + 8];
        boolean uniformBiome = true;
        for (int qz = 0; qz < 4 && uniformBiome; qz++) for (int qx = 0; qx < 4; qx++) {
            if (biome[(qz * 4 + 1) * 16 + qx * 4 + 1] != centerBiome) { uniformBiome = false; break; }
        }
        LevelChunkSection[] stack = new LevelChunkSection[sections];
        boolean[] nonEmpty = new boolean[sections];
        boolean[] allStone = new boolean[sections];
        BlockState iceState = Blocks.ICE.defaultBlockState();
        for (int si = 0; si < sections; si++) {
            int sectionY = (bottom + si) * width;
            // Sky sections strictly above all ground, water, standing crowns and pours hold only air until farTrees writes them.
            if (sectionY > surfaceMax) continue;
            if (canPacket) {
                // Dense oracle for packet-eligible columns (v >= 8, !giants, !anyRock): preserve exact (y, z, x) palette order.
                LevelChunkSection section = new LevelChunkSection(
                        new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                        farBiomes(biome, uniformBiome));
                boolean wrote = false;
                for (int vy = 0; vy < 16; vy++) {
                    int y0 = sectionY + vy * v;
                    if (y0 > surfaceMax) break;
                    for (int cz = 0; cz < 16; cz++) for (int cx = 0; cx < 16; cx++) {
                        int g = (cz + 1) * 18 + cx + 1, cell = cz * 16 + cx;
                        BlockState state = voxel(ground[g], water[g], y0, v, top[cell], under[cell]);
                        if (state == WATER && ice[cell] && y0 + v > water[g]) state = iceState;
                        if (ground[g] >= y0 + v && state != WATER && state == STONE && isBedrock[cell]) state = under[cell];
                        if (state == AIR && crown[cell] != null && ground[g] < y0 && ground[g] >= y0 - Math.max(v, tall[cell])) state = crown[cell];
                        if (state == AIR && y0 <= pours[cell]) state = WATER;
                        if (state != AIR) {
                            section.setBlockState(cx, vy, cz, state, false);
                            wrote = true;
                        }
                    }
                }
                if (wrote) {
                    stack[si] = section;
                    nonEmpty[si] = true;
                }
                continue;
            }
            // Fast dense path for L1–L2 (v <= 4), giant groves and strata columns:
            // 1. Solid-stone underground sections use a single-valued PalettedContainer (0 setBlockState calls instead of 4,096).
            int topRowY = sectionY + 15 * v;
            if (!anyRock && !anyBedrockUnder && topRowY + 3 * v <= min) {
                stack[si] = new LevelChunkSection(
                        new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, STONE, PalettedContainer.Strategy.SECTION_STATES),
                        farBiomes(biome, uniformBiome));
                nonEmpty[si] = true;
                allStone[si] = true;
                continue;
            }
            // 2. Mixed surface sections hoist per-column lookups into the outer (cz, cx) loop and skip all air rows above colMaxY.
            LevelChunkSection section = new LevelChunkSection(
                    new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                    farBiomes(biome, uniformBiome));
            boolean wrote = false;
            for (int cz = 0; cz < 16; cz++) {
                int gRow = (cz + 1) * 18 + 1, cRow = cz << 4;
                for (int cx = 0; cx < 16; cx++) {
                    int g = gRow + cx, cell = cRow | cx;
                    int h = ground[g], w = water[g], pour = pours[cell];
                    BlockState crownState = crown[cell];
                    int crownSpan = crownState != null ? Math.max(v, tall[cell]) : 0;
                    int crownTop = crownState != null ? h + crownSpan : Integer.MIN_VALUE;
                    int colMaxY = Math.max(Math.max(h, w), Math.max(pour, crownTop));
                    if (colMaxY < sectionY) continue;
                    int maxVy = Math.min(15, (colMaxY - sectionY) >> level);
                    int ceiling = (w != DRY && w > h) ? Math.floorDiv(w, v) * v : Integer.MAX_VALUE;
                    BlockState topState = top[cell], underState = under[cell];
                    boolean cellIce = ice[cell], cellBedrock = isBedrock[cell];
                    Strata.Layers cellRock = rock[cell];
                    for (int vy = 0; vy <= maxVy; vy++) {
                        int y0 = sectionY + vy * v;
                        BlockState state;
                        if (ceiling != Integer.MAX_VALUE && y0 >= ceiling) {
                            state = y0 == ceiling ? WATER : AIR;
                        } else if (h < y0) {
                            state = ceiling == Integer.MAX_VALUE ? AIR : WATER;
                        } else if (h < y0 + v || y0 + v == ceiling) {
                            state = topState;
                        } else {
                            state = (h < y0 + 2 * v || y0 + 2 * v == ceiling) ? underState : STONE;
                        }
                        if (state == WATER && cellIce && y0 + v > w) state = iceState;
                        if (h >= y0 + v && state != WATER) {
                            if (cellRock != null) state = cellRock.at(y0 + half);
                            else if (state == STONE && cellBedrock) state = underState;
                        }
                        if (state == AIR && crownState != null && h < y0 && h >= y0 - crownSpan) state = crownState;
                        if (state == AIR && y0 <= pour) state = WATER;
                        if (state != AIR) {
                            section.setBlockState(cx, vy, cz, state, false);
                            wrote = true;
                        }
                    }
                }
            }
            if (wrote) {
                stack[si] = section;
                nonEmpty[si] = true;
            }
        }
        if (ranTrees) farTrees(level, x0, z0, bottom, stack, nonEmpty, biome, uniformBiome, v > 4);
        for (int si = 0; si < sections; si++) {
            if (!nonEmpty[si]) {
                out.sections.add(null);
                continue;
            }
            LevelChunkSection section = stack[si];
            if (!allStone[si]) section.recalcBlockCounts();
            out.sections.add(section.hasOnlyAir() ? null : section);
        }
    }

    /**
     * The block a voxel of {@code v} blocks starting at y0 stands for: ground once any of it is,
     * its top block if the voxel above is not ground, and under standing water the water's top
     * voxel is all water, so shallow lakes still show from afar. The column's drop then lowers the
     * voxels so the top one ends at the real height.
     */
    private static BlockState voxel(int h, int water, int y0, int v, BlockState top, BlockState under) {
        int ceiling = Integer.MAX_VALUE;
        if (water != DRY && water > h) {
            ceiling = Math.floorDiv(water, v) * v;
            if (y0 >= ceiling) return y0 == ceiling ? WATER : AIR;
        }
        if (h < y0) return ceiling == Integer.MAX_VALUE ? AIR : WATER;
        if (h < y0 + v || y0 + v == ceiling) return top;
        return h < y0 + 2 * v || y0 + 2 * v == ceiling ? under : STONE;
    }

    /**
     * How far a voxel column's stack sits below the voxel grid, in 1/{@link Far#DROP_UNIT}
     * blocks, so the top of its highest ground or water voxel lands on the real surface: the top
     * of the ground, or the water's surface a little under the top of its top block, as near
     * water is drawn.
     */
    private static short drop(int h, int water, int base, int v) {
        double surface = (water != DRY && water > h ? water + Far.WATER_SURFACE : h + 1) - base;
        int row = (int) Math.ceil(surface / v) - 1;
        double drop = (row + 1) * (double) v - surface;
        return (short) Math.clamp(Math.round(drop * Far.DROP_UNIT), 0, v * Far.DROP_UNIT - 1);
    }

    private PalettedContainer<Holder<Biome>> farBiomes(Holder<Biome>[] biome, boolean uniform) {
        PalettedContainer<Holder<Biome>> container = new PalettedContainer<>(biomeIds, biome[8 * 16 + 8], PalettedContainer.Strategy.SECTION_BIOMES);
        if (uniform) return container;
        for (int qz = 0; qz < 4; qz++) for (int qx = 0; qx < 4; qx++) {
            Holder<Biome> b = biome[(qz * 4 + 1) * 16 + qx * 4 + 1];
            for (int qy = 0; qy < 4; qy++) container.set(qx, qy, qz, b);
        }
        return container;
    }

    /** Tree crowns can occupy a few hundred voxels in a column hundreds of rows tall.
     * Index just those voxels, retaining first-touch order for the dense reference path. */
    private static final class FarTreeScratch {
        private final Int2IntOpenHashMap slots = new Int2IntOpenHashMap(512);
        int[] touched = new int[512], leafCount = new int[512], logCount = new int[512], snowCount = new int[512];
        BlockState[] leafKind = new BlockState[512], logKind = new BlockState[512];

        FarTreeScratch() { slots.defaultReturnValue(-1); }

        int mark(int voxel) {
            int k = slots.size();
            int previous = slots.putIfAbsent(voxel, k);
            if (previous >= 0) return previous;
            if (k == touched.length) {
                int n = k * 2;
                touched = Arrays.copyOf(touched, n);
                leafCount = Arrays.copyOf(leafCount, n);
                logCount = Arrays.copyOf(logCount, n);
                snowCount = Arrays.copyOf(snowCount, n);
                leafKind = Arrays.copyOf(leafKind, n);
                logKind = Arrays.copyOf(logKind, n);
            }
            touched[k] = voxel;
            return k;
        }

        void clear() {
            int n = slots.size();
            if (n > 16384) { FAR_TREE_SCRATCH.remove(); return; }
            slots.clear();
            Arrays.fill(leafCount, 0, n, 0);
            Arrays.fill(logCount, 0, n, 0);
            Arrays.fill(snowCount, 0, n, 0);
            Arrays.fill(leafKind, 0, n, null);
            Arrays.fill(logKind, 0, n, null);
        }
    }

    private static final ThreadLocal<FarTreeScratch> FAR_TREE_SCRATCH = ThreadLocal.withInitial(FarTreeScratch::new);

    /**
     * Rasterises the real trees into voxels of 1, 2 or 4 blocks, or only the sequoias into wider
     * ones: a voxel turns to crown or log once a quarter of it is tree (an eighth for sequoias, whose
     * crowns are looser than a voxel that wide), and to log only where the trunk has next to no leaves by it.
     */
    private void farTrees(int level, int x0, int z0, int bottom, LevelChunkSection[] stack, boolean[] nonEmpty,
                          Holder<Biome>[] biome, boolean uniformBiome, boolean giantsOnly) {
        rasterizeTrees(level, x0, z0, bottom, stack.length * 16, giantsOnly, (x, y, z, state) -> {
            int si = y >> 4;
            LevelChunkSection section = stack[si];
            if (section == null) {
                section = new LevelChunkSection(
                        new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                        farBiomes(biome, uniformBiome));
                stack[si] = section;
            } else if (!section.getBlockState(x, y & 15, z).isAir()) return;
            section.setBlockState(x, y & 15, z, state, false);
            nonEmpty[si] = true;
        });
    }

    @FunctionalInterface
    private interface FarTreeWriter { void place(int x, int row, int z, BlockState state); }

    private void rasterizeTrees(int level, int x0, int z0, int bottom, int height, boolean giantsOnly, FarTreeWriter writer) {
        int v = 1 << level, width = 16 * v, baseY = bottom * width;
        FarTreeScratch scratch = FAR_TREE_SCRATCH.get();
        try {
            TreeShape.Sink sink = (x, y, z, state, kind) -> {
                if (kind == TreeShape.GROUND) return;
                int vx = (x - x0) >> level, vz = (z - z0) >> level, vy = (y - baseY) >> level;
                if (vx < 0 || vz < 0 || vx > 15 || vz > 15 || vy < 0 || vy >= height) return;
                int i = (vy * 16 + vz) * 16 + vx;
                Block block = state.getBlock();
                // Crowns and trunks only: vines, cocoa and roots are too small to show.
                if (block instanceof LeavesBlock || block instanceof HugeMushroomBlock) { int k = scratch.mark(i); scratch.leafCount[k]++; scratch.leafKind[k] = state; }
                else if (block instanceof RotatedPillarBlock && block != Blocks.MUDDY_MANGROVE_ROOTS) { int k = scratch.mark(i); scratch.logCount[k]++; scratch.logKind[k] = state; }
                else if (block == Blocks.SNOW) { int k = scratch.mark(i); scratch.snowCount[k]++; }
            };
            farTreeBlocks(x0, baseY, z0, x0 + width - 1, baseY + height * v - 1, z0 + width - 1, giantsOnly, v < RegionalTrees.FLAT_MATS, sink);
            int touchedCount = scratch.slots.size();
            int[] leafCount = scratch.leafCount, logCount = scratch.logCount, snowCount = scratch.snowCount;
            BlockState[] leafKind = scratch.leafKind, logKind = scratch.logKind;
            if (touchedCount == 0) return;
            int quarter = Math.max(1, v * v * v / (giantsOnly ? 8 : 4));
            // A sequoia's crown is clumps on long branches: a wide voxel shows as crown on far fewer leaves. Its trunk is
            // drawn as crown too: out here the forest round it is a flat sheet of leaves, and a voxel-wide trunk on that
            // is a brown post, where a dark spire is what a giant looks like from this far.
            int loose = giantsOnly ? v * v * v / 24 : Integer.MAX_VALUE;
            int[] touched = scratch.touched;
            for (int k = 0; k < touchedCount; k++) {
                int i = touched[k];
                int vx = i & 15, vz = i >> 4 & 15, vy = i >> 8;
                if (!farTreeShows(scratch, k, v, quarter, giantsOnly) && leafCount[k] < loose) continue;
                // A trunk inside its crown shows as crown: a voxel is log only where the trunk stands nearly bare, or a
                // thick trunk under a thin top would stand out of the forest as a brown post as wide as the voxel.
                BlockState state = leafCount[k] >= loose || leafCount[k] * 4 >= logCount[k] ? leafKind[k] : logCount[k] < quarter ? null : giantsOnly ? Vegetation.leaves(Tree.SEQUOIA) : logKind[k];
                // Crowns' top leaves under snow that covers a quarter of the voxel, lying in it or just above, show white;
                // the leaves below them stay green, as the trees' sides do nearer.
                int above = scratch.slots.get(i + 256);
                int snow = snowCount[k] + (above >= 0 ? snowCount[above] : 0);
                boolean covered = above >= 0 && farTreeCovers(scratch, above, v, quarter, giantsOnly);
                if (state == leafKind[k] && !covered && snow > 0 && snow * 4 >= v * v) state = SNOW_BLOCK;
                if (state != null) writer.place(vx, vy, vz, farTreeBlock(state, x0 + vx * v, z0 + vz * v, v));
            }
        } finally {
            scratch.clear();
        }
    }

    /** The trees' blocks that {@link #rasterizeTrees} counts into far voxels. */
    void farTreeBlocks(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, boolean mats, TreeShape.Sink sink) {
        vegetation.trees(x0, y0, z0, x1, y1, z1, giantsOnly, mats, sink);
    }

    /**
     * Whether a far voxel shows: it holds {@link #farTreeBaseFill} blocks of a tree, or over a voxel of the same column
     * that shows, {@link #farTreeFill}, and they are not nearly all trunk. It goes by the counts below alone, whatever
     * order the voxels are asked in.
     */
    private boolean farTreeShows(FarTreeScratch scratch, int slot, int v, int quarter, boolean giantsOnly) {
        while (true) {
            BlockState leaves = scratch.leafKind[slot];
            int leafCount = scratch.leafCount[slot], logCount = scratch.logCount[slot], count = leafCount + logCount;
            // A few leaves round much more trunk than leaf, and not a quarter of log, are not drawn: nothing stands on them.
            if (leafCount * 4 < logCount && logCount < quarter) return false;
            if (giantsOnly || leaves == null) return count >= quarter;
            if (count < farTreeFill(leaves, v, quarter)) return false;
            if (count >= farTreeBaseFill(leaves, v, quarter)) return true;
            slot = scratch.slots.get(scratch.touched[slot] - 256);
            if (slot < 0) return false;
        }
    }

    /**
     * Whether the voxel above keeps a voxel's snow from showing: a quarter of it leaves or log, and where the generator
     * asks its trees for another share than a quarter, whether that voxel above is drawn.
     */
    private boolean farTreeCovers(FarTreeScratch scratch, int above, int v, int quarter, boolean giantsOnly) {
        BlockState leaves = scratch.leafKind[above];
        int leafCount = scratch.leafCount[above], logCount = scratch.logCount[above];
        if (giantsOnly || leaves == null || farTreeFill(leaves, v, quarter) == quarter && farTreeBaseFill(leaves, v, quarter) == quarter)
            return leafCount >= quarter || logCount >= quarter;
        return farTreeShows(scratch, above, v, quarter, giantsOnly);
    }

    /** How many of a far voxel's {@code v*v*v} blocks a tree with these leaves must fill for the voxel to show it. */
    protected int farTreeFill(BlockState leaves, int v, int quarter) { return quarter; }

    /** As {@link #farTreeFill}, for a voxel with no shown voxel under it, as at a crown's foot; at least as many. */
    protected int farTreeBaseFill(BlockState leaves, int v, int quarter) { return farTreeFill(leaves, v, quarter); }

    /** The block a far voxel of {@code v} blocks shows for a tree's leaves or log at a column. */
    protected BlockState farTreeBlock(BlockState tree, int x, int z, int v) { return tree; }

    /**
     * Leaves for a far cell that trees cover, or null. Uses tree()'s placement odds, since a voxel
     * many blocks wide cannot follow individual trees.
     */
    private BlockState canopy(Surface surface, int wx, int wz, int v) {
        if (surface.top() != GRASS && surface.top() != MUD && !surface.top().is(Blocks.PODZOL) || surface.trees() <= 0) return null;
        boolean certain = certainTree(surface);
        int trees = certain ? surface.trees() : Trees.effectiveTrees(surface.trees(), farCanopy(wx, wz, v));
        if (trees <= 0) return null;
        long r = mix(wx, v, wz);
        Tree kind = surface.tree((int) Math.floorMod(r >>> 24, 10));
        // Thousandths covered, from the trees' attempts per 256 columns. Crowns standing a voxel tall (8 blocks) show
        // their shaded sides and hide the ground between them, so a crown covering about 20 columns looks as dense as
        // the trees drawn nearer. Leaves lying flat on wider voxels show neither, so they cover what a crown's 4-block
        // voxels fill nearer, about 80 columns, overlapping at random: 1 - e^-(trees per column x 80). Otherwise
        // forests turn paler and browner past the last standing crowns.
        int attempts = trees * Trees.full(kind);
        int covered = v <= 8 ? attempts * 3 / 4 : (int) (1000 * (1 - Math.exp(-attempts / 25600.0 * 80)));
        if (!certain && Math.floorMod(r, 1000) >= Math.min(950, covered)) return null;
        // Where snow falls it lies on most crowns, as it does on the trees nearer.
        return Trees.snowy(surface) && Math.floorMod(r >>> 40, 3) != 0 ? SNOW_BLOCK : farTreeBlock(Vegetation.leaves(kind), wx, wz, v);
    }

    /**
     * Whether vanilla's structures and other mods' may take some ground of the surface, as
     * {@link VanillaStructures.Host#sites} asks it, or null where any may. The same for as long as the world is open.
     */
    @Nullable protected java.util.function.Predicate<List<net.minecraft.world.level.levelgen.structure.BoundingBox>> structureSites() { return null; }

    /** Whether wrecks and ruins of the sea are left out where the water does not cover them: {@link VanillaStructures.Host#drowns}. */
    protected boolean drownsStructures() { return false; }

    /** Whether a structure is a wreck or a ruin of the sea: what {@link #drownsStructures} is about. */
    public static boolean liesInTheSea(net.minecraft.world.level.levelgen.structure.Structure structure) { return VanillaStructures.lies(structure); }

    // Cubes --------------------------------------------------------------------------------------

    @Override public LevelChunkSection generate(int cx, int cy, int cz) { return generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>()); }

    @Override public void attach(ServerLevel level) {
        detached = false;
        below.attach(level.registryAccess(), level.dimensionType());
        vanilla = new VanillaStructures(level, new StructureHost(), seed);
    }

    /** For tests: reads a base cube through {@link StructureHost#cube(int, int, int)}. */
    @Nullable LevelChunkSection structureCube(int cx, int cy, int cz) { return new StructureHost().cube(cx, cy, cz); }

    /** For tests: this generator's structures from some registries, as {@link #attach} makes them for a level. */
    VanillaStructures attachStructures(net.minecraft.core.RegistryAccess registries, net.minecraft.world.level.levelgen.RandomState randomState) {
        detached = false;
        VanillaStructures made = new VanillaStructures(null, registries, randomState, true, new StructureHost(), seed);
        vanilla = made;
        return made;
    }

    @Override public void loaded(int cubeX, int cubeY, int cubeZ) {
        VanillaStructures structures = vanilla;
        if (structures != null) structures.warm(cubeX, cubeZ);
    }

    @Override public void detach() {
        detached = true;
        VanillaStructures structures = vanilla;
        if (structures != null) structures.close();
    }

    /** Set when the world closes, so base cubes queued for structure layouts are not made. */
    private volatile boolean detached;
    /** Base cubes queued for structure layouts and not yet made, at most {@link #MOST_PREPARED}. */
    private final java.util.concurrent.atomic.AtomicInteger preparing = new java.util.concurrent.atomic.AtomicInteger();
    private static final int MOST_PREPARED = 4096;

    @Override public LevelChunkSection generate(int cx, int cy, int cz, List<CompoundTag> blockEntities, List<CompoundTag> entities) {
        return generate(cx, cy, cz, blockEntities, entities, new ArrayList<>(), new ArrayList<>());
    }

    /**
     * Generates a read-only cube's blocks and biomes identically to {@link #generate(int, int, int, List, List, List, List)}
     * for zoom snapshots, skipping bee-nest NBT, pending-tick lists, and stray entity/tick pruning that
     * zoom snapshots discard, and fast-pathing pure-sky cubes to a uniform air section.
     */
    public LevelChunkSection generateZoom(int cx, int cy, int cz) {
        Column col = column(cx, cz);
        int y0 = cy << 4;
        VanillaStructures structures = vanilla;
        if (y0 > Math.max(col.max + vegetation.tallest(cx, cz), col.maxWater)
                && !vegetation.hasOverhangingTrees(cx, cz, y0, col.max)) {
            LevelChunkSection air = new LevelChunkSection(
                    new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                    biomes(col, col.surface[8 * 16 + 8].biome()));
            if (structures == null || (structures.laidOut(cx, cz) && structures.startsAt(cx, cz).isEmpty())) {
                return air;
            }
            if (structures.place(air, cx, cy, cz, new ArrayList<>(), new ArrayList<>(), null, null)) {
                air.recalcBlockCounts();
            }
            return air;
        }
        LevelChunkSection section = terrain(cx, cy, cz, new ArrayList<>(), new ArrayList<>());
        if (structures != null && structures.place(section, cx, cy, cz, new ArrayList<>(), new ArrayList<>(), null, null)) {
            section.recalcBlockCounts();
        }
        return section;
    }

    @Override public LevelChunkSection generate(int cx, int cy, int cz, List<CompoundTag> blockEntities, List<CompoundTag> entities,
                                                List<io.earthplatform.minecraft.cubic.CubeCodec.PendingTick<Block>> blockTicks,
                                                List<io.earthplatform.minecraft.cubic.CubeCodec.PendingTick<net.minecraft.world.level.material.Fluid>> fluidTicks) {
        LevelChunkSection section = terrain(cx, cy, cz, blockEntities, entities);
        Vegetation.bees(section, cx << 4, cy << 4, cz << 4, blockEntities);
        VanillaStructures structures = vanilla;
        if (structures != null && structures.place(section, cx, cy, cz, blockEntities, entities, blockTicks, fluidTicks)) {
            section.recalcBlockCounts();
        }
        dropStrayBlockEntities(section, cx, cy, cz, blockEntities);
        dropStrayTicks(section, cx, cy, cz, blockTicks, fluidTicks);
        return section;
    }

    /**
     * Drops block entity tags whose block a later step replaced, such as a dungeon chest carved
     * out by a neighbouring dungeon's room, so a cube's block entities always match its blocks.
     */
    private static void dropStrayBlockEntities(LevelChunkSection section, int cx, int cy, int cz, List<CompoundTag> blockEntities) {
        blockEntities.removeIf(tag -> {
            if (tag.getInt("x") >> 4 != cx || tag.getInt("y") >> 4 != cy || tag.getInt("z") >> 4 != cz) return false; // another cube's
            ResourceLocation id = ResourceLocation.tryParse(tag.getString("id"));
            BlockEntityType<?> type = id == null ? null : BuiltInRegistries.BLOCK_ENTITY_TYPE.get(id);
            BlockState state = section.getBlockState(tag.getInt("x") & 15, tag.getInt("y") & 15, tag.getInt("z") & 15);
            return type == null || !type.isValid(state);
        });
    }

    /** Drops pending structure ticks whose target block or fluid was overwritten by another structure in the same cube. */
    private static void dropStrayTicks(LevelChunkSection section, int cx, int cy, int cz,
                                       List<io.earthplatform.minecraft.cubic.CubeCodec.PendingTick<Block>> blockTicks,
                                       List<io.earthplatform.minecraft.cubic.CubeCodec.PendingTick<net.minecraft.world.level.material.Fluid>> fluidTicks) {
        if (!blockTicks.isEmpty()) {
            blockTicks.removeIf(tick -> {
                var pos = tick.pos();
                if (pos.getX() >> 4 != cx || pos.getY() >> 4 != cy || pos.getZ() >> 4 != cz) return true;
                return !section.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15).is(tick.type());
            });
        }
        if (!fluidTicks.isEmpty()) {
            fluidTicks.removeIf(tick -> {
                var pos = tick.pos();
                if (pos.getX() >> 4 != cx || pos.getY() >> 4 != cy || pos.getZ() >> 4 != cz) return true;
                return !section.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15).getFluidState().is(tick.type());
            });
        }
    }

    @Override public @Nullable net.minecraft.core.BlockPos locate(java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> structure, int x, int z, int radius) {
        VanillaStructures structures = vanilla;
        return structures == null ? null : structures.locate(structure, x, z, radius);
    }

    /**
     * What a search for a structure came to: where the nearest is and which one, or nulls.
     *
     * @param complete false if some nearer place could not be judged, as data for it is missing. With nothing found, there
     *                 may then be one after all
     * @param waiting  whether one of those is a place that the world has a say in, on the server thread: it is worked out
     *                 aside, and asking again costs nothing
     */
    public record Located(@Nullable net.minecraft.core.BlockPos at, @Nullable net.minecraft.world.level.levelgen.structure.Structure structure, boolean complete, boolean waiting) {
        static final Located NONE = new Located(null, null, true, false);
    }

    /** {@link #locate} that also says what it found and whether it could look everywhere. */
    public Located search(java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> structure, int x, int z, int radius) {
        VanillaStructures structures = vanilla;
        return structures == null ? Located.NONE : structures.search(structure, x, z, radius);
    }

    @Override public List<net.minecraft.world.level.levelgen.structure.StructureStart> structureStarts(int chunkX, int chunkZ) {
        VanillaStructures structures = vanilla;
        return structures == null ? List.of() : structures.startsAt(chunkX, chunkZ);
    }

    @Override public List<net.minecraft.world.level.levelgen.structure.StructureStart> structureStarts(int chunkX, int chunkZ,
            java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> wanted) {
        VanillaStructures structures = vanilla;
        return structures == null ? List.of() : structures.startsAt(chunkX, chunkZ, wanted);
    }

    @Override public List<net.minecraft.world.level.levelgen.structure.StructureStart> structureStarts(int chunkX, int chunkZ,
            java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> wanted, boolean probe) {
        VanillaStructures structures = vanilla;
        return structures == null ? List.of() : structures.startsAt(chunkX, chunkZ, wanted, probe);
    }

    @Override public @Nullable net.minecraft.world.level.levelgen.structure.StructureStart structureStart(net.minecraft.world.level.levelgen.structure.Structure structure, int chunkX, int chunkZ) {
        VanillaStructures structures = vanilla;
        return structures == null ? null : structures.startOf(structure, chunkX, chunkZ);
    }

    @Override public @Nullable net.minecraft.world.level.levelgen.structure.StructureStart structureStart(net.minecraft.world.level.levelgen.structure.Structure structure, int chunkX, int chunkZ, boolean probe) {
        VanillaStructures structures = vanilla;
        return structures == null ? null : structures.startOf(structure, chunkX, chunkZ, probe);
    }

    @Override public boolean structuresReady(int chunkX, int chunkZ) {
        VanillaStructures structures = vanilla;
        return structures == null || structures.ready(chunkX, chunkZ);
    }


    @Override public @Nullable net.minecraft.world.level.levelgen.structure.StructureStart placedStructure(net.minecraft.world.level.levelgen.structure.Structure structure, int chunkX, int chunkZ) {
        VanillaStructures structures = vanilla;
        return structures == null ? null : structures.placed(structure, new net.minecraft.world.level.ChunkPos(chunkX, chunkZ));
    }

    @Override public @Nullable net.minecraft.world.level.chunk.ChunkGenerator structureView() {
        VanillaStructures structures = vanilla;
        return structures == null ? null : structures.view();
    }

    /** Whether a structure clears the ground at a column around its buildings, so no tree grows there. */
    boolean cleared(int x, int z) {
        VanillaStructures structures = vanilla;
        return structures != null && structures.clears(x, z);
    }

    @Override public String structuresAt(int x, int y, int z) {
        VanillaStructures structures = vanilla;
        return structures == null ? "" : structures.describe(x, y, z);
    }

    @Override public @Nullable com.mojang.datafixers.util.Pair<net.minecraft.core.BlockPos, Holder<Biome>> findBiome(
            java.util.function.Predicate<Holder<Biome>> biomes, net.minecraft.core.BlockPos from, int radius, int step) {
        int[] sample = new int[2];
        // Searching the caves costs the most; skip it when the biome sought is none of theirs.
        boolean caves = false;
        for (Underground.Kind kind : Underground.Kind.values()) {
            Holder<Biome> cave = below.biome(kind);
            caves |= cave != null && biomes.test(cave);
        }
        for (net.minecraft.core.BlockPos.MutableBlockPos at : net.minecraft.core.BlockPos.spiralAround(net.minecraft.core.BlockPos.ZERO,
                Math.floorDiv(radius, step), net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.SOUTH)) {
            int x = from.getX() + at.getX() * step, z = from.getZ() + at.getZ() * step;
            ground(x, z, sample);
            int ground = sample[0], water = sample[1];
            Holder<Biome> top = coverAt(x, z, ground, water).biome();
            if (biomes.test(top)) return com.mojang.datafixers.util.Pair.of(new net.minecraft.core.BlockPos(x, Math.max(ground, water) + 1, z), top);
            // Lush and dripstone caves and the deep dark, every 32 blocks down to vanilla's Y -64 under the local floor.
            if (!caves) continue;
            int floor = below.floor(x, z);
            for (int y = ground - 32; y >= floor - 128; y -= 32) {
                Holder<Biome> cave = below.biome(below.kind(x >> 4, y >> 4, z >> 4));
                if (cave != null && biomes.test(cave)) return com.mojang.datafixers.util.Pair.of(new net.minecraft.core.BlockPos(x, y, z), cave);
            }
        }
        return null;
    }

    /** The biome vanilla code sees at a block: the cave biome deep under the ground, else the column's. */
    Holder<Biome> biomeAt(int x, int y, int z) {
        Column col = column(x >> 4, z >> 4);
        int cy = y >> 4;
        if ((cy << 4) + 15 < col.min - 6) {
            Holder<Biome> cave = below.biome(below.kind(x >> 4, cy, z >> 4));
            if (cave != null) return cave;
        }
        return col.surface[(z & 15) * 16 + (x & 15)].biome();
    }

    /**
     * The biome at a block worked out from that spot alone, without building and caching its whole
     * column, for biome searches (/locate biome, biome compasses) that sample far and wide.
     */
    @Override public Holder<Biome> biome(int x, int y, int z) {
        int[] sample = new int[2];
        ground(x + 1, z, sample); int east = sample[0];
        ground(x - 1, z, sample); int west = sample[0];
        ground(x, z + 1, sample); int south = sample[0];
        ground(x, z - 1, sample); int north = sample[0];
        ground(x, z, sample);
        int cy = y >> 4;
        if ((cy << 4) + 15 < Math.min(Math.min(east, west), Math.min(Math.min(south, north), sample[0])) - 6) {
            Holder<Biome> cave = below.biome(below.kind(x >> 4, cy, z >> 4));
            if (cave != null) return cave;
        }
        return surface(x, z, sample[0], sample[1], Math.abs(east - west) + Math.abs(south - north)).biome();
    }

    /** Threads that make the base cubes a structure layout reads (see {@link StructureHost#prepare}). */
    private static final java.util.concurrent.ExecutorService STRUCTURE_TERRAIN = java.util.concurrent.Executors.newFixedThreadPool(
            Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() - 2)),
            io.earthplatform.geography.globe.NamedThreads.numbered("Earth structure terrain", Thread.NORM_PRIORITY - 1));

    /** What vanilla structure code reads of this world: the terrain before structures. */
    private final class StructureHost implements VanillaStructures.Host {
        @Override public int ground(int x, int z) { return surfaceY(x, z); }
        @Override public int water(int x, int z) { return waterY(x, z); }
        @Override public Holder<Biome> biome(int x, int y, int z) { return biomeAt(x, y, z); }
        @Override public int floor(int x, int z) { return below.floor(x, z); }
        @Override public int seaLevel() { return SurfaceGenerator.this.seaLevel() + 1; }
        @Override public java.util.function.Predicate<List<net.minecraft.world.level.levelgen.structure.BoundingBox>> sites() { return structureSites(); }
        @Override public boolean drowns() { return drownsStructures(); }
        // Elsewhere what is laid out stays as it is, as it always did.
        @Override public long lackMark() { return drownsStructures() ? SurfaceGenerator.this.lackMark() : 0; }
        @Override @Nullable public java.util.function.BooleanSupplier lackedSince(long mark) { return drownsStructures() ? SurfaceGenerator.this.lackedSince(mark) : null; }
        @Override public java.util.stream.Stream<Holder<Biome>> possibleBiomes() {
            return biomeRegistry.holders().filter(h -> h.is(BiomeTags.IS_OVERWORLD)).map(h -> (Holder<Biome>) h);
        }
        @Override public BlockState fill(int x, int y, int z, int depth) {
            Surface surface = column(x >> 4, z >> 4).surface[(z & 15) * 16 + (x & 15)];
            return depth <= 0 ? surface.top() : depth < 4 ? surface.under() : below.rock(x, y, z, below.floor(x, z));
        }
        /**
         * Makes the base cubes a layout is about to read on a few threads at once. Made one by one as
         * its pieces asked, the few hundred an ancient city or a big mineshaft reads held the cube that
         * started it for half a minute or more, and the server thread with it when that cube was loaded
         * at once. The cubes are the same either way. Past half of what the cache keeps, the layout
         * makes them as it reads them.
         */
        @Override public void prepare(it.unimi.dsi.fastutil.longs.LongCollection cubes) {
            if (detached || cubes.size() < 2 || cubes.size() > MemoryPressure.scaled(4096) / 2) return;
            if (preparing.addAndGet(cubes.size()) > MOST_PREPARED) { preparing.addAndGet(-cubes.size()); return; }
            List<java.util.concurrent.CompletableFuture<?>> making = new ArrayList<>();
            int queued = 0;
            try {
                for (var it = cubes.iterator(); it.hasNext(); ) {
                    long key = it.nextLong();
                    if (bases.containsKey(key)) continue;
                    int cx = SectionPos.x(key), cy = SectionPos.y(key), cz = SectionPos.z(key);
                    making.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                        try {
                            if (!detached) cube(cx, cy, cz);
                        } finally {
                            preparing.decrementAndGet();
                        }
                    }, STRUCTURE_TERRAIN));
                    queued++; // only once it is on the pool, so a refusal releases what it held
                }
            } finally {
                preparing.addAndGet(queued - cubes.size());
            }
            // Waits a tenth of a second at a time, so a world closing is not held up behind it.
            for (var cube : making) {
                while (!detached) {
                    try {
                        cube.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                        break;
                    } catch (java.util.concurrent.TimeoutException waiting) {
                        // again
                    } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException failed) {
                        break; // the layout makes it again as it reads it, and reports what fails
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (detached) return;
            }
        }

        @Nullable @Override public LevelChunkSection cube(int cx, int cy, int cz) {
            // The generator's own marks: those of this host are for what is laid out, and off in most worlds.
            long mark = SurfaceGenerator.this.lackMark();
            Column col = column(cx, cz);
            int y0 = cy << 4;
            if (y0 > Math.max(col.max + 16, col.maxWater) && !vegetation.hasTreesReaching(cx, cz, y0, col.max)) return null;
            long key = SectionPos.asLong(cx, cy, cz);
            LevelChunkSection cached = bases.get(key);
            if (cached != null) return cached;
            LevelChunkSection made = terrain(cx, cy, cz, new ArrayList<>(), new ArrayList<>());
            // One made while data was lacking is not kept: with the data there it is made again.
            if (SurfaceGenerator.this.lackedSince(mark) != null) return made;
            if (bases.size() > MemoryPressure.scaled(4096)) bases.clear();
            bases.putIfAbsent(key, made);
            return made;
        }
    }

    /** A cube as generated before vanilla structures: terrain, caves, ores, plants and this generator's own structures. */
    private LevelChunkSection terrain(int cx, int cy, int cz, List<CompoundTag> blockEntities, List<CompoundTag> entities) {
        Column col = column(cx, cz);
        Holder<Biome> fallback = col.surface[8 * 16 + 8].biome();
        int y0 = cy << 4, x0 = cx << 4, z0 = cz << 4;
        boolean underground = y0 + 15 < col.min - 6;
        Underground.Kind caves = underground ? below.kind(cx, cy, cz) : null;
        VanillaStructures structures = vanilla;
        if (caves != null && structures != null) {
            Holder<Biome> sole = structures.soleBiome(cx, cy, cz);
            for (Underground.Kind kind : Underground.Kind.values()) if (sole != null && sole.equals(below.biome(kind))) caves = kind;
        }
        Holder<Biome> caveBiome = caves == null ? null : below.biome(caves);
        LevelChunkSection section = new LevelChunkSection(
                new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                caveBiome != null ? new PalettedContainer<>(biomeIds, caveBiome, PalettedContainer.Strategy.SECTION_BIOMES) : biomes(col, fallback));
        // Empty sky cubes: nothing generated above ground, water and any trees reaching in from this or neighbouring chunks.
        if (y0 > Math.max(col.max + vegetation.tallest(cx, cz), col.maxWater)) {
            if (vegetation.hasOverhangingTrees(cx, cz, y0, col.max)) vegetation.placeTrees(section, x0, y0, z0, col.height, col.water);
            section.recalcBlockCounts();
            return section;
        }
        if (y0 <= col.max) {
            double[] caveField = below.caveField(x0, y0, z0);
            CaveInfo ci = caveInfo(col, x0, z0);
            int[] floor = ci.floor;
            int[] ceiling = ci.needsCliffCheck && y0 + 15 >= ci.minNear - 16 ? cliffCeiling(col, ci, x0, z0) : ci.baseCeiling;
            boolean checkLargeVein = below.mayHaveLargeVein(x0, y0, z0, ci.minFloor, ci.maxFloor);
            for (int ly = 0; ly < 16; ly++) {
                int y = y0 + ly;
                for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
                    int idx = lz * 16 + lx, gi = (lz + 1) * 18 + lx + 1, h = col.height[gi];
                    Surface surface = col.surface[idx];
                    BlockState state;
                    if (y > h) state = y <= col.water[gi] ? WATER : falls(col.water, gi, y) ? FALLING_WATER : AIR;
                    else {
                        int depth = h - y;
                        if (depth == 0) state = surface.top();
                        else if (depth < 4) state = surface.under();
                        else state = below.rock(x0 + lx, y, z0 + lz, floor[idx], checkLargeVein);
                        Strata.Layers rock = col.layers[idx];
                        if (rock != null && rock.shows(depth, col.height, gi)) state = rock.at(y);
                        else if (rock == null && depth >= 4 && Strata.Layers.face(depth, col.height, gi) && cliffRock(surface.under())) state = surface.under();
                        // Cave mouths open the top blocks only where nothing grows on them.
                        boolean open = y <= ceiling[idx] && (depth > 1 || surface.trees() == 0 && (Underground.rock(surface.top()) || surface.top() == GRAVEL));
                        if (open && state != Underground.BEDROCK && Underground.cave(caveField, lx, ly, lz)) state = Underground.cavity(y, floor[idx], seaLevel(), caveLavaDepth);
                    }
                    if (state != AIR) section.setBlockState(lx, ly, lz, state, false);
                }
            }
        } else if (y0 <= col.maxWater) {
            for (int ly = 0; ly < 16; ly++) {
                int y = y0 + ly;
                if (y > col.maxWater) break;
                for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
                    int gi = (lz + 1) * 18 + lx + 1;
                    BlockState state = y <= col.water[gi] ? WATER : falls(col.water, gi, y) ? FALLING_WATER : AIR;
                    if (state != AIR) section.setBlockState(lx, ly, lz, state, false);
                }
            }
        }
        if (!underground) vegetation.decorate(section, x0, y0, z0, col.height, col.water, col.surface);
        TerrainSlabs slabs = terrainSlabs;
        if (slabs != null && y0 <= col.max + 1 && y0 + 15 > col.min) {
            slabs.decorate(section, y0, col.height, col.water, col.surface);
        }
        if (y0 <= col.max) below.finish(section, cx, cy, cz, caves, blockEntities, entities);
        section.recalcBlockCounts();
        return section;
    }

    private CaveInfo caveInfo(Column col, int x0, int z0) {
        CaveInfo cached = col.caveInfo;
        if (cached != null) return cached;
        int[] floor = new int[256], roof = new int[256], baseCeiling = new int[256];
        int minFloor = Integer.MAX_VALUE, maxFloor = Integer.MIN_VALUE;
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            int ci = lz * 16 + lx, gi = (lz + 1) * 18 + lx + 1, h = col.height[gi];
            int f = below.floor(x0 + lx, z0 + lz, h);
            floor[ci] = f;
            if (f < minFloor) minFloor = f;
            if (f > maxFloor) maxFloor = f;
            int slope = Math.abs(col.height[gi + 1] - col.height[gi - 1]) + Math.abs(col.height[gi + 18] - col.height[gi - 18]);
            int r = below.caveRoof(x0 + lx, z0 + lz, h, col.water[gi], slope);
            roof[ci] = r;
            baseCeiling[ci] = h - r;
        }
        int shell = Underground.CLIFF_SHELL;
        int minNear = col.min, maxNear = col.max;
        for (int d = -shell; d <= 15 + shell; d += 5) {
            int p1 = surfaceY(x0 + d, z0 - shell), p2 = surfaceY(x0 + d, z0 + 15 + shell);
            int p3 = surfaceY(x0 - shell, z0 + d), p4 = surfaceY(x0 + 15 + shell, z0 + d);
            minNear = Math.min(minNear, Math.min(Math.min(p1, p2), Math.min(p3, p4)));
            maxNear = Math.max(maxNear, Math.max(Math.max(p1, p2), Math.max(p3, p4)));
        }
        CaveInfo made = new CaveInfo(floor, roof, baseCeiling, minFloor, maxFloor, minNear, maxNear, maxNear - minNear > 1);
        col.caveInfo = made;
        return made;
    }

    private int[] cliffCeiling(Column col, CaveInfo ci, int x0, int z0) {
        int[] cached = ci.cliffCeiling;
        if (cached != null) return cached;
        int shell = Underground.CLIFF_SHELL;
        int side = 16 + 2 * shell;
        int[] near = new int[side * side];
        for (int nz = 0; nz < side; nz++) for (int nx = 0; nx < side; nx++) {
            int lx = nx - shell, lz = nz - shell;
            near[nz * side + nx] = lx >= -1 && lx <= 16 && lz >= -1 && lz <= 16
                    ? col.height[(lz + 1) * 18 + lx + 1]
                    : surfaceY(x0 + lx, z0 + lz);
        }
        int[] ceiling = ci.baseCeiling.clone();
        int[] roof = ci.roof;
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            int idx = lz * 16 + lx, r = roof[idx];
            if (r <= 0) continue;
            int reach = Math.min(r - 1, shell);
            int ox = lx + shell, oz = lz + shell, cap = near[oz * side + ox];
            for (int dz = -reach; dz <= reach; dz++) {
                int span = reach - Math.abs(dz);
                int row = (oz + dz) * side + ox;
                for (int dx = -span; dx <= span; dx++) {
                    int dist = Math.abs(dx) + Math.abs(dz);
                    if (dist == 0) continue;
                    int c = near[row + dx] + dist;
                    if (c < cap) cap = c;
                }
            }
            ceiling[idx] = cap - r;
        }
        ci.cliffCeiling = ceiling;
        return ceiling;
    }

    private PalettedContainer<Holder<Biome>> biomes(Column col, Holder<Biome> fallback) {
        PalettedContainer<Holder<Biome>> container = new PalettedContainer<>(biomeIds, fallback, PalettedContainer.Strategy.SECTION_BIOMES);
        for (int qz = 0; qz < 4; qz++) for (int qx = 0; qx < 4; qx++) {
            Holder<Biome> b = col.surface[(qz * 4 + 1) * 16 + qx * 4 + 1].biome();
            for (int qy = 0; qy < 4; qy++) container.set(qx, qy, qz, b);
        }
        return container;
    }

    protected final long mix(long x, long y, long z) {
        long h = seed ^ x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L;
        h ^= h >>> 33; h *= 0xFF51AFD7ED558CCDL; h ^= h >>> 33; h *= 0xC4CEB9FE1A85EC53L; h ^= h >>> 33;
        return h;
    }
}

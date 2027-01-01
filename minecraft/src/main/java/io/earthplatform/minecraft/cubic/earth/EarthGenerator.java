package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.BridgeWater;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CanopySource;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.CopernicusFill;
import io.earthplatform.geography.globe.CopernicusSource;
import io.earthplatform.geography.globe.GaLidarElevation;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.HostBackoff;
import io.earthplatform.geography.globe.IslandsDemElevation;
import io.earthplatform.geography.globe.MapterhornElevation;
import io.earthplatform.geography.globe.Dgm5Elevation;
import io.earthplatform.geography.globe.SwissAlti3dElevation;
import io.earthplatform.geography.globe.EstonianRivers;
import io.earthplatform.geography.globe.GsiElevation;
import io.earthplatform.geography.globe.HrdemElevation;
import io.earthplatform.geography.globe.IgnElevation;
import io.earthplatform.geography.globe.RemaElevation;
import io.earthplatform.geography.globe.RoadMap;
import io.earthplatform.geography.globe.RoadlessGround;
import io.earthplatform.geography.globe.UsgsElevation;
import io.earthplatform.geography.globe.ImagerySource;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.HarborWalls;
import io.earthplatform.geography.globe.IcelandicRivers;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.SeaLife;
import io.earthplatform.minecraft.cubic.gen.Strata;
import io.earthplatform.minecraft.cubic.gen.Towers;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.Undergrowth;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * The real planet at true height: one block is one metre up, and one metre across at the world's
 * home latitude (the Web Mercator grid keeps shapes true everywhere, with sizes growing toward the
 * poles). Sea level is Y 63: the sea's top water block is Y 62, so ground at 0 m is level with
 * it. Elevation streams from AWS Terrain Tiles; small relief that the source is too coarse to hold
 * is added by noise, more on steep ground, none on beaches.
 *
 * <p>Worlds made with land cover read ESA WorldCover (10 m classes) for what covers the ground and
 * CHELSA (1 km climatologies) for the climate: its Köppen-Geiger zone, mean and warmest-season
 * temperatures carried to each column's own height, and rainfall, which pick each class's biome,
 * trees and plants, so a forest is rainforest, oak, pine or taiga where it is on Earth. Classes:
 * forests, shrubs, grass, bare rock and sand, snow and ice, wetlands and mangroves, and lakes and
 * rivers, whose water lies level at the surveyed surface with a bed that deepens away from the shore. The
 * world is wild land only: towns take the cover their climate gives and farm fields are grassland.
 * The 10 m pixel edges are broken up by a small warp so borders look natural. Worlds
 * made before land cover keep a temperature from latitude and height, broad noise for wetness and
 * no inland water.
 *
 * <p>Reading this file: it is long because every part shares the same caches and data sources, so it is kept
 * in one class and divided into sections, each marked by a {@code // Name ----} line:
 * <ul>
 *   <li><b>Height</b>: the ground height of a column, for cubes ({@link #ground}) and every far level
 *       ({@link #farGround}), with the coast's sea bed, lagoons and lowlands.</li>
 *   <li><b>Rivers</b>: narrow river channels carved from {@link RiverMap}.</li>
 *   <li><b>Land cover</b>: what WorldCover says covers a column, with stray water, ice, towns and the open sea's reach.</li>
 *   <li><b>Lakes and inland water levels</b>: level lakes and rivers from water cells and reaches, and drowned land.</li>
 *   <li><b>Climate, biomes and ground surface</b>: a column's climate, then its biome, top blocks and plants
 *       ({@link #surface}, {@link #farSurface}).</li>
 *   <li><b>Fetching data ahead of generation</b>: {@link #prepare} and {@link #prepareNear}.</li>
 * </ul>
 * Called from {@code CubicSettings}, which builds the generator for an Earth world, and from the cube and far
 * terrain workers through {@link SurfaceGenerator}.
 */
public class EarthGenerator extends SurfaceGenerator {
    public static final String ID = "earth-v1";
    /** Top water block of the sea. */
    public static final int SEA = 62;
    private static final BlockState COARSE_DIRT = Blocks.COARSE_DIRT.defaultBlockState(),
            SANDSTONE = Blocks.SANDSTONE.defaultBlockState(), PACKED_ICE = Blocks.PACKED_ICE.defaultBlockState(), BLUE_ICE = Blocks.BLUE_ICE.defaultBlockState(),
            CLAY = Blocks.CLAY.defaultBlockState(), MOSS = Blocks.MOSS_BLOCK.defaultBlockState(), PODZOL = Blocks.PODZOL.defaultBlockState(),
            ANDESITE = Blocks.ANDESITE.defaultBlockState(), RED_SAND = Blocks.RED_SAND.defaultBlockState(),
            TERRACOTTA = Blocks.TERRACOTTA.defaultBlockState(), RED_SANDSTONE = Blocks.RED_SANDSTONE.defaultBlockState(),
            CALCITE = Blocks.CALCITE.defaultBlockState(), POWDER_SNOW = Blocks.POWDER_SNOW.defaultBlockState(),
            ORANGE_TERRACOTTA = Blocks.ORANGE_TERRACOTTA.defaultBlockState(), DIORITE = Blocks.DIORITE.defaultBlockState(),
            POOL = Blocks.WATER.defaultBlockState(), BASALT = Blocks.SMOOTH_BASALT.defaultBlockState(), DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState(), BLACKSTONE = Blocks.BLACKSTONE.defaultBlockState(), TUFF = Blocks.TUFF.defaultBlockState(),
            RED_TERRACOTTA = Blocks.RED_TERRACOTTA.defaultBlockState(), LIGHT_GRAY_TERRACOTTA = Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState();
    /** Badlands rock colors, plain and orange the most common. */
    private static final BlockState[] BANDS = {TERRACOTTA, Blocks.ORANGE_TERRACOTTA.defaultBlockState(), Blocks.YELLOW_TERRACOTTA.defaultBlockState(),
            Blocks.BROWN_TERRACOTTA.defaultBlockState(), Blocks.RED_TERRACOTTA.defaultBlockState(), Blocks.WHITE_TERRACOTTA.defaultBlockState(),
            Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState()};

    private final EarthSettings settings;
    private final GlobeProjection grid;
    @Nullable private final MercatorGrid mercator;
    private final TerrariumTileSource tiles;
    /** The map of the roads taken out of the ground, or null in worlds that keep the ground they shaped, as those with cities do. */
    @Nullable private final RoadMap roads;
    /** Where water goes through under the map's bridges, or null as {@link #roads} is. */
    @Nullable private final BridgeWater bridges;
    /** Breakwaters and harbour walls, or null as {@link #bridges} is; read with shore v2 alone. */
    @Nullable private final HarborWalls walls;
    /** The tiles every height is read from: with {@link BareEarth}, the ground under towns in place of their roofs. */
    private final GlobalElevation.Tiles ground;
    private final int[] levelZoom = new int[Far.MAX_LEVEL + 1];
    private final GlobalElevation[] elevation = new GlobalElevation[TerrariumTileSource.MAX_ZOOM + 1];
    /**
     * The tiles as they are, but for roads taken out of them, for far voxels of {@value #PLAIN_VOXEL} blocks or more. A town's roofs
     * or a clearing's canopy step are a voxel or less there, and working out the ground under them
     * for every tile the far terrain reaches cost more than all the rest of its work.
     */
    private final GlobalElevation[] plain = new GlobalElevation[TerrariumTileSource.MAX_ZOOM + 1];
    private static final int PLAIN_VOXEL = 16;
    /**
     * The tiles as they are, roads and all: what the levels of rivers and lakes are measured on and towers are found on, at any
     * distance. A road hardly moves either, while the far terrain's water reaches over a thousand maps of roads.
     */
    private final GlobalElevation levels, towerGround;
    /** The ground under towns, roads and all, where cubes look at coarser tiles than they stand on. */
    private final GlobalElevation bank, strayGround;
    /**
     * The ground {@link #seaAround} looks for the sea on, roads and all: its rings reach 3 km past a column, and at any
     * distance one road more or less does not make a coast. Asked for without roads they made most of a far coast's tiles.
     * Null in a world that keeps its roads, which asks its own ground, cities and all.
     */
    @Nullable private final GlobalElevation coast;
    /** The tiles of the ground under towns, roads and all. */
    private final GlobalElevation.Tiles roaded;
    /** The coarse bathymetry the detail tiles' open sea is filled from. */
    private final GlobalElevation bathymetry;
    /** Rock layers of layered sedimentary country, such as the Grand Canyon's. */
    private final Strata strata;
    /** Relief v3's rock in layered country. */
    private final CanyonBeds canyonBeds;
    /** Tower karst and pillar forests, steeper than the elevation holds them. */
    private final Towers towers;
    @Nullable private final WorldCoverSource cover;
    @Nullable private final ClimateSource climate;
    @Nullable private final ImagerySource imagery;
    @Nullable private final ImageryGround imageryGround;
    /** Pin value for {@code earth.hydrology} enabling v2 cliff-shadow, reservoir isolation, shore and river-bank rules. */
    public static final String HYDROLOGY_V2 = "v2";
    /** New worlds keep a confirmed lake surface over small depressions in the survey. */
    public static final String HYDROLOGY_V3 = "v3";
    /** New worlds give each small and medium lake one level ({@link LakeLevels}), and its shore meets it. */
    public static final String HYDROLOGY_V4 = "v4";
    /** Narrow rivers the land cover misses, or null in worlds made before them. */
    @Nullable private final RiverMap rivers;
    private boolean surveyedRivers;
    private boolean hydrologyV2, levelLakeInteriors;
    /** Finds each lake's one level, or null in worlds made before it. */
    @Nullable private volatile LakeLevels lakeLevels;
    /** Finds the shadowed mountainsides among the land cover's water, or null in worlds before {@link #lakeLevels}. */
    @Nullable private volatile SlopeWater coverSlopes;
    /** Tells the river map's water that nothing speaks for among buildings, or null in worlds whose hydrology is older than v4. */
    @Nullable private FaintRivers faintRivers;
    /** Tells the streams drained from the elevation that sink into lava, or null likewise. */
    @Nullable private SunkStreams sunkStreams;
    /** Tells water that only one of the two maps has, on steep ground with no stream, or null likewise. */
    @Nullable private LoneWater loneWater;
    /** Finds what of the water of either map is the same shadow as those mountainsides, or null likewise. */
    @Nullable private volatile SlopeWater bothSlopes;
    /** The surface water record {@link #coverSlopes} and {@link #bothSlopes} go by. */
    @Nullable private SurfaceWaterSource waterRecord;
    public static final String ALPINE_FACES = "v1";
    private boolean alpineFaces;
    /** Opt-in world detail pins; absent pins preserve Build 98 behavior. */
    public static final String RELIEF_V1 = "v1";
    public static final String RELIEF_V2 = "v2";
    /** V2's rules and {@link MountainGround}: quiet glaciers, and no orange sheets of soil in summer-dry country. */
    public static final String RELIEF_V3 = "v3";
    public static final String SHORE_V1 = "v1";
    /** Experimental: v1's rules and {@link EarthShoreV2}. Never a default, and may change until its first public release. */
    public static final String SHORE_V2 = "v2";
    /** The floor of the sea and of wide lakes: one for every level and without the data's own edges ({@link SeaFloor}). */
    public static final String SEA_FLOOR_V1 = "v1";
    public static final String FOREST_V1 = "v1";
    /** Unreleased: v1's rules and {@link EarthForestV2}. Never a default, and may change until its first public release. */
    public static final String FOREST_V2 = "v2";
    boolean reliefV1, reliefV2, shoreV1, forestV1;
    /** Shore v2's coast, or null in every other world. */
    @Nullable private volatile EarthShoreV2 shoreV2;
    /** Shore v2 only: the way from the sea into a town's docks. */
    @Nullable private volatile EarthDocks docks;
    private boolean reliefV3, forestV2;
    /** The sea's floor in worlds pinned to it, or null in every other. */
    @Nullable private SeaFloor seaFloor;
    /** Where that sea's water is clear enough for reefs. */
    @Nullable private ReefWaters reefWaters;

    /** Keeps hydrology caches registered with {@link MemoryPressure} once all cache fields are initialized. */
    @SuppressWarnings("unused")
    private final MemoryPressure.Hook pressure;

    /** How often what is kept of the land cover was begun anew ({@link #forget}), twice over; odd while that is being done. */
    private static final class Age {
        volatile int now;
    }

    private final Age age = new Age();

    /** The {@link Age} what a thread begins to make now has. Who comes while all is begun anew waits, so nothing is made of old and new. */
    private int age() {
        int now = age.now;
        if ((now & 1) != 0) synchronized (age) { now = age.now; }
        return now;
    }

    /** The key a thing is made under by one thread for all who wait: not for those who came after it was begun anew. */
    private static long flight(long key, int made) { return key + made * 0x9E3779B97F4A7C15L; }

    /**
     * Bounded two-generation hydrology cache scaled by {@link MemoryPressure#scaled(int)} and trimmed
     * on memory pressure, using 16-stripe primitive {@code long}-keyed fastutil maps (zero {@link Long}
     * boxing, minimal lock contention). Small test capacities (&lt; 256) use a single stripe to preserve
     * exact single-bucket rotation semantics.
     */
    static final class HydroCache<V> {
        private static final int STRIPES = 16;

        private static final class Stripe<V> {
            Long2ObjectOpenHashMap<V> young = new Long2ObjectOpenHashMap<>(16);
            Long2ObjectOpenHashMap<V> old = new Long2ObjectOpenHashMap<>(8);
            volatile int youngCount;
            volatile int totalCount;
        }

        private final int baseSize;
        private final int stripeCount;
        private final int stripeMask;
        private final Stripe<V>[] stripes;
        private final Age age;

        HydroCache(int baseSize) { this(baseSize, new Age()); }

        /** @param age raised before each {@link #clear}: what was begun at another is not kept */
        @SuppressWarnings("unchecked")
        private HydroCache(int baseSize, Age age) {
            this.age = age;
            this.baseSize = baseSize;
            this.stripeCount = baseSize >= 256 ? STRIPES : 1;
            this.stripeMask = this.stripeCount - 1;
            this.stripes = new Stripe[this.stripeCount];
            for (int i = 0; i < this.stripeCount; i++) this.stripes[i] = new Stripe<>();
        }

        int capacity() { return MemoryPressure.scaled(baseSize); }

        private int stripeIndex(long key) {
            return stripeMask == 0 ? 0 : (int) (HashCommon.mix(key) & stripeMask);
        }

        private int stripeCapacity(int stripe) {
            int cap = capacity();
            if (stripeCount == 1) return cap;
            return Math.max(1, (cap >> 4) + (stripe < (cap & 15) ? 1 : 0));
        }

        int size() {
            int sum = 0;
            for (Stripe<V> s : stripes) sum += s.totalCount;
            return sum;
        }

        int youngSize() {
            int sum = 0;
            for (Stripe<V> s : stripes) sum += s.youngCount;
            return sum;
        }

        @Nullable V get(long key) {
            int idx = stripeIndex(key);
            Stripe<V> s = stripes[idx];
            synchronized (s) {
                V value = s.young.get(key);
                if (value != null) return value;
                value = s.old.get(key);
                if (value != null && s.young.size() < stripeCapacity(idx)) {
                    s.young.put(key, value);
                    s.old.remove(key);
                    s.youngCount = s.young.size();
                    s.totalCount = s.youngCount + s.old.size();
                }
                return value;
            }
        }

        void put(long key, V value) { put(key, value, age.now); }

        /** Keeps what was begun at an {@link Age}, unless the cache was cleared since. */
        void put(long key, V value, int made) {
            int idx = stripeIndex(key);
            Stripe<V> s = stripes[idx];
            synchronized (s) {
                if (age.now != made) return;
                if (s.young.containsKey(key) || s.old.containsKey(key)) return;
                insertLocked(s, idx, key, value);
            }
        }

        void putOrReplace(long key, V value) { putOrReplace(key, value, age.now); }

        /** As {@link #put(long, Object, int)}, in place of what is there. */
        void putOrReplace(long key, V value, int made) {
            int idx = stripeIndex(key);
            Stripe<V> s = stripes[idx];
            synchronized (s) {
                if (age.now != made) return;
                insertLocked(s, idx, key, value);
            }
        }

        private void insertLocked(Stripe<V> s, int idx, long key, V value) {
            if (s.young.containsKey(key)) {
                s.young.put(key, value);
                s.old.remove(key);
                s.youngCount = s.young.size();
                s.totalCount = s.youngCount + s.old.size();
                return;
            }
            int cap = stripeCapacity(idx);
            if (s.young.size() >= cap) {
                Long2ObjectOpenHashMap<V> nextYoung = new Long2ObjectOpenHashMap<>(Math.min(cap, 256));
                nextYoung.put(key, value);
                s.old = s.young;
                s.young = nextYoung;
            } else {
                s.young.put(key, value);
            }
            s.old.remove(key);
            s.youngCount = s.young.size();
            s.totalCount = s.youngCount + s.old.size();
        }

        void clear() {
            for (Stripe<V> s : stripes) synchronized (s) {
                s.young = new Long2ObjectOpenHashMap<>(16);
                s.old = new Long2ObjectOpenHashMap<>(8);
                s.youngCount = s.totalCount = 0;
            }
        }

        void shed() {
            for (int idx = 0; idx < stripeCount; idx++) {
                Stripe<V> s = stripes[idx];
                int limit = stripeCapacity(idx);
                synchronized (s) {
                    s.old = new Long2ObjectOpenHashMap<>(8);
                    if (s.young.size() > limit) {
                        Long2ObjectOpenHashMap<V> nextYoung = new Long2ObjectOpenHashMap<>(Math.min(limit, 256));
                        var it = s.young.long2ObjectEntrySet().fastIterator();
                        int kept = 0;
                        while (it.hasNext() && kept++ < limit) {
                            var entry = it.next();
                            nextYoung.put(entry.getLongKey(), entry.getValue());
                        }
                        s.young = nextYoung;
                    }
                    s.youngCount = s.young.size();
                    s.totalCount = s.youngCount;
                }
            }
        }
    }

    /** 16-stripe primitive {@code long -> int} two-generation cache (zero {@link Long} or {@link Integer} boxing). */
    private static final class LongIntHydroCache {
        private static final int STRIPES = 16, MASK = STRIPES - 1;
        static final int ABSENT = Integer.MIN_VALUE;

        private static final class Stripe {
            Long2IntOpenHashMap young = map(64), old = map(16);
            private static Long2IntOpenHashMap map(int cap) {
                Long2IntOpenHashMap m = new Long2IntOpenHashMap(cap);
                m.defaultReturnValue(ABSENT);
                return m;
            }
        }

        private final int baseSize;
        private final Stripe[] stripes = new Stripe[STRIPES];
        private final Age age;

        LongIntHydroCache(int baseSize, Age age) {
            this.age = age;
            this.baseSize = baseSize;
            for (int i = 0; i < STRIPES; i++) stripes[i] = new Stripe();
        }

        private int stripeCap() { return Math.max(16, MemoryPressure.scaled(baseSize) / STRIPES); }

        int get(long key) {
            Stripe s = stripes[(int) (HashCommon.mix(key) & MASK)];
            synchronized (s) {
                int v = s.young.get(key);
                if (v != ABSENT) return v;
                v = s.old.get(key);
                if (v != ABSENT && s.young.size() < stripeCap()) {
                    s.young.put(key, v);
                    s.old.remove(key);
                }
                return v;
            }
        }

        void put(long key, int value, int made) {
            Stripe s = stripes[(int) (HashCommon.mix(key) & MASK)];
            int cap = stripeCap();
            synchronized (s) {
                if (age.now != made) return;
                if (s.young.containsKey(key) || s.old.containsKey(key)) return;
                if (s.young.size() >= cap) {
                    s.old = s.young;
                    s.young = Stripe.map(Math.min(cap, 256));
                }
                s.young.put(key, value);
            }
        }

        void clear() {
            for (Stripe s : stripes) synchronized (s) {
                s.young = Stripe.map(16);
                s.old = Stripe.map(16);
            }
        }

        void shed() {
            int cap = stripeCap();
            for (Stripe s : stripes) {
                synchronized (s) {
                    s.old = Stripe.map(16);
                    if (s.young.size() > cap) {
                        Long2IntOpenHashMap next = Stripe.map(Math.min(cap, 256));
                        var it = s.young.long2IntEntrySet().fastIterator();
                        int kept = 0;
                        while (it.hasNext() && kept++ < cap) {
                            var e = it.next();
                            next.put(e.getLongKey(), e.getIntValue());
                        }
                        s.young = next;
                    }
                }
            }
        }
    }

    /** Per-thread column memo reusing Strata.Layers across surveyed/columnSurface/layers and deduplicating frayed/ecoregion. */
    private static final Object NO_STRATA = new Object();
    private static final int STRATA_MEMO_SIZE = 64, STRATA_MEMO_MASK = STRATA_MEMO_SIZE - 1;

    private static final class ColumnMemo {
        /** Whether the column being dressed is filled in where a town stood. */
        boolean townFill;
        /** The column whose surface is being made, and whether it was found to be rainforest. */
        int atX = Integer.MIN_VALUE, atZ = Integer.MIN_VALUE;
        boolean rainforest;
        /** Whether only the biome is wanted of the surfaces this thread makes. */
        boolean biomeOnly;
        /** The column last asked whose plants it has, and the answer: several rules ask of each column. */
        int islandX, islandZ;
        @Nullable EarthIslands.Flora island;
        /** The last square of the ecoregion map that was empty, and the ecoregion nearest to it. */
        long nearSquare = Long.MIN_VALUE;
        int nearEcoregion;
        final long[] strataKeys = new long[STRATA_MEMO_SIZE];
        final Object[] strataVals = new Object[STRATA_MEMO_SIZE];
        int frayX = Integer.MIN_VALUE, frayZ = Integer.MIN_VALUE;
        boolean frayValid;
        double frayLat, frayLon;
        int ecoX = Integer.MIN_VALUE, ecoZ = Integer.MIN_VALUE, ecoVal;
        /** Whether each square of 64 blocks a far voxel asked about is rainforest, and the same as stand-ins read it. */
        final Long2BooleanOpenHashMap rainforestSquares = new Long2BooleanOpenHashMap(), previewSquares = new Long2BooleanOpenHashMap();
        int shadeX = Integer.MIN_VALUE, shadeZ = Integer.MIN_VALUE, shadeZoom;
        boolean shaded;
        /** Whether forest v2 took the trees off the surface made last, and the near column last asked, with its own answer. */
        boolean cleared, nearCleared;
        /** The same for whether the surface is the dwarf pine belt. */
        boolean dwarfPines, nearDwarfPines;
        /** How thick the pines stand in the belt, for its mats afar. */
        double dwarfThick;
        /** Whether relief v3 lays a floe on the surface made last. */
        boolean floe;
        /** Whether the rock {@link #beds} found last stands by itself on a sand plain. */
        boolean lone;
        int nearX = Integer.MIN_VALUE, nearZ = Integer.MIN_VALUE, nearY, nearWater, nearSlope;
        /** What footpaths are laid in, by cell of {@link #LEDGE_CELL} blocks: a rock, or NO_LEDGE for their own surface. */
        final long[] ledgeKeys = new long[LEDGE_MEMO];
        final Object[] ledges = new Object[LEDGE_MEMO];
        /** Null, or the tests of what {@link #near} found lacking. */
        @Nullable List<java.util.function.BooleanSupplier> nearLacked;

        ColumnMemo() {
            Arrays.fill(strataKeys, Long.MIN_VALUE);
            Arrays.fill(ledgeKeys, Long.MIN_VALUE);
        }
    }

    private final ThreadLocal<ColumnMemo> columnMemo = ThreadLocal.withInitial(ColumnMemo::new);

    @Nullable private Strata.Layers cachedStrata(int x, int z) {
        ColumnMemo memo = columnMemo.get();
        long key = ((long) x << 32) | (z & 0xFFFFFFFFL);
        int slot = (int) (HashCommon.mix(key) & STRATA_MEMO_MASK);
        if (memo.strataKeys[slot] == key) {
            Object v = memo.strataVals[slot];
            return v == NO_STRATA ? null : (Strata.Layers) v;
        }
        Strata.Layers layers = strata.layers(x, z, SEA + 0.5);
        memo.strataKeys[slot] = key;
        memo.strataVals[slot] = layers == null ? NO_STRATA : layers;
        return layers;
    }

    /**
     * The rock layers a column shows, or null where it shows none. Layered country is found by its climate and its shape, and dry
     * islands of basalt cut deep by their valleys, as Tenerife and Gran Canaria, pass for it: relief v3 leaves lava its own rock.
     * Only what the ground is made of: its shape keeps {@link #cachedStrata}'s ledges, so no step runs along the edge of the lava.
     */
    @Nullable private Strata.Layers beds(int x, int z) {
        Strata.Layers layers = cachedStrata(x, z);
        if (layers == null || !reliefV3) return layers;
        if (onLava(x, z)) return null;
        boolean sand = sandPlain(x, z);
        if (sand && hardlyRains(x, z)) return null;
        boolean lone = sand && redCountry(x, z);
        columnMemo.get().lone = lone;
        return layers.with(lone ? canyonBeds.ribbed(x, z) : canyonBeds.at(layers.sequenceName(), x, z));
    }

    /**
     * Yearly rain in mm under which high ground on a {@link #sandPlain} is dunes, which wander where next to nothing grows: the Namib's
     * round Sossusvlei, up to 300 m high, have 35 to 55, Uluru and Kata Tjuta 300.
     */
    private static final double DUNES = 150;

    /** How red a {@link #sandPlain} is at least, see there. */
    private static final double RED_SAND_PLAIN = 0.45;

    /** Whether a column's high ground is dunes. No quick stand-in asks, which has no such climate row. */
    private boolean dunes(int x, int z) { return reliefV3 && !quick() && sandPlain(x, z) && hardlyRains(x, z); }

    /** Whether a column has less rain than {@link #DUNES}, by a line frayed as {@link #redCountry}'s is, up to 14 mm either way. False where the climate has no rain. */
    private boolean hardlyRains(int x, int z) { return frayed(rain(x, z) / DUNES, x, z, 0.5) < 1; }

    /** Yearly rain at a column in mm, or NaN where the climate has none. */
    private double rain(int x, int z) {
        GeoPoint p = climate == null ? null : grid.tryGeographic(x + 0.5, z + 0.5);
        return p == null || !(Math.abs(p.latitude()) <= 90) ? Double.NaN : climate.precipitation(p.latitude(), p.longitude());
    }

    /**
     * Whether a column lies on a sand plain that is red from orbit, with nothing but loose sand on the rock map for a cell round. What
     * stands high there is a dune, or, in {@link #redCountry}, by itself the hard stump of steeply tilted beds, as Uluru and Kata Tjuta
     * are, and has no level layers either way; country cut into layers is mapped as the rock it is, as Monument Valley and Australia's
     * Kings Canyon are. Paler sand is left out, for the rock map calls sandstone loose sand too in Wadi Rum, up to 0.27 red, and the Hisma
     * south of it, up to 0.37. The dunes round Sossusvlei have 0.53 to 0.63; the Namib's paler ones, 0.27 to 0.4, are left out with the sandstone.
     */
    private boolean sandPlain(int x, int z) {
        if (maps == null || rock(x, z) != EarthMaps.SEDIMENT || !(frayed(redness(x, z), x, z, 0.3) > RED_SAND_PLAIN)) return false;
        int cell = Mth.floor(ROCK_CELL / grid.groundMetresPerBlock(x, z));
        return rock(x + cell, z) == EarthMaps.SEDIMENT && rock(x - cell, z) == EarthMaps.SEDIMENT && rock(x, z + cell) == EarthMaps.SEDIMENT && rock(x, z - cell) == EarthMaps.SEDIMENT;
    }

    /** How far, in metres, a column without a rock class looks for one: a little over a cell of the rock map, and half that, so that no strip a cell wide is passed over. */
    private static final double ROCK_CELL = 5500;

    /**
     * {@link #lavaCountry}, and along a coast, where the rock map calls a cell sea and not rock, what the land beside it is. Where it has
     * no rock even there the land is an island it leaves out altogether, as Santo Antão, São Nicolau and Saint Helena: those stand
     * alone in the ocean and are volcanoes, if they rise high enough to be cut into layered country, and not a reef. A quick stand-in,
     * which must not look for that country in finer tiles and climate than it has, takes a dry island's high ground for it.
     */
    private boolean onLava(int x, int z) {
        if (maps == null) return lavaCountry(x, z);
        int kind = rock(x, z);
        if (kind != EarthMaps.NO_ROCK) return EarthMaps.volcanic(kind);
        int cell = Mth.floor(ROCK_CELL / grid.groundMetresPerBlock(x, z));
        boolean mapped = false;
        for (int k = 0; k < 8; k++) {
            int out = k < 4 ? cell / 2 : cell;
            kind = rock(x + (k % 4 == 0 ? out : k % 4 == 1 ? -out : 0), z + (k % 4 == 2 ? out : k % 4 == 3 ? -out : 0));
            if (EarthMaps.volcanic(kind)) return true;
            mapped |= kind != EarthMaps.NO_ROCK;
        }
        return !mapped && (quick() ? dryHeight(x, z) : cachedStrata(x, z) != null);
    }

    /** Metres above the sea over which dry land on an island counts as layered country in a quick stand-in. */
    private static final double DRY_HEIGHT = 100;

    /** Whether a quick stand-in's column is high ground in a dry climate, from the tile and the climate row it has read already. */
    private boolean dryHeight(int x, int z) {
        double metres = plain[zoom(previewing.get()[0])].metres(x + 0.5, z + 0.5);
        if (!(metres > DRY_HEIGHT)) return false;
        ClimateZone zone = local(x, z, SEA + Mth.floor(metres)).zone();
        return zone == ClimateZone.HOT_DESERT || zone == ClimateZone.COLD_DESERT || zone == ClimateZone.HOT_STEPPE || zone == ClimateZone.COLD_STEPPE;
    }

    /**
     * Whether a column's bare rock is lava. Relief v3 asks {@link #onLava}, or a coast's bare slopes, whose layers it leaves out, would
     * be banded as dry cliffs are.
     */
    private boolean bareLava(int x, int z) { return reliefV3 ? onLava(x, z) || cone(x, z) : volcanic(x, z); }

    /** Deduplicates concurrent computations for the same key and unwraps {@link MissingTerrainException} cleanly. */
    static <K, V> V singleFlight(ConcurrentHashMap<K, CompletableFuture<V>> flights, K key, Supplier<V> compute) {
        CompletableFuture<V> mine = new CompletableFuture<>(), shared = flights.putIfAbsent(key, mine);
        if (shared == null) {
            try {
                V value = compute.get();
                mine.complete(value);
                return value;
            } catch (Throwable failure) {
                mine.completeExceptionally(failure);
                throw failure;
            } finally {
                flights.remove(key, mine);
            }
        }
        try {
            return shared.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted while waiting for Earth data");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failed.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(failed.getCause());
        }
    }

    /** Trims all bounded hydrology caches down to their current {@link MemoryPressure} budget. */
    void shedCaches() {
        reaches.shed();
        waterCells.shed();
        strayCells.shed();
        coverWater.shed();
        riverNodes.shed();
        groundNodes.shed();
        townClimbs.shed();
        dryCells.shed();
        crests.shed();
        mayDrown.shed();
        openSea.shed();
        seaFinder.sea.shed();
        cliffTiles.shed();
        seaAround.shed();
        horizonSeaAround.shed();
        slopeTiles.shed();
        slopes.shed();
        icyCells.shed();
        townShares.shed();
        glacierFed.shed();
        levelCells.shed();
        saltPans.shed();
        wildCells.shed();
        marshCells.shed();
        surveys.shed();
        if (seaFloor != null) {
            seaFloor.shed();
            reefWaters.shed();
        }
        wideCaps.shed();
        cones.shed();
        lavaFlows.shed();
        highCells.shed();
        canopyColumns.shed();
        giantCells.shed();
        groveColumns.shed();
        standColumns.shed();
        bridgeCells.shed();
        wallCells.shed();
        if (shoreV2 != null) shoreV2.shed();
        if (docks != null) docks.shed();
        FaintRivers faint = faintRivers;
        if (faint != null) faint.shed();
        SunkStreams sunken = sunkStreams;
        if (sunken != null) sunken.shed();
        LoneWater lone = loneWater;
        if (lone != null) lone.shed();
        LakeLevels lakes = lakeLevels;
        if (lakes != null) lakes.shed();
        SlopeWater slopes = coverSlopes;
        if (slopes != null) slopes.shed();
        SlopeWater both = bothSlopes;
        if (both != null) both.shed();
    }
    /** How tall the trees stand, or null in worlds made before trees followed the canopy height map. */
    @Nullable private CanopySource canopy;
    /** Rock, red ground and soil maps, or null in worlds made before the ground followed them. */
    @Nullable private EarthMaps maps;
    /** Whether cacti, bamboo and cherries grow by ecoregion realm and climate; worlds made before keep {@link OldRegions}. */
    private boolean realms;
    /** The forest type map, for worlds pinned to it; null keeps forests to climate alone. */
    @Nullable private ForestTypes forestTypes;
    /** Explicit override for custom regional trees (mainly for tests); null reads {@link EarthConfig#customTrees()}. */
    @Nullable private Boolean customTreesOverride;
    /** Explicit override for stand canopy height in metres (mainly for tests); null reads {@link #canopy}. */
    @Nullable private volatile Double standOverride;
    @Nullable private volatile java.util.function.IntBinaryOperator canopyReadings;
    @Nullable private volatile java.util.function.IntSupplier arrivalsForTests;
    private final SimplexNoise relief, crags, wetBroad, wetLocal, warmth, warpX, warpZ, patches;
    final Registry<Biome> biomeRegistry;
    private volatile ModdedBiomes modded;
    private final Holder<Biome> ocean, deepOcean, coldOcean, deepColdOcean, frozenOcean, lukewarmOcean, deepLukewarmOcean, warmOcean,
            beach, snowyBeach, stonyShore, snowySlopes, frozenPeaks, stonyPeaks, meadow, taiga, oldTaiga, forest,
            plains, jungle, desert, savanna, river, frozenRiver, swamp, mangroveSwamp, snowyPlains, birchForest,
            badlands, sparseJungle, windsweptSavanna, snowyTaiga, grove, darkForest, flowerForest, cherryGrove, bambooJungle, sunflowerPlains, windsweptHills, glacialLake;

    private record Noises(RandomSource random, SimplexNoise[] noise) {
        static Noises of(long seed) {
            RandomSource random = new LegacyRandomSource(seed ^ 0x45415254485631L);
            SimplexNoise[] noise = new SimplexNoise[5];
            for (int i = 0; i < noise.length; i++) noise[i] = new SimplexNoise(random);
            return new Noises(random, noise);
        }
    }

    /**
     * @param cover   land cover, or null for a world made before land cover, which keeps noise for wetness
     * @param climate real climate, used with land cover; without it the climate comes from latitude and height
     * @param imagery satellite imagery, used with land cover to match bare ground and plant cover to the place, or null
     */
    public EarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                          @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, null);
    }

    /** @param rivers narrow rivers, used with land cover to carve the channels it misses, or null for a world made before them */
    public EarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                          @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery, @Nullable RiverMap rivers) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, rivers, null);
    }

    /**
     * @param bareEarth the tiles with towns' ground brought down to the land under their roofs, read from the same
     *                  tiles and land cover, or null to read the tiles as they are
     */
    public EarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                          @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery, @Nullable RiverMap rivers,
                          @Nullable BareEarth bareEarth) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth, (RoadMap) null);
    }

    /** @param roads where the roads run that are taken out of the ground, or null to leave the ground they shaped */
    public EarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                          @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery, @Nullable RiverMap rivers,
                          @Nullable BareEarth bareEarth, @Nullable RoadMap roads) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth, roads, Noises.of(seed));
    }

    private EarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                           @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery,
                           @Nullable RiverMap rivers, @Nullable BareEarth bareEarth, @Nullable RoadMap roads, Noises noises) {
        super(seed, biomes, noises.random);
        this.settings = settings;
        this.grid = GlobeProjection.of(settings.projection(), settings.metresPerBlock());
        this.mercator = grid instanceof MercatorGrid m ? m : null;
        for (int l = 0; l < levelZoom.length; l++) {
            double z = Math.log(grid.worldWidthBlocks() / (256.0 * (1 << l))) / Math.log(2);
            levelZoom[l] = Math.clamp(Math.round(z), COARSEST_ZOOM, TerrariumTileSource.MAX_ZOOM);
        }
        this.tiles = tiles;
        GlobalElevation.Tiles bare = bareEarth != null && cover != null ? bareEarth : tiles::tile, asIs = tiles::tile;
        this.roads = cover == null ? null : roads;
        this.cover = cover;
        if (this.roads == null) {
            this.ground = bare;
            bridges = null;
            walls = null;
        } else {
            this.ground = new RoadlessGround(bare, roads, cover, this::lacksCover);
            asIs = bare == bareEarth ? ((RoadlessGround) ground).of(asIs) : ground;
            bridges = new BridgeWater(cover, roads, tiles::tile, this::lacksCover);
            walls = new HarborWalls(cover, bridges, tiles::tile, new HarborWalls.World() {
                @Override public boolean sea(double latitude, double longitude) { return seaLevelAt(latitude, longitude); }
                @Override public int arrivals() { return cover.arrivalCounter().getAsInt(); }
                @Override public void lacks(int asOf) { lacksCover(asOf); }
                @Override public long lackMark() { return EarthGenerator.this.lackMark(); }
                @Override @Nullable public java.util.function.BooleanSupplier lackedSince(long mark) { return EarthGenerator.this.lackedSince(mark); }
                @Override public int age() { return EarthGenerator.this.age(); }
            });
        }
        this.climate = climate;
        this.imagery = cover == null ? null : imagery;
        this.imageryGround = this.imagery == null ? null : new ImageryGround(this.imagery, grid, seed);
        this.rivers = cover == null ? null : rivers;
        // Drawn from their own random, after the shared one, so caves stay as they were.
        RandomSource own = new LegacyRandomSource(seed ^ 0x434F564552L);
        warpX = new SimplexNoise(own); warpZ = new SimplexNoise(own); patches = new SimplexNoise(own);
        for (int zoom = COARSEST_ZOOM; zoom <= TerrariumTileSource.MAX_ZOOM; zoom++) {
            elevation[zoom] = new GlobalElevation(grid, ground, zoom);
            plain[zoom] = bare == bareEarth ? new GlobalElevation(grid, asIs, zoom) : elevation[zoom];
        }
        roaded = bare;
        broad = GlobalElevation.certain(grid, new Composite(), FAR_ZOOM);
        levels = this.roads == null ? plain[WATER_ZOOM] : new GlobalElevation(grid, tiles::tile, WATER_ZOOM);
        towerGround = this.roads == null ? plain[TOWER_ZOOM] : new GlobalElevation(grid, tiles::tile, TOWER_ZOOM);
        bank = this.roads == null ? elevation[WATER_ZOOM] : new GlobalElevation(grid, bare, WATER_ZOOM);
        strayGround = this.roads == null ? elevation[TOWER_ZOOM] : new GlobalElevation(grid, bare, TOWER_ZOOM);
        coast = this.roads == null ? null : new GlobalElevation(grid, bare, zoom(1));
        bathymetry = new GlobalElevation(grid, ground, GlobalElevation.BATHYMETRY_ZOOM);
        SimplexNoise[] n = noises.noise;
        relief = n[0]; crags = n[1]; wetBroad = n[2]; wetLocal = n[3]; warmth = n[4];
        ocean = holder(biomes, Biomes.OCEAN); deepOcean = holder(biomes, Biomes.DEEP_OCEAN); coldOcean = holder(biomes, Biomes.COLD_OCEAN);
        deepColdOcean = holder(biomes, Biomes.DEEP_COLD_OCEAN); frozenOcean = holder(biomes, Biomes.FROZEN_OCEAN);
        lukewarmOcean = holder(biomes, Biomes.LUKEWARM_OCEAN); deepLukewarmOcean = holder(biomes, Biomes.DEEP_LUKEWARM_OCEAN);
        warmOcean = holder(biomes, Biomes.WARM_OCEAN);
        beach = holder(biomes, Biomes.BEACH); snowyBeach = holder(biomes, Biomes.SNOWY_BEACH); stonyShore = holder(biomes, Biomes.STONY_SHORE);
        snowySlopes = holder(biomes, Biomes.SNOWY_SLOPES); frozenPeaks = holder(biomes, Biomes.FROZEN_PEAKS); stonyPeaks = holder(biomes, Biomes.STONY_PEAKS);
        meadow = holder(biomes, Biomes.MEADOW); taiga = holder(biomes, Biomes.TAIGA); oldTaiga = holder(biomes, Biomes.OLD_GROWTH_SPRUCE_TAIGA);
        forest = holder(biomes, Biomes.FOREST); plains = holder(biomes, Biomes.PLAINS); jungle = holder(biomes, Biomes.JUNGLE);
        desert = holder(biomes, Biomes.DESERT); savanna = holder(biomes, Biomes.SAVANNA);
        river = holder(biomes, Biomes.RIVER); frozenRiver = holder(biomes, Biomes.FROZEN_RIVER); swamp = holder(biomes, Biomes.SWAMP);
        mangroveSwamp = holder(biomes, Biomes.MANGROVE_SWAMP); snowyPlains = holder(biomes, Biomes.SNOWY_PLAINS);
        birchForest = holder(biomes, Biomes.BIRCH_FOREST); badlands = holder(biomes, Biomes.BADLANDS);
        sparseJungle = holder(biomes, Biomes.SPARSE_JUNGLE); windsweptSavanna = holder(biomes, Biomes.WINDSWEPT_SAVANNA);
        snowyTaiga = holder(biomes, Biomes.SNOWY_TAIGA); grove = holder(biomes, Biomes.GROVE); windsweptHills = holder(biomes, Biomes.WINDSWEPT_HILLS);
        darkForest = holder(biomes, Biomes.DARK_FOREST); flowerForest = holder(biomes, Biomes.FLOWER_FOREST);
        cherryGrove = holder(biomes, Biomes.CHERRY_GROVE); bambooJungle = holder(biomes, Biomes.BAMBOO_JUNGLE);
        sunflowerPlains = holder(biomes, Biomes.SUNFLOWER_PLAINS);
        glacialLake = holder(biomes, ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")));
        this.biomeRegistry = biomes;
        this.modded = ModdedBiomes.resolve(biomes, EarthConfig.moddedBiomes());
        if (this.modded.active())
            EarthPlatformMod.LOGGER.info("Earth biomes: using {} modded biome slots and {} modded block slots",
                    this.modded.biomeMatches(), this.modded.blockMatches());
        // Rock layers and towers are found on the tiles as they are: both look over hundreds of metres to kilometres
        // at every far level, where working out the ground under towns would cost more than the rest of the far
        // terrain, and both judge rises of tens of metres or more, which a town's roofs don't make.
        strata = new Strata(seed, new Strata.Globe() {
            @Override public double metres(double x, double z) { return plain[FAR_ZOOM].metres(x, z); }
            @Override public double metresPerBlock(double z) { return grid.groundMetresPerBlock(0, z); }
            @Override public double metresPerBlock(double x, double z) { return grid.groundMetresPerBlock(x, z); }
            @Override public boolean arid(double x, double z) {
                if (climate == null) return false;
                double lat, lon;
                if (mercator != null) {
                    lat = mercator.latitude(z);
                    if (Double.isNaN(lat) || !(Math.abs(lat) <= 90)) return false;
                    lon = mercator.longitude(x);
                } else {
                    GeoPoint p = grid.tryGeographic(x, z);
                    if (p == null || !(Math.abs(p.latitude()) <= 90)) return false;
                    lat = p.latitude();
                    lon = p.longitude();
                }
                double h = metres(x, z);
                ClimateSource.Climate c = climate.at(lat, lon, Double.isFinite(h) ? Math.max(0, h) : 0);
                if (c == null) return false;
                ClimateZone zone = ClimateZone.of(c.koppen(), c.meanTemperature(), c.warmestQuarter());
                return zone == ClimateZone.HOT_DESERT || zone == ClimateZone.COLD_DESERT || zone == ClimateZone.HOT_STEPPE || zone == ClimateZone.COLD_STEPPE;
            }
        }, badlands);
        canyonBeds = new CanyonBeds(new SimplexNoise(new LegacyRandomSource(seed ^ 0x43414E594F4EL))::getValue);
        lavaFlows = new LavaFlows(seed, new LavaFlows.Keep() {
            @Override public <V> V get(RotatingCache<Long, Shared<V>> kept, ConcurrentHashMap<Long, CompletableFuture<Shared<V>>> inFlight, long key, Supplier<V> make) {
                return shared(kept, inFlight, key, make).value;
            }
        });
        towers = new Towers(seed, new Towers.Globe() {
            @Override public double metres(double x, double z) { return towerGround.metres(x, z); }
            @Override public double metresPerBlock(double z) { return grid.groundMetresPerBlock(0, z); }
            @Override public double metresPerBlock(double x, double z) { return grid.groundMetresPerBlock(x, z); }
            @Override public boolean built(double x, double z) { return builtUp(x, z); }
        });
        // Register memory pressure hook last so every HydroCache field is guaranteed initialized before shedCaches() can run.
        this.pressure = MemoryPressure.keep(this::shedCaches);
    }

    /**
     * In relief v3 granite, limestone and basalt walls and the pale and grey ice of glacier fronts, calcite and diorite, are one rock from
     * top to foot. Older worlds have diorite and basalt under some tops too, and keep the stone below them.
     */
    @Override protected boolean cliffRock(BlockState under) { return reliefV3 && (under == DIORITE || under == BASALT || under == CALCITE || under == DEEPSLATE || under == ANDESITE) || super.cliffRock(under); }
    @Override protected Strata.Layers layers(int x, int z) { return beds(x, z); }

    @Override public String id() { return ID; }
    @Override public int seaLevel() { return SEA; }
    @Override protected int shoreLevel() { return SEA; }
    @Override protected boolean emeralds(int maxGround) { return maxGround > SEA + 1800; }
    @Override public boolean barren(int x, int z, int y) { return (cover == null ? temperature(x, z, y) : local(x, z, y).temperature()) < -3; }
    public EarthSettings settings() { return settings; }
    protected boolean cities() { return false; }
    /** Whether mapped plots pave a town and lay out its gardens, so that built-up land is plain ground here. */
    protected boolean plainTowns() { return false; }
    /** Whether a place is in dry country, for {@link #plainTowns}. */
    protected boolean dryTown(int x, int z) { return false; }
    /** Yearly rain in mm under which a town is in dry country, in streets-v4. */
    static final int DRY_RAIN = 350;
    public GlobeProjection grid() { return grid; }

    /**
     * Real-world climate at a block position if its CHELSA rows are already in memory, or null
     * without touching disk or network. Safe for server-tick weather queries.
     */
    @Nullable
    public ClimateSource.Climate climateIfLoaded(double x, double y, double z) {
        if (climate == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return null;
        GeoPoint point = grid.tryGeographic(x, z);
        if (point == null || Math.abs(point.latitude()) > 90) return null;
        return climate.ifLoaded(point.latitude(), point.longitude(), Math.max(0.0, y - SEA));
    }

    /** Use regional river surveys in worlds pinned to them. */
    public void enableSurveyedRivers() { surveyedRivers = rivers != null; }

    /** Enable v2 hydrology rules (cliff-shadow filter, reservoir isolation, shore floor, surveyed river bank) in pinned worlds. */
    public void enableHydrologyV2() { hydrologyV2 = true; }

    public void enableHydrologyV3() {
        enableHydrologyV2();
        levelLakeInteriors = true;
    }

    /** Give each lake one level, over v3's rules. A world without land cover knows no lakes and stays as in v3. */
    public void enableHydrologyV4() { enableHydrologyV4(rivers == null ? null : rivers.source()); }

    /**
     * As above.
     *
     * @param record how often each place was seen under water, to tell shadows from lakes by, or null to go without. It should ask
     *               again for files the server refused, unlike the one the rivers are traced from: a river has nothing that makes
     *               the ground beside it anew, so one that was refused stays away for the session
     */
    public void enableHydrologyV4(@Nullable SurfaceWaterSource record) {
        enableHydrologyV3();
        if (cover == null) return;
        waterRecord = record;
        if (rivers != null && record != null) {
            RiverPixels pixels = new RiverPixels();
            faintRivers = new FaintRivers(pixels);
            sunkStreams = new SunkStreams(pixels);
            loneWater = new LoneWater(pixels);
        }
        findLakes();
        coverArrivals = cover.arrivalCounter();
        java.util.function.IntSupplier land = cover.arrivalCounter(), seen = record == null ? () -> 0 : record.arrivalCounter(),
                traced = rivers == null ? () -> 0 : rivers.source().arrivalCounter();
        mapArrivals = () -> land.getAsInt() + seen.getAsInt() + traced.getAsInt();
    }

    /** The finders of lakes and of mountainsides, with nothing found yet. The lakes' last: the others wait for it ({@link #foundLake}). */
    private void findLakes() {
        CoverSlopes site = new CoverSlopes();
        SlopeWater land = new SlopeWater(site);
        coverSlopes = land;
        bothSlopes = new SlopeWater(new LeftWater(site, land), land);
        lakeLevels = new LakeLevels(new LakeWater(), (x, z) -> levels.metres(x + 0.5, z + 0.5));
    }

    /** Whether lakes have one level each. */
    public boolean levelLakes() { return lakeLevels != null; }
    /** Whether roads and bridges are taken out of the ground and the water. */
    public boolean roadless() { return roads != null; }

    public boolean levelLakeInteriors() { return levelLakeInteriors; }

    /** Whether v2 terrain-affecting hydrology rules are enabled for this world. */
    public boolean hydrologyV2() { return hydrologyV2; }

    public void enableAlpineFaces() { alpineFaces = true; }
    public boolean alpineFaces() { return alpineFaces; }

    public void enableReliefV1() { reliefV1 = true; reliefV2 = reliefV3 = false; }
    public boolean reliefV1() { return reliefV1; }
    public void enableReliefV2() { reliefV2 = true; reliefV1 = reliefV3 = false; }
    /** Whether relief v2's rules apply, as they do in v3 too. */
    public boolean reliefV2() { return reliefV2; }
    public void enableReliefV3() { enableReliefV2(); reliefV3 = true; }
    public boolean reliefV3() { return reliefV3; }
    public void enableShoreV1() { shoreV1 = true; shoreV2 = null; docks = null; }
    /** Whether shore v1's rules apply, as they do in v2 too. */
    public boolean shoreV1() { return shoreV1; }
    public void enableShoreV2() {
        shoreV1 = true;
        shoreV2 = new EarthShoreV2(this);
        if (cover != null) {
            coverArrivals = cover.arrivalCounter();
            // As with the sea's floor: worlds whose hydrology is older than v4 wait for the land cover alone.
            if (coverSlopes == null) mapArrivals = coverArrivals;
        }
        docks = landCover() == null ? null : new EarthDocks(dockWorld());
    }
    public boolean shoreV2() { return shoreV2 != null; }

    /** One floor for the sea at every level ({@link SeaFloor}); a world without land cover knows no shores and stays as it was. */
    public void enableSeaFloor() {
        if (cover == null) return;
        // Never finer than the tiles far terrain of the lattice's width reads, so that nothing more is fetched for the horizon.
        int fine = Math.min(SEA_FLOOR_ZOOM, zoom(6)), coarse = Math.min(GlobalElevation.BATHYMETRY_ZOOM, fine);
        GlobalElevation.Tiles composite = new Composite();
        GlobalElevation floor = GlobalElevation.certain(grid, composite, coarse), detail = fine == coarse ? floor : GlobalElevation.certain(grid, composite, fine);
        // Worlds whose hydrology is older than v4 wait for no refused file but the land cover's.
        if (coverSlopes == null) mapArrivals = cover.arrivalCounter();
        SeaFloor.World sea = new SeaFloor.World() {
            @Override public double coarse(double x, double z) { return floor.metres(x, z); }
            @Override public double fine(double x, double z) { return detail.metres(x, z); }
            @Override public long[] water(int cx, int cz, boolean roads) {
                int asOf = mapArrivals.getAsInt();
                long[] mask = coverWater(cx, cz), water = new long[NO_SEA.length];
                if (mask.length > 2 * water.length) lacksMap(asOf);
                for (int w = 0; w < water.length; w++) water[w] = mask[w] | mask[water.length + w];
                if (roads && bridges != null) letThrough(cx, cz, water);
                return water;
            }
            @Override public double cap(int cx, int cz) { return wideDepthCap(cx, cz); }
            @Override public boolean deepSea(double x, double z, double half) { return EarthGenerator.this.deepSea(composite, coarse, fine, x, z, half); }
            @Override public long lackMark() { return EarthGenerator.this.lackMark(); }
            @Override @Nullable public java.util.function.BooleanSupplier lackedSince(long mark) { return EarthGenerator.this.lackedSince(mark); }
        };
        seaFloor = new SeaFloor(sea);
        reefWaters = new ReefWaters(sea, grid::groundMetresPerBlock, (x, z) -> {
            GeoPoint at = grid.tryGeographic(x, z);
            return at == null ? 0 : MuddyCoasts.at(at.latitude(), at.longitude());
        }, 40_075_017 / grid.worldWidthBlocks());
    }

    /** Adds to a cell's water samples those under the map's bridges and causeways: a bridge that is gone has no shore. */
    private void letThrough(int cx, int cz, long[] water) {
        double x = (cx + 0.5) * WATER_CELL, z = (cz + 0.5) * WATER_CELL;
        // Where cubes show no bridge for what it is, the scale being that small, a cell would take the roads of a whole country.
        if (offTheMap(x, z, WATER_CELL / 2.0) || overview(grid.groundMetresPerBlock(x, z), 1) > BridgeWater.LAST_OVERVIEW) return;
        boolean near = false;
        for (GeoBox box : geoBoxes(x, z, WATER_CELL / 2.0))
            near |= box.minLon() > box.maxLon() || bridges.mayOpen(box.minLat(), box.minLon(), box.maxLat(), box.maxLon(), WATER_OVERVIEW);
        if (!near) return;
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        for (int k = 0; k < WATER_SAMPLES * WATER_SAMPLES; k++) {
            if ((water[k >> 6] >>> (k & 63) & 1) != 0) continue;
            GeoPoint at = grid.tryGeographic(cx * (double) WATER_CELL + (k % WATER_SAMPLES + 0.5) * spacing, cz * (double) WATER_CELL + (k / WATER_SAMPLES + 0.5) * spacing);
            if (at != null && bridges.opens(at.latitude(), at.longitude(), WATER_OVERVIEW)) water[k >> 6] |= 1L << (k & 63);
        }
    }

    /** The elevation composite's own tiles, telling {@link #lacks} of each that was mended without a neighbour. */
    private final class Composite implements GlobalElevation.Tiles {
        private final java.util.function.IntSupplier arrivals = tiles.compositeArrivals();
        private final Map<Integer, java.util.function.BooleanSupplier> lacked = new ConcurrentHashMap<>();

        @Override public float[] tile(int zoom, int x, int y) { return reading(zoom, x, y).values(); }
        @Override public GlobalElevation.Reading reading(int zoom, int x, int y) {
            // Before the tile: should its neighbour come meanwhile, it is asked for once more than it need be, not once less.
            int asOf = arrivals.getAsInt();
            GlobalElevation.Reading read = tiles.composite(zoom, x, y);
            if (!read.clean()) lacks(lacked.computeIfAbsent(asOf, then -> until(arrivals, then)));
            return read;
        }
    }

    /** {@link SeaFloor.World#deepSea}, from every pixel of the bathymetry, the finer tiles and the land cover's overview there. */
    private boolean deepSea(GlobalElevation.Tiles composite, int coarse, int fine, double x, double z, double half) {
        // Past the edge of the map, across its date line, by a pole or where the square is a whole country the lattice answers, point by point.
        if (offTheMap(x, z, half)) return false;
        List<GeoBox> boxes = geoBoxes(x, z, half);
        for (GeoBox box : boxes)
            if (box.minLon() > box.maxLon() || Math.abs(box.minLat()) > 85 || Math.abs(box.maxLat()) > 85
                    || !onTheMap(pixels(box, coarse, 3), coarse) || !onTheMap(pixels(box, fine, 2), fine)) return false;
        boolean abyss = true;
        for (GeoBox box : boxes) {
            int[] in = pixels(box, coarse, 3);
            int wide = in[2] - in[0] + 1, high = in[3] - in[1] + 1;
            float[] at = new float[wide * high];
            eachRow(composite, coarse, in, (values, from, count, row, column) -> {
                System.arraycopy(values, from, at, row * wide + column, count);
                return true;
            });
            double pixel = 2 * half / (high - 6);
            for (int j = 1; j < high - 1; j++) for (int i = 1; i < wide - 1; i++) {
                int k = j * wide + i;
                if (!SeaFloor.plain(-at[k], Math.abs(at[k - 1] + at[k + 1] + at[k - wide] + at[k + wide] - 4 * at[k]), pixel)) return false;
                abyss &= -at[k] > SeaFloor.ABYSS;
            }
        }
        // A ship's soundings of a floor nobody sees do not matter either.
        float unseen = abyss ? (float) -SeaFloor.ABYSS : Float.NEGATIVE_INFINITY;
        int asOf = mapArrivals.getAsInt();
        for (GeoBox box : boxes) {
            int code = cover.scanBox(box.minLat(), box.minLon(), box.maxLat(), box.maxLon(), WATER_OVERVIEW, WorldCoverSource.GRASSLAND);
            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) return false;
            // Far smaller than a file of the land cover, so a corner lies in each it touches.
            if (code == WorldCoverSource.NO_DATA && (refused(box.minLat(), box.minLon()) || refused(box.minLat(), box.maxLon()) || refused(box.maxLat(), box.minLon()) || refused(box.maxLat(), box.maxLon())
                    || mapArrivals.getAsInt() != asOf)) {
                lacksMap(asOf);
                return false;
            }
            // Where the finer tiles have no depths of their own they read exactly 0.
            if (fine != coarse && !eachRow(composite, fine, pixels(box, fine, 2), (values, from, count, row, column) -> {
                for (int k = from; k < from + count; k++) if (values[k] != 0 && !(values[k] < unseen)) return false;
                return true;
            })) return false;
        }
        return !boxes.isEmpty();
    }

    /** Whether a square has a corner off the projection's map. */
    private boolean offTheMap(double x, double z, double half) {
        for (int k = 0; k < 4; k++) if (grid.tryGeographic(x + ((k & 1) == 0 ? -half : half), z + ((k & 2) == 0 ? -half : half)) == null) return true;
        return false;
    }

    /** Pixels along a square's side up to which it is looked at whole: at scales where it has more, that would cost far more than the lattice. */
    private static final int WHOLE_PIXELS = 512;

    /** Whether {@link #pixels} are few, all lie on a zoom's tiles, and go round the globe at most once. */
    private static boolean onTheMap(int[] in, int zoom) {
        int across = TerrariumTileSource.TILE_SIZE << zoom;
        return in[1] >= 0 && in[3] < across && in[2] - in[0] < Math.min(across, WHOLE_PIXELS) && in[3] - in[1] < WHOLE_PIXELS;
    }

    /** The pixels of a zoom an area touches and {@code more} each way: the first column and row, and the last. */
    private static int[] pixels(GeoBox box, int zoom, int more) {
        return new int[] {pixelX(box.minLon(), zoom) - more, pixelY(box.maxLat(), zoom) - more, pixelX(box.maxLon(), zoom) + more, pixelY(box.minLat(), zoom) + more};
    }

    /** Part of a row of pixels in one tile, and where in the area it lies. */
    private interface PixelRow { boolean read(float[] values, int from, int count, int row, int column); }

    /** Reads the pixels of an area tile by tile, for as long as {@code each} says so. */
    private static boolean eachRow(GlobalElevation.Tiles tiles, int zoom, int[] in, PixelRow each) {
        int size = TerrariumTileSource.TILE_SIZE;
        for (int ty = Math.floorDiv(in[1], size); ty <= Math.floorDiv(in[3], size); ty++) for (int tx = Math.floorDiv(in[0], size); tx <= Math.floorDiv(in[2], size); tx++) {
            float[] values = tiles.tile(zoom, Math.floorMod(tx, 1 << zoom), ty);
            int left = Math.max(in[0], tx * size), right = Math.min(in[2], tx * size + size - 1);
            for (int y = Math.max(in[1], ty * size); y <= Math.min(in[3], ty * size + size - 1); y++)
                if (!each.read(values, (y - ty * size) * size + left - tx * size, right - left + 1, y - in[1], left - in[0])) return false;
        }
        return true;
    }

    private static int pixelX(double longitude, int zoom) { return Mth.floor(MercatorGrid.UNIT.pixelX(MercatorGrid.UNIT.blockX(new GeoPoint(0, longitude)), zoom)); }
    private static int pixelY(double latitude, int zoom) { return Mth.floor(MercatorGrid.UNIT.pixelY(MercatorGrid.UNIT.blockZ(new GeoPoint(latitude, 0)), zoom)); }

    /** Whether the land cover has no data at a point only because its server refused the file. */
    private boolean refused(double latitude, double longitude) { return refused(latitude, longitude, WATER_OVERVIEW); }

    /** The same, asked of the overview that was read, so that nothing more is fetched for it. */
    private boolean refused(double latitude, double longitude, int overview) {
        try {
            cover.certainCode(latitude, longitude, overview);
            return false;
        } catch (RefusedDataException refused) {
            if (Thread.currentThread().isInterrupted()) throw refused;
            return true;
        }
    }

    /** The file of the land cover a point lies in. */
    private static long coverFile(GeoPoint point) { return coverFile(point.latitude(), point.longitude()); }
    private static long coverFile(double latitude, double longitude) { return Math.floorDiv((long) Math.floor(latitude), WorldCoverSource.SQUARE) * 1000L + Math.floorDiv((long) Math.floor(longitude), WorldCoverSource.SQUARE); }

    /** {@link #mapArrivals} in worlds pinned to the sea's floor or whose lakes have one level, whose surveys of water cells are made anew once a refused file has come. Always 0 in others: they keep what a refusal made. */
    int floorArrivals() { return seaFloor == null && lakeLevels == null ? 0 : mapArrivals.getAsInt(); }

    /**
     * What tells apart, in the key of an answer read from the land cover, those from before and after a refused file came: one made without the
     * file is never found again. To be taken before the answer is made. 0 where {@link #floorArrivals} is, so in every older world.
     */
    long arrivalMark() { return floorArrivals() * 0x9E3779B97F4A7C15L; }

    /** Notes that what is being made lacks a file of the land cover or the surface water record. */
    private void lacksMap(int asOf) { lacks(mapLacked.computeIfAbsent(asOf, then -> until(mapArrivals, then))); }

    public boolean seaFloor() { return seaFloor != null; }
    /** The finest zoom the sea's floor is read at. */
    private static final int SEA_FLOOR_ZOOM = 11;

    /** Shore v2's coast where it applies to a voxel, else null; quick stand-ins keep v1's rules. */
    @Nullable private EarthShoreV2 shoreV2(int voxel) { return shoreV2 != null && EarthShoreV2.covers(voxel) && !quick() ? shoreV2 : null; }
    public void enableForestV1() { forestV1 = true; forestV2 = false; }
    /** Whether forest v1's rules apply, as they do in v2 too. */
    public boolean forestV1() { return forestV1; }
    public void enableForestV2() { forestV1 = forestV2 = true; }
    public boolean forestV2() { return forestV2; }

    /** Narrow river map used by this world, or null when disabled. */
    @Nullable public RiverMap rivers() { return rivers; }

    @Override public int[] arrival() {
        double[] b = grid.toBlock(settings.latitude(), settings.longitude());
        return new int[]{Mth.floor(b[0]), Mth.floor(b[1])};
    }

    /** Coarse elevation, about 2.4 km a pixel at the equator: enough to tell land from sea in few downloads. */
    private volatile GlobalElevation rough;

    /**
     * Rough height above sea level at a latitude and longitude, in meters, from coarse tiles: enough
     * to tell land from open sea. May download, so not for the server thread.
     */
    public double roughMetres(double latitude, double longitude) {
        GlobalElevation coarse = rough;
        if (coarse == null) rough = coarse = new GlobalElevation(grid, tiles::tile, 6);
        double[] b = grid.toBlock(latitude, longitude);
        return coarse.metres(b[0], b[1]);
    }

    /** Metres between the land cover samples {@link #builtUp} reads round a point. */
    private static final double BUILT_STEP = 30;

    /**
     * Whether the land cover has buildings over most of the ground round a block position: five or more of nine
     * samples {@value #BUILT_STEP} m apart. The elevation's surface models read a city's roofs as ground.
     */
    boolean builtUp(double x, double z) {
        if (cover == null) return false;
        double step = BUILT_STEP / grid.groundMetresPerBlock(x, z);
        int built = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            GeoPoint p = grid.tryGeographic(x + i * step, z + j * step);
            if (p != null && cover.code(p.latitude(), p.longitude(), 0) == WorldCoverSource.BUILT_UP && ++built >= 5) return true;
        }
        return false;
    }

    /** Block X and Z of a latitude and longitude. */
    public int[] block(double latitude, double longitude) {
        double[] b = grid.toBlock(latitude, longitude);
        return new int[]{Mth.floor(b[0]), Mth.floor(b[1])};
    }

    /**
     * What worlds made since build 70 read from data in place of {@link OldRegions}' boxes of latitude and
     * longitude; call before any cube is made.
     *
     * @param canopy tree heights and giant groves from the canopy height map, or null to keep the old groves
     * @param maps   whether rock, lava, red ground and soil follow {@link EarthMaps}
     * @param realms whether cacti, bamboo and cherries follow ecoregion realms and climate
     */
    public void data(@Nullable CanopySource canopy, boolean maps, boolean realms) {
        this.canopy = cover == null ? null : canopy;
        this.maps = cover != null && maps ? EarthMaps.get() : null;
        this.realms = cover != null && realms && Ecoregions.get() != null;
    }

    /** The pin of worlds whose small oceanic islands have plants of their own, see {@link EarthIslands}. */
    public static final String ISLAND_PLANTS_V1 = "v1";
    private volatile boolean islandPlants;

    /** Gives small oceanic islands their own plants in place of the mainland's that their climate would name. */
    public void enableIslandPlants() { islandPlants = true; }
    public boolean islandPlants() { return islandPlants; }

    /** Makes forests' trees follow the forest type map: needleleaf, evergreen or deciduous broadleaf as it shows. */
    public void enableForestTypes() { forestTypes = cover == null ? null : ForestTypes.get(); }

    /** Explicitly enables or disables custom regional tree shapes on this generator. */
    public void customTrees(boolean enabled) { customTreesOverride = enabled; }
    /** Overrides stand canopy height in metres for tests (-1 for no-data, null to clear). */
    void setStandOverride(@Nullable Double metres) { standOverride = metres; }
    /** Replaces the canopy map's readings by 16-block column in tests (-1 for no reading); set before any is read. */
    void setCanopyReadings(@Nullable java.util.function.IntBinaryOperator metres) { canopyReadings = metres; }
    /** Replaces the canopy map's {@link CanopySource#arrivals} in tests. */
    void setCanopyArrivals(@Nullable java.util.function.IntSupplier arrivals) { arrivalsForTests = arrivals; }

    /** Enables or disables modded biome and block substitution; call before any cube is made. */
    public void setModdedBiomes(boolean enabled) { modded = ModdedBiomes.resolve(biomeRegistry, enabled); }
    void setModdedBiomes(ModdedBiomes modded) { this.modded = modded; }
    ModdedBiomes moddedBiomes() { return modded; }
    @Override @Nullable protected BlockState[] giantBlocks(int form) { return modded.giantBlocks(form); }

    @Override public String place(int x, int z) {
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        if (point == null) return "open ocean";
        return String.format(Locale.ROOT, "%.5f, %.5f", point.latitude(), point.longitude());
    }

    @Override public String credits() {
        return "Elevation: AWS Terrain Tiles (USGS 3DEP, SRTM, GMTED2010, ETOPO1 and others)"
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof CopernicusFill) ? ", partly " + CopernicusSource.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof UsgsElevation) ? ". " + UsgsElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof RemaElevation) ? ". " + RemaElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof HrdemElevation) ? ". " + HrdemElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof IgnElevation) ? ". " + IgnElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof GsiElevation) ? ". " + GsiElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof SwissAlti3dElevation) ? ". " + SwissAlti3dElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof GaLidarElevation) ? ". " + GaLidarElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof IslandsDemElevation) ? ". " + IslandsDemElevation.ATTRIBUTION : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof MapterhornElevation) ? ". " + MapterhornElevation.CREDIT : "")
                + (tiles.layers().stream().anyMatch(layer -> layer instanceof Dgm5Elevation) ? ". " + Dgm5Elevation.ATTRIBUTION : "")
                + (cover == null ? "" : ". Land cover: " + WorldCoverSource.ATTRIBUTION)
                + (climate == null ? "" : ". Climate: " + ClimateSource.ATTRIBUTION)
                + (imagery == null ? "" : ". Imagery: " + ImagerySource.ATTRIBUTION)
                + (cover == null ? "" : ". " + Ecoregions.ATTRIBUTION)
                + (fields == null ? "" : ". " + FieldShapes.ATTRIBUTION + "; cut into blocks and given crops")
                + (canopy == null ? "" : ". " + CanopySource.ATTRIBUTION)
                + (maps == null ? "" : ". " + EarthMaps.ATTRIBUTION)
                + (reliefV3 ? ". " + Volcanoes.ATTRIBUTION : "")
                + (forestTypes == null ? "" : ". " + ForestTypes.ATTRIBUTION)
                + (rivers == null ? "" : ". Rivers: " + io.earthplatform.geography.globe.SurfaceWaterSource.ATTRIBUTION)
                + (surveyedRivers ? ". " + EstonianRivers.ATTRIBUTION : "")
                + (roads == null ? "" : ". Roads taken out of the ground: " + CitySource.CREDIT);
    }

    // Height -------------------------------------------------------------------------------------

    /** Zoom of the elevation the far terrain's surveys (strata, salt pans) read. */
    private static final int FAR_ZOOM = 11;
    /** The composite at {@link #FAR_ZOOM} for what relief v3 keeps of wide country: it tells of every tile that still lacks a neighbour. */
    private final GlobalElevation broad;
    /** Zoom the towers find hills in, near and far alike: pixels about 20 metres across. */
    private static final int TOWER_ZOOM = 13;
    /** Zoom of the coarsest elevation the far levels read. */
    private static final int COARSEST_ZOOM = 9;

    /**
     * Source zoom for a far level: about one source pixel per voxel, by the world's own scale. A
     * world's blocks are metres at its home, so the farther a home is from the equator, the more
     * pixels a block spans: a Svalbard home would read sixteen times the tiles a Yosemite one
     * does at the same zoom, for detail the sources don't have.
     */
    private int zoom(int level) {
        return levelZoom[level];
    }

    @Override protected void ground(int x, int z, int[] out) { farGround(0, x, z, out); }

    /** The elevation at a zoom for voxels of a size: the bare ground, or the tiles as they are for coarse voxels. */
    private GlobalElevation elevation(int zoom, int voxel) { return voxel >= PLAIN_VOXEL ? plain[zoom] : elevation[zoom]; }

    /** Level 0 stands for cubes: one-block voxels, read like far level 1. */
    @Override protected void farGround(int level, int x, int z, int[] out) {
        long mark = lackMark();
        farGround(elevation(zoom(Math.max(1, level)), 1 << level), level, x, z, out);
        // A height made while data was missing is made again, not kept for the columns beside it.
        if (level == 0 && fields != null && lackMark() == mark) sampled().keep(x, z, out[0]);
    }

    /**
     * The one-block grounds this thread sampled last, in worlds with fields: a column's step faces are told by the ground
     * beside it, which was sampled just before it, for near cubes and for far columns alike.
     */
    private static final class Sampled {
        // Room for the 18 by 18 columns a cube column or a far column samples, each in a place of its own.
        private final int[] xs = new int[2048], zs = new int[2048], ys = new int[2048];
        private final boolean[] held = new boolean[2048];
        /** The {@link Age} these were made in. */
        private final int made;

        Sampled(int made) { this.made = made; }

        private static int slot(int x, int z) { return x & 63 | (z & 31) << 6; }

        void keep(int x, int z, int y) {
            int at = slot(x, z);
            xs[at] = x;
            zs[at] = z;
            ys[at] = y;
            held[at] = true;
        }
    }

    private final ThreadLocal<Sampled> sampledGrounds = new ThreadLocal<>();

    private Sampled sampled() {
        int now = age();
        Sampled sampled = sampledGrounds.get();
        if (sampled == null || sampled.made != now) sampledGrounds.set(sampled = new Sampled(now));
        return sampled;
    }

    private int groundBeside(int x, int z) {
        Sampled sampled = sampled();
        int at = Sampled.slot(x, z);
        return sampled.held[at] && sampled.xs[at] == x && sampled.zs[at] == z ? sampled.ys[at] : surfaceY(x, z);
    }

    private void farGround(GlobalElevation dem, int level, int x, int z, int[] out) {
        if (mercator == null && grid.tryGeographic(x + 0.5, z + 0.5) == null) {
            out[0] = SEA - 4000;
            out[1] = SEA;
            return;
        }
        double[] sample = new double[3];
        double metres = dem.sample(x + 0.5, z + 0.5, sample);
        place(dem, x, z, metres, sample, 1 << level, out);
    }

    // Quick stand-ins ----------------------------------------------------------------------------

    /**
     * Whether the two coarsest far levels get quick stand-ins (see {@link #farPreview}): on unless
     * {@code -Dearthplatform.far.previews=false}, in worlds with land cover and climate.
     */
    private static final boolean PREVIEWS = !"false".equals(System.getProperty("earthplatform.far.previews"));
    /** The level of the quick stand-in a thread is making, or 0 while it makes none. */
    private final ThreadLocal<int[]> previewing = ThreadLocal.withInitial(() -> new int[1]);

    /** Whether this thread is making a quick stand-in, whose rules read only the little its level's own data holds. */
    final boolean quick() { return previewing.get()[0] != 0; }

    private boolean horizonPreview() { return this instanceof CityEarthGenerator city && city.horizonCities() && quick(); }

    /**
     * The tiles a rule reads at a zoom; for a quick stand-in, its own level's coarser tiles, which
     * are there already.
     */
    private GlobalElevation survey(int zoom) {
        int level = previewing.get()[0];
        return plain[level == 0 ? zoom : Math.min(zoom, zoom(level))];
    }

    @Override public boolean farPreviews(int level) { return PREVIEWS && cover != null && climate != null && level >= Far.PREVIEW_LEVEL && level <= Far.MAX_LEVEL; }
    @Override public boolean farBlocks() { return true; }
    @Override public boolean zoomSnapshotsOffThread() { return true; }

    @Override protected void previewing(int level) { previewing.get()[0] = level; }

    /** Metres above the sea up to which mapped water counts as the sea in a quick stand-in. */
    private static final double PREVIEW_SEA = 1.5;
    /** Blocks past the far levels' squares that the stand-ins' land cover is fetched, for the rules that look round a column. */
    private static final double PREVIEW_AROUND = 3 * 4096;
    /** Blocks past a level's square that its stand-ins' rules survey the elevation, for floodplains and slopes. */
    private static final double PREVIEW_SURVEY = 3072;
    /** Pieces of the stand-ins' data fetched at once, in the order wanted. */
    private static final int PREVIEW_FETCHES = 32;
    /** Blocks of water a quick stand-in gives a lake, and the sea where the tiles carry no depth. */
    private static final int PREVIEW_DEPTH = 4;

    /**
     * Ground and water for a quick stand-in, from the level's own elevation tiles and land cover
     * alone: the open sea and mapped water near its level are the sea, other mapped water lies at
     * the height the tiles give it, and the rest is land at the tiles' height. None of the survey
     * of lakes' levels, the search for water that joins the sea, rock terraces or towers, which
     * read finer tiles and every climate row across the view: over a place never seen those were
     * most of the half minute the horizon took.
     */
    @Override protected void previewGround(int level, int x, int z, int[] out) {
        previewBaseGround(level, x, z, out);
    }

    // Shore probes need the plain preview ground, without dispatching through the city's overlay.
    private void previewBaseGround(int level, int x, int z, int[] out) {
        if (mercator == null && grid.tryGeographic(x + 0.5, z + 0.5) == null) {
            out[0] = SEA - 4000;
            out[1] = SEA;
            return;
        }
        int voxel = 1 << level;
        double[] sample = new double[3];
        double metres = plain[zoom(level)].sample(x + 0.5, z + 0.5, sample);
        int code = cover(x, z, voxel);
        boolean water = code == WorldCoverSource.WATER;
        // Intertidal mangroves sit only on saltwater coasts; submerged mangrove pixels (metres < -1) are shallow sea
        // just as surveyed()/offshore() classifies them, while inland polders and dry basins never carry MANGROVES.
        if (sample[2] > 0.5 || (code == WorldCoverSource.NO_DATA || water) && metres < PREVIEW_SEA
                || code == WorldCoverSource.MANGROVES && metres < -1.0) {
            out[0] = Math.min(SEA - PREVIEW_DEPTH, Mth.floor(SEA + 0.5 + Math.min(metres, 0)));
            out[1] = SEA;
            return;
        }
        int y = Mth.floor(SEA + 0.5 + metres);
        if (water) {
            out[0] = y - PREVIEW_DEPTH;
            out[1] = y;
            return;
        }
        if (y < SEA && (sample[2] > 0.02 || code == WorldCoverSource.MANGROVES)) y = SEA;
        out[0] = y;
        out[1] = DRY;
    }

    /** The surface for a quick stand-in: every rule of {@link #surface}, read with the coarse climate (see {@link #local}), no cones, and no rock layers. */
    @Override protected Surface previewSurface(int level, int x, int z, int ground, int water, int slope) {
        FieldRules rules = fields;
        if (rules == null) return surface(x, z, ground, water, slope, 1 << level);
        return rules.reading(() -> surface(x, z, ground, water, slope, 1 << level));
    }

    /**
     * Asks for the canopy map of each coarse far level's square, without waiting for it, so that few far columns are
     * made before it is here. The finer of those levels is the middle of the next one's square.
     */
    private void askCanopy(int x, int z) {
        if (canopy == null || !forestV2 || canopyReadings != null) return;
        double outer = preparedReach();
        for (int level = Integer.numberOfTrailingZeros(COARSE_VOXEL); level <= Far.MAX_LEVEL; level++) {
            double reach = level == Far.MAX_LEVEL ? outer : Math.min(outer, (Far.hole(level + 1) + 2) * (double) Far.width(level + 1));
            // Under half a block of the map at any overview, so that no block is stepped over.
            int steps = Mth.ceil(reach / 4096);
            for (int j = -steps; j <= steps; j++) for (int i = -steps; i <= steps; i++)
                askCanopyAt(x + reach * i / steps, z + reach * j / steps, 1 << level);
        }
    }

    /**
     * How far the stand-ins' data is fetched ahead: the backdrop of the default distance, as the server makes them
     * ahead of being asked. A farther distance adds an edge whose stand-ins each load their own as they are asked for, in
     * their turn: fetched with the rest, the landing waited for the data of the whole distance first.
     */
    private static double preparedReach() {
        return (Math.min(Far.outer(), Far.DEFAULT_OUTER) + 2) * (double) Far.width(Far.MAX_LEVEL);
    }

    /**
     * Fetches what the quick stand-ins of the far levels round a point read: each level's elevation
     * tiles and land cover over its square, and every {@value ClimateSource#COARSE_ROWS}th climate
     * row. A few megabytes in a few dozen requests, all at once.
     */
    @Override public void preparePreview(int x, int z, int finest) {
        if (!farPreviews(Far.MAX_LEVEL)) return;
        askCanopy(x, z);
        record Tile(int zoom, int x, int y) {}
        List<Runnable> loads = new ArrayList<>();
        java.util.Set<Tile> asked = new java.util.HashSet<>();
        java.util.concurrent.atomic.AtomicInteger failed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> first = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.function.BiConsumer<String, RuntimeException> missed = (piece, failure) -> {
            failed.incrementAndGet();
            first.compareAndSet(null, piece + ": " + failure.getMessage());
        };
        double outer = preparedReach();
        // The backdrop's few pieces first, then from the finest level out, a few at a time: all asked at once,
        // the near ground's tiles waited their turn behind the whole view's, and the ground round the player came last.
        int[] levels = java.util.stream.IntStream.rangeClosed(Math.max(finest, Far.PREVIEW_LEVEL), Far.MAX_LEVEL).boxed()
                .sorted(java.util.Comparator.comparingInt(l -> l >= Far.MAX_LEVEL - 1 ? l - 100 : l)).mapToInt(Integer::intValue).toArray();
        for (int level : levels) {
            // A level's square is the middle of the next coarser one's, and the coarsest reaches all the way.
            double reach = level == Far.MAX_LEVEL ? outer : Math.min(outer, (Far.hole(level + 1) + 2) * (double) Far.width(level + 1));
            // The level's own tiles, and for the fine levels the coarser ones their rules survey the land round a column on.
            for (int zoom : new int[] {zoom(level), Math.min(WATER_ZOOM, zoom(level)), Math.min(FAR_ZOOM, zoom(level))}) {
                double far = zoom == zoom(level) ? reach : reach + PREVIEW_SURVEY;
                collectTiles(zoom, x, z, far, (tx, ty) -> {
                    Tile tile = new Tile(zoom, tx, ty);
                    if (!asked.add(tile)) return;
                    loads.add(() -> {
                        try { tiles.tile(tile.zoom, tile.x, tile.y); }
                        catch (RuntimeException failure) { missed.accept("elevation tile " + tile.zoom + "/" + tile.x + "/" + tile.y, failure); }
                    });
                });
            }
            // The rules that look round a column for snow, towns and wild land reach some eight kilometres past it.
            double around = reach + PREVIEW_AROUND;
            int overview = coverOverview(x, z, 1 << level);
            for (GeoBox box : geoBoxes(x, z, around)) {
                loads.add(() -> {
                    try { cover.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon(), overview); }
                    catch (RuntimeException failure) { missed.accept("land cover", failure); }
                });
            }
        }
        for (GeoBox box : geoBoxes(x, z, outer)) {
            loads.add(0, () -> {
                try { climate.prefetchCoarse(box.minLat(), box.minLon(), box.maxLat(), box.maxLon()); }
                catch (RuntimeException failure) { missed.accept("climate", failure); }
            });
        }
        boolean inherited = MemoryPressure.inHeavy();
        try (ExecutorService pool = Executors.newFixedThreadPool(PREVIEW_FETCHES, Thread.ofVirtual().factory())) {
            for (Runnable load : loads) pool.execute(() -> MemoryPressure.runWithInheritedHeavy(inherited, load));
        }
        if (failed.get() > 0)
            EarthPlatformMod.LOGGER.warn("Could not prefetch {} of {} pieces of Earth data for the far stand-ins; they ask for them again (first: {})", failed.get(), loads.size(), first.get());
    }

    /** Ground and water of a column from its elevation, slope, sea share and land cover. */
    private void place(GlobalElevation dem, int x, int z, double metres, double[] sample, int voxel, int[] out) {
        surveyed(dem, x, z, metres, sample, voxel, out);
    }

    private void surveyed(GlobalElevation dem, int x, int z, double metres, double[] sample, int voxel, int[] out) { surveyed(dem, x, z, metres, sample, voxel, out, true); }

    /** As above; {@code banked} false leaves out what the ground beside open water holds ({@link #heldByBanks}). */
    private void surveyed(GlobalElevation dem, int x, int z, double metres, double[] sample, int voxel, int[] out, boolean banked) {
        freshCover();
        if (harborWall(x, z, voxel)) {
            out[0] = SEA + HARBOR_WALL;
            out[1] = DRY;
            return;
        }
        if (sample[2] > 0.5 && !mappedShore(x, z, voxel) || offshore(x, z, metres, voxel)) {
            // Water the land cover maps behind the coast, and the detail tiles as land, is a lagoon or bay however
            // the detail reads its surface, a little over sea level or a little under: read either way, half of Lake
            // Worth Lagoon was eight blocks deep and half over twenty, parted by a hard edge. Coarse zooms at or
            // below BATHYMETRY_ZOOM never populate sample[2] (it is always 0) and already carry ocean bathymetry,
            // so treating them as lagoons collapsed entire shallow bays (e.g. Florida Bay) to 2-block shallows.
            boolean lagoon = seaFloor != null || dem.zoom() > GlobalElevation.BATHYMETRY_ZOOM
                    && sample[2] <= 0.5 && cover(x, z, voxel) == WorldCoverSource.WATER;
            out[0] = lagoon ? lagoonBed(x, z, metres, voxel) : seabed(x, z, metres, voxel, sample[2] == 1.0);
            out[1] = SEA;
            return;
        }
        double steep = Math.min(2.5, Math.sqrt(sample[0] * sample[0] + sample[1] * sample[1]));
        CoverMemo memo = cover == null ? null : coverMemo();
        if (cover != null && bridgeDeck(memo, x, z, voxel)) {
            int surface = clearedDeck(dem, memo, x, z, voxel, metres);
            if (surface != DRY) {
                out[0] = surface == SEA ? lagoonBed(x, z, metres, voxel) : surface - inlandLakeDepth(x, z, surface, voxel);
                out[1] = surface;
                return;
            }
        }
        if (bridges != null && underBridge(dem, x, z, voxel, out)) return;
        if (cover != null && cover(memo, x, z, voxel) == WorldCoverSource.WATER) {
            // Water joined through water to the open sea at sea level is the sea, though the survey under it reads far
            // above it, as where a coarse ocean grid fills a lagoon with its island's slopes; but water mapped on a
            // steep slope of real ground, as a cliff's shadow, is not, nor is the surface water record's on a hillside.
            boolean river = rivers != null && rawCover(memo, x, z, voxel) == RIVER;
            boolean hillside = river && hillsideRiver(dem, memo, x, z, voxel, metres, sample);
            if (!hillside && seaWater(x, z, voxel) && seaGround(dem, x, z, metres, steep, voxel)) {
                out[0] = lagoonBed(x, z, metres, voxel);
                out[1] = SEA;
                return;
            }
            // A lake with one level has it at every column, whatever the column's own ground reads.
            int held = river ? DRY : lakeLevel(memo, x, z, voxel);
            if (held != DRY) {
                // A pond on ground a sea cliff's face cuts away goes with the ground, as below.
                if (held > SEA + 1 && voxel <= CLIFF_VOXEL) {
                    seaCliff(dem, x, z, held, voxel, out);
                    if (out[1] != DRY || out[0] < held) return;
                }
                lakeBed(x, z, held, metres, lakeAnswer(x, z, voxel), voxel, out);
                return;
            }
            // A mountainside the land cover maps as water (#254) is land, whatever level the water round it has,
            // unless a stream is traced down it or level water lies beside it, as in any shadow reach. Its foot,
            // about the sea's level, is left to the shore's own rules, so the coast keeps the survey's line.
            boolean mountainside = hillside || !river && (shadedSlope(x, z, voxel) || hydrologyV2 && metres > TIDAL && onMountainside(x, z)
                    && mountainsideLand(dem, memo, x, z, voxel));
            boolean[] lakeFlags = river ? null : new boolean[5];
            int surface = mountainside ? SEA : river ? riverSurface(x, z) : lakeSurface(dem, x, z, voxel, lakeFlags);
            boolean isGlacial = lakeFlags != null && lakeFlags[0];
            boolean isFalling = lakeFlags != null && lakeFlags[1];
            // Shadowed cliffs can map as water; water never lies on a steep slope well above its own level. Only
            // mountains cast such shadows: in flat country a steep rise under water is a seam between surveys, and
            // keeping it as land stood thin stone walls in rivers. Water over a retreated glacier tongue sits below
            // the older survey's ice slope rather than in a cliff's shadow.
            boolean shadow = mountainside || !isGlacial && steep > 0.7 && SEA + 0.5 + metres - surface > 4 && relief(x, z) > MOUNTAINS;
            // Nor does a narrow river run over a mountain's top. The surface water record sees shadows, melt and late snow
            // on bare summits, and the river map traced them across Fuji's crater rim as ragged pools; a river's level is
            // the lowest ground round it, down the slope beyond the rim, so they sank into pits with pillars standing in them.
            if (!shadow && river && relief(x, z) > MOUNTAINS && crest(x, z)) shadow = true;
            // Water by the coast is the sea, and so is water at sea level that joins it, as estuaries and lagoons do,
            // which otherwise stood a block above the sea around it wherever the survey read a little over 0 m.
            // So is water within a few metres of sea level right beside the sea, as the ponds and creeks among
            // mangroves, whose survey reads the canopy round them: kept at its own level, it stood in walls and
            // falls a few blocks above and below the sea. And water below the sea's level that the sea's own samples
            // reach is the sea: on a steep step in the survey of a shallow bank, as in the Exumas, it read as a lake
            // ten blocks under the sea round it, in a straight walled trench.
            // Water standing well above the sea right beside it, which the sea's samples just failed to reach, is
            // the sea's edge too: the survey climbs out of the sea a little offshore along steep coasts, and the
            // shore's last few blocks of water took a lake's level up that slope, on the cliff's top.
            // Steep mountain rock walls cast deep shadows that satellite optical water masks mistake for rivers or patches.
            // Strip unbacked steep-cliff water in hydrology v2 unless glacial, falling-reach, surveyed, drainage-backed,
            // or continuously connected to a nearby gentler water reach.
            if (!shadow && hydrologyV2 && steep > CLIFF_SHADOW_STEEP) {
                shadow = cliffShadowWater(dem, memo, x, z, voxel, sample[0], sample[1], steep, isGlacial, isFalling);
            }
            // Checked before hydrology-v2 shadow-reach stripping so coastal fjord water near a mountain shadow stays SEA.
            if (!shadow && isCoastalSea(dem, x, z, metres, sample[2], steep, voxel, surface)) {
                out[0] = lagoonBed(x, z, metres, voxel);
                out[1] = SEA;
                return;
            }
            // A lagoon is no shadow from afar either: near by it has its level, and a lake's bed, whatever its ground reads.
            if (!river && farLagoon(x, z, voxel, mountainside ? Mth.floor(SEA + 0.5 + metres) : surface)) {
                lakeBed(x, z, SEA, metres, foundLake(x, z, LAKE_VOXEL), voxel, out);
                return;
            }
            if (!shadow && surface != SEA) {
                surface = docked(x, z, voxel, surface);
                if (surface == SEA) {
                    out[0] = lagoonBed(x, z, metres, voxel);
                    out[1] = SEA;
                    return;
                }
            }
            // Large mountain-shadow optical water masks span both cliffs and moderate talus aprons with no flat surface.
            // Strip unbacked sloping water inside a detected mountain-shadow reach in hydrology v2.
            if (!shadow) shadow = slopeShadow(dem, memo, x, z, x, z, voxel, river, lakeFlags, surface, metres, sample);
            // A pond on ground a sea cliff's face cuts away goes with the ground, rather than hanging on the face.
            if (!shadow && surface > SEA + 1 && voxel <= CLIFF_VOXEL) {
                seaCliff(dem, x, z, surface, voxel, out);
                if (out[1] != DRY || out[0] < surface) return;
            }
            if (!shadow) {
                if (banked && (lakeFlags == null || !lakeFlags[4])) surface = heldByBanks(dem, memo, x, z, voxel, surface);
                // Over drowned ground, as a reservoir newer than the survey, the bed is the survey's, far below.
                int depth = inlandLakeDepth(x, z, surface, voxel, !isFalling && !isGlacial);
                int bed = surface - depth, surveyedBed = Mth.floor(SEA + 0.5 + metres);
                out[0] = surface > surveyedBed + BANK ? Math.min(bed, surveyedBed) : bed;
                out[1] = surface;
                return;
            }
        }
        metres = towers.shape(x, z, metres, voxel);
        double calm = 0;
        EarthShoreV2 coast = cover == null ? null : shoreV2(voxel);
        if (coast != null) {
            double[] smooth = new double[1];
            metres = coast.lift(x, z, metres, voxel, sample[2], smooth);
            calm = smooth[0];
        }
        double amplitude = Mth.clamp((metres - 0.5) / 4, 0, 1) * (0.6 + 1.8 * steep), detail = 0;
        if (calm > 0) amplitude *= 1 - calm;
        if (voxel <= 8) detail += fbm(relief, x / 27.0, z / 27.0, 3) * amplitude;
        if (voxel <= 2) detail += (0.5 - Math.abs(crags.getValue(x / 9.0, z / 9.0))) * amplitude * 0.6 * Math.min(1, steep);
        // Layered rock steps into ledges and cliffs, with little noise to break its level beds.
        Strata.Layers rock = cachedStrata(x, z);
        if (rock != null) { detail *= rock.calm(metres); metres = rock.terrace(metres); }
        int y = Mth.floor(SEA + 0.5 + metres + detail);
        // Ground beside the sea never dips under its level, so the sea stays where it is;
        // shallow datum dips right behind a coast rise to it too, and at coarse zooms <= BATHYMETRY_ZOOM
        // (where sample[2] is 0 and coarse bathymetry blurs deep straits over small islands like the Florida Keys)
        // coastal islands beside the sea clamp to SEA instead of becoming dry craters, while deep polders and
        // inland basins stay below.
        if (sample[2] > 0.02 && y < SEA) y = SEA;
        else if (cover != null && y < SEA && (y >= SEA - 2 || dem.zoom() <= GlobalElevation.BATHYMETRY_ZOOM) && besideSea(x, z)) y = SEA;
        // So does the ground right beside a dock, whose water stands at the harbour's level; behind it the rise runs out.
        EarthDocks harbour = y < SEA && cover != null ? docks(voxel) : null;
        if (harbour != null) {
            int slack = askDocks(harbour, x, z, DOCK_BESIDE);
            if (slack < SEA - y) y = SEA - slack;
        }
        // Land under a reservoir newer than the survey, which its water closes round, is the reservoir's bed; and
        // its shore, a few metres under the water's level in the old valley's slopes, rises to it. Below its dam
        // the valley keeps its drop. Beside a lake with one level that level stands, not the old valley's.
        int beside = lakeLevels == null ? DRY : shore(dem, memo, x, z, voxel), held = lakeLevels == null ? DRY : memo.shoreHeld, wet = lakeLevels == null ? DRY : memo.shoreBeside;
        if (cover != null) {
            DrownedMemo drownedMemo = null;
            if (this instanceof CityEarthGenerator city && city.horizonCities()) {
                if (memo.drowned == null) memo.drowned = new DrownedMemo();
                drownedMemo = memo.drowned;
            }
            boolean[] under = drownedMemo == null ? new boolean[1] : drownedMemo.under;
            double drowned = drownedMemo == null ? drownedLevel(x, z, under) : drownedLevel(drownedMemo, x, z);
            int lake = Double.isNaN(drowned) ? DRY : drownedLake(memo, x, z, voxel, drowned);
            // Nor does a lagoon whose bed nobody measured show that land beside it drowned: that is its bank, and holds it.
            if (!Double.isNaN(drowned) && drownedByLagoon(x, z, voxel, drowned)) y = Math.max(y, SEA);
            // A mountainside in shadow is no reservoir, though its slope may read as one the survey is older than.
            else if (!Double.isNaN(drowned) && (lake != DRY || !drownedByShade(x, z, voxel, drowned))) {
                int level = Mth.floor(SEA + 0.5 + drowned);
                if (lake != DRY) level = lake;
                if (under[0] && y < level) { out[0] = y; out[1] = level; return; }
                if (y < level && y >= level - DROWNED_SHORE) y = level;
            }
        }
        // Nor does ground beside a lake or river, unless it lies well below it, as under a dam.
        if (cover != null) {
            // A lake with one level has it whatever single readings of its shore say, so more of a shore rises to it.
            if (held != DRY && y < held && (y >= held - LAKE_SHORE || held == SEA && besideLagoon(memo, x, z, voxel))) y = held;
            int shore = lakeLevels == null ? shore(dem, memo, x, z, voxel) : beside;
            // In layered rock, terraces and the rock's noise may cut further below it, as along the Colorado.
            if (shore != DRY && y < shore && y >= shore - (rock != null ? 12 : 4)) y = shore;
            // The survey's own ground says how far it may rise, whatever its noise took from it. Open water that this ground holds
            // ({@link #heldByBanks}) stands no more than a low bank over it. A lake, a reservoir and a river by a bridge's deck are
            // not held and may stand higher: their bank rises as far as a lake's shore, by a deck in places as a ridge one column wide.
            if (wet != DRY && y < wet && bankGround(dem, x, z) >= wet - LAKE_SHORE) y = wet;
            // A speck of land in a lagoon filled with coarse blocks, as a pier or a boat, takes the fill's height, tens
            // of metres up, and stood as a stone pillar out of the sea: it lies just above the water instead. Karst
            // towers out of the sea, as in Ha Long Bay, are real pillars and stay. Towers are asked last: away from the
            // sea speck() answers at once, while asking them surveyed the detailed tiles under every far voxel inland.
            if (y > SEA + 1 && speck(dem, x, z, metres, voxel) && !towers.covers(x, z)) y = SEA + 1;
            // Low ground slopes down to the water beside it rather than standing over it in a wall.
            if (y > SEA) {
                // Never back under the lake it was raised to, for lower water farther off.
                int least = Math.max(held != DRY && y >= held ? held : DRY, wet != DRY && y >= wet ? wet : DRY);
                y = Math.max(least, bank(dem, x, z, y, voxel));
            }
            // Nor does it lie under the sea right beside it, or under a river at the sea's level.
            if (lakeLevels != null && voxel <= LAKE_VOXEL && y < SEA && bankGround(dem, x, z) >= SEA - BANK_RISE
                    && (!shoreless(memo, x, z, voxel) || besideSea(x, z)) && touchesSea(dem, memo, x, z, voxel)) y = SEA;
            // Sea cliffs break back from the water in ledges, coves and headlands rather than standing in a wall. Not below a river
            // over the sea right beside it, which would stand in the air again.
            if (y > SEA + 1 && voxel <= CLIFF_VOXEL) {
                seaCliff(dem, x, z, y, voxel, out);
                if (wet > SEA + 1 && y >= wet && out[0] < wet) {
                    out[0] = wet;
                    out[1] = DRY;
                }
                return;
            }
        }
        out[0] = y;
        out[1] = DRY;
    }

    /** Widest voxels whose sea cliffs are broken up; wider ones show a cliff a voxel or two across. */
    private static final int CLIFF_VOXEL = 8;
    /** Slope above which unbacked mountain cliff water is checked as a rock-wall shadow false positive (#254). */
    static final double CLIFF_SHADOW_STEEP = 0.7;
    /** Slope at or below which adjacent water counts as a genuine gentler water reach (river, lake, waterfall brink/plunge). */
    static final double GENTLE_WATER_STEEP = 0.55;
    private static final double[] CLIFF_PROBE_DISTANCES = {16.0, 32.0};

    /**
     * Pure physical classifier for steep mountain rock-wall shadow water (#254):
     * rejects non-glacial, non-falling, non-surveyed water on steep mountain faces
     * ({@code steep > 0.7}, {@code relief > MOUNTAINS}) only when it is neither backed by
     * {@link io.earthplatform.geography.globe.Drainage} nor continuously connected to a nearby
     * gentler water reach.
     */
    static boolean isSteepCliffShadow(double steep, double relief, boolean glacial, boolean fallingReach,
                                      boolean surveyedRiver, boolean drainageBacked, boolean nearbyGentleWater) {
        if (glacial || fallingReach || surveyedRiver || steep <= CLIFF_SHADOW_STEEP || relief <= MOUNTAINS) return false;
        return !drainageBacked && !nearbyGentleWater;
    }

    /** Whether a water column qualifies as coastal sea under the same rules in {@link #surveyed}, {@link #waterLevel}, and {@link #shore}. */
    private boolean isCoastalSea(GlobalElevation dem, int x, int z, double metres, double seaMask, double steep, int voxel, int surface) {
        return seaMask > 0.02 && surface <= SEA
                || surface <= SEA + 2 && joinsOpenSea(x, z)
                || surface <= SEA + TIDAL && townHarbour(x, z) && joinsOpenSea(x, z)
                || Math.abs(surface - SEA) <= TIDAL && besideSea(x, z)
                || surface <= SEA + 2 * TIDAL && seaWater(x, z, voxel)
                || surface > SEA + TIDAL && besideSea(x, z) && seaBeside(x, z, voxel) && seaGround(dem, x, z, metres, steep, voxel);
    }

    /** Shore v2's docks where they apply to a voxel, else null: they lie by rivers' maps, which wider voxels never read. */
    @Nullable private EarthDocks docks(int voxel) { return voxel <= RIVER_VOXEL && shoreV2(voxel) != null ? docks : null; }

    /**
     * The level of a column's water, in shore v2 no farther from the sea's than the way by water into a town's docks
     * allows ({@link EarthDocks#slack}). A lake with a level of its own is never asked.
     */
    private int docked(int x, int z, int voxel, int surface) {
        EarthDocks docks = surface == SEA ? null : docks(voxel);
        if (docks == null) return surface;
        int slack = askDocks(docks, x, z, surface > SEA ? DOCK_OVER : DOCK_UNDER);
        return slack >= Math.abs(surface - SEA) ? surface : surface > SEA ? SEA + slack : SEA - slack;
    }

    /** Whether shallow water at the sea's level is a harbour's: joined by water to the sea ({@link EarthDocks#joined}). */
    public boolean harbour(int x, int z) {
        EarthDocks docks = docks(1);
        return docks != null && askDocks(docks, x, z, DOCK_JOINED) != 0;
    }

    /** What {@link #askDocks} asks: the slack over and under the sea's level and beside the water, and whether it is joined to the sea. */
    private static final int DOCK_OVER = 0, DOCK_UNDER = 1, DOCK_BESIDE = 2, DOCK_JOINED = 3;

    /**
     * An answer of the docks. Where a server refused the land cover to tell by there are none, for now, as with
     * {@link #shadedSlope}: the older rules place the water, and it is made anew once the file has come.
     */
    private int askDocks(EarthDocks docks, int x, int z, int what) {
        int asOf = mapArrivals.getAsInt();
        try {
            return switch (what) {
                case DOCK_BESIDE -> docks.beside(x, z);
                case DOCK_JOINED -> docks.joined(x, z) ? 1 : 0;
                default -> docks.slack(x, z, what == DOCK_OVER);
            };
        } catch (RefusedDataException refused) {
            // Only worlds that hear of files that come can make their ground anew.
            if (coverSlopes == null || Thread.currentThread().isInterrupted()) throw refused;
            lacks(mapLacked.computeIfAbsent(asOf, then -> until(mapArrivals, then)));
            return what == DOCK_JOINED ? 0 : Integer.MAX_VALUE;
        }
    }

    /**
     * Whether the land cover of a place is known, if only as the open sea's, or its server refused it: then what is made by
     * it lacks it, and may not be kept without the test ({@link #lackMark}).
     */
    boolean coverKnown(int x, int z) {
        GeoPoint point = cover == null ? null : grid.tryGeographic(x + 0.5, z + 0.5);
        if (point == null) return true;
        int asOf = mapArrivals.getAsInt();
        try {
            cover.certainCode(point.latitude(), point.longitude(), 0);
            return true;
        } catch (RefusedDataException refused) {
            if (Thread.currentThread().isInterrupted()) throw refused;
            lacks(mapLacked.computeIfAbsent(asOf, then -> until(mapArrivals, then)));
            return false;
        }
    }

    /** What {@link EarthDocks} needs of this world. */
    EarthDocks.World dockWorld() {
        return new EarthDocks.World() {
            // Where a bridge was taken away there is water, and the way goes on under it.
            @Override public int cover(int x, int z) {
                int code = EarthGenerator.this.cover(x, z, 1);
                return bridges != null && code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA && letThrough(x, z, 1) ? WorldCoverSource.WATER : code;
            }
            @Override public boolean sea(int sx, int sz) { return seaSample(sx, sz); }
            @Override public int level(int x, int z) {
                if (EarthGenerator.this.cover(x, z, 1) == WorldCoverSource.NO_DATA || seaWater(x, z, 1)) return 0;
                int held = lakeLevel(coverMemo(), x, z, 1);
                return held != DRY ? EarthDocks.HELD + held - SEA : waterSurface(elevation(zoom(1), 1), x, z, 1) - SEA;
            }
            @Override public int ground(int x, int z) { return Mth.floor(0.5 + elevation(zoom(1), 1).metres(x, z)); }
            @Override public int deck(int x, int z) {
                CoverMemo memo = coverMemo();
                if (!bridgeDeck(memo, x, z, 1) || harborWall(x, z, 1)) return EarthDocks.NO_DECK;
                GlobalElevation dem = elevation(zoom(1), 1);
                // Not {@link #deckLevel}: its sum rounds otherwise, and released worlds have this one.
                int surface = bridged(dem, memo, x, z, 1);
                return surface == DRY || surface == SEA && causeway(0.5 + dem.metres(x, z)) ? EarthDocks.NO_DECK : surface - SEA;
            }
            @Override public boolean beside(int x, int z) { return besideSea(x, z); }
            @Override public long lackMark() { return EarthGenerator.this.lackMark(); }
            @Override public java.util.function.BooleanSupplier lackedSince(long mark) { return EarthGenerator.this.lackedSince(mark); }
            @Override public void known(int x0, int z0, int x1, int z1) {
                freshCover();
                for (int k = 0; k < 9; k++) {
                    GeoPoint point = grid.tryGeographic(x0 + (x1 - x0) * (k % 3) / 2.0, z0 + (z1 - z0) * (k / 3) / 2.0);
                    if (point != null) cover.certainCode(point.latitude(), point.longitude(), 0);
                }
            }
        };
    }

    /** Whether one of the water samples, {@value #WATER_CELL} / {@value #WATER_SAMPLES} blocks apart, is the sea. */
    private boolean seaSample(int sx, int sz) {
        int cx = Math.floorDiv(sx, WATER_SAMPLES), cz = Math.floorDiv(sz, WATER_SAMPLES), k = Math.floorMod(sz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx, WATER_SAMPLES);
        return open(cx, cz, k) || (seaOf(cx, cz)[k >> 6] >>> (k & 63) & 1) != 0;
    }

    /** Whether a column in hydrology v2 falls inside a detected sloping mountain-shadow reach (excluding glacial/falling reaches). */
    private boolean isShadowReachCandidate(double x, double z, boolean river, @Nullable boolean[] lakeFlags, int surface) {
        if (!hydrologyV2) return false;
        if (river) return inShadowReach(x, z, Double.NaN, surface - (SEA + 0.5));
        return lakeFlags != null && lakeFlags[2] && !lakeFlags[0] && !lakeFlags[1];
    }

    /**
     * Whether a river-map column, water only the surface water record maps and the land cover does not, is a
     * shadow on a hillside (#254): above the tide's reach, on a slope no stream is traced down and no level
     * water lies beside ({@link #shouldStripShadowReach}), with the ground falling away below it
     * ({@link #hillside}). The record takes the shadow of a mountain's face for water as the land cover does,
     * and such a column is land even where the sea's samples reach it: left to them, the sea climbed the foot
     * of the face in a strip that sloped up it and ended in a straight wall along the samples' edge.
     */
    private boolean hillsideRiver(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double metres, double[] sample) {
        // The hillside is read first: it is a few heights, and the other walks the ground all round the column.
        if (!hydrologyV2 || !(metres > TIDAL)) return false;
        if (leftShadow(x, z, voxel) && !(surveyedRivers && voxel <= RIVER_VOXEL && EstonianRivers.contains(grid, x + 0.5, z + 0.5, voxel))) return true;
        return physicalSlope(x, z, sample[0], sample[1]) > SHADOW_FLAT_GRAD
                && hillside(dem, x, z, metres, sample[0], sample[1])
                && shouldStripShadowReach(dem, memo, x, z, voxel, sample[0], sample[1]);
    }

    /**
     * Whether a water column in hydrology v2 is a shadow on a slope rather than water: in a detected
     * mountain-shadow reach ({@link #isShadowReachCandidate}), or a lake's with nothing to hold it level, no
     * surveyed reach beside it and no level but its own ground's ({@link #lakeSurface}), on a hillside
     * ({@link #hillside}); and in either case on a slope no stream is traced down and no level water lies
     * beside ({@link #shouldStripShadowReach}). Unheld water took its ground's height column by column, so on
     * a hillside it lay as a pond whose surface sloped tens of blocks from one end to the other.
     */
    private boolean slopeShadow(GlobalElevation dem, CoverMemo memo, int x, int z, double px, double pz, int voxel, boolean river,
                                @Nullable boolean[] lakeFlags, int surface, double metres, double[] sample) {
        boolean reach = isShadowReachCandidate(px, pz, river, lakeFlags, surface);
        boolean unheld = hydrologyV2 && lakeFlags != null && lakeFlags[3] && !lakeFlags[0] && !lakeFlags[1];
        if (!reach && !unheld) return false;
        if (!reach && !hillside(dem, x, z, metres, sample[0], sample[1])) return false;
        return shouldStripShadowReach(dem, memo, x, z, voxel, sample[0], sample[1]);
    }

    /** Metres down a slope from a column at which {@link #hillside} reads the ground: the first two must fall away, the rest must not rise again. */
    static final double[] HILLSIDE_REACH = {24, 48, 96, 144};

    private boolean hillside(GlobalElevation dem, int x, int z, double metres, double gx, double gz) {
        double slope = Math.hypot(gx, gz);
        if (slope == 0) return false;
        double metresPerBlock = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        if (!(metresPerBlock > 0) || !Double.isFinite(metresPerBlock)) metresPerBlock = 1;
        double[] below = new double[HILLSIDE_REACH.length];
        for (int k = 0; k < below.length; k++) {
            double blocks = HILLSIDE_REACH[k] / metresPerBlock;
            below[k] = dem.metres(x + 0.5 - gx / slope * blocks, z + 0.5 - gz / slope * blocks);
        }
        return hillside(metres, below);
    }

    /**
     * Whether ground lies on an open hillside, where no water stands: {@code below} is the ground's height at
     * each of {@link #HILLSIDE_REACH}'s distances straight down the slope from a column at height {@code here}.
     * Over the first two the ground keeps falling at more than the flattest slope water is stripped on
     * ({@link #SHADOW_FLAT_GRAD}), and farther out it does not rise more than a {@link #DROP} again: ground that
     * does is the far wall of a gorge or a hollow, which holds a river or a tarn, as the gorges under Victoria
     * Falls do. Below a slope that runs down to the sea, a rise beyond is an islet or the far shore, and no wall.
     */
    static boolean hillside(double here, double[] below) {
        double lowest = here;
        for (int k = 0; k < below.length; k++) {
            if (k < 2 ? below[k] > here - SHADOW_FLAT_GRAD * HILLSIDE_REACH[k] : lowest > TIDAL && below[k] > lowest + DROP) return false;
            lowest = Math.min(lowest, below[k]);
        }
        return true;
    }

    /** Physical surface slope (metres of vertical rise per physical ground metre), matching {@link #waterSlope}. */
    private double physicalSlope(int x, int z, double gx, double gz) {
        double blockSlope = Math.hypot(gx, gz);
        double mpb = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        return mpb > 0.0 && Double.isFinite(mpb) ? blockSlope / mpb : blockSlope;
    }

    /**
     * Whether water inside a detected sloping mountain-shadow reach should be stripped to dry rock.
     * Checking {@link #physicalSlope} and {@link #hasNearbyFlatWater} against {@link #SHADOW_FLAT_GRAD}
     * protects flat cirque tarns, valley banks, and connected flat reaches consistently at ALL LODs
     * ({@code voxel = 1..128}) without touching {@link io.earthplatform.geography.globe.Drainage} above
     * {@link #RIVER_VOXEL} (matching {@link #cliffShadowWater}'s far-LOD contract).
     */
    private boolean shouldStripShadowReach(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel,
                                           double gx, double gz) {
        if (physicalSlope(x, z, gx, gz) <= SHADOW_FLAT_GRAD) return false;
        if (relief(x, z) <= MOUNTAINS) return false;
        // The rest walks the ground round the column, and a column is asked more than once: for its own water, for
        // the shore of the land beside it and for the level of the water round it. The answer is the column's own,
        // {@code gx} and {@code gz} being its own slope, so it is worked out once.
        if (memo == null) return stripShadowReach(dem, null, x, z, voxel, gx, gz);
        long key = ((quick() ? 1L << 58 : 0) | (long) (x & 0x7FFFFFF) << 31 | (long) (z & 0x7FFFFFF) << 4
                | Integer.numberOfTrailingZeros(voxel) & 15) ^ arrivalMark();
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.stripKeys[slot] == key && memo.stripTiles[slot] == dem) return memo.strips[slot];
        long mark = lackMark();
        boolean strip = stripShadowReach(dem, memo, x, z, voxel, gx, gz);
        if (lackMark() != mark) return strip;
        memo.stripKeys[slot] = key;
        memo.stripTiles[slot] = dem;
        memo.strips[slot] = strip;
        return strip;
    }

    private boolean stripShadowReach(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double gx, double gz) {
        if (surveyedRivers && voxel <= RIVER_VOXEL && EstonianRivers.contains(grid, x + 0.5, z + 0.5, voxel)) return false;
        if (hasNearbyFlatWater(dem, memo, x, z, voxel, gx, gz)) return false;
        if (rivers != null && voxel <= RIVER_VOXEL) {
            GeoPoint p = warpedCoverPoint(x, z, voxel);
            if (p != null && rivers.drained(p.latitude(), p.longitude())) return false;
        }
        return true;
    }

    /**
     * Resolves a water column's surface level in {@link #hydrologyV2}, applying the same shadow and coastal-sea
     * decision sequence as {@link #surveyed} so {@link #surveyed}, {@link #waterLevel}, and {@link #shore} share
     * one consistent classification. Returns {@link #DRY} when stripped as shadow (or when {@code classifySea}
     * is false and the column is coastal sea), or {@link #SEA} when {@code classifySea} is true and the column
     * is coastal sea.
     */
    private int resolveWaterSurfaceV2(GlobalElevation dem, CoverMemo memo, int sx, int sz, double px, double pz,
                                      int voxel, double metres, double[] sample, double steep, boolean classifySea) {
        return resolveWaterSurfaceV2(dem, memo, sx, sz, px, pz, voxel, metres, sample, steep, classifySea, true);
    }

    /** As above; {@code banked} false leaves out what the ground beside the column holds ({@link #heldByBanks}). */
    private int resolveWaterSurfaceV2(GlobalElevation dem, CoverMemo memo, int sx, int sz, double px, double pz,
                                      int voxel, double metres, double[] sample, double steep, boolean classifySea, boolean banked) {
        boolean river = rivers != null && rawCover(memo, sx, sz, voxel) == RIVER;
        int held = river ? DRY : lakeLevel(memo, sx, sz, voxel);
        if (held != DRY) return held;
        if (!river && (shadedSlope(sx, sz, voxel) || metres > TIDAL && onMountainside(sx, sz) && mountainsideLand(dem, memo, sx, sz, voxel)))
            return farLagoon(sx, sz, voxel, Mth.floor(SEA + 0.5 + metres)) ? SEA : DRY;
        if (river && hillsideRiver(dem, memo, sx, sz, voxel, metres, sample)) return DRY;
        boolean[] lakeFlags = river ? null : new boolean[5];
        int surface = river ? riverSurface(px, pz) : lakeSurface(dem, px, pz, voxel, lakeFlags);
        boolean isGlacial = lakeFlags != null && lakeFlags[0];
        boolean isFalling = lakeFlags != null && lakeFlags[1];
        boolean shadow = !isGlacial && steep > 0.7 && SEA + 0.5 + metres - surface > 4 && relief(sx, sz) > MOUNTAINS;
        if (!shadow && river && relief(sx, sz) > MOUNTAINS && crest(sx, sz)) shadow = true;
        if (!shadow && steep > CLIFF_SHADOW_STEEP) {
            shadow = cliffShadowWater(dem, memo, sx, sz, voxel, sample[0], sample[1], steep, isGlacial, isFalling);
        }
        if (!shadow && isCoastalSea(dem, sx, sz, metres, sample[2], steep, voxel, surface)) {
            return classifySea ? SEA : DRY;
        }
        if (!river && farLagoon(sx, sz, voxel, surface)) return SEA;
        if (shadow) return DRY;
        if (surface != SEA && (surface = docked(sx, sz, voxel, surface)) == SEA) return classifySea ? SEA : DRY;
        if (slopeShadow(dem, memo, sx, sz, px, pz, voxel, river, lakeFlags, surface, metres, sample)) return DRY;
        return banked && (lakeFlags == null || !lakeFlags[4]) ? heldByBanks(dem, memo, sx, sz, voxel, surface) : surface;
    }

    private boolean cliffShadowWater(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel,
                                     double gx, double gz, double steep, boolean glacial, boolean fallingReach) {
        double rel = relief(x, z);
        if (glacial || fallingReach || steep <= CLIFF_SHADOW_STEEP || rel <= MOUNTAINS) {
            return isSteepCliffShadow(steep, rel, glacial, fallingReach, false, false, false);
        }
        boolean surveyed = surveyedRivers && voxel <= RIVER_VOXEL && EstonianRivers.contains(grid, x + 0.5, z + 0.5, voxel);
        if (surveyed) return isSteepCliffShadow(steep, rel, glacial, fallingReach, true, false, false);
        // Probe cheap connected local water BEFORE touching RiverMap/Drainage, and never call rivers.drained()
        // above RIVER_VOXEL where far-LOD workers do not prefetch rivers. LoneWater does so at levels 4 and 5, once the
        // ground under the water allows it: nothing was fetched ahead there, so the worker traces the rivers it asks for on demand.
        boolean nearbyGentle = hasNearbyGentleWater(dem, memo, x, z, voxel, gx, gz);
        if (nearbyGentle) return isSteepCliffShadow(steep, rel, glacial, fallingReach, false, false, true);
        boolean drainageBacked = false;
        if (rivers != null && voxel <= RIVER_VOXEL) {
            GeoPoint point = warpedCoverPoint(x, z, voxel);
            drainageBacked = point != null && rivers.drained(point.latitude(), point.longitude());
        }
        return isSteepCliffShadow(steep, rel, glacial, fallingReach, false, drainageBacked, false);
    }

    boolean cliffShadowWaterAt(int level, int x, int z, boolean glacial, boolean fallingReach) {
        int voxel = 1 << level;
        GlobalElevation dem = elevation(zoom(Math.max(1, level)), voxel);
        double[] sample = new double[3];
        dem.sample(x + 0.5, z + 0.5, sample);
        double steep = Math.min(2.5, Math.sqrt(sample[0] * sample[0] + sample[1] * sample[1]));
        return cliffShadowWater(dem, coverMemo(), x, z, voxel, sample[0], sample[1], steep, glacial, fallingReach);
    }

    private boolean hasNearbyGentleWater(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double gx, double gz) {
        double norm = Math.hypot(gx, gz);
        double ux = norm > 1e-6 ? gx / norm : 1.0;
        double uz = norm > 1e-6 ? gz / norm : 0.0;
        double[] dx = {ux, -ux, -uz, uz};
        double[] dz = {uz, -uz, ux, -ux};
        double scale = Math.max(1.0, voxel / 8.0);
        double[] probe = new double[3];
        for (int d = 0; d < 4; d++) {
            double prevR = 0.0;
            for (double dist : CLIFF_PROBE_DISTANCES) {
                double r = dist * scale;
                double midR = 0.5 * (prevR + r);
                int mx = Mth.floor(x + dx[d] * midR), mz = Mth.floor(z + dz[d] * midR);
                if (!isWorldCoverWater(memo, mx, mz, voxel)) break;
                int px = Mth.floor(x + dx[d] * r), pz = Mth.floor(z + dz[d] * r);
                if (!isWorldCoverWater(memo, px, pz, voxel)) break;
                dem.sample(px + 0.5, pz + 0.5, probe);
                if (Math.hypot(probe[0], probe[1]) <= GENTLE_WATER_STEEP) return true;
                prevR = r;
            }
        }
        return false;
    }

    private static final double INV_SQRT2 = 1.0 / Math.sqrt(2.0);
    /** Maximum physical ground reach (metres) probed along each ray in {@link #hasNearbyFlatWater}. */
    private static final double FLAT_PROBE_METRES = 32.0;
    /** Physical ground interval (metres) between DEM slope probes along each ray in {@link #hasNearbyFlatWater}. */
    private static final double FLAT_PROBE_SLOPE_STEP_METRES = 4.0;
    /** Upper block-radius cap for {@link #hasNearbyFlatWater} (keeps 32 m exact up to 82.8° N on Mercator grids). */
    private static final double FLAT_PROBE_MAX_BLOCKS = 256.0;

    private boolean isConnectedWater(CoverMemo memo, int px, int pz, int voxel) {
        return voxel <= RIVER_VOXEL
                ? cover(memo, px, pz, voxel) == WorldCoverSource.WATER
                : isWorldCoverWater(memo, px, pz, voxel);
    }

    @FunctionalInterface
    interface GridColumnPredicate {
        boolean test(int x, int z);
    }

    /**
     * Pure 8-direction exact 2D grid DDA (Amanatides &amp; Woo) from column centre {@code (x + 0.5, z + 0.5)}
     * with exact corner ties ({@code tMaxX == tMaxZ}) and exact half-open {@code [tEnter, tExit)} radial ownership.
     * Uses a mathematically equivalent DEM-first two-pass pre-filter per ray: Pass 1 walks the exact DDA calling
     * only {@code isFlat} whenever a column owns a {@code demStepBlocks} multiple ({@code nextDemR < tExit}) or
     * the ray endpoint ({@code tExit > maxBlocks}), stopping at the first flat probe (skipping all {@code isWater}
     * lookups when no probed column on the ray is flat); Pass 2 verifies continuous water connectivity along the
     * exact same DDA steps up to and including that first flat column (rejecting any dry column or exact
     * corner-tie dry wall where both flanking orthogonal columns are dry).
     */
    static boolean hasNearbyFlatWater(int x, int z, double gx, double gz, double maxBlocks, double demStepBlocks,
                                      GridColumnPredicate isWater, GridColumnPredicate isFlat) {
        if (!(demStepBlocks > 0.0) || !Double.isFinite(demStepBlocks)) {
            throw new IllegalArgumentException("demStepBlocks must be positive and finite: " + demStepBlocks);
        }
        double norm = Math.hypot(gx, gz);
        double ux = norm > 1e-6 ? gx / norm : 1.0;
        double uz = norm > 1e-6 ? gz / norm : 0.0;
        double d1x = (ux - uz) * INV_SQRT2, d1z = (uz + ux) * INV_SQRT2;
        double d2x = (ux + uz) * INV_SQRT2, d2z = (uz - ux) * INV_SQRT2;
        double[] dx = {ux, -ux, -uz, uz, d1x, -d1x, d2x, -d2x};
        double[] dz = {uz, -uz, ux, -ux, d1z, -d1z, d2z, -d2z};
        for (int d = 0; d < 8; d++) {
            double dirX = dx[d], dirZ = dz[d];
            int stepX = dirX > 0.0 ? 1 : (dirX < 0.0 ? -1 : 0);
            int stepZ = dirZ > 0.0 ? 1 : (dirZ < 0.0 ? -1 : 0);
            double tDeltaX = stepX != 0 ? 1.0 / Math.abs(dirX) : Double.POSITIVE_INFINITY;
            double tDeltaZ = stepZ != 0 ? 1.0 / Math.abs(dirZ) : Double.POSITIVE_INFINITY;

            // Pass 1 (DEM-only pre-filter): locate the first flat DEM probe along this ray without calling isWater.
            int stepsX = 0, stepsZ = 0;
            double tMaxX = stepX != 0 ? 0.5 * tDeltaX : Double.POSITIVE_INFINITY;
            double tMaxZ = stepZ != 0 ? 0.5 * tDeltaZ : Double.POSITIVE_INFINITY;
            int px = x, pz = z;
            int demSteps = 1;
            double nextDemR = demStepBlocks;
            int step = 0;
            int flatStep = -1;
            while (Math.min(tMaxX, tMaxZ) <= maxBlocks) {
                if (tMaxX == tMaxZ) {
                    px += stepX;
                    pz += stepZ;
                    tMaxX = (++stepsX + 0.5) * tDeltaX;
                    tMaxZ = (++stepsZ + 0.5) * tDeltaZ;
                } else if (tMaxX < tMaxZ) {
                    px += stepX;
                    tMaxX = (++stepsX + 0.5) * tDeltaX;
                } else {
                    pz += stepZ;
                    tMaxZ = (++stepsZ + 0.5) * tDeltaZ;
                }
                step++;
                double tExit = Math.min(tMaxX, tMaxZ);
                boolean endpoint = tExit > maxBlocks;
                if (nextDemR < tExit || endpoint) {
                    if (isFlat.test(px, pz)) {
                        flatStep = step;
                        break;
                    }
                    while (nextDemR < tExit) nextDemR = ++demSteps * demStepBlocks;
                }
            }
            if (flatStep < 0) continue;

            // Pass 2 (exact cover continuity): re-walk the exact DDA steps 0..flatStep-1 verifying continuous water.
            stepsX = 0;
            stepsZ = 0;
            tMaxX = stepX != 0 ? 0.5 * tDeltaX : Double.POSITIVE_INFINITY;
            tMaxZ = stepZ != 0 ? 0.5 * tDeltaZ : Double.POSITIVE_INFINITY;
            px = x;
            pz = z;
            boolean continuous = true;
            for (int i = 0; i < flatStep; i++) {
                if (tMaxX == tMaxZ) {
                    int nx = px + stepX, nz = pz + stepZ;
                    if (!isWater.test(nx, pz) && !isWater.test(px, nz)) {
                        continuous = false;
                        break;
                    }
                    px = nx;
                    pz = nz;
                    tMaxX = (++stepsX + 0.5) * tDeltaX;
                    tMaxZ = (++stepsZ + 0.5) * tDeltaZ;
                } else if (tMaxX < tMaxZ) {
                    px += stepX;
                    tMaxX = (++stepsX + 0.5) * tDeltaX;
                } else {
                    pz += stepZ;
                    tMaxZ = (++stepsZ + 0.5) * tDeltaZ;
                }
                if (!isWater.test(px, pz)) {
                    continuous = false;
                    break;
                }
            }
            if (continuous) return true;
        }
        return false;
    }

    /**
     * LOD-invariant 8-direction exact 2D grid DDA (Amanatides &amp; Woo) from column centre {@code (x + 0.5, z + 0.5)}
     * for continuously connected flat water ({@link #physicalSlope} {@code <= SHADOW_FLAT_GRAD}, {@link #levelWith} the column) within
     * {@value #FLAT_PROBE_METRES} physical metres, capped at {@value #FLAT_PROBE_MAX_BLOCKS} blocks so 32 m stays
     * exact up to 82.8° N without bounding-box blowup near the poles. Visits every traversed column with exact
     * corner ties ({@code tMaxX == tMaxZ}) and exact half-open {@code [tEnter, tExit)} radial ownership while
     * sampling DEM slope every {@value #FLAT_PROBE_SLOPE_STEP_METRES} physical metres and at the ray endpoint.
     * Uses {@link #cover} at near LOD ({@code voxel <= RIVER_VOXEL}) so narrow {@code RIVER}-only streams are
     * followed, and {@link #isWorldCoverWater} above {@link #RIVER_VOXEL} so far-LOD workers never touch
     * {@link RiverMap}, {@link SurfaceWaterSource}, or {@link io.earthplatform.geography.globe.Drainage}.
     */
    private boolean hasNearbyFlatWater(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double gx, double gz) {
        double mpb = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        double invMpb = mpb > 0.0 && Double.isFinite(mpb) ? 1.0 / mpb : 1.0;
        double maxBlocks = Math.min(FLAT_PROBE_METRES * invMpb, FLAT_PROBE_MAX_BLOCKS);
        double demStepBlocks = Math.max(1.0, FLAT_PROBE_SLOPE_STEP_METRES * invMpb);
        double[] probe = new double[3];
        double here = dem.metres(x + 0.5, z + 0.5);
        long quick = memo != null && quick() ? 1L << 58 : 0;
        return hasNearbyFlatWater(x, z, gx, gz, maxBlocks, demStepBlocks,
                (px, pz) -> isConnectedWater(memo, px, pz, voxel),
                (px, pz) -> {
                    // Columns side by side walk over the same ground, each column of it read some sixty times:
                    // its height and whether it lies level are kept.
                    if (memo == null) {
                        double metres = dem.sample(px + 0.5, pz + 0.5, probe);
                        return physicalSlope(px, pz, probe[0], probe[1]) <= SHADOW_FLAT_GRAD && levelWith(metres, here);
                    }
                    long key = quick | (long) (px & 0x7FFFFFF) << 31 | (long) (pz & 0x7FFFFFF) << 4;
                    int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
                    if (memo.flatKeys[slot] != key || memo.flatTiles[slot] != dem) {
                        double metres = dem.sample(px + 0.5, pz + 0.5, probe);
                        memo.flatKeys[slot] = key;
                        memo.flatTiles[slot] = dem;
                        memo.flatMetres[slot] = metres;
                        memo.flats[slot] = physicalSlope(px, pz, probe[0], probe[1]) <= SHADOW_FLAT_GRAD;
                    }
                    return memo.flats[slot] && levelWith(memo.flatMetres[slot], here);
                });
    }

    /**
     * Whether level ground under water, at {@code metres}, can be the same water as a sloping column's at
     * {@code here}: within a {@link #DROP} of it, as a reach joins water only within a drop. Level water
     * farther below or above is other water, and kept the columns in line with it up a mountain's foot
     * as streaks of water sloping up from the sea.
     */
    static boolean levelWith(double metres, double here) { return !(Math.abs(metres - here) > DROP); }

    /** Least rise of a cliff's face per block back from the sea; blocks a cove may cut in or a headland stand out; blocks within which the whole face climbs. */
    private static final double CLIFF_SLOPE = 1.5, CLIFF_COVE = 7, CLIFF_REACH = 36;
    /** Farthest, in blocks, a cliff's face reaches back from the sea: past it the face stands above any ground. */
    private static final int CLIFF_MARGIN = (int) CLIFF_REACH + (int) CLIFF_COVE + 5;
    /** Metres up to which land by the sea is a cliff's foot, as a beach or a shore platform is. */
    private static final double CLIFF_FOOT = 3;
    /** Points across a tile of the distance to the sea, and the fewest blocks between them. */
    private static final int CLIFF_TILE = 32, CLIFF_SPACING = 4;
    /**
     * Blocks a tile reads round itself: as far as a sharpened cliff's foot and top may lie from a column, and as far
     * as the land behind its top is looked over.
     */
    private static final int CLIFF_LOOK = 96;
    /** Metres a cliff's flat top must stand at least, and at most, to be sharpened. */
    private static final double SHARP_LOW = 20, SHARP_HIGH = 150;
    /** Steepest rise per run of a cliff's flat top, as the chalk downs dipping to the sea behind Dover. */
    private static final double SHARP_FLAT = 0.5;
    /** The planes of a cliff tile: blocks to a foot, whether that foot is the sea, how sharp, and its top's metres. */
    private static final int CLIFF_FOOT_D = 0, CLIFF_WET = 1, CLIFF_SHARP = 2, CLIFF_TOP = 3, CLIFF_PLANES = 4;

    /**
     * A land column's ground by the sea, cut back to a sea cliff's face. The land cover draws the
     * coast and the survey the ground, and where the survey climbs out of the sea a little
     * offshore, as along Morocco's Rif coast, or a real cliff stands at the water, the ground rose
     * from the sea in one sheer wall along the coast's smooth line, the same height all along. Now
     * the face climbs from the water's edge at a slope that wanders from broken and stepped to near
     * sheer, in ledges a few blocks high, and its foot wanders in and out in coves and headlands.
     * Only ground steeper than the face is cut: beaches and gentle shores keep their ground, and a
     * cliff taller than the face climbs in {@value #CLIFF_REACH} blocks takes a steeper face.
     * <p>
     * A sheer cliff under a flat top, as the white cliffs of Dover, the Seven Sisters or the Twelve
     * Apostles, the survey blurs into a smooth ramp forty-odd blocks wide; such a ramp is first
     * sharpened back into a sheer face ({@link #sharpen}).
     */
    private void seaCliff(GlobalElevation dem, int x, int z, int y, int voxel, int[] out) {
        out[0] = y;
        out[1] = DRY;
        double[] cliff = new double[CLIFF_PLANES];
        if (!cliffAt(dem, x, z, voxel, cliff)) return;
        if (cliff[CLIFF_SHARP] > 0 && y < SEA + cliff[CLIFF_TOP]) out[0] = y = sharpen(dem, x, z, y, cliff[CLIFF_SHARP], cliff[CLIFF_TOP]);
        if (y <= SEA + 1) return;
        boolean wet = cliff[CLIFF_WET] >= 0.5;
        double d = cliff[CLIFF_FOOT_D];
        // A face over a low shore climbs from the shore's height, so the shore itself keeps its ground.
        double foot = wet ? 0 : CLIFF_FOOT, rise = y - SEA - foot;
        // Past this the face stands above the ground whatever its slope and the cove do.
        if (d >= rise / CLIFF_SLOPE + CLIFF_COVE) return;
        double slope = Math.max(CLIFF_SLOPE + 2.5 * (1 + relief.getValue(x / 83.0 + 17.3, z / 83.0 - 4.1)), rise / CLIFF_REACH);
        if (d >= rise / slope + CLIFF_COVE) return;
        double cove = CLIFF_COVE * (0.75 * crags.getValue(x / 31.0 - 8.7, z / 31.0 + 3.1) + 0.25 * crags.getValue(x / 9.0 + 2.9, z / 9.0 - 6.3));
        // Coves and headlands only on ground steep as a cliff: low shores keep their line.
        double steepness = Mth.clamp((rise / (d + 1) - CLIFF_SLOPE) / 2, 0, 1);
        double face = slope * (d + steepness * cove);
        if (face >= rise) return;
        // Ledges: each step of the face climbs mostly in its last part, with a shelf before it.
        double ledge = 4 + 2.5 * (1 + relief.getValue(x / 47.0 - 31.9, z / 47.0 + 12.7));
        double steps = face / ledge, fraction = steps - Math.floor(steps);
        if (face > 0) face = ledge * (Math.floor(steps) + fraction * fraction * fraction);
        int top = Mth.floor(SEA + foot + face);
        if (!wet) out[0] = Math.min(y, Math.max(top, Mth.floor(SEA + foot)));
        else if (top < SEA) {
            // A cove: the sea comes in over a shallow floor.
            out[0] = Math.max(top, SEA - 3);
            out[1] = SEA;
        } else out[0] = Math.min(y, top);
    }

    /**
     * A blurred cliff's ground, sharpened: the ramp's lower part cut to the shore and its upper part raised to the
     * brink, along a face that wanders back and forth across the ramp, in bays and buttresses tens of blocks across
     * and flutes a few across, read from the survey a little aside of the column. The brink follows the land behind
     * it, the highest ground a few tens of blocks uphill, so the face dips with the valleys that reach the sea and
     * dies out with them; raised to the flat top's height all along, it stood in level-topped blocks. Its edge
     * rounds over in the last few blocks.
     */
    private int sharpen(GlobalElevation dem, int x, int z, int y, double sharp, double top) {
        double wx = x + 0.5 + 9 * warpX.getValue(x / 43.0 + 11.7, z / 43.0 - 5.3) + 2.5 * crags.getValue(x / 7.0 + 5.1, z / 7.0 - 2.3);
        double wz = z + 0.5 + 9 * warpZ.getValue(x / 43.0 + 11.7, z / 43.0 - 5.3) + 2.5 * crags.getValue(x / 7.0 - 9.4, z / 7.0 + 1.7);
        double here = dem.metres(wx, wz), t = here / top, edge = 0.45 + 0.1 * relief.getValue(x / 24.0 - 3.3, z / 24.0 + 7.9);
        double up = Mth.clamp((t - edge) / 0.04 + 0.5, 0, 1);
        double target;
        if (up > 0) {
            double gx = dem.metres(wx + 4, wz) - dem.metres(wx - 4, wz), gz = dem.metres(wx, wz + 4) - dem.metres(wx, wz - 4);
            double g = Math.sqrt(gx * gx + gz * gz), brink = here;
            if (g > 1e-6) for (int k = 1; k <= 4; k++) brink = Math.max(brink, dem.metres(wx + gx / g * 10 * k, wz + gz / g * 10 * k));
            double back = 1 - Mth.clamp((t - edge) / 0.2, 0, 1);
            double high = SEA + 0.5 + Math.min(brink, top) - 3 * back * back;
            target = up * Math.max(y, high) + (1 - up) * Math.min(y, SEA + 2);
        } else target = Math.min(y, SEA + 2);
        return Mth.floor(y + (target - y) * sharp + 0.5);
    }

    private record CliffTile(int x, int z, int voxel, int asOf) {}
    private final RotatingCache<CliffTile, Shared<float[]>> cliffTiles = new RotatingCache<>(4096);
    private final ConcurrentHashMap<CliffTile, CompletableFuture<Shared<float[]>>> cliffTileInFlight = new ConcurrentHashMap<>();

    /**
     * A column's cliff, blended from a tile of points a voxel or {@value #CLIFF_SPACING} blocks
     * apart: the blocks to the nearest foot, up to about {@value #CLIFF_MARGIN}, and the other
     * planes. Each tile reads the sea and the ground once at every point over it and a margin
     * round it and spreads them across the points, which every column on it then shares:
     * searching rings round each column took many times as long on the Cliffs of Moher, and
     * missed inlets a few blocks across, so the face stood in spikes.
     */
    private boolean cliffAt(GlobalElevation dem, int x, int z, int voxel, double[] out) {
        int spacing = Math.max(CLIFF_SPACING, voxel);
        double gx = (x + 0.5) / spacing - 0.5, gz = (z + 0.5) / spacing - 0.5;
        int ix = Mth.floor(gx), iz = Mth.floor(gz);
        double tx = gx - ix, tz = gz - iz;
        // A tile holds one point more each way, so the blend never leaves it.
        float[] tile = cliffTile(dem, Math.floorDiv(ix, CLIFF_TILE), Math.floorDiv(iz, CLIFF_TILE), voxel);
        if (tile == NO_CLIFF) return false;
        int w = CLIFF_TILE + 1;
        for (int p = 0; p < CLIFF_PLANES; p++) {
            int k = p * w * w + Math.floorMod(iz, CLIFF_TILE) * w + Math.floorMod(ix, CLIFF_TILE);
            out[p] = Mth.lerp(tz, Mth.lerp(tx, tile[k], tile[k + 1]), Mth.lerp(tx, tile[k + w], tile[k + w + 1]));
        }
        return true;
    }

    /** A tile with no sea over it or its margin, so no cliff. */
    private static final float[] NO_CLIFF = new float[0];

    /**
     * A tile's planes. A cliff's foot is the sea, or land at most {@value #CLIFF_FOOT} m up near
     * it, as a beach or a shore platform. A blurred cliff is a ramp from a foot to a flat top of
     * {@value #SHARP_LOW} to {@value #SHARP_HIGH} m, a short way from both, with no higher ground
     * close behind: so the chalk downs' cliffs, and not mountainsides, as Big Sur's or Amalfi's,
     * nor tall slopes, as Slieve League's, nor any ground without such a top, as the Rif's.
     */
    private float[] cliffTile(GlobalElevation dem, int tx, int tz, int voxel) {
        CliffTile key = new CliffTile(tx, tz, voxel, floorArrivals());
        return shared(cliffTiles, cliffTileInFlight, key, () -> computeCliffTile(dem, tx, tz, voxel)).value;
    }

    private float[] computeCliffTile(GlobalElevation dem, int tx, int tz, int voxel) {
        int spacing = Math.max(CLIFF_SPACING, voxel);
        int margin = (CLIFF_LOOK + spacing - 1) / spacing, n = CLIFF_TILE + 1 + 2 * margin;
        int ox = tx * CLIFF_TILE - margin, oz = tz * CLIFF_TILE - margin;
        double[] sample = new double[3];
        // Most tiles lie inland: a look at every fourth point finds no sea, and spares reading the rest.
        boolean coast = false;
        for (int j = 0; j < n && !coast; j += 4) for (int i = 0; i < n && !coast; i += 4)
            coast = sea(dem, (ox + i + 0.5) * spacing, (oz + j + 0.5) * spacing, voxel, sample, true);
        if (!coast) return NO_CLIFF;
        float far = 4f * CLIFF_LOOK;
        float[] sea = new float[n * n], foot = new float[n * n], wet = new float[n * n], plateau = new float[n * n], top = new float[n * n];
        float[] metres = new float[n * n];
        boolean[] water = new boolean[n * n];
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            double px = (ox + i + 0.5) * spacing, pz = (oz + j + 0.5) * spacing;
            int at = j * n + i;
            water[at] = sea(dem, px, pz, voxel, sample, true);
            metres[at] = (float) dem.metres(px, pz);
            sea[at] = water[at] ? 0 : far;
        }
        float side = spacing, corner = (float) (spacing * Math.sqrt(2));
        sweep(sea, null, n, side, corner);
        // Low land is a foot only near the sea: a pit on a clifftop at sea level, as on the Cliffs of Moher's, is not.
        for (int at = 0; at < n * n; at++) {
            foot[at] = water[at] || metres[at] <= CLIFF_FOOT && sea[at] < CLIFF_MARGIN ? 0 : far;
            wet[at] = water[at] ? 1 : 0;
        }
        sweep(foot, wet, n, side, corner);
        // Flat tops: gentle over a couple of points each way, carrying their height. Blocks span fewer metres the
        // farther a place lies from the home's latitude, so slopes and distances are reckoned in metres.
        double across = grid.groundMetresPerBlock((tx + 0.5) * CLIFF_TILE * spacing, (tz + 0.5) * CLIFF_TILE * spacing), run = 2.0 * spacing * across;
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int at = j * n + i;
            boolean flat = false;
            if (i > 0 && i < n - 1 && j > 0 && j < n - 1 && !water[at] && metres[at] > SHARP_LOW) {
                double dx = (metres[at + 1] - metres[at - 1]) / run, dz = (metres[at + n] - metres[at - n]) / run;
                flat = dx * dx + dz * dz < SHARP_FLAT * SHARP_FLAT;
            }
            plateau[at] = flat ? 0 : far;
            top[at] = flat ? metres[at] : 0;
        }
        sweep(plateau, top, n, side, corner);
        // The highest ground within the look each way, by rows then columns.
        int r = margin;
        float[] rows = new float[n * n];
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            float m = Float.NEGATIVE_INFINITY;
            for (int k = Math.max(0, i - r); k <= Math.min(n - 1, i + r); k++) m = Math.max(m, metres[j * n + k]);
            rows[j * n + i] = m;
        }
        int w = CLIFF_TILE + 1;
        float[] tile = new float[CLIFF_PLANES * w * w];
        for (int j = 0; j < w; j++) for (int i = 0; i < w; i++) {
            int at = (j + margin) * n + i + margin, k = j * w + i;
            float m = Float.NEGATIVE_INFINITY;
            for (int q = j; q <= j + 2 * margin; q++) m = Math.max(m, rows[q * n + i + margin]);
            double t = top[at], path = (foot[at] + plateau[at]) * across;
            double sharp = water[at] ? 0 : Mth.clamp((0.6 * t + 20 - path) / 10, 0, 1)
                    * Mth.clamp((t - SHARP_LOW) / 10, 0, 1) * Mth.clamp((SHARP_HIGH - t) / 30, 0, 1)
                    * Mth.clamp((1.9 - m / Math.max(1, t)) / 0.3, 0, 1);
            tile[CLIFF_FOOT_D * w * w + k] = foot[at];
            tile[CLIFF_WET * w * w + k] = wet[at];
            tile[CLIFF_SHARP * w * w + k] = (float) sharp;
            tile[CLIFF_TOP * w * w + k] = (float) t;
        }
        return tile;
    }

    /**
     * Distances spread from the zeros of {@code grid} by two sweeps of the eight neighbours' steps, within a twelfth of
     * the straight distance; each point takes {@code carry}, if any, from its nearest zero.
     */
    private static void sweep(float[] grid, @Nullable float[] carry, int n, float side, float corner) {
        for (int pass = 0; pass < 2; pass++) {
            int step = pass == 0 ? 1 : -1;
            for (int j = pass == 0 ? 0 : n - 1; j >= 0 && j < n; j += step) for (int i = pass == 0 ? 0 : n - 1; i >= 0 && i < n; i += step) {
                int at = j * n + i, back = j - step;
                spread(grid, carry, at, i - step >= 0 && i - step < n ? at - step : -1, side);
                if (back < 0 || back >= n) continue;
                spread(grid, carry, at, back * n + i, side);
                if (i - 1 >= 0) spread(grid, carry, at, back * n + i - 1, corner);
                if (i + 1 < n) spread(grid, carry, at, back * n + i + 1, corner);
            }
        }
    }

    private static void spread(float[] grid, @Nullable float[] carry, int at, int from, float step) {
        if (from >= 0 && grid[from] + step < grid[at]) {
            grid[at] = grid[from] + step;
            if (carry != null) carry[at] = carry[from];
        }
    }

    /**
     * Whether a point is the sea: its land cover's sea, unless that lies on the steep ground of a
     * cliff's shadow, as {@link #surveyed} keeps it land. Taken as sea, the Cliffs of Moher's
     * shadowed slopes were cut down to the water for a hundred blocks back.
     *
     * @param v1 whether to read shore v1's waterline in every world: cliffs do, as {@link #sharpen} turns on
     *           the foot's exact distance and shore v2's smoother line took the edge off their faces
     */
    boolean sea(GlobalElevation dem, double x, double z, int voxel, double[] sample, boolean v1) {
        int code = coastCover(x, z, voxel, v1);
        if (code == WorldCoverSource.NO_DATA) return unmappedSea(dem, x, z, sample);
        if (code != WorldCoverSource.WATER) return false;
        int bx = Mth.floor(x), bz = Mth.floor(z);
        double metres = dem.sample(bx + 0.5, bz + 0.5, sample);
        // Water about the sea's level that joins the open sea is the sea, though its cell's samples miss it, as across
        // the Strait of Dover.
        if (!seaWater(x, z, voxel) && !(metres <= 2 * TIDAL && joinsOpenSea(bx, bz))) return false;
        return sample[2] > 0.5 || seaGround(dem, bx, bz, metres, Math.min(2.5, Math.sqrt(sample[0] * sample[0] + sample[1] * sample[1])), voxel, v1);
    }

    /** The cover of a point, with shore v1's waterline in a world on v2 too if asked. */
    private int coastCover(double x, double z, int voxel, boolean v1) {
        if (!v1 || shoreV2(voxel) == null) return cover(x, z, voxel);
        // The cover memo holds v2's answers, but a cell of one kind of land with no water near is the same in both.
        int ix = (int) x, iz = (int) z, kind = ix == x && iz == z ? cellCover(coverMemo(), ix, iz, voxel) : CELL_WET;
        return kind >= 0 ? kind : water(coverAt(x, z, voxel, null));
    }

    /**
     * Whether the survey under water the sea joins may be the sea's floor rather than real ground
     * above it: gentle, or flat blocks of coarse data ({@link #coarse}), or a steep step with the
     * sea's gentle floor on either side of it. A cliff's shadow mapped as water lies on a steep
     * slope with land above it, and stays out of the sea. Where the survey climbs out of the sea
     * offshore, as along Morocco's Rif coast, its steps a block or two across read as steep as a
     * cliff, and stood as stone walls thirty blocks high a hundred metres out to sea.
     */
    private boolean seaGround(GlobalElevation dem, int x, int z, double metres, double steep, int voxel) {
        return seaGround(dem, x, z, metres, steep, voxel, false);
    }

    private boolean seaGround(GlobalElevation dem, int x, int z, double metres, double steep, int voxel, boolean v1) {
        if (steep <= 0.7 || coarse(dem, x + 0.5, z + 0.5, metres, Math.max(24, 3.0 * voxel))) return true;
        double[] sample = new double[3];
        for (int step = 1; step <= 2; step++) {
            double r = step * Math.max(4, voxel);
            for (int k = 0; k < 4; k++) {
                if (gentleSea(dem, x + RING_X[k] * r, z + RING_Z[k] * r, voxel, sample, v1)
                        && gentleSea(dem, x - RING_X[k] * r, z - RING_Z[k] * r, voxel, sample, v1)) return true;
            }
        }
        return false;
    }

    /**
     * Whether a point the land cover has no data for is the open sea. WorldCover leaves the open sea
     * without files, but it also stops at 60 degrees south: all of Antarctica reads as no data, and
     * taken for the sea there, every column within a cliff's reach of the "coast", which is all of
     * it, was cut down to the water, so Vinson's summit stood as an icy cove at sea level under the
     * far terrain's 4,900 m ice. Unmapped ground is the sea only where the survey has it at or under
     * sea level, or its samples read mostly sea.
     */
    private static boolean unmappedSea(GlobalElevation dem, double x, double z, double[] sample) {
        return dem.sample(Math.floor(x) + 0.5, Math.floor(z) + 0.5, sample) <= 0 || sample[2] > 0.5;
    }

    /** Whether a point is open sea, or water the sea's samples reach on a gentle survey. */
    private boolean gentleSea(GlobalElevation dem, double x, double z, int voxel, double[] sample, boolean v1) {
        int code = coastCover(x, z, voxel, v1);
        if (code == WorldCoverSource.NO_DATA) return unmappedSea(dem, x, z, sample);
        if (code != WorldCoverSource.WATER || !seaWater(x, z, voxel)) return false;
        dem.sample(Math.floor(x) + 0.5, Math.floor(z) + 0.5, sample);
        return sample[0] * sample[0] + sample[1] * sample[1] <= 0.49;
    }

    /** Whether the sea lies a step or two from a column, as open sea or as water the sea's samples reach ({@link #seaWater}). */
    private boolean seaBeside(int x, int z, int voxel) {
        for (int step = 1; step <= 2; step++) {
            double r = step * Math.max(4, voxel);
            for (int k = 0; k < 8; k += 2) {
                double px = x + RING_X[k] * r, pz = z + RING_Z[k] * r;
                int code = cover(px, pz, voxel);
                if (code == WorldCoverSource.NO_DATA || code == WorldCoverSource.WATER && seaWater(px, pz, voxel)) return true;
            }
        }
        return false;
    }

    /** Widest bridge deck, in blocks, cleared back to the water under it, and finest probe step in blocks. */
    static final int BRIDGE_SPAN = 64, BRIDGE_STEP = 4;
    private static final double SQRT2 = Math.sqrt(2.0);

    @FunctionalInterface interface CoverProbe { int cover(int x, int z); }
    @FunctionalInterface interface LevelProbe { int level(int x, int z); }

    /** Whether a column's land cover may belong to a bridge deck over water. */
    private boolean bridgeDeck(CoverMemo memo, int x, int z, int voxel) {
        int code = cover(memo, x, z, voxel);
        if (code == WorldCoverSource.BUILT_UP) return true;
        return code == WorldCoverSource.BARE && nearBuiltUp(memo, x, z, voxel);
    }

    /** Whether built-up land cover lies within three probe steps of a bare column, keeping open bare ground cheap. */
    private boolean nearBuiltUp(CoverMemo memo, int x, int z, int voxel) {
        int step = Math.max(BRIDGE_STEP, voxel), sx = snap(x, step), sz = snap(z, step);
        if (cover(memo, sx, sz, voxel) == WorldCoverSource.BUILT_UP) return true;
        for (int s = 1; s <= 3; s++) {
            int d = s * step;
            if (cover(memo, sx + d, sz, voxel) == WorldCoverSource.BUILT_UP
                    || cover(memo, sx - d, sz, voxel) == WorldCoverSource.BUILT_UP
                    || cover(memo, sx, sz + d, voxel) == WorldCoverSource.BUILT_UP
                    || cover(memo, sx, sz - d, voxel) == WorldCoverSource.BUILT_UP) return true;
        }
        return false;
    }

    /**
     * Surface of the water a bridge-deck column spans, or {@link #DRY}. Land cover maps a bridge's
     * deck as built-up (sometimes with bare-ground concrete or median pixels), which stood across
     * rivers and bays as a solid land bridge from bank to bank in both near and far terrain. A deck
     * column that has water on opposite sides within {@value #BRIDGE_SPAN} blocks total across
     * built-up or bare cover (including at least one built-up column, so natural bare sandbars stay
     * dry), along a row, a column or a diagonal, the two level within a block, is that water. A dam
     * has its water higher on one side than the other, and stands; a built-up island or landmass
     * wider than {@value #BRIDGE_SPAN} blocks stays dry from edge to edge.
     */
    private int bridged(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        return bridged(x, z, voxel,
                (px, pz) -> cover(memo, px, pz, voxel),
                (px, pz) -> waterLevel(dem, memo, px, pz, voxel));
    }

    /** As above, or {@link #DRY} where the deck's ground, so many metres up, is a {@link #causeway} and stays. */
    private int deckLevel(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double metres) {
        int surface = bridged(dem, memo, x, z, voxel);
        return surface == SEA && causeway(SEA + 0.5 + metres - surface) ? DRY : surface;
    }

    /** As {@link #deckLevel}, and for the crumbs of a cleared deck the water round them ({@link #crumb}). Under a deck of the map the river has its own level and bed. */
    private int clearedDeck(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double metres) {
        int surface = deckLevel(dem, memo, x, z, voxel, metres);
        return surface != DRY || bridges != null && underDeck(x, z, voxel) ? surface : crumb(dem, memo, x, z, voxel);
    }

    /** Blocks of ground that the largest crumb of a cleared deck covers ({@link #crumb}). */
    private static final int CRUMB = 24;
    /** What {@link #deck} says of a column with no deck that is cleared: water, land that never was one, or deck that stands. */
    private static final int NO_LAND = Integer.MIN_VALUE + 1, NO_DECK = Integer.MIN_VALUE + 2, STANDS = Integer.MIN_VALUE + 3;

    /**
     * Surface of the water round a crumb of a cleared deck, or {@link #DRY}, in worlds with shore v2. The rays of {@link #bridged}
     * miss a column here and there, and specks of one or a few stood in open water. A crumb is deck alone, no more than
     * {@value #CRUMB} blocks of it that hang together, with cleared deck beside it. It is judged whole: each of its columns goes, or none.
     * Far voxels bigger than that show larger pieces, and keep them.
     */
    private int crumb(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        EarthShoreV2 coast = shoreV2(voxel);
        GeoPoint here = coast == null || voxel * voxel > CRUMB ? null : grid.tryGeographic(x + 0.5, z + 0.5);
        // In the midst of a town, where most built-up columns are, there is no water to stand in.
        if (here == null || coast.oneSided(cover, here.latitude(), here.longitude(), coverOverview(x, z, voxel))) return DRY;
        int most = CRUMB / (voxel * voxel), count = 1, surface = DRY;
        int[] xs = new int[most + 1], zs = new int[most + 1];
        xs[0] = x;
        zs[0] = z;
        for (int k = 0; k < count; k++) for (int b = -1; b <= 1; b++) next: for (int a = -1; a <= 1; a++) {
            int px = xs[k] + a * voxel, pz = zs[k] + b * voxel;
            for (int n = 0; n < count; n++) if (xs[n] == px && zs[n] == pz) continue next;
            int deck = deck(dem, memo, px, pz, voxel);
            if (deck == NO_DECK) return DRY;
            if (deck == STANDS) {
                if (count == most) return DRY;
                xs[count] = px;
                zs[count++] = pz;
            } else if (deck != NO_LAND) surface = surface == DRY ? deck : Math.min(surface, deck);
        }
        return surface;
    }

    /** The surface of the water a column's deck is cleared to by {@link #bridged}, or {@link #NO_LAND}, {@link #NO_DECK} or {@link #STANDS}. */
    private int deck(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        if (memo.crumbKeys == null) {
            memo.crumbs = new int[COVER_MEMO_SIZE];
            Arrays.fill(memo.crumbKeys = new long[COVER_MEMO_SIZE], -1L);
        }
        long key = coverKey(x, z, voxel);
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.crumbKeys[slot] == key) return memo.crumbs[slot];
        long mark = lackMark();
        int code = cover(memo, x, z, voxel), deck;
        if (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA || bridges != null && underDeck(x, z, voxel)) deck = NO_LAND;
        else if (!bridgeDeck(memo, x, z, voxel) || harborWall(x, z, voxel)) deck = NO_DECK;
        else {
            deck = bridged(dem, memo, x, z, voxel);
            if (deck == DRY || deck == SEA && causeway(SEA + 0.5 + dem.sample(x + 0.5, z + 0.5, new double[3]) - deck)) deck = STANDS;
        }
        if (lackMark() != mark) return deck;
        memo.crumbKeys[slot] = key;
        memo.crumbs[slot] = deck;
        return deck;
    }

    /**
     * The water under a bridge the map has here, and its bed, or false: the lowest of the water that lies straight along the
     * deck's own ground in eight directions, or else that of the nearest. However wide the crossing and whatever its decks are
     * mapped as, unlike {@link #bridged}. A puddle the land cover has on the bank, metres up, does not reach out over the river
     * so. Both are what the columns beside it have, whatever made them sea, lagoon, lake or river, with nearer beds counting
     * more: worked out anew under the deck, a river's at the sea's level was the sea's, and showed as a line from bank to bank.
     */
    private boolean underBridge(GlobalElevation dem, int x, int z, int voxel, int[] out) {
        if (!underDeck(x, z, voxel)) return false;
        int stride = Math.max(BRIDGE_STEP, voxel), most = (int) (BridgeWater.FARTHEST / grid.groundMetresPerBlock(x, z)) + stride;
        int lowest = DRY, nearest = DRY, walking = 0xFF, found = 0;
        int[] levels = new int[8], at = new int[2];
        double[] sample = new double[3], weights = new double[8], beds = new double[8];
        for (int r = stride; r <= most && (walking != 0 || lowest == DRY && nearest == DRY); r += stride) for (int k = 0; k < 8; k++) {
            boolean walks = (walking >>> k & 1) != 0;
            if (!walks && nearest != DRY) continue;
            int sx = Mth.floor(x + RING_X[k] * r + 0.5), sz = Mth.floor(z + RING_Z[k] * r + 0.5);
            at[1] = DRY;
            if (openWater(sx, sz, voxel)) surveyed(dem, sx, sz, dem.sample(sx + 0.5, sz + 0.5, sample), sample, voxel, at, false);
            if (at[1] != DRY) {
                if (nearest == DRY) nearest = at[1];
                if (walks && (lowest == DRY || at[1] < lowest)) lowest = at[1];
                if (found < 8) {
                    levels[found] = at[1];
                    beds[found] = at[0];
                    weights[found++] = 1.0 / ((double) r * r);
                }
            }
            if (at[1] != DRY || walks && !underDeck(sx, sz, voxel)) walking &= ~(1 << k);
        }
        int surface = lowest != DRY ? lowest : nearest;
        if (surface == DRY) return false;
        double sum = 0, bed = 0;
        for (int k = 0; k < found; k++) if (levels[k] == surface) {
            sum += weights[k];
            bed += weights[k] * beds[k];
        }
        out[0] = Math.min(surface - 1, (int) Math.round(bed / sum));
        out[1] = surface;
        return true;
    }

    /** Whether the land cover has something other than water at a column where the map's bridges have water under them. */
    private boolean underDeck(int x, int z, int voxel) { return letThrough(x, z, voxel) && !openWater(x, z, voxel); }

    /**
     * Whether the map's bridges and causeways have water at a point: at the very pixel {@link #coverAt} reads for it. Read at
     * another, points along a deck's edge were neither water nor let through, and the beds round them rose to a shore that is not there.
     */
    private boolean letThrough(double x, double z, int voxel) {
        if (!bridgesNear(Mth.floor(x), Mth.floor(z), voxel)) return false;
        double metresPerBlock = grid.groundMetresPerBlock(x, z);
        int overview = overview(metresPerBlock, voxel);
        // Nearly no column is near one, and the warp is what takes the time.
        GeoPoint here = grid.tryGeographic(x + 0.5, z + 0.5);
        if (here != null && !bridges.mayOpen(here.latitude(), here.longitude(), overview)) return false;
        GeoPoint at = coverPixel(x, z, voxel, metresPerBlock, overview);
        return at != null && bridges.opens(at.latitude(), at.longitude(), overview);
    }

    /** A place in the very pixel {@link #coverAt} reads for a point, or null off the world. */
    @Nullable private GeoPoint coverPixel(double x, double z, int voxel, double metresPerBlock, int overview) {
        GeoPoint at = grid.tryGeographic(warpCoverX(x, z, voxel, metresPerBlock) + 0.5, warpCoverZ(x, z, voxel, metresPerBlock) + 0.5);
        if (at == null) return null;
        EarthShoreV2 coast = shoreV2(voxel);
        if (coast != null && !coast.oneSided(cover, at.latitude(), at.longitude(), overview)) {
            double[] pixel = coastPixel(coast, x + 0.5, z + 0.5, overview, cover.code(at.latitude(), at.longitude(), overview));
            if (pixel != null) return new GeoPoint(pixel[0], pixel[1]);
        }
        return at;
    }

    /** Blocks over the sea that the top of a breakwater or harbour wall stands. */
    static final int HARBOR_WALL = 2;

    /** Whether a column is a breakwater's, a harbour wall's or a pier's ({@link HarborWalls}): bare stone of one height. */
    private boolean harborWall(int x, int z, int voxel) {
        if (walls == null || shoreV2(voxel) == null || !near(wallCells, x, z, voxel, HarborWalls.LAST_OVERVIEW, walls::mayHold)) return false;
        double metresPerBlock = grid.groundMetresPerBlock(x, z);
        int overview = overview(metresPerBlock, voxel);
        if (overview > HarborWalls.LAST_OVERVIEW) return false;
        GeoPoint at = coverPixel(x, z, voxel, metresPerBlock, overview);
        return at != null && walls.holds(at.latitude(), at.longitude(), overview);
    }

    /**
     * Whether water at a place stands at the sea's level, by the rules {@link #surveyed} has for cubes, but for the docks', which
     * ask for walls themselves. The Caspian, lakes and polders have levels of their own. The ground is the cubes' own at every
     * level: coarser tiles had walls in the Caspian at Baku. Whether the water runs on to the open sea may turn on a file far
     * off: what is made of this is dropped with all else that is kept of the land cover once one has come ({@link #forget}).
     */
    boolean seaLevelAt(double latitude, double longitude) {
        freshCover();
        int[] at = block(latitude, longitude);
        int x = at[0], z = at[1], asOf = mapArrivals.getAsInt();
        // What a refused file beside it would change is made anew once it comes.
        for (int k = 0; k < 9; k++) if (coverWater(Math.floorDiv(x, WATER_CELL) + k % 3 - 1, Math.floorDiv(z, WATER_CELL) + k / 3 - 1).length > 2 * NO_SEA.length) lacksMap(asOf);
        GlobalElevation dem = elevation(zoom(1), 1);
        double[] sample = new double[3];
        double metres = dem.sample(x + 0.5, z + 0.5, sample), steep = Math.min(2.5, Math.sqrt(sample[0] * sample[0] + sample[1] * sample[1]));
        if (sample[2] > 0.5 || offshore(x, z, metres, 1)) return true;
        if (seaWater(x, z, 1) && seaGround(dem, x, z, metres, steep, 1)) return true;
        int held = lakeLevel(coverMemo(), x, z, 1);
        if (held != DRY) return held == SEA;
        int surface = lakeSurface(dem, x, z, 1);
        return surface == SEA || isCoastalSea(dem, x, z, metres, sample[2], steep, 1, surface);
    }

    /** By cells of {@link #near}, whether a harbour wall may lie in one. */
    private final HydroCache<Byte> wallCells = new HydroCache<>(1 << 14, age);

    /** By cells of {@link #bridgesNear}, whether the map's bridges may have water in one, for voxels of a size: 0 or 1. */
    private final HydroCache<Byte> bridgeCells = new HydroCache<>(1 << 14, age);

    /**
     * Whether the map's bridges and causeways may have water at a column or some pixels from it. Nearly nowhere, and the shore
     * rays ask it for column after column: so once for a cell of eight voxels or more, with nothing projected for a column.
     */
    private boolean bridgesNear(int x, int z, int voxel) { return near(bridgeCells, x, z, voxel, BridgeWater.LAST_OVERVIEW, bridges::mayOpen); }

    /** Whether something the map or the land cover has as far as the {@code coarsest} overview may lie in a box of the globe, or some pixels from it. */
    @FunctionalInterface private interface InBox { boolean any(double south, double west, double north, double east, int overview); }

    private boolean near(HydroCache<Byte> cells, int x, int z, int voxel, int coarsest, InBox what) {
        int level = Integer.numberOfTrailingZeros(voxel), shift = Math.max(7, level + 3), cx = x >> shift, cz = z >> shift;
        long key = (long) level << 58 | (cx & 0x1FFFFFFFL) << 29 | cz & 0x1FFFFFFFL;
        Byte known = cells.get(key);
        if (known != null) return known != 0;
        int made = age();
        long mark = lackMark();
        boolean near = within(cx << shift, cz << shift, 1 << shift, voxel, coarsest, what);
        if (lackMark() == mark) cells.put(key, (byte) (near ? 1 : 0), made);
        return near;
    }

    private boolean within(int x, int z, int width, int voxel, int coarsest, InBox what) {
        double south = 90, north = -90, west = 180, east = -180;
        int first = coarsest + 1, last = 0;
        for (int j = 0; j <= 2; j++) for (int i = 0; i <= 2; i++) {
            int overview = overview(grid.groundMetresPerBlock(x + i * width / 2, z + j * width / 2), voxel);
            first = Math.min(first, overview);
            last = Math.max(last, overview);
        }
        if (first > coarsest) return false;
        for (int j = 0; j <= 2; j++) for (int i = 0; i <= 2; i++) {
            GeoPoint at = grid.tryGeographic(x + i * width / 2.0, z + j * width / 2.0);
            if (at == null) return true;
            south = Math.min(south, at.latitude());
            north = Math.max(north, at.latitude());
            west = Math.min(west, at.longitude());
            east = Math.max(east, at.longitude());
        }
        // Across the 180th meridian, or round a pole, each column is looked at by itself.
        if (east - west > 90) return true;
        // Some room, as a cell's edges are not straight in every projection.
        double up = (north - south) / 8, over = (east - west) / 8;
        for (int overview = first; overview <= Math.min(last, coarsest); overview++)
            if (what.any(south - up, west - over, north + up, east + over, overview)) return true;
        return false;
    }

    static int bridged(int x, int z, int voxel, CoverProbe cover, LevelProbe water) {
        int start = cover.cover(x, z);
        if (start != WorldCoverSource.BUILT_UP && start != WorldCoverSource.BARE) return DRY;
        boolean startBuilt = start == WorldCoverSource.BUILT_UP;
        int stride = Math.max(BRIDGE_STEP, voxel);
        for (int k = 0; k < 4; k++) {
            int dx = RING_STEP_X[k] * stride, dz = RING_STEP_Z[k] * stride;
            int maxSteps = Math.max(2, k < 2 ? BRIDGE_SPAN / stride : (int) Math.round(BRIDGE_SPAN / (stride * SQRT2)));
            long a = waterAcross(x, z, -dx, -dz, maxSteps - 1, cover);
            if (a == 0L) continue;
            int stepsA = (int) ((a >>> 32) & 0xFFFF);
            long b = waterAcross(x, z, dx, dz, maxSteps - stepsA, cover);
            if (b == 0L) continue;
            boolean built = startBuilt || (a >>> 48) != 0 || (b >>> 48) != 0;
            if (!built) continue;
            // Classify water only after both first-water endpoints and a built-up deck are known.
            int stepsB = (int) ((b >>> 32) & 0xFFFF);
            int levelA = water.level(x - stepsA * dx, z - stepsA * dz);
            if (levelA == DRY) continue;
            int levelB = water.level(x + stepsB * dx, z + stepsB * dz);
            if (levelB != DRY && Math.abs(levelA - levelB) <= 1) return Math.min(levelA, levelB);
        }
        return DRY;
    }

    /**
     * Whether a deck column whose ground stands this many blocks over the water it spans is a causeway: an embankment
     * of fill, as Florida's lagoon causeways and the Overseas Highway's, which the bare-ground surveys read a metre or
     * three over the water and which is land. A bridge's deck reads at the water in a bare-ground survey, where the
     * deck is taken out, or well over it in one that keeps it, and goes; cleared together, the fill of the NASA
     * Causeway went too but for its grassy verges, left as a broken line of islets in the Indian River. Only over
     * the sea and its lagoons: along rivers the same heights are quays and the ramps up to bridges, which stood
     * out into the river as ragged stubs.
     */
    static boolean causeway(double aboveWater) { return aboveWater >= CAUSEWAY_LOW && aboveWater < CAUSEWAY_HIGH; }

    static final double CAUSEWAY_LOW = 1.5, CAUSEWAY_HIGH = 4;

    /** Unit voxel steps along a row, a column and the two diagonals. */
    private static final int[] RING_STEP_X = {1, 0, 1, 1}, RING_STEP_Z = {0, 1, 1, -1};

    /**
     * First water or no-data cover reached past built-up or bare deck cover, packed as
     * {@code (sawBuiltUp << 48) | (steps << 32)}, or {@code 0L} if no endpoint is found.
     * Stop at that first endpoint even when its later water-level classification is dry.
     */
    private static long waterAcross(int x, int z, int dx, int dz, int steps, CoverProbe cover) {
        boolean built = false;
        for (int i = 1; i <= steps; i++) {
            int px = x + i * dx, pz = z + i * dz, code = cover.cover(px, pz);
            if (code == WorldCoverSource.BUILT_UP) { built = true; continue; }
            if (code == WorldCoverSource.BARE) continue;
            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) return 0L;
            return (built ? 1L << 48 : 0L) | (long) i << 32;
        }
        return 0L;
    }

    /** Surface of the water a column's land cover maps, or {@link #DRY} where it maps none. */
    private int waterLevel(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        int code = cover(memo, x, z, voxel);
        if (code == WorldCoverSource.NO_DATA) return SEA;
        if (code != WorldCoverSource.WATER) return DRY;
        if (!hydrologyV2) {
            if (seaWater(x, z, voxel)) return SEA;
            int surface = waterSurface(dem, x, z, voxel);
            if (surface > SEA && surface <= SEA + 2 && joinsOpenSea(x, z)) return SEA;
            if (Math.abs(surface - SEA) <= TIDAL && besideSea(x, z)) return SEA;
            return surface;
        }
        // What holds single columns by a low bank is left out: a bridge's two sides are to read alike.
        return mappedWater(dem, memo, x, z, voxel, new double[3], false);
    }

    /** Surface of a column the land cover maps as water, the sea's too, as {@link #surveyed} has it, or {@link #DRY} where that is land. */
    private int mappedWater(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double[] sample, boolean banked) {
        double metres = dem.sample(x + 0.5, z + 0.5, sample);
        double steep = Math.min(2.5, Math.sqrt(sample[0] * sample[0] + sample[1] * sample[1]));
        if (rivers != null && rawCover(memo, x, z, voxel) == RIVER && hillsideRiver(dem, memo, x, z, voxel, metres, sample)) return DRY;
        if (seaWater(x, z, voxel) && seaGround(dem, x, z, metres, steep, voxel)) return SEA;
        return resolveWaterSurfaceV2(dem, memo, x, z, x, z, voxel, metres, sample, steep, true, banked);
    }

    int waterLevelAt(int level, int x, int z) {
        int voxel = 1 << level;
        return waterLevel(elevation(zoom(Math.max(1, level)), voxel), coverMemo(), x, z, voxel);
    }

    /** Ring radii, in voxels, for how far a low bank is from its water; the wider ones only for {@link #CANOPY_BANK}'s. */
    private static final int[] BANK_RINGS = {1, 2, 3, 4, 6, 8, 11, 15, 20, 27, 36, 48, 64, 80};
    private static final int LOW_RINGS = 8;
    /** Rise of a low bank per block across, and the heights over its water up to which ground eases fully, and at all. */
    private static final double BANK_SLOPE = 0.5;
    private static final int LOW_BANK = 6, HIGH_BANK = 14;
    /** Blocks a forest's canopy stands over its ground in the surface surveys, which a forested bank eases down further. */
    private static final int CANOPY_BANK = 24;

    /**
     * A land column's height eased down toward the water just beside it. The elevation tiles blur a
     * low shore's few metres out to the water's edge, and the water is level, so low coasts, lagoons
     * and river banks stood over their water in sheer walls of four to eight blocks, as all round
     * Florida's Lake Worth Lagoon, where real shores are beaches and low banks. Ground up to
     * {@value #LOW_BANK} blocks over the water nearest it now climbs from the water's edge by one
     * block in two; higher ground eases less, and from {@value #HIGH_BANK} up, as a cliff, not at
     * all. Mountain country, where water lies in steep valleys, keeps its shores as they are.
     *
     * <p>Outside the few countries with bare-earth surveys the elevation is a surface model, which
     * reads a forest's canopy as its ground, so a forested bank stands a canopy's height over the
     * water beside it. Along the Amazon's rivers that was a grey wall of 12 to 26 blocks between the
     * water and the trees for hundreds of kilometres, near and far alike, where the real banks are a
     * few metres high. Forested ground eases from {@value #CANOPY_BANK} blocks higher up, so such
     * banks slope from the water up to the forest instead. Where the survey is bare earth a
     * forested bank has no canopy's step to lose, and only a real bluff that high in level country
     * slopes the same way.
     */
    private int bank(GlobalElevation dem, int x, int z, int y, int voxel) {
        int cx = Math.floorDiv(x, WATER_CELL), cz = Math.floorDiv(z, WATER_CELL);
        // High ground in a cell the land cover maps no water in leads down to no water, and voxels this wide
        // take no river's: known without surveying the cell, which the far levels did for every cell some
        // hundred kilometres round.
        boolean wide = voxel > RIVER_VOXEL;
        if (wide && y > SEA + HIGH_BANK && (y > SEA + HIGH_BANK + CANOPY_BANK || !forested(x, z, voxel)) && dry(cx, cz)) return y;
        WaterCell cell = waterCell(cx, cz);
        if (cell.relief > MOUNTAINS) return y;
        int lowest = lowestWater(cell, x, z, y, HIGH_BANK, voxel), canopy = 0;
        // Only ground standing a low bank's height over its water or more can take the forest's: the land cover is
        // read round every column that might, and no other.
        if ((lowest == DRY || y - lowest >= LOW_BANK) && forested(x, z, voxel)) {
            canopy = CANOPY_BANK;
            lowest = lowestWater(cell, x, z, y, HIGH_BANK + canopy, voxel);
        }
        int low = LOW_BANK + canopy, high = HIGH_BANK + canopy;
        if (lowest == DRY || y - lowest >= high) return y;
        int rings = canopy > 0 ? BANK_RINGS.length : LOW_RINGS;
        for (int i = 0; i < rings; i++) {
            double radius = (double) BANK_RINGS[i] * voxel;
            if (lowest + radius * BANK_SLOPE >= y) return y;
            // The first water found on the ring sets the level: reading every one's costs more than it changes.
            int level = DRY, k = 0;
            // A forest's rings keep to a lattice coarser the wider they are, so that the columns round about share
            // their land cover reads: every forest column on a water cell's ground now looks for its water.
            // Each point is read a little outside its ring, never inside it, so water at the ring's reach is not missed;
            // the search between the rings below then finds how far it is.
            int lattice = canopy == 0 ? 1 : Math.max(voxel, Math.min(BANK_LATTICE, Integer.highestOneBit((int) radius / 3 + 1)));
            double reach = lattice == 1 ? radius : radius + 0.5 * lattice;
            for (; k < 8 && level == DRY; k++) {
                int px = snap(x + (int) Math.round(RING_X[k] * reach), lattice), pz = snap(z + (int) Math.round(RING_Z[k] * reach), lattice);
                int code = cover(px, pz, voxel);
                if (code != WorldCoverSource.NO_DATA && code != WorldCoverSource.WATER) continue;
                boolean sea = code == WorldCoverSource.NO_DATA || seaWater(px, pz, voxel);
                int held = sea ? DRY : lakeLevel(coverMemo(), px, pz, voxel), water = sea ? SEA : held != DRY ? held : waterSurface(dem, px, pz, voxel);
                if (held == DRY && water > SEA && water <= SEA + 2 && joinsOpenSea(px, pz)) water = SEA;
                if (held == DRY) water = docked(px, pz, voxel, water);
                if (water < y) level = water;
            }
            if (level == DRY) continue;
            // The wide rings lie far apart: the water's edge is found between the last two, or the forest's bank rose
            // in steps of up to eight blocks, a ring's width apart.
            if (canopy > 0 && i > 0) {
                double inside = (double) BANK_RINGS[i - 1] * voxel, dx = RING_X[k - 1], dz = RING_Z[k - 1];
                radius = reach;
                for (int step = 0; step < 3 && radius - inside > voxel; step++) {
                    double middle = (inside + radius) / 2;
                    int code = cover(x + (int) Math.round(dx * middle), z + (int) Math.round(dz * middle), voxel);
                    if (code == WorldCoverSource.NO_DATA || code == WorldCoverSource.WATER) radius = middle; else inside = middle;
                }
            }
            int rise = y - level;
            double ease = Mth.clamp((double) (high - rise) / (high - low), 0, 1);
            int cap = level + Mth.floor(radius * BANK_SLOPE);
            return cap >= y ? y : y - (int) Math.round((y - cap) * ease);
        }
        return y;
    }

    /** The lowest water a bank as high as {@code high} could lead down to: the sea, or a cell's lakes and rivers, or {@link #DRY}. */
    private int lowestWater(WaterCell cell, int x, int z, int y, int high, int voxel) {
        int lowest = y <= SEA + high ? SEA : cell.samples > 0 ? Mth.floor(SEA + 0.5 + cell.level) - BANK : DRY;
        return lowest == DRY ? riverBank(x, z, voxel) : lowest;
    }

    /** Blocks round a column within which forest raises its survey: about a pixel of the coarsest surface surveys. */
    private static final int CANOPY_REACH = 24;

    /**
     * Whether a column's survey may read a forest's canopy: forest or mangroves there or a pixel or so
     * round it. Clearings and grass a few pixels across among the trees read high too, the survey
     * being blurred over them, and taken alone they stood as pillars on a bank eased round them.
     */
    private boolean forested(int x, int z, int voxel) {
        if (treeCover(cover(x, z, voxel))) return true;
        int r = Math.max(CANOPY_REACH, voxel), g = Math.max(voxel, BANK_LATTICE), sx = snap(x, g), sz = snap(z, g);
        return treeCover(cover(sx + r, sz, voxel)) || treeCover(cover(sx - r, sz, voxel))
                || treeCover(cover(sx, sz + r, voxel)) || treeCover(cover(sx, sz - r, voxel));
    }

    /** Blocks apart of the lattice the wider land cover reads round a bank keep to. */
    private static final int BANK_LATTICE = 8;

    private static int snap(int v, int lattice) { return lattice == 1 ? v : Math.floorDiv(v + (lattice >> 1), lattice) * lattice; }

    private static boolean treeCover(int code) { return code == WorldCoverSource.TREE_COVER || code == WorldCoverSource.MANGROVES; }

    /** Whether a dry column is a speck of land on {@link #coarse} ground with the sea on most sides. */
    private boolean speck(GlobalElevation dem, int x, int z, double metres, int voxel) {
        // A cell the land cover maps no water in has no sea samples: its survey is not needed to know.
        if (dry(Math.floorDiv(x, WATER_CELL), Math.floorDiv(z, WATER_CELL))) return false;
        if (waterCell(Math.floorDiv(x, WATER_CELL), Math.floorDiv(z, WATER_CELL)).sea == NO_SEA) return false;
        double r = Math.max(16, 2.0 * voxel);
        int sea = 0;
        for (int k = 0; k < 8; k++) {
            double px = x + RING_X[k] * r, pz = z + RING_Z[k] * r;
            int code = cover(px, pz, voxel);
            if (code == WorldCoverSource.NO_DATA || code == WorldCoverSource.WATER && seaWater(px, pz, voxel)) sea++;
        }
        return sea >= 5 && coarse(dem, x + 0.5, z + 0.5, metres, Math.max(24, 3.0 * voxel));
    }

    /**
     * Top seabed block of a sea column. Where the detail tiles hold no depths they read the sea
     * as exactly 0 m, filled from the coarse bathymetry, or as a few tenths of a metre either side
     * of it, which left those spots a block deep: estuaries and coasts were a patchwork of shallows
     * and deeps a few survey pixels across. The bed takes the deeper of the detail and the coarse
     * bathymetry, which is smooth, never above 0 m, and close to the detail wherever the detail
     * holds real depths, as in the North Sea. Where both are shallow, as in estuaries the coarse
     * bathymetry counts as land, it shelves down from the shore as a lake's bed does, to at most
     * {@value #LAGOON_DEPTH} blocks.
     */
    private int seabed(int x, int z, double metres, int voxel) {
        return seabed(x, z, metres, voxel, false);
    }

    private int seabed(int x, int z, double metres, int voxel, boolean pureBathymetry) {
        double depth = pureBathymetry ? Math.min(0, metres) : Math.min(metres, Math.min(0, bathymetry.metres(x + 0.5, z + 0.5)));
        int bed = Math.min(SEA - 1, Mth.floor(SEA + 0.5 + depth));
        // It shelves no deeper than a lagoon: shelving on toward a lake's forty blocks, lagoon water the detail marks
        // as open sea lay three times as deep as the rest of the lagoon, behind a hard edge.
        if (bed > SEA - LAGOON_DEPTH && cover != null) bed = Math.min(bed, SEA - lakeDepth(x, z, voxel, MAX_LAKE_DEPTH, shoreV1, LAGOON_DEPTH));
        return bed;
    }

    /** How deep sea water mapped at or above sea level may lie, as a lagoon or an estuary behind the coast. */
    private static final int LAGOON_DEPTH = 8;

    /**
     * Bed of sea water the land cover maps behind the coast, as a lagoon or estuary, where the
     * detail tiles read its surface near sea level rather than a depth. The coarse bathymetry
     * there reads the sea outside, or bad pixels, and put Lake Worth Lagoon a dozen blocks deep
     * where it is two or three metres; the bed shelves from the shore as a lake's does, never
     * deeper than {@value #LAGOON_DEPTH} blocks or the bathymetry.
     */
    private int lagoonBed(int x, int z, double metres, int voxel) {
        if (seaFloor != null) return SEA - floorDepth(x, z, voxel);
        // seabed is already at or below SEA - min(LAGOON_DEPTH, lakeDepth) with cover.
        // Keep the old fallback for missing cover, real depths and NaN elevations.
        if (cover != null && metres >= -LAGOON_DEPTH)
            return SEA - lakeDepth(x, z, voxel, MAX_LAKE_DEPTH, shoreV1, Math.min(LAGOON_DEPTH, lowland(x, z)));
        int bed = seabed(x, z, metres, voxel);
        // Where the detail holds real depths deeper than a lagoon lies, as in the North Sea, they stand.
        return metres < -LAGOON_DEPTH ? bed : Math.max(bed, SEA - lakeDepth(x, z, voxel, MAX_LAKE_DEPTH, shoreV1, Math.min(LAGOON_DEPTH, lowland(x, z))));
    }

    /** Width of a far column from which wide deep sea is read straight from the bathymetry. */
    private static final int DEEP_VOXEL = 32;
    private final ThreadLocal<SeaFloor.Spot> floorAt = ThreadLocal.withInitial(SeaFloor.Spot::new);

    /** The sea's floor and the way to its shore at a column, as its level reads them. */
    private SeaFloor.Spot seaFloorAt(int x, int z, int voxel) {
        SeaFloor.Spot at = floorAt.get();
        if (voxel < DEEP_VOXEL || !seaFloor.deep(x + 0.5, z + 0.5, at)) {
            if (voxel > SeaFloor.STEP) seaFloor.at(x + 0.5, z + 0.5, Math.min(4, voxel / SeaFloor.STEP), at);
            else seaFloor.at(x + 0.5, z + 0.5, at);
        }
        return at;
    }

    /** Depth of the sea in worlds pinned to its floor, at least one block: {@link SeaFloor}'s, on a shelf down from the shore. */
    private int floorDepth(int x, int z, int voxel) {
        SeaFloor.Spot at = seaFloorAt(x, z, voxel);
        double floor = at.depth;
        // The shelf is hardly wider than the widest columns: the way to the shore by the points does for them.
        if (at.shore < SeaFloor.SHORE) floor = Math.min(floor, voxel >= SeaFloor.STEP ? SeaFloor.shelf(at.shore, 0) : shelf(x, z, voxel, floor));
        double uneven = SeaFloor.uneven(floor);
        return uneven == 0 ? Mth.floor(floor + 0.5) : SeaFloor.depth(floor, uneven, patches.getValue(x / 47.0, z / 47.0), voxel > 16 ? 0 : patches.getValue(x / 11.0 + 71.3, z / 11.0 - 18.9));
    }

    /** {@link SeaFloor#shelf} at a column, by its way to the shore along eight rays: the same rays at every level. */
    private double shelf(int x, int z, int voxel, double floor) {
        double inner = 0, most = floor;
        int met = 0;
        for (int radius : RINGS) {
            // Water this shallow is as deep as it gets by here, whatever shore lies farther out.
            if (SeaFloor.shelf(inner, 0) >= most) break;
            for (int k = 0; k < 8; k++) {
                // Each way to land has a shelf of its own, down from the first it meets: shared by all, a quay coming into a wider
                // ring's sight changed the shelf of the beach beside the column at a stroke.
                if ((met >> k & 1) != 0) continue;
                double px = x + RING_X[k] * radius, pz = z + RING_Z[k] * radius;
                if (noShore(px, pz, voxel)) continue;
                met |= 1 << k;
                boolean built = cover(px, pz, voxel) == WorldCoverSource.BUILT_UP;
                double low = inner, high = radius;
                for (int step = 0; step < 4; step++) {
                    double middle = (low + high) * 0.5;
                    if (noShore(x + RING_X[k] * middle, z + RING_Z[k] * middle, voxel)) low = middle; else high = middle;
                }
                most = Math.min(most, SeaFloor.shelf((low + high) * 0.5, built ? 1 : 0));
            }
            inner = radius;
        }
        return most;
    }

    /**
     * Whether the sea's shelf passes under a point: water, or a pier or a moored ship the land cover has as built-up where the survey
     * reads the sea's floor. {@link #surveyed} lays water there ({@link #bridged}), and shelved down from as a shore, one off Horseshoe
     * Bay stood on a round shoal a block under the water.
     */
    boolean noShore(double x, double z, int voxel) {
        if (wetNow(x, z, voxel)) return true;
        int px = Mth.floor(x), pz = Mth.floor(z);
        if (cover(x, z, voxel) != WorldCoverSource.BUILT_UP) return false;
        // The height first: quays and towns are built up too, and a deck's walk reads dozens of columns.
        GlobalElevation dem = elevation(zoom(Math.max(1, Integer.numberOfTrailingZeros(voxel))), voxel);
        if (dem.metres(px + 0.5, pz + 0.5) > SUNK) return false;
        // Along its edge a point between two columns can be the pier's, and its own column water. A polder's canal is not the sea.
        return openWater(px, pz, voxel) || bridged(dem, coverMemo(), px, pz, voxel) == SEA;
    }

    /** Height in metres under which ground is the sea's floor, whatever the land cover has over it. */
    private static final double SUNK = -1;

    /** {@link #wideDepthCap}'s answers in worlds pinned to the sea's floor. */
    private final HydroCache<SeaFloor.Kept<Double>> wideCaps = new HydroCache<>(1 << 10);
    /** Cells round one that is all water in which {@link #wideDepthCap} looks for land, and the blocks its cap grows by for each. */
    private static final int WIDE_CELLS = 4, WIDE_DEEPER = 7;

    /**
     * {@link #cellDepthCap} in worlds pinned to the sea's floor. There a cell of open water took the full {@value #MAX_LAKE_DEPTH}
     * blocks as soon as none beside it held land: a wide river or lake eleven blocks deep fell to forty within one cell, along
     * straight lines. Here open water deepens with its way from land.
     */
    private double wideDepthCap(int cx, int cz) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL);
        SeaFloor.Kept<Double> known = wideCaps.get(key);
        if (known != null && known.holds()) return known.value();
        long mark = lackMark();
        double cap = wideDepthCap(cx, cz, surveyProbe);
        wideCaps.putOrReplace(key, new SeaFloor.Kept<>(cap, lackedSince(mark)));
        return cap;
    }

    /** What {@link #wideDepthCap} asks of a cell, from its survey alone: the levels of its water cost many times more, and play no part. */
    private final CellProbe surveyProbe = (cx, cz) -> {
        int asOf = floorArrivals();
        // A cell that is mostly water is asked for nothing but that, which the land cover knows. Its survey reads 256 heights besides, and
        // round every column of a wide shallow sea lie dozens of such cells.
        long[] mask = coverWater(cx, cz);
        int covered = 0;
        for (int w = 0; w < NO_SEA.length; w++) covered += Long.bitCount(mask[w] | mask[NO_SEA.length + w]);
        if (covered > RELIEF_WATER_LIMIT) {
            if (mask.length > 2 * NO_SEA.length) lacksMap(asOf);
            return new WaterCell(0, covered, 0, NO_SEA, NO_SEA);
        }
        Survey survey = survey(cx, cz);
        if (survey.lacking) lacksMap(asOf);
        // The open sea has no land cover.
        int water = 0;
        for (byte kind : survey.kind) if (kind != DRY_LAND) water++;
        return new WaterCell(0, water, survey.relief, NO_SEA, NO_SEA);
    };

    static double wideDepthCap(int cx, int cz, CellProbe cells) {
        WaterCell cell = cells.cell(cx, cz);
        if (cell.samples <= RELIEF_WATER_LIMIT) return reliefCap(cell.relief);
        double sum = 0, weights = 0, nearest = WIDE_CELLS + 1;
        // Ring by ring, no farther than the first with land and the next: a cell's survey is not free.
        for (int ring = 1, last = WIDE_CELLS; ring <= last; ring++) {
            boolean land = false;
            for (int dz = -ring; dz <= ring; dz++) for (int dx = -ring; dx <= ring; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                WaterCell n = cells.cell(cx + dx, cz + dz);
                if (n.samples > RELIEF_WATER_LIMIT) continue;
                double away = Math.sqrt(dx * dx + dz * dz);
                sum += n.relief / (away * away);
                weights += 1 / (away * away);
                nearest = Math.min(nearest, away);
                land = true;
            }
            if (land) last = Math.min(last, ring + 1);
        }
        if (weights == 0) return MAX_LAKE_DEPTH;
        return Math.min(MAX_LAKE_DEPTH, reliefCap(sum / weights) + WIDE_DEEPER * (nearest - 1));
    }

    /** {@link #wideDepthCap} between the middles of cells, without a crease at any. */
    private double wideDepthCap(double x, double z) {
        double fx = x / WATER_CELL - 0.5, fz = z / WATER_CELL - 0.5;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = SeaFloor.ramp(fx, ix, ix + 1), tz = SeaFloor.ramp(fz, iz, iz + 1);
        return Mth.lerp(tz, Mth.lerp(tx, wideDepthCap(ix, iz), wideDepthCap(ix + 1, iz)), Mth.lerp(tx, wideDepthCap(ix, iz + 1), wideDepthCap(ix + 1, iz + 1)));
    }

    /** Surface, in blocks above the sea's, under which coastal-plain water also stays within {@link #lowland}. */
    private static final int LOWLAND = 3;
    /** Maximum depth, in blocks, that a lake or lagoon shelves to. */
    static final int MAX_LAKE_DEPTH = 40;
    /** Shallowest basin depth cap (blocks) and flat-country height range (metres) under which basins stay that shallow. */
    private static final double MIN_BASIN_DEPTH = 2.0, FLAT_RELIEF = 4.0;

    /**
     * Deepest, in blocks, a lake or lagoon lies for the height range (metres) of the ground round
     * it. Flat plains and marshes (such as the Münsterland, the Everglades or the Okavango) have
     * only a few metres of local relief and hold shallow water (2–5 blocks) regardless of their
     * height above sea level; rolling hills hold moderate basins; steep mountain valleys, calderas
     * and fjords keep the full {@value #MAX_LAKE_DEPTH}-block shelving.
     */
    static double reliefCap(double relief) {
        return Mth.clamp(MIN_BASIN_DEPTH + Math.max(0.0, relief - FLAT_RELIEF) * 0.25, MIN_BASIN_DEPTH, MAX_LAKE_DEPTH);
    }

    /** Deepest that water near sea level lies for the ground's height range round it. */
    private int lowland(double x, double z) {
        return (int) Math.round(reliefCap(relief(x, z)));
    }

    @FunctionalInterface interface CellProbe { WaterCell cell(int cx, int cz); }
    private final CellProbe cellProbe = this::waterCell;

    /** Depth cap (in blocks) for one {@link WaterCell}, using neighbouring land cells when the cell itself is mostly open water. */
    static double cellDepthCap(int cx, int cz, CellProbe cells) {
        WaterCell cell = cells.cell(cx, cz);
        if (cell.samples <= RELIEF_WATER_LIMIT) return reliefCap(cell.relief);
        double sum = 0;
        int land = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            if (dx == 0 && dz == 0) continue;
            WaterCell n = cells.cell(cx + dx, cz + dz);
            if (n.samples <= RELIEF_WATER_LIMIT) { sum += n.relief; land++; }
        }
        return land > 0 ? reliefCap(sum / land) : MAX_LAKE_DEPTH;
    }

    /**
     * Smoothly interpolated depth cap (in blocks) for an inland lake at {@code (x, z)}, from the
     * relief of the surrounding {@link WaterCell}s. Bilinear blending avoids underwater cliffs at
     * cell borders, while wide open-water interiors far from any shore keep full shelving.
     */
    private double inlandDepthCap(double x, double z) {
        return inlandDepthCap(x, z, cellProbe);
    }

    static double inlandDepthCap(double x, double z, CellProbe cells) {
        double fx = x / WATER_CELL - 0.5, fz = z / WATER_CELL - 0.5;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz;
        double c00 = cellDepthCap(ix, iz, cells), c10 = cellDepthCap(ix + 1, iz, cells);
        double c01 = cellDepthCap(ix, iz + 1, cells), c11 = cellDepthCap(ix + 1, iz + 1, cells);
        return Mth.lerp(tz, Mth.lerp(tx, c00, c10), Mth.lerp(tx, c01, c11));
    }

    /** Depth of an inland lake or river column, capped smoothly by local surrounding terrain relief. */
    private int inlandLakeDepth(int x, int z, int surface, int voxel) {
        return inlandLakeDepth(x, z, surface, voxel, true);
    }

    private int inlandLakeDepth(int x, int z, int surface, int voxel, boolean shallowProfile) {
        if (seaFloor != null) return lakeDepth(x, z, voxel, wideDepthCap((double) x, (double) z), shoreV1 && shallowProfile);
        double cap = inlandDepthCap(x, z);
        if (surface <= SEA + LOWLAND) cap = Math.min(cap, reliefCap(relief(x, z)));
        return lakeDepth(x, z, voxel, cap, shoreV1 && shallowProfile);
    }

    // Rivers ---------------------------------------------------------------------------------------

    /**
     * Cover code of a column only the river map has water at. Land cover loses rivers narrower than
     * a few of its pixels, and those under forest, and the elevation, a surface model, holds no
     * channel for them either: the Amazon's tributaries were scattered ponds in the forest. The
     * river map ({@link RiverMap}) traces them from thirty-eight years of satellite water sightings,
     * joining the stretches the trees hide, and they are carved here as channels.
     */
    private static final int RIVER = 1000;
    /** Largest voxel, in blocks, that shows narrow rivers; past it a river is narrower than a voxel or two. */
    private static final int RIVER_VOXEL = 8;
    /**
     * Spacing, in blocks, of the points a river's level is read at; the radii each looks round for
     * the lowest ground near by and along the river; and how far below the lowest ground near by a
     * river may lie for its level to stay that of the river along it.
     */
    private static final int RIVER_NODE = 32, RIVER_REACH = 40, RIVER_RUN = 128, RIVER_SINK = 3;
    /**
     * Rise, in metres, between the points round a column past which a river runs down a slope, and
     * how far round it, in blocks, the ground its water must keep under then is read.
     */
    private static final int RIVER_STEEP = 6, RIVER_BANK = 6;
    /**
     * Distance in metres of the ring {@link #crest} reads round a river, how far below a river's ground
     * the ring's ground must lie, and how many of its {@value #CREST_POINTS} points: a river's
     * valley rises on most sides of it within a kilometre and a half, falling away only downstream.
     */
    private static final double CREST_METRES = 1500, CREST_DROP = 30;
    private static final int CREST_POINTS = 16, CREST_LOWER = 13;
    /** Cells, in blocks, {@link #crest} reads once for. */
    private static final int CREST_CELL = 64;
    /** Crest cells, keyed as {@link #riverNodes}, as far as they have been read. */
    final HydroCache<Boolean> crests = new HydroCache<>(1 << 15, age);

    /**
     * Whether a column lies on a summit or ridge top, where no river runs: the ground on nearly all
     * of a ring {@value #CREST_METRES} metres round it lies well below it.
     */
    private boolean crest(double x, double z) {
        int i = Math.floorDiv(Mth.floor(x), CREST_CELL), j = Math.floorDiv(Mth.floor(z), CREST_CELL);
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) i << 32 | j & 0xFFFFFFFFL);
        Boolean known = crests.get(key);
        if (known != null) return known;
        int made = age();
        GlobalElevation dem = elevation[TerrariumTileSource.MAX_ZOOM];
        double cx = (i + 0.5) * CREST_CELL, cz = (j + 0.5) * CREST_CELL, here = dem.metres(cx, cz);
        double r = CREST_METRES / grid.groundMetresPerBlock(cx, cz);
        int lower = 0;
        for (int k = 0; k < CREST_POINTS; k++) {
            double a = k * 2 * Math.PI / CREST_POINTS;
            if (dem.metres(cx + Math.cos(a) * r, cz + Math.sin(a) * r) < here - CREST_DROP) lower++;
        }
        boolean crest = lower >= CREST_LOWER;
        crests.put(key, crest, made);
        return crest;
    }
    /** Fall per block across a river's reach from which its level is read against the slope ({@link #channel}). */
    private static final double RIVER_SLOPE = 0.1;
    /** River levels at their points, in metres, as far as they have been read. */
    final HydroCache<Float> riverNodes = new HydroCache<>(1 << 15, age);

    /** Top water block of the lake, river or narrow river at a water column. */
    private int waterSurface(GlobalElevation dem, double x, double z, int voxel) {
        if (rivers != null && rawCover(x, z, voxel) == RIVER) return riverSurface(x, z);
        int surface = lakeSurface(dem, x, z, voxel);
        return farLagoon(Mth.floor(x), Mth.floor(z), voxel, surface) ? SEA : surface;
    }

    /**
     * Top water block of a narrow river. Each point of a {@value #RIVER_NODE}-block lattice takes the
     * lowest ground within {@value #RIVER_REACH} blocks of it, which by a river is the river, read
     * against the slope there ({@link #channel}) so a stream down a mountainside keeps to it. The
     * elevation over forest is the canopy's, a few metres up or down from one spot to the next, so
     * a river taken that way stepped every hundred blocks across flat country: where the lowest
     * ground within {@value #RIVER_RUN} blocks lies no more than {@value #RIVER_SINK} below it,
     * the river takes that, which holds level for long stretches. Surveyed water close by, if
     * lower, sets it too, so a stream meets its river or lake at the river's level. Columns blend
     * the four points round them. So the water never stands above the ground beside it, lies level
     * along flat stretches, and steps down along wavering lines where the land falls, the same in
     * cubes and every far level.
     */
    private int riverSurface(double x, double z) {
        double fx = x / RIVER_NODE, fz = z / RIVER_NODE;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz;
        float a = riverNode(ix, iz), b = riverNode(ix + 1, iz), c = riverNode(ix, iz + 1), d = riverNode(ix + 1, iz + 1);
        double level = Mth.lerp(tz, Mth.lerp(tx, a, b), Mth.lerp(tx, c, d));
        // Down a mountainside the points lie far apart in height, and where the slope bends between them
        // the blend can stand over the ground beside the stream: there it keeps under the ground close by.
        if (Math.max(Math.max(a, b), Math.max(c, d)) - Math.min(Math.min(a, b), Math.min(c, d)) > RIVER_STEEP) {
            GlobalElevation dem = elevation[TerrariumTileSource.MAX_ZOOM];
            double low = dem.metres(x, z);
            for (int k = 0; k < 8; k++) low = Math.min(low, dem.metres(x + RING_X[k] * RIVER_BANK, z + RING_Z[k] * RIVER_BANK));
            level = Math.min(level, low);
        }
        // Blended levels cross whole blocks along straight lines; a slow wobble, only ever
        // downward so the water stays below its banks, makes those steps wander.
        double wobble = 0.25 * (1 + patches.getValue(x / 23.0 + 311.7, z / 23.0 - 97.3));
        return Mth.floor(SEA + 0.5 + level - wobble);
    }

    private float riverNode(int i, int j) {
        long key = arrivalKey(i, j, floorArrivals());
        Float known = riverNodes.get(key);
        if (known != null) return known;
        int made = age();
        double cx = (double) i * RIVER_NODE, cz = (double) j * RIVER_NODE;
        double lowest = groundNode(i, j);
        // Surveyed water nearby: its level, where it is lower.
        double spacing = (double) WATER_CELL / WATER_SAMPLES, sx = cx / spacing - 0.5, sz = cz / spacing - 0.5;
        int bx = Mth.floor(sx), bz = Mth.floor(sz);
        for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
            int si = bx + di, sj = bz + dj;
            float height = reachLevels(Math.floorDiv(si, WATER_SAMPLES), Math.floorDiv(sj, WATER_SAMPLES))
                    .samples[Math.floorMod(sj, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(si, WATER_SAMPLES)];
            if (!Float.isNaN(height)) lowest = Math.min(lowest, height);
        }
        float level = (float) lowest;
        riverNodes.put(key, level, made);
        return level;
    }

    /** River levels at their points from the ground alone, before surveyed water nearby lowers them, as far as they have been read. */
    final HydroCache<Float> groundNodes = new HydroCache<>(1 << 15);

    /**
     * The level a river at a point of {@link #riverNode}'s lattice takes from the ground round it
     * alone: the lowest ground within {@value #RIVER_RUN} blocks, or within {@value #RIVER_REACH}
     * read against the slope less {@value #RIVER_SINK} m where that is higher. It reads the
     * elevation and nothing else, so the land cover's rules can read it too.
     */
    private float groundNode(int i, int j) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) i << 32 | j & 0xFFFFFFFFL);
        Float known = groundNodes.get(key);
        if (known != null) return known;
        GlobalElevation dem = elevation[TerrariumTileSource.MAX_ZOOM];
        double cx = (double) i * RIVER_NODE, cz = (double) j * RIVER_NODE, run = Double.MAX_VALUE;
        int reach = RIVER_REACH / 8, across = 2 * reach + 1;
        double[] near = new double[across * across];
        java.util.Arrays.fill(near, Double.NaN);
        for (int dz = -RIVER_RUN; dz <= RIVER_RUN; dz += 8) for (int dx = -RIVER_RUN; dx <= RIVER_RUN; dx += 8) {
            int d2 = dx * dx + dz * dz;
            if (d2 > RIVER_RUN * RIVER_RUN) continue;
            double metres = dem.metres(cx + dx, cz + dz);
            run = Math.min(run, metres);
            if (d2 <= RIVER_REACH * RIVER_REACH) near[(dz / 8 + reach) * across + dx / 8 + reach] = metres;
        }
        float level = (float) Math.max(run, channel(near, reach) - RIVER_SINK);
        groundNodes.put(key, level);
        return level;
    }

    /**
     * The lowest ground of a river node's reach, {@code near} (metres on an 8-block grid
     * {@code 2 * reach + 1} across, NaN outside the circle), read against the slope the reach lies
     * on: each height less the rise of a plane fitted through them all, as at the node. On ground
     * falling less than {@value #RIVER_SLOPE} a block that is just the lowest ground. On a mountainside a stream runs down, the lowest ground
     * within the reach lies downhill, twenty-odd metres down a talus as steep as El Capitan's, and
     * the stream sank that far into the slope in a trench with sheer walls all the way down; read
     * against the slope, what stays is the dip of the stream's own bed. It is never above the
     * ground at the node itself, nor below the lowest ground of the reach.
     */
    private static double channel(double[] near, int reach) {
        int across = 2 * reach + 1;
        double sx = 0, sz = 0, xx = 0, zz = 0;
        for (int k = 0; k < near.length; k++) {
            double metres = near[k];
            if (Double.isNaN(metres)) continue;
            int dx = k % across - reach, dz = k / across - reach;
            sx += dx * metres; sz += dz * metres; xx += dx * dx; zz += dz * dz;
        }
        // The circle is symmetric, so the plane's slopes come apart from its level and from each other.
        double gx = xx > 0 ? sx / xx : 0, gz = zz > 0 ? sz / zz : 0, lowest = Double.MAX_VALUE, sloped = Double.MAX_VALUE;
        for (int k = 0; k < near.length; k++) {
            double metres = near[k];
            if (Double.isNaN(metres)) continue;
            lowest = Math.min(lowest, metres);
            sloped = Math.min(sloped, metres - gx * (k % across - reach) - gz * (k / across - reach));
        }
        // Gentle country keeps its lowest ground, so rivers there hold level as they did. Where level ground meets
        // a valley wall the plane leans on the wall, and against it the floor's foot read lower than any ground
        // there is: then the lowest ground stands too.
        if (Math.sqrt(gx * gx + gz * gz) < RIVER_SLOPE * 8) return lowest;
        return Math.max(lowest, sloped);
    }

    /**
     * The lowest water a bank by a narrow river could lead down to, as {@link #bank} takes it from a
     * cell's lakes and rivers, or {@link #DRY} with no narrow river near.
     */
    private int riverBank(int x, int z, int voxel) {
        if (voxel > RIVER_VOXEL) return DRY;
        if (hydrologyV2 && surveyedRivers
                && EstonianRivers.containsWithin(grid, x + 0.5, z + 0.5,
                        BANK_RINGS[BANK_RINGS.length - 1] * voxel * grid.groundMetresPerBlock(x + 0.5, z + 0.5))) {
            return riverSurface(x, z) - BANK;
        }
        if (rivers == null) return DRY;
        double lat, lon;
        if (mercator != null) {
            lat = mercator.latitude(z + 0.5);
            if (Double.isNaN(lat)) return DRY;
            lon = mercator.longitude(x + 0.5);
        } else {
            GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
            if (point == null) return DRY;
            lat = point.latitude();
            lon = point.longitude();
        }
        if (rivers.near(lat, lon) < RiverMap.EDGE) return DRY;
        return riverSurface(x, z) - BANK;
    }

    // Land cover ----------------------------------------------------------------------------------

    /** Ground metres of a WorldCover pixel north to south. */
    private static final double PIXEL_METRES = 2 * Math.PI * 6_371_008.8 / 360 / WorldCoverSource.PIXELS_PER_DEGREE;
    /** Unit steps toward eight directions. */
    private static final double[] RING_X = {1, 0.7071, 0, -0.7071, -1, -0.7071, 0, 0.7071}, RING_Z = {0, 0.7071, 1, 0.7071, 0, -0.7071, -1, -0.7071};

    /**
     * The WorldCover class of a column, read at an overview whose pixels are no bigger than a
     * voxel. Up close the read point wanders by about half a pixel, so class borders curve. Water
     * on a glacier with only snow and ice round it is more of the ice ({@link #iceWater}).
     */
    boolean hasWorldCover() { return cover != null; }

    int cover(double x, double z, int voxel) { return water(rawCover(x, z, voxel)); }

    /** The cover of a column, or {@link #RIVER} where only the river map has water. */
    private int rawCover(double x, double z, int voxel) {
        int ix = (int) x, iz = (int) z;
        return ix == x && iz == z ? rawCover(coverMemo(), ix, iz, voxel) : coverAt(x, z, voxel);
    }

    /** A cover code as the land cover's: a river is water. */
    private static int water(int code) { return code == RIVER ? WorldCoverSource.WATER : code; }

    /**
     * Neighbouring columns probe the same points around them for shores and lakes, each about
     * five times, and every probe costs a map projection: this remembers recent answers.
     */
    private int cover(CoverMemo memo, int ix, int iz, int voxel) { return water(rawCover(memo, ix, iz, voxel)); }

    private int rawCover(CoverMemo memo, int ix, int iz, int voxel) {
        // wild() also passes non-power-of-two widths (18, 56, ...). Their overviews and warp
        // differ from the power-of-two voxel that trailingZeros would put in this memo.
        if ((voxel & (voxel - 1)) != 0 && this instanceof CityEarthGenerator city && city.horizonCities())
            return coverAt(ix, iz, voxel);
        long key = coverKey(ix, iz, voxel);
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.keys[slot] == key) return memo.codes[slot];
        int kind = cellCover(memo, ix, iz, voxel);
        long mark = lackMark();
        int code = kind >= 0 ? kind : coverAt(ix, iz, voxel);
        // Not kept where a refused file was lacking: it is asked for anew when that comes.
        if (lackMark() != mark) return code;
        memo.keys[slot] = key;
        memo.codes[slot] = code;
        return code;
    }

    /** Preview cover omits rivers, stray-water rejection and shore v2's waterline; horizon-v3 cities, relief v3, shore v2 and lone water must keep those answers separate. */
    private long coverKey(int x, int z, int voxel) {
        long mode = quick() && (reliefV3 || shoreV2 != null || loneWater != null || this instanceof CityEarthGenerator city && city.horizonCities()) ? 1L << 58 : 0;
        return (mode | (long) (x & 0x7FFFFFF) << 31 | (long) (z & 0x7FFFFFF) << 4 | Integer.numberOfTrailingZeros(voxel) & 15) ^ arrivalMark();
    }

    /** Raw ESA support for CityHorizon, without water, ice, river or hydrology classification. */
    boolean isWorldCoverBuiltUp(int x, int z, int voxel) {
        if (cover == null) return false;
        // Only these full-cover answers preserve raw BUILT_UP membership. In particular, direct
        // L0 previews are not quick(), and fine full-cover reads can replace buildings with rivers
        // or stray water with land. Never fill the full-cover memo with this raw answer.
        // Nor does shore v2's cover, whose waterline moves pixels.
        if ((voxel & (voxel - 1)) == 0 && voxel > (loneWater == null ? Math.max(RIVER_VOXEL, STRAY_VOXEL) : LAKE_VOXEL) && shoreV2(voxel) == null) {
            CoverMemo memo = coverMemo();
            long key = coverKey(x, z, voxel);
            int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
            if (memo.keys[slot] == key) return memo.codes[slot] == WorldCoverSource.BUILT_UP;
        }
        return worldCoverAt(x, z, voxel) == WorldCoverSource.BUILT_UP;
    }

    boolean isWorldCoverWater(int ix, int iz, int voxel) { return isWorldCoverWater(coverMemo(), ix, iz, voxel); }

    /** Warps cover-sampling coordinates with the fine-voxel jitter shared by {@link #coverAt}, {@link #isWorldCoverWater}, and {@link #warpedCoverPoint}. */
    private double warpCoverX(double x, double z, int voxel, double metresPerBlock) {
        if (voxel > 8) return x;
        double amplitude = 0.55 * PIXEL_METRES / metresPerBlock;
        double nx = x / 13.0, nz = z / 13.0;
        return x + (warpX.getValue(nx, nz) + 0.5 * warpX.getValue(nx * 2.7, nz * 2.7)) * amplitude;
    }

    private double warpCoverZ(double x, double z, int voxel, double metresPerBlock) {
        if (voxel > 8) return z;
        double amplitude = 0.55 * PIXEL_METRES / metresPerBlock;
        double nx = x / 13.0, nz = z / 13.0;
        return z + (warpZ.getValue(nx, nz) + 0.5 * warpZ.getValue(nx * 2.7, nz * 2.7)) * amplitude;
    }

    @Nullable
    GeoPoint warpedCoverPoint(double x, double z, int voxel) {
        double metresPerBlock = grid.groundMetresPerBlock(x, z);
        double wx = warpCoverX(x, z, voxel, metresPerBlock);
        double wz = warpCoverZ(x, z, voxel, metresPerBlock);
        return grid.tryGeographic(wx + 0.5, wz + 0.5);
    }

    /** The land cover pixel shore v2 reads for a point in place of the one with this code, or null for that one. */
    @Nullable private double[] coastPixel(EarthShoreV2 coast, double x, double z, int overview, int code) {
        if (mercator == null) {
            GeoPoint here = grid.tryGeographic(x, z);
            return here == null ? null : coast.contour(cover, x, z, here.latitude(), here.longitude(), overview, code);
        }
        double lat = mercator.latitude(z);
        return Double.isNaN(lat) ? null : coast.contour(cover, x, z, lat, mercator.longitude(x), overview, code);
    }

    /** The code of a land cover pixel, or of the one shore v2 reads instead for a column. */
    private int coastCode(@Nullable EarthShoreV2 coast, int x, int z, double lat, double lon, int overview) {
        int code = cover.code(lat, lon, overview);
        double[] pixel = coast == null || coast.oneSided(cover, lat, lon, overview) ? null : coastPixel(coast, x + 0.5, z + 0.5, overview, code);
        return pixel == null ? code : cover.code(pixel[0], pixel[1], overview);
    }

    /**
     * WorldCover-only water probe matching {@link #coverAt}'s warp, overview, and glacier-ice filter
     * without invoking {@link RiverMap}, {@link SurfaceWaterSource}, or {@link Drainage}.
     */
    private boolean isWorldCoverWater(CoverMemo memo, int ix, int iz, int voxel) {
        if (cover == null) return false;
        long key = coverKey(ix, iz, voxel);
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.wcKeys[slot] == key) return memo.wcWater[slot];
        if (memo.keys[slot] == key && memo.codes[slot] == WorldCoverSource.WATER) {
            memo.wcKeys[slot] = key;
            memo.wcWater[slot] = true;
            return true;
        }
        double metresPerBlock = grid.groundMetresPerBlock(ix, iz);
        double x = warpCoverX(ix, iz, voxel, metresPerBlock), z = warpCoverZ(ix, iz, voxel, metresPerBlock);
        int overview = overview(metresPerBlock, voxel);
        boolean water;
        EarthShoreV2 coast = shoreV2(voxel);
        if (mercator != null) {
            double lat = mercator.latitude(z + 0.5);
            water = !Double.isNaN(lat)
                    && coastCode(coast, ix, iz, lat, mercator.longitude(x + 0.5), overview) == WorldCoverSource.WATER
                    && !iceWater(x, z, overview, metresPerBlock);
        } else {
            GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
            water = point != null
                    && coastCode(coast, ix, iz, point.latitude(), point.longitude(), overview) == WorldCoverSource.WATER
                    && !iceWater(x, z, overview, metresPerBlock);
        }
        memo.wcKeys[slot] = key;
        memo.wcWater[slot] = water;
        return water;
    }

    private static final int COVER_MEMO_SIZE = 1 << 14;
    private static final int COVER_MEMO_SHIFT = 64 - 14;

    /** Recent land cover and WorldCover-water answers on one thread, by column and voxel size. */
    private static final class CoverMemo {
        final long[] keys = new long[COVER_MEMO_SIZE];
        final int[] codes = new int[COVER_MEMO_SIZE];
        final long[] wcKeys = new long[COVER_MEMO_SIZE];
        final boolean[] wcWater = new boolean[COVER_MEMO_SIZE];
        /** {@link #shoreWater}'s answers: column, tiles they were read from, and level. */
        final long[] shoreKeys = new long[COVER_MEMO_SIZE];
        final Object[] shoreTiles = new Object[COVER_MEMO_SIZE];
        final int[] shoreLevels = new int[COVER_MEMO_SIZE];
        /** {@link #shouldStripShadowReach}'s answers: column, tiles they were read from, and answer. */
        final long[] stripKeys = new long[COVER_MEMO_SIZE];
        final Object[] stripTiles = new Object[COVER_MEMO_SIZE];
        final boolean[] strips = new boolean[COVER_MEMO_SIZE];
        /** The ground {@link #hasNearbyFlatWater} walks over: column, tiles it was read from, height and whether it lies level. */
        final long[] flatKeys = new long[COVER_MEMO_SIZE];
        final Object[] flatTiles = new Object[COVER_MEMO_SIZE];
        final double[] flatMetres = new double[COVER_MEMO_SIZE];
        final boolean[] flats = new boolean[COVER_MEMO_SIZE];
        /** {@link #waterless}'s answers by cell. */
        final long[] dryKeys = new long[256];
        final int[] dry = new int[256];
        /** {@link #lakeLevel}'s answers by column, allocated only in worlds whose lakes have one level each. */
        long[] levelKeys;
        int[] levels;
        /** {@link #deck}'s answers by column, allocated once it is asked. */
        long[] crumbKeys;
        int[] crumbs;
        /** {@link #shadowGround}'s answers, allocated likewise. */
        long[] shadowKeys;
        Object[] shadowTiles;
        boolean[] shadows;
        /** {@link #deckWater}'s answers, allocated likewise. */
        long[] deckKeys;
        Object[] deckTiles;
        int[] decks;
        boolean decking;
        /** The highest lake with one level, and the highest water right beside the column, that the last {@link #shore} found, or {@link #DRY}. */
        int shoreHeld = DRY, shoreBeside = DRY;
        /** {@link #marginAt}'s answers, by {@link #coverKey}: they hang on nothing but land cover. */
        final long[] marginKeys = new long[1024];
        final IceMargin[] margins = new IceMargin[1024];
        /** Allocated only by horizon-v3's drowned-ground lookup. */
        DrownedMemo drowned;
        /** The {@link Age} the memo was begun at: what it holds may hang on a file that was refused then. */
        final int made;
        CoverMemo(int made) {
            this.made = made;
            Arrays.fill(dryKeys, -1L);
            Arrays.fill(marginKeys, -1L);
            Arrays.fill(flatKeys, -1L);
            Arrays.fill(stripKeys, -1L);
            Arrays.fill(shoreKeys, -1L);
            Arrays.fill(keys, -1L);
            Arrays.fill(wcKeys, -1L);
        }
    }
    private final ThreadLocal<CoverMemo> coverMemo = ThreadLocal.withInitial(() -> new CoverMemo(age()));

    /** This thread's memo, a new one once the caches were begun anew. */
    private CoverMemo coverMemo() {
        CoverMemo memo = coverMemo.get();
        int now = age();
        if (memo.made != now) coverMemo.set(memo = new CoverMemo(now));
        return memo;
    }

    /** How many refused files of the land cover have since been answered for, and how many had when all that is kept of it was last begun anew. */
    private java.util.function.IntSupplier coverArrivals = () -> 0;
    private volatile int cachesAsOf;

    /**
     * With docks or lakes of one level, drops all that was kept of the land cover once a refused file has come: a refused one reads as the open
     * sea, and a dock's way would start from there, or a lake have its level, for the rest of the session. Asked at each column, not at each read.
     * A refused file of the water record or of the rivers is never read as an answer that is kept, so only the land cover's count.
     */
    void freshCover() {
        if ((docks != null || lakeLevels != null) && coverArrivals.getAsInt() != cachesAsOf) forget();
    }

    /**
     * What other threads are making meanwhile may be of the old and is dropped as they finish: it is of another {@link Age}. The caches
     * are emptied first, so that no new finder reads an old one, and who waits for the lock finds all of it new.
     */
    private void forget() {
        synchronized (age) {
            int asOf = coverArrivals.getAsInt();
            if (asOf == cachesAsOf) return;
            int now = age.now;
            age.now = now + 1;
            for (HydroCache<?> cache : new HydroCache<?>[] {reaches, waterCells, strayCells, coverWater, riverNodes, townClimbs, crests, mayDrown,
                    openSea, slopeTiles, slopes, icyCells, townShares, glacierFed, levelCells, saltPans, surveys, bridgeCells, wallCells}) cache.clear();
            dryCells.clear();
            wildCells.clear();
            marshCells.clear();
            seaAround.clear();
            horizonSeaAround.clear();
            seaFinder = new SeaFinder(floorArrivals(), new OpenSea(this::coverWater));
            if (lakeLevels != null) findLakes();
            if (docks != null) {
                shoreV2 = new EarthShoreV2(this);
                docks = new EarthDocks(dockWorld());
            }
            cachesAsOf = asOf;
            age.now = now + 2;
        }
    }

    /** The land cover overview a voxel's cover is read at: its pixels no bigger than the voxel. */
    private int coverOverview(double x, double z, int voxel) { return overview(grid.groundMetresPerBlock(x, z), voxel); }

    private static int overview(double metresPerBlock, int voxel) {
        return Mth.clamp(Mth.floor(Math.log(voxel * metresPerBlock / PIXEL_METRES) / Math.log(2)), 0, WorldCoverSource.MAX_OVERVIEW);
    }

    private int coverAt(double x, double z, int voxel) { return coverAt(x, z, voxel, shoreV2(voxel)); }

    /** The cover of a point, with the waterline of shore v2, or of v1 for null. */
    private int coverAt(double x, double z, int voxel, @Nullable EarthShoreV2 coast) {
        double riverX = x + 0.5, riverZ = z + 0.5;
        double metresPerBlock = grid.groundMetresPerBlock(x, z);
        double wx = warpCoverX(x, z, voxel, metresPerBlock), wz = warpCoverZ(x, z, voxel, metresPerBlock);
        x = wx;
        z = wz;
        int overview = overview(metresPerBlock, voxel);
        double lat, lon;
        GeoPoint point = null;
        if (mercator != null) {
            lat = mercator.latitude(z + 0.5);
            if (Double.isNaN(lat)) return WorldCoverSource.NO_DATA;
            lon = mercator.longitude(x + 0.5);
        } else {
            point = grid.tryGeographic(x + 0.5, z + 0.5);
            if (point == null) return WorldCoverSource.NO_DATA;
            lat = point.latitude();
            lon = point.longitude();
        }
        int code = cover.code(lat, lon, overview);
        if (coast != null && !coast.oneSided(cover, lat, lon, overview)) {
            double[] pixel = coastPixel(coast, riverX, riverZ, overview, code);
            if (pixel != null) {
                point = new GeoPoint(lat = pixel[0], lon = pixel[1]);
                code = cover.code(lat, lon, overview);
            }
        }
        boolean mappedWater = code == WorldCoverSource.WATER;
        if (mappedWater) {
            if (iceWater(x, z, overview, metresPerBlock)) return WorldCoverSource.SNOW_AND_ICE;
            // Stray water is told by a survey of the ground round it on fine tiles: a quick stand-in leaves it water.
            if (voxel <= STRAY_VOXEL && !quick()) {
                if (point == null) point = new GeoPoint(lat, lon);
                code = strayWater(x, z, point);
            }
            // As far as lakes are. Farther off hardly any of it shows, and every shore in sight would take the finest tiles. The ground under a
            // patch is asked before the river map, which is traced from many files, so level country is not asked for that. Nothing coarser
            // may stand in for it: the survey's relief leaves out a lone rock or tower on a plain.
            if (code == WorldCoverSource.WATER && loneWater != null && voxel <= LAKE_VOXEL && !quick()) {
                double latitude = lat, longitude = lon;
                Integer land = certain(() -> loneWater.cover(latitude, longitude));
                if (land != null) code = land;
            }
            if (code == WorldCoverSource.WATER) return code;
        }
        // The river map traces each river down fine tiles and the surface water: a quick stand-in shows only the rivers the land cover kept.
        if (quick()) return code;
        // Keep surveyed centre lines on their real course. The cover noise would break narrow bends.
        if (surveyedRivers && voxel <= RIVER_VOXEL && code != WorldCoverSource.NO_DATA && code != WorldCoverSource.SNOW_AND_ICE
                && EstonianRivers.contains(grid, riverX, riverZ, voxel)) return RIVER;
        if (mappedWater) return code;
        if (coast != null && (code == WorldCoverSource.BARE || code == WorldCoverSource.MANGROVES)) {
            // Tidal sand and mangrove are water now and then, so the river map edges it, and v1's wandering frays the coast: this is gentler.
            double px = riverX + 2.5 * shoreNoise(riverZ / 19.0, riverX / 19.0), pz = riverZ + 2.5 * shoreNoise(riverX / 19.0 + 31.7, riverZ / 19.0);
            if (mercator != null) { lat = mercator.latitude(pz); lon = mercator.longitude(px); }
            else if (grid.tryGeographic(px, pz) instanceof GeoPoint here) { lat = here.latitude(); lon = here.longitude(); }
            point = null;
        }
        // Narrow rivers the land cover lost, read at the same wandering point so their banks curve too. Not in marsh:
        // herbaceous wetland, as the Everglades' sawgrass, the Pantanal's or the Sudd's, stands in water for part of
        // the year, and the river map traced its sheet flood as a mesh of channels that joined the sea and drowned it.
        if (rivers != null && voxel <= RIVER_VOXEL && code != WorldCoverSource.NO_DATA && code != WorldCoverSource.SNOW_AND_ICE
                && code != WorldCoverSource.WETLAND
                && rivers.strength(lat, lon) >= RiverMap.EDGE && !falseRiver(lat, lon)) {
            // Landsat optical water masks (JRC GSW) falsely classify pitch-black bare volcanic basalt and crater-wall
            // shadows as intermittent water even where 10 m ESA WorldCover sees bare rock and elevation drainage sees
            // no valley stream (e.g. Kilauea caldera). Keep real lakes/rivers mapped as WATER by WorldCover and
            // genuine drainage-backed volcanic valley streams.
            if (hydrologyV2 && code == WorldCoverSource.BARE && !rivers.drained(lat, lon) && volcanic(Mth.floor(x), Mth.floor(z))) {
                return code;
            }
            if (seaFloor != null && spit(riverX - 0.5, riverZ - 0.5, voxel, lat, lon, code)) return code;
            if (code != WorldCoverSource.BUILT_UP) return RIVER;
            if (point == null) point = new GeoPoint(lat, lon);
            if (narrowRiver(point) && !climbingTownRiver(x, z, point)) return RIVER;
        }
        return code;
    }

    /** Blocks between the samples {@link #climbingTownRiver} reads, and across the tiles it reads them in at once. */
    private static final int TOWN_STEP = 8, TOWN_TILE = 256;
    /** Blocks along a town's river within which its level may not climb {@value #TOWN_CLIMB} metres. */
    private static final int TOWN_REACH = 300;
    private static final double TOWN_CLIMB = 6;
    /** Per {@value #TOWN_TILE}-block tile, the samples of town river water whose level climbs, as far as they have been read. */
    final HydroCache<long[]> townClimbs = new HydroCache<>(1 << 10, age);
    private final ConcurrentHashMap<Long, CompletableFuture<long[]>> townClimbsInFlight = new ConcurrentHashMap<>();
    static final long[] NO_CLIMB = new long[0];

    /**
     * Whether a narrow river among buildings ({@link #narrowRiver}) climbs: its level, joined
     * through the river map's water among buildings, rises or falls {@value #TOWN_CLIMB} metres
     * within {@value #TOWN_REACH} blocks, and no stream drained from the elevation runs there. Water
     * lies level; a town's canals, as Amsterdam's, Venice's, Bangkok's klongs or London's Regent's
     * Canal, hold within a few metres over such a stretch, locks and all. But the surface water
     * record reads the shadows in a skyscraper district's street canyons as faint water too, and
     * where the district stands on a hill the river map's lines climb it street by street: over
     * Sydney's CBD, Hong Kong's Central and the edges of Chicago's Loop they rose ten to thirty
     * metres in a few hundred, and their water stood in trenches cut across the slope or spilled
     * over the streets beside them. A stream down such a hill drains ground above it, and keeps.
     */
    private boolean climbingTownRiver(double x, double z, GeoPoint point) {
        if (rivers.drained(point.latitude(), point.longitude())) return false;
        int ix = Mth.floor(x), iz = Mth.floor(z);
        int tx = Math.floorDiv(ix, TOWN_TILE), tz = Math.floorDiv(iz, TOWN_TILE);
        long[] climbs = townClimbs(tx, tz);
        // The samples round the column, nearest first: the first among town river water decides.
        int per = TOWN_TILE / TOWN_STEP, half = (per * per + 63) / 64;
        int si = Math.floorDiv(ix - tx * TOWN_TILE + TOWN_STEP / 2, TOWN_STEP), sj = Math.floorDiv(iz - tz * TOWN_TILE + TOWN_STEP / 2, TOWN_STEP);
        for (int ring = 0; ring <= 2; ring++) {
            boolean any = false, climbing = false;
            for (int dj = -ring; dj <= ring; dj++) for (int di = -ring; di <= ring; di++) {
                if (Math.max(Math.abs(di), Math.abs(dj)) != ring) continue;
                int a = si + di, b = sj + dj;
                // Samples past this tile's edge are read from the tile they lie in.
                int ax = tx * TOWN_TILE + a * TOWN_STEP, bz = tz * TOWN_TILE + b * TOWN_STEP;
                int otx = Math.floorDiv(ax, TOWN_TILE), otz = Math.floorDiv(bz, TOWN_TILE);
                long[] bits = otx == tx && otz == tz ? climbs : townClimbs(otx, otz);
                if (bits == NO_CLIMB) continue;
                int k = (Math.floorMod(bz, TOWN_TILE) / TOWN_STEP) * per + Math.floorMod(ax, TOWN_TILE) / TOWN_STEP;
                if ((bits[half + (k >> 6)] >>> (k & 63) & 1) == 0) continue;
                any = true;
                if ((bits[k >> 6] >>> (k & 63) & 1) != 0) climbing = true;
            }
            if (any) return climbing;
        }
        return false;
    }

    /**
     * A tile's samples, {@value #TOWN_STEP} blocks apart: which are town river water whose level
     * climbs ({@link #climbingTownRiver}), then which are town river water at all, as bits; or
     * {@link #NO_CLIMB} where none climbs.
     */
    private long[] townClimbs(int tx, int tz) {
        long key = arrivalKey(tx, tz, floorArrivals());
        long[] known = townClimbs.get(key);
        if (known != null) return known;
        int made = age();
        return singleFlight(townClimbsInFlight, flight(key, made), () -> {
            long[] cached = townClimbs.get(key);
            if (cached != null) return cached;
            long[] computed = computeTownClimbs(tx, tz);
            townClimbs.put(key, computed, made);
            return computed;
        });
    }

    private long[] computeTownClimbs(int tx, int tz) {
        int per = TOWN_TILE / TOWN_STEP, reach = TOWN_REACH / TOWN_STEP, side = per + 2 * reach;
        int x0 = tx * TOWN_TILE - reach * TOWN_STEP, z0 = tz * TOWN_TILE - reach * TOWN_STEP;
        boolean[] town = new boolean[side * side];
        boolean any = false;
        // The tile's own samples first: with no town river water there, there is nothing to read round it.
        for (int pass = 0; pass < 2; pass++) {
            for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                boolean inside = i >= reach && i < reach + per && j >= reach && j < reach + per;
                if (inside != (pass == 0)) continue;
                GeoPoint at = grid.tryGeographic(x0 + i * TOWN_STEP + 0.5, z0 + j * TOWN_STEP + 0.5);
                if (at == null || cover.code(at.latitude(), at.longitude(), 0) != WorldCoverSource.BUILT_UP) continue;
                if (rivers.strength(at.latitude(), at.longitude()) < RiverMap.EDGE || !narrowRiver(at)) continue;
                town[j * side + i] = true;
                if (inside) any = true;
            }
            if (!any) return NO_CLIMB;
        }
        float[] level = new float[side * side];
        for (int k = 0; k < level.length; k++) {
            if (!town[k]) continue;
            int x = x0 + k % side * TOWN_STEP, z = z0 + k / side * TOWN_STEP;
            level[k] = groundNode(Math.floorDiv(x, RIVER_NODE), Math.floorDiv(z, RIVER_NODE));
        }
        return climbingSamples(town, level, side, reach, TOWN_CLIMB);
    }

    /**
     * Of a square of samples {@code side} across, a tile's own in the middle with {@code reach} of
     * margin all round: which of the tile's town river samples have water joined to them, eight
     * ways round through town river samples within {@code reach} samples, whose levels span
     * {@code climb} metres or more; then which are town river samples at all, as bits. Or
     * {@link #NO_CLIMB} where none climbs.
     */
    static long[] climbingSamples(boolean[] town, float[] level, int side, int reach, double climb) {
        int per = side - 2 * reach, half = (per * per + 63) / 64;
        long[] bits = new long[2 * half];
        boolean climbs = false;
        it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue = new it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue();
        java.util.BitSet seen = new java.util.BitSet(side * side);
        for (int j = reach; j < reach + per; j++) for (int i = reach; i < reach + per; i++) {
            int start = j * side + i;
            if (!town[start]) continue;
            int k = (j - reach) * per + i - reach;
            bits[half + (k >> 6)] |= 1L << (k & 63);
            float low = level[start], high = low;
            seen.clear();
            seen.set(start);
            queue.enqueue(start);
            while (!queue.isEmpty()) {
                int c = queue.dequeueInt(), ci = c % side, cj = c / side;
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                    int a = ci + di, b = cj + dj;
                    if (a < 0 || b < 0 || a >= side || b >= side) continue;
                    if ((a - i) * (a - i) + (b - j) * (b - j) > reach * reach) continue;
                    int m = b * side + a;
                    if (!town[m] || seen.get(m)) continue;
                    seen.set(m);
                    low = Math.min(low, level[m]);
                    high = Math.max(high, level[m]);
                    queue.enqueue(m);
                }
            }
            if (high - low >= climb) {
                bits[k >> 6] |= 1L << (k & 63);
                climbs = true;
            }
        }
        return climbs ? bits : NO_CLIMB;
    }

    /** Surface water pixels either side of a river among buildings within which it must reach its banks. */
    private static final double TOWN_RIVER = 2;

    /**
     * Whether the river map's water at a point among buildings is a narrow river: it reaches its
     * banks within {@value #TOWN_RIVER} of the surface water record's pixels on both sides of some
     * line through the point, east and west, north and south or either diagonal, and so does it
     * as far along the river either way. The record sees a town's canals and streams as thin
     * lines, but the shadows of its tall buildings as broad faint patches, which the map traced as
     * rivers and lakes a few hundred metres wide winding across Manhattan's Midtown, Chicago's
     * Loop, Hong Kong's Central and Tokyo's Marunouchi; looking along the river as well keeps
     * the rims of those patches, narrow only along their edges, from standing as crescents.
     */
    private boolean narrowRiver(GeoPoint point) {
        double reach = TOWN_RIVER / io.earthplatform.geography.globe.SurfaceWaterSource.PIXELS_PER_DEGREE;
        double latitude = point.latitude(), longitude = point.longitude();
        int across = narrowAxis(latitude, longitude, reach);
        if (across < 0) return false;
        int along = (across + 2) % 4;
        for (int side = -1; side <= 1; side += 2) {
            double la = latitude + side * RING_Z[along] * reach, lo = longitude + side * RING_X[along] * reach;
            if (rivers.strength(la, lo) >= RiverMap.EDGE && narrowAxis(la, lo, reach) < 0) return false;
        }
        return true;
    }

    /** The first of {@link #RING_X}'s four lines through a point along which the river map's water reaches its banks within a reach (degrees) on both sides, or -1. */
    private int narrowAxis(double latitude, double longitude, double reach) {
        for (int k = 0; k < 4; k++) {
            double north = RING_Z[k] * reach, east = RING_X[k] * reach;
            if (rivers.strength(latitude + north, longitude + east) < RiverMap.EDGE
                    && rivers.strength(latitude - north, longitude - east) < RiverMap.EDGE) return k;
        }
        return -1;
    }

    /** Most WorldCover pixels a patch of water mapped on a slope ({@link #strayWater}) holds: about fifty hectares. */
    private static final int STRAY_PIXELS = 5000;
    /** Pixels round a water cell a patch may reach out to and still be judged whole there. */
    private static final int STRAY_MARGIN = 40;
    /**
     * How far the ground under a stray patch rises across its middle half, in metres; how far across
     * most of it, per metre of its width; and how far the ground falls away below it, in metres.
     */
    private static final double STRAY_RISE = 6, STRAY_GRADE = 0.1, STRAY_FALL = 15;
    /** Rings round a patch's lowest pixel, in metres, along which {@link #strayCell} looks for the ground falling away. */
    private static final double[] STRAY_RINGS = {30, 60, 100};
    /** Widest voxel that looks for stray patches; wider ones read coarse overviews that blur them away. */
    private static final int STRAY_VOXEL = 8;
    /** Least range of a water cell's ground, in metres, for it to hold stray patches: flat country has no slopes to hang them on. */
    private static final double STRAY_RELIEF = 30;
    /** Most pixels a speck of water among buildings holds, about two hectares, and the least share of the land touching it built up. */
    private static final int TOWN_SPECK = 300;
    private static final double TOWN_SHARE = 0.6;
    /**
     * Least share of a speck's pixels the surface water record must see water at, at least
     * {@value #SEEN_WET} percent of the time, for the speck to be water: a moat or a pond, not a
     * shadow. The record sees the darkest shadows of a skyscraper district, as in Chicago's Loop, as
     * water up to two passes in three, but open water nearly always.
     */
    private static final double TOWN_WET = 0.1;
    private static final int SEEN_WET = 75;
    /** Water cells, keyed as {@link #waterCell}'s, as far as {@link #strayCell} has found their stray patches. */
    final HydroCache<Long2IntOpenHashMap> strayCells = new HydroCache<>(1 << 12, age);
    private final ConcurrentHashMap<Long, CompletableFuture<Long2IntOpenHashMap>> strayInFlight = new ConcurrentHashMap<>();

    /**
     * The cover of water mapped at a point: the land round it where the point lies in a small patch
     * of water hanging on a slope or among buildings, else water. The map reads dark rock as water: the basalt that
     * poured over the Grand Canyon's walls at Lava Falls mapped as dozens of small patches all down
     * the slopes, each stood as a pool cut into the hillside. Water lies level, and the elevation
     * under a pond, a lake or a reach of river is level or nearly so, while under these it climbs
     * the slope with the rock, which carries on falling away below them. In towns the map reads the
     * shadows of tall buildings as water too, specks a few dozen metres across that stood as dry
     * pits, and as ponds under the shore's rule raised the street round each into a square plateau,
     * as all over Tokyo's Marunouchi.
     */
    private int strayWater(double x, double z, GeoPoint point) {
        int cx = Math.floorDiv(Mth.floor(x), WATER_CELL), cz = Math.floorDiv(Mth.floor(z), WATER_CELL);
        Long2IntOpenHashMap stray = strayCell(cx, cz);
        if (stray.isEmpty()) return WorldCoverSource.WATER;
        return stray.getOrDefault(pixelKey(row(point.latitude()), column(point.longitude())), WorldCoverSource.WATER);
    }

    /**
     * How often, in percent, the surface water record sees the water on both sides of a {@link #spit}; how far off, in
     * its pixels, that water begins, and how much farther out it still is; and the least height, in
     * metres, of such ground over the sea.
     */
    private static final int SPIT_WATER = 40, SPIT_NEAR = 8, SPIT_WIDE = 6;
    private static final double SPIT_HEIGHT = 1;
    /** The same of sand that slopes to the sea, and of ground the record saw wet up to so many percent of the time: what tides and storms wash. */
    private static final double BEACH_HEIGHT = 1.2;
    private static final int BEACH_WET = 5, BEACH_TIDES = 30, BEACH_SEA = 80;
    /** Steps the eight ways round, in turn; those south and north are the same a quarter on. */
    private static final int[] COMPASS_X = {1, 1, 0, -1, -1, -1, 0, 1};

    /**
     * Whether a river the river map draws over land runs down the middle of a spit, a bar or a causeway. The map closes gaps
     * of a few pixels between water in line, so that trees do not cut a river in pieces, and closed the ground between two
     * seas the same way: a channel ran lengthwise down every strip some fifty to a hundred metres wide, as from Lynn to
     * Nahant. Such ground stands clear of the water, lies between wide water on two opposite sides, and is part of a core two
     * pixels across that the record never saw under water, as no bridge's deck is, or is a beach. A stream's own channel stays.
     */
    private boolean spit(double x, double z, int voxel, double lat, double lon, int code) {
        if (waterRecord == null) return false;
        int px = Mth.floor((lon + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE), pz = Mth.floor((SurfaceWaterSource.NORTH - lat) * SurfaceWaterSource.PIXELS_PER_DEGREE);
        int asOf = mapArrivals.getAsInt();
        try {
            double height = neverWet(px, pz, 0) ? SPIT_HEIGHT
                    : code == WorldCoverSource.BARE && (neverWet(px, pz, BEACH_WET) || beach(px, pz)) && !channel(px, pz) ? BEACH_HEIGHT : Double.NaN;
            return plain[zoom(Math.max(1, Integer.numberOfTrailingZeros(voxel)))].metres(x + 0.5, z + 0.5) >= height && betweenWater(px, pz) && !rivers.drained(lat, lon);
        } catch (RefusedDataException refused) {
            // As shadedSlope: the older rule stands for now, and the ground is made anew once the file has come.
            if (coverSlopes == null || Thread.currentThread().isInterrupted()) throw refused;
            lacksMap(asOf);
            return false;
        }
    }

    /** Whether wide water lies close by on two opposite sides of a pixel of the surface water record. */
    private boolean betweenWater(int px, int pz) {
        for (int k = 0; k < 4; k++)
            if (wideWater(px, pz, RING_STEP_X[k], RING_STEP_Z[k]) && wideWater(px, pz, -RING_STEP_X[k], -RING_STEP_Z[k])) return true;
        return false;
    }

    /** Whether a pixel is wet much of the time because the tides come up to it: every one from it to the water, over a broad front, is at least as wet. A creek has drier ground beside it. */
    private boolean beach(int px, int pz) {
        int own = waterRecord.certainOccurrence(px, pz), front = 0;
        if (own < BEACH_TIDES || own >= BEACH_SEA) return false;
        for (int k = 0; k < 10 && front < 3; k++) {
            int dx = COMPASS_X[k & 7], dz = COMPASS_X[k + 2 & 7], out = 1, wet;
            while ((wet = waterRecord.certainOccurrence(px + dx * out, pz + dz * out)) >= own && wet < BEACH_SEA && out < SPIT_NEAR) out++;
            front = wet >= BEACH_SEA ? front + 1 : 0;
        }
        return front >= 3;
    }

    /** Pixels a narrow channel is wide at most, and along which one is followed from a bar's middle to the water. */
    private static final int CHANNEL_WIDE = 3, CHANNEL_LONG = 24;

    /**
     * Whether a pixel lies in a narrow channel through a bar: a trace a few pixels wide, wet at least twice as often as the ground on both
     * sides of it, that can be followed both ways to the water. The tide runs through such an inlet, though the record saw its
     * sand under water only a few times.
     */
    private boolean channel(int px, int pz) {
        if (waterRecord.certainOccurrence(px, pz) == 0) return false;
        for (int k = 0; k < 4; k++)
            if (narrow(px, pz, COMPASS_X[k + 2 & 7], COMPASS_X[k + 4 & 7]) && leadsToWater(px, pz, k) && leadsToWater(px, pz, k + 4)) return true;
        return false;
    }

    /** Whether ground wet no more than half as often lies on both sides of a pixel, no farther apart than a channel is wide. */
    private boolean narrow(int px, int pz, int dx, int dz) {
        int drier = waterRecord.certainOccurrence(px, pz) / 2, apart = 0;
        for (int side = -1; side <= 1; side += 2) {
            int out = 1;
            while (waterRecord.certainOccurrence(px + side * dx * out, pz + side * dz * out) > drier) if (++out + apart > CHANNEL_WIDE + 1) return false;
            apart += out;
        }
        return apart <= CHANNEL_WIDE + 1;
    }

    /**
     * Whether a trace runs on from a pixel, one way of the compass or a step to either side of it, to water. At its mouth it may widen,
     * and it may be drier than where it was begun: an inlet is driest at its sill.
     */
    private boolean leadsToWater(int px, int pz, int way) {
        int wide = 0;
        for (int step = 0; step < CHANNEL_LONG; step++) {
            int most = -1, next = 0;
            // Straight on before either side.
            for (int turn = 0; turn < 3; turn++) {
                int to = way + (turn == 2 ? -1 : turn) & 7, wet = waterRecord.certainOccurrence(px + COMPASS_X[to], pz + COMPASS_X[to + 2 & 7]);
                if (wet > most) { most = wet; next = to; }
            }
            if (most >= SPIT_WATER) return true;
            if (most < 1) return false;
            px += COMPASS_X[next];
            pz += COMPASS_X[next + 2 & 7];
            wide = narrow(px, pz, COMPASS_X[way + 2 & 7], COMPASS_X[way + 4 & 7]) ? 0 : wide + 1;
            if (wide > 2) return false;
        }
        return false;
    }

    private boolean wideWater(int px, int pz, int dx, int dz) {
        for (int near = 1; near <= SPIT_NEAR; near++) {
            boolean water = true;
            for (int out = 0; out <= SPIT_WIDE && water; out += SPIT_WIDE / 2)
                water = waterRecord.certainOccurrence(px + dx * (near + out), pz + dz * (near + out)) >= SPIT_WATER;
            if (water) return true;
        }
        return false;
    }

    /**
     * Whether a pixel of the surface water record is one of some two by two that never were under water, or no more than {@code most}
     * percent of the time. A cut or a creek of a pixel's width, seen wet but a few times, stays, however dry the ground beside it.
     */
    private boolean neverWet(int px, int pz, int most) {
        for (int j = -1; j <= 0; j++) for (int i = -1; i <= 0; i++)
            if (waterRecord.certainOccurrence(px + i, pz + j) <= most && waterRecord.certainOccurrence(px + i + 1, pz + j) <= most
                    && waterRecord.certainOccurrence(px + i, pz + j + 1) <= most && waterRecord.certainOccurrence(px + i + 1, pz + j + 1) <= most) return true;
        return false;
    }

    private static long row(double latitude) { return (long) Math.floor((90 - latitude) * WorldCoverSource.PIXELS_PER_DEGREE); }
    private static long column(double longitude) { return (long) Math.floor((longitude + 180) * WorldCoverSource.PIXELS_PER_DEGREE); }
    private static long pixelKey(long row, long column) {
        return row << 32 | Math.floorMod(column, 360L * WorldCoverSource.PIXELS_PER_DEGREE);
    }

    /**
     * A water cell's stray patches, found once: every patch of full-resolution water pixels that
     * lies wholly within the cell and a margin round it, holds no more than {@value #STRAY_PIXELS}
     * pixels, and whose ground rises at least {@value #STRAY_RISE} m across its middle half and a
     * tenth of its width across most of it, then falls more than {@value #STRAY_FALL} m below its
     * lowest pixel within a hundred metres of it, where the cell's ground ranges at least
     * {@value #STRAY_RELIEF} m; or that holds no more than {@value #TOWN_SPECK} pixels with most of
     * the land touching it built up, where the surface water record, years of satellite passes,
     * seldom saw water. Each of its pixels takes the class most of the land pixels touching the
     * patch have. Larger water, as rivers and the sea, always stays; so do a creek's reach at a
     * falls' lip, mostly level, a river's below a falls, at the bottom, a pond in a town's park,
     * among trees and grass, and a moat or a pond among buildings that the record sees.
     */
    private Long2IntOpenHashMap strayCell(int cx, int cz) {
        long key = arrivalKey(cx, cz, floorArrivals());
        Long2IntOpenHashMap known = strayCells.get(key);
        if (known != null) return known;
        int made = age();
        return singleFlight(strayInFlight, flight(key, made), () -> {
            Long2IntOpenHashMap cached = strayCells.get(key);
            if (cached != null) return cached;
            Long2IntOpenHashMap computed = computeStrayCell(cx, cz);
            strayCells.put(key, computed, made);
            return computed;
        });
    }

    Long2IntOpenHashMap computeStrayCell(int cx, int cz) {
        double minLat, maxLat, minLon, maxLon;
        if (mercator != null) {
            GeoPoint a = mercator.geographic(cx * (double) WATER_CELL, cz * (double) WATER_CELL);
            GeoPoint b = mercator.geographic((cx + 1) * (double) WATER_CELL, (cz + 1) * (double) WATER_CELL);
            minLat = Math.min(a.latitude(), b.latitude());
            maxLat = Math.max(a.latitude(), b.latitude());
            minLon = Math.min(a.longitude(), b.longitude());
            maxLon = Math.max(a.longitude(), b.longitude());
        } else {
            minLat = Double.POSITIVE_INFINITY; maxLat = Double.NEGATIVE_INFINITY;
            minLon = Double.POSITIVE_INFINITY; maxLon = Double.NEGATIVE_INFINITY;
            double x0 = cx * (double) WATER_CELL, z0 = cz * (double) WATER_CELL;
            for (int j = 0; j <= 2; j++) for (int i = 0; i <= 2; i++) {
                GeoPoint p = grid.tryGeographic(x0 + i * (WATER_CELL * 0.5), z0 + j * (WATER_CELL * 0.5));
                if (p == null) continue;
                minLat = Math.min(minLat, p.latitude()); maxLat = Math.max(maxLat, p.latitude());
                minLon = Math.min(minLon, p.longitude()); maxLon = Math.max(maxLon, p.longitude());
            }
            if (!Double.isFinite(minLat) || maxLon - minLon > 180) {
                return new Long2IntOpenHashMap();
            }
        }
        long rows = 180L * WorldCoverSource.PIXELS_PER_DEGREE;
        long top = Math.max(0, row(maxLat) - STRAY_MARGIN), left = column(minLon) - STRAY_MARGIN;
        long hLong = Math.min(rows - 1, row(minLat) + STRAY_MARGIN) - top + 1;
        long right = column(maxLon) + STRAY_MARGIN, wLong = right - left + 1;
        if (mercator == null && (hLong <= 0 || wLong <= 0 || hLong * wLong > 200_000)) {
            return new Long2IntOpenHashMap();
        }
        int height = (int) hLong;
        Long2IntOpenHashMap stray = new Long2IntOpenHashMap();
        // A cell the date line crosses has its corners at both ends of the world, and was surveyed from one to
        // the other all the way round: more memory than most heaps have. Only those two ends are ever asked for.
        if (mercator != null && maxLon - minLon > 180) {
            for (long[] end : strayEnds(left, right, column(minLon), column(maxLon))) straySearch(cx, cz, top, height, end[0], end[1], stray);
        } else {
            straySearch(cx, cz, top, height, left, right, stray);
        }
        return stray;
    }

    /**
     * The two ends of a date-line cell's survey from column {@code left} to {@code right}, which holds the cell's
     * columns up to {@code east} and from {@code west}: each from the outer edge inward. A patch joining one of
     * those columns to an end's inner cut has over {@value #STRAY_PIXELS} pixels, water either way, so every
     * patch that can be asked for comes out as the whole survey has it.
     */
    static long[][] strayEnds(long left, long right, long east, long west) {
        long reach = STRAY_MARGIN + STRAY_PIXELS + 2;
        return new long[][]{{left, east + reach}, {west - reach, right}};
    }

    /** Adds to {@code stray} the patches of one window of pixels, columns {@code left} to {@code right}. */
    void straySearch(int cx, int cz, long top, int height, long left, long right, Long2IntOpenHashMap stray) {
        int width = (int) (right - left + 1);
        double ppd = WorldCoverSource.PIXELS_PER_DEGREE;
        byte[] codes = new byte[width * height];
        for (int j = 0; j < height; j++) for (int i = 0; i < width; i++)
            codes[j * width + i] = (byte) cover.code(90 - (top + j + 0.5) / ppd, (left + i + 0.5) / ppd - 180, 0);
        boolean[] seen = new boolean[codes.length];
        int[] patch = new int[STRAY_PIXELS + 1];
        int[] queue = new int[codes.length];
        GlobalElevation dem = strayGround;
        boolean hilly = waterCell(cx, cz).relief() >= STRAY_RELIEF;
        for (int start = 0; start < codes.length; start++) {
            if (seen[start] || codes[start] != (byte) WorldCoverSource.WATER) continue;
            // The patch through this pixel, joined at edges and corners.
            int head = 0, tail = 0, size = 0;
            boolean whole = true;
            queue[tail++] = start;
            seen[start] = true;
            while (head < tail) {
                int p = queue[head++], i = p % width, j = p / width;
                if (size <= STRAY_PIXELS) patch[size] = p;
                size++;
                if (i == 0 || j == 0 || i == width - 1 || j == height - 1) whole = false;
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                    int ni = i + di, nj = j + dj, n = nj * width + ni;
                    if (ni < 0 || nj < 0 || ni >= width || nj >= height || seen[n] || codes[n] != (byte) WorldCoverSource.WATER) continue;
                    seen[n] = true;
                    queue[tail++] = n;
                }
            }
            if (!whole || size > STRAY_PIXELS) continue;
            // The land round it decides what it is.
            int[] votes = new int[256];
            int best = WorldCoverSource.NO_DATA, land = 0;
            for (int k = 0; k < size; k++) {
                int i = patch[k] % width, j = patch[k] / width;
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                    int ni = i + di, nj = j + dj;
                    if (ni < 0 || nj < 0 || ni >= width || nj >= height) continue;
                    int c = codes[nj * width + ni] & 0xFF;
                    if (c == WorldCoverSource.WATER || c == WorldCoverSource.NO_DATA) continue;
                    land++;
                    if (++votes[c] > votes[best]) best = c;
                }
            }
            if (best == WorldCoverSource.NO_DATA) continue;
            if (size <= TOWN_SPECK && rivers != null && votes[WorldCoverSource.BUILT_UP] >= TOWN_SHARE * land && !recorded(patch, size, top, left, width)) {
                for (int k = 0; k < size; k++) stray.put(pixelKey(top + patch[k] / width, left + patch[k] % width), WorldCoverSource.BUILT_UP);
                continue;
            }
            if (!hilly) continue;
            double[] ground = new double[size];
            int north = height, south = 0, west = width, east = 0;
            double lowest = Double.MAX_VALUE, lowX = 0, lowZ = 0;
            for (int k = 0; k < size; k++) {
                int i = patch[k] % width, j = patch[k] / width;
                double[] b = grid.toBlock(90 - (top + j + 0.5) / ppd, (left + i + 0.5) / ppd - 180);
                double bx = b[0], bz = b[1];
                ground[k] = dem.metres(bx, bz);
                if (ground[k] < lowest) { lowest = ground[k]; lowX = bx; lowZ = bz; }
                north = Math.min(north, j); south = Math.max(south, j); west = Math.min(west, i); east = Math.max(east, i);
            }
            Arrays.sort(ground);
            double pixel = 1 / ppd * Math.PI / 180 * 6_371_008.8, latitude = 90 - (top + (north + south) / 2.0) / ppd;
            double across = Math.hypot((south - north + 1) * pixel, (east - west + 1) * pixel * Math.cos(Math.toRadians(latitude)));
            if (ground[size * 3 / 4] - ground[size / 4] < STRAY_RISE || ground[size * 9 / 10] - ground[size / 10] < STRAY_GRADE * across) continue;
            double metresPerBlock = grid.groundMetresPerBlock(lowX, lowZ), below = lowest;
            for (double ring : STRAY_RINGS) for (int d = 0; d < 8; d++)
                below = Math.min(below, dem.metres(lowX + RING_X[d] * ring / metresPerBlock, lowZ + RING_Z[d] * ring / metresPerBlock));
            if (below > lowest - STRAY_FALL) continue;
            for (int k = 0; k < size; k++) stray.put(pixelKey(top + patch[k] / width, left + patch[k] % width), best);
        }
    }

    /** Whether the surface water record saw water often under at least {@value #TOWN_WET} of a patch's pixels. */
    private boolean recorded(int[] patch, int size, long top, long left, int width) {
        double ppd = WorldCoverSource.PIXELS_PER_DEGREE;
        int wet = 0;
        for (int k = 0; k < size; k++) {
            if (rivers.occurrence(90 - (top + patch[k] / width + 0.5) / ppd, (left + patch[k] % width + 0.5) / ppd - 180) >= SEEN_WET) wet++;
            if (wet >= TOWN_WET * size) return true;
        }
        return false;
    }

    /** Rings round water, in metres, that {@link #iceWater} looks along, out past a pond's far shore; none nearer than a pixel. */
    private static final double[] ICE_RINGS = {15, 30, 60, 120};
    /** Least ratio of snow to water on those rings for water among ice to be more of the ice. */
    private static final int ICE_SHARE = 2;
    /** Water cells, keyed as {@link #waterCell}'s, as far as {@link #icyCell} has found whether they hold snow or ice. */
    private final HydroCache<Boolean> icyCells = new HydroCache<>(1 << 15, age);

    /**
     * Whether water mapped on a glacier or snowfield is more of the ice. The map reads melt streaks,
     * shadowed crevasses, slush and ponds on glaciers as water, where the elevation, older than the
     * map, still has the ice's sloping surface: they stood as dark blue pools all over ones such as
     * the Khumbu, and up close as stairs of ice down the slope. It is when rings round it, out past
     * a pond's far shore, find snow and ice, three times more of it than of any land and twice as
     * much as of water. A lake beside a glacier has moraine or rock along most of its other shores,
     * and a big one has water all round, so they stay; so does the lake under a glacier's front,
     * which found the ice behind it and the lake before it, and when water came to count as ice
     * the front's water turned to ice, leaving Perito Moreno's cliff standing back from a beach.
     */
    // Package access lets focused skyline tests count accidental ice classification.
    boolean iceWater(double x, double z, int overview, double metresPerBlock) {
        // The cells are a first look at a finer overview, to spare the rings; a quick stand-in reads only its own, so goes by the rings alone.
        if (!quick() && !icyCell(Math.floorDiv(Mth.floor(x), WATER_CELL), Math.floorDiv(Mth.floor(z), WATER_CELL))) return false;
        return iceRound(x, z, overview, metresPerBlock, false);
    }

    /** The rings of {@link #iceWater}, whose data is {@code certain} or missing. */
    private boolean iceRound(double x, double z, int overview, double metresPerBlock, boolean certain) {
        int snow = 0, other = 0, water = 0;
        for (double ring : ICE_RINGS) {
            double r = Math.max(ring, PIXEL_METRES * (1 << overview)) / metresPerBlock;
            for (int i = 0; i < 8; i++) {
                GeoPoint point = grid.tryGeographic(x + 0.5 + RING_X[i] * r, z + 0.5 + RING_Z[i] * r);
                if (point == null) { water++; continue; }
                int code = certain ? cover.certainCode(point.latitude(), point.longitude(), overview) : cover.code(point.latitude(), point.longitude(), overview);
                if (code == WorldCoverSource.SNOW_AND_ICE) snow++;
                else if (code == WorldCoverSource.WATER) water++;
                else other++;
            }
        }
        return snow >= 4 && snow >= 3 * other && snow >= ICE_SHARE * water;
    }

    /** Whether a water cell holds any snow or ice, read on a coarse grid at the water survey's overview. */
    private boolean icyCell(int cx, int cz) {
        long key = ((long) cx << 32 | cz & 0xFFFFFFFFL) ^ arrivalMark();
        Boolean known = icyCells.get(key);
        if (known != null) return known;
        int made = age();
        boolean icy = false;
        double spacing = WATER_CELL / 8.0;
        for (int k = 0; k < 64 && !icy; k++) {
            GeoPoint point = grid.tryGeographic(cx * (double) WATER_CELL + (k % 8 + 0.5) * spacing, cz * (double) WATER_CELL + (k / 8 + 0.5) * spacing);
            icy = point != null && cover.code(point.latitude(), point.longitude(), WATER_OVERVIEW) == WorldCoverSource.SNOW_AND_ICE;
        }
        icyCells.put(key, icy, made);
        return icy;
    }

    /** Ring radii in blocks for {@link #wild}, each three times the last. */
    private static final int[] WILD_RINGS = {300, 900, 2700, 8100};

    /**
     * The wild cover around built-up ground, so a town's site looks like the land about it: the
     * class most of eight points on the nearest ring with any wild land agree on, or no data for
     * the climate to decide when every ring is town or water. Bare ground only counts on a ring
     * with nothing else, as a town's own lots and yards map as bare.
     */
    private int wild(double x, double z, int voxel) {
        int[] votes = new int[8];
        for (int radius : WILD_RINGS) {
            int found = 0, best = WorldCoverSource.NO_DATA, most = 0;
            boolean bare = false;
            for (int i = 0; i < 8; i++) {
                int code = cover(x + RING_X[i] * radius, z + RING_Z[i] * radius, Math.max(voxel, radius / 16));
                if (code == WorldCoverSource.BARE) bare = true;
                if (code == WorldCoverSource.BUILT_UP || code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA
                        || code == WorldCoverSource.BARE) continue;
                int same = 1;
                for (int j = 0; j < found; j++) if (votes[j] == code) same++;
                votes[found++] = code;
                if (same > most) { most = same; best = code; }
            }
            // A town in the woods becomes open parkland, not a dense forest the satellite never shows there.
            if (found > 0) return best == WorldCoverSource.TREE_COVER ? PARKLAND : best;
            if (bare) return WorldCoverSource.BARE;
        }
        return WorldCoverSource.NO_DATA;
    }

    /**
     * {@link #wild} for a town's column, asked at a point warped by tens of blocks: the rings read the map coarsely, and
     * asked at the column itself the answer changed along the coarse pixels' edges, so a town filled in as rectangles of
     * beach sand and marsh with dead straight borders. Warped, the filled-in classes meet along ragged, wandering lines.
     */
    private int townWild(int x, int z, int voxel, @Nullable Local local) {
        if (roads != null) return wildTown(x, z, voxel, local);
        double dx = warpX.getValue(x / 160.0 - 21.3, z / 160.0 + 6.2) * 48 + warpX.getValue(x / 41.0 + 3.7, z / 41.0 - 12.9) * 14,
                dz = warpZ.getValue(x / 160.0 - 21.3, z / 160.0 + 6.2) * 48 + warpZ.getValue(x / 41.0 + 3.7, z / 41.0 - 12.9) * 14;
        return wild(x + dx + grain(x, z, 0x544F57L) * 2, z + dz + grain(x, z, 0x544F5AL) * 2, voxel);
    }

    /** Cells, in blocks, a world without cities decides a town's wild cover by. */
    private static final int WILD_CELL = 64;
    /** What a point on each of {@link #WILD_RINGS} counts for, and how many of them lie near. */
    private static final int[] WILD_WEIGHTS = {3, 2, 2, 1};
    private static final int VALLEY_RINGS = 3;
    /**
     * How far over or under the green land about it, in metres, a river valley's ground goes back to green, whatever bare lots
     * lie nearer; and how far over it the land is the desert's.
     */
    private static final int VALLEY_RISE = 10, DESERT_RISE = 25;
    /**
     * Points of green lowland it takes to make a valley of a cell where the map has flooded grassland; and points of fields
     * anywhere else, where a farm or two far out in the desert are no river's plain.
     */
    private static final int VALLEY_POINTS = 2, FIELD_POINTS = 3;
    /** Zoom the farthest ring's heights are read at, some 300 m a pixel: the tiles in use reach no farther than the others'. */
    private static final int WIDE_ZOOM = 9;
    /** Most rain, in mm a year, where only a river makes a plain green, and where bare ground in the tropics is the land itself. */
    private static final int FLOOD_PLAIN_RAIN = 300, BARE_TROPICS_RAIN = 700;

    /**
     * A cell's wild cover with a vote for open bare ground and with none, and with one but none for fields; how many points are green lowland, which scrub is not,
     * and how high the middle one of them lies, and the same of the fields; and how high the cell itself lies, without roofs.
     */
    private record WildCell(int open, int green, int unfarmed, int greens, float greenHeight, int fields, float fieldHeight, float ground) {}
    private final HydroCache<Shared<WildCell>> wildCells = new HydroCache<>(1 << 16, age);
    private final ConcurrentHashMap<Long, CompletableFuture<Shared<WildCell>>> wildCellsInFlight = new ConcurrentHashMap<>();

    /** Where a column lies among the cells of a size, which blend along a wandering line: the first cell and how far into it. */
    private double townCellX(int x, int z, int size) {
        return (x + warpX.getValue(x / 160.0 - 21.3, z / 160.0 + 6.2) * 48 + warpX.getValue(x / 41.0 + 3.7, z / 41.0 - 12.9) * 14) / size - 0.5;
    }

    private double townCellZ(int x, int z, int size) {
        return (z + warpZ.getValue(x / 160.0 - 21.3, z / 160.0 + 6.2) * 48 + warpZ.getValue(x / 41.0 + 3.7, z / 41.0 - 12.9) * 14) / size - 0.5;
    }

    /**
     * {@link #townWild} in a world without cities, where the filled-in ground is all there is to see: decided by cells that
     * blend along a wandering line, so that it lies in calm stretches, near as from afar. A dry country's river valley
     * goes back to its green flood plain.
     */
    private int wildTown(int x, int z, int voxel, Local local) {
        int size = Math.max(WILD_CELL, voxel);
        double fx = townCellX(x, z, size), fz = townCellZ(x, z, size);
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz;
        ClimateZone zone = local.zone();
        boolean hot = zone == ClimateZone.HOT_DESERT || zone == ClimateZone.HOT_STEPPE
                || zone == ClimateZone.TROPICAL_DRY && local.rain() < BARE_TROPICS_RAIN;
        // Open bare ground is the land itself in a dry country only; elsewhere it is cleared or dug.
        boolean arid = hot || zone == ClimateZone.COLD_DESERT || zone == ClimateZone.COLD_STEPPE;
        int eco = ecoregion(x, z), biome = eco == 0 ? Ecoregions.NONE : Ecoregions.get().biome(eco);
        boolean parched = hot && local.rain() < FLOOD_PLAIN_RAIN;
        int[] codes = new int[4], unfarmed = new int[4];
        double valley = 0, rise = 0;
        for (int k = 0; k < 4; k++) {
            WildCell cell = wildCell(ix + (k & 1), iz + (k >> 1), size, voxel, chunkOf(x, z, voxel));
            codes[k] = arid ? cell.open : cell.green;
            unfarmed[k] = cell.unfarmed;
            if (!parched) continue;
            double share = share(k, tx, tz);
            boolean marshland = biome == Ecoregions.FLOODED_GRASSLAND && cell.greens >= VALLEY_POINTS;
            if (!marshland && cell.fields < FIELD_POINTS) continue;
            valley += share;
            rise += share * (cell.ground - (marshland ? cell.greenHeight : cell.fieldHeight));
        }
        // Along a desert's river the height tells the valley from the desert over it: a city fills the valley up to its
        // edge, and the open ground nearest to it is often the desert's.
        boolean farmed = false;
        if (valley > 0.5) {
            rise /= valley;
            if (Math.abs(rise) <= VALLEY_RISE) return FLOOD_PLAIN;
            if (rise > DESERT_RISE) return WorldCoverSource.BARE;
            farmed = rise >= -DESERT_RISE;
        }
        int code = most(codes, tx, tz, -1);
        // A farm or two far out in the desert do not make a town one: fields go by the same points and heights. Then it is
        // what else lies round it, and sand where nothing does.
        if (code == WorldCoverSource.CROPLAND && parched && !farmed && (code = most(unfarmed, tx, tz, WorldCoverSource.NO_DATA)) == WorldCoverSource.NO_DATA) return WorldCoverSource.BARE;
        if (code == WorldCoverSource.BARE || code == WorldCoverSource.CROPLAND) return code;
        // Mangroves stand at the water and sawgrass at the marsh, not wherever a town among them lies low: nor where nothing
        // but them is mapped round it, and the climate would fill it in.
        if (local.temperature() >= 10 && (biome == Ecoregions.MANGROVE && !marshNear(x, z, voxel, true)
                || biome == Ecoregions.FLOODED_GRASSLAND && !marshNear(x, z, voxel, false)))
            return code == WorldCoverSource.NO_DATA && parched ? WorldCoverSource.BARE : DRY_PARKLAND;
        return code;
    }

    /** How much the k-th of the four cells round a column counts, by how far into them it lies. */
    private static double share(int k, double tx, double tz) { return ((k & 1) == 0 ? 1 - tx : tx) * (k < 2 ? 1 - tz : tz); }

    /** Of four cells' codes the one that counts for most at a column; one code has no vote unless there is no other. */
    private static int most(int[] codes, double tx, double tz, int voteless) {
        double[] shares = new double[4];
        int most = 0;
        for (int k = 0; k < 4; k++) for (int j = 0; j <= k; j++) if (codes[j] == codes[k]) { shares[j] += share(k, tx, tz); break; }
        for (int k = 1; k < 4; k++) if (codes[k] != voteless && (codes[most] == voteless || shares[k] > shares[most])) most = k;
        return codes[most];
    }

    /** The most trees any cover {@link #wildTown} may give a column can roll, as {@link #treeRolls}: it asks no climate. */
    private int wildTownRolls(int x, int z, int ground) {
        int ix = Mth.floor(townCellX(x, z, WILD_CELL)), iz = Mth.floor(townCellZ(x, z, WILD_CELL));
        int most = Math.max(treeRolls(PARKLAND, ground, x, z), treeRolls(FLOOD_PLAIN, ground, x, z));
        for (int k = 0; k < 4; k++) {
            WildCell cell = wildCell(ix + (k & 1), iz + (k >> 1), WILD_CELL, 1, chunkOf(x, z, 1));
            int open = treeRolls(cell.open, ground, x, z), green = treeRolls(cell.green, ground, x, z);
            // Where no point has a vote the climate fills the town in, with anything.
            if (open < 0 || green < 0) return -1;
            most = Math.max(most, Math.max(Math.max(open, green), treeRolls(cell.unfarmed, ground, x, z)));
        }
        return most;
    }

    /** Cells, in blocks, and whether each has mapped marsh, or marsh or open water, within about a hundred blocks. */
    private static final int MARSH_CELL = 32;
    private final HydroCache<Shared<Boolean>> marshCells = new HydroCache<>(1 << 16, age);
    private final ConcurrentHashMap<Long, CompletableFuture<Shared<Boolean>>> marshCellsInFlight = new ConcurrentHashMap<>();

    /** Whether mapped marsh, or open water where that counts too, lies within about a hundred blocks. */
    private boolean marshNear(int x, int z, int voxel, boolean orWater) {
        int size = Math.max(MARSH_CELL, voxel);
        // Blended between cells along a wandering line, as a salt pan's are, so its edge is no grid of squares.
        double fx = x / (double) size - 0.5 + warpX.getValue(x / 47.0, z / 47.0) * 0.45, fz = z / (double) size - 0.5 + warpZ.getValue(x / 47.0, z / 47.0) * 0.45;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz, share = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++)
            if (marshCell(ix + i, iz + j, size, voxel, orWater, chunkOf(x, z, voxel))) share += (i == 0 ? 1 - tx : tx) * (j == 0 ? 1 - tz : tz);
        return share > 0.5;
    }

    private boolean marshCell(int cx, int cz, int size, int voxel, boolean orWater, long chunk) {
        long key = townKey(cx, cz, voxel) ^ (orWater ? 1L << 61 : 0);
        return townCell(marshCells, marshCellsInFlight, key, chunk, () -> {
            int x = Mth.floor((cx + 0.5) * size), z = Mth.floor((cz + 0.5) * size);
            TownCover land = new TownCover();
            for (int reach = 0; reach <= 108; reach += 36) for (int k = 0; k < (reach == 0 ? 1 : 8); k++) {
                int code = land.at(x + (int) (RING_X[k] * reach), z + (int) (RING_Z[k] * reach), voxel);
                if (orWater && code == WorldCoverSource.WATER || code == WorldCoverSource.MANGROVES || code == WorldCoverSource.WETLAND) return true;
            }
            return false;
        });
    }

    /** A cell's key among those read for voxels of a size: a quick stand-in reads other cover, and heights of its own level's zoom. */
    private long townKey(int cx, int cz, int voxel) {
        int level = previewing.get()[0];
        return ((long) level << 57 | (long) (cx & 0x3FFFFFF) << 31 | (long) (cz & 0x3FFFFFF) << 5 | Integer.numberOfTrailingZeros(voxel)) ^ arrivalMark();
    }

    /**
     * A cell kept, or made once for all who ask; made while a refused file was lacking, all who use it lack the same. The server
     * thread never waits for one, not even for one that another thread is making: its cover and heights reach kilometres past
     * the column, so it is told to ask again while another thread makes it.
     */
    private <V> V townCell(HydroCache<Shared<V>> cells, ConcurrentHashMap<Long, CompletableFuture<Shared<V>>> flights, long key, long chunk, Supplier<V> make) {
        Shared<V> known = cells.get(key);
        if (usable(known)) return known.value;
        int made = age();
        if (!"Server thread".equals(Thread.currentThread().getName())) {
            if (chunk == FAR) return shared(cells, flights, key, made, make).value;
            townsHeld.compute(chunk, (at, held) -> held == null ? new Held(1, System.nanoTime()) : new Held(held.threads + 1, held.since));
            try { return shared(cells, flights, key, made, make).value; }
            finally { townsHeld.compute(chunk, (at, held) -> held == null || held.threads == 1 ? null : new Held(held.threads - 1, held.since)); }
        }
        int level = previewing.get()[0];
        if (!flights.containsKey(flight(key, made))) Thread.ofVirtual().start(() -> {
            previewing(level);
            try { shared(cells, flights, key, made, make); }
            catch (RuntimeException later) { /* Whoever asks next meets it. */ }
        });
        throw new MissingTerrainException("The wild land round a town is not loaded yet");
    }

    /** The threads making or awaiting town cells for a chunk column, and since when, by {@link System#nanoTime}. */
    private record Held(int threads, long since) {}
    private final ConcurrentHashMap<Long, Held> townsHeld = new ConcurrentHashMap<>();
    /** How long the server thread bears with a town cell of a column it waits for: most are made in far less. */
    private static final long TOWN_PATIENCE = 5_000_000;
    /** No chunk column: that of a voxel wider than a block, which nothing near waits for. */
    private static final long FAR = Long.MIN_VALUE;
    private static long chunkOf(int x, int z, int voxel) { return voxel > 1 ? FAR : (long) (x >> 4) << 32 | (z >> 4) & 0xFFFFFFFFL; }

    /**
     * The land cover as a town's cell reads it, which notes where it has no data only because a file was refused, or where the
     * waterline may run otherwise for want of the next file, whose pixels shore v2 blurs with it. Asked once for each file.
     */
    private final class TownCover {
        private final int asOf = cover.arrivalCounter().getAsInt();
        private final it.unimi.dsi.fastutil.longs.LongArraySet asked = new it.unimi.dsi.fastutil.longs.LongArraySet(4);

        int at(double x, double z, int voxel) {
            int code = cover(x, z, voxel);
            // This thread may remember it from before the file came.
            if (code == WorldCoverSource.NO_DATA) code = water(coverAt(x, z, voxel));
            int overview;
            if (code == WorldCoverSource.NO_DATA && warpedCoverPoint(x, z, voxel) instanceof GeoPoint read)
                ask(read.latitude(), read.longitude(), coverOverview(x, z, voxel));
            if (shoreV2(voxel) == null || (overview = coverOverview(x, z, voxel)) > EarthShoreV2.WET_OVERVIEW || code != WorldCoverSource.NO_DATA && whole(x, z, voxel)) return code;
            if (!(grid.tryGeographic(x + 0.5, z + 0.5) instanceof GeoPoint point)) return code;
            double reach = (double) (EarthShoreV2.EVEN << overview) / WorldCoverSource.PIXELS_PER_DEGREE;
            for (int k = 0; k < 4; k++) ask(Mth.clamp(point.latitude() + ((k & 1) == 0 ? -reach : reach), -90, 90), point.longitude() + (k < 2 ? -reach : reach), overview);
            return code;
        }

        /** Whether the cover was told from one kind of land all round, and no waterline was looked for. Not for no data: that is read again, and a refused file reads the same. */
        private boolean whole(double x, double z, int voxel) {
            int ix = (int) x, iz = (int) z;
            return ix == x && iz == z && cellCover(coverMemo(), ix, iz, voxel) >= 0;
        }

        private void ask(double latitude, double longitude, int overview) {
            // It may have come since it was read.
            if (asked.add(coverFile(latitude, longitude)) && (refused(latitude, longitude, overview) || cover.arrivalCounter().getAsInt() != asOf)) lacksCover(asOf);
        }
    }

    /**
     * The wild cover round a cell of a town: what most of the points on the rings of {@link #wild} are, the nearer counting
     * for more, so that no single park or lawn decides. Marsh has no vote: it lies where it is mapped. Two answers, as the
     * cell knows no climate: with a vote for bare ground that lies open, not among buildings, and without.
     */
    private WildCell wildCell(int cx, int cz, int size, int voxel, long chunk) {
        int read = Math.max(16, voxel);
        return townCell(wildCells, wildCellsInFlight, townKey(cx, cz, read), chunk, () -> {
            double x = (cx + 0.5) * size, z = (cz + 0.5) * size;
            TownCover land = new TownCover();
            int[] with = new int[256], without = new int[256];
            double[] lowland = new double[WILD_RINGS.length * 16], field = new double[WILD_RINGS.length * 8];
            int lows = 0, fields = 0;
            int open = WorldCoverSource.NO_DATA, unfarmed = WorldCoverSource.NO_DATA, green = WorldCoverSource.NO_DATA;
            // The tiles as they are: no roofs stand where the map shows green land, and working out the ground under a town
            // for every cell the far terrain reaches would cost more than all else here.
            GlobalElevation dem = survey(FAR_ZOOM);
            for (int ring = 0; ring < WILD_RINGS.length; ring++) {
                int radius = WILD_RINGS[ring], pixel = Math.max(16, Integer.highestOneBit(radius / 16)), width = Math.max(read, pixel);
                // As far as near by: a coarse voxel's own reach would find a town beside half the desert's points.
                int lots = Math.max(40, pixel * 2);
                boolean near = ring < VALLEY_RINGS;
                int nearLows = lows;
                for (int i = 0; i < 8; i++) {
                    double px = x + RING_X[i] * radius, pz = z + RING_Z[i] * radius;
                    int code = land.at(px, pz, width);
                    if (code == WorldCoverSource.BUILT_UP || code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA
                            || code == WorldCoverSource.WETLAND || code == WorldCoverSource.MANGROVES) continue;
                    boolean bare = code == WorldCoverSource.BARE;
                    if (bare && inTown(land::at, px, pz, lots, width)) continue;
                    // A town in the woods becomes open parkland, as in wild().
                    if (code == WorldCoverSource.TREE_COVER) code = PARKLAND;
                    if ((with[code] += WILD_WEIGHTS[ring]) > with[open]) open = code;
                    if (code != WorldCoverSource.CROPLAND && with[code] > with[unfarmed]) unfarmed = code;
                    if (bare) continue;
                    if ((without[code] += WILD_WEIGHTS[ring]) > without[green]) green = code;
                    if (code == WorldCoverSource.SHRUBLAND) continue;
                    double height = (near ? dem : survey(WIDE_ZOOM)).metres(px, pz);
                    lowland[lows++] = height;
                    if (code == WorldCoverSource.CROPLAND) field[fields++] = height;
                }
                // The land near by says best how high the valley lies.
                if (!near && nearLows >= VALLEY_POINTS) lows = nearLows;
            }
            // In the midst of a big city between river and desert too few may be found: look between those points as well.
            int eco = lows < VALLEY_POINTS ? ecoregion(Mth.floor(x), Mth.floor(z)) : 0;
            if (eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.FLOODED_GRASSLAND) for (int ring = VALLEY_RINGS - 1; ring < WILD_RINGS.length && lows < VALLEY_POINTS; ring++) {
                int radius = WILD_RINGS[ring], width = Math.max(read, Integer.highestOneBit(radius / 16));
                for (int i = 0; i < 8; i++) {
                    double angle = (i + 0.5) * Math.PI / 4, px = x + Math.cos(angle) * radius, pz = z + Math.sin(angle) * radius;
                    int code = land.at(px, pz, width);
                    if (code == WorldCoverSource.TREE_COVER || code == WorldCoverSource.GRASSLAND || code == WorldCoverSource.CROPLAND)
                        lowland[lows++] = (ring < VALLEY_RINGS ? dem : survey(WIDE_ZOOM)).metres(px, pz);
                }
            }
            return new WildCell(open, green, unfarmed, lows, middle(lowland, lows), fields, middle(field, fields), (float) lowGround(dem, x, z));
        });
    }

    private static float middle(double[] heights, int count) {
        Arrays.sort(heights, 0, count);
        return count == 0 ? 0 : (float) heights[(count - 1) / 2];
    }

    /**
     * The ground round a point as low as its streets and yards, in metres, from tiles that read the roofs too: so a town's
     * height is the same at every level, where the columns' own have the roofs in them from {@value #PLAIN_VOXEL} blocks a voxel on.
     */
    private static double lowGround(GlobalElevation dem, double x, double z) {
        double[] all = new double[STREET_RINGS.length * 8 + 1];
        int n = 0;
        all[n++] = dem.metres(x, z);
        for (int reach : STREET_RINGS) for (int k = 0; k < 8; k++) all[n++] = dem.metres(x + RING_X[k] * reach, z + RING_Z[k] * reach);
        Arrays.sort(all);
        return all[STREET_RANK];
    }

    private static final int[] STREET_RINGS = {90, 180};
    private static final int STREET_RANK = 2;

    /** Blocks either way that a column reads its ground cover from, up close. */
    private static final int GRAIN = 2;

    /** A whole number of blocks from {@code -GRAIN} to {@code GRAIN}, the same for a column every time. */
    private int grain(int x, int z, long salt) { return (int) Math.floorMod(mix(x, salt, z), 2 * GRAIN + 1) - GRAIN; }

    /**
     * The land cover class whose ground a column takes. Up close each column reads the map a block or two from itself,
     * so two classes interleave grain by grain along their border, as sand runs into marsh, instead of meeting on the
     * edge of a 10 m pixel. Water and the open sea are never taken from a neighbour: they come only from the column's
     * own reading, so no lone ground column turns into a pond.
     */
    private int groundCover(int x, int z, int voxel) {
        int code = landCover(x, z, voxel);
        if (voxel > 1) return code;
        int near = landCover(x + grain(x, z, 0x47524EL), z + grain(x, z, 0x47525AL), voxel);
        return near == WorldCoverSource.WATER || near == WorldCoverSource.NO_DATA ? code : near;
    }

    /**
     * Dry-ground land cover class: matches {@link #cover} except that when a column was only promoted to
     * {@link #RIVER} by the river map and then stripped back to dry land, returns the underlying dry WorldCover
     * class rather than {@link WorldCoverSource#WATER} so bare rock or volcanic slopes never fall back to
     * {@link #typical} climate forest.
     */
    private int landCover(int x, int z, int voxel) {
        int raw = rawCover(x, z, voxel);
        if (raw != RIVER) return raw;
        if (!hydrologyV2) return WorldCoverSource.WATER;
        return worldCoverAt(x, z, voxel);
    }

    private int worldCoverAt(double x, double z, int voxel) { return worldCoverAt(x, z, voxel, false); }

    /**
     * Asks again for the land cover of a place that seemed to have none: its server may have refused the file. If it still does, what is
     * being made lacks it. If it came in the meantime this is its answer, which memos of worlds without the sea's floor miss.
     */
    private int lateCover(int x, int z, int voxel) {
        if (quick()) return WorldCoverSource.NO_DATA;
        int[] code = {WorldCoverSource.NO_DATA};
        unlessCoverRefused(() -> {
            code[0] = worldCoverAt(x, z, voxel, true);
            return true;
        });
        return code[0];
    }

    private int worldCoverAt(double x, double z, int voxel, boolean certain) {
        double metresPerBlock = grid.groundMetresPerBlock(x, z);
        double wx = warpCoverX(x, z, voxel, metresPerBlock), wz = warpCoverZ(x, z, voxel, metresPerBlock);
        int overview = overview(metresPerBlock, voxel);
        if (mercator != null) {
            double lat = mercator.latitude(wz + 0.5);
            if (Double.isNaN(lat)) return WorldCoverSource.NO_DATA;
            return certain ? cover.certainCode(lat, mercator.longitude(wx + 0.5), overview) : cover.code(lat, mercator.longitude(wx + 0.5), overview);
        }
        GeoPoint point = grid.tryGeographic(wx + 0.5, wz + 0.5);
        if (point == null) return WorldCoverSource.NO_DATA;
        return certain ? cover.certainCode(point.latitude(), point.longitude(), overview) : cover.code(point.latitude(), point.longitude(), overview);
    }

    /** Whether bare ground lies among buildings, where it is a lot or yard rather than wild rock or sand. */
    boolean inTown(double x, double z, int voxel) {
        return inTown(this::cover, x, z, Math.max(40, voxel * 2), voxel);
    }

    @FunctionalInterface private interface CoverAt { int cover(double x, double z, int voxel); }

    private static boolean inTown(CoverAt land, double x, double z, int reach, int voxel) {
        int built = 0;
        for (int i = 0; i < 8; i += 2) if (land.cover(x + RING_X[i] * reach, z + RING_Z[i] * reach, voxel) == WorldCoverSource.BUILT_UP) built++;
        return built >= 2;
    }

    /** Blocks between the places where it is known how much of a town is built up, by level, and the share from which it is paved. */
    private static final int DENSE_CELL = 32;
    private static final double DENSE_SHARE = .4;
    /** The same in dry country, where only what the map calls built up counts: all of a desert is bare, and a freeway through it is no town. */
    private static final double DRY_SHARE = .6;
    private final HydroCache<Float> townShares = new HydroCache<>(1 << 14, age);

    /** Whether the land itself is drawn as the paved ground of a town, in streets-v4. */
    public boolean townPaved(int x, int z, int voxel) {
        if (cover == null || !plainTowns()) return false;
        int code = groundCover(x, z, voxel);
        if (code == WorldCoverSource.NO_DATA) code = lateCover(x, z, voxel);
        return (code == WorldCoverSource.BUILT_UP || code == WorldCoverSource.BARE && inTown(x, z, voxel)) && townDense(x, z, voxel);
    }

    /** Whether a place is in a wide or solid piece of developed ground in streets-v4, also where it is not developed itself. */
    boolean townGround(int x, int z, int voxel) { return cover != null && plainTowns() && townDense(x, z, voxel); }

    /**
     * Whether developed ground lies in a wide or solid piece of it, as a port, a rail yard, a car park or a town does, and not in
     * the patches of a village. By the land cover alone, for the map of buildings is not at hand everywhere the ground is.
     */
    private boolean townDense(int x, int z, int voxel) {
        int cx = Math.floorDiv(x, DENSE_CELL), cz = Math.floorDiv(z, DENSE_CELL);
        double u = (x + .5) / DENSE_CELL - cx, v = (z + .5) / DENSE_CELL - cz;
        return (1 - v) * ((1 - u) * townShare(cx, cz, voxel) + u * townShare(cx + 1, cz, voxel))
                + v * ((1 - u) * townShare(cx, cz + 1, voxel) + u * townShare(cx + 1, cz + 1, voxel)) >= DENSE_SHARE;
    }

    /** What is built up of the dry land round a place, within 128 blocks; all of it where a lot fills most of what is within 32, but in dry country. */
    private float townShare(int cx, int cz, int voxel) {
        long key = (long) (cx & 0xFFFFFFF) << 32 | (long) (cz & 0xFFFFFFF) << 4 | Integer.numberOfTrailingZeros(voxel);
        Float known = townShares.get(key);
        if (known != null) return known;
        long mark = lackMark();
        float made;
        if (dryTown(cx * DENSE_CELL, cz * DENSE_CELL)) made = (float) (built(cx, cz, 64, voxel, false) * DENSE_SHARE / DRY_SHARE);
        else {
            double wide = built(cx, cz, 64, voxel, true), solid = built(cx, cz, 16, voxel, true);
            made = (float) Math.max(wide, solid >= .8 ? 1 : 0);
        }
        if (lackMark() == mark) townShares.put(key, made);
        return made;
    }

    private double built(int cx, int cz, int apart, int voxel, boolean bare) {
        int built = 0, land = 0;
        long mark = lackMark();
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
            int x = cx * DENSE_CELL + i * apart, z = cz * DENSE_CELL + j * apart, code = cover(x, z, voxel);
            // Once is enough to have all of it made again when the map comes.
            if (code == WorldCoverSource.NO_DATA && lackMark() == mark) code = lateCover(x, z, voxel);
            if (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA) continue;
            land++;
            if (code == WorldCoverSource.BUILT_UP || bare && code == WorldCoverSource.BARE) built++;
        }
        return land == 0 ? 0 : built / (double) land;
    }

    /** Cells, in blocks, for finding whether water joins the open sea, and how many cells out a search may go. */
    private static final int SEA_CELL = 256, SEA_REACH = 512;
    /** Cells around a search's start where narrow inlets and shores are traced on the 64-block water grid (about 8 km). */
    private static final int INLET_REACH = 32;
    /** Whether each cell's water joins the open sea, as far as searches have found (only cached when unsplit). */
    final HydroCache<Boolean> openSea = new HydroCache<>(1 << 16, age);
    private final ConcurrentHashMap<Long, CompletableFuture<Boolean>> openSeaInFlight = new ConcurrentHashMap<>();

    /**
     * Whether a column under 0 m is sea though the elevation tiles mark no open sea there, as where
     * they carry real depths (the North Sea, the Baltic). WorldCover leaves the open sea without
     * data and marks coastal water, tidal flats and marsh beside it; those are sea when they join
     * the open sea. Water that never reaches it, such as the Dead Sea or the Caspian, stays a lake
     * at its own level, and other land under 0 m, such as a polder or Death Valley, stays dry.
     */
    private boolean offshore(int x, int z, double metres, int voxel) {
        if (cover == null || metres >= 0) return false;
        int code = cover(x, z, voxel);
        if (code == WorldCoverSource.NO_DATA) return true;
        boolean wet = code == WorldCoverSource.WATER
                || metres < -1 && (code == WorldCoverSource.WETLAND || code == WorldCoverSource.BARE || code == WorldCoverSource.MANGROVES)
                && shoreV2(voxel) == null;
        return wet && joinsOpenSea(x, z);
    }

    /**
     * Whether shore v2 keeps a column out of the sea though the elevation tiles mark open sea there: their mark is a
     * coarse mask in squares, and the land cover sees the ground.
     */
    private boolean mappedShore(int x, int z, int voxel) {
        if (cover == null || shoreV2(voxel) == null) return false;
        int code = cover(x, z, voxel);
        return code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA && code != WorldCoverSource.SNOW_AND_ICE;
    }

    /** Packed {@code (openMask << 16) | waterMask} for the 4x4 (64-block) samples inside sea cell {@code (cx, cz)}. */
    private int seaCellMasks(int cx, int cz) {
        long[] mask = coverWater(Math.floorDiv(cx, 4), Math.floorDiv(cz, 4));
        int words = NO_SEA.length, ox = Math.floorMod(cx, 4) * 4, w = Math.floorMod(cz, 4);
        int open = extract4x4(mask[words + w], ox);
        int water = extract4x4(mask[w] | mask[words + w], ox);
        return (open << 16) | water;
    }

    /** Extracts a 4x4 sub-grid of bits starting at column {@code ox} from four 16-bit rows packed in {@code word}. */
    private static int extract4x4(long word, int ox) {
        long s = word >>> ox;
        return (int) ((s & 0xFL)
                | ((s >>> 12) & 0xF0L)
                | ((s >>> 24) & 0xF00L)
                | ((s >>> 36) & 0xF000L));
    }

    /** 4-connected flood within a 4x4 bitmask of water samples. */
    private static int flood4x4(int seed, int water) {
        int reached = seed & water;
        for (;;) {
            int next = reached
                    | ((reached & 0x7777) << 1)
                    | ((reached & 0xEEEE) >>> 1)
                    | (reached << 4)
                    | (reached >>> 4);
            next &= water;
            if (next == reached) return reached;
            reached = next;
        }
    }

    private static boolean isWaterOrOpen(int code) { return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA; }

    /**
     * Whether a column's water joins the open sea through water, within {@value #SEA_REACH} cells.
     * Within {@value #INLET_REACH} cells of the start it traces 4-connected 64-block samples from
     * {@link #coverWater}, so narrow shoreline strips and barrier-island inlets connect without ever
     * crossing dry beaches; farther out it steps by {@value #SEA_CELL}-block cells. Only cells whose
     * whole water mask belongs to one reached component are cached in {@link #openSea}.
     */
    boolean joinsOpenSea(int x, int z) {
        if (lakeLevels != null) return followsToSea(x, z);
        int made = age();
        int spacing = WATER_CELL / WATER_SAMPLES;
        int sx = Math.floorDiv(x, spacing), sz = Math.floorDiv(z, spacing);
        int startCx = Math.floorDiv(sx, 4), startCz = Math.floorDiv(sz, 4);
        long startCell = (long) startCx << 32 | startCz & 0xFFFFFFFFL;
        int startBit = 1 << (Math.floorMod(sz, 4) * 4 + Math.floorMod(sx, 4));
        int startMasks = seaCellMasks(startCx, startCz);
        int startWater = startMasks & 0xFFFF, startOpen = startMasks >>> 16;
        if ((startBit & startOpen) != 0) return true;
        if ((startBit & startWater) != 0) {
            long cellKey = it.unimi.dsi.fastutil.HashCommon.mix(startCell) ^ arrivalMark();
            Boolean known = openSea.get(cellKey);
            if (known != null) return known;
            long sampleKey = it.unimi.dsi.fastutil.HashCommon.mix((long) sx << 32 | sz & 0xFFFFFFFFL) ^ arrivalMark();
            return singleFlight(openSeaInFlight, flight(sampleKey, made), () -> {
                Boolean cached = openSea.get(cellKey);
                if (cached != null) return cached;
                return computeJoinsOpenSea(x, z, spacing, sx, sz, startCx, startCz, startCell, startBit, true, made);
            });
        }
        return computeJoinsOpenSea(x, z, spacing, sx, sz, startCx, startCz, startCell, startBit, false, made);
    }

    private boolean computeJoinsOpenSea(int x, int z, int spacing, int sx, int sz, int startCx, int startCz,
                                        long startCell, int startBit, boolean startInWater, int made) {
        long asOf = arrivalMark();
        it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue cellQueue = new it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue();
        it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue entryQueue = new it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue();
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap seen = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap steps = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap waterMasks = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        it.unimi.dsi.fastutil.longs.LongArrayList crossed = new it.unimi.dsi.fastutil.longs.LongArrayList();
        if (startInWater) {
            cellQueue.enqueue(startCell);
            entryQueue.enqueue(startBit);
            steps.put(startCell, 0);
        } else {
            // Narrow shoreline strip or tidal flat whose 64-block sample centre fell on dry land.
            int colCode = cover(x, z, 1);
            if (colCode == WorldCoverSource.NO_DATA) return true;
            boolean columnWet = colCode == WorldCoverSource.WATER;
            int fineOverview = columnWet ? coverOverview(x, z, 1) : WATER_OVERVIEW;
            for (int dir = 0; dir < 4; dir++) {
                int nsx = sx + (dir == 0 ? 1 : dir == 1 ? -1 : 0);
                int nsz = sz + (dir == 2 ? 1 : dir == 3 ? -1 : 0);
                int ncx = Math.floorDiv(nsx, 4), ncz = Math.floorDiv(nsz, 4);
                int nbit = 1 << (Math.floorMod(nsz, 4) * 4 + Math.floorMod(nsx, 4));
                int nmasks = seaCellMasks(ncx, ncz);
                if ((nmasks & nbit) == 0) continue;
                if (columnWet && !waterBetween(x + 0.5, z + 0.5, (nsx + 0.5) * spacing, (nsz + 0.5) * spacing, fineOverview)) continue;
                if (((nmasks >>> 16) & nbit) != 0) return true;
                long ncell = (long) ncx << 32 | ncz & 0xFFFFFFFFL;
                Boolean known = openSea.get(it.unimi.dsi.fastutil.HashCommon.mix(ncell) ^ asOf);
                if (Boolean.TRUE.equals(known)) return true;
                if (Boolean.FALSE.equals(known)) continue;
                cellQueue.enqueue(ncell);
                entryQueue.enqueue(nbit);
                steps.putIfAbsent(ncell, 0);
            }
            if (cellQueue.isEmpty()) return false;
        }
        boolean found = false, cut = false;
        while (!cellQueue.isEmpty() && !found) {
            long cell = cellQueue.dequeueLong();
            int entry = entryQueue.dequeueInt();
            int cx = (int) (cell >> 32), cz = (int) cell, step = steps.get(cell);
            boolean fine = Math.max(Math.abs(cx - startCx), Math.abs(cz - startCz)) <= INLET_REACH;
            int waterMask, openMask;
            if (fine) {
                int masks = seaCellMasks(cx, cz);
                waterMask = masks & 0xFFFF;
                openMask = masks >>> 16;
            } else {
                int code = cover((double) cx * SEA_CELL + SEA_CELL / 2.0, (double) cz * SEA_CELL + SEA_CELL / 2.0, SEA_CELL);
                if (code == WorldCoverSource.NO_DATA) { found = true; break; }
                if (code != WorldCoverSource.WATER) continue;
                waterMask = 0xFFFF;
                openMask = 0;
            }
            int prev = seen.get(cell);
            int fresh = (fine ? flood4x4(entry, waterMask) : waterMask) & ~prev;
            if (fresh == 0) continue;
            if (prev == 0) {
                crossed.add(cell);
                waterMasks.put(cell, waterMask);
            }
            seen.put(cell, prev | fresh);
            if ((fresh & openMask) != 0) { found = true; break; }
            if (step >= SEA_REACH) { cut = true; continue; }
            for (int dir = 0; dir < 4 && !found; dir++) {
                int nextEntry = switch (dir) {
                    case 0 -> (fresh & 0x8888) >>> 3;
                    case 1 -> (fresh & 0x1111) << 3;
                    case 2 -> (fresh & 0xF000) >>> 12;
                    default -> (fresh & 0x000F) << 12;
                };
                if (nextEntry == 0) continue;
                int nx = cx + (dir == 0 ? 1 : dir == 1 ? -1 : 0);
                int nz = cz + (dir == 2 ? 1 : dir == 3 ? -1 : 0);
                long next = (long) nx << 32 | nz & 0xFFFFFFFFL;
                Boolean result = openSea.get(it.unimi.dsi.fastutil.HashCommon.mix(next) ^ asOf);
                if (result != null) {
                    if (!result) continue;
                    boolean nextFine = Math.max(Math.abs(nx - startCx), Math.abs(nz - startCz)) <= INLET_REACH;
                    boolean touches = nextFine
                            ? (seaCellMasks(nx, nz) & nextEntry) != 0
                            : isWaterOrOpen(cover((double) nx * SEA_CELL + SEA_CELL / 2.0, (double) nz * SEA_CELL + SEA_CELL / 2.0, SEA_CELL));
                    if (touches) { found = true; break; }
                    continue;
                }
                if ((seen.get(next) & nextEntry) == nextEntry) continue;
                if (!steps.containsKey(next)) steps.put(next, step + 1);
                cellQueue.enqueue(next);
                entryQueue.enqueue(nextEntry);
            }
        }
        for (int i = 0; i < crossed.size(); i++) {
            long cell = crossed.getLong(i);
            int cx = (int) (cell >> 32), cz = (int) cell;
            if (Math.max(Math.abs(cx - startCx), Math.abs(cz - startCz)) > INLET_REACH) continue;
            if (seen.get(cell) != waterMasks.get(cell)) continue;
            if (found || !cut || steps.get(cell) <= SEA_REACH / 2)
                openSea.putOrReplace(it.unimi.dsi.fastutil.HashCommon.mix(cell) ^ asOf, found, made);
        }
        return found;
    }

    /** The {@link OpenSea} of the land cover as it was at {@link #floorArrivals}. */
    private record SeaFinder(int asOf, OpenSea sea) {}
    private volatile SeaFinder seaFinder = new SeaFinder(0, new OpenSea(this::coverWater));

    private OpenSea seaFinder() {
        SeaFinder now = seaFinder;
        int asOf = floorArrivals();
        if (now.asOf < asOf) seaFinder = now = new SeaFinder(asOf, new OpenSea(this::coverWater));
        return now.sea;
    }

    /** {@link #joinsOpenSea} in worlds whose lakes have one level, where the answer depends on the place alone ({@link OpenSea}). */
    boolean followsToSea(int x, int z) {
        if (!followsToSea(x, z, false)) return false;
        if (waterLacked) seaForNow(x, z);
        return true;
    }

    /** As above; {@code certain} where the answer is kept: it throws where only a file its server refused could tell. */
    private boolean followsToSea(int x, int z, boolean certain) {
        int spacing = WATER_CELL / WATER_SAMPLES, sx = Math.floorDiv(x, spacing), sz = Math.floorDiv(z, spacing);
        OpenSea finder = seaFinder();
        if (finder.water(sx, sz)) return certain ? finder.certainlyJoins(sx, sz) : finder.joins(sx, sz);
        // Narrow shoreline strip or tidal flat whose 64-block sample centre fell on dry land.
        int code = cover(x, z, 1);
        if (code == WorldCoverSource.NO_DATA) {
            GeoPoint point = certain ? warpedCoverPoint(x, z, 1) : null;
            if (point != null) cover.certainCode(point.latitude(), point.longitude(), coverOverview(x, z, 1));
            return true;
        }
        boolean wet = code == WorldCoverSource.WATER;
        int overview = wet ? coverOverview(x, z, 1) : WATER_OVERVIEW;
        for (int d = 0; d < 4; d++) {
            int nx = sx + (int) RING_X[2 * d], nz = sz + (int) RING_Z[2 * d];
            if (!finder.water(nx, nz) || wet && !waterBetween(x + 0.5, z + 0.5, (nx + 0.5) * spacing, (nz + 0.5) * spacing, overview)) continue;
            if (certain ? finder.certainlyJoins(nx, nz) : finder.joins(nx, nz)) return true;
        }
        return false;
    }

    // Lakes and inland water levels -------------------------------------------------------------

    /** Widest voxels, in blocks, whose lakes take their one level: these lie within some eleven kilometres, and wider ones would read the finest land cover for the whole view. */
    private static final int LAKE_VOXEL = 32;
    /** How far over and under the sea's level, in blocks, the older rules put the water of a {@link #farLagoon}: higher ones are lakes in the mountains, whose files a far view should not read. */
    private static final int LAGOON_OVER = 100, LAGOON_UNDER = 60;
    /** Range of the ground round a {@link #farLagoon}, in metres as {@link #relief}: 24 and more in Rio and 12 at Florianopolis, under 8 in Holland and round most of Miami. */
    private static final double LAGOON_RELIEF = 10;
    /** How far under the sea's level, in blocks, a {@link #farLagoon} may lie in country of any kind, and the most metres over it that the lowest quarter of some water beside it reads. */
    private static final int LAGOON_NEAR = 3, LAGOON_LOW = 3;
    /** Blocks the ground beside a lake with one level may lie under it and still rise to it; ground lower than that lies behind a dam. */
    private static final int LAKE_SHORE = 12;

    /**
     * The water {@link LakeLevels} tells lakes apart on: the finest land cover's, near and far alike. Rivers only the
     * river map has are none of it. Stray patches are, for no column of them is water to ask for a level. Beside ice
     * the survey is often the glacier's that lay there, and such water keeps the older rules.
     */
    private LakeLevels.Water mappedWater(int x, int z) {
        if (!isWorldCoverWater(coverMemo(), x, z, 1)) {
            if (worldCoverAt(x, z, 1) != WorldCoverSource.NO_DATA) return LakeLevels.Water.NONE;
            GeoPoint point = warpedCoverPoint(x, z, 1);
            return point != null && refused(point.latitude(), point.longitude(), coverOverview(x, z, 1)) ? LakeLevels.Water.REFUSED : LakeLevels.Water.SEA;
        }
        if (seaWater(x, z, 1)) {
            // Water that runs on into a refused file counts as the sea's there.
            try { if (waterLacked) followsToSea(x, z, true); }
            catch (RefusedDataException unknown) {
                if (Thread.currentThread().isInterrupted()) throw unknown;
                return LakeLevels.Water.REFUSED;
            }
            return LakeLevels.Water.SEA;
        }
        return besideIce(x, z) ? LakeLevels.Water.GLACIER : LakeLevels.Water.LAKE;
    }

    private final class LakeWater implements LakeLevels.WaterMap {
        @Override public LakeLevels.Water at(int x, int z) { return mappedWater(x, z); }
        @Override public boolean wet(int x, int z) { return isWorldCoverWater(coverMemo(), x, z, 1) || worldCoverAt(x, z, 1) == WorldCoverSource.NO_DATA; }
        @Override public boolean joinsSea(int x, int z) { return followsToSea(x, z, true); }
        @Override public int arrivals() { return mapArrivals.getAsInt(); }
        @Override public boolean nearSea(int x, int z) { return seaNear(x, z, SEA_NEAR); }
        @Override public boolean river(int x, int z) { return rivers != null && rawCover(coverMemo(), x, z, 1) == RIVER; }
        @Override public double metresPerBlock(int x, int z) { return grid.groundMetresPerBlock(x + 0.5, z + 0.5); }
    }

    /** Metres from a lagoon within which the open sea lies, over a barrier of sand or a town, how far off it may be from the middle of one, and the share of either it is looked for in. */
    private static final double SEA_NEAR = 1500, SEA_ABOUT = 4800, SEA_STEP = 0.25;
    /** Metres to all four sides the open sea reaches there, as the land cover's samples {@value #WATER_CELL} / {@value #WATER_SAMPLES} blocks apart have it: a tidal river, as the Thames in London, is narrower. */
    private static final double SEA_WIDE = 250;

    /** Whether the open sea lies near a column in one of eight directions, by the land cover alone, for no lake's level may ask for one. */
    private boolean seaNear(int x, int z, double reach) {
        double metres = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        if (!(metres > 0)) return false;
        OpenSea finder = seaFinder();
        int wide = Mth.floor(SEA_WIDE / metres);
        RefusedDataException refused = null;
        for (double part = SEA_STEP; part <= 1; part += SEA_STEP) for (int d = 0; d < 8; d++) {
            double off = part * reach;
            int px = x + Mth.floor(RING_X[d] * off / metres), pz = z + Mth.floor(RING_Z[d] * off / metres);
            try {
                // Water itself at all five: beside a river's water its banks are no sea.
                if (sea(finder, px, pz) && sea(finder, px + wide, pz) && sea(finder, px - wide, pz) && sea(finder, px, pz + wide) && sea(finder, px, pz - wide)) return true;
            } catch (RefusedDataException unknown) { refused = unknown; }
        }
        // Only if none of the rest is the sea does it matter what was refused.
        if (refused != null) throw refused;
        return false;
    }

    private static boolean sea(OpenSea finder, int x, int z) {
        int spacing = WATER_CELL / WATER_SAMPLES, sx = Math.floorDiv(x, spacing), sz = Math.floorDiv(z, spacing);
        return finder.water(sx, sz) && finder.certainlyJoins(sx, sz);
    }

    /** Share of the time, in percent, from which the record saw water somewhere too often for a shadow, which comes and goes with the season. */
    private static final int SEEN_OFTEN = 40;
    /** Directions from north, in degrees, the sun stands in as the mapping satellites pass, at ten to half past ten in the morning; mirrored south of the equator. */
    private static final int[] MORNING = {115, 140, 165};
    /** The cosine of the sun's way from noon then. */
    private static final double MORNING_SUN = Math.cos(Math.toRadians(22.5));
    /** The latitude past which the land cover was imaged in summer alone, under snow and a low sun for the rest of the year, and how far the sun then stands from the equator, in degrees. */
    private static final double SUMMER_LATITUDE = 60, SUMMER_SUN = 18;
    /** The latitudes the surface water record has data between. Its files reach 80 north, but hold nothing past 78. */
    private static final double RECORD_NORTH = 78, RECORD_SOUTH = -60;
    /** The nearest and farthest ground, in metres, that may shade a column, and how much farther each reading goes. */
    private static final double SHADE_NEAR = 30, SHADE_FAR = 3000, SHADE_STEP = 1.35;

    /**
     * What {@link SlopeWater} reads of the land cover's water, but for what is more of a glacier's ice. Its answers are kept, so each is certain or
     * throws: none comes from what the generator remembers, which may date from when a server refused its files.
     */
    private final class CoverSlopes implements SlopeWater.Site {
        private int code(int x, int z) {
            GeoPoint point = warpedCoverPoint(x, z, 1);
            return point == null ? WorldCoverSource.NO_DATA : cover.certainCode(point.latitude(), point.longitude(), coverOverview(x, z, 1));
        }

        @Override public boolean wet(int x, int z) {
            int code = code(x, z);
            if (code != WorldCoverSource.WATER) return code == WorldCoverSource.NO_DATA;
            double perBlock = grid.groundMetresPerBlock(x, z);
            return !iceRound(warpCoverX(x, z, 1, perBlock), warpCoverZ(x, z, 1, perBlock), overview(perBlock, 1), perBlock, true);
        }

        /**
         * The open sea, which has no land cover, and water about as low as the tides reach, which may be the sea's. Water
         * where there is no record goes with it, so that nothing joined to it is judged: that it was never seen says nothing there.
         */
        @Override public boolean sea(int x, int z) {
            double latitude = latitude(x, z);
            return latitude > RECORD_NORTH || latitude < RECORD_SOUTH || code(x, z) == WorldCoverSource.NO_DATA || metres(x, z) <= TIDAL;
        }

        @Override public double metres(int x, int z) { return levels.metres(x + 0.5, z + 0.5); }
        @Override public double metresPerBlock(int x, int z) { return grid.groundMetresPerBlock(x + 0.5, z + 0.5); }

        @Override public boolean shaded(int x, int z) {
            GeoPoint here = grid.tryGeographic(x + 0.5, z + 0.5);
            double perBlock = metresPerBlock(x, z);
            if (here == null || Math.abs(here.latitude()) > 85 || !(perBlock > 0)) return false;
            // At the equinox, so that it is a shadow half the year; where the images are of the summer, under the summer's sun.
            double latitude = Math.toRadians(Math.abs(here.latitude())), season = Math.toRadians(Math.abs(here.latitude()) > SUMMER_LATITUDE ? SUMMER_SUN : 0);
            double sun = Math.tan(Math.asin(Math.sin(latitude) * Math.sin(season) + Math.cos(latitude) * Math.cos(season) * MORNING_SUN)), low = metres(x, z);
            // True east in blocks; south lies a quarter turn from it.
            double[] unit = grid.eastUnit(x + 0.5, z + 0.5);
            for (int degrees : MORNING) {
                double turn = Math.toRadians(here.latitude() < 0 ? 180 - degrees : degrees), east = Math.sin(turn), south = -Math.cos(turn);
                double dx = (east * unit[0] - south * unit[1]) / perBlock, dz = (east * unit[1] + south * unit[0]) / perBlock;
                for (double r = SHADE_NEAR; r < SHADE_FAR; r *= SHADE_STEP)
                    if (metres(Mth.floor(x + dx * r), Mth.floor(z + dz * r)) - low > sun * r) return true;
            }
            return false;
        }

        @Override public boolean seenWet(int x, int z) {
            return seenOften(x, z);
        }

        @Override public boolean stream(int x, int z) { return drainedAt(x, z, 1); }

        /**
         * Whether only the river map has water there. Asked past what the generator remembers, once the land cover is certain. A river
         * whose file was refused is not on that map for the whole session, in the ground as here, so what is judged without it is kept.
         */
        boolean river(int x, int z) {
            int code = code(x, z);
            if (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA || rivers == null) return false;
            long mark = lackMark();
            boolean river = coverAt(x, z, 1) == RIVER;
            // What is a river only for now, as falseRiver may tell, is no answer to keep.
            if (lackMark() != mark) {
                Lacks met = lacks.get();
                throw new RefusedDataException("Data to judge a river by was refused", met.silentAt > mark ? met.silent : null);
            }
            return river;
        }

        @Override public int arrivals() { return mapArrivals.getAsInt(); }
        @Override public boolean reservoir(int x, int z) { return certainLake(x, z, 1).why() == LakeLevels.Why.DROWNED; }
    }

    /** Whether the record saw water at a column most of the time. */
    private boolean seenOften(int x, int z) {
        GeoPoint point = waterRecord == null ? null : warpedCoverPoint(x, z, 1);
        return point != null && waterRecord.certainOccurrence(point.latitude(), point.longitude()) >= SEEN_OFTEN;
    }

    /**
     * The water in shadow, unseen and undrained, that is left once lakes and the land cover's mountainsides are known: the land
     * cover's own, and the rivers the river map traced from the surface water record, which takes the same shadows for
     * water and closes the gaps between them.
     */
    private final class LeftWater implements SlopeWater.Site {
        private final CoverSlopes land;
        private final SlopeWater slopes;

        LeftWater(CoverSlopes land, SlopeWater slopes) {
            this.land = land;
            this.slopes = slopes;
        }

        @Override public boolean wet(int x, int z) {
            // Most water lies in no shadow, which a few heights tell.
            return water(x, z) && shaded(x, z) && !stream(x, z) && !seenWet(x, z)
                    && !(land.wet(x, z) && (certainLake(x, z, 1).level() || slopes.mountainside(x, z, 1)));
        }

        @Override public boolean water(int x, int z) { return land.wet(x, z) || land.river(x, z); }

        @Override public boolean sea(int x, int z) { return land.sea(x, z); }
        @Override public double metres(int x, int z) { return land.metres(x, z); }
        @Override public double metresPerBlock(int x, int z) { return land.metresPerBlock(x, z); }
        @Override public boolean shaded(int x, int z) { return land.shaded(x, z); }
        @Override public boolean seenWet(int x, int z) { return land.seenWet(x, z); }
        @Override public boolean stream(int x, int z) { return land.stream(x, z); }
        @Override public int arrivals() { return land.arrivals(); }
        @Override public boolean reservoir(int x, int z) { return land.wet(x, z) && land.reservoir(x, z); }
    }

    /** What {@link FaintRivers}, {@link SunkStreams} and {@link LoneWater} read. Its answers are kept, so each is certain or throws; the rivers of a refused file are missing from the ground for the whole session, and so here. */
    private final class RiverPixels implements SunkStreams.Site, LoneWater.Site {
        private static final double SIDE = 1.0 / io.earthplatform.geography.globe.SurfaceWaterSource.PIXELS_PER_DEGREE;

        private static double latitude(double row) { return io.earthplatform.geography.globe.SurfaceWaterSource.NORTH - row * SIDE; }
        private static double longitude(double column) { return column * SIDE - 180; }

        @Override public double strength(int column, int row) { return rivers.pixelStrength(column, row); }
        @Override public int seen(int column, int row) { return waterRecord.certainOccurrence(latitude(row + 0.5), longitude(column + 0.5)); }
        @Override public boolean drained(int column, int row) { return rivers.drained(latitude(row + 0.5), longitude(column + 0.5)); }
        @Override public int cover(int column, int row, int part) { return cover.certainCode(latitude(row + (part / 3 + 0.5) / 3), longitude(column + (part % 3 + 0.5) / 3), 0); }
        @Override public boolean basalt(int column, int row) { return maps != null && climate != null && maps.rock(latitude(row + 0.5), longitude(column + 0.5)) == EarthMaps.BASIC_VOLCANIC; }
        @Override public double warmth(int column, int row) {
            ClimateSource.Climate here = climate.at(latitude(row + 0.5), longitude(column + 0.5), Math.max(0, metres(column, row)));
            return here == null ? Double.NaN : here.meanTemperature();
        }
        @Override public double metres(int column, int row) {
            double[] at = grid.toBlock(latitude(row + 0.5), longitude(Math.floorMod(column, io.earthplatform.geography.globe.SurfaceWaterSource.ACROSS) + 0.5));
            return levels.metres(at[0], at[1]);
        }
        @Override public double metres(int column, int row, int part) {
            double[] at = grid.toBlock(latitude(row + (part / 3 + 0.5) / 3), longitude(Math.floorMod(column, io.earthplatform.geography.globe.SurfaceWaterSource.ACROSS) + (part % 3 + 0.5) / 3));
            return levels.metres(at[0], at[1]);
        }
        @Override public double partEast(int row) { return Math.PI / 180 * 6_371_008.8 * SIDE / 3 * Math.cos(Math.toRadians(latitude(row + 0.5))); }
        @Override public boolean surveyed(int column, int row) { return IcelandicRivers.covers(latitude(row + 0.5), longitude(column + 0.5)); }
        @Override public boolean mapped(int column, int row, double metres) { return IcelandicRivers.near(latitude(row + 0.5), longitude(column + 0.5), metres); }
    }

    /**
     * Whether the river map's water at a point is ground: among buildings ({@link FaintRivers}), where a stream sinks into lava
     * ({@link SunkStreams}), or on a steep slope where no other map has it ({@link LoneWater}). The cover asks, so that the banks, the far levels and all else that reads it hold it for ground alike.
     * Where a server refused the data to tell by it stays water, for now, as in {@link #shadedSlope}. So it does without a network,
     * where the river was drawn from a traced square on disk whose record is not there any more.
     */
    private boolean falseRiver(double latitude, double longitude) {
        if (faintRivers == null) return false;
        Boolean ground = certain(() -> faintRivers.ground(latitude, longitude) || sunkStreams.ground(latitude, longitude) || loneWater.river(latitude, longitude));
        return ground != null && ground;
    }

    /** An answer that hangs on data of a server, or null where that is refused or not to be had for now, so that what is made without it is made anew. */
    @Nullable private <T> T certain(java.util.function.Supplier<T> answer) {
        try {
            return unlessRefused(answer);
        } catch (MissingTerrainException missing) {
            if (Thread.currentThread().isInterrupted()) throw missing;
            var silent = missing.trouble();
            if (waterRecord.offline()) lacks(mapLacked.computeIfAbsent(mapArrivals.getAsInt(), then -> until(mapArrivals, then)));
            else if (silent != null && silent.why() == HostBackoff.Why.SILENT && HostBackoff.lastHeard() < silent.since())
                lacksForSilence(silent);
            else throw missing;
            return null;
        }
    }

    /** By the time a host fell silent, the test for what was made while no host at all had answered since. */
    private final Map<Long, java.util.function.BooleanSupplier> silenceLacked = new ConcurrentHashMap<>();

    private void lacksForSilence(HostBackoff.Trouble silent) {
        lacks(silenceLacked.computeIfAbsent(silent.since(), since -> () -> HostBackoff.lastHeard() < since));
        Lacks now = lacks.get();
        now.silentAt = now.count;
        now.silent = silent;
    }

    /** Whether a stream drained from the elevation runs at a column. */
    private boolean drainedAt(int x, int z, int voxel) {
        GeoPoint point = rivers == null ? null : warpedCoverPoint(x, z, voxel);
        return point != null && rivers.drained(point.latitude(), point.longitude());
    }

    /**
     * Whether water the land cover maps, with no level of its own, is a mountainside in shadow ({@link SlopeWater}).
     * A stream traced through it stays. Near and far alike as far as lakes are ({@link #LAKE_VOXEL}). Where a server refused
     * the data to tell by it is not, for now: the older rules place the water, for the ground cannot wait as long as that
     * may last, and it is made anew once the file has come. Data missing for another reason is waited for, as ever.
     */
    private boolean shadedSlope(int x, int z, int voxel) { return shadedSlope(coverSlopes, x, z, voxel) || leftShadow(x, z, voxel); }

    /** Whether water of either map goes with such a mountainside ({@link #bothSlopes}). Low country has none, and is not asked. */
    private boolean leftShadow(int x, int z, int voxel) { return bothSlopes != null && voxel <= LAKE_VOXEL && !quick() && relief(x, z) > SlopeWater.CLIMB && shadedSlope(bothSlopes, x, z, voxel); }

    /** As above by one of the two. */
    private boolean shadedSlope(@Nullable SlopeWater slopes, int x, int z, int voxel) {
        if (slopes == null || voxel > LAKE_VOXEL || quick()) return false;
        Boolean slope = unlessRefused(() -> slopes.mountainside(x, z, voxel) && !drainedAt(x, z, voxel) && (slopes == coverSlopes || !seenOften(x, z)));
        return slope != null && slope;
    }

    /** An answer the maps give, or null where a server refused the file it takes: noted with {@link #lacks}, so that what is made without it is made anew once it has come. */
    @Nullable private <T> T unlessRefused(java.util.function.Supplier<T> ask) {
        int asOf = mapArrivals.getAsInt();
        return unlessRefused(ask, () -> lacksMap(asOf));
    }

    /** The same for an answer that takes the land cover alone, which every world that has it can wait for. */
    @Nullable final Boolean unlessCoverRefused(java.util.function.BooleanSupplier ask) {
        int asOf = cover.arrivalCounter().getAsInt();
        return unlessRefused(ask::getAsBoolean, () -> lacksCover(asOf));
    }

    /** The shared part: what is lacking is noted, by the arrivals its caller read before it asked. */
    @Nullable private <T> T unlessRefused(java.util.function.Supplier<T> ask, Runnable lacking) {
        try {
            return ask.get();
        } catch (LakeLevels.Interrupted interrupted) {
            throw new MissingTerrainException("Interrupted while waiting for Earth data");
        } catch (RefusedDataException refused) {
            lacksRefused(lacking, refused);
            return null;
        }
    }

    private void lacksRefused(Runnable lacking, RefusedDataException refused) {
        // An interrupted thread leaves its terrain for later, as with any wait.
        if (Thread.currentThread().isInterrupted()) throw refused;
        lacking.run();
        // Nothing was refused where the network was gone, so nothing arrives when it is back.
        if (refused.trouble() != null && refused.trouble().why() == HostBackoff.Why.SILENT) lacksForSilence(refused.trouble());
    }

    /** How many files of the land cover and the surface water record their servers refused have since been answered for. Holds no generator. */
    private java.util.function.IntSupplier mapArrivals = () -> 0;
    /** By {@link #mapArrivals}, the test for what the older rules placed for want of a refused file then. */
    private final Map<Integer, java.util.function.BooleanSupplier> mapLacked = new ConcurrentHashMap<>();

    /** The same for ground and water made with their roads and bridges left in, as the land cover to judge them by was refused: by its own arrivals. */
    private final Map<Integer, java.util.function.BooleanSupplier> coverLacked = new ConcurrentHashMap<>();
    private void lacksCover(int asOf) { lacks(coverLacked.computeIfAbsent(asOf, then -> until(cover.arrivalCounter(), then))); }

    /**
     * Whether all the drowned water that gives a column its level ({@link #drownedLake}, by the same walk) is a mountainside
     * in shadow, whose slope read as a valley from before its dam. Any that is not keeps the level.
     */
    private boolean drownedByShade(int x, int z, int voxel, double level) {
        if (coverSlopes == null || voxel > LAKE_VOXEL || quick()) return false;
        int spacing = WATER_CELL / WATER_SAMPLES, sx = Math.floorDiv(x - spacing / 2, spacing), sz = Math.floorDiv(z - spacing / 2, spacing);
        boolean any = false;
        for (int c = 0; c < 4; c++) for (int d = 0; d < 4; d++) for (int step = 0; step <= ENCLOSED; step++) {
            int px = sx + (c & 1) + (int) RING_X[2 * d] * step, pz = sz + (c >> 1) + (int) RING_Z[2 * d] * step;
            int cx = Math.floorDiv(px, WATER_SAMPLES), cz = Math.floorDiv(pz, WATER_SAMPLES), k = Math.floorMod(pz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(px, WATER_SAMPLES);
            if (survey(cx, cz).kind[k] == DRY_LAND) continue;
            Reaches reaches = reachLevels(cx, cz);
            if ((reaches.drowned[k >> 6] >>> (k & 63) & 1) != 0 && reaches.samples[k] == level) {
                if (!shadedSlope(px * spacing + spacing / 2, pz * spacing + spacing / 2, LAKE_VOXEL)) return false;
                any = true;
            }
            break;
        }
        return any;
    }

    /** Whether the water sample nearest a column or one beside it is snow or ice. */
    private boolean besideIce(int x, int z) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        int sx = Mth.floor(x / spacing), sz = Mth.floor(z / spacing);
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            int cx = Math.floorDiv(sx + i, WATER_SAMPLES), cz = Math.floorDiv(sz + j, WATER_SAMPLES);
            if (!icyCell(cx, cz)) continue;
            int k = Math.floorMod(sz + j, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx + i, WATER_SAMPLES);
            if ((survey(cx, cz).ice[k >> 6] >>> (k & 63) & 1) != 0) return true;
        }
        return false;
    }

    /**
     * Top water block of the lake a water column belongs to, the same at all its columns, or {@link #DRY} where the
     * lake has no one level and the older rules place its water: big lakes, rivers, the sea and glacier water. Quick
     * stand-ins and the farthest levels keep to the older rules too.
     */
    private int lakeLevel(CoverMemo memo, int x, int z, int voxel) {
        if (lakeLevels == null || voxel > LAKE_VOXEL || quick()) return DRY;
        if (memo.levelKeys == null) {
            memo.levels = new int[COVER_MEMO_SIZE];
            memo.levelKeys = new long[COVER_MEMO_SIZE];
            Arrays.fill(memo.levelKeys, -1L);
        }
        long key = ((long) (x & 0x7FFFFFF) << 31 | (long) (z & 0x7FFFFFF) << 4 | Integer.numberOfTrailingZeros(voxel) & 15) ^ arrivalMark();
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.levelKeys[slot] == key) return memo.levels[slot];
        long lacked = lackMark();
        int level = findLakeLevel(x, z, voxel);
        // What was found for want of a file is told of each time, and never remembered.
        if (lackMark() != lacked) return level;
        memo.levelKeys[slot] = key;
        memo.levels[slot] = level;
        return level;
    }

    private int findLakeLevel(int x, int z, int voxel) {
        if (rivers != null && rawCover(x, z, voxel) == RIVER) return DRY;
        LakeLevels.Answer answer = lakeAnswer(x, z, voxel);
        return answer.level() ? Mth.floor(SEA + 0.5 + answer.surface()) : DRY;
    }

    /** The finder's answer, but the lake's for a bay of it whose ground the survey blurred ({@link LakeLevels.Inlet}). */
    private LakeLevels.Answer lakeAnswer(int x, int z, int voxel) {
        LakeLevels.Answer own = foundLake(x, z, voxel);
        if (own.inlet() == null) return own;
        Boolean bay = unlessRefused(() -> own.inlet().bay(this::seenOften));
        return bay != null && bay ? own.inlet().lake : own;
    }

    /** {@link #certainLake}, or none where a server refused the map it takes, for now: the older rules place the water until it has come. */
    private LakeLevels.Answer foundLake(int x, int z, int voxel) {
        int asOf = mapArrivals.getAsInt();
        try { return certainLake(x, z, voxel); }
        catch (RefusedDataException refused) {
            lacksRefused(() -> lacksMap(asOf), refused);
            return LakeLevels.UNKNOWN;
        }
    }

    /** The finder's answer; a thread interrupted while it waits for one leaves its terrain for later, as with any missing data. */
    private LakeLevels.Answer certainLake(int x, int z, int voxel) {
        age();
        try { return lakeLevels.at(x, z, voxel); }
        catch (LakeLevels.Interrupted interrupted) { throw new MissingTerrainException("Interrupted while waiting for Earth data"); }
    }

    /**
     * Top water block of a lake or river at a column. Real lakes and rivers are level or nearly,
     * but the elevation tiles' water is not: radar speckle, patches from different surveys and
     * banks blurred into the water put it metres up or down from one spot to the next, and each
     * zoom differently. Taken spot by spot, water stepped up and down in terraces and stood at
     * another height in every far level, leaving dark slits where the levels met. So the height
     * comes from one place for cubes and every far level alike: the {@link #reachLevels} levels of
     * the four cells around, blended by distance and by how much water each holds. It never stands
     * more than {@value #BANK} blocks above the lowest surveyed height close by, which the shore
     * climbs to meet, and in steep country, where one cell holds lakes and streams at many heights,
     * never more than {@value #DIP} below it either. A drowned level is the shores' and may stand
     * far above the old bed; when the bank beside the column sits with the ground instead, as a
     * canyon river's does or the pool under a falls, the level comes down to that bank.
     *
     * <p>{@code flagsOut}, when given, takes whether the nearest surveyed sample is glacial, falling or a
     * mountain shadow's, and last whether nothing holds the water level: no surveyed reach lies beside the
     * column and the cells' levels lie under its ground, so it stands at its own ground's height
     * ({@link #slopeShadow}).
     */
    private int lakeSurface(GlobalElevation dem, double x, double z, int voxel) {
        return lakeSurface(dem, x, z, voxel, null);
    }


    /** Water of a lake at its level, over the survey's bed if that is the deeper one and some of the lake's. */
    private void lakeBed(int x, int z, int level, double metres, LakeLevels.Answer lake, int voxel, int[] out) {
        int shallow = level - inlandLakeDepth(x, z, level, voxel), surveyedBed = Mth.floor(SEA + 0.5 + metres);
        out[0] = surveyedBed < shallow && metres >= lake.lowest() ? surveyedBed : shallow;
        out[1] = level;
    }

    /**
     * Whether water in a voxel too wide for the lakes' own levels, which the older rules give {@code surface}, is a lagoon that has
     * the sea's. A lake's level takes the finest land cover and all the ground under it, so first it must lie by water that is
     * read anyway, and that low; and its surface within a little of the sea's, or hills beside it, whose slopes the survey blurs
     * into the water. To be asked last, where nothing cheaper tells what the water is.
     */
    private boolean farLagoon(int x, int z, int voxel, int surface) {
        if (lakeLevels == null || voxel <= LAKE_VOXEL || quick() || surface == SEA || surface > SEA + LAGOON_OVER || surface < SEA - LAGOON_UNDER) return false;
        int spacing = WATER_CELL / WATER_SAMPLES, sx = Math.floorDiv(x, spacing), sz = Math.floorDiv(z, spacing), k = Math.floorMod(sz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx, WATER_SAMPLES);
        if ((coverWater(Math.floorDiv(sx, WATER_SAMPLES), Math.floorDiv(sz, WATER_SAMPLES))[k >> 6] >>> (k & 63) & 1) == 0) return false;
        if (!(surface < SEA && surface >= SEA - LAGOON_NEAR) && relief(x, z) <= LAGOON_RELIEF) return false;
        boolean low = false;
        for (int c = 0; c < 4 && !low; c++) {
            WaterCell cell = waterCell(Math.floorDiv(x - WATER_CELL / 2, WATER_CELL) + (c & 1), Math.floorDiv(z - WATER_CELL / 2, WATER_CELL) + (c >> 1));
            low = cell.samples > 0 && cell.level <= LAGOON_LOW;
        }
        if (!low) return false;
        Boolean near = unlessRefused(() -> seaNear(x, z, SEA_ABOUT));
        if (near == null || !near) return false;
        LakeLevels.Answer lake = foundLake(x, z, LAKE_VOXEL);
        return lake.level() && lake.surface() == 0;
    }

    private int lakeSurface(GlobalElevation dem, double x, double z, int voxel, @Nullable boolean[] flagsOut) {
        double r = Math.max(8, voxel);
        double here = dem.metres(x + 0.5, z + 0.5);
        double east = dem.metres(x + 0.5 + r, z + 0.5), west = dem.metres(x + 0.5 - r, z + 0.5);
        double south = dem.metres(x + 0.5, z + 0.5 + r), north = dem.metres(x + 0.5, z + 0.5 - r);
        double lowest = Math.min(here, Math.min(Math.min(east, west), Math.min(south, north)));
        double drownedRef = lowest;
        if (hydrologyV2) {
            // In hydrology v2, a dry downslope drop off a bench edge must not drag the local water elevation
            // down into a lower drowned reservoir's band: only wet neighbours may lower drownedRef.
            CoverMemo memo = coverMemo();
            double wetLowest = here;
            if (isWorldCoverWater(memo, Mth.floor(x + r), Mth.floor(z), voxel)) wetLowest = Math.min(wetLowest, east);
            if (isWorldCoverWater(memo, Mth.floor(x - r), Mth.floor(z), voxel)) wetLowest = Math.min(wetLowest, west);
            if (isWorldCoverWater(memo, Mth.floor(x), Mth.floor(z + r), voxel)) wetLowest = Math.min(wetLowest, south);
            if (isWorldCoverWater(memo, Mth.floor(x), Mth.floor(z - r), voxel)) wetLowest = Math.min(wetLowest, north);
            drownedRef = wetLowest;
        }
        int local = Mth.floor(SEA + 0.5 + (hydrologyV2 ? drownedRef : lowest));
        // Levels are read a little to one side or the other, so where water steps down its edge wanders, rather
        // than running in straight lines along the cells and samples.
        double wx = warpReachX(x, z), wz = warpReachZ(x, z);
        double fx = wx / WATER_CELL - 0.5, fz = wz / WATER_CELL - 0.5;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz, sum = 0, weight = 0, relief = 0, top = Double.NEGATIVE_INFINITY;
        // Each cell offers its lowest reach that lies no more than a drop below the ground here, or else its
        // highest; the column takes the highest reach on offer that the ground leaves room for, blended with the
        // cells offering it within a drop of it. So a river above a falls keeps its level beside the gorge below it in the same cell, and the
        // gorge keeps its own, while a creek's mouth still meets the river it joins at the river's level.
        // The ground is taken from the survey's own zoom too, which still holds narrow chasms, as Victoria Falls'
        // first gorge, that cleaning the finest tiles filled; and a little wider, so a gorge's narrow water keeps
        // its level to its walls.
        GlobalElevation survey = voxel >= PLAIN_VOXEL ? levels : bank;
        double r2 = Math.max(24, voxel), floor = Math.min(lowest, survey.metres(x + 0.5, z + 0.5));
        floor = Math.min(floor, Math.min(survey.metres(x + 0.5 + r2, z + 0.5), survey.metres(x + 0.5 - r2, z + 0.5)));
        floor = Math.min(floor, Math.min(survey.metres(x + 0.5, z + 0.5 + r2), survey.metres(x + 0.5, z + 0.5 - r2)));
        double[] offered = new double[4];
        boolean[] drownedOffer = new boolean[4];
        for (int c = 0; c < 4; c++) {
            offered[c] = Double.NaN;
            WaterCell cell = waterCell(ix + (c & 1), iz + (c >> 1));
            if (cell.samples == 0) continue;
            relief = Math.max(relief, cell.relief);
            Reaches reaches = reachLevels(ix + (c & 1), iz + (c >> 1));
            if (reaches.levels.length == 0) continue;
            int pick = -1;
            for (int k = 0; k < reaches.levels.length; k++) {
                if (hydrologyV2 && reaches.drownedLevels[k] && drownedRef - reaches.levels[k] > DROP) continue;
                if (reaches.levels[k] >= floor - DROP) { pick = k; break; }
            }
            if (pick < 0) {
                int last = reaches.levels.length - 1;
                if (hydrologyV2 && reaches.drownedLevels[last] && drownedRef - reaches.levels[last] > DROP) continue;
                pick = last;
            }
            offered[c] = reaches.levels[pick];
            drownedOffer[c] = reaches.drownedLevels[pick];
        }
        // Offers the ground here leaves no room for give way to any that it does, so a chasm's water is not lifted
        // to the river above it by a cell that holds no water down in it.
        boolean room = false;
        for (double level : offered) room |= level <= floor + BANK;
        for (double level : offered) if (!Double.isNaN(level) && (!room || level <= floor + BANK)) top = Math.max(top, level);
        for (int c = 0; c < 4; c++) {
            if (Double.isNaN(offered[c]) || offered[c] < top - DROP || offered[c] > top) continue;
            int i = c & 1, j = c >> 1;
            WaterCell cell = waterCell(ix + i, iz + j);
            double w = ((i == 0 ? 1 - tx : tx) * (j == 0 ? 1 - tz : tz) + 1e-6) * cell.samples;
            sum += offered[c] * w;
            weight += w;
        }
        double level = weight == 0 ? Double.NaN : sum / weight;
        boolean drowned = false;
        for (int c = 0; c < 4; c++) drowned |= drownedOffer[c] && offered[c] == top;
        // Near surveyed water, the column takes the reach of the nearest sample, blended with the samples close by
        // of reaches within a drop of it: a falls' lip lies between the samples above and below it, wherever the
        // ground under them reads, as over Victoria Falls' chasm, which the finest tiles fill.
        double spacing = (double) WATER_CELL / WATER_SAMPLES, sx = wx / spacing - 0.5, sz = wz / spacing - 0.5;
        int bx = Mth.floor(sx), bz = Mth.floor(sz), found = 0;
        double nearest = NEAR * NEAR, near = Double.NaN;
        double nearestShadow = NEAR * NEAR;
        int lakeCorners = 0;
        double[] heights = new double[16], distances = new double[16];
        boolean[] drownedFlags = new boolean[16];
        boolean drownedNear = false, fallingNear = false, glacialNear = false;
        double legacyDrownedBy = Double.NaN;
        for (int dj = -1; dj <= 2; dj++) for (int di = -1; di <= 2; di++) {
            int si = bx + di, sj = bz + dj, k = Math.floorMod(sj, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(si, WATER_SAMPLES);
            Reaches reaches = reachLevels(Math.floorDiv(si, WATER_SAMPLES), Math.floorDiv(sj, WATER_SAMPLES));
            float height = reaches.samples[k];
            boolean drownedAt = (reaches.drowned[k >> 6] >>> (k & 63) & 1) != 0;
            if (!hydrologyV2 && !Float.isNaN(height) && drownedAt) {
                legacyDrownedBy = Double.isNaN(legacyDrownedBy) ? height : Math.min(legacyDrownedBy, height);
            }
            double d2 = (sx - si) * (sx - si) + (sz - sj) * (sz - sj);
            if (d2 >= NEAR * NEAR) continue;
            if (hydrologyV2 && (reaches.shadow[k >> 6] >>> (k & 63) & 1) != 0 && d2 < nearestShadow) {
                nearestShadow = d2;
            }
            if (Float.isNaN(height)) continue;
            // In hydrology v2, a lower drowned reservoir outside this column's DROP elevation band cannot win
            // nearest over a sub-grid upland pond sitting between sample centres.
            if (hydrologyV2 && drownedAt && isLowerDrownedOutsideBand(height, level, drownedRef)) continue;
            // The four survey points enclosing this column always lie inside NEAR.
            if (levelLakeInteriors && di >= 0 && di <= 1 && dj >= 0 && dj <= 1
                    && ((reaches.falling[k >> 6] | reaches.glacial[k >> 6]) >>> (k & 63) & 1) == 0)
                lakeCorners++;
            heights[found] = height;
            drownedFlags[found] = drownedAt;
            distances[found++] = d2;
            if (d2 < nearest) {
                nearest = d2;
                near = height;
                drownedNear = drownedAt;
                fallingNear = (reaches.falling[k >> 6] >>> (k & 63) & 1) != 0;
                glacialNear = (reaches.glacial[k >> 6] >>> (k & 63) & 1) != 0;
            }
        }
        boolean shadowNear = nearestShadow < NEAR * NEAR && nearestShadow < nearest;
        if (found > 0) {
            // The cells' level joins in a little, so the water meets it smoothly where the samples run out.
            sum = 0;
            weight = 0;
            if (!Double.isNaN(level) && Math.abs(level - near) <= DROP) { sum = level * 0.05; weight = 0.05; }
            for (int k = 0; k < found; k++) {
                if (Math.abs(heights[k] - near) > DROP) continue;
                double w = (NEAR * NEAR - distances[k]) * (NEAR * NEAR - distances[k]);
                sum += heights[k] * w;
                weight += w;
            }
            level = sum / weight;
            drowned = drownedNear;
        } else { fallingNear = false; glacialNear = false; }
        // Water with no drowned water close by, as a stream below a dam whose cell's reach is the reservoir's, keeps
        // to its banks.
        if (found == 0) drowned = false;
        if (!hydrologyV2) {
            if (!drowned && !Double.isNaN(legacyDrownedBy) && !Double.isNaN(level) && level > legacyDrownedBy) {
                level = legacyDrownedBy;
                drowned = true;
            }
        } else if (!drowned && !Double.isNaN(level)) {
            // Nor does water stand above drowned water beside it within the same elevation band: on a reservoir's shore,
            // where the survey reads the slopes above the old valley, it climbed them in steps, while an unrelated higher
            // upland pond nearby stays isolated at its own level.
            double drownedBy = applyDrownedBy(level, heights, drownedFlags, found);
            if (!Double.isNaN(drownedBy)) { level = drownedBy; drowned = true; }
        }
        if (flagsOut != null) {
            flagsOut[0] = glacialNear;
            if (flagsOut.length > 1) flagsOut[1] = fallingNear;
            if (flagsOut.length > 2) flagsOut[2] = shadowNear;
            if (flagsOut.length > 3) flagsOut[3] = false;
            if (flagsOut.length > 4) flagsOut[4] = drowned || glacialNear;
        }
        if (Double.isNaN(level)) {
            if (flagsOut != null && flagsOut.length > 3) flagsOut[3] = true;
            return local;
        }
        int surface = Mth.floor(SEA + 0.5 + level);
        // A drowned level, and a falls face snapped to the reach above it, can sit on the wall rather than
        // the channel. The bank on this column's own ground brings it down; a reservoir's shore, up at the
        // level, does not. A falls' face then keeps whichever of the two reaches that leaves it.
        int column = Mth.floor(SEA + 0.5 + here);
        if ((drowned || fallingNear) && surface > column + BANK) {
            int capped = WaterLevels.capToBanks(surface, column, bankEdge(dem, x, z, voxel, column), BANK);
            // One low reading at a distant shore can otherwise cut a hole in a broad lake.
            if (capped < surface && drowned && !glacialNear && !fallingNear && lakeCorners == 4 && surface > SEA + TIDAL
                    && levelLakeInterior(x, z, voxel, surface, heights, drownedFlags, found, true))
                return supportedLakeLevel(dem, x, z, voxel, surface, capped);
            surface = capped;
        }
        if (fallingNear) return surface;
        if (relief > MOUNTAINS && !drowned && !glacialNear) {
            if (found == 0 && surface < local - DIP && flagsOut != null && flagsOut.length > 3) flagsOut[3] = true;
            surface = Math.max(surface, local - DIP);
        }
        // Nor, in any country, does water with no surveyed reach of its own beside it take the level of other
        // water more than a drop under its own ground, which no reach joins it to: a small lake beside a bay or
        // a fjord, in a cell whose only reach is the sea's, sank to the sea's level in a sheer-walled pit, its
        // rim stepping down to it in terraces. Water about the sea's level that the sea reaches is the sea's own.
        // Nor is it other water where water close by lies on ground that holds the offered level: a hump in the
        // survey under a lagoon, as an ocean grid carries a cay's slope out over the water, is the lagoon's own,
        // and lifted to its ground it stood as a walled block of water in the middle of the lagoon.
        else if (!drowned && !glacialNear && found == 0 && otherWater(surface, Mth.floor(SEA + 0.5 + floor))
                && !(surface <= SEA + 2 * TIDAL && (besideSea(Mth.floor(x), Mth.floor(z)) || joinsOpenSea(Mth.floor(x), Mth.floor(z))))
                && !heldNearby(surface, wetGroundNearby(survey, x, z, voxel))) {
            surface = Math.max(surface, local - DIP);
            if (flagsOut != null && flagsOut.length > 3) flagsOut[3] = true;
        }
        // Nor does a lake lie under the sea's level where the ground round it doesn't: a cell's water samples include
        // the sea, whose survey reads the bathymetry, and the Exumas' salt ponds took its depth, twenty and thirty
        // blocks under the sea beside them. Below-sea lakes, as the Dead Sea, have their ground as low.
        if (!drowned && surface < SEA) surface = Math.max(surface, Math.min(SEA, local));
        // Drowned ground lies far under its water, which stands at its shores' level, unless the bank
        // beside the column brought that level down to the channel.
        if (drowned || surface <= local + BANK) return surface;
        // A survey can measure the bed instead of the surface in the middle of a lake.
        // Only relax the bank cap within one reach, surrounded by level water. Keep it
        // at narrow channels, dry edges, falls and separate bodies at different heights.
        if (lakeCorners == 4 && !glacialNear && surface > SEA + TIDAL && surface - local <= DROP
                && levelLakeInterior(x, z, voxel, surface, heights, drownedFlags, found, false)) return surface;
        return local + BANK;
    }

    // A wide canyon also has a wet ring and four level survey samples. Only discount a
    // single low shore (one ray or adjacent pair) when a majority of the sampled banks
    // can hold the water. Keep large corrections and opposing low banks capped.
    int supportedLakeLevel(GlobalElevation dem, double x, double z, int voxel, int surface, int capped) {
        int dip = surface - capped;
        if (dip <= BANK || dip > 4 * DROP) return capped;
        int supporters = 0, banks = 0, low = 0;
        for (int d = 0; d < 8; d++) {
            for (int distance = HELD_REACH + 8; distance <= 2 * BANK_SEEK; distance += 8) {
                double px = x + RING_X[d] * distance, pz = z + RING_Z[d] * distance;
                int code = cover(px, pz, voxel);
                if (code == WorldCoverSource.WATER) continue;
                if (code == WorldCoverSource.NO_DATA) break;
                int bank = Mth.floor(SEA + 0.5 + dem.metres(Math.floor(px) + 0.5, Math.floor(pz) + 0.5));
                banks++;
                if (bank + BANK < surface) low |= 1 << d;
                else if (bank <= surface + 3 * DROP) supporters++;
                break;
            }
        }
        int adjacent = (low << 1 | low >>> 7) & 255;
        boolean oneShore = Integer.bitCount(low) == 1 || Integer.bitCount(low) == 2 && (low & adjacent) != 0;
        if (!oneShore || supporters < 2 || supporters * 2 <= banks) return capped;
        // Keep shallow gradients within bank tolerance. Ease out the remaining
        // depression until a full drop separates the outlier from the lake.
        return capped + Math.min(dip, 2 * (dip - BANK));
    }

    private boolean levelLakeInterior(double x, double z, int voxel, int surface, double[] heights, boolean[] drownedFlags, int found, boolean drowned) {
        for (int i = 0; i < found; i++)
            if (drownedFlags[i] != drowned || Mth.floor(SEA + 0.5 + heights[i]) != surface) return false;
        CoverMemo memo = coverMemo();
        for (int d = 0; d < 8; d++) {
            if (!isWorldCoverWater(memo, Mth.floor(x + RING_X[d] * HELD_REACH),
                    Mth.floor(z + RING_Z[d] * HELD_REACH), voxel)) return false;
        }
        return true;
    }

    /**
     * Whether a level offered by the cells around a column belongs to other water than the column's
     * own: it lies more than a {@link #DROP} under the lowest ground beside the column, and a reach
     * joins water only within a drop.
     */
    static boolean otherWater(int surface, int lowestGround) { return surface < lowestGround - DROP; }

    /** How far out, in blocks, water is looked for on ground that holds a level offered to a column ({@link #heldNearby}). */
    private static final int HELD_REACH = 64;

    /**
     * Whether water close by lies on ground that holds a level: {@code wetGround} is the ground's
     * height, in blocks, under each point of water looked at round the column, or
     * {@link Integer#MAX_VALUE} where there is none. The level is the water's own there, no
     * {@link #otherWater} to it, so the column between is the same water over a hump in the survey.
     */
    static boolean heldNearby(int surface, int[] wetGround) {
        for (int ground : wetGround) if (ground != Integer.MAX_VALUE && !otherWater(surface, ground)) return true;
        return false;
    }

    /** The ground under the water at eight points each {@value #HELD_REACH} blocks and half as far from a column, for {@link #heldNearby}. */
    private int[] wetGroundNearby(GlobalElevation survey, double x, double z, int voxel) {
        CoverMemo memo = coverMemo();
        int[] grounds = new int[16];
        for (int ring = 0; ring < 2; ring++) {
            double reach = Math.max(HELD_REACH, 2.0 * voxel) / (2 - ring);
            for (int d = 0; d < 8; d++) {
                double px = x + RING_X[d] * reach, pz = z + RING_Z[d] * reach;
                grounds[ring * 8 + d] = isWorldCoverWater(memo, Mth.floor(px), Mth.floor(pz), voxel)
                        ? Mth.floor(SEA + 0.5 + survey.metres(px + 0.5, pz + 0.5)) : Integer.MAX_VALUE;
            }
        }
        return grounds;
    }

    /** Warps world coordinates with the reach-boundary wander shared by {@link #lakeSurface} and {@link #inShadowReach}. */
    private double warpReachX(double x, double z) {
        return x + (warpX.getValue(x / 70.0, z / 70.0) + 0.5 * warpX.getValue(x / 23.0, z / 23.0)) * WANDER;
    }

    private double warpReachZ(double x, double z) {
        return z + (warpZ.getValue(x / 70.0, z / 70.0) + 0.5 * warpZ.getValue(x / 23.0, z / 23.0)) * WANDER;
    }

    /**
     * Whether a column's nearest surveyed sample within {@link #NEAR} belongs to a detected sloping
     * mountain-shadow reach, applying the same drowned-reservoir elevation-band filter as {@link #lakeSurface}.
     */
    boolean inShadowReach(double x, double z, double cellLevel, double drownedRef) {
        double wx = warpReachX(x, z), wz = warpReachZ(x, z);
        double spacing = (double) WATER_CELL / WATER_SAMPLES, sx = wx / spacing - 0.5, sz = wz / spacing - 0.5;
        int bx = Mth.floor(sx), bz = Mth.floor(sz);
        double nearestShadow = NEAR * NEAR, nearestWet = NEAR * NEAR;
        for (int dj = -1; dj <= 2; dj++) for (int di = -1; di <= 2; di++) {
            int si = bx + di, sj = bz + dj, k = Math.floorMod(sj, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(si, WATER_SAMPLES);
            double d2 = (sx - si) * (sx - si) + (sz - sj) * (sz - sj);
            if (d2 >= NEAR * NEAR) continue;
            Reaches reaches = reachLevels(Math.floorDiv(si, WATER_SAMPLES), Math.floorDiv(sj, WATER_SAMPLES));
            if ((reaches.shadow[k >> 6] >>> (k & 63) & 1) != 0 && d2 < nearestShadow) nearestShadow = d2;
            float height = reaches.samples[k];
            if (Float.isNaN(height)) continue;
            boolean drownedAt = (reaches.drowned[k >> 6] >>> (k & 63) & 1) != 0;
            if (drownedAt && !Double.isNaN(drownedRef) && isLowerDrownedOutsideBand(height, cellLevel, drownedRef)) continue;
            if (d2 < nearestWet) nearestWet = d2;
        }
        return nearestShadow < NEAR * NEAR && nearestShadow < nearestWet;
    }

    /**
     * Whether a drowned reservoir sample at {@code drownedHeight} lies more than {@link #DROP} m below
     * the column's local reach elevation band, so it must not adopt an upland pond sitting between sample centres.
     */
    static boolean isLowerDrownedOutsideBand(double drownedHeight, double cellLevel, double localLowest) {
        double reference = !Double.isNaN(cellLevel) ? Math.max(cellLevel, localLowest) : localLowest;
        return reference - drownedHeight > DROP;
    }

    /**
     * Lowest drowned sample within {@link #NEAR} that lies below {@code level} and within the same
     * elevation band ({@link #DROP} m), or {@code NaN} when none qualifies. Prevents a lower drowned
     * reservoir from pulling an unrelated upland pond into a deep sinkhole.
     */
    static double applyDrownedBy(double level, double[] heights, boolean[] drowned, int found) {
        double drownedBy = Double.NaN;
        for (int k = 0; k < found; k++) {
            if (!drowned[k]) continue;
            double d = heights[k];
            if (d < level && level - d <= DROP) {
                drownedBy = Double.isNaN(drownedBy) ? d : Math.min(drownedBy, d);
            }
        }
        return drownedBy;
    }

    /**
     * The bank beside a column whose water was levelled by its shores, on {@code dem}, or
     * {@link WaterLevels#MISSING} when the water runs on for {@link #BANK_SEEK} blocks. Wide open
     * water, the middle of a reservoir, is that: the shore is not beside it, and the level stays.
     * Directions that do meet land within the reach contribute the bank there, and the one nearest
     * this column's ground is the channel's edge rather than a wall or the next reach downstream.
     */
    private int bankEdge(GlobalElevation dem, double x, double z, int voxel, int ground) {
        int seek = Math.max(BANK_SEEK, voxel * 8);
        for (int reach : new int[] {seek / 2, seek}) {
            int first = 0;
            while (first < 8 && openWater(x + RING_X[first] * reach, z + RING_Z[first] * reach, voxel)) first++;
            if (first == 8 && reach == seek) return WaterLevels.MISSING;
            if (first == 8) continue;
            int stride = Math.max(8, voxel), fine = Math.max(1, voxel);
            int[] heights = new int[8];
            int n = 0;
            for (int k = 0; k < 8; k++) {
                int edge = -1;
                // For power-of-two voxels, the steps land on seek / 2 and seek: reuse what the reach check read there.
                for (int step = stride; step <= seek; step += stride) {
                    boolean wet = step == reach && k <= first ? k < first
                            : reach == seek && step == seek / 2 || openWater(x + RING_X[k] * step, z + RING_Z[k] * step, voxel);
                    if (!wet) { edge = step; break; }
                }
                if (edge < 0) continue;
                // The stride before the edge was water, and the edge itself is already known to be land.
                for (int step = edge - stride + fine; step < edge; step += fine) {
                    if (!openWater(x + RING_X[k] * step, z + RING_Z[k] * step, voxel)) { edge = step; break; }
                }
                double landX = Math.floor(x + RING_X[k] * edge) + 0.5, landZ = Math.floor(z + RING_Z[k] * edge) + 0.5;
                double waterX = Math.floor(x + RING_X[k] * Math.max(0, edge - fine)) + 0.5;
                double waterZ = Math.floor(z + RING_Z[k] * Math.max(0, edge - fine)) + 0.5;
                int landY = Mth.floor(SEA + 0.5 + dem.metres(landX, landZ));
                int waterY = Mth.floor(SEA + 0.5 + dem.metres(waterX, waterZ));
                heights[n++] = WaterLevels.bankReading(ground, landY, waterY, (int) FALL);
            }
            return WaterLevels.closestBank(ground, n == 0 ? new int[0] : Arrays.copyOf(heights, n));
        }
        return WaterLevels.MISSING;
    }

    /** Whether the land cover at a point is water or the open sea, so a bank search walks on through it. */
    private boolean openWater(double x, double z, int voxel) {
        int code = cover(x, z, voxel);
        return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA;
    }

    /** As {@link #openWater}, or water let through where a bridge or a causeway was: no shore to grow shallow by. */
    private boolean wetNow(double x, double z, int voxel) {
        return openWater(x, z, voxel) || bridges != null && letThrough(x, z, voxel);
    }

    /** The ground's height range over the water cells around a column, as {@link #lakeSurface} weighs them. */
    private double relief(double x, double z) {
        int ix = Mth.floor(x / WATER_CELL - 0.5), iz = Mth.floor(z / WATER_CELL - 0.5);
        double relief = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) relief = Math.max(relief, waterCell(ix + i, iz + j).relief);
        return relief;
    }

    /** Water cells' size in blocks, the elevation zoom and land cover overview (both about 40 m) they read, and their samples across. */
    static final int WATER_CELL = 1024;
    private static final int WATER_ZOOM = 12, WATER_OVERVIEW = 2, WATER_SAMPLES = 16;
    /** Maximum water samples in a {@link WaterCell} for its own height range to measure surrounding land. */
    static final int RELIEF_WATER_LIMIT = WATER_SAMPLES * WATER_SAMPLES * 3 / 4;
    /** How far water may stand above the lowest surveyed height near it, and, in steep country, below it. */
    private static final int BANK = 4, DIP = 2;
    /** How far, in blocks, a level taken from the shores looks for the bank beside a column. */
    private static final int BANK_SEEK = 128;
    /** Height range (metres, middle 80% of a cell's ground) above which a cell counts as steep country. */
    private static final double MOUNTAINS = 100;

    /**
     * A cell's water level in metres: the lowest quarter of its surveyed water heights, under the
     * banks blurred into it; how many of its samples are water; the range of its ground; and which
     * of its samples are the sea ({@link #seaSamples}). The level leaves out the sea's samples that
     * read above sea level, which are coarse fill rather than any lake's or river's height.
     */
    record WaterCell(double level, int samples, double relief, long[] sea, long[] slope) {
        WaterCell(double level, int samples, double relief, long[] sea) { this(level, samples, relief, sea, NO_SEA); }
    }
    final HydroCache<WaterCell> waterCells = new HydroCache<>(1 << 14, age);
    private final ConcurrentHashMap<Long, CompletableFuture<WaterCell>> waterCellInFlight = new ConcurrentHashMap<>();

    private WaterCell waterCell(int cx, int cz) {
        long key = arrivalKey(cx, cz, floorArrivals());
        WaterCell known = waterCells.get(key);
        if (known != null) return known;
        int made = age();
        return RotatingCache.singleFlight(waterCellInFlight, flight(key, made), () -> {
            WaterCell again = waterCells.get(key);
            if (again != null) return again;
            Survey survey = survey(cx, cz);
            long[] slope = hydrologyV2 ? slopeOf(cx, cz, survey, made) : NO_SEA;
            long[] sea = seaSamples(cx, cz, survey, slope, made);
            double[] water = new double[survey.metres.length];
            int count = 0;
            for (int k = 0; k < water.length; k++) {
                boolean raisedSea = (sea[k >> 6] >>> (k & 63) & 1) != 0 && survey.metres[k] > SEA_METRES;
                if ((slope[k >> 6] >>> (k & 63) & 1) != 0) continue;
                if ((survey.kind[k] == WET || survey.kind[k] == FLAT) && !raisedSea) water[count++] = survey.metres[k];
            }
            WaterCell cell;
            if (count < 4) cell = new WaterCell(0, 0, survey.relief, sea, slope);
            else {
                java.util.Arrays.sort(water, 0, count);
                cell = new WaterCell(water[count / 4], count, survey.relief, sea, slope);
            }
            waterCells.put(key, cell, made);
            return cell;
        });
    }

    /** Cells each way whose water a reach's level is taken over, and the most two neighbouring water samples of one reach differ by. */
    private static final int REACH = 3;
    private static final double DROP = 8;
    /**
     * Reach windows are flooded with a queue that never shrinks and one set of marks cleared after each flood,
     * and dry cells' sea samples come from one land cover mask lookup each; {@code false} restores the shrinking
     * queue, a fresh mark array for every flood and a lookup per sample, for comparisons. Same output either way.
     */
    private static final boolean FAST_REACH = !"false".equals(System.getProperty("earthplatform.far.fastReach"));

    /**
     * A first-in first-out queue for floods that enqueue each sample at most once while it is not empty: an array
     * as long as the window, read and written from its start, which starts again whenever the queue empties. The
     * shrinking queue reallocated its array over and over as floods emptied and refilled it.
     */
    private static final class Flood extends it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue {
        private final int[] items;
        private int head, tail;

        Flood(int capacity) { super(0); items = new int[capacity]; }

        @Override public void enqueue(int x) { items[tail++] = x; }
        @Override public int dequeueInt() {
            if (head == tail) throw new java.util.NoSuchElementException();
            int x = items[head++];
            if (head == tail) head = tail = 0;
            return x;
        }
        @Override public int size() { return tail - head; }
        @Override public boolean isEmpty() { return head == tail; }
        @Override public void clear() { head = tail = 0; }
    }
    /** Reach levels as far as they have been found. */
    final HydroCache<Reaches> reaches = new HydroCache<>(1 << 12, age);
    private final ConcurrentHashMap<Long, CompletableFuture<Reaches>> reachesInFlight = new ConcurrentHashMap<>();
    /**
     * A cell's reach levels, lowest first, and which of them are drowned ground's; the level of the
     * reach each of its own samples belongs to, or NaN; which of its samples are drowned; and which
     * lie on a falls' face ({@link #fallingWater}); and, if any, the level of the drowned water
     * closing round each of its dry samples ({@link #drownedLand}), or NaN.
     */
    record Reaches(double[] levels, boolean[] drownedLevels, float[] samples, long[] drowned, long[] falling, long[] glacial, long[] shadow, @Nullable float[] drownedLand) {}
    /** Fewest of a cell's own samples a reach needs to keep its own level there, rather than count as a stray reading. */
    private static final int REACH_SAMPLES = 3;
    /** How far, in samples, a column takes its level from the surveyed water samples near it. */
    private static final double NEAR = 1.5;
    /** How far, in blocks, the edges where water steps down wander either way. */
    private static final double WANDER = 14;

    /** Drops of more than {@link #DROP} between wide water samples a reach must cross to count as drowned ground. */
    private static final int DROWNED_CROSSINGS = 3;
    /** How far, in samples, a drowned sample's level takes its shores from, and the fewest it needs to rather than its body's. */
    private static final int SHORE_REACH = 24, SHORE_POINTS = 16;
    /** Fewest samples of water joined within {@link #DROP} that stand as a reach either side of a falls; most samples of pockets between. */
    private static final int FALL_POOL = 8, FACE = 64;
    /** Least drop, in metres, between the reaches either side of a falls' face. */
    private static final double FALL = 20;

    /**
     * Drowned ground in a reach window ({@link #reachLevels}): for each sample, the level of the
     * drowned water it lies under, or NaN; or null if there is none. Each body of wide water is
     * flooded through water within {@value #DROP} metres and across greater drops between wide
     * samples; with {@value #DROWNED_CROSSINGS} such drops or more it is drowned, at its shores'
     * level, and so is all water joined to it that lies below that level, as the arms it backs up
     * into side valleys.
     */
    /** Steepest reach-grid water slope that still counts as flat (ordinary and glacier-front), minimum shadow vertical span, and max narrow-tail flood steps. */
    static final double SHADOW_FLAT_GRAD = 0.15;
    static final double SHADOW_GLACIAL_FLAT_GRAD = 0.30;
    static final double SHADOW_MIN_SPAN = 3.0 * DROP;
    static final int SHADOW_TAIL_STEPS = 8;

    /** Result of {@link #drownedGround}: drowned reservoir levels, retreating-glacier proglacial lake levels, sloping mountain-shadow mask, and optional precomputed falling-water levels. */
    record SteppedWater(@Nullable float[] sunk, @Nullable float[] glacial, @Nullable boolean[] shadow,
                        @Nullable float[] falls, boolean fallsComputed) {}

    @FunctionalInterface
    interface ShoreHeight { double at(int wi, int wj, int di, int dj); }

    /** Whether a stepped wide water body's elevated shores are a glacier ice front rather than a drowned reservoir's valley walls. */
    static boolean isGlacierFront(int elevatedShores, int elevatedIceShores) {
        return elevatedIceShores >= 2 || elevatedIceShores >= 1 && elevatedIceShores * 4 >= elevatedShores;
    }

    /** Whether a stepped water body lacks any flat lake surface and spans enough elevation to be a sloping mountain shadow. */
    static boolean isSlopingShadowBody(int evaluated, int flat, double spanMetres) {
        return evaluated > 0 && flat * 10 < evaluated && spanMetres > SHADOW_MIN_SPAN;
    }

    /**
     * Water-only surface slope (rise per physical ground metre) at sample {@code at} across the reach grid.
     * Uses two-sided minimum one-sided difference per cardinal axis so a flat pool rim or corner meeting
     * a steep cliff apron reads {@code 0.0} while a continuous ramp reads its true grade. Never inspects
     * {@code ground[]} so steep dry valley walls beside a flat river or lake cannot inflate the water's
     * slope. Falls back to the minimum diagonal wet neighbour only when no cardinal wet neighbour exists;
     * returns {@code NaN} when {@code at} is dry, isolated, or {@code spacingMetres} is invalid.
     */
    static double waterSlope(float[] water, int span, int at, double spacingMetres) {
        if (spacingMetres <= 0.0 || !Double.isFinite(spacingMetres)) return Double.NaN;
        float h = water[at];
        if (Float.isNaN(h)) return Double.NaN;
        int i = at % span, j = at / span;
        float hl = i > 0 ? water[at - 1] : Float.NaN;
        float hr = i < span - 1 ? water[at + 1] : Float.NaN;
        float hu = j > 0 ? water[at - span] : Float.NaN;
        float hd = j < span - 1 ? water[at + span] : Float.NaN;
        double gx = Double.NaN;
        if (!Float.isNaN(hl) && !Float.isNaN(hr)) gx = Math.min(Math.abs(h - hl), Math.abs(hr - h)) / spacingMetres;
        else if (!Float.isNaN(hl)) gx = Math.abs(h - hl) / spacingMetres;
        else if (!Float.isNaN(hr)) gx = Math.abs(hr - h) / spacingMetres;
        double gz = Double.NaN;
        if (!Float.isNaN(hu) && !Float.isNaN(hd)) gz = Math.min(Math.abs(h - hu), Math.abs(hd - h)) / spacingMetres;
        else if (!Float.isNaN(hu)) gz = Math.abs(h - hu) / spacingMetres;
        else if (!Float.isNaN(hd)) gz = Math.abs(hd - h) / spacingMetres;
        if (Double.isFinite(gx) && Double.isFinite(gz)) return Math.hypot(gx, gz);
        if (Double.isFinite(gx)) return gx;
        if (Double.isFinite(gz)) return gz;
        double diag = Double.NaN;
        double diagRun = spacingMetres * SQRT2;
        for (int dj = -1; dj <= 1; dj += 2) for (int di = -1; di <= 1; di += 2) {
            int ni = i + di, nj = j + dj;
            if (ni < 0 || nj < 0 || ni >= span || nj >= span) continue;
            float hn = water[nj * span + ni];
            if (Float.isNaN(hn)) continue;
            double slope = Math.abs(hn - h) / diagRun;
            if (Double.isNaN(diag) || slope < diag) diag = slope;
        }
        return diag;
    }

    private SteppedWater drownedGround(int cx, int cz, int span, float[] water, float[] ground, boolean[] iceAt, Runnable dryGround, boolean[] seaAt,
                                       it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue, double spacingMetres) {
        return drownedGround(span, water, ground, iceAt, dryGround, seaAt, (wi, wj, di, dj) -> shoreHeight(cx, cz, wi, wj, di, dj), queue, hydrologyV2, spacingMetres);
    }

    static SteppedWater drownedGround(int span, float[] water, float[] ground, boolean[] iceAt, Runnable dryGround, boolean[] seaAt,
                                      ShoreHeight shore, it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue) {
        return drownedGround(span, water, ground, iceAt, dryGround, seaAt, shore, queue, false, (double) WATER_CELL / WATER_SAMPLES);
    }

    static SteppedWater drownedGround(int span, float[] water, float[] ground, boolean[] iceAt, Runnable dryGround, boolean[] seaAt,
                                      ShoreHeight shore, it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue, boolean detectShadows) {
        return drownedGround(span, water, ground, iceAt, dryGround, seaAt, shore, queue, detectShadows, (double) WATER_CELL / WATER_SAMPLES);
    }

    static SteppedWater drownedGround(int span, float[] water, float[] ground, boolean[] iceAt, Runnable dryGround, boolean[] seaAt,
                                      ShoreHeight shore, it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue, boolean detectShadows, double spacingMetres) {
        float[] sunk = null, glacial = null;
        boolean[] shadow = null;
        it.unimi.dsi.fastutil.ints.IntArrayList shadowCores = null;
        it.unimi.dsi.fastutil.booleans.BooleanArrayList shadowCoreGlacial = null;
        int[] owner = null;
        boolean[] seen = new boolean[span * span];
        it.unimi.dsi.fastutil.ints.IntArrayList body = new it.unimi.dsi.fastutil.ints.IntArrayList();
        it.unimi.dsi.fastutil.doubles.DoubleArrayList shores = new it.unimi.dsi.fastutil.doubles.DoubleArrayList();
        it.unimi.dsi.fastutil.floats.FloatArrayList levels = new it.unimi.dsi.fastutil.floats.FloatArrayList();
        // Phase 1: classify all stepped wide-water bodies into shadow cores, glacial lakes, or drowned reservoirs
        // without running narrow-tail floods mid-scan (eliminating scan-order asymmetry).
        for (int start = 0; start < span * span; start++) {
            if (seen[start] || Float.isNaN(water[start]) || seaAt[start] || !wideWater(water, span, start % span, start / span)) continue;
            seen[start] = true;
            queue.enqueue(start);
            body.clear();
            int crossings = 0;
            while (!queue.isEmpty()) {
                int at = queue.dequeueInt(), i = at % span, j = at / span;
                body.add(at);
                if (!wideWater(water, span, i, j)) continue;
                for (int d = 0; d < 8; d += 2) {
                    int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d], n = nj * span + ni;
                    if (ni < 0 || nj < 0 || ni >= span || nj >= span || seen[n] || Float.isNaN(water[n]) || seaAt[n]) continue;
                    if (Math.abs(water[n] - water[at]) > DROP) {
                        if (!wideWater(water, span, ni, nj)) continue;
                        crossings++;
                    }
                    seen[n] = true;
                    queue.enqueue(n);
                }
            }
            if (detectShadows) {
                // Count all undirected East/South wide-wide drop edges in body for reflection & scan-order invariance.
                crossings = 0;
                for (int m = 0; m < body.size(); m++) {
                    int at = body.getInt(m), i = at % span, j = at / span;
                    if (!wideWater(water, span, i, j)) continue;
                    if (i + 1 < span) {
                        int n = at + 1;
                        if (!Float.isNaN(water[n]) && !seaAt[n] && wideWater(water, span, i + 1, j)
                                && Math.abs(water[n] - water[at]) > DROP) {
                            crossings++;
                        }
                    }
                    if (j + 1 < span) {
                        int n = at + span;
                        if (!Float.isNaN(water[n]) && !seaAt[n] && wideWater(water, span, i, j + 1)
                                && Math.abs(water[n] - water[at]) > DROP) {
                            crossings++;
                        }
                    }
                }
            }
            double[] preSlopes = null;
            int preEvaluated = 0, preFlat = 0;
            if (crossings < DROWNED_CROSSINGS) {
                if (!detectShadows) continue;
                // High-latitude or diagonally rotated sloping shadows can have cardinal steps <= DROP (0 crossings)
                // while still spanning > SHADOW_MIN_SPAN; bail out on flat lakes and gentle wide rivers before
                // dryGround. Checking against SHADOW_FLAT_GRAD (<= SHADOW_GLACIAL_FLAT_GRAD) is strictly sound:
                // any body failing at 0.15 can never classify as a shadow even when glacierFront is true.
                double minW = Double.POSITIVE_INFINITY, maxW = Double.NEGATIVE_INFINITY;
                for (int m = 0; m < body.size(); m++) {
                    double w = water[body.getInt(m)];
                    if (w < minW) minW = w;
                    if (w > maxW) maxW = w;
                }
                double bodySpan = maxW - minW;
                if (bodySpan <= SHADOW_MIN_SPAN) continue;
                preSlopes = new double[body.size()];
                for (int m = 0; m < body.size(); m++) {
                    double ws = waterSlope(water, span, body.getInt(m), spacingMetres);
                    preSlopes[m] = ws;
                    if (Double.isNaN(ws)) continue;
                    preEvaluated++;
                    if (ws <= SHADOW_FLAT_GRAD) preFlat++;
                }
                if (!isSlopingShadowBody(preEvaluated, preFlat, bodySpan)) continue;
            }
            dryGround.run();
            double[] bodyWater = new double[body.size()];
            for (int m = 0; m < body.size(); m++) bodyWater[m] = water[body.getInt(m)];
            java.util.Arrays.sort(bodyWater);
            double lowWater = bodyWater[bodyWater.length / 8];
            shores.clear();
            int elevatedShores = 0, elevatedIceShores = 0;
            boolean touchesSea = false;
            for (int m = 0; m < body.size(); m++) {
                int at = body.getInt(m), i = at % span, j = at / span;
                for (int d = 0; d < 8; d += 2) {
                    int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d], n = nj * span + ni;
                    if (ni >= 0 && nj >= 0 && ni < span && nj < span) {
                        if (detectShadows && !touchesSea) {
                            if (seaAt[n]) {
                                touchesSea = true;
                            } else if (!Float.isNaN(water[n]) && !wideWater(water, span, ni, nj)) {
                                // A steep (> DROP/sample) fjord-wall shadow descending perpendicularly into seaAt leaves
                                // a 1-sample non-wide wet rim outside body; detect sea contact through that rim too.
                                for (int d2 = 0; d2 < 8; d2 += 2) {
                                    int si = ni + (int) RING_X[d2], sj = nj + (int) RING_Z[d2];
                                    if (si >= 0 && sj >= 0 && si < span && sj < span && seaAt[sj * span + si]) {
                                        touchesSea = true;
                                        break;
                                    }
                                }
                            }
                        }
                        if (!Float.isNaN(ground[n])) {
                            double h = shore.at(i, j, ni, nj);
                            shores.add(h);
                            if (h > lowWater + DROP || water[at] > lowWater + DROP) {
                                elevatedShores++;
                                if (iceAt[n]) elevatedIceShores++;
                            }
                        }
                    }
                }
            }
            boolean glacierFront = isGlacierFront(elevatedShores, elevatedIceShores);
            double[] around = null;
            if (!shores.isEmpty() && !glacierFront) {
                around = shores.toDoubleArray();
                java.util.Arrays.sort(around);
            }
            // A newly flooded steep V-gorge reservoir lies inside a genuinely level, non-sea-bounded basin waterline
            // (shore IQR <= 2 * DROP and p90Water <= q25Shore) even when 0% of its pre-impoundment floor is flat;
            // concave mountain couloirs, fjord-wall shadows touching seaAt, and planar face shadows fail this veto.
            boolean drownedBasin = around != null && !touchesSea
                    && around[(around.length * 3) / 4] - around[around.length / 4] <= 2.0 * DROP
                    && bodyWater[(bodyWater.length * 9) / 10] <= around[around.length / 4];
            if (detectShadows && !drownedBasin) {
                double flatGrad = glacierFront ? SHADOW_GLACIAL_FLAT_GRAD : SHADOW_FLAT_GRAD;
                double[] slopes = preSlopes;
                int evaluated, flat;
                if (slopes != null && !glacierFront) {
                    evaluated = preEvaluated;
                    flat = preFlat;
                } else {
                    if (slopes == null) slopes = new double[body.size()];
                    evaluated = 0;
                    flat = 0;
                    for (int m = 0; m < body.size(); m++) {
                        double ws = preSlopes != null ? preSlopes[m] : waterSlope(water, span, body.getInt(m), spacingMetres);
                        slopes[m] = ws;
                        if (Double.isNaN(ws)) continue;
                        evaluated++;
                        if (ws <= flatGrad) flat++;
                    }
                }
                double bodySpan = bodyWater[bodyWater.length - 1] - bodyWater[0];
                if (isSlopingShadowBody(evaluated, flat, bodySpan)) {
                    if (shadow == null) shadow = new boolean[span * span];
                    if (shadowCores == null) {
                        shadowCores = new it.unimi.dsi.fastutil.ints.IntArrayList();
                        shadowCoreGlacial = new it.unimi.dsi.fastutil.booleans.BooleanArrayList();
                    }
                    // Only mark sloping samples (> flatGrad) so any connected flat pool stays wet as its own reach.
                    for (int m = 0; m < body.size(); m++) {
                        double ws = slopes[m];
                        if (!Double.isNaN(ws) && ws > flatGrad) {
                            int at = body.getInt(m);
                            shadow[at] = true;
                            shadowCores.add(at);
                            shadowCoreGlacial.add(glacierFront);
                        }
                    }
                    continue;
                }
            }
            if (crossings < DROWNED_CROSSINGS) continue;
            if (shores.isEmpty()) continue;
            // A proglacial lake where a glacier retreated after the elevation survey steps up over the old ice
            // tongue into SNOW_AND_ICE walls; unlike a flooded reservoir, its true surface lies at the low lake
            // level rather than the elevated ice shore.
            if (glacierFront) {
                if (glacial == null) {
                    glacial = new float[span * span];
                    java.util.Arrays.fill(glacial, Float.NaN);
                }
                for (int m = 0; m < body.size(); m++) glacial[body.getInt(m)] = (float) lowWater;
                continue;
            }
            if (sunk == null) {
                sunk = new float[span * span];
                java.util.Arrays.fill(sunk, Float.NaN);
                owner = new int[span * span];
                java.util.Arrays.fill(owner, -1);
            }
            for (int m = 0; m < body.size(); m++) { sunk[body.getInt(m)] = (float) around[around.length / 2]; owner[body.getInt(m)] = levels.size(); }
            levels.add((float) around[around.length / 2]);
        }
        // Finalize sunk back-up flood before computing fallingWater and Phase 2 narrow shadow tails.
        if (sunk != null) {
            // Each body backs up into the water joined to it that lies below its level, nearest body first.
            for (int at = 0; at < span * span; at++) if (owner[at] >= 0) queue.enqueue(at);
            while (!queue.isEmpty()) {
                int at = queue.dequeueInt(), i = at % span, j = at / span;
                float level = sunk[at] = levels.getFloat(owner[at]);
                for (int d = 0; d < 8; d += 2) {
                    int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d], n = nj * span + ni;
                    if (ni < 0 || nj < 0 || ni >= span || nj >= span || Float.isNaN(water[n]) || seaAt[n] || owner[n] >= 0 || water[n] > level + BANK) continue;
                    if (glacial != null && !Float.isNaN(glacial[n]) || shadow != null && shadow[n]) continue;
                    if (!drownedShores(span, ground, ni, nj, level, shore)) continue;
                    owner[n] = owner[at];
                    queue.enqueue(n);
                }
            }
            // The cell's own samples take the middle of the shores near them, the same whichever window finds them,
            // rather than the whole body's in this window, which stepped the water at the cells' edges; but never more
            // than a bank's height from the middle of all the body's shores: narrow arms up steep side valleys read
            // their shores high and would climb them, and a river by its falls' gorge reads them low.
            int fullSpan = (2 * REACH + 1) * WATER_SAMPLES;
            int first = span >= fullSpan ? REACH * WATER_SAMPLES : 0, last = span >= fullSpan ? first + WATER_SAMPLES : span;
            for (int b = 0; b < levels.size(); b++) {
                shores.clear();
                body.clear();
                for (int at = 0; at < span * span; at++) {
                    if (owner[at] != b) continue;
                    int i = at % span, j = at / span;
                    for (int d = 0; d < 8; d += 2) {
                        int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d];
                        if (ni >= 0 && nj >= 0 && ni < span && nj < span && !Float.isNaN(ground[nj * span + ni])) { shores.add(shore.at(i, j, ni, nj)); body.add(at); }
                    }
                }
                if (shores.isEmpty()) continue;
                double[] near = shores.toDoubleArray(), all = near.clone();
                java.util.Arrays.sort(all);
                double middle = all[all.length / 2];
                // Shores far under the middle are a falls' gorge or pool the body reached across its lip, as below
                // Niagara's Horseshoe, where the survey flattens the river to the gorge's level: water there takes
                // their middle, so it drops once at the lip.
                int under = 0;
                while (under < all.length && all[under] < middle - FALL) under++;
                double pool = under >= SHORE_POINTS ? all[under / 2] : Double.NaN;
                for (int j = first; j < last; j++) for (int i = first; i < last; i++) {
                    int at = j * span + i, count = 0;
                    if (owner[at] != b) continue;
                    for (int q = 0; q < body.size(); q++) {
                        int pi = body.getInt(q) % span - i, pj = body.getInt(q) / span - j;
                        if (pi * pi + pj * pj <= SHORE_REACH * SHORE_REACH) near[count++] = shores.getDouble(q);
                    }
                    if (count < SHORE_POINTS) { sunk[at] = (float) middle; continue; }
                    java.util.Arrays.sort(near, 0, count);
                    sunk[at] = (float) (near[count / 2] < middle - FALL && !Double.isNaN(pool) ? pool : Mth.clamp(near[count / 2], middle - BANK, middle + BANK));
                }
            }
        }
        // Phase 2: compute fallingWater using Phase 1 shadow cores (so shadow cores cannot act as FALL_POOLs
        // while real waterfalls earn falls[at]), then run two order-independent bounded narrow-tail passes
        // (Pass 2a: non-glacial cores with SHADOW_FLAT_GRAD; Pass 2b: glacial cores with SHADOW_GLACIAL_FLAT_GRAD),
        // skipping falls, sunk, glacial, wideWater, and flat samples.
        if (shadowCores != null && !shadowCores.isEmpty()) {
            float[] falls = fallingWater(span, water, sunk, glacial, shadow, seaAt, queue, spacingMetres);
            int[] depth = new int[span * span];
            for (int pass = 0; pass < 2; pass++) {
                boolean glacialPass = pass == 1;
                double flatGrad = glacialPass ? SHADOW_GLACIAL_FLAT_GRAD : SHADOW_FLAT_GRAD;
                boolean anyCore = false;
                for (int m = 0; m < shadowCores.size(); m++) {
                    if (shadowCoreGlacial.getBoolean(m) == glacialPass) {
                        anyCore = true;
                        break;
                    }
                }
                if (!anyCore) continue;
                java.util.Arrays.fill(depth, -1);
                for (int m = 0; m < shadowCores.size(); m++) {
                    int at = shadowCores.getInt(m);
                    if (shadowCoreGlacial.getBoolean(m) == glacialPass) {
                        depth[at] = 0;
                        queue.enqueue(at);
                    } else {
                        depth[at] = SHADOW_TAIL_STEPS + 1;
                    }
                }
                while (!queue.isEmpty()) {
                    int at = queue.dequeueInt();
                    int nextDepth = depth[at] + 1;
                    if (nextDepth > SHADOW_TAIL_STEPS) continue;
                    int i = at % span, j = at / span;
                    for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                        if (di == 0 && dj == 0) continue;
                        int ni = i + di, nj = j + dj;
                        if (ni < 0 || nj < 0 || ni >= span || nj >= span) continue;
                        int n = nj * span + ni;
                        if (depth[n] >= 0 || Float.isNaN(water[n]) || seaAt[n]) continue;
                        if (sunk != null && !Float.isNaN(sunk[n]) || glacial != null && !Float.isNaN(glacial[n])) continue;
                        if (falls != null && !Float.isNaN(falls[n])) continue;
                        if (wideWater(water, span, ni, nj)) continue;
                        double ws = waterSlope(water, span, n, spacingMetres);
                        if (!Double.isNaN(ws) && ws > flatGrad) {
                            shadow[n] = true;
                            depth[n] = nextDepth;
                            queue.enqueue(n);
                        }
                    }
                }
            }
            return new SteppedWater(sunk, glacial, shadow, falls, true);
        }
        return new SteppedWater(sunk, glacial, shadow, null, false);
    }

    /**
     * Water on a falls' face in a reach window ({@link #reachLevels}): for each sample, the level
     * it takes, or NaN; or null if there is none. Where water pours over a falls, its spray and
     * the rapids above and below it map as water down the face, which the survey reads at every
     * height between the reach above and the pool below, a few samples each, as at Iguazu's Devil's
     * Throat or Gullfoss; taken as they read, they stood in a staircase of ledges down the falls.
     * Water is level but where it falls, so each pocket of such water, joined to fewer than
     * {@value #FALL_POOL} samples within {@value #DROP} metres, lying between reaches at least
     * {@value #FALL} metres apart, takes the level of whichever of them reads nearest its own: the
     * falls drops once, from the reach above to the pool below. Pockets of more than
     * {@value #FACE} samples are a river's own course down its valley, and keep their heights.
     */
    @Nullable
    private static float[] fallingWater(int span, float[] water, @Nullable float[] sunk, @Nullable float[] glacial, @Nullable boolean[] shadow, boolean[] seaAt, it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue, double spacingMetres) {
        int count = span * span;
        float[] height = new float[count];
        for (int at = 0; at < count; at++) height[at] = seaAt[at] || shadow != null && shadow[at] ? Float.NaN : sunk != null && !Float.isNaN(sunk[at]) ? sunk[at] : glacial != null && !Float.isNaN(glacial[at]) ? glacial[at] : water[at];
        // Reaches: water joined within a drop, each with its size and the lowest quarter of its heights.
        // Pieces where at least half of samples are 8-adjacent to a Phase 1 shadow core (shadowAdjacent * 2 >= size)
        // must be at least half flat/leveled (flatCount * 2 >= size) to qualify as a FALL_POOL so a shadow
        // core's unmasked 1-sample-wide contour rim (even with a 1-cell flat tip) cannot masquerade as an
        // upper lake, while steep rivers brushing a shadow core at a few contacts keep exact FALL_POOL behavior.
        int[] piece = new int[count];
        java.util.Arrays.fill(piece, -1);
        it.unimi.dsi.fastutil.ints.IntArrayList sizes = new it.unimi.dsi.fastutil.ints.IntArrayList(), members = new it.unimi.dsi.fastutil.ints.IntArrayList();
        it.unimi.dsi.fastutil.booleans.BooleanArrayList poolEligible = shadow != null ? new it.unimi.dsi.fastutil.booleans.BooleanArrayList() : null;
        it.unimi.dsi.fastutil.floats.FloatArrayList levels = new it.unimi.dsi.fastutil.floats.FloatArrayList();
        float[] heights = new float[count];
        for (int start = 0; start < count; start++) {
            if (piece[start] >= 0 || Float.isNaN(height[start])) continue;
            int id = sizes.size(), size = 0;
            int shadowAdjacent = 0;
            int flatCount = 0;
            piece[start] = id;
            queue.enqueue(start);
            while (!queue.isEmpty()) {
                int at = queue.dequeueInt(), i = at % span, j = at / span;
                heights[size++] = height[at];
                if (poolEligible != null) {
                    if (sunk != null && !Float.isNaN(sunk[at]) || glacial != null && !Float.isNaN(glacial[at])) {
                        flatCount++;
                    } else {
                        double ws = waterSlope(water, span, at, spacingMetres);
                        if (!Double.isNaN(ws) && ws <= SHADOW_FLAT_GRAD) flatCount++;
                    }
                }
                boolean nearShadow = false;
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                    int ni = i + di, nj = j + dj, n = nj * span + ni;
                    if (ni < 0 || nj < 0 || ni >= span || nj >= span) continue;
                    if (poolEligible != null && shadow[n]) {
                        nearShadow = true;
                        continue;
                    }
                    if (piece[n] >= 0 || Float.isNaN(height[n]) || Math.abs(height[n] - height[at]) > DROP) continue;
                    piece[n] = id;
                    queue.enqueue(n);
                }
                if (nearShadow) shadowAdjacent++;
            }
            java.util.Arrays.sort(heights, 0, size);
            sizes.add(size);
            if (poolEligible != null) {
                poolEligible.add(size >= FALL_POOL && (shadowAdjacent * 2 < size || flatCount * 2 >= size));
            }
            levels.add(heights[size / 4]);
        }
        // Pockets: small reaches joined to each other, and the big reaches beside them.
        float[] falling = null;
        boolean[] seen = new boolean[count];
        it.unimi.dsi.fastutil.floats.FloatArrayList beside = new it.unimi.dsi.fastutil.floats.FloatArrayList();
        for (int start = 0; start < count; start++) {
            if (seen[start] || piece[start] < 0) continue;
            if (poolEligible != null ? poolEligible.getBoolean(piece[start]) : sizes.getInt(piece[start]) >= FALL_POOL) continue;
            seen[start] = true;
            queue.enqueue(start);
            members.clear();
            beside.clear();
            while (!queue.isEmpty()) {
                int at = queue.dequeueInt(), i = at % span, j = at / span;
                members.add(at);
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                    int ni = i + di, nj = j + dj, n = nj * span + ni;
                    if (ni < 0 || nj < 0 || ni >= span || nj >= span || piece[n] < 0) continue;
                    if (poolEligible != null ? poolEligible.getBoolean(piece[n]) : sizes.getInt(piece[n]) >= FALL_POOL) {
                        if (!beside.contains(levels.getFloat(piece[n]))) beside.add(levels.getFloat(piece[n]));
                    } else if (!seen[n]) {
                        seen[n] = true;
                        queue.enqueue(n);
                    }
                }
            }
            if (members.size() > FACE || beside.size() < 2) continue;
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
            for (int k = 0; k < beside.size(); k++) { low = Math.min(low, beside.getFloat(k)); high = Math.max(high, beside.getFloat(k)); }
            if (high - low < FALL) continue;
            for (int m = 0; m < members.size(); m++) {
                int at = members.getInt(m);
                if (height[at] < low - BANK || height[at] > high + BANK) continue;
                float nearest = Float.NaN;
                for (int k = 0; k < beside.size(); k++) if (Float.isNaN(nearest) || Math.abs(beside.getFloat(k) - height[at]) < Math.abs(nearest - height[at])) nearest = beside.getFloat(k);
                if (falling == null) { falling = new float[count]; java.util.Arrays.fill(falling, Float.NaN); }
                falling[at] = nearest;
            }
        }
        return falling;
    }

    /** How far, in samples, drowned water or ground above its level must close round dry ground for it to lie under the water. */
    private static final int ENCLOSED = 6;
    /** Most blocks a drowned reach's shore may lie under its level and rise to it. */
    private static final int DROWNED_SHORE = 12;

    /**
     * Drowned land in a reach window ({@link #reachLevels}): for each of the centre cell's samples,
     * the level of drowned water closing round its dry ground, or NaN. The land cover maps a
     * reservoir's shallows, flooded terraces and backwaters as land, but their survey is the
     * valley before the dam, metres to tens of metres under the water; kept as land, they stood as
     * dry pits walled by water. Dry ground under the drowned level lies under it where, within
     * {@value #ENCLOSED} samples every way, drowned water or ground above the level closes round
     * it, drowned water on two sides at least. Below a dam, the valley runs on under the level, to
     * water that is not drowned, and stays dry.
     */
    private static float[] drownedLand(int span, int first, float[] ground, float[] sunk) {
        float[] land = new float[WATER_SAMPLES * WATER_SAMPLES];
        java.util.Arrays.fill(land, Float.NaN);
        for (int j = 0; j < WATER_SAMPLES; j++) for (int i = 0; i < WATER_SAMPLES; i++) {
            int at = (j + first) * span + i + first;
            if (Float.isNaN(ground[at])) continue;
            // Each way, the walk ends at drowned water, at ground above the water's level, or open: at other water,
            // or still under the level, as a valley running on below a dam.
            float[] wall = new float[4];
            int wet = 0;
            float level = Float.NaN;
            for (int d = 0; d < 4; d++) {
                wall[d] = Float.NaN;
                for (int step = 1; step <= ENCLOSED; step++) {
                    int ni = i + first + (int) RING_X[2 * d] * step, nj = j + first + (int) RING_Z[2 * d] * step;
                    if (ni < 0 || nj < 0 || ni >= span || nj >= span) break;
                    int n = nj * span + ni;
                    if (!Float.isNaN(sunk[n])) { wet++; level = Float.isNaN(level) ? sunk[n] : Math.max(level, sunk[n]); wall[d] = Float.POSITIVE_INFINITY; break; }
                    if (Float.isNaN(ground[n])) break;
                    wall[d] = Math.max(Float.isNaN(wall[d]) ? Float.NEGATIVE_INFINITY : wall[d], ground[n]);
                }
            }
            int closed = 0;
            for (int d = 0; d < 4; d++) if (!Float.isNaN(wall[d]) && wall[d] >= level) closed++;
            if (wet >= 2 && closed == 4 && ground[at] < level) land[j * WATER_SAMPLES + i] = level;
        }
        return land;
    }

    /**
     * Level, in metres, of drowned water by a column, or NaN where there is none. {@code under}
     * tells whether the column lies under that water, as the four samples round it are drowned
     * water or drowned land ({@link #drownedLand}), or dry land above the level beside them; or
     * whether only some of them are drowned water, whose shore may rise to it. The level may lie
     * under the sea's, as the Dead Sea's does.
     */
    private double drownedLevel(int x, int z, boolean[] under) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        int sx = Mth.floor(x / spacing - 0.5), sz = Mth.floor(z / spacing - 0.5);
        return drownedSupport(sx, sz, under);
    }

    /**
     * The level of the lake whose water drowned the land at a column to {@code level}, or {@link #DRY} where that water
     * has no one level: the land lies under the lake's own level, not under its samples'. Other water beside it, a pond
     * on the rim say, has no part in it.
     */
    private int drownedLake(CoverMemo memo, int x, int z, int voxel, double level) {
        if (lakeLevels == null || voxel > LAKE_VOXEL || quick()) return DRY;
        int spacing = WATER_CELL / WATER_SAMPLES, sx = Math.floorDiv(x - spacing / 2, spacing), sz = Math.floorDiv(z - spacing / 2, spacing);
        for (int c = 0; c < 4; c++) for (int d = 0; d < 4; d++) for (int step = 0; step <= ENCLOSED; step++) {
            int px = sx + (c & 1) + (int) RING_X[2 * d] * step, pz = sz + (c >> 1) + (int) RING_Z[2 * d] * step;
            int cx = Math.floorDiv(px, WATER_SAMPLES), cz = Math.floorDiv(pz, WATER_SAMPLES), k = Math.floorMod(pz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(px, WATER_SAMPLES);
            // The walk ends at the first water, as it does there.
            if (survey(cx, cz).kind[k] == DRY_LAND) continue;
            Reaches reaches = reachLevels(cx, cz);
            if ((reaches.drowned[k >> 6] >>> (k & 63) & 1) != 0 && reaches.samples[k] == level) {
                int lake = lakeLevel(memo, px * spacing + spacing / 2, pz * spacing + spacing / 2, 1);
                if (lake != DRY) return lake;
            }
            break;
        }
        return DRY;
    }

    /**
     * Whether the water that drowned the land at a column to {@code level}, by the walk of {@link #drownedLake}, is a lagoon with the
     * sea's level over ground that tells nothing ({@link LakeLevels.Answer#unmeasured}). A cell judges drowned water by its own
     * surroundings, so the next one may give the same water a level a little off: of several waters, that whose level lies nearest
     * counts. Near and far alike: such land was dry near by and flooded from afar.
     */
    private boolean drownedByLagoon(int x, int z, int voxel, double level) {
        if (lakeLevels == null || quick()) return false;
        int spacing = WATER_CELL / WATER_SAMPLES, sx = Math.floorDiv(x - spacing / 2, spacing), sz = Math.floorDiv(z - spacing / 2, spacing), count = 0;
        int[] xs = new int[16], zs = new int[16];
        double[] off = new double[16];
        for (int c = 0; c < 4; c++) for (int d = 0; d < 4; d++) for (int step = 0; step <= ENCLOSED; step++) {
            int px = sx + (c & 1) + (int) RING_X[2 * d] * step, pz = sz + (c >> 1) + (int) RING_Z[2 * d] * step;
            int cx = Math.floorDiv(px, WATER_SAMPLES), cz = Math.floorDiv(pz, WATER_SAMPLES), k = Math.floorMod(pz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(px, WATER_SAMPLES);
            if (survey(cx, cz).kind[k] == DRY_LAND) continue;
            Reaches reaches = reachLevels(cx, cz);
            int at = count++;
            // What the next cell judged not drowned comes last: its level tells nothing of this one.
            double far = (reaches.drowned[k >> 6] >>> (k & 63) & 1) != 0 ? Math.abs(reaches.samples[k] - level) : Double.POSITIVE_INFINITY;
            for (; at > 0 && off[at - 1] > far; at--) { off[at] = off[at - 1]; xs[at] = xs[at - 1]; zs[at] = zs[at - 1]; }
            off[at] = far;
            xs[at] = px * spacing + spacing / 2;
            zs[at] = pz * spacing + spacing / 2;
            break;
        }
        double other = Double.POSITIVE_INFINITY;
        for (int k = 0; k < count && off[k] <= other; k++) {
            int wx = xs[k], wz = zs[k];
            // Far off only where the sea is near, as in farLagoon.
            if (k == 0 && voxel > LAKE_VOXEL) {
                Boolean near = level > LAGOON_OVER || level < -LAGOON_UNDER ? Boolean.FALSE : unlessRefused(() -> seaNear(wx, wz, SEA_ABOUT));
                if (near == null || !near) return false;
            }
            LakeLevels.Answer lake = foundLake(wx, wz, 1);
            // A sample of the coarser cover may have its middle on land: its water is then within half a sample, all of which four voxels hold.
            for (int q = 0; q < 4 && lake.why() == LakeLevels.Why.NOT_WATER; q++) lake = foundLake(wx + ((q & 1) * 2 - 1) * LAKE_VOXEL / 2, wz + ((q >> 1) * 2 - 1) * LAKE_VOXEL / 2, LAKE_VOXEL);
            if (lake.unmeasured()) return true;
            if (lake.why() != LakeLevels.Why.NOT_WATER) other = off[k];
        }
        return false;
    }

    /** Whether the water right beside a land column, where {@link #shore} looks for it, is such a lagoon. */
    private boolean besideLagoon(CoverMemo memo, int x, int z, int voxel) {
        if (lakeLevels == null || voxel > LAKE_VOXEL || quick()) return false;
        for (int step = 1; step <= 4; step++) for (int k = 0; k < 8; k++) {
            double r = step == 3 ? Math.max(3, voxel) : Math.max(8, 2.5 * voxel);
            if (step > 2 && (k & 1) != 0) continue;
            int sx = step <= 2 ? x + BESIDE_X[k] * step * voxel : Mth.floor(x + RING_X[k] * r), sz = step <= 2 ? z + BESIDE_Z[k] * step * voxel : Mth.floor(z + RING_Z[k] * r);
            if (lakeLevel(memo, sx, sz, voxel) == SEA && foundLake(sx, sz, voxel).unmeasured()) return true;
        }
        return false;
    }

    /** Exact support results, including dry answers, private to this generator and thread's CoverMemo. */
    private static final class DrownedMemo {
        final long[] keys = new long[256];
        final double[] levels = new double[256];
        final boolean[] valid = new boolean[256], submerged = new boolean[256];
        final boolean[] under = new boolean[1];
    }

    private double drownedLevel(DrownedMemo memo, int x, int z) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        int sx = Mth.floor(x / spacing - 0.5), sz = Mth.floor(z / spacing - 0.5);
        long key = (long) sx << 32 | sz & 0xFFFFFFFFL;
        int slot = (int) (it.unimi.dsi.fastutil.HashCommon.mix(key) & 255);
        if (memo.valid[slot] && memo.keys[slot] == key) {
            memo.under[0] = memo.submerged[slot];
            return memo.levels[slot];
        }
        // Early dry returns do not write under; keep the fresh-array behavior of the uncached caller.
        memo.under[0] = false;
        double level = drownedSupport(sx, sz, memo.under);
        // Publish only after every source query and the full calculation have succeeded.
        memo.levels[slot] = level;
        memo.submerged[slot] = memo.under[0];
        memo.keys[slot] = key;
        memo.valid[slot] = true;
        return level;
    }

    private double drownedSupport(int sx, int sz, boolean[] under) {
        if (!mayDrown(Math.floorDiv(sx, WATER_SAMPLES), Math.floorDiv(sz, WATER_SAMPLES))) return Double.NaN;
        if (FAST_DROWNED && !mayBeDrowned(sx, sz)) return Double.NaN;
        if (reachLevels(Math.floorDiv(sx, WATER_SAMPLES), Math.floorDiv(sz, WATER_SAMPLES)).drownedLand == null) return Double.NaN;
        float[] found = new float[4], heights = new float[4];
        for (int c = 0; c < 4; c++) {
            int nx = sx + (c & 1), nz = sz + (c >> 1), n = Math.floorMod(nz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(nx, WATER_SAMPLES);
            Reaches near = reachLevels(Math.floorDiv(nx, WATER_SAMPLES), Math.floorDiv(nz, WATER_SAMPLES));
            Survey survey = survey(Math.floorDiv(nx, WATER_SAMPLES), Math.floorDiv(nz, WATER_SAMPLES));
            heights[c] = survey.kind[n] == DRY_LAND ? survey.metres[n] : Float.NaN;
            found[c] = (near.drowned[n >> 6] >>> (n & 63) & 1) != 0 ? near.samples[n] : near.drownedLand != null ? near.drownedLand[n] : Float.NaN;
        }
        return drownedAround(found, heights, under);
    }

    /**
     * The drowned level round a column from the four samples about it, or NaN where none of them is
     * drowned: {@code found} is each sample's drowned water or drowned land level or NaN, and
     * {@code heights} its dry ground or NaN. {@code under[0]} is set when the column lies under the
     * water: all four are drowned, or the rest are dry land above the level. The level is returned
     * as it is, whichever side of the sea's level it lies: told apart from a shore by its sign, the
     * Dead Sea's level, 400 m under the sea's, read as the sea's own, and its shores stood in
     * pillars of water 400 blocks high.
     */
    static double drownedAround(float[] found, float[] heights, boolean[] under) {
        int wet = 0, banks = 0;
        double level = Double.NaN;
        for (int c = 0; c < 4; c++) {
            if (Float.isNaN(found[c])) continue;
            wet++;
            level = Double.isNaN(level) ? found[c] : Math.max(level, found[c]);
        }
        under[0] = false;
        if (wet == 0) return Double.NaN;
        // Between drowned water and land above its level, a column under the level is the reservoir's shore.
        for (int c = 0; c < 4; c++) if (!Float.isNaN(heights[c]) && heights[c] >= level) banks++;
        under[0] = wet == 4 || wet + banks == 4;
        return level;
    }

    /**
     * Columns ask a cell's reaches for drowned water only where one of the four samples round them could be
     * drowned water or drowned land ({@link #mayBeDrowned}); {@code false} asks them for every column of a cell
     * that {@link #mayDrown}, for comparisons. Same output either way.
     */
    private static final boolean FAST_DROWNED = !"false".equals(System.getProperty("earthplatform.far.fastDrowned"));

    /**
     * Whether one of the four samples from this one on could be drowned water or drowned land, read from the
     * land cover alone: drowned water is water it maps, and drowned land is land it maps with such water within
     * {@value #ENCLOSED} samples two of its four ways, past land only ({@link #drownedLand}). Most columns of a
     * cell that may drown lie away from its water, and for those the coarsest far levels surveyed the 49 cells
     * of its reach window, which cost them more than all the rest of their work.
     */
    private boolean mayBeDrowned(int sx, int sz) {
        // The samples looked at span two cells each way at most.
        int bx = Math.floorDiv(sx - ENCLOSED, WATER_SAMPLES), bz = Math.floorDiv(sz - ENCLOSED, WATER_SAMPLES);
        long[][] masks = new long[4][];
        for (int c = 0; c < 4; c++) {
            int nx = sx + (c & 1), nz = sz + (c >> 1);
            byte kind = coverKind(masks, bx, bz, nx, nz);
            if (kind == WET) return true;
            if (kind == OPEN) continue;
            int ways = 0;
            for (int d = 0; d < 4 && ways < 2; d++) {
                for (int step = 1; step <= ENCLOSED; step++) {
                    byte along = coverKind(masks, bx, bz, nx + (int) RING_X[2 * d] * step, nz + (int) RING_Z[2 * d] * step);
                    if (along == WET) { ways++; break; }
                    if (along == OPEN) break;
                }
            }
            if (ways >= 2) return true;
        }
        return false;
    }

    /** A sample's kind as {@link #survey} has it from the land cover alone: water as {@link #WET}, no data as {@link #OPEN}, or {@link #DRY_LAND}. */
    private byte coverKind(long[][] masks, int bx, int bz, int sx, int sz) {
        int cx = Math.floorDiv(sx, WATER_SAMPLES), cz = Math.floorDiv(sz, WATER_SAMPLES), m = (cz - bz) * 2 + cx - bx;
        long[] mask = masks[m];
        if (mask == null) mask = masks[m] = coverWater(cx, cz);
        int k = Math.floorMod(sz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx, WATER_SAMPLES);
        if ((mask[k >> 6] >>> (k & 63) & 1) != 0) return WET;
        return (mask[NO_SEA.length + (k >> 6)] >>> (k & 63) & 1) != 0 ? OPEN : DRY_LAND;
    }

    /** {@link #mayDrown} by cell, and each cell's samples that the land cover maps as water. */
    final HydroCache<Boolean> mayDrown = new HydroCache<>(1 << 15, age);
    final HydroCache<long[]> coverWater = new HydroCache<>(1 << 15, age);

    /**
     * False when a cell's reach window can hold no drowned ground, read from the land cover alone:
     * drowned water starts from a sample with water all round it, and a sample is water only where
     * the land cover maps it so. Most of the land has no such water within a window, and its far
     * terrain then skips surveying the elevation of 49 cells, which cost the coarsest far levels
     * more than all the rest of their work.
     */
    private boolean mayDrown(int cx, int cz) {
        long key = arrivalKey(cx, cz, floorArrivals());
        Boolean known = mayDrown.get(key);
        if (known != null) return known;
        int made = age();
        int span = (2 * REACH + 1) * WATER_SAMPLES;
        boolean[] wet = new boolean[span * span];
        boolean any = false;
        for (int wj = 0; wj <= 2 * REACH; wj++) for (int wi = 0; wi <= 2 * REACH; wi++) {
            long[] mask = coverWater(cx - REACH + wi, cz - REACH + wj);
            for (int k = 0; k < WATER_SAMPLES * WATER_SAMPLES; k++) {
                if ((mask[k >> 6] >>> (k & 63) & 1) == 0) continue;
                wet[(wj * WATER_SAMPLES + k / WATER_SAMPLES) * span + wi * WATER_SAMPLES + k % WATER_SAMPLES] = true;
                any = true;
            }
        }
        boolean found = false;
        for (int j = 1; any && !found && j < span - 1; j++) for (int i = 1; i < span - 1 && !found; i++) {
            found = true;
            for (int dj = -1; dj <= 1 && found; dj++) for (int di = -1; di <= 1; di++) if (!wet[(j + dj) * span + i + di]) { found = false; break; }
        }
        mayDrown.put(key, found, made);
        return found;
    }

    /**
     * True when the land cover maps none of a cell's samples as water, so its survey holds no lake,
     * river or raised sea: {@link #waterCell} then has no samples and no sea.
     */
    private boolean dry(int cx, int cz) {
        long[] mask = coverWater(cx, cz);
        for (int w = 0; w < NO_SEA.length; w++) if (mask[w] != 0) return false;
        return true;
    }

    /** Whether the land cover has no data at a sample of a cell, which its survey reads as the open sea. */
    private boolean open(int cx, int cz, int k) { return (coverWater(cx, cz)[NO_SEA.length + (k >> 6)] >>> (k & 63) & 1) != 0; }

    /** A cell's samples that are the sea ({@link WaterCell#sea}); a {@link #dry} cell has none, known without surveying it. */
    private long[] seaOf(int cx, int cz) { return dry(cx, cz) ? NO_SEA : waterCell(cx, cz).sea; }

    /** Whether {@link #coverWater} ever lacked a refused file, so that it is worth asking what came of it. */
    private volatile boolean waterLacked;

    /**
     * Which of a cell's samples the land cover maps as water, then which it has no data for (the
     * open sea), as {@link #survey} reads it: {@link #NO_SEA}'s length of words each.
     */
    private long[] coverWater(int cx, int cz) {
        long key = arrivalKey(cx, cz, floorArrivals());
        long[] known = coverWater.get(key);
        if (known != null) return known;
        // Worlds with docks alone hear of a file by this count, as the other is always 0 there.
        int made = age(), arrivals = mapArrivals.getAsInt();
        int words = WATER_SAMPLES * WATER_SAMPLES / 64;
        long asked = Long.MIN_VALUE;
        boolean lacking = false;
        long[] mask = new long[2 * words];
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        for (int j = 0; j < WATER_SAMPLES; j++) for (int i = 0; i < WATER_SAMPLES; i++) {
            GeoPoint point = grid.tryGeographic(cx * (double) WATER_CELL + (i + 0.5) * spacing, cz * (double) WATER_CELL + (j + 0.5) * spacing);
            int k = j * WATER_SAMPLES + i, code = point == null ? WorldCoverSource.NO_DATA : cover.code(point.latitude(), point.longitude(), WATER_OVERVIEW);
            if (code == WorldCoverSource.WATER) mask[k >> 6] |= 1L << (k & 63);
            else if (code == WorldCoverSource.NO_DATA) {
                mask[words + (k >> 6)] |= 1L << (k & 63);
                if (seaFloor == null && docks == null && lakeLevels == null || lacking || point == null || asked == (asked = coverFile(point))) continue;
                lacking = refused(point.latitude(), point.longitude());
            }
        }
        // A word more says that some of it is unknown only for now, or was when it was read: the file may have come before it was asked about.
        if (lacking || asked != Long.MIN_VALUE && mapArrivals.getAsInt() != arrivals) {
            mask = Arrays.copyOf(mask, mask.length + 1);
            waterLacked = true;
        }
        coverWater.put(key, mask, made);
        return mask;
    }

    /**
     * Whether water joined to drowned water meets its dry land at about the drowned level, as an
     * arm backed up a side valley does, rather than far below it, as a river below a dam does.
     */
    private static boolean drownedShores(int span, float[] ground, int i, int j, float level, ShoreHeight shore) {
        double sum = 0;
        int count = 0;
        for (int d = 0; d < 8; d += 2) {
            int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d];
            if (ni < 0 || nj < 0 || ni >= span || nj >= span || Float.isNaN(ground[nj * span + ni])) continue;
            sum += shore.at(i, j, ni, nj);
            count++;
        }
        return count == 0 || sum / count >= level - 2 * DROWNED_SHORE;
    }

    /**
     * Surveyed height, in metres, where the land cover's shore lies between a water sample and the
     * dry sample beside it in a reach window around a cell: found by halving the gap four times.
     */
    private double shoreHeight(int cx, int cz, int wi, int wj, int di, int dj) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES, ox = (cx - REACH) * (double) WATER_CELL, oz = (cz - REACH) * (double) WATER_CELL;
        double wet = 0, dry = 1, x0 = ox + (wi + 0.5) * spacing, z0 = oz + (wj + 0.5) * spacing, dx = (di - wi) * spacing, dz = (dj - wj) * spacing;
        for (int step = 0; step < 4; step++) {
            double t = (wet + dry) / 2;
            GeoPoint point = grid.tryGeographic(x0 + dx * t, z0 + dz * t);
            if (point == null || cover.code(point.latitude(), point.longitude(), WATER_OVERVIEW) == WorldCoverSource.WATER) wet = t; else dry = t;
        }
        double t = (wet + dry) / 2;
        // The tiles as they are, as the survey reads them.
        return levels.metres(x0 + dx * t, z0 + dz * t);
    }

    /**
     * The water levels of a cell's reaches, in metres, lowest first: for each reach, the lowest
     * quarter of the surveyed heights of the water joined to it through wide water, within
     * {@value #REACH} cells. A big river's or lake's survey wanders metres up and down from one
     * cell to the next, as over the Rio Negro; taken cell by cell, its level climbed and fell a
     * block every few hundred blocks, in rings of steps across the water. Over the reach it is one
     * level. Water joined only through narrow water, as a creek or a canal, keeps its own level,
     * and so does water past a drop of more than {@value #DROP} metres between neighbouring
     * samples, as at a dam or falls. A cell's own samples join the water next to them however
     * narrow they are, so a sliver of a river at a cell's edge, which reads the banks blurred into
     * it, takes the river's level; but not across such a drop, so a cell holding a river above
     * and below its falls, as at Victoria Falls, has a level for each.
     *
     * <p>Wide water whose survey falls away under it again and again, at least
     * {@value #DROWNED_CROSSINGS} drops of more than {@value #DROP} metres between samples with
     * water all round them, is drowned ground: a reservoir filled after the survey, as the Three
     * Gorges', whose elevation is the valley before the dam. A real falls or dam is one drop, with
     * level water either side. Taken drop by drop, the reservoir stood in dozens of levels up the
     * old valley's slopes, in tiers of stone shelves and sheer walls. It is one reach, at its
     * shores' level: the middle of the heights where its water meets dry land, half a sample
     * either side of the shore.
     */
    Reaches reachLevels(int cx, int cz) {
        long key = arrivalKey(cx, cz, floorArrivals());
        Reaches known = reaches.get(key);
        if (known != null) return known;
        int made = age();
        return singleFlight(reachesInFlight, flight(key, made), () -> {
            Reaches cached = reaches.get(key);
            if (cached != null) return cached;
            Reaches found = computeReachLevels(cx, cz);
            reaches.put(key, found, made);
            return found;
        });
    }

    private Reaches computeReachLevels(int cx, int cz) {
        int span = (2 * REACH + 1) * WATER_SAMPLES, first = REACH * WATER_SAMPLES, last = first + WATER_SAMPLES;
        float[] water = new float[span * span], ground = new float[span * span];
        boolean[] seaAt = new boolean[span * span], iceAt = new boolean[span * span];
        boolean anyIce = false;
        long[] mountainside = NO_SEA;
        // Cells the land cover maps no water in hold no water samples and no sea's, so only their ground is
        // wanted from their surveys, and only for drowned ground: they are surveyed when some is found.
        boolean[] dryCells = new boolean[(2 * REACH + 1) * (2 * REACH + 1)];
        for (int wj = 0; wj <= 2 * REACH; wj++) for (int wi = 0; wi <= 2 * REACH; wi++) {
            if (dry(cx - REACH + wi, cz - REACH + wj)) {
                dryCells[wj * (2 * REACH + 1) + wi] = true;
                if (!anyIce && icyCell(cx - REACH + wi, cz - REACH + wj)) anyIce = true;
                long[] mask = FAST_REACH ? coverWater(cx - REACH + wi, cz - REACH + wj) : null;
                for (int k = 0; k < WATER_SAMPLES * WATER_SAMPLES; k++) {
                    int at = (wj * WATER_SAMPLES + k / WATER_SAMPLES) * span + wi * WATER_SAMPLES + k % WATER_SAMPLES;
                    water[at] = ground[at] = Float.NaN;
                    seaAt[at] = mask != null ? (mask[NO_SEA.length + (k >> 6)] >>> (k & 63) & 1) != 0 : open(cx - REACH + wi, cz - REACH + wj, k);
                }
                continue;
            }
            Survey survey = survey(cx - REACH + wi, cz - REACH + wj);
            WaterCell waterCell = waterCell(cx - REACH + wi, cz - REACH + wj);
            long[] sea = waterCell.sea, slope = waterCell.slope;
            boolean cellIce = survey.ice != NO_SEA;
            anyIce |= cellIce;
            for (int k = 0; k < survey.metres.length; k++) {
                boolean raisedSea = (sea[k >> 6] >>> (k & 63) & 1) != 0 && survey.metres[k] > SEA_METRES;
                int at = (wj * WATER_SAMPLES + k / WATER_SAMPLES) * span + wi * WATER_SAMPLES + k % WATER_SAMPLES;
                water[at] = (survey.kind[k] == WET || survey.kind[k] == FLAT) && !raisedSea ? survey.metres[k] : Float.NaN;
                if (slope != NO_SEA && (slope[k >> 6] >>> (k & 63) & 1) != 0) {
                    water[at] = Float.NaN;
                    if (wi == REACH && wj == REACH) {
                        if (mountainside == NO_SEA) mountainside = new long[NO_SEA.length];
                        mountainside[k >> 6] |= 1L << (k & 63);
                    }
                }
                ground[at] = survey.kind[k] == DRY_LAND ? survey.metres[k] : Float.NaN;
                seaAt[at] = survey.kind[k] == OPEN || (sea[k >> 6] >>> (k & 63) & 1) != 0;
                if (cellIce) iceAt[at] = (survey.ice[k >> 6] >>> (k & 63) & 1) != 0;
            }
        }
        it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue = FAST_REACH ? new Flood(span * span) : new it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue();
        boolean[] grounded = {false};
        Runnable dryGround = () -> {
            if (grounded[0]) return;
            grounded[0] = true;
            for (int wj = 0; wj <= 2 * REACH; wj++) for (int wi = 0; wi <= 2 * REACH; wi++) {
                if (!dryCells[wj * (2 * REACH + 1) + wi]) continue;
                Survey survey = survey(cx - REACH + wi, cz - REACH + wj);
                boolean cellIce = survey.ice != NO_SEA;
                for (int k = 0; k < survey.metres.length; k++) {
                    int at = (wj * WATER_SAMPLES + k / WATER_SAMPLES) * span + wi * WATER_SAMPLES + k % WATER_SAMPLES;
                    ground[at] = survey.kind[k] == DRY_LAND ? survey.metres[k] : Float.NaN;
                    if (cellIce) iceAt[at] = (survey.ice[k >> 6] >>> (k & 63) & 1) != 0;
                }
            }
        };
        double spacingMetres = ((double) WATER_CELL / WATER_SAMPLES)
                * grid.groundMetresPerBlock((cx + 0.5) * WATER_CELL, (cz + 0.5) * WATER_CELL);
        SteppedWater stepped = drownedGround(cx, cz, span, water, ground, iceAt, dryGround, seaAt, queue, spacingMetres);
        float[] sunk = stepped.sunk(), glacial = stepped.glacial();
        boolean[] shadow = stepped.shadow();
        float[] falls = stepped.fallsComputed() ? stepped.falls() : fallingWater(span, water, sunk, glacial, shadow, seaAt, queue, spacingMetres);
        boolean[] reached = new boolean[span * span];
        double[] heights = new double[span * span];
        it.unimi.dsi.fastutil.doubles.DoubleArrayList levels = new it.unimi.dsi.fastutil.doubles.DoubleArrayList();
        it.unimi.dsi.fastutil.booleans.BooleanArrayList drownedLevels = new it.unimi.dsi.fastutil.booleans.BooleanArrayList();
        float[] samples = new float[WATER_SAMPLES * WATER_SAMPLES];
        long[] drowned = new long[NO_SEA.length], falling = new long[NO_SEA.length], glacialBits = NO_SEA, shadowBits = NO_SEA;
        java.util.Arrays.fill(samples, Float.NaN);
        it.unimi.dsi.fastutil.ints.IntArrayList members = new it.unimi.dsi.fastutil.ints.IntArrayList();
        it.unimi.dsi.fastutil.ints.IntArrayList visited = anyIce ? new it.unimi.dsi.fastutil.ints.IntArrayList() : null;
        // With FAST_REACH one set of marks serves every flood, cleared again from the list of what each one marked.
        boolean[] marks = FAST_REACH ? new boolean[span * span] : null;
        it.unimi.dsi.fastutil.ints.IntArrayList marked = FAST_REACH ? new it.unimi.dsi.fastutil.ints.IntArrayList() : null;
        for (int sj = first; sj < last; sj++) for (int si = first; si < last; si++) {
            int start = sj * span + si, k = (sj - first) * WATER_SAMPLES + si - first;
            if (shadow != null && shadow[start] || mountainside != NO_SEA && (mountainside[k >> 6] >>> (k & 63) & 1) != 0) {
                if (shadowBits == NO_SEA) shadowBits = new long[NO_SEA.length];
                shadowBits[k >> 6] |= 1L << (k & 63);
                continue;
            }
            if (sunk != null && !Float.isNaN(sunk[start])) {
                samples[k] = sunk[start];
                drowned[k >> 6] |= 1L << (k & 63);
                if (!levels.contains(sunk[start])) { levels.add(sunk[start]); drownedLevels.add(true); }
                continue;
            }
            if (glacial != null && !Float.isNaN(glacial[start])) {
                samples[k] = glacial[start];
                if (glacialBits == NO_SEA) glacialBits = new long[NO_SEA.length];
                glacialBits[k >> 6] |= 1L << (k & 63);
                if (!levels.contains(glacial[start])) { levels.add(glacial[start]); drownedLevels.add(false); }
                continue;
            }
            if (falls != null && !Float.isNaN(falls[start])) {
                samples[k] = falls[start];
                falling[k >> 6] |= 1L << (k & 63);
                if (!levels.contains(falls[start])) { levels.add(falls[start]); drownedLevels.add(false); }
                continue;
            }
            if (reached[start] || Float.isNaN(water[start])) continue;
            // Each reach floods from a sample of the cell's own that no other reach has reached.
            boolean[] joined = marks != null ? marks : new boolean[span * span];
            if (marked != null) {
                for (int m = 0; m < marked.size(); m++) joined[marked.getInt(m)] = false;
                marked.clear();
                marked.add(start);
            }
            joined[start] = true;
            queue.enqueue(start);
            int count = 0, own = 0;
            boolean hasWide = false;
            members.clear();
            if (visited != null) visited.clear();
            while (!queue.isEmpty()) {
                int at = queue.dequeueInt(), i = at % span, j = at / span;
                heights[count++] = water[at];
                if (visited != null) visited.add(at);
                boolean inside = i >= first && i < last && j >= first && j < last;
                if (inside && !reached[at]) { reached[at] = true; own++; members.add((j - first) * WATER_SAMPLES + i - first); }
                boolean wide = wideWater(water, span, i, j);
                hasWide |= wide;
                if (!inside && !wide) continue;
                for (int d = 0; d < 8; d += 2) {
                    int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d], n = nj * span + ni;
                    if (ni < 0 || nj < 0 || ni >= span || nj >= span || joined[n] || Float.isNaN(water[n])) continue;
                    if (Math.abs(water[n] - water[at]) > DROP || sunk != null && !Float.isNaN(sunk[n]) || glacial != null && !Float.isNaN(glacial[n]) || falls != null && !Float.isNaN(falls[n]) || shadow != null && shadow[n]) continue;
                    joined[n] = true;
                    if (marked != null) marked.add(n);
                    queue.enqueue(n);
                }
            }
            if (own < REACH_SAMPLES || count < 4) continue;
            java.util.Arrays.sort(heights, 0, count);
            double reachLevel = heights[count / 4];
            levels.add(reachLevel);
            drownedLevels.add(false);
            for (int m = 0; m < members.size(); m++) samples[members.getInt(m)] = (float) reachLevel;
            // A wide proglacial lake whose older survey slopes more than DROP metres up into SNOW_AND_ICE keeps its
            // lake level rather than climbing the retreated glacier humps in lakeSurface() or turning to dry spires.
            if (visited != null && hasWide && heights[count - 1] - reachLevel > DROP) {
                dryGround.run();
                boolean slopingShadow = false;
                if (hydrologyV2) {
                    int evaluated = 0, flat = 0;
                    for (int m = 0; m < visited.size(); m++) {
                        double ws = waterSlope(water, span, visited.getInt(m), spacingMetres);
                        if (Double.isNaN(ws)) continue;
                        evaluated++;
                        if (ws <= SHADOW_GLACIAL_FLAT_GRAD) flat++;
                    }
                    slopingShadow = isSlopingShadowBody(evaluated, flat, heights[count - 1] - heights[0]);
                }
                if (!slopingShadow) {
                    boolean touchesElevatedIce = false;
                    for (int m = 0; m < visited.size() && !touchesElevatedIce; m++) {
                        int at = visited.getInt(m);
                        if (water[at] <= reachLevel + DROP) continue;
                        int i = at % span, j = at / span;
                        for (int d = 0; d < 8; d += 2) {
                            int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d];
                            if (ni >= 0 && nj >= 0 && ni < span && nj < span && iceAt[nj * span + ni]) { touchesElevatedIce = true; break; }
                        }
                    }
                    if (touchesElevatedIce) {
                        if (glacialBits == NO_SEA) glacialBits = new long[NO_SEA.length];
                        for (int m = 0; m < members.size(); m++) {
                            int mk = members.getInt(m);
                            glacialBits[mk >> 6] |= 1L << (mk & 63);
                        }
                    }
                }
            }
        }
        Integer[] order = new Integer[levels.size()];
        for (int k = 0; k < order.length; k++) order[k] = k;
        java.util.Arrays.sort(order, (p, q) -> Double.compare(levels.getDouble(p), levels.getDouble(q)));
        double[] sorted;
        boolean[] sunkSorted;
        if (hydrologyV2 && order.length == 0 && shadowBits != NO_SEA) {
            sorted = new double[0];
            sunkSorted = new boolean[0];
        } else {
            sorted = new double[Math.max(1, order.length)];
            sunkSorted = new boolean[sorted.length];
            if (order.length == 0) sorted[0] = dry(cx, cz) ? 0 : waterCell(cx, cz).level;
            for (int k = 0; k < order.length; k++) { sorted[k] = levels.getDouble(order[k]); sunkSorted[k] = drownedLevels.getBoolean(order[k]); }
        }
        return new Reaches(sorted, sunkSorted, samples, drowned, falling, glacialBits, shadowBits, sunk == null ? null : drownedLand(span, first, ground, sunk));
    }

    /** Whether a water sample has water all round it, so it is no river's or creek's narrow water. */
    private static boolean wideWater(float[] water, int span, int i, int j) {
        if (i == 0 || j == 0 || i == span - 1 || j == span - 1) return false;
        for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) if (Float.isNaN(water[(j + dj) * span + i + di])) return false;
        return true;
    }

    /**
     * A water cell's samples as surveyed: each one's height, and whether it is land, open sea,
     * water on real ground, or water on {@link #coarse} ground or at sea level, which may be the
     * sea; the range of the cell's ground (middle 80%); whether some of it is open only because a file was refused; and the
     * {@link #floorArrivals} it was asked for at.
     */
    private record Survey(float[] metres, byte[] kind, double relief, long[] ice, boolean lacking, int asOf) {
        Survey(float[] metres, byte[] kind, double relief, long[] ice) { this(metres, kind, relief, ice, false, 0); }
    }
    private static final byte DRY_LAND = 0, WET = 1, FLAT = 2, OPEN = 3;
    /**
     * Surveys kept for neighbouring cells' floods and the far levels' water: the coarsest levels
     * reach some 35,000 cells round a player, and with only a few thousand kept each was surveyed
     * again and again from elevation tiles reloaded for it. Each is about 1.5 kB.
     */
    private final HydroCache<Survey> surveys = new HydroCache<>(1 << 14, age);
    private final ConcurrentHashMap<Long, CompletableFuture<Survey>> surveyInFlight = new ConcurrentHashMap<>();
    /** Heights a water sample may read and still lie at sea level. */
    private static final double SEA_METRES = 0.5;

    private Survey survey(int cx, int cz) {
        int asOf = floorArrivals();
        long key = arrivalKey(cx, cz, asOf);
        Survey known = surveys.get(key);
        if (known != null) return known;
        int made = age();
        return RotatingCache.singleFlight(surveyInFlight, flight(key, made), () -> {
            Survey again = surveys.get(key);
            if (again != null) return again;
            // The tiles as they are: cubes and every far level share a survey, and far water reaches kilometres of
            // them, where working out the ground under towns cost more than the rest of the far terrain. Wide water
            // reads the same either way; each column's own ground still caps the level.
            GlobalElevation dem = levels;
            float[] metres = new float[WATER_SAMPLES * WATER_SAMPLES];
            double[] ground = new double[metres.length];
            byte[] kind = new byte[metres.length];
            long asked = Long.MIN_VALUE;
            boolean lacking = false;
            long[] ice = NO_SEA;
            double spacing = (double) WATER_CELL / WATER_SAMPLES;
            for (int j = 0; j < WATER_SAMPLES; j++) for (int i = 0; i < WATER_SAMPLES; i++) {
                double x = cx * (double) WATER_CELL + (i + 0.5) * spacing, z = cz * (double) WATER_CELL + (j + 0.5) * spacing;
                double m = dem.metres(x, z);
                int k = j * WATER_SAMPLES + i;
                metres[k] = (float) m;
                ground[k] = m;
                GeoPoint point = grid.tryGeographic(x, z);
                int code = point == null ? WorldCoverSource.NO_DATA : cover.code(point.latitude(), point.longitude(), WATER_OVERVIEW);
                kind[k] = code == WorldCoverSource.NO_DATA ? OPEN : code != WorldCoverSource.WATER ? DRY_LAND
                        : m <= SEA_METRES || coarse(dem, x, z, m, 48) ? FLAT : WET;
                if (code == WorldCoverSource.NO_DATA && seaFloor != null && !lacking && point != null && asked != (asked = coverFile(point)))
                    lacking = refused(point.latitude(), point.longitude());
                if (code == WorldCoverSource.SNOW_AND_ICE) {
                    if (ice == NO_SEA) ice = new long[NO_SEA.length];
                    ice[k >> 6] |= 1L << (k & 63);
                }
            }
            if (asked != Long.MIN_VALUE && floorArrivals() != asOf) lacking = true;
            java.util.Arrays.sort(ground);
            Survey survey = new Survey(metres, kind, ground[ground.length * 9 / 10] - ground[ground.length / 10], ice, lacking, asOf);
            surveys.put(key, survey, made);
            return survey;
        });
    }

    /** Most blocks a pond or creek beside the sea may stand above or below it and still be the sea's own; and how far, in blocks, it may lie from the sea. */
    static final int TIDAL = 6, TIDAL_REACH = 256;

    /** Blocks round a column at which {@link #townHarbour} reads the shore, and how many points it reads. */
    private static final int HARBOUR_RING = 192, HARBOUR_POINTS = 16;

    /**
     * Whether water lies in a town's harbour: most of the land {@value #HARBOUR_RING} blocks round
     * it is built up. Over a harbour among towers the surface models read the piers, the moored
     * boats and the towers' shadows on the water, and Sydney's Cockle Bay, joined to the open sea
     * through Darling Harbour, read four to eleven metres up: it stood as a lake four blocks over
     * the sea, which the sea cliff's coves broke into a speckle of sea and lake a few blocks apart.
     * Water there that joins the open sea within a tide's height of it is the sea.
     */
    private boolean townHarbour(int x, int z) {
        int land = 0, built = 0;
        for (int k = 0; k < HARBOUR_POINTS; k++) {
            double angle = 2 * Math.PI * k / HARBOUR_POINTS;
            GeoPoint at = grid.tryGeographic(x + 0.5 + Math.cos(angle) * HARBOUR_RING, z + 0.5 + Math.sin(angle) * HARBOUR_RING);
            if (at == null) continue;
            int code = cover.code(at.latitude(), at.longitude(), 0);
            if (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA) continue;
            land++;
            if (code == WorldCoverSource.BUILT_UP) built++;
        }
        return land >= HARBOUR_POINTS / 4 && built * 5 >= land * 3;
    }

    /** Whether the sea lies within {@value #TIDAL_REACH} blocks of a column, by the water samples' survey. */
    private boolean besideSea(int x, int z) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        for (int r = 0; r <= TIDAL_REACH; r += TIDAL_REACH / 2) for (int d = 0; d < 8; d++) {
            int sx = Mth.floor((x + RING_X[d] * r) / spacing), sz = Mth.floor((z + RING_Z[d] * r) / spacing);
            int cx = Math.floorDiv(sx, WATER_SAMPLES), cz = Math.floorDiv(sz, WATER_SAMPLES), k = Math.floorMod(sz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx, WATER_SAMPLES);
            if (open(cx, cz, k) || (seaOf(cx, cz)[k >> 6] >>> (k & 63) & 1) != 0) return true;
            if (r == 0) break;
        }
        return false;
    }

    /** No samples of a cell are the sea. */
    private static final long[] NO_SEA = new long[WATER_SAMPLES * WATER_SAMPLES / 64];

    /**
     * Which of a cell's samples are the sea: water reached through water from the open sea or from
     * water at sea level that joins it, within the cell and the cells around it. Coarse ocean grids
     * fill lagoons and small islands' bays with the island's slopes carried out over the water, tens
     * of metres up, which otherwise stood as lakes in walled boxes above the sea beside them. The
     * flood crosses water on {@link #coarse} ground or at sea level, and water on any ground where it
     * is wide, as a lagoon is; a river mouth narrower than that is sea only where it meets the sea,
     * so the river still climbs inland. Land between samples, as a reef islet or a dam, stops it.
     * Within a cell or two of the sea, only cells holding raised water need it.
     */
    /**
     * Which of a cell's water samples lie on a mountainside rather than under water: samples of one
     * body of water on real ground that climbs more than a mountain's height with hardly a level
     * sample in it ({@link #isSlopingShadowBody}). The land cover maps a shadowed mountainside as
     * water, and where one ran down to a fjord the sea's flood took it for a lagoon on a coarse
     * survey and cut it down to sea level, in straight-walled bays a hundred blocks into the
     * mountain. Such samples are neither the sea nor a lake: they are a shadow, as a
     * {@link Reaches#shadow} sample is.
     */
    private long[] mountainsideSamples(int cx, int cz, Survey centre) {
        boolean any = false;
        for (int k = 0; k < centre.kind.length && !any; k++) any = centre.kind[k] == WET && centre.metres[k] > MOUNTAINS;
        if (!any) return NO_SEA;
        int span = 3 * WATER_SAMPLES;
        float[] wet = new float[span * span];
        for (int j = 0; j < 3; j++) for (int i = 0; i < 3; i++) {
            Survey survey = i == 1 && j == 1 ? centre : dry(cx + i - 1, cz + j - 1) ? null : survey(cx + i - 1, cz + j - 1);
            for (int k = 0; k < WATER_SAMPLES * WATER_SAMPLES; k++) {
                int at = (j * WATER_SAMPLES + k / WATER_SAMPLES) * span + i * WATER_SAMPLES + k % WATER_SAMPLES;
                wet[at] = survey != null && survey.kind[k] == WET ? survey.metres[k] : Float.NaN;
            }
        }
        double spacingMetres = ((double) WATER_CELL / WATER_SAMPLES) * grid.groundMetresPerBlock((cx + 0.5) * WATER_CELL, (cz + 0.5) * WATER_CELL);
        boolean[] steep = mountainsides(wet, span, spacingMetres);
        if (steep == null) return NO_SEA;
        long[] out = NO_SEA;
        for (int j = 0; j < WATER_SAMPLES; j++) for (int i = 0; i < WATER_SAMPLES; i++) {
            if (!steep[(j + WATER_SAMPLES) * span + i + WATER_SAMPLES]) continue;
            if (out == NO_SEA) out = new long[NO_SEA.length];
            int k = j * WATER_SAMPLES + i;
            out[k >> 6] |= 1L << (k & 63);
        }
        return out;
    }

    /**
     * The sloping samples of each body of water samples, joined four ways, that climbs more than
     * {@link #MOUNTAINS} metres and is a {@link #isSlopingShadowBody}; null where there is none.
     * A level pool joined to such a body keeps its samples.
     */
    @Nullable
    static boolean[] mountainsides(float[] wet, int span, double spacingMetres) {
        boolean[] seen = new boolean[span * span], steep = null;
        it.unimi.dsi.fastutil.ints.IntArrayList body = new it.unimi.dsi.fastutil.ints.IntArrayList();
        for (int start = 0; start < span * span; start++) {
            if (seen[start] || Float.isNaN(wet[start])) continue;
            body.clear();
            body.add(start);
            seen[start] = true;
            float low = wet[start], high = low;
            for (int m = 0; m < body.size(); m++) {
                int at = body.getInt(m), i = at % span, j = at / span;
                low = Math.min(low, wet[at]);
                high = Math.max(high, wet[at]);
                for (int d = 0; d < 8; d += 2) {
                    int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d], n = nj * span + ni;
                    if (ni < 0 || nj < 0 || ni >= span || nj >= span || seen[n] || Float.isNaN(wet[n])) continue;
                    seen[n] = true;
                    body.add(n);
                }
            }
            if (high - low <= MOUNTAINS) continue;
            int evaluated = 0, flat = 0;
            for (int m = 0; m < body.size(); m++) {
                double slope = waterSlope(wet, span, body.getInt(m), spacingMetres);
                if (Double.isNaN(slope)) continue;
                evaluated++;
                if (slope <= SHADOW_FLAT_GRAD) flat++;
            }
            if (!isSlopingShadowBody(evaluated, flat, high - low)) continue;
            if (steep == null) steep = new boolean[span * span];
            for (int m = 0; m < body.size(); m++) {
                double slope = waterSlope(wet, span, body.getInt(m), spacingMetres);
                if (!Double.isNaN(slope) && slope > SHADOW_FLAT_GRAD) steep[body.getInt(m)] = true;
            }
        }
        return steep;
    }

    private long[] seaSamples(int cx, int cz, Survey centre, long[] slope, int made) {
        boolean water = false;
        for (int k = 0; k < centre.kind.length && !water; k++) water = centre.kind[k] == WET || centre.kind[k] == FLAT;
        if (!water) return NO_SEA;
        int span = 3 * WATER_SAMPLES;
        Survey[] window = new Survey[9];
        // A neighbour the land cover maps no water in is land and open sea only, read from the cover alone.
        for (int j = 0; j < 3; j++) for (int i = 0; i < 3; i++) {
            window[j * 3 + i] = i == 1 && j == 1 ? centre : dry(cx + i - 1, cz + j - 1) ? coverKinds(cx + i - 1, cz + j - 1) : survey(cx + i - 1, cz + j - 1);
        }
        double spacing = (double) WATER_CELL / WATER_SAMPLES, ox = (cx - 1) * (double) WATER_CELL, oz = (cz - 1) * (double) WATER_CELL;
        byte[] kinds = new byte[span * span], state = new byte[span * span];
        it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue = new it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue();
        for (int j = 0; j < span; j++) for (int i = 0; i < span; i++) {
            Survey survey = window[j / WATER_SAMPLES * 3 + i / WATER_SAMPLES];
            int k = j % WATER_SAMPLES * WATER_SAMPLES + i % WATER_SAMPLES;
            byte kind = kinds[j * span + i] = survey.kind[k];
            if (kind == DRY_LAND) continue;
            // A mountainside the land cover maps as water is not the sea's to flood.
            if (kind == WET && hydrologyV2) {
                long[] steep = i / WATER_SAMPLES == 1 && j / WATER_SAMPLES == 1 ? slope : survey.metres == null ? NO_SEA : slopeOf(cx + i / WATER_SAMPLES - 1, cz + j / WATER_SAMPLES - 1, survey, made);
                if ((steep[k >> 6] >>> (k & 63) & 1) != 0) continue;
            }
            state[j * span + i] = 1;
            if (kind == OPEN || kind == FLAT && survey.metres[k] <= SEA_METRES
                    && joinsOpenSea(Mth.floor(ox + (i + 0.5) * spacing), Mth.floor(oz + (j + 0.5) * spacing))) {
                state[j * span + i] = 2;
                queue.enqueue(j * span + i);
            }
        }
        if (queue.isEmpty()) return NO_SEA;
        while (!queue.isEmpty()) {
            int at = queue.dequeueInt(), i = at % span, j = at / span;
            for (int d = 0; d < 8; d += 2) {
                int ni = i + (int) RING_X[d], nj = j + (int) RING_Z[d], n = nj * span + ni;
                if (ni < 0 || nj < 0 || ni >= span || nj >= span || state[n] != 1) continue;
                if (!waterBetween(ox + (i + 0.5) * spacing, oz + (j + 0.5) * spacing, ox + (ni + 0.5) * spacing, oz + (nj + 0.5) * spacing)) continue;
                state[n] = 2;
                if (kinds[n] != WET || wide(kinds, span, ni, nj)) queue.enqueue(n);
            }
        }
        long[] sea = new long[NO_SEA.length];
        boolean any = false;
        for (int j = 0; j < WATER_SAMPLES; j++) for (int i = 0; i < WATER_SAMPLES; i++) {
            if (state[(j + WATER_SAMPLES) * span + i + WATER_SAMPLES] != 2) continue;
            int k = j * WATER_SAMPLES + i;
            sea[k >> 6] |= 1L << (k & 63);
            any = true;
        }
        return any ? sea : NO_SEA;
    }

    /** Whether the water sample nearest a column is a mountainside's ({@link #mountainsideSamples}). */
    private boolean onMountainside(double x, double z) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        int sx = Mth.floor(x / spacing), sz = Mth.floor(z / spacing);
        int cx = Math.floorDiv(sx, WATER_SAMPLES), cz = Math.floorDiv(sz, WATER_SAMPLES);
        if (dry(cx, cz)) return false;
        long[] slope = waterCell(cx, cz).slope;
        if (slope == NO_SEA) return false;
        int k = Math.floorMod(sz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx, WATER_SAMPLES);
        return (slope[k >> 6] >>> (k & 63) & 1) != 0;
    }

    /** Blocks across the squares of a mountainside that are judged land or water as one ({@link #mountainsideLand}). */
    private static final int SLOPE_TILE = 4;
    final HydroCache<Boolean> slopeTiles = new HydroCache<>(1 << 16, age);

    /**
     * Whether a column on a mountainside's sample is land: a shadow reach's own test
     * ({@link #shouldStripShadowReach}), which keeps a traced stream and water beside level water.
     * That test walks the ground round a column, so cubes and the finest far level ask it once for
     * each square {@value #SLOPE_TILE} blocks across, at the point the next far level reads, and
     * coarser levels at their own columns. A traced stream is asked for at every column.
     */
    private boolean mountainsideLand(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        if (voxel >= SLOPE_TILE) return mountainsideLandAt(dem, memo, x, z, voxel);
        int tx = Math.floorDiv(x, SLOPE_TILE), tz = Math.floorDiv(z, SLOPE_TILE);
        long key = it.unimi.dsi.fastutil.HashCommon.mix(((long) tx << 32 | tz & 0xFFFFFFFFL) * 31 + voxel) ^ arrivalMark();
        Boolean known = slopeTiles.get(key);
        if (known == null) {
            long mark = lackMark();
            known = mountainsideLandAt(dem, memo, tx * SLOPE_TILE + SLOPE_TILE / 2, tz * SLOPE_TILE + SLOPE_TILE / 2, voxel);
            if (lackMark() == mark) slopeTiles.put(key, known, memo.made);
        }
        if (!known) return false;
        // A traced stream is narrower than the square: each column asks for its own.
        if (rivers != null && voxel <= RIVER_VOXEL) {
            GeoPoint point = warpedCoverPoint(x, z, voxel);
            if (point != null && rivers.drained(point.latitude(), point.longitude())) return false;
        }
        return true;
    }

    private boolean mountainsideLandAt(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        double[] sample = new double[3];
        dem.sample(x + 0.5, z + 0.5, sample);
        return shouldStripShadowReach(dem, memo, x, z, voxel, sample[0], sample[1]);
    }

    /** A cell's {@link #mountainsideSamples}, kept so the cells round it need not work them out again. */
    private long[] slopeOf(int cx, int cz, Survey survey, int made) {
        // By the survey's own count: a file may have come since, and this is of before.
        long key = arrivalKey(cx, cz, survey.asOf);
        long[] known = slopes.get(key);
        if (known == null) slopes.put(key, known = mountainsideSamples(cx, cz, survey), made);
        return known;
    }

    final HydroCache<long[]> slopes = new HydroCache<>(1 << 12, age);

    /** A {@link #dry} cell's kinds of sample, land or open sea, from the land cover alone; it has no heights. */
    private Survey coverKinds(int cx, int cz) {
        byte[] kind = new byte[WATER_SAMPLES * WATER_SAMPLES];
        for (int k = 0; k < kind.length; k++) kind[k] = open(cx, cz, k) ? OPEN : DRY_LAND;
        return new Survey(null, kind, Double.NaN, NO_SEA);
    }

    /** Whether a sample's water spans all eight samples around it, so it is no river or creek. */
    private static boolean wide(byte[] kinds, int span, int i, int j) {
        if (i == 0 || j == 0 || i == span - 1 || j == span - 1) return false;
        for (int d = 0; d < 8; d++) if (kinds[(j + Math.round((float) RING_Z[d])) * span + i + Math.round((float) RING_X[d])] == DRY_LAND) return false;
        return true;
    }

    /** Whether the land cover between two neighbouring water samples is all water, so no reef islet or dam parts them. */
    private boolean waterBetween(double x0, double z0, double x1, double z1) { return waterBetween(x0, z0, x1, z1, WATER_OVERVIEW); }

    private boolean waterBetween(double x0, double z0, double x1, double z1, int overview) {
        for (int step = 1; step < 4; step++) {
            GeoPoint point = grid.tryGeographic(x0 + (x1 - x0) * step / 4, z0 + (z1 - z0) * step / 4);
            if (point == null) continue;
            int code = cover.code(point.latitude(), point.longitude(), overview);
            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) return false;
        }
        return true;
    }

    /**
     * Whether a column's water joins one of the four water samples around it that is the sea
     * ({@link #seaSamples}), so a lake behind a beach beside a lagoon stays a lake.
     *
     * <p>The way to the sample is read in the coarse overview the samples are, and where that
     * finds land, again as finely as the column's own cover is read. The coarse overview draws the
     * coast up to a pixel off the fine one, so a strip of water along the shore, the fine cover's
     * sea, could find only land between it and the sea a few blocks off. Where the survey climbs
     * out of the sea a little offshore, as it does along steep coasts, that strip took a lake's
     * level up the survey's slope and stood as a shelf of water on the cliff top, pouring down the
     * cliff's face: on Morocco's Rif coast, a box of water thirty blocks high beside the sea.
     */
    boolean seaWaterAt(double x, double z, int voxel) { return seaWater(x, z, voxel); }

    private boolean seaWater(double x, double z, int voxel) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        int ix = Mth.floor(x / spacing - 0.5), iz = Mth.floor(z / spacing - 0.5), fine = -1;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) {
            int sx = ix + i, sz = iz + j;
            long[] sea = seaOf(Math.floorDiv(sx, WATER_SAMPLES), Math.floorDiv(sz, WATER_SAMPLES));
            if (sea == NO_SEA) continue;
            int k = Math.floorMod(sz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx, WATER_SAMPLES);
            if ((sea[k >> 6] >>> (k & 63) & 1) == 0) continue;
            double x1 = (sx + 0.5) * spacing, z1 = (sz + 0.5) * spacing;
            boolean joined = waterBetween(x + 0.5, z + 0.5, x1, z1);
            if (!joined) {
                if (fine < 0) fine = coverOverview(x, z, voxel);
                joined = fine < WATER_OVERVIEW && waterBetween(x + 0.5, z + 0.5, x1, z1, fine);
            }
            if (!joined) continue;
            if (waterLacked && lakeLevels != null) seaForNow(Mth.floor(x), Mth.floor(z));
            return true;
        }
        return false;
    }

    /** Notes that water which counts as the sea may do so only for as long as a file it runs on into is refused. */
    private void seaForNow(int x, int z) {
        int asOf = mapArrivals.getAsInt();
        try { followsToSea(x, z, true); }
        catch (RefusedDataException unknown) { lacksRefused(() -> lacksMap(asOf), unknown); }
    }

    /**
     * Whether the survey at a point is flat blocks of coarse data, as an ocean grid's, rather than
     * real ground: level there, or on the step down from a level block within {@code reach}. The
     * smooth sampling overshoots such steps, most where block corners meet, so the point may stand
     * up to a quarter of the step above the block. Real ground, even the foot of a cliff, is never
     * level to a hundredth of a metre three blocks apart.
     */
    private static boolean coarse(GlobalElevation dem, double x, double z, double metres, double reach) {
        if (level(dem, x, z, metres)) return true;
        double[] ring = new double[8];
        double low = metres;
        for (int k = 0; k < 8; k++) low = Math.min(low, ring[k] = dem.metres(x + RING_X[k] * reach, z + RING_Z[k] * reach));
        double overshoot = Math.max(1, (metres - low) / 4);
        for (int k = 0; k < 8; k++) {
            if (ring[k] >= metres - overshoot && level(dem, x + RING_X[k] * reach, z + RING_Z[k] * reach, ring[k])) return true;
        }
        return false;
    }

    private static boolean level(GlobalElevation dem, double x, double z, double metres) {
        return Math.abs(dem.metres(x + 3, z) - metres) < 0.01 && Math.abs(dem.metres(x, z + 3) - metres) < 0.01;
    }

    /** Ring radii, in blocks, for judging how far a lake column is from its shore. */
    private static final int[] RINGS = {5, 14, 36, 90};

    /** Water depth: shallow by the shore, deepening by about one block in six away from it. The open sea is not shore. */
    private int lakeDepth(int x, int z, int voxel) {
        return lakeDepth(x, z, voxel, MAX_LAKE_DEPTH);
    }

    private int lakeDepth(int x, int z, int voxel, double cap) {
        return lakeDepth(x, z, voxel, cap, shoreV1);
    }

    private int lakeDepth(int x, int z, int voxel, double cap, boolean shallowProfile) {
        return lakeDepth(x, z, voxel, cap, shallowProfile, MAX_LAKE_DEPTH);
    }

    /** Exact depth clipped by its caller's shelf, allowing a proven lower bound to finish wet rings early. */
    private int lakeDepth(int x, int z, int voxel, double cap, boolean shallowProfile, int limit) {
        double noise = patches.getValue(x / 23.0, z / 23.0);
        double scale = Math.max(1, voxel / 6.0), inner = 0, distance = -1;
        int knownRings = 0, firstLandMask = 0;
        for (int radius : RINGS) {
            double r = radius * scale;
            int landMask = 0;
            for (int k = 0; k < 8; k++) {
                if (!wetNow(x + RING_X[k] * r, z + RING_Z[k] * r, voxel)) landMask |= 1 << k;
            }
            knownRings++;
            firstLandMask = landMask;
            if (landMask != 0) {
                int land = Integer.bitCount(landMask);
                distance = inner + (r - inner) * (1 - land / 8.0);
                // Resolve only the near bank. No extra source, water-level lookup or recursive generation.
                if (shallowProfile && voxel <= RIVER_VOXEL && radius <= 36) {
                    double nearest = r;
                    // Earlier rings were wet on every ray. At radius zero the centre is
                    // not sampled yet and may be land, even when the caller expects water.
                    if (inner == 0 && !wetNow(x, z, voxel)) nearest = inner;
                    else for (int rays = landMask; rays != 0; rays &= rays - 1) {
                        int k = Integer.numberOfTrailingZeros(rays);
                        final double dx = RING_X[k], dz = RING_Z[k];
                        double low = inner, high = r;
                        // Same four bisections as edgeDistance, with the endpoints already known.
                        for (int step = 0; step < 4; step++) {
                            double middle = (low + high) * 0.5;
                            if (wetNow(x + dx * middle, z + dz * middle, voxel)) low = middle;
                            else high = middle;
                        }
                        nearest = Math.min(nearest, (low + high) * 0.5);
                    }
                    distance = nearest;
                }
                break;
            }
            inner = r;
            // All rays were wet through r. Their first possible bank is halfway to the next body ray,
            // and the shore distance is at least r. Both depth profiles increase with distance and cap.
            double minimumRadius = (r + BODY_RAYS[knownRings] * scale) * 0.5;
            double minimumCap = Math.min(cap, bodyDepthCap(minimumRadius));
            int minimumDepth = shallowProfile ? ShoreRules.lakeDepth(r, noise, minimumCap, MAX_LAKE_DEPTH)
                    : cappedLakeDepth(r, noise, minimumCap);
            if (minimumDepth >= limit) return limit;
        }
        if (distance < 0) distance = inner * 1.4;
        // A small pond, however steep the ground round it, is not a deep basin (#287): bound the depth by the
        // water body's size, read only where the shore distance alone would make it deeper than a pond.
        if (1.2 + distance / 6.0 > POND_DEPTH_FREE) {
            cap = bodyDepthCap((px, pz) -> wetNow(px, pz, voxel), x, z, scale, knownRings, firstLandMask, cap);
        }
        int depth = shallowProfile ? ShoreRules.lakeDepth(distance, noise, cap, MAX_LAKE_DEPTH)
                : cappedLakeDepth(distance, noise, cap);
        return Math.min(limit, depth);
    }

    @FunctionalInterface interface WaterProbe { boolean water(double x, double z); }

    /** Ray lengths, in blocks at voxel 6, that {@link #bodyRadius} walks out along; water past the last is open. */
    private static final double[] BODY_RAYS = {5, 14, 36, 90, 180, 360, 720, 1440};
    /** Depth, in blocks, a pond's shore distance may take it to before its size is read, and its depth per block of radius. */
    private static final double POND_DEPTH_FREE = 4.0, POND_DEPTH_SLOPE = 1.0 / 12.0, POND_DEPTH_BASE = 2.0;

    /**
     * Mean distance, in blocks, from a water column to the shore along eight rays, each ending at the
     * first land; a ray that finds none counts the longest. A pond reads tens of blocks, a lake
     * hundreds or more.
     */
    static double bodyRadius(WaterProbe water, double x, double z, double scale) {
        double sum = 0;
        for (int k = 0; k < 8; k++) {
            double length = BODY_RAYS[BODY_RAYS.length - 1] * scale, inner = 0;
            for (double ray : BODY_RAYS) {
                double r = ray * scale;
                if (!water.water(x + RING_X[k] * r, z + RING_Z[k] * r)) { length = (inner + r) / 2; break; }
                inner = r;
            }
            sum += length;
        }
        return sum / 8;
    }

    /** Reuse lakeDepth's wet rings and its final ring's land mask; RINGS is BODY_RAYS' prefix. */
    static double bodyRadius(WaterProbe water, double x, double z, double scale, int knownRings, int landMask) {
        double sum = 0;
        for (int k = 0; k < 8; k++) {
            double inner = BODY_RAYS[knownRings - 1] * scale;
            double length = BODY_RAYS[BODY_RAYS.length - 1] * scale;
            if ((landMask & (1 << k)) != 0) {
                double previous = knownRings == 1 ? 0 : BODY_RAYS[knownRings - 2] * scale;
                length = (previous + inner) / 2;
            } else for (int i = knownRings; i < BODY_RAYS.length; i++) {
                double r = BODY_RAYS[i] * scale;
                if (!water.water(x + RING_X[k] * r, z + RING_Z[k] * r)) { length = (inner + r) / 2; break; }
                inner = r;
            }
            sum += length;
        }
        return sum / 8;
    }

    /** Same capped result as bodyDepthCap(bodyRadius(...)), stopping when even the smallest body reaches cap. */
    static double bodyDepthCap(WaterProbe water, double x, double z, double scale, int knownRings, int landMask, double cap) {
        double[] lengths = new double[8];
        double inner = BODY_RAYS[knownRings - 1] * scale;
        double previous = knownRings == 1 ? 0 : BODY_RAYS[knownRings - 2] * scale;
        double next = BODY_RAYS[knownRings] * scale;
        for (int k = 0; k < 8; k++) lengths[k] = (landMask & (1 << k)) != 0
                ? (previous + inner) * 0.5 : (inner + next) * 0.5;
        if (bodyDepthCap(meanRadius(lengths)) >= cap) return cap;
        for (int k = 0; k < 8; k++) {
            if ((landMask & (1 << k)) != 0) continue;
            double wet = inner;
            lengths[k] = BODY_RAYS[BODY_RAYS.length - 1] * scale;
            for (int i = knownRings; i < BODY_RAYS.length; i++) {
                double r = BODY_RAYS[i] * scale;
                if (!water.water(x + RING_X[k] * r, z + RING_Z[k] * r)) {
                    lengths[k] = (wet + r) * 0.5;
                    break;
                }
                wet = r;
            }
            // Sum in the original ray order, including lower bounds for rays not read yet. This
            // avoids subtract/update rounding changing the final cap when it is below the limit.
            if (bodyDepthCap(meanRadius(lengths)) >= cap) return cap;
        }
        return Math.min(cap, bodyDepthCap(meanRadius(lengths)));
    }

    private static double meanRadius(double[] lengths) {
        double sum = 0;
        for (double length : lengths) sum += length;
        return sum / 8;
    }

    /** Deepest, in blocks, a water body of this mean shore radius may lie: ponds stay shallow, lakes of 450+ blocks free. */
    static double bodyDepthCap(double radius) {
        return POND_DEPTH_BASE + radius * POND_DEPTH_SLOPE;
    }

    /** Lake depth from shore distance, patch noise in [-1, 1], and relief-based depth cap. */
    static int cappedLakeDepth(double distance, double noise, double cap) {
        double base = Math.min(1.2 + distance / 6.0, cap);
        double wobble = noise * Math.min(3.0, Math.min(distance / 8.0, Math.max(0.0, base - 1.0) * 0.25));
        int maxDepth = Mth.clamp((int) Math.round(cap), 1, MAX_LAKE_DEPTH);
        return Mth.clamp((int) Math.round(base + wobble), 1, maxDepth);
    }

    /** Blocks water may stand over the dry ground beside it, and that ground rise to meet it: a low bank's worth, no more. */
    private static final int BANK_RISE = 4;
    /**
     * Widest voxel whose water comes down to a low bank. Wider ones read the ground 16 blocks away and more, which in a gorge or
     * by a fall is no bank: the water was cut up in steps there. Their ground still rises to the water.
     */
    private static final int BANK_VOXEL = 4;
    private static final int[] BESIDE_X = {1, 1, 0, -1, -1, -1, 0, 1}, BESIDE_Z = {0, 1, 1, 1, 0, -1, -1, -1};

    /**
     * Height of dry ground as the rules for banks read it: the survey's alone, before any rule raises or lowers it. The water
     * beside it is held by it and it rises to the water, so neither may read what the other made of it. In the level's own
     * tiles: cubes and the levels whose water comes down ({@link #BANK_VOXEL}) share the finest at a metre a block, and wider
     * voxels would fetch those along every shore in sight.
     */
    private static int bankGround(GlobalElevation dem, int x, int z) { return Mth.floor(SEA + 0.5 + dem.metres(x + 0.5, z + 0.5)); }

    /**
     * The surface of a river's or an unheld lake's column, kept from standing over the dry ground beside it: no more than
     * {@value #BANK_RISE} blocks over the lowest right beside it, which that ground then rises to ({@link #surveyed}), nor
     * twice that over ground a voxel farther, past water, so it comes down in two steps. Only the columns by that ground come
     * down: a low spot in one bank does not drain the river.
     *
     * <p>None comes down by a bridge's deck that is cleared to water. That water has the level of the river's middle on both sides,
     * and the river right beside it would stand under it in a wall, or in a trench along a deck whose ground reads low. A deck
     * with no water found under it is ground like any other.
     */
    private int heldByBanks(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, int surface) {
        if (lakeLevels == null || voxel > BANK_VOXEL) return surface;
        // The rays that met dry ground right beside the column and a voxel farther, and those of the latter that came past water left open.
        int held = surface, near = 0, far = 0, past = 0;
        double[] sample = null;
        for (int k = 0; k < 8; k++) {
            // Whether mapped water is a shadow takes long to tell, and is left open until something hangs on it.
            boolean open = false;
            for (int step = 1; step <= 2; step++) {
                int nx = x + BESIDE_X[k] * step * voxel, nz = z + BESIDE_Z[k] * step * voxel, code = cover(memo, nx, nz, voxel);
                if (code == WorldCoverSource.NO_DATA) break;
                boolean water = code == WorldCoverSource.WATER;
                // A mountainside's shadow, mapped as water, comes out as dry ground. Flatter land has none.
                if (water && relief(nx, nz) <= SlopeWater.CLIMB) continue;
                int level = bankGround(dem, nx, nz) + BANK_RISE * step;
                if (!water) {
                    if (step == 1) near |= 1 << k;
                    else {
                        far |= 1 << k;
                        if (open) past |= 1 << k;
                    }
                }
                if (level >= held) {
                    if (!water) break;
                    open = true;
                    continue;
                }
                if (sample == null) sample = new double[3];
                if (open && step == 2 && shadowGround(dem, memo, x + BESIDE_X[k] * voxel, z + BESIDE_Z[k] * voxel, voxel, sample)) break;
                if (water && !shadowGround(dem, memo, nx, nz, voxel, sample)) continue;
                held = level;
                break;
            }
        }
        // The water under a deck takes longest to tell, and is asked only where the column would come down.
        if (held < surface) for (int k = 0; k < 8; k++) {
            int step = (near >>> k & 1) != 0 ? 1 : (far >>> k & 1) != 0 ? 2 : 0;
            if (step == 0 || (past >>> k & 1) != 0 && shadowGround(dem, memo, x + BESIDE_X[k] * voxel, z + BESIDE_Z[k] * voxel, voxel, sample)) continue;
            if (deckWater(dem, memo, x + BESIDE_X[k] * step * voxel, z + BESIDE_Z[k] * step * voxel, voxel) != DRY) return surface;
        }
        return held;
    }

    /** Whether a column mapped as water comes out as dry ground. */
    private boolean shadowGround(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel, double[] sample) {
        long key = ((quick() ? 1L << 58 : 0) | (long) (x & 0x7FFFFFF) << 31 | (long) (z & 0x7FFFFFF) << 4
                | Integer.numberOfTrailingZeros(voxel) & 15) ^ arrivalMark();
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.shadowKeys == null) {
            memo.shadowKeys = new long[COVER_MEMO_SIZE];
            Arrays.fill(memo.shadowKeys, -1L);
            memo.shadowTiles = new Object[COVER_MEMO_SIZE];
            memo.shadows = new boolean[COVER_MEMO_SIZE];
        }
        if (memo.shadowKeys[slot] == key && memo.shadowTiles[slot] == dem) return memo.shadows[slot];
        long mark = lackMark();
        boolean dry = mappedWater(dem, memo, x, z, voxel, sample, false) == DRY;
        if (lackMark() != mark) return dry;
        memo.shadowKeys[slot] = key;
        memo.shadowTiles[slot] = dem;
        memo.shadows[slot] = dry;
        return dry;
    }

    /** Water under the bridge a column is mapped as, or {@link #DRY}: {@link #surveyed} clears the deck back to it. None of it hangs on a bank. */
    private int deckWater(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        // Before the first question: a refused file of the map or the cover beside it must keep the answer from being kept.
        long mark = lackMark();
        boolean deck = bridgeDeck(memo, x, z, voxel), mapped = bridges != null && underDeck(x, z, voxel);
        if (!deck && !mapped || cover(memo, x, z, voxel) == WorldCoverSource.WATER || harborWall(x, z, voxel)) return DRY;
        // The water under a bridge asks columns round about, whose land would ask for bridges again; that changes no water.
        if (memo.decking) return DRY;
        long key = ((quick() ? 1L << 58 : 0) | (long) (x & 0x7FFFFFF) << 31 | (long) (z & 0x7FFFFFF) << 4
                | Integer.numberOfTrailingZeros(voxel) & 15) ^ arrivalMark();
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.deckKeys == null) {
            memo.deckKeys = new long[COVER_MEMO_SIZE];
            Arrays.fill(memo.deckKeys, -1L);
            memo.deckTiles = new Object[COVER_MEMO_SIZE];
            memo.decks = new int[COVER_MEMO_SIZE];
        }
        if (memo.deckKeys[slot] == key && memo.deckTiles[slot] == dem) return memo.decks[slot];
        int surface = DRY;
        int[] under = new int[2];
        memo.decking = true;
        try {
            if (deck) surface = clearedDeck(dem, memo, x, z, voxel, dem.metres(x + 0.5, z + 0.5));
            if (surface == DRY && mapped && underBridge(dem, x, z, voxel, under)) surface = under[1];
        } finally { memo.decking = false; }
        if (lackMark() != mark) return surface;
        memo.deckKeys[slot] = key;
        memo.deckTiles[slot] = dem;
        memo.decks[slot] = surface;
        return surface;
    }

    /** Whether the sea, or a river at its level, lies right beside a column. */
    private boolean touchesSea(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        double[] sample = new double[3];
        for (int k = 0; k < 8; k++) {
            int nx = x + BESIDE_X[k] * voxel, nz = z + BESIDE_Z[k] * voxel, code = cover(memo, nx, nz, voxel);
            if (code == WorldCoverSource.NO_DATA ? unmappedSea(dem, nx, nz, sample)
                    : code == WorldCoverSource.WATER ? mappedWater(dem, memo, nx, nz, voxel, sample, true) == SEA
                    : deckWater(dem, memo, nx, nz, voxel) == SEA) return true;
        }
        return false;
    }

    /**
     * The highest lake or river surface just beside a land column, or {@link #DRY} when there is
     * none, so the shore can be kept from dipping under it.
     */
    private int shore(GlobalElevation dem, CoverMemo memo, int x, int z, int voxel) {
        if (shoreless(memo, x, z, voxel)) {
            memo.shoreHeld = memo.shoreBeside = DRY;
            return DRY;
        }
        // Kept here until all is asked: the water under a bridge is that of columns round it, which ask for shores of their own.
        int best = DRY, held = DRY, beside = DRY;
        double near = Math.max(3, voxel), far = Math.max(8, 2.5 * voxel);
        double[] sample = hydrologyV2 ? new double[3] : null;
        for (int k = 0; k < 8; k += 2) {
            for (int step = 0; step < 2; step++) {
                double r = step == 0 ? near : far;
                double px = x + RING_X[k] * r, pz = z + RING_Z[k] * r;
                int sx = hydrologyV2 ? Mth.floor(px) : (int) px, sz = hydrologyV2 ? Mth.floor(pz) : (int) pz;
                if (!hydrologyV2) {
                    if (cover(memo, sx, sz, voxel) == WorldCoverSource.WATER && !seaWater(px, pz, voxel)) {
                        best = Math.max(best, waterSurface(dem, px, pz, voxel));
                    }
                } else {
                    int surface = px == sx && pz == sz ? shoreWater(dem, memo, sx, sz, voxel, sample)
                            : shoreWaterAt(dem, memo, sx, sz, px, pz, voxel, sample);
                    if (surface != DRY) best = Math.max(best, surface);
                    if (surface != DRY && lakeLevels != null && lakeLevel(memo, sx, sz, voxel) == surface) held = Math.max(held, surface);
                }
            }
        }
        // Water right beside the column, whichever way it lies: between those points a corner of it stood in a wall.
        if (lakeLevels != null && voxel <= LAKE_VOXEL) for (int step = 1; step <= 2; step++) for (int k = 0; k < 8; k++) {
            int sx = x + BESIDE_X[k] * step * voxel, sz = z + BESIDE_Z[k] * step * voxel;
            int surface = shoreWater(dem, memo, sx, sz, voxel, sample);
            if (surface == DRY && step == 1) {
                surface = deckWater(dem, memo, sx, sz, voxel);
                // The sea under a bridge is no lake or river ({@link #touchesSea}).
                if (surface == SEA) surface = DRY;
            }
            if (surface == DRY) continue;
            best = Math.max(best, surface);
            if (step == 1) beside = Math.max(beside, surface);
            if (lakeLevel(memo, sx, sz, voxel) == surface) held = Math.max(held, surface);
        }
        // The narrow tips of a lake lie between those points: its level is asked right beside the column too.
        if (lakeLevels != null && voxel <= LAKE_VOXEL) for (int k = 0; k < 8; k += 2) {
            int sx = x + (int) RING_X[k] * voxel, sz = z + (int) RING_Z[k] * voxel;
            if (rawCover(memo, sx, sz, voxel) != WorldCoverSource.WATER || seaWater(sx, sz, voxel)) continue;
            int surface = lakeLevel(memo, sx, sz, voxel);
            if (surface == DRY) continue;
            best = Math.max(best, surface);
            held = Math.max(held, surface);
        }
        memo.shoreHeld = held;
        memo.shoreBeside = beside;
        return best;
    }

    /**
     * Whether a land column has no water within a shore's reach: none in the land cover or the river map ({@link #waterless}), nor
     * under the decks of a mapped bridge, which may be wider than that reach.
     */
    private boolean shoreless(CoverMemo memo, int x, int z, int voxel) {
        return waterless(memo, x, z, voxel) && !(lakeLevels != null && bridges != null && voxel <= LAKE_VOXEL && bridgesNear(x, z, voxel));
    }

    /**
     * Whether no land cover read within a shore's reach of a column can come out as water: {@link #shore} asks
     * eight points round every land column, and far from any water, which is most ground, each answer was a map
     * projection, two noise reads, a land cover pixel and a river map read to learn there is none. The answer
     * here is for the column's whole cell (16 voxels each way, 128 blocks at least) and is worked out once per cell: every land
     * cover pixel the cell and a margin round it can reach is read at the overviews {@link #coverAt} reads them
     * at, and the river map is asked for any river near. True only where all of that shows no water, so every
     * read {@link #shore} would have made there is known to come back dry. Only on the Mercator grid, whose
     * cells are boxes of latitude and longitude. {@code -Dearthplatform.earth.dryCells=false} asks each point
     * as before.
     */
    private boolean waterless(CoverMemo memo, int x, int z, int voxel) { return cellCover(memo, x, z, voxel) != CELL_WET; }

    /** A cell where water or a river may be read, and one of several kinds of land with neither. */
    private static final int CELL_WET = -1, CELL_LAND = -2;

    /**
     * What every land cover read in a column's cell comes to, where the whole cell and the margin round it hold
     * one kind of land and no river: the kind, which {@link #coverAt} then answers with no projection, noise or
     * pixel read. Else {@link #CELL_LAND} where it holds several kinds but no water, or {@link #CELL_WET}.
     */
    private int cellCover(CoverMemo memo, int x, int z, int voxel) {
        if (!DRY_CELLS || mercator == null || cover == null) return CELL_WET;
        int level = Integer.numberOfTrailingZeros(voxel), shift = Math.max(level + 4, DRY_CELL_SHIFT);
        int cx = x >> shift, cz = z >> shift;
        boolean quick = quick();
        long key = ((quick ? 1L << 61 : 0) | (long) level << 56 | (long) (cx & 0xFFFFFFF) << 28 | cz & 0xFFFFFFF) ^ arrivalMark();
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> DRY_MEMO_SHIFT);
        if (memo.dryKeys[slot] == key) return memo.dry[slot];
        // Shared between the workers: columns side by side are made on different threads and ask about the same cells.
        int known = dryCells.get(key);
        int kind = known != LongIntHydroCache.ABSENT ? known : dryCell(cx, cz, level, quick);
        if (known == LongIntHydroCache.ABSENT) dryCells.put(key, kind, memo.made);
        memo.dryKeys[slot] = key;
        memo.dry[slot] = kind;
        return kind;
    }

    private static final boolean DRY_CELLS = !"false".equals(System.getProperty("earthplatform.earth.dryCells"));
    private static final int DRY_MEMO_SHIFT = 64 - 8;
    private final LongIntHydroCache dryCells = new LongIntHydroCache(1 << 15, age);
    /** The least a cell is across, as a power of two of blocks: 16 voxels each way, but no smaller than this. */
    private static final int DRY_CELL_SHIFT = 7;
    /** Latitudes and longitudes round Estonia, whose surveyed rivers are drawn from their own records ({@link EstonianRivers}). */
    private static final double DRY_SURVEYED_SOUTH = 56, DRY_SURVEYED_NORTH = 61, DRY_SURVEYED_WEST = 20, DRY_SURVEYED_EAST = 30;

    private static final int CELL_UNREAD = -3;

    private int dryCell(int cx, int cz, int level, boolean quick) {
        int voxel = 1 << level, size = 1 << Math.max(level + 4, DRY_CELL_SHIFT);
        double x0 = (double) cx * size, z0 = (double) cz * size;
        // A shore reads as far as max(8, 2.5 voxels) from its column, at whole blocks, and a read's point wanders by
        // under a land cover pixel (warpCoverX) and is taken at the block's middle.
        double mNorth = grid.groundMetresPerBlock(x0, z0), mSouth = grid.groundMetresPerBlock(x0, z0 + size);
        if (!(mNorth > 0) || !(mSouth > 0)) return CELL_WET;
        double pixelBlocks = PIXEL_METRES / Math.min(mNorth, mSouth);
        double margin = Math.max(8, 2.5 * voxel) + 2 + pixelBlocks;
        // Shore v2's waterline also turns on the pixels next to a column's.
        if (!quick && shoreV2(voxel) != null) margin += 2 * pixelBlocks * (1 << Math.min(2, overview(Math.min(mNorth, mSouth), voxel)));
        double south, north, west, east;
        if (mercator != null) {
            double latA = mercator.latitude(z0 - margin), latB = mercator.latitude(z0 + size + margin);
            if (Double.isNaN(latA) || Double.isNaN(latB)) return CELL_WET;
            south = Math.min(latA, latB);
            north = Math.max(latA, latB);
            west = mercator.longitude(x0 - margin);
            east = mercator.longitude(x0 + size + margin);
        } else {
            GeoPoint a = grid.tryGeographic(x0 - margin, z0 - margin), b = grid.tryGeographic(x0 + size + margin, z0 + size + margin);
            if (a == null || b == null) return CELL_WET;
            south = Math.min(a.latitude(), b.latitude());
            north = Math.max(a.latitude(), b.latitude());
            west = a.longitude();
            east = b.longitude();
        }
        if (!(west < east) || east - west > 5 || !(Math.abs(south) < 89) || !(Math.abs(north) < 89)) return CELL_WET;
        boolean streams = rivers != null && voxel <= RIVER_VOXEL && !quick;
        if (streams && surveyedRivers && north > DRY_SURVEYED_SOUTH && south < DRY_SURVEYED_NORTH && east > DRY_SURVEYED_WEST && west < DRY_SURVEYED_EAST) return CELL_WET;
        // Every overview a read in the box may be made at: the overview follows the ground's scale, which follows latitude.
        int low = Math.min(overview(mNorth, voxel), overview(mSouth, voxel)), high = Math.max(overview(mNorth, voxel), overview(mSouth, voxel));
        int kind = CELL_UNREAD;
        for (int overview = low; overview <= high; overview++) {
            // Vectorized raw-block scan directly over WorldCover's 1024x1024 byte tiles (no per-pixel projection/lookup).
            int scanned = cover.scanBox(south, west, north, east, overview, WorldCoverSource.WATER);
            if (scanned != Integer.MIN_VALUE) {
                if (scanned == WorldCoverSource.WATER) return CELL_WET;
                if (scanned == -1) kind = CELL_LAND;
                else if (scanned >= 0) {
                    if (kind == CELL_UNREAD) kind = scanned;
                    else if (kind != scanned) kind = CELL_LAND;
                }
                continue;
            }
            // Fallback for antimeridian/edge boxes.
            double step = 0.9 * (1 << overview) / WorldCoverSource.PIXELS_PER_DEGREE;
            int rows = (int) Math.ceil((north - south) / step), columns = (int) Math.ceil((east - west) / step);
            for (int j = 0; j <= rows; j++) {
                double latitude = Math.min(north, south + j * step);
                for (int i = 0; i <= columns; i++) {
                    int code = cover.code(latitude, Math.min(east, west + i * step), overview);
                    if (code == WorldCoverSource.WATER) return CELL_WET;
                    if (kind == CELL_UNREAD) kind = code;
                    else if (kind != code) kind = CELL_LAND;
                }
            }
        }
        // No river either: every river map pixel a strength in the box reads is under the level that makes a river.
        if (streams && !rivers.weakerThan(south, north, west, east, RiverMap.EDGE)) return CELL_WET;
        return kind == CELL_UNREAD ? CELL_WET : kind;
    }

    /**
     * {@link #shoreWaterAt} of a whole column, remembered: each land column asks eight columns round it, so
     * a column of water beside land is asked for by eight of them, and along a mountainside's shadow, where
     * the answer walks the ground round it ({@link #hasNearbyFlatWater}), working it out each time cost four
     * times a column's whole other work. The answer is the column's own and does not change.
     */
    private int shoreWater(GlobalElevation dem, CoverMemo memo, int sx, int sz, int voxel, double[] sample) {
        long key = ((quick() ? 1L << 58 : 0) | (long) (sx & 0x7FFFFFF) << 31 | (long) (sz & 0x7FFFFFF) << 4
                | Integer.numberOfTrailingZeros(voxel) & 15) ^ arrivalMark();
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> COVER_MEMO_SHIFT);
        if (memo.shoreKeys[slot] == key && memo.shoreTiles[slot] == dem) return memo.shoreLevels[slot];
        long mark = lackMark();
        int surface = shoreWaterAt(dem, memo, sx, sz, sx, sz, voxel, sample);
        // Not kept where a refused file was lacking: it is worked out anew when that comes. Nor while the water under a deck is
        // looked for, when no bank asks for decks.
        if (memo.decking || lackMark() != mark) return surface;
        memo.shoreKeys[slot] = key;
        memo.shoreTiles[slot] = dem;
        memo.shoreLevels[slot] = surface;
        return surface;
    }

    /** The lake or river surface a land column's shore finds at a point beside it, or {@link #DRY}: the sea is none. */
    private int shoreWaterAt(GlobalElevation dem, CoverMemo memo, int sx, int sz, double px, double pz, int voxel,
                             double[] sample) {
        if (cover(memo, sx, sz, voxel) != WorldCoverSource.WATER) return DRY;
        double metres = dem.sample(sx + 0.5, sz + 0.5, sample);
        double steep = Math.min(2.5, Math.sqrt(sample[0] * sample[0] + sample[1] * sample[1]));
        if (seaWater(px, pz, voxel) && seaGround(dem, sx, sz, metres, steep, voxel)) return DRY;
        return resolveWaterSurfaceV2(dem, memo, sx, sz, px, pz, voxel, metres, sample, steep, false);
    }

    // Climate, biomes and ground surface --------------------------------------------------------

    private double latitude(int x, int z) {
        if (mercator != null) {
            double lat = mercator.latitude(z + 0.5);
            return Double.isNaN(lat)
                    ? Math.toDegrees(2 * Math.atan(Math.exp(-(z + 0.5) * settings.metresPerBlock() / MercatorGrid.RADIUS)) - Math.PI / 2)
                    : lat;
        }
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        return point == null ? 0.0 : point.latitude();
    }

    /** Rough mean yearly temperature in °C: warm at the equator, cooling toward the poles and with height. */
    private double temperature(int x, int z, int y) {
        double lat = latitude(x, z);
        return 27 - 0.0074 * lat * lat - 0.0065 * Math.max(0, y - SEA) + warmth.getValue(x / 700.0, z / 700.0) * 1.5;
    }

    /**
     * Non-blocking air temperature in °C at block {@code (x, y, z)}: uses cached CHELSA climate
     * with elevation lapse rate when resident in memory, otherwise falls back to the latitude and
     * altitude model without doing disk or network I/O.
     */
    public double airTemperature(int x, int y, int z) {
        if (climate != null) {
            if (mercator != null) {
                double lat = mercator.latitude(z + 0.5);
                if (!Double.isNaN(lat) && Math.abs(lat) <= 90) {
                    ClimateSource.Climate c = climate.ifLoaded(lat, mercator.longitude(x + 0.5), Math.max(-500, y - SEA));
                    if (c != null) return c.meanTemperature();
                }
            } else {
                GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
                if (point != null && Math.abs(point.latitude()) <= 90) {
                    ClimateSource.Climate c = climate.ifLoaded(point.latitude(), point.longitude(), Math.max(-500, y - SEA));
                    if (c != null) return c.meanTemperature();
                }
            }
        }
        return temperature(x, z, y);
    }

    /** A column's climate at height y: its zone, mean and warmest-quarter temperatures (°C) and rainfall (mm a year). */
    record Local(ClimateZone zone, double temperature, double warmest, double rain, int koppen) {}

    /** Yearly rain in mm under which a tropical climate's woods are seasonal, not rainforest, in worlds pinned so (#369). */
    static final double RAINFOREST_RAIN = 1500;
    /** Yearly rain in mm under which they are seasonal too where the ecoregion is dry forest or scrub (#369). */
    static final double DRY_ECOREGION_RAIN = 1800;

    /**
     * A place's climate zone. In worlds pinned to {@link #enableSeasonalTropics}, a climate rainforest by its Köppen class
     * is seasonal tropics where too little rain falls for rainforest, or where the ecoregion is dry forest or scrub and
     * the rain no more than middling: CHELSA has much of the Caribbean, as Antigua and Kingston on 1000 to 1500 mm and
     * Barbados' scrub on 1500 to 1800, as monsoon or rainforest climate, all dense jungle, where the islands are dry
     * forest, scrub and grass (#369). Wet ground in a dry ecoregion, as St Lucia's mountains on over 2000 mm, keeps its jungle.
     */
    private ClimateZone zone(ClimateSource.Climate c, double latitude, double longitude) {
        ClimateZone zone = ClimateZone.of(c.koppen(), c.meanTemperature(), c.warmestQuarter());
        if (!seasonalTropics || zone != ClimateZone.RAINFOREST || c.precipitation() >= DRY_ECOREGION_RAIN) return zone;
        return seasonalZone(zone, c.precipitation(), c.precipitation() >= RAINFOREST_RAIN && dryEcoregion(latitude, longitude));
    }

    /** A rainforest climate's zone in worlds pinned to seasonal tropics, for whether its ecoregion is dry (#369). */
    static ClimateZone seasonalZone(ClimateZone zone, double rain, boolean dryEcoregion) {
        return zone == ClimateZone.RAINFOREST && (rain < RAINFOREST_RAIN || rain < DRY_ECOREGION_RAIN && dryEcoregion) ? ClimateZone.TROPICAL_DRY : zone;
    }

    /** Whether a place's ecoregion is tropical dry forest or desert and xeric scrub. */
    private boolean dryEcoregion(double latitude, double longitude) {
        Ecoregions map = cover == null ? null : Ecoregions.get();
        if (map == null) return false;
        int biome = map.biome(map.ecoregion(latitude, longitude));
        return biome == Ecoregions.TROPICAL_DRY || biome == Ecoregions.DESERT;
    }

    /** Whether tropical climates follow their rain and ecoregion as well as Köppen (#369); only worlds made since build 91. */
    private volatile boolean seasonalTropics;

    /** Makes rainforest climates on too little rain, or in dry ecoregions, seasonal tropics, in a world pinned so before its first cube (#369). */
    public void enableSeasonalTropics() { seasonalTropics = true; }

    /** Whether this world's tropics follow rain and ecoregion as well as Köppen. */
    public boolean seasonalTropics() { return seasonalTropics; }

    /** Whether forest in the tundra's climate is the taiga's and not a snowy grove; older worlds have the grove. */
    private volatile boolean greenTreeLine;

    /**
     * Grows the woods next to the tree line on the same ground as those below, in a world pinned so before its first cube.
     * Without it they are vanilla's grove, where snow lies, though the open ground over them has none: a white band.
     */
    public void enableGreenTreeLine() { greenTreeLine = true; }

    /** Whether this world's last trees stand on green ground. */
    public boolean greenTreeLine() { return greenTreeLine; }

    /** The real climate at a column and height, or one from latitude and height where there is none. */
    Local local(int x, int z, int y) { return local(x, z, y, true); }

    /** {@link #local(int, int, int)}, with its borders frayed or, off the map as it is, blended evenly between its pixels. */
    private Local local(int x, int z, int y, boolean frayed) {
        int metres = Math.max(0, y - SEA);
        if (climate != null && quick()) {
            // A quick stand-in reads every thirty-second row alone, at the column's own longitude and height.
            double lat, lon;
            boolean ok;
            if (mercator != null) {
                lat = mercator.latitude(z + 0.5);
                ok = !Double.isNaN(lat) && Math.abs(lat) <= 90;
                lon = ok ? mercator.longitude(x + 0.5) : 0;
            } else {
                GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
                ok = point != null && Math.abs(point.latitude()) <= 90;
                lat = ok ? point.latitude() : 0;
                lon = ok ? point.longitude() : 0;
            }
            ClimateSource.Climate c = ok ? climate.coarse(lat, lon, metres) : null;
            if (c != null) return new Local(zone(c, lat, lon), c.meanTemperature(), c.warmestQuarter(), c.precipitation(), c.koppen());
        } else if (climate != null) {
            // Zone borders follow the 1 km grid; a gentle warp of a few hundred metres bends them, and finer layers down
            // to a few blocks fray them, so forest gives way to taiga in tongues and patches rather than along a curve.
            double wx = x + 0.5, wz = z + 0.5;
            if (frayed) {
                double perBlock = 1 / grid.groundMetresPerBlock(x, z);
                wx = frayed(x, warpX.getValue(x / 900.0, z / 900.0) * 350 + warpX.getValue(x / 190.0 + 9.4, z / 190.0 - 3.8) * 80
                        + warpX.getValue(x / 37.0 - 5.2, z / 37.0 + 1.7) * 16, perBlock, grain(x, z, 0x434C58L));
                wz = frayed(z, warpZ.getValue(x / 900.0, z / 900.0) * 350 + warpZ.getValue(x / 190.0 + 9.4, z / 190.0 - 3.8) * 80
                        + warpZ.getValue(x / 37.0 - 5.2, z / 37.0 + 1.7) * 16, perBlock, grain(x, z, 0x434C5AL));
            }
            double lat, lon;
            boolean ok;
            if (mercator != null) {
                lat = mercator.latitude(wz);
                ok = !Double.isNaN(lat);
                lon = ok ? mercator.longitude(wx) : 0;
            } else {
                GeoPoint point = grid.tryGeographic(wx, wz);
                ok = point != null;
                lat = ok ? point.latitude() : 0;
                lon = ok ? point.longitude() : 0;
            }
            ClimateSource.Climate c = ok ? climate.at(lat, lon, metres) : null;
            if (c != null) return new Local(zone(c, lat, lon), c.meanTemperature(), c.warmestQuarter(), c.precipitation(), c.koppen());
        }
        double t = temperature(x, z, y);
        return new Local(ClimateZone.of(ClimateSource.NO_DATA, t, t + 10), t, t + 10, 800, ClimateSource.NO_DATA);
    }

    /** Where a column reads the climate, along one axis. Added up from the left, for in another order some columns of the worlds that exist would move by a last bit. */
    static double frayed(int block, double metres, double perBlock, int grain) { return block + 0.5 + metres * perBlock + grain * 3; }

    private double wetness(int x, int z) { return fbm(wetBroad, x / 9000.0, z / 9000.0, 2) * 0.7 + wetLocal.getValue(x / 1400.0, z / 1400.0) * 0.3; }

    /**
     * Voxels this wide or wider leave out the beach strip four blocks from the sea, a sliver of
     * one, and find the sea for sandy bare ground in the land cover: the full-detail ground of
     * every low column a hundred kilometres out was most of the farthest levels' time.
     */
    private static final int SHORE_VOXEL = 64;

    /** Blocks above the sea and in from it that bare ground counts as beach. */
    static final int BEACH_RISE = 8;
    private static final int BEACH_REACH = 64;

    /**
     * Whether sea water lies within {@code r} blocks of a column, looking out at 8, 16, 32 and 64 blocks (up to {@code r})
     * so narrow inlets are not stepped over. Wide voxels and quick stand-ins never touch the hydrology: they ask the land
     * cover for water that also sits at sea level in the coarse elevation, so a freshwater lake up in the hills is not the sea.
     */
    private boolean seaWithin(int x, int z, int r, int voxel) {
        boolean coarse = voxel >= SHORE_VOXEL || quick();
        int seaVoxel = horizonPreview() ? 1 << previewing.get()[0] : Math.max(voxel, SHORE_VOXEL);
        for (int d = 8; d <= r; d <<= 1)
            for (int k = 0; k < 8; k++) {
                int px = x + (int) (RING_X[k] * d), pz = z + (int) (RING_Z[k] * d);
                if (coarse ? coarseSea(px, pz, seaVoxel) : waterY(px, pz) == SEA) return true;
            }
        return false;
    }

    /** Mapped water at about sea level, from the land cover and coarse elevation alone; never full-resolution hydrology. */
    private boolean coarseSea(int px, int pz, int voxel) {
        if (cover(px, pz, voxel) != WorldCoverSource.WATER) return false;
        return plain[COARSEST_ZOOM].metres(px + 0.5, pz + 0.5) <= 1.0;
    }

    /**
     * Whether the sea lies a few blocks from a column: one to six up close (always catching one or two blocks away,
     * and three to six varying column by column so the beach strip's inland edge breaks up into the ground behind it
     * rather than running as a line a fixed distance from the water).
     */
    boolean nearSea(int x, int z, int voxel) {
        if (horizonPreview()) {
            int level = previewing.get()[0];
            int[] at = new int[2];
            if (voxel == 1 && (previewSea(level, x + 1, z, at) || previewSea(level, x - 1, z, at)
                    || previewSea(level, x, z + 1, at) || previewSea(level, x, z - 1, at)
                    || previewSea(level, x + 2, z, at) || previewSea(level, x - 2, z, at)
                    || previewSea(level, x, z + 2, at) || previewSea(level, x, z - 2, at))) return true;
            int d = voxel == 1 ? 3 + (int) Math.floorMod(mix(x, 0x42454143L, z), 4) : 4;
            return previewSea(level, x + d, z, at) || previewSea(level, x - d, z, at)
                    || previewSea(level, x, z + d, at) || previewSea(level, x, z - d, at);
        }
        if (voxel == 1 && (waterY(x + 1, z) == SEA || waterY(x - 1, z) == SEA || waterY(x, z + 1) == SEA || waterY(x, z - 1) == SEA
                || waterY(x + 2, z) == SEA || waterY(x - 2, z) == SEA || waterY(x, z + 2) == SEA || waterY(x, z - 2) == SEA))
            return true;
        int d = voxel == 1 ? 3 + (int) Math.floorMod(mix(x, 0x42454143L, z), 4) : 4;
        return waterY(x + d, z) == SEA || waterY(x - d, z) == SEA || waterY(x, z + d) == SEA || waterY(x, z - d) == SEA;
    }

    private boolean previewSea(int level, int x, int z, int[] at) {
        previewBaseGround(level, x, z, at);
        return at[1] == SEA;
    }

    /**
     * Whether a dry column whose land cover is water or open ocean stands on a sea stack or islet: the sea lies within
     * {@value #STACK_REACH} blocks along at least six of eight lines out from it, so the land is a few dozen blocks
     * across at most. A coast the cover has drawn a little out of place (a band of "water" along a cliff top, as at the
     * Cliffs of Moher) has the sea on one side only and is not one.
     */
    private boolean seaStack(int x, int z, int y, int voxel) {
        if (y <= SEA || voxel >= SHORE_VOXEL || quick()) return false;
        int sea = 0;
        for (int k = 0; k < 8; k++) {
            if (waterY(x + (int) (RING_X[k] * STACK_REACH / 2), z + (int) (RING_Z[k] * STACK_REACH / 2)) == SEA
                    || waterY(x + (int) (RING_X[k] * STACK_REACH), z + (int) (RING_Z[k] * STACK_REACH)) == SEA) sea++;
            if (sea + 7 - k < 6) return false;
        }
        return true;
    }

    /** Blocks out from a column that {@link #seaStack} looks for the sea. */
    private static final int STACK_REACH = 32;

    /** Whether a dry column sits on a tiny offshore speck surrounded by sea on at least three sides. */
    boolean seaSurrounded(int x, int z) {
        int sea = 0;
        if (waterY(x + 4, z) == SEA) sea++;
        if (waterY(x - 4, z) == SEA) sea++;
        if (waterY(x, z + 4) == SEA) sea++;
        if (waterY(x, z - 4) == SEA) sea++;
        return sea >= 3;
    }

    @Override protected Surface surface(int x, int z, int y, int water, int slope) { return surface(x, z, y, water, slope, 1); }

    @Override public Holder<Biome> biome(int x, int y, int z) { return biomeOnly(() -> super.biome(x, y, z)); }
    @Override public @Nullable com.mojang.datafixers.util.Pair<net.minecraft.core.BlockPos, Holder<Biome>> findBiome(
            java.util.function.Predicate<Holder<Biome>> biomes, net.minecraft.core.BlockPos from, int radius, int step) {
        return biomeOnly(() -> super.findBiome(biomes, from, radius, step));
    }

    private <V> V biomeOnly(Supplier<V> ask) {
        ColumnMemo memo = columnMemo.get();
        boolean was = memo.biomeOnly;
        memo.biomeOnly = true;
        try { return ask.get(); } finally { memo.biomeOnly = was; }
    }

    @Override protected Surface farSurface(int level, int x, int z, int ground, int water, int slope) {
        int voxel = 1 << level;
        FieldRules rules = fields;
        Surface made;
        FieldRules.Plot plot = null;
        if (rules == null) {
            made = surface(x, z, ground, water, slope, voxel);
        } else {
            Surface[] as = new Surface[1];
            plot = rules.decided(x, z, () -> as[0] = surface(x, z, ground, water, slope, voxel)).plot();
            made = as[0];
        }
        if (forestV2 && voxel >= 8 && !quick()) {
            // Which country is gum country the ecoregion alone says, but for wet Tasmania, whose birch tenths are none:
            // rain, which would mean working out the climate again, is not asked.
            boolean gums = made.trees() > 0 && made.birch() > 0
                    && (EarthRegionalWoods.country(ecoregion(x, z), 0).gum() || island(x, z).gums());
            // Fields' ground is made with no trees, so none of theirs are converted.
            made = EarthForestV2.farCrowns(made, voxel, gums);
        }
        return rules == null ? made : rules.far(made, plot, level);
    }

    private Surface surface(int x, int z, int y, int water, int slope, int voxel) { return surface(x, z, y, water, slope, voxel, imageryGround); }

    @Override protected void onCoarseDirtOff() {
        if (imageryGround != null) imageryGround.withoutCoarseDirt();
    }

    /**
     * What a surface becomes in a world pinned without coarse dirt: grass where the ground under it is soil in a
     * wet enough land, plain dirt in dry scrub and on loose cinder and wash, and plain dirt (never sand, which would
     * grow cacti) where sandstone lies beneath. Dry ground keeps its scrub plants through {@link Surface#scrub}. Every other surface, and every surface in a world that keeps coarse dirt, is returned as it was.
     */
    Surface withoutCoarseDirt(Surface s) {
        if (coarseDirt() || s.top() != COARSE_DIRT) return s;
        boolean grass = s.under() == DIRT && !ModdedBiomes.isArid(s.biome());
        return new Surface(s.biome(), grass ? GRASS : DIRT, s.under(), s.trees(), s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(), s.broadleaf(), !grass);
    }

    /** Whether farmland is all green, with no fallow patches of coarse dirt (#342); only worlds made since build 89. */
    private volatile boolean greenFarmland;

    /** Keeps farmland green, in a world pinned so before its first cube (#342). */
    public void enableGreenFarmland() { greenFarmland = true; }

    /** Whether this world keeps its farmland green. */
    public boolean greenFarmland() { return greenFarmland; }

    /** The value of {@code earth.farmland} for real fields; it names the data they are drawn from. */
    public static final String FARMLAND_FIELDS = "fields-ftw2e-2024";

    /** Real fields on cropland (#343), or null in worlds without them. */
    @Nullable private volatile FieldRules fields;

    /** Draws the real fields on cropland, in a world pinned so before its first cube (#343). */
    public void enableFields(FieldShapes shapes, boolean online) {
        enableFields(new FieldRules.Areas() {
            @Override public FieldRules.Lookup area(double south, double west, double north, double east) {
                var area = shapes.area(south, west, north, east);
                return new FieldRules.Lookup() {
                    @Override public FieldShapes.Hit at(double latitude, double longitude) { return area.at(latitude, longitude); }
                    @Override public FieldShapes.Hit at(double latitude, double longitude, double reach) { return area.at(latitude, longitude, reach); }
                };
            }

            @Override public long replies() { return shapes.replies(); }
        }, online);
    }

    void enableFields(FieldRules.Areas areas, boolean online) {
        // What the fields lack is noted with everything else a thread lacks.
        fields = new FieldRules(areas, online, grid, new FieldRules.Noted() {
            @Override public long mark() { return lackMark(); }
            @Override public void lacks(java.util.function.BooleanSupplier good) { EarthGenerator.this.lacks(good); }
        });
    }

    /** Whether this world draws the real fields on its cropland. */
    public boolean fields() { return fields != null; }

    @Nullable FieldRules rules() { return fields; }

    /** Whether a column has room for a field's plants; false where something else is built on it. */
    protected boolean fieldsOpen(int x, int z) { return true; }

    // Fields are read for surfaces that are drawn, not for probes such as a biome search.
    @Override protected Surface placementSurface(int x, int z, int ground, int water, int slope) {
        FieldRules rules = fields;
        if (rules == null) return super.placementSurface(x, z, ground, water, slope);
        // Kept in a near column or in the tree lists, which are shared: never made without its fields.
        return rules.exact(() -> super.placementSurface(x, z, ground, water, slope));
    }

    @Override protected Surface nearSurface(int x, int z, int ground, int water, int slope) {
        lacksRoads(x, z);
        FieldRules rules = fields;
        if (rules == null) return super.nearSurface(x, z, ground, water, slope);
        return rules.near(x, z, () -> super.nearSurface(x, z, ground, water, slope));
    }

    // As on green farmland, whatever is loaded: the answer must not change or wait, so no field is asked for, and the
    // near column's cover, which has the fields, is not used.
    @Override protected Surface woodedSurface(int x, int z, int ground, int water, @Nullable Surface kept) {
        FieldRules rules = fields;
        // Only its plants are asked for, and no face adds any: the server thread asks at spawn, and must not follow cold lava flows.
        return biomeOnly(() -> rules == null ? super.woodedSurface(x, z, ground, water, kept)
                : rules.probing(() -> super.woodedSurface(x, z, ground, water, null)));
    }

    /**
     * With fields, what another thread is making for a column may wait up to {@link FieldRules#PATIENCE} for each square
     * it loads, and the server thread must not wait with it: it is told to ask again, unless every square under the column
     * and the columns beside it that it reads is in memory. Those that are not are set loading. Nor does it wait on while
     * the other is held up by a cell of the land round a town ({@link #townCell}), which may read kilometres of cover and
     * heights: this is asked again every few milliseconds of the wait, so also where the other comes to such a cell later.
     */
    @Override protected void joining(int chunkX, int chunkZ) {
        if (!"Server thread".equals(Thread.currentThread().getName())) return;
        FieldRules rules = fields;
        if (rules != null && !rules.ready((chunkX << 4) - 1, (chunkZ << 4) - 1, 18)) {
            throw new MissingTerrainException("Field shapes here are not loaded yet");
        }
        Held held = townsHeld.get((long) chunkX << 32 | chunkZ & 0xFFFFFFFFL);
        if (held != null && System.nanoTime() - held.since > TOWN_PATIENCE) throw new MissingTerrainException("The wild land round a town is not loaded yet");
    }

    @Override protected boolean farWithout(RuntimeException failure) {
        FieldRules rules = fields;
        return rules != null && rules.goesWithout(failure);
    }

    @Override protected Surface farCover(Surface near, int x, int z) {
        // A meadow's floor, on which no blades are drawn: as the levels farther out have it. The mud of a harbour lies on mud, and stays.
        if (seaFloor != null && near.top().is(Blocks.MUD) && near.under().is(Blocks.SAND) && (near.biome() == warmOcean || near.biome() == lukewarmOcean || near.biome() == ocean || near.biome() == deepLukewarmOcean || near.biome() == deepOcean || near.biome() == coldOcean || near.biome() == deepColdOcean))
            return new Surface(near.biome(), Blocks.MOSS_BLOCK.defaultBlockState(), Blocks.MOSS_BLOCK.defaultBlockState(), 0, 0, 0, 0, 0, false);
        FieldRules rules = fields;
        if (rules == null || cover == null || !FieldRules.mayHaveFarTop(near.top())) return near;
        FieldRules.Plot plot = rules.known(x, z);
        if (plot != null) return rules.far(near, plot, 0);
        FieldRules.Decided again = fieldPlot(rules, x, z);
        return again.lacked() && again.plot().soil() == null ? rules.sketched(near, x, z) : rules.far(near, again.plot(), 0);
    }

    /** A column's plot, worked out again from its surface. */
    private FieldRules.Decided fieldPlot(FieldRules rules, int x, int z) {
        int y = surfaceY(x, z), water = waterY(x, z);
        int slope = Math.abs(surfaceY(x + 1, z) - surfaceY(x - 1, z)) + Math.abs(surfaceY(x, z + 1) - surfaceY(x, z - 1));
        return rules.decided(x, z, () -> surface(x, z, y, water, slope, 1));
    }

    @Override public void farColumn(int level, int columnX, int columnZ, FarColumn out) {
        LongArrayList missing = canopyGuessed.get();
        missing.clear();
        long mark = lackMark();
        FieldRules rules = fields;
        if (rules == null) {
            super.farColumn(level, columnX, columnZ, out);
        } else {
            FieldRules.Scope was = rules.beginFar();
            boolean missed = false;
            try { super.farColumn(level, columnX, columnZ, out); }
            finally { missed = rules.endFar(was); }
            out.provisional |= missed;
        }
        noteRoads(level, columnX, columnZ);
        out.provisional |= noteCanopy(level, columnX, columnZ, missing, out.provisional);
        out.provisional |= noteLacking(level, columnX, columnZ, mark);
    }

    /** Notes a far column whose ground may have been made without the map of its roads: its corners and middle tell. */
    private void noteRoads(int level, int columnX, int columnZ) {
        if (roads == null || !roads.lacksAny()) return;
        int width = Far.width(level), x = columnX * width, z = columnZ * width;
        // The coarser levels read no roads and have nothing to wait for. The sea's floor reads them for all but the widest columns.
        if ((seaFloor == null || 1 << level > SeaFloor.STEP) && zoom(Math.max(1, level)) < RoadlessGround.FROM_ZOOM && overview(grid.groundMetresPerBlock(x + width / 2, z + width / 2), 1 << level) > (walls != null && shoreV2(1 << level) != null ? HarborWalls.LAST_OVERVIEW : BridgeWater.LAST_OVERVIEW)) return;
        for (int j = 0; j <= 2; j++) for (int i = 0; i <= 2; i++) if (lacksRoads(x + i * width / 2, z + j * width / 2)) return;
    }

    private boolean lacksRoads(int x, int z) {
        if (roads == null || !roads.lacksAny()) return false;
        GeoPoint at = grid.tryGeographic(x + 0.5, z + 0.5);
        if (at == null || !roads.lacking(at.latitude(), at.longitude())) return false;
        lacks(ROADS_LACKED);
        return true;
    }

    /** A road tile that did not come stays lacking until the world is opened again, so what was made without it goes on fitting. */
    private static final java.util.function.BooleanSupplier ROADS_LACKED = () -> true;

    @Override public void farColumnCompact(int level, int columnX, int columnZ, FarColumn out) {
        LongArrayList missing = canopyGuessed.get();
        missing.clear();
        long mark = lackMark();
        FieldRules rules = fields;
        if (rules == null) {
            super.farColumnCompact(level, columnX, columnZ, out);
        } else {
            FieldRules.Scope was = rules.beginFar();
            boolean missed = false;
            try { super.farColumnCompact(level, columnX, columnZ, out); }
            finally { missed = rules.endFar(was); }
            out.provisional |= missed;
        }
        noteRoads(level, columnX, columnZ);
        out.provisional |= noteCanopy(level, columnX, columnZ, missing, out.provisional);
        out.provisional |= noteLacking(level, columnX, columnZ, mark);
    }

    @Override public boolean farDataReady(int level, int columnX, int columnZ) {
        FieldRules rules = fields;
        boolean rest = super.farDataReady(level, columnX, columnZ);
        CanopyGuess guess = canopyGuess(level, columnX, columnZ);
        java.util.function.BooleanSupplier lacking;
        synchronized (farLacking) { lacking = farLacking.get(Far.key(level, columnX, columnZ)); }
        if (lacking != null && lacking.getAsBoolean()) {
            // Nothing near asks for a refused file again, so a column that waits for one does: for every refused file,
            // as the column may have read across a file's edge.
            if (canopy != null) canopy.askRefused();
            if (seaFloor != null || reliefV3) tiles.askUnmended();
            if (coverSlopes != null || seaFloor != null || bridges != null || (reliefV3 || plainTowns()) && cover != null) cover.askRefused();
            if (coverSlopes != null || seaFloor != null) {
                if (waterRecord != null) waterRecord.askRefused();
                // Only for parts of files, which the rivers wait for: a file that was refused whole reads dry for the session.
                if (rivers != null) rivers.source().askRefused();
            }
            rest = false;
        }
        // The canopy and the fields are each asked even when the rest is not there, so as to load.
        rest = canopyReady(guess) && rest;
        // A column that guessed only its canopy waits for no field square it may never have read.
        if (rules == null || level > FieldRules.LAST_FIELD_LEVEL || guess != null && !guess.more()) return rest;
        int width = 16 << Math.max(0, level);
        // What the column reads: itself and the trees rooted round it.
        return rules.ready((double) columnX * width - TREE_REACH, (double) columnZ * width - TREE_REACH, width + 2 * TREE_REACH) && rest;
    }

    /**
     * Fields in an edited cube show their colour from far off, as the generated ground does ({@link FieldRules#saved}).
     * Every edited cube near a player passes through here, so it asks only what a column could show: never for the
     * cube column's near column, and nothing at all for plain grass below the cube's top. Where data is missing it says
     * so through {@code lacking} and leaves the rest of the cube as it is: the far column is made again, and every
     * other column would only wait out the same missing data.
     */
    @Override public LevelChunkSection savedForFar(LevelChunkSection cube, int cubeX, int cubeY, int cubeZ, Runnable lacking) {
        FieldRules rules = fields;
        if (rules == null || cover == null) return cube;
        boolean drawn = cube.maybeHas(FieldRules::mayShow);
        if (!drawn && !cube.maybeHas(state -> state.is(Blocks.GRASS_BLOCK))) return cube;
        int y0 = cubeY << 4;
        boolean changed = false;
        for (int i = 0; i < 256; i++) {
            // Grass at the top of the cube may have a field's plant in the next one.
            if (!cube.getBlockState(i & 15, 15, i >> 4).is(Blocks.GRASS_BLOCK) && !(drawn && FieldRules.mayShow(cube, i))) continue;
            int x = (cubeX << 4) + (i & 15), z = (cubeZ << 4) + (i >> 4);
            try {
                int ground = surfaceY(x, z);
                changed |= FieldRules.saved(cube, i, ground - y0, () -> savedPlot(rules, x, z, ground, lacking), () -> rules.patch(x, z, plains));
            } catch (MissingTerrainException missing) {
                lacking.run();
                break;
            }
        }
        if (changed) cube.recalcBlockCounts();
        return cube;
    }

    /** A column's plot for a saved cube; null, with {@code lacking} told, where its field cannot be had. */
    @Nullable private FieldRules.Plot savedPlot(FieldRules rules, int x, int z, int ground, Runnable lacking) {
        FieldRules.Plot plot = rules.known(x, z);
        if (plot == null) {
            FieldRules.Scope was = rules.beginFar();
            FieldRules.Decided again;
            try { again = fieldPlot(rules, x, z); }
            finally { rules.endFar(was); }
            if (again.lacked()) {
                lacking.run();
                if (again.plot().soil() == null) return null;
            }
            plot = again.plot();
        }
        // Asked last and only for a column with a plant: with cities it takes the chunk's city plan.
        return plot.plant() == null || fieldsOpen(x, z) ? FieldRules.fitted(plot, ground) : FieldRules.Plot.NONE;
    }

    @Override public LevelChunkSection generate(int cx, int cy, int cz, List<CompoundTag> blockEntities, List<CompoundTag> entities,
            List<io.earthplatform.minecraft.cubic.CubeCodec.PendingTick<Block>> blockTicks,
            List<io.earthplatform.minecraft.cubic.CubeCodec.PendingTick<net.minecraft.world.level.material.Fluid>> fluidTicks) {
        LevelChunkSection section = super.generate(cx, cy, cz, blockEntities, entities, blockTicks, fluidTicks);
        plantFields(section, cx, cy, cz);
        return section;
    }

    @Override public LevelChunkSection generateZoom(int cx, int cy, int cz) {
        LevelChunkSection section = super.generateZoom(cx, cy, cz);
        plantFields(section, cx, cy, cz);
        return section;
    }

    private void plantFields(LevelChunkSection section, int cx, int cy, int cz) {
        FieldRules rules = fields;
        if (rules == null || cover == null || quick()) return;
        int y0 = cy << 4;
        // Most cubes hold no ground: a plant is in this cube only over ground from one block below it.
        if (y0 + 14 < lowestGround(cx, cz) || y0 - 1 > highestSurface(cx, cz)) return;
        rules.plant(section, cx, cy, cz, this::surfaceY, (i, y) -> {
            int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4);
            FieldRules.Plot plot = rules.known(x, z);
            if (plot != null && plot.plant() == null && plot.soil() != Blocks.DIRT_PATH) return FieldRules.Plot.NONE;
            int water = waterY(x, z);
            if (water != DRY && water > y) return FieldRules.Plot.NONE;
            if (plot == null) plot = fieldPlot(rules, x, z).plot();
            if (!fieldsOpen(x, z)) return FieldRules.Plot.NONE;
            // A plant at the foot of the cube cannot see its ground: none where a building or bare rock may lie there.
            if (y < y0 && (builtOver(x, y, z) || beds(x, z) != null)) return FieldRules.Plot.NONE;
            return plot;
        });
    }

    /** Whether a structure's piece covers a column's ground. */
    private boolean builtOver(int x, int y, int z) {
        for (var start : structureStarts(x >> 4, z >> 4)) {
            for (var piece : start.getPieces()) {
                var box = piece.getBoundingBox();
                if (x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ() && box.minY() <= y + 1 && box.maxY() >= y) return true;
            }
        }
        return false;
    }

    /** Imagery ground rules for this world's grid and seed, reading from any imagery source; for {@link ImageryCalibration}. */
    ImageryGround imageryGround(ImagerySource source) {
        ImageryGround made = new ImageryGround(source, grid, seed);
        if (!coarseDirt()) made.withoutCoarseDirt();
        return made;
    }

    /**
     * Blocks each way over which a slope must hold for bare rock. The 1-5 m elevation data carry
     * roads' cuts and embankments: steep for a few blocks, then flat, so they drew straight lines
     * of stone along every road. Cliffs and rocky mountainsides stay steep over this reach.
     */
    private static final int BROAD = 12;

    /** The rise per run, straight up the slope, at which dry sand slides: 34 degrees. */
    private static final double SLIDING = 0.675;

    /**
     * Whether ground is gentler than {@code limit}, counting a single block's step on flat land as flat: tested on the
     * step alone, each contour of a low coast or marsh, as the Everglades', drew a line of other ground through it.
     */
    private boolean level(double steep, double limit, int x, int z, int voxel) {
        return steep < limit || steep < 1 && voxel < BROAD && broadSteep(x, z) < limit;
    }

    /** The rise per run over {@link #BROAD} blocks each way, in the units of a column's steepness. */
    double broadSteep(int x, int z) {
        return steepOver(x, z, BROAD);
    }

    /** The true rise per run over {@link #BROAD} blocks each way, straight up the slope whichever way it faces. */
    private double gradient(int x, int z) {
        GlobalElevation dem = elevation[zoom(1)];
        return Math.hypot(dem.metres(x + 0.5 + BROAD, z + 0.5) - dem.metres(x + 0.5 - BROAD, z + 0.5),
                dem.metres(x + 0.5, z + 0.5 + BROAD) - dem.metres(x + 0.5, z + 0.5 - BROAD)) / (2 * BROAD);
    }

    /** The rise per run over {@code reach} blocks each way, in the units of a column's steepness. */
    private double steepOver(int x, int z, int reach) {
        GlobalElevation dem = elevation[zoom(1)];
        double dx = dem.metres(x + 0.5 + reach, z + 0.5) - dem.metres(x + 0.5 - reach, z + 0.5);
        double dz = dem.metres(x + 0.5, z + 0.5 + reach) - dem.metres(x + 0.5, z + 0.5 - reach);
        return (Math.abs(dx) + Math.abs(dz)) / reach / 2.4;
    }

    /**
     * How the hillside round a column rises over two blocks, in blocks, along x and z summed, {@link #BROAD} blocks each
     * way: what a real field's slope is judged by. From the zoom 12 tiles, which other rules read, at every level, so
     * that near and far agree.
     */
    private double hillside(int x, int z) {
        GlobalElevation dem = survey(WATER_ZOOM);
        double dx = dem.metres(x + 0.5 + BROAD, z + 0.5) - dem.metres(x + 0.5 - BROAD, z + 0.5);
        double dz = dem.metres(x + 0.5, z + 0.5 + BROAD) - dem.metres(x + 0.5, z + 0.5 - BROAD);
        return (Math.abs(dx) + Math.abs(dz)) / BROAD;
    }

    /**
     * Whether a low reading may be shade, as {@link EarthForestV2#shaded} has it, over {@link #BROAD} blocks each way. Read
     * from the zoom 12 tiles, and from 16-block voxels out from the level's own where those are coarser, so that the
     * horizon fetches and reads no finer elevation for it. False where the reading leaves nothing to ask.
     */
    private boolean shaded(int x, int z, double reading, int voxel) {
        if (reading < 0 || reading >= EarthForestV2.OPEN) return false;
        int far = distantCanopy.get()[2];
        int zoom = far > 0 || voxel > 8 ? Math.min(WATER_ZOOM, zoom(far > 0 ? far : Integer.numberOfTrailingZeros(voxel))) : WATER_ZOOM;
        // A stand-in reads its own level's tiles, and so is remembered by their zoom.
        if (quick()) zoom = Math.min(zoom, zoom(previewing.get()[0]));
        ColumnMemo memo = columnMemo.get();
        if (memo.shadeX == x && memo.shadeZ == z && memo.shadeZoom == zoom) return memo.shaded;
        double run = 2 * BROAD * grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        if (!(run > 0)) return false;
        GlobalElevation dem = survey(zoom);
        // The rise toward block +x and +z, turned to true east and south: a Dymaxion face lies at any angle.
        double alongX = dem.metres(x + 0.5 + BROAD, z + 0.5) - dem.metres(x + 0.5 - BROAD, z + 0.5);
        double alongZ = dem.metres(x + 0.5, z + 0.5 + BROAD) - dem.metres(x + 0.5, z + 0.5 - BROAD);
        double[] unit = grid.eastUnit(x + 0.5, z + 0.5);
        double east = alongX * unit[0] + alongZ * unit[1], south = alongZ * unit[0] - alongX * unit[1];
        memo.shaded = EarthForestV2.shaded(east / run, south / run, latitude(x, z));
        memo.shadeX = x;
        memo.shadeZ = z;
        memo.shadeZoom = zoom;
        return memo.shaded;
    }

    /** What {@link EarthForestV2} lets stand on a column mapped as forest, given its {@link #openStand}. */
    private EarthForestV2.Stand standing(int x, int z, int y, Local local, double reading, int voxel) {
        return EarthForestV2.stand(reading, shaded(x, z, reading, voxel), y - SEA, local, denseConifers(x, z, local, reading));
    }

    /**
     * Whether a dry-summer mountain carries dense conifers, as the Cascades do, by its rain or the forest type map, rather
     * than open oak, as on Spain's high plateau.
     */
    private boolean denseConifers(int x, int z, Local local, double reading) {
        if (local.zone() != ClimateZone.MEDITERRANEAN || reading < 0 || reading >= EarthForestV2.OPEN || local.temperature() >= EarthForestV2.CONIFER_MEAN) return false;
        if (local.rain() > EarthForestV2.CONIFER_RAIN) return true;
        if (forestTypes == null) return false;
        ColumnMemo memo = frayedMemo(x, z);
        double[] mix = forestMix.get();
        return memo.frayValid && forestTypes.at(memo.frayLat, memo.frayLon, mix) && mix[0] >= 0.5;
    }

    /**
     * Whether forest v2 took the trees off a column, so that other mods' stay out too: what {@link #columnSurface} itself
     * found when it made the column's surface, remembered from the last one or made again.
     */
    private boolean cleared(int x, int z) { return forestV2 && cover != null && !quick() && near(x, z).nearCleared; }

    /** Whether forest v2 grows dwarf pine on a column, by the same surface as {@link #cleared}. */
    private boolean dwarfPines(int x, int z) { return forestV2 && cover != null && !quick() && surfaceY(x, z) > SEA + EarthForestV2.DWARF_HEIGHT && near(x, z).nearDwarfPines; }

    /** The land whose own trees forest v2 grows on a column, by its ecoregion and rain. */
    private EarthRegionalWoods.Country country(int x, int z, Local local) { return EarthRegionalWoods.country(ecoregion(x, z), local.rain()); }

    /** An even roll of a column's own for which of two tree kinds it holds, 0 to 99; the same at every level that samples it. */
    private int kindRoll(int x, int z) { return (int) Math.floorMod(mix(x, 0x4B494E44L, z) >>> 20, 100); }

    /** This thread's memo, holding what forest v2 found on the column. */
    private ColumnMemo near(int x, int z) {
        int y = surfaceY(x, z), water = waterY(x, z);
        int slope = Math.abs(surfaceY(x + 1, z) - surfaceY(x - 1, z)) + Math.abs(surfaceY(x, z + 1) - surfaceY(x, z - 1));
        ColumnMemo memo = columnMemo.get();
        if (memo.nearX != x || memo.nearZ != z || memo.nearY != y || memo.nearWater != water || memo.nearSlope != slope
                || memo.nearLacked != null && !holds(memo.nearLacked))
            columnSurface(x, z, y, water, slope, 1, null);
        return memo;
    }

    /** A surface forest v2 takes the trees off, noted for {@link #cleared}. */
    private Surface opened(Surface s) {
        columnMemo.get().cleared = true;
        return EarthForestV2.treeless(s);
    }

    /** A wet wood's surface with the trees a reading leaves it. */
    private Surface stocked(Surface s, EarthForestV2.Stand stand, double reading) {
        return stand == EarthForestV2.Stand.FOREST ? EarthForestV2.thinned(s, EarthForestV2.density(reading)) : opened(s);
    }

    /** A column's surface with the given imagery, or none, having the last word; for {@link ImageryCalibration}. */
    Surface surface(int x, int z, int y, int water, int slope, int voxel, @Nullable ImageryGround imageryGround) {
        ColumnMemo memo = columnMemo.get();
        memo.floe = false;
        // Asked of this column alone: covered() says whether it is rainforest, and keeps that through any asked within.
        int atX = memo.atX, atZ = memo.atZ;
        boolean was = memo.rainforest;
        memo.atX = x;
        memo.atZ = z;
        memo.rainforest = false;
        Surface column;
        boolean floe, rainforest;
        try {
            column = columnSurface(x, z, y, water, slope, voxel, imageryGround);
            floe = memo.floe;
            rainforest = memo.rainforest;
        } finally {
            memo.atX = atX;
            memo.atZ = atZ;
            memo.rainforest = was;
        }
        column = withoutCoarseDirt(column);
        if (rainforest && column.trees() > 0 && column.top() == GRASS) column = crowns(column, x, z, voxel);
        // Last, so that no rule that makes the bed anew can lose the floe.
        return floe ? floe(column) : column;
    }

    // What shore v2 reads of this world.

    /** Shore v2's sand or rock at a dry column. */
    Surface shoreSurface(int x, int z, int y, double steep, boolean rocky, boolean dune) {
        if (rocky) return new Surface(stonyShore, STONE, STONE, 0, 0, 0, 0, 0, false);
        Local local = local(x, z, y);
        ClimateZone zone = local.zone();
        int palms = dune && y >= SEA + 2 && (zone == ClimateZone.RAINFOREST || zone == ClimateZone.TROPICAL_DRY) && local.rain() >= 700 ? 2 : 0;
        return beachSurface(x, z, local.temperature(), steep, dune, palms, modded);
    }

    /** The elevation a voxel's ground is read from; cubes read far level 1's. */
    GlobalElevation shoreElevation(int voxel) { return elevation(zoom(Math.max(1, Integer.numberOfTrailingZeros(voxel))), voxel); }
    /** Whether sand does not belong on a column: on young volcanoes, where no mod brings black sand. */
    boolean sandless(int x, int z) { return volcanic(x, z) && !modded.hasBlackSand(); }
    double metresPerBlock(double x, double z) { return grid.groundMetresPerBlock(x, z); }
    double shoreNoise(double x, double z) { return patches.getValue(x, z); }
    /** A column's own number from 0 to 1. */
    double shoreGrain(int x, int z) { return Math.floorMod(mix(x, 0x53484F52L, z), 1024) / 1024.0; }

    /**
     * Whether a box of blocks surely holds no sea as {@link #sea} finds it. Mapped water is sea only by a water sample
     * within two samples of it, so narrower water no sample meets is none; unmapped ground needs no sample, and is
     * looked for pixel by pixel.
     */
    boolean mapsNoWater(double x0, double z0, double x1, double z1, int voxel) {
        double beside = 2.0 * WATER_CELL / WATER_SAMPLES;
        for (int cz = Mth.floor((z0 - beside) / WATER_CELL); cz <= Mth.floor((z1 + beside) / WATER_CELL); cz++)
            for (int cx = Mth.floor((x0 - beside) / WATER_CELL); cx <= Mth.floor((x1 + beside) / WATER_CELL); cx++) for (long word : coverWater(cx, cz)) if (word != 0) return false;
        double south = 90, north = -90, west = 180, east = -180;
        int low = WorldCoverSource.MAX_OVERVIEW, high = 0;
        for (int j = 0; j <= 2; j++) for (int i = 0; i <= 2; i++) {
            double x = x0 + (x1 - x0) * i / 2, z = z0 + (z1 - z0) * j / 2;
            GeoPoint point = grid.tryGeographic(x, z);
            if (point == null) return false;
            south = Math.min(south, point.latitude()); north = Math.max(north, point.latitude());
            west = Math.min(west, point.longitude()); east = Math.max(east, point.longitude());
            int overview = overview(grid.groundMetresPerBlock(x, z), voxel);
            low = Math.min(low, overview); high = Math.max(high, overview);
        }
        // Across the date line the box would run round the globe.
        if (east - west > 5) return false;
        // A point's cover is read a little to one side of it.
        double beyond = 8.0 * (1 << high) / WorldCoverSource.PIXELS_PER_DEGREE;
        for (int overview = low; overview <= high; overview++) {
            int seen = cover.scanBox(south - beyond, west - beyond, north + beyond, east + beyond, overview, WorldCoverSource.NO_DATA);
            if (seen == WorldCoverSource.NO_DATA || seen == Integer.MIN_VALUE) return false;
        }
        return true;
    }

    /** Share of water among the land cover's water samples on sixteen lines out to 2048 blocks: about half on an open straight coast. */
    double openWater(double x, double z) {
        double spacing = (double) WATER_CELL / WATER_SAMPLES;
        int wet = 0;
        for (int k = 0; k < 16; k++) for (int r = 256; r <= 2048; r += 256) {
            int sx = Mth.floor((x + Math.cos(k * Math.PI / 8) * r) / spacing), sz = Mth.floor((z + Math.sin(k * Math.PI / 8) * r) / spacing);
            long[] mask = coverWater(Math.floorDiv(sx, WATER_SAMPLES), Math.floorDiv(sz, WATER_SAMPLES));
            int bit = Math.floorMod(sz, WATER_SAMPLES) * WATER_SAMPLES + Math.floorMod(sx, WATER_SAMPLES), word = bit >> 6;
            if (((mask[NO_SEA.length + word] | mask[word]) >>> (bit & 63) & 1) != 0) wet++;
        }
        return wet / 128.0;
    }

    @Nullable WorldCoverSource landCover() { return cover; }
    /** The survey the tide is held out by: one zoom for every voxel, so all see the same ground. */
    double tideMetres(double latitude, double longitude) {
        // As the survey has it off the edge of its tiles, on any grid.
        if (latitude > MercatorGrid.MAX_LATITUDE) return GlobalElevation.OPEN_OCEAN_METRES;
        double[] block = grid.toBlock(Math.max(latitude, -MercatorGrid.MAX_LATITUDE), longitude);
        return levels.metres(block[0], block[1]);
    }

    /**
     * {@link ReliefRock}'s cliff, outcrop and scree materials over a dry column's land-cover surface, before imagery;
     * heights are untouched. The cheap tests come first, so ineligible columns read no elevation.
     *
     * @param code the column's mapped cover, before any stand-in for missing data
     */
    @Nullable private Surface relieved(@Nullable Surface made, int code, Local local, int x, int z, int y, int voxel) {
        if (forestV2 && made != null && made.top() == MOSS && made.under() == DIRT) {
            // Moss on soil goes where turf would. Older worlds keep it, green amid the rock.
            Surface turf = new Surface(made.biome(), GRASS, DIRT, made.trees(), made.spruce(), made.birch(), made.grass(), made.flowers(), made.ferns(), made.broadleaf(), made.scrub());
            Surface left = relieved(turf, code, local, x, z, y, voxel);
            return left == turf ? made : left;
        }
        if (made == null || y <= SEA + 4 || !reliefTop(made.top()) || !ReliefRock.natural(code) || inTown(x, z, voxel)) return made;
        // Far voxels read their own level's coarser tiles rather than fetching fine ones over their whole square.
        int level = Integer.numberOfTrailingZeros(voxel);
        GlobalElevation dem = survey(voxel > 8 ? Math.min(WATER_ZOOM, zoom(level)) : WATER_ZOOM);
        double mpb = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        if (!(mpb > 0)) return made;
        ReliefRock.Shape shape = ReliefRock.shape((east, south) -> dem.metres(x + 0.5 + east / mpb, z + 0.5 + south / mpb), reliefV2);
        if (shape == null) return made;
        for (int k = 0; k < 8; k += 2)
            if (cover(x + (int) RING_X[k] * 12, z + (int) RING_Z[k] * 12, voxel) == WorldCoverSource.WATER) return made;
        double broad = 0.7 * patches.getValue(x / 67.0 + 151.7, z / 67.0 - 88.3) + 0.3 * patches.getValue(x / 19.0 - 37.2, z / 19.0 + 64.9);
        double kind = 0.75 * patches.getValue(x / 143.0 - 211.4, z / 143.0 + 17.6) + 0.25 * patches.getValue(x / 37.0 + 5.5, z / 37.0 - 119.1);
        int bedY = y + Mth.floor(5 * patches.getValue(x / 311.0 + 44.0, z / 311.0 + 201.0));
        return ReliefRock.apply(made, code, shape, maps == null ? EarthMaps.NO_ROCK : rock(x, z), local.rain(), local.temperature(), broad, kind, bedY);
    }

    /** The tops {@link ReliefRock#apply} can change: rock, soil and loose ground. */
    private static boolean reliefTop(BlockState top) {
        return top.is(Blocks.STONE) || top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.COARSE_DIRT) || top.is(Blocks.PODZOL)
                || top.is(Blocks.GRAVEL) || top.is(Blocks.SAND) || top.is(Blocks.RED_SAND);
    }

    private Surface columnSurface(int x, int z, int y, int water, int slope, int voxel, @Nullable ImageryGround imageryGround) {
        freshCover();
        Surface made;
        try { made = climateSurface(x, z, y, water, slope, voxel, imageryGround); }
        finally { if (roads != null) columnMemo.get().townFill = false; }
        EarthIslands.Flora flora = water != DRY ? EarthIslands.Flora.NONE : island(x, z);
        if (flora == EarthIslands.Flora.NONE || harborWall(x, z, voxel)) return made;
        Local local = local(x, z, y);
        if (local == null) return made;
        double[] mix = forestMix.get();
        ColumnMemo memo = frayedMemo(x, z);
        double needle = forestTypes != null && memo.frayValid && forestTypes.at(memo.frayLat, memo.frayLon, mix) ? mix[0] : -1;
        return EarthIslands.dress(flora, made, plantedCover(x, z, voxel, local), cities(), palmClimate(local.zone(), local.temperature()),
                local.rain(), y - SEA, needle, kindRoll(x, z), new EarthIslands.Biomes(plains, forest, jungle, savanna, windsweptSavanna, modded));
    }

    /**
     * The land cover an island column's plants go by, the one its ground was made and its trees are bounded by: a town
     * stays built-up where there are cities and is the wild land round it where there are none.
     */
    private int plantedCover(int x, int z, int voxel, Local local) {
        int code = groundCover(x, z, voxel);
        boolean built = code == WorldCoverSource.BUILT_UP || code == WorldCoverSource.BARE && inTown(x, z, voxel);
        return !built ? code : cities() ? WorldCoverSource.BUILT_UP : townWild(x, z, voxel, local);
    }

    /** Whose island plants a column has: {@code NONE} off the islands, and in worlds not pinned to them. */
    EarthIslands.Flora island(int x, int z) {
        if (!islandPlants || cover == null) return EarthIslands.Flora.NONE;
        ColumnMemo memo = columnMemo.get();
        if (memo.island != null && memo.islandX == x && memo.islandZ == z) return memo.island;
        EarthIslands.Flora flora = floraAt(x, z);
        memo.islandX = x;
        memo.islandZ = z;
        memo.island = flora;
        return flora;
    }

    private EarthIslands.Flora floraAt(int x, int z) {
        Ecoregions map = Ecoregions.get();
        if (map == null) return EarthIslands.Flora.NONE;
        int eco = ecoregion(x, z);
        ColumnMemo memo = frayedMemo(x, z);
        if (!memo.frayValid) return EarthIslands.Flora.NONE;
        double latitude = memo.frayLat, longitude = memo.frayLon;
        if (eco == 0) {
            EarthIslands.Flora flora = EarthIslands.flora(0, latitude, longitude);
            if (flora != EarthIslands.Flora.NONE) return flora;
            eco = lastNearest(map, memo, latitude, longitude);
        }
        return EarthIslands.flora(eco, latitude, longitude);
    }

    /**
     * The map's 5 km squares leave some of a small island's coast out; there the nearest square that has one tells, of
     * the rings of squares round it, and 0 where {@value #ISLAND_REACH} rings are all sea.
     */
    static int nearestEcoregion(Ecoregions map, double latitude, double longitude) {
        for (int ring = 1; ring <= ISLAND_REACH; ring++) {
            int best = 0, away = Integer.MAX_VALUE;
            for (int dz = -ring; dz <= ring; dz++) for (int dx = -ring; dx <= ring; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != ring || dx * dx + dz * dz >= away) continue;
                int eco = map.ecoregion(latitude + 0.05 * dz, longitude + 0.05 * dx);
                if (eco != 0) {
                    best = eco;
                    away = dx * dx + dz * dz;
                }
            }
            if (best != 0) return best;
        }
        return 0;
    }

    private static final int ISLAND_REACH = 3;

    /**
     * {@link #nearestEcoregion} from the middle of a place's square of the map, kept for the next column: over Greenland
     * and Antarctica the map is empty, and every column would search all the rings again.
     */
    private static int lastNearest(Ecoregions map, ColumnMemo memo, double latitude, double longitude) {
        int south = (int) Math.floor((90 - latitude) * 20), east = (int) Math.floor((longitude + 180) * 20);
        long square = (long) south << 32 | east & 0xFFFFFFFFL;
        if (memo.nearSquare != square) {
            memo.nearEcoregion = nearestEcoregion(map, 90 - (south + 0.5) / 20, (east + 0.5) / 20 - 180);
            memo.nearSquare = square;
        }
        return memo.nearEcoregion;
    }

    /** The column's surface by the mainland's rules. */
    private Surface climateSurface(int x, int z, int y, int water, int slope, int voxel, @Nullable ImageryGround imageryGround) {
        // Shore v2's sand goes first, here where forest v2's clearings are noted: a beach is none, whatever its own pixel says.
        // Marked before the sand is chosen, so what its beach lacked is remembered with the column too.
        long mark = forestV2 ? lackMark() : 0;
        EarthShoreV2 coast = cover == null || water != DRY ? null : shoreV2(voxel);
        Surface shore = coast == null ? null : harborWall(x, z, voxel) ? new Surface(stonyShore, STONE, STONE, 0, 0, 0, 0, 0, false) : coast.surface(x, z, y, slope, voxel);
        if (!forestV2) return shore != null ? shore : mappedSurface(x, z, y, water, slope, voxel, imageryGround);
        ColumnMemo memo = columnMemo.get();
        memo.cleared = memo.dwarfPines = false;
        Surface made = shore != null ? shore : mappedSurface(x, z, y, water, slope, voxel, imageryGround);
        if (voxel == 1 && !quick()) {
            memo.nearX = x;
            memo.nearZ = z;
            memo.nearY = y;
            memo.nearWater = water;
            memo.nearSlope = slope;
            memo.nearLacked = testsSince(mark);
            memo.nearCleared = memo.cleared;
            memo.nearDwarfPines = memo.dwarfPines;
        }
        return made;
    }

    private Surface mappedSurface(int x, int z, int y, int water, int slope, int voxel, @Nullable ImageryGround imageryGround) {
        FieldRules farming = fields;
        if (farming != null) farming.newSurface();
        if (mercator == null && grid.tryGeographic(x + 0.5, z + 0.5) == null) {
            return new Surface(deepOcean, GRAVEL, GRAVEL, 0, 0, 0, 0, 0, false);
        }
        // Relief v3 takes a lake's climate at its surface: at the bed, warmer the deeper it is, lakes froze in rings. And
        // it takes it smoothly, for what frays a forest's edge would tear a lake's ice and a river's into pieces.
        boolean lakeV3 = reliefV3 && water != DRY && water != SEA && cover != null;
        Local local = cover == null ? null : lakeV3 ? local(x, z, water, false) : local(x, z, y);
        double t = local == null ? temperature(x, z, y) : local.temperature();
        if (water != DRY && water != SEA && cover != null) {
            LakeIce.State state = lakeV3 ? frozenLake(x, z, local, voxel) : t < -2 ? LakeIce.State.ICE : LakeIce.State.OPEN;
            boolean frozen = state == LakeIce.State.ICE;
            Surface lake = lake(x, z, y, water, t, frozen, voxel);
            // Keep the ice and glacial-flour biomes, and the lagoon classifier, exactly as before.
            if (shoreV1 && !frozen && lake.biome() != glacialLake && lake.biome() != warmOcean) lake = shoreBed(lake, x, z, water - y, t, slope / 2.4, false, false, 0, voxel);
            if (lake.biome() == warmOcean && seaFloor != null) {
                double reefs = reefShare(x, z, water - y, water, t);
                if (!reefs(local) && reefs == 0) lake = lukewarm(lake);
                // A lagoon at the sea's own level has the sea's reefs and seagrass.
                if (shoreV1) lake = shoreBed(lake, x, z, water - y, t, slope / 2.4, true, false, reefs, voxel);
            }
            columnMemo.get().floe = state == LakeIce.State.FLOE;
            return lake;
        }
        if (water != DRY) {
            double reefs = seaFloor == null ? 1 : reefShare(x, z, water - y, water, t);
            return seaSurface(x, z, water - y, t, slope / 2.4, reefs(local), reefs, voxel);
        }
        // Summed block steps over two blocks each way, as a rough rise per run.
        double steep = slope / 2.4;
        int steps = slope;
        if (steep > 0.6 && voxel < BROAD) {
            double broad = broadSteep(x, z);
            // Steep only over a few blocks, as at a road cut, embankment or ditch: ground, not bare rock. Sand slides from 34 degrees
            // on, so on dunes all that is no steeper is sand: the ledges their ground has where it passes for a canyon's drew lines of rock.
            if (broad < 0.55 || dunes(x, z) && gradient(x, z) < SLIDING) {
                steep = 0.6;
                slope = 1;
            }
        }
        ModdedBiomes modded = this.modded;
        long r = mix(x, 7, z);
        int roll = (int) Math.floorMod(r, 100);
        // Marsh and mangrove coasts, as on a delta, run down to the water as marsh, not a strip of beach sand.
        EarthShoreV2 coast = local == null ? null : shoreV2(voxel);
        if (coast == null && y <= SEA + 2 && voxel < SHORE_VOXEL && nearSea(x, z, voxel)) {
            int shoreCover = local == null ? WorldCoverSource.NO_DATA : cover(x, z, voxel);
            boolean shoreMarsh = local != null && (marshy(shoreCover)
                    || (shoreCover == WorldCoverSource.WATER || shoreCover == WorldCoverSource.NO_DATA)
                    && marshyFallback(x, z, voxel, shoreCover) != WorldCoverSource.NO_DATA);
            if (!shoreMarsh) {
                if (steep > 1) return new Surface(stonyShore, STONE, STONE, 0, 0, 0, 0, 0, false);
                return beachSurface(x, z, t, steep, false, 0, modded);
            }
        }
        if (local != null) {
            int code = groundCover(x, z, voxel);
            // It may be the paved ground of a town.
            if (code == WorldCoverSource.NO_DATA && plainTowns()) code = lateCover(x, z, voxel);
            int mapped = code;
            boolean built = code == WorldCoverSource.BUILT_UP || code == WorldCoverSource.BARE && inTown(x, z, voxel);
            // Where nobody waters it, the edge of a town and the sides of a freeway are the desert they lie in.
            boolean dry = local.rain() < (plainTowns() ? DRY_RAIN : 300);
            if (built && cities() && !(dry && plainTowns() && !quick() && !townDense(x, z, voxel))) {
                // Leave mapped green spaces alone. Break up developed ground with planted verges and paving.
                if (voxel >= 8 && !(plainTowns() && voxel == 8)) {
                    BlockState ground = (dry ? Blocks.SMOOTH_SANDSTONE : Blocks.ANDESITE).defaultBlockState();
                    return new Surface(plains, ground, STONE, 0, 0, 0, 0, 0, false);
                }
                if (plainTowns()) {
                    // The plots of the houses lie over this, so here are the lots, yards and aprons of no house, and the edge of a town.
                    // Nothing that ores and pockets of dirt grow into, as they do into andesite.
                    return quick() || townDense(x, z, voxel) ? new Surface(plains, (dry ? Blocks.GRAVEL : Blocks.LIGHT_GRAY_CONCRETE).defaultBlockState(), STONE, 0, 0, 0, 0, 0, false)
                            : new Surface(plains, GRASS, DIRT, 0, 0, 0, voxel == 8 ? 0 : 40, voxel == 8 ? 0 : 46, false);
                }
                double green = patches.getValue(x / 38.0, z / 38.0)
                        + .32 * patches.getValue(x / 10.0, z / 10.0);
                if (green > (local.rain() < 300 ? .25 : -.08)) {
                    Surface garden = forest(local, green, x, z, y, voxel, modded);
                    Surface planted = new Surface(plains, GRASS, DIRT, Math.min(10, garden.trees()), garden.spruce(),
                            garden.birch(), 70, 110, false, garden.broadleaf());
                    return forestV2 ? ownKinds(planted, true, TOWN_TREES, x, z, local) : planted;
                }
                BlockState pavement = (roll < 12 ? Blocks.ANDESITE : Blocks.SMOOTH_STONE).defaultBlockState();
                return new Surface(plains, pavement, STONE, 0, 0, 0, 0, 0, false);
            }
            if (roads != null) columnMemo.get().townFill = built;
            if (built) code = townWild(x, z, voxel, local);
            // Nobody farms it or plants it: scrub and grass as round it, or bare ground.
            if (built && cities() && code != WorldCoverSource.SHRUBLAND && code != WorldCoverSource.GRASSLAND) code = WorldCoverSource.BARE;
            if (coast != null) code = coast.behind(code, x, z, y, voxel, local.rain(), local.temperature());
            Surface covered = code == WorldCoverSource.NO_DATA ? null : covered(code, x, z, y, local, steep, roll, slope, voxel, modded);
            if (covered == null) {
                // Never turn an offshore WATER/NO_DATA reef or DEM speck beside the sea into typical() forest,
                // but exempt marsh/mangrove estuaries and river deltas from beach sand patches without
                // overriding inland/high-elevation NO_DATA columns (e.g. steep Pantanal uplands).
                boolean coastalFallback = (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA)
                        && (y <= SEA + 4 && (voxel < SHORE_VOXEL && nearSea(x, z, voxel) || seaWithin(x, z, 32, voxel))
                        || y <= SEA + 8 && voxel < SHORE_VOXEL && !quick() && seaSurrounded(x, z));
                int marsh = coastalFallback ? marshyFallback(x, z, voxel, code) : WorldCoverSource.NO_DATA;
                if (coastalFallback && marsh == WorldCoverSource.NO_DATA) {
                    covered = steep > 0.8 ? new Surface(stonyShore, STONE, STONE, 0, 0, 0, 0, 0, false)
                            : beachSurface(x, z, t, steep, false, 0, modded);
                } else {
                    boolean seaCover = code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA;
                    code = marsh != WorldCoverSource.NO_DATA ? marsh : typical(local.zone());
                    covered = covered(code, x, z, y, local, steep, roll, slope, voxel, modded);
                    // A sea stack or islet the cover sees only as sea keeps the ground the climate gives it but grows no trees
                    // (#246: a lone jungle tree stood on one off Guam): the cover saw no wood there.
                    if (seaCover && covered != null && covered.trees() > 0 && marsh == WorldCoverSource.NO_DATA && seaStack(x, z, y, voxel))
                        covered = new Surface(covered.biome(), covered.top(), covered.under(), 0, covered.spruce(), covered.birch(),
                                covered.grass(), covered.flowers(), covered.ferns(), covered.broadleaf(), covered.scrub());
                }
            }
            if (roads != null) columnMemo.get().townFill = false;
            boolean highland = reliefV3 && tropicalHighland(local, x, z);
            if (highland && covered != null && !built) covered = highlandTurf(covered, code);
            // Layered country already shows its own beds, so relief rock stays off it.
            Strata.Layers rock = quick() ? null : beds(x, z);
            boolean lone = rock != null && reliefV3 && columnMemo.get().lone;
            if ((reliefV1 || reliefV2) && rock == null && !built) covered = relieved(covered, mapped, local, x, z, y, voxel);
            // Asked before the imagery, which turns dry-looking grass to soil but leaves the pines near by standing on it.
            boolean mat = forestV2 && covered != null && (voxel >= EarthRegionalWoods.FLAT_MATS || quick()) && matAt(covered, x, z);
            // Imagery has the last word on bare ground and how thick plants grow, except where towns and
            // roads were taken out: there it shows buildings and asphalt, not the wild land put in their place.
            // A field's plants stand on grass: imagery that turned it to soil would take them off, as it cannot with farmland.
            Surface ground = imageryGround == null || built || farming != null && farming.standsOnGrass(x, z) ? covered
                    : imageryGround.apply(covered, code, x, z, local.zone(), steep, voxel, (mix(x, 0x494D47L, z) >>> 11) * 0x1.0p-53);
            if (reliefV3 && !(highland && code != WorldCoverSource.BARE) && rock == null && ground != null) ground = summerDrySoil(ground, code, local, x, z, voxel);
            if (reliefV3 && rock == null && ground != null && !built) {
                if (code == WorldCoverSource.TREE_COVER && ground.top() == PODZOL && ground.broadleaf() != Tree.SEQUOIA && local.zone() == ClimateZone.MEDITERRANEAN)
                    ground = new Surface(ground.biome(), MountainGround.duff(patches::getValue, x, z, voxel), ground.under(), ground.trees(), ground.spruce(), ground.birch(), ground.grass(), ground.flowers(), ground.ferns(), ground.broadleaf(), ground.scrub());
                ground = alpineTurf(ground, code, local, x, z, y, steep, roll, slope, voxel, modded);
                Surface cliff = seaCliff(ground, code, local, x, z, y, voxel);
                // A cliff of basalt is done, and no lava ground. Whoever asks only for the biome gets no faces, for a cold flow costs far too much. They
                // change it in one place: a dry island's shrubland has a mod's dryland biome by its coarse dirt, and is told so even where lava lies there instead.
                ground = cliff != ground && cliff.top() == BASALT || columnMemo.get().biomeOnly ? cliff : faces(cliff, code, local, x, z, steps, voxel);
            }
            Surface dressed = lone && ground.under() != modded.driedSalt && standsOut(x, z, y) ? wall(ground, rock.at(y), badlands)
                    : dressed(rock, ground, modded.driedSalt, y, rock != null && reliefV3 ? stepped(steep, voxel) : steep, voxel);
            // Laid last, on soil: where a face, the strata or the imagery show rock no pine stands near by either.
            return mat && RegionalTrees.matSoil(dressed.top()) ? flatMat(dressed) : dressed;
        }
        if (t < -8) {
            BlockState top = steep > 1.4 ? STONE : SNOW_BLOCK;
            return new Surface(steep > 0.9 ? frozenPeaks : snowySlopes, top, STONE, 0, 0, 0, 0, 0, false);
        }
        if (t < -3) {
            BlockState top = steep > 0.9 ? STONE : steep > 0.6 && roll < 50 ? GRAVEL : t < -6 && roll < 30 ? SNOW_BLOCK : GRASS;
            return new Surface(steep > 0.9 ? stonyPeaks : meadow, top, top == GRASS ? DIRT : STONE, 0, 0, 0, 220, 300, false);
        }
        double wet = wetness(x, z);
        BlockState top = steep > 1.15 ? STONE : steep > 0.8 ? (roll < 50 ? STONE : roll < 70 ? COARSE_DIRT : GRASS) : GRASS;
        Holder<Biome> b;
        int trees, spruce, birch, grass, flowers;
        boolean ferns = false;
        if (t < 3) { b = wet > 0.35 ? oldTaiga : taiga; trees = 75; spruce = 10; birch = 0; grass = 120; flowers = 125; ferns = true; }
        else if (t < 11) {
            if (wet < -0.45) { b = plains; trees = 8; spruce = 3; birch = 1; grass = 220; flowers = 240; }
            else { b = forest; trees = wet > 0.2 ? 80 : 65; spruce = wet > 0.2 ? 6 : 5; birch = 2; grass = 90; flowers = 130; }
        } else if (t < 19) {
            if (wet < -0.45) { b = plains; trees = 10; spruce = 0; birch = 1; grass = 220; flowers = 240; }
            else if (wet < -0.1) { b = plains; trees = 25; spruce = 0; birch = 2; grass = 200; flowers = 230; }
            else { b = forest; trees = wet > 0.3 ? 85 : 75; spruce = 0; birch = wet > 0.3 ? 3 : 2; grass = 90; flowers = 130; }
        } else {
            if (wet < -0.5) {
                BlockState sand = steep > 1.15 ? SANDSTONE : SAND;
                return new Surface(desert, sand, SANDSTONE, 0, 0, 0, 0, 0, false);
            }
            if (wet < -0.15) { b = savanna; trees = 8; spruce = 0; birch = 0; grass = 260; flowers = 262; }
            else if (wet > 0.35) { b = jungle; trees = 85; spruce = 0; birch = 0; grass = 150; flowers = 160; }
            else { b = plains; trees = 25; spruce = 0; birch = 1; grass = 220; flowers = 240; }
        }
        if (top != GRASS || slope > 6) trees = 0;
        return new Surface(b, top, top == GRASS || top == COARSE_DIRT ? DIRT : STONE, trees, spruce, birch, grass, flowers, ferns);
    }

    /** Ocean biome and sediment from climate and depth; southern freezing seas keep their bear-free biome. */
    Surface oceanSurface(int x, int z, int depth, double t) {
        // Warm seas are turquoise only over reefs and shallows; deeper water is dark blue, as from above.
        // The depths that part them wander by several blocks, and warm shallows turn lukewarm before they
        // turn deep: cut at one depth, the bed's steps drew hard-edged navy boxes in turquoise lagoons.
        // No polar bears in the south: the Southern Ocean is cold ocean, iced over by iced() as frozen ocean is.
        double deep = depth + seaWobble(x, z);
        Holder<Biome> b = t < -2 && latitude(x, z) > -50 ? frozenOcean : t < 6 ? (deep > 40 ? deepColdOcean : coldOcean)
                : t > 15 ? (deep > (t > 21 ? 2 * SHALLOWS : 40) ? deepLukewarmOcean : t > 21 && deep <= SHALLOWS ? warmOcean : lukewarmOcean)
                : deep > 40 ? deepOcean : ocean;
        // Freezing shallows at either pole keep dark sediment, including open water between ice floes.
        BlockState floor = t >= -2 && depth < 30 ? SAND : GRAVEL;
        return new Surface(b, floor, floor, 0, 0, 0, 0, 0, false);
    }

    /** The sea's biome and floor at a depth. @param warm whether winters are warm @param reefs {@link #reefShare} */
    Surface seaSurface(int x, int z, int depth, double t, double slope, boolean warm, double reefs, int voxel) {
        Surface ocean = oceanSurface(x, z, depth, t);
        // A lagoon over a bed nobody measured has no shallows to tell: one sheet of water has one color.
        if (ocean.biome() == warmOcean && (!warm && reefs == 0 || lakeLevels != null && voxel <= LAKE_VOXEL && !quick() && foundLake(x, z, Math.max(voxel, COLOR_REACH)).unmeasured())) ocean = lukewarm(ocean);
        return shoreV1 && t >= -2 ? shoreBed(ocean, x, z, depth, t, slope, true, true, reefs, voxel) : ocean;
    }

    /** Blocks across within which a column with water of no lake, as the river map's along a bank, has the color of the lagoon beside it. */
    private static final int COLOR_REACH = 16;

    /** Mean of the coldest quarter, in degrees, of a warm sea. */
    private static final double REEF_WINTER = 18.2;

    /**
     * Whether winters are mild enough for a warm sea, in worlds pinned to the sea's floor; others go by the year's mean alone. The coldest
     * quarter is estimated as {@link #mangroveClimate} does: 22 degrees off Key West and 19 off Naples, but 17 at Tampa Bay and
     * Clearwater. Where corals grow in it is for {@link #reefShare} to say.
     */
    boolean reefs(@Nullable Local local) {
        return seaFloor == null || local == null || 2 * local.temperature() - local.warmest() >= REEF_WINTER;
    }

    private final ThreadLocal<ReefWaters.Spot> reefAt = ThreadLocal.withInitial(ReefWaters.Spot::new);

    /** How good a place's sea is for reefs, 0 to 1: warm the whole year and clear ({@link ReefWaters}). Only in worlds pinned to the sea's floor. */
    double reefShare(int x, int z) {
        // The climate at the sea's surface, unfrayed: the floor and what grows on it ask apart, and must hear the same.
        return reefShare(x, z, local(x, z, SEA, false));
    }

    private double reefShare(int x, int z, Local local) {
        double mild = ReefWaters.mild(local.temperature(), local.warmest());
        return mild == 0 ? 0 : mild * reefWaters.clear(x + 0.5, z + 0.5, local.warmest(), reefAt.get());
    }

    /**
     * {@link #reefShare} at a column of water, 0 where the cold, the depth or the water's level rules coral out. Its floor and what grows on it
     * both ask here. @param t the year's mean there, frayed or not: far under what coral needs the climate is not asked again
     */
    private double reefShare(int x, int z, int depth, int water, double t) { return reefDepth(depth, water, t) ? reefShare(x, z) : 0; }

    private static boolean reefDepth(int depth, int water, double t) { return t > 12 && depth <= SeaLife.REEF_FOOT && Math.abs(water - SEA) <= 1; }

    /** Blocks from the shore within which no coral grows, and from which nothing hinders it: surf and sand, and every harbour and canal. */
    private static final double SURF = 40, OFF_SHORE = 110;
    private final ThreadLocal<double[]> reefFalls = ThreadLocal.withInitial(() -> new double[2]);

    /** {@link SeaLife#reef} at a column of the sea, by its {@link #reefShare}: over 0 where coral stands. */
    private double reef(int x, int z, int depth, double share, int voxel) {
        if (share == 0 || depth < SeaLife.REEF_TOP || depth > SeaLife.REEF_FOOT) return Double.NEGATIVE_INFINITY;
        SeaFloor.Spot at = seaFloorAt(x, z, voxel);
        share *= SeaFloor.ramp(at.shore, SURF, OFF_SHORE);
        if (share == 0) return Double.NEGATIVE_INFINITY;
        double[] falls = reefFalls.get();
        falls[0] = falls[1] = 0;
        // Columns wider than a spur show none.
        if (voxel <= 8) seaFloor.falls(x + 0.5, z + 0.5, at, falls);
        return SeaLife.reef(patches::getValue, x, z, depth, share, falls[0], falls[1]);
    }

    private int coralKind(int x, int z) { return SeaLife.kind(patches::getValue, x, z, mix(x, 0x434F52L, z)); }

    /** Kelp stands no deeper than this, in blocks: below it is too dark for its young. */
    private static final int KELP_FOOT = 25;

    /** {@link ReefWaters#clean} at a column of the sea. Its floor and what grows on it both ask here, and at every far level. */
    double clean(int x, int z) { return clean(x, z, null, Double.POSITIVE_INFINITY); }

    /** The year's mean, in degrees, frayed or not, up to which the climate is not asked about {@link ReefWaters#banks}: far under what they need. */
    private static final double NO_BANKS = 14;

    /**
     * @param local the climate at the sea's surface there, unfrayed, if it is known
     * @param t     the year's mean there, frayed or not
     */
    private double clean(int x, int z, @Nullable Local local, double t) {
        return reefWaters.clean(x + 0.5, z + 0.5, () -> {
            if (t <= NO_BANKS) return 0;
            Local there = local != null ? local : local(x, z, SEA, false);
            return ReefWaters.banks(there.temperature(), there.rain());
        }, reefAt.get());
    }

    /** A lagoon that stands over the sea has neither harbour nor tide. What can fill it with mud is a great river. */
    private double lagoonClean(int x, int z) { return 1 - reefWaters.mud(x + 0.5, z + 0.5); }

    /** Blocks from the shore within which a beach's sand goes on under the water, and from which there is none of it. */
    private static final double STRAND = 30, OFF_STRAND = 75;
    /** The same by depth: the sand thins out from the one, and ends at the other. */
    private static final int STRAND_FALLS = 5, STRAND_FOOT = 9;

    /** How much of a soft floor is sand, by {@link #clean} there, which has to be asked first: {@link ReefWaters#sand}, and the strip along a beach. */
    double sand(int x, int z, int depth, double clean, int voxel) {
        ReefWaters.Spot at = reefAt.get();
        double sand = reefWaters.sand(x + 0.5, z + 0.5, clean, at);
        if (sand == 1 || depth >= STRAND_FOOT) return sand;
        double beach = reefWaters.beach(x + 0.5, z + 0.5, at) * (1 - SeaFloor.ramp(depth, STRAND_FALLS, STRAND_FOOT));
        return beach <= sand ? sand : Math.max(sand, beach * (1 - SeaFloor.ramp(seaFloorAt(x, z, voxel).shore, STRAND, OFF_STRAND)));
    }

    /** Chance of seagrass in thousandths on mud: short tufts here and there, and only where the water is so shallow that light comes through it. */
    private static int tufts(int depth, double meadow) { return depth == 2 ? (int) (10 + 60 * meadow) : 0; }

    @Override @Nullable protected SeaLife.Growth seaLife(Surface surface, int x, int z, int depth, int water) {
        Holder<Biome> biome = surface.biome();
        if (seaFloor == null || !shoreV1 || biome == glacialLake) return null;
        // A river at the sea's level by the sea is its mouth, with the tide and the mud in it. A lake or a river farther inland may stand as high.
        if (biome == frozenRiver) return null;
        if (biome == river)
            return Math.abs(water - SEA) > 1 || !besideSea(x, z) ? null : new SeaLife.Growth(-1, 0, tufts(depth, SeaLife.meadow(patches::getValue, x, z, depth, Double.NEGATIVE_INFINITY)), 0);
        // Neither coral nor anything else grows in water one block deep.
        if (depth < 2) return BARE;
        Local local = local(x, z, SEA, false);
        double reef = reef(x, z, depth, reefDepth(depth, water, local.temperature()) ? reefShare(x, z, local) : 0, 1);
        // The floor says where: coral stands on coral.
        if (reef > 0 && surface.top().is(SeaLife.coralBlock(coralKind(x, z)).getBlock()))
            return new SeaLife.Growth(SeaLife.height(patches::getValue, x, z, depth, reef), coralKind(x, z), 0, 0);
        double meadow = SeaLife.meadow(patches::getValue, x, z, depth, reef), stand = depth > KELP_FOOT ? 0 : SeaLife.kelp(patches::getValue, x, z, depth);
        if (meadow == 0 && stand == 0 && depth > 20) return BARE;
        double clean = water == SEA ? clean(x, z, local, local.temperature()) : lagoonClean(x, z), mud = (1 - clean) * tufts(depth, meadow);
        if (stand > 0) stand *= clean * reefWaters.kelp(x + 0.5, z + 0.5, local.warmest(), reefAt.get());
        return new SeaLife.Growth(-1, 0, (int) (clean * SeaLife.seagrass(depth, reef, meadow) + mud), (int) (KELP * stand * (1 - clean * meadow)));
    }

    private static final SeaLife.Growth BARE = new SeaLife.Growth(-1, 0, 0, 0);
    /** Chance of kelp in the middle of a stand, in thousandths. */
    private static final int KELP = 400;

    /** Warm sea without reefs: in the warm ocean's biome corals are planted. */
    private Surface lukewarm(Surface sea) { return new Surface(lukewarmOcean, sea.top(), sea.under(), 0, 0, 0, 0, 0, false); }

    /**
     * Substrate changes only: sea zero, drainage, biome water colours and ice remain authoritative.
     *
     * @param sea whether the water is the sea's own, and not a lagoon's that stands over it
     */
    private Surface shoreBed(Surface surface, int x, int z, int depth, double t, double slope, boolean salt, boolean sea, double reefs, int voxel) {
        double patch = patches.getValue(x / 71.0 + 13.1, z / 71.0 - 7.3);
        ShoreRules.Bed bed = ShoreRules.bed(salt, depth, t, slope, patch);
        if (salt && seaFloor != null && (bed == ShoreRules.Bed.REEF || bed == ShoreRules.Bed.SAND)) {
            double reef = reef(x, z, depth, reefs, voxel);
            if (reef > 0) return new Surface(surface.biome(), SeaLife.coralBlock(coralKind(x, z)), SAND, 0, 0, 0, 0, 0, false);
            bed = ShoreRules.Bed.SAND;
            double meadow = SeaLife.meadow(patches::getValue, x, z, depth, reef), clean = sea ? clean(x, z, null, t) : lagoonClean(x, z), sand = sea && clean < 1 ? sand(x, z, depth, clean, voxel) : clean;
            if (sand < 1) bed = ShoreRules.silt(bed, depth, 1 - sand, patches.getValue(x / 310.0 + 4.1, z / 310.0 - 15.3), patch, patches.getValue(x / 29.0 - 5.7, z / 29.0 + 11.9));
            if (clean * meadow > 0.6) {
                // Dense seagrass holds mud, on the sand below. Far columns draw no blades: moss has their colour there, so that a meadow is green from afar too.
                if (voxel == 1) return new Surface(surface.biome(), MUD, SAND, 0, 0, 0, 0, 0, false);
                BlockState moss = Blocks.MOSS_BLOCK.defaultBlockState();
                return new Surface(surface.biome(), moss, moss, 0, 0, 0, 0, 0, false);
            }
        }
        BlockState floor = switch (bed) {
            case ROCK -> STONE;
            case GRAVEL -> GRAVEL;
            case MUD -> MUD;
            case CLAY -> CLAY;
            case SAND -> SAND;
            // Worlds pinned to the sea's floor have had theirs above.
            case REEF -> switch ((int) Math.floorMod(mix(Math.floorDiv(x, 7), 101, Math.floorDiv(z, 7)), 3)) {
                case 0 -> Blocks.BRAIN_CORAL_BLOCK.defaultBlockState();
                case 1 -> Blocks.TUBE_CORAL_BLOCK.defaultBlockState();
                default -> Blocks.HORN_CORAL_BLOCK.defaultBlockState();
            };
        };
        // Regional sands are optional registered blocks, as on the adjacent beach.
        if (salt && bed == ShoreRules.Bed.SAND && depth <= 24 && maps != null) {
            int rock = rock(x, z);
            if (modded.hasBlackSand() && (volcanic(x, z) || EarthMaps.volcanic(rock))) floor = modded.blackSand;
            else if (modded.hasWhiteSand() && t > 22 && rock == EarthMaps.CARBONATE) floor = modded.whiteSand;
        }
        // Coral is a living surface only; its supporting layer stays mineral.
        return new Surface(surface.biome(), floor, bed == ShoreRules.Bed.REEF ? SAND : floor, 0, 0, 0, 0, 0, false);
    }

    /** Harbours and bays are often shallower than any sea of vanilla's. */
    @Override protected boolean drownsStructures() { return seaFloor != null; }

    /** Whether structures keep clear of real places. */
    public boolean keepsStructuresClear() { return false; }

    /** Whether a search for a structure on the server thread is told only what is known by then: it takes a map of the place, or the floor under all of a wreck. */
    boolean searchesAside(net.minecraft.world.level.levelgen.structure.Structure structure) {
        return keepsStructuresClear() || drownsStructures() && liesInTheSea(structure);
    }

    /** How often a search found nothing while a place that the world has a say in was not known. */
    private final java.util.concurrent.atomic.AtomicInteger unsureSearches = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Changes with every such search, so that who was told of none can know, and ask again for nothing. Not with a search for
     * what the world has no say in: that reads the ground on the server thread, as it always did, and once is enough.
     */
    int unsureSearches() { return unsureSearches.get(); }

    @Override public net.minecraft.core.BlockPos locate(java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> structure, int x, int z, int radius) {
        Located found = search(structure, x, z, radius);
        if (found.at() == null && found.waiting()) unsureSearches.incrementAndGet();
        return found.at();
    }

    @Override protected boolean underwaterPlants(Surface surface, int x, int z) {
        if (!super.underwaterPlants(surface, x, z)) return false;
        // Lily pads and weed in the leads between floes, or on a lake that is ice for most of the year, are out of place.
        if (reliefV3 && cover != null && (surface.biome() == river || surface.biome() == glacialLake)) {
            int water = waterY(x, z);
            return water == DRY || water == SEA || local(x, z, water, false).temperature() >= 0;
        }
        if (surface.biome() != coldOcean && surface.biome() != deepColdOcean) return true;
        // Ice covers only part of a freezing sea. Its open channels should not become kelp/seagrass beds.
        double t = cover == null ? temperature(x, z, SEA) : local(x, z, SEA).temperature();
        return t >= -2;
    }

    /**
     * Lakes and rivers freeze over wherever their biome freezes; the sea freezes in floes, more of
     * it the colder the coast, until it is closed pack ice in the high Arctic and off Antarctica.
     */
    @Override protected boolean iced(Surface surface, int x, int z) {
        if (surface.scrub() && (surface.biome() == river || surface.biome() == glacialLake)) return true;
        boolean southern = (surface.biome() == coldOcean || surface.biome() == deepColdOcean) && latitude(x, z) < -50;
        if (!southern && !super.iced(surface, x, z)) return false;
        if (surface.biome() != frozenOcean && !southern) return true;
        double t = cover == null ? temperature(x, z, SEA) : local(x, z, SEA).temperature();
        double share = Mth.clamp((-t - 1) / 10, 0, 1);
        double floes = patches.getValue(x / 53.0 + 91.3, z / 53.0 - 17.7) * 0.75 + patches.getValue(x / 13.0 - 40.1, z / 13.0 + 8.3) * 0.25;
        return floes < share * 2 - 1;
    }

    /** Depth of warm sea, in blocks, to which it is reef and shallows, before it turns lukewarm and then, at twice this, deep. */
    private static final int SHALLOWS = 13;

    /** Blocks added to a sea column's depth before its biome is picked, so depth bands wander rather than follow the bed's steps. */
    private double seaWobble(int x, int z) {
        return (warpX.getValue(x / 97.0, z / 97.0) + 0.4 * warpZ.getValue(x / 41.0, z / 41.0)) * 4;
    }

    /** A lake or river bed: sand by the shore, then gravel, clay or mud further out. */
    private Surface lake(int x, int z, int y, int water, double t, boolean frozen, int voxel) {
        int depth = water - y;
        long r = mix(x, 11, z);
        // Shallow tropical ponds, such as the Mekong delta's, are mostly muddy rather than rimmed with bright sand.
        BlockState floor = depth <= 2 ? (t < 4 ? GRAVEL : t > 20 && patches.getValue(x / 90.0 + 3.3, z / 90.0 - 8.1) > -0.3 ? MUD : SAND) : switch ((int) Math.floorMod(r, 5)) {
            case 0 -> CLAY; case 1 -> SAND; default -> GRAVEL; };
        if (depth > 8 && patches.getValue(x / 19.0, z / 19.0) > 0.2) floor = MUD;
        // Tropical lagoons behind a reef, as at Bora Bora, are clear turquoise sea over sand, not river water.
        if (t > 20 && water <= SEA + 24 && lagoon(x, z, water, voxel)) return new Surface(warmOcean, SAND, SAND, 0, 0, 0, 0, 0, false);
        if (frozen) return new Surface(frozenRiver, floor, floor, 0, 0, 0, 0, 0, false);
        return new Surface(glacial(x, z, water, t) ? glacialLake : river, floor, floor, 0, 0, 0, 0, 0, false);
    }

    /**
     * An open lake's column with a floe on it. It keeps the lake's biome, which is stored four blocks at a time: the
     * frozen river's would colour the water round every floe dark, and its leads would freeze over. The mark for
     * {@link #iced} is {@code scrub}, as {@link Surface} says.
     */
    private static Surface floe(Surface open) {
        return new Surface(open.biome(), open.top(), open.under(), 0, 0, 0, 0, 0, false, Tree.OAK, true);
    }

    /**
     * What ice relief v3 has on a column of a lake or river.
     *
     * @param local the climate at the water's surface, as {@link #local(int, int, int, boolean)} reads it unfrayed
     */
    LakeIce.State frozenLake(int x, int z, Local local, int voxel) {
        return LakeIce.state(patches::getValue, x, z, LakeIce.margin(local.temperature(), local.warmest()), voxel);
    }

    private final HydroCache<Boolean> glacierFed = new HydroCache<>(1 << 15, age);

    /**
     * Whether a lake is milky with glacial rock flour: one with glaciers or snowfields within about
     * eight kilometres, as Lake Louise, Moraine Lake and Pukaki have, or a cold lake high on a plateau,
     * as Namtso and the Tibetan lakes are. Judged for 128-block cells from the land cover map.
     */
    private boolean glacial(int x, int z, int water, double t) {
        if (t > 9) return false;
        if (water > SEA + 3500 && t < 3) return true;
        // One answer for each 1024-block water cell, not the blended one rock takes, so a lake is never two colours.
        return glacierCell(x >> 10, z >> 10, 1024);
    }

    /**
     * Whether glaciers or snowfields lie within about eight kilometres, judged for 128-block cells blended into their
     * neighbours along a wandering line, so the answer's edge is never a grid of squares in the rock or a lake.
     */
    private boolean glacierFed(int x, int z) {
        if (cover == null) return false;
        double fx = x / 128.0 - 0.5 + warpX.getValue(x / 83.0 + 7.1, z / 83.0) * 0.45, fz = z / 128.0 - 0.5 + warpZ.getValue(x / 83.0 + 7.1, z / 83.0) * 0.45;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz, share = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++)
            if (glacierCell(ix + i, iz + j, 128)) share += (i == 0 ? 1 - tx : tx) * (j == 0 ? 1 - tz : tz);
        return share > 0.5;
    }

    // At either resolution gx fits in 31 signed bits even at the limits of block
    // coordinates. Toggle the spare bit AFTER packing, including when gx is negative.
    static long glacierKey(int gx, int gz, int size) {
        long cell = (long) gx << 32 | gz & 0xFFFFFFFFL;
        return cell ^ (size == 128 ? 0 : 1L << 62);
    }

    /** Whether glaciers or snowfields lie within about eight kilometres of a cell's middle, for cells of 128 or 1024 blocks. */
    private boolean glacierCell(int gx, int gz, int size) {
        long key = glacierKey(gx, gz, size) ^ arrivalMark();
        // A v3 preview, of cities or of relief, reads its own overview even if a final job has already surveyed this cell.
        boolean preview = quick() && (reliefV3 || this instanceof CityEarthGenerator city && city.horizonCities());
        Boolean known = preview ? null : glacierFed.get(key);
        if (known != null) return known;
        int made = age();
        int cx = gx * size + size / 2, cz = gz * size + size / 2;
        // A quick stand-in reads the land cover at its own level's overview, and its answer is not kept.
        int quick = previewing.get()[0], voxel = quick == 0 ? 64 : 1 << quick;
        boolean fed = false;
        for (int radius = 2000; radius <= 8000 && !fed; radius *= 2)
            for (int k = 0; k < 8 && !fed; k++)
                fed = cover(cx + RING_X[k] * radius, cz + RING_Z[k] * radius, voxel) == WorldCoverSource.SNOW_AND_ICE;
        if (quick != 0) return fed;
        glacierFed.put(key, fed, made);
        return fed;
    }

    /** Whether water lies close to the open sea, as a lagoon inside a reef or a barrier island does. */
    private boolean lagoon(int x, int z, int water, int voxel) {
        // Judged from the full ground round it: a quick stand-in leaves a lagoon the colour of other water.
        if (quick()) return false;
        if (voxel >= PLAIN_VOXEL && this instanceof CityEarthGenerator city && city.horizonCities())
            return horizonLagoon(x, z, voxel);
        // The sea test first: it is judged per cell and cached, and away from coasts, as along every river of the
        // Amazon, it alone answers; reading the ring for every warm river voxel of a far column thrashed the tiles.
        if (!seaAround(x, z, Integer.numberOfTrailingZeros(voxel))) return false;
        // A lagoon is wide water: ponds and fish farms on a delta are not. Judged in full detail, as near by.
        int level = voxel == 1 ? water : waterY(x, z), wide = 0;
        int[] at = new int[2];
        for (int k = 0; k < 8; k++) {
            ground(x + (int) (RING_X[k] * 150), z + (int) (RING_Z[k] * 150), at);
            if (at[1] == level && at[0] < level) wide++;
        }
        return wide >= 5;
    }

    /** Coarse v3 colour evidence only; never calls generated ground or changes a water surface. */
    private boolean horizonLagoon(int x, int z, int voxel) {
        if (cover == null) return false;
        int level = Integer.numberOfTrailingZeros(voxel);
        GlobalElevation dem = plain[zoom(level)];
        double[] sample = new double[3];
        int shift = Math.max(SEA_AROUND_CELL, level), cx = x >> shift, cz = z >> shift;
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) level << 56 | ((long) cx & 0xFFFFFFFL) << 28 | (long) cz & 0xFFFFFFFL) ^ arrivalMark();
        Boolean near = horizonSeaAround.get(key);
        if (near == null) {
            int made = age();
            int mx = (cx << shift) + (1 << shift - 1), mz = (cz << shift) + (1 << shift - 1);
            int sea = 0;
            for (int radius = 1500; radius <= 3000 && sea < 2; radius += 1500)
                for (int k = 0; k < 8 && sea < 2; k++) {
                    int px = mx + (int) (RING_X[k] * radius), pz = mz + (int) (RING_Z[k] * radius);
                    if (horizonWater(dem, px, pz, voxel, sample) == 2) sea++;
                }
            near = sea >= 2;
            keep(horizonSeaAround, key, near, made);
        }
        if (!near) return false;
        int wide = 0, radius = Math.max(150, voxel);
        for (int k = 0; k < 8; k++) {
            if (horizonWater(dem, x + (int) (RING_X[k] * radius), z + (int) (RING_Z[k] * radius), voxel, sample) != 0) wide++;
            if (wide >= 5) return true;
            if (wide + 7 - k < 5) return false;
        }
        return false;
    }

    /** Raw LOD-matched data: 0 land, 1 mapped inland water, 2 sea. No fine hydrology or city overlay probes. */
    private int horizonWater(GlobalElevation dem, int x, int z, int voxel, double[] sample) {
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        if (point == null) return 0; // Projection gaps must not supply sea evidence.
        int code = cover.code(point.latitude(), point.longitude(), coverOverview(x, z, voxel));
        double metres = dem.sample(x + 0.5, z + 0.5, sample);
        if (sample[2] > 0.5 || (code == WorldCoverSource.NO_DATA || code == WorldCoverSource.WATER) && metres < PREVIEW_SEA
                || code == WorldCoverSource.MANGROVES && metres < -1) return 2;
        return code == WorldCoverSource.WATER ? 1 : 0;
    }

    /** Separate from full and preview hydrology; only immutable v3 LOD evidence is stored here. */
    private final RotatingCache<Long, Boolean> horizonSeaAround = new RotatingCache<>(1 << 14);

    /** As {@link HydroCache#put(long, Object, int)}. */
    private void keep(RotatingCache<Long, Boolean> cache, long key, boolean value, int made) {
        synchronized (age) { if (age.now == made) cache.put(key, value); }
    }

    /** Cells of {@link #seaAround}'s answers, by the level read and the cell; the rings are kilometres wide, so a cell's centre stands for it. */
    private final RotatingCache<Long, Boolean> seaAround = new RotatingCache<>(1 << 16);
    private final ConcurrentHashMap<Long, CompletableFuture<Boolean>> seaAroundInFlight = new ConcurrentHashMap<>();
    /** Cells of 64 blocks; far levels from 7 up, whose voxels are wider still, read their own level per voxel. */
    private static final int SEA_AROUND_CELL = 6, SEA_COARSE_LEVEL = 7;

    /**
     * Whether the sea lies 1.5 to 3 km off, in at least two directions; judged in full detail once per
     * 64-block cell, as cubes see it, and at the widest far levels once per voxel at the voxel's own level.
     */
    private boolean seaAround(int x, int z, int level) {
        int read = level >= SEA_COARSE_LEVEL ? level : 0, shift = Math.max(SEA_AROUND_CELL, read), cx = x >> shift, cz = z >> shift;
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) read << 56 | ((long) cx & 0xFFFFFFFL) << 28 | (long) cz & 0xFFFFFFFL) ^ arrivalMark();
        Boolean known = seaAround.get(key);
        if (known != null) return known;
        int made = age();
        return RotatingCache.singleFlight(seaAroundInFlight, flight(key, made), () -> {
            Boolean again = seaAround.get(key);
            if (again != null) return again;
            int mx = (cx << shift) + (1 << shift - 1), mz = (cz << shift) + (1 << shift - 1), sea = 0;
            boolean near = false;
            int[] at = new int[2];
            for (int radius = 1500; radius <= 3000 && !near; radius += 1500)
                for (int k = 0; k < 8 && !near; k++) {
                    int px = mx + (int) (RING_X[k] * radius), pz = mz + (int) (RING_Z[k] * radius);
                    if (coast != null && read == 0) farGround(coast, 0, px, pz, at);
                    else farGround(read, px, pz, at);
                    near = at[1] == SEA && ++sea >= 2;
                }
            keep(seaAround, key, near, made);
            return near;
        });
    }

    /** A column's land cover class, climate zone and ecoregion biome, for tuning reports; null without land cover. */
    @Nullable String diagnose(int x, int z) {
        if (cover == null) return null;
        Local local = local(x, z, surfaceY(x, z));
        int eco = ecoregion(x, z);
        return String.format(Locale.ROOT, "cover %d %s eco %d", cover(x, z, 1), local.zone(), eco == 0 ? 0 : Ecoregions.get().biome(eco))
                + String.format(Locale.ROOT, "|t %.0f warmest %.0f rain %.0f", local.temperature(), local.warmest(), Math.floor(local.rain() / 100) * 100);
    }

    /** The cover a zone has where the map has none: forest wherever forest grows, else its open land. */
    private static int typical(ClimateZone zone) {
        return switch (zone) {
            case HOT_DESERT, COLD_DESERT -> WorldCoverSource.BARE;
            case TROPICAL_DRY, HOT_STEPPE, MEDITERRANEAN -> WorldCoverSource.SHRUBLAND;
            case COLD_STEPPE, TUNDRA, SUBPOLAR_OCEANIC -> WorldCoverSource.GRASSLAND;
            case ICE -> WorldCoverSource.SNOW_AND_ICE;
            default -> WorldCoverSource.TREE_COVER;
        };
    }

    /** Not a WorldCover class: open parkland with scattered trees, where a town stood in the woods. */
    static final int PARKLAND = 1;

    /** Nor are these: a dry country's green river valley where a town stood in it, and parkland a mangrove coast's water does not reach. */
    static final int FLOOD_PLAIN = 2, DRY_PARKLAND = 3;

    /**
     * What a WorldCover class puts on dry ground in this climate, or null for classes that are not
     * ground cover. Steep ground stays bare rock whatever is mapped on it, and sheds its snow.
     */
    @Nullable Surface covered(int code, int x, int z, int y, Local local, double steep, int roll, int slope, int voxel) {
        return covered(code, x, z, y, local, steep, roll, slope, voxel, this.modded);
    }

    @Nullable private Surface covered(int code, int x, int z, int y, Local local, double steep, int roll, int slope, int voxel, ModdedBiomes modded) {
        ColumnMemo memo = forestV2 ? columnMemo.get() : null;
        if (memo != null) memo.dwarfPines = false;
        Surface s = groundCovered(code, x, z, y, local, steep, roll, slope, voxel, modded);
        if (memo == null || s == null || memo.dwarfPines) return s;
        // The maps mostly call dwarf pine grass or bare ground, so over the last trees it follows warmth, slope and soil instead.
        double thick = dwarfPinePatch(code, x, z, y, local, steep, s, voxel);
        if (thick > 0) return dwarfPineBelt(x, z, thick, patches.getValue(x / 31.0 + 9.4, z / 31.0 - 3.7), voxel, modded);
        // Dry gum country is one biome under its woods and between them, or rain would stop at every glade.
        if (s.biome() == savanna || s.biome() == windsweptSavanna) {
            Holder<Biome> own = EarthRegionalWoods.gumBiome(country(x, z, local), local.rain(), modded, savanna, plains);
            if (own != null) s = new Surface(own, s.top(), s.under(), s.trees(), s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(), s.broadleaf(), s.scrub());
        }
        s = withoutBrownRash(s, code, x, z, y, local);
        // Before the countries' own kinds: whether these are a rainforest's crowns is one answer for a whole wood.
        Surface unmixed = s;
        s = ownKinds(s, code == WorldCoverSource.TREE_COVER || code == PARKLAND || code == DRY_PARKLAND, treeRolls(code, y, x, z), x, z, local);
        if (code == WorldCoverSource.TREE_COVER && memo.atX == x && memo.atZ == z && rainforest(unmixed, x, z, local)
                // An island with plants of its own keeps its own woods: the rough canopy is the great rainforests'.
                && island(x, z) == EarthIslands.Flora.NONE) memo.rainforest = true;
        return s;
    }

    /** The lowest measured canopy, in metres, under which a rainforest has no crown taller than a small one. */
    private static final int LOW_CANOPY = 18;

    /**
     * Whether a wooded column is closed rainforest of the wet tropics, the Amazon's, the Congo's and Borneo's alike: its
     * canopy is parted into crowns by {@link EarthRainforest}. Countries with woods of their own, mangroves, swamps and
     * another mod's rainforests keep theirs, and so do woods on little rain that drop their leaves: where
     * {@link EarthRegionalWoods#mixed} puts oaks and acacias among the jungle, by a border tens of metres wide.
     */
    private boolean rainforest(Surface s, int x, int z, Local local) {
        if (!forestV2 || local.zone() != ClimateZone.RAINFOREST || s.broadleaf() != Tree.JUNGLE || s.trees() < 50 || s.top() != GRASS
                || !customTrees() || ModdedBiomes.isModdedBiome(s.biome()) || ModdedBiomes.isWetland(s.biome())
                || country(x, z, local) != EarthRegionalWoods.Country.NONE) return false;
        if (local.rain() >= 1475) return true;
        int eco = ecoregion(x, z);
        boolean dry = EarthForestRules.isDryWinter(local.koppen()) || eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.TROPICAL_DRY;
        return !dry || local.rain() + 75 * patches.getValue(x / 90.0 + 4.7, z / 90.0 - 11.3) >= 1400;
    }

    /** A rainforest column's surface, once every rule over the ground has had its say: imagery thins no crown away. */
    private Surface crowns(Surface s, int x, int z, int voxel) {
        EarthRainforest.Cell cell = EarthRainforest.at(seed, x, z);
        // The cell's own reading, so its every column answers alike.
        int reading = farCanopy(cell.x(), cell.z(), voxel);
        // A 4-block voxel is half a cell and shows standing crowns, with no understorey of its own.
        return EarthRainforest.column(s, cell, x, z, voxel >= 4 || quick(), reading > 0 && reading < LOW_CANOPY);
    }

    @Override protected boolean certainColumn(int x, int z) { return forestV2 && EarthRainforest.point(seed, x, z); }

    @Override protected boolean certainTree(Surface surface) { return EarthRainforest.whole(surface); }

    /** Set while a crown far off asks the planter its height: no fine data is read, and this is the forest's height. */
    private final ThreadLocal<int[]> distantCanopy = ThreadLocal.withInitial(() -> new int[] {0, 0, 0});

    /**
     * In forest v2 a far forest stands as tall as the trees nearer, for it asks the planter: the height of the tree that
     * a cell's point would grow, one to a rainforest cell, and from 8-block voxels out one to a 16-block square and kind,
     * rounded to 4 blocks, so neighbours make few faces.
     */
    @Override protected int crownHeight(Surface surface, BlockState leaves, int wx, int ground, int wz, int voxel) {
        if (!forestV2 || !customTrees()) return super.crownHeight(surface, leaves, wx, ground, wz, voxel);
        boolean crowned = EarthRainforest.marked(surface);
        int x = wx, z = wz;
        if (crowned) {
            EarthRainforest.Cell cell = EarthRainforest.at(seed, wx, wz);
            x = cell.x();
            z = cell.z();
        } else if (voxel >= 8) {
            x = (wx & ~15) + 8;
            z = (wz & ~15) + 8;
        }
        // Dwarf pine is told by the near column's own ground, which a far one does not know.
        if (!crowned && ground > SEA + EarthForestV2.DWARF_HEIGHT && EarthRegionalWoods.dwarfPines(ecoregion(x, z)))
            return super.crownHeight(surface, leaves, wx, ground, wz, voxel);
        boolean distant = quick() || voxel > 8;
        int[] asked = distantCanopy.get();
        int canopy;
        // Mountain shade as this level's own heights show it: no far crown downloads finer ones.
        asked[2] = Integer.numberOfTrailingZeros(Math.max(voxel, 1 << previewing.get()[0]));
        try {
            // From 8-block voxels out, slope is not asked, for it reads the finest heights.
            canopy = distant ? distantStand(x, z, ground, voxel) : voxel >= 8 ? modulatedCanopy(x, z, 8, ground) : modulatedCanopy(x, z, 1);
        } finally {
            asked[2] = 0;
        }
        if (!crowned && canopy < 0) return super.crownHeight(surface, leaves, wx, ground, wz, voxel);
        long roll = mix(x, 0x54524545L, z);
        Tree kind = crowned ? surface.broadleaf()
                : leaves.is(Blocks.SPRUCE_LEAVES) && surface.spruce() > 0 ? Tree.SPRUCE
                : leaves.is(Blocks.BIRCH_LEAVES) && surface.birch() > 0 ? Tree.BIRCH
                : leaves.is(Blocks.SNOW_BLOCK) ? surface.tree((int) Math.floorMod(roll >>> 16, 10)) : surface.broadleaf();
        int height;
        asked[0] = distant || voxel >= 8 ? 1 : 0;
        asked[1] = canopy;
        try {
            height = plantedHeight(surface, kind, x, ground, z, roll, canopy);
        } finally {
            asked[0] = 0;
        }
        if (height < 0) return super.crownHeight(surface, leaves, wx, ground, wz, voxel);
        return voxel >= 8 ? Math.max(1, height + 2 & ~3) : height;
    }

    /** The planter's forest height far off, from the readings loaded and without the slope and edges near by; -1 for none. */
    private int distantStand(int x, int z, int ground, int voxel) {
        double reading, height;
        Double override = standOverride;
        if (override != null) reading = height = override;
        else {
            if (canopy == null && canopyReadings == null) return -1;
            // As loadedStand reads them, the middle and then the eight round it, each once.
            int wide = Math.max(voxel, 1 << previewing.get()[0]);
            int overview = farCanopyOverview(wide * grid.groundMetresPerBlock(x, z));
            int middle = farReading(x, z, overview);
            reading = middle;
            height = tallestRound(x, z, overview, middle);
        }
        if (height < 0) return -1;
        Local local = local(x, z, ground);
        boolean closed = (height < EarthForestV2.OPEN || reading >= 0 && reading < EarthForestV2.OPEN) && closedWoodsAt(x, z, voxel, local);
        if (closed) height = Math.max(height, EarthRegionalWoods.RAINFOREST_STAND);
        if (height == 0) return 0;
        return shaped(height, reading, closed, x, z, local, voxel, 0.0, 0);
    }

    /** {@link #farStand} where there is a canopy map, for a stand-in at its own level's overview. */
    private double loadedStand(int x, int z, int voxel, boolean tallest) {
        Double override = standOverride;
        if (override != null) return override;
        if (canopy == null && canopyReadings == null) return -1;
        return farStand(x, z, Math.max(voxel, 1 << previewing.get()[0]), tallest);
    }

    @Override public void farPreview(int level, int columnX, int columnZ, FarColumn out) {
        LongArrayList missing = canopyGuessed.get();
        missing.clear();
        super.farPreview(level, columnX, columnZ, out);
        out.provisional |= !missing.isEmpty();
    }

    /**
     * Podzol is conifers' litter: none lies on a mountain's open meadow, nor on open grass in the evergreen countries, whose
     * woods have it in few patches tens of metres wide rather than column by column through the grass. Only soil is touched:
     * dust over stone and cinder over lava are bare on purpose, as dry country and the Patagonian steppe are.
     */
    private Surface withoutBrownRash(Surface s, int code, int x, int z, int y, Local local) {
        boolean wooded = code == WorldCoverSource.TREE_COVER && s.trees() > 0, brownTop = s.top() == PODZOL || s.top() == COARSE_DIRT;
        if (!wooded && !brownTop || !brownTop && s.top() != GRASS
                || code != WorldCoverSource.TREE_COVER && code != WorldCoverSource.GRASSLAND && code != WorldCoverSource.SHRUBLAND && code != WorldCoverSource.MOSS_AND_LICHEN) return s;
        ClimateZone zone = local.zone();
        if (!s.under().is(Blocks.DIRT) || zone == ClimateZone.HOT_DESERT || zone == ClimateZone.COLD_DESERT || zone == ClimateZone.HOT_STEPPE || zone == ClimateZone.COLD_STEPPE) return s;
        int eco = ecoregion(x, z);
        // The steppe's bare soil is meant, at any height; podzol on its high open ground is not.
        if (eco == EarthRegionalWoods.PATAGONIAN_STEPPE && (wooded || s.top() != PODZOL || y - SEA <= EarthForestV2.DWARF_HEIGHT)) return s;
        boolean evergreen = EarthRegionalWoods.evergreenGround(EarthRegionalWoods.country(eco, local.rain()));
        if (!evergreen && (wooded || y - SEA <= EarthForestV2.DWARF_HEIGHT || local.temperature() <= EarthForestV2.DWARF_MEAN || !EarthForestV2.cold(zone))) return s;
        BlockState top = wooded && patches.getValue(x / 95.0 - 61.3, z / 95.0 + 19.7) + 0.12 * patches.getValue(x / 17.0 + 3.1, z / 17.0 - 8.9) > BROWN_GROUND ? PODZOL : GRASS;
        return top == s.top() ? s : new Surface(s.biome(), top, DIRT, s.trees(), s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(), s.broadleaf(), false);
    }

    /**
     * How thick dwarf pine stands on open ground, 0 for none to 1, by {@link EarthRegionalWoods#dwarfPineStrength}, the lie of
     * the ground, and thickets some tens of metres wide that thin out towards their edge.
     */
    private double dwarfPinePatch(int code, int x, int z, int y, Local local, double steep, Surface s, int voxel) {
        if (s.trees() > 0 && code == WorldCoverSource.TREE_COVER || bareRock(s.top()) || !customTrees()) return 0;
        double strength = EarthRegionalWoods.dwarfPineStrength(code, y - SEA, local, steep);
        if (strength <= 0 || !EarthRegionalWoods.dwarfPines(ecoregion(x, z))) return 0;
        double thicket = thicket(x, z);
        if (thicket <= 0.65 - 0.75 * strength) return 0;
        // Steep ground and crests have fewer thickets, and thinner ones.
        double ground = matGround(x, z, voxel);
        return ground <= 0 ? 0 : ground * Mth.clamp((thicket - 0.65 + 0.75 * strength * ground) / THICKET_EDGE, 0, 1);
    }

    /** Thicket noise over which a dwarf pine thicket goes from its first mats to its thickest. */
    private static final double THICKET_EDGE = 0.4;

    private double thicket(int x, int z) { return patches.getValue(x / 43.0 + 71.9, z / 43.0 - 20.3) + 0.35 * patches.getValue(x / 11.0 - 6.1, z / 11.0 + 44.7); }

    /** {@link EarthRegionalWoods#matGround} of a column, from the same elevation tiles up to 8-block voxels, so near and far agree. */
    private double matGround(int x, int z, int voxel) {
        GlobalElevation dem = survey(voxel > 8 ? Math.min(WATER_ZOOM, zoom(Integer.numberOfTrailingZeros(voxel))) : WATER_ZOOM);
        double mpb = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        if (!(mpb > 0)) return 1;
        double cx = x + 0.5, cz = z + 0.5, d = 12 / mpb, f = 24 / mpb;
        double slope = Math.hypot(dem.metres(cx + d, cz) - dem.metres(cx - d, cz), dem.metres(cx, cz + d) - dem.metres(cx, cz - d)) / 24;
        double crest = dem.metres(cx, cz) - (dem.metres(cx + f, cz) + dem.metres(cx - f, cz) + dem.metres(cx, cz + f) + dem.metres(cx, cz - f)) / 4;
        return EarthRegionalWoods.matGround(slope, crest / 24);
    }

    /** The rock a steep mountain face shows, by {@link #faceRock}. */
    private static boolean bareRock(BlockState top) { return top == STONE || top == ANDESITE || top == DIORITE || top == TUFF; }

    /** The dwarf pine belt, noted for {@link #dwarfPines}: its mats, or from afar the ground {@link #flatMat} lays them on. */
    private Surface dwarfPineBelt(int x, int z, double thick, double patch, int voxel, ModdedBiomes modded) {
        ColumnMemo memo = columnMemo.get();
        boolean flat = voxel >= EarthRegionalWoods.FLAT_MATS || quick();
        memo.cleared = flat;
        memo.dwarfPines = true;
        memo.dwarfThick = thick * Mth.clamp((0.9 - patch) / 0.4, 0.3, 1);
        // Moss cushions a few blocks across lie among the mats, where they stand thick.
        BlockState top = thick > 0.5 && patches.getValue(x / 5.0 + 17.3, z / 5.0 - 40.1) > 0.45 ? MOSS : GRASS;
        return flat ? EarthForestV2.dwarfBelt(modded, top, DIRT) : EarthRegionalWoods.dwarfPineBelt(memo.dwarfThick, modded.firClearing, top, DIRT);
    }

    /**
     * Whether dwarf pine as a wide voxel can show it covers a column. Mats one block high fill too little of a voxel of 2 blocks or
     * more to be drawn as trees: there the ground itself is dark, voxel by voxel, over as much of the belt as the mats cover,
     * and nothing stands on it. Asked of what the relief left as turf, for near by no mat grows on its rock.
     */
    private boolean matAt(Surface s, int x, int z) {
        ColumnMemo memo = columnMemo.get();
        return memo.dwarfPines && (s.top() == GRASS || s.top() == MOSS)
                && Math.floorMod(mix(x, 0x4D415453L, z) >>> 20, 100) < EarthRegionalWoods.matShare(memo.dwarfThick);
    }

    private static Surface flatMat(Surface s) {
        return new Surface(s.biome(), Blocks.SPRUCE_LEAVES.defaultBlockState(), DIRT, 0, 0, 0, 0, 0, false);
    }

    /** Patch noise over which the forest floor of evergreen countries is podzol. */
    private static final double BROWN_GROUND = 0.62;

    /** A forest v2 surface with the tree kinds whose leaves its regional species have; whatever takes its kinds from {@link #forest} needs it. */
    private Surface ownKinds(Surface s, boolean woods, int most, int x, int z, Local local) {
        if (s.trees() <= 0) return s;
        // The birch tenths are gums only while gums may grow: without them they would be birch forest.
        if (!customTrees()) return s.birch() > 0 && country(x, z, local).ownWoods()
                ? new Surface(s.biome(), s.top(), s.under(), s.trees(), s.spruce(), 0, s.grass(), s.flowers(), s.ferns(), s.broadleaf(), s.scrub()) : s;
        int eco = ecoregion(x, z);
        return EarthRegionalWoods.mixed(s, EarthRegionalWoods.country(eco, local.rain()), local, eco == 0 ? Ecoregions.NONE : Ecoregions.get().biome(eco),
                woods, kindRoll(x, z), most);
    }

    @Nullable private Surface groundCovered(int code, int x, int z, int y, Local local, double steep, int roll, int slope, int voxel, ModdedBiomes modded) {
        double t = local.temperature();
        ClimateZone zone = local.zone();
        boolean cliff = steep > 1.25;
        // Rock breaks out of steep slopes in outcrops and ledges a few metres across, more of it the steeper they are,
        // rather than in single blocks speckled through the cover. Evaluated lazily only when steep > 0.8.
        // On forest v2's thin mountain turf and lichen they follow the slope over a few blocks: by each column's own step,
        // stone and grass took turns along every terrace. Ground with hardly any step is left alone, and a quick stand-in
        // reads no finer heights than its own level's.
        double ribs = forestV2 && voxel < BROAD && steep > 0.4 && !quick()
                && (code == WorldCoverSource.MOSS_AND_LICHEN || code == WorldCoverSource.GRASSLAND && thinTurf(local, y) > 0)
                ? steepOver(x, z, RIB) * OPEN_RIBS : steep;
        double crag = ribs > 0.8 || steep > 0.8 ? patches.getValue(x / 11.0 + 3.3, z / 11.0 - 9.1) : 0.0;
        BlockState rocky = ribs > 0.8 && crag < (ribs - 0.8) * 1.6 - 0.2 ? STONE : null;
        // Patches tens of metres across: clearings, rock and scree that the 10 m map averages away.
        // Warped, with a finer layer and a grain-by-grain jitter, so the patches are ragged and their edges break up,
        // rather than one smooth noise whose contours read as a maze of hard-edged blobs from above.
        double wx = patchX(x, z), wz = patchZ(x, z), patch = groundPatch(x, z, wx, wz);
        boolean dry = zone == ClimateZone.COLD_DESERT || zone == ClimateZone.COLD_STEPPE;
        // Heather moorland where summers are cool and the rain never stops, as in Scotland, Ireland and Norway's coast.
        boolean moor = (zone == ClimateZone.OCEANIC || zone == ClimateZone.SUBPOLAR_OCEANIC) && local.warmest() < 14 && local.rain() > 800;
        // Young lava: black basalt flows and cinders, as on Hawaii and Iceland, where WorldCover maps bare ground.
        if (code == WorldCoverSource.MOSS_AND_LICHEN && mossyLava(x, z, local) && !(patch > 0.3)) {
            // Moss on old lava: grey-green moss only in its hollows, black cinders and brown tuff between.
            BlockState cinder = !weathered(x, z, t) && roll < 50 ? BLACKSTONE : roll < 75 ? COARSE_DIRT : BASALT;
            return new Surface(modded.volcanicPlains, patch > 0 ? MOSS : patch < -0.4 ? TUFF : cinder, BASALT, 0, 0, 0, 0, 0, false);
        }
        if (code == WorldCoverSource.BARE && bareLava(x, z)) {
            // Fresh flows, as on Hawaii, are black; Iceland's older lava and ash deserts are grey and brown.
            // Cinders, ash and flows each lie in clumps and streaks, never diced block by block.
            boolean old = weathered(x, z, t);
            double kind = rockKind(x, z);
            BlockState top = old
                    ? patch < -0.3 ? TUFF : kind < -0.55 ? BLACKSTONE : kind < 0.1 ? BASALT : kind < 0.45 ? TUFF : COARSE_DIRT
                    : patch < -0.55 ? TUFF : kind < 0 ? BLACKSTONE : BASALT;
            return new Surface(old ? modded.volcanicPlains : modded.volcano, top, BASALT, 0, 0, 0, 0, 0, false);
        }
        // Australia's red centre: red sand under the spinifex and saltbush, and red rock wherever it stands bare, as Uluru does.
        boolean outback = (zone == ClimateZone.HOT_DESERT || zone == ClimateZone.HOT_STEPPE) && outback(x, z);
        if (outback && code != WorldCoverSource.WATER && code != WorldCoverSource.WETLAND) {
            if (steep > 0.9) return new Surface(badlands, roll < 65 ? ORANGE_TERRACOTTA : Math.floorMod(y, 7) < 2 ? RED_TERRACOTTA : RED_SANDSTONE,
                    RED_SANDSTONE, 0, 0, 0, 0, 0, false);
            if (code == WorldCoverSource.SHRUBLAND || code == WorldCoverSource.BARE || code == WorldCoverSource.BUILT_UP)
                return new Surface(code == WorldCoverSource.SHRUBLAND && modded.dryland != savanna ? modded.dryland : desert, RED_SAND, RED_SANDSTONE, 0, 0, 0, 40, 40, false);
            if (code == WorldCoverSource.GRASSLAND && (patch > 0.1 || roll < 40)) return new Surface(modded.dryland, RED_SAND, RED_SANDSTONE, 0, 0, 0, 60, 60, false);
        }
        // The ecoregion, where it knows more than climate and land cover: flooded grasslands such as the Everglades and the
        // Pantanal, mangrove coasts, and the American South's bayous and pine flatwoods.
        int eco = ecoregion(x, z);
        // Puna, páramo and Afro-alpine heath above 3,000 m, as on the Altiplano and Kilimanjaro's Shira plateau:
        // treeless tussock grass, bare dust and scree. Bare rock and lichen keep their own subnival cover, and
        // cold mid-latitude peaks whose summers stay near freezing fall through to rock, scree and snow.
        if (eco != 0 && y > SEA + 3000 && code != WorldCoverSource.SNOW_AND_ICE && code != WorldCoverSource.WATER
                && code != WorldCoverSource.CROPLAND && code != WorldCoverSource.BARE && code != WorldCoverSource.MOSS_AND_LICHEN
                && local.warmest() >= 4 && zone != ClimateZone.ICE && Ecoregions.get().biome(eco) == Ecoregions.MONTANE_GRASSLAND) {
            if (cliff) return rock(x, z, y, voxel);
            // Mostly grass, with dust and scree in patches whose edges break up grain by grain.
            BlockState top = rocky != null ? rocky : patch > 0.45 + roll * 0.003 ? GRAVEL : patch < -0.3 - roll * 0.003 || roll < 6 ? COARSE_DIRT : GRASS;
            return new Surface(modded.highland, top, top == GRASS ? DIRT : STONE, 0, 0, 0, 260, 262, false);
        }
        boolean ground = code == WorldCoverSource.TREE_COVER || code == WorldCoverSource.GRASSLAND || code == WorldCoverSource.SHRUBLAND
                || code == WorldCoverSource.WETLAND || code == PARKLAND;
        // Forest v2 asks the canopy map once a column, before the wet woods below, which open where it reads bare as other woods do.
        boolean mappedForest = forestV2 && code == WorldCoverSource.TREE_COVER;
        double reading = mappedForest && !closedWoods(eco, x, z, local) ? openStand(x, z, voxel) : -1;
        EarthForestV2.Stand stand = mappedForest ? standing(x, z, y, local, reading, voxel) : EarthForestV2.Stand.FOREST;
        boolean wooded = stand == EarthForestV2.Stand.FOREST;
        if (eco != 0 && ground && !cliff && level(steep, 0.4, x, z, voxel) && t >= 10) {
            int biome = Ecoregions.get().biome(eco);
            // Mangroves are left alone: dwarf mangrove a metre or two tall, as in Florida Bay, is the real forest there.
            if (biome == Ecoregions.MANGROVE && y <= SEA + 4) return groundCovered(WorldCoverSource.MANGROVES, x, z, y, local, steep, roll, slope, voxel, modded);
            // In a desert only the river makes marsh: what the map shows as grass, scrub or trees there, as along the Nile's delta
            // and the Euphrates, is field margin and grove, and no sawgrass prairie stands on a few centimetres of rain. Beside mapped marsh it is its edge.
            boolean desertRiver = reliefV3 && biome == Ecoregions.FLOODED_GRASSLAND && code != WorldCoverSource.WETLAND
                    && local.rain() < FLOOD_PLAIN_RAIN && !marshNear(x, z, voxel, false);
            if (biome == Ecoregions.FLOODED_GRASSLAND && !desertRiver) {
                // A frost-free marsh coast, as the Everglades' Florida Bay and Ten Thousand Islands: mangrove islands among the creeks.
                if (mangroveClimate(local) && y <= SEA + 1 && patch > 0.4 && !horizonPreview() && lagoon(x, z, waterY(x, z), 1))
                    return new Surface(mangroveSwamp, MUD, MUD, 45, 0, 0, 0, 0, false, Tree.MANGROVE);
                // Sloughs and ponds: standing water among the sawgrass, the more of it the wetter the climate, so that the
                // Everglades are a river of grass and water, the Pantanal less so, and the Okavango's dry edges little.
                // About a fifth of the Everglades is open slough.
                if (steep < 0.25 && pooled(x, z, voxel, Mth.clamp(0.75 - (local.rain() - 800) / 2400, 0.5, 0.75), (px, pz) ->
                        patches.getValue(px / 90.0 + 41.7, pz / 90.0 - 8.3) + patches.getValue(px / 23.0 - 5.1, pz / 23.0 + 17.9) * 0.3))
                    return new Surface(modded.marsh, POOL, MUD, 0, 0, 0, 0, 0, false);
                // Open marsh with tree islands where the map has trees.
                if (code == WorldCoverSource.TREE_COVER && wooded)
                    return EarthForestV2.thinned(new Surface(modded.wetland, patch > 0.45 ? MUD : GRASS, DIRT, 12, 0, 0, 400, 420, false), EarthForestV2.density(reading));
                // Sawgrass prairie: grey-brown sedge over marl and peat that lies bare much of the dry season, and no trees.
                Surface prairie = new Surface(modded.marsh, patch > 0.1 ? MUD : GRASS, DIRT, 0, 0, 0, 520, 540, false);
                return wooded ? prairie : opened(prairie);
            }
            boolean temperate = biome == Ecoregions.TEMPERATE_BROADLEAF || biome == Ecoregions.TEMPERATE_GRASSLAND;
            if (code == WorldCoverSource.TREE_COVER && temperate && t >= 16 && local.rain() > 1100) {
                // Warm, wet temperate lowlands' broad flat floodplains are cypress and tupelo swamp, as on the Mississippi,
                // in the Carolinas' low country and on the Paraná delta.
                // Not on a barrier island or the low strip behind a beach: open-sea coast stays coastal woods, not mud.
                if (y < SEA + 40 && steep < 0.25 && patch > -0.2 && !seaWithin(x, z, BEACH_REACH, voxel) && floodplain(x, z))
                    return stocked(new Surface(modded.bayou, patch > 0.5 ? MUD : GRASS, DIRT, 45, 0, forestV2 && country(x, z, local).gum() ? 9 : 0, 260, 280, false), stand, reading);
                // Warm temperate savanna woods: tall pines standing apart over grass, as in the South's longleaf flatwoods.
                if (biome == Ecoregions.TEMPERATE_GRASSLAND && !(forestV2 && country(x, z, local).ownWoods())) return stocked(new Surface(plains, GRASS, DIRT, 30, 10, 0, 300, 320, false), stand, reading);
            }
        }
        // Boreal peatland, as the Hudson Bay Lowlands and the West Siberian mires: dark moss, peat and pools, a few small spruces.
        if (!cliff && rocky == null && peatland(code, x, z, local, eco)) return peat(code, x, z, patch, voxel, local, modded);
        switch (code) {
            case WorldCoverSource.TREE_COVER -> {
                // Forest climbs steep slopes, rooted in duff and stony soil; only the steepest faces are bare.
                if (steep > 1.7) return rock(x, z, y, voxel);
                if (!wooded) {
                    // A clearing below the tree line lies on ground gentle over a couple of dozen blocks: its steps are not outcrops.
                    if (EarthForestV2.aboveTreeLine(local) && (cliff || rocky != null)) return opened(rock(x, z, y, voxel));
                    return clearing(x, z, y, local, stand == EarthForestV2.Stand.DWARF, patch, moor, roll, voxel, modded);
                }
                Surface s = forest(local, patch, x, z, y, voxel, modded);
                if (steep > 1.3 && crag < (steep - 1.3) * 2 - 0.3) return new Surface(s.biome(), STONE, STONE, 0, 0, 0, 0, 0, false);
                if (forestV1) {
                    int openNeighbors = voxel <= 8 ? forestEdgeOpen(x, z, voxel) : 0;
                    double carbon = maps == null ? -1.0 : soilCarbon(x, z);
                    double evergreen = forestEvergreenShare(x, z);
                    Surface wood = EarthForestRules.modulateForestSurface(
                            s, local, steep, patch, carbon, openNeighbors, evergreen, modded,
                            GRASS, DIRT, PODZOL);
                    if (!forestV2) return wood;
                    // Neither the edges' birches nor the slopes' spruces, nor autumn maples, belong among a country's own trees.
                    boolean own = country(x, z, local).ownWoods();
                    if (own) wood = new Surface(s.biome(), wood.top(), wood.under(), wood.trees(), s.spruce(), s.birch(), wood.grass(), wood.flowers(), wood.ferns(), s.broadleaf(), wood.scrub());
                    // Old growth's own trees are giants, too tall for a low stand; its ground stays. The stand may be
                    // measured beside a column with no reading of its own; where nothing is known, old growth stays.
                    double tall = wood.biome() == oldTaiga ? standHeight(x, z, voxel) : -1;
                    if (tall >= 0 && EarthForestV2.height(tall, reading, shaded(x, z, reading, voxel), local) < EarthForestV2.LOW_STAND)
                        wood = new Surface(taiga, wood.top(), wood.under(), wood.trees(), wood.spruce(), wood.birch(), wood.grass(), wood.flowers(), wood.ferns(), wood.broadleaf(), wood.scrub());
                    if (reading < 0 || reading >= EarthForestV2.FULL) return wood;
                    // Low subpolar birch was made sparse by its height already.
                    boolean sparse = !own && (zone == ClimateZone.SUBPOLAR_OCEANIC || subpolarOpen(local)) && lowHeight(x, z, voxel) <= 6;
                    return sparse ? wood : EarthForestV2.thinned(wood, EarthForestV2.density(reading));
                }
                // Duff in patches, grass between, so from afar the slope stays green rather than speckled brown.
                if (steep > 0.8) return new Surface(s.biome(), patch > 0.35 ? PODZOL : GRASS, DIRT, s.trees() * 3 / 4, s.spruce(), s.birch(),
                        s.grass() / 2, s.flowers() / 2, s.ferns(), s.broadleaf());
                return s;
            }
            case FLOOD_PLAIN -> {
                if (cliff) return rock(x, z, y, voxel);
                // Fields gone wild: tall grass, with groves of palms and acacias some tens of metres across, many together in places and elsewhere none.
                boolean grove = patches.getValue(x / 95.0 - 63.1, z / 95.0 + 28.4) + 0.3 * patches.getValue(x / 21.0 + 8.7, z / 21.0 - 40.2)
                        + 0.9 * patches.getValue(x / 430.0 + 17.6, z / 430.0 - 52.8) > 0.55;
                return new Surface(plains, rocky != null ? rocky : GRASS, DIRT, rocky != null ? 0 : grove ? 12 : 1, 0, 0, 420, 440, false, Tree.ACACIA);
            }
            case PARKLAND, DRY_PARKLAND -> {
                if (cliff) return rock(x, z, y, voxel);
                if (rocky != null) return new Surface(stonyPeaks, rocky, STONE, 0, 0, 0, 0, 0, false);
                Surface s = forest(local, patch, x, z, y, voxel, modded);
                return new Surface(s.biome(), GRASS, DIRT, Math.min(s.trees(), 12), s.spruce(), s.birch(), 330, 360, s.ferns(), s.broadleaf());
            }
            case WorldCoverSource.SHRUBLAND -> {
                if (cliff || rocky != null && t < -3) return rock(x, z, y, voxel);
                BlockState top = rocky != null ? rocky : patch > 0.4 || roll < 20 ? COARSE_DIRT : GRASS;
                int trees = slope > 6 || top != GRASS ? 0 : 1;
                if (moor) return moor(code, x, z, local, patch, roll, rocky, voxel, modded);
                // Krummholz and dwarf pine below the treeline of temperate mountains, as in the Japanese Alps.
                if (subalpine(y, local) && !montaneGrassland(x, z)) return new Surface(modded.firClearing, top, DIRT, 40 * trees, 10, 0, 250, 270, true);
                return switch (zone) {
                    case RAINFOREST -> new Surface(modded.tropics, top, DIRT, 15 * trees, 0, 0, 320, 340, true, Tree.JUNGLE);
                    case TROPICAL_DRY, HOT_STEPPE -> {
                        int density = local.rain() >= 350 ? (tropicalGrassland(x, z) ? 16 : 12) : 7;
                        yield new Surface(patch > 0.5 ? windsweptSavanna : modded.dryland, top, DIRT, density * trees, 0, 0, 320, 330, false, Tree.ACACIA);
                    }
                    // Desert scrub: bare sand and gravel with dead bushes, and cacti where they grow wild, in the Americas.
                    case HOT_DESERT -> new Surface(desert, rocky != null ? rocky : patch > 0.2 ? COARSE_DIRT : SAND, SANDSTONE, 0, 0, 0, 25, cacti(x, z) ? 31 : 25, false);
                    // Sagebrush and saltbush: mostly bare tan ground with low grey shrubs, grass only in patches.
                    case COLD_DESERT, COLD_STEPPE -> coldSnowy(x, z, local) ? new Surface(snowyPlains, top, DIRT, 0, 0, 0, 200, 210, false)
                            : sagebrush(rocky != null ? rocky : patch > 0.3 || roll < 55 ? scrubGround(x, z) : GRASS, trees, modded);
                    // Chaparral and maquis: dry where summers are hot.
                    // Maquis and garrigue: oaks and pines among the scrub, never acacias.
                    case MEDITERRANEAN -> parched(local, x, z) ? garrigue(x, z, local, patch, rocky, trees, modded)
                            : new Surface(modded.shrubland, top, DIRT, 9 * trees, t < 10 ? 5 : 0, 0, 330, 350, false);
                    case SUBPOLAR_OCEANIC -> {
                        int subpolarTrees = t < -3 || lowStand(x, z, voxel) ? 0 : trees;
                        yield new Surface(t < -3 ? snowyPlains : modded.shrubland, top, DIRT, subpolarTrees, 2, 8, 250, 260, false);
                    }
                    // Boreal scrub and bog: dark taiga ground, moss and podzol, stunted spruce.
                    case SUBARCTIC -> t < -3 ? new Surface(snowyPlains, top, DIRT, 0, 0, 0, 250, 260, false)
                            : subpolarOpen(local) ? new Surface(modded.shrubland, borealGround(top, patch, x, z, voxel), DIRT, lowStand(x, z, voxel) ? 0 : trees, 2, 8, 250, 260, false)
                            : boreal(borealGround(top, patch, x, z, voxel), trees, modded);
                    case TUNDRA, ICE -> new Surface(coldSnowy(x, z, local) ? snowyPlains : modded.tundra, top, DIRT, 0, 0, 0, 250, 300, false);
                    // Heath with azaleas in half of the humid temperate scrub.
                    default -> new Surface(modded.shrubland, top, DIRT, 9 * trees, t < 6 ? 6 : 0, 1, 330, 350, false, patch < 0 ? Tree.AZALEA : Tree.OAK);
                };
            }
            case WorldCoverSource.CROPLAND -> {
                // Before the cliff rule: a field goes by its hillside, and one steep step makes no hole in it.
                FieldRules rules = fields;
                if (rules != null) {
                    Surface plot = rules.cropland(x, z, t, local.rain(), slope, rocky != null, voxel, quick(), plains, () -> hillside(x, z));
                    if (plot != null) return voxel == 1 ? rules.edged(plot, x, z, this::groundBeside) : plot;
                }
                if (cliff) return rock(x, z, y, voxel);
                // Farmland in a dry climate is watered, as along the Nile, the Indus and in the Imperial Valley: lush and green.
                if (dry || zone == ClimateZone.HOT_DESERT || zone == ClimateZone.HOT_STEPPE)
                    return new Surface(plains, rocky != null ? rocky : GRASS, DIRT, 2, 0, 0, 340, 360, false);
                // Fields lying fallow or ploughed, in broad patches a few hundred metres across with ragged edges, never in straight lines.
                double fallow = patches.getValue(x / 260.0 + 31.7, z / 260.0 - 12.3) + patches.getValue(x / 17.0 - 5.1, z / 17.0 + 77.9) * 0.2;
                // On dry-farmed plains, such as Kansas, much of the land is stubble and bare soil; in wetter farmland little,
                // and in monsoon rice country, such as the Mekong delta, none: the paddies are green or flooded.
                // The drier the plains the more of it: about four fields in five in Kansas' wheat country.
                double bare = local.rain() < 900 || zone == ClimateZone.MEDITERRANEAN ? -0.25 - Mth.clamp((900 - local.rain()) * 0.0015, 0, 0.6)
                        : local.rain() > 1500 && t > 18 ? 9 : 0.62;
                // Worlds made since build 89 keep farmland green (#342): the brown patches covered whole farming regions.
                BlockState top = rocky != null ? rocky : !greenFarmland && fallow > bare ? COARSE_DIRT : GRASS;
                if (t < -3) return new Surface(snowyPlains, top, DIRT, 0, 0, 0, 160, 170, false);
                // Monsoon rice country is green, not savanna olive with acacias.
                if (bare > 1) return new Surface(plains, top, DIRT, 1, 0, 0, 330, 360, false);
                Surface farmed = grassland(top, x, z, y, local, patch, moor, roll, rocky, voxel, modded);
                // Tended land has none of the bare earth dry grassland wears between its tufts.
                if (greenFarmland && rocky == null && !moor && farmed.under() == DIRT && farmed.top() != GRASS)
                    farmed = new Surface(farmed.biome(), GRASS, DIRT, farmed.trees(), farmed.spruce(), farmed.birch(), farmed.grass(), farmed.flowers(), farmed.ferns(), farmed.broadleaf(), false);
                return farmed;
            }
            case WorldCoverSource.GRASSLAND -> {
                if (cliff || rocky != null && t < -3) return rock(x, z, y, voxel);
                BlockState top = rocky != null ? rocky : GRASS;
                Surface made = coldSnowy(x, z, local) ? new Surface(snowyPlains, top, DIRT, 0, 0, 0, 160, 170, false)
                        // Cold steppe, as in Mongolia and the Great Basin: tufts of grass on bare ground, about a third grass.
                        : dry && top == GRASS && (patch > 0.35 || roll < 60) ? sagebrush(scrubGround(x, z), 0, modded)
                        : grassland(top, x, z, y, local, patch, moor, roll, rocky, voxel, modded);
                FieldRules rules = fields;
                if (rules == null) return made;
                Surface meadow = rules.pasture(made, x, z, t, local.rain(), voxel, quick(), () -> hillside(x, z));
                return voxel == 1 ? rules.edged(meadow, x, z, this::groundBeside) : meadow;
            }
            case WorldCoverSource.BARE -> {
                // Bare ground low by the sea is beach and dune, as Whitehaven's silica sand, not rock: the beach rule
                // above reaches only two blocks up and four in from the water.
                if (!cliff && level(steep, 0.6, x, z, voxel) && y <= SEA + BEACH_RISE && shoreV2(voxel) == null && (!volcanic(x, z) || modded.hasBlackSand()) && seaWithin(x, z, BEACH_REACH, voxel)) {
                    int palms = y >= SEA + 2 && (zone == ClimateZone.RAINFOREST || zone == ClimateZone.TROPICAL_DRY) && local.rain() >= 700 ? 2 : 0;
                    return beachSurface(x, z, t, steep, true, palms, modded);
                }
                boolean hot = zone == ClimateZone.HOT_DESERT || zone == ClimateZone.HOT_STEPPE || zone == ClimateZone.TROPICAL_DRY;
                // Dry lands' cliffs show their rock in coloured bands, as the Colorado Plateau's and the Sahara's do.
                boolean arid = hot || dry;
                // Bare ground in wet lowlands is cleared land (quarries, airfields, building sites): it goes back to grass.
                if (!arid && !cliff && steep < 0.7 && local.rain() > 700 && y < SEA + 300 && t > 0)
                    return groundCovered(WorldCoverSource.GRASSLAND, x, z, y, local, steep, roll, slope, voxel, modded);
                if (arid && (cliff || steep > 0.9)) return new Surface(badlands, band(y), TERRACOTTA, 0, 0, 0, 0, 0, false);
                // The Colorado Plateau's red rock: slickrock and red sand on the flats, as in Monument Valley.
                if (arid && redRock(x, z)) {
                    if (steep > 0.4) return new Surface(badlands, patch > 0.1 ? ORANGE_TERRACOTTA : TERRACOTTA, TERRACOTTA, 0, 0, 0, 0, 0, false);
                    return new Surface(desert, RED_SAND, RED_SANDSTONE, 0, 0, 0, 0, 0, false);
                }
                // Salt pans on the floors of dry basins, such as Badwater and the Bonneville flats: white crust.
                if (arid && steep < 0.2 && saltPan(x, z)) return new Surface(desert, roll < 12 ? DIORITE : modded.driedSalt, modded.driedSalt, 0, 0, 0, 0, 0, false);
                if (hot) {
                    // Ergs: stretches of orange sand and of pale a few hundred metres across, as much of each as the region
                    // has, mixed grain by grain where they meet so there are no hard edges.
                    double ochre = patches.getValue(x / 160.0 + 57.1, z / 160.0 - 23.9);
                    double share = redShare(x, z), red = Mth.clamp(share + ochre * Math.min(1.4, share * 2.8), 0, 1);
                    // Relief v3: a few grains in a hundred, laid one by one, are no colour but single wrong blocks. Few enough are none.
                    if (reliefV3) {
                        red = Mth.clamp((red - 0.12) / 0.76, 0, 1);
                        // Nor do they thin out to single grains: what is under half gathers in drifts that are half red, with none between.
                        double wide = Math.max(DRIFT, 3.0 * voxel);
                        if (red < 0.5) red = 0.5 + 0.5 * patches.getValue(x / wide - 41.3, z / wide + 18.8) < 2 * red ? 0.5 : 0;
                    }
                    BlockState sand, under;
                    if (roll < red * 100) {
                        if (modded.hasOrangeSand() && roll >= red * 50) { sand = modded.orangeSand; under = modded.orangeSandstone; }
                        else { sand = RED_SAND; under = RED_SANDSTONE; }
                    } else { sand = SAND; under = SANDSTONE; }
                    return new Surface(desert, sand, under, 0, 0, 0, 0, 0, false);
                }
                // Up to the steepness of a one-block step, so terrace edges in the elevation data don't outline the flats in stone.
                if (dry && !cliff && steep <= 0.9) {
                    // Cold deserts and steppe beaches: gravel plains and dunes.
                    // Stretches of sand, gravel and dust a few hundred metres across, mixed grain by grain where they meet,
                    // so the desert reads as soft-edged washes rather than a maze of blobs.
                    double ux = x / 380.0 + 0.8 * patches.getValue(x / 900.0 - 2.1, z / 900.0 + 6.6), uz = z / 380.0 + 0.8 * patches.getValue(x / 900.0 + 9.4, z / 900.0 - 3.8);
                    double wash = 0.8 * patches.getValue(ux + 7.7, uz - 19.3) + patches.getValue(x / 60.0 - 3.9, z / 60.0 + 4.4) * 0.3;
                    int grain = (int) Math.floorMod(mix(x, 0x57415348L, z), 100);
                    BlockState top = grain < Mth.clamp(50 + wash * 120, 0, 100) ? SAND : grain < Mth.clamp(80 + wash * 60, 0, 100) ? GRAVEL : COARSE_DIRT;
                    return new Surface(t < -3 && local.warmest() < 5 ? snowyPlains : modded.coldDesert, top, top == SAND ? SANDSTONE : STONE, 0, 0, 0, 0, 0, false);
                }
                // High mountains' rock, moraine and scree are bare: WorldCover maps their glaciers and snowfields apart.
                // Only far above the snow line do gentle slopes keep snow between the rocks.
                if (local.warmest() < -6 && steep < 0.5 && patch > 0.1) return new Surface(snowySlopes, SNOW_BLOCK, STONE, 0, 0, 0, 0, 0, false);
                boolean scree = local.rain() < 600 || t < 0;
                // Scree fans, moraine and outcrops in patches, and within them rock and grit in clumps a few blocks across.
                double kind = rockKind(x, z);
                BlockState top = cliff || steep > 0.7 ? STONE : patch > 0.3 ? GRAVEL : patch < -0.3 ? ANDESITE
                        : kind < (scree ? 0 : 0.3) ? STONE : kind < 0.6 ? GRAVEL : COARSE_DIRT;
                if (top == STONE) top = faceRock(x, z, y, voxel, kind, -0.1);
                return new Surface(stonyPeaks, top, STONE, 0, 0, 0, 0, 0, false);
            }
            case WorldCoverSource.SNOW_AND_ICE -> {
                // The map's snow and ice is snow: only faces too steep to hold it show their rock.
                // Drifts of powder snow lie on the gentler slopes.
                double melt = ICE_MELT + (alpineFaces ? 1.5 * Mth.clamp((y - SEA - 600) / 900.0, 0, 1) : 0);
                double bare = Mth.clamp((local.warmest() - melt) / GLACIER_MELT + 0.25, 0, 1);
                if (tooSteepForSnow(x, z, y, wx, wz, patch, voxel)) {
                    // A glacier's calving front and icefalls low down are blue-white ice; high faces are rock.
                    // Where summer melts them v3 draws them as it does the rest; in the cold they stay all ice.
                    if (y < SEA + 600 && reliefV3 && bare > 0) {
                        Surface melting = glacier(x, z, y, bare, voxel);
                        // A cliff holds no snow: what has not melted bare yet is still the blue ice of the cold.
                        if (melting.top() != SNOW_BLOCK) return melting;
                    }
                    if (y < SEA + 600) return new Surface(frozenPeaks, BLUE_ICE, PACKED_ICE, 0, 0, 0, 0, 0, false);
                    BlockState exposed = faceRock(x, z, y, voxel, alpineFaces && voxel >= 8 ? 0 : rockKind(x, z), 0.1);
                    return new Surface(stonyPeaks, exposed, STONE, 0, 0, 0, 0, 0, false);
                }
                // A snowfield's edge is ragged, melting back into the rock around it in tongues and patches rather than
                // following the map's 10 m pixels.
                double ragged = reliefV3 ? raggedness(x, z, voxel) : 1;
                if (meltedBack(patch, ragged, x, z, voxel)) return groundCovered(WorldCoverSource.BARE, x, z, y, local, steep, roll, slope, voxel, modded);
                // Below the snowline summer melts the winter's snow off a glacier's tongue, baring its ice: pale blue, with
                // deep blue where it is cleanest and patches of old snow, as Perito Moreno's and Greenland's
                // edges are, where all snow stood as one flat white. The line frays over the patches rather than
                // following the climate's contour.
                if (reliefV3) return glacier(x, z, y, bare, voxel);
                if (local.warmest() + 2 * patch > melt) {
                    BlockState ice = patch > 0.55 ? BLUE_ICE : patch > ICE_SNOW ? PACKED_ICE : SNOW_BLOCK;
                    return new Surface(frozenPeaks, ice, PACKED_ICE, 0, 0, 0, 0, 0, false);
                }
                BlockState top = steep < 0.5 && patch > 0.5 ? POWDER_SNOW : SNOW_BLOCK;
                return new Surface(steep > 0.75 ? frozenPeaks : snowySlopes, top, PACKED_ICE, 0, 0, 0, 0, 0, false);
            }
            case WorldCoverSource.WETLAND -> {
                boolean treeless = forestV2 && EarthForestV2.aboveTreeLine(local);
                if (t < 0) {
                    Surface bog = new Surface(snowyPlains, patch > 0.25 ? MOSS : GRASS, DIRT, 2, 10, 0, 300, 310, true);
                    return treeless ? opened(bog) : bog;
                }
                boolean geothermal = modded.hotSprings != swamp && maps != null
                        && (EarthMaps.volcanic(rock(x, z)) || rock(x, z) == EarthMaps.ACID_VOLCANIC);
                // Marshes, such as the Pantanal, the Mississippi's and the Danube's deltas, are open reed beds and sedge with a few
                // pools and bare mud: trees stand only where the map has them, and tidal marsh by the sea has none at all.
                if (steep < 0.25 && pooled(x, z, voxel, 0.62, (px, pz) ->
                        patches.getValue(px / 40.0 - 17.3, pz / 40.0 + 5.9) + patches.getValue(px / 11.0 + 2.2, pz / 11.0 - 9.4) * 0.25))
                    return new Surface(geothermal ? modded.hotSprings : modded.marsh, POOL, MUD, 0, 0, 0, 0, 0, false);
                int few = y <= SEA + 3 ? 0 : t >= 18 ? 1 : 3, trees = treeless ? 0 : few;
                Holder<Biome> wetBiome = geothermal ? modded.hotSprings : trees == 0 ? modded.marsh : modded.wetland;
                Surface marsh = new Surface(wetBiome, patch > 0.4 ? MUD : GRASS, DIRT, trees, 0, 0, 520, 540, t < 18);
                return few > trees ? opened(marsh) : marsh;
            }
            case WorldCoverSource.MANGROVES -> {
                // Mangroves grow only on tidal coasts; inland swamps mapped as mangrove, as in the Okavango, are freshwater marsh.
                // Nor north or south of the mangroves' range, as on the Mississippi delta, unless the ecoregion is mangrove.
                if (y > SEA + 12 || !mangroveClimate(local) && !mangroveEcoregion(x, z))
                    return groundCovered(WorldCoverSource.WETLAND, x, z, y, local, steep, roll, slope, voxel, modded);
                return new Surface(mangroveSwamp, MUD, MUD, 45, 0, 0, 0, 0, false, Tree.MANGROVE);
            }
            case WorldCoverSource.MOSS_AND_LICHEN -> {
                if (cliff || rocky != null && t < -2) return rock(x, z, y, voxel);
                if (moor) return moor(code, x, z, local, patch, roll, rocky, voxel, modded);
                BlockState top = rocky != null ? rocky : patch > 0.2 ? MOSS : roll < 30 ? GRAVEL : GRASS;
                if (forestV2 && rocky == null) top = grit(x, z, voxel) ? GRAVEL : patch > 0.2 ? MOSS : GRASS;
                // Arctic tundra lies under snow; high mountain lichen fields, warm for a few weeks each summer, mostly do not.
                boolean snowy = coldSnowy(x, z, local);
                return new Surface(snowy ? snowyPlains : modded.tundra, top, DIRT, 0, 0, 0, top == GRASS ? 200 : 0, top == GRASS ? 230 : 0, false);
            }
            default -> { return null; }
        }
    }

    /** Whether cold open ground lies under snow: arctic tundra and cold alpine peaks, not mid-latitude meadows with warm summers. */
    private boolean coldSnowy(int x, int z, Local local) {
        return local.temperature() < -2 && (local.warmest() < 2 || Math.abs(latitude(x, z)) > 55);
    }

    /**
     * Whether open ground is in a temperate mountain's subalpine belt, where conifers grow up to the
     * treeline: cool summers but warm enough for trees, in a climate that is not dry. A height of -1
     * skips the height test.
     */
    private boolean subalpine(int y, Local local) {
        ClimateZone zone = local.zone();
        boolean humid = zone == ClimateZone.SUBTROPICAL || zone == ClimateZone.OCEANIC || zone == ClimateZone.CONTINENTAL
                || zone == ClimateZone.MEDITERRANEAN || zone == ClimateZone.RAINFOREST;
        return humid && local.warmest() >= ClimateZone.TUNDRA_WARMEST && local.warmest() < 14 && local.temperature() < 6 && (y < 0 || y > SEA + 1000);
    }

    /**
     * Mean of the warmest quarter, in degrees, above which a glacier's surface is bare ice rather than
     * snow, and the patch value under which old snow lies on that ice.
     */
    private static final double ICE_MELT = 3, ICE_SNOW = -0.4;

    /** Degrees of summer warmth from a glacier's first bare ice to its last snow. */
    private static final double GLACIER_MELT = 2.5;

    /** Metres out from ground of another kind over which a glacier's rock margin thins to nothing. */
    private static final double ICE_EDGE = 72;
    /** Points spread evenly over a disc of radius 1, for how much of the ground round a column is not ice. */
    private static final int EDGE_POINTS = 24;
    private static final double[] EDGE_X = new double[EDGE_POINTS], EDGE_Z = new double[EDGE_POINTS];
    static {
        for (int k = 0; k < EDGE_POINTS; k++) {
            double out = Math.sqrt((k + 0.5) / EDGE_POINTS), turn = k * Math.PI * (3 - Math.sqrt(5));
            EDGE_X[k] = out * Math.cos(turn);
            EDGE_Z[k] = out * Math.sin(turn);
        }
    }

    /** Points spread evenly over the ring round that disc, by the same spiral, for how narrow the ice is. */
    private static final int RING_POINTS = 16;
    private static final double[] FAR_X = new double[RING_POINTS], FAR_Z = new double[RING_POINTS];
    static {
        for (int k = 0; k < RING_POINTS; k++) {
            double out = Math.sqrt(1.2 + 4.1 * (k + 0.5) / RING_POINTS), turn = (EDGE_POINTS + k) * Math.PI * (3 - Math.sqrt(5));
            FAR_X[k] = out * Math.cos(turn);
            FAR_Z[k] = out * Math.sin(turn);
        }
    }

    /**
     * What a glacier's column has of its sides.
     *
     * @param edge  1 beside the ground the glacier lies in, 0 a margin's width out on the ice
     * @param share how much of the rock that would lay is left, on voxels wider than the margin and on narrow ice
     * @param wallX the way to that ground, with {@code wallZ}: longer the more of it there is
     */
    record IceMargin(double edge, double share, double wallX, double wallZ) {}

    /** Relief v3's glacier: {@link MountainGround}'s rules with the flow, slope and edges read here. */
    private Surface glacier(int x, int z, int y, double melt, int voxel) {
        double mpb = iceMetres(x, z);
        // Ice flows down its broad slope, whatever small humps the survey shows on it. Far voxels read their own
        // level's coarser tiles rather than fetching fine ones over their whole square.
        GlobalElevation dem = survey(voxel > 8 ? Math.min(WATER_ZOOM, zoom(Integer.numberOfTrailingZeros(voxel))) : WATER_ZOOM);
        double span = Math.max(96 / mpb, voxel);
        double dx = dem.metres(x + 0.5 + span, z + 0.5) - dem.metres(x + 0.5 - span, z + 0.5), dz = dem.metres(x + 0.5, z + 0.5 + span) - dem.metres(x + 0.5, z + 0.5 - span);
        double fall = Math.hypot(dx, dz);
        boolean falls = fall > 1e-6 && fall < 1e6;
        double slope = falls ? fall / (2 * span * mpb) : 0, flowX = falls ? -dx / fall : 1, flowZ = falls ? -dz / fall : 0;
        BlockState top = MountainGround.cracksAndSnow(patches::getValue, x, z, flowX, flowZ, slope, melt, voxel);
        if (top == null) {
            IceMargin margin = iceMargin(x, z, voxel);
            double wallX = margin.wallX, wallZ = margin.wallZ, wall = Math.hypot(wallX, wallZ), edge = margin.edge;
            // Beside its walls ice runs along them, though its surface falls away to them: take most of the part toward
            // the near ground out of the flow. At the snout, where that is all of it, the direction stays.
            if (wall > 0.25) {
                double into = Math.min(0.85, wall / 3) * (flowX * wallX + flowZ * wallZ) / (wall * wall);
                double alongX = flowX - into * wallX, alongZ = flowZ - into * wallZ, length = Math.hypot(alongX, alongZ);
                if (length > 1e-6) { flowX = alongX / length; flowZ = alongZ / length; }
            }
            double lines = MountainGround.lines(patches::getValue, x, z, flowX, flowZ, voxel);
            top = MountainGround.rocky(lines, melt, edge, margin.share) ? MountainGround.moraine(patches::getValue, x, z, volcanic(x, z), voxel)
                    : MountainGround.ice(patches::getValue, x, z, lines, flowX, flowZ, melt, edge, voxel);
        }
        // Snow falls on frozen peaks and covers whatever block lies there: bare ice and rock need a biome without it.
        // Above the snow line it is meant to.
        return new Surface(top != SNOW_BLOCK && melt > 0 ? stonyPeaks : slope > 0.75 ? frozenPeaks : snowySlopes, top, PACKED_ICE, 0, 0, 0, 0, 0, false);
    }

    /**
     * What a glacier's column has of its sides, blended between points of a grid about a quarter of the margin apart. One
     * read more or less is a good step in the rock: read for each column alone, that would be a seam on the ground.
     *
     * <p>Grids are powers of two of blocks, and a metre changes its blocks with latitude: the two grids either side of the
     * wanted size are blended too, or the rock would jump at the parallel where one gives way to the next.
     */
    IceMargin iceMargin(int x, int z, int voxel) {
        double size = Math.max(1, ICE_EDGE / iceMetres(x, z) / 4);
        int fine = Integer.highestOneBit((int) size);
        double coarse = Math.log(size / fine) / Math.log(2);
        // Both no wider than the voxel read its own column, and so would blend one answer with itself.
        if (coarse <= 0 || 2 * fine <= voxel) return marginOn(fine, x, z, voxel);
        IceMargin near = marginOn(fine, x, z, voxel), far = marginOn(2 * fine, x, z, voxel);
        return new IceMargin(Mth.lerp(coarse, near.edge, far.edge), Mth.lerp(coarse, near.share, far.share),
                Mth.lerp(coarse, near.wallX, far.wallX), Mth.lerp(coarse, near.wallZ, far.wallZ));
    }

    /** {@link #marginAt} blended between the points of one grid, or read at the column where that is no wider than a voxel. */
    private IceMargin marginOn(int grid, int x, int z, int voxel) {
        if (grid <= voxel) return marginAt(x, z, voxel);
        int west = Math.floorDiv(x, grid) * grid, north = Math.floorDiv(z, grid) * grid;
        double edge = 0, share = 0, wallX = 0, wallZ = 0;
        CoverMemo memo = coverMemo();
        for (int k = 0; k < 4; k++) {
            int px = west + (k & 1) * grid, pz = north + (k >> 1) * grid;
            double weight = (1 - Math.abs(x - px) / (double) grid) * (1 - Math.abs(z - pz) / (double) grid);
            if (weight == 0) continue;
            // A point's answer is its own, whichever grid asks for it.
            long key = coverKey(px, pz, voxel);
            int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 64 - 10);
            IceMargin margin = memo.marginKeys[slot] == key ? memo.margins[slot] : null;
            if (margin == null) {
                memo.margins[slot] = margin = marginAt(px, pz, voxel);
                memo.marginKeys[slot] = key;
            }
            edge += weight * margin.edge; share += weight * margin.share;
            wallX += weight * margin.wallX; wallZ += weight * margin.wallZ;
        }
        return new IceMargin(edge, share, wallX, wallZ);
    }

    /** Metres to a block for relief v3's ice: past the map's edge near the poles, where there are none or next to none, still a length to divide by. */
    private double iceMetres(int x, int z) {
        double mpb = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        return mpb > 0 ? Math.max(mpb, 1e-3) : 1;
    }

    /** Reads the map round one place. */
    private IceMargin marginAt(int x, int z, int voxel) {
        double mpb = iceMetres(x, z);
        // How much of the ground round the column is not ice: near none a margin's width out, half right beside a
        // straight side. Each point keeps to its own lattice, so that neighbouring columns share its reads but not where
        // its answer turns: at least four of its cells to the reach. The divisors keep every power of two well inside a
        // step, for a default world has one metre a block at home and a hair more or less on either side.
        double nominal = ICE_EDGE / mpb, reach = Math.max(4, Math.max(nominal, 1.2 * voxel)), wallX = 0, wallZ = 0;
        int lattice = Integer.highestOneBit((int) Math.max(1, Math.max(reach / 17, Math.min(voxel, reach / 4)))), hits = 0, ring = 0;
        int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE, north = Integer.MAX_VALUE, south = Integer.MIN_VALUE;
        double sideX = 0, sideZ = 0, out = 0;
        CoverMemo memo = coverMemo();
        for (int k = 0; k < EDGE_POINTS + RING_POINTS; k++) {
            boolean near = k < EDGE_POINTS;
            double toX = near ? EDGE_X[k] : FAR_X[k - EDGE_POINTS], toZ = near ? EDGE_Z[k] : FAR_Z[k - EDGE_POINTS];
            int px = Math.floorDiv(x + (int) Math.round(toX * reach), lattice) * lattice + lattice / 2,
                    pz = Math.floorDiv(z + (int) Math.round(toZ * reach), lattice) * lattice + lattice / 2;
            int code = cover(memo, px, pz, voxel);
            if (code == WorldCoverSource.SNOW_AND_ICE || code == WorldCoverSource.NO_DATA) continue;
            if (!near && code != WorldCoverSource.WATER) ring++;
            if (near && code != WorldCoverSource.WATER) {
                hits++;
                west = Math.min(west, px); east = Math.max(east, px); north = Math.min(north, pz); south = Math.max(south, pz);
                sideX += toX; sideZ += toZ; out += Math.hypot(toX, toZ);
            }
            wallX += (near ? 0.5 : 0.25) * toX;
            wallZ += (near ? 0.5 : 0.25) * toZ;
        }
        double edge = Mth.clamp((hits - 1) / (EDGE_POINTS / 2 - 1.0), 0, 1), wide = nominal / reach, narrow = 1;
        if (edge > 0) {
            // Hits no farther apart than one pixel of the map may all be that pixel, a stray, and no side.
            double pixel = PIXEL_METRES * (1 << overview(mpb, voxel)) / mpb;
            edge *= Mth.clamp((Math.max(east - west, south - north) / pixel - 1) * 2, 0, 1);
            // Beside a straight side the hits all lie one way. Out in the middle of a small patch or a thin tongue they
            // lie all round, as many of them: there the ice is as far from its sides as it gets, and stays ice.
            narrow = Mth.clamp(Math.hypot(sideX, sideZ) / out / 0.65, 0, 1);
            // Ice with other ground on most of the ring too is no wider than the margins themselves, which would leave
            // none of it. Beside a wide glacier's side half the ring lies off it. Both thin the rock that lies there and
            // not the edge, on which it hangs steeply.
            narrow *= Mth.clamp(1 - 2 * (ring / (double) RING_POINTS - 0.55), 0.25, 1);
        }
        return new IceMargin(edge, wide * Math.sqrt(wide) * narrow, wallX, wallZ);
    }

    /**
     * The tropics' edge, in degrees, the most degrees a tropical highland's warmest quarter stands over its year, and the yearly rain in mm
     * from which its open slopes stay green. The swing draws the line, along the climate's own frayed borders: such highlands have
     * 0.1 to 3.4 degrees, from the Andes to Ethiopia, and the Sierra Madre Occidental over 4. The tropics' edge, which no land
     * of this climate with so small a swing lies on, only leaves out coasts with cool summers further off, as California's.
     */
    private static final double TROPIC = 23.4, EVEN_YEAR = 3.5, GREEN_HIGHLAND = 800;

    /**
     * Whether a climate mapped as Mediterranean is a tropical highland's, as in the high Andes. The class asks only for a mild year whose
     * drier half falls in the warmer months, and between the tropics no months are much warmer than others: there it says nothing of a
     * parched summer, which the lands it is named for have, all of them well outside the tropics. A highland with little rain, as the
     * dry valleys of the Andes, is brown for months all the same and keeps that ground.
     */
    private boolean tropicalHighland(Local local, int x, int z) { return local.zone() == ClimateZone.MEDITERRANEAN && local.rain() >= GREEN_HIGHLAND
            && local.warmest() - local.temperature() < EVEN_YEAR && Math.abs(latitude(x, z)) < TROPIC; }

    /** The open slopes, clearings and fields of a green highland, without the bare earth of a dry summer. Bare ground, rock and the floor of woods stay. */
    private static Surface highlandTurf(Surface s, int code) {
        if (s.top() != COARSE_DIRT || code != WorldCoverSource.SHRUBLAND && code != WorldCoverSource.GRASSLAND && code != WorldCoverSource.CROPLAND
                && !(code == WorldCoverSource.TREE_COVER && s.trees() == 0)) return s;
        return new Surface(s.biome(), GRASS, s.under(), s.trees(), s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(), s.broadleaf());
    }

    /**
     * Relief v3's soil for a summer-dry (Mediterranean) column whose top is bare earth, whichever rule laid it there.
     * Land that is red from orbit keeps its colour. Woods keep the floor their own rules give them.
     */
    Surface summerDrySoil(Surface s, int code, Local local, int x, int z, int voxel) {
        if (local.zone() != ClimateZone.MEDITERRANEAN || !ReliefRock.natural(code) || code == WorldCoverSource.TREE_COVER
                || s.top() != COARSE_DIRT && s.top() != DIRT && !s.top().is(Blocks.PACKED_MUD)) return s;
        if (maps == null ? oldRegion(x, z, OldRegions::redRock) : reddish(x, z)) return s;
        // Turf needs earth under it: on lava and stone the bare patches are all grit and rock.
        BlockState top = MountainGround.soil(patches::getValue, x, z, maps != null && EarthMaps.granitic(rock(x, z)), !parched(local, x, z),
                code != WorldCoverSource.BARE && s.under() == DIRT, (mix(x, 0x534F494CL, z) >>> 11) * 0x1.0p-53, voxel);
        // Dead bushes and scrub grass stand on earth only.
        return top == s.top() ? s : new Surface(s.biome(), top, s.under(), s.trees(), s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(), s.broadleaf(),
                s.scrub() && (top == DIRT || top == COARSE_DIRT));
    }

    /**
     * Relief v3's ground seen from the side. Under its top a column is stone, so on a sheer face a top of any other rock is one odd
     * block on a grey wall, and the tops of a smooth face or a level bed line up in stripes. Only the rocks of {@link #cliffRock}
     * are drawn all the way down a face when they lie under the top as well: walls of high limestone, of basalt and of dry sandstone
     * and terracotta are made of them, top and side alike, and the tops of every other wall are stone. Andesite, a shade off stone,
     * stays as faint upright streaks.
     */
    private Surface faces(Surface s, int code, Local local, int x, int z, int steps, int voxel) {
        BlockState top = s.top();
        // Snow and pale ice lie on packed ice, which would show bright blue down the side of every step.
        if (s.under() == PACKED_ICE && top != BLUE_ICE && steps >= 1)
            return new Surface(s.biome(), top, top == GRAVEL ? STONE : top, 0, 0, 0, 0, 0, false);
        boolean lava = s.under() == BASALT, sheer = steps >= MountainGround.SHEER;
        if (s.under() != STONE && !lava || s.trees() > 0) return s;
        boolean rock = top == STONE || top == ANDESITE || top == DIORITE || top == TUFF || top == CALCITE || top == BASALT;
        // Where the ground falls at this column: read once, by whichever wall asks first.
        Fall fall = null;
        // Bare lava country, and the rims from which its ice has melted: cinder under scrub and grass is another matter.
        boolean streams = lava && (code == WorldCoverSource.BARE || code == WorldCoverSource.SNOW_AND_ICE) && (rock || top == BLACKSTONE || top == COARSE_DIRT);
        boolean asked = false, onCone = false;
        int kind = -1;
        if (steps >= 1 && (rock || lava || sheer && top == GRAVEL)) {
            kind = wallRock(x, z);
            // A cone is lava whatever the map calls its rock, on faces that break through its ice too.
            boolean basalt = lava || kind == EarthMaps.BASIC_VOLCANIC || kind == EarthMaps.BASIC_PLUTONIC;
            if (!basalt) { asked = true; onCone = cone(x, z); }
            if (basalt || onCone) {
                if (top == MOSS) return s;
                if (fall == null) fall = fall(x, z, voxel);
                if (sheer || MountainGround.steepBasalt(patches::getValue, x, z, fall.slope(), voxel))
                    return wall(s, MountainGround.basaltWall(patches::getValue, x, z, wallStreaks(fall, x, z, voxel), voxel));
            }
        }
        if (streams) {
            boolean old = weathered(x, z, local.temperature());
            if (fall == null) fall = fall(x, z, voxel);
            // Lava's rock lay in clumps of four kinds a few blocks across, which far terrain evens out into blots like camouflage. A quick
            // stand-in reads no heights kilometres off, so it follows no flow and draws streaks instead, or what far ground shows in their place.
            boolean quick = quick();
            LavaFlows.Over over = quick ? null : lavaFlows.over(broad::metres, (bx, bz) -> grid.groundMetresPerBlock(bx, bz), patches::getValue, x, z, voxel);
            // Between flows lies older ground. Moss takes the oldest flows first, lower down where it is warm and not dry.
            double green = Mth.clamp((local.temperature() - 5) / 11, 0, 0.75) * Mth.clamp((local.rain() - 250) / 600, 0, 1), gone = LavaFlows.gone(voxel);
            BlockState laid = quick && gone == 0 ? MountainGround.lava(patches::getValue, x, z, fall.dx(), fall.dz(), fall.slope(), old, voxel)
                    : MountainGround.slope(patches::getValue, x, z, over, fall.slope(), quick ? 1 : gone, old, green, voxel);
            return new Surface(s.biome(), laid, BASALT, 0, 0, 0, 0, 0, false);
        }
        if (sheer && (top == SANDSTONE || top == TERRACOTTA)) return wall(s, top);
        if (lava || !rock && top != GRAVEL) return s;
        int country = kind >= 0 ? kind : wallRock(x, z);
        boolean granite = EarthMaps.granitic(country);
        if ((granite || country == EarthMaps.METAMORPHIC) && (rock || sheer) && !(asked ? onCone : cone(x, z)) && highCountry(x, z)) {
            if (fall == null) fall = fall(x, z, voxel);
            // The map has one class for gneiss, schist and slate. Of these only massive gneiss stands in walls this steep.
            if (granite ? sheer || MountainGround.slab(patches::getValue, x, z, fall.slope(), voxel) : MountainGround.slab(patches::getValue, x, z, fall.slope() - 0.35, voxel))
                return wall(s, MountainGround.graniteWall(patches::getValue, x, z, fall.dx(), fall.dz(), Mth.clamp((local.rain() - 700) / 1800, 0, 1), !granite, voxel));
        }
        if (coolLimestone(local, x, z, voxel) && !(asked ? onCone : cone(x, z))) {
            if (fall == null) fall = fall(x, z, voxel);
            if (MountainGround.mountainside(patches::getValue, x, z, fall.slope(), voxel)) {
                if (sheer) return wall(s, MountainGround.limestoneWall(patches::getValue, x, z, wallStreaks(fall, x, z, voxel), voxel));
                top = MountainGround.limestone(patches::getValue, x, z, top, voxel);
                return new Surface(s.biome(), top, top == CALCITE || top == DIORITE ? top : STONE, 0, 0, 0, 0, 0, false);
            }
        }
        return sheer && rock && top != STONE && top != ANDESITE ? wall(s, STONE) : s;
    }

    /**
     * Relief v3's turf high in the mountains, where summers are too short for a meadow: thin, brown in places and broken by the
     * rock and scree round it, the more so the higher it lies and the nearer the edge the map gives it. Low arctic ground keeps its own.
     */
    private Surface alpineTurf(Surface s, int code, Local local, int x, int z, int y, double steep, int roll, int slope, int voxel, ModdedBiomes modded) {
        if (s.top() != GRASS && s.top() != MOSS && s.top() != PODZOL || s.under() != DIRT || code != WorldCoverSource.GRASSLAND
                && code != WorldCoverSource.SHRUBLAND && code != WorldCoverSource.MOSS_AND_LICHEN) return s;
        double thin = thinTurf(local, y);
        // The dwarf pine belt keeps its mats and the grass between them, near and far.
        if (thin <= 0 || forestV2 && columnMemo.get().dwarfPines) return s;
        // How much of the ground a pixel or three of the map away is something else, read on a lattice so that neighbours share it.
        CoverMemo memo = coverMemo();
        double metres = iceMetres(x, z);
        // Forest v2 asks once for a whole patch of columns, so that rock comes through in groups and not as single stones.
        long at = forestV2 ? patchOfColumns(x, z, voxel) : (long) x << 32 | z & 0xFFFFFFFFL;
        int px = (int) (at >> 32), pz = (int) at;
        int other = 0;
        for (int k = 0; k < 8; k++) {
            double reach = Math.max((k & 1) == 0 ? 12 / metres : 30 / metres, voxel);
            int beside = cover(memo, Math.floorDiv(px + (int) Math.round(RING_X[k] * reach), TURF_CELL) * TURF_CELL + TURF_CELL / 2,
                    Math.floorDiv(pz + (int) Math.round(RING_Z[k] * reach), TURF_CELL) * TURF_CELL + TURF_CELL / 2, voxel);
            if (beside == WorldCoverSource.BARE || beside == WorldCoverSource.SNOW_AND_ICE) other++;
        }
        BlockState top = MountainGround.turf(patches::getValue, px, pz, thin, other / 8.0, (mix(px, 0x54555246L, pz) >>> 11) * 0x1.0p-53, voxel);
        if (top == null) {
            Surface bare = groundCovered(WorldCoverSource.BARE, x, z, y, local, steep, roll, slope, voxel, modded);
            return bare == null ? s : bare;
        }
        // Firs do not climb this high, and what grows is short.
        int left = thin > 0.5 ? 0 : s.trees();
        return new Surface(s.biome(), top, DIRT, left, s.spruce(), s.birch(), top == GRASS ? s.grass() / 2 : 0, top == GRASS ? s.flowers() / 2 : 0, false, s.broadleaf());
    }

    /**
     * The column that answers for a forest v2 patch of ground, as x in the high half and z in the low: the nearest of
     * one point thrown into each cell two and a half voxels wide, so that patches are ragged and lie in no rows. With an
     * answer to each column, single stones lay among the grass like the squares of a chessboard.
     * The 3 by 3 search can miss the nearest point in about one column in 100,000, always the same way.
     */
    private long patchOfColumns(int x, int z, int voxel) {
        double cell = 2.5 * voxel;
        int cx = (int) Math.floor(x / cell), cz = (int) Math.floor(z / cell);
        double nearest = Double.MAX_VALUE, px = x, pz = z;
        for (int i = cx - 1; i <= cx + 1; i++) for (int j = cz - 1; j <= cz + 1; j++) {
            long h = mix(i, 0x54555250L, j);
            double atX = (i + (h >>> 40) * 0x1.0p-24) * cell, atZ = (j + (h >>> 16 & 0xFFFFFF) * 0x1.0p-24) * cell;
            double far = (atX - x) * (atX - x) + (atZ - z) * (atZ - z);
            if (far < nearest) {
                nearest = far;
                px = atX;
                pz = atZ;
            }
        }
        return (long) Math.floor(px) << 32 | (long) Math.floor(pz) & 0xFFFFFFFFL;
    }

    /**
     * Whether grit lies on a lichen field, from noise in world coordinates, so that near and far have it at the same places.
     * Its fine part, which only roughens the edges, fades out where the voxels are too coarse to show it, and from voxels
     * of 8 blocks out its patches widen with them, as turf's marks do, or they would be single voxels.
     */
    private boolean grit(int x, int z, int voxel) {
        double fine = voxel <= 1 ? 0.35 : voxel == 2 ? 0.25 : 0;
        double wide = MountainGround.mark(GRIT_WIDE, voxel);
        double lies = patches.getValue(x / wide - 27.3, z / wide + 41.9);
        if (fine > 0) lies += fine * patches.getValue(x / 5.0 + 63.1, z / 5.0 - 17.4);
        return lies > GRIT_LIES;
    }

    /** The width in blocks of the noise grit follows, and the value it must pass for grit to lie, about one column in five. */
    private static final double GRIT_WIDE = 26, GRIT_LIES = 0.42;

    /** Blocks each way over which forest v2 takes the slope that lays rock ribs, and what it is raised by to show as much rock. */
    private static final int RIB = 4;
    private static final double OPEN_RIBS = 1.18;

    /** Blocks between the points at which turf looks for rock round it. */
    private static final int TURF_CELL = 8;

    /** Mean of the warmest quarter, in degrees, below which turf high in the mountains thins out: a little over the tree line's. */
    private static final double ALPINE_WARMEST = 10;

    /**
     * How thin turf lies for its height and summers: 0 for a closed meadow to 1 for the last of it. It takes a winter: the high grassland
     * of the tropics, as cool all year round as an alpine summer, grows on through it and stays closed and green.
     */
    private static double thinTurf(Local local, int y) {
        return Mth.clamp((ALPINE_WARMEST - local.warmest()) / 3.5, 0, 1) * Mth.clamp((y - SEA - 900) / 700.0, 0, 1)
                * Mth.clamp((local.warmest() - local.temperature() - 3) / 3, 0, 1);
    }

        /**
         * Whether a mapped area of grass at a height keeps its own ground instead of a lawn: where relief v3's turf is clearly thin, on which
         * its outline drew a straight-edged green sheet. Towns tend and water theirs, however high they lie.
         */
        boolean wildTurf(int x, int z, int y) {
            return reliefV3 && cover != null && y > SEA + 900 && thinTurf(local(x, z, y), y) > 0.25 && !inTown(x, z, 1) && !inTown(x, z, 64);
        }

    /** Metres that the ground round a place must span for its steep rock to be granite or gneiss by the map, how far round, metres between the heights read, and blocks across a place. */
    private static final double HIGH = 215, HIGH_ROUND = 1400, HIGH_STEP = 350;
    private static final int HIGH_CELL = 256;
    private final RotatingCache<Long, Shared<Boolean>> highCells = new RotatingCache<>(1 << 10);
    private final ConcurrentHashMap<Long, CompletableFuture<Shared<Boolean>>> highInFlight = new ConcurrentHashMap<>();

    /**
     * Whether a face stands in country high enough for a wall of granite or gneiss. The map's class is a whole river basin's, and by the sea it runs on
     * from the next coast: the shale of the Cliffs of Moher, under 200 m high in the survey, is Galway's granite there. Walls and domes known for
     * their granite are higher. A whole place has one answer, with a wandering edge: one from column to column changed the rock in the middle of a face.
     */
    private boolean highCountry(int x, int z) {
        int cx = Mth.floor((x + 90 * patches.getValue(x / 210.0 + 14.9, z / 210.0 - 52.7)) / HIGH_CELL), cz = Mth.floor((z + 90 * patches.getValue(x / 210.0 - 38.1, z / 210.0 + 7.3)) / HIGH_CELL);
        // A quick stand-in has its own level's tiles only, and what they say is for it alone.
        int level = previewing.get()[0], zoom = level == 0 ? FAR_ZOOM : Math.min(FAR_ZOOM, zoom(level));
        long key = (long) (level == 0 ? 0 : zoom) << 58 | (cx & 0x1FFFFFFFL) << 29 | cz & 0x1FFFFFFFL;
        return shared(highCells, highInFlight, key, () -> highCell(level == 0 ? broad : plain[zoom], cx, cz)).value;
    }

    private boolean highCell(GlobalElevation dem, int cx, int cz) {
        double atX = (cx + 0.5) * HIGH_CELL, atZ = (cz + 0.5) * HIGH_CELL, mpb = grid.groundMetresPerBlock(atX, atZ), low = Double.MAX_VALUE, high = 0;
        if (!(mpb > 0)) return false;
        for (double east = -HIGH_ROUND; east <= HIGH_ROUND; east += HIGH_STEP) for (double south = -HIGH_ROUND; south <= HIGH_ROUND; south += HIGH_STEP) {
            double m = Math.max(0, dem.metres(atX + east / mpb, atZ + south / mpb));
            low = Math.min(low, m);
            high = Math.max(high, m);
            if (high - low >= HIGH) return true;
        }
        return false;
    }

    /** Metres down to the sea over which a cliff is followed, and up to its rim, a step at a time; the rise per run a cliff has somewhere, and what the rest of it has at least. */
    private static final double CLIFF_DOWN = 192, CLIFF_UP = 72, CLIFF_STEP = 24, CLIFF_STEEP = 1.05, CLIFF_REST = 0.42;

    /**
     * Relief v3's cliffs over a cool sea, bare from the rim to the foot. A survey of 30 m a point draws an upright cliff as a slope a hundred and
     * more metres deep, gentle at its foot and its rim, where grass broke up the Cliffs of Moher. Where it falls that steeply to the sea, all of
     * the slope is the cliff. Warm coasts, as Kauai's, are green down to the water, and woods stay.
     */
    private Surface seaCliff(Surface s, int code, Local local, int x, int z, int y, int voxel) {
        if (code != WorldCoverSource.GRASSLAND && code != WorldCoverSource.SHRUBLAND && code != WorldCoverSource.MOSS_AND_LICHEN && code != WorldCoverSource.BARE) return s;
        BlockState top = s.top();
        boolean bare = s.under() == STONE && (top == STONE || top == ANDESITE || top == DIORITE || top == TUFF || top == CALCITE || top == GRAVEL);
        if (s.under() != DIRT && !bare || y <= SEA + 4 || y > SEA + 400 || local.warmest() >= 17) return s;
        // Rock that is bare already is its own but for chalk and limestone, pale from rim to foot, and basalt, whose gentle foot lay under grey scree.
        Fall fall = fall(x, z, voxel);
        if (fall.slope() < CLIFF_REST) return s;
        int kind = wallRock(x, z);
        if (bare && kind != EarthMaps.CARBONATE && kind != EarthMaps.BASIC_VOLCANIC) return s;
        double mpb = grid.groundMetresPerBlock(x + 0.5, z + 0.5), run = Math.hypot(fall.dx(), fall.dz());
        if (!(mpb > 0) || !(run > 0)) return s;
        GlobalElevation dem = survey(voxel > 8 ? Math.min(WATER_ZOOM, zoom(Integer.numberOfTrailingZeros(voxel))) : WATER_ZOOM);
        double upX = fall.dx() / run / mpb, upZ = fall.dz() / run / mpb, last = dem.metres(x + 0.5 + upX * CLIFF_UP, z + 0.5 + upZ * CLIFF_UP), steepest = 0;
        for (double at = CLIFF_UP - CLIFF_STEP; at >= -CLIFF_DOWN; at -= CLIFF_STEP) {
            double ax = x + 0.5 + upX * at, az = z + 0.5 + upZ * at, m = dem.metres(ax, az);
            steepest = Math.max(steepest, (last - m) / CLIFF_STEP);
            last = m;
            // Low ground is the sea only where the map has water, or nothing as out at sea: a polder below a bluff is none.
            if (at > 0 || m >= 1.5) continue;
            int there = cover(Mth.floor(ax), Mth.floor(az), voxel);
            if (there != WorldCoverSource.WATER && there != WorldCoverSource.NO_DATA) continue;
            if (steepest < CLIFF_STEEP) return s;
            return wall(s, kind == EarthMaps.BASIC_VOLCANIC ? MountainGround.basaltWall(patches::getValue, x, z, wallStreaks(fall, x, z, voxel), voxel)
                    : kind == EarthMaps.CARBONATE ? MountainGround.limestoneWall(patches::getValue, x, z, wallStreaks(fall, x, z, voxel), voxel) : STONE);
        }
        return s;
    }

    /**
     * The kind of rock a steep face is made of. Where the map has loose sediment or water, as round Rio's Sugarloaf beside its bay, a face that
     * stands this steep is the solid rock mapped nearest to it, within some 30 km.
     */
    private int wallRock(int x, int z) {
        if (maps == null) return EarthMaps.NO_ROCK;
        int kind = rock(x, z);
        if (kind != EarthMaps.SEDIMENT && kind != EarthMaps.WATER && kind != EarthMaps.NO_ROCK) return kind;
        // From where rock() reads the map, whose borders wander, or the nearest rock would change along straight lines. It has 20 cells to a degree.
        ColumnMemo memo = frayedMemo(x, z);
        if (!memo.frayValid) return kind;
        double lat = memo.frayLat, lon = memo.frayLon, east = 0.05 / Math.max(0.1, Math.cos(Math.toRadians(lat)));
        for (int k = 0; k < 48; k++) {
            int out = k / 8 + 1, found = maps.rock(lat - RING_Z[k & 7] * 0.05 * out, lon + RING_X[k & 7] * east * out);
            if (found != EarthMaps.SEDIMENT && found != EarthMaps.WATER && found != EarthMaps.NO_ROCK && found < EarthMaps.EVAPORITE) return found;
        }
        return kind;
    }

    private static Surface wall(Surface s, BlockState rock) { return wall(s, rock, s.biome()); }
    private static Surface wall(Surface s, BlockState rock, Holder<Biome> biome) { return new Surface(biome, rock, rock, 0, 0, 0, 0, 0, false); }

    /** How the survey's ground falls over a few tens of metres round a column: metres to the east and south, and rise per run (0 where the grid has no scale). */
    private record Fall(double dx, double dz, double slope) {}

    /** The tiles relieved() reads, over a few tens of metres, so that no single step makes a slope. */
    private Fall fall(int x, int z, int voxel) {
        GlobalElevation dem = survey(voxel > 8 ? Math.min(WATER_ZOOM, zoom(Integer.numberOfTrailingZeros(voxel))) : WATER_ZOOM);
        double mpb = grid.groundMetresPerBlock(x + 0.5, z + 0.5), span = Math.max(mpb > 0 ? 24 / mpb : 24, voxel);
        double dx = dem.metres(x + 0.5 + span, z + 0.5) - dem.metres(x + 0.5 - span, z + 0.5), dz = dem.metres(x + 0.5, z + 0.5 + span) - dem.metres(x + 0.5, z + 0.5 - span);
        return new Fall(dx, dz, mpb > 0 ? Math.hypot(dx, dz) / (2 * span * mpb) : 0);
    }

    /** Streaks down a wall where water runs, about -1 to 1: drawn out along the way the ground falls, so they stand upright seen from the side. */
    private double wallStreaks(Fall fall, int x, int z, int voxel) {
        return MountainGround.wallStreak(patches::getValue, x - 431.7, z + 268.9, fall.dx(), fall.dz(), voxel);
    }

    /**
     * Whether relief v3 draws a column's bare rock or scree as fresh, pale limestone, if it is a {@link MountainGround#mountainside}: the
     * rock map gives one class to a whole river basin, so its valley fill and plains count as limestone too, and there the ground stays as it was.
     */
    private boolean coolLimestone(Local local, int x, int z, int voxel) {
        if (local.temperature() >= 9 || maps == null || rock(x, z) != EarthMaps.CARBONATE) return false;
        // Lower down and in warm country limestone weathers grey: the change is patchy over a few degrees of the yearly mean.
        double wide = MountainGround.mark(90, voxel);
        return local.temperature() + 2.5 * patches.getValue(x / wide - 14.8, z / wide + 83.6) < 6.5;
    }

    /** Blocks a stretch of footpath has one surface over, on a lattice fixed in the world, and across which a stretch in doubt follows its neighbours. */
    private static final int LEDGE_CELL = 8, LEDGE_BROAD = 32, LEDGE_MEMO = 64;
    private static final Object NO_LEDGE = new Object();

    /**
     * What a footpath is laid in where relief v3 draws steep bare rock, or null elsewhere. It is worked out once for a stretch, from the
     * slope, the mapped cover and the kind of rock at the middle of the lattice cell and not from single blocks: scree, thin turf and
     * beds change every few blocks, and a path that followed them came to pieces. No voxel size goes in, so near and far agree.
     *
     * @param x a point on the path's centre line, with {@code z}, so that its whole width has one answer
     */
    @Nullable BlockState ledge(int x, int z, int voxel) {
        if (!reliefV3 || cover == null || quick()) return null;
        int cx = Math.floorDiv(x, LEDGE_CELL), cz = Math.floorDiv(z, LEDGE_CELL);
        ColumnMemo memo = columnMemo.get();
        long key = (long) cx << 32 | cz & 0xFFFFFFFFL;
        int slot = (int) HashCommon.mix(key) & LEDGE_MEMO - 1;
        if (memo.ledgeKeys[slot] != key) {
            BlockState made = ledgeAt(cx * LEDGE_CELL + LEDGE_CELL / 2, cz * LEDGE_CELL + LEDGE_CELL / 2);
            memo.ledges[slot] = made == null ? NO_LEDGE : made;
            memo.ledgeKeys[slot] = key;
        }
        if (memo.ledges[slot] == NO_LEDGE) return null;
        BlockState path = (BlockState) memo.ledges[slot];
        return voxel > 1 ? MountainGround.dressed(path) : path;
    }

    @Nullable private BlockState ledgeAt(int x, int z) {
        CoverMemo covers = coverMemo();
        int code = cover(covers, x, z, 1);
        if (code == WorldCoverSource.BUILT_UP) return null;
        double slope = fall(x, z, 1).slope();
        // Nothing below lays rock on gentler ground.
        if (slope < 0.8 * MountainGround.LEDGE) return null;
        int y = SEA + Mth.floor(survey(WATER_ZOOM).metres(x + 0.5, z + 0.5));
        Strata.Layers beds = beds(x, z);
        Surface scree = new Surface(stonyPeaks, GRAVEL, STONE, 0, 0, 0, 0, 0, false);
        // Plateau tops keep their own ground.
        if (beds != null && beds.dress(scree, y, 1, 1) == scree) beds = null;
        Local local = local(x, z, y, false);
        boolean arid = switch (local.zone()) {
            case HOT_DESERT, HOT_STEPPE, TROPICAL_DRY, COLD_DESERT, COLD_STEPPE -> true;
            default -> false;
        };
        int bare = bareRound(covers, x, z);
        if (bare == 2 || bare == 3) bare = bareRound(covers, broad(x), broad(z));
        // Lava comes before the climate, as in the ground itself: a dry volcano is no canyon.
        boolean lava = beds == null && bare >= 3 && bareLava(x, z);
        double limit;
        if (beds != null || lava) limit = MountainGround.LEDGE;
        // Dry country's slopes are sand and grit up to its cliffs.
        else if (arid) limit = bare >= 3 && redRock(x, z) ? MountainGround.LEDGE : 0.95;
        else if (bare >= 3) limit = MountainGround.LEDGE;
        else if (code == WorldCoverSource.TREE_COVER) limit = 1.4;
        else limit = thinTurf(local, y) > 0.5 ? MountainGround.LEDGE : 1;
        // Where the slope is in doubt, the country round it decides, so that a path goes over once and not at every bump.
        if (slope < 0.8 * limit || slope < 1.25 * limit && fall(broad(x), broad(z), 1).slope() < limit || inTown(x, z, 1)) return null;
        if (beds != null) return MountainGround.bedded(beds::at, y);
        // On black lava stone, for the grey streams in it are tuff.
        if (lava) return STONE;
        // Dry cliffs under scrub or grass are drawn as grey rock.
        if (arid && bare >= 3) return MountainGround.bedded(this::band, y);
        if (bareLava(x, z)) return STONE;
        // Gentle limestone scree is mostly grey gravel and andesite; steeper it is pale diorite and calcite.
        if (coolLimestone(local, x, z, 1)) return fall(broad(x), broad(z), 1).slope() < 0.45 ? TUFF : ANDESITE;
        double kind = 0.75 * patches.getValue(x / 143.0 - 211.4, z / 143.0 + 17.6) + 0.25 * patches.getValue(x / 37.0 + 5.5, z / 37.0 - 119.1);
        BlockState rock = maps == null ? STONE : ReliefRock.rock(rock(x, z), false, kind, y);
        return rock == TUFF ? Blocks.DEEPSLATE.defaultBlockState() : rock == BASALT ? STONE : rock == DIORITE && rock(x, z) != EarthMaps.CARBONATE ? ANDESITE : TUFF;
    }

    private static int broad(int at) { return Math.floorDiv(at, LEDGE_BROAD) * LEDGE_BROAD + LEDGE_BROAD / 2; }

    /** At how many of five points round a place the map shows bare ground, or snow, which holds on no steep face. */
    private int bareRound(CoverMemo covers, int x, int z) {
        int bare = 0;
        for (int k = 0; k < 5; k++) {
            int code = cover(covers, x + (k == 1 ? 12 : k == 2 ? -12 : 0), z + (k == 3 ? 12 : k == 4 ? -12 : 0), 1);
            if (code == WorldCoverSource.BARE || code == WorldCoverSource.SNOW_AND_ICE) bare++;
        }
        return bare;
    }

    /**
     * Whether a mapped path has no surface of its own at a voxel: relief v3 lays none on snow and ice, where a real one is only
     * footprints and marker poles. It asks what the ground is drawn from, frayed edge, bare faces and the unmapped ice of Antarctica included.
     */
    boolean snowedUnder(int x, int z, int voxel) {
        if (!reliefV3 || cover == null) return false;
        int code = groundCover(x, z, voxel);
        if (code != WorldCoverSource.SNOW_AND_ICE && code != WorldCoverSource.NO_DATA) return false;
        int[] ground = {0, DRY};
        if (voxel == 1) ground[0] = surfaceY(x, z); else farGround(Integer.numberOfTrailingZeros(voxel), x, z, ground);
        int y = ground[0];
        // Where the map ends the ground has its climate's cover, but for the beaches.
        if (code == WorldCoverSource.NO_DATA && (y <= SEA + 4 || typical(local(x, z, y).zone()) != WorldCoverSource.SNOW_AND_ICE)) return false;
        double wx = patchX(x, z), wz = patchZ(x, z), patch = groundPatch(x, z, wx, wz);
        // A face too steep for snow is ice low down and rock higher up.
        if (tooSteepForSnow(x, z, y, wx, wz, patch, voxel)) return y < SEA + 600;
        return !meltedBack(patch, raggedness(x, z, voxel), x, z, voxel);
    }

    /** Whether ground mapped as snow and ice is a face too steep to hold snow, on the survey's slope over a few blocks, not the block steps, which detail roughens. */
    private boolean tooSteepForSnow(int x, int z, int y, double wx, double wz, double patch, int voxel) {
        return exposedFace(alpineFaces, y, surveySlope(x, z), alpineFaces && voxel >= 8 ? 0.8 * patches.getValue(wx, wz) : patch);
    }

    private double patchX(int x, int z) { return x / 31.0 + 0.7 * patches.getValue(x / 70.0 + 41.3, z / 70.0 - 7.7); }
    private double patchZ(int x, int z) { return z / 31.0 + 0.7 * patches.getValue(x / 70.0 - 13.9, z / 70.0 + 28.1); }

    /** The noise a ground's patches follow, about -1 to 1, at its warped place. */
    private double groundPatch(int x, int z, double wx, double wz) {
        return 0.8 * patches.getValue(wx, wz) + 0.25 * patches.getValue(x / 7.0 + 5.5, z / 7.0 - 2.2)
                + ((mix(x, 0x50415443L, z) & 1023) / 511.5 - 1) * 0.18;
    }

    /** Whether a snowfield's ragged edge has melted back from a column the map calls snow and ice. */
    private boolean meltedBack(double patch, double ragged, int x, int z, int voxel) {
        return ragged > 0 && (patch < 0.1 - 1.35 * (1 - ragged) && snowEdge(x, z, voxel, 6) || patch < -0.3 - 0.95 * (1 - ragged) && snowEdge(x, z, voxel, 16));
    }

    /**
     * How much of a snowfield's ragged edge relief v3 draws at a voxel, 0 to 1. Voxels wider than the strip would fray one
     * many times its width, so theirs stay whole. A metre changes its blocks with latitude, so it fades out over a range
     * rather than ending at a parallel; at a metre a block every voxel lies well off the slope.
     */
    double raggedness(int x, int z, int voxel) {
        return Mth.clamp((7.5 - iceMetres(x, z) * voxel) / 3, 0, 1);
    }

    /** Whether a snow and ice column lies within some metres of ground the map does not show as snow and ice. */
    private boolean snowEdge(int x, int z, int voxel, int metres) {
        int reach = Math.max(metres, 2 * voxel);
        if (reliefV3) {
            reach = Math.max((int) Math.round(metres / iceMetres(x, z)), voxel);
        }
        for (int k = 0; k < 8; k += 2) {
            int code = cover(x + (int) RING_X[k] * reach, z + (int) RING_Z[k] * reach, voxel);
            // Where the map ends there is no telling what lies beside the ice, and water is no ground to melt back into.
            if (code != WorldCoverSource.SNOW_AND_ICE && !(reliefV3 && (code == WorldCoverSource.NO_DATA || code == WorldCoverSource.WATER))) return true;
        }
        return false;
    }

    /** Bare rock in a biome where snow does not lie, for faces too steep to hold it. */
    private Surface rock(int x, int z, int y, int voxel) {
        BlockState top = alpineFaces ? faceRock(x, z, y, voxel, voxel < 8 ? rockKind(x, z) : 0, -0.1) : STONE;
        return new Surface(stonyPeaks, top, STONE, 0, 0, 0, 0, 0, false);
    }

    /** Rise per run of the elevation survey across eight blocks either way. */
    private double surveySlope(int x, int z) {
        // The tiles as they are: snow and ice hold no towns or forest, and far levels read this too.
        GlobalElevation dem = survey(WATER_ZOOM);
        double dx = dem.metres(x + 8.5, z + 0.5) - dem.metres(x - 7.5, z + 0.5), dz = dem.metres(x + 0.5, z + 8.5) - dem.metres(x + 0.5, z - 7.5);
        return Math.sqrt(dx * dx + dz * dz) / (16 * grid.groundMetresPerBlock(x, z));
    }

    // A rise of one metre per metre is 45 degrees. Expose steep rock in broken bands
    // without turning low icefalls or level glacial shelves into bare ground.
    static boolean exposedFace(boolean alpine, int y, double face, double patch) {
        if (alpine && y > SEA + 600) {
            double high = Math.min(1, (y - SEA - 600) / 900.0);
            double old = patch > 0.3 ? 1.3 : 1.6;
            return face > old + high * (1.15 - 0.32 * patch - old);
        }
        return face > 1.6 || face > 1.3 && patch > 0.3;
    }

    /** Keep coherent outcrops on distant and poorly surveyed slopes. Only the material
     * varies. The finer grain fades out before it becomes isolated pixels at distance. */
    private BlockState faceRock(int x, int z, int y, int voxel, double grain, double paleThreshold) {
        if (!alpineFaces) return paleRock(x, z) ? (grain < paleThreshold ? DIORITE : ANDESITE) : STONE;
        double large = patches.getValue(x / 112.0 + 8.6, z / 112.0 - 11.8);
        double kind = 0.65 * large + 0.35 * patches.getValue(x / 41.0, z / 41.0);
        kind += Math.max(0, 1 - voxel / 8.0) * 0.28 * grain;
        boolean granite = maps != null && EarthMaps.granitic(rock(x, z));
        if (granite || y < SEA + 1500 + 400 * large && glacierFed(x, z))
            return kind < paleThreshold ? DIORITE : ANDESITE;
        return kind < -0.42 ? TUFF : kind < -0.1 ? ANDESITE : STONE;
    }

    /**
     * Which of a bare ground's rocks lies at a column, about -1 to 1: clumps and streaks a few blocks across, with only a
     * slight jitter at their edges, so rock, scree and cinders mottle the ground rather than speckling it block by block.
     */
    private double rockKind(int x, int z) {
        return 0.7 * patches.getValue(x / 9.0 + 71.3, z / 9.0 - 33.1) + 0.3 * patches.getValue(x / 3.5 - 8.8, z / 3.5 + 14.2)
                + ((mix(x, 0x4B494E44L, z) & 1023) / 511.5 - 1) * 0.06;
    }

    /** Sandy or gravel coast, substituting volcanic black sand or coral white sand when a biome mod provides them. */
    Surface beachSurface(int x, int z, double t, double steep, boolean dune) {
        return beachSurface(x, z, t, steep, dune, 0, this.modded);
    }

    private Surface beachSurface(int x, int z, double t, double steep, boolean dune, int palms, ModdedBiomes modded) {
        if (t < PALM_MIN_TEMPERATURE) palms = 0;
        if (modded.hasBlackSand() && (volcanic(x, z) || maps != null && EarthMaps.volcanic(rock(x, z))))
            return beachWithPalms(t < 0 ? snowyBeach : beach, modded.blackSand, t < 0 ? 0 : palms);
        if (t < 0) return new Surface(snowyBeach, SAND, SAND, 0, 0, 0, 0, 0, false);
        if (!dune && t < 6 && steep > 0.4 && modded.gravelBeach != beach)
            return new Surface(modded.gravelBeach, GRAVEL, GRAVEL, 0, 0, 0, 0, 0, false);
        Holder<Biome> biome = dune ? modded.duneBeach : beach;
        if (modded.hasWhiteSand() && t > 22 && maps != null) {
            int r = rock(x, z);
            if (r == EarthMaps.CARBONATE || r == EarthMaps.NO_ROCK)
                return beachWithPalms(biome, modded.whiteSand, palms);
        }
        return beachWithPalms(biome, SAND, palms);
    }

    private static Surface beachWithPalms(Holder<Biome> biome, BlockState sand, int palms) {
        return palms > 0
                ? new Surface(biome, sand, sand, palms, 0, 0, 0, 0, false, Tree.JUNGLE)
                : new Surface(biome, sand, sand, 0, 0, 0, 0, 0, false);
    }

    /**
     * Ground mapped as forest with no trees on it, in worlds pinned to forest v2: the climate's meadow, open boreal ground
     * or the dwarf belt, under snow where the woods that would stand there are.
     */
    private Surface clearing(int x, int z, int y, Local local, boolean dwarf, double patch, boolean moor, int roll, int voxel, ModdedBiomes modded) {
        boolean above = EarthForestV2.aboveTreeLine(local);
        boolean snowy = above ? coldSnowy(x, z, local)
                : local.temperature() < 0 && forest(local, patch, x, z, y, voxel, modded).biome().value().getBaseTemperature() < 0.15f;
        if (snowy) return opened(new Surface(snowyPlains, borealGround(GRASS, patch, x, z, voxel), DIRT, 0, 0, 0, 160, 170, false));
        if (dwarf) {
            if (customTrees() && EarthRegionalWoods.dwarfPines(ecoregion(x, z))) {
                // The map sees low trees here, so all but the gaps between the thickets are mats, as far as the ground holds them.
                double thick = Mth.clamp((thicket(x, z) + 0.45) / THICKET_EDGE, 0, 1);
                if (thick > 0) thick *= matGround(x, z, voxel);
                if (thick > 0) return dwarfPineBelt(x, z, thick, patch, voxel, modded);
            }
            return opened(EarthForestV2.dwarfBelt(modded, GRASS, DIRT));
        }
        return opened(grassland(GRASS, x, z, y, above ? local : woodClimate(local), patch, moor, roll, null, true, voxel, modded));
    }

    /** A forest v2 column's climate for its woods: up to the tree line, near-tundra grows what the taiga does. */
    private static Local woodClimate(Local local) {
        return local.zone() != ClimateZone.TUNDRA && local.zone() != ClimateZone.ICE ? local
                : new Local(ClimateZone.SUBARCTIC, local.temperature(), local.warmest(), local.rain(), local.koppen());
    }

    private Surface grassland(BlockState top, int x, int z, int y, Local local, double patch, boolean moor, int roll, @Nullable BlockState rocky, int voxel, ModdedBiomes modded) {
        return grassland(top, x, z, y, local, patch, moor, roll, rocky, false, voxel, modded);
    }

    /** Open grass in a climate: savanna, steppe, meadow, prairie or moor. {@code cleared} where the caller takes its trees off anyway. */
    private Surface grassland(BlockState top, int x, int z, int y, Local local, double patch, boolean moor, int roll, @Nullable BlockState rocky, boolean cleared, int voxel, ModdedBiomes modded) {
        if (moor) return moor(WorldCoverSource.GRASSLAND, x, z, local, patch, roll, rocky, voxel, modded);
        // Subalpine meadows among conifers.
        if (subalpine(y, local) && top == GRASS && !montaneGrassland(x, z)) {
            Surface meadow = new Surface(modded.firClearing, top, DIRT, 12, 10, 0, 300, 340, true);
            double reading = forestV2 && !cleared ? openStand(x, z, voxel) : -1;
            return reading >= 0 && reading < EarthForestV2.OPEN ? opened(meadow) : meadow;
        }
        return switch (local.zone()) {
            // Savanna and steppe grass, dry for much of the year.
            // Where the dry season is long, as on the Serengeti, the grass is grazed and burnt down to bare earth in patches.
            // The drier, the more bare earth and the fewer trees: the Serengeti's short-grass plains, under 900 mm, are open
            // tan grass and dust with no trees, as acacias stand only in the wooded country the map shows as trees or shrubs.
            case TROPICAL_DRY, HOT_DESERT, HOT_STEPPE -> {
                double dust = 0.15 - Mth.clamp((1100 - local.rain()) / 1200, 0, 0.5);
                // Bushveld and warm tropical steppes carry light scattered acacias where rain reaches 350 mm; true desert stays treeless.
                int trees = local.zone() == ClimateZone.HOT_DESERT || local.rain() < 350 ? 0
                        : local.zone() == ClimateZone.HOT_STEPPE || tropicalGrassland(x, z) ? 6
                        : local.rain() < 900 ? 0 : 2;
                yield new Surface(local.rain() < 900 ? savanna : modded.lushSavanna, top == GRASS && local.rain() < 1100 && patch > dust ? scrubGround(x, z) : top,
                        DIRT, trees, 0, 0, 380, 390, false, Tree.ACACIA);
            }
            // Junipers on the cold steppes.
            case COLD_DESERT, COLD_STEPPE -> new Surface(modded.scrubland, top, DIRT, 2, 10, 0, 380, 390, false);
            // Mediterranean meadows are parched brown by summer: as much bare earth as grass.
            // Where summers are long and hot, as in Tuscany and Provence, the grass is straw and olive, never lawn green.
            case MEDITERRANEAN -> new Surface(parched(local, x, z) ? modded.rockyShrubland : modded.grassland, top == GRASS && patch > -0.1 ? COARSE_DIRT : top, DIRT,
                    parched(local, x, z) ? 0 : 1, 0, 0, 300, 320, false);
            // Rainforest clearings and floodplain meadows: jungle ground among scattered trees, not open prairie.
            case RAINFOREST -> new Surface(modded.tropics, top, DIRT, 5, 0, 0, 380, 400, true, Tree.JUNGLE);
            // Alpine and arctic meadows.
            case TUNDRA, ICE -> new Surface(modded.tundra, top, DIRT, 0, 0, 0, 300, 360, false);
            case SUBPOLAR_OCEANIC -> new Surface(modded.grassland, top, DIRT, 0, 0, 0, 330, 350, false);
            // Iceland's lowlands are subarctic by Köppen but their open grass has no spruce on it, as on the subpolar coasts.
            // The ground keeps the moss and peat among its grass that any subarctic heath has: all grass, it lay as a lawn.
            case SUBARCTIC -> subpolarOpen(local) ? new Surface(modded.grassland, borealGround(top, patch, x, z, voxel), DIRT, 0, 0, 0, 330, 350, false)
                    : boreal(borealGround(top, patch, x, z, voxel), top == GRASS ? 1 : 0, modded);
            // Sunflower fields on the continental steppes and farmland.
            case CONTINENTAL -> patch > 0.45 ? new Surface(sunflowerPlains, top, DIRT, 1, 0, 1, 330, 420, false)
                    : new Surface(modded.prairie, top, DIRT, 1, 0, 1, 330, 380, false);
            default -> new Surface(modded.grassland, top, DIRT, 1, 0, 1, 330, 380, false);
        };
    }

    /**
     * Whether a subarctic climate is the cool maritime kind, where open land is treeless: summers too cool for spruce
     * (the warmest month under 11.5 °C, near the treeline's 10 °C) yet winters so mild the year averages above freezing,
     * as in Iceland, the Aleutians and the outer Norwegian coast. Continental tundra edges, with the same cool summers,
     * average far below freezing and keep their scattered spruce. So does the subalpine belt of mountains such as the
     * Alps, cool in summer only for its height: its seasons swing as widely as the lowlands' below, so its warmest
     * month stands more than {@value #SUBPOLAR_SWING} degrees over the year's mean, where an ocean-tempered one's does not.
     */
    static boolean subpolarOpen(Local local) {
        return local.zone() == ClimateZone.SUBARCTIC && local.warmest() < SUBPOLAR_WARMEST && local.temperature() > 0
                && local.warmest() - local.temperature() < SUBPOLAR_SWING;
    }

    static final double SUBPOLAR_WARMEST = 11.5;

    /** Most degrees the warmest month stands over the year's mean in an ocean-tempered climate (Iceland 4 to 7, the Alps 9). */
    static final double SUBPOLAR_SWING = 8;

    /** Whether the canopy map measures the stand here under 4 m: scrub, not trees. Unmeasured ground is not low. */
    private boolean lowStand(int x, int z, int voxel) {
        double height = lowHeight(x, z, voxel);
        return height >= 0 && height < 4;
    }

    /** Open boreal ground, between the forests of the taiga: moss and podzol among dark grass, a few spruces. */
    private Surface boreal(BlockState top, int trees, ModdedBiomes modded) {
        return new Surface(modded.firClearing, top, DIRT, 8 * trees, 10, 1, 300, 320, true);
    }

    /** {@link #borealGround(BlockState, double)}, but in relief v3 turf with tufts: the patches drew orange and green swirls on every alpine meadow. */
    private BlockState borealGround(BlockState top, double patch, int x, int z, int voxel) {
        return !reliefV3 ? borealGround(top, patch) : top != GRASS ? top
                : MountainGround.heath(patches::getValue, x, z, (mix(x, 0x48454154L, z) >>> 11) * 0x1.0p-53, voxel);
    }

    /** Open subarctic ground: patches of moss and of podzol among the grass, wherever the ground is not rock or snow already. */
    static BlockState borealGround(BlockState top, double patch) {
        return top != GRASS ? top : patch > 0.35 ? MOSS : patch < -0.4 ? PODZOL : GRASS;
    }

    /** Whether a land cover class is marsh or mangrove, which meets the sea without a beach. */
    static boolean marshy(int code) { return code == WorldCoverSource.WETLAND || code == WorldCoverSource.MANGROVES; }

    /**
     * Returns {@link WorldCoverSource#MANGROVES} or {@link WorldCoverSource#WETLAND} when a dry coastal
     * {@code WATER}/{@code NO_DATA} pixel lies inside a marsh or mangrove estuary/delta, else {@code NO_DATA}.
     * Exposed sea-surrounded offshore specks stay beach sand even when a marsh sample lies 8 blocks away,
     * and {@link #seaSurrounded} is skipped on coarse far LODs ({@code voxel >= SHORE_VOXEL}) and quick previews.
     */
    private int marshyFallback(int x, int z, int voxel, int coverCode) {
        int candidate = WorldCoverSource.NO_DATA;
        if (marshy(coverCode)) candidate = coverCode;
        else {
            int step = Math.max(8, voxel);
            for (int i = 0; i < 8; i += 2) {
                int near = cover(x + (int) (RING_X[i] * step), z + (int) (RING_Z[i] * step), voxel);
                if (marshy(near)) { candidate = near; break; }
            }
            if (candidate == WorldCoverSource.NO_DATA) {
                int eco = ecoregion(x, z);
                if (eco != 0) {
                    int biome = Ecoregions.get().biome(eco);
                    if (biome == Ecoregions.MANGROVE) candidate = WorldCoverSource.MANGROVES;
                    else if (biome == Ecoregions.FLOODED_GRASSLAND) candidate = WorldCoverSource.WETLAND;
                }
            }
        }
        if (candidate == WorldCoverSource.NO_DATA) return WorldCoverSource.NO_DATA;
        if (voxel < SHORE_VOXEL && !quick() && seaSurrounded(x, z)) return WorldCoverSource.NO_DATA;
        return candidate;
    }

    /**
     * Whether a Mediterranean climate's summers are long, hot and dry, as on the coasts of Provence, Tuscany, Greece,
     * Andalusia and California, where open ground is garrigue and straw-coloured grass rather than green meadow.
     */
    private static boolean parched(Local local) {
        return local.zone() == ClimateZone.MEDITERRANEAN && local.warmest() >= 19 && local.temperature() >= 10 && local.rain() < 1100;
    }

    /** The same for open ground at a column: in relief v3 a wet tropical highland is not parched, however warm it is. */
    private boolean parched(Local local, int x, int z) { return parched(local) && !(reliefV3 && tropicalHighland(local, x, z)); }

    /**
     * Garrigue and dry maquis: pale limestone, scree and dust with low scrub between, more of it bare the drier the place, and
     * a few low oaks and azaleas. The bare share comes in patches tens of metres across, broken up grain by grain at their edges.
     * Relief v3 lays dark tuff for the palest rock where the country is lava, which has no limestone.
     */
    private Surface garrigue(int x, int z, Local local, double patch, @Nullable BlockState rocky, int trees, ModdedBiomes modded) {
        double bare = Mth.clamp((1100 - local.rain()) / 600, 0.35, 0.8);
        // Each kind of rock and dust lies in clumps a few blocks across, so the ground is mottled rather than salt and pepper.
        double kind = patches.getValue(x / 6.0 + 13.1, z / 6.0 - 7.7) + ((mix(x, 0x524F434BL, z) & 1023) / 511.5 - 1) * 0.25;
        BlockState top = rocky != null ? rocky : patch < (0.5 - bare) * 0.9 ? GRASS
                : kind < -0.45 ? reliefV3 && onLava(x, z) ? TUFF : DIORITE : kind < -0.15 ? GRAVEL : kind < 0.2 ? TUFF : kind < 0.45 ? COARSE_DIRT : ANDESITE;
        return new Surface(modded.rockyShrubland, top, top == GRASS || top == COARSE_DIRT ? DIRT : STONE, top == GRASS ? 5 * trees : 0, 0, 0, 260, 270, false,
                patch < 0 ? Tree.AZALEA : Tree.OAK);
    }

    /** Peatland cells, in blocks, and whether each lies on broad, level ground. */
    private static final int PEAT_CELL = 256;
    private final HydroCache<Boolean> levelCells = new HydroCache<>(1 << 17, age);

    /**
     * Whether open boreal ground is peatland: the subarctic's broad, level plains, where water cannot drain away and moss
     * and peat build up for thousands of years, as in the Hudson Bay Lowlands, the West Siberian Plain and Finland's
     * aapa mires. Hills and valleys between them drain, and keep the taiga's usual open ground.
     */
    private boolean peatland(int code, int x, int z, Local local, int eco) {
        if (local.zone() != ClimateZone.SUBARCTIC || code != WorldCoverSource.WETLAND && code != WorldCoverSource.MOSS_AND_LICHEN
                && code != WorldCoverSource.SHRUBLAND && code != WorldCoverSource.GRASSLAND) return false;
        // Arctic tundra basins (tundra ecoregion or below the 10 C treeline) stay tundra rather than boreal bogs;
        // local.warmest() is warmest-quarter mean (ET/EF handle exact Köppen), so cold boreal lowlands
        // (Hudson Bay, West Siberia) keep peatlands even when annual mean < -3 C.
        if (local.warmest() < 10 || local.koppen() == ClimateSource.ET || local.koppen() == ClimateSource.EF) return false;
        if (eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.TUNDRA) return false;
        // How level the ground lies is read from fine tiles: a quick stand-in leaves mires as the open ground round them.
        if (quick()) return false;
        // Cells blended into their neighbours along a wandering line, so a mire's edge is never a grid of squares.
        double fx = x / (double) PEAT_CELL - 0.5 + warpX.getValue(x / 151.0, z / 151.0) * 0.45;
        double fz = z / (double) PEAT_CELL - 0.5 + warpZ.getValue(x / 151.0, z / 151.0) * 0.45;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz, share = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++)
            if (levelCell(ix + i, iz + j)) share += (i == 0 ? 1 - tx : tx) * (j == 0 ? 1 - tz : tz);
        return share > 0.5;
    }

    /** Whether the ground two kilometres round a cell's middle lies within a few metres of it on every side. */
    private boolean levelCell(int cx, int cz) {
        long key = (long) cx << 32 | cz & 0xFFFFFFFFL;
        Boolean known = levelCells.get(key);
        if (known != null) return known;
        int made = age();
        GlobalElevation dem = elevation[FAR_ZOOM];
        double px = (cx + 0.5) * PEAT_CELL, pz = (cz + 0.5) * PEAT_CELL, here = dem.metres(px, pz);
        boolean level = true;
        for (int k = 0; k < 8 && level; k++) level = Math.abs(dem.metres(px + RING_X[k] * 2000, pz + RING_Z[k] * 2000) - here) <= 10;
        levelCells.put(key, level, made);
        return level;
    }

    /** Points a side at which {@link #pooled} reads a far voxel. */
    private static final int POOL_SAMPLES = 4;

    /**
     * Whether a column is a pool: whether the pool noise there, {@code noise} at a block's x and z, lies over
     * {@code above}. Pools are a few dozen blocks across, and a far voxel read at its middle alone took the
     * answer of one spot for ground up to 256 blocks wide: beyond a few kilometres the pools broke up into
     * single voxels of water scattered at random over the marsh, as all across the Everglades, which shimmered
     * and lit up one by one in a shader's reflections. A far voxel reads {@value #POOL_SAMPLES} points a side
     * spread over its ground and is a pool where most of them are, as wide sloughs stay; cubes read their own
     * spot as ever.
     */
    private static boolean pooled(int x, int z, int voxel, double above, java.util.function.DoubleBinaryOperator noise) {
        if (voxel <= 1) return noise.applyAsDouble(x, z) > above;
        int n = Math.min(voxel, POOL_SAMPLES), wet = 0;
        double step = (double) voxel / n, from = -voxel / 2.0 + step / 2;
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++)
            if (noise.applyAsDouble(x + from + i * step, z + from + j * step) > above) wet++;
        return 2 * wet > n * n;
    }

    /**
     * Peat bog and fen: dark sphagnum and wet peat among sedge, with pools a few metres across, and a few small
     * black spruces on the drier hummocks. The map's wetland has the most pools and the fewest trees.
     */
    private Surface peat(int code, int x, int z, double patch, int voxel, Local local, ModdedBiomes modded) {
        boolean wet = code == WorldCoverSource.WETLAND;
        // Where the woods and open ground round the mire lie under snow, the mire is frozen and snowed on too (#268),
        // so a bog never shows as a dark, thawed patch in snowy tundra.
        boolean frozen = frozenPeat(local.temperature());
        Holder<Biome> biome = frozen ? snowyPlains : modded.bog;
        if (pooled(x, z, voxel, wet ? 0.5 : 0.7, (px, pz) ->
                patches.getValue(px / 37.0 + 61.3, pz / 37.0 - 27.1) + patches.getValue(px / 13.0 - 4.4, pz / 13.0 + 3.7) * 0.3))
            return new Surface(biome, frozen ? Blocks.ICE.defaultBlockState() : POOL, MUD, 0, 0, 0, 0, 0, false);
        // Seen from above a mire is nearly black: wet peat and dark sedge, with only flecks of bright sphagnum and rusty podzol.
        int grain = (int) Math.floorMod(mix(x, 0x50454154L, z), 100);
        BlockState top = patch > -0.05 ? MUD : patch < -0.55 ? MOSS : grain < 4 ? PODZOL : GRASS;
        // Snow lies on grass, moss and podzol but not on mud, so a frozen mire's wet peat is moss under the snow.
        if (frozen && top == MUD) top = MOSS;
        return new Surface(biome, top, DIRT, top == GRASS ? (wet ? 3 : 7) : 0, 10, 0, 300, 310, true);
    }

    /**
     * Annual mean, in degrees, below which the boreal forest is snowy taiga and a boreal mire freezes with it: where it is
     * this cold, all the open ground round a mire (tundra moss, scrub and grass) lies under snow too.
     */
    static final double SNOWY_TAIGA = -10;

    /** Whether a peatland column's ground is frozen and under snow, as the woods and open ground round it are. */
    static boolean frozenPeat(double temperature) { return temperature < SNOWY_TAIGA; }

    /** Heather moor: dark, brown ground of peat and podzol among the grass, with ferns, few flowers and fewer trees. */
    private Surface moor(int code, int x, int z, Local local, double patch, int roll, @Nullable BlockState rocky, int voxel, ModdedBiomes modded) {
        BlockState top = rocky != null ? rocky : patch > 0.55 || roll < 15 ? PODZOL : patch < -0.6 && roll < 50 ? COARSE_DIRT : GRASS;
        boolean subpolar = local.zone() == ClimateZone.SUBPOLAR_OCEANIC || local.warmest() < SUBPOLAR_WARMEST;
        boolean openCover = code == WorldCoverSource.MOSS_AND_LICHEN || code == WorldCoverSource.GRASSLAND;
        double height = standHeight(x, z, voxel);
        int trees;
        if (height < 0) trees = 1;
        else if (subpolar || openCover) trees = height >= 4 ? 1 : 0;
        else trees = height == 0 ? 0 : 1;
        Holder<Biome> biome = local.zone() == ClimateZone.SUBPOLAR_OCEANIC && modded.moor == taiga ? meadow : modded.moor;
        return new Surface(biome, top, DIRT, trees, subpolar ? 3 : 10, subpolar ? 7 : 0, 330, 345, true);
    }

    /** Sagebrush steppe: dead bushes and tufts on bare dirt, a few junipers. */
    private Surface sagebrush(BlockState top, int trees, ModdedBiomes modded) { return new Surface(modded.scrubland, top, DIRT, 2 * trees, 10, 0, 300, 310, false); }

    /** Bare ground between the shrubs of a dry plain: red sand on the Colorado Plateau, else tan and grey dirt. */
    private BlockState scrubGround(int x, int z) {
        if (redRock(x, z)) return RED_SAND;
        // Pale alkaline soil among the dirt, so from afar the ground reads the tan grey it is.
        return Math.floorMod(mix(x, 0x53414745L, z), 100) < 40 ? LIGHT_GRAY_TERRACOTTA : COARSE_DIRT;
    }

    /**
     * A column's ground dressed in the strata's rock, if it lies in layered country. A salt pan's crust (ground over
     * {@code salt}) lies on the basin's fill, over whatever rock the strata put deep under it, and stays as it is:
     * Badwater's floor, deep in the Grand Canyon's sequence by the height of the mountains round it, was dark schist (#338).
     */
    static Surface dressed(@Nullable Strata.Layers rock, Surface ground, BlockState salt, int y, double steep, int voxel) {
        return rock == null || ground.under() == salt ? ground : rock.dress(ground, y, steep, voxel);
    }

    /**
     * How steep layered country's ground counts at the first far level in relief v3. Close by, a step or two of a block is a gentle slope and
     * keeps its sand; far levels want it level, since over many blocks a side of benches and cliffs evens out. Two blocks even out
     * nothing: there every single step of a gentle slope showed the rock, as a thin line along its contour.
     */
    static double stepped(double steep, int voxel) { return voxel == 2 && steep < 0.9 ? 0 : steep; }

    /** Metres a column of a lone rock stands over the plain round it before it is bare rock, about, and how far out the plain is looked for. */
    private static final double STANDS_OUT = 18, PLAIN = 5000;

    /**
     * Whether a column belongs to the lone rock itself and not to the sand round its foot: by its height over the plain, for its top is as
     * bare as its sides. The plain is the middle of the heights round it, so that a plain that slopes does not stand out over its own low side.
     */
    private boolean standsOut(int x, int z, int y) {
        GlobalElevation dem = plain[FAR_ZOOM];
        double out = PLAIN / grid.groundMetresPerBlock(x, z);
        double[] round = new double[8];
        for (int k = 0; k < 8; k++) round[k] = dem.metres(x + 0.5 + RING_X[k] * out, z + 0.5 + RING_Z[k] * out);
        Arrays.sort(round);
        return y - SEA - (round[3] + round[4]) / 2 > STANDS_OUT + 6 * patches.getValue(x / 37.0 + 19.3, z / 37.0 - 61.1);
    }

    /** Salt pan cells, in blocks, and whether each is a salt pan. */
    private static final int SALT_CELL = 64;
    private final HydroCache<Boolean> saltPans = new HydroCache<>(1 << 17, age);

    /**
     * Whether a column lies on a salt pan: dead flat for a few hundred metres and the lowest ground
     * of its basin, where water gathers and dries away. Plains that only look flat slope away
     * somewhere, and dunes are never flat.
     */
    private boolean saltPan(int x, int z) {
        // Found on fine tiles: a quick stand-in leaves a pan the desert round it.
        if (quick()) return false;
        // Nor where a town stood: its valley's floor is as flat, and nobody builds a city on a salt crust.
        if (roads != null && columnMemo.get().townFill) return false;
        // Cells blended into their neighbours along a wandering line, so a pan's shore is never a grid of squares.
        double fx = x / (double) SALT_CELL - 0.5 + warpX.getValue(x / 47.0, z / 47.0) * 0.45;
        double fz = z / (double) SALT_CELL - 0.5 + warpZ.getValue(x / 47.0, z / 47.0) * 0.45;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        double tx = fx - ix, tz = fz - iz, share = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++)
            if (panCell(ix + i, iz + j)) share += (i == 0 ? 1 - tx : tx) * (j == 0 ? 1 - tz : tz);
        return share > 0.5;
    }

    /** Whether a salt pan cell is pan: flat, and the bottom of its basin. */
    private boolean panCell(int cx, int cz) {
        long key = (long) cx << 32 | cz & 0xFFFFFFFFL;
        Boolean known = saltPans.get(key);
        if (known != null) return known;
        int made = age();
        // The far terrain's own survey, whose tiles are loaded anyway: a finer one would fetch tiles kilometres around
        // every far desert cell and hold up the far terrain while they download. The tiles as they are: a pan has
        // no towns or forest on it, and the ground under them would cost far more than the pan's own reading.
        GlobalElevation dem = plain[FAR_ZOOM];
        double px = (cx + 0.5) * SALT_CELL, pz = (cz + 0.5) * SALT_CELL;
        // The survey is speckled a few metres up and down even on a dead flat pan, so flatness is judged by the spread.
        double sum = dem.metres(px, pz), squares = sum * sum;
        for (int k = 0; k < 8; k++) {
            double m = dem.metres(px + RING_X[k] * 200, pz + RING_Z[k] * 200);
            sum += m;
            squares += m * m;
        }
        double mean = sum / 9, spread = Math.sqrt(Math.max(0, squares / 9 - mean * mean));
        boolean pan = spread < 1.8;
        // Nothing round about lies lower: the pan is the bottom of its basin, where no water drains away.
        for (int k = 0; k < 8 && pan; k++) if (dem.metres(px + RING_X[k] * 3000, pz + RING_Z[k] * 3000) < mean - 3) pan = false;
        saltPans.put(key, pan, made);
        return pan;
    }

    /**
     * Whether a column's rock is lava or ash. Lava fields are broad and low and so not told by their shape: the rock
     * map names them, wherever it shows basalt, andesite or their ash (Hawaii, Iceland, the Canaries, the Galápagos,
     * Arabia's harrats, the Snake River Plain). Volcanic cones anywhere are found by their shape besides.
     */
    boolean volcanic(int x, int z) { return lavaCountry(x, z) || cone(x, z); }

    /** Whether the rock map has lava or ash under a column, whatever its shape: the same for every level and for quick stand-ins. */
    private boolean lavaCountry(int x, int z) {
        return maps == null ? oldRegion(x, z, OldRegions::lava) : EarthMaps.volcanic(rock(x, z));
    }

    /**
     * Whether moss and lichen at a column grow on a lava field, as Iceland's do, rather than on tundra. The rock map
     * shows lava of any age, and on the old basalt of cold, dry plateaus, such as Siberia's, tundra has long since
     * covered it: only where 900 mm of rain a year keeps moss thick on young rock, or on a cone.
     */
    private boolean mossyLava(int x, int z, Local local) {
        if (maps == null) return volcanic(x, z);
        return cone(x, z) || local.rain() > 900 && EarthMaps.volcanic(rock(x, z));
    }

    /** The rock map's class under a column, its borders wandering as the ecoregions' do. */
    private int rock(int x, int z) {
        ColumnMemo memo = frayedMemo(x, z);
        return !memo.frayValid ? 0 : maps.rock(memo.frayLat, memo.frayLon);
    }

    /** Summits of volcanic cones, by 1024-block cell: x, z and the mean height of the ring round them, or none. */
    private final HydroCache<double[]> cones = new HydroCache<>(1 << 16);
    private static final double[] NO_CONE = {};
    private final LavaFlows lavaFlows;

    /**
     * Whether a column is on the upper slopes of a volcanic cone, such as Fuji, Kilimanjaro, Rainier, Etna, Ararat or
     * Popocatépetl: a lone summit standing well over a kilometre above the land five kilometres round it on every side,
     * with no other high ground in that ring, falling on to its foot ten kilometres out. Peaks in ranges, such as
     * the Matterhorn, Everest and Mont Blanc, have high neighbours and ridges that rise again, and fail the test.
     * Some lone summits of limestone, gneiss and granite, such as the Dachstein, Athos and Kinabalu, pass it, and each cell of
     * the search judges for itself, so relief v3 asks a list of real volcanoes instead: see {@link #listedCone}.
     */
    boolean cone(int x, int z) {
        // Quick stand-in previews stay lightweight and skip the 41-sample volcanic cone elevation scan.
        if (quick()) return false;
        if (reliefV3) return listedCone(x, z);
        // Each cell finds its own summit, so a cone is looked for from the cells round about too: its edge then follows its
        // own ring and height, not the cells' square borders. The ring wanders a little, so it is no perfect circle either.
        double wx = x + warpX.getValue(x / 700.0, z / 700.0) * 600, wz = z + warpZ.getValue(x / 700.0, z / 700.0) * 600;
        GlobalElevation dem = plain[FAR_ZOOM];
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            double[] c = coneOf((x >> 10) + i, (z >> 10) + j, dem, cones);
            if (c.length == 0) continue;
            double dx = wx - c[0], dz = wz - c[1];
            if (dx * dx + dz * dz < 5000.0 * 5000.0 && dem.metres(x, z) > c[2]) return true;
        }
        return false;
    }

    /** How far a volcano's lava reaches from its listed place, and how high it must stand over the ring that far out, both in metres. */
    private static final double CONE_RADIUS = 5000, CONE_RISE = 1000;
    /** The mean height of the ring round each listed volcano this world has asked for: 0 before, infinite if it stands too low over it. Every thread works out the same. */
    private volatile float[] coneFeet;

    /**
     * Relief v3's cones: ground within five kilometres of a listed volcano and above the mean height of the ring that far
     * round it, if the summit stands a kilometre over that ring. All of it is measured in ground metres round the listed
     * place, so a mountain gets one answer, in every world. The edge wanders as those of the maps do.
     */
    private boolean listedCone(int x, int z) {
        Volcanoes list = Volcanoes.get();
        if (list == null) return false;
        ColumnMemo memo = frayedMemo(x, z);
        return memo.frayValid && list.near(memo.frayLat, memo.frayLon, CONE_RADIUS, i -> plain[FAR_ZOOM].metres(x, z) > coneFoot(list, i));
    }

    private boolean besideVolcano(int x, int z) {
        Volcanoes list = Volcanoes.get();
        ColumnMemo memo = frayedMemo(x, z);
        // Those already found to be too low for a cone are left out; finding out reads heights.
        float[] feet = coneFeet;
        return list != null && memo.frayValid && list.near(memo.frayLat, memo.frayLon, CONE_RADIUS, i -> feet == null || feet[i] != Float.POSITIVE_INFINITY);
    }

    private double coneFoot(Volcanoes list, int i) {
        float[] feet = coneFeet;
        if (feet == null) synchronized (cones) {
            if (coneFeet == null) coneFeet = new float[list.size()];
            feet = coneFeet;
        }
        if (feet[i] != 0) return feet[i];
        double top = -1e9, sum = 0;
        // The listed place may be a kilometre off the summit, and a sharp top is missed between points further apart than the tiles' own.
        for (int j = -24; j <= 24; j++) for (int k = -24; k <= 24; k++) top = Math.max(top, heightBy(list, i, k * 50, j * 50));
        for (int k = 0; k < 16; k++) sum += heightBy(list, i, CONE_RADIUS * Math.cos(k * Math.PI / 8), CONE_RADIUS * Math.sin(k * Math.PI / 8));
        float foot = top - sum / 16 < CONE_RISE ? Float.POSITIVE_INFINITY : sum == 0 ? Float.MIN_VALUE : (float) (sum / 16);
        feet[i] = foot;
        return foot;
    }

    /** The survey's height so many ground metres east and north of a listed volcano. */
    private double heightBy(Volcanoes list, int i, double east, double north) {
        double lat = Mth.clamp(list.latitude(i) + north / Volcanoes.DEGREE, -85, 85);
        double[] at = grid.toBlock(lat, GeoPoint.wrapLongitude(list.longitude(i) + east / Volcanoes.DEGREE / Math.cos(Math.toRadians(list.latitude(i)))));
        return plain[FAR_ZOOM].metres(at[0], at[1]);
    }

    /** The volcanic cone a 1024-block cell's search finds: its summit's x and z and the mean height of the ring round it, or none. */
    private double[] coneOf(int gx, int gz, GlobalElevation dem, HydroCache<double[]> cones) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) gx << 32 | gz & 0xFFFFFFFFL);
        double[] c = cones.get(key);
        if (c == null) {
            double cx = gx * 1024.0 + 512, cz = gz * 1024.0 + 512, px = cx, pz = cz, top = -1e9;
            for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
                double m = dem.metres(cx + i * 2000, cz + j * 2000);
                if (m > top) { top = m; px = cx + i * 2000; pz = cz + j * 2000; }
            }
            double sum = 0, sq = 0, high = -1e9;
            int down = 0;
            for (int k = 0; k < 8; k++) {
                double m = dem.metres(px + RING_X[k] * 5000, pz + RING_Z[k] * 5000);
                sum += m; sq += m * m; high = Math.max(high, m);
                // A cone's flanks go on falling to its foot; a range's peaks stand on ridges that rise again.
                if (dem.metres(px + RING_X[k] * 10000, pz + RING_Z[k] * 10000) < m) down++;
            }
            double mean = sum / 8, spread = Math.sqrt(Math.max(0, sq / 8 - mean * mean)), drop = top - mean;
            c = drop > 1000 && spread < 0.3 * drop && high < top - 600 && down == 8 ? new double[] {px, pz, mean} : NO_CONE;
            cones.put(key, c);
        }
        return c;
    }

    /** The ecoregion at a column, or 0 off the real Earth or where the map has none (memoized per column). */
    private int ecoregion(int x, int z) {
        Ecoregions map = cover == null ? null : Ecoregions.get();
        if (map == null) return 0;
        ColumnMemo memo = columnMemo.get();
        if (memo.ecoX == x && memo.ecoZ == z) return memo.ecoVal;
        frayedMemo(memo, x, z);
        int eco = !memo.frayValid ? 0 : map.ecoregion(memo.frayLat, memo.frayLon);
        memo.ecoX = x;
        memo.ecoZ = z;
        memo.ecoVal = eco;
        return eco;
    }

    /**
     * Where a column reads the maps whose cells are 5 km squares: through a warp of a few hundred metres, with finer
     * layers down to a few blocks, so their borders wander and fray like a real change of country rather than
     * running dead straight. Deduplicated per thread across {@link #ecoregion}, {@link #typed}, and {@link #rock}.
     */
    private ColumnMemo frayedMemo(int x, int z) {
        return frayedMemo(columnMemo.get(), x, z);
    }

    private ColumnMemo frayedMemo(ColumnMemo memo, int x, int z) {
        if (memo.frayX == x && memo.frayZ == z) return memo;
        double perBlock = 1 / grid.groundMetresPerBlock(x, z);
        double dx = (warpX.getValue(x / 1700.0 + 31.7, z / 1700.0 - 4.1) * 600 + warpX.getValue(x / 310.0 - 8.3, z / 310.0 + 17.2) * 140
                + warpX.getValue(x / 47.0 + 2.9, z / 47.0 - 6.6) * 24) * perBlock + grain(x, z, 0x45434FL) * 3;
        double dz = (warpZ.getValue(x / 1700.0 + 31.7, z / 1700.0 - 4.1) * 600 + warpZ.getValue(x / 310.0 - 8.3, z / 310.0 + 17.2) * 140
                + warpZ.getValue(x / 47.0 + 2.9, z / 47.0 - 6.6) * 24) * perBlock + grain(x, z, 0x45435AL) * 3;
        if (mercator != null) {
            double lat = mercator.latitude(z + dz);
            memo.frayValid = !Double.isNaN(lat);
            if (memo.frayValid) {
                memo.frayLat = lat;
                memo.frayLon = mercator.longitude(x + dx);
            }
        } else {
            GeoPoint p = grid.tryGeographic(x + dx, z + dz);
            memo.frayValid = p != null;
            if (p != null) {
                memo.frayLat = p.latitude();
                memo.frayLon = p.longitude();
            }
        }
        memo.frayX = x;
        memo.frayZ = z;
        return memo;
    }

    private boolean oldRegion(int x, int z, java.util.function.Predicate<GeoPoint> predicate) {
        GeoPoint p = grid.tryGeographic(x, z);
        return p != null && predicate.test(p);
    }

    /** Whether a column's ecoregion is tropical forest, or unknown. */
    private boolean tropicalForest(int x, int z) {
        int eco = ecoregion(x, z);
        if (eco == 0) return true;
        int biome = Ecoregions.get().biome(eco);
        return biome == Ecoregions.TROPICAL_MOIST || biome == Ecoregions.TROPICAL_DRY || biome == Ecoregions.MANGROVE;
    }

    /**
     * Whether a volcanic column's lava is old and weathered rather than fresh and black: in cold climates, as in
     * Iceland, where frost and moss break it down, and on the cones' scoria and ash slopes, as on Fuji.
     */
    private boolean weathered(int x, int z, double t) {
        if (t < 4) return true;
        // A quick stand-in goes by the list alone, which reads no heights: warm flanks came up fresh and black before they turned grey.
        return reliefV3 && quick() ? besideVolcano(x, z) : cone(x, z);
    }

    private boolean montaneGrassland(int x, int z) {
        int eco = ecoregion(x, z);
        return eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.MONTANE_GRASSLAND;
    }

    private boolean tropicalGrassland(int x, int z) {
        int eco = ecoregion(x, z);
        return eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.TROPICAL_GRASSLAND;
    }

    /**
     * Whether winters are mild enough for mangroves: the coldest quarter, estimated from the year's mean and the
     * warmest quarter, at 17 degrees or more: Tampa Bay and south Florida, not the Mississippi delta or Cedar Key, where frost kills them.
     */
    private static boolean mangroveClimate(Local local) {
        return 2 * local.temperature() - local.warmest() >= 17;
    }

    /** Whether ground lies on a broad, level floodplain: the land a few kilometres round is within a few metres of it. */
    private boolean floodplain(int x, int z) {
        // The tiles as they are: a few kilometres round, a town's roofs are noise, and far levels read this too.
        GlobalElevation dem = survey(FAR_ZOOM);
        double here = dem.metres(x, z);
        for (int k = 0; k < 8; k += 2)
            if (Math.abs(dem.metres(x + RING_X[k] * 3000, z + RING_Z[k] * 3000) - here) > 8) return false;
        return true;
    }

    private boolean mangroveEcoregion(int x, int z) {
        int eco = ecoregion(x, z);
        return eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.MANGROVE;
    }

    /**
     * Whether a mountain's bare rock is pale, scoured clean by ice, as in the Torres del Paine and the Alps:
     * near glaciers and snowfields, where the rock is fresh and unweathered rather than dark with lichen and stain.
     */
    private boolean paleRock(int x, int z) {
        // And where the rock map says the country is granite, as the Sierra Nevada's domes are, ice or no ice.
        return glacierFed(x, z) || maps != null && EarthMaps.granitic(rock(x, z));
    }

    /** Whether a hot, dry column's ground is red sand under its scrub and red rock where it stands bare, as Australia's centre is. */
    private boolean outback(int x, int z) {
        return maps == null ? oldRegion(x, z, OldRegions::outback) : redCountry(x, z);
    }

    /** Whether a dry column's bare ground is red rock and red sand, as the Colorado Plateau's is. */
    private boolean redRock(int x, int z) {
        return maps == null ? oldRegion(x, z, OldRegions::redRock) : redCountry(x, z);
    }

    /** How red a column's bare ground is from orbit, 0 for pale sand and grey rock to 1 for the red of Australia's centre. */
    private double redness(int x, int z) {
        if (mercator != null) {
            double lat = mercator.latitude(z);
            return Double.isNaN(lat) ? 0 : maps.red(lat, mercator.longitude(x));
        }
        GeoPoint p = grid.tryGeographic(x, z);
        return p == null ? 0 : maps.red(p.latitude(), p.longitude());
    }

    /**
     * Whether a column lies in red country, where the land is red from orbit: Australia's centre and the Pilbara, the
     * Namib and the Kalahari's red sands, Monument Valley. The map's cells are 10 km across and blended, and the line
     * is drawn through noise a few hundred metres and a few dozen blocks across, so red country ends in tongues and
     * patches, never along a cell's edge.
     */
    private boolean redCountry(int x, int z) {
        double red = redness(x, z);
        return red >= 0.3 && frayed(red, x, z, 1) > 0.55;
    }

    /** Whether the land has a red cast from orbit, down to where tan ends; relief v3's soil leaves it alone. */
    private boolean reddish(int x, int z) {
        double red = redness(x, z);
        return red > 0.04 && frayed(red, x, z, 0.3) > 0.1;
    }

    /** A redness with {@link #redCountry}'s noise on it, {@code by} times as strong, so that a line drawn through it frays. */
    private double frayed(double red, int x, int z, double by) {
        return red + 0.11 * by * patches.getValue(x / 600.0 - 41.3, z / 600.0 + 12.9) + 0.05 * by * patches.getValue(x / 70.0 + 3.1, z / 70.0 - 27.4)
                + ((mix(x, 0x524544L, z) & 1023) / 511.5 - 1) * (0.03 * by);
    }

    /**
     * About how much of a hot desert's sand is orange: a few grains anywhere, a quarter where the land is tan with
     * a red cast from orbit, as the Libyan Desert and the Nafud are, and most of it where the land is red.
     */
    private double redShare(int x, int z) {
        if (maps == null) { GeoPoint p = grid.tryGeographic(x, z); return p == null ? 0.03 : OldRegions.redShare(p); }
        double t = Mth.clamp((redness(x, z) - 0.1) / 0.6, 0, 1);
        return Math.max(0.03, 0.85 * t * t * (3 - 2 * t));
    }

    /** Blocks across relief v3's drifts of red sand on pale. */
    private static final double DRIFT = 28;

    /** Patch value below which temperate woods turn dark old-growth: a rare pocket, not a third of every forest. */
    static final double OLD_GROVE_PATCH = -0.68;

    /**
     * Temperate broadleaf woods: mostly the given forest, with birch stands, flowery glades and dark,
     * dense old groves, and cherry groves where cherries grow wild, in East Asia and the Himalaya.
     */
    Surface groves(double patch, int x, int z, Local local, Surface usual, ModdedBiomes modded) {
        if (patch > 0.35) return new Surface(birchForest, GRASS, DIRT, 82, 0, 8, 90, 130, false);
        if (patch > 0.22) return new Surface(flowerForest, GRASS, DIRT, 45, 0, 1, 100, 320, false);
        if (patch < OLD_GROVE_PATCH) return new Surface(modded.oldGrowthWoodland, GRASS, DIRT, 92, 0, 1, 80, 100, false, Tree.DARK_OAK);
        // Cherry groves stand together in a few large stands, with clearings, not speckled through every wood.
        if (patch < 0 && patches.getValue(x / 450.0 + 13.7, z / 450.0 - 71.3) > 0.6 && cherries(x, z, local)) return new Surface(cherryGrove, GRASS, DIRT, 35, 0, 0, 200, 420, false, Tree.CHERRY);
        return usual;
    }

    /** Bamboo forest: dense stands of bamboo among a few jungle trees, on podzol at its heart. */
    private Surface bambooForest(double patch) {
        return new Surface(bambooJungle, patch < -0.6 ? PODZOL : GRASS, DIRT, 25, 0, 0, 160, 170, true, Tree.JUNGLE);
    }

    /** Organic carbon in a column's topsoil, 0 for none to 1 for peat and deep forest litter. */
    private double soilCarbon(int x, int z) {
        if (mercator != null) {
            double lat = mercator.latitude(z);
            return Double.isNaN(lat) ? 0 : maps.carbon(lat, mercator.longitude(x));
        }
        GeoPoint p = grid.tryGeographic(x, z);
        return p == null ? 0 : maps.carbon(p.latitude(), p.longitude());
    }

    /** The realm a column's ecoregion lies in, or {@link Ecoregions#NO_REALM} at sea, on ice and where the map has none. */
    private int realm(int x, int z) {
        int eco = ecoregion(x, z);
        return eco == 0 ? Ecoregions.NO_REALM : Ecoregions.get().realm(eco);
    }

    /**
     * Whether a warm, wet column is where bamboo forests grow: anywhere in the Indomalayan realm (India to Borneo and
     * south China), and in the Palearctic where summers are hot and a metre of rain falls, as in central China and
     * the south of Japan and Korea, but nowhere in Europe.
     */
    private boolean bamboo(int x, int z, Local local) {
        if (!realms) return oldRegion(x, z, OldRegions::bamboo);
        int realm = realm(x, z);
        return realm == Ecoregions.INDOMALAYAN || realm == Ecoregions.PALEARCTIC && local.rain() > 1000 && local.warmest() >= 24.5;
    }

    /**
     * Whether a temperate column is where cherries blossom wild: in the Palearctic and Indomalayan realms under the
     * East Asian monsoon, which Köppen marks by a dry winter (Korea, north and south-west China, the Himalaya) or,
     * where winters are wet too, by hot summers with more than 1,100 mm of rain a year (Japan, east China).
     */
    private boolean cherries(int x, int z, Local local) {
        if (!realms) return oldRegion(x, z, OldRegions::cherries);
        boolean monsoon = switch (local.koppen()) {
            case ClimateSource.CWA, ClimateSource.CWB, ClimateSource.CWC, ClimateSource.DWA, ClimateSource.DWB, ClimateSource.DWC -> true;
            case ClimateSource.CFA, ClimateSource.DFA, ClimateSource.DFB -> local.rain() > 1100 && local.warmest() >= 23.5;
            default -> false;
        };
        if (!monsoon) return false;
        int realm = realm(x, z);
        return realm == Ecoregions.PALEARCTIC || realm == Ecoregions.INDOMALAYAN;
    }

    /** Badlands rock in level bands a few blocks thick, one colour all along a cliff. */
    private BlockState band(int y) {
        int k = (int) Math.floorMod(mix(Math.floorDiv(y, 3), 0x42414E44L, 0), 100);
        return BANDS[k < 35 ? 0 : k < 55 ? 1 : k < 65 ? 2 : k < 75 ? 3 : k < 85 ? 4 : k < 93 ? 5 : 6];
    }

    /** Forest v2's woods have the plants of their own part of the world under them; every other column keeps its biome's. */
    @Override @Nullable protected Undergrowth undergrowth(Surface surface, int x, int z) {
        if (!forestV2 || surface.trees() <= EarthRegionalWoods.SCATTERED) return null;
        int eco = ecoregion(x, z);
        // Only one ecoregion's woods are told apart by their rain, so only there is the climate read.
        Local local = eco == EarthRegionalWoods.RAIN_PARTED ? local(x, z, surfaceY(x, z)) : null;
        return EarthRegionalWoods.undergrowth(EarthRegionalWoods.country(eco, local == null ? 0 : local.rain()), eco == 0 ? Ecoregions.NONE : Ecoregions.get().biome(eco), surface.biome());
    }

    @Override protected boolean wholePlants() { return forestV2; }

    /** Whether cacti grow wild at a column: only in the Americas, the Nearctic and Neotropic realms. */
    @Override protected boolean cacti(int x, int z) {
        if (!realms) return oldRegion(x, z, OldRegions::americas);
        int realm = realm(x, z);
        return realm == Ecoregions.NEARCTIC || realm == Ecoregions.NEOTROPIC;
    }

    /** Whether pumpkins grow wild only among mapped fields; older worlds have them in all grass. */
    private volatile boolean fieldPumpkins;

    /** Keeps wild pumpkins to mapped farmland, in a world pinned so before its first cube. */
    public void enableFieldPumpkins() { fieldPumpkins = true; }
    public boolean fieldPumpkins() { return fieldPumpkins; }

    @Override protected boolean pumpkins(int x, int z) { return !fieldPumpkins || cover != null && landCover(x, z, 1) == WorldCoverSource.CROPLAND; }

    // The canopy map for far voxels of 16 blocks and more ---------------------------------------

    /** The smallest voxel that reads the canopy map as {@link #farReading} does: finer ones read what near blocks read. */
    private static final int COARSE_VOXEL = 16;
    /** The canopy blocks the far column this thread is making has not found loaded, so it is a guess and is made again. */
    private final ThreadLocal<LongArrayList> canopyGuessed = ThreadLocal.withInitial(LongArrayList::new);
    /** Canopy blocks a far column did not find, and whether it lacked anything else, such as its fields. */
    private record CanopyGuess(long[] blocks, boolean more) {}
    /** Those guesses by far column, for {@link #farDataReady}: the oldest go past as many columns as the far server follows. */
    private final Long2ObjectLinkedOpenHashMap<CanopyGuess> canopyMissing = new Long2ObjectLinkedOpenHashMap<>();
    private static final int MOST_CANOPY_MISSING = 1 << 17;

    /**
     * Whether a voxel reads the canopy map's coarse copy: in forest v2, from {@value #COARSE_VOXEL}-block voxels out. Older
     * worlds read nothing there, as they always have.
     */
    private boolean coarse(int voxel) { return forestV2 && voxel >= COARSE_VOXEL && (canopy != null || canopyReadings != null); }

    /**
     * The canopy map's overview a voxel reads: the near ground's while a voxel is under four of its pixels, and coarser
     * ones further out, so that the horizon takes few downloads.
     */
    static int farCanopyOverview(double voxelMetres) {
        return Mth.clamp(Mth.floor(Math.log(voxelMetres / CANOPY_PIXEL) / Math.log(2)), CANOPY_OVERVIEW, FAR_OVERVIEW_MOST);
    }

    /**
     * The canopy map's height in metres at a column itself, at an overview and without waiting for a download; -1
     * where it has no reading, and where that is not loaded yet, which makes the far column a guess.
     */
    private int farReading(int x, int z, int overview) {
        int metres;
        var readings = canopyReadings;
        if (readings != null) {
            metres = readings.applyAsInt(x >> 4, z >> 4);
        } else if (mercator != null) {
            metres = canopy.loadedMetres(mercator, x + 0.5, z + 0.5, overview);
        } else {
            GeoPoint p = grid.tryGeographic(x + 0.5, z + 0.5);
            metres = p == null ? -1 : canopy.loadedMetres(p.latitude(), p.longitude(), overview);
        }
        if (metres != CanopySource.NOT_LOADED) return metres;
        long block = -1; // the tests' readings have no block
        if (readings == null) {
            if (mercator != null) {
                block = canopy.blockAt(mercator, x + 0.5, z + 0.5, overview);
            } else {
                GeoPoint p = grid.tryGeographic(x + 0.5, z + 0.5);
                if (p != null) block = canopy.blockAt(p.latitude(), p.longitude(), overview);
            }
        }
        LongArrayList missing = canopyGuessed.get();
        if (!missing.contains(block)) missing.add(block);
        return -1;
    }

    /**
     * {@link #blended} for a far voxel, from one reading. With {@code tallest}, the tallest of it and the eight 16 blocks
     * round it, as the near stand takes the tallest of its neighbours.
     */
    private double farStand(int x, int z, int voxel, boolean tallest) {
        int overview = farCanopyOverview(voxel * grid.groundMetresPerBlock(x, z));
        int metres = farReading(x, z, overview);
        return tallest ? tallestRound(x, z, overview, metres) : metres;
    }

    /** The tallest of a far reading and the eight 16 blocks round it. */
    private int tallestRound(int x, int z, int overview, int metres) {
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++)
            if (i != 0 || j != 0) metres = Math.max(metres, farReading(x + 16 * i, z + 16 * j, overview));
        return metres;
    }

    /**
     * Far columns made while data was lacking, by their tests: drawn as guesses, so never kept, and made again once a
     * test says no. As many as {@link #canopyMissing}.
     */
    private final Long2ObjectLinkedOpenHashMap<java.util.function.BooleanSupplier> farLacking = new Long2ObjectLinkedOpenHashMap<>();

    /** Keeps the test of a far column made since {@code mark}; whether it lacked anything. */
    final boolean noteLacking(int level, int columnX, int columnZ, long mark) {
        long key = Far.key(level, columnX, columnZ);
        var passing = lackedSince(mark);
        synchronized (farLacking) {
            if (passing == null) {
                farLacking.remove(key);
            } else {
                farLacking.putAndMoveToLast(key, passing);
                if (farLacking.size() > MOST_CANOPY_MISSING) farLacking.removeFirst();
            }
        }
        return passing != null;
    }

    /** Keeps what a far column just made did not find loaded; whether there was any. */
    private boolean noteCanopy(int level, int columnX, int columnZ, LongArrayList missing, boolean more) {
        if (!coarse(1 << level)) return false;
        long key = Far.key(level, columnX, columnZ);
        synchronized (canopyMissing) {
            if (missing.isEmpty()) {
                canopyMissing.remove(key);
            } else {
                canopyMissing.putAndMoveToLast(key, new CanopyGuess(missing.toLongArray(), more));
                if (canopyMissing.size() > MOST_CANOPY_MISSING) canopyMissing.removeFirst();
            }
        }
        return !missing.isEmpty();
    }

    /**
     * Whether the canopy blocks a far column did not find when it was made are loaded now, asking for what is not. The
     * server tick calls this: it reads memory only.
     */
    private boolean canopyReady(@Nullable CanopyGuess guess) {
        boolean ready = true;
        if (guess != null && canopy != null) for (long block : guess.blocks()) ready &= canopy.ready(block);
        return ready;
    }

    @Nullable private CanopyGuess canopyGuess(int level, int x, int z) {
        if (!coarse(1 << level)) return null;
        synchronized (canopyMissing) { return canopyMissing.get(Far.key(level, x, z)); }
    }

    /** Asks for the canopy a voxel reads at a point, without waiting and without reading the disk here. */
    private void askCanopyAt(double x, double z, int voxel) {
        GeoPoint p = grid.tryGeographic(x, z);
        if (p != null) canopy.ready(canopy.blockAt(p.latitude(), p.longitude(), farCanopyOverview(voxel * grid.groundMetresPerBlock(x, z))));
    }

    // How tall the trees stand ------------------------------------------------------------------

    /**
     * The canopy height above which a conifer forest's trees are giants, in metres. The map reads the tallest
     * forests low (a sequoia grove's 80 m as 45 to 60), and at this height it picks out the Sierra Nevada's
     * sequoia groves, the coast redwoods and the old firs and spruces of the Olympics and the Cascades, and
     * next to nothing else: not Yosemite Valley's pines or Lake Tahoe's, none of the Alps or the Rockies.
     */
    private static final int GIANT_CANOPY = 45;
    /** The canopy map's overview trees are read at: pixels about 19 m across at the equator. */
    private static final int CANOPY_OVERVIEW = 1;
    /** A canopy map pixel at the equator, in metres, and the coarsest overview far voxels read. */
    private static final double CANOPY_PIXEL = 9.55;
    private static final int FAR_OVERVIEW_MOST = 3;
    /** Giant country cells, in blocks as a power of two, and how far past its edge a cell looks, in 16-block columns. */
    private static final int GIANT_CELL_BITS = 8, GIANT_MARGIN = 9;
    /**
     * A grove is where at least {@link #GROVE_GIANTS} of the 16-block columns within {@link #GROVE_REACH} columns (81 of them)
     * read giant height: the map's giants come as crowns scattered a few to the hectare, and a grove is the
     * ground between them too, while one tall pine alone on a ridge makes none.
     */
    private static final int GROVE_REACH = 4;
    private static final double GROVE_GIANTS = 5;
    /** The stand height from which conifer country's forest is old growth, in metres. */
    private static final int OLD_GROWTH = 33;
    /** Canopy heights by 16-block column, a byte each with 0 for unknown, and whether each giant country cell holds giants. */
    private final HydroCache<Byte> canopyColumns = new HydroCache<>(1 << 16);
    private final HydroCache<Byte> giantCells = new HydroCache<>(1 << 14);
    private final HydroCache<Byte> groveColumns = new HydroCache<>(1 << 16), standColumns = new HydroCache<>(1 << 16);

    // Ground made while data is lacking -------------------------------------------------------------
    // It may be kept, with a test of whether it may still be used. So a host that stays closed costs nothing, and once
    // it answers, every thread makes the ground anew. Each kind of data that can be lacking calls lacks() with its
    // test; a thing made without several is used while every one of their tests says so.

    /** One thing a thread has lacked: its test, and when the thread last lacked it. */
    private static final class Lack {
        final java.util.function.BooleanSupplier good;
        long at;
        Lack(java.util.function.BooleanSupplier good) { this.good = good; }
    }

    private static final class Lacks {
        /** Lacks noted, and the latest of those whose test was dropped for having said no. */
        long count, gone;
        /** The last silence the thread met, and when. */
        long silentAt;
        @Nullable HostBackoff.Trouble silent;
        final List<Lack> all = new ArrayList<>(2);
    }

    private final ThreadLocal<Lacks> lacks = ThreadLocal.withInitial(Lacks::new);

    /**
     * Notes that what this thread is making lacks data, and may be used only while {@code good} says so. A test that has
     * said no must go on saying no, and should hold nothing but what it reads: a shared thread may outlive the world.
     * A test tied to a thread may say no to all others and yes to its own, as {@code Unseated} of {@link Landmarks} does.
     * A kind of data gives ONE test per arrivals number, not one per square: the list is searched at every lack.
     */
    final void lacks(java.util.function.BooleanSupplier good) {
        Lacks now = lacks.get();
        long at = ++now.count;
        for (Lack lack : now.all)
            if (lack.good == good) {
                lack.at = at;
                return;
            }
        // Tests that say no all come to the same, so one number stands for them.
        now.all.removeIf(old -> {
            if (old.good.getAsBoolean()) return false;
            now.gone = Math.max(now.gone, old.at);
            return true;
        });
        Lack lack = new Lack(good);
        lack.at = at;
        now.all.add(lack);
    }

    @Override protected long lackMark() { return lacks.get().count; }

    @Override @Nullable protected java.util.function.BooleanSupplier lackedSince(long mark) {
        List<java.util.function.BooleanSupplier> since = testsSince(mark);
        return since == null ? null : () -> holds(since);
    }

    private static final java.util.function.BooleanSupplier NEVER = () -> false;

    /**
     * What a computation gave that threads share, and, where it lacked data, the tests of whether it may still be
     * used: they alone, for a thread that remembers it may outlive the world, and the generator reading it notes the lack ({@link #usable}).
     */
    record Shared<V>(V value, @Nullable List<java.util.function.BooleanSupplier> lacked) {}

    /** Whether something shared may be used: then what the caller makes of it lacks the same. */
    boolean usable(@Nullable Shared<?> known) { return known != null && (known.lacked == null || holds(known.lacked)); }

    /** Notes for a caller that got something from another thread what that lacked: for good if the data has come in the meantime. */
    final void lacksOf(Shared<?> made) { if (!usable(made)) lacks(NEVER); }

    /**
     * What is kept under a key, made once for all who ask for it. Made while data was lacking it is kept only as long as its test
     * says so, for a tile of a coast costs far too much to make for each column on it, and all who use it lack the same: the
     * thread that makes it, those who wait for it, and those who find it later.
     */
    <K, V> Shared<V> shared(RotatingCache<K, Shared<V>> kept, ConcurrentHashMap<K, CompletableFuture<Shared<V>>> inFlight, K key, Supplier<V> make) {
        return shared(() -> kept.get(key), made -> kept.put(key, made), inFlight, key, make);
    }

    /** The same in a cache of an {@link Age}, for what was begun at one: not kept if the cache was cleared since. */
    private <V> Shared<V> shared(HydroCache<Shared<V>> kept, ConcurrentHashMap<Long, CompletableFuture<Shared<V>>> inFlight, long key, int begun, Supplier<V> make) {
        return shared(() -> kept.get(key), made -> kept.putOrReplace(key, made, begun), inFlight, flight(key, begun), make);
    }

    private <K, V> Shared<V> shared(Supplier<Shared<V>> kept, java.util.function.Consumer<Shared<V>> keep, ConcurrentHashMap<K, CompletableFuture<Shared<V>>> inFlight, K key, Supplier<V> make) {
        Shared<V> known = kept.get();
        if (usable(known)) return known;
        known = RotatingCache.singleFlight(inFlight, key, () -> {
            Shared<V> again = kept.get();
            if (usable(again)) return again;
            long mark = lackMark();
            V made = make.get();
            again = new Shared<>(made, testsSince(mark));
            keep.accept(again);
            return again;
        });
        // The data came while it was made: it does for now, but for nothing that is kept.
        lacksOf(known);
        return known;
    }

    /** The tests of what this thread has lacked since {@code mark}; null where it lacked nothing. */
    @Nullable List<java.util.function.BooleanSupplier> testsSince(long mark) {
        Lacks then = lacks.get();
        if (then.count == mark) return null;
        if (then.gone > mark) return List.of(NEVER);
        List<java.util.function.BooleanSupplier> since = new ArrayList<>(1);
        for (Lack lack : then.all) if (lack.at > mark) since.add(lack.good);
        return since;
    }

    /** Whether what lacked these may still be used, noting then that the caller's work lacks it too. */
    private boolean holds(List<java.util.function.BooleanSupplier> tests) {
        for (var good : tests) if (!good.getAsBoolean()) return false;
        tests.forEach(this::lacks);
        return true;
    }

    // The canopy map, while its host refuses it. A refused file is never asked for again in an older world's session,
    // so only forest v2 counts it as lacking.

    /** A cache's mark for an answer made without the map. No height, count or yes is negative. */
    private static final byte REFUSED = -1;

    /** By {@link CanopySource#arrivals}, the test for what was made without the map then. */
    private final Map<Integer, java.util.function.BooleanSupplier> canopyLacked = new ConcurrentHashMap<>();

    /** Always 0 in older worlds: they keep what a refusal made, as they always have. */
    private int canopyArrivals() {
        if (!forestV2) return 0;
        var test = arrivalsForTests;
        if (test != null) return test.getAsInt();
        CanopySource map = canopy;
        return map == null ? 0 : map.arrivals();
    }

    /** A canopy cache's key, out of reach once a file has arrived. */
    private static long arrivalKey(int x, int z, int asOf) {
        return it.unimi.dsi.fastutil.HashCommon.mix((long) x << 32 | z & 0xFFFFFFFFL) ^ asOf * 0x9E3779B97F4A7C15L;
    }

    private void lacksCanopy(int asOf) {
        lacks(canopyLacked.computeIfAbsent(asOf, then -> until(arrivalCounter(), then)));
    }

    private java.util.function.IntSupplier arrivalCounter() {
        var test = arrivalsForTests;
        if (test != null) return test;
        CanopySource map = canopy;
        return map == null ? () -> 0 : map.arrivalCounter();
    }

    /** Holds the counter and no generator. */
    private static java.util.function.BooleanSupplier until(java.util.function.IntSupplier arrivals, int asOf) {
        return () -> arrivals.getAsInt() == asOf;
    }

    /**
     * The canopy map's height in metres at the middle of a 16-block column; -1 where it has no reading, and
     * {@link CanopySource#NOT_LOADED} where the server has only refused it so far (forest v2 alone; -1 in older worlds).
     */
    private int canopyColumn(int cx, int cz) {
        if (quick() || canopy == null && canopyReadings == null) return -1;
        int asOf = canopyArrivals();
        long key = arrivalKey(cx, cz, asOf);
        Byte known = canopyColumns.get(key);
        if (known == null) {
            int metres;
            var readings = canopyReadings;
            if (readings != null) {
                metres = readings.applyAsInt(cx, cz);
            } else if (mercator != null) {
                metres = canopy.reading(mercator, (cx << 4) + 8, (cz << 4) + 8, CANOPY_OVERVIEW);
            } else {
                GeoPoint p = grid.tryGeographic((cx << 4) + 8, (cz << 4) + 8);
                metres = p == null ? -1 : canopy.reading(p.latitude(), p.longitude(), CANOPY_OVERVIEW);
            }
            known = metres == CanopySource.NOT_LOADED && forestV2 ? REFUSED : (byte) (metres < 0 ? 0 : Math.min(126, metres) + 1);
            canopyColumns.put(key, known);
        }
        if (known == REFUSED) {
            lacksCanopy(asOf);
            return CanopySource.NOT_LOADED;
        }
        return known - 1;
    }

    /**
     * How tall the stand at a 16-block column is, in metres: the tallest of the canopy map's readings at the middles
     * of the nine columns round it, since the map reads the gaps between crowns as well as the crowns, and a tree
     * beside a gap is as tall as its neighbours. -1 where the map has no reading.
     */
    private int standColumn(int cx, int cz) {
        int asOf = canopyArrivals();
        long key = arrivalKey(cx, cz, asOf);
        Byte known = standColumns.get(key);
        if (known == null) {
            int tallest = -1;
            boolean all = true;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                int metres = canopyColumn(cx + i, cz + j);
                all &= metres != CanopySource.NOT_LOADED;
                tallest = Math.max(tallest, metres);
            }
            // Part of the nine is not worth keeping: the next call reads them again.
            if (!all && tallest >= 0) return tallest;
            known = all ? (byte) (tallest + 1) : REFUSED;
            standColumns.put(key, known);
        }
        if (known == REFUSED) {
            lacksCanopy(asOf);
            return -1;
        }
        return known - 1;
    }

    /** How tall the stand round a block column is, in metres, blended between the columns round it; -1 where unknown. */
    private double stand(int x, int z) { return blended(x, z, true); }

    /**
     * How tall the canopy is at a block column itself, for {@link EarthForestV2}: blended as {@link #stand} is, but from the
     * readings alone, so a clearing among tall trees reads open. -1 where unknown.
     */
    private double openStand(int x, int z, int voxel) {
        // A stand-in clears on what is loaded already, and keeps the forest where nothing is.
        if (quick()) return loadedStand(x, z, voxel, false);
        if (voxel > 8 && !coarse(voxel)) return -1;
        Double override = standOverride;
        if (override != null) return override;
        return voxel > 8 ? farStand(x, z, voxel, false) : blended(x, z, false);
    }

    private double blended(int x, int z, boolean tallest) {
        if (quick() || canopy == null && canopyReadings == null) return -1;
        int ix = x - 8 >> 4, iz = z - 8 >> 4;
        double tx = (x - 8 - (ix << 4)) / 16.0, tz = (z - 8 - (iz << 4)) / 16.0, sum = 0, weight = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) {
            int metres = tallest ? standColumn(ix + i, iz + j) : canopyColumn(ix + i, iz + j);
            if (metres < 0) continue;
            double w = (i == 0 ? 1 - tx : tx) * (j == 0 ? 1 - tz : tz);
            sum += metres * w;
            weight += w;
        }
        return weight < 0.25 ? -1 : sum / weight;
    }

    /** Just past the highest roll a field's row of oaks can take: 180 percent cover, nine attempts, 256 columns. */
    private static final int MOST_ROW_ROLL = 180 * 9 * 256 / 100 + 1;

    private boolean treeRows(int x, int z) {
        if (fields == null) return false;
        var point = grid.tryGeographic(x + 0.5, z + 0.5);
        return point != null && FieldRules.Region.treeRowsNear(point.latitude(), point.longitude());
    }

    /**
     * Fast, conservative upper bound on {@code surface.trees() * Trees.full(kind) * 256 / 100} at {@code (x, z)}
     * without evaluating 4-neighbour slope or {@link #surface}: skips water immediately and bounds sparse land
     * cover classes tightly while guaranteeing zero real trees are ever rejected.
     */
    @Override protected int maxTreeRoll(int x, int z, int ground, int water) {
        if (water != DRY) return 0;
        if (cover == null) return -1;
        int code = groundCover(x, z, 1);
        boolean town = false;
        if (code == WorldCoverSource.BUILT_UP || (code == WorldCoverSource.BARE && inTown(x, z, 1))) {
            // A dry town's edge has the trees of the scrub round it.
            if (cities()) return plainTowns() && !townDense(x, z, 1) ? DRY_TREES : TOWN_TREES;
            town = roads != null;
            if (!town) code = townWild(x, z, 1, null);
        }
        // Dwarf pine stands on ground the map calls open, with more attempts than any forest.
        if (forestV2 && ground > SEA + EarthForestV2.DWARF_HEIGHT && EarthRegionalWoods.dwarfPines(ecoregion(x, z))) return -1;
        int bound = town ? wildTownRolls(x, z, ground) : treeRolls(code, ground, x, z);
        // Shore v2 lays a dune where the column's own pixel is bare, while the cover here is read a block or two off and
        // may bound its trees lower: an island's dune keeps its two jungle palms whatever that is.
        if (bound >= 0 && shoreV2 != null && ground <= SEA + BEACH_RISE && island(x, z) != EarthIslands.Flora.NONE)
            bound = Math.max(bound, BEACH_PALMS);
        return bound;
    }

    /** Two jungle trees' attempts, the most an island beach keeps, in 65536ths a column. */
    private static final int BEACH_PALMS = 2 * 24 * 256 / 100;

    /** The most a town garden's trees may roll, the same upper bound as parkland. */
    private static final int TOWN_TREES = 738;

    /** The most that the trees of scrub, grass and bare ground may roll in {@link #treeRolls}. */
    private static final int DRY_TREES = 1383;

    /** The most a land cover's trees may roll, in 65536ths a column; -1 where it has no bound of its own. */
    private int treeRolls(int code, int ground, int x, int z) {
        return switch (code) {
            case WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE ->
                    ground >= SEA + 300 ? 0 : ground > SEA + 4 ? 308 : 1383;
            case WorldCoverSource.MOSS_AND_LICHEN -> 162;
            // Rows of trees are thicker than the wild growth of cropland.
            case WorldCoverSource.CROPLAND -> treeRows(x, z) ? MOST_ROW_ROLL : 308;
            case WorldCoverSource.GRASSLAND -> ground > SEA + 4 ? 308 : 1383;
            case WorldCoverSource.WETLAND -> ground > SEA + 4 ? 70 : 1383;
            case WorldCoverSource.SHRUBLAND -> ground > SEA + 4 ? 922 : 1383;
            case WorldCoverSource.MANGROVES -> 1383;
            // On a mangrove coast parkland is mangrove too. Older worlds keep the bound their trees were planted by.
            case FLOOD_PLAIN, DRY_PARKLAND -> TOWN_TREES;
            case PARKLAND -> forestV2 && ground <= SEA + 4 ? 1383 : TOWN_TREES;
            default -> -1;
        };
    }

    /** Leaves over trees' bare log ends, in worlds that read the canopy map, unless the player chose vanilla trees. */
    @Override protected boolean cappedCrowns() { return canopy != null && customTrees(); }

    /**
     * When every interior voxel of an L1 far column has {@code trees == 0}, skips {@code farTrees()} completely over
     * uniform ocean/open water, uniform snow/ice sheets, and inland hot deserts using the already-cached WorldCover
     * tile block scan. Returns {@code true} conservatively whenever any tree might overhang from the border.
     */
    @Override protected boolean mayHaveTreesNear(int x0, int z0, int width) {
        if (cover == null || mercator == null) return true;
        int margin = TREE_REACH + 20;
        double mNorth = grid.groundMetresPerBlock(x0, z0 - margin);
        double mSouth = grid.groundMetresPerBlock(x0, z0 + width + margin);
        if (!(mNorth > 0) || !(mSouth > 0)) return true;
        double pad = margin + PIXEL_METRES / Math.min(mNorth, mSouth);
        double latA = mercator.latitude(z0 - pad), latB = mercator.latitude(z0 + width + pad);
        if (Double.isNaN(latA) || Double.isNaN(latB)) return true;
        double south = Math.min(latA, latB), north = Math.max(latA, latB);
        double west = mercator.longitude(x0 - pad), east = mercator.longitude(x0 + width + pad);
        if (!(west < east) || east - west > 5 || !(Math.abs(south) < 89) || !(Math.abs(north) < 89)) return true;
        int low = Math.min(overview(mNorth, 1), overview(mSouth, 1));
        int high = Math.max(overview(mNorth, 1), overview(mSouth, 1));
        int seen = -2;
        for (int ov = low; ov <= high; ov++) {
            int scanned = cover.scanBox(south, west, north, east, ov, -1);
            if (scanned < 0) return true;
            if (seen == -2) seen = scanned;
            else if (seen != scanned) return true;
        }
        if (seen == WorldCoverSource.SNOW_AND_ICE) return false;
        if (seen == WorldCoverSource.WATER) {
            int[] sample = new int[2];
            int midX = x0 + (width >> 1), midZ = z0 + (width >> 1);
            int[][] pts = {
                    {x0 - TREE_REACH, z0 - TREE_REACH}, {x0 + width + TREE_REACH, z0 - TREE_REACH},
                    {x0 - TREE_REACH, z0 + width + TREE_REACH}, {x0 + width + TREE_REACH, z0 + width + TREE_REACH},
                    {midX, midZ}
            };
            for (int[] p : pts) {
                ground(p[0], p[1], sample);
                if (sample[1] == DRY || sample[1] <= sample[0]) return true;
            }
            return false;
        }
        if (seen == WorldCoverSource.BARE && climate != null && !ModdedBiomes.isModdedBiome(desert)) {
            int[] sample = new int[2];
            int midX = x0 + (width >> 1), midZ = z0 + (width >> 1);
            int[][] pts = {
                    {x0 - TREE_REACH, z0 - TREE_REACH}, {x0 + width + TREE_REACH, z0 - TREE_REACH},
                    {x0 - TREE_REACH, z0 + width + TREE_REACH}, {x0 + width + TREE_REACH, z0 + width + TREE_REACH},
                    {midX, midZ}
            };
            for (int[] p : pts) {
                ground(p[0], p[1], sample);
                if (sample[0] <= SEA + BEACH_RISE + 32) return true;
                Local local = local(p[0], p[1], sample[0]);
                if (local == null || local.zone() != ClimateZone.HOT_DESERT) return true;
            }
            return false;
        }
        return true;
    }

    /** Palms other mods add to a biome grow only where the climate allows, by the same rule as the regional ones. */
    @Override protected boolean palmsGrow(int x, int z, int y) {
        Local local = local(x, z, y);
        return palmClimate(local.zone(), local.temperature());
    }

    @Override protected boolean customTrees() { return customTreesOverride != null ? customTreesOverride : EarthConfig.customTrees(); }

    /** Far columns kept on disk show the trees and detail pins they were made with, so turning them off or on makes them again. */
    @Override public String farFingerprint() {
        boolean vanillaTrees = !customTrees();
        if (!reliefV1 && !reliefV2 && !shoreV1 && !forestV1 && !islandPlants && fields == null && lakeLevels == null && seaFloor == null && roads == null) return vanillaTrees ? "vanillaTrees" : "";
        StringBuilder stamp = new StringBuilder();
        if (vanillaTrees) stamp.append("vanillaTrees");
        if (reliefV2) appendStamp(stamp, "relief=" + (reliefV3 ? RELIEF_V3 : RELIEF_V2));
        else if (reliefV1) appendStamp(stamp, "relief=" + RELIEF_V1);
        // The number after v2 goes up with every change to its look until it is released: saved far terrain is made again.
        if (shoreV1) appendStamp(stamp, "shore=" + (shoreV2 != null ? SHORE_V2 + ".6" : SHORE_V1));
        if (forestV1) appendStamp(stamp, "forest=" + (forestV2 ? FOREST_V2 : FOREST_V1));
        if (islandPlants) appendStamp(stamp, "islandPlants=" + ISLAND_PLANTS_V1);
        if (lakeLevels != null) appendStamp(stamp, "hydrology=" + HYDROLOGY_V4);
        if (seaFloor != null) appendStamp(stamp, "seaFloor=" + SEA_FLOOR_V1 + ".4");
        if (roads != null) appendStamp(stamp, "roads=" + RoadlessGround.ID);
        if (fields != null) appendStamp(stamp, "farmland=" + FieldRules.PIN);
        return stamp.toString();
    }

    private static void appendStamp(StringBuilder stamp, String token) {
        if (stamp.length() > 0) stamp.append(',');
        stamp.append(token);
    }

    @Override @Nullable protected RegionalTrees.Species regionalTree(int x, int z, int y, Surface surface, Tree kind, long roll) {
        Local local = local(x, z, y);
        EarthIslands.Flora flora = island(x, z);
        int eco = ecoregion(x, z);
        int ecoBiome = eco == 0 ? Ecoregions.NONE : Ecoregions.get().biome(eco);
        int realm = eco == 0 ? Ecoregions.NO_REALM : Ecoregions.get().realm(eco);
        int[] asked = distantCanopy.get();
        boolean distant = asked[0] != 0;
        boolean coastal = y <= SEA + 16 && !distant && seaWithin(x, z, BEACH_REACH, 1);
        boolean sandy = surface.top().is(BlockTags.SAND) || ModdedBiomes.isSand(surface.top());
        boolean lowland = y <= SEA + 120;
        int chance = (int) Math.floorMod(roll >>> 36, 100);
        if (forestV2 && EarthRainforest.marked(surface)) {
            EarthRainforest.Crown part = EarthRainforest.part(surface);
            if (part == null) return (coastal || lowland) && chance < 8 ? RegionalTrees.Species.PALM : RegionalTrees.Species.TROPICAL_UNDER;
            return switch (part) {
                case GAP -> RegionalTrees.Species.TROPICAL_UNDER;
                case SMALL -> RegionalTrees.Species.TROPICAL_SMALL;
                case CANOPY -> RegionalTrees.Species.TROPICAL_CROWN;
                case EMERGENT -> RegionalTrees.Species.TROPICAL_EMERGENT;
            };
        }
        if (flora != EarthIslands.Flora.NONE)
            return EarthIslands.species(flora, kind, surface.biome() == jungle || surface.biome() == sparseJungle, sandy, coastal, lowland,
                    local != null && palmClimate(local.zone(), local.temperature()), chance);
        if (forestV1) {
            double steep = quick() || distant ? 0.0 : broadSteep(x, z);
            int openNeighbors = distant ? 0 : forestEdgeOpen(x, z, 1);
            if (forestV2) {
                if (!distant && EarthRegionalWoods.dwarfPines(eco) && dwarfPines(x, z)) return RegionalTrees.Species.DWARF_PINE;
                var site = new EarthRegionalWoods.Site(local == null ? EarthRegionalWoods.Country.NONE : country(x, z, local), eco, ecoBiome, realm, local,
                        coastal, sandy, lowland, steep, openNeighbors, surface.biome(),
                        kind == Tree.SPRUCE && local != null && EarthRegionalWoods.country(eco, local.rain()).beech() && plantation(eco, x, z, local));
                int reading = distant ? asked[1] : modulatedCanopy(x, z, 1);
                return cone(EarthRegionalWoods.species(site, kind, chance, reading), kind, reading);
            }
            return EarthForestRules.chooseRegionalTreeV1(
                    local == null ? null : local.zone(),
                    local == null ? Double.NaN : local.temperature(),
                    local == null ? Double.NaN : local.warmest(),
                    local == null ? Double.NaN : local.rain(),
                    local == null ? ClimateSource.NO_DATA : local.koppen(),
                    ecoBiome, realm, coastal, sandy, lowland, steep, openNeighbors, surface.biome(), kind, chance);
        }
        return chooseRegionalTree(local == null ? null : local.zone(), local == null ? Double.NaN : local.temperature(),
                ecoBiome, realm, coastal, sandy, lowland, surface.biome(), kind, chance);
    }

    @Override protected boolean regionalLeavesByKind() { return forestV2; }

    /** Canopy readings, in blocks, under which forest v2's spruces and firs are cones of its own in place of vanilla's. */
    private static final int CONE_UNDER = 20;

    /**
     * Forest v2's low and middling conifers, where no country's own kind stands: vanilla's shortest spruces are a tuft on
     * a bare stem or a stack of plates, which is what a low canopy reading picks among them.
     */
    @Nullable private RegionalTrees.Species cone(@Nullable RegionalTrees.Species species, Tree kind, int canopy) {
        if (species != null || kind != Tree.SPRUCE || canopy < 0 || canopy >= CONE_UNDER) return species;
        return canopy < 9 ? RegionalTrees.Species.CONIFER_LOW : RegionalTrees.Species.CONIFER;
    }

    /**
     * A conifer's thin head fills few of a 4-block voxel: with forest v2 four blocks of it show over a voxel that shows,
     * so the points stay, and twelve at a crown's foot, so it spreads over no more columns than it must.
     */
    @Override protected int farTreeFill(BlockState leaves, int v, int quarter) {
        return forestV2 && v == 4 && leaves.is(Blocks.SPRUCE_LEAVES) ? quarter / 4 : quarter;
    }

    @Override protected int farTreeBaseFill(BlockState leaves, int v, int quarter) {
        return forestV2 && v == 4 && leaves.is(Blocks.SPRUCE_LEAVES) ? quarter * 3 / 4 : quarter;
    }

    /**
     * Forest v2's far voxels join what looks the same from there, so that the far mesh can merge its faces: jungle and
     * spruce leaves lose the distance to their trunk, and from voxels of 4 blocks on a rainforest's dark oak and mangrove
     * crowns, the same green as jungle's, are drawn as jungle leaves. Level 1 lies against the near trees and keeps them.
     */
    @Override protected BlockState farTreeBlock(BlockState tree, int x, int z, int v) {
        if (!forestV2) return tree;
        if (tree.is(Blocks.JUNGLE_LEAVES) || tree.is(Blocks.SPRUCE_LEAVES)) return tree.getBlock().defaultBlockState();
        if (v >= 4 && (tree.is(Blocks.DARK_OAK_LEAVES) || tree.is(Blocks.MANGROVE_LEAVES)) && farRainforest(x, z)
                // Mangrove swamps keep their own, wherever they are mapped.
                && cover(x, z, v) != WorldCoverSource.MANGROVES)
            return Blocks.JUNGLE_LEAVES.defaultBlockState();
        return tree;
    }

    /**
     * Whether a far voxel lies in rainforest, asked once for a square of 64 blocks: far voxels come in no order, so
     * the column memos would miss. Moist tropical forest by its ecoregion, in a rainforest climate, with no woods of a
     * country's own.
     */
    private boolean farRainforest(int x, int z) {
        ColumnMemo memo = columnMemo.get();
        // A quick stand-in reads a coarser climate: what one is told never answers for a real column, nor the other way.
        Long2BooleanOpenHashMap squares = quick() ? memo.previewSquares : memo.rainforestSquares;
        long square = (long) (x >> 6) << 32 | z >> 6 & 0xFFFFFFFFL;
        if (squares.containsKey(square)) return squares.get(square);
        int cx = (x & ~63) + 32, cz = (z & ~63) + 32, eco = ecoregion(cx, cz);
        boolean rainforest = false;
        if (eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.TROPICAL_MOIST) {
            Local local = local(cx, cz, SEA);
            rainforest = local.zone() == ClimateZone.RAINFOREST && country(cx, cz, local) == EarthRegionalWoods.Country.NONE;
        }
        if (squares.size() >= 4096) squares.clear();
        squares.put(square, rainforest);
        return rainforest;
    }

    @Override protected boolean onlyNamedTrees(int x, int z) {
        // No mod's tree, a mainland's by its biome, grows on an island with plants of its own.
        if (island(x, z) != EarthIslands.Flora.NONE) return true;
        if (!forestV2 || cover == null || quick()) return false;
        // Asked for every tree planted: rain only tells two countries apart, so the ecoregion alone answers nearly everywhere.
        int eco = ecoregion(x, z);
        // Dwarf pine is told by the finest heights, which a distant crown asks for none of.
        return EarthRegionalWoods.country(eco, 0) != EarthRegionalWoods.Country.NONE
                || distantCanopy.get()[0] == 0 && EarthRegionalWoods.dwarfPines(eco) && dwarfPines(x, z);
    }

    /**
     * Picks a regional custom tree species from general climate, ecoregion, realm, coast and tree family rules,
     * or null to grow vanilla's tree shape for natural multi-layered variety.
     */
    @Nullable static RegionalTrees.Species chooseRegionalTree(
            @Nullable ClimateZone zone, double temperature, int ecoBiome, int realm,
            boolean coastal, boolean sandy, boolean lowland,
            Holder<Biome> biome, Tree kind, int chance) {
        RegionalTrees.Species species = pickRegionalTree(zone, temperature, ecoBiome, realm, coastal, sandy, lowland, biome, kind, chance);
        return species == RegionalTrees.Species.PALM && !palmClimate(zone, temperature) ? null : species;
    }

    /** Annual mean temperature, in C, below which no palm grows, and the warmth a palm needs where the zone is unknown. */
    static final double PALM_MIN_TEMPERATURE = 12, PALM_UNKNOWN_ZONE_TEMPERATURE = 18;

    /**
     * Whether a climate is warm enough for palms, wherever the rules above would plant one: never in a polar, subpolar
     * or boreal zone, never under {@link #PALM_MIN_TEMPERATURE} C, and, where the temperature is unknown, only in a
     * zone that is warm outright (Iceland's coasts hold no palms for want of climate data).
     */
    static boolean palmClimate(@Nullable ClimateZone zone, double temperature) {
        if (zone == ClimateZone.SUBPOLAR_OCEANIC || zone == ClimateZone.SUBARCTIC
                || zone == ClimateZone.TUNDRA || zone == ClimateZone.ICE) return false;
        if (Double.isFinite(temperature))
            return temperature >= (zone == null ? PALM_UNKNOWN_ZONE_TEMPERATURE : PALM_MIN_TEMPERATURE);
        return zone == ClimateZone.RAINFOREST || zone == ClimateZone.TROPICAL_DRY || zone == ClimateZone.HOT_DESERT;
    }

    @Nullable private static RegionalTrees.Species pickRegionalTree(
            @Nullable ClimateZone zone, double temperature, int ecoBiome, int realm,
            boolean coastal, boolean sandy, boolean lowland,
            Holder<Biome> biome, Tree kind, int chance) {
        if (kind == Tree.MANGROVE || kind == Tree.CHERRY || kind == Tree.AZALEA) return null;
        if (ModdedBiomes.isWetland(biome)) return null;

        if (sandy) {
            return (zone == ClimateZone.RAINFOREST || zone == ClimateZone.TROPICAL_DRY
                    || zone == ClimateZone.HOT_DESERT || zone == null && biome.is(Biomes.BEACH))
                    ? RegionalTrees.Species.PALM : null;
        }

        if (zone == ClimateZone.HOT_DESERT && kind != Tree.SPRUCE) {
            if (chance < 70) return RegionalTrees.Species.PALM;
            return chance < 90 ? RegionalTrees.Species.FLAT_ACACIA : null;
        }

        if (coastal && (zone == ClimateZone.RAINFOREST || zone == ClimateZone.TROPICAL_DRY)
                && (kind == Tree.JUNGLE || kind == Tree.OAK || kind == Tree.ACACIA) && chance < 45) {
            return RegionalTrees.Species.PALM;
        }

        if (kind == Tree.JUNGLE) {
            boolean dense = biome.is(Biomes.JUNGLE);
            if (dense) {
                if (chance < 50) return RegionalTrees.Species.RAINFOREST_CANOPY;
                if (lowland && chance < 60) return RegionalTrees.Species.PALM;
                return null;
            }
            if (chance < 35) return RegionalTrees.Species.RAINFOREST_CANOPY;
            if (lowland && chance < 50) return RegionalTrees.Species.PALM;
            return null;
        }

        boolean mediterranean = (zone == ClimateZone.MEDITERRANEAN || ecoBiome == Ecoregions.MEDITERRANEAN)
                && (Double.isNaN(temperature) || temperature >= 9.0);
        if (mediterranean) {
            if (kind == Tree.SPRUCE) {
                if (chance < 55) return RegionalTrees.Species.STONE_PINE;
                return chance < 80 ? RegionalTrees.Species.CYPRESS : null;
            }
            if (kind == Tree.OAK || kind == Tree.DARK_OAK) {
                if (chance < 30) return RegionalTrees.Species.CYPRESS;
                if (chance < 55) return RegionalTrees.Species.STONE_PINE;
                return chance < 80 ? RegionalTrees.Species.BROADLEAF_OAK : null;
            }
        }

        boolean savannaCountry = kind == Tree.ACACIA
                || zone == ClimateZone.HOT_STEPPE
                || ecoBiome == Ecoregions.TROPICAL_GRASSLAND && kind == Tree.OAK;
        if (savannaCountry && kind != Tree.SPRUCE && kind != Tree.BIRCH) {
            boolean baobabRealm = realm == Ecoregions.AFROTROPIC || realm == Ecoregions.AUSTRALASIA
                    || (realm == Ecoregions.NO_REALM && biome.is(Biomes.SAVANNA));
            if (baobabRealm && chance < 12) return RegionalTrees.Species.BAOBAB;
            return chance < 80 ? RegionalTrees.Species.FLAT_ACACIA : null;
        }

        if (kind == Tree.SPRUCE || kind == Tree.SEQUOIA) {
            boolean boreal = zone == ClimateZone.SUBARCTIC || zone == ClimateZone.SUBPOLAR_OCEANIC || zone == ClimateZone.TUNDRA
                    || ecoBiome == Ecoregions.BOREAL || ecoBiome == Ecoregions.TEMPERATE_CONIFER
                    || biome.is(Biomes.TAIGA) || biome.is(Biomes.OLD_GROWTH_PINE_TAIGA)
                    || biome.is(Biomes.OLD_GROWTH_SPRUCE_TAIGA) || biome.is(Biomes.SNOWY_TAIGA);
            return chance < (boreal ? 70 : 60) ? RegionalTrees.Species.BOREAL_PINE : null;
        }

        if (kind == Tree.BIRCH) return chance < 65 ? RegionalTrees.Species.TALL_BIRCH : null;
        if (kind == Tree.OAK) return chance < 60 ? RegionalTrees.Species.BROADLEAF_OAK : null;
        if (kind == Tree.DARK_OAK) return chance < 40 ? RegionalTrees.Species.BROADLEAF_OAK : null;
        return null;
    }

    /** Stand canopy height in metres, or -1 when canopy data is absent, skipped in quick preview / coarse far LOD, or has no reading. */
    private double standHeight(int x, int z) { return standHeight(x, z, 1); }

    /** {@link #standHeight}, which in forest v2's quick stand-ins reads what is loaded, so that low woods are thin there too. */
    private double lowHeight(int x, int z, int voxel) { return forestV2 && quick() ? loadedStand(x, z, voxel, true) : standHeight(x, z, voxel); }

    private double standHeight(int x, int z, int voxel) {
        if (quick() || voxel > 8 && !coarse(voxel)) return -1;
        Double override = standOverride;
        if (override != null) return override;
        return voxel > 8 ? farStand(x, z, voxel, true) : stand(x, z);
    }

    /** How tall the trees round a column stand, in metres; -1 where there is no map or it has no reading. */
    @Override protected int canopy(int x, int z) {
        // The tallest reading near a clearing is its neighbours' trees; no mod's tree grows in it for them.
        if (cleared(x, z)) return 0;
        // The canopy map reads nothing where dwarf pine stands, which is no reason to thin it.
        return dwarfPines(x, z) ? Math.max(1, modulatedCanopy(x, z, 1)) : modulatedCanopy(x, z, 1);
    }

    @Override protected int farCanopy(int x, int z, int voxel) {
        // Far crowns only use canopy to distinguish treeless columns, so this is the measured height, without the
        // slope, climate and edge rules that shape the trees near by, including at voxel 8. From 16-block voxels out, forest
        // v2 reads it from the map's coarse copy (farStand) and older worlds read none.
        // A stand-in reads what is loaded already, so low forest and treeless columns are told in it too.
        double height = forestV2 && quick() ? loadedStand(x, z, voxel, true) : standHeight(x, z, voxel);
        // The one exception asks the ground's height and climate: closed rainforest stands where the canopy map reads
        // bare, up to the tree line, by the rule the trees near by have.
        if (forestV2 && height >= 0 && height < EarthForestV2.OPEN && closedWoods(x, z, voxel)) return EarthRegionalWoods.RAINFOREST_STAND;
        return height < 0 ? -1 : (int) Math.round(height);
    }

    private int modulatedCanopy(int x, int z, int voxel) { return modulatedCanopy(x, z, voxel, Integer.MIN_VALUE); }

    /** {@code ground} is the column's ground where the caller has it, so that a far crown asks for no finer heights. */
    private int modulatedCanopy(int x, int z, int voxel, int ground) {
        double height = standHeight(x, z, voxel);
        if (height < 0) return -1;
        double reading = forestV2 ? openStand(x, z, voxel) : -1;
        boolean closed = forestV2 && (height < EarthForestV2.OPEN || reading >= 0 && reading < EarthForestV2.OPEN) && closedWoods(x, z, voxel);
        if (closed) height = Math.max(height, EarthRegionalWoods.RAINFOREST_STAND);
        if (!forestV1 || height == 0) return (int) Math.round(height);
        Local local = local(x, z, ground == Integer.MIN_VALUE ? surfaceY(x, z) : ground);
        return shaped(height, reading, closed, x, z, local, voxel, voxel <= 4 ? broadSteep(x, z) : 0.0,
                voxel <= 8 ? forestEdgeOpen(x, z, voxel) : 0);
    }

    /** A stand's height as the trees of a column grow to it: low forest, slope, climate, edges and a grain of its own. */
    private int shaped(double height, double reading, boolean closed, int x, int z, Local local, int voxel, double steep, int openNeighbors) {
        if (forestV2 && !closed) {
            height = EarthForestV2.height(height, reading, shaded(x, z, reading, voxel), local);
        }
        double noise = 0.75 * patches.getValue(x / 47.0 + 13.1, z / 47.0 - 29.7)
                + 0.25 * (((mix(x, 0x43414E50L, z) & 1023) / 511.5) - 1.0);
        return (int) Math.round(EarthForestRules.modulateCanopyHeight(height, local, steep, openNeighbors, noise));
    }

    /** Count of open cardinal neighbors around a forested column, 0..4, for natural sunlit forest edges. */
    private int forestEdgeOpen(int x, int z, int voxel) {
        if (cover == null) return 0;
        int reach = Math.max(10, voxel * 2), open = 0;
        for (int k = 0; k < 8; k += 2) {
            int near = landCover(x + (int) RING_X[k] * reach, z + (int) RING_Z[k] * reach, voxel);
            if (EarthForestRules.isOpenCover(near)) open++;
        }
        return open;
    }

    /** Evergreen share of broadleaf trees from the forest type map, 0..1, or -1 when unavailable. */
    private double forestEvergreenShare(int x, int z) {
        if (forestTypes == null) return -1.0;
        ColumnMemo memo = frayedMemo(x, z);
        if (!memo.frayValid) return -1.0;
        double[] mix = forestMix.get();
        return forestTypes.at(memo.frayLat, memo.frayLon, mix) ? mix[1] : -1.0;
    }

    /**
     * Whether a forest column in conifer country is old growth: where the stand is {@link #OLD_GROWTH} metres tall
     * and more, as in the Olympics' and the Cascades' rainforests and the Sierra Nevada's sugar pine and fir belt.
     * Such forest is big conifers whatever the climate alone would grow, and it is what giant groves stand in.
     */
    private boolean oldGrowth(int x, int z, int voxel) {
        if (canopy == null || quick() || voxel > 8) return false;
        return coniferCountry(x, z) && stand(x + sway(x, z, 2), z + sway(x, z, 3)) >= OLD_GROWTH;
    }

    /**
     * Giants by climate: where under 1,500 mm falls in a year, the giant sequoia of the Sierra Nevada's groves; where
     * more does, a spire, the coast redwood where the year averages 10.5 C and warmer and a giant fir or spruce where
     * it is cooler, as in the Olympic rainforest and the Cascades.
     */
    @Override protected int giantForm(int x, int z) {
        if (canopy == null) return -1;
        Local local = local(x, z, surfaceY(x, z));
        return local == null || local.rain() < 1500 ? 0 : local.temperature() >= 10.5 ? 1 : 2;
    }

    /**
     * Whether giant trees may stand near a column: in worlds that read the canopy map, where its 256-block cell or
     * the nine columns past its edge hold a reading of giant height, in conifer country. Elsewhere no forest
     * column asks the map twice. Older worlds keep the Sierra Nevada's sequoia belt. None where the player chose
     * vanilla trees ({@link EarthConfig#customTrees()} off).
     */
    @Override protected boolean giants(int x, int z) {
        if (!customTrees()) return false;
        if (canopy == null) return oldRegion(x, z, OldRegions::sequoiaBelt);
        if (quick()) return false;
        int gx = x >> GIANT_CELL_BITS, gz = z >> GIANT_CELL_BITS;
        int asOf = canopyArrivals();
        long key = arrivalKey(gx, gz, asOf);
        Byte known = giantCells.get(key);
        if (known == null) {
            Boolean held = giantCell(gx, gz);
            known = held == null ? REFUSED : (byte) (held ? 1 : 0);
            giantCells.put(key, known);
        }
        if (known == REFUSED) {
            lacksCanopy(asOf);
            return false;
        }
        return known == 1;
    }

    @Override protected boolean farGiants(int x, int z, int voxel) {
        if (canopy == null) return giants(x, z);
        return !quick() && voxel <= 8 && giants(x, z);
    }

    /** Whether a cell holds giants; null where its canopy is not here yet. */
    @Nullable private Boolean giantCell(int gx, int gz) {
        // Conifer country first, which costs no download: at the cell's corners, middle and the middles of its sides.
        int x0 = gx << GIANT_CELL_BITS, z0 = gz << GIANT_CELL_BITS, half = 1 << GIANT_CELL_BITS - 1;
        boolean conifers = false;
        for (int j = 0; j <= 2 && !conifers; j++) for (int i = 0; i <= 2 && !conifers; i++) conifers = coniferCountry(x0 + i * half, z0 + j * half);
        if (!conifers) return false;
        int columns = 1 << GIANT_CELL_BITS - 4, cx0 = x0 >> 4, cz0 = z0 >> 4;
        for (int j = -GIANT_MARGIN; j < columns + GIANT_MARGIN; j++) for (int i = -GIANT_MARGIN; i < columns + GIANT_MARGIN; i++)
        {
            int metres = canopyColumn(cx0 + i, cz0 + j);
            if (metres >= GIANT_CANOPY) return true;
            // Left at once: the cell's other columns are most likely refused too.
            if (metres == CanopySource.NOT_LOADED) return null;
        }
        return false;
    }

    /** Whether a column's ecoregion is temperate conifer forest, as the Sierra Nevada's, the redwood coast's and the Cascades' are. */
    private boolean coniferCountry(int x, int z) {
        int eco = ecoregion(x, z);
        return eco != 0 && Ecoregions.get().biome(eco) == Ecoregions.TEMPERATE_CONIFER;
    }

    /**
     * Whether a forest column is in a grove of giant trees: where the canopy map shows conifers standing at giant
     * height, wherever on Earth that is. Worlds made before the map keep the Sierra Nevada's real sequoia groves.
     */
    private boolean sequoias(int x, int z, int y, int voxel) {
        if (!customTrees()) return false;
        if (canopy == null) { GeoPoint p = grid.tryGeographic(x, z); return p != null && OldRegions.grove(p, y - SEA); }
        if (quick() || voxel > 8 || !giants(x, z) || !coniferCountry(x, z)) return false;
        // Read a few dozen blocks aside, by broad noise: the map is stitched from strips of imagery that read heights
        // a little differently, and a grove must not end along a strip's straight edge. Then blended between the
        // columns round it, so a grove's edge is a curve and not a staircase of 16-block squares.
        int wx = x + sway(x, z, 0), wz = z + sway(x, z, 1);
        x = wx; z = wz;
        int ix = x - 8 >> 4, iz = z - 8 >> 4;
        double tx = (x - 8 - (ix << 4)) / 16.0, tz = (z - 8 - (iz << 4)) / 16.0;
        double north = groveColumn(ix, iz) * (1 - tx) + groveColumn(ix + 1, iz) * tx, south = groveColumn(ix, iz + 1) * (1 - tx) + groveColumn(ix + 1, iz + 1) * tx;
        return north * (1 - tz) + south * tz >= GROVE_GIANTS;
    }

    /** How far aside a column reads the canopy map's groves and old growth, in blocks: up to about 50, changing over a few hundred. */
    private int sway(int x, int z, int which) {
        return (int) Math.round(36 * patches.getValue(x / 260.0 + 51.3 + which * 19.1, z / 260.0 - 77.9 - which * 7.3)
                + 12 * patches.getValue(x / 70.0 - 3.7 - which * 11.9, z / 70.0 + 9.2 + which * 23.3));
    }

    /** How many of the 16-block columns within {@link #GROVE_REACH} of one read giant height on the canopy map. */
    private int groveColumn(int cx, int cz) {
        int asOf = canopyArrivals();
        long key = arrivalKey(cx, cz, asOf);
        Byte known = groveColumns.get(key);
        if (known == null) {
            int count = 0;
            for (int j = -GROVE_REACH; j <= GROVE_REACH; j++) for (int i = -GROVE_REACH; i <= GROVE_REACH; i++) {
                int metres = canopyColumn(cx + i, cz + j);
                if (metres == CanopySource.NOT_LOADED) {
                    if (count == 0) groveColumns.put(key, REFUSED);
                    return count;
                }
                if (metres >= GIANT_CANOPY) count++;
            }
            known = (byte) count;
            groveColumns.put(key, known);
        }
        if (known == REFUSED) {
            lacksCanopy(asOf);
            return 0;
        }
        return known;
    }

    /** Whether the forest type map has a pine plantation here in a country with woods of its own: conifers Fiordland has are podocarps. */
    private boolean plantation(int eco, int x, int z, Local local) {
        if (eco == EarthRegionalWoods.FIORDLAND) return false;
        Surface planted = typed(local, 0, x, z, modded);
        return planted != null && planted.spruce() >= 9;
    }

    /** Whether ground mapped as trees is closed forest whatever the canopy map reads. In plantations a low reading is a clearfell. */
    private boolean closedWoods(int eco, int x, int z, Local local) {
        return EarthRegionalWoods.closed(eco, local) && !plantation(eco, x, z, local);
    }

    /**
     * {@link #closedWoods} for the height of a tree, near or far, at a column the canopy map reads low. The climate is
     * taken at the height the voxel's own surface was made with, or the two could lie on either side of the tree line.
     */
    private boolean closedWoods(int x, int z, int voxel) {
        if (EarthRegionalWoods.country(ecoregion(x, z), 0) != EarthRegionalWoods.Country.NEW_ZEALAND) return false;
        int[] ground = {0, 0};
        if (quick()) previewGround(previewing.get()[0], x, z, ground);
        else if (voxel == 1) ground[0] = surfaceY(x, z);
        else farGround(Integer.numberOfTrailingZeros(voxel), x, z, ground);
        return closedWoodsAt(x, z, voxel, local(x, z, ground[0]));
    }

    /** The same from the column's climate, where the caller has it. */
    private boolean closedWoodsAt(int x, int z, int voxel, @Nullable Local local) {
        int eco = ecoregion(x, z);
        if (EarthRegionalWoods.country(eco, 0) != EarthRegionalWoods.Country.NEW_ZEALAND || groundCover(x, z, voxel) != WorldCoverSource.TREE_COVER) return false;
        return local != null && closedWoods(eco, x, z, local);
    }

    /** The forest of a climate: rainforest, bamboo, dry tropical woodland, pine, oak, birch, dark oak, cherry or taiga. */
    private Surface forest(Local local, double patch, int x, int z, int y, int voxel, ModdedBiomes modded) {
        if (forestV2 && EarthForestV2.aboveTreeLine(local)) return clearing(x, z, y, local, false, patch, false, 0, voxel, modded);
        // The tree line has woods of its own. Old growth and giants are measured near only, so there they would stand
        // on other ground than the same woods from afar.
        boolean treeLine = (forestV2 || greenTreeLine) && (local.zone() == ClimateZone.TUNDRA || local.zone() == ClimateZone.ICE);
        // Giant sequoias and coast redwoods among old conifers, on duff, in the real groves.
        if (!treeLine && sequoias(x, z, y, voxel)) {
            boolean redwood = canopy == null || local.rain() < 1500 || local.temperature() >= 10.5;
            return new Surface(redwood ? modded.redwoodForest : modded.oldGrowthConifer, patch > -0.2 ? PODZOL : GRASS, DIRT, 70, 7, 0, 90, 100, true, Tree.SEQUOIA);
        }
        if (!treeLine && oldGrowth(x, z, voxel) && local.zone() != ClimateZone.RAINFOREST && local.zone() != ClimateZone.TROPICAL_DRY)
            return new Surface(modded.oldGrowthConifer, patch > 0.3 ? PODZOL : GRASS, DIRT, 80, 8, 0, 110, 120, true);
        if (forestV2) {
            EarthRegionalWoods.Country country = country(x, z, local);
            if (country.ownWoods()) {
                // Pine plantations, as at Kaingaroa, stay what the forest type map says they are.
                return plantation(ecoregion(x, z), x, z, local) ? EarthRegionalWoods.plantation(typed(local, patch, x, z, modded))
                        : EarthRegionalWoods.forest(country, local, patch, kindRoll(x, z), voxel >= 8 || quick(), modded, savanna, plains, GRASS, DIRT, PODZOL, MOSS);
            }
        }
        // Subpolar oceanic dwarf birch/scrub with measured low canopy (0..6 m) stays sparse/treeless even when forest types mark broadleaf.
        if (local.zone() == ClimateZone.SUBPOLAR_OCEANIC || subpolarOpen(local)) {
            double height = lowHeight(x, z, voxel);
            if (height >= 0 && height <= 6)
                return new Surface(modded.grassland, GRASS, DIRT, height < 2 ? 0 : 18, 3, 7, 200, 220, true);
        }
        // Forest near the treeline is the taiga's and the forest type map's kinds whatever the canopy map reads, or reads not:
        // the reading only thins it, so neither snow nor kind changes round a clearing or with the distance.
        if (!treeLine) return climateForest(local, patch, x, z, modded);
        // The last trees have snow under them where the open ground beside them has, and where it is so cold that all taiga does.
        boolean snowy = coldSnowy(x, z, local);
        if (snowy && !forestV2) return climateForest(local, patch, x, z, modded);
        Local woods = woodClimate(local);
        if (snowy) woods = new Local(woods.zone(), Math.min(woods.temperature(), SNOWY_TAIGA - 1), woods.warmest(), woods.rain(), woods.koppen());
        Surface made = climateForest(woods, patch, x, z, modded);
        if (forestV2) return made;
        // Trees stay as thin at the tree line as v1 has them there, and too stunted for old growth's giants.
        return new Surface(made.biome() == oldTaiga ? taiga : made.biome(), made.top(), made.under(), Math.min(made.trees(), TREE_LINE_TREES), made.spruce(), made.birch(),
                made.grass(), made.flowers(), made.ferns(), made.broadleaf(), made.scrub());
    }

    /** Tree cover of the stunted woods at the tree line, in percent. */
    private static final int TREE_LINE_TREES = 30;

    /** The kinds of forest the forest type map and the climate choose. */
    private Surface climateForest(Local local, double patch, int x, int z, ModdedBiomes modded) {
        double t = local.temperature();
        Surface typed = typed(local, patch, x, z, modded);
        if (typed != null) return typed;
        // A tropical climate over an ecoregion that is not tropical forest, as in south Florida: no jungle there.
        if (local.zone() == ClimateZone.RAINFOREST || local.zone() == ClimateZone.TROPICAL_DRY) {
            int eco = ecoregion(x, z), biome = eco == 0 ? Ecoregions.NONE : Ecoregions.get().biome(eco);
            if (biome == Ecoregions.FLOODED_GRASSLAND) return new Surface(t >= 16 ? modded.bayou : modded.wetland, GRASS, DIRT, 40, 0, 0, 260, 280, false);
            if (biome == Ecoregions.TEMPERATE_BROADLEAF || biome == Ecoregions.TEMPERATE_CONIFER || biome == Ecoregions.TEMPERATE_GRASSLAND)
                return new Surface(modded.woodland, GRASS, DIRT, 70, 4, 0, 180, 200, false);
        }
        return switch (local.zone()) {
            case RAINFOREST -> patch < -0.5 && bamboo(x, z, local) ? bambooForest(patch) : new Surface(modded.rainforest, GRASS, DIRT, 90, 0, 0, 160, 170, true, Tree.JUNGLE);
            // Monsoon forest where the wet season is long; open woodland with grass between the trees, as in the
            // cerrado and the Pantanal's tree islands, where it is not; acacia savanna woodland where drier still.
            case TROPICAL_DRY -> local.rain() > 1800 ? new Surface(modded.tropics, GRASS, DIRT, 70, 0, 0, 150, 160, true, Tree.JUNGLE)
                    : local.rain() > 1000 ? new Surface(sparseJungle, GRASS, DIRT, 10, 0, 0, 300, 320, false, Tree.JUNGLE)
                    : new Surface(modded.lushSavanna, GRASS, DIRT, 35, 0, 0, 300, 310, false, Tree.ACACIA);
            case HOT_DESERT, HOT_STEPPE -> new Surface(savanna, GRASS, DIRT, 30, 0, 0, 260, 270, false, Tree.ACACIA);
            // Pinyon, juniper and pine on dry uplands.
            case COLD_DESERT, COLD_STEPPE -> t < 6 ? new Surface(modded.coniferousForest, GRASS, DIRT, 45, 10, 0, 200, 210, false)
                    : new Surface(savanna, GRASS, DIRT, 30, 4, 0, 260, 270, false);
            // Conifers on cooler, wetter Mediterranean mountains (the Sierra, the Cascades), oak below.
            case MEDITERRANEAN -> t < 12 ? new Surface(local.rain() > 900 ? modded.oldGrowthConifer : modded.coniferousForest, local.rain() > 900 && patch > 0.3 ? PODZOL : GRASS, DIRT, 80, 8, 0, 110, 120, true)
                    // Where summers are parched, holm oak and pine woods are open, with dry dust and leaf litter between.
                    : parched(local) ? new Surface(modded.mediterraneanForest, patch > 0.3 ? COARSE_DIRT : GRASS, DIRT, 55, 1, 0, 140, 170, false)
                    : new Surface(modded.mediterraneanForest, GRASS, DIRT, 70, 1, 0, 140, 170, false);
            case SUBTROPICAL -> patch < -0.62 && bamboo(x, z, local) ? bambooForest(patch)
                    // Jungle only where the ecoregion is tropical forest, as in south China; Florida's warm woods are oak and pine.
                    // Humid subtropical forest, where winters are cool, is evergreen broadleaf and laurel rather than jungle: dense,
                    // dark groves among broadleaf woods, as on south China's hills.
                    : t > 20 && tropicalForest(x, z) ? patch < -0.35 ? new Surface(modded.oldGrowthWoodland, GRASS, DIRT, 90, 0, 0, 80, 100, false, Tree.DARK_OAK)
                            : new Surface(modded.woodland, GRASS, DIRT, 88, 0, 0, 100, 130, true)
                    : t > 20 ? new Surface(modded.woodland, GRASS, DIRT, 70, 4, 0, 180, 200, false)
                    : groves(patch, x, z, local, new Surface(modded.woodland, GRASS, DIRT, 85, 0, 1, 100, 130, false), modded);
            case OCEANIC -> groves(patch, x, z, local, new Surface(modded.woodland, GRASS, DIRT, 82, t < 8 ? 3 : 0, 2, 90, 130, true), modded);
            case SUBPOLAR_OCEANIC -> new Surface(modded.coniferousForest, GRASS, DIRT, 70, 10, 0, 110, 120, true);
            // Broadleaf in the warmer continental interiors, mixed with birch and spruce further north.
            case CONTINENTAL -> t > 7 ? groves(patch, x, z, local, new Surface(modded.woodland, GRASS, DIRT, 85, 0, 2, 90, 130, false), modded)
                    : patch > 0.25 ? new Surface(birchForest, GRASS, DIRT, 82, 1, 8, 90, 130, false)
                    : patch < -0.25 ? new Surface(modded.coniferousForest, GRASS, DIRT, 82, 10, 0, 110, 120, true)
                    : new Surface(patch > 0 ? modded.mapleWoods : modded.seasonalForest, GRASS, DIRT, 82, 5, 2, 90, 120, true);
            // Snowy taiga only where the cold is extreme, so summer taiga is not dotted with snow-field patches.
            case SUBARCTIC -> {
                if (t < SNOWY_TAIGA) yield new Surface(modded.snowyConiferousForest, GRASS, DIRT, 65, 10, 0, 90, 100, true);
                // Podzol where the patches say, and more of it the more humus the soil map shows under the trees:
                // most of the floor in Finland's and Quebec's wet spruce woods, little in the dry larch taiga of Yakutia.
                double podzol = maps == null ? 0.45 : 0.45 - (soilCarbon(x, z) - 0.5) * 0.7;
                yield new Surface(patch > podzol && local.rain() > 500 ? oldTaiga : taiga, patch > podzol ? PODZOL : GRASS, DIRT, 75, 9, 1, 110, 120, true);
            }
            // Stunted trees at the treeline.
            case TUNDRA, ICE -> new Surface(t < -5 ? modded.snowyConiferousForest : grove, GRASS, DIRT, TREE_LINE_TREES, 10, 0, 60, 70, false);
        };
    }

    private final ThreadLocal<double[]> forestMix = ThreadLocal.withInitial(() -> new double[2]);

    /**
     * A forest column's woods as the forest type map has them, mixed with its climate, or null where the map has
     * nothing to say and the climate's own rules choose. Conifer and broadleaf stand apart in stands a few hundred
     * metres across, as much of the land in each as the map shows, so Germany's spruce plantations sit among its
     * beech woods, the Southeast's pinewoods among its oaks, and the Cascades' firs give way to the Willamette's oaks;
     * in mixed country a few spruces stand among the broadleaf too. Climate still says how the trees grow: snowy
     * taiga where it is bitter, birch and aspen where broadleaf woods meet the north, jungle where it is hot and wet.
     */
    @Nullable private Surface typed(Local local, double patch, int x, int z, ModdedBiomes modded) {
        if (forestTypes == null) return null;
        ColumnMemo memo = frayedMemo(x, z);
        if (!memo.frayValid) return null;
        double lat = memo.frayLat, lon = memo.frayLon;
        double[] mix = forestMix.get();
        if (!forestTypes.at(lat, lon, mix)) return null;
        double needle = mix[0], evergreen = mix[1], t = local.temperature();
        boolean conifer = woods(x, z, 0x434F4EL) < needle, evergreenBroadleaf = woods(x, z, 0x455647L) < evergreen;
        // Conifers among the broadleaf in mixed woods, none where the map has broadleaf alone.
        int spruce = needle < 0.15 ? 0 : (int) Math.min(4, Math.round(needle * 8));
        BlockState duff = patch > 0.3 ? PODZOL : GRASS;
        return switch (local.zone()) {
            case RAINFOREST, TROPICAL_DRY, HOT_DESERT, HOT_STEPPE -> {
                // Tropical pinewoods, as in Honduras' highlands, Cuba's and the Bahamas' pine islands and Luzon's
                // mountains: tall pines over grass.
                if (conifer) yield new Surface(forest, GRASS, DIRT, 55, 10, 0, 220, 240, false);
                // Monsoon woods that drop their leaves in the dry season, where the climate alone would make rainforest,
                // as in central India and Myanmar's teak country.
                if (local.zone() == ClimateZone.RAINFOREST && !evergreenBroadleaf && tropicalForest(x, z))
                    yield new Surface(sparseJungle, GRASS, DIRT, 60, 0, 0, 180, 200, true, Tree.JUNGLE);
                // Evergreen forest on a drier climate's wet hills, as on the Western Ghats' slopes and in the Atlantic Forest.
                // Not in a dry ecoregion on middling rain, where the evergreen woods are dry forest, as round Kingston (#369).
                if (local.zone() == ClimateZone.TROPICAL_DRY && evergreenBroadleaf && evergreen > 0.6 && local.rain() > 1000 && tropicalForest(x, z)
                        && !(seasonalTropics && local.rain() < DRY_ECOREGION_RAIN && dryEcoregion(lat, lon)))
                    yield new Surface(modded.rainforest, GRASS, DIRT, 80, 0, 0, 160, 170, true, Tree.JUNGLE);
                yield null;
            }
            case MEDITERRANEAN -> conifer
                    ? t < 12 ? null
                    // Aleppo, stone and maritime pine on the hills, as in Provence, Andalusia and the Peloponnese.
                    : new Surface(modded.mediterraneanForest, parched(local) && patch > 0.3 ? COARSE_DIRT : GRASS, DIRT, 55, 10, 0, 140, 170, false)
                    // Oak and chestnut woods below the mountains' conifers, as in the Sierra's foothills.
                    : t < 12 ? new Surface(modded.mediterraneanForest, GRASS, DIRT, 75, spruce, 0, 120, 150, false) : null;
            // The Southeast's pinewoods: loblolly, slash and longleaf, tall over grass.
            case SUBTROPICAL -> conifer ? new Surface(forest, GRASS, DIRT, 65, 10, 0, 200, 220, false)
                    // Monsoon woods of sal and teak that stand bare in the dry winter, as across central India, not dark laurel.
                    : !evergreenBroadleaf && evergreen < 0.4 && t > 20 && tropicalForest(x, z)
                    ? new Surface(sparseJungle, GRASS, DIRT, 55, 0, 0, 200, 220, false, Tree.JUNGLE) : null;
            // Douglas fir, hemlock and spruce, old and tall where the rain never stops, as west of the Cascades.
            case OCEANIC -> conifer ? local.rain() > 1400 && t >= 4 ? new Surface(modded.oldGrowthConifer, duff, DIRT, 80, 9, 0, 110, 120, true)
                    : new Surface(modded.coniferousForest, duff, DIRT, 80, 9, 1, 110, 120, true)
                    : groves(patch, x, z, local, new Surface(modded.woodland, GRASS, DIRT, 82, spruce, 2, 90, 130, true), modded);
            // Downy birch where the oceanic north has broadleaf, as in Iceland, the Faroes and the Norwegian coast.
            case SUBPOLAR_OCEANIC -> conifer ? null : new Surface(birchForest, GRASS, DIRT, 70, spruce, 8, 110, 130, true);
            case CONTINENTAL -> conifer ? new Surface(t < -2 ? modded.snowyConiferousForest : modded.coniferousForest, duff, DIRT, 82, 9, 1, 110, 120, true)
                    : t > 7 ? groves(patch, x, z, local, new Surface(modded.woodland, GRASS, DIRT, 85, spruce, 2, 90, 130, false), modded)
                    // Birch and aspen woods, and maple and oak among them where it is milder.
                    : patch > 0 || t < 3 ? new Surface(birchForest, GRASS, DIRT, 82, spruce, 8, 90, 130, false)
                    : new Surface(patch > -0.25 ? modded.mapleWoods : modded.seasonalForest, GRASS, DIRT, 82, spruce, 4, 90, 130, false);
            // Birch and aspen in the taiga, as across Russia's southern taiga and western Siberia's parkland.
            case SUBARCTIC -> conifer || t < -10 ? null : new Surface(modded.aspenGlade, GRASS, DIRT, 75, spruce, 9, 110, 130, true);
            // Aspen groves on dry mountains, as in the Rockies.
            case COLD_DESERT, COLD_STEPPE -> conifer || t >= 6 ? null : new Surface(modded.aspenGlade, GRASS, DIRT, 45, spruce, 8, 200, 210, false);
            case TUNDRA, ICE -> null;
        };
    }

    /**
     * Where in a stand a column falls, 0 to 1 and about evenly spread over that: a warped noise a few hundred
     * metres across with a finer layer and a grain of jitter, so a stand's edge is ragged, never a smooth curve.
     */
    private double woods(int x, int z, long salt) {
        double o = (salt & 0xFF) * 0.37;
        double wx = x / 170.0 + 0.7 * patches.getValue(x / 520.0 + o, z / 520.0 - 9.3), wz = z / 170.0 + 0.7 * patches.getValue(x / 520.0 - 4.1, z / 520.0 + o);
        double v = 0.8 * patches.getValue(wx + o, wz - o) + 0.25 * patches.getValue(x / 19.0 - o, z / 19.0 + o)
                + ((mix(x, salt, z) & 1023) / 511.5 - 1) * 0.12;
        // The noise's spread, as measured, made even.
        return 1 / (1 + Math.exp(-v * WOODS_SPREAD));
    }

    /** Scales {@link #woods}'s noise so the logistic makes it about even from 0 to 1. */
    private static final double WOODS_SPREAD = 4.2;

    // Fetching data ahead of generation -----------------------------------------------------------

    /**
     * Fetches the elevation tiles that cubes and every far level around a point read, several at a
     * time, so generation there never waits on the network. Failures are logged and left for the
     * generator's own retries. Elevation tiles, climate and land cover all load at once rather
     * than one after another, as each spends most of its time waiting on the network.
     */
    @Override public void prepare(int x, int z) { prepare(x, z, Double.MAX_VALUE, false, false); }

    /**
     * Fetches what {@link #prepare} does and the far levels' climate as far as they reach, for a
     * player arriving: over a new place the far columns waited on it longer than on all their other
     * data together, a row at a time.
     */
    @Override public void prepareFar(int x, int z) { prepare(x, z, Double.MAX_VALUE, true, false); }

    /**
     * How far {@link #prepareNear} fetches most of its data. Some goes further, as far as something near by reads it:
     * see the reaches below, and those of the land cover in {@link #fetchArea}.
     */
    private static final double NEAR_REACH = 3500;
    /** How far about an arrival the fields are fetched ahead of the cubes that read them. */
    private static final double FIELD_REACH = 512;
    /** How long an arrival waits for those fields, from when the fetching began, in nanoseconds. */
    private static final long FIELD_WAIT = 4_000_000_000L;
    /** How far from its point a famous place's landing may be searched for, and a little more. */
    private static final double LANDING_REACH = 2300;
    /** How far round a place the water survey reads. */
    private static final double WATER_REACH = 8800;

    /** How far from a column a volcanic cone is looked for, its foot included: see {@link #coneOf}. */
    private static final double CONE_REACH = 15_536;
    /** How far from a column the ground is looked at for a mire's levelness: see {@link #levelCell}. */
    private static final double MIRE_REACH = 2_300;

    /** How far round a place the cubes' rock layers look for dry country, and no further than the climate fetched for them. */
    private double dryReach(int x, int z) { return Math.min(24000, NEAR_REACH + Strata.dryReach(grid.groundMetresPerBlock(x, z))); }

    /**
     * Fetches what the cubes about a point, the search for a landing there and the far levels' first columns read, or
     * with {@code awaited} the landing's alone, so that a traveller can arrive before the far levels' data is in:
     * {@link #prepareFar} then fetches the rest. A place got ready for later ({@code /earth preload}), or with no far
     * fetch behind it, asks for all of it.
     */
    @Override public void prepareNear(int x, int z, boolean awaited) { prepare(x, z, NEAR_REACH, false, awaited); }

    /**
     * {@code -Dearthplatform.earth.prepareLog=true} logs, after each fetch here, when its last pieces came in and how
     * long each took: what a travel to a new place waited on.
     */
    private static final boolean PREPARE_LOG = Boolean.getBoolean("earthplatform.earth.prepareLog");

    record Preparation(int x, int z, double reach, boolean far, boolean awaited) {}
    final ConcurrentHashMap<Preparation, CompletableFuture<Void>> preparations = new ConcurrentHashMap<>();

    private void prepare(int x, int z, double most, boolean far, boolean awaited) {
        prepareOnce(preparations, new Preparation(x, z, most, far, awaited), () -> fetchArea(x, z, most, far, awaited));
    }

    static void prepareOnce(ConcurrentHashMap<Preparation, CompletableFuture<Void>> flights, Preparation request, Runnable fetch) {
        // Startup and arrivals can request the same place simultaneously. Never wait
        // while holding a slot that the owner's child loads might themselves need.
        if (MemoryPressure.inHeavy()) {
            fetch.run();
            return;
        }
        singleFlight(flights, request, () -> {
            fetch.run();
            return null;
        });
    }

    /** How far round an arrival the far levels' climate is fetched, one square after another, nearest first. */
    static double[] farClimateReaches(int outer, double dry) {
        double usual = Math.max(24000, (Math.min(outer, Far.DEFAULT_OUTER) + 1) * (double) Far.width(Far.MAX_LEVEL) + dry);
        double all = Math.max(24000, (outer + 1) * (double) Far.width(Far.MAX_LEVEL) + dry);
        return all > usual ? new double[] {24000, usual, all} : new double[] {24000, all};
    }

    /** @param awaited whether someone waits for a landing here, with the far levels' own fetch to follow: theirs is left to that */
    private void fetchArea(int x, int z, double most, boolean far, boolean awaited) {
        record Tile(int zoom, int x, int y) {}
        List<Runnable> loads = new ArrayList<>();
        long began = System.nanoTime();
        List<String> finished = PREPARE_LOG ? java.util.Collections.synchronizedList(new ArrayList<>()) : null;
        java.util.function.BiConsumer<String, Runnable> add = (name, load) -> loads.add(finished == null ? load : () -> {
            long start = System.nanoTime();
            load.run();
            finished.add(String.format(Locale.ROOT, "%5.2f s %s (%.2f s)", (System.nanoTime() - began) / 1e9, name, (System.nanoTime() - start) / 1e9));
        });
        // Failures are told once for the whole fetch: with a data server down, each of hundreds of pieces fails.
        java.util.concurrent.atomic.AtomicInteger failed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> first = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.function.BiConsumer<String, RuntimeException> missed = (piece, failure) -> {
            failed.incrementAndGet();
            first.compareAndSet(null, piece + ": " + failure.getMessage());
        };
        // Each level's zoom, out to about three quarters of the level's square, as far as level 6 (17.6 km of
        // blocks); the levels beyond load as they come. The water survey reads its own zoom 8.8 km around.
        Map<Integer, Double> zooms = new TreeMap<>();
        boolean near = most <= NEAR_REACH;
        for (int level = 1; level <= 6; level++) {
            // A zoom between the cubes' own and the towers' is read by far columns alone: a traveller does not wait for it.
            if (awaited && zoom(level) < zoom(1) && zoom(level) > TOWER_ZOOM) continue;
            zooms.merge(zoom(level), Math.min(most, 275.0 * (1 << level)), Math::max);
        }
        // The search for a landing reads the ground this far out at the finest zoom: fetched here together, not one by one.
        zooms.merge(zoom(1), LANDING_REACH, Math::max);
        // Tiles read as they are, without the ground under towns: a traveller waits for no more than is read there.
        Map<Integer, Double> plainZooms = new TreeMap<>();
        (awaited ? plainZooms : zooms).merge(WATER_ZOOM, WATER_REACH, Math::max);
        // A water level is held against the ground at that zoom too, wherever the search may look.
        zooms.merge(WATER_ZOOM, LANDING_REACH, Math::max);
        if (near) {
            // Towers and stray water look for hills at their own zoom. In the far north a level that reads it reaches
            // little over a kilometre, and the rest came in one by one.
            zooms.merge(TOWER_ZOOM, NEAR_REACH, Math::max);
            // Volcanic cones are told by these tiles kilometres off, and the rock layers look for dry country by the
            // climate at their heights, as far as the climate below.
            plainZooms.put(FAR_ZOOM, Math.max(LANDING_REACH + (reliefV3 ? Math.max(CONE_REACH, (2 * CONE_RADIUS + 1000) / grid.groundMetresPerBlock(x, z)) : CONE_REACH), climate == null ? 0 : dryReach(x, z)));
            // Mires are told by the ground itself.
            zooms.merge(FAR_ZOOM, LANDING_REACH + MIRE_REACH, Math::max);
        }
        // Open sea in the detail tiles reads the bathymetry's coarser zoom, which towers and the shore ask for at once.
        zooms.merge(GlobalElevation.BATHYMETRY_ZOOM, WATER_REACH, Math::max);
        Set<Tile> asked = new HashSet<>();
        java.util.function.BiConsumer<Map<Integer, Double>, GlobalElevation.Tiles> addTiles = (reaches, source) -> reaches.forEach((zoom, reach) ->
                collectTiles(zoom, x, z, reach, (tx, ty) -> {
                    Tile tile = new Tile(zoom, tx, ty);
                    if (!asked.add(tile)) return;
                    add.accept("elevation " + tile.zoom + "/" + tile.x + "/" + tile.y, () -> {
                        try { source.tile(tile.zoom, tile.x, tile.y); }
                        catch (RuntimeException failure) { missed.accept("elevation tile " + tile.zoom + "/" + tile.x + "/" + tile.y, failure); }
                    });
                }));
        if (roads != null) {
            // Roads are taken only out of the tiles that cubes stand on, and not out of the outermost, which need the tiles
            // past them for it; out of the rest as columns are made, so that no traveller waits for it.
            int finest = zoom(1), across = 1 << finest;
            Set<Tile> square = new HashSet<>();
            collectTiles(finest, x, z, zooms.get(finest), (tx, ty) -> square.add(new Tile(finest, tx, ty)));
            for (Tile tile : square) {
                boolean inside = true;
                for (int k = 0; k < 9; k++) inside &= square.contains(new Tile(finest, Math.floorMod(tile.x + k % 3 - 1, across), tile.y + k / 3 - 1));
                if (!inside || !asked.add(tile)) continue;
                add.accept("ground " + tile.zoom + "/" + tile.x + "/" + tile.y, () -> {
                    try { ground.tile(tile.zoom, tile.x, tile.y); }
                    catch (RuntimeException failure) { missed.accept("elevation tile " + tile.zoom + "/" + tile.x + "/" + tile.y, failure); }
                });
            }
            for (GeoBox box : geoBoxes(x, z, 300)) add.accept("bridges", () -> {
                try { bridges.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon()); }
                catch (RuntimeException failure) { missed.accept("bridges", failure); }
            });
        }
        addTiles.accept(zooms, roaded);
        // Those the ground was asked for are read on the way to it.
        addTiles.accept(plainZooms, tiles::tile);
        // The maps of the roads near by at once, not each after the elevation that asks for it.
        if (roads != null) for (GeoBox box : geoBoxes(x, z, awaited ? LANDING_REACH : Math.min(most, WATER_REACH))) roads.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon());
        if (climate != null) {
            // The cubes and the search for a landing read climate only where their rock layers look for dry country,
            // a zone's reach past the ground they stand on: all of that at once, as piece by piece it comes in far
            // smaller reads. No further for a traveller waiting to arrive: each row of the climate's elevation is a
            // request of its own to a host that takes eight at a time, and the 24,000 blocks fetched here before were
            // the last of a trip's data to come in, over half of them rows nothing read until the far levels did.
            // The far levels read climate across their whole square, and their rock layers look a zone's reach past
            // that: some 230 rows of each variable, which came in one request each as the columns needed them. The
            // rows of the levels nearest the player first, which are made first, and those as far as the default
            // distance before the rest of a farther one.
            double[] reaches = !far ? new double[] {dryReach(x, z)}
                    : farClimateReaches(Far.outer(), Strata.dryReach(grid.groundMetresPerBlock(x, z)));
            add.accept("climate", () -> {
                try {
                    for (double reach : reaches) {
                        for (GeoBox box : geoBoxes(x, z, reach)) {
                            climate.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon());
                        }
                    }
                } catch (RuntimeException failure) { missed.accept("climate", failure); }
            });
        }
        if (canopy != null) {
            // Tree heights for the trees that stand near by; further out the far levels draw no trees.
            double reach = Math.min(most, 3500);
            for (GeoBox box : geoBoxes(x, z, reach)) {
                loads.add(() -> {
                    try { canopy.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon(), CANOPY_OVERVIEW); }
                    catch (RuntimeException failure) { missed.accept("canopy height", failure); }
                });
            }
        }
        if (rivers != null) {
            double reach = Math.min(most, 3500);
            for (GeoBox box : geoBoxes(x, z, reach)) {
                add.accept("rivers", () -> {
                    try { rivers.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon()); }
                    catch (RuntimeException failure) { missed.accept("rivers", failure); }
                });
                // What a river among buildings is judged by: a traced square kept on disk reads none of it.
                // Iceland's river map takes a moment to read, once.
                if (sunkStreams != null && IcelandicRivers.covers((box.minLat() + box.maxLat()) / 2, (box.minLon() + box.maxLon()) / 2)) add.accept("mapped rivers", () -> {
                    try { IcelandicRivers.preload(); }
                    catch (RuntimeException failure) { missed.accept("mapped rivers", failure); }
                });
                if (faintRivers != null) add.accept("surface water", () -> {
                    try { waterRecord.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon()); }
                    catch (RuntimeException failure) { missed.accept("surface water", failure); }
                });
            }
        }
        if (imagery != null) {
            // Imagery: full detail near by, coarser zooms further out, as the far levels read them.
            double[] imageryReaches = {3500, 7000, 14000, 24000};
            for (int k = 0; k < imageryReaches.length; k++) {
                double reach = Math.min(most, imageryReaches[k]);
                int zoom = ImagerySource.MAX_ZOOM - k;
                add.accept("imagery " + zoom, () -> {
                    try { imagery.prefetch(grid, x - reach, z - reach, x + reach, z + reach, zoom); }
                    catch (RuntimeException failure) { missed.accept("imagery", failure); }
                });
            }
        }
        if (cover != null) {
            // Land cover: full detail near by, overviews further out, as the far levels read them; the water survey's
            // overview as far as the sea checks by a coast look for ice.
            double[] reaches = {3500, 7000, 48000};
            for (int overview = 0; overview < reaches.length; overview++) {
                // The water survey's overview in full: the sea checks by a landing read it.
                double reach = overview == WATER_OVERVIEW ? reaches[overview] : Math.min(most, reaches[overview]);
                int level = overview;
                for (GeoBox box : geoBoxes(x, z, reach)) {
                    add.accept("land cover " + level, () -> {
                        try { cover.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon(), level); }
                        catch (RuntimeException failure) { missed.accept("land cover", failure); }
                    });
                }
            }
            // And the overview joinsOpenSea() reads its sea cells at, which a landing by the coast asks first.
            int seaOverview = Mth.clamp(Mth.floor(Math.log(SEA_CELL * grid.groundMetresPerBlock(x, z) / PIXEL_METRES) / Math.log(2)), 0, WorldCoverSource.MAX_OVERVIEW);
            for (GeoBox box : geoBoxes(x, z, 24000)) {
                add.accept("land cover sea", () -> {
                    try { cover.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon(), seaOverview); }
                    catch (RuntimeException failure) { missed.accept("land cover", failure); }
                });
            }
        }
        FieldRules farm = fields;
        // The fields under the ground the landing cubes make; the rest is read as columns are made. On a thread of
        // its own, waited for only so long: a slow field host must not hold an arrival.
        Thread fieldsAhead = null;
        if (farm != null) {
            List<GeoBox> boxes = geoBoxes(x, z, Math.min(most, FIELD_REACH));
            fieldsAhead = Thread.ofVirtual().name("earth-fields-ahead").start(() -> {
                try {
                    for (GeoBox box : boxes) farm.prefetch(box.minLat(), box.minLon(), box.maxLat(), box.maxLon());
                } catch (RuntimeException failure) { missed.accept("fields", failure); }
            });
        }
        long fieldsDue = System.nanoTime() + FIELD_WAIT;
        boolean inherited = MemoryPressure.inHeavy();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Runnable load : loads) pool.execute(() -> MemoryPressure.runWithInheritedHeavy(inherited, () -> MemoryPressure.runHeavy(load)));
        }
        if (fieldsAhead != null) {
            try { fieldsAhead.join(java.time.Duration.ofNanos(Math.max(0, fieldsDue - System.nanoTime()))); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        if (finished != null) {
            List<String> last = new ArrayList<>(finished);
            last.sort(java.util.Comparator.reverseOrder());
            EarthPlatformMod.LOGGER.info("Earth data fetched to {} blocks: {} pieces in {} s; last in: {}", (int) Math.min(most, 1e7), last.size(),
                    String.format(Locale.ROOT, "%.2f", (System.nanoTime() - began) / 1e9), String.join("; ", last.subList(0, Math.min(14, last.size()))));
        }
        if (failed.get() > 0)
            EarthPlatformMod.LOGGER.warn("Could not prefetch {} of {} pieces of Earth data; generation asks for them again (first: {})", failed.get(), loads.size(), first.get());
    }

    private record GeoBox(double minLat, double minLon, double maxLat, double maxLon) {}

    /**
     * Geographic bounding box(es) covering a square of radius {@code reach} blocks around {@code (x, z)}.
     * Preserves the exact two-corner lookup for Web Mercator and samples an 9x9 grid for non-Mercator
     * projections, splitting across the antimeridian when needed.
     */
    private List<GeoBox> geoBoxes(double x, double z, double reach) {
        if (mercator != null) {
            GeoPoint a = mercator.geographic(x - reach, z + reach), b = mercator.geographic(x + reach, z - reach);
            return List.of(new GeoBox(a.latitude(), a.longitude(), b.latitude(), b.longitude()));
        }
        double minLat = Double.POSITIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
        double minLon = Double.POSITIVE_INFINITY, maxLon = Double.NEGATIVE_INFINITY;
        double minPosLon = Double.POSITIVE_INFINITY, maxNegLon = Double.NEGATIVE_INFINITY;
        int samples = 8;
        for (int j = 0; j <= samples; j++) {
            double sz = z - reach + (2.0 * reach * j) / samples;
            for (int i = 0; i <= samples; i++) {
                double sx = x - reach + (2.0 * reach * i) / samples;
                GeoPoint p = grid.tryGeographic(sx, sz);
                if (p == null) continue;
                double lat = p.latitude(), lon = p.longitude();
                minLat = Math.min(minLat, lat);
                maxLat = Math.max(maxLat, lat);
                minLon = Math.min(minLon, lon);
                maxLon = Math.max(maxLon, lon);
                if (lon >= 0) minPosLon = Math.min(minPosLon, lon);
                else maxNegLon = Math.max(maxNegLon, lon);
            }
        }
        if (!Double.isFinite(minLat)) return List.of();
        if (maxLon - minLon <= 180.0) {
            return List.of(new GeoBox(minLat, minLon, maxLat, maxLon));
        }
        List<GeoBox> split = new ArrayList<>(2);
        if (Double.isFinite(maxNegLon)) split.add(new GeoBox(minLat, -180.0, maxLat, maxNegLon));
        if (Double.isFinite(minPosLon)) split.add(new GeoBox(minLat, minPosLon, maxLat, 180.0));
        return split;
    }

    /** Calls {@code accept(tx, ty)} for slippy elevation tiles at {@code zoom} covering {@code (x, z) +/- reach}. */
    private void collectTiles(int zoom, double x, double z, double reach, java.util.function.BiConsumer<Integer, Integer> accept) {
        int tilesAcross = 1 << zoom;
        if (mercator != null) {
            int x0 = (int) Math.floor(mercator.pixelX(x - reach, zoom) / 256), x1 = (int) Math.floor(mercator.pixelX(x + reach, zoom) / 256);
            int y0 = (int) Math.floor(mercator.pixelY(z - reach, zoom) / 256), y1 = (int) Math.floor(mercator.pixelY(z + reach, zoom) / 256);
            for (int ty = Math.max(0, y0); ty <= Math.min(tilesAcross - 1, y1); ty++) {
                for (int tx = x0; tx <= x1; tx++) accept.accept(Math.floorMod(tx, tilesAcross), ty);
            }
            return;
        }
        for (GeoBox box : geoBoxes(x, z, reach)) {
            if (box.minLat() > MercatorGrid.MAX_LATITUDE) continue;
            double topLat = Math.min(MercatorGrid.MAX_LATITUDE, box.maxLat());
            double botLat = Math.max(-MercatorGrid.MAX_LATITUDE, box.minLat());
            int x0 = (int) Math.floor(MercatorGrid.UNIT.pixelX(MercatorGrid.UNIT.blockX(new GeoPoint(topLat, box.minLon())), zoom) / 256);
            int x1 = (int) Math.floor(MercatorGrid.UNIT.pixelX(MercatorGrid.UNIT.blockX(new GeoPoint(topLat, box.maxLon())), zoom) / 256);
            int y0 = (int) Math.floor(MercatorGrid.UNIT.pixelY(MercatorGrid.UNIT.blockZ(new GeoPoint(topLat, box.minLon())), zoom) / 256);
            int y1 = (int) Math.floor(MercatorGrid.UNIT.pixelY(MercatorGrid.UNIT.blockZ(new GeoPoint(botLat, box.maxLon())), zoom) / 256);
            int loY = Math.max(0, Math.min(y0, y1)), hiY = Math.min(tilesAcross - 1, Math.max(y0, y1));
            int loX = Math.min(x0, x1), hiX = Math.max(x0, x1);
            if ((long) (hiX - loX + 1) * (hiY - loY + 1) > 1024) continue;
            for (int ty = loY; ty <= hiY; ty++) {
                for (int tx = loX; tx <= hiX; tx++) accept.accept(Math.floorMod(tx, tilesAcross), ty);
            }
        }
    }
}

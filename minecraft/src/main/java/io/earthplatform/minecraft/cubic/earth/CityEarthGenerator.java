package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.*;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.lang.ref.Reference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntBinaryOperator;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.Fluid;

/** Only an opted-in Earth constructs this generator. Wilderness retains the batched sky-top path. */
public class CityEarthGenerator extends EarthGenerator implements CityPlan.Terrain, CityShore.Urban {
    private static final int LAST_CITY_LEVEL = 3;
    /** The value of a world's {@code earth.landmarks}. Without one it has none. */
    public static final String LANDMARKS_V1 = Landmarks.ID;
    /** The value of a world's {@code earth.structures}. Without one Minecraft's structures stand wherever its own rules put them. */
    public static final String STRUCTURES_CLEAR = StructureSites.ID;
    /** A missing saved style is the original city generator, never today's creation default. */
    public enum Style {
        V1(""), WATERFRONT_V2("waterfront-v2"), HORIZON_V3("horizon-v3"),
        /** Experimental: horizon-v3 with the streets of {@link CityStreets}. Never a default, and may change until its first public release. */
        STREETS_V4("streets-v4");

        private final String pin;
        Style(String pin) { this.pin = pin; }
        public String pin() { return pin; }
        /** Styles build on one another, in order. */
        public boolean atLeast(Style older) { return compareTo(older) >= 0; }
        public static Style parse(String pin) {
            if (pin == null || pin.isEmpty()) return V1;
            for (Style style : values()) if (style.pin.equals(pin)) return style;
            throw new IllegalArgumentException("Unsupported city style '" + pin + "'");
        }
    }

    private final CitySource source;
    private final Style style;
    private final CityHeightSource heights;
    /** Houses the map lacks. Streets-v4 only. */
    @Nullable private final io.earthplatform.geography.globe.CityInfill infill;
    /** By {@link io.earthplatform.geography.globe.CityInfill#arrivals}, the test for what was made of houses laid without all their data then. */
    private final Map<Integer, java.util.function.BooleanSupplier> housesLacked = new ConcurrentHashMap<>();
    /** Blocks from which houses can have a say in a place: how close a town stands is judged in wide windows. */
    private static final int HOUSES = 1200;
    /** Blocks past a square in which a house can stand that the map gives for the square. */
    private static final int BESIDE = 64;
    @Nullable private final BuildingHeightMap skyline;
    private final ThreadLocal<FarJob> farJob = new ThreadLocal<>();
    private final boolean detailed;
    private final CityBridges bridges;
    @Nullable private final ClimateSource cityClimate;
    @Nullable private final WorldCoverSource cityCover;
    @Nullable private final CityStreets streets;
    @Nullable private final Landmarks landmarks;
    /** Streets-v4 only. */
    @Nullable private final Turbines turbines;
    @Nullable private StructureSites structureSites;
    /** What a bamboo jungle is where a landmark keeps it clear. Grass has nearly the same green in both. */
    private final net.minecraft.core.Holder<Biome> lawn;
    private final RotatingCache<Long, Boolean> warmCoasts = new RotatingCache<>(2048);
    private final RotatingCache<Long, CitySource.Features> shoreContext = new RotatingCache<>(128);
    private final RotatingCache<Long, CityShore.WaterEvidence> shoreEvidence = new RotatingCache<>(2048);
    private final RotatingCache<Long, CityShore.Town> towns = new RotatingCache<>(2048);
    private final RotatingCache<Long, Boolean> strands = new RotatingCache<>(4096);
    private final RotatingCache<Long, Boolean> urbanMarkers = new RotatingCache<>(2048);
    private final RotatingCache<Long, CityPlan> plans = new RotatingCache<>(4096);
    /** Of the plans of streets-v4 made while data was lacking, the tests of whether they may still be used. */
    private final RotatingCache<Long, Shared<CityPlan>> lackingPlans = new RotatingCache<>(1024);
    private final RotatingCache<Long, Integer> districts = new RotatingCache<>(2048);
    private final RotatingCache<Long, CityBuilding> buildings = new RotatingCache<>(32768);
    private final RotatingCache<Long, List<CitySource.Building>> massings = new RotatingCache<>(4096);
    /** Streets-v4 only: chunks before their buildings, as a front door has to know the finished ground in chunks not made yet. */
    private final RotatingCache<Long, Shared<CityPlan.Ground>> grounds = new RotatingCache<>(1024);
    /** Whether a bridge can reach a chunk. Homes ask it of every block, and most need no streets laid for the answer. */
    private final RotatingCache<Long, Boolean> bridged = new RotatingCache<>(1024);
    private final RoomPlans roomPlans = new RoomPlans(RoomPlans.LIMIT);
    private final ConcurrentHashMap<Long, CompletableFuture<Shared<CityPlan>>> loading = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(() -> {
        roomPlans.shed();
        plans.shed();
        lackingPlans.shed();
        grounds.shed();
        bridged.shed();
        buildings.shed();
        massings.shed();
        districts.shed();
        warmCoasts.clear();
        shoreContext.shed();
        shoreEvidence.shed();
        towns.shed();
        strands.shed();
        urbanMarkers.shed();
        shedStreets();
        shedLandmarks();
    });
    /** The hook above is made before the landmarks are. */
    private void shedLandmarks() {
        if (landmarks != null) landmarks.shed();
        if (turbines != null) turbines.shed();
    }
    /** The chunks whose plan a worker was asked for: to see if one can land there, and for cubes the server thread makes. */
    private final Set<Long> requested = ConcurrentHashMap.newKeySet(), awaited = ConcurrentHashMap.newKeySet();
    /** How many of each at once. A load of the cubes around a block wants the plans of 25 chunks. */
    static final int MAX_LANDINGS = 16, MAX_AWAITED = 64;
    /** When a worker asked for one last failed, by {@link System#nanoTime}. */
    private final RotatingCache<Long, Long> failedPlans = new RotatingCache<>(1024);
    private volatile MinecraftServer server;

    public CityEarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                              @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery,
                              @Nullable RiverMap rivers, @Nullable BareEarth bareEarth, Path world, boolean online) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth, world, online, false);
    }

    public CityEarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                              @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery,
                              @Nullable RiverMap rivers, @Nullable BareEarth bareEarth, Path world, boolean online, boolean detailed) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth, world, online,
                detailed ? Style.WATERFRONT_V2 : Style.V1);
    }

    public CityEarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                              @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery,
                              @Nullable RiverMap rivers, @Nullable BareEarth bareEarth, Path world, boolean online, Style style) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth, world, online, style, null);
    }

    /** @param skyline measured building heights for the far skyline of streets-v4; older styles and null keep the inferred one */
    public CityEarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                              @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery,
                              @Nullable RiverMap rivers, @Nullable BareEarth bareEarth, Path world, boolean online, Style style,
                              @Nullable BuildingHeightMap skyline) {
        this(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth, world, online, style, skyline, false);
    }

    /** @param landmarks whether famous landmarks the map has no shape for are drawn; styles before horizon-v3 have none */
    public CityEarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                              @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery,
                              @Nullable RiverMap rivers, @Nullable BareEarth bareEarth, Path world, boolean online, Style style,
                              @Nullable BuildingHeightMap skyline, boolean landmarks) {
        super(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth);
        this.style = java.util.Objects.requireNonNull(style);
        this.landmarks = landmarks && style.atLeast(Style.HORIZON_V3) ? new Landmarks(grid(), SEA) : null;
        this.skyline = style.atLeast(Style.STREETS_V4) ? skyline : null;
        infill = streetCities() && cover != null ? new io.earthplatform.geography.globe.CityInfill(world, new CityTown(cover, this.skyline, this.landmarks, grid()), CityRegions::at) : null;
        if (infill != null) infill.told(this::lacksHouses);
        source = style.atLeast(Style.HORIZON_V3)
                ? new CitySource(world, grid(), online, CityRegions::at, streetCities(), landmarks, infill)
                : new CitySource(world, grid(), online);
        this.heights = this.skyline == null ? CityHeightSource.INFERRED : new CitySkyline(grid(), skyline, this::onTick);
        this.detailed = style.atLeast(Style.WATERFRONT_V2);
        this.bridges = this.detailed ? new CityBridges(source) : null;
        this.streets = style.atLeast(Style.STREETS_V4) ? new CityStreets(this, source::query, (x, z, width) -> refine(source.query(x, z, width)), this::building) : null;
        this.cityClimate = climate;
        this.cityCover = cover;
        lawn = biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.SPARSE_JUNGLE);
        this.turbines = streetCities() ? new Turbines(source, grid(), SEA) : null;
    }

    /** Before the world opens: keeps Minecraft's own surface buildings clear of the real ones. Not in styles before horizon-v3. */
    public void enableClearStructures() {
        if (horizonCities()) structureSites = new StructureSites(source, landmarks, grid(), this::onTick, streets != null);
    }
    @Override public boolean keepsStructuresClear() { return structureSites != null; }
    @Override protected java.util.function.Predicate<List<net.minecraft.world.level.levelgen.structure.BoundingBox>> structureSites() { return structureSites; }

    @Override protected boolean cities() { return true; }
    /** In streets-v4 the plots say what is green and what is paved in a town. */
    @Override protected boolean plainTowns() { return streets != null; }
    @Override public String credits() { return super.credits() + ". Cities & Roads: " + CitySource.CREDIT
            + (detailed ? ". Roof data: public domain U.S. Geological Survey 3DEP" : "")
            + (horizonCities() ? ". Country boundaries: Natural Earth (public domain)" : "")
            + (skyline != null ? ". Distant building heights: " + BuildingHeightSource.ATTRIBUTION + " (heights modified)" : ""); }
    @Override public String farFingerprint() {
        String legacy = super.farFingerprint() + ",cities=" + CitySource.ID + ",cityLod=2";
        return legacy + (landmarks == null ? "" : ",landmarks=" + Landmarks.LOOK) + switch (style) {
            case V1 -> "";
            case WATERFRONT_V2 -> ",cityStyle=waterfront-v2,cityHeights=city-heights-3dep-v1";
            case HORIZON_V3 -> ",cityStyle=horizon-v3,cityHeights=city-heights-3dep-v1,roadRules=v1,countries=EPC3,skyline=v1";
            // A change to what streets-v4 draws far away needs a new token here, or old far columns stay on disk.
            case STREETS_V4 -> ",cityStyle=streets-v4,cityHeights=city-heights-3dep-v1,roadRules=v1,countries=EPC3,homes=v2,roofs=v1,fronts=v1,interiors=v1,kinds=v1,turbines=v1,skyline=" + heights.stamp() + ",streets=v2,infill=" + io.earthplatform.geography.globe.CityInfill.ID + ",far=" + CityGrain.STAMP;
        };
    }
    @Override public void prepareNear(int x, int z, boolean awaited) {
        MinecraftServer current = server;
        if (skyline != null) skyline.hold();
        try {
            if (streetCities() && (current == null || !current.isSameThread())) CityArrival.prefetch(source, x, z);
            super.prepareNear(x, z, awaited);
        } finally { if (skyline != null) skyline.release(); }
    }
    private boolean onTick() {
        MinecraftServer current = server;
        return current != null && current.isSameThread();
    }
    /** The server thread's alone: whether it is making a cube, which is kept and must come out as a worker's does. */
    private final Hurry hurry = new Hurry();

    /**
     * The test for what the server thread made with trees on roads and lots, as it does not wait for a plan to answer a
     * question of its own. Its other questions may use that. All other threads make their own, and so does it for a cube:
     * the test says no while it makes one and yes again after, which is as true then as it was before.
     */
    private static final class Hurry implements java.util.function.BooleanSupplier {
        private volatile long tick;
        private boolean making;
        @Override public boolean getAsBoolean() { return Thread.currentThread().threadId() == tick && !making; }
    }
    @Override public void attach(ServerLevel level) {
        server = level.getServer();
        super.attach(level);
    }

    @Override public int housesLaid() { return infill == null ? 0 : infill.laid(); }
    private void lacksHouses(int asOf) { lacks(housesLacked.computeIfAbsent(asOf, then -> until(infill.arrivals(), then))); }

    /** The key of a chunk, or of anything else that is kept of a town, as its houses were laid by {@code laid}. */
    private static long town(int x, int z, int laid) { return town(((long) x << 32) ^ (z & 0xffffffffL), laid); }
    private static long town(long key, int laid) { return key ^ laid * 0x9E3779B97F4A7C15L; }

    /**
     * Something made or kept of a town in a square of blocks, noting that this thread's work lacks what the houses about it lack.
     * Whoever comes here has it looked at, now and then, whether that has come. What was found by then goes by the houses as they
     * were, so it is found once more; not again and again, as somewhere a tile can always be coming.
     *
     * @param found gives it by {@link #housesLaid}
     */
    <V> V town(java.util.function.IntFunction<V> found, int x, int z, int width) {
        if (infill == null) return found.apply(0);
        infill.ask();
        int laid = infill.laid();
        V made = found.apply(laid);
        int now = infill.laid();
        if (now != laid) made = found.apply(laid = now);
        housesKept(laid, x, z, width, HOUSES);
        return made;
    }
    private void housesKept(int laid, int x, int z, int width, int round) {
        if (infill == null || infill.whole(laid)) return;
        int mx = x + width / 2, mz = z + width / 2;
        var at = grid().tryBlockCentre(mx, mz);
        if (at != null && infill.lacking(laid, at.latitude(), at.longitude(), (width / 2 + round) * grid().groundMetresPerBlock(mx, mz))) lacksHouses(laid);
    }
    @Override public void housesKept(int laid, int x, int z, int width) { housesKept(laid, x, z, width, BESIDE); }

    /** What landmarks stand on. This can wait for a tile. */
    private final Landmarks.Ground footings = new Landmarks.Ground() {
        @Override public int land(int x, int z) { return surfaceY(x, z); }
        @Override public long mark() { return lackMark(); }
        @Override public boolean lacked(long mark) { return lackedSince(mark) != null; }
        @Override public boolean hurried() { return onTick(); }
        @Override public void lacks(java.util.function.BooleanSupplier good) { CityEarthGenerator.this.lacks(good); }
    };
    /** The landmarks small or fine enough to need it. None in a world without landmarks. */
    @Override public java.util.List<io.earthplatform.minecraft.cubic.far.Far.Sight> sights() { return landmarks == null ? java.util.List.of() : landmarks.sights(); }
    @Override @Nullable public Landmarks.Stamp landmarks(int x0, int z0, int step) {
        Landmarks.Stamp marks = landmarks == null ? null : landmarks.stamp(x0, z0, step, footings);
        return turbines == null ? marks : turbines.stamp(marks, x0, z0, step, footings);
    }
    /** The landmarks of a column the map's buildings are not drawn in: a coarse one, or any quick stand-in, which can't wait. */
    @Nullable private Landmarks.Stamp distantLandmarks(int level, int x0, int z0, boolean preview) {
        return landmarks == null ? null : landmarks.distant(x0, z0, 1 << level, preview ? null : footings, new Landmarks.Ground() {
            @Override public int land(int x, int z) { return drawn(level, x, z, preview); }
            @Override public long mark() { return lackMark(); }
            @Override public boolean lacked(long mark) { return lackedSince(mark) != null; }
        });
    }
    /** The bare ground of a far level, without what the horizon raises on it: the column's own where it has it. */
    private int drawn(int level, int x, int z, boolean preview) {
        FarJob job = farJob.get();
        int[] own = job == null || job.preview != preview || job.level != level ? null : job.ground != null ? job.ground : job.naturalGround;
        int index = own == null ? -1 : job.sampleIndex(x, z);
        if (index >= 0) return own[index];
        int[] out = new int[2];
        if (job != null) job.depth++;
        try {
            if (preview) previewGround(level, x, z, out);
            else farGround(level, x, z, out);
        } finally { if (job != null) job.depth--; }
        return out[0];
    }
    @Override public int drawnLand(int x, int z, int step) {
        return step == 1 ? land(x, z) : drawn(Integer.numberOfTrailingZeros(step), x, z, false);
    }

    @Override public boolean detailedCities() { return detailed; }
    @Override public boolean horizonCities() { return style.atLeast(Style.HORIZON_V3); }
    @Override public boolean streetCities() { return style.atLeast(Style.STREETS_V4); }
    @Override public CityBridges bridges() { return bridges; }
    @Override public CityStreets streets() { return streets; }
    private void shedStreets() { if (streets != null) streets.shed(); }
    @Override public String country(int x, int z) {
        var p = grid().tryBlockCentre(x, z);
        return p == null ? "" : CityRegions.at(p.latitude(), p.longitude());
    }
    @Override public BlockState[] cover(int x, int z) {
        int slope = Math.abs(surfaceY(x + 1, z) - surfaceY(x - 1, z)) + Math.abs(surfaceY(x, z + 1) - surfaceY(x, z - 1));
        int y = surfaceY(x, z), water = waterY(x, z);
        // A plan is made by whoever asks for it first: its ground must not depend on, or touch, what that thread is making.
        FieldRules fields = rules();
        Surface natural = fields == null ? super.surface(x, z, y, water, slope)
                : fields.probing(() -> super.surface(x, z, y, water, slope));
        return new BlockState[] {natural.top(), natural.under()};
    }
    @Override public CitySource.Features surroundings(int x0, int z0, int width) {
        if (!detailed) return null;
        // Fixed shoreline evidence windows are shared by nearby chunks and their far levels.
        if (width != 512) return source.query(x0, z0, width);
        int laid = housesLaid();
        long key = town(x0, z0, laid);
        var context = shoreContext.get(key);
        if (context != null) {
            housesKept(laid, x0, z0, width);
            return context;
        }
        var made = source.query(x0, z0, width, true);
        var raced = shoreContext.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }
    @Override @Nullable public Executor roomWorkers() {
        MinecraftServer current = server;
        return current != null && current.isSameThread() ? net.minecraft.Util.ioPool() : null;
    }
    // Rooms are planned on workers, so this check is only for a caller that asks directly.
    @Override public CitySource.Features nearby(int x0, int z0, int width) {
        MinecraftServer current = server;
        if (current != null && current.isSameThread())
            throw new MissingTerrainException("Awaiting the surroundings of a building at " + x0 + ", " + z0);
        return source.query(x0, z0, width);
    }
    @Override public List<CitySource.Building> nearbyBuildings(int x0, int z0, int width) {
        MinecraftServer current = server;
        return current != null && current.isSameThread() ? nearby(x0, z0, width).buildings() : source.buildings(x0, z0, width);
    }
    @Override public CityBuilding building(CitySource.Building feature, long seed) { return building(feature); }
    @Override public int surveyedHeight(CitySource.Building feature) { return detailed ? CityHeights.height(feature, grid()) : 0; }

    @Override public boolean warmCoast(int x, int z) {
        if (!detailed || cityClimate == null) return false;
        int cx = (x & ~127) + 64, cz = (z & ~127) + 64;
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        Boolean cached = warmCoasts.get(key);
        if (cached != null) return cached;
        boolean warm = false;
        var point = grid().tryBlockCentre(cx, cz);
        if (point != null && Math.abs(point.latitude()) <= 35) {
            int y;
            if (horizonCities()) {
                int[] ground = new int[2];
                farGround(3, cx, cz, ground);
                y = ground[0];
            } else y = surfaceY(cx, cz);
            if (y >= SEA - 2 && y <= SEA + 30) {
                var climate = cityClimate.at(point.latitude(), point.longitude(), Math.max(0, y - SEA));
                if (climate != null && climate.meanTemperature() >= 20 && climate.precipitation() >= 800) {
                    ClimateZone zone = ClimateZone.of(climate.koppen(), climate.meanTemperature(), climate.warmestQuarter());
                    if (zone == ClimateZone.RAINFOREST || zone == ClimateZone.TROPICAL_DRY || zone == ClimateZone.SUBTROPICAL) {
                        int[] water=new int[2];
                        warm = coastalWater(cx,cz,(wx,wz) -> {
                            farGround(3,wx,wz,water);
                            return water[1];
                        });
                    }
                }
            }
        }
        warmCoasts.put(key, warm);
        return warm;
    }

    /** Under 350 mm a year, or without a climate map the ecoregions of deserts and of the rivers that run through them. */
    @Override public boolean dry(int x, int z) {
        var point = grid().tryBlockCentre(x, z);
        if (point == null) return false;
        double rain = Double.NaN;
        if (cityClimate != null && quick()) {
            // A stand-in has only every so many rows of the climate at hand, and must not wait for others.
            var near = cityClimate.coarse(point.latitude(), point.longitude(), 0);
            if (near != null) rain = near.precipitation();
        } else if (cityClimate != null) rain = cityClimate.precipitation(point.latitude(), point.longitude());
        if (!Double.isNaN(rain)) return rain < DRY_RAIN;
        Ecoregions map = Ecoregions.get();
        int biome = map == null ? Ecoregions.NONE : map.biome(map.ecoregion(point.latitude(), point.longitude()));
        return biome == Ecoregions.DESERT || biome == Ecoregions.FLOODED_GRASSLAND;
    }

    @Override protected boolean dryTown(int x, int z) { return dry(x, z); }
    @Override public List<double[]> tracks(int x0, int z0, int width) { return source.tracks(x0, z0, width); }
    @Override public boolean inBuiltUp(int x, int z, int step) { return townGround(x, z, step); }
    @Override public io.earthplatform.geography.globe.CityWaterfront mapped(int x0, int z0, int width) { return source.query(x0, z0, width, true).waterfront(); }

    /** By the climate zone at the height of the ground, so the high cities of the tropics have no jungle and the far north no oaks. */
    @Override public CityPlots.Wood wood(int x, int z) {
        var point = grid().tryBlockCentre(x, z);
        if (point == null) return CityPlots.Wood.OAK;
        int[] ground = new int[2];
        farGround(3, x, z, ground);
        var climate = cityClimate == null ? null : cityClimate.at(point.latitude(), point.longitude(), Math.max(0, ground[0] - SEA));
        if (climate == null) return dry(x, z) ? CityPlots.Wood.ACACIA : Math.abs(point.latitude()) > 57 ? CityPlots.Wood.BIRCH : CityPlots.Wood.OAK;
        return wood(ClimateZone.of(climate.koppen(), climate.meanTemperature(), climate.warmestQuarter()));
    }

    static CityPlots.Wood wood(ClimateZone zone) {
        return switch (zone) {
            case RAINFOREST, TROPICAL_DRY -> CityPlots.Wood.JUNGLE;
            case HOT_DESERT, COLD_DESERT, HOT_STEPPE -> CityPlots.Wood.ACACIA;
            case SUBPOLAR_OCEANIC, SUBARCTIC -> CityPlots.Wood.BIRCH;
            case TUNDRA, ICE -> CityPlots.Wood.NONE;
            case COLD_STEPPE, MEDITERRANEAN, SUBTROPICAL, OCEANIC, CONTINENTAL -> CityPlots.Wood.OAK;
        };
    }

    /** What trees cover of a square of 64 blocks round a place, from the land cover map. */
    @Override public double leafy(int x, int z) {
        if (cityCover == null) return .3;
        double[] share = {.3};
        return unlessCoverRefused(() -> {
            share[0] = trees(x, z);
            return true;
        }) == null ? Double.NaN : share[0];
    }

    private double trees(int x, int z) {
        int trees = 0, known = 0;
        for (int j = -28; j < 32; j += 8) for (int i = -28; i < 32; i += 8) {
            var point = grid().tryBlockCentre(x + i, z + j);
            int code = point == null ? WorldCoverSource.NO_DATA : cityCover.certainCode(point.latitude(), point.longitude(), 0);
            if (code == WorldCoverSource.NO_DATA) continue;
            known++;
            if (code == WorldCoverSource.TREE_COVER) trees++;
        }
        return known == 0 ? .3 : trees / (double) known;
    }

    /** Sparse sea-level probes reach the inland side of a coastal downtown, at most 1.28 km. */
    static boolean coastalWater(int x,int z,IntBinaryOperator water) {
        for (int d : new int[]{64,128,256,512,768,1024,1280})
            if (water.applyAsInt(x+d,z) == SEA || water.applyAsInt(x-d,z) == SEA
                    || water.applyAsInt(x,z+d) == SEA || water.applyAsInt(x,z-d) == SEA) return true;
        for (int dx : new int[]{-768,768}) for (int dz : new int[]{-768,768})
            if (water.applyAsInt(x+dx,z+dz) == SEA) return true;
        return false;
    }

    @Override public boolean builtUp(int x,int z) {
        if (!detailed || cityCover == null) return false;
        long key=((long)x << 32) ^ (z & 0xffffffffL);
        Boolean cached=urbanMarkers.get(key);
        if (cached != null) return cached;
        var point=grid().tryBlockCentre(x,z);
        boolean built=point != null && cityCover.code(point.latitude(),point.longitude(),3) == WorldCoverSource.BUILT_UP;
        urbanMarkers.put(key,built);
        return built;
    }

    @Override public boolean harbours() { return shoreV2(); }
    @Override public boolean bare(int x,int z) { return cover(x,z,1) == WorldCoverSource.BARE && strand(x >> 4,z >> 4); }

    @Override public boolean walled(int x,int z) { return landmarks != null && landmarks.grounds(x,z); }

    @Override public boolean mayHaveBare(int x0,int z0,int width) {
        for (int j=z0 >> 4; j<=z0+width >> 4; j++) for (int i=x0 >> 4; i<=x0+width >> 4; i++) if (strand(i,j)) return true;
        return false;
    }

    /** Whether bare ground round a square of 16 blocks is as wide as a beach's: a pixel or two on a quay are a yard or a roof. */
    private boolean strand(int i,int j) {
        long key=((long)i << 32) ^ (j & 0xffffffffL);
        Boolean cached=strands.get(key);
        if (cached != null) return cached;
        freshCover();
        int bare=0;
        boolean known=true;
        for (int dz=-24; dz<=24; dz+=8) for (int dx=-24; dx<=24; dx+=8) {
            int x=(i << 4)+8+dx, z=(j << 4)+8+dz, code=cover(x,z,1);
            if (code == WorldCoverSource.BARE) bare++;
            // Refused land cover reads as none, which is no answer to keep.
            if (code == WorldCoverSource.NO_DATA && known) known=coverKnown(x,z);
        }
        if (known) strands.put(key,bare >= 10);
        return bare >= 10;
    }

    @Override public CityShore.Town town(int x,int z,CitySource.Features central) {
        int laid=housesLaid();
        long key=town(x,z,laid);
        var cached=towns.get(key);
        if (cached != null) {
            housesKept(laid,x-192,z-192,512);
            return cached;
        }
        var made=new CityShore.Town(x,z,central);
        var raced=towns.putIfAbsent(key,made);
        return raced == null ? made : raced;
    }

    CityShore.WaterEvidence shoreEvidence(int x,int z,CitySource.Features central) {
        int laid=housesLaid();
        long key=town(x,z,laid);
        var cached=shoreEvidence.get(key);
        if (cached != null) {
            // Up to nine windows, like the one in the middle.
            housesKept(laid,x-704,z-704,1536);
            return cached;
        }
        var made=new CityShore.WaterEvidence(this,x,z,central);
        var raced=shoreEvidence.putIfAbsent(key,made);
        return raced == null ? made : raced;
    }

    /** Only shoreline sampling uses the matching far level. Building/road/bridge grades retain
     * the generator's original full-precision Terrain, with no thread-local mode changes.
     */
    CityPlan.Terrain shoreTerrain(int step) {
        return step == 1 ? this : new ShoreTerrain(Integer.numberOfTrailingZeros(step));
    }
    private final class ShoreTerrain implements CityPlan.Terrain, CityShore.Urban {
        final int level;
        final FarJob job;
        Map<Long,int[]> misses;
        ShoreTerrain(int level) {
            this.level=level;
            FarJob current = horizonCities() ? farJob.get() : null;
            job = current != null && !current.preview && current.level == level && current.ground != null
                    ? current : null;
        }
        private int sample(int x,int z,int part) {
            int index = job == null ? -1 : job.sampleIndex(x,z);
            if (index >= 0) return part == 0 ? job.ground[index] : job.water[index];
            if (misses == null) misses = new HashMap<>();
            long key=((long)x << 32) ^ (z & 0xffffffffL);
            int[] pair = misses.computeIfAbsent(key,k -> {
                int[] height=new int[2];
                farGround(level,x,z,height);
                return height;
            });
            return pair[part];
        }
        @Override public int land(int x,int z) { return sample(x,z,0); }
        @Override public int water(int x,int z) { return sample(x,z,1); }
        @Override public double latitude(int x,int z) { return CityEarthGenerator.this.latitude(x,z); }
        @Override public double scale(int x,int z) { return CityEarthGenerator.this.scale(x,z); }
        @Override public boolean detailedCities() { return detailed; }
        @Override public CityStreets streets() { return streets; }
        @Override public boolean horizonCities() { return CityEarthGenerator.this.horizonCities(); }
        @Override public boolean streetCities() { return CityEarthGenerator.this.streetCities(); }
        @Override public boolean warmCoast(int x,int z) { return CityEarthGenerator.this.warmCoast(x,z); }
        @Override public boolean builtUp(int x,int z) { return CityEarthGenerator.this.builtUp(x,z); }
        @Override public boolean harbours() { return shoreV2(); }
        @Override public boolean harbour(int x,int z) { return CityEarthGenerator.this.harbour(x,z); }
        @Override public boolean bare(int x,int z) { return CityEarthGenerator.this.bare(x,z); }
        @Override public boolean walled(int x,int z) { return CityEarthGenerator.this.walled(x,z); }
        @Override public boolean mayHaveBare(int x0,int z0,int width) { return CityEarthGenerator.this.mayHaveBare(x0,z0,width); }
        @Override public boolean townPaved(int x,int z,int step) { return CityEarthGenerator.this.townPaved(x,z,step); }
        @Override public List<double[]> tracks(int x0,int z0,int width) { return CityEarthGenerator.this.tracks(x0,z0,width); }
        @Override public boolean inBuiltUp(int x,int z,int step) { return CityEarthGenerator.this.inBuiltUp(x,z,step); }
        @Override public boolean dry(int x,int z) { return CityEarthGenerator.this.dry(x,z); }
        @Override public CityShore.Town town(int x,int z,CitySource.Features central) {
            return CityEarthGenerator.this.town(x,z,central);
        }
        @Override public boolean wildTurf(int x,int z,int y) { return CityEarthGenerator.this.wildTurf(x,z,y); }
        @Override public CitySource.Features surroundings(int x,int z,int width) {
            return CityEarthGenerator.this.surroundings(x,z,width);
        }
    }

    @Override public int land(int x, int z) { return surfaceY(x, z); }
    @Override public int water(int x, int z) { return waterY(x, z); }
    @Override public int[] groundAndWater(int x, int z) {
        int[] out = new int[2];
        farGround(0, x, z, out);
        return out;
    }
    @Override public double latitude(int x, int z) {
        var p = grid().tryBlockCentre(x, z);
        return p == null ? 0 : p.latitude();
    }
    @Override public double scale(int x, int z) { return grid().groundMetresPerBlock(x, z); }
    @Override public boolean pathless(int x, int z, int step) { return snowedUnder(x, z, step); }
    @Override public BlockState ledge(int x, int z, int step) { return super.ledge(x, z, step); }
    @Override public boolean wildTurf(int x, int z, int y) { return super.wildTurf(x, z, y); }

    @Override public int realm(int x, int z) {
        var p = grid().tryBlockCentre(x, z);
        Ecoregions regions = Ecoregions.get();
        if (p == null || regions == null) return Ecoregions.NO_REALM;
        return regions.realm(regions.ecoregion(p.latitude(), p.longitude()));
    }

    /** Off only in tests that compare streets-v4 with horizon-v3 but for one thing. */
    boolean regionalRoofs = true;

    @Override public CityRoofKit roofs(int x, int z) {
        CityPlan.Looks looks = looks(x, z);
        return looks == null ? null : looks.roofs();
    }

    /** Not null only in tests, which want the town houses of a place that is not on their map. */
    @Nullable CityFront.Kit onlyFronts;

    @Override public CityPlan.Looks looks(int x, int z) {
        var p = regionalRoofs && streetCities() ? grid().tryBlockCentre(x, z) : null;
        if (p == null) return null;
        String country = CityRegions.at(p.latitude(), p.longitude());
        CityRoofKit roofs = CityRoofKit.of(country, p.latitude(), () -> realm(x, z), () -> dry(x, z));
        return new CityPlan.Looks(roofs, onlyFronts != null ? onlyFronts : CityFront.kit(country, p.latitude(), roofs), country);
    }

    /** By square of {@link CityGrain#DISTRICT} blocks. {@link #CUT} where the map ends or jumps within it. */
    private final HydroCache<CityGrain.District> farDistricts = new HydroCache<>(4096);
    private static final CityGrain.District CUT = new CityGrain.District(null, false, false, false, false);

    @Override public CityGrain.District district(int x, int z) {
        if (!regionalRoofs || !streetCities()) return null;
        int mx = CityGrain.District.middle(x), mz = CityGrain.District.middle(z);
        long key = (long) mx << 32 | mz & 0xffffffffL;
        CityGrain.District known = farDistricts.get(key);
        // A stand-in has only a rough idea of the rain, and nothing is kept of that.
        boolean guessed = quick() && cityClimate != null;
        if (known == null) {
            known = inOnePiece(grid(), mx, mz, CityGrain.DISTRICT / 2) ? CityGrain.District.at(this, mx, mz, true, guessed) : CUT;
            if (known == CUT || !guessed) farDistricts.put(key, known);
        }
        return known != CUT ? known : CityGrain.District.at(this, x, z, false, guessed);
    }

    /** Whether the map goes on without an edge or a cut from the middle of a square to its corners. */
    static boolean inOnePiece(io.earthplatform.geography.globe.GlobeProjection grid, int x, int z, int reach) {
        var middle = grid.tryGeographic(x, z);
        if (middle == null) return false;
        double most = 2 * Math.sqrt(2) * reach * grid.groundMetresPerBlock(x, z);
        for (int i = 0; i < 4; i++) {
            var corner = grid.tryGeographic(x + (i % 2 * 2 - 1) * reach, z + (i / 2 * 2 - 1) * reach);
            if (corner == null || apart(middle, corner) > most) return false;
        }
        return true;
    }

    /** Metres between two places, straight through the ground, which is as good for short ways. */
    private static double apart(io.earthplatform.geography.GeoPoint a, io.earthplatform.geography.GeoPoint b) {
        double north = Math.toRadians(a.latitude()), other = Math.toRadians(b.latitude()), up = Math.sin(north) - Math.sin(other),
                round = Math.toRadians(a.longitude() - b.longitude()), across = Math.cos(north) * Math.cos(other) * (2 - 2 * Math.cos(round)), out = Math.cos(north) - Math.cos(other);
        return 6_371_000 * Math.sqrt(up * up + out * out + across);
    }

    /** A fixed neighbourhood around the lot, independent of the camera, zoom and request order. */
    @Override public int typicalHeight(int x, int z) {
        int west = x & ~127, north = z & ~127;
        int laid = housesLaid();
        long key = town(west, north, laid);
        Integer cached = districts.get(key);
        if (cached != null) {
            housesKept(laid, west, north, 128);
            return cached;
        }
        var neighbours = source.query(west, north, 128).buildings();
        int[] measured = neighbours.stream().filter(b -> b.base() == 0 && b.height() > 5)
                .mapToInt(CitySource.Building::height).sorted().toArray();
        int median = measured.length >= 5 ? measured[measured.length / 2] : neighbours.size() >= 45 ? 11 : 0;
        districts.put(key, median);
        return median;
    }

    private CityBuilding building(CitySource.Building feature) {
        long key = town(feature.id(), housesLaid());
        CityBuilding old = buildings.get(key);
        if (old != null) return old;
        CityBuilding made = new CityBuilding(feature, seed, this);
        CityBuilding other = buildings.putIfAbsent(key, made);
        return other == null ? made : other;
    }

    @Override public List<CitySource.Building> parts(CitySource.Building mapped) {
        if (!detailed || mapped.base() != 0 || mapped.height() < CityMassing.MIN_HEIGHT) return List.of();
        long key = town(mapped.id(), housesLaid());
        List<CitySource.Building> parts = massings.get(key);
        if (parts != null) return parts;
        parts = CityHeights.parts(mapped, grid());
        List<CitySource.Building> raced = massings.putIfAbsent(key, parts);
        return raced == null ? parts : raced;
    }

    private CitySource.Features refine(CitySource.Features features) {
        if (!detailed || features.buildings().isEmpty()) return features;
        List<CitySource.Building> raw = features.buildings();
        List<CitySource.Building> expanded = null;
        for (int i = 0; i < raw.size(); i++) {
            CitySource.Building f = raw.get(i);
            List<CitySource.Building> parts = parts(f);
            if (!parts.isEmpty()) {
                if (expanded == null) {
                    expanded = new ArrayList<>(raw.size() + parts.size());
                    for (int j = 0; j < i; j++) expanded.add(raw.get(j));
                }
                expanded.addAll(parts);
            } else if (expanded != null) {
                expanded.add(f);
            }
        }
        return expanded == null ? features : new CitySource.Features(expanded, features.roads(), features.waterfront());
    }

    private CitySource.Features features(int x, int z, int width) {
        return detailed ? refine(source.query(x, z, width, true)) : source.query(x, z, width);
    }

    private CityPlan make(int cx, int cz, int level) {
        int step = 1 << level, width = 16 * step, x = cx*width, z = cz*width;
        if (level == 0 && streetCities()) return CityPlan.build(ground(cx, cz), this, this::building);
        return town(laid -> CityPlan.build(x, z, step, this, features(x, z, width), this::building), x, z, width);
    }

    private CityPlan.Ground ground(int cx, int cz) {
        return town(laid -> {
            long key = town(cx, cz, laid);
            Shared<CityPlan.Ground> cached = grounds.get(key);
            if (usable(cached)) return cached.value();
            long mark = lackMark();
            CityPlan.Ground made = CityPlan.ground(cx * 16, cz * 16, this, features(cx * 16, cz * 16, 16));
            grounds.put(key, new Shared<>(made, testsSince(mark)));
            return made;
        }, cx * 16, cz * 16, 16);
    }
    @Override public RoomPlans roomPlans() { return roomPlans; }
    /** Nobody walks through a landmark, or the tower of a turbine, so no way in leads there. */
    @Override public int footing(int x, int z) {
        return landmarks != null && landmarks.fills(x, z, footings) || turbines != null && turbines.stands(x, z, footings) ? CityPlan.NO_FOOTING : ground(x >> 4, z >> 4).footing(this, x, z);
    }
    @Override public boolean carriageway(int x, int z) { return ground(x >> 4, z >> 4).carriageway(x, z); }
    @Override public int standingWater(int x, int z) { return Math.max(water(x, z), ground(x >> 4, z >> 4).mappedWater(x, z)); }
    @Override public boolean cleared(int x, int z, int roof) {
        return CityPlan.Terrain.super.cleared(x, z, roof) || bridged(x >> 4, z >> 4) && ground(x >> 4, z >> 4).spanned(this, x, z, roof);
    }
    private boolean bridged(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        Boolean known = bridged.get(key);
        if (known == null) {
            CitySource.Features features = features(cx * 16, cz * 16, 16);
            known = CityBridges.candidate(features) || features.roads().stream().anyMatch(CitySource.Road::bridge);
            bridged.putIfAbsent(key, known);
        }
        return known;
    }

    /** A plan made before, or null. Who uses one that lacks data lacks the same. */
    @Nullable private CityPlan planned(long key) {
        CityPlan known = plans.get(key);
        if (known != null || streets == null) return known;
        Shared<CityPlan> lacking = lackingPlans.get(key);
        return usable(lacking) ? lacking.value() : null;
    }

    /** A chunk's plan if it was made before, with the houses there are now, or null. */
    @Nullable private CityPlan known(int cx, int cz) { return planned(town(cx, cz, housesLaid())); }

    private CityPlan plan(int cx, int cz) { return town(laid -> plan(cx, cz, laid), cx * 16, cz * 16, 16); }
    private CityPlan plan(int cx, int cz, int laid) {
        long key = town(cx, cz, laid);
        CityPlan cached = planned(key);
        if (cached != null) return cached;
        MinecraftServer current = server;
        if (current != null && current.isSameThread()) {
            String why = "Awaiting city plan at " + cx + ", " + cz;
            // Who is told to ask again must find somebody at work on it.
            if (!askedFor(cx, cz)) throw new MissingTerrainException(why);
            throw AskedLater.lacking(failedPlans.get(key), why);
        }
        Shared<CityPlan> plan = RotatingCache.singleFlight(loading, key, () -> {
            long mark = lackMark();
            CityPlan again = planned(key);
            if (again != null) return new Shared<>(again, streets == null ? null : testsSince(mark));
            CityPlan made = make(cx, cz, 0);
            List<java.util.function.BooleanSupplier> lacked = streets == null ? null : testsSince(mark);
            Shared<CityPlan> shared = new Shared<>(made, lacked);
            if (lacked != null) lackingPlans.put(key, shared);
            else plans.put(key, made);
            return shared;
        });
        // Those who waited for another thread lack what it did, even if that has come by now.
        lacksOf(plan);
        return plan.value();
    }

    // With no canopy data the base generator can also draw individual giant trees at
    // 16-block resolution. Those trees sample near surfaces, so keep them in the fine rings.
    @Override protected boolean farGiants(int x, int z, int voxel) {
        return voxel <= (1 << LAST_CITY_LEVEL) && super.farGiants(x, z, voxel);
    }

    // Suppressing the root avoids leaving fragments of the canopy hanging outside a
    // stamped lot. The near surface is also used to choose individual trees at fine LODs.
    // Preview and coarse canopy sampling use farSurface, which never enters this method.
    @Override protected Surface placementSurface(int x, int z, int y, int water, int slope) {
        Surface s = super.placementSurface(x, z, y, water, slope);
        boolean tick = onTick(), making = tick && hurry.making;
        // The cube is kept, so it waits for the plan, as a worker's does. With it comes where the landmarks here stand.
        if (making && (s.trees() > 0 || landmarks != null && overgrown(s) && landmarks.nearOpen(x, z, 1))) plan(x >> 4, z >> 4);
        if (landmarks != null && (s.grass() > 0 || s.flowers() > 0 || s.trees() > 0) && landmarks.grounds(x, z)) s = mown(s);
        // Before all that asks which thread this is: whoever keeps the answer keeps it for all of them.
        if (landmarks != null && overgrown(s) && landmarks.open(x, z, footings)) return bare(s);
        if (s.trees() == 0) return s;
        // A synchronous column probe must never wait for map downloads.
        if (tick && !making && known(x >> 4, z >> 4) == null) {
            hurry.tick = Thread.currentThread().threadId();
            lacks(hurry);
            return s;
        }
        CityPlan.Cell cell = placementCell(x, z);
        if (cell == null || cell.keepsVegetation()) return s;
        return new Surface(s.biome(), s.top(), s.under(), 0, 0, 0, 0, 0, false);
    }

    /** Wild pumpkins are no part of a mown lawn. */
    @Override protected boolean pumpkins(int x, int z) { return super.pumpkins(x, z) && (landmarks == null || !landmarks.grounds(x, z)); }

    /** So many of a thousand rolls past those of the flowers give mushrooms, at most, where there are trees enough for shade. */
    private static final int MUSHROOMS = 60;
    /** The same ground with short turf, and its trees on it, but no mushrooms under them. */
    private static Surface mown(Surface s) {
        return new Surface(s.biome(), s.top(), s.under(), s.trees(), s.spruce(), s.birch(), 0, -MUSHROOMS, s.ferns(), s.broadleaf(), s.scrub(), s.stand());
    }

    /** Bamboo grows by its biome alone, also where no tree does. */
    private static boolean bamboo(Surface s) { return s.biome().is(net.minecraft.world.level.biome.Biomes.BAMBOO_JUNGLE); }
    private static boolean overgrown(Surface s) { return s.trees() > 0 || bamboo(s); }
    /** The same ground without its trees, and without bamboo, which is a plant of its biome and not a tree. */
    Surface bare(Surface s) {
        boolean bamboo = bamboo(s);
        return new Surface(bamboo ? lawn : s.biome(), bamboo && s.top().is(net.minecraft.world.level.block.Blocks.PODZOL) ? net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState() : s.top(), s.under(), 0, s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(), s.broadleaf(), s.scrub());
    }

    /**
     * The clearing round a landmark, at every level as {@link #placementSurface} has it. Forests are leaves on the ground from 8 m
     * voxels on, and in every quick stand-in. Finer voxels draw the trees themselves, by where these root, but show the same ground.
     */
    private Surface cleared(FarJob job, int x, int z, Surface s) {
        if (!job.clearings || !overgrown(s)) return s;
        boolean open = job.landmarks != null ? job.landmarks.open(x, z) : job.horizon == null && landmarks.open(x, z, footings);
        return open ? bare(s) : s;
    }

    private CityPlan.Cell placementCell(int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        return town(laid -> placementCell(x, z, cx, cz, laid), cx * 16, cz * 16, 16);
    }
    private CityPlan.Cell placementCell(int x, int z, int cx, int cz, int laid) {
        long key = town(cx, cz, laid);
        CityPlan cached = planned(key);
        FarJob job = cached != null || !horizonCities() ? null : farJob.get();
        if (cached == null && (job == null || !job.treeCandidates())) cached = plan(cx, cz, laid);
        if (cached != null) return cached.cells[(z & 15)*16 + (x & 15)];
        job.depth++;
        try {
            CityPlan.PlacementInput input = job.treeInput;
            // Trees visits one chunk's roots together. Keep its large shore context only until
            // the next chunk, and publish it only after every required probe has succeeded.
            job.treeInput = null;
            if (job.treeFeatures == null) job.treeFeatures = new HashMap<>();
            // A job can try several roots in one chunk. Share only the complete refined input,
            // never the temporary single-cell layout with lighting, landing or zoom requests.
            CitySource.Features features = job.treeFeatures.computeIfAbsent(key,
                    k -> features(cx*16, cz*16, 16));
            if (input == null || !input.covers(x, z, features)) input = new CityPlan.PlacementInput(x, z, features);
            CityPlan.Cell cell = CityPlan.placementCell(x, z, this, input, this::building);
            job.treeInput = input;
            return cell;
        } finally { job.depth--; }
    }

    @Override public boolean allowsLanding(int x, int z) {
        MinecraftServer current = server;
        if (current != null && current.isSameThread()) return landingIfReady(x, z, net.minecraft.Util.ioPool());
        return open(plan(x >> 4, z >> 4), x, z);
    }

    // A saved cube can load without running generation. Ask a worker to recover its plan
    // once, then let the normal arrival retry check it. Never read map files on a tick.
    boolean landingIfReady(int x, int z, Executor workers) {
        int cx = x >> 4, cz = z >> 4;
        long key = town(cx, cz, housesLaid());
        CityPlan ready = planned(key);
        if (ready != null) return open(ready, x, z);
        request(requested, MAX_LANDINGS, cx, cz, workers);
        throw new MissingTerrainException("Awaiting city landing plan at " + cx + ", " + cz);
    }

    /** For a cube of the server thread: whether a worker makes a chunk's plan now. None is asked for a while after one failed. */
    private boolean askedFor(int cx, int cz) {
        return !AskedLater.failedLately(failedPlans.get(town(cx, cz, housesLaid())))
                && request(awaited, MAX_AWAITED, cx, cz, net.minecraft.Util.ioPool());
    }

    /** Has a worker make a chunk's plan, unless one does or {@code most} are asked for: the next ask gets its turn then. Whether one does now. */
    private boolean request(Set<Long> asked, int most, int cx, int cz, Executor workers) {
        long key = town(cx, cz, housesLaid());
        if (loading.containsKey(key) || requested.contains(key) || awaited.contains(key)) return true;
        if (asked.size() >= most || !asked.add(key)) return false;
        try {
            workers.execute(() -> {
                try { plan(cx, cz); }
                catch (MissingTerrainException pending) { failedPlans.put(key, System.nanoTime()); /* A later tick can retry. */ }
                catch (RuntimeException bug) { failedPlans.put(key, System.nanoTime()); throw bug; }
                finally { asked.remove(key); }
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException closing) {
            asked.remove(key);
            failedPlans.put(key, System.nanoTime());
            return false;
        }
    }

    private static boolean open(CityPlan plan, int x, int z) {
        CityPlan.Cell c = plan.cells[(z & 15)*16 + (x & 15)];
        return c == null || c.open();
    }

    // No crops on roads or under buildings: the city is stamped over the ground after the fields are planted.
    @Override protected boolean fieldsOpen(int x, int z) {
        CityPlan.Cell cell = plan(x >> 4, z >> 4).cells[(z & 15)*16 + (x & 15)];
        return cell == null || cell.keepsVegetation();
    }

    @Override protected int extraColumnTop(int cx, int cz) { return plan(cx, cz).highest; }

    // A ray can cross hundreds of kilometres. Use only buildings we have already planned
    // along it. The zoom target itself still gets exact heights and generated blocks.
    @Override public int zoomRayTopY(int x, int z) {
        CityPlan layout = planned(town(x >> 4, z >> 4, housesLaid()));
        if (layout == null) return UNKNOWN_Y;
        CityPlan.Cell cell = layout.cells[(z & 15)*16 + (x & 15)];
        return cell == null ? UNKNOWN_Y : cell.sky();
    }

    @Override public int skyTopY(int x, int z) {
        var c = plan(x >> 4, z >> 4).cells[(z & 15)*16 + (x & 15)];
        if (c != null) return c.sky();
        MinecraftServer current = server;
        if (current == null || !current.isSameThread()) return surfaceY(x, z);
        int h = surfaceYIfKnown(x, z);
        if (h == UNKNOWN_Y) throw new MissingTerrainException("Ground not ready for city lighting");
        return h;
    }

    @Override public int[] skyTopsColumn(int cx, int cz) {
        CityPlan layout = plan(cx, cz);
        int[] tops = super.skyTopsColumn(cx, cz);
        for (int i = 0; i < 256; i++) if (layout.cells[i] != null) tops[i] = layout.cells[i].sky();
        return tops;
    }

    @Override public LevelChunkSection generateZoom(int cx, int cy, int cz) {
        LevelChunkSection section = super.generateZoom(cx, cy, cz);
        LevelChunkSection stamped = stamp(section, plan(cx, cz), cy, CitySampling.ZOOM, null);
        return stamped == null ? section : stamped;
    }

    @Override public LevelChunkSection generate(int cx, int cy, int cz, List<CompoundTag> blockEntities,
            List<CompoundTag> entities, List<CubeCodec.PendingTick<Block>> blocks, List<CubeCodec.PendingTick<Fluid>> fluids) {
        if (!onTick()) return made(cx, cy, cz, blockEntities, entities, blocks, fluids, false);
        // Trees reach in from the chunks around, and no tree stands on a road there. All nine plans are made side by side.
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++)
            if (known(cx + dx, cz + dz) == null) askedFor(cx + dx, cz + dz);
        boolean before = hurry.making;
        hurry.making = true;
        try { return made(cx, cy, cz, blockEntities, entities, blocks, fluids, true); }
        finally { hurry.making = before; }
    }

    private LevelChunkSection made(int cx, int cy, int cz, List<CompoundTag> blockEntities, List<CompoundTag> entities,
            List<CubeCodec.PendingTick<Block>> blocks, List<CubeCodec.PendingTick<Fluid>> fluids, boolean hurried) {
        // The server thread asks for the plan and its rooms before anything else, as it has to come back if they are not there. A
        // worker makes the ground first, which the plan then need not work out again.
        CityPlan early = hurried ? plan(cx, cz) : null;
        List<CityRooms> rooms = early == null || !streetCities() ? List.of() : early.rooms(cy << 4, (cy << 4) + 15);
        LevelChunkSection section = super.generate(cx, cy, cz, blockEntities, entities, blocks, fluids);
        CityPlan layout = early == null ? plan(cx, cz) : early;
        // Held until the cube is done, so none is dropped halfway.
        if (early == null && streetCities()) rooms = layout.rooms(cy << 4, (cy << 4) + 15);
        IntArrayList furniture = new IntArrayList(0);
        LevelChunkSection stamped = stamp(section, layout, cy, CitySampling.NEAR, furniture);
        if (stamped != null) {
            section = stamped;
            if (!blockEntities.isEmpty()) blockEntities.removeIf(tag -> overwritten(layout, cx, cz,
                    tag.getInt("x"), tag.getInt("y"), tag.getInt("z")));
            if (!entities.isEmpty()) entities.removeIf(tag -> {
                if (tag.contains("TileX", Tag.TAG_ANY_NUMERIC) && tag.contains("TileY", Tag.TAG_ANY_NUMERIC)
                        && tag.contains("TileZ", Tag.TAG_ANY_NUMERIC) && overwritten(layout, cx, cz,
                        tag.getInt("TileX"), tag.getInt("TileY"), tag.getInt("TileZ"))) return true;
                var pos = tag.getList("Pos", Tag.TAG_DOUBLE);
                return pos.size() == 3 && overwritten(layout, cx, cz, (int)Math.floor(pos.getDouble(0)),
                        (int)Math.floor(pos.getDouble(1)), (int)Math.floor(pos.getDouble(2)));
            });
            if (!blocks.isEmpty()) blocks.removeIf(tick -> overwritten(layout, cx, cz, tick.pos()));
            if (!fluids.isEmpty()) fluids.removeIf(tick -> overwritten(layout, cx, cz, tick.pos()));
            // After the filters above, which drop what the city replaced and would take these too.
            if (streetCities()) furnish(section, layout, cx, cy, cz, furniture, blockEntities);
        }
        if (early != null) roomPlans.release(rooms);
        Reference.reachabilityFence(rooms);
        return section;
    }

    /** Adds the data of block entities that rooms placed, each at its own block. {@link #stamp} says where they are. */
    private static void furnish(LevelChunkSection section, CityPlan plan, int cx, int cy, int cz, IntArrayList places, List<CompoundTag> out) {
        for (int k = 0; k < places.size(); k++) {
            int i = places.getInt(k) >> 4, y = places.getInt(k) & 15;
            BlockState state = section.getBlockState(i & 15, y, i >> 4);
            CompoundTag made = plan.cells[i].blockEntity((cy << 4) + y, state);
            CompoundTag tag = made == null ? null
                    : blockEntityTag(state, made, new BlockPos((cx << 4) + (i & 15), (cy << 4) + y, (cz << 4) + (i >> 4)));
            if (tag != null) out.add(tag);
        }
    }

    /**
     * A room's tag at its own block. Without a tag clients have no block entity and draw no bed, chest, sign or banner, so
     * one that is missing its id or meant for another block becomes the bare tag of a new one.
     */
    @Nullable static CompoundTag blockEntityTag(BlockState state, CompoundTag made, BlockPos pos) {
        ResourceLocation id = ResourceLocation.tryParse(made.getString("id"));
        BlockEntityType<?> type = made.contains("id") && id != null ? BuiltInRegistries.BLOCK_ENTITY_TYPE.get(id) : null;
        CompoundTag tag;
        if (type != null && type.isValid(state)) tag = made.copy(); // a plan's own tags are shared between workers
        else {
            BlockEntity fresh = state.getBlock() instanceof EntityBlock block ? block.newBlockEntity(pos, state) : null;
            if (fresh == null) return null;
            tag = new CompoundTag();
            tag.putString("id", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(fresh.getType()).toString());
        }
        tag.putInt("x", pos.getX());
        tag.putInt("y", pos.getY());
        tag.putInt("z", pos.getZ());
        return tag;
    }

    private static boolean overwritten(CityPlan plan, int cx, int cz, BlockPos pos) {
        return overwritten(plan, cx, cz, pos.getX(), pos.getY(), pos.getZ());
    }

    private static boolean overwritten(CityPlan plan, int cx, int cz, int x, int y, int z) {
        if (x >> 4 != cx || z >> 4 != cz) return false;
        CityPlan.Cell c = plan.cells[(z & 15)*16 + (x & 15)];
        return c != null && c.state(y, 1, CitySampling.NEAR) != null;
    }

    /**
     * The section with the city in it, or null if nothing of the city is in there. Notes the places of blocks with a block entity, column by
     * column, if there is a list for them. A furnished cube has dozens of kinds of blocks, and a section that gets them one by one makes room for
     * more kinds again and again, so they are counted first and the section is made at once.
     */
    @Nullable private static LevelChunkSection stamp(LevelChunkSection section, CityPlan plan, int cy, CitySampling purpose, @Nullable IntArrayList entities) {
        int y0 = cy << 4;
        if (plan == CityPlan.EMPTY || y0 > plan.highest + plan.clearance || y0 + 15 < plan.lowest) return null;
        BlockState[] city = null;
        for (int i = 0; i < 256; i++) {
            CityPlan.Cell cell = plan.cells[i];
            if (cell == null) continue;
            for (int y = 0; y < 16; y++) {
                BlockState target = cell.state(y0+y, 1, purpose);
                if (target == null) continue;
                if (city == null) city = new BlockState[4096];
                city[y << 8 | i] = target;
                if (entities != null && target.hasBlockEntity()) entities.add(i << 4 | y);
            }
        }
        return city == null ? null : filled(section, city);
    }

    /** A section with other blocks in place of its own, wherever there are any. Leaves the array full. */
    static LevelChunkSection filled(LevelChunkSection section, BlockState[] blocks) {
        List<BlockState> kinds = new ArrayList<>();
        Reference2IntOpenHashMap<BlockState> numbers = new Reference2IntOpenHashMap<>(64);
        numbers.defaultReturnValue(-1);
        int[] ids = new int[4096];
        BlockState last = null;
        int id = 0;
        for (int i = 0; i < 4096; i++) {
            BlockState state = blocks[i];
            if (state == null) state = blocks[i] = section.getBlockState(i & 15, i >> 8, i >> 4 & 15);
            if (state != last) {
                last = state;
                id = numbers.getInt(state);
                if (id < 0) {
                    numbers.put(state, id = kinds.size());
                    kinds.add(state);
                }
            }
            ids[i] = id;
        }
        var layout = PalettedContainer.Strategy.SECTION_STATES;
        PalettedContainer<BlockState> states;
        if (kinds.size() == 1) states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, last, layout);
        else if (kinds.size() <= 256) {
            int bits = Math.max(4, Mth.ceillog2(kinds.size()));
            states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, layout, layout.getConfiguration(Block.BLOCK_STATE_REGISTRY, bits),
                    new SimpleBitStorage(bits, 4096, ids), kinds);
        } else {
            // More kinds than a list of its own can have.
            states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, last, layout);
            for (int i = 0; i < 4096; i++) states.getAndSetUnchecked(i & 15, i >> 8, i >> 4 & 15, blocks[i]);
        }
        return new LevelChunkSection(states, section.getBiomes());
    }

    /** The terrain has noted what it lacked before the city was drawn on it, which can lack the cover its trees are planted by. */
    private void noteCity(int level, int cx, int cz, long mark, FarColumn out) {
        if (streets != null) out.provisional |= noteLacking(level, cx, cz, mark);
    }

    @Override public void farColumn(int level, int cx, int cz, FarColumn out) {
        if (!horizonCities()) {
            super.farColumn(level, cx, cz, out);
            overlay(level, cx, cz, out);
            return;
        }
        FarJob job = beginFarJob(level, cx, cz, false);
        try {
            long mark = lackMark();
            super.farColumn(level, cx, cz, out);
            job.sampling = false;
            overlay(level, cx, cz, out);
            noteCity(level, cx, cz, mark, out);
            noteHeights(job, level, cx, cz, out);
        } finally { restoreFarJob(job.previous); }
    }

    @Override public void farColumnCompact(int level, int cx, int cz, FarColumn out) {
        if (!horizonCities()) {
            super.farColumnCompact(level, cx, cz, out);
            overlay(level, cx, cz, out);
            return;
        }
        FarJob job = beginFarJob(level, cx, cz, false);
        try {
            long mark = lackMark();
            super.farColumnCompact(level, cx, cz, out);
            job.sampling = false;
            overlay(level, cx, cz, out);
            noteCity(level, cx, cz, mark, out);
            noteHeights(job, level, cx, cz, out);
        } finally { restoreFarJob(job.previous); }
    }

    @Override public void farPreview(int level, int cx, int cz, FarColumn out) {
        if (!horizonCities()) {
            super.farPreview(level, cx, cz, out);
            return;
        }
        FarJob job = beginFarJob(level, cx, cz, true);
        try {
            super.farPreview(level, cx, cz, out);
            job.sampling = false;
            stampDistant(job, cx, cz, out);
            out.provisional |= job.horizon.provisional();
        } finally { restoreFarJob(job.previous); }
    }

    /** The far columns last made without heights that were still to come. Any other waits for none, as for its land cover alone. */
    private final LongLinkedOpenHashSet withoutHeights = new LongLinkedOpenHashSet();
    private static final int MOST_WITHOUT_HEIGHTS = 1 << 17;

    private boolean lackedHeights(int level, int cx, int cz) {
        synchronized (withoutHeights) { return withoutHeights.contains(Far.key(level, cx, cz)); }
    }

    /** Notes whether a finished column had to do without its heights, and has it made again if so. */
    private void noteHeights(FarJob job, int level, int cx, int cz, FarColumn out) {
        if (job.horizon == null) return;
        boolean lacked = job.horizon.provisional();
        long key = Far.key(level, cx, cz);
        synchronized (withoutHeights) {
            if (!lacked) withoutHeights.remove(key);
            else if (withoutHeights.addAndMoveToLast(key) && withoutHeights.size() > MOST_WITHOUT_HEIGHTS) withoutHeights.removeFirstLong();
        }
        out.provisional |= lacked;
    }

    /** The skyline's heights can be missing from a column that was made, besides what the terrain itself guessed. */
    @Override public boolean farDataReady(int level, int x, int z) {
        int width = 16 << level;
        if (infill != null) infill.ask();
        return super.farDataReady(level, x, z) && (level <= LAST_CITY_LEVEL || (!lackedHeights(level, x, z) || heights.ready(level, x, z))
                && (landmarks == null || landmarks.ready(x*width, z*width, 1 << level, footings, net.minecraft.Util.ioPool())));
    }

    private FarJob beginFarJob(int level, int cx, int cz, boolean preview) {
        FarJob job = new FarJob(level, cx, cz, preview, farJob.get());
        farJob.set(job);
        try {
            // Helpers can probe terrain during setup too; those are not the output lattice.
            job.depth++;
            if (preview || level > LAST_CITY_LEVEL) job.horizon = new CityHorizon(this, level, cx, cz, heights);
            if (job.horizon != null && streetCities()) job.horizon.roofs(this, seed);
            if (!preview && job.horizon != null) job.horizon.real();
            job.clearings = landmarks != null && landmarks.nearOpen(job.x0, job.z0, 16*job.step);
            if (job.horizon != null && landmarks != null) {
                // Around the column itself, so the rules that read less for a stand-in have to be told here too.
                if (preview) previewing(level);
                try { job.landmarks = distantLandmarks(level, job.x0, job.z0, preview); }
                finally { if (preview) previewing(0); }
            }
            return job;
        } catch (RuntimeException | Error failure) {
            restoreFarJob(job.previous);
            throw failure;
        } finally { job.depth--; }
    }

    private void restoreFarJob(@Nullable FarJob previous) {
        if (previous == null) farJob.remove();
        else farJob.set(previous);
    }

    /** A job owns only its ordered output lattice. Nested hydrology/surface probes stay bare Earth. */
    private static final class FarJob {
        final int level, step, x0, z0;
        final boolean preview;
        final FarJob previous;
        final int[] ground, water, naturalGround;
        Map<Long, CitySource.Features> treeFeatures;
        CityPlan.PlacementInput treeInput;
        CityHorizon horizon;
        Landmarks.Stamp landmarks;
        /** Whether a landmark can keep some of it free of trees. */
        boolean clearings;
        int depth, groundCursor, surfaceCursor;
        boolean sampling = true;

        FarJob(int level, int cx, int cz, boolean preview, @Nullable FarJob previous) {
            this.level = level;
            this.step = 1 << level;
            this.x0 = cx * 16 * step;
            this.z0 = cz * 16 * step;
            this.preview = preview;
            this.previous = previous;
            boolean mapped = !preview && level >= 1 && level <= LAST_CITY_LEVEL;
            ground = mapped ? new int[324] : null;
            water = mapped ? new int[324] : null;
            naturalGround = preview || level > LAST_CITY_LEVEL ? new int[324] : null;
        }

        boolean ground(int level, int x, int z, boolean preview) {
            return sampling && depth == 0 && this.level == level && this.preview == preview && groundCursor < 324
                    && x == x0 + (groundCursor % 18 - 1) * step + (step >> 1)
                    && z == z0 + (groundCursor / 18 - 1) * step + (step >> 1);
        }
        boolean surface(int level, int x, int z, boolean preview) {
            return sampling && depth == 0 && this.level == level && this.preview == preview
                    && groundCursor == 324 && surfaceCursor < 256
                    && x == x0 + (surfaceCursor % 16) * step + (step >> 1)
                    && z == z0 + (surfaceCursor / 16) * step + (step >> 1);
        }
        int sampleIndex(int x, int z) {
            long dx = (long)x - x0 + step - (step >> 1), dz = (long)z - z0 + step - (step >> 1);
            if (dx < 0 || dz < 0 || dx % step != 0 || dz % step != 0) return -1;
            long col = dx / step, row = dz / step;
            if (col >= 18 || row >= 18) return -1;
            int index = (int)(row * 18 + col);
            return index < groundCursor ? index : -1;
        }
        int surfaceIndex() { return (surfaceCursor / 16 + 1) * 18 + surfaceCursor % 16 + 1; }
        boolean treeCandidates() {
            return sampling && !preview && ground != null && depth == 0
                    && groundCursor == 324 && surfaceCursor == 256;
        }
        int naturalSlope(int index) {
            return (Math.abs(naturalGround[index + 1] - naturalGround[index - 1])
                    + Math.abs(naturalGround[index + 18] - naturalGround[index - 18])) / step;
        }
        /** Whether a landmark takes or clears a cell of the lattice, whose first row and column are its neighbours'. */
        boolean landmark(int index) {
            return landmarks != null && landmarks.clears(index%18 - 1, index/18 - 1);
        }
        void sampled(int x, int z, int[] sample) {
            if (ground != null) {
                ground[groundCursor] = sample[0];
                water[groundCursor] = sample[1];
            }
            if (naturalGround != null) {
                // Match SurfaceGenerator's deep-bed clipping before reconstructing natural slopes.
                int floor = sample[1] == DRY ? Integer.MIN_VALUE : sample[1] - Math.max(16 * step, FarColumn.DEEPEST);
                naturalGround[groundCursor] = Math.max(sample[0], floor);
            }
            groundCursor++;
            // No made-up district in the place of a landmark.
            if (horizon != null && !landmark(groundCursor-1)) horizon.raise(x, z, sample);
        }
    }

    @Override protected void farGround(int level, int x, int z, int[] out) {
        if (!horizonCities()) { super.farGround(level, x, z, out); return; }
        FarJob job = farJob.get();
        boolean lattice = job != null && job.ground(level, x, z, false);
        if (job != null) job.depth++;
        try {
            super.farGround(level, x, z, out);
            if (lattice) job.sampled(x, z, out);
        } finally { if (job != null) job.depth--; }
    }

    @Override protected void previewGround(int level, int x, int z, int[] out) {
        if (!horizonCities()) { super.previewGround(level, x, z, out); return; }
        FarJob job = farJob.get();
        boolean lattice = job != null && job.ground(level, x, z, true);
        if (job != null) job.depth++;
        try {
            super.previewGround(level, x, z, out);
            if (lattice) job.sampled(x, z, out);
        } finally { if (job != null) job.depth--; }
    }

    @Override protected Surface farSurface(int level, int x, int z, int ground, int water, int slope) {
        if (!horizonCities()) return super.farSurface(level, x, z, ground, water, slope);
        FarJob job = farJob.get();
        boolean lattice = job != null && job.surface(level, x, z, false);
        if (job != null) job.depth++;
        try {
            if (lattice && job.naturalGround != null) {
                int index = job.surfaceIndex();
                ground = job.naturalGround[index];
                slope = job.naturalSlope(index);
            }
            Surface original = super.farSurface(level, x, z, ground, water, slope);
            if (!lattice) return original;
            job.surfaceCursor++;
            return cleared(job, x, z, job.horizon == null ? original : job.horizon.surface(x, z, ground, water, slope, original));
        } finally { if (job != null) job.depth--; }
    }

    @Override protected Surface previewSurface(int level, int x, int z, int ground, int water, int slope) {
        if (!horizonCities()) return super.previewSurface(level, x, z, ground, water, slope);
        FarJob job = farJob.get();
        boolean lattice = job != null && job.surface(level, x, z, true);
        if (job != null) job.depth++;
        try {
            if (lattice && job.naturalGround != null) {
                int index = job.surfaceIndex();
                ground = job.naturalGround[index];
                slope = job.naturalSlope(index);
            }
            Surface original = super.previewSurface(level, x, z, ground, water, slope);
            if (!lattice) return original;
            job.surfaceCursor++;
            return cleared(job, x, z, job.horizon.surface(x, z, ground, water, slope, original));
        } finally { if (job != null) job.depth--; }
    }

    // The wire format has a fixed section budget. Like the terrain generator, keep the
    // top when a deep valley and a tall building share a column.
    static void fitRoof(FarColumn out, int level, int top) {
        int bottom = (top >> (level + 4)) - Far.MAX_SECTIONS + 1;
        if (bottom <= out.bottom) return;
        int skip = Math.min(out.sections.size(), bottom - out.bottom);
        out.sections.subList(0, skip).clear();
        out.bottom = bottom;
    }

    /** Mapped geometry is confined to the fine rings; the horizon uses only coarse data. */
    private void overlay(int level, int cx, int cz, FarColumn out) {
        if (level > LAST_CITY_LEVEL) {
            FarJob job = horizonCities() ? farJob.get() : null;
            if (job != null) stampDistant(job, cx, cz, out);
            return;
        }
        overlay(level, level == 0 ? plan(cx, cz) : make(cx, cz, level), out);
    }

    /** Landmarks stand on every horizon they are tall enough for. */
    private void stampDistant(FarJob job, int cx, int cz, FarColumn out) {
        if (job.landmarks == null) return;
        if (job.preview) previewing(job.level);
        try { overlay(job.level, CityPlan.landmarks(job.landmarks, job.x0, job.z0, job.step, (x, z) -> drawn(job.level, x, z, job.preview)), out); }
        finally { if (job.preview) previewing(0); }
        out.provisional |= !job.preview && job.landmarks.guessed;
    }

    private void overlay(int level, CityPlan layout, FarColumn out) {
        if (layout == CityPlan.EMPTY) return;
        if (horizonCities() && level >= 1 && out.packet != null && out.sections.isEmpty()
                && CityFarOverlay.apply(level, layout, out)) return;
        if (out.sections.isEmpty() && out.packet != null) out.sections.addAll(out.packet.materialize(biomeIds));
        // A stale packet would silently replace our sections on the wire.
        out.packet = null;
        overlaySections(level, layout, out, biomeRegistry);
    }

    /** The same on sections, which every column can be. */
    static void overlaySections(int level, CityPlan layout, FarColumn out, Registry<Biome> biomes) {
        IdMap<Holder<Biome>> biomeIds = biomes.asHolderIdMap();
        Holder<Biome> biome = null;
        for (var section : out.sections) if (section != null) { biome = section.getNoiseBiome(0, 0, 0); break; }
        if (biome == null) biome = biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
        fitRoof(out, level, layout.highest);
        int step = 1 << level, base = out.bottom << (level + 4);
        int last = Math.min(Far.MAX_SECTIONS*16-1, (layout.highest + layout.clearance - base) >> level);
        boolean[] changed = new boolean[Far.MAX_SECTIONS];
        for (int i = 0; i < 256; i++) {
            CityPlan.Cell c = layout.cells[i];
            if (c == null) continue;
            int roof = c.top(), high = (roof - base) >> level;
            if (high < 0) continue;
            int skin = c.skin(step);
            // On a corrected bank the original drop describes land. Align newly flooded
            // voxels with the surrounding water, even under a dock or elevated roadway.
            int water = c.mappedWater();
            if (water != Integer.MIN_VALUE) {
                out.drops[i] = (short) Math.round((step - Math.floorMod(water, step) - Far.WATER_SURFACE) * Far.DROP_UNIT);
            } else if (!c.overWater() && skin != Integer.MIN_VALUE) {
                out.drops[i] = (short) ((step - 1 - Math.floorMod(skin, step)) * Far.DROP_UNIT);
            }
            for (int row = Math.max(0, (layout.lowest-base) >> level); row <= Math.min(last, high + (layout.clearance >> level)); row++) {
                int y = c.sampled(base + row*step, step);
                BlockState state = c.state(y, step, CitySampling.FAR);
                if (state == null) continue;
                int sy = row >> 4;
                LevelChunkSection section = sy < out.sections.size() ? out.sections.get(sy) : null;
                if (section == null) {
                    if (state.isAir()) continue;
                    while (out.sections.size() <= sy) out.sections.add(null);
                    section = new LevelChunkSection(
                            new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                            new PalettedContainer<>(biomeIds, biome, PalettedContainer.Strategy.SECTION_BIOMES));
                    out.sections.set(sy, section);
                }
                section.setBlockState(i & 15, row & 15, i >> 4, state, false);
                changed[sy] = true;
            }
        }
        for (int i = 0; i < changed.length; i++) if (changed[i]) out.sections.get(i).recalcBlockCounts();
        CityFarOverlay.depths(level, layout, out, (cell, row) -> {
            LevelChunkSection section = row >> 4 < out.sections.size() ? out.sections.get(row >> 4) : null;
            return section != null && section.getBlockState(cell & 15, row & 15, cell >> 4).getBlock() == net.minecraft.world.level.block.Blocks.WATER;
        });
    }
}

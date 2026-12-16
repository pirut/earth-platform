package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.*;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.Fluid;

/** Only an opted-in Earth constructs this generator. Wilderness retains the batched sky-top path. */
public final class CityEarthGenerator extends EarthGenerator implements CityPlan.Terrain, CityShore.Urban {
    private static final int LAST_CITY_LEVEL = 3;
    /** A missing saved style is the original city generator, never today's creation default. */
    public enum Style {
        V1(""), WATERFRONT_V2("waterfront-v2"), HORIZON_V3("horizon-v3"), URBAN_V4("urban-v4"), URBAN_V5("urban-v5");

        private final String pin;
        Style(String pin) { this.pin = pin; }
        public String pin() { return pin; }
        public static Style parse(String pin) {
            if (pin == null || pin.isEmpty()) return V1;
            for (Style style : values()) if (style.pin.equals(pin)) return style;
            throw new IllegalArgumentException("Unsupported city style '" + pin + "'");
        }
    }

    private final CitySource source;
    private final Style style;
    private final ThreadLocal<FarJob> farJob = new ThreadLocal<>();
    private final boolean detailed;
    private final CityBridges bridges;
    private final CityRoadProfiles roadProfiles = new CityRoadProfiles(this);
    @Nullable private final ClimateSource cityClimate;
    @Nullable private final WorldCoverSource cityCover;
    private final RotatingCache<Long, Boolean> warmCoasts = new RotatingCache<>(2048);
    private final RotatingCache<Long, CitySource.Features> shoreContext = new RotatingCache<>(128);
    private final RotatingCache<Long, CityShore.WaterEvidence> shoreEvidence = new RotatingCache<>(2048);
    private final RotatingCache<Long, Boolean> urbanMarkers = new RotatingCache<>(2048);
    private final RotatingCache<Long, BitSet> yards = new RotatingCache<>(512);
    private final RotatingCache<Long, CityPlan> plans = new RotatingCache<>(4096);
    private final CityGradeTrim.Cache gradeInputs = new CityGradeTrim.Cache((x, z) -> features(x, z, 16));
    private final RotatingCache<Long, Integer> districts = new RotatingCache<>(2048);
    private final RotatingCache<CityBuildingKey, CityBuilding> buildings = new RotatingCache<>(32768);
    private final RotatingCache<CityBuildingKey, List<CitySource.Building>> massings = new RotatingCache<>(4096);
    // Tower parts read their neighbours from fixed windows of the same saved map tiles.
    private final CityTowers towers;
    private final ConcurrentHashMap<Long, CompletableFuture<CityPlan>> loading = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure;
    private final Set<Long> landingRequests = ConcurrentHashMap.newKeySet();
    private volatile MinecraftServer server;

    private void shedCityCaches() {
        plans.shed();
        gradeInputs.shed();
        yards.shed();
        roadProfiles.shed();
        buildings.shed();
        massings.shed();
        towers.shed();
        districts.shed();
        warmCoasts.clear();
        shoreContext.shed();
        shoreEvidence.shed();
        urbanMarkers.shed();
    }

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
        super(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth);
        this.style = java.util.Objects.requireNonNull(style);
        towers = new CityTowers(this::towerContext, overtureCities());
        pressure = MemoryPressure.keep(this::shedCityCaches);
        source = horizonCities() ? new CitySource(world, grid(), online, CityRegions::at, urbanCities(), overtureCities())
                : new CitySource(world, grid(), online);
        this.detailed = style != Style.V1;
        this.bridges = this.detailed ? new CityBridges(source) : null;
        this.cityClimate = climate;
        this.cityCover = cover;
    }

    @Override protected boolean cities() { return true; }
    @Override public String credits() { return super.credits() + ". Cities & Roads: " + CitySource.CREDIT
            + (detailed ? ". Roof data: public domain U.S. Geological Survey 3DEP" : "")
            + (horizonCities() ? ". Country boundaries: Natural Earth (public domain)" : "")
            + (overtureCities() ? ". " + BuildingDetails.CREDIT : ""); }
    @Override public String farFingerprint() {
        String legacy = super.farFingerprint() + ",cities=" + CitySource.ID + ",cityLod=2";
        return legacy + switch (style) {
            case V1 -> "";
            case WATERFRONT_V2 -> ",cityStyle=waterfront-v2,cityHeights=city-heights-3dep-v1";
            case HORIZON_V3 -> ",cityStyle=horizon-v3,cityHeights=city-heights-3dep-v1,roadRules=v1,countries=EPC3,skyline=v1";
            case URBAN_V4 -> ",cityStyle=urban-v4,cityHeights=city-heights-3dep-v1,roadRules=v2,countries=EPC3,skyline=v2,urbanGround=v1,urbanCanopy=v1";
            case URBAN_V5 -> ",cityStyle=urban-v5,cityHeights=city-heights-3dep-v1,roadRules=v7,countries=EPC3,skyline=v2,urbanGround=v2,urbanCanopy=v2,buildingDetails=overture-buildings-v1,bridgeFrames=v1,podiums=v1,towerFacets=v1";
        };
    }
    @Override public void attach(ServerLevel level) {
        server = level.getServer();
        super.attach(level);
    }

    @Override public boolean detailedCities() { return detailed; }
    @Override public boolean horizonCities() { return style == Style.HORIZON_V3 || urbanCities(); }
    @Override public boolean urbanCities() { return style == Style.URBAN_V4 || overtureCities(); }
    @Override public boolean overtureCities() { return style == Style.URBAN_V5; }
    @Override public CityBridges bridges() { return bridges; }
    @Override public CityGradeTrim.Cache gradeInputs() { return gradeInputs; }
    @Override public CityRoadProfiles roadProfiles() { return urbanCities() ? roadProfiles : null; }
    @Override public CityTowers.Member tower(CitySource.Building feature) { return urbanCities() ? towers.member(feature) : null; }
    // A footprint the roof survey splits into its own podium and towers is not a mapped part of another.
    private List<CitySource.Building> towerContext(int x, int z, int width) {
        return source.query(x, z, width).buildings().stream()
                .filter(b -> CityTowers.eligible(b) && massed(b).isEmpty()).toList();
    }
    @Override public CitySource.Features surroundings(int x0, int z0, int width) {
        if (!detailed) return null;
        // Fixed shoreline evidence windows are shared by nearby chunks and their far levels.
        if (width != 512) return source.query(x0, z0, width);
        long key = ((long) x0 << 32) ^ (z0 & 0xffffffffL);
        var context = shoreContext.get(key);
        if (context != null) return context;
        var made = source.query(x0, z0, width, true);
        var raced = shoreContext.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }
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

    CityShore.WaterEvidence shoreEvidence(int x,int z,CitySource.Features central) {
        long key=((long)x << 32) ^ (z & 0xffffffffL);
        var cached=shoreEvidence.get(key);
        if (cached != null) return cached;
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
    /** Urban ground repairs what the far level drew, so it reads the same lattice as the shore. */
    @Override public CityPlan.Terrain groundLattice(int step) { return shoreTerrain(step); }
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
        @Override public boolean horizonCities() { return CityEarthGenerator.this.horizonCities(); }
        @Override public boolean urbanCities() { return CityEarthGenerator.this.urbanCities(); }
        @Override public boolean overtureCities() { return CityEarthGenerator.this.overtureCities(); }
        @Override public boolean warmCoast(int x,int z) { return CityEarthGenerator.this.warmCoast(x,z); }
        @Override public boolean builtUp(int x,int z) { return CityEarthGenerator.this.builtUp(x,z); }
        @Override public CitySource.Features surroundings(int x,int z,int width) {
            return CityEarthGenerator.this.surroundings(x,z,width);
        }
    }

    @Override public int land(int x, int z) { return surfaceY(x, z); }
    @Override public int water(int x, int z) { return waterY(x, z); }
    @Override public double latitude(int x, int z) {
        var p = grid().tryBlockCentre(x, z);
        return p == null ? 0 : p.latitude();
    }
    @Override public double scale(int x, int z) { return grid().groundMetresPerBlock(x, z); }

    @Override public int realm(int x, int z) {
        var p = grid().tryBlockCentre(x, z);
        Ecoregions regions = Ecoregions.get();
        if (p == null || regions == null) return Ecoregions.NO_REALM;
        return regions.realm(regions.ecoregion(p.latitude(), p.longitude()));
    }

    /** A fixed neighbourhood around the lot, independent of the camera, zoom and request order. */
    @Override public int typicalHeight(int x, int z) {
        int west = x & ~127, north = z & ~127;
        long key = ((long) west << 32) ^ (north & 0xffffffffL);
        Integer cached = districts.get(key);
        if (cached != null) return cached;
        var neighbours = source.query(west, north, 128).buildings();
        int[] measured = neighbours.stream().filter(b -> b.base() == 0 && b.height() > 5)
                .mapToInt(CitySource.Building::height).sorted().toArray();
        int median = measured.length >= 5 ? measured[measured.length / 2] : neighbours.size() >= 45 ? 11 : 0;
        districts.put(key, median);
        return median;
    }

    private CityBuilding building(CitySource.Building feature) {
        var key = CityBuildingKey.of(feature, overtureCities());
        CityBuilding old = buildings.get(key);
        if (old != null) return old;
        CityBuilding made = new CityBuilding(feature, seed, this);
        CityBuilding other = buildings.putIfAbsent(key, made);
        return other == null ? made : other;
    }

    private CitySource.Features refine(CitySource.Features features) {
        if (!detailed || features.buildings().isEmpty()) return features;
        List<CitySource.Building> raw = features.buildings();
        List<CitySource.Building> expanded = null;
        for (int i = 0; i < raw.size(); i++) {
            CitySource.Building f = raw.get(i);
            List<CitySource.Building> parts = massed(f);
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

    private List<CitySource.Building> massed(CitySource.Building f) {
        if (f.base() != 0 || f.height() < CityMassing.MIN_HEIGHT) return List.of();
        var key = CityBuildingKey.of(f, overtureCities());
        List<CitySource.Building> parts = massings.get(key);
        if (parts == null) {
            parts = CityHeights.parts(f, grid());
            List<CitySource.Building> raced = massings.putIfAbsent(key, parts);
            if (raced != null) parts = raced;
        }
        return parts;
    }

    private CitySource.Features features(int x, int z, int width) {
        return detailed ? refine(source.query(x, z, width, true)) : source.query(x, z, width);
    }

    private CityPlan make(int cx, int cz, int level) {
        int step = 1 << level, width = 16 * step, x = cx*width, z = cz*width;
        FarJob job = overtureCities() ? farJob.get() : null;
        // Exact layouts and their grade inputs are nested probes, never samples of a far lattice.
        if (level == 0 && job != null) job.depth++;
        try {
            CitySource.Features input = level > 0 && job != null && job.features != null
                    ? job.features : features(x, z, width);
            return CityPlan.build(x, z, step, this, input, this::building);
        } finally { if (level == 0 && job != null) job.depth--; }
    }

    private CityPlan plan(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        CityPlan cached = plans.get(key);
        if (cached != null) return cached;
        MinecraftServer current = server;
        if (current != null && current.isSameThread())
            throw new MissingTerrainException("Awaiting city plan at " + cx + ", " + cz);
        return RotatingCache.singleFlight(loading, key, () -> {
            CityPlan again = plans.get(key);
            if (again != null) return again;
            CityPlan made = make(cx, cz, 0);
            plans.put(key, made);
            return made;
        });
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
        Surface s = super.surface(x, z, y, water, slope);
        if (yardCandidate(s) && overtureCities()) {
            FarJob job = farJob.get();
            // L0 shares near ground cover, including its grain. Skip roots outside the output column.
            if (job == null || !job.preview && job.level == 0 && (x & ~15) == job.x0 && (z & ~15) == job.z0)
                s = yardSurface(x, z, water, s, null);
        }
        if (s.trees() == 0) return s;
        // A synchronous column probe must never wait for map downloads.
        MinecraftServer current = server;
        if (current != null && current.isSameThread()) return s;
        CityPlan.Cell cell = placementCell(x, z);
        if (cell == null || cell.keepsVegetation()) return s;
        return new Surface(s.biome(), s.top(), s.under(), 0, 0, 0, 0, 0, false);
    }

    // Wetland climate can paint both pools and patches of mud on dry land.
    private static boolean yardCandidate(Surface s) {
        return s.top() == WATER || s.top() == MUD && s.under() == DIRT && s.broadleaf() != Tree.MANGROVE;
    }

    // Reject wet cover both at the column and at the offset sample that supplied its ground texture.
    private static boolean yardCover(int code) {
        return code == WorldCoverSource.TREE_COVER || code == WorldCoverSource.BUILT_UP
                || code == WorldCoverSource.GRASSLAND || code == WorldCoverSource.SHRUBLAND;
    }

    private Surface yardSurface(int x, int z, int water, Surface original, @Nullable FarJob job) {
        MinecraftServer current = server;
        if (water != DRY || current != null && current.isSameThread()) return original;
        int code = cover(x, z, job == null ? 1 : job.step);
        if (!yardCover(code)) return original;
        return landscapePool(original, water, code, job == null ? groundCover(x, z, 1) : code,
                () -> yard(x, z, job));
    }

    static Surface landscapePool(Surface original, int water, int code, int sampled, BooleanSupplier yard) {
        if (!yardCandidate(original) || water != DRY || !yardCover(code) || !yardCover(sampled) || !yard.getAsBoolean())
            return original;
        return new Surface(original.biome(), GRASS, DIRT, original.trees(), original.spruce(), original.birch(),
                original.grass(), original.flowers(), original.ferns(), original.broadleaf(), original.scrub());
    }

    private boolean yard(int x, int z, @Nullable FarJob job) {
        if (job != null) {
            if (job.yards == null) {
                job.features = features(job.x0, job.z0, 16 * job.step);
                job.yards = CityGround.yards(job.x0, job.z0, job.step, this, job.features);
            }
            return job.yards.get(job.surfaceCursor);
        }
        long key = ((long) (x >> 4) << 32) ^ ((z >> 4) & 0xffffffffL);
        BitSet mask = yards.get(key);
        if (mask == null) {
            int x0 = x & ~15, z0 = z & ~15;
            mask = CityGround.yards(x0, z0, 1, this, features(x0, z0, 16));
            yards.put(key, mask);
        }
        return mask.get((z & 15) * 16 + (x & 15));
    }

    private CityPlan.Cell placementCell(int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        CityPlan cached = plans.get(key);
        if (cached != null) return cached.cells[(z & 15)*16 + (x & 15)];
        FarJob job = horizonCities() ? farJob.get() : null;
        if (job == null || !job.treeCandidates()) return plan(cx, cz).cells[(z & 15)*16 + (x & 15)];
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
            if (input == null || !input.covers(x, z)) input = new CityPlan.PlacementInput(x, z, features);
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
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        CityPlan ready = plans.get(key);
        if (ready != null) return open(ready, x, z);
        if (landingRequests.size() < 16 && landingRequests.add(key)) {
            workers.execute(() -> {
                try { plan(cx, cz); }
                catch (MissingTerrainException pending) { /* A later arrival tick can retry. */ }
                finally { landingRequests.remove(key); }
            });
        }
        throw new MissingTerrainException("Awaiting city landing plan at " + cx + ", " + cz);
    }

    private static boolean open(CityPlan plan, int x, int z) {
        CityPlan.Cell c = plan.cells[(z & 15)*16 + (x & 15)];
        return c == null || c.open();
    }

    @Override protected int extraColumnTop(int cx, int cz) { return plan(cx, cz).highest; }

    // A ray can cross hundreds of kilometres. Use only buildings we have already planned
    // along it. The zoom target itself still gets exact heights and generated blocks.
    @Override public int zoomRayTopY(int x, int z) {
        CityPlan layout = plans.get(((long) (x >> 4) << 32) ^ ((z >> 4) & 0xffffffffL));
        if (layout == null) return UNKNOWN_Y;
        CityPlan.Cell cell = layout.cells[(z & 15)*16 + (x & 15)];
        return cell == null ? UNKNOWN_Y : cell.top();
    }

    @Override public int skyTopY(int x, int z) {
        var c = plan(x >> 4, z >> 4).cells[(z & 15)*16 + (x & 15)];
        if (c != null) return c.top();
        MinecraftServer current = server;
        if (current == null || !current.isSameThread()) return surfaceY(x, z);
        int h = surfaceYIfKnown(x, z);
        if (h == UNKNOWN_Y) throw new MissingTerrainException("Ground not ready for city lighting");
        return h;
    }

    @Override public int[] skyTopsColumn(int cx, int cz) {
        CityPlan layout = plan(cx, cz);
        int[] tops = super.skyTopsColumn(cx, cz);
        for (int i = 0; i < 256; i++) if (layout.cells[i] != null) tops[i] = layout.cells[i].top();
        return tops;
    }

    @Override public LevelChunkSection generateZoom(int cx, int cy, int cz) {
        LevelChunkSection section = super.generateZoom(cx, cy, cz);
        stamp(section, plan(cx, cz), cy);
        return section;
    }

    @Override public LevelChunkSection generate(int cx, int cy, int cz, List<CompoundTag> blockEntities,
            List<CompoundTag> entities, List<CubeCodec.PendingTick<Block>> blocks, List<CubeCodec.PendingTick<Fluid>> fluids) {
        LevelChunkSection section = super.generate(cx, cy, cz, blockEntities, entities, blocks, fluids);
        CityPlan layout = plan(cx, cz);
        if (stamp(section, layout, cy)) {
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
        }
        return section;
    }

    private static boolean overwritten(CityPlan plan, int cx, int cz, BlockPos pos) {
        return overwritten(plan, cx, cz, pos.getX(), pos.getY(), pos.getZ());
    }

    private static boolean overwritten(CityPlan plan, int cx, int cz, int x, int y, int z) {
        if (x >> 4 != cx || z >> 4 != cz) return false;
        CityPlan.Cell c = plan.cells[(z & 15)*16 + (x & 15)];
        return c != null && c.state(y, 1) != null;
    }

    private static boolean dryLeaves(BlockState state) {
        return state.getBlock() instanceof LeavesBlock && state.getFluidState().isEmpty()
                && !state.hasBlockEntity() && !state.isRandomlyTicking();
    }

    static boolean stamp(LevelChunkSection section, CityPlan plan, int cy) {
        long origin = (long) cy << 4;
        if (plan == CityPlan.EMPTY || origin < Integer.MIN_VALUE || origin + 15 > Integer.MAX_VALUE
                || origin > (long) plan.highest + plan.clearance || origin + 15 < plan.lowest) return false;
        int y0 = (int) origin;
        boolean changed = false;
        for (int i = 0; i < 256; i++) {
            CityPlan.Cell cell = plan.cells[i];
            if (cell == null) continue;
            int clearThrough = cell.crownClearanceY();
            for (int y = 0; y < 16; y++) {
                BlockState target = cell.state(y0+y, 1);
                if (target == null) continue;
                changed = true; // The stamp still owns this position for entity and tick filtering.
                if (y0 + y > clearThrough && target == AIR && dryLeaves(section.getBlockState(i & 15, y, i >> 4))) continue;
                section.setBlockState(i & 15, y, i >> 4, target, false);
            }
        }
        if (changed) section.recalcBlockCounts();
        return changed;
    }

    @Override public void farColumn(int level, int cx, int cz, FarColumn out) {
        if (!horizonCities()) {
            super.farColumn(level, cx, cz, out);
            overlay(level, cx, cz, out);
            return;
        }
        FarJob job = beginFarJob(level, cx, cz, false);
        try {
            super.farColumn(level, cx, cz, out);
            job.sampling = false;
            applyHorizonFacades(job, out);
            overlay(level, cx, cz, out);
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
            super.farColumnCompact(level, cx, cz, out);
            job.sampling = false;
            applyHorizonFacades(job, out);
            overlay(level, cx, cz, out);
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
            applyHorizonFacades(job, out);
        } finally { restoreFarJob(job.previous); }
    }

    private void applyHorizonFacades(FarJob job, FarColumn out) {
        if (!urbanCities() || job.horizon == null || job.naturalGround == null) return;
        CityHorizonFacade.apply(job.level, job.horizon, job.naturalGround, out, biomeIds);
    }

    private FarJob beginFarJob(int level, int cx, int cz, boolean preview) {
        FarJob job = new FarJob(level, cx, cz, preview, farJob.get());
        farJob.set(job);
        try {
            // Helpers can probe terrain during setup too; those are not the output lattice.
            job.depth++;
            if (preview || level > LAST_CITY_LEVEL) job.horizon = new CityHorizon(this, level, cx, cz, urbanCities());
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
        CitySource.Features features;
        BitSet yards;
        CityHorizon horizon;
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
        void sampled(int x, int z, int[] sample) {
            if (ground != null) {
                ground[groundCursor] = sample[0];
                water[groundCursor] = sample[1];
            }
            if (naturalGround != null) {
                // Match SurfaceGenerator's deep-bed clipping before reconstructing natural slopes.
                int floor = sample[1] == DRY ? Integer.MIN_VALUE : sample[1] - 16 * step;
                naturalGround[groundCursor] = Math.max(sample[0], floor);
            }
            groundCursor++;
            if (horizon != null) horizon.raise(x, z, sample);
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
            if (job.ground != null && yardCandidate(original) && overtureCities())
                original = yardSurface(x, z, water, original, job);
            job.surfaceCursor++;
            return job.horizon == null ? original : job.horizon.surface(x, z, ground, water, slope, original);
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
            return job.horizon.surface(x, z, ground, water, slope, original);
        } finally { if (job != null) job.depth--; }
    }

    // The wire format has a fixed section budget. Like the terrain generator, keep the
    // top when a deep valley and a tall building share a column.
    static void fitRoof(FarColumn out, int level, int top) {
        int bottom = (top >> (level + 4)) - Far.MAX_SECTIONS + 1;
        if (bottom <= out.bottom) return;
        int skip = (int) Math.min(out.sections.size(), (long) bottom - out.bottom);
        out.sections.subList(0, skip).clear();
        out.bottom = bottom;
    }

    /** Mapped geometry is confined to the fine rings; the horizon uses only coarse data. */
    private void overlay(int level, int cx, int cz, FarColumn out) {
        if (level > LAST_CITY_LEVEL) return;
        CityPlan layout = level == 0 ? plan(cx, cz) : make(cx, cz, level);
        overlay(level, layout, out);
    }

    void overlay(int level, CityPlan layout, FarColumn out) {
        if (layout == CityPlan.EMPTY) return;
        if (horizonCities() && level >= 1 && out.packet != null && out.sections.isEmpty()
                && CityFarOverlay.apply(level, layout, out)) return;
        if (out.sections.isEmpty() && out.packet != null) out.sections.addAll(out.packet.materialize(biomeIds));
        // A stale packet would silently replace our sections on the wire.
        out.packet = null;
        Holder<Biome> biome = null;
        for (var section : out.sections) if (section != null) { biome = section.getNoiseBiome(0, 0, 0); break; }
        if (biome == null) biome = holder(biomeRegistry, net.minecraft.world.level.biome.Biomes.PLAINS);
        fitRoof(out, level, layout.highest);
        // The fitted roof and the lowest street can span more than Integer.MAX_VALUE blocks.
        int step = 1 << level, rows = 16 * Far.MAX_SECTIONS;
        long base = (long) out.bottom << (level + 4);
        int last = Math.clamp(((long) layout.highest + layout.clearance - base) >> level, -1, rows - 1);
        int start = Math.clamp(((long) layout.lowest - base) >> level, 0, rows);
        boolean[] changed = new boolean[Far.MAX_SECTIONS];
        for (int i = 0; i < 256; i++) {
            CityPlan.Cell c = layout.cells[i];
            if (c == null) continue;
            int roof = c.top();
            long high = ((long) roof - base) >> level;
            if (high < 0) continue;
            // On a corrected bank the original drop describes land. Align newly flooded
            // voxels with the surrounding water, even under a dock or elevated roadway.
            int water = c.mappedWater();
            if (water != Integer.MIN_VALUE) {
                out.drops[i] = (short) Math.round((step - Math.floorMod(water, step) - Far.WATER_SURFACE) * Far.DROP_UNIT);
            } else if (!c.overWater()) {
                out.drops[i] = (short) ((step - 1 - Math.floorMod(roof, step)) * Far.DROP_UNIT);
            }
            int clearThrough = level == 0 ? c.crownClearanceY() : Integer.MAX_VALUE;
            int end = (int) Math.min(last, high + ((long) layout.clearance >> level));
            for (int row = start; row <= end; row++) {
                long y = row == high ? roof : base + (long) row * step + (step >> 1);
                if (y < Integer.MIN_VALUE || y > Integer.MAX_VALUE) continue;
                BlockState state = c.state((int) y, step);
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
                if (y > clearThrough && state == AIR && dryLeaves(section.getBlockState(i & 15, row & 15, i >> 4))) continue;
                section.setBlockState(i & 15, row & 15, i >> 4, state, false);
                changed[sy] = true;
            }
        }
        for (int i = 0; i < changed.length; i++) if (changed[i]) out.sections.get(i).recalcBlockCounts();
    }
}

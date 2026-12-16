package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.Arrays;
import java.util.BitSet;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static io.earthplatform.geography.globe.CityWaterfront.GRASS;
import static io.earthplatform.geography.globe.CityWaterfront.LAKE;
import static io.earthplatform.geography.globe.CityWaterfront.OCEAN;
import static io.earthplatform.geography.globe.CityWaterfront.PARK;
import static io.earthplatform.geography.globe.CityWaterfront.PARKING;
import static io.earthplatform.geography.globe.CityWaterfront.PIER;
import static io.earthplatform.geography.globe.CityWaterfront.PITCH;
import static io.earthplatform.geography.globe.CityWaterfront.POOL;
import static io.earthplatform.geography.globe.CityWaterfront.SAND;
import static io.earthplatform.geography.globe.CityWaterfront.WATERWAY;
import static io.earthplatform.geography.globe.CityWaterfront.WOOD;
import static net.minecraft.world.level.block.Blocks.*;

/**
 * Urban ground (V4 and later). Earth's hydrology can flood mapped city ground that the map keeps
 * dry: streets, lots and plazas become shallow lakes, sand bars and gullies full of plants.
 *
 * <p>Order of evidence for near chunks, tree placement and the first three zoom levels:
 * <ol>
 * <li>Exposed water polygons, open waterway lines and piers keep Earth's water (bridges stay above).
 * <li>Mapped paved roads, building footprints and parking lots are dry, even in a park.
 * <li>A two-block bank, corroborated beach or wilderness keeps its natural ground. Elsewhere
 *     use the local 12-block halo first, then the street grid around open plazas and lawns.
 * </ol>
 * A fixed column is rebuilt solid from the lowest carved bed to the local dry grade (never
 * below the old waterline) and cleared of water and water plants up to the old surface.
 */
final class CityGround {
    /** Evidence and grade window. Equal to the waterfront halo and the V4 building bounds. */
    static final int REACH = 12;
    /** Dry columns this close to false water lose its sand and gullies. */
    private static final int RIM = 4;
    /** EarthGenerator.nearSea can paint a beach up to six blocks inland at full detail. */
    private static final int BEACH_REACH = 6;
    /** Natural bank kept beside mapped water. */
    private static final int BANK = 2;
    /** Never raise ground further than this above its old ground or water. */
    private static final int LIFT = 8;

    static final int PROTECTED = OCEAN | LAKE | POOL | PIER | WATERWAY;
    private static final int NATURE = GRASS | PITCH | WOOD | PARK;

    // Evidence raster bits.
    private static final int ROAD = 1, FOOT = 2, LOT = 4, WATER = 8, BEACH = 16, GREEN = 32, PARKLAND = 64, FOREST = 128;
    private static final int DEVELOPED = ROAD | FOOT | LOT;
    private static final int[][] DIRECTIONS = {{-1,-1},{0,-1},{1,-1},{-1,0},{1,0},{-1,1},{0,1},{1,1}};

    private CityGround() {}

    /** The old water top includes falling water from neighbours, independent of the new grade. */
    record Fix(int grade, int floor, int water, boolean natural, Block cover) {
        private BlockState solid(int y) {
            if (y == grade) return cover.defaultBlockState();
            if (y >= grade - 3) return (cover == ANDESITE ? STONE : DIRT).defaultBlockState();
            return STONE.defaultBlockState();
        }

        /** A column with no structure: solid ground, then air through the old water and its plants. */
        BlockState bare(int y, int voxel) {
            if (y < floor) return null;
            if (y <= grade) return solid(y);
            // A coarse voxel is sampled at its centre, even if only its bottom was wet.
            return water != Integer.MIN_VALUE && y <= water + Math.max(1, voxel >> 1) ? AIR.defaultBlockState() : null;
        }

        /** Below a road, lot, building or bridge: fill what the structure leaves to the old terrain. */
        BlockState under(int y, BlockState planned) {
            if (y < floor) return planned;
            boolean fluid = planned != null && !planned.getFluidState().isEmpty();
            if (y <= grade) return planned == null || fluid ? solid(y) : planned;
            if ((planned == null || fluid) && water != Integer.MIN_VALUE && y <= water + 1) return AIR.defaultBlockState();
            return planned;
        }
    }

    /** A dry column can inherit falling water without needing a new surface. */
    record Spill(int land, int top) {}

    /** Chunk evidence and decisions. Immutable once made; one per plan or placement input. */
    static final class Survey {
        private final Fix[] fixes;
        private final Spill[] spills;
        private final boolean any;

        private Survey(Fix[] fixes, Spill[] spills) {
            this.fixes = fixes;
            this.spills = spills;
            boolean found = spills != null;
            for (Fix f : fixes) found |= f != null;
            any = found;
        }

        Fix fix(int cell) { return fixes[cell]; }
        Spill spill(int cell) { return spills == null ? null : spills[cell]; }
        boolean any() { return any; }
    }

    static Survey survey(int x0, int z0, int step, CityPlan.Terrain terrain, CitySource.Features features) {
        if (!terrain.urbanCities() || step < 1 || step > 8) return null;
        return new Grid(x0, z0, step, terrain, features).survey();
    }

    /** Only requested when Earth painted a pool on dry land. Reuse the mapped halo and
     * density rules without surveying any heights or changing grades or tree clearance. */
    static BitSet yards(int x0, int z0, int step, CityPlan.Terrain terrain, CitySource.Features features) {
        if (!terrain.overtureCities() || step < 1 || step > 8 || features.buildings().isEmpty()) return new BitSet();
        return new Grid(x0, z0, step, terrain, features).yards();
    }

    /**
     * Grades seen by streets and bridges. The column being finished reads the raw terrain
     * (its fix is applied by {@code Cell.finish}, which also lets road profiles see that it
     * was reclaimed); any other probe treats unmapped Earth water as its surface, so a road
     * grade never dips into a false channel and never depends on which chunk or level asks.
     */
    static View view(CityPlan.Terrain terrain, CityWaterfront map, int x0, int z0, int step) {
        return new View(terrain, map, x0, z0, step);
    }

    /** A footprint's anchor on false water: the same dry street grade its columns are rebuilt to. */
    static int anchor(CityPlan.Terrain terrain, int x, int z) {
        int land = terrain.land(x, z), water = terrain.water(x, z);
        if (!terrain.urbanCities() || water <= land) return Math.max(land, water);
        int[] dry = new int[16];
        int count = 0;
        for (int r : new int[]{6, REACH}) for (int[] d : DIRECTIONS) {
            int l = terrain.land(x + d[0]*r, z + d[1]*r), w = terrain.water(x + d[0]*r, z + d[1]*r);
            if (w <= l) dry[count++] = l;
        }
        int grade = water;
        if (count >= 3) {
            Arrays.sort(dry, 0, count);
            grade = Math.max(water, dry[count / 2]);
        }
        return Math.min(Math.max(land, grade), Math.max(land, water) + LIFT);
    }

    static final class View implements CityPlan.Terrain {
        private final CityPlan.Terrain terrain;
        private final CityWaterfront map;
        private final int x0, z0, step;
        private int focusX, focusZ, focus = -1;

        View(CityPlan.Terrain terrain, CityWaterfront map, int x0, int z0, int step) {
            this.terrain = terrain; this.map = map;
            this.x0 = x0; this.z0 = z0; this.step = step;
        }

        /** The column about to be finished. Plans are built on one thread. */
        void focus(int x, int z) {
            focusX = x; focusZ = z;
            focus = cell(x, z);
        }

        private int cell(int x, int z) {
            int dx = x - x0 - (step >> 1), dz = z - z0 - (step >> 1);
            if (dx < 0 || dz < 0 || dx % step != 0 || dz % step != 0) return -1;
            int i = dx / step, j = dz / step;
            return i < 16 && j < 16 ? j * 16 + i : -1;
        }

        private boolean falseWater(int x, int z, int land, int water) {
            return water > land && (map.isEmpty() || !map.has(x, z, PROTECTED));
        }

        @Override public int land(int x, int z) {
            if (focus >= 0 && x == focusX && z == focusZ) return terrain.land(x, z);
            int land = terrain.land(x, z), water = terrain.water(x, z);
            return falseWater(x, z, land, water) ? water : land;
        }

        @Override public int water(int x, int z) {
            if (focus >= 0 && x == focusX && z == focusZ) return terrain.water(x, z);
            int land = terrain.land(x, z), water = terrain.water(x, z);
            return falseWater(x, z, land, water) ? Integer.MIN_VALUE : water;
        }

        @Override public double latitude(int x, int z) { return terrain.latitude(x, z); }
        @Override public int realm(int x, int z) { return terrain.realm(x, z); }
        @Override public int typicalHeight(int x, int z) { return terrain.typicalHeight(x, z); }
        @Override public double scale(int x, int z) { return terrain.scale(x, z); }
        @Override public CityBridges bridges() { return terrain.bridges(); }
        @Override public CityRoadProfiles roadProfiles() { return terrain.roadProfiles(); }
        @Override public boolean detailedCities() { return terrain.detailedCities(); }
        @Override public boolean horizonCities() { return terrain.horizonCities(); }
        @Override public boolean urbanCities() { return terrain.urbanCities(); }
        @Override public boolean overtureCities() { return terrain.overtureCities(); }
        @Override public boolean warmCoast(int x, int z) { return terrain.warmCoast(x, z); }
        @Override public int surveyedHeight(CitySource.Building feature) { return terrain.surveyedHeight(feature); }
        @Override public CitySource.Features surroundings(int x0, int z0, int width) { return terrain.surroundings(x0, z0, width); }
    }

    /** A narrow stream or pier inside a coarse voxel still protects it. */
    static boolean protectedVoxel(CityWaterfront map, int x, int z, int step) {
        if (map.isEmpty() || !map.mayHave(x, z, x + step, z + step, PROTECTED)) return false;
        for (int dz = 0; dz < step; dz++) for (int dx = 0; dx < step; dx++)
            if (map.has(x + dx, z + dz, PROTECTED)) return true;
        return false;
    }

    /**
     * Open plazas and park edges can be wider than the local halo. Count occupied 32-block
     * squares, so a subdivided building or many short segments of one road cannot pass for
     * a city. The same 128-block core and 192-block halo serve shore and road profiles.
     */
    private static final class District {
        private static final int MIN_LOTS = 12;
        private static final int LOTS = 1, EAST_WEST = 2, NORTH_SOUTH = 4;
        private static final byte RURAL = 1, EDGE = 2, INTERIOR = 3;
        private final int left, north;
        private final byte[] use = new byte[16 * 16], result = new byte[16 * 16];

        District(CityPlan.Terrain terrain, int x, int z) {
            left = (x & ~127) - 192;
            north = (z & ~127) - 192;
            CitySource.Features context = terrain.surroundings(left, north, 512);
            if (context == null || context.buildings().size() < MIN_LOTS || context.roads().size() < 2) return;
            for (var b : context.buildings()) {
                if (b.base() > 2 || b.rings().isEmpty() || b.rings().getFirst().length < 6) continue;
                double[] ring = b.rings().getFirst();
                double minX = Double.POSITIVE_INFINITY, minZ = minX, maxX = -minX, maxZ = -minZ;
                for (int k = 0; k + 1 < ring.length; k += 2) {
                    minX = Math.min(minX, ring[k]); maxX = Math.max(maxX, ring[k]);
                    minZ = Math.min(minZ, ring[k+1]); maxZ = Math.max(maxZ, ring[k+1]);
                }
                mark((minX + maxX) * .5, (minZ + maxZ) * .5, LOTS);
            }
            for (var r : context.roads()) {
                if (r.dirt() || r.bridge() || r.layer() != 0) continue;
                switch (r.kind()) {
                    case "primary", "secondary", "tertiary", "minor", "residential", "living_street", "unclassified" -> {}
                    default -> { continue; }
                }
                double dx = r.endX() - r.x(), dz = r.endZ() - r.z();
                if (dx == 0 && dz == 0) continue;
                int direction = Math.abs(dx) >= Math.abs(dz) ? EAST_WEST : NORTH_SOUTH;
                int steps = Math.clamp((int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dz)) / 16), 1, 64);
                for (int k = 0; k <= steps; k++)
                    mark(r.x() + dx * k / steps, r.z() + dz * k / steps, direction);
            }
        }

        private void mark(double x, double z, int bit) {
            int i = (int) Math.floor((x - left) / 32), j = (int) Math.floor((z - north) / 32);
            if (i >= 0 && j >= 0 && i < 16 && j < 16) use[j * 16 + i] |= bit;
        }

        boolean developed(int x, int z, boolean lawn) {
            int i = (x - left) >> 5, j = (z - north) >> 5, k = j * 16 + i;
            if (result[k] == 0) result[k] = classify(i, j);
            return result[k] >= (lawn ? EDGE : INTERIOR);
        }

        // Once per occupied square (at most 16 per plan). Only mapped lawns may extend
        // beyond the street grid. An unmarked gap needs buildings on three sides.
        private byte classify(int i, int j) {
            int lots = 0, sides = 0, along = 0, across = 0, nearest = 6;
            for (int dz = -5; dz <= Math.min(5, 15 - j); dz++) for (int dx = -5; dx <= Math.min(5, 15 - i); dx++) {
                int bits = use[(j + dz) * 16 + i + dx];
                if ((bits & LOTS) != 0) {
                    lots++;
                    if (dx != 0 && dz != 0) sides |= 1 << ((dx > 0 ? 1 : 0) + (dz > 0 ? 2 : 0));
                }
                if ((bits & EAST_WEST) != 0) along++;
                if ((bits & NORTH_SOUTH) != 0) across++;
                if ((bits & (EAST_WEST | NORTH_SOUTH)) != 0)
                    nearest = Math.min(nearest, Math.max(Math.abs(dx), Math.abs(dz)));
            }
            if (lots < MIN_LOTS || along < 3 || across < 3 || along + across < 12 || nearest > 3) return RURAL;
            return nearest <= 2 && Integer.bitCount(sides) >= 3 ? INTERIOR : EDGE;
        }
    }

    /** Voxel-centre lattice over the plan plus the evidence halo, anchored to world coordinates. */
    private static final class Grid {
        final int x0, z0, step, h, n, ox, oz, gx, gz;
        final CityPlan.Terrain terrain, lattice;
        final CitySource.Features features;
        final CityWaterfront map;
        final int[] marks;
        final int[] land, water;
        int[] latLand, latWater;
        int[] dev, built;
        District district;

        Grid(int x0, int z0, int step, CityPlan.Terrain terrain, CitySource.Features features) {
            this.x0 = x0; this.z0 = z0; this.step = step;
            this.terrain = terrain;
            this.features = features;
            map = features.waterfront();
            h = Math.max(1, REACH / step);
            n = 16 + 2 * h;
            ox = x0 - h * step;
            oz = z0 - h * step;
            gx = Math.floorDiv(x0, step) - h;
            gz = Math.floorDiv(z0, step) - h;
            marks = new int[n * n];
            land = new int[n * n];
            water = new int[n * n];
            Arrays.fill(land, Integer.MIN_VALUE);
            CityPlan.Terrain coarse = step == 1 ? terrain : terrain.groundLattice(step);
            lattice = coarse == terrain ? null : coarse;
        }

        int wx(int i) { return ox + i * step + (step >> 1); }
        int wz(int j) { return oz + j * step + (step >> 1); }

        BitSet yards() {
            BitSet yards = new BitSet(256);
            if (!mark()) return yards;
            buildTables();
            int radius = (BANK + step - 1) / step;
            for (int cell = 0; cell < 256; cell++) {
                int i = h + (cell & 15), j = h + (cell >> 4);
                if ((marks[j * n + i] & (BEACH | FOREST)) != 0
                        || near(i, j, radius, k -> (marks[k] & WATER) != 0)) continue;
                // Wide back yards can extend beyond the nearest footprint. Only consult the
                // district in a near chunk whose own halo contains built ground.
                if (!local(built, i, j)) continue;
                if (features.buildings().size() < 2 || !dense(i, j, h)) {
                    if (district == null) district = new District(terrain, x0, z0);
                    if (!district.developed(wx(i), wz(j), false)) continue;
                }
                yards.set(cell);
            }
            return yards;
        }

        Survey survey() {
            if (!mark()) return null;
            int rim = step == 1 ? BEACH_REACH : (RIM + step - 1) / step;
            boolean candidate = false;
            for (int j = h - rim; j < h + 16 + rim && !candidate; j++)
                for (int i = h - rim; i < h + 16 + rim && !candidate; i++) candidate = unmappedWater(i, j, true) != Integer.MIN_VALUE;
            if (!candidate) return null;
            buildTables();
            Fix[] fixes = new Fix[256];
            for (int cell = 0; cell < 256; cell++) fixes[cell] = decide(cell);
            Survey survey = new Survey(fixes, step == 1 ? drySpills(fixes) : null);
            return survey.any() ? survey : null;
        }

        // SurfaceGenerator pours from the four cardinal neighbours. A lawn owns its
        // surface, and the road evidence strip can extend beyond the actual pavement.
        // Neither needs fill. Keep only the exact wet interval above the old ground.
        private Spill[] drySpills(Fix[] fixes) {
            Spill[] spills = null;
            int[] offsets = {-1, 1, -n, n};
            for (int cell = 0; cell < 256; cell++) {
                int i = h + (cell & 15), j = h + (cell >> 4), k = j * n + i;
                int m = marks[k];
                if ((m & (WATER | BEACH | FOREST)) != 0) continue;
                boolean lawn = fixes[cell] != null && (m & GREEN) != 0;
                boolean uncovered = fixes[cell] == null && (m & DEVELOPED) != 0;
                if (!lawn && !uncovered) continue;
                int grade = land(i, j);
                if (water[k] > grade) continue;
                int top = grade;
                for (int offset : offsets) {
                    int a = k + offset;
                    sample(a);
                    if (water[a] <= grade || water[a] <= land[a]) continue;
                    if (!reclaimed(a % n, a / n, fixes)) {
                        top = grade; // A surviving neighbour still pours here.
                        break;
                    }
                    top = Math.max(top, water[a]);
                }
                if (top <= grade || near(i, j, BANK, a -> (marks[a] & WATER) != 0)) continue;
                if (spills == null) spills = new Spill[256];
                spills[cell] = new Spill(grade, top);
            }
            return spills;
        }

        private boolean reclaimed(int i, int j, Fix[] fixes) {
            int x = i - h, z = j - h;
            if (x >= 0 && x < 16 && z >= 0 && z < 16) return fixes[z * 16 + x] != null;
            // Across a seam, use only evidence already in the halo. Never query another plan.
            int m = marks[j * n + i];
            if ((m & WATER) != 0) return false;
            if ((m & DEVELOPED) != 0) return true;
            if ((m & (BEACH | FOREST)) != 0 || near(i, j, BANK, a -> (marks[a] & WATER) != 0)) return false;
            // The outermost row of the source's window is missing. Count only known
            // development against the full density threshold.
            if (dense(i, j, h - 1)) return true;
            boolean local = sum(dev, n, i - h + 1, j - h + 1, i + h - 1, j + h - 1) > 0;
            if (local && corroborated(i, j, PARKLAND)) return true;
            boolean lawn = (m & GREEN) != 0;
            return (lawn || local) && district != null && district.developed(wx(i), wz(j), lawn);
        }

        /** Mapped evidence only, before any terrain probe. Include mapped lawns even without a nearby road. */
        private boolean mark() {
            boolean developed = false;
            if (!map.isEmpty() && map.mayHave(PROTECTED | SAND | NATURE | PARKING)) {
                int half = step >> 1;
                for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
                    int x = wx(i), z = wz(j), f = map.flags(x, z);
                    int m = 0;
                    if ((f & PROTECTED) != 0 || step > 1 && protectedVoxel(map, x - half, z - half, step)) m |= WATER;
                    if ((f & SAND) != 0) m |= BEACH;
                    if ((f & NATURE) != 0) m |= GREEN;
                    if ((f & PARK) != 0) m |= PARKLAND;
                    if ((f & WOOD) != 0) m |= FOREST;
                    if ((f & PARKING) != 0) m |= LOT;
                    marks[j * n + i] = m;
                    developed |= (m & LOT) != 0 || (m & (GREEN | WATER | BEACH | FOREST)) == GREEN;
                }
            }
            double half = (step >> 1) + .5;
            for (CitySource.Road r : features.roads()) {
                if (r.dirt() || r.bridge()) continue;
                double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), length2 = dx * dx + dz * dz;
                double mx = (r.x() + r.endX()) * .5, mz = (r.z() + r.endZ()) * .5;
                double width = paved(r.kind(), terrain.scale((int) Math.floor(mx), (int) Math.floor(mz)));
                int i1 = Math.max(0, (int) Math.ceil((Math.min(r.x(), r.endX()) - width - ox - half) / step));
                int i2 = Math.min(n - 1, (int) Math.floor((Math.max(r.x(), r.endX()) + width - ox - half) / step));
                int j1 = Math.max(0, (int) Math.ceil((Math.min(r.z(), r.endZ()) - width - oz - half) / step));
                int j2 = Math.min(n - 1, (int) Math.floor((Math.max(r.z(), r.endZ()) + width - oz - half) / step));
                for (int j = j1; j <= j2; j++) for (int i = i1; i <= i2; i++) {
                    double px = ox + i * step + half, pz = oz + j * step + half;
                    double t = length2 < 1e-9 ? 0 : Math.clamp(((px - r.x()) * dx + (pz - r.z()) * dz) / length2, 0, 1);
                    if (Math.hypot(px - r.x() - t * dx, pz - r.z() - t * dz) > width) continue;
                    marks[j * n + i] |= ROAD;
                    developed = true;
                }
            }
            for (CitySource.Building b : features.buildings()) {
                if (b.base() > 2) continue;
                double minX = Double.POSITIVE_INFINITY, minZ = minX, maxX = Double.NEGATIVE_INFINITY, maxZ = maxX;
                for (double[] ring : b.rings()) for (int k = 0; k + 1 < ring.length; k += 2) {
                    minX = Math.min(minX, ring[k]); maxX = Math.max(maxX, ring[k]);
                    minZ = Math.min(minZ, ring[k + 1]); maxZ = Math.max(maxZ, ring[k + 1]);
                }
                int i1 = Math.max(0, (int) Math.ceil((minX - ox - half) / step));
                int i2 = Math.min(n - 1, (int) Math.floor((maxX - ox - half) / step));
                int j1 = Math.max(0, (int) Math.ceil((minZ - oz - half) / step));
                int j2 = Math.min(n - 1, (int) Math.floor((maxZ - oz - half) / step));
                for (int j = j1; j <= j2; j++) for (int i = i1; i <= i2; i++) {
                    if ((marks[j * n + i] & FOOT) != 0 || !inside(b, ox + i * step + half, oz + j * step + half)) continue;
                    marks[j * n + i] |= FOOT;
                    developed = true;
                }
            }
            return developed;
        }

        private void sample(int k) {
            if (land[k] != Integer.MIN_VALUE) return;
            int i = k % n, j = k / n;
            int l = terrain.land(wx(i), wz(j));
            water[k] = terrain.water(wx(i), wz(j));
            land[k] = l;
        }

        private int land(int i, int j) { int k = j * n + i; sample(k); return land[k]; }
        private int water(int i, int j) { int k = j * n + i; sample(k); return water[k]; }

        private void lattice() {
            if (latLand != null || lattice == null) return;
            // SurfaceGenerator already sampled the cardinal neighbours of the
            // outside rows. They can pour water across a far-column boundary.
            latLand = new int[18 * 18];
            latWater = new int[18 * 18];
            for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                int x = wx(i + h - 1), z = wz(j + h - 1);
                latLand[j * 18 + i] = lattice.land(x, z);
                latWater[j * 18 + i] = lattice.water(x, z);
            }
        }

        private int farIndex(int i, int j) {
            return (j - h + 1) * 18 + (i - h + 1);
        }

        /** Highest unmapped water surface in the exact or far terrain. */
        private int unmappedWater(int i, int j, boolean includeFar) {
            if ((marks[j * n + i] & WATER) != 0) return Integer.MIN_VALUE;
            int line = water(i, j);
            if (line <= land(i, j)) line = Integer.MIN_VALUE;
            if (!includeFar || lattice == null || i < h - 1 || j < h - 1 || i > h + 16 || j > h + 16) return line;
            lattice();
            int k = farIndex(i, j);
            return latWater[k] > latLand[k] ? Math.max(line, latWater[k]) : line;
        }

        private boolean near(int i, int j, int radius, java.util.function.IntPredicate test) {
            for (int b = Math.max(0, j - radius); b <= Math.min(n - 1, j + radius); b++)
                for (int a = Math.max(0, i - radius); a <= Math.min(n - 1, i + radius); a++)
                    if (test.test(b * n + a)) return true;
            return false;
        }

        private boolean nearFalseWater(int i, int j, int radius) {
            for (int b = Math.max(0, j - radius); b <= Math.min(n - 1, j + radius); b++)
                for (int a = Math.max(0, i - radius); a <= Math.min(n - 1, i + radius); a++) {
                    // Only the first ring has coarse samples on both sides of every seam.
                    boolean firstRing = Math.abs(a - i) <= 1 && Math.abs(b - j) <= 1;
                    if (unmappedWater(a, b, firstRing) != Integer.MIN_VALUE) return true;
                }
            return false;
        }

        /** A falling sheet can stand higher than the water assigned to this column,
         * even on dry land. Only erase spills from unmapped water. */
        private int spill(int i, int j) {
            int line = Integer.MIN_VALUE;
            for (int d = -1; d <= 1; d += 2) {
                line = Math.max(line, unmappedWater(i + d, j, true));
                line = Math.max(line, unmappedWater(i, j + d, true));
            }
            return line;
        }

        private boolean falseBeach(int i, int j) {
            for (int d = RIM + 1; d <= BEACH_REACH; d++)
                if (unmappedWater(i - d, j, false) == EarthGenerator.SEA || unmappedWater(i + d, j, false) == EarthGenerator.SEA
                        || unmappedWater(i, j - d, false) == EarthGenerator.SEA || unmappedWater(i, j + d, false) == EarthGenerator.SEA)
                    return true;
            return false;
        }

        /** A class is corroborated when it also holds two blocks away on at least three sides. */
        private boolean corroborated(int i, int j, int bit) {
            if ((marks[j * n + i] & bit) == 0) return false;
            int r = (BANK + step - 1) / step, sides = 0;
            if ((marks[j * n + Math.max(0, i - r)] & bit) != 0) sides++;
            if ((marks[j * n + Math.min(n - 1, i + r)] & bit) != 0) sides++;
            if ((marks[Math.max(0, j - r) * n + i] & bit) != 0) sides++;
            if ((marks[Math.min(n - 1, j + r) * n + i] & bit) != 0) sides++;
            return sides >= 3;
        }

        private void buildTables() {
            dev = new int[(n + 1) * (n + 1)];
            built = new int[(n + 1) * (n + 1)];
            for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
                int m = marks[j * n + i], k = (j + 1) * (n + 1) + i + 1;
                dev[k] = ((m & DEVELOPED) != 0 ? 1 : 0) + dev[k - 1] + dev[k - n - 1] - dev[k - n - 2];
                built[k] = ((m & (FOOT | LOT)) != 0 ? 1 : 0) + built[k - 1] + built[k - n - 1] - built[k - n - 2];
            }
        }

        private static int sum(int[] table, int n, int i1, int j1, int i2, int j2) {
            if (i1 > i2 || j1 > j2) return 0;
            int w = n + 1;
            return table[(j2 + 1) * w + i2 + 1] - table[j1 * w + i2 + 1] - table[(j2 + 1) * w + i1] + table[j1 * w + i1];
        }

        /** The near chunk and its halo, even when this plan spans several chunks. */
        private boolean local(int[] table, int i, int j) {
            int size = 16 / step;
            int a = (i - h) / size * size, b = (j - h) / size * size;
            int span = size + 2 * h - 1;
            return sum(table, n, a, b, Math.min(n - 1, a + span), Math.min(n - 1, b + span)) != 0;
        }

        /** Development on three sides, a fifth of the window, and at least one lot or footprint. */
        private boolean dense(int i, int j, int r) {
            int total = (2 * h + 1) * (2 * h + 1);
            int all = sum(dev, n, i - r, j - r, i + r, j + r);
            if (all * 5 < total || sum(built, n, i - r, j - r, i + r, j + r) == 0) return false;
            int sides = 0;
            if (sum(dev, n, i - r, j - r, i - 1, j - 1) > 0) sides++;
            if (sum(dev, n, i + 1, j - r, i + r, j - 1) > 0) sides++;
            if (sum(dev, n, i - r, j + 1, i - 1, j + r) > 0) sides++;
            if (sum(dev, n, i + 1, j + 1, i + r, j + r) > 0) sides++;
            return sides >= 3;
        }

        /** Median dry ground in the window, on a world-anchored stride, or MIN_VALUE when too little is dry. */
        private int dryGrade(int i, int j) {
            int r = h, stride = Math.max(1, r / 6);
            int[] values = new int[(2 * r + 1) * (2 * r + 1)];
            int count = 0;
            for (int b = j - r; b <= j + r; b++) {
                if (Math.floorMod(gz + b, stride) != 0) continue;
                for (int a = i - r; a <= i + r; a++) {
                    if (Math.floorMod(gx + a, stride) != 0 || (marks[b * n + a] & WATER) != 0) continue;
                    int l = land(a, b);
                    if (water(a, b) <= l) values[count++] = l;
                }
            }
            if (count < 3) return Integer.MIN_VALUE;
            Arrays.sort(values, 0, count);
            return values[count / 2];
        }

        private Fix decide(int cell) {
            int i = (cell & 15) + h, j = (cell >> 4) + h, m = marks[j * n + i];
            if ((m & WATER) != 0) return null;
            boolean evidence = (m & DEVELOPED) != 0;
            int bankRadius = (BANK + step - 1) / step;
            boolean bank = near(i, j, bankRadius, k -> (marks[k] & WATER) != 0);
            if (!evidence && (bank || (m & (BEACH | FOREST)) != 0)) return null;
            boolean park = corroborated(i, j, PARKLAND) && sum(dev, n, i - h, j - h, i + h, j + h) > 0;
            boolean wet = unmappedWater(i, j, true) != Integer.MIN_VALUE;
            if (!wet && ((m & ROAD) != 0 || bank || corroborated(i, j, BEACH))) return null;
            boolean rim = !wet && nearFalseWater(i, j, (RIM + step - 1) / step);
            if (!wet && !rim && (step != 1 || evidence || (m & (BEACH | GREEN)) != 0
                    || land(i, j) > EarthGenerator.SEA + 2 || !falseBeach(i, j))) return null;

            boolean plaza = false;
            if (!evidence && !park && !dense(i, j, h)) {
                boolean lawn = (m & GREEN) != 0;
                if (!lawn && !local(dev, i, j)) return null;
                if (district == null) district = new District(terrain, x0, z0);
                if (!district.developed(wx(i), wz(j), lawn)) return null;
                plaza = !lawn;
            }
            Block cover = plaza || (m & LOT) != 0 && (m & GREEN) == 0 ? ANDESITE : GRASS_BLOCK;
            boolean natural = !evidence && !plaza;
            int fullLand = land(i, j), fullWater = water(i, j);
            int floor = fullLand, top = fullWater, high = fullLand;
            if (lattice != null) {
                lattice();
                int k = farIndex(i, j);
                floor = Math.min(floor, latLand[k]);
                high = Math.max(high, latLand[k]);
                top = Math.max(top, latWater[k]);
            }
            if (wet) {
                int dry = dryGrade(i, j);
                int line = Math.max(high, top);
                int grade = Math.min(Math.max(line, dry), line + LIFT);
                return new Fix(grade, Math.min(floor, grade), Math.max(top, spill(i, j)), natural, cover);
            }
            // Extend only the sandy surface, never the grading radius.
            if (!rim) return new Fix(high, high, Integer.MIN_VALUE, natural, cover);
            int dry = dryGrade(i, j);
            int grade = dry > high + 1 ? Math.min(dry, high + LIFT) : high;
            // A footprint or lot on its own grade already covers any false sand.
            if (grade == high && evidence) return null;
            return new Fix(grade, Math.min(floor, grade) - 3, spill(i, j), natural, cover);
        }
    }

    /** Paved half-width in blocks, from the mapped class alone so every level marks the same street. */
    static double paved(String kind, double scale) {
        double metres = switch (kind) {
            case "motorway" -> 7.5;
            case "trunk", "primary" -> 6;
            case "secondary" -> 5;
            case "tertiary" -> 4;
            case "minor", "residential", "living_street", "unclassified" -> 3;
            case "service", "track" -> 2;
            default -> 1.15;
        };
        boolean kerb = switch (kind) {
            case "primary", "secondary", "tertiary", "minor", "residential", "living_street", "unclassified" -> true;
            default -> false;
        };
        return Math.clamp(metres / Math.clamp(scale, .55, 2.5), 1, 13) + (kerb ? 2 : 0);
    }

    private static boolean inside(CitySource.Building b, double x, double z) {
        boolean in = false;
        for (double[] ring : b.rings()) {
            int count = ring.length / 2;
            for (int a = 0, c = count - 1; a < count; c = a++) {
                double ax = ring[2 * a], az = ring[2 * a + 1], cx = ring[2 * c], cz = ring[2 * c + 1];
                if ((az > z) != (cz > z) && x < (cx - ax) * (z - az) / (cz - az) + ax) in = !in;
            }
        }
        return in;
    }
}

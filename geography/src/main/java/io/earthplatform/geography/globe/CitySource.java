package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static io.earthplatform.geography.globe.CityTile.EXTENT;
import static io.earthplatform.geography.globe.CityTiles.SIDE;

/** OpenFreeMap building footprints and street centre lines in continuous Earth block coordinates. */
public final class CitySource {
    public static final String ID = "openfreemap-v1";
    public static final String CREDIT = "OpenFreeMap © OpenMapTiles · © OpenStreetMap contributors (ODbL) · openstreetmap.org/copyright";
    // OpenFreeMap encodes z14 transport and building geometry with a 64-unit overlap.
    private static final int BUFFER = 64;
    private static final int ROAD_MARGIN = 18;
    private static final int WEST = 1, EAST = 2, NORTH = 4, SOUTH = 8;
    private static final int WORLD = SIDE * EXTENT;
    static final URI PLANET = URI.create("https://tiles.openfreemap.org/planet/");
    private final CityTiles tiles;
    private final GlobeProjection projection;
    private final boolean rich, uses;
    private final RegionLookup regions;
    private final RotatingCache<Long, Index> indices = new RotatingCache<>(24);
    private final ConcurrentHashMap<Long, CompletableFuture<Index>> inflight = new ConcurrentHashMap<>();
    private final RotatingCache<Long, List<CityTurbines.Pole>> poles = new RotatingCache<>(256);
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(indices::shed);

    /**
     * One outer ring and zero or more courtyards. Heights are metres above local ground. {@code use} is
     * {@link CityUse#UNKNOWN} and {@code kind} {@link CityKind#NONE} unless the source was asked for uses. A part split from a building keeps both of its parent.
     * {@code place} is the outline of the place of worship that a part is mapped as one of many of, or null. It is no building in the lists of a query.
     */
    public record Building(long id, List<double[]> rings, int height, int base, String colour, Building parent, CityUse use, CityKind kind, Building place) {
        public Building(long id, List<double[]> rings, int height, int base, String colour, Building parent, CityUse use, CityKind kind) {
            this(id, rings, height, base, colour, parent, use, kind, null);
        }
        public Building(long id, List<double[]> rings, int height, int base, String colour) {
            this(id, rings, height, base, colour, null);
        }
        public Building(long id, List<double[]> rings, int height, int base, String colour, Building parent) {
            this(id, rings, height, base, colour, parent, parent == null ? CityUse.UNKNOWN : parent.use, parent == null ? CityKind.NONE : parent.kind, parent == null ? null : parent.place);
        }
        public Building(long id, List<double[]> rings, int height, int base, String colour, Building parent, CityUse use) {
            this(id, rings, height, base, colour, parent, use, CityKind.NONE);
        }
        private Building with(CityUses.Found found) { return new Building(id, rings, height, base, colour, parent, found.use(), found.kind()); }
        private Building in(Building place) { return new Building(id, rings, height, base, colour, parent, place.use, place.kind, place); }
    }
    /**
     * Mapped road attributes. {@code direction} is -1, 0 or +1 along the segment from (x, z) to (endX, endZ).
     * {@code lanes}, {@code width} (metres) and {@code speedKph} are 0 when the map has no value.
     * {@code country} is a bundled English country name, empty when unknown. {@code urban} means mapped
     * buildings stand close to the segment in its source tile.
     */
    public record RoadInfo(int direction, boolean ramp, boolean expressway, int lanes, double width, int speedKph,
                           String subclass, String service, String country, boolean urban) {
        public RoadInfo {
            subclass = subclass == null ? "" : subclass;
            service = service == null ? "" : service;
            country = country == null ? "" : country;
        }
    }
    /** Geographic region lookup for a road segment midpoint, in degrees. Returns "" when unknown. */
    @FunctionalInterface
    public interface RegionLookup {
        String at(double latitude, double longitude);
    }
    /** {@code info} is null for sources built without a {@link RegionLookup} (legacy v1/v2 behaviour). */
    public record Road(double x, double z, double endX, double endZ, String kind, boolean dirt,
                       boolean bridge, boolean oneWay, int layer, double before, double after, RoadInfo info) {
        public Road(double x, double z, double endX, double endZ, String kind, boolean dirt,
                    boolean bridge, boolean oneWay, int layer, double before, double after) {
            this(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,before,after,null);
        }

        private Road withInfo(RoadInfo value) {
            return new Road(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,before,after,value);
        }

        private Road distances(double from, double to) {
            return new Road(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,from,to,info);
        }

        /** Identity for de-duplicating the same segment read from overlapping tiles. */
        private Road key() {
            // Allocation-free for legacy roads, whose info is null and whose non-bridge distances are 0.
            if (info == null && (!bridge || before == 0 && after == 0)) return this;
            return new Road(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,bridge ? 0 : before,bridge ? 0 : after,null);
        }

        // Total order over every field, so the winner never depends on which tile was read first.
        private static final Comparator<RoadInfo> RICHNESS = Comparator
                .comparing(RoadInfo::urban)
                .thenComparing(i -> !i.country.isEmpty())
                .thenComparing(RoadInfo::country)
                .thenComparingInt(RoadInfo::lanes)
                .thenComparingDouble(RoadInfo::width)
                .thenComparingInt(RoadInfo::speedKph)
                .thenComparingInt(RoadInfo::direction)
                .thenComparing(RoadInfo::ramp)
                .thenComparing(RoadInfo::expressway)
                .thenComparing(RoadInfo::subclass)
                .thenComparing(RoadInfo::service);

        private static RoadInfo richer(RoadInfo a, RoadInfo b) {
            if (a == null) return b;
            if (b == null) return a;
            return RICHNESS.compare(a, b) >= 0 ? a : b;
        }
    }
    public record Features(List<Building> buildings, List<Road> roads, CityWaterfront waterfront) {
        public Features {
            waterfront = waterfront == null ? CityWaterfront.EMPTY : waterfront;
        }

        public Features(List<Building> buildings, List<Road> roads) {
            this(buildings, roads, CityWaterfront.EMPTY);
        }
    }

    public CitySource(Path world, GlobeProjection projection, boolean online) {
        this(new CityTiles(world.resolve("cities").resolve(ID), PLANET, online), projection);
    }

    /** Adds {@link Road#info()} to every road. A null lookup leaves countries empty. */
    public CitySource(Path world, GlobeProjection projection, boolean online, RegionLookup regions) {
        this(world, projection, online, regions, false);
    }

    /** With {@code uses}, also reads the map's points of interest and land use for {@link Building#use()}. */
    public CitySource(Path world, GlobeProjection projection, boolean online, RegionLookup regions, boolean uses) {
        this(world, projection, online, regions, uses, false);
    }

    /** With {@code ruins} as well as {@code uses}, a building the map marks as one can have the use {@link CityUse#RUINS}. */
    public CitySource(Path world, GlobeProjection projection, boolean online, RegionLookup regions, boolean uses, boolean ruins) {
        this(new CityTiles(world.resolve("cities").resolve(ID), PLANET, online, uses, uses && ruins), projection, true, uses, regions);
    }

    CitySource(CityTiles tiles, GlobeProjection projection) {
        this(tiles, projection, false, false, null);
    }

    private CitySource(CityTiles tiles, GlobeProjection projection, boolean rich, boolean uses, RegionLookup regions) {
        this.tiles = tiles;
        this.uses = uses;
        this.projection = projection;
        this.rich = rich;
        this.regions = regions;
    }

    /** Read only tiles intersecting a near or zoomed view. Never called by a coarse preview. */
    public Features query(int x, int z, int width) {
        return query(x, z, width, false);
    }

    /**
     * Read only tiles intersecting the view, optionally populating {@link Features#waterfront()}
     * over {@code [x - 12, x + width + 12) × [z - 12, z + width + 12)} without extra tile downloads.
     */
    public Features query(int x, int z, int width, boolean detailed) {
        Map<Long, Building> buildings = new LinkedHashMap<>();
        Map<Road, Road> roads = new LinkedHashMap<>();
        List<CityWaterfront.TileSlice> waterfrontTiles = detailed ? new ArrayList<>(4) : null;
        CityWaterfront waterfront = read(x, z, width, buildings, roads, waterfrontTiles)
                ? CityWaterfront.of(x, z, width, projection, waterfrontTiles)
                : CityWaterfront.EMPTY;
        return new Features(List.copyOf(buildings.values()), List.copyOf(roads.values()), waterfront);
    }

    /**
     * The railway tracks on the ground near an area, if building uses are read too: the two ends of each straight piece, x and z
     * in turn. One near the edge of a tile can come twice.
     */
    public List<double[]> tracks(int x, int z, int width) {
        if (!uses) return List.of();
        // The tile next door can have a track as far as its overlap goes, and a little straighter. So every area has to see its copy.
        int margin = 4, out = margin + overlap(x + width / 2, z + width / 2), span = width + 2 * out;
        List<double[]> found = null;
        Set<Long> seen = new HashSet<>();
        for (int j = 0; j < span + 64; j += 64) for (int i = 0; i < span + 64; i += 64) {
            long key = tileAt(x - out + Math.min(i, span - 1) + .5, z - out + Math.min(j, span - 1) + .5);
            if (key == NOWHERE || !seen.add(key)) continue;
            Map<Long, List<double[]>> tracks = index(key).tracks;
            if (tracks.isEmpty()) continue;
            Set<double[]> own = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (int a = cell(x - margin); a <= cell(x + width + margin); a++) for (int b = cell(z - margin); b <= cell(z + width + margin); b++)
                for (double[] t : tracks.getOrDefault(key(a, b), List.of())) {
                    if (Math.max(t[0], t[2]) < x - margin || Math.min(t[0], t[2]) > x + width + margin
                            || Math.max(t[1], t[3]) < z - margin || Math.min(t[1], t[3]) > z + width + margin || !own.add(t)) continue;
                    if (found == null) found = new ArrayList<>();
                    found.add(t);
                }
        }
        return found == null ? List.of() : found;
    }

    /** Reads what is asked for, roads and waterfront only if there is a place for them. True if there is any waterfront. */
    private boolean read(int x, int z, int width, Map<Long, Building> buildings, Map<Road, Road> roads, List<CityWaterfront.TileSlice> waterfrontTiles) {
        if (width < 1 || width > 512) throw new IllegalArgumentException("City query size");
        Set<Long> seen = new HashSet<>();
        boolean any = read(x, z, width, ROAD_MARGIN, seen, buildings, roads, waterfrontTiles);
        // A building that only the edition next door has reaches in as far as that tile's overlap. So does that tile's own copy
        // of a road, and every chunk along the road has to see the same copies.
        if (uses) read(x, z, width, overlap(x + width / 2, z + width / 2) + (roads == null ? 0 : ROAD_MARGIN), seen, buildings, roads, null);
        return any;
    }

    /** How many blocks a tile's overlap is here, rounded well up. */
    private int overlap(int x, int z) {
        GeoPoint p = projection.tryGeographic(x + .5, z + .5);
        if (p == null || Math.abs(p.latitude()) > MercatorGrid.MAX_LATITUDE) return 0;
        double metres = 40075017 * Math.cos(Math.toRadians(p.latitude())) / SIDE / EXTENT * BUFFER;
        return (int) Math.min(512, Math.ceil(metres / projection.groundMetresPerBlock(x + .5, z + .5) * 1.1));
    }

    private boolean read(int x, int z, int width, int margin, Set<Long> seen, Map<Long, Building> buildings, Map<Road, Road> roads,
                         List<CityWaterfront.TileSlice> waterfrontTiles) {
        boolean anyWaterfront = false;
        // The grid also covers the two sides of a cut on the Dymaxion net. Never span the
        // rectangle between their geographic positions (which may be continents apart).
        // The tile's own overlap can be narrower than half a road near the poles.
        int span = width + 2 * margin;
        for (int j = 0; j < span + 64; j += 64) for (int i = 0; i < span + 64; i += 64) {
            double bx = x - margin + Math.min(i, span - 1) + .5;
            double bz = z - margin + Math.min(j, span - 1) + .5;
            long key = tileAt(bx, bz);
            if (key == NOWHERE || !seen.add(key)) continue;
            Index index = index(key);
            index.collect(x, z, width, buildings, roads);
            if (waterfrontTiles != null) {
                CityWaterfront.TileData data = index.waterfront();
                waterfrontTiles.add(new CityWaterfront.TileSlice(index.tx, index.ty, data));
                if (!data.isEmpty()) anyWaterfront = true;
            }
        }
        return anyWaterfront;
    }

    /** No tile's {@link #key}: a tile's row is never negative. */
    private static final long NOWHERE = -1;

    /** The key of the tile a block is in, or {@link #NOWHERE} where the map has none. */
    private long tileAt(double bx, double bz) {
        GeoPoint p = projection.tryGeographic(bx, bz);
        if (p == null || Math.abs(p.latitude()) > MercatorGrid.MAX_LATITUDE) return NOWHERE;
        int tx = projection instanceof MercatorGrid m ? (int) Math.floor(m.pixelX(bx, 14) / 256)
                : (int) Math.floor((p.longitude() + 180) * SIDE / 360);
        int ty = (int) Math.floor((.5 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(p.latitude()) / 2)) / (2 * Math.PI)) * SIDE);
        return ty < 0 || ty >= SIDE ? NOWHERE : key(tx, ty);
    }

    private Index index(long key) {
        Index index = indices.get(key);
        return index != null ? index : RotatingCache.singleFlight(inflight, key, () -> {
            Index result = indices.get(key);
            if (result == null) {
                result = new Index((int) (key >> 32), (int) key);
                indices.put(key, result);
            }
            return result;
        });
    }

    /**
     * What the map has near some ground, for asking about it and not for drawing it. Only the tiles within {@code reach} of the
     * ground are read. A building over their edges comes as each has it, so it can come twice, and one they all have whole
     * comes once. Beyond where the map goes, to the north and south, there is nothing.
     *
     * @param ground in blocks
     * @param reach how far from it buildings count, in blocks. Streets come from as far as one can be wide
     * @param waits whether to wait for tiles to be read or fetched. If not, one that is not in memory is a
     *              {@link MissingTerrainException} at once
     */
    public Features on(Rectangle2D ground, double reach, boolean waits) {
        Map<Long, Building> buildings = new LinkedHashMap<>();
        Map<Road, Road> roads = new LinkedHashMap<>();
        Rectangle2D near = round(ground, reach), beside = round(ground, ROAD_MARGIN);
        for (Index index : about(round(ground, Math.max(reach, ROAD_MARGIN)), waits)) {
            index.lots(near, lot -> buildings.putIfAbsent(lot.building.id, lot.building));
            index.roads(beside, roads);
        }
        return new Features(List.copyOf(buildings.values()), List.copyOf(roads.values()));
    }

    /**
     * The buildings of {@link #on}, each once and whole, as {@link #query} has them. Reads the tiles next to one that is cut at
     * its tile's edge too, so without {@code waits} it knows only those that were joined before.
     */
    public List<Building> wholeOn(Rectangle2D ground, double reach, boolean waits) {
        Map<Long, Building> buildings = new LinkedHashMap<>();
        Rectangle2D near = round(ground, reach);
        for (Index index : about(near, waits)) index.lots(near, lot -> {
            Building whole = lot.edges == 0 ? lot.building : index.whole(lot, waits);
            buildings.putIfAbsent(whole.id, whole);
        });
        return List.copyOf(buildings.values());
    }

    private static Rectangle2D round(Rectangle2D box, double by) {
        return new Rectangle2D.Double(box.getMinX() - by, box.getMinY() - by, box.getWidth() + 2 * by, box.getHeight() + 2 * by);
    }

    /** The tiles some ground lies in. */
    private List<Index> about(Rectangle2D box, boolean waits) {
        double minX = box.getMinX(), maxX = box.getMaxX(), minZ = box.getMinY(), maxZ = box.getMaxY(), step = 64;
        if (projection.isWebMercator()) {
            // Tiles end at the map's edge. Blocks go on, each worth less and less ground, so what is a few metres there is
            // millions of them.
            double edge = projection.worldWidthBlocks() / 2;
            minZ = Math.max(minZ, -edge);
            maxZ = Math.min(maxZ, edge);
            step = Math.min(step, projection.worldWidthBlocks() / SIDE);
        }
        // Not a number, or nothing left.
        if (!(minZ <= maxZ) || !(minX <= maxX) || !Double.isFinite(maxX - minX) || !Double.isFinite(maxZ - minZ)) return List.of();
        if ((maxX - minX) / step * ((maxZ - minZ) / step) > 1 << 20) throw new IllegalArgumentException("City query size");
        Set<Long> seen = new LinkedHashSet<>();
        int across = (int) Math.ceil((maxX - minX) / step), down = (int) Math.ceil((maxZ - minZ) / step);
        for (int j = 0; j <= down; j++) for (int i = 0; i <= across; i++) {
            long key = tileAt(Math.min(minX + i * step, maxX), Math.min(minZ + j * step, maxZ));
            if (key != NOWHERE) seen.add(key);
        }
        List<Index> found = new ArrayList<>(seen.size());
        for (long key : seen) {
            Index index = waits ? index(key) : indices.get(key);
            if (index == null) throw new MissingTerrainException("City tile " + (key >> 32) + "/" + (int) key + " is not in memory");
            found.add(index);
        }
        return found;
    }

    /** Only the buildings of {@link #query(int, int, int)}, for less work. */
    public List<Building> buildings(int x, int z, int width) {
        Map<Long, Building> buildings = new LinkedHashMap<>();
        read(x, z, width, buildings, null, null);
        return List.copyOf(buildings.values());
    }

    /** A wind turbine of the map: the middle of its foot, and the height the map gives it. */
    public record Turbine(long id, double latitude, double longitude, int height) {}

    /** The wind turbines whose foot is within so many blocks of a square, in one order. */
    public List<Turbine> turbines(int x, int z, int width, int reach) {
        List<Turbine> found = new ArrayList<>(0);
        Set<Long> seen = new HashSet<>();
        int span = width + 2 * reach;
        for (int j = 0; j < span + 64; j += 64) for (int i = 0; i < span + 64; i += 64) {
            GeoPoint p = projection.tryGeographic(x - reach + Math.min(i, span - 1) + .5, z - reach + Math.min(j, span - 1) + .5);
            if (p == null || Math.abs(p.latitude()) > MercatorGrid.MAX_LATITUDE) continue;
            int tx = (int) Math.floor((p.longitude() + 180) * SIDE / 360);
            int ty = (int) Math.floor((.5 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(p.latitude()) / 2)) / (2 * Math.PI)) * SIDE);
            if (ty < 0 || ty >= SIDE || !seen.add(CityTurbines.key(tx, ty))) continue;
            for (CityTurbines.Pole pole : poles(CityTurbines.key(tx, ty))) {
                double u = (pole.tx * (double) EXTENT + pole.x) / WORLD - .5, v = (pole.ty * (double) EXTENT + pole.y) / WORLD - .5;
                double latitude = Math.toDegrees(Math.atan(Math.sinh(-2 * Math.PI * v))), longitude = GeoPoint.wrapLongitude(u * 360);
                double[] at = projection.toBlock(latitude, longitude);
                // The world goes on past the 180th meridian. This is the copy by the square.
                if (at != null && projection.wrapsEastWest()) {
                    double around = projection.worldWidthBlocks();
                    at[0] += around*Math.rint((x + width/2.0 - at[0])/around);
                }
                if (at == null || at[0] < x - reach || at[1] < z - reach || at[0] >= x + width + reach || at[1] >= z + width + reach) continue;
                if (CityTurbines.turbine(pole, key -> tiles.at((int) (key >> 32), (int) key).tile(), this::poles))
                    found.add(new Turbine(pole.id(), latitude, longitude, pole.height));
            }
        }
        found.sort(Comparator.comparingLong(Turbine::id));
        return found;
    }

    private List<CityTurbines.Pole> poles(long key) {
        List<CityTurbines.Pole> known = poles.get(key);
        if (known != null) return known;
        int tx = (int) (key >> 32), ty = (int) key;
        List<CityTurbines.Pole> made = CityTurbines.poles(tx, ty, tiles.at(tx, ty).tile()), raced = poles.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    private static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    private double[] project(int tx, int ty, int[] line) {
        double[] result = new double[line.length];
        for (int i = 0; i < line.length; i += 2) {
            double x = (tx * (double) EXTENT + line[i]) / WORLD - .5;
            double z = (ty * (double) EXTENT + line[i + 1]) / WORLD - .5;
            if (projection.isWebMercator()) {
                result[i] = x * projection.worldWidthBlocks();
                result[i+1] = z * projection.worldWidthBlocks();
            } else {
                double[] block = projection.toBlock(Math.toDegrees(Math.atan(Math.sinh(-2 * Math.PI * z))),
                        GeoPoint.wrapLongitude(x * 360));
                result[i] = block[0];
                result[i+1] = block[1];
            }
        }
        return result;
    }

    private boolean jump(double[] points, int i, int j, int[] raw) {
        if (projection.isWebMercator()) return false;
        double metres = Math.hypot(raw[i] - raw[j], raw[i+1] - raw[j+1]) * (2 * Math.PI * MercatorGrid.RADIUS / WORLD);
        return Math.hypot(points[i] - points[j], points[i+1] - points[j+1]) > 3 * metres + 4;
    }

    private CityWaterfront.TileData buildWaterfront(int tx, int ty, CityTile tile) {
        if (tile == null || (tile.areas.isEmpty() && tile.strokes.isEmpty())) return CityWaterfront.TileData.EMPTY;
        List<CityWaterfront.Segment> segments = tile.strokes.isEmpty() ? List.of() : new ArrayList<>(tile.strokes.size());
        for (CityTile.Stroke stroke : tile.strokes) {
            double[] p = project(tx, ty, stroke.line());
            boolean pier = (stroke.flags() & CityWaterfront.PIER) != 0;
            double groundMetres = pier ? 1.5 : 4.0;
            double minRadius = pier ? 1.0 : 2.0;
            double maxRadius = pier ? 3.0 : 6.0;
            for (int i = 2; i < p.length; i += 2) {
                if (jump(p, i - 2, i, stroke.line())) continue;
                double x0 = p[i - 2], z0 = p[i - 1], x1 = p[i], z1 = p[i + 1];
                if (x0 == x1 && z0 == z1) continue;
                double scale = Math.clamp(projection.groundMetresPerBlock(0.5 * (x0 + x1), 0.5 * (z0 + z1)), 0.25, 4.0);
                double radius = Math.clamp(groundMetres / scale, minRadius, maxRadius);
                segments.add(new CityWaterfront.Segment(x0, z0, x1, z1, radius, stroke.flags()));
            }
        }
        return CityWaterfront.TileData.of(tile.areas, segments);
    }

    private static class Bin {
        final List<Lot> lots = new ArrayList<>();
        final List<Road> roads = new ArrayList<>();
    }
    /** {@code raw} is the footprint in its tile's grid, kept only when the source reads uses. {@code hidden} marks one of {@link CityTile#outlines}. */
    private record Lot(Building building, Rectangle2D bounds, int edges, CityTile.Building raw, boolean hidden) {
        List<CityTile.Building> alike(CityTile tile) { return hidden ? tile.outlines : tile.buildings; }
    }
    /** A place of worship of more ground than this, in square metres, is a precinct and not one house. */
    private static final int LARGEST_PLACE = 40000;
    /** What a hidden outline is that is no place of worship. */
    private static final Building NO_PLACE = new Building(0, List.of(), 0, 0, "");
    private static final double URBAN_RADIUS = 64;
    private static final int URBAN_BUILDINGS = 4;
    private record Piece(int x, int z, Lot lot) {}

    /** One tile's copy of a building on or near its edge, with its reach in the tile's own grid. Only for a source that reads uses. */
    private static final class Copy {
        static final Comparator<Copy> ORDER = Comparator.<Copy>comparingInt(c -> c.ty).thenComparingInt(c -> c.tx)
                .thenComparingInt(c -> c.west).thenComparingInt(c -> c.north).thenComparingInt(c -> c.east).thenComparingInt(c -> c.south)
                .thenComparing(c -> c.lot.raw.rings().getFirst(), Arrays::compare)
                // Parts that stand on each other can have one outline.
                .thenComparingInt(c -> c.lot.raw.base()).thenComparingInt(c -> c.lot.raw.height())
                .thenComparing(c -> c.lot.raw.colour(), Comparator.nullsFirst(Comparator.naturalOrder()));
        final int tx, ty, west, north, east, south;
        final Lot lot;
        final CityUses uses;
        final String edition;

        Copy(int tx, int ty, Lot lot, CityUses uses, String edition) {
            this.tx = tx;
            this.ty = ty;
            this.lot = lot;
            this.uses = uses;
            this.edition = edition;
            int[] b = reach(lot.raw);
            west = b[0]; north = b[1]; east = b[2]; south = b[3];
        }

        /**
         * Whether this copy is the building as it was mapped: no tile cut it, and its middle is in this tile, so of several
         * whole copies one is chosen. If any tile holds a building whole, the one with its middle does.
         */
        boolean whole() {
            return west > -BUFFER && north > -BUFFER && east < EXTENT + BUFFER && south < EXTENT + BUFFER
                    && west + east >= 0 && west + east < 2 * EXTENT && north + south >= 0 && north + south < 2 * EXTENT;
        }
        /** Whether nothing of another copy sticks out, give or take the rounding. */
        boolean covers(Copy c) {
            int dx = (c.tx - tx) * EXTENT, dz = (c.ty - ty) * EXTENT;
            return c.west + dx >= west - 2 && c.north + dz >= north - 2 && c.east + dx <= east + 2 && c.south + dz <= south + 2;
        }
        boolean owns() { return west < EXTENT && east > 0 && north < EXTENT && south > 0; }
         public boolean equals(Object o) { return o instanceof Copy c && tx == c.tx && ty == c.ty && ORDER.compare(this, c) == 0; }
         public int hashCode() { return 31 * (31 * tx + ty) + west; }
    }

    private final class Index {
        final int tx, ty;
        final String edition;
        final CityUses evidence;
        final Map<Long, Bin> bins = new HashMap<>();
        // Building centres by 64-block cell, for a bounded 3×3 neighbourhood count per road segment.
        final Map<Long, double[]> centres = new HashMap<>();
        /** Straight pieces of railway by the 64-block cells they may cross. */
        final Map<Long, List<double[]>> tracks = new HashMap<>();
        final ConcurrentHashMap<Lot, Building> stitched = new ConcurrentHashMap<>();
        /** The places of worship that hidden outlines are, or {@link #NO_PLACE}. */
        final ConcurrentHashMap<CityTile.Building, Building> places = new ConcurrentHashMap<>();
        private CityTile rawTile;
        private volatile CityWaterfront.TileData waterfrontData;

        Index(int tx, int ty) {
            this.tx = tx;
            this.ty = ty;
            CityTiles.Snapshot snapshot = tiles.at(tx, ty);
            edition = snapshot.edition();
            CityTile tile = snapshot.tile();
            evidence = tile.uses;
            if (!tile.areas.isEmpty() || !tile.strokes.isEmpty()) rawTile = tile;
            else waterfrontData = CityWaterfront.TileData.EMPTY;
            for (var b : tile.buildings) {
                Lot lot = lot(tx, ty, b, false);
                if (lot != null) {
                    // A copy that lies wholly on a neighbour's ground can be a mere piece of the building, and any query that meets it
                    // reads that neighbour too.
                    if (!uses || onOwnGround(lot)) insert(lot.bounds, lot, null);
                    if (rich) centre(lot.bounds.getCenterX(), lot.bounds.getCenterY());
                }
            }
            for (int[] line : tile.tracks) {
                double[] p = project(tx, ty, line);
                for (int i = 2; i < p.length; i += 2) {
                    if (jump(p, i - 2, i, line)) continue;
                    double[] piece = {p[i-2], p[i-1], p[i], p[i+1]};
                    for (int a = cell(Math.min(piece[0], piece[2])); a <= cell(Math.max(piece[0], piece[2])); a++)
                        for (int b = cell(Math.min(piece[1], piece[3])); b <= cell(Math.max(piece[1], piece[3])); b++)
                            tracks.computeIfAbsent(key(a, b), k -> new ArrayList<>()).add(piece);
                }
            }
            for (var r : tile.roads) {
                double[] p = project(tx, ty, r.line());
                // Distance from a bridge's abutments, across bends. A clip edge is not an
                // abutment. Keep the full deck height through the tile's overlap.
                double before = r.bridge() && clipped(r.line(), 0) ? 100 : 0;
                double after = r.bridge() && clipped(r.line(), p.length-2) ? 100 : 0;
                if (r.bridge()) for (int i = 2; i < p.length; i += 2)
                    if (!jump(p, i-2, i, r.line())) after += Math.hypot(p[i]-p[i-2], p[i+1]-p[i-1]);
                for (int i = 2; i < p.length; i += 2) {
                    if (jump(p, i - 2, i, r.line())) continue;
                    double x = p[i-2], z = p[i-1], u = p[i], v = p[i+1];
                    if (x == u && z == v) continue;
                    double span = r.bridge() ? Math.hypot(u-x, v-z) : 0;
                    after -= span;
                    RoadInfo info = rich ? info(tx, ty, r, p, i) : null;
                    Road road = new Road(x, z, u, v, r.kind(), r.dirt(), r.bridge(), r.oneWay(), r.layer(),
                            Math.min(100, before), Math.clamp(after, 0, 100), info);
                    before += span;
                    // Divide long diagonals for indexing, but preserve the original geometry for markings.
                    int steps = (int) Math.ceil(Math.max(Math.abs(x-u), Math.abs(z-v)) / 64);
                    for (int a = 0; a < steps; a++) {
                        double px = x + (u-x) * a / steps, pz = z + (v-z) * a / steps;
                        double qx = x + (u-x) * (a+1) / steps, qz = z + (v-z) * (a+1) / steps;
                        insert(new Rectangle2D.Double(Math.min(px,qx)-18, Math.min(pz,qz)-18,
                                Math.abs(px-qx)+36, Math.abs(pz-qz)+36), null, road);
                    }
                }
            }
        }

        private void centre(double x, double z) {
            long k = key(cell(x), cell(z));
            double[] a = centres.get(k);
            if (a == null) a = new double[5];
            else if ((int) a[0] * 2 + 3 > a.length) a = Arrays.copyOf(a, a.length * 2);
            int n = (int) a[0]++;
            a[1 + 2 * n] = x;
            a[2 + 2 * n] = z;
            centres.put(k, a);
        }

        private boolean urban(double x, double z) {
            int found = 0;
            for (int i = cell(x) - 1; i <= cell(x) + 1; i++) for (int j = cell(z) - 1; j <= cell(z) + 1; j++) {
                double[] a = centres.get(key(i, j));
                if (a == null) continue;
                for (int n = 0; n < (int) a[0]; n++)
                    if (Math.hypot(a[1 + 2 * n] - x, a[2 + 2 * n] - z) <= URBAN_RADIUS && ++found >= URBAN_BUILDINGS) return true;
            }
            return false;
        }

        private RoadInfo info(int tx, int ty, CityTile.Road r, double[] p, int i) {
            CityTile.Tags t = r.tags();
            String country = "";
            if (regions != null) {
                // Midpoint of the original Mercator segment, so a Dymaxion cut can't move it.
                int[] l = r.line();
                double rx = (l[i-2] + l[i]) / 2.0, rz = (l[i-1] + l[i+1]) / 2.0;
                double wx = (tx * (double) EXTENT + rx) / WORLD - .5, wz = (ty * (double) EXTENT + rz) / WORLD - .5;
                String name = regions.at(Math.toDegrees(Math.atan(Math.sinh(-2 * Math.PI * wz))),
                        GeoPoint.wrapLongitude(wx * 360));
                country = name == null ? "" : name;
            }
            return new RoadInfo(t.direction(), t.ramp(), t.expressway(), t.lanes(), t.width(), t.speedKph(),
                    t.subclass(), t.service(), country, urban((p[i-2] + p[i]) / 2, (p[i-1] + p[i+1]) / 2));
        }

        CityWaterfront.TileData waterfront() {
            CityWaterfront.TileData cached = waterfrontData;
            if (cached != null) return cached;
            synchronized (this) {
                if (waterfrontData != null) return waterfrontData;
                CityWaterfront.TileData built = buildWaterfront(tx, ty, rawTile);
                waterfrontData = built;
                rawTile = null;
                return built;
            }
        }

        void insert(Rectangle2D box, Lot lot, Road road) {
            for (int i = cell(box.getMinX()); i <= cell(box.getMaxX()); i++)
                for (int j = cell(box.getMinY()); j <= cell(box.getMaxY()); j++) {
                    Bin bin = bins.computeIfAbsent(key(i, j), k -> new Bin());
                    if (lot != null) bin.lots.add(lot);
                    else bin.roads.add(road);
                }
        }

        void collect(int x, int z, int width, Map<Long, Building> buildings, Map<Road, Road> roads) {
            for (int i = cell(x); i <= cell(x + width - 1); i++) for (int j = cell(z); j <= cell(z + width - 1); j++) {
                Bin bin = bins.get(key(i, j));
                if (bin == null) continue;
                for (Lot lot : bin.lots) {
                    if (!lot.bounds.intersects(x-1, z-1, width+2, width+2)) continue;
                    Building b = lot.building;
                    if (lot.edges != 0 || uses) b = whole(lot, true);
                    buildings.putIfAbsent(b.id, b);
                }
                if (roads != null) for (Road r : bin.roads) {
                    if (Math.max(r.x, r.endX) < x-18 || Math.min(r.x, r.endX) > x+width+18 ||
                            Math.max(r.z, r.endZ) < z-18 || Math.min(r.z, r.endZ) > z+width+18) continue;
                    if (!r.bridge) roads.merge(r.key(), r, (a,b) -> a.info == b.info ? a : a.withInfo(Road.richer(a.info, b.info)));
                    else roads.merge(r.key(), r, (a,b) -> a.distances(Math.min(a.before, b.before),
                            Math.min(a.after, b.after)).withInfo(Road.richer(a.info, b.info)));
                }
            }
        }

        /** Every footprint of this tile that reaches into a rectangle, some more than once. */
        void lots(Rectangle2D box, java.util.function.Consumer<Lot> found) {
            for (Bin bin : within(box)) for (Lot lot : bin.lots) if (lot.bounds.getMaxX() >= box.getMinX() && lot.bounds.getMinX() <= box.getMaxX()
                    && lot.bounds.getMaxY() >= box.getMinY() && lot.bounds.getMinY() <= box.getMaxY()) found.accept(lot);
        }

        void roads(Rectangle2D box, Map<Road, Road> roads) {
            for (Bin bin : within(box)) for (Road r : bin.roads)
                roads.merge(r.key(), r, (a, b) -> a.info == b.info ? a : a.withInfo(Road.richer(a.info, b.info)));
        }

        private List<Bin> within(Rectangle2D box) {
            List<Bin> found = new ArrayList<>();
            for (int i = cell(box.getMinX()); i <= cell(box.getMaxX()); i++) for (int j = cell(box.getMinY()); j <= cell(box.getMaxY()); j++) {
                Bin bin = bins.get(key(i, j));
                if (bin != null) found.add(bin);
            }
            return found;
        }

        /** A footprint cut at this tile's edge with the rest of it from the tiles next door. */
        Building whole(Lot lot, boolean waits) {
            Building known = stitched.get(lot);
            if (known != null) return known;
            if (!waits) throw new MissingTerrainException("A building over the edge of city tile " + tx + "/" + ty + " is not joined yet");
            Building made = join(lot);
            Building other = stitched.putIfAbsent(lot, made);
            return other == null ? made : other;
        }

        // Read a neighbour only for a footprint crossing a tile edge. MVT's overlap makes
        // the same building share positive area, unlike adjoining houses along a party wall.
        Building join(Lot lot) {
            if (!uses) return joinAsAsked(lot);
            List<Copy> copies = new ArrayList<>();
            Building whole = joined(new Copy(tx, ty, lot, evidence, edition), copies);
            Building place = place(whole, copies);
            return place == null ? whole : whole.in(place);
        }

        /**
         * The place of worship a part belongs to: the hidden outline that has most of its ground, or null. It is looked for in every tile that has
         * some of the part, so it is the same whichever of them asks.
         */
        private Building place(Building part, List<Copy> copies) {
            Building best = null;
            for (Copy copy : copies) {
                CityTile tile = tiles.at(copy.tx, copy.ty).tile();
                for (CityTile.Building raw : tile.outlines) {
                    int[] r = reach(raw);
                    if (r[0] >= copy.east || r[2] <= copy.west || r[1] >= copy.south || r[3] <= copy.north) continue;
                    Building found = places.get(raw);
                    if (found == null) {
                        Lot lot = lot(copy.tx, copy.ty, raw, true);
                        if (lot != null) found = joined(new Copy(copy.tx, copy.ty, lot, copy.uses, copy.edition), new ArrayList<>());
                        // By a point, not by the land it stands on. The first part can have the very same outline, so the place has an id of its own.
                        boolean holy = found != null && found.use == CityUse.WORSHIP && found.kind != CityKind.NONE && squareMetres(found) <= LARGEST_PLACE;
                        found = holy ? new Building(~found.id, found.rings, found.height, 0, found.colour, null, found.use, found.kind) : NO_PLACE;
                        places.put(raw, found);
                    }
                    if (found == NO_PLACE || best != null && best.id <= found.id) continue;
                    Area shared = area(part.rings);
                    double all = size(shared);
                    shared.intersect(area(found.rings));
                    if (2 * size(shared) >= all) best = found;
                }
            }
            return best;
        }

        private long squareMetres(Building whole) {
            double[] outline = whole.rings.getFirst();
            // Measure at the whole footprint's centre: this lot's own centre depends on the side that asked.
            double west = outline[0], east = west, north = outline[1], south = north;
            for (int i = 2; i < outline.length; i += 2) {
                west = Math.min(west, outline[i]);
                east = Math.max(east, outline[i]);
                north = Math.min(north, outline[i + 1]);
                south = Math.max(south, outline[i + 1]);
            }
            double scale = projection.groundMetresPerBlock((west + east) / 2, (north + south) / 2);
            return Math.round(areaSize(outline) / 2 * scale * scale);
        }

        /** The whole footprint is known only now, so this is where its use is decided, whether or not joining changed it. {@code from} gets the copies it was read from. */
        private Building joined(Copy own, List<Copy> from) {
            Lot lot = own.lot;
            List<Copy> copies = own.whole() && lot.edges == 0 ? List.of(own) : copies(own);
            Copy owner = copies.stream().filter(Copy::whole).min(Copy.ORDER).orElse(null);
            // Uses are read from where the owner reaches, or a point beside the building could count from one side only.
            if (owner != null && !owner.equals(own)) copies = owner.lot.edges == 0 ? List.of(owner) : copies(owner);
            copies = copies.stream().sorted(Copy.ORDER).toList();
            from.addAll(copies);
            // Were a tile cut closer than the usual overlap, another copy would reach further.
            if (owner != null) {
                Copy most = owner;
                if (!copies.stream().allMatch(most::covers)) owner = null;
            }
            Building whole = owner != null ? owner.lot.building : union(copies);
            long squareMetres = squareMetres(whole);
            var pieces = copies.stream().map(c -> new CityUses.Piece(c.tx, c.ty, c.lot.raw.rings(), c.uses)).toList();
            CityUses.Found found = CityUses.of(pieces, squareMetres, whole.height, whole.base, whole.base == 0 && whole.height <= CityUse.TALLEST_RUIN);
            // The roof of a temple, mapped as a part of its own, needs what is under it.
            if (found.use() == CityUse.RUINS && copies.stream().anyMatch(this::carries)) found = CityUses.of(pieces, squareMetres, whole.height, whole.base, false);
            return whole.with(found);
        }

        /** Whether a raised part of a building is mapped over a copy. */
        private boolean carries(Copy copy) {
            for (var part : tiles.at(copy.tx, copy.ty).tile().buildings)
                if (part.base() > 0 && over(part, copy.lot.raw)) return true;
            return false;
        }

        /** Every copy of a building in the tiles about it, itself first, found over the edges each copy crosses. */
        private List<Copy> copies(Copy first) {
            List<Copy> found = new ArrayList<>(4);
            found.add(first);
            Map<Long, BitSet> matched = new HashMap<>();
            for (int k = 0; k < found.size() && k < 64; k++) {
                Copy copy = found.get(k);
                for (int edge = WEST; edge <= SOUTH; edge <<= 1) {
                    if ((copy.lot.edges & edge) == 0) continue;
                    int dx = edge == WEST ? -1 : edge == EAST ? 1 : 0, dz = edge == NORTH ? -1 : edge == SOUTH ? 1 : 0;
                    int u = copy.tx + dx, v = copy.ty + dz;
                    if (v < 0 || v >= SIDE || Math.abs(u - first.tx) > 2 || Math.abs(v - first.ty) > 2) continue;
                    // Also a tile saved from another edition of the map: were it left out, the building would have two owners.
                    CityTiles.Snapshot neighbour = tiles.at(u, v);
                    BitSet seen = matched.computeIfAbsent(key(u, v), n -> new BitSet());
                    var candidates = copy.lot.alike(neighbour.tile());
                    for (int i = 0; i < candidates.size(); i++) {
                        var other = candidates.get(i);
                        if (seen.get(i) || !touches(other.rings().getFirst(), dx, dz)
                                || !sameBuilding(copy, other, neighbour, dx, dz)) continue;
                        Lot part = lot(u, v, other, copy.lot.hidden);
                        if (part == null) continue;
                        seen.set(i);
                        Copy made = new Copy(u, v, part, neighbour.tile().uses, neighbour.edition());
                        if (!found.contains(made)) found.add(made);
                    }
                }
            }
            return found;
        }

        /**
         * Whether a footprint of the tile next door is the same building as a copy. In one edition of the map its height, base and
         * colour are the same in every tile. Between two editions they can have changed, so there the ground decides. Parts that
         * stand on each other share it too, so those are paired off.
         */
        private boolean sameBuilding(Copy copy, CityTile.Building other, CityTiles.Snapshot neighbour, int dx, int dz) {
            if (copy.edition.equals(neighbour.edition())) return change(copy.lot.raw, other) == 0 && sameGround(copy.lot.raw, other, dx, dz);
            if (!sameGround(copy.lot.raw, other, dx, dz)) return false;
            // Always from the northern or western tile, so that both sides get the same pairs.
            var mine = copy.lot.alike(tiles.at(copy.tx, copy.ty).tile());
            var next = copy.lot.alike(neighbour.tile());
            return dx + dz > 0 ? paired(mine, next, copy.lot.raw, other, dx, dz) : paired(next, mine, other, copy.lot.raw, -dx, -dz);
        }

        /** Reads a building that no tile holds whole from its parts, always in the same order so the result is the same to the last bit. */
        private Building union(List<Copy> copies) {
            // A copy that only repeats a neighbour's ground can't be seen from there, and adds nothing.
            List<Copy> parts = copies.stream().filter(Copy::owns).toList();
            if (parts.isEmpty()) parts = copies;
            Copy first = parts.getFirst();
            Building house = first.lot.building;
            if (parts.size() == 1) return house;
            Area merged = new Area();
            for (Copy part : parts) merged.add(area(part.lot.building.rings));
            double unit = first.lot.bounds.getWidth() / Math.max(1, first.east - first.west);
            List<double[]> rings = new ArrayList<>();
            // Cutting at a tile's overlap rounds the ends of the cut, which leaves small kinks and slits where it was.
            for (double[] ring : outlines(merged)) if (areaSize(ring) > 8 * unit * unit) rings.add(straightened(ring, .75 * unit));
            return rings.isEmpty() ? house : new Building(identity(area(rings).getBounds2D(), house.height, house.base),
                    rings, house.height, house.base, house.colour);
        }

        /** The join of styles before streets-v4: what comes out can depend on the tile that asks. Saved worlds keep it. */
        private Building joinAsAsked(Lot lot) {
            Building house = lot.building;
            Area merged = area(house.rings);
            boolean changed = false;
            // A corner lot can turn south only after crossing east. Follow each overlapping
            // fragment's own edges, bounded even for a malformed, world-spanning polygon.
            ArrayDeque<Piece> queue = new ArrayDeque<>();
            queue.add(new Piece(tx, ty, lot));
            Map<Long, BitSet> matched = new HashMap<>();
            int remaining = 64;
            while (!queue.isEmpty() && remaining-- > 0) {
                Piece piece = queue.remove();
                for (int edge = WEST; edge <= SOUTH; edge <<= 1) {
                    if ((piece.lot.edges & edge) == 0) continue;
                    int dx = edge == WEST ? -1 : edge == EAST ? 1 : 0;
                    int dz = edge == NORTH ? -1 : edge == SOUTH ? 1 : 0;
                    int u = piece.x + dx, v = piece.z + dz;
                    if (v < 0 || v >= SIDE || Math.abs(u-tx) > 2 || Math.abs(v-ty) > 2) continue;
                    CityTiles.Snapshot neighbour = tiles.at(u, v);
                    if (!edition.equals(neighbour.edition())) continue;
                    BitSet seen = matched.computeIfAbsent(key(u,v), k -> new BitSet());
                    var candidates = neighbour.tile().buildings;
                    for (int i = 0; i < candidates.size(); i++) {
                        if (seen.get(i)) continue;
                        var other = candidates.get(i);
                        if (other.height() != house.height || other.base() != house.base ||
                                !Objects.equals(other.colour(), house.colour)) continue;
                        if (!touches(other.rings().getFirst(), dx, dz)) continue;
                        Lot part = lot(u, v, other, false);
                        if (part == null || !piece.lot.bounds.intersects(part.bounds)) continue;
                        if (u == tx && v == ty && Arrays.equals(part.building.rings.getFirst(), house.rings.getFirst())) continue;
                        Area next = area(part.building.rings);
                        Area same = new Area(next);
                        same.intersect(merged);
                        if (same.isEmpty()) continue;
                        seen.set(i);
                        queue.add(new Piece(u, v, part));
                        if (!Arrays.equals(part.building.rings.getFirst(), house.rings.getFirst())) {
                            merged.add(next);
                            changed = true;
                        }
                    }
                }
            }
            if (!changed) return house;
            List<double[]> rings = outlines(merged);
            return rings.isEmpty() ? house : new Building(identity(merged.getBounds2D(), house.height, house.base),
                    rings, house.height, house.base, house.colour);
        }
    }

    /** Whether a footprint covers any of the ground its own tile answers for, and not just of the overlap. */
    private static boolean onOwnGround(Lot lot) {
        if (lot.edges == 0) return true;
        Area ground = area(shifted(lot.raw, 0, 0));
        ground.intersect(new Area(new Rectangle2D.Double(0, 0, EXTENT, EXTENT)));
        return !ground.isEmpty();
    }

    private static boolean clipped(int[] line, int i) {
        return line[i] <= -BUFFER || line[i] >= EXTENT + BUFFER ||
                line[i+1] <= -BUFFER || line[i+1] >= EXTENT + BUFFER;
    }

    private static boolean touches(int[] ring, int dx, int dz) {
        boolean x = dx == 0, z = dz == 0;
        for (int i = 0; i < ring.length; i += 2) {
            x |= dx > 0 ? ring[i] <= BUFFER : ring[i] >= EXTENT - BUFFER;
            z |= dz > 0 ? ring[i+1] <= BUFFER : ring[i+1] >= EXTENT - BUFFER;
        }
        return x && z;
    }

    /** How far two mapped buildings differ: not at all, in height or colour, or in whether they stand on the ground. */
    private static int change(CityTile.Building a, CityTile.Building b) {
        if ((a.base() == 0) != (b.base() == 0)) return 2;
        return a.height() == b.height() && a.base() == b.base() && Objects.equals(a.colour(), b.colour()) ? 0 : 1;
    }

    /** Two buildings on the same ground in neighbouring tiles, by their place in each. */
    private record Pair(int a, int b, int change, long apart, long bases) {
        /** The most alike first, from the ground up. Any two pairs differ in the last two. */
        static final Comparator<Pair> ORDER = Comparator.comparingInt(Pair::change).thenComparingLong(Pair::apart)
                .thenComparingLong(Pair::bases).thenComparingInt(Pair::a).thenComparingInt(Pair::b);
    }

    /**
     * Whether two buildings on the same ground go together, of all that share it in two tiles from different editions. The most
     * alike are taken first. Of parts that stand on each other only one goes with a building next door, but both arms of a U do.
     */
    private static boolean paired(List<CityTile.Building> as, List<CityTile.Building> bs, CityTile.Building a, CityTile.Building b, int dx, int dz) {
        List<Pair> pairs = new ArrayList<>();
        BitSet seenA = new BitSet(), seenB = new BitSet();
        ArrayDeque<Integer> open = new ArrayDeque<>();
        int wantedA = place(as, a), wantedB = place(bs, b);
        // A tile that was fetched anew since the copy was read.
        if (wantedA < 0 || wantedB < 0) return change(a, b) == 0;
        seenA.set(wantedA);
        open.add(wantedA);
        while (!open.isEmpty()) {
            int i = open.remove();
            for (int j = 0; j < bs.size(); j++) {
                if (seenB.get(j) || !sameGround(as.get(i), bs.get(j), dx, dz)) continue;
                seenB.set(j);
                for (int k = 0; k < as.size(); k++) {
                    var p = as.get(k);
                    var q = bs.get(j);
                    if (!sameGround(p, q, dx, dz)) continue;
                    pairs.add(new Pair(k, j, change(p, q), Math.abs((long) p.base() - q.base()) + Math.abs((long) p.height() - q.height()),
                            (long) p.base() + q.base()));
                    if (!seenA.get(k)) { seenA.set(k); open.add(k); }
                }
            }
        }
        pairs.sort(Pair.ORDER);
        List<Pair> taken = new ArrayList<>();
        for (Pair p : pairs) {
            if (taken.stream().anyMatch(t -> t.a == p.a && stacked(bs.get(t.b), bs.get(p.b)) || t.b == p.b && stacked(as.get(t.a), as.get(p.a)))) continue;
            taken.add(p);
            if (p.a == wantedA && p.b == wantedB) return true;
        }
        return false;
    }

    /** Where a building is in its tile, which may have been read again. */
    private static int place(List<CityTile.Building> all, CityTile.Building b) {
        for (int i = 0; i < all.size(); i++) {
            var c = all.get(i);
            if (c == b || change(c, b) == 0 && Arrays.deepEquals(c.rings().toArray(), b.rings().toArray())) return i;
        }
        return -1;
    }

    /** Whether two buildings of one tile stand on each other. Pieces that are alike and lap over are one, as within an edition. */
    private static boolean stacked(CityTile.Building a, CityTile.Building b) {
        return change(a, b) != 0 && shares(a, b, false);
    }

    /** Whether some of a part lies over the ground of a building in the same tile, courtyards of either left out. */
    private static boolean over(CityTile.Building part, CityTile.Building under) {
        int[] p = reach(part), q = reach(under);
        return p[0] < q[2] && q[0] < p[2] && p[1] < q[3] && q[1] < p[3] && shares(part, under, true);
    }

    /** @param half whether half of the first is enough too, however thin that is */
    private static boolean shares(CityTile.Building a, CityTile.Building b, boolean half) {
        Area shared = area(shifted(a, 0, 0));
        double all = half ? size(shared) : 0;
        shared.intersect(area(shifted(b, 0, 0)));
        Rectangle2D box = shared.getBounds2D();
        // More than the rounding of a wall.
        return half && all > 0 && 2 * size(shared) >= all || size(shared) > 2 * SLIVER * Math.hypot(box.getWidth(), box.getHeight());
    }

    /** Anything thinner in a tile's grid, some 60 cm a unit, can be nothing but rounding. */
    private static final int SLIVER = 3;

    /** West, north, east and south. */
    private static int[] reach(CityTile.Building b) {
        int[] r = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (int[] ring : b.rings()) for (int i = 0; i < ring.length; i += 2) {
            r[0] = Math.min(r[0], ring[i]); r[1] = Math.min(r[1], ring[i+1]);
            r[2] = Math.max(r[2], ring[i]); r[3] = Math.max(r[3], ring[i+1]);
        }
        return r;
    }

    /**
     * Whether two footprints from neighbouring tiles are the same building: where both tiles have the map, each has to cover
     * at least half of what the other does. Or one is an arm that the cut parted from the rest, which lies on the other's ground
     * almost wholly. A house next door shares a wall, or a sliver where the cut was rounded. Both have to cross the edge, so that
     * each finds the other, and nothing that ends inside its tile comes between them.
     */
    private static boolean sameGround(CityTile.Building a, CityTile.Building b, int dx, int dz) {
        int[] p = reach(a), q = reach(b);
        if (dx > 0 ? p[2] <= EXTENT || q[0] >= 0 : dx < 0 ? p[0] >= 0 || q[2] <= EXTENT
                : dz > 0 ? p[3] <= EXTENT || q[1] >= 0 : p[1] >= 0 || q[3] <= EXTENT) return false;
        int ox = dx * EXTENT, oz = dz * EXTENT;
        if (q[0] + ox >= p[2] || q[2] + ox <= p[0] || q[1] + oz >= p[3] || q[3] + oz <= p[1]) return false;
        double west = Math.max(0, dx) * EXTENT - BUFFER, east = Math.min(0, dx) * EXTENT + EXTENT + BUFFER;
        double north = Math.max(0, dz) * EXTENT - BUFFER, south = Math.min(0, dz) * EXTENT + EXTENT + BUFFER;
        Area both = new Area(new Rectangle2D.Double(west, north, east - west, south - north));
        Area first = area(shifted(a, 0, 0)), second = area(shifted(b, ox, oz));
        first.intersect(both);
        second.intersect(both);
        double larger = Math.max(size(first), size(second)), smaller = Math.min(size(first), size(second));
        Rectangle2D arm = (size(first) < size(second) ? first : second).getBounds2D();
        first.intersect(second);
        double shared = size(first);
        if (larger > 0 && shared * 2 >= larger) return true;
        // Sizes count double, so this is an average width.
        return shared >= .9 * smaller && smaller > 2 * SLIVER * Math.hypot(arm.getWidth(), arm.getHeight());
    }

    private static List<double[]> shifted(CityTile.Building b, int dx, int dz) {
        List<double[]> rings = new ArrayList<>(b.rings().size());
        for (int[] ring : b.rings()) {
            double[] line = new double[ring.length];
            for (int i = 0; i < ring.length; i += 2) {
                line[i] = ring[i] + dx;
                line[i+1] = ring[i+1] + dz;
            }
            rings.add(line);
        }
        return rings;
    }

    /** Twice an area, with its holes taken off. */
    private static double size(Area area) {
        double value = 0, x = 0, z = 0, startX = 0, startZ = 0;
        double[] xy = new double[6];
        for (var it = area.getPathIterator(null); !it.isDone(); it.next()) {
            int kind = it.currentSegment(xy);
            if (kind == PathIterator.SEG_CLOSE) { xy[0] = startX; xy[1] = startZ; }
            if (kind == PathIterator.SEG_MOVETO) { startX = xy[0]; startZ = xy[1]; }
            else value += x * xy[1] - xy[0] * z;
            x = xy[0]; z = xy[1];
        }
        return Math.abs(value);
    }

    /** A ring without the points that lie on the line between their neighbours, give or take. */
    private static double[] straightened(double[] ring, double slack) {
        double[] out = new double[ring.length];
        int n = 0, last = ring.length - 2;
        for (int i = 0; i < ring.length; i += 2) {
            double x = ring[i], z = ring[i+1];
            double px = n == 0 ? ring[last] : out[n-2], pz = n == 0 ? ring[last+1] : out[n-1];
            int next = i == last ? 0 : i + 2;
            double qx = i == last && n > 0 ? out[0] : ring[next], qz = i == last && n > 0 ? out[1] : ring[next+1];
            double dx = qx - px, dz = qz - pz, len = dx*dx + dz*dz, t = len == 0 ? 0 : ((x-px)*dx + (z-pz)*dz) / len;
            // Nor the same point twice, as where two cuts meet.
            if (t > 0 && t < 1 && Math.hypot(x - px - t*dx, z - pz - t*dz) < slack || Math.hypot(x - px, z - pz) < slack / 100
                    || i == last && Math.hypot(x - qx, z - qz) < slack / 100) continue;
            out[n++] = x;
            out[n++] = z;
        }
        return n >= 6 ? Arrays.copyOf(out, n) : ring;
    }

    private static int cell(double x) { return (int) Math.floor(x / 64); }

    private Lot lot(int tx, int ty, CityTile.Building b, boolean hidden) {
        List<double[]> rings = new ArrayList<>(b.rings().size());
        int edges = 0;
        Rectangle2D box = null;
        for (int[] line : b.rings()) {
            double[] p = project(tx, ty, line);
            for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
                if (jump(p, i, j, line)) return null;
                if (box == null) box = new Rectangle2D.Double(p[i], p[i+1], 0, 0);
                else box.add(p[i], p[i+1]);
                if (line[i] < 0) edges |= WEST;
                if (line[i] > EXTENT) edges |= EAST;
                if (line[i+1] < 0) edges |= NORTH;
                if (line[i+1] > EXTENT) edges |= SOUTH;
            }
            rings.add(p);
        }
        if (box == null || box.isEmpty() || box.getWidth() > 4096 || box.getHeight() > 4096) return null;
        Building house = new Building(identity(box, b.height(), b.base()), rings, b.height(), b.base(), b.colour());
        return new Lot(house, box, edges, uses ? b : null, hidden);
    }

    private static long identity(Rectangle2D b, int h, int base) {
        long id = key((int) Math.round(b.getCenterX() * 16), (int) Math.round(b.getCenterY() * 16));
        id = 31 * id + Math.round(b.getWidth() * 16);
        id = 31 * id + Math.round(b.getHeight() * 16);
        return 31 * (31 * id + h) + base;
    }

    private static Area area(List<double[]> rings) {
        Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (double[] ring : rings) {
            path.moveTo(ring[0], ring[1]);
            for (int i = 2; i < ring.length; i += 2) path.lineTo(ring[i], ring[i+1]);
            path.closePath();
        }
        return new Area(path);
    }

    private static List<double[]> outlines(Area area) {
        List<double[]> rings = new ArrayList<>();
        double[] xy = new double[6], line = new double[32];
        int n = 0;
        for (var it = area.getPathIterator(null); !it.isDone(); it.next()) {
            if (it.currentSegment(xy) == PathIterator.SEG_CLOSE) {
                if (n >= 6) rings.add(Arrays.copyOf(line, n));
                n = 0;
            } else {
                if (n == line.length) line = Arrays.copyOf(line, n * 2);
                line[n++] = xy[0];
                line[n++] = xy[1];
            }
        }
        // java.awt Area writes inner contours first. Put the largest contour first.
        rings.sort(Comparator.comparingDouble(CitySource::areaSize).reversed());
        return rings;
    }

    private static double areaSize(double[] ring) {
        double value = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j=i, i+=2)
            value += ring[i]*ring[j+1] - ring[j]*ring[i+1];
        return Math.abs(value);
    }
}

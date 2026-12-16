package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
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
    static final int BUFFER = 64;
    private static final int ROAD_MARGIN = 18;
    private static final int WEST = 1, EAST = 2, NORTH = 4, SOUTH = 8;
    private static final int WORLD = SIDE * EXTENT;
    private static final URI PLANET = URI.create("https://tiles.openfreemap.org/planet/");

    @FunctionalInterface
    interface Snapshots {
        CityTiles.Snapshot at(int x, int y);
    }

    private final Snapshots tiles;
    private final GlobeProjection projection;
    private final boolean rich;
    private final boolean urban;
    private final boolean v5;
    private final RegionLookup regions;
    private final RotatingCache<Long, Index> indices = new RotatingCache<>(24);
    private final ConcurrentHashMap<Long, CompletableFuture<Index>> inflight = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(indices::shed);

    public enum Use { WORSHIP, CIVIC, SHED, NAVE, DRUM, DOME, LANTERN, ATTRACTION, OTHER, RUINS }
    /** A positive use match. A nonzero radius locates the shared crossing in projected blocks. */
    public record Architecture(Use use, double x, double z, double radius) {}

    /** Roof measurements for a verified V5 landmark crossing a tile boundary. Rise is in metres. */
    public record LandmarkRoof(String shape, int rise) {}

    /** The two original, complete V5 parts share the lower part's source ID. */
    public record Podium(long platformSourceId, boolean platform) {}

    /** A complete outline has no surviving vector-tile cut edge. Full details require an interior match. */
    public record BuildingShape(long sourceId, boolean pyramid, boolean complete, Architecture architecture,
                                BuildingDetails details, LandmarkRoof landmarkRoof, boolean shopfront, Podium podium,
                                TowerFacets facets) {
        public BuildingShape(long sourceId, boolean pyramid, boolean complete, Architecture architecture,
                             BuildingDetails details, LandmarkRoof landmarkRoof, boolean shopfront, Podium podium) {
            this(sourceId, pyramid, complete, architecture, details, landmarkRoof, shopfront, podium, null);
        }
        public BuildingShape(long sourceId, boolean pyramid, boolean complete, Architecture architecture,
                             BuildingDetails details, LandmarkRoof landmarkRoof, boolean shopfront) {
            this(sourceId, pyramid, complete, architecture, details, landmarkRoof, shopfront, null);
        }
        public BuildingShape(long sourceId, boolean pyramid, boolean complete, Architecture architecture,
                             BuildingDetails details, LandmarkRoof landmarkRoof) {
            this(sourceId, pyramid, complete, architecture, details, landmarkRoof, false);
        }
        public BuildingShape(long sourceId, boolean pyramid, boolean complete, Architecture architecture,
                             BuildingDetails details) {
            this(sourceId, pyramid, complete, architecture, details, null);
        }
        public BuildingShape(long sourceId, boolean pyramid, boolean complete, Architecture architecture) {
            this(sourceId, pyramid, complete, architecture, null);
        }
        public BuildingShape(long sourceId, boolean pyramid, boolean complete) {
            this(sourceId, pyramid, complete, null);
        }
    }
    /** One outer ring and zero or more courtyards. Heights are metres above local ground. */
    public record Building(long id, List<double[]> rings, int height, int base, String colour, Building parent,
                           BuildingShape shape) {
        public Architecture architecture() { return shape == null ? null : shape.architecture(); }
        /** Null unless this original, unbuffered footprint has a unique Overture match. */
        public BuildingDetails details() { return shape == null ? null : shape.details(); }
        public Building(long id, List<double[]> rings, int height, int base, String colour, Building parent) {
            this(id, rings, height, base, colour, parent, null);
        }
        public Building(long id, List<double[]> rings, int height, int base, String colour) {
            this(id, rings, height, base, colour, null);
        }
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

    /** Original path ends on a map cut. Zero is unknown, -1 is disagreement between tiles.
     * Keep all 32 bits of the unwrapped Mercator column, the z14 row and four side bits. */
    public record RoadCuts(long start, long end) {
        public RoadCuts {
            if (start == 0 && end == 0 || !valid(start) || !valid(end))
                throw new IllegalArgumentException("Invalid road cuts");
        }

        private static boolean valid(long value) {
            if (value == 0 || value == -1) return true;
            long sides = value & 15;
            return value >>> 50 == 0 && sides != 0 && (sides & (WEST|EAST)) != (WEST|EAST)
                    && (sides & (NORTH|SOUTH)) != (NORTH|SOUTH);
        }

        public boolean sharesEdge(boolean first, RoadCuts other, boolean otherFirst) {
            long a = first ? start : end, b = otherFirst ? other.start : other.end;
            return a > 0 && b > 0 && a >>> 4 == b >>> 4 && (a & b & 15) != 0;
        }

        private static long merge(long a, long b) {
            if (a == 0) return b;
            // Once two tiles disagree, no further observation can resolve the conflict.
            return b == 0 || a == b ? a : -1;
        }

        private static RoadCuts merge(RoadCuts a, RoadCuts b) {
            if (a == null) return b;
            if (b == null || a == b) return a;
            long start = merge(a.start, b.start), end = merge(a.end, b.end);
            if (start == a.start && end == a.end) return a;
            if (start == b.start && end == b.end) return b;
            return new RoadCuts(start, end);
        }
    }

    /** {@code info} is null for sources built without a {@link RegionLookup} (legacy v1/v2 behaviour). */
    public record Road(double x, double z, double endX, double endZ, String kind, boolean dirt,
                       boolean bridge, boolean oneWay, int layer, double before, double after, RoadInfo info,
                       RoadCuts cuts) {
        public Road(double x, double z, double endX, double endZ, String kind, boolean dirt,
                    boolean bridge, boolean oneWay, int layer, double before, double after, RoadInfo info) {
            this(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,before,after,info,null);
        }

        public Road(double x, double z, double endX, double endZ, String kind, boolean dirt,
                    boolean bridge, boolean oneWay, int layer, double before, double after) {
            this(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,before,after,null);
        }

        private Road withInfo(RoadInfo value) {
            return new Road(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,before,after,value,cuts);
        }

        private Road distances(double from, double to) {
            if (from == before && to == after) return this;
            return new Road(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,from,to,info,cuts);
        }

        /** Identity for de-duplicating the same segment read from overlapping tiles. */
        private Road key() {
            // Allocation-free for legacy roads, whose info is null and whose non-bridge distances are 0.
            if (info == null && cuts == null && (!bridge || before == 0 && after == 0)) return this;
            return new Road(x,z,endX,endZ,kind,dirt,bridge,oneWay,layer,bridge ? 0 : before,bridge ? 0 : after,null);
        }

        private static Road merge(Road a, Road b) {
            if (a == b) return a; // Repeated bins of one source segment.
            RoadCuts cuts = RoadCuts.merge(a.cuts, b.cuts);
            if (cuts != a.cuts) a = new Road(a.x,a.z,a.endX,a.endZ,a.kind,a.dirt,a.bridge,a.oneWay,
                    a.layer,a.before,a.after,a.info,cuts);
            if (a.bridge)
                a = a.distances(Math.min(a.before, b.before), Math.min(a.after, b.after));
            if (a.info == b.info) return a;
            RoadInfo info = richer(a.info, b.info);
            return info == a.info ? a : a.withInfo(info);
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
        this(new CityTiles(world.resolve("cities").resolve(ID), PLANET, online), projection, true, regions);
    }

    /** V4 urban data uses the same saved tile bytes and source pin as earlier city styles. */
    public CitySource(Path world, GlobeProjection projection, boolean online, RegionLookup regions, boolean urban) {
        this(new CityTiles(world.resolve("cities").resolve(ID), PLANET, online, urban), projection, true, regions, urban);
    }

    /** Only V5 reads Overture snapshots. The OpenFreeMap tile and its edition remain authoritative. */
    public CitySource(Path world, GlobeProjection projection, boolean online, RegionLookup regions,
                      boolean urban, boolean overture) {
        this(new CityTiles(world.resolve("cities").resolve(ID), PLANET, online, urban,
                urban && overture ? new OvertureSnapshots(world, online) : null)::at,
                projection, true, regions, urban, urban && overture);
    }

    CitySource(CityTiles tiles, GlobeProjection projection) {
        this(tiles, projection, false, null);
    }

    private CitySource(CityTiles tiles, GlobeProjection projection, boolean rich, RegionLookup regions) {
        this(tiles, projection, rich, regions, false);
    }

    private CitySource(CityTiles tiles, GlobeProjection projection, boolean rich, RegionLookup regions, boolean urban) {
        this(tiles::at, projection, rich, regions, urban);
    }

    CitySource(Snapshots tiles, GlobeProjection projection, boolean rich, RegionLookup regions, boolean urban) {
        this(tiles, projection, rich, regions, urban, false);
    }

    CitySource(Snapshots tiles, GlobeProjection projection, boolean rich, RegionLookup regions,
               boolean urban, boolean v5) {
        this.v5 = v5;
        this.urban = urban;
        this.tiles = tiles;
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
        if (width < 1 || width > 512) throw new IllegalArgumentException("City query size");
        Map<Long, Building> buildings = new LinkedHashMap<>();
        Map<Road, Road> roads = new LinkedHashMap<>();
        Set<Long> seen = new HashSet<>();
        List<CityWaterfront.TileSlice> waterfrontTiles = detailed ? new ArrayList<>(4) : null;
        boolean anyWaterfront = false;
        Map<Long, Index> queried = urban ? new LinkedHashMap<>() : null;
        // The grid also covers the two sides of a cut on the Dymaxion net. Never span the
        // rectangle between their geographic positions (which may be continents apart).
        // The tile's own overlap can be narrower than half a road near the poles.
        int span = width + 2 * ROAD_MARGIN;
        for (int j = 0; j < span + 64; j += 64) for (int i = 0; i < span + 64; i += 64) {
            double bx = x - ROAD_MARGIN + Math.min(i, span - 1) + .5;
            double bz = z - ROAD_MARGIN + Math.min(j, span - 1) + .5;
            GeoPoint p = projection.tryGeographic(bx, bz);
            if (p == null || Math.abs(p.latitude()) > MercatorGrid.MAX_LATITUDE) continue;
            int tx = projection instanceof MercatorGrid m ? (int) Math.floor(m.pixelX(bx, 14) / 256)
                    : (int) Math.floor((p.longitude() + 180) * SIDE / 360);
            int ty = (int) Math.floor((.5 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(p.latitude()) / 2)) / (2 * Math.PI)) * SIDE);
            if (ty < 0 || ty >= SIDE) continue;
            long key = key(tx, ty);
            if (!seen.add(key)) continue;
            Index index = indices.get(key);
            if (index == null) index = RotatingCache.singleFlight(inflight, key, () -> {
                Index result = indices.get(key);
                if (result == null) {
                    result = new Index(tx, ty);
                    indices.put(key, result);
                }
                return result;
            });
            if (urban) queried.put(key, index);
            else index.collect(x, z, width, buildings, roads, null, null);
            if (detailed) {
                CityWaterfront.TileData data = index.waterfront();
                waterfrontTiles.add(new CityWaterfront.TileSlice(tx, ty, data));
                if (!data.isEmpty()) anyWaterfront = true;
            }
        }
        if (urban) {
            Set<Fragment> visible = new HashSet<>();
            List<HaloLot> halo = new ArrayList<>();
            for (Index index : queried.values()) index.collect(x, z, width, buildings, roads, visible, halo);
            if (!halo.isEmpty()) {
                Set<Fragment> haloDone = new HashSet<>();
                for (HaloLot candidate : halo) {
                    Fragment frag = candidate.index.fragment(candidate.lot.index);
                    if (visible.contains(frag) || !haloDone.add(frag)) continue;
                    if (candidate.lot.edges == 0) {
                        buildings.putIfAbsent(candidate.lot.building.id, candidate.lot.building);
                        continue;
                    }
                    Joined restricted = candidate.index.join(candidate.lot, queried);
                    boolean overlapsVisible = false;
                    for (Fragment member : restricted.fragments) {
                        haloDone.add(member);
                        if (visible.contains(member)) overlapsVisible = true;
                    }
                    if (!overlapsVisible) buildings.putIfAbsent(restricted.building.id, restricted.building);
                }
            }
        }
        CityWaterfront waterfront = detailed && anyWaterfront
                ? CityWaterfront.of(x, z, width, projection, waterfrontTiles)
                : CityWaterfront.EMPTY;
        return new Features(List.copyOf(buildings.values()), List.copyOf(roads.values()), waterfront);
    }

    private static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    private int tileX(int u) { return projection.isWebMercator() ? u : Math.floorMod(u, SIDE); }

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
            boolean waterway = (stroke.flags() & CityWaterfront.WATERWAY) != 0;
            double groundMetres = waterway ? 1.0 : pier ? 1.5 : 4.0;
            double minRadius = waterway ? 0.75 : pier ? 1.0 : 2.0;
            double maxRadius = waterway ? 2.0 : pier ? 3.0 : 6.0;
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
    private record Lot(int index, Building building, Rectangle2D bounds, int edges, List<double[]> cuts,
                       LandmarkRoof candidate, boolean hasEdgeRecord) {
        Lot marked(Podium podium, TowerFacets facets) {
            BuildingShape s = building.shape;
            BuildingShape shape = new BuildingShape(s.sourceId, s.pyramid, s.complete, s.architecture, s.details,
                    s.landmarkRoof, s.shopfront, podium, facets);
            Building marked = new Building(building.id, building.rings, building.height, building.base,
                    building.colour, building.parent, shape);
            return new Lot(index, marked, bounds, edges, cuts, candidate, hasEdgeRecord);
        }
    }
    private record Fragment(int tx, int ty, int index) {}
    private record Joined(Building building, List<Fragment> fragments) {}
    private record HaloLot(Index index, Lot lot) {}
    private static final double URBAN_RADIUS = 64;
    private static final int URBAN_BUILDINGS = 4;
    private record Piece(int x, int z, Lot lot) {}

    private final class Index {
        final int tx, ty;
        final String edition;
        final Map<Long, Bin> bins = new HashMap<>();
        // Building centres by 64-block cell, for a bounded 3×3 neighbourhood count per road segment.
        final Map<Long, double[]> centres = new HashMap<>();
        final ConcurrentHashMap<Lot, Joined> stitched = new ConcurrentHashMap<>();
        private CityTile rawTile;
        private volatile CityWaterfront.TileData waterfrontData;

        Index(int tx, int ty) {
            this.tx = tx;
            this.ty = ty;
            CityTiles.Snapshot snapshot = tiles.at(tx, ty);
            edition = snapshot.edition();
            CityTile tile = snapshot.tile();
            if (!tile.areas.isEmpty() || !tile.strokes.isEmpty()) rawTile = tile;
            else waterfrontData = CityWaterfront.TileData.EMPTY;
            Map<CityTile.Building, CityStructures.Part> parts = urban ? tile.structures(ty) : Map.of();
            // As in CityStructures.classify, measure in the source tile, independent of projection.
            double metres = 0;
            // Classify complete sets before spatial partitioning or render-ID deduplication.
            boolean grouped = !tile.podiums.isEmpty() || !tile.towerStarts.isEmpty();
            Lot[] pending = urban && v5 && grouped ? new Lot[tile.buildings.size()] : null;
            if (urban && v5 && (!tile.shops.isEmpty() || !tile.passages.isEmpty() || pending != null)) {
                double mercator = (1 - 2 * (ty + .5) / SIDE) * Math.PI;
                metres = 2 * Math.PI * MercatorGrid.RADIUS / WORLD / Math.cosh(mercator);
            }
            for (int i = 0; i < tile.buildings.size(); i++) {
                var b = tile.buildings.get(i);
                // Each snapshot indexes its own building list, including buffered copies.
                BuildingDetails details = urban ? snapshot.details().get(i) : null;
                CityPoints.Shop shop = metres == 0 ? null : tile.shops.get(b);
                Lot lot = lot(tx, ty, i, b, parts.get(b), details, shop != null && shop.fits(b, metres));
                if (pending == null) indexLot(lot);
                else pending[i] = lot;
            }
            if (pending != null) {
                for (var match : tile.podiums) {
                    int p = match.platform(), t = match.tower();
                    if (!match.fits(metres) || parts.containsKey(tile.buildings.get(p))
                            || parts.containsKey(tile.buildings.get(t))) continue;
                    Lot platform = pending[p], tower = pending[t];
                    if (!eligible(platform) || !eligible(tower)
                            || !CityPodiums.compatible(platform.building.details(), tower.building.details())) continue;
                    long id = platform.building.shape.sourceId;
                    pending[p] = platform.marked(new Podium(id, true), null);
                    pending[t] = tower.marked(new Podium(id, false), null);
                }
                if (!tile.towerStarts.isEmpty()) markFacets(tile, pending, parts, metres);
                for (Lot lot : pending) indexLot(lot);
            }
            for (var r : tile.roads) indexRoad(r, project(tx, ty, r.line()));
            if (urban && v5) for (var passage : tile.passages) {
                var road = passage.road();
                double[] p = segment(road.line(), metres, 3, 16);
                if (p != null && segment(passage.approach(), metres, 6, Double.POSITIVE_INFINITY) != null
                        && segment(passage.departure(), metres, 6, Double.POSITIVE_INFINITY) != null)
                    indexRoad(road, p);
            }
        }

        private static void markFacets(CityTile tile, Lot[] lots, Map<CityTile.Building, CityStructures.Part> parts,
                                       double metres) {
            Set<Long> seen = new HashSet<>(), collisions = new HashSet<>();
            for (Lot lot : lots) if (lot != null && !seen.add(lot.building.id)) collisions.add(lot.building.id);
            groups:
            for (int start : tile.towerStarts) {
                List<Building> projected = new ArrayList<>(5);
                for (int i = start; i < start + 5; i++) {
                    Lot lot = lots[i];
                    var original = tile.buildings.get(i);
                    if (!eligible(lot) || collisions.contains(lot.building.id) || parts.containsKey(original)
                            || tile.shops.containsKey(original) || lot.building.shape.podium != null) continue groups;
                    projected.add(lot.building);
                }
                TowerFacets facets = TowerFacets.fit(tile.buildings.subList(start, start + 5), projected, metres);
                if (facets != null)
                    for (int i = start; i < start + 5; i++) lots[i] = lots[i].marked(null, facets);
            }
        }

        private void indexLot(Lot lot) {
            if (lot == null) return;
            insert(lot.bounds, lot, null);
            if (rich) centre(lot.bounds.getCenterX(), lot.bounds.getCenterY());
        }

        private static boolean eligible(Lot lot) {
            if (lot == null || lot.edges != 0 || !lot.cuts.isEmpty() || lot.candidate != null) return false;
            BuildingShape s = lot.building.shape;
            return s != null && s.complete && !s.pyramid && s.architecture == null && s.landmarkRoof == null;
        }

        // Every link must survive projection. A cut or sub-block arm can leave a false abutment.
        private double[] segment(int[] line, double metres, double min, double max) {
            double length = Math.hypot(line[2] - line[0], line[3] - line[1]) * metres;
            if (length < min || length > max) return null;
            double[] p = project(tx, ty, line);
            double span = Math.hypot(p[2] - p[0], p[3] - p[1]);
            return Double.isFinite(span) && span >= 1 && !jump(p, 0, 2, line) ? p : null;
        }

        private long roadCut(int[] line, int i, int inward) {
            int x = line[i], z = line[i+1], lo = -BUFFER, hi = EXTENT + BUFFER;
            if (x < lo || x > hi || z < lo || z > hi) return 0;
            int sides = 0;
            if (x == lo && line[inward] > lo) sides |= WEST;
            if (x == hi && line[inward] < hi) sides |= EAST;
            if (z == lo && line[inward+1] > lo) sides |= NORTH;
            if (z == hi && line[inward+1] < hi) sides |= SOUTH;
            return sides == 0 ? 0 : ((Integer.toUnsignedLong(tx) * SIDE + ty) << 4) | sides;
        }

        private void indexRoad(CityTile.Road r, double[] p) {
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
                RoadCuts cuts = null;
                if (urban && v5) {
                    long start = i == 2 ? roadCut(r.line(), 0, 2) : 0;
                    long end = i == p.length-2 ? roadCut(r.line(), i, i-2) : 0;
                    if (start != 0 || end != 0) cuts = new RoadCuts(start, end);
                }
                Road road = new Road(x, z, u, v, r.kind(), r.dirt(), r.bridge(), r.oneWay(), r.layer(),
                        Math.min(100, before), Math.clamp(after, 0, 100), info, cuts);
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

        Fragment fragment(int index) { return new Fragment(tileX(tx), ty, index); }

        private Joined stitch(Lot lot) {
            Joined cached = stitched.get(lot);
            if (cached != null) return cached;
            Joined made = join(lot, null);
            Joined raced = stitched.putIfAbsent(lot, made);
            return raced == null ? made : raced;
        }

        void collect(int x, int z, int width, Map<Long, Building> buildings, Map<Road, Road> roads,
                     Set<Fragment> visible, List<HaloLot> halo) {
            int minBinX = cell(x), maxBinX = cell(x + width - 1);
            int minBinZ = cell(z), maxBinZ = cell(z + width - 1);
            int margin = urban ? CityWaterfront.HALO : 0;
            for (int i = cell(x - margin); i <= cell(x + width - 1 + margin); i++)
                for (int j = cell(z - margin); j <= cell(z + width - 1 + margin); j++) {
                Bin bin = bins.get(key(i, j));
                if (bin == null) continue;
                boolean coreBin = i >= minBinX && i <= maxBinX && j >= minBinZ && j <= maxBinZ;
                for (Lot lot : bin.lots) {
                    int reach = urban ? CityWaterfront.HALO : 1;
                    if (!lot.bounds.intersects(x-reach, z-reach, width+2*reach, width+2*reach)) continue;
                    boolean actual = coreBin && lot.bounds.intersects(x-1, z-1, width+2, width+2);
                    if (urban && !actual) {
                        halo.add(new HaloLot(this, lot));
                        continue;
                    }
                    Building b = lot.building;
                    if (lot.edges != 0) {
                        Joined joined = stitch(lot);
                        b = joined.building;
                        if (visible != null) visible.addAll(joined.fragments);
                    } else if (visible != null) {
                        visible.add(fragment(lot.index));
                    }
                    buildings.putIfAbsent(b.id, b);
                }
                // Enlarged building bins must not enlarge or reorder the original road query.
                if (!coreBin) continue;
                for (Road r : bin.roads) {
                    if (Math.max(r.x, r.endX) < x-18 || Math.min(r.x, r.endX) > x+width+18 ||
                            Math.max(r.z, r.endZ) < z-18 || Math.min(r.z, r.endZ) > z+width+18) continue;
                    roads.merge(r.key(), r, Road::merge);
                }
            }
        }

        // Read a neighbour only for a footprint crossing a tile edge. MVT's overlap makes
        // the same building share positive area, unlike adjoining houses along a party wall.
        Joined join(Lot lot, Map<Long, Index> queried) {
            BuildingShape shape = lot.building.shape;
            return join(lot, queried, shape != null && (shape.pyramid() || shape.architecture() != null));
        }

        private Joined join(Lot lot, Map<Long, Index> queried, boolean sameSourceOnly) {
            Building house = lot.building;
            Area merged = area(house.rings);
            BuildingShape shape = house.shape;
            long sourceId = shape == null ? 0 : shape.sourceId();
            boolean mixed = false;
            boolean pyramid = shape != null && shape.pyramid();
            Architecture architecture = house.architecture();
            Lot whole = shape != null && shape.complete() ? lot : null;
            Lot neighbourLot = lot;
            List<double[]> cuts = new ArrayList<>(lot.cuts);
            boolean changed = false;
            List<Fragment> fragments = new ArrayList<>(4);
            fragments.add(fragment(lot.index));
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
                    // Context never fetches a neighbour solely to complete a halo footprint.
                    if (queried != null && !queried.containsKey(key(tileX(u), v))) continue;
                    CityTiles.Snapshot neighbour = tiles.at(u, v);
                    if (!edition.equals(neighbour.edition())) continue;
                    BitSet seen = matched.computeIfAbsent(key(u,v), k -> new BitSet());
                    var candidates = neighbour.tile().buildings;
                    for (int i = 0; i < candidates.size(); i++) {
                        if (seen.get(i)) continue;
                        var other = candidates.get(i);
                        if (other.height() != house.height || other.base() != house.base ||
                                !Objects.equals(other.colour(), house.colour)) continue;
                        // OpenFreeMap groups ordinary rings by tags. The group ID can change across tiles.
                        boolean different = urban && other.sourceId() != sourceId;
                        if (sameSourceOnly && different) continue;
                        if (!touches(other.rings().getFirst(), dx, dz)) continue;
                        Lot part = lot(u, v, i, other, urban ? neighbour.tile().structures(v).get(other) : null,
                                v5 ? neighbour.details().get(i) : null, false);
                        if (part == null || !piece.lot.bounds.intersects(part.bounds)) continue;
                        if (u == tx && v == ty && Arrays.equals(part.building.rings.getFirst(), house.rings.getFirst())) continue;
                        Area next = area(part.building.rings);
                        Area same = new Area(next);
                        same.intersect(merged);
                        if (same.isEmpty()) continue;
                        Architecture evidence = part.building.architecture();
                        if (!sameSourceOnly && (other.pyramid() || evidence != null)) {
                            // A POI may first appear around a corner. Discard any mixed union and
                            // its visible members before following only this source's fragments.
                            if (mixed) return join(lot, queried, true);
                            sameSourceOnly = true;
                            if (different) continue;
                        }
                        mixed |= different;
                        seen.set(i);
                        fragments.add(new Fragment(tileX(u), v, i));
                        queue.add(new Piece(u, v, part));
                        if (part.building.shape != null && part.building.shape.complete()
                                && (whole == null || Arrays.compare(part.building.rings.getFirst(),whole.building.rings.getFirst()) < 0)) whole=part;
                        neighbourLot = part;
                        cuts.addAll(part.cuts);
                        pyramid |= other.pyramid();
                        if (evidence != null && (architecture == null || evidence.radius() > architecture.radius()))
                            architecture = evidence;
                        if (!Arrays.equals(part.building.rings.getFirst(), house.rings.getFirst())) {
                            merged.add(next);
                            changed = true;
                        }
                    }
                }
            }
            List<Fragment> members = List.copyOf(fragments);
            // Rounded clip endpoints can add slivers. The same exact copy check that
            // preserves original vertices also gates roof measurements on both paths.
            Lot original = lot.cuts.isEmpty() ? lot : neighbourLot;
            Lot copy = original == lot ? neighbourLot : lot;
            boolean exact = v5 && members.size() == 2 && original.cuts.isEmpty()
                    && original.bounds.equals(merged.getBounds2D()) && clippedCopy(original, copy);
            // Only unrestricted joins may carry measurements, even when both tiles are in the halo.
            boolean checkRoof = exact && queried == null && !mixed && original.candidate != null;
            if (shape != null && pyramid && whole != null) {
                // Prefer an existing uncut outline to the union of its buffered duplicates.
                // Quantizing a clipped end can leave a tiny false cut on an otherwise whole
                // monument. The complete source polygon already supplies every real edge.
                BuildingShape monument = new BuildingShape(shape.sourceId(), true, true);
                if (checkRoof && whole == original) monument = withLandmarkRoof(monument, original, copy);
                Building result = new Building(landmarkIdentity(identity(whole.bounds,house.height,house.base),monument),
                        whole.building.rings,house.height,house.base,house.colour,null,monument);
                return new Joined(result, members);
            }
            if (!changed && !mixed && (shape == null || pyramid == shape.pyramid())
                    && Objects.equals(architecture, house.architecture())) return new Joined(house, members);
            // Real joins, including courtyards and multi-tile cuts, keep the full union.
            List<double[]> rings = exact ? original.building.rings : outlines(merged);
            // Mixed groups have no single source ID, regardless of the starting tile.
            BuildingShape joinedShape = shape == null && !mixed ? null : new BuildingShape(mixed ? 0 : sourceId,
                    pyramid, exact || complete(rings, cuts), pyramid ? null : architecture);
            if (checkRoof) joinedShape = withLandmarkRoof(joinedShape, original, copy);
            long id = landmarkIdentity(identity(merged.getBounds2D(), house.height, house.base), joinedShape);
            Building result = rings.isEmpty() ? house : new Building(id, rings, house.height, house.base, house.colour, null, joinedShape);
            return new Joined(result, members);
        }
    }

    // The join already requires equal editions, heights, bases and colours. A clipped tile may
    // lack the owner's local role, but must never supply a competing role or its own record.
    private static BuildingShape withLandmarkRoof(BuildingShape result, Lot original, Lot copy) {
        BuildingShape owner = original.building.shape, fragment = copy.building.shape;
        if (result == null || !result.complete || result.sourceId == 0 || copy.hasEdgeRecord) return result;
        if (owner == null || !owner.complete || owner.sourceId != result.sourceId
                || fragment == null || fragment.sourceId != result.sourceId) return result;
        if (owner.pyramid != result.pyramid || !Objects.equals(owner.architecture, result.architecture)
                || fragment.architecture != null && !fragment.architecture.equals(result.architecture)) return result;
        if (result.pyramid) {
            if (result.architecture != null) return result;
        } else if (fragment.pyramid || result.architecture == null || result.architecture.use != Use.DOME) {
            return result;
        }
        return new BuildingShape(result.sourceId, result.pyramid, true, result.architecture, null, original.candidate);
    }

    private boolean clippedCopy(Lot whole, Lot piece) {
        if (!projection.isWebMercator() || piece.cuts.size() != 1
                || whole.building.rings.size() != 1 || piece.building.rings.size() != 1) return false;
        double[] ring = whole.building.rings.getFirst(), copy = piece.building.rings.getFirst();
        double[] cut = piece.cuts.getFirst();
        int axis = cut[0] == cut[2] ? 0 : 1;
        double boundary = cut[axis];
        // Walk both rings from the first original vertex after the cut.
        int i = 0;
        while (i < copy.length && (copy[i] != cut[0] || copy[i+1] != cut[1])) i += 2;
        if (i == copy.length) return false;
        i = (i + 2) % copy.length;
        if (copy[i] != cut[2] || copy[i+1] != cut[3]) return false;
        i = (i + 2) % copy.length;
        int first = 0;
        while (first < ring.length && (ring[first] != copy[i] || ring[first+1] != copy[i+1])) first += 2;
        if (first == ring.length || copy.length - 4 >= ring.length) return false;
        double side = Math.signum(ring[first+axis] - boundary);
        int j = first;
        for (int n = 0; n < copy.length - 4; n += 2) {
            if (copy[i] != ring[j] || copy[i+1] != ring[j+1] || (ring[j+axis] - boundary) * side <= 0) return false;
            i = (i + 2) % copy.length;
            j = (j + 2) % ring.length;
        }
        // The entire missing arc must lie beyond the clip. Only the two newly encoded
        // intersections may move, by at most one unit of the z14 integer grid.
        for (int k = j; k != first; k = (k + 2) % ring.length)
            if ((ring[k+axis] - boundary) * side >= 0) return false;
        double unit = projection.worldWidthBlocks() / WORLD;
        return matchesCut(ring, j, axis, cut, 0, unit) && matchesCut(ring, first, axis, cut, 2, unit);
    }

    private static boolean matchesCut(double[] ring, int end, int axis, double[] cut, int offset, double unit) {
        int start = end == 0 ? ring.length - 2 : end - 2;
        double t = (cut[axis] - ring[start+axis]) / (ring[end+axis] - ring[start+axis]);
        int along = 1 - axis;
        double crossing = ring[start+along] + t * (ring[end+along] - ring[start+along]);
        return Math.abs(crossing - cut[offset+along]) <= unit;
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

    private static int cell(double x) { return (int) Math.floor(x / 64); }

    private Lot lot(int tx, int ty, int index, CityTile.Building b, CityStructures.Part part,
                    BuildingDetails rawDetails, boolean shopfront) {
        BuildingDetails details = rawDetails;
        List<double[]> rings = new ArrayList<>(b.rings().size());
        int edges = 0;
        Rectangle2D box = null;
        List<double[]> cuts = new ArrayList<>();
        for (int[] line : b.rings()) {
            double[] p = project(tx, ty, line);
            for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
                if (jump(p, i, j, line)) return null;
                if ((details != null || shopfront) && !OvertureBuildings.interior(line[i], line[i+1])) {
                    details = null;
                    shopfront = false;
                }
                if (box == null) box = new Rectangle2D.Double(p[i], p[i+1], 0, 0);
                else box.add(p[i], p[i+1]);
                if (urban && cut(line, i, j))
                    cuts.add(new double[]{p[j], p[j+1], p[i], p[i+1]});
                if (line[i] < 0) edges |= WEST;
                if (line[i] > EXTENT) edges |= EAST;
                if (line[i+1] < 0) edges |= NORTH;
                if (line[i+1] > EXTENT) edges |= SOUTH;
            }
            rings.add(p);
        }
        if (box == null || box.isEmpty() || box.getWidth() > 4096 || box.getHeight() > 4096) return null;
        // Keep edge records private until the join proves ownership. Even an invalid record
        // on the clipped side must veto the roof, without changing local classification.
        LandmarkRoof candidate = null;
        boolean edgeRecord = v5 && edges != 0 && rawDetails != null;
        if (edgeRecord && OvertureLandmarks.validOwner(b, part, rawDetails))
            candidate = new LandmarkRoof(rawDetails.roofShape(), rawDetails.roofHeight());
        Architecture architecture = null;
        // Only interior details override a local ruin label.
        if (part != null && part.use() == Use.RUINS && (!v5 || details != null)) part = null;
        // Even an uncut buffered copy can have a different group ID from its clipped neighbour.
        // A tile-local shed classification would force an exact ID match and split the lot.
        if (part != null && !b.pyramid() && (edges == 0 || b.sourceId() != 0 && part.use() != Use.SHED)) {
            if (part.radius() > 0) {
                double[] centre = project(tx, ty, new int[]{part.x(), part.z()});
                double scale = projection.groundMetresPerBlock(centre[0], centre[1]);
                architecture = new Architecture(part.use(), centre[0], centre[1], part.radius() / scale);
            } else architecture = new Architecture(part.use(), 0, 0, 0);
        }
        // Only an existing whole shape can carry the clue. Joins and landmark roofs start without it.
        shopfront = shopfront && part == null && !b.pyramid() && b.base() == 0 && cuts.isEmpty()
                && (details == null || !details.hasParts() && details.parentId().isEmpty()
                        && details.kind().isEmpty() && details.subtype().isEmpty());
        BuildingShape shape = urban && (b.sourceId() != 0 || architecture != null || details != null)
                ? new BuildingShape(b.sourceId(), b.pyramid(), cuts.isEmpty(), architecture, details, null, shopfront) : null;
        Building house = new Building(landmarkIdentity(identity(box, b.height(), b.base()), shape), rings, b.height(), b.base(), b.colour(), null, shape);
        return new Lot(index, house, box, edges, cuts, candidate, edgeRecord);
    }

    private static boolean cut(int[] ring, int i, int j) {
        return ring[i] == ring[j] && (ring[i] <= -BUFFER || ring[i] >= EXTENT + BUFFER)
                || ring[i+1] == ring[j+1] && (ring[i+1] <= -BUFFER || ring[i+1] >= EXTENT + BUFFER);
    }

    private static boolean complete(List<double[]> rings, List<double[]> cuts) {
        for (double[] cut : cuts) {
            double dx=cut[2]-cut[0], dz=cut[3]-cut[1], length=Math.hypot(dx,dz);
            if (length == 0) continue;
            double ux=dx/length, uz=dz/length;
            // A former clip is incomplete only if a positive-length piece survives on
            // the final boundary. A strip across its endpoints can extend outside a
            // fully joined, sloping natural edge and incorrectly reject the landmark.
            for (double[] ring : rings) for (int i=0,j=ring.length-2;i<ring.length;j=i,i+=2) {
                double x=ring[j]-cut[0], z=ring[j+1]-cut[1], endX=ring[i]-cut[0], endZ=ring[i+1]-cut[1];
                if (Math.abs(x*uz-z*ux)>1e-5 || Math.abs(endX*uz-endZ*ux)>1e-5) continue;
                double from=x*ux+z*uz, to=endX*ux+endZ*uz;
                if (Math.min(length,Math.max(from,to))-Math.max(0,Math.min(from,to))>1e-5) return false;
            }
        }
        return true;
    }

    private static long landmarkIdentity(long id, BuildingShape shape) {
        // Architecture caches must not reuse an earlier undecorated fragment after evidence
        // arrives from another already-queried tile. Legacy worlds retain their exact IDs.
        // Ruin labels are restricted to whole interior lots. V5 already keys the cache by shape.
        if (shape != null && shape.architecture() != null && shape.architecture().use() != Use.RUINS)
            return id ^ Long.rotateLeft(shape.sourceId(), 17) ^ shape.architecture().use().name().hashCode();
        return shape == null || !shape.pyramid() ? id : id ^ (shape.complete() ? 0x505952414d49444cL : 0x505952414d494450L);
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

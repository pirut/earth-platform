package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Which farm field a point is in, and how far that field's edge is: Fields of The World's predicted
 * field boundaries for 2024, global predictions only (CC BY 4.0), streamed by byte range from one
 * PMTiles file on Source Cooperative. These are a model's fields seen from space, not surveyed or
 * legal parcels, and a place with none is not proof that nothing is farmed there.
 *
 * <p>Ask for an {@link Area} once for a block of columns, then ask it about each. An answer depends
 * only on the data, not on the area asked for, the order of asking or the thread. Not connected to
 * world generation yet. Calls block; use them from generation workers.
 */
public final class FieldShapes implements AutoCloseable {
    public static final String ID = "ftw-global-2e-2024";
    public static final URI ARCHIVE = URI.create("https://data.source.coop/ftw/global-data-2e/vector/2024/fields-2024.pmtiles");
    public static final String ATTRIBUTION = "Field boundaries: Fields of The World, Global Data 2nd Edition (2024 predictions), "
            + "Taylor Geospatial and contributors, CC BY 4.0; derived from modified Copernicus Sentinel data";
    /** The most detailed zoom of the file: a tile 4.9 km wide at the equator, about 1.2 m to its unit. */
    public static final int ZOOM = 13;
    /** Edge distances are exact up to this many metres and read as this beyond it. */
    public static final double REACH = 64;
    private static final double EQUATOR = 40_075_016.686;
    private static final double LIMIT = 85.0511;
    private static final int MAX_TILES = 64;
    /** Cells along a tile's side in the index of which fields are where. */
    private static final int CELLS = 64;

    /**
     * @param id         a number for the field, the same from every tile and session, for choosing its crop
     * @param name       the data's own name for the field, or null outside every field
     * @param edgeMetres metres to the field's edge, at most {@link #REACH}; 0 outside every field
     */
    public record Hit(long id, String name, double edgeMetres) {
        public static final Hit NONE = new Hit(0, null, 0);
        public boolean inField() { return name != null; }
    }

    private final FieldArchive archive;
    private final int zoom;

    /** @param cache the Earth data cache folder, or null for memory only; {@code online} false reads only the cache */
    public FieldShapes(Path cache, boolean online) {
        this(ARCHIVE, cache == null ? null : cache.resolve(ID), online, Duration.ofSeconds(12), ZOOM);
    }

    FieldShapes(URI file, Path folder, boolean online, Duration timeout, int zoom) {
        this.archive = new FieldArchive(file, folder, online, timeout);
        this.zoom = zoom;
    }

    /**
     * The fields over a box of latitudes and longitudes, in degrees. {@code west} is not more than
     * {@code east}; a box across the date line runs on past 180. A box may span at most about eight tiles
     * each way, some 30 km.
     */
    public Area area(double south, double west, double north, double east) {
        if (!(south <= north && west <= east && south >= -90 && north <= 90 && west >= -360 && east <= 360))
            throw new IllegalArgumentException("Invalid field area");
        try {
            return load(south, west, north, east);
        } catch (RangeFiles.EditionChanged replaced) {
            // The first try dropped the old file's index; this one reads the new file from the start.
            try { return load(south, west, north, east); }
            catch (RangeFiles.EditionChanged again) { throw new MissingTerrainException(again.getMessage()); }
        }
    }

    private Area load(double south, double west, double north, double east) {
        long world = (1L << zoom) * FieldTile.EXTENT;
        // Past the map's own limit there are no tiles, and so no fields.
        double top = Math.min(north, LIMIT), bottom = Math.max(south, -LIMIT);
        if (bottom > top) return new Area(south, west, north, east, 0, 0, 0, 0, List.of());
        double reach = REACH / metresPerUnit(Math.max(Math.abs(top), Math.abs(bottom)), world) + 1;
        int x0 = tile(column(west, world) - reach), x1 = tile(column(east, world) + reach);
        int y0 = Math.max(0, tile(row(top, world) - reach)), y1 = Math.min((1 << zoom) - 1, tile(row(bottom, world) + reach));
        int wide = x1 - x0 + 1, high = y1 - y0 + 1;
        if ((long) wide * high > MAX_TILES) throw new IllegalArgumentException("Field area too large: " + wide + " by " + high + " tiles");
        FieldArchive.Edition edition = archive.edition();
        FieldTile[] tiles = new FieldTile[wide * high];
        List<Runnable> loads = new ArrayList<>(tiles.length);
        for (int i = 0; i < tiles.length; i++) {
            int at = i, x = Math.floorMod(x0 + i % wide, 1 << zoom), y = y0 + i / wide;
            loads.add(() -> tiles[at] = archive.tile(edition, zoom, x, y));
        }
        RangeFiles.all(loads);
        return new Area(south, west, north, east, x0, y0, wide, high, List.of(tiles));
    }

    private static int tile(double units) { return (int) Math.floor(units / FieldTile.EXTENT); }

    private static double column(double longitude, long world) { return (longitude + 180) / 360 * world; }

    private static double row(double latitude, long world) {
        return Mercator.row(Math.toRadians(Math.clamp(latitude, -LIMIT, LIMIT)), world);
    }

    private static double metresPerUnit(double latitude, long world) {
        return EQUATOR * Math.cos(Math.toRadians(latitude)) / world;
    }

    /** One field's real edges from every loaded tile, four numbers to a segment, in units from the area's corner. */
    private static final class Shape {
        final String name;
        final long id;
        float[] edges = new float[64];
        int size;

        Shape(String name) {
            this.name = name;
            long hash = 0xcbf29ce484222325L;
            for (int i = 0; i < name.length(); i++) hash = (hash ^ name.charAt(i)) * 0x100000001b3L;
            // Names differ in their last digits, which alone barely move the high bits: mixed so every bit can choose.
            hash = (hash ^ (hash >>> 30)) * 0xbf58476d1ce4e5b9L;
            hash = (hash ^ (hash >>> 27)) * 0x94d049bb133111ebL;
            hash ^= hash >>> 31;
            this.id = hash == 0 ? 1 : hash;
        }

        void add(float ax, float ay, float bx, float by) {
            if (size + 4 > edges.length) edges = java.util.Arrays.copyOf(edges, edges.length * 2);
            edges[size++] = ax;
            edges[size++] = ay;
            edges[size++] = bx;
            edges[size++] = by;
        }
    }

    /** A field's part inside one tile. */
    private record Piece(Shape shape, List<float[]> rings, float minX, float minY, float maxX, float maxY) {
        boolean contains(float x, float y) {
            if (x < minX || x > maxX || y < minY || y > maxY) return false;
            boolean inside = false;
            for (float[] ring : rings) {
                for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                    float ay = ring[i + 1], by = ring[j + 1];
                    if ((ay > y) != (by > y) && x < ring[i] + (y - ay) * (ring[j] - ring[i]) / (by - ay)) inside = !inside;
                }
            }
            return inside;
        }
    }

    /** The fields over one box, ready to answer column by column. Immutable, and safe on any thread. */
    public final class Area {
        private final double south, west, north, east;
        private final int x0, y0, wide, high;
        private final long world = (1L << zoom) * FieldTile.EXTENT;
        /** By tile, then by cell: the pieces whose bounds touch it, in name order. */
        private final Piece[][][] index;
        private final List<String> names;

        private Area(double south, double west, double north, double east, int x0, int y0, int wide, int high, List<FieldTile> tiles) {
            this.south = south;
            this.west = west;
            this.north = north;
            this.east = east;
            this.x0 = x0;
            this.y0 = y0;
            this.wide = wide;
            this.high = high;
            this.index = new Piece[tiles.size()][][];
            Map<String, Shape> shapes = new TreeMap<>();
            for (int t = 0; t < tiles.size(); t++) {
                float ox = (t % wide) * FieldTile.EXTENT, oy = (t / wide) * FieldTile.EXTENT;
                List<List<Piece>> cells = new ArrayList<>(java.util.Collections.nCopies(CELLS * CELLS, null));
                for (FieldTile.Field field : tiles.get(t).fields) {
                    Shape shape = shapes.computeIfAbsent(field.name(), Shape::new);
                    float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                    for (float[] ring : field.rings()) {
                        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                            float x = ring[i], y = ring[i + 1], px = ring[j], py = ring[j + 1];
                            minX = Math.min(minX, x);
                            minY = Math.min(minY, y);
                            maxX = Math.max(maxX, x);
                            maxY = Math.max(maxY, y);
                            // A line along the tile's side is where the tile cut the field, not where the field ends.
                            boolean cut = x == px && (x == 0 || x == FieldTile.EXTENT) || y == py && (y == 0 || y == FieldTile.EXTENT);
                            if (!cut) shape.add(px + ox, py + oy, x + ox, y + oy);
                        }
                    }
                    Piece piece = new Piece(shape, field.rings(), minX, minY, maxX, maxY);
                    for (int cy = cell(minY); cy <= cell(maxY); cy++) {
                        for (int cx = cell(minX); cx <= cell(maxX); cx++) {
                            List<Piece> here = cells.get(cy * CELLS + cx);
                            if (here == null) cells.set(cy * CELLS + cx, here = new ArrayList<>(4));
                            here.add(piece);
                        }
                    }
                }
                index[t] = new Piece[CELLS * CELLS][];
                for (int c = 0; c < CELLS * CELLS; c++) index[t][c] = cells.get(c) == null ? null : cells.get(c).toArray(Piece[]::new);
            }
            this.names = List.copyOf(shapes.keySet());
        }

        private static int cell(float local) { return Math.clamp((int) (local * CELLS / FieldTile.EXTENT), 0, CELLS - 1); }

        /** The names of the fields in the tiles read, which reach beyond the box. */
        public List<String> names() { return names; }

        /** The field at a point inside the box this area was asked for. */
        public Hit at(double latitude, double longitude) {
            if (!(latitude >= south && latitude <= north && longitude >= west && longitude <= east))
                throw new IllegalArgumentException("Point outside the field area");
            if (index.length == 0 || Math.abs(latitude) > LIMIT) return Hit.NONE;
            double u = column(longitude, world) - (double) x0 * FieldTile.EXTENT;
            double v = row(latitude, world) - (double) y0 * FieldTile.EXTENT;
            int tx = Math.clamp(tile(u), 0, wide - 1), ty = Math.clamp(tile(v), 0, high - 1);
            float lx = (float) (u - (double) tx * FieldTile.EXTENT), ly = (float) (v - (double) ty * FieldTile.EXTENT);
            Piece[] here = index[ty * wide + tx][cell(ly) * CELLS + cell(lx)];
            if (here == null) return Hit.NONE;
            // Two predictions can overlap; the first name wins, whatever order the tiles arrived in.
            for (Piece piece : here) {
                if (piece.contains(lx, ly)) return new Hit(piece.shape.id, piece.shape.name, edge(piece.shape, (float) u, (float) v, latitude));
            }
            return Hit.NONE;
        }

        private double edge(Shape shape, float x, float y, double latitude) {
            double unit = metresPerUnit(latitude, world);
            float far = (float) (REACH / unit), best = far * far;
            float[] e = shape.edges;
            for (int i = 0; i < shape.size; i += 4) {
                float ax = e[i] - x, ay = e[i + 1] - y, dx = e[i + 2] - e[i], dy = e[i + 3] - e[i + 1];
                float length = dx * dx + dy * dy;
                float t = length == 0 ? 0 : Math.clamp(-(ax * dx + ay * dy) / length, 0f, 1f);
                float cx = ax + t * dx, cy = ay + t * dy, d = cx * cx + cy * cy;
                if (d < best) best = d;
            }
            return best >= far * far ? REACH : Math.sqrt(best) * unit;
        }
    }

    @Override public void close() { archive.close(); }
}

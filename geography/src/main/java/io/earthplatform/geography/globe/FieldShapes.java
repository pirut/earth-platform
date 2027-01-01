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
     * @param eastWest   which way the field's lines run. A field no side of its tile cuts: whether its box is wider
     *                   from east to west than from north to south. A cut field: its number alone, so that it is the
     *                   same from every tile it is in and needs no other tile.
     */
    public record Hit(long id, String name, double edgeMetres, boolean eastWest) {
        public static final Hit NONE = new Hit(0, null, 0);
        public Hit(long id, String name, double edgeMetres) { this(id, name, edgeMetres, true); }
        public boolean inField() { return name != null; }
    }

    /**
     * The two field outlines nearest to a point, for what stands between fields. Distances are in metres and negative
     * inside the field; {@link #FAR} where there is no such field within the reach asked for.
     *
     * @param eastWest  whether the nearest stretch of the first field's outline runs east and west
     * @param gate      whether the point is at the first field's opening, which every outline has
     * @param otherGate whether it is at the second's
     * @param within    places just inside the first field's part in the point's tile, the same from everywhere there
     */
    public record Border(long id, String name, double metres, long otherId, String otherName, double otherMetres, boolean eastWest,
                         boolean gate, boolean otherGate, List<Spot> within, List<Spot> otherWithin) {
        public static final double FAR = Double.MAX_VALUE;
        public static final Border NONE = new Border(0, null, FAR, 0, null, FAR, true);

        /** One that tells nothing of openings or of what lies inside. */
        public Border(long id, String name, double metres, long otherId, String otherName, double otherMetres, boolean eastWest) {
            this(id, name, metres, otherId, otherName, otherMetres, eastWest, false, false, List.of(), List.of());
        }
    }

    /** A place on the earth. */
    public record Spot(double latitude, double longitude) {}

    /** Half the width of a field's opening, and how far from its outline a line may lie and still be open there, metres. */
    private static final double GATE_HALF = 1, GATE_DEEP = 5;

    /** The fields near the point a thread asks about, kept from one column to the next. */
    private static final class Near {
        Shape[] shapes = new Shape[8];
        int count;
        final double[] nearest = new double[3];

        void add(Shape shape) {
            for (int i = 0; i < count; i++) if (shapes[i] == shape) return;
            if (count == shapes.length) shapes = java.util.Arrays.copyOf(shapes, count * 2);
            shapes[count++] = shape;
        }
    }

    private static final ThreadLocal<Near> NEAR = ThreadLocal.withInitial(Near::new);

    private final FieldArchive archive;
    private final int zoom;

    /** The host answered, but what it sent does not read as the field file: asking again is unlikely to help. */
    public static final class Unreadable extends MissingTerrainException {
        private static final long serialVersionUID = 1L;
        public Unreadable(String message) { super(message); }
        public Unreadable(String message, HostBackoff.Trouble trouble) { super(message, trouble); }
    }

    /** @param cache the Earth data cache folder, or null for memory only; {@code online} false reads only the cache */
    public FieldShapes(Path cache, boolean online) {
        this(ARCHIVE, cache == null ? null : cache.resolve(ID), online, Duration.ofSeconds(12), ZOOM);
    }

    FieldShapes(URI file, Path folder, boolean online, Duration timeout, int zoom) {
        this.archive = new FieldArchive(file, folder, online, timeout);
        this.zoom = zoom;
    }

    /** How many good replies the server has sent: it does not move while areas are answered from the cache. */
    public long replies() { return archive.replies(); }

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
        if (bottom > top) return new Area(world, south, west, north, east, 0, 0, 0, 0, List.of());
        double reach = REACH / metresPerUnit(Math.max(Math.abs(top), Math.abs(bottom)), world) + 1;
        int x0 = tile(column(west, world) - reach), x1 = tile(column(east, world) + reach);
        int y0 = Math.max(0, tile(row(top, world) - reach)), y1 = Math.min((1 << zoom) - 1, tile(row(bottom, world) + reach));
        int wide = x1 - x0 + 1, high = y1 - y0 + 1;
        if (wide > 1 << zoom || (long) wide * high > MAX_TILES) throw new IllegalArgumentException("Field area too large: " + wide + " by " + high + " tiles");
        FieldArchive.Edition edition = archive.edition();
        FieldTile[] tiles = new FieldTile[wide * high];
        List<Runnable> loads = new ArrayList<>(tiles.length);
        for (int i = 0; i < tiles.length; i++) {
            int at = i, x = Math.floorMod(x0 + i % wide, 1 << zoom), y = y0 + i / wide;
            loads.add(() -> tiles[at] = archive.tile(edition, zoom, x, y));
        }
        RangeFiles.all(loads);
        return new Area(world, south, west, north, east, x0, y0, wide, high, List.of(tiles));
    }

    private static int tile(double units) { return (int) Math.floor(units / FieldTile.EXTENT); }

    private static double column(double longitude, long world) { return (longitude + 180) / 360 * world; }

    private static double row(double latitude, long world) {
        return Mercator.row(Math.toRadians(Math.clamp(latitude, -LIMIT, LIMIT)), world);
    }

    private static double metresPerUnit(double latitude, long world) {
        return EQUATOR * Math.cos(Math.toRadians(latitude)) / world;
    }

    /** One field's parts in the tiles read. */
    private static final class Shape {
        final String name;
        final long id;
        final List<Part> parts = new ArrayList<>(1);

        /**
         * The places inside the part in a tile, or in the nearest tile that has one. A field the tiles cut is asked
         * tile by tile: the point's own tile is read whatever box was asked for, others may not be.
         */
        List<Spot> within(int tx, int ty) {
            Part near = parts.get(0);
            for (Part part : parts) {
                int away = Math.abs(part.tx - tx) + Math.abs(part.ty - ty), best = Math.abs(near.tx - tx) + Math.abs(near.ty - ty);
                if (away < best || away == best && (part.ty < near.ty || part.ty == near.ty && part.tx < near.tx)) near = part;
            }
            return near.within;
        }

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
    }

    /** A field's part in one tile, with that tile's place among those read. */
    private record Part(FieldTile.Field field, int tx, int ty, List<Spot> within) {}

    /** A part as the index finds it, by the cells of its own tile. */
    private record Piece(Shape shape, FieldTile.Field field) {}

    /** The fields over one box, ready to answer column by column. Immutable, and safe on any thread. */
    public static final class Area {
        private final double south, west, north, east;
        private final int x0, y0, wide, high;
        private final long world;
        /** By tile, then by cell: the pieces whose bounds touch it, in name order. */
        private final Piece[][][] index;
        private final List<String> names;

        private Area(long world, double south, double west, double north, double east, int x0, int y0, int wide, int high,
                     List<FieldTile> tiles) {
            this.world = world;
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
                List<List<Piece>> cells = new ArrayList<>(java.util.Collections.nCopies(CELLS * CELLS, null));
                for (FieldTile.Field field : tiles.get(t).fields) {
                    Shape shape = shapes.computeIfAbsent(field.name, Shape::new);
                    shape.parts.add(new Part(field, t % wide, t / wide, spots(field, x0 + t % wide, y0 + t / wide, world)));
                    Piece piece = new Piece(shape, field);
                    for (int cy = cell(field.minY); cy <= cell(field.maxY); cy++) {
                        for (int cx = cell(field.minX); cx <= cell(field.maxX); cx++) {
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

        private static int cell(double local) { return Math.clamp((int) (local * CELLS / FieldTile.EXTENT), 0, CELLS - 1); }

        private static List<Spot> spots(FieldTile.Field field, int column, int row, long world) {
            List<Spot> spots = new ArrayList<>(3);
            for (int i = 0; i < field.within.length; i += 2) {
                spots.add(new Spot(Mercator.latitude((double) row * FieldTile.EXTENT + field.within[i + 1], world),
                        ((double) column * FieldTile.EXTENT + field.within[i]) / world * 360 - 180));
            }
            return List.copyOf(spots);
        }

        /** The names of the fields in the tiles read, which reach beyond the box. */
        public List<String> names() { return names; }

        /**
         * The field at a point inside the box this area was asked for. A tile owns the points on its western
         * and northern lines, not those on its eastern and southern ones. The point is taken in its own
         * tile's units, so the answer is the same to the last bit whatever box was asked for.
         */
        public Hit at(double latitude, double longitude) { return at(latitude, longitude, REACH); }

        /**
         * The same, looking for the field's edge no further than this many metres: beyond it, {@code edgeMetres} is
         * {@link #REACH}. 0 does not look at all.
         */
        public Hit at(double latitude, double longitude, double reachMetres) {
            if (!(latitude >= south && latitude <= north && longitude >= west && longitude <= east))
                throw new IllegalArgumentException("Point outside the field area");
            if (index.length == 0 || Math.abs(latitude) > LIMIT) return Hit.NONE;
            // One spelling of each place, so that both sides of the date line give the same bits.
            double turned = longitude >= 180 ? longitude - 360 : longitude < -180 ? longitude + 360 : longitude;
            double u = column(turned, world), v = row(latitude, world);
            int column = tile(u), row = tile(v);
            double x = u - (double) column * FieldTile.EXTENT, y = v - (double) row * FieldTile.EXTENT;
            // The area may have been asked for a whole turn away from that spelling.
            int tx = Math.floorMod(column - x0, (int) (world / FieldTile.EXTENT)), ty = row - y0;
            if (tx >= wide || ty < 0 || ty >= high) return Hit.NONE;
            Piece[] here = index[ty * wide + tx][cell(y) * CELLS + cell(x)];
            if (here == null) return Hit.NONE;
            // Two predictions can overlap; the first name wins, whatever order the tiles arrived in.
            for (Piece piece : here) {
                if (piece.field.contains(x, y)) return new Hit(piece.shape.id, piece.shape.name, reachMetres > 0 ? edge(piece.shape, tx, ty, x, y, latitude, Math.min(reachMetres, REACH)) : REACH,
                        eastWest(piece));
            }
            return Hit.NONE;
        }

        /**
         * The two nearest outlines to a point inside the box this area was asked for, looked for no further than
         * {@code reachMetres}, which is at most {@link #REACH}. Like {@link #at}, the same whatever box was asked for.
         */
        public Border border(double latitude, double longitude, double reachMetres) {
            if (!(latitude >= south && latitude <= north && longitude >= west && longitude <= east))
                throw new IllegalArgumentException("Point outside the field area");
            if (index.length == 0 || Math.abs(latitude) > LIMIT) return Border.NONE;
            double turned = longitude >= 180 ? longitude - 360 : longitude < -180 ? longitude + 360 : longitude;
            double u = column(turned, world), v = row(latitude, world);
            int column = tile(u), row = tile(v);
            double x = u - (double) column * FieldTile.EXTENT, y = v - (double) row * FieldTile.EXTENT;
            int across = (int) (world / FieldTile.EXTENT);
            int tx = Math.floorMod(column - x0, across), ty = row - y0;
            if (tx >= wide || ty < 0 || ty >= high) return Border.NONE;
            double reach = Math.min(reachMetres, REACH), units = reach / metresPerUnit(latitude, world);
            // Every field with a part near enough, once; a neighbour may lie wholly in the next tile.
            Near found = NEAR.get();
            found.count = 0;
            for (int dy = (int) Math.floor((y - units) / FieldTile.EXTENT); dy <= (int) Math.floor((y + units) / FieldTile.EXTENT); dy++) {
                for (int dx = (int) Math.floor((x - units) / FieldTile.EXTENT); dx <= (int) Math.floor((x + units) / FieldTile.EXTENT); dx++) {
                    if (tx + dx < 0 || tx + dx >= wide || ty + dy < 0 || ty + dy >= high) continue;
                    double px = x - (double) dx * FieldTile.EXTENT, py = y - (double) dy * FieldTile.EXTENT;
                    Piece[][] cells = index[(ty + dy) * wide + tx + dx];
                    for (int cy = cell(py - units); cy <= cell(py + units); cy++) {
                        for (int cx = cell(px - units); cx <= cell(px + units); cx++) {
                            if (cells[cy * CELLS + cx] == null) continue;
                            for (Piece piece : cells[cy * CELLS + cx]) {
                                FieldTile.Field field = piece.field;
                                if (px + units >= field.minX && px - units <= field.maxX && py + units >= field.minY && py - units <= field.maxY)
                                    found.add(piece.shape);
                            }
                        }
                    }
                }
            }
            // By the distance to the outline alone: deep inside one field, another's outline is no further for it. An
            // outline past reach is left out, whether or not the point is in its field.
            Shape first = null, second = null;
            double best = Border.FAR, next = Border.FAR;
            for (int i = 0; i < found.count; i++) {
                Shape shape = found.shapes[i];
                double metres = edge(shape, tx, ty, x, y, latitude, reach);
                if (metres >= reach) continue;
                if (first == null || metres < best || metres == best && shape.name.compareTo(first.name) < 0) {
                    second = first;
                    next = best;
                    first = shape;
                    best = metres;
                } else if (second == null || metres < next || metres == next && shape.name.compareTo(second.name) < 0) {
                    second = shape;
                    next = metres;
                }
            }
            if (first == null) return Border.NONE;
            double unit = metresPerUnit(latitude, world);
            return new Border(first.id, first.name, signed(first, tx, ty, x, y, best), second == null ? 0 : second.id,
                    second == null ? null : second.name, second == null ? next : signed(second, tx, ty, x, y, next),
                    runsEastWest(found.nearest, first, tx, ty, x, y, units), atGate(first, tx, ty, x, y, unit),
                    second != null && atGate(second, tx, ty, x, y, unit), first.within(tx, ty), second == null ? List.of() : second.within(tx, ty));
        }

        private static double signed(Shape shape, int tx, int ty, double x, double y, double metres) {
            for (Part part : shape.parts) if (part.tx == tx && part.ty == ty && part.field.contains(x, y)) return -metres;
            return metres;
        }

        /** Whether a point is at the opening of one of a field's parts: beside the middle of its longest edge. */
        private static boolean atGate(Shape shape, int tx, int ty, double x, double y, double unit) {
            for (Part part : shape.parts) {
                double px = x - (double) (part.tx - tx) * FieldTile.EXTENT - part.field.gateX;
                double py = y - (double) (part.ty - ty) * FieldTile.EXTENT - part.field.gateY;
                double along = px * part.field.gateAlongX + py * part.field.gateAlongY;
                double across = px * part.field.gateAlongY - py * part.field.gateAlongX;
                if (Math.abs(along) * unit <= GATE_HALF && Math.abs(across) * unit <= GATE_DEEP) return true;
            }
            return false;
        }

        private boolean runsEastWest(double[] nearest, Shape shape, int tx, int ty, double x, double y, double units) {
            nearest[0] = units * units * 4;
            nearest[1] = 1;
            nearest[2] = Double.MAX_VALUE;
            for (Part part : shape.parts) {
                // An edge's place in the list counts within its own part: a later part's does not displace an equal one.
                nearest[2] = -1;
                part.field.direction(x - (double) (part.tx - tx) * FieldTile.EXTENT, y - (double) (part.ty - ty) * FieldTile.EXTENT, nearest);
            }
            return nearest[1] > 0;
        }

        /**
         * A field its tile does not cut is all there, and its own box tells. A cut one goes by its number: every tile
         * it is in reports it as cut, so they all give that same answer, whatever else has been read.
         */
        private boolean eastWest(Piece piece) {
            FieldTile.Field field = piece.field;
            if (!field.cut) return field.maxX - field.minX >= field.maxY - field.minY;
            return (piece.shape.id >>> 33 & 1) == 0;
        }

        private double edge(Shape shape, int tx, int ty, double x, double y, double latitude, double reach) {
            double unit = metresPerUnit(latitude, world);
            double far = reach / unit, best = far * far;
            for (Part part : shape.parts) {
                double px = x - (double) (part.tx - tx) * FieldTile.EXTENT, py = y - (double) (part.ty - ty) * FieldTile.EXTENT;
                best = part.field.nearest(px, py, far, best);
            }
            return best >= far * far ? REACH : Math.sqrt(best) * unit;
        }
    }

    @Override public void close() { archive.close(); }
}

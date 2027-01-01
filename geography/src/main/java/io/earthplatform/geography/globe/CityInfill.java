package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleBinaryOperator;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static io.earthplatform.geography.globe.CityTile.EXTENT;
import static io.earthplatform.geography.globe.CityTiles.SIDE;

/**
 * Houses for streets that nobody has mapped any beside. In Cairo, Karachi or Tehran the map has every street and hardly a
 * building. Where land cover says that the ground is built up, and most of it has no mapped building near, plots are laid
 * along both sides of the streets, with houses of the kind the country builds and as tall as the height map says they are
 * there. They go into the same lists as mapped footprints, so nothing after this knows one from the other.
 *
 * <p>Each map tile is worked out by itself, from what that tile holds, and every house stands wholly within it. So the
 * answer does not depend on which chunk or far column asks, nor on the tiles next door, and nothing crosses an edge. A
 * mapped building always wins: no plot touches one, and where the map has most of a neighbourhood none is laid at all.
 *
 * <p>What was read of the land cover and the heights is saved with the world, beside the map tile, as a street must not
 * change when it is made again years later or when a server does not answer.
 */
public final class CityInfill {
    /** Names what this builds, for the stamp of far columns and the folder in the save. Change it with the rules. */
    public static final String ID = "v1";

    /** What is known of a place besides the map. Each may throw {@link MissingTerrainException} for what is on its way. */
    public interface Town {
        /** Whether land cover says that the ground is built up. */
        boolean builtUp(double latitude, double longitude);
        /** Metres from the ground to the roofs in a box, by latitude and longitude, NaN where nothing is known to stand. Null if there is no such map. */
        DoubleBinaryOperator heights(double south, double west, double north, double east);
        /** Whether something that is no house has the ground, as a landmark. */
        default boolean kept(double latitude, double longitude) { return false; }
    }

    /** How a country builds: wall to wall, in very narrow houses, each house in a small yard, in a garden, or long blocks of flats. */
    enum Fabric { ROWS, TUBES, YARDS, GARDENS, SLABS }

    private static final Map<String, Fabric> COUNTRIES = new HashMap<>();
    static {
        in(Fabric.ROWS, "Egypt", "Morocco", "Western Sahara", "Algeria", "Tunisia", "Libya", "Sudan", "Mauritania", "Syria", "Lebanon", "Jordan", "Palestine", "Israel",
                "Iraq", "Iran", "Kuwait", "Saudi Arabia", "Yemen", "Oman", "United Arab Emirates", "Qatar", "Bahrain", "Afghanistan", "Turkey", "Malta",
                "India", "Pakistan", "Bangladesh", "Nepal", "Maldives", "Mexico", "Guatemala", "Honduras", "El Salvador", "Nicaragua", "Panama", "Colombia", "Venezuela",
                "Ecuador", "Peru", "Bolivia", "Brazil", "Paraguay", "Argentina", "Uruguay", "Chile", "Cuba", "Dominican Republic", "Spain", "Portugal", "Italy", "Greece",
                "Philippines", "Taiwan", "Cambodia", "Myanmar");
        in(Fabric.TUBES, "Vietnam");
        in(Fabric.GARDENS, "United States of America", "Canada", "Australia", "New Zealand", "United Kingdom", "Ireland", "Germany", "Denmark", "Sweden", "Norway", "Finland",
                "Iceland", "Estonia", "Latvia", "Lithuania", "Poland", "Czech Republic", "Slovakia", "Austria", "Switzerland", "Hungary", "Romania", "Belarus", "Ukraine",
                "Russia", "Moldova", "Serbia", "Croatia", "Slovenia", "Bulgaria", "France", "Belgium", "Netherlands", "Luxembourg", "South Africa", "Japan");
        in(Fabric.SLABS, "People's Republic of China", "Hong Kong", "Macau", "South Korea", "North Korea", "Singapore", "Mongolia", "Kazakhstan", "Kyrgyzstan", "Uzbekistan",
                "Turkmenistan", "Tajikistan");
    }
    private static void in(Fabric fabric, String... names) { for (String name : names) if (COUNTRIES.put(name, fabric) != null) throw new IllegalStateException(name); }
    /** The countries named here, for a test that the border data knows them. */
    public static java.util.Set<String> countries() { return COUNTRIES.keySet(); }

    /** Cells of the plan, two units of the tile a side, some 0.7 to 1.2 m. It has the tile's overlap all round. */
    private static final int STEP = 2, BORDER = 32, WIDE = EXTENT / STEP + 2 * BORDER;
    /** Cells of the survey: land cover along a side, and heights. */
    private static final int COVER = 256, UNITS = EXTENT / COVER, HEIGHTS = 32;
    /** Metres round a place in which it is judged whether the map has its buildings, and whether it is a town. */
    private static final double AROUND = 90, NEAR = 45;
    /** The most of the built-up ground there that may have a mapped building beside it, and the least that has to be built up. */
    private static final double MAPPED = .4, TOWN = .5;
    /** Metres from a wall within which ground counts as that building's. */
    private static final int BESIDE = 8;
    /** How long the height map is waited for before a tile is settled without it, for good. */
    long patience = 20_000_000_000L;

    private final Path save;
    private final Town town;
    private final CitySource.RegionLookup regions;
    private final Map<Long, Long> asked = new ConcurrentHashMap<>();

    /** @param world the save, in which the surveys are kept */
    public CityInfill(Path world, Town town, CitySource.RegionLookup regions) {
        this.save = world.resolve("cities").resolve("infill-" + ID);
        this.town = town;
        this.regions = regions;
    }

    /** What a tile's ground is used for where no house can stand: polygons, and lines with their half width in metres. */
    record Closed(List<List<int[]>> areas, List<int[]> lines, List<Double> halves) {
        private static final java.util.Set<String> LANDUSE = java.util.Set.of("railway", "cemetery", "military", "industrial", "bus_station", "school", "university", "kindergarten",
                "college", "education", "hospital", "stadium", "pitch", "playground", "theme_park", "track", "zoo", "dam", "quarry", "recreation_ground", "park", "garden");

        /** Unreadable layers close nothing: the tile itself was read already, and a house too many is no harm. */
        static Closed read(byte[] data) {
            Closed out = new Closed(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            try {
                CityTile.Reader input = new CityTile.Reader(data, 0, data.length);
                while (input.more()) {
                    int tag = input.integer();
                    if (tag == 26) out.layer(input.message());
                    else input.skip(tag);
                }
            } catch (IOException malformed) { /* as far as it goes */ }
            return out;
        }

        private void layer(CityTile.Reader layer) throws IOException {
            CityTile.Reader records = layer.copy(), features = layer.copy();
            String name = "";
            while (layer.more()) {
                int tag = layer.integer();
                if (tag == 10) name = layer.string();
                else layer.skip(tag);
            }
            switch (name) { case "landuse", "landcover", "park", "aeroway", "transportation", "waterway", "water" -> {} default -> { return; } }
            List<String> keys = new ArrayList<>();
            List<Object> values = new ArrayList<>();
            CityTile.dictionary(records, keys, values);
            while (features.more()) {
                int tag = features.integer();
                if (tag != 18) { features.skip(tag); continue; }
                CityTile.Reader f = features.message(), tags = null, geometry = null;
                int type = 0;
                while (f.more()) {
                    int part = f.integer();
                    switch (part) {
                        case 18 -> tags = f.message();
                        case 24 -> type = f.integer();
                        case 34 -> geometry = f.message();
                        default -> f.skip(part);
                    }
                }
                String kind = "", brunnel = "";
                while (tags != null && tags.more()) {
                    int k = tags.integer(), v = tags.integer();
                    if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid city attribute");
                    if (keys.get(k).equals("class")) kind = values.get(v).toString();
                    else if (keys.get(k).equals("brunnel")) brunnel = values.get(v).toString();
                }
                if (geometry == null || brunnel.equals("tunnel") || type != 2 && type != 3) continue;
                double half = type == 3 ? 0 : switch (name) {
                    case "transportation" -> kind.equals("rail") ? 8 : kind.equals("transit") ? 5 : -1;
                    case "waterway" -> kind.equals("river") ? 14 : kind.equals("canal") ? 9 : 2.5;
                    default -> -1;
                };
                boolean shut = type == 2 ? half > 0 : switch (name) {
                    case "landuse" -> LANDUSE.contains(kind);
                    // A whole old town can be a protected area.
                    case "park" -> !kind.equals("protected_area");
                    case "transportation" -> kind.equals("parking") || kind.equals("pier");
                    default -> true;
                };
                if (shut) geometry(geometry, type == 3, half);
            }
        }

        private void geometry(CityTile.Reader in, boolean polygon, double half) throws IOException {
            List<int[]> rings = new ArrayList<>(1);
            int x = 0, y = 0;
            while (in.more()) {
                if (in.integer() != 9) throw new IOException("Invalid city path start");
                x = CityTile.coord(x, in.signed());
                y = CityTile.coord(y, in.signed());
                int command = in.integer(), count = command >>> 3;
                if ((command & 7) != 2 || count < 1 || count > 65535) throw new IOException("Invalid city line length");
                int[] line = new int[2 + 2 * count];
                line[0] = x;
                line[1] = y;
                for (int i = 2; i < line.length; i += 2) {
                    line[i] = x = CityTile.coord(x, in.signed());
                    line[i + 1] = y = CityTile.coord(y, in.signed());
                }
                if (polygon) {
                    if (in.integer() != 15) throw new IOException("Open city polygon");
                    rings.add(line);
                } else {
                    lines.add(line);
                    halves.add(half);
                }
            }
            if (!rings.isEmpty()) areas.add(rings);
        }
    }

    /** What was read of a tile's ground: where it is built up, and how high the roofs are in tenths of a metre, or -1. {@code tall} is null without a height map. */
    private record Survey(BitSet built, short[] tall) {}

    /** The houses to add to a tile, in its own units. */
    List<CityTile.Building> of(int tx, int ty, CityTile tile) {
        if (tile.roads.stream().noneMatch(r -> rank(r) >= 0)) return List.of();
        return new Plan(tx, ty, tile, survey(tx, ty)).houses;
    }

    // The ground ------------------------------------------------------------------------------------

    private static double latitude(int ty, double v) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (ty + v / EXTENT) / SIDE)))); }
    private static double longitude(int tx, double u) { return (tx + u / EXTENT) / SIDE * 360 - 180; }

    private Survey survey(int tx, int ty) {
        Path file = save.resolve(Integer.toString(tx)).resolve(ty + ".bin.gz");
        Survey saved = load(file);
        if (saved != null) return saved;
        BitSet built = new BitSet(COVER * COVER);
        try {
            for (int j = 0; j < COVER; j++) {
                double latitude = latitude(ty, (j + .5) * UNITS);
                for (int i = 0; i < COVER; i++) if (town.builtUp(latitude, longitude(tx, (i + .5) * UNITS))) built.set(j * COVER + i);
            }
        } catch (RefusedDataException filtered) {
            // A network that lets no land cover through has its streets, and no houses but the mapped ones.
            if (patient(tx, ty)) throw filtered;
            built.clear();
        }
        short[] tall = null;
        if (!built.isEmpty()) try {
            DoubleBinaryOperator heights = town.heights(latitude(ty, EXTENT), longitude(tx, 0), latitude(ty, 0), longitude(tx, EXTENT));
            if (heights != null) {
                tall = new short[HEIGHTS * HEIGHTS];
                int cell = EXTENT / HEIGHTS;
                for (int j = 0; j < HEIGHTS; j++) for (int i = 0; i < HEIGHTS; i++) {
                    double metres = heights.applyAsDouble(latitude(ty, (j + .5) * cell), longitude(tx, (i + .5) * cell));
                    tall[j * HEIGHTS + i] = Double.isNaN(metres) ? -1 : (short) Math.clamp(Math.round(metres * 10), 0, 9000);
                }
            }
        } catch (MissingTerrainException pending) {
            // A town must not wait for ever for one server. Once it is laid without its heights it stays so, as that is saved.
            if (patient(tx, ty)) throw pending;
            tall = null;
        }
        Survey read = new Survey(built, tall);
        keep(file, read);
        return read;
    }

    private boolean patient(int tx, int ty) { return System.nanoTime() - asked.computeIfAbsent(((long) tx << 32) | ty, k -> System.nanoTime()) < patience; }

    private static Survey load(Path file) {
        if (!Files.exists(file)) return null;
        try (var in = new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
            byte[] bits = in.readNBytes(COVER * COVER / 8);
            short[] tall = in.readBoolean() ? new short[HEIGHTS * HEIGHTS] : null;
            if (tall != null) for (int i = 0; i < tall.length; i++) tall[i] = in.readShort();
            return bits.length == COVER * COVER / 8 ? new Survey(BitSet.valueOf(bits), tall) : null;
        } catch (IOException damaged) { return null; }
    }

    private void keep(Path file, Survey survey) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(new GZIPOutputStream(bytes))) {
                out.write(Arrays.copyOf(survey.built.toByteArray(), COVER * COVER / 8));
                out.writeBoolean(survey.tall != null);
                if (survey.tall != null) for (short height : survey.tall) out.writeShort(height);
            }
            Files.createDirectories(file.getParent());
            // The terms of both maps go with what is kept of them.
            Path notice = save.resolve("NOTICE.txt");
            if (!Files.exists(notice)) Files.writeString(notice, "Where the ground is built up, and how high, for houses that are not mapped. Made from:\n" + WorldCoverSource.ATTRIBUTION + "\n" + BuildingHeightSource.ATTRIBUTION + "\n");
            Path temp = Files.createTempFile(file.getParent(), "infill-", ".part");
            try {
                Files.write(temp, bytes.toByteArray());
                DiskCache.moveReplacing(temp, file);
            } finally { Files.deleteIfExists(temp); }
        } catch (IOException full) {
            throw new MissingTerrainException("Could not save the survey of city tile " + file.getFileName() + ": " + full.getMessage());
        }
    }

    // The plots -------------------------------------------------------------------------------------

    /** The order in which streets get their houses, or -1 for one that has none beside it. */
    private static int rank(CityTile.Road road) {
        if (road.bridge() || road.tags().ramp()) return -1;
        return switch (road.kind()) {
            case "trunk" -> 0;
            case "primary" -> 1;
            case "secondary" -> 2;
            case "tertiary" -> 3;
            case "minor", "residential", "unclassified", "living_street" -> 4;
            case "pedestrian" -> 5;
            case "service" -> road.tags().service().isEmpty() || road.tags().service().equals("alley") ? 6 : -1;
            case "path" -> 7;
            default -> -1;
        };
    }

    /** Metres from the middle of a street to the fronts beside it. */
    private static double front(CityTile.Road road) {
        return switch (road.kind()) {
            case "motorway" -> 18;
            case "trunk" -> 14;
            case "primary" -> 11.5;
            case "secondary" -> 9.5;
            case "tertiary" -> 7.5;
            case "service" -> 3.2;
            case "path", "track" -> 2;
            case "pedestrian" -> 4;
            default -> 4.8;
        };
    }

    private final class Plan {
        final int tx, ty;
        /** Metres to a unit of the tile. */
        final double metre;
        final BitSet taken = new BitSet(WIDE * WIDE);
        final boolean[] free = new boolean[COVER * COVER];
        final Survey survey;
        final Fabric fabric;
        final double usual;
        final List<CityTile.Building> houses = new ArrayList<>();

        Plan(int tx, int ty, CityTile tile, Survey survey) {
            this.tx = tx;
            this.ty = ty;
            this.survey = survey;
            double middle = latitude(ty, EXTENT / 2.0);
            metre = 2 * Math.PI * MercatorGrid.RADIUS * Math.cos(Math.toRadians(middle)) / SIDE / EXTENT;
            fabric = COUNTRIES.getOrDefault(regions.at(middle, longitude(tx, EXTENT / 2.0)), Fabric.YARDS);
            int[] known = tile.buildings.stream().filter(b -> b.base() == 0 && b.height() != 5).mapToInt(CityTile.Building::height).sorted().toArray();
            usual = known.length >= 20 ? known[known.length / 2] : fabric == Fabric.SLABS ? 15 : fabric == Fabric.ROWS || fabric == Fabric.TUBES ? 9 : 5;
            BitSet walls = new BitSet(WIDE * WIDE), streets = new BitSet(WIDE * WIDE);
            // Its courtyards are its own.
            for (var b : tile.buildings) fill(walls, List.of(b.rings().getFirst()), true);
            for (var r : tile.roads) line(streets, r.line(), front(r));
            if (!judge(walls, streets)) return;
            // A cell more, as a plot may touch what is taken by a part of one, and a mapped wall is not to be touched.
            taken.or(round(walls, 1));
            taken.or(streets);
            if (tile.closed != null) {
                for (var area : tile.closed.areas) fill(taken, area, true);
                for (int i = 0; i < tile.closed.lines.size(); i++) line(taken, tile.closed.lines.get(i), tile.closed.halves.get(i));
            }
            List<CityTile.Road> order = tile.roads.stream().filter(r -> rank(r) >= 0 && (rank(r) < 7 || fabric == Fabric.ROWS || fabric == Fabric.TUBES))
                    .sorted(Comparator.comparingInt(CityInfill::rank).thenComparing(CityTile.Road::line, Arrays::compare)).toList();
            for (var road : order) for (int side = -1; side <= 1; side += 2) along(road, side, 0);
            // Deep blocks have houses in their middle too, on alleys that are not mapped either.
            if (fabric != Fabric.GARDENS) for (int row = 1; row <= 2; row++) for (var road : order) for (int side = -1; side <= 1; side += 2) along(road, side, row);
            // Corners and ends of streets are too short for a house of the usual size, and where houses stand wall to wall not left open.
            if (fabric == Fabric.ROWS) for (var road : order) for (int side = -1; side <= 1; side += 2) along(road, side, SMALL);
        }

        // Ground is free where it is built up as in a town, and the map lacks most of the buildings round it. False if none is.
        private boolean judge(BitSet walls, BitSet streets) {
            int n = COVER + 1;
            int[] built = new int[n * n], yards = new int[n * n], mapped = new int[n * n];
            BitSet beside = round(walls, (int) Math.round(BESIDE / metre / STEP));
            for (int j = 0; j < COVER; j++) for (int i = 0; i < COVER; i++) {
                int at = (j + 1) * n + i + 1, here = cell((i + .5) * UNITS, (j + .5) * UNITS);
                boolean up = survey.built.get(j * COVER + i), yard = up && !streets.get(here);
                built[at] = built[at - 1] + built[at - n] - built[at - n - 1] + (up ? 1 : 0);
                yards[at] = yards[at - 1] + yards[at - n] - yards[at - n - 1] + (yard ? 1 : 0);
                mapped[at] = mapped[at - 1] + mapped[at - n] - mapped[at - n - 1] + (yard && beside.get(here) ? 1 : 0);
            }
            int wide = (int) Math.round(AROUND / metre / UNITS), close = (int) Math.round(NEAR / metre / UNITS);
            boolean any = false;
            for (int j = 0; j < COVER; j++) for (int i = 0; i < COVER; i++) {
                if (!survey.built.get(j * COVER + i) || survey.tall != null && !(metres(i * UNITS, j * UNITS) >= 0)) continue;
                int all = sum(yards, i, j, wide);
                if (all == 0 || sum(mapped, i, j, wide) > MAPPED * all || sum(built, i, j, close) < TOWN * area(i, j, close)) continue;
                any |= free[j * COVER + i] = !town.kept(latitude(ty, (j + .5) * UNITS), longitude(tx, (i + .5) * UNITS));
            }
            return any;
        }
        private static int sum(int[] table, int i, int j, int reach) {
            int n = COVER + 1, x0 = Math.max(0, i - reach), x1 = Math.min(COVER, i + reach + 1), z0 = Math.max(0, j - reach), z1 = Math.min(COVER, j + reach + 1);
            return table[z1 * n + x1] - table[z0 * n + x1] - table[z1 * n + x0] + table[z0 * n + x0];
        }
        private static int area(int i, int j, int reach) {
            return (Math.min(COVER, i + reach + 1) - Math.max(0, i - reach)) * (Math.min(COVER, j + reach + 1) - Math.max(0, j - reach));
        }

        /** The cells within some cells of a wall, as a square rather than a circle. */
        private static BitSet round(BitSet walls, int reach) {
            BitSet rows = new BitSet(WIDE * WIDE), out = new BitSet(WIDE * WIDE);
            for (int z = 0; z < WIDE; z++) for (int x = walls.nextSetBit(z * WIDE); x >= 0 && x < (z + 1) * WIDE; ) {
                int end = Math.min(walls.nextClearBit(x), (z + 1) * WIDE);
                rows.set(Math.max(z * WIDE, x - reach), Math.min((z + 1) * WIDE, end + reach));
                x = walls.nextSetBit(end);
            }
            for (int z = 0; z < WIDE; z++) for (int x = rows.nextSetBit(z * WIDE); x >= 0 && x < (z + 1) * WIDE; ) {
                int end = Math.min(rows.nextClearBit(x), (z + 1) * WIDE), from = x - z * WIDE, to = end - z * WIDE;
                for (int k = Math.max(0, z - reach); k <= Math.min(WIDE - 1, z + reach); k++) out.set(k * WIDE + from, k * WIDE + to);
                x = rows.nextSetBit(end);
            }
            return out;
        }

        private static int cell(double u, double v) { return ((int) (v / STEP) + BORDER) * WIDE + (int) (u / STEP) + BORDER; }

        /** @param whole whether a cell that is only touched counts too; otherwise its middle has to be inside */
        private static void fill(BitSet out, List<int[]> rings, boolean whole) {
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE, edges = 0;
            for (int[] ring : rings) {
                edges += ring.length / 2;
                for (int i = 1; i < ring.length; i += 2) { low = Math.min(low, ring[i]); high = Math.max(high, ring[i]); }
            }
            double[] cuts = new double[edges];
            for (int z = Math.max(0, Math.floorDiv(low, STEP) + BORDER); z <= Math.min(WIDE - 1, Math.floorDiv(high, STEP) + BORDER); z++) {
                double y = (z - BORDER + .5) * STEP;
                int n = 0;
                for (int[] ring : rings) for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2)
                    if (ring[i + 1] > y != ring[j + 1] > y) cuts[n++] = ring[i] + (y - ring[i + 1]) * (ring[j] - ring[i]) / (double) (ring[j + 1] - ring[i + 1]);
                Arrays.sort(cuts, 0, n);
                for (int i = 0; i + 1 < n; i += 2) {
                    double a = cuts[i] / STEP, b = cuts[i + 1] / STEP;
                    int from = Math.clamp((int) (whole ? Math.floor(a) : Math.ceil(a - .5)) + BORDER, 0, WIDE), to = Math.clamp((int) Math.ceil(whole ? b : b - .5) + BORDER, 0, WIDE);
                    if (from < to) out.set(z * WIDE + from, z * WIDE + to);
                }
            }
        }

        private void line(BitSet out, int[] line, double half) {
            double reach = half / metre / STEP;
            for (int i = 2; i < line.length; i += 2) {
                double x0 = line[i - 2] / (double) STEP + BORDER, z0 = line[i - 1] / (double) STEP + BORDER, x1 = line[i] / (double) STEP + BORDER, z1 = line[i + 1] / (double) STEP + BORDER;
                double dx = x1 - x0, dz = z1 - z0, length = dx * dx + dz * dz;
                for (int z = Math.max(0, (int) (Math.min(z0, z1) - reach)); z <= Math.min(WIDE - 1, Math.max(z0, z1) + reach); z++) {
                    // The part of this row in reach of the line: only so much of it along the slope.
                    double from = Math.min(x0, x1), to = Math.max(x0, x1);
                    if (Math.abs(dz) > 1e-9) {
                        double a = x0 + (z - reach - 1 - z0) * dx / dz, b = x0 + (z + reach + 1 - z0) * dx / dz;
                        from = Math.max(from, Math.min(a, b));
                        to = Math.min(to, Math.max(a, b));
                    }
                    for (int x = Math.max(0, (int) (from - reach)); x <= Math.min(WIDE - 1, to + reach); x++) {
                        double t = length == 0 ? 0 : Math.clamp(((x + .5 - x0) * dx + (z + .5 - z0) * dz) / length, 0, 1);
                        if (Math.hypot(x + .5 - x0 - t * dx, z + .5 - z0 - t * dz) <= reach) out.set(z * WIDE + x);
                    }
                }
            }
        }

        /** Metres to the roofs round a place, between the four cells of the map about it, or NaN. */
        private double metres(double u, double v) {
            double x = Math.clamp(u * HEIGHTS / EXTENT - .5, 0, HEIGHTS - 1), z = Math.clamp(v * HEIGHTS / EXTENT - .5, 0, HEIGHTS - 1), sum = 0, weight = 0;
            for (int j = (int) z; j <= Math.min(HEIGHTS - 1, (int) z + 1); j++) for (int i = (int) x; i <= Math.min(HEIGHTS - 1, (int) x + 1); i++) {
                double share = (1 - Math.abs(x - i)) * (1 - Math.abs(z - j));
                if (survey.tall[j * HEIGHTS + i] < 0) continue;
                sum += share * survey.tall[j * HEIGHTS + i] / 10.0;
                weight += share;
            }
            return weight > .2 ? sum / weight : Double.NaN;
        }

        private static final int SMALL = -1;

        /** Walks a street and sets a house wherever one fits. {@code row} 0 is on the street, {@link #SMALL} too, the others behind that. */
        private void along(CityTile.Road road, int side, int row) {
            int[] line = road.line();
            double[] far = new double[line.length / 2];
            for (int i = 1; i < far.length; i++) far[i] = far[i - 1] + Math.hypot(line[2 * i] - line[2 * i - 2], line[2 * i + 1] - line[2 * i - 1]);
            boolean close = fabric == Fabric.ROWS || fabric == Fabric.TUBES;
            double length = far[far.length - 1], step = (close ? .6 : 1.5) / metre;
            double[] a = new double[2], b = new double[2];
            for (double s = 0; s < length; ) {
                at(line, far, s, a);
                int cell = free(a[0], a[1]);
                if (cell < 0) { s += 6 / metre; continue; }
                // One number for the place, so that a house is the same whatever else the street has.
                long roll = mix(mix(((long) tx << 32) ^ ty) ^ (Math.round(a[0] / 8) << 20) ^ Math.round(a[1] / 8) ^ ((long) (side + 1) << 50) ^ ((long) row << 54));
                double tall = survey.tall == null ? usual : metres(a[0], a[1]);
                if (Double.isNaN(tall)) tall = usual;
                Lot lot = lot(tall, roll, rank(road));
                if (row == SMALL) lot = new Lot(5.5 + 3 * part(roll, 2), 8 + 4 * part(roll, 3), 4.5, 0, 0, false, lot.tall);
                double out = (front(road) + lot.back + Math.max(0, row) * (lot.deep + (close ? 2.5 : 4))) / metre;
                double used = 0, least = Math.max(lot.least, .55 * lot.wide) / metre;
                at(line, far, Math.min(length, s + least), b);
                // Most places have no room for the smallest house, and then there is none for a larger one.
                if (plot(a, b, side, out, least, Math.max(6, .55 * lot.deep) / metre) != null) sizes:
                for (double w : new double[] {1, .75, .55}) for (double d : new double[] {1, .75, .55}) {
                    double wide = lot.wide * w, deep = lot.deep * d;
                    if (wide < lot.least || deep < 6) continue;
                    at(line, far, Math.min(length, s + wide / metre), b);
                    int[] ring = plot(a, b, side, out, wide / metre, deep / metre);
                    if (ring == null) continue;
                    fill(taken, List.of(ring), false);
                    if (!lot.vacant) houses.add(new CityTile.Building(List.of(ring), lot.height(Math.min(wide, deep)), 0, ""));
                    used = wide + lot.gap;
                    break sizes;
                }
                s += used > 0 ? used / metre : step;
            }
        }

        private int free(double u, double v) {
            if (u < 0 || v < 0 || u >= EXTENT || v >= EXTENT) return -1;
            // The middle of a wide street is built up too, but may lie in a cell of its own.
            int i = (int) (u / UNITS), j = (int) (v / UNITS);
            for (int dj = -2; dj <= 2; dj++) for (int di = -2; di <= 2; di++)
                if (i + di >= 0 && j + dj >= 0 && i + di < COVER && j + dj < COVER && free[(j + dj) * COVER + i + di]) return j * COVER + i;
            return -1;
        }

        private static void at(int[] line, double[] far, double s, double[] out) {
            int i = Arrays.binarySearch(far, s);
            if (i < 0) i = -i - 2;
            i = Math.clamp(i, 0, far.length - 2);
            double span = far[i + 1] - far[i], t = span == 0 ? 0 : (s - far[i]) / span;
            out[0] = line[2 * i] + t * (line[2 * i + 2] - line[2 * i]);
            out[1] = line[2 * i + 1] + t * (line[2 * i + 3] - line[2 * i + 1]);
        }

        /** The outline of a house whose front lies along the street from {@code a} to {@code b}, or null if it has no room there. */
        private int[] plot(double[] a, double[] b, int side, double out, double wide, double deep) {
            double dx = b[0] - a[0], dz = b[1] - a[1], chord = Math.hypot(dx, dz);
            if (chord < .85 * wide) return null; // the street ends or turns
            double nx = -dz / chord * side, nz = dx / chord * side;
            double x0 = a[0] + nx * out, z0 = a[1] + nz * out, x1 = b[0] + nx * out, z1 = b[1] + nz * out;
            double[] corners = {x0, z0, x1, z1, x1 + nx * deep, z1 + nz * deep, x0 + nx * deep, z0 + nz * deep};
            int[] ring = new int[8];
            for (int i = 0; i < 8; i++) {
                ring[i] = (int) Math.round(corners[i]);
                if (ring[i] < 0 || ring[i] > EXTENT) return null;
            }
            if (!fits(corners, dx / chord, dz / chord, nx, nz, chord, deep)) return null;
            // Exterior rings go clockwise.
            if (side < 0) for (int i = 0; i < 2; i++) { int s = ring[2 + i]; ring[2 + i] = ring[6 + i]; ring[6 + i] = s; }
            return ring;
        }

        private boolean fits(double[] c, double ax, double az, double nx, double nz, double wide, double deep) {
            // A wall can stand against the next one, so what only touches does not count.
            double inset = .55 * STEP;
            int all = 0, good = 0;
            for (double v = inset; ; v = Math.min(v + STEP * .9, deep - inset)) {
                for (double u = inset; ; u = Math.min(u + STEP * .9, wide - inset)) {
                    double x = c[0] + ax * u + nx * v, z = c[1] + az * u + nz * v;
                    if (taken.get(cell(Math.clamp(x, 0, EXTENT - 1), Math.clamp(z, 0, EXTENT - 1)))) return false;
                    all++;
                    if (free[Math.clamp((int) (z / UNITS), 0, COVER - 1) * COVER + Math.clamp((int) (x / UNITS), 0, COVER - 1)]) good++;
                    if (u >= wide - inset) break;
                }
                if (v >= deep - inset) break;
            }
            return good >= .75 * all;
        }

        /** What stands at a place, in metres: how wide and deep, how far behind the pavement, and how far from the next. */
        private record Lot(double wide, double deep, double least, double back, double gap, boolean vacant, double tall) {
            int height(double narrow) {
                int storeys = (int) Math.clamp(Math.round(Math.min(tall, 4.5 * narrow) / 3), 1, 60);
                return 3 * storeys + 1;
            }
        }

        private Lot lot(double typical, long roll, int rank) {
            double a = part(roll, 0), b = part(roll, 1), c = part(roll, 2), d = part(roll, 3), e = part(roll, 4);
            boolean high = typical >= 9;
            // The height map has a mean of all that stands in some 90 m, sheds and stair huts too, which are not built here.
            double tall = typical * (high ? 1.2 : 1) * (.65 + .7 * a) * (high && b < .12 ? 1.35 : 1) * (high && rank <= 2 ? 1.15 : 1);
            return switch (fabric) {
                case ROWS -> high ? new Lot(12 + 9 * c, 13 + 7 * d, 8, 0, 0, e < .03, tall) : new Lot(7 + 6 * c, 10 + 6 * d, 5, 0, 0, e < .07, tall);
                case TUBES -> new Lot(4.5 + (high ? 4 : 2) * c, 12 + 6 * d, 4, 0, 0, e < .03, tall);
                case YARDS -> high ? new Lot(14 + 10 * c, 12 + 6 * d, 9, 2 + 2 * b, 2.5 + 3 * e, e < .03, tall) : new Lot(7.5 + 5 * c, 8 + 4 * d, 6, 1 + 2 * b, 1.5 + 2.5 * e, e < .05, tall);
                case GARDENS -> high ? new Lot(18 + 20 * c, 11 + 3 * d, 10, 4, 8 + 6 * e, e < .05, tall) : new Lot(9 + 5 * c, 8 + 3 * d, 7, 5 + 3 * b, 5 + 5 * e, e < .04, tall);
                case SLABS -> typical >= 12 ? new Lot(28 + 26 * c, 12 + 3 * d, 14, 5, 9 + 7 * e, e < .05, tall) : new Lot(9 + 6 * c, 9 + 4 * d, 6, .5, e < .4 ? 0 : 2, e < .05, tall);
            };
        }
    }

    private static double part(long roll, int which) { return (mix(roll + which * 0x9E3779B97F4A7C15L) >>> 11) * 0x1p-53; }
    private static long mix(long h) {
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }
}

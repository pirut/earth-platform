package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * The streets of streets-v4: how high they lie, how wide they are, and what they are paved with. Every answer depends on
 * the place and the map alone, never on the chunk, level or thread that asks.
 *
 * <p>Heights come from one smoothed ground, read at the centre line. So a carriageway is level across, climbs evenly, and
 * streets meet at the same height without anything being known about the crossing.
 */
final class CityStreets {
    /** Blocks from a centre line that can belong to its street: the margin every map query has. */
    static final int REACH = 18;
    /** Blocks beside a street in which the ground is brought to its height. */
    private static final int BANK = 6;
    private static final int LOT = 64;
    /**
     * Blocks round a street in which its profile looks at houses, at most. The coverage at its middle mixes four squares, each
     * judged with the eight round it, and its fronts can start half of 48 blocks from there and look {@value #REACH} to the side.
     */
    private static final int PROFILE = Math.max(3 * LOT, 24 + REACH + LOT);
    /** Built share of the ground: a town centre with narrow streets, and one paved throughout. */
    static final double TOWN = .28, CENTRE = .40, DENSE = .48;
    /** Metres between the fronts up to which a street has no room for front gardens. */
    private static final double NARROW = 13;
    /** Blocks past its carriageway over which a street bends the height of one that crosses it, as far as it can be seen. */
    private static final int FADE = 8;
    /** Columns from a doorway over which the ground is brought to its floor, half a block a column. */
    private static final int RAMP = 6;
    /** Blocks by which a street is brought to the end of a bridge at most, and how many it takes for each of them. */
    private static final int LIFT = 4, EASE = 4;
    /** Blocks by which a street is brought down under a bridge at most, and how far along it in full at most. */
    private static final int DIP = 16, UNDER = 32;
    /** Clear blocks a street keeps under a bridge, where the ground has them. */
    private static final int CLEAR = 3;
    static final int GREEN = CityWaterfront.GRASS | CityWaterfront.PITCH | CityWaterfront.SAND | CityWaterfront.OCEAN
            | CityWaterfront.LAKE | CityWaterfront.PIER | CityWaterfront.POOL;
    private static final Set<String> SETTS = Set.of("Germany", "Austria", "Switzerland", "Czechia", "Czech Republic", "Poland", "Slovakia",
            "Hungary", "Slovenia", "Croatia", "Romania", "Bulgaria", "Italy", "France", "Spain", "Portugal", "Luxembourg", "Belgium",
            "Denmark", "Sweden", "Norway", "Finland", "Estonia", "Latvia", "Lithuania", "Netherlands");
    private static final Map<Block, Block> SLABS = Map.ofEntries(Map.entry(GRAY_CONCRETE, DEEPSLATE_TILE_SLAB),
            Map.entry(WHITE_CONCRETE, SMOOTH_QUARTZ_SLAB), Map.entry(YELLOW_TERRACOTTA, BAMBOO_MOSAIC_SLAB), Map.entry(SMOOTH_STONE, SMOOTH_STONE_SLAB),
            Map.entry(POLISHED_ANDESITE, POLISHED_ANDESITE_SLAB), Map.entry(ANDESITE, ANDESITE_SLAB), Map.entry(STONE_BRICKS, STONE_BRICK_SLAB),
            Map.entry(COBBLESTONE, COBBLESTONE_SLAB), Map.entry(BRICKS, BRICK_SLAB), Map.entry(STONE, STONE_SLAB),
            Map.entry(TUFF_BRICKS, TUFF_BRICK_SLAB));

    /**
     * A street's cross-section. {@code width} is the carriageway in metres, 0 to keep the usual one. {@code left} and
     * {@code right} are the blocks from the centre line to where the paving ends on the negative and the positive side, 0
     * for the usual pavement. A null {@code surface} keeps the usual one. {@code leftFront} and
     * {@code rightFront} are the blocks to the usual house front, 0 without one. {@code gutter} is the row beside the
     * carriageway, {@code yard} what lies between that and the pavement along the fronts where there is room for more,
     * and with {@code kerb} the pavement is raised.
     */
    record Section(double width, double left, double right, double leftFront, double rightFront, @Nullable Block surface, Block pavement,
                   @Nullable Block gutter, @Nullable Block yard, boolean kerb, boolean paved) {
        /** Whether the pavement is still raised here. It comes down before the fronts, so nobody steps down into a house. */
        boolean raised(double distance, double side) {
            double front = side > 0 ? rightFront : leftFront;
            return kerb && (front == 0 || distance < front - 1.5);
        }
        /** What a column beside a carriageway of this radius is paved with, its gutter aside. */
        Block beside(double distance, double side, double radius) {
            double front = side > 0 ? rightFront : leftFront;
            return yard == null || front > 0 && (distance > front - 3 || front < radius + 6) ? pavement : yard;
        }
    }

    interface Query { CitySource.Features at(int x, int z, int width); }

    /** The buildings of a 64-block square, a bit for each block whose centre one covers, how many, and their usual height. */
    private record Lots(long[] rows, int count, int houses, int height, String country) {}
    /** A doorway: the middle of its wall, the way along it, half its width, and the block people stand on inside. */
    private record Door(double x, double z, double ax, double az, double half, int ground) {}
    /** The doorways in a square, and the ground of the streets whose profiles their floors go by: west, north, east, south, or null. */
    private record Doors(Door[] doors, double[] streets) {}
    /**
     * Where a street meets the end of a bridge: by how much the smoothed ground is brought up or down, and up to where in full.
     * The bridge goes on in the direction given.
     */
    private record End(double x, double z, double dx, double dz, double by, double flat) {}
    /**
     * Where a street passes under a bridge and lies too high for it, and by how much it is brought down there, in full up to
     * {@code flat} blocks along the street. {@code net} has the streets that go down with it: for some points of each, how far
     * along it they are, and how far it is from there to the bridge, and to the nearest end of any, over streets alone.
     */
    private record Pass(double by, double flat, Map<Road, Ways> net) {
        /** Blocks a street is brought down this far along it. */
        double depth(Ways ways, double along) {
            return Math.max(0, Math.min(Math.min(by, by - (ways.away(ways.passes, along) - flat) / EASE), ways.away(ways.ends, along) / EASE));
        }
    }
    private record Ways(List<double[]> passes, List<double[]> ends) {
        private double away(List<double[]> from, double along) {
            double least = Double.MAX_VALUE;
            for (double[] at : from) least = Math.min(least, at[1] + Math.abs(along - at[0]));
            return least;
        }
    }

    private final CityPlan.Terrain terrain;
    private final Query query, houses;
    private final Function<CitySource.Building, CityBuilding> resolve;
    private final RotatingCache<Long, int[]> nodes = new RotatingCache<>(2048);
    private final RotatingCache<Long, Lots> lots = new RotatingCache<>(2048);
    private final RotatingCache<Long, double[]> cores = new RotatingCache<>(2048);
    private final RotatingCache<Long, Doors> doors = new RotatingCache<>(1024);
    private final RotatingCache<Long, End[]> ends = new RotatingCache<>(1024);
    /** The ways under bridges in a square, and the ground of the streets whose profiles went into them: west, north, east, south, or null. */
    private record Under(Pass[] passes, double[] streets) {}
    private final RotatingCache<Long, Under> passes = new RotatingCache<>(1024);
    /** Profiles, which go by the houses beside a street, and how those were laid then. */
    private record Designs(int laid, RotatingCache<Road, CityRoads> kept) {}
    private volatile Designs designs = new Designs(0, new RotatingCache<>(8192));
    final CityPlots plots;

    /** {@code houses} gives the buildings as they are built, where tall ones can be in parts, and {@code resolve} makes one. */
    CityStreets(CityPlan.Terrain terrain, Query query, Query houses, Function<CitySource.Building, CityBuilding> resolve) {
        this.terrain = terrain;
        this.query = query;
        this.houses = houses;
        this.resolve = resolve;
        plots = new CityPlots(terrain, this, query);
    }

    /** The key of a square for what goes by the houses in it, as they were laid by {@code laid}. */
    static long town(int cx, int cz, int laid) { return town(((long) cx << 32) ^ (cz & 0xffffffffL), laid); }
    static long town(long key, int laid) { return key ^ laid * 0x9E3779B97F4A7C15L; }
    /** What is known of a square already, or null. It lacks what the houses in and round it lack. */
    private <V> V known(RotatingCache<Long, V> kept, long key, int laid, int cx, int cz) {
        V known = kept.get(key);
        if (known != null) terrain.housesKept(laid, (cx - 1) * LOT, (cz - 1) * LOT, 3 * LOT);
        return known;
    }
    /** Ground, or none yet, and that of a street too. */
    static double[] with(@Nullable double[] ground, Road road) {
        return with(ground, new double[] {Math.min(road.x(), road.endX()), Math.min(road.z(), road.endZ()), Math.max(road.x(), road.endX()), Math.max(road.z(), road.endZ())});
    }
    /** Two pieces of ground, either of which can be none, in one: west, north, east, south. */
    static double[] with(@Nullable double[] a, @Nullable double[] b) {
        return a == null ? b : b == null ? a : new double[] {Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]), Math.max(a[3], b[3])};
    }
    /** Something kept lacks what the houses lack that the profiles of the streets on some ground go by. */
    void profilesKept(int laid, double[] ground) {
        int half = (int) Math.ceil(Math.max(ground[2] - ground[0], ground[3] - ground[1]) / 2) + PROFILE;
        terrain.housesKept(laid, (int) Math.floor((ground[0] + ground[2]) / 2) - half, (int) Math.floor((ground[1] + ground[3]) / 2) - half, 2 * half + 1);
    }

    void shed() {
        nodes.shed();
        lots.shed();
        cores.shed();
        doors.shed();
        ends.shed();
        passes.shed();
        designs.kept.shed();
        plots.shed();
    }

    // Height --------------------------------------------------------------------------------------

    /**
     * The smoothed ground: a cubic B-spline over dry ground sampled every {@value #GRID} blocks. A river beside a street
     * doesn't pull it down; where all is water, as under a bridge, it is the water's height. Round the end of a bridge that a
     * street leads to, it goes over to the height the deck starts at.
     */
    final class Field {
        private static final int GRID = 16;
        private final int x0, z0, side;
        private final double[] value;
        private final boolean[] wet;
        private final List<End> ends;
        private final List<Pass> passes;

        Field(double x, double z, double width) { this(x, z, width, near(x, z, width, REACH + EASE * LIFT, CityStreets.this::ends), near(x, z, width, UNDER + EASE * DIP, CityStreets.this::passes)); }

        private Field(double x, double z, double width, List<End> ends, List<Pass> passes) {
            this.ends = ends;
            this.passes = passes;
            x0 = Math.floorDiv((int) Math.floor(x), GRID) - 1;
            z0 = Math.floorDiv((int) Math.floor(z), GRID) - 1;
            side = (int) Math.ceil(width / GRID) + 5;
            value = new double[side * side];
            wet = new boolean[side * side];
            Arrays.fill(value, Double.NaN);
        }

        double at(double x, double z) { return base(x, z) + lift(x, z); }

        private double base(double x, double z) {
            double u = x / GRID - x0, v = z / GRID - z0;
            int i = (int) Math.floor(u), j = (int) Math.floor(v);
            u -= i;
            v -= j;
            double sum = 0, whole = 0;
            for (int b = 0; b < 4; b++) {
                double wv = spline(b, v);
                for (int a = 0; a < 4; a++) {
                    int k = (j - 1 + b) * side + i - 1 + a;
                    double value = node(k);
                    double w = wv * spline(a, u) * (wet[k] ? 1e-4 : 1);
                    sum += w * value;
                    whole += w;
                }
            }
            return sum / whole;
        }

        /** What the ends of bridges change. */
        private double lift(double x, double z) {
            double by = 0, weight = 0;
            for (End end : ends) {
                double w = Math.min(1, 1 - (Math.hypot(x - end.x, z - end.z) - end.flat) / (EASE * Math.abs(end.by)));
                if (!(w > 0)) continue;
                // What passes below the bridge isn't lifted with the street that leads to it.
                if (end.by > 0) w *= Math.clamp(1 - ((x - end.x) * end.dx + (z - end.z) * end.dz) / end.flat, 0, 1);
                by += w * end.by;
                weight += w;
            }
            return by / Math.max(1, weight);
        }

        /**
         * How far a street is brought down at a point of its centre line to pass under a bridge, as a negative number; NaN if it has
         * nothing to do with any. It goes down and up again by a quarter of a block for each block along the streets, and not at all
         * where it leads to a bridge itself.
         */
        double dip(Road road, double x, double z) {
            double by = Double.NaN, along = 0;
            for (Pass pass : passes) {
                Ways ways = pass.net.get(road);
                if (ways == null) continue;
                if (Double.isNaN(by)) {
                    by = 0;
                    along = Math.hypot(x - road.x(), z - road.z());
                }
                by = Math.min(by, -pass.depth(ways, along));
            }
            return by;
        }

        private double node(int k) {
            if (Double.isNaN(value[k])) {
                int node = CityStreets.this.node(x0 + k % side, z0 + k / side);
                wet[k] = (node & 1) != 0;
                value[k] = node >> 1;
            }
            return value[k];
        }

        private static double spline(int i, double t) {
            double s = 1 - t;
            return switch (i) {
                case 0 -> s * s * s / 6;
                case 1 -> (3 * t * t * t - 6 * t * t + 4) / 6;
                case 2 -> (3 * s * s * s - 6 * s * s + 4) / 6;
                default -> t * t * t / 6;
            };
        }
    }

    /** The height at a node, twice, and one more if that is water's. Neighbouring chunks and all levels share them. */
    private int node(int i, int j) {
        long key = ((long) (i >> 3) << 32) ^ (j >> 3 & 0xffffffffL);
        int[] square = nodes.get(key);
        if (square == null) {
            square = new int[64];
            Arrays.fill(square, Integer.MIN_VALUE);
            int[] raced = nodes.putIfAbsent(key, square);
            if (raced != null) square = raced;
        }
        int k = (j & 7) * 8 + (i & 7), known = square[k];
        if (known != Integer.MIN_VALUE) return known;
        int x = i * Field.GRID, z = j * Field.GRID, land, water;
        int[] ground = terrain.groundAndWater(x, z);
        land = ground[0];
        water = ground[1];
        // Threads that get here together write the same number.
        return square[k] = 2 * Math.max(land, water) + (water > land ? 1 : 0);
    }

    private interface Squares<T> { T[] at(int cx, int cz); }

    /** What can be felt in an area from some blocks away. */
    private static <T> List<T> near(double x, double z, double width, int far, Squares<T> squares) {
        List<T> out = new ArrayList<>();
        int east = Math.floorDiv((int) Math.ceil(x + width) + far, LOT), south = Math.floorDiv((int) Math.ceil(z + width) + far, LOT);
        for (int cz = Math.floorDiv((int) Math.floor(z) - far, LOT); cz <= south; cz++)
            for (int cx = Math.floorDiv((int) Math.floor(x) - far, LOT); cx <= east; cx++) out.addAll(Arrays.asList(squares.at(cx, cz)));
        return out;
    }

    private End[] ends(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        End[] known = ends.get(key);
        if (known != null) return known;
        List<Road> roads = query.at(cx * LOT, cz * LOT, LOT).roads();
        // Copies from two tiles are one end.
        Map<List<Double>, End> found = new TreeMap<>(Comparator.<List<Double>>comparingDouble(List::getFirst).thenComparingDouble(List::getLast));
        for (Road bridge : roads) if (bridge.bridge()) for (int side = 0; side < 2; side++) {
            double x = side == 0 ? bridge.x() : bridge.endX(), z = side == 0 ? bridge.z() : bridge.endZ();
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
            if (Math.floorDiv(bx, LOT) != cx || Math.floorDiv(bz, LOT) != cz || (side == 0 ? bridge.before() : bridge.after()) > .01) continue;
            if (roads.stream().noneMatch(r -> !r.bridge() && r.layer() >= 0
                    && java.awt.geom.Line2D.ptSegDist(r.x(), r.z(), r.endX(), r.endZ(), x, z) < .5)) continue;
            int[] ground = terrain.groundAndWater(bx, bz);
            double flat = CityRoads.design(bridge, CityPlan.rank(bridge.kind()), scale(bridge)).extent;
            // The deck ends in a half circle. The street comes out from under it that far before the end of the line.
            double length = (side == 0 ? 1 : -1) * Math.max(Math.hypot(bridge.endX() - bridge.x(), bridge.endZ() - bridge.z()), .01);
            double dx = (bridge.endX() - bridge.x()) / length, dz = (bridge.endZ() - bridge.z()) / length;
            double rimX = x - flat * dx, rimZ = z - flat * dz;
            double by = Math.max(ground[0], ground[1]) + 1 - new Field(rimX, rimZ, 1, List.of(), List.of()).at(rimX, rimZ);
            found.merge(List.of(x, z), new End(x, z, dx, dz, Math.clamp(by, -LIFT, LIFT), flat), CityStreets::wider);
        }
        End[] made = found.values().toArray(End[]::new), raced = ends.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    /** Of the bridges that end at one point, in an order that doesn't depend on the map's. */
    private static End wider(End a, End b) {
        return a.flat != b.flat ? a.flat > b.flat ? a : b : a.dx != b.dx ? a.dx < b.dx ? a : b : a.dz <= b.dz ? a : b;
    }

    /**
     * Where streets pass under a bridge between its ends with less room than {@value #CLEAR} blocks. There they are brought down
     * by what is missing, but not below the ground. If that is too much they stay as they are, and end at the deck.
     */
    private Pass[] passes(int cx, int cz) { return under(cx, cz).passes; }

    private Under under(int cx, int cz) {
        int laid = terrain.housesLaid();
        long key = town(cx, cz, laid);
        Under known = known(passes, key, laid, cx, cz);
        if (known != null) {
            if (known.streets != null) profilesKept(laid, known.streets);
            return known;
        }
        double[] streets = null;
        List<Pass> found = new ArrayList<>();
        List<Road> roads = query.at(cx * LOT, cz * LOT, LOT).roads();
        Streets net = null;
        for (Road bridge : roads) if (bridge.bridge()) for (Road road : roads) {
            if (road.bridge()) continue;
            double bx = bridge.endX() - bridge.x(), bz = bridge.endZ() - bridge.z(), span = Math.hypot(bx, bz);
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
            if (span < .01 || length < .01) continue;
            bx /= span;
            bz /= span;
            dx /= length;
            dz /= length;
            double sine = bx * dz - bz * dx, cosine = Math.abs(bx * dx + bz * dz);
            if (Math.abs(sine) < .3) continue;
            double s = ((road.x() - bridge.x()) * dz - (road.z() - bridge.z()) * dx) / sine;
            double t = ((road.x() - bridge.x()) * bz - (road.z() - bridge.z()) * bx) / sine;
            if (s < 0 || s > span || t < 0 || t > length) continue;
            double x = bridge.x() + s * bx, z = bridge.z() + s * bz;
            int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
            if (Math.floorDiv(ix, LOT) != cx || Math.floorDiv(iz, LOT) != cz) continue;
            double wide = CityRoads.design(bridge, CityPlan.rank(bridge.kind()), scale(bridge)).extent;
            // A street the bridge ends at goes over to its deck.
            if (Math.min(bridge.before() + s, bridge.after() + span - s) <= wide || terrain.water(ix, iz) > terrain.land(ix, iz)) continue;
            CityRoads design = design(road, CityPlan.rank(road.kind()));
            streets = with(streets, road);
            // The lowest the deck gets over the street, from one side of it to the other.
            double half = (Math.min(design.extent, design.radius + 2) + wide * cosine) / Math.abs(sine);
            int deck = Integer.MAX_VALUE;
            for (double e = -Math.ceil(half); e <= half + 1; e++) {
                double at = Math.clamp(s + e, 0, span);
                deck = Math.min(deck, terrain.land((int) Math.floor(bridge.x() + at * bx), (int) Math.floor(bridge.z() + at * bz))
                        + CityPlan.rise(bridge, Math.min(bridge.before() + at, bridge.after() + span - at)));
            }
            double flat = Math.min(UNDER, 1 + (wide + design.extent * cosine) / Math.abs(sine)), by = 0;
            Field field = new Field(x - flat, z - flat, 2 * flat, near(x - flat, z - flat, 2 * flat, REACH + EASE * LIFT, this::ends), List.of());
            for (double e = -Math.floor(flat); e <= flat; e++) {
                double at = Math.clamp(t + e, 0, length), px = road.x() + at * dx, pz = road.z() + at * dz, height = field.at(px, pz);
                if (Math.round(2 * height) >> 1 < deck - 1 - CLEAR) continue;
                by = Math.max(by, height - Math.max(deck - 2 - CLEAR, CityPlan.grade(terrain, (int) Math.floor(px), (int) Math.floor(pz), dx, dz)));
            }
            if (by <= 0 || by > DIP) continue;
            if (net == null) {
                int far = UNDER + EASE * DIP + REACH;
                net = new Streets(cx * LOT - far, cz * LOT - far, LOT + 2 * far);
                for (Road near : net.roads) streets = with(streets, near);
            }
            Map<Road, Ways> ways = net.from(road, t, flat + EASE * by);
            Pass pass = new Pass(by, flat, ways);
            // Too close to where the street leads up to a bridge it has no way down.
            if (ways.containsKey(road) && pass.depth(ways.get(road), t) >= by - .01) found.add(pass);
        }
        Under made = new Under(found.toArray(Pass[]::new), streets), raced = passes.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    /** The streets of an area and where they touch, to measure how far it is over them. */
    private final class Streets {
        private static final double TOUCH = .6;
        private record Step(double away, int road, double at) {}
        /** Another street, and how far along this one and that one they touch. */
        private record Touch(int road, double at, double there) {}

        private final List<Road> roads = new ArrayList<>();
        private final List<Touch>[] touches;
        private final List<double[]>[] ends;

        @SuppressWarnings("unchecked")
        Streets(int x, int z, int width) {
            List<Road> all = query.at(x, z, width).roads();
            for (Road road : all) if (!road.bridge() && length(road) >= .01) roads.add(road);
            touches = new List[roads.size()];
            List<Step> from = new ArrayList<>();
            for (Road bridge : all) if (bridge.bridge()) for (int side = 0; side < 2; side++) {
                if ((side == 0 ? bridge.before() : bridge.after()) > .01) continue;
                double ex = side == 0 ? bridge.x() : bridge.endX(), ez = side == 0 ? bridge.z() : bridge.endZ();
                for (int i = 0; i < roads.size(); i++) if (on(roads.get(i), ex, ez, TOUCH)) from.add(new Step(-wide(roads.get(i)), i, along(roads.get(i), ex, ez)));
            }
            // The paving at the end of the bridge is at the deck's height as far as it reaches.
            ends = spread(from, UNDER + 2 * EASE * DIP);
        }

        Map<Road, Ways> from(Road road, double at, double far) {
            Map<Road, Ways> out = new HashMap<>();
            int start = roads.indexOf(road);
            if (start < 0) return out;
            List<double[]>[] found = spread(List.of(new Step(0, start, at)), far);
            for (int i = 0; i < found.length; i++) if (found[i] != null) out.put(roads.get(i), new Ways(found[i], ends[i] == null ? List.of() : ends[i]));
            return out;
        }

        @SuppressWarnings("unchecked")
        private List<double[]>[] spread(List<Step> from, double far) {
            List<double[]>[] out = new List[roads.size()];
            var open = new PriorityQueue<>(Comparator.comparingDouble(Step::away));
            open.addAll(from);
            while (!open.isEmpty()) {
                Step step = open.remove();
                if (out[step.road] == null) out[step.road] = new ArrayList<>(2);
                boolean known = false;
                for (double[] at : out[step.road]) known |= at[1] + Math.abs(at[0] - step.at) <= step.away + 1e-6;
                if (known) continue;
                out[step.road].add(new double[] {step.at, step.away});
                for (Touch touch : touches(step.road)) {
                    double away = step.away + Math.abs(touch.at - step.at);
                    if (away <= far) open.add(new Step(away, touch.road, touch.there));
                }
            }
            return out;
        }

        private List<Touch> touches(int i) {
            if (touches[i] != null) return touches[i];
            List<Touch> out = new ArrayList<>();
            Road a = roads.get(i);
            for (int j = 0; j < roads.size(); j++) {
                Road b = roads.get(j);
                if (j == i) continue;
                double dx = a.endX() - a.x(), dz = a.endZ() - a.z(), ex = b.endX() - b.x(), ez = b.endZ() - b.z(), det = dx * ez - dz * ex;
                // One that runs up to the paving of another joins it, even if the map leaves a gap. One beside it doesn't.
                double reach = a.layer() != b.layer() || Math.abs(det) < .5 * length(a) * length(b) ? TOUCH : wide(a) + wide(b);
                if (Math.max(a.x(), a.endX()) + reach < Math.min(b.x(), b.endX()) || Math.max(b.x(), b.endX()) + reach < Math.min(a.x(), a.endX())
                        || Math.max(a.z(), a.endZ()) + reach < Math.min(b.z(), b.endZ()) || Math.max(b.z(), b.endZ()) + reach < Math.min(a.z(), a.endZ())) continue;
                int before = out.size();
                for (int side = 0; side < 2; side++) {
                    double x = side == 0 ? b.x() : b.endX(), z = side == 0 ? b.z() : b.endZ();
                    if (on(a, x, z, reach)) out.add(new Touch(j, along(a, x, z), side == 0 ? 0 : length(b)));
                    x = side == 0 ? a.x() : a.endX();
                    z = side == 0 ? a.z() : a.endZ();
                    if (on(b, x, z, reach)) out.add(new Touch(j, side == 0 ? 0 : length(a), along(b, x, z)));
                }
                // The map can leave out the point where two streets cross.
                if (out.size() > before || a.layer() != b.layer()) continue;
                if (Math.abs(det) < 1e-6) continue;
                double s = ((b.x() - a.x()) * ez - (b.z() - a.z()) * ex) / det, t = ((b.x() - a.x()) * dz - (b.z() - a.z()) * dx) / det;
                if (s >= 0 && s <= 1 && t >= 0 && t <= 1) out.add(new Touch(j, s * length(a), t * length(b)));
            }
            return touches[i] = out;
        }

        private static double length(Road r) { return Math.hypot(r.endX() - r.x(), r.endZ() - r.z()); }
        private double wide(Road r) { return design(r, CityPlan.rank(r.kind())).extent; }
        private static boolean on(Road r, double x, double z, double reach) { return java.awt.geom.Line2D.ptSegDist(r.x(), r.z(), r.endX(), r.endZ(), x, z) < reach; }
        private static double along(Road r, double x, double z) {
            double length = length(r);
            return Math.clamp(((x - r.x()) * (r.endX() - r.x()) + (z - r.z()) * (r.endZ() - r.z())) / length, 0, length);
        }
    }

    Field field(int x0, int z0, int width) { return new Field(x0 - REACH - 1, z0 - REACH - 1, width + 2 * REACH + 2); }

    double smooth(double x, double z) { return new Field(x, z, 1).at(x, z); }

    /**
     * The height of a building's ground floor: level with the paving at its front, or half a block above it. A floor below
     * the paving would leave less than two blocks under the lintel.
     */
    int doorstep(double x, double z) {
        Field field = null;
        Grade grade = null;
        for (Road road : at(x, z)) {
            double length = Math.hypot(road.endX() - road.x(), road.endZ() - road.z());
            if (road.bridge() || length < .01) continue;
            if (field == null) {
                field = new Field(x - REACH - 1, z - REACH - 1, 2 * REACH + 2);
                grade = new Grade();
            }
            grade.reach(field, design(road, CityPlan.rank(road.kind())), road, CityPlan.rank(road.kind()), length, x, z);
        }
        return grade == null || !grade.covered ? (int) Math.round(smooth(x, z)) : grade.halves(field, x, z, false) + 1 >> 1;
    }

    /** Ground, or none yet, and that of the streets whose profiles {@link #doorstep} goes by: those at it, and those of the ways under bridges near it. */
    private double[] doorstepStreets(@Nullable double[] ground, double x, double z) {
        boolean paved = false;
        for (Road road : at(x, z)) if (!road.bridge()) {
            ground = with(ground, road);
            paved = true;
        }
        if (!paved) return ground;
        for (double[] under : near(x - REACH - 1, z - REACH - 1, 2 * REACH + 2, UNDER + EASE * DIP, (cx, cz) -> new double[][] {under(cx, cz).streets})) ground = with(ground, under);
        return ground;
    }

    CityBuilding building(CitySource.Building house) { return resolve.apply(house); }

    /** The top full block of a pavement, or {@link CityPlan#NO_FOOTING} where there is none or the street goes down to pass under a bridge. */
    int paving(int x, int z) {
        Field field = field(x, z, 1);
        Grade grade = new Grade();
        List<Road> roads = at(x, z);
        for (Road road : roads) {
            double length = Math.hypot(road.endX() - road.x(), road.endZ() - road.z());
            if (!road.bridge() && length >= .01) grade.reach(field, design(road, CityPlan.rank(road.kind())), road, CityPlan.rank(road.kind()), length, x + .5, z + .5);
        }
        return !grade.covered || grade.dips() ? CityPlan.NO_FOOTING : grade.halves(field, x + .5, z + .5) >> 1;
    }

    /** What the streets that reach a column make of its height. Streets blend where they cross, so none ends in a step. */
    static final class Grade {
        private static final int WIDE = 8;
        /** For each street: height at the centre line, distance from it, radius, direction, whether it is on this column, rank, and how far it dips. */
        private double[] data = new double[3 * WIDE];
        private Road[] roads = new Road[3];
        private int n;
        /** Whether one is on this column, and one that isn't a path. */
        private boolean covered, street, raised, on;
        private double closest = Double.MAX_VALUE;
        private int low = Integer.MIN_VALUE, high = Integer.MAX_VALUE;

        /** Blocks from its centre line up to which a street bends others. */
        static double fade(double radius) { return Math.min(radius + FADE, REACH); }

        void add(Field field, CityRoads design, Road road, int rank, double distance, double side, double px, double pz, double dx, double dz, boolean covers) {
            if (n == roads.length) {
                data = Arrays.copyOf(data, 2 * data.length);
                roads = Arrays.copyOf(roads, 2 * n);
            }
            int k = 0;
            while (k < n && !(data[k * WIDE + 6] == rank && copies(roads[k], road))) k++;
            int i = k * WIDE;
            // Two tiles can each have their piece of one street. It counts once, as the piece that is closer.
            if (k < n && (data[i + 5] > 0 != covers ? !covers : data[i + 1] <= distance)) return;
            if (k == n) n++;
            roads[k] = road;
            data[i] = field.at(px, pz);
            data[i + 7] = field.dip(road, px, pz);
            data[i + 1] = distance;
            data[i + 2] = design.radius;
            data[i + 3] = dx;
            data[i + 4] = dz;
            data[i + 5] = covers ? 1 : 0;
            data[i + 6] = rank;
            if (!covers) return;
            covered = true;
            if (rank > 1 != street) {
                if (street) return;
                street = true;
                closest = Double.MAX_VALUE;
            }
            double out = distance - design.radius;
            if (out < closest) {
                closest = out;
                on = out <= 0;
                raised = rank > 1 && design.section != null && design.section.raised(distance, side);
            }
        }

        /** Whether two roads run along one line for a block or more, as the copies of one do that two tiles cut at their edges. */
        static boolean copies(Road a, Road b) {
            if (!a.kind().equals(b.kind()) || a.layer() != b.layer()) return false;
            double dx = a.endX() - a.x(), dz = a.endZ() - a.z(), length = Math.hypot(dx, dz);
            dx /= length;
            dz /= length;
            double from = (b.x() - a.x()) * dx + (b.z() - a.z()) * dz, to = (b.endX() - a.x()) * dx + (b.endZ() - a.z()) * dz;
            double low = Math.clamp(from, 0, length), high = Math.clamp(to, 0, length);
            if (Math.abs(high - low) < 1) return false;
            double off = (b.x() - a.x()) * dz - (b.z() - a.z()) * dx, change = ((b.endX() - a.x()) * dz - (b.endZ() - a.z()) * dx - off) / (to - from);
            return Math.abs(off + (low - from) * change) < .8 && Math.abs(off + (high - from) * change) < .8;
        }

        /** Adds a street that isn't on this column but close enough to bend one that is. */
        void near(Field field, CityRoads design, Road road, int rank, double length, double x, double z) {
            reach(field, design, road, rank, length, x, z, false);
        }

        void reach(Field field, CityRoads design, Road road, int rank, double length, double x, double z) {
            reach(field, design, road, rank, length, x, z, true);
        }

        private void reach(Field field, CityRoads design, Road road, int rank, double length, double x, double z, boolean both) {
            double dx = (road.endX() - road.x()) / length, dz = (road.endZ() - road.z()) / length;
            double t = Math.clamp((x - road.x()) * dx + (z - road.z()) * dz, 0, length), px = road.x() + t * dx, pz = road.z() + t * dz;
            double distance = Math.hypot(x - px, z - pz), side = (x - road.x()) * dz - (z - road.z()) * dx;
            boolean covers = design.contains(distance, side);
            if (covers && !both || !covers && (rank < 2 || distance >= fade(design.radius))) return;
            add(field, design, road, rank, distance, side, px, pz, dx, dz, covers);
        }

        /** Beside a doorway the paving keeps to heights one can walk in from. */
        void door(int low, int high) {
            this.low = low;
            this.high = high;
        }

        boolean dips() {
            for (int i = 7; i < n * WIDE; i += WIDE) if (data[i] < 0) return true;
            return false;
        }

        /** The surface in half blocks: twice the height of the top full block, and one more for a slab on it. */
        int halves(Field field, double x, double z) { return halves(field, x, z, true); }

        private int halves(Field field, double x, double z, boolean kerb) {
            int main = -1;
            for (int i = 0; i < n * WIDE; i += WIDE) if (data[i + 5] > 0 && data[i + 6] > 1 == street
                    && (main < 0 || data[i + 1] - data[i + 2] < data[main + 1] - data[main + 2])) main = i;
            double sum = 0, weight = 0, out = data[main + 1] - data[main + 2], dip = Double.isNaN(data[main + 7]) ? 0 : data[main + 7];
            for (int i = 0; i < n * WIDE; i += WIDE) {
                if (street && data[i + 6] < 2) continue;
                double w = 1 - data[i + 1] / fade(data[i + 2]);
                // One that runs the same way, such as the next piece of a bent street, only counts where they touch.
                double cross = Math.min(1, 2 * Math.abs(data[i + 3] * data[main + 4] - data[i + 4] * data[main + 3]));
                w = Math.max(i == main ? 1e-3 : 0, w * Math.abs(w)) * (cross + (1 - cross) * Math.max(0, 1 - (data[i + 1] - data[i + 2] - out) / 3));
                // One beside it, or that has nothing to do with the bridge, neither brings it down nor keeps it up.
                double with = i == main || Double.isNaN(data[main + 7]) || Double.isNaN(data[i + 7]) ? dip : dip + cross * (data[i + 7] - dip);
                sum += w * (data[i] + with);
                weight += w;
            }
            double height = sum / weight, t = Math.clamp((out - 1) / 7, 0, 1);
            // Beside the carriageway the paving runs over to the ground the houses stand on. So do the outer lanes of a very
            // wide street, which has no room left to fade: whatever lies beside it meets it at that height.
            if (data[main + 2] > REACH - FADE) t = Math.max(t, Math.clamp((data[main + 1] - REACH + FADE) / FADE, 0, 1));
            if (t > 0) height += t * (field.at(x, z) + dip - height);
            int halves = (int) Math.round(2 * height) + (kerb && !on && raised ? 1 : 0);
            return on || low == Integer.MIN_VALUE ? halves : Math.clamp(halves, low, high);
        }
    }

    // Doors ---------------------------------------------------------------------------------------

    private Door[] doors(int cx, int cz) {
        int laid = terrain.housesLaid();
        long key = town(cx, cz, laid);
        Doors known = known(doors, key, laid, cx, cz);
        if (known != null) {
            if (known.streets != null) profilesKept(laid, known.streets);
            return known.doors;
        }
        double[] streets = null;
        List<Door> found = new ArrayList<>();
        for (var building : houses.at(cx * LOT, cz * LOT, LOT).buildings()) {
            if (building.base() != 0) continue;
            CityBuilding made = resolve.apply(building);
            // A home finds a place for its own door once the streets are laid, with steps where it needs them. A ruin has none.
            if (made.home || made.use == CityUse.RUINS) continue;
            double[] outline = made.rings.getFirst();
            int to = made.front, from = to == 0 ? outline.length - 2 : to - 2;
            double x = (outline[from] + outline[to]) / 2, z = (outline[from + 1] + outline[to + 1]) / 2;
            if (Math.floorDiv((int) Math.floor(x), LOT) != cx || Math.floorDiv((int) Math.floor(z), LOT) != cz) continue;
            if (Math.hypot(outline[to] - outline[from], outline[to + 1] - outline[from + 1]) < 4) continue;
            found.add(new Door(x, z, made.ax, made.az, made.house ? .75 : 1.45, made.ground));
            streets = doorstepStreets(streets, x, z);
        }
        Doors made = new Doors(found.toArray(Door[]::new), streets), raced = doors.putIfAbsent(key, made);
        return raced == null ? made.doors : raced.doors;
    }

    /** For each column of a chunk, the floor of the nearest doorway in its low bits and the columns to it above; null without any. */
    @Nullable int[][] entrances(int x0, int z0, int target) {
        int[][] out = null;
        double[] nearest = null;
        int minX = target < 0 ? 0 : target & 15, maxX = target < 0 ? 15 : minX, minZ = target < 0 ? 0 : target >> 4, maxZ = target < 0 ? 15 : minZ;
        for (int cz = Math.floorDiv(z0 + minZ - RAMP - 2, LOT); cz <= Math.floorDiv(z0 + maxZ + RAMP + 2, LOT); cz++)
            for (int cx = Math.floorDiv(x0 + minX - RAMP - 2, LOT); cx <= Math.floorDiv(x0 + maxX + RAMP + 2, LOT); cx++) for (Door door : doors(cx, cz)) {
                int wide = RAMP + 2;
                int x1 = Math.max(minX, (int) Math.floor(door.x) - x0 - wide), x2 = Math.min(maxX, (int) Math.floor(door.x) - x0 + wide);
                int z1 = Math.max(minZ, (int) Math.floor(door.z) - z0 - wide), z2 = Math.min(maxZ, (int) Math.floor(door.z) - z0 + wide);
                for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                    double bx = x0 + x + .5 - door.x, bz = z0 + z + .5 - door.z;
                    double t = Math.clamp(bx * door.ax + bz * door.az, -door.half, door.half);
                    double distance = Math.hypot(bx - t * door.ax, bz - t * door.az);
                    int columns = Math.max(0, (int) Math.floor(distance - .6)), i = z * 16 + x;
                    if (columns >= RAMP) continue;
                    if (out == null) {
                        out = new int[256][];
                        nearest = new double[256];
                    }
                    if (out[i] != null && (nearest[i] < distance || nearest[i] == distance && out[i][0] >= door.ground)) continue;
                    nearest[i] = distance;
                    out[i] = new int[] {door.ground, columns};
                }
            }
        return out;
    }

    /** Whether a point is within some blocks of a doorway that isn't a home's. */
    boolean doorway(double x, double z, double within) {
        for (int cz = Math.floorDiv((int) Math.floor(z - within), LOT); cz <= Math.floorDiv((int) Math.floor(z + within), LOT); cz++)
            for (int cx = Math.floorDiv((int) Math.floor(x - within), LOT); cx <= Math.floorDiv((int) Math.floor(x + within), LOT); cx++)
                for (Door door : doors(cx, cz)) if (Math.hypot(door.x - x, door.z - z) < within) return true;
        return false;
    }

    // Bridges -------------------------------------------------------------------------------------

    /** Whether the map says how wide a road is. */
    private static boolean sized(Road road) { return road.info() != null && (road.info().width() > 0 || road.info().lanes() > 0); }

    /** The roads at a point, in an order that doesn't depend on the map's. */
    List<Road> at(double x, double z) {
        return query.at((int) Math.floor(x), (int) Math.floor(z), 1).roads().stream().sorted(CityPlan.ROAD_ORDER).toList();
    }

    /** The slab that looks like a paving block, or null. */
    static BlockState slab(Block block) {
        Block slab = SLABS.get(block);
        return slab == null ? null : slab.defaultBlockState();
    }

    // Buildings -----------------------------------------------------------------------------------

    private Lots lots(int x, int z) {
        int cx = Math.floorDiv(x, LOT), cz = Math.floorDiv(z, LOT);
        int laid = terrain.housesLaid();
        long key = town(cx, cz, laid);
        Lots known = known(lots, key, laid, cx, cz);
        if (known != null) return known;
        int x0 = cx * LOT, z0 = cz * LOT, count = 0;
        long[] rows = new long[LOT];
        List<CitySource.Building> buildings = query.at(x0, z0, LOT).buildings();
        for (var building : buildings) if (building.base() == 0) fill(rows, building.rings(), x0, z0);
        for (long row : rows) count += Long.bitCount(row);
        int[] heights = buildings.stream().filter(b -> b.base() == 0).mapToInt(CitySource.Building::height).sorted().toArray();
        String country = "";
        for (int i = 0; i < 5 && country.isEmpty(); i++)
            country = terrain.country(x0 + (i == 0 ? LOT / 2 : i % 2 * (LOT - 1)), z0 + (i == 0 ? LOT / 2 : i / 3 * (LOT - 1)));
        Lots made = new Lots(rows, count, heights.length, heights.length == 0 ? 0 : heights[heights.length * 3 / 4], country);
        Lots raced = lots.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    interface Span { void take(int row, int from, int to); }

    private static void fill(long[] rows, List<double[]> rings, int x0, int z0) {
        spans(rings, x0, z0, LOT, (row, from, to) -> rows[row] |= (to - from == LOT ? -1L : (1L << to - from) - 1) << from);
    }

    /** The blocks of a square whose centre a building covers, a row at a time. */
    static void spans(List<double[]> rings, int x0, int z0, int wide, Span out) {
        double north = Double.MAX_VALUE, south = -Double.MAX_VALUE;
        double[] outline = rings.getFirst();
        for (int i = 1; i < outline.length; i += 2) {
            north = Math.min(north, outline[i]);
            south = Math.max(south, outline[i]);
        }
        double[] cuts = new double[16];
        for (int row = Math.max(0, (int) Math.ceil(north - z0 - .5)); row < wide && z0 + row + .5 <= south; row++) {
            double z = z0 + row + .5;
            int n = 0;
            for (double[] p : rings) for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
                if (p[i + 1] > z == p[j + 1] > z) continue;
                if (n == cuts.length) cuts = Arrays.copyOf(cuts, 2 * n);
                cuts[n++] = p[i] + (z - p[i + 1]) * (p[j] - p[i]) / (p[j + 1] - p[i + 1]);
            }
            Arrays.sort(cuts, 0, n);
            for (int k = 0; k + 1 < n; k += 2) {
                int from = Math.max(0, (int) Math.ceil(cuts[k] - x0 - .5)), to = Math.min(wide, (int) Math.ceil(cuts[k + 1] - x0 - .5));
                if (from < to) out.take(row, from, to);
            }
        }
    }

    /** Looks up what is built on, and keeps the square it looked at last. */
    final class Built {
        private int cx = Integer.MIN_VALUE, cz;
        private long[] rows;
        boolean at(double x, double z) {
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
            if (rows == null || Math.floorDiv(bx, LOT) != cx || Math.floorDiv(bz, LOT) != cz) {
                cx = Math.floorDiv(bx, LOT);
                cz = Math.floorDiv(bz, LOT);
                rows = lots(bx, bz).rows;
            }
            return (rows[Math.floorMod(bz, LOT)] >>> Math.floorMod(bx, LOT) & 1) != 0;
        }
    }

    /**
     * How much of a square is built on, counted in full only in a town: thirty houses in the nine squares round it, or
     * tall ones. A farm with large sheds has neither. The second number is those houses.
     */
    private double[] core(int cx, int cz) {
        int laid = terrain.housesLaid();
        long key = town(cx, cz, laid);
        double[] known = known(cores, key, laid, cx, cz);
        if (known != null) return known;
        Lots here = lots(cx * LOT, cz * LOT);
        double share = here.count / (double) (LOT * LOT);
        int houses = 0;
        if (share > 0) {
            double high = 0, count = 0;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                Lots there = i == 0 && j == 0 ? here : lots((cx + i) * LOT, (cz + j) * LOT);
                houses += there.houses;
                high += there.height * (double) there.count;
                count += there.count;
            }
            share *= Math.clamp(Math.max((houses - 15) / 15.0, (high / count - 12) / 6), 0, 1);
        }
        double[] made = {share, houses};
        cores.put(key, made);
        return made;
    }

    /** What a place is like, without steps: the built share, the houses round it, and the share from which all of the ground is paved. */
    double[] town(double x, double z) {
        Cover here = new Cover(x, z, 0);
        double[] crowd = new double[here.share.length];
        for (int i = 0; i < crowd.length; i++) crowd[i] = core(here.x0 + i % here.wide, here.z0 + i / here.wide)[1];
        here.dense(x, z);
        return new double[] {here.at(x, z), here.at(crowd, x, z), here.at(here.limit, x, z)};
    }

    String country(int x, int z) { return lots(x, z).country; }

    /** Whether a street or path runs over a point. */
    boolean covered(double x, double z) {
        for (Road road : at(x, z)) {
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
            if (road.bridge() || length < .01) continue;
            double t = Math.clamp(((x - road.x()) * dx + (z - road.z()) * dz) / (length * length), 0, 1);
            if (design(road, CityPlan.rank(road.kind())).contains(Math.hypot(x - road.x() - t * dx, z - road.z() - t * dz),
                    ((x - road.x()) * dz - (z - road.z()) * dx) / length)) return true;
        }
        return false;
    }

    /** The share of the ground that is built on in a town, without steps from one square to the next. */
    double coverage(double x, double z) { return new Cover(x, z, 0).at(x, z); }

    /** That share over an area. */
    private final class Cover {
        final int x0, z0, wide;
        final double[] share;
        private double[] limit;
        double most;
        Cover(double x, double z, double width) {
            x0 = (int) Math.floor(x / LOT - .5);
            z0 = (int) Math.floor(z / LOT - .5);
            wide = Math.max((int) Math.floor((x + width) / LOT - .5) - x0, (int) Math.floor((z + width) / LOT - .5) - z0) + 2;
            share = new double[wide * wide];
            for (int i = 0; i < share.length; i++) most = Math.max(most, share[i] = core(x0 + i % wide, z0 + i / wide)[0]);
        }
        double at(double x, double z) { return at(share, x, z); }
        /** Whether so much is built on that all of the ground is paved. What it takes also changes without steps. */
        boolean dense(double x, double z) {
            if (limit == null) {
                limit = new double[share.length];
                for (int i = 0; i < limit.length; i++) limit[i] = CityStreets.this.dense((x0 + i % wide) * LOT + LOT / 2, (z0 + i / wide) * LOT + LOT / 2);
            }
            return at(x, z) >= at(limit, x, z);
        }
        private double at(double[] share, double x, double z) {
            double u = x / LOT - .5 - x0, v = z / LOT - .5 - z0;
            int i = (int) u, j = (int) v, k = j * wide + i;
            u -= i;
            v -= j;
            return (1 - v) * ((1 - u) * share[k] + u * share[k + 1]) + v * ((1 - u) * share[k + wide] + u * share[k + wide + 1]);
        }
    }

    /** Whether paved courts are possible in an area, even one without a building or street of its own. */
    boolean centre(int x0, int z0, int width) { return new Cover(x0, z0, width).most >= CENTRE; }

    static boolean bricks(String country, double latitude) {
        return country.equals("Netherlands") || country.equals("Belgium") || country.equals("Germany") && latitude > 52.9;
    }

    /** Whether old towns of a country have streets of setts. */
    static boolean setts(@Nullable String country) { return country != null && SETTS.contains(country); }

    /** A low town centre in a country that lays its old streets with setts, judged on the nine squares round a place. */
    private boolean old(int x, int z) {
        String country = lots(x, z).country;
        if (!SETTS.contains(country)) return false;
        double high = 0, count = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            Lots there = lots(x + i * LOT, z + j * LOT);
            high += there.height * (double) there.count;
            count += there.count;
        }
        return high <= 22 * count;
    }

    /** The built share from which all of the ground is paved, in the middle of a square: less for five storeys and more, and in an old town. */
    private double dense(int x, int z) {
        Lots here = lots(x, z);
        return here.height >= 15 || SETTS.contains(here.country) && !bricks(here.country, terrain.latitude(x, z)) ? CENTRE : DENSE;
    }

    /** What the courts and squares of a town centre are paved with. */
    private Block court(int x, int z) {
        return old(x, z) && !bricks(lots(x, z).country, terrain.latitude(x, z)) ? STONE_BRICKS : SMOOTH_STONE;
    }

    // Cross-sections ------------------------------------------------------------------------------

    /** The profile of a street that is not a bridge, at the scale of its middle so that every chunk it runs through makes the same one. */
    CityRoads design(Road road, int rank) {
        Designs now = designs;
        int laid = terrain.housesLaid();
        if (now.laid != laid) designs = now = new Designs(laid, new RotatingCache<>(8192));
        CityRoads design = now.kept.get(road);
        if (design != null) {
            profilesKept(laid, with(null, road));
            return design;
        }
        RoadInfo info = road.info();
        double scale = scale(road);
        design = CityRoads.design(road, rank, scale, info == null || road.dirt() || fast(road) ? null : section(road, info, rank, scale));
        now.kept.put(road, design);
        return design;
    }

    /** The profile of a street with no house near it, which takes no more than the street itself to know. */
    static CityRoads open(Road road, int rank, double scale) {
        RoadInfo info = road.info();
        if (info == null || road.bridge() || road.dirt() || fast(road) || rank < 3 || sized(road) || !info.urban()) return CityRoads.design(road, rank, scale);
        return CityRoads.design(road, rank, scale, new Section(usual(rank, road.oneWay(), shared(road, info), false), 0, 0, 0, 0, null, SMOOTH_STONE, null, null, false, false));
    }

    /** Whether a street can be paved from front to front, without working out its profile. */
    boolean pavable(Road road, int rank) {
        RoadInfo info = road.info();
        return info != null && info.urban() && !road.bridge() && !road.dirt() && !info.ramp() && !info.expressway() && rank <= 6 && !access(info)
                && coverage((road.x() + road.endX()) / 2, (road.z() + road.endZ()) / 2) >= TOWN;
    }

    /** Whether a road is a motorway, a trunk road or a ramp, which look the same in a town. */
    private static boolean fast(Road road) {
        return CityPlan.rank(road.kind()) > 6 || road.info() != null && (road.info().ramp() || road.info().expressway());
    }

    private static boolean access(RoadInfo info) { return info.service().equals("driveway") || info.service().equals("parking_aisle"); }

    private double scale(Road road) {
        return terrain.scale((int) Math.floor((road.x() + road.endX()) / 2), (int) Math.floor((road.z() + road.endZ()) / 2));
    }

    private static boolean shared(Road road, RoadInfo info) {
        return info.subclass().equals("pedestrian") || road.kind().equals("pedestrian") || road.kind().equals("living_street")
                || info.subclass().equals("living_street");
    }

    private Section section(Road road, RoadInfo info, int rank, double scale) {
        double mx = (road.x() + road.endX()) / 2, mz = (road.z() + road.endZ()) / 2;
        int x = (int) Math.floor(mx), z = (int) Math.floor(mz);
        boolean bricks = bricks(lots(x, z).country, terrain.latitude(x, z));
        double built = info.urban() ? coverage(mx, mz) : 0;
        double left = REACH + 1, right = REACH + 1;
        boolean faced = false;
        // Houses far apart leave every street its usual width.
        if (built >= TOWN / 2 && Math.hypot(road.endX() - road.x(), road.endZ() - road.z()) >= .01) {
            double[] fronts = fronts(road);
            left = fronts[0];
            right = fronts[1];
            faced = left <= REACH && right <= REACH;
        }
        double gap = (left + right) * scale;
        // Rows of houses with gardens in front and behind can cover as much ground as a centre, but not as closely.
        boolean town = faced && gap <= NARROW ? built >= TOWN : built > 0 && new Cover(mx, mz, 0).dense(mx, mz);
        boolean old = town && old(x, z);
        boolean shared = shared(road, info);
        boolean setts = old && !bricks && (shared || rank <= 3 || rank == 4 && faced && gap <= 12);
        Block pavement = rank == 1 && old && !bricks ? STONE_BRICKS : SMOOTH_STONE;
        // A path in a town is part of its pavements, which are of one stone.
        Block surface = rank == 1 ? town ? pavement : info.urban() ? SMOOTH_STONE : null
                : bricks && info.urban() && rank <= (town ? 4 : 3) ? BRICKS
                : setts ? TUFF_BRICKS : rank == 2 && town ? GRAY_CONCRETE : null;
        double width = 0;
        if (rank >= 3 && !sized(road) && info.urban()) width = width(rank, road.oneWay(), shared, faced, 2 * Math.min(left, right) * scale, scale);
        boolean kerb = info.urban() && rank >= 3 && !setts && !shared;
        Block gutter = rank < 3 || !info.urban() ? null : setts ? COBBLESTONE : POLISHED_ANDESITE;
        if (!town || access(info)) return new Section(width, 0, 0, 0, 0, surface, SMOOTH_STONE, gutter, null, kerb, false);
        // Two blocks past the usual front take in the recesses between houses that don't line up. A path or a yard is only
        // widened where there is a wall close by to widen it to.
        double most = rank == 1 ? 5 : rank == 2 ? 8 : REACH;
        return new Section(width, rank < 3 && left > most ? 0 : Math.min(REACH, left + 2), rank < 3 && right > most ? 0 : Math.min(REACH, right + 2),
                left > REACH ? 0 : left, right > REACH ? 0 : right, surface, pavement, gutter, old && !bricks ? STONE_BRICKS : null, kerb, true);
    }

    /**
     * Metres of carriageway where the map gives neither lanes nor width: what is usual for the class in a town, less where
     * the houses leave no room for it and a pavement on each side. A one-way street with open ground on one side can be
     * half of a divided one, so it stays at two lanes.
     */
    private static double width(int rank, boolean oneWay, boolean shared, boolean faced, double room, double scale) {
        double usual = usual(rank, oneWay, shared, faced && room <= 28);
        if (room >= 2 * REACH * scale) return usual;
        // The buildings start on the block that was hit.
        return Math.max(3, Math.min(usual, room - 1 - (shared ? 1 : 3)));
    }

    private static double usual(int rank, boolean oneWay, boolean shared, boolean closed) {
        return shared ? 4 : switch (rank) {
            case 6, 5 -> oneWay ? closed ? 9.6 : 6.6 : 13;
            case 4 -> oneWay ? closed ? 7 : 6 : 9.6;
            default -> oneWay ? 5 : 7;
        };
    }

    /** Usual blocks from the centre line to the first building on the negative and the positive side, or one past the reach. */
    private double[] fronts(Road road) {
        double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
        dx /= length;
        dz /= length;
        // A short piece of a bent street looks as far along as its neighbours, for the same width.
        double span = Math.max(48, length);
        int samples = (int) Math.min(24, Math.ceil(span / 4));
        int[][] found = new int[2][samples];
        Built[] built = {new Built(), new Built()};
        int n = 0;
        for (int i = 0; i < samples; i++) {
            double t = length / 2 + ((i + .5) / samples - .5) * span, px = road.x() + t * dx, pz = road.z() + t * dz;
            if (built[0].at(px, pz)) continue;
            for (int side = 0; side < 2; side++) {
                int sign = side == 0 ? -1 : 1, d = 1;
                while (d <= REACH && !built[side].at(px + sign * d * dz, pz - sign * d * dx)) d++;
                found[side][n] = d;
            }
            n++;
        }
        if (n == 0) return new double[] {REACH + 1, REACH + 1};
        for (int[] side : found) Arrays.sort(side, 0, n);
        return new double[] {found[0][n / 2], found[1][n / 2]};
    }

    /** Whether paving beyond a street's own pavement has to leave a column to the map. */
    static boolean open(CityWaterfront map, int x, int z) { return map.isEmpty() || !map.has(x, z, GREEN); }

    // Ground --------------------------------------------------------------------------------------

    /** A column without a street that streets change: the bank beside one, or a paved court of a town centre. */
    record Pad(int land, int halves, BlockState top, BlockState under, @Nullable CityPlots.Shrub shrub) {
        Pad(int land, int halves, BlockState top, BlockState under) { this(land, halves, top, under, null); }
        int surface() { return halves >> 1; }
        int low() { return Math.min(land, surface()) - 2; }
        boolean level() { return halves == 2 * land && shrub == null; }
        /** Null leaves what is there. */
        BlockState state(int y, CitySampling purpose) {
            int surface = surface();
            if (y < surface) return y > land - 1 || y >= surface - 2 ? under : null;
            if (y == surface) return top;
            if (y == surface + 1 && (halves & 1) != 0 && purpose != CitySampling.FAR) return slab(top.getBlock());
            if (shrub != null && y > surface && y <= surface + shrub.tall() && purpose != CitySampling.FAR) return shrub.plant();
            return y <= Math.max(land, surface) + 3 ? AIR.defaultBlockState() : null;
        }
    }

    /** Blocks from the middle of a railway track to its edge, and the coarsest columns it shows in. */
    static final double TRACK = 1.5;
    static final int TRACKS = 2;

    /** Blocks from a place to a straight piece of a track. */
    static double away(double[] track, double x, double z) {
        double dx = track[2] - track[0], dz = track[3] - track[1], square = dx * dx + dz * dz;
        double t = square == 0 ? 0 : Math.clamp(((x - track[0]) * dx + (z - track[1]) * dz) / square, 0, 1);
        return Math.hypot(x - track[0] - t * dx, z - track[1] - t * dz);
    }

    /** The two rails of a track, or the sleepers between them, or null beside it. */
    @Nullable private static BlockState track(List<double[]> tracks, int x, int z, int step) {
        double least = TRACK;
        for (double[] track : tracks) least = Math.min(least, away(track, x + .5, z + .5));
        return least >= TRACK ? null : (least < .5 && step == 1 ? SPRUCE_PLANKS : POLISHED_DEEPSLATE).defaultBlockState();
    }

    private static final BlockState[] LAWN = {GRASS_BLOCK.defaultBlockState(), DIRT.defaultBlockState()};
    private static final BlockState[] GRAVELLED = {GRAVEL.defaultBlockState(), DIRT.defaultBlockState()};

    /** The lowest a column can be cut without letting out the water beside it. */
    private int held(int x, int z) {
        int most = Integer.MIN_VALUE;
        for (int d = 1; d <= 3; d++) for (int s = -d; s <= d; s += d) {
            most = Math.max(most, Math.max(terrain.water(x + d, z + s), terrain.water(x - d, z + s)));
            most = Math.max(most, Math.max(terrain.water(x + s, z + d), terrain.water(x + s, z - d)));
        }
        return most == Integer.MIN_VALUE ? most : most + 1;
    }

    /**
     * What becomes of the columns no street covers. {@code taken} says which are, and {@code profiles} has the profile of each
     * road. Banks are left out of distant columns, whose voxels are as high as they are.
     */
    Pad[] ground(int x0, int z0, int step, List<Road> roads, CityRoads[] profiles, Field field,
                 CityWaterfront map, java.util.function.IntPredicate taken, @Nullable int[][] entrances, int target) {
        Pad[] pads = null;
        double half = (step >> 1) + .5;
        int from = Math.max(target, 0), to = target < 0 ? 256 : target + 1;
        int minX = target < 0 ? 0 : target & 15, maxX = target < 0 ? 15 : minX, minZ = target < 0 ? 0 : target >> 4, maxZ = target < 0 ? 15 : minZ;
        double[] least = null, most = null;
        if (step == 1) for (int r = 0; r < roads.size(); r++) {
            Road road = roads.get(r);
            CityRoads design = profiles[r];
            if (design == null || road.bridge() || design.radius < 1.2) continue;
            double wide = Math.min(REACH, design.extent + BANK);
            int x1 = Math.max(minX, (int) Math.ceil(Math.min(road.x(), road.endX()) - wide - x0 - half));
            int x2 = Math.min(maxX, (int) Math.floor(Math.max(road.x(), road.endX()) + wide - x0 - half));
            int z1 = Math.max(minZ, (int) Math.ceil(Math.min(road.z(), road.endZ()) - wide - z0 - half));
            int z2 = Math.min(maxZ, (int) Math.floor(Math.max(road.z(), road.endZ()) + wide - z0 - half));
            if (x1 > x2 || z1 > z2) continue;
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
            if (length < .01) continue;
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                int i = z * 16 + x;
                if (taken.test(i)) continue;
                double bx = x0 + x + half, bz = z0 + z + half;
                double t = Math.clamp(((bx - road.x()) * dx + (bz - road.z()) * dz) / (length * length), 0, 1);
                double px = road.x() + t * dx, pz = road.z() + t * dz, distance = Math.hypot(bx - px, bz - pz);
                double side = ((bx - road.x()) * dz - (bz - road.z()) * dx) / length, out = distance - design.reach(side);
                if (out > BANK || distance > REACH) continue;
                // Nor is there a bank where the path itself leaves no mark, as on a glacier.
                if (CityPlan.path(road) && terrain.pathless(x0 + x, z0 + z, step)) continue;
                if (least == null) {
                    least = new double[256];
                    most = new double[256];
                    Arrays.fill(least, -1e9);
                    Arrays.fill(most, 1e9);
                }
                // The first column is one step from the paving at most, with or without a kerb.
                double dip = field.dip(road, px, pz), level = Math.round(2 * (field.at(px, pz) + (Double.isNaN(dip) ? 0 : dip))) >> 1, room = .8 * Math.max(0, out - 1);
                least[i] = Math.max(least[i], level - room);
                most[i] = Math.min(most[i], level + 1 + room);
            }
        }
        Cover share = new Cover(x0, z0, 16 * step);
        boolean centre = share.most >= CENTRE;
        boolean plotted = plots.any(x0, z0, 16 * step);
        List<double[]> tracks = step > TRACKS ? List.of() : terrain.tracks(x0, z0, 16 * step);
        if (least == null && !centre && entrances == null && !plotted && tracks.isEmpty()) return null;
        // What paving replaces in a far column is the ground of its own level.
        CityPlan.Terrain natural = terrain instanceof CityEarthGenerator city ? city.shoreTerrain(step) : terrain;
        for (int i = from; i < to; i++) {
            if (taken.test(i)) continue;
            int x = x0 + (i & 15) * step + (step >> 1), z = z0 + (i >> 4) * step + (step >> 1);
            boolean bank = least != null && least[i] > -1e9;
            boolean open = open(map, x, z);
            CityPlots.Ground ground = plotted ? plots.at(x, z, step) : CityPlots.Ground.WILD;
            // On a mapped lawn a house only has the strip along its walls, which water keeps clear of.
            if (!open && (ground != CityPlots.Ground.STRIP && ground != CityPlots.Ground.PAVED || step > 1 || !plots.strip(x, z) || map.has(x, z, GREEN & ~CityWaterfront.GRASS))) ground = CityPlots.Ground.WILD;
            boolean paved = ground == CityPlots.Ground.PAVED || ground == CityPlots.Ground.WILD && centre && open && share.dense(x + .5, z + .5);
            int[] door = entrances == null ? null : entrances[i];
            // What the land cover map takes for a town is paved, but not round the houses of a village.
            if (!paved && open && ground == CityPlots.Ground.WILD && plotted && plots.village(x, z) && terrain.townPaved(x, z, step))
                ground = terrain.dry(x, z) ? CityPlots.Ground.DESERT : CityPlots.Ground.LAWN;
            BlockState track = tracks.isEmpty() || !open ? null : track(tracks, x, z, step);
            if (track != null && ground == CityPlots.Ground.WILD && !terrain.inBuiltUp(x, z, step)) track = null;
            if (!bank && !paved && door == null && track == null && ground == CityPlots.Ground.WILD) continue;
            int land = natural.land(x, z);
            if (natural.water(x, z) > land) continue;
            Pad pad = null;
            if (paved) {
                int halves = (int) Math.round(2 * field.at(x + .5, z + .5));
                if (door != null) halves = Math.clamp(halves, 2 * door[0] - 1 - door[1], 2 * door[0] + door[1]);
                pad = new Pad(land, halves, track != null ? track : court(x, z).defaultBlockState(), STONE.defaultBlockState());
            } else {
                int height = land;
                if (bank) {
                    // Streets that disagree leave the ground between what they ask for.
                    double low = Math.min(least[i], most[i]), high = Math.max(least[i], most[i]);
                    height = (int) Math.round(Math.clamp(land, low, high));
                }
                if (door != null) height = Math.clamp(height, door[0] - (door[1] + 1 >> 1), door[0] + (door[1] >> 1));
                if (height < land) height = Math.min(land, Math.max(height, held(x, z)));
                CityPlots.Shrub shrub = ground == CityPlots.Ground.DESERT && step == 1 && height == land && track == null ? plots.shrub(x, z, land) : null;
                BlockState[] cover = track != null ? new BlockState[] {track, STONE.defaultBlockState()} : switch (ground) {
                    case LAWN -> LAWN;
                    case DESERT -> shrub != null && shrub.on() != null ? shrub.on() : plots.desert(x, z);
                    case GRAVEL -> GRAVELLED;
                    case STRIP, DRIVE -> new BlockState[] {court(x, z).defaultBlockState(), STONE.defaultBlockState()};
                    default -> height == land ? null : terrain.cover(x, z);
                };
                if (cover != null) pad = new Pad(land, 2 * height, cover[0], cover[1], shrub);
            }
            if (pad == null) continue;
            if (pads == null) pads = new Pad[256];
            pads[i] = pad;
        }
        return pads;
    }
}

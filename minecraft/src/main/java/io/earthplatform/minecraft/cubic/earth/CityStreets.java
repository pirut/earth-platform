package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SlabBlock;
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
    /** Built share of the ground: a town centre with narrow streets, and one paved throughout. */
    private static final double TOWN = .28, CENTRE = .40, DENSE = .48;
    /** Metres between the fronts up to which a street has no room for front gardens. */
    private static final double NARROW = 13;
    /** Blocks past its carriageway over which a street bends the height of one that crosses it. */
    static final int FADE = 8;
    /** Columns from a doorway over which the ground is brought to its floor, half a block a column. */
    private static final int RAMP = 6;
    private static final int GREEN = CityWaterfront.GRASS | CityWaterfront.PITCH | CityWaterfront.SAND | CityWaterfront.OCEAN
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

    private final CityPlan.Terrain terrain;
    private final Query query, houses;
    private final Function<CitySource.Building, CityBuilding> resolve;
    private final RotatingCache<Long, int[]> nodes = new RotatingCache<>(2048);
    private final RotatingCache<Long, Lots> lots = new RotatingCache<>(2048);
    private final RotatingCache<Long, Double> cores = new RotatingCache<>(2048);
    private final RotatingCache<Long, Door[]> doors = new RotatingCache<>(1024);
    private final RotatingCache<Road, CityRoads> designs = new RotatingCache<>(8192);
    private final RotatingCache<Road, Deck> decks = new RotatingCache<>(1024);

    /** {@code houses} gives the buildings as they are built, where tall ones can be in parts, and {@code resolve} makes one. */
    CityStreets(CityPlan.Terrain terrain, Query query, Query houses, Function<CitySource.Building, CityBuilding> resolve) {
        this.terrain = terrain;
        this.query = query;
        this.houses = houses;
        this.resolve = resolve;
    }

    void shed() {
        nodes.shed();
        lots.shed();
        cores.shed();
        doors.shed();
        designs.shed();
        decks.shed();
    }

    // Height --------------------------------------------------------------------------------------

    /**
     * The smoothed ground: a cubic B-spline over dry ground sampled every {@value #GRID} blocks. A river beside a street
     * doesn't pull it down; where all is water, as under a bridge, it is the water's height.
     */
    final class Field {
        private static final int GRID = 16;
        private final int x0, z0, side;
        private final double[] value;
        private final boolean[] wet;

        Field(double x, double z, double width) {
            x0 = Math.floorDiv((int) Math.floor(x), GRID) - 1;
            z0 = Math.floorDiv((int) Math.floor(z), GRID) - 1;
            side = (int) Math.ceil(width / GRID) + 5;
            value = new double[side * side];
            wet = new boolean[side * side];
            Arrays.fill(value, Double.NaN);
        }

        double at(double x, double z) {
            double u = x / GRID - x0, v = z / GRID - z0;
            int i = (int) Math.floor(u), j = (int) Math.floor(v);
            u -= i;
            v -= j;
            double sum = 0, weight = 0;
            for (int b = 0; b < 4; b++) {
                double wv = spline(b, v);
                for (int a = 0; a < 4; a++) {
                    int k = (j - 1 + b) * side + i - 1 + a;
                    double value = node(k);
                    double w = wv * spline(a, u) * (wet[k] ? 1e-4 : 1);
                    sum += w * value;
                    weight += w;
                }
            }
            return sum / weight;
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
        int[] ground = terrain.ground(x, z);
        land = ground[0];
        water = ground[1];
        // Threads that get here together write the same number.
        return square[k] = 2 * Math.max(land, water) + (water > land ? 1 : 0);
    }

    Field field(int x0, int z0, int width) { return new Field(x0 - REACH - 1, z0 - REACH - 1, width + 2 * REACH + 2); }

    private double smooth(double x, double z) { return new Field(x, z, 1).at(x, z); }

    /**
     * The height of a building's ground floor: level with the paving at its front, or half a block above it. A floor below
     * the paving would leave less than two blocks under the lintel.
     */
    int doorstep(double x, double z) {
        Field field = null;
        Grade grade = null;
        for (Road road : query.at((int) Math.floor(x), (int) Math.floor(z), 1).roads()) {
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

    /** What the streets that reach a column make of its height. Streets blend where they cross, so none ends in a step. */
    static final class Grade {
        private static final int WIDE = 7;
        /** For each street: height at the centre line, distance from it, radius, direction, and whether it is on this column. */
        private double[] data = new double[3 * WIDE];
        private int n;
        /** Whether one is on this column, and one that isn't a path. */
        private boolean covered, street, raised, on;
        private double closest = Double.MAX_VALUE;
        private int low = Integer.MIN_VALUE, high = Integer.MAX_VALUE;

        void add(Field field, CityRoads design, int rank, double distance, double side, double px, double pz, double dx, double dz, boolean covers) {
            if (n * WIDE == data.length) data = Arrays.copyOf(data, 2 * data.length);
            int i = n++ * WIDE;
            data[i] = field.at(px, pz);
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
            if (covers && !both || !covers && (rank < 2 || distance >= design.radius + FADE)) return;
            add(field, design, rank, distance, side, px, pz, dx, dz, covers);
        }

        /** Beside a doorway the paving keeps to heights one can walk in from. */
        void door(int low, int high) {
            this.low = low;
            this.high = high;
        }

        /** The surface in half blocks: twice the height of the top full block, and one more for a slab on it. */
        int halves(Field field, double x, double z) { return halves(field, x, z, true); }

        private int halves(Field field, double x, double z, boolean kerb) {
            int main = -1;
            for (int i = 0; i < n * WIDE; i += WIDE) if (data[i + 5] > 0 && data[i + 6] > 1 == street
                    && (main < 0 || data[i + 1] - data[i + 2] < data[main + 1] - data[main + 2])) main = i;
            double sum = 0, weight = 0, out = data[main + 1] - data[main + 2];
            for (int i = 0; i < n * WIDE; i += WIDE) {
                if (street && data[i + 6] < 2) continue;
                double w = 1 - data[i + 1] / (data[i + 2] + FADE);
                // One that runs the same way, such as the next piece of a bent street, only counts where they touch.
                double cross = Math.min(1, 2 * Math.abs(data[i + 3] * data[main + 4] - data[i + 4] * data[main + 3]));
                w = Math.max(i == main ? 1e-3 : 0, w * Math.abs(w)) * (cross + (1 - cross) * Math.max(0, 1 - (data[i + 1] - data[i + 2] - out) / 3));
                sum += w * data[i];
                weight += w;
            }
            double height = sum / weight, t = Math.clamp((out - 1) / 7, 0, 1);
            // Beside the carriageway the paving runs over to the ground the houses stand on.
            if (t > 0) height += t * (field.at(x, z) - height);
            int halves = (int) Math.round(2 * height) + (kerb && !on && raised ? 1 : 0);
            return on || low == Integer.MIN_VALUE ? halves : Math.clamp(halves, low, high);
        }
    }

    // Doors ---------------------------------------------------------------------------------------

    private Door[] doors(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        Door[] known = doors.get(key);
        if (known != null) return known;
        List<Door> found = new ArrayList<>();
        for (var building : houses.at(cx * LOT, cz * LOT, LOT).buildings()) {
            if (building.base() != 0) continue;
            CityBuilding made = resolve.apply(building);
            double[] outline = made.rings.getFirst();
            int to = made.front, from = to == 0 ? outline.length - 2 : to - 2;
            double x = (outline[from] + outline[to]) / 2, z = (outline[from + 1] + outline[to + 1]) / 2;
            if (Math.floorDiv((int) Math.floor(x), LOT) != cx || Math.floorDiv((int) Math.floor(z), LOT) != cz) continue;
            if (Math.hypot(outline[to] - outline[from], outline[to + 1] - outline[from + 1]) < 4) continue;
            found.add(new Door(x, z, made.ax, made.az, made.house ? .75 : 1.45, made.ground));
        }
        Door[] made = found.toArray(Door[]::new), raced = doors.putIfAbsent(key, made);
        return raced == null ? made : raced;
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

    // Bridges -------------------------------------------------------------------------------------

    /** Lowest top of a deck over a street: the deck is two blocks thick, over three to walk under. */
    private static int over(double level) { return ((int) Math.round(2 * level) + 1 >> 1) + 5; }

    /**
     * The pieces of one bridge in a row. {@code from} is the distance along it at which a piece starts, and {@code turned}
     * says that it runs the other way. {@code banks} are the heights of the streets at its ends, NaN where they are out of sight.
     * {@code under} has three numbers for each street below: where the deck has to be clear of it, from and to, and how high.
     */
    private record Deck(Road[] pieces, boolean[] turned, double[] from, double length, double[] banks, double[] under, double width) {
        double at(Road road, double x, double z, double here) {
            int i = 0;
            while (i < pieces.length - 1 && !same(pieces[i], road)) i++;
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), piece = Math.hypot(dx, dz);
            // Round a joint a piece reaches past its end, where the deck goes on climbing.
            double along = ((x - road.x()) * dx + (z - road.z()) * dz) / piece;
            double s = Math.clamp(from[i] + (turned[i] ? piece - along : along), 0, length);
            double run = Math.min(Double.isNaN(banks[0]) ? 100 : s, Double.isNaN(banks[1]) ? 100 : length - s);
            double base = Double.isNaN(banks[0]) || Double.isNaN(banks[1]) ? here
                    : Math.max(here, banks[0] + Math.clamp(s / length, 0, 1) * (banks[1] - banks[0]));
            // Where the layer changes along the way, the deck climbs to the higher one before it gets there.
            double lift = 0;
            for (int j = 0; j < pieces.length; j++) {
                double start = from[j], end = j + 1 < pieces.length ? from[j + 1] : length;
                lift = Math.max(lift, 5 * Math.max(1, pieces[j].layer()) - Math.max(0, Math.max(start - s, s - end)) / 5);
            }
            double height = base + Math.min(lift, run / 5);
            for (int k = 0; k < under.length; k += 3) {
                double a = under[k], b = under[k + 1], top = under[k + 2];
                double off = s < a ? a - s : s > b ? s - b : 0, bank = s < a ? banks[0] : banks[1], room = s < a ? a : length - b;
                // Rises one in three, or as steeply as it takes to get there from the bank.
                double slope = Double.isNaN(bank) || room <= 0 ? 1 / 3.0 : Math.max(1 / 3.0, (top - bank) / room);
                height = Math.max(height, top - off * slope);
            }
            return height;
        }
    }

    private static boolean same(Road a, Road b) {
        return a.x() == b.x() && a.z() == b.z() && a.endX() == b.endX() && a.endZ() == b.endZ() && a.layer() == b.layer() && a.kind().equals(b.kind());
    }

    /**
     * The height of a bridge's deck. It runs from bank to bank, rises one block in five to the height of its layer, and is
     * clear of the streets below it over all of their carriageways. {@code px} and {@code pz} are the nearest point of its middle.
     */
    double deck(Field field, Road road, double x, double z, double px, double pz) { return deck(road).at(road, x, z, field.at(px, pz)); }

    private Deck deck(Road road) {
        Deck known = decks.get(road);
        if (known != null) return known;
        double centreX = (road.x() + road.endX()) / 2, centreZ = (road.z() + road.endZ()) / 2;
        int wide = (int) Math.min(512, Math.hypot(road.endX() - road.x(), road.endZ() - road.z()) + 320);
        int west = (int) Math.floor(centreX - wide / 2.0), north = (int) Math.floor(centreZ - wide / 2.0);
        List<Road> chain = new ArrayList<>(List.of(road));
        List<Boolean> turned = new ArrayList<>(List.of(false));
        // Forwards, then backwards, as long as the bridge goes on.
        for (int way = 0; way < 2; way++) for (int guard = 0; guard < 64; guard++) {
            int last = way == 0 ? chain.size() - 1 : 0;
            Road end = chain.get(last);
            boolean atEnd = turned.get(last) == (way == 1);
            double x = atEnd ? end.endX() : end.x(), z = atEnd ? end.endZ() : end.z();
            if (x < west || x >= west + wide || z < north || z >= north + wide) break;
            Road next = null;
            double straight = -.5;
            // The map cuts a bridge up where its name or lanes change. It goes on where another starts and doesn't turn back.
            for (Road r : at(x, z)) {
                if (!r.bridge() || !r.kind().equals(road.kind())) continue;
                boolean starts = Math.hypot(r.x() - x, r.z() - z) < .01;
                if (!starts && Math.hypot(r.endX() - x, r.endZ() - z) >= .01 || chain.stream().anyMatch(c -> same(c, r))) continue;
                double rx = starts ? r.endX() - r.x() : r.x() - r.endX(), rz = starts ? r.endZ() - r.z() : r.z() - r.endZ();
                double ex = atEnd ? end.endX() - end.x() : end.x() - end.endX(), ez = atEnd ? end.endZ() - end.z() : end.z() - end.endZ();
                double cos = (rx * ex + rz * ez) / Math.hypot(rx, rz) / Math.hypot(ex, ez);
                if (cos > straight) {
                    straight = cos;
                    next = r;
                }
            }
            if (next == null) break;
            boolean starts = Math.hypot(next.x() - x, next.z() - z) < .01;
            chain.add(way == 0 ? chain.size() : 0, next);
            turned.add(way == 0 ? turned.size() : 0, starts == (way == 1));
        }
        int n = chain.size();
        double[] from = new double[n];
        boolean[] back = new boolean[n];
        double length = 0;
        for (int i = 0; i < n; i++) {
            Road r = chain.get(i);
            from[i] = length;
            back[i] = turned.get(i);
            length += Math.hypot(r.endX() - r.x(), r.endZ() - r.z());
        }
        double[] banks = new double[2];
        double[][] ends = new double[2][];
        for (int e = 0; e < 2; e++) {
            Road r = chain.get(e == 0 ? 0 : n - 1);
            boolean start = back[e == 0 ? 0 : n - 1] == (e == 1);
            ends[e] = start ? new double[] {r.x(), r.z()} : new double[] {r.endX(), r.endZ()};
            boolean seen = (start ? r.before() : r.after()) < .01 && ends[e][0] > west && ends[e][0] < west + wide && ends[e][1] > north && ends[e][1] < north + wide;
            banks[e] = seen ? smooth(ends[e][0], ends[e][1]) : Double.NaN;
        }
        // As wide as the street it carries.
        int rank = CityPlan.rank(road.kind());
        double width = 0;
        boolean met = false;
        for (double[] end : ends) for (Road r : at(end[0], end[1])) {
            if (r.bridge() || !r.kind().equals(road.kind()) || r.oneWay() != road.oneWay()) continue;
            if (Math.hypot(r.x() - end[0], r.z() - end[1]) < .01 || Math.hypot(r.endX() - end[0], r.endZ() - end[1]) < .01) {
                met = true;
                Section section = design(r, rank).section;
                if (section != null) width = Math.max(width, section.width);
            }
        }
        boolean shared = road.info() != null && shared(road, road.info());
        if (!met && road.info() != null && road.info().urban() && rank >= 3) width = usual(rank, road.oneWay(), shared, false);
        CityRoads own = CityRoads.design(road, rank, scale(road), new Section(road.info() == null || road.info().width() > 0 || road.info().lanes() > 0 ? 0 : width,
                0, 0, 0, 0, null, SMOOTH_STONE, null, null, false, false));
        double[] under = new double[0];
        for (int i = 0; i < n; i++) {
            Road r = chain.get(i);
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), piece = Math.hypot(dx, dz);
            int box = (int) Math.min(512, Math.max(Math.abs(dx), Math.abs(dz)) + 2);
            dx /= piece;
            dz /= piece;
            for (Road low : query.at((int) Math.floor(Math.min(r.x(), r.endX())), (int) Math.floor(Math.min(r.z(), r.endZ())), box).roads()) {
                if (low.bridge() && low.layer() >= road.layer()) continue;
                double lx = low.endX() - low.x(), lz = low.endZ() - low.z(), span = Math.hypot(lx, lz);
                if (span < .01) continue;
                lx /= span;
                lz /= span;
                double sin = dx * lz - dz * lx;
                if (Math.abs(sin) < .2) continue;
                double s = ((low.x() - r.x()) * lz - (low.z() - r.z()) * lx) / sin, t = ((low.x() - r.x()) * dz - (low.z() - r.z()) * dx) / sin;
                if (s < 0 || s > piece || t < 0 || t > span) continue;
                double at = from[i] + (back[i] ? piece - s : s);
                // A street that starts at the bank isn't under the bridge.
                if (at < .5 || at > length - .5) continue;
                CityRoads design = low.bridge() ? CityRoads.design(low, CityPlan.rank(low.kind()), scale(low)) : design(low, CityPlan.rank(low.kind()));
                double cos = Math.abs(dx * lx + dz * lz), half = (design.radius + 1 + own.extent * cos) / Math.abs(sin);
                double reach = (own.extent + design.radius * cos) / Math.abs(sin), level = -1e9;
                for (int k = -1; k <= 1; k++) {
                    // Past its end the street goes on, as its next piece. Others beside it can lift it a little.
                    double at1 = t + k * reach;
                    level = Math.max(level, low.bridge() ? smooth(low.x() + at1 * lx, low.z() + at1 * lz) : doorstep(low.x() + at1 * lx, low.z() + at1 * lz));
                }
                if (low.bridge()) level += 5 * Math.max(1, low.layer());
                int k = under.length;
                under = Arrays.copyOf(under, k + 3);
                under[k] = Math.max(0, at - half);
                under[k + 1] = Math.min(length, at + half);
                under[k + 2] = over(level);
            }
        }
        Deck made = new Deck(chain.toArray(Road[]::new), back, from, length, banks, under, width);
        decks.put(road, made);
        return made;
    }

    /** The roads at a point, in an order that doesn't depend on the map's. */
    private List<Road> at(double x, double z) {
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
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        Lots known = lots.get(key);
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

    private static void fill(long[] rows, List<double[]> rings, int x0, int z0) {
        double north = Double.MAX_VALUE, south = -Double.MAX_VALUE;
        double[] outline = rings.getFirst();
        for (int i = 1; i < outline.length; i += 2) {
            north = Math.min(north, outline[i]);
            south = Math.max(south, outline[i]);
        }
        double[] cuts = new double[16];
        for (int row = Math.max(0, (int) Math.ceil(north - z0 - .5)); row < LOT && z0 + row + .5 <= south; row++) {
            double z = z0 + row + .5;
            int n = 0;
            for (double[] p : rings) for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
                if (p[i + 1] > z == p[j + 1] > z) continue;
                if (n == cuts.length) cuts = Arrays.copyOf(cuts, 2 * n);
                cuts[n++] = p[i] + (z - p[i + 1]) * (p[j] - p[i]) / (p[j + 1] - p[i + 1]);
            }
            Arrays.sort(cuts, 0, n);
            for (int k = 0; k + 1 < n; k += 2) {
                int from = Math.max(0, (int) Math.ceil(cuts[k] - x0 - .5)), to = Math.min(LOT, (int) Math.ceil(cuts[k + 1] - x0 - .5));
                if (from < to) rows[row] |= (to - from == LOT ? -1L : (1L << to - from) - 1) << from;
            }
        }
    }

    /** Looks up what is built on, and keeps the square it looked at last. */
    private final class Built {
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
     * tall ones. A farm with large sheds has neither.
     */
    private double core(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        Double known = cores.get(key);
        if (known != null) return known;
        Lots here = lots(cx * LOT, cz * LOT);
        double share = here.count / (double) (LOT * LOT);
        if (share > 0) {
            int houses = 0;
            double high = 0, count = 0;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                Lots there = i == 0 && j == 0 ? here : lots((cx + i) * LOT, (cz + j) * LOT);
                houses += there.houses;
                high += there.height * (double) there.count;
                count += there.count;
            }
            share *= Math.clamp(Math.max((houses - 15) / 15.0, (high / count - 12) / 6), 0, 1);
        }
        cores.put(key, share);
        return share;
    }

    /** The share of the ground that is built on in a town, without steps from one square to the next. */
    double coverage(double x, double z) { return new Cover(x, z, 0).at(x, z); }

    /** That share over an area. */
    private final class Cover {
        final int x0, z0, wide;
        final double[] share;
        double most;
        Cover(double x, double z, double width) {
            x0 = (int) Math.floor(x / LOT - .5);
            z0 = (int) Math.floor(z / LOT - .5);
            wide = Math.max((int) Math.floor((x + width) / LOT - .5) - x0, (int) Math.floor((z + width) / LOT - .5) - z0) + 2;
            share = new double[wide * wide];
            for (int i = 0; i < share.length; i++) most = Math.max(most, share[i] = core(x0 + i % wide, z0 + i / wide));
        }
        double at(double x, double z) {
            double u = x / LOT - .5 - x0, v = z / LOT - .5 - z0;
            int i = (int) u, j = (int) v, k = j * wide + i;
            u -= i;
            v -= j;
            return (1 - v) * ((1 - u) * share[k] + u * share[k + 1]) + v * ((1 - u) * share[k + wide] + u * share[k + wide + 1]);
        }
    }

    /** Whether paved courts are possible in an area, even one without a building or street of its own. */
    boolean centre(int x0, int z0, int width) { return new Cover(x0, z0, width).most >= CENTRE; }

    private static boolean bricks(String country, double latitude) {
        return country.equals("Netherlands") || country.equals("Belgium") || country.equals("Germany") && latitude > 52.9;
    }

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

    /** The built share from which all of the ground is paved: less for five storeys and more, and in an old town. */
    private double dense(int x, int z) {
        Lots here = lots(x, z);
        return here.height >= 15 || SETTS.contains(here.country) && !bricks(here.country, terrain.latitude(x, z)) ? CENTRE : DENSE;
    }

    /** What the courts and squares of a town centre are paved with. */
    private Block court(int x, int z) {
        return old(x, z) && !bricks(lots(x, z).country, terrain.latitude(x, z)) ? STONE_BRICKS : SMOOTH_STONE;
    }

    // Cross-sections ------------------------------------------------------------------------------

    /** A street's profile, at the scale of its middle so that every chunk it runs through makes the same one. */
    CityRoads design(Road road, int rank) {
        CityRoads design = designs.get(road);
        if (design != null) return design;
        RoadInfo info = road.info();
        double scale = scale(road);
        design = CityRoads.design(road, rank, scale, info == null || road.dirt() || info.ramp() || info.expressway() || rank > 6
                ? null : section(road, info, rank, scale));
        designs.put(road, design);
        return design;
    }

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
        if (built >= TOWN / 2 && !road.bridge() && Math.hypot(road.endX() - road.x(), road.endZ() - road.z()) >= .01) {
            double[] fronts = fronts(road);
            left = fronts[0];
            right = fronts[1];
            faced = left <= REACH && right <= REACH;
        }
        double gap = (left + right) * scale;
        // Rows of houses with gardens in front and behind can cover as much ground as a centre, but not as closely.
        boolean town = faced && gap <= NARROW ? built >= TOWN : built >= dense(x, z);
        boolean old = town && old(x, z);
        boolean access = info.service().equals("driveway") || info.service().equals("parking_aisle");
        boolean shared = shared(road, info);
        boolean setts = old && !bricks && (shared || rank <= 3 || rank == 4 && faced && gap <= 12);
        Block pavement = rank == 1 && old && !bricks ? STONE_BRICKS : SMOOTH_STONE;
        Block surface = rank == 1 ? town ? pavement : null
                : bricks && info.urban() && rank <= (town ? 4 : 3) ? BRICKS
                : setts ? TUFF_BRICKS : rank == 2 && town ? GRAY_CONCRETE : null;
        double width = 0;
        if (rank >= 3 && info.width() <= 0 && info.lanes() <= 0) {
            if (road.bridge()) width = deck(road).width;
            else if (info.urban()) width = width(rank, road.oneWay(), shared, faced, 2 * Math.min(left, right) * scale, scale);
        }
        boolean kerb = info.urban() && rank >= 3 && !setts && !shared && !road.bridge();
        Block gutter = rank < 3 || !info.urban() ? null : setts ? COBBLESTONE : POLISHED_ANDESITE;
        if (!town || access || road.bridge()) return new Section(width, 0, 0, 0, 0, surface, SMOOTH_STONE, gutter, null, kerb, false);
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
    record Pad(int land, int halves, BlockState top, BlockState under) {
        int surface() { return halves >> 1; }
        int low() { return Math.min(land, surface()) - 2; }
        boolean level() { return halves == 2 * land; }
        /** Null leaves what is there. */
        BlockState state(int y, CitySampling purpose) {
            int surface = surface();
            if (y < surface) return y > land - 1 || y >= surface - 2 ? under : null;
            if (y == surface) return top;
            if (y == surface + 1 && (halves & 1) != 0 && purpose != CitySampling.FAR) return slab(top.getBlock());
            return y <= Math.max(land, surface) + 3 ? AIR.defaultBlockState() : null;
        }
    }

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
        double[] least = null, most = null;
        if (step == 1) for (int r = 0; r < roads.size(); r++) {
            Road road = roads.get(r);
            CityRoads design = profiles[r];
            if (road.bridge() || design == null || design.radius < 1.2) continue;
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz), wide = Math.min(REACH, design.extent + BANK);
            if (length < .01) continue;
            int x1 = Math.max(0, (int) Math.ceil(Math.min(road.x(), road.endX()) - wide - x0 - half));
            int x2 = Math.min(15, (int) Math.floor(Math.max(road.x(), road.endX()) + wide - x0 - half));
            int z1 = Math.max(0, (int) Math.ceil(Math.min(road.z(), road.endZ()) - wide - z0 - half));
            int z2 = Math.min(15, (int) Math.floor(Math.max(road.z(), road.endZ()) + wide - z0 - half));
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                int i = z * 16 + x;
                if (i < from || i >= to || taken.test(i)) continue;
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
                double level = field.at(px, pz), room = .5 + .8 * Math.max(0, out);
                least[i] = Math.max(least[i], level - room);
                most[i] = Math.min(most[i], level + room);
            }
        }
        Cover share = new Cover(x0, z0, 16 * step);
        boolean centre = share.most >= CENTRE;
        if (least == null && !centre && entrances == null) return null;
        // What paving replaces in a far column is the ground of its own level.
        CityPlan.Terrain natural = terrain instanceof CityEarthGenerator city ? city.shoreTerrain(step) : terrain;
        for (int i = from; i < to; i++) {
            if (taken.test(i)) continue;
            int x = x0 + (i & 15) * step + (step >> 1), z = z0 + (i >> 4) * step + (step >> 1);
            boolean bank = least != null && least[i] > -1e9;
            boolean paved = centre && open(map, x, z) && share.at(x + .5, z + .5) >= dense(x, z);
            int[] door = entrances == null ? null : entrances[i];
            if (!bank && !paved && door == null) continue;
            int land = natural.land(x, z);
            if (natural.water(x, z) > land) continue;
            Pad pad = null;
            if (paved) {
                int halves = (int) Math.round(2 * field.at(x + .5, z + .5));
                if (door != null) halves = Math.clamp(halves, 2 * door[0] - 1 - door[1], 2 * door[0] + door[1]);
                pad = new Pad(land, halves, court(x, z).defaultBlockState(), STONE.defaultBlockState());
            } else {
                int height = land;
                if (bank) {
                    // Streets that disagree leave the ground between what they ask for.
                    double low = Math.min(least[i], most[i]), high = Math.max(least[i], most[i]);
                    height = (int) Math.round(Math.clamp(land, low, high));
                }
                if (door != null) height = Math.clamp(height, door[0] - (door[1] + 1 >> 1), door[0] + (door[1] >> 1));
                if (height < land) height = Math.min(land, Math.max(height, held(x, z)));
                if (height != land) {
                    BlockState[] cover = terrain.cover(x, z);
                    pad = new Pad(land, 2 * height, cover[0], cover[1]);
                }
            }
            if (pad == null) continue;
            if (pads == null) pads = new Pad[256];
            pads[i] = pad;
        }
        return pads;
    }
}

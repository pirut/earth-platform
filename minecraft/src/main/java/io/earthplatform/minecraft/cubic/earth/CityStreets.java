package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final double TOWN = .28, CENTRE = .40;
    /** Metres between the fronts up to which a street in a town is paved from front to front. */
    private static final double NARROW = 20;
    private static final int GREEN = CityWaterfront.GRASS | CityWaterfront.PITCH | CityWaterfront.SAND | CityWaterfront.OCEAN
            | CityWaterfront.LAKE | CityWaterfront.PIER | CityWaterfront.POOL;
    private static final Set<String> SETTS = Set.of("Germany", "Austria", "Switzerland", "Czechia", "Czech Republic", "Poland", "Slovakia",
            "Hungary", "Slovenia", "Croatia", "Romania", "Bulgaria", "Italy", "France", "Spain", "Portugal", "Luxembourg", "Belgium",
            "Denmark", "Sweden", "Norway", "Finland", "Estonia", "Latvia", "Lithuania", "Netherlands");
    private static final Map<Block, Block> SLABS = Map.ofEntries(Map.entry(GRAY_CONCRETE, DEEPSLATE_TILE_SLAB),
            Map.entry(WHITE_CONCRETE, SMOOTH_QUARTZ_SLAB), Map.entry(YELLOW_TERRACOTTA, BAMBOO_MOSAIC_SLAB), Map.entry(SMOOTH_STONE, SMOOTH_STONE_SLAB),
            Map.entry(POLISHED_ANDESITE, POLISHED_ANDESITE_SLAB), Map.entry(ANDESITE, ANDESITE_SLAB), Map.entry(STONE_BRICKS, STONE_BRICK_SLAB),
            Map.entry(COBBLESTONE, COBBLESTONE_SLAB), Map.entry(BRICKS, BRICK_SLAB), Map.entry(STONE, STONE_SLAB));

    /**
     * A street's cross-section. {@code width} is the carriageway in metres, 0 to keep the usual one. {@code left} and
     * {@code right} are the blocks from the centre line to where the paving ends on the negative and the positive side,
     * 0 for the usual pavement. A null {@code surface} keeps the usual one.
     */
    record Section(double width, double left, double right, Block surface, Block pavement, boolean kerb, boolean paved) {}

    interface Query { CitySource.Features at(int x, int z, int width); }

    /** The buildings of a 64-block square, a bit for each block whose centre one covers, and their usual height. */
    private record Lots(long[] rows, int count, int height, String country) {}

    private final CityPlan.Terrain terrain;
    private final Query query;
    private final RotatingCache<Long, Lots> lots = new RotatingCache<>(2048);
    private final RotatingCache<Road, CityRoads> designs = new RotatingCache<>(8192);
    private final RotatingCache<Road, double[]> decks = new RotatingCache<>(1024);

    CityStreets(CityPlan.Terrain terrain, Query query) {
        this.terrain = terrain;
        this.query = query;
    }

    void shed() {
        lots.shed();
        designs.shed();
        decks.shed();
    }

    // Height --------------------------------------------------------------------------------------

    /**
     * The smoothed ground: a cubic B-spline over dry ground sampled every {@value #GRID} blocks. A river beside a street
     * doesn't pull it down; where all is water, as under a bridge, it is the water's height.
     */
    final class Field {
        private static final int GRID = 12;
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
                int x = (x0 + k % side) * GRID, z = (z0 + k / side) * GRID, land = terrain.land(x, z), water = terrain.water(x, z);
                wet[k] = water > land;
                value[k] = Math.max(land, water);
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

    Field field(int x0, int z0, int width) { return new Field(x0 - REACH - 1, z0 - REACH - 1, width + 2 * REACH + 2); }

    /** The height of a building's ground floor: the street's, at its front. */
    int doorstep(double x, double z) { return (int) Math.round(new Field(x, z, 1).at(x, z)); }

    /**
     * The height a bridge has without its rise. A straight one runs from bank to bank whatever lies between; the banks of
     * one with bends aren't known here, so it follows the smoothed ground.
     */
    double deck(Field field, Road road, double x, double z) {
        double here = field.at(x, z);
        if (road.before() > 0 || road.after() > 0) return here;
        double[] ends = decks.get(road);
        if (ends == null) decks.put(road, ends = new double[] {new Field(road.x(), road.z(), 1).at(road.x(), road.z()),
                new Field(road.endX(), road.endZ(), 1).at(road.endX(), road.endZ())});
        double t = Math.hypot(x - road.x(), z - road.z()) / Math.max(.01, Math.hypot(road.endX() - road.x(), road.endZ() - road.z()));
        return Math.max(here, ends[0] + Math.min(1, t) * (ends[1] - ends[0]));
    }

    /** What the streets that reach a column make of its height. Streets blend where they cross, so none ends in a step. */
    static final class Grade {
        private double on, onSum, beside, besideSum, path, pathSum;
        private boolean kerb;

        void add(Field field, CityRoads design, int rank, double distance, double side, double px, double pz, double x, double z) {
            double centre = field.at(px, pz), reach = design.reach(side), radius = design.radius;
            if (rank > 1 && distance <= radius) {
                double w = Math.max(1e-3, 1 - distance / radius);
                on += w;
                onSum += w * centre;
                return;
            }
            // Beside the carriageway the paving runs over to the ground the houses stand on.
            double out = distance - radius, t = Math.clamp((out - 1.5) / 6, 0, 1);
            t = t * t * (3 - 2 * t);
            double height = t == 0 ? centre : centre + t * (field.at(x, z) - centre);
            double w = Math.max(1e-3, 1 - out / Math.max(1, reach - radius)) / (Math.max(0, out) + .2);
            if (rank > 1) {
                beside += w;
                besideSum += w * height;
                kerb |= design.section != null && design.section.kerb;
            } else {
                path += w;
                pathSum += w * height;
            }
        }

        /** The surface in half blocks: twice the height of the top full block, and one more for a slab on it. */
        int halves() {
            if (on > 0) return (int) Math.round(2 * onSum / on);
            return (int) Math.round(2 * (beside > 0 ? besideSum / beside : pathSum / path)) + (beside > 0 && kerb ? 1 : 0);
        }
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
        Lots made = new Lots(rows, count, heights.length == 0 ? 0 : heights[heights.length * 3 / 4], terrain.country(x0 + LOT / 2, z0 + LOT / 2));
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

    private boolean built(double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        return (lots(bx, bz).rows[Math.floorMod(bz, LOT)] >>> Math.floorMod(bx, LOT) & 1) != 0;
    }

    /** The share of the ground that is built on round a place, without steps from one square to the next. */
    double coverage(double x, double z) {
        double u = x / LOT - .5, v = z / LOT - .5, total = 0;
        int i = (int) Math.floor(u), j = (int) Math.floor(v);
        u -= i;
        v -= j;
        for (int b = 0; b < 2; b++) for (int a = 0; a < 2; a++)
            total += (a == 0 ? 1 - u : u) * (b == 0 ? 1 - v : v) * lots((i + a) * LOT, (j + b) * LOT).count;
        return total / (LOT * LOT);
    }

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

    /** What the courts and squares of a town centre are paved with. */
    private Block court(int x, int z) {
        return old(x, z) && !bricks(lots(x, z).country, terrain.latitude(x, z)) ? COBBLESTONE : SMOOTH_STONE;
    }

    // Cross-sections ------------------------------------------------------------------------------

    /** A street's profile, at the scale of its middle so that every chunk it runs through makes the same one. */
    CityRoads design(Road road, int rank) {
        CityRoads design = designs.get(road);
        if (design != null) return design;
        RoadInfo info = road.info();
        double scale = terrain.scale((int) Math.floor((road.x() + road.endX()) / 2), (int) Math.floor((road.z() + road.endZ()) / 2));
        design = CityRoads.design(road, rank, scale, info == null || road.dirt() || info.ramp() || info.expressway() || rank > 6
                ? null : section(road, info, rank, scale));
        designs.put(road, design);
        return design;
    }

    private Section section(Road road, RoadInfo info, int rank, double scale) {
        double mx = (road.x() + road.endX()) / 2, mz = (road.z() + road.endZ()) / 2;
        int x = (int) Math.floor(mx), z = (int) Math.floor(mz);
        boolean bricks = bricks(info.country(), terrain.latitude(x, z));
        double built = info.urban() ? coverage(mx, mz) : 0;
        double left = REACH + 1, right = REACH + 1;
        boolean faced = false;
        if (built > 0 && Math.hypot(road.endX() - road.x(), road.endZ() - road.z()) >= .01) {
            double[] fronts = fronts(road);
            left = fronts[0];
            right = fronts[1];
            faced = left <= REACH && right <= REACH;
        }
        double gap = (left + right) * scale;
        boolean town = built >= CENTRE || built >= TOWN && faced && gap <= NARROW;
        boolean old = town && old(x, z);
        boolean access = info.service().equals("driveway") || info.service().equals("parking_aisle");
        boolean shared = info.subclass().equals("pedestrian") || road.kind().equals("pedestrian") || road.kind().equals("living_street")
                || info.subclass().equals("living_street");
        boolean setts = old && (shared || rank <= 3 || rank == 4 && faced && gap <= 12);
        Block pavement = setts && !bricks ? COBBLESTONE : SMOOTH_STONE;
        Block surface = rank == 1 ? town ? pavement : null
                : bricks && info.urban() && rank <= (town ? 4 : 3) ? BRICKS
                : setts ? COBBLESTONE : rank == 2 ? town ? GRAY_CONCRETE : null : null;
        double width = 0;
        if (info.urban() && rank >= 3 && info.width() <= 0 && info.lanes() <= 0 && !road.bridge())
            width = width(rank, road.oneWay(), shared, faced, 2 * Math.min(left, right) * scale, scale);
        boolean kerb = info.urban() && rank >= 3 && !(setts && !bricks) && !shared;
        if (!town || access || road.bridge()) return new Section(width, 0, 0, surface, pavement, kerb && !road.bridge(), false);
        // Two blocks past the usual front take in the recesses between houses that don't line up.
        double most = rank == 1 ? 10 : REACH;
        return new Section(width, Math.min(most, left + 2), Math.min(most, right + 2), surface, pavement, kerb, true);
    }

    /**
     * Metres of carriageway where the map gives neither lanes nor width: what is usual for the class in a town, less where
     * the houses leave no room for it and a pavement on each side. A one-way street with open ground on one side can be
     * half of a divided one, so it stays at two lanes.
     */
    private static double width(int rank, boolean oneWay, boolean shared, boolean faced, double room, double scale) {
        double usual = shared ? 4 : switch (rank) {
            case 6, 5 -> oneWay ? faced && room <= 28 ? 9.6 : 6.6 : 13;
            case 4 -> oneWay ? faced && room <= 28 ? 7 : 6 : 9.6;
            default -> oneWay ? 5 : 7;
        };
        if (room >= 2 * REACH * scale) return usual;
        // The buildings start on the block that was hit.
        return Math.max(3, Math.min(usual, room - 1 - (shared ? 1 : 3)));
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
        int n = 0;
        for (int i = 0; i < samples; i++) {
            double t = length / 2 + ((i + .5) / samples - .5) * span, px = road.x() + t * dx, pz = road.z() + t * dz;
            if (built(px, pz)) continue;
            for (int side = 0; side < 2; side++) {
                int sign = side == 0 ? -1 : 1, d = 1;
                while (d <= REACH && !built(px + sign * d * dz, pz - sign * d * dx)) d++;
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

    /**
     * What becomes of the columns no street covers. {@code taken} says which are, and {@code profiles} gives each road its
     * profile. Banks are left out of distant columns, whose voxels are as high as they are.
     */
    Pad[] ground(int x0, int z0, int step, List<Road> roads, java.util.function.Function<Road, CityRoads> profiles, Field field,
                 CityWaterfront map, java.util.function.IntPredicate taken, int target) {
        Pad[] pads = null;
        double half = (step >> 1) + .5;
        int from = Math.max(target, 0), to = target < 0 ? 256 : target + 1;
        double[] least = null, most = null;
        if (step == 1) for (Road road : roads) {
            CityRoads design = profiles.apply(road);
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
        // One look at the middle and corners settles all but the edge of a centre.
        double side = 16 * step;
        boolean centre = false;
        for (int c = 0; c < 9 && !centre; c++) centre = coverage(x0 + (c % 3) * side / 2, z0 + (c / 3) * side / 2) >= CENTRE - .1;
        if (least == null && !centre) return null;
        for (int i = from; i < to; i++) {
            if (taken.test(i)) continue;
            int x = x0 + (i & 15) * step + (step >> 1), z = z0 + (i >> 4) * step + (step >> 1);
            boolean bank = least != null && least[i] > -1e9;
            boolean paved = centre && open(map, x, z) && coverage(x + .5, z + .5) >= CENTRE;
            if (!bank && !paved) continue;
            int land = terrain.land(x, z);
            if (terrain.water(x, z) > land) continue;
            Pad pad = null;
            if (paved) {
                pad = new Pad(land, (int) Math.round(2 * field.at(x + .5, z + .5)), court(x, z).defaultBlockState(), STONE.defaultBlockState());
            } else {
                // Streets that disagree leave the ground between what they ask for.
                double low = Math.min(least[i], most[i]), high = Math.max(least[i], most[i]);
                int height = (int) Math.round(Math.clamp(land, low, high));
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

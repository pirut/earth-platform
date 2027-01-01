package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * Whose the open ground between the houses of streets-v4 is, and what lies on it. The map has no property lines, so each
 * piece belongs to the nearest house, split into front and back at the wall that faces the street. What a plot looks like is
 * settled once for each house, by how closely a place is built, how the house stands and the country, so a lawn or a paved
 * yard ends with a clean edge. As in {@link CityStreets}, an answer depends on the place and the map alone.
 */
final class CityPlots {
    /** Whose ground, and which part of it. {@code WILD} is left to the land. */
    enum Ground { WILD, PAVED, LAWN, GRAVEL, STRIP, DRIVE }

    private static final int LOT = 64;
    /** Blocks from a house to the end of its plot at most, and the same with room to spare. */
    static final int PLOT = 30, MARGIN = 32;
    /** Square metres from which a building has a plot. A smaller one is a shed on somebody else's. */
    private static final double SHED = 30;
    /** Houses in the nine squares round a place from which on it is a town or suburb, not a village. */
    private static final double SETTLED = 20;
    /** Blocks to a street within which a front yard is no garden. */
    private static final int STOOP = 4;
    /** Blocks between walls or streets up to which there is no room for a garden between them. */
    private static final int NARROW = 4, WITHIN = NARROW / 2;
    /** The columns of a round place NARROW + 1 across, x and z in turn. */
    private static final int[] ROUND = {0, 0, 1, 0, -1, 0, 0, 1, 0, -1, 1, 1, 1, -1, -1, 1, -1, -1, 2, 0, -2, 0, 0, 2, 0, -2, 2, 1, 2, -1, -2, 1, -2, -1, 1, 2, -1, 2, 1, -2, -1, -2};
    /** Blocks from a street's edge to a house up to which it has a path or a drive. */
    static final int WAY = 24;
    /** Blocks from a trunk to the outermost leaves, and between one trunk and the next. */
    static final int CROWN = 2;
    private static final int APART = 6;
    /** Yards that are paved or bare rather than green. */
    private static final Set<String> BARE = Set.of("Spain", "Portugal", "Italy", "Greece", "Malta", "Cyprus", "Turkey", "Morocco", "Algeria", "Tunisia",
            "Libya", "Egypt", "Jordan", "Israel", "Palestine", "Lebanon", "Syria", "Iraq", "Iran", "Saudi Arabia", "Yemen", "Oman", "United Arab Emirates",
            "Qatar", "Kuwait", "Bahrain", "Mexico", "Guatemala", "Honduras", "El Salvador", "Nicaragua", "Costa Rica", "Panama", "Cuba", "Dominican Republic",
            "Colombia", "Venezuela", "Ecuador", "Peru", "Bolivia", "Chile", "Argentina", "Paraguay", "Uruguay", "Brazil", "Japan");

    private static final byte STRIP = 1, NARROWS = 2, STREET = 4;

    /** A 64-block square: for each column the house its ground belongs to, or -1, and what else is known of it. */
    private record Square(short[] owner, byte[] flags, CitySource.Building[] houses) {}

    /**
     * What a house makes of its plot. {@code (nx, nz)} is the way to its street and {@code front} how far along it the front
     * is; {@code depth} is what lies between that and the street, negative without a street. The drive runs beside the house
     * from {@code from} to {@code to} along the front.
     */
    record Yard(boolean settled, Ground ahead, Ground behind, double nx, double nz, double front, double depth, double middle, double half, double back,
                double from, double to) {
        Ground at(double x, double z) {
            double out = x * nx + z * nz - front, along = z * nx - x * nz;
            if (depth > 0 && along >= from && along <= to && out > -Math.min(6, back / 2) && out < depth + 2) return Ground.DRIVE;
            return depth >= 0 && out > 0 ? ahead : behind;
        }
        /** Whether a path to the front door shows on it. */
        boolean path() { return depth > 1 && depth <= WAY && ahead != Ground.PAVED; }
    }

    /** A tree the town has planted: where it stands, the ground there, and its height over it. */
    record Tree(int x, int z, int ground, int height, BlockState log, BlockState leaves) {
        int top() { return ground + height + 1; }
        /** The lowest leaves over a column, or past the top if none are. */
        int bottom(int px, int pz) {
            int dx = Math.abs(px - x), dz = Math.abs(pz - z);
            return dx > CROWN || dz > CROWN || dx + dz > 3 ? top() + 1 : dx + dz == 0 ? ground + height + 1 : ground + height - 2;
        }
        /** The highest leaves over a column that has any. */
        int crown(int px, int pz) {
            int dx = Math.abs(px - x), dz = Math.abs(pz - z);
            return dx + dz <= 1 ? top() : dx <= 1 && dz <= 1 ? ground + height : ground + height - 1;
        }
        boolean trunk(int px, int pz) { return px == x && pz == z; }
        @Nullable BlockState state(int px, int y, int pz) {
            if (trunk(px, pz) && y > ground - 3 && y <= ground + height) return log;
            return y >= bottom(px, pz) && y <= crown(px, pz) ? leaves : null;
        }
    }

    private final CityPlan.Terrain terrain;
    private final CityStreets streets;
    private final CityStreets.Query query;
    private final RotatingCache<Long, Square> squares = new RotatingCache<>(1024);
    private final RotatingCache<Long, Yard> yards = new RotatingCache<>(8192);
    private final RotatingCache<Long, Tree[]> trees = new RotatingCache<>(1024);
    private final RotatingCache<Long, int[]> paths = new RotatingCache<>(4096);

    CityPlots(CityPlan.Terrain terrain, CityStreets streets, CityStreets.Query query) {
        this.terrain = terrain;
        this.streets = streets;
        this.query = query;
    }

    void shed() {
        squares.shed();
        yards.shed();
        trees.shed();
        paths.shed();
    }

    // Whose ground --------------------------------------------------------------------------------

    private Square square(int x, int z) {
        int cx = Math.floorDiv(x, LOT), cz = Math.floorDiv(z, LOT);
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        Square known = squares.get(key);
        if (known != null) return known;
        Square made = survey(cx * LOT, cz * LOT), raced = squares.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    private static final Square EMPTY = new Square(null, null, new CitySource.Building[0]);

    private Square survey(int x0, int z0) {
        int wide = LOT + 2 * MARGIN, west = x0 - MARGIN, north = z0 - MARGIN;
        List<CitySource.Building> buildings = query.at(west, north, wide).buildings().stream()
                .filter(b -> b.base() == 0 && b.use() != CityUse.RUINS).sorted(Comparator.comparingLong(CitySource.Building::id)).toList();
        if (buildings.isEmpty()) return EMPTY;
        double scale = terrain.scale(x0 + LOT / 2, z0 + LOT / 2);
        List<CitySource.Building> houses = new ArrayList<>();
        // Three for a step to the side, four for one across, and below them the house, so that the first of two as close wins.
        int[] near = new int[wide * wide];
        boolean[] built = new boolean[wide * wide];
        Arrays.fill(near, Integer.MAX_VALUE / 2);
        for (var building : buildings) {
            int n = CityHome.area(building.rings().getFirst()) * scale * scale < SHED ? -1 : houses.size();
            if (n >= 0) houses.add(building);
            CityStreets.spans(building.rings(), west, north, wide, (row, from, to) -> {
                for (int i = row * wide + from; i < row * wide + to; i++) {
                    built[i] = true;
                    if (n >= 0) near[i] = Math.min(near[i], n);
                }
            });
        }
        if (houses.size() > Short.MAX_VALUE) houses = houses.subList(0, Short.MAX_VALUE);
        int side = 3 << 16, across = 4 << 16;
        for (int z = 0, i = 0; z < wide; z++) for (int x = 0; x < wide; x++, i++) {
            int least = near[i];
            if (x > 0) least = Math.min(least, near[i - 1] + side);
            if (z > 0) {
                least = Math.min(least, near[i - wide] + side);
                if (x > 0) least = Math.min(least, near[i - wide - 1] + across);
                if (x < wide - 1) least = Math.min(least, near[i - wide + 1] + across);
            }
            near[i] = least;
        }
        for (int z = wide - 1, i = wide * wide - 1; z >= 0; z--) for (int x = wide - 1; x >= 0; x--, i--) {
            int least = near[i];
            if (x < wide - 1) least = Math.min(least, near[i + 1] + side);
            if (z < wide - 1) {
                least = Math.min(least, near[i + wide] + side);
                if (x < wide - 1) least = Math.min(least, near[i + wide + 1] + across);
                if (x > 0) least = Math.min(least, near[i + wide - 1] + across);
            }
            near[i] = least;
        }
        short[] owner = new short[LOT * LOT];
        byte[] flags = new byte[LOT * LOT];
        for (int z = 0, i = 0; z < LOT; z++) for (int x = 0; x < LOT; x++, i++) {
            int k = (z + MARGIN) * wide + x + MARGIN;
            // Under a building, a shed too, there is nothing to say.
            owner[i] = built[k] || near[k] >> 16 > 3 * PLOT ? -1 : (short) near[k];
            if (built[k]) continue;
            boolean strip = false;
            for (int j = -1; j <= 1; j++) for (int h = -1; h <= 1; h++) strip |= built[k + j * wide + h];
            if (strip) flags[i] |= STRIP;
        }
        boolean[] hard = new boolean[wide * wide];
        roads(west, north, wide, MARGIN - NARROW - 1, hard);
        for (int z = 0, i = 0; z < LOT; z++) for (int x = 0; x < LOT; x++, i++) if (hard[(z + MARGIN) * wide + x + MARGIN]) flags[i] |= STREET;
        for (int i = 0; i < hard.length; i++) hard[i] |= built[i];
        // A column has room round it if it is in some round place, NARROW + 1 across, without a wall or street.
        boolean[] roomy = new boolean[LOT * LOT];
        for (int z = -WITHIN; z < LOT + WITHIN; z++) for (int x = -WITHIN; x < LOT + WITHIN; x++) {
            int k = (z + MARGIN) * wide + x + MARGIN;
            boolean free = !hard[k];
            for (int n = 0; n < ROUND.length && free; n += 2) free = !hard[k + ROUND[n + 1] * wide + ROUND[n]];
            for (int n = 0; n < ROUND.length && free; n += 2) {
                int px = x + ROUND[n], pz = z + ROUND[n + 1];
                if (px >= 0 && pz >= 0 && px < LOT && pz < LOT) roomy[pz * LOT + px] = true;
            }
        }
        for (int i = 0; i < flags.length; i++) if (!roomy[i]) flags[i] |= NARROWS;
        return new Square(owner, flags, houses.toArray(CitySource.Building[]::new));
    }

    /** Marks the columns a street or a path runs over, pavement included. */
    private void roads(int x0, int z0, int wide, int border, boolean[] over) {
        for (Road road : query.at(x0 + border, z0 + border, wide - 2 * border).roads()) {
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
            if (road.bridge() || length < .01) continue;
            CityRoads design = streets.design(road, CityPlan.rank(road.kind()));
            dx /= length;
            dz /= length;
            double half = design.extent;
            for (int z = Math.max(border, (int) Math.ceil(Math.min(road.z(), road.endZ()) - half - z0 - .5)); z < wide - border && z0 + z + .5 <= Math.max(road.z(), road.endZ()) + half; z++) {
                double bz = z0 + z + .5 - road.z(), low = Math.min(road.x(), road.endX()) - half, high = Math.max(road.x(), road.endX()) + half;
                if (Math.abs(dz) > 1e-3) {
                    // The strip a road covers cuts a row in one piece.
                    double middle = road.x() + bz * dx / dz, reach = half / Math.abs(dz);
                    low = Math.max(low, middle - reach);
                    high = Math.min(high, middle + reach);
                }
                for (int x = Math.max(border, (int) Math.ceil(low - x0 - .5)); x < wide - border && x0 + x + .5 <= high; x++) {
                    double bx = x0 + x + .5 - road.x(), t = Math.clamp(bx * dx + bz * dz, 0, length);
                    if (design.contains(Math.hypot(bx - t * dx, bz - t * dz), bx * dz - bz * dx)) over[z * wide + x] = true;
                }
            }
        }
    }

    private static int index(int x, int z) { return Math.floorMod(z, LOT) * LOT + Math.floorMod(x, LOT); }

    /** Whether a street or path runs over a column. */
    boolean street(int x, int z) {
        Square square = square(x, z);
        return square.flags != null ? (square.flags[index(x, z)] & STREET) != 0 : streets.covered(x + .5, z + .5);
    }

    /** Whether a building stands so close to an area that some of it can be its plot. */
    boolean any(int x0, int z0, int width) {
        for (int z = Math.floorDiv(z0, LOT); z <= Math.floorDiv(z0 + width - 1, LOT); z++) for (int x = Math.floorDiv(x0, LOT); x <= Math.floorDiv(x0 + width - 1, LOT); x++)
            if (square(x * LOT, z * LOT) != EMPTY) return true;
        return false;
    }

    /** What lies on a column that has no street. The strip along the walls is too thin for {@code far} voxels. */
    Ground at(int x, int z, int step) {
        Square square = square(x, z);
        if (square == EMPTY) return Ground.WILD;
        int i = index(x, z), flags = square.flags[i];
        Yard yard = square.owner[i] < 0 ? null : yard(square.houses[square.owner[i]]);
        if ((flags & STRIP) != 0 && step == 1) return yard != null && yard.settled ? Ground.PAVED : Ground.STRIP;
        if (yard == null) return Ground.WILD;
        Ground ground = yard.at(x + .5, z + .5);
        if (ground == Ground.DRIVE) return step > 2 ? yard.ahead : yard.settled ? ground : Ground.GRAVEL;
        return yard.settled && (flags & NARROWS) != 0 ? Ground.PAVED : ground;
    }

    /** Whether a column is one of those along a wall. */
    boolean strip(int x, int z) {
        Square square = square(x, z);
        return square != EMPTY && (square.flags[index(x, z)] & STRIP) != 0;
    }

    /** The house whose plot a column is on, or null. */
    @Nullable private CitySource.Building owner(int x, int z) {
        Square square = square(x, z);
        int n = square == EMPTY ? -1 : square.owner[index(x, z)];
        return n < 0 ? null : square.houses[n];
    }

    // What a plot looks like ----------------------------------------------------------------------

    Yard yard(CitySource.Building house) {
        Yard known = yards.get(house.id());
        if (known != null) return known;
        Yard made = plan(house), raced = yards.putIfAbsent(house.id(), made);
        return raced == null ? made : raced;
    }

    private Yard plan(CitySource.Building house) {
        double[] ring = house.rings().getFirst();
        double west = Double.MAX_VALUE, east = -west, north = west, south = -west, longest = -1, ax = 1, az = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            west = Math.min(west, ring[i]);
            east = Math.max(east, ring[i]);
            north = Math.min(north, ring[i + 1]);
            south = Math.max(south, ring[i + 1]);
            double dx = ring[i] - ring[j], dz = ring[i + 1] - ring[j + 1], length = Math.hypot(dx, dz);
            if (length <= longest) continue;
            longest = length;
            ax = dx / length;
            az = dz / length;
        }
        double cx = (west + east) / 2, cz = (north + south) / 2;
        int bx = (int) Math.floor(cx), bz = (int) Math.floor(cz);
        double scale = terrain.scale(bx, bz), area = CityHome.area(ring) * scale * scale;
        // The closest street, or for want of one a lane or alley.
        Road street = null;
        double least = 45, qx = 0, qz = 0;
        List<Road> roads = new ArrayList<>(query.at(bx - 40, bz - 40, 80).roads());
        roads.sort(CityPlan.ROAD_ORDER);
        for (Road road : roads) {
            int rank = CityPlan.rank(road.kind());
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), square = dx * dx + dz * dz;
            if (road.bridge() || road.layer() != 0 || rank < 2 || rank > 6 || square < 1e-4) continue;
            double t = Math.clamp(((cx - road.x()) * dx + (cz - road.z()) * dz) / square, 0, 1), px = road.x() + t * dx, pz = road.z() + t * dz;
            double away = Math.hypot(px - cx, pz - cz) + (rank == 2 ? 15 : 0);
            if (away >= least) continue;
            least = away;
            street = road;
            qx = px;
            qz = pz;
        }
        double nx = ax, nz = az;
        if (street != null) {
            double ahead = (qx - cx) * ax + (qz - cz) * az, aside = (qz - cz) * ax - (qx - cx) * az;
            boolean turned = Math.abs(aside) > Math.abs(ahead);
            double sign = Math.signum(turned ? aside : ahead);
            nx = turned ? -az * sign : ax * sign;
            nz = turned ? ax * sign : az * sign;
            if (sign == 0) { nx = ax; nz = az; }
        }
        double front = -Double.MAX_VALUE, rear = Double.MAX_VALUE, left = Double.MAX_VALUE, right = -Double.MAX_VALUE;
        for (int i = 0; i < ring.length; i += 2) {
            double out = ring[i] * nx + ring[i + 1] * nz, along = ring[i + 1] * nx - ring[i] * nz;
            front = Math.max(front, out);
            rear = Math.min(rear, out);
            left = Math.min(left, along);
            right = Math.max(right, along);
        }
        double depth = -1;
        if (street != null) depth = Math.max(0, qx * nx + qz * nz - front - streets.design(street, CityPlan.rank(street.kind())).extent);
        // One plot in a neighbourhood that is on the edge can go either way, so one kind of place passes into the next.
        double odd = (CityBuilding.mix(house.id() ^ 0x506c6f74L) >>> 40) / (double) (1 << 24) - .5;
        double[] town = streets.town(cx, cz);
        boolean settled = town[1] + 8 * odd >= SETTLED || town[0] >= .25;
        if (!settled) {
            double[] drive = depth > 1 && depth <= WAY && area <= 420 ? drive(house, nx, nz, front, rear, left, right, depth) : NONE;
            return new Yard(false, Ground.WILD, Ground.WILD, nx, nz, front, depth, (left + right) / 2, (right - left) / 2, front - rear, drive[0], drive[1]);
        }
        String country = streets.country(bx, bz);
        boolean shop = switch (house.use()) { case RETAIL, FOOD, OFFICE, INDUSTRIAL -> true; default -> false; };
        boolean paved = town[0] + .06 * odd >= town[2] || shop && area > 150 || BARE.contains(country);
        Ground garden = paved ? Ground.PAVED : terrain.dry(bx, bz) ? Ground.GRAVEL : Ground.LAWN;
        CityStreets.Built built = streets.new Built();
        boolean one = beside(built, nx, nz, front, rear, left - 1), other = beside(built, nx, nz, front, rear, right + 1), row = one && other || (one || other) && town[0] >= CityStreets.TOWN;
        // A terrace has a stoop or an area at the front, and its gardens at the back.
        Ground ahead = depth >= 0 && depth < STOOP || row && depth <= (town[0] >= CityStreets.TOWN ? WAY : 10) ? Ground.PAVED : garden;
        double[] drive = garden != Ground.PAVED && ahead != Ground.PAVED && !(one && other) && depth <= WAY && area <= 420 ? drive(house, nx, nz, front, rear, left, right, depth) : NONE;
        return new Yard(true, ahead, garden, nx, nz, front, depth, (left + right) / 2, (right - left) / 2, front - rear, drive[0], drive[1]);
    }

    private static final double[] NONE = {1, 0};

    /** Whether a neighbour stands wall to wall with a house, along the line {@code along}. */
    private static boolean beside(CityStreets.Built built, double nx, double nz, double front, double rear, double along) {
        int hits = 0;
        for (int i = 1; i <= 3; i++) {
            double out = rear + (front - rear) * i / 4;
            if (built.at(out * nx - along * nz, out * nz + along * nx)) hits++;
        }
        return hits >= 2;
    }

    /** Where there is room for a drive beside a house, from the side with more of it: how far along its front it begins and ends. */
    private double[] drive(CitySource.Building house, double nx, double nz, double front, double rear, double left, double right, double depth) {
        CityStreets.Built built = streets.new Built();
        double[] best = NONE;
        int most = 5;
        boolean first = (CityBuilding.mix(house.id()) & 1) != 0;
        for (int k = 0; k < 2; k++) {
            int side = (k == 0) == first ? 1 : -1, room = 0;
            double wall = side > 0 ? right : left;
            // Up to the middle of a gap the ground belongs to the house, so a drive leaves as much on its other side.
            search:
            for (; room < 9; room++) for (double out = front - Math.min(6, (front - rear) / 2); out <= front + depth; out++)
                if (built.at(out * nx - (wall + side * (room + 1)) * nz, out * nz + (wall + side * (room + 1)) * nx)) break search;
            if (room <= most) continue;
            most = room;
            double from = wall + side * 1.2, to = wall + side * (room >= 8 ? 4.3 : 3.3);
            best = new double[] {Math.min(from, to), Math.max(from, to)};
        }
        return best;
    }

    // The way to the door -------------------------------------------------------------------------

    /** Whether a path to a home's front door can cross a chunk. */
    boolean approached(CitySource.Building house, int x0, int z0) {
        double[] ring = house.rings().getFirst();
        double west = Double.MAX_VALUE, east = -west, north = west, south = -west;
        for (int i = 0; i < ring.length; i += 2) {
            west = Math.min(west, ring[i]);
            east = Math.max(east, ring[i]);
            north = Math.min(north, ring[i + 1]);
            south = Math.max(south, ring[i + 1]);
        }
        double most = WAY + ASIDE;
        if (west - most > x0 + 16 || east + most < x0 || north - most > z0 + 16 || south + most < z0) return false;
        Yard yard = yard(house);
        if (!yard.path()) return false;
        double far = yard.depth + 3;
        return west - ASIDE + Math.min(0, far * yard.nx) <= x0 + 16 && east + ASIDE + Math.max(0, far * yard.nx) >= x0
                && north - ASIDE + Math.min(0, far * yard.nz) <= z0 + 16 && south + ASIDE + Math.max(0, far * yard.nz) >= z0;
    }

    /** How far out of a door the way to the street can turn, and with the steps before it. */
    private static final int TURN = 5;
    static final int ASIDE = CityHome.REACH + TURN;

    /**
     * The columns of the path from a home's front door to its street, x and z in turn; empty if none can be laid. It goes
     * straight out of the door, and round one corner if that doesn't lead there.
     */
    int[] path(CitySource.Building house, CityBuilding home) {
        int[] known = paths.get(house.id());
        if (known != null) return known;
        CityHome.Porch porch = home.porch();
        int[] made = porch.length() == 0 ? new int[0] : path(yard(house), porch.x(porch.length() - 1), porch.z(porch.length() - 1), porch.out().getStepX(), porch.out().getStepZ());
        int[] raced = paths.putIfAbsent(house.id(), made);
        return raced == null ? made : raced;
    }

    /** The same from the last of a door's steps and the way out of it. */
    int[] path(Yard yard, int x, int z, int dx, int dz) {
        CityStreets.Built built = streets.new Built();
        boolean lengthways = Math.abs(yard.nx) >= Math.abs(yard.nz);
        int tx = lengthways ? (int) Math.signum(yard.nx) : 0, tz = lengthways ? 0 : (int) Math.signum(yard.nz), far = (int) yard.depth + 3;
        if (dx * yard.nx + dz * yard.nz > .5) {
            int[] out = walk(built, x, z, dx, dz, far, dx, dz, 0);
            if (out != null) return out;
        }
        for (int turn = 1; turn <= TURN && (tx != -dx || tz != -dz) && (tx != dx || tz != dz); turn++) {
            int[] out = walk(built, x, z, dx, dz, turn, tx, tz, far + 6);
            if (out != null) return out;
        }
        return new int[0];
    }

    /** A number of columns one way and then the other, up to the street, or null if a wall is in the way or it isn't reached. */
    @Nullable private int[] walk(CityStreets.Built built, int x, int z, int dx, int dz, int first, int tx, int tz, int then) {
        int[] out = new int[2 * (first + then)];
        for (int n = 0; n < first + then; n++) {
            x += n < first ? dx : tx;
            z += n < first ? dz : tz;
            if (built.at(x + .5, z + .5)) return null;
            if (street(x, z)) return Arrays.copyOf(out, 2 * n);
            out[2 * n] = x;
            out[2 * n + 1] = z;
        }
        return null;
    }

    // Trees ---------------------------------------------------------------------------------------

    /** The trees whose leaves or trunk are over an area, in an order that doesn't depend on who asks. */
    List<Tree> trees(int x0, int z0, int width) {
        List<Tree> out = null;
        for (int cz = Math.floorDiv(z0 - CROWN, LOT); cz <= Math.floorDiv(z0 + width - 1 + CROWN, LOT); cz++)
            for (int cx = Math.floorDiv(x0 - CROWN, LOT); cx <= Math.floorDiv(x0 + width - 1 + CROWN, LOT); cx++) for (Tree tree : trees(cx, cz)) {
                if (tree.x < x0 - CROWN || tree.z < z0 - CROWN || tree.x >= x0 + width + CROWN || tree.z >= z0 + width + CROWN) continue;
                if (out == null) out = new ArrayList<>();
                out.add(tree);
            }
        return out == null ? List.of() : out;
    }

    private static final Tree[] BARREN = {};
    private static final int INSIDE = CROWN;

    private Tree[] trees(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        Tree[] known = trees.get(key);
        if (known != null) return known;
        if (square(cx * LOT, cz * LOT) == EMPTY) return BARREN;
        double leafy = terrain.leafy(cx * LOT + LOT / 2, cz * LOT + LOT / 2);
        // Not kept where the map of trees is lacking just now.
        if (Double.isNaN(leafy)) return plant(cx * LOT, cz * LOT, .3);
        Tree[] made = plant(cx * LOT, cz * LOT, leafy), raced = trees.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    private Tree[] plant(int x0, int z0, double leafy) {
        boolean dry = terrain.dry(x0 + LOT / 2, z0 + LOT / 2);
        // Whether a tree has room depends on those round it, which can stand in the next square.
        int west = x0 - APART, north = z0 - APART, wide = LOT + 2 * APART;
        List<int[]> spots = new ArrayList<>();
        List<Road> roads = query.at(west - CityStreets.REACH, north - CityStreets.REACH, wide + 2 * CityStreets.REACH).roads();
        CityStreets.Built built = streets.new Built();
        for (Road road : roads) along(road, roads, built, west, north, wide, spots, Math.min(.85, (dry ? .05 : .3) + 1.2 * leafy));
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) for (var house : square(x0 + (i == 0 ? -APART : LOT + APART), z0 + (j == 0 ? -APART : LOT + APART)).houses)
            if (seen.add(house.id())) garden(house, built, west, north, wide, spots, (dry ? 0 : .22) + leafy);
        for (var house : square(x0, z0).houses) if (seen.add(house.id())) garden(house, built, west, north, wide, spots, (dry ? 0 : .22) + leafy);
        List<Tree> out = new ArrayList<>();
        double latitude = terrain.latitude(x0 + LOT / 2, z0 + LOT / 2);
        Block log = dry ? ACACIA_LOG : Math.abs(latitude) > 57 ? BIRCH_LOG : Math.abs(latitude) < 23 ? JUNGLE_LOG : OAK_LOG;
        Block leaves = dry ? ACACIA_LEAVES : Math.abs(latitude) > 57 ? BIRCH_LEAVES : Math.abs(latitude) < 23 ? JUNGLE_LEAVES : OAK_LEAVES;
        for (int[] spot : spots) {
            int x = spot[0], z = spot[1];
            if (x < x0 || z < z0 || x >= x0 + LOT || z >= z0 + LOT) continue;
            long rank = CityBuilding.mix(((long) x << 32) ^ z & 0xffffffffL);
            boolean room = true;
            for (int[] other : spots) if ((other[0] != x || other[1] != z) && Math.max(Math.abs(other[0] - x), Math.abs(other[1] - z)) < APART)
                room &= CityBuilding.mix(((long) other[0] << 32) ^ other[1] & 0xffffffffL) < rank;
            if (!room || out.stream().anyMatch(t -> t.x == x && t.z == z)) continue;
            Landmarks.Stamp marks = terrain.landmarks(x & ~15, z & ~15, 1);
            int[] ground = terrain.groundAndWater(x, z);
            if (marks != null && marks.cells[(z & 15) * 16 + (x & 15)] != null || ground[1] > ground[0]) continue;
            out.add(new Tree(x, z, spot[2] == 1 ? (int) Math.round(streets.smooth(x + .5, z + .5)) : ground[0], 6 + (int) (rank >>> 8 & 1), log.defaultBlockState(),
                    leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)));
        }
        out.sort(Comparator.<Tree>comparingInt(t -> t.x).thenComparingInt(t -> t.z));
        return out.toArray(Tree[]::new);
    }

    /** Whether no wall is where the leaves round a trunk go, which leaves room to get past it too. */
    private static boolean clear(CityStreets.Built built, int x, int z) {
        for (int dz = -INSIDE; dz <= INSIDE; dz++) for (int dx = -INSIDE; dx <= INSIDE; dx++) if (built.at(x + dx + .5, z + dz + .5)) return false;
        return true;
    }

    /** Places for trees along a street: halfway between two lamps, beside the kerb, where the pavement has room and no other street is near. */
    private void along(Road road, List<Road> roads, CityStreets.Built built, int west, int north, int wide, List<int[]> spots, double chance) {
        int rank = CityPlan.rank(road.kind());
        double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
        if (rank < 3 || rank > 6 || road.bridge() || length < .01) return;
        CityRoads design = streets.design(road, rank);
        if (!design.sidewalk) return;
        dx /= length;
        dz /= length;
        boolean eastward = Math.abs(dx) >= Math.abs(dz);
        double start = eastward ? road.x() : road.z(), end = eastward ? road.endX() : road.endZ();
        for (int k = Math.floorDiv((int) Math.floor(Math.min(start, end)) - 8, 16) * 16 + 8; k + .5 < Math.max(start, end); k += 16) {
            if (k + .5 < Math.min(start, end)) continue;
            // Not all the same way apart.
            double at = k + .5 + Math.floorMod(CityBuilding.mix(k * 31L + (long) Math.floor(eastward ? road.z() / 256 : road.x() / 256)), 7) - 3;
            double t = (at - start) / (eastward ? dx : dz), px = road.x() + t * dx, pz = road.z() + t * dz;
            if (px < west - 24 || pz < north - 24 || px > west + wide + 24 || pz > north + wide + 24) continue;
            for (int side = -1; side <= 1; side += 2) {
                double off = side * (design.radius + 1.2);
                int x = (int) Math.floor(px + off * dz), z = (int) Math.floor(pz - off * dx);
                if (x < west || z < north || x >= west + wide || z >= north + wide) continue;
                if ((CityBuilding.mix(((long) x << 32) ^ z & 0xffffffffL ^ 0x54726565L) >>> 40) / (double) (1 << 24) >= chance) continue;
                double from = Math.abs((x + .5 - road.x()) * dz - (z + .5 - road.z()) * dx);
                if (from <= design.radius + .3 || from > design.radius + design.verge || !clear(built, x, z) || !apart(road, roads, x + .5, z + .5) || streets.doorway(x + .5, z + .5, 4)) continue;
                spots.add(new int[] {x, z, 1});
            }
        }
    }

    /** Whether a place beside a street is clear of every other one, and of the corners. */
    private boolean apart(Road own, List<Road> roads, double x, double z) {
        for (Road road : roads) {
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), square = dx * dx + dz * dz;
            if (road == own || square < 1e-4) continue;
            double t = Math.clamp(((x - road.x()) * dx + (z - road.z()) * dz) / square, 0, 1), away = Math.hypot(x - road.x() - t * dx, z - road.z() - t * dz);
            if (away > CityStreets.REACH + 6) continue;
            int rank = CityPlan.rank(road.kind());
            double cos = Math.abs(dx * (own.endX() - own.x()) + dz * (own.endZ() - own.z())) / Math.sqrt(square) / Math.hypot(own.endX() - own.x(), own.endZ() - own.z());
            // The map's own line along a pavement is no street: a tree stands beside it. A path that crosses stays free.
            double room = road.bridge() ? 10 : rank < 2 && cos > .9 ? 1 : streets.design(road, rank).radius + (rank < 2 ? 1 : cos > .9 ? .3 : 4);
            if (away < room) return false;
        }
        return true;
    }

    /** A tree behind a house with a garden, and one on a deep front lawn. */
    private void garden(CitySource.Building house, CityStreets.Built built, int west, int north, int wide, List<int[]> spots, double chance) {
        Yard yard = yard(house);
        if (!yard.settled || yard.behind == Ground.PAVED) return;
        long roll = CityBuilding.mix(house.id() ^ 0x47617264L);
        for (int k = 0; k < 2; k++, roll = CityBuilding.mix(roll)) {
            if ((roll >>> 40) / (double) (1 << 24) >= (k == 0 ? Math.min(.75, chance) : Math.min(.4, chance / 2))) continue;
            double way = ((roll & 0xff) / 127.5 - 1) * Math.max(0, yard.half - 1), out;
            if (k == 0) out = -yard.back - 5 - (roll >>> 8 & 7);
            else if (yard.ahead == Ground.PAVED || yard.depth < 8) continue;
            else out = yard.depth / 2;
            double along = yard.middle + way, at = yard.front + out;
            int x = (int) Math.floor(at * yard.nx - along * yard.nz), z = (int) Math.floor(at * yard.nz + along * yard.nx);
            if (x < west || z < north || x >= west + wide || z >= north + wide || !clear(built, x, z)) continue;
            var owner = owner(x, z);
            if (owner == null || owner.id() != house.id()) continue;
            boolean free = true;
            for (int j = -1; j <= 1 && free; j++) for (int i = -1; i <= 1 && free; i++) {
                Ground ground = street(x + i, z + j) ? Ground.PAVED : at(x + i, z + j, 1);
                free = ground == Ground.LAWN || ground == Ground.GRAVEL;
            }
            if (free) spots.add(new int[] {x, z, 0});
        }
    }
}

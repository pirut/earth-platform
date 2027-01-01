package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.CityWaterfront;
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
    enum Ground { WILD, PAVED, LAWN, DESERT, GRAVEL, STRIP, DRIVE }

    private static final int LOT = 64;
    /** Blocks from a house to the end of its plot at most, and the same with room to spare. */
    static final int PLOT = 30, MARGIN = 32;
    /** Square metres from which a building has a plot. A smaller one is a shed on somebody else's. */
    private static final double SHED = 30;
    /** And up to which it is a house that has a drive, or a village's garden. */
    private static final double HOUSE = 420;
    /** Houses in the nine squares round a place from which on it is a town or suburb, not a village. */
    private static final double SETTLED = 20;
    /** Blocks to a street within which a front yard is no garden. */
    private static final int STOOP = 4;
    /** Blocks between walls or streets up to which there is no room for a garden between them. */
    private static final int NARROW = 4, WITHIN = NARROW / 2;
    /** Columns a piece of garden has at least. A smaller one is paved like what lies round it. */
    private static final int SCRAP = 48;
    /** The columns of a round place NARROW + 1 across, x and z in turn. */
    private static final int[] ROUND = {0, 0, 1, 0, -1, 0, 0, 1, 0, -1, 1, 1, 1, -1, -1, 1, -1, -1, 2, 0, -2, 0, 0, 2, 0, -2, 2, 1, 2, -1, -2, 1, -2, -1, 1, 2, -1, 2, 1, -2, -1, -2};
    /** Blocks from a street's edge to a house up to which it has a path or a drive. */
    static final int WAY = 24;
    /** Blocks from a trunk to the outermost leaves, and between one trunk and the next. */
    static final int CROWN = 2;
    private static final int APART = 6;
    /** Of a hundred houses in dry country, those that keep a lawn. */
    private static final int WATERED = 20;
    /** Yards that are paved or bare rather than green. */
    private static final Set<String> BARE = Set.of("Spain", "Portugal", "Italy", "Greece", "Malta", "Cyprus", "Turkey", "Morocco", "Algeria", "Tunisia",
            "Libya", "Egypt", "Jordan", "Israel", "Palestine", "Lebanon", "Syria", "Iraq", "Iran", "Saudi Arabia", "Yemen", "Oman", "United Arab Emirates",
            "Qatar", "Kuwait", "Bahrain", "Mexico", "Guatemala", "Honduras", "El Salvador", "Nicaragua", "Costa Rica", "Panama", "Cuba", "Dominican Republic",
            "Colombia", "Venezuela", "Ecuador", "Peru", "Bolivia", "Chile", "Argentina", "Paraguay", "Uruguay", "Brazil", "Japan");

    private static final byte STRIP = 1, NARROWS = 2, STREET = 4;
    /** Of a column whose piece of garden has been measured, and whether that is large enough. */
    private static final byte ROOM = 1, NONE_LEFT = 2;

    /**
     * A 64-block square: for each column the house its ground belongs to, or -1, and what else is known of it. {@code ground} is
     * all that went into it and into the yards of its houses, with the streets by them.
     */
    private record Square(short[] owner, byte[] flags, CitySource.Building[] houses, byte[] gardens, double[] ground) {
        boolean empty() { return owner == null; }
    }
    /** A yard as it is kept, and the ground that went into it. */
    private record Plot(Yard yard, double[] ground) {}
    /** The trees of a square as they are kept, and the ground that went into them. */
    private record Grove(Tree[] trees, double[] ground) {}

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
        /** What a column shows of it over its own ground, which the trunk always reaches down to. */
        @Nullable BlockState state(int px, int y, int pz) {
            if (trunk(px, pz) && y <= ground + height) return log;
            return y >= bottom(px, pz) && y <= crown(px, pz) ? leaves : null;
        }
    }

    private final CityPlan.Terrain terrain;
    private final CityStreets streets;
    private final CityStreets.Query query;
    private final RotatingCache<Long, Square> squares = new RotatingCache<>(1024);
    private final RotatingCache<Long, Plot> yards = new RotatingCache<>(8192);
    /** Streets are where they are, whatever houses stand there. */
    private final RotatingCache<Long, List<Road>> lanes = new RotatingCache<>(256);
    private final RotatingCache<Long, Grove> trees = new RotatingCache<>(1024);
    private final RotatingCache<Long, int[]> paths = new RotatingCache<>(4096);

    CityPlots(CityPlan.Terrain terrain, CityStreets streets, CityStreets.Query query) {
        this.terrain = terrain;
        this.streets = streets;
        this.query = query;
    }

    void shed() {
        squares.shed();
        yards.shed();
        lanes.shed();
        trees.shed();
        paths.shed();
    }

    // Whose ground --------------------------------------------------------------------------------

    // Houses can be laid again, and what goes by them is then made anew. Until that, what is found kept lacks what they lack. That
    // is noted by any(), yard(), path() and trees(), one of which everyone comes by, and not for each column.

    private Square square(int x, int z) {
        int cx = Math.floorDiv(x, LOT), cz = Math.floorDiv(z, LOT);
        long key = CityStreets.town(cx, cz, terrain.housesLaid());
        Square known = squares.get(key);
        if (known != null) return known;
        Square made = survey(cx * LOT, cz * LOT), raced = squares.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    private Square survey(int x0, int z0) {
        int wide = LOT + 2 * MARGIN, west = x0 - MARGIN, north = z0 - MARGIN;
        List<CitySource.Building> buildings = query.at(west, north, wide).buildings().stream()
                .filter(b -> b.base() == 0 && b.use() != CityUse.RUINS).sorted(Comparator.comparingLong(CitySource.Building::id)).toList();
        double[] ground = {west, north, west + wide, north + wide};
        if (buildings.isEmpty()) return new Square(null, null, new CitySource.Building[0], null, ground);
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
        ground = roads(west, north, wide, MARGIN - NARROW - 1, hard, ground);
        for (var house : houses) ground = CityStreets.with(ground, ground(house));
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
        return new Square(owner, flags, houses.toArray(CitySource.Building[]::new), new byte[LOT * LOT], ground);
    }

    /** Marks the columns a street or a path runs over, pavement included, and adds those streets to some ground. */
    private double[] roads(int x0, int z0, int wide, int border, boolean[] over, double[] ground) {
        for (Road road : query.at(x0 + border, z0 + border, wide - 2 * border).roads()) {
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
            if (road.bridge() || length < .01) continue;
            ground = CityStreets.with(ground, road);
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
        return ground;
    }

    private static int index(int x, int z) { return Math.floorMod(z, LOT) * LOT + Math.floorMod(x, LOT); }

    /** Whether a street or path runs over a column. */
    boolean street(int x, int z) {
        Square square = square(x, z);
        return square.flags != null ? (square.flags[index(x, z)] & STREET) != 0 : streets.covered(x + .5, z + .5);
    }

    /** Whether a building stands so close to an area that some of it can be its plot. */
    boolean any(int x0, int z0, int width) {
        int laid = terrain.housesLaid();
        boolean any = false;
        for (int z = Math.floorDiv(z0, LOT); z <= Math.floorDiv(z0 + width - 1, LOT); z++) for (int x = Math.floorDiv(x0, LOT); x <= Math.floorDiv(x0 + width - 1, LOT); x++) {
            Square square = square(x * LOT, z * LOT);
            streets.profilesKept(laid, square.ground);
            any |= !square.empty();
        }
        return any;
    }

    /** What lies on a column that has no street. The strip along the walls is too thin for {@code far} voxels. */
    Ground at(int x, int z, int step) {
        Square square = square(x, z);
        if (square.empty()) return Ground.WILD;
        int i = index(x, z);
        Ground ground = at(square, i, x, z, step);
        if (!garden(ground)) return ground;
        if (step == 1 && (square.flags[i] & STREET) == 0) return scrap(square, i, x, z) ? Ground.STRIP : ground;
        // A distant column can show a garden where there is a strip, a drive or a path close by. It is as large as the one beside it.
        if (seed(square, i, x, z)) return scrap(square, i, x, z) ? Ground.STRIP : ground;
        for (int d = 1; d <= 2; d++) for (int k = 0; k < 4; k++) {
            int px = x + (k == 0 ? d : k == 1 ? -d : 0), pz = z + (k == 2 ? d : k == 3 ? -d : 0), j = index(px, pz);
            Square there = square(px, pz);
            if (!there.empty() && seed(there, j, px, pz) && !scrap(there, j, px, pz)) return ground;
        }
        return Ground.STRIP;
    }

    private static boolean garden(Ground ground) { return ground == Ground.LAWN || ground == Ground.DESERT; }

    /** Whether a column is garden at full size. Only from one of those is a piece measured, or who asks first would change it. */
    private boolean seed(Square square, int i, int x, int z) { return (square.flags[i] & STREET) == 0 && garden(at(square, i, x, z, 1)); }

    /** The same before small pieces of garden are paved. */
    private Ground at(Square square, int i, int x, int z, int step) {
        int flags = square.flags[i];
        Yard yard = square.owner[i] < 0 ? null : plot(square.houses[square.owner[i]]).yard;
        if (yard == null) return (flags & STRIP) != 0 && step == 1 ? Ground.STRIP : Ground.WILD;
        Ground ground = yard.at(x + .5, z + .5);
        // Beside a lawn the paving lies as high as the lawn. In a paved yard it is part of that, which is as high as the street.
        if ((flags & STRIP) != 0 && step == 1 || yard.settled && (flags & NARROWS) != 0) return yard.settled && ground == Ground.PAVED ? ground : Ground.STRIP;
        if (ground == Ground.DRIVE) return step > 2 ? yard.ahead : yard.settled ? ground : Ground.GRAVEL;
        return ground;
    }

    /** Whether the piece of garden a column is in has fewer than {@link #SCRAP} columns, wherever the squares part it. */
    private boolean scrap(Square square, int i, int x, int z) {
        byte known = square.gardens[i];
        if (known != 0) return known == NONE_LEFT;
        java.util.Set<Long> piece = new java.util.LinkedHashSet<>();
        java.util.ArrayDeque<int[]> edge = new java.util.ArrayDeque<>();
        edge.add(new int[] {x, z});
        piece.add(pack(x, z));
        boolean room = false;
        while (!edge.isEmpty() && !room) {
            int[] at = edge.remove();
            for (int k = 0; k < 4 && !room; k++) {
                int px = at[0] + (k == 0 ? 1 : k == 1 ? -1 : 0), pz = at[1] + (k == 2 ? 1 : k == 3 ? -1 : 0);
                if (piece.contains(pack(px, pz))) continue;
                Square there = square(px, pz);
                if (there.empty()) continue;
                int j = index(px, pz);
                if (!seed(there, j, px, pz)) continue;
                piece.add(pack(px, pz));
                edge.add(new int[] {px, pz});
                room = there.gardens[j] == ROOM || piece.size() >= SCRAP;
            }
        }
        // What one piece has in common. Several threads can only come to the same.
        for (long at : piece) {
            int px = (int) (at >> 32), pz = (int) at;
            if (Math.floorDiv(px, LOT) == Math.floorDiv(x, LOT) && Math.floorDiv(pz, LOT) == Math.floorDiv(z, LOT)) square.gardens[index(px, pz)] = room ? ROOM : NONE_LEFT;
        }
        return !room;
    }

    private static long pack(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }

    /** Whether a column belongs to a house of a village, which has grass round it whatever the land cover map makes of the place. */
    boolean village(int x, int z) {
        CitySource.Building house = owner(x, z);
        if (house == null || plot(house).yard.settled) return false;
        double scale = terrain.scale(x, z);
        return !shop(house) && CityHome.area(house.rings().getFirst()) * scale * scale <= HOUSE;
    }

    private static boolean shop(CitySource.Building house) {
        return switch (house.use()) { case RETAIL, FOOD, OFFICE, INDUSTRIAL -> true; default -> false; };
    }

    // Dry country: no gravel, which falls and looks like the paving from afar.
    private static final BlockState[] PIT = {SAND.defaultBlockState(), SANDSTONE.defaultBlockState()};
    private static final BlockState[][] CRUSHED = {{WHITE_TERRACOTTA.defaultBlockState(), SANDSTONE.defaultBlockState()}, {WHITE_TERRACOTTA.defaultBlockState(), SANDSTONE.defaultBlockState()},
            {PACKED_MUD.defaultBlockState(), SANDSTONE.defaultBlockState()}, {SMOOTH_SANDSTONE.defaultBlockState(), SANDSTONE.defaultBlockState()}};

    /** Blocks across a neighbourhood whose dry yards look alike, and of a hundred houses in it those that differ. */
    static final int ALIKE = 192;
    private static final int ODD = 15;

    /** What a yard in dry country is covered with: one thing for each house, and mostly what the houses round it have. */
    BlockState[] desert(int x, int z) {
        CitySource.Building house = owner(x, z);
        if (house == null) return CRUSHED[0];
        long roll = CityBuilding.mix(house.id() ^ 0x447279L);
        if (Math.floorMod(roll >>> 8, 100) >= ODD) {
            Yard yard = plot(house).yard;
            double out = yard.front - yard.back / 2;
            roll = CityBuilding.mix(pack((int) Math.floor((out * yard.nx - yard.middle * yard.nz) / ALIKE), (int) Math.floor((out * yard.nz + yard.middle * yard.nx) / ALIKE)) ^ 0x546f6e65L);
        }
        return CRUSHED[Math.floorMod(roll, CRUSHED.length)];
    }

    /** Whether the yards of a country are paved or bare rather than green. */
    static boolean bare(@Nullable String country) { return country != null && BARE.contains(country); }

    /** What grows in a dry yard at a column: a plant, how tall, and what it needs under it. */
    record Shrub(BlockState plant, int tall, BlockState[] on) {}
    private static final int SCATTER = 5;

    /** The plant at a column of a dry yard, or null. It has level ground of the same yard on all sides. */
    @Nullable Shrub shrub(int x, int z, int land) {
        int cx = Math.floorDiv(x, SCATTER), cz = Math.floorDiv(z, SCATTER);
        long roll = CityBuilding.mix(pack(cx, cz) ^ 0x53687275L);
        if (Math.floorMod(roll >>> 8, SCATTER) != Math.floorMod(x, SCATTER) || Math.floorMod(roll >>> 16, SCATTER) != Math.floorMod(z, SCATTER)) return null;
        int kind = (int) (roll >>> 40) % 100;
        if (kind < 0 || kind >= 45) return null;
        CitySource.Building house = owner(x, z);
        for (int k = 0; k < 4; k++) {
            int px = x + (k == 0 ? 1 : k == 1 ? -1 : 0), pz = z + (k == 2 ? 1 : k == 3 ? -1 : 0);
            if (street(px, pz) || at(px, pz, 1) != Ground.DESERT || !house.equals(owner(px, pz)) || terrain.land(px, pz) != land) return null;
        }
        if (kind < 20) return new Shrub(DEAD_BUSH.defaultBlockState(), 1, PIT);
        if (kind < 33) return new Shrub(ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true), 1, null);
        // A bank beside a street could be higher than the ground next to it.
        for (int d = 4; d <= 8; d += 4) for (int k = 0; k < 8; k++)
            if (street(x + d * (k < 3 ? 1 : k < 6 ? -1 : 0), z + d * (k == 6 ? 1 : k == 7 ? -1 : k % 3 - 1))) return null;
        return new Shrub(CACTUS.defaultBlockState(), 1 + (int) (roll >>> 50) % 3, PIT);
    }

    /** Whether a column is one of those along a wall. */
    boolean strip(int x, int z) {
        Square square = square(x, z);
        return !square.empty() && (square.flags[index(x, z)] & STRIP) != 0;
    }

    /** The house whose plot a column is on, or null. */
    @Nullable private CitySource.Building owner(int x, int z) {
        Square square = square(x, z);
        int n = square.empty() ? -1 : square.owner[index(x, z)];
        return n < 0 ? null : square.houses[n];
    }

    // What a plot looks like ----------------------------------------------------------------------

    /** For tests, which want a yard of their own. */
    void keep(CitySource.Building house, Yard yard) { yards.put(CityStreets.town(house.id(), terrain.housesLaid()), new Plot(yard, ground(house))); }

    Yard yard(CitySource.Building house) {
        int laid = terrain.housesLaid();
        Plot plot = plot(house);
        streets.profilesKept(laid, plot.ground);
        return plot.yard;
    }

    private Plot plot(CitySource.Building house) {
        long key = CityStreets.town(house.id(), terrain.housesLaid());
        Plot known = yards.get(key);
        if (known != null) return known;
        Plot made = new Plot(plan(house), ground(house)), raced = yards.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    /** What a house's yard can go by: where it stands, and every street near it. Houses further off count through the streets alone. */
    private double[] ground(CitySource.Building house) {
        double[] ring = house.rings().getFirst(), at = {ring[0], ring[1], ring[0], ring[1]};
        for (int i = 2; i < ring.length; i += 2) at = CityStreets.with(at, new double[] {ring[i], ring[i + 1], ring[i], ring[i + 1]});
        double[] ground = at;
        for (Road road : lanes((int) Math.floor((at[0] + at[2]) / 2), (int) Math.floor((at[1] + at[3]) / 2))) if (!road.bridge()) ground = CityStreets.with(ground, road);
        return ground;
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
        for (Road road : lanes(bx, bz)) {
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
            double[] drive = depth > 1 && depth <= WAY && area <= HOUSE ? drive(house, nx, nz, front, rear, left, right, depth) : NONE;
            return new Yard(false, Ground.WILD, Ground.WILD, nx, nz, front, depth, (left + right) / 2, (right - left) / 2, front - rear, drive[0], drive[1]);
        }
        String country = streets.country(bx, bz);
        boolean paved = town[0] + .06 * odd >= town[2] || shop(house) && area > 150 || BARE.contains(country);
        Ground garden = paved ? Ground.PAVED : terrain.dry(bx, bz) && Math.floorMod(CityBuilding.mix(house.id() ^ 0x4c61776eL), 100) >= WATERED ? Ground.DESERT : Ground.LAWN;
        CityStreets.Built built = streets.new Built();
        boolean one = beside(built, nx, nz, front, rear, left - 1), other = beside(built, nx, nz, front, rear, right + 1), row = one && other || (one || other) && town[0] >= CityStreets.TOWN;
        // A terrace has a stoop or an area at the front, and its gardens at the back.
        Ground ahead = depth >= 0 && depth < STOOP || row && depth <= (town[0] >= CityStreets.TOWN ? WAY : 10) ? Ground.PAVED : garden;
        double[] drive = garden != Ground.PAVED && ahead != Ground.PAVED && !(one && other) && depth <= WAY && area <= HOUSE ? drive(house, nx, nz, front, rear, left, right, depth) : NONE;
        return new Yard(true, ahead, garden, nx, nz, front, depth, (left + right) / 2, (right - left) / 2, front - rear, drive[0], drive[1]);
    }

    /** The roads near a square of 64 blocks, which the houses of it share. */
    private List<Road> lanes(int x, int z) {
        int x0 = Math.floorDiv(x, LOT) * LOT, z0 = Math.floorDiv(z, LOT) * LOT;
        List<Road> known = lanes.get(pack(x0, z0));
        if (known != null) return known;
        List<Road> made = query.at(x0 - 40, z0 - 40, LOT + 80).roads().stream().sorted(CityPlan.ROAD_ORDER).toList(), raced = lanes.putIfAbsent(pack(x0, z0), made);
        return raced == null ? made : raced;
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

    /** Whether a path to a home's front door can cross an area. */
    boolean approached(CitySource.Building house, int x0, int z0, int width) {
        double[] ring = house.rings().getFirst();
        double west = Double.MAX_VALUE, east = -west, north = west, south = -west;
        for (int i = 0; i < ring.length; i += 2) {
            west = Math.min(west, ring[i]);
            east = Math.max(east, ring[i]);
            north = Math.min(north, ring[i + 1]);
            south = Math.max(south, ring[i + 1]);
        }
        if (west - MOST > x0 + width || east + MOST < x0 || north - MOST > z0 + width || south + MOST < z0) return false;
        Yard yard = yard(house);
        if (!yard.path()) return false;
        // A path runs along x or z, for its full length also if its street is at an angle.
        double far = yard.depth + OVER;
        return west - ASIDE - (yard.nx < 0 ? far : 0) <= x0 + width && east + ASIDE + (yard.nx > 0 ? far : 0) >= x0
                && north - ASIDE - (yard.nz < 0 ? far : 0) <= z0 + width && south + ASIDE + (yard.nz > 0 ? far : 0) >= z0;
    }

    /** How far out of a door the way to the street can turn, and with the steps before it. */
    private static final int TURN = 5;
    private static final int ASIDE = CityHome.REACH + TURN;
    /** How much longer than the front yard is deep a path can get, and how far from the house it can end at most. */
    private static final int OVER = 9;
    static final int MOST = WAY + OVER + ASIDE;

    /**
     * The columns of the path from a home's front door to its street, x and z in turn; empty if none can be laid. It goes
     * straight out of the door, and round one corner if that doesn't lead there.
     */
    int[] path(CitySource.Building house, CityBuilding home) {
        // Notes what the path lacks too, which ends at one of the streets by the yard.
        Yard yard = yard(house);
        long key = CityStreets.town(house.id(), terrain.housesLaid());
        int[] known = paths.get(key);
        if (known != null) return known;
        CityHome.Porch porch = home.porch();
        int[] made = porch.length() == 0 ? new int[0] : path(yard, porch.x(porch.length() - 1), porch.z(porch.length() - 1), porch.out().getStepX(), porch.out().getStepZ());
        if (made.length > 0 && !open(made)) made = new int[0];
        int[] raced = paths.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    /** Whether the map has nothing of its own, such as a beach, a park or a railway, where a path would run. */
    private boolean open(int[] path) {
        int west = path[0], east = west, north = path[1], south = north;
        for (int k = 2; k < path.length; k += 2) {
            west = Math.min(west, path[k]);
            east = Math.max(east, path[k]);
            north = Math.min(north, path[k + 1]);
            south = Math.max(south, path[k + 1]);
        }
        int width = Math.max(east - west, south - north) + 1;
        CityWaterfront map = terrain.mapped(west, north, width);
        List<double[]> tracks = terrain.tracks(west, north, width);
        for (int k = 0; k < path.length; k += 2) {
            if (!CityStreets.open(map, path[k], path[k + 1])) return false;
            for (double[] track : tracks) if (CityStreets.away(track, path[k] + .5, path[k + 1] + .5) < CityStreets.TRACK) return false;
        }
        return true;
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
    /** Blocks from a tree to the house whose garden it stands in, at most. */
    private static final int FROM = 30;

    private Tree[] trees(int cx, int cz) {
        int laid = terrain.housesLaid();
        long key = CityStreets.town(cx, cz, laid);
        Grove known = trees.get(key);
        if (known != null) {
            streets.profilesKept(laid, known.ground);
            return known.trees;
        }
        Square square = square(cx * LOT, cz * LOT);
        if (square.empty()) {
            streets.profilesKept(laid, square.ground);
            return BARREN;
        }
        Planting planting = new Planting(cx * LOT, cz * LOT);
        Tree[] made = planting.trees();
        double[] ground = CityStreets.with(square.ground, planting.about);
        // Made of what is kept of the squares and yards round it.
        streets.profilesKept(laid, ground);
        // Not kept where the map of trees is lacking just now.
        if (planting.guessed) return made;
        Grove raced = trees.putIfAbsent(key, new Grove(made, ground));
        return raced == null ? made : raced.trees;
    }

    /** What a square of 64 blocks has for trees: how many there are, whether it is dry, and which kind grows. */
    private record Country(double leafy, boolean dry, Wood wood) {}
    /** The trees of a town, by climate. */
    enum Wood {
        OAK(OAK_LOG, OAK_LEAVES), BIRCH(BIRCH_LOG, BIRCH_LEAVES), SPRUCE(SPRUCE_LOG, SPRUCE_LEAVES), JUNGLE(JUNGLE_LOG, JUNGLE_LEAVES), ACACIA(ACACIA_LOG, ACACIA_LEAVES), NONE(null, null);
        final Block log, leaves;
        Wood(Block log, Block leaves) { this.log = log; this.leaves = leaves; }
    }
    private record Spot(int x, int z, boolean street, int ground) {}

    /** One square being planted. Each place for a tree is judged by itself, so that two squares agree on one they both look at. */
    private final class Planting {
        final int x0, z0, west, north, wide;
        final CitySource.Features features;
        final List<Road> roads;
        final List<CitySource.Building> buildings;
        final CityWaterfront map;
        final List<double[]> tracks;
        /** The homes a path to whose door can come near a garden tree. Their houses can be far away. */
        @Nullable List<CitySource.Building> approached;
        final CityStreets.Built built = streets.new Built();
        final List<Spot> spots = new ArrayList<>();
        final java.util.Map<Long, Country> countries = new java.util.HashMap<>();
        final List<CityBridges.Span> spans;
        /** What of a building hangs over the ground, with room for a crown round the area. */
        final boolean[] over;
        boolean guessed;
        /** All the ground that the trees go by. */
        double[] about;

        Planting(int x0, int z0) {
            this.x0 = x0;
            this.z0 = z0;
            // Whether a tree has room depends on those round it, which can stand in the next square.
            west = x0 - APART;
            north = z0 - APART;
            wide = LOT + 2 * APART;
            features = query.at(west - FROM, north - FROM, wide + 2 * FROM);
            about = new double[] {west - FROM, north - FROM, west + wide + FROM, north + wide + FROM};
            roads = features.roads();
            for (Road road : roads) about = CityStreets.with(about, road);
            buildings = features.buildings();
            int side = wide + 2 * CROWN;
            map = terrain.mapped(west - CROWN, north - CROWN, side);
            tracks = terrain.tracks(west - CROWN, north - CROWN, side);
            over = new boolean[side * side];
            for (var building : buildings) if (building.base() > 0 && building.use() != CityUse.RUINS)
                CityStreets.spans(building.rings(), west - CROWN, north - CROWN, side, (row, from, to) -> Arrays.fill(over, row * side + from, row * side + to, true));
            CityBridges bridges = terrain.bridges();
            spans = bridges == null || !CityBridges.candidate(features) ? List.of() : bridges.spans(west - CROWN, north - CROWN, side, terrain);
        }

        Country country(int x, int z) {
            return countries.computeIfAbsent(pack(Math.floorDiv(x, LOT), Math.floorDiv(z, LOT)), key -> {
                int cx = Math.floorDiv(x, LOT) * LOT + LOT / 2, cz = Math.floorDiv(z, LOT) * LOT + LOT / 2;
                double leafy = terrain.leafy(cx, cz);
                if (Double.isNaN(leafy)) {
                    guessed = true;
                    leafy = .3;
                }
                return new Country(leafy, terrain.dry(cx, cz), terrain.wood(cx, cz));
            });
        }

        Tree[] trees() {
            for (Road road : roads) along(road);
            double scale = terrain.scale(x0 + LOT / 2, z0 + LOT / 2);
            for (var house : buildings) if (house.base() == 0 && house.use() != CityUse.RUINS && CityHome.area(house.rings().getFirst()) * scale * scale >= SHED * .95) garden(house);
            List<Tree> out = new ArrayList<>();
            for (Spot spot : spots) {
                int x = spot.x, z = spot.z;
                if (x < x0 || z < z0 || x >= x0 + LOT || z >= z0 + LOT) continue;
                long rank = CityBuilding.mix(((long) x << 32) ^ z & 0xffffffffL);
                boolean room = true;
                for (Spot other : spots) if ((other.x != x || other.z != z) && Math.max(Math.abs(other.x - x), Math.abs(other.z - z)) < APART)
                    room &= CityBuilding.mix(((long) other.x << 32) ^ other.z & 0xffffffffL) < rank;
                if (!room || out.stream().anyMatch(t -> t.x == x && t.z == z)) continue;
                Landmarks.Stamp marks = terrain.landmarks(x & ~15, z & ~15, 1);
                int[] ground = terrain.groundAndWater(x, z);
                Landmarks.Column mark = marks == null ? null : marks.cells[(z & 15) * 16 + (x & 15)];
                // The blade of a turbine is far over it.
                if (mark != null && !mark.airy || ground[1] > ground[0]) continue;
                Wood wood = country(x, z).wood;
                out.add(new Tree(x, z, spot.street ? spot.ground : ground[0], 6 + (int) (rank >>> 8 & 1), wood.log.defaultBlockState(),
                        wood.leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)));
            }
            out.sort(Comparator.<Tree>comparingInt(t -> t.x).thenComparingInt(t -> t.z));
            return out.toArray(Tree[]::new);
        }

        /** Whether a tree can stand at a place at all: nothing over it, no lamp beside it, no way to a door, and nothing the map wants there. */
        private boolean free(int x, int z, int ground, boolean street) {
            if (country(x, z).wood == Wood.NONE || !clear(built, x, z)) return false;
            int side = wide + 2 * CROWN;
            for (int dz = -CROWN; dz <= CROWN; dz++) for (int dx = -CROWN; dx <= CROWN; dx++) {
                if (over[(z + dz - north + CROWN) * side + x + dx - west + CROWN]) return false;
                // Leaves of a street tree can hang over a lawn.
                if (!CityStreets.open(map, x + dx, z + dz) && (!street || dx == 0 && dz == 0 || map.has(x + dx, z + dz, ~CityWaterfront.GRASS & CityStreets.GREEN))) return false;
                for (var span : spans) if (span.sample(x + dx, z + dz, 1) != null) return false;
            }
            for (double[] track : tracks) if (CityStreets.away(track, x + .5, z + .5) < CityStreets.TRACK + CROWN) return false;
            double scale = Double.NaN;
            for (Road road : roads) {
                int rank = CityPlan.rank(road.kind());
                double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), length = Math.hypot(dx, dz);
                if (length < .01) continue;
                dx /= length;
                dz /= length;
                double bx = x + .5 - road.x(), bz = z + .5 - road.z(), t = Math.clamp(bx * dx + bz * dz, 0, length), away = Math.hypot(bx - t * dx, bz - t * dz);
                if (road.bridge()) {
                    if (away > 32) continue;
                    if (Double.isNaN(scale)) scale = terrain.scale(x, z);
                    if (away < CityRoads.design(road, rank, scale).extent + CROWN + 1.5) return false;
                    continue;
                }
                if (!street || rank < 4 || rank > 6 || road.dirt() || away > CityStreets.REACH) continue;
                CityRoads design = streets.design(road, rank);
                if (design.sidewalk) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                    double lx = bx + i, lz = bz + j, at = Math.clamp(lx * dx + lz * dz, 0, length);
                    int along = (int) Math.floor(Math.abs(dx) >= Math.abs(dz) ? x + i + .5 : z + j + .5);
                    if (CityPlan.lamp(Math.hypot(lx - at * dx, lz - at * dz), design.radius, lx * dz - lz * dx, dx, dz, along)) return false;
                }
            }
            // Stoops and the steps before a door, and the way from there to the street.
            int[] levels = null;
            for (var house : buildings) {
                if (!homely(house)) continue;
                double away = away(house, x, z);
                if (away > CityHome.REACH + 2) continue;
                CityBuilding home = streets.building(house);
                // Working out where the steps are takes long, and so does whether the floor is raised. The next step out is one
                // further down or up, so none is further out than the floor is from the ground right there, beside the tree.
                if (!home.home) continue;
                if (away > 3) {
                    if (levels == null) levels = levels(x, z, ground, street);
                    if (away > 3 + Math.max(home.base + CityFront.STOOP - levels[0], levels[1] - home.base)) continue;
                    int floor = home.bottom();
                    if (away > 3 + Math.max(floor - levels[0], levels[1] - floor)) continue;
                }
                CityHome.Porch porch = home.porch();
                for (int k = 0; k < porch.length(); k++) if (Math.abs(porch.x(k) - x) <= 1 && Math.abs(porch.z(k) - z) <= 1) return false;
            }
            if (street) return true;
            if (approached == null) {
                int reach = MOST + 1;
                approached = query.at(west - reach, north - reach, wide + 2 * reach).buildings().stream()
                        .filter(house -> homely(house) && approached(house, west - 1, north - 1, wide + 2)).toList();
                for (var house : approached) about = CityStreets.with(about, plot(house).ground);
            }
            for (var house : approached) {
                if (!approached(house, x - 1, z - 1, 3)) continue;
                CityBuilding home = streets.building(house);
                if (!home.home) continue;
                int[] path = path(house, home);
                for (int k = 0; k < path.length; k += 2) if (Math.abs(path[k] - x) <= 1 && Math.abs(path[k + 1] - z) <= 1) return false;
            }
            return true;
        }

        /** The lowest and the highest ground at a tree and right round it. */
        private int[] levels(int x, int z, int ground, boolean street) {
            int low = ground, high = ground;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (i != 0 || j != 0) {
                int level = street ? streets.paving(x + i, z + j) : CityPlan.NO_FOOTING;
                if (level == CityPlan.NO_FOOTING) level = terrain.land(x + i, z + j);
                low = Math.min(low, level);
                high = Math.max(high, level);
            }
            return new int[] {low, high};
        }

        /** Whether a building can be a home with a front door, as far as that is known before it is made. */
        private boolean homely(CitySource.Building house) {
            if (house.base() != 0 || house.use() == CityUse.RUINS || house.height() >= CityMassing.MIN_HEIGHT) return false;
            double[] ring = house.rings().getFirst();
            double scale = terrain.scale((int) Math.floor(ring[0]), (int) Math.floor(ring[1])), area = CityHome.area(ring) * scale * scale;
            return area > SHED * .95 && area < HOUSE * 1.05;
        }

        /** Blocks from the middle of a column to the walls of a house. */
        private static double away(CitySource.Building house, int x, int z) {
            double[] ring = house.rings().getFirst();
            double least = Double.MAX_VALUE, px = x + .5, pz = z + .5;
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                double dx = ring[i] - ring[j], dz = ring[i + 1] - ring[j + 1], square = dx * dx + dz * dz;
                double t = square == 0 ? 0 : Math.clamp(((px - ring[j]) * dx + (pz - ring[j + 1]) * dz) / square, 0, 1);
                least = Math.min(least, Math.hypot(px - ring[j] - t * dx, pz - ring[j + 1] - t * dz));
            }
            return least;
        }

        /** Places for trees along a street: halfway between two lamps, beside the kerb, where the pavement has room and no other street is near. */
        private void along(Road road) {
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
                    if ((CityBuilding.mix(((long) x << 32) ^ z & 0xffffffffL ^ 0x54726565L) >>> 40) / (double) (1 << 24) >= Math.min(.85, (country(x, z).dry ? .05 : .3) + 1.2 * country(x, z).leafy)) continue;
                    double from = Math.abs((x + .5 - road.x()) * dz - (z + .5 - road.z()) * dx);
                    if (from > design.radius + design.verge || !apart(road, roads, x + .5, z + .5) || streets.doorway(x + .5, z + .5, 4)) continue;
                    int ground = streets.paving(x, z);
                    if (ground != CityPlan.NO_FOOTING && free(x, z, ground, true)) spots.add(new Spot(x, z, true, ground));
                }
            }
        }

        /** A tree behind a house with a garden, and one on a deep front lawn. */
        private void garden(CitySource.Building house) {
            Plot plot = plot(house);
            Yard yard = plot.yard;
            about = CityStreets.with(about, plot.ground);
            if (!yard.settled || yard.behind == Ground.PAVED) return;
            long roll = CityBuilding.mix(house.id() ^ 0x47617264L);
            for (int k = 0; k < 2; k++, roll = CityBuilding.mix(roll)) {
                double way = ((roll & 0xff) / 127.5 - 1) * Math.max(0, yard.half - 1), out;
                if (k == 0) out = -yard.back - 5 - (roll >>> 8 & 7);
                else if (yard.ahead == Ground.PAVED || yard.depth < 8) continue;
                else out = yard.depth / 2;
                double along = yard.middle + way, at = yard.front + out;
                int x = (int) Math.floor(at * yard.nx - along * yard.nz), z = (int) Math.floor(at * yard.nz + along * yard.nx);
                if (x < west || z < north || x >= west + wide || z >= north + wide) continue;
                double chance = (country(x, z).dry ? 0 : .22) + country(x, z).leafy;
                if ((roll >>> 40) / (double) (1 << 24) >= (k == 0 ? Math.min(.75, chance) : Math.min(.4, chance / 2))) continue;
                var owner = owner(x, z);
                if (owner == null || owner.id() != house.id()) continue;
                boolean free = true;
                for (int j = -1; j <= 1 && free; j++) for (int i = -1; i <= 1 && free; i++) {
                    Ground ground = street(x + i, z + j) ? Ground.PAVED : at(x + i, z + j, 1);
                    free = CityPlots.garden(ground);
                }
                if (free && free(x, z, terrain.land(x, z), false)) spots.add(new Spot(x, z, false, 0));
            }
        }
    }

    /** Whether no wall is where the leaves round a trunk go, which leaves room to get past it too. */
    private static boolean clear(CityStreets.Built built, int x, int z) {
        for (int dz = -INSIDE; dz <= INSIDE; dz++) for (int dx = -INSIDE; dx <= INSIDE; dx++) if (built.at(x + dx + .5, z + dz + .5)) return false;
        return true;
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
}

package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CityKind;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlanner;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeShape;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeUse;
import io.earthplatform.minecraft.cubic.earth.rooms.Premises;
import io.earthplatform.minecraft.cubic.earth.rooms.Premises.Use;
import io.earthplatform.minecraft.cubic.earth.rooms.Shaft;
import io.earthplatform.minecraft.cubic.earth.rooms.Side;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * What the planner needs to know of a building that is no home: its storeys, the space in them, the front door, and the stairwells it shares with the
 * parts of the building under and over it. It depends on nothing but the map and the ground, so every part of a tower works out the same stairs.
 */
final class CityIndoors {
    /** A column that is a room, and one that is a wall, as {@link HomeShape} has them. */
    static final byte ROOM = 1, WALL = 2;
    /** No taller room than this for one storey, unless it is a hall. */
    private static final int HIGHEST_HALL = 22;
    /** How far along a wall the front door is looked for at once, both ways. */
    private static final int WINDOW = 20;
    /** Larger ones would take too much room to plan. */
    private static final int LONGEST = 640;
    /** So many shapes of a storey at most. */
    private static final int MOST_TIERS = 31;
    /** The most stairwells one building has, its own or those of towers on it. */
    private static final int MOST_SHAFTS = 4;
    /** Through how many other parts at most people walk to one that has no wall on the street. */
    private static final int MOST_BETWEEN = 3;

    private final CityBuilding b;
    private final Thread owner = Thread.currentThread();
    final int x0, z0, wide, deep;
    /** Squared distance to the nearest wall as far as it matters, and whether a column is inside the outline. */
    private final double[] wall;
    private final boolean[] in;
    private final CitySource.Features around;
    private final List<CityHome.Lot> lots;
    private final boolean plain;
    private byte[][] tiers;
    private int[] tier, heights;
    /** The columns another building has on the ground floor: of those inside the outline, and then of all. */
    private BitSet lost = new BitSet();
    @Nullable private BitSet others;
    private List<CityBuilding> over;
    @Nullable private Shaft spot;
    private boolean placed;
    @Nullable private Stairs stairs;
    @Nullable private List<Premises.Way> ways;
    private boolean[] reach;
    /** The front door, and how many other parts lie between it and the street, or how far that was looked for in vain. */
    @Nullable private CityHome.Front entry;
    private int looked = -1;

    private CityIndoors(CityBuilding building) {
        b = building;
        x0 = (int) Math.floor(b.minX) - 2;
        z0 = (int) Math.floor(b.minZ) - 2;
        wide = (int) Math.floor(b.maxX) + 3 - x0;
        deep = (int) Math.floor(b.maxZ) + 3 - z0;
        around = b.nearby(CityHome.STREET);
        lots = new ArrayList<>(around.buildings().size());
        // A surveyed tower stands there in its parts, and not as the outline it is mapped with.
        for (CitySource.Building other : around.buildings()) {
            List<CitySource.Building> parts = other.base() != 0 || other.height() < CityMassing.MIN_HEIGHT ? List.of() : b.terrain().parts(other);
            for (CitySource.Building part : parts.isEmpty() ? List.of(other) : parts) lots.add(new CityHome.Lot(part));
        }
        for (CitySource.Building part : b.siblings()) lots.add(new CityHome.Lot(part));
        plain = wide > LONGEST || deep > LONGEST;
        wall = new double[plain ? 0 : wide * deep];
        in = new boolean[wall.length];
        if (!plain) trace();
    }

    /** One for as long as somebody has it. It is worked out bit by bit, so each thread has its own; they are the same. */
    static CityIndoors of(CityBuilding building) {
        CityIndoors found = building.indoors();
        if (found == null || found.owner != Thread.currentThread()) building.keep(found = new CityIndoors(building));
        return found;
    }

    // Storeys -------------------------------------------------------------------------------------------------------------------------------

    /**
     * The storeys between the lowest floor and the lid over the rooms, each with its floor. All are four blocks high but the last, which has what is
     * left, up to seven. In a low building that would be half of it, so there it can also be one of two clear blocks, as in homes.
     */
    static int[] storeys(int room) {
        int count = Math.max(1, room == 7 || room == 11 ? room / CityHome.STOREY + 1 : room / CityHome.STOREY);
        int[] heights = new int[count];
        Arrays.fill(heights, CityHome.STOREY);
        heights[count - 1] = room - (count - 1) * CityHome.STOREY;
        return heights;
    }

    private int[] heights() {
        if (heights != null) return heights;
        int room = b.room();
        // Only for its front door, see CityWorship. What hangs over that has none of the ground.
        if (b.holy != null) return heights = new int[]{Math.min(room, CityHome.STOREY)};
        if (over().isEmpty()) return heights = hall() ? new int[]{room} : storeys(room);
        // No low storey at the top under a tower: its stairs climb from a full one.
        int[] full = room < 2 * CityHome.STOREY ? new int[]{room} : storeys(room);
        if (full.length > 1 && full[full.length - 1] < CityHome.STOREY) {
            full = Arrays.copyOf(full, full.length - 1);
            full[full.length - 1] = room - (full.length - 1) * CityHome.STOREY;
        }
        return heights = full;
    }

    /** Whether it is one high room: a church, a warehouse, a supermarket, a theatre or the gym of a school. */
    private boolean hall() {
        if (b.base != b.ground || b.room() > HIGHEST_HALL && !b.nave) return false;
        return b.nave || b.use == CityUse.WORSHIP || b.use == CityUse.INDUSTRIAL || b.kind == CityKind.STAGE || gym() || b.facade != null && b.facade.kind() == CityFront.Kind.HALL;
    }

    /** One in four of the lower buildings of a school that are as large as a gym. The map does not tell them apart. */
    private boolean gym() { return b.use == CityUse.EDUCATION && b.area() > 220 && b.area() < 1600 && b.room() >= 5 && b.room() <= 12 && (b.id >>> 3 & 3) == 0; }

    // The space in it -----------------------------------------------------------------------------------------------------------------------

    /** The same sums as {@link CityBuilding#column}, wall by wall and not block by block, which is what makes a large building cheap. */
    private void trace() {
        double far = b.steps() || b.balconies() ? 4.3 : 1.06;
        Arrays.fill(wall, Double.MAX_VALUE);
        boolean[] flip = new boolean[(wide + 1) * deep];
        for (double[] ring : b.rings) for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            double px = ring[j], pz = ring[j + 1], dx = ring[i] - px, dz = ring[i + 1] - pz, len2 = dx * dx + dz * dz;
            int low = Math.max(0, (int) Math.floor(Math.min(pz, ring[i + 1])) - 1 - z0), high = Math.min(deep - 1, (int) Math.ceil(Math.max(pz, ring[i + 1])) + 1 - z0);
            for (int k = low; k <= high; k++) {
                double z = z0 + k + .5;
                if (pz > z == ring[i + 1] > z) continue;
                double cross = px + (z - pz) * dx / dz;
                int first = Math.clamp((int) Math.floor(cross - x0) - 1, 0, wide);
                while (first < wide && x0 + first + .5 < cross) first++;
                // Everything west of the crossing.
                flip[k * (wide + 1) + first] ^= true;
            }
            if (len2 == 0) continue;
            int z1 = Math.max(0, (int) Math.floor(Math.min(pz, ring[i + 1]) - far) - z0), z2 = Math.min(deep - 1, (int) Math.ceil(Math.max(pz, ring[i + 1]) + far) - z0);
            for (int k = z1; k <= z2; k++) {
                double z = z0 + k + .5;
                // Only the stretch of the wall beside this row matters.
                double t1 = 0, t2 = 1;
                if (Math.abs(dz) > 1e-9) {
                    double a = (z - far - pz) / dz, c = (z + far - pz) / dz;
                    t1 = Math.clamp(Math.min(a, c), 0, 1);
                    t2 = Math.clamp(Math.max(a, c), 0, 1);
                }
                double e = px + t1 * dx, w = px + t2 * dx;
                int x1 = Math.max(0, (int) Math.floor(Math.min(e, w) - far) - x0), x2 = Math.min(wide - 1, (int) Math.ceil(Math.max(e, w) + far) - x0);
                for (int c = x1; c <= x2; c++) {
                    double x = x0 + c + .5, t = Math.clamp(((x - px) * dx + (z - pz) * dz) / len2, 0, 1), rx = x - (px + t * dx), rz = z - (pz + t * dz), d = rx * rx + rz * rz;
                    if (d < wall[k * wide + c]) wall[k * wide + c] = d;
                }
            }
        }
        for (int z = 0; z < deep; z++) {
            boolean inside = false;
            for (int x = wide; x > 0; x--) {
                inside ^= flip[z * (wide + 1) + x];
                in[z * wide + x - 1] = inside;
            }
        }
    }

    /** The space on each storey, less what another building has of it. Null if the building stays as it is. */
    @Nullable private byte[][] tiers() {
        if (tiers != null || plain) return tiers;
        int[] heights = heights();
        int bottom = b.bottom(), top = b.top;
        // What others have of this one: who, which columns, and how high they reach there.
        List<CityBuilding> winners = new ArrayList<>();
        List<int[]> places = new ArrayList<>(), roofs = new ArrayList<>();
        for (int k = 0; k < lots.size() && winners.size() < 60; k++) {
            CityBuilding other = overlapping(k);
            boolean[] stands = new boolean[in.length];
            if (other == null || other.bottom() < bottom || other.top <= bottom || other.bottom() >= top - 1 && !founded(other) || !lots.get(k).stand(x0, z0, wide, deep, stands)) continue;
            int count = 0;
            int[] taken = new int[in.length], high = new int[in.length];
            for (int i = 0; i < in.length; i++) if (stands[i] && in[i]) {
                double x = x0 + i % wide + .5, z = z0 + i / wide + .5;
                CityBuilding.Slice theirs = other.column(x, z, 1), own = theirs == null || theirs.bottom() > bottom ? null : b.column(x, z, 1);
                if (theirs == null || own != null && CityBuilding.Slice.ORDER.compare(own, theirs) < 0) continue;
                taken[count] = i;
                high[count++] = theirs.roof();
            }
            if (count == 0) continue;
            winners.add(other);
            places.add(Arrays.copyOf(taken, count));
            roofs.add(Arrays.copyOf(high, count));
        }
        // Slanted walls are two blocks thick in places. The inner one is room, as in homes, or a narrow neck would cut a building in two.
        boolean[] thick = new boolean[in.length];
        for (int i = wide; i < in.length - wide; i++) thick[i] = in[i] && wall[i] < 1.05 * 1.05 && in[i - 1] && in[i + 1] && in[i - wide] && in[i + wide];
        boolean steep = false;
        for (int z = 2; z < deep; z += 6) for (int x = 2; x < wide; x += 6) if (in[z * wide + x]) {
            if (b.terrain().cleared(x0 + x, z0 + z, top)) return null;
            steep |= b.terrain().land(x0 + x, z0 + z) > b.top - b.rise - 4;
        }
        List<byte[]> found = new ArrayList<>();
        List<Object> keys = new ArrayList<>();
        int[] which = new int[heights.length];
        for (int f = 0, y = bottom; f < heights.length; y += heights[f++]) {
            double margin = Math.max(b.margin(y, y + heights[f] - 1), 1.05);
            BitSet there = new BitSet();
            for (int w = 0; w < winners.size(); w++) if ((winners.get(w).bottom() < y + heights[f] || founded(winners.get(w))) && winners.get(w).top >= y) {
                int[] at = places.get(w), high = roofs.get(w);
                for (int c = 0; c < at.length; c++) if (high[c] >= y) there.set(at[c]);
            }
            if (f == 0) lost = there;
            // The ground floor is one of its own, as its windows may differ.
            Object key = List.of(f == 0, margin, there);
            int k = keys.indexOf(key);
            if (k < 0 && keys.size() >= MOST_TIERS) {
                // An int has a bit for each of the others. Any more stay without rooms.
                k = MOST_TIERS;
                if (found.size() == k) found.add(new byte[in.length]);
            } else if (k < 0) {
                k = keys.size();
                keys.add(key);
                byte[] cells = new byte[in.length];
                for (int i = 0; i < cells.length; i++) if (in[i] && !there.get(i)) {
                    if (steep && b.top - b.rise < b.terrain().land(x0 + i % wide, z0 + i / wide)) continue;
                    double d = Math.sqrt(wall[i]);
                    cells[i] = d >= margin || margin < 1.06 && thick[i] ? ROOM : d < 1.05 ? WALL : 0;
                }
                found.add(cells);
            }
            which[f] = k;
        }
        tier = which;
        return tiers = found.toArray(new byte[0][]);
    }

    /** Whether a building that starts higher up a slope has a foundation down to the ground, right through what it stands over. */
    private static boolean founded(CityBuilding other) { return other.base == other.ground; }

    /** Where other buildings stand, and no door of this one can. */
    private BitSet others() {
        if (others != null) return others;
        BitSet found = (BitSet) lost.clone();
        boolean[] stands = new boolean[in.length];
        for (CityHome.Lot lot : lots) if (lot.building.base() < 3 && lot.reaches(x0, z0, wide, deep)) lot.stand(x0, z0, wide, deep, stands);
        for (int i = 0; i < in.length; i++) if (stands[i] && !in[i]) found.set(i);
        return others = found;
    }

    /** A part of the same block on the same level, or one block higher, that a door could lead to. */
    @Nullable private CityBuilding neighbor(int k) {
        CityBuilding part = lots.get(k).reaches(x0, z0, wide, deep) ? b.terrain().building(lots.get(k).building, b.seed) : null;
        return part == null || !part.entered || part.holy != null || part.base != part.ground || part.bottom() != b.bottom() && part.bottom() != b.bottom() + 1 ? null : part;
    }

    /**
     * Where somebody who comes out of a door of another part gets to a room of this one that can be walked to from outside, or -1. The walls between
     * are opened, but only where that leads nowhere else.
     */
    private int landing(CityIndoors from, int x, int z, Side out) {
        boolean[] seen = reach();
        if (seen == null) return -1;
        for (int k = 0; k < 4; k++, x += out.dx, z += out.dz) {
            if (!inBox(x, z)) return -1;
            int i = index(x, z);
            if (tiers[0][i] == ROOM) return seen[i] ? i : -1;
            if (tiers[0][i] != WALL || !closed(from, x + out.dz, z + out.dx) || !closed(from, x - out.dz, z - out.dx)) return -1;
        }
        return -1;
    }

    private boolean closed(CityIndoors from, int x, int z) { return inBox(x, z) && in[index(x, z)] || from.inBox(x, z) && from.in[from.index(x, z)]; }

    /** The building of a lot nearby if it stands on some of the same ground, or null. */
    @Nullable private CityBuilding overlapping(int k) {
        CityHome.Lot lot = lots.get(k);
        return lot.reaches(x0 + 2, z0 + 2, wide - 4, deep - 4) ? b.terrain().building(lot.building, b.seed) : null;
    }

    /** A bit for each tier where a column is glass. Only the walls next to a room are looked at. */
    private int[] glass(byte[][] walls) {
        int[] glass = new int[in.length];
        byte[][] tiers = walls;
        int[] seen = new int[tiers.length];
        Arrays.fill(seen, -1);
        for (int f = 0, y = b.bottom(); f < heights.length; y += heights[f++]) {
            int k = tier[f];
            if (seen[k] >= 0) continue;
            seen[k] = f;
            byte[] cells = tiers[k];
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] == ROOM || !in[i] || !(room(cells, i - 1) || room(cells, i + 1) || room(cells, i - wide) || room(cells, i + wide))) continue;
                CityBuilding.Slice s = b.column(x0 + i % wide + .5, z0 + i / wide + .5, 1);
                if (s == null) continue;
                cells[i] = WALL;
                if (s.shell(y + 2).is(b.glazing())) glass[i] |= 1 << k;
            }
        }
        return glass;
    }

    private static boolean room(byte[] cells, int i) { return i >= 0 && i < cells.length && cells[i] == ROOM; }

    // Stairs --------------------------------------------------------------------------------------------------------------------------------

    private Premises.Frame frame() { return new Premises.Frame(b.ax, b.az, b.mid, b.across, b.reach, b.depth); }

    /** The parts of the building that stand on this one and have rooms. */
    private List<CityBuilding> over() {
        if (over != null) return over;
        // No stairs lead up from the one high room of a church.
        if (b.holy != null) return over = List.of();
        List<CityBuilding> found = new ArrayList<>();
        for (int k = 0; k < lots.size(); k++) {
            CityBuilding part = lots.get(k).building.base() < 3 ? null : overlapping(k);
            if (part != null && part.entered && part.holy == null && part.base > b.bottom() + 3 && part.base <= b.top + 1) found.add(part);
        }
        // The largest first, as there may be more of them than stairs have room.
        found.sort((a, c) -> a.area() != c.area() ? Double.compare(c.area(), a.area()) : Long.compare(a.id, c.id));
        return over = List.copyOf(found.subList(0, Math.min(found.size(), MOST_SHAFTS)));
    }

    /** Where its stairs are: under those of what stands on it, or in a place of its own. Null if it has none. */
    @Nullable private Shaft spot() {
        if (placed) return spot;
        byte[][] rooms = tiers();
        if (rooms != null) {
            for (CityBuilding part : over()) {
                Shaft above = of(part).spot();
                if (spot == null && above != null && last(part) == heights.length - 1 && carries(part, above) && (b.base != b.ground || joined(0, List.of(above)) > 0)) spot = above;
            }
            // A slim tower that steps back may have no room for stairs at the very top. Then they end below.
            for (int f = heights.length - 1; f >= 0 && spot == null && (f > 0 || b.base != b.ground); f--)
                if (f == heights.length - 1 || tier[f] != tier[f + 1]) spot = Premises.place(rooms[tier[f]], rooms[0], x0, z0, wide, deep, frame(), doors(), b.base == b.ground && b.door().out() != null);
        }
        placed = true;
        return spot;
    }

    /** How many storeys a stairwell leads to. */
    private int carried(Shaft stairs) {
        int f = 0;
        while (f < heights.length && Premises.fits(tiers[tier[f]], x0, z0, wide, deep, stairs)) f++;
        return f;
    }

    /** The blocks inside and before all doors nearby, as x and z in turn, which stairs have to stay away from. */
    private int[] doors() {
        List<Integer> found = new ArrayList<>();
        for (int k = -1; k < lots.size(); k++) {
            CityBuilding part = k < 0 ? b : overlapping(k);
            if (part == null || !part.entered || part.base != part.ground || Math.abs(part.base - b.base) > 1 && b.base == b.ground || part.door().out() == null) continue;
            CityIndoors other = of(part);
            int inner = other.inner(part.door());
            if (inner >= 0) found.addAll(List.of(other.x0 + inner % other.wide, other.z0 + inner / other.wide));
            found.addAll(List.of(part.door().outX(), part.door().outZ()));
        }
        return found.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The storey from which stairs lead up to a part that starts higher up, and how far they climb. */
    private int last(CityBuilding part) { return Math.min((part.base - b.bottom()) / CityHome.STOREY - 1, heights().length - 1); }
    private int rise(CityBuilding part) { return part.base - (b.bottom() + CityHome.STOREY * last(part)); }
    private boolean rises(CityBuilding part) { return last(part) >= 0 && rise(part) >= Shaft.LOW && rise(part) <= Shaft.HIGH; }
    private boolean carries(CityBuilding part, Shaft stairs) {
        for (int f = 0; f <= last(part); f++) if (!Premises.fits(tiers[tier[f]], x0, z0, wide, deep, stairs)) return false;
        return rises(part) && covered(part, stairs);
    }

    /**
     * Whether this building has a block wherever stairs up to another part need a step. Behind the wall round a flat roof it ends a block lower than
     * its top, and a part that starts one block over that would leave a gap in the last flight.
     */
    private boolean covered(CityBuilding part, Shaft stairs) {
        int rise = rise(part), from = part.base - rise;
        for (int k = 0; k < Shaft.CELLS; k++) {
            CityBuilding.Slice s = b.column(stairs.cellX(k) + .5, stairs.cellZ(k) + .5, 1);
            if (s == null) return false;
            for (int height = Math.max(1, s.roof() + 1 - from); height < rise; height++) if (stairs.steps(k, height, rise)) return false;
        }
        return true;
    }

    /** The part of the building this one stands on, if one can walk up from it, or null. */
    @Nullable private CityBuilding under() {
        if (spot() == null) return null;
        CityBuilding best = null;
        for (int k = 0; k < lots.size(); k++) {
            CityBuilding part = overlapping(k);
            // The one it stands on, not one further down.
            if (part == null || !part.entered || part.holy != null || part.base >= b.base || part.top < b.base - 1 || best != null && part.base <= best.base) continue;
            CityIndoors below = of(part);
            if (below.reached() && below.stairs().parts().contains(b.id)) best = part;
        }
        return best;
    }

    /** Whether one can walk in from the street, or up from below. */
    private boolean reached() { return b.base == b.ground ? b.door().out() != null : under() != null; }

    /**
     * The stairwells a part has, its own first.
     *
     * @param tops   for each the height it goes up to, where another part goes on, or 0
     * @param parts  the parts they lead on to
     * @param floors how many storeys they lead to
     */
    private record Stairs(List<Shaft> shafts, List<Integer> tops, Set<Long> parts, int floors) { }

    /**
     * The one list of stairs that both this part and those on top of it go by. If it has none to a part, that one has no hole in its floor and no
     * rooms either.
     */
    private Stairs stairs() {
        if (stairs != null) return stairs;
        List<Shaft> shafts = new ArrayList<>();
        List<Integer> tops = new ArrayList<>();
        Set<Long> parts = new HashSet<>();
        int floors = 1, got = 0;
        boolean grounded = b.base == b.ground;
        if (tiers() != null && (!grounded || reach() != null)) {
            Shaft own = spot();
            if (own != null && carried(own) > 0 && (got = joined(0, List.of(own))) >= 0 && (!grounded || got > 0)) {
                floors = carried(own);
                shafts.add(own);
                tops.add(0);
            }
            boolean owned = !shafts.isEmpty();
            for (CityBuilding part : over()) {
                CityIndoors upper = of(part);
                Shaft above = upper.spot();
                if (above == null || part.room() < 3 || upper.carried(above) == 0 || !carries(part, above) || owned && last(part) >= floors) continue;
                int top = part.base - b.bottom(), k = shafts.indexOf(above);
                if (k >= 0) {
                    // It goes on where these stairs end, or they would no longer lead to the storeys over that.
                    if (tops.get(k) != 0 && tops.get(k) != top || k == 0 && owned && last(part) != floors - 1) continue;
                    tops.set(k, top);
                } else {
                    if (shafts.size() == MOST_SHAFTS || !shafts.stream().allMatch(above::apart)) continue;
                    List<Shaft> more = new ArrayList<>(shafts);
                    List<Integer> higher = new ArrayList<>(tops);
                    more.add(above);
                    higher.add(top);
                    int found = joined(more, higher, Math.max(floors, last(part) + 1));
                    // No door to another part may be lost to them either.
                    if (found < got || grounded && found < 1) continue;
                    got = found;
                    shafts = more;
                    tops = higher;
                }
                floors = Math.max(floors, last(part) + 1);
                parts.add(part.id);
            }
        }
        return stairs = new Stairs(List.copyOf(shafts), List.copyOf(tops), parts, floors);
    }

    /** How many doors of the ground floor one can walk to on all storeys with these stairs, or -1 if one of them is cut off on some storey. */
    private int joined(List<Shaft> shafts, List<Integer> tops, int floors) {
        int got = 0;
        Set<Object> known = new HashSet<>();
        for (int f = 0; f < floors; f++) {
            List<Shaft> here = new ArrayList<>();
            for (int k = 0; k < shafts.size(); k++) if (tops.get(k) == 0 || tops.get(k) / CityHome.STOREY - 1 >= f) here.add(shafts.get(k));
            if (here.isEmpty() || !known.add(List.of(f == 0, tier[f], here))) continue;
            int found = joined(f, here);
            if (found < 0) return -1;
            if (f == 0) got = found;
        }
        return got;
    }

    private int joined(int floor, List<Shaft> shafts) {
        int[] doors = floor > 0 || b.base != b.ground ? new int[0] : ways().stream().mapToInt(way -> index(way.x(), way.z())).toArray();
        return Premises.joined(tiers[tier[floor]], x0, z0, wide, deep, shafts, doors.length == 0 ? -1 : doors[0], doors);
    }

    /** The blocks inside the front door and before the doors to other parts, which have no wall on the street. Empty if nobody gets in from there. */
    private List<Premises.Way> ways() {
        if (ways != null) return ways;
        List<Premises.Way> found = new ArrayList<>();
        if (b.base == b.ground && reach() != null) {
            HomePlan door = b.door();
            int inner = inner(door);
            found.add(new Premises.Way(x0 + inner % wide, z0 + inner / wide, door.out(), 0, false));
            for (int k = 0; k < lots.size(); k++) {
                CityBuilding part = neighbor(k);
                if (part == null || !part.front().inner()) continue;
                Side out = part.door().out();
                int from = index(part.door().outX(), part.door().outZ()), at = landing(of(part), part.door().outX(), part.door().outZ(), out);
                if (at < 0) continue;
                int through = Math.abs(at % wide - from % wide) + Math.abs(at / wide - from / wide);
                found.add(new Premises.Way(x0 + at % wide, z0 + at / wide, out, through, part.bottom() > b.bottom()));
            }
        }
        return ways = List.copyOf(found);
    }

    // The whole -----------------------------------------------------------------------------------------------------------------------------

    /** What to plan, or null for a building nobody can get into. */
    @Nullable Premises premises() {
        if (plain || b.room() < 3) return null;
        CityBuilding under = b.base == b.ground ? null : under();
        HomePlan door = b.base == b.ground ? b.door() : null;
        if (under == null && (door == null || door.out() == null) || tiers() == null) return null;
        if (door != null && reach() == null) return null;
        Stairs stairs = stairs();
        List<Shaft> shafts = stairs.shafts();
        int[] all = Arrays.copyOf(heights(), stairs.floors());
        // With no way up, what is over the ground floor is no storey. In a shed it can be one room.
        if (shafts.isEmpty() && b.room() < 8) all[0] = b.room();
        // What stands before the rooms is a wall as well for the planner.
        byte[][] walls = new byte[tiers.length][];
        for (int k = 0; k < walls.length; k++) walls[k] = tiers[k].clone();
        int[] glass = glass(walls);
        return new Premises(x0, z0, wide, deep, CityBuilding.mix(b.id ^ b.seed ^ (long) b.base << 40 ^ 0x496e646f6f7273L), walls, Arrays.copyOf(tier, all.length), glass, all, uses(all.length),
                frame(), shafts, stairs.tops().stream().mapToInt(Integer::intValue).toArray(), under == null ? 0 : of(under).rise(b), ways(),
                all.length > 5 || under != null);
    }

    /** The room block inside a front door, or -1. */
    private int inner(HomePlan door) {
        int x = door.outX(), z = door.outZ();
        if (tiers() == null) return -1;
        for (int k = 0; k < 8; k++, x -= door.out().dx, z -= door.out().dz) if (inBox(x, z) && tiers[0][index(x, z)] == ROOM) return index(x, z);
        return -1;
    }

    /** Where one can walk to from the front door on the ground floor, or null if there is none. */
    @Nullable private boolean[] reach() {
        if (reach != null) return reach;
        if (b.base != b.ground || b.door().out() == null || tiers() == null) return null;
        int from = inner(b.door());
        if (from < 0) return null;
        boolean[] seen = new boolean[in.length];
        flood(tiers[0], from, seen);
        return reach = seen;
    }

    private boolean inBox(int x, int z) { return x >= x0 && z >= z0 && x < x0 + wide && z < z0 + deep; }
    private int index(int x, int z) { return (z - z0) * wide + x - x0; }

    private void flood(byte[] cells, int from, boolean[] seen) {
        int[] queue = new int[cells.length];
        int count = 0;
        queue[count++] = from;
        seen[from] = true;
        for (int head = 0; head < count; head++) for (int s : new int[]{-wide, 1, wide, -1}) {
            int next = queue[head] + s;
            if (next < 0 || next >= cells.length || seen[next] || cells[next] != ROOM) continue;
            seen[next] = true;
            queue[count++] = next;
        }
    }

    /** What each storey is for, by what the map says of the building, or of those round it if it says nothing. */
    private Use[] uses(int floors) {
        Use[] uses = new Use[floors];
        boolean grounded = b.base == b.ground;
        // By how high up it all goes and how much ground it covers, so that a low piece on top of a tower is no shop.
        int high = floors + Math.max(0, b.base - b.ground) / CityHome.STOREY;
        double area = b.whole().area();
        boolean low = high <= 3;
        // Tenants have the lowest storeys, and a building that is all theirs every one.
        Use over = b.use == CityUse.UNKNOWN || b.use == CityUse.RETAIL || b.use == CityUse.FOOD || b.use == CityUse.HEALTH || b.use == CityUse.CULTURE ? null : Use.OFFICES;
        if (over == null) over = businesslike() ? Use.OFFICES : Use.FLATS;
        // A gallery or a library can lie below flats. One that covers a block has as many storeys as it is large, but one point makes no tower a museum.
        int more = (int) Math.min(area / 1000, 20);
        Use upper = switch (b.use) {
            case HOME -> Use.FLATS;
            case LODGING -> Use.ROOMS;
            case EDUCATION -> Use.CLASSROOMS;
            case HEALTH -> b.kind != CityKind.SURGERY ? Use.WARDS : low ? Use.SURGERY : over;
            case CIVIC -> b.kind == CityKind.LIBRARY && high <= 5 + more ? Use.LIBRARY : Use.OFFICES;
            case CULTURE -> b.kind == CityKind.MUSEUM ? high <= 4 + more ? Use.MUSEUM : over : Use.COMMON;
            case WORSHIP -> Use.COMMON;
            case INDUSTRIAL -> Use.STORE;
            case RETAIL -> low && (area > 800 || spreads(shop())) ? shop() : over;
            case FOOD -> high <= 2 && food() != Use.BAKERY ? food() : over;
            default -> over;
        };
        Arrays.fill(uses, upper);
        if (!grounded) return uses;
        boolean window = b.facade != null && b.facade.shop();
        uses[0] = switch (b.use) {
            case RETAIL -> shop();
            case FOOD -> food();
            case WORSHIP -> Use.CHURCH;
            case HEALTH -> b.kind == CityKind.SURGERY ? Use.SURGERY : floors > 1 ? Use.LOBBY : (b.id & 1) == 0 ? Use.SURGERY : Use.WARDS;
            case EDUCATION -> gym() && floors == 1 ? Use.GYM : floors > 1 && (b.id & 3) == 1 ? Use.COMMON : upper;
            case LODGING -> floors > 1 ? Use.LOBBY : upper;
            case CULTURE -> b.kind == CityKind.STAGE ? Use.STAGE : b.kind == CityKind.MUSEUM ? Use.MUSEUM : upper;
            default -> b.kind == CityKind.LIBRARY ? Use.LIBRARY : window ? (b.id & 1) == 0 ? shop() : food() : upper == Use.OFFICES && floors > 1 ? Use.LOBBY : upper;
        };
        // Doctors see people below the wards.
        if (upper == Use.WARDS && floors > 2) uses[1] = Use.SURGERY;
        if (floors == 1 && uses[0] == Use.FLATS && b.area() < 60) uses[0] = Use.COMMON;
        return uses;
    }

    /** Whether a shop has its goods on more than one storey. */
    private static boolean spreads(Use shop) { return shop == Use.SHOP || shop == Use.CLOTHES || shop == Use.BOOKS || shop == Use.HARDWARE; }

    /** What a shop sells. Where the map has no point for it that is a guess, by how common each kind is on the map. */
    private Use shop() {
        return switch (b.kind) {
            case CLOTHES -> Use.CLOTHES;
            case GROCER -> Use.GROCER;
            case SALON -> Use.SALON;
            case BANK -> Use.BANK;
            case CHEMIST -> Use.CHEMIST;
            case BOOKS -> Use.BOOKS;
            case HARDWARE -> Use.HARDWARE;
            // Sweets and cakes, and paintings.
            case BAKERY -> Use.BAKERY;
            case MUSEUM -> Use.MUSEUM;
            case NONE -> {
                int roll = roll();
                if (b.area() > 900) yield roll < 45 ? Use.GROCER : roll < 65 ? Use.HARDWARE : roll < 85 ? Use.CLOTHES : Use.SHOP;
                yield roll < 24 ? Use.CLOTHES : roll < 44 ? Use.GROCER : roll < 62 ? Use.SALON : roll < 69 ? Use.BANK : roll < 75 ? Use.CHEMIST : roll < 79 ? Use.BOOKS : roll < 81 ? Use.HARDWARE : Use.SHOP;
            }
            default -> Use.SHOP;
        };
    }

    /** What people eat or drink there, guessed in the same way. */
    private Use food() {
        return switch (b.kind) {
            case FAST_FOOD -> Use.FAST_FOOD;
            case CAFE -> Use.CAFE;
            case BAR -> Use.BAR;
            case BAKERY -> Use.BAKERY;
            case NONE -> {
                int roll = roll();
                yield roll < 45 ? Use.RESTAURANT : roll < 60 ? Use.FAST_FOOD : roll < 77 ? Use.CAFE : roll < 96 ? Use.BAR : Use.BAKERY;
            }
            default -> Use.RESTAURANT;
        };
    }

    /** From 0 to 99, one number for each building. */
    private int roll() { return (int) Math.floorMod(CityBuilding.mix(b.id ^ 0x6b696e64L), 100L); }

    /** Whether a building the map says nothing of stands among offices rather than homes. */
    private boolean businesslike() {
        int offices = 0, homes = 0;
        // As mapped: a tower counts once, however many parts it stands in.
        for (CitySource.Building other : around.buildings()) switch (other.use()) {
            case OFFICE, CIVIC -> offices += 2;
            case HOME -> homes += 2;
            case LODGING -> homes++;
            case RETAIL, FOOD, HEALTH, CULTURE -> offices++;
            default -> { }
        }
        return offices == homes ? (CityBuilding.mix(b.whole().id) & 1) == 0 : offices > homes;
    }

    // The front door ------------------------------------------------------------------------------------------------------------------------

    /**
     * The front door and what leads to it. It is looked for in the wall that faces the street, from its middle out, and then in the others from the
     * longest on. The rules are those of a home, so it can have steps up or down as well. A tower often is mapped in slices, some of them with others
     * all round. Those have a door to one of the others.
     */
    CityHome.Front front() {
        if (plain || b.base != b.ground || tiers() == null) return CityHome.Front.NONE;
        CityHome.Front found = within(MOST_BETWEEN);
        return found == null ? CityHome.Front.NONE : found;
    }

    /** The front door if no more than so many other parts lie between it and the street, or null. It never asks a part for more than one less, so it ends. */
    @Nullable private CityHome.Front within(int parts) {
        while (entry == null && looked < parts) {
            CityHome.Front found = null;
            if (looked < 0) found = plain || tiers() == null || !spacious() ? null : search(footing(), List.of());
            else {
                List<CityIndoors> hosts = plain || tiers() == null || !spacious() ? List.of() : hosts(looked);
                if (!hosts.isEmpty()) found = search(null, hosts);
            }
            looked++;
            entry = found;
        }
        return entry != null && looked <= parts ? entry : null;
    }

    /** Whether the ground floor has any room. What other buildings cover may leave none. */
    private boolean spacious() {
        for (byte cell : tiers[0]) if (cell == ROOM) return true;
        return false;
    }

    CityHome.Footing footing() {
        CityHome.Footing ground = new CityHome.Footing(b);
        for (CityHome.Lot other : lots) {
            if (other.building.base() < 3) ground.shut(other);
            else if (ground.reached(other)) ground.over(other, other.bottom(b.terrain()));
        }
        for (int i = 0; i < in.length; i++) if (in[i]) ground.shut(x0 + i % wide, z0 + i / wide);
        return ground;
    }

    /** The lowest storey, column by column, as {@link #ROOM} and {@link #WALL}, or null if there is none. */
    @Nullable byte[] floorplan() { return plain || b.base != b.ground || tiers() == null ? null : tiers[0]; }

    /** A front door in one wall, given by the point of the outline that ends it, or null. */
    @Nullable CityHome.Front gate(CityHome.Footing ground, int wall) {
        double[] ring = b.rings.getFirst();
        int j = (wall + ring.length - 2) % ring.length;
        return front(ground, List.of(), wall, (ring[wall] + ring[j]) / 2, (ring[wall + 1] + ring[j + 1]) / 2);
    }

    /** The block inside a front door, as an index of {@link #floorplan}, or -1. */
    int within(HomePlan door) { return inner(door); }

    /** The wall that looks at the street, or -1. */
    int street() { return CityHome.street(b.rings.getFirst(), around, lots).wall(); }

    @Nullable private CityHome.Front search(@Nullable CityHome.Footing ground, List<CityIndoors> hosts) {
        double[] ring = b.rings.getFirst();
        int street = CityHome.street(ring, around, lots).wall();
        List<Integer> walls = new ArrayList<>();
        for (int i = 0; i < ring.length; i += 2) if (i != street && length(ring, i) >= 2) walls.add(i);
        walls.sort((a, c) -> length(ring, a) == length(ring, c) ? a - c : Double.compare(length(ring, c), length(ring, a)));
        if (street >= 0) walls.addFirst(street);
        for (int w = 0; w < Math.min(walls.size(), 12); w++) {
            int i = walls.get(w), j = (i + ring.length - 2) % ring.length;
            double long_ = length(ring, i), dx = (ring[i] - ring[j]) / long_, dz = (ring[i + 1] - ring[j + 1]) / long_;
            for (int k = 0; k <= 4 && (k == 0 || (k + 1) / 2 * WINDOW * 1.6 < long_ / 2); k++) {
                double off = (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * WINDOW * 1.6;
                CityHome.Front found = front(ground, hosts, i, (ring[i] + ring[j]) / 2 + dx * off, (ring[i + 1] + ring[j + 1]) / 2 + dz * off);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static double length(double[] ring, int i) {
        int j = (i + ring.length - 2) % ring.length;
        return Math.hypot(ring[i] - ring[j], ring[i + 1] - ring[j + 1]);
    }

    /** The parts of the building that a door could lead into, with no more than so many others between them and the street. */
    private List<CityIndoors> hosts(int between) {
        List<CityIndoors> found = new ArrayList<>();
        for (int k = 0; k < lots.size(); k++) {
            CityBuilding part = lots.get(k).reaches(x0, z0, wide, deep) ? b.terrain().building(lots.get(k).building, b.seed) : null;
            if (part == null || !part.entered || part.holy != null || part.base != part.ground || part.bottom() != b.bottom() && part.bottom() != b.bottom() - 1) continue;
            // Over a step up to the door a room two blocks high leaves no space for a head.
            if (part.bottom() < b.bottom() && part.room() < 4) continue;
            CityIndoors other = of(part);
            if (part.id != b.id && other.within(between) != null) found.add(other);
        }
        return found;
    }

    /**
     * A front door in the stretch of wall round a point, or null.
     *
     * @param ground what it is like outside, or null to look for a door to another part of the building
     * @param hosts  those parts
     */
    @Nullable private CityHome.Front front(@Nullable CityHome.Footing ground, List<CityIndoors> hosts, int face, double atX, double atZ) {
        int sx = Math.max(x0, (int) Math.floor(atX) - WINDOW), sz = Math.max(z0, (int) Math.floor(atZ) - WINDOW);
        int w = Math.min(x0 + wide, (int) Math.floor(atX) + WINDOW) - sx, d = Math.min(z0 + deep, (int) Math.floor(atZ) + WINDOW) - sz;
        if (w < 3 || d < 3) return null;
        var shape = new HomeShape.Builder(sx, sz, w, d).seed(CityBuilding.mix(b.id ^ b.seed ^ 0x446f6f72L)).use(HomeUse.TERRACED).floors(CityHome.STOREY);
        for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
            int wx = sx + x, wz = sz + z, i = index(wx, wz);
            if (ground != null ? others().get(i) : lost.get(i)) shape.taken(wx, wz);
            // What stands beside the door has to be there already.
            if (!in[i] || tiers[0][i] == 0) for (CityIndoors other : hosts) if (other.inBox(wx, wz) && other.tiers()[0][other.index(wx, wz)] == WALL && !opens(hosts, wx, wz)) {
                shape.taken(wx, wz);
                break;
            }
            if (tiers[0][i] == ROOM) shape.inside(wx, wz);
            else if (tiers[0][i] == WALL) {
                shape.outerWall(wx, wz);
                CityBuilding.Slice s = b.column(wx + .5, wz + .5, 1);
                if (s == null) continue;
                if (s.face() == face && !s.corner()) shape.street(wx, wz);
                for (int h = 1; h < 3; h++) if (s.shell(b.bottom() + h).is(b.glazing())) {
                    shape.window(wx, 0, wz);
                    if (h == 1) shape.pane(wx, 0, wz);
                }
            }
        }
        HomePlan door = HomePlanner.door(shape.ways(ground != null ? ground::steps : (x, z, out) -> opens(hosts, x, z, out) ? 0 : HomeShape.Ways.NONE).build());
        if (door.out() == null) return null;
        if (ground == null) return new CityHome.Front(door, CityHome.Porch.NONE, CityHome.Loft.NONE, true);
        CityHome.Porch porch = ground.porch(door.outX(), door.outZ(), door.out());
        return porch == null ? null : new CityHome.Front(door, porch, CityHome.Loft.NONE);
    }

    private boolean opens(List<CityIndoors> hosts, int x, int z, Side... sides) {
        for (CityIndoors other : hosts) for (Side out : sides.length == 0 ? Side.values() : sides) if (other.landing(this, x, z, out) >= 0) return true;
        return false;
    }
}

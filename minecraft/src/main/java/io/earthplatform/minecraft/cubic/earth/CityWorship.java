package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CityKind;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Faith;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * A place of worship as one space. The map has a small church as one outline, and a cathedral as dozens of parts, side by side and on top of each other,
 * each with its own height. Here they are one high room: walls between parts on the ground are opened, and what stands on them lifts the ceiling up into it.
 * It depends on the map and the ground alone, so it is the same whichever part or cube asks.
 */
final class CityWorship {
    /** Longer ones stay closed. */
    private static final int LONGEST = 640;
    /** Rooms of fewer columns than this get no door of their own, and no more than so many rooms do. */
    private static final int LEAST = 9, MOST_ROOMS = 6;
    /** How many walls a door is tried in. */
    private static final int MOST_TRIES = 24;
    /** No ceiling is higher than this, in blocks. */
    private static final int HIGHEST = 110;
    /** Mecca. */
    private static final double MECCA_LATITUDE = Math.toRadians(21.4225), MECCA_LONGITUDE = Math.toRadians(39.8262);

    final CityBuilding building;
    private int x0, z0, wide, deep;
    /** The room, or null if nobody gets in. */
    @Nullable final Sanctuary plan;
    /** In walls that look at the room from both sides: how high the lower of them goes, under which there is no window. */
    final byte[] inner;
    private final Map<Long, CityHome.Front> gates = new HashMap<>();

    /** A part on the ground that people can be in. */
    private record Part(CityBuilding building, CityIndoors indoors, byte[] cells) { }

    CityWorship(CityBuilding building) {
        this.building = building;
        List<Part> ground = new ArrayList<>();
        List<CityBuilding> raised = new ArrayList<>(), all = new ArrayList<>(), solid = new ArrayList<>();
        for (CitySource.Building mapped : mapped(building)) {
            CityBuilding part = mapped == building.holy ? building : building.terrain().building(mapped, building.seed);
            all.add(part);
            if (part.base != part.ground) raised.add(part);
            else if (part.entered) {
                CityIndoors indoors = CityIndoors.of(part);
                byte[] cells = indoors.floorplan();
                if (cells == null) solid.add(part); else ground.add(new Part(part, indoors, cells));
            } else solid.add(part);
        }
        frame(ground);
        if (wide > LONGEST || deep > LONGEST || wide == 0) {
            plan = null;
            inner = new byte[0];
            return;
        }
        raised.sort(Comparator.comparingInt((CityBuilding p) -> p.base).thenComparing(p -> p.top).thenComparing(p -> p.id));
        byte[] top = new byte[wide * deep], roofs = new byte[top.length], sill = new byte[top.length], walls = new byte[top.length];
        boolean[] built = new boolean[top.length], wet = new boolean[top.length], wall = new boolean[top.length], arch = new boolean[top.length], posts = new boolean[top.length];
        int highest = highest(all);
        // Where parts overlap a column is that of the highest one, as in a cube.
        CityBuilding.Slice[] slices = new CityBuilding.Slice[top.length];
        for (Part part : ground) for (int i = 0; i < part.cells.length; i++) if (part.cells[i] != 0) {
            int x = part.indoors.x0 + i % part.indoors.wide, z = part.indoors.z0 + i / part.indoors.wide, at = index(x, z);
            CityBuilding.Slice s = part.building.column(x + .5, z + .5, 1);
            if (s == null || slices[at] != null && CityBuilding.Slice.ORDER.compare(slices[at], s) <= 0) continue;
            slices[at] = s;
            wall[at] = part.cells[i] == CityIndoors.WALL;
        }
        for (CityBuilding part : solid) for (int z = Math.max(z0, (int) part.minZ - 1); z < Math.min(z0 + deep, part.maxZ + 1); z++) for (int x = Math.max(x0, (int) part.minX - 1); x < Math.min(x0 + wide, part.maxX + 1); x++) {
            CityBuilding.Slice had = slices[index(x, z)], s = had == null ? null : part.column(x + .5, z + .5, 1);
            if (s != null && CityBuilding.Slice.ORDER.compare(s, had) < 0) slices[index(x, z)] = null;
        }
        for (int at = 0; at < top.length; at++) {
            CityBuilding.Slice s = slices[at];
            if (s == null) continue;
            int x = s.x(), z = s.z();
            // Nothing of a building stands in open water, so there is a hole.
            if (building.terrain().cleared(x, z, s.roof())) { wet[at] = true; continue; }
            built[at] = true;
            int roof = s.roof(), upper = 0;
            for (CityBuilding on : raised) {
                if (on.bottom() > roof + 1) break;
                CityBuilding.Slice above = on.column(x + .5, z + .5, 1);
                if (above == null) continue;
                // A wide part that stands on this one opens up into its roof. What hangs in the room otherwise is where it ends.
                boolean opened = on.entered && Math.min(on.depth, on.reach) >= 4;
                if (opened && above.inset() >= 1.05) roof = Math.max(roof, above.roof());
                else {
                    roof = Math.min(roof, on.bottom());
                    // Its own wall closes off the room beside it all the way up, windows and all.
                    if (opened) upper = Math.max(upper, above.roof());
                }
            }
            int high = roof - building.bottom();
            roofs[at] = (byte) Math.clamp(high, 0, HIGHEST);
            walls[at] = (byte) Math.clamp(Math.max(high, upper - building.bottom()), 0, HIGHEST);
            if (!wall[at]) top[at] = (byte) Math.clamp(high < 6 ? high - 1 : high - 2, 0, highest);
        }
        for (int i = wide + 1; i < top.length - wide - 1; i++) if (wet[i]) for (int dz = -wide; dz <= wide; dz += wide) for (int dx = -1; dx <= 1; dx++) top[i + dz + dx] = 0;
        double[] axis = axis(ground);
        double[] way = towards(top, axis);
        open(top, roofs, sill, built, wall, arch, posts, way);
        // No room is higher than what stands beside it, or one would look out over that; the last block of a roof can be a slab.
        for (int i = wide; i < top.length - wide; i++) if (top[i] > 0) for (int side : new int[]{i - wide, i + 1, i + wide, i - 1}) top[i] = (byte) Math.clamp(walls[side] - 1, 0, top[i]);
        inner = sill;
        plan = gates(ground, top, arch, posts, way);
    }

    /** What the map has of the place: its parts, those of a surveyed tower, or the one outline it is. */
    private static List<CitySource.Building> mapped(CityBuilding b) {
        List<CitySource.Building> found = new ArrayList<>();
        for (CitySource.Building other : b.nearby(8).buildings()) if (other.place() != null && other.place().id() == b.id) {
            List<CitySource.Building> split = other.base() != 0 || other.height() < CityMassing.MIN_HEIGHT ? List.of() : b.terrain().parts(other);
            if (split.isEmpty()) found.add(other); else found.addAll(split);
        }
        if (found.isEmpty() && b.holy.height() >= CityMassing.MIN_HEIGHT && b.holy.base() == 0) found.addAll(b.terrain().parts(b.holy));
        if (found.isEmpty()) found.add(b.holy);
        found.sort(Comparator.comparingLong(CitySource.Building::id));
        return found;
    }

    private void frame(List<Part> ground) {
        int x1 = Integer.MIN_VALUE, z1 = x1;
        x0 = z0 = Integer.MAX_VALUE;
        for (Part p : ground) {
            x0 = Math.min(x0, p.indoors.x0); z0 = Math.min(z0, p.indoors.z0);
            x1 = Math.max(x1, p.indoors.x0 + p.indoors.wide); z1 = Math.max(z1, p.indoors.z0 + p.indoors.deep);
        }
        wide = ground.isEmpty() ? 0 : x1 - x0;
        deep = ground.isEmpty() ? 0 : z1 - z0;
    }

    private int index(int x, int z) { return (z - z0) * wide + x - x0; }

    /** How high the room may be: a little over the height that a good part of the place has, so that nobody looks up into a tower. */
    private int highest(List<CityBuilding> parts) {
        if (parts.size() == 1) return HIGHEST;
        List<CityBuilding> down = new ArrayList<>(parts);
        down.sort(Comparator.comparingInt((CityBuilding p) -> -p.top).thenComparing(p -> p.id));
        double all = 0, sum = 0;
        for (CityBuilding p : down) all += p.area();
        for (CityBuilding p : down) if ((sum += p.area()) >= .15 * all) return Math.clamp((p.top - building.bottom()) * 5L / 4, 3, HIGHEST);
        return HIGHEST;
    }

    /** Opens walls that have the place on both sides, up to under the lower ceiling. Pillars can stay in those that go the way people look. */
    private void open(byte[] top, byte[] roofs, byte[] sill, boolean[] built, boolean[] wall, boolean[] arch, boolean[] posts, double[] way) {
        byte[] rooms = top.clone();
        for (int z = 2; z < deep - 2; z++) for (int x = 2; x < wide - 2; x++) {
            int i = z * wide + x;
            if (!wall[i]) continue;
            boolean inside = true;
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) inside &= built[i + dz * wide + dx];
            if (!inside) continue;
            int low = Integer.MAX_VALUE, high = 0, roof = Integer.MAX_VALUE;
            double alongU = 0, alongV = 0;
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) {
                int next = i + dz * wide + dx;
                if (rooms[next] > 0) { low = Math.min(low, rooms[next]); high = Math.max(high, rooms[next]); roof = Math.min(roof, roofs[next]); }
                // Which way the wall goes.
                else if (wall[next]) { alongU += Math.abs(way[0] * dx + way[1] * dz); alongV += Math.abs(way[0] * dz - way[1] * dx); }
            }
            if (high == 0) continue;
            sill[i] = (byte) roof;
            boolean step = high - low >= 3;
            if (low < 3) continue;
            int open = Math.min(step ? low - 1 : low, roofs[i] - 1);
            if (open < 2) continue;
            top[i] = (byte) open;
            arch[i] = step;
            posts[i] = step && alongU > 1.5 * alongV;
        }
    }

    /** The direction most of the walls have, as a unit vector. One nearly along the compass is taken to be. */
    private double[] axis(List<Part> ground) {
        double[] bins = new double[90];
        for (Part p : ground) for (double[] ring : p.building.rings) for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            double dx = ring[i] - ring[j], dz = ring[i + 1] - ring[j + 1], length = Math.hypot(dx, dz);
            if (length >= 2) bins[Math.floorMod((int) Math.floor(Math.toDegrees(Math.atan2(dz, dx))), 90)] += length;
        }
        double most = 0, angle = Math.toDegrees(Math.atan2(building.az, building.ax));
        for (int k = 0; k < 90; k++) {
            double here = 0, mean = 0;
            for (int d = -2; d <= 2; d++) { double w = bins[Math.floorMod(k + d, 90)]; here += w; mean += w * (k + d + .5); }
            if (here > most + 1e-6) { most = here; angle = mean / here; }
        }
        double off = angle - Math.rint(angle / 90) * 90;
        if (Math.abs(off) < 2.5) return new double[]{1, 0};
        return new double[]{Math.cos(Math.toRadians(off)), Math.sin(Math.toRadians(off))};
    }

    // Which way it looks, and the doors ------------------------------------------------------------------------------------------------------

    private Faith faith() {
        return switch (building.kind) {
            case CHURCH -> Faith.CHURCH;
            case MOSQUE -> Faith.MOSQUE;
            case SYNAGOGUE -> Faith.SYNAGOGUE;
            case TEMPLE -> Faith.TEMPLE;
            default -> Faith.PLAIN;
        };
    }

    /**
     * The way people look: in a mosque towards Mecca, in a church that lies east and west to the east, and otherwise along the building, away from the
     * street. East is the true one, as some maps are turned.
     */
    private double[] towards(byte[] top, double[] axis) {
        double ax = axis[0], az = axis[1];
        int x = (int) Math.floor((building.minX + building.maxX) / 2), z = (int) Math.floor((building.minZ + building.maxZ) / 2);
        double[] unit = building.terrain().eastUnit(x, z);
        if (building.kind == CityKind.MOSQUE) {
            double longitude = building.terrain().longitude(x, z);
            if (!Double.isNaN(longitude)) {
                double a = Math.toRadians(building.terrain().latitude(x, z)), d = MECCA_LONGITUDE - Math.toRadians(longitude);
                double east = Math.sin(d) * Math.cos(MECCA_LATITUDE), south = Math.sin(a) * Math.cos(MECCA_LATITUDE) * Math.cos(d) - Math.cos(a) * Math.sin(MECCA_LATITUDE);
                // The side of the building that looks there best.
                double dx = east * unit[0] - south * unit[1], dz = east * unit[1] + south * unit[0], along = dx * ax + dz * az, across = dz * ax - dx * az;
                return Math.abs(along) >= Math.abs(across) ? new double[]{Math.copySign(1, along) * ax, Math.copySign(1, along) * az} : new double[]{-Math.copySign(1, across) * az, Math.copySign(1, across) * ax};
            }
        }
        // The longer way, without what few columns stick out.
        int[][] counts = new int[2][4 * (wide + deep)];
        int all = 0;
        for (int i = 0; i < top.length; i++) if (top[i] > 0) {
            all++;
            counts[0][2 * (wide + deep) + (int) Math.floor(ax * (i % wide) + az * (i / wide))]++;
            counts[1][2 * (wide + deep) + (int) Math.floor(ax * (i / wide) - az * (i % wide))]++;
        }
        double along = spread(counts[0], all), across = spread(counts[1], all);
        if (Math.abs(along - across) < .1 * along ? Math.abs(ax) < Math.abs(az) : across > along) { double keep = ax; ax = -az; az = keep; }
        double east = ax * unit[0] + az * unit[1];
        if (building.kind == CityKind.CHURCH && Math.abs(east) > .77) return east > 0 ? new double[]{ax, az} : new double[]{-ax, -az};
        // By the outline of the whole place, as one of its parts can lie behind another.
        int street = CityIndoors.of(building).street();
        double[] out = street < 0 ? new double[]{-ax, -az} : outward(building.rings.getFirst(), street);
        return out[0] * ax + out[1] * az > 0 ? new double[]{-ax, -az} : new double[]{ax, az};
    }

    private static int spread(int[] counts, int all) {
        int low = 0, high = counts.length - 1;
        for (int n = 0; low < high && (n += counts[low]) * 25 < all; ) low++;
        for (int n = 0; high > low && (n += counts[high]) * 25 < all; ) high--;
        return high - low + 1;
    }

    /** The way out through the wall that ends at a point of an outline. */
    private static double[] outward(double[] ring, int i) {
        int j = (i + ring.length - 2) % ring.length;
        double dx = ring[i] - ring[j], dz = ring[i + 1] - ring[j + 1], length = Math.max(1e-9, Math.hypot(dx, dz));
        return CityBuilding.clockwise(ring) ? new double[]{dz / length, -dx / length} : new double[]{-dz / length, dx / length};
    }

    /** One wall a door could be in, and how well it suits. */
    private record Spot(Part part, int wall, double worth) { }

    /** Finds a door for each room, the main one opposite of what people look at, and plans what is behind them. */
    @Nullable private Sanctuary gates(List<Part> ground, byte[] top, boolean[] arch, boolean[] posts, double[] way) {
        int[] room = new int[top.length], sizes = new int[top.length + 1];
        int rooms = rooms(top, room, sizes);
        if (rooms == 0) return null;
        double first = Double.MAX_VALUE, last = -first, sum = 0;
        int n = 0, main = 1;
        for (int k = 2; k <= rooms; k++) if (sizes[k] > sizes[main]) main = k;
        for (int i = 0; i < top.length; i++) if (room[i] == main) {
            double u = way[0] * (x0 + i % wide) + way[1] * (z0 + i / wide);
            first = Math.min(first, u); last = Math.max(last, u); n++;
            sum += way[0] * (z0 + i / wide) - way[1] * (x0 + i % wide);
        }
        double length = Math.max(1, last - first), middle = sum / n, half = Math.max(2, n / length / 2);
        List<Spot> spots = new ArrayList<>();
        for (Part p : ground) {
            double[] ring = p.building.rings.getFirst();
            int street = p.indoors.street();
            for (int i = 0; i < ring.length; i += 2) {
                int j = (i + ring.length - 2) % ring.length;
                double long_ = Math.hypot(ring[i] - ring[j], ring[i + 1] - ring[j + 1]), x = (ring[i] + ring[j]) / 2, z = (ring[i + 1] + ring[j + 1]) / 2;
                if (long_ < 2) continue;
                double[] out = outward(ring, i);
                double facing = -(out[0] * way[0] + out[1] * way[1]), u = (way[0] * x + way[1] * z - first) / length, v = Math.abs(way[0] * z - way[1] * x - middle) / half;
                spots.add(new Spot(p, i, 3 * facing - 3 * Math.clamp(u, 0, 1) - 1.5 * Math.min(v, 2) + Math.min(long_, 10) / 10 + (i == street ? .5 : 0)));
            }
        }
        spots.sort(Comparator.comparingDouble((Spot s) -> -s.worth).thenComparing(s -> s.part.building.id).thenComparing(s -> s.wall));
        Map<Long, Integer> doors = new HashMap<>();
        Map<Part, CityHome.Footing> footings = new HashMap<>();
        boolean[] done = new boolean[rooms + 1];
        for (int k = 0; k < MOST_ROOMS; k++) {
            int next = k == 0 ? main : 0;
            for (int r = 1; r <= rooms && k > 0; r++) if (!done[r] && sizes[r] >= LEAST && (next == 0 || sizes[r] > sizes[next])) next = r;
            if (next == 0) break;
            done[next] = true;
            int tries = 0;
            for (Spot spot : spots) {
                if (gates.containsKey(spot.part.building.id) || !beside(spot, room, next)) continue;
                if (tries++ == MOST_TRIES) break;
                CityHome.Front front = spot.part.indoors.gate(footings.computeIfAbsent(spot.part, p -> p.indoors.footing()), spot.wall);
                int in = front == null ? -1 : spot.part.indoors.within(front.door());
                if (in < 0) continue;
                int at = index(spot.part.indoors.x0 + in % spot.part.indoors.wide, spot.part.indoors.z0 + in / spot.part.indoors.wide);
                if (room[at] != next || top[at] < 2) continue;
                gates.put(spot.part.building.id, front);
                // What goes with a door can reach into a thick wall behind it.
                for (int z = z0; z < z0 + deep; z++) for (int x = x0; x < x0 + wide; x++) if (front.door().at(x, 0, 1, z) != 0 && index(x, z) != at) top[index(x, z)] = 0;
                doors.put(spot.part.building.id, at);
                break;
            }
        }
        if (doors.isEmpty()) return null;
        Sanctuary made = new Sanctuary(new Sanctuary.Shape(x0, z0, wide, deep, top, arch, posts, way[0], way[1], doors.values().stream().mapToInt(Integer::intValue).sorted().toArray(), faith()));
        // A room too low for a lamp is closed, and then there is no door to it.
        gates.keySet().removeIf(part -> made.top(doors.get(part)) == 0);
        return gates.isEmpty() ? null : made;
    }

    /** Whether a wall has a room behind its middle. */
    private boolean beside(Spot spot, int[] room, int wanted) {
        double[] ring = spot.part.building.rings.getFirst(), out = outward(ring, spot.wall);
        int i = spot.wall, j = (i + ring.length - 2) % ring.length;
        for (double t = .2; t < .9; t += .3) for (int d = 1; d < 4; d++) {
            int x = (int) Math.floor(ring[j] + t * (ring[i] - ring[j]) - out[0] * d), z = (int) Math.floor(ring[j + 1] + t * (ring[i + 1] - ring[j + 1]) - out[1] * d);
            if (x >= x0 && z >= z0 && x < x0 + wide && z < z0 + deep && room[index(x, z)] == wanted) return true;
        }
        return false;
    }

    /** Numbers the rooms that no door is needed between, from 1 on. */
    private int rooms(byte[] top, int[] room, int[] sizes) {
        int[] queue = new int[top.length];
        int found = 0;
        for (int i = 0; i < top.length; i++) {
            if (top[i] < 2 || room[i] != 0) continue;
            int n = 0;
            room[i] = ++found;
            queue[n++] = i;
            for (int k = 0; k < n; k++) for (int s : new int[]{-wide, 1, wide, -1}) {
                int next = queue[k] + s;
                if (next >= 0 && next < top.length && top[next] >= 2 && room[next] == 0) { room[next] = found; queue[n++] = next; }
            }
            sizes[found] = n;
        }
        return found;
    }

    /** The front doors, by the part they are in. */
    Map<Long, CityHome.Front> gates() { return Map.copyOf(gates); }
}

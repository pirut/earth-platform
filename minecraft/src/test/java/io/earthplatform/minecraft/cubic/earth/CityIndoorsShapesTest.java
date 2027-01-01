package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.box;
import static io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.turned;
import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CityKind;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.Town;
import io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.Walk;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.Furniture;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.Mount;
import io.earthplatform.minecraft.cubic.earth.rooms.Premises;
import io.earthplatform.minecraft.cubic.earth.rooms.Side;
import io.earthplatform.minecraft.cubic.earth.rooms.Storeys;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Many buildings of random shape that are no homes, and towers on lower ones: one can get everywhere, and nowhere is it dark. */
class CityIndoorsShapesTest {
    private static final int SHAPES = 1000, TOWERS = 60, GAPS = Integer.getInteger("earth.gaps", 300);

    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    /** A box, an L or a U, turned somehow, with the street on any side. */
    private static CityBuilding shape(CityUse use, int seed) {
        Random dice = new Random(seed * 31L + use.ordinal());
        double w = 8 + dice.nextInt(32), d = 8 + dice.nextInt(20), a = 5 + dice.nextInt(7), c = 5 + dice.nextInt(7);
        double[] ring = switch (w < 18 || d < 14 ? 0 : seed % 3) {
            case 0 -> box(0, 0, w, d);
            case 1 -> new double[]{0, 0, w, 0, w, a, c, a, c, d, 0, d};
            default -> new double[]{0, 0, w, 0, w, d, w - c, d, w - c, a, c, a, c, d, 0, d};
        };
        ring = turned(ring, dice.nextInt(3) > 0 ? 90 * dice.nextInt(4) : dice.nextInt(360));
        Town town = new Town();
        double x0 = Double.MAX_VALUE, x1 = -x0, z0 = x0, z1 = -x0;
        for (int i = 0; i < ring.length; i += 2) {
            x0 = Math.min(x0, ring[i]);
            x1 = Math.max(x1, ring[i]);
            z0 = Math.min(z0, ring[i + 1]);
            z1 = Math.max(z1, ring[i + 1]);
        }
        Road road = switch (dice.nextInt(4)) {
            case 0 -> road(-200, z0 - 12, 200, z0 - 12);
            case 1 -> road(-200, z1 + 12, 200, z1 + 12);
            case 2 -> road(x0 - 12, -200, x0 - 12, 200);
            default -> road(x1 + 12, -200, x1 + 12, 200);
        };
        town.roads = List.of(road);
        return town.add(1000 + seed, use, 4 + dice.nextInt(24), ring);
    }

    private static Road road(double x0, double z0, double x1, double z1) { return new Road(x0, z0, x1, z1, "residential", false, false, false, 0, 0, 0); }

    /** Goes through the rooms of one building as they are planned, which is much quicker than through its blocks. */
    private static final class Tour {
        final Storeys storeys;
        final int x0, z0, w, d, h;
        final int[] cells;
        final boolean[] floor, seen;
        final List<String> faults = new ArrayList<>();
        /** How much of the ground floor is free or furnished, of all that is inside its walls. */
        double used;

        Tour(CityBuilding b) {
            storeys = b.rooms().storeys;
            x0 = (int) Math.floor(b.minX) - 2;
            z0 = (int) Math.floor(b.minZ) - 2;
            w = (int) b.maxX + 3 - x0;
            d = (int) b.maxZ + 3 - z0;
            if (storeys == null) {
                h = 0;
                cells = new int[0];
                floor = seen = new boolean[0];
                return;
            }
            h = storeys.base(storeys.floors()) + 1;
            cells = new int[w * d * h];
            floor = new boolean[cells.length];
            seen = new boolean[cells.length];
            int inside = 0, filled = 0;
            for (int y = 0, f = 0; y < h; y++) {
                while (f < storeys.floors() - 1 && storeys.base(f + 1) <= y) f++;
                for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
                    int i = (y * d + z) * w + x;
                    cells[i] = storeys.at(x0 + x, y, z0 + z);
                    floor[i] = cells[i] == 0 && y == storeys.base(f);
                    if (y == 1 && cells[i] != Storeys.NOT_INSIDE) {
                        inside++;
                        if (HomeCell.element(cells[i]) == Element.WALL) filled++;
                    }
                }
            }
            used = 1 - (double) filled / inside;
            walk(b);
            light();
            doors();
        }

        private boolean open(int i) { return i < cells.length && cells[i] != Storeys.NOT_INSIDE && !floor[i] && HomeCell.passable(cells[i]); }
        private boolean stands(int i) { return i >= w * d && open(i) && (i + w * d >= cells.length || open(i + w * d)) && !open(i - w * d) && cells[i - w * d] != Storeys.NOT_INSIDE; }
        private boolean onFloor(int i) { return stands(i) && (floor[i - w * d] || HomeCell.element(cells[i - w * d]) == Element.FLOOR); }

        private void walk(CityBuilding b) {
            int x = b.door().outX() - x0, z = b.door().outZ() - z0;
            Side out = b.door().out();
            while (cells[(d + z) * w + x] == Storeys.NOT_INSIDE) {
                x -= out.dx;
                z -= out.dz;
            }
            int[] queue = new int[cells.length];
            int count = 0;
            queue[count++] = (d + z) * w + x;
            seen[queue[0]] = true;
            for (int head = 0; head < count; head++) for (int step : new int[]{-w, 1, w, -1}) for (int up = -1; up <= 1; up++) {
                int i = queue[head], next = i + step + up * w * d;
                if (next < w * d || next >= cells.length || seen[next] || !stands(next)) continue;
                if (up == 1 && (HomeCell.element(cells[next - w * d]) != Element.STAIR || !open(i + 2 * w * d)) || up == -1 && !open(next + 2 * w * d)) continue;
                seen[next] = true;
                queue[count++] = next;
            }
            for (int f = 0; f < storeys.floors(); f++) {
                int all = 0, got = 0;
                for (int i = (storeys.base(f) + 1) * w * d; i < (storeys.base(f) + 2) * w * d; i++) if (onFloor(i)) {
                    all++;
                    if (seen[i]) got++;
                }
                if (got < all || all == 0) faults.add("storey " + f + " of " + storeys.floors() + " " + storeys.use(f) + ": " + got + " of " + all + " blocks reached");
            }
        }

        private void light() {
            int[] light = new int[cells.length], queue = new int[16 * cells.length];
            int count = 0;
            for (int i = 0; i < cells.length; i++) if (cells[i] != Storeys.NOT_INSIDE) {
                Element e = HomeCell.element(cells[i]);
                light[i] = e == Element.LIGHT ? 14 : e == Element.FURNITURE && HomeCell.furniture(cells[i]) == Furniture.FLOOR_LAMP && HomeCell.part(cells[i]) == 1 ? 14 : 0;
                if (light[i] > 0) queue[count++] = i;
            }
            for (int head = 0; head < count; head++) for (int step : new int[]{-w, 1, w, -1, w * d, -w * d}) {
                int i = queue[head], next = i + step;
                if (next < 0 || next >= cells.length || light[next] >= light[i] - 1 || !clear(next)) continue;
                light[next] = light[i] - 1;
                queue[count++] = next;
            }
            int dark = 0, first = -1;
            for (int i = w * d; i < cells.length; i++) if (onFloor(i) && light[i] < 1) {
                dark++;
                if (first < 0) first = i;
            }
            if (dark > 0) faults.add(dark + " dark blocks, the first at " + (x0 + first % w) + "," + first / w / d + "," + (z0 + first / w % d) + " in " + storeys.use(storeys.floor(first / w / d)));
        }

        private boolean clear(int i) {
            if (cells[i] == Storeys.NOT_INSIDE || floor[i]) return false;
            return switch (HomeCell.element(cells[i])) {
                case WALL, FLOOR -> false;
                case FURNITURE -> switch (HomeCell.furniture(cells[i])) {
                    case GOODS, RACK, BOOKSHELF, WALL_SHELF, WARDROBE, WIDE_WARDROBE, FRIDGE, CABINET -> false;
                    default -> true;
                };
                default -> true;
            };
        }

        /** In the corridors of a storey with rooms, which is where the stairs or the front door lead without another door, there are plants and no more. */
        void chambers() {
            int a = w * d;
            for (int f = 0; f < storeys.floors(); f++) {
                switch (storeys.use(f)) { case ROOMS, CLASSROOMS, WARDS, SURGERY -> { } default -> { continue; } }
                int y = storeys.base(f) + 1, doors = 0, from = -1;
                for (int i = y * a; i < (y + 1) * a; i++) {
                    if (cells[i] == Storeys.NOT_INSIDE) continue;
                    if (HomeCell.element(cells[i]) == Element.DOOR) doors++;
                    // The steps of a stairwell are on every storey but the top one, where they end.
                    for (int step : new int[]{-w, 1, w, -1}) if (HomeCell.element(cells[i]) == Element.STAIR && onFloor(i + step)) from = i + step;
                }
                // One long room, or no stairs to start from.
                if (doors < 4 || from < 0) continue;
                boolean[] been = new boolean[cells.length];
                int[] queue = new int[a];
                int count = 0;
                queue[count++] = from;
                been[from] = true;
                for (int head = 0; head < count; head++) for (int up = 0; up < 2; up++) {
                    int here = queue[head];
                    if (HomeCell.element(cells[here + up * a]) == Element.FURNITURE) faults.add("storey " + f + " " + storeys.use(f) + ": " + HomeCell.furniture(cells[here + up * a]) + " hangs in a corridor");
                    if (up == 0) for (int step : new int[]{-w, 1, w, -1}) {
                        int next = here + step;
                        if (been[next] || cells[next] == Storeys.NOT_INSIDE) continue;
                        been[next] = true;
                        if (HomeCell.element(cells[next]) == Element.FURNITURE && HomeCell.furniture(cells[next]) != Furniture.BIG_PLANT && HomeCell.furniture(cells[next]) != Furniture.LIFT)
                            faults.add("storey " + f + " " + storeys.use(f) + ": " + HomeCell.furniture(cells[next]) + " in a corridor");
                        if (HomeCell.element(cells[next]) != Element.DOOR && onFloor(next)) queue[count++] = next;
                    }
                }
            }
        }

        /**
         * With all doors shut somebody 0.6 blocks wide gets from no corridor into a room, and from no room into another. A leaf is 3/16 thick and at
         * the near side of its block. Counts the doors, those one can walk round, and those that lead to where another leads too.
         */
        int[] gaps(List<String> where) {
            int a = w * d, n = 16, wide = w * n, deep = d * n, all = 0, round = 0, joined = 0;
            java.util.Set<Integer> known = new java.util.HashSet<>();
            for (int f = 0; f < storeys.floors(); f++) {
                switch (storeys.use(f)) { case ROOMS, CLASSROOMS, WARDS, SURGERY -> { } default -> { continue; } }
                int y = storeys.base(f) + 1;
                // Storeys over each other mostly are alike.
                if (f > 1 && !known.add(java.util.Arrays.hashCode(java.util.Arrays.copyOfRange(cells, y * a, (y + 1) * a)))) continue;
                // What is solid, summed up from the north-western corner.
                int[] sum = new int[(wide + 1) * (deep + 1)];
                List<Integer> doors = new ArrayList<>();
                for (int i = 0; i < a; i++) if (cells[y * a + i] != Storeys.NOT_INSIDE && HomeCell.element(cells[y * a + i]) == Element.DOOR) doors.add(i);
                for (int z = 0; z < deep; z++) for (int x = 0, row = 0; x < wide; x++) {
                    int i = z / n * w + x / n, low = cells[y * a + i];
                    boolean solid = low == Storeys.NOT_INSIDE || HomeCell.element(low) == Element.WALL || HomeCell.element(low) == Element.GLASS;
                    if (!solid && HomeCell.element(low) == Element.DOOR) {
                        Side in = HomeCell.facing(low);
                        solid = (in == Side.EAST ? x % n : in == Side.WEST ? n - 1 - x % n : in == Side.SOUTH ? z % n : n - 1 - z % n) < 3;
                    }
                    if (solid) row++;
                    sum[(z + 1) * (wide + 1) + x + 1] = sum[z * (wide + 1) + x + 1] + row;
                }
                int[] part = new int[wide * deep], queue = new int[wide * deep];
                int parts = 0;
                for (int from = 0; from < part.length; from++) {
                    if (part[from] != 0 || !fits(sum, from % wide, from / wide, wide, deep)) continue;
                    part[from] = ++parts;
                    int count = 0;
                    queue[count++] = from;
                    for (int head = 0; head < count; head++) for (int step : new int[]{-wide, 1, wide, -1}) {
                        int next = queue[head] + step;
                        if (part[next] != 0 || !fits(sum, next % wide, next / wide, wide, deep)) continue;
                        part[next] = parts;
                        queue[count++] = next;
                    }
                }
                java.util.Map<Integer, Integer> rooms = new java.util.HashMap<>();
                for (int i : doors) {
                    Side in = HomeCell.facing(cells[y * a + i]);
                    int here = middle(part, i % w - in.dx, i / w - in.dz), behind = middle(part, i % w + in.dx, i / w + in.dz);
                    all++;
                    boolean way = here == behind, shared = !way && rooms.merge(behind, 1, Integer::sum) > 1;
                    if (way) round++;
                    if (shared) joined++;
                    if (way || shared) where.add((way ? "a way round the door" : "a second door to the room") + " at " + (x0 + i % w) + ", " + (z0 + i / w) + " on storey " + f);
                }
            }
            return new int[]{all, round, joined};
        }

        private int middle(int[] part, int x, int z) { return part[(z * 16 + 8) * w * 16 + x * 16 + 8]; }

        private static boolean fits(int[] sum, int x, int z, int wide, int deep) {
            if (x < 5 || z < 5 || x >= wide - 5 || z >= deep - 5) return false;
            int row = wide + 1;
            return sum[(z + 5) * row + x + 5] - sum[(z - 4) * row + x + 5] - sum[(z + 5) * row + x - 4] + sum[(z - 4) * row + x - 4] == 0;
        }

        /** Before the door of each flat there is nothing, no torch hangs on one, and no button beside it. */
        private void doors() {
            for (int i = w * d; i < cells.length - w * d; i++) {
                if (cells[i] == Storeys.NOT_INSIDE) continue;
                Side facing = HomeCell.facing(cells[i]);
                int behind = i - facing.dx - facing.dz * w;
                Element e = HomeCell.element(cells[i]);
                if (e == Element.LIGHT && HomeCell.mount(cells[i]) == Mount.WALL && open(behind)) faults.add("a torch on a door or on nothing at height " + i / w / d);
                if (e == Element.FURNITURE && HomeCell.furniture(cells[i]) == Furniture.BUTTON) for (int step : new int[]{-w, 1, w, -1}) if (HomeCell.element(Math.max(0, cells[i - w * d + step])) == Element.DOOR)
                    faults.add("a button before a door at height " + i / w / d);
                if (e == Element.DOOR && HomeCell.frontDoor(cells[i]) && HomeCell.element(cells[behind]) != Element.AIR && HomeCell.element(cells[behind]) != Element.PASSAGE && cells[behind] != 0)
                    faults.add("before the door of a flat at height " + i / w / d + " there is " + HomeCell.element(cells[behind]));
            }
        }
    }

    private static void tour(CityUse use) {
        List<String> faults = IntStream.range(0, SHAPES).parallel().mapToObj(seed -> {
            CityBuilding b = shape(use, seed);
            if (!b.entered) return "";
            Tour tour = new Tour(b);
            if (tour.storeys == null) return "";
            // What is solid inside the walls is the stairwell and the walls of flats, and never most of a floor.
            if (b.area() > 60 && tour.used < .35) tour.faults.add(String.format("only %.2f of the ground floor is used", tour.used));
            return tour.faults.isEmpty() ? "in" : use + " shape " + seed + " of " + (int) b.area() + " m2, " + b.height + " high: " + tour.faults;
        }).toList();
        long bad = faults.stream().filter(f -> f.length() > 2).count(), in = faults.stream().filter(f -> f.length() == 2).count();
        System.out.println(use + ": " + in + " buildings as they should be, " + bad + " not, " + (SHAPES - bad - in) + " homes or closed");
        assertEquals(0, bad, () -> bad + " of " + SHAPES + ", such as\n" + String.join("\n", faults.stream().filter(f -> f.length() > 2).limit(8).toList()));
        assertTrue(in > SHAPES / 2, "most of them can be entered: " + in);
    }

    /** Of schools, hospitals, surgeries and hotels. */
    @Test void nobodyGetsRoundAShutDoor() {
        List<String> faults = java.util.Collections.synchronizedList(new ArrayList<>());
        int[] sum = IntStream.range(0, GAPS).parallel().mapToObj(seed -> {
            CityUse use = new CityUse[]{CityUse.EDUCATION, CityUse.HEALTH, CityUse.LODGING}[seed % 3];
            CityBuilding b = shape(use, seed);
            Tour tour = b.entered ? new Tour(b) : null;
            if (tour == null || tour.storeys == null) return new int[3];
            List<String> where = new ArrayList<>();
            int[] found = tour.gaps(where);
            for (String fault : where) faults.add(use + " shape " + seed + ": " + fault);
            return found;
        }).reduce(new int[3], (a, b) -> new int[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]});
        faults.stream().sorted().limit(40).forEach(System.out::println);
        System.out.println("doors of rooms: " + sum[0] + ", with a way round them " + sum[1] + ", into a room that has another " + sum[2]);
        assertTrue(sum[0] > 1000, sum[0] + " doors");
        assertEquals(0, sum[1], "doors one can walk round");
        assertEquals(0, sum[2], "rooms that lead into each other");
    }

    @Test void flatsOfAnyShape() { tour(CityUse.HOME); }
    @Test void officesOfAnyShape() { tour(CityUse.OFFICE); }
    @Test void shopsOfAnyShape() { tour(CityUse.RETAIL); }
    @Test void restaurantsOfAnyShape() { tour(CityUse.FOOD); }
    /** These have one high room instead of storeys, whose blocks are looked at one by one. */
    @Test void churchesOfAnyShape() {
        List<String> faults = IntStream.range(0, SHAPES).parallel().mapToObj(seed -> {
            CityKind[] kinds = {CityKind.CHURCH, CityKind.MOSQUE, CityKind.SYNAGOGUE, CityKind.TEMPLE, CityKind.OTHER, CityKind.NONE};
            CityBuilding plain = shape(CityUse.WORSHIP, seed);
            Town town = (Town) plain.terrain();
            Building mapped = town.buildings.getFirst();
            town.buildings.clear();
            Building named = new Building(mapped.id(), mapped.rings(), mapped.height(), 0, "", null, CityUse.WORSHIP, kinds[seed % kinds.length]);
            town.buildings.add(named);
            CityBuilding b = town.building(named, 1234);
            if (!b.entered || b.worship().plan == null) return "";
            String name = named.kind() + " shape " + seed + " of " + (int) b.area() + " m2, " + b.height + " high";
            return CityWorshipTest.faults(name, b);
        }).toList();
        long bad = faults.stream().filter(f -> f.length() > 2).count(), in = faults.stream().filter(f -> f.length() == 2).count();
        System.out.println("WORSHIP: " + in + " buildings as they should be, " + bad + " not, " + (SHAPES - bad - in) + " closed");
        assertEquals(0, bad, () -> bad + " of " + SHAPES + ", such as\n" + String.join("\n", faults.stream().filter(f -> f.length() > 2).limit(8).toList()));
        assertTrue(in > SHAPES / 2, "most of them can be entered: " + in);
    }
    @Test void warehousesOfAnyShape() { tour(CityUse.INDUSTRIAL); }
    @Test void museumsOfAnyShape() { tour(CityUse.CULTURE); }
    @Test void hotelsOfAnyShape() { tour(CityUse.LODGING); }
    @Test void schoolsOfAnyShape() { tour(CityUse.EDUCATION); }
    @Test void hospitalsOfAnyShape() { tour(CityUse.HEALTH); }

    /** What has rooms off a corridor. */
    private record Divided(CityUse use, CityKind kind) { }
    private static final List<Divided> DIVIDED = List.of(new Divided(CityUse.LODGING, CityKind.NONE), new Divided(CityUse.EDUCATION, CityKind.NONE), new Divided(CityUse.HEALTH, CityKind.NONE),
            new Divided(CityUse.HEALTH, CityKind.SURGERY));

    private static CityBuilding large(Divided what, int id, int w, int d, int height, int angle) {
        Town town = new Town();
        town.roads = List.of(road(-300, -140, 300, -140));
        Building b = new Building(id, List.of(turned(box(0, 0, w, d), angle)), height, 0, "", null, what.use, what.kind);
        town.buildings.add(b);
        return town.building(b, 1234);
    }

    /** A hotel or a school can be as large as a block and stand at any angle. Each of its rooms has a way in, and what belongs in a room is in none of its corridors. */
    @Test void largeHotelsSchoolsAndHospitalsAreAllReached() {
        List<int[]> sizes = new ArrayList<>(List.of(new int[]{0, 112, 48, 9, 152}, new int[]{3, 51, 28, 9, 135}));
        Random dice = new Random(530);
        for (int k = 0; k < 600; k++) sizes.add(new int[]{k % 4, 40 + dice.nextInt(80), 20 + dice.nextInt(45), 4 + dice.nextInt(9), dice.nextInt(180)});
        List<String> faults = IntStream.range(0, sizes.size()).parallel().mapToObj(k -> {
            int[] size = sizes.get(k);
            CityBuilding b = large(DIVIDED.get(size[0]), 4000 + k, size[1], size[2], size[3], size[4]);
            if (!b.entered || b.rooms().storeys == null) return "";
            Tour tour = new Tour(b);
            tour.chambers();
            return tour.faults.isEmpty() ? "" : DIVIDED.get(size[0]) + " " + size[1] + " by " + size[2] + " at " + size[4] + ", " + size[3] + " high: " + tour.faults;
        }).filter(f -> !f.isEmpty()).toList();
        assertEquals(0, faults.size(), () -> faults.size() + ", such as\n" + String.join("\n", faults.stream().limit(8).toList()));
    }

    /** A school as large as a few blocks has hundreds of classrooms, and no one of them needs a look at all of the floor. */
    @Test void aHugeSchoolIsPlannedWithLittleMemory() {
        Premises p = CityIndoors.of(large(DIVIDED.get(1), 78, 400, 400, 9, 0)).premises();
        Storeys storeys = new Storeys(p);
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long before = bean.getThreadAllocatedBytes(Thread.currentThread().threadId());
        storeys.plan(4, 4, 4, 4, 5, 6, true);
        long mb = bean.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before >> 20;
        System.out.println(mb + " MB for a school of 400 by 400");
        assertTrue(mb < 60, mb + " MB");
    }

    /** A lower building with towers on it, all mapped as buildings of their own, the lower one first. */
    private static List<CityBuilding> towers(CityUse use, int height, double[] podium, double[]... rings) { return towers(use, height, 0, podium, rings); }

    /** @param gap how far over the top of the lower one they start */
    private static List<CityBuilding> towers(CityUse use, int height, int gap, double[] podium, double[]... rings) {
        Town town = new Town();
        List<Building> mapped = new ArrayList<>();
        mapped.add(new Building(500 + height, List.of(podium), height, 0, "", null, use));
        for (int k = 0; k < rings.length; k++) mapped.add(new Building(600 + k, List.of(rings[k]), height + gap + 22 + 4 * k, height + gap, "", null, use));
        town.buildings.addAll(mapped);
        return mapped.stream().map(b -> town.building(b, 1234)).toList();
    }

    /** What is wrong with a lower building and its towers: each with rooms has to be reached on every storey, and the others must be closed. */
    private static List<String> faults(List<CityBuilding> parts, boolean all) {
        List<String> faults = new ArrayList<>();
        Walk walk = new Walk(parts.toArray(new CityBuilding[0]));
        for (CityBuilding b : parts) {
            Storeys storeys = b.rooms().storeys;
            String name = (b == parts.getFirst() ? "podium " : "tower " + b.id + " ") + "of " + (int) b.area() + " m2 from " + (b.base - b.ground);
            if (storeys == null) {
                if (all) faults.add(name + " is closed");
                // Nothing leads into a closed one, so no stairs end under it in the open.
                for (int z = 0; z < walk.d; z++) for (int x = 0; x < walk.w; x++) {
                    int i = walk.at(x, b.bottom() - walk.y0, z);
                    if (b != parts.getFirst() && b.sample(walk.x0 + x + .5, walk.z0 + z + .5, 1) != null && walk.blocks[i].getBlock() instanceof StairBlock) faults.add(name + " is closed but has stairs in its floor");
                }
                continue;
            }
            for (int f = 0; f < storeys.floors(); f++) {
                int y = b.bottom() + storeys.base(f) + 1 - walk.y0, free = 0, got = 0, dark = 0;
                for (int z = 0; z < walk.d; z++) for (int x = 0; x < walk.w; x++) {
                    int i = walk.at(x, y, z), cell = storeys.at(walk.x0 + x, storeys.base(f), walk.z0 + z);
                    if (cell != 0 || !walk.stands(i)) continue;
                    free++;
                    if (walk.seen[i]) got++;
                    if (walk.light[i] < 1) dark++;
                }
                if (got < free || free == 0) faults.add(name + ", storey " + f + " of " + storeys.floors() + ": " + got + " of " + free + " blocks reached");
                if (dark > 0) faults.add(name + ", storey " + f + ": " + dark + " dark blocks");
            }
        }
        return faults;
    }

    /** With a wall round its roof a lower building has one block less inside, and the last stairs climb all of eight. */
    @Test void theLongestClimbHasRoomOverItsLastStep() {
        for (int height = 11; height <= 27; height++) {
            List<CityBuilding> parts = towers(CityUse.OFFICE, height, box(0, 0, 36, 28), box(8, 6, 20, 16));
            assertEquals(List.of(), faults(parts, true), "a podium " + height + " high with " + parts.getFirst().room() + " blocks of room");
        }
    }

    /** Two small towers whose stairs stand eleven blocks apart. */
    @Test void twoTowersSideBySideBothHaveStairsOrNoHoleInTheFloor() {
        for (int gap = 0; gap <= 6; gap++) for (int height : new int[]{12, 16, 21}) {
            List<CityBuilding> parts = towers(CityUse.OFFICE, height, box(0, 0, 21 + gap, 14), box(1, 2, 10, 9), box(11 + gap, 2, 10, 9));
            // At twelve blocks the lower one counts as a house, and nobody gets through a house to a tower.
            assertEquals(height > 12, parts.getFirst().entered);
            assertEquals(List.of(), faults(parts, false), gap + " blocks between them, " + height + " high");
            if (height > 12) assertTrue(parts.stream().filter(b -> b.rooms().storeys != null).count() >= 2, "one of them at least can be entered: " + gap + " blocks between them, " + height + " high");
        }
        assertEquals(List.of(), faults(towers(CityUse.OFFICE, 16, box(0, 0, 36, 24), box(2, 4, 13, 12), box(20, 4, 13, 12)), true));
    }

    /** In a small office lifts could stand right inside the front door, and then all of the ground floor was filled in. */
    @Test void liftsLeaveTheWayInFree() {
        List<String> faults = new ArrayList<>();
        for (int w = 9; w <= 15; w++) for (int d = 8; d <= 14; d++) for (int side = 0; side < 4; side++) {
            Town town = new Town();
            town.roads = List.of(side == 0 ? road(-200, -12, 200, -12) : side == 1 ? road(-200, d + 12, 200, d + 12) : side == 2 ? road(-12, -200, -12, 200) : road(w + 12, -200, w + 12, 200));
            CityBuilding office = town.add(40 + w * 100 + d, CityUse.OFFICE, 25, box(0, 0, w, d));
            if (!office.entered) continue;
            Tour tour = new Tour(office);
            if (tour.storeys != null && (!tour.faults.isEmpty() || tour.used < .3)) faults.add(w + " by " + d + " from side " + side + ": " + tour.used + " used, " + tour.faults);
        }
        assertEquals(List.of(), faults);
    }

    /** A lift beside the stairs of a slim building could shut in a corner behind it, and with the front door there nothing was left of the lobby. */
    @Test void slimBuildingsWithLiftsCanBeWalkedThrough() {
        int all = 6000;
        List<String> faults = IntStream.range(0, all).parallel().mapToObj(seed -> {
            Random dice = new Random(seed * 77L + 5);
            double w = 8 + dice.nextInt(9), d = 8 + dice.nextInt(9);
            double[] ring = turned(box(0, 0, w, d), dice.nextInt(360));
            Town town = new Town();
            town.roads = List.of(switch (dice.nextInt(4)) {
                case 0 -> road(-200, -30, 200, -30);
                case 1 -> road(-200, 30, 200, 30);
                case 2 -> road(-30, -200, -30, 200);
                default -> road(30, -200, 30, 200);
            });
            CityBuilding b = town.add(3000 + seed, seed % 2 == 0 ? CityUse.OFFICE : CityUse.HOME, 24 + dice.nextInt(20), ring);
            if (!b.entered || b.rooms().storeys == null) return "";
            Tour tour = new Tour(b);
            if (tour.storeys.floors() < 4) tour.faults.add("only " + tour.storeys.floors() + " storeys");
            return tour.faults.isEmpty() ? "in" : "slim " + seed + ", " + w + " by " + d + ", " + b.height + " high: " + tour.faults;
        }).toList();
        long in = faults.stream().filter(f -> f.equals("in")).count(), bad = faults.stream().filter(f -> f.length() > 2).count();
        assertEquals(0, bad, () -> bad + " of " + all + ", such as\n" + String.join("\n", faults.stream().filter(f -> f.length() > 2).limit(8).toList()));
        assertTrue(in > all / 2, in + " can be entered");
    }

    /** Inside the wall round a flat roof a lower building ends a block below its top. Stairs to a tower one block over that had a step missing. */
    @Test void noStepIsMissingUnderATowerThatStartsHigher() {
        List<String> faults = new ArrayList<>();
        int open = 0;
        for (int gap = 0; gap <= 1; gap++) for (int height = 13; height <= 22; height++) for (double[] tower : new double[][]{box(5, 5, 14, 12), box(23, 14, 14, 12), box(30, 20, 20, 15)}) {
            List<CityBuilding> parts = towers(CityUse.OFFICE, height, gap, box(0, 0, 60, 40), tower);
            List<String> found = faults(parts, gap == 0);
            if (!found.isEmpty()) faults.add(height + " high, tower " + gap + " over it: " + found);
            if (gap == 1 && parts.getLast().rooms().storeys != null) open++;
        }
        assertEquals(0, faults.size(), () -> String.join("\n", faults));
        // Right in the middle the roof has a housing as high as the wall, and there nothing is missing.
        assertTrue(open > 0, "towers over a gap with stairs: " + open);
    }

    /** Maps have houses that stand a block or two into each other. Column by column the higher one has the wall, and nobody else counts on a room there. */
    @Test void overlappingNeighborsLeaveEachOtherTheirRooms() {
        int all = 2000, in[] = new int[1];
        List<String> faults = IntStream.range(0, all).parallel().mapToObj(seed -> {
            Random dice = new Random(seed * 131L + 9);
            Town town = new Town();
            CityUse[] uses = {CityUse.HOME, CityUse.OFFICE, CityUse.RETAIL, CityUse.WORSHIP, CityUse.FOOD};
            int height = 9 + dice.nextInt(16), angle = dice.nextInt(3) * dice.nextInt(90), count = 2 + dice.nextInt(2);
            double x = 0;
            for (int k = 0; k < count; k++) {
                double w = 14 + dice.nextInt(14), d = 14 + dice.nextInt(12);
                // As high as the one before, one less, or any other height.
                int own = dice.nextInt(3) == 0 ? 9 + dice.nextInt(16) : height - dice.nextInt(2);
                town.buildings.add(new Building(1 + dice.nextInt(100000), List.of(turned(box(x, dice.nextInt(4), w, d), angle)), own, 0, "", null, uses[dice.nextInt(uses.length)]));
                x += w - dice.nextInt(40) / 10.;
            }
            List<CityBuilding> row = town.buildings.stream().map(b -> town.building(b, 1234)).toList();
            if (row.stream().anyMatch(b -> b.home)) return "";
            List<String> found = faults(row, false);
            synchronized (in) { in[0] += (int) row.stream().filter(b -> b.rooms().storeys != null).count(); }
            return found.isEmpty() ? "" : "row " + seed + " at " + angle + ": " + found;
        }).filter(f -> !f.isEmpty()).toList();
        assertEquals(0, faults.size(), () -> faults.size() + " of " + all + ", such as\n" + String.join("\n", faults.stream().limit(8).toList()));
        assertTrue(in[0] > 2000, in[0] + " buildings with rooms");
    }

    /** What is wrong with the doors between buildings that were mapped in rows, a few blocks into each other: a door needs a wall of its own building. */
    private static String doorOfANeighbor(int seed) {
        Random dice = new Random(seed * 53L + 11);
        Town town = new Town();
        int angle = dice.nextInt(3) * dice.nextInt(90), height = 9 + dice.nextInt(16);
        double x = 0;
        for (int column = 0; column < 3; column++) {
            double wide = 9 + dice.nextInt(12), z = 0;
            for (int row = 0; row < 3; row++) {
                double deep = 9 + dice.nextInt(12);
                town.buildings.add(new Building(1 + dice.nextInt(100000), List.of(turned(box(x, z, wide, deep), angle)), height + dice.nextInt(3), 0, "", null, CityUse.OFFICE));
                z += deep - dice.nextInt(30) / 10.;
            }
            x += wide - dice.nextInt(30) / 10.;
        }
        List<CityBuilding> row = town.buildings.stream().map(b -> town.building(b, 1234)).toList();
        int inner = 0;
        for (CityBuilding b : row) {
            CityHome.Front front = b.entered ? CityIndoors.of(b).front() : CityHome.Front.NONE;
            if (front.door().out() == null || !front.inner()) continue;
            inner++;
            int x1 = front.door().outX(), z1 = front.door().outZ();
            Side back = front.door().out().opposite();
            // The wall the door leads through, from outside in.
            while (b.column(x1 + .5, z1 + .5, 1) == null) { x1 += back.dx; z1 += back.dz; }
            double atX = x1 + .5, atZ = z1 + .5;
            CityBuilding.Slice own = b.column(atX, atZ, 1);
            for (CityBuilding other : row) {
                CityBuilding.Slice theirs = other == b ? null : other.column(atX, atZ, 1);
                if (theirs != null && CityBuilding.Slice.ORDER.compare(theirs, own) < 0) return "row " + seed + " at " + angle + ": the door of " + b.id + " is in the wall of " + other.id;
            }
        }
        return inner == 0 ? "" : "sound";
    }

    @Test void noDoorStandsInTheWallOfANeighbor() {
        List<String> found = IntStream.range(0, 600).parallel().mapToObj(CityIndoorsShapesTest::doorOfANeighbor).toList();
        List<String> faults = found.stream().filter(f -> f.startsWith("row")).toList();
        assertEquals(0, faults.size(), () -> faults.size() + " of 600, such as\n" + String.join("\n", faults.stream().limit(8).toList()));
        long sound = found.stream().filter("sound"::equals).count();
        assertTrue(sound > 150, sound + " rows with doors between buildings");
    }

    /** Each wing needs a way dug to it, and that should not take a look at all of the floor every time. */
    @Test void aCombOfFlatsIsPlannedWithLittleMemory() {
        int wings = 20;
        List<Double> ring = new ArrayList<>(List.of(0., 0., wings * 16. - 4, 0.));
        for (int k = wings - 1; k >= 0; k--) {
            ring.addAll(List.of(k * 16 + 12., 300., k * 16., 300.));
            if (k > 0) ring.addAll(List.of(k * 16., 16., k * 16 - 4., 16.));
        }
        Premises p = CityIndoors.of(new Town().add(77, CityUse.HOME, 9, ring.stream().mapToDouble(v -> v).toArray())).premises();
        Storeys storeys = new Storeys(p);
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long before = bean.getThreadAllocatedBytes(Thread.currentThread().threadId());
        // One column of one storey, so next to no flats.
        storeys.plan(4, 4, 4, 4, 0, 3, true);
        long mb = bean.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before >> 20;
        System.out.println(mb + " MB for a comb of " + p.width() + " by " + p.depth());
        assertTrue(mb < 50, mb + " MB");
    }

    /** Large blocks of flats round a courtyard. Flats can lie deep in them, and halls go round corners. */
    @Test void flatsRoundACourtyardAreAllReachedAndLit() {
        List<String> faults = IntStream.range(0, 48).parallel().mapToObj(seed -> {
            Random dice = new Random(seed * 17L + 3);
            int w = seed < 44 ? 50 + dice.nextInt(60) : 300 + seed % 2 * 50, d = seed < 44 ? 50 + dice.nextInt(60) : w, a = 15 + dice.nextInt(Math.min(w, d) / 2 - 20), angle = dice.nextInt(2) * dice.nextInt(90);
            if (seed >= 44) a = w / 4;
            double[] yard = turned(box(a, a, w - 2 * a, d - 2 * a), angle);
            Town town = new Town();
            town.roads = List.of(road(-200, -230, 400, -230));
            Building made = new Building(7000 + seed, List.of(turned(box(0, 0, w, d), angle), yard), seed < 44 ? 9 + dice.nextInt(9) : 5, 0, "", null, CityUse.HOME);
            town.buildings.add(made);
            Tour tour = new Tour(town.building(made, 1234));
            return tour.storeys == null ? "closed " + seed : tour.faults.isEmpty() ? "" : w + " by " + d + " with " + a + " round the yard at " + angle + ", " + made.height() + " high: " + tour.faults;
        }).filter(f -> !f.isEmpty()).toList();
        assertEquals(0, faults.size(), () -> String.join("\n", faults));
    }

    /** What goes wrong on one storey stays there, looks the same from every cube, and is told once for each time it is planned. */
    @Test void aStoreyThatCannotBePlannedIsABareHallAndNoOtherIsTouched() {
        CityBuilding b = new Town().add(31, CityUse.OFFICE, 33, box(0, 0, 30, 20));
        Premises p = CityIndoors.of(b).premises();
        Premises.Use[] uses = p.uses().clone();
        // Nobody knows what this is for.
        uses[2] = null;
        // Two by two blocks in a corner (1 is room, 2 is wall) lie behind a wall, so nobody gets to them.
        byte[][] tiers = p.tiers().clone();
        int corner = -1, apart = 0;
        for (int k = 0; k < tiers.length; k++) {
            byte[] cells = tiers[k] = tiers[k].clone();
            corner = 0;
            while (cells[corner] != 1) corner++;
            for (int c = 0; c < 3; c++) cells[corner + 2 + c * p.width()] = cells[corner + 2 * p.width() + c] = 2;
        }
        Premises odd = new Premises(p.minX(), p.minZ(), p.width(), p.depth(), p.seed(), tiers, p.tier(), p.glass(), p.heights(), uses, p.frame(), p.shafts(), p.tops(), p.below(), p.ways(), p.lifts());
        List<RuntimeException> told = new ArrayList<>();
        Storeys broken = new Storeys(odd, told::add), again = new Storeys(odd, told::add), sound = new Storeys(new Premises(p.minX(), p.minZ(), p.width(), p.depth(), p.seed(), tiers, p.tier(), p.glass(), p.heights(), p.uses(), p.frame(), p.shafts(), p.tops(), p.below(), p.ways(), p.lifts()));
        for (int y = 0; y < 32; y += 16) for (int x = -16; x < 32; x += 16) assertTrue(broken.plan(x, 0, x + 15, 15, y, y + 15, true));
        for (int y = 31; y >= 0; y--) again.at(5, y, 5);
        assertEquals(2, told.size(), "once for each");
        assertNotEquals(sound.use(2), broken.use(2));
        int free = 0;
        java.util.Map<Integer, Integer> far = new java.util.HashMap<>();
        java.util.ArrayDeque<Integer> todo = new java.util.ArrayDeque<>();
        for (int y = 0; y < broken.base(broken.floors()); y++) for (int z = -2; z < 23; z++) for (int x = -2; x < 33; x++) {
            int cell = broken.at(x, y, z);
            assertEquals(cell, again.at(x, y, z));
            if (broken.floor(y) != 2) {
                // Storeys that were alike with that one have a plan of their own now, which looks different.
                if (broken.floor(y) < 2) assertEquals(sound.at(x, y, z), cell);
            } else if (y == broken.base(2) + 1) {
                int i = (z + 2) * 100 + x + 2;
                if (cell == HomeCell.AIR) free++;
                if (cell == HomeCell.AIR && HomeCell.element(Math.max(broken.at(x, y + 2, z), 0)) == Element.LIGHT) {
                    far.put(i, 0);
                    todo.add(i);
                }
                int atX = x - p.minX() - corner % p.width(), atZ = z - p.minZ() - corner / p.width();
                if (atX < 0 || atX > 1 || atZ < 0 || atZ > 1) continue;
                apart++;
                for (int h = 0; h < 3; h++) assertEquals(Element.WALL, HomeCell.element(Math.max(broken.at(x, y + h, z), 0)), "nobody gets to " + x + ", " + z);
            }
        }
        assertEquals(4, apart);
        // By the way light takes, round walls and not through them.
        while (!todo.isEmpty()) {
            int i = todo.pop();
            for (int step : new int[]{-100, -1, 1, 100}) if (broken.at((i + step) % 100 - 2, broken.base(2) + 1, (i + step) / 100 - 2) == HomeCell.AIR && far.putIfAbsent(i + step, far.get(i) + 1) == null) todo.add(i + step);
        }
        assertTrue(free > 300 && far.size() >= free, free + " free blocks, " + far.size() + " lit");
        assertTrue(far.values().stream().allMatch(steps -> steps <= 9), "the farthest block is " + far.values().stream().max(Integer::compare) + " from a lamp");
    }

    /** Workers that need different storeys do not wait for each other, and one that is stopped does not go through all of a tower first. */
    @Test void storeysArePlannedOneByOne() throws Exception {
        CityBuilding b = new Town().add(32, CityUse.OFFICE, 60, box(0, 0, 40, 30));
        Premises p = CityIndoors.of(b).premises();
        Storeys storeys = new Storeys(p);
        Thread.currentThread().interrupt();
        boolean done = storeys.plan(0, 0, 15, 15, 0, 50, true);
        assertTrue(Thread.interrupted(), "still interrupted");
        assertFalse(done);
        assertFalse(storeys.plan(0, 0, 15, 15, 0, 3, false), "nothing is planned yet");
        var locks = Storeys.class.getDeclaredField("locks");
        locks.setAccessible(true);
        Thread other = new Thread(() -> storeys.plan(0, 0, 15, 15, 8, 11, true));
        other.setDaemon(true);
        // As if somebody were at the ground floor. A cube needs the storey under its lowest floor too, for the lamps in there.
        synchronized (((Object[]) locks.get(storeys))[0]) {
            other.start();
            other.join(60_000);
            assertFalse(other.isAlive(), "waits for another storey");
        }
        assertTrue(storeys.plan(0, 0, 15, 15, 8, 11, false));
    }

    @Test void towersOnLowerBuildingsOfAnyShape() {
        int[] open = new int[2];
        List<String> faults = IntStream.range(0, TOWERS).parallel().mapToObj(seed -> {
            Random dice = new Random(77 + seed);
            int w = 22 + dice.nextInt(24), d = 16 + dice.nextInt(20), height = 9 + dice.nextInt(20), count = 1 + dice.nextInt(3), angle = dice.nextInt(2) * dice.nextInt(90);
            double[][] rings = new double[count][];
            for (int k = 0; k < count; k++) {
                double wide = w / (double) count, tw = Math.max(9, wide * (.6 + .4 * dice.nextDouble()) - 1), td = Math.max(9, d * (.5 + .5 * dice.nextDouble()) - 1);
                rings[k] = turned(box(k * wide + dice.nextDouble() * Math.max(0, wide - tw), dice.nextDouble() * Math.max(0, d - td), Math.min(tw, wide), Math.min(td, d)), angle);
            }
            List<CityBuilding> parts = towers(seed % 2 == 0 ? CityUse.OFFICE : CityUse.HOME, height, turned(box(0, 0, w, d), angle), rings);
            List<String> found = faults(parts, false);
            synchronized (open) {
                open[0] += (int) parts.stream().skip(1).filter(b -> b.rooms().storeys != null).count();
                open[1] += count;
            }
            return found.isEmpty() ? "" : "towers " + seed + " at " + angle + ": " + found;
        }).filter(f -> !f.isEmpty()).toList();
        System.out.println(open[0] + " of " + open[1] + " towers have stairs up to them");
        assertEquals(0, faults.size(), () -> faults.size() + " of " + TOWERS + ", such as\n" + String.join("\n", faults.stream().limit(8).toList()));
        assertTrue(open[0] >= open[1] * .8, open[0] + " of " + open[1] + " towers have stairs up to them");
    }

    /** A surveyed tower is mapped with one wide outline, but only its low parts stand on all of that. */
    @Test void aTowerNearbyTakesOnlyTheRoomItsPartsStandOn() {
        Town town = new Town();
        CityBuilding shop = town.add(1, CityUse.RETAIL, 6, box(0, 0, 30, 20));
        Building mapped = new Building(2, List.of(box(10, 0, 50, 20)), 90, 0, "", null, CityUse.OFFICE);
        town.buildings.add(mapped);
        town.parts.put(2L, List.of(new Building(3, List.of(box(40, 0, 20, 20)), 90, 0, "", mapped, CityUse.OFFICE)));
        Tour tour = new Tour(shop);
        int inside = 0;
        for (int i = tour.w * tour.d; i < 2 * tour.w * tour.d; i++) if (tour.cells[i] != Storeys.NOT_INSIDE) inside++;
        assertTrue(inside > 480, "rooms on " + inside + " of 504 blocks");
    }

    /** What the rooms of a building say they take is what they take, with the flats and the glass. */
    @Test void storeysCountAllTheyKeep() throws Exception {
        for (CityUse use : new CityUse[]{CityUse.HOME, CityUse.OFFICE}) for (int angle : new int[]{0, 40}) {
            CityBuilding tower = new Town().add(8, use, 121, turned(box(0, 0, 50, 30), angle));
            Storeys storeys = tower.rooms().storeys;
            storeys.plan((int) tower.minX - 2, (int) tower.minZ - 2, (int) tower.maxX + 2, (int) tower.maxZ + 2, 0, 130, true);
            long held = held(storeys, new java.util.IdentityHashMap<>());
            assertTrue(Math.abs(storeys.bytes() - held) < .1 * held, use + " at " + angle + ": " + storeys.bytes() + " bytes said, " + held + " held");
            // Thirty storeys share four plans, the lowest and the highest have their own.
            assertTrue(held < 1_200_000, held + " bytes");
        }
    }

    /** Flats planned before a worker is stopped stay, and so does what they take. So do those planned for somebody who only reads. */
    @Test void flatsCountFromWhenTheyAreThere() throws Exception {
        CityBuilding tower = new Town().add(8, CityUse.HOME, 121, box(0, 0, 50, 30));
        Premises p = CityIndoors.of(tower).premises();
        Storeys whole = new Storeys(p), stopped, read = new Storeys(p);
        assertTrue(whole.plan(-2, -2, 52, 32, 0, 130, true));
        long none;
        var made = Storeys.class.getDeclaredField("made");
        made.setAccessible(true);
        boolean[] done = new boolean[1];
        // On a busy computer the worker can be through before this thread looks again. Then there is a new start.
        int starts = 0;
        do {
            Storeys next = stopped = new Storeys(p);
            none = stopped.bytes();
            var storeys = (java.util.concurrent.atomic.AtomicReferenceArray<?>) made.get(stopped);
            done[0] = false;
            Thread worker = new Thread(() -> done[0] = next.plan(-2, -2, 52, 32, 4, 7, true));
            worker.start();
            // Stopped as soon as there is a flat.
            for (boolean any = false; !any && worker.isAlive(); ) {
                Object storey = storeys.get(1);
                if (storey == null) continue;
                var field = storey.getClass().getDeclaredField("flats");
                field.setAccessible(true);
                var flats = (java.util.concurrent.atomic.AtomicReferenceArray<?>) field.get(storey);
                for (int k = 0; k < flats.length(); k++) any |= flats.get(k) != null;
            }
            worker.interrupt();
            worker.join();
        } while (done[0] && ++starts < 100);
        assertFalse(done[0], "stopped halfway");
        assertTrue(stopped.bytes() > none);
        assertTrue(stopped.plan(-2, -2, 52, 32, 0, 130, true));
        assertEquals(whole.bytes(), stopped.bytes(), "bytes after a stop");
        for (int y = 0; y < read.base(read.floors()); y++) for (int z = -2; z <= 32; z++) for (int x = -2; x <= 52; x++) read.at(x, y, z);
        assertEquals(whole.bytes(), read.bytes(), "bytes of what was only read");
    }

    /**
     * A step leads up to the door of a part whose floor is a block higher. Somebody 0.6 wide and 1.8 high walks up it and back, and climbs as the
     * game has it: when something is in the way they go up 0.6 at most, if there is room over them where they stand, and then on.
     */
    @Test void nobodyHitsTheirHeadOnAStepUpToADoor() {
        int steps = 0;
        for (int seed = 0; seed < 60; seed++) {
            Town town = new Town();
            town.edge = 8 + seed % 20;
            town.rise = 1;
            CityUse use = new CityUse[]{CityUse.OFFICE, CityUse.RETAIL, CityUse.HEALTH}[seed % 3];
            // The one in the middle has no wall on the street.
            for (int k = 0; k < 9; k++) town.add(60 + k, use, 5 + seed % 2, box(k % 3 * 12, k / 3 * 12, 12, 12));
            CityBuilding[] all = town.buildings.stream().map(b -> town.building(b, 1234)).toArray(CityBuilding[]::new);
            Walk walk = null;
            for (CityBuilding front : all) {
                if (front.rooms().storeys == null) continue;
                for (var way : CityIndoors.of(front).premises().ways()) {
                    if (!way.up()) continue;
                    steps++;
                    if (walk == null) walk = new Walk(all);
                    String name = use + " " + seed + ", door at " + way.x() + ", " + way.z() + " from " + way.out();
                    // The door looks into this part, so one climbs from that side of the step.
                    for (int k = -1; k <= 1; k++) {
                        CityBuilding.Slice s = front.sample(way.x() + k * way.out().dx + .5, way.z() + k * way.out().dz + .5, 1);
                        if (s == null || s.edge()) continue;
                        for (int h = 2; h <= 3; h++) assertTrue(hull(s.state(front.bottom() + h, 1, CitySampling.NEAR)).isEmpty(), name + ": " + k + " before the door at height " + h + ": " + s.state(front.bottom() + h, 1, CitySampling.NEAR));
                    }
                    int far = way.through() + 1;
                    double low = front.bottom() + 1, x = way.x() + .5, z = way.z() + .5;
                    assertEquals(low + 1, walked(walk, x + way.out().dx, low, z + way.out().dz, -way.out().dx, -way.out().dz, 1 + far), 1e-6, name + ", up");
                    assertEquals(low, walked(walk, x - far * way.out().dx, low + 1, z - far * way.out().dz, way.out().dx, way.out().dz, 1 + far), 1e-6, name + ", down");
                }
            }
        }
        assertTrue(steps > 5, steps + " steps");
    }

    /** What is in the way of somebody. Doors are open. */
    private static VoxelShape hull(BlockState state) { return state.getBlock() instanceof DoorBlock ? Shapes.empty() : state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO); }

    private static boolean free(Walk walk, double x, double y, double z) {
        AABB body = new AABB(x - .3, y, z - .3, x + .3, y + 1.8, z + .3).deflate(1e-7);
        for (BlockPos at : BlockPos.betweenClosed(BlockPos.containing(body.minX, Math.max(walk.y0, body.minY - 1), body.minZ), BlockPos.containing(body.maxX, body.maxY, body.maxZ))) {
            VoxelShape shape = hull(walk.blocks[walk.at(at.getX() - walk.x0, at.getY() - walk.y0, at.getZ() - walk.z0)]);
            for (AABB part : shape.toAabbs()) if (part.move(at).intersects(body)) return false;
        }
        return true;
    }

    /** How high somebody is after so many blocks, or NaN where they get stuck. */
    private static double walked(Walk walk, double x, double y, double z, int dx, int dz, int blocks) {
        if (!free(walk, x, y, z)) return Double.NaN;
        for (int k = 0; k < blocks * 20; k++) {
            x += dx * .05;
            z += dz * .05;
            if (!free(walk, x, y, z)) {
                double up = 0;
                for (int n = 1; up == 0 && n <= 9; n++) if (!free(walk, x - dx * .05, y + n / 16., z - dz * .05)) return Double.NaN; else if (free(walk, x, y + n / 16., z)) up = n / 16.;
                if (up == 0) return Double.NaN;
                y += up;
            }
            for (int n = 0; n < 32 && free(walk, x, y - 1 / 16., z); n++) y -= 1 / 16.;
        }
        return y;
    }

    /** By the game's own rule, in buildings of every use. */
    @Test void seatsKeepTheirShape() {
        int sofas = 0, seats = 0;
        List<String> changed = new ArrayList<>();
        for (CityUse use : CityUse.values()) for (int seed = 0; seed < 150; seed++) {
            CityBuilding b = shape(use, seed);
            Storeys storeys = b.entered ? b.rooms().storeys : null;
            if (storeys == null) continue;
            BlockGetter view = new BlockGetter() {
                @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos at) { return null; }
                @Override public BlockState getBlockState(BlockPos at) {
                    CityBuilding.Slice s = b.sample(at.getX() + .5, at.getZ() + .5, 1);
                    return s == null ? Blocks.AIR.defaultBlockState() : s.state(at.getY(), 1, CitySampling.NEAR);
                }
                @Override public net.minecraft.world.level.material.FluidState getFluidState(BlockPos at) { return getBlockState(at).getFluidState(); }
                @Override public int getHeight() { return 384; }
                @Override public int getMinBuildHeight() { return -64; }
            };
            for (int f = 0; f < storeys.floors(); f++) for (int z = (int) b.minZ - 1; z < b.maxZ + 1; z++) for (int x = (int) b.minX - 1; x < b.maxX + 1; x++) {
                int cell = storeys.at(x, storeys.base(f) + 1, z);
                if (cell == Storeys.NOT_INSIDE || !CityInteriorTest.seat(cell)) continue;
                seats++;
                if (HomeCell.furniture(cell).name().endsWith("SOFA")) sofas++;
                if (!CityInteriorTest.stays(view, new BlockPos(x, b.bottom() + storeys.base(f) + 1, z))) changed.add(use + " " + seed + " " + storeys.use(f) + " " + HomeCell.furniture(cell) + " at " + x + ", " + f + ", " + z);
            }
        }
        System.out.println(sofas + " blocks of sofas of " + seats + " seats in other buildings");
        assertTrue(sofas > 1000, sofas + " blocks of sofas");
        assertEquals(List.of(), changed, changed.size() + " seats");
    }

    /** A neighbor that starts higher on a slope stands on a foundation, and that goes down through what this one would have for rooms. */
    @Test void aFoundationUpTheSlopeTakesTheRoomsItGoesThrough() {
        for (int rise : new int[]{3, 6, 11, 30}) {
            Town town = new Town();
            town.edge = 40;
            town.rise = rise;
            CityBuilding low = town.add(50, CityUse.OFFICE, 20, box(0, 0, 32, 20)), high = town.add(51, CityUse.OFFICE, 20, box(26, 0, 40, 20));
            assertEquals(low.bottom() + rise, high.bottom());
            Storeys storeys = low.rooms().storeys;
            assertNotNull(storeys);
            int inside = 0;
            for (int y = 0; y < storeys.base(storeys.floors()); y++) for (int z = 0; z < 20; z++) for (int x = 0; x < 32; x++) {
                if (x < 26 && storeys.at(x, y, z) != Storeys.NOT_INSIDE) inside++;
                if (x >= 26) assertEquals(Storeys.NOT_INSIDE, storeys.at(x, y, z), "a room in the foundation " + rise + " up, at " + x + ", " + y + ", " + z);
            }
            assertTrue(inside > 4000, inside + " blocks of rooms");
            assertEquals(List.of(), faults(List.of(low), true), rise + " up");
        }
    }

    /** All that an object of our own holds, without what classes and enums share. */
    private static long held(Object o, java.util.IdentityHashMap<Object, Object> known) throws Exception {
        if (o == null || o instanceof Enum || o instanceof Class || known.put(o, o) != null) return 0;
        long sum = 16;
        if (o.getClass().isArray()) {
            Class<?> of = o.getClass().getComponentType();
            int length = java.lang.reflect.Array.getLength(o);
            sum += (long) length * (of == long.class || of == double.class ? 8 : of == short.class ? 2 : of == byte.class || of == boolean.class ? 1 : 4);
            if (!of.isPrimitive()) for (Object each : (Object[]) o) sum += held(each, known);
            return sum;
        }
        if (o instanceof java.util.concurrent.atomic.AtomicReferenceArray<?> all) {
            sum += 4L * all.length();
            for (int k = 0; k < all.length(); k++) sum += held(all.get(k), known);
            return sum;
        }
        if (o instanceof java.util.BitSet bits) return sum + bits.size() / 8;
        if (o instanceof List<?> list) {
            for (Object each : list) sum += held(each, known);
            return sum;
        }
        if (!o.getClass().getName().startsWith("io.earthplatform")) return sum;
        for (var field : o.getClass().getDeclaredFields()) if ((field.getModifiers() & java.lang.reflect.Modifier.STATIC) == 0) {
            sum += field.getType() == long.class || field.getType() == double.class ? 8 : 4;
            if (field.getType().isPrimitive()) continue;
            field.setAccessible(true);
            sum += held(field.get(o), known);
        }
        return sum;
    }

    /** Over where a stairwell ends there are rooms like all others, with a whole floor and the lamps of the storey below in it. */
    @Test void nothingIsLeftOfAStairwellOverItsEnd() {
        Town town = new Town();
        CityBuilding b = town.add(22, CityUse.OFFICE, 40, box(0, 0, 60, 40));
        var all = CityIndoors.of(b).premises();
        int lamps = 0;
        // Eight blocks up, which is two storeys.
        for (int from = 6; from < 50; from += 4) for (int row = 6; row < 30; row += 3) {
        var shaft = new io.earthplatform.minecraft.cubic.earth.rooms.Shaft(from, row, Side.EAST, false);
        if (!shaft.apart(all.shafts().getFirst())) continue;
        Storeys storeys = new Storeys(new Premises(all.minX(), all.minZ(), all.width(), all.depth(), all.seed(), all.tiers(), all.tier(), all.glass(), all.heights(), all.uses(), all.frame(),
                List.of(all.shafts().getFirst(), shaft), new int[]{0, 8}, 0, all.ways(), all.lifts()));
        for (int f = 0; f < storeys.floors(); f++) for (int c = 0; c < 8; c++) {
            int x = shaft.cellX(c), z = shaft.cellZ(c);
            assertEquals(f < 2, storeys.stairwell(x, f, z), "storey " + f);
            assertTrue(storeys.stairwell(all.shafts().getFirst().cellX(c), f, all.shafts().getFirst().cellZ(c)));
            if (f < 2) continue;
            int lamp = storeys.at(x, storeys.base(f + 1) - 1, z);
            if (lamp == HomeCell.AIR || HomeCell.element(lamp) != Element.LIGHT || f + 1 == storeys.floors()) continue;
            lamps++;
            assertEquals(Mount.INSET, HomeCell.mount(lamp), "a lamp over the stairs on storey " + f);
        }
        }
        assertTrue(lamps > 0, lamps + " lamps over the end of the stairs");
    }

    /** A flight that ends half way up does not keep the storeys over it from sharing their plans. */
    @Test void storeysOverShortStairsStillShareTheirPlans() {
        Town town = new Town();
        Building wing = new Building(20, List.of(box(0, 0, 60, 40)), 100, 0, "", null, CityUse.OFFICE);
        Building plain = new Building(21, List.of(box(200, 0, 60, 40)), 100, 0, "", null, CityUse.OFFICE);
        town.buildings.addAll(List.of(wing, plain));
        long[] bytes = new long[2];
        for (int k = 0; k < 2; k++) {
            CityBuilding b = town.building(town.buildings.get(k), 1234);
            Storeys given = b.rooms().storeys;
            var all = CityIndoors.of(b).premises();
            // A second stairwell in a corner that leads up to the twelfth block only.
            if (k == 0) all = new io.earthplatform.minecraft.cubic.earth.rooms.Premises(all.minX(), all.minZ(), all.width(), all.depth(), all.seed(), all.tiers(), all.tier(), all.glass(), all.heights(), all.uses(), all.frame(),
                    List.of(all.shafts().getFirst(), new io.earthplatform.minecraft.cubic.earth.rooms.Shaft(8, 8, Side.EAST, false)), new int[]{0, 12}, 0, all.ways(), all.lifts());
            Storeys storeys = new Storeys(all);
            assertEquals(given.floors(), storeys.floors());
            for (int y = 0; y < storeys.base(storeys.floors()); y++) storeys.at(all.minX() + 30, y, all.minZ() + 20);
            storeys.plan(all.minX(), all.minZ(), all.minX() + 70, all.minZ() + 50, 0, 100, true);
            bytes[k] = storeys.bytes();
        }
        assertTrue(bytes[0] < 1.8 * bytes[1], bytes[0] + " bytes with a short flight, " + bytes[1] + " without");
    }
}

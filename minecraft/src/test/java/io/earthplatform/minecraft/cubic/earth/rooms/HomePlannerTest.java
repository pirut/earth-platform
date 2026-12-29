package io.earthplatform.minecraft.cubic.earth.rooms;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class HomePlannerTest {
    private static final List<HomeFixture> HOMES = HomeFixture.homes(720);
    private static final List<HomePlan> PLANS = HOMES.stream().map(home -> HomePlanner.plan(home.shape())).toList();

    private interface Visit { void block(int x, int f, int h, int z, int cell); }

    private static void each(HomeShape s, HomePlan plan, Visit visit) {
        for (int f = 0; f < plan.floors(); f++) for (int h = 0; h < plan.floorHeight(f); h++)
            for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++)
                visit.block(x, f, h, z, plan.at(x, f, h, z));
    }

    private static HomePlan plan(HomeFixture home) { return PLANS.get(home.index()); }

    private static List<HomeFixture> planned() {
        List<HomeFixture> planned = new ArrayList<>();
        for (HomeFixture home : HOMES) if (plan(home).furnished()) planned.add(home);
        return planned;
    }

    @Test
    void nearlyEveryHomeCanBeWalkedFromTheStreetToEveryFloor() {
        Map<String, int[]> groups = new TreeMap<>();
        Map<HomePlan.Reason, Integer> reasons = new EnumMap<>(HomePlan.Reason.class);
        int planned = 0, good = 0;
        double least = 1, sum = 0, walls = 0, buried = 0;
        List<String> bad = new ArrayList<>();
        for (HomeFixture home : HOMES) {
            HomePlan plan = plan(home);
            reasons.merge(plan.reason(), 1, Integer::sum);
            int[] kind = groups.computeIfAbsent(home.kind(), k -> new int[3]);
            int[] floors = groups.computeIfAbsent(home.shape().floors() + " floors", k -> new int[3]);
            kind[0]++;
            floors[0]++;
            if (!plan.furnished()) continue;
            planned++;
            kind[1]++;
            floors[1]++;
            HomeWalk walk = new HomeWalk(home.shape(), plan);
            double worst = 1;
            for (int f = 0; f < plan.floors(); f++) worst = Math.min(worst, walk.reached[f] / (double) Math.max(1, walk.walkable[f]));
            least = Math.min(least, worst);
            sum += worst;
            if (walk.passes(.9)) {
                good++;
                kind[2]++;
                floors[2]++;
            } else bad.add(home.name() + " " + Arrays.toString(walk.reached) + " of " + Arrays.toString(walk.walkable));
            int[] solid = new int[3];
            each(home.shape(), plan, (x, f, h, z, cell) -> {
                if (h != 1 || !home.shape().inside(x, z)) return;
                solid[0]++;
                if (HomeCell.element(cell) != Element.WALL) return;
                solid[1]++;
                // Space that was given up shows as wall with nothing but wall round it.
                boolean enclosed = true;
                for (Side s : Side.values()) if (home.shape().inside(x + s.dx, z + s.dz)
                        && HomeCell.element(plan.at(x + s.dx, f, 1, z + s.dz)) != Element.WALL) enclosed = false;
                if (enclosed) solid[2]++;
            });
            walls += solid[1] / (double) solid[0];
            buried += solid[2] / (double) solid[0];
        }
        System.out.printf("Homes: %d tried, %d furnished, %d walkable (%.2f%%). Worst floor reached: least %.3f, mean %.4f. Inner walls take %.1f%% of the floor, of which %.2f%% is space filled in.%n",
                HOMES.size(), planned, good, 100.0 * good / planned, least, sum / planned, 100 * walls / planned, 100 * buried / planned);
        assertTrue(buried < .02 * planned);
        groups.forEach((name, n) -> System.out.printf("  %-10s %d tried, %d furnished, %d walkable%n", name, n[0], n[1], n[2]));
        System.out.println("  results " + reasons + (bad.isEmpty() ? "" : " failed " + bad.subList(0, Math.min(5, bad.size()))));
        assertTrue(planned >= 500, "furnished only " + planned);
        assertTrue(good >= .95 * planned, good + " of " + planned);
    }

    @Test
    void everyPieceIsWholeWhenReadOneCubeAtATimeInAnyOrder() {
        Random random = new Random(5);
        int pieces = 0;
        for (HomeFixture home : planned()) {
            HomeShape s = home.shape();
            HomePlan plan = plan(home);
            int[] base = new int[plan.floors() + 1];
            for (int f = 0; f < plan.floors(); f++) base[f + 1] = base[f] + plan.floorHeight(f);
            List<int[]> cubes = new ArrayList<>();
            for (int cx = s.minX >> 4; cx <= s.minX + s.width >> 4; cx++) for (int cz = s.minZ >> 4; cz <= s.minZ + s.depth >> 4; cz++)
                for (int cy = 0; cy <= base[plan.floors()] >> 4; cy++) cubes.add(new int[]{cx, cy, cz});
            Collections.shuffle(cubes, random);
            // Each part names its own piece, so two pieces can neither share a part nor miss one.
            Map<List<Object>, Set<Integer>> parts = new HashMap<>();
            for (int[] cube : cubes) for (int i = 0; i < 4096; i++) {
                int x = cube[0] * 16 + (i & 15), y = cube[1] * 16 + (i >> 8), z = cube[2] * 16 + (i >> 4 & 15), f = 0;
                while (f < plan.floors() && y >= base[f + 1]) f++;
                int cell = plan.at(x, f, y - base[Math.min(f, plan.floors())], z);
                if (HomeCell.element(cell) != Element.FURNITURE) continue;
                Furniture kind = HomeCell.furniture(cell);
                Side facing = HomeCell.facing(cell);
                int part = HomeCell.part(cell);
                assertTrue(part < kind.parts());
                assertTrue(s.inside(x, z), "furniture in a wall");
                List<Object> piece = List.of(kind, facing, x - kind.partX(facing, part), y - kind.partY(part), z - kind.partZ(facing, part));
                assertTrue(parts.computeIfAbsent(piece, k -> new HashSet<>()).add(part), home.name() + " doubled " + piece);
            }
            for (var piece : parts.entrySet())
                assertEquals(((Furniture) piece.getKey().getFirst()).parts(), piece.getValue().size(), home.name() + " split " + piece.getKey());
            pieces += parts.size();
        }
        System.out.println("Whole pieces of furniture: " + pieces);
        assertTrue(pieces > 5000);
    }

    @Test
    void furnitureKeepsClearOfDoorsStairsAndWindows() {
        for (HomeFixture home : planned()) {
            HomeShape s = home.shape();
            HomePlan plan = plan(home);
            int[] fronts = new int[1];
            each(s, plan, (x, f, h, z, cell) -> {
                Element e = HomeCell.element(cell);
                String where = home.name() + " floor " + f + " at " + x + ", " + h + ", " + z;
                if (e == Element.DOOR) {
                    Side side = HomeCell.facing(cell);
                    assertEquals(h == 2, HomeCell.upperHalf(cell));
                    int other = plan.at(x, f, 3 - h, z);
                    assertEquals(Element.DOOR, HomeCell.element(other), where);
                    assertEquals(side, HomeCell.facing(other));
                    assertEquals(HomeCell.hingeRight(cell), HomeCell.hingeRight(other));
                    assertTrue(HomeCell.passable(plan.at(x + side.dx, f, h, z + side.dz)) && s.inside(x + side.dx, z + side.dz), where + " blocked");
                    if (HomeCell.frontDoor(cell)) {
                        if (h == 1) fronts[0]++;
                        assertEquals(0, f);
                        assertTrue(s.outerWall(x, z));
                        int n = 1;
                        while (HomeCell.element(plan.at(x - side.dx * n, f, h, z - side.dz * n)) == Element.PASSAGE) n++;
                        assertFalse(s.inside(x - side.dx * n, z - side.dz * n) || s.outerWall(x - side.dx * n, z - side.dz * n), where + " leads nowhere");
                    } else {
                        assertTrue(s.inside(x, z) && s.inside(x - side.dx, z - side.dz));
                        assertTrue(HomeCell.passable(plan.at(x - side.dx, f, h, z - side.dz)), where + " blocked");
                    }
                } else if (e == Element.STAIR) {
                    Side side = HomeCell.facing(cell);
                    int up = h == 0 ? f : f + (h + 1) / plan.floorHeight(f), nextH = h == 0 ? 0 : (h + 1) % plan.floorHeight(f);
                    if (h == 0) {
                        assertTrue(s.inside(x + side.dx, z + side.dz), where + " opens into the outer wall");
                        for (int k = 1; k <= 2; k++) assertTrue(HomeCell.passable(plan.at(x + side.dx, f, k, z + side.dz)), where + " opens into a wall");
                    } else assertEquals(Element.STAIR, HomeCell.element(plan.at(x + side.dx, up, nextH, z + side.dz)), where + " has no next step");
                } else if (e == Element.OPENING) {
                    assertEquals(0, h);
                    for (Side side : Side.values()) {
                        Room beside = plan.room(x + side.dx, f, z + side.dz);
                        assertTrue(beside == null || beside == Room.LANDING || beside == Room.BEDROOM, where + " leaves the " + beside + " open to the stairs");
                    }
                } else if (e == Element.FURNITURE && HomeCell.furniture(cell).tall()) {
                    for (Side side : Side.values()) assertFalse(s.window(x + side.dx, f, z + side.dz), where + " covers a window");
                } else if (e == Element.LIGHT && HomeCell.mount(cell) == Mount.TABLE) {
                    int below = plan.at(x, f, h - 1, z);
                    assertTrue(HomeCell.element(below) == Element.FURNITURE && !HomeCell.furniture(below).tall(), where + " floats");
                } else if (e == Element.LIGHT && HomeCell.mount(cell) == Mount.WALL) {
                    Side side = HomeCell.facing(cell);
                    int bx = x - side.dx, bz = z - side.dz;
                    assertFalse(s.window(bx, f, bz), where + " hangs on glass");
                    assertTrue(s.outerWall(bx, bz) ? HomeCell.element(plan.at(bx, f, h, bz)) == Element.EMPTY
                            : HomeCell.element(plan.at(bx, f, h, bz)) == Element.WALL, where + " hangs on nothing");
                } else if (e == Element.LIGHT) assertTrue(h >= 3);
                if (e != Element.EMPTY && e != Element.DOOR && e != Element.PASSAGE) assertTrue(s.inside(x, z), where + " is outside");
            });
            assertEquals(1, fronts[0], home.name());
        }
    }

    @Test
    void homesHaveTheRoomsAndFurnitureOfHomes() {
        List<HomeFixture> planned = planned();
        int bed = 0, bath = 0, kitchen = 0, lounge = 0, table = 0, upstairs = 0, tall = 0, entities = 0, dark = 0, rooms = 0;
        for (HomeFixture home : planned) {
            HomePlan plan = plan(home);
            Set<Furniture> kinds = new HashSet<>();
            Set<Room> ground = new HashSet<>();
            boolean[] sleeps = {false};
            int[] count = {0};
            each(home.shape(), plan, (x, f, h, z, cell) -> {
                if (HomeCell.element(cell) == Element.FURNITURE) {
                    kinds.add(HomeCell.furniture(cell));
                    if (f > 0 && HomeCell.furniture(cell) == Furniture.BED) sleeps[0] = true;
                }
                if (HomeCell.blockEntity(cell)) count[0]++;
                if (h == 1 && f == 0 && plan.room(x, f, z) != null) ground.add(plan.room(x, f, z));
            });
            assertEquals(count[0], plan.blockEntities());
            entities += count[0];
            if (kinds.contains(Furniture.BED)) bed++;
            if (kinds.contains(Furniture.TOILET)) bath++;
            if (kinds.contains(Furniture.SINK) && kinds.contains(Furniture.STOVE)) kitchen++;
            if (kinds.contains(Furniture.CHAIR) && (kinds.contains(Furniture.TABLE) || kinds.contains(Furniture.BIG_TABLE) || kinds.contains(Furniture.SMALL_TABLE))) table++;
            if (ground.stream().anyMatch(Room::lounge)) lounge++;
            if (plan.floors() > 1) {
                tall++;
                if (sleeps[0]) upstairs++;
            }
            int[] lit = lights(home.shape(), plan);
            rooms += lit[0];
            dark += lit[0] - lit[1];
        }
        int n = planned.size();
        System.out.printf("Of %d homes: bed %d, toilet %d, sink and stove %d, living room %d, table and chairs %d; %d of %d with upper floors sleep upstairs; %.1f block entities each; %d of %d rooms without a light%n",
                n, bed, bath, kitchen, lounge, table, upstairs, tall, entities / (double) n, dark, rooms);
        assertTrue(bed >= .97 * n && bath >= .95 * n && kitchen >= .97 * n && lounge >= .97 * n && table >= .9 * n && upstairs >= .97 * tall);
        assertTrue(dark <= .01 * rooms);
    }

    /** Counts the rooms, and those with a light of their own. */
    private static int[] lights(HomeShape s, HomePlan plan) {
        int[] result = new int[2];
        Set<List<Integer>> seen = new HashSet<>();
        for (int f = 0; f < plan.floors(); f++) for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
            if (plan.room(x, f, z) == null || !seen.add(List.of(x, f, z))) continue;
            List<int[]> queue = new ArrayList<>(List.of(new int[]{x, z}));
            boolean lit = false;
            for (int i = 0; i < queue.size(); i++) {
                int[] at = queue.get(i);
                for (int h = 1; h < plan.floorHeight(f); h++) lit |= HomeCell.element(plan.at(at[0], f, h, at[1])) == Element.LIGHT;
                for (Side side : Side.values())
                    if (plan.room(at[0] + side.dx, f, at[1] + side.dz) != null && seen.add(List.of(at[0] + side.dx, f, at[1] + side.dz)))
                        queue.add(new int[]{at[0] + side.dx, at[1] + side.dz});
            }
            result[0]++;
            if (lit) result[1]++;
        }
        return result;
    }

    private static int print(HomeShape s, HomePlan plan) {
        int[] hash = {plan.reason().ordinal()};
        each(s, plan, (x, f, h, z, cell) -> {
            Room room = plan.room(x, f, z);
            hash[0] = (hash[0] * 31 + cell) * 31 + (room == null ? -1 : room.ordinal());
        });
        return hash[0];
    }

    @Test
    void theSameHomeIsTheSameOnEveryThread() {
        int[] once = HOMES.stream().mapToInt(h -> print(h.shape(), plan(h))).toArray();
        int[] again = IntStream.range(0, HOMES.size()).parallel().map(i -> print(HOMES.get(i).shape(), HomePlanner.plan(HOMES.get(i).shape()))).toArray();
        assertArrayEquals(once, again);
    }

    @Test
    void aStreetOfEqualHousesHasDifferentRooms() {
        Set<Integer> whole = new HashSet<>(), walls = new HashSet<>();
        for (int i = 0; i < 40; i++) {
            // The outline is the same for all; only the seed's high bits differ.
            HomeShape s = HomeFixture.of("terrace", HomeFixture.rectangle(8, 12), 0, 1, true, 3, (long) i << 8, 3, 3).shape();
            HomePlan plan = HomePlanner.plan(s);
            assertTrue(plan.furnished());
            whole.add(print(s, plan));
            int[] hash = {0};
            each(s, plan, (x, f, h, z, cell) -> hash[0] = hash[0] * 31
                    + (HomeCell.element(cell) == Element.WALL || HomeCell.element(cell) == Element.STAIR ? cell : 0));
            walls.add(hash[0]);
        }
        System.out.println("40 equal terraced houses: " + whole.size() + " different interiors, " + walls.size() + " different wall and stair layouts");
        assertEquals(40, whole.size());
        assertTrue(walls.size() >= 20);
    }

    @Test
    void shapesThatAreNoHomeStayOpenPlanAndNeverThrow() {
        Random random = new Random(77);
        Map<HomePlan.Reason, Integer> reasons = new EnumMap<>(HomePlan.Reason.class);
        for (int i = 0; i < 6000; i++) {
            int w = random.nextInt(24), d = random.nextInt(24), mode = random.nextInt(4);
            HomeShape.Builder b = new HomeShape.Builder(random.nextInt(4000) - 2000, random.nextInt(4000) - 2000, w, d).seed(random.nextLong())
                    .use(HomeUse.values()[random.nextInt(12) == 0 ? 2 : random.nextInt(2)]);
            HomeShape empty = b.build();
            double fill = mode == 0 ? random.nextDouble() : .9 + random.nextDouble() * .1;
            // Scattered blocks, solid blocks without any wall in the box, and rings with a courtyard.
            for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
                boolean rim = mode != 1 && (x == 0 || z == 0 || x == w - 1 || z == d - 1);
                boolean court = mode == 3 && Math.abs(x - w / 2) < 3 && Math.abs(z - d / 2) < 3;
                if (!rim && !court && random.nextDouble() < fill) b.inside(empty.minX + x, empty.minZ + z);
                if (random.nextInt(5) == 0) b.window(empty.minX + x, empty.minZ + z);
                if (z == 0) b.street(empty.minX + x, empty.minZ + z);
            }
            int[] heights = new int[random.nextInt(10) == 0 ? random.nextInt(12) : 1 + random.nextInt(4)];
            for (int f = 0; f < heights.length; f++) heights[f] = random.nextInt(60) == 0 ? random.nextInt(14) - 3 : 3 + random.nextInt(3);
            HomeShape shape = b.floors(heights).build();
            HomePlan plan = assertDoesNotThrow(() -> HomePlanner.plan(shape));
            reasons.merge(plan.reason(), 1, Integer::sum);
            each(shape, plan, (x, f, h, z, cell) -> {
                Element e = HomeCell.element(cell);
                if (!plan.furnished()) assertTrue(e == Element.EMPTY || e == Element.LIGHT || e == Element.DOOR || e == Element.PASSAGE);
            });
            if (plan.furnished()) assertTrue(new HomeWalk(shape, plan).passes(.9), "unreachable rooms in random shape " + i);
            assertEquals(0, plan.at(shape.minX - 1, 0, 1, shape.minZ));
            assertEquals(0, plan.at(shape.minX, -1, 1, shape.minZ));
            assertEquals(0, plan.at(shape.minX, 99, 1, shape.minZ));
        }
        System.out.println("6000 random shapes: " + reasons);
        for (HomePlan.Reason reason : HomePlan.Reason.values()) if (reason != HomePlan.Reason.TOO_LARGE) assertTrue(reasons.containsKey(reason), reason.name());
        HomeShape.Builder big = new HomeShape.Builder(0, 0, 40, 40).floors(3);
        for (int z = 1; z < 39; z++) for (int x = 1; x < 39; x++) big.inside(x, z);
        assertEquals(HomePlan.Reason.TOO_LARGE, HomePlanner.plan(big.build()).reason());
        // Very long rows, which take the most cuts.
        for (int i = 0; i < 400; i++) {
            HomeShape.Builder row = new HomeShape.Builder(0, 0, 222, 6).floors(3, 3).seed(i);
            for (int z = 1; z < 5; z++) for (int x = 1; x < 221; x++) row.inside(x, z);
            HomeShape shape = row.build();
            HomePlan plan = assertDoesNotThrow(() -> HomePlanner.plan(shape));
            if (plan.furnished()) assertTrue(new HomeWalk(shape, plan).passes(.9));
        }
        HomeShape.Builder vast = new HomeShape.Builder(0, 0, 600, 600).floors(3).inside(9, 9);
        assertEquals(0, HomePlanner.plan(vast.build()).floors());
    }

    @Test
    void planningIsQuickAndPlansAreSmall() {
        for (int warm = 0; warm < 4; warm++) for (HomeFixture home : HOMES) HomePlanner.plan(home.shape());
        long[] nanos = new long[HOMES.size() * 4];
        List<Integer> bytes = new ArrayList<>();
        for (int i = 0; i < nanos.length; i++) {
            HomeShape shape = HOMES.get(i % HOMES.size()).shape();
            long start = System.nanoTime();
            HomePlan plan = HomePlanner.plan(shape);
            nanos[i] = System.nanoTime() - start;
            if (i < HOMES.size()) bytes.add(plan.bytes());
        }
        Arrays.sort(nanos);
        Collections.sort(bytes);
        double median = nanos[nanos.length / 2] / 1e6;
        System.out.printf("Planning: median %.3f ms, p99 %.3f ms, most %.3f ms. Plan size: median %d bytes, p99 %d, most %d%n", median,
                nanos[nanos.length * 99 / 100] / 1e6, nanos[nanos.length - 1] / 1e6,
                bytes.get(bytes.size() / 2), bytes.get(bytes.size() * 99 / 100), bytes.getLast());
        // Loose, because shared build machines stall. The printed numbers are the ones to read.
        assertTrue(median < 5, "median " + median + " ms");
        assertTrue(bytes.getLast() < 40_000);
    }

    @Test
    void drawsFloorPlans(@TempDir Path temp) throws Exception {
        // Set EARTH_HOME_PLANS to a folder to keep the pictures.
        String keep = System.getenv("EARTH_HOME_PLANS");
        Path folder = keep == null ? temp : Path.of(keep);
        HomePlanPictures.main(new String[]{folder.toString()});
        for (int i = 1; i <= 3; i++) {
            BufferedImage image = ImageIO.read(folder.resolve("home-plans-" + i + ".png").toFile());
            assertTrue(image.getWidth() > 300 && Files.size(folder.resolve("home-plans-" + i + ".png")) < 100_000);
        }
    }
}

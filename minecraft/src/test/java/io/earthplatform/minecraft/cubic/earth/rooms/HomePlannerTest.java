package io.earthplatform.minecraft.cubic.earth.rooms;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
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
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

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

    /** The same homes as the next step will hand them over: with nothing marked but the entry the shell leaves open. */
    private static final List<HomeFixture> ENTRY_HOMES = HomeFixture.homes(720, HomeFixture.Marks.ENTRY);
    private static final List<HomePlan> ENTRY_PLANS = ENTRY_HOMES.stream().map(home -> HomePlanner.plan(home.shape())).toList();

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
        double least = 1, sum = 0, walls = 0, buried = 0, idle = 0, mostWall = 0, mostBuried = 0, mostIdle = 0, mostInHome = 0;
        String worstFloor = "";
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
            int inside = 0, wall = 0, lost = 0, useless = 0;
            for (int f = 0; f < plan.floors(); f++) {
                HomeSurvey floor = new HomeSurvey(home.shape(), plan, f);
                inside += floor.inside;
                wall += floor.walls;
                lost += floor.buried;
                useless += floor.idle;
                double share = floor.buried / (double) floor.inside;
                if (share > mostBuried) {
                    mostBuried = share;
                    worstFloor = home.name() + " floor " + f + ", " + floor.buried + " of " + floor.inside + " blocks";
                }
                mostWall = Math.max(mostWall, floor.walls / (double) floor.inside);
                mostIdle = Math.max(mostIdle, floor.idle / (double) floor.inside);
            }
            walls += wall / (double) inside;
            buried += lost / (double) inside;
            idle += useless / (double) inside;
            mostInHome = Math.max(mostInHome, lost / (double) inside);
        }
        System.out.printf("Homes: %d tried, %d furnished, %d walkable (%.2f%%). Worst floor reached: least %.3f, mean %.4f. Inner walls take %.1f%% of the floor, of which %.2f%% is space filled in.%n",
                HOMES.size(), planned, good, 100.0 * good / planned, least, sum / planned, 100 * walls / planned, 100 * buried / planned);
        System.out.printf("  filled in: at most %.1f%% of a home and %.1f%% of a floor (%s). Wall that parts nothing: %.2f%%, at most %.1f%% of a floor. All inner walls: at most %.1f%% of a floor%n",
                100 * mostInHome, 100 * mostBuried, worstFloor, 100 * idle / planned, 100 * mostIdle, 100 * mostWall);
        assertTrue(buried < .01 * planned);
        assertTrue(mostInHome <= .06 && mostBuried <= .08, "a home gives up " + mostInHome + ", a floor " + mostBuried);
        assertTrue(mostIdle <= .16 && mostWall <= .4, "idle " + mostIdle + ", walls " + mostWall);
        groups.forEach((name, n) -> System.out.printf("  %-10s %d tried, %d furnished, %d walkable%n", name, n[0], n[1], n[2]));
        System.out.println("  results " + reasons + (bad.isEmpty() ? "" : " failed " + bad.subList(0, Math.min(5, bad.size()))));
        assertTrue(planned >= 695, "furnished only " + planned);
        assertTrue(good >= .99 * planned, good + " of " + planned);
    }

    @Test
    void everyPieceIsWholeWhenReadOneCubeAtATimeInAnyOrder() {
        Random random = new Random(5);
        int pieces = 0;
        int doors = 0, across = 0, gaps = 0;
        // With the floor block at 14 the lower half of a door is the last block of one cube and the upper half the first of the next.
        for (int ground : new int[]{0, 14}) for (HomeFixture home : HOMES) {
            HomeShape s = home.shape();
            HomePlan plan = plan(home);
            int[] base = new int[plan.floors() + 1];
            base[0] = ground;
            for (int f = 0; f < plan.floors(); f++) base[f + 1] = base[f] + plan.floorHeight(f);
            List<int[]> cubes = new ArrayList<>();
            for (int cx = s.minX >> 4; cx <= s.minX + s.width >> 4; cx++) for (int cz = s.minZ >> 4; cz <= s.minZ + s.depth >> 4; cz++)
                for (int cy = 0; cy <= base[plan.floors()] >> 4; cy++) cubes.add(new int[]{cx, cy, cz});
            Collections.shuffle(cubes, random);
            // Each part names its own piece, so two pieces can neither share a part nor miss one.
            Map<List<Object>, Set<Integer>> parts = new HashMap<>();
            // Walls outside the home: gaps beside the front door, closed on the ground floor at foot and head height.
            Set<List<Integer>> walls = new HashSet<>(), expected = new HashSet<>();
            for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) for (int h = 1; h <= 2; h++)
                if (plan.floors() > 0 && !s.inside(x, z) && !home.walls().contains(List.of(x, z)) && besideFrontDoor(plan, x, 0, h, z)) expected.add(List.of(x, ground + h, z));
            for (int[] cube : cubes) for (int i = 0; i < 4096; i++) {
                int x = cube[0] * 16 + (i & 15), y = cube[1] * 16 + (i >> 8), z = cube[2] * 16 + (i >> 4 & 15), f = 0;
                while (f < plan.floors() && y >= base[f + 1]) f++;
                if (y < ground) continue;
                int cell = plan.at(x, f, y - base[Math.min(f, plan.floors())], z);
                if ((HomeCell.element(cell) == Element.WALL || HomeCell.element(cell) == Element.GLASS) && !s.inside(x, z)) walls.add(List.of(x, y, z));
                if (HomeCell.element(cell) == Element.DOOR) {
                    int upper = HomeCell.upperHalf(cell) ? 1 : 0;
                    List<Object> door = List.of("door", HomeCell.facing(cell), HomeCell.hingeRight(cell), HomeCell.frontDoor(cell), x, y - upper, z);
                    assertTrue(parts.computeIfAbsent(door, k -> new HashSet<>()).add(upper), home.name() + " doubled " + door);
                }
                if (HomeCell.element(cell) != Element.FURNITURE) continue;
                Furniture kind = HomeCell.furniture(cell);
                Side facing = HomeCell.facing(cell);
                int part = HomeCell.part(cell);
                assertTrue(part < kind.parts());
                assertTrue(s.inside(x, z), "furniture in a wall");
                List<Object> piece = List.of(kind, facing, x - kind.partX(facing, part), y - kind.partY(part), z - kind.partZ(facing, part));
                assertTrue(parts.computeIfAbsent(piece, k -> new HashSet<>()).add(part), home.name() + " doubled " + piece);
            }
            if (ground == 0) gaps += expected.size() / 2;
            assertEquals(expected, walls, home.name() + " reads the walls round its door differently cube by cube");
            for (var piece : parts.entrySet()) {
                boolean door = piece.getKey().getFirst().equals("door");
                if (door) doors++; else pieces++;
                if (!door && ((Furniture) piece.getKey().getFirst()).walkable()) {
                    // A low table and what stands round it stand on the rug, which is all there otherwise.
                    Furniture rug = (Furniture) piece.getKey().getFirst();
                    Side way = (Side) piece.getKey().get(1);
                    int rx = (int) piece.getKey().get(2), rz = (int) piece.getKey().get(4), on = 0;
                    while (base[on] + 1 != (int) piece.getKey().get(3)) on++;
                    for (int part = 0; part < rug.parts(); part++) if (!piece.getValue().contains(part)) {
                        int over = plan.at(rx + rug.partX(way, part), on, 1, rz + rug.partZ(way, part));
                        assertTrue(HomeCell.element(over) == Element.FURNITURE && !HomeCell.furniture(over).walkable(), home.name() + " tore " + piece.getKey());
                    }
                    assertTrue(piece.getValue().size() * 3 >= rug.parts() * 2, home.name() + " hid " + piece.getKey());
                    continue;
                }
                assertEquals(door ? 2 : ((Furniture) piece.getKey().getFirst()).parts(), piece.getValue().size(), home.name() + " split " + piece.getKey());
                if (door && ground == 14 && (int) piece.getKey().get(5) == 15) across++;
            }
        }
        System.out.println("Whole over both heights: " + pieces + " pieces of furniture and " + doors + " doors, " + across + " of the doors cut by a cube border; " + gaps + " gaps closed beside front doors");
        assertTrue(pieces > 10000 && doors > 5000 && across > 1000);
    }

    /** Pieces built from blocks a lamp can stand on. Written out here, not asked of the planner. */
    private static final Set<Furniture> FLAT_TOPS = EnumSet.of(Furniture.NIGHTSTAND, Furniture.DRESSER, Furniture.DESK, Furniture.SMALL_TABLE,
            Furniture.TABLE, Furniture.BIG_TABLE, Furniture.COUNTER);
    private static final Set<Furniture> TABLES = EnumSet.of(Furniture.SMALL_TABLE, Furniture.TABLE, Furniture.BIG_TABLE);

    /** An upper floor as large as a flat has several bedrooms, and what is large all the same has things to do in every part of it. */
    @Test
    void largeBedroomsAndLandingsAreNoEmptyHalls() {
        int rooms = 0, large = 0;
        double sum = 0;
        for (int seed = 0; seed < 160; seed++) {
            double w = 11 + seed % 8, d = 10 + seed / 8 % 5;
            HomeFixture home = HomeFixture.of("detached", HomeFixture.rectangle(w, d), seed % 3 == 0 ? 20 : 0, 1, false, 3, seed * 77L + 5, 4, 4);
            HomePlan plan = HomePlanner.plan(home.shape());
            if (!plan.furnished()) continue;
            HomeShape s = home.shape();
            for (int f = 1; f < plan.floors(); f++) {
                java.util.Set<Long> known = new java.util.HashSet<>();
                for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
                    Room room = plan.room(x, f, z);
                    if (room != Room.BEDROOM && room != Room.LANDING || !known.add(x * 10000L + z)) continue;
                    java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>(List.of(new int[]{x, z}));
                    int area = 0, used = 0;
                    while (!queue.isEmpty()) {
                        int[] at = queue.remove();
                        area++;
                        int cell = plan.at(at[0], f, 1, at[1]);
                        if (HomeCell.element(cell) == Element.FURNITURE && !HomeCell.furniture(cell).walkable()) used++;
                        for (Side side : Side.values()) if (plan.room(at[0] + side.dx, f, at[1] + side.dz) == room && HomeCell.element(plan.at(at[0] + side.dx, f, 1, at[1] + side.dz)) != Element.WALL
                                && known.add((at[0] + side.dx) * 10000L + at[1] + side.dz)) queue.add(new int[]{at[0] + side.dx, at[1] + side.dz});
                    }
                    rooms++;
                    if (area < 36) continue;
                    large++;
                    sum += used / (double) area;
                    String where = room + " of " + area + " blocks in a house of " + w + " by " + d + ", " + used + " of them furniture";
                    assertTrue(used * 6 > area, where);
                    assertTrue(room != Room.BEDROOM || area < 60, where);
                }
            }
        }
        assertTrue(rooms > 400 && large > 9, rooms + " rooms, " + large + " large ones");
        assertTrue(sum / large > .3, "furniture on " + sum / large);
    }

    @Test
    void furnitureKeepsClearOfDoorsStairsAndWindows() {
        for (HomeFixture home : planned()) keepsClear(home.name(), home.shape(), plan(home));
        for (HomeFixture home : ENTRY_HOMES) if (ENTRY_PLANS.get(home.index()).furnished())
            keepsClear(home.name(), home.shape(), ENTRY_PLANS.get(home.index()));
    }

    private static void keepsClear(String name, HomeShape s, HomePlan plan) {
        {
            int[] fronts = new int[1];
            each(s, plan, (x, f, h, z, cell) -> {
                Element e = HomeCell.element(cell);
                String where = name + " floor " + f + " at " + x + ", " + h + ", " + z;
                if (e == Element.DOOR) {
                    Side side = HomeCell.facing(cell);
                    assertEquals(h == 2, HomeCell.upperHalf(cell));
                    int other = plan.at(x, f, 3 - h, z);
                    assertEquals(Element.DOOR, HomeCell.element(other), where);
                    assertEquals(side, HomeCell.facing(other));
                    assertEquals(HomeCell.hingeRight(cell), HomeCell.hingeRight(other));
                    // A front door in a thick wall may have more of the way out behind it.
                    int in = 1;
                    while (HomeCell.frontDoor(cell) && HomeCell.element(plan.at(x + side.dx * in, f, h, z + side.dz * in)) == Element.PASSAGE) in++;
                    assertTrue(HomeCell.passable(plan.at(x + side.dx * in, f, h, z + side.dz * in)) && s.inside(x + side.dx * in, z + side.dz * in), where + " blocked");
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
                    } else {
                        // The next step is straight ahead, or in winding stairs to the side, and leads the way it is reached.
                        boolean on = false;
                        for (Side to : Side.values()) {
                            int next = plan.at(x + to.dx, up, nextH, z + to.dz);
                            on |= to != side.opposite() && HomeCell.element(next) == Element.STAIR && HomeCell.facing(next) == to;
                        }
                        assertTrue(on, where + " has no next step");
                    }
                } else if (e == Element.OPENING) {
                    assertEquals(0, h);
                    for (Side side : Side.values()) {
                        Room beside = plan.room(x + side.dx, f, z + side.dz);
                        assertTrue(beside == null || beside == Room.LANDING || beside == Room.BEDROOM, where + " leaves the " + beside + " open to the stairs");
                    }
                } else if (e == Element.FURNITURE && HomeCell.furniture(cell).tall()) {
                    // Nor is a wardrobe, a fridge, a plant or a shelf in the way of somebody who comes in.
                    if (h == 1)
                        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++)
                            assertFalse(HomeCell.element(plan.at(x + dx, f, 1, z + dz)) == Element.DOOR, where + " stands beside a door");
                    for (Side side : Side.values()) assertFalse(s.window(x + side.dx, f, z + side.dz), where + " covers a window");
                } else if (e == Element.LIGHT && HomeCell.mount(cell) == Mount.TABLE) {
                    int below = plan.at(x, f, h - 1, z);
                    assertTrue(HomeCell.element(below) == Element.FURNITURE && FLAT_TOPS.contains(HomeCell.furniture(below)), where + " floats");
                } else if (e == Element.LIGHT && HomeCell.mount(cell) == Mount.WALL) {
                    Side side = HomeCell.facing(cell);
                    int bx = x - side.dx, bz = z - side.dz;
                    assertFalse(s.window(bx, f, bz), where + " hangs on glass");
                    Element back = HomeCell.element(plan.at(bx, f, h, bz));
                    assertTrue(back == Element.WALL || s.outerWall(bx, bz) && back == Element.EMPTY && (f > 0 || !s.entry(bx, bz)), where + " hangs on nothing");
                } else if (e == Element.LIGHT) assertTrue(h >= 3);
                if (e != Element.EMPTY && e != Element.DOOR && e != Element.PASSAGE && !(e == Element.WALL && s.entry(x, z)) && !((e == Element.WALL || e == Element.GLASS) && besideFrontDoor(plan, x, f, h, z)))
                    assertTrue(s.inside(x, z), where + " is outside");
                // The shell may have a column here, so the plan has to speak up for every block.
                if (s.inside(x, z) && h > 0 && h <= s.clear((z - s.minZ) * s.width + x - s.minX, f)) assertNotEquals(Element.EMPTY, e, where + " is left to the shell");
            });
            assertEquals(1, fronts[0], name);
        }
    }

    /** What is beside a door, or how large a bedroom is, costs a home nothing else. */
    @Test
    void noHomeLosesItsTableKitchenOrBathroomToTheRulesForDoorsAndBedrooms() {
        for (int i : new int[]{290, 410, 432}) assertTrue(kinds(ENTRY_HOMES.get(i), ENTRY_PLANS.get(i)).stream().anyMatch(k -> k == Furniture.TABLE || k == Furniture.BIG_TABLE || k == Furniture.SMALL_TABLE), i + " has no table");
        assertTrue(kinds(ENTRY_HOMES.get(362), ENTRY_PLANS.get(362)).containsAll(Set.of(Furniture.SINK, Furniture.STOVE)), "362 has no kitchen");
        Set<Room> rooms = EnumSet.noneOf(Room.class);
        HomeShape s = HOMES.get(599).shape();
        for (int f = 0; f < s.floors(); f++) for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) if (PLANS.get(599).room(x, f, z) != null) rooms.add(PLANS.get(599).room(x, f, z));
        assertTrue(rooms.contains(Room.BATHROOM), "599 has " + rooms);
        // The marks of this set as they are, so that the next rule does not take more unseen.
        int table = 0, sink = 0, stove = 0;
        for (int i = 0; i < ENTRY_HOMES.size(); i++) {
            Set<Furniture> kinds = kinds(ENTRY_HOMES.get(i), ENTRY_PLANS.get(i));
            if (!kinds.contains(Furniture.TABLE) && !kinds.contains(Furniture.BIG_TABLE) && !kinds.contains(Furniture.SMALL_TABLE)) table++;
            if (!kinds.contains(Furniture.SINK)) sink++;
            if (!kinds.contains(Furniture.STOVE)) stove++;
        }
        assertTrue(table == 0 && sink <= 2 && stove <= 5, table + " homes without a table, " + sink + " without a sink, " + stove + " without a stove");
    }

    /** A door beside the end of the kitchen's row moves the fridge further in, with worktop out to the door, and does not cost the kitchen its fridge. */
    @Test
    void aFridgeStandsFurtherInWhereADoorIsBesideTheEndOfTheRow() {
        Set<Furniture> row = EnumSet.of(Furniture.COUNTER, Furniture.SINK, Furniture.STOVE);
        Set<Integer> found = new java.util.TreeSet<>();
        for (int i = 0; i < ENTRY_HOMES.size(); i++) {
            HomePlan plan = ENTRY_PLANS.get(i);
            int home = i;
            each(ENTRY_HOMES.get(i).shape(), plan, (x, f, h, z, cell) -> {
                if (h != 1 || HomeCell.element(cell) != Element.FURNITURE || HomeCell.furniture(cell) != Furniture.FRIDGE) return;
                Side side = HomeCell.facing(cell), right = side.right();
                for (int way : new int[]{-1, 1}) {
                    int dx = right.dx * way, dz = right.dz * way, out = 1;
                    // The row goes on behind the fridge, and ends in worktop on this side of it.
                    if (!unit(plan.at(x - dx, f, 1, z - dz), side, row)) continue;
                    while (unit(plan.at(x + out * dx, f, 1, z + out * dz), side, EnumSet.of(Furniture.COUNTER))) out++;
                    if (out > 1 && besideADoor(plan, x + (out - 1) * dx, f, z + (out - 1) * dz)) {
                        assertFalse(besideADoor(plan, x, f, z), home + " has its fridge beside a door");
                        found.add(home);
                    }
                }
            });
        }
        assertFalse(found.isEmpty(), "in none of the homes");
    }

    private static boolean unit(int cell, Side side, Set<Furniture> kinds) {
        return HomeCell.element(cell) == Element.FURNITURE && kinds.contains(HomeCell.furniture(cell)) && HomeCell.facing(cell) == side;
    }

    private static boolean besideADoor(HomePlan plan, int x, int f, int z) {
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) if (HomeCell.element(plan.at(x + dx, f, 1, z + dz)) == Element.DOOR) return true;
        return false;
    }

    private static Set<Furniture> kinds(HomeFixture home, HomePlan plan) {
        Set<Furniture> kinds = EnumSet.noneOf(Furniture.class);
        each(home.shape(), plan, (x, f, h, z, cell) -> { if (HomeCell.element(cell) == Element.FURNITURE) kinds.add(HomeCell.furniture(cell)); });
        return kinds;
    }

    /** The highest storey under a pitched roof: low along the walls, and with the stairs, straight or winding, coming up where there is room. */
    @Test
    void roomsUnderSlopesCanBeWalkedAndStayUnderThem() {
        int furnished = 0, tried = 0, winding = 0, sloped = 0;
        for (int i = 0; i < 480; i++) {
            int w = 6 + i % 7, d = 8 + i / 7 % 6, eaves = i / 3 % 4 == 3 ? 2 : i % 3;
            int[] heights = switch (i / 3 % 4) {
                case 0 -> new int[]{4, 4};
                case 1 -> new int[]{4, 3, 4};
                case 2 -> new int[]{4, 4, 4};
                default -> new int[]{4};
            };
            HomeFixture home = HomeFixture.sloped(HomeFixture.Marks.ENTRY, "roof", HomeFixture.rectangle(w, d), HomeFixture.ANGLES[i % 12], 1, i % 2 == 0, 3 + i % 2, i * 7919L + 13, eaves, heights);
            HomeShape s = home.shape();
            HomePlan plan = HomePlanner.plan(s);
            // Where the walls leave less than a man's height a narrow home has no such storey: the city builder asks for it only in wider ones.
            if (w >= 8 || eaves == 2) tried++;
            if (!plan.furnished()) continue;
            if (w >= 8 || eaves == 2) furnished++;
            keepsClear(home.name(), s, plan);
            HomeWalk walk = new HomeWalk(s, plan);
            assertTrue(walk.passes(.9), home.name() + " " + Arrays.toString(walk.reached) + " of " + Arrays.toString(walk.walkable));
            int top = plan.floors() - 1;
            Set<Side> turns = new HashSet<>();
            for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
                if (!s.inside(x, z)) continue;
                int clear = s.clear((z - s.minZ) * s.width + x - s.minX, top);
                if (clear < 3) sloped++;
                assertTrue(clear >= 2 || plan.room(x, top, z) == null, home.name() + " has a room " + clear + " blocks high");
                for (int h = clear + 1; h < plan.floorHeight(top); h++) {
                    Element e = HomeCell.element(plan.at(x, top, h, z));
                    assertTrue(e == Element.AIR || e == Element.WALL || e == Element.EMPTY, home.name() + " has a " + e + " in the roof");
                }
                if (top > 0) for (int h = 1; h < plan.floorHeight(0); h++) if (HomeCell.element(plan.at(x, 0, h, z)) == Element.STAIR) turns.add(HomeCell.facing(plan.at(x, 0, h, z)));
            }
            if (turns.size() > 1) winding++;
        }
        System.out.println("Under slopes: " + furnished + " of " + tried + " furnished, " + winding + " with winding stairs, " + sloped + " low blocks");
        assertTrue(furnished > .9 * tried && winding > 20 && sloped > 2000, furnished + " of " + tried + ", " + winding + " winding, " + sloped);
    }

    /** One room for everything still has to be a room, not a passage: a terrace of five metres by eight once got thirteen blocks in a strip. */
    @Test
    void aStudioHasRoomForABed() {
        int studios = 0, homes = 0;
        for (int w = 5; w <= 7; w++) for (int d = 7; d <= 9; d++) for (int angle : HomeFixture.ANGLES) for (int i = 0; i < 24; i++) {
            long seed = w == 5 && d == 8 && i == 0 ? 4094136 : (i * 31L + w * 7 + d) * 7919 + 13;
            HomeFixture home = HomeFixture.of(HomeFixture.Marks.values()[i % 2], "small", HomeFixture.rectangle(w, d), angle, 1, i % 4 < 2, 3 + i / 4 % 2, seed, 4);
            HomePlan plan = HomePlanner.plan(home.shape());
            if (!plan.furnished()) continue;
            homes++;
            HomeShape s = home.shape();
            boolean studio = false, wide = false;
            for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
                if (plan.room(x, 0, z) != Room.STUDIO) continue;
                studio = true;
                boolean all = true;
                for (int k = 0; k < 9; k++) all &= plan.room(x + k % 3, 0, z + k / 3) == Room.STUDIO;
                wide |= all;
            }
            if (studio) studios++;
            assertTrue(!studio || wide, home.name() + " has a studio nobody can turn round in");
        }
        assertTrue(homes > 1500 && studios > 300, studios + " studios in " + homes + " homes");
    }

    @Test
    void furnitureLeavesRoomToWalk() {

        int rooms = 0, tight = 0;
        for (HomeFixture home : planned()) {
            HomePlan plan = plan(home);
            HomeShape s = home.shape();
            for (int f = 0; f < plan.floors(); f++) {
                boolean[][] seen = new boolean[s.width][s.depth];
                for (int z = 0; z < s.depth; z++) for (int x = 0; x < s.width; x++) {
                    Room room = plan.room(s.minX + x, f, s.minZ + z);
                    if (room == null || seen[x][z]) continue;
                    ArrayDeque<int[]> queue = new ArrayDeque<>(List.of(new int[]{x, z}));
                    seen[x][z] = true;
                    int area = 0, full = 0, big = 0;
                    Map<Furniture, Integer> has = new HashMap<>();
                    while (!queue.isEmpty()) {
                        int[] at = queue.remove();
                        area++;
                        int cell = plan.at(s.minX + at[0], f, 1, s.minZ + at[1]);
                        if (HomeCell.element(cell) == Element.FURNITURE && !HomeCell.furniture(cell).walkable()) {
                            full++;
                            has.merge(HomeCell.furniture(cell), 1, Integer::sum);
                        }
                        for (Side side : Side.values()) {
                            int nx = at[0] + side.dx, nz = at[1] + side.dz;
                            if (nx < 0 || nz < 0 || nx >= s.width || nz >= s.depth || seen[nx][nz] || plan.room(s.minX + nx, f, s.minZ + nz) != room) continue;
                            seen[nx][nz] = true;
                            queue.add(new int[]{nx, nz});
                        }
                    }
                    rooms++;
                    if (room.lounge()) assertFalse(has.containsKey(Furniture.BIG_TABLE), home.name() + " has a table that fills its living room");
                    // What a room is no use without goes in all the same: a toilet, a sink and a stove, two chairs and a lamp's table.
                    int must = has.getOrDefault(Furniture.TOILET, 0) + Math.min(1, has.getOrDefault(Furniture.SINK, 0)) + Math.min(1, has.getOrDefault(Furniture.STOVE, 0))
                            + Math.min(2, has.getOrDefault(Furniture.CHAIR, 0)) + Math.min(1, has.getOrDefault(Furniture.SMALL_TABLE, 0)) + has.getOrDefault(Furniture.RAILING, 0)
                            + (has.containsKey(Furniture.BED) ? 2 : 0);
                    if (full * 2 > area) tight++;
                    assertTrue(full * 2 <= area || full - must <= area / 2, home.name() + " floor " + f + ": a " + room + " of " + area + " blocks with furniture on " + full + " " + has);
                }
            }
        }
        System.out.println("Rooms more than half full: " + tight + " of " + rooms);
        assertTrue(rooms > 5000 && tight * 25 < rooms, tight + " of " + rooms + " rooms are cramped");
    }

    /** From the front door one can walk to every flight of stairs and up to every piece, on a path one block wide. */
    @Test
    void everyPieceAndEveryFlightCanBeWalkedUpTo() {
        int pieces = 0, flights = 0;
        for (HomeFixture home : planned()) {
            HomePlan plan = plan(home);
            HomeShape s = home.shape();
            HomeWalk walk = new HomeWalk(s, plan);
            for (int f = 0; f < plan.floors(); f++) {
                Map<List<Object>, Boolean> near = new HashMap<>();
                for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
                    int cell = plan.at(x, f, 1, z);
                    if (HomeCell.element(cell) == Element.STAIR) {
                        Side up = HomeCell.facing(cell);
                        assertTrue(walk.reaches(x - up.dx, f, z - up.dz), home.name() + " has no way to the stairs on floor " + f);
                        flights++;
                    }
                    if (HomeCell.element(cell) != Element.FURNITURE) continue;
                    Furniture kind = HomeCell.furniture(cell);
                    if (kind.walkable() || kind == Furniture.RAILING) continue;
                    boolean beside = false;
                    for (Side side : Side.values()) beside |= walk.reaches(x + side.dx, f, z + side.dz);
                    int part = HomeCell.part(cell);
                    Side facing = HomeCell.facing(cell);
                    // One side of a double bed is enough.
                    for (Side side : List.of(facing.left(), facing.right())) if (kind == Furniture.BED && plan.at(x + side.dx, f, 1, z + side.dz) == cell)
                        for (Side next : Side.values()) beside |= walk.reaches(x + side.dx + next.dx, f, z + side.dz + next.dz);
                    near.merge(List.of(kind, facing, x - kind.partX(facing, part), z - kind.partZ(facing, part)), beside, Boolean::logicalOr);
                }
                for (var piece : near.entrySet()) assertTrue(piece.getValue(), home.name() + " floor " + f + ": nobody gets to " + piece.getKey());
                pieces += near.size();
            }
        }
        System.out.println("Within reach of the front door: " + pieces + " pieces and " + flights + " flights of stairs");
        assertTrue(pieces > 9000 && flights > 900);
    }

    @Test
    void onlyTheStairsOpenAFloor() {
        int[] n = new int[2];
        for (List<HomeFixture> homes : List.of(HOMES, ENTRY_HOMES)) for (HomeFixture home : homes) {
            HomePlan plan = (homes == HOMES ? PLANS : ENTRY_PLANS).get(home.index());
            HomeShape s = home.shape();
            each(s, plan, (x, f, h, z, cell) -> {
                if (h != 0 || !s.inside(x, z)) return;
                Element slab = HomeCell.element(cell);
                // Empty means the floor block of the building.
                if (slab == Element.EMPTY) {
                    n[0]++;
                    return;
                }
                boolean flight = false;
                // Over the flight, and over the block in front of its first step.
                for (int below = 1; f > 0 && below < plan.floorHeight(f - 1); below++) flight |= HomeCell.element(plan.at(x, f - 1, below, z)) == Element.STAIR;
                for (Side side : Side.values()) if (f > 0) {
                    int step = plan.at(x + side.dx, f - 1, 1, z + side.dz);
                    flight |= HomeCell.element(step) == Element.STAIR && HomeCell.facing(step) == side;
                }
                if (slab == Element.OPENING) assertTrue(flight, home.name() + " has a hole in floor " + f + " at " + x + ", " + z);
                else assertEquals(Element.STAIR, slab);
                n[1]++;
            });
        }
        assertTrue(n[0] > 100000 && n[1] > 5000, n[0] + " floor blocks, " + n[1] + " of stairs");
    }

    @Test
    void kitchensHaveRoomInFrontOfTheCounter() {
        int units = 0, kitchens = 0, narrow = 0, taken = 0;
        Map<Room, Integer> tight = new EnumMap<>(Room.class);
        Set<Furniture> worktop = EnumSet.of(Furniture.SINK, Furniture.STOVE, Furniture.COUNTER);
        for (HomeFixture home : planned()) {
            HomePlan plan = plan(home);
            HomeShape s = home.shape();
            HomeSurvey floor = new HomeSurvey(s, plan, 0);
            for (int r = 0; r < floor.type.size(); r++) if (floor.type.get(r) == Room.KITCHEN) kitchens++;
            for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
                int cell = plan.at(x, 0, 1, z);
                if (HomeCell.element(cell) != Element.FURNITURE || !worktop.contains(HomeCell.furniture(cell))) continue;
                Side out = HomeCell.facing(cell);
                units++;
                for (int n = 1; n <= 2; n++) if (!HomeCell.passable(plan.at(x + out.dx * n, 0, 1, z + out.dz * n)) || plan.room(x + out.dx * n, 0, z + out.dz * n) == null) {
                    assertEquals(2, n, home.name() + " has no floor before its worktop");
                    narrow++;
                    if (HomeCell.element(plan.at(x + out.dx * n, 0, 1, z + out.dz * n)) == Element.FURNITURE) taken++;
                    tight.merge(plan.room(x, 0, z), 1, Integer::sum);
                }
            }
        }
        System.out.println("Kitchens: " + kitchens + ", worktop blocks " + units + ", with a single block of floor in front " + narrow + " " + tight + ", taken by furniture " + taken);
        assertTrue(kitchens > 250 && units > 2000);
        assertTrue(tight.getOrDefault(Room.KITCHEN, 0) <= .02 * units && narrow <= .04 * units, narrow + " of " + units + " " + tight);
    }

    @Test
    void noBitOfWallStandsAboutForNothing() {
        int walls = 0;
        for (HomeFixture home : planned()) {
            HomePlan plan = plan(home);
            HomeShape s = home.shape();
            for (int f = 0; f < plan.floors(); f++) {
                HomeSurvey floor = new HomeSurvey(s, plan, f);
                for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
                    if (!s.inside(x, z) || HomeCell.element(plan.at(x, f, 1, z)) != Element.WALL) continue;
                    walls++;
                    Set<Integer> rooms = new HashSet<>();
                    boolean held = false, touches = false;
                    for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                        int px = x + dx, pz = z + dz, room = floor.at(px, pz);
                        if (room >= 0) rooms.add(room);
                        touches |= room >= 0 && (dx == 0 || dz == 0);
                        // Beside a doorway or the stairs it has a purpose.
                        held |= s.inside(px, pz) && room < 0 && HomeCell.passable(plan.at(px, f, 1, pz)) || HomeCell.element(plan.at(px, f, 1, pz)) == Element.DOOR
                                || HomeCell.element(plan.at(px, f, 0, pz)) != Element.EMPTY || f + 1 < plan.floors() && HomeCell.element(plan.at(px, f + 1, 0, pz)) != Element.EMPTY;
                    }
                    assertTrue(held || !touches || rooms.size() > 1, home.name() + " floor " + f + " has a stray bit of wall at " + x + ", " + z);
                }
            }
        }
        assertTrue(walls > 10000, "only " + walls);
    }

    /** Every block beside the stair opening has a rail, unless people have to pass there. */
    @Test
    void theStairOpeningIsFencedOff() {
        int fenced = 0, passed = 0;
        for (HomeFixture home : planned()) {
            HomePlan plan = plan(home);
            HomeShape s = home.shape();
            for (int f = 1; f < plan.floors(); f++) for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
                if (plan.room(x, f, z) == null) continue;
                boolean edge = false, needed = false;
                for (Side side : Side.values()) {
                    int px = x + side.dx, pz = z + side.dz, foot = plan.at(px, f, 1, pz), slab = plan.at(px, f, 0, pz);
                    edge |= HomeCell.element(slab) == Element.OPENING;
                    // The top of one flight, the foot of the next, both sides of a doorway, and in front of a wardrobe.
                    needed |= HomeCell.element(foot) == Element.FURNITURE && HomeCell.facing(foot) == side.opposite() || HomeCell.element(slab) == Element.STAIR || HomeCell.element(foot) == Element.STAIR || HomeCell.element(foot) == Element.DOOR
                            || s.inside(px, pz) && plan.room(px, f, pz) == null && HomeCell.passable(foot) && HomeCell.element(slab) == Element.EMPTY;
                }
                if (!edge) continue;
                int cell = plan.at(x, f, 1, z);
                if (HomeCell.element(cell) == Element.FURNITURE && !HomeCell.furniture(cell).walkable()) {
                    fenced++;
                    continue;
                }
                passed++;
                assertTrue(needed || parts(s, plan, f, x, z), home.name() + " floor " + f + " has an open drop beside " + x + ", " + z + about(plan, f, x, z));
            }
        }
        System.out.println("Beside stair openings: " + fenced + " blocks fenced off, " + passed + " left to walk on");
        assertTrue(fenced > 500);
    }

    private static String about(HomePlan plan, int f, int x, int z) {
        StringBuilder out = new StringBuilder();
        for (int dz = -4; dz <= 4; dz++) {
            out.append(" / ");
            for (int dx = -4; dx <= 4; dx++) {
                int foot = plan.at(x + dx, f, 1, z + dz), slab = plan.at(x + dx, f, 0, z + dz);
                out.append(HomeCell.element(slab) == Element.OPENING ? "O" : HomeCell.element(slab) == Element.STAIR ? "T" : HomeCell.element(foot) == Element.FURNITURE
                        ? HomeCell.furniture(foot).name().substring(0, 2) + HomeCell.facing(foot).name().charAt(0) : HomeCell.element(foot) == Element.AIR ? "." : HomeCell.element(foot).name().substring(0, 2)).append(' ');
            }
        }
        return out.toString();
    }

    /** Whether the free floor of a room falls apart, or is gone, without one block. */
    private static boolean parts(HomeShape s, HomePlan plan, int f, int x, int z) {
        List<List<Integer>> next = new ArrayList<>();
        for (Side side : Side.values()) if (free(plan, f, x + side.dx, z + side.dz)) next.add(List.of(x + side.dx, z + side.dz));
        if (next.isEmpty()) return true;
        Set<List<Integer>> seen = new HashSet<>(Set.of(next.getFirst()));
        ArrayDeque<List<Integer>> queue = new ArrayDeque<>(seen);
        while (!queue.isEmpty()) {
            List<Integer> at = queue.remove();
            for (Side side : Side.values()) {
                List<Integer> to = List.of(at.get(0) + side.dx, at.get(1) + side.dz);
                if (!to.equals(List.of(x, z)) && free(plan, f, to.get(0), to.get(1)) && seen.add(to)) queue.add(to);
            }
        }
        return !seen.containsAll(next);
    }

    private static boolean free(HomePlan plan, int f, int x, int z) { return plan.room(x, f, z) != null && HomeCell.passable(plan.at(x, f, 1, z)); }

    @Test
    void homesHaveTheRoomsAndFurnitureOfHomes() {
        List<HomeFixture> planned = planned();
        int bed = 0, bath = 0, kitchen = 0, lounge = 0, table = 0, upstairs = 0, tall = 0, entities = 0, dark = 0, rooms = 0;
        for (HomeFixture home : planned) {
            HomePlan plan = plan(home);
            Set<Furniture> kinds = new HashSet<>();
            Set<Room> ground = new HashSet<>();
            boolean[] sleeps = {false}, seated = {false};
            int[] count = {0};
            each(home.shape(), plan, (x, f, h, z, cell) -> {
                if (HomeCell.element(cell) == Element.FURNITURE) {
                    kinds.add(HomeCell.furniture(cell));
                    if (f > 0 && HomeCell.furniture(cell) == Furniture.BED) sleeps[0] = true;
                }
                if (HomeCell.element(cell) == Element.FURNITURE && HomeCell.furniture(cell) == Furniture.CHAIR) {
                    Side side = HomeCell.facing(cell);
                    int ahead = plan.at(x + side.dx, f, h, z + side.dz);
                    if (HomeCell.element(ahead) == Element.FURNITURE && TABLES.contains(HomeCell.furniture(ahead))) seated[0] = true;
                }
                if (HomeCell.blockEntity(cell)) count[0]++;
                if (h == 1 && f == 0 && plan.room(x, f, z) != null) ground.add(plan.room(x, f, z));
            });
            assertEquals(count[0], plan.blockEntities());
            entities += count[0];
            if (kinds.contains(Furniture.BED)) bed++;
            if (kinds.contains(Furniture.TOILET)) bath++;
            if (kinds.contains(Furniture.SINK) && kinds.contains(Furniture.STOVE)) kitchen++;
            if (seated[0]) table++;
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
        // Some of the narrowest terraces have no bed at all: it is not worth sleeping on the way up to the next floor.
        assertTrue(bed >= .98 * n && bath >= .98 * n && kitchen >= .97 * n && lounge >= .97 * n && table >= .99 * n && upstairs >= .97 * tall);
        assertTrue(dark <= .003 * rooms);
    }

    @Test
    void bedroomsAreEnteredFromHallsAndLandings() {
        homesAreWalkedThroughSharedRooms("street", HOMES, PLANS);
        homesAreWalkedThroughSharedRooms("entry", ENTRY_HOMES, ENTRY_PLANS);
    }

    /** What lies behind a private room is carried up the stairs, so a flight that starts in a bedroom puts all above it behind one. */
    private static void homesAreWalkedThroughSharedRooms(String marks, List<HomeFixture> all, List<HomePlan> plans) {
        int upper = 0, behind = 0, misplaced = 0, suites = 0, homes = 0, middle = 0, noBed = 0;
        for (HomeFixture home : all) {
            HomePlan plan = plans.get(home.index());
            if (!plan.furnished()) continue;
            homes++;
            boolean bad = false, suite = false;
            List<HomeSurvey> floors = HomeSurvey.of(home.shape(), plan);
            List<List<Integer>> bedrooms = HomeSurvey.behind(floors, Room.BEDROOM), closed = HomeSurvey.behind(floors, null);
            for (int f = 0; f < floors.size(); f++) {
                HomeSurvey floor = floors.get(f);
                assertTrue(floor.first >= 0, home.name() + " has no way onto floor " + f);
                if (f < floors.size() - 1) {
                    assertTrue(floor.foot >= 0, home.name() + " has no way up from floor " + f);
                    for (int room : new int[]{floor.first, floor.foot})
                        assertFalse(HomeSurvey.isPrivate(floor.type.get(room)), home.name() + " climbs through a " + floor.type.get(room) + " on floor " + f);
                }
                if (f > 0) {
                    upper++;
                    if (bedrooms.get(f).stream().anyMatch(r -> floor.type.get(r) == Room.BEDROOM)) behind++;
                }
                if (f > 0 && f < floors.size() - 1) {
                    middle++;
                    boolean[] bed = {false};
                    for (int z = home.shape().minZ; z < home.shape().minZ + home.shape().depth; z++)
                        for (int x = home.shape().minX; x < home.shape().minX + home.shape().width; x++) {
                            int cell = plan.at(x, f, 1, z);
                            bed[0] |= HomeCell.element(cell) == Element.FURNITURE && HomeCell.furniture(cell) == Furniture.BED;
                        }
                    if (!bed[0]) noBed++;
                }
                suite |= !closed.get(f).isEmpty();
                bad |= closed.get(f).stream().anyMatch(r -> HomeSurvey.misplaced(floor.type.get(r)));
            }
            if (bad) misplaced++;
            if (suite) suites++;
        }
        System.out.printf("Marked by %s. Bedroom behind a bedroom: %d of %d upper floors. Bedroom, study or living space behind a private room: %d of %d homes. A bath or store behind one: %d homes. Middle floors without a bed: %d of %d%n",
                marks, behind, upper, misplaced, homes, suites, noBed, middle);
        assertTrue(behind <= .01 * upper, behind + " of " + upper);
        assertTrue(misplaced <= .01 * homes, misplaced + " of " + homes);
        // The narrowest terraces have no room for a bedroom beside the landing, and nobody sleeps on the way up.
        assertTrue(noBed <= .07 * middle, noBed + " of " + middle);
    }

    /** True for the two blocks to the left and right of the front door, where the plan may close a gap. */
    private static boolean besideFrontDoor(HomePlan plan, int x, int f, int h, int z) {
        for (Side side : Side.values()) {
            int cell = plan.at(x + side.dx, f, h, z + side.dz);
            if (HomeCell.element(cell) == Element.DOOR && HomeCell.frontDoor(cell) && HomeCell.facing(cell).dx * side.dx + HomeCell.facing(cell).dz * side.dz == 0) return true;
        }
        return false;
    }

    @Test
    void noWindowIsWalledOver() {
        int[] street = coveredWindows(HOMES, PLANS), entry = coveredWindows(ENTRY_HOMES, ENTRY_PLANS);
        System.out.printf("Homes with a ground floor window whose only open face is walled up: %d with street marks, %d with entry marks. Homes with that gap glazed instead: %d and %d%n",
                street[0], entry[0], street[1], entry[1]);
        assertEquals(0, street[0]);
        assertEquals(0, entry[0]);
        assertTrue(entry[1] > 0, "no home tries the glass");
    }

    /** Homes with a window that has lost its last open face to wall, and homes that got glass. A face is open if the shell has nothing there. */
    private static int[] coveredWindows(List<HomeFixture> homes, List<HomePlan> plans) {
        int[] n = new int[2];
        for (HomeFixture home : homes) {
            HomeShape s = home.shape();
            HomePlan plan = plans.get(home.index());
            boolean covered = false, glazed = false;
            for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) for (int h = 1; h <= 2; h++) {
                Element e = HomeCell.element(plan.at(x, 0, h, z));
                if (e == Element.GLASS) {
                    glazed = true;
                    assertTrue(besideFrontDoor(plan, x, 0, h, z) && !home.walls().contains(List.of(x, z)), home.name() + " has glass in the wrong place");
                }
                if (e != Element.EMPTY || !s.window(x, 0, z) || !home.walls().contains(List.of(x, z))) continue;
                int faces = 0, shut = 0;
                for (Side side : Side.values()) {
                    int px = x + side.dx, pz = z + side.dz;
                    if (s.inside(px, pz) || home.walls().contains(List.of(px, pz))) continue;
                    faces++;
                    if (HomeCell.element(plan.at(px, 0, h, pz)) == Element.WALL) shut++;
                }
                covered |= shut > 0 && shut == faces;
            }
            if (covered) n[0]++;
            if (glazed) n[1]++;
        }
        return n;
    }

    @Test
    void aWindowBesideAWalledUpScrapGetsGlass() {
        // The corner at 96, -57 is cut off from the home, so the plan fills it, and the gap at 98, -57 is the window's last open face.
        HomeFixture home = HomeFixture.of(HomeFixture.Marks.ENTRY, "L", HomeFixture.ell(10, 13, 6.82, 7.9), 11, 4, false, 4, 127L, 4);
        HomePlan plan = HomePlanner.plan(home.shape());
        assertTrue(plan.furnished() && home.shape().window(97, 0, -57) && home.shape().inside(96, -57));
        for (int h = 1; h <= 2; h++) {
            assertEquals(Element.WALL, HomeCell.element(plan.at(96, 0, h, -57)));
            assertEquals(Element.GLASS, HomeCell.element(plan.at(98, 0, h, -57)));
        }
        assertEquals(0, darkened(home, plan, false).size());
    }

    @Test
    void noWindowGoesDarkOnRandomOutlines() {
        Random random = new Random(4252);
        int[] homes = new int[2], furnished = new int[2], glazed = new int[2];
        int byEntry = 0;
        List<String> dark = new ArrayList<>(), ways = new ArrayList<>();
        for (int i = 0; i < 6000; i++) {
            double w = 7 + random.nextDouble() * 12, d = 7 + random.nextDouble() * 9;
            double cutW = 1.5 + random.nextDouble() * (w - 4), cutD = 1.5 + random.nextDouble() * (d - 4), stem = 3 + random.nextDouble() * (w - 4), at = random.nextDouble() * (w - stem);
            double[] outline = switch (i % 3) {
                case 0 -> HomeFixture.rectangle(w, d);
                case 1 -> HomeFixture.ell(w, d, cutW, cutD);
                default -> new double[]{-w/2, -d/2, w/2, -d/2, w/2, d/2 - cutD, -w/2 + at + stem, d/2 - cutD, -w/2 + at + stem, d/2, -w/2 + at, d/2, -w/2 + at, d/2 - cutD, -w/2, d/2 - cutD};
            };
            int angle = random.nextInt(360), street = random.nextInt(outline.length / 2), bay = 3 + random.nextInt(2);
            boolean terraced = i % 3 == 0 && random.nextBoolean();
            long seed = random.nextInt(1 << 30);
            int[] floors = HomeFixture.storeys(1 + random.nextInt(4), random.nextInt(5));
            for (HomeFixture.Marks marks : HomeFixture.Marks.values()) {
                HomeFixture home = HomeFixture.of(marks, i % 3 == 0 ? "rectangle" : i % 3 == 1 ? "L" : "T", outline, angle, street, terraced, bay, seed, floors);
                HomePlan plan = HomePlanner.plan(home.shape());
                int m = marks.ordinal();
                homes[m]++;
                if (plan.furnished()) furnished[m]++;
                boolean[] glass = {false};
                each(home.shape(), plan, (x, f, h, z, cell) -> {
                    if (HomeCell.element(cell) != Element.GLASS) return;
                    glass[0] = true;
                    assertFalse(home.shape().inside(x, z), "glass where the plan has wall anyway");
                });
                if (glass[0]) glazed[m]++;
                List<String> lost = darkened(home, plan, false);
                for (String window : lost) dark.add(marks + " " + home.name() + " " + window);
                byEntry += darkened(home, plan, true).size() - lost.size();
                String way = plan.floors() == 0 ? null : wayRound(home, plan);
                if (way != null) ways.add(marks + " " + way);
            }
        }
        System.out.printf("Random outlines, street and entry marks: %s tried, %s furnished, %s with glass. Window blocks gone dark: %d, and %d that only looked into the entry. Ways round the door: %d %s%n",
                Arrays.toString(homes), Arrays.toString(furnished), Arrays.toString(glazed), dark.size(), byEntry, ways.size(), ways.stream().limit(3).toList());
        assertTrue(dark.isEmpty(), () -> dark.size() + " window blocks, such as " + dark.subList(0, Math.min(5, dark.size())));
        assertTrue(ways.isEmpty());
    }

    /**
     * Ground floor windows that looked outdoors in the bare shell and no longer do. Goes only by the blocks the shell
     * and the finished plan put in the world: anything but glass and thin air blocks a view. The entry the shell leaves
     * open always gets the door and wall, so it counts as a view only if asked for.
     */
    private static List<String> darkened(HomeFixture home, HomePlan plan, boolean entries) {
        HomeShape s = home.shape();
        List<String> dark = new ArrayList<>();
        for (List<Integer> wall : home.walls()) for (int h = 1; h <= 2; h++) {
            int x = wall.get(0), z = wall.get(1);
            if (!s.window(x, 0, z) || s.entry(x, z) || HomeCell.element(plan.at(x, 0, h, z)) != Element.EMPTY) continue;
            int before = 0, after = 0;
            for (Side side : Side.values()) {
                int px = x + side.dx, pz = z + side.dz;
                if (s.inside(px, pz) || home.walls().contains(List.of(px, pz)) && !(entries && s.entry(px, pz))) continue;
                before++;
                Element e = HomeCell.element(plan.at(px, 0, h, pz));
                if (e == Element.EMPTY || e == Element.AIR || e == Element.PASSAGE || e == Element.GLASS) after++;
            }
            if (before > 0 && after == 0) dark.add("window " + x + ", " + h + ", " + z);
        }
        return dark;
    }

    /** A room with one block of wall round it. */
    private static HomeShape.Builder box(int minX, int minZ, int width, int depth, int x0, int x1, int z0, int z1) {
        HomeShape.Builder b = new HomeShape.Builder(minX, minZ, width, depth).floors(3);
        for (int z = Math.max(minZ, z0 - 1); z <= Math.min(minZ + depth - 1, z1 + 1); z++) for (int x = Math.max(minX, x0 - 1); x <= Math.min(minX + width - 1, x1 + 1); x++)
            if (x >= x0 && x <= x1 && z >= z0 && z <= z1) b.inside(x, z); else b.outerWall(x, z);
        return b;
    }

    @Test
    void anEntryMarkOutsideTheWallDoesNotLeaveTheGapOpen() {
        for (int seed = 0; seed < 50; seed++) {
            // One block of porch in front of the wall holds the door. The marks beside it lie on open ground.
            HomeShape s = box(0, 0, 12, 13, 2, 9, 3, 10).outerWall(5, 1).entry(4, 1).entry(5, 1).entry(6, 1).seed(seed).build();
            HomePlan plan = HomePlanner.plan(s);
            assertEquals(Element.DOOR, HomeCell.element(plan.at(5, 0, 1, 1)));
            for (int x = 4; x <= 6; x += 2) for (int h = 1; h <= 2; h++) assertEquals(Element.WALL, HomeCell.element(plan.at(x, 0, h, 1)), "beside the door");
        }
    }

    @Test
    void theFrontDoorIsTheSameWithoutPlanningTheRooms() {
        for (List<HomeFixture> homes : List.of(HOMES, ENTRY_HOMES)) for (HomeFixture home : homes) {
            HomePlan plan = homes == HOMES ? plan(home) : ENTRY_PLANS.get(home.index()), door = HomePlanner.door(home.shape());
            HomeShape s = home.shape();
            for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) for (int h = 0; h < s.floorHeight(0); h++) {
                int cell = door.at(x, 0, h, z);
                // All it says is in the walls or outside, and there it says all the plan does.
                if (cell != 0 || !plan.inside(x, z)) assertEquals(plan.at(x, 0, h, z), cell, home.name());
            }
        }
    }

    @Test
    void theFrontDoorLeadsToOpenGroundAndNotNextDoor() {
        for (int seed = 0; seed < 50; seed++) {
            HomeShape.Builder b = box(0, 0, 14, 14, 2, 11, 2, 11).seed(seed);
            // High ground to the north, neighbours to the east and west: only the south is left.
            for (int i = 0; i < 14; i++) {
                b.barred(i, 0);
                if (i > 0 && i < 13) b.taken(0, i).taken(13, i);
            }
            HomeShape s = b.build();
            HomePlan plan = HomePlanner.plan(s);
            each(s, plan, (x, f, h, z, cell) -> {
                if (HomeCell.element(cell) == Element.DOOR && HomeCell.frontDoor(cell)) assertEquals(Side.NORTH, HomeCell.facing(cell));
            });
            assertTrue(HomePlanner.door(s).any());
        }
    }

    @Test
    void theFrontDoorKeepsOffTheEdgeOfTheBox() {
        for (int seed = 0; seed < 50; seed++) {
            // The room runs up to the west edge of the box, and the only entry is in that corner.
            HomeShape s = box(0, 0, 9, 10, 0, 7, 1, 8).entry(0, 0).seed(seed).build();
            HomePlan plan = HomePlanner.plan(s);
            int[] doors = {0};
            each(s, plan, (x, f, h, z, cell) -> {
                if (h != 1 || HomeCell.element(cell) != Element.DOOR || !HomeCell.frontDoor(cell)) return;
                doors[0]++;
                Side right = HomeCell.facing(cell).right();
                for (int turn = -1; turn <= 1; turn += 2)
                    assertTrue(x + right.dx * turn >= 0 && x + right.dx * turn < 9 && z + right.dz * turn >= 0 && z + right.dz * turn < 10, "door on the edge");
            });
            assertEquals(1, doors[0]);
        }
    }

    @Test
    void nobodyGetsInRoundAClosedFrontDoor() {

        List<String> street = new ArrayList<>(), entry = new ArrayList<>();
        for (HomeFixture home : HOMES) {
            String way = wayRound(home, plan(home));
            if (way != null) street.add(way);
        }
        for (HomeFixture home : ENTRY_HOMES) {
            String way = wayRound(home, ENTRY_PLANS.get(home.index()));
            if (way != null) entry.add(way);
        }
        System.out.printf("Homes that can be entered round a closed front door: %d with street marks, %d with entry marks%n", street.size(), entry.size());
        assertTrue(street.isEmpty() && entry.isEmpty(), () -> street.size() + " and " + entry.size() + ", such as " + (street.isEmpty() ? entry : street).getFirst());
    }

    /**
     * Floods in from the street at head and foot height with the front door shut, and gives the place where that gets
     * inside, or null. A shut door is a thin panel on the outer face of its block, so the block itself can be stood in
     * from the sides and from behind. Only blocks the shell really has count as wall.
     */
    static String wayRound(HomeFixture home, HomePlan plan) {
        HomeShape s = home.shape();
        Set<List<Integer>> seen = new HashSet<>();
        List<int[]> queue = new ArrayList<>(List.of(new int[]{s.minX - 1, s.minZ - 1}));
        String way = null;
        boolean atTheDoor = false;
        for (int i = 0; i < queue.size() && way == null; i++) for (Side side : Side.values()) {
            int fromX = queue.get(i)[0], fromZ = queue.get(i)[1], x = fromX + side.dx, z = fromZ + side.dz;
            if (x < s.minX - 1 || z < s.minZ - 1 || x > s.minX + s.width || z > s.minZ + s.depth) continue;
            int from = plan.at(fromX, 0, 1, fromZ), to = plan.at(x, 0, 1, z);
            // A door faces inward, so its panel is on the side it faces away from.
            if (HomeCell.element(to) == Element.DOOR && HomeCell.facing(to) == side) {
                atTheDoor = true;
                continue;
            }
            if (HomeCell.element(from) == Element.DOOR && HomeCell.facing(from) == side.opposite()) continue;
            if (!seen.add(List.of(x, z))) continue;
            if (s.inside(x, z)) {
                way = home.name() + " from " + fromX + ", " + fromZ + " to " + x + ", " + z;
                break;
            }
            Element e = HomeCell.element(to);
            boolean solid = home.walls().contains(List.of(x, z));
            if (e == Element.PASSAGE || e == Element.DOOR || e == Element.EMPTY && (!solid || s.entry(x, z))) queue.add(new int[]{x, z});
        }
        assertTrue(way != null || atTheDoor, home.name() + " has something standing in front of its door");
        return way;
    }

    @Test
    void railingsStandWhereTheLandingIsWideEnough() {
        int[] n = new int[3];
        for (HomeFixture home : planned()) {
            HomePlan plan = plan(home);
            each(home.shape(), plan, (x, f, h, z, cell) -> {
                if (HomeCell.element(cell) == Element.FURNITURE && HomeCell.furniture(cell) == Furniture.RAILING) {
                    Side side = HomeCell.facing(cell);
                    assertEquals(Element.OPENING, HomeCell.element(plan.at(x + side.dx, f, 0, z + side.dz)), home.name() + " fences nothing");
                    n[0]++;
                }
                if (h != 0 || HomeCell.element(cell) != Element.OPENING) return;
                for (Side side : Side.values()) {
                    int px = x + side.dx, pz = z + side.dz;
                    if (plan.room(px, f, pz) == null || !HomeCell.passable(plan.at(px, f, 1, pz))) continue;
                    n[1]++;
                    if (plan.room(px + side.dx, f, pz + side.dz) != null && HomeCell.passable(plan.at(px + side.dx, f, 1, pz + side.dz))) n[2]++;
                }
            });
        }
        System.out.printf("Railings: %d. Edges of stair openings still open: %d, of which %d have a free block behind them%n", n[0], n[1], n[2]);
        assertTrue(n[0] > 500 && n[2] < n[0]);
    }

    @Test
    void theEntryTheShellLeavesOpenIsClosedRoundTheDoor() {
        int planned = 0, inEntry = 0, closed = 0;
        for (HomeFixture home : ENTRY_HOMES) {
            HomeShape s = home.shape();
            HomePlan plan = ENTRY_PLANS.get(home.index());
            if (plan.furnished()) {
                planned++;
                assertTrue(new HomeWalk(s, plan).passes(.9), home.name());
            }
            int[] n = frontDoor(home.name(), s, plan);
            if (n[0] > 0) inEntry++;
            closed += n[1];
        }
        System.out.printf("With only the entry marked: %d of %d furnished, front door in the entry in %d, %d entry blocks closed beside it%n",
                planned, ENTRY_HOMES.size(), inEntry, closed);
        assertTrue(planned >= 695 && inEntry >= .99 * ENTRY_HOMES.size());
    }

    /** Checks the outer wall round the front door. Gives whether the door is in the entry, and how many entry blocks are walled up. */
    private static int[] frontDoor(String name, HomeShape s, HomePlan plan) {
        int[] n = new int[3];
        for (int z = s.minZ; z < s.minZ + s.depth; z++) for (int x = s.minX; x < s.minX + s.width; x++) {
            Element low = HomeCell.element(plan.at(x, 0, 1, z)), high = HomeCell.element(plan.at(x, 0, 2, z));
            if (s.entry(x, z)) {
                assertTrue(low == high && (low == Element.DOOR || low == Element.PASSAGE || low == Element.WALL), name + " leaves a hole beside its door");
                if (low == Element.WALL) n[1]++;
            }
            if (!s.outerWall(x, z) || low != Element.DOOR && low != Element.PASSAGE) continue;
            if (low == Element.DOOR) {
                n[2]++;
                if (s.entry(x, z)) n[0]++;
            }
            // Nothing may hang on, or stand against, any block of the way out.
            for (Side side : Side.values()) for (int h = 1; h <= 2; h++) {
                int cell = plan.at(x + side.dx, 0, h, z + side.dz);
                if (HomeCell.element(cell) == Element.LIGHT && HomeCell.mount(cell) == Mount.WALL)
                    assertNotEquals(side, HomeCell.facing(cell), name + " hangs a light on its way out");
            }
        }
        assertEquals(1, n[2], name + " needs one front door");
        return n;
    }

    @Test
    void thickWallsKeepTheWholeWayOutClear() {
        int furnished = 0, open = 0, lights = 0, longer = 0;
        for (int i = 0; i < 1200; i++) {
            Random random = new Random(i);
            int thick = 1 + i % 4, w = i % 3 == 0 ? 2 : 4 + random.nextInt(10), d = (i % 3 == 0 ? 8 : 4) + random.nextInt(8);
            HomeShape.Builder b = new HomeShape.Builder(-7, 3, w + 2 * thick, d + 2 * thick).seed(i * 31L)
                    .floors(random.nextBoolean() ? new int[]{3, 3} : new int[]{3 + random.nextInt(2)});
            for (int z = 0; z < d + 2 * thick; z++) for (int x = 0; x < w + 2 * thick; x++) {
                boolean in = x >= thick && z >= thick && x < w + thick && z < d + thick;
                if (in) b.inside(x - 7, z + 3); else b.outerWall(x - 7, z + 3);
                if (z < thick && Math.abs(x - thick - w / 2) <= 1) b.entry(x - 7, z + 3);
            }
            HomeShape s = b.build();
            HomePlan plan = HomePlanner.plan(s);
            if (plan.furnished()) {
                furnished++;
                keepsClear("thick " + i, s, plan);
                assertTrue(new HomeWalk(s, plan).passes(.9), "thick " + i);
            } else open++;
            assertTrue(frontDoor("thick " + i, s, plan)[0] == 1, "thick " + i);
            int[] n = new int[2];
            each(s, plan, (x, f, h, z, cell) -> {
                if (HomeCell.element(cell) == Element.PASSAGE && h == 1) n[0]++;
                if (HomeCell.element(cell) == Element.LIGHT) n[1]++;
            });
            assertEquals(thick - 1, n[0], "thick " + i);
            if (!plan.furnished()) lights += n[1];
            if (thick > 1) longer++;
        }
        System.out.printf("Walls one to four thick: %d furnished, %d open-plan with %d lights, %d with a way out longer than the door%n", furnished, open, lights, longer);
        assertTrue(furnished > 300 && open > 200 && lights > 200);
    }

    @Test
    void openPlanHomesHaveNoDarkSpotHoweverNarrow() {
        int homes = 0, lamps = 0;
        for (int i = 0; i < 4000; i++) {
            Random random = new Random(i);
            // Two to six blocks inside, too narrow for rooms, in any place on the map; some bent, some with a scrap cut off.
            int w = 1 + i % 6, d = 3 + random.nextInt(22), x0 = random.nextInt(40) - 20, z0 = random.nextInt(40) - 20, bend = random.nextInt(4);
            HomeShape.Builder b = new HomeShape.Builder(x0, z0, w + 2 + bend, d + 2).seed(random.nextLong()).floors(HomeFixture.storeys(1 + random.nextInt(3), i % 5));
            for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
                if (random.nextInt(9) == 0 && i % 3 == 0) continue;
                b.inside(x0 + 1 + x + (z > d / 2 ? bend : 0), z0 + 1 + z);
            }
            if (i % 4 != 0) for (int z = 0; z < d + 2; z++) b.street(x0, z0 + z);
            HomeShape s = b.build();
            HomePlan plan = HomePlanner.plan(s);
            if (plan.furnished()) continue;
            homes++;
            for (int f = 0; f < plan.floors(); f++) {
                int tall = plan.floorHeight(f), layer = s.width * s.depth;
                int[] light = new int[layer * tall];
                List<Integer> queue = new ArrayList<>();
                for (int h = 1; h < tall; h++) for (int k = 0; k < layer; k++) {
                    int cell = plan.at(s.minX + k % s.width, f, h, s.minZ + k / s.width);
                    if (HomeCell.element(cell) != Element.LIGHT) continue;
                    lamps++;
                    light[h * layer + k] = 14;
                    queue.add(h * layer + k);
                }
                for (int q = 0; q < queue.size(); q++) {
                    int at = queue.get(q), h = at / layer, x = s.minX + at % layer % s.width, z = s.minZ + at % layer / s.width;
                    for (int way = 0; way < 6; way++) {
                        int nh = h + (way == 4 ? 1 : way == 5 ? -1 : 0), nx = x + (way < 4 ? Side.of(way).dx : 0), nz = z + (way < 4 ? Side.of(way).dz : 0);
                        if (nh < 1 || nh >= tall || !s.inside(nx, nz) || HomeCell.element(plan.at(nx, f, nh, nz)) == Element.WALL) continue;
                        int next = (nh * layer) + (nz - s.minZ) * s.width + nx - s.minX;
                        if (light[next] >= light[at] - 1) continue;
                        light[next] = light[at] - 1;
                        queue.add(next);
                    }
                }
                for (int k = 0; k < layer; k++) {
                    int x = s.minX + k % s.width, z = s.minZ + k / s.width;
                    // A scrap beside the front door can be walled up.
                    if (s.inside(x, z) && HomeCell.element(plan.at(x, f, 1, z)) != Element.WALL) assertTrue(light[layer + k] > 0, "dark at " + x + ", " + z + " of home " + i);
                }
            }
        }
        System.out.println("Open-plan homes: " + homes + " with " + lamps + " lights, none dark");
        assertTrue(homes > 1500, homes + " homes");
    }

    @Test
    void aDoorOnTheLevelIsBetterThanStepsAndStepsAreBetterThanNoDoor() {
        // Street on both long sides. North needs three steps, south none.
        for (int seed = 0; seed < 40; seed++) for (boolean south : new boolean[]{true, false}) {
            HomeShape.Builder b = box(0, 0, 14, 14, 2, 11, 2, 11).seed(seed);
            for (int x = 0; x < 14; x++) {
                b.street(x, 1).street(x, 12);
            }
            b.ways((x, z, out) -> out == Side.NORTH ? 3 : out == Side.SOUTH && south ? 0 : HomeShape.Ways.NONE);
            HomePlan plan = HomePlanner.plan(b.build());
            int door = 0;
            for (int x = 0; x < 14; x++) for (int z : new int[]{1, 12}) if (HomeCell.element(plan.at(x, 0, 1, z)) == Element.DOOR) door = z;
            assertEquals(south ? 12 : 1, door, "seed " + seed);
            assertEquals(south ? Side.SOUTH : Side.NORTH, plan.out());
            assertEquals(south ? 13 : 0, plan.outZ());
        }
    }

    @Test
    void buildingsFarTooBigForAHomeAreRefusedBeforeAnyWork() {
        int[][] sizes = {{600, 600}, {222, 6}, {6, 222}, {129, 20}, {40_000, 3}, {3, 40_000}, {70_000, 5}};
        for (int[] size : sizes) {
            HomeShape.Builder b = new HomeShape.Builder(0, 0, size[0], size[1]).floors(3, 3);
            for (int z = 1; z < size[1] - 1; z++) for (int x = 1; x < size[0] - 1; x++) b.inside(x, z);
            HomePlan plan = HomePlanner.plan(b.build());
            assertEquals(HomePlan.Reason.TOO_LARGE, plan.reason());
            assertEquals(0, plan.floors());
            assertEquals(0, plan.at(5, 0, 1, 1));
            assertTrue(plan.bytes() < 200, plan.bytes() + " bytes");
        }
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

    /** Houses of five to seven blocks between their walls: straight stairs would leave a middle floor with nothing but a landing. */
    @Test
    void narrowHousesHaveWindingStairsWhereTheyLeaveMoreRoom() {
        int winding = 0, houses = 0, beds = 0, middle = 0;
        for (int w = 6; w <= 8; w++) for (int d = 8; d <= 12; d++) for (int id = 0; id < 6; id++) {
            HomeFixture home = HomeFixture.of("terrace", HomeFixture.rectangle(w, d), 0, 1, true, 3, id * 7919L + 13, 4, 4, 4);
            HomePlan plan = HomePlanner.plan(home.shape());
            HomeShape s = home.shape();
            if (!plan.furnished()) continue;
            houses++;
            assertTrue(new HomeWalk(s, plan).passes(.9), home.name());
            Set<Side> ways = new HashSet<>();
            boolean[] bed = {false};
            each(s, plan, (x, f, h, z, cell) -> {
                if (f == 0 && HomeCell.element(cell) == Element.STAIR) ways.add(HomeCell.facing(cell));
                if (f == 1 && HomeCell.element(cell) == Element.FURNITURE && HomeCell.furniture(cell) == Furniture.BED) bed[0] = true;
            });
            if (ways.size() > 1) winding++;
            middle++;
            if (bed[0]) beds++;
        }
        assertTrue(houses > 60, houses + " houses");
        assertTrue(winding > 10, winding + " of " + houses + " have winding stairs");
        // The smallest have 24 blocks a floor, too few for a bedroom beside the way up.
        assertTrue(beds >= .8 * middle, "a bed on " + beds + " of " + middle + " middle floors");
    }

    /** From the street people would see the back of whatever stands there. */
    @Test
    void nothingTallStandsBeforeGlassDownToTheFloor() {
        int before = 0, panes = 0;
        for (int w = 9; w <= 14; w++) for (int id = 0; id < 12; id++) {
            HomeShape.Builder b = new HomeShape.Builder(0, 0, w, 11).floors(4, 4).seed(id * 7919L + 5).use(HomeUse.DETACHED);
            for (int z = 0; z < 11; z++) for (int x = 0; x < w; x++) {
                if (x > 0 && z > 0 && x < w - 1 && z < 10) {
                    b.inside(x, z);
                    continue;
                }
                b.outerWall(x, z);
                if (z == 0) b.street(x, z);
                if (z == 10 && x > 0 && x < w - 1) b.window(x, 0, z).pane(x, 0, z);
            }
            HomePlan plan = HomePlanner.plan(b.build());
            assertTrue(plan.furnished());
            for (int x = 1; x < w - 1; x++) {
                panes++;
                int cell = plan.at(x, 0, 1, 9);
                if (HomeCell.element(cell) == Element.FURNITURE && !HomeCell.furniture(cell).walkable() && !HomeCell.furniture(cell).thin()) before++;
            }
        }
        assertTrue(before <= .1 * panes, "furniture before " + before + " of " + panes + " panes");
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
                if (random.nextInt(8) == 0) b.entry(empty.minX + x, empty.minZ + z);
            }
            int[] heights = new int[random.nextInt(10) == 0 ? random.nextInt(12) : 1 + random.nextInt(4)];
            for (int f = 0; f < heights.length; f++) heights[f] = random.nextInt(60) == 0 ? random.nextInt(14) - 3 : 3 + random.nextInt(3);
            HomeShape shape = b.floors(heights).build();
            HomePlan plan = assertDoesNotThrow(() -> HomePlanner.plan(shape));
            reasons.merge(plan.reason(), 1, Integer::sum);
            each(shape, plan, (x, f, h, z, cell) -> {
                Element e = HomeCell.element(cell);
                if (!plan.furnished()) assertTrue(e == Element.EMPTY || e == Element.LIGHT || e == Element.DOOR || e == Element.PASSAGE
                        || e == Element.WALL && shape.entry(x, z) || (e == Element.WALL || e == Element.GLASS) && besideFrontDoor(plan, x, f, h, z));
                if (e == Element.LIGHT && HomeCell.mount(cell) == Mount.WALL) {
                    int bx = x - HomeCell.facing(cell).dx, bz = z - HomeCell.facing(cell).dz;
                    assertFalse(f == 0 && shape.entry(bx, bz) && HomeCell.element(plan.at(bx, f, h, bz)) == Element.EMPTY, "a light hangs on an open entry");
                }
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
            HomeShape.Builder row = new HomeShape.Builder(0, 0, 128, 6).floors(3, 3).seed(i);
            for (int z = 1; z < 5; z++) for (int x = 1; x < 127; x++) row.inside(x, z);
            HomeShape shape = row.build();
            HomePlan plan = assertDoesNotThrow(() -> HomePlanner.plan(shape));
            assertNotEquals(0, plan.floors());
            if (plan.furnished()) assertTrue(new HomeWalk(shape, plan).passes(.9));
        }
        HomeShape.Builder vast = new HomeShape.Builder(0, 0, 600, 600).floors(3).inside(9, 9);
        assertEquals(0, HomePlanner.plan(vast.build()).floors());
    }

    @Test
    void planningIsQuickAndPlansAreSmall() {
        for (int warm = 0; warm < 4; warm++) for (HomeFixture home : HOMES) HomePlanner.plan(home.shape());
        long[] nanos = new long[HOMES.size() * 4];
        List<Integer> bytes = new ArrayList<>(), open = new ArrayList<>();
        for (int i = 0; i < nanos.length; i++) {
            HomeShape shape = HOMES.get(i % HOMES.size()).shape();
            long start = System.nanoTime();
            HomePlan plan = HomePlanner.plan(shape);
            nanos[i] = System.nanoTime() - start;
            if (i < HOMES.size()) (plan.furnished() ? bytes : open).add(plan.bytes());
        }
        Arrays.sort(nanos);
        Collections.sort(bytes);
        double median = nanos[nanos.length / 2] / 1e6;
        System.out.printf("Planning: median %.3f ms, p99 %.3f ms, most %.3f ms. Plan size: median %d bytes, p99 %d, most %d; left open-plan: most %d%n", median,
                nanos[nanos.length * 99 / 100] / 1e6, nanos[nanos.length - 1] / 1e6,
                bytes.get(bytes.size() / 2), bytes.get(bytes.size() * 99 / 100), bytes.getLast(), open.isEmpty() ? 0 : Collections.max(open));
        // Loose, because shared build machines stall. The printed numbers are the ones to read.
        assertTrue(median < 5, "median " + median + " ms");
        assertTrue(bytes.getLast() < 40_000 && (open.isEmpty() || Collections.max(open) < 4_000));
    }

    /** Only runs when asked for: set EARTH_HOME_PLANS to the folder for the pictures. */
    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_HOME_PLANS", matches = ".+")
    void drawsFloorPlans() throws Exception {
        Path folder = Path.of(System.getenv("EARTH_HOME_PLANS"));
        HomePlanPictures.main(new String[]{folder.toString()});
        for (int i = 1; i <= 4; i++) {
            BufferedImage image = ImageIO.read(folder.resolve("home-plans-" + i + ".png").toFile());
            assertTrue(image.getWidth() > 300 && Files.size(folder.resolve("home-plans-" + i + ".png")) < (i < 4 ? 100_000 : 250_000));
        }
    }
}

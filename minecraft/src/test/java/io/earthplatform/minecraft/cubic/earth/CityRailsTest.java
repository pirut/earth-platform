package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import java.awt.geom.Line2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.IntBinaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.STONE_BRICK_WALL;
import static org.junit.jupiter.api.Assertions.*;

/** Where the decks of streets-v4 have a railing: beside a drop, and never across the way. */
class CityRailsTest {
    private static final int SIZE = 128, DRY = -100, WATER = -1000;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** The drawn blocks of a square, and which of its columns are decks. */
    private static final class Drawn {
        final CityStreetsTest.Town town;
        final CityPlan.Cell[][] cells;
        Drawn(CityStreetsTest.Town town) {
            this.town = town;
            cells = town.area(0, 0, SIZE, SIZE);
        }
        boolean deck(int x, int z) { return CityRailsTest.deck(cells[x][z]); }
        boolean post(int x, int z) { return CityRailsTest.post(cells[x][z]); }
        /** The top full block or slab, or {@link #WATER}. */
        int top(int x, int z) {
            int land = town.land(x, z);
            for (int y = Math.max(land, cells[x][z] == null ? land : cells[x][z].top()) + 2; y > land - 40; y--) {
                BlockState state = cells[x][z] == null ? null : cells[x][z].state(y, 1, CitySampling.NEAR);
                if (state == null ? y <= town.water(x, z) && y > land : !state.getFluidState().isEmpty()) return WATER;
                if (state == null ? y <= land : !state.isAir() && !state.is(STONE_BRICK_WALL)) return y;
            }
            return WATER;
        }
        /** How far down it goes from a deck to the lowest column beside it that is no deck, corners too or not. */
        int drop(int x, int z, boolean corners) {
            int most = 0;
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
                if ((dx != 0 || dz != 0) && (corners || dx == 0 || dz == 0) && !deck(x + dx, z + dz)) most = Math.max(most, top(x, z) - top(x + dx, z + dz));
            return most;
        }
        String map(int x, int z) {
            StringBuilder out = new StringBuilder(" at " + x + ", " + z + "\n");
            for (int j = Math.max(0, z - 7); j < Math.min(SIZE, z + 8); j++) {
                for (int i = Math.max(0, x - 7); i < Math.min(SIZE, x + 8); i++) out.append(String.format("%4s", (top(i, j) == WATER ? "~" : "" + top(i, j)) + (post(i, j) ? "#" : deck(i, j) ? "d" : " ")));
                out.append('\n');
            }
            return out.toString();
        }
    }

    private static boolean deck(CityPlan.Cell cell) {
        try {
            return cell != null && BRIDGE.get(cell) != null;
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static final java.lang.reflect.Field BRIDGE;
    static {
        try {
            BRIDGE = CityPlan.Cell.class.getDeclaredField("bridge");
            BRIDGE.setAccessible(true);
        } catch (NoSuchFieldException e) { throw new AssertionError(e); }
    }
    private static boolean post(CityPlan.Cell cell) { return deck(cell) && cell.state(cell.top(), 1, CitySampling.NEAR).is(STONE_BRICK_WALL); }

    private static Road street(double x, double z, double endX, double endZ, String kind) { return CityStreetsTest.road(x, z, endX, endZ, kind, false, true, "Italy"); }
    private static Road bridge(double x, double z, double endX, double endZ, String kind) { return CityStreetsTest.road(x, z, endX, endZ, kind, true, true, "Italy"); }

    private static CityStreetsTest.Town town(IntBinaryOperator land, IntBinaryOperator water, Road... roads) {
        var town = new CityStreetsTest.Town(land, "Italy", new Features(List.of(), List.of(roads)));
        town.water = water;
        return town;
    }

    /** A river nine blocks deep from x = 40 to 88 with level banks. */
    private static final IntBinaryOperator BANKS = (x, z) -> x >= 40 && x < 88 ? 55 : 64, RIVER = (x, z) -> x >= 40 && x < 88 ? 60 : DRY;

    /** Whether a column is on the way from the end of a bridge: on a street that touches it, or on one that goes on from there close by. */
    private static boolean way(List<Road> roads, int x, int z, double wide) {
        for (Road bridge : roads) if (bridge.bridge()) for (double[] end : new double[][] {{bridge.x(), bridge.z()}, {bridge.endX(), bridge.endZ()}}) {
            if (Math.hypot(x + .5 - end[0], z + .5 - end[1]) >= 12) continue;
            List<Road> on = new ArrayList<>();
            for (Road street : roads) if (!street.bridge() && away(street, end[0], end[1]) < .5) on.add(street);
            for (int i = 0; i < on.size(); i++) for (Road next : roads) if (!next.bridge() && !on.contains(next)) {
                Road from = on.get(i);
                for (double[] at : new double[][] {{from.x(), from.z(), 0}, {from.endX(), from.endZ(), 0}, {next.x(), next.z(), 1}, {next.endX(), next.endZ(), 1}})
                    if (Math.hypot(at[0] - end[0], at[1] - end[1]) < 12 && away(at[2] == 0 ? next : from, at[0], at[1]) < .5 && !on.contains(next)) on.add(next);
            }
            for (Road street : on) if (away(street, x + .5, z + .5) <= wide) return true;
        }
        return false;
    }
    private static double away(Road r, double x, double z) { return Line2D.ptSegDist(r.x(), r.z(), r.endX(), r.endZ(), x, z); }

    private static void check(Drawn now, String what) {
        List<Road> roads = now.town.features.roads();
        for (int x = 1; x < SIZE - 1; x++) for (int z = 1; z < SIZE - 1; z++) {
            if (!now.deck(x, z)) continue;
            int x0 = x, z0 = z;
            if (!now.post(x, z)) assertTrue(now.drop(x, z, false) < 2 || way(roads, x, z, 7), () -> what + ": open to a drop" + now.map(x0, z0));
        }
    }

    @Test void nothingStandsAcrossTheWayAtTheEndOfABridge() {
        for (String kind : new String[] {"path", "service", "minor", "secondary", "primary", "motorway"}) for (double turn : new double[] {0, 20, 45, 70, -35}) for (String next : new String[] {kind, "primary"}) {
            double dx = Math.cos(Math.toRadians(turn)), dz = Math.sin(Math.toRadians(turn));
            // The first street goes straight on from the bridge, the other turns off at its end.
            var now = new Drawn(town(BANKS, RIVER, street(-60, 64, 34, 64, kind), bridge(34, 64, 94, 64, kind), street(94, 64, 94 + 60 * dx, 64 + 60 * dz, next)));
            String what = kind + " to " + next + " at " + turn;
            check(now, what);
            int posts = 0;
            for (int z = 1; z < SIZE - 1; z++) for (int x = 1; x < SIZE - 1; x++) if (now.post(x, z)) {
                int x0 = x, z0 = z;
                posts++;
                // Three blocks before the water there is ground at each side.
                assertTrue(x >= 36 && x < 92, () -> what + ": a post on land" + now.map(x0, z0));
                assertTrue(now.drop(x, z, true) >= 2, () -> what + ": a post without a drop" + now.map(x0, z0));
            }
            assertTrue(posts >= 2 * 48, what + ": " + posts);
        }
    }

    @Test void aStreetAcrossTheEndStaysOpenToo() {
        // The bridge ends in the middle of a street along the bank.
        var now = new Drawn(town(BANKS, RIVER, street(94, -60, 94, 190, "secondary"), bridge(34, 64, 94, 64, "minor"), street(-60, 64, 34, 64, "minor")));
        check(now, "across");
        for (int z = 1; z < SIZE - 1; z++) for (int x = 90; x < SIZE - 1; x++) assertFalse(now.post(x, z), now.map(x, z));
    }

    @Test void twoDecksSideBySideHaveNothingBetweenThem() {
        // Both halves of one road, closer together than they are wide, and then with a gap between them.
        for (double apart : new double[] {7, 8, 9, 14}) {
            var now = new Drawn(town(BANKS, RIVER, bridge(34, 60, 94, 60, "primary"), bridge(94, 60 + apart, 34, 60 + apart, "primary")));
            check(now, apart + " apart");
            int inner = 0;
            boolean gap = false;
            for (int z = 60; z < 60 + apart; z++) {
                if (now.post(64, z)) inner++;
                gap |= !now.deck(64, z);
            }
            assertEquals(apart == 14, gap);
            assertEquals(gap ? 2 : 0, inner, apart + " apart" + now.map(64, 64));
        }
    }

    @Test void decksOfTwoHeightsSideBySideHaveARailingEach() {
        // Another road, one layer up: five blocks higher in the middle.
        Road low = bridge(34, 60, 94, 60, "primary"), up = bridge(34, 68, 94, 68, "primary");
        Road high = new Road(up.x(), up.z(), up.endX(), up.endZ(), up.kind(), false, true, false, 2, 0, 0, up.info());
        var now = new Drawn(town(BANKS, RIVER, low, high));
        int inner = 0;
        for (int z = 60; z < 68; z++) {
            assertTrue(now.deck(64, z));
            if (now.post(64, z)) inner++;
        }
        // The lower one ends under the upper one's edge, and there it goes down to the water.
        assertEquals(2, inner, now.map(64, 64));
    }

    @Test void aStreetThatStartsLowerThanTheDeckStaysOpen() {
        // Right past the end of the bridge the ground is six blocks lower.
        for (double turn : new double[] {0, 30}) {
            double dx = Math.cos(Math.toRadians(turn)), dz = Math.sin(Math.toRadians(turn));
            var now = new Drawn(town((x, z) -> x >= 40 && x < 88 ? 55 : x > 94 ? 58 : 64, RIVER, street(-60, 64, 34, 64, "secondary"), bridge(34, 64, 94, 64, "secondary"),
                    street(94, 64, 94 + 60 * dx, 64 + 60 * dz, "secondary")));
            int ends = 0;
            for (int x = 94; x < 104; x++) for (int z = 50; z < 80; z++) if (way(List.of(bridge(34, 64, 94, 64, "secondary"), street(94, 64, 94 + 60 * dx, 64 + 60 * dz, "secondary")), x, z, 3)) {
                if (now.deck(x, z) && now.drop(x, z, true) >= 2) ends++;
                assertFalse(now.post(x, z), now.map(x, z));
            }
            assertTrue(ends > 0, now.map(94, 64));
        }
    }

    @Test void aDeckAlongASlopeHasNoRailingInside() {
        for (int edge = 60; edge < 70; edge++) {
            int from = edge;
            var now = new Drawn(town((x, z) -> x >= 40 && x < 88 ? 55 : z >= from ? 71 : 64, RIVER, bridge(20, 64, 108, 64, "secondary")));
            for (int x = 24; x < 104; x++) for (int z = 1; z < SIZE - 1; z++) if (now.post(x, z)) assertTrue(now.drop(x, z, true) >= 2, edge + ": inside" + now.map(x, z));
        }
    }

    @Test void aBridgeThatLeadsNowhereIsClosedAtItsEnd() {
        var now = new Drawn(town(BANKS, RIVER, street(-60, 64, 34, 64, "path"), bridge(34, 64, 70, 64, "path")));
        check(now, "pier");
        int last = 70;
        while (now.deck(last + 1, 64)) last++;
        assertTrue(now.post(last, 64), now.map(70, 64));
    }

    @Test void thePiecesOfAStreetBehindTheEndAreOneWay() {
        // The map has its next point right behind the bridge, nearer than the deck reaches round its end.
        for (String kind : new String[] {"path", "minor", "primary", "motorway"}) for (double piece : new double[] {.6, 1, 2, 3}) for (double turn : new double[] {0, 30, 60, 90, -45}) for (int lower : new int[] {64, 58}) {
            double dx = Math.cos(Math.toRadians(turn)), dz = Math.sin(Math.toRadians(turn));
            List<Road> roads = List.of(street(-60, 64, 34, 64, kind), bridge(34, 64, 94, 64, kind), street(94, 64, 94 + piece, 64, kind), street(94 + piece, 64, 94 + piece + 60 * dx, 64 + 60 * dz, kind));
            var now = new Drawn(town((x, z) -> x >= 40 && x < 88 ? 55 : x > 94 ? lower : 64, RIVER, roads.toArray(Road[]::new)));
            String what = kind + ", " + piece + ", " + turn + ", " + lower;
            check(now, what);
            for (int x = 94; x < 112; x++) for (int z = 40; z < 90; z++) if (way(roads, x, z, kind.equals("path") ? 1 : 3)) {
                int x0 = x, z0 = z;
                assertFalse(now.post(x, z), () -> what + ": across the way" + now.map(x0, z0));
            }
        }
    }

    @Test void aJunctionUnderTheEndIsOpenBothWays() {
        for (String kind : new String[] {"secondary", "motorway"}) for (int far : new int[] {1, 4}) {
            List<Road> roads = List.of(bridge(34, 64, 94, 64, kind), street(94, 64, 94 + far, 64, kind), street(94 + far, -60, 94 + far, 190, kind));
            var now = new Drawn(town((x, z) -> x >= 40 && x < 88 ? 55 : x > 94 ? 58 : 64, RIVER, roads.toArray(Road[]::new)));
            for (int x = 94; x < 112; x++) for (int z = 48; z < 80; z++) if (way(roads, x, z, 3)) assertFalse(now.post(x, z), kind + ", " + far + now.map(x, z));
        }
    }

    @Test void aNarrowWayBetweenWaterStaysOpen() {
        // Dry ground is only as wide as the path, and its first piece is a block long.
        for (int wide : new int[] {1, 2}) for (double piece : new double[] {1, 30}) {
            var now = new Drawn(town((x, z) -> x < 40 || x >= 70 && Math.abs(z - 64) <= wide ? 64 : 55, (x, z) -> x < 40 || x >= 70 && Math.abs(z - 64) <= wide ? DRY : 60,
                    bridge(34, 64, 70, 64, "path"), street(70, 64, 70 + piece, 64, "path"), street(70 + piece, 64, 110, 64, "path")));
            for (int x = 60; x < 100; x++) for (int z = 63; z <= 64; z++) assertFalse(now.post(x, z), piece + now.map(x, 64));
            for (int x = 44; x < 70; x++) assertEquals(2, (now.post(x, 61) ? 1 : 0) + (now.post(x, 62) ? 1 : 0) + (now.post(x, 65) ? 1 : 0) + (now.post(x, 66) ? 1 : 0), now.map(x, 64));
        }
    }

    @Test void aStreetOnTheMapThatGoesIntoDeepWaterOpensNothing() {
        // The path goes on over the river on the map, but is no bridge there, so nothing is built.
        for (double piece : new double[] {1, 2, 60}) {
            var now = new Drawn(town(BANKS, RIVER, street(-60, 64, 34, 64, "path"), bridge(34, 64, 70, 64, "path"), street(70, 64, 70 + piece, 64, "path"), street(70 + piece, 64, 190, 64, "path")));
            int last = 70;
            while (now.deck(last + 1, 64)) last++;
            assertTrue(now.post(last, 64), piece + now.map(70, 64));
        }
    }

    @Test void aHighDeckOverTheEndOfALowBridgeKeepsItsRailing() {
        Road up = bridge(67, 0, 67, 127, "secondary");
        for (int at : new int[] {60, 64, 67, 70}) {
            var now = new Drawn(town(BANKS, RIVER, street(-60, 64, 34, 64, "minor"), bridge(34, 64, at, 64, "minor"), street(at, 64, 190, 64, "minor"),
                    new Road(up.x(), up.z(), up.endX(), up.endZ(), up.kind(), false, true, false, 3, 0, 0, up.info())));
            for (int z = 48; z < 80; z++) {
                int west = 67, east = 67;
                while (now.deck(west - 1, z) && now.top(west - 1, z) >= 66) west--;
                while (now.deck(east + 1, z) && now.top(east + 1, z) >= 66) east++;
                assertTrue(now.post(west, z) && now.post(east, z), at + ", " + z + ": " + west + " to " + east + now.map(67, z));
            }
        }
    }

    @Test void aJointAboveAStreetIsNoEnd() {
        // Two pieces of one bridge meet over a street in a cutting.
        var now = new Drawn(town((x, z) -> Math.abs(x - 64) < 20 && z != 64 ? 44 : 64, (x, z) -> DRY, bridge(34, 64, 64, 64, "secondary"), bridge(64, 64, 94, 64, "secondary"), street(64, -60, 64, 190, "minor")));
        for (int x = 60; x < 68; x++) {
            int posts = 0;
            for (int z = 50; z < 80; z++) if (now.post(x, z)) posts++;
            assertEquals(2, posts, now.map(x, 64));
        }
    }

    @Test void theGroundBesideADeckIsTheOneTheStreetLeaves() {
        // Streets through humps cut into them, and the deck beside goes by the cut.
        Random random = new Random(11);
        for (int round = 0; round < 60; round++) {
            double a = random.nextDouble() * 6, b = random.nextDouble() * 6, side = 5 + random.nextInt(8), high = 2 + random.nextInt(4);
            IntBinaryOperator land = (x, z) -> 64 + (int) Math.round(high * Math.sin(x / 4. + a) + high * Math.sin(z / 5. + b));
            var now = new Drawn(town(land, (x, z) -> DRY, bridge(20, 64, 108, 64, "secondary"), street(-60, 64 + side, 190, 64 + side, "secondary"), street(64, -60, 64, 190, "minor")));
            for (int x = 24; x < 104; x++) for (int z = 40; z < 90; z++) if (now.deck(x, z)) {
                int x0 = x, z0 = z, r = round;
                if (now.post(x, z)) {
                    boolean drop = now.drop(x, z, true) >= 2;
                    for (int[] to : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) drop |= now.deck(x + to[0], z + to[1]) && now.top(x, z) - now.top(x + to[0], z + to[1]) >= 3;
                    boolean any = drop;
                    assertTrue(any, () -> "round " + r + ": a post without a drop" + now.map(x0, z0));
                } else assertTrue(now.drop(x, z, false) < 2, () -> "round " + r + ": open to a drop" + now.map(x0, z0));
            }
        }
    }

    @Test void halfAStepDownToACourtIsNoDrop() {
        // The courts of a centre are paved in half blocks.
        int decks = 0, halves = 0;
        for (int slope = 5; slope < 30; slope++) {
            int by = slope;
            var town = new CityStreetsTest.Town((x, z) -> 64 + Math.floorDiv(x + z, by), "Italy", new Features(CityStreetsTest.centre(12), List.of(bridge(53, 20, 53, 30, "path"), bridge(53, 40, 53, 90, "path"), bridge(53, 96, 53, 102, "path"))));
            var now = new Drawn(town);
            for (int x = 48; x < 58; x++) for (int z = 12; z < 110; z++) if (now.deck(x, z)) {
                decks++;
                for (int dx = -1; dx <= 1; dx += 2) if (!now.deck(x + dx, z) && now.cells[x + dx][z] != null && now.cells[x + dx][z].state(now.top(x + dx, z), 1, CitySampling.NEAR) instanceof BlockState top && top.getBlock() instanceof net.minecraft.world.level.block.SlabBlock) halves++;
                if (now.post(x, z)) assertTrue(now.drop(x, z, true) >= 2, by + ": a post without a drop" + now.map(x, z));
            }
        }
        assertTrue(decks > 1000 && halves > 100, decks + ", " + halves);
    }

    @Test void onAnyGroundADropHasARailingAndNothingElseHas() {
        Random random = new Random(7);
        String[] kinds = {"path", "minor", "secondary", "primary"};
        int posts = 0;
        for (int round = 0; round < 40; round++) {
            double a = random.nextDouble() * 6, b = random.nextDouble() * 6, x = 34 + random.nextDouble() * 20, z = 30 + random.nextDouble() * 60, turn = random.nextDouble() * 2 * Math.PI;
            double endX = x + 45 * Math.cos(turn), endZ = z + 45 * Math.sin(turn), on = turn + random.nextDouble() - .5;
            List<Road> roads = new ArrayList<>(List.of(bridge(x, z, endX, endZ, kinds[random.nextInt(4)]), street(endX, endZ, endX + 60 * Math.cos(on), endZ + 60 * Math.sin(on), kinds[random.nextInt(4)])));
            roads.add(street(x, z, x - 60 * Math.cos(turn), z - 60 * Math.sin(turn), kinds[random.nextInt(4)]));
            IntBinaryOperator land = (i, j) -> 64 + (int) Math.round(3 * Math.sin(i / 17. + a) + 3 * Math.cos(j / 13. + b));
            var now = new Drawn(town(land, (i, j) -> 62, roads.toArray(Road[]::new)));
            check(now, "round " + round);
            for (int i = 1; i < SIZE - 1; i++) for (int j = 1; j < SIZE - 1; j++) if (now.post(i, j)) {
                posts++;
                int x0 = i, z0 = j, r = round;
                boolean drop = now.drop(i, j, true) >= 2;
                for (int[] to : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) drop |= now.deck(i + to[0], j + to[1]) && now.top(i, j) - now.top(i + to[0], j + to[1]) >= 3;
                assertTrue(drop, () -> "round " + r + ": a post without a drop" + now.map(x0, z0));
            }
        }
        assertTrue(posts > 1000, "" + posts);
    }

    @Test void chunksAndFarLevelsAgree() {
        Road[] roads = {street(-60, 50, 34, 64, "primary"), bridge(34, 64, 94, 71, "primary"), street(94, 71, 160, 40, "primary"), bridge(30, 20, 96, 96, "path"), street(94, 71, 94, 190, "path")};
        var town = town(BANKS, RIVER, roads);
        for (int level = 1; level <= 3; level++) {
            int step = 1 << level, decks = 0, posts = 0;
            for (int cx = 0; cx < SIZE / (16 * step); cx++) for (int cz = 0; cz < SIZE / (16 * step); cz++) {
                CityPlan far = town.plan(cx, cz, level);
                for (int i = 0; i < 256; i++) {
                    int x = (cx * 16 + (i & 15)) * step + step / 2, z = (cz * 16 + (i >> 4)) * step + step / 2;
                    CityPlan.Cell near = town.cell(x, z);
                    // The small one isn't drawn from so far away.
                    if (!deck(far.cells[i])) continue;
                    decks++;
                    if (post(near)) posts++;
                    assertEquals(near.top(), far.cells[i].top(), "level " + level + " at " + x + ", " + z);
                }
            }
            assertTrue(decks > posts && posts > 0, level + ": " + decks + ", " + posts);
        }
        // One column by itself, as trees ask for it.
        for (int z = 8; z < SIZE; z += 3) for (int x = 30; x < 100; x++) {
            CityPlan.Cell whole = town.cell(x, z), one = CityPlan.placementCell(x, z, town, town.local(x & ~15, z & ~15, 16), f -> new CityBuilding(f, 1234, town));
            assertEquals(post(whole), post(one), x + ", " + z);
        }
    }

    /** Checks that what the map leaves out of a square, being too far away, makes no difference, near or far. */
    private static int whole(CityStreetsTest.Town town, String what) {
        var whole = new CityStreetsTest.Town(town.land, "Italy", town.features);
        whole.water = town.water;
        whole.map = (x, z, width) -> town.features;
        int posts = 0;
        for (int level = 0; level <= 3; level++) {
            int step = 1 << level;
            for (int cx = 0; cx < SIZE / (16 * step); cx++) for (int cz = 0; cz < SIZE / (16 * step); cz++) {
                CityPlan plan = town.plan(cx, cz, level);
                for (int i = 0; i < 256; i++) {
                    int x = (cx * 16 + (i & 15)) * step + step / 2, z = (cz * 16 + (i >> 4)) * step + step / 2;
                    if (!deck(plan.cells[i])) continue;
                    if (post(plan.cells[i])) posts++;
                    assertEquals(post(whole.cell(x, z)), post(plan.cells[i]), what + ", level " + level + " at " + x + ", " + z);
                }
            }
        }
        return posts;
    }

    @Test void roadsBeyondTheMarginOfTheMapCount() {
        // A wide road whose bank ends right beside the chunk, and whose middle is too far away for it.
        Random random = new Random(5);
        int beside = 0;
        for (int round = 0; round < 1500; round++) {
            double x = 34.05 + random.nextDouble() * .9, edge = 12 + random.nextDouble() * 3;
            int under = 50 + random.nextInt(20), next = 50 + random.nextInt(20), there = 50 + random.nextInt(20), from = 16 + random.nextInt(18);
            Road wide = new Road(x, -60, x, 190, random.nextBoolean() ? "motorway" : "primary", false, false, false, 0, 0, 0, new CitySource.RoadInfo(0, false, false, 6 + random.nextInt(10), 0, 0, "", "", "Italy", random.nextBoolean()));
            var town = town((i, j) -> i < 16 ? under : i < from ? next : there, (i, j) -> DRY, wide, bridge(edge, 2, edge, 62, "path"));
            CityPlan.Cell near = town.cell(15, 33), far = town.plan(0, 1, 1).cells[7];
            if (!deck(near)) continue;
            beside++;
            assertEquals(post(far), post(near), "round " + round);
        }
        assertTrue(beside > 300, "" + beside);
        String[] kinds = {"path", "minor", "primary", "motorway"};
        int posts = 0;
        for (int round = 0; round < 60; round++) {
            List<Road> roads = new ArrayList<>();
            double x = 0, z = random.nextDouble() * SIZE;
            // Ways in short pieces, some of them bridges, and some roads across.
            while (x < SIZE) {
                double length = random.nextInt(3) == 0 ? 1 + random.nextDouble() * 4 : 15 + random.nextDouble() * 20, turn = random.nextDouble() * 2 - 1, endX = x + length * Math.cos(turn), endZ = z + length * Math.sin(turn);
                String kind = kinds[random.nextInt(4)];
                roads.add(length > 10 && random.nextBoolean() ? bridge(x, z, endX, endZ, kind) : street(x, z, endX, endZ, kind));
                x = endX;
                z = endZ;
            }
            for (int i = 0; i < 3; i++) roads.add(street(random.nextDouble() * SIZE, -60, random.nextDouble() * SIZE, 190, kinds[random.nextInt(4)]));
            double a = random.nextDouble() * 6, b = random.nextDouble() * 6;
            posts += whole(town((i, j) -> 64 + (int) Math.round(4 * Math.sin(i / 9. + a) + 4 * Math.cos(j / 7. + b)), (i, j) -> 62, roads.toArray(Road[]::new)), "round " + round);
        }
        assertTrue(posts > 1000, "" + posts);
    }

    @Test void aSpanThatStartsInTheNextChunkCounts() {
        // The side span of a suspension bridge starts at x = 16, over a slope, and a footbridge runs along its edge.
        List<CitySource.Building> towers = new ArrayList<>();
        for (int x : new int[] {656, 1936}) {
            for (int z : new int[] {-15, 10}) towers.add(part(towers.size() + 1, x - 4, z, 8, 5, 225, 13));
            int[] bases = {48, 73, 111, 151, 185, 215}, tops = {52, 75, 121, 161, 193, 223};
            for (int i = 0; i < 6; i++) towers.add(part(towers.size() + 1, x - 2, -15, 4, 30, tops[i], bases[i]));
        }
        List<Road> roads = new ArrayList<>(List.of(bridge(13.5, 9.5, 13.5, 60, "path")));
        double[] cuts = {16.4, 313, 655, 846, 847, 1168, 1556, 1936, 2279, 2576};
        for (double z : new double[] {-4.5, 4.5, -12.5, 12.5}) for (int i = 1; i < cuts.length; i++) if (i > 1 || Math.abs(z) < 8) roads.add(new Road(cuts[i - 1], z, cuts[i], z, Math.abs(z) < 8 ? "motorway" : "path", false, true, true, 2, i == 1 ? 0 : 100, 100));
        var town = new CityStreetsTest.Town((x, z) -> x < 16 || x < 100 && Math.abs(z) < 7 || x > 2400 ? 64 : x < 100 ? 50 : -20, "Italy", new Features(List.of(), roads));
        town.water = (x, z) -> x >= 100 && x <= 2400 ? 0 : DRY;
        town.bridges = new CityBridges((x, z, width) -> new Features(towers, town.local(x, z, width).roads()));
        assertEquals(1, town.bridges.spans(16, 0, 1, town).size());
        assertEquals(0, town.bridges.spans(0, 0, 16, town).size());
        CityBridges.Span span = town.bridges.spans(16, 0, 1, town).getFirst();
        int open = 0;
        for (int z = 9; z < 40; z++) {
            CityPlan.Cell near = town.cell(15, z), far = town.plan(0, z >> 5, 1).cells[(z >> 1 & 15) * 16 + 7];
            boolean beside = span.sample(16, z + 1, 1) instanceof CityBridges.Slice slice && slice.deck != Integer.MAX_VALUE;
            if (beside) open++;
            assertTrue(deck(near), "" + z);
            assertEquals(!beside, post(near), "at " + z);
            if ((z & 1) == 1) assertEquals(!beside, post(far), "far at " + z);
        }
        assertTrue(open > 0);
    }

    private static CitySource.Building part(int id, double x, double z, double w, double d, int height, int base) {
        return new CitySource.Building(id, List.of(new double[] {x, z, x + w, z, x + w, z + d, x, z + d}), height, base, "#bf4e3b");
    }
}

package io.earthplatform.minecraft.cubic.earth;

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

    /** Whether a column is on the way of a street that touches the end of a bridge, past that end. */
    private static boolean way(List<Road> roads, int x, int z, double wide) {
        for (Road bridge : roads) if (bridge.bridge()) for (double[] end : new double[][] {{bridge.x(), bridge.z()}, {bridge.endX(), bridge.endZ()}})
            for (Road street : roads) if (!street.bridge() && Line2D.ptSegDist(street.x(), street.z(), street.endX(), street.endZ(), end[0], end[1]) < .5
                    && Math.hypot(x + .5 - end[0], z + .5 - end[1]) < 12 && Line2D.ptSegDist(street.x(), street.z(), street.endX(), street.endZ(), x + .5, z + .5) <= wide) return true;
        return false;
    }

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
}

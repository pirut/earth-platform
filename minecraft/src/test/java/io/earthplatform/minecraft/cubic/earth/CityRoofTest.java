package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.play.EarthCountries;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** The roofs of streets-v4: their shape, what they are made of, and how that goes by the part of the world. */
class CityRoofTest {
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    private static final List<CityRoofKit> KITS = List.of(CityRoofKit.RED_TILE, CityRoofKit.SLATES, CityRoofKit.NORTHERN, CityRoofKit.SOUTHERN, CityRoofKit.AMERICAN,
            CityRoofKit.LATIN, CityRoofKit.HIGHLAND, CityRoofKit.ANDEAN, CityRoofKit.AFRICAN, CityRoofKit.DESERT, CityRoofKit.INDIAN, CityRoofKit.TROPICAL,
            CityRoofKit.CHINESE, CityRoofKit.JAPANESE, CityRoofKit.AUSTRALIAN);

    /** Flat land in one part of the world. */
    private static class Land implements CityPlan.Terrain {
        final CityRoofKit kit;
        final List<Building> buildings = new ArrayList<>();
        Land(CityRoofKit kit) { this.kit = kit; }
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public int realm(int x, int z) { return Ecoregions.PALEARCTIC; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return kit; }
        @Override public CitySource.Features nearby(int x0, int z0, int width) {
            return new CitySource.Features(buildings, List.of(new Road(-60, -14, 80, -14, "residential", false, false, false, 0, 0, 0)));
        }
        CityBuilding add(long id, int height, CityUse use, double... outline) {
            Building made = new Building(id, List.of(outline), height, 0, "", null, use);
            buildings.add(made);
            return new CityBuilding(made, 1234, this);
        }
    }

    private static double[] box(double x, double z, double w, double d) { return new double[]{x, z, x + w, z, x + w, z + d, x, z + d}; }

    private static double[] turned(double[] ring, double degrees) {
        double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
        double[] out = new double[ring.length];
        for (int i = 0; i < ring.length; i += 2) {
            out[i] = ring[i] * cos - ring[i + 1] * sin + .37;
            out[i + 1] = ring[i] * sin + ring[i + 1] * cos + .21;
        }
        return out;
    }

    private static int over(CityRoof roof, double x, double z) { return roof.top(x, z) >> 8; }

    @Test void aPlainHouseHasOneStraightRidgeAlongItsLongSide() {
        for (double pitch : new double[]{.5, 1}) for (int degrees : new int[]{0, 3, 20, 45, 90, 133}) for (int depth = 6; depth <= 11; depth++) {
            CityRoof roof = CityRoof.of(List.of(turned(box(0, 0, 18, depth), degrees)), pitch, 7, false);
            String where = pitch + ", " + depth + " deep, turned " + degrees;
            assertTrue(roof.rise >= 1 && roof.rise <= Math.ceil(depth / 2.0 * pitch), where + ": " + roof.rise);
            double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
            for (double u = 2; u <= 16; u += .5) {
                double x = u*cos - depth/2.0*sin + .37, z = u*sin + depth/2.0*cos + .21;
                assertTrue(over(roof, x, z) >= roof.rise - 1, where + ": a gap in the ridge at " + u);
            }
            // Never down on the way up, nor two blocks at once.
            for (double u = 2; u <= 16; u++) for (int side = 0; side < 2; side++) {
                int last = 0;
                for (double v = .1; v < depth/2.0; v += .25) {
                    double w = side == 0 ? v : depth - v;
                    int here = over(roof, u*cos - w*sin + .37, u*sin + w*cos + .21);
                    assertTrue(here >= last && here <= last + 1, where + ": from " + last + " to " + here);
                    last = here;
                }
            }
        }
    }

    @Test void nooksInTheWallsLeaveTheRidgeStraight() {
        // A bay in front, a notch behind and a corner that is not quite square.
        double[] ring = {0, 0, 6, 0, 6, -1, 10, -1, 10, 0, 18, .4, 18, 9, 9, 9, 9, 8, 7, 8, 7, 9, 0, 9};
        CityRoof roof = CityRoof.of(List.of(ring), 1, 7, false);
        assertTrue(roof.rise >= 3);
        Set<Integer> ridge = new HashSet<>();
        for (int x = 0; x < 18; x++) {
            int best = 0;
            for (int z = 0; z < 9; z++) best = Math.max(best, over(roof, x + .5, z + .5));
            assertEquals(roof.rise, best, "at " + x);
            for (int z = 0; z < 9; z++) if (over(roof, x + .5, z + .5) == best) ridge.add(z);
        }
        assertTrue(ridge.size() <= 2, "the ridge wanders: " + ridge);
    }

    /** Whether a point lies in an outline. */
    private static boolean in(double[] r, double x, double z) {
        boolean in = false;
        for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
            if (r[j+1] > z != r[i+1] > z && x < r[j] + (z - r[j+1]) * (r[i] - r[j]) / (r[i+1] - r[j+1])) in = !in;
        return in;
    }

    /** Checks each pair of neighbouring columns well inside an outline, and the stairs near its walls. */
    private static void smooth(double[] ring, boolean hip, String what) {
        for (double pitch : new double[]{.5, 1}) {
            CityRoof roof = CityRoof.of(List.of(ring), pitch, 7, hip);
            int x0 = Integer.MAX_VALUE, z0 = x0, x1 = -x0, z1 = x1;
            for (int i = 0; i < ring.length; i += 2) {
                x0 = Math.min(x0, (int) Math.floor(ring[i])); x1 = Math.max(x1, (int) Math.ceil(ring[i]));
                z0 = Math.min(z0, (int) Math.floor(ring[i+1])); z1 = Math.max(z1, (int) Math.ceil(ring[i+1]));
            }
            for (int z = z0; z < z1; z++) for (int x = x0; x < x1; x++) {
                if (!in(ring, x + .5, z + .5)) continue;
                int here = roof.top(x + .5, z + .5), shape = here & 255;
                for (Direction way : Direction.Plane.HORIZONTAL) {
                    double ox = x + .5 + way.getStepX(), oz = z + .5 + way.getStepZ();
                    if (!in(ring, ox, oz)) continue;
                    int step = Math.abs((roof.top(ox, oz) >> 8) - (here >> 8));
                    assertTrue(step < 2, what + ", pitch " + pitch + ": " + step + " blocks at once at " + x + ", " + z + " in " + java.util.Arrays.toString(ring));
                }
                if (shape < CityRoof.STAIRS) continue;
                Direction up = Direction.from2DDataValue(shape - CityRoof.STAIRS);
                assertTrue(in(ring, x + .5 + up.getStepX(), z + .5 + up.getStepZ()), what + ": stairs face out at " + x + ", " + z + " in " + java.util.Arrays.toString(ring));
            }
        }
    }

    /** Corners round a middle, each at a distance of its own. */
    private static double[] round(int corners, java.util.function.IntToDoubleFunction far) {
        double[] out = new double[corners * 2];
        for (int i = 0; i < corners; i++) {
            out[i*2] = Math.cos(i * 2 * Math.PI / corners) * far.applyAsDouble(i);
            out[i*2 + 1] = Math.sin(i * 2 * Math.PI / corners) * far.applyAsDouble(i);
        }
        return out;
    }

    private static final double[] CROSS = {8, 0, 16, 0, 16, 8, 24, 8, 24, 16, 16, 16, 16, 24, 8, 24, 8, 16, 0, 16, 0, 8, 8, 8};
    private static final double[] OFFSET = {0, 0, 12, 0, 12, 3, 24, 3, 24, 11, 12, 11, 12, 8, 0, 8};

    @Test void outlinesThatAreNoRectanglesGetNoWings() {
        for (boolean hip : new boolean[]{true, false}) {
            smooth(new double[]{0, 0, 16, 0, 8, 14}, hip, "a triangle");
            smooth(round(32, i -> 8), hip, "a circle");
            smooth(round(6, i -> 9), hip, "a hexagon");
        }
        // Halves of a triangle's box are as large together as the triangle, but one of them is not in it.
        CityRoof triangle = CityRoof.of(List.of(new double[]{0, 0, 16, 0, 8, 14}), 1, 7, true);
        assertTrue(over(triangle, 5.5, 4.5) >= 2 && Math.abs(over(triangle, 5.5, 4.5) - over(triangle, 10.5, 4.5)) <= 1, "both sides slope");
    }

    @Test void aWingEndsWhereItEndsAndOnlyThoseThatFillOneBoxAreJoined() {
        smooth(CROSS, true, "a cross");
        smooth(OFFSET, true, "two halves out of line");
        CityRoof cross = CityRoof.of(List.of(CROSS), 1, 7, false);
        // The ends of its arms are gables, and nothing of their ridge stands over the slope of another arm.
        for (int i = 0; i < 24; i++) for (int j = 0; j < 23; j++) if (in(CROSS, i + .5, j + .5) && in(CROSS, i + .5, j + 1.5))
            assertTrue(Math.abs(over(cross, i + .5, j + .5) - over(cross, i + .5, j + 1.5)) < 2, "at " + i + ", " + j);
        CityRoof two = CityRoof.of(List.of(OFFSET), 1, 7, false);
        for (double x = .5; x < 24; x++) for (double z : x < 12 ? new double[]{.3, 7.7} : new double[]{3.3, 10.7}) assertEquals(0, over(two, x, z), "eaves at " + x + ", " + z);
    }

    @Test void oddOutlinesHaveNoStepsInTheirSlopes() {
        var random = new java.util.Random(7);
        for (int n = 0; n < 400; n++) {
            double angle = random.nextInt(90);
            double a = 6 + random.nextInt(9), b = 6 + random.nextInt(9), c = 6 + random.nextInt(9), d = 6 + random.nextInt(9), e = 1 + random.nextInt(6);
            smooth(turned(new double[]{0, 0, a + b, 0, a + b, c, a, c, a, c + d, 0, c + d}, angle), true, "an L");
            smooth(turned(new double[]{0, 0, a, 0, a, e, a + b, e, a + b, e + c, a, e + c, a, c, 0, c}, angle), true, "two halves");
            smooth(turned(new double[]{0, 0, a + b + c, 0, a + b + c, d, a + b, d, a + b, d + e + 4, a, d + e + 4, a, d, 0, d}, angle), true, "a T");
            smooth(round(3 + random.nextInt(30), i -> 8), true, "a polygon");
            double[] far = new double[12];
            for (int i = 0; i < far.length; i++) far[i] = 7 + random.nextDouble() * 6;
            smooth(round(12, i -> far[i]), true, "an odd outline");
        }
    }

    @Test void wingsMeetInAValley() {
        double[] ring = {0, 0, 24, 0, 24, 8, 8, 8, 8, 22, 0, 22};
        CityRoof roof = CityRoof.of(List.of(ring), 1, 7, false);
        for (int x = 4; x < 23; x++) assertTrue(over(roof, x + .5, 4) >= roof.rise - 1, "one wing");
        for (int z = 4; z < 21; z++) assertTrue(over(roof, 4, z + .5) >= roof.rise - 1, "the other");
        // Along the slope inside the corner both go down to the valley, and nothing stands in it.
        assertTrue(over(roof, 7.9, 7.9) <= 1);
    }

    @Test void stairsGoUpToTheRidge() {
        CityRoof roof = CityRoof.of(List.of(box(0, 0, 18, 8)), 1, 7, false);
        for (int x = 2; x < 16; x++) {
            assertEquals(CityRoof.STAIRS + Direction.SOUTH.get2DDataValue(), roof.top(x + .5, .5) & 255);
            assertEquals(CityRoof.STAIRS + Direction.NORTH.get2DDataValue(), roof.top(x + .5, 7.5) & 255);
        }
        BlockState stair = CityRoof.state(CityRoofKit.BRICK, CityRoof.STAIRS + Direction.SOUTH.get2DDataValue());
        assertTrue(stair.is(Blocks.BRICK_STAIRS));
        assertEquals(Direction.SOUTH, stair.getValue(StairBlock.FACING));
    }

    /** Buildings of every size, height and use a town has. */
    private static List<CityBuilding> town(CityRoofKit kit) {
        List<CityBuilding> out = new ArrayList<>();
        CityUse[] uses = {CityUse.UNKNOWN, CityUse.HOME, CityUse.HOME, CityUse.OFFICE, CityUse.WORSHIP, CityUse.RETAIL, CityUse.UNKNOWN};
        int[] heights = {5, 7, 9, 11, 14, 20, 28, 40, 60, 90};
        for (int i = 0; i < 280; i++) {
            double w = 7 + i % 5 * 4, d = 7 + i % 3 * 5;
            out.add(new Land(kit).add(100 + i * 31L, heights[i % 10], uses[i % 7], turned(box(i % 20 * 40, i / 20 * 40, w, d), i * 13 % 90)));
        }
        return out;
    }

    /** What stands at the top of each column of a building, close up. */
    private static List<BlockState> tops(CityBuilding b) {
        List<BlockState> out = new ArrayList<>();
        for (int z = (int) Math.floor(b.minZ); z <= b.maxZ; z++) for (int x = (int) Math.floor(b.minX); x <= b.maxX; x++) {
            var s = b.column(x + .5, z + .5, 1);
            if (s != null) out.add(s.shell(s.roof()));
        }
        return out;
    }

    private static final Set<Block> GREEN = Set.of(Blocks.WAXED_WEATHERED_CUT_COPPER, Blocks.WAXED_OXIDIZED_CUT_COPPER, Blocks.WAXED_EXPOSED_CUT_COPPER, Blocks.DARK_PRISMARINE,
            Blocks.PRISMARINE_BRICKS, Blocks.CYAN_TERRACOTTA);

    @Test void noRoofIsGreenOrOfGlassAndFewTowersAreDark() {
        int towers = 0, dark = 0;
        for (CityRoofKit kit : KITS) for (CityBuilding b : town(kit)) {
            assertFalse(GREEN.contains(b.roofMaterial), b.roofMaterial.toString());
            assertFalse(tops(b).stream().anyMatch(s -> s.getBlock() instanceof StainedGlassBlock || GREEN.contains(s.getBlock())), "panes or copper on " + b.use);
            if (!b.tower) continue;
            towers++;
            if (Set.of(Blocks.BLACK_CONCRETE, Blocks.GRAY_CONCRETE, Blocks.POLISHED_BLACKSTONE, Blocks.POLISHED_DEEPSLATE, Blocks.CYAN_TERRACOTTA).contains(b.wall)) dark++;
        }
        assertTrue(towers > 100, "towers " + towers);
        assertTrue(dark > 0 && dark < towers * .2, dark + " of " + towers + " towers are dark");
    }

    @Test void churchesAndOldTowersAreNoOfficeTowers() {
        var church = new Land(CityRoofKit.RED_TILE).add(5, 38, CityUse.WORSHIP, box(0, 0, 60, 22));
        assertTrue(church.nave && !church.tower && church.roof != null && church.roof.rise >= 8);
        var belfry = new Land(CityRoofKit.RED_TILE).add(6, 58, CityUse.UNKNOWN, box(0, 0, 9, 10));
        assertTrue(belfry.belfry && !belfry.tower && !belfry.home && belfry.roof != null);
        for (int id = 0; id < 40; id++) for (var b : List.of(new Land(CityRoofKit.RED_TILE).add(id, 38, CityUse.WORSHIP, box(id * 50, 0, 40, 20)),
                new Land(CityRoofKit.RED_TILE).add(id, 58, CityUse.UNKNOWN, box(id * 50, 0, 9, 10))))
            assertTrue(Set.of(Blocks.STONE_BRICKS, Blocks.SMOOTH_SANDSTONE, Blocks.BRICKS, Blocks.CALCITE).contains(b.wall), b.wall.toString());
        // The same slim shape among American or Japanese offices is one of them, and a mosque in a flat-roofed town has no ridge.
        assertTrue(new Land(CityRoofKit.JAPANESE).add(6, 58, CityUse.UNKNOWN, box(0, 0, 9, 10)).tower);
        assertNull(new Land(CityRoofKit.DESERT).add(5, 14, CityUse.WORSHIP, box(0, 0, 30, 22)).roof);
    }

    /** The same land on the shore of south Florida. */
    private static class Shore implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 25.8; }
        @Override public int realm(int x, int z) { return Ecoregions.NEARCTIC; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public boolean warmCoast(int x, int z) { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return CityRoofKit.AMERICAN; }
    }

    @Test void warmCoastsKeepTheirTilesOnStraightSlopes() {
        int pitched = 0, flat = 0;
        for (int i = 0; i < 240; i++) {
            var b = new CityBuilding(new Building(100 + i * 31L, List.of(turned(box(i * 60, 0, 10 + i % 4 * 5, 9 + i % 3 * 5), i * 13 % 90)), 6 + i % 9 * 6, 0, "", null, CityUse.UNKNOWN), 1234, new Shore());
            if (b.roof == null) { flat++; continue; }
            pitched++;
            assertTrue(Set.of(CityRoofKit.CLAY, CityRoofKit.BRICK, CityRoofKit.METAL, CityRoofKit.PALE).contains(b.tile), b.tile.toString());
            assertFalse(tops(b).stream().anyMatch(s -> GREEN.contains(s.getBlock()) || s.getBlock() instanceof StainedGlassBlock));
            assertTrue(tops(b).stream().anyMatch(s -> s.is(b.tile.full()) || s.is(b.tile.stairs()) || s.is(b.tile.slab())));
        }
        assertTrue(pitched > 40 && flat > 40, pitched + " pitched, " + flat + " flat");
    }

    @Test void theShareOfPitchedRoofsGoesByThePartOfTheWorld() {
        for (CityRoofKit kit : KITS) {
            int houses = 0, pitched = 0;
            for (int i = 0; i < 400; i++) {
                var b = new Land(kit).add(7 + i * 31L, 8, CityUse.HOME, box(i * 20, 0, 12, 9));
                houses++;
                if (b.roof != null) pitched++;
                assertEquals(b.roof != null, b.tile != null);
                assertTrue(b.top == b.ground + 8, "the roof is part of the mapped height");
            }
            assertEquals(kit.houses(), 100.0 * pitched / houses, 8);
        }
    }

    @Test void roomsStayUnderEveryKindOfRoof() {
        int pitched = 0, homes = 0, up = 0;
        for (CityRoofKit kit : KITS) for (int height : new int[]{5, 7, 8, 10, 11, 12, 13}) for (int id = 0; id < 6; id++) {
            Land land = new Land(kit);
            CityBuilding home = land.add(id, height, CityUse.HOME, turned(box(0, 0, 12, 9 + id % 4), id * 7));
            if (!home.home || home.rooms().plan == null) continue;
            homes++;
            if (home.roof != null) pitched++;
            var plan = home.rooms().plan;
            assertNotNull(plan);
            assertTrue(plan.floors() >= 1);
            if (CityHomeTest.staysUnderTheRoof(home)) up++;
            int doors = 0;
            for (int z = -14; z < 26; z++) for (int x = -14; x < 26; x++) {
                if (HomeCell.element(home.door().at(x, 0, 1, z)) == Element.DOOR) doors++;
            }
            assertEquals(1, doors, "front doors of " + height + " m");
        }
        // Eleven blocks under the eaves hold two storeys and one of three blocks, and no fourth one starts in the slope.
        for (CityRoofKit kit : List.of(CityRoofKit.RED_TILE, CityRoofKit.SLATES)) for (double wide : new double[]{12.7, 12.8, 12.9}) for (int deep = 14; deep <= 16; deep++) {
            CityBuilding home = new Land(kit).add(deep, 16, CityUse.HOME, box(0, 0, wide, deep));
            if (home.home && home.rooms().plan != null) CityHomeTest.staysUnderTheRoof(home);
        }
        assertTrue(homes > 300 && pitched > 150 && up > 60, pitched + " of " + homes + ", " + up + " with rooms in the roof");
    }

    @Test void guessedHeightsHoldTheStoreysTheyWereMadeOf() {
        int three = 0;
        for (CityRoofKit kit : KITS) for (int id = 0; id < 40; id++) for (int neighbours : new int[]{0, 11, 15, 21}) for (double w : new double[]{9, 16, 26}) {
            var plain = new Building(id, List.of(box(0, 0, w, 12)), 5, 0, "", null, CityUse.HOME);
            var b = new CityBuilding(plain, 1234, new Grown(kit, neighbours));
            // The guess is so many storeys and a roof. Those of a home are four blocks high, so that three are clear.
            int each = b.home ? 4 : 3, walls = b.rise > 0 ? b.height - b.rise - (b.home ? 0 : 1) : b.height - (b.home ? 1 : 2);
            assertEquals(0, walls % each, b.height + " high with a roof of " + b.rise);
            // Other buildings divide the same height into storeys of four, so that three blocks are clear there too.
            assertEquals(b.home || b.entered ? 4 : 3, b.storey);
            int storeys = walls / each;
            assertEquals(storeys <= 3, b.house, storeys + " storeys, " + b.height + " high");
            if (storeys == 3) three++;
            if (b.home) assertEquals(storeys, (Math.min(b.top, b.top - b.rise) - b.bottom()) / b.storey, "storeys that fit");
        }
        assertTrue(three > 100, "houses of three storeys " + three);
    }

    /** A street with and without heights on the map: nobody should see which is which. */
    @Test void guessedHomesAreAsHighAsTheirNeighbours() {
        for (CityRoofKit kit : KITS) for (int typical : new int[]{11, 14, 17, 20}) for (double[] plan : new double[][]{{6, 15}, {9, 12}, {12, 16}, {5, 18}}) {
            double sum = 0;
            int homes = 0;
            for (int id = 0; id < 600; id++) {
                var b = new CityBuilding(new Building(id * 77L + 5, List.of(box(0, 0, plan[0], plan[1])), 5, 0, "", null, CityUse.HOME), 1234, new Grown(kit, typical));
                if (!b.home) continue;
                homes++;
                sum += b.height;
            }
            assertTrue(homes > 300);
            assertEquals(typical, sum / homes, 1, plan[0] + " by " + plan[1] + " beside houses of " + typical + ", roofs of " + kit.pitch());
        }
    }

    /** Land where the map has no heights for houses, but does for those round them. */
    private record Grown(CityRoofKit kit, int typical) implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public int typicalHeight(int x, int z) { return typical; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return kit; }
    }

    @Test void chimneysStandOverTheRidgeAndAreAllBricks() {
        int stacks = 0;
        for (CityRoofKit kit : KITS) for (CityBuilding b : town(kit)) {
            for (int z = (int) Math.floor(b.minZ); z <= b.maxZ; z++) for (int x = (int) Math.floor(b.minX); x <= b.maxX; x++) {
                var s = b.column(x + .5, z + .5, 1);
                if (s == null || !s.chimney()) continue;
                stacks++;
                assertEquals(b.top + 1, s.roof(), "over the ridge");
                for (int y = s.eave(); y <= s.roof(); y++) assertTrue(s.shell(y).is(Blocks.BRICKS), "a stack of " + s.shell(y));
            }
            // And nothing else does.
            for (int z = (int) Math.floor(b.minZ); z <= b.maxZ; z++) for (int x = (int) Math.floor(b.minX); x <= b.maxX; x++) {
                var s = b.column(x + .5, z + .5, 1);
                assertTrue(s == null || s.chimney() || s.roof() <= b.top);
            }
        }
        assertTrue(stacks > 100, "chimneys " + stacks);
    }

    @Test void aRoofLeavesMappedHousesTheirStoreys() {
        int lofts = 0, full = 0;
        for (CityRoofKit kit : KITS) for (int height = 5; height <= 14; height++) {
            // Three clear blocks and a floor in every storey, two in the highest, under a roof of one at least.
            int whole = Math.max(1, (height - 2 + 1) / 4), slopes = 0;
            for (int depth = 5; depth <= 15; depth++) for (int id = 0; id < 20; id++) {
                var b = new Land(kit).add(id, height, CityUse.HOME, box(0, 0, 15, depth));
                if (b.roof == null) continue;
                slopes++;
                String what = height + " m high, " + depth + " deep, roof " + b.rise;
                assertTrue(b.rise >= 1, "still a roof");
                int room = b.top - b.rise - b.bottom();
                assertTrue((b.home ? CityHome.fit(room, b.storey) : room / b.storey) >= whole, what);
                if (b.home && b.rooms().plan != null) {
                    assertTrue(b.rooms().plan.floors() >= whole, what);
                    for (int f = 0; f < b.rooms().plan.floors() - 1; f++) {
                        // Six blocks under the lowest roof there is hold two storeys only if both are low, and eleven hold three only if the middle one is.
                        assertTrue(b.rooms().plan.floorHeight(f) >= 4 || room == 6 && b.rise == 1 || height == 11 && f == 1 && b.rooms().plan.floors() == 3, what + " has a low room");
                    }
                }
                // As many storeys as the map says, the highest one half in the roof.
                if (b.home && b.rooms().plan != null && b.rooms().plan.furnished() && (height == 8 || height == 11 || height == 12)) {
                    lofts++;
                    if (b.rooms().plan.floors() == CityHome.storeys(height)) full++;
                }
            }
            assertTrue(slopes > 0 || kit.houses() < 20 || height > kit.tallest() + 3, "pitched roofs " + slopes);
        }
        assertTrue(lofts > 1000 && full > .9 * lofts, full + " of " + lofts + " homes have the storeys of the map");
    }

    @Test void aRoofOfThreeInFourHasStairsToo() {
        for (int depth = 6; depth <= 14; depth++) {
            CityRoof roof = CityRoof.of(List.of(box(0, 0, 18, depth)), .75, 7, false);
            for (int z = 0; z < depth - 1; z++) {
                int here = roof.top(9.5, z + .5), next = roof.top(9.5, z + 1.5);
                if (next >> 8 > here >> 8) assertEquals(CityRoof.STAIRS + Direction.SOUTH.get2DDataValue(), here & 255, "a bare step at " + z + " of " + depth);
                if (next >> 8 < here >> 8) assertEquals(CityRoof.STAIRS + Direction.NORTH.get2DDataValue(), next & 255, "a bare step at " + z + " of " + depth);
            }
        }
    }

    @Test void theCubeOverARidgeHoldsTheRoomsItsChimneyNeeds() {
        int found = 0;
        for (int id = 0; id < 400 && found < 5; id++) for (int land = 60; land < 76; land++) {
            int ground = land;
            var made = new Building(id, List.of(box(0, 0, 12, 9)), 8, 0, "", null, CityUse.HOME);
            var terrain = new Land(CityRoofKit.RED_TILE) {
                @Override public int land(int x, int z) { return ground; }
            };
            terrain.buildings.add(made);
            var b = new CityBuilding(made, 1234, terrain);
            if (b.top % 16 != 15 || !b.home) continue;
            int x0 = 0, z0 = 0;
            CityPlan plan = CityPlan.build(x0, z0, 1, terrain, new CitySource.Features(List.of(made), List.of()), f -> b);
            int highest = java.util.Arrays.stream(plan.cells).filter(java.util.Objects::nonNull).mapToInt(CityPlan.Cell::top).max().orElse(0);
            assertEquals(highest > b.top ? 1 : 0, plan.rooms(b.top + 1, b.top + 16).size());
            if (highest > b.top) found++;
        }
        assertTrue(found > 0, "no chimney in a cube of its own");
    }

    @Test void aGuessNeverMakesATowerWithSlopes() {
        int high = 0;
        for (CityRoofKit kit : KITS) for (int id = 0; id < 200; id++) for (int neighbours : new int[]{30, 36, 40, 60}) {
            var plain = new Building(id, List.of(box(0, 0, 40, 20)), 5, 0, "", null, CityUse.HOME);
            var b = new CityBuilding(plain, 1234, new Grown(kit, neighbours));
            assertFalse(b.tower && b.roof != null, b.height + " high with a roof of " + b.rise);
            if (b.height > 30) high++;
        }
        assertTrue(high > 1000, "high ones " + high);
    }

    @Test void columnsLookUpTheirRoofsWithTheFirstOneAndEmptyLandNever() throws Exception {
        for (boolean built : new boolean[]{true, false}) try (var map = new EarthShorelineTest.SyntheticWorld((x, z) -> 8.0,
                (x, z) -> built ? io.earthplatform.geography.globe.WorldCoverSource.BUILT_UP : io.earthplatform.geography.globe.WorldCoverSource.GRASSLAND)) {
            int[] asked = {0};
            for (boolean edge : new boolean[]{false, true}) {
                asked[0] = 0;
                int level = 6, width = 16 << level, x0 = Math.floorDiv(map.homeX, width) * width, z0 = Math.floorDiv(map.homeZ, width) * width;
                var land = new Shore() {
                    @Override public CityRoofKit roofs(int x, int z) {
                        asked[0]++;
                        // The map can end in the middle of a column.
                        return edge && x == x0 + width / 2 && z == z0 + width / 2 ? null : CityRoofKit.DESERT;
                    }
                };
                var horizon = new CityHorizon(map.generator, level, x0 / width, z0 / width, (x, z, voxel, inferred) -> 7).roofs(land, 1234);
                assertEquals(0, asked[0], "asked before there was a roof");
                var plain = PLAIN.get();
                List<BlockState> walls = java.util.Arrays.asList(CityFront.unders(CityFront.DESERT));
                int roofs = 0;
                for (int j = 0; j < 16; j++) for (int i = 0; i < 16; i++) {
                    int x = x0 + (i << level) + (1 << level >> 1), z = z0 + (j << level) + (1 << level >> 1);
                    int[] sample = {70, io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY};
                    horizon.raise(x, z, sample);
                    var made = horizon.surface(x, z, sample[0], sample[1], 0, plain);
                    if (sample[0] == 70) continue;
                    roofs++;
                    assertFalse(made == plain);
                    assertFalse(TILED.contains(made.top().getBlock()), "the roofs of the place: " + made.top());
                    assertTrue(walls.contains(made.under()), "the walls of the place: " + made.under());
                }
                assertEquals(built, roofs > 50);
                assertTrue(built ? asked[0] > 0 && (edge || asked[0] == 1) : asked[0] == 0, asked[0] + " times asked");
            }
        }
    }

    /** The Andes tell desert from wet land by the rain. A stand-in has no more than the rows that were fetched for it. */
    @Test void standInsInTheAndesReadNoMoreOfTheClimateThanWasFetched() throws Exception {
        for (int rain : new int[]{100, 9000}) {
            var chelsa = EarthForestPlacementTest.chelsa(2900, 2950, rain, io.earthplatform.geography.globe.ClimateSource.BWH);
            try (var map = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -12.05, -77.04, (x, z) -> 100, (x, z) -> io.earthplatform.geography.globe.WorldCoverSource.BUILT_UP);
                 var climate = new io.earthplatform.geography.globe.ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(5))) {
                var city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(-12.05, -77.04), map.tiles, map.cover, climate, null, null, null, save, false,
                        CityEarthGenerator.Style.STREETS_V4);
                climate.prefetchCoarse(-12.5, -77.5, -11.5, -76.5);
                chelsa.stop(0);
                int level = 6, width = 16 << level, cx = Math.floorDiv(map.homeX, width), cz = Math.floorDiv(map.homeZ, width);
                var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                city.farPreview(level, cx, cz, out);
                int tiled = 0;
                var made = out.packet != null && out.sections.isEmpty() ? out.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : out.sections;
                for (var section : made) if (section != null) for (int i = 0; i < 4096; i++) if (TILED.contains(section.getBlockState(i & 15, i >> 8, i >> 4 & 15).getBlock())) tiled++;
                // Tiled roofs of the wet highlands, of which the desert coast has few.
                assertEquals(rain > 3500, tiled > 12, "rain " + rain + ": " + tiled + " tiled");
            } finally { chelsa.stop(0); }
        }
    }

    @Test void farAwayARoofHasTheColourOfItsTiles() {
        for (CityRoofKit kit : KITS) for (CityBuilding b : town(kit)) {
            if (b.roof == null) continue;
            int x = (int) Math.floor((b.minX + b.maxX) / 2), z = (int) Math.floor((b.minZ + b.maxZ) / 2);
            for (int voxel : new int[]{1, 2, 4}) {
                var s = b.column(x + .5, z + .5, voxel);
                if (s == null || s.chimney()) continue;
                BlockState far = s.state(s.roof(), voxel, CitySampling.FAR);
                assertTrue(far.is(b.tile.full()), "whole blocks only, of the same stuff: " + far);
            }
            for (BlockState s : tops(b)) if (s.getBlock() instanceof StairBlock || s.getBlock() instanceof SlabBlock)
                assertTrue(s.is(b.tile.stairs()) || s.is(b.tile.slab()));
        }
    }

    @Test void everyCountryNamedIsOneOfTheBorderData() {
        Set<String> known = EarthCountries.all().stream().map(EarthCountries.Country::name).collect(Collectors.toSet());
        Set<String> wrong = new HashSet<>(CityRoofKit.countries());
        wrong.removeAll(known);
        assertTrue(wrong.isEmpty(), "not in EPC3: " + wrong);
        for (String country : List.of("France", "Peru", "Bolivia", "Ecuador")) assertTrue(known.contains(country), country);
    }

    @Test void placesGetTheRoofsTheyAreKnownFor() {
        assertSame(CityRoofKit.RED_TILE, at(52.512, 5.048)); // Edam
        assertSame(CityRoofKit.LATIN, at(12.15, -68.27)); // Bonaire, which the border data calls the Netherlands
        assertSame(CityRoofKit.LATIN, at(17.63, -63.24)); // Saba
        assertSame(CityRoofKit.RED_TILE, at(55.68, 12.57)); // Copenhagen
        assertSame(CityRoofKit.SLATES, at(49.18, -.37)); // Caen
        assertSame(CityRoofKit.SOUTHERN, at(43.3, 5.37)); // Marseille
        assertSame(CityRoofKit.AMERICAN, at(40.67, -73.98)); // Brooklyn
        assertSame(CityRoofKit.JAPANESE, at(35.66, 139.7)); // Tokyo
        assertSame(CityRoofKit.DESERT, at(31.63, -7.98)); // Marrakech
        assertSame(CityRoofKit.ANDEAN, CityRoofKit.of("Peru", -13.5, () -> Ecoregions.NEOTROPIC, () -> false));
        assertSame(CityRoofKit.HIGHLAND, CityRoofKit.of("Peru", -12, () -> Ecoregions.NEOTROPIC, () -> true));
        // Out of all borders latitude and realm decide.
        assertSame(CityRoofKit.AFRICAN, CityRoofKit.of("", 1, () -> Ecoregions.AFROTROPIC, () -> false));
        assertSame(CityRoofKit.RED_TILE, CityRoofKit.of("", 50, () -> Ecoregions.PALEARCTIC, () -> false));
    }

    private static CityRoofKit at(double latitude, double longitude) {
        return CityRoofKit.of(CityRegions.at(latitude, longitude), latitude, () -> { throw new AssertionError("only asked where no country is known"); }, () -> false);
    }

    @Test void theSameRoofFromEveryCubeInEveryOrder() throws Exception {
        CityStyleFixtureTest.writeTown(save);
        try (var map = CityStyleFixtureTest.land()) {
            var one = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            var other = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            List<int[]> cubes = CityStyleFixtureTest.cubes();
            List<List<BlockState>> first = new ArrayList<>();
            for (int[] c : cubes) first.add(blocks(one, c));
            for (int i = cubes.size() - 1; i >= 0; i--) assertEquals(first.get(i), blocks(other, cubes.get(i)), "cube " + java.util.Arrays.toString(cubes.get(i)));
            // And they are other ones than those of horizon-v3, which this leaves alone.
            var plain = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            plain.regionalRoofs = false;
            boolean changed = false;
            for (int i = 0; i < cubes.size(); i++) changed |= !first.get(i).equals(blocks(plain, cubes.get(i)));
            assertTrue(changed, "the town must have a roof that changes");
        }
    }

    private static List<BlockState> blocks(CityEarthGenerator city, int[] cube) {
        var section = city.generateZoom(cube[0], cube[1], cube[2]);
        List<BlockState> out = new ArrayList<>(4096);
        for (int i = 0; i < 4096; i++) out.add(section.getBlockState(i & 15, i >> 8, i >> 4 & 15));
        return out;
    }

    @Test void raisedGroundFarAwayHasTheRoofsOfItsPartOfTheWorld() throws Exception {
        try (var map = new EarthShorelineTest.SyntheticWorld((x, z) -> 8.0, (x, z) -> io.earthplatform.geography.globe.WorldCoverSource.BUILT_UP)) {
            int red = far(map, CityRoofKit.RED_TILE), slate = far(map, CityRoofKit.SLATES), desert = far(map, CityRoofKit.DESERT);
            assertTrue(red > 40, "tiles in a town of red tiles: " + red);
            assertTrue(slate < red / 2 && desert < red / 4, slate + " among slates and " + desert + " in a desert");
        }
    }

    /** Of a hundred roofs a far column raises, those of red or orange tiles. */
    private static int far(EarthShorelineTest.SyntheticWorld map, CityRoofKit kit) {
        var land = new Shore() {
            @Override public CityRoofKit roofs(int x, int z) { return kit; }
        };
        int roofs = 0, tiled = 0;
        for (int c = 0; c < 64; c++) {
            int x0 = (Math.floorDiv(map.homeX, 256) + c % 8) * 256, z0 = (Math.floorDiv(map.homeZ, 256) + c / 8) * 256;
            var horizon = new CityHorizon(map.generator, 4, x0 >> 8, z0 >> 8, (x, z, voxel, inferred) -> 7).roofs(land, 1234);
            for (int i = 0; i < 256; i++) {
                int x = x0 + i % 16 * 16 + 8, z = z0 + i / 16 * 16 + 8;
                int[] sample = {70, io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY};
                horizon.raise(x, z, sample);
                if (sample[0] == 70) continue;
                roofs++;
                if (TILED.contains(horizon.surface(x, z, sample[0], sample[1], 0, PLAIN.get()).top().getBlock())) tiled++;
            }
        }
        return 100 * tiled / roofs;
    }

    private static final java.util.function.Supplier<io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface> PLAIN = () -> new io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface(
            EarthShorelineTest.biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS), Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 0, 0, 0, 0, 0, false);
    /** Blocks that stand for clay and brick tiles far away. */
    private static final Set<Block> TILED = Set.of(Blocks.WAXED_CUT_COPPER, Blocks.WAXED_COPPER_BLOCK, Blocks.WAXED_CUT_COPPER_SLAB, Blocks.COPPER_BLOCK, Blocks.CUT_COPPER, Blocks.CUT_COPPER_SLAB,
            Blocks.WAXED_CHISELED_COPPER, Blocks.ACACIA_PLANKS, Blocks.ACACIA_SLAB, Blocks.BRICKS, Blocks.BRICK_SLAB, Blocks.TERRACOTTA, Blocks.JUNGLE_PLANKS, Blocks.JUNGLE_SLAB);
}

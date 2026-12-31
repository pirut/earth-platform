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
    private record Land(CityRoofKit kit, List<Building> buildings) implements CityPlan.Terrain {
        Land(CityRoofKit kit) { this(kit, new ArrayList<>()); }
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
    private record Shore() implements CityPlan.Terrain {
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
        int pitched = 0, homes = 0;
        for (CityRoofKit kit : KITS) for (int height : new int[]{5, 7, 8, 10, 11, 13}) for (int id = 0; id < 6; id++) {
            Land land = new Land(kit);
            CityBuilding home = land.add(id, height, CityUse.HOME, turned(box(0, 0, 12, 9 + id % 4), id * 7));
            if (!home.home || home.rooms().plan == null) continue;
            homes++;
            if (home.roof != null) pitched++;
            var plan = home.rooms().plan;
            assertNotNull(plan);
            assertTrue(plan.floors() >= 1);
            int above = home.bottom + plan.floors() * home.storey, doors = 0;
            for (int z = -14; z < 26; z++) for (int x = -14; x < 26; x++) {
                if (HomeCell.element(home.door().at(x, 0, 1, z)) == Element.DOOR) doors++;
                var slice = home.sample(x + .5, z + .5, 1);
                if (slice == null || !plan.inside(x, z)) continue;
                assertTrue(above <= Math.min(slice.roof(), slice.eave()), "a room reaches into the roof");
                // Slopes are the same with rooms under them.
                assertEquals(slice.shell(slice.roof()), slice.state(slice.roof(), 1, CitySampling.NEAR));
            }
            assertEquals(1, doors, "front doors of " + height + " m");
        }
        assertTrue(homes > 300 && pitched > 150, pitched + " of " + homes);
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
        assertSame(CityRoofKit.RED_TILE, at(55.68, 12.57)); // Copenhagen
        assertSame(CityRoofKit.SLATES, at(49.18, -.37)); // Caen
        assertSame(CityRoofKit.SOUTHERN, at(43.3, 5.37)); // Marseille
        assertSame(CityRoofKit.AMERICAN, at(40.67, -73.98)); // Brooklyn
        assertSame(CityRoofKit.JAPANESE, at(35.66, 139.7)); // Tokyo
        assertSame(CityRoofKit.DESERT, at(31.63, -7.98)); // Marrakech
        assertSame(CityRoofKit.ANDEAN, CityRoofKit.of("Peru", -13.5, Ecoregions.NEOTROPIC, () -> false));
        assertSame(CityRoofKit.HIGHLAND, CityRoofKit.of("Peru", -12, Ecoregions.NEOTROPIC, () -> true));
        // Out of all borders latitude and realm decide.
        assertSame(CityRoofKit.AFRICAN, CityRoofKit.of("", 1, Ecoregions.AFROTROPIC, () -> false));
        assertSame(CityRoofKit.RED_TILE, CityRoofKit.of("", 50, Ecoregions.PALEARCTIC, () -> false));
    }

    private static CityRoofKit at(double latitude, double longitude) {
        return CityRoofKit.of(CityRegions.at(latitude, longitude), latitude, Ecoregions.NO_REALM, () -> false);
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

    @Test void raisedGroundFarAwayHasTheRoofsOfItsPartOfTheWorld() {
        for (CityRoofKit kit : KITS) {
            BlockState[] tops = CityHorizon.tops(kit);
            Set<Block> near = new HashSet<>(List.of(kit.flats()));
            for (var tile : kit.tiles()) near.add(tile.full());
            for (var tile : kit.blockTiles()) near.add(tile.full());
            for (int i = 1; i <= 8; i++) assertTrue(near.contains(tops[i].getBlock()), i + ": " + tops[i]);
            long tiled = java.util.stream.IntStream.rangeClosed(1, 4).filter(i -> !List.of(kit.flats()).contains(tops[i].getBlock())).count();
            // In America a tarred roof can be of the same block as a shingled one.
            if (java.util.Arrays.stream(kit.tiles()).noneMatch(t -> List.of(kit.flats()).contains(t.full())))
                assertEquals(kit.blocks() < 20 ? Math.min(2, kit.houses() / 25.0) : kit.houses() / 25.0, tiled, 1.01, "houses with tiles from afar");
            assertTrue(tops[12].is(Blocks.SMOOTH_STONE), "the highest are pale");
        }
        assertFalse(CityHorizon.tops(CityRoofKit.RED_TILE)[1].equals(CityHorizon.tops(CityRoofKit.DESERT)[1]));
    }
}

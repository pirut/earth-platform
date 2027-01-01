package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What far districts of streets-v4 show: {@link CityGrain} as {@link CityHorizon} lays it out. */
class CityGrainTest {
    private static final int GROUND = 70;
    private static final IntBinaryOperator TOWN = (x, z) -> WorldCoverSource.BUILT_UP;
    private static final Set<Block> ASPHALT = Set.of(Blocks.GRAY_CONCRETE, Blocks.DEEPSLATE_TILE_SLAB, Blocks.GRAY_WOOL, Blocks.DEEPSLATE_TILES, Blocks.POLISHED_DEEPSLATE_SLAB,
            Blocks.CRACKED_DEEPSLATE_TILES, Blocks.COBBLED_DEEPSLATE, Blocks.CHISELED_DEEPSLATE, Blocks.POLISHED_DEEPSLATE);
    private static final Set<Block> GREEN = Set.of(Blocks.GRASS_BLOCK, Blocks.MOSS_BLOCK, Blocks.GREEN_TERRACOTTA, Blocks.GREEN_WOOL, Blocks.LIME_TERRACOTTA, Blocks.GREEN_CONCRETE_POWDER, Blocks.GREEN_CONCRETE, Blocks.DRIED_KELP_BLOCK);
    private static final Set<Block> WHITE = Set.of(Blocks.CALCITE, Blocks.WHITE_CONCRETE, Blocks.WHITE_WOOL, Blocks.QUARTZ_BLOCK, Blocks.SMOOTH_QUARTZ, Blocks.SNOW_BLOCK);

    private record Place(CityRoofKit kit, String country, double north, boolean dry) implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return GROUND; }
        @Override public int water(int x, int z) { return SurfaceGenerator.DRY; }
        @Override public double latitude(int x, int z) { return north; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean dry(int x, int z) { return dry; }
        @Override public CityPlan.Looks looks(int x, int z) { return new CityPlan.Looks(kit, CityFront.kit(country, north, kit), country); }
    }

    private static final Place PARIS = new Place(CityRoofKit.SLATES, "France", 48.9, false), JAKARTA = new Place(CityRoofKit.TROPICAL, "Indonesia", -6.2, false),
            CAIRO = new Place(CityRoofKit.DESERT, "Egypt", 30, true), NAPERVILLE = new Place(CityRoofKit.AMERICAN, "United States of America", 41.8, false),
            PHOENIX = new Place(CityRoofKit.AMERICAN, "United States of America", 33.5, true), EDAM = new Place(CityRoofKit.RED_TILE, "Netherlands", 52.5, false);
    private static final List<Place> PLACES = List.of(PARIS, JAKARTA, CAIRO, NAPERVILLE, PHOENIX, EDAM);

    private static Surface land;

    @BeforeAll static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
        land = new Surface(EarthShorelineTest.biomes.getHolderOrThrow(Biomes.PLAINS), Blocks.PODZOL.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 0, 0, 0, 0, 0, false);
    }

    /** What a voxel shows and how high it stands over the land; the land itself is podzol, which no town shows. */
    private record Seen(BlockState top, BlockState under, int lift) {
        boolean roof() { return lift > 0; }
        boolean street() { return !roof() && ASPHALT.contains(top.getBlock()); }
        boolean green() { return GREEN.contains(top.getBlock()) || top.getBlock() instanceof LeavesBlock; }
        boolean land() { return top.is(Blocks.PODZOL); }
    }

    private static long at(int x, int z) { return (long) x << 32 ^ z & 0xffffffffL; }

    /** A far column and the ring of voxels round it, which its neighbours draw, asked for from the first to the last or the other way round. */
    private static Map<Long, Seen> column(SyntheticWorld world, Place place, CityHeightSource heights, int level, int cx, int cz, boolean finished, boolean back) {
        CityHorizon horizon = new CityHorizon(world.generator, level, cx, cz, heights).roofs(place, 1234);
        if (finished) horizon.real();
        int voxel = 1 << level, x0 = cx * (Far.SIZE << level) + (voxel >> 1), z0 = cz * (Far.SIZE << level) + (voxel >> 1);
        Map<Long, Seen> out = new HashMap<>();
        int[] sample = new int[2];
        for (int n = 0; n < 18 * 18; n++) {
            int i = back ? 18 * 18 - 1 - n : n, x = x0 + (i % 18 - 1) * voxel, z = z0 + (i / 18 - 1) * voxel;
            sample[0] = GROUND;
            sample[1] = SurfaceGenerator.DRY;
            horizon.raise(x, z, sample);
            Surface made = horizon.surface(x, z, sample[0], sample[1], 0, land);
            out.put(at(x, z), new Seen(made.top(), made.under(), sample[0] - GROUND));
        }
        return out;
    }

    /** Several columns side by side, of which the seams are checked on the way. */
    private static Map<Long, Seen> town(SyntheticWorld world, Place place, CityHeightSource heights, int level, int columns) {
        int cx = Math.floorDiv(world.homeX, Far.SIZE << level), cz = Math.floorDiv(world.homeZ, Far.SIZE << level);
        Map<Long, Seen> out = new HashMap<>();
        for (int j = 0; j < columns; j++) for (int i = 0; i < columns; i++) column(world, place, heights, level, cx + i - columns / 2, cz + j - columns / 2, true, false).forEach((spot, seen) -> {
            Seen before = out.put(spot, seen);
            if (before != null) assertEquals(before, seen, "two columns differ at their seam, level " + level);
        });
        return out;
    }

    private static CityHeightSource low(int lift) { return (x, z, voxel, inferred) -> lift; }

    private interface Kind { boolean is(Seen seen); }

    private static double share(Map<Long, Seen> town, Kind kind) { return 100.0 * town.values().stream().filter(kind::is).count() / town.size(); }

    @Test void columnsAgreeInAnyOrderAndWithTheirPreview() throws Exception {
        try (var world = new SyntheticWorld((x, z) -> 8.0, (x, z) -> Math.floorMod(x / 90 + z / 70, 3) == 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.BUILT_UP)) {
            for (Place place : PLACES) for (int level : new int[]{0, 3, 4, 5, 6, 8}) {
                int cx = Math.floorDiv(world.homeX, Far.SIZE << level), cz = Math.floorDiv(world.homeZ, Far.SIZE << level);
                var one = column(world, place, low(8), level, cx, cz, true, false);
                assertEquals(one, column(world, place, low(8), level, cx, cz, true, true), "in another order");
                assertEquals(one, column(world, place, low(8), level, cx, cz, false, false), "in a preview that knows the heights");
            }
            for (int level = 4; level <= 6; level++) town(world, PARIS, low(12), level, 3);
        }
    }

    @Test void onlyRoofsRiseAndEveryLevelHasTheSameSharesOfThem() throws Exception {
        try (var world = new SyntheticWorld((x, z) -> 8.0, TOWN)) {
            for (Place place : PLACES) {
                double roofs = Double.NaN, green = Double.NaN;
                for (int level = 4; level <= 6; level++) {
                    var town = town(world, place, low(7), level, 6);
                    String where = place.country + " level " + level;
                    for (Seen seen : town.values()) {
                        assertTrue(seen.lift == 0 || seen.lift == 7, where);
                        assertFalse(WHITE.contains(seen.top.getBlock()), where + ": " + seen.top);
                        assertFalse(seen.land(), where + " shows bare land in the middle of a town");
                        if (seen.roof()) assertFalse(seen.green(), where);
                    }
                    double r = share(town, Seen::roof), g = share(town, Seen::green);
                    assertTrue(r > 15 && r < 60, where + " roofs " + r);
                    if (level > 4) {
                        assertEquals(roofs, r, 5, where + " roofs");
                        if (!place.dry) assertEquals(green, g, 5, where + " green");
                    }
                    roofs = r;
                    green = g;
                }
            }
            assertTrue(share(town(world, NAPERVILLE, low(7), 4, 6), Seen::green) > 1.2 * share(town(world, PARIS, low(7), 4, 6), Seen::green), "a suburb is greener than an old town");
            assertTrue(share(town(world, CAIRO, low(7), 4, 6), s -> GREEN.contains(s.top.getBlock())) < 1, "few lawns in a desert");
        }
    }

    /** The far mesher gives a voxel the block most of its neighbours have, if two more of them have it than have the voxel's own. */
    @Test void noBlockIsSoCommonThatTheMesherSpreadsIt() throws Exception {
        try (var world = new SyntheticWorld((x, z) -> 8.0, TOWN)) {
            for (Place place : PLACES) for (int level = 4; level <= 6; level++) for (int lift : new int[]{7, 20}) {
                var town = town(world, place, low(lift), level, 5);
                int voxel = 1 << level, flipped = 0;
                for (var spot : town.entrySet()) {
                    if (spot.getValue().top.getBlock() instanceof LeavesBlock) continue;
                    int x = (int) (spot.getKey() >> 32), z = spot.getKey().intValue();
                    Map<BlockState, Integer> round = new HashMap<>();
                    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                        Seen seen = i == 0 && j == 0 ? null : town.get(at(x + i * voxel, z + j * voxel));
                        if (seen != null && !(seen.top.getBlock() instanceof LeavesBlock)) round.merge(seen.top, 1, Integer::sum);
                    }
                    int own = round.getOrDefault(spot.getValue().top, 0), most = round.values().stream().mapToInt(n -> n).max().orElse(0);
                    if (most >= own + 2) flipped++;
                }
                assertTrue(flipped < town.size() * .15, place.country + " level " + level + ": " + flipped + " of " + town.size());
            }
        }
    }

    @Test void nineOfAKindAreNineDifferentBlocksAndNoneIsWoodWaterOrWhite() throws Exception {
        int lists = 0;
        Map<BlockState, Integer> places = new HashMap<>();
        for (var field : CityGrain.class.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            BlockState[][] several = field.get(null) instanceof BlockState[] one ? new BlockState[][]{one} : field.get(null) instanceof BlockState[][] more ? more : new BlockState[0][];
            for (BlockState[] nine : several) {
                if (field.getName().equals("SHAFTS")) continue;
                lists++;
                assertEquals(9, nine.length, field.getName());
                assertEquals(9, Set.of(nine).size(), field.getName());
                for (int i = 0; i < 9; i++) {
                    BlockState state = nine[i];
                    assertEquals(i, places.computeIfAbsent(state, s -> java.util.List.of(nine).indexOf(s)), field.getName() + " has it in another place than the others: " + state);
                    // The mesher takes logs and wood for trees as well.
                    assertFalse(state.getBlock() instanceof net.minecraft.world.level.block.RotatedPillarBlock && state.getSoundType() == net.minecraft.world.level.block.SoundType.WOOD
                            && !state.is(Blocks.MUSHROOM_STEM), field.getName() + ": " + state);
                    assertTrue(state.getFluidState().isEmpty() && !WHITE.contains(state.getBlock()), field.getName() + ": " + state);
                }
            }
        }
        assertTrue(lists > 12, "lists " + lists);
    }

    @Test void wideStreetsLieWhereTheFinerLevelHasThem() throws Exception {
        try (var world = new SyntheticWorld((x, z) -> 8.0, TOWN)) {
            for (Place place : List.of(PARIS, NAPERVILLE)) {
                var fine = town(world, place, low(7), 4, 10);
                var coarse = town(world, place, low(7), 5, 3);
                int streets = 0, kept = 0;
                for (var spot : coarse.entrySet()) {
                    if (!spot.getValue().street()) continue;
                    int x = (int) (spot.getKey() >> 32), z = spot.getKey().intValue();
                    boolean near = false;
                    for (int j = -24; j <= 24; j += 16) for (int i = -24; i <= 24; i += 16) {
                        Seen seen = fine.get(at(x + i, z + j));
                        near |= seen != null && seen.street();
                    }
                    streets++;
                    if (near) kept++;
                }
                assertTrue(streets > 30, "few wide streets: " + streets);
                assertTrue(kept > streets * .95, kept + " of " + streets);
                assertTrue(share(fine, Seen::street) > 2 && share(fine, Seen::street) < 15, "streets " + share(fine, Seen::street));
            }
        }
    }

    @Test void centresRiseAndStayTowers() throws Exception {
        try (var world = new SyntheticWorld((x, z) -> 8.0, TOWN)) {
            CityHeightSource towers = new CityHeightSource() {
                @Override public int lift(int x, int z, int voxel, int inferred) { return 60; }
                @Override public boolean tower() { return true; }
            };
            for (int level = 4; level <= 6; level++) {
                var town = town(world, NAPERVILLE, towers, level, 3);
                assertTrue(share(town, Seen::roof) > 80, "towers fill their lots");
                for (Seen seen : town.values()) assertTrue(seen.lift == 0 || seen.lift == 60);
            }
        }
    }

    /** Land cover calls a garden suburb grass or trees here and there, and houses stand there all the same. */
    @Test void housesStandBetweenBuiltUpCellsButNotOutInTheCountry() throws Exception {
        // Two cells of each three are green.
        try (var world = new SyntheticWorld((x, z) -> 8.0, (x, z) -> x < 0 && Math.floorMod(Math.floorDiv(x, 64) + Math.floorDiv(z, 64), 2) == 0 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            int level = 4;
            var town = town(world, NAPERVILLE, low(7), level, 7);
            int houses = 0;
            for (var spot : town.entrySet()) {
                int x = (int) (spot.getKey() >> 32) - world.homeX, z = spot.getKey().intValue() - world.homeZ;
                if (x > 200) assertTrue(spot.getValue().land(), "a house in the fields at " + x + " " + z);
                if (x < -64 && Math.floorMod(Math.floorDiv(x, 64) + Math.floorDiv(z, 64), 2) == 1 && spot.getValue().roof()) houses++;
            }
            assertTrue(houses > 20, "houses " + houses);
            // Horizon-v3 raises only what the land cover has as built up, and there all of it.
            int cx = Math.floorDiv(world.homeX, Far.SIZE << level), cz = Math.floorDiv(world.homeZ, Far.SIZE << level);
            CityHorizon old = new CityHorizon(world.generator, level, cx - 1, cz, low(7));
            int x0 = (cx - 1) * (Far.SIZE << level) + 8, z0 = cz * (Far.SIZE << level) + 8;
            for (int i = 0; i < 256; i++) {
                int x = x0 + i % 16 * 16, z = z0 + i / 16 * 16;
                int[] sample = {GROUND, SurfaceGenerator.DRY};
                old.raise(x, z, sample);
                if (!world.generator.isWorldCoverBuiltUp(x, z, 16)) assertEquals(GROUND, sample[0]);
                Surface made = old.surface(x, z, sample[0], sample[1], 0, land);
                if (sample[0] == GROUND) assertSame(land, made);
                else assertNotEquals(land.top(), made.top());
            }
        }
    }
}

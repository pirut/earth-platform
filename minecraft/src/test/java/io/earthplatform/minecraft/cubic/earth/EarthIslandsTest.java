package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Small oceanic islands' own plants, for worlds pinned to them. */
class EarthIslandsTest {
    @BeforeAll static void boot() throws Exception { EarthForestPlacementTest.boot(); }
    @AfterAll static void restoreTags() { EarthForestPlacementTest.restoreTags(); }

    /** A place and its climate: degrees C, the warmest quarter's, mm of rain, the Köppen class and the ground's height. */
    private record Place(String name, double latitude, double longitude, double mean, double warmest, double rain, int koppen, int height) {}

    private static final List<Place> ISLANDS = List.of(
            new Place("Easter Island", -27.126, -109.277, 20.5, 23.5, 1100, ClimateSource.AW, 80),
            new Place("Hawaii, wet side", 19.70, -155.09, 23, 24.5, 3200, ClimateSource.AF, 120),
            new Place("Hawaii, dry side", 19.93, -155.83, 24, 26, 350, ClimateSource.BSH, 120),
            new Place("Tahiti", -17.65, -149.45, 25, 26, 2500, ClimateSource.AM, 300),
            new Place("Azores", 37.77, -25.45, 16, 21, 1200, ClimateSource.CFB, 300),
            new Place("Madeira", 32.75, -17.0, 15, 19, 1400, ClimateSource.CSB, 700),
            new Place("Tenerife, pine belt", 28.30, -16.55, 13, 20, 500, ClimateSource.CSB, 1500),
            new Place("Tenerife, laurel forest", 28.55, -16.20, 16, 21, 800, ClimateSource.CSB, 750),
            new Place("Galapagos, dry zone", -0.74, -90.32, 24, 26, 450, ClimateSource.BSH, 60),
            new Place("Reunion", -21.1, 55.55, 19, 22, 2500, ClimateSource.AF, 600),
            new Place("Saint Helena", -15.96, -5.71, 19, 21, 700, ClimateSource.BSH, 500),
            new Place("Falklands", -51.7, -59.2, 6, 9, 600, ClimateSource.CFC, 80),
            new Place("Faroe", 62.1, -7.0, 7, 10, 1500, ClimateSource.CFC, 100),
            new Place("Kerguelen", -49.35, 69.9, 5, 7.5, 900, ClimateSource.ET, 80),
            new Place("Socotra", 12.5, 53.9, 27, 30, 250, ClimateSource.BWH, 300),
            new Place("Lanzarote", 29.0, -13.6, 21, 25, 150, ClimateSource.BWH, 200));

    private static final List<Place> MAINLAND = List.of(
            new Place("Serengeti", -2.33, 34.83, 22, 23.5, 800, ClimateSource.AW, 1500),
            new Place("Iceland", 64.6, -19.0, 3, 10, 900, ClimateSource.DFC, 150),
            new Place("Amazon", -2.93, -59.97, 26, 27, 2500, ClimateSource.AF, 100),
            new Place("Patagonia", -49.3, -72.9, 7, 12, 900, ClimateSource.CFB, 400),
            new Place("Morocco's coast", 27.9, -12.9, 20, 24, 100, ClimateSource.BWH, 60),
            new Place("Western Sahara by the Canaries' box", 27.55, -13.22, 20, 24, 100, ClimateSource.BWH, 60));

    private interface Over { void run(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world) throws Exception; }

    private static void in(Place place, int cover, int canopy, int forest, boolean islands, Over over) throws Exception {
        in(place, (dx, dz) -> cover, canopy, forest, islands, false, over);
    }

    private static void in(Place place, java.util.function.IntBinaryOperator cover, int canopy, int forest, boolean islands, boolean cities,
                           Over over) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) (2731.5 + place.mean * 10), (int) (2731.5 + place.warmest * 10),
                (int) (place.rain * 10), place.koppen);
        URI base = URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/");
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, place.latitude, place.longitude,
                     (dx, dz) -> place.height, cover);
             var climate = new ClimateSource(base, null, true, 64, 2, Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(place.latitude, place.longitude),
                    world.tiles, world.cover, climate, null) {
                @Override protected boolean cities() { return cities; }
            };
            earth.customTrees(true);
            earth.enableForestTypes();
            earth.setCanopyReadings((cx, cz) -> canopy);
            if (forest == 1) earth.enableForestV1();
            if (forest == 2) earth.enableForestV2();
            if (islands) earth.enableIslandPlants();
            over.run(earth, world);
        } finally {
            chelsa.stop(0);
        }
    }

    /** The surfaces of a square of columns near home, at a voxel size. */
    private static List<Surface> surfaces(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, int voxel) {
        List<Surface> found = new ArrayList<>();
        int[] at = new int[2];
        for (int z = world.homeZ - 96; z < world.homeZ + 96; z += 7) for (int x = world.homeX - 96; x < world.homeX + 96; x += 7) {
            earth.ground(x, z, at);
            found.add(earth.surface(x, z, at[0], at[1], 0, voxel, null));
        }
        return found;
    }

    /** Leaf blocks in the far columns round home at a level. */
    private static int leaves(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, int level) {
        int count = 0;
        for (int i = -1; i <= 0; i++) for (int j = -1; j <= 0; j++) {
            FarColumn column = new FarColumn();
            earth.farColumn(level, Math.floorDiv(world.homeX, 16 << level) + i, Math.floorDiv(world.homeZ, 16 << level) + j, column);
            for (LevelChunkSection section : column.sections) if (section != null)
                for (int k = 0; k < 4096; k++) if (section.getBlockState(k & 15, k >> 8, k >> 4 & 15).getBlock() instanceof LeavesBlock) count++;
        }
        return count;
    }

    @Test void whereTheMapShowsNoTreesAnIslandHasNone() throws Exception {
        for (Place place : ISLANDS) for (int cover : new int[] {WorldCoverSource.GRASSLAND, WorldCoverSource.SHRUBLAND, WorldCoverSource.CROPLAND})
            for (int forest = 1; forest <= 2; forest++) in(place, cover, 0, forest, true, (earth, world) -> {
                String where = place.name + ", cover " + cover;
                // Wet Hawaiian shrubland keeps low scattered trees.
                if (place.name.equals("Hawaii, wet side") && cover == WorldCoverSource.SHRUBLAND) return;
                for (int voxel : new int[] {1, 4, 16}) for (Surface s : surfaces(earth, world, voxel)) assertEquals(0, s.trees(), where + " " + s);
                for (int level = 1; level <= 4; level++) assertEquals(0, leaves(earth, world, level), where + " at level " + level);
            });
    }

    @Test void mappedForestGrowsTheIslandsOwnWoods() throws Exception {
        List<String> table = new ArrayList<>();
        for (Place place : ISLANDS) for (int forest = 1; forest <= 2; forest++) {
            String[] line = new String[3];
            int version = forest;
            for (boolean islands : new boolean[] {false, true}) in(place, WorldCoverSource.TREE_COVER, 15, forest, islands, (earth, world) -> {
                Set<Tree> kinds = EnumSet.noneOf(Tree.class);
                Set<String> biomes = new java.util.TreeSet<>();
                long trees = 0;
                List<Surface> found = surfaces(earth, world, 1);
                for (Surface s : found) {
                    trees += s.trees();
                    if (s.trees() > 0) for (int roll = 0; roll < 10; roll++) kinds.add(s.tree(roll));
                    biomes.add(s.biome().unwrapKey().map(key -> key.location().getPath()).orElse("?"));
                }
                line[islands ? 1 : 0] = trees / found.size() + "% " + kinds + " " + biomes;
                if (!islands) return;
                assertTrue(!kinds.contains(Tree.ACACIA), place.name + " grows acacias: " + kinds);
                boolean conifers = place.name.startsWith("Azores") || place.name.startsWith("Madeira") || place.name.contains("pine")
                        || place.name.startsWith("Falklands") || place.name.startsWith("Faroe");
                if (!conifers) assertTrue(!kinds.contains(Tree.SPRUCE), place.name + " grows spruce: " + kinds);
                if (place.name.equals("Kerguelen")) assertEquals(0, trees, place.name);
                else assertTrue(trees > 0, place.name + " has no woods");
                // Far crowns are of the same kinds: they read the same surfaces.
                for (int voxel : new int[] {4, 16}) for (Surface s : surfaces(earth, world, voxel))
                    if (s.trees() > 0) assertTrue(!s.tree(0).equals(Tree.ACACIA) && s.broadleaf() != Tree.ACACIA, place.name + " " + s);
                int far = leaves(earth, world, 2);
                if (trees > 0 && !place.name.startsWith("Falklands") && !place.name.startsWith("Faroe")) assertTrue(far > 0, place.name + " shows no woods far off");
            });
            table.add(String.format("%s, v%d: %s -> %s", place.name, version, line[0], line[1]));
        }
        System.out.println(String.join("\n", table));
    }

    /** Gardens or open land: a column's trees are the same whether its chunk or the one beside it was made first. */
    @Test void aTownsTreesDoNotDependOnWhichGroundWasMadeFirst() throws Exception {
        Place hawaii = ISLANDS.get(2);
        // A town in grassland or marsh takes the open land's low bound where there are no cities; all marsh is bounded lower still.
        int[][] lands = {{WorldCoverSource.BUILT_UP, WorldCoverSource.GRASSLAND}, {WorldCoverSource.BUILT_UP, WorldCoverSource.WETLAND},
                {WorldCoverSource.BUILT_UP, WorldCoverSource.BUILT_UP}, {WorldCoverSource.WETLAND, WorldCoverSource.WETLAND},
                {WorldCoverSource.BUILT_UP, WorldCoverSource.TREE_COVER}};
        for (int[] land : lands) for (boolean cities : new boolean[] {false, true})
            for (int forest = 1; forest <= 2; forest++) {
                int version = forest;
                java.util.function.IntBinaryOperator cover = (dx, dz) -> Math.abs(dx) < 150 && Math.abs(dz) < 150 ? land[0] : land[1];
                String where = "cover " + land[0] + " in " + land[1] + ", cities " + cities + ", v" + forest;
                for (int[] column : new int[][] {null, {-16308027, -2129191}}) {
                    long[] made = new long[2];
                    for (int order = 0; order < 2; order++) {
                        boolean neighboursFirst = order == 1;
                        int slot = order;
                        in(hawaii, cover, 15, version, true, cities, (earth, world) -> {
                            int cx = (column == null ? world.homeX : column[0]) >> 4, cz = (column == null ? world.homeZ : column[1]) >> 4;
                            int cy = earth.surfaceY(cx * 16 + 8, cz * 16 + 8) >> 4;
                            long hash = 7;
                            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                                // The second order makes every chunk after those round it have listed its trees.
                                if (neighboursFirst) earth.generate(cx + dx * 3, cy, cz + dz * 3);
                            }
                            for (int k = -1; k <= 1; k++) hash = hash(hash, earth.generate(cx, cy + k, cz));
                            made[slot] = hash;
                        });
                    }
                    assertEquals(made[0], made[1], where);
                }
                in(hawaii, cover, 15, version, true, cities, (earth, world) -> boundHolds(earth, world, where));
            }
    }

    /**
     * Shore v2 lays a dune by the column's own bare pixel, with two jungle palms, while the column's trees are bounded by the
     * land cover read beside it: on an island that bound leaves the palms in, and a town beside bare ground is made alike
     * in both orders.
     */
    @Test void aDuneBesideATownKeepsItsPalmsBound() throws Exception {
        Place hawaii = ISLANDS.get(2);
        Place low = new Place(hawaii.name, hawaii.latitude, hawaii.longitude, hawaii.mean, hawaii.warmest, hawaii.rain, hawaii.koppen, 5);
        // Marsh bounds its trees lowest, 70, under the palms' 122: only island worlds with shore v2 raise it.
        for (boolean islands : new boolean[] {false, true}) for (boolean shore : new boolean[] {false, true})
            in(low, WorldCoverSource.WETLAND, 15, 2, islands, (earth, world) -> {
                if (shore) earth.enableShoreV2();
                int[] at = new int[2];
                for (int k = 0; k < 64; k++) {
                    int x = world.homeX + k, z = world.homeZ + k * 3;
                    earth.ground(x, z, at);
                    assertEquals(islands && shore ? 122 : 70, earth.maxTreeRoll(x, z, at[0], at[1]), "islands " + islands + ", shore " + shore);
                }
            });
        java.util.function.IntBinaryOperator cover = (dx, dz) -> Math.floorMod(dx, 64) >= 16 || Math.floorMod(dz, 64) >= 16 ? WorldCoverSource.WETLAND
                : Math.floorMod(dx, 4) == 2 ? WorldCoverSource.BUILT_UP : WorldCoverSource.BARE;
        for (int forest = 1; forest <= 2; forest++) {
            int version = forest;
            long[] made = new long[2];
            for (int order = 0; order < 2; order++) {
                int slot = order;
                in(low, cover, 15, version, true, false, (earth, world) -> {
                    earth.enableShoreV2();
                    int cx = world.homeX >> 4, cz = world.homeZ >> 4, cy = earth.surfaceY(cx * 16 + 8, cz * 16 + 8) >> 4;
                    if (slot == 1) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) earth.generate(cx + dx * 3, cy, cz + dz * 3);
                    long hash = 7;
                    for (int k = -1; k <= 1; k++) for (int dx = -1; dx <= 1; dx++) hash = hash(hash, earth.generate(cx + dx, cy + k, cz));
                    made[slot] = hash;
                });
            }
            assertEquals(made[0], made[1], "v" + version);
            in(low, cover, 15, version, true, false, (earth, world) -> {
                earth.enableShoreV2();
                boundHolds(earth, world, "low town, v" + version);
            });
        }
    }

    /** No column's trees roll higher than the bound that leaves them out unasked. */
    private static void boundHolds(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, String where) throws Exception {
        var cover = io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.class.getDeclaredMethod("treeCoverAt", int.class, int.class, int.class, int.class);
        cover.setAccessible(true);
        int[] at = new int[2];
        for (int z = world.homeZ - 64; z < world.homeZ + 64; z += 3) for (int x = world.homeX - 64; x < world.homeX + 64; x += 3) {
            earth.ground(x, z, at);
            int most = earth.maxTreeRoll(x, z, at[0], at[1]);
            if (most < 0) continue;
            Surface s = (Surface) cover.invoke(earth, x, z, at[0], at[1]);
            for (int roll = 0; roll < 10 && s.trees() > 0; roll++) {
                int full = switch (s.tree(roll)) { case JUNGLE -> 24; case DARK_OAK, MANGROVE -> 12; case CHERRY -> 8; case AZALEA -> 6; default -> 9; };
                assertTrue(s.trees() * full * 256 / 100 <= most, where + " at " + x + ", " + z + ": " + s + " over " + most);
            }
        }
    }

    /** A town in the woods, with no cities to make gardens, keeps thin woods of the island's kind. */
    @Test void aTownInTheWoodsIsNotBare() throws Exception {
        java.util.function.IntBinaryOperator town = (dx, dz) -> Math.abs(dx) < 150 && Math.abs(dz) < 150
                ? WorldCoverSource.BUILT_UP : WorldCoverSource.TREE_COVER;
        in(ISLANDS.get(1), town, 15, 2, true, false, (earth, world) -> {
            List<Surface> found = surfaces(earth, world, 1);
            assertTrue(found.stream().allMatch(s -> s.broadleaf() != Tree.ACACIA), "acacias");
            assertTrue(found.stream().filter(s -> s.trees() > 0).count() > found.size() / 2, "bare town");
        });
    }

    /** Where there are cities, bare lots among buildings keep their gardens' trees. */
    @Test void bareLotsInATownKeepTheirGardens() throws Exception {
        java.util.function.IntBinaryOperator lots = (dx, dz) -> Math.floorMod(Math.floorDiv(dx, 3) + Math.floorDiv(dz, 3), 2) == 0
                ? WorldCoverSource.BARE : WorldCoverSource.BUILT_UP;
        in(ISLANDS.get(2), lots, 15, 2, true, true, (earth, world) ->
                assertTrue(surfaces(earth, world, 1).stream().filter(s -> s.trees() > 0).count() > 10, "no gardens"));
    }

    @Test void nearBlocksAndStandInsHaveNoAcacias() throws Exception {
        for (Place place : new Place[] {ISLANDS.get(0), ISLANDS.get(2)}) for (int cover : new int[] {WorldCoverSource.TREE_COVER, WorldCoverSource.GRASSLAND})
            in(place, cover, 12, 2, true, (earth, world) -> {
                earth.setCanopyReadings((cx, cz) -> Math.floorMod(cx * 7 + cz * 3, 19));
                int cy = earth.surfaceY(world.homeX, world.homeZ) >> 4, leaves = 0;
                for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) for (int k = 0; k <= 1; k++) {
                    LevelChunkSection cube = earth.generate((world.homeX >> 4) + i, cy + k, (world.homeZ >> 4) + j);
                    for (int b = 0; b < 4096; b++) {
                        var block = cube.getBlockState(b & 15, b >> 8, b >> 4 & 15).getBlock();
                        if (block instanceof LeavesBlock) leaves++;
                        assertTrue(block != net.minecraft.world.level.block.Blocks.ACACIA_LEAVES, place.name);
                    }
                }
                assertEquals(cover == WorldCoverSource.TREE_COVER, leaves > 0, place.name + ", cover " + cover + ": " + leaves + " leaves");
                for (int level = 1; level <= 9; level++) {
                    if (!earth.farPreviews(level)) continue;
                    FarColumn column = new FarColumn();
                    earth.farPreview(level, Math.floorDiv(world.homeX, 16 << level), Math.floorDiv(world.homeZ, 16 << level), column);
                    for (LevelChunkSection section : column.sections) if (section != null)
                        for (int b = 0; b < 4096; b++)
                            assertTrue(section.getBlockState(b & 15, b >> 8, b >> 4 & 15).getBlock() != net.minecraft.world.level.block.Blocks.ACACIA_LEAVES,
                                    place.name + " stand-in " + level);
                }
            });
    }

    @Test void islandsTheMapsSquaresMissAreStillIslands() {
        Ecoregions map = Ecoregions.get();
        for (double[] at : new double[][] {{0.759, 73.433}, {14.871, -24.696}, {1.87, -157.4}, {3.87, -159.33}, {4.69, -160.38}, {14.85, -24.70},
                {-0.53, 166.92}, {-3.85, -32.42}, {18.79, -110.97}, {0.25, 6.6}, {-22.36, 40.36}}) {
            int eco = map.ecoregion(at[0], at[1]);
            EarthIslands.Flora flora = EarthIslands.flora(eco, at[0], at[1]);
            if (eco == 0 && flora == EarthIslands.Flora.NONE)
                flora = EarthIslands.flora(EarthGenerator.nearestEcoregion(map, at[0], at[1]), at[0], at[1]);
            assertEquals(EarthIslands.Flora.TROPICAL, flora, at[0] + ", " + at[1]);
        }
        // Trindade, Fakaofo, Palmyra, Nukuoro, Banaba and Tromelin, and Darwin and Wolf of the Galápagos.
        for (double[] at : new double[][] {{-20.51, -29.32}, {-9.38, -171.25}, {5.88, -162.08}, {3.85, 154.95}, {-0.86, 169.53},
                {-15.89, 54.52}, {1.678, -92.003}, {1.382, -91.816}}) {
            int eco = map.ecoregion(at[0], at[1]);
            EarthIslands.Flora flora = EarthIslands.flora(eco, at[0], at[1]);
            if (eco == 0 && flora == EarthIslands.Flora.NONE)
                flora = EarthIslands.flora(EarthGenerator.nearestEcoregion(map, at[0], at[1]), at[0], at[1]);
            assertEquals(at[1] < -91 && at[1] > -93 ? EarthIslands.Flora.GALAPAGOS : EarthIslands.Flora.TROPICAL, flora, at[0] + ", " + at[1] + " eco " + eco);
        }
        // Lubang shares its tag with islands of the Indian Ocean.
        assertEquals(EarthIslands.Flora.NONE, EarthIslands.flora(243, 13.8, 120.2));
        assertEquals(EarthIslands.Flora.TROPICAL, EarthIslands.flora(243, 12.0, 92.8));
        assertEquals(EarthIslands.Flora.TREELESS, EarthIslands.flora(map.ecoregion(-60.6, -45.5), -60.6, -45.5));
        // The African mainland shares the eastern Canaries' ecoregion.
        for (double latitude : new double[] {27.53, 27.55, 27.58}) assertEquals(EarthIslands.Flora.NONE, EarthIslands.flora(796, latitude, -13.22));
        assertEquals(EarthIslands.Flora.CANARY, EarthIslands.flora(796, 28.96, -13.55));
        assertEquals(EarthIslands.Flora.CANARY, EarthIslands.flora(796, 28.05, -14.5));
    }

    /** No wood above a volcano's tree line, lowland jungle only low down, palms left on their sand, no savanna for villages. */
    @Test void heightsBeachesAndShrubland() throws Exception {
        in(ISLANDS.get(1), WorldCoverSource.TREE_COVER, 15, 2, true, (earth, world) -> {
            var f = EarthGenerator.class.getDeclaredField("modded");
            f.setAccessible(true);
            var modded = (ModdedBiomes) f.get(earth);
            var registry = EarthShorelineTest.biomes;
            var biomes = new EarthIslands.Biomes(registry.getHolderOrThrow(Biomes.PLAINS), registry.getHolderOrThrow(Biomes.FOREST),
                    registry.getHolderOrThrow(Biomes.JUNGLE), registry.getHolderOrThrow(Biomes.SAVANNA),
                    registry.getHolderOrThrow(Biomes.WINDSWEPT_SAVANNA), modded);
            var grass = net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState();
            var dirt = net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState();
            var sand = net.minecraft.world.level.block.Blocks.SAND.defaultBlockState();
            Surface wooded = new Surface(biomes.jungle(), grass, dirt, 80, 0, 0, 100, 120, true, Tree.JUNGLE);
            for (Object[] c : new Object[][] {{EarthIslands.Flora.HAWAII, 3000}, {EarthIslands.Flora.TROPICAL, 2200}, {EarthIslands.Flora.CANARY, 2500},
                    {EarthIslands.Flora.AZORES, 1800}, {EarthIslands.Flora.MASCARENE, 2700}})
                assertEquals(0, EarthIslands.dress((EarthIslands.Flora) c[0], wooded, WorldCoverSource.TREE_COVER, false, true, 3000,
                        (int) c[1], -1, 50, biomes).trees(), c[0] + " at " + c[1]);
            Surface mist = EarthIslands.dress(EarthIslands.Flora.TROPICAL, wooded, WorldCoverSource.TREE_COVER, false, true, 3000, 1500, -1, 50, biomes);
            assertTrue(mist.trees() > 0 && mist.broadleaf() == Tree.OAK && mist.trees() <= 60, mist.toString());
            Surface beach = new Surface(registry.getHolderOrThrow(Biomes.BEACH), sand, sand, 6, 0, 0, 0, 0, false, Tree.JUNGLE);
            for (int code : new int[] {WorldCoverSource.TREE_COVER, WorldCoverSource.BUILT_UP, WorldCoverSource.GRASSLAND})
                assertEquals(beach, EarthIslands.dress(EarthIslands.Flora.TROPICAL, beach, code, true, true, 3000, 2, -1, 50, biomes));
            // No gardens' trees above the tree line either.
            assertEquals(0, EarthIslands.dress(EarthIslands.Flora.CANARY, wooded, WorldCoverSource.BUILT_UP, true, true, 600, 2200, -1, 10, biomes).trees());
            // A marsh made mangrove swamp beside mapped mangroves keeps its mangroves.
            Surface swamp = new Surface(registry.getHolderOrThrow(Biomes.MANGROVE_SWAMP), grass, dirt, 45, 0, 0, 0, 0, false, Tree.MANGROVE);
            for (int code : new int[] {WorldCoverSource.WATER, WorldCoverSource.WETLAND, WorldCoverSource.GRASSLAND, WorldCoverSource.BARE})
                assertEquals(swamp, EarthIslands.dress(EarthIslands.Flora.TROPICAL, swamp, code, true, true, 3000, 2, -1, 50, biomes));
            Surface savanna = new Surface(biomes.savanna(), grass, dirt, 8, 0, 0, 260, 262, false, Tree.ACACIA);
            for (int code : new int[] {WorldCoverSource.TREE_COVER, WorldCoverSource.GRASSLAND, WorldCoverSource.SHRUBLAND, WorldCoverSource.BUILT_UP})
                for (EarthIslands.Flora flora : EarthIslands.Flora.values()) {
                    if (flora == EarthIslands.Flora.NONE) continue;
                    Surface made = EarthIslands.dress(flora, savanna, code, true, true, 600, 100, -1, 50, biomes);
                    assertTrue(made.biome() != biomes.savanna() && made.broadleaf() != Tree.ACACIA && made.trees() <= 8, flora + ": " + made);
                }
            Surface lava = new Surface(biomes.forest(), grass, dirt, 80, 0, 0, 100, 120, false);
            Surface ohia = EarthIslands.dress(EarthIslands.Flora.HAWAII, lava, WorldCoverSource.SHRUBLAND, false, true, 3000, 500, -1, 50, biomes);
            assertTrue(ohia.trees() == 25 && ohia.broadleaf() == Tree.OAK, ohia.toString());
            assertEquals(0, EarthIslands.dress(EarthIslands.Flora.HAWAII, lava, WorldCoverSource.SHRUBLAND, false, true, 600, 500, -1, 50, biomes).trees());
            // Only jungle grows the rainforest's giants; a warm island's other places grow palms.
            for (int chance = 0; chance < 100; chance++) {
                assertEquals(io.earthplatform.minecraft.cubic.gen.RegionalTrees.Species.PALM,
                        EarthIslands.species(EarthIslands.Flora.CANARY, Tree.JUNGLE, false, false, false, false, true, chance));
            }
        });
    }

    @Test void everyMainlandStaysBitIdentical() throws Exception {
        for (Place place : MAINLAND) for (int cover : new int[] {WorldCoverSource.GRASSLAND, WorldCoverSource.TREE_COVER})
            for (int forest = 1; forest <= 2; forest++) {
                long[] made = new long[2];
                for (boolean islands : new boolean[] {false, true})
                    in(place, cover, 15, forest, islands, (earth, world) -> made[islands ? 1 : 0] = blocks(earth, world));
                assertEquals(made[0], made[1], place.name + ", cover " + cover + ", v" + forest);
            }
    }

    private static long blocks(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world) {
        long hash = 7;
        int cy = earth.surfaceY(world.homeX, world.homeZ) >> 4;
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) for (int k = 0; k <= 1; k++)
            hash = hash(hash, earth.generate((world.homeX >> 4) + i, cy + k, (world.homeZ >> 4) + j));
        for (int level = 1; level <= 4; level++) {
            FarColumn column = new FarColumn();
            earth.farColumn(level, Math.floorDiv(world.homeX, 16 << level), Math.floorDiv(world.homeZ, 16 << level), column);
            for (LevelChunkSection section : column.sections) if (section != null) hash = hash(hash, section);
        }
        return hash;
    }

    private static long hash(long hash, LevelChunkSection section) {
        for (int b = 0; b < 4096; b++) hash = hash * 31 + section.getBlockState(b & 15, b >> 8, b >> 4 & 15).toString().hashCode();
        return hash;
    }
}

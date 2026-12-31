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
            new Place("Socotra", 12.5, 53.9, 27, 30, 250, ClimateSource.BWH, 300));

    private static final List<Place> MAINLAND = List.of(
            new Place("Serengeti", -2.33, 34.83, 22, 23.5, 800, ClimateSource.AW, 1500),
            new Place("Iceland", 64.6, -19.0, 3, 10, 900, ClimateSource.DFC, 150),
            new Place("Amazon", -2.93, -59.97, 26, 27, 2500, ClimateSource.AF, 100),
            new Place("Patagonia", -49.3, -72.9, 7, 12, 900, ClimateSource.CFB, 400),
            new Place("Morocco's coast", 27.9, -12.9, 20, 24, 100, ClimateSource.BWH, 60));

    private interface Over { void run(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world) throws Exception; }

    private static void in(Place place, int cover, int canopy, int forest, boolean islands, Over over) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) (2731.5 + place.mean * 10), (int) (2731.5 + place.warmest * 10),
                (int) (place.rain * 10), place.koppen);
        URI base = URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/");
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, place.latitude, place.longitude,
                     (dx, dz) -> place.height, (dx, dz) -> cover);
             var climate = new ClimateSource(base, null, true, 64, 2, Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(place.latitude, place.longitude),
                    world.tiles, world.cover, climate, null);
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
                leaves(earth, world, 2);
            });
            table.add(String.format("%s, v%d: %s -> %s", place.name, version, line[0], line[1]));
        }
        System.out.println(String.join("\n", table));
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

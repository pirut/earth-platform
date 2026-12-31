package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.client.FarCoverShown;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Draws the landmarks from the blocks and voxels the generator makes on the real ground, without the game. Set
 * {@code EARTH_LANDMARK_DRAWINGS} to a folder for the pictures and {@code EARTH_LANDMARK_CACHE} to one for map data.
 * {@code EARTH_LANDMARK_ONLY} picks one by name. {@code EARTH_LANDMARK_HOME} is a latitude to draw them in the world of a home there, where a
 * block can be more than a metre.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_LANDMARK_DRAWINGS", matches = ".+")
class LandmarkBench {
    private static final Path OUT = Path.of(System.getenv().getOrDefault("EARTH_LANDMARK_DRAWINGS", "."));
    private static final Path CACHE = Path.of(System.getenv().getOrDefault("EARTH_LANDMARK_CACHE", "."));
    private static final String HOME = System.getenv().getOrDefault("EARTH_LANDMARK_HOME", "");
    private static final int SKY = 0xBFD9F2;

    /** With vanilla's tags: without them nothing passes for ground, so the far view evens nothing out, and no tree finds a footing. */
    private static void boot() throws Exception {
        if (!booted) EarthShorelineTest.biomes = io.earthplatform.minecraft.cubic.TestTags.vanilla();
        booted = true;
    }
    private static boolean booted;

    @Test void draw() throws Exception {
        boot();
        var biomes = EarthShorelineTest.biomes;
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, CACHE);
        Files.createDirectories(OUT);
        String only = System.getenv().getOrDefault("EARTH_LANDMARK_ONLY", "");
        for (Group group : GROUPS) if (group.id.contains(only)) {
            Landmark mark = named(group.anchor);
            Path world = Files.createTempDirectory(CACHE, "landmark-world");
            // Only this style knows the tombs round the pyramids from houses.
            if (group.id.endsWith("giza") || group.id.endsWith("sphinx")) System.setProperty("earthplatform.earth.cityStyle", "streets-v4");
            try { CubicSettings.pinEarth(world, EarthSettings.at(HOME.isEmpty() ? mark.latitude() : Double.parseDouble(HOME), mark.longitude()), "", true); }
            finally { System.clearProperty("earthplatform.earth.cityStyle"); }
            sheets(group, real((CityEarthGenerator) CubicSettings.open(world, 1234L, biomes)));
        }
        for (Landmark mark : Landmark.ALL.subList(0, 3)) if (mark.id().contains(only)) {
            Path world = Files.createTempDirectory(CACHE, "landmark-world");
            CubicSettings.pinEarth(world, EarthSettings.at(mark.latitude(), mark.longitude()), "", true);
            sheets(mark, (CityEarthGenerator) CubicSettings.open(world, 1234L, biomes));
        }
    }

    /**
     * What one sees of them from 500 m, 1, 2 and 6 km, in the voxels the far view has there by its own settings, each the same size on the
     * sheet. The first is from blocks. Meant for two trees side by side, so it goes by what the table of each has.
     */
    @Test void views() throws Exception {
        boot();
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, CACHE);
        Files.createDirectories(OUT);
        String only = System.getenv().getOrDefault("EARTH_LANDMARK_ONLY", "");
        for (Group group : GROUPS) if (group.id.contains(only) && !group.id.startsWith("tombs") && Landmark.ALL.stream().anyMatch(mark -> mark.id().equals(group.far.of))) {
            Landmark mark = named(group.far.of);
            Path world = Files.createTempDirectory(CACHE, "landmark-world");
            if (group.id.endsWith("sphinx")) System.setProperty("earthplatform.earth.cityStyle", "streets-v4");
            try { CubicSettings.pinEarth(world, EarthSettings.at(mark.latitude(), mark.longitude()), "", true); }
            finally { System.clearProperty("earthplatform.earth.cityStyle"); }
            Source from = real((CityEarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes));
            double[] at = from.grid().toBlock(mark.latitude(), mark.longitude());
            int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]), foot = foot(from, mark, x, z);
            LandmarkModel model = mark.model().get();
            BufferedImage sheet = new BufferedImage(5*420, 420, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = sheet.createGraphics();
            int[] levels = {0, 1, 2, 3, 5};
            String[] titles = {"Blocks", "From 500 m, voxels of 2 m", "From 1 km, voxels of 4 m", "From 2 km, voxels of 8 m", "From 6 km, voxels of 32 m"};
            for (int i = 0; i < 5; i++) {
                int level = levels[i], wide = Math.max(group.farReach*2, 40 << level), low = foot + (int) model.floor - 40, high = foot + (int) model.top + Math.max(40, 3 << level);
                Volume v = level == 0 ? from.near(x-wide/2, z-wide/2, wide, low, high) : from.far(level, x-wide/2, z-wide/2, wide, low, high);
                g.drawImage(shot(v, group.far, mark, x, foot, z, .87, 420, titles[i]), i*420, 0, null);
            }
            g.dispose();
            ImageIO.write(sheet, "png", OUT.resolve(group.id + "-views.png").toFile());
            System.out.println("Drew the views of " + group.id);
        }
    }

    /** The temple beside the Sphinx on made-up ground that rises or falls by a quarter across it, near and from afar. */
    @Test void slopes() throws Exception {
        boot();
        Files.createDirectories(OUT);
        Landmark mark = named("great-sphinx");
        List<BufferedImage> shots = new ArrayList<>();
        for (double[] slope : new double[][] {{.25, .1}, {-.25, .1}, {.1, -.12}}) {
            Path map = Files.createTempDirectory(CACHE, "landmark-map");
            try (var land = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, mark.latitude(), mark.longitude(), (dx, dz) -> 60 + dx*slope[0] + dz*slope[1], (dx, dz) -> io.earthplatform.geography.globe.WorldCoverSource.GRASSLAND)) {
                CityEarthGenerator city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(mark.latitude(), mark.longitude()), land.tiles, land.cover, null, null, null, null,
                        map, false, CityEarthGenerator.Style.HORIZON_V3, null, true);
                Source from = real(city);
                double[] at = from.grid().toBlock(mark.latitude(), mark.longitude());
                for (int j = -9; j <= 9; j++) for (int i = -9; i <= 9; i++)
                    CityFixture.write(map, (int) Math.floor((at[0]/from.grid().worldWidthBlocks() + .5)*16384) + i, (int) Math.floor((at[1]/from.grid().worldWidthBlocks() + .5)*16384) + j, new byte[0]);
                int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]), y = city.surfaceY(x + 9, z - 35);
                String ground = String.format("Ground %s %.0f %% to the east and %s %.0f %% to the south", slope[0] > 0 ? "up" : "down", Math.abs(slope[0])*100, slope[1] > 0 ? "up" : "down", Math.abs(slope[1])*100);
                shots.add(shot(from.near(x-60, z-90, 140, y-50, y+50), x + 9, y + 2, z - 35, 215, 32, 9, 480, ground));
                shots.add(shot(from.far(1, x-60, z-90, 140, y-50, y+50), x + 9, y + 2, z - 35, 215, 32, 9, 480, "The same in voxels of 2 m"));
            }
        }
        sheet(mark, "slopes", shots, 2);
    }

    /** Ruins of the map's own, in the style that draws them: where, how far round, and how close to look. */
    record Ruin(String id, double latitude, double longitude, int reach, double zoom, double above) {}
    static final List<Ruin> RUINS = List.of(new Ruin("pyramid-of-the-moon", 19.69958, -98.84397, 170, 2, 18),
            new Ruin("bayon", 13.44122, 103.85892, 120, 3, 18), new Ruin("delphi", 38.4824, 22.5010, 130, 2.8, 25));

    /** {@code EARTH_LANDMARK_RUIN} adds one as {@code id,latitude,longitude,reach,zoom,above}. */
    @Test void ruins() throws Exception {
        boot();
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, CACHE);
        Files.createDirectories(OUT);
        String only = System.getenv().getOrDefault("EARTH_LANDMARK_ONLY", ""), more = System.getenv().getOrDefault("EARTH_LANDMARK_RUIN", "");
        List<Ruin> all = new ArrayList<>(RUINS);
        for (String line : more.split(";")) if (!line.isBlank()) {
            String[] w = line.split(",");
            all.add(new Ruin(w[0], Double.parseDouble(w[1]), Double.parseDouble(w[2]), Integer.parseInt(w[3]), Double.parseDouble(w[4]), Double.parseDouble(w[5])));
        }
        System.setProperty("earthplatform.earth.cityStyle", "streets-v4");
        try {
            for (Ruin ruin : all) if (ruin.id.contains(only)) {
                Path world = Files.createTempDirectory(CACHE, "landmark-world");
                CubicSettings.pinEarth(world, EarthSettings.at(ruin.latitude, ruin.longitude), "", true);
                CityEarthGenerator city = (CityEarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes);
                double[] at = city.grid().toBlock(ruin.latitude, ruin.longitude);
                int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]), low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
                for (int j = -ruin.reach; j <= ruin.reach; j += 6) for (int i = -ruin.reach; i <= ruin.reach; i += 6) {
                    int bx = x+i, bz = z+j;
                    low = Math.min(low, patiently(() -> city.surfaceY(bx, bz)));
                    high = Math.max(high, patiently(() -> city.skyTopY(bx, bz)));
                }
                int y = patiently(() -> city.surfaceY(x, z));
                Volume near = near(city, x-ruin.reach, z-ruin.reach, 2*ruin.reach, low-4, high+6);
                sheet(ruin.id, "near", List.of(shot(near, x, y+4, z, 150, ruin.above, ruin.zoom, 720, "From the southeast"), shot(near, x, y+4, z, 330, ruin.above, ruin.zoom, 720, "From the northwest"),
                        shot(near, x, y+4, z, 0, 89.9, ruin.zoom*.8, 720, "From above"), shot(near, x, y+4, z, 150, 12, ruin.zoom*2.4, 720, "Closer")), 2);
                List<BufferedImage> far = new ArrayList<>();
                for (int level = 1; level <= 3; level++)
                    far.add(shot(far(city, level, x-ruin.reach, z-ruin.reach, 2*ruin.reach, low-20, high+20), x, y+4, z, 150, ruin.above, ruin.zoom*.7, 480, "Level " + level + ", " + (1 << level) + " m voxels"));
                sheet(ruin.id, "far", far, 3);
            }
        } finally { System.clearProperty("earthplatform.earth.cityStyle"); }
    }

    /** What landmarks cost a place that has none, and one that has. */
    @Test void cost() throws Exception {
        CityStyleFixtureTest.bootstrap();
        Path town = Files.createTempDirectory(CACHE, "landmark-town");
        CityStyleFixtureTest.writeTown(town);
        try (var land = CityStyleFixtureTest.land()) {
            CityEarthGenerator[] cities = new CityEarthGenerator[2];
            for (int i = 0; i < 2; i++) {
                cities[i] = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(0, 0), land.tiles, land.cover, null, null, null, null,
                        town, false, CityEarthGenerator.Style.HORIZON_V3, null, i == 1);
                cities[i].customTrees(true);
                cities[i].enableShoreV1();
            }
            for (int level = 1; level <= 6; level++) {
                double[] best = {1e9, 1e9};
                for (int pass = 0; pass < 40; pass++) for (int i = 0; i < 2; i++) {
                    long began = System.nanoTime();
                    for (int k = 0; k < 9; k++) cities[i].farColumnCompact(level, k%3 - 1, k/3, new FarColumn());
                    best[i] = Math.min(best[i], (System.nanoTime()-began)/9e6);
                }
                System.out.printf("level %d, no landmark near: %.3f ms a column without the choice, %.3f with it%n", level, best[0], best[1]);
            }
        }
        Landmarks marks = new Landmarks(new io.earthplatform.geography.globe.MercatorGrid(1), EarthGenerator.SEA);
        int n = 20_000_000, found = 0;
        double each = 1e9;
        for (int pass = 0; pass < 5; pass++) {
            long began = System.nanoTime();
            for (int i = 0; i < n; i++) if (marks.near(i*16, i*7, 16)) found++;
            each = Math.min(each, (System.nanoTime()-began)/(double) n);
        }
        System.out.printf("test of a column against %d landmarks: %.1f ns (%d found)%n", Landmark.ALL.size(), each, found);
        Landmarks.Ground flat = (x, z) -> 66;
        double open = 1e9;
        for (int pass = 0; pass < 5; pass++) {
            long began = System.nanoTime();
            for (int i = 0; i < n; i++) if (marks.open(i, i*7, flat)) found++;
            open = Math.min(open, (System.nanoTime()-began)/(double) n);
        }
        System.out.printf("whether one place with trees lies in a clearing: %.1f ns (%d found)%n", open, found);
        for (Landmark mark : Landmark.ALL) {
            long began = System.nanoTime();
            LandmarkModel model = mark.model().get();
            double made = (System.nanoTime()-began)/1e6;
            double[] at = new io.earthplatform.geography.globe.MercatorGrid(1).toBlock(mark.latitude(), mark.longitude());
            int x = (int) at[0] & ~15, z = (int) at[1] & ~15;
            // All of it is laid out for the first block asked for.
            began = System.nanoTime();
            new Landmarks(new io.earthplatform.geography.globe.MercatorGrid(1), EarthGenerator.SEA).stamp(x, z, 1, flat);
            double laid = (System.nanoTime()-began)/1e6, best = 1e9;
            for (int pass = 0; pass < 200; pass++) {
                began = System.nanoTime();
                marks.stamp(x, z, 1, flat);
                best = Math.min(best, (System.nanoTime()-began)/1e6);
            }
            System.out.printf("%s: model made once in %.0f ms, %d kB; laid out in blocks once a world in %.0f ms; then %.3f ms for a chunk in its middle%n", mark.id(), made, (model.runs()*3 + model.nx*model.nz*4)/1024, laid, best);
        }
    }

    /** What a far column costs that has a landmark in it, with and without that landmark, once it is laid out, and what laying it out costs. */
    @Test void costNear() throws Exception {
        boot();
        for (String id : List.of("stonehenge", "ahu-tongariki", "hollywood-sign-6", "mount-rushmore", "tokyo-tower", "pyramid-of-khafre", "great-sphinx")) {
            Landmark mark = Landmark.ALL.stream().filter(one -> one.id().equals(id)).findFirst().orElse(null);
            if (mark == null) continue;
            var grid = new io.earthplatform.geography.globe.MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            Path map = Files.createTempDirectory(CACHE, "landmark-map");
            int tx = (int) Math.floor((at[0]/grid.worldWidthBlocks() + .5)*16384), tz = (int) Math.floor((at[1]/grid.worldWidthBlocks() + .5)*16384);
            for (int j = -9; j <= 9; j++) for (int i = -9; i <= 9; i++) CityFixture.write(map, tx+i, tz+j, new byte[0]);
            try (var land = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, mark.latitude(), mark.longitude(), (dx, dz) -> 60 - dx*.05, (dx, dz) -> io.earthplatform.geography.globe.WorldCoverSource.GRASSLAND)) {
                CityEarthGenerator[] cities = new CityEarthGenerator[2];
                for (int i = 0; i < 2; i++) {
                    cities[i] = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(mark.latitude(), mark.longitude()), land.tiles, land.cover, null, null, null, null,
                            map, false, CityEarthGenerator.Style.HORIZON_V3, null, i == 1);
                    cities[i].customTrees(true);
                    cities[i].enableShoreV1();
                }
                StringBuilder line = new StringBuilder(id);
                for (int level = 1; level <= 5; level++) {
                    int cx = Math.floorDiv((int) Math.floor(at[0]), 16 << level), cz = Math.floorDiv((int) Math.floor(at[1]), 16 << level);
                    double[] best = {1e9, 1e9};
                    double laid = 1e9;
                    for (int pass = 0; pass < 200; pass++) for (int i = 0; i < 2; i++) {
                        long began = System.nanoTime();
                        cities[i].farColumnCompact(level, cx, cz, new FarColumn());
                        best[i] = Math.min(best[i], (System.nanoTime()-began)/1e6);
                    }
                    // Its middle is in this column, so all of it is laid out.
                    for (int pass = 0; pass < 12; pass++) {
                        long began = System.nanoTime();
                        new Landmarks(grid, EarthGenerator.SEA, List.of(mark)).stamp(cx*(16 << level), cz*(16 << level), 1 << level, (x, z) -> 66);
                        laid = Math.min(laid, (System.nanoTime()-began)/1e6);
                    }
                    line.append(String.format("; level %d: %.2f ms without, %.2f with it, %.1f once to lay it out", level, best[0], best[1], laid));
                }
                System.out.println(line);
            }
        }
    }

    /** Where a picture is taken from, and what it looks at: metres to the right of a landmark, over its foot and ahead of it. */
    record Shot(String title, String of, double bearing, double above, double zoom, double right, double up, double ahead) {}
    /** What is drawn on one set of sheets. */
    record Group(String id, String anchor, int reach, List<Shot> near, List<Shot> close, Shot far, int farReach) {}
    /** Where the drawings get their blocks from. */
    interface Source {
        GlobeProjection grid();
        int ground(int x, int z) throws Exception;
        Volume near(int x0, int z0, int wide, int low, int high) throws Exception;
        Volume far(int level, int x0, int z0, int wide, int low, int high) throws Exception;
    }

    static final List<Group> GROUPS = List.of(
            new Group("stonehenge", "stonehenge", 84, List.of(
                    new Shot("From the northeast, where the horseshoe is open", "stonehenge", 50, 4, 19, 0, 4, 0), new Shot("From the south", "stonehenge", 180, 4, 19, 0, 4, 0),
                    new Shot("From above", "stonehenge", 0, 89.9, 18, 0, 3, 0), new Shot("At an angle", "stonehenge", 85, 28, 18, 0, 2, 0)), List.of(
                    new Shot("The lintels of the ring", "stonehenge", 50, 2, 42, 7, 3, 10), new Shot("The trilithons, from inside the open end", "stonehenge", 40, 14, 34, 0, 3, -2),
                    new Shot("From the visitors' path in the west", "stonehenge", 280, 8, 24, 0, 3, 0), new Shot("With the Heel Stone, from the southeast", "stonehenge", 140, 22, 8, 26, 2, 20)),
                    new Shot("", "stonehenge", 60, 6, 10, 0, 4, 0), 60),
            new Group("ahu-tongariki", "ahu-tongariki", 96, List.of(
                    new Shot("Front, from the land", "ahu-tongariki", 304, 3, 7.6, 0, 6, 0), new Shot("From the sea", "ahu-tongariki", 124, 6, 7.6, 0, 6, 0),
                    new Shot("From above", "ahu-tongariki", 304, 89.9, 7.6, 0, 6, 4), new Shot("At an angle", "ahu-tongariki", 264, 16, 7.6, 0, 6, 0)), List.of(
                    new Shot("The one with the topknot", "ahu-tongariki", 304, 2, 32, -28, 9, 0), new Shot("The tallest", "ahu-tongariki", 304, 2, 32, 11, 9, 0),
                    new Shot("Along the row", "ahu-tongariki", 344, 8, 24, 14, 8, 0), new Shot("Their backs", "ahu-tongariki", 134, 6, 24, 0, 7, 0)),
                    new Shot("", "ahu-tongariki", 294, 5, 4.4, 0, 6, 0), 110),
            new Group("mount-rushmore", "mount-rushmore", 90, List.of(
                    new Shot("Front", "mount-rushmore", 118, 0, 9, -11, -20, 15), new Shot("From the terrace below", "mount-rushmore", 128, -14, 9, -11, -20, 15),
                    new Shot("From above", "mount-rushmore", 118, 89.9, 8, -11, -15, 15), new Shot("At an angle, wider", "mount-rushmore", 85, 14, 5, -11, -25, 15)), List.of(
                    new Shot("Washington", "mount-rushmore", 124, 0, 30, 11, -16, 25), new Shot("Jefferson", "mount-rushmore", 130, 0, 30, -4, -16, 20),
                    new Shot("Roosevelt", "mount-rushmore", 120, 0, 30, -18, -17, 15), new Shot("Lincoln", "mount-rushmore", 102, 0, 30, -33, -17, 18)),
                    new Shot("", "mount-rushmore", 110, 2, 5, -11, -22, 15), 110),
            new Group("hollywood-sign", "hollywood-sign-6", 78, List.of(
                    new Shot("Front, from the city", "hollywood-sign-6", 173, 4, 6.2, 8, 6, 0), new Shot("From above", "hollywood-sign-6", 173, 89.9, 6.2, 8, 6, 0),
                    new Shot("From the southeast", "hollywood-sign-6", 135, 14, 6.2, 8, 6, 0), new Shot("From the ridge behind", "hollywood-sign-6", 340, 30, 6.2, 8, 6, 0)), List.of(
                    new Shot("H O L", "hollywood-sign-2", 173, 2, 21, 0, 8, 0), new Shot("L Y W", "hollywood-sign-5", 173, 2, 21, 0, 8, 0),
                    new Shot("O O D", "hollywood-sign-8", 173, 2, 21, 0, 8, 0), new Shot("Along the slope", "hollywood-sign-3", 215, 10, 17, 0, 8, 0)),
                    new Shot("", "hollywood-sign-6", 165, 4, 3.9, 8, 6, 0), 110),
            new Group("tokyo-tower", "tokyo-tower", 90, List.of(
                    new Shot("Front", "tokyo-tower", 123.5, 1, 2.05, 0, 165, 0), new Shot("Over a corner", "tokyo-tower", 78.5, 1, 2.05, 0, 165, 0),
                    new Shot("The legs", "tokyo-tower", 140, 8, 6, 0, 52, 0), new Shot("At an angle, from above", "tokyo-tower", 160, 30, 2.1, 0, 150, 0)), List.of(
                    new Shot("The main deck", "tokyo-tower", 135, 6, 13, 0, 122, 0), new Shot("The top deck", "tokyo-tower", 135, 6, 13, 0, 224, 0),
                    new Shot("The foot, from the street", "tokyo-tower", 100, 4, 7, 0, 30, 0), new Shot("The mast", "tokyo-tower", 135, 3, 7, 0, 290, 0)),
                    new Shot("", "tokyo-tower", 110, 3, 1.35, 0, 160, 0), 120),
            new Group("pyramids-of-giza", "pyramid-of-khafre", 180, List.of(
                    new Shot("Khufu's, from the southeast", "pyramid-of-khufu", 130, 8, 2.5, 0, 55, 0), new Shot("Khafre's, from the southeast", "pyramid-of-khafre", 130, 8, 2.5, 0, 55, 0),
                    new Shot("Khafre's, from the south, high", "pyramid-of-khafre", 185, 30, 2.1, 0, 40, -20), new Shot("Menkaure's, from the northeast", "pyramid-of-menkaure", 25, 10, 4.6, 0, 25, 0)), List.of(
                    new Shot("The casing on the tip of Khafre's", "pyramid-of-khafre", 150, 8, 9, 0, 108, 0), new Shot("The ways into Khufu's, on the north side", "pyramid-of-khufu", 5, 10, 16, -6, 16, 100),
                    new Shot("The flat top of Khufu's", "pyramid-of-khufu", 140, 25, 14, 0, 128, 0), new Shot("Khafre's south side", "pyramid-of-khafre", 215, 14, 4, 0, 20, -100)),
                    new Shot("", "pyramid-of-khafre", 150, 9, .56, -30, 50, 0), 520),
            new Group("great-sphinx", "great-sphinx", 100, List.of(
                    new Shot("From the southeast", "great-sphinx", 125, 14, 6.5, -20, 6, -10), new Shot("Front, from the east", "great-sphinx", 90, 5, 12, -20, 9, 0),
                    new Shot("Its south side", "great-sphinx", 180, 12, 8.5, -40, 8, 0), new Shot("From above, with its two temples", "great-sphinx", 0, 89.9, 4.2, -5, 0, -20)), List.of(
                    new Shot("The head", "great-sphinx", 90, 4, 30, -28, 15, 0), new Shot("The head, from the northeast", "great-sphinx", 50, 8, 24, -28, 13, 0),
                    new Shot("The hollow, from behind", "great-sphinx", 300, 28, 8, -40, 5, 0), new Shot("The valley temple", "great-sphinx", 60, 25, 9, 26, 3, -60)),
                    new Shot("", "great-sphinx", 130, 9, 4, -20, 6, -10), 110),
            new Group("tombs-of-giza", "pyramid-g1b", 200, List.of(
                    new Shot("The queens' pyramids and the tombs behind them, from the southeast", "pyramid-g1b", 130, 14, 2.2, 40, 6, 0), new Shot("The tombs east of Khufu's, from the northeast", "pyramid-g1b", 40, 20, 2.6, 60, 4, 0),
                    new Shot("From above", "pyramid-g1b", 0, 89.9, 1.9, 0, 0, 0), new Shot("From the east", "pyramid-g1b", 90, 5, 3, 0, 8, 0)), List.of(
                    new Shot("The southern queen's", "pyramid-g1c", 130, 10, 9, 0, 8, 0), new Shot("Tombs up close", "pyramid-g1b", 60, 25, 9, 90, 2, 0),
                    new Shot("Menkaure's queens", "pyramid-g3b", 160, 12, 4, 0, 10, 0), new Shot("Broken walls", "pyramid-g1b", 200, 30, 9, 40, 2, 60)),
                    new Shot("", "pyramid-g1b", 130, 14, 1.4, 40, 6, 0), 200));

    static Landmark named(String id) { return Landmark.ALL.stream().filter(mark -> mark.id().equals(id)).findFirst().orElseThrow(); }

    private static Source real(CityEarthGenerator city) {
        return new Source() {
            @Override public GlobeProjection grid() { return city.grid(); }
            @Override public int ground(int x, int z) throws Exception { return patiently(() -> city.surfaceY(x, z)); }
            @Override public Volume near(int x0, int z0, int wide, int low, int high) throws Exception { return LandmarkBench.near(city, x0, z0, wide, low, high); }
            @Override public Volume far(int level, int x0, int z0, int wide, int low, int high) throws Exception { return LandmarkBench.far(city, level, x0, z0, wide, low, high); }
        };
    }

    /** The block a landmark's height 0 is level with. */
    private static int foot(Source from, Landmark mark, int x, int z) {
        Landmarks.Stamp stamp = new Landmarks(from.grid(), EarthGenerator.SEA, List.of(mark)).stamp(x-8, z-8, 1, (bx, bz) -> {
            try { return from.ground(bx, bz); } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        LandmarkModel model = mark.model().get();
        Landmarks.Column column = stamp.cells[8*16 + 8];
        for (Landmarks.Column c : stamp.cells) if (c != null && (column == null || c.top > column.top)) column = c;
        // The highest of a model is not always in its middle.
        int highest = 0;
        boolean[] every = new boolean[model.matters.size()+1];
        java.util.Arrays.fill(every, true);
        for (int i = 0; i < 256; i++) {
            int[] pile = new int[(model.rows+1)*(model.matters.size()+1)];
            int c = model.column((i & 15)-8, (i >> 4)-8);
            if (c >= 0) model.pile(c, pile, every, 0, model.rows);
            for (int k = 0; k < pile.length; k++) if (pile[k] != 0) highest = Math.max(highest, k/(model.matters.size()+1)/2);
        }
        return column.top - highest - (int) model.floor;
    }

    static void sheets(Group group, Source from) throws Exception {
        Volume made = null;
        String of = "";
        int x = 0, z = 0, foot = 0;
        for (String kind : List.of("near", "close")) {
            BufferedImage[] shots = new BufferedImage[4];
            for (int i = 0; i < 4; i++) {
                Shot s = (kind.equals("near") ? group.near : group.close).get(i);
                Landmark mark = named(s.of);
                if (!s.of.equals(of)) {
                    made = null;
                    double[] at = from.grid().toBlock(mark.latitude(), mark.longitude());
                    x = (int) Math.floor(at[0]);
                    z = (int) Math.floor(at[1]);
                    foot = foot(from, mark, x, z);
                    LandmarkModel model = mark.model().get();
                    int slope = mark.footing() == Landmark.Footing.LEDGE ? 40 : group.id.startsWith("holly") ? 60 : 25;
                    made = from.near(x-group.reach, z-group.reach, 2*group.reach, foot + (int) model.floor - slope, foot + (int) model.top + (slope > 25 ? slope : 6));
                    System.out.printf("%s: height 0 at y %d%n", s.of, foot);
                    of = s.of;
                }
                shots[i] = shot(made, s, mark, x, foot, z, 1, 720, s.title);
            }
            sheet(group.id, kind, List.of(shots), 2);
        }
        made = null;
        Landmark mark = named(group.far.of);
        double[] at = from.grid().toBlock(mark.latitude(), mark.longitude());
        x = (int) Math.floor(at[0]);
        z = (int) Math.floor(at[1]);
        foot = foot(from, mark, x, z);
        LandmarkModel model = mark.model().get();
        List<BufferedImage> far = new ArrayList<>();
        for (int level = 1; level <= 6; level++) {
            int wide = Math.max(group.farReach*2, 40 << level);
            Volume v = from.far(level, x-wide/2, z-wide/2, wide, foot + (int) model.floor - 60, foot + (int) model.top + Math.max(60, 4 << level));
            double back = level < 5 ? 1 : level < 6 ? 1.5 : 2.4;
            far.add(shot(v, group.far, mark, x, foot, z, 1/back, 480, "Level " + level + ", " + (1 << level) + " m voxels, seen from " + Math.round((370 << (level-1))/100.0)/10.0 + " km on"));
        }
        sheet(group.id, "far", far, 3);
    }

    private static BufferedImage shot(Volume v, Shot s, Landmark mark, int x, int foot, int z, double zoom, int size, String title) {
        double turn = Math.toRadians(mark.bearing()), sin = Math.sin(turn), cos = Math.cos(turn);
        return shot(v, x + s.right*cos + s.ahead*sin, foot + s.up, z + s.right*sin - s.ahead*cos, s.bearing, s.above, s.zoom*zoom, size, title);
    }

    private static void sheets(Landmark mark, CityEarthGenerator city) throws Exception {
        double[] at = city.grid().toBlock(mark.latitude(), mark.longitude());
        double turn = mark.bearing();
        boolean opera = mark.id().startsWith("sydney"), liberty = mark.id().startsWith("statue");
        int reach = opera ? 176 : mark.footing() == Landmark.Footing.SUMMIT ? 48 : 60;
        int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]);
        int top = Integer.MIN_VALUE;
        if (mark.footing() == Landmark.Footing.SUMMIT) {
            // Where it came to stand.
            int bestX = x, bestZ = z;
            for (int cz = (z-176)>>4; cz <= (z+176)>>4; cz++) for (int cx = (x-176)>>4; cx <= (x+176)>>4; cx++) {
                Landmarks.Stamp stamp = city.landmarks(cx*16, cz*16, 1);
                if (stamp != null) for (int i = 0; i < 256; i++) if (stamp.cells[i] != null && stamp.cells[i].top > top) {
                    top = stamp.cells[i].top;
                    bestX = cx*16 + (i & 15);
                    bestZ = cz*16 + (i >> 4);
                }
            }
            System.out.printf("%s stands %d blocks east and %d south of its coordinates, top at %d%n", mark.id(), bestX-x, bestZ-z, top);
            x = bestX;
            z = bestZ;
        }
        for (int i = -10; i <= 10; i++) for (int j = -10; j <= 10; j++) top = Math.max(top, city.skyTopY(x+i, z+j));
        if (opera) top = EarthGenerator.SEA + 67;
        int low = top - (opera ? 75 : liberty ? 100 : 60);
        Volume near = near(city, x-reach, z-reach, 2*reach, low, top+4);
        double middle = opera ? top-30 : liberty ? top-46 : top-19, zoom = opera ? 3.1 : liberty ? 6.6 : 14;
        double eastish = opera ? -60 : 0;
        List<BufferedImage> four = List.of(
                shot(near, x, middle, z, opera ? 0 : turn, 2, zoom, 720, "Front" + (opera ? ", from the north" : "")),
                shot(near, x, middle, z, opera ? 90 : turn+90, 2, zoom, 720, opera ? "Side, from the east" : "Its right side"),
                shot(near, x - (opera ? 13 : 0), middle, z + (opera ? 35 : 0), turn, 89.9, zoom*(opera ? 1 : 1.2), 720, "From above"),
                shot(near, x, middle, z, opera ? 60 : turn-35, 18, zoom*.95, 720, "Near, at an angle"));
        sheet(mark, "near", four, 2);
        if (!opera) {
            double head = liberty ? top-22 : top-14, close = liberty ? 15 : 22;
            sheet(mark, "close", List.of(shot(near, x, head, z, turn, 0, close, 720, "Front"), shot(near, x, head, z, turn+25, 5, close, 720, "A little to its right"),
                    shot(near, x, head, z, turn-90, 0, close, 720, "Its left side"), shot(near, x, head, z, turn+180, 0, close, 720, "Back")), 2);
            if (liberty) {
                int ground = top-93;
                sheet(mark, "fort", List.of(shot(near, x, ground+18, z, turn-20, 25, 8, 720, "The fort from before her, high"), shot(near, x, ground+14, z, turn+180, 6, 8, 720, "The fort from behind"),
                        shot(near, x, ground+30, z, turn, 4, 17, 720, "The pedestal from before her"), shot(near, x, ground+32, z, turn+130, 14, 17, 720, "The pedestal from behind")), 2);
            }
        } else sheet(mark, "close", List.of(shot(near, x, middle, z+30, 200, 12, 3.6, 720, "From the steps"), shot(near, x, middle, z, 290, 8, 3.6, 720, "From the harbour bridge"),
                shot(near, x, middle, z, 20, 6, 3.6, 720, "From the harbour"), shot(near, x, middle, z, 120, 35, 3.4, 720, "From the gardens, high")), 2);
        List<BufferedImage> far = new ArrayList<>();
        for (int level = 1; level <= 6; level++) {
            int wide = Math.max(reach*2, 40 << level), up = Math.max(60, 4 << level);
            Volume made = far(city, level, x-wide/2, z-wide/2, wide, top - (opera ? 75 : liberty ? 105 : 70), top + up);
            // The coarsest ones from further back, or one voxel would fill the picture.
            double distance = 370 << (level-1), back = (opera ? .72 : .5)/(level < 5 ? 1 : level < 6 ? 1.5 : 2.4);
            far.add(shot(made, x, middle, z, opera ? 60 : turn-25, 4, zoom*back, 480, "Level " + level + ", " + (1 << level) + " m voxels, seen from " + Math.round(distance/100)/10.0 + " km on"));
        }
        sheet(mark, "far", far, 3);
    }

    /**
     * Voxels of one size, each column of which can hang a little lower, as the engine draws them. The highest voxel of a column
     * can show another colour than its own: caps has that by column, and capRows where it is, or -1.
     */
    record Volume(int x0, int y0, int z0, int step, int wide, int rows, int[] colours, double[] drops, int[] caps, int[] capRows) {
        Volume(int x0, int y0, int z0, int step, int wide, int rows, int[] colours, double[] drops) { this(x0, y0, z0, step, wide, rows, colours, drops, null, null); }
        double shift(int column) { return drops[column]; }
    }

    private static <T> T patiently(java.util.concurrent.Callable<T> work) throws Exception {
        for (long end = System.nanoTime() + 300_000_000_000L; ; Thread.sleep(100)) {
            try { return work.call(); }
            catch (MissingTerrainException missing) { if (System.nanoTime() > end) throw missing; }
        }
    }

    private static Volume near(CityEarthGenerator city, int x0, int z0, int wide, int low, int high) throws Exception {
        int cx0 = x0 >> 4, cz0 = z0 >> 4, cy0 = low >> 4, n = (wide >> 4) + 1, h = (high >> 4) - cy0 + 1;
        int[] colours = new int[n*16*n*16*h*16];
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) for (int k = 0; k < h; k++) {
            int cx = cx0+i, cy = cy0+k, cz = cz0+j;
            LevelChunkSection section = patiently(() -> city.generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
            put(colours, n*16, h*16, section, i*16, k*16, j*16);
        }
        return new Volume(cx0*16, cy0*16, cz0*16, 1, n*16, h*16, colours, new double[n*16*n*16]);
    }

    private static Volume far(CityEarthGenerator city, int level, int x0, int z0, int wide, int low, int high) throws Exception {
        int step = 1 << level, width = 16*step, cx0 = Math.floorDiv(x0, width), cz0 = Math.floorDiv(z0, width), n = Math.floorDiv(x0+wide, width) - cx0 + 1;
        int bottom = Math.floorDiv(low, width), h = Math.floorDiv(high, width) - bottom + 1;
        int[] colours = new int[n*16*n*16*h*16];
        double[] drops = new double[n*16*n*16];
        int[] caps = new int[n*16*n*16], capRows = new int[n*16*n*16];
        java.util.Arrays.fill(capRows, -1);
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int cx = cx0+i, cz = cz0+j;
            FarColumn column = patiently(() -> {
                FarColumn out = new FarColumn();
                city.farColumnCompact(level, cx, cz, out);
                return out;
            });
            var sections = column.packet != null && column.sections.isEmpty() ? column.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : column.sections;
            for (int c = 0; c < 256; c++) drops[(j*16 + (c >> 4))*n*16 + i*16 + (c & 15)] = column.drops[c]/(double) Far.DROP_UNIT;
            for (int s = 0; s < sections.size(); s++) {
                int k = column.bottom + s - bottom;
                if (sections.get(s) != null && k >= 0 && k < h) put(colours, n*16, h*16, sections.get(s), i*16, k*16, j*16);
            }
            // The game's far view evens out what the ground shows, and that reaches the tops of landmarks.
            int[] rows = new int[256];
            BlockState[] cover = FarCoverShown.of(level, sections, column.drops, rows);
            if (cover != null) for (int c = 0; c < 256; c++) if (cover[c] != null) {
                int at = (j*16 + (c >> 4))*n*16 + i*16 + (c & 15);
                caps[at] = 0xFF000000 | colour(cover[c]);
                capRows[at] = (column.bottom - bottom)*16 + rows[c];
            }
        }
        return new Volume(cx0*width, bottom*width, cz0*width, step, n*16, h*16, colours, drops, caps, capRows);
    }

    private static void put(int[] colours, int wide, int rows, LevelChunkSection section, int x, int y, int z) {
        for (int c = 0; c < 4096; c++) {
            BlockState state = section.getBlockState(c & 15, c >> 8, c >> 4 & 15);
            // Glass lets half of what is behind it through.
            if (!state.isAir()) colours[((z + (c >> 4 & 15))*wide + x + (c & 15))*rows + y + (c >> 8)] = (state.getBlock() instanceof TransparentBlock ? 0x80000000 : 0xFF000000) | colour(state);
        }
    }

    /** Looks at a point from a bearing and so many degrees above it, from far enough away that lines stay parallel. */
    static BufferedImage shot(Volume v, double x, double y, double z, double bearing, double above, double zoom, int size, String title) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        double b = Math.toRadians(bearing), a = Math.toRadians(above);
        // Towards the thing.
        double dx = -Math.sin(b)*Math.cos(a), dy = -Math.sin(a), dz = Math.cos(b)*Math.cos(a);
        double rx = -Math.cos(b), rz = -Math.sin(b), ux = -Math.sin(b)*Math.sin(a), uy = Math.cos(a), uz = Math.cos(b)*Math.sin(a);
        IntStream.range(0, size).parallel().forEach(py -> {
            for (int px = 0; px < size; px++) {
                int r = 0, g = 0, bl = 0;
                for (int s = 0; s < 4; s++) {
                    double across = (px + .25 + (s & 1)*.5 - size/2.0)/zoom, up = (size/2.0 - py - .25 - (s >> 1)*.5)/zoom;
                    int c = trace(v, x+.5 + across*rx + up*ux - dx*2000, y + up*uy - dy*2000, z+.5 + across*rz + up*uz - dz*2000, dx, dy, dz);
                    r += c >> 16 & 255; g += c >> 8 & 255; bl += c & 255;
                }
                image.setRGB(px, py, r/4 << 16 | g/4 << 8 | bl/4);
            }
        });
        Graphics2D g = image.createGraphics();
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
        g.setColor(new Color(20, 30, 40));
        for (int i = 0; i < 9; i++) g.drawString(title, 9 + i%3, 19 + i/3);
        g.setColor(Color.WHITE);
        g.drawString(title, 10, 20);
        g.dispose();
        return image;
    }

    private static int trace(Volume v, double ox, double oy, double oz, double dx, double dy, double dz) {
        ox -= v.x0; oz -= v.z0;
        double size = v.wide*v.step, in = 0, out = 1e9;
        double[][] slabs = {{ox, dx}, {oz, dz}};
        for (double[] slab : slabs) {
            if (Math.abs(slab[1]) < 1e-9) { if (slab[0] < 0 || slab[0] >= size) return SKY; continue; }
            double a = -slab[0]/slab[1], b = (size-slab[0])/slab[1];
            in = Math.max(in, Math.min(a, b));
            out = Math.min(out, Math.max(a, b));
        }
        int face = 0, pane = 0, from = -1;
        for (double t = in + 1e-6; t < out; ) {
            int i = Math.clamp((int) Math.floor((ox+t*dx)/v.step), 0, v.wide-1), j = Math.clamp((int) Math.floor((oz+t*dz)/v.step), 0, v.wide-1);
            double tx = dx > 0 ? ((i+1)*v.step-ox)/dx : dx < 0 ? (i*v.step-ox)/dx : 1e18, tz = dz > 0 ? ((j+1)*v.step-oz)/dz : dz < 0 ? (j*v.step-oz)/dz : 1e18;
            double leave = Math.min(tx, tz);
            int column = j*v.wide + i;
            double base = v.y0 - v.shift(column);
            double at = t;
            int side = face;
            while (at < leave) {
                double y = (oy + at*dy - base)/v.step;
                int row = (int) Math.floor(y);
                if (dy < 0 && row >= v.rows) {
                    at = Math.max(at, (base + v.rows*v.step - oy)/dy) + 1e-7;
                    side = 1;
                    if (at >= leave) break;
                    row = v.rows-1;
                }
                if (row >= 0 && row < v.rows) {
                    int c = v.colours[column*v.rows + row];
                    if (c != 0 && v.caps != null && v.capRows[column] == row && (side == 1 || rise(v, column, from) <= Math.max(2, v.step*.75))) c = v.caps[column];
                    if (c != 0 && c >>> 24 != 0xFF) {
                        // Only the first of several panes one behind the other.
                        if (pane == 0) pane = shade(c, side, dx, dz, at-in, ox+at*dx, oy+at*dy, oz+at*dz) | 0xFF000000;
                    } else if (c != 0) return mixed(pane, shade(c, side, dx, dz, at-in, ox+at*dx, oy+at*dy, oz+at*dz));
                } else if (row < 0) return mixed(pane, 0x7C8A94);
                if (Math.abs(dy) < 1e-9) break;
                at = (base + (dy < 0 ? row : row+1)*(double) v.step - oy)/dy + 1e-7;
                side = 1;
            }
            face = tx < tz ? 2 : 3;
            from = column;
            t = leave + 1e-7;
        }
        return mixed(pane, SKY);
    }
    /** How much of the side of a column's highest voxel shows beside the column a ray comes from. */
    private static double rise(Volume v, int column, int from) {
        if (from < 0) return v.step;
        int row = v.rows-1;
        while (row >= 0 && v.colours[from*v.rows + row] == 0) row--;
        return Math.min(v.step, (v.capRows[column]+1 - row-1)*v.step - v.drops[column] + v.drops[from]);
    }
    private static int mixed(int pane, int behind) { return pane == 0 ? behind : (pane & 0xFEFEFE)/2 + (behind & 0xFEFEFE)/2; }

    private static int shade(int c, int side, double dx, double dz, double t, double x, double y, double z) {
        // As the game does: tops bright, two sides darker, the others darker still.
        double light = side == 1 ? 1 : side == 2 ? .66 : .82;
        return (int) ((c >> 16 & 255)*light) << 16 | (int) ((c >> 8 & 255)*light) << 8 | (int) ((c & 255)*light);
    }

    private static final Map<BlockState, Integer> COLOURS = new HashMap<>();
    private static ZipFile textures;

    /** The mean of a block's own texture, or its colour on a map. */
    static synchronized int colour(BlockState state) {
        return COLOURS.computeIfAbsent(state, s -> {
            String id = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().replace("waxed_", "").replace("infested_", "");
            int tint = id.contains("leaves") || id.equals("vine") ? 0x59AE30 : id.equals("grass_block") || id.contains("grass") || id.contains("fern") ? 0x8DB360 : 0xFFFFFF;
            if (s.getFluidState().isEmpty()) try {
                if (textures == null) for (String name : System.getProperty("java.class.path").split(java.io.File.pathSeparator))
                    if (name.endsWith(".jar") && Files.exists(Path.of(name))) {
                        ZipFile zip = new ZipFile(name);
                        if (zip.getEntry("assets/minecraft/textures/block/stone.png") != null) { textures = zip; break; }
                        zip.close();
                    }
                if (textures != null) for (String end : new String[] {"_top", "", "_side", "_block_side"}) {
                    String name = id.equals("smooth_quartz") ? "quartz_block_bottom" : id.equals("smooth_sandstone") ? "sandstone_top" : id + end;
                    var entry = textures.getEntry("assets/minecraft/textures/block/" + name + ".png");
                    if (entry == null) continue;
                    BufferedImage image = ImageIO.read(textures.getInputStream(entry));
                    // Java takes a gray picture for linear light and would make it far too pale.
                    boolean gray = image.getColorModel().getColorSpace().getType() == java.awt.color.ColorSpace.TYPE_GRAY;
                    long r = 0, g = 0, b = 0, n = 0;
                    for (int y = 0; y < Math.min(16, image.getHeight()); y++) for (int x = 0; x < image.getWidth(); x++) {
                        int c = image.getRGB(x, y);
                        if ((c >>> 24) < 128 && !id.contains("glass")) continue;
                        if (gray) c = image.getRaster().getSample(x, y, 0)*(255/((1 << image.getColorModel().getComponentSize(0)) - 1))*0x10101;
                        r += c >> 16 & 255; g += c >> 8 & 255; b += c & 255; n++;
                    }
                    if (n > 0) return (int) (r/n*(tint >> 16 & 255)/255) << 16 | (int) (g/n*(tint >> 8 & 255)/255) << 8 | (int) (b/n*(tint & 255)/255);
                }
            } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            return s.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        });
    }

    static void sheet(Landmark mark, String kind, List<BufferedImage> shots, int across) throws Exception { sheet(mark.id(), kind, shots, across); }
    static void sheet(String id, String kind, List<BufferedImage> shots, int across) throws Exception {
        int size = shots.getFirst().getWidth(), rows = Math.ceilDiv(shots.size(), across), band = 28;
        BufferedImage sheet = new BufferedImage(size*across, size*rows + band, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        g.drawString(id + ": offline drawing of the generated " + (kind.equals("far") ? "far voxels" : "blocks") + ", each in the mean colour of its texture. Not a screenshot.", 8, 19);
        for (int i = 0; i < shots.size(); i++) g.drawImage(shots.get(i), i%across*size, band + i/across*size, null);
        g.dispose();
        Path file = OUT.resolve(id + "-" + kind + ".png");
        ImageIO.write(sheet, "png", file.toFile());
        System.out.println("Drew " + file);
    }
}

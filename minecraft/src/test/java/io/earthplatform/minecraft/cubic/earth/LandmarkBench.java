package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.CubicSettings;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Draws the landmarks from the blocks and voxels the generator makes on the real ground, without the game. Set
 * {@code EARTH_LANDMARK_DRAWINGS} to a folder for the pictures and {@code EARTH_LANDMARK_CACHE} to one for map data.
 * {@code EARTH_LANDMARK_ONLY} picks one by name.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_LANDMARK_DRAWINGS", matches = ".+")
class LandmarkBench {
    private static final Path OUT = Path.of(System.getenv().getOrDefault("EARTH_LANDMARK_DRAWINGS", "."));
    private static final Path CACHE = Path.of(System.getenv().getOrDefault("EARTH_LANDMARK_CACHE", "."));
    private static final int SKY = 0xBFD9F2;

    @Test void draw() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
        var biomes = EarthShorelineTest.biomes;
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, CACHE);
        Files.createDirectories(OUT);
        String only = System.getenv().getOrDefault("EARTH_LANDMARK_ONLY", "");
        for (Landmark mark : Landmark.ALL) if (mark.id().contains(only)) {
            Path world = Files.createTempDirectory(CACHE, "landmark-world");
            CubicSettings.pinEarth(world, EarthSettings.at(mark.latitude(), mark.longitude()), "", true);
            sheets(mark, (CityEarthGenerator) CubicSettings.open(world, 1234L, biomes));
        }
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

    /** Voxels of one size, each column of which can hang a little lower, as the engine draws them. */
    record Volume(int x0, int y0, int z0, int step, int wide, int rows, int[] colours, double[] drops) {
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
        }
        return new Volume(cx0*width, bottom*width, cz0*width, step, n*16, h*16, colours, drops);
    }

    private static void put(int[] colours, int wide, int rows, LevelChunkSection section, int x, int y, int z) {
        for (int c = 0; c < 4096; c++) {
            BlockState state = section.getBlockState(c & 15, c >> 8, c >> 4 & 15);
            if (!state.isAir()) colours[((z + (c >> 4 & 15))*wide + x + (c & 15))*rows + y + (c >> 8)] = 0xFF000000 | colour(state);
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
        int face = 0;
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
                    if (c != 0) return shade(c, side, dx, dz, at-in, ox+at*dx, oy+at*dy, oz+at*dz);
                } else if (row < 0) return 0x7C8A94;
                if (Math.abs(dy) < 1e-9) break;
                at = (base + (dy < 0 ? row : row+1)*(double) v.step - oy)/dy + 1e-7;
                side = 1;
            }
            face = tx < tz ? 2 : 3;
            t = leave + 1e-7;
        }
        return SKY;
    }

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
                    long r = 0, g = 0, b = 0, n = 0;
                    for (int y = 0; y < Math.min(16, image.getHeight()); y++) for (int x = 0; x < image.getWidth(); x++) {
                        int c = image.getRGB(x, y);
                        if ((c >>> 24) < 128 && !id.contains("glass")) continue;
                        r += c >> 16 & 255; g += c >> 8 & 255; b += c & 255; n++;
                    }
                    if (n > 0) return (int) (r/n*(tint >> 16 & 255)/255) << 16 | (int) (g/n*(tint >> 8 & 255)/255) << 8 | (int) (b/n*(tint & 255)/255);
                }
            } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            return s.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        });
    }

    static void sheet(Landmark mark, String kind, List<BufferedImage> shots, int across) throws Exception {
        int size = shots.getFirst().getWidth(), rows = Math.ceilDiv(shots.size(), across), band = 28;
        BufferedImage sheet = new BufferedImage(size*across, size*rows + band, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        g.drawString(mark.id() + ": offline drawing of the generated " + (kind.equals("far") ? "far voxels" : "blocks") + ", each in the mean colour of its texture. Not a screenshot.", 8, 19);
        for (int i = 0; i < shots.size(); i++) g.drawImage(shots.get(i), i%across*size, band + i/across*size, null);
        g.dispose();
        Path file = OUT.resolve(mark.id() + "-" + kind + ".png");
        ImageIO.write(sheet, "png", file.toFile());
        System.out.println("Drew " + file);
    }
}

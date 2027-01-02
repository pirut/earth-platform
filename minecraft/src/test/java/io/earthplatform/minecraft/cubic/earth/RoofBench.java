package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.client.FarCoverShown;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Draws real towns from the blocks and voxels the generator makes, without the game, and counts how their roofs come out. Set
 * {@code EARTH_LANDMARK_DRAWINGS} to a folder for the pictures and {@code EARTH_LANDMARK_CACHE} to one for map data; {@code EARTH_ROOF_ONLY}
 * picks places by name. Near drawings show stairs and slabs in their own shape.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_LANDMARK_DRAWINGS", matches = ".+")
class RoofBench {
    private static final Path OUT = Path.of(System.getenv().getOrDefault("EARTH_LANDMARK_DRAWINGS", "."));
    private static final Path CACHE = Path.of(System.getenv().getOrDefault("EARTH_LANDMARK_CACHE", "."));

    record Place(String id, double latitude, double longitude) {}
    static final List<Place> PLACES = List.of(new Place("edam", 52.5128, 5.0500), new Place("rothenburg", 49.3775, 10.1790),
            new Place("copenhagen", 55.6795, 12.5725), new Place("caen-village", 49.2560, -0.3720), new Place("park-slope", 40.6705, -73.9780),
            new Place("tokyo", 35.6540, 139.7530), new Place("kyoto", 35.0030, 135.7780), new Place("marrakech", 31.6290, -7.9870),
            new Place("sydney", -33.8975, 151.1790), new Place("cusco", -13.5170, -71.9760),
            // Streets that had no houses or few, and two towns that are mapped well.
            new Place("giza", 30.0087, 31.1715), new Place("cairo", 30.0421, 31.2543), new Place("delhi", 28.6490, 77.2838), new Place("jakarta", -6.3079, 106.7410),
            new Place("kinshasa", -4.3731, 15.3176), new Place("lagos", 6.5300, 3.3540), new Place("istanbul", 41.0160, 28.9440));

    @Test void draw() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, CACHE);
        Files.createDirectories(OUT);
        List<String> only = List.of(System.getenv().getOrDefault("EARTH_ROOF_ONLY", "").split(","));
        String style = System.getenv().getOrDefault("EARTH_ROOF_STYLE", "streets-v4");
        boolean pictures = !"numbers".equals(System.getenv("EARTH_ROOF_WHAT"));
        System.setProperty("earthplatform.earth.cityStyle", style);
        try {
            for (Place place : PLACES) if (only.contains("") || only.contains(place.id)) {
                Path world = Files.createTempDirectory(CACHE, "roof-world");
                CubicSettings.pinEarth(world, EarthSettings.at(place.latitude, place.longitude), "", true);
                CityEarthGenerator city = (CityEarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes);
                double[] at = city.grid().toBlock(place.latitude, place.longitude);
                int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]);
                count(place, city, x, z);
                if (pictures) pictures(place, city, x, z);
            }
        } finally { System.clearProperty("earthplatform.earth.cityStyle"); }
    }

    private static void pictures(Place place, CityEarthGenerator city, int x, int z) throws Exception {
        int reach = 80, low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int j = -reach; j <= reach; j += 4) for (int i = -reach; i <= reach; i += 4) {
            int bx = x+i, bz = z+j;
            low = Math.min(low, patiently(() -> city.surfaceY(bx, bz)));
            high = Math.max(high, patiently(() -> city.skyTopY(bx, bz)));
        }
        int y = patiently(() -> city.surfaceY(x, z)), top = Math.min(high + 6, y + 110);
        LandmarkBench.Volume near = near(city, x-reach, z-reach, 2*reach, low-3, top);
        LandmarkBench.sheet(place.id, "near", List.of(half(near, x, y+6, z, 150, 35, 5.2, "From the southeast"), half(near, x, y+6, z, 330, 35, 5.2, "From the northwest"),
                half(near, x, y+6, z, 0, 89.9, 5.2, "From above, north up"), half(near, x, y+5, z, 200, 22, 13, "Closer")), 2);
        List<BufferedImage> street = new ArrayList<>();
        for (CitySource.Road road : streets(city, x, z)) {
            double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), bearing = Math.toDegrees(Math.atan2(dx, -dz));
            double[] at = nearest(road, x, z);
            int ex = (int) Math.floor(at[0]), ez = (int) Math.floor(at[1]), eye = patiently(() -> city.surfaceY(ex, ez));
            street.add(stand(near, ex + .5, eye + 2.7, ez + .5, bearing + 28, "In the street"));
            street.add(stand(near, ex + .5, eye + 2.7, ez + .5, bearing + 90, "Across it"));
        }
        if (!street.isEmpty()) LandmarkBench.sheet(place.id, "street", street, 2);
        near = null;
        List<BufferedImage> far = new ArrayList<>();
        for (int level = 1; level <= 6; level++) {
            int wide = Math.max(320, 32 << level);
            far.add(LandmarkBench.shot(far(city, level, x-wide/2, z-wide/2, wide, low-20, top+10), x, y+6, z, 150, 30, 480.0/(wide*.9), 480, "Level " + level + ", " + (1 << level) + " m voxels"));
        }
        LandmarkBench.sheet(place.id, "far", far, 3);
    }

    /** Two streets close by with houses on them, one across the other if there is one. */
    private static List<CitySource.Road> streets(CityEarthGenerator city, int x, int z) throws Exception {
        var found = patiently(() -> city.nearby(x - 48, z - 48, 96));
        List<CitySource.Road> out = new ArrayList<>();
        var near = new ArrayList<>(found.roads());
        near.removeIf(r -> r.bridge() || r.layer() != 0 || Math.hypot(r.endX() - r.x(), r.endZ() - r.z()) < 10
                || Math.hypot(nearest(r, x, z)[0] - x, nearest(r, x, z)[1] - z) > 60
                || !List.of("minor", "residential", "living_street", "unclassified", "tertiary", "secondary", "primary", "pedestrian").contains(r.kind()));
        near.sort(java.util.Comparator.comparingDouble(r -> Math.hypot(nearest(r, x, z)[0] - x, nearest(r, x, z)[1] - z)));
        for (var r : near) if (out.isEmpty() || out.size() < 2 && Math.hypot(nearest(r, x, z)[0] - nearest(out.getFirst(), x, z)[0], nearest(r, x, z)[1] - nearest(out.getFirst(), x, z)[1]) > 15) out.add(r);
        return out;
    }

    /** The point of a street closest to a place, not right at its end, where another one crosses. */
    private static double[] nearest(CitySource.Road r, double x, double z) {
        double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), t = Math.clamp(((x - r.x())*dx + (z - r.z())*dz) / (dx*dx + dz*dz), .3, .7);
        return new double[]{r.x() + t*dx, r.z() + t*dz};
    }

    /** What someone sees who stands at a point, in a volume of half blocks. */
    private static BufferedImage stand(LandmarkBench.Volume v, double x, double y, double z, double bearing, String title) {
        int size = 720;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        double b = Math.toRadians(bearing), fx = Math.sin(b), fz = -Math.cos(b);
        java.util.stream.IntStream.range(0, size).parallel().forEach(py -> {
            for (int px = 0; px < size; px++) {
                int r = 0, g = 0, bl = 0;
                for (int s = 0; s < 4; s++) {
                    double across = (px + .25 + (s & 1)*.5 - size/2.0)/size*1.7, up = (size*.62 - py - .25 - (s >> 1)*.5)/size*1.7, n = Math.sqrt(1 + across*across + up*up);
                    int c = LandmarkBench.trace(v, x*2, y*2, z*2, (fx - fz*across)/n, up/n, (fz + fx*across)/n);
                    r += c >> 16 & 255; g += c >> 8 & 255; bl += c & 255;
                }
                image.setRGB(px, py, r/4 << 16 | g/4 << 8 | bl/4);
            }
        });
        return image;
    }

    /** How the walls come out: what each building's is made of, columns of another block from floor to eaves, and the mean colour close up. */
    private static long[] walls(Place place, List<CityBuilding> all, CityEarthGenerator city) {
        long columns = 0, stripes = 0, glass = 0, blocks = 0, corners = 0, openCorners = 0, between = 0, openBetween = 0, outside = 0, shut = 0;
        Map<Long, Long> stands = new HashMap<>();
        for (CityBuilding b : all) for (int z = (int) Math.floor(b.minZ); z <= b.maxZ; z++) for (int x = (int) Math.floor(b.minX); x <= b.maxX; x++)
            if (b.column(x+.5, z+.5, 8) != null) stands.put((long) x << 32 | z & 0xffffffffL, b.id);
        long[] far = new long[3], farStripes = new long[3], cornices = new long[3], tops = new long[3];
        for (int level = 0; level < 3; level++) for (CityBuilding b : all) if (!b.tower && !b.nave && !b.belfry) {
            int v = 1 << level;
            for (int z = Math.floorDiv((int) b.minZ, v)*v; z <= b.maxZ; z += v) for (int x = Math.floorDiv((int) b.minX, v)*v; x <= b.maxX; x += v) {
                CityBuilding.Slice s = b.column(x + (v >> 1) + .5, z + (v >> 1) + .5, v);
                if (s == null) continue;
                if (b.rise == 0 && b.facade != null) { tops[level]++; if (s.state(s.roof(), v, CitySampling.FAR).is(b.facade.look().cornice())) cornices[level]++; }
                if (!s.edge() || level == 0) continue;
                Map<Block, Integer> up = new HashMap<>();
                int high = 0;
                for (int y = Math.floorDiv(b.ground, v)*v + v; y < s.eave(); y += v, high++) up.merge(s.state(y, v, CitySampling.FAR).getBlock(), 1, Integer::sum);
                if (high < 3) continue;
                far[level]++;
                up.remove(b.wall);
                for (int n : up.values()) if (n >= high*.6) { farStripes[level]++; break; }
            }
        }
        long[] mean = new long[4];
        int homes = 0, doors = 0, steps = 0;
        Map<String, Integer> of = new HashMap<>();
        for (CityBuilding b : all) {
            of.merge(BuiltInRegistries.BLOCK.getKey(b.wall).getPath(), 1, Integer::sum);
            if (b.home) {
                homes++;
                try {
                    if (patiently(b::door).any()) doors++;
                    if (b.porch().built()) steps++;
                } catch (Exception failed) { throw new IllegalStateException(failed); }
            }
            Map<Integer, List<Block[]>> faces = new HashMap<>();
            Map<Integer, Map<Block, Integer>> kinds = new HashMap<>();
            Map<Integer, int[]> walls = new HashMap<>();
            for (int z = (int) Math.floor(b.minZ); z <= b.maxZ; z++) for (int x = (int) Math.floor(b.minX); x <= b.maxX; x++) {
                CityBuilding.Slice s = b.column(x+.5, z+.5, 1);
                if (s == null || !s.edge() || s.face() < 0 || s.eave() - s.bottom() < 5) continue;
                Block[] up = new Block[s.eave() - s.bottom() - 1];
                for (int i = 0; i < up.length; i++) {
                    BlockState state = s.shell(s.bottom() + 1 + i);
                    up[i] = state.getBlock();
                    blocks++;
                    if (up[i] instanceof TransparentBlock) glass++;
                    else if (!state.isAir()) kinds.computeIfAbsent(s.face(), k -> new HashMap<>()).merge(up[i], 1, Integer::sum);
                    if (state.isAir()) continue;
                    int c = colour(state);
                    mean[0] += c >> 16 & 255; mean[1] += c >> 8 & 255; mean[2] += c & 255; mean[3]++;
                }
                boolean open = false;
                for (Block block : up) open |= block instanceof TransparentBlock;
                if (s.corner()) { corners++; if (open) openCorners++; }
                Long next = stands.get((long) (x + s.wall().getStepX()) << 32 | (z + s.wall().getStepZ()) & 0xffffffffL);
                boolean touches = next != null && next != b.id;
                if (b.home && touches) { between++; if (open) openBetween++; }
                int[] free = walls.computeIfAbsent(s.face(), k -> new int[3]);
                free[0]++;
                if (touches) free[1]++;
                if (open) free[2]++;
                faces.computeIfAbsent(s.face(), k -> new ArrayList<>()).add(up);
            }
            for (int[] wall : walls.values()) if (wall[0] >= 5 && wall[1] < wall[0]*.5) { outside++; if (wall[2] == 0) shut++; }
            for (var face : faces.entrySet()) {
                Block usual = kinds.get(face.getKey()).entrySet().stream().max(Map.Entry.<Block, Integer>comparingByValue().thenComparing(e -> BuiltInRegistries.BLOCK.getKey(e.getKey()).toString())).orElseThrow().getKey();
                for (Block[] up : face.getValue()) {
                    columns++;
                    Map<Block, Integer> others = new HashMap<>();
                    for (Block block : up) if (block != usual && !(block instanceof TransparentBlock) && block != Blocks.AIR) others.merge(block, 1, Integer::sum);
                    if (others.values().stream().anyMatch(n -> n >= up.length*.6)) stripes++;
                }
            }
        }
        String most = of.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).limit(9).map(e -> e.getKey() + " " + e.getValue()).collect(java.util.stream.Collectors.joining(", "));
        System.out.printf("NUMBERS walls %s: %d columns, %.1f%% stripes, %.1f%% glass; %d homes, %d with a door, %d with steps; %s%n", place.id, columns, 100.0*stripes/Math.max(1, columns), 100.0*glass/Math.max(1, blocks), homes, doors, steps, most);
        System.out.printf("NUMBERS fronts %s: glass in %d of %d corner columns and %d of %d between homes and the next building; %d of %d walls that stand free are blank; stripes %.2f%% of level 1 and %.2f%% of level 2; cornice on %.0f%%, %.0f%% and %.0f%% of flat roofs at levels 0 to 2%n", place.id, openCorners, corners, openBetween, between, shut, outside,
                100.0*farStripes[1]/Math.max(1, far[1]), 100.0*farStripes[2]/Math.max(1, far[2]), 100.0*cornices[0]/Math.max(1, tops[0]), 100.0*cornices[1]/Math.max(1, tops[1]), 100.0*cornices[2]/Math.max(1, tops[2]));
        return mean;
    }

    private static BufferedImage half(LandmarkBench.Volume v, double x, double y, double z, double bearing, double above, double zoom, String title) {
        return LandmarkBench.shot(v, x*2, y*2, z*2, bearing, above, zoom/2, 720, title);
    }

    /** What a roof looks like from the air. */
    private static String family(BlockState top) {
        int c = colour(top), r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255, light = (r*3 + g*6 + b)/10;
        if (g > r + 12 && g > b - 12) return "green";
        if (b > r + 25) return "blue";
        if (r > b + 45 && r > g + 25) return light > 78 ? "red" : "brown";
        if (r > b + 25 && light < 110) return "brown";
        return light < 85 ? "dark" : light < 145 ? "gray" : "pale";
    }

    private static void count(Place place, CityEarthGenerator city, int x, int z) throws Exception {
        int reach = 192;
        List<CityBuilding> all = new ArrayList<>();
        Map<Long, CitySource.Building> found = new LinkedHashMap<>();
        for (int j = -reach; j < reach; j += 128) for (int i = -reach; i < reach; i += 128) {
            int bx = x+i, bz = z+j;
            for (var f : patiently(() -> city.nearby(bx, bz, 128)).buildings()) found.putIfAbsent(f.id(), f);
        }
        for (var f : found.values()) if (f.base() == 0 && f.parent() == null) {
            CityBuilding b = patiently(() -> new CityBuilding(f, 1234L, city));
            if (Math.abs((b.minX + b.maxX)/2 - x) < reach && Math.abs((b.minZ + b.maxZ)/2 - z) < reach && b.maxX - b.minX < 300 && b.maxZ - b.minZ < 300) all.add(b);
        }
        int pitched = 0, plain = 0, straight = 0, towers = 0, darkTowers = 0, fronts = 0, blank = 0, skylights = 0;
        long slopes = 0, bumps = 0, pits = 0, jumps = 0, pairs = 0;
        long[] mean = new long[4];
        Map<String, Integer> colours = new TreeMap<>(), walls = new TreeMap<>();
        Map<Long, Integer> own = new HashMap<>();
        for (CityBuilding b : all) {
            int x0 = (int) Math.floor(b.minX), z0 = (int) Math.floor(b.minZ), w = (int) Math.ceil(b.maxX) - x0 + 1, d = (int) Math.ceil(b.maxZ) - z0 + 1;
            int[] tops = new int[w*d];
            Arrays.fill(tops, Integer.MIN_VALUE);
            Map<String, Integer> kinds = new HashMap<>();
            Map<Integer, int[]> faces = new HashMap<>();
            int highest = Integer.MIN_VALUE, columns = 0;
            for (int j = 0; j < d; j++) for (int i = 0; i < w; i++) {
                CityBuilding.Slice s = b.column(x0+i+.5, z0+j+.5, 1);
                if (s == null) continue;
                columns++;
                BlockState top = s.shell(s.roof());
                if (top.getBlock() == Blocks.LIGHT_BLUE_STAINED_GLASS) skylights++;
                int c = colour(top);
                mean[0] += c >> 16 & 255; mean[1] += c >> 8 & 255; mean[2] += c & 255; mean[3]++;
                own.put((long) (x0+i) << 32 | (z0+j) & 0xffffffffL, c);
                if (!s.edge()) kinds.merge(family(top), 1, Integer::sum);
                if (s.chimney()) continue;
                tops[j*w + i] = s.roof();
                highest = Math.max(highest, s.roof());
                if (s.edge() && s.face() >= 0) {
                    int[] seen = faces.computeIfAbsent(s.face(), k -> new int[2]);
                    seen[0]++;
                    for (int y = s.bottom() + 1; y < s.eave(); y++) if (s.shell(y).getBlock() instanceof TransparentBlock) { seen[1]++; break; }
                }
            }
            if (columns == 0) continue;
            for (int[] seen : faces.values()) if (seen[0] >= 8) { fronts++; if (seen[1] == 0) blank++; }
            if (!kinds.isEmpty()) colours.merge(kinds.entrySet().stream().max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey())).orElseThrow().getKey(), 1, Integer::sum);
            if (b.tower) { towers++; if (family(b.wall.defaultBlockState()).equals("dark")) darkTowers++; }
            walls.merge(family(b.wall.defaultBlockState()), 1, Integer::sum);
            if (b.rise < 1) continue;
            pitched++;
            double mx = 0, mz = 0, n = 0, xx = 0, zz = 0, xz = 0;
            for (int j = 0; j < d; j++) for (int i = 0; i < w; i++) {
                int t = tops[j*w + i];
                if (t == Integer.MIN_VALUE) continue;
                slopes++;
                int lower = 0, higher = 0;
                for (int k = 0; k < 4; k++) {
                    int a = i + (k == 0 ? 1 : k == 1 ? -1 : 0), c = j + (k == 2 ? 1 : k == 3 ? -1 : 0);
                    int o = a < 0 || c < 0 || a >= w || c >= d ? Integer.MIN_VALUE : tops[c*w + a];
                    if (o == Integer.MIN_VALUE) continue;
                    if (k == 0 || k == 2) { pairs++; if (Math.abs(o - t) > 1) jumps++; }
                    if (o < t) lower++;
                    if (o > t) higher++;
                }
                if (lower == 4) bumps++;
                if (higher == 4) pits++;
                if (t == highest) { mx += i; mz += j; n++; }
            }
            if (CityHome.area(b.rings.getFirst()) < .85 * 4*b.depth*b.reach || b.rings.size() > 1) continue;
            plain++;
            mx /= n; mz /= n;
            for (int j = 0; j < d; j++) for (int i = 0; i < w; i++) if (tops[j*w + i] == highest) { xx += (i-mx)*(i-mx); zz += (j-mz)*(j-mz); xz += (i-mx)*(j-mz); }
            // The ridge is one line of even width when its blocks lie close to the line through them.
            double turn = Math.atan2(2*xz, xx-zz)/2, off = 0, length = 0;
            for (int j = 0; j < d; j++) for (int i = 0; i < w; i++) if (tops[j*w + i] == highest) {
                off = Math.max(off, Math.abs((j-mz)*Math.cos(turn) - (i-mx)*Math.sin(turn)));
                length = Math.max(length, Math.abs((i-mx)*Math.cos(turn) + (j-mz)*Math.sin(turn)));
            }
            double side = Math.min(b.depth, b.reach);
            if (off <= 1.8 && 2*length + 1 >= 2*(Math.max(b.depth, b.reach) - side) - 2 && n >= 2*length*.8) straight++;
        }
        System.out.printf("NUMBERS %s: %d buildings, %d pitched, straight ridge %d of %d plain ones, %.1f bumps and %.1f pits in 1000 columns, %.1f jumps of two blocks or more in 1000 steps, roofs %s, walls %s, %d towers (%d dark), %d of %d fronts blank, %d panes in roofs%n",
                place.id, all.size(), pitched, straight, plain, 1000.0*bumps/Math.max(1, slopes), 1000.0*pits/Math.max(1, slopes), 1000.0*jumps/Math.max(1, pairs), colours, walls, towers, darkTowers, blank, fronts, skylights);
        StringBuilder line = new StringBuilder("COLOUR " + place.id + ": near " + hex(mean));
        StringBuilder sides = new StringBuilder();
        for (int level = 1; level <= 6; level++) {
            int wide = Math.max(2*reach, 32 << level);
            LandmarkBench.Volume v = far(city, level, x-wide/2, z-wide/2, wide, patiently(() -> city.surfaceY(x, z)) - 60, patiently(() -> city.surfaceY(x, z)) + 200);
            long[] sum = new long[4];
            for (int c = 0; c < v.wide()*v.wide(); c++) {
                int bx = v.x0() + (c % v.wide())*v.step() + v.step()/2, bz = v.z0() + (c / v.wide())*v.step() + v.step()/2;
                if (!own.containsKey((long) bx << 32 | bz & 0xffffffffL)) continue;
                int row = v.rows()-1;
                while (row >= 0 && v.colours()[c*v.rows() + row] == 0) row--;
                if (row < 0) continue;
                int shown = v.capRows()[c] == row ? v.caps()[c] : v.colours()[c*v.rows() + row];
                sum[0] += shown >> 16 & 255; sum[1] += shown >> 8 & 255; sum[2] += shown & 255; sum[3]++;
            }
            line.append(", level ").append(level).append(' ').append(hex(sum));
            sides.append(", level ").append(level).append(' ').append(hex(side(v, own)));
        }
        System.out.println(line);
        long[] near = walls(place, all, city);
        System.out.println(sides.insert(0, "COLOUR walls " + place.id + ": near " + hex(near)));
        cost(place, city, x, z);
    }

    /** The mean colour of what shows at the sides of buildings in a far view, but for the tops. */
    private static long[] side(LandmarkBench.Volume v, Map<Long, Integer> own) {
        long[] sum = new long[4];
        int w = v.wide(), rows = v.rows();
        for (int j = 1; j < w-1; j++) for (int i = 1; i < w-1; i++) {
            int bx = v.x0() + i*v.step() + v.step()/2, bz = v.z0() + j*v.step() + v.step()/2;
            if (!own.containsKey((long) bx << 32 | bz & 0xffffffffL)) continue;
            for (int k = 0; k < rows-1; k++) {
                int c = v.colours()[(j*w + i)*rows + k];
                if (c == 0 || v.colours()[(j*w + i)*rows + k+1] == 0) continue;
                for (int o : new int[]{(j*w + i-1), (j*w + i+1), ((j-1)*w + i), ((j+1)*w + i)}) if (v.colours()[o*rows + k] == 0) {
                    sum[0] += c >> 16 & 255; sum[1] += c >> 8 & 255; sum[2] += c & 255; sum[3]++;
                }
            }
        }
        return sum;
    }

    private static String hex(long[] sum) { return sum[3] == 0 ? "none" : String.format("#%02x%02x%02x", sum[0]/sum[3], sum[1]/sum[3], sum[2]/sum[3]); }

    private static void cost(Place place, CityEarthGenerator city, int x, int z) throws Exception {
        int cy = patiently(() -> city.surfaceY(x, z)) >> 4;
        double cube = 1e9;
        double[] column = {1e9, 1e9, 1e9};
        for (int pass = 0; pass < 6; pass++) {
            long began = System.nanoTime();
            for (int j = -3; j < 3; j++) for (int i = -3; i < 3; i++) for (int k = 0; k < 2; k++) {
                int cx = (x >> 4) + i, cz = (z >> 4) + j, h = cy + k;
                patiently(() -> city.generate(cx, h, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
            }
            if (pass > 0) cube = Math.min(cube, (System.nanoTime()-began)/72e6);
            for (int level = 1; level <= 3; level++) {
                int width = 16 << level, l = level;
                began = System.nanoTime();
                for (int j = -1; j < 2; j++) for (int i = -1; i < 2; i++) {
                    int cx = Math.floorDiv(x, width) + i, cz = Math.floorDiv(z, width) + j;
                    patiently(() -> { city.farColumnCompact(l, cx, cz, new FarColumn()); return 0; });
                }
                if (pass > 0) column[level-1] = Math.min(column[level-1], (System.nanoTime()-began)/9e6);
            }
        }
        System.out.printf("COST %s: %.2f ms a cube, %.2f, %.2f and %.2f ms a far column of levels 1 to 3%n", place.id, cube, column[0], column[1], column[2]);
    }

    static <T> T patiently(java.util.concurrent.Callable<T> work) throws Exception {
        for (long end = System.nanoTime() + 300_000_000_000L; ; Thread.sleep(50)) {
            try { return work.call(); }
            catch (MissingTerrainException missing) { if (System.nanoTime() > end) throw missing; }
        }
    }

    private static final Map<Block, BlockState> WHOLE = new HashMap<>();
    /** The mean colour of a block, for stairs and slabs that of the whole block they are cut from. */
    private static int colour(BlockState state) {
        return LandmarkBench.colour(!(state.getBlock() instanceof StairBlock || state.getBlock() instanceof SlabBlock) ? state : WHOLE.computeIfAbsent(state.getBlock(), cut -> {
            String id = BuiltInRegistries.BLOCK.getKey(cut).getPath().replaceAll("_(stairs|slab)$", "");
            for (String name : new String[] {id, id + "s", id + "_planks", id + "_block"}) {
                var whole = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.withDefaultNamespace(name));
                if (whole.isPresent()) return whole.get().defaultBlockState();
            }
            return cut.defaultBlockState();
        }));
    }

    private static final Map<BlockState, Integer> SHAPES = new HashMap<>();
    /** Which eighths of its block a state fills. */
    private static int shape(BlockState state) {
        return SHAPES.computeIfAbsent(state, s -> {
            int mask = 0;
            for (AABB box : s.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) for (int k = 0; k < 8; k++)
                if (box.contains(.25 + (k & 1)*.5, .25 + (k >> 2)*.5, .25 + (k >> 1 & 1)*.5)) mask |= 1 << k;
            return s.getFluidState().isEmpty() ? mask : 255;
        });
    }

    static LandmarkBench.Volume near(CityEarthGenerator city, int x0, int z0, int wide, int low, int high) throws Exception {
        int cx0 = x0 >> 4, cz0 = z0 >> 4, cy0 = low >> 4, n = (wide >> 4) + 1, h = (high >> 4) - cy0 + 1, w = n*32, rows = h*32;
        int[] colours = new int[w*w*rows];
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) for (int k = 0; k < h; k++) {
            int cx = cx0+i, cy = cy0+k, cz = cz0+j;
            LevelChunkSection section = patiently(() -> city.generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
            for (int c = 0; c < 4096; c++) {
                BlockState state = section.getBlockState(c & 15, c >> 8, c >> 4 & 15);
                if (state.isAir()) continue;
                int colour = (state.getBlock() instanceof TransparentBlock ? 0x80000000 : 0xFF000000) | colour(state), mask = shape(state);
                for (int e = 0; e < 8; e++) if ((mask >> e & 1) != 0)
                    colours[((j*32 + (c >> 4 & 15)*2 + (e >> 1 & 1))*w + i*32 + (c & 15)*2 + (e & 1))*rows + k*32 + (c >> 8)*2 + (e >> 2)] = colour;
            }
        }
        return new LandmarkBench.Volume(cx0*32, cy0*32, cz0*32, 1, w, rows, colours, new double[w*w]);
    }

    static LandmarkBench.Volume far(CityEarthGenerator city, int level, int x0, int z0, int wide, int low, int high) throws Exception {
        int step = 1 << level, width = 16*step, cx0 = Math.floorDiv(x0, width), cz0 = Math.floorDiv(z0, width), n = Math.floorDiv(x0+wide-1, width) - cx0 + 1;
        int bottom = Math.floorDiv(low, width), h = Math.floorDiv(high, width) - bottom + 1, w = n*16, rows = h*16;
        int[] colours = new int[w*w*rows], caps = new int[w*w], capRows = new int[w*w];
        double[] drops = new double[w*w];
        Arrays.fill(capRows, -1);
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int cx = cx0+i, cz = cz0+j;
            FarColumn column = patiently(() -> { FarColumn out = new FarColumn(); city.farColumnCompact(level, cx, cz, out); return out; });
            var sections = column.packet != null && column.sections.isEmpty() ? column.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : column.sections;
            for (int s = 0; s < sections.size(); s++) {
                int k = column.bottom + s - bottom;
                if (sections.get(s) != null && k >= 0 && k < h) for (int c = 0; c < 4096; c++) {
                    BlockState state = sections.get(s).getBlockState(c & 15, c >> 8, c >> 4 & 15);
                    if (!state.isAir()) colours[((j*16 + (c >> 4 & 15))*w + i*16 + (c & 15))*rows + k*16 + (c >> 8)] = (state.getBlock() instanceof TransparentBlock ? 0x80000000 : 0xFF000000) | colour(state);
                }
            }
            int[] shownRows = new int[256];
            BlockState[] cover = FarCoverShown.of(level, sections, column.drops, shownRows);
            for (int c = 0; c < 256; c++) {
                int at = (j*16 + (c >> 4))*w + i*16 + (c & 15);
                drops[at] = column.drops[c]/(double) Far.DROP_UNIT;
                if (cover == null || cover[c] == null) continue;
                caps[at] = 0xFF000000 | colour(cover[c]);
                capRows[at] = (column.bottom - bottom)*16 + shownRows[c];
            }
        }
        return new LandmarkBench.Volume(cx0*width, bottom*width, cz0*width, step, w, rows, colours, drops, caps, capRows);
    }
}

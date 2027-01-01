package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.minecraft.cubic.earth.CityStreetsBench.Place;
import io.earthplatform.minecraft.cubic.earth.CityStreetsBench.Town;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Counts what the open ground of real towns is made of, and draws it. It takes the settings of {@link CityStreetsBench}. */
@EnabledIfEnvironmentVariable(named = "EARTH_STREETS_BENCH", matches = ".+")
class CityGroundBench {
    private static final int SIDE = CityStreetsBench.SIDE;
    static final List<Place> PLACES = List.of(new Place("Lower Manhattan", 40.7075, -74.0100), new Place("Park Slope", 40.6705, -73.9780),
            new Place("Sydney", -33.8690, 151.2060), new Place("Tokyo", 35.6717, 139.7650), new Place("Paris", 48.8700, 2.3480),
            new Place("Barcelona", 41.3930, 2.1620),
            new Place("Rothenburg", 49.3775, 10.1790), new Place("Edam", 52.5125, 5.0490), new Place("Levittown", 40.7288, -73.5162),
            new Place("Phoenix", 33.4864, -112.1934), new Place("London", 51.4780, -0.2040), new Place("Concord", -33.8264, 151.0917),
            // Built up, but with few houses or none: a container port, a rail yard, a mall in its car park, and a town whose houses are hardly mapped.
            new Place("Port Newark", 40.6840, -74.1510), new Place("Sunnyside Yard", 40.7505, -73.9290), new Place("Roosevelt Field", 40.7385, -73.6127),
            new Place("Gonda", 27.1340, 81.9619));
    /** What the yards of dry country are covered with. */
    private static final Set<Block> DESERT = Set.of(Blocks.GRAVEL, Blocks.WHITE_TERRACOTTA, Blocks.PACKED_MUD, Blocks.SMOOTH_SANDSTONE, Blocks.SAND);

    @BeforeAll static void boot() throws Exception { CityStreetsBench.boot(); }

    private static boolean trunk(BlockState s) { return s.getBlock() instanceof RotatedPillarBlock && s.ignitedByLava(); }
    private static final Set<Block> SPECKS = Set.of(Blocks.GRAVEL, Blocks.ANDESITE, Blocks.STONE_BRICKS);

    private static void count(Town town, String name) throws Exception {
        CityEarthGenerator city = town.city;
        int cells = SIDE * SIDE;
        boolean[] walk = new boolean[cells], street = new boolean[cells];
        Set<Road> roads = new HashSet<>();
        for (int z = 0; z < SIDE; z += 64) for (int x = 0; x < SIDE; x += 64) roads.addAll(city.nearby(town.x0 + x, town.z0 + z, 64).roads());
        double metres = 0;
        int trees = 0;
        boolean[] near = new boolean[cells], kerb = new boolean[cells];
        for (Road r : roads) {
            int rank = CityPlan.rank(r.kind());
            if (r.bridge() || r.dirt() || rank < 2) continue;
            CityRoads design = city.streets().design(r, rank);
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), length = Math.hypot(dx, dz);
            if (length < .01) continue;
            for (double t = .5; t < length && design.sidewalk; t++) if (town.inside(r.x() + t * dx / length, r.z() + t * dz / length)) metres += city.scale((int) r.x(), (int) r.z());
            for (int z = Math.max(0, (int) (Math.min(r.z(), r.endZ()) - 20 - town.z0)); z < SIDE && z + town.z0 < Math.max(r.z(), r.endZ()) + 20; z++)
                for (int x = Math.max(0, (int) (Math.min(r.x(), r.endX()) - 20 - town.x0)); x < SIDE && x + town.x0 < Math.max(r.x(), r.endX()) + 20; x++) {
                    double bx = town.x0 + x + .5, bz = town.z0 + z + .5, t = Math.clamp(((bx - r.x()) * dx + (bz - r.z()) * dz) / (length * length), 0, 1);
                    double distance = Math.hypot(bx - r.x() - t * dx, bz - r.z() - t * dz);
                    int k = z * SIDE + x;
                    if (distance <= design.radius && design.contains(distance, (bx - r.x()) * dz - (bz - r.z()) * dx)) street[k] = true;
                    else if (design.sidewalk && distance <= design.radius + design.verge) walk[k] = true;
                    if (design.sidewalk && distance <= design.radius + 5) near[k] = true;
                    if (rank >= 3 && distance <= design.radius + 12) kerb[k] = true;
                }
        }
        int open = 0, green = 0, walks = 0, soft = 0, pits = 0, specks = 0, plants = 0, inStreet = 0, walls = 0, touching = 0, small = 0;
        boolean[] lawn = new boolean[cells], pit = new boolean[cells];
        for (int k = 0; k < cells; k++) {
            if (town.built[k]) {
                boolean outside = false, grass = false;
                for (int d : new int[] {1, -1, SIDE, -SIDE}) {
                    int n = k + d;
                    if (n < 0 || n >= cells || Math.abs(n % SIDE - k % SIDE) > 1 || town.built[n]) continue;
                    outside = true;
                    grass |= CityStreetsBench.green(town.on[n]);
                }
                if (outside) walls++;
                if (grass) touching++;
                continue;
            }
            if (!town.on[k].getFluidState().isEmpty()) continue;
            BlockState above = town.block(k % SIDE, town.walk[k] + 1 >> 1, k / SIDE);
            pit[k] = trunk(above);
            open++;
            lawn[k] = CityStreetsBench.green(town.on[k]);
            if (lawn[k]) green++;
            if (pit[k] && near[k] && !street[k]) trees++;
            if (street[k] && lawn[k]) inStreet++;
            if (walk[k] && !street[k]) {
                walks++;
                if (pit[k]) pits++;
                else if (lawn[k]) soft++;
                else if (SPECKS.contains(town.on[k].getBlock())) specks++;
                if (!above.isAir() && !pit[k]) plants++;
            }
        }
        // Patches of green that don't run out of the square.
        double scale = city.scale(town.x0 + SIDE / 2, town.z0 + SIDE / 2);
        int[] stack = new int[cells];
        boolean[] seen = new boolean[cells];
        for (int k = 0; k < cells; k++) {
            if (!lawn[k] || seen[k]) continue;
            int n = 0, size = 0;
            boolean cut = false, tree = false;
            stack[n++] = k;
            seen[k] = true;
            while (n > 0) {
                int at = stack[--n], x = at % SIDE, z = at / SIDE;
                size++;
                tree |= pit[at];
                if (x == 0 || z == 0 || x == SIDE - 1 || z == SIDE - 1) { cut = true; continue; }
                for (int d : new int[] {1, -1, SIDE, -SIDE}) if (lawn[at + d] && !seen[at + d]) { seen[at + d] = true; stack[n++] = at + d; }
            }
            if (!cut && !(tree && size <= 4) && size * scale * scale < 30) small++;
        }
        // What lies within twelve blocks of a kerb. A garden is made of clean squares of four by four, all else that is green is stray.
        boolean[] whole = new boolean[cells];
        for (int z = 0; z + 4 <= SIDE; z++) for (int x = 0; x + 4 <= SIDE; x++) {
            Block first = town.on[z * SIDE + x].getBlock();
            boolean clean = lawn[z * SIDE + x] || DESERT.contains(first) && !street[z * SIDE + x];
            for (int j = 0; j < 4 && clean; j++) for (int i = 0; i < 4 && clean; i++) {
                int k = (z + j) * SIDE + x + i;
                clean = !town.built[k] && (town.on[k].is(first) || pit[k] || first != Blocks.SAND && town.on[k].is(Blocks.SAND) && DESERT.contains(first)) && !walk[k];
            }
            if (clean) for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) whole[(z + j) * SIDE + x + i] = true;
        }
        int beside = 0, yard = 0, stray = 0;
        for (int k = 0; k < cells; k++) {
            if (!kerb[k] || street[k] || town.built[k] || !town.on[k].getFluidState().isEmpty()) continue;
            beside++;
            if (whole[k]) yard++;
            else if (lawn[k] && !pit[k]) stray++;
        }
        int[] yards = yards(town, street, walk);
        // All of the square's dry ground, streets too: what share is green, and what it is made of most.
        Map<Block, Integer> kinds = new HashMap<>();
        for (int k = 0; k < cells; k++) if (!town.built[k] && town.on[k].getFluidState().isEmpty()) kinds.merge(town.on[k].getBlock(), 1, Integer::sum);
        StringBuilder most = new StringBuilder();
        kinds.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(7).forEach(e -> most.append(String.format(Locale.ROOT, " %s %.0f%%", net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(e.getKey()).getPath(), 100.0 * e.getValue() / kinds.values().stream().mapToInt(i -> i).sum())));
        System.out.printf(Locale.ROOT, "ALL %s %s | green %.0f%% of %d open columns, %.0f%% built on, %d houses |%s%n", name, CityStreetsBench.TAG, 100.0 * green / Math.max(1, open), open, 100.0 * IntStream.range(0, cells).filter(k -> town.built[k]).count() / cells,
                CityStyleFixtureTest.buildings(city).size(), most);
        System.out.printf(Locale.ROOT, "BESIDE %s %s | within 12 blocks of a kerb: paving %.0f%%, yards and parks %.0f%%, stray green %.1f%% of %d%n", name, CityStreetsBench.TAG,
                100.0 * (beside - yard - stray) / Math.max(1, beside), 100.0 * yard / Math.max(1, beside), 100.0 * stray / Math.max(1, beside), beside);
        System.out.printf(Locale.ROOT, "GROUND %s %s | sidewalk not paving %.1f%%, other stone %.1f%%, plants %.1f%% of %d | grass in the carriageway %d | green of open ground %.0f%% | patches under 30 m2 per ha %.1f"
                        + " | street trees per 100 m %.1f | walls touching grass %.0f%% of %d | front yards of one surface %d of %d | paths from the door %d of %d%n",
                name, CityStreetsBench.TAG, 100.0 * soft / Math.max(1, walks), 100.0 * specks / Math.max(1, walks), 100.0 * plants / Math.max(1, walks), walks, inStreet, 100.0 * green / Math.max(1, open),
                small / (cells * scale * scale / 1e4), 100 * trees / Math.max(1, metres), 100.0 * touching / Math.max(1, walls), walls, yards[0], yards[1], yards[2], yards[3]);
    }

    /** Front yards of a single surface, of how many, and front doors with something firm to walk on up to a street, of how many. */
    private static int[] yards(Town town, boolean[] street, boolean[] walk) throws Exception {
        int[] out = new int[4];
        for (CityBuilding home : CityStyleFixtureTest.buildings(town.city)) {
            if (!home.home || home.minX < town.x0 + 20 || home.minZ < town.z0 + 20 || home.maxX > town.x0 + SIDE - 21 || home.maxZ > town.z0 + SIDE - 21 || !home.door().any()) continue;
            CityHome.Porch porch = home.porch();
            if (porch.length() == 0) continue;
            int ox = porch.out().getStepX(), oz = porch.out().getStepZ(), wide = (int) ((ox != 0 ? home.maxZ - home.minZ : home.maxX - home.minX) / 2) - 1;
            Map<Block, Integer> found = new HashMap<>();
            int sum = 0;
            boolean reached = false;
            for (int s = -Math.min(5, wide); s <= Math.min(5, wide); s++) for (int d = 1; d <= 25; d++) {
                int sx = porch.startX() + ox * d + oz * s, sz = porch.startZ() + oz * d + ox * s;
                if (!town.inside(sx, sz)) break;
                int k = town.at(sx, sz);
                if (street[k] || walk[k]) { reached |= s == 0; break; }
                if (town.built[k]) break;
                BlockState on = town.on[k], above = town.block(k % SIDE, town.walk[k] + 1 >> 1, k / SIDE);
                Block block = on.getBlock();
                // A plant in its own pit.
                if (block == Blocks.SAND) continue;
                found.merge(above.isAir() || trunk(above) ? block : Blocks.SHORT_GRASS, 1, Integer::sum);
                sum++;
            }
            if (reached && sum >= 8) {
                out[1]++;
                int most = found.entrySet().stream().filter(e -> e.getKey() != Blocks.SMOOTH_STONE).mapToInt(Map.Entry::getValue).max().orElse(0);
                // The way to the door, the drive and the strip along the wall are no fault in a lawn.
                int stone = found.getOrDefault(Blocks.SMOOTH_STONE, 0) + found.getOrDefault(Blocks.SMOOTH_STONE_SLAB, 0);
                if (stone >= .9 * sum || most >= .9 * (sum - stone) && stone <= .6 * sum) out[0]++;
            }
            out[3]++;
            int start = town.at(porch.x(porch.length() - 1), porch.z(porch.length() - 1));
            Set<Integer> seen = new HashSet<>(Set.of(start));
            var queue = new java.util.ArrayDeque<>(seen);
            boolean way = false;
            while (!queue.isEmpty() && !way) {
                int k = queue.remove();
                way = street[k] || walk[k] || k % SIDE == 0 || k % SIDE == SIDE - 1 || k < SIDE || k >= SIDE * (SIDE - 1);
                for (int d : new int[] {1, -1, SIDE, -SIDE}) {
                    int n = k + d;
                    if (n >= 0 && n < SIDE * SIDE && !town.built[n] && (street[n] || !CityStreetsBench.green(town.on[n])) && !DESERT.contains(town.on[n].getBlock()) && Math.abs(town.walk[n] - town.walk[k] + (k == start && porch.way() == CityHome.Way.DOWN ? 1 : 0)) <= 2
                            && Math.abs(n % SIDE - start % SIDE) < 40 && Math.abs(n / SIDE - start / SIDE) < 40 && seen.add(n)) queue.add(n);
                }
            }
            if (way) out[2]++;
        }
        return out;
    }

    // Drawings ------------------------------------------------------------------------------------

    private static LandmarkBench.Volume volume(Town town) {
        int rows = 160, lowest = Arrays.stream(town.low).min().orElseThrow() * 16;
        int[] colours = new int[SIDE * SIDE * rows];
        for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) for (int y = 0; y < rows / 2; y++) {
            BlockState s = town.block(x, lowest + y, z);
            if (s.isAir()) continue;
            int colour = (s.getBlock() instanceof TransparentBlock ? 0x80000000 : 0xFF000000) | (s.getBlock() instanceof SlabBlock ? CityStreetsBench.colour(s) : LandmarkBench.colour(s));
            var box = s.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
            boolean plant = !s.getFluidState().isEmpty() || !box.isEmpty(), up = !box.isEmpty() && box.max(net.minecraft.core.Direction.Axis.Y) > .5 || !s.getFluidState().isEmpty();
            if (plant) colours[(z * SIDE + x) * rows + 2 * y] = colour;
            if (up) colours[(z * SIDE + x) * rows + 2 * y + 1] = colour;
        }
        return new LandmarkBench.Volume(0, 0, 0, 1, SIDE, rows, colours, new double[SIDE * SIDE]);
    }

    /** What people see: {@code up} half blocks over the ground at a place, looking along a bearing. */
    private static BufferedImage eye(LandmarkBench.Volume v, double x, double y, double z, double bearing, double down, int wide, int high) {
        BufferedImage image = new BufferedImage(wide, high, BufferedImage.TYPE_INT_RGB);
        double b = Math.toRadians(bearing), a = Math.toRadians(down);
        IntStream.range(0, high).parallel().forEach(py -> {
            for (int px = 0; px < wide; px++) {
                int r = 0, g = 0, bl = 0;
                for (int s = 0; s < 4; s++) {
                    double across = (px + .25 + (s & 1) * .5 - wide / 2.0) / wide * 1.5, up = (high / 2.0 - py - .25 - (s >> 1) * .5) / wide * 1.5;
                    double ahead = Math.cos(a) + up * Math.sin(a), rise = up * Math.cos(a) - Math.sin(a);
                    double dx = Math.sin(b) * ahead + Math.cos(b) * across, dz = -Math.cos(b) * ahead + Math.sin(b) * across;
                    // Half blocks are as high as whole ones are wide in the volume.
                    int c = LandmarkBench.trace(v, x, y, z, dx, 2 * rise, dz);
                    r += c >> 16 & 255; g += c >> 8 & 255; bl += c & 255;
                }
                image.setRGB(px, py, r / 4 << 16 | g / 4 << 8 | bl / 4);
            }
        });
        return image;
    }

    private static void draw(Town town, String name) throws Exception {
        LandmarkBench.Volume v = volume(town);
        int lowest = Arrays.stream(town.low).min().orElseThrow() * 16, middle = SIDE / 2;
        // From above, north up, one pixel's ray for each fifth of a block.
        int side = 160, zoom = 6;
        BufferedImage above = new BufferedImage(side * zoom, side * zoom, BufferedImage.TYPE_INT_RGB);
        IntStream.range(0, side * zoom).parallel().forEach(py -> {
            for (int px = 0; px < side * zoom; px++) above.setRGB(px, py, LandmarkBench.trace(v, middle - side / 2 + (px + .5) / zoom, 400, middle - side / 2 + (py + .5) / zoom, 1e-7, -1, 1e-7));
        });
        // On the carriageway of the street with houses nearest the middle, looking along it.
        double best = 1e9, x = middle, z = middle, bearing = 0;
        for (Road r : town.city.nearby(town.x0 + middle - 64, town.z0 + middle - 64, 128).roads()) {
            int rank = CityPlan.rank(r.kind());
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), length = Math.hypot(dx, dz);
            if (r.bridge() || rank < 3 || rank > 5 || length < 30) continue;
            double mx = (r.x() + r.endX()) / 2 - town.x0, mz = (r.z() + r.endZ()) / 2 - town.z0, away = Math.hypot(mx - middle, mz - middle) + r.x() * 1e-9 + (rank - 3) * 8;
            if (away >= best) continue;
            best = away;
            double back = Math.min(length / 2, 40);
            if (!town.inside(r.x() + dx / 2 - back * dx / length, r.z() + dz / 2 - back * dz / length)) back = 0;
            // A step to the side, so that a sidewalk shows.
            x = mx - back * dx / length - 2 * dz / length;
            z = mz - back * dz / length + 2 * dx / length;
            bearing = Math.toDegrees(Math.atan2(dx, -dz));
        }
        int ground = town.walk[(int) z * SIDE + (int) x] - 2 * lowest;
        BufferedImage street = eye(v, x, ground + 7, z, bearing, 6, 960, 540), high = eye(v, x - 14 * Math.sin(Math.toRadians(bearing)), ground + 44, z + 14 * Math.cos(Math.toRadians(bearing)), bearing, 32, 960, 540);
        String file = name.replace(' ', '-').toLowerCase(Locale.ROOT) + "-" + CityStreetsBench.TAG;
        javax.imageio.ImageIO.write(above, "png", CityStreetsBench.OUT.resolve("ground-" + file + "-above.png").toFile());
        javax.imageio.ImageIO.write(street, "png", CityStreetsBench.OUT.resolve("ground-" + file + "-street.png").toFile());
        javax.imageio.ImageIO.write(high, "png", CityStreetsBench.OUT.resolve("ground-" + file + "-high.png").toFile());
    }

    @Test void ground() throws Exception {
        String only = System.getenv().getOrDefault("EARTH_STREETS_PLACE", "");
        for (Place place : PLACES) if (place.name().startsWith(only)) {
            boolean dry = place.name().equals("Phoenix");
            try (var world = new CityStreetsBench.World(dry ? 2000 : 9000, dry ? ClimateSource.BWH : ClimateSource.CFB)) {
                Town town = new Town(world, place, CityEarthGenerator.Style.STREETS_V4);
                CityStreetsBench.measure(town, place.name());
                count(town, place.name());
                if (!"1".equals(System.getenv("EARTH_STREETS_NUMBERS"))) draw(town, place.name());
            }
        }
    }

    /** Any place, as name,latitude,longitude, with its real climate and the looks a new world has. */
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_STREETS_AT", matches = ".+") void anywhere() throws Exception {
        String[] p = System.getenv("EARTH_STREETS_AT").split(",");
        Place place = new Place(p[0], Double.parseDouble(p[1]), Double.parseDouble(p[2]));
        try (var world = new CityStreetsBench.World(-1, 0)) {
            Town town = new Town(world, place, CityEarthGenerator.Style.STREETS_V4);
            count(town, place.name());
            draw(town, place.name());
            for (int j = 0; j < SIDE; j += 32) for (int i = 0; i < SIDE; i += 32) {
                int x = town.x0 + i, z = town.z0 + j;
                var at = town.city.grid().tryBlockCentre(x, z);
                System.out.printf(Locale.ROOT, "AT %d %d | cover %d %s | %s%n", i, j, io.earthplatform.minecraft.cubic.CubicSettings.cover().certainCode(at.latitude(), at.longitude(), 0),
                        town.on[j * SIDE + i].getBlock(), world.climate.at(at.latitude(), at.longitude(), town.walk[j * SIDE + i] / 2 - 64));
            }
        }
    }

    @Test @EnabledIfEnvironmentVariable(named = "EARTH_FIND", matches = ".+") void find() throws Exception {
        for (String at : System.getenv("EARTH_FIND").split(";")) try (var world = new CityStreetsBench.World()) {
            String[] p = at.split(",");
            Place place = new Place(p[0], Double.parseDouble(p[1]), Double.parseDouble(p[2]));
            CityEarthGenerator city = world.city(place, CityEarthGenerator.Style.STREETS_V4);
            double[] c = city.grid().toBlock(place.latitude(), place.longitude());
            List<String> best = new java.util.ArrayList<>();
            for (int j = -5; j <= 5; j++) for (int i = -5; i <= 5; i++) {
                int x = (int) c[0] + i * 160, z = (int) c[1] + j * 160;
                var found = CityStreetsBench.patiently(() -> city.nearby(x - 128, z - 128, 256));
                long houses = found.buildings().stream().filter(b -> CityHome.area(b.rings().getFirst()) > 60 && CityHome.area(b.rings().getFirst()) < 420).count();
                var geo = city.grid().tryBlockCentre(x, z);
                best.add(String.format(Locale.ROOT, "%04d %.4f %.4f roads %d", houses, geo.latitude(), geo.longitude(), found.roads().size()));
            }
            best.sort(java.util.Comparator.reverseOrder());
            System.out.println("FIND " + p[0] + " " + best.subList(0, 4));
        }
    }
}

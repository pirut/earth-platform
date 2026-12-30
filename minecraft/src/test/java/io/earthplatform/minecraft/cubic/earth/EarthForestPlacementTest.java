package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A wet forest keeps its trees under {@code earth.forest=v1}: trunks actually placed in generated cubes and the
 * crowns of 8-block far voxels, in the interior and along a forest edge, compared with the pin off.
 */
class EarthForestPlacementTest {
    private static final double LAT = 50.3, LON = 9.3;
    /** Metres above the sea of the synthetic ground and of the climate grid, so the climate applies unshifted. */
    static final double HEIGHT = 200;
    private static Map<TagKey<Block>, List<Holder<Block>>> previousTags;

    @BeforeAll static void boot() throws Exception {
        EarthShorelineTest.bootRegistries();
        // Unit tests load no data packs, and without the dirt tag no tree can root.
        var blocks = BuiltInRegistries.BLOCK;
        previousTags = blocks.getTags().collect(Collectors.toMap(p -> p.getFirst(), p -> p.getSecond().stream().toList()));
        var tags = new HashMap<>(previousTags);
        tags.put(BlockTags.DIRT, holders(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.PODZOL, Blocks.COARSE_DIRT, Blocks.MYCELIUM,
                Blocks.ROOTED_DIRT, Blocks.MOSS_BLOCK, Blocks.MUD, Blocks.MUDDY_MANGROVE_ROOTS));
        tags.put(BlockTags.LEAVES, blocks.stream().filter(b -> b instanceof LeavesBlock).map(blocks::wrapAsHolder).toList());
        tags.put(BlockTags.REPLACEABLE_BY_TREES, holders(Blocks.SHORT_GRASS, Blocks.FERN, Blocks.VINE));
        blocks.bindTags(tags);
    }

    @AfterAll static void restoreTags() {
        if (previousTags != null) BuiltInRegistries.BLOCK.bindTags(previousTags);
    }

    private static List<Holder<Block>> holders(Block... blocks) {
        return Arrays.stream(blocks).map(BuiltInRegistries.BLOCK::wrapAsHolder).toList();
    }

    @Test void wetForestKeepsPlacedTreesAndDistantCrownsInsideAndAtItsEdge() throws Exception {
        // Wet and cool: oceanic, 10 C mean, 18 C warmest quarter, 2,200 mm of rain.
        HttpServer chelsa = chelsa(2832, 2912, 22000, ClimateSource.CFB);
        URI base = URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/");
        // Forest west of home, open grass from home eastward.
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, LAT, LON,
                     (dx, dz) -> HEIGHT, (dx, dz) -> dx < 0 ? WorldCoverSource.TREE_COVER : WorldCoverSource.GRASSLAND);
             var climate = new ClimateSource(base, null, true, 64, 2, Duration.ofSeconds(10))) {
            EarthGenerator off = generator(world, climate);
            EarthGenerator on = generator(world, climate);
            on.enableForestV1();

            // Interior: 96 x 96 blocks, 160 and more from the edge. Edge: the 10 blocks a column looks across for open land.
            Count inside = near(off, world.homeX - 256, world.homeX - 160, world.homeZ, world.homeZ + 96);
            Count insideOn = near(on, world.homeX - 256, world.homeX - 160, world.homeZ, world.homeZ + 96);
            Count edge = near(off, world.homeX - 10, world.homeX - 1, world.homeZ, world.homeZ + 256);
            Count edgeOn = near(on, world.homeX - 10, world.homeX - 1, world.homeZ, world.homeZ + 256);
            // 8-block voxels: a column well inside, and the voxels within their 16-block look across the edge.
            int far = crowns(off, world.homeX - 384, world.homeX - 256, world.homeZ);
            int farOn = crowns(on, world.homeX - 384, world.homeX - 256, world.homeZ);
            int farEdge = crowns(off, world.homeX - 16, world.homeX, world.homeZ);
            int farEdgeOn = crowns(on, world.homeX - 16, world.homeX, world.homeZ);
            String seen = "off/on trunks inside " + inside + " / " + insideOn + ", edge " + edge + " / " + edgeOn
                    + "; crown voxels inside " + far + " / " + farOn + ", edge " + farEdge + " / " + farEdgeOn;
            System.out.println(seen);

            // The fixture really is forest without the pin, and the pin really reaches these columns.
            assertTrue(inside.trunks > 0 && edge.trunks > 0 && far > 0 && farEdge > 0, seen);
            assertTrue(edgeOn.density < edge.density, "forest=v1 thins the edge it is given: " + seen);
            // Trees actually stand with the pin, and thinning never strips the forest.
            assertTrue(insideOn.trunks * 2 >= inside.trunks, seen);
            assertTrue(edgeOn.trunks > 0, seen);
            assertTrue(farOn * 2 >= far, seen);
            assertTrue(farEdgeOn > 0, seen);
        } finally {
            chelsa.stop(0);
        }
    }

    private static EarthGenerator generator(EarthShorelineTest.SyntheticWorld world, ClimateSource climate) {
        EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(LAT, LON),
                world.tiles, world.cover, climate, null);
        earth.customTrees(true);
        earth.setStandOverride(25.0);
        return earth;
    }

    record Count(int trunks, int density) {
        @Override public String toString() { return trunks + " (density " + density + ")"; }
    }

    /** Log blocks standing on the ground of dry columns in the generated cubes, and the columns' summed tree odds. */
    static Count near(EarthGenerator earth, int x0, int x1, int z0, int z1) {
        Map<String, LevelChunkSection> cubes = new HashMap<>();
        int trunks = 0, density = 0;
        int[] at = new int[2];
        for (int x = x0; x <= x1; x++) for (int z = z0; z < z1; z++) {
            earth.ground(x, z, at);
            Surface surface = earth.surface(x, z, at[0], at[1], 0, 1, null);
            density += surface.trees();
            int cx = x >> 4, cy = (at[0] + 1) >> 4, cz = z >> 4;
            LevelChunkSection cube = cubes.computeIfAbsent(cx + "," + cy + "," + cz, k -> earth.generate(cx, cy, cz));
            Block block = cube.getBlockState(x & 15, (at[0] + 1) & 15, z & 15).getBlock();
            if (block instanceof RotatedPillarBlock) trunks++;
        }
        return new Count(trunks, density);
    }

    /** Leaf voxels of 8-block far columns whose centres lie in x0..x1, across the 128 blocks south of z. */
    private static int crowns(EarthGenerator earth, int x0, int x1, int z) {
        int leaves = 0, cz = Math.floorDiv(z, 128);
        for (int cx = Math.floorDiv(x0, 128); cx <= Math.floorDiv(x1 - 1, 128); cx++) {
            FarColumn column = new FarColumn();
            earth.farColumn(3, cx, cz, column);
            for (LevelChunkSection section : column.sections) {
                if (section == null) continue;
                for (int vx = 0; vx < 16; vx++) {
                    int centre = cx * 128 + vx * 8 + 4;
                    if (centre < x0 || centre >= x1) continue;
                    for (int vy = 0; vy < 16; vy++) for (int vz = 0; vz < 16; vz++)
                        if (section.getBlockState(vx, vy, vz).getBlock() instanceof LeavesBlock) leaves++;
                }
            }
        }
        return leaves;
    }

    private static String layer(String variable) {
        return "climatologies/1981-2010/bio/CHELSA_" + variable + "_1981-2010_V.2.1.tif";
    }

    /** A CHELSA the same everywhere: temperatures in tenths of a kelvin, rain in tenths of a millimetre. */
    static HttpServer chelsa(int mean, int warmest, int rain, int koppen) throws Exception { return chelsa(mean, warmest, Map.of(), rain, koppen); }

    /** The same, but some rows of the warmest quarter as given. */
    static HttpServer chelsa(int mean, int warmest, Map<Integer, short[]> warmestRows, int rain, int koppen) throws Exception {
        var make = Class.forName("io.earthplatform.geography.globe.GlobeTest")
                .getDeclaredMethod("syntheticClimate", int.class, Map.class);
        make.setAccessible(true);
        Map<String, byte[]> served = new HashMap<>();
        served.put(layer("bio1"), (byte[]) make.invoke(null, mean, Map.of()));
        served.put(layer("bio10"), (byte[]) make.invoke(null, warmest, warmestRows));
        served.put(layer("bio12"), (byte[]) make.invoke(null, rain, Map.of()));
        served.put(layer("kg2"), (byte[]) make.invoke(null, koppen, Map.of()));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath().substring(1);
            String range = exchange.getRequestHeaders().getFirst("Range");
            byte[] file = served.get(path);
            if (range == null || file == null && !path.equals("input/dem_geo.sdat")) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            String[] span = range.substring("bytes=".length()).split("-");
            long from = Long.parseLong(span[0]), to = Long.parseLong(span[1]);
            byte[] body;
            if (file != null) body = Arrays.copyOfRange(file, (int) from, (int) Math.min(file.length - 1, to) + 1);
            else {
                var floats = ByteBuffer.allocate((int) (to - from + 1)).order(ByteOrder.LITTLE_ENDIAN);
                while (floats.hasRemaining()) floats.putFloat((float) (HEIGHT * 9.80665));
                body = floats.array();
            }
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + (from + body.length - 1) + "/"
                    + (file != null ? String.valueOf(file.length) : "*"));
            exchange.sendResponseHeaders(206, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }
}

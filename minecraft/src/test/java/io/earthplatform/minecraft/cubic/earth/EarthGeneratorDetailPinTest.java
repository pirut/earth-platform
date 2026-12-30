package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.ImagerySource;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.imageio.ImageIO;
import net.minecraft.SharedConstants;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Verifies package-visible detail pin fields, public activation methods, and {@link EarthGenerator#farFingerprint()}
 * cache isolation on {@link EarthGenerator}.
 */
class EarthGeneratorDetailPinTest {
    private static Registry<Biome> biomes;
    private static TerrariumTileSource tiles;

    @BeforeAll
    static void setup() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> r = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var registries = VanillaRegistries.createLookup();
        registries.lookupOrThrow(Registries.BIOME).listElements().forEach(h -> r.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        try (var in = EarthGeneratorDetailPinTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            Biome glacial = Biome.DIRECT_CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, registries), json).getOrThrow();
            r.register(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")),
                    glacial, RegistrationInfo.BUILT_IN);
        }
        biomes = r.freeze();
        tiles = new TerrariumTileSource(URI.create("http://127.0.0.1:1/tiles/"), null, false, 16, 1, Duration.ofSeconds(1));
    }

    @AfterAll
    static void tearDown() {
        if (tiles != null) tiles.close();
    }

    private static EarthGenerator fresh() {
        EarthGenerator earth = new EarthGenerator(1234L, biomes, EarthSettings.defaults(), tiles, null, null, null);
        earth.customTrees(true);
        return earth;
    }

    /** Glacier, rock and grass of worlds pinned to earlier relief, taken from the generator before relief v3 was added. */
    @Test
    void savedReliefPinsKeepTheirGlaciersAndGround() throws Exception {
        String[] expected = {"33b914e36b211abc", "bd43eb3e9b6be260", "c61c3b9d914ca93c"};
        String[] digests = new String[3];
        for (int pin = 0; pin < 3; pin++) {
            try (var world = new EarthShorelineTest.SyntheticWorld(biomes, 46, 8,
                    (dx, dz) -> 2600 - 0.5 * dx + 0.8 * Math.max(0, Math.abs(dz) - 400),
                    (dx, dz) -> Math.abs(dz) < 400 ? WorldCoverSource.SNOW_AND_ICE : dz < 0 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND)) {
                EarthGenerator earth = world.generator;
                earth.enableAlpineFaces();
                if (pin == 1) earth.enableReliefV1();
                if (pin == 2) earth.enableReliefV2();
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                for (int voxel : new int[]{1, 4, 16}) for (int y = 300; y < 4300; y += 500)
                    for (int dz = -600; dz < 600; dz += 24) for (int dx = -600; dx < 600; dx += 24) {
                        Surface s = earth.surface(world.homeX + dx, world.homeZ + dz, y, EarthGenerator.DRY, dx & 3, voxel, null);
                        digest.update((s.biome().unwrapKey().orElseThrow().location() + " " + s.top() + " " + s.under() + " " + s.trees()).getBytes(StandardCharsets.UTF_8));
                    }
                digests[pin] = java.util.HexFormat.of().formatHex(digest.digest()).substring(0, 16);
            }
        }
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, digests, String.join(" ", digests));
    }

    @Test
    void cityTowerSpansNormalZoomAndBothFarFormats(@TempDir Path save) throws Exception {
        CityFixture.write(save, 8192, 8192, CityFixture.building(165,
                new int[]{30,30, 190,30, 190,190, 30,190}));
        for (int i=-1; i<=0; i++) for (int j=-1; j<=0; j++)
            if (i+j < 0) CityFixture.write(save,8192+i,8192+j,new byte[0]);
        EarthSettings settings = EarthSettings.at(0,0);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, 0, 0,
                (dx,dz) -> 23, (dx,dz) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = new CityEarthGenerator(1234L, biomes, settings, map.tiles,
                    null, null, null, null, null, save, false);
            int x = 64, z = 64, ground = city.surfaceY(x,z);
            // March through 400 km of unsaved map tiles. Aiming cannot demand any of them.
            for (int distance = 0; distance <= 400_000; distance += 100)
                assertEquals(CityEarthGenerator.UNKNOWN_Y, city.zoomRayTopY(x-distance, z));
            var requests = new java.util.ArrayDeque<Runnable>();
            for (int tick=0; tick<3; tick++)
                assertThrowsExactly(MissingTerrainException.class, () -> city.landingIfReady(x,z,requests::add));
            assertEquals(1, requests.size());
            requests.remove().run();
            assertFalse(city.landingIfReady(x,z,requests::add));
            assertTrue(requests.isEmpty());
            int top = city.skyTopY(x,z);
            assertTrue(top >= ground + 163 && top <= ground + 165);
            assertFalse(city.allowsLanding(x,z));
            assertEquals(top, city.landingY(x,z));
            assertEquals(top, city.zoomRayTopY(x,z));
            assertTrue(city.allowsLanding(8,8));
            assertEquals(city.surfaceY(8,8), city.landingY(8,8));
            assertEquals(top, city.skyTopsColumn(4,4)[0]);
            assertTrue(city.highestSurface(4,4) >= top);
            assertFalse(city.isPureSky(4,top >> 4,4));
            assertTrue(city.isPureSky(4,(top >> 4)+2,4));
            for (int cy : new int[]{top >> 4, ground >> 4, (ground+75) >> 4}) {
                var zoom = city.generateZoom(4,cy,4);
                var near = city.generate(4,cy,4);
                for (int i=0; i<4096; i++)
                    assertEquals(zoom.getBlockState(i&15,i>>8,(i>>4)&15), near.getBlockState(i&15,i>>8,(i>>4)&15));
                if (cy == top >> 4) assertFalse(near.getBlockState(0,top&15,0).isAir());
            }
            var hanging = new net.minecraft.nbt.CompoundTag();
            hanging.putInt("TileX", x);
            hanging.putInt("TileY", top);
            hanging.putInt("TileZ", z);
            var neighbour = hanging.copy();
            neighbour.putInt("TileX", x-1);
            var entities = new java.util.ArrayList<>(java.util.List.of(hanging, neighbour));
            city.generate(4, top >> 4, 4, new java.util.ArrayList<>(), entities);
            assertEquals(java.util.List.of(neighbour), entities);

            for (int level=0; level<=3; level++) {
                FarColumn dense = new FarColumn(), compact = new FarColumn();
                int c = 4 >> level;
                city.farColumnCompact(level,c,c,compact);
                city.farColumn(level,c,c,dense);
                assertEquals(dense.bottom, compact.bottom);
                assertEquals(dense.sections.size(), compact.sections.size());
                assertTrue(compact.packet == null, "do not transmit stale terrain-only runs");
                assertTrue(java.util.Arrays.equals(dense.drops,compact.drops));
                int local = (64 >> level) & 15;
                int row = (top >> level) - 16*dense.bottom;
                assertFalse(dense.sections.get(row>>4).getBlockState(local,row&15,local).isAir());
                for (int i=0; i<dense.sections.size(); i++) {
                    var a = dense.sections.get(i);
                    var b = compact.sections.get(i);
                    for (int k=0; k<4096; k++) {
                        int u = k&15, v = (k>>4)&15, y = k>>8;
                        assertEquals(a == null ? Blocks.AIR.defaultBlockState() : a.getBlockState(u,y,v),
                                b == null ? Blocks.AIR.defaultBlockState() : b.getBlockState(u,y,v));
                    }
                }
            }
            // Far previews and coarse levels never need a vector tile, even far from the saved test tile.
            city.farColumnCompact(4, -3, -3, new FarColumn());
            assertThrowsExactly(MissingTerrainException.class, () -> city.skyTopY(-2540,-2540));
        }
    }

    @Test
    void packageVisibleFieldsDefaultFalseAndActivateIndependently() {
        EarthGenerator earth = fresh();
        assertFalse(earth.reliefV1);
        assertFalse(earth.shoreV1);
        assertFalse(earth.forestV1);
        assertEquals("", earth.farFingerprint(), "absent pins preserve Build 98 farFingerprint");

        earth.enableReliefV1();
        assertTrue(earth.reliefV1);
        assertTrue(earth.reliefV1());
        assertFalse(earth.shoreV1);
        assertFalse(earth.forestV1);
        assertEquals("relief=v1", earth.farFingerprint());

        earth.enableShoreV1();
        assertTrue(earth.shoreV1);
        assertTrue(earth.shoreV1());
        assertEquals("relief=v1,shore=v1", earth.farFingerprint());

        earth.enableForestV1();
        assertTrue(earth.forestV1);
        assertTrue(earth.forestV1());
        assertEquals("relief=v1,shore=v1,forest=v1", earth.farFingerprint());

        earth.customTrees(false);
        assertEquals("vanillaTrees,relief=v1,shore=v1,forest=v1", earth.farFingerprint());

        earth.enableForestV2();
        assertTrue(earth.forestV1() && earth.forestV2(), "v2 keeps v1's rules");
        assertEquals("vanillaTrees,relief=v1,shore=v1,forest=v2", earth.farFingerprint());
        earth.enableForestV1();
        assertFalse(earth.forestV2(), "choosing v1 leaves v2");
        assertEquals("vanillaTrees,relief=v1,shore=v1,forest=v1", earth.farFingerprint());
    }

    @Test
    void forestFarCanopyKeepsRawReadingsWithoutTerrainClimateOrEdgeFetches() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (var terrain = new TerrariumTileSource(base.resolve("tiles/"), null, true, 16, 1, Duration.ofSeconds(1));
             var cover = new WorldCoverSource(base.resolve("cover/"), null, true, 16, 1, Duration.ofSeconds(1));
             var climate = new ClimateSource(base.resolve("climate/"), null, true, 16, 1, Duration.ofSeconds(1))) {
            EarthGenerator earth = new EarthGenerator(1234L, biomes, EarthSettings.defaults(), terrain, cover, climate, null);
            earth.enableForestV1();
            EarthGenerator off = new EarthGenerator(1234L, biomes, EarthSettings.defaults(), terrain, cover, climate, null);
            int unknownGround = earth.surfaceYIfKnown(0, 0);
            for (double height : new double[]{-1.0, 0.0, 0.6, 22.4, 37.6}) {
                earth.setStandOverride(height);
                off.setStandOverride(height);
                for (int voxel : new int[]{1, 2, 4, 8}) {
                    assertEquals((int) Math.round(height), earth.farCanopy(0, 0, voxel),
                            "far canopy keeps the raw reading at voxel " + voxel);
                    assertEquals(off.farCanopy(0, 0, voxel), earth.farCanopy(0, 0, voxel),
                            "the forest pin leaves far canopy unchanged at voxel " + voxel);
                }
                assertEquals(-1, earth.farCanopy(0, 0, 16));
                assertEquals(-1, earth.farCanopy(0, 0, 64));
            }
            earth.previewing(5);
            try {
                assertEquals(-1, earth.farCanopy(0, 0, 8));
            } finally {
                earth.previewing(0);
            }
            assertEquals(unknownGround, earth.surfaceYIfKnown(0, 0), "far canopy must not resolve surfaceY");
            assertEquals(0, requests.get(), "far canopy must not fetch terrain, climate or forest edges");

            earth.setStandOverride(22.4);
            assertThrowsExactly(MissingTerrainException.class, () -> earth.canopy(0, 0),
                    "near canopy still samples the terrain to modulate a living stand");
            assertTrue(requests.get() > 0, "near canopy reached the terrain server");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void imageryHasTheLastWordOverReliefRock() throws Exception {
        // A warm brown-pink, as granite looks in the mosaic: relief alone never lays anything that colour.
        BufferedImage colour = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        Graphics2D paint = colour.createGraphics();
        paint.setColor(new Color(158, 104, 72));
        paint.fillRect(0, 0, 256, 256);
        paint.dispose();
        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        ImageIO.write(colour, "jpg", jpg);
        byte[] tile = jpg.toByteArray();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, tile.length);
            try (var out = exchange.getResponseBody()) { out.write(tile); }
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (var imagery = new ImagerySource(base, null, true, 64, 4, Duration.ofSeconds(5));
             var world = new EarthShorelineTest.SyntheticWorld(biomes, 40, -105,
                     (dx, dz) -> 500 + 1.2 * Math.max(-300, Math.min(600, dx)), (dx, dz) -> WorldCoverSource.GRASSLAND)) {
            EarthGenerator earth = world.generator;
            earth.enableReliefV1();
            ImageryGround ground = new ImageryGround(imagery,
                    new MercatorGrid(EarthSettings.at(40, -105).metresPerBlock()), 1234L);
            int[] at = new int[2];
            int bare = 0;
            for (int dx = -96; dx <= 96; dx += 32) for (int dz = -96; dz <= 96; dz += 32) {
                int x = world.homeX + dx, z = world.homeZ + dz;
                world.ground(dx, dz, at);
                Surface relief = earth.surface(x, z, at[0], at[1], 0, 1, null);
                if (!relief.top().is(Blocks.STONE) && !relief.top().is(Blocks.ANDESITE)) continue;
                bare++;
                Surface seen = earth.surface(x, z, at[0], at[1], 0, 1, ground);
                assertFalse(seen.top().is(Blocks.STONE) || seen.top().is(Blocks.ANDESITE),
                        "imagery recolours the rock relief bared");
            }
            assertTrue(bare > 0, "the steep flank bares rock");
        } finally {
            server.stop(0);
        }
    }
}

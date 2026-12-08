package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import javax.imageio.ImageIO;
import net.minecraft.SharedConstants;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The custom trees setting off gives vanilla trees only: no regional shapes (see {@code RegionalTreesTest}), no giant
 * sequoias, redwoods or firs, no leaf caps, and far columns kept on disk are made again rather than shown with the
 * trees they were made with.
 */
class VanillaTreesToggleTest {
    /** Giant Forest, Sequoia National Park: inside the sequoia belt that worlds made before the canopy map use. */
    private static final double[] GIANT_FOREST = {36.565, -118.773};
    private static Registry<Biome> biomes;
    private static HttpServer server;
    private static TerrariumTileSource tiles;
    private static WorldCoverSource cover;
    private static EarthGenerator on, off;

    @BeforeAll static void setup() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> r = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var registries = VanillaRegistries.createLookup();
        registries.lookupOrThrow(Registries.BIOME).listElements().forEach(h -> r.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        try (var in = VanillaTreesToggleTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in));
            Biome glacial = Biome.DIRECT_CODEC.parse(net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, registries), json).getOrThrow();
            r.register(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")), glacial, RegistrationInfo.BUILT_IN);
        }
        biomes = r.freeze();
        BufferedImage flat = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) flat.setRGB(x, y, 128 << 16);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(flat, "png", png);
        byte[] bytes = png.toByteArray();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tiles/", ex -> {
            ex.sendResponseHeaders(200, bytes.length);
            try (var out = ex.getResponseBody()) { out.write(bytes); }
        });
        server.createContext("/cover/", ex -> { ex.sendResponseHeaders(404, -1); ex.close(); });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        tiles = new TerrariumTileSource(base.resolve("/tiles/"), null, true, 16, 2, Duration.ofSeconds(5));
        cover = new WorldCoverSource(base.resolve("/cover/"), null, true, 16, 2, Duration.ofSeconds(5));
        on = new EarthGenerator(1234L, biomes, EarthSettings.at(GIANT_FOREST[0], GIANT_FOREST[1]), tiles, cover, null, null);
        off = new EarthGenerator(1234L, biomes, EarthSettings.at(GIANT_FOREST[0], GIANT_FOREST[1]), tiles, cover, null, null);
        on.customTrees(true);
        off.customTrees(false);
    }

    @AfterAll static void tearDown() {
        if (cover != null) cover.close();
        if (tiles != null) tiles.close();
        if (server != null) server.stop(0);
    }

    @Test void giantsGrowOnlyWithCustomTrees() {
        double[] block = on.grid().toBlock(GIANT_FOREST[0], GIANT_FOREST[1]);
        int x = (int) Math.floor(block[0]), z = (int) Math.floor(block[1]);
        assertTrue(on.giants(x, z), "custom trees keep the sequoia belt's giants");
        assertFalse(off.giants(x, z), "vanilla trees: no giants");
        assertFalse(off.farGiants(x, z, 4), "vanilla trees: no giants in far terrain either");
    }

    @Test void vanillaTreesHaveNoLeafCaps() {
        assertFalse(off.cappedCrowns());
    }

    @Test void farColumnsKeptOnDiskFollowTheChoice() {
        assertEquals("", on.farFingerprint(), "custom trees keep the far store's stamp as it always was");
        assertEquals("vanillaTrees", off.farFingerprint());
    }
}

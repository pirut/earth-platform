package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Real fields drawn as fields (#343): one crop a field, near and far, and nothing changed outside them. */
class FieldRulesTest {
    private static final MercatorGrid GRID = new MercatorGrid(1);
    private static Holder<Biome> plains;
    private static net.minecraft.core.Registry<Biome> biomes;

    @BeforeAll static void boot() throws java.io.IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var lookup = VanillaRegistries.createLookup();
        lookup.lookupOrThrow(Registries.BIOME).listElements()
                .forEach(holder -> registry.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        try (var in = FieldRulesTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            Biome lake = Biome.DIRECT_CODEC.parse(net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, lookup), json).getOrThrow();
            registry.register(net.minecraft.resources.ResourceKey.create(Registries.BIOME,
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")), lake, RegistrationInfo.BUILT_IN);
        }
        biomes = registry;
        plains = registry.getHolderOrThrow(Biomes.PLAINS);
    }

    /** Every point in the one field of this name, so many metres from its edge. */
    private static FieldRules everywhere(String name, long id, double edge) {
        return new FieldRules((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id, name, edge), true, GRID);
    }

    private static final String NORMANDY = "30UYV_0_0-35518";

    /** A number whose field grows this crop in Normandy's mix, with no hedge. */
    private static long id(FieldRules.Crop crop) {
        // The high bits choose hedge or none: 99 in a hundred is past every region's share.
        for (long made = 99L << 17; made < (99L << 17) + 1000; made++) if (FieldRules.Region.BOCAGE.crop(made) == crop) return made;
        throw new AssertionError("No field number grows " + crop);
    }

    private static Surface plot(FieldRules rules, int voxel) {
        return rules.plot(100, 200, 11, 700, 0, voxel, plains);
    }

    @Test void aFieldsNameSaysRoughlyWhereItIs() {
        double[] caen = FieldRules.square(NORMANDY);
        assertEquals(49.0, caen[0], 0.6);
        assertEquals(0.4, caen[1], 0.8);
        assertEquals(FieldRules.Region.BOCAGE, FieldRules.region(NORMANDY));
        // Ames, Iowa, and Ludhiana, Punjab.
        assertEquals(FieldRules.Region.NORTH_AMERICA, FieldRules.region("15TVG_0_0-1"));
        assertEquals(FieldRules.Region.SOUTH_ASIA, FieldRules.region("43RDQ_0_0-1"));
        // South of the equator northings count from 10,000 km: Buenos Aires province.
        double[] pampas = FieldRules.square("21HUB_0_0-1");
        assertEquals(-34.5, pampas[0], 1.5);
        assertEquals(-58.5, pampas[1], 1.5);
        assertNull(FieldRules.square("not a tile"));
        assertEquals(FieldRules.Region.ELSEWHERE, FieldRules.region("field 7"));
    }

    @Test void eachCropHasItsGroundUpCloseAndItsColourFarOff() {
        for (FieldRules.Crop crop : FieldRules.Crop.values()) {
            FieldRules rules = everywhere(NORMANDY, id(crop), 40);
            Surface near = plot(rules, 1);
            boolean tilled = crop == FieldRules.Crop.WHEAT || crop == FieldRules.Crop.CARROTS || crop == FieldRules.Crop.POTATOES
                    || crop == FieldRules.Crop.BEETROOT;
            assertEquals(tilled ? Blocks.FARMLAND : Blocks.GRASS_BLOCK, near.top().getBlock(), crop.name());
            assertEquals(0, near.trees(), "no crop under trees");
            // Ground that is no farmland is never looked up again, so no far column outside a field reads any.
            Surface grass = new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 0, 0, 0, 0, 0, false);
            assertEquals(grass, new FieldRules((south, west, north, east) -> { throw new AssertionError("read"); }, true, GRID)
                    .far(grass, 100, 200, 1));
            for (int level = 0; level <= FieldRules.LAST_FIELD_LEVEL; level++) {
                Surface far = rules.far(plot(rules, 1 << level), 100, 200, level);
                Block colour = far.top().getBlock();
                assertEquals(crop == FieldRules.Crop.WHEAT ? Blocks.HAY_BLOCK : tilled ? Blocks.MOSS_BLOCK : Blocks.GRASS_BLOCK,
                        colour, crop + " at level " + level);
            }
        }
    }

    @Test void veryFarGroundIsAGreenAndGoldMixReadFromNoData() {
        AtomicInteger asked = new AtomicInteger();
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            asked.incrementAndGet();
            throw new AssertionError("read");
        }, true, GRID);
        int gold = 0, green = 0;
        for (int i = 0; i < 400; i++) {
            Surface far = rules.plot(i * 64, i * 192, 11, 700, 0, 32, plains);
            BlockState top = rules.far(far, i * 64, i * 192, 5).top();
            if (top.is(Blocks.HAY_BLOCK)) gold++;
            else if (top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.MOSS_BLOCK)) green++;
        }
        assertEquals(400, gold + green, "never a brown country from afar");
        assertTrue(gold > 40 && green > 150, gold + " gold, " + green + " green");
        assertEquals(0, asked.get());
    }

    @Test void outsideFieldsInRiceCountryInTheColdAndOnSlopesTheGroundIsAsItWas() {
        FieldRules none = new FieldRules((south, west, north, east) -> (lat, lon) -> FieldShapes.Hit.NONE, true, GRID);
        assertNull(plot(none, 1));
        FieldRules all = everywhere(NORMANDY, id(FieldRules.Crop.WHEAT), 40);
        assertNotNull(plot(all, 1));
        assertNull(all.plot(100, 200, 25, 2000, 0, 1, plains), "rice country");
        assertNull(all.plot(100, 200, -5, 500, 0, 1, plains), "snow");
        assertNull(all.plot(100, 200, 11, 700, FieldRules.STEEPEST + 1, 1, plains), "slope");
    }

    @Test void aFieldHasOneCropFromAnyThreadInAnyOrderAcrossItsSquares() throws Exception {
        FieldRules rules = new FieldRules((south, west, north, east) -> (lat, lon) -> {
            assertTrue(lat >= south && lat <= north && lon >= west && lon <= east, "asked outside its square");
            return new FieldShapes.Hit(id(FieldRules.Crop.POTATOES), NORMANDY, 40);
        }, true, GRID);
        Surface first = plot(rules, 1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var answers = java.util.stream.IntStream.range(0, 400)
                    .mapToObj(i -> pool.submit(() -> rules.plot((i * 7919 % 400 - 200) * 613, (i % 20 - 10) * 9001, 11, 700, 0, 1, plains)))
                    .toList();
            for (var answer : answers) assertEquals(first, answer.get());
        }
    }

    @Test void plantsStandFullGrownOnTheirOwnGroundOnly() {
        for (FieldRules.Crop crop : new FieldRules.Crop[] {FieldRules.Crop.WHEAT, FieldRules.Crop.CARROTS,
                FieldRules.Crop.POTATOES, FieldRules.Crop.BEETROOT}) {
            LevelChunkSection section = section();
            for (int i = 0; i < 256; i++) section.setBlockState(i & 15, 4, i >> 4,
                    (i < 128 ? Blocks.FARMLAND : Blocks.GRAVEL).defaultBlockState(), false);
            everywhere(NORMANDY, id(crop), 40).plant(section, 0, 0, 0, (x, z) -> 4, i -> (i & 15) != 3);
            for (int i = 0; i < 256; i++) {
                BlockState above = section.getBlockState(i & 15, 5, i >> 4);
                if (i < 128 && (i & 15) != 3) {
                    CropBlock block = (CropBlock) above.getBlock();
                    assertTrue(block.isMaxAge(above), crop.name());
                    assertFalse(above.isRandomlyTicking(), "a grown crop never ticks");
                } else assertTrue(above.isAir(), crop + " on gravel or in a closed column");
            }
        }
    }

    @Test void aHedgeRunsAlongTheEdgeAndReachesIntoTheCubeAbove() {
        // High bits of nought are inside every region's share of hedged fields.
        long hedged = 0;
        while (FieldRules.Region.BOCAGE.crop(hedged) != FieldRules.Crop.WHEAT) hedged++;
        assertEquals(FieldRules.Bound.HEDGE, FieldRules.Region.BOCAGE.bound(hedged));
        FieldRules rules = everywhere(NORMANDY, hedged, 0.3);
        assertEquals(Blocks.GRASS_BLOCK, plot(rules, 1).top().getBlock());
        assertTrue(plot(rules, 2).top().is(Blocks.OAK_LEAVES), "far off the hedge is its leaves");
        LevelChunkSection low = section(), high = section();
        for (int i = 0; i < 256; i++) low.setBlockState(i & 15, 14, i >> 4, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        rules.plant(low, 0, 0, 0, (x, z) -> 14, i -> true);
        rules.plant(high, 0, 1, 0, (x, z) -> 14, i -> true);
        int upper = 0;
        for (int i = 0; i < 256; i++) {
            assertTrue(low.getBlockState(i & 15, 15, i >> 4).is(Blocks.OAK_LEAVES));
            if (high.getBlockState(i & 15, 0, i >> 4).is(Blocks.OAK_LEAVES)) upper++;
        }
        assertTrue(upper > 20 && upper < 200, "a hedge two high in places: " + upper);
    }

    @Test void whereTheFieldDataCannotBeHadNothingIsMadeUntilItCan() {
        AtomicInteger asked = new AtomicInteger();
        FieldRules.Areas down = (south, west, north, east) -> {
            if (asked.incrementAndGet() == 1) throw new MissingTerrainException("field host is down");
            return (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.WHEAT), NORMANDY, 40);
        };
        FieldRules online = new FieldRules(down, true, GRID);
        assertThrows(MissingTerrainException.class, () -> plot(online, 1));
        assertEquals(Blocks.FARMLAND, plot(online, 1).top().getBlock(), "asked again");
        asked.set(0);
        FieldRules offline = new FieldRules(down, false, GRID);
        assertNull(plot(offline, 1), "offline, fields never downloaded stay green");
        assertNull(plot(offline, 1));
        assertEquals(1, asked.get());
    }

    /** A world with fields makes every surface a green world makes, except where the data has a field. */
    @Test void onlyFieldsOnCroplandChange() {
        EarthGenerator green = generator(), fields = generator(), empty = generator();
        green.enableGreenFarmland();
        fields.enableGreenFarmland();
        empty.enableGreenFarmland();
        fields.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.WHEAT), NORMANDY, 40), true);
        empty.enableFields((south, west, north, east) -> (lat, lon) -> FieldShapes.Hit.NONE, true);
        assertFalse(green.fields());
        assertEquals("farmland=" + EarthGenerator.FARMLAND_FIELDS, fields.farFingerprint());
        assertFalse(green.farFingerprint().contains("farmland"));
        assertFalse(green.credits().contains("Fields of The World"));
        assertTrue(fields.credits().contains(FieldShapes.ATTRIBUTION));
        int[] codes = {10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 100};
        int changed = 0;
        for (ClimateZone zone : ClimateZone.values()) for (int code : codes) for (int i = 0; i < 20; i++) {
            int x = i * 977 - 15000, z = i * 1301 + 4000, y = green.seaLevel() + 40 + i * 3;
            var local = new EarthGenerator.Local(zone, 14.0, 22.0, 650, io.earthplatform.geography.globe.ClimateSource.ET);
            Surface was = green.covered(code, x, z, y, local, 0.1, i * 7 % 100, 0, 1);
            assertEquals(was, empty.covered(code, x, z, y, local, 0.1, i * 7 % 100, 0, 1), "no field, no change");
            Surface now = fields.covered(code, x, z, y, local, 0.1, i * 7 % 100, 0, 1);
            if (code != 40) assertEquals(was, now, "only cropland has crops: " + code);
            else if (!java.util.Objects.equals(was, now)) {
                assertEquals(Blocks.FARMLAND, now.top().getBlock());
                changed++;
            }
        }
        assertTrue(changed > 50, "the sweep must reach fields: " + changed);
    }

    private static com.sun.net.httpserver.HttpServer server;
    private static io.earthplatform.geography.globe.TerrariumTileSource tiles;
    private static io.earthplatform.geography.globe.WorldCoverSource cover;

    /** Flat ground at the sea's level and no land cover, from a server on this machine. */
    @BeforeAll static void serve() throws java.io.IOException {
        var flat = new java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) flat.setRGB(x, y, 128 << 16);
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(flat, "png", png);
        byte[] bytes = png.toByteArray();
        server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tiles/", exchange -> {
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.createContext("/cover/", exchange -> { exchange.sendResponseHeaders(404, -1); exchange.close(); });
        server.start();
        var base = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        tiles = new io.earthplatform.geography.globe.TerrariumTileSource(base.resolve("/tiles/"), null, true, 16, 2, java.time.Duration.ofSeconds(5));
        cover = new io.earthplatform.geography.globe.WorldCoverSource(base.resolve("/cover/"), null, true, 16, 2, java.time.Duration.ofSeconds(5));
    }

    @AfterAll static void stop() {
        if (cover != null) cover.close();
        if (tiles != null) tiles.close();
        if (server != null) server.stop(0);
    }

    private static EarthGenerator generator() {
        return new EarthGenerator(1234L, biomes, EarthSettings.at(0, 0), tiles, cover, null, null);
    }

    private static LevelChunkSection section() {
        PalettedContainer<BlockState> states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(),
                PalettedContainer.Strategy.SECTION_STATES);
        PalettedContainerRO<Holder<Biome>> biome = new PalettedContainer<>(biomes.asHolderIdMap(), plains,
                PalettedContainer.Strategy.SECTION_BIOMES);
        return new LevelChunkSection(states, biome);
    }
}

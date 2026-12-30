package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.TerrariumTileSource;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A bench run with data missing fails and says so. Both tests run offline, so neither needs the network. */
class BenchFailureTest {
    @TempDir Path cache;
    private static Map<TagKey<Block>, List<Holder<Block>>> tags, held;
    private static Object tagMap;

    /** The visit binds vanilla's tags on the shared block registry; other tests get it back as it was. */
    @BeforeAll static void keepTags() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        tags = BuiltInRegistries.BLOCK.getTags().collect(Collectors.toMap(p -> p.getFirst(), p -> p.getSecond().stream().toList()));
        held = TestTags.held(BuiltInRegistries.BLOCK);
        tagMap = tagMapField().get(BuiltInRegistries.BLOCK);
    }

    /** Binding gives the old tags their blocks back but keeps the new ones as empty sets, so the map goes back too. */
    @AfterAll static void restoreTags() throws Exception {
        TestTags.restore(BuiltInRegistries.BLOCK, held);
        tagMapField().set(BuiltInRegistries.BLOCK, tagMap);
        assertEquals(tags.keySet(), BuiltInRegistries.BLOCK.getTagNames().collect(Collectors.toSet()));
    }

    private static java.lang.reflect.Field tagMapField() throws NoSuchFieldException {
        var field = MappedRegistry.class.getDeclaredField("tags");
        field.setAccessible(true);
        return field;
    }

    /** The tile is there and the one beside it is not: the tile comes out mended without it, and the run must fail. */
    @Test
    void aMissingSeamNeighbourFailsTheRun() throws Exception {
        float[] metres = new float[256 * 256];
        java.util.Arrays.fill(metres, 100f);
        // A few zeros at the west edge, too few to be sea unless they go on into the next tile.
        for (int y = 100; y < 103; y++) for (int x = 0; x < 3; x++) metres[y * 256 + x] = 0f;
        Path file = cache.resolve("12/2000/1500.png");
        Files.createDirectories(file.getParent());
        Files.write(file, TerrariumTileSource.encode(metres));
        try (BenchSources sources = new BenchSources(true);
             TerrariumTileSource tiles = new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), cache, false, 4, 1, Duration.ofSeconds(5))) {
            assertEquals(100f, tiles.tile(12, 2000, 1500)[0]);
            var failure = assertThrows(IllegalStateException.class, () -> sources.check(tiles));
            assertTrue(failure.getMessage().contains("neighbourFailures="), failure.getMessage());
        }
    }

    @Test
    void aVisitWithMissingDataFailsWithAClearMessage() {
        var failure = assertThrows(IllegalStateException.class, () -> new FirstVisitBench().run(Map.of(
                "EARTH_VISIT", cache.toString(), "EARTH_VISIT_OFFLINE", "1", "EARTH_VISIT_SECONDS", "60")));
        assertTrue(failure.getMessage().startsWith("Data was missing or failed to download"), failure.getMessage());
        assertTrue(failure.getMessage().contains("--warm"), failure.getMessage());
        assertTrue(failure.getMessage().contains("not cached"), failure.getMessage());
    }

    /** The generators often carry on without a tile; the run must fail all the same. */
    @Test
    void aMissingTileTheCallerSwallowedStillFailsTheRun() throws Exception {
        try (BenchSources sources = new BenchSources(true);
             TerrariumTileSource tiles = new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), cache, false, 4, 1, Duration.ofSeconds(1))) {
            assertThrows(RuntimeException.class, () -> tiles.tile(8, 40, 90));
            var failure = assertThrows(IllegalStateException.class, () -> sources.check(tiles));
            assertTrue(failure.getMessage().contains("failures=1"), failure.getMessage());
        }
    }
}

package io.earthplatform.minecraft.cubic.gen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What is made without data ({@link SurfaceGenerator#lackedSince}) is made again once the data is had. */
class LackedDataTest {
    private static Object tagMap;
    private static Map<TagKey<Block>, List<Holder<Block>>> tags;

    /** Unit tests load no data packs, and without the dirt tag no tree can root; put back after. */
    @BeforeAll static void boot() throws Exception {
        SurfacePacketFixtures.biomes();
        var blocks = BuiltInRegistries.BLOCK;
        tags = blocks.getTags().collect(Collectors.toMap(p -> p.getFirst(), p -> p.getSecond().stream().toList()));
        tagMap = tagMapField().get(blocks);
        var bound = new HashMap<>(tags);
        bound.put(BlockTags.DIRT, List.of(blocks.wrapAsHolder(Blocks.DIRT), blocks.wrapAsHolder(Blocks.GRASS_BLOCK)));
        blocks.bindTags(bound);
    }

    @AfterAll static void restoreTags() throws Exception {
        BuiltInRegistries.BLOCK.bindTags(tags);
        tagMapField().set(BuiltInRegistries.BLOCK, tagMap);
    }

    private static Field tagMapField() throws NoSuchFieldException {
        Field field = MappedRegistry.class.getDeclaredField("tags");
        field.setAccessible(true);
        return field;
    }

    /** Level ground whose giants grow only once their data is here. */
    private static final class Grove extends SurfaceGenerator {
        boolean here;

        private long lacks;

        Grove() { super(41, SurfacePacketFixtures.biomes(), RandomSource.create(41)); }

        private boolean read() {
            if (!here) lacks++;
            return here;
        }

        @Override protected long lackMark() { return lacks; }

        @Override protected java.util.function.BooleanSupplier lackedSince(long mark) {
            return lacks == mark ? null : () -> {
                lacks++;
                return !here;
            };
        }

        @Override protected void ground(int x, int z, int[] out) {
            out[0] = 64;
            out[1] = DRY;
        }
        @Override protected Surface surface(int x, int z, int y, int water, int slope) {
            var biome = holder(SurfacePacketFixtures.biomes(), Biomes.PLAINS);
            return new Surface(biome, GRASS, DIRT, read() ? 1 : 0, 0, 0, 0, 0, false, Tree.SEQUOIA);
        }
        @Override public String id() { return "lacked-data-test"; }
        @Override public int seaLevel() { return 0; }
        @Override protected int shoreLevel() { return 0; }
        @Override protected boolean emeralds(int maxGround) { return false; }
        @Override protected boolean giants(int x, int z) { return read(); }
    }

    private static final int REACH = 4, LOW = 4, HIGH = 12;

    @Test void aGiantsCrownIsWholeOverAChunkAskedWithoutItsData() {
        Grove old = new Grove(), fresh = new Grove();
        fresh.here = true;
        // Every chunk, its ceilings and its neighbours' tree lists, asked while the data is away.
        cubes(old);
        old.here = true;
        int high = 0;
        for (int cz = -REACH; cz <= REACH; cz++) for (int cx = -REACH; cx <= REACH; cx++) for (int cy = LOW; cy <= HIGH; cy++) {
            assertEquals(fresh.isPureSky(cx, cy, cz), old.isPureSky(cx, cy, cz), "sky at " + cx + " " + cy + " " + cz);
            LevelChunkSection want = fresh.generate(cx, cy, cz), made = old.generate(cx, cy, cz);
            for (int i = 0; i < 4096; i++) {
                var block = want.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                assertEquals(block, made.getBlockState(i & 15, i >> 8, i >> 4 & 15), "at " + cx + " " + cy + " " + cz);
                if ((cy << 4) + (i >> 8) > 96 && !block.isAir()) high++;
            }
        }
        assertTrue(high > 500, "giants' crowns stand here: " + high);
    }

    private static void cubes(Grove grove) {
        for (int cz = -REACH; cz <= REACH; cz++) for (int cx = -REACH; cx <= REACH; cx++) for (int cy = LOW; cy <= HIGH; cy++) {
            grove.isPureSky(cx, cy, cz);
            grove.generate(cx, cy, cz);
        }
    }
}

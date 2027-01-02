package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.minecraft.cubic.TestTags;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A generator with fields between its columns: its trees and far ground, whatever is asked first. */
class FieldTreesTest {
    private static final int CROPLAND = 40, GRASSLAND = 30, CHUNKS = 12;
    /** Metres along a side of the fields laid out for a test. */
    private static final double SIDE = 24;

    private static Map<TagKey<Block>, List<Holder<Block>>> previousTags;

    @BeforeAll static void boot() throws Exception {
        EarthShorelineTest.bootRegistries();
        // Unit tests load no data packs, and without the dirt tag no tree can root.
        var blocks = BuiltInRegistries.BLOCK;
        previousTags = TestTags.held(blocks);
        var tags = new HashMap<>(previousTags);
        tags.put(BlockTags.DIRT, Stream.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.PODZOL, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT,
                Blocks.MOSS_BLOCK).map(blocks::wrapAsHolder).toList());
        blocks.bindTags(tags);
    }

    @AfterAll static void restoreTags() {
        if (previousTags != null) TestTags.restore(BuiltInRegistries.BLOCK, previousTags);
    }

    private static long number(long i, long j) {
        long hash = (i * 0x9E3779B97F4A7C15L + j) * 0xBF58476D1CE4E5B9L;
        return hash ^ hash >>> 31;
    }

    /** Square fields that meet, all over: every point is in one, and its nearest edge is shared with a neighbour. */
    private static FieldRules.Lookup fields(String name, double latitude0, double longitude0) {
        return new FieldRules.Lookup() {
            @Override public FieldShapes.Hit at(double latitude, double longitude) {
                FieldShapes.Border border = border(latitude, longitude, FieldShapes.REACH);
                return new FieldShapes.Hit(border.id(), name, -border.metres(), false);
            }

            @Override public FieldShapes.Border border(double latitude, double longitude, double reach) {
                double east = (longitude - longitude0) * 111_320 * Math.cos(Math.toRadians(latitude0)) / SIDE;
                double north = (latitude - latitude0) * 111_320 / SIDE;
                long i = (long) Math.floor(east), j = (long) Math.floor(north);
                double x = east - i, y = north - j, dx = Math.min(x, 1 - x), dy = Math.min(y, 1 - y);
                long other = dx <= dy ? number(i + (x < 0.5 ? -1 : 1), j) : number(i, j + (y < 0.5 ? -1 : 1));
                double metres = Math.min(dx, dy) * SIDE;
                return new FieldShapes.Border(number(i, j), name, -metres, other, name, metres, dy < dx);
            }
        };
    }

    private static EarthShorelineTest.SyntheticWorld world(double latitude, double longitude, int cover, double rise, String name)
            throws Exception {
        var map = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude,
                (dx, dz) -> 40 + dx * rise, (dx, dz) -> cover);
        map.generator.enableFields((south, west, north, east) -> fields(name, latitude, longitude), true);
        return map;
    }

    private static List<String> trees(SurfaceGenerator generator, int cx, int cz) throws Exception {
        var vegetation = SurfaceGenerator.class.getDeclaredField("vegetation");
        vegetation.setAccessible(true);
        var trees = vegetation.getType().getDeclaredField("trees");
        trees.setAccessible(true);
        Object planter = trees.get(vegetation.get(generator));
        Method chunk = planter.getClass().getDeclaredMethod("chunk", int.class, int.class);
        chunk.setAccessible(true);
        List<String> found = new ArrayList<>();
        for (Object tree : (Object[]) chunk.invoke(planter, cx, cz)) {
            var at = new StringBuilder();
            for (String part : new String[] {"x", "y", "z", "turn"}) {
                var field = tree.getClass().getDeclaredField(part);
                field.setAccessible(true);
                at.append(field.get(tree)).append(' ');
            }
            found.add(at.toString());
        }
        return found;
    }

    /** A chunk's trees are the same whether its column of ground was made before they were asked for or not. */
    private void sameTreesColdAndWarm(double latitude, double longitude, int cover, String name) throws Exception {
        List<List<String>> cold = new ArrayList<>(), warm = new ArrayList<>();
        int planted = 0;
        for (boolean ground : new boolean[] {false, true}) {
            try (var map = world(latitude, longitude, cover, 0, name)) {
                Method column = SurfaceGenerator.class.getDeclaredMethod("column", int.class, int.class);
                column.setAccessible(true);
                for (int j = 0; j < CHUNKS; j++) for (int i = 0; i < CHUNKS; i++) {
                    int cx = (map.homeX >> 4) + i, cz = (map.homeZ >> 4) + j;
                    if (ground) column.invoke(map.generator, cx, cz);
                    List<String> found = trees(map.generator, cx, cz);
                    (ground ? warm : cold).add(found);
                    if (ground) planted += found.size();
                }
            }
        }
        assertTrue(planted > 0, "trees to compare");
        assertEquals(warm, cold);
    }

    @Test void theSheltersBeltsOfKansasAreTheSameInAnyOrder() throws Exception {
        sameTreesColdAndWarm(38.5, -98.5, CROPLAND, "14SNH_0_0-1");
    }

    @Test void aLowCountriesPasturesRowsAreTheSameInAnyOrder() throws Exception {
        sameTreesColdAndWarm(52.0, 5.0, GRASSLAND, "31UFT_0_0-1");
    }

    @Test void thePoValleysRowsAreTheSameInAnyOrder() throws Exception {
        sameTreesColdAndWarm(45.1, 10.0, GRASSLAND, "32TNQ_0_0-1");
    }

    /** Water at the first far level lies where it does near: only where the ground round it holds it. */
    @Test void aDitchOnASlopeIsDryFarOffAsItIsNear() throws Exception {
        try (var map = world(52.55, 5.6, CROPLAND, 0.35, "31UFU_0_0-1")) {
            int water = 0;
            List<String> unheld = new ArrayList<>();
            for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) {
                int cx = Math.floorDiv(map.homeX, 32) + i, cz = Math.floorDiv(map.homeZ, 32) + j;
                FarColumn far = new FarColumn();
                map.generator.farColumn(1, cx, cz, far);
                for (int k = 0; k < 256; k++) {
                    BlockState top = null;
                    for (int s = far.sections.size() - 1; s >= 0 && top == null; s--) {
                        LevelChunkSection section = far.sections.get(s);
                        if (section == null) continue;
                        for (int y = 15; y >= 0 && top == null; y--) {
                            BlockState state = section.getBlockState(k & 15, y, k >> 4);
                            if (!state.isAir()) top = state;
                        }
                    }
                    if (top == null || !top.is(Blocks.WATER)) continue;
                    water++;
                    int x = cx * 32 + (k & 15) * 2 + 1, z = cz * 32 + (k >> 4) * 2 + 1, level = map.generator.surfaceY(x, z);
                    if (map.generator.surfaceY(x - 1, z) < level || map.generator.surfaceY(x + 1, z) < level
                            || map.generator.surfaceY(x, z - 1) < level || map.generator.surfaceY(x, z + 1) < level) unheld.add(x + " " + z);
                }
            }
            assertTrue(water > 0, "ditches on the level of the terraces");
            assertEquals(0, unheld.size(), "far water with lower ground beside it, of " + water + ": " + unheld.stream().limit(5).toList());
        }
    }
}

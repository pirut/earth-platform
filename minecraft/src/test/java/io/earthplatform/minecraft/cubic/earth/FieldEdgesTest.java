package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.FieldSquares;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What stands between real fields (#343), country by country. */
class FieldEdgesTest {
    private static final MercatorGrid GRID = new MercatorGrid(1);
    private static final String NAME = "30UYV_0_0-35518";
    private static Holder<Biome> plains;

    private static final GeoPoint NORMANDY = new GeoPoint(49.1, -0.25), CONNEMARA = new GeoPoint(53.45, -9.8),
            FLEVOLAND = new GeoPoint(52.55, 5.6), BEAUCE = new GeoPoint(48.2, 1.6), KANSAS = new GeoPoint(38.5, -98.5),
            PUNJAB = new GeoPoint(30.8, 75.8), MEKONG = new GeoPoint(10.2, 105.7), SAXONY = new GeoPoint(51.2, 12.5);

    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
    }

    /** A field number that grows this crop in Normandy's mix, and whose edges carry their country's feature, or never do. */
    private static long id(FieldRules.Crop crop, boolean own) {
        var random = new java.util.Random(11);
        for (int i = 0; i < 100_000; i++) {
            long made = random.nextLong();
            long roll = Long.remainderUnsigned(made >>> 7, 100);
            if (FieldRules.Region.BOCAGE.crop(made) == crop && (own ? roll < 5 : roll >= 90)) return made;
        }
        throw new AssertionError("No field number grows " + crop);
    }

    /**
     * A field west of a north-south line of blocks, and, where {@code east} is not nought, another from {@code gap}
     * blocks past it.
     */
    private static final class Fields implements FieldRules.Lookup {
        int line;
        final int gap;
        final long west, east;

        Fields(GeoPoint place, long west, long east, int gap) {
            this.line = (int) Math.floor(GRID.blockX(place));
            this.west = west;
            this.east = east;
            this.gap = gap;
        }

        private double block(double latitude, double longitude) {
            return GRID.groundMetresPerBlock(GRID.blockX(new GeoPoint(latitude, longitude)), GRID.blockZ(new GeoPoint(latitude, longitude)));
        }

        @Override public FieldShapes.Hit at(double latitude, double longitude) {
            double x = GRID.blockX(new GeoPoint(latitude, longitude)), block = block(latitude, longitude);
            if (x < line) return new FieldShapes.Hit(west, NAME, Math.min(FieldShapes.REACH, (line - x) * block), false);
            if (east != 0 && x > line + gap) return new FieldShapes.Hit(east, NAME, Math.min(FieldShapes.REACH, (x - line - gap) * block), false);
            return FieldShapes.Hit.NONE;
        }

        @Override public FieldShapes.Border border(double latitude, double longitude, double reach) {
            double x = GRID.blockX(new GeoPoint(latitude, longitude)), block = block(latitude, longitude);
            double a = (x - line) * block, b = east == 0 ? Double.MAX_VALUE : (line + gap - x) * block;
            if (a > reach) a = Double.MAX_VALUE;
            if (b > reach) b = Double.MAX_VALUE;
            if (a == Double.MAX_VALUE && b == Double.MAX_VALUE) return FieldShapes.Border.NONE;
            return a <= b ? new FieldShapes.Border(west, NAME, a, b == Double.MAX_VALUE ? 0 : east, b == Double.MAX_VALUE ? null : NAME, b, false)
                    : new FieldShapes.Border(east, NAME, b, a == Double.MAX_VALUE ? 0 : west, a == Double.MAX_VALUE ? null : NAME, a, false);
        }
    }

    private static FieldRules rules(FieldRules.Lookup fields) {
        return new FieldRules((south, west, north, east) -> fields, true, GRID);
    }

    /** What a column of cropland becomes, and what is put on it. */
    private record Column(Surface made, FieldRules.Plot plot) {
        Block top() { return made.top().getBlock(); }
        Block over() { return plot.plant() == null ? Blocks.AIR : plot.plant().getBlock(); }
    }

    private static Column column(FieldRules rules, int x, int z, int voxel, double temperature, double rain) {
        Surface[] made = new Surface[1];
        FieldRules.Decided decided = rules.decided(x, z, () -> made[0] = rules.cropland(x, z, temperature, rain, 0, false, voxel, false, plains, () -> 0));
        return new Column(made[0], decided.plot());
    }

    private static Column column(FieldRules rules, int x, int z, int voxel) { return column(rules, x, z, voxel, 11, 700); }

    /** The columns along a field's edge, just inside it. */
    private static List<Column> edge(GeoPoint place, long id, int voxel, double temperature, double rain) {
        Fields fields = new Fields(place, id, 0, 0);
        FieldRules rules = rules(fields);
        int z = (int) GRID.blockZ(place);
        List<Column> line = new ArrayList<>();
        for (int i = 0; i < 200; i++) line.add(column(rules, fields.line - 1, z + i, voxel, temperature, rain));
        return line;
    }

    private static List<Column> edge(GeoPoint place, long id) { return edge(place, id, 1, 11, 700); }

    private static long count(List<Column> line, java.util.function.Predicate<Column> is) {
        return line.stream().filter(c -> c.made != null && is.test(c)).count();
    }

    @Test void eachCountryHasItsOwnThingBetweenItsFields() {
        long wheat = id(FieldRules.Crop.RIPE, true);
        assertTrue(count(edge(NORMANDY, wheat), c -> c.over() == Blocks.OAK_LEAVES) > 180, "hedges in Normandy");
        assertTrue(count(edge(CONNEMARA, wheat), c -> c.over() == Blocks.COBBLESTONE || c.over() == Blocks.MOSSY_COBBLESTONE) > 180, "walls in Connemara");
        assertTrue(count(edge(FLEVOLAND, wheat), c -> c.top() == Blocks.WATER) > 180, "ditches in the polders");
        assertTrue(count(edge(PUNJAB, wheat, 1, 24, 600), c -> c.over() == Blocks.MUD_BRICK_SLAB) == 200, "banks in Punjab");
        assertTrue(count(edge(SAXONY, wheat), c -> c.top() == Blocks.DIRT_PATH) == 200, "a track on some margins");
        assertTrue(count(edge(KANSAS, wheat), c -> c.made.trees() > 0) == 200, "a shelter belt on some edges");
    }

    @Test void theWestsWallsStopShortOfCorkAndJapanHasBanks() {
        assertEquals(FieldEdges.Kind.HEDGE, FieldEdges.kind(51.9, -8.9, false), "Cork");
        assertEquals(FieldEdges.Kind.HEDGE, FieldEdges.kind(52.5, -8.8, false), "Limerick");
        assertEquals(FieldEdges.Kind.WALL, FieldEdges.kind(53.0, -9.1, false), "the Burren");
        assertEquals(FieldEdges.Kind.BUND, FieldEdges.kind(36.1, 140.1, false), "Japan");
        assertEquals(FieldEdges.Kind.BUND, FieldEdges.kind(36.0, 127.0, false), "Korea");
        assertEquals(FieldEdges.Kind.BUND, FieldEdges.kind(31.2, 120.5, false), "the Yangtze plain");
    }

    @Test void openCountryHasNothingBetweenItsFields() {
        long wheat = id(FieldRules.Crop.RIPE, true);
        assertEquals(200, count(edge(BEAUCE, wheat), c -> c.top() == Blocks.FARMLAND && c.over() == Blocks.WHEAT), "wheat to the very edge");
    }

    /** Rice country's paddies stay as they were: only the banks between them are drawn. */
    @Test void riceCountryGetsOnlyItsBanks() {
        long wheat = id(FieldRules.Crop.RIPE, true);
        assertEquals(200, count(edge(MEKONG, wheat, 1, 27, 1800), c -> c.over() == Blocks.MUD_BRICK_SLAB));
        Fields fields = new Fields(MEKONG, wheat, 0, 0);
        assertNull(column(rules(fields), fields.line - 30, (int) GRID.blockZ(MEKONG), 1, 27, 1800).made);
    }

    @Test void fencesStandRoundPastureAloneAndHaveGates() {
        long grass = id(FieldRules.Crop.GRASS, false), wheat = id(FieldRules.Crop.RIPE, false);
        List<Column> pasture = edge(SAXONY, grass);
        assertTrue(count(pasture, c -> c.over() == Blocks.OAK_FENCE) >= 190, "posts and rails round the grass");
        assertTrue(count(pasture, c -> c.over() == Blocks.OAK_FENCE_GATE) >= 4, "with gates");
        Column post = pasture.stream().filter(c -> c.over() == Blocks.OAK_FENCE).findFirst().orElseThrow();
        assertTrue(post.plot.plant().getValue(FenceBlock.NORTH) && post.plot.plant().getValue(FenceBlock.SOUTH), "joined along its line");
        assertEquals(0, count(edge(SAXONY, wheat), c -> c.over() == Blocks.OAK_FENCE || c.over() == Blocks.OAK_FENCE_GATE), "none round wheat");
    }

    /** Two fields that meet, or lie a few blocks apart, have one hedge between them, and the same in any order. */
    @Test void twoFieldsShareOneLine() {
        long a = id(FieldRules.Crop.RIPE, true), b = neighbour(NORMANDY, a);
        for (int gap : new int[] {0, 4}) {
            Fields fields = new Fields(NORMANDY, a, b, gap);
            int z = (int) GRID.blockZ(NORMANDY);
            List<String> first = across(rules(fields), fields, z, false), backwards = across(rules(fields), fields, z, true);
            assertEquals(first, backwards, "gap " + gap);
            for (int dz = 0; dz < 40; dz++) {
                List<String> row = across(rules(fields), fields, z + dz, false);
                int from = row.indexOf("oak_leaves"), to = row.lastIndexOf("oak_leaves");
                if (from < 0) continue;
                assertTrue(to - from <= 1 && row.subList(from, to + 1).stream().allMatch("oak_leaves"::equals), "one line, a block or two wide: " + gap + " " + row);
            }
            assertTrue(first.contains("oak_leaves") || across(rules(fields), fields, z + 3, false).contains("oak_leaves"), first.toString());
        }
    }

    /** A second field whose edge with this one carries its country's feature. */
    private static long neighbour(GeoPoint place, long id) {
        for (long other = id + 1; ; other++) {
            long pair = FieldEdges.pair(new FieldShapes.Border(id, NAME, 0, other, NAME, 0, false));
            if (FieldEdges.has(place.latitude(), place.longitude(), false, pair)) return other;
        }
    }

    private static List<String> across(FieldRules rules, Fields fields, int z, boolean backwards) {
        List<String> row = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            int x = fields.line + (backwards ? 14 - i : i - 9);
            Column c = column(rules, x, z, 1);
            row.add(c.made == null ? "none" : net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(c.over()).getPath());
        }
        if (backwards) Collections.reverse(row);
        return row;
    }

    @Test void aHedgeHasOpeningsAtEvenSteps() {
        List<Column> line = edge(NORMANDY, id(FieldRules.Crop.RIPE, true));
        int open = 0, longest = 0, run = 0;
        for (Column c : line) {
            boolean gap = c.over() != Blocks.OAK_LEAVES;
            run = gap ? run + 1 : 0;
            if (gap) open++;
            longest = Math.max(longest, run);
        }
        assertEquals(2, longest, "wide enough to walk through");
        assertEquals(200 / FieldEdges.GATES * 2, open, 2);
    }

    /** Near and far agree: a wall is stone from a level out, and beyond that it is gone. */
    @Test void farOffALineIsDarkWhileAVoxelWideAndThenGone() {
        long wheat = id(FieldRules.Crop.RIPE, true);
        Fields fields = new Fields(CONNEMARA, wheat, 0, 0);
        FieldRules rules = rules(fields);
        int x = fields.line - 1, z = (int) GRID.blockZ(CONNEMARA) + 7;
        while (column(rules, x, z, 1).over() == Blocks.AIR) z++;
        Column near = column(rules, x, z, 1);
        assertEquals(near.over(), rules.far(near.made, near.plot, 0).top().getBlock(), "far level 0 shows the wall's own block");
        Block next = column(rules, x, z, 2).top();
        assertTrue(next == Blocks.COBBLESTONE || next == Blocks.MOSSY_COBBLESTONE, String.valueOf(next));
        Block beyond = column(rules, x, z, 4).top();
        assertTrue(beyond != Blocks.COBBLESTONE && beyond != Blocks.MOSSY_COBBLESTONE, "four blocks to a voxel: the crop alone, " + beyond);
    }

    /** A lane between two fields has a hedge on each side: one line midway would lie under it. */
    @Test void aLaneKeepsAHedgeOnEachSide() {
        long a = id(FieldRules.Crop.RIPE, true), b = neighbour(NORMANDY, a);
        Fields fields = new Fields(NORMANDY, a, b, 7);
        FieldRules rules = rules(fields);
        int z = (int) GRID.blockZ(NORMANDY), both = 0;
        for (int dz = 0; dz < 40; dz++) {
            List<String> row = new ArrayList<>();
            for (int x = fields.line - 3; x < fields.line + 10; x++) {
                Column c = column(rules, x, z + dz, 1);
                row.add(c.made != null && c.over() == Blocks.OAK_LEAVES ? "H" : ".");
            }
            String line = String.join("", row);
            assertEquals(".....", line.substring(4, 9), "the lane itself " + line);
            if (line.substring(0, 4).contains("H") && line.substring(9).contains("H")) both++;
        }
        assertTrue(both > 20, "rows with a hedge on both sides: " + both);
    }

    /** The first far level's voxels are two blocks wide, and it reads the middle of each: no line falls between them. */
    @Test void noLineFallsBetweenTheSamplesOfTheFirstFarLevel() {
        long wheat = id(FieldRules.Crop.RIPE, true);
        for (long second : new long[] {0, neighbour(CONNEMARA, wheat)}) {
            for (int shift = 0; shift < 2; shift++) {
                Fields fields = new Fields(CONNEMARA, wheat, second, 0);
                fields.line += shift;
                FieldRules rules = rules(fields);
                int z = (int) GRID.blockZ(CONNEMARA) | 1, rows = 0;
                for (int dz = 0; dz < 80; dz += 2) {
                    boolean found = false;
                    for (int x = (fields.line - 6) | 1; x <= fields.line + 4; x += 2) {
                        Column c = column(rules, x, z + dz, 2);
                        found |= c.made != null && (c.top() == Blocks.COBBLESTONE || c.top() == Blocks.MOSSY_COBBLESTONE);
                    }
                    if (found) rows++;
                }
                assertTrue(rows >= 36, "rows with the wall, shared " + (second != 0) + ", shifted " + shift + ": " + rows);
            }
        }
    }

    /** Only a belt is three blocks wide: the fence round a pasture on the plains is one line. */
    @Test void aPasturesFenceOnThePlainsIsOneLine() {
        Fields fields = new Fields(KANSAS, id(FieldRules.Crop.GRASS, false), 0, 0);
        FieldRules rules = rules(fields);
        int z = (int) GRID.blockZ(KANSAS);
        for (int dz = 0; dz < 40; dz++) {
            int rails = 0;
            for (int x = fields.line - 8; x < fields.line + 2; x++) {
                Column c = column(rules, x, z + dz, 1);
                if (c.made != null && (c.over() == Blocks.OAK_FENCE || c.over() == Blocks.OAK_FENCE_GATE)) rails++;
            }
            assertTrue(rails >= 1 && rails <= 2, "fence columns across the edge: " + rails);
        }
    }

    /** However small a pasture, and wherever it lies, its fence has a way through. */
    @Test void everySmallPastureHasAGate(@TempDir Path cache) throws Exception {
        Map<String, int[]> boxes = new LinkedHashMap<>();
        // Squares of about 20 blocks, each somewhere else along the steps that gates used to keep.
        for (int i = 0; i < 144; i++) {
            int x = 200 + i % 12 * 240 + i % 7 * 3, y = 200 + i / 12 * 240 + i % 5 * 5;
            boxes.put("30UYV_0_0-" + (1000 + i), new int[] {x, y, x + 17, y + 17});
        }
        try (FieldSquares squares = FieldSquares.open(cache, SAXONY.latitude(), SAXONY.longitude(), boxes)) {
            var area = squares.shapes.area(squares.latitude(4095), squares.longitude(1), squares.latitude(1), squares.longitude(4095));
            FieldRules rules = rules(new FieldRules.Lookup() {
                @Override public FieldShapes.Hit at(double latitude, double longitude) { return area.at(latitude, longitude); }
                @Override public FieldShapes.Border border(double latitude, double longitude, double reach) { return area.border(latitude, longitude, reach); }
            });
            int pastures = 0;
            List<String> shut = new ArrayList<>();
            for (var box : boxes.entrySet()) {
                int[] b = box.getValue();
                FieldShapes.Hit hit = area.at(squares.latitude(b[1] + 8), squares.longitude(b[0] + 8));
                if (FieldRules.Region.BOCAGE.crop(hit.id()) != FieldRules.Crop.GRASS) continue;
                GeoPoint from = new GeoPoint(squares.latitude(b[1]), squares.longitude(b[0])), to = new GeoPoint(squares.latitude(b[3]), squares.longitude(b[2]));
                int fences = 0, gates = 0;
                for (int z = (int) GRID.blockZ(from) - 2; z <= GRID.blockZ(to) + 2; z++) {
                    for (int x = (int) GRID.blockX(from) - 2; x <= GRID.blockX(to) + 2; x++) {
                        Column c = column(rules, x, z, 1);
                        if (c.made != null && c.over() == Blocks.OAK_FENCE) fences++;
                        if (c.made != null && c.over() == Blocks.OAK_FENCE_GATE) gates++;
                    }
                }
                // An edge with a track along it has no fence to get through.
                if (fences == 0) continue;
                pastures++;
                if (gates == 0) shut.add(box.getKey());
            }
            assertTrue(pastures >= 10, "fenced pastures: " + pastures);
            assertEquals(List.of(), shut, "of " + pastures);
        }
    }

    @Test void aDitchHoldsItsWaterOnlyOnLevelGround() {
        Fields fields = new Fields(FLEVOLAND, id(FieldRules.Crop.RIPE, true), 0, 0);
        FieldRules rules = rules(fields);
        int x = fields.line - 1, z = (int) GRID.blockZ(FLEVOLAND);
        while (column(rules, x, z, 1).top() != Blocks.WATER) z++;
        int at = z;
        for (int lower : new int[] {0, 1}) {
            Surface made = rules.reading(() -> rules.edged(rules.cropland(x, at, 11, 700, 0, false, 1, false, plains, () -> 0), x, at,
                    (a, b) -> a == x - lower && b == at ? 0 : lower));
            assertEquals(lower == 0 ? Blocks.WATER : Blocks.GRASS_BLOCK, made.top().getBlock(), "a lower neighbour " + lower);
        }
    }

    /** A city's plan reads the ground under it: nothing between fields is decided for that, and no field is read. */
    @Test void nothingIsReadForAProbe() {
        FieldRules rules = new FieldRules((south, west, north, east) -> { throw new AssertionError("read"); }, true, GRID);
        int x = (int) GRID.blockX(NORMANDY), z = (int) GRID.blockZ(NORMANDY);
        assertNull(rules.probing(() -> rules.cropland(x, z, 11, 700, 0, false, 1, false, plains, () -> 0)));
    }
}

package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

/** Canals of streets-v4: how high their water stands on made-up ground, and what a town made from a tile does with them. */
class CityCanalsTest {
    @TempDir Path save;
    private static final int DRY = EarthGenerator.DRY;

    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    // The level, on ground given by a function --------------------------------------------------------

    /** Water is where {@code mapped} has flags. The ground is {@code land}, or wet up to {@code water}. */
    static CityCanals canals(List<double[]> lines, IntBinaryOperator mapped, IntBinaryOperator land, IntBinaryOperator water, CitySource.Building... houses) {
        return new CityCanals((x, z, width, margin) -> {
            List<double[]> near = new ArrayList<>();
            for (double[] s : lines) if (Math.max(s[0], s[2]) >= x - margin && Math.min(s[0], s[2]) <= x + width + margin
                    && Math.max(s[1], s[3]) >= z - margin && Math.min(s[1], s[3]) <= z + width + margin) near.add(s);
            return near;
        }, (x, z, width) -> {
            int halo = 12, side = width + 2 * halo;
            int[] flags = new int[side * side];
            for (int i = 0; i < flags.length; i++) flags[i] = mapped.applyAsInt(x - halo + i % side, z - halo + i / side);
            return CityWaterfront.raster(x - halo, z - halo, side, flags);
        }, (x, z, width) -> List.of(houses), (level, x, z, out) -> {
            out[0] = land.applyAsInt(x, z);
            out[1] = water.applyAsInt(x, z);
        }, (x, z) -> 1, (x, z) -> .5);
    }

    private static final IntBinaryOperator NO_WATER = (x, z) -> DRY;
    /** A canal from west to east, 14 blocks wide, with roofs in the ground beside it. */
    private static final List<double[]> LINE = List.of(new double[] {-3000, 32, -40, 32}, new double[] {-40, 32, 3000, 32});
    private static final IntBinaryOperator BAND = (x, z) -> z >= 25 && z < 39 ? CityWaterfront.LAKE : 0;
    private static final IntBinaryOperator ROOFS = (x, z) -> 64 + (Math.floorMod(x * 31 ^ z * 17, 5) == 0 ? 6 : Math.floorMod(x * 7 ^ z * 3, 8) == 0 ? -1 : Math.floorMod(x + z, 2));

    private static int[] laid(CityCanals canals, int x, int z, IntBinaryOperator land, IntBinaryOperator water) {
        int[] out = {land.applyAsInt(x, z), water.applyAsInt(x, z)};
        canals.lay(1, x, z, out);
        return out;
    }

    @Test void aTownHasOneLevelHoweverRoughItsGround() {
        CityCanals canals = canals(LINE, BAND, ROOFS, NO_WATER);
        for (int x = -600; x < 600; x += 7) for (int z = 25; z < 39; z++) {
            assertTrue(canals.wet(x, z));
            int[] at = laid(canals, x, z, ROOFS, NO_WATER);
            assertEquals(canals.level(-600, 30), at[1], "at " + x);
            assertTrue(at[1] - at[0] >= 2 && at[1] - at[0] <= 3, "depth " + (at[1] - at[0]));
        }
        int level = canals.level(0, 30);
        assertTrue(level >= 61 && level <= 63, "under the streets: " + level);
        for (int x = -600; x < 600; x += 7) for (int z : new int[] {20, 24, 39, 43}) {
            int[] at = laid(canals, x, z, ROOFS, NO_WATER);
            assertTrue(at[1] <= at[0] && at[0] > level && at[0] <= level + 3, "a bank " + (at[0] - level) + " over the water");
        }
        // Beyond its banks the ground is nobody's business.
        int[] far = laid(canals, 5, 32 + 60, ROOFS, NO_WATER);
        assertArrayEquals(new int[] {ROOFS.applyAsInt(5, 92), DRY}, far);
    }

    @Test void oneSquareReadDifferentlyKeepsTheTownsLevel() {
        // Three cells' ground a block higher is one point of the grid a block higher.
        IntBinaryOperator land = (x, z) -> x >= -512 && x < 1024 ? 65 : 64;
        CityCanals canals = canals(LINE, BAND, land, NO_WATER);
        for (int x = -1500; x < 1500; x += 5) assertEquals(63, canals.level(x, 30), "at " + x);
    }

    @Test void onASlopeTheWaterStepsDownByOneStraightAcrossAndIsHeld() {
        // One block in 40, and the line at a slant to the grid.
        List<double[]> line = List.of(new double[] {-1500, -750, 1500, 750});
        IntBinaryOperator slope = (x, z) -> 100 + Math.floorDiv(x, 40), band = (x, z) -> Math.abs(z - x / 2.0) < 9 ? CityWaterfront.LAKE : 0;
        CityCanals canals = canals(line, band, slope, NO_WATER);
        int steps = 0;
        for (int x = -400; x < 400; x++) for (int z = x / 2 - 12; z <= x / 2 + 12; z++) {
            if (!canals.wet(x, z)) continue;
            int level = canals.level(x, z);
            boolean edge = false;
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int a = x + d[0], b = z + d[1];
                int[] beside = laid(canals, a, b, slope, NO_WATER);
                if (canals.wet(a, b)) {
                    assertTrue(Math.abs(level - canals.level(a, b)) <= 1, "a step of one");
                    edge |= canals.level(a, b) < level;
                } else assertTrue(beside[0] >= level, "held at " + a + ", " + b);
            }
            if (!edge) continue;
            steps++;
            // The water goes over a sill of stone, one block under it.
            assertEquals(CityCanals.SILL, canals.kind(x, z));
            assertEquals(level - 1, laid(canals, x, z, slope, NO_WATER)[0]);
            assertSame(STONE_BRICKS, canals.blocks(1, x, z, () -> false)[0]);
        }
        assertTrue(steps > 50, "the canal climbs: " + steps);
        // A step goes straight across broad water too, where along the grid it would be as long as the water is wide.
        CityCanals broad = canals(line, (x, z) -> Math.abs(z - x / 2.0) < 45 ? CityWaterfront.LAKE : 0, slope, NO_WATER);
        int mixed = 0;
        for (int t = -300; t < 300; t++) {
            Set<Integer> levels = new java.util.HashSet<>();
            for (int s = -36; s <= 36; s += 4) levels.add(broad.level((int) Math.floor(t - s * .447), (int) Math.floor(t / 2.0 + s * .894)));
            if (levels.size() > 1) mixed++;
        }
        assertTrue(mixed > 0 && mixed < 90, mixed + " of 600 lines across have a step on them");
        // Along a line from bank to bank there is one level.
        for (int t = -300; t < 300; t += 11) {
            Set<Integer> levels = new java.util.HashSet<>();
            for (int s = -5; s <= 5; s++) levels.add(canals.level((int) Math.floor(t - s * .447 + .01), (int) Math.floor(t / 2.0 + s * .894)));
            assertTrue(levels.size() <= 2, "levels across: " + levels);
        }
    }

    @Test void nobodysQuestionsChangeTheAnswer() {
        IntBinaryOperator land = (x, z) -> ROOFS.applyAsInt(x, z) + Math.floorDiv(x, 50);
        List<Integer> columns = new ArrayList<>(IntStream.range(0, 400 * 90).boxed().toList());
        long[][] answers = new long[3][columns.size()];
        for (int way = 0; way < 3; way++) {
            List<double[]> lines = new ArrayList<>(LINE);
            // Two tiles give a piece twice, in any order.
            if (way > 0) {
                lines.add(LINE.getFirst());
                Collections.reverse(lines);
                Collections.shuffle(columns, new Random(way));
            }
            CityCanals canals = canals(lines, BAND, land, NO_WATER);
            long[] out = answers[way];
            (way == 2 ? columns.parallelStream() : columns.stream()).forEach(i -> {
                int x = i % 400 - 200, z = i / 400 - 10;
                int[] at = laid(canals, x, z, land, NO_WATER);
                out[i] = (long) at[0] << 32 | at[1] & 0xffffffffL;
                if (i % 997 == 0) canals.shed();
            });
        }
        assertArrayEquals(answers[0], answers[1]);
        assertArrayEquals(answers[0], answers[2]);
    }

    @Test void waterThatWasThereKeepsItsLevelAndTheCanalComesToIt() {
        // A lake three blocks lower that the canal runs into, 300 blocks along.
        IntBinaryOperator mapped = (x, z) -> x >= 300 && x < 500 && z >= -100 && z < 200 ? CityWaterfront.LAKE | CityWaterfront.OCEAN : x < 300 ? BAND.applyAsInt(x, z) : 0;
        IntBinaryOperator water = (x, z) -> (mapped.applyAsInt(x, z) & CityWaterfront.OCEAN) != 0 ? 60 : DRY, land = (x, z) -> water.applyAsInt(x, z) == 60 ? 50 : 64;
        CityCanals canals = canals(List.of(new double[] {-3000, 32, 300, 32}), mapped, land, water);
        assertEquals(60, canals.level(299, 30), "level with the lake where they meet");
        assertArrayEquals(new int[] {50, 60}, laid(canals, 310, 30, land, water), "the lake stays");
        assertTrue(canals.level(200, 30) >= 63);
        for (int x = 200; x < 299; x++) assertTrue(canals.level(x, 30) - canals.level(x + 1, 30) <= 1 && canals.level(x, 30) >= canals.level(x + 1, 30));
        for (int x = 230; x < 299 - 8; x++) assertTrue(canals.level(x, 30) - canals.level(x + 7, 30) <= 1, "one block in eight at most");
    }

    @Test void otherWaterIsNoCanal() {
        // No line, sea, and a canal in the mountains whose banks are a hundred blocks apart.
        assertFalse(canals(List.of(), BAND, ROOFS, NO_WATER).wet(0, 30), "a ditch or a pond");
        assertFalse(canals(LINE, (x, z) -> BAND.applyAsInt(x, z) == 0 ? 0 : CityWaterfront.OCEAN, ROOFS, NO_WATER).wet(0, 30), "the sea");
        IntBinaryOperator mountain = (x, z) -> 100 + Math.abs(Math.floorMod(x, 400) - 200);
        CityCanals high = canals(LINE, BAND, mountain, NO_WATER);
        for (int x = -300; x < 300; x += 13) assertFalse(high.wet(x, 30), "on a mountain");
        // Nor a dock, which was water without it nearly everywhere. Where only every other piece was there, it is a canal like others.
        for (int every : new int[] {1, 2}) {
            IntBinaryOperator water = (x, z) -> BAND.applyAsInt(x, z) != 0 && Math.floorMod(Math.floorDiv(x, 64), every) == 0 ? 62 : DRY;
            CityCanals docks = canals(LINE, BAND, (x, z) -> water.applyAsInt(x, z) == 62 ? 50 : 64, water);
            assertEquals(every == 2, docks.wet(0, 30), "one in " + every);
            if (every == 2) assertEquals(62, docks.level(80, 30), "as high as what was there");
            assertArrayEquals(new int[] {50, 62}, laid(docks, 10, 30, (x, z) -> 50, water), "keeps its bed");
        }
        // Nor is mapped water that lies further from the line than a canal is wide.
        CityCanals wide = canals(LINE, (x, z) -> z >= 25 && z < 300 ? CityWaterfront.LAKE : 0, ROOFS, NO_WATER);
        assertTrue(wide.wet(0, 80));
        assertFalse(wide.wet(0, 120));
    }

    @Test void aHouseInTheWaterStandsOnItsOwnWalls() {
        var house = new CitySource.Building(1, List.of(new double[] {10, 30, 22, 30, 22, 60, 10, 60}), 9, 0, "");
        var arch = new CitySource.Building(2, List.of(new double[] {60, 20, 70, 20, 70, 60, 60, 60}), 9, 4, "");
        CityCanals canals = canals(LINE, BAND, ROOFS, NO_WATER, house, arch);
        assertFalse(canals.wet(12, 33));
        assertEquals(CityCanals.WALL, canals.kind(12, 30));
        assertTrue(laid(canals, 12, 33, ROOFS, NO_WATER)[0] > canals.level(12, 33));
        assertTrue(canals.wet(8, 33));
        assertTrue(canals.wet(65, 33), "a house over the water on an arch");
    }

    @Test void distantVoxelsShowTheSameWater() {
        CityCanals canals = canals(LINE, BAND, ROOFS, NO_WATER);
        int level = canals.level(0, 30);
        for (int step = 2; step <= 8; step *= 2) for (int x = -200 + step / 2; x < 200; x += step) {
            int[] out = {64, DRY};
            canals.lay(step, x, 32 + step / 2 - 8, out);
            assertEquals(level, out[1], "voxels of " + step);
            assertTrue(out[0] <= level - 2);
            int[] bank = {64, DRY};
            canals.lay(step, x, 56 + step / 2, bank);
            assertTrue(bank[1] <= bank[0]);
        }
    }

    // A town from a tile ------------------------------------------------------------------------------

    /** Blocks are about .6 of these units. The canal is 24 units wide, with houses on both sides and one in it, a quay street and three crossings. */
    private static final int[] CANAL = {-64, 200, 4160, 200, 4160, 230, -64, 230};

    private static byte[] line(String kind, String... more) {
        String[] tags = new String[2 + more.length];
        tags[0] = "class";
        tags[1] = kind;
        System.arraycopy(more, 0, tags, 2, more.length);
        return CityFixture.layer("waterway", 2, tags, new int[] {-64, 215, 2000, 215, 4160, 215});
    }

    private static void town(Path save, byte[] waterway) throws Exception {
        List<byte[]> parts = new ArrayList<>();
        for (int x = 10; x < 500; x += 40) for (int z : new int[] {150, 262}) parts.add(CityFixture.building(9, new int[] {x, z, x + 34, z, x + 34, z + 30, x, z + 30}));
        parts.add(CityFixture.building(12, new int[] {380, 190, 420, 190, 420, 216, 380, 216}));
        parts.add(CityFixture.road("", "minor", 127, 20, 127, 420));
        parts.add(CityFixture.road("bridge", "minor", 287, 190, 287, 240));
        parts.add(CityFixture.road("", "minor", 287, 20, 287, 190));
        parts.add(CityFixture.road("", "minor", 287, 240, 287, 420));
        // Its paving is wider than the quay.
        parts.add(CityFixture.road("", "primary", 0, 240, 500, 240));
        parts.add(CityFixture.layer("water", 3, new String[] {"class", "lake"}, CANAL));
        if (waterway != null) parts.add(waterway);
        CityFixture.write(save, 8192, 8192, CityFixture.join(parts.toArray(byte[][]::new)));
        for (int x = 8190; x <= 8194; x++) for (int z = 8190; z <= 8194; z++) if (x != 8192 || z != 8192) CityFixture.write(save, x, z, new byte[0]);
    }

    private static final class World {
        final CityEarthGenerator city;
        private final Map<List<Integer>, LevelChunkSection> cubes = new HashMap<>();
        World(CityEarthGenerator city) { this.city = city; }
        BlockState at(int x, int y, int z) {
            return cubes.computeIfAbsent(List.of(x >> 4, y >> 4, z >> 4), cube -> city.generate(cube.get(0), cube.get(1), cube.get(2),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>())).getBlockState(x & 15, y & 15, z & 15);
        }
        boolean solid(int x, int y, int z) { return !at(x, y, z).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty(); }
        /** Half blocks of the highest place to stand in a column up to some height. The railing at the round end of a deck doesn't count. */
        int stand(int x, int y, int z) {
            while (!solid(x, y, z) || at(x, y, z).is(STONE_BRICK_WALL)) y--;
            BlockState on = at(x, y, z);
            return 2 * y + (on.getBlock() instanceof SlabBlock && on.getValue(SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM ? 1 : 2);
        }
    }

    @Test void aTownLiesRoundItsCanal() throws Exception {
        town(save, line("canal"));
        try (var map = CityStyleFixtureTest.land()) {
            World world = new World(CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4));
            CityCanals canals = world.city.canals();
            int open = 0, decked = 0, housed = 0, piers = 0;
            for (int x = 16; x < 272; x++) for (int z = 112; z < 144; z++) {
                if (canals.kind(x, z) == CityCanals.WALL) {
                    for (int y = canals.level(x, z); y > canals.level(x, z) - 2; y--) assertTrue(world.solid(x, y, z), "a wall down to the bed at " + x + ", " + z);
                    if (canals.mask(x >> 6, z >> 6)[(z & 63) * 64 + (x & 63)] == CityCanals.BUILT) {
                        housed++;
                        assertTrue(world.solid(x, canals.level(x, z) + 3, z) || world.solid(x, canals.level(x, z) + 9, z) || world.solid(x, canals.level(x, z) + 12, z), "the house is whole");
                    }
                }
                if (!canals.wet(x, z)) continue;
                int level = canals.level(x, z), bed = level;
                String place = x + ", " + level + ", " + z;
                if (world.at(x, level, z).is(STONE_BRICKS) && Math.abs(x - 171) < 6) {
                    piers++;
                    continue;
                }
                assertSame(WATER, world.at(x, level, z).getBlock(), "no canal is filled, at " + place);
                while (world.at(x, bed, z).getBlock() == WATER) bed--;
                assertTrue(level - bed >= (canals.kind(x, z) == CityCanals.SILL ? 1 : 2) && level - bed <= 3, "depth " + (level - bed) + " at " + place);
                assertTrue(Set.of(MUD, GRAVEL, CLAY, STONE_BRICKS).contains(world.at(x, bed, z).getBlock()), "bed of " + world.at(x, bed, z));
                if (Math.abs(x - 171) > 16) assertFalse(world.city.cleared(x, z, level + 9), "a house over the water stays, at " + place);
                assertFalse(world.solid(x, level + 1, z), "room over the water at " + place);
                if (world.solid(x, level + 2, z) || world.solid(x, level + 3, z) || world.solid(x, level + 4, z)) decked++; else open++;
                for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
                    assertTrue(world.solid(x + d[0], level, z + d[1]) || world.at(x + d[0], level, z + d[1]).getBlock() == WATER, "held at " + place);
            }
            assertTrue(piers < 30, piers + " columns of the bridge's piers");
            assertTrue(open > 3000 && decked > 100 && housed > 30, open + " open, " + decked + " under decks, " + housed + " under the house");
            // Both streets go over, the one with a bridge on the map and the one without. Nobody has to jump more than a block.
            for (int x : new int[] {(int) (127 * .5972), (int) (287 * .5972)}) {
                int last = Integer.MIN_VALUE, over = 0;
                for (int z = 104; z < 150; z++) {
                    int here = world.stand(x, canals.level(x, 128) + 12, z);
                    if (canals.wet(x, z)) {
                        over++;
                        assertTrue(here >= 2 * canals.level(x, z) + 6, "a deck at " + x + ", " + z);
                    }
                    if (last != Integer.MIN_VALUE) assertTrue(Math.abs(here - last) <= 2, "from " + last + " to " + here + " at " + x + ", " + z);
                    last = here;
                }
                assertTrue(over > 12, "crosses the canal");
            }
        }
    }

    @Test void aStreetOnAJaggedQuayIsLevel() {
        // The bank goes in and out by three blocks. The street's middle is six to nine blocks from it.
        IntBinaryOperator jagged = (x, z) -> z >= 25 && z < 39 + Math.floorMod(x, 4) ? CityWaterfront.LAKE : 0;
        CityCanals canals = canals(LINE, jagged, ROOFS, NO_WATER);
        int level = canals.level(0, 30);
        for (int x = -200; x < 200; x++) {
            assertEquals(level + 2, canals.street(x + .5, 48.5, level + 9), 1e-6, "neither high ground");
            assertEquals(level + 2, canals.street(x + .5, 48.5, level - 3), 1e-6, "nor low ground moves it");
        }
        assertEquals(level + 9, canals.street(.5, 90, level + 9), "further off it is as it was");
        // Nor does a bridge over it bring it down to the water.
        assertEquals(.5, canals.room(.5, 48.5));
        assertTrue(canals.room(.5, 90) > 100);
    }

    @Test void canalsNeedTheLineOfOne() throws Exception {
        byte[] good = line("canal");
        byte[] broken = good.clone();
        // The geometry's first command becomes one that doesn't exist.
        for (int i = 0; i < broken.length - 1; i++) if (broken[i] == 34 && broken[i + 2] == 9) { broken[i + 2] = 12; break; }
        assertFalse(java.util.Arrays.equals(good, broken));
        Map<String, byte[]> others = new HashMap<>();
        for (String kind : new String[] {"river", "stream", "ditch", "drain"}) others.put(kind, line(kind));
        others.put("in a tunnel", line("canal", "brunnel", "tunnel"));
        others.put("on an aqueduct", line("canal", "brunnel", "bridge"));
        others.put("broken", broken);
        others.put("none", null);
        for (var other : others.entrySet()) {
            Path world = Files.createDirectories(save.resolve(other.getKey()));
            town(world, other.getValue());
            CitySource source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
            assertTrue(source.canals(0, 0, 256, 30).isEmpty(), other.getKey());
            assertEquals(1, source.query(228, 114, 20).buildings().size(), "the rest of the tile is read: " + other.getKey());
        }
        Path world = Files.createDirectories(save.resolve("canal"));
        town(world, good);
        assertEquals(1, new CitySource(world, MercatorGrid.UNIT, false, null, true).canals(0, 0, 256, 30).size());
        assertTrue(new CitySource(world, MercatorGrid.UNIT, false, null, false).canals(0, 0, 256, 30).isEmpty(), "older styles don't read them");
    }

    @Test void olderStylesHaveNoCanalsAndOtherTownsNoChange() throws Exception {
        Path with = Files.createDirectories(save.resolve("with")), without = Files.createDirectories(save.resolve("without"));
        town(with, line("canal"));
        town(without, null);
        try (var map = CityStyleFixtureTest.land()) {
            var old = CityEarthGenerator.Style.HORIZON_V3;
            assertEquals(CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, without, old)), CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, with, old)));
            assertNull(CityStyleFixtureTest.city(map, with, old).canals());
            // Without a line streets-v4 is as it would be if nobody knew of canals.
            var now = CityEarthGenerator.Style.STREETS_V4;
            CityEarthGenerator none = CityStyleFixtureTest.city(map, without, now);
            var field = CityEarthGenerator.class.getDeclaredField("canals");
            field.setAccessible(true);
            field.set(none, null);
            assertEquals(CityStyleFixtureTest.digests(none), CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, without, now)));
            assertNotEquals(CityStyleFixtureTest.digests(none).get("near"), CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, with, now)).get("near"));
            assertTrue(none.farFingerprint().endsWith(",canals=v1"));
        }
    }

    @Test void onlyLevelsWithHousesReadTheMap() throws Exception {
        // No tile is there, and reading one throws.
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            for (int level = 4; level <= 8; level++) for (int k = 0; k < 9; k++) {
                city.farColumn(level, k % 3 - 1, k / 3 - 1, new FarColumn());
                city.farPreview(level, k % 3 - 1, k / 3 - 1, new FarColumn());
                // Nor does the question whether the sea is near.
                city.nearSea(k * 97, k * 31, 1 << level);
            }
            assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> city.farColumn(3, 0, 0, new FarColumn()));
        }
    }

    @Test void aCanalIsNotTheSea() throws Exception {
        town(save, line("canal"));
        // A metre above the sea, so that the canal is as high as the sea.
        try (var map = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 1, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            int seen = 0;
            for (int x = 20; x < 260; x += 3) {
                if (!city.canals().wet(x, 128)) continue;
                seen++;
                assertEquals(EarthGenerator.SEA, city.waterY(x, 128));
                for (int voxel = 1; voxel <= 64; voxel *= 2) {
                    assertFalse(city.sea(x, 128, voxel));
                    assertFalse(city.nearSea(x, 128, voxel), "no beach beside it");
                }
            }
            assertTrue(seen > 50);
        }
    }

    /** From streets-v4 on, what is land follows the map's canals too. This gives a world a map that has nothing round a place. */
    static void mapWithout(Path world, EarthGenerator generator, int x, int z) throws IOException {
        GeoPoint at = generator.grid().tryBlockCentre(x, z);
        int tx = (int) ((at.longitude() + 180)*16384/360);
        int ty = (int) ((.5 - Math.log(Math.tan(Math.PI/4 + Math.toRadians(at.latitude())/2))/(2*Math.PI))*16384);
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) CityFixture.write(world, tx+i, ty+j, new byte[0]);
    }
}

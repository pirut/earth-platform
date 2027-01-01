package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.DoubleBinaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Rooms and front doors in the homes of streets-v4, from the outline to the finished cubes. */
class CityHomeTest {
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    /** Flat land with a fixed set of buildings and roads. */
    private static class Town implements CityPlan.Terrain {
        final List<Building> buildings = new ArrayList<>();
        final List<Road> roads = new ArrayList<>();
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CitySource.Features nearby(int x0, int z0, int width) { return new CitySource.Features(buildings, roads); }
        CityBuilding add(long id, int height, double... outline) {
            Building made = new Building(id, List.of(outline), height, 0, "");
            buildings.add(made);
            return new CityBuilding(made, 1234, this);
        }
        void road(double x, double z, double endX, double endZ, String kind) {
            roads.add(new Road(x, z, endX, endZ, kind, false, false, false, 0, 0, 0));
        }
    }

    private static double[] box(double x, double z, double w, double d) { return new double[]{x, z, x + w, z, x + w, z + d, x, z + d}; }

    private static double[] turned(double[] ring, int degrees) {
        double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
        double[] out = new double[ring.length];
        for (int i = 0; i < ring.length; i += 2) {
            out[i] = ring[i] * cos - ring[i + 1] * sin + .37;
            out[i + 1] = ring[i] * sin + ring[i + 1] * cos + .21;
        }
        return out;
    }

    /** The front door's lower half and the way it leads out, or null. */
    private record Front(int x, int z, Direction out) {
        static Front of(CityBuilding home) {
            Front found = null;
            for (int z = (int) Math.floor(home.minZ) - 1; z <= home.maxZ + 1; z++) for (int x = (int) Math.floor(home.minX) - 1; x <= home.maxX + 1; x++) {
                int cell = home.door().at(x, 0, 1, z);
                if (HomeCell.element(cell) != Element.DOOR) continue;
                assertNull(found, "one front door");
                assertTrue(HomeCell.frontDoor(cell));
                found = new Front(x, z, CityHome.compass(cell).getOpposite());
            }
            return found;
        }
    }

    @Test void homesArePickedByUseSizeAndStoreys() {
        for (CityUse use : List.of(CityUse.HOME, CityUse.UNKNOWN)) {
            assertTrue(CityHome.is(use, 60, 2, true));
            assertTrue(CityHome.is(use, 400, 2, true));
            assertTrue(CityHome.is(use, 150, 5, false), "a town house");
            assertFalse(CityHome.is(use, 20, 1, true), "a shed");
            assertFalse(CityHome.is(use, 300, 5, false), "a block of flats");
            assertFalse(CityHome.is(use, 150, 7, false));
        }
        // Two storeys with a shop are a shop, and six are still a town house.
        assertArrayEquals(new int[]{1, 1, 2, 2, 3, 4, 6}, java.util.stream.IntStream.of(3, 4, 7, 8, 11, 15, 22).map(CityHome::storeys).toArray());
        assertFalse(CityHome.is(CityUse.RETAIL, 100, CityHome.storeys(8), true));
        Town town = new Town();
        assertTrue(town.add(1, 22, box(0, 0, 10, 15)).home, "six storeys");
        assertFalse(town.add(2, 26, box(0, 0, 10, 15)).home, "seven storeys");
        assertTrue(CityHome.is(CityUse.RETAIL, 100, 3, false), "homes over a shop");
        assertFalse(CityHome.is(CityUse.RETAIL, 100, 2, true), "just a shop");
        for (CityUse use : CityUse.values()) if (!List.of(CityUse.HOME, CityUse.UNKNOWN, CityUse.RETAIL, CityUse.FOOD, CityUse.OFFICE).contains(use))
            assertFalse(CityHome.is(use, 100, 3, false), use.toString());
    }

    @Test void frontDoorsFaceTheStreetAndNeverAWallNextDoor() {
        for (int angle : new int[]{0, 15, 30, 45, 90, 180, 270}) {
            Town town = new Town();
            List<CityBuilding> row = new ArrayList<>();
            for (int i = 0; i < 5; i++) row.add(town.add(10 + i, 7, turned(box(i * 7, 0, 7, 11), angle)));
            // The street is in front, a path closer by runs behind the gardens.
            double[] street = turned(new double[]{-40, -9, 80, -9, -40, 17, 80, 17}, angle);
            town.road(street[0], street[1], street[2], street[3], "residential");
            town.road(street[4], street[5], street[6], street[7], "path");
            double ahead = Math.toRadians(angle - 90);
            for (CityBuilding home : row) {
                assertTrue(home.home);
                Front front = Front.of(home);
                assertNotNull(front, angle + " degrees");
                double towards = front.out.getStepX() * Math.cos(ahead) + front.out.getStepZ() * Math.sin(ahead);
                assertTrue(towards > .7, angle + " degrees, out to the " + front.out);
                int x = front.x + front.out.getStepX(), z = front.z + front.out.getStepZ();
                for (CityBuilding other : row) assertNull(other.column(x + .5, z + .5, 1), "the door opens into a wall");
                // The same door from close by, zoomed in and in the finest far level.
                var slice = home.sample(front.x + .5, front.z + .5, 1);
                for (int h = 1; h <= 2; h++) for (CitySampling view : CitySampling.values()) {
                    BlockState state = slice.state(home.bottom() + h, 1, view);
                    assertInstanceOf(DoorBlock.class, state.getBlock());
                    assertEquals(front.out.getOpposite(), state.getValue(DoorBlock.FACING));
                    assertEquals(h == 2, state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER);
                }
            }
        }
    }

    @Test void nothingIsPlannedWhereTwoFootprintsOverlap() {
        Town town = new Town();
        CityBuilding home = town.add(1, 7, box(0, 0, 12, 11));
        town.add(2, 7, box(9, 0, 9, 11));
        town.road(-40, -8, 60, -8, "residential");
        assertTrue(home.rooms().plan.furnished());
        for (int z = 0; z < 11; z++) for (int x = 9; x < 12; x++) assertFalse(home.rooms().plan.inside(x, z));
    }

    @Test void roomsStayUnderTheRoof() {
        int attics = 0, filled = 0;
        for (int height = 4; height <= 12; height++) for (int id = 0; id < 24; id++) {
            Town town = new Town();
            CityBuilding home = town.add(id, height, turned(box(0, 0, 12, 9 + id % 4), id * 7));
            town.road(-40, -14, 60, -14, "residential");
            if (!home.home || home.rooms().plan == null) continue;
            var plan = home.rooms().plan;
            int above = level(home, plan.floors());
            if (above + home.storey <= home.top) attics++;
            for (int z = -14; z < 26; z++) for (int x = -14; x < 26; x++) {
                var slice = home.sample(x + .5, z + .5, 1);
                if (slice == null) continue;
                if (plan.inside(x, z)) assertTrue(above <= Math.min(slice.roof(), slice.eave()), "a room reaches into the roof");
                // From the ceiling up nothing has changed but the empty space, which is dark and shut in, so it is filled.
                for (int y = above; y <= slice.roof(); y++) {
                    BlockState state = slice.state(y, 1, CitySampling.NEAR);
                    if (!slice.shell(y).isAir()) assertEquals(slice.shell(y), state);
                    else if (slice.inset() >= 1.05) {
                        assertTrue(state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), "a dark gap over the rooms: " + state);
                        filled++;
                    }
                }
            }
        }
        assertTrue(attics > 10, "pitched roofs must be part of this: " + attics);
        // The storeys take all the height there is, so there is no gap left to fill.
        assertEquals(0, filled);
    }

    /** Without a kit for its walls, as on a warm coast, a flat-roofed home had a row of glass right under its roof. */
    @Test void noWindowIsCutOffByAFlatRoof() {
        int homes = 0, glass = 0;
        for (int height : new int[]{5, 8, 9, 12, 13}) for (int id = 0; id < 120; id++) {
            CityBuilding home = new Town().add(id * 7L, height, box(0, 0, 11, 12));
            if (!home.home || home.rise > 0 || home.facade != null) continue;
            homes++;
            for (int z = 0; z < 12; z++) for (int x = 0; x < 11; x++) {
                var slice = home.sample(x + .5, z + .5, 1);
                if (slice == null || !slice.edge()) continue;
                assertFalse(slice.shell(slice.roof() - 1).is(home.glazing()), "glass right under the roof of " + height + " m");
                for (int y = home.bottom() + 1; y < slice.roof(); y++) if (slice.shell(y).is(home.glazing())) glass++;
            }
        }
        assertTrue(homes > 20 && glass > 1000, homes + " flat homes with " + glass + " panes");
    }

    @Test void aBugInThePlannerLeavesAPlainBuilding() {

        int[] asked = new int[1];
        Town broken = new Town() {
            @Override public CityRooms planRooms(CityBuilding building) {
                asked[0]++;
                throw new IllegalStateException("a bug");
            }
        };
        CityBuilding home = broken.add(1, 7, box(0, 0, 12, 11));
        assertNull(home.rooms().plan);
        assertNull(home.rooms().plan);
        assertEquals(1, asked[0], "not tried again for every block");
        var slice = home.sample(6.5, 5.5, 1);
        for (int y = home.bottom(); y <= home.top; y++) assertEquals(slice.shell(y), slice.state(y, 1, CitySampling.NEAR));

        Town blind = new Town() {
            @Override public CitySource.Features nearby(int x0, int z0, int width) { throw new IllegalStateException("a bug"); }
        };
        CityBuilding other = blind.add(2, 7, box(0, 0, 12, 11));
        assertFalse(other.door().any());
        assertNull(other.rooms().plan);
        assertNotNull(other.sample(6.5, 5.5, 1));

        Town waiting = new Town() {
            @Override public CitySource.Features nearby(int x0, int z0, int width) { throw new MissingTerrainException("No map yet"); }
        };
        CityBuilding later = waiting.add(3, 7, box(0, 0, 12, 11));
        assertThrowsExactly(MissingTerrainException.class, later::door);
        assertThrowsExactly(MissingTerrainException.class, later::rooms);
    }

    /** A terrace, a few houses at odd angles, a shop and a school, on two streets. */
    private static void writeVillage(Path save) throws Exception { writeVillage(save, false); }

    /** @param tall whether the terrace is of town houses, further from the street */
    private static void writeVillage(Path save, boolean tall) throws Exception {
        List<byte[]> layers = new ArrayList<>();
        for (int i = 0; i < 6; i++) layers.add(CityFixture.building(tall ? 11 + i % 3 * 3 : 6 + i, new int[]{30 + i*13, 40, 43 + i*13, 40, 43 + i*13, 62, 30 + i*13, 62}));
        for (int i = 0; i < 5; i++) {
            int x = 40 + i * 42, z = 140, a = 4 * i - 6;
            layers.add(CityFixture.building(4 + 2 * i, new int[]{x - 12, z - 9 - a, x + 12, z - 9 + a, x + 12 - a, z + 9 + a, x - 12 - a, z + 9 - a}));
        }
        layers.add(CityFixture.building(9, new int[]{150, 30, 220, 30, 220, 66, 150, 66}));
        layers.add(CityFixture.road("", "residential", 0, tall ? 19 : 26, 300, tall ? 19 : 26));
        layers.add(CityFixture.road("", "residential", 0, 112, 300, 112));
        layers.add(CityFixture.layer("landuse", 3, new String[]{"class", "residential"}, new int[]{0,0, 300,0, 300,300, 0,300}));
        layers.add(CityFixture.layer("poi", 1, new String[]{"class", "school", "subclass", "school"}, new int[]{180,50}));
        CityFixture.write(save, 8192, 8192, CityFixture.join(layers.toArray(byte[][]::new)));
        CityFixture.write(save, 8191, 8192, new byte[0]);
        CityFixture.write(save, 8192, 8191, new byte[0]);
        CityFixture.write(save, 8191, 8191, new byte[0]);
    }

    private record Cube(LevelChunkSection blocks, List<CompoundTag> tags) {}

    /** The cubes round a place, near or zoomed. */
    private static final class World {
        final CityEarthGenerator city;
        final Map<List<Integer>, Cube> cubes = new ConcurrentHashMap<>();
        World(CityEarthGenerator city) { this.city = city; }
        Cube near(List<Integer> at) {
            return cubes.computeIfAbsent(at, c -> {
                List<CompoundTag> tags = new ArrayList<>();
                return new Cube(city.generate(c.get(0), c.get(1), c.get(2), tags, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()), tags);
            });
        }
        BlockState at(int x, int y, int z) { return near(List.of(x >> 4, y >> 4, z >> 4)).blocks.getBlockState(x & 15, y & 15, z & 15); }
        boolean free(int x, int y, int z) {
            BlockState state = at(x, y, z);
            // A curtain stands flat against the wall, and leaves as much room as a person takes.
            return state.getBlock() instanceof DoorBlock || state.getBlock() instanceof CarpetBlock || state.getBlock() instanceof TrapDoorBlock && state.getValue(TrapDoorBlock.OPEN)
                    || state.getFluidState().isEmpty() && state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
        }
        boolean stand(int x, int y, int z) { return free(x, y, z) && free(x, y + 1, z) && !free(x, y - 1, z); }
        boolean stair(int x, int y, int z) { return at(x, y, z).getBlock() instanceof StairBlock; }
        /** Checks that every bed and door of a home has its other half, and counts the halves of beds. */
        int wholeBeds(CityBuilding home) {
            int beds = 0;
            for (int y = home.bottom(); y <= home.top; y++) for (int z = (int) Math.floor(home.minZ); z <= home.maxZ; z++) for (int x = (int) Math.floor(home.minX); x <= home.maxX; x++) {
                BlockState state = at(x, y, z);
                if (state.getBlock() instanceof BedBlock) {
                    boolean head = state.getValue(BedBlock.PART) == BedPart.HEAD;
                    Direction to = head ? state.getValue(BedBlock.FACING).getOpposite() : state.getValue(BedBlock.FACING);
                    assertEquals(state.setValue(BedBlock.PART, head ? BedPart.FOOT : BedPart.HEAD), at(x + to.getStepX(), y, z + to.getStepZ()));
                    beds++;
                } else if (state.getBlock() instanceof DoorBlock) {
                    boolean upper = state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER;
                    assertEquals(state.setValue(DoorBlock.HALF, upper ? DoubleBlockHalf.LOWER : DoubleBlockHalf.UPPER), at(x, y + (upper ? -1 : 1), z));
                }
            }
            return beds;
        }
        /** Every place that can be walked to from a block and back, with jumps of one block, no further than this. */
        Set<List<Integer>> wander(int x0, int y0, int z0, int far) {
            Set<List<Integer>> seen = new HashSet<>();
            ArrayDeque<List<Integer>> queue = new ArrayDeque<>();
            seen.add(List.of(x0, y0, z0));
            queue.add(List.of(x0, y0, z0));
            while (!queue.isEmpty()) {
                var at = queue.remove();
                int x = at.get(0), y = at.get(1), z = at.get(2);
                for (Direction side : Direction.Plane.HORIZONTAL) for (int ny = y - 1; ny <= y + 1; ny++) {
                    int nx = x + side.getStepX(), nz = z + side.getStepZ();
                    // A jump needs room over the head at its lower end, whichever way it goes.
                    if (Math.abs(nx - x0) > far || Math.abs(nz - z0) > far || !stand(nx, ny, nz)
                            || ny > y && !free(x, y + 2, z) || ny < y && !free(nx, y + 1, nz)) continue;
                    var next = List.of(nx, ny, nz);
                    if (seen.add(next)) queue.add(next);
                }
            }
            return seen;
        }
        /** Every place that can be walked to from a block, up and down stairs only. */
        Set<List<Integer>> walk(CityBuilding home, int x0, int y0, int z0) {
            Set<List<Integer>> seen = new HashSet<>();
            ArrayDeque<List<Integer>> queue = new ArrayDeque<>();
            seen.add(List.of(x0, y0, z0));
            queue.add(List.of(x0, y0, z0));
            while (!queue.isEmpty()) {
                var at = queue.remove();
                int x = at.get(0), y = at.get(1), z = at.get(2);
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    int nx = x + side.getStepX(), nz = z + side.getStepZ();
                    if (nx < home.minX - 1 || nx > home.maxX || nz < home.minZ - 1 || nz > home.maxZ) continue;
                    for (int ny = y - 1; ny <= y + 1; ny++) {
                        if (!stand(nx, ny, nz) || ny > y && !(stair(nx, y, nz) && free(x, y + 2, z)) || ny < y && !free(nx, y + 1, nz)) continue;
                        var next = List.of(nx, ny, nz);
                        if (seen.add(next)) queue.add(next);
                    }
                }
            }
            return seen;
        }
    }

    private static List<List<Integer>> villageCubes() {
        List<List<Integer>> out = new ArrayList<>();
        for (int cx = 0; cx <= 9; cx++) for (int cz = 0; cz <= 6; cz++) for (int cy = 3; cy <= 6; cy++) out.add(List.of(cx, cy, cz));
        return out;
    }

    @Test void aVillageCanBeLivedInWhicheverCubeComesFirst() throws Exception {
        writeVillage(save);
        try (var map = CityStyleFixtureTest.land()) {
            World world = new World(CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4));
            for (var cube : villageCubes()) world.near(cube);

            // Another run of the same world, with its cubes made in any order by several workers.
            World other = new World(CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4));
            List<List<Integer>> shuffled = villageCubes();
            Collections.shuffle(shuffled, new Random(5));
            try (var workers = Executors.newFixedThreadPool(4)) {
                List<Future<Cube>> made = new ArrayList<>();
                for (var cube : shuffled) made.add(workers.submit(() -> other.near(cube)));
                for (var cube : made) cube.get();
            }
            for (var cube : villageCubes()) {
                Cube a = world.near(cube), b = other.near(cube);
                for (int i = 0; i < 4096; i++) assertSame(a.blocks.getBlockState(i & 15, i >> 8, i >> 4 & 15), b.blocks.getBlockState(i & 15, i >> 8, i >> 4 & 15));
                assertEquals(new HashSet<>(a.tags), new HashSet<>(b.tags));
            }

            int homes = 0, furnished = 0, beds = 0, plain = 0;
            for (CityBuilding home : CityStyleFixtureTest.buildings(world.city)) {
                if (!home.home) {
                    plain++;
                    assertNull(home.rooms().plan);
                    continue;
                }
                homes++;
                var plan = home.rooms().plan;
                Front front = Front.of(home);
                assertNotNull(front, "home " + home.id);
                if (!plan.furnished()) continue;
                furnished++;
                assertInstanceOf(DoorBlock.class, world.at(front.x, home.bottom() + 1, front.z).getBlock());
                var reached = world.walk(home, front.x, home.bottom() + 1, front.z);
                for (int f = 0; f < plan.floors(); f++) {
                    int y = level(home, f) + 1, open = 0, got = 0;
                    for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                        if (plan.room(x, f, z) == null || !world.stand(x, y, z)) continue;
                        open++;
                        if (reached.contains(List.of(x, y, z))) got++;
                    }
                    assertTrue(open > 0 && got >= open * .9, "home " + home.id + " floor " + f + ": " + got + " of " + open);
                }
                beds += world.wholeBeds(home);
                for (int y = home.bottom(); y <= home.top; y++) for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                    BlockState state = world.at(x, y, z);
                    if (!state.hasBlockEntity()) continue;
                    int px = x, py = y, pz = z;
                    var tags = world.near(List.of(x >> 4, y >> 4, z >> 4)).tags.stream()
                            .filter(t -> t.getInt("x") == px && t.getInt("y") == py && t.getInt("z") == pz).toList();
                    assertEquals(1, tags.size(), state.toString());
                    assertFalse(tags.getFirst().contains("Items") || tags.getFirst().contains("LootTable"), "no loot");
                }
            }
            assertTrue(plain >= 1 && homes >= 10 && furnished >= 8 && beds >= 16, plain + " others, " + furnished + " of " + homes + " homes furnished, " + beds + " bed halves");
        }
    }

    @Test void onlyFrontDoorsShowFromAway() throws Exception {
        writeVillage(save);
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator before = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.HORIZON_V3);
            // The style's streets change the ground, seen from afar too. Here only the homes count.
            CityEarthGenerator after = CityStyleFixtureTest.withoutStreets(CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4));
            after.regionalRoofs = false;
            Map<BlockPos, BlockState> changed = new HashMap<>();
            for (var c : villageCubes()) after.generateZoom(c.get(0), c.get(1), c.get(2));
            // All others that people can enter have a door too, and storeys of four blocks.
            List<CityBuilding> homes = CityStyleFixtureTest.buildings(after).stream().filter(b -> b.home || b.entered).toList();
            int[] sills = {0};
            for (var c : villageCubes()) {
                LevelChunkSection a = before.generateZoom(c.get(0), c.get(1), c.get(2)), b = after.generateZoom(c.get(0), c.get(1), c.get(2));
                for (int i = 0; i < 4096; i++) if (a.getBlockState(i & 15, i >> 8, i >> 4 & 15) != b.getBlockState(i & 15, i >> 8, i >> 4 & 15)) {
                    int x = c.get(0) * 16 + (i & 15), y = c.get(1) * 16 + (i >> 8), z = c.get(2) * 16 + (i >> 4 & 15);
                    BlockState now = b.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                    // Storeys of a home are a block higher, and windows upstairs have a sill. That is all in the plain building, without its rooms.
                    if (homes.stream().anyMatch(home -> {
                        var column = home.column(x + .5, z + .5, 1);
                        return column != null && y > home.bottom() + 3 && y <= home.top && now == column.shell(y);
                    })) sills[0]++;
                    else changed.put(new BlockPos(x, y, z), now);
                }
            }
            World near = new World(after);
            Set<Block> doors = new HashSet<>();
            changed.forEach((pos, state) -> {
                int x = pos.getX(), z = pos.getZ();
                // Next door can have its floors at another height, and shares a wall.
                assertTrue(homes.stream().anyMatch(home -> {
                    // A bit of wall that closes a gap beside the door stands on a floor block of its own. The doorway of
                    // older styles, with a beam at height 3, is plain wall now.
                    int h = pos.getY() - home.bottom();
                    return home.column(x + .5, z + .5, 1) != null ? h >= 1 && h <= 3
                            : h <= 2 && home.sample(x + .5, z + .5, 1) != null;
                }), pos + " " + state + homes.stream().filter(b -> b.column(x + .5, z + .5, 1) != null).map(b -> " in home from " + b.bottom() + " to " + b.top + ", storeys of " + b.storey + ", " + b.wall + b.column(x + .5, z + .5, 1)).toList());
                // Rooms are for near cubes only, and so is their finish on the wall between two homes, where nobody outside sees it.
                if (homes.stream().noneMatch(home -> home.entered ? home.sample(x + .5, z + .5, 1) != null && !home.sample(x + .5, z + .5, 1).edge() : home.rooms().plan.inside(x, z) || home.sample(x + .5, z + .5, 1) != null && home.sample(x + .5, z + .5, 1).door() == 0
                        && HomeCell.element(home.rooms().plan.at(x, 0, pos.getY() - home.bottom(), z)) == Element.WALL))
                    assertSame(state, near.at(x, pos.getY(), z), "near and zoomed doors differ at " + pos);
                if (state.getBlock() instanceof DoorBlock) doors.add(state.getBlock());
            });
            assertFalse(doors.isEmpty());
            assertTrue(sills[0] > 0);
        }
    }

    /** The village on ground that rises by so much for every block east and south, or anything else. */
    private static EarthShorelineTest.SyntheticWorld ground(DoubleBinaryOperator height) throws Exception {
        return new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> height.applyAsDouble(x + 22264, z + 22264),
                (x, z) -> height.applyAsDouble(x + 22264, z + 22264) < 0 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP);
    }

    @Test void everyFrontDoorCanBeReachedFromTheStreetOnAnySlope() throws Exception {
        reach(false);
    }

    @Test void theRaisedDoorsOfTownHousesCanBeReachedToo() throws Exception {
        reach(true);
    }

    private void reach(boolean tall) throws Exception {
        writeVillage(save, tall);
        int doors = 0, steps = 0, lost = 0, storeys = 0, stoops = 0;
        for (double[] slope : new double[][]{{0, 0}, {.06, 0}, {0, .06}, {0, -.12}, {.12, .12}, {-.12, .06}, {0, .25}, {.25, 0}, {-.2, -.2}, {0, -.25}, {-.25, .1}})
            try (var map = ground((x, z) -> 80 + x * slope[0] + z * slope[1])) {
                CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
                if (tall) city.onlyFronts = CityFront.AMERICAN;
                World world = new World(city);
                for (int cx = 0; cx <= 9; cx++) for (int cz = 0; cz <= 6; cz++) city.generateZoom(cx, 5, cz);
                for (CityBuilding home : CityStyleFixtureTest.buildings(city)) {
                    if (!home.home) continue;
                    if (home.stoop() > 0) stoops++;
                    String name = "home " + home.id + " on " + slope[0] + ", " + slope[1];
                    Front front = Front.of(home);
                    if (front == null) {
                        lost++;
                        continue;
                    }
                    doors++;
                    CityHome.Porch porch = home.porch();
                    if (porch.built()) steps++;
                    for (int k = 0; porch.built() && k < porch.length(); k++)
                        assertSame(porch.block(k), world.at(porch.x(k), porch.y(k), porch.z(k)), name);
                    int hallX = front.x - front.out.getStepX(), hallZ = front.z - front.out.getStepZ(), y = home.bottom() + 1;
                    // From the street, not from the door: the way out has to be there as well.
                    var reached = world.wander(front.x, y, front.z, 40);
                    var street = reached.stream().filter(p -> city.carriageway(p.get(0), p.get(2)) && home.column(p.get(0) + .5, p.get(2) + .5, 1) == null)
                            .min(java.util.Comparator.comparingInt(p -> Math.abs(p.get(0) - front.x) + Math.abs(p.get(2) - front.z)));
                    assertTrue(street.isPresent(), name + " has no way to the street, " + porch.way() + " " + porch.length());
                    var back = world.wander(street.get().get(0), street.get().get(1), street.get().get(2), 60);
                    assertTrue(back.contains(List.of(hallX, y, hallZ)), name + " has no way from the street to the hall");
                    var plan = home.rooms().plan;
                    if (!plan.furnished()) continue;
                    // And on up the stairs, to nearly every block of every storey.
                    for (int f = 0; f < plan.floors(); f++) {
                        int feet = level(home, f) + 1, open = 0, got = 0;
                        for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                            if (plan.room(x, f, z) == null || !world.stand(x, feet, z)) continue;
                            open++;
                            if (back.contains(List.of(x, feet, z))) got++;
                        }
                        assertTrue(open > 0 && got >= open * .9, name + " storey " + f + ": from the street to " + got + " of " + open);
                        storeys++;
                    }
                }
            }
        System.out.println("Front doors on slopes: " + doors + ", " + stoops + " raised, " + steps + " with steps, " + lost + " homes without one");
        assertEquals(tall, stoops >= 4, stoops + " stoops");
        assertTrue(storeys > 100, "only " + storeys + " storeys walked to");
        assertTrue(doors >= 80 && steps >= 20 && lost <= doors / 20, doors + " doors, " + steps + " with steps, " + lost + " homes without one");
    }

    @Test void aPathLeadsFromTheDoorToTheStreet() throws Exception {
        int paths = 0, longest = 0;
        for (double slope : new double[] {0, .06, .03}) {
            writeVillage(save);
            // Houses so far back that a chunk can have the path alone.
            if (slope == .03) {
                List<byte[]> layers = new ArrayList<>(List.of(CityFixture.road("", "residential", 0, 26, 300, 26)));
                for (int i = 2; i < 8; i++) layers.add(CityFixture.building(8, new int[] {30 + i * 31, 67, 44 + i * 31, 67, 44 + i * 31, 79, 30 + i * 31, 79}));
                CityFixture.write(save, 8192, 8192, CityFixture.join(layers.toArray(byte[][]::new)));
            }
            try (var map = ground((x, z) -> 80 + x * slope)) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            World world = new World(city);
            for (int cx = 0; cx <= 14; cx++) for (int cz = 0; cz <= 11; cz++) city.generateZoom(cx, 5, cz);
            CityPlots plots = city.streets().plots;
            for (CityBuilding home : CityStyleFixtureTest.buildings(city)) {
                if (!home.home || home.porch().length() == 0) continue;
                var house = city.nearbyBuildings((int) home.minX, (int) home.minZ, 8).stream().filter(b -> b.id() == home.id).findFirst().orElseThrow();
                int[] path = plots.path(house, home);
                if (!plots.yard(house).path() || path.length == 0) continue;
                paths++;
                longest = Math.max(longest, path.length / 2);
                String name = "home " + home.id + " on " + slope;
                CityHome.Porch porch = home.porch();
                int px = porch.x(porch.length() - 1), pz = porch.z(porch.length() - 1);
                for (int k = 0; k < path.length; k += 2) {
                    int x = path[k], z = path[k + 1], foot = city.footing(x, z);
                    assertEquals(1, Math.abs(x - px) + Math.abs(z - pz), name + " goes on block by block");
                    if (k > 0) assertTrue(Math.abs(foot - city.footing(px, pz)) <= 2, name + " has no step over a block");
                    var block = world.at(x, foot + 1 >> 1, z).getBlock();
                    assertTrue(Set.of(net.minecraft.world.level.block.Blocks.GRAVEL, net.minecraft.world.level.block.Blocks.SMOOTH_STONE, net.minecraft.world.level.block.Blocks.SMOOTH_STONE_SLAB).contains(block), name + " at " + x + ", " + z + ": " + block);
                    // A tree that looks for a place asks for the one column, and has to see the path too.
                    var features = city.nearby(x & ~15, z & ~15, 16);
                    assertNotNull(CityPlan.placementCell(x, z, city, features, f -> city.building(f, 0)), name + " at " + x + ", " + z);
                    px = x;
                    pz = z;
                }
                boolean street = false;
                for (Direction side : Direction.Plane.HORIZONTAL) street |= plots.street(px + side.getStepX(), pz + side.getStepZ());
                assertTrue(street, name + " ends at the street");
            }
        }
        }
        assertTrue(paths >= 16 && longest > 16, paths + " paths of up to " + longest);
    }

    @Test void nothingIsCutInTwoByAPartHigherUp() throws Exception {
        // Three equal houses. A part that starts a storey up stands on a corner of the second, and high over the third.
        List<byte[]> layers = new ArrayList<>();
        for (int i = 0; i < 3; i++) layers.add(CityFixture.building(8, new int[]{30 + i * 50, 40, 56 + i * 50, 40, 56 + i * 50, 62, 30 + i * 50, 62}));
        layers.add(CityFixture.building(14, 3, new int[][]{{94, 50, 118, 50, 118, 76, 94, 76}}));
        layers.add(CityFixture.building(30, 20, new int[][]{{144, 50, 168, 50, 168, 76, 144, 76}}));
        layers.add(CityFixture.road("", "residential", 0, 26, 300, 26));
        CityFixture.write(save, 8192, 8192, CityFixture.join(layers.toArray(byte[][]::new)));
        for (int[] other : new int[][]{{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            World world = new World(city);
            for (int cx = 0; cx <= 7; cx++) for (int cz = 0; cz <= 3; cz++) world.near(List.of(cx, 5, cz));
            List<CityBuilding> all = CityStyleFixtureTest.buildings(city), parts = all.stream().filter(b -> b.ground < b.bottom()).toList();
            assertEquals(2, parts.size());
            int homes = 0, beds = 0, covered = 0;
            for (CityBuilding home : all) {
                if (!home.home) continue;
                homes++;
                assertTrue(home.rooms().plan.furnished());
                beds += world.wholeBeds(home);
                for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                    int px = x, pz = z;
                    if (parts.stream().anyMatch(part -> part.bottom() <= home.top && part.column(px + .5, pz + .5, 1) != null)) {
                        covered++;
                        assertFalse(home.rooms().plan.inside(x, z), "a room under a part that cuts through it");
                    }
                }
            }
            assertTrue(homes == 3 && beds >= 6 && covered > 10, homes + " homes, " + beds + " bed halves, " + covered + " columns covered");
        }
    }

    @Test void aHomeOnTheShoreIsWholeOrPlain() throws Exception {
        List<byte[]> layers = new ArrayList<>();
        for (int i = 0; i < 6; i++) layers.add(CityFixture.building(8, new int[]{30 + i * 40, 40, 56 + i * 40, 40, 56 + i * 40, 62, 30 + i * 40, 62}));
        layers.add(CityFixture.road("", "residential", 0, 26, 300, 26));
        CityFixture.write(save, 8192, 8192, CityFixture.join(layers.toArray(byte[][]::new)));
        for (int[] other : new int[][]{{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        int plain = 0, furnished = 0;
        // The sea floor falls away to the south, further from the street or right through the houses; in the last the land is a steep bank.
        for (int run = 0; run < 5; run++) {
            int edge = new int[]{28, 32, 35, 40, 0}[run];
            try (var map = ground(edge > 0 ? (x, z) -> Math.clamp((edge - z) * 1.5, -12, 6) : (x, z) -> 20 + Math.clamp((z - 30) * 1.5, 0, 16))) {
                CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
                World world = new World(city);
                for (int cx = 0; cx <= 9; cx++) for (int cz = 0; cz <= 2; cz++) city.generateZoom(cx, 4, cz);
                for (CityBuilding home : CityStyleFixtureTest.buildings(city)) {
                    if (!home.home) continue;
                    var plan = home.rooms().plan;
                    world.wholeBeds(home);
                    if (plan == null) {
                        plain++;
                        continue;
                    }
                    if (plan.furnished()) furnished++;
                    for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                        var column = home.column(x + .5, z + .5, 1);
                        if (column == null || !plan.inside(x, z)) continue;
                        assertTrue(city.water(x, z) <= city.land(x, z) + 2, "a room in deep water");
                        assertTrue(column.roof() >= city.land(x, z), "a room under the ground");
                    }
                }
            }
        }
        System.out.println("Homes on the shore: " + furnished + " furnished, " + plain + " not");
        assertTrue(plain >= 5 && furnished >= 5, furnished + " furnished, " + plain + " not");
    }

    @Test void aHomeOnATileEdgeIsTheSameWhicheverSideComesFirst() throws Exception {
        // A long house and a slanted one, both whole in the western tile and cut at the overlap of the eastern one; one the other
        // way round; and one so long that neither tile has all of it.
        CityFixture.write(save, 8191, 8192, CityFixture.join(
                CityFixture.building(8, new int[]{4012, 40, 4080, 40, 4080, 57, 4012, 57}),
                CityFixture.building(9, new int[]{4028, 100, 4118, 118, 4116, 130, 4026, 112}),
                CityFixture.building(8, new int[]{4090, 160, 4160, 160, 4160, 174, 4090, 174}),
                CityFixture.building(10, new int[]{4020, 220, 4160, 220, 4160, 228, 4020, 228}),
                CityFixture.road("", "residential", 3900, 30, 4160, 30), CityFixture.road("", "residential", 3900, 90, 4160, 90),
                CityFixture.road("", "residential", 3900, 150, 4160, 150), CityFixture.road("", "residential", 3900, 212, 4160, 212)));
        byte[] east = CityFixture.join(
                CityFixture.building(8, new int[]{-64, 40, -16, 40, -16, 57, -64, 57}),
                CityFixture.building(9, new int[]{-64, 101, 22, 118, 20, 130, -64, 113}),
                CityFixture.building(8, new int[]{-6, 160, 70, 160, 70, 174, -6, 174}),
                CityFixture.building(10, new int[]{-64, 220, 70, 220, 70, 228, -64, 228}),
                CityFixture.road("", "residential", -64, 30, 300, 30), CityFixture.road("", "residential", -64, 90, 300, 90),
                CityFixture.road("", "residential", -64, 150, 300, 150), CityFixture.road("", "residential", -64, 212, 300, 212));
        CityFixture.write(save, 8192, 8192, east);
        CityFixture.write(save, 8191, 8191, new byte[0]);
        CityFixture.write(save, 8192, 8191, new byte[0]);
        // The same once more with the eastern tile from a later edition of the map.
        for (String edition : new String[]{null, "20260401_000000_pt"}) {
        if (edition != null) CityFixture.write(save, 8192, 8192, east, edition);
        List<List<Integer>> eastwards = new ArrayList<>();
        for (int cx = -5; cx <= 4; cx++) for (int cz = 0; cz <= 9; cz++) for (int cy = 4; cy <= 5; cy++) eastwards.add(List.of(cx, cy, cz));
        try (var map = ground((x, z) -> 16)) {
            List<World> runs = new ArrayList<>();
            for (int run = 0; run < 4; run++) {
                World world = new World(CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4));
                runs.add(world);
                List<List<Integer>> order = new ArrayList<>(eastwards);
                if (run == 1) Collections.reverse(order);
                if (run > 1) Collections.shuffle(order, new Random(run));
                try (var workers = Executors.newFixedThreadPool(run < 2 ? 1 : 4)) {
                    List<Future<Cube>> made = new ArrayList<>();
                    for (var cube : order) made.add(workers.submit(() -> world.near(cube)));
                    for (var cube : made) cube.get();
                }
            }
            World first = runs.getFirst();
            List<CityBuilding> homes = CityStyleFixtureTest.buildings(first.city).stream().filter(b -> b.home).toList();
            assertEquals(4, homes.size(), () -> "each house once: " + homes.stream().map(b -> b.minX + "," + b.minZ + " to " + b.maxX + "," + b.maxZ).toList());
            assertTrue(homes.stream().filter(b -> b.rooms().plan.furnished()).count() >= 2);
            for (World other : runs.subList(1, runs.size())) for (var cube : eastwards) {
                Cube a = first.near(cube), b = other.near(cube);
                for (int i = 0; i < 4096; i++) assertSame(a.blocks.getBlockState(i & 15, i >> 8, i >> 4 & 15), b.blocks.getBlockState(i & 15, i >> 8, i >> 4 & 15), "cube " + cube);
                assertEquals(new HashSet<>(a.tags), new HashSet<>(b.tags));
            }
        }
        }
    }

    @Test void whatIsOutsideAHomesWallsIsThereAcrossChunkEdges() throws Exception {
        // Slanted houses whose doors and closing walls lie about the edge of a 64-block square of the map, where a chunk's own list of buildings ends.
        List<byte[]> layers = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            int x = 86 + i % 6 + (i > 11 ? 107 : 0), z = 40 + i * 42;
            layers.add(CityFixture.building(8, new int[]{x - 16, z - 6, x + 10, z - 12, x + 16, z + 8, x - 10, z + 14}));
        }
        layers.add(CityFixture.road("", "residential", 128, 0, 128, 560));
        layers.add(CityFixture.road("", "residential", 235, 540, 235, 1100));
        CityFixture.write(save, 8192, 8192, CityFixture.join(layers.toArray(byte[][]::new)));
        for (int[] other : new int[][]{{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        int across = 0, walls = 0, steps = 0;
        // Closing walls stand on level ground, steps on a slope.
        for (double slope : new double[]{0, .3}) try (var map = ground((x, z) -> 80 - x * slope)) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            World world = new World(city);
            for (int cx = 2; cx <= 9; cx++) for (int cz = 0; cz <= 41; cz++) city.generateZoom(cx, 7, cz);
            for (CityBuilding home : CityStyleFixtureTest.buildings(city)) {
                if (!home.home) continue;
                for (int z = (int) home.minZ - 2; z <= home.maxZ + 2; z++) for (int x = (int) home.minX - 2; x <= home.maxX + 2; x++) {
                    var column = home.sample(x + .5, z + .5, 1);
                    if (column == null || home.column(x + .5, z + .5, 1) != null) continue;
                    walls++;
                    if (x >> 6 > (int) Math.floor(home.maxX) >> 6) across++;
                    assertSame(column.shell(home.bottom() + 1), world.at(x, home.bottom() + 1, z), "beside the door of " + home.id);
                }
                CityHome.Porch porch = home.porch();
                for (int k = 0; porch.built() && k < porch.length(); k++) {
                    steps++;
                    if (porch.x(k) >> 6 > (int) Math.floor(home.maxX) >> 6) across++;
                    assertSame(porch.block(k), world.at(porch.x(k), porch.y(k), porch.z(k)), "steps of " + home.id);
                }
            }
        }
        System.out.println("Outside the walls: " + walls + " closing walls, " + steps + " steps, " + across + " blocks over an edge");
        assertTrue(across >= 5 && walls > 0 && steps > 20, across + " over an edge, " + walls + " walls, " + steps + " steps");
    }

    /** The blocks of a town's chunks, each planned once. */
    private static final class Blocks {
        final Town town;
        final Map<Long, CityBuilding> made = new HashMap<>();
        final Map<List<Integer>, CityPlan> plans = new HashMap<>();
        Blocks(Town town) { this.town = town; }
        CityBuilding of(Building b) { return made.computeIfAbsent(b.id(), id -> new CityBuilding(b, 1234, town)); }
        CityPlan.Cell cell(int x, int z) {
            return plans.computeIfAbsent(List.of(x >> 4, z >> 4), c -> CityPlan.build(c.get(0) * 16, c.get(1) * 16, 1, town,
                    new CitySource.Features(town.buildings, town.roads), this::of)).cells[(z & 15) * 16 + (x & 15)];
        }
        BlockState at(int x, int y, int z) {
            var cell = cell(x, z);
            return cell == null ? null : cell.state(y, 1, CitySampling.NEAR);
        }
    }

    @Test void stepsStayUnderAnOverhangHighEnoughToWalkUnder() {
        for (int base = 3; base <= 9; base++) {
            Town town = new Town() {
                // The street lies two blocks lower than the house.
                @Override public int land(int x, int z) { return z < 0 ? 62 : 64; }
            };
            town.add(1, 7, box(0, 0, 12, 11));
            Building part = new Building(2, List.of(box(-6, -6, 24, 5.9)), 20, base, "");
            town.buildings.add(part);
            town.road(-40, -14, 60, -14, "residential");
            Blocks blocks = new Blocks(town);
            CityHome.Porch porch = blocks.of(home(town)).porch();
            // The part starts at 62 + base. Under 68 it is in the way of the door, and no steps are planned there.
            if (62 + base < 68) {
                assertFalse(porch.built() && porch.z(0) < 0, "steps under a part at " + (62 + base));
                continue;
            }
            assertTrue(porch.built() && porch.z(0) == -1, "a part at " + (62 + base) + " leaves room for steps");
            for (int k = 0; k < porch.length(); k++) {
                int x = porch.x(k), z = porch.z(k);
                assertSame(porch.block(k), blocks.at(x, porch.y(k), z), "step " + k + " under a part at " + (62 + base));
                for (int h = 1; h <= 3; h++) assertTrue(blocks.at(x, porch.y(k) + h, z).isAir());
                assertFalse(blocks.at(x, 62 + base, z).isAir(), "the part is still there");
                assertTrue(blocks.cell(x, z).top() >= 62 + base + 1);
            }
        }
    }

    @Test void lowerStepsLeadUnderWhatALevelWayInCannot() {
        Town town = new Town() {
            @Override public int land(int x, int z) { return x >= 0 && x < 12 && z >= 0 && z < 11 ? 64 : 61; }
        };
        town.add(1, 7, box(0, 0, 12, 11));
        // It starts three blocks over the floor, from the second step on.
        town.buildings.add(new Building(2, List.of(box(-6, -6, 24, 4.9)), 20, 6, ""));
        town.road(-40, -14, 60, -14, "residential");
        Blocks blocks = new Blocks(town);
        CityHome.Porch porch = blocks.of(home(town)).porch();
        assertTrue(porch.way() == CityHome.Way.DOWN && porch.z(0) == -1 && porch.length() > 1, porch.way() + " " + porch.length() + " at " + porch.z(0));
        for (int k = 0; k < porch.length(); k++) {
            assertSame(porch.block(k), blocks.at(porch.x(k), porch.y(k), porch.z(k)));
            for (int h = 1; h <= 3; h++) assertTrue(blocks.at(porch.x(k), porch.y(k) + h, porch.z(k)).isAir());
            if (k > 0) assertFalse(blocks.at(porch.x(k), 67, porch.z(k)).isAir(), "nothing hangs over step " + k);
        }
    }

    @Test void theWayOnFromADoorIsHighEnoughToo() {
        // Open ground before the house, one or two blocks deep, and buildings on stilts round it: too low to walk under, or high enough.
        for (int deep = 1; deep <= 2; deep++) for (int base : new int[]{3, 9}) {
            Town town = new Town();
            town.add(1, 7, box(0, 0, 9, 11));
            town.buildings.add(new Building(2, List.of(box(-20, -10, 49, 9.9 - deep)), 20, base, ""));
            town.buildings.add(new Building(3, List.of(box(-20, -deep - .1, 19.9, deep + .1)), 20, base, ""));
            town.buildings.add(new Building(4, List.of(box(9.1, -deep - .1, 19.9, deep + .1)), 20, base, ""));
            town.road(-40, -14, 60, -14, "residential");
            Front front = Front.of(new CityBuilding(home(town), 1234, town));
            assertNotNull(front);
            assertEquals(base == 9, front.z + front.out.getStepZ() == -1, "a door to a yard " + deep + " deep, under " + base);
        }
        // Open to both sides, but straight on people would hit their heads.
        Town town = new Town();
        town.add(1, 7, box(0, 0, 9, 11));
        town.buildings.add(new Building(2, List.of(box(-20, -10, 49, 8.9)), 20, 3, ""));
        town.road(-40, -14, 60, -14, "residential");
        Front front = Front.of(new CityBuilding(home(town), 1234, town));
        assertTrue(front == null || front.z + front.out.getStepZ() != -1);
    }

    private static Building home(Town town) { return town.buildings.getFirst(); }

    /** Whole towns hardly ever bring the two together, so the steps are put there by hand. */
    @Test void stepsWinOverTheWallBesideTheDoorNextDoor() throws Exception {
        int[] crossed = new int[4];
        // An ordinary house, one of three blocks, steps far below the wall, and a level way in that gives in to a road.
        for (int run = 0; run < 4; run++) for (int angle = 4; angle < 90; angle += 3) {
            int step = run == 2 ? 60 : run == 3 ? 64 : 65;
            Town town = new Town();
            town.add(1, run == 1 ? 3 : 7, turned(box(0, 0, 11, 9), angle));
            double[] street = turned(new double[]{-40, -9, 60, -9}, angle);
            town.road(street[0], street[1], street[2], street[3], "residential");
            CityBuilding home = new Blocks(town).of(home(town));
            for (int z = (int) home.minZ - 2; z <= home.maxZ + 2; z++) for (int x = (int) home.minX - 2; x <= home.maxX + 2; x++) {
                var wall = home.sample(x + .5, z + .5, 1);
                if (wall == null || !wall.closing()) continue;
                Town two = new Town();
                two.buildings.addAll(town.buildings);
                two.roads.addAll(town.roads);
                two.add(2, 7, box(x - 14, z - 14, 12, 12));
                if (run == 3) two.road(x + .5, z + .5, x + .5, z - 30, "residential");
                Blocks blocks = new Blocks(two), before = new Blocks(two);
                // The second house can send the first one's door elsewhere.
                wall = before.of(two.buildings.get(0)).sample(x + .5, z + .5, 1);
                if (wall == null || !wall.closing()) continue;
                CityBuilding next = blocks.of(two.buildings.get(1));
                CityHome.Porch porch = new CityHome.Porch(next, x, z, Direction.NORTH, run == 3 ? CityHome.Way.LEVEL : CityHome.Way.DOWN, new int[]{step});
                var entrance = CityBuilding.class.getDeclaredField("entrance");
                entrance.setAccessible(true);
                entrance.set(next, new CityHome.Front(next.door(), porch, next.front().loft()));
                assertSame(wall.shell(65), before.at(x, 65, z), "the wall stands without the steps");
                crossed[run]++;
                if (run == 3) {
                    for (int y = 64; y <= 67; y++) assertSame(before.at(x, y, z), blocks.at(x, y, z), "a hole beside the door for steps that did not stay");
                    continue;
                }
                assertSame(porch.block(0), blocks.at(x, step, z), "a step lost to the wall next door, run " + run);
                for (int h = 1; h <= 3; h++) assertTrue(blocks.at(x, step + h, z).isAir());
            }
        }
        assertTrue(java.util.Arrays.stream(crossed).allMatch(n -> n > 3), "only " + java.util.Arrays.toString(crossed));
    }

    @Test void aRaisedDeckNeverCutsThroughFurnishedRooms() throws Exception {
        // A town house of three storeys with a road five blocks up right through it, and the same house beside it.
        CityFixture.write(save, 8192, 8192, CityFixture.join(
                CityFixture.building(11, new int[]{40, 40, 66, 40, 66, 62, 40, 62}),
                CityFixture.building(11, new int[]{140, 40, 166, 40, 166, 62, 140, 62}),
                CityFixture.road("bridge", "primary", 53, -60, 53, 300),
                CityFixture.road("", "residential", 0, 26, 300, 26)));
        for (int[] other : new int[][]{{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        try (var map = ground((x, z) -> 16)) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            World world = new World(city);
            for (int cx = 0; cx <= 7; cx++) for (int cz = 0; cz <= 3; cz++) world.near(List.of(cx, 5, cz));
            List<CityBuilding> homes = CityStyleFixtureTest.buildings(city).stream().filter(b -> b.home).toList();
            assertEquals(2, homes.size());
            for (CityBuilding home : homes) if (home.minX < 50) {
                assertNull(home.rooms().plan, "rooms with a road through them");
                assertEquals(0, world.wholeBeds(home));
            } else assertTrue(home.rooms().plan.furnished());
        }
    }

    @Test void stepsOnTheShoreStandOnSomething() throws Exception {
        // A house on a quay, which is laid up to four blocks lower than the ground was. The houses round it leave only its side wall by the water free.
        CityFixture.write(save, 8192, 8192, CityFixture.join(
                CityFixture.building(8, new int[]{100, 70, 126, 70, 126, 98, 100, 98}),
                CityFixture.building(8, new int[]{70, 48, 156, 48, 156, 70, 70, 70}),
                CityFixture.building(8, new int[]{126, 70, 156, 70, 156, 98, 126, 98}),
                CityFixture.building(8, new int[]{70, 70, 100, 70, 100, 93, 70, 93}),
                CityFixture.layer("water", 3, new String[]{"class", "ocean"}, new int[]{0, 98, 340, 98, 340, 140, 0, 140}),
                CityFixture.road("", "residential", 0, 40, 340, 40)));
        for (int[] other : new int[][]{{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        int steps = 0, dug = 0;
        for (int height = 3; height <= 6; height++) {
            int h = height;
            try (var map = ground((x, z) -> h)) {
                CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
                World world = new World(city);
                for (int cx = 1; cx <= 6; cx++) for (int cz = 1; cz <= 4; cz++) city.generateZoom(cx, 4, cz);
                for (CityBuilding home : CityStyleFixtureTest.buildings(city)) {
                    CityHome.Porch porch = home.home ? home.porch() : CityHome.Porch.NONE;
                    for (int k = 0; porch.built() && k < porch.length(); k++) {
                        int x = porch.x(k), y = porch.y(k), z = porch.z(k), foot = city.footing(x, z) >> 1;
                        steps++;
                        assertSame(porch.block(k), world.at(x, y, z));
                        if (foot < y - 1 && city.land(x, z) > foot) dug++;
                        for (int below = y - 1; below > y - 6; below--) assertFalse(world.free(x, below, z), "a step at " + y + " over a gap at " + below);
                        assertTrue(city.skyTopY(x, z) >= y, "the light would think the step is not there");
                    }
                }
            }
        }
        assertTrue(steps > 0 && dug > 0, steps + " steps, " + dug + " over ground dug away");
    }

    @Test void aSlabRightOutsideADoorIsNoReasonToDig() {
        Town town = new Town() {
            // A lane along the front wall, half a block over the floor.
            @Override public int land(int x, int z) { return 64; }
            @Override public int footing(int x, int z) { return z < 0 ? 129 : 128; }
            @Override public boolean carriageway(int x, int z) { return z < 0 && z > -7; }
        };
        CityBuilding home = town.add(1, 7, box(0, 0, 12, 11));
        town.add(2, 7, box(-12, 0, 12, 24));
        town.add(3, 7, box(12, 0, 12, 24));
        town.add(4, 7, box(0, 11, 12, 11));
        town.road(-40, -4, 60, -4, "residential");
        assertEquals(64, home.bottom());
        assertTrue(home.door().any(), "no front door");
        assertEquals(CityHome.Way.LEVEL, home.porch().way());
        assertEquals(64, home.porch().y(0));
    }

    @Test void noHoleIsDugInALaneAndStepsOnlyWhereNothingElseWillDo() {
        for (boolean closed : new boolean[]{false, true}) for (int street : new int[]{65, 62}) {
            Town town = new Town() {
                // The lane runs along the front wall, higher or lower than the floor. The far side of it is one block up from the near one.
                @Override public int land(int x, int z) { return z >= 0 ? 64 : street == 62 && z < -1 ? 63 : street; }
                @Override public boolean carriageway(int x, int z) { return z < 0 && z > -7; }
            };
            CityBuilding home = town.add(1, 7, box(0, 0, 12, 11));
            if (closed) {
                town.add(2, 7, box(-12, 0, 12, 24));
                town.add(3, 7, box(12, 0, 12, 24));
                town.add(4, 7, box(0, 11, 12, 11));
            }
            town.road(-40, -4, 60, -4, "residential");
            CityHome.Porch porch = home.porch();
            String name = (closed ? "closed in" : "open") + ", street at " + street;
            boolean inLane = porch.built() && porch.z(0) < 0;
            if (closed && street == 62) assertTrue(inLane && porch.y(0) == 64, name + ": a step is the only way in");
            else assertFalse(inLane, name);
            assertEquals(!closed || street == 62, home.door().any(), name);
        }
    }

    @Test void noCutIsDugBesideAPool() throws Exception {
        for (boolean pool : new boolean[]{false, true}) {
            Town town = new Town() {
                @Override public int land(int x, int z) { return x >= 0 && x < 12 && z >= 0 && z < 11 ? 64 : 65; }
                // Natural water there is none; a mapped pool lies right along the front of the house.
                @Override public int standingWater(int x, int z) { return pool && z == -1 ? 65 : -100; }
            };
            CityBuilding home = town.add(1, 7, box(0, 0, 12, 11));
            town.road(-40, -14, 60, -14, "residential");
            CityHome.Porch porch = home.porch();
            assertEquals(!pool, porch.built() && porch.z(0) == -1, (pool ? "with" : "without") + " a pool: " + porch.way() + " " + porch.length() + " at " + porch.x(0) + ", " + porch.z(0));
            assertTrue(home.door().any());
        }
        CityFixture.write(save, 8192, 8192, CityFixture.join(
                CityFixture.building(8, new int[]{40, 40, 66, 40, 66, 62, 40, 62}),
                CityFixture.layer("water", 3, new String[]{"class", "swimming_pool"}, new int[]{80, 40, 110, 40, 110, 70, 80, 70})));
        for (int[] other : new int[][]{{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        try (var map = ground((x, z) -> 16)) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            int x = 56, z = 32;
            assertTrue(city.water(x, z) < city.land(x, z), "no water of nature's");
            assertEquals(city.land(x, z) - 1, city.standingWater(x, z));
            assertTrue(city.standingWater(40, 32) < city.land(40, 32));
        }
    }

    @Test void wallsBetweenHomesHaveTheFinishOfTheRooms() {
        Town town = new Town();
        for (int i = 0; i < 4; i++) town.add(1 + i, 8, box(i * 7, 0, 7, 12));
        town.road(-40, -8, 60, -8, "residential");
        Blocks blocks = new Blocks(town);
        int inner = 0, outer = 0;
        for (Building b : town.buildings) {
            CityBuilding home = blocks.of(b);
            assertTrue(home.rooms().plan.furnished());
            for (int z = 0; z < 12; z++) for (int x = (int) home.minX; x < home.maxX; x++) {
                var slice = home.sample(x + .5, z + .5, 1);
                if (home.rooms().plan.inside(x, z) || slice.door() != 0) continue;
                boolean seen = z == 0 || z == 11 || x == 0 || x == 27;
                for (int h = 1; h < home.storey; h++) {
                    BlockState shell = slice.shell(home.bottom() + h), state = slice.state(home.bottom() + h, 1, CitySampling.NEAR);
                    // Nothing changes on a block that anybody can see from the street.
                    if (seen) {
                        assertEquals(shell, state, "the outside changed at " + x + ", " + z);
                        outer++;
                    } else if (state != shell) inner++;
                }
                assertEquals(slice.shell(home.bottom()), slice.state(home.bottom(), 1, CitySampling.NEAR));
                assertEquals(slice.shell(home.top), slice.state(home.top, 1, CitySampling.NEAR));
            }
        }
        assertTrue(inner > 40 && outer > 40, inner + " blocks between homes, " + outer + " outside");
    }

    @Test void columnsWorkedOutForTheDoorAreTheOnesThatAreBuilt() {
        for (int angle : new int[]{0, 20, 45}) {
            Town town = new Town();
            Building made = home(town, angle);
            CityBuilding fresh = new CityBuilding(made, 1234, town), used = new CityBuilding(made, 1234, town);
            used.door();
            for (int z = -14; z < 30; z++) for (int x = -14; x < 30; x++) {
                var a = fresh.column(x + .5, z + .5, 1);
                var b = used.sample(x + .5, z + .5, 1);
                if (a == null || b == null) {
                    assertTrue(a == null && (b == null || b.closing()));
                    continue;
                }
                assertFalse(b.closing());
                assertEquals(List.of(a.roof(), a.eave(), a.wall(), a.edge(), a.inset(), a.face()), List.of(b.roof(), b.eave(), b.wall(), b.edge(), b.inset(), b.face()));
            }
        }
    }

    @Test void windowsOfHomesHaveASillAndShopsHaveNone() {
        int sills = 0, shops = 0;
        // Low houses, town houses on both storey heights, and the same with a shop downstairs.
        for (CityUse use : List.of(CityUse.HOME, CityUse.RETAIL)) for (int height : new int[]{7, 11, 15, 18}) for (int id = 1; id <= 8; id++) {
            Town town = new Town();
            Building made = new Building(id, List.of(box(0, 0, 11, 13)), height, 0, "", null, use);
            town.buildings.add(made);
            town.road(-40, -9, 60, -9, "residential");
            CityBuilding home = new CityBuilding(made, 1234, town);
            if (!home.home) continue;
            int low = 0, high = 0, upper = 0;
            for (int z = 0; z < 13; z++) for (int x = 0; x < 11; x++) {
                var slice = home.sample(x + .5, z + .5, 1);
                if (!slice.edge()) continue;
                for (int floor = 0; home.bottom() + (floor + 1) * home.storey < home.top - 1; floor++) for (int h = 1; h < home.storey; h++) {
                    int y = home.bottom() + floor * home.storey + h;
                    boolean glass = slice.state(y, 1, CitySampling.NEAR).is(home.glazing());
                    // The rooms change nothing about it, and nor does looking from far away at full size.
                    assertEquals(glass, slice.shell(y).is(home.glazing()));
                    if (!glass) continue;
                    // Under low eaves this block is the whole window.
                    if (h == 1 && y + 2 < slice.eave()) { if (floor == 0) low++; else upper++; } else high++;
                }
            }
            assertTrue(low + high > 0, "windows");
            assertEquals(0, upper, "glass down to the floor upstairs");
            if (use == CityUse.RETAIL) shops += low;
            else {
                assertEquals(0, low, "a home of " + height + " m with a shop front");
                sills++;
            }
        }
        assertTrue(sills > 20 && shops > 50, sills + " homes, " + shops + " blocks of shop window");
    }

    /** No hole in any floor but the one the stairs come up through, whatever the outline and the angle of the walls. */
    @Test void everyStoreyHasAWholeFloor() {
        double[][] outlines = {box(0, 0, 11, 13), box(0, 0, 7, 12), box(0, 0, 18, 9), {0, 0, 16, 0, 16, 8, 9, 8, 9, 15, 0, 15}, {0, 0, 14, 2, 13, 13, -1, 11}};
        int homes = 0, floors = 0, stairs = 0;
        for (double[] outline : outlines) for (int angle : new int[]{0, 13, 30, 45, 71, 90}) for (int height : new int[]{4, 7, 11, 15}) {
            Town town = new Town();
            CityBuilding home = town.add(homes + 1, height, turned(outline, angle));
            town.road(-60, -30, 60, -30, "residential");
            if (!home.home) continue;
            homes++;
            var plan = home.rooms().plan;
            for (int z = (int) Math.floor(home.minZ); z <= home.maxZ; z++) for (int x = (int) Math.floor(home.minX); x <= home.maxX; x++) {
                var slice = home.sample(x + .5, z + .5, 1);
                if (slice == null || slice.closing()) continue;
                // The highest storey can be a block higher or lower than the others, and has a ceiling too.
                for (int f = 0; f <= (plan == null ? 0 : plan.floors()) && (plan == null ? home.bottom() : level(home, f)) < slice.roof(); f++) {
                    BlockState state = slice.state(plan == null ? home.bottom() : level(home, f), 1, CitySampling.NEAR);
                    if (plan != null && f < plan.floors() && HomeCell.element(plan.at(x, f, 0, z)) == Element.OPENING) {
                        boolean flight = false;
                        // Over the flight, and over the block in front of its first step.
                        for (int h = 0; h < plan.floorHeight(f - 1); h++) flight |= HomeCell.element(plan.at(x, f - 1, h, z)) == Element.STAIR;
                        for (Direction side : Direction.Plane.HORIZONTAL) {
                            int step = plan.at(x + side.getStepX(), f - 1, 1, z + side.getStepZ());
                            flight |= HomeCell.element(step) == Element.STAIR && CityHome.compass(step) == side;
                        }
                        assertTrue(flight && state.isAir(), "an opening with no stairs under it");
                        stairs++;
                        continue;
                    }
                    assertFalse(state.isAir(), "a hole in floor " + f + " at " + x + ", " + z + " of a home of " + height + " m at " + angle);
                    assertTrue(state.getBlock() instanceof StairBlock || state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), state.toString());
                    floors++;
                }
            }
        }
        assertTrue(homes > 80 && floors > 20000 && stairs > 200, homes + " homes, " + floors + " floor blocks, " + stairs + " over stairs");
    }

    /** The height of the floor of a storey, or for the storey after the last that of the ceiling. */
    static int level(CityBuilding home, int floor) {
        int y = home.bottom();
        for (int f = 0; f < floor; f++) y += home.rooms().plan.floorHeight(f);
        return y;
    }

    /**
     * Every storey but the highest ends under the eaves. That one can reach up under the slopes, where nobody finds less than two clear
     * blocks over any block of a room, and the roof itself is the same with rooms under it.
     *
     * @return whether it does reach up into the roof
     */
    static boolean staysUnderTheRoof(CityBuilding home) {
        var plan = home.rooms().plan;
        int ceiling = level(home, plan.floors()), below = level(home, plan.floors() - 1);
        boolean up = false;
        for (int z = (int) Math.floor(home.minZ); z <= home.maxZ; z++) for (int x = (int) Math.floor(home.minX); x <= home.maxX; x++) {
            var slice = home.sample(x + .5, z + .5, 1);
            if (slice == null || !plan.inside(x, z)) continue;
            int roof = slice.chimney() ? slice.eave() : Math.min(slice.roof(), home.sloped() ? slice.roof() : slice.eave());
            String where = home.height + " m at " + x + ", " + z;
            assertTrue(below <= Math.min(roof, slice.eave() + 1), "a storey under the highest one reaches into the roof, " + where);
            if (plan.room(x, plan.floors() - 1, z) != null) assertTrue(roof - below > 2, "no room to stand under the slope, " + where);
            up |= ceiling > Math.min(roof, slice.eave());
            for (int y = roof; y <= slice.roof(); y++) assertEquals(slice.shell(y), slice.state(y, 1, CitySampling.NEAR), "the roof over rooms, " + where);
        }
        assertTrue(!up || home.sloped(), "rooms over a flat roof");
        return up;
    }

    private static Building home(Town town, int angle) {

        town.add(1, 8, turned(box(0, 0, 11, 13), angle));
        town.road(-40, -14, 60, -14, "residential");
        return town.buildings.getFirst();
    }
}

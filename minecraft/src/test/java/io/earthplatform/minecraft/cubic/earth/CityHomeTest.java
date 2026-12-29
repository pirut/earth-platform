package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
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
                    BlockState state = slice.state(home.bottom + h, 1, view);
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
        int attics = 0;
        for (int height = 4; height <= 12; height++) for (int id = 0; id < 24; id++) {
            Town town = new Town();
            CityBuilding home = town.add(id, height, turned(box(0, 0, 12, 9 + id % 4), id * 7));
            town.road(-40, -14, 60, -14, "residential");
            if (!home.home || home.rooms().plan == null) continue;
            var plan = home.rooms().plan;
            int above = home.bottom + plan.floors() * home.storey;
            if (above + home.storey <= home.top) attics++;
            for (int z = -14; z < 26; z++) for (int x = -14; x < 26; x++) {
                var slice = home.sample(x + .5, z + .5, 1);
                if (slice == null) continue;
                if (plan.inside(x, z)) assertTrue(above <= Math.min(slice.roof(), slice.eave()), "a room reaches into the roof");
                // From the ceiling up nothing has changed.
                for (int y = above; y <= slice.roof(); y++) assertEquals(slice.shell(y), slice.state(y, 1, CitySampling.NEAR));
            }
        }
        assertTrue(attics > 10, "pitched roofs must be part of this: " + attics);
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
        for (int y = home.bottom; y <= home.top; y++) assertEquals(slice.shell(y), slice.state(y, 1, CitySampling.NEAR));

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
    private static void writeVillage(Path save) throws Exception {
        List<byte[]> layers = new ArrayList<>();
        for (int i = 0; i < 6; i++) layers.add(CityFixture.building(6 + i, new int[]{30 + i*13, 40, 43 + i*13, 40, 43 + i*13, 62, 30 + i*13, 62}));
        for (int i = 0; i < 5; i++) {
            int x = 40 + i * 42, z = 140, a = 4 * i - 6;
            layers.add(CityFixture.building(4 + 2 * i, new int[]{x - 12, z - 9 - a, x + 12, z - 9 + a, x + 12 - a, z + 9 + a, x - 12 - a, z + 9 - a}));
        }
        layers.add(CityFixture.building(9, new int[]{150, 30, 220, 30, 220, 66, 150, 66}));
        layers.add(CityFixture.road("", "residential", 0, 26, 300, 26));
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
            return state.getBlock() instanceof DoorBlock || state.getBlock() instanceof CarpetBlock
                    || state.getFluidState().isEmpty() && state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
        }
        boolean stand(int x, int y, int z) { return free(x, y, z) && free(x, y + 1, z) && !free(x, y - 1, z); }
        boolean stair(int x, int y, int z) { return at(x, y, z).getBlock() instanceof StairBlock; }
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
                assertInstanceOf(DoorBlock.class, world.at(front.x, home.bottom + 1, front.z).getBlock());
                var reached = world.walk(home, front.x, home.bottom + 1, front.z);
                for (int f = 0; f < plan.floors(); f++) {
                    int y = home.bottom + f * home.storey + 1, open = 0, got = 0;
                    for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                        if (plan.room(x, f, z) == null || !world.stand(x, y, z)) continue;
                        open++;
                        if (reached.contains(List.of(x, y, z))) got++;
                    }
                    assertTrue(open > 0 && got >= open * .9, "home " + home.id + " floor " + f + ": " + got + " of " + open);
                }
                for (int y = home.bottom; y <= home.top; y++) for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                    BlockState state = world.at(x, y, z);
                    if (state.getBlock() instanceof BedBlock) {
                        boolean head = state.getValue(BedBlock.PART) == BedPart.HEAD;
                        Direction to = head ? state.getValue(BedBlock.FACING).getOpposite() : state.getValue(BedBlock.FACING);
                        assertEquals(state.setValue(BedBlock.PART, head ? BedPart.FOOT : BedPart.HEAD), world.at(x + to.getStepX(), y, z + to.getStepZ()));
                        beds++;
                    } else if (state.getBlock() instanceof DoorBlock) {
                        boolean upper = state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER;
                        assertEquals(state.setValue(DoorBlock.HALF, upper ? DoubleBlockHalf.LOWER : DoubleBlockHalf.UPPER), world.at(x, y + (upper ? -1 : 1), z));
                    }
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
            CityEarthGenerator after = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            Map<BlockPos, BlockState> changed = new HashMap<>();
            for (var c : villageCubes()) {
                LevelChunkSection a = before.generateZoom(c.get(0), c.get(1), c.get(2)), b = after.generateZoom(c.get(0), c.get(1), c.get(2));
                for (int i = 0; i < 4096; i++) if (a.getBlockState(i & 15, i >> 8, i >> 4 & 15) != b.getBlockState(i & 15, i >> 8, i >> 4 & 15))
                    changed.put(new BlockPos(c.get(0) * 16 + (i & 15), c.get(1) * 16 + (i >> 8), c.get(2) * 16 + (i >> 4 & 15)), b.getBlockState(i & 15, i >> 8, i >> 4 & 15));
            }
            World near = new World(after);
            Set<Block> doors = new HashSet<>();
            List<CityBuilding> homes = CityStyleFixtureTest.buildings(after).stream().filter(b -> b.home).toList();
            changed.forEach((pos, state) -> {
                int x = pos.getX(), z = pos.getZ();
                // Next door can have its floors at another height, and shares a wall.
                assertTrue(homes.stream().anyMatch(home -> {
                    // A bit of wall that closes a gap beside the door stands on a floor block of its own. The doorway of
                    // older styles, with a beam at height 3, is plain wall now.
                    int h = pos.getY() - home.bottom;
                    return home.column(x + .5, z + .5, 1) != null ? h >= 1 && h <= 3
                            : h <= 2 && home.sample(x + .5, z + .5, 1) != null;
                }), pos + " " + state);
                if (homes.stream().noneMatch(home -> home.rooms().plan.inside(x, z)))
                    assertSame(state, near.at(x, pos.getY(), z), "near and zoomed doors differ at " + pos);
                if (state.getBlock() instanceof DoorBlock) doors.add(state.getBlock());
            });
            assertFalse(doors.isEmpty());
        }
    }
}

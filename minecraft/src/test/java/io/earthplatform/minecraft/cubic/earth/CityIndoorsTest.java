package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Flats, offices, shops and all else that is no home in streets-v4, told from the blocks a player finds and not from any plan. */
class CityIndoorsTest {
    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    /** Flat land, or with one step up, with a fixed set of buildings and one street. */
    static final class Town implements CityPlan.Terrain {
        final List<Building> buildings = new ArrayList<>();
        final Map<Long, List<Building>> parts = new HashMap<>();
        private final Map<Building, CityBuilding> made = Collections.synchronizedMap(new HashMap<>());
        boolean streets = true;
        List<Road> roads = List.of(new Road(-200, -12, 300, -12, "residential", false, false, false, 0, 0, 0));
        /** From where on towards the east the ground is how much higher. */
        int edge = Integer.MAX_VALUE, rise;
        @Override public int land(int x, int z) { return x < edge ? 64 : 64 + rise; }
        /** Up to where from the west there is open water, in which no building stands. */
        int wet = Integer.MIN_VALUE;
        double longitude = Double.NaN, latitude = 52;
        /** Which way east is, where the map is turned. */
        double[] east = {1, 0};
        @Override public double[] eastUnit(int x, int z) { return east; }
        /** Told whenever somebody asks for the map. */
        Runnable asked = () -> { };
        CityRoofKit roofs;
        @Override public CityRoofKit roofs(int x, int z) { return roofs; }
        /** What the thread that is the server gives its planning to. */
        Thread server;
        final List<Runnable> jobs = Collections.synchronizedList(new ArrayList<>());
        @Override public java.util.concurrent.Executor roomWorkers() { return Thread.currentThread() == server ? jobs::add : null; }
        @Override public int water(int x, int z) { return -100; }
        @Override public boolean cleared(int x, int z, int top) { return x < wet; }
        @Override public double latitude(int x, int z) { return latitude; }
        @Override public double longitude(int x, int z) { return longitude; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return streets; }
        @Override public CitySource.Features nearby(int x0, int z0, int width) {
            asked.run();
            return new CitySource.Features(buildings, roads);
        }
        @Override public List<Building> parts(Building mapped) { return parts.getOrDefault(mapped.id(), List.of()); }
        // A part of a church asks for the whole of it while it is made.
        @Override public CityBuilding building(Building feature, long seed) {
            synchronized (made) {
                CityBuilding found = made.get(feature);
                if (found == null) made.put(feature, found = new CityBuilding(feature, seed, this));
                return found;
            }
        }
        CityBuilding add(long id, CityUse use, int height, double... outline) {
            Building b = new Building(id, List.of(outline), height, 0, "", null, use);
            buildings.add(b);
            return building(b, 1234);
        }
    }

    static double[] box(double x, double z, double w, double d) { return new double[]{x, z, x + w, z, x + w, z + d, x, z + d}; }

    static double[] turned(double[] ring, int degrees) {
        double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
        double[] out = new double[ring.length];
        for (int i = 0; i < ring.length; i += 2) {
            out[i] = ring[i] * cos - ring[i + 1] * sin + .37;
            out[i + 1] = ring[i] * sin + ring[i + 1] * cos + .21;
        }
        return out;
    }

    private static boolean open(BlockState s) {
        return s.getBlock() instanceof DoorBlock || s.getBlock() instanceof CarpetBlock
                // Thin things on a wall, and a lamp over one's head.
                || s.getBlock() instanceof TrapDoorBlock && s.getValue(TrapDoorBlock.OPEN) || s.getBlock() instanceof LanternBlock && s.getValue(LanternBlock.HANGING)
                || s.is(Blocks.END_ROD) && s.getValue(net.minecraft.world.level.block.EndRodBlock.FACING) != net.minecraft.core.Direction.UP
                || s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() && s.getFluidState().isEmpty();
    }

    /** The blocks of some buildings, and where a player gets to on foot from the street. */
    static final class Walk {
        final int x0, y0, z0, w, h, d;
        final BlockState[] blocks;
        /** Within the walls of a building, in one of its columns, and reached. */
        final boolean[] mine, within, seen;
        final int[] light;
        /** How large the smallest of the buildings is. */
        final double area;

        Walk(CityBuilding... all) {
            int west = Integer.MAX_VALUE, east = -west, north = west, south = east, low = west, high = east;
            for (CityBuilding b : all) {
                west = Math.min(west, (int) Math.floor(b.minX) - 3); east = Math.max(east, (int) b.maxX + 4);
                north = Math.min(north, (int) Math.floor(b.minZ) - 3); south = Math.max(south, (int) b.maxZ + 4);
                low = Math.min(low, b.bottom()); high = Math.max(high, b.top);
            }
            area = java.util.Arrays.stream(all).mapToDouble(CityBuilding::area).min().orElseThrow();
            x0 = west; y0 = low; z0 = north; w = east - west; h = high - low + 3; d = south - north;
            blocks = new BlockState[w * h * d];
            mine = new boolean[blocks.length];
            within = new boolean[blocks.length];
            for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
                // As in a finished cube: whatever starts highest, and then what is highest, has a column to itself from there on.
                List<CityBuilding.Slice> cell = new ArrayList<>();
                for (CityBuilding b : all) {
                    CityBuilding.Slice s = b.sample(x0 + x + .5, z0 + z + .5, 1);
                    if (s != null) cell.add(s);
                }
                cell.sort((a, b) -> a.bottom() != b.bottom() ? b.bottom() - a.bottom() : a.roof() != b.roof() ? b.roof() - a.roof() : Long.compare(a.building().id, b.building().id));
                for (int y = 0; y < h; y++) {
                    BlockState found = y == 0 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
                    for (CityBuilding.Slice s : cell) if (y0 + y >= s.bottom() && y0 + y <= s.roof()) {
                        found = s.state(y0 + y, 1, CitySampling.NEAR);
                        within[at(x, y, z)] = true;
                        mine[at(x, y, z)] = !s.edge() && !s.closing();
                        break;
                    }
                    blocks[at(x, y, z)] = found;
                }
            }
            light = light();
            seen = new boolean[blocks.length];
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            queue.add(at(0, 1, 0));
            seen[at(0, 1, 0)] = true;
            while (!queue.isEmpty()) {
                int i = queue.remove(), y = i / w / d;
                for (int step : around(i)) for (int up = -1; up <= 1; up++) {
                    int next = step + up * w * d;
                    if (y + up < 1 || y + up >= h - 1 || seen[next] || !stands(next)) continue;
                    // Up only over a stair, and never through a ceiling.
                    if (up == 1 && (!(blocks[next - w * d].getBlock() instanceof StairBlock) || !open(blocks[Math.min(i + 2 * w * d, blocks.length - 1)]))) continue;
                    if (up == -1 && !open(blocks[next + 2 * w * d])) continue;
                    seen[next] = true;
                    queue.add(next);
                }
            }
        }

        int at(int x, int y, int z) { return (y * d + z) * w + x; }
        int[] around(int i) {
            int x = i % w, z = i / w % d, n = 0;
            int[] out = new int[4];
            if (x > 0) out[n++] = i - 1;
            if (x < w - 1) out[n++] = i + 1;
            if (z > 0) out[n++] = i - w;
            if (z < d - 1) out[n++] = i + w;
            return java.util.Arrays.copyOf(out, n);
        }
        boolean stands(int i) { return open(blocks[i]) && open(blocks[i + w * d]) && !open(blocks[i - w * d]); }

        private int[] light() {
            int[] lit = new int[blocks.length];
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            for (int i = 0; i < lit.length; i++) if (within[i] && (lit[i] = blocks[i].getLightEmission(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) > 0) queue.add(i);
            while (!queue.isEmpty()) {
                int i = queue.remove();
                List<Integer> next = new ArrayList<>();
                for (int s : around(i)) next.add(s);
                if (i >= w * d) next.add(i - w * d);
                if (i + w * d < lit.length) next.add(i + w * d);
                for (int s : next) if (within[s] && lit[s] < lit[i] - 1 && !blocks[s].isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
                    lit[s] = lit[i] - 1;
                    queue.add(s);
                }
            }
            return lit;
        }

        /** Every door can be walked through. */
        void doors(String name) {
            for (int i = w * d; i < blocks.length - w * d; i++) if (mine[i] && blocks[i].getBlock() instanceof DoorBlock && blocks[i - w * d].getBlock() != blocks[i].getBlock()) {
                net.minecraft.core.Direction way = blocks[i].getValue(DoorBlock.FACING);
                int step = way.getStepZ() * w + way.getStepX();
                for (int side : new int[]{i - step, i + step}) assertTrue(open(blocks[side]) && open(blocks[side + w * d]), name + ": a door before " + blocks[side]);
            }
        }

        /** The floors of a building with how many blocks one can stand on, all of which have to be reached and lit. */
        List<Integer> floors(String name) {
            doors(name);
            List<Integer> floors = new ArrayList<>();
            for (int y = 1; y < h - 1; y++) {
                int all = 0, got = 0, dark = 0;
                for (int i = at(0, y, 0); i < at(0, y + 1, 0); i++) {
                    if (!mine[i] || !stands(i) || !floor(i - w * d) || !roofed(i)) continue;
                    all++;
                    if (seen[i]) got++;
                    if (light[i] < 1) dark++;
                }
                // Fewer are landings, or the tops of cupboards.
                if (all < Math.max(14, area / 3)) continue;
                assertTrue(got == all, name + ": of " + all + " blocks at height " + y + " people get to " + got);
                assertEquals(0, dark, name + ": dark blocks at height " + y);
                floors.add(y);
            }
            return floors;
        }

        private boolean roofed(int i) {
            for (int above = i; above < blocks.length; above += w * d) if (!open(blocks[above])) return true;
            return false;
        }

        /** Whether a block is a floor and no piece of furniture: a full one. */
        private boolean floor(int i) { return blocks[i].isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) && (i < w * d || !open(blocks[i])); }

        int count(java.util.function.Predicate<Block> which) {
            int count = 0;
            for (int i = 0; i < blocks.length; i++) if (mine[i] && which.test(blocks[i].getBlock())) count++;
            return count;
        }

        /** Two blocks of room over every floor, and three in all storeys but the highest. */
        void high(List<Integer> floors) {
            for (int k = 1; k < floors.size(); k++) assertEquals(4, floors.get(k) - floors.get(k - 1), "three clear blocks on each storey: " + floors);
        }
    }

    @Test void everyStoreyOfFlatsCanBeWalkedToAndIsLit() {
        for (int angle : new int[]{0, 20, 45, 90}) for (double[] size : new double[][]{{24, 14, 20}, {40, 16, 28}, {30, 30, 17}}) {
            Town town = new Town();
            CityBuilding flats = town.add(100 + angle, CityUse.HOME, (int) size[2], turned(box(0, 0, size[0], size[1]), angle));
            assertFalse(flats.home);
            Walk walk = new Walk(flats);
            String name = size[0] + " by " + size[1] + " at " + angle;
            List<Integer> floors = walk.floors(name);
            // A roof may take the highest one.
            assertTrue(floors.size() >= (int) size[2] / 4 - 1, name + ": " + floors);
            walk.high(floors);
            int beds = walk.count(b -> b instanceof BedBlock) / 2;
            assertTrue(beds >= floors.size(), name + ": " + beds + " beds");
        }
    }

    @Test void neighborsLiveInDifferentFlats() {
        Town town = new Town();
        CityBuilding flats = town.add(7, CityUse.HOME, 20, box(0, 0, 60, 16));
        Walk walk = new Walk(flats);
        assertEquals(4, walk.floors("flats").size());
        Set<Block> beds = new HashSet<>();
        walk.count(b -> b instanceof BedBlock && beds.add(b));
        assertTrue(beds.size() >= 3, "beds in " + beds.size() + " colors");
        // Doors to flats, on a storey with nothing else of wood in its walls: four at least on sixty blocks.
        int doors = 0;
        for (int i = walk.at(0, 6, 0); i < walk.at(0, 7, 0); i++) if (walk.blocks[i].getBlock() instanceof DoorBlock) doors++;
        assertTrue(doors >= 8, doors + " doors");
    }

    @Test void officesHaveALobbyDesksAndStairsToTheTop() {
        for (int angle : new int[]{0, 29}) {
            Town town = new Town();
            CityBuilding tower = town.add(30, CityUse.OFFICE, 121, turned(box(0, 0, 36, 30), angle));
            Walk walk = new Walk(tower);
            List<Integer> floors = walk.floors("tower at " + angle);
            assertTrue(floors.size() >= 26, "storeys: " + floors);
            walk.high(floors);
            assertEquals(0, walk.count(b -> b == Blocks.IRON_DOOR), "doors that nobody can open");
            // A smooth front with a light over it and a button beside it.
            assertEquals(0, walk.count(b -> b == Blocks.PEARLESCENT_FROGLIGHT) % 2);
            assertTrue(walk.count(b -> b == Blocks.PEARLESCENT_FROGLIGHT) >= 2 * (floors.size() - 1), "lights over lifts");
            assertTrue(walk.count(b -> b == Blocks.STONE_BUTTON) >= floors.size() - 1, "buttons");
            assertTrue(walk.count(b -> b == Blocks.BLACK_STAINED_GLASS_PANE) > 4 * floors.size(), "desks with screens");
        }
    }

    /** The front has its windows where the storeys behind them have theirs, so no floor runs through a pane. */
    @Test void windowsFollowTheStoreys() {
        for (int height : new int[]{9, 13, 17, 21, 24, 29}) for (CityUse use : new CityUse[]{CityUse.OFFICE, CityUse.HOME, CityUse.LODGING}) {
            Town town = new Town();
            CityBuilding b = town.add(height, use, height, box(0, 0, 32, 16));
            if (b.home) continue;
            Walk walk = new Walk(b);
            Set<Integer> floors = new HashSet<>(walk.floors(use + " " + height));
            for (int y = 1; y < walk.h; y++) for (int z = 1; z < walk.d - 1; z++) for (int x = 1; x < walk.w - 1; x++) {
                int i = walk.at(x, y, z);
                if (walk.mine[i] || !(walk.blocks[i].getBlock() instanceof net.minecraft.world.level.block.TransparentBlock)) continue;
                assertFalse(floors.contains(y + 1) && walk.at(x, y + 1, z) < walk.blocks.length
                        && walk.blocks[walk.at(x, y - 1, z)] == walk.blocks[i] && walk.blocks[walk.at(x, y + 1, z)] == walk.blocks[i], use + " " + height + ": a floor behind a pane at " + y);
            }
        }
    }

    @Test void shopsCafesAndChurchesLookTheirPart() {
        Town town = new Town();
        Walk shop = new Walk(town.add(1, CityUse.RETAIL, 5, box(0, 0, 30, 24)));
        assertFalse(shop.floors("shop").isEmpty());
        assertTrue(shop.count(b -> b == Blocks.BOOKSHELF || b == Blocks.COMPOSTER || b instanceof CarpetBlock
                || b instanceof net.minecraft.world.level.block.CandleBlock || b instanceof net.minecraft.world.level.block.FlowerPotBlock) > 60, "shelves");
        town = new Town();
        Walk cafe = new Walk(town.add(2, CityUse.FOOD, 5, box(0, 0, 20, 14)));
        assertFalse(cafe.floors("cafe").isEmpty());
        assertTrue(cafe.count(b -> b instanceof StairBlock) > 16, "tables and chairs");
        town = new Town();
        CityBuilding nave = town.add(3, CityUse.WORSHIP, 16, box(0, 0, 40, 16));
        Walk church = new Walk(nave);
        assertEquals(1, church.floors("church").size(), "no storeys in a church");
        assertTrue(church.count(b -> b instanceof StairBlock) > 40, "benches");
        assertEquals(2, church.count(b -> b == Blocks.CANDLE), "an altar");
        // Benches follow the nave where that stands at an angle, up to the altar.
        town = new Town();
        church = new Walk(town.add(3, CityUse.WORSHIP, 16, turned(box(0, 0, 80, 14), 15)));
        assertEquals(2, church.count(b -> b == Blocks.CANDLE), "an altar");
        assertTrue(church.count(b -> b instanceof StairBlock) > 200, "benches");
    }

    /** What stands on another part of the same building is reached by the stairs of that one, whatever height it starts at. */
    @Test void stairsGoOnIntoTheTowerOnTop() {
        for (int base : new int[]{12, 13, 14, 15, 16, 17}) {
            Town town = new Town();
            Building whole = new Building(50, List.of(box(0, 0, 40, 30)), base + 60, 0, "", null, CityUse.OFFICE);
            Building podium = new Building(51, List.of(box(0, 0, 40, 30)), base, 0, "", whole);
            Building tower = new Building(52, List.of(box(8, 6, 24, 18)), base + 60, base, "", whole);
            town.buildings.add(whole);
            town.parts.put(50L, List.of(podium, tower));
            CityBuilding upper = town.building(tower, 1234);
            Walk walk = new Walk(town.building(podium, 1234), upper);
            List<Integer> floors = walk.floors("tower from " + base);
            assertTrue(floors.contains(upper.base - walk.y0 + 1), "the tower's first floor at " + upper.base + ": " + floors);
            assertTrue(floors.size() >= base / 4 + 12, floors.toString());
        }
    }

    /** Slices of one tower side by side, the middle one with no wall outside. */
    @Test void aPartWithOthersAllRoundHasADoorToOneOfThem() {
        Town town = new Town();
        CityBuilding[] slices = new CityBuilding[5];
        double[][] rings = {box(0, 0, 60, 14), box(0, 14, 14, 20), box(46, 14, 14, 20), box(0, 34, 60, 14), box(14, 14, 32, 20)};
        for (int k = 0; k < 5; k++) slices[k] = town.add(80 + k, CityUse.OFFICE, 30 + 8 * k, rings[k]);
        assertNotNull(slices[4].door().out(), "a door for the one in the middle");
        List<Integer> floors = new Walk(slices).floors("five slices");
        assertTrue(floors.size() >= 13, floors.toString());
    }

    @Test void theSameFromEveryThreadInAnyOrder() throws Exception {
        List<List<BlockState>> all = new ArrayList<>();
        for (int run = 0; run < 3; run++) {
            Town town = new Town();
            CityBuilding flats = town.add(9, CityUse.HOME, 33, turned(box(0, 0, 44, 17), 20));
            int x0 = (int) flats.minX, z0 = (int) flats.minZ, w = (int) (flats.maxX - flats.minX) + 1, d = (int) (flats.maxZ - flats.minZ) + 1;
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < w * d; i++) order.add(i);
            Collections.shuffle(order, new Random(run));
            BlockState[] found = new BlockState[w * d * 34];
            try (var workers = Executors.newFixedThreadPool(run == 0 ? 1 : 4)) {
                List<Future<?>> jobs = new ArrayList<>();
                for (int i : order) jobs.add(workers.submit(() -> {
                    CityBuilding.Slice s = flats.sample(x0 + i % w + .5, z0 + i / w + .5, 1);
                    for (int y = 0; y < 34; y++) found[i * 34 + y] = s == null || y + 64 > s.roof() ? null : s.state(64 + y, 1, CitySampling.NEAR);
                }));
                for (Future<?> job : jobs) job.get();
            }
            all.add(java.util.Arrays.asList(found));
        }
        assertEquals(all.get(0), all.get(1));
        assertEquals(all.get(0), all.get(2));
    }

    /** Nothing with items in it, nothing that burns but candles, and block entities only where homes have them: beds, signs and the like. */
    @Test void nothingHoldsItemsOrTicks() {
        for (CityUse use : new CityUse[]{CityUse.HOME, CityUse.OFFICE, CityUse.RETAIL, CityUse.FOOD, CityUse.WORSHIP, CityUse.INDUSTRIAL, CityUse.CULTURE}) {
            Town town = new Town();
            CityBuilding b = town.add(60 + use.ordinal(), use, 14, box(0, 0, 36, 18));
            assertFalse(b.home);
            Walk walk = new Walk(b);
            assertFalse(walk.floors(use.toString()).isEmpty(), use.toString());
            // Flats have beds and stoves, as homes do, and there are some over a restaurant.
            if (use == CityUse.HOME || use == CityUse.FOOD) continue;
            assertEquals(0, walk.count(block -> block instanceof EntityBlock e && e.newBlockEntity(BlockPos.ZERO, block.defaultBlockState()) instanceof net.minecraft.world.Container), use.toString());
            assertEquals(0, walk.count(block -> block == Blocks.FIRE || block == Blocks.CAMPFIRE || block == Blocks.LAVA), use.toString());
            assertEquals(0, walk.count(block -> block instanceof EntityBlock), use + ": block entities");
        }
    }

    @Test void olderStylesKeepTheirShells() {
        Town town = new Town();
        town.streets = false;
        CityBuilding office = town.add(5, CityUse.OFFICE, 40, box(0, 0, 30, 20));
        Walk walk = new Walk(office);
        assertEquals(0, walk.count(b -> b == Blocks.BLACK_STAINED_GLASS_PANE || b == Blocks.LANTERN || b instanceof StairBlock));
    }

    /** From far away nobody sees a room, so none is planned: neither for zoomed out blocks nor for far levels. */
    @Test void farViewsPlanNothing() {
        Town town = new Town() ;
        CityBuilding tower = new CityBuilding(new Building(70, List.of(box(0, 0, 40, 30)), 200, 0, "", null, CityUse.OFFICE), 1234, new CityPlan.Terrain() {
            @Override public int land(int x, int z) { return 64; }
            @Override public int water(int x, int z) { return -100; }
            @Override public double latitude(int x, int z) { return 52; }
            @Override public double scale(int x, int z) { return 1; }
            @Override public boolean detailedCities() { return true; }
            @Override public boolean streetCities() { return true; }
            @Override public CitySource.Features nearby(int x0, int z0, int width) { return new CitySource.Features(town.buildings, town.roads); }
            @Override public CityRooms planRooms(CityBuilding building) { throw new AssertionError("rooms planned for a far view"); }
        });
        for (int voxel : new int[]{2, 4, 8}) for (int y = 64; y < 264; y += voxel) for (int x = 1; x < 40; x += voxel) {
            CityBuilding.Slice s = tower.sample(x + .5, 15.5, voxel);
            if (s != null) assertNotNull(s.state(y, voxel, CitySampling.FAR));
        }
        assertThrows(AssertionError.class, () -> {
            CityBuilding.Slice s = tower.sample(20.5, 15.5, 1);
            s.state(70, 1, CitySampling.NEAR);
        }, "close by they are");
    }
}

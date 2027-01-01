package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.Furniture;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeFixture;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.Room;
import io.earthplatform.minecraft.cubic.earth.rooms.Side;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What somebody who walks into a home finds there, in the blocks that are really placed. */
class CityInteriorTest {
    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    private static final Map<CityFront.Kit, CityRoofKit> KITS = new LinkedHashMap<>();
    static {
        KITS.put(CityFront.DUTCH, CityRoofKit.RED_TILE);
        KITS.put(CityFront.GERMAN, CityRoofKit.RED_TILE);
        KITS.put(CityFront.BRITISH, CityRoofKit.SLATES);
        KITS.put(CityFront.AMERICAN, CityRoofKit.AMERICAN);
        KITS.put(CityFront.JAPANESE, CityRoofKit.JAPANESE);
        KITS.put(CityFront.DESERT, CityRoofKit.DESERT);
    }
    /** Width and depth of a home and its height in metres. */
    private static final int[][] SIZES = {{8, 10, 7}, {9, 11, 8}, {11, 9, 9}, {12, 10, 11}, {7, 12, 12}, {10, 14, 13}};
    private static final EnumSet<Room> NARROW = EnumSet.of(Room.BATHROOM, Room.TOILET, Room.HALL, Room.LANDING, Room.STORE);
    private static final Set<Block> CRATES = Set.of(Blocks.BARREL, Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.ENDER_CHEST, Blocks.HOPPER, Blocks.DISPENSER,
            Blocks.DROPPER, Blocks.SHULKER_BOX, Blocks.DECORATED_POT, Blocks.SPAWNER);

    private static final class Street implements CityPlan.Terrain {
        final CityFront.Kit kit;
        final CityRoofKit roofs;
        final List<Building> buildings = new ArrayList<>();
        Street(CityFront.Kit kit) { this(kit, KITS.get(kit)); }
        Street(CityFront.Kit kit, CityRoofKit roofs) {
            this.kit = kit;
            this.roofs = roofs;
        }
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return roofs; }
        @Override public CityFront.Kit fronts(int x, int z, CityRoofKit roofs) { return kit; }
        @Override public CitySource.Features nearby(int x0, int z0, int width) {
            return new CitySource.Features(buildings, List.of(new Road(-60, -10, 90, -10, "residential", false, false, false, 0, 0, 0)));
        }
        CityBuilding add(long id, double x, double w, double d, int height) {
            Building made = new Building(id, List.of(new double[]{x, 0, x + w, 0, x + w, d, x, d}), height, 0, "", null, CityUse.HOME);
            buildings.add(made);
            return new CityBuilding(made, 1234, this);
        }
    }

    /** All that is inside the walls of a home, by place. */
    /** What the game itself makes of steps when something beside them changes. */
    private static final java.lang.reflect.Method SHAPE;
    static {
        try { SHAPE = net.minecraft.world.level.block.StairBlock.class.getDeclaredMethod("getStairsShape", BlockState.class, net.minecraft.world.level.BlockGetter.class, BlockPos.class); }
        catch (NoSuchMethodException e) { throw new AssertionError(e); }
        SHAPE.setAccessible(true);
    }

    private static net.minecraft.world.level.BlockGetter view(Map<BlockPos, BlockState> blocks) {
        return new net.minecraft.world.level.BlockGetter() {
            @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos at) { return null; }
            @Override public BlockState getBlockState(BlockPos at) { return blocks.getOrDefault(at, Blocks.STONE.defaultBlockState()); }
            @Override public net.minecraft.world.level.material.FluidState getFluidState(BlockPos at) { return getBlockState(at).getFluidState(); }
            @Override public int getHeight() { return 384; }
            @Override public int getMinBuildHeight() { return -64; }
        };
    }

    private record Inside(CityFront.Kit kit, CityBuilding home, HomePlan plan, Map<BlockPos, BlockState> blocks) {
        static Inside of(CityFront.Kit kit, CityBuilding home) {
            HomePlan plan = home.rooms().plan;
            assertNotNull(plan);
            Map<BlockPos, BlockState> blocks = new HashMap<>();
            for (int z = -2; z < 18; z++) for (int x = (int) home.minX - 2; x < home.maxX + 2; x++) {
                var slice = home.sample(x + .5, z + .5, 1);
                if (slice != null && plan.inside(x, z)) for (int y = home.bottom(); y <= home.top; y++)
                    blocks.put(new BlockPos(x, y, z), slice.state(y, 1, CitySampling.NEAR));
            }
            return new Inside(kit, home, plan, blocks);
        }
        int level(int floor) {
            int y = home.bottom();
            for (int f = 0; f < floor; f++) y += plan.floorHeight(f);
            return y;
        }
        Set<Block> kinds() {
            Set<Block> kinds = new HashSet<>();
            for (BlockState state : blocks.values()) if (!state.isAir()) kinds.add(state.getBlock());
            return kinds;
        }
    }

    private static List<Inside> homes() {
        List<Inside> homes = new ArrayList<>();
        for (CityFront.Kit kit : KITS.keySet()) for (int[] size : SIZES) for (int id = 1; id <= 4; id++) {
            CityBuilding home = new Street(kit).add(id * 31L + size[2], 0, size[0], size[1], size[2]);
            if (home.home && home.rooms().plan != null) homes.add(Inside.of(kit, home));
        }
        // Eleven blocks under the eaves: two storeys and one of three blocks.
        for (CityFront.Kit kit : List.of(CityFront.GERMAN, CityFront.BRITISH)) for (double wide : new double[]{12.7, 12.8, 12.9}) for (int deep = 14; deep <= 16; deep++) {
            CityBuilding home = new Street(kit).add(deep, 0, wide, deep, 16);
            if (home.home && home.rooms().plan != null) homes.add(Inside.of(kit, home));
        }
        assertTrue(homes.size() > 100, homes.size() + " homes");
        return homes;
    }
    private static List<Inside> all;
    private static synchronized List<Inside> all() { return all == null ? all = homes() : all; }

    @Test void roomsAreThreeBlocksHigh() {
        int high = 0, storeys = 0, lofts = 0, slopes = 0, middle = 0, empty = 0;
        for (Inside in : all()) for (int f = 0; f < in.plan.floors(); f++) {
            storeys++;
            int clear = in.plan.floorHeight(f) - 1;
            assertTrue(clear >= 2);
            // Only the highest one can be lower, both in a house of seven metres, where two storeys do not fit otherwise, and the middle one of three in eleven.
            assertTrue(clear >= 3 || f == in.plan.floors() - 1 || in.home.height == 7 || in.home.height == 11 && f == 1 && in.plan.floors() == 3,
                    "floor " + f + " of " + in.plan.floors() + " in " + in.home.height + " m");
            // What is planned is what is there: but for a lamp, a shelf or a chimney the block under the ceiling is free, unless the roof comes down there.
            int y = in.level(f), free = 0, floor = 0, all = 0;
            for (var e : in.blocks.entrySet()) if (e.getKey().getY() == y + clear && in.plan.room(e.getKey().getX(), f, e.getKey().getZ()) != null) {
                all++;
                if (e.getKey().getY() >= in.home.sample(e.getKey().getX() + .5, e.getKey().getZ() + .5, 1).roof()) continue;
                floor++;
                if (e.getValue().isAir()) free++;
            }
            if (clear < 3) continue;
            if (floor == all) {
                high++;
                assertTrue(free >= .6 * floor, free + " of " + floor);
            } else {
                // Under a slope nobody stoops in the middle of the home.
                assertEquals(in.plan.floors() - 1, f);
                lofts++;
                middle += floor;
                empty += free;
                slopes += all;
            }
        }
        assertTrue(high >= .55 * storeys && high + lofts >= .8 * storeys, high + " of " + storeys + " storeys have three clear blocks, and " + lofts + " in the middle");
        assertTrue(lofts > 20 && middle > .4 * slopes, middle + " of " + slopes + " blocks under slopes have three clear");
        assertTrue(empty >= .6 * middle, empty + " of " + middle + " are free");
    }

    @Test void onlyBathsHallsAndClosetsAreNarrow() {
        int rooms = 0, narrow = 0;
        for (Inside in : all()) for (int f = 0; f < in.plan.floors(); f++) {
            Set<Long> seen = new HashSet<>();
            for (BlockPos pos : in.blocks.keySet()) {
                int x = pos.getX(), z = pos.getZ();
                Room room = in.plan.room(x, f, z);
                if (pos.getY() != in.home.bottom() || room == null || !seen.add(BlockPos.asLong(x, 0, z))) continue;
                Set<Long> own = new HashSet<>();
                ArrayDeque<BlockPos> next = new ArrayDeque<>(List.of(new BlockPos(x, 0, z)));
                own.add(next.getFirst().asLong());
                while (!next.isEmpty()) {
                    BlockPos at = next.remove();
                    for (BlockPos to : List.of(at.north(), at.south(), at.east(), at.west()))
                        if (in.plan.room(to.getX(), f, to.getZ()) == room && own.add(to.asLong())) next.add(to);
                }
                seen.addAll(own);
                if (NARROW.contains(room)) continue;
                rooms++;
                boolean wide = own.stream().map(BlockPos::of).anyMatch(at -> {
                    for (int dz = 0; dz < 3; dz++) for (int dx = 0; dx < 3; dx++) if (!own.contains(at.offset(dx, 0, dz).asLong())) return false;
                    return true;
                });
                if (!wide) narrow++;
            }
        }
        assertTrue(rooms > 200, rooms + " rooms");
        assertEquals(0, narrow, "narrow rooms of " + rooms);
    }

    @Test void furnitureIsNoStackOfCratesAndHoldsNothing() {
        for (Inside in : all()) for (var e : in.blocks.entrySet()) {
            BlockState state = e.getValue();
            assertFalse(CRATES.contains(state.getBlock()), state + " in a home");
            if (state.getBlock() instanceof EntityBlock) assertNull(in.home.rooms().blockEntity(e.getKey().getX(), e.getKey().getY(), e.getKey().getZ(), state), "something in " + state);
        }
    }

    /** What a planner counts is what the game has to make. */
    @Test void everyBlockEntityIsCounted() {
        int found = 0;
        for (Inside in : all()) {
            int made = 0;
            for (BlockState state : in.blocks.values()) if (state.getBlock() instanceof EntityBlock) made++;
            assertEquals(in.plan.blockEntities(), made, in.home.height + " m, " + in.kit);
            found += made;
        }
        assertTrue(found > 500, found + " block entities");
    }

    /** Of a wardrobe, a cupboard or a wall, people must not think that they can go in. */
    @Test void everyDoorLeadsSomewhere() {
        int doors = 0;
        for (Inside in : all()) for (var e : in.blocks.entrySet()) {
            BlockState door = e.getValue();
            if (!(door.getBlock() instanceof DoorBlock)) continue;
            doors++;
            for (BlockPos side : List.of(e.getKey().relative(door.getValue(DoorBlock.FACING)), e.getKey().relative(door.getValue(DoorBlock.FACING).getOpposite()))) {
                BlockState there = in.blocks.get(side);
                // The front door leads out of the home.
                assertTrue(there == null || there.getBlock() instanceof DoorBlock || there.getBlock() instanceof CarpetBlock || there.getBlock() instanceof TrapDoorBlock && there.getValue(TrapDoorBlock.OPEN)
                        || there.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() && there.getFluidState().isEmpty(), door + " before " + there);
            }
        }
        assertTrue(doors > 1000, doors + " halves of doors");
    }

    /** A bookcase under the ceiling with nothing under it looks like a mistake, and dark panes like dirty ones. */
    @Test void bookcasesStandAndWindowsAreLight() {
        for (Inside in : all()) {
            assertEquals(Blocks.LIGHT_GRAY_STAINED_GLASS, in.home.glazing(), in.kit + "");
            for (var e : in.blocks.entrySet()) if (e.getValue().is(Blocks.BOOKSHELF)) {
                BlockState under = in.blocks.get(e.getKey().below());
                assertTrue(under != null && !under.isAir(), "a bookcase in the air in " + in.kit);
            }
        }
    }

    /** Copper that turns green and the like cost time for ever, in every home there is. */
    @Test void nothingInAHomeTicksAtRandom() {
        Set<Block> ticking = new HashSet<>();
        for (Inside in : all()) for (BlockState state : in.blocks.values()) if (state.isRandomlyTicking()) ticking.add(state.getBlock());
        // The parts of the world this town does not have.
        for (CityFront.Kit kit : CityFrontTest.KITS.keySet()) for (int id = 1; id <= 30; id++) {
            CityBuilding home = new Street(kit, CityFrontTest.KITS.get(kit)).add(id * 31L, 0, 9, 11, 9);
            if (home.home && home.rooms().plan != null) for (BlockState state : Inside.of(kit, home).blocks.values()) if (state.isRandomlyTicking()) ticking.add(state.getBlock());
        }
        assertEquals(Set.of(), ticking);
    }

    /** A curtain in the block at the foot or the head of the stairs hangs in the face of whoever takes them. */
    @Test void noCurtainHangsWhereStairsBeginOrEnd() {
        int flights = 0, curtains = 0;
        for (Inside in : all()) for (int f = 0; f < in.plan.floors(); f++) for (BlockPos pos : in.blocks.keySet()) {
            if (pos.getY() != in.home.bottom()) continue;
            int x = pos.getX(), z = pos.getZ();
            for (int h = 1; h < in.plan.floorHeight(f); h++) if (curtain(in.plan, x, f, h, z)) curtains++;
            int first = in.plan.at(x, f, 1, z), last = in.plan.at(x, f, 0, z);
            for (int h = 1; h < in.plan.floorHeight(f); h++) {
                if (HomeCell.element(first) == Element.STAIR) {
                    Side up = HomeCell.facing(first);
                    assertFalse(curtain(in.plan, x - up.dx, f, h, z - up.dz), "at the foot of the stairs");
                }
                if (HomeCell.element(last) == Element.STAIR) {
                    Side up = HomeCell.facing(last);
                    assertFalse(curtain(in.plan, x + up.dx, f, h, z + up.dz), "at the head of the stairs");
                }
            }
            if (HomeCell.element(first) == Element.STAIR) flights++;
        }
        assertTrue(flights > 100 && curtains > 500, flights + " flights, " + curtains + " curtains");
    }
    /** Not on the roof, nor in the air under it, where the wall beside a window is low. */
    @Test void everyCurtainHangsOnAWall() {
        int curtains = 0, loose = 0, homes = 0, hung = 0;
        // In houses of 15 and 16 metres the roof comes down on the outer walls alone, and the ceiling between them is level.
        for (CityFront.Kit kit : KITS.keySet()) for (double[] size : new double[][]{{10, 12, 8, 0}, {9, 11, 8, 0}, {12, 10, 11, 0}, {11, 13, 12, 0}, {10.2, 9, 15, .1}, {10, 12, 15, 0}, {9, 11, 16, 0}, {12.4, 9.7, 16, .3}})
            for (int id = 1; id <= 12; id++) {
            CityBuilding home = new Street(kit).add(id * 131L, size[3], size[0], size[1], (int) size[2]);
            if (!home.home || home.rooms().plan == null) continue;
            homes++;
            Inside in = Inside.of(kit, home);
            for (var e : in.blocks.entrySet()) if (e.getValue().getBlock() instanceof TrapDoorBlock && e.getValue().getValue(TrapDoorBlock.OPEN)) {
                BlockPos wall = e.getKey().relative(e.getValue().getValue(TrapDoorBlock.FACING).getOpposite());
                curtains++;
                var slice = home.sample(wall.getX() + .5, wall.getZ() + .5, 1);
                int over = wall.getY() - home.bottom(), floor = in.plan.floorAt(over);
                boolean held = slice != null && wall.getY() < slice.roof() && slice.state(wall.getY(), 1, CitySampling.NEAR).isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                        && (!in.plan.inside(wall.getX(), wall.getZ()) || HomeCell.element(in.plan.at(wall.getX(), floor, over - in.plan.level(floor), wall.getZ())) == Element.WALL);
                if (!held) loose++;
            }
            for (BlockPos pos : in.blocks.keySet()) {
                int over = pos.getY() - home.bottom(), floor = in.plan.floorAt(over);
                if (floor >= in.plan.floors()) continue;
                int cell = in.plan.at(pos.getX(), floor, over - in.plan.level(floor), pos.getZ());
                if (HomeCell.element(cell) != Element.FURNITURE || !HANGS.contains(HomeCell.furniture(cell))) continue;
                hung++;
                Side out = HomeCell.facing(cell);
                var slice = home.sample(pos.getX() - out.dx + .5, pos.getZ() - out.dz + .5, 1);
                BlockState back = slice == null || pos.getY() >= slice.roof() ? Blocks.AIR.defaultBlockState() : slice.state(pos.getY(), 1, CitySampling.NEAR);
                if (!back.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO) || back.is(home.glazing())) loose++;
            }
        }
        assertTrue(homes > 400 && curtains > 4000 && hung > 1000, homes + " homes, " + curtains + " curtains, " + hung + " shelves and pictures");
        assertEquals(0, loose, "curtains, shelves and pictures on no wall, of " + (curtains + hung));
    }
    private static final EnumSet<Furniture> HANGS = EnumSet.of(Furniture.WALL_SHELF, Furniture.PICTURE, Furniture.CUPBOARD, Furniture.HOOD);

    /** The doorway of the bare shell is no reason to take a window for a wall, whether a house stands alone or in a row. */
    @Test void theRoomsKnowTheGlassBesideTheDoor() {
        int panes = 0, unknown = 0, other = 0, homes = 0;
        for (CityFront.Kit kit : KITS.keySet()) for (int wide = 6; wide <= 12; wide += 2) for (int height : new int[]{8, 11}) for (boolean row : new boolean[]{false, true}) {
            Street street = new Street(kit);
            List<CityBuilding> built = new ArrayList<>();
            for (int k = 0; k < (row ? 5 : 1); k++) built.add(street.add(k * 131L + wide, k * wide, wide, 10, height));
            for (CityBuilding home : built) {
                if (!home.home || home.rooms().plan == null || !home.rooms().plan.furnished()) continue;
                homes++;
                HomePlan plan = home.rooms().plan;
                var shape = CityHome.shape(home);
                for (int z = -1; z <= 11; z++) for (int x = (int) home.minX - 1; x <= home.maxX + 1; x++) {
                    var s = home.sample(x + .5, z + .5, 1);
                    if (s == null || plan.inside(x, z) || s.door() != 0) continue;
                    boolean glass = false;
                    for (int h = 1; h < plan.floorHeight(0); h++) {
                        boolean near = s.state(home.bottom() + h, 1, CitySampling.NEAR).is(home.glazing());
                        glass |= near;
                        if (near != s.state(home.bottom() + h, 1, CitySampling.FAR).is(home.glazing())) other++;
                    }
                    if (!glass) continue;
                    panes++;
                    if (!shape.window(x, 0, z)) unknown++;
                }
            }
        }
        assertTrue(homes > 100 && panes > 300, homes + " homes, " + panes + " columns of glass");
        assertEquals(0, unknown, "columns of glass the rooms do not know, of " + panes);
        assertEquals(0, other, "blocks that are glass only near or only from afar");
    }
    private static boolean curtain(HomePlan plan, int x, int f, int h, int z) {
        int cell = plan.at(x, f, h, z);
        return HomeCell.element(cell) == Element.FURNITURE && HomeCell.furniture(cell) == Furniture.CURTAIN;
    }

    /** An American house of 100 to 150 square metres is no single room: people sleep behind a door. */
    @Test void wideLowHousesHaveABedroomWithADoor() {
        int homes = 0;
        for (int height = 6; height <= 7; height++) for (int[] size : new int[][]{{8, 14}, {9, 13}, {10, 12}, {11, 13}, {10, 15}}) for (int id = 1; id <= 20; id++) {
            CityBuilding home = new Street(CityFront.AMERICAN).add(id * 131L, 0, size[0], size[1], height);
            if (!home.home || !home.rooms().plan.furnished()) continue;
            homes++;
            HomePlan plan = home.rooms().plan;
            int beds = 0, doors = 0;
            for (int f = 0; f < plan.floors(); f++) for (int z = -1; z <= size[1]; z++) for (int x = -1; x <= size[0]; x++) {
                Room room = plan.room(x, f, z);
                assertNotSame(Room.STUDIO, room, size[0] + " by " + size[1] + ", " + height + " m");
                if (room != Room.BEDROOM) continue;
                beds++;
                for (Side side : Side.values()) {
                    Room next = plan.room(x + side.dx, f, z + side.dz);
                    assertTrue(next == null || next == Room.BEDROOM, "a bedroom open to a " + next);
                    if (HomeCell.element(plan.at(x + side.dx, f, 1, z + side.dz)) == Element.DOOR) doors++;
                }
            }
            assertTrue(beds >= 9 && doors >= 1, beds + " blocks of bedroom, " + doors + " doors in " + size[0] + " by " + size[1] + ", " + height + " m");
        }
        assertTrue(homes > 180, homes + " homes");
    }

    @Test void homesHaveCurtainsPicturesPlantsAndBeds() {

        int curtains = 0, pictures = 0, plants = 0, beds = 0;
        for (Inside in : all()) {
            var blocks = in.blocks.values();
            if (blocks.stream().anyMatch(s -> s.getBlock() instanceof TrapDoorBlock && s.getValue(TrapDoorBlock.OPEN))) curtains++;
            if (blocks.stream().anyMatch(s -> s.getBlock() instanceof WallBannerBlock)) pictures++;
            if (blocks.stream().anyMatch(s -> s.getBlock() instanceof net.minecraft.world.level.block.FlowerPotBlock)) plants++;
            if (blocks.stream().anyMatch(s -> s.getBlock() instanceof BedBlock)) beds++;
        }
        int n = all().size();
        String found = "of " + n + " homes " + curtains + " have curtains, " + pictures + " pictures, " + plants + " plants, " + beds + " beds";
        assertTrue(curtains > .8 * n && pictures > .8 * n && plants > .8 * n && beds > .97 * n, found);
    }

    /** What sits on the floor as the game's own steps: when a block beside it changes, it must not change too. */
    static boolean seat(int cell) {
        return cell >= 0 && HomeCell.element(cell) == Element.FURNITURE && Set.of("SOFA", "WIDE_SOFA", "CHAIR", "ARMCHAIR").contains(HomeCell.furniture(cell).name());
    }

    /** Whether the game would leave steps as they are. */
    static boolean stays(net.minecraft.world.level.BlockGetter view, BlockPos at) {
        BlockState state = view.getBlockState(at);
        try { return state.getValue(net.minecraft.world.level.block.StairBlock.SHAPE) == SHAPE.invoke(null, state, view, at); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    /** In all homes of the planner's tests, by the game's own rule. */
    @Test void seatsAtHomeKeepTheirShape() {
        Street street = new Street(CityFront.DUTCH);
        CityBuilding shell = street.add(100, 0, 10, 11, 9);
        int sofas = 0;
        List<String> changed = new ArrayList<>();
        for (HomeFixture.Marks marks : HomeFixture.Marks.values()) for (HomeFixture home : HomeFixture.homes(720, marks)) {
            HomePlan plan = io.earthplatform.minecraft.cubic.earth.rooms.HomePlanner.plan(home.shape());
            if (!plan.furnished()) continue;
            CityRooms rooms = new CityRooms(shell, plan);
            Map<BlockPos, BlockState> blocks = new HashMap<>();
            Map<BlockPos, Furniture> seats = new HashMap<>();
            for (int f = 0; f < plan.floors(); f++) for (int z = -90; z < -30; z++) for (int x = 70; x < 130; x++) {
                int cell = plan.at(x, f, 1, z);
                if (HomeCell.element(cell) != Element.FURNITURE && HomeCell.element(cell) != Element.STAIR) continue;
                int y = shell.bottom() + plan.level(f) + 1;
                BlockPos at = new BlockPos(x, y, z);
                // Well inside a building that is higher than any of these homes.
                blocks.put(at, rooms.state(new CityBuilding.Slice(shell, x, z, 999, 999, 0, 0, 0, net.minecraft.core.Direction.NORTH, false, false, false, false, false, 9, 9, 0, 0, 0, false, 0, shell.bottom()), y));
                if (!seat(cell)) continue;
                seats.put(at, HomeCell.furniture(cell));
                if (HomeCell.furniture(cell).name().endsWith("SOFA")) sofas++;
            }
            seats.forEach((at, kind) -> { if (!stays(view(blocks), at)) changed.add(marks + " " + home.name() + " " + kind + " at " + at.toShortString()); });
        }
        System.out.println(sofas + " blocks of sofas in homes");
        assertTrue(sofas > 3000, sofas + " blocks of sofas");
        assertEquals(List.of(), changed, changed.size() + " seats");
    }

    /** One colour and arms to a sofa that stay when a block beside it changes, a coloured bed, curtains of plain wood at one window of a room, and lanterns out in the country only. */
    @Test void homesOfTodayAreCalm() throws Exception {
        Set<Block> plain = Set.of(Blocks.BIRCH_TRAPDOOR, Blocks.SPRUCE_TRAPDOOR, Blocks.DARK_OAK_TRAPDOOR);
        int arms = 0, sofas = 0, rugs = 0, sunk = 0, beds = 0, doubles = 0;
        for (Inside in : all()) {
            // There are no other houses in these streets.
            assertEquals(in.kit != CityFront.JAPANESE, in.kinds().contains(Blocks.LANTERN) || in.kinds().contains(Blocks.WALL_TORCH), "an old house by itself, in " + in.kit);
            Map<List<Object>, Integer> curtains = new HashMap<>();
            for (var e : in.blocks.entrySet()) {
                BlockPos at = e.getKey();
                BlockState state = e.getValue();
                int over = at.getY() - in.home.bottom(), floor = in.plan.floorAt(over), cell = in.plan.at(at.getX(), floor, over - in.plan.level(floor), at.getZ());
                if (state.is(Blocks.PEARLESCENT_FROGLIGHT)) {
                    sunk++;
                    assertFalse(in.blocks.get(at.above()).isAir(), "a lamp in the floor of a room");
                }
                if (HomeCell.element(cell) != Element.FURNITURE) continue;
                var kind = HomeCell.furniture(cell).name();
                switch (kind) {
                    case "CURTAIN" -> {
                        assertTrue(plain.contains(state.getBlock()), state.toString());
                        curtains.merge(List.of(floor, state.getValue(TrapDoorBlock.FACING)), 1, Integer::sum);
                    }
                    case "SOFA", "WIDE_SOFA" -> {
                        int part = HomeCell.part(cell), last = HomeCell.furniture(cell).parts() - 1;
                        if (part == 0) sofas++;
                        if (state.getValue(net.minecraft.world.level.block.StairBlock.SHAPE) != net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT) arms++;
                        assertEquals(state.getValue(net.minecraft.world.level.block.StairBlock.SHAPE), SHAPE.invoke(null, state, view(in.blocks), at), kind + " part " + part);
                    }
                    case "BED" -> {
                        assertFalse(Set.of(Blocks.WHITE_BED, Blocks.LIGHT_GRAY_BED, Blocks.GRAY_BED).contains(state.getBlock()));
                        if (HomeCell.part(cell) != 0) continue;
                        beds++;
                        var side = HomeCell.facing(cell).right();
                        int beside = in.plan.at(at.getX() + side.dx, floor, 1, at.getZ() + side.dz);
                        if (HomeCell.element(beside) == Element.FURNITURE && HomeCell.furniture(beside) == HomeCell.furniture(cell)) doubles++;
                    }
                    case "RUG", "BIG_RUG", "LARGE_RUG" -> rugs++;
                    default -> { }
                }
            }
        }
        System.out.println(all().size() + " homes: " + sofas + " sofas, " + doubles + " double beds of " + (beds - doubles) + ", " + sunk + " lamps in ceilings");
        assertTrue(arms > sofas && sofas > all().size() * 3 / 4 && doubles * 2 > beds - doubles && rugs > 0 && sunk > 0, sofas + " sofas with " + arms + " arms, " + doubles + " of " + (beds - doubles) + " beds, " + sunk + " lamps");
        // With neighbours a house is one of today.
        Street street = new Street(CityFront.DUTCH);
        for (int i = 1; i < 6; i++) street.add(100 + i, i * 14, 10, 11, 9);
        assertFalse(Inside.of(street.kit, street.add(100, 0, 10, 11, 9)).blocks.values().stream().anyMatch(s -> s.is(Blocks.LANTERN) && s.getValue(net.minecraft.world.level.block.LanternBlock.HANGING)));
    }

    /** White ceilings, light walls and a fitted carpet upstairs, no cabin. */
    @Test void suburbanHomesInAmericaAreLight() {
        Street street = new Street(CityFront.AMERICAN);
        for (int i = 1; i < 6; i++) street.add(200 + i, i * 14, 10, 11, 9);
        Set<Block> walls = Set.of(Blocks.WHITE_CONCRETE, Blocks.SMOOTH_SANDSTONE, Blocks.LIGHT_GRAY_CONCRETE);
        for (int i = 0; i < 6; i++) {
            Inside in = Inside.of(street.kit, street.add(300 + i, -14 * i, 10, 11, 9));
            assertTrue(in.plan.floors() > 1);
            int white = 0, wood = 0;
            for (var e : in.blocks.entrySet()) {
                BlockPos at = e.getKey();
                if (at.getY() != in.level(1) || in.plan.room(at.getX(), 0, at.getZ()) == null || HomeCell.element(in.plan.at(at.getX(), 1, 0, at.getZ())) != Element.EMPTY) continue;
                if (e.getValue().is(Blocks.WHITE_WOOL) || e.getValue().is(Blocks.PEARLESCENT_FROGLIGHT)) white++;
                else wood++;
            }
            assertTrue(white > 40 && wood == 0, white + " white blocks over the ground floor, " + wood + " others");
            assertTrue(in.kinds().stream().anyMatch(walls::contains) && !in.kinds().contains(Blocks.WHITE_TERRACOTTA));
        }
    }

    @Test void everyStoreyHasAWindow() {
        List<String> blind = new ArrayList<>();
        int storeys = 0;
        for (Inside in : all()) for (int f = 0; f < in.plan.floors(); f++) {
            storeys++;
            int from = in.level(f) + 1, to = in.level(f) + in.plan.floorHeight(f), glass = 0;
            for (int z = -2; z < 18; z++) for (int x = (int) in.home.minX - 2; x < in.home.maxX + 2; x++) {
                var slice = in.home.sample(x + .5, z + .5, 1);
                if (slice != null && slice.edge()) for (int y = from; y < to; y++) if (slice.shell(y).is(in.home.glazing())) glass++;
            }
            if (glass == 0) blind.add(in.home.height + " m, floor " + f + " of " + in.plan.floors());
        }
        assertTrue(blind.isEmpty(), blind.size() + " of " + storeys + " storeys without a window: " + blind);
    }

    @Test void neighboursAndCountriesFurnishTheirHomesDifferently() {
        // Twelve equal houses in a street.
        Street street = new Street(CityFront.BRITISH);
        Set<Set<Block>> looks = new HashSet<>();
        Set<Block> last = Set.of();
        for (int i = 0; i < 12; i++) {
            Set<Block> kinds = Inside.of(street.kit, street.add(100 + i, i * 14, 10, 11, 9)).kinds();
            assertNotEquals(last, kinds, "the same next door");
            last = kinds;
            looks.add(kinds);
        }
        assertTrue(looks.size() >= 11, looks.size() + " looks in 12 homes");
        // The same house in two parts of the world: what most homes have in one of them is not what they have in the other.
        Map<CityFront.Kit, Map<Block, Integer>> common = new HashMap<>();
        for (Inside in : all()) for (Block kind : in.kinds()) common.computeIfAbsent(in.kit, k -> new HashMap<>()).merge(kind, 1, Integer::sum);
        assertEquals(KITS.size(), common.size());
        Set<Block> japan = common.get(CityFront.JAPANESE).keySet(), germany = common.get(CityFront.GERMAN).keySet();
        assertTrue(japan.contains(Blocks.OCHRE_FROGLIGHT) && !germany.contains(Blocks.OCHRE_FROGLIGHT));
        assertTrue(japan.stream().filter(kind -> !germany.contains(kind)).count() >= 6 && germany.stream().filter(kind -> !japan.contains(kind)).count() >= 6);
    }
}

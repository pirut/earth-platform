package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.Room;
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
        final List<Building> buildings = new ArrayList<>();
        Street(CityFront.Kit kit) { this.kit = kit; }
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return KITS.get(kit); }
        @Override public CityFront.Kit fronts(int x, int z, CityRoofKit roofs) { return kit; }
        @Override public CitySource.Features nearby(int x0, int z0, int width) {
            return new CitySource.Features(buildings, List.of(new Road(-60, -10, 90, -10, "residential", false, false, false, 0, 0, 0)));
        }
        CityBuilding add(long id, int x, int w, int d, int height) {
            Building made = new Building(id, List.of(new double[]{x, 0, x + w, 0, x + w, d, x, d}), height, 0, "", null, CityUse.HOME);
            buildings.add(made);
            return new CityBuilding(made, 1234, this);
        }
    }

    /** All that is inside the walls of a home, by place. */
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
        assertTrue(homes.size() > 100, homes.size() + " homes");
        return homes;
    }
    private static List<Inside> all;
    private static synchronized List<Inside> all() { return all == null ? all = homes() : all; }

    @Test void roomsAreThreeBlocksHigh() {
        int high = 0, storeys = 0;
        for (Inside in : all()) for (int f = 0; f < in.plan.floors(); f++) {
            storeys++;
            int clear = in.plan.floorHeight(f) - 1;
            assertTrue(clear >= 2);
            // Only the highest one can be lower, and both in a house of seven metres, where two storeys do not fit otherwise.
            assertTrue(clear >= 3 || f == in.plan.floors() - 1 || in.home.height == 7, "floor " + f + " of " + in.plan.floors() + " in " + in.home.height + " m");
            if (clear >= 3) high++;
            // What is planned is what is there: but for a lamp, a shelf or a chimney the block under the ceiling is free.
            int y = in.level(f), free = 0, floor = 0;
            for (var e : in.blocks.entrySet()) if (e.getKey().getY() == y + clear && in.plan.room(e.getKey().getX(), f, e.getKey().getZ()) != null) {
                floor++;
                if (e.getValue().isAir()) free++;
            }
            if (clear >= 3) assertTrue(free >= .6 * floor, free + " of " + floor);
        }
        assertTrue(high >= .7 * storeys, high + " of " + storeys + " storeys have three clear blocks");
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

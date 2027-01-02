package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CityKind;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.Town;
import io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.Walk;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.Furniture;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.Storeys;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Schools, hospitals, hotels and the kinds of shops in streets-v4, told from the blocks a player finds. */
class CityKindsTest {
    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    private static CityBuilding building(Town town, long id, CityUse use, CityKind kind, int height, double... outline) {
        Building b = new Building(id, List.of(outline), height, 0, "", null, use, kind);
        town.buildings.add(b);
        return town.building(b, 1234);
    }

    private static Walk walk(long id, CityUse use, CityKind kind, int height, double... outline) {
        CityBuilding b = building(new Town(), id, use, kind, height, outline);
        assertFalse(b.home, use + " " + kind);
        return new Walk(b);
    }

    /** What a player sees first, and how much of it there has to be in a room of 24 by 18 blocks. */
    private record Look(CityUse use, CityKind kind, int least, Predicate<Block> what) { }

    private static final List<Look> LOOKS = List.of(
            new Look(CityUse.FOOD, CityKind.RESTAURANT, 12, b -> b == Blocks.CANDLE),
            new Look(CityUse.FOOD, CityKind.FAST_FOOD, 200, b -> b == Blocks.WHITE_TERRACOTTA),
            new Look(CityUse.FOOD, CityKind.CAFE, 1, b -> b == Blocks.CAKE),
            new Look(CityUse.FOOD, CityKind.BAR, 6, b -> b == Blocks.GREEN_STAINED_GLASS || b == Blocks.BROWN_STAINED_GLASS || b == Blocks.ORANGE_STAINED_GLASS || b == Blocks.RED_STAINED_GLASS || b == Blocks.YELLOW_STAINED_GLASS),
            new Look(CityUse.FOOD, CityKind.BAKERY, 8, b -> b == Blocks.SMOOTH_SANDSTONE_SLAB || b == Blocks.CAKE),
            new Look(CityUse.RETAIL, CityKind.CLOTHES, 20, b -> b instanceof CarpetBlock),
            new Look(CityUse.RETAIL, CityKind.GROCER, 20, b -> b == Blocks.COMPOSTER),
            new Look(CityUse.RETAIL, CityKind.SALON, 8, b -> b == Blocks.LIGHT_BLUE_STAINED_GLASS_PANE),
            new Look(CityUse.RETAIL, CityKind.BANK, 3, b -> b == Blocks.LIGHT_BLUE_STAINED_GLASS_PANE),
            new Look(CityUse.RETAIL, CityKind.CHEMIST, 10, b -> b == Blocks.LIME_CONCRETE || b == Blocks.LIME_CANDLE || b == Blocks.GREEN_CANDLE),
            new Look(CityUse.RETAIL, CityKind.BOOKS, 60, b -> b == Blocks.BOOKSHELF),
            new Look(CityUse.RETAIL, CityKind.HARDWARE, 6, b -> b == Blocks.CRAFTING_TABLE),
            new Look(CityUse.HEALTH, CityKind.SURGERY, 4, b -> b == Blocks.LIGHT_BLUE_CARPET),
            new Look(CityUse.CIVIC, CityKind.LIBRARY, 80, b -> b == Blocks.BOOKSHELF),
            new Look(CityUse.CULTURE, CityKind.MUSEUM, 12, b -> b == Blocks.CALCITE),
            new Look(CityUse.CULTURE, CityKind.STAGE, 40, b -> b == Blocks.CRIMSON_STAIRS));

    @Test void everyKindLooksItsPart() {
        for (Look look : LOOKS) {
            Walk walk = walk(6, look.use, look.kind, 5, CityIndoorsTest.box(0, 0, 26, 20));
            assertFalse(walk.floors(look.kind.toString()).isEmpty(), look.kind.toString());
            int found = walk.count(look.what::test);
            assertTrue(found >= look.least, look.kind + ": " + found);
        }
    }

    /** All of a room can be walked to, and is lit, in every shape: small, long, turned and with more storeys. */
    @Test void everyKindCanBeWalkedThrough() {
        List<Look> all = new ArrayList<>(LOOKS);
        for (CityUse use : new CityUse[]{CityUse.LODGING, CityUse.EDUCATION, CityUse.HEALTH, CityUse.RETAIL, CityUse.FOOD}) all.add(new Look(use, CityKind.NONE, 0, b -> true));
        all.parallelStream().forEach(look -> {
            for (int angle : new int[]{0, 17, 45}) for (double[] size : new double[][]{{8, 9, 13}, {24, 13, 17}, {46, 30, 9}, {34, 34, 22}}) for (int id = 0; id < 2; id++) {
                CityBuilding b = building(new Town(), 40 + 9 * id, look.use, look.kind, (int) size[2], CityIndoorsTest.turned(CityIndoorsTest.box(0, 0, size[0], size[1]), angle));
                if (b.home) continue;
                String name = look.use + " " + look.kind + " " + size[0] + " by " + size[1] + " at " + angle;
                // The walk leaves out storeys with hardly a block to stand on, as there are in the smallest.
                assertTrue(!new Walk(b).floors(name).isEmpty() || size[0] < 9, name);
            }
        });
    }

    @Test void aSchoolHasClassroomsOffACorridor() {
        for (int angle : new int[]{0, 30}) {
            Walk school = walk(12, CityUse.EDUCATION, CityKind.NONE, 13, CityIndoorsTest.turned(CityIndoorsTest.box(0, 0, 60, 18), angle));
            int floors = school.floors("school").size();
            assertTrue(floors >= 2);
            assertTrue(school.count(b -> b instanceof DoorBlock) >= 2 * 5 * floors, "doors");
            assertTrue(school.count(b -> b == Blocks.WARPED_TRAPDOOR) >= 8 * floors, "boards " + school.count(b -> b == Blocks.WARPED_TRAPDOOR));
            assertTrue(school.count(b -> b instanceof StairBlock) >= 80 * floors, "desks and chairs " + school.count(b -> b instanceof StairBlock));
        }
        // One of the lower buildings is a gym: one high room with little in it.
        int gyms = 0;
        for (int id = 0; id < 64; id += 8) {
            Walk gym = walk(id, CityUse.EDUCATION, CityKind.NONE, 9, CityIndoorsTest.box(0, 0, 32, 20));
            if (gym.count(b -> b == Blocks.BLUE_CARPET) < 12) continue;
            gyms++;
            assertEquals(1, gym.floors("gym").size());
            assertTrue(gym.count(b -> b == Blocks.LADDER) >= 3, "bars");
        }
        assertEquals(2, gyms);
    }

    /** A shed of a school has too little room for desks before a board, but it still has its lamp. */
    @Test void aShedOfASchoolIsLit() {
        for (double[] size : new double[][]{{5, 5}, {6, 5}, {7, 6}, {8, 6}}) for (int height = 3; height <= 5; height++) for (int id = 0; id < 4; id++) {
            CityBuilding b = building(new Town(), 60 + id, CityUse.EDUCATION, CityKind.NONE, height, CityIndoorsTest.box(0, 0, size[0], size[1]));
            if (b.entered) new Walk(b).floors("shed " + size[0] + " by " + size[1] + ", " + height + " high, " + (60 + id));
        }
    }

    /** A wing that has room for a corridor and hardly anything beside it is one long ward with beds along its walls, and not an empty hall. */
    @Test void aNarrowWingOfAHospitalIsOneWard() {
        for (int angle : new int[]{0, 25, 45}) {
            Walk wing = walk(8, CityUse.HEALTH, CityKind.NONE, 9, CityIndoorsTest.turned(CityIndoorsTest.box(0, 0, 60, 8), angle));
            assertEquals(2, wing.floors("wing").size());
            int beds = wing.count(b -> b == Blocks.LIGHT_BLUE_CARPET);
            assertTrue(beds >= 16, "beds at " + angle + ": " + beds);
        }
    }

    /** Under white or light grey ceilings with the lamps in them, and no lantern: a hospital, a school, offices and a shop below others. */
    @Test void brightRoomsHaveLightCeilingsAndNoLanterns() {
        int hung = 0, windows = 0;
        Set<Block> light = Set.of(Blocks.WHITE_CONCRETE, Blocks.WHITE_WOOL, Blocks.PEARLESCENT_FROGLIGHT);
        for (CityUse use : new CityUse[]{CityUse.HEALTH, CityUse.EDUCATION, CityUse.OFFICE, CityUse.RETAIL, CityUse.LODGING}) for (int id = 0; id < 4; id++) {
            CityBuilding b = building(new Town(), 20 + id, use, CityKind.NONE, 18, CityIndoorsTest.turned(CityIndoorsTest.box(0, 0, 46, 20), 20));
            var s = b.rooms().storeys;
            int lamps = 0, mats = 0;
            for (int z = (int) b.minZ; z <= b.maxZ; z++) for (int x = (int) b.minX; x <= b.maxX; x++) {
                CityBuilding.Slice column = b.sample(x + .5, z + .5, 1);
                // Stairs have a tone of their own.
                if (column == null || column.edge() || s.stairwell(x, 0, z)) continue;
                int last = s.floors() - 1, high = s.base(last + 1) - 1;
                if (high - s.base(last) > 2 && !s.use(last).name().equals("FLATS") && s.at(x, high, z) == HomeCell.AIR) {
                    boolean window = column.state(b.bottom() + high + 1, 1, CitySampling.NEAR).getBlock() instanceof net.minecraft.world.level.block.StainedGlassBlock;
                    assertEquals(window ? Blocks.AIR : Blocks.SMOOTH_QUARTZ_SLAB, column.state(b.bottom() + high, 1, CitySampling.NEAR).getBlock(), use + ": under the roof");
                    if (window) windows++;
                    hung++;
                }
                for (int f = 0; f + 1 < s.floors(); f++) {
                    String where = use + " " + id + " floor " + f + ", a " + s.use(f) + " under a " + s.use(f + 1);
                    int top = s.base(f + 1), cell = s.at(x, top - 1, z);
                    // The fire in a chimney is one.
                    for (int h = s.base(f) + 1; h < top; h++) if (HomeCell.element(s.at(x, h, z)) == Element.LIGHT) assertFalse(column.state(b.bottom() + h, 1, CitySampling.NEAR).is(Blocks.LANTERN) && !s.use(f).cosy(), where);
                    if (s.use(f).cosy() || s.use(f).name().equals("FLATS") || cell == -1 || s.at(x, top, z) != 0) continue;
                    BlockState over = column.state(b.bottom() + top, 1, CitySampling.NEAR);
                    assertTrue(light.contains(over.getBlock()), where + " " + over);
                    if (!over.is(Blocks.PEARLESCENT_FROGLIGHT)) continue;
                    lamps++;
                    BlockState mat = column.state(b.bottom() + top + 1, 1, CitySampling.NEAR);
                    assertFalse(mat.isAir(), where + ": the floor shines");
                    if (mat.getBlock() instanceof CarpetBlock) mats++;
                }
            }
            assertTrue(lamps >= 5 * (s.floors() - 1) && mats > lamps / 3, use + ": " + lamps + " lamps, " + mats + " mats in " + s.floors() + " storeys");
        }
        assertTrue(hung > 3000 && windows > 100, hung + " blocks of ceiling under roofs, " + windows + " below windows");
    }

    /** A tower that steps back has a roof over the rooms that end there, and a ceiling under it. */
    @Test void terracesHaveCeilingsToo() {
        CityBuilding b = building(new Town(), 23, CityUse.OFFICE, CityKind.NONE, 150, CityIndoorsTest.box(0, 0, 60, 52));
        var s = b.rooms().storeys;
        int hung = 0;
        for (int f = 0; f + 1 < s.floors(); f++) for (int z = (int) b.minZ; z <= b.maxZ; z++) for (int x = (int) b.minX; x <= b.maxX; x++) {
            int high = s.base(f + 1) - 1;
            if (!s.inside(x, f, z) || s.inside(x, f + 1, z) || s.stairwell(x, f, z) || s.at(x, high, z) != HomeCell.AIR || high - s.base(f) < 3) continue;
            assertEquals(Blocks.SMOOTH_QUARTZ_SLAB, b.sample(x + .5, z + .5, 1).state(b.bottom() + high, 1, CitySampling.NEAR).getBlock(), "over storey " + f + " at " + x + ", " + z);
            hung++;
        }
        assertTrue(hung > 100, hung + " blocks of ceiling under terraces");
    }

    /** Candles, pots and cakes stand on something flat, and a crate gives nothing away. */
    @Test void goodsStandOnShelves() {
        int goods = 0;
        for (Look look : LOOKS) for (int id = 6; id < 10; id++) {
            Walk walk = walk(id, look.use, look.kind, 5, CityIndoorsTest.box(0, 0, 30, 22));
            for (int i = walk.w * walk.d; i < walk.blocks.length; i++) {
                BlockState state = walk.blocks[i], below = walk.blocks[i - walk.w * walk.d];
                if (state.is(Blocks.COMPOSTER)) assertTrue(state.getValue(net.minecraft.world.level.block.ComposterBlock.LEVEL) < 7, look.kind + ": a full crate");
                if (!(state.getBlock() instanceof net.minecraft.world.level.block.CandleBlock || state.getBlock() instanceof net.minecraft.world.level.block.FlowerPotBlock || state.is(Blocks.CAKE))) continue;
                goods++;
                assertTrue(below.isFaceSturdy(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO, net.minecraft.core.Direction.UP, net.minecraft.world.level.block.SupportType.CENTER), look.kind + ": " + state + " on " + below);
            }
        }
        assertTrue(goods > 300, goods + " small things");
    }

    /** In high bright halls the lamps hang on chains, and the light hangs on down from there. */
    @Test void tubesOnChainsHangDown() {
        int hung = 0;
        for (Look look : LOOKS) for (int id = 6; id < 9; id++) for (int height : new int[]{5, 9, 12}) {
            Walk walk = walk(id, look.use, look.kind, height, CityIndoorsTest.box(0, 0, 34, 24));
            for (int i = 0; i < walk.blocks.length - walk.w * walk.d; i++) if (walk.blocks[i].is(Blocks.END_ROD) && walk.blocks[i + walk.w * walk.d].is(Blocks.CHAIN)) {
                hung++;
                assertEquals(net.minecraft.core.Direction.DOWN, walk.blocks[i].getValue(net.minecraft.world.level.block.EndRodBlock.FACING), look.kind + " " + height);
            }
        }
        assertTrue(hung > 10, hung + " lamps on chains");
    }

    /** Nobody lives or works by the light of a torch today, and there is a mat inside the front door. */
    @Test void noTorchesInFlatsOfficesAndShops() {
        int mats = 0;
        for (CityUse use : new CityUse[]{CityUse.HOME, CityUse.OFFICE, CityUse.RETAIL, CityUse.LODGING}) for (int height : new int[]{3, 7, 14, 22}) {
            CityBuilding b = building(new Town(), 30 + height, use, CityKind.NONE, height, CityIndoorsTest.box(0, 0, 44, 20));
            if (b.home || b.rooms().storeys == null) continue;
            Walk walk = new Walk(b);
            walk.floors(use + " " + height);
            assertEquals(0, walk.count(s -> s == Blocks.WALL_TORCH || s == Blocks.TORCH), use + " " + height);
            if (!List.of("FLATS", "LOBBY", "OFFICES", "ROOMS").contains(uses(b).getFirst())) continue;
            mats++;
            HomePlan door = b.door();
            boolean mat = false;
            for (int k = 1; k < 4; k++) mat |= b.sample(door.outX() - k * door.out().dx + .5, door.outZ() - k * door.out().dz + .5, 1).state(b.bottom() + 1, 1, CitySampling.NEAR).is(Blocks.GRAY_CARPET);
            assertTrue(mat, use + " " + height + ": a mat");
        }
        assertTrue(mats >= 6, mats + " mats");
    }

    /** What is planned for a cube is all that it reads, the lamps of the storey below too. */
    @Test void aCubeIsPlannedWithTheLampsUnderIt() {
        CityBuilding b = building(new Town(), 21, CityUse.OFFICE, CityKind.NONE, 40, CityIndoorsTest.box(0, 0, 46, 20));
        var s = b.rooms().storeys;
        for (int f = 2; f < 6; f++) for (int from = 0; from < 2; from++) {
            var fresh = building(new Town(), 21, CityUse.OFFICE, CityKind.NONE, 40, CityIndoorsTest.box(0, 0, 46, 20)).rooms().storeys;
            int low = s.base(f) + from;
            assertTrue(fresh.plan(0, 0, 15, 15, low, low + 1, true));
            long planned = fresh.bytes();
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) assertEquals(s.lampUnder(x, f, z), fresh.lampUnder(x, f, z));
            assertEquals(planned, fresh.bytes(), "planned while it was read");
        }
    }

    private static List<String> uses(CityBuilding b) {
        var storeys = b.rooms().storeys;
        return java.util.stream.IntStream.range(0, storeys.floors()).mapToObj(f -> storeys.use(f).toString()).toList();
    }

    /** A gallery can lie below flats, and one in a tower says nothing of its other storeys. But nobody lives over a museum as large as a block. */
    @Test void aLargeMuseumIsOneToItsRoof() {
        Walk large = walk(7, CityUse.CULTURE, CityKind.MUSEUM, 33, CityIndoorsTest.box(0, 0, 100, 50)), small = walk(7, CityUse.CULTURE, CityKind.MUSEUM, 40, CityIndoorsTest.box(0, 0, 20, 16));
        // The ground floor alone has some 300.
        assertTrue(large.count(b -> b == Blocks.CALCITE) > 1400, "stands " + large.count(b -> b == Blocks.CALCITE));
        assertTrue(small.count(b -> b == Blocks.CALCITE) < 30);
        List<String> tower = uses(building(new Town(), 7, CityUse.CULTURE, CityKind.MUSEUM, 80, CityIndoorsTest.box(0, 0, 40, 31)));
        assertEquals("MUSEUM", tower.getFirst());
        assertEquals(1, tower.stream().filter("MUSEUM"::equals).count(), tower.toString());
    }

    /** Two storeys on top of a tower are no shop, library or museum because they are only two. */
    @Test void aLowPieceOnATowerIsNoShop() {
        for (Look look : List.of(new Look(CityUse.RETAIL, CityKind.CLOTHES, 0, b -> true), new Look(CityUse.FOOD, CityKind.BAR, 0, b -> true), new Look(CityUse.CULTURE, CityKind.MUSEUM, 0, b -> true),
                new Look(CityUse.HEALTH, CityKind.SURGERY, 0, b -> true), new Look(CityUse.CIVIC, CityKind.LIBRARY, 0, b -> true))) {
            Town town = new Town();
            List<Building> parts = List.of(new Building(900, List.of(CityIndoorsTest.box(0, 0, 32, 28)), 40, 0, "", null, look.use, look.kind),
                    new Building(901, List.of(CityIndoorsTest.box(4, 4, 22, 20)), 49, 40, "", null, look.use, look.kind));
            town.buildings.addAll(parts);
            List<String> top = uses(town.building(parts.get(1), 1234));
            assertTrue(top.stream().allMatch(u -> u.equals("FLATS") || u.equals("OFFICES")), look.kind + " " + top);
        }
    }

    /** The subclass can say sweets or paintings where the class only says shop. */
    @Test void aShopWithSweetsOrPaintingsLooksLikeOne() {
        assertEquals("BAKERY", uses(building(new Town(), 5, CityUse.RETAIL, CityKind.BAKERY, 5, CityIndoorsTest.box(0, 0, 16, 12))).getFirst());
        assertEquals("MUSEUM", uses(building(new Town(), 5, CityUse.RETAIL, CityKind.MUSEUM, 5, CityIndoorsTest.box(0, 0, 16, 12))).getFirst());
    }

    /** Among homes a small building would have flats over its shop. That it has no storey for them changes nothing below. */
    @Test void aSmallShopAmongHomesIsStillAShop() {
        for (Look look : LOOKS) if (look.use == CityUse.RETAIL || look.use == CityUse.FOOD) {
            Town town = new Town();
            for (int k = 0; k < 4; k++) town.add(700 + k, CityUse.HOME, 8, CityIndoorsTest.box(20 + 12 * k, 0, 9, 9));
            assertEquals(List.of(look.kind.toString()), uses(building(town, 5, look.use, look.kind, 4, CityIndoorsTest.box(0, 0, 8, 7))));
        }
    }

    /** Bars on the wall of a gym go down to the floor, whatever else stands at the walls. */
    @Test void nothingStandsInTheBarsOfAGym() {
        int gyms = 0;
        for (int w = 18; w < 44; w += 2) for (int id = 0; id < 128; id += 32) {
            CityBuilding b = building(new Town(), id, CityUse.EDUCATION, CityKind.NONE, 9, CityIndoorsTest.turned(CityIndoorsTest.box(0, 0, w, 16 + id / 16), w % 4 == 0 ? 0 : 20));
            if (!uses(b).equals(List.of("GYM"))) continue;
            gyms++;
            var storeys = b.rooms().storeys;
            for (int z = (int) b.minZ; z < b.maxZ; z++) for (int x = (int) b.minX; x < b.maxX; x++) if (ladder(storeys.at(x, 3, z)))
                assertTrue(ladder(storeys.at(x, 2, z)) && ladder(storeys.at(x, 1, z)), "bars end over the floor in gym " + id + ", " + w + " wide");
        }
        assertTrue(gyms > 20, gyms + " gyms");
    }

    private static boolean ladder(int cell) {
        return cell != Storeys.NOT_INSIDE && HomeCell.element(cell) == Element.FURNITURE
                && HomeCell.furniture(cell) == Furniture.LADDER;
    }

    /** A cinema in a slim building has no place for a stage, and seats that look at nothing would be odd. */
    @Test void aTheatreWithoutAStageHasTables() {
        int tables = 0;
        for (int depth = 5; depth < 12; depth++) {
            Walk theatre = walk(6, CityUse.CULTURE, CityKind.STAGE, 7, CityIndoorsTest.box(0, 0, 5 + depth, depth));
            boolean seats = theatre.count(b -> b == Blocks.CRIMSON_STAIRS) > 0;
            if (seats) assertTrue(theatre.count(b -> b == Blocks.RED_WOOL) > 0, "nothing to look at, depth " + depth);
            else if (theatre.count(b -> b instanceof StairBlock || b instanceof net.minecraft.world.level.block.SlabBlock) > 0) tables++;
            else fail("nothing in it, depth " + depth);
        }
        assertTrue(tables > 0);
    }

    /** Where the rows do not fit across a narrow house they go along it. */
    @Test void aNarrowTheatreHasRowsAlongIt() {
        for (int angle = 0; angle < 360; angle += 90) {
            Walk theatre = walk(6, CityUse.CULTURE, CityKind.STAGE, 7, CityIndoorsTest.turned(CityIndoorsTest.box(0, 0, 17, 5), angle));
            int seats = theatre.count(b -> b == Blocks.CRIMSON_STAIRS);
            assertTrue(seats >= 5 && theatre.count(b -> b == Blocks.RED_WOOL) > 0, seats + " seats at " + angle);
        }
    }

    @Test void aHospitalHasWardsAndNobodySleepsThere() {
        Walk hospital = walk(8, CityUse.HEALTH, CityKind.NONE, 21, CityIndoorsTest.box(0, 0, 60, 20));
        int floors = hospital.floors("hospital").size();
        assertTrue(hospital.count(b -> b == Blocks.LIGHT_BLUE_CARPET) >= 12 * (floors - 1), "beds " + hospital.count(b -> b == Blocks.LIGHT_BLUE_CARPET));
        assertTrue(hospital.count(b -> b == Blocks.WATER_CAULDRON) >= 4 * (floors - 1), "basins");
        assertEquals(0, hospital.count(b -> b instanceof EntityBlock), "block entities");
    }

    @Test void aHotelRoomHasABedAndABath() {
        Walk hotel = walk(8, CityUse.LODGING, CityKind.OTHER, 21, CityIndoorsTest.box(0, 0, 60, 18));
        int floors = hotel.floors("hotel").size() - 1, beds = hotel.count(b -> b instanceof BedBlock) / 2;
        int toilets = hotel.count(b -> b == Blocks.QUARTZ_STAIRS);
        assertTrue(beds >= 9 * floors, beds + " beds");
        assertTrue(toilets >= 8 * floors, toilets + " baths");
        // A door to each room and one to its bath.
        assertTrue(hotel.count(b -> b instanceof DoorBlock && b != Blocks.IRON_DOOR) >= 2 * 16 * floors, "doors");
    }

    /** A shop the map has no point for is some kind too, and not every one the same. What the map does say it is. */
    @Test void shopsNextToEachOtherDiffer() {
        Set<String> goods = new HashSet<>(), food = new HashSet<>();
        for (int id = 0; id < 40; id++) {
            goods.add(building(new Town(), id, CityUse.RETAIL, CityKind.NONE, 5, CityIndoorsTest.box(0, 0, 16, 12)).rooms().storeys.use(0).toString());
            food.add(building(new Town(), id, CityUse.FOOD, CityKind.NONE, 5, CityIndoorsTest.box(0, 0, 16, 12)).rooms().storeys.use(0).toString());
            assertEquals("BOOKS", building(new Town(), id, CityUse.RETAIL, CityKind.BOOKS, 5, CityIndoorsTest.box(0, 0, 16, 12)).rooms().storeys.use(0).toString());
            assertEquals("SHOP", building(new Town(), id, CityUse.RETAIL, CityKind.OTHER, 5, CityIndoorsTest.box(0, 0, 16, 12)).rooms().storeys.use(0).toString(), "a kind with no rooms of its own");
        }
        assertTrue(goods.size() >= 6, goods.toString());
        assertTrue(food.size() >= 4, food.toString());
    }

    private static final Set<Block> TREASURE = Set.of(Blocks.IRON_BLOCK, Blocks.GOLD_BLOCK, Blocks.DIAMOND_BLOCK, Blocks.EMERALD_BLOCK, Blocks.LAPIS_BLOCK, Blocks.REDSTONE_BLOCK, Blocks.COAL_BLOCK,
            Blocks.COPPER_BLOCK, Blocks.QUARTZ_BLOCK, Blocks.SMOOTH_QUARTZ, Blocks.ANVIL, Blocks.SPONGE, Blocks.TNT, Blocks.OBSIDIAN, Blocks.GLOWSTONE, Blocks.SEA_LANTERN, Blocks.AMETHYST_BLOCK, Blocks.CHEST, Blocks.BARREL);

    /** No more than an oven or two holds anything, nothing is worth taking away by the stack, and nothing ticks but beds and ovens. */
    @Test void nothingToTake() {
        for (Look look : LOOKS) {
            Walk walk = walk(6, look.use, look.kind, 5, CityIndoorsTest.box(0, 0, 26, 20));
            assertTrue(walk.count(b -> b instanceof EntityBlock e && e.newBlockEntity(BlockPos.ZERO, b.defaultBlockState()) != null) <= 2, look.kind.toString());
            assertEquals(0, walk.count(TREASURE::contains), look.kind.toString());
        }
    }

    /** Filled from four threads, and by the columns in another order, a storey of rooms is the same. */
    @Test void theSameFromEveryThread() {
        for (CityUse use : new CityUse[]{CityUse.LODGING, CityUse.EDUCATION, CityUse.HEALTH}) {
            Map<Integer, BlockState[]> found = new HashMap<>();
            for (int run = 0; run < 2; run++) {
                CityBuilding b = building(new Town(), 12, use, CityKind.NONE, 17, CityIndoorsTest.turned(CityIndoorsTest.box(0, 0, 44, 19), 20));
                int x0 = (int) b.minX, z0 = (int) b.minZ, w = (int) (b.maxX - b.minX) + 1, d = (int) (b.maxZ - b.minZ) + 1;
                BlockState[] blocks = new BlockState[w * d * 16];
                var columns = java.util.stream.IntStream.range(0, w * d);
                (run == 0 ? columns : columns.map(i -> w * d - 1 - i).parallel()).forEach(i -> {
                    CityBuilding.Slice s = b.sample(x0 + i % w + .5, z0 + i / w + .5, 1);
                    for (int y = 0; y < 16; y++) blocks[i * 16 + y] = s == null || y + 64 > s.roof() ? null : s.state(64 + y, 1, CitySampling.NEAR);
                });
                found.put(run, blocks);
            }
            assertArrayEquals(found.get(0), found.get(1), use.toString());
        }
    }

    /** Styles before streets-v4 never ask what a building is, and far views never what is in it. */
    @Test void olderStylesAndFarViewsDoNotChange() {
        for (boolean streets : new boolean[]{false, true}) {
            List<List<BlockState>> seen = new ArrayList<>();
            for (CityKind kind : new CityKind[]{CityKind.NONE, CityKind.BOOKS}) {
                Town town = new Town();
                town.streets = streets;
                CityBuilding b = building(town, 5, CityUse.RETAIL, kind, 14, CityIndoorsTest.box(0, 0, 30, 20));
                List<BlockState> states = new ArrayList<>();
                int voxel = streets ? 4 : 1;
                for (int y = 64; y < 80; y += voxel) for (int z = 0; z < 20; z += voxel) for (int x = 0; x < 30; x += voxel) {
                    CityBuilding.Slice s = b.sample(x + .5, z + .5, voxel);
                    states.add(s == null || y > s.roof() ? null : s.state(y, voxel, streets ? CitySampling.FAR : CitySampling.NEAR));
                }
                seen.add(states);
            }
            assertEquals(seen.get(0), seen.get(1));
        }
    }
}

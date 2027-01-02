package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.box;
import static io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.turned;
import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CityKind;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.Town;
import io.earthplatform.minecraft.cubic.earth.CityIndoorsTest.Walk;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Thing;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Zone;
import io.earthplatform.minecraft.cubic.earth.rooms.Side;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Places of worship: many parts on the map, one high room in the world. */
class CityWorshipTest {
    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    /** A place of several parts, each an outline with where it starts and ends. */
    private static final class Place {
        final Town town = new Town();
        final Building whole;
        Place(CityKind kind, double... outline) { whole = new Building(900, List.of(outline), 30, 0, "", null, CityUse.WORSHIP, kind); }
        Place part(int base, int height, double... ring) {
            town.buildings.add(new Building(901 + town.buildings.size(), List.of(ring), height, base, "", null, whole.use(), whole.kind(), whole));
            return this;
        }
        CityBuilding[] made() { return town.buildings.stream().map(b -> town.building(b, 1234)).toArray(CityBuilding[]::new); }
        CityWorship worship() { return town.building(whole, 1234).worship(); }
    }

    /** A tower at the west end, a high nave with a roof of its own on top, and an aisle on each side. */
    private static Place basilica(int angle) {
        return new Place(CityKind.CHURCH, turned(box(0, 0, 70, 34), angle)).part(0, 20, turned(box(10, 10, 60, 14), angle)).part(0, 10, turned(box(10, 0, 60, 10), angle))
                .part(0, 10, turned(box(10, 24, 60, 10), angle)).part(0, 44, turned(box(0, 10, 10, 14), angle)).part(20, 30, turned(box(10, 10, 60, 14), angle));
    }

    /** What is wrong inside, by the blocks that are really there, or "in". */
    static String faults(String name, CityBuilding... parts) {
        CityWorship place = parts[0].place() == null ? parts[0].worship() : parts[0].place().worship();
        Sanctuary plan = place.plan;
        Walk walk = new Walk(parts);
        List<String> faults = new ArrayList<>();
        int free = 0, lost = 0, dark = 0, blocked = 0;
        for (int z = 0; z < plan.deep; z++) for (int x = 0; x < plan.wide; x++) {
            int c = z * plan.wide + x;
            if (plan.top(c) == 0) continue;
            int i = walk.at(plan.x0 + x - walk.x0, place.building.bottom() + 1 - walk.y0, plan.z0 + z - walk.z0), floor = walk.w * walk.d;
            if (plan.free(c)) {
                free++;
                if (!walk.stands(i)) blocked++;
                else if (!walk.seen[i]) lost++;
                if (walk.light[i] < 1) dark++;
            }
            for (int h = 1; h <= plan.top(c); h++, i += floor) {
                BlockState s = walk.blocks[i];
                boolean hangs = s.is(Blocks.CHAIN) || s.getBlock() instanceof LanternBlock && s.getValue(LanternBlock.HANGING);
                boolean lies = s.getBlock() instanceof CarpetBlock || s.getBlock() instanceof CandleBlock || s.getBlock() instanceof FlowerPotBlock || s.getBlock() instanceof LanternBlock && !hangs;
                if (hangs && !walk.blocks[i + floor].is(Blocks.CHAIN) && !walk.blocks[i + floor].isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, Direction.DOWN))
                    faults.add("a lamp on " + walk.blocks[i + floor]);
                if (lies && !walk.blocks[i - floor].isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, Direction.UP)) faults.add(s + " on " + walk.blocks[i - floor]);
                for (int step : new int[]{-1, 1, -plan.wide, plan.wide}) if (plan.top(c + step) < h) {
                    BlockState beside = walk.blocks[i + (Math.abs(step) == 1 ? step : step / plan.wide * walk.w)];
                    if (beside.isAir() || beside.getBlock() instanceof SlabBlock || beside.getBlock() instanceof StairBlock) faults.add("open to the outside at " + x + ", " + h + ", " + z);
                }
                if (s.getBlock() instanceof EntityBlock || s.getBlock() instanceof FallingBlock || s.isRandomlyTicking()) faults.add("no block for a church: " + s);
            }
            // The ceiling has no holes.
            if (walk.blocks[i].isAir()) faults.add("a hole over " + x + ", " + z);
        }
        if (free == 0) faults.add("no room");
        if (lost + dark + blocked > 0) faults.add("of " + free + " free blocks " + lost + " lost, " + dark + " dark, " + blocked + " blocked");
        return faults.isEmpty() ? "in" : name + ": " + faults.stream().distinct().limit(5).toList();
    }

    @Test void aChurchOfManyPartsIsOneHighRoom() {
        for (int angle : new int[]{0, 12, 30, 90}) {
            Place church = basilica(angle);
            CityWorship place = church.worship();
            Sanctuary plan = place.plan;
            assertEquals("in", faults("at " + angle, church.made()));
            int seats = 0, open = 0, high = 0;
            for (int i = 0; i < plan.wide * plan.deep; i++) {
                if (plan.top(i) > 0) open++;
                high = Math.max(high, plan.top(i));
                if (plan.thing(i) == Thing.SEAT) seats++;
            }
            // Nave, aisles and the foot of the tower are all of it, and the roof on top is seen from below.
            assertTrue(open > .75 * 70 * 30, angle + ": " + open);
            assertTrue(high >= 24, angle + ": " + high + " high");
            assertTrue(seats > 90, angle + ": " + seats + " seats");
            assertFalse(place.gates().isEmpty());
        }
    }

    /** A narrow choir has a lower roof than the nave it is one outline with, and where that roof begins it can be slabs. */
    @Test void nobodyLooksOutOverALowRoof() {
        Random random = new Random(7);
        List<String> wrong = new ArrayList<>();
        for (int run = 0; run < 200; run++) {
            int half = 6 + random.nextInt(8), narrow = 3 + random.nextInt(half - 4), choir = 6 + random.nextInt(10), height = 8 + random.nextInt(8), angle = random.nextInt(4) * 10;
            Town town = new Town();
            town.roofs = run % 2 == 0 ? CityRoofKit.RED_TILE : CityRoofKit.SOUTHERN;
            double[] outline = {0, -half, 40, -half, 40, -narrow, 40 + choir, -narrow, 40 + choir, narrow, 40, narrow, 40, half, 0, half};
            Building church = new Building(900, List.of(turned(outline, angle)), height, 0, "", null, CityUse.WORSHIP, CityKind.CHURCH);
            town.buildings.add(church);
            String found = faults("run " + run, town.building(church, 1234));
            if (!found.equals("in")) wrong.add(found);
        }
        assertEquals(List.of(), wrong);
    }

    /** The altar is at the east end of a church that lies so, and else away from the street. Mosques look towards Mecca. */
    @Test void peopleLookTheRightWay() {
        assertEquals(Side.EAST, basilica(0).worship().plan.toward);
        assertEquals(Side.EAST, basilica(180).worship().plan.toward);
        assertEquals(Side.SOUTH, basilica(90).worship().plan.toward);
        Object[][] mosques = {{0., Side.EAST}, {39.8, Side.SOUTH}, {100., Side.WEST}};
        for (Object[] m : mosques) {
            Place mosque = new Place(CityKind.MOSQUE, box(0, 0, 30, 30)).part(0, 12, box(0, 0, 30, 30));
            mosque.town.longitude = (double) m[0];
            Sanctuary plan = mosque.worship().plan;
            assertEquals(m[1], plan.toward, "from " + m[0]);
            for (int i = 0; i < plan.wide * plan.deep; i++) assertNotEquals(Thing.SEAT, plan.thing(i));
            assertEquals("in", faults("mosque", mosque.made()));
        }
    }

    /** The map of a world can be turned: in Tokyo on this one, east is up. */
    @Test void aTurnedMapHasItsOwnEast() {
        BteDymaxionProjection bte = new BteDymaxionProjection();
        double[] tokyo = bte.toBlock(35.68, 139.76);
        double[] east = bte.eastUnit(tokyo[0], tokyo[1]);
        assertTrue(east[1] < -.9, Arrays.toString(east));
        for (boolean turned : new boolean[]{false, true}) {
            Place mosque = new Place(CityKind.MOSQUE, box(0, 0, 30, 30)).part(0, 12, box(0, 0, 30, 30));
            mosque.town.latitude = 35.68;
            mosque.town.longitude = 139.76;
            Place church = basilica(90);
            if (turned) mosque.town.east = church.town.east = east;
            // Mecca lies to the west-northwest.
            assertEquals(turned ? Side.SOUTH : Side.WEST, mosque.worship().plan.toward);
            assertEquals(turned ? Side.NORTH : Side.SOUTH, church.worship().plan.toward);
        }
    }

    /** One looks out of the high windows, over the roofs of the aisles. */
    @Test void highWindowsHaveTheRoomBehindThem() {
        for (int angle : new int[]{0, 12}) {
            Place church = basilica(angle);
            Sanctuary plan = church.worship().plan;
            Walk walk = new Walk(church.made());
            int panes = 0, seen = 0, base = 65 - walk.y0;
            for (int z = 1; z < walk.d - 1; z++) for (int x = 1; x < walk.w - 1; x++) for (int y = base + 20; y < walk.h; y++) {
                if (!(walk.blocks[walk.at(x, y, z)].getBlock() instanceof StainedGlassBlock)) continue;
                panes++;
                boolean room = false;
                for (Side side : Side.values()) {
                    int i = plan.index(walk.x0 + x + side.dx, walk.z0 + z + side.dz);
                    room |= i >= 0 && plan.top(i) >= y - base;
                }
                if (room) seen++;
            }
            assertTrue(panes > 200 && seen > .8 * panes, angle + ": " + seen + " of " + panes + " panes");
            assertEquals("in", faults("at " + angle, church.made()));
        }
    }

    /** A nave, a transept and a choir, each a part of its own, with aisles. Nothing stands between the door and the altar. */
    private static Place cross(int transept, int angle) {
        int choir = 50 + transept;
        return new Place(CityKind.CHURCH, turned(box(0, -14, choir + 24, 62), angle)).part(0, 24, turned(box(0, 10, 50, 14), angle)).part(0, 11, turned(box(0, 0, 50, 10), angle))
                .part(0, 11, turned(box(0, 24, 50, 10), angle)).part(0, 30, turned(box(50, -14, transept, 62), angle)).part(0, 24, turned(box(choir, 10, 24, 14), angle));
    }

    private static double way(Sanctuary plan, String name) throws Exception {
        var field = Sanctuary.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getDouble(plan);
    }

    @Test void theWayToTheAltarIsFree() throws Exception {
        for (int transept = 8; transept < 16; transept++) for (int angle : new int[]{0, 17}) {
            Place church = cross(transept, angle);
            Sanctuary plan = church.worship().plan;
            String name = transept + " at " + angle;
            assertEquals("in", faults(name, church.made()));
            // The way it found itself can be half a degree off.
            double ax = way(plan, "ax"), az = way(plan, "az"), cx = 0, cz = 0;
            assertEquals(1, ax * Math.cos(Math.toRadians(angle)) + az * Math.sin(Math.toRadians(angle)), 1e-3, name);
            int altar = 0, aisles = 0, left = 0, right = 0;
            for (int i = 0; i < plan.wide * plan.deep; i++) {
                int x = plan.x0 + i % plan.wide, z = plan.z0 + i / plan.wide;
                if (plan.zone(i) == Zone.WAY) assertTrue(plan.thing(i) == Thing.NONE, name + ": a " + plan.thing(i) + " in the way");
                if (plan.thing(i) == Thing.ALTAR || plan.thing(i) == Thing.ALTAR_END) { altar++; cx += x + .5; cz += z + .5; }
            }
            assertTrue(altar > 0, name);
            cx /= altar; cz /= altar;
            for (int i = 0; i < plan.wide * plan.deep; i++) {
                double x = plan.x0 + i % plan.wide + .5 - cx, z = plan.z0 + i / plan.wide + .5 - cz, v = ax * z - az * x;
                if (plan.thing(i) == Thing.SEAT && Math.abs(v) > 8) aisles++;
                if (plan.thing(i) == Thing.PILLAR) { if (v < 0) left++; else right++; }
            }
            assertTrue(aisles > 40, name + ": " + aisles + " seats in the aisles");
            assertTrue(left >= 6 && Math.abs(left - right) <= (angle == 0 ? 0 : 4), name + ": pillars " + left + " and " + right);
            for (double d = 2; d < 50 + transept + 10; d++) {
                // At an angle the way has steps.
                boolean free = false;
                for (int v = angle == 0 ? 0 : -1; v <= (angle == 0 ? 0 : 1); v++) free |= plan.free(plan.index((int) Math.floor(cx - ax * d - az * v), (int) Math.floor(cz - az * d + ax * v)));
                assertTrue(free, name + ": something before the altar at " + d);
            }
        }
    }

    /** From afar a window has the colour it has from near. */
    @Test void windowsKeepTheirColour() {
        int same = 0;
        for (CityBuilding part : basilica(12).made()) for (int z = (int) part.minZ; z < part.maxZ; z++) for (int x = (int) part.minX; x < part.maxX; x++) {
            CityBuilding.Slice s = part.sample(x + .5, z + .5, 1);
            if (s == null || !s.edge()) continue;
            for (int y = part.bottom(); y < s.roof(); y++) {
                BlockState near = s.state(y, 1, CitySampling.NEAR), far = s.state(y, 1, CitySampling.FAR);
                if (!(near.getBlock() instanceof StainedGlassBlock)) continue;
                assertEquals(near, far);
                same++;
            }
        }
        assertTrue(same > 200, same + " panes");
    }

    /** An office that the map has on top of a church gets no stairs from it, as the church has none. */
    @Test void noStairsLeadOutOfAChurch() {
        Place church = new Place(CityKind.CHURCH, box(0, 0, 60, 40)).part(0, 6, box(0, 0, 60, 40));
        Building office = new Building(950, List.of(box(10, 8, 40, 24)), 30, 6, "", null, CityUse.OFFICE);
        church.town.buildings.add(office);
        CityBuilding b = church.town.building(office, 1234);
        assertTrue(b.entered);
        assertNull(b.rooms().storeys);
        assertNotNull(church.worship().plan);
    }

    /** Whichever part or thread asks first, and in whatever order the map has them. */
    @Test void everyPartHasTheSamePlan() throws Exception {
        List<String> plans = new ArrayList<>();
        for (int run = 0; run < 4; run++) {
            Place church = basilica(12);
            if (run % 2 == 1) Collections.reverse(church.town.buildings);
            List<CityBuilding> parts = new ArrayList<>(List.of(church.made()));
            if (run > 1) Collections.reverse(parts);
            try (var workers = Executors.newFixedThreadPool(4)) {
                for (var made : workers.invokeAll(parts.stream().map(b -> (Callable<CityWorship>) () -> b.place().worship()).toList())) plans.add(text(made.get().plan));
            }
        }
        for (String plan : plans) assertEquals(plans.getFirst(), plan);
    }

    private static String text(Sanctuary plan) {
        StringBuilder out = new StringBuilder(plan.x0 + " " + plan.z0 + " " + plan.wide);
        for (int i = 0; i < plan.wide * plan.deep; i++) out.append(' ').append(plan.top(i)).append(plan.thing(i)).append(plan.zone(i)).append(plan.lamp(i));
        return out.toString();
    }

    /** The tower of this one stands in open water, where nothing of a building is. */
    @Test void noRoomHangsOverWater() {
        Place church = basilica(0);
        church.town.wet = 9;
        Sanctuary plan = church.worship().plan;
        assertNotNull(plan);
        for (int i = 0; i < plan.wide * plan.deep; i++) assertTrue(plan.top(i) == 0 || plan.x0 + i % plan.wide > 9, "a room at " + (plan.x0 + i % plan.wide));
    }

    /** A chapel holds pews and an altar, and a place the map does not name a table and seats. */
    @Test void smallOnesAndUnnamedOnes() {
        for (CityKind kind : new CityKind[]{CityKind.CHURCH, CityKind.NONE}) {
            Place chapel = new Place(kind, box(0, 0, 14, 8)).part(0, 7, box(0, 0, 14, 8));
            Sanctuary plan = chapel.worship().plan;
            assertTrue(plan.small);
            List<Thing> allowed = kind == CityKind.CHURCH ? List.of(Thing.NONE, Thing.SEAT, Thing.ALTAR, Thing.ALTAR_END) : List.of(Thing.NONE, Thing.SEAT, Thing.TABLE, Thing.TABLE_END);
            int seats = 0;
            for (int i = 0; i < plan.wide * plan.deep; i++) {
                assertTrue(allowed.contains(plan.thing(i)), plan.thing(i).toString());
                if (plan.thing(i) == Thing.SEAT) seats++;
                if (plan.thing(i) == Thing.TABLE) {
                    CityBuilding.Slice s = chapel.made()[0].sample(plan.x0 + i % plan.wide + .5, plan.z0 + i / plan.wide + .5, 1);
                    assertTrue(s.state(chapel.made()[0].bottom() + 1, 1, CitySampling.NEAR).isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), "a table on nothing");
                }
            }
            assertTrue(seats >= 8, seats + " seats");
            assertEquals("in", faults(kind + " chapel", chapel.made()));
        }
    }

    /** Looking for a door, a second thread that comes just when the plan is there finds it too. */
    @Test void aDoorIsThereAsSoonAsThePlanIs() throws Exception {
        var field = CityBuilding.class.getDeclaredField("worship");
        field.setAccessible(true);
        for (int run = 0; run < 300; run++) {
            CityBuilding chapel = new Place(CityKind.CHURCH, box(0, 0, 14, 8)).part(0, 7, box(0, 0, 14, 8)).made()[0], place = chapel.place();
            AtomicReference<Object> found = new AtomicReference<>();
            CountDownLatch ready = new CountDownLatch(1);
            Thread other = new Thread(() -> {
                try {
                    ready.countDown();
                    while (field.get(place) == null) Thread.onSpinWait();
                    found.set(chapel.door().any());
                } catch (Throwable e) { found.set(e); }
            });
            other.start();
            ready.await();
            place.worship();
            other.join();
            assertEquals(true, found.get(), "run " + run);
        }
    }

    /** Whoever asks for the door first leaves the plan for the rooms. */
    @Test void aDoorAndTheRoomsTakeOnePlan() {
        Place church = basilica(0);
        AtomicInteger asked = new AtomicInteger();
        church.town.asked = asked::incrementAndGet;
        CityBuilding[] parts = church.made();
        for (CityBuilding part : parts) part.door();
        int once = asked.get();
        assertTrue(once > 0);
        System.gc();
        for (CityBuilding part : parts) assertNotNull(part.rooms().shrine);
        assertEquals(once, asked.get());
    }

    /** A flat part on top has no room of its own. The server thread gets its blocks at once, also while a worker plans the place. */
    @Test void aPartWithoutARoomAsksForNothing() throws Exception {
        Place church = new Place(CityKind.CHURCH, box(0, 0, 40, 20)).part(0, 20, box(0, 0, 40, 20)).part(20, 22, box(4, 4, 8, 8));
        CityBuilding[] parts = church.made();
        List<CityBuilding> closed = Arrays.stream(parts).filter(b -> !b.entered).toList();
        assertEquals(List.of(parts[1]), closed);
        CountDownLatch planning = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicInteger planned = new AtomicInteger();
        Thread worker = new Thread(() -> { parts[0].rooms(); planned.incrementAndGet(); });
        AtomicReference<Throwable> wrong = new AtomicReference<>();
        Thread server = new Thread(() -> {
            try {
                for (int round = 0; round < 2; round++) {
                    for (CityBuilding part : round == 0 ? closed : Arrays.stream(church.made()).filter(b -> !b.entered).toList()) {
                        int x = (int) part.minX, z = (int) part.minZ;
                        part.rooms();
                        for (int dx = 0; dx < 8; dx++) for (int dz = 0; dz < 8; dz++) {
                            CityBuilding.Slice s = part.sample(x + dx + .5, z + dz + .5, 1);
                            // Nor is it hollow and dark.
                            if (s != null) for (int y = part.bottom(); y <= s.roof(); y++) assertFalse(s.state(y, 1, CitySampling.NEAR).isAir());
                        }
                    }
                }
            } catch (Throwable e) { wrong.set(e); }
        });
        church.town.server = server;
        church.town.asked = () -> {
            if (Thread.currentThread() == server) throw new MissingTerrainException("the server thread asks for the map");
            planning.countDown();
            try { done.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
        };
        worker.start();
        assertTrue(planning.await(20, TimeUnit.SECONDS));
        server.start();
        server.join(20_000);
        boolean waits = server.isAlive();
        done.countDown();
        server.join();
        worker.join();
        assertFalse(waits, "the server thread waits");
        assertNull(wrong.get());
        assertEquals(1, planned.get());
        assertTrue(church.town.jobs.isEmpty());
    }

    /** All doors lead somewhere, also with the ground a block higher at one end. */
    @Test void everyDoorOpensIntoTheRoom() {
        for (int edge : new int[]{Integer.MAX_VALUE, 40}) {
            Place church = basilica(0);
            church.town.edge = edge;
            church.town.rise = 1;
            Walk walk = new Walk(church.made());
            int doors = 0;
            for (int i = walk.w * walk.d; i < walk.blocks.length; i++) if (walk.blocks[i].getBlock() instanceof DoorBlock) doors++;
            assertTrue(doors >= 2);
            walk.doors("church");
            assertEquals("in", faults("edge " + edge, church.made()));
        }
    }

    /** The server thread gives all of it to a worker, also if a door is the first it asks for, and comes back for it. */
    @Test void theServerThreadPlansNothing() throws Exception {
        for (boolean door : new boolean[]{true, false}) {
            Place church = basilica(0);
            CityBuilding[] parts = church.made();
            church.town.server = Thread.currentThread();
            for (CityBuilding part : parts) assertThrowsExactly(MissingTerrainException.class, door ? part::door : part::rooms);
            assertEquals(1, church.town.jobs.size(), "one plan for all parts");
            Thread worker = new Thread(church.town.jobs.removeFirst());
            worker.start();
            worker.join();
            int doors = 0;
            for (CityBuilding part : parts) {
                assertNotNull(part.rooms().shrine);
                if (part.door().any()) doors++;
            }
            assertTrue(doors > 0);
            assertTrue(church.town.jobs.isEmpty());
        }
    }

    @Test void olderStylesStaySolid() {
        Place church = basilica(0);
        church.town.streets = false;
        assertTrue(Arrays.stream(church.made()).noneMatch(b -> b.entered || b.place() != null));
    }
}

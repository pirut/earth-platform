package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Architecture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Use;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityTowersTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** A sloping street grid, so every footprint centre reads a different ground. */
    private record Town(boolean urban, boolean detailed, CityTowers towers) implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return 64 + Math.floorMod(Math.floorDiv(x, 7) + Math.floorDiv(z, 11), 5); }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 41.9; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return detailed; }
        @Override public boolean horizonCities() { return urban; }
        @Override public boolean urbanCities() { return urban; }
        @Override public CityTowers.Member tower(Building feature) {
            if (!urban) throw new AssertionError("only urban worlds group tower parts");
            return towers == null ? null : towers.member(feature);
        }
    }

    private static List<double[]> box(double x, double z, double w, double d) {
        return List.of(new double[]{x, z, x + w, z, x + w, z + d, x, z + d});
    }

    private static Building part(long id, double x, double z, double w, double d, int h, String colour) {
        return new Building(id, box(x, z, w, d), h, 0, colour);
    }

    /** Every footprint meeting the window, as CitySource's halo returns them. */
    private static CityTowers towers(List<Building> map) {
        return new CityTowers((x, z, width) -> {
            List<Building> out = new ArrayList<>();
            for (Building b : map) {
                double[] o = b.rings().getFirst();
                double minX = o[0], maxX = o[0], minZ = o[1], maxZ = o[1];
                for (int i = 0; i < o.length; i += 2) {
                    minX = Math.min(minX, o[i]); maxX = Math.max(maxX, o[i]);
                    minZ = Math.min(minZ, o[i+1]); maxZ = Math.max(maxZ, o[i+1]);
                }
                if (maxX >= x - 12 && minX <= x + width + 12 && maxZ >= z - 12 && minZ <= z + width + 12) out.add(b);
            }
            return out;
        });
    }

    private static Town town(List<Building> map) { return new Town(true, true, towers(map)); }

    // Nine 24-block tubes, as bundled towers are mapped: one part spans two tubes, heights differ,
    // two white masts stand in the tallest roof and a pale drum on a low corner.
    private static final Building NW = part(11, 0, 0, 24, 24, 200, "black");
    private static final Building N = part(12, 24, 0, 24, 24, 355, "black");
    private static final Building NE = part(13, 48, 0, 24, 24, 260, "black");
    private static final Building MID = part(14, 0, 24, 48, 24, 442, "black");
    private static final Building E = part(15, 48, 24, 24, 24, 355, "black");
    private static final Building SW = part(16, 0, 48, 24, 24, 260, "black");
    private static final Building S = part(17, 24, 48, 24, 24, 355, "black");
    private static final Building SE = part(18, 48, 48, 24, 24, 200, "black");
    private static final Building MAST_A = part(21, 8, 34, 4.5, 4.5, 527, "white");
    private static final Building MAST_B = part(22, 32, 34, 4.5, 4.5, 527, "white");
    private static final Building DRUM = part(23, 4, 4, 8, 8, 205, "#b7b1a6");
    private static final List<Building> TUBES = List.of(NW, N, NE, MID, E, SW, S, SE);
    private static final List<Building> BUNDLE;
    static {
        List<Building> all = new ArrayList<>(TUBES);
        all.addAll(List.of(MAST_A, MAST_B, DRUM));
        BUNDLE = List.copyOf(all);
    }

    @Test void landmarkEvidenceExcludesHostsAndMembers() {
        Building neighbour = part(51, 90, 0, 24, 90, 110, "black");
        Building mast = part(52, 20, 20, 4, 4, 140, "white");
        Building host = part(53, -20, -20, 140, 140, 120, "black");
        for (BuildingShape shape : List.of(
                new BuildingShape(54, false, true, new Architecture(Use.DOME, 37, 40, 30)),
                new BuildingShape(54, false, true, new Architecture(Use.CIVIC, 0, 0, 0)),
                new BuildingShape(54, true, true), new BuildingShape(54, true, false))) {
            Building landmark = new Building(54, box(0, 0, 90, 90), 54, 0, "black", null, shape);
            Town t = town(List.of(landmark, neighbour, mast));
            assertNull(t.tower(neighbour), "no shared wall with a landmark");
            assertNull(t.tower(mast), "a landmark cannot host a mast");
            assertNull(t.tower(landmark));
            assertNull(town(List.of(host, landmark)).tower(landmark), "a landmark cannot nest in a tower");
            CityBuilding b = new CityBuilding(landmark, 1234, t);
            if (!shape.complete()) assertNull(b.sample(45, 45, 1));
            else if (shape.pyramid()) {
                assertNotNull(b.pyramid);
                assertEquals(b.top, b.sample(45, 45, 1).roof());
                assertTrue(b.sample(1, 45, 1).roof() < b.top);
            } else if (shape.architecture().use() == Use.DOME) {
                assertEquals(CityGround.anchor(t, 37, 40), b.ground);
                assertTrue(b.sample(1, 45, 1).roof() < b.sample(45, 45, 1).roof());
            }
        }
    }

    @Test void sharedAnchorUsesDryStreetGradeAboveFalseWater() {
        CityTowers towers = towers(BUNDLE);
        CityPlan.Terrain flooded = new CityPlan.Terrain() {
            public boolean urbanCities() { return true; }
            public boolean detailedCities() { return true; }
            public CityTowers.Member tower(Building f) { return towers.member(f); }
            public int land(int x, int z) { return x == 24 && z == 36 ? 58 : x >= 48 ? 80 : 69; }
            public int water(int x, int z) { return 64; }
            public double latitude(int x, int z) { return 41.9; }
            public double scale(int x, int z) { return 1; }
        };
        assertEquals(69, CityGround.anchor(flooded, 24, 36));
        for (Building f : BUNDLE) {
            CityBuilding b = new CityBuilding(f, 1234, flooded);
            assertEquals(69, b.ground);
            assertEquals(69 + f.height(), b.top);
        }
    }

    @Test void normalizedColoursShareAFacadeButKeepSourceIds() {
        Building east = part(55, 24, 0, 24, 24, 170, " BLACK ");
        Town t = town(List.of(NW, east));
        assertEquals(NW.id(), t.tower(east).key());
        var a = new CityBuilding(NW, 1234, t);
        var b = new CityBuilding(east, 1234, t);
        assertEquals(NW.id(), a.id);
        assertEquals(east.id(), b.id);
        for (int step : new int[]{1, 2, 4, 8}) {
            var westFace = a.sample(.5, 10.5, step);
            var eastFace = b.sample(47.5, 10.5, step);
            assertEquals(westFace.along(), eastFace.along());
            for (int y = a.ground + 8; y < a.ground + 160; y += step)
                assertSame(westFace.state(y, step), eastFace.state(y, step));
        }
    }

    @Test void bundledPartsShareOneGroundAndFacade() {
        Town t = town(BUNDLE);
        CityBuilding anchor = new CityBuilding(MID, 1234, t);
        Set<Block> south = new HashSet<>();
        for (Building f : TUBES) {
            var m = t.tower(f);
            assertNotNull(m, "every tube joins");
            assertEquals(CityTowers.Role.JOINED, m.role());
            assertEquals(MID.id(), m.key(), "the tallest part anchors the facade");
            var b = new CityBuilding(f, 1234, t);
            assertEquals(anchor.ground, b.ground, "one ground datum");
            assertEquals(anchor.ground + f.height(), b.top, "the mapped height is kept");
        }
        for (Building f : List.of(SW, S, SE)) {
            var b = new CityBuilding(f, 1234, t);
            Set<Block> face = new HashSet<>();
            for (double x = f.rings().getFirst()[0] + .5; x < f.rings().getFirst()[0] + 24; x++) {
                var s = b.sample(x, 71.5, 1);
                assertNotNull(s);
                for (int y = b.ground + 20; y < b.ground + 180; y++) face.add(s.state(y, 1).getBlock());
            }
            if (south.isEmpty()) south.addAll(face);
            assertEquals(south, face, "the same curtain wall on every part");
        }
        Set<Block> dark = Set.of(Blocks.POLISHED_BLACKSTONE, Blocks.POLISHED_DEEPSLATE, Blocks.GRAY_STAINED_GLASS);
        assertTrue(dark.containsAll(south), "a mapped black tower stays dark: " + south);
        // A mullion runs unbroken from the lobby to the roof.
        var b = new CityBuilding(S, 1234, t);
        int mullions = 0;
        for (double x = 24.5; x < 48; x++) {
            var s = b.sample(x, 71.5, 1);
            boolean all = true;
            for (int y = b.ground + 5; y < b.top - 1; y++) all &= s.state(y, 1).is(Blocks.POLISHED_DEEPSLATE);
            if (all) mullions++;
        }
        assertTrue(mullions >= 4, "continuous vertical mullions");
    }

    @Test void windowColumnsRunOnAcrossParts() {
        Town t = town(BUNDLE);
        var west = new CityBuilding(SW, 1234, t);
        var middle = new CityBuilding(S, 1234, t);
        var east = new CityBuilding(SE, 1234, t);
        // Window columns count on from one origin, so a seam never restarts the bay.
        int previous = Integer.MIN_VALUE;
        for (double x = 1.5; x < 70; x++) {
            var b = x < 24 ? west : x < 48 ? middle : east;
            int along = b.sample(x, 71.5, 1).along();
            if (previous != Integer.MIN_VALUE) assertEquals(previous + 1, along, "continuous at x " + x);
            previous = along;
        }
    }

    @Test void realSetbacksStayAndInventedOnesGo() {
        Town t = town(BUNDLE);
        for (Building f : TUBES) {
            var b = new CityBuilding(f, 1234, t);
            double[] o = f.rings().getFirst();
            int highest = Integer.MIN_VALUE;
            for (double x = o[0] + .5; x < o[2]; x++) for (double z = o[1] + .5; z < o[5]; z++) {
                var s = b.sample(x, z, 1);
                assertTrue(s.roof() >= b.top - 1, "no invented terrace below the mapped roof");
                highest = Math.max(highest, s.roof());
                assertFalse(s.state(s.roof(), 1).is(Blocks.POLISHED_ANDESITE), "no invented roof housing");
            }
            assertEquals(b.top, highest);
        }
        CityBuilding anchor = new CityBuilding(MID, 1234, t);
        for (Building mast : List.of(MAST_A, MAST_B)) {
            var m = t.tower(mast);
            assertEquals(CityTowers.Role.SPIRE, m.role());
            var b = new CityBuilding(mast, 1234, t);
            assertEquals(anchor.ground + 527, b.top, "masts stand on the tower's ground");
            var s = b.sample(mast.rings().getFirst()[0] + 2, mast.rings().getFirst()[1] + 2, 1);
            assertTrue(s.state(b.top - 1, 1).is(Blocks.WHITE_CONCRETE) || s.state(b.top - 1, 1).is(Blocks.IRON_BLOCK),
                    "a mapped white mast stays white");
        }
        var drum = t.tower(DRUM);
        assertEquals(CityTowers.Role.NESTED, drum.role());
        assertEquals(anchor.ground + 205, new CityBuilding(DRUM, 1234, t).top);
    }

    @Test void sharedWallsOpenBelowTheLowerRoof() {
        Town t = town(BUNDLE);
        var mid = new CityBuilding(MID, 1234, t);
        var north = new CityBuilding(N, 1234, t);
        int ground = mid.ground;
        // Pick a storey's middle row so floor slabs don't hide the answer.
        int low = ground + 4 * 25 + 2, high = ground + 4 * 100 + 2;
        // MID's north face against N (355): open inside, then a facade above N's roof.
        var against = mid.sample(36.5, 24.5, 1);
        assertTrue(against.edge());
        assertTrue(against.state(low, 1).isAir(), "no dividing wall inside one tower");
        assertFalse(against.state(high, 1).isAir(), "a facade above the lower part");
        // N's side of the same wall is open too, and its roof has no rim against the taller part.
        var beside = north.sample(36.5, 23.5, 1);
        assertTrue(beside.state(low, 1).isAir());
        assertTrue(beside.state(beside.roof(), 1).is(Blocks.GRAY_CONCRETE), "a plain roof meets the taller wall");
        var rim = north.sample(36.5, .5, 1);
        assertTrue(rim.state(rim.roof(), 1).is(Blocks.POLISHED_BLACKSTONE), "the street side keeps its rim");
        // MID's north face above NW (200) is outside from 200 up: no hole.
        var aboveLow = mid.sample(12.5, 24.5, 1);
        assertTrue(aboveLow.state(ground + 4 * 40 + 2, 1).isAir(), "inside, below NW's roof");
        assertFalse(aboveLow.state(ground + 4 * 60 + 2, 1).isAir(), "outside, above NW's roof");
        // An exterior face of a joined part is still a facade.
        var outside = mid.sample(.5, 36.5, 1);
        assertFalse(outside.state(low, 1).isAir());
    }

    private static final Set<Integer> ROOFS = Set.of(200, 205, 260, 355, 442, 527);

    @Test void plansAgreeAcrossChunksAndLevels() {
        Town t = town(BUNDLE);
        int ground = new CityBuilding(MID, 1234, t).ground;
        for (int step : new int[]{1, 2, 4, 8}) {
            int span = 16 * step;
            int highest = Integer.MIN_VALUE;
            for (int cx = -span; cx < 80; cx += span) for (int cz = -span; cz < 80; cz += span) {
                // Every chunk resolves the parts it sees on its own, as near and far plans do.
                List<Building> seen = new ArrayList<>();
                for (Building b : BUNDLE) {
                    double[] o = b.rings().getFirst();
                    if (o[2] >= cx - 12 && o[0] <= cx + span + 12 && o[5] >= cz - 12 && o[1] <= cz + span + 12) seen.add(b);
                }
                CityPlan plan = CityPlan.build(cx, cz, step, t, new Features(seen, List.of()), f -> new CityBuilding(f, 1234, t));
                highest = Math.max(highest, plan.highest);
                for (var cell : plan.cells) if (cell != null && cell.top() > ground + 100) {
                    int h = cell.top() - ground;
                    assertTrue(ROOFS.contains(h) || ROOFS.contains(h + 1), "every roof sits on the shared datum: " + h);
                }
            }
            assertTrue(highest >= ground + 526, "masts top out on the datum at step " + step);
        }
        // A fresh grouping in another order, or from a clipped piece of a part, gives the same answers.
        CityTowers again = towers(BUNDLE);
        for (int i = BUNDLE.size() - 1; i >= 0; i--) {
            var a = t.tower(BUNDLE.get(i));
            var b = again.member(BUNDLE.get(i));
            assertEquals(a.role(), b.role());
            assertEquals(a.key(), b.key());
            assertEquals(a.datumX(), b.datumX());
            assertEquals(a.datumZ(), b.datumZ());
        }
        var piece = part(99, 0, 24, 20, 24, 442, "black");
        var m = again.member(piece);
        assertEquals(CityTowers.Role.JOINED, m.role());
        assertEquals(MID.id(), m.key(), "a tile-clipped piece joins its whole part");
    }

    @Test void separateTowersKeepTheirOwnLook() {
        List<List<Building>> pairs = List.of(
                // A party wall between differently coloured towers.
                List.of(part(31, 0, 0, 24, 24, 120, "black"), part(32, 24, 0, 24, 24, 90, "white")),
                // Unmapped colours are no evidence.
                List.of(part(33, 0, 0, 24, 24, 120, ""), part(34, 24, 0, 24, 24, 90, "")),
                // Touching only at a corner.
                List.of(part(35, 0, 0, 24, 24, 120, "black"), part(36, 24, 24, 24, 24, 90, "black")),
                // Across a street.
                List.of(part(37, 0, 0, 24, 24, 120, "black"), part(38, 34, 0, 24, 24, 90, "black")),
                // A short, offset run of wall.
                List.of(part(39, 0, 0, 24, 24, 120, "black"), part(40, 24, 21, 24, 24, 90, "black")),
                // A low neighbour is not a tower part.
                List.of(part(41, 0, 0, 24, 24, 120, "black"), part(42, 24, 0, 24, 24, 20, "black")));
        // The same urban world without the grouping hook: a lone tower must not change.
        Town plain = new Town(true, true, null);
        for (List<Building> map : pairs) {
            Town t = town(map);
            for (Building f : map) {
                assertNull(t.tower(f), "no join for " + map);
                var a = new CityBuilding(f, 1234, plain);
                var b = new CityBuilding(f, 1234, t);
                assertEquals(a.ground, b.ground);
                assertEquals(a.top, b.top);
                double[] o = f.rings().getFirst();
                for (int voxel : new int[]{1, 2, 4})
                    for (double x = o[0] + .5; x < o[2]; x += voxel) for (double z = o[1] + .5; z < o[5]; z += voxel) {
                        var p = a.sample(x, z, voxel);
                        var q = b.sample(x, z, voxel);
                        assertEquals(p.roof(), q.roof());
                        for (int y = p.bottom(); y <= p.roof(); y += 3) assertSame(p.state(y, voxel), q.state(y, voxel));
                    }
            }
        }
    }

    @Test void oversizedChainsAndOlderStylesStayAlone() {
        List<Building> row = new ArrayList<>();
        for (int i = 0; i < 30; i++) row.add(part(100 + i, i * 20, 0, 20, 20, 40 + i, "#808080"));
        Town t = town(row);
        for (Building f : row) assertNull(t.tower(f), "a whole street of one colour is not one tower");
        // Older pins never reach the hook (it throws here).
        for (Building f : BUNDLE) {
            new CityBuilding(f, 1234, new Town(false, true, null));
            new CityBuilding(f, 1234, new Town(false, false, null));
        }
    }
}

package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.MercatorGrid;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityBuildingTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private record Coast(double lat, int realm, boolean detailed, boolean warm, int survey) implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return lat; }
        @Override public int realm(int x, int z) { return realm; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return detailed; }
        @Override public boolean warmCoast(int x, int z) { return warm; }
        @Override public int surveyedHeight(Building feature) { return survey; }
    }

    private static final Coast WARM = new Coast(26.7, Ecoregions.NO_REALM, true, true, 0);

    private static List<double[]> box(double x, double z, double w, double d) {
        return List.of(new double[]{x, z, x + w, z, x + w, z + d, x, z + d});
    }

    /** A spread of footprints, so the warm-coast forms all turn up. */
    private static List<Building> district(int height, String colour) {
        List<Building> out = new ArrayList<>();
        for (int i = 0; i < 24; i++) out.add(new Building(900 + i * 31L, box(i * 97, i * 53, 26, 18), height, 0, colour));
        return out;
    }

    private static List<Face> facade(CityBuilding b, double x, double z, double w, int voxel) {
        List<Face> out = new ArrayList<>();
        for (double t = .5; t < w; t += voxel) {
            var s = b.sample(x + t, z + .5, voxel);
            if (s != null) out.add(new Face(s, voxel));
        }
        return out;
    }

    private record Face(CityBuilding.Slice s, int voxel) {
        BlockState at(int y) { return s.state(y, voxel, CitySampling.FAR); }
    }

    @Test void slicesKeepTheirExactBlockAndTheWayOut() {
        var rings = List.of(new double[]{-9, 4, 31, 4, 31, 28, -9, 28}, new double[]{4, 12, 4, 20, 18, 20, 18, 12});
        var b = new CityBuilding(new Building(5, rings, 12, 0, ""), 1234, WARM);
        assertNull(b.rooms(), "only streets-v4 has rooms");
        int seen = 0;
        for (int x = -9; x < 31; x++) for (int z = 4; z < 28; z++) {
            var s = b.sample(x + .5, z + .5, 1);
            if (s == null) continue;
            seen++;
            assertEquals(x, s.x());
            assertEquals(z, s.z());
            int out = (int) Math.ceil(s.inset());
            int ox = x + out * s.wall().getStepX(), oz = z + out * s.wall().getStepZ();
            String way = "from " + x + "," + z + " " + s.wall() + " " + s.inset() + " leads to " + ox + "," + oz;
            double outer = Math.min(Math.min(x + 9.5, 30.5 - x), Math.min(z - 3.5, 27.5 - z));
            if ((x < 4 || x >= 18) && (z < 12 || z >= 20) && s.inset() < outer - 1e-9) {
                // Nearest to a courtyard corner: no straight way through, so the longer leg towards it.
                double dx = (x < 4 ? 4 : 18) - x - .5, dz = (z < 12 ? 12 : 20) - z - .5;
                assertEquals(Math.max(Math.abs(dx), Math.abs(dz)), dx * s.wall().getStepX() + dz * s.wall().getStepZ(), 1e-9, way);
            } else assertTrue(ox < -9 || ox >= 31 || oz < 4 || oz >= 28 || ox >= 4 && ox < 18 && oz >= 12 && oz < 20, way);
        }
        assertEquals(40 * 24 - 14 * 8, seen);
    }

    @Test void legacyIgnoresTheNewHooksAndDetailAloneKeepsTheStyle() {
        String[] colours = {"", "beige", "#4f81bd", "white", "silver"};
        int[] heights = {5, 9, 20, 60, 120};
        var shapes = List.of(box(0, 0, 30, 16), box(0, 0, 10, 8), box(0, 0, 60, 45));
        for (Coast base : new Coast[]{new Coast(26.7, 0, false, false, 0), new Coast(48, Ecoregions.PALEARCTIC, false, false, 0)}) {
            Coast hooks = new Coast(base.lat(), base.realm(), false, true, 40);
            Coast detailed = new Coast(base.lat(), base.realm(), true, false, 0);
            for (var rings : shapes) for (int h : heights) for (String c : colours) for (long id = 1; id <= 4; id++) {
                var f = new Building(id, rings, h, 0, c);
                var a = new CityBuilding(f, 1234, base);
                for (Coast other : new Coast[]{hooks, detailed}) {
                    var b = new CityBuilding(f, 1234, other);
                    assertEquals(a.top, b.top);
                    for (int voxel : new int[]{1, 2, 4, 8}) {
                        for (double x = a.minX + .5; x < a.maxX; x += voxel) for (double z = a.minZ + .5; z < a.maxZ; z += voxel) {
                            var p = a.sample(x, z, voxel);
                            var q = b.sample(x, z, voxel);
                            assertEquals(p == null, q == null);
                            if (p == null) continue;
                            assertEquals(p.roof(), q.roof());
                            assertEquals(p.eave(), q.eave());
                            for (int y = p.bottom(); y <= p.roof(); y++) assertSame(p.state(y, voxel, CitySampling.FAR), q.state(y, voxel, CitySampling.FAR));
                        }
                    }
                }
            }
        }
    }

    @Test void surveyReplacesOnlyTheNominalFiveMetres() {
        Coast surveyed = new Coast(26.7, 0, true, false, 42);
        var rings = box(0, 0, 20, 14);
        assertEquals(64 + 42, new CityBuilding(new Building(1, rings, 5, 0, ""), 1234, surveyed).top);
        assertEquals(64 + 30, new CityBuilding(new Building(2, rings, 30, 0, ""), 1234, surveyed).top, "a mapped height wins");
        assertEquals(64 + 5, new CityBuilding(new Building(3, rings, 5, 3, ""), 1234, surveyed).top, "a mapped part keeps its height");
        var guessed = new CityBuilding(new Building(4, rings, 5, 0, ""), 1234, new Coast(26.7, 0, false, false, 42));
        var unsurveyed = new CityBuilding(new Building(4, rings, 5, 0, ""), 1234, new Coast(26.7, 0, true, false, 0));
        assertEquals(guessed.top, unsurveyed.top, "no survey falls back to the procedural estimate");
    }

    @Test void warmCoastKeepsTheMappedHighPointAndParts() {
        List<Building> all = new ArrayList<>();
        for (int h : new int[]{8, 12, 21, 45, 96, 150}) all.addAll(district(h, ""));
        all.add(new Building(5, box(0, 0, 10, 8), 9, 0, ""));
        for (Building f : all) {
            var b = new CityBuilding(f, 1234, WARM);
            int highest = Integer.MIN_VALUE;
            for (double x = b.minX + .5; x < b.maxX; x++) for (double z = b.minZ + .5; z < b.maxZ; z++) {
                var s = b.sample(x, z, 1);
                if (s == null) continue;
                assertTrue(s.roof() <= b.top);
                assertTrue(s.eave() >= s.bottom());
                highest = Math.max(highest, s.roof());
            }
            assertEquals(b.top, highest, "the measured roof stays the high point");
        }
        var rings = box(0, 0, 30, 16);
        for (long id = 1; id <= 16; id++) {
            var part = new CityBuilding(new Building(id, rings, 14, 12, ""), 1234, WARM);
            var edge = part.sample(4.5, .5, 1);
            assertEquals(78, edge.roof());
            assertTrue(edge.eave() >= edge.bottom());
        }
    }

    @Test void warmCoastSkylineStaysLightAtEveryDistance() {
        Set<Block> dark = Set.of(Blocks.GRAY_CONCRETE, Blocks.BLACK_CONCRETE, Blocks.POLISHED_BLACKSTONE,
                Blocks.CYAN_TERRACOTTA, Blocks.GRAY_TERRACOTTA, Blocks.POLISHED_DEEPSLATE);
        for (int h : new int[]{21, 45, 96}) for (Building f : district(h, "")) {
            var b = new CityBuilding(f, 1234, WARM);
            double x = f.rings().getFirst()[0], z = f.rings().getFirst()[1];
            for (int voxel : new int[]{2, 4, 8}) {
                for (Face s : facade(b, x, z, 26, voxel)) for (int y = b.bottom + 1; y <= s.s().roof(); y++) {
                    BlockState state = s.at(y);
                    assertFalse(dark.stream().anyMatch(state::is), "dark proxy " + state + " at voxel " + voxel);
                }
            }
            for (double u = .5; u < 26; u++) for (double v = .5; v < 18; v++) {
                var s = b.sample(x + u, z + v, 1);
                assertFalse(s.state(s.roof(), 1, CitySampling.NEAR).is(Blocks.LIGHT_BLUE_STAINED_GLASS), "no skylight grid");
            }
        }
    }

    @Test void warmCoastRespectsMappedColoursAcrossParts() {
        var rings = box(0, 0, 26, 18);
        var blue = new CityBuilding(new Building(1, rings, 90, 0, "#4f81bd"), 1234, WARM);
        assertTrue(facade(blue, 0, 0, 26, 1).stream().anyMatch(s -> s.at(101).is(Blocks.LIGHT_BLUE_STAINED_GLASS)));
        assertTrue(facade(blue, 0, 0, 26, 8).stream().anyMatch(s -> s.at(106).is(Blocks.LIGHT_BLUE_TERRACOTTA)));
        for (String[] named : new String[][]{{"pink", "WHITE_TERRACOTTA"}, {"red", "BRICKS"}, {"#ffffff", "WHITE_CONCRETE"}}) {
            var b = new CityBuilding(new Building(2, rings, 21, 0, named[0]), 1234, WARM);
            Block expected = named[1].equals("BRICKS") ? Blocks.BRICKS
                    : named[1].equals("WHITE_CONCRETE") ? Blocks.WHITE_CONCRETE : Blocks.WHITE_TERRACOTTA;
            assertTrue(facade(b, 0, 0, 26, 8).stream().allMatch(s -> s.at(70).is(expected)), named[0]);
        }
        // A podium and the tower above it share one look when they carry the same colour.
        var lower = new CityBuilding(new Building(3, rings, 90, 0, "#f4c2c2"), 1234, WARM);
        var upper = new CityBuilding(new Building(4, rings, 210, 90, "#f4c2c2"), 1234, WARM);
        for (int x = 2; x < 24; x++) {
            var a = lower.sample(x + .5, .5, 1);
            var b = upper.sample(x + .5, .5, 1);
            assertSame(a.state(64 + 19, 1, CitySampling.NEAR), b.state(64 + 90 + 19, 1, CitySampling.NEAR));
        }
    }

    @Test void legacyIgnoresSurveyParentContext() {
        var parent = new Building(77, box(0, 0, 160, 80), 86, 0, "blue");
        var plain = new Building(91, box(120, 0, 24, 20), 6, 0, "");
        var split = new Building(plain.id(), plain.rings(), plain.height(), plain.base(), plain.colour(), parent);
        var terrain = new Coast(48, Ecoregions.PALEARCTIC, false, true, 0);
        var a = new CityBuilding(plain, 1234, terrain);
        var b = new CityBuilding(split, 1234, terrain);
        assertEquals(a.top, b.top);
        for (double x = a.minX + .5; x < a.maxX; x++) for (double z = a.minZ + .5; z < a.maxZ; z++) {
            var p = a.sample(x, z, 1);
            var q = b.sample(x, z, 1);
            assertEquals(p.roof(), q.roof());
            assertEquals(p.eave(), q.eave());
            for (int y = p.bottom(); y <= p.roof(); y++) assertSame(p.state(y, 1, CitySampling.NEAR), q.state(y, 1, CitySampling.NEAR));
        }
    }

    @Test void surveyedPartsShareTerrainAndMaterialsAndHaveContinuousFlatBearings() {
        int width = 44, rows = 24;
        short[] survey = new short[width * rows];
        for (int r = 2; r < 22; r++) for (int c = 2; c < 42; c++) {
            // A six-metre podium, with widely separated towers flush with its north edge.
            survey[r * width + c] = (short) (r < 10 && c < 10 ? 800
                    : r < 10 && c >= 30 && c < 38 ? 560 : 60);
        }
        var raster = new CityHeights.Raster(0, 0, 4, width, rows, survey);
        for (boolean warm : new boolean[]{false, true}) for (String colour : new String[]{"", "#4f81bd"}) {
            var lot = new Building(4242, box(8, -88, 160, 80), 86, 0, colour);
            CityPlan.Terrain slope = new CityPlan.Terrain() {
                @Override public int land(int x, int z) { return 64 + (x - 88) / 8; }
                @Override public int water(int x, int z) { return 66 + (x - 88) / 16; }
                @Override public double latitude(int x, int z) { return x < 96 ? (warm ? 27 : 48) : 10; }
                @Override public int realm(int x, int z) { return x < 96 ? Ecoregions.PALEARCTIC : 0; }
                @Override public double scale(int x, int z) { return x < 96 ? 1 : 2; }
                @Override public boolean detailedCities() { return true; }
                @Override public boolean warmCoast(int x, int z) { return x < 96 ? warm : !warm; }
            };
            List<Building> parts = CityMassing.parts(lot, MercatorGrid.UNIT, raster);
            assertEquals(3, parts.size());
            var whole = new CityBuilding(lot, 1234, slope);
            var podium = new CityBuilding(parts.getFirst(), 1234, slope);
            assertEquals(6, parts.getFirst().height());
            assertEquals(66, whole.ground, "parent anchor includes water");
            assertEquals(whole.ground, podium.ground);
            assertEquals(whole.ground + 6, podium.top);
            BlockState distant = whole.sample(whole.minX + 4.5, whole.minZ + .5, 8)
                    .state(whole.ground + 2, 8, CitySampling.FAR);
            for (Building part : parts) {
                assertSame(lot, part.parent());
                var b = new CityBuilding(part, 1234, slope);
                assertEquals(part.id(), b.id);
                assertEquals(whole.ground, b.ground);
                assertEquals(whole.ground + part.height(), b.top);
                assertNull(b.sample(b.maxX + 1, b.minZ + .5, 1));
                boolean glazing = false;
                for (double x = b.minX + .5; x < b.maxX; x++) {
                    var face = b.sample(x, b.minZ + .5, 1);
                    if (face == null) continue;
                    assertSame(distant, face.state(b.bottom + 2, 8, CitySampling.FAR), "shared distant facade");
                    if (colour.equals("#4f81bd")) {
                        Block glass = warm ? Blocks.LIGHT_BLUE_STAINED_GLASS : Blocks.CYAN_STAINED_GLASS;
                        for (int y = b.bottom + 1; y <= b.bottom + 4; y++) glazing |= face.state(y, 1, CitySampling.NEAR).is(glass);
                    }
                    if (part.base() > 0) {
                        var support = podium.sample(x, b.minZ + .5, 1);
                        assertNotNull(support);
                        assertEquals(podium.top, b.bottom);
                        for (int y = podium.top - 1; y <= b.bottom + 1; y++) {
                            var stack = y <= podium.top ? support : face;
                            assertFalse(stack.state(y, 1, CitySampling.NEAR).isAir(), "continuous bearing at " + x + "," + y);
                        }
                    }
                }
                if (colour.equals("#4f81bd")) assertTrue(glazing, "the whole building's glazing survives every split, warm=" + warm + " base=" + part.base());
            }
            assertTrue(Math.abs(new CityBuilding(parts.get(1), 1234, slope).minX
                    - new CityBuilding(parts.get(2), 1234, slope).minX) > 48);
            // The bearing deck stays occupied at its exact mapped height across the whole lot.
            for (double x = podium.minX + .5; x < podium.maxX; x++) {
                for (double z = podium.minZ + .5; z < podium.maxZ; z++) {
                    var deck = podium.sample(x, z, 1);
                    assertNotNull(deck);
                    assertEquals(podium.top, deck.roof());
                    assertEquals(podium.top, deck.eave());
                    assertEquals(0, deck.kit());
                    assertFalse(deck.state(podium.top, 1, CitySampling.NEAR).isAir());
                    assertFalse(deck.state(podium.top, 1, CitySampling.NEAR).is(Blocks.LIGHT_BLUE_STAINED_GLASS));
                }
            }
        }
    }

    @Test void warmCoastEmitsNoLight() {
        List<Building> all = new ArrayList<>();
        for (int h : new int[]{8, 21, 96}) all.addAll(district(h, ""));
        all.addAll(district(60, "blue"));
        for (Building f : all) {
            var b = new CityBuilding(f, 1234, WARM);
            for (double x = b.minX + .5; x < b.maxX; x++) for (double z = b.minZ + .5; z < b.maxZ; z++) {
                for (int voxel : new int[]{1, 4}) {
                    var s = b.sample(x, z, voxel);
                    if (s == null) continue;
                    for (int y = s.bottom(); y <= s.roof(); y++) assertEquals(0, s.state(y, voxel, CitySampling.FAR).getLightEmission());
                }
            }
        }
    }
}

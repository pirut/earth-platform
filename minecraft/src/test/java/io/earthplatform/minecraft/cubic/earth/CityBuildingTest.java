package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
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
        BlockState at(int y) { return s.state(y, voxel); }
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
                            for (int y = p.bottom(); y <= p.roof(); y++) assertSame(p.state(y, voxel), q.state(y, voxel));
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
                assertFalse(s.state(s.roof(), 1).is(Blocks.LIGHT_BLUE_STAINED_GLASS), "no skylight grid");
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
            assertSame(a.state(64 + 19, 1), b.state(64 + 90 + 19, 1));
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
                    for (int y = s.bottom(); y <= s.roof(); y++) assertEquals(0, s.state(y, voxel).getLightEmission());
                }
            }
        }
    }
}

package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.TowerFixture;
import java.util.*;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityTowerSkinTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    record Town(CityTowers towers, boolean warm, int land, boolean slope) implements CityPlan.Terrain {
        public int land(int x, int z) { return slope ? land + Math.floorMod(x + 3*z, 11) : land; }
        public int water(int x, int z) { return Integer.MIN_VALUE; }
        public double latitude(int x, int z) { return warm ? 21 : 48; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean horizonCities() { return true; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
        public boolean warmCoast(int x, int z) { return warm; }
        public CityTowers.Member tower(Building b) { return towers.member(b); }
    }

    static Town town(List<Building> map, boolean warm, int ground, boolean slope) {
        return new Town(new CityTowers((x,z,w) -> map.stream().filter(b -> !CityPlan.outside(b,x,z,w)).toList()),
                warm, ground, slope);
    }

    static CityPlan plan(Town t, List<Building> map, int x, int z, int step) {
        return CityPlan.build(x,z,step,t,new Features(map,List.of()),b -> new CityBuilding(b,5,t));
    }

    @Test void directGroupNeedsNoWindowAndCannotLeakThroughIdsOrParent() throws Exception {
        var parts = TowerFixture.parts(512,512,40,-12,.5," CYAN ");
        var towers = new CityTowers((x,z,w) -> { throw new AssertionError("window read"); });
        var a = parts.getFirst();
        var f = a.shape().facets();
        for (var b : parts) {
            var m = towers.member(b);
            assertTrue(m.joined());
            assertEquals(f.key(), m.key());
            assertEquals(f.datumX(), m.datumX());
            assertEquals(f.datumZ(), m.datumZ());
            assertNull(m.shared());
        }
        var copy = TowerFixture.parts(512,512,40,-12,.5," CYAN ").getFirst();
        assertEquals(CityBuildingKey.of(a,true), CityBuildingKey.of(copy,true));
        assertSame(towers.member(a), towers.member(copy));
        var wrong = new Building(a.id(),List.of(new double[]{1,1,2,1,1,2}),a.height(),a.base(),a.colour(),null,a.shape());
        var child = new Building(a.id(),a.rings(),a.height(),a.base(),a.colour(),a,a.shape());
        assertNull(CityTowerSkin.active(wrong));
        assertNull(CityTowerSkin.active(child));
        var plain = new Building(a.id(),a.rings(),a.height(),a.base(),a.colour());
        var isolated = new CityTowers((x,z,w) -> List.of(plain));
        assertNull(isolated.member(plain));
        assertNotNull(isolated.member(a));
        assertNull(isolated.member(plain));
        assertNull(new CityTowers((x,z,w) -> List.of(), false).member(a));
    }

    @Test void colourActivationAndHeightLimits() throws Exception {
        for (String colour : List.of("Blue"," cyan ","SILVER","GLASS","#5bf","#55BBff","navy","skyblue",
                "steel","beige","red","#fff","#42t","")) {
            boolean glass = !List.of("steel","beige","red","#fff","#42t","").contains(colour);
            var parts = TowerFixture.parts(512,512,35,1,.5,colour);
            var t = town(parts,false,60,false);
            for (var b : parts) {
                assertEquals(glass, CityTowerSkin.active(b) != null, colour);
                assertEquals(glass, new CityBuilding(b,42,t).facets != null, colour);
            }
        }
        var a = TowerFixture.parts(512,512,35,1,.5,"silver").getFirst();
        int last = Integer.MAX_VALUE - 40 - a.height();
        assertNotNull(CityTowerSkin.prepare(a,last));
        assertNull(CityTowerSkin.prepare(a,last+1));
        assertNull(CityTowerSkin.prepare(a,Integer.MAX_VALUE));
        for (int ground : List.of(Integer.MIN_VALUE,last)) {
            var b = new CityBuilding(a,1,town(List.of(a),false,ground,false));
            var s = b.sample(256.5,256.5,1);
            assertEquals(ground + a.height(), s.roof());
            assertFalse(s.state(s.roof(),1).isAir());
        }
    }

    private static Building equipment(long id, int half, int base, int height) {
        double l = 256-half, h = 256+half;
        return new Building(id,List.of(new double[]{l,l, h,l, h,h, l,h}),height,base,"gray");
    }

    @Test void independentRoofAndMastStayOnOneDatumAcrossWindowsAndOrders() throws Exception {
        for (int v : List.of(0,1,17,40)) {
            var map = new ArrayList<>(TowerFixture.parts(512,512,40,v,.5,"blue"));
            var f = map.getFirst().shape().facets();
            var cap = equipment(18,9,212,222);
            var mast = equipment(19,1,222,290);
            map.add(cap);
            map.add(mast);
            for (int pass = 0; pass < 2; pass++) {
                Collections.reverse(map);
                Town t = town(map,false,60,true);
                int ground = t.land(f.datumX(), f.datumZ());
                for (var b : map) {
                    var resolved = new CityBuilding(b,5,t);
                    assertEquals(ground, resolved.ground);
                    assertEquals(b != cap && b != mast, resolved.facets != null);
                }
                for (int step : List.of(1,2,4,8)) {
                    CityPlan.Cell cell = plan(t,map,256,256,step).cells[0];
                    assertEquals(ground+290,cell.top());
                    for (int i = 212; i <= 290; i++) assertFalse(cell.state(ground+i,step).isAir());
                }
            }
        }
    }

    // Independent heights for an axis-aligned outer square. Grid phase moves both the
    // outer corners and the four core vertices through pixel centres and chunk seams.
    private static int roof(double x, double z, double radius) {
        if (x < -radius || z < -radius || x >= radius || z >= radius) return 61;
        return (int)Math.round(262 - 200 * Math.max(0, (Math.abs(x)+Math.abs(z))/radius - 1));
    }

    @Test void everyExposedRowAndTreadIsClosedAcrossPhasesAndChunkEdges() throws Exception {
        Set<Block> shell = Set.of(IRON_BLOCK,CLAY,CYAN_TERRACOTTA,POLISHED_ANDESITE,
                CYAN_STAINED_GLASS,LIGHT_BLUE_STAINED_GLASS);
        boolean[] exposed = new boolean[4];
        for (int phase = 0; phase < 8; phase++) {
            int cx = 2048 + phase, cz = 2048 + (phase*3)%8;
            var parts = TowerFixture.parts(cx,cz,80,0,.125,"#5bf");
            var t = town(parts,phase%2 == 0,50,false);
            int vertical = 0, tilted = 0, ribs = 0, count = 0;
            for (int ox : List.of(240,256)) for (int oz : List.of(240,256)) {
                CityPlan p = plan(t, parts, ox, oz, 1);
                for (int i = 0; i < 256; i++) {
                    var cell = p.cells[i];
                    double x = ox + i%16 + .5 - cx*.125, z = oz + i/16 + .5 - cz*.125;
                    int top = roof(x,z,10);
                    if (top < 62) { assertNull(cell); continue; }
                    count++;
                    assertEquals(top,cell.top());
                    int low = Math.min(Math.min(roof(x+1,z,10),roof(x-1,z,10)),
                            Math.min(roof(x,z+1,10),roof(x,z-1,10)));
                    if (top == 262 && low == 61) exposed[Math.abs(x) > Math.abs(z) ? x > 0 ? 0 : 1 : z > 0 ? 2 : 3] = true;
                    for (int y = 62; y <= top; y++) {
                        Block b = cell.state(y,1).getBlock();
                        if (y > low || y == top) {
                            assertTrue(shell.contains(b) || y == 262 && b == SMOOTH_STONE);
                            if (b == CYAN_STAINED_GLASS) vertical++;
                            if (b == LIGHT_BLUE_STAINED_GLASS) tilted++;
                            if (b == IRON_BLOCK) {
                                assertTrue(Math.max(Math.abs(x),Math.abs(z)) >= 9 && top-y < 28);
                                ribs++;
                            }
                        } else if ((y-62)%4 == 0) assertSame(SMOOTH_STONE,b);
                        else if (Math.abs(x) > 2 && Math.abs(z) > 2 && Math.floor(x)%8 != 0) assertSame(AIR,b);
                    }
                }
            }
            assertEquals(400,count);
            assertTrue(vertical > 1000 && tilted > 1000 && ribs > 40);
        }
        for (boolean side : exposed) assertTrue(side);
    }

    @Test void rotatedFacesKeepTheSameHeightsAndClosedShellWhenReflectedOrReordered() throws Exception {
        for (int v : List.of(-24,24)) {
            var map = new ArrayList<>(TowerFixture.parts(1025,1027,56,v,.25,"light_blue"));
            var t = town(map,false,50,false);
            var f = map.getFirst().shape().facets();
            int[] ribs = new int[4], glass = new int[4];
            for (int ox : List.of(224,240,256,272)) for (int oz : List.of(224,240,256,272)) {
                var near = plan(t,map,ox,oz,1);
                Collections.reverse(map);
                var cold = plan(town(map,true,50,false),map,ox,oz,1);
                for (int i = 0; i < 256; i++) {
                    double x = ox+i%16+.5, z = oz+i/16+.5;
                    var c = near.cells[i];
                    var other = cold.cells[i];
                    Building owner = null;
                    for (var b : map) if (CityTowers.inside(b.rings(),x,z)) {
                        assertNull(owner);
                        owner = b;
                    }
                    if (owner == null) { assertNull(c); assertNull(other); continue; }
                    double dx = (x-f.centre().x())*4, dz = (z-f.centre().z())*4;
                    double fraction = (Math.abs(56*dx+v*dz) + Math.abs(56*dz-v*dx))/(56*56+v*v);
                    assertEquals(Math.round(262-200*Math.max(0,fraction-1)),c.top());
                    assertEquals(c.top(),other.top());
                    int wing = -1;
                    for (int j = 0; j < 4; j++) if (f.wings().get(j).id() == owner.id()) wing = j;
                    if (wing == -1) continue;
                    var slice = new CityBuilding(owner,5,t).sample(x,z,1);
                    for (int y = Math.min(slice.hidden()+1,c.top()); y <= c.top(); y++) {
                        var state = c.state(y,1);
                        assertSame(state,other.state(y,1));
                        assertFalse(state.isAir() || state.is(SMOOTH_STONE));
                        if (state.is(IRON_BLOCK)) ribs[wing]++;
                        if (state.is(LIGHT_BLUE_STAINED_GLASS)) glass[wing]++;
                    }
                }
            }
            for (int i = 0; i < 4; i++) {
                assertTrue(ribs[i] > 40);
                assertTrue(glass[i] > 100);
            }
        }
    }

    @Test void coarseCellsUseTheirActualCentresEvenForSubVoxelParts() throws Exception {
        for (int radius : List.of(10,44,80)) for (int step : List.of(2,4,8)) {
            var parts = TowerFixture.parts(2051,2053,radius,0,.125,"blue");
            var t = town(parts,true,50,false);
            for (var b : parts) {
                var part = new CityBuilding(b,5,t);
                assertFalse(part.isThinFor(step));
                assertNull(part.sampleThinCell(256,256,step,false));
            }
            var p = plan(t,parts,256,256,step);
            for (int i = 0; i < 256; i++) {
                double x = i%16*step + (step>>1) + .5 - .375, z = i/16*step + (step>>1) + .5 - .625;
                int top = roof(x,z,radius*.125);
                var cell = p.cells[i];
                if (top < 62) { assertNull(cell); continue; }
                assertEquals(top,cell.top());
                Block b = cell.state(top,step).getBlock();
                assertTrue(b == CLAY || b == IRON_BLOCK || top == 262 && b == SMOOTH_STONE);
            }
        }
    }
}

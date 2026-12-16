package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.geography.globe.MercatorGrid;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic z14 rings at the equator. No real names, locations or external tiles. */
class CityArchitectureTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @TempDir Path save;
    private static final double UNIT = MercatorGrid.UNIT.worldWidthBlocks() / (4096 * 16384);
    private record Terrain(boolean urbanCities) implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return 60 + Math.floorDiv(x, 15); }
        @Override public int water(int x, int z) { return 0; }
        @Override public double latitude(int x, int z) { return 0; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
    }

    private static CityBuilding render(Building b) { return new CityBuilding(b, 37, new Terrain(true)); }

    private CitySource.Features read(boolean urban, byte[] bytes) throws Exception {
        CityFixture.write(save, 8192, 8192, bytes);
        return new CitySource(save, MercatorGrid.UNIT, false, null, urban).query(430, 430, 480);
    }

    private static int[] box(int x, int y, int w, int d) {
        return new int[]{x,y, x+w,y, x+w,y+d, x,y+d};
    }

    private static int[] round(int x, int y, int radius, int count) {
        int[] ring = new int[count * 2];
        for (int i = 0; i < count; i++) {
            double a = i * 2 * Math.PI / count;
            ring[2*i] = x + (int)Math.round(radius * Math.cos(a));
            ring[2*i+1] = y + (int)Math.round(radius * Math.sin(a));
        }
        return ring;
    }

    private static byte[] crossing(String use, int x) {
        int[] cross = {900,950, 963,950, 963,900, 1090,900, 1090,950, 1265,950,
                       1265,1050, 1090,1050, 1090,1100, 963,1100, 963,1050, 900,1050};
        int[] hidden = cross.clone();
        for (int i = 0; i < cross.length; i++) hidden[i] = cross[(i+4) % cross.length];
        return new Tile().building(4_200_000_000L, 137, 0, true, hidden)
                .building(21, 46, 0, false, cross)
                .building(22, 60, 46, false, round(x,1000,51,24))
                .building(23, 110, 60, false, round(x,1000,52,19))
                .building(24, 134, 110, false, round(x,1000,10,8))
                .poi(23, "attraction").poi(4_200_000_000L, use).toByteArray();
    }

    @Test void hiddenOutlineOnlySuppliesUseAndStackSharesOneGradeAndScale() throws Exception {
        var features = read(true, crossing("place_of_worship", 1020));
        var parts = features.buildings();
        assertEquals(List.of(Use.NAVE, Use.DRUM, Use.DOME, Use.LANTERN),
                parts.stream().map(b -> b.architecture().use()).toList());
        assertEquals(List.of(46, 60, 110, 134), parts.stream().map(Building::height).toList());
        var buildings = parts.stream().map(CityArchitectureTest::render).toList();
        var nave = buildings.getFirst();
        for (int i = 1; i < buildings.size(); i++) {
            assertEquals(nave.ground, buildings.get(i).ground);
            assertEquals(buildings.get(i-1).top, buildings.get(i).bottom);
        }
        var dome = buildings.get(2);
        double x = 1020 * UNIT, z = 1000 * UNIT;
        assertEquals(nave.top, nave.sample(x, z, 1).roof());
        assertTrue(nave.sample(1190 * UNIT, 1040 * UNIT, 1).roof() < nave.top);
        assertNull(nave.sample(1190 * UNIT, 1080 * UNIT, 1));
        for (int step : new int[]{1,2,4,8}) {
            var peak = dome.sample(x,z,step);
            var shoulder = dome.sample(x+20,z,step);
            var skirt = dome.sample(x+29,z,step);
            assertEquals(dome.top, peak.roof());
            assertTrue(peak.roof() > shoulder.roof() && shoulder.roof() > skirt.roof());
            assertTrue(shoulder.state(shoulder.roof(), step).is(POLISHED_DIORITE));
            var panel = dome.sample(x+20,z+4,step);
            assertTrue(panel.state(panel.roof(), step).is(POLISHED_ANDESITE));
        }
        var centre = CityPlan.placementCell((int)x, (int)z, new Terrain(true), features, CityArchitectureTest::render);
        assertTrue(centre.top() >= nave.ground + 130);
        for (int y : new int[]{46,60,110}) assertFalse(centre.state(nave.ground+y,1).isAir());
    }

    private static Tile splitHall(int extension) {
        int[] hall = {900,920, 960,920, 960,890, 1080,890, 1080,920, 1240,920,
                      1240,1080, 1080,1080, 1080,1110, 960,1110, 960,1080, 900,1080};
        int[] parent = hall.clone();
        parent[10] += extension;
        parent[12] += extension;
        return new Tile().building(10,130,0,true,parent)
                .building(11,40,0,false,hall,box(840,960,30,40))
                .building(12,56,40,false,round(1010,1000,52,8))
                .building(13,100,56,false,round(1011,1000,50,19))
                .building(14,120,100,false,round(1010,999,10,11))
                .poi(13,"attraction").poi(10,"place_of_worship");
    }

    private List<Building> bySource(byte[] bytes) throws Exception {
        return read(true,bytes).buildings().stream().sorted(java.util.Comparator
                .comparingLong((Building b) -> b.shape().sourceId())
                .thenComparingInt(b -> -b.rings().getFirst().length)).toList();
    }

    @Test void splitHallKeepsItsStackAndSupportsBothRidgesAndCupolas() throws Exception {
        // The tile encoder can combine a long raised roof and a separate round cap in one feature.
        var bytes = splitHall(30).building(15,48,40,false,box(915,980,310,40),round(1160,950,16,8))
                .toByteArray();
        var parts = bySource(bytes);
        assertEquals(java.util.Arrays.asList(Use.NAVE, null, Use.DRUM, Use.DOME, Use.LANTERN, Use.WORSHIP, Use.WORSHIP),
                parts.stream().map(b -> b.architecture() == null ? null : b.architecture().use()).toList());
        var nave = render(parts.getFirst());
        var ridge = render(parts.get(6));
        var cap = render(parts.get(5));
        assertEquals(nave.ground, ridge.ground);
        assertEquals(nave.ground, cap.ground);
        assertEquals(nave.top, ridge.bottom);
        assertTrue(nave.sample(1160*UNIT,950*UNIT,1).roof() >= cap.bottom - 1);
        for (int step : new int[]{1,2,4,8}) {
            var peak = ridge.sample(1160*UNIT,1000*UNIT,step);
            assertEquals(ridge.top, peak.roof());
            assertTrue(peak.roof() > ridge.sample(1160*UNIT,981*UNIT,step).roof());
            assertTrue(peak.state(peak.roof(),step).is(POLISHED_ANDESITE));
            assertTrue(peak.state(peak.bottom()+1,step).is(SMOOTH_SANDSTONE));
            assertTrue(cap.sample(1160*UNIT,950*UNIT,step).roof() > cap.sample(1174*UNIT,950*UNIT,step).roof());
            assertTrue(cap.sample(1160*UNIT,950*UNIT,step).roof() > cap.sample(1160*UNIT,964*UNIT,step).roof());
        }
        var centre = CityPlan.placementCell((int)(1010*UNIT), (int)(1000*UNIT), new Terrain(true),
                read(true,bytes), CityArchitectureTest::render);
        assertTrue(centre.top() >= nave.ground + 115);
        assertTrue(read(false,bytes).buildings().stream().allMatch(b -> b.shape() == null));
    }

    @Test void matchingFrontUsesOnlyContainedWingsAndTheirConnectingSpan() throws Exception {
        var parts = bySource(splitHall(30)
                .building(11,40,0,false,box(1240,920,30,35),box(1240,1045,30,35))
                .building(16,40,25,false,box(1240,955,30,90))
                .building(17,40,25,false,box(1240,955,30,30)).toByteArray());
        var nave = parts.getFirst().architecture();
        assertEquals(Use.NAVE, nave.use());
        assertEquals(4, parts.stream().filter(b -> nave.equals(b.architecture())).count());
        assertEquals(nave, parts.get(parts.size()-2).architecture());
        assertNull(parts.getLast().architecture());
    }

    @Test void partialOutlineRejectsWrongUseAreaAndUnsupportedRoofParts() throws Exception {
        for (var tile : List.of(splitHall(30).poi(11,"hotel"), splitHall(250))) {
            assertTrue(read(true,tile.toByteArray()).buildings().stream().allMatch(b -> b.architecture() == null));
        }
        var parts = bySource(splitHall(30)
                .building(15,48,40,false,round(1160,950,16,8)).poi(15,"shop")
                .building(16,48,41,false,round(1160,1050,16,8))
                .building(17,48,40,false,box(1190,950,80,40))
                .building(18,80,40,false,box(1130,970,60,40))
                .toByteArray());
        assertEquals(Use.NAVE, parts.getFirst().architecture().use());
        assertEquals(9, parts.size());
        assertTrue(parts.stream().skip(5).allMatch(b -> b.architecture() == null));
    }

    @Test void detachedCupolaUsesTheCrownInTheTileOverlapWithoutInventingACrossing() throws Exception {
        var tile = new Tile().building(11,40,0,false,box(900,-64,360,230)).poi(11,"church")
                .building(12,48,40,false,round(1160,100,16,8))
                .building(13,120,100,false,round(1010,-20,10,11));
        CityFixture.write(save,8192,8191,new Tile().toByteArray());
        CityFixture.write(save,8192,8192,tile.toByteArray());
        var parts = new CitySource(save,MercatorGrid.UNIT,false,null,true).query(660,45,32).buildings();
        var cap = parts.stream().filter(b -> b.base() == 40).findFirst().orElseThrow();
        assertEquals(Use.WORSHIP, cap.architecture().use());
        assertEquals(1010 * UNIT, cap.architecture().x(), 1);
        assertEquals(-20 * UNIT, cap.architecture().z(), 1);
        assertTrue(parts.stream().noneMatch(b -> b.architecture() != null && b.architecture().use() == Use.NAVE));
    }

    @Test void joinedOutlineInheritsTheCrossingFromTheOtherTile() throws Exception {
        // The near half has no POI. The opposite tile contains the full drum and a clipped nave.
        int[] south = box(900,-64,360,184);
        var tile = new Tile().building(77,137,0,true,south).building(21,46,0,false,south)
                .building(22,60,46,false,round(1020,20,51,24))
                .building(23,110,60,false,round(1020,20,52,19))
                .building(24,134,110,false,round(1020,20,10,8))
                .poi(77,"place_of_worship").poi(23,"attraction");
        CityFixture.write(save, 8192, 8192, tile.toByteArray());
        var north = new Tile().building(21,46,0,false,box(900,3980,360,180))
                .building(22,60,46,false,box(970,4066,100,94))
                .building(23,110,60,false,box(969,4065,102,95));
        CityFixture.write(save, 8192, 8191, north.toByteArray());
        var source = new CitySource(save, MercatorGrid.UNIT, false, null, true);
        var parts = source.query(540,-70,200).buildings();
        assertEquals(4, parts.size());
        for (var b : parts) {
            assertNotNull(b.architecture());
            assertEquals(20 * UNIT, b.architecture().z(), 1);
            assertEquals(switch (b.height()) {
                case 46 -> Use.NAVE;
                case 60 -> Use.DRUM;
                case 110 -> Use.DOME;
                default -> Use.LANTERN;
            }, b.architecture().use());
        }
    }

    @Test void dymaxionProjectsOneCrossingEvenInASmallQuery() throws Exception {
        CityFixture.write(save, 8192, 8192, crossing("place_of_worship", 1020));
        var grid = new BteDymaxionProjection(1);
        var centre = grid.toBlock(MercatorGrid.UNIT.geographic(1020*UNIT, 1000*UNIT));
        var source = new CitySource(save, grid, false, null, true);
        var parts = source.query((int)centre[0]-8, (int)centre[1]-8, 16).buildings();
        assertEquals(4, parts.size());
        for (var b : parts) {
            var a = b.architecture();
            assertEquals(centre[0], a.x(), 1.5);
            assertEquals(centre[1], a.z(), 1.5);
            assertEquals(b.height(), render(b).sample(centre[0],centre[1],1).roof() - render(b).ground, 1);
        }
    }

    @Test void unrelatedRoundTowerAndOlderPinsKeepTheirOriginalHeights() throws Exception {
        var legacy = read(false, crossing("place_of_worship",1020));
        var hotel = read(true, crossing("hotel",1020));
        assertTrue(legacy.buildings().stream().allMatch(b -> b.shape() == null));
        assertTrue(hotel.buildings().stream().allMatch(b -> b.architecture() == null));
        for (var features : List.of(hotel, read(true, crossing("place_of_worship",1390)), legacy)) {
            assertEquals(List.of(46,60,110,134), features.buildings().stream().map(Building::height).toList());
            assertTrue(features.buildings().stream().skip(1).allMatch(b -> b.architecture() == null));
        }
    }

    @Test void onlyMatchingUseAndSuitableGeometryChangeTheStyle() throws Exception {
        var tile = new Tile().poi(2,"library").poi(3,"warehouse").poi(4,"shop").poi(5,"warehouse")
                .poi(6,"townhall").poi(7,"church").poi(8,"industrial")
                .building(1,16,0,false,box(850,850,70,36))
                .building(2,18,0,false,box(950,850,90,70), new int[]{970,870,970,900,1010,900,1010,870})
                .building(3,12,0,false,box(1100,850,160,90))
                .building(4,10,0,false,box(850,1000,160,100))
                .building(5,8,0,false,box(1050,1000,30,25))
                .building(6,90,0,false,box(1140,1000,80,80))
                .building(9,16,0,false,box(1300,1000,80,80))
                .building(10,10,0,false,box(840,1150,160,100))
                .zone(box(800,980,330,330)).poi(1,"place_of_worship");
        var parts = read(true,tile.toByteArray()).buildings().stream()
                .sorted(java.util.Comparator.comparingDouble((Building b) -> b.rings().getFirst()[1])
                        .thenComparingDouble(b -> b.rings().getFirst()[0])).toList();
        assertEquals(8, parts.size());
        assertEquals(Use.WORSHIP, parts.get(0).architecture().use());
        assertEquals(Use.CIVIC, parts.get(1).architecture().use());
        assertEquals(Use.SHED, parts.get(2).architecture().use());
        assertEquals(Use.SHED, parts.get(7).architecture().use());
        for (int i = 3; i < 7; i++) assertNull(parts.get(i).architecture());
        var church = render(parts.getFirst());
        var ridge = church.sample(878*UNIT,868*UNIT,1);
        assertTrue(ridge.state(ridge.roof(),1).is(DEEPSLATE_TILES));
        assertTrue(ridge.roof() > church.sample(878*UNIT,851*UNIT,1).roof());
        // The glass is recessed one block. Bays narrow at the head of the arch.
        double left = 850 * UNIT;
        assertTrue(church.sample(left+2.5,left+.5,1).state(church.ground+5,1).isAir());
        assertTrue(church.sample(left+2.5,left+1.5,1).state(church.ground+5,1).is(GRAY_STAINED_GLASS));
        assertFalse(church.sample(left+1.5,left+1.5,1).state(church.ground+8,1).is(GRAY_STAINED_GLASS));
        assertTrue(church.sample(left+2.5,left+1.5,1).state(church.ground+8,1).is(GRAY_STAINED_GLASS));
        var civic = render(parts.get(1));
        assertNull(civic.sample(980*UNIT,880*UNIT,1));
        assertTrue(civic.sample(971*UNIT,850*UNIT+.5,1).state(civic.top,1).is(SMOOTH_QUARTZ));
        var shed = render(parts.get(2));
        assertTrue(shed.sample(1150*UNIT,895*UNIT,1).state(shed.ground+4,1).isAir());
        assertFalse(shed.sample(1150*UNIT,895*UNIT,4).state(shed.ground+4,4).isAir());
    }

    private static class Message extends ByteArrayOutputStream {
        Message n(long value) {
            while (value > 127) { write(128 | (int)value & 127); value >>>= 7; }
            write((int)value);
            return this;
        }
        Message delta(int d) { return n((d << 1) ^ (d >> 31)); }
        Message field(int tag, byte[] bytes) { n(tag).n(bytes.length); writeBytes(bytes); return this; }
        Message field(int tag, Message m) { return field(tag, m.toByteArray()); }
        Message text(int tag, String s) { return field(tag, s.getBytes(UTF_8)); }
    }

    private static final class Tile extends Message {
        Tile poi(long id, String kind) {
            var f = new Message().n(8).n(id).field(18,new byte[]{0,0}).n(24).n(1).field(34,new byte[]{9,2,2});
            field(26,new Message().text(10,"poi").field(18,f).text(26,"class").field(34,new Message().text(10,kind)));
            return this;
        }
        Tile zone(int[] ring) {
            field(26,new Message().text(10,"landuse").field(18,polygon(0,new byte[]{0,0},ring))
                    .text(26,"class").field(34,new Message().text(10,"industrial")));
            return this;
        }
        Tile building(long id, int height, int base, boolean hidden, int[]... rings) {
            field(26,new Message().text(10,"building").field(18,polygon(id,new byte[]{0,0,1,1,2,2},rings))
                    .text(26,"render_height").text(26,"render_min_height").text(26,"hide_3d")
                    .field(34,new Message().n(48).delta(height)).field(34,new Message().n(48).delta(base))
                    .field(34,new Message().n(40).n(hidden ? 1 : 0)));
            return this;
        }
        private static Message polygon(long id, byte[] tags, int[]... rings) {
            var points = new Message();
            int x = 0, z = 0;
            for (int[] ring : rings) {
                for (int i = 0; i < ring.length; i += 2) {
                    if (i == 0) points.n(9);
                    if (i == 2) points.n((ring.length/2-1)*8+2);
                    points.delta(ring[i]-x).delta(ring[i+1]-z);
                    x = ring[i]; z = ring[i+1];
                }
                points.n(15);
            }
            return new Message().n(8).n(id).field(18,tags).n(24).n(3).field(34,points);
        }
    }
}

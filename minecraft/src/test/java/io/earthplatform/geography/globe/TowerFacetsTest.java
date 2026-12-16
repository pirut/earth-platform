package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt;
import java.io.IOException;
import java.util.*;

import static io.earthplatform.geography.globe.TowerFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class TowerFacetsTest {
    private static List<Building> read(byte[] bytes, Map<Integer, BuildingDetails> details, boolean v5) throws IOException {
        return source(CityTile.read(bytes, true, true), details, .5, v5).query(196,196,120).buildings();
    }

    private static TowerFacets group(List<Building> parts) {
        assertEquals(5, parts.size());
        TowerFacets f = parts.getFirst().shape().facets();
        assertNotNull(f);
        for (Building b : parts) assertSame(f, b.shape().facets());
        assertEquals(parts.stream().mapToLong(Building::id).min().orElseThrow(), f.key());
        return f;
    }

    private static void ordinary(List<Building> parts) {
        assertFalse(parts.isEmpty());
        for (Building b : parts) assertTrue(b.shape() == null || b.shape().facets() == null);
    }

    @Test void originalFeatureOnlyAndStableUnderReordering() throws Exception {
        int[][] shape = rings(512,512,40,20);
        byte[] bytes = feature(shape).build();
        var members = read(bytes, Map.of(), true);
        var fractional = source(CityTile.read(bytes,true,true),Map.of(),.431,true).query(160,160,120);
        var f = group(members);
        assertEquals(2000, f.area(), 1e-6);
        assertThrows(UnsupportedOperationException.class, () -> f.core().points().clear());
        var old = read(bytes, Map.of(), false);
        ordinary(old);
        assertTrue(CityTile.read(bytes, true).towerStarts.isEmpty());
        for (int i = 0; i < 5; i++) {
            assertEquals(old.get(i).id(), members.get(i).id());
            assertArrayEquals(old.get(i).rings().getFirst(), members.get(i).rings().getFirst());
        }
        for (int[] r : shape) {
            int a = r[0], b = r[1];
            System.arraycopy(r, 2, r, 0, r.length-2);
            r[r.length-2] = a; r[r.length-1] = b;
        }
        Collections.shuffle(Arrays.asList(shape), new Random(12));
        assertEquals(f, group(read(feature(shape).build(), Map.of(), true)));
        var shuffled = CityTile.read(feature(shape).build(),true,true);
        assertEquals(group(fractional.buildings()), group(source(shuffled,Map.of(),.431,true).query(160,160,120).buildings()));
        var split = new Mvt().layer("building");
        for (int[] r : shape) split.polygon(1, tags("blue"), r);
        ordinary(read(split.build(), Map.of(), true));
        ordinary(read(new Mvt().layer("building").polygon(0, tags("blue"), shape).build(), Map.of(), true));
    }

    @Test void rejectAmbiguousSourceEvenWhenExtraLotWouldDisappearBeforeTheQuery() throws Exception {
        var shape = rings(512,512,40,0);
        int[] away = {2000,2000, 2100,2000, 2100,2100};
        for (var tags : List.of(Map.<String,Object>of(), Map.<String,Object>of("hide_3d",1),
                Map.<String,Object>of("render_min_height", 12, "render_height", 9))) {
            ordinary(read(feature(shape).polygon(1, tags, away).build(), Map.of(), true));
            ordinary(read(new Mvt().layer("building").polygon(1,tags,away)
                    .polygon(1,tags("blue"),shape).build(), Map.of(), true));
        }
        // Another source has the same bounds, height and base as the core. ID dedup would hide it.
        int[] sameBox = {472,472, 552,472, 552,552, 472,552};
        ordinary(read(feature(shape).polygon(2,tags("blue"),sameBox).build(), Map.of(), true));
        var six = Arrays.copyOf(shape,6);
        six[5] = away;
        ordinary(read(feature(six).build(), Map.of(), true));
        six[5] = new int[]{500,500, 502,502, 504,504};
        ordinary(read(feature(six).build(), Map.of(), true));
        ordinary(read(feature(Arrays.copyOf(shape,4)).build(), Map.of(), true));
    }

    @Test void exactContactsProportionsHeightAndProjectionMatter() throws Exception {
        var shape = rings(512,512,40,0);
        shape[2][0]++;
        ordinary(read(feature(shape).build(), Map.of(), true));
        shape = rings(512,512,40,0);
        shape[1][4] += 8;
        ordinary(read(feature(shape).build(), Map.of(), true));
        shape = rings(512,512,40,0);
        shape[1] = shape[3].clone();
        ordinary(read(feature(shape).build(), Map.of(), true));
        ordinary(read(feature(rings(512,512,100,0)).build(), Map.of(), true));
        for (int base : List.of(0, 113)) {
            var tags = new HashMap<>(tags("silver"));
            tags.put("render_min_height", base);
            ordinary(read(new Mvt().layer("building").polygon(1,tags,rings(512,512,30,30)).build(),Map.of(),true));
        }
        var tile = CityTile.read(feature(rings(512,512,40,0)).build(),true,true);
        var parts = source(tile,Map.of(),.5,false).query(196,196,120).buildings();
        for (var r : parts) for (int i = 0; i < r.rings().getFirst().length; i+=2)
            r.rings().getFirst()[i] *= .5;
        assertNull(TowerFacets.fit(tile.buildings, parts, .6));
    }

    @Test void bufferedCopiesNeverSupplyFacetsInEitherQueryOrder() throws Exception {
        for (int gap : List.of(32,64,65)) for (int sign : List.of(-1,1))
            for (boolean vertical : List.of(false,true)) for (boolean reverse : List.of(false,true))
                checkEdge(gap, sign, vertical, reverse);
    }

    private static void checkEdge(int gap, int sign, boolean vertical, boolean reverse) throws IOException {
        int x = sign < 0 ? gap + 40 : 4096 - gap - 40;
        var full = vertical ? rings(512,x,40,0) : rings(x,512,40,0);
        var tile = CityTile.read(feature(full).build(), true, true);
        var copy = new CityTile();
        if (gap < 64) {
            int adjacent = x-sign*4096;
            var clipped = vertical ? rings(512,adjacent,40,0) : rings(adjacent,512,40,0);
            for (var r : clipped) for (int j = vertical ? 1 : 0; j < r.length; j += 2)
                r[j] = Math.clamp(r[j], -64,4160);
            copy = CityTile.read(feature(clipped).build(), true, true);
        }
        var neighbour = copy;
        var grid = new MercatorGrid(MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE*4096*.25));
        var city = new CitySource((u,v) -> new CityTiles.Snapshot("fixture",
                (vertical ? v : u) == 8192 ? tile : neighbour),grid,true,null,true,true);
        int across = sign < 0 ? -1 : 1024;
        for (int i = 0; i < 4; i++) {
            boolean other = (i%2 == 0) == reverse;
            int position = other ? across : x/4-12;
            var parts = city.query(vertical ? 116 : position, vertical ? position : 116, other ? 1 : 24).buildings();
            if (other) {
                for (var p : parts) if (p.shape() != null) assertNull(p.shape().facets());
            } else if (gap == 65) group(parts);
            else ordinary(parts);
        }
    }

    private static BuildingDetails clue(String parent, String material, String colour, String roof, int rise) {
        return new BuildingDetails("",parent,false,"","",0,0,colour,material,roof,"","",rise,List.of());
    }

    @Test void partialOvertureEvidenceCanConfirmOrVetoButCannotRedesignTheRoof() throws Exception {
        var bytes = feature(rings(512,512,40,10)).build();
        var flat = clue("a","glass","blue","flat",0);
        var slope = clue("a","glass","","skillion",200);
        group(read(bytes,Map.of(0,flat,1,slope),true));
        for (var bad : List.of(clue("b","glass","","",0),clue("a","brick","","",0),
                clue("a","","red","",0),clue("a","","","flat",0),clue("a","","","hipped",2),
                clue("a","","","skillion",-1),clue("a","","","skillion",201))) {
            ordinary(read(bytes,Map.of(1,slope,3,bad),true));
        }
        ordinary(read(bytes,Map.of(0,slope),true));
        ordinary(read(bytes,Map.of(0,clue("","","","flat",1)),true));
    }
}

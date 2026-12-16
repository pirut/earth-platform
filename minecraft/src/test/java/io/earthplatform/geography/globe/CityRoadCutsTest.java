package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.RoadCuts;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class CityRoadCutsTest {
    private static final int TILE = 8192;
    // Two vector units per block, with a profile seam at z=128.
    private static final MercatorGrid GRID = new MercatorGrid(2 * Math.PI * MercatorGrid.RADIUS / (1 << 25));

    /** Mirror across x=0 to put the uncut ground copy before or after the clipped copy. */
    public static CitySource overlap(int sign, boolean rich) {
        return overlap(sign,rich,false);
    }

    public static CitySource overlap(int sign, boolean rich, boolean continuation) {
        int base = sign > 0 ? 0 : 4096, other = 4096 - base;
        var clipped = new CityTile();
        var neighbour = new CityTile();
        var ramp = new CityTile.Tags(1,true,false,1,4,50,"","");
        clipped.roads.add(new CityTile.Road(new int[]{base-sign*64,256,base+sign*56,256},
                "primary",false,false,true,0,ramp));
        clipped.roads.add(new CityTile.Road(new int[]{base-sign*64,257,base+sign*896,257},
                "motorway",false,true,true,4));
        neighbour.roads.add(new CityTile.Road(new int[]{other-sign*64,256,other+sign*56,256},
                "primary",false,false,true,0,ramp));
        if (continuation) neighbour.roads.add(new CityTile.Road(
                new int[]{other-sign*64,256,other-sign*256,256},"primary",false,false,true,0,ramp));
        return new CitySource((x,y) -> {
            if (y==TILE && x==TILE-base/4096) return new CityTiles.Snapshot("test",clipped);
            if (y==TILE && x==TILE-other/4096) return new CityTiles.Snapshot("test",neighbour);
            return new CityTiles.Snapshot("test",new CityTile());
        }, GRID,rich,null,true,true);
    }

    private static List<CitySource.Road> roads(boolean urban, boolean v5, int... line) {
        var tile = new CityTile();
        tile.roads.add(new CityTile.Road(line,"primary",false,false,false,0));
        var source = new CitySource((x,y) -> new CityTiles.Snapshot("test",
                x == TILE && y == TILE ? tile : new CityTile()), GRID,false,null,urban,v5);
        return source.query(line[0]/2-96,line[1]/2-96,192).roads();
    }

    @Test void onlyOriginalInwardEndpointsSupplySides() {
        int[][] cases = {{-64,100,1},{4160,100,2},{100,-64,4},{100,4160,8},
                {-64,-64,5},{4160,4160,10},{-64,4160,9},{4160,-64,6}};
        for (int[] c : cases) {
            int x=c[0], z=c[1], u=x==100?100:x==-64?0:4096, v=z==100?100:z==-64?0:4096;
            var a=roads(true,true,x,z,u,v).getFirst().cuts();
            var b=roads(true,true,u,v,x,z).getFirst().cuts();
            assertEquals(c[2],a.start() & 15);
            assertEquals(0,a.end());
            assertEquals(new RoadCuts(0,a.start()),b);
        }
        assertEquals(4,roads(true,true,-64,-64,-64,0).getFirst().cuts().start() & 15);
        for (int[] line : new int[][]{{-64,100,-64,200},{100,4160,200,4160},{-64,-65,0,0},
                {-64,100,-65,120},{-63,10,50,10},{0,40,-64,50,0,70},{-64,10,-64,10,0,10},
                {0,10,-64,10,-64,10}}) {
            var found=roads(true,true,line);
            assertFalse(found.isEmpty());
            for (var road : found) assertNull(road.cuts());
        }
        assertNull(roads(true,false,-64,10,0,10).getFirst().cuts());
        assertNull(roads(false,true,-64,10,0,10).getFirst().cuts());
    }

    @Test void ignoredProjectionJumpDoesNotPromoteTheNextVertex() {
        var grid=new BteDymaxionProjection(1);
        var tile=new CityTile();
        // Tile 31/7800 crosses a Pacific cut. The second segment stays on its west side.
        tile.roads.add(new CityTile.Road(new int[]{3686,2048,-64,2048,410,2048},"primary",false,false,false,0));
        var source=new CitySource((x,y) -> new CityTiles.Snapshot("test",
                x==31 && y==7800 ? tile : new CityTile()),grid,false,null,true,true);
        double[] west=grid.toBlock(8.570157714682571,31.1*360/16384-180);
        var found=source.query((int)west[0]-16,(int)west[1]-16,32).roads();
        assertEquals(1,found.size());
        assertNull(found.getFirst().cuts());
    }

    @Test void overlapKeepsCutsWithOrWithoutRoadInfo() {
        for (int sign : new int[]{-1,1}) for (boolean rich : new boolean[]{true,false}) {
            var source=overlap(sign,rich);
            var single=source.query(sign>0?20:-36,120,16).roads();
            assertEquals(single,source.query(-64,64,128).roads());
            assertEquals(2,single.size());
            var lane=single.getFirst();
            var deck=single.getLast();
            assertEquals(rich,lane.info()!=null);
            assertTrue(deck.bridge());
            assertEquals(100,deck.before());
            assertEquals(0,deck.after());
            assertEquals(lane.cuts(),deck.cuts());
            assertTrue(lane.cuts().start()>0);
            assertEquals(0,lane.cuts().end());
        }
    }

    @Test void bridgeDuplicatesKeepIndependentEndsDistanceMinimaAndRicherInfo() {
        var source=new CitySource((x,y) -> {
            var tile=new CityTile();
            int base=x==TILE?0:4096;
            var tags=x==TILE?new CityTile.Tags(1,true,false,3,10,70,"",""):CityTile.Tags.NONE;
            tile.roads.add(new CityTile.Road(new int[]{base-64,200,base+64,200},"primary",false,true,true,1,tags));
            tile.roads.add(new CityTile.Road(new int[]{base+64,200,base-64,200},"primary",false,true,true,1,tags));
            return new CityTiles.Snapshot("test",tile);
        },GRID,true,null,true,true);
        var both=source.query(-64,36,128).roads();
        assertEquals(2,both.size(),"Reversed geometry keeps a separate key");
        var a=both.getFirst();
        assertEquals(-32,a.x());
        assertEquals(0,a.before());
        assertEquals(0,a.after());
        assertEquals(3,a.info().lanes());
        assertEquals(1,a.cuts().start() & 15);
        assertEquals(2,a.cuts().end() & 15);
        assertEquals(new RoadCuts(a.cuts().end(),a.cuts().start()),both.getLast().cuts());
    }

    @Test void threeConflictingCopiesStayConflictedAcrossRepeatedBins() {
        var source=new CitySource((x,y) -> {
            var tile=new CityTile();
            int dx=(TILE-x)*4096, dz=(TILE-y)*4096;
            if (dx==0 || dz==0) tile.roads.add(new CityTile.Road(
                    new int[]{dx-64,dz-64,dx+64,dz+32},"primary",false,false,false,0));
            return new CityTiles.Snapshot("test",tile);
        },GRID,false,null,true,true);
        var all=source.query(-128,-128,256).roads();
        assertEquals(1,all.size());
        var cuts=all.getFirst().cuts();
        assertEquals(-1,cuts.start());
        assertFalse(cuts.sharesEdge(true,cuts,true));
        assertEquals(2,cuts.end() & 15);
        assertTrue(cuts.sharesEdge(false,cuts,false));
    }

    @Test void packedValuesExcludeEmptyOrImpossibleCuts() {
        for (long bad : new long[]{-2,16,3,12,1L<<50|1}) {
            assertThrows(IllegalArgumentException.class,() -> new RoadCuts(bad,0));
            assertThrows(IllegalArgumentException.class,() -> new RoadCuts(0,bad));
        }
        assertThrows(IllegalArgumentException.class,() -> new RoadCuts(0,0));
        assertFalse(new RoadCuts(-1,-1).sharesEdge(true,new RoadCuts(1,0),true));
    }
}

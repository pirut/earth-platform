package io.earthplatform.geography.globe;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CityPyramidDataTest {
    private static final double UNIT=MercatorGrid.UNIT.worldWidthBlocks()/(CityTiles.SIDE*(double)CityTile.EXTENT);

    @Test void poiIdsAndNamesArePositiveEvidenceInEitherLayerOrder() throws Exception {
        long id=8_000_000_123L;
        byte[] building=layer("building",id,3,Map.of("render_height",139,"colour","#e0d6aa"),rect(100,100,490,490));
        byte[] poi=poi(id,"attraction","attraction","Pyramid of Dawn");
        for (byte[] bytes : List.of(tile(building,poi),tile(poi,building))) {
            var urban=CityTile.read(bytes,true).buildings.getFirst();
            assertTrue(urban.pyramid()); assertEquals(id,urban.sourceId());
            assertEquals("#e0d6aa",urban.colour()); assertEquals(139,urban.height());
            var old=CityTile.read(bytes,false).buildings.getFirst();
            assertFalse(old.pyramid()); assertEquals(0,old.sourceId());
            assertEquals(urban.height(),old.height()); assertEquals(urban.colour(),old.colour());
            assertArrayEquals(urban.rings().getFirst(),old.rings().getFirst());
        }
        assertFalse(CityTile.read(tile(building,poi(id+1,"attraction","attraction","Pyramid of Dawn")),true)
                .buildings.getFirst().pyramid(),"a nearby POI cannot identify another building");
    }

    @Test void signedAndUnsignedRisesAreDecodedExactlyOnce() throws Exception {
        for (int rise : new int[]{139,136,66,278}) {
            for (Object value : List.of(rise,new Signed(rise))) {
                byte[] bytes=tile(layer("building",42,3,Map.of("render_height",value),rect(100,100,490,490)),
                        poi(42,"attraction","attraction","Pyramid of Dawn"));
                assertEquals(rise,CityTile.read(bytes,true).buildings.getFirst().height());
                assertEquals(rise,CityTile.read(bytes,false).buildings.getFirst().height());
            }
        }
    }
    private record Signed(int value) {}

    @Test void businessesTransportAndUnrelatedAttractionsNeverDonateAShape() throws Exception {
        byte[] building=layer("building",42,3,Map.of("render_height",139),rect(100,100,490,490));
        for (String name : List.of("Pyramid Hotel","Great Pyramid Museum","Pyramid Bus Stop","Pyramid Store",
                "Pyramid Resort","Pyramid Tower","Pyramid Casino","Pyramid Apartments","Obelisk"))
            assertFalse(CityTile.read(tile(building,poi(42,"attraction","attraction",name)),true)
                    .buildings.getFirst().pyramid(),name);
        for (String kind : List.of("lodging","shop","bus","tower"))
            assertFalse(CityTile.read(tile(building,poi(42,kind,"attraction","Pyramid of Dawn")),true)
                    .buildings.getFirst().pyramid(),kind);
        assertFalse(CityTile.read(tile(building,poi(42,"attraction","hotel","Pyramid of Dawn")),true)
                .buildings.getFirst().pyramid());
    }

    @Test void clippedEvidenceFollowsOnlyItsOwnIdAndRequiresACompleteUnion(@TempDir Path world) throws Exception {
        long id=123456;
        CityFixture.write(world,8192,8192,tile(layer("building",id,3,Map.of("render_height",139),rect(3900,200,4160,590))));
        CityFixture.write(world,8193,8192,tile(layer("building",id,3,Map.of("render_height",139),rect(-64,200,194,590)),
                poi(id,"attraction","attraction","Great Pyramid of Somewhere")));
        int x=(int)(4096*UNIT), z=(int)(300*UNIT);
        var source=new CitySource(world,MercatorGrid.UNIT,false,null,true);
        // A halo-only view stays on the east tile. Visible fragments may fetch their neighbour.
        int haloX=(int)((4096+194)*UNIT)+6;
        var partial=source.query(haloX,z,16).buildings().getFirst();
        assertTrue(partial.shape().pyramid()); assertFalse(partial.shape().complete());
        var visible=source.query(x+25,z,16).buildings().getFirst();
        assertTrue(visible.shape().complete()); assertTrue(visible.shape().pyramid());
        assertNotEquals(partial.id(),visible.id());
        assertEquals(partial.id(),source.query(haloX,z,16).buildings().getFirst().id());
        var joined=source.query(x-32,z,64).buildings();
        assertEquals(1,joined.size());
        assertEquals(visible.id(),joined.getFirst().id());
        // The halo can stitch when both tiles already belong to the road query.
        var halo=source.query(x-32,(int)(590*UNIT)+6,64).buildings();
        assertEquals(1,halo.size()); assertEquals(visible.id(),halo.getFirst().id());
        var shape=joined.getFirst().shape();
        assertEquals(id,shape.sourceId()); assertTrue(shape.pyramid()); assertTrue(shape.complete());
        double[] ring=joined.getFirst().rings().getFirst();
        double min=Double.POSITIVE_INFINITY,max=-min;
        for(int i=0;i<ring.length;i+=2) { min=Math.min(min,ring[i]);max=Math.max(max,ring[i]); }
        assertEquals(390*UNIT,max-min,1e-6);
        var reverse=source.query(x-16,z,64).buildings().getFirst();
        assertEquals(joined.getFirst().id(),reverse.id()); assertEquals(shape,reverse.shape());
        assertNull(new CitySource(world,MercatorGrid.UNIT,false,null).query(x-32,z,64).buildings().getFirst().shape());
    }

    @Test void anUncutOutlineWinsOverRoundedBufferedFragments(@TempDir Path world) throws Exception {
        long id=4321;
        int[] whole={3684,2753,4119,2766,4106,3201,3671,3188};
        int[] clip={-64,2763,23,2766,10,3201,-64,3199};
        CityFixture.write(world,8192,8192,tile(layer("building",id,3,Map.of("render_height",139),whole),
                poi(id,"attraction","attraction","Pyramid of Dawn")));
        CityFixture.write(world,8193,8192,tile(layer("building",id,3,Map.of("render_height",139),clip)));
        int x=(int)(4096*UNIT),z=(int)(2900*UNIT);
        var source=new CitySource(world,MercatorGrid.UNIT,false,null,true);
        var joined=source.query(x-32,z,64).buildings();
        assertEquals(1,joined.size());assertTrue(joined.getFirst().shape().complete());
        assertTrue(joined.getFirst().shape().pyramid());
        double[] outline=joined.getFirst().rings().getFirst();assertEquals(whole.length,outline.length);
        for(int i=0;i<whole.length;i++)assertEquals(whole[i]*UNIT,outline[i],1e-6);
        assertEquals(joined.getFirst().id(),source.query(x-16,z,64).buildings().getFirst().id());
    }

    @Test void matchingHeightAndOverlappingClipsDoNotTransferLandmarkEvidence(@TempDir Path world) throws Exception {
        CityFixture.write(world,8192,8192,tile(layer("building",7,3,Map.of("render_height",139),rect(3900,200,4160,590))));
        CityFixture.write(world,8193,8192,tile(layer("building",8,3,Map.of("render_height",139),rect(-64,200,194,590)),
                poi(8,"attraction","attraction","Pyramid of Dawn")));
        int x=(int)(4096*UNIT),z=(int)(300*UNIT);
        var buildings=new CitySource(world,MercatorGrid.UNIT,false,null,true).query(x-32,z,64).buildings();
        assertEquals(2,buildings.size());
        assertEquals(1,buildings.stream().filter(b->b.shape().pyramid()).count());
        assertTrue(buildings.stream().noneMatch(b->b.shape().complete()));
    }

    @Test void civicUseFollowsOnlyTheMatchingSourceAcrossASeam(@TempDir Path world) throws Exception {
        var tags = Map.<String, Object>of("render_height", 18);
        CityFixture.write(world, 8192, 8192, tile(layer("building", 8, 3, tags, rect(-64,200,194,590)),
                poi(8, "library", "library", "Library")));
        for (int id : new int[]{7, 8}) {
            CityFixture.write(world, 8191, 8192, tile(layer("building", id, 3, tags, rect(3900,200,4160,590))));
            var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
            var west = source.query(-80, 180, 8).buildings().getFirst();
            var east = source.query(80, 180, 8).buildings().getFirst();
            assertEquals(CitySource.Use.CIVIC, east.architecture().use());
            if (id == 7) {
                assertNull(west.architecture());
                assertNotEquals(east.id(), west.id());
                assertFalse(east.shape().complete());
            } else {
                assertEquals(east.id(), west.id());
                assertEquals(east.shape(), west.shape());
                assertTrue(west.shape().complete());
            }
        }
    }

    @Test void aPlainMiddleFragmentCannotCarryLandmarkEvidenceAcrossIds(@TempDir Path world) throws Exception {
        // The west arm (7) overlaps the bend (8). Only the south arm (8) has a POI.
        var tags = Map.<String, Object>of("render_height", 24);
        CityFixture.write(world, 8191, 8191, tile(layer("building", 7, 3, tags, rect(3896,3896,4160,3956))));
        CityFixture.write(world, 8192, 8191, tile(layer("building", 8, 3, tags,
                new int[]{-64,3896, 200,3896, 200,4160, 140,4160, 140,3956, -64,3956})));
        CityFixture.write(world, 8192, 8192, tile(layer("building", 8, 3, tags, rect(140,-64,200,200)),
                poi(8, "attraction", "attraction", "Pyramid of Dawn")));
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var west = source.query(-100, -100, 8).buildings().getFirst();
        var bend = source.query(92, -100, 8).buildings().getFirst();
        var south = source.query(92, 92, 8).buildings().getFirst();
        assertEquals(new CitySource.BuildingShape(7, false, false), west.shape());
        assertEquals(new CitySource.BuildingShape(8, true, false), bend.shape());
        assertEquals(bend.shape(), south.shape());
        assertEquals(bend.id(), south.id());
        assertNotEquals(west.id(), bend.id());
    }

    private static int[] rect(int x,int z,int u,int v) { return new int[]{x,z,u,z,u,v,x,v}; }
    private static byte[] poi(long id,String kind,String sub,String name) {
        return layer("poi",id,1,Map.of("class",kind,"subclass",sub,"name:en",name),new int[]{200,200});
    }
    private static byte[] tile(byte[]... layers) {
        Msg m=new Msg();for(byte[] layer:layers)m.field(26,layer);return m.toByteArray();
    }
    private static byte[] layer(String name,long id,int type,Map<String,Object> attributes,int[] path) {
        Msg geometry=new Msg().number(9).delta(path[0]).delta(path[1]);
        if(type==3) {
            geometry.number(((path.length/2-1)<<3)|2);
            for(int i=2;i<path.length;i+=2)geometry.delta(path[i]-path[i-2]).delta(path[i+1]-path[i-1]);
            geometry.number(15);
        }
        Msg tags=new Msg();for(int i=0;i<attributes.size();i++)tags.number(i).number(i);
        Msg feature=new Msg().number(8).number(id).field(18,tags).number(24).number(type).field(34,geometry);
        Msg layer=new Msg().text(10,name).field(18,feature);
        for(String key:attributes.keySet())layer.text(26,key);
        for(Object value:attributes.values())layer.field(34,value instanceof Signed signed
                ? new Msg().number(48).delta(signed.value()) : value instanceof Number n
                ? new Msg().number(40).number(n.longValue()):new Msg().text(10,value.toString()));
        return layer.number(40).number(4096).number(120).number(2).toByteArray();
    }
    private static final class Msg extends ByteArrayOutputStream {
        Msg number(long n) { while((n&~127L)!=0) { write((int)(128|n&127));n>>>=7; }write((int)n);return this; }
        Msg delta(int n) { return number(((long)n<<1)^(n>>31)); }
        Msg field(int tag,byte[] bytes) { number(tag).number(bytes.length);writeBytes(bytes);return this; }
        Msg field(int tag,Msg message) { return field(tag,message.toByteArray()); }
        Msg text(int tag,String text) { return field(tag,text.getBytes(UTF_8)); }
    }
}

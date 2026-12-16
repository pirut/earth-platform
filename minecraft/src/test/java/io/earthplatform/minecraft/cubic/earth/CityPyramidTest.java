package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityPyramidTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap();
        STONE=Set.of(Blocks.SANDSTONE,Blocks.CUT_SANDSTONE,Blocks.SMOOTH_SANDSTONE);
    }
    private static Set<Block> STONE;
    private static class Terrain implements CityPlan.Terrain {
        public int land(int x,int z) { return 64; }
        public int water(int x,int z) { return -100; }
        public double latitude(int x,int z) { return 20; }
        public double scale(int x,int z) { return 1; }
        public boolean urbanCities() { return true; }
    }
    private static List<double[]> box(double cx,double cz,double width,double depth,double angle) {
        double[] ring=new double[8];double c=Math.cos(angle),s=Math.sin(angle);
        double[] corners={-width/2,-depth/2,width/2,-depth/2,width/2,depth/2,-width/2,depth/2};
        for(int i=0;i<8;i+=2) { ring[i]=cx+c*corners[i]-s*corners[i+1];ring[i+1]=cz+s*corners[i]+c*corners[i+1]; }
        return List.of(ring);
    }
    private static Building pyramid(double side,int height) { return feature(box(0,0,side,side,0),height,0,new BuildingShape(77,true,true)); }
    private static Building feature(List<double[]> rings,int height,int base,BuildingShape shape) {
        return new Building(19,rings,height,base,"",null,shape);
    }

    @Test void mappedRisesStayExactAndProportionsRejectImplausibleBoxes() {
        Terrain terrain=new Terrain();
        for(int[] dimensions:new int[][]{{230,139,139},{215,136,136},{102,66,66},{150,92,92}}) {
            var b=new CityBuilding(pyramid(dimensions[0],dimensions[1]),4,terrain);
            assertNotNull(b.pyramid);assertEquals(dimensions[2],b.height);assertEquals(64+dimensions[2],b.top);
        }
        // Mercator's ground scale affects proportions; the footprint stays in source block coordinates.
        var scaled=new Terrain() { public double scale(int x,int z) { return .85; } };
        var b=new CityBuilding(pyramid(230/.85,139),4,scaled);
        assertNotNull(b.pyramid);assertEquals(139,b.height);
    }

    @Test void shapeRequiresEvidenceCompletenessASquareBaseAndPlausibleRise() {
        Terrain t=new Terrain();
        var square=box(0,0,230,230,0);
        for(Building f:List.of(feature(square,139,0,null),feature(square,139,0,new BuildingShape(77,false,true)),
                feature(square,139,0,new BuildingShape(77,true,false)),feature(square,139,10,new BuildingShape(77,true,true)),
                pyramid(25,30),pyramid(230,20),pyramid(230,900),pyramid(230,278),
                feature(box(0,0,230,80,.4),139,0,new BuildingShape(77,true,true)),
                feature(List.of(new double[]{0,0,230,0,230,100,100,100,100,230,0,230}),139,0,new BuildingShape(77,true,true)),
                feature(List.of(square.getFirst(),new double[]{-10,-10,-10,10,10,10,10,-10}),139,0,new BuildingShape(77,true,true))))
            assertNull(CityPyramid.prepare(f,t),f.toString());
        Terrain wet=new Terrain() { public int water(int x,int z) { return 80; } };
        assertNull(CityPyramid.prepare(pyramid(230,139),wet));
    }

    @Test void clippedNamedLandmarksKeepTheDemUntilTheirOutlineIsComplete() {
        var f=feature(box(0,0,100,100,0),139,0,new BuildingShape(77,true,false));
        var b=new CityBuilding(f,3,new Terrain());
        assertNull(b.sample(.5,.5,1));
        assertNull(b.sample(.5,.5,8));
    }

    @Test void surveyRefinementCannotTurnANamedPyramidIntoPodiumsAndTowers() {
        int width=44,rows=44;short[] cells=new short[width*rows];
        for(int row=2;row<42;row++)for(int col=2;col<42;col++)
            cells[row*width+col]=(short)(row<18 && col<10 ? 800
                    : row<18 && col>=30 && col<38 ? 560 : 60);
        var raster=new CityHeights.Raster(0,0,4,width,rows,cells);
        var f=feature(box(88,-88,160,160,0),86,0,new BuildingShape(77,true,true));
        assertTrue(CityMassing.parts(f,io.earthplatform.geography.globe.MercatorGrid.UNIT,raster).isEmpty());
        var ordinary=new Building(f.id(),f.rings(),f.height(),f.base(),f.colour());
        assertFalse(CityMassing.parts(ordinary,io.earthplatform.geography.globe.MercatorGrid.UNIT,raster).isEmpty());
    }

    @Test void legacyV1ThroughV3IgnorePyramidEvidence() {
        for(int version=1;version<=3;version++) {
            int v=version;
            var t=new Terrain() {
                public boolean urbanCities() { return false; }
                public boolean detailedCities() { return v>=2; }
                public boolean horizonCities() { return v>=3; }
            };
            var tagged=pyramid(230,139);
            var plain=new Building(tagged.id(),tagged.rings(),tagged.height(),0,"");
            var a=new CityBuilding(tagged,3,t);var b=new CityBuilding(plain,3,t);
            assertNull(a.pyramid);assertEquals(b.top,a.top);
            for(int step:new int[]{1,4,8})for(double x:new double[]{-110.5,-60.5,.5,60.5,110.5}) {
                var p=a.sample(x,.5,step);var q=b.sample(x,.5,step);
                assertEquals(q.roof(),p.roof());
                for(int y=a.bottom;y<=p.roof();y+=3)assertSame(q.state(y,step),p.state(y,step));
            }
        }
    }

    @Test void rotatedFourFacesMeetAtTheMappedCentreWithoutRoomsOrGlassAtEveryLevel() {
        double angle=.37,c=Math.cos(angle),s=Math.sin(angle),cx=80.25,cz=-40.25;
        var f=feature(box(cx,cz,230,230,angle),139,0,new BuildingShape(77,true,true));
        var b=new CityBuilding(f,9,new Terrain());assertNotNull(b.pyramid);
        for(int step:new int[]{1,2,4,8,16,32}) {
            assertEquals(b.top,b.sample(cx,cz,step).roof());
            int previous=b.top;
            for(int d=20;d<115;d+=20) {
                int expected=64+(int)Math.floor(139*(1-d/115.));
                int roof=b.sample(cx+c*d,cz+s*d,step).roof();
                assertEquals(expected,roof,1);assertTrue(roof<previous);previous=roof;
                for(double[] p:new double[][]{{cx-c*d,cz-s*d},{cx-s*d,cz+c*d},{cx+s*d,cz-c*d}})
                    assertEquals(roof,b.sample(p[0],p[1],step).roof(),1);
                var slice=b.sample(cx+c*d,cz+s*d,step);
                assertFalse(slice.entry());assertEquals(0,slice.kit());
                for(int y=b.bottom;y<=slice.roof();y++)assertTrue(STONE.contains(slice.state(y,step).getBlock()));
            }
            assertNull(b.sample(cx+c*116,cz+s*116,step));
        }
    }

    @Test void perimeterMedianIgnoresTheRaisedCentreAndIsolatedSpikes() {
        var t=new Terrain() {
            public int land(int x,int z) {
                if(Math.abs(x)<115 && Math.abs(z)<115)return 64+(int)(139*(1-Math.max(Math.abs(x),Math.abs(z))/115.));
                return x>100 && z>110 ? 110 : 64;
            }
        };
        var b=new CityBuilding(pyramid(230,139),1,t);
        assertNotNull(b.pyramid);assertEquals(64,b.ground);assertEquals(203,b.top);
    }

    @Test void planFillsFoundationsClearsDemAndSuppressesRoadsAndDecksAtEveryMappedStep() {
        var t=new Terrain() {
            public int land(int x,int z) { return x>=0 && x<230 && z>=0 && z<230 ? (x<12 ? 48 : 190) : 64; }
        };
        var f=feature(box(115,115,230,230,0),139,0,new BuildingShape(77,true,true));
        var b=new CityBuilding(f,4,t);assertEquals(64,b.ground);
        var road=new CitySource.Road(-20,8.5,260,8.5,"primary",false,false,false,0,0,0);
        var deck=new CitySource.Road(-20,8.5,260,8.5,"primary",false,true,false,2,100,100);
        for(int step:new int[]{1,2,4,8,16,32}) {
            var plan=CityPlan.build(0,0,step,t,new CitySource.Features(List.of(f),List.of(road,deck)),ignored->b);
            assertNotSame(CityPlan.EMPTY,plan);
            for(int i=0;i<256;i++) {
                int x=(i&15)*step,z=(i>>4)*step;
                var expected=b.sample(x+(step>>1)+.5,z+(step>>1)+.5,step);
                if(expected==null)continue;
                var cell=plan.cells[i];assertNotNull(cell);assertEquals(expected.roof(),cell.top());
                assertFalse(cell.open());assertTrue(STONE.contains(cell.state(cell.top(),step).getBlock()));
                assertTrue(STONE.contains(cell.state(64,step).getBlock()));
                assertTrue(cell.state(Math.max(191,cell.top()+1),step).isAir(),"clear raised DEM above shoulders");
                if(x+(step>>1)<12)assertTrue(STONE.contains(cell.state(49,step).getBlock()),"fill the foundation");
                int end=Math.max(Math.max(t.land(x+(step>>1),z+(step>>1))+32,b.top+2),cell.top()+40);
                assertTrue(cell.replaced(end));assertTrue(cell.state(end,step).isAir());
                assertFalse(cell.replaced(end+1));assertNull(cell.state(end+1,step));
                assertTrue(plan.highest+plan.clearance>=end);
                assertTrue(plan.highest+plan.clearance>=222,"stamp range includes surviving terrain");
            }
        }
    }

    @Test void compactFarPacketsClearTheSameRaisedDemAtLevelsOneThroughThree() {
        var t=new Terrain() {
            public int land(int x,int z) { return x>=0 && x<230 && z>=0 && z<230 ? 190 : 64; }
        };
        var f=feature(box(115,115,230,230,0),139,0,new BuildingShape(77,true,true));
        var b=new CityBuilding(f,2,t);
        var plains=SurfacePacketFixtures.biomes().getHolderOrThrow(Biomes.PLAINS);
        for(int level=1;level<=3;level++) {
            int step=1<<level,height=256/step;
            var plan=CityPlan.build(0,0,step,t,new CitySource.Features(List.of(f),List.of()),ignored->b);
            var runs=new ArrayList<List<FarSurfacePacket.Run>>();
            for(int i=0;i<256;i++)runs.add(List.of(new FarSurfacePacket.Run(191/step+1,Blocks.STONE.defaultBlockState()),
                    new FarSurfacePacket.Run(height,Blocks.AIR.defaultBlockState())));
            var out=new FarColumn();out.bottom=0;
            out.packet=new FarSurfacePacket(level,0,height,out.drops,plains,java.util.Collections.nCopies(16,plains),runs);
            assertTrue(CityFarOverlay.apply(level,plan,out));
            for(int i=0;i<256;i++) {
                var cell=plan.cells[i];if(cell==null)continue;
                int high=cell.top()>>level;
                for(int row=64>>level;row<height;row++) {
                    int y=row==high?cell.top():row*step+(step>>1);
                    var expected=cell.state(y,step);if(expected==null)continue;
                    int run=out.packet.firstRun(i);
                    while(out.packet.runEnd(run)<=row)run++;
                    assertSame(expected,out.packet.runState(run),"level "+level+" cell "+i+" row "+row);
                }
            }
        }
    }
}

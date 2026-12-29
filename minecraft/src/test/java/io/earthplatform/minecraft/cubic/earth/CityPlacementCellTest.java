package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.List;
import java.util.function.IntBinaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.geography.globe.CityWaterfront.*;
import static org.junit.jupiter.api.Assertions.*;

/** Single tree decisions are checked against complete canonical plans, including their block states. */
class CityPlacementCellTest {
    private static final int SEA = EarthGenerator.SEA;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Terrain implements CityPlan.Terrain, CityShore.Urban {
        final int x0, z0;
        IntBinaryOperator height = (x,z) -> SEA+3, water = (x,z) -> -100;
        Features context;
        boolean warm;
        int heights, waters, contexts;
        Terrain(int x0, int z0) { this.x0=x0; this.z0=z0; }
        @Override public int land(int x, int z) { heights++; return height.applyAsInt(x,z); }
        @Override public int water(int x, int z) { waters++; return water.applyAsInt(x,z); }
        @Override public double latitude(int x, int z) { return warm ? 26 : 49; }
        // Sampling scale at the root instead of the canonical chunk centre changes road widths.
        @Override public double scale(int x, int z) { return x == x0+8 && z == z0+8 ? .4 : 1.8; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean warmCoast(int x, int z) { return warm; }
        @Override public boolean builtUp(int x, int z) { return true; }
        @Override public Features surroundings(int x, int z, int width) { contexts++; return context; }
    }

    private static Building box(long id, double x, double z, double width, double depth, int top, int base) {
        return new Building(id, List.of(new double[]{x,z,x+width,z,x+width,z+depth,x,z+depth}), top, base, "beige");
    }

    private static Road road(int x0, int z0, double x, double z, double ex, double ez, String kind, boolean bridge) {
        return new Road(x0+x,z0+z,x0+ex,z0+ez,kind,false,bridge,false,bridge ? 1 : 0,100,100);
    }

    private static CityWaterfront map(int x0, int z0, IntBinaryOperator flags) {
        int width=192, halo=80;
        int[] cells=new int[width*width];
        for (int z=0; z<width; z++) for (int x=0; x<width; x++)
            cells[z*width+x]=flags.applyAsInt(x-halo,z-halo);
        return CityWaterfront.raster(x0-halo,z0-halo,width,cells);
    }

    @Test void everyCellMatchesFullPlansAcrossGradesWetLotsRoadOverlapsAndThinCaps() {
        for (int x0 : new int[]{-16, 0, 128}) for (boolean wet : new boolean[]{false,true}) {
            int z0=-16;
            Terrain t=new Terrain(x0,z0);
            t.height=(x,z) -> wet && x-x0 >= 10 ? SEA-5 : SEA+3+Math.floorDiv(x-x0,6);
            t.water=(x,z) -> wet && x-x0 >= 10 ? SEA : -100;
            Building courtyard=new Building(1,List.of(
                    new double[]{x0-2,z0-2,x0+18,z0-2,x0+18,z0+18,x0-2,z0+18},
                    new double[]{x0+3,z0+3,x0+3,z0+13,x0+13,z0+13,x0+13,z0+3}),22,0,"beige");
            var features=new Features(List.of(courtyard,
                    box(2,x0+1,z0+1,5,14,72,22),
                    box(3,x0+7.05,z0+7.05,.1,.1,110,72)), List.of(
                    road(x0,z0,-20,8.5,8.5,8.5,"primary",false),
                    road(x0,z0,8.5,8.5,35,8.5,"primary",false),
                    road(x0,z0,8.5,-20,8.5,8.5,"secondary",false),
                    road(x0,z0,8.5,8.5,8.5,35,"secondary",false),
                    road(x0,z0,-20,4.5,35,4.5,"secondary",true)));
            assertAllCells(t,features);
        }
    }

    @Test void everyCellMatchesManagedGroundPalmCrownsAndShorelineHalos() {
        for (int x0 : new int[]{-16,0}) for (boolean warm : new boolean[]{false,true}) {
            Terrain t=new Terrain(x0,0);
            t.warm=warm;
            t.height=(x,z) -> x-x0 >= 8 ? SEA-1 : SEA+3;
            t.water=(x,z) -> x-x0 >= 8 ? SEA : -100;
            CityWaterfront waterfront=map(x0,0,(x,z) -> x >= 8 ? OCEAN | (z == 3 ? PIER : 0)
                    : z < 3 ? PARKING : z < 6 ? POOL : z < 10 ? PITCH : GRASS);
            var features=new Features(List.of(),List.of(road(x0,0,-60,-20,70,-20,"residential",false)),waterfront);
            t.context=features;
            assertAllCells(t,features);
        }
        Terrain palms=new Terrain(0,0);
        palms.warm=true;
        var lawn=new Features(List.of(),List.of(road(0,0,-60,-40,70,-40,"residential",false)),
                map(0,0,(x,z) -> GRASS));
        palms.context=lawn;
        CityPlan full=CityPlan.build(0,0,1,palms,lawn,f -> new CityBuilding(f,1234,palms));
        assertFalse(full.cells[5*16+5].keepsVegetation(),"fixture contains a mapped palm root");
        assertTrue(full.cells[5*16+5].top() > SEA+10);
        assertAllCells(palms,lawn);
    }

    @Test void allOceanShortcutStillUsesTheWholeChunkAndItsFiveCanonicalProbes() {
        Terrain t=new Terrain(0,0);
        t.height=(x,z) -> x == 7 && z == 7 ? SEA-1 : SEA-80;
        var features=new Features(List.of(),List.of(),map(0,0,(x,z) -> OCEAN));
        t.context=features;
        assertSame(CityPlan.EMPTY,CityPlan.build(0,0,1,t,features,f -> new CityBuilding(f,1234,t)));
        t.heights=t.contexts=0;
        assertNull(CityPlan.placementCell(7,7,t,features,f -> new CityBuilding(f,1234,t)));
        assertEquals(5,t.heights);
        assertEquals(0,t.contexts);
        t.heights=0;
        var input=new CityPlan.PlacementInput(0,0,features);
        for (int x=0; x<16; x++)
            assertNull(CityPlan.placementCell(x,7,t,input,f -> new CityBuilding(f,1234,t)));
        assertEquals(5,t.heights,"successful no-change evidence is shared too");
        assertEquals(0,t.contexts);

        // A sand pixel elsewhere defeats allOcean, even though the target itself is ocean.
        features=new Features(List.of(),List.of(),map(0,0,(x,z) -> x == 15 && z == 15 ? SAND : OCEAN));
        t.context=features;
        assertNotNull(CityPlan.placementCell(7,7,t,features,f -> new CityBuilding(f,1234,t)));
        assertAllCells(t,features);
    }

    @Test void neighboringWaterCandidatesRequireCompleteEvidenceEvenForATargetOnGrass() {
        Terrain t=new Terrain(0,0) {
            @Override public boolean builtUp(int x, int z) { return false; }
            @Override public Features surroundings(int x, int z, int width) {
                if (++contexts > 1) throw new MissingTerrainException("incomplete neighboring water evidence");
                return context;
            }
        };
        var features=new Features(List.of(),List.of(),map(0,0,(x,z) -> x == 15 && z == 15 ? OCEAN : GRASS));
        t.context=features;
        assertThrows(MissingTerrainException.class,
                () -> CityPlan.build(0,0,1,t,features,f -> new CityBuilding(f,1234,t)));
        t.contexts=0;
        assertThrows(MissingTerrainException.class,
                () -> CityPlan.placementCell(0,0,t,features,f -> new CityBuilding(f,1234,t)));
    }

    @Test void oneManagedCellDoesNotSurveyTheOther255Cells() {
        Terrain t=new Terrain(0,0);
        var features=new Features(List.of(),List.of(),map(0,0,(x,z) -> PARKING));
        t.context=features;
        CityPlan full=CityPlan.build(0,0,1,t,features,f -> new CityBuilding(f,1234,t));
        assertEquals(256,t.heights);
        assertEquals(256,t.waters);
        t.heights=t.waters=0;
        CityPlan.Cell single=CityPlan.placementCell(3,7,t,features,f -> new CityBuilding(f,1234,t));
        assertEquals(1,t.heights);
        assertEquals(1,t.waters);
        assertCell(full.cells[7*16+3],single,"bounded parking cell");
    }

    @Test void rootsShareChunkContextAndWaterEvidenceWithoutRepeatingUnrelatedTerrainProbes() {
        Terrain t=new Terrain(-16,0);
        var features=new Features(List.of(),List.of(),map(-16,0,
                (x,z) -> x == 15 && z == 15 ? OCEAN : PARKING));
        t.context=features;
        var full=CityPlan.build(-16,0,1,t,features,f -> new CityBuilding(f,1234,t));
        t.heights=t.waters=t.contexts=0;
        var input=new CityPlan.PlacementInput(-16,0,features);
        for (int x=-16; x<0; x++) {
            var actual=CityPlan.placementCell(x,0,t,input,f -> new CityBuilding(f,1234,t));
            assertCell(full.cells[x+16],actual,"shared parking "+x);
        }
        assertEquals(1,t.contexts,"flags, development and water evidence belong to the chunk");
        assertEquals(16,t.heights,"only requested columns need terrain");
        assertEquals(16,t.waters,"the neighboring water candidate needs evidence, not a bed survey");
        assertTrue(input.covers(-1,15));
        assertFalse(input.covers(0,0));
        assertFalse(input.covers(-17,0));
        assertThrows(IllegalArgumentException.class,
                () -> CityPlan.placementCell(0,0,t,input,f -> new CityBuilding(f,1234,t)));
    }

    @Test void failedSharedWaterEvidenceIsRetriedBeforeAnyRootCanUseTheContext() {
        boolean[] missing={true};
        Terrain t=new Terrain(0,0) {
            @Override public boolean builtUp(int x, int z) { return false; }
            @Override public Features surroundings(int x, int z, int width) {
                if (++contexts > 1 && missing[0]) throw new MissingTerrainException("neighbor not ready");
                return context;
            }
        };
        var features=new Features(List.of(),List.of(),map(0,0,
                (x,z) -> x == 15 && z == 15 ? OCEAN : PARKING));
        t.context=features;
        var input=new CityPlan.PlacementInput(0,0,features);
        assertThrows(MissingTerrainException.class,
                () -> CityPlan.placementCell(0,0,t,input,f -> new CityBuilding(f,1234,t)));
        assertEquals(2,t.contexts);
        assertEquals(0,t.heights,"incomplete chunk evidence must fail before target terrain");
        missing[0]=false;
        var actual=CityPlan.placementCell(0,0,t,input,f -> new CityBuilding(f,1234,t));
        assertNotNull(actual);
        assertEquals(11,t.contexts,"retry must complete the central and eight neighboring windows");
        CityPlan.placementCell(1,0,t,input,f -> new CityBuilding(f,1234,t));
        assertEquals(11,t.contexts,"only successfully completed evidence is reused");
        var full=CityPlan.build(0,0,1,t,features,f -> new CityBuilding(f,1234,t));
        assertCell(full.cells[0],actual,"retried shore context");
    }

    private static void assertAllCells(Terrain t, Features features) {
        var full=CityPlan.build(t.x0,t.z0,1,t,features,f -> new CityBuilding(f,1234,t));
        var input=new CityPlan.PlacementInput(t.x0,t.z0,features);
        for (int i=0; i<256; i++) {
            int x=t.x0+(i & 15),z=t.z0+(i >> 4);
            var single=CityPlan.placementCell(x,z,t,features,f -> new CityBuilding(f,1234,t));
            assertCell(full.cells[i],single,"cell "+x+","+z);
            var shared=CityPlan.placementCell(x,z,t,input,f -> new CityBuilding(f,1234,t));
            assertCell(full.cells[i],shared,"shared cell "+x+","+z);
        }
        // Cached palms must agree even when a later root visits a previously sampled crown.
        for (int i=255; i>=0; i--) {
            int x=t.x0+(i & 15),z=t.z0+(i >> 4);
            var shared=CityPlan.placementCell(x,z,t,input,f -> new CityBuilding(f,1234,t));
            assertCell(full.cells[i],shared,"revisited cell "+x+","+z);
        }
    }

    private static void assertCell(CityPlan.Cell expected, CityPlan.Cell actual, String label) {
        assertEquals(expected == null,actual == null,label);
        if (expected == null) return;
        assertEquals(expected.keepsVegetation(),actual.keepsVegetation(),label+" vegetation");
        assertEquals(expected.open(),actual.open(),label+" landing");
        assertEquals(expected.overWater(),actual.overWater(),label+" wet");
        assertEquals(expected.mappedWater(),actual.mappedWater(),label+" water level");
        assertEquals(expected.top(),actual.top(),label+" top");
        for (int y=SEA-90; y<=SEA+150; y++)
            assertSame(expected.state(y, 1, CitySampling.NEAR),actual.state(y, 1, CitySampling.NEAR),label+" y="+y);
    }
}

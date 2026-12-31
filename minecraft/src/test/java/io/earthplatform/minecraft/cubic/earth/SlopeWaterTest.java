package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link SlopeWater}: shadowed mountainsides the maps read as water are land, and everything else stays, over country drawn here. */
@Timeout(60)
class SlopeWaterTest {
    @FunctionalInterface private interface At { boolean at(int x, int z); }
    @FunctionalInterface private interface Metres { double at(int x, int z); }

    /** Country where all is as on a shadowed mountainside until a test draws something else. */
    private static final class Country implements SlopeWater.Site {
        At wet = WALL, sea = NOWHERE, shaded = EVERYWHERE, seen = NOWHERE, stream = NOWHERE, reservoir = NOWHERE;
        At water;
        double scale = 1;
        Metres metres = STEEP, scaled = null;
        int arrivals;

        @Override public boolean wet(int x, int z) { return wet.at(x, z); }
        @Override public boolean sea(int x, int z) { return sea.at(x, z); }
        @Override public double metres(int x, int z) { return metres.at(x, z); }
        @Override public boolean shaded(int x, int z) { return shaded.at(x, z); }
        @Override public boolean seenWet(int x, int z) { return seen.at(x, z); }
        @Override public boolean stream(int x, int z) { return stream.at(x, z); }

        @Override public boolean reservoir(int x, int z) { return reservoir.at(x, z); }
        @Override public boolean water(int x, int z) { return water == null ? wet(x, z) : water.at(x, z); }
        @Override public int arrivals() { return arrivals; }
        @Override public double metresPerBlock(int x, int z) { return scaled == null ? scale : scaled.at(x, z); }

        SlopeWater cover() { return new SlopeWater(this); }
    }

    private static final At NOWHERE = (x, z) -> false, EVERYWHERE = (x, z) -> true;
    /** Some 9 hectares with a ragged edge, off the cells' and the tiles' own lines. */
    private static final At WALL = (x, z) -> Math.hypot(x - 37, (z + 21) * 0.7) < 150 + 9 * Math.sin(x * 0.07) + 6 * Math.cos(z * 0.09);
    private static final Metres STEEP = (x, z) -> 2000 + 0.6 * z + 0.1 * x;

    private static List<int[]> columns(At wet, int half, int step) {
        List<int[]> at = new ArrayList<>();
        for (int z = -half; z < half; z += step) for (int x = -half; x < half; x += step) if (wet.at(x, z)) at.add(new int[] {x, z});
        assertFalse(at.isEmpty());
        return at;
    }

    /** The one answer every column of the water gets, each asked of a finder of its own now and then. */
    private static boolean land(SlopeWater finder, At wet, int half) {
        List<int[]> at = columns(wet, half, 7);
        boolean first = finder.mountainside(at.getFirst()[0], at.getFirst()[1], 1);
        for (int[] p : at) assertEquals(first, finder.mountainside(p[0], p[1], 1), "at " + p[0] + ", " + p[1]);
        return first;
    }

    @Test
    void aMountainsideInShadowIsLand() {
        Country country = new Country();
        assertTrue(land(country.cover(), country.wet, 300));
    }

    @Test
    void aNewLakeOverAnOldGlacierStaysForItLiesUnderOpenSky() {
        // San Quintin, Patagonia: a lake 1,224 cells large on the ice's old heights, 2% of them level, climbing 28 m.
        Country country = new Country();
        country.metres = (x, z) -> 60 + 0.12 * z;
        assertTrue(land(country.cover(), country.wet, 300), "in shadow it would be a mountainside");
        country.shaded = NOWHERE;
        assertFalse(land(country.cover(), country.wet, 300));
    }

    @Test
    void aValleyOnlyPartlyInShadowStaysForAStreamMayRunInIt() {
        // Below the lower Grindelwald glacier a valley with the Weisse Luetschine in it is half in shadow, and the new lake at
        // 1,338 m nine tenths, both over the old ice's heights. The walls that are none lie in shadow all but whole.
        for (int[] lit : new int[][] {{-20, 1}, {-125, 1}, {-215, 0}}) {
            Country country = new Country();
            country.shaded = (x, z) -> z > lit[0];
            assertEquals(lit[1] == 0, land(country.cover(), country.wet, 300), "lit up to " + lit[0]);
        }
    }

    @Test
    void waterThatWasSeenOrThatAStreamFollowsStays() {
        Country seen = new Country(), stream = new Country(), little = new Country();
        seen.seen = (x, z) -> z < -80;
        stream.stream = (x, z) -> Math.abs(x) < 32;
        little.seen = little.stream = (x, z) -> Math.hypot(x, z) < 24;
        for (Country country : List.of(seen, stream)) {
            assertFalse(land(country.cover(), country.wet, 300));
        }
        assertTrue(land(little.cover(), little.wet, 300), "a few cells of either are not enough");
    }

    @Test
    void levelOrLowWaterStays() {
        Country gentle = new Country(), low = new Country();
        gentle.metres = (x, z) -> 2000 + (z < -60 ? 0.03 : 0.6) * (z + 60);
        low.metres = (x, z) -> 2000 + 0.06 * z;
        assertFalse(land(gentle.cover(), gentle.wet, 300), "a fifth of it is level");
        assertFalse(land(low.cover(), low.wet, 300), "it climbs under 24 m");
    }

    @Test
    void aTarnUnderItsWallStays() {
        // The tarn is a twentieth of what the shadow joins to it, too little for the share of level ground to tell.
        Country country = new Country();
        country.wet = (x, z) -> Math.abs(x) < 240 && Math.abs(z) < 240;
        country.metres = (x, z) -> 2000 + 0.6 * Math.max(z, -240 + 60) - (Math.abs(x) < 44 || z > -180 ? 0 : 0.6 * (-180 - z));
        assertFalse(land(country.cover(), country.wet, 300));
        country.metres = STEEP;
        assertTrue(land(country.cover(), country.wet, 300));
    }

    @Test
    void aGorgeInShadowStaysAndAWallIsLandWhateverABlockIsAcross() {
        // The Truemmelbach's gorge is some 40 m wide, and the stream and its falls run in it.
        for (double scale : new double[] {0.5, 0.56, 0.69, 1, 1.4, 2}) {
            Country wall = new Country(), gorge = new Country();
            wall.scale = gorge.scale = scale;
            wall.wet = (x, z) -> WALL.at((int) Math.round(x * scale), (int) Math.round(z * scale));
            gorge.wet = (x, z) -> Math.abs(x * scale - 40 * Math.sin(z * scale / 90)) < 20 && Math.abs(z * scale) < 280;
            wall.metres = gorge.metres = (x, z) -> 2000 + 0.6 * z * scale + 0.1 * x * scale;
            assertTrue(land(wall.cover(), wall.wet, (int) (300 / scale)), scale + " m a block");
            assertFalse(land(gorge.cover(), gorge.wet, (int) (300 / scale)), scale + " m a block");
        }
    }

    @Test
    void slopesPoolsAndSizeAreInMetres() {
        // Ground that falls 4 cm in the metre is gentle however many blocks a metre is, and a tarn 40 m across a pool.
        for (double scale : new double[] {0.5, 1, 2}) {
            Country gentle = new Country(), tarn = new Country(), large = new Country();
            gentle.scale = tarn.scale = large.scale = scale;
            gentle.wet = tarn.wet = (x, z) -> Math.abs(x * scale) < 240 && Math.abs(z * scale) < 480;
            gentle.metres = (x, z) -> 2000 + 0.04 * z * scale;
            tarn.metres = (x, z) -> 2000 + (Math.max(Math.abs(x * scale), Math.abs(z * scale)) < 48 ? 0 : 0.6 * z * scale);
            large.wet = (x, z) -> Math.abs(x * scale) < 620 && Math.abs(z * scale) < 620;
            large.metres = (x, z) -> 2000 + 0.6 * z * scale;
            for (Country country : List.of(gentle, tarn, large)) assertFalse(country.cover().mountainside(100, 100, 1), scale + " m a block");
        }
    }

    @Test
    void aReservoirNewerThanTheSurveyStays() {
        Country country = new Country();
        country.reservoir = (x, z) -> z < -80;
        assertFalse(land(country.cover(), country.wet, 300));
    }

    @Test
    void waterJoinedToTheSeaOrTooLargeToFollowStays() {
        Country sea = new Country(), large = new Country(), far = new Country();
        sea.sea = (x, z) -> z < -170;
        large.wet = (x, z) -> Math.abs(x) < 620 && Math.abs(z) < 620;
        far.wet = (x, z) -> Math.abs(z) < 12 && Math.abs(x) < 4 * SlopeWater.REACH + 40;
        assertFalse(land(sea.cover(), sea.wet, 300));
        // From its middle, its edge and a corner alike.
        for (int[] at : new int[][] {{0, 0}, {-610, 10}, {610, 610}, {300, -500}}) assertFalse(large.cover().mountainside(at[0], at[1], 1));
        for (int x : new int[] {-4100, 0, 4100}) assertFalse(far.cover().mountainside(x, 0, 1));
    }

    @Test
    void aTipCutOffByTheCellsGoesWithItsMountainsideAndAPoolAloneStays() {
        Country country = new Country();
        At body = (x, z) -> x < 96 && x >= -104 && Math.abs(z) < 120, tip = (x, z) -> x >= 104 && x < 120 && z >= 0 && z < 16;
        At alone = (x, z) -> x >= 200 && x < 216 && z >= 0 && z < 16;
        country.wet = (x, z) -> body.at(x, z) || tip.at(x, z) || alone.at(x, z);
        for (boolean tipFirst : new boolean[] {true, false}) {
            SlopeWater finder = country.cover();
            if (!tipFirst) assertTrue(finder.mountainside(0, 0, 1));
            assertTrue(finder.mountainside(110, 8, 1));
            assertTrue(finder.mountainside(0, 0, 1));
            assertFalse(finder.mountainside(208, 8, 1));
        }
    }

    @Test
    void aTipSeenWetOrOnAStreamOrUnderOpenSkyStays() {
        At tip = (x, z) -> x >= 104 && x < 120 && z >= 0 && z < 16;
        for (BiConsumer<Country, At> as : List.<BiConsumer<Country, At>>of((c, t) -> { }, (c, t) -> c.seen = t, (c, t) -> c.stream = t, (c, t) -> c.shaded = (x, z) -> !t.at(x, z))) {
            Country country = new Country();
            country.wet = (x, z) -> x < 96 && x >= -104 && Math.abs(z) < 120 || tip.at(x, z);
            as.accept(country, tip);
            boolean alike = country.seen == NOWHERE && country.stream == NOWHERE && country.shaded == EVERYWHERE;
            SlopeWater finder = country.cover();
            assertEquals(alike, finder.mountainside(110, 8, 1));
            assertTrue(finder.mountainside(0, 0, 1));
        }
    }

    /** Water left beside {@link #WALL}, which the first finder tells for a mountainside. */
    private static Country left(At wet) {
        Country left = new Country();
        left.wet = (x, z) -> wet.at(x, z) && !WALL.at(x, z);
        left.water = (x, z) -> wet.at(x, z) || WALL.at(x, z);
        left.metres = (x, z) -> 2000 + 0.06 * z;
        return left;
    }

    private static final At BESIDE = (x, z) -> x > 37 && x < 420 && Math.abs(z + 21) < 90;

    @Test
    void waterOfTheSameShadowOnTheOtherMapGoesWithTheMountainside() {
        // The foot of Civetta's north-west wall: the land cover's part of the shadow is judged, and the surface water record's lies on along it.
        Country left = left(BESIDE);
        assertFalse(land(left.cover(), left.wet, 450), "too low to be told by itself");
        assertTrue(land(new SlopeWater(left, new Country().cover()), left.wet, 450));
        Country nothing = new Country();
        nothing.wet = NOWHERE;
        assertFalse(land(new SlopeWater(left, nothing.cover()), left.wet, 450), "Stigfossen: a shaded fall by no such mountainside");
    }

    @Test
    void scrapsInAChainGoWithTheMountainsideButNotPastAWiderGap() {
        for (double scale : new double[] {0.7, 1, 1.4}) {
            // Each some metres off the last, and only the first by the wall. Where cells are larger a gap counts for more.
            int narrow = scale > 1 ? 8 : 16;
            for (int gap : new int[] {narrow, 70}) {
                Country wall = new Country(), left = new Country();
                wall.scale = left.scale = scale;
                wall.wet = (x, z) -> x * scale < 0 && x * scale > -300 && Math.abs(z * scale) < 150;
                left.wet = (x, z) -> x >= 0 && Math.abs(z * scale) < 12 && (x * scale) % (gap + 24) >= gap && x * scale < 4 * (gap + 24);
                left.water = (x, z) -> left.wet.at(x, z) || wall.wet.at(x, z);
                assertEquals(gap == narrow, new SlopeWater(left, wall.cover()).mountainside((int) (3 * (gap + 24) / scale + (gap + 12) / scale), 0, 1), gap + " m, scale " + scale);
            }
        }
    }

    @Test
    void waterThatOnlyEndsAtAMountainsideOrMeetsAStreamStays() {
        Country fall = left((x, z) -> x > 37 && x < 1400 && Math.abs(z + 21) < 36);
        assertFalse(land(new SlopeWater(fall, new Country().cover()), fall.wet, 1400), "Bridalveil Fall: it only starts there");
        Country open = left((x, z) -> x > 37 && x < 420 && Math.abs(z + 21) < 60);
        At all = open.water;
        open.water = (x, z) -> all.at(x, z) || Math.abs(z + 21) < 140 && x > 60 && x < 460;
        assertFalse(land(new SlopeWater(open, new Country().cover()), open.wet, 450), "the shaded middle of water under open sky");
        At end = (x, z) -> x >= 424 && x < 464 && Math.abs(z + 21) < 12;
        for (int kind = 0; kind < 3; kind++) {
            Country left = left(BESIDE);
            At before = left.water;
            left.water = (x, z) -> before.at(x, z) || end.at(x, z);
            if (kind == 0) left.stream = end;
            if (kind == 1) left.seen = end;
            assertEquals(kind == 2, land(new SlopeWater(left, new Country().cover()), left.wet, 450), "a stream, water seen most of the time, or neither: " + kind);
        }
    }

    @Test
    void aPoolThatIsAGoodPartOfTheWaterLeftKeepsIt() {
        for (int wide : new int[] {56, 150}) {
            Country left = left(BESIDE);
            left.metres = (x, z) -> 2000 + 0.06 * (x > 250 && x < 250 + wide && z > -100 && z < 60 ? -20 : z);
            assertEquals(wide == 56, land(new SlopeWater(left, new Country().cover()), left.wet, 450), wide + " blocks");
        }
        Country drowned = left(BESIDE);
        drowned.reservoir = (x, z) -> x > 300 && x < 340;
        assertFalse(land(new SlopeWater(drowned, new Country().cover()), drowned.wet, 450));
    }

    @Test
    void whatIsRefusedToEitherFinderIsKeptByNeither() {
        for (boolean cover : new boolean[] {true, false}) {
            Country wall = new Country(), left = left(BESIDE);
            boolean[] refused = {true};
            At seen = (x, z) -> { if (refused[0]) throw new RefusedDataException("refused"); return false; };
            (cover ? wall : left).seen = seen;
            if (!cover) left.wet = (x, z) -> BESIDE.at(x, z) && !WALL.at(x, z) && !seen.at(x, z);
            SlopeWater first = wall.cover(), both = new SlopeWater(left, first);
            assertThrows(RefusedDataException.class, () -> both.mountainside(300, -21, 1));
            assertEquals(0, both.judged());
            refused[0] = false;
            left.arrivals++;
            wall.arrivals++;
            assertTrue(land(both, (x, z) -> BESIDE.at(x, z) && !WALL.at(x, z), 450));
        }
    }

    @Test
    void aLongBodyHasOneAnswerFromEitherEnd() {
        // Each block is shorter toward the east, so a walk begun there may go on for more cells.
        for (int cells : new int[] {1000, 1600}) {
            Country wall = new Country(), left = new Country();
            wall.scaled = left.scaled = (x, z) -> 1 - 0.12 * Math.clamp(x / (cells * 8.0), 0, 1);
            wall.wet = (x, z) -> x >= 2000 && x < 2900 && z >= 16 && z < 216;
            left.wet = (x, z) -> x >= 0 && x < cells * 8 && z >= -8 && z < 16;
            left.water = (x, z) -> left.wet.at(x, z) || wall.wet.at(x, z);
            for (int x : new int[] {4, cells * 4, cells * 8 - 4}) {
                assertTrue(wall.cover().mountainside(2400, 100, 1));
                assertEquals(cells == 1000, new SlopeWater(left, wall.cover()).mountainside(x, 4, 1), cells + " cells, from " + x);
            }
        }
    }

    @Test
    void waterBesideAShadowAnswersForItself() {
        // Water in the sun, seen, drained or level is none that is judged, as near a shadow as it lies.
        Country left = left(BESIDE);
        At near = (x, z) -> z >= 80 && z < 108 && x > 100 && x < 400;
        At before = left.water;
        left.water = (x, z) -> before.at(x, z) || near.at(x, z);
        SlopeWater both = new SlopeWater(left, new Country().cover());
        assertTrue(both.mountainside(300, -21, 1));
        for (int size = 1; size <= 8; size *= 2) for (int z = 80; z < 108; z++) for (int x = 104; x < 396; x += 3) assertFalse(both.mountainside(x, z, size), "at " + x + ", " + z + " of " + size);
        // One so narrow that no cell has its middle in it.
        Country narrow = left(BESIDE);
        At thin = (x, z) -> Math.floorMod(z, 8) < 3 && z >= 72 && z < 80 && x > 100 && x < 400;
        narrow.water = (x, z) -> before.at(x, z) || thin.at(x, z);
        SlopeWater finder = new SlopeWater(narrow, new Country().cover());
        for (int x = 104; x < 396; x++) assertFalse(finder.mountainside(x, 73, 1));
    }

    @Test
    void aNarrowStreamInACellWhoseMiddleIsInShadowStays() {
        // The shadow ends at z = 68, the middle of its last cells, and a stream in the sun runs at z = 70 and 71.
        Country left = left(BESIDE);
        At stream = (x, z) -> (z == 70 || z == 71) && x > 100 && x < 400, before = left.water;
        left.water = (x, z) -> before.at(x, z) || stream.at(x, z);
        SlopeWater both = new SlopeWater(left, new Country().cover());
        for (int x = 240; x < 396; x++) {
            assertTrue(both.mountainside(x, 68, 1));
            for (int size = 1; size <= 8; size *= 2) for (int z = 70; z <= 71; z++) assertFalse(both.mountainside(x, z, size), "at " + x + ", " + z + " of " + size);
        }
    }

    @Test
    void aFarVoxelInTheSunTakesNoAnswerFromAShadowNearIt() {
        Country left = left(BESIDE);
        left.shaded = (x, z) -> z < 72;
        SlopeWater both = new SlopeWater(left, new Country().cover());
        for (int size : new int[] {16, 32}) {
            assertTrue(both.mountainside(300, 71, size));
            assertFalse(both.mountainside(300, 76, size), "of " + size);
        }
    }

    @Test
    void aShadowGoesNoFartherThanItsOwnPartsAre() {
        for (int dry : new int[] {5, 6}) {
            // Cells 4 m across, the wall so many dry ones off.
            Country wall = new Country(), left = new Country();
            wall.scale = left.scale = 0.5;
            wall.wet = (x, z) -> x < 0 && x > -600 && Math.abs(z) < 300;
            left.wet = (x, z) -> x >= dry * 8 && x < dry * 8 + 32 && Math.abs(z) < 100;
            left.water = (x, z) -> left.wet.at(x, z) || wall.wet.at(x, z);
            assertTrue(wall.cover().mountainside(-300, 0, 1));
            assertEquals(dry == 5, new SlopeWater(left, wall.cover()).mountainside(dry * 8 + 4, 4, 1), dry + " dry cells");
        }
        for (double scale : new double[] {3.5, 4}) {
            // A stream past one dry cell of 28 or 32 m: more than a pixel parts it from the shadow.
            Country wall = new Country(), left = new Country();
            wall.scale = left.scale = scale;
            wall.wet = (x, z) -> x < 0 && x >= -80 && Math.abs(z) < 48;
            left.wet = (x, z) -> x >= 0 && x < 24 && Math.abs(z) < 24;
            left.stream = (x, z) -> x >= 32 && x < 48 && Math.abs(z) < 24;
            left.water = (x, z) -> left.wet.at(x, z) || wall.wet.at(x, z) || left.stream.at(x, z);
            assertTrue(wall.cover().mountainside(-40, 0, 1));
            assertEquals(scale == 4, new SlopeWater(left, wall.cover()).mountainside(12, 4, 1), "cells of " + 8 * scale + " m");
        }
    }

    @Test
    void waterThatStaysBesideTheMountainsideKeepsTheColumnsOfItsCells() {
        for (boolean open : new boolean[] {true, false}) {
            Country wall = new Country(), left = new Country();
            wall.wet = (x, z) -> x >= 3 && x < 300 && Math.abs(z) < 150;
            // Columns at the edge of a cell whose middle is the mountainside's, and under open sky beside it water neither tells.
            left.wet = (x, z) -> x >= 0 && x < 3 && Math.abs(z) < 150;
            left.water = (x, z) -> left.wet.at(x, z) || wall.wet.at(x, z) || open && x >= -40 && x < 0 && Math.abs(z) < 150;
            assertTrue(wall.cover().mountainside(100, 0, 1));
            assertEquals(!open, new SlopeWater(left, wall.cover()).mountainside(1, 4, 1));
        }
    }

    @Test
    void aStreamAcrossAGapOrACornerRunsThroughWaterInShadow() {
        for (boolean drained : new boolean[] {true, false}) for (int gap : new int[] {8, 16, 24}) {
            Country gorge = left((x, z) -> x > 37 && x < 500 && Math.abs(z + 21) < 20);
            At below = (x, z) -> x >= 500 + gap && x < 900 && Math.abs(z + 21) < 20, before = gorge.water;
            gorge.water = (x, z) -> before.at(x, z) || below.at(x, z);
            if (drained) gorge.stream = below; else gorge.seen = below;
            assertFalse(new SlopeWater(gorge, new Country().cover()).mountainside(300, -20, 1), gap + " m, " + drained);
        }
        // A cell wide and aslant, so that its cells meet at their corners only: in shadow as far as x = 480, seen from there on.
        Country aslant = left(BESIDE);
        At run = (x, z) -> x >= 416 && x < 640 && Math.floorDiv(x - 416, 8) == Math.floorDiv(z, 8), before = aslant.water;
        aslant.wet = (x, z) -> !WALL.at(x, z) && (BESIDE.at(x, z) || run.at(x, z) && x < 480);
        aslant.water = (x, z) -> before.at(x, z) || run.at(x, z);
        aslant.seen = (x, z) -> run.at(x, z) && x >= 480;
        SlopeWater both = new SlopeWater(aslant, new Country().cover());
        assertFalse(both.mountainside(300, -21, 1));
        assertFalse(both.mountainside(468, 52, 1));
    }

    @Test
    void aSmallTarnInShadowStays() {
        for (int across : new int[] {24, 32}) {
            Country tarn = new Country();
            tarn.wet = (x, z) -> x >= 200 && x < 200 + across && z >= -40 && z < 0 && !WALL.at(x, z);
            tarn.water = (x, z) -> tarn.wet.at(x, z) || WALL.at(x, z);
            At wet = tarn.wet;
            assertTrue(columns(wet, 300, 8).size() > 10);
            assertTrue(new SlopeWater(tarn, new Country().cover()).mountainside(212, -20, 1), "on the slope");
            tarn.metres = (x, z) -> 1950;
            assertFalse(new SlopeWater(tarn, new Country().cover()).mountainside(212, -20, 1), across * 40 + " square metres of level ground");
        }
    }

    @Test
    void whatDataIsRefusedForIsNotJudgedNorKeptNorAskedForAgainAtOnce() {
        String[] names = {"wet", "sea", "metres", "shaded", "seen", "stream", "reservoir"};
        for (int kind = 0; kind < names.length; kind++) {
            Country country = new Country();
            boolean[] refused = {true};
            AtomicInteger asked = new AtomicInteger();
            At missing = (x, z) -> {
                if (refused[0] && z < -100) { asked.incrementAndGet(); throw new RefusedDataException("refused"); }
                return false;
            };
            Metres heights = country.metres;
            switch (kind) {
                case 0 -> country.wet = (x, z) -> missing.at(x, z) | WALL.at(x, z);
                case 1 -> country.sea = missing;
                case 2 -> country.metres = (x, z) -> { missing.at(x, z); return heights.at(x, z); };
                case 3 -> country.shaded = (x, z) -> !missing.at(x, z);
                case 4 -> country.seen = missing;
                case 5 -> country.stream = missing;
                default -> country.reservoir = missing;
            }
            SlopeWater finder = country.cover();
            AtomicLong now = new AtomicLong(Long.MAX_VALUE - 5);
            finder.clock = now::get;
            for (int[] p : columns(WALL, 300, 7)) assertThrows(MissingTerrainException.class, () -> finder.mountainside(p[0], p[1], 1), names[kind]);
            assertEquals(0, finder.judged(), names[kind]);
            // The whole body waits, so it is not walked for every column.
            assertTrue(asked.get() < 40, names[kind] + " asked for " + asked.get() + " times");
            refused[0] = false;
            now.addAndGet(SlopeWater.RETRY + 1);
            assertTrue(land(finder, WALL, 300), names[kind]);
        }
    }

    @Test
    void dataMissingForAnyOtherReasonIsAskedForEveryTime() {
        Country country = new Country();
        boolean[] missing = {true};
        AtomicInteger asked = new AtomicInteger();
        country.seen = (x, z) -> {
            if (missing[0]) { asked.incrementAndGet(); throw new MissingTerrainException("HTTP 500"); }
            return false;
        };
        SlopeWater finder = country.cover();
        finder.clock = () -> 0;
        for (int k = 1; k <= 3; k++) {
            assertThrows(MissingTerrainException.class, () -> finder.mountainside(0, 0, 1));
            assertEquals(k, asked.get(), "no wait is noted");
        }
        missing[0] = false;
        assertTrue(land(finder, WALL, 300), "at once, with no time gone by");
    }

    @Test
    void aBodyThatCouldNotBeJudgedTellsNothingOfAnotherInTheSameTile() {
        // Two walls 40 m apart, both in the tile east of x = 0. The record is refused west of that, where only one of them reaches.
        At west = (x, z) -> x >= -150 && x < 30 && z >= 0 && z < 220, east = (x, z) -> x >= 70 && x < 250 && z >= 0 && z < 220;
        for (boolean westFirst : new boolean[] {true, false}) {
            Country country = new Country();
            country.wet = (x, z) -> west.at(x, z) || east.at(x, z);
            country.seen = (x, z) -> {
                if (x < 0) throw new RefusedDataException("refused");
                return false;
            };
            SlopeWater finder = country.cover();
            finder.clock = () -> 0;
            if (!westFirst) assertTrue(land(finder, east, 300));
            for (int[] p : columns(west, 300, 7)) assertThrows(RefusedDataException.class, () -> finder.mountainside(p[0], p[1], 1));
            assertTrue(land(finder, east, 300), westFirst ? "asked after the western" : "still");
        }
    }

    @Test
    void aWaitEndsWhenAFileComesAndIsOneForTheWholeBody() {
        Country country = new Country();
        boolean[] refused = {true};
        country.seen = (x, z) -> {
            if (refused[0]) throw new RefusedDataException("refused");
            return false;
        };
        SlopeWater finder = country.cover();
        long[] now = {0};
        finder.clock = () -> now[0];
        assertThrows(RefusedDataException.class, () -> finder.mountainside(0, 0, 1));
        refused[0] = false;
        now[0] = SlopeWater.RETRY / 2;
        for (int[] p : columns(WALL, 300, 7)) assertThrows(RefusedDataException.class, () -> finder.mountainside(p[0], p[1], 1));
        now[0] = SlopeWater.RETRY;
        assertTrue(land(finder, WALL, 300), "no column began the wait anew");
        // Nor does a walk that comes upon a cell another walk left waiting.
        refused[0] = true;
        Country half = new Country();
        half.wet = (x, z) -> {
            if (refused[0] && x < -100) throw new RefusedDataException("refused");
            return WALL.at(x, z);
        };
        SlopeWater third = half.cover();
        third.clock = () -> now[0];
        now[0] = 0;
        assertThrows(RefusedDataException.class, () -> third.mountainside(-60, 0, 1));
        refused[0] = false;
        now[0] = SlopeWater.RETRY / 2;
        for (int[] p : columns((x, z) -> x > -100 && WALL.at(x, z), 300, 7)) assertThrows(RefusedDataException.class, () -> third.mountainside(p[0], p[1], 1));
        now[0] = SlopeWater.RETRY;
        assertTrue(land(third, WALL, 300));
        refused[0] = true;
        SlopeWater other = country.cover();
        other.clock = () -> 0;
        assertThrows(RefusedDataException.class, () -> other.mountainside(0, 0, 1));
        refused[0] = false;
        country.arrivals++;
        assertTrue(land(other, WALL, 300), "a file has come");
    }

    @Test
    void anInterruptedThreadGivesUpAndThoseItWaitedForOrThatWaitedForItDoNot() throws Exception {
        for (boolean leads : new boolean[] {true, false}) {
            Country country = new Country();
            CountDownLatch reached = new CountDownLatch(1), go = new CountDownLatch(1);
            // Shade is asked about only when a body has been followed to its end.
            country.shaded = (x, z) -> {
                reached.countDown();
                try { go.await(); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new MissingTerrainException("Interrupted while waiting for Earth data");
                }
                return true;
            };
            SlopeWater finder = country.cover();
            Object[] got = new Object[2];
            Thread[] threads = new Thread[2];
            for (int t = 0; t < 2; t++) {
                int me = t;
                threads[t] = new Thread(() -> {
                    try { got[me] = finder.mountainside(me * 40, 0, 1); }
                    catch (Throwable thrown) { got[me] = thrown; }
                });
                threads[t].start();
                if (t == 0) assertTrue(reached.await(20, TimeUnit.SECONDS));
            }
            for (int wait = 0; wait < 2000 && threads[1].getState() != Thread.State.WAITING; wait++) Thread.sleep(5);
            int one = leads ? 0 : 1;
            threads[one].interrupt();
            threads[one].join(20_000);
            assertInstanceOf((Class<?>) (leads ? MissingTerrainException.class : LakeLevels.Interrupted.class), got[one]);
            go.countDown();
            threads[1 - one].join(20_000);
            assertEquals(true, got[1 - one], leads ? "it takes over" : "it is not disturbed");
        }
    }

    @Test
    void threadsThatComeInColdShareOneWalkAndOneThatComesLaterStopsAtWhatIsKnown() throws Exception {
        Country country = new Country();
        country.wet = (x, z) -> Math.abs(x) < 500 && Math.abs(z) < 500;
        AtomicInteger heights = new AtomicInteger();
        country.metres = (x, z) -> { heights.incrementAndGet(); return STEEP.at(x, z); };
        int cells = (2 * 500 / SlopeWater.CELL) * (2 * 500 / SlopeWater.CELL), threads = 8;
        SlopeWater finder = country.cover();
        CyclicBarrier together = new CyclicBarrier(threads);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Boolean>> all = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int x = -480 + 130 * t, z = t % 2 == 0 ? -400 : 400;
                all.add(pool.submit(() -> { together.await(); return finder.mountainside(x, z, 1); }));
            }
            for (Future<Boolean> one : all) assertTrue(one.get());
        }
        assertTrue(heights.get() < 3 * cells, "the ground of " + cells + " cells was read " + heights.get() + " times");
        assertTrue(finder.followed.get() < 4L * cells, cells + " cells followed as " + finder.followed.get());
        long before = finder.followed.get();
        for (int x = -480; x < 480; x += 60) assertTrue(finder.mountainside(x, 7, 1));
        assertEquals(before, finder.followed.get());
    }

    @Test
    void aLargeLakeIsNotFollowedToItsEnd() {
        // One level pool says that it stays, whichever cell it is asked of, at a shore that climbs too.
        for (double scale : new double[] {0.5, 1, 2}) {
            Country country = new Country();
            country.scale = scale;
            country.wet = (x, z) -> Math.abs(x * scale) < 500 && Math.abs(z * scale) < 500;
            country.metres = (x, z) -> 2000 + 0.6 * Math.max(0, Math.abs(x * scale) - 440);
            for (int[] at : new int[][] {{0, 0}, {490, 490}, {-490, 0}, {300, -490}}) {
                SlopeWater finder = country.cover();
                assertFalse(finder.mountainside((int) (at[0] / scale), (int) (at[1] / scale), 1));
                assertTrue(finder.followed.get() < 1500, finder.followed.get() + " cells followed at " + scale + " m a block");
            }
        }
    }

    @Test
    void theAnswerIsTheBodysWhereverItLiesAndFromHoweverFarItIsAsked() {
        // Moved about, the cells and tiles cut it another way each time.
        for (int[] by : new int[][] {{0, 0}, {3, 5}, {-1, 7}, {61, -45}, {-100_003, 70_001}}) {
            Country country = new Country();
            country.wet = (x, z) -> WALL.at(x - by[0], z - by[1]);
            country.metres = (x, z) -> STEEP.at(x - by[0], z - by[1]);
            for (int size = 1; size <= 32; size *= 2) for (int[] at : new int[][] {{0, 0}, {100, -60}, {-60, 80}}) {
                int x = Math.floorDiv(at[0] + by[0], size) * size + size / 2, z = Math.floorDiv(at[1] + by[1], size) * size + size / 2;
                assertTrue(country.cover().mountainside(x, z, size), "moved " + by[0] + ", size " + size);
            }
        }
    }

    @Test
    void neitherOrderNorThreadsNorForgettingChangeAnAnswer() throws Exception {
        // Mountainsides, a lake under open sky and a tarn, a hundred blocks apart.
        Country country = new Country();
        country.wet = (x, z) -> Math.floorMod(x, 400) < 300 && Math.floorMod(z, 400) < 300;
        country.metres = (x, z) -> 2000 + (Math.floorDiv(x, 400) % 2 == 0 ? 0.6 : 0.01) * z;
        country.shaded = (x, z) -> Math.floorDiv(z, 400) != 0;
        List<int[]> at = columns(country.wet, 800, 13);
        SlopeWater one = country.cover();
        boolean[] want = new boolean[at.size()];
        int land = 0;
        for (int k = 0; k < want.length; k++) if (want[k] = one.mountainside(at.get(k)[0], at.get(k)[1], 1)) land++;
        assertTrue(land > want.length / 8 && land < want.length * 7 / 8, land + " of " + want.length);
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < want.length; k++) order.add(k);
        for (int round = 0; round < 6; round++) {
            Collections.shuffle(order, new Random(round));
            SlopeWater finder = country.cover();
            boolean[] got = new boolean[want.length];
            try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
                List<Future<?>> parts = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    int from = t;
                    parts.add(pool.submit(() -> {
                        for (int k = from; k < order.size(); k += 8) {
                            if (k % 500 == 3) finder.shed();
                            int[] p = at.get(order.get(k));
                            got[order.get(k)] = finder.mountainside(p[0], p[1], 1);
                        }
                    }));
                }
                for (Future<?> part : parts) part.get();
            }
            for (int k = 0; k < want.length; k++) assertEquals(want[k], got[k], "round " + round + " at " + at.get(k)[0] + ", " + at.get(k)[1]);
        }
    }
}

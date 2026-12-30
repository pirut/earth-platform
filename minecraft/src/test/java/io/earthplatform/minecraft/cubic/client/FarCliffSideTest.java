package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.Map;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A sheer face across a column boundary: the next column's ground can end below a column's lowest
 * section. Its side has to be closed there too, or the sky shows through the face.
 */
class FarCliffSideTest {
    @BeforeAll static void bootstrap() { SurfacePacketFixtures.biomes(); }

    @Test void aSideIsClosedDownToGroundBelowTheColumnsLowestSection() throws Exception {
        check(false, 121, 301, NONE);
    }

    /** Cubes drawn up close in the next column may be air there, and draw nothing on this column's side. */
    @Test void aSideBesideCubesDrawnUpCloseIsClosedTheSame() throws Exception {
        check(true, 121, 301, NONE);
    }

    /**
     * A side below the column lies at the next column's drop, not the column's own. The column's own cubes drawn up
     * close show their side themselves, and only the heights inside them are left to them.
     */
    @Test void aPieceReachingBelowTheColumnsOwnDrawnCubeIsDrawn() throws Exception {
        // Own drop 0, the next column's 3: the piece 125 to 128 lies under the drawn cube 128 to 144.
        check(false, 121, 300, 8);
    }

    @Test void aPieceReachingIntoTheColumnsOwnDrawnCubeStopsThere() throws Exception {
        // Own drop 3, the next column's 0: the pieces reach 112 and above, into the drawn cube 112 to 128.
        check(false, 100, 301, 7);
    }

    private static final int NONE = Integer.MIN_VALUE;

    private static void check(boolean drawnBeside, int lowTop, int highTop, int ownCube) throws Exception {
        int level = 2;
        // North, south, west, east, as FarMesher.Side.
        Direction[] toward = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
        LevelChunkSection[] low = new LevelChunkSection[2], high = new LevelChunkSection[3];
        char[] lowDrops = new char[256], highDrops = new char[256];
        // Ground at lowTop in a column based at 0, and at highTop in one whose lowest section starts at 128.
        fill(level, 0, lowTop, low, lowDrops);
        fill(level, 2, highTop, high, highDrops);
        for (int side = 0; side < 4; side++) {
            FarMesher.Side[] sides = new FarMesher.Side[4];
            sides[side] = new FarMesher.Side(low, 0, lowDrops);
            LongOpenHashSet drawn = new LongOpenHashSet();
            // The next column is 64 blocks wide: 4 cubes each way, over the heights the face spans.
            if (drawnBeside) for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) for (int cy = 7; cy <= 19; cy++) {
                drawn.add(CubeKey.pack(side == 2 ? i - 4 : side == 3 ? i + 4 : i, cy, side == 0 ? j - 4 : side == 1 ? j + 4 : j));
            }
            if (ownCube != NONE) for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) drawn.add(CubeKey.pack(i, ownCube, j));
            // Above this, the column's own rows close its side.
            int under = 128 - highDrops[0] / Far.DROP_UNIT;
            FarMesher.Built built = FarMesher.build(new FarMesher.Job(1, 1, level, 0, 0, 0, 2, high, highDrops, sides, null,
                    drawn, false, new FarLooks(), faces(), null, new float[] {0.5f, 1, 0.8f, 0.8f, 0.6f, 0.6f},
                    new float[] {1, 1, 1, 1, 1, 1}, null, Integer.MAX_VALUE));
            try {
                for (int along = 0; along < 16; along++) {
                    int plane = side == 1 || side == 3 ? 16 : 0;
                    boolean[] covered = new boolean[highTop * 16];
                    int[] quads = built.quads();
                    int at = 0;
                    for (int group : FarMesher.STORED) for (int n = 0; n < built.counts()[group]; n++, at += 4) {
                        int q = quads[at], x = q & 31, z = q >>> 5 & 31, width = (q >>> 13 & 15) + 1;
                        if (Direction.from3DDataValue(q >>> 10 & 7) != toward[side] || (side < 2 ? z : x) != plane) continue;
                        int first = side < 2 ? x : z;
                        if (along < first || along >= first + width) continue;
                        int from = 128 * 16 + quads[at + 1], to = from + (quads[at + 2] & 0xFFFFF);
                        Arrays.fill(covered, Math.max(0, from), Math.min(covered.length, to), true);
                    }
                    for (int y = lowTop * 16; y < (ownCube == NONE ? covered.length : under * 16); y++) {
                        boolean own = ownCube != NONE && y >> 8 == ownCube;
                        assertEquals(!own, covered[y], "side " + toward[side] + " at " + along + (own
                                ? " is drawn inside the column's own cube at y " : " is open at y ") + y / 16.0);
                    }
                    assertFalse(covered[lowTop * 16 - 1], "no side below the next column's ground");
                }
                if (ownCube == NONE) assertEquals(lowTop - 128, built.foot(), "the column's box reaches down to its lowest face");
            } finally {
                built.free();
            }
        }
    }

    /** Stone up to world height {@code top} in every cell of a column whose lowest section is {@code bottom}. */
    private static void fill(int level, int bottom, int top, LevelChunkSection[] sections, char[] drops) {
        int v = 1 << level, rows = Math.ceilDiv(top - bottom * 16 * v, v);
        Arrays.fill(drops, (char) ((rows * v - (top - bottom * 16 * v)) * Far.DROP_UNIT));
        for (int i = 0; i < sections.length; i++) sections[i] = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) for (int y = 0; y < rows; y++) {
            sections[y >> 4].setBlockState(x, y & 15, z, Blocks.STONE.defaultBlockState(), false);
        }
        for (LevelChunkSection section : sections) section.recalcBlockCounts();
    }

    @SuppressWarnings("unchecked")
    private static FarFaces faces() throws Exception {
        FarFaces result = new FarFaces();
        var field = FarFaces.class.getDeclaredField("faces");
        field.setAccessible(true);
        FarFaces.Face[] six = new FarFaces.Face[6];
        Arrays.fill(six, new FarFaces.Face(0, 0, 1, 1, -1, -1));
        ((Map<BlockState, FarFaces.Face[]>) field.get(result)).put(Blocks.STONE.defaultBlockState(), six);
        return result;
    }
}

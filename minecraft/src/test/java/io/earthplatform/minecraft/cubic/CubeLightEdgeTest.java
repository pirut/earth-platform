package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Light in a cube at the edge of the loaded ones. What is not loaded was taken for open air, under open sky to the
 * bottom of the world: daylight came in from the side under water, through rock and into caves, and a bright rim followed
 * the edge of the loaded blocks over the sea floor.
 */
class CubeLightEdgeTest {
    @BeforeAll static void bootstrap() { SurfacePacketFixtures.biomes(); }

    /** Which cubes are there: the edge to the east and the west, a corner, the cube below or above not there yet. */
    private static Map<String, IntPredicate> edges() {
        Map<String, IntPredicate> edges = new LinkedHashMap<>();
        edges.put("none east", c -> c % 3 != 2);
        edges.put("none west", c -> c % 3 != 0);
        edges.put("none east or west", c -> c % 3 == 1);
        edges.put("south-east corner not there", c -> c % 9 != 8);
        edges.put("east cube not there, its column is", c -> c != 14);
        edges.put("lower east cubes not there", c -> c != 14 && c != 5);
        edges.put("cube above not there", c -> c != 22);
        edges.put("cube below not there", c -> c != 4);
        return edges;
    }

    private static byte[] centre(CubeEdgeScene.Ground ground, IntPredicate loaded, int way) {
        return CubeLight.centre(CubeEdgeScene.of(ground, loaded).light(way));
    }

    /** How far off the light is at most, and on how many of the cube's blocks. */
    private static int[] off(byte[] real, byte[] edge) {
        int most = 0, blocks = 0;
        for (int i = 0; i < 4096; i++) {
            int by = Math.max(Math.abs((real[i] >> 4 & 15) - (edge[i] >> 4 & 15)), Math.abs((real[i] & 15) - (edge[i] & 15)));
            if (by > 0) blocks++;
            most = Math.max(most, by);
        }
        return new int[] {most, blocks};
    }

    private static void sameAsLoaded(String name, CubeEdgeScene.Ground ground) {
        StringBuilder wrong = new StringBuilder();
        for (int way = 0; way < 3; way++) {
            byte[] real = centre(ground, c -> true, way);
            for (var edge : edges().entrySet()) {
                int[] off = off(real, centre(ground, edge.getValue(), way));
                if (off[0] > 0) wrong.append("\n  ").append(name).append(", ").append(edge.getKey()).append(", way ").append(way)
                        .append(": ").append(off[1]).append(" blocks wrong, by up to ").append(off[0]);
            }
        }
        assertEquals("", wrong.toString());
    }

    @Test void shallowSea() { sameAsLoaded("sea 4 deep", CubeEdgeScene.sea(4)); }
    @Test void sea() { sameAsLoaded("sea 8 deep", CubeEdgeScene.sea(8)); }
    @Test void deepSea() { sameAsLoaded("sea 30 deep", CubeEdgeScene.sea(30)); }
    @Test void seaUnderACliff() { sameAsLoaded("sea cliff", CubeEdgeScene.seaCliff()); }
    @Test void cave() { sameAsLoaded("cave", CubeEdgeScene.cave()); }
    @Test void hillside() { sameAsLoaded("hillside", CubeEdgeScene.hillside()); }
    /** Ground that ends with its cube and has shade: the cube above it is where its faces look. */
    @Test void canopy() { sameAsLoaded("canopy", CubeEdgeScene.canopy()); }

    /** The ground's faces look into the cube above it. Without that they have the light they will have under leaves and under a deck, low or high. */
    @Test void groundInTheShadeIsNotBlackBeforeTheCubeAboveIsThere() {
        for (var shade : List.of(CubeEdgeScene.canopy(), CubeEdgeScene.deck(), CubeEdgeScene.highDeck())) for (int way = 0; way < 3; way++) {
            CubeLight.Field all = CubeEdgeScene.of(shade, c -> true).light(way);
            byte[] real = new byte[256];
            for (int i = 0; i < 256; i++) real[i] = all.sky[CubeLight.index(16 + (i & 15), 32, 16 + (i >> 4))];
            for (IntPredicate loaded : List.<IntPredicate>of(c -> c != 22, c -> c < 18, c -> c < 18 && c % 3 != 2)) {
                CubeLight.Field edge = CubeEdgeScene.of(shade, loaded).light(way);
                for (int i = 0; i < 256; i++) {
                    int light = edge.sky[CubeLight.index(16 + (i & 15), 32, 16 + (i >> 4))];
                    assertEquals(real[i], light, "way " + way + ", over " + (i & 15) + ", " + (i >> 4));
                }
            }
        }
    }

    /** Rock that goes up past the cube is no shaded ground: no light gets into it, and none through it to a cave under it. */
    @Test void aHillWithoutTheCubeAboveLetsNoLightIn() {
        CubeEdgeScene.Ground hill = (x, y, z) -> y > (x < 4 ? 10 : 30) || x >= 6 && x < 12 && y >= 11 && y < 15 ? CubeEdgeScene.AIR : CubeEdgeScene.STONE;
        sameAsLoaded("hill", hill);
        CubeLight.Field field = CubeEdgeScene.of(hill, c -> c < 18).light(1);
        for (int y = 33; y <= 46; y++) assertEquals(0, field.sky[CubeLight.index(16 + 8, y, 24)]);
        for (int x = 6; x < 12; x++) assertEquals(0, field.sky[CubeLight.index(16 + x, 16 + 14, 24)]);
    }

    /** A closed cave four blocks under the ground, whose roof is the bottom row of its cube: no daylight on the roof before the cave's own cube is there. */
    @Test void theRoofOfAClosedCaveIsDarkBeforeTheCubeUnderItIsThere() {
        CubeEdgeScene.Ground cave = (x, y, z) -> y > 4 || y >= -6 && y < 0 && x >= 3 && x < 13 && z >= 3 && z < 13 ? CubeEdgeScene.AIR : CubeEdgeScene.STONE;
        for (int way = 0; way < 3; way++) for (IntPredicate loaded : List.<IntPredicate>of(c -> true, c -> c != 4, c -> c >= 9)) {
            CubeLight.Field field = CubeEdgeScene.of(cave, loaded).light(way);
            for (int i = 0; i < 256; i++) assertEquals(0, field.sky[CubeLight.index(16 + (i & 15), 15, 16 + (i >> 4))], "way " + way + ", under " + (i & 15) + ", " + (i >> 4));
        }
    }

    /** The water goes on past a lamp that stands in it, and the lamp does not. */
    @Test void waterGoesOnPastALampInIt() {
        BlockState pickles = Blocks.SEA_PICKLE.defaultBlockState().setValue(SeaPickleBlock.PICKLES, 4);
        assertEquals(15, pickles.getLightEmission());
        CubeEdgeScene.Ground sea = CubeEdgeScene.sea(8);
        for (int way = 0; way < 3; way++) {
            CubeLight.Field field = CubeEdgeScene.of((x, y, z) -> y == 5 && x == 15 ? pickles : sea.at(x, y, z), c -> c % 3 != 2).light(way);
            for (int x = 32; x < 48; x++) assertEquals(CubeEdgeScene.WATER, field.states[CubeLight.index(x, 21, 24)]);
            assertEquals(14, field.block[CubeLight.index(32, 21, 24)]);
        }
    }

    @Test void overhang() { sameAsLoaded("overhang", CubeEdgeScene.overhang()); }
}

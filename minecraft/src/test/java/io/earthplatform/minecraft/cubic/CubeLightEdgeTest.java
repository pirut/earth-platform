package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntPredicate;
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
    @Test void overhang() { sameAsLoaded("overhang", CubeEdgeScene.overhang()); }
}

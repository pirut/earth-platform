package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeKey;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Open hillsides under the cave search: no cube whose ground the camera can see may be left out. The ground is a
 * height function, its buried cubes are not loaded (as the server leaves them far from a surface player), and what
 * the camera sees is told by marching rays to the ground's own blocks.
 */
class CubeCavesHillsideTest {
    interface Ground { double at(double x, double z); }

    static long faces(Ground g, int cx, int cy, int cz) {
        // open[d]: face d has some air on it. order of Direction.ordinal: down, up, north(-z), south(+z), west(-x), east(+x)
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        double[] sideMin = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
            double h = Math.floor(g.at((cx << 4) + x, (cz << 4) + z));
            min = Math.min(min, h); max = Math.max(max, h);
            if (z == 0) sideMin[0] = Math.min(sideMin[0], h);
            if (z == 15) sideMin[1] = Math.min(sideMin[1], h);
            if (x == 0) sideMin[2] = Math.min(sideMin[2], h);
            if (x == 15) sideMin[3] = Math.min(sideMin[3], h);
        }
        int y0 = cy << 4, y1 = y0 + 15;
        if (min >= y1) return 0; // all solid (h = top solid block y)
        if (max < y0) return CubeCaves.OPEN;
        boolean[] open = new boolean[6];
        open[0] = min < y0; open[1] = true;
        for (int i = 0; i < 4; i++) open[2 + i] = sideMin[i] < y1;
        long bits = 0;
        for (int a = 0; a < 6; a++) for (int b = 0; b < 6; b++) if (open[a] && open[b]) bits |= 1L << (a * 6 + b);
        return bits;
    }

    static boolean sees(Ground g, double ex, double ey, double ez, double px, double py, double pz) {
        double dx = px - ex, dy = py - ey, dz = pz - ez, len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int n = (int) (len * 4);
        for (int i = 1; i < n - 2; i++) {
            double t = i / (double) n, x = ex + dx * t, y = ey + dy * t, z = ez + dz * t;
            if (y < Math.floor(g.at(Math.floor(x), Math.floor(z))) + 1) return false;
        }
        return true;
    }

    int hidden(String name, Ground g, double ex, double ez) {
        double ey = Math.floor(g.at(ex, ez)) + 1 + 1.62;
        int R = 12;
        int sx = (int) Math.floor(ex) >> 4, sy = (int) Math.floor(ey) >> 4, sz = (int) Math.floor(ez) >> 4;
        Long2LongOpenHashMap vis = new Long2LongOpenHashMap();
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        LongOpenHashSet meshed = new LongOpenHashSet();
        for (int cx = sx - R; cx <= sx + R; cx++) for (int cz = sz - R; cz <= sz + R; cz++) for (int cy = sy - 6; cy <= sy + 6; cy++) {
            long f = faces(g, cx, cy, cz);
            if (f == CubeCaves.OPEN) continue;
            if (f == 0) continue; // buried: not loaded far from player (missing = open), as the server leaves them
            vis.put(CubeKey.pack(cx, cy, cz), f);
            meshed.add(CubeKey.pack(cx, cy, cz));
            minY = Math.min(minY, cy); maxY = Math.max(maxY, cy);
        }
        LongOpenHashSet reached = CubeCaves.reach(ex, ey, ez, vis, sx - R, minY, sz - R, sx + R, maxY, sz + R);
        int culled = 0, wrong = 0; StringBuilder where = new StringBuilder();
        for (long key : meshed) {
            if (reached == null || reached.contains(key)) continue;
            culled++;
            int cx = CubeKey.x(key), cy = CubeKey.y(key), cz = CubeKey.z(key);
            boolean visible = false;
            for (int x = 0; x < 16 && !visible; x += 3) for (int z = 0; z < 16 && !visible; z += 3) {
                double h = Math.floor(g.at((cx << 4) + x, (cz << 4) + z));
                if (h < (cy << 4) || h > (cy << 4) + 15) continue;
                visible = sees(g, ex, ey, ez, (cx << 4) + x + 0.5, h + 1.05, (cz << 4) + z + 0.5);
            }
            if (visible) { wrong++; if (wrong <= 12) where.append(" [").append(cx - sx).append(',').append(cy - sy).append(',').append(cz - sz).append(']'); }
        }
        if (wrong > 0) System.out.println(name + ": meshed " + meshed.size() + " culled " + culled + " of them in sight " + wrong + where);
        return wrong;
    }

    @Test void noGroundInSightIsLeftOutOnOpenHillsides() {
        assertEquals(0, hidden("flat", (x, z) -> 100, 8, 8));
        assertEquals(0, hidden("even slope", (x, z) -> 300 - 0.2 * x, 8, 8));
        assertEquals(0, hidden("dome", (x, z) -> 300 - (x * x + z * z) / 600.0, 8, 8));
        assertEquals(0, hidden("rolling", (x, z) -> 300 + 6 * Math.sin(x / 25.0) + 5 * Math.cos(z / 31.0) - 0.1 * x, 8, 8));
        assertEquals(0, hidden("rolling on a slope", (x, z) -> 300 + 10 * Math.sin(x / 40.0) * Math.cos(z / 37.0) + 0.15 * z, 3, 12));
        assertEquals(0, hidden("rolling on a slope, from a hollow", (x, z) -> 300 + 10 * Math.sin(x / 40.0) * Math.cos(z / 37.0) + 0.15 * z, 40, 70));
    }
}

package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.function.Function;

/** Trim excess V5 fill after ownership and street profiles are final, before publishing a near plan. */
final class CityGradeTrim {
    // A street accepts only another street. Dry ground accepts either. Boundaries only constrain cuts.
    static final byte BOUNDARY = 1, DRY = 2, STREET = 3;
    private static final int REACH = 8, WIDTH = 16 + 2 * REACH, SIZE = WIDTH * WIDTH;
    private static final int[] EDGES = {-1, 1, -WIDTH, WIDTH};

    interface Source { CitySource.Features at(int x0, int z0); }

    static final class Cache {
        private final Source source;
        private final RotatingCache<Long, Input> inputs = new RotatingCache<>(512);

        Cache(Source source) { this.source = source; }
        void shed() { inputs.shed(); }
    }

    /** Only primitive snapshots of complete, unadjusted chunks may enter the cache. */
    static final class Input {
        final int[] height = new int[256], floor = new int[256], water = new int[256];
        final byte[] kind = new byte[256];

        Input(int x0, int z0, CityPlan plan, CityPlan.Terrain terrain) {
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i & 15), z = z0 + (i >> 4);
                CityPlan.Cell cell = plan.cells[i];
                if (cell == null) {
                    int land = terrain.land(x, z), raw = terrain.water(x, z);
                    height[i] = floor[i] = Math.max(land, raw);
                    water[i] = raw > land ? raw : Integer.MIN_VALUE;
                    kind[i] = raw > land ? BOUNDARY : DRY;
                } else {
                    water[i] = cell.retainedWater(terrain, x, z);
                    height[i] = cell.boundaryHeight(water[i]);
                    floor[i] = cell.trimFloor(height[i]);
                    kind[i] = cell.gradeKind();
                }
            }
        }
    }

    static CityGradeTrim solve(CityPlan plan, int x0, int z0, CityPlan.Terrain terrain, CitySource.Features features,
                               Function<CitySource.Building, CityBuilding> resolve) {
        Cache cache = terrain.gradeInputs();
        Input center = input(x0, z0, plan, terrain, cache, features, resolve);
        CityGradeTrim grid = new CityGradeTrim();
        grid.solve(center, (dx, dz) -> input(x0 + dx * 16, z0 + dz * 16, null, terrain, cache, features, resolve));
        return grid;
    }

    private static Input input(int x, int z, CityPlan plan, CityPlan.Terrain terrain, Cache cache,
                               CitySource.Features features, Function<CitySource.Building, CityBuilding> resolve) {
        long key = ((long) (x >> 4) << 32) ^ ((z >> 4) & 0xffffffffL);
        if (cache != null) {
            Input hit = cache.inputs.get(key);
            if (hit != null) return hit;
        }
        // No plan-cache dependency or lock across terrain reads. Synthetic sources supply complete features.
        if (plan == null) {
            if (cache != null) features = cache.source.at(x, z);
            plan = CityPlan.layout(x, z, 1, terrain, features, resolve, -1, null);
        }
        Input made = new Input(x, z, plan, terrain);
        if (cache == null) return made;
        Input raced = cache.inputs.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    interface Neighbors { Input at(int dx, int dz); }

    private final byte[] kind = new byte[SIZE];
    private final int[] floor = new int[SIZE], water = new int[SIZE], active = new int[SIZE];
    private int count;
    private long[] desired = new long[SIZE];
    private int[] actual = new int[SIZE];

    private static int index(int i) { return ((i >> 4) + REACH) * WIDTH + (i & 15) + REACH; }
    int grade(int i) { return actual[index(i)]; }

    private void add(int pos, Input input, int i) {
        kind[pos] = input.kind[i];
        water[pos] = input.water[i];
        floor[pos] = input.floor[i];
        actual[pos] = input.height[i];
        desired[pos] = 8L * actual[pos];
        if (floor[pos] < actual[pos]) active[count++] = pos;
    }

    void solve(Input center, Neighbors neighbors) {
        for (int i = 0; i < 256; i++) add(index(i), center, i);
        // Breadth first, stopping at fixed cells. At distance d we only need 8-d passes.
        Input[] chunks = new Input[9];
        int[] limit = new int[REACH];
        int start = 0;
        for (int d = 0; d < REACH; d++) {
            int end = limit[d] = count;
            for (; start < end; start++) {
                int p = active[start];
                for (int edge : EDGES) {
                    int q = p + edge;
                    if (kind[q] == 0) {
                        int x = q % WIDTH - REACH, z = q / WIDTH - REACH;
                        int dx = x >> 4, dz = z >> 4, slot = 4 + dz * 3 + dx;
                        if (chunks[slot] == null) chunks[slot] = neighbors.at(dx, dz);
                        add(q, chunks[slot], (z & 15) * 16 + (x & 15));
                    }
                    // A water rim can hold the actual grade without blocking the desired slope.
                    floor[p] = Math.max(floor[p], water[q]);
                }
            }
        }
        long[] nextDesired = desired.clone();
        int[] nextActual = actual.clone();
        for (int pass = 0; pass < REACH; pass++) {
            for (int k = 0; k < limit[REACH - 1 - pass]; k++) {
                int p = active[k];
                long slope = desired[p];
                int highest = Integer.MIN_VALUE;
                for (int edge : EDGES) {
                    int q = p + edge;
                    if (kind[q] >= kind[p]) slope = Math.min(slope, desired[q] + (kind[p] == STREET ? 1 : 8));
                    highest = Math.max(highest, actual[q]);
                }
                nextDesired[p] = slope;
                long guard = Math.max(floor[p], (long) highest - 1);
                nextActual[p] = (int) Math.min(actual[p], Math.max(guard, Math.ceilDiv(slope, 8)));
            }
            long[] a = desired; desired = nextDesired; nextDesired = a;
            int[] b = actual; actual = nextActual; nextActual = b;
        }
    }
}

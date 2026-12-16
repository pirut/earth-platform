package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.function.Function;

import static io.earthplatform.minecraft.cubic.earth.CityCurb.*;

/** Trim excess V5 fill after ownership and street profiles are final, before publishing a near plan. */
final class CityGradeTrim {
    // A street accepts only another street. Dry ground accepts either. Boundaries only constrain cuts.
    static final byte BOUNDARY = 1, DRY = 2, STREET = 3;
    static final byte DRIVER = 1, VERGE = 2, PATH = 3;
    static final byte LOWER = 1, LIFT = 2;
    private static final byte REPAIR = 4, TAG = (byte)128;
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
        final byte[] kind = new byte[256], role = new byte[256], moves = new byte[256];
        final byte[] curb = new byte[256];
        final CityPodiumGrade.Sites sites;
        private int[] deck;
        private byte[] decks;

        void addDeck(int i, int y) {
            if (deck == null) {
                deck = new int[256];
                decks = new byte[256];
            }
            deck[i] = decks[i] == 0 ? y : Math.min(deck[i], y);
            decks[i] = (byte)Math.min(2, decks[i] + 1);
        }

        Input(int x0, int z0, CityPlan plan, CityPlan.Terrain terrain) {
            this(x0, z0, plan, terrain, CityWaterfront.EMPTY);
        }

        Input(int x0, int z0, CityPlan plan, CityPlan.Terrain terrain, CityWaterfront map) {
            boolean protectedArea = mayProtect(map, x0, z0);
            sites = plan.hasFloor ? new CityPodiumGrade.Sites() : null;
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
                    cell.summarizeStreet(this, i);
                    if (sites != null) cell.summarizeFloor(sites, i);
                }
                // A protected site might have no surviving owner, even in an empty layout.
                if (water[i] != Integer.MIN_VALUE || decks != null && decks[i] != 0
                        || protectedArea && map.has(x, z, CityGround.PROTECTED))
                    curb[i] = BLOCK_ARM | BLOCK_DIAGONAL;
            }
        }
    }

    static CityGradeTrim solve(CityPlan plan, int x0, int z0, CityPlan.Terrain terrain, CitySource.Features features,
                               Function<CitySource.Building, CityBuilding> resolve) {
        return solve(inputs(plan, x0, z0, terrain, features, resolve));
    }

    static Inputs inputs(CityPlan plan, int x0, int z0, CityPlan.Terrain terrain, CitySource.Features features,
                         Function<CitySource.Building, CityBuilding> resolve) {
        Cache cache = terrain.gradeInputs();
        Input center = input(x0, z0, plan, terrain, cache, features, resolve);
        return new Inputs(center, (dx, dz) -> input(x0 + dx * 16, z0 + dz * 16, null, terrain, cache, features, resolve));
    }

    /** Keep one unadjusted neighborhood alive across both solves, even if the shared cache is shed. */
    static final class Inputs {
        private final Input[] chunks = new Input[9];
        private final Neighbors neighbors;

        Inputs(Input center, Neighbors neighbors) {
            chunks[4] = center;
            this.neighbors = neighbors;
        }

        Input at(int dx, int dz) {
            int slot = 4 + dz * 3 + dx;
            if (chunks[slot] == null) chunks[slot] = neighbors.at(dx, dz);
            return chunks[slot];
        }
    }

    static CityGradeTrim solve(Inputs inputs) {
        CityGradeTrim grid = new CityGradeTrim();
        grid.run(inputs);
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
        Input made = new Input(x, z, plan, terrain, features.waterfront());
        if (cache == null) return made;
        Input raced = cache.inputs.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    interface Neighbors { Input at(int dx, int dz); }

    private final byte[] kind = new byte[SIZE], role = new byte[SIZE], moves = new byte[SIZE];
    private final int[] original = new int[SIZE], floor = new int[SIZE], water = new int[SIZE];
    private final int[] deck = new int[SIZE];
    private final byte[] curb = new byte[SIZE];
    private final int[] localFloor = new int[SIZE];
    private int[] sixth, seventh;
    private final byte[] decks = new byte[SIZE];
    private final boolean[] queued = new boolean[SIZE];
    private final int[] active = new int[SIZE];
    private int count;
    private long[] desired = new long[SIZE];
    private int[] actual = new int[SIZE];

    private static int index(int i) { return ((i >> 4) + REACH) * WIDTH + (i & 15) + REACH; }
    int grade(int i) { return actual[index(i)]; }
    private boolean lowers(int p) { return (moves[p] & LOWER) != 0; }
    private boolean lifts(int p) { return (moves[p] & LIFT) != 0; }

    private void load(int pos, Input input, int i) {
        kind[pos] = input.kind[i];
        role[pos] = input.role[i];
        moves[pos] = input.moves[i];
        water[pos] = input.water[i];
        curb[pos] = input.curb[i];
        localFloor[pos] = floor[pos] = input.floor[i];
        original[pos] = actual[pos] = input.height[i];
        desired[pos] = 8L * original[pos];
        if (!lowers(pos) && floor[pos] < original[pos]) moves[pos] = REPAIR;
        if (input.deck != null) {
            deck[pos] = input.deck[i];
            decks[pos] = input.decks[i];
        }
    }

    private void touch(int q, Inputs inputs) {
        if (kind[q] != 0) return;
        int x = q % WIDTH - REACH, z = q / WIDTH - REACH;
        load(q, inputs.at(x >> 4, z >> 4), (z & 15) * 16 + (x & 15));
    }

    private void enqueue(int p) {
        if (queued[p]) return;
        queued[p] = true;
        active[count++] = p;
    }

    private int[] expand(Inputs inputs) {
        Input center = inputs.at(0, 0);
        for (int i = 0; i < 256; i++) {
            int p = index(i);
            load(p, center, i);
            if (lowers(p) || moves[p] == REPAIR) enqueue(p);
        }
        int[] limit = new int[REACH];
        int start = 0;
        for (int d = 0; d < REACH; d++) {
            int end = limit[d] = count;
            if (d == 0) seedLifts(inputs);
            for (; start < end; start++) expandFrom(active[start], d, inputs);
        }
        return limit;
    }

    // Called with the distance-zero limit already frozen. Every lift needs its
    // neighbours' seventh pass, even when the centre has no dry lowerers.
    private void seedLifts(Inputs inputs) {
        for (int i = 0; i < 256; i++) {
            int p = index(i);
            if (!lifts(p)) continue;
            for (int edge : EDGES) {
                int q = p + edge;
                touch(q, inputs);
                if (lowers(q)) enqueue(q);
            }
        }
    }

    private void expandFrom(int p, int d, Inputs inputs) {
        for (int edge : EDGES) {
            int q = p + edge;
            touch(q, inputs);
            if (lowers(p) ? lowers(q) : moves[q] == REPAIR) enqueue(q);
            floor[p] = Math.max(floor[p], water[q]);
            if (!lowers(p)) continue;
            guardDeck(p, q);
            // The two-step guard can only run at d + 2 <= 8. A movable q
            // will load r at d + 2. Across any other q we need r's static
            // summary only. Touching it must not shorten a later BFS path.
            if (d <= REACH - 2 && role[p] == DRIVER && role[q] == DRIVER && !lowers(q))
                touch(q + edge, inputs);
        }
    }

    private void guardDeck(int p, int q) {
        if (decks[q] == 0 || deck[q] > (long)original[p] + 1) return;
        long bound = decks[q] > 1 ? original[p] : (long)deck[q] - (role[p] == PATH ? 1 : 0);
        floor[p] = (int)Math.max(floor[p], bound);
    }

    void solve(Input center, Neighbors neighbors) {
        run(new Inputs(center, neighbors));
    }

    private void run(Inputs inputs) {
        int[] limit = expand(inputs);
        long[] nextDesired = desired.clone();
        int[] previous = actual.clone(), next = actual.clone();
        // A cell at distance d needs only 8-d passes. The second neighbour is
        // read two passes back, so even a guard on the last pass fits this halo.
        for (int pass = 1; pass <= REACH; pass++) {
            for (int k = 0; k < limit[REACH - pass]; k++) {
                int p = active[k];
                if (moves[p] == REPAIR) {
                    long guard = repair(p, nextDesired, next);
                    // Record a decision only. A tag never changes another cell's inputs.
                    if (pass == 5 && k < limit[2] && role[p] == DRIVER && (curb[p] & ELIGIBLE) != 0
                            && nextDesired[p] == 8L * localFloor[p] + 1 && guard <= localFloor[p]
                            && next[p] == localFloor[p] + 1L && cut(p, previous, inputs)) curb[p] |= TAG;
                    if (pass == REACH && tagged(p)) next[p] = localFloor[p];
                } else if (pass < REACH) lower(p, pass, previous, nextDesired, next);
                else next[p] = actual[p];
            }
            if (pass == REACH) for (int i = 0; i < 256; i++) {
                int p = index(i);
                if (lifts(p) && canLift(p)) next[p] = original[p] + 1;
            }
            long[] a = desired; desired = nextDesired; nextDesired = a;
            int[] b = previous; previous = actual; actual = next; next = b;
        }
        seventh = previous;
        sixth = next;
    }

    private boolean tagged(int p) { return (curb[p] & TAG) != 0; }
    private boolean repairSide(int p, int f) {
        return moves[p] == REPAIR && canStep(curb[p]) && localFloor[p] == f;
    }

    private int at(int p, int[] pass) { return moves[p] == REPAIR ? pass[p] : original[p]; }
    private long upper(int p) { return original[p] + (lifts(p) ? 1L : 0L); }

    // Called only at pass five. Even for a second neighbour the farthest
    // dependency is five edges out, with exactly three ordinary passes.
    private boolean cut(int p, int[] third, Inputs inputs) {
        int f = localFloor[p], drivers = 0;
        for (int edge : EDGES) {
            int q = p + edge;
            if ((curb[q] & BLOCK_ARM) != 0) return false;
            int y = at(q, actual);
            if (role[q] == DRIVER) {
                if (y != f) return false;
                drivers++;
            } else if (y > f && (y != f + 1L || !repairSide(q, f) || !arm(p, q, f, third))) return false;
        }
        if (drivers < 2) return false;
        for (int x = 0; x < 2; x++) for (int z = 2; z < 4; z++) {
            int a = p + EDGES[x], b = p + EDGES[z], d = a + EDGES[z];
            touch(d, inputs);
            if ((curb[d] & BLOCK_DIAGONAL) != 0) return false;
            boolean connected = moves[d] == REPAIR && (moves[a] == REPAIR || moves[b] == REPAIR);
            long bound = connected ? actual[d] : upper(d);
            if (bound <= f) continue;
            // Both higher arms already passed the three-neighbour check above.
            if (bound != f + 1L || !repairSide(d, f) || !repairSide(a, f) || !repairSide(b, f)
                    || actual[a] != bound || actual[b] != bound || !corner(d, a, b, f, third)) return false;
        }
        return true;
    }

    private boolean arm(int p, int q, int f, int[] third) {
        for (int edge : EDGES) {
            int r = q + edge;
            if (r == p) continue;
            int y = at(r, third);
            if ((curb[r] & SAFE) == 0 || y < f || y > f + 1L || role[r] == DRIVER && y != f) return false;
        }
        return true;
    }

    private boolean corner(int d, int a, int b, int f, int[] third) {
        boolean bare = false, highStreet = false;
        for (int edge : EDGES) {
            int r = d + edge;
            if (r == a || r == b) continue;
            int y = at(r, third);
            if (y < f || y > f + 2L) return false;
            if ((curb[r] & BARE) != 0) {
                if (bare) return false;
                bare = true;
            } else {
                if ((curb[r] & SAFE) == 0 || role[r] == DRIVER && y != f) return false;
                if (y == f + 2L) {
                    if (highStreet || moves[r] != REPAIR || (curb[r] & SIDE) == 0 || localFloor[r] != f)
                        return false;
                    highStreet = true;
                }
            }
        }
        return true;
    }

    // A connected diagonal has B6 in the rotated scratch buffer. Across two
    // static arms even a separately queued diagonal must use its original bound.
    private long landingBound(int p, int x, int z, Inputs inputs) {
        int a = p + EDGES[x], b = p + EDGES[z], d = a + EDGES[z];
        touch(d, inputs);
        return moves[d] == REPAIR && (moves[a] == REPAIR || moves[b] == REPAIR) ? sixth[d] : upper(d);
    }

    byte halfStep(int i, Inputs inputs) {
        int p = index(i), f = localFloor[p], v = actual[p];
        if (!repairSide(p, f) || v != seventh[p] || v <= f) return 0;
        // A diagonal tag through two repair arms already proved this corner,
        // including the two outward banks. It takes priority over the slab rule.
        if (v == f + 1L) for (int x = 0; x < 2; x++) for (int z = 2; z < 4; z++) {
            int a = p + EDGES[x], b = p + EDGES[z], d = a + EDGES[z];
            if (repairSide(a, f) && repairSide(b, f) && tagged(d) && localFloor[d] == f)
                return outside(p, x ^ 1, z ^ 1, v, inputs);
        }

        int lows = 0, drivers = 0, required = -1;
        for (int d = 0; d < 4; d++) {
            int q = p + EDGES[d];
            if ((curb[q] & SAFE) == 0) return 0;
            int y = tagged(q) ? localFloor[q] : at(q, seventh);
            if (y == v - 1L) lows |= 1 << d;
            else if (y != v || role[q] == DRIVER) return 0;
            if (role[q] == DRIVER) drivers |= 1 << d;
            if (tagged(q) && localFloor[q] == f && v == f + 1L) required = d ^ 1;
        }
        if (lows == 0) return 0;
        if (required >= 0) {
            int cross = required < 2 ? 2 : 0;
            if (landingBound(p, required, cross, inputs) > v || landingBound(p, required, cross + 1, inputs) > v)
                return (byte)(1 << required);
            return SLAB;
        }
        int common = 15;
        for (int x = 0; x < 2; x++) for (int z = 2; z < 4; z++)
            if (landingBound(p, x, z, inputs) > v) common &= (1 << x) | (1 << z);
        return landing(common, lows, drivers);
    }

    private byte outside(int p, int x, int z, int v, Inputs inputs) {
        int a = p + EDGES[x], b = p + EDGES[z];
        int ax = at(a, seventh), bz = at(b, seventh);
        if (ax > v || bz > v)
            return (byte)(1 << (ax > v && (bz <= v || (curb[a] & BARE) != 0) ? x : z));
        if (landingBound(p, x, z, inputs) > v) return (byte)(1 << (ax >= bz ? x : z));
        return SLAB;
    }

    // Each group sees only the other group's original grade. This preserves
    // every reclaimed-ground pass, even when the two slopes meet on a seam.
    private long repair(int p, long[] nextDesired, int[] next) {
        long slope = desired[p], guard = floor[p];
        for (int edge : EDGES) {
            int q = p + edge;
            boolean repair = moves[q] == REPAIR;
            long source = repair ? desired[q] : 8L * original[q];
            if (kind[q] >= kind[p]) slope = Math.min(slope, source + (kind[p] == STREET ? 1 : 8));
            guard = Math.max(guard, (long)(repair ? actual[q] : original[q]) - 1);
        }
        nextDesired[p] = slope;
        next[p] = (int)Math.min(actual[p], Math.max(guard, Math.ceilDiv(slope, 8)));
        return guard;
    }

    private void lower(int p, int pass, int[] previous, long[] nextDesired, int[] next) {
        long slope = desired[p], guard = floor[p];
        boolean driver = role[p] == DRIVER;
        for (int edge : EDGES) {
            int q = p + edge;
            long source = lowers(q) ? desired[q] : 8L * original[q];
            if (kind[q] == STREET && (!driver || role[q] == DRIVER)
                    && (original[q] <= (long)original[p] - 2 || source < 8L * original[q]))
                slope = Math.min(slope, source + 5);
            long height = lowers(q) ? actual[q] : original[q];
            guard = Math.max(guard, role[p] == VERGE && role[q] == DRIVER ? height : height - 1);
            if (driver && pass >= 2 && role[q] == DRIVER)
                guard = Math.max(guard, runFloor(p, q, q + edge, previous));
        }
        // Even a held cell passes on the desired slope. Drivers wait for the
        // two-step guard before cutting the low end of a one-step incline.
        nextDesired[p] = slope;
        next[p] = driver && pass == 1 ? actual[p]
                : (int)Math.min(actual[p], Math.max(guard, Math.ceilDiv(slope, 8)));
    }

    private long runFloor(int p, int q, int r, int[] previous) {
        if (role[r] != DRIVER || original[r] != (long)original[p] + 1
                || original[q] != original[p] && original[q] != original[r]) return Integer.MIN_VALUE;
        return (long)(lowers(q) && lowers(r) ? previous[r] : original[r]) - 1;
    }

    private boolean canLift(int p) {
        int h = original[p];
        if (actual[p] != h || h == Integer.MAX_VALUE) return false;
        boolean high = false;
        for (int edge : EDGES) {
            int q = p + edge;
            if (water[q] != Integer.MIN_VALUE || moves[q] == REPAIR || actual[q] < h
                    || decks[q] != 0 && deck[q] <= (long)h + 2) return false;
            high |= kind[q] == STREET && actual[q] >= (long)h + 2;
        }
        return high;
    }
}

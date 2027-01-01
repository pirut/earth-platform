package io.earthplatform.minecraft.cubic.gen;

import io.earthplatform.minecraft.cubic.CubeWorld;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DripstoneThickness;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;

/**
 * Everything under the ground of a {@link SurfaceGenerator} world: rock layers, caves, lava,
 * ore and rock veins, cave plants and cave biomes, plus the natural structures in
 * {@link Structures}.
 *
 * <p>Vanilla lays these out by absolute height under a world whose plains sit near Y 64. Here
 * the ground can stand anywhere from the deep seabed to Everest, so the layers hang from a
 * <em>floor</em> instead: the lowest ground around a column, smoothed over a few hundred blocks.
 * A block's vanilla-equivalent height is {@code y - floor + 64}, so deepslate starts 64 blocks
 * under a valley or seabed, diamonds lie about 120 under it, and a mountain is solid
 * rock above its valleys with iron, coal and emeralds as vanilla's mountains have. Below the
 * depth where vanilla's world ends, the bottom layers carry on down to bedrock at the true
 * bottom of the world. Cave lava uses the floor capped at the world's sea level instead: above sea level its ceiling stays flat at sea level minus 118 blocks; below sea level,
 * including deep seabeds and basins, lava stays strictly more than 118 blocks under the local floor.
 */
final class Underground {
    static final BlockState AIR = Blocks.AIR.defaultBlockState(), STONE = Blocks.STONE.defaultBlockState(),
            DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState(), LAVA = Blocks.LAVA.defaultBlockState(),
            BEDROCK = Blocks.BEDROCK.defaultBlockState(), GRAVEL = Blocks.GRAVEL.defaultBlockState();

    /** Vanilla heights for deepslate mixing and cave lava; lava uses a sea-level-capped floor. */
    static final int DEEPSLATE_TOP = 8, LAVA_TOP = -54;
    /** Ore and rock odds below vanilla's bottom stay as they are at its bottom, and above its mountains as at their tops. */
    private static final int ORE_FLOOR = -60, ORE_CEILING = 320;

    private final SurfaceGenerator terrain;
    private final long seed;
    private final ImprovedNoise tunnelA, tunnelB, cavern, lavaNoise, noodleA, noodleB, noodleRegion, entrance, lush, dripstone, deepDark, veinToggle, veinA, veinB;
    private final Holder<Biome> lushCaves, dripstoneCaves, deepDarkCaves;
    private final ConcurrentHashMap<Long, Integer> floorNodes = new ConcurrentHashMap<>();
    /** The same made from ground that lacks data. */
    private final Lacking<Integer> lackingNodes = new Lacking<>(65536);
    final Structures structures;
    /** Ores other mods add to biomes, placed after vanilla's own veins. */
    private final ModOres modOres;
    /** Vanilla's caves, or null for the caves worlds made before build 70 carry on with. */
    @Nullable private volatile VanillaCaves vanillaCaves;
    /** Vanilla cave fields of recent cubes (about 3 KB each), by cube: structures test blocks of the cubes around theirs, which then reuse them. */
    private volatile ConcurrentHashMap<Long, double[]> caveFields = new ConcurrentHashMap<>(), olderCaveFields = new ConcurrentHashMap<>();
    /** Fields kept per generation of the cache: when one fills, the older one is dropped, so the fields in use stay. */
    private static final int CAVE_FIELDS = 1024;
    /** Fields made from ground that lacks data. */
    private final Lacking<double[]> lackingFields = new Lacking<>(CAVE_FIELDS);

    /**
     * The first four noises come from the world's shared random in the order caves always drew
     * them, so tunnels and caverns stay where they were; the rest come from their own random.
     */
    Underground(SurfaceGenerator terrain, long seed, Registry<Biome> biomes, RandomSource shared) {
        this.terrain = terrain;
        this.seed = seed;
        tunnelA = new ImprovedNoise(shared); tunnelB = new ImprovedNoise(shared); cavern = new ImprovedNoise(shared);
        lavaNoise = new ImprovedNoise(shared);
        RandomSource own = new LegacyRandomSource(seed ^ 0x554E44455247524FL);
        noodleA = new ImprovedNoise(own); noodleB = new ImprovedNoise(own); noodleRegion = new ImprovedNoise(own);
        entrance = new ImprovedNoise(own); lush = new ImprovedNoise(own); dripstone = new ImprovedNoise(own);
        deepDark = new ImprovedNoise(own);
        veinToggle = new ImprovedNoise(own); veinA = new ImprovedNoise(own); veinB = new ImprovedNoise(own);
        lushCaves = biomes.getHolderOrThrow(Biomes.LUSH_CAVES);
        dripstoneCaves = biomes.getHolderOrThrow(Biomes.DRIPSTONE_CAVES);
        deepDarkCaves = biomes.getHolderOrThrow(Biomes.DEEP_DARK);
        structures = new Structures(this, seed);
        modOres = new ModOres(terrain, this, seed, biomes);
        vanillaCaves = new VanillaCaves(seed);
    }

    /** Switches between vanilla's caves (new worlds) and the caves of worlds made before them; set before any cube is made. */
    void vanillaCaves(boolean on) {
        vanillaCaves = on ? new VanillaCaves(seed) : null;
        caveFields = new ConcurrentHashMap<>(); olderCaveFields = new ConcurrentHashMap<>();
        lackingFields.clear();
    }
    boolean vanillaCaves() { return vanillaCaves != null; }

    /** Supplies live registries and dimension type to modded ore features once a server level attaches. */
    void attach(net.minecraft.core.RegistryAccess registries, net.minecraft.world.level.dimension.DimensionType dimensionType) {
        modOres.attach(registries, dimensionType);
    }

    /** For tests: direct access to modded ore placement. */
    ModOres modOres() { return modOres; }

    /** {@link SurfaceGenerator#lackMark} and {@link SurfaceGenerator#lackedSince} of the ground all this is worked out from. */
    long lackMark() { return terrain.lackMark(); }
    @Nullable java.util.function.BooleanSupplier lackedSince(long mark) { return terrain.lackedSince(mark); }

    // Floor ---------------------------------------------------------------------------------------

    private static final int NODE = 128, REACH = 128, STEP = 64;

    /** The smoothed lowest ground around a column, from which the layers hang. Never above the column's own ground. */
    int floor(int x, int z, int ground) {
        int nx = Math.floorDiv(x, NODE), nz = Math.floorDiv(z, NODE);
        double tx = (x - nx * NODE) / (double) NODE, tz = (z - nz * NODE) / (double) NODE;
        double f = Mth.lerp2(tx, tz, node(nx, nz), node(nx + 1, nz), node(nx, nz + 1), node(nx + 1, nz + 1));
        return Math.min(ground, Mth.floor(f));
    }
    int floor(int x, int z) { return floor(x, z, terrain.surfaceY(x, z)); }

    private int node(int nx, int nz) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix(((long) nx << 32) | (nz & 0xFFFFFFFFL));
        Integer cached = floorNodes.get(key);
        if (cached == null) cached = lackingNodes.get(key);
        if (cached != null) return cached;
        long mark = terrain.lackMark();
        int x = nx * NODE, z = nz * NODE, low = Integer.MAX_VALUE;
        for (int dz = -REACH; dz <= REACH; dz += STEP) for (int dx = -REACH; dx <= REACH; dx += STEP) low = Math.min(low, terrain.surfaceY(x + dx, z + dz));
        var passing = terrain.lackedSince(mark);
        if (passing != null) {
            lackingNodes.put(key, low, passing);
            return low;
        }
        if (floorNodes.size() > 65536) floorNodes.clear();
        floorNodes.putIfAbsent(key, low);
        return low;
    }

    /** Vanilla's height for a block {@code y} over a column floor. */
    static int vanillaY(int y, int floor) { return y - floor + 64; }

    // Rock and caves -----------------------------------------------------------------------------

    /** Stone, deepslate or bedrock for solid rock at a height, before veins. */
    BlockState rock(int x, int y, int z, int floor) {
        return rock(x, y, z, floor, true);
    }

    /** As {@link #rock(int, int, int, int)}, skipping {@link #largeVein} when the cube was proved vein-free. */
    BlockState rock(int x, int y, int z, int floor, boolean checkLargeVein) {
        if (y <= CubeWorld.MIN_Y + 4 && y - CubeWorld.MIN_Y < 1 + Math.floorMod(mix(x, y, z), 5)) return BEDROCK;
        int vy = vanillaY(y, floor);
        if (checkLargeVein) {
            BlockState vein = largeVein(x, y, z, vy);
            if (vein != null) return vein;
        }
        if (vy < 0) return DEEPSLATE;
        if (vy >= DEEPSLATE_TOP) return STONE;
        // Vanilla's blend: the chance of deepslate falls from all to none over eight blocks.
        return Math.floorMod(mix(x, y, z) >>> 7, DEEPSLATE_TOP) >= vy ? DEEPSLATE : STONE;
    }

    /**
     * Provably sound cube-level pre-check for {@link #largeVein}: checks the cube's vanilla-Y range first,
     * then bounds {@link #veinToggle} across the 8 cube corners (margin 0.25 > worst-case trilinear overshoot
     * of a 1/96-scale Perlin octave across 15 blocks), skipping ~80–85% of cubes with zero false negatives.
     */
    boolean mayHaveLargeVein(int x0, int y0, int z0, int minFloor, int maxFloor) {
        int minVy = vanillaY(y0, maxFloor), maxVy = vanillaY(y0 + 15, minFloor);
        boolean maybeCopper = maxVy >= 0 && minVy <= 50;
        boolean maybeIron = maxVy >= -60 && minVy <= -8;
        if (!maybeCopper && !maybeIron) return false;
        double minT = Double.POSITIVE_INFINITY, maxT = Double.NEGATIVE_INFINITY;
        for (int iy = 0; iy < 2; iy++) {
            double ny = (y0 + iy * 15) / 96.0;
            for (int iz = 0; iz < 2; iz++) {
                double nz = (z0 + iz * 15) / 96.0;
                for (int ix = 0; ix < 2; ix++) {
                    double t = veinToggle.noise((x0 + ix * 15) / 96.0, ny, nz);
                    if (t < minT) minT = t;
                    if (t > maxT) maxT = t;
                }
            }
        }
        return (maybeCopper && maxT >= 0.15) || (maybeIron && minT <= -0.15);
    }

    private static final BlockState GRANITE = Blocks.GRANITE.defaultBlockState(), TUFF = Blocks.TUFF.defaultBlockState(),
            COPPER_ORE = Blocks.COPPER_ORE.defaultBlockState(), DEEP_IRON_ORE = Blocks.DEEPSLATE_IRON_ORE.defaultBlockState(),
            RAW_COPPER = Blocks.RAW_COPPER_BLOCK.defaultBlockState(), RAW_IRON = Blocks.RAW_IRON_BLOCK.defaultBlockState();

    /**
     * Vanilla's large ore veins: long winding bands of granite with copper (vanilla Y 0 to 50) or
     * tuff with iron (-60 to -8), with the odd raw metal block. Same thresholds as vanilla's
     * veinifier, fading out over 20 blocks at either end of the range.
     */
    @Nullable private BlockState largeVein(int x, int y, int z, int vy) {
        if (vy < -60 || vy > 50 || vy > -8 && vy < 0) return null;
        long r = mix(x, y ^ 0x5645494EL, z);
        if ((r >>> 11 & 0xFFFF) > 0.7 * 65536) return null;
        boolean copper = vy >= 0;
        double toggle = veinToggle.noise(x / 96.0, y / 96.0, z / 96.0);
        if (copper != toggle > 0) return null;
        int edge = copper ? Math.min(vy, 50 - vy) : Math.min(vy + 60, -8 - vy);
        double strength = Math.abs(toggle) + Mth.clampedMap(edge, 0, 20, -0.2, 0);
        if (strength < 0.4) return null;
        if (Math.max(Math.abs(veinA.noise(x / 26.0, y / 26.0, z / 26.0)), Math.abs(veinB.noise(x / 26.0, y / 26.0, z / 26.0))) >= 0.08) return null;
        if ((r >>> 27 & 0xFFFF) < Mth.clampedMap(Math.abs(toggle), 0.4, 0.6, 0.1, 0.3) * 65536)
            return (r >>> 43 & 0xFF) < 5 ? (copper ? RAW_COPPER : RAW_IRON) : copper ? COPPER_ORE : DEEP_IRON_ORE;
        return copper ? GRANITE : TUFF;
    }

    /**
     * Blocks under the lava floor (the floor capped at sea level) where vanilla's lava lies: vanilla's lava top,
     * Y {@value #LAVA_TOP}, is this far under its sea level and valley floors. A world may pin another depth (#345).
     */
    static final int LAVA_DEPTH = 64 - LAVA_TOP;
    /** The shallowest and deepest cave lava a world may ask for, in blocks under its lava floor. */
    static final int LEAST_LAVA_DEPTH = 16, MOST_LAVA_DEPTH = 4096;

    /** A cave lava depth within the range a world may pin. */
    static int lavaDepth(int depth) { return Math.clamp(depth, LEAST_LAVA_DEPTH, MOST_LAVA_DEPTH); }

    /** Air, or lava strictly below 118 blocks under the floor capped at the world's sea level. */
    static BlockState cavity(int y, int floor, int sea) { return cavity(y, floor, sea, LAVA_DEPTH); }

    /** Air, or lava strictly below {@code depth} blocks under the floor capped at the world's sea level. */
    static BlockState cavity(int y, int floor, int sea, int depth) {
        return y < Math.min(floor, sea) - depth ? LAVA : AIR;
    }

    /** Blocks a cave block lies above the top of its lava: 0 at the highest lava block, negative in the lava. */
    int aboveLava(int y, int floor) { return y - (Math.min(floor, terrain.seaLevel()) - terrain.caveLavaDepth() - 1); }

    /** The cave noise at a grid node: tunnels, noodles and caverns. Nodes sit every 4 blocks. */
    private double caveNode(int x, int y, int z) {
        double a = tunnelA.noise(x / 56.0, y / 34.0, z / 56.0), b = tunnelB.noise(x / 56.0, y / 34.0, z / 56.0);
        double tunnel = (0.018 - (a * a + b * b)) * 12;
        double big = cavern.noise(x / 110.0, y / 60.0, z / 110.0) - 0.42;
        double value = Math.max(tunnel, big);
        // Thin winding noodle caves, in some regions only.
        if (noodleRegion.noise(x / 300.0, y / 200.0, z / 300.0) > 0.05) {
            double c = noodleA.noise(x / 22.0, y / 18.0, z / 22.0), d = noodleB.noise(x / 22.0, y / 18.0, z / 22.0);
            value = Math.max(value, (0.0035 - (c * c + d * d)) * 40);
        }
        return value;
    }

    /** 22/20/22-bit mixed cube key for {@link #caveFields}, collision-free across the entire Earth span. */
    static long caveFieldKey(int cx, int cy, int cz) {
        return it.unimi.dsi.fastutil.HashCommon.mix(io.earthplatform.minecraft.cubic.CubeKey.pack(cx, cy, cz));
    }

    /** Cave noise over one cube: vanilla's cells, or the older caves' 4-block grid of 5³ nodes. */
    double[] caveField(int x0, int y0, int z0) {
        VanillaCaves caves = vanillaCaves;
        if (caves != null) {
            long key = caveFieldKey(x0 >> 4, y0 >> 4, z0 >> 4);
            ConcurrentHashMap<Long, double[]> fields = caveFields;
            double[] cached = fields.get(key);
            if (cached != null) return cached;
            double[] made = olderCaveFields.get(key);
            if (made == null) {
                made = lackingFields.get(key);
                if (made != null) return made;
                long mark = terrain.lackMark();
                made = vanillaField(caves, x0, y0, z0);
                var passing = terrain.lackedSince(mark);
                if (passing != null) {
                    lackingFields.put(key, made, passing);
                    return made;
                }
            }
            if (fields.size() >= CAVE_FIELDS) {
                synchronized (this) {
                    if (caveFields == fields) { olderCaveFields = fields; caveFields = new ConcurrentHashMap<>(); }
                }
            }
            caveFields.putIfAbsent(key, made);
            return made;
        }
        double[] field = new double[5 * 5 * 5];
        for (int iy = 0; iy < 5; iy++) for (int iz = 0; iz < 5; iz++) for (int ix = 0; ix < 5; ix++)
            field[(iy * 5 + iz) * 5 + ix] = caveNode(x0 + ix * 4, y0 + iy * 4, z0 + iz * 4);
        return field;
    }

    /** Horizontal radius, in blocks, over which rock cover counts nearby cliff faces for vanilla cave density. */
    private static final int COVER_REACH = 16;
    /** Maximum horizontal radius, in blocks, over which a column's cave roof protects against cliff-face holes. */
    static final int CLIFF_SHELL = 5;
    private static final int[] COVER_DX, COVER_DZ, COVER_DIST;
    static {
        List<int[]> offsets = new ArrayList<>();
        for (int dz = -4; dz <= 4; dz++) for (int dx = -4; dx <= 4; dx++) {
            if (dx == 0 && dz == 0) continue;
            int dist = (int) Math.round(Math.hypot(dx * 4.0, dz * 4.0));
            if (dist <= COVER_REACH) offsets.add(new int[]{dx, dz, dist});
        }
        offsets.sort(java.util.Comparator.comparingInt(o -> o[2]));
        COVER_DX = new int[offsets.size()];
        COVER_DZ = new int[offsets.size()];
        COVER_DIST = new int[offsets.size()];
        for (int i = 0; i < offsets.size(); i++) {
            COVER_DX[i] = offsets.get(i)[0];
            COVER_DZ[i] = offsets.get(i)[1];
            COVER_DIST[i] = offsets.get(i)[2];
        }
    }

    private double[] vanillaField(VanillaCaves caves, int x0, int y0, int z0) {
        double[] field = new double[VanillaCaves.NODES * VanillaCaves.VALUES];
        int[] grounds = new int[VanillaCaves.NX * VanillaCaves.NZ];
        int[] floors = new int[VanillaCaves.NX * VanillaCaves.NZ];
        int minG = Integer.MAX_VALUE, maxG = Integer.MIN_VALUE;
        for (int iz = 0; iz < VanillaCaves.NZ; iz++) for (int ix = 0; ix < VanillaCaves.NX; ix++) {
            int x = x0 + ix * 4, z = z0 + iz * 4, g = terrain.surfaceY(x, z);
            int ci = iz * VanillaCaves.NX + ix;
            grounds[ci] = g;
            floors[ci] = floor(x, z, g);
            if (g < minG) minG = g;
            if (g > maxG) maxG = g;
        }
        int[] grid = null;
        if (maxG >= y0) {
            int[] probes = {
                    terrain.surfaceY(x0 - 16, z0 + 8), terrain.surfaceY(x0 + 32, z0 + 8),
                    terrain.surfaceY(x0 + 8, z0 - 16), terrain.surfaceY(x0 + 8, z0 + 32),
                    terrain.surfaceY(x0 - 12, z0 - 12), terrain.surfaceY(x0 + 28, z0 - 12),
                    terrain.surfaceY(x0 - 12, z0 + 28), terrain.surfaceY(x0 + 28, z0 + 28)
            };
            for (int p : probes) {
                if (p < minG) minG = p;
                if (p > maxG) maxG = p;
            }
            if (maxG - minG > 12 && y0 + 16 > minG - COVER_REACH) {
                grid = new int[13 * 13];
                for (int gz = 0; gz < 13; gz++) for (int gx = 0; gx < 13; gx++) {
                    if (gx >= 4 && gx < 9 && gz >= 4 && gz < 9) {
                        grid[gz * 13 + gx] = grounds[(gz - 4) * VanillaCaves.NX + (gx - 4)];
                    } else {
                        grid[gz * 13 + gx] = terrain.surfaceY(x0 + (gx - 4) * 4, z0 + (gz - 4) * 4);
                    }
                }
            }
        }
        for (int iz = 0; iz < VanillaCaves.NZ; iz++) for (int ix = 0; ix < VanillaCaves.NX; ix++) {
            int x = x0 + ix * 4, z = z0 + iz * 4;
            int ci = iz * VanillaCaves.NX + ix, ground = grounds[ci], floor = floors[ci];
            for (int iy = 0; iy < VanillaCaves.NY; iy++) {
                int y = y0 + iy * 8;
                int cover = ground - y;
                if (grid != null && cover > 0) {
                    int cx = ix + 4, cz = iz + 4;
                    for (int k = 0; k < COVER_DIST.length; k++) {
                        int d = COVER_DIST[k];
                        if (d >= cover) break;
                        int h = grid[(cz + COVER_DZ[k]) * 13 + cx + COVER_DX[k]];
                        int c = h < y ? d : d + (h - y);
                        if (c < cover) cover = c;
                    }
                }
                caves.corner(field, ((iy * VanillaCaves.NZ + iz) * VanillaCaves.NX + ix) * VanillaCaves.VALUES, x, vanillaY(y, floor), z, cover);
            }
        }
        return field;
    }

    static boolean cave(double[] f, int lx, int ly, int lz) {
        if (f.length == VanillaCaves.NODES * VanillaCaves.VALUES) return VanillaCaves.carved(f, lx, ly, lz);
        int ix = lx >> 2, iy = ly >> 2, iz = lz >> 2;
        double tx = (lx & 3) / 4.0, ty = (ly & 3) / 4.0, tz = (lz & 3) / 4.0;
        double c000 = f[(iy * 5 + iz) * 5 + ix], c100 = f[(iy * 5 + iz) * 5 + ix + 1];
        double c010 = f[((iy + 1) * 5 + iz) * 5 + ix], c110 = f[((iy + 1) * 5 + iz) * 5 + ix + 1];
        double c001 = f[(iy * 5 + iz + 1) * 5 + ix], c101 = f[(iy * 5 + iz + 1) * 5 + ix + 1];
        double c011 = f[((iy + 1) * 5 + iz + 1) * 5 + ix], c111 = f[((iy + 1) * 5 + iz + 1) * 5 + ix + 1];
        return Mth.lerp3(tx, ty, tz, c000, c100, c010, c110, c001, c101, c011, c111) > 0;
    }

    /** The same test at one block, exactly as a cube's field gives it. */
    private boolean cave(int x, int y, int z) {
        if (vanillaCaves != null) return cave(caveField(x & ~15, y & ~15, z & ~15), x & 15, y & 15, z & 15);
        int gx = x & ~3, gy = y & ~3, gz = z & ~3;
        double tx = (x - gx) / 4.0, ty = (y - gy) / 4.0, tz = (z - gz) / 4.0;
        return Mth.lerp3(tx, ty, tz, caveNode(gx, gy, gz), caveNode(gx + 4, gy, gz), caveNode(gx, gy + 4, gz), caveNode(gx + 4, gy + 4, gz),
                caveNode(gx, gy, gz + 4), caveNode(gx + 4, gy, gz + 4), caveNode(gx, gy + 4, gz + 4), caveNode(gx + 4, gy + 4, gz + 4)) > 0;
    }

    /**
     * How deep under its ground a column's caves may reach up to. Caves stay well under seabeds
     * and shores so water stays put, and a few blocks under other ground, except for cave mouths
     * opening on steep rocky slopes.
     */
    int caveRoof(int x, int z, int ground, int water, int slope) {
        if (ground <= terrain.shoreLevel() + 2 || water != SurfaceGenerator.DRY) return 15;
        if (slope >= 8 && entrance.noise(x / 90.0, 0, z / 90.0) > 0.25) return 0;
        return 6;
    }

    /**
     * Highest y at which caves may open in column {@code (x, z)}, keeping at least {@code roof}
     * blocks of vertical cover and up to {@link #CLIFF_SHELL} + 1 blocks of horizontal cover from
     * sheer cliff faces and narrow ridges. Equals {@code ground - roof} on terrain gentler than 45°.
     */
    int caveCeiling(int x, int z, int ground, int roof) {
        if (roof <= 0) return ground;
        int reach = Math.min(roof - 1, CLIFF_SHELL);
        int cap = ground;
        for (int dz = -reach; dz <= reach; dz++) {
            int span = reach - Math.abs(dz);
            for (int dx = -span; dx <= span; dx++) {
                int dist = Math.abs(dx) + Math.abs(dz);
                if (dist == 0) continue;
                cap = Math.min(cap, terrain.surfaceY(x + dx, z + dz) + dist);
            }
        }
        return cap - roof;
    }

    /** Whether a block is solid ground as generated, before veins, plants and structures. */
    boolean solid(int x, int y, int z) {
        long gw = terrain.groundAndWater(x, z);
        int ground = (int) (gw >> 32);
        if (y > ground) return false;
        int roof = caveRoofAt(x, z, ground, (int) gw);
        if (ground - y < roof) return true;
        if (!cave(x, y, z)) return true;
        return roof > 0 && y > caveCeiling(x, z, ground, roof);
    }
    private int caveRoofAt(int x, int z, int ground, int water) {
        int slope = Math.abs(terrain.surfaceY(x + 1, z) - terrain.surfaceY(x - 1, z)) + Math.abs(terrain.surfaceY(x, z + 1) - terrain.surfaceY(x, z - 1));
        return caveRoof(x, z, ground, water, slope);
    }

    /** Depth of a block under its column's ground. */
    int depth(int x, int y, int z) { return terrain.surfaceY(x, z) - y; }

    // Cave kinds and biomes ----------------------------------------------------------------------

    enum Kind { PLAIN, LUSH, DRIPSTONE, DEEP_DARK }

    /** The kind of caves in a cube lying wholly under the ground, chosen by broad 3D regions as vanilla's cave biomes are. */
    Kind kind(int cx, int cy, int cz) {
        int x = (cx << 4) + 8, y = (cy << 4) + 8, z = (cz << 4) + 8;
        int vy = vanillaY(y, floor(x, z));
        if (vy > 100) return Kind.PLAIN;
        if (vy < -4 && deepDark.noise(x / 240.0, y / 120.0, z / 240.0) > 0.22) return Kind.DEEP_DARK;
        if (vy > -40 && lush.noise(x / 280.0, y / 140.0, z / 280.0) > 0.32) return Kind.LUSH;
        if (dripstone.noise(x / 300.0, y / 150.0, z / 300.0) > 0.32) return Kind.DRIPSTONE;
        return Kind.PLAIN;
    }

    @Nullable Holder<Biome> biome(Kind kind) {
        return switch (kind) { case LUSH -> lushCaves; case DRIPSTONE -> dripstoneCaves; case DEEP_DARK -> deepDarkCaves; case PLAIN -> null; };
    }

    // After the rock is laid: veins, cave plants, structures -------------------------------------

    /**
     * Adds a cube's rock and ore veins, ores other mods add, cave plants and structures.
     * {@code kind} is the cube's cave kind, or null when it holds the surface.
     */
    void finish(LevelChunkSection section, int cx, int cy, int cz, @Nullable Kind kind,
                List<CompoundTag> blockEntities, List<CompoundTag> entities) {
        veins(section, cx, cy, cz);
        modOres.place(section, cx, cy, cz);
        if (kind != null) plants(section, cx, cy, cz, kind, blockEntities);
        structures.place(section, cx, cy, cz, blockEntities, entities);
    }

    /**
     * Each cube's own random numbers come from a plain LCG, the same numbers as vanilla's legacy source without its
     * atomic seed, which every draw updated with a compare-and-set; a cube draws thousands, for its 27 cubes' veins
     * alone. {@code false} keeps the legacy source, for comparisons.
     */
    private static final boolean PLAIN_RANDOM = !"false".equals(System.getProperty("earthplatform.cubes.plainRandom"));

    /** A cube's random source for a seed: the same sequence either way. */
    static RandomSource random(long seed) {
        return PLAIN_RANDOM ? new net.minecraft.world.level.levelgen.SingleThreadedRandomSource(seed) : new LegacyRandomSource(seed);
    }

    // Veins --------------------------------------------------------------------------------------

    private enum Spread { UNIFORM, TRIANGLE }
    private enum Replace { ORE, ROCK }

    /** A vanilla ore or rock feature: tries per chunk column over a vanilla height range. */
    private record Vein(Block stone, @Nullable Block deep, double perChunk, int size, Spread spread, int low, int high,
                        Replace replace, boolean mountains) {}

    private static final List<Vein> ROCK_VEINS = List.of(
            new Vein(Blocks.DIRT, null, 7, 33, Spread.UNIFORM, 0, 160, Replace.ROCK, false),
            new Vein(Blocks.GRAVEL, null, 14, 33, Spread.UNIFORM, -64, 320, Replace.ROCK, false),
            new Vein(Blocks.GRANITE, null, 1 / 6.0, 64, Spread.UNIFORM, 64, 128, Replace.ROCK, false),
            new Vein(Blocks.GRANITE, null, 2, 64, Spread.UNIFORM, 0, 60, Replace.ROCK, false),
            new Vein(Blocks.DIORITE, null, 1 / 6.0, 64, Spread.UNIFORM, 64, 128, Replace.ROCK, false),
            new Vein(Blocks.DIORITE, null, 2, 64, Spread.UNIFORM, 0, 60, Replace.ROCK, false),
            new Vein(Blocks.ANDESITE, null, 1 / 6.0, 64, Spread.UNIFORM, 64, 128, Replace.ROCK, false),
            new Vein(Blocks.ANDESITE, null, 2, 64, Spread.UNIFORM, 0, 60, Replace.ROCK, false),
            new Vein(Blocks.TUFF, null, 2, 64, Spread.UNIFORM, -64, 0, Replace.ROCK, false));

    private static final List<Vein> ORE_VEINS = List.of(
            new Vein(Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE, 30, 17, Spread.UNIFORM, 136, 320, Replace.ORE, false),
            new Vein(Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE, 20, 17, Spread.TRIANGLE, 0, 192, Replace.ORE, false),
            new Vein(Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE, 90, 9, Spread.TRIANGLE, 80, 384, Replace.ORE, false),
            new Vein(Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE, 10, 9, Spread.TRIANGLE, -24, 56, Replace.ORE, false),
            new Vein(Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE, 10, 4, Spread.UNIFORM, -64, 72, Replace.ORE, false),
            new Vein(Blocks.COPPER_ORE, Blocks.DEEPSLATE_COPPER_ORE, 16, 10, Spread.TRIANGLE, -16, 112, Replace.ORE, false),
            new Vein(Blocks.GOLD_ORE, Blocks.DEEPSLATE_GOLD_ORE, 4, 9, Spread.TRIANGLE, -64, 32, Replace.ORE, false),
            new Vein(Blocks.GOLD_ORE, Blocks.DEEPSLATE_GOLD_ORE, 0.5, 9, Spread.UNIFORM, -64, -48, Replace.ORE, false),
            new Vein(Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE, 4, 8, Spread.UNIFORM, -64, 15, Replace.ORE, false),
            new Vein(Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE, 8, 8, Spread.TRIANGLE, -96, -32, Replace.ORE, false),
            new Vein(Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE, 2, 7, Spread.TRIANGLE, -32, 32, Replace.ORE, false),
            new Vein(Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE, 4, 7, Spread.UNIFORM, -64, 64, Replace.ORE, false),
            new Vein(Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE, 7, 4, Spread.TRIANGLE, -144, 16, Replace.ORE, false),
            new Vein(Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE, 4, 8, Spread.TRIANGLE, -144, 16, Replace.ORE, false),
            new Vein(Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE, 1 / 9.0, 12, Spread.TRIANGLE, -144, 16, Replace.ORE, false),
            new Vein(Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE, 100, 3, Spread.TRIANGLE, -16, 480, Replace.ORE, true));

    /** Vanilla spreads its tries over a 384-block chunk column; this is the share falling in one 16-block layer. */
    private static double share(Vein vein, int vy) {
        int y = Mth.clamp(vy, ORE_FLOOR, ORE_CEILING);
        if (y < vein.low || y > vein.high) return 0;
        double span = vein.high - vein.low + 1;
        if (vein.spread == Spread.UNIFORM) return 16 / span;
        double half = span / 2, mid = vein.low + half;
        return 16 * (1 - Math.abs(y - mid) / half) / half;
    }

    /**
     * Veins of every cube around this one, clipped to it, so veins cross cube faces whole. Each
     * cube's tries come from its own seed, so whichever cube asks gets the same veins.
     */
    private void veins(LevelChunkSection section, int cx, int cy, int cz) {
        // Hoist the 9 neighbour columns' ground, floor and emerald eligibility once across both passes and 3 vertical layers.
        int[] colGround = new int[9], colFloor = new int[9];
        boolean[] colMountains = new boolean[9];
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int idx = (dz + 1) * 3 + (dx + 1);
            int x = ((cx + dx) << 4) + 8, z = ((cz + dz) << 4) + 8;
            int g = terrain.surfaceY(x, z);
            colGround[idx] = g;
            colFloor[idx] = floor(x, z, g);
            colMountains[idx] = terrain.emeralds(g);
        }
        for (int passIdx = 0; passIdx < 2; passIdx++) {
            List<Vein> pass = passIdx == 0 ? ROCK_VEINS : ORE_VEINS;
            long salt = passIdx == 0 ? 0x524F434BL : 0x4F5245L;
            for (int dy = -1; dy <= 1; dy++) {
                int ny = cy + dy, ny0 = ny << 4, nyMid = ny0 + 8;
                for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                    int idx = (dz + 1) * 3 + (dx + 1);
                    // Veins lie in rock: none from cubes wholly above their ground.
                    if (ny0 > colGround[idx] + 16) continue;
                    int nx = cx + dx, nz = cz + dz;
                    int vy = vanillaY(nyMid, colFloor[idx]);
                    boolean mountains = colMountains[idx];
                    RandomSource random = random(seed ^ mix(nx, ny, nz) ^ salt);
                    for (Vein vein : pass) {
                        double expected = vein.mountains && !mountains ? 0 : vein.perChunk * share(vein, vy);
                        int tries = (int) expected;
                        if (random.nextDouble() < expected - tries) tries++;
                        for (int t = 0; t < tries; t++) {
                            blob(section, cx, cy, cz, vein, random,
                                    (nx << 4) + random.nextInt(16), ny0 + random.nextInt(16), (nz << 4) + random.nextInt(16));
                        }
                    }
                }
            }
        }
    }

    /**
     * Blobs that cannot reach the cube skip their spheres, and the rest work out each sphere's row and layer terms
     * once and leave blocks already the vein's alone, which changes nothing; {@code false} restores the full walk,
     * per-block sums and writes, for comparisons.
     */
    private static final boolean FAST_BLOBS = !"false".equals(System.getProperty("earthplatform.cubes.fastBlobs"));

    /** Vanilla's ore blob: spheres strung along a short random line, swelling in the middle. */
    private static void blob(LevelChunkSection section, int cx, int cy, int cz, Vein vein, RandomSource random, int x, int y, int z) {
        int size = vein.size;
        float angle = random.nextFloat() * Mth.PI, reach = size / 8.0F;
        double x0 = x + Mth.sin(angle) * reach, x1 = x - Mth.sin(angle) * reach;
        double z0 = z + Mth.cos(angle) * reach, z1 = z - Mth.cos(angle) * reach;
        double y0 = y + random.nextInt(3) - 2, y1 = y + random.nextInt(3) - 2;
        int bx = cx << 4, by = cy << 4, bz = cz << 4;
        if (FAST_BLOBS) {
            // Every sphere's centre lies between the line's ends, and its radius is under size / 16 + 1/2; a block
            // more allows for rounding. A blob that cannot reach the cube draws its spheres' sizes and nothing else.
            double most = size / 16.0 + 1.5;
            if (Math.max(x0, x1) + most < bx || Math.min(x0, x1) - most >= bx + 16
                    || Math.max(y0, y1) + most < by || Math.min(y0, y1) - most >= by + 16
                    || Math.max(z0, z1) + most < bz || Math.min(z0, z1) - most >= bz + 16) {
                for (int i = 0; i < size; i++) random.nextDouble();
                return;
            }
        }
        for (int i = 0; i < size; i++) {
            float t = i / (float) size;
            double px = Mth.lerp(t, x0, x1), py = Mth.lerp(t, y0, y1), pz = Mth.lerp(t, z0, z1);
            double spread = random.nextDouble() * size / 16.0;
            double r = ((Mth.sin(Mth.PI * t) + 1) * spread + 1) / 2.0;
            int minX = Math.max(bx, Mth.floor(px - r)), maxX = Math.min(bx + 15, Mth.floor(px + r));
            int minY = Math.max(by, Mth.floor(py - r)), maxY = Math.min(by + 15, Mth.floor(py + r));
            int minZ = Math.max(bz, Mth.floor(pz - r)), maxZ = Math.min(bz + 15, Mth.floor(pz + r));
            if (!FAST_BLOBS) {
                for (int qy = minY; qy <= maxY; qy++) for (int qz = minZ; qz <= maxZ; qz++) for (int qx = minX; qx <= maxX; qx++) {
                    double ex = (qx + 0.5 - px) / r, ey = (qy + 0.5 - py) / r, ez = (qz + 0.5 - pz) / r;
                    if (ex * ex + ey * ey + ez * ez >= 1) continue;
                    BlockState here = section.getBlockState(qx & 15, qy & 15, qz & 15);
                    BlockState next = replaced(vein, here);
                    if (next != null) section.setBlockState(qx & 15, qy & 15, qz & 15, next, false);
                }
                continue;
            }
            // The same sums with each row's and layer's terms worked out once; a block already the vein's is left be.
            for (int qy = minY; qy <= maxY; qy++) {
                double ey = (qy + 0.5 - py) / r, ey2 = ey * ey;
                for (int qz = minZ; qz <= maxZ; qz++) {
                    double ez = (qz + 0.5 - pz) / r, ez2 = ez * ez;
                    for (int qx = minX; qx <= maxX; qx++) {
                        double ex = (qx + 0.5 - px) / r;
                        if (ex * ex + ey2 + ez2 >= 1) continue;
                        BlockState here = section.getBlockState(qx & 15, qy & 15, qz & 15);
                        BlockState next = replaced(vein, here);
                        if (next != null && next != here) section.setBlockState(qx & 15, qy & 15, qz & 15, next, false);
                    }
                }
            }
        }
    }

    @Nullable private static BlockState replaced(Vein vein, BlockState here) {
        if (vein.replace == Replace.ROCK) return rock(here) ? vein.stone.defaultBlockState() : null;
        if (here.is(Blocks.STONE) || here.is(Blocks.GRANITE) || here.is(Blocks.DIORITE) || here.is(Blocks.ANDESITE)) return vein.stone.defaultBlockState();
        if (here.is(Blocks.DEEPSLATE) || here.is(Blocks.TUFF)) return vein.deep.defaultBlockState();
        return null;
    }

    // Cave plants --------------------------------------------------------------------------------

    private static final BlockState LICHEN_UP = Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(Direction.UP), true),
            LICHEN_DOWN = Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(Direction.DOWN), true),
            DRIPSTONE_BLOCK = Blocks.DRIPSTONE_BLOCK.defaultBlockState(), MOSS = Blocks.MOSS_BLOCK.defaultBlockState(),
            CLAY = Blocks.CLAY.defaultBlockState(), WATER = Blocks.WATER.defaultBlockState(), SCULK = Blocks.SCULK.defaultBlockState(),
            SHRIEKER = Blocks.SCULK_SHRIEKER.defaultBlockState().setValue(net.minecraft.world.level.block.SculkShriekerBlock.CAN_SUMMON, true),
            VEIN_UP = Blocks.SCULK_VEIN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(Direction.UP), true),
            VEIN_DOWN = Blocks.SCULK_VEIN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(Direction.DOWN), true);

    /**
     * Glow lichen in any cave; dripstone, or moss with azaleas, vines and pools, in their
     * regions. Plants need the block beside them inside this cube, so the cube's outer layers
     * above and below go bare.
     */
    void plants(LevelChunkSection section, int cx, int cy, int cz, Kind kind, List<CompoundTag> blockEntities) {
        RandomSource random = random(seed ^ mix(cx, cy, cz) ^ 0x504C414E54L);
        int x0 = cx << 4, y0 = cy << 4, z0 = cz << 4;
        for (int ly = 1; ly < 15; ly++) for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            BlockState here = section.getBlockState(lx, ly, lz);
            if (!here.isAir()) continue;
            BlockState below = section.getBlockState(lx, ly - 1, lz), above = section.getBlockState(lx, ly + 1, lz);
            boolean floor = below.isSolid(), ceiling = above.isSolid();
            if (!floor && !ceiling) continue;
            int roll = random.nextInt(1000);
            switch (kind) {
                case PLAIN -> {
                    if (ceiling && roll < 20) section.setBlockState(lx, ly, lz, LICHEN_UP, false);
                    else if (floor && roll < 26) section.setBlockState(lx, ly, lz, LICHEN_DOWN, false);
                }
                case DRIPSTONE -> {
                    if (floor && stone(below)) section.setBlockState(lx, ly - 1, lz, DRIPSTONE_BLOCK, false);
                    if (ceiling && stone(above)) section.setBlockState(lx, ly + 1, lz, DRIPSTONE_BLOCK, false);
                    if (floor && roll < 70) spike(section, lx, ly, lz, Direction.UP, 1 + random.nextInt(4));
                    else if (ceiling && roll < 150) spike(section, lx, ly, lz, Direction.DOWN, 1 + random.nextInt(5));
                }
                case DEEP_DARK -> {
                    // Sculk in patches a few blocks across, with sensors, shriekers and the odd catalyst on it.
                    boolean patch = Math.floorMod(mix(x0 + lx >> 2, y0 + ly >> 2, z0 + lz >> 2), 100) < 60;
                    if (floor && stone(below) && patch) {
                        section.setBlockState(lx, ly - 1, lz, SCULK, false);
                        if (roll < 12) {
                            section.setBlockState(lx, ly, lz, Blocks.SCULK_SENSOR.defaultBlockState(), false);
                            blockEntities.add(sculkBlockEntity("minecraft:sculk_sensor", x0 + lx, y0 + ly, z0 + lz));
                        } else if (roll < 16) {
                            section.setBlockState(lx, ly, lz, SHRIEKER, false);
                            blockEntities.add(sculkBlockEntity("minecraft:sculk_shrieker", x0 + lx, y0 + ly, z0 + lz));
                        } else if (roll < 18) {
                            section.setBlockState(lx, ly - 1, lz, Blocks.SCULK_CATALYST.defaultBlockState(), false);
                            blockEntities.add(sculkBlockEntity("minecraft:sculk_catalyst", x0 + lx, y0 + ly - 1, z0 + lz));
                        } else if (roll < 120) section.setBlockState(lx, ly, lz, VEIN_DOWN, false);
                    } else if (ceiling && stone(above) && patch) {
                        section.setBlockState(lx, ly + 1, lz, SCULK, false);
                    } else if (ceiling && roll < 60) section.setBlockState(lx, ly, lz, VEIN_UP, false);
                    else if (floor && roll < 60) section.setBlockState(lx, ly, lz, VEIN_DOWN, false);
                }
                case LUSH -> {
                    if (floor && stone(below)) {
                        section.setBlockState(lx, ly - 1, lz, roll < 30 ? CLAY : MOSS, false);
                        if (roll < 30 && lx > 0 && lx < 15 && lz > 0 && lz < 15 && enclosed(section, lx, ly - 1, lz)) section.setBlockState(lx, ly - 1, lz, WATER, false);
                        else if (roll < 330) section.setBlockState(lx, ly, lz, Blocks.MOSS_CARPET.defaultBlockState(), false);
                        else if (roll < 450) section.setBlockState(lx, ly, lz, Blocks.SHORT_GRASS.defaultBlockState(), false);
                        else if (roll < 490) section.setBlockState(lx, ly, lz, Blocks.AZALEA.defaultBlockState(), false);
                        else if (roll < 510) section.setBlockState(lx, ly, lz, Blocks.FLOWERING_AZALEA.defaultBlockState(), false);
                        else if (roll < 524) smallDripleaf(section, lx, ly, lz, random);
                        else if (roll < 532) bigDripleaf(section, lx, ly, lz, 1 + random.nextInt(4), random);
                    } else if (ceiling) {
                        if (stone(above) && roll > 940) {
                            section.setBlockState(lx, ly + 1, lz, Blocks.ROOTED_DIRT.defaultBlockState(), false);
                            section.setBlockState(lx, ly, lz, Blocks.HANGING_ROOTS.defaultBlockState(), false);
                            continue;
                        }
                        if (stone(above)) section.setBlockState(lx, ly + 1, lz, MOSS, false);
                        if (roll < 160) vine(section, lx, ly, lz, 1 + random.nextInt(6), random);
                        else if (roll < 164) section.setBlockState(lx, ly, lz, Blocks.SPORE_BLOSSOM.defaultBlockState(), false);
                    }
                }
            }
        }
    }

    private static CompoundTag sculkBlockEntity(String id, int x, int y, int z) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", id);
        tag.putInt("x", x);
        tag.putInt("y", y);
        tag.putInt("z", z);
        return tag;
    }

    private static boolean stone(BlockState state) { return rock(state); }

    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    /** A two-block small dripleaf, where it fits in the cube. */
    private static void smallDripleaf(LevelChunkSection section, int lx, int ly, int lz, RandomSource random) {
        if (ly + 1 > 15 || !section.getBlockState(lx, ly + 1, lz).isAir()) return;
        Direction facing = SIDES[random.nextInt(4)];
        BlockState lower = Blocks.SMALL_DRIPLEAF.defaultBlockState().setValue(net.minecraft.world.level.block.SmallDripleafBlock.FACING, facing);
        section.setBlockState(lx, ly, lz, lower.setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER), false);
        section.setBlockState(lx, ly + 1, lz, lower.setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), false);
    }

    /** A big dripleaf on a stem {@code height} blocks tall in all, shortened to the air above it in the cube. */
    private static void bigDripleaf(LevelChunkSection section, int lx, int ly, int lz, int height, RandomSource random) {
        int top = ly;
        while (top - ly + 1 < height && top + 1 <= 15 && section.getBlockState(lx, top + 1, lz).isAir() && (top + 2 > 15 || section.getBlockState(lx, top + 2, lz).isAir())) top++;
        Direction facing = SIDES[random.nextInt(4)];
        for (int y = ly; y < top; y++)
            section.setBlockState(lx, y, lz, Blocks.BIG_DRIPLEAF_STEM.defaultBlockState().setValue(net.minecraft.world.level.block.BigDripleafStemBlock.FACING, facing), false);
        section.setBlockState(lx, top, lz, Blocks.BIG_DRIPLEAF.defaultBlockState().setValue(net.minecraft.world.level.block.BigDripleafBlock.FACING, facing), false);
    }

    /** Vanilla's base stone: what rock veins replace, and what cave plants grow from. Checked by block, as tags may be unbound. */
    static boolean rock(BlockState state) {
        Block block = state.getBlock();
        return block == Blocks.STONE || block == Blocks.DEEPSLATE || block == Blocks.GRANITE || block == Blocks.DIORITE
                || block == Blocks.ANDESITE || block == Blocks.TUFF;
    }

    /** A water block in a moss floor holds when the floor around it at its level is solid. */
    private static boolean enclosed(LevelChunkSection section, int lx, int ly, int lz) {
        if (ly < 1 || section.getBlockState(lx, ly - 1, lz).isAir()) return false;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockState side = section.getBlockState(lx + d.getStepX(), ly, lz + d.getStepZ());
            if (side.isAir() || side.is(Blocks.LAVA)) return false;
        }
        return true;
    }

    /** A pointed dripstone of up to {@code length} blocks growing from a floor (UP) or ceiling (DOWN). */
    private static void spike(LevelChunkSection section, int lx, int ly, int lz, Direction direction, int length) {
        int n = 0, step = direction.getStepY();
        while (n < length && ly + n * step >= 0 && ly + n * step <= 15 && section.getBlockState(lx, ly + n * step, lz).isAir()) n++;
        // Leave a block of air at the tip so stalactites and stalagmites don't fuse.
        if (n > 1 && (ly + n * step < 0 || ly + n * step > 15 || !section.getBlockState(lx, ly + n * step, lz).isAir())) n--;
        for (int i = 0; i < n; i++) {
            int fromTip = n - 1 - i;
            DripstoneThickness thickness = fromTip == 0 ? DripstoneThickness.TIP : fromTip == 1 ? DripstoneThickness.FRUSTUM
                    : i == 0 ? DripstoneThickness.BASE : DripstoneThickness.MIDDLE;
            section.setBlockState(lx, ly + i * step, lz, Blocks.POINTED_DRIPSTONE.defaultBlockState()
                    .setValue(PointedDripstoneBlock.TIP_DIRECTION, direction).setValue(PointedDripstoneBlock.THICKNESS, thickness), false);
        }
    }

    /** Cave vines hanging from a ceiling, some with glow berries. */
    private static void vine(LevelChunkSection section, int lx, int ly, int lz, int length, RandomSource random) {
        int n = 0;
        while (n < length && ly - n >= 0 && section.getBlockState(lx, ly - n, lz).isAir()) n++;
        for (int i = 0; i < n; i++) {
            Block block = i == n - 1 ? Blocks.CAVE_VINES : Blocks.CAVE_VINES_PLANT;
            section.setBlockState(lx, ly - i, lz, block.defaultBlockState().setValue(CaveVines.BERRIES, random.nextInt(5) == 0), false);
        }
    }

    long mix(long x, long y, long z) { return terrain.mix(x, y, z); }
}

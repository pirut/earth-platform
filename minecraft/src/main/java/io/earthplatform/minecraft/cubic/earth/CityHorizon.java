package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Deterministic raised city districts for distant far columns (final levels 4–8 and previews 0–8).
 *
 * <p>Uses only the land cover at the current {@code 1 << level} overview (matching {@code preparePreview}, with no z14 or extra
 * overviews). Wilderness columns allocate no scratch arrays; urban candidates lazily share a 19x19 sub-grid corner cache and a
 * bounded macro-grid neighborhood cache (Ring-1 at {@code max(32, v)} and Ring-2 at {@code 2 * max(32, v)}) to reject lone
 * pixels and thin highways.
 *
 * <p>In horizon-v3 each dry {@code BUILT_UP} cell is one roof, low in sparse settlements and taller in dense urban cores via
 * anti-aliased world-space skyline noise in {@code [4, 72]} blocks (rendered cleanly at 256-block voxels via engine drops).
 *
 * <p>In streets-v4 ({@link #roofs}) each cell shows a roof, a street, paving or a yard as {@link CityGrain} has it, and only roofs
 * and towers rise, as high as the {@link CityHeightSource} says. Grass and trees right beside built-up cells get houses as well.
 * A town without known heights is low. What is made for keeps notes where it lacked the land cover or the heights.
 */
public final class CityHorizon {
    private static final int LATTICE = 18;
    private static final int CORNERS = LATTICE + 1;
    private static final byte UNKNOWN = 0, NOT_BUILT = 1, IS_BUILT = 2;

    static final int MIN_LIFT = 4;
    static final int MAX_LIFT = 72;
    /** The highest that streets-v4 builds in a town it knows no heights of. */
    private static final int LOW = 9;

    private static final long SALT_CLUSTER = 0x517CC1B727220A95L;
    private static final long SALT_PRECINCT = 0x94D049BB133111EBL;
    private static final long SALT_LOT = 0xBF58476D1CE4E5B9L;
    private static final long SALT_MATERIAL = 0x6C62272E07BB0142L;

    // 1-indexed palettes (0 = not raised): 1..4 low/residential, 5..8 mid-rise, 9..12 downtown.
    private static final BlockState[] ROOF_TOP = {
        null,
        Blocks.TERRACOTTA.defaultBlockState(),
        Blocks.BRICKS.defaultBlockState(),
        Blocks.DEEPSLATE_TILES.defaultBlockState(),
        Blocks.MUD_BRICKS.defaultBlockState(),
        Blocks.TUFF_BRICKS.defaultBlockState(),
        Blocks.SMOOTH_STONE.defaultBlockState(),
        Blocks.POLISHED_ANDESITE.defaultBlockState(),
        Blocks.DEEPSLATE_BRICKS.defaultBlockState(),
        Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(),
        Blocks.CALCITE.defaultBlockState(),
        Blocks.POLISHED_DIORITE.defaultBlockState(),
        Blocks.GRAY_CONCRETE.defaultBlockState()
    };

    private static final BlockState[] ROOF_UNDER = {
        null,
        Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
        Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(),
        Blocks.STONE_BRICKS.defaultBlockState(),
        Blocks.WHITE_TERRACOTTA.defaultBlockState(),
        Blocks.STONE_BRICKS.defaultBlockState(),
        Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(),
        Blocks.ANDESITE.defaultBlockState(),
        Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
        Blocks.CYAN_TERRACOTTA.defaultBlockState(),
        Blocks.WHITE_CONCRETE.defaultBlockState(),
        Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(),
        Blocks.POLISHED_ANDESITE.defaultBlockState()
    };

    /** Where streets-v4 learns what the buildings of a place are like, and what they are like in this column, looked up with its first one. */
    private CityPlan.Terrain roofed;
    private long seed;
    /** What each cell shows in streets-v4 and has under that, and what says so for each kind of place met so far. */
    private BlockState[] tops, unders;
    private final List<CityGrain> grains = new ArrayList<>(1);
    /** Of {@link #grains} the one for each square of the world the column touches, found when it is wanted. */
    private CityGrain[] squares;
    private int firstSquareX, firstSquareZ, squaresWide;
    /** Whether any of it was guessed, for a quick stand-in. */
    private boolean guessed;
    /** Whether built-up land lies in or near the column, once asked. */
    private Boolean settled;
    /** Whether it is noted that the land cover of some cell was refused, which is enough to have the whole column made again. */
    private boolean lacking;
    private final EarthGenerator generator;
    private CityHeightSource heights;
    private final int cx, cz;
    /** Whether {@link #heights} is this column's own by now, and whether this is a finished column or a quick stand-in. */
    private boolean asked, real;
    private final int level;
    private final int voxel;
    private final int half;
    private final int x0;
    private final int z0;
    private final boolean active;
    private final boolean cutProjection;

    private final int macroShift;
    private final int macroHalf;
    private final int ringStep;
    private final int macroMinX;
    private final int macroMinZ;
    private final int macroSpan;

    private byte[] roofs;
    private byte[] cornerBuilt;
    private byte[] macroBuilt;

    /** The cell {@link #inferredLift} is for, and how many of its neighbours are built up. */
    private int inferX, inferZ, inferRing;
    private final IntSupplier inferred = this::inferredLift;

    public CityHorizon(EarthGenerator generator, int level, int cx, int cz) {
        this(generator, level, cx, cz, CityHeightSource.INFERRED);
    }

    CityHorizon(EarthGenerator generator, int level, int cx, int cz, CityHeightSource heights) {
        this.generator = generator;
        this.heights = heights;
        this.cx = cx;
        this.cz = cz;
        this.level = level;
        boolean valid = generator != null
                && level >= Far.FINEST_LEVEL && level <= Far.MAX_LEVEL
                && generator.hasWorldCover();
        this.active = valid;
        if (valid) {
            this.cutProjection = !(generator.grid() instanceof MercatorGrid);
            this.voxel = 1 << level;
            this.half = voxel >> 1;
            int width = Far.SIZE * voxel;
            this.x0 = cx * width;
            this.z0 = cz * width;
            this.macroShift = Math.max(level, 4);
            this.macroHalf = 1 << (macroShift - 1);
            this.ringStep = level <= 4 ? 2 : 1;
            // As far as nearby looks.
            int pad = 3 * ringStep;
            int minLatticeX = x0 - voxel + half;
            int maxLatticeX = x0 + Far.SIZE * voxel + half;
            int minLatticeZ = z0 - voxel + half;
            int maxLatticeZ = z0 + Far.SIZE * voxel + half;
            this.macroMinX = (minLatticeX >> macroShift) - pad;
            this.macroMinZ = (minLatticeZ >> macroShift) - pad;
            int spanX = (maxLatticeX >> macroShift) + pad - macroMinX + 1;
            int spanZ = (maxLatticeZ >> macroShift) + pad - macroMinZ + 1;
            this.macroSpan = Math.max(spanX, spanZ);
        } else {
            this.cutProjection = false;
            this.voxel = 1;
            this.half = 0;
            this.x0 = 0;
            this.z0 = 0;
            this.macroShift = 4;
            this.macroHalf = 8;
            this.ringStep = 2;
            this.macroMinX = 0;
            this.macroMinZ = 0;
            this.macroSpan = 0;
        }
    }

    /** Says that this is for a finished column, not a quick stand-in. */
    CityHorizon real() {
        real = true;
        return this;
    }

    /** Shows roofs, streets and yards as they are close up, by what is usual at a place, rather than a roof for every cell. */
    CityHorizon roofs(CityPlan.Terrain terrain, long seed) {
        roofed = terrain;
        this.seed = seed;
        return this;
    }

    /** Whether the column was raised without heights that are still to come, or by a guess at how dry the place is. */
    boolean provisional() { return guessed || asked && heights.provisional(); }

    /** Decided at the first cell that wants to know, before anything in the column is raised, and then kept to. */
    private CityHeightSource heights() {
        if (!asked) {
            heights = heights.column(level, cx, cz, real);
            asked = true;
        }
        return heights;
    }

    /** Raises dry qualifying ESA {@code BUILT_UP} cells in-place and remembers their roof choice. */
    public void raise(int x, int z, int[] sample) {
        if (!active || sample == null || sample.length < 2) return;
        int slot = latticeSlot(x, z);
        if (slot >= 0 && roofs != null) roofs[slot] = 0;
        if (slot >= 0 && tops != null) tops[slot] = null;
        if (sample[1] != SurfaceGenerator.DRY) return;

        int mx = x >> macroShift;
        int mz = z >> macroShift;
        boolean built = level >= 4 && slot >= 0 && macroBuilt != null ? macroIsBuilt(mx, mz) : isBuilt(x, z);
        // In streets-v4 a house can stand between trees or on grass, as far as the land cover knows.
        if (!built && (roofed == null || slot < 0 || !settled())) return;

        ensureScratch();
        if (level >= 4 && slot >= 0) setMacroBuilt(mx, mz, built);
        if (!built && !nearby(mx, mz)) return;

        int rs = ringStep;
        int n = macroIsBuilt(mx, mz - rs) ? 1 : 0;
        int s = macroIsBuilt(mx, mz + rs) ? 1 : 0;
        int e = macroIsBuilt(mx + rs, mz) ? 1 : 0;
        int w = macroIsBuilt(mx - rs, mz) ? 1 : 0;
        int ne = macroIsBuilt(mx + rs, mz - rs) ? 1 : 0;
        int nw = macroIsBuilt(mx - rs, mz - rs) ? 1 : 0;
        int se = macroIsBuilt(mx + rs, mz + rs) ? 1 : 0;
        int sw = macroIsBuilt(mx - rs, mz + rs) ? 1 : 0;

        int ring1 = n + s + e + w + ne + nw + se + sw;
        if (!built && (!between(x, z, mx, mz, ring1) || grain(x, z) == null)) return;
        // A village or a lone block has few built-up neighbours, as a road through fields has; measured buildings tell them apart.
        if (ring1 < 3 && !heights().stands(x, z)) return;
        if (ring1 == 3) {
            boolean twoAxes = (e + w) >= 1 && (n + s) >= 1;
            int diag = ne + nw + se + sw;
            boolean nonCollinearDiag = diag >= 2
                    && !(diag == 2 && ((ne == 1 && sw == 1) || (nw == 1 && se == 1)));
            if (!twoAxes && !nonCollinearDiag && !heights().stands(x, z)) return;
        }

        inferX = x;
        inferZ = z;
        inferRing = ring1;
        int lift = heights().lift(x, z, voxel, inferred);
        if (lift <= 0) return;
        if (slot >= 0) {
            CityGrain grain = grain(x, z);
            if (grain != null) {
                if (!grain.at(x, z, lift, built, ring1, heights().tower())) return;
                if (tops == null) {
                    tops = new BlockState[LATTICE * LATTICE];
                    unders = new BlockState[LATTICE * LATTICE];
                }
                tops[slot] = grain.top;
                unders[slot] = grain.under;
                // A street or a yard is as high as the land.
                if (grain.roof) sample[0] += CityGrain.level(lift, level);
                return;
            }
        }
        sample[0] += lift;

        if (slot >= 0) {
            if (roofs == null) roofs = new byte[LATTICE * LATTICE];
            roofs[slot] = chooseRoof(x, z, lift);
        }
    }

    /** Whether any of the nine nearest points of a coarse grid is built up, which asks for few cells where nothing is. */
    private boolean nearby(int mx, int mz) {
        int r = ringStep << 1, x = coarse(mx), z = coarse(mz);
        for (int j = -r; j <= r; j += r) for (int i = -r; i <= r; i += r) if (macroIsBuilt(x + i, z + j)) return true;
        return false;
    }

    private int coarse(int m) { return Math.floorDiv(m + ringStep, ringStep << 1) * (ringStep << 1); }

    /** Whether {@link #nearby} holds for any cell of the column, so that open country is done with at once. */
    private boolean settled() {
        if (settled == null) {
            int r = ringStep << 1, west = coarse(x0 - voxel + half >> macroShift) - r, east = coarse(x0 + Far.SIZE * voxel + half >> macroShift) + r,
                    north = coarse(z0 - voxel + half >> macroShift) - r, south = coarse(z0 + Far.SIZE * voxel + half >> macroShift) + r;
            boolean found = false;
            for (int z = north; z <= south && !found; z += r) for (int x = west; x <= east && !found; x += r)
                found = isBuilt((x << macroShift) + macroHalf, (z << macroShift) + macroHalf);
            settled = found;
        }
        return settled;
    }

    /**
     * Whether houses stand in a cell that is not built up as the land cover has it: a garden or a wooded plot, right beside a
     * built-up cell with more of them round it. In the open, and inside a park or a wood, which nothing else tells this far out, none do.
     */
    private boolean between(int x, int z, int mx, int mz, int ring1) {
        if (ring1 < 3) return false;
        if (!macroIsBuilt(mx, mz - 1) && !macroIsBuilt(mx, mz + 1) && !macroIsBuilt(mx + 1, mz) && !macroIsBuilt(mx - 1, mz)) return false;
        int code = generator.rawWorldCover(x, z, voxel, false);
        return code == WorldCoverSource.GRASSLAND || code == WorldCoverSource.TREE_COVER;
    }

    /** What says what the districts round a cell show. Asked only where there are some, as it can need the climate. */
    @Nullable private CityGrain grain(int x, int z) {
        if (roofed == null) return null;
        if (squares == null) {
            firstSquareX = Math.floorDiv(x0 - voxel, CityGrain.DISTRICT);
            firstSquareZ = Math.floorDiv(z0 - voxel, CityGrain.DISTRICT);
            squaresWide = (LATTICE * voxel) / CityGrain.DISTRICT + 2;
            squares = new CityGrain[squaresWide * squaresWide];
        }
        int i = Math.floorDiv(x, CityGrain.DISTRICT) - firstSquareX, j = Math.floorDiv(z, CityGrain.DISTRICT) - firstSquareZ;
        boolean inside = i >= 0 && i < squaresWide && j >= 0 && j < squaresWide;
        if (inside && squares[j * squaresWide + i] != null) return squares[j * squaresWide + i];
        CityGrain.District here = roofed.district(x, z);
        if (here == null) return null;
        guessed |= here.guessed();
        CityGrain made = null;
        for (int k = 0; k < grains.size() && made == null; k++) if (grains.get(k).suits(here)) made = grains.get(k);
        if (made == null) grains.add(made = new CityGrain(here, seed, level, x0, z0));
        if (inside && here.whole()) squares[j * squaresWide + i] = made;
        return made;
    }

    /** The horizon-v3 height of the cell being raised, from the built-up land in and round it. */
    private int inferredLift() {
        int x = inferX, z = inferZ, ring1 = inferRing, rs = ringStep, slot = latticeSlot(x, z);
        int mx = x >> macroShift, mz = z >> macroShift;
        double localFrac;
        if (half == 0) {
            localFrac = 1.0;
        } else if (slot >= 0) {
            int gx = slot % LATTICE;
            int gz = slot / LATTICE;
            int corners = (cornerIsBuilt(gx, gz) ? 1 : 0)
                    + (cornerIsBuilt(gx + 1, gz) ? 1 : 0)
                    + (cornerIsBuilt(gx, gz + 1) ? 1 : 0)
                    + (cornerIsBuilt(gx + 1, gz + 1) ? 1 : 0);
            localFrac = (1.0 + corners) * 0.2;
        } else {
            int corners = (isBuilt(x - half, z - half) ? 1 : 0)
                    + (isBuilt(x + half, z - half) ? 1 : 0)
                    + (isBuilt(x - half, z + half) ? 1 : 0)
                    + (isBuilt(x + half, z + half) ? 1 : 0);
            localFrac = (1.0 + corners) * 0.2;
        }

        int r2 = rs << 1;
        int ring2 = (macroIsBuilt(mx, mz - r2) ? 1 : 0)
                + (macroIsBuilt(mx, mz + r2) ? 1 : 0)
                + (macroIsBuilt(mx + r2, mz) ? 1 : 0)
                + (macroIsBuilt(mx - r2, mz) ? 1 : 0)
                + (macroIsBuilt(mx + r2, mz - r2) ? 1 : 0)
                + (macroIsBuilt(mx - r2, mz - r2) ? 1 : 0)
                + (macroIsBuilt(mx + r2, mz + r2) ? 1 : 0)
                + (macroIsBuilt(mx - r2, mz + r2) ? 1 : 0);

        double nearFrac = ring1 * 0.125;
        double broadFrac = ring2 * 0.125;
        double density;
        if (rs == 2) {
            int mid = (macroIsBuilt(mx, mz - 1) ? 1 : 0)
                    + (macroIsBuilt(mx, mz + 1) ? 1 : 0)
                    + (macroIsBuilt(mx + 1, mz) ? 1 : 0)
                    + (macroIsBuilt(mx - 1, mz) ? 1 : 0);
            density = 0.15 * localFrac + 0.25 * (mid * 0.25) + 0.35 * nearFrac + 0.25 * broadFrac;
        } else {
            density = 0.25 * localFrac + 0.45 * nearFrac + 0.30 * broadFrac;
        }
        int lift = computeLift(x, z, density, voxel);
        // That makes towers of every dense town. Most are low, and where nothing was measured streets-v4 takes them to be.
        return lift <= LOW || grain(x, z) == null ? lift : LOW;
    }

    /** Returns the remembered roof surface (preserving biome, no trees/scrub), or {@code original}. */
    public Surface surface(int x, int z, int ground, int water, int slope, Surface original) {
        if (original == null || !active || roofs == null && tops == null || water != SurfaceGenerator.DRY) return original;
        int slot = latticeSlot(x, z);
        if (slot < 0) return original;
        if (tops != null && tops[slot] != null) return new Surface(original.biome(), tops[slot], unders[slot], 0, 0, 0, 0, 0, false);
        if (roofs == null) return original;
        int roofId = roofs[slot];
        if (roofId <= 0 || roofId >= ROOF_TOP.length) return original;
        return new Surface(original.biome(), ROOF_TOP[roofId], ROOF_UNDER[roofId], 0, 0, 0, 0, 0, false);
    }

    private void ensureScratch() {
        if (half > 0 && cornerBuilt == null) cornerBuilt = new byte[CORNERS * CORNERS];
        if (macroBuilt == null) macroBuilt = new byte[macroSpan * macroSpan];
    }

    private int latticeSlot(int x, int z) {
        int dx = x - x0 - half;
        int dz = z - z0 - half;
        int mask = voxel - 1;
        if ((dx & mask) != 0 || (dz & mask) != 0) return -1;
        int gx = (dx >> level) + 1;
        int gz = (dz >> level) + 1;
        if (gx < 0 || gx >= LATTICE || gz < 0 || gz >= LATTICE) return -1;
        return gz * LATTICE + gx;
    }

    private boolean isBuilt(int x, int z) {
        if (cutProjection && generator.grid().tryGeographic(x + 0.5, z + 0.5) == null) return false;
        if (roofed == null || !real || lacking) return generator.isWorldCoverBuiltUp(x, z, voxel);
        long mark = generator.lackMark();
        boolean built = generator.rawWorldCover(x, z, voxel, true) == WorldCoverSource.BUILT_UP;
        lacking = generator.lackMark() != mark;
        return built;
    }

    private boolean cornerIsBuilt(int ux, int uz) {
        int idx = uz * CORNERS + ux;
        byte state = cornerBuilt[idx];
        if (state == UNKNOWN) {
            state = isBuilt(x0 + (ux - 1) * voxel, z0 + (uz - 1) * voxel) ? IS_BUILT : NOT_BUILT;
            cornerBuilt[idx] = state;
        }
        return state == IS_BUILT;
    }

    private boolean macroIsBuilt(int mx, int mz) {
        int ox = mx - macroMinX;
        int oz = mz - macroMinZ;
        if (ox >= 0 && ox < macroSpan && oz >= 0 && oz < macroSpan) {
            int idx = oz * macroSpan + ox;
            byte state = macroBuilt[idx];
            if (state == UNKNOWN) {
                state = isBuilt((mx << macroShift) + macroHalf, (mz << macroShift) + macroHalf) ? IS_BUILT : NOT_BUILT;
                macroBuilt[idx] = state;
            }
            return state == IS_BUILT;
        }
        return isBuilt((mx << macroShift) + macroHalf, (mz << macroShift) + macroHalf);
    }

    private void setMacroBuilt(int mx, int mz, boolean built) {
        int ox = mx - macroMinX;
        int oz = mz - macroMinZ;
        if (ox >= 0 && ox < macroSpan && oz >= 0 && oz < macroSpan) {
            macroBuilt[oz * macroSpan + ox] = built ? IS_BUILT : NOT_BUILT;
        }
    }

    static int computeLift(int x, int z, double density, int voxel) {
        double t = Math.clamp((density - 0.32) / 0.68, 0.0, 1.0);
        double cluster = smoothNoise(x, z, 9, SALT_CLUSTER);
        double precinct = smoothNoise(x, z, 7, SALT_PRECINCT);
        double wPrecinct = voxel <= 64 ? 0.32 : voxel == 128 ? 0.18 : 0.08;
        double wLot = voxel <= 16 ? 0.14 : voxel == 32 ? 0.07 : 0.0;
        double wCluster = 1.0 - wPrecinct - wLot;
        double skyline = wCluster * cluster + wPrecinct * precinct;
        if (wLot > 0.0) skyline += wLot * smoothNoise(x, z, 5, SALT_LOT);
        double shaped = Math.clamp((skyline - 0.18) / 0.64, 0.0, 1.0);
        double baseLift = 4.0 + 18.0 * t * t;
        double towerLift = (3.0 + 48.0 * t * t) * Math.pow(shaped, 1.3);
        return Math.clamp((int) Math.round(baseLift + towerLift), MIN_LIFT, MAX_LIFT);
    }

    private static byte chooseRoof(int x, int z, int lift) {
        int tier = lift >= 35 ? 8 : lift >= 15 ? 4 : 0;
        double m = 0.65 * smoothNoise(x, z, 7, SALT_MATERIAL)
                + 0.35 * smoothNoise(x, z, 8, SALT_MATERIAL ^ 0xA5A5A5A5A5A5A5A5L);
        double stretched = Math.clamp(0.5 + (m - 0.5) * 2.2, 0.0, 0.999999);
        int variant = Math.clamp((int) (stretched * 4.0), 0, 3);
        return (byte) (1 + tier + variant);
    }

    private static double smoothNoise(int x, int z, int shift, long salt) {
        int gx = x >> shift;
        int gz = z >> shift;
        int size = 1 << shift;
        double fx = (x & (size - 1)) / (double) size;
        double fz = (z & (size - 1)) / (double) size;
        double sx = fx * fx * (3.0 - 2.0 * fx);
        double sz = fz * fz * (3.0 - 2.0 * fz);
        double n00 = hash01(gx, gz, salt);
        double n10 = hash01(gx + 1, gz, salt);
        double n01 = hash01(gx, gz + 1, salt);
        double n11 = hash01(gx + 1, gz + 1, salt);
        double nx0 = n00 + sx * (n10 - n00);
        double nx1 = n01 + sx * (n11 - n01);
        return nx0 + sz * (nx1 - nx0);
    }

    private static double hash01(int gx, int gz, long salt) {
        long h = (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L) ^ salt;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= (h >>> 31);
        return (h >>> 11) * (1.0 / (1L << 53));
    }
}

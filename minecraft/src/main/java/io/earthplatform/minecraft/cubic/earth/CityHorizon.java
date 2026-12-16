package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Deterministic raised city districts for distant far columns (final levels 4–8 and previews 0–8).
 *
 * <p>Uses only {@link EarthGenerator#isWorldCoverBuiltUp(int, int, int)} at the current {@code 1 << level}
 * overview (matching {@code preparePreview}, with no z14 or extra overviews), accepting only dry
 * ESA {@code BUILT_UP} support. Wilderness columns allocate no scratch arrays; urban candidates
 * lazily share a 19x19 sub-grid corner cache and a bounded macro-grid neighborhood cache (Ring-1 at
 * {@code max(32, v)} and Ring-2 at {@code 2 * max(32, v)}) to reject lone pixels and thin highways.
 *
 * <p>V3 ({@code !urban}) retains its smooth continuous skyline lift and roof palette unchanged.
 * V4 ({@code urban}) replaces smooth pale lumps with discrete stepped buildings, muted roof variety,
 * inferred paved street gaps (never growing trees), dense low-rise control, and vertical wall/window
 * facade palettes applied post-surface by {@link CityHorizonFacade}.
 */
public final class CityHorizon {
    private static final int LATTICE = 18;
    private static final int CORNERS = LATTICE + 1;
    private static final byte UNKNOWN = 0, NOT_BUILT = 1, IS_BUILT = 2;

    static final int MIN_LIFT = 4;
    static final int MAX_LIFT = 72;

    // Negative roof ids mark inferred paved street/plaza gaps in V4 (lift == 0, trees suppressed).
    private static final byte PAVED_AVENUE = -1;
    private static final byte PAVED_STREET = -2;

    private static final long SALT_CLUSTER = 0x517CC1B727220A95L;
    private static final long SALT_PRECINCT = 0x94D049BB133111EBL;
    private static final long SALT_LOT = 0xBF58476D1CE4E5B9L;
    private static final long SALT_MATERIAL = 0x6C62272E07BB0142L;

    // V4 discrete urban layout salts (world coordinates only, order-independent).
    private static final long SALT_V4_CBD = 0x243F6A8885A308D3L;
    private static final long SALT_V4_NODE = 0x13198A2E03707344L;
    private static final long SALT_V4_PRECINCT = 0xA4093822299F31D0L;
    private static final long SALT_V4_GRID = 0x082EFA98EC4E6C89L;
    private static final long SALT_V4_BLOCK = 0x452821E638D01377L;
    private static final long SALT_V4_LOT = 0xBE5466CF34E90C6CL;
    private static final long SALT_V4_PAIR = 0xC0AC29B7C97C50DDL;
    private static final long SALT_V4_HEIGHT = 0x3F84D5B5B5470917L;
    private static final long SALT_V4_SPIKE = 0x9216D5D98979FB1BL;
    private static final long SALT_V4_STYLE = 0xD1310BA698DFB5ACL;

    // 1-indexed V3 palettes (0 = not raised): 1..4 low/residential, 5..8 mid-rise, 9..12 downtown.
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

    /** Muted architectural building palettes for V4 (1-indexed: 1..4 low, 5..8 mid, 9..12 high-rise). */
    private record FacadePalette(BlockState roof, BlockState wall, BlockState window, BlockState base) {}

    private static final FacadePalette[] V4_PALETTES = {
        null,
        // Low-rise (1..4)
        new FacadePalette(Blocks.DEEPSLATE_TILES.defaultBlockState(), Blocks.BRICKS.defaultBlockState(),
                Blocks.GRAY_CONCRETE.defaultBlockState(), Blocks.STONE_BRICKS.defaultBlockState()),
        new FacadePalette(Blocks.TERRACOTTA.defaultBlockState(), Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
                Blocks.GRAY_TERRACOTTA.defaultBlockState(), Blocks.MUD_BRICKS.defaultBlockState()),
        new FacadePalette(Blocks.MUD_BRICKS.defaultBlockState(), Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(),
                Blocks.DEEPSLATE_BRICKS.defaultBlockState(), Blocks.ANDESITE.defaultBlockState()),
        new FacadePalette(Blocks.TUFF_BRICKS.defaultBlockState(), Blocks.ANDESITE.defaultBlockState(),
                Blocks.GRAY_CONCRETE.defaultBlockState(), Blocks.STONE_BRICKS.defaultBlockState()),
        // Mid-rise (5..8)
        new FacadePalette(Blocks.DEEPSLATE_BRICKS.defaultBlockState(), Blocks.TERRACOTTA.defaultBlockState(),
                Blocks.GRAY_CONCRETE.defaultBlockState(), Blocks.STONE_BRICKS.defaultBlockState()),
        new FacadePalette(Blocks.POLISHED_ANDESITE.defaultBlockState(), Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
                Blocks.CYAN_TERRACOTTA.defaultBlockState(), Blocks.TUFF_BRICKS.defaultBlockState()),
        new FacadePalette(Blocks.TUFF_BRICKS.defaultBlockState(), Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(),
                Blocks.GRAY_CONCRETE.defaultBlockState(), Blocks.POLISHED_ANDESITE.defaultBlockState()),
        new FacadePalette(Blocks.GRAY_TERRACOTTA.defaultBlockState(), Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(),
                Blocks.DEEPSLATE_TILES.defaultBlockState(), Blocks.ANDESITE.defaultBlockState()),
        // Downtown / High-rise (9..12)
        new FacadePalette(Blocks.GRAY_CONCRETE.defaultBlockState(), Blocks.POLISHED_DEEPSLATE.defaultBlockState(),
                Blocks.CYAN_TERRACOTTA.defaultBlockState(), Blocks.DEEPSLATE_BRICKS.defaultBlockState()),
        new FacadePalette(Blocks.POLISHED_ANDESITE.defaultBlockState(), Blocks.CYAN_TERRACOTTA.defaultBlockState(),
                Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(), Blocks.GRAY_CONCRETE.defaultBlockState()),
        new FacadePalette(Blocks.STONE_BRICKS.defaultBlockState(), Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
                Blocks.GRAY_CONCRETE.defaultBlockState(), Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState()),
        new FacadePalette(Blocks.DEEPSLATE_BRICKS.defaultBlockState(), Blocks.GRAY_CONCRETE.defaultBlockState(),
                Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(), Blocks.POLISHED_ANDESITE.defaultBlockState())
    };

    private static final BlockState AVENUE_TOP = Blocks.GRAY_CONCRETE.defaultBlockState();
    private static final BlockState STREET_TOP = Blocks.ANDESITE.defaultBlockState();
    private static final BlockState STREET_UNDER = Blocks.STONE.defaultBlockState();

    private final EarthGenerator generator;
    private final int level;
    private final int voxel;
    private final int half;
    private final int x0;
    private final int z0;
    private final boolean active;
    private final boolean urban;
    private final boolean cutProjection;

    private final int macroShift;
    private final int macroHalf;
    private final int ringStep;
    private final int macroMinX;
    private final int macroMinZ;
    private final int macroSpan;

    private byte[] roofs;
    private byte[] lifts;
    private int maxInteriorLift;
    private byte[] cornerBuilt;
    private byte[] macroBuilt;

    public CityHorizon(EarthGenerator generator, int level, int cx, int cz) {
        this(generator, level, cx, cz, generator instanceof CityEarthGenerator city && city.urbanCities());
    }

    CityHorizon(EarthGenerator generator, int level, int cx, int cz, boolean urban) {
        this.generator = generator;
        this.level = level;
        this.urban = urban;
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
            int pad = 2 * ringStep;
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

    /** Raises dry qualifying ESA {@code BUILT_UP} cells in-place and remembers their roof/street choice. */
    public void raise(int x, int z, int[] sample) {
        if (!active || sample == null || sample.length < 2) return;
        int slot = latticeSlot(x, z);
        if (slot >= 0) {
            if (roofs != null) roofs[slot] = 0;
            if (lifts != null) lifts[slot] = 0;
        }
        if (sample[1] != SurfaceGenerator.DRY) return;

        int mx = x >> macroShift;
        int mz = z >> macroShift;
        if (level >= 4 && slot >= 0 && macroBuilt != null) {
            if (!macroIsBuilt(mx, mz)) return;
        } else {
            if (!isBuilt(x, z)) return;
        }

        ensureScratch();
        if (level >= 4 && slot >= 0) setMacroBuilt(mx, mz, true);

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
        if (ring1 < 3) return;
        if (ring1 == 3) {
            boolean twoAxes = (e + w) >= 1 && (n + s) >= 1;
            int diag = ne + nw + se + sw;
            boolean nonCollinearDiag = diag >= 2
                    && !(diag == 2 && ((ne == 1 && sw == 1) || (nw == 1 && se == 1)));
            if (!twoAxes && !nonCollinearDiag) return;
        }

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

        if (!urban) {
            int lift = computeLift(x, z, density, voxel);
            sample[0] += lift;
            if (slot >= 0) {
                if (roofs == null) roofs = new byte[LATTICE * LATTICE];
                roofs[slot] = chooseRoof(x, z, lift);
            }
            return;
        }

        // V4 discrete urban skyline: packed as (lift << 8) | (styleByte & 0xFF).
        int packed = evaluateV4(x, z, density, voxel);
        int lift = packed >> 8;
        byte styleCode = (byte) packed;
        sample[0] += lift;
        if (slot >= 0) {
            if (roofs == null) roofs = new byte[LATTICE * LATTICE];
            roofs[slot] = styleCode;
            if (lift > 0) {
                if (lifts == null) lifts = new byte[LATTICE * LATTICE];
                lifts[slot] = (byte) lift;
                int gx = slot % LATTICE;
                int gz = slot / LATTICE;
                if (gx >= 1 && gx <= Far.SIZE && gz >= 1 && gz <= Far.SIZE && lift > maxInteriorLift) {
                    maxInteriorLift = lift;
                }
            }
        }
    }

    /** Returns the remembered roof or paved-gap surface (preserving biome, no trees/scrub), or {@code original}. */
    public Surface surface(int x, int z, int ground, int water, int slope, Surface original) {
        if (original == null || !active || roofs == null || water != SurfaceGenerator.DRY) return original;
        int slot = latticeSlot(x, z);
        if (slot < 0) return original;
        int code = roofs[slot];
        if (!urban) {
            if (code <= 0 || code >= ROOF_TOP.length) return original;
            return new Surface(original.biome(), ROOF_TOP[code], ROOF_UNDER[code], 0, 0, 0, 0, 0, false);
        }
        if (code == PAVED_AVENUE || code == PAVED_STREET) {
            BlockState top = code == PAVED_AVENUE ? AVENUE_TOP : STREET_TOP;
            return new Surface(original.biome(), top, STREET_UNDER, 0, 0, 0, 0, 0, false);
        }
        if (code <= 0 || code >= V4_PALETTES.length) return original;
        FacadePalette p = V4_PALETTES[code];
        return new Surface(original.biome(), p.roof, p.wall, 0, 0, 0, 0, 0, false);
    }

    boolean isUrban() { return urban; }
    boolean hasRaisedBuildings() { return urban && lifts != null && maxInteriorLift > 0; }
    int maxInteriorLift() { return maxInteriorLift; }

    int cellLift(int cx, int cz) {
        if (lifts == null) return 0;
        return lifts[(cz + 1) * LATTICE + (cx + 1)] & 0xFF;
    }

    int cellStyle(int cx, int cz) {
        if (roofs == null) return 0;
        return roofs[(cz + 1) * LATTICE + (cx + 1)];
    }

    /**
     * Vertical facade material for a row strictly below the roof voxel and above natural ground,
     * aligned to natural ground and the column's drop offset.
     */
    static BlockState facadeBlock(int styleId, int lift, int voxel, int row, int firstRow, int lastRow,
                                  long rowBotUnits, long voxelUnits, long groundTopUnits) {
        if (styleId <= 0 || styleId >= V4_PALETTES.length) return null;
        FacadePalette p = V4_PALETTES[styleId];
        // Lowest visible row touching natural ground: podium/base on multi-row facades, wall on 1-row facades.
        if (rowBotUnits <= groundTopUnits) {
            if (lastRow > firstRow) return p.base;
            return lift >= 35 ? p.window : p.wall;
        }
        long midAboveUnits = rowBotUnits + (voxelUnits >> 1) - groundTopUnits;
        if (voxel <= 1) {
            int above = (int) Math.floorDiv(midAboveUnits, Far.DROP_UNIT);
            if (above < 3) return p.base;
            int storey = lift >= 17 ? 4 : 3;
            return Math.floorMod(above, storey) == 0 ? p.wall : p.window;
        }
        int band = (int) Math.floorDiv(midAboveUnits, voxelUnits);
        if (voxel == 2 && band <= 0) return p.base;
        return (band & 1) == 1 ? p.window : p.wall;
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
        return generator.isWorldCoverBuiltUp(x, z, voxel);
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

    // V3 skyline (unchanged) ---------------------------------------------------------------------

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

    // V4 discrete urban skyline ------------------------------------------------------------------

    /**
     * Evaluates a dry qualifying urban cell across LODs by aggregating the same world-aligned 16m lot
     * grid. Returns {@code (lift << 8) | (styleByte & 0xFF)}.
     */
    static int evaluateV4(int x, int z, double density, int voxel) {
        if (voxel <= 16) {
            return evaluateLot(x >> 4, z >> 4, density);
        }
        if (voxel == 32) {
            int px = x >> 5, pz = z >> 5;
            int lx0 = px << 1, lz0 = pz << 1;
            int nx = lx0 >> 5, nz = lz0 >> 5;
            long gridHash = hashBits(nx, nz, SALT_V4_GRID);
            int offX = (int) (gridHash & 7L);
            int offZ = (int) ((gridHash >>> 3) & 7L);
            boolean boulevard = (((px + (offX >> 1)) & 7) == 0) || (((pz + (offZ >> 1)) & 7) == 0);
            int builtCount = 0, sumLift = 0, maxLift = 0, maxStyle = 0, avenueCount = 0;
            for (int oz = 0; oz < 2; oz++) for (int ox = 0; ox < 2; ox++) {
                int p = evaluateLot(lx0 + ox, lz0 + oz, density);
                int l = p >> 8;
                byte sc = (byte) p;
                if (l > 0) {
                    builtCount++;
                    sumLift += l;
                    if (l > maxLift) { maxLift = l; maxStyle = sc; }
                } else if (sc == PAVED_AVENUE) {
                    avenueCount++;
                }
            }
            if (builtCount <= 1 || (boulevard && builtCount == 2)) {
                return (avenueCount > 0 || boulevard ? PAVED_AVENUE : PAVED_STREET) & 0xFF;
            }
            int avg = (sumLift + (builtCount >> 1)) / builtCount;
            int lift = Math.clamp((int) Math.round(0.65 * maxLift + 0.35 * avg), MIN_LIFT, MAX_LIFT);
            if (density < 0.55) lift = Math.min(lift, 14);
            byte style = alignStyleTier(maxStyle, lift);
            return (lift << 8) | (style & 0xFF);
        }
        // L6 (64), L7 (128), L8 (256): sample 4 quadrant lots with non-resonant offsets to align skylines across LODs.
        int q = voxel == 64 ? 16 : voxel == 128 ? 24 : 48;
        int builtCount = 0, sumLift = 0, maxLift = 0, maxStyle = 0, avenueCount = 0;
        for (int oz = -1; oz <= 1; oz += 2) for (int ox = -1; ox <= 1; ox += 2) {
            int p = evaluateLot((x + ox * q) >> 4, (z + oz * q) >> 4, density);
            int l = p >> 8;
            byte sc = (byte) p;
            if (l > 0) {
                builtCount++;
                sumLift += l;
                if (l > maxLift) { maxLift = l; maxStyle = sc; }
            } else if (sc == PAVED_AVENUE) {
                avenueCount++;
            }
        }
        if (builtCount == 0 || (voxel == 64 && builtCount == 1)) {
            return (avenueCount > 0 ? PAVED_AVENUE : PAVED_STREET) & 0xFF;
        }
        // Subtle staggered low-rise block breaks at L6 so distant districts stay broken up without long trenches.
        if (voxel == 64 && maxLift < 24 && builtCount <= 2) {
            if (hash01(x >> 6, z >> 6, SALT_V4_LOT) < 0.22) {
                return PAVED_STREET & 0xFF;
            }
        }
        int avg = (sumLift + (builtCount >> 1)) / builtCount;
        double peakWeight = voxel == 64 ? 0.55 : 0.50;
        int lift = Math.clamp((int) Math.round(peakWeight * maxLift + (1.0 - peakWeight) * avg), MIN_LIFT, MAX_LIFT);
        if (density < 0.55) lift = Math.min(lift, 14);
        byte style = alignStyleTier(maxStyle, lift);
        return (lift << 8) | (style & 0xFF);
    }

    /**
     * Evaluates a single 16m × 16m world lot {@code (lx, lz)}.
     * Returns {@code (lift << 8) | (styleByte & 0xFF)}, where {@code lift == 0} marks a paved street gap.
     */
    private static int evaluateLot(int lx, int lz, double density) {
        // 512m precinct offsets stagger neighborhood street grids so no infinite waffle grid stretches to the horizon.
        int nx = lx >> 5, nz = lz >> 5;
        long gridHash = hashBits(nx, nz, SALT_V4_GRID);
        int offX = (int) (gridHash & 7L);
        int offZ = (int) ((gridHash >>> 3) & 7L);

        int gx = lx + offX;
        int gz = lz + offZ;
        int sx = gx >> 3, sz = gz >> 3;
        int ux = gx & 7, uz = gz & 7;

        // Primary 16m avenues bounding each 128m superblock.
        if (ux == 0 || uz == 0) {
            return PAVED_AVENUE & 0xFF;
        }

        // Secondary internal cross-streets breaking each 128m superblock into 2..4 varied city blocks.
        long sbHash = hashBits(sx, sz, SALT_V4_BLOCK);
        int midX = 3 + (int) Math.floorMod(sbHash, 3L);
        int midZ = 3 + (int) Math.floorMod(sbHash >>> 4, 3L);
        boolean hasCrossX = (sbHash & 0x100L) != 0;
        boolean hasCrossZ = (sbHash & 0x200L) != 0 || !hasCrossX;
        if ((hasCrossX && ux == midX) || (hasCrossZ && uz == midZ)) {
            return PAVED_STREET & 0xFF;
        }

        // Interior courtyard/plaza gaps, more open in sparse settlements.
        double gapRoll = hash01(lx, lz, SALT_V4_LOT);
        double gapChance = density < 0.55 ? 0.06 + 0.20 * Math.clamp((0.55 - density) / 0.25, 0.0, 1.0) : 0.06;
        if (gapRoll < gapChance) {
            return PAVED_STREET & 0xFF;
        }

        // Twin-lot grouping (~40%) mixes 32x16m slab buildings with 16x16m discrete towers/lots.
        boolean horizPair = (sbHash & 0x1000L) != 0;
        int pairX = horizPair ? (lx >> 1) : lx;
        int pairZ = horizPair ? lz : (lz >> 1);
        boolean merged = (hashBits(pairX, pairZ, SALT_V4_PAIR) & 7L) < 3L;
        int bKeyX = merged ? pairX : lx;
        int bKeyZ = merged ? pairZ : lz;
        int wx = (merged && horizPair ? (pairX << 5) + 16 : (lx << 4) + 8);
        int wz = (merged && !horizPair ? (pairZ << 5) + 16 : (lz << 4) + 8);

        double urbanT = Math.clamp((density - 0.30) / 0.70, 0.0, 1.0);
        double cbdMacro = smoothNoise(wx, wz, 10, SALT_V4_CBD);
        double cbdNode = smoothNoise(wx, wz, 8, SALT_V4_NODE);
        double cbdRaw = 0.62 * cbdMacro + 0.38 * cbdNode;
        // Dense low-rise control: only focal CBD peaks rise into towers; broad urban areas stay low/mid-rise.
        double cbdCore = Math.clamp((cbdRaw - 0.54) / 0.24, 0.0, 1.0);
        double coreSupport = Math.clamp((density - 0.62) / 0.30, 0.0, 1.0);
        double highRiseFactor = coreSupport * coreSupport * cbdCore;

        double midNoise = smoothNoise(wx, wz, 7, SALT_V4_PRECINCT);
        double midFactor = urbanT * Math.clamp((midNoise - 0.28) / 0.52, 0.0, 1.0);

        double hRand = hash01(bKeyX, bKeyZ, SALT_V4_HEIGHT);
        double spikeRand = hash01(bKeyX, bKeyZ, SALT_V4_SPIKE);

        double baseH = 4.0 + 6.0 * urbanT + 6.0 * hRand;
        double midH = midFactor * (4.0 + 14.0 * Math.pow(hRand, 1.2));
        double towerSelect = Math.clamp((spikeRand - 0.38) / 0.62, 0.0, 1.0);
        double towerH = highRiseFactor * 46.0 * Math.pow(towerSelect, 1.25);

        int lift = Math.clamp((int) Math.round(baseH + midH + towerH), MIN_LIFT, MAX_LIFT);
        if (density < 0.55) lift = Math.min(lift, 14);

        int tier = lift >= 35 ? 8 : lift >= 17 ? 4 : 0;
        int variant = (int) (hashBits(bKeyX, bKeyZ, SALT_V4_STYLE) & 3L);
        byte style = (byte) (1 + tier + variant);
        return (lift << 8) | (style & 0xFF);
    }

    private static byte alignStyleTier(int styleId, int lift) {
        int variant = styleId > 0 ? (styleId - 1) & 3 : 0;
        int tier = lift >= 35 ? 8 : lift >= 17 ? 4 : 0;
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

    private static long hashBits(int gx, int gz, long salt) {
        long h = (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L) ^ salt;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    private static double hash01(int gx, int gz, long salt) {
        return (hashBits(gx, gz, salt) >>> 11) * (1.0 / (1L << 53));
    }
}

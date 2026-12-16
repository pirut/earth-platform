package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import java.util.*;

import static io.earthplatform.geography.globe.CityTile.EXTENT;
import static io.earthplatform.geography.globe.CityTiles.SIDE;

/**
 * Immutable waterfront and urban surface-cover bitmask over a bounded Earth block rectangle.
 *
 * <p>Fine Mercator queries ({@code width <= 16}) scanline-rasterize into a compact raster mask;
 * coarser LOD queries and non-Mercator projections evaluate spatially binned vector geometry
 * on demand so coarse columns never rasterize fine 1 m samples.
 */
public final class CityWaterfront {
    public static final int OCEAN = 1;
    public static final int LAKE = 2;
    public static final int PIER = 4;
    public static final int GRASS = 8;
    public static final int SAND = 16;
    public static final int POOL = 32;
    public static final int PITCH = 64;
    public static final int PARKING = 128;
    public static final int WATERWAY = 256;
    public static final int WOOD = 512;
    public static final int PARK = 1024;
    public static final int PEDESTRIAN = 2048;
    /** A pedestrian polygon with mapped buildings along its perimeter. */
    public static final int PEDESTRIAN_FRONTAGE = 4096;

    public static final CityWaterfront EMPTY = new CityWaterfront();

    static final int HALO = 12;
    private static final int FINE_RASTER_MAX_WIDTH = 16;
    private static final int TILE_BINS = 16;
    private static final int TILE_BIN_SHIFT = 8; // 4096 / 16 = 256 MVT units per bin
    private static final int TILE_BIN_SIZE = EXTENT / TILE_BINS;
    private static final int TILE_BUFFER = 64;
    private static final int SEG_BIN_SHIFT = 5; // 32 blocks per bin for coarse segment lookup

    private final int minX;
    private final int minZ;
    private final int span;
    private final byte[] bytes;
    private final int[] ints;
    private final GlobeProjection projection;
    private final double worldWidth;
    private final TileSlice[] tiles;
    private final SegmentGrid segments;
    /** Union of every flag that can appear anywhere in this mask, halo included. Conservative for vectors. */
    private final int union;
    /** The polygon share of {@link #union}. */
    private final int tilesUnion;
    /** Per 32-block cell flag union for vector polygons, built on the first rectangular {@link #mayHave} query. */
    private volatile int[] cover;

    private CityWaterfront() {
        this.minX = 0;
        this.minZ = 0;
        this.span = 0;
        this.bytes = null;
        this.ints = null;
        this.projection = null;
        this.worldWidth = 0;
        this.tiles = null;
        this.segments = null;
        this.union = 0;
        this.tilesUnion = 0;
    }

    private CityWaterfront(int minX, int minZ, int span, byte[] bytes) {
        this.minX = minX;
        this.minZ = minZ;
        this.span = span;
        this.bytes = bytes;
        this.ints = null;
        this.projection = null;
        this.worldWidth = 0;
        this.tiles = null;
        this.segments = null;
        this.union = union(bytes);
        this.tilesUnion = 0;
    }

    private CityWaterfront(int minX, int minZ, int span, int[] ints) {
        this.minX = minX;
        this.minZ = minZ;
        this.span = span;
        this.bytes = null;
        this.ints = ints;
        this.projection = null;
        this.worldWidth = 0;
        this.tiles = null;
        this.segments = null;
        this.union = union(ints);
        this.tilesUnion = 0;
    }

    private CityWaterfront(int minX, int minZ, int span, GlobeProjection projection, double worldWidth,
                           TileSlice[] tiles, SegmentGrid segments) {
        this.minX = minX;
        this.minZ = minZ;
        this.span = span;
        this.bytes = null;
        this.ints = null;
        this.projection = projection;
        this.worldWidth = worldWidth;
        this.tiles = tiles;
        this.segments = segments;
        this.tilesUnion = tilesUnion(minX, minZ, span, projection, worldWidth, tiles);
        this.union = tilesUnion | segmentsUnion(segments);
    }

    /**
     * Builds an immutable row-major waterfront mask covering {@code [x, x + width) × [z, z + width)}
     * with {@code (x, z)} at the northwest corner, no halo, and zero outside its bounds.
     */
    public static CityWaterfront raster(int x, int z, int width, int[] flags) {
        if (width < 0 || flags == null || (long) width * width != flags.length)
            throw new IllegalArgumentException("Invalid waterfront raster");
        if (width == 0) return EMPTY;
        int any = 0;
        for (int f : flags) any |= f;
        if (any == 0) return EMPTY;
        if ((any & ~0xFF) == 0) {
            byte[] copy = new byte[flags.length];
            for (int i = 0; i < flags.length; i++) copy[i] = (byte) flags[i];
            return new CityWaterfront(x, z, width, copy);
        }
        return new CityWaterfront(x, z, width, Arrays.copyOf(flags, flags.length));
    }

    public boolean isEmpty() {
        return span == 0;
    }

    /** Whether this mask may contain a pier anywhere in its bounds, including the halo. */
    public boolean mayHavePiers() {
        return (union & PIER) != 0;
    }

    /** Whether any flag in {@code mask} may appear anywhere in this mask, including the halo. Never a false negative. */
    public boolean mayHave(int mask) {
        return (union & mask) != 0;
    }

    /**
     * Whether any flag in {@code mask} may appear at a block centre of {@code [x0, x1) × [z0, z1)}.
     * Never a false negative, so a {@code false} answer proves that every {@link #flags} lookup
     * in the rectangle misses {@code mask}. Vector polygons answer from a coarse cell grid
     * that holds the flags whose geometry can reach each 32-block cell.
     */
    public boolean mayHave(int x0, int z0, int x1, int z1, int mask) {
        if (span == 0 || (union & mask) == 0) return false;
        long lx0 = Math.max((long) x0, minX), lz0 = Math.max((long) z0, minZ);
        long lx1 = Math.min((long) x1, (long) minX + span), lz1 = Math.min((long) z1, (long) minZ + span);
        if (lx0 >= lx1 || lz0 >= lz1) return false;
        if (bytes != null || ints != null) return true;
        if (tiles != null && (tilesUnion & mask) != 0) {
            if (projection != null) return true;
            int[] grid = cover();
            int cols = ((span - 1) >> SEG_BIN_SHIFT) + 1;
            int c0 = (int) (lx0 - minX) >> SEG_BIN_SHIFT, c1 = (int) (lx1 - 1 - minX) >> SEG_BIN_SHIFT;
            int r0 = (int) (lz0 - minZ) >> SEG_BIN_SHIFT, r1 = (int) (lz1 - 1 - minZ) >> SEG_BIN_SHIFT;
            for (int r = r0; r <= r1; r++) {
                for (int c = c0; c <= c1; c++) if ((grid[r * cols + c] & mask) != 0) return true;
            }
        }
        return segments != null && segments.mayHave(minX, minZ, (int) lx0, (int) lz0, (int) lx1, (int) lz1, mask);
    }

    /** Whether any block centre of {@code [x - radius, x + radius] × [z - radius, z + radius]} may carry {@code mask}. */
    public boolean mayHaveNear(int x, int z, int radius, int mask) {
        return mayHave(x - radius, z - radius, x + radius + 1, z + radius + 1, mask);
    }

    private static int union(byte[] flags) {
        int any = 0;
        for (byte flag : flags) any |= flag & 0xFF;
        return any;
    }

    private static int union(int[] flags) {
        int any = 0;
        for (int flag : flags) any |= flag;
        return any;
    }

    private static int segmentsUnion(SegmentGrid segments) {
        int any = 0;
        if (segments != null) {
            for (Segment[] bin : segments.bins) {
                if (bin != null) for (Segment segment : bin) any |= segment.flags;
            }
        }
        return any;
    }

    private static int tilesUnion(int minX, int minZ, int span, GlobeProjection projection,
                                  double worldWidth, TileSlice[] tiles) {
        if (tiles == null) return 0;
        int any = 0;
        for (TileSlice slice : tiles) {
            if (!slice.data.hasAreas) continue;
            if (projection != null) {
                // A non-Mercator query can cross projection cuts and buffered tile edges.
                any |= slice.data.flagMask;
            } else {
                int bx0 = mercatorTileStart(minX, minX + span, slice.tx, worldWidth);
                int bx1 = mercatorTileEnd(bx0, minX + span, slice.tx, worldWidth);
                int bz0 = mercatorTileStart(minZ, minZ + span, slice.ty, worldWidth);
                int bz1 = mercatorTileEnd(bz0, minZ + span, slice.ty, worldWidth);
                if (bx0 < bx1 && bz0 < bz1) {
                    any |= slice.data.flagsIn(
                            mercatorCoord(bx0, slice.tx, worldWidth), mercatorCoord(bx1 - 1, slice.tx, worldWidth),
                            mercatorCoord(bz0, slice.ty, worldWidth), mercatorCoord(bz1 - 1, slice.ty, worldWidth));
                }
            }
        }
        return any;
    }

    /** Bitmask of waterfront flags at the centre {@code (x + 0.5, z + 0.5)} of an Earth block. */
    public int flags(int x, int z) {
        long dx = (long) x - minX, dz = (long) z - minZ;
        if (dx < 0 || dx >= span || dz < 0 || dz >= span) return 0;
        if (bytes != null) return bytes[(int) dz * span + (int) dx] & 0xFF;
        if (ints != null) return ints[(int) dz * span + (int) dx];
        int result = 0;
        if (tiles != null) result |= evalPolygons(x, z, -1, false);
        if (segments != null) result = segments.flags((int) dx, (int) dz, x + 0.5, z + 0.5, result);
        return result;
    }

    /**
     * Whether {@code (flags(x, z) & mask) != 0}, without evaluating polygons or strokes that cannot
     * carry {@code mask} and stopping at the first that does.
     */
    public boolean has(int x, int z, int mask) {
        long dx = (long) x - minX, dz = (long) z - minZ;
        if (dx < 0 || dx >= span || dz < 0 || dz >= span || (union & mask) == 0) return false;
        if (bytes != null) return (bytes[(int) dz * span + (int) dx] & 0xFF & mask) != 0;
        if (ints != null) return (ints[(int) dz * span + (int) dx] & mask) != 0;
        if (tiles != null && (tilesUnion & mask) != 0 && (evalPolygons(x, z, mask, true) & mask) != 0) return true;
        return segments != null && segments.has((int) dx, (int) dz, x + 0.5, z + 0.5, mask);
    }

    static CityWaterfront of(int x, int z, int width, GlobeProjection projection, List<TileSlice> tiles) {
        int minX = x - HALO;
        int minZ = z - HALO;
        int span = width + 2 * HALO;
        List<Segment> collected = collectSegments(minX, minZ, span, tiles);
        boolean anyArea = false;
        for (TileSlice slice : tiles) {
            if (slice.data.hasAreas) {
                anyArea = true;
                break;
            }
        }
        if (!anyArea && collected.isEmpty()) return EMPTY;
        if (projection instanceof MercatorGrid mercator) {
            if (width <= FINE_RASTER_MAX_WIDTH) {
                return rasterizeMercator(minX, minZ, span, mercator, tiles, collected);
            }
            double worldWidth = mercator.worldWidthBlocks();
            List<TileSlice> active = anyArea ? filterMercatorTiles(minX, minZ, span, worldWidth, tiles) : List.of();
            if (active.isEmpty() && collected.isEmpty()) return EMPTY;
            return new CityWaterfront(minX, minZ, span, null, worldWidth,
                    active.isEmpty() ? null : active.toArray(TileSlice[]::new),
                    collected.isEmpty() ? null : new SegmentGrid(minX, minZ, span, collected));
        }
        return new CityWaterfront(minX, minZ, span, projection, 0,
                anyArea ? tiles.toArray(TileSlice[]::new) : null,
                collected.isEmpty() ? null : new SegmentGrid(minX, minZ, span, collected));
    }

    private int evalPolygons(int bx, int bz, int mask, boolean any) {
        if (projection == null) {
            double fx = ((bx + 0.5) / worldWidth + 0.5) * SIDE;
            double fy = ((bz + 0.5) / worldWidth + 0.5) * SIDE;
            int btx = (int) Math.floor(fx);
            int bty = (int) Math.floor(fy);
            double u = (fx - btx) * EXTENT;
            double v = (fy - bty) * EXTENT;
            if (u >= EXTENT) { btx++; u = 0.0; }
            if (v >= EXTENT) { bty++; v = 0.0; }
            for (TileSlice slice : tiles) {
                if (slice.tx == btx && slice.ty == bty) return slice.data.flagsAt(u, v, mask, any);
            }
            return 0;
        }
        GeoPoint p = projection.tryGeographic(bx + 0.5, bz + 0.5);
        if (p == null || Math.abs(p.latitude()) > MercatorGrid.MAX_LATITUDE) return 0;
        double fx = (p.longitude() + 180.0) * SIDE / 360.0;
        double fy = (0.5 - Math.log(Math.tan(Math.PI / 4.0 + Math.toRadians(p.latitude()) / 2.0)) / (2.0 * Math.PI)) * SIDE;
        int btx = (int) Math.floor(fx);
        int bty = (int) Math.floor(fy);
        double u = (fx - btx) * EXTENT;
        double v = (fy - bty) * EXTENT;
        if (u >= EXTENT) { btx++; u = 0.0; }
        if (v >= EXTENT) { bty++; v = 0.0; }
        btx = Math.floorMod(btx, SIDE);
        if (bty < 0 || bty >= SIDE) return 0;
        for (TileSlice slice : tiles) {
            if (Math.floorMod(slice.tx, SIDE) == btx && slice.ty == bty) return slice.data.flagsAt(u, v, mask, any);
        }
        // Fallback only when a rotated non-Mercator tile corner was not visited by the query loop:
        // check any loaded neighbour whose MVT buffer covers this point, with zero extra downloads.
        int fallback = 0;
        for (TileSlice slice : tiles) {
            if (!slice.data.hasAreas) continue;
            int dtx = Math.floorMod(btx - Math.floorMod(slice.tx, SIDE) + SIDE / 2, SIDE) - SIDE / 2;
            int dty = bty - slice.ty;
            if (Math.abs(dtx) <= 1 && Math.abs(dty) <= 1) {
                double lu = u + dtx * (double) EXTENT;
                double lv = v + dty * (double) EXTENT;
                if (lu >= -TILE_BUFFER && lu < EXTENT + TILE_BUFFER && lv >= -TILE_BUFFER && lv < EXTENT + TILE_BUFFER) {
                    fallback |= slice.data.flagsAt(lu, lv, mask, any);
                    if (any && (fallback & mask) != 0) return fallback;
                }
            }
        }
        return fallback;
    }

    private static List<TileSlice> filterMercatorTiles(int minX, int minZ, int span, double worldWidth,
                                                       List<TileSlice> tiles) {
        List<TileSlice> active = new ArrayList<>(tiles.size());
        for (TileSlice slice : tiles) {
            if (!slice.data.hasAreas) continue;
            int bx0 = mercatorTileStart(minX, minX + span, slice.tx, worldWidth);
            int bx1 = mercatorTileEnd(bx0, minX + span, slice.tx, worldWidth);
            if (bx0 >= bx1) continue;
            int bz0 = mercatorTileStart(minZ, minZ + span, slice.ty, worldWidth);
            int bz1 = mercatorTileEnd(bz0, minZ + span, slice.ty, worldWidth);
            if (bz0 >= bz1) continue;
            double uMin = mercatorCoord(bx0, slice.tx, worldWidth);
            double uMax = mercatorCoord(bx1 - 1, slice.tx, worldWidth);
            double vMin = mercatorCoord(bz0, slice.ty, worldWidth);
            double vMax = mercatorCoord(bz1 - 1, slice.ty, worldWidth);
            if (slice.data.intersects(uMin, uMax, vMin, vMax)) active.add(slice);
        }
        return active;
    }

    private static CityWaterfront rasterizeMercator(int minX, int minZ, int span, MercatorGrid mercator,
                                                    List<TileSlice> tiles, List<Segment> segments) {
        int[] mask = new int[span * span];
        double worldWidth = mercator.worldWidthBlocks();
        double tileBlocks = worldWidth / SIDE;
        double unitBlocks = tileBlocks / EXTENT;
        double[] crossings = new double[32];

        for (TileSlice slice : tiles) {
            if (!slice.data.hasAreas) continue;
            int bx0 = mercatorTileStart(minX, minX + span, slice.tx, worldWidth);
            int bx1 = mercatorTileEnd(bx0, minX + span, slice.tx, worldWidth);
            if (bx0 >= bx1) continue;
            int bz0 = mercatorTileStart(minZ, minZ + span, slice.ty, worldWidth);
            int bz1 = mercatorTileEnd(bz0, minZ + span, slice.ty, worldWidth);
            if (bz0 >= bz1) continue;

            double uMin = mercatorCoord(bx0, slice.tx, worldWidth);
            double uMax = mercatorCoord(bx1 - 1, slice.tx, worldWidth);
            double vMin = mercatorCoord(bz0, slice.ty, worldWidth);
            double vMax = mercatorCoord(bz1 - 1, slice.ty, worldWidth);

            int bu0 = Math.clamp((int) Math.floor(uMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bu1 = Math.clamp((int) Math.floor(uMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv0 = Math.clamp((int) Math.floor(vMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv1 = Math.clamp((int) Math.floor(vMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);

            BitSet visited = (bu0 == bu1 && bv0 == bv1) ? null : new BitSet(slice.data.areaCount);
            double tileLeft = (slice.tx - 0.5 * SIDE) * tileBlocks;

            for (int bv = bv0; bv <= bv1; bv++) {
                for (int bu = bu0; bu <= bu1; bu++) {
                    AreaShape[] list = slice.data.bins[bv * TILE_BINS + bu];
                    if (list == null) continue;
                    for (AreaShape shape : list) {
                        if (visited != null) {
                            if (visited.get(shape.id)) continue;
                            visited.set(shape.id);
                        }
                        if (shape.maxU <= uMin || shape.minU > uMax || shape.maxV <= vMin || shape.minV > vMax) continue;
                        int flagBits = shape.flags;
                        for (int bz = bz0; bz < bz1; bz++) {
                            double v = mercatorCoord(bz, slice.ty, worldWidth);
                            if (v < shape.minV || v >= shape.maxV) continue;
                            int n = 0;
                            for (int[] ring : shape.rings) {
                                for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                                    int ax = ring[j], ay = ring[j + 1];
                                    int bx = ring[i], by = ring[i + 1];
                                    if ((ay <= v) != (by <= v)) {
                                        if (ay > by) {
                                            int tx = ax; ax = bx; bx = tx;
                                            int ty = ay; ay = by; by = ty;
                                        }
                                        double ix = ax + (v - ay) * (double) (bx - ax) / (by - ay);
                                        if (n == crossings.length) crossings = Arrays.copyOf(crossings, n * 2);
                                        crossings[n++] = ix;
                                    }
                                }
                            }
                            if (n < 2) continue;
                            sortCrossings(crossings, n);
                            int row = (bz - minZ) * span;
                            for (int k = 0; k + 1 < n; k += 2) {
                                double iuStart = crossings[k];
                                double iuEnd = crossings[k + 1];
                                if (iuEnd <= uMin || iuStart > uMax || iuStart >= iuEnd) continue;
                                int start = clampIndex(Math.ceil(tileLeft + iuStart * unitBlocks - 0.5), bx0, bx1);
                                while (start > bx0 && mercatorCoord(start - 1, slice.tx, worldWidth) >= iuStart) start--;
                                while (start < bx1 && mercatorCoord(start, slice.tx, worldWidth) < iuStart) start++;
                                int end = clampIndex(Math.ceil(tileLeft + iuEnd * unitBlocks - 0.5), start, bx1);
                                while (end > start && mercatorCoord(end - 1, slice.tx, worldWidth) >= iuEnd) end--;
                                while (end < bx1 && mercatorCoord(end, slice.tx, worldWidth) < iuEnd) end++;
                                for (int bx = start; bx < end; bx++) {
                                    mask[row + (bx - minX)] |= flagBits;
                                }
                            }
                        }
                    }
                }
            }
        }

        for (Segment s : segments) {
            int sx0 = clampIndex(Math.ceil(s.minX - 0.5), minX, minX + span);
            int sx1 = clampIndex(Math.floor(s.maxX - 0.5) + 1.0, sx0, minX + span);
            int sz0 = clampIndex(Math.ceil(s.minZ - 0.5), minZ, minZ + span);
            int sz1 = clampIndex(Math.floor(s.maxZ - 0.5) + 1.0, sz0, minZ + span);
            int flagBits = s.flags;
            for (int bz = sz0; bz < sz1; bz++) {
                double pz = bz + 0.5;
                int row = (bz - minZ) * span;
                for (int bx = sx0; bx < sx1; bx++) {
                    if (s.contains(bx + 0.5, pz)) mask[row + (bx - minX)] |= flagBits;
                }
            }
        }

        for (int b : mask) {
            if (b != 0) return raster(minX, minZ, span, mask);
        }
        return EMPTY;
    }

    private int[] cover() {
        int[] grid = cover;
        if (grid == null) {
            // Idempotent and race-benign: every thread builds the same grid from immutable inputs.
            grid = buildCover();
            cover = grid;
        }
        return grid;
    }

    /**
     * Conservative per-cell flag union of the active Mercator polygons. A shape marks a cell when
     * one of its edges comes within two blocks of it, or when the cell holds no edge at all and its
     * centre block lies inside the shape, because a rectangle that no boundary touches is wholly in
     * or wholly out. The grid is cols × cols ints, never a block raster.
     */
    private int[] buildCover() {
        int cols = ((span - 1) >> SEG_BIN_SHIFT) + 1;
        int[] grid = new int[cols * cols];
        double tileBlocks = worldWidth / SIDE;
        double unitBlocks = tileBlocks / EXTENT;
        for (TileSlice slice : tiles) {
            if (!slice.data.hasAreas) continue;
            int bx0 = mercatorTileStart(minX, minX + span, slice.tx, worldWidth);
            int bx1 = mercatorTileEnd(bx0, minX + span, slice.tx, worldWidth);
            if (bx0 >= bx1) continue;
            int bz0 = mercatorTileStart(minZ, minZ + span, slice.ty, worldWidth);
            int bz1 = mercatorTileEnd(bz0, minZ + span, slice.ty, worldWidth);
            if (bz0 >= bz1) continue;
            double uMin = mercatorCoord(bx0, slice.tx, worldWidth);
            double uMax = mercatorCoord(bx1 - 1, slice.tx, worldWidth);
            double vMin = mercatorCoord(bz0, slice.ty, worldWidth);
            double vMax = mercatorCoord(bz1 - 1, slice.ty, worldWidth);
            int bu0 = Math.clamp((int) Math.floor(uMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bu1 = Math.clamp((int) Math.floor(uMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv0 = Math.clamp((int) Math.floor(vMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv1 = Math.clamp((int) Math.floor(vMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            BitSet visited = new BitSet(slice.data.areaCount);
            // Block-index coordinates of tile unit 0; block b sits at integer value b.
            double originX = (slice.tx - 0.5 * SIDE) * tileBlocks - 0.5;
            double originZ = (slice.ty - 0.5 * SIDE) * tileBlocks - 0.5;
            for (int bv = bv0; bv <= bv1; bv++) {
                for (int bu = bu0; bu <= bu1; bu++) {
                    AreaShape[] list = slice.data.bins[bv * TILE_BINS + bu];
                    if (list == null) continue;
                    for (AreaShape shape : list) {
                        if (visited.get(shape.id)) continue;
                        visited.set(shape.id);
                        if (shape.maxU <= uMin || shape.minU > uMax || shape.maxV <= vMin || shape.minV > vMax) continue;
                        coverShape(grid, cols, slice, shape, bx0, bx1, bz0, bz1, originX, originZ, unitBlocks);
                    }
                }
            }
        }
        return grid;
    }

    private void coverShape(int[] grid, int cols, TileSlice slice, AreaShape shape,
                            int bx0, int bx1, int bz0, int bz1,
                            double originX, double originZ, double unitBlocks) {
        // Block range of the shape, two blocks wider than its bounds, inside this tile and the window.
        int x0 = (int) Math.max(Math.floor(originX + shape.minU * unitBlocks) - 2, Math.max(bx0, minX));
        int x1 = (int) Math.min(Math.ceil(originX + shape.maxU * unitBlocks) + 2, Math.min(bx1, minX + span) - 1);
        int z0 = (int) Math.max(Math.floor(originZ + shape.minV * unitBlocks) - 2, Math.max(bz0, minZ));
        int z1 = (int) Math.min(Math.ceil(originZ + shape.maxV * unitBlocks) + 2, Math.min(bz1, minZ + span) - 1);
        if (x0 > x1 || z0 > z1) return;
        int c0 = (x0 - minX) >> SEG_BIN_SHIFT, c1 = (x1 - minX) >> SEG_BIN_SHIFT;
        int r0 = (z0 - minZ) >> SEG_BIN_SHIFT, r1 = (z1 - minZ) >> SEG_BIN_SHIFT;
        int width = c1 - c0 + 1, height = r1 - r0 + 1;
        if (width * height <= 4) {
            for (int r = r0; r <= r1; r++) for (int c = c0; c <= c1; c++) grid[r * cols + c] |= shape.flags;
            return;
        }
        boolean[] touched = new boolean[width * height];
        for (int[] ring : shape.rings) {
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                double ax = originX + ring[j] * unitBlocks, az = originZ + ring[j + 1] * unitBlocks;
                double bx = originX + ring[i] * unitBlocks, bz = originZ + ring[i + 1] * unitBlocks;
                // Pieces at most 16 blocks long, each marked by its bounding box plus two blocks.
                int pieces = Math.max(1, (int) Math.ceil(Math.max(Math.abs(bx - ax), Math.abs(bz - az)) / 16.0));
                double px = ax, pz = az;
                for (int k = 1; k <= pieces; k++) {
                    double qx = k == pieces ? bx : ax + (bx - ax) * k / pieces;
                    double qz = k == pieces ? bz : az + (bz - az) * k / pieces;
                    long ex0 = (long) Math.floor(Math.min(px, qx) - 2), ex1 = (long) Math.ceil(Math.max(px, qx) + 2);
                    long ez0 = (long) Math.floor(Math.min(pz, qz) - 2), ez1 = (long) Math.ceil(Math.max(pz, qz) + 2);
                    px = qx;
                    pz = qz;
                    if (ex1 < x0 || ex0 > x1 || ez1 < z0 || ez0 > z1) continue;
                    int tc0 = (int) (Math.max(ex0, x0) - minX) >> SEG_BIN_SHIFT, tc1 = (int) (Math.min(ex1, x1) - minX) >> SEG_BIN_SHIFT;
                    int tr0 = (int) (Math.max(ez0, z0) - minZ) >> SEG_BIN_SHIFT, tr1 = (int) (Math.min(ez1, z1) - minZ) >> SEG_BIN_SHIFT;
                    for (int r = tr0; r <= tr1; r++) {
                        for (int c = tc0; c <= tc1; c++) touched[(r - r0) * width + (c - c0)] = true;
                    }
                }
            }
        }
        for (int r = r0; r <= r1; r++) {
            for (int c = c0; c <= c1; c++) {
                int idx = r * cols + c;
                if (touched[(r - r0) * width + (c - c0)]) {
                    grid[idx] |= shape.flags;
                    continue;
                }
                if ((grid[idx] & shape.flags) == shape.flags) continue;
                // No edge reaches this cell: one block of the cell and tile decides all of them.
                int lx0 = Math.max(x0, minX + (c << SEG_BIN_SHIFT)), lx1 = Math.min(x1, minX + ((c + 1) << SEG_BIN_SHIFT) - 1);
                int lz0 = Math.max(z0, minZ + (r << SEG_BIN_SHIFT)), lz1 = Math.min(z1, minZ + ((r + 1) << SEG_BIN_SHIFT) - 1);
                if (lx0 > lx1 || lz0 > lz1) continue;
                double u = mercatorCoord((lx0 + lx1) >> 1, slice.tx, worldWidth);
                double v = mercatorCoord((lz0 + lz1) >> 1, slice.ty, worldWidth);
                if (u < shape.minU || u >= shape.maxU || v < shape.minV || v >= shape.maxV) continue;
                if (shape.contains(u, v)) grid[idx] |= shape.flags;
            }
        }
    }

    private static List<Segment> collectSegments(int minX, int minZ, int span, List<TileSlice> tiles) {
        List<Segment> out = null;
        Set<Segment> seen = null;
        double qMinX = minX + 0.5, qMaxX = minX + span - 0.5;
        double qMinZ = minZ + 0.5, qMaxZ = minZ + span - 0.5;
        int c0 = Math.floorDiv(minX, 64), c1 = Math.floorDiv(minX + span - 1, 64);
        int r0 = Math.floorDiv(minZ, 64), r1 = Math.floorDiv(minZ + span - 1, 64);
        for (TileSlice slice : tiles) {
            if (slice.data.lineBins.isEmpty()) continue;
            for (int i = c0; i <= c1; i++) {
                for (int j = r0; j <= r1; j++) {
                    List<Segment> bin = slice.data.lineBins.get(cellKey(i, j));
                    if (bin == null) continue;
                    for (Segment s : bin) {
                        if (s.maxX < qMinX || s.minX > qMaxX || s.maxZ < qMinZ || s.minZ > qMaxZ) continue;
                        if (seen == null) {
                            seen = Collections.newSetFromMap(new IdentityHashMap<>());
                            out = new ArrayList<>();
                        }
                        if (seen.add(s)) out.add(s);
                    }
                }
            }
        }
        return out == null ? List.of() : out;
    }

    private static int mercatorTile(int b, double worldWidth) {
        double f = ((b + 0.5) / worldWidth + 0.5) * SIDE;
        int t = (int) Math.floor(f);
        if ((f - t) * EXTENT >= EXTENT) t++;
        return t;
    }

    private static double mercatorCoord(int b, int t, double worldWidth) {
        double f = ((b + 0.5) / worldWidth + 0.5) * SIDE;
        double c = (f - t) * EXTENT;
        return c < 0.0 ? 0.0 : c;
    }

    private static int mercatorTileStart(int lo, int hi, int target, double worldWidth) {
        if (lo >= hi) return hi;
        int first = mercatorTile(lo, worldWidth);
        if (first > target) return hi;
        if (first == target) return lo;
        if (mercatorTile(hi - 1, worldWidth) < target) return hi;
        int a = lo, b = hi;
        while (a < b) {
            int mid = a + ((b - a) >>> 1);
            if (mercatorTile(mid, worldWidth) < target) a = mid + 1;
            else b = mid;
        }
        return a;
    }

    private static int mercatorTileEnd(int start, int hi, int target, double worldWidth) {
        if (start >= hi) return start;
        if (mercatorTile(hi - 1, worldWidth) == target) return hi;
        int a = start, b = hi;
        while (a < b) {
            int mid = a + ((b - a) >>> 1);
            if (mercatorTile(mid, worldWidth) <= target) a = mid + 1;
            else b = mid;
        }
        return a;
    }

    private static int clampIndex(double value, int lo, int hi) {
        if (value <= lo) return lo;
        if (value >= hi) return hi;
        return (int) value;
    }

    private static void sortCrossings(double[] values, int n) {
        if (n == 2) {
            if (values[0] > values[1]) {
                double t = values[0]; values[0] = values[1]; values[1] = t;
            }
            return;
        }
        if (n <= 16) {
            for (int i = 1; i < n; i++) {
                double key = values[i];
                int j = i - 1;
                while (j >= 0 && values[j] > key) {
                    values[j + 1] = values[j];
                    j--;
                }
                values[j + 1] = key;
            }
            return;
        }
        Arrays.sort(values, 0, n);
    }

    private static boolean containsHalfOpen(List<int[]> rings, double u, double v) {
        boolean inside = false;
        for (int[] ring : rings) {
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                int ax = ring[j], ay = ring[j + 1];
                int bx = ring[i], by = ring[i + 1];
                if ((ay <= v) != (by <= v)) {
                    if (ay > by) {
                        int tx = ax; ax = bx; bx = tx;
                        int ty = ay; ay = by; by = ty;
                    }
                    double ix = ax + (v - ay) * (double) (bx - ax) / (by - ay);
                    if (u < ix) inside = !inside;
                }
            }
        }
        return inside;
    }

    private static long cellKey(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    record TileSlice(int tx, int ty, TileData data) {}

    private static final class AreaShape {
        final int id;
        final List<int[]> rings;
        final int flags;
        final int minU, maxU, minV, maxV;
        /** Null for small shapes, which scan their rings directly. */
        private final EdgeIndex index;

        AreaShape(int id, List<int[]> rings, int flags, int minU, int maxU, int minV, int maxV) {
            this.id = id;
            this.rings = rings;
            this.flags = flags;
            this.minU = minU;
            this.maxU = maxU;
            this.minV = minV;
            this.maxV = maxV;
            this.index = EdgeIndex.of(rings, minV, maxV);
        }

        /** Even-odd containment, bit-identical to {@link CityWaterfront#containsHalfOpen} over all rings. */
        boolean contains(double u, double v) {
            return index != null ? index.contains(u, v) : containsHalfOpen(rings, u, v);
        }
    }

    /**
     * Crossing edges of one shape grouped into horizontal bands of v. A scanline at {@code v} only
     * meets edges whose y range holds it, and those are all in one band, so a lookup tests a small
     * share of a long coastline while running the same arithmetic as {@link #containsHalfOpen}.
     */
    private static final class EdgeIndex {
        private static final int MIN_EDGES = 24;
        private static final int MAX_BANDS = 128;
        private final int[] edges;   // ax, ay, bx, by with ay < by
        private final int[] start;   // band -> first slot in order
        private final int[] order;   // edge numbers, grouped by band
        private final int minV;
        private final double scale;
        private final int last;

        private EdgeIndex(int[] edges, int[] start, int[] order, int minV, double scale, int bands) {
            this.edges = edges;
            this.start = start;
            this.order = order;
            this.minV = minV;
            this.scale = scale;
            this.last = bands - 1;
        }

        static EdgeIndex of(List<int[]> rings, int minV, int maxV) {
            int total = 0;
            for (int[] ring : rings) total += ring.length / 2;
            if (total < MIN_EDGES || maxV <= minV) return null;
            int bands = Math.clamp(total / 4, 2, MAX_BANDS);
            double scale = bands / (double) ((long) maxV - minV);
            int[] edges = new int[total * 4];
            int n = 0;
            int[] counts = new int[bands + 1];
            for (int[] ring : rings) {
                for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                    int ax = ring[j], ay = ring[j + 1];
                    int bx = ring[i], by = ring[i + 1];
                    if (ay == by) continue; // Never straddles a scanline.
                    if (ay > by) {
                        int tx = ax; ax = bx; bx = tx;
                        int ty = ay; ay = by; by = ty;
                    }
                    edges[n * 4] = ax;
                    edges[n * 4 + 1] = ay;
                    edges[n * 4 + 2] = bx;
                    edges[n * 4 + 3] = by;
                    for (int b = band(ay, minV, scale, bands - 1), e = band(by, minV, scale, bands - 1); b <= e; b++) counts[b + 1]++;
                    n++;
                }
            }
            for (int b = 0; b < bands; b++) counts[b + 1] += counts[b];
            int[] fill = Arrays.copyOf(counts, bands);
            int[] order = new int[counts[bands]];
            for (int k = 0; k < n; k++) {
                for (int b = band(edges[k * 4 + 1], minV, scale, bands - 1), e = band(edges[k * 4 + 3], minV, scale, bands - 1); b <= e; b++) {
                    order[fill[b]++] = k;
                }
            }
            return new EdgeIndex(Arrays.copyOf(edges, n * 4), counts, order, minV, scale, bands);
        }

        /** Monotone in v, so an edge covering [ay, by) is in every band from band(ay) to band(by). */
        private static int band(double v, int minV, double scale, int last) {
            int b = (int) ((v - minV) * scale);
            return b < 0 ? 0 : Math.min(b, last);
        }

        boolean contains(double u, double v) {
            int b = band(v, minV, scale, last);
            boolean inside = false;
            for (int k = start[b], end = start[b + 1]; k < end; k++) {
                int e = order[k] * 4;
                int ax = edges[e], ay = edges[e + 1], bx = edges[e + 2], by = edges[e + 3];
                if ((ay <= v) != (by <= v)) {
                    double ix = ax + (v - ay) * (double) (bx - ax) / (by - ay);
                    if (u < ix) inside = !inside;
                }
            }
            return inside;
        }
    }

    static final class Segment {
        final double x0, z0, x1, z1, radius, radius2;
        final double minX, maxX, minZ, maxZ;
        final int flags;

        Segment(double x0, double z0, double x1, double z1, double radius, int flags) {
            this.x0 = x0;
            this.z0 = z0;
            this.x1 = x1;
            this.z1 = z1;
            this.radius = radius;
            this.radius2 = radius * radius;
            this.minX = Math.min(x0, x1) - radius;
            this.maxX = Math.max(x0, x1) + radius;
            this.minZ = Math.min(z0, z1) - radius;
            this.maxZ = Math.max(z0, z1) + radius;
            this.flags = flags;
        }

        boolean contains(double px, double pz) {
            if (px < minX || px > maxX || pz < minZ || pz > maxZ) return false;
            double dx = x1 - x0, dz = z1 - z0;
            double len2 = dx * dx + dz * dz;
            double t = len2 > 0.0 ? Math.clamp(((px - x0) * dx + (pz - z0) * dz) / len2, 0.0, 1.0) : 0.0;
            double cx = x0 + t * dx - px, cz = z0 + t * dz - pz;
            return cx * cx + cz * cz <= radius2;
        }
    }

    private static final class SegmentGrid {
        final int cols;
        final Segment[][] bins;

        SegmentGrid(int minX, int minZ, int span, List<Segment> segments) {
            this.cols = ((span - 1) >> SEG_BIN_SHIFT) + 1;
            int total = cols * cols;
            @SuppressWarnings("unchecked")
            List<Segment>[] lists = new List[total];
            for (Segment s : segments) {
                int bx0 = clampIndex(Math.ceil(s.minX - 0.5), minX, minX + span);
                int bx1 = clampIndex(Math.floor(s.maxX - 0.5) + 1.0, bx0, minX + span);
                int bz0 = clampIndex(Math.ceil(s.minZ - 0.5), minZ, minZ + span);
                int bz1 = clampIndex(Math.floor(s.maxZ - 0.5) + 1.0, bz0, minZ + span);
                if (bx0 >= bx1 || bz0 >= bz1) continue;
                int c0 = (bx0 - minX) >> SEG_BIN_SHIFT, c1 = (bx1 - 1 - minX) >> SEG_BIN_SHIFT;
                int r0 = (bz0 - minZ) >> SEG_BIN_SHIFT, r1 = (bz1 - 1 - minZ) >> SEG_BIN_SHIFT;
                for (int r = r0; r <= r1; r++) {
                    for (int c = c0; c <= c1; c++) {
                        int idx = r * cols + c;
                        if (lists[idx] == null) lists[idx] = new ArrayList<>(4);
                        lists[idx].add(s);
                    }
                }
            }
            this.bins = new Segment[total][];
            for (int i = 0; i < total; i++) {
                if (lists[i] != null) this.bins[i] = lists[i].toArray(Segment[]::new);
            }
        }

        boolean has(int dx, int dz, double px, double pz, int mask) {
            Segment[] list = bins[(dz >> SEG_BIN_SHIFT) * cols + (dx >> SEG_BIN_SHIFT)];
            if (list == null) return false;
            for (Segment s : list) {
                if ((s.flags & mask) != 0 && s.contains(px, pz)) return true;
            }
            return false;
        }

        /** Whether a segment carrying {@code mask} is binned in a cell of block rectangle {@code [x0, x1) × [z0, z1)}. */
        boolean mayHave(int minX, int minZ, int x0, int z0, int x1, int z1, int mask) {
            int c0 = (x0 - minX) >> SEG_BIN_SHIFT, c1 = (x1 - 1 - minX) >> SEG_BIN_SHIFT;
            int r0 = (z0 - minZ) >> SEG_BIN_SHIFT, r1 = (z1 - 1 - minZ) >> SEG_BIN_SHIFT;
            for (int r = r0; r <= r1; r++) {
                for (int c = c0; c <= c1; c++) {
                    Segment[] list = bins[r * cols + c];
                    if (list == null) continue;
                    for (Segment s : list) {
                        if ((s.flags & mask) != 0 && s.maxX >= x0 && s.minX <= x1 && s.maxZ >= z0 && s.minZ <= z1) return true;
                    }
                }
            }
            return false;
        }

        int flags(int dx, int dz, double px, double pz, int result) {
            Segment[] list = bins[(dz >> SEG_BIN_SHIFT) * cols + (dx >> SEG_BIN_SHIFT)];
            if (list == null) return result;
            for (Segment s : list) {
                if ((result & s.flags) == s.flags) continue;
                if (s.contains(px, pz)) result |= s.flags;
            }
            return result;
        }
    }

    /** Per-tile spatial index cached lazily on {@code CitySource.Index}. */
    static final class TileData {
        static final TileData EMPTY = new TileData(false, 0, null, null, 0, Map.of());
        final boolean hasAreas;
        final int areaCount;
        final AreaShape[][] bins;
        /** Union of the flags of the shapes in each bin. */
        final int[] binFlags;
        /** Union of the flags of every shape in the tile. */
        final int flagMask;
        final Map<Long, List<Segment>> lineBins;

        private TileData(boolean hasAreas, int areaCount, AreaShape[][] bins, int[] binFlags, int flagMask,
                         Map<Long, List<Segment>> lineBins) {
            this.hasAreas = hasAreas;
            this.areaCount = areaCount;
            this.bins = bins;
            this.binFlags = binFlags;
            this.flagMask = flagMask;
            this.lineBins = lineBins;
        }

        boolean isEmpty() {
            return !hasAreas && lineBins.isEmpty();
        }

        static TileData of(List<CityTile.Area> areas, List<Segment> segments) {
            @SuppressWarnings("unchecked")
            List<AreaShape>[] tempBins = areas.isEmpty() ? null : new List[TILE_BINS * TILE_BINS];
            int count = 0;
            if (!areas.isEmpty()) {
                for (CityTile.Area a : areas) {
                    int minU = Integer.MAX_VALUE, maxU = Integer.MIN_VALUE;
                    int minV = Integer.MAX_VALUE, maxV = Integer.MIN_VALUE;
                    for (int[] ring : a.rings()) {
                        for (int i = 0; i < ring.length; i += 2) {
                            int u = ring[i], v = ring[i + 1];
                            if (u < minU) minU = u;
                            if (u > maxU) maxU = u;
                            if (v < minV) minV = v;
                            if (v > maxV) maxV = v;
                        }
                    }
                    if (minU >= maxU || minV >= maxV) continue;
                    if (maxU <= -TILE_BUFFER || minU >= EXTENT + TILE_BUFFER
                            || maxV <= -TILE_BUFFER || minV >= EXTENT + TILE_BUFFER) continue;
                    AreaShape shape = new AreaShape(count++, a.rings(), a.flags(), minU, maxU, minV, maxV);
                    int bu0 = Math.clamp(minU >> TILE_BIN_SHIFT, 0, TILE_BINS - 1);
                    int bu1 = Math.clamp((maxU - 1) >> TILE_BIN_SHIFT, 0, TILE_BINS - 1);
                    int bv0 = Math.clamp(minV >> TILE_BIN_SHIFT, 0, TILE_BINS - 1);
                    int bv1 = Math.clamp((maxV - 1) >> TILE_BIN_SHIFT, 0, TILE_BINS - 1);
                    for (int bv = bv0; bv <= bv1; bv++) {
                        for (int bu = bu0; bu <= bu1; bu++) {
                            int idx = bv * TILE_BINS + bu;
                            if (tempBins[idx] == null) tempBins[idx] = new ArrayList<>(4);
                            tempBins[idx].add(shape);
                        }
                    }
                }
            }
            AreaShape[][] frozenBins = null;
            int[] binFlags = null;
            int flagMask = 0;
            if (count > 0) {
                frozenBins = new AreaShape[TILE_BINS * TILE_BINS][];
                binFlags = new int[TILE_BINS * TILE_BINS];
                for (int i = 0; i < frozenBins.length; i++) {
                    if (tempBins[i] == null) continue;
                    frozenBins[i] = tempBins[i].toArray(AreaShape[]::new);
                    for (AreaShape shape : frozenBins[i]) binFlags[i] |= shape.flags;
                    flagMask |= binFlags[i];
                }
            }

            Map<Long, List<Segment>> lineBins = segments.isEmpty() ? Map.of() : new HashMap<>();
            for (Segment s : segments) {
                int steps = Math.max(1, (int) Math.ceil(Math.max(Math.abs(s.x1 - s.x0), Math.abs(s.z1 - s.z0)) / 64.0));
                for (int a = 0; a < steps; a++) {
                    double px = s.x0 + (s.x1 - s.x0) * a / steps;
                    double pz = s.z0 + (s.z1 - s.z0) * a / steps;
                    double qx = s.x0 + (s.x1 - s.x0) * (a + 1) / steps;
                    double qz = s.z0 + (s.z1 - s.z0) * (a + 1) / steps;
                    int c0 = (int) Math.floor((Math.min(px, qx) - s.radius) / 64.0);
                    int c1 = (int) Math.floor((Math.max(px, qx) + s.radius) / 64.0);
                    int r0 = (int) Math.floor((Math.min(pz, qz) - s.radius) / 64.0);
                    int r1 = (int) Math.floor((Math.max(pz, qz) + s.radius) / 64.0);
                    for (int i = c0; i <= c1; i++) {
                        for (int j = r0; j <= r1; j++) {
                            lineBins.computeIfAbsent(cellKey(i, j), k -> new ArrayList<>(2)).add(s);
                        }
                    }
                }
            }

            if (count == 0 && lineBins.isEmpty()) return EMPTY;
            return new TileData(count > 0, count, frozenBins, binFlags, flagMask, lineBins);
        }

        boolean intersects(double uMin, double uMax, double vMin, double vMax) {
            return intersects(uMin, uMax, vMin, vMax, 0);
        }

        boolean intersects(double uMin, double uMax, double vMin, double vMax, int requiredFlag) {
            if (!hasAreas) return false;
            int bu0 = Math.clamp((int) Math.floor(uMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bu1 = Math.clamp((int) Math.floor(uMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv0 = Math.clamp((int) Math.floor(vMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv1 = Math.clamp((int) Math.floor(vMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            for (int bv = bv0; bv <= bv1; bv++) {
                for (int bu = bu0; bu <= bu1; bu++) {
                    AreaShape[] list = bins[bv * TILE_BINS + bu];
                    if (list == null) continue;
                    for (AreaShape s : list) {
                        if ((requiredFlag == 0 || (s.flags & requiredFlag) != 0)
                                && s.maxU > uMin && s.minU <= uMax && s.maxV > vMin && s.minV <= vMax) return true;
                    }
                }
            }
            return false;
        }

        /** Union of the flags of the shapes whose bounds meet the box; the same test as {@link #intersects}. */
        int flagsIn(double uMin, double uMax, double vMin, double vMax) {
            if (!hasAreas) return 0;
            int bu0 = Math.clamp((int) Math.floor(uMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bu1 = Math.clamp((int) Math.floor(uMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv0 = Math.clamp((int) Math.floor(vMin / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv1 = Math.clamp((int) Math.floor(vMax / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int result = 0;
            for (int bv = bv0; bv <= bv1; bv++) {
                for (int bu = bu0; bu <= bu1; bu++) {
                    AreaShape[] list = bins[bv * TILE_BINS + bu];
                    if (list == null) continue;
                    for (AreaShape s : list) {
                        if (s.maxU > uMin && s.minU <= uMax && s.maxV > vMin && s.minV <= vMax) result |= s.flags;
                    }
                }
            }
            return result;
        }

        int flagsAt(double u, double v) {
            return flagsAt(u, v, -1, false);
        }

        /**
         * Flags of the shapes containing the point, looking only at shapes that carry a flag in
         * {@code mask}. With {@code any} the first such hit ends the search.
         */
        int flagsAt(double u, double v, int mask, boolean any) {
            if (!hasAreas || (flagMask & mask) == 0) return 0;
            int bin = Math.clamp((int) Math.floor(v / TILE_BIN_SIZE), 0, TILE_BINS - 1) * TILE_BINS
                    + Math.clamp((int) Math.floor(u / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            if ((binFlags[bin] & mask) == 0) return 0;
            AreaShape[] list = bins[bin];
            int result = 0;
            for (AreaShape s : list) {
                if ((s.flags & mask) == 0 || (result & s.flags) == s.flags) continue;
                if (u < s.minU || u >= s.maxU || v < s.minV || v >= s.maxV) continue;
                if (s.contains(u, v)) {
                    result |= s.flags;
                    if (any) return result;
                }
            }
            return result;
        }
    }
}

package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import java.util.*;

import static io.earthplatform.geography.globe.CityTile.EXTENT;
import static io.earthplatform.geography.globe.CityTiles.SIDE;

/**
 * Immutable waterfront and urban surface-cover bitmask over a bounded Earth block rectangle.
 *
 * <p>Fine Mercator queries ({@code width <= 16}) scanline-rasterize into a compact byte mask;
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
    private final boolean mayHavePiers;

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
        this.mayHavePiers = false;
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
        this.mayHavePiers = hasPier(bytes);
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
        this.mayHavePiers = hasPier(ints);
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
        this.mayHavePiers = mayHavePierCandidates(minX, minZ, span, projection, worldWidth, tiles, segments);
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
        return mayHavePiers;
    }

    private static boolean hasPier(byte[] flags) {
        for (byte flag : flags) if ((flag & PIER) != 0) return true;
        return false;
    }

    private static boolean hasPier(int[] flags) {
        for (int flag : flags) if ((flag & PIER) != 0) return true;
        return false;
    }

    private static boolean mayHavePierCandidates(int minX, int minZ, int span, GlobeProjection projection,
                                                  double worldWidth, TileSlice[] tiles, SegmentGrid segments) {
        if (segments != null) {
            for (Segment[] bin : segments.bins) {
                if (bin != null) for (Segment segment : bin) if ((segment.flags & PIER) != 0) return true;
            }
        }
        if (tiles == null) return false;
        for (TileSlice slice : tiles) {
            if (!slice.data.hasAreas) continue;
            if (projection != null) {
                // A non-Mercator query can cross projection cuts and buffered tile edges.
                if (slice.data.intersects(-TILE_BUFFER, EXTENT + TILE_BUFFER,
                                          -TILE_BUFFER, EXTENT + TILE_BUFFER, PIER)) return true;
            } else {
                int bx0 = mercatorTileStart(minX, minX + span, slice.tx, worldWidth);
                int bx1 = mercatorTileEnd(bx0, minX + span, slice.tx, worldWidth);
                int bz0 = mercatorTileStart(minZ, minZ + span, slice.ty, worldWidth);
                int bz1 = mercatorTileEnd(bz0, minZ + span, slice.ty, worldWidth);
                if (bx0 < bx1 && bz0 < bz1 && slice.data.intersects(
                        mercatorCoord(bx0, slice.tx, worldWidth), mercatorCoord(bx1 - 1, slice.tx, worldWidth),
                        mercatorCoord(bz0, slice.ty, worldWidth), mercatorCoord(bz1 - 1, slice.ty, worldWidth), PIER)) return true;
            }
        }
        return false;
    }

    /** Bitmask of waterfront flags at the centre {@code (x + 0.5, z + 0.5)} of an Earth block. */
    public int flags(int x, int z) {
        long dx = (long) x - minX, dz = (long) z - minZ;
        if (dx < 0 || dx >= span || dz < 0 || dz >= span) return 0;
        if (bytes != null) return bytes[(int) dz * span + (int) dx] & 0xFF;
        if (ints != null) return ints[(int) dz * span + (int) dx];
        int result = 0;
        if (tiles != null) result |= evalPolygons(x, z);
        if (segments != null) result = segments.flags((int) dx, (int) dz, x + 0.5, z + 0.5, result);
        return result;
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

    private int evalPolygons(int bx, int bz) {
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
                if (slice.tx == btx && slice.ty == bty) return slice.data.flagsAt(u, v);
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
            if (Math.floorMod(slice.tx, SIDE) == btx && slice.ty == bty) return slice.data.flagsAt(u, v);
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
                    fallback |= slice.data.flagsAt(lu, lv);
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
        byte[] mask = new byte[span * span];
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
                        byte flagByte = (byte) shape.flags;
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
                                    mask[row + (bx - minX)] |= flagByte;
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
            byte flagByte = (byte) s.flags;
            for (int bz = sz0; bz < sz1; bz++) {
                double pz = bz + 0.5;
                int row = (bz - minZ) * span;
                for (int bx = sx0; bx < sx1; bx++) {
                    if (s.contains(bx + 0.5, pz)) mask[row + (bx - minX)] |= flagByte;
                }
            }
        }

        for (byte b : mask) {
            if (b != 0) return new CityWaterfront(minX, minZ, span, mask);
        }
        return EMPTY;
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

        AreaShape(int id, List<int[]> rings, int flags, int minU, int maxU, int minV, int maxV) {
            this.id = id;
            this.rings = rings;
            this.flags = flags;
            this.minU = minU;
            this.maxU = maxU;
            this.minV = minV;
            this.maxV = maxV;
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
        static final TileData EMPTY = new TileData(false, 0, null, Map.of());
        final boolean hasAreas;
        final int areaCount;
        final AreaShape[][] bins;
        final Map<Long, List<Segment>> lineBins;

        private TileData(boolean hasAreas, int areaCount, AreaShape[][] bins, Map<Long, List<Segment>> lineBins) {
            this.hasAreas = hasAreas;
            this.areaCount = areaCount;
            this.bins = bins;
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
            if (count > 0) {
                frozenBins = new AreaShape[TILE_BINS * TILE_BINS][];
                for (int i = 0; i < frozenBins.length; i++) {
                    if (tempBins[i] != null) frozenBins[i] = tempBins[i].toArray(AreaShape[]::new);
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
            return new TileData(count > 0, count, frozenBins, lineBins);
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

        int flagsAt(double u, double v) {
            if (!hasAreas) return 0;
            int bu = Math.clamp((int) Math.floor(u / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            int bv = Math.clamp((int) Math.floor(v / TILE_BIN_SIZE), 0, TILE_BINS - 1);
            AreaShape[] list = bins[bv * TILE_BINS + bu];
            if (list == null) return 0;
            int result = 0;
            for (AreaShape s : list) {
                if ((result & s.flags) == s.flags) continue;
                if (u < s.minU || u >= s.maxU || v < s.minV || v >= s.maxV) continue;
                if (containsHalfOpen(s.rings, u, v)) result |= s.flags;
            }
            return result;
        }
    }
}

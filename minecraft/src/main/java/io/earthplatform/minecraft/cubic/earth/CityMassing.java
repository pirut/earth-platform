package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Conservative, survey-backed massing refinement for tall single-outline buildings whose
 * measured roof heights show a shared lower podium beneath one or more distinct upper towers.
 */
final class CityMassing {
    static final int MIN_HEIGHT = 40;
    private static final int MIN_SAMPLES = 24;
    private static final int MIN_LOW_SAMPLES = 10;
    private static final int MIN_HIGH_SAMPLES = 8;
    private static final int MIN_TOWER_CELLS = 6;
    private static final int MIN_SEPARATION_DM = 120;
    private static final int MIN_TOWER_RISE = 12;
    private static final int STEP_CONNECT_DM = 120;
    private static final int BAND_HALF_DM = 40;
    private static final int TWIN_SNAP_DM = 40;
    private static final int MAX_COMPONENTS = 32;
    private static final int MAX_TOWERS = 6;
    private static final double MIN_FOOTPRINT_SPAN = 28.0;
    private static final double MIN_FOOTPRINT_AREA = 600.0;
    private static final double MAX_EFFECTIVE_CELL = 12.0;
    private static final double MAX_MERGE_GAP = 24.0;
    private static final double MIN_TOWER_AREA = 64.0;
    private static final double[] ANGLE_OFFSETS_RAD = {
        0.0,
        Math.toRadians(45.0),
        Math.toRadians(15.0),
        Math.toRadians(30.0),
        Math.toRadians(60.0),
        Math.toRadians(75.0)
    };

    private CityMassing() {}

    /** Entry point using the bundled immutable survey raster. Empty list means unchanged. */
    static List<CitySource.Building> parts(CitySource.Building feature, GlobeProjection grid) {
        return CityHeights.parts(feature, grid);
    }

    /** Package-private fixture entry point; production uses only the immutable bundled raster. */
    static List<CitySource.Building> parts(CitySource.Building feature, GlobeProjection grid,
                                           CityHeights.Raster raster) {
        if (!eligible(feature) || grid == null || raster == null) return List.of();
        int vertices = 0;
        for (double[] ring : feature.rings()) {
            if (ring == null || ring.length < 6 || (ring.length & 1) != 0) return List.of();
            vertices += ring.length / 2;
            if (vertices > CityHeights.MAX_VERTICES) return List.of();
        }
        List<double[]> rings = new ArrayList<>(feature.rings().size());
        Path2D.Double shape = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        double minX = Double.POSITIVE_INFINITY, minY = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX;
        for (double[] ring : feature.rings()) {
            double[] projected = new double[ring.length];
            for (int i = 0; i < ring.length; i += 2) {
                double x = ring[i], y = ring[i + 1];
                if (!Double.isFinite(x) || !Double.isFinite(y)) return List.of();
                if (grid instanceof MercatorGrid mercator) {
                    x *= mercator.metresPerBlock();
                    y *= -mercator.metresPerBlock();
                } else {
                    GeoPoint point = grid.tryGeographic(x, y);
                    if (point == null || Math.abs(point.latitude()) > MercatorGrid.MAX_LATITUDE) return List.of();
                    double[] mercator = MercatorGrid.UNIT.toBlock(point);
                    x = mercator[0];
                    y = -mercator[1];
                }
                if (!Double.isFinite(x) || !Double.isFinite(y)) return List.of();
                projected[i] = x;
                projected[i + 1] = y;
                minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                minY = Math.min(minY, y); maxY = Math.max(maxY, y);
                if (i == 0) shape.moveTo(x, y); else shape.lineTo(x, y);
            }
            shape.closePath();
            rings.add(projected);
        }
        // Reject clipped coverage, degenerate, oversized or small single-tower footprints.
        if (minX < raster.x || minY < raster.y
                || maxX > raster.x + raster.width * raster.cell
                || maxY > raster.y + raster.height * raster.cell
                || maxX <= minX || maxY <= minY
                || maxX - minX > 4096 || maxY - minY > 4096
                || Math.max(maxX - minX, maxY - minY) < MIN_FOOTPRINT_SPAN) {
            return List.of();
        }
        Area footprintArea = new Area(shape);
        double footprintSize = areaOf(footprintArea);
        if (footprintSize < MIN_FOOTPRINT_AREA) return List.of();

        int left = Math.max(0, (int) Math.ceil((minX - raster.x) / raster.cell - 0.5));
        int right = Math.min(raster.width - 1, (int) Math.floor((maxX - raster.x) / raster.cell - 0.5));
        int bottom = Math.max(0, (int) Math.ceil((minY - raster.y) / raster.cell - 0.5));
        int top = Math.min(raster.height - 1, (int) Math.floor((maxY - raster.y) / raster.cell - 0.5));
        if (right < left || top < bottom) return List.of();

        int stride = 1;
        while ((long) ((right - left) / stride + 1) * ((top - bottom) / stride + 1) > CityHeights.MAX_SAMPLES) stride++;
        double effectiveCell = raster.cell * stride;
        if (effectiveCell > MAX_EFFECTIVE_CELL) return List.of();

        int gCols = (right - left) / stride + 1;
        int gRows = (top - bottom) / stride + 1;
        int gridSize = gCols * gRows;
        double originX = raster.x + (left + 0.5) * raster.cell;
        double originY = raster.y + (bottom + 0.5) * raster.cell;
        double inset = Math.min(2.1, Math.min(maxX - minX, maxY - minY) / 8.0);
        double insetSq = inset * inset;

        boolean[] inside = new boolean[gridSize];
        int[] dm = new int[gridSize];
        int[] values = new int[gridSize];
        int interior = 0, samples = 0;
        for (int r = 0; r < gRows; r++) {
            int row = bottom + r * stride;
            double y = originY + r * effectiveCell;
            int rowOffset = r * gCols;
            int rasterRowOffset = row * raster.width;
            for (int c = 0; c < gCols; c++) {
                int col = left + c * stride;
                double x = originX + c * effectiveCell;
                if (!shape.contains(x, y) || CityHeights.edgeDistanceSquared(rings, x, y) < insetSq) continue;
                int idx = rowOffset + c;
                inside[idx] = true;
                interior++;
                int value = raster.values[rasterRowOffset + col] & 0xffff;
                if (value >= 20 && value <= 3500) {
                    dm[idx] = value;
                    values[samples++] = value;
                }
            }
        }
        // Require dense, well-supported local survey coverage before refining an explicit height.
        if (samples < MIN_SAMPLES || samples * 3 < interior) return List.of();

        Arrays.sort(values, 0, samples);
        int minTallSupport = Math.max(300, feature.height() * 65 / 10);
        int p90 = values[(samples - 1) * 9 / 10];
        if (p90 < minTallSupport) return List.of();

        int threshold = findPodiumThreshold(values, samples);
        if (threshold <= 0) return List.of();

        int totalLow = countBelow(values, samples, threshold);
        int totalHigh = samples - totalLow;
        if (totalLow < MIN_LOW_SAMPLES || totalHigh < MIN_HIGH_SAMPLES) return List.of();

        LocalGrid local = new LocalGrid(gRows, gCols, originX, originY, effectiveCell, inside, dm, threshold);
        List<Component> components = extractComponents(local);
        if (components.isEmpty()) return List.of();

        double baseAngle = footprintAngle(rings.getFirst());
        mergeFragments(components, local, baseAngle);

        List<Candidate> candidates = new ArrayList<>();
        for (Component comp : components) {
            if (comp.size < MIN_TOWER_CELLS) continue;
            Obb obb = bestObb(comp, local, baseAngle);
            // A box larger than the entire lot is usually a connected perimeter
            // around an open court. Clipping it would manufacture a solid tower.
            if (obb == null || obb.area >= footprintSize) continue;
            int known = obb.lowIn + obb.highIn;
            if (known == 0 || obb.lowIn * 5 > known) continue;
            if (obb.u1 - obb.u0 < 1.8 * effectiveCell || obb.v1 - obb.v0 < 1.8 * effectiveCell) continue;
            candidates.add(new Candidate(comp.p75(), comp.size, comp.meanX(local), comp.meanY(local), obb));
        }
        if (candidates.isEmpty()) return List.of();

        candidates.sort(Comparator.comparingInt(Candidate::p75).reversed()
                .thenComparing(Comparator.comparingInt(Candidate::cells).reversed())
                .thenComparingDouble(Candidate::meanX)
                .thenComparingDouble(Candidate::meanY));
        if (candidates.size() > MAX_TOWERS) {
            candidates = new ArrayList<>(candidates.subList(0, MAX_TOWERS));
        }
        if (candidates.getFirst().p75 < minTallSupport) return List.of();

        double minTowerArea = Math.max(MIN_TOWER_AREA, 3.0 * effectiveCell * effectiveCell);
        Area occupiedUpper = new Area();
        List<UpperTower> towers = new ArrayList<>();
        double upperUnionArea = 0.0;
        for (Candidate candidate : candidates) {
            Area clipped = obbArea(candidate.obb);
            clipped.intersect(footprintArea);
            clipped.subtract(occupiedUpper);
            if (clipped.isEmpty()) continue;
            CoherentPolygon polygon = coherentPolygon(clipped);
            if (polygon == null || polygon.area < minTowerArea) continue;
            occupiedUpper.add(polygon.areaShape);
            upperUnionArea += polygon.area;
            towers.add(new UpperTower(polygon.rings, polygon.area, candidate.p75,
                    candidate.meanX, candidate.meanY));
        }
        if (towers.isEmpty()) return List.of();

        // Keep refinements conservative: must genuinely expose a substantial lower podium.
        if (upperUnionArea > 0.75 * footprintSize || upperUnionArea < 0.08 * footprintSize) {
            return List.of();
        }

        int[] exposedLowValues = new int[totalLow];
        int exposedLow = 0;
        for (int r = 0; r < gRows; r++) {
            double y = originY + r * effectiveCell;
            int rowOffset = r * gCols;
            for (int c = 0; c < gCols; c++) {
                int v = dm[rowOffset + c];
                if (v < 20 || v >= threshold) continue;
                double x = originX + c * effectiveCell;
                if (!occupiedUpper.contains(x, y)) {
                    exposedLowValues[exposedLow++] = v;
                }
            }
        }
        if (exposedLow < MIN_LOW_SAMPLES || exposedLow * 5 < samples || exposedLow * 10 < totalLow * 7) {
            return List.of();
        }

        Arrays.sort(exposedLowValues, 0, exposedLow);
        int rawPodium = (int) Math.round(exposedLowValues[exposedLow / 2] / 10.0);
        if (rawPodium < 5) return List.of();
        // Never emit base=0, height=5 (CityBuilding treats 5m as nominal unmeasured height).
        int podiumHeight = Math.max(6, rawPodium);
        if (podiumHeight > feature.height() - MIN_TOWER_RISE) return List.of();

        int tallestP75 = 0;
        for (UpperTower t : towers) tallestP75 = Math.max(tallestP75, t.p75);
        if (tallestP75 < minTallSupport) return List.of();

        List<FinalTower> finalTowers = new ArrayList<>(towers.size());
        boolean hasMaxHeight = false;
        for (UpperTower t : towers) {
            int towerHeight = (tallestP75 - t.p75 <= TWIN_SNAP_DM)
                    ? feature.height()
                    : Math.min(feature.height(), (int) Math.round(t.p75 / 10.0));
            if (towerHeight < podiumHeight + MIN_TOWER_RISE) continue;
            if (towerHeight == feature.height()) hasMaxHeight = true;
            finalTowers.add(new FinalTower(t.rings, towerHeight, t.centerX, t.centerY, t.area));
        }
        // Never override explicit max height: at least one upper tower preserves feature.height().
        if (finalTowers.isEmpty() || !hasMaxHeight) return List.of();

        finalTowers.sort(Comparator.comparingInt(FinalTower::height).reversed()
                .thenComparingDouble(FinalTower::centerX)
                .thenComparingDouble(FinalTower::centerY)
                .thenComparing(Comparator.comparingDouble(FinalTower::area).reversed()));

        List<CitySource.Building> result = new ArrayList<>(1 + finalTowers.size());
        String colour = feature.colour();
        long parentId = feature.id();
        result.add(new CitySource.Building(childId(parentId, 0, result), feature.rings(), podiumHeight, 0, colour, feature));
        for (int i = 0; i < finalTowers.size(); i++) {
            FinalTower tower = finalTowers.get(i);
            List<double[]> blockRings = toBlockRings(tower.rings, grid);
            if (blockRings == null) return List.of();
            result.add(new CitySource.Building(childId(parentId, i + 1, result), blockRings,
                    tower.height, podiumHeight, colour, feature));
        }
        return List.copyOf(result);
    }

    private static boolean eligible(CitySource.Building feature) {
        return feature != null && feature.base() == 0 && feature.height() >= MIN_HEIGHT
                && (feature.shape() == null || !feature.shape().pyramid())
                && feature.architecture() == null
                && feature.rings() != null && !feature.rings().isEmpty();
    }

    private static int findPodiumThreshold(int[] sorted, int n) {
        int threshold = otsuThreshold(sorted, 0, n);
        if (threshold <= 0) return 0;
        int lowCount = countBelow(sorted, n, threshold);
        // If a tall primary tower pulled Otsu's split above a secondary tower, check whether
        // the lower subset itself cleanly splits a flat podium from that secondary tower.
        if (lowCount >= 20) {
            int lowSpread = sorted[(lowCount - 1) * 85 / 100] - sorted[(lowCount - 1) * 25 / 100];
            if (lowSpread >= 150) {
                int lower = otsuThreshold(sorted, 0, lowCount);
                if (lower > 0 && validLowerResplit(sorted, n, lowCount, lower)) {
                    threshold = lower;
                }
            }
        }
        return validFullSplit(sorted, n, threshold) ? threshold : 0;
    }

    private static boolean validLowerResplit(int[] sorted, int total, int lowCount, int threshold) {
        int low2 = countBelow(sorted, lowCount, threshold);
        int high2 = lowCount - low2;
        if (low2 < MIN_LOW_SAMPLES || low2 * 5 < total || high2 < MIN_TOWER_CELLS) return false;
        int lowP75 = sorted[(low2 - 1) * 3 / 4];
        int highP25 = sorted[low2 + (high2 - 1) / 4];
        if (highP25 - lowP75 < MIN_SEPARATION_DM) return false;
        int band = countBand(sorted, lowCount, threshold, BAND_HALF_DM);
        return band * 5 <= lowCount;
    }

    private static boolean validFullSplit(int[] sorted, int n, int threshold) {
        int lowCount = countBelow(sorted, n, threshold);
        int highCount = n - lowCount;
        if (lowCount < MIN_LOW_SAMPLES || highCount < MIN_HIGH_SAMPLES) return false;
        if (lowCount * 5 < n || highCount * 10 < n) return false;
        int lowP75 = sorted[(lowCount - 1) * 3 / 4];
        int highP25 = sorted[lowCount + (highCount - 1) / 4];
        if (highP25 - lowP75 < MIN_SEPARATION_DM) return false;
        int band = countBand(sorted, n, threshold, BAND_HALF_DM);
        return band * 5 <= n;
    }

    private static int otsuThreshold(int[] sorted, int from, int to) {
        int count = to - from;
        if (count < 2) return 0;
        double total = 0.0;
        for (int i = from; i < to; i++) total += sorted[i];
        double lowSum = 0.0;
        double bestVar = -1.0;
        int bestThreshold = 0;
        for (int i = from; i < to - 1; i++) {
            lowSum += sorted[i];
            if (sorted[i] == sorted[i + 1]) continue;
            int w0 = i - from + 1;
            int w1 = count - w0;
            double m0 = lowSum / w0;
            double m1 = (total - lowSum) / w1;
            double diff = m0 - m1;
            double var = ((double) w0 / count) * ((double) w1 / count) * diff * diff;
            if (var > bestVar) {
                bestVar = var;
                bestThreshold = (sorted[i] + sorted[i + 1]) / 2;
            }
        }
        return bestThreshold;
    }

    private static int countBelow(int[] sorted, int n, int threshold) {
        int lo = 0, hi = n;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted[mid] < threshold) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private static int countBand(int[] sorted, int n, int threshold, int halfWidth) {
        int lo = countBelow(sorted, n, threshold - halfWidth);
        int hi = countBelow(sorted, n, threshold + halfWidth + 1);
        return hi - lo;
    }

    private static List<Component> extractComponents(LocalGrid grid) {
        int total = grid.rows * grid.cols;
        boolean[] visited = new boolean[total];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        List<Component> comps = new ArrayList<>();
        for (int r = 0; r < grid.rows; r++) {
            for (int c = 0; c < grid.cols; c++) {
                int start = r * grid.cols + c;
                if (visited[start] || grid.dm[start] < grid.threshold) continue;
                visited[start] = true;
                queue.add(start);
                int[] cells = new int[16];
                int[] heights = new int[16];
                int size = 0;
                while (!queue.isEmpty()) {
                    int cur = queue.remove();
                    int cr = cur / grid.cols, cc = cur % grid.cols;
                    int cv = grid.dm[cur];
                    if (size == cells.length) {
                        cells = Arrays.copyOf(cells, size * 2);
                        heights = Arrays.copyOf(heights, size * 2);
                    }
                    cells[size] = cur;
                    heights[size] = cv;
                    size++;
                    for (int dr = -1; dr <= 1; dr++) {
                        int nr = cr + dr;
                        if (nr < 0 || nr >= grid.rows) continue;
                        for (int dc = -1; dc <= 1; dc++) {
                            if (dr == 0 && dc == 0) continue;
                            int nc = cc + dc;
                            if (nc < 0 || nc >= grid.cols) continue;
                            int next = nr * grid.cols + nc;
                            if (visited[next]) continue;
                            int nv = grid.dm[next];
                            if (nv >= grid.threshold && Math.abs(nv - cv) <= STEP_CONNECT_DM) {
                                visited[next] = true;
                                queue.add(next);
                            }
                        }
                    }
                }
                comps.add(new Component(cells, heights, size));
            }
        }
        if (comps.size() > MAX_COMPONENTS) {
            comps.sort(Comparator.comparingInt((Component c) -> c.size).reversed()
                    .thenComparingInt(c -> c.cells[0]));
            comps = new ArrayList<>(comps.subList(0, MAX_COMPONENTS));
        }
        return comps;
    }

    /**
     * Rejoins height-compatible roof fragments of the same tower (for instance across unknown
     * mechanical or skylight voids) while never bridging across a known low-podium gap.
     */
    private static void mergeFragments(List<Component> comps, LocalGrid grid, double baseAngle) {
        int maxGapCells = Math.max(2, (int) Math.round(MAX_MERGE_GAP / grid.cell));
        int maxGapSq = maxGapCells * maxGapCells;
        double cellArea = grid.cell * grid.cell;
        while (comps.size() > 1) {
            int bestI = -1, bestJ = -1;
            int bestDistSq = Integer.MAX_VALUE;
            for (int i = 0; i < comps.size(); i++) {
                Component a = comps.get(i);
                int ma = a.median();
                for (int j = i + 1; j < comps.size(); j++) {
                    Component b = comps.get(j);
                    int mb = b.median();
                    if (Math.abs(ma - mb) > Math.max(100, Math.max(ma, mb) * 18 / 100)) continue;
                    int dSq = minCellDistanceSquared(a, b, grid.cols);
                    if (dSq > maxGapSq || dSq >= bestDistSq) continue;
                    Component combined = a.union(b);
                    Obb obb = bestObb(combined, grid, baseAngle);
                    if (obb == null) continue;
                    double boxCells = obb.area / cellArea;
                    if (obb.lowIn <= Math.max(4, (int) (0.08 * boxCells)) && obb.lowIn * 4 < obb.highIn) {
                        bestDistSq = dSq;
                        bestI = i;
                        bestJ = j;
                    }
                }
            }
            if (bestI < 0) break;
            comps.set(bestI, comps.get(bestI).union(comps.get(bestJ)));
            comps.remove(bestJ);
        }
    }

    private static int minCellDistanceSquared(Component a, Component b, int cols) {
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < a.size; i++) {
            int ar = a.cells[i] / cols, ac = a.cells[i] % cols;
            for (int j = 0; j < b.size; j++) {
                int dr = ar - b.cells[j] / cols;
                int dc = ac - b.cells[j] % cols;
                int dSq = dr * dr + dc * dc;
                if (dSq < best) best = dSq;
            }
        }
        return best;
    }

    private static double footprintAngle(double[] outer) {
        double sumCos4 = 0.0, sumSin4 = 0.0;
        double longest = -1.0, fallback = 0.0;
        for (int i = 0, j = outer.length - 2; i < outer.length; j = i, i += 2) {
            double dx = outer[i] - outer[j], dy = outer[i + 1] - outer[j + 1];
            double len = Math.hypot(dx, dy);
            if (len <= 1e-6) continue;
            double angle = Math.atan2(dy, dx);
            sumCos4 += len * Math.cos(4.0 * angle);
            sumSin4 += len * Math.sin(4.0 * angle);
            if (len > longest) {
                longest = len;
                fallback = angle;
            }
        }
        if (Math.hypot(sumCos4, sumSin4) > 1e-3) {
            return 0.25 * Math.atan2(sumSin4, sumCos4);
        }
        return fallback;
    }

    private static Obb bestObb(Component comp, LocalGrid grid, double baseAngle) {
        // Keep the fitted sides just inside a half-cell. On rotated roofs, an
        // outward margin picks up the first row of lower returns along each wall.
        double pad = 0.48 * grid.cell;
        double cellArea = grid.cell * grid.cell;
        Obb best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int a = 0; a < ANGLE_OFFSETS_RAD.length; a++) {
            double angle = baseAngle + ANGLE_OFFSETS_RAD[a];
            double ux = Math.cos(angle), uy = Math.sin(angle);
            double vx = -uy, vy = ux;
            double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
            double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < comp.size; i++) {
                int idx = comp.cells[i];
                double x = grid.cellX(idx % grid.cols);
                double y = grid.cellY(idx / grid.cols);
                double u = ux * x + uy * y;
                double v = vx * x + vy * y;
                if (u < minU) minU = u;
                if (u > maxU) maxU = u;
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
            double u0 = minU - pad, u1 = maxU + pad;
            double v0 = minV - pad, v1 = maxV + pad;
            double area = (u1 - u0) * (v1 - v0);
            if (area <= 0.0 || !Double.isFinite(area)) continue;

            // Compute exact local grid window spanning the four OBB corners.
            double x0 = ux * u0 + vx * v0, y0 = uy * u0 + vy * v0;
            double x1 = ux * u1 + vx * v0, y1 = uy * u1 + vy * v0;
            double x2 = ux * u1 + vx * v1, y2 = uy * u1 + vy * v1;
            double x3 = ux * u0 + vx * v1, y3 = uy * u0 + vy * v1;
            double bxMin = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            double bxMax = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            double byMin = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            double byMax = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            int c0 = Math.max(0, (int) Math.floor((bxMin - grid.originX) / grid.cell));
            int c1 = Math.min(grid.cols - 1, (int) Math.ceil((bxMax - grid.originX) / grid.cell));
            int r0 = Math.max(0, (int) Math.floor((byMin - grid.originY) / grid.cell));
            int r1 = Math.min(grid.rows - 1, (int) Math.ceil((byMax - grid.originY) / grid.cell));

            int lowIn = 0, highIn = 0;
            for (int r = r0; r <= r1; r++) {
                double y = grid.cellY(r);
                int rowOffset = r * grid.cols;
                for (int c = c0; c <= c1; c++) {
                    int idx = rowOffset + c;
                    if (!grid.inside[idx]) continue;
                    int val = grid.dm[idx];
                    if (val == 0) continue;
                    double x = grid.cellX(c);
                    double u = ux * x + uy * y;
                    if (u < u0 || u > u1) continue;
                    double v = vx * x + vy * y;
                    if (v < v0 || v > v1) continue;
                    if (val < grid.threshold) lowIn++;
                    else highIn++;
                }
            }
            // Prefer the footprint's own axis when closely tied; penalize swallowing podium cells.
            double score = (area + 8.0 * lowIn * cellArea) * (a == 0 ? 0.92 : 1.0);
            if (score < bestScore) {
                bestScore = score;
                best = new Obb(ux, uy, vx, vy, u0, u1, v0, v1, area, lowIn, highIn);
            }
        }
        return best;
    }

    private static Area obbArea(Obb obb) {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(obb.ux * obb.u0 + obb.vx * obb.v0, obb.uy * obb.u0 + obb.vy * obb.v0);
        path.lineTo(obb.ux * obb.u1 + obb.vx * obb.v0, obb.uy * obb.u1 + obb.vy * obb.v0);
        path.lineTo(obb.ux * obb.u1 + obb.vx * obb.v1, obb.uy * obb.u1 + obb.vy * obb.v1);
        path.lineTo(obb.ux * obb.u0 + obb.vx * obb.v1, obb.uy * obb.u0 + obb.vy * obb.v1);
        path.closePath();
        return new Area(path);
    }

    private static CoherentPolygon coherentPolygon(Area area) {
        List<double[]> raw = extractCleanedRings(area);
        if (raw.isEmpty()) return null;
        raw.sort(Comparator.comparingDouble(CityMassing::unsignedArea).reversed());
        double[] outer = raw.getFirst();
        double netArea = unsignedArea(outer);
        if (netArea < 1.0) return null;

        List<double[]> kept = new ArrayList<>();
        kept.add(outer);
        Area outerArea = areaOfRings(List.of(outer));
        for (int i = 1; i < raw.size(); i++) {
            double[] ring = raw.get(i);
            double holeArea = unsignedArea(ring);
            if (holeArea < 4.0) continue;
            Area ringArea = areaOfRings(List.of(ring));
            ringArea.subtract(outerArea);
            if (ringArea.isEmpty()) {
                kept.add(ring);
                netArea -= holeArea;
            }
        }
        if (netArea < 1.0) return null;
        return new CoherentPolygon(kept, netArea, areaOfRings(kept));
    }

    private static List<double[]> extractCleanedRings(Area area) {
        List<double[]> rings = new ArrayList<>();
        double[] xy = new double[6];
        double[] buf = new double[32];
        int n = 0;
        for (PathIterator it = area.getPathIterator(null); !it.isDone(); it.next()) {
            int type = it.currentSegment(xy);
            if (type == PathIterator.SEG_CLOSE) {
                double[] cleaned = cleanRing(buf, n);
                if (cleaned != null) rings.add(cleaned);
                n = 0;
            } else if (type == PathIterator.SEG_MOVETO || type == PathIterator.SEG_LINETO) {
                if (type == PathIterator.SEG_MOVETO && n > 0) {
                    double[] cleaned = cleanRing(buf, n);
                    if (cleaned != null) rings.add(cleaned);
                    n = 0;
                }
                if (n == buf.length) buf = Arrays.copyOf(buf, n * 2);
                buf[n++] = xy[0];
                buf[n++] = xy[1];
            }
        }
        if (n >= 6) {
            double[] cleaned = cleanRing(buf, n);
            if (cleaned != null) rings.add(cleaned);
        }
        return rings;
    }

    private static double[] cleanRing(double[] raw, int len) {
        if (len < 6) return null;
        double[] dedup = new double[len];
        int m = 0;
        for (int i = 0; i < len; i += 2) {
            double x = raw[i], y = raw[i + 1];
            if (!Double.isFinite(x) || !Double.isFinite(y)) return null;
            if (m > 0 && Math.hypot(x - dedup[m - 2], y - dedup[m - 1]) < 0.15) continue;
            dedup[m++] = x;
            dedup[m++] = y;
        }
        while (m >= 6 && Math.hypot(dedup[m - 2] - dedup[0], dedup[m - 1] - dedup[1]) < 0.15) {
            m -= 2;
        }
        if (m < 6) return null;
        // Remove near-collinear intermediate vertices left by polygon clipping.
        double[] simp = new double[m];
        int k = 0;
        int count = m / 2;
        for (int i = 0; i < count; i++) {
            int prev = ((i - 1 + count) % count) * 2;
            int cur = i * 2;
            int next = ((i + 1) % count) * 2;
            double ax = dedup[prev], ay = dedup[prev + 1];
            double bx = dedup[cur], by = dedup[cur + 1];
            double cx = dedup[next], cy = dedup[next + 1];
            double dx = cx - ax, dy = cy - ay;
            double span = Math.hypot(dx, dy);
            if (span > 1e-6) {
                double dist = Math.abs((bx - ax) * dy - (by - ay) * dx) / span;
                double dot = (bx - ax) * (cx - bx) + (by - ay) * (cy - by);
                if (dist < 0.05 && dot > 0.0) continue;
            }
            simp[k++] = bx;
            simp[k++] = by;
        }
        if (k < 6) return null;
        double[] ring = Arrays.copyOf(simp, k);
        return unsignedArea(ring) >= 1.0 ? ring : null;
    }

    private static Area areaOfRings(List<double[]> rings) {
        Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (double[] ring : rings) {
            path.moveTo(ring[0], ring[1]);
            for (int i = 2; i < ring.length; i += 2) path.lineTo(ring[i], ring[i + 1]);
            path.closePath();
        }
        return new Area(path);
    }

    private static double areaOf(Area area) {
        double signed = 0.0;
        double[] xy = new double[6];
        double[] buf = new double[32];
        int n = 0;
        for (PathIterator it = area.getPathIterator(null); !it.isDone(); it.next()) {
            int type = it.currentSegment(xy);
            if (type == PathIterator.SEG_CLOSE) {
                if (n >= 6) signed += signedArea(buf, n);
                n = 0;
            } else if (type == PathIterator.SEG_MOVETO || type == PathIterator.SEG_LINETO) {
                if (type == PathIterator.SEG_MOVETO && n > 0) {
                    if (n >= 6) signed += signedArea(buf, n);
                    n = 0;
                }
                if (n == buf.length) buf = Arrays.copyOf(buf, n * 2);
                buf[n++] = xy[0];
                buf[n++] = xy[1];
            }
        }
        if (n >= 6) signed += signedArea(buf, n);
        return Math.abs(signed);
    }

    private static double signedArea(double[] ring, int len) {
        double value = 0.0;
        for (int i = 0, j = len - 2; i < len; j = i, i += 2) {
            value += ring[j] * ring[i + 1] - ring[i] * ring[j + 1];
        }
        return 0.5 * value;
    }

    private static double unsignedArea(double[] ring) {
        return Math.abs(signedArea(ring, ring.length));
    }

    private static List<double[]> toBlockRings(List<double[]> mercatorRings, GlobeProjection grid) {
        List<double[]> blockRings = new ArrayList<>(mercatorRings.size());
        for (double[] ring : mercatorRings) {
            double[] blocks = new double[ring.length];
            for (int i = 0; i < ring.length; i += 2) {
                double mx = ring[i], my = ring[i + 1];
                double bx, bz;
                if (grid instanceof MercatorGrid mercator) {
                    bx = mx / mercator.metresPerBlock();
                    bz = -my / mercator.metresPerBlock();
                } else {
                    GeoPoint point = MercatorGrid.UNIT.tryGeographic(mx, -my);
                    if (point == null) return null;
                    double[] block = grid.toBlock(point);
                    bx = block[0];
                    bz = block[1];
                }
                if (!Double.isFinite(bx) || !Double.isFinite(bz)) return null;
                blocks[i] = bx;
                blocks[i + 1] = bz;
            }
            blockRings.add(blocks);
        }
        return blockRings;
    }

    private static long childId(long parentId, int index, List<CitySource.Building> prior) {
        long id = mix(parentId ^ (0x9e3779b97f4a7c15L * (index + 1L)));
        while (id == parentId || containsId(prior, id)) {
            id = mix(id + 0x9e3779b97f4a7c15L);
        }
        return id;
    }

    private static boolean containsId(List<CitySource.Building> prior, long id) {
        for (CitySource.Building b : prior) if (b.id() == id) return true;
        return false;
    }

    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private record LocalGrid(int rows, int cols, double originX, double originY, double cell,
                             boolean[] inside, int[] dm, int threshold) {
        double cellX(int col) { return originX + col * cell; }
        double cellY(int row) { return originY + row * cell; }
    }

    private static final class Component {
        final int[] cells;
        final int[] sortedHeights;
        final int size;

        Component(int[] cells, int[] heights, int size) {
            this.cells = Arrays.copyOf(cells, size);
            this.sortedHeights = Arrays.copyOf(heights, size);
            Arrays.sort(this.sortedHeights);
            this.size = size;
        }

        int median() { return sortedHeights[size / 2]; }
        int p75() { return sortedHeights[(size - 1) * 3 / 4]; }

        double meanX(LocalGrid grid) {
            double sum = 0.0;
            for (int idx : cells) sum += grid.cellX(idx % grid.cols);
            return sum / size;
        }

        double meanY(LocalGrid grid) {
            double sum = 0.0;
            for (int idx : cells) sum += grid.cellY(idx / grid.cols);
            return sum / size;
        }

        Component union(Component other) {
            int total = size + other.size;
            int[] mergedCells = new int[total];
            int[] mergedHeights = new int[total];
            System.arraycopy(cells, 0, mergedCells, 0, size);
            System.arraycopy(other.cells, 0, mergedCells, size, other.size);
            System.arraycopy(sortedHeights, 0, mergedHeights, 0, size);
            System.arraycopy(other.sortedHeights, 0, mergedHeights, size, other.size);
            return new Component(mergedCells, mergedHeights, total);
        }
    }

    private record Obb(double ux, double uy, double vx, double vy,
                       double u0, double u1, double v0, double v1,
                       double area, int lowIn, int highIn) {}

    private record Candidate(int p75, int cells, double meanX, double meanY, Obb obb) {}
    private record CoherentPolygon(List<double[]> rings, double area, Area areaShape) {}
    private record UpperTower(List<double[]> rings, double area, int p75, double centerX, double centerY) {}
    private record FinalTower(List<double[]> rings, int height, double centerX, double centerY, double area) {}
}

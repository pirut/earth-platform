package io.earthplatform.geography.globe;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code fields} layer of one vector tile: each field's rings, cut to the tile's own square, and
 * the edges that are the field's own. The tiles carry a margin of their neighbours; it is dropped, so
 * every point belongs to one tile. A field crossing into the next tile is there under the same name,
 * and the lines the cut itself drew along the square's sides are not edges of it.
 *
 * <p>Coordinates are the tile's own, in doubles, so nothing here depends on what else is read.
 * The protobuf reading is {@link CityTile}'s; only the layer and its attribute differ.
 */
final class FieldTile {
    static final int EXTENT = CityTile.EXTENT;
    private static final int MAX_FEATURES = 100_000, MAX_POINTS = 2_000_000;
    /** Cells along a side in which a large field's edges are sorted, and how many edges make that worth it. */
    private static final int CELLS = 16, SORTED_FROM = 192;
    /** Cells listed for each edge, on average, past which sorting costs more memory than it saves time. */
    private static final int MAX_PER_EDGE = 8;
    /** How far in from an edge a field is asked what it is, in tile units: some ten metres. */
    private static final double STEP_IN = 12;
    /** How far off a line, in tile units, a cut ring must reach; less is rounding, in the cut points, of one on it. */
    private static final double ROUNDING = 1e-9;

    /** x, y pairs, and for each point whether the line to the next one was drawn by the cut. */
    record Ring(double[] points, boolean[] cut) {}

    /** One field's part in this tile. Holes are rings too, told apart by the even-odd rule. */
    static final class Field {
        final String name;
        final double minX, minY, maxX, maxY;
        private final double[][] rings;
        /** Four numbers to a segment: the field's own edges, without the cut's. */
        private final double[] edges;
        /** Whether the cut drew a line along one of the tile's sides, where the field goes on. */
        final boolean cut;
        /** By cell, where each segment that reaches it starts in {@link #edges}, or null to look at every edge. */
        final int[][] cells;
        /**
         * The middle of this part's longest own edge and that edge's direction, a unit long: where what stands round
         * the field is open, whatever else is. Not a number where the part has no edge of its own.
         */
        final double gateX, gateY, gateAlongX, gateAlongY;
        /** Up to three points just inside this part, by its longest edges, as x, y pairs. */
        final double[] within;

        private Field(String name, List<Ring> parts) {
            this.name = name;
            double x0 = EXTENT, y0 = EXTENT, x1 = 0, y1 = 0;
            int points = 0;
            for (Ring ring : parts) points += ring.cut().length;
            double[] own = new double[points * 4];
            int n = 0;
            boolean onASide = false;
            rings = new double[parts.size()][];
            for (int r = 0; r < rings.length; r++) {
                double[] p = rings[r] = parts.get(r).points();
                boolean[] drawn = parts.get(r).cut();
                for (int i = 0; i < p.length; i += 2) {
                    x0 = Math.min(x0, p[i]);
                    y0 = Math.min(y0, p[i + 1]);
                    x1 = Math.max(x1, p[i]);
                    y1 = Math.max(y1, p[i + 1]);
                    int next = i + 2 == p.length ? 0 : i + 2;
                    if (drawn[i / 2]) {
                        onASide |= onASide(p[i], p[next]) || onASide(p[i + 1], p[next + 1]);
                        continue;
                    }
                    own[n++] = p[i];
                    own[n++] = p[i + 1];
                    own[n++] = p[next];
                    own[n++] = p[next + 1];
                }
            }
            minX = x0;
            minY = y0;
            maxX = x1;
            maxY = y1;
            cut = onASide;
            edges = Arrays.copyOf(own, n);
            cells = n / 4 < SORTED_FROM ? null : sort(edges);
            int[] longest = longest(edges);
            if (longest.length == 0) {
                gateX = gateY = gateAlongX = gateAlongY = Double.NaN;
            } else {
                int i = longest[0];
                double dx = edges[i + 2] - edges[i], dy = edges[i + 3] - edges[i + 1], length = Math.hypot(dx, dy);
                gateX = edges[i] + dx / 2;
                gateY = edges[i + 1] + dy / 2;
                gateAlongX = length == 0 ? 1 : dx / length;
                gateAlongY = length == 0 ? 0 : dy / length;
            }
            within = within(longest);
        }

        /** Where the three longest edges start, the longest first; equal ones in the order they were drawn. */
        private static int[] longest(double[] edges) {
            int[] found = {-1, -1, -1};
            double[] squared = {-1, -1, -1};
            for (int i = 0; i < edges.length; i += 4) {
                double dx = edges[i + 2] - edges[i], dy = edges[i + 3] - edges[i + 1], length = dx * dx + dy * dy;
                for (int at = 0; at < 3; at++) {
                    if (length <= squared[at]) continue;
                    for (int move = 2; move > at; move--) {
                        found[move] = found[move - 1];
                        squared[move] = squared[move - 1];
                    }
                    found[at] = i;
                    squared[at] = length;
                    break;
                }
            }
            return Arrays.copyOf(found, found[0] < 0 ? 0 : found[1] < 0 ? 1 : found[2] < 0 ? 2 : 3);
        }

        private double[] within(int[] longest) {
            double[] found = new double[longest.length * 2];
            int n = 0;
            for (int i : longest) {
                double dx = edges[i + 2] - edges[i], dy = edges[i + 3] - edges[i + 1], length = Math.hypot(dx, dy);
                if (length == 0) continue;
                // From the edge's middle, to whichever side is inside: some way in, or less in a narrow field.
                search:
                for (double step : new double[] {STEP_IN, STEP_IN / 3, STEP_IN / 10}) {
                    for (int side = -1; side <= 1; side += 2) {
                        double x = edges[i] + dx / 2 - side * step * dy / length, y = edges[i + 1] + dy / 2 + side * step * dx / length;
                        if (!contains(x, y)) continue;
                        found[n++] = x;
                        found[n++] = y;
                        break search;
                    }
                }
            }
            return Arrays.copyOf(found, n);
        }

        private static boolean onASide(double from, double to) { return from == to && (from == 0 || from == EXTENT); }

        /** Null when the edges are so long that listing each in every cell it spans would take too much memory. */
        private static int[][] sort(double[] edges) {
            long listed = 0, most = (long) MAX_PER_EDGE * (edges.length / 4);
            int[] sizes = new int[CELLS * CELLS];
            int[][] cells = new int[CELLS * CELLS][];
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < edges.length; i += 4) {
                    for (int cy = cell(Math.min(edges[i + 1], edges[i + 3])); cy <= cell(Math.max(edges[i + 1], edges[i + 3])); cy++) {
                        for (int cx = cell(Math.min(edges[i], edges[i + 2])); cx <= cell(Math.max(edges[i], edges[i + 2])); cx++) {
                            int c = cy * CELLS + cx;
                            if (pass == 1) cells[c][sizes[c]] = i;
                            sizes[c]++;
                            if (pass == 0 && ++listed > most) return null;
                        }
                    }
                }
                if (pass == 0) {
                    for (int c = 0; c < cells.length; c++) cells[c] = new int[sizes[c]];
                    Arrays.fill(sizes, 0);
                }
            }
            return cells;
        }

        private static int cell(double at) { return Math.clamp((int) (at * CELLS / EXTENT), 0, CELLS - 1); }

        /**
         * Keeps in {@code nearest} the squared distance to the closest of the field's own edges found so far, and
         * whether that one runs more east and west than north and south, as 1 or 0.
         */
        void direction(double x, double y, double[] nearest) {
            if (cells == null) {
                for (int i = 0; i < edges.length; i += 4) turned(i, x, y, nearest);
                return;
            }
            double look = Math.sqrt(nearest[0]) + 1;
            if (x + look < minX || x - look > maxX || y + look < minY || y - look > maxY) return;
            for (int cy = cell(y - look); cy <= cell(y + look); cy++) {
                for (int cx = cell(x - look); cx <= cell(x + look); cx++) {
                    for (int i : cells[cy * CELLS + cx]) turned(i, x, y, nearest);
                }
            }
        }

        /** Of equally near edges the first drawn keeps its say, in whatever order the cells list them. */
        private void turned(int i, double x, double y, double[] nearest) {
            double distance = segment(i, x, y, Double.MAX_VALUE);
            if (distance > nearest[0] || distance == nearest[0] && i >= nearest[2]) return;
            nearest[0] = distance;
            nearest[1] = Math.abs(edges[i + 2] - edges[i]) >= Math.abs(edges[i + 3] - edges[i + 1]) ? 1 : 0;
            nearest[2] = i;
        }

        boolean contains(double x, double y) {
            if (x < minX || x > maxX || y < minY || y > maxY) return false;
            boolean inside = false;
            for (double[] ring : rings) {
                for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                    double ay = ring[i + 1], by = ring[j + 1];
                    if ((ay > y) != (by > y) && x < ring[i] + (y - ay) * (ring[j] - ring[i]) / (by - ay)) inside = !inside;
                }
            }
            return inside;
        }

        /**
         * The smaller of {@code best} and the squared distance from x, y to this part's edges. Edges further
         * than {@code far} may be passed over, so {@code best} must be at most {@code far} squared.
         */
        double nearest(double x, double y, double far, double best) {
            double look = far + 1;
            if (x + look < minX || x - look > maxX || y + look < minY || y - look > maxY) return best;
            if (cells == null) {
                for (int i = 0; i < edges.length; i += 4) best = segment(i, x, y, best);
                return best;
            }
            for (int cy = cell(y - look); cy <= cell(y + look); cy++) {
                for (int cx = cell(x - look); cx <= cell(x + look); cx++) {
                    for (int i : cells[cy * CELLS + cx]) best = segment(i, x, y, best);
                }
            }
            return best;
        }

        private double segment(int i, double x, double y, double best) {
            double ax = edges[i] - x, ay = edges[i + 1] - y, dx = edges[i + 2] - edges[i], dy = edges[i + 3] - edges[i + 1];
            double length = dx * dx + dy * dy;
            double t = length == 0 ? 0 : Math.clamp(-(ax * dx + ay * dy) / length, 0.0, 1.0);
            double cx = ax + t * dx, cy = ay + t * dy;
            return Math.min(best, cx * cx + cy * cy);
        }
    }

    static final FieldTile EMPTY = new FieldTile(List.of());

    /** In name order, one entry for each name. */
    final List<Field> fields;

    private FieldTile(List<Field> fields) { this.fields = fields; }

    static FieldTile read(byte[] data) throws IOException {
        Map<String, List<Ring>> found = new LinkedHashMap<>();
        int[] budget = new int[2];
        CityTile.Reader input = new CityTile.Reader(data, 0, data.length);
        while (input.more()) {
            int tag = input.integer();
            if (tag == 26) layer(input.message(), found, budget);
            else input.skip(tag);
        }
        List<Field> fields = new ArrayList<>(found.size());
        found.forEach((name, rings) -> fields.add(new Field(name, rings)));
        fields.sort(java.util.Comparator.comparing(field -> field.name));
        return new FieldTile(List.copyOf(fields));
    }

    private static void layer(CityTile.Reader layer, Map<String, List<Ring>> found, int[] budget) throws IOException {
        CityTile.Reader records = layer.copy();
        String name = "";
        int extent = EXTENT;
        while (layer.more()) {
            int tag = layer.integer();
            if (tag == 10) name = layer.string();
            else if (tag == 40) extent = layer.integer();
            else layer.skip(tag);
        }
        if (!name.equals("fields")) return;
        if (extent != EXTENT) throw new IOException("Unknown field tile extent");
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        CityTile.Reader features = records.copy();
        CityTile.dictionary(records, keys, values);
        while (features.more()) {
            int tag = features.integer();
            if (tag != 18) {
                features.skip(tag);
                continue;
            }
            if (++budget[0] > MAX_FEATURES) throw new IOException("Too many fields in one tile");
            feature(features.message(), keys, values, found, budget);
        }
    }

    private static void feature(CityTile.Reader f, List<String> keys, List<Object> values,
                                Map<String, List<Ring>> found, int[] budget) throws IOException {
        CityTile.Reader tags = null, geometry = null;
        int type = 0;
        while (f.more()) {
            int tag = f.integer();
            switch (tag) {
                case 18 -> tags = f.message();
                case 24 -> type = f.integer();
                case 34 -> geometry = f.message();
                default -> f.skip(tag);
            }
        }
        if (type != 3 || geometry == null) return;
        String name = null;
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid field attribute");
            if (keys.get(k).equals("id")) name = values.get(v).toString();
        }
        if (name == null || name.isEmpty()) throw new IOException("Field without a name");
        int x = 0, y = 0;
        while (geometry.more()) {
            if (geometry.integer() != 9) throw new IOException("Invalid field ring start");
            x = CityTile.coord(x, geometry.signed());
            y = CityTile.coord(y, geometry.signed());
            int command = geometry.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < 2 || count > 65535 || (budget[1] += count + 1) > MAX_POINTS)
                throw new IOException("Invalid field ring length");
            double[] ring = new double[2 + count * 2];
            ring[0] = x;
            ring[1] = y;
            for (int i = 2; i < ring.length; i += 2) {
                ring[i] = x = CityTile.coord(x, geometry.signed());
                ring[i + 1] = y = CityTile.coord(y, geometry.signed());
            }
            if (geometry.integer() != 15) throw new IOException("Open field polygon");
            Ring inside = clip(ring);
            if (inside != null) found.computeIfAbsent(name, ignored -> new ArrayList<>(1)).add(inside);
        }
    }

    /**
     * The part of a ring inside the tile's square, or null when none of it is (Sutherland-Hodgman, one
     * side at a time). The lines drawn along a side, from where the ring leaves to where it comes back,
     * are marked; an edge the ring already had there is not.
     */
    static Ring clip(double[] ring) {
        // Asked before the cut as well, while the points are whole numbers and a slanted line shows exactly.
        if (onOneLine(ring, 0)) return null;
        boolean[] cut = new boolean[ring.length / 2];
        for (int side = 0; side < 4; side++) {
            int axis = side & 1;
            double line = side < 2 ? 0 : EXTENT;
            boolean keepAbove = side < 2;
            boolean outside = false;
            for (int i = axis; i < ring.length; i += 2) outside |= keepAbove ? ring[i] < line : ring[i] > line;
            if (!outside) continue;
            double[] out = new double[ring.length * 2 + 4];
            boolean[] made = new boolean[ring.length + 2];
            int n = 0;
            double px = ring[ring.length - 2], py = ring[ring.length - 1];
            boolean pin = inside(axis == 0 ? px : py, line, keepAbove);
            // Whether the line arriving at the current point is one an earlier side drew.
            boolean arriving = cut[cut.length - 1];
            for (int i = 0; i < ring.length; i += 2) {
                double x = ring[i], y = ring[i + 1];
                boolean in = inside(axis == 0 ? x : y, line, keepAbove);
                if (in != pin) {
                    double t = (line - (axis == 0 ? px : py)) / (axis == 0 ? x - px : y - py);
                    // Leaving, the next line runs along this side; coming back, it is the rest of the one arriving.
                    made[n / 2] = !in || arriving;
                    out[n++] = axis == 0 ? line : px + t * (x - px);
                    out[n++] = axis == 1 ? line : py + t * (y - py);
                }
                if (in) {
                    made[n / 2] = cut[i / 2];
                    out[n++] = x;
                    out[n++] = y;
                }
                px = x;
                py = y;
                pin = in;
                arriving = cut[i / 2];
            }
            if (n < 6) return null;
            ring = Arrays.copyOf(out, n);
            cut = Arrays.copyOf(made, n / 2);
        }
        // A ring that only ran along the outside is left against the square's sides, covering nothing.
        return flat(ring) || onOneLine(ring, ROUNDING) || emptyAlongSides(ring) ? null : new Ring(ring, cut);
    }

    /** Whether the ring is no wider or no higher than rounding, as one that only touched a corner is. */
    private static boolean flat(double[] ring) {
        double x0 = ring[0], x1 = ring[0], y0 = ring[1], y1 = ring[1];
        for (int i = 2; i < ring.length; i += 2) {
            x0 = Math.min(x0, ring[i]);
            x1 = Math.max(x1, ring[i]);
            y0 = Math.min(y0, ring[i + 1]);
            y1 = Math.max(y1, ring[i + 1]);
        }
        return x1 - x0 < ROUNDING || y1 - y0 < ROUNDING;
    }

    /**
     * Whether no point is more than {@code slack} tile units off the line from the first to the one
     * farthest from it. The farthest, because two cut points can differ by rounding alone and give no line.
     */
    private static boolean onOneLine(double[] ring, double slack) {
        double dx = 0, dy = 0;
        for (int i = 2; i < ring.length; i += 2) {
            double x = ring[i] - ring[0], y = ring[i + 1] - ring[1];
            if (x * x + y * y > dx * dx + dy * dy) {
                dx = x;
                dy = y;
            }
        }
        double limit = slack * Math.hypot(dx, dy);
        for (int i = 2; i < ring.length; i += 2) {
            // The cross product is the distance off the line times the line's length.
            if (Math.abs(dx * (ring[i + 1] - ring[1]) - dy * (ring[i] - ring[0])) > limit) return false;
        }
        return true;
    }

    /**
     * Whether every edge runs along a side of the square and together they enclose nothing, as when a ring
     * from the margin round a corner is cut. Not told by the area alone: the halves of a ring that crosses
     * itself can add up to none.
     */
    private static boolean emptyAlongSides(double[] ring) {
        double area = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            boolean along = ring[i] == ring[j] && (ring[i] == 0 || ring[i] == EXTENT)
                    || ring[i + 1] == ring[j + 1] && (ring[i + 1] == 0 || ring[i + 1] == EXTENT);
            if (!along) return false;
            area += ring[j] * ring[i + 1] - ring[i] * ring[j + 1];
        }
        // A ring that does enclose something along the sides holds the whole square, far more than rounding.
        return Math.abs(area) < 1;
    }

    private static boolean inside(double value, double line, boolean keepAbove) {
        return keepAbove ? value >= line : value <= line;
    }
}

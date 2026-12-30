package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.GlobeProjection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntBinaryOperator;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The landmarks of {@link Landmark#ALL} in one world: where they stand, which way they face there, and what they put in
 * each column, near and far. A block and a voxel ask the same model how much of them is filled, so nothing depends on
 * which chunk asks, or when.
 */
final class Landmarks {
    /** Kept with a world. A change to what is drawn under it needs a new one. */
    static final String ID = "v1";

    /** What a landmark needs from the world around it, at full precision, as long as it takes to load. */
    interface Ground {
        int land(int x, int z);
        /** The top block of the highest mapped building over a block, of those up to a height, or {@link Integer#MIN_VALUE}. */
        int mappedTop(int x, int z, int height);
    }

    private static final int COARSE = 4;
    private static final long RETRY = 30_000_000_000L;
    private static final double METRES = 20;

    private final List<Placed> placed = new ArrayList<>();
    private final int sea;

    Landmarks(GlobeProjection grid, int sea) { this(grid, sea, Landmark.ALL); }

    Landmarks(GlobeProjection grid, int sea, List<Landmark> all) {
        this.sea = sea;
        for (Landmark mark : all) {
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            if (at == null) continue;
            double up = Math.toDegrees(METRES/6_371_008.8), over = up/Math.cos(Math.toRadians(mark.latitude()));
            double[] n = grid.toBlock(mark.latitude()+up, mark.longitude()), s = grid.toBlock(mark.latitude()-up, mark.longitude());
            double[] e = grid.toBlock(mark.latitude(), mark.longitude()+over), w = grid.toBlock(mark.latitude(), mark.longitude()-over);
            if (n == null || s == null || e == null || w == null) continue;
            // Directions come from the projection, but lengths from what the rest of the city uses for a metre there.
            double metre = 1/grid.groundMetresPerBlock(at[0], at[1]);
            double[] east = unit(e[0]-w[0], e[1]-w[1], metre), north = unit(n[0]-s[0], n[1]-s[1], metre);
            double turn = Math.toRadians(mark.bearing()), sin = Math.sin(turn), cos = Math.cos(turn);
            double rx = east[0]*cos - north[0]*sin, rz = east[1]*cos - north[1]*sin;
            double fx = east[0]*sin + north[0]*cos, fz = east[1]*sin + north[1]*cos;
            // A cylindrical world goes on past its edge with the same places again.
            int around = grid.wrapsEastWest() ? 1 : 0;
            for (int k = -around; k <= around; k++)
                placed.add(new Placed(mark, at[0] + k*grid.worldWidthBlocks(), at[1], rx, rz, fx, fz));
        }
    }

    private static double[] unit(double x, double z, double length) {
        double by = length/Math.hypot(x, z);
        return new double[] {x*by, z*by};
    }

    /** Whether any landmark could have something in a square. This is all it costs everywhere else. */
    boolean near(int x0, int z0, int width) {
        for (Placed p : placed) if (p.near(x0, z0, width)) return true;
        return false;
    }

    /** What stands in one column of cells, or null if no landmark is near it. */
    @Nullable Stamp stamp(int x0, int z0, int step, Ground ground) {
        Stamp out = null;
        for (Placed p : placed) if (p.near(x0, z0, 16*step)) {
            if (out == null) out = new Stamp(x0, z0, step);
            p.stamp(p.close(ground), out);
        }
        return out;
    }

    /**
     * The same for a coarse or passing column, where the map's buildings are not drawn.
     *
     * @param ground the real ground, or null not to wait for it
     * @param drawn  the ground that is drawn there, for a guess until the real one is known
     */
    @Nullable Stamp distant(int x0, int z0, int step, @Nullable Ground ground, IntBinaryOperator drawn) {
        Stamp out = null;
        // One cell more on each side, whose ground a far column asks about too.
        for (Placed p : placed) if (p.near(x0-step, z0-step, 18*step)) {
            if (out == null) out = new Stamp(x0, z0, step);
            Seat seat = p.distant(ground);
            if (seat == null) {
                seat = p.sit(drawn, null);
                out.guessed = true;
            }
            p.stamp(seat, out);
        }
        return out;
    }

    /** False while a column drawn from a guess had better stay as it is. */
    boolean ready(int x0, int z0, int width) {
        for (Placed p : placed) if (p.near(x0, z0, width) && p.far == null && System.nanoTime() - p.tried < RETRY) return false;
        return true;
    }

    /** Where a landmark stands: the middle of its foot, the first block over what it stands on, and its shape there. */
    private record Seat(double x, double z, int y, LandmarkModel model, ConcurrentHashMap<Long, Shape> shapes) {
        Seat(double x, double z, int y, LandmarkModel model) { this(x, z, y, model, new ConcurrentHashMap<>()); }
    }

    /** A landmark in this world. Everything about it is worked out from the world's own settings and data. */
    private final class Placed {
        final Landmark mark;
        final double x, z, rx, rz, fx, fz;
        /** Back from blocks to the model's metres. */
        final double ix, iz, jx, jz;
        final double minX, maxX, minZ, maxZ;
        volatile Seat near, far;
        volatile long tried;

        Placed(Landmark mark, double x, double z, double rx, double rz, double fx, double fz) {
            this.mark = mark;
            this.x = x; this.z = z;
            this.rx = rx; this.rz = rz; this.fx = fx; this.fz = fz;
            double det = rx*fz - fx*rz;
            ix = fz/det; iz = -fx/det;
            jx = -rz/det; jz = rx/det;
            double reach = mark.reach() + (mark.footing() == Landmark.Footing.SUMMIT ? Landmark.SUMMIT_REACH : 0);
            // One voxel to spare: a cell at the edge can be filled for the sake of a thin part.
            double wide = reach*Math.hypot(rx, fx) + 1, deep = reach*Math.hypot(rz, fz) + 1;
            minX = x-wide; maxX = x+wide; minZ = z-deep; maxZ = z+deep;
        }

        boolean near(int x0, int z0, int width) { return x0 <= maxX && z0 <= maxZ && (double) x0+width >= minX && (double) z0+width >= minZ; }

        Seat close(Ground ground) {
            Seat known = near;
            if (known != null) return known;
            return near = mark.figure() == null ? settled(ground) : sit(ground::land, ground);
        }

        private Seat settled(Ground ground) {
            Seat known = far;
            return known != null ? known : (far = sit(ground::land, null));
        }

        @Nullable Seat distant(@Nullable Ground ground) {
            Seat known = far;
            if (known != null || ground == null) return known;
            try { return settled(ground); }
            catch (MissingTerrainException missing) {
                tried = System.nanoTime();
                return null;
            }
        }

        /** @param ground for the map's own buildings, or null where they are not drawn */
        Seat sit(IntBinaryOperator land, @Nullable Ground ground) {
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
            switch (mark.footing()) {
                case SEA: return new Seat(x, z, sea+1, mark.whole().get());
                case MAPPED_TOP:
                    int floor = land.applyAsInt(bx, bz), high = -(int) mark.whole().get().floor, usual = floor + high;
                    int top = ground == null ? Integer.MIN_VALUE : ground.mappedTop(bx, bz, high + 12);
                    // Something much lower is not what it stands on.
                    if (Math.abs((long) top - usual) <= 12) return new Seat(x, z, top+1, mark.figure().get());
                    return new Seat(x, z, usual+1, mark.whole().get());
                default: return summit(land);
            }
        }

        private Seat summit(IntBinaryOperator land) {
            double bestX = 0, bestZ = 0;
            int best = Integer.MIN_VALUE;
            for (int step : new int[] {16, 4, 1}) {
                double cx = bestX, cz = bestZ;
                int reach = step == 16 ? Landmark.SUMMIT_REACH/16 : 5;
                for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                    double mx = cx + i*step, mz = cz + j*step;
                    if (Math.hypot(mx, mz) > Landmark.SUMMIT_REACH) continue;
                    int y = land.applyAsInt((int) Math.floor(x + mx*rx + mz*fx), (int) Math.floor(z + mx*rz + mz*fz));
                    // On a level top, the place nearest to the real one.
                    if (y < best || y == best && Math.hypot(mx, mz) >= Math.hypot(bestX, bestZ)) continue;
                    best = y;
                    bestX = mx;
                    bestZ = mz;
                }
            }
            return new Seat(x + bestX*rx + bestZ*fx, z + bestX*rz + bestZ*fz, best+1, mark.whole().get());
        }

        void stamp(Seat seat, Stamp out) {
            int x0 = out.x0, z0 = out.z0, step = out.step;
            out.places.add(this);
            out.seats.add(seat);
            LandmarkModel model = seat.model;
            for (int i = 0; i < 256; i++) {
                int cellX = x0 + (i & 15)*step, cellZ = z0 + (i >> 4)*step;
                Shape shape = shape(seat, cellX, cellZ, step);
                if (shape == Shape.NONE) continue;
                Column made = new Column(shape, seat.y + shape.top, step, model.grounded && shape.bottom() <= model.floor);
                // Two that overlap: the higher one, whatever the order of the table.
                if (out.cells[i] == null || made.top > out.cells[i].top) out.cells[i] = made;
            }
        }

        private Shape shape(Seat seat, int cellX, int cellZ, int step) {
            if (step < 1 << COARSE) return sample(seat, cellX, cellZ, step);
            // Few and costly, and asked for by each column around them.
            return seat.shapes.computeIfAbsent(((long) (cellX/step) << 36) ^ ((long) (cellZ/step) & 0xfffffffL) << 8 ^ Integer.numberOfTrailingZeros(step), k -> sample(seat, cellX, cellZ, step));
        }

        private Shape sample(Seat seat, int cellX, int cellZ, int step) {
            LandmarkModel model = seat.model;
            double ox = cellX - seat.x, oz = cellZ - seat.z;
            // The cell's own extent in the model's metres.
            double midX = (ox+step*.5)*ix + (oz+step*.5)*iz, midZ = (ox+step*.5)*jx + (oz+step*.5)*jz;
            double halfX = step*.5*(Math.abs(ix)+Math.abs(iz)), halfZ = step*.5*(Math.abs(jx)+Math.abs(jz));
            if (midX+halfX < model.minX || midX-halfX > model.maxX() || midZ+halfZ < model.minZ || midZ-halfZ > model.maxZ()) return Shape.NONE;
            int side = Math.clamp((int) Math.ceil(step*2*Math.hypot(ix, iz)), 2, 16), width = model.matters.size() + 1;
            int[] pile = null;
            for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                double wx = ox + (i+.5)*step/side, wz = oz + (j+.5)*step/side;
                int column = model.column(wx*ix + wz*iz, wx*jx + wz*jz);
                if (column < 0 || model.empty(column)) continue;
                if (pile == null) pile = new int[(model.rows+1)*width];
                model.pile(column, pile);
            }
            int blocks = (model.rows+1)/2;
            int[] forced = null;
            for (LandmarkModel.Line line : model.lines) {
                if (!line.in(step)) continue;
                int parts = (int) Math.ceil(line.length()*4);
                for (int k = 0; k <= parts; k++) {
                    double t = k/(double) parts, mx = line.x0() + t*(line.x1()-line.x0()), mz = line.z0() + t*(line.z1()-line.z0());
                    double wx = seat.x + mx*rx + mz*fx - cellX, wz = seat.z + mx*rz + mz*fz - cellZ;
                    if (wx < 0 || wz < 0 || wx >= step || wz >= step) continue;
                    int y = (int) Math.floor(line.y0() + t*(line.y1()-line.y0()) - model.floor);
                    if (y < 0 || y >= blocks) continue;
                    if (forced == null) forced = new int[blocks];
                    forced[y] = line.matter();
                }
            }
            if (pile == null && forced == null) return Shape.NONE;
            // Half a block, but a little less of a voxel: the sides of a big thing should not come and go with the distance.
            double enough = (step == 1 ? .5 : .4)*side*side;
            int top = blocks-1;
            while (top >= 0 && (forced == null || forced[top] == 0) && filled(pile, width, top, 1) < enough) top--;
            if (top < 0) return Shape.NONE;
            int rows = Math.ceilDiv(top+1, step), last = -1;
            LandmarkModel.Matter[] matters = new LandmarkModel.Matter[rows];
            for (int row = 0; row < rows; row++) {
                int from = top+1 - (row+1)*step, held = 0;
                for (int y = Math.max(0, from); y < from+step; y++) if (forced != null && forced[y] != 0) held = forced[y];
                // Only the part of the lowest voxel over the foot counts, or it could end in the air.
                int over = Math.min(step, from+step);
                if (row > 0 && held == 0 && filled(pile, width, from+step-over, over) < enough*over) continue;
                int best = held, most = 0;
                if (pile != null) for (int m = 1; m < width; m++) {
                    int sum = 0;
                    for (int r = Math.max(0, from)*2; r < (from+step)*2; r++) sum += pile[r*width + m];
                    if (sum*model.matters.get(m-1).weight() > most) { most = sum*model.matters.get(m-1).weight(); best = m; }
                }
                matters[row] = model.matters.get(best-1);
                last = row;
            }
            return new Shape((int) model.floor + top, last+1 == rows ? matters : Arrays.copyOf(matters, last+1), step);
        }

        /** How many samples are filled in these blocks, where one that is filled to the top counts as one a block. */
        private static double filled(@Nullable int[] pile, int width, int from, int count) {
            if (pile == null) return 0;
            int sum = 0;
            for (int i = from*2*width; i < (from+count)*2*width; i++) sum += pile[i];
            return sum*.5;
        }
    }

    /** One cell of a landmark, whatever the ground is: rows of one voxel each, down from its exact top over the foot. */
    private record Shape(int top, LandmarkModel.Matter[] rows, int step) {
        static final Shape NONE = new Shape(0, new LandmarkModel.Matter[0], 1);
        int bottom() { return top+1 - rows.length*step; }
    }

    /** All that landmarks do to one column of cells. */
    static final class Stamp {
        final Column[] cells = new Column[256];
        /** Drawn on a guess of the ground, to be made again once {@link #ready}. */
        boolean guessed;
        private final int x0, z0, step;
        private final List<Placed> places = new ArrayList<>(1);
        private final List<Seat> seats = new ArrayList<>(1);

        private Stamp(int x0, int z0, int step) {
            this.x0 = x0;
            this.z0 = z0;
            this.step = step;
        }

        /** Whether a landmark fills a cell, also one just outside the column. */
        boolean fills(int i, int j) {
            if (i >= 0 && j >= 0 && i < 16 && j < 16) return cells[j*16 + i] != null;
            for (int k = 0; k < places.size(); k++)
                if (places.get(k).shape(seats.get(k), x0 + i*step, z0 + j*step, step) != Shape.NONE) return true;
            return false;
        }

        /**
         * Whether the horizon makes up no district in a cell: where a landmark is, and right beside one that brings its own
         * ground, whose quay counts as built-up land. Past 32 m a cell is more than that quay.
         */
        boolean clears(int i, int j) {
            if (fills(i, j)) return true;
            if (step > 32) return false;
            for (int k = 0; k < places.size(); k++) if (places.get(k).mark.footing() == Landmark.Footing.SEA)
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++)
                    if (places.get(k).shape(seats.get(k), x0 + (i+di)*step, z0 + (j+dj)*step, step) != Shape.NONE) return true;
            return false;
        }

        /** Whether a mapped building makes way for a landmark. The same for each column it reaches into. */
        boolean claims(CitySource.Building building) {
            double minX = Double.MAX_VALUE, minZ = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
            for (double[] ring : building.rings()) for (int i = 0; i < ring.length; i += 2) {
                minX = Math.min(minX, ring[i]); maxX = Math.max(maxX, ring[i]);
                minZ = Math.min(minZ, ring[i+1]); maxZ = Math.max(maxZ, ring[i+1]);
            }
            for (int i = 0; i < places.size(); i++) {
                Placed p = places.get(i);
                Seat seat = seats.get(i);
                // One that goes on where nobody asks the landmark would be cut in half.
                if (minX < p.minX || minZ < p.minZ || maxX > p.maxX || maxZ > p.maxZ) continue;
                double dx = (minX+maxX)*.5 - seat.x, dz = (minZ+maxZ)*.5 - seat.z;
                if (p.mark.claim().takes(dx*p.ix + dz*p.iz, dx*p.jx + dz*p.jz, building.height())) return true;
            }
            return false;
        }
    }

    /** A landmark in one cell of a plan. */
    static final class Column {
        private static final BlockState FILL = Blocks.STONE.defaultBlockState();
        private final Shape shape;
        private final int step;
        /** The highest block and the lowest. */
        final int top, low;
        /** Whether it stands on the ground here, which then goes up to it, rather than over it or on a building. */
        final boolean grounded;

        private Column(Shape shape, int top, int step, boolean grounded) {
            this.shape = shape;
            this.top = top;
            this.step = step;
            this.grounded = grounded;
            low = top+1 - shape.rows.length*step;
        }

        /** Rows go down from the row the top is in. The engine then lowers a far cell until its top is where it should be. */
        private int row(int y) { return Math.floorDiv(top, step) - Math.floorDiv(y, step); }
        boolean over(int y) { return row(y) < 0; }
        boolean under(int y) { return row(y) >= shape.rows.length; }
        /** Where the middle of a voxel ends up once the cell is lowered. */
        int shown(int y) { return step == 1 ? y : top + 1 + (step >> 1) - (row(y)+1)*step; }
        @Nullable BlockState state(int y, CitySampling purpose) {
            LandmarkModel.Matter matter = shape.rows[row(y)];
            return matter == null ? null : purpose == CitySampling.FAR ? matter.far() : matter.near();
        }
        BlockState fill() { return FILL; }
    }
}

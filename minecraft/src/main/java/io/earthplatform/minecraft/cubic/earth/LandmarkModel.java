package io.earthplatform.minecraft.cubic.earth;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * One landmark as solid matter in metres, the same for every world: x to its own right, y up from its foot, z ahead.
 * Kept as runs in half-metre columns, so a block or a voxel of any size can ask how much of it is filled.
 */
final class LandmarkModel {
    /** Half-metre cells to a metre. */
    static final int FINE = 2;

    /** What a part is made of. A far voxel takes the matter that has most weight in it, so a heavier one shows up early. */
    record Matter(BlockState near, BlockState far, int weight) {
        static Matter of(Block block) { return of(block, block, 1); }
        static Matter of(Block near, Block far, int weight) {
            return new Matter(near.defaultBlockState(), far.defaultBlockState(), weight);
        }
    }

    /**
     * A thin part, as an arm or a ray. In voxels from one size to another it is drawn in every one its line goes through, so
     * that it never breaks up or gets lost between their centres.
     */
    record Line(double x0, double y0, double z0, double x1, double y1, double z1, int matter, int finest, int coarsest) {
        boolean in(int step) { return step >= finest && step <= coarsest; }
        /** Whether it can have anything in a box of the model's metres. */
        boolean near(double minX, double maxX, double minZ, double maxZ) {
            return Math.max(x0, x1) >= minX && Math.min(x0, x1) <= maxX && Math.max(z0, z1) >= minZ && Math.min(z0, z1) <= maxZ;
        }
        double length() { return Math.sqrt((x1-x0)*(x1-x0) + (y1-y0)*(y1-y0) + (z1-z0)*(z1-z0)); }
    }

    final List<Matter> matters;
    final List<Line> lines;
    /** The corner of the first column, in metres, and how many columns there are each way. */
    final double minX, minZ;
    final int nx, nz;
    /** Half-metre rows, counted from {@link #floor}. */
    final int rows;
    /** The height of the lowest row and of the top. */
    final double floor, top;
    /** Runs of one column after another: end row and matter, 0 for nothing. */
    private final short[] ends;
    private final byte[] kinds;
    private final int[] first;

    private LandmarkModel(Builder b) {
        matters = List.copyOf(b.matters);
        lines = List.copyOf(b.lines);
        minX = b.minX;
        minZ = b.minZ;
        nx = b.nx;
        nz = b.nz;
        floor = b.floor;
        first = new int[nx*nz + 1];
        short[] e = new short[1024];
        byte[] k = new byte[1024];
        int n = 0, highest = 0;
        for (int c = 0; c < nx*nz; c++) {
            first[c] = n;
            byte[] cells = b.cells[c];
            for (int r = 0; r < cells.length; ) {
                byte kind = cells[r];
                int end = r + 1;
                while (end < cells.length && cells[end] == kind) end++;
                if (kind == 0 && end == cells.length) break;
                if (n == e.length) { e = Arrays.copyOf(e, n*2); k = Arrays.copyOf(k, n*2); }
                e[n] = (short) end;
                k[n++] = kind;
                if (kind != 0) highest = Math.max(highest, end);
                r = end;
            }
        }
        first[nx*nz] = n;
        ends = Arrays.copyOf(e, n);
        kinds = Arrays.copyOf(k, n);
        rows = highest;
        top = floor + rows/(double)FINE;
    }

    double maxX() { return minX + nx/(double)FINE; }
    double maxZ() { return minZ + nz/(double)FINE; }

    /** The column over a point, or -1 outside the model. */
    int column(double x, double z) {
        int i = (int) Math.floor((x-minX)*FINE), j = (int) Math.floor((z-minZ)*FINE);
        return i < 0 || j < 0 || i >= nx || j >= nz ? -1 : j*nx + i;
    }
    boolean empty(int column) { return first[column] == first[column+1]; }
    /** Whether a column is filled from its lowest row. */
    boolean stands(int column) { return !empty(column) && kinds[first[column]] != 0; }
    /** Adds a column to a pile: for each half-metre row and matter, how many columns have it there. */
    void pile(int column, int[] into) {
        int width = matters.size() + 1, from = 0;
        for (int i = first[column]; i < first[column+1]; i++) {
            if (kinds[i] != 0) for (int r = from; r < ends[i]; r++) into[r*width + kinds[i]]++;
            from = ends[i];
        }
    }
    int runs() { return ends.length; }

    /** Whether a point is within an outline: x and z of each corner in turn. */
    static boolean within(double[] ring, double x, double z) {
        boolean in = false;
        for (int i = 0, j = ring.length-2; i < ring.length; j = i, i += 2) {
            double xi = ring[i], zi = ring[i+1], xj = ring[j], zj = ring[j+1];
            if (zi > z != zj > z && x < (xj-xi)*(z-zi)/(zj-zi) + xi) in = !in;
        }
        return in;
    }
    /** How far a point is from an outline, with or without the side from its last corner to its first. */
    static double edge(double[] ring, boolean closed, double x, double z) {
        double best = Double.MAX_VALUE;
        for (int i = closed ? 0 : 2, j = closed ? ring.length-2 : 0; i < ring.length; j = i, i += 2) {
            double dx = ring[i]-ring[j], dz = ring[i+1]-ring[j+1];
            double t = Math.clamp(((x-ring[j])*dx + (z-ring[j+1])*dz)/(dx*dx + dz*dz), 0, 1);
            best = Math.min(best, Math.hypot(x-ring[j]-t*dx, z-ring[j+1]-t*dz));
        }
        return best;
    }

    /** Whether a point is inside a part. */
    @FunctionalInterface interface Solid { boolean has(double x, double y, double z); }
    /** What is at a point of a part. */
    @FunctionalInterface interface Paint { int at(double x, double y, double z); }

    /** Later parts replace what is there already. */
    static final class Builder {
        private final double minX, minZ, floor;
        private final int nx, nz, rows;
        /** By column, each only as high as anything in it. */
        private final byte[][] cells;
        private final List<Matter> matters = new ArrayList<>();
        private final List<Line> lines = new ArrayList<>();

        Builder(double minX, double maxX, double floor, double maxY, double minZ, double maxZ) {
            this.minX = Math.floor(minX);
            this.minZ = Math.floor(minZ);
            this.floor = floor;
            nx = (int) Math.ceil((maxX-this.minX)*FINE);
            nz = (int) Math.ceil((maxZ-this.minZ)*FINE);
            rows = (int) Math.ceil((maxY-floor)*FINE);
            cells = new byte[nx*nz][];
            Arrays.fill(cells, new byte[0]);
        }

        int matter(Matter matter) {
            matters.add(matter);
            return matters.size();
        }
        int matter(Block block) { return matter(Matter.of(block)); }

        /** Fills what a solid has within a box. A paint of 0 clears. */
        Builder add(double x0, double x1, double y0, double y1, double z0, double z1, Solid solid, Paint paint) {
            int i0 = Math.max(0, (int) Math.floor((x0-minX)*FINE)), i1 = Math.min(nx, (int) Math.ceil((x1-minX)*FINE));
            int j0 = Math.max(0, (int) Math.floor((z0-minZ)*FINE)), j1 = Math.min(nz, (int) Math.ceil((z1-minZ)*FINE));
            int r0 = Math.max(0, (int) Math.floor((y0-floor)*FINE)), r1 = Math.min(rows, (int) Math.ceil((y1-floor)*FINE));
            for (int j = j0; j < j1; j++) for (int i = i0; i < i1; i++) {
                double x = minX + (i+.5)/FINE, z = minZ + (j+.5)/FINE;
                byte[] column = cells[j*nx + i];
                for (int r = r0; r < r1; r++) {
                    double y = floor + (r+.5)/FINE;
                    if (!solid.has(x, y, z)) continue;
                    if (r >= column.length) column = Arrays.copyOf(column, Math.min(rows, Math.max(r+1, column.length*3/2)));
                    column[r] = (byte) paint.at(x, y, z);
                }
                cells[j*nx + i] = column;
            }
            return this;
        }
        Builder add(double x0, double x1, double y0, double y1, double z0, double z1, Solid solid, int matter) {
            return add(x0, x1, y0, y1, z0, z1, solid, (x, y, z) -> matter);
        }

        Builder box(double x0, double x1, double y0, double y1, double z0, double z1, int matter) {
            return add(x0, x1, y0, y1, z0, z1, (x, y, z) -> x >= x0 && x < x1 && y >= y0 && y < y1 && z >= z0 && z < z1, matter);
        }

        /** An upright slab, its long side along a direction in degrees from ahead to the right. */
        Builder slab(double x, double z, double half, double thick, double along, double y0, double y1, int matter) {
            double sin = Math.sin(Math.toRadians(along)), cos = Math.cos(Math.toRadians(along)), r = Math.hypot(half, thick);
            return add(x-r, x+r, y0, y1, z-r, z+r, (px, py, pz) -> py >= y0 && py < y1
                    && Math.abs((px-x)*sin + (pz-z)*cos) <= half && Math.abs((px-x)*cos - (pz-z)*sin) <= thick, matter);
        }

        Builder ball(double x, double y, double z, double rx, double ry, double rz, Paint paint) {
            return add(x-rx, x+rx, y-ry, y+ry, z-rz, z+rz, (px, py, pz) -> sq((px-x)/rx) + sq((py-y)/ry) + sq((pz-z)/rz) <= 1, paint);
        }

        /** A limb from one point to another, round, that can get thicker or thinner. */
        Builder limb(double x0, double y0, double z0, double r0, double x1, double y1, double z1, double r1, Paint paint) {
            double dx = x1-x0, dy = y1-y0, dz = z1-z0, length = dx*dx + dy*dy + dz*dz, r = Math.max(r0, r1);
            return add(Math.min(x0,x1)-r, Math.max(x0,x1)+r, Math.min(y0,y1)-r, Math.max(y0,y1)+r, Math.min(z0,z1)-r, Math.max(z0,z1)+r,
                    (x, y, z) -> {
                        double t = Math.clamp(((x-x0)*dx + (y-y0)*dy + (z-z0)*dz)/length, 0, 1);
                        return sq(x-x0-t*dx) + sq(y-y0-t*dy) + sq(z-z0-t*dz) <= sq(r0 + t*(r1-r0));
                    }, paint);
        }

        Builder line(double x0, double y0, double z0, double x1, double y1, double z1, int matter, int coarsest) {
            return line(x0, y0, z0, x1, y1, z1, matter, 1, coarsest);
        }
        Builder line(double x0, double y0, double z0, double x1, double y1, double z1, int matter, int finest, int coarsest) {
            lines.add(new Line(x0, y0, z0, x1, y1, z1, matter, finest, coarsest));
            return this;
        }

        LandmarkModel build() { return new LandmarkModel(this); }

        static double sq(double v) { return v*v; }
    }
}

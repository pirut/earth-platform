package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;

/** One storey of a building that is no home. Its flats are planned when somebody first looks into them. */
final class Storey {
    private final Premises premises;
    private final int floor, layers, plane;
    /** Column by column, as cubes are filled that way. */
    private final short[] cells;
    /** What each column is, see {@link StoreyMaker}. */
    private final short[] label;
    private final long seed;
    private final AtomicReferenceArray<HomePlan> flats;
    /** The first and last column and row of each flat. */
    private final short[] bounds;
    /** Told when a flat cannot be planned. Set before anybody else gets to see this storey. */
    Consumer<RuntimeException> broken = bug -> { throw bug; };
    /** Where the heap its flats take is counted. Set at the same time. */
    AtomicLong held = new AtomicLong();

    Storey(Premises premises, int floor, int layers, short[] cells, short[] label, int flats, long seed) {
        this.premises = premises;
        this.floor = floor;
        this.layers = layers;
        this.label = label;
        this.seed = seed;
        plane = label.length;
        this.cells = new short[plane * layers];
        for (int h = 0, from = 0; h < layers; h++) for (int i = 0; i < plane; i++) this.cells[i * layers + h] = cells[from++];
        this.flats = flats == 0 ? null : new AtomicReferenceArray<>(flats);
        bounds = new short[4 * flats];
        for (int k = 0; k < bounds.length; k += 2) {
            bounds[k] = Short.MAX_VALUE;
            bounds[k + 1] = -1;
        }
        if (flats > 0) for (int i = 0; i < plane; i++) if (label[i] > StoreyMaker.FLATS) {
            int k = 4 * (label[i] - StoreyMaker.FLATS - 1), x = i % premises.width(), z = i / premises.width();
            bounds[k] = (short) Math.min(bounds[k], x);
            bounds[k + 1] = (short) Math.max(bounds[k + 1], x);
            bounds[k + 2] = (short) Math.min(bounds[k + 2], z);
            bounds[k + 3] = (short) Math.max(bounds[k + 3], z);
        }
    }

    /** No room at all, for a storey of which not even {@link StoreyMaker#hall} can be made. */
    static Storey filled(Premises premises, int floor) {
        byte[] in = premises.cells(floor);
        int layers = Math.min(premises.heights()[floor], StoreyMaker.LAYERS);
        short[] cells = new short[in.length * layers], label = new short[in.length];
        for (int i = 0; i < in.length; i++) if (in[i] == HomeShape.INSIDE) {
            label[i] = StoreyMaker.SOLID;
            for (int h = 1; h < layers; h++) cells[h * in.length + i] = HomeCell.WALL;
        }
        return new Storey(premises, floor, layers, cells, label, 0, 0);
    }

    int at(int i, int height) {
        int flat = flat(i);
        if (flat > 0) {
            HomePlan home = plan(flat);
            if (home == HomePlan.NOTHING) return height == 0 ? HomeCell.EMPTY : HomeCell.WALL;
            int cell = home.at(premises.minX() + i % premises.width(), 0, height, premises.minZ() + i / premises.width());
            if (cell != HomeCell.EMPTY || height == 0) return cell;
        }
        if (height < layers) return cells[i * layers + height];
        // Over the highest layer walls go on, and lamps hang from chains.
        int below = cells[(i + 1) * layers - 1];
        return below == HomeCell.WALL ? below : HomeCell.element(below) == Element.LIGHT ? HomeCell.piece(Furniture.CHAIN, Side.NORTH, 0) : HomeCell.AIR;
    }

    int flat(int i) { return Math.max(0, label[i] - StoreyMaker.FLATS); }

    Room room(int i, int x, int z) { return flat(i) == 0 ? null : plan(flat(i)).room(x, 0, z); }

    /** About how much heap it holds without its flats. */
    int bytes() { return 120 + 2 * (cells.length + label.length + bounds.length) + (flats == null ? 0 : 16 + 4 * flats.length()); }

    /** Plans the flats in some columns, or if it may not, tells whether that is done. */
    boolean plan(int x0, int z0, int x1, int z1, boolean make) {
        if (flats != null) for (int z = z0; z <= z1; z++) for (int x = x0, last = 0; x <= x1; x++) {
            int flat = flat(z * premises.width() + x);
            if (flat == 0 || flat == last || flats.get((last = flat) - 1) != null) continue;
            if (!make || Thread.currentThread().isInterrupted()) return false;
            plan(flat);
        }
        return true;
    }

    /** What is planned in time by {@link Storeys#plan}, and here only if nobody asked for that. */
    private HomePlan plan(int flat) {
        HomePlan found = flats.get(flat - 1);
        if (found != null) return found;
        found = make(flat);
        if (!flats.compareAndSet(flat - 1, null, found)) return flats.get(flat - 1);
        held.addAndGet(found.bytes());
        return found;
    }

    /** A flat that cannot be planned is filled, as nobody could say where its door is. */
    private HomePlan make(int flat) {
        try { return HomePlanner.plan(shape(flat)); }
        catch (RuntimeException bug) {
            broken.accept(bug);
            return HomePlan.NOTHING;
        }
    }

    /** Whether there is such a flat. Some have become a hall. */
    boolean has(int flat) { return bounds[4 * flat - 3] >= 0; }

    /** A flat as the planner of homes sees one: its front door is in a wall to the corridor. */
    HomeShape shape(int flat) {
        int width = premises.width(), own = StoreyMaker.FLATS + flat, k = 4 * flat - 4;
        int x0 = Math.max(0, bounds[k] - 2), x1 = Math.min(width - 1, bounds[k + 1] + 2), z0 = Math.max(0, bounds[k + 2] - 2), z1 = Math.min(premises.depth() - 1, bounds[k + 3] + 2);
        byte[] in = premises.cells(floor);
        int glass = 1 << premises.tier()[floor];
        var shape = new HomeShape.Builder(premises.minX() + x0, premises.minZ() + z0, x1 - x0 + 1, z1 - z0 + 1).seed(seed + flat * 0x9e3779b97f4a7c15L).use(HomeUse.TERRACED)
                .floors(premises.heights()[floor]);
        for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            int i = z * width + x, wx = premises.minX() + x, wz = premises.minZ() + z;
            boolean wall = cells[i * layers + 1] == HomeCell.WALL;
            // What is not its own wall no door may go through, see below.
            if (label[i] == own && !wall) shape.inside(wx, wz);
            else if (label[i] == own) {
                shape.outerWall(wx, wz);
                for (Side s : Side.values()) if (corridor(x + s.dx, z + s.dz)) shape.street(wx, wz);
            } else if (in[i] == HomeShape.OUTER_WALL) {
                shape.outerWall(wx, wz);
                if ((premises.glass()[i] & glass) != 0) shape.window(wx, 0, wz);
            } else if (wall) shape.outerWall(wx, wz);
        }
        return shape.ways((x, z, out) -> doorway(x - premises.minX(), z - premises.minZ(), out, own) ? 0 : HomeShape.Ways.NONE).build();
    }

    /** Whether a door of a flat can lead out to a block: into a corridor, and through no wall but its own. */
    private boolean doorway(int x, int z, Side out, int own) {
        if (!corridor(x, z) || !HomeCell.passable(cells[(z * premises.width() + x) * layers + 1])) return false;
        for (int k = 1; k < 6; k++) {
            int i = (z - k * out.dz) * premises.width() + x - k * out.dx;
            if (label[i] != own) return false;
            if (cells[i * layers + 1] != HomeCell.WALL) return true;
        }
        return false;
    }

    private boolean corridor(int x, int z) {
        return x >= 0 && z >= 0 && x < premises.width() && z < premises.depth() && label[z * premises.width() + x] == StoreyMaker.OPEN;
    }
}

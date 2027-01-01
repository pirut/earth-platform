package io.earthplatform.minecraft.cubic.earth.rooms;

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

    /** One hall with nothing but lamps, for a storey that nobody knows how to plan. Every row and column has one each eleven blocks. */
    static Storey bare(Premises premises, int floor) {
        byte[] in = premises.cells(floor);
        int size = in.length, height = premises.heights()[floor], layers = Math.min(height, StoreyMaker.LAYERS);
        short[] cells = new short[size * layers], label = new short[size];
        for (int i = 0; i < size; i++) if (in[i] == HomeShape.INSIDE) {
            label[i] = StoreyMaker.OPEN;
            for (int h = 1; h < layers; h++) cells[h * size + i] = HomeCell.AIR;
            if ((i % premises.width() + 3 * (i / premises.width())) % 11 == 0) cells[(layers - 1) * size + i] = HomeCell.light(Mount.CEILING, Side.NORTH);
        }
        for (int k = 0; k < premises.shafts().size(); k++) if (premises.last(k) >= floor) {
            Shaft shaft = premises.shafts().get(k);
            for (int along = 0; along <= 4; along++) for (int across = -1; across <= 2; across++) {
                int i = premises.index(shaft.x() + along * shaft.into().dx + across * shaft.side().dx, shaft.z() + along * shaft.into().dz + across * shaft.side().dz);
                if (label[i] != StoreyMaker.OPEN) continue;
                boolean stairs = along < 4 && (across == 0 || across == 1);
                label[i] = stairs ? StoreyMaker.SHAFT : StoreyMaker.WALLS;
                for (int h = 1; h < layers; h++) cells[h * size + i] = stairs ? HomeCell.AIR : HomeCell.WALL;
            }
        }
        if (floor == 0) for (Premises.Way way : premises.ways()) if (way.up()) cells[size + premises.index(way.x(), way.z())] = HomeCell.stair(way.out().opposite());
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

    /** Plans the flats in some columns, or if it may not, tells whether that is done. Gives the heap the new ones take, or -1. */
    long plan(int x0, int z0, int x1, int z1, boolean make) {
        long bytes = 0;
        if (flats != null) for (int z = z0; z <= z1; z++) for (int x = x0, last = 0; x <= x1; x++) {
            int flat = flat(z * premises.width() + x);
            if (flat == 0 || flat == last || flats.get((last = flat) - 1) != null) continue;
            if (!make) return -1;
            if (Thread.currentThread().isInterrupted()) return -1;
            HomePlan made = make(flat);
            if (flats.compareAndSet(flat - 1, null, made)) bytes += made.bytes();
        }
        return bytes;
    }

    /** What is planned in time by {@link Storeys#plan}, and here only if nobody asked for that. */
    private HomePlan plan(int flat) {
        HomePlan found = flats.get(flat - 1);
        if (found != null) return found;
        found = make(flat);
        return flats.compareAndSet(flat - 1, null, found) ? found : flats.get(flat - 1);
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

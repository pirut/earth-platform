package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.concurrent.atomic.AtomicReferenceArray;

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
    }

    int at(int i, int height) {
        int flat = flat(i);
        if (flat > 0) {
            int cell = plan(flat).at(premises.minX() + i % premises.width(), 0, height, premises.minZ() + i / premises.width());
            if (cell != HomeCell.EMPTY || height == 0) return cell;
        }
        if (height < layers) return cells[i * layers + height];
        // Over the highest layer walls go on, and lamps hang from chains.
        int below = cells[(i + 1) * layers - 1];
        return below == HomeCell.WALL ? below : HomeCell.element(below) == Element.LIGHT ? HomeCell.piece(Furniture.CHAIN, Side.NORTH, 0) : HomeCell.AIR;
    }

    int flat(int i) { return Math.max(0, label[i] - StoreyMaker.FLATS); }

    Room room(int i, int x, int z) { return flat(i) == 0 ? null : plan(flat(i)).room(x, 0, z); }

    private HomePlan plan(int flat) {
        HomePlan found = flats.get(flat - 1);
        if (found != null) return found;
        found = HomePlanner.plan(shape(flat));
        return flats.compareAndSet(flat - 1, null, found) ? found : flats.get(flat - 1);
    }

    /** A flat as the planner of homes sees one: its front door is in a wall to the corridor. */
    HomeShape shape(int flat) {
        int width = premises.width(), own = StoreyMaker.FLATS + flat, x0 = width, x1 = 0, z0 = premises.depth(), z1 = 0;
        for (int i = 0; i < plane; i++) if (label[i] == own) {
            x0 = Math.min(x0, i % width);
            x1 = Math.max(x1, i % width);
            z0 = Math.min(z0, i / width);
            z1 = Math.max(z1, i / width);
        }
        x0 = Math.max(0, x0 - 2);
        z0 = Math.max(0, z0 - 2);
        x1 = Math.min(width - 1, x1 + 2);
        z1 = Math.min(premises.depth() - 1, z1 + 2);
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
        if (!corridor(x, z)) return false;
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

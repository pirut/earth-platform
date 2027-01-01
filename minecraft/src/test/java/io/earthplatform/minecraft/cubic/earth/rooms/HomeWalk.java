package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Walks a planned home the way a player would: two blocks tall, no jumping, up a stair only from its low
 * side and only with three clear blocks above where the climb begins. It knows nothing of how plans are made.
 */
final class HomeWalk {
    private final HomeShape shape;
    private final HomePlan plan;
    private final int[] base;
    private final Set<Long> been = new HashSet<>();
    final int[] walkable, reached;

    HomeWalk(HomeShape shape, HomePlan plan) {
        this.shape = shape;
        this.plan = plan;
        base = new int[plan.floors() + 1];
        for (int f = 0; f < plan.floors(); f++) base[f + 1] = base[f] + plan.floorHeight(f);
        walkable = new int[plan.floors()];
        reached = new int[plan.floors()];
        walk();
        for (int f = 0; f < plan.floors(); f++) for (int z = shape.minZ; z < shape.minZ + shape.depth; z++)
            for (int x = shape.minX; x < shape.minX + shape.width; x++) {
                int y = base[f] + 1;
                if (!shape.inside(x, z) || !clear(x, y, z) || !clear(x, y + 1, z) || !held(x, y - 1, z)) continue;
                walkable[f]++;
                if (been.contains(key(x, y, z))) reached[f]++;
            }
    }

    private static long key(int x, int y, int z) { return (long) (x + 5000) << 40 | (long) (y + 5000) << 20 | z + 5000; }

    private int cell(int x, int y, int z) {
        if (y < 0 || y >= base[base.length - 1]) return 0;
        int f = 0;
        while (y >= base[f + 1]) f++;
        return plan.at(x, f, y - base[f], z);
    }

    private boolean slab(int y) {
        for (int b : base) if (y == b) return true;
        return false;
    }

    boolean clear(int x, int y, int z) {
        int cell = cell(x, y, z);
        if (y < 0 || y >= base[base.length - 1]) return false;
        // Under a slope there is a roof where the plan says nothing of it.
        if (shape.inside(x, z) && y > base[base.length - 2] + clearUnderRoof(x, z)) return false;
        if (shape.inside(x, z)) return slab(y) ? HomeCell.element(cell) == Element.OPENING
                // The shell may have a column anywhere the plan does not speak up.
                : HomeCell.passable(cell) && HomeCell.element(cell) != Element.EMPTY;
        if (shape.outerWall(x, z)) return HomeCell.element(cell) == Element.DOOR || HomeCell.element(cell) == Element.PASSAGE;
        return y > 0 && HomeCell.element(cell) != Element.WALL && HomeCell.element(cell) != Element.GLASS;
    }

    private int clearUnderRoof(int x, int z) { return shape.clear((z - shape.minZ) * shape.width + x - shape.minX, shape.floors() - 1); }

    /** Something to stand on: a floor block, or a stair block's upper step. */
    private boolean held(int x, int y, int z) {
        Element e = HomeCell.element(cell(x, y, z));
        return e == Element.STAIR || slab(y) && e != Element.OPENING;
    }

    private void walk() {
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        // Start on the street: the blocks just outside the front door.
        for (int z = shape.minZ - 1; z <= shape.minZ + shape.depth; z++) for (int x = shape.minX - 1; x <= shape.minX + shape.width; x++) {
            if (shape.inside(x, z) || shape.outerWall(x, z) || !clear(x, 1, z)) continue;
            for (Side s : Side.values()) {
                int next = cell(x + s.dx, 1, z + s.dz);
                Element e = HomeCell.element(next);
                if ((e == Element.DOOR || e == Element.PASSAGE) && been.add(key(x, 1, z))) queue.add(new int[]{x, 1, z});
            }
        }
        while (!queue.isEmpty()) {
            int[] at = queue.remove();
            int x = at[0], y = at[1], z = at[2];
            for (Side s : Side.values()) {
                int nx = x + s.dx, nz = z + s.dz;
                if (!shape.inside(nx, nz) && !shape.outerWall(nx, nz)) continue;
                int ahead = cell(nx, y, nz), below = cell(x, y - 1, z);
                int to = Integer.MIN_VALUE;
                if (clear(nx, y, nz) && clear(nx, y + 1, nz) && held(nx, y - 1, nz)) to = y;
                else if (HomeCell.element(ahead) == Element.STAIR && HomeCell.facing(ahead) == s
                        && clear(nx, y + 1, nz) && clear(nx, y + 2, nz) && clear(x, y + 2, z)) to = y + 1;
                else if (HomeCell.element(below) == Element.STAIR && HomeCell.facing(below) == s.opposite()
                        && clear(nx, y - 1, nz) && clear(nx, y, nz) && clear(nx, y + 1, nz) && held(nx, y - 2, nz)) to = y - 1;
                if (to != Integer.MIN_VALUE && been.add(key(nx, to, nz))) queue.add(new int[]{nx, to, nz});
            }
        }
    }

    /** Whether the way in from the street leads to a block of a floor. */
    boolean reaches(int x, int f, int z) { return been.contains(key(x, base[f] + 1, z)); }

    boolean passes(double share) {
        for (int f = 0; f < walkable.length; f++) if (walkable[f] == 0 || reached[f] < share * walkable[f]) return false;
        return true;
    }
}

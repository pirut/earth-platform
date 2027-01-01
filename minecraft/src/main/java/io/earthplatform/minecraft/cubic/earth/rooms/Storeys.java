package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;

/**
 * The inside of a building that is no home. Towers have fifty storeys, so a storey is planned when a cube first needs it, and storeys that look
 * alike share one plan; flats are planned one by one. What is planned never depends on who asks or when. Safe to use from any thread: two that ask at
 * once may both do the work, and get the same.
 */
public final class Storeys {
    /** The answer for a column that is no room on that storey: the outer wall, and what the building steps back from. */
    public static final int NOT_INSIDE = -1;
    /** So many storeys in a row differ from each other before they start again. */
    private static final int VARIANTS = 4;

    final Premises premises;
    /** The first storey of those that share each plan, so that it does not matter which one is asked for. */
    private final int[] base, plan, first;
    private final AtomicReferenceArray<Storey> made;
    /** One for each plan: who needs a storey that somebody is at waits for that one, and not for the others. */
    private final Object[] locks;
    /** Told when the planner fails on a storey or a flat. */
    private final Consumer<RuntimeException> broken;
    /** The first stairwell each column is a part of, from 1, or 0. */
    private final byte[] well;
    /** About how much heap it holds so far. */
    private final AtomicLong bytes;

    /** For tests: what goes wrong is thrown. */
    public Storeys(Premises premises) { this(premises, bug -> { throw bug; }); }

    /** @param broken told when the planner fails on a storey, which then is one hall without furniture, or on a flat, which then is filled. All others stay as they are */
    public Storeys(Premises premises, Consumer<RuntimeException> broken) {
        this.premises = premises;
        this.broken = broken;
        int floors = premises.heights().length;
        base = new int[floors + 1];
        plan = new int[floors];
        int[] first = new int[floors];
        int count = 0, area = premises.width() * premises.depth();
        for (int f = 0; f < floors; f++) {
            base[f + 1] = base[f] + premises.heights()[f];
            plan[f] = -1;
            for (int g = Math.max(1, f - VARIANTS); g < f && plan[f] < 0; g++) if (alike(f, g) && (f - g) % VARIANTS == 0) plan[f] = plan[g];
            if (plan[f] >= 0) continue;
            first[count] = f;
            plan[f] = count++;
        }
        this.first = Arrays.copyOf(first, count);
        made = new AtomicReferenceArray<>(count);
        locks = new Object[count];
        for (int k = 0; k < count; k++) locks[k] = new Object();
        well = new byte[area];
        for (int k = premises.shafts().size() - 1; k >= 0; k--) for (int c = 0; c < Shaft.CELLS; c++) {
            int i = premises.index(premises.shafts().get(k).cellX(c), premises.shafts().get(k).cellZ(c));
            if (i >= 0) well[i] = (byte)(k + 1);
        }
        // The tiers, which columns are glass, and the stairwells.
        bytes = new AtomicLong(400 + area * (premises.tiers().length + 4L + 1) + 16L * floors + 20L * count);
    }

    private boolean alike(int f, int g) {
        for (int k = 0; k < premises.shafts().size(); k++) if (premises.last(k) >= f != premises.last(k) >= g) return false;
        // What is over a storey tells where its lamps are.
        if (f + 1 == premises.tier().length || premises.tier()[f + 1] != premises.tier()[g + 1]) return false;
        return g > 0 && premises.heights()[f] == premises.heights()[g] && premises.tier()[f] == premises.tier()[g] && premises.uses()[f] == premises.uses()[g];
    }

    /** About how much heap it holds. That grows as more of it is planned. */
    public long bytes() { return bytes.get(); }

    /**
     * Plans all that the blocks of a box need, which may take a while, so that reading them afterwards takes next to none.
     *
     * @param low  over the lowest floor, as is {@code high}, both included
     * @param make whether to plan what is missing. If not, nothing is done. A thread that is interrupted stops after the storey it is at
     * @return whether all of it is there now
     */
    public boolean plan(int x0, int z0, int x1, int z1, int low, int high, boolean make) {
        x0 = Math.max(x0 - premises.minX(), 0);
        z0 = Math.max(z0 - premises.minZ(), 0);
        x1 = Math.min(x1 - premises.minX(), premises.width() - 1);
        z1 = Math.min(z1 - premises.minZ(), premises.depth() - 1);
        if (x0 > x1 || z0 > z1 || high < 0) return true;
        // The lamps of a storey lie in the floor of the next one, under a mat.
        for (int f = floor(Math.max(low - 2, 0)); f < plan.length && base[f] <= high; f++) {
            if (made.get(plan[f]) == null) {
                if (!make || Thread.currentThread().isInterrupted()) return false;
                // A large storey takes long enough that the workers of the cubes beside this one come for it too.
                synchronized (locks[plan[f]]) { storey(f); }
            }
            if (!storey(f).plan(x0, z0, x1, z1, make)) return false;
        }
        return true;
    }

    public int floors() { return plan.length; }
    /** Blocks from the lowest floor to another one, or for {@link #floors} to the lid over the highest rooms. */
    public int base(int floor) { return base[floor]; }
    /** The storey a height over the lowest floor belongs to, or {@link #floors} over the highest one. */
    public int floor(int above) {
        // All but the last are four blocks high.
        int guess = Math.min(above / 4, plan.length - 1);
        while (guess > 0 && base[guess] > above) guess--;
        while (guess < plan.length && base[guess + 1] <= above) guess++;
        return guess;
    }

    /**
     * What is in a block, to be read with {@link HomeCell}, or {@link #NOT_INSIDE}. EMPTY is the floor, or a wall of the shell.
     *
     * @param above over the lowest floor's own blocks
     */
    public int at(int x, int above, int z) {
        int i = premises.index(x, z);
        if (i < 0 || above < 0) return NOT_INSIDE;
        if (well[i] != 0) {
            int k = well[i] - 1, last = premises.last(k), floor = Math.min(floor(above), last), top = premises.tops()[k];
            Shaft shaft = premises.shafts().get(k);
            if (above < (top == 0 ? base[last + 1] : top)) {
                short cell = shaft.cell(shaft.place(x, z), above - base[floor],
                    floor < last ? premises.heights()[floor] : top == 0 ? 0 : top - base[last], floor > 0 ? premises.heights()[floor - 1] : premises.below());
                // The floor over the last storey belongs to another part of the building, which knows nothing of this lamp.
                return floor == last && cell == HomeCell.light(Mount.INSET, HomeCell.facing(cell)) ? HomeCell.light(Mount.WALL, HomeCell.facing(cell)) : cell;
            }
        }
        int floor = floor(above);
        if (floor == plan.length || premises.cells(floor)[i] != HomeShape.INSIDE) return above < 4 && premises.opened(x, above, z) ? HomeCell.PASSAGE : NOT_INSIDE;
        return storey(floor).at(i, above - base[floor]);
    }

    /** The flat a column belongs to, for the look of its rooms, or 0. */
    public int flat(int x, int floor, int z) {
        int i = premises.index(x, z);
        int flat = i < 0 || floor >= plan.length || premises.uses()[floor] != Premises.Use.FLATS ? 0 : storey(floor).flat(i);
        return flat == 0 ? 0 : flat + 100 * plan[floor];
    }

    /** What a room of a flat is for, or null outside of flats. */
    public Room room(int x, int floor, int z) {
        int i = premises.index(x, z);
        return i < 0 || floor >= plan.length ? null : storey(floor).room(i, x, z);
    }

    /** Whether a lamp of the storey below lies in the floor. */
    public boolean lampUnder(int x, int floor, int z) {
        int i = premises.index(x, z);
        if (i < 0 || floor < 1 || floor >= plan.length) return false;
        int cell = at(x, base[floor] - 1, z);
        if (cell == NOT_INSIDE) return false;
        return HomeCell.element(cell) == Element.LIGHT && HomeCell.mount(cell) == Mount.INSET;
    }

    /** Whether a column is part of a stairwell on a storey. One of a lower part ends under the rooms over that. */
    public boolean stairwell(int x, int floor, int z) {
        int i = premises.index(x, z);
        return i >= 0 && well[i] != 0 && floor <= premises.last(well[i] - 1);
    }

    /** Whether a block is a step up to the door of another part of the building, or the one people climb it from: the door looks into this part. */
    public boolean step(int x, int z) {
        for (Premises.Way way : premises.ways()) if (way.up() && (way.x() == x && way.z() == z || way.x() + way.out().dx == x && way.z() + way.out().dz == z)) return true;
        return false;
    }

    /** Whether a storey has room in a column. */
    public boolean inside(int x, int floor, int z) {
        int i = premises.index(x, z);
        return i >= 0 && floor >= 0 && floor < plan.length && premises.cells(floor)[i] == HomeShape.INSIDE;
    }

    public Premises.Use use(int floor) { return premises.uses()[floor]; }

    private Storey storey(int floor) {
        int k = plan[floor];
        Storey found = made.get(k);
        if (found != null) return found;
        try { found = new StoreyMaker(premises, first[k], k).make(); }
        catch (RuntimeException bug) {
            broken.accept(bug);
            try { found = new StoreyMaker(premises, first[k], k).hall(); }
            catch (RuntimeException again) { found = Storey.filled(premises, first[k]); }
        }
        found.broken = broken;
        found.held = bytes;
        if (!made.compareAndSet(k, null, found)) return made.get(k);
        bytes.addAndGet(found.bytes());
        return found;
    }
}

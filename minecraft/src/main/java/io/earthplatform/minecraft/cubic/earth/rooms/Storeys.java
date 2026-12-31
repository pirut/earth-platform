package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.concurrent.atomic.AtomicReferenceArray;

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
    private final int[] base, plan;
    private final AtomicReferenceArray<Storey> made;
    /** The first stairwell each column is a part of, from 1, or 0. */
    private final byte[] well;
    private final int bytes;

    public Storeys(Premises premises) {
        this.premises = premises;
        int floors = premises.heights().length;
        base = new int[floors + 1];
        plan = new int[floors];
        int[] first = new int[floors];
        int count = 0, size = 0, area = premises.width() * premises.depth();
        for (int f = 0; f < floors; f++) {
            base[f + 1] = base[f] + premises.heights()[f];
            plan[f] = -1;
            for (int g = Math.max(1, f - VARIANTS); g < f && plan[f] < 0; g++) if (alike(f, g) && (f - g) % VARIANTS == 0) plan[f] = plan[g];
            if (plan[f] >= 0) continue;
            first[count] = f;
            plan[f] = count++;
            size += area * (2 * Math.min(premises.heights()[f], StoreyMaker.LAYERS) + 2) + (premises.uses()[f] == Premises.Use.FLATS ? area * 10 : 0);
        }
        made = new AtomicReferenceArray<>(count);
        well = new byte[area];
        for (int k = premises.shafts().size() - 1; k >= 0; k--) for (int c = 0; c < Shaft.CELLS; c++) {
            int i = premises.index(premises.shafts().get(k).cellX(c), premises.shafts().get(k).cellZ(c));
            if (i >= 0) well[i] = (byte)(k + 1);
        }
        bytes = 400 + area * (premises.tiers().length + 2) + size;
    }

    private boolean alike(int f, int g) {
        for (int k = 0; k < premises.shafts().size(); k++) if (premises.last(k) < f) return false;
        return g > 0 && premises.heights()[f] == premises.heights()[g] && premises.tier()[f] == premises.tier()[g] && premises.uses()[f] == premises.uses()[g];
    }

    /** At most how much heap it holds once everything is planned. */
    public int bytes() { return bytes; }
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
            if (above < (top == 0 ? base[last + 1] : top)) return shaft.cell(shaft.place(x, z), above - base[floor],
                    floor < last ? premises.heights()[floor] : top == 0 ? 0 : top - base[last], floor > 0 ? premises.heights()[floor - 1] : premises.below());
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

    public Premises.Use use(int floor) { return premises.uses()[floor]; }

    private Storey storey(int floor) {
        int k = plan[floor];
        Storey found = made.get(k);
        if (found != null) return found;
        // The first of those that share it, so that it does not matter which one is asked for.
        int first = 0;
        while (plan[first] != k) first++;
        found = new StoreyMaker(premises, first, k).make();
        return made.compareAndSet(k, null, found) ? found : made.get(k);
    }
}

package io.earthplatform.minecraft.cubic.earth.rooms;

import io.earthplatform.minecraft.cubic.earth.rooms.StoreyMaker.Group;
import io.earthplatform.minecraft.cubic.earth.rooms.StoreyMaker.Spot;

/**
 * What stands on an open floor of the shops and public buildings the map names exactly. What one sees first from the door is what tells them apart,
 * so that is put down first and near the way in.
 */
final class Fittings {
    private static final Side BACK = Side.NORTH, OUT = Side.SOUTH;
    private final StoreyMaker m;
    private final int area;

    Fittings(StoreyMaker maker) {
        m = maker;
        area = m.area();
    }

    void make(Premises.Use use) {
        switch (use) {
            case RESTAURANT -> restaurant();
            case FAST_FOOD -> fastFood();
            case CAFE -> cafe();
            case BAR -> bar();
            case BAKERY -> bakery();
            case CLOTHES -> clothes();
            case GROCER -> grocer();
            case SALON -> salon();
            case BANK -> bank();
            case CHEMIST -> chemist();
            case BOOKS -> books();
            case HARDWARE -> hardware();
            case LIBRARY -> library();
            case MUSEUM -> museum();
            case GYM -> gym();
            default -> throw new IllegalArgumentException(use.name());
        }
        m.plants(150);
    }

    /** A group near the door, the longest that fits. Tells whether there was room for any. */
    private boolean counter(int longest, int shortest, int deep, boolean back, java.util.function.IntFunction<Group> group) {
        for (int wide = longest; wide >= shortest; wide--) if (m.near(m.access, 3, 12, wide, deep, back, group.apply(wide))) return true;
        return false;
    }

    /** Groups at the walls all round, as far as they go. */
    private void along(int wide, int most, Group group) {
        for (int k = 0, tries = 0; k < most && tries < 3 * most; tries++) if (m.near(m.anywhere(), 0, 6, wide, 1, true, group)) k++;
    }

    /** Rows of shelves with goods on both sides, as long as they fit. */
    private void shelves(Furniture kind, int longest, int between) {
        Side way = m.turn();
        for (int wide = longest; wide >= 2; wide -= 2) {
            int each = wide;
            m.rows(way, each, 2, between, 2, s -> {
                for (int k = 0; k < each; k++) {
                    s.put(kind, k, 0, 0, BACK);
                    s.put(kind, k, 1, 0, OUT);
                }
            });
        }
    }

    private int longest() { return area > 400 ? 7 : area > 120 ? 5 : 3; }

    /** Ovens with hoods between worktops, a sink and a fridge. Two ovens at most, as each needs a block entity. */
    private static Group kitchen(int wide) {
        return s -> {
            for (int k = 0; k < wide; k++) {
                boolean oven = k == 1 || k == 3 && wide > 5;
                if (k == wide - 1) s.put(Furniture.FRIDGE, k, 0, 0, OUT);
                else {
                    s.put(oven ? Furniture.STOVE : k == wide - 2 ? Furniture.SINK : Furniture.COUNTER, k, 0, 0, OUT);
                    if (k == wide - 2) s.put(Furniture.TAP, k, 0, 1, OUT);
                }
            }
        };
    }

    /** A counter that people stand behind, with something on it every other block. */
    private static Group served(int wide, Furniture first, Furniture second) {
        return s -> {
            for (int k = 0; k < wide; k++) {
                s.put(Furniture.COUNTER, k, 1, 0, OUT);
                if (k % 2 == 0) s.put(k % 4 == 0 ? first : second, k, 1, 1, k % 4 == 0 && first == Furniture.SCREEN ? BACK : OUT);
            }
        };
    }

    private void restaurant() {
        m.near(m.anywhere(), 0, 14, 6, 1, true, kitchen(6));
        counter(3, 2, 2, false, wide -> served(wide, Furniture.SCREEN, Furniture.VASE));
        Side way = m.turn();
        // Laid tables for four, and for two where those do not fit.
        m.rows(way, 4, 2, 2, 1, s -> {
            StoreyMaker.bigTable(s);
            s.put(Furniture.CANDLES, 1, 0, 1, OUT);
        });
        m.rows(way, 3, 1, 1, 1, StoreyMaker::table);
    }

    private void fastFood() {
        counter(7, 3, 2, false, wide -> s -> {
            for (int k = 0; k < wide; k++) {
                s.put(Furniture.COUNTER, k, 1, 0, OUT);
                if (k % 2 == 0) s.put(Furniture.SCREEN, k, 1, 1, BACK);
            }
        });
        m.near(m.access, 5, 14, 5, 1, true, kitchen(5));
        // Booths: two benches with a table between them.
        m.rows(m.turn(), 2, 3, 2, 1, s -> {
            s.put(Furniture.SOFA, 1, 0, 0, OUT);
            s.put(Furniture.SMALL_TABLE, 0, 1, 0, OUT);
            s.put(Furniture.SMALL_TABLE, 1, 1, 0, OUT);
            s.put(Furniture.SOFA, 0, 2, 0, BACK);
        });
        m.rows(m.turn(), 3, 1, 1, 1, StoreyMaker::table);
    }

    private void cafe() {
        counter(5, 3, 2, false, wide -> served(wide, Furniture.CAKE, Furniture.VASE));
        m.near(m.anywhere(), 0, 12, 4, 1, true, StoreyMaker::kitchenette);
        for (int k = 0; k < Math.clamp(area / 80, 1, 6); k++) m.near(m.anywhere(), 0, 8, 3, 3, false, StoreyMaker::seats);
        m.rows(m.turn(), 3, 1, 1, 1, StoreyMaker::table);
    }

    /** A long bar with stools before it and bottles behind. */
    private void bar() {
        java.util.function.IntFunction<Group> bar = wide -> s -> {
            for (int k = 0; k < wide; k++) {
                s.put(Furniture.BOTTLES, k, 0, 0, OUT);
                s.put(Furniture.COUNTER, k, 2, 0, OUT);
                if (k % 2 == 1) s.put(Furniture.CHAIR, k, 3, 0, BACK);
            }
        };
        if (!counter(9, 3, 4, true, bar)) counter(7, 2, 4, false, bar);
        m.near(m.anywhere(), 0, 10, 3, 3, false, StoreyMaker::seats);
        m.rows(m.turn(), 3, 1, 2, 2, StoreyMaker::table);
    }

    private void bakery() {
        counter(6, 2, 2, false, wide -> served(wide, Furniture.CAKE, Furniture.CAKE));
        m.near(m.access, 4, 14, 5, 1, true, s -> {
            for (int k = 0; k < 5; k++) s.put(k == 1 || k == 3 ? Furniture.STOVE : Furniture.GOODS, k, 0, 0, OUT);
        });
        along(3, Math.clamp(area / 40, 1, 6), s -> { for (int k = 0; k < 3; k++) s.put(Furniture.GOODS, k, 0, 0, OUT); });
        m.rows(m.turn(), 3, 1, 2, 2, StoreyMaker::table);
    }

    /** Dummies by the door, rails with clothes, and tables with folded ones. */
    private void clothes() {
        for (int k = 0; k < Math.clamp(area / 50, 1, 4); k++) m.near(m.access, 2, 9, 1, 1, false, s -> s.put(Furniture.DUMMY, 0, 0, 0, OUT));
        m.near(m.anywhere(), 0, 14, 4, 2, false, StoreyMaker::reception);
        along(3, Math.clamp(area / 25, 1, 12), s -> s.put(Furniture.RAIL, 2, 0, 0, OUT));
        Side way = m.turn();
        m.rows(way, 3, 2, 5, 2, s -> {
            for (int k = 0; k < 6; k++) {
                s.put(Furniture.SMALL_TABLE, k % 3, k / 3, 0, OUT);
                s.put(Furniture.CLOTH, k % 3, k / 3, 1, OUT);
            }
        });
        m.rows(way, 3, 1, 2, 2, s -> s.put(Furniture.RAIL, 2, 0, 0, OUT));
    }

    /** Tills by the door, cold shelves along the walls and long rows of food. */
    private void grocer() {
        for (int k = 0; k < Math.clamp(area / 120, 1, 5); k++) m.near(m.access, 3, 12, 2, 3, false, s -> {
            for (int d = 0; d < 3; d++) s.put(Furniture.COUNTER, 1, d, 0, OUT);
            s.put(Furniture.SCREEN, 1, 1, 1, Side.EAST);
            s.put(Furniture.CHAIR, 0, 1, 0, Side.EAST);
        });
        along(3, Math.clamp(area / 40, 1, 14), s -> { for (int k = 0; k < 3; k++) s.put(Furniture.CHILLER, k, 0, 0, OUT); });
        shelves(Furniture.GOODS, longest(), 3);
    }

    /** Chairs that look into mirrors. */
    private void salon() {
        Group place = s -> {
            s.put(Furniture.COUNTER, 0, 0, 0, OUT);
            s.put(Furniture.PANE, 0, 0, 1, OUT);
            s.put(Furniture.ARMCHAIR, 0, 1, 0, BACK);
        };
        m.near(m.access, 3, 10, 3, 2, false, served(3, Furniture.SCREEN, Furniture.VASE));
        for (int k = 0; k < Math.clamp(area / 40, 1, 4); k++) m.near(m.anywhere(), 0, 8, 1, 1, true, StoreyMaker::basin);
        for (int k = 0; k < Math.clamp(area / 12, 2, 16); k++) m.near(m.anywhere(), 0, 6, 1, 2, true, place);
        // In the middle two look into one mirror from both sides.
        m.rows(m.turn(), 4, 3, 3, 2, s -> {
            for (int k = 0; k < 4; k++) {
                s.put(Furniture.COUNTER, k, 1, 0, OUT);
                s.put(Furniture.PANE, k, 1, 1, OUT);
                if (k % 2 == 1) s.put(Furniture.ARMCHAIR, k, 0, 0, OUT);
                else s.put(Furniture.ARMCHAIR, k, 2, 0, BACK);
            }
        });
    }

    /** Windows to stand at, with somebody's chair behind each, and desks to sit down at. */
    private void bank() {
        counter(9, 3, 3, false, wide -> s -> {
            for (int k = 0; k < wide; k++) {
                s.put(Furniture.COUNTER, k, 2, 0, OUT);
                s.put(Furniture.PANE, k, 2, 1, OUT);
                if (k % 2 == 1) s.put(Furniture.CHAIR, k, 1, 0, OUT);
            }
        });
        for (int k = 0; k < Math.clamp(area / 120, 1, 4); k++) m.near(m.anywhere(), 0, 8, 3, 3, false, StoreyMaker::seats);
        m.rows(m.turn(), 2, 3, 2, 3, s -> {
            s.put(Furniture.CHAIR, 0, 0, 0, OUT);
            s.put(Furniture.DESK, 0, 1, 0, BACK);
            s.put(Furniture.SCREEN, 0, 1, 1, BACK);
            s.put(Furniture.CHAIR, 1, 2, 0, BACK);
        });
    }

    /** Shelves behind a long counter, and short ones on the floor. */
    private void chemist() {
        java.util.function.IntFunction<Group> counter = wide -> s -> {
            for (int k = 0; k < wide; k++) {
                s.put(Furniture.GOODS, k, 0, 0, OUT);
                s.put(Furniture.COUNTER, k, 2, 0, OUT);
                if (k % 3 == 1) s.put(Furniture.SCREEN, k, 2, 1, BACK);
            }
        };
        if (!counter(7, 3, 3, true, counter)) counter(5, 2, 2, false, wide -> served(wide, Furniture.SCREEN, Furniture.VASE));
        along(3, Math.clamp(area / 40, 1, 6), s -> { for (int k = 0; k < 3; k++) s.put(Furniture.GOODS, k, 0, 0, OUT); });
        shelves(Furniture.GOODS, 3, 3);
    }

    private void books() {
        counter(3, 2, 2, false, wide -> served(wide, Furniture.SCREEN, Furniture.VASE));
        along(3, Math.clamp(area / 30, 1, 10), s -> { for (int k = 0; k < 3; k++) s.put(Furniture.BOOKSHELF, k, 0, 0, OUT); });
        for (int k = 0; k < Math.clamp(area / 90, 1, 5); k++) m.near(m.anywhere(), 0, 8, 3, 2, false, s -> {
            for (int i = 0; i < 6; i++) s.put(i == 1 ? Furniture.SMALL_TABLE : i % 3 == 1 ? Furniture.COFFEE_TABLE : Furniture.ARMCHAIR, i % 3, i / 3, 0, i < 3 ? OUT : BACK);
        });
        shelves(Furniture.BOOKSHELF, Math.min(5, longest()), 2);
    }

    private void hardware() {
        m.near(m.access, 3, 12, 4, 2, false, StoreyMaker::reception);
        shelves(Furniture.RACK, longest(), 3);
    }

    /** A desk, tables to read at near the door, and bookshelves in rows behind. */
    private void library() {
        m.near(m.access, 3, 12, 4, 2, false, StoreyMaker::reception);
        for (int k = 0; k < Math.clamp(area / 70, 1, 14); k++) m.near(k % 2 == 0 ? m.access : m.anywhere(), 4, 16, 4, 2, false, StoreyMaker::bigTable);
        along(3, Math.clamp(area / 40, 1, 14), s -> { for (int k = 0; k < 3; k++) s.put(Furniture.BOOKSHELF, k, 0, 0, OUT); });
        shelves(Furniture.BOOKSHELF, longest(), 2);
    }

    /** Things under glass or on a stand with room to walk round them, pictures on the walls and a bench here and there. */
    private void museum() {
        m.near(m.access, 3, 12, 4, 2, false, StoreyMaker::reception);
        for (int k = 0; k < Math.clamp(area / 100, 1, 12); k++) m.near(m.anywhere(), 0, 8, 3, 1, false, s -> s.put(Furniture.WIDE_SOFA, 2, 0, 0, OUT));
        m.rows(m.turn(), 1, 1, 3, 3, s -> s.put(Furniture.DISPLAY, 0, 0, 0, OUT));
        for (int i = 0; i < m.size; i++) if ((i % m.width + i / m.width) % 3 == 0) for (Side side : Side.values())
            if (m.free[i] && !m.keep[i] && m.walls(i % m.width, i / m.width, 1, 1, side, false)) m.hang(Furniture.BOARD, i, side);
    }

    /** A basket at each end, bars on the wall, mats and benches. Most of the floor is free. */
    private void gym() {
        for (Side side : Side.values()) m.near(m.anywhere(), 0, 200, 1, 1, true, side, s -> s.put(Furniture.HOOP, 0, 0, 0, OUT));
        for (int k = 0; k < Math.clamp(area / 60, 2, 8); k++) m.near(m.anywhere(), 0, 10, 1, 1, true, s -> s.put(Furniture.LADDER, 0, 0, 0, OUT));
        along(4, Math.clamp(area / 60, 1, 8), s -> { for (int k = 0; k < 4; k++) s.put(Furniture.CHAIR, k, 0, 0, OUT); });
        m.rows(m.turn(), 4, 3, 5, 5, s -> s.put(Furniture.LARGE_RUG, 3, 0, 0, OUT));
    }

    /** What the seats of a theatre or a cinema look at. */
    static void stage(Spot s) { s.put(Furniture.STAGE, 4, 0, 0, OUT); }
}

package io.earthplatform.minecraft.cubic.earth.rooms;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Faith;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Shape;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Thing;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Zone;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** One high room of any shape, seen from above. */
class SanctuaryTest {
    private static final int SHAPES = 3000;
    private static final Set<Thing> HIGH = EnumSet.of(Thing.PILLAR, Thing.NICHE, Thing.NICHE_SIDE, Thing.ARK, Thing.ARK_SIDE);

    /** A few boxes over each other, all turned one way and each with its own height. */
    private static Shape shape(int seed) {
        Random dice = new Random(seed * 77L);
        int wide = 12 + dice.nextInt(70), deep = 12 + dice.nextInt(50), count = 1 + dice.nextInt(4);
        double turn = dice.nextBoolean() ? Math.PI / 2 * dice.nextInt(4) : dice.nextDouble() * 6.28, ax = Math.rint(Math.cos(turn) * 1e9) / 1e9, az = Math.rint(Math.sin(turn) * 1e9) / 1e9;
        byte[] top = new byte[wide * deep];
        boolean[] arch = new boolean[top.length];
        for (int k = 0; k < count; k++) {
            double cx = wide / 2. + (k == 0 ? 0 : dice.nextInt(wide) - wide / 2.) / 2, cz = deep / 2. + (k == 0 ? 0 : dice.nextInt(deep) - deep / 2.) / 2, l = 4 + dice.nextInt(wide) / 2., w = 3 + dice.nextInt(deep) / 2.;
            int high = 2 + dice.nextInt(dice.nextBoolean() ? 4 : 40);
            for (int i = 0; i < top.length; i++) {
                double x = i % wide + .5 - cx, z = i / wide + .5 - cz;
                if (Math.abs(ax * x + az * z) < l && Math.abs(ax * z - az * x) < w) top[i] = (byte) Math.max(top[i], high);
            }
        }
        int[] room = IntStream.range(0, top.length).filter(i -> top[i] > 0).toArray();
        for (int k = dice.nextInt(20); k > 0; k--) arch[room[dice.nextInt(room.length)]] = true;
        boolean[] posts = new boolean[top.length];
        for (int i = 0; i < arch.length; i++) posts[i] = arch[i] && i % 3 > 0;
        int[] doors = IntStream.range(0, 1 + dice.nextInt(3)).map(k -> room[dice.nextInt(room.length)]).toArray();
        return new Shape(dice.nextInt(1000) - 500, dice.nextInt(1000) - 500, wide, deep, top, arch, posts, ax, az, doors, Faith.values()[seed % 5]);
    }

    @Test void everyFreeBlockIsReachedAndLit() throws Exception {
        int[] with = new int[5];
        for (int seed = 0; seed < SHAPES; seed++) {
            Shape shape = shape(seed);
            Sanctuary s = new Sanctuary(shape), again = new Sanctuary(shape);
            String name = shape.faith() + " " + seed;
            int n = shape.wide() * shape.deep();
            boolean[] seen = new boolean[n];
            int[] light = new int[n];
            ArrayDeque<Integer> queue = new ArrayDeque<>(), lamps = new ArrayDeque<>();
            for (int d : shape.doors()) if (s.top(d) > 0) {
                assertTrue(s.free(d), name + ": something in a door");
                if (!seen[d]) { seen[d] = true; queue.add(d); }
            }
            int[] steps = {-shape.wide(), 1, shape.wide(), -1};
            while (!queue.isEmpty()) {
                int i = queue.remove();
                for (int step : steps) if (s.free(i + step) && !seen[i + step]) { seen[i + step] = true; queue.add(i + step); }
            }
            boolean any = false;
            for (int i = 0; i < n; i++) {
                assertTrue(s.top(i) <= shape.top()[i] && s.top(i) == again.top(i) && s.thing(i) == again.thing(i) && s.lamp(i) == again.lamp(i), name + ": another plan");
                int from = s.thing(i) == Thing.STAND ? 2 : s.lamp(i);
                if (from > 0) { light[i] = 16 - from; lamps.add(i); }
                if (s.lamp(i) > 0) assertTrue(s.lamp(i) > 2 && s.lamp(i) <= s.top(i), name + ": a lamp in one's way");
                if (shape.arch()[i]) assertTrue((s.thing(i) == Thing.NONE || shape.posts()[i] && s.thing(i) == Thing.PILLAR) && s.lamp(i) == 0, name + ": something in an opening");
                if (s.zone(i) == Zone.WAY) assertTrue(s.thing(i) != Thing.PILLAR && s.thing(i) != Thing.SEAT, name + ": a " + s.thing(i) + " in the way");
                any |= s.thing(i) != Thing.NONE;
                if (s.thing(i) == Thing.SEAT) assertTrue(shape.faith() != Faith.MOSQUE && shape.faith() != Faith.TEMPLE, name + ": seats");
                if (s.small && shape.faith() == Faith.CHURCH) assertTrue(EnumSet.of(Thing.NONE, Thing.SEAT, Thing.ALTAR, Thing.ALTAR_END).contains(s.thing(i)), name + ": a " + s.thing(i) + " in a chapel");
            }
            if (any) with[seed % 5]++;
            while (!lamps.isEmpty()) {
                int i = lamps.remove();
                for (int step : steps) if (s.top(i + step) > 0 && !HIGH.contains(s.thing(i + step)) && light[i + step] < light[i] - 1) { light[i + step] = light[i] - 1; lamps.add(i + step); }
            }
            for (int i = 0; i < n; i++) if (s.free(i)) {
                assertTrue(seen[i], name + ": nobody gets to " + i % shape.wide() + ", " + i / shape.wide());
                assertTrue(light[i] > 5, name + ": dark at " + i % shape.wide() + ", " + i / shape.wide());
            }
        }
        // What is only for planning is gone.
        Shape shape = shape(1);
        assertTrue(new Sanctuary(shape).bytes() >= 2L * shape.top().length);
        for (var field : Sanctuary.class.getDeclaredFields()) if (List.of("queue", "arch", "posts").contains(field.getName())) {
            field.setAccessible(true);
            assertNull(field.get(new Sanctuary(shape)), field.getName());
        }
        for (int k = 0; k < 5; k++) assertTrue(with[k] > SHAPES / 5 / 2, Faith.values()[k] + ": furnished " + with[k]);
    }

    /** A plain long room: an altar at its end, seats on both sides of a free way, and ways along the walls. */
    @Test void aNaveHasItsWaysAndItsAltar() {
        int wide = 62, deep = 21;
        byte[] top = new byte[wide * deep];
        for (int z = 1; z < deep - 1; z++) for (int x = 1; x < wide - 1; x++) top[z * wide + x] = 14;
        Sanctuary s = new Sanctuary(new Shape(0, 0, wide, deep, top, new boolean[top.length], new boolean[top.length], 1, 0, new int[]{10 * wide + 1}, Faith.CHURCH));
        int seats = 0, altar = 0;
        for (int i = 0; i < top.length; i++) {
            int x = i % wide, z = i / wide;
            if (s.thing(i) == Thing.SEAT) seats++;
            if (s.thing(i) == Thing.ALTAR || s.thing(i) == Thing.ALTAR_END) { altar++; assertTrue(x > wide * .8 && Math.abs(z - 10) < 3, x + ", " + z); }
            if (top[i] > 0 && (z < 3 || z > deep - 4 || z == 10 && x < 45)) assertTrue(s.free(i), "a way at " + x + ", " + z);
        }
        assertEquals(3, altar);
        assertTrue(seats > 130, seats + " seats");
        assertEquals(Side.EAST, s.toward);
    }
}

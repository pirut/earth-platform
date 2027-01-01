package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Homes for the tests, turned into blocks with the same outline, wall and window rules as the city builder. */
public record HomeFixture(int index, String name, String kind, int angle, HomeShape shape, Set<List<Integer>> walls) {
    static final int[] ANGLES = {0, 0, 10, 20, 30, 45, 63, 77, 90, 118, 135, 160};

    /** What the shell says about its way in: every wall block on the street, or only the entry it leaves open, as the city builder has it. */
    public enum Marks { STREET, ENTRY }

    /** An outline in metres round its own middle, turned, then read at the middle of each block. */
    static HomeFixture of(String kind, double[] outline, int angle, int street, boolean terraced, int bay, long seed, int... floors) {
        return of(Marks.STREET, kind, outline, angle, street, terraced, bay, seed, floors);
    }

    static HomeFixture of(Marks marks, String kind, double[] outline, int angle, int street, boolean terraced, int bay, long seed, int... floors) {
        return sloped(marks, kind, outline, angle, street, terraced, bay, seed, 99, floors);
    }

    /** @param eaves how many clear blocks the highest storey has along its walls. Every block further in there is one more, up to its height. */
    static HomeFixture sloped(Marks marks, String kind, double[] outline, int angle, int street, boolean terraced, int bay, long seed, int eaves, int... floors) {
        double cos = Math.cos(Math.toRadians(angle)), sin = Math.sin(Math.toRadians(angle));
        double[] ring = new double[outline.length];
        double x0 = 1e9, x1 = -1e9, z0 = 1e9, z1 = -1e9;
        // Real outlines never start on a block edge.
        double shiftX = (seed & 15) / 16.0 + 100, shiftZ = (seed >> 4 & 15) / 16.0 - 60;
        for (int i = 0; i < ring.length; i += 2) {
            ring[i] = outline[i] * cos - outline[i + 1] * sin + shiftX;
            ring[i + 1] = outline[i] * sin + outline[i + 1] * cos + shiftZ;
            x0 = Math.min(x0, ring[i]); x1 = Math.max(x1, ring[i]);
            z0 = Math.min(z0, ring[i + 1]); z1 = Math.max(z1, ring[i + 1]);
        }
        int minX = (int) Math.floor(x0) - 1, minZ = (int) Math.floor(z0) - 1;
        int w = (int) Math.ceil(x1) + 1 - minX, d = (int) Math.ceil(z1) + 1 - minZ;
        // The wall blocks the shell really has. The shape adds the corners it finds missing.
        Set<List<Integer>> walls = new HashSet<>();
        HomeShape.Builder b = new HomeShape.Builder(minX, minZ, w, d).floors(floors).seed(seed)
                .use(terraced ? HomeUse.TERRACED : HomeUse.DETACHED);
        for (int z = minZ; z < minZ + d; z++) for (int x = minX; x < minX + w; x++) {
            double px = x + .5, pz = z + .5, closest = 1e9, along = 0, end = 0, middle = 0;
            boolean in = false;
            int face = 0;
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                double ax = ring[j], az = ring[j + 1], dx = ring[i] - ax, dz = ring[i + 1] - az;
                if (az > pz != ring[i + 1] > pz && px < ax + (pz - az) * dx / dz) in = !in;
                double length = Math.hypot(dx, dz), t = Math.clamp(((px - ax) * dx + (pz - az) * dz) / (length * length), 0, 1);
                double far = Math.hypot(px - ax - t * dx, pz - az - t * dz);
                if (far < closest) {
                    closest = far;
                    along = t * length;
                    end = Math.min(along, length - along);
                    middle = Math.abs(along - length / 2);
                    face = i / 2;
                }
            }
            if (!in) continue;
            if (closest >= 1.05) {
                b.inside(x, z);
                int top = floors.length - 1, clear = eaves + (int) Math.floor(closest - .55);
                if (clear < floors[top] - 1) b.lower(x, top, z, floors[top] - 1 - clear);
                continue;
            }
            b.outerWall(x, z);
            walls.add(List.of(x, z));
            if (face == street && marks == Marks.STREET) b.street(x, z);
            if (face == street && middle <= .75 && marks == Marks.ENTRY) b.entry(x, z);
            // Terraced homes share their long walls with the neighbours.
            boolean shared = terraced && (face & 1) != (street & 1);
            int col = Math.floorMod((int) Math.floor(along), bay);
            if (!shared && end >= 1 && col > 0 && col < bay - 1) b.window(x, z);
        }
        return new HomeFixture((int) (seed / 7919), kind + " " + angle + "\u00b0 " + floors.length + "F #" + seed, kind, angle, b.build(), walls);
    }

    static double[] rectangle(double w, double d) { return new double[]{-w/2, -d/2, w/2, -d/2, w/2, d/2, -w/2, d/2}; }

    /** A rectangle with a corner taken out. */
    static double[] ell(double w, double d, double cutW, double cutD) {
        return new double[]{-w/2, -d/2, w/2, -d/2, w/2, d/2 - cutD, w/2 - cutW, d/2 - cutD, w/2 - cutW, d/2, -w/2, d/2};
    }

    /** As the city builder has them: four blocks a storey, what is left over in the last one, and two low storeys where there is no room for more. */
    static int[] storeys(int floors, int style) {
        int[] heights = new int[floors];
        Arrays.fill(heights, style == 4 && floors == 2 ? 3 : 4);
        if (style == 2 || style == 3) heights[floors - 1] = style == 2 ? 3 : 5;
        return heights;
    }

    /** The set the pass marks are measured on: the sizes real homes come in, not just the easy ones. */
    static List<HomeFixture> homes(int count) { return homes(count, Marks.STREET); }

    public static List<HomeFixture> homes(int count, Marks marks) {
        Random random = new Random(20260);
        List<HomeFixture> homes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int angle = ANGLES[random.nextInt(ANGLES.length)], floors = 1 + i / 3 % 4, bay = 3 + random.nextInt(2);
            int[] heights = storeys(floors, random.nextInt(5));
            long seed = i * 7919L + 13;
            switch (i % 3) {
                case 0 -> homes.add(of(marks, "rectangle", rectangle(9 + random.nextInt(9), 8 + random.nextInt(6)), angle, 1, false, bay, seed, heights));
                case 1 -> {
                    int w = 12 + random.nextInt(7), d = 11 + random.nextInt(5);
                    homes.add(of(marks, "L shape", ell(w, d, 4 + random.nextInt(w - 10), 3 + random.nextInt(d - 9)), angle, 1, false, bay, seed, heights));
                }
                default -> homes.add(of(marks, "terrace", rectangle(6 + random.nextInt(3), 9 + random.nextInt(6)), angle, 1, true, bay, seed, heights));
            }
        }
        return homes;
    }
}

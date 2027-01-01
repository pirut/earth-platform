package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Reads the rooms of one floor back out of a finished plan, going by its blocks and room names alone. */
final class HomeSurvey {
    final HomeShape shape;
    final HomePlan plan;
    final int floor;
    /** The number of the room each block belongs to, or -1. */
    final int[] room;
    final List<Room> type = new ArrayList<>();
    final List<Integer> area = new ArrayList<>();
    /** Rooms joined by a door or an open doorway. */
    final boolean[][] joined;
    /** The room people arrive in, from the street or from below. */
    int first = -1;
    /** The room the flight to the next floor starts in, or -1. */
    int foot = -1;
    /** Blocks of floor, of inner wall, and of wall with nothing but wall round it: space that was given up. */
    int inside, walls, buried;
    /** Wall that parts no two rooms and does not fence off the stairs: the honest measure, as it finds thick walls too. */
    int idle;

    HomeSurvey(HomeShape shape, HomePlan plan, int floor) {
        this.shape = shape;
        this.plan = plan;
        this.floor = floor;
        room = new int[shape.width * shape.depth];
        Arrays.fill(room, -1);
        for (int i = 0; i < room.length; i++) {
            int x = shape.minX + i % shape.width, z = shape.minZ + i / shape.width;
            if (room[i] < 0 && plan.room(x, floor, z) != null) flood(i);
            if (!shape.inside(x, z)) continue;
            inside++;
            if (!wall(x, z)) continue;
            walls++;
            // The fill under a flight of stairs is there for the stairs.
            boolean flight = false;
            for (int h = 1; h < plan.floorHeight(floor); h++) flight |= HomeCell.element(plan.at(x, floor, h, z)) == Element.STAIR;
            if (flight || floor + 1 < plan.floors() && HomeCell.element(plan.at(x, floor + 1, 0, z)) == Element.STAIR) continue;
            boolean open = false;
            for (Side s : Side.values()) open |= shape.inside(x + s.dx, z + s.dz) && !wall(x + s.dx, z + s.dz);
            if (!open) buried++;
        }
        joined = new boolean[type.size()][type.size()];
        for (int i = 0; i < room.length; i++) {
            int x = shape.minX + i % shape.width, z = shape.minZ + i / shape.width;
            if (HomeCell.element(plan.at(x, floor, 0, z)) == Element.STAIR && floor > 0) {
                Side s = HomeCell.facing(plan.at(x, floor, 0, z));
                first = at(x + s.dx, z + s.dz);
            }
            if (HomeCell.element(plan.at(x, floor, 1, z)) == Element.STAIR) {
                Side s = HomeCell.facing(plan.at(x, floor, 1, z));
                foot = at(x - s.dx, z - s.dz);
                // Winding stairs go on from the last step of the flight below.
                int before = plan.at(x - s.dx, floor, 0, z - s.dz);
                if (floor > 0 && HomeCell.element(before) == Element.STAIR)
                    foot = at(x - s.dx + HomeCell.facing(before).dx, z - s.dz + HomeCell.facing(before).dz);
            }
            if (floor == 0 && HomeCell.frontDoor(plan.at(x, 0, 1, z)) && HomeCell.element(plan.at(x, 0, 1, z)) == Element.DOOR) {
                Side s = HomeCell.facing(plan.at(x, 0, 1, z));
                int n = 1;
                while (HomeCell.element(plan.at(x + s.dx * n, 0, 1, z + s.dz * n)) == Element.PASSAGE) n++;
                first = at(x + s.dx * n, z + s.dz * n);
            }
            if (shape.inside(x, z) && wall(x, z) && idle(x, z)) idle++;
            if (!shape.inside(x, z) || room[i] >= 0 || wall(x, z) || !HomeCell.passable(plan.at(x, floor, 1, z))
                    || HomeCell.element(plan.at(x, floor, 0, z)) != Element.EMPTY) continue;
            for (Side a : Side.values()) for (Side b : Side.values()) {
                int p = at(x + a.dx, z + a.dz), q = at(x + b.dx, z + b.dz);
                if (p >= 0 && q >= 0 && p != q) joined[p][q] = true;
            }
        }
    }

    private boolean idle(int x, int z) {
        int one = -1;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int px = x + dx, pz = z + dz, r = at(px, pz);
            if (HomeCell.element(plan.at(px, floor, 0, pz)) != Element.EMPTY) return false;
            for (int h = 1; h < plan.floorHeight(floor); h++) if (HomeCell.element(plan.at(px, floor, h, pz)) == Element.STAIR) return false;
            if (floor + 1 < plan.floors() && HomeCell.element(plan.at(px, floor + 1, 0, pz)) == Element.STAIR) return false;
            if (r >= 0 && one >= 0 && r != one) return false;
            if (r >= 0) one = r;
        }
        return true;
    }

    int at(int x, int z) {
        return x < shape.minX || z < shape.minZ || x >= shape.minX + shape.width || z >= shape.minZ + shape.depth ? -1
                : room[(z - shape.minZ) * shape.width + x - shape.minX];
    }

    private boolean wall(int x, int z) { return HomeCell.element(plan.at(x, floor, 1, z)) == Element.WALL; }

    private void flood(int start) {
        ArrayDeque<Integer> queue = new ArrayDeque<>(List.of(start));
        room[start] = type.size();
        int count = 0;
        while (!queue.isEmpty()) {
            int i = queue.remove();
            count++;
            int x = shape.minX + i % shape.width, z = shape.minZ + i / shape.width;
            for (Side s : Side.values()) if (plan.room(x + s.dx, floor, z + s.dz) != null && at(x + s.dx, z + s.dz) < 0) {
                int next = i + s.dx + s.dz * shape.width;
                room[next] = type.size();
                queue.add(next);
            }
        }
        type.add(plan.room(shape.minX + start % shape.width, floor, shape.minZ + start / shape.width));
        area.add(count);
    }

    static boolean isPrivate(Room room) {
        return switch (room) {
            case BEDROOM, BATHROOM, TOILET, STUDY, STORE -> true;
            default -> false;
        };
    }

    /** Rooms that can only be entered through a room of the given kind, or through any private room if null. */
    List<Integer> behind(Room kind) {
        boolean[] seen = new boolean[type.size()];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        if (first >= 0) {
            seen[first] = true;
            queue.add(first);
        }
        while (!queue.isEmpty()) {
            int r = queue.remove();
            if (kind == null ? isPrivate(type.get(r)) : type.get(r) == kind) continue;
            for (int s = 0; s < seen.length; s++) if (joined[r][s] && !seen[s]) {
                seen[s] = true;
                queue.add(s);
            }
        }
        List<Integer> result = new ArrayList<>();
        for (int r = 0; r < seen.length; r++) if (!seen[r]) result.add(r);
        return result;
    }

    /**
     * As {@link #behind}, for a whole home: a floor whose stairs start in such a room, or behind one, lies behind it
     * altogether. Gives the rooms of each floor.
     */
    static List<List<Integer>> behind(List<HomeSurvey> floors, Room kind) {
        List<List<Integer>> result = new ArrayList<>();
        boolean cut = false;
        for (HomeSurvey floor : floors) {
            List<Integer> rooms = new ArrayList<>();
            if (cut) for (int r = 0; r < floor.type.size(); r++) rooms.add(r);
            else rooms = floor.behind(kind);
            result.add(rooms);
            if (floor.foot < 0) continue;
            Room from = floor.type.get(floor.foot);
            cut |= rooms.contains(floor.foot) || (kind == null ? isPrivate(from) : from == kind);
        }
        return result;
    }

    static List<HomeSurvey> of(HomeShape shape, HomePlan plan) {
        List<HomeSurvey> floors = new ArrayList<>();
        for (int f = 0; f < plan.floors(); f++) floors.add(new HomeSurvey(shape, plan, f));
        return floors;
    }

    int bedroomsBehindBedrooms() { return (int) behind(Room.BEDROOM).stream().filter(r -> type.get(r) == Room.BEDROOM).count(); }
    /** Bathrooms and stores may well lie behind a bedroom. Other rooms should not lie behind anything private. */
    int misplaced() { return (int) behind(null).stream().filter(r -> misplaced(type.get(r))).count(); }
    static boolean misplaced(Room room) { return room != Room.BATHROOM && room != Room.TOILET && room != Room.STORE; }
}

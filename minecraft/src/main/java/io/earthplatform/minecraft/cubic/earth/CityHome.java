package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlanner;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeShape;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeUse;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** Which buildings of a streets-v4 world are homes, and what the home planner is told about one. */
final class CityHome {
    /** How far a street can be from the wall that faces it, front garden included. */
    private static final int STREET = 40;
    private static final Direction[] COMPASS = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private CityHome() {}

    /**
     * Whether a building is a detached or terraced home, by its size in square metres and storeys and what the map says of it.
     * A shed of under 30 square metres is not. Up to 420 is a house if it is low; higher ones, up to six storeys, are town
     * houses if they stand on no more than 240. The map has to call it a home, or say nothing. One shop, bar or office counts
     * for the whole of a low building, but in one of three storeys or more it is only the tenant downstairs.
     */
    static boolean is(CityUse use, double squareMetres, int storeys, boolean house) {
        if (squareMetres < 30 || squareMetres > (house ? 420 : 240) || storeys > 6) return false;
        return switch (use) {
            case HOME, UNKNOWN -> true;
            case RETAIL, FOOD, OFFICE -> storeys >= 3;
            default -> false;
        };
    }

    static double area(double[] ring) {
        double twice = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) twice += ring[j] * ring[i + 1] - ring[i] * ring[j + 1];
        return Math.abs(twice) / 2;
    }

    static Direction compass(int cell) { return COMPASS[HomeCell.facing(cell).ordinal()]; }

    /** The front door and what goes with it, on the ground floor of the plan; empty if there is no place for a door. */
    static HomePlan door(CityBuilding home) { return HomePlanner.door(home.homeShape()); }

    /** The whole inside. Its front door is the one {@link #door} gives, as both read the same shape. */
    static HomePlan plan(CityBuilding home) { return HomePlanner.plan(home.homeShape()); }

    static BlockState doorState(Block door, int cell) {
        return door.defaultBlockState().setValue(DoorBlock.FACING, compass(cell))
                .setValue(DoorBlock.HALF, HomeCell.upperHalf(cell) ? DoubleBlockHalf.UPPER : DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.HINGE, HomeCell.hingeRight(cell) ? DoorHingeSide.RIGHT : DoorHingeSide.LEFT);
    }

    static HomeShape shape(CityBuilding home) {
        int x0 = (int) Math.floor(home.minX) - 2, z0 = (int) Math.floor(home.minZ) - 2;
        int wide = (int) Math.floor(home.maxX) + 3 - x0, deep = (int) Math.floor(home.maxZ) + 3 - z0;
        var shape = new HomeShape.Builder(x0, z0, wide, deep).seed(CityBuilding.mix(home.id ^ home.seed ^ 0x526f6f6d73L));
        CitySource.Features around = home.nearby(STREET);
        boolean[] taken = new boolean[wide * deep];
        boolean terraced = false;
        for (CitySource.Building other : around.buildings()) if (other.base() < 3) terraced |= stand(other, x0, z0, wide, deep, taken);
        int street = street(home, around);
        CityBuilding.Slice[] columns = new CityBuilding.Slice[wide * deep];
        // The lowest block over the rooms that has to stay: a roof, or the filled space under it.
        int lid = home.top;
        for (int i = 0; i < columns.length; i++) {
            columns[i] = home.column(x0 + i % wide + .5, z0 + i / wide + .5, 1);
            // Where two footprints overlap the other building may win the block, so nothing is planned there.
            if (columns[i] != null && !taken[i]) lid = Math.min(lid, Math.min(columns[i].roof(), columns[i].eave()));
        }
        int floors = Math.max(0, (lid - home.bottom) / home.storey);
        for (int i = 0; i < columns.length; i++) {
            int x = x0 + i % wide, z = z0 + i / wide;
            CityBuilding.Slice s = columns[i];
            if (taken[i]) shape.taken(x, z);
            else if (s == null) {
                if (!beside(columns, i, wide)) continue;
                if (!home.level(x, z)) shape.barred(x, z);
            } else if (!s.edge() || enclosed(columns, taken, i, wide)) shape.inside(x, z);
            else {
                shape.outerWall(x, z);
                if (s.face() == street && !s.corner()) shape.street(x, z);
                for (int f = 0; f < floors; f++) for (int h = 1; h <= 2; h++)
                    if (s.shell(home.bottom + f * home.storey + h).is(home.glazing())) shape.window(x, f, z);
            }
        }
        int[] heights = new int[floors];
        java.util.Arrays.fill(heights, home.storey);
        return shape.floors(heights).use(terraced ? HomeUse.TERRACED : HomeUse.DETACHED).build();
    }

    /**
     * Whether a wall block has nothing but the home itself round it. Slanted walls are two blocks thick in places, which would leave a
     * narrow terraced house no room; the inner block becomes room, and the outside looks the same.
     */
    private static boolean enclosed(CityBuilding.Slice[] columns, boolean[] taken, int i, int wide) {
        for (int step : new int[]{-wide, -1, 1, wide}) if (columns[i + step] == null || taken[i + step]) return false;
        return true;
    }

    private static boolean beside(CityBuilding.Slice[] columns, int i, int wide) {
        int x = i % wide;
        return x > 0 && columns[i - 1] != null || x < wide - 1 && columns[i + 1] != null
                || i >= wide && columns[i - wide] != null || i + wide < columns.length && columns[i + wide] != null;
    }

    /** Marks the blocks of a box another building stands on; true if it has any. */
    private static boolean stand(CitySource.Building other, int x0, int z0, int wide, int deep, boolean[] taken) {
        double[] outline = other.rings().getFirst();
        double west = Double.MAX_VALUE, east = -west, north = west, south = -west;
        for (int i = 0; i < outline.length; i += 2) {
            west = Math.min(west, outline[i]); east = Math.max(east, outline[i]);
            north = Math.min(north, outline[i + 1]); south = Math.max(south, outline[i + 1]);
        }
        boolean any = false;
        for (int z = Math.max(0, (int) Math.floor(north) - z0); z < deep && z0 + z <= south; z++)
            for (int x = Math.max(0, (int) Math.floor(west) - x0); x < wide && x0 + x <= east; x++)
                if (stands(other, x0 + x + .5, z0 + z + .5)) any = taken[z * wide + x] = true;
        return any;
    }

    private static boolean stands(CitySource.Building b, double x, double z) {
        boolean in = false;
        for (double[] r : b.rings()) for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
            if (r[j + 1] > z != r[i + 1] > z && x < r[j] + (z - r[j + 1]) * (r[i] - r[j]) / (r[i + 1] - r[j + 1])) in = !in;
        return in;
    }

    /**
     * The outline point that ends the wall a front door belongs in: the one that looks straight out at the closest street,
     * with no building in between. With no street about it is the longest wall that is clear of the neighbours; -1 if none is.
     */
    private static int street(CityBuilding home, CitySource.Features around) {
        double[] r = home.rings.getFirst();
        boolean clockwise = CityBuilding.clockwise(r);
        int best = -1;
        double least = Double.MAX_VALUE;
        for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2) {
            double dx = r[i] - r[j], dz = r[i + 1] - r[j + 1], length = Math.hypot(dx, dz);
            if (length < 2) continue;
            double nx = (clockwise ? dz : -dz) / length, nz = (clockwise ? -dx : dx) / length;
            double mx = (r[i] + r[j]) / 2, mz = (r[i + 1] + r[j + 1]) / 2;
            if (built(around, mx + nx * 1.5, mz + nz * 1.5)) continue;
            double cost = 1000 - length;
            for (CitySource.Road road : around.roads()) {
                if (road.bridge() || road.layer() != 0 || road.kind().equals("motorway") || road.kind().equals("trunk")) continue;
                double rx = road.endX() - road.x(), rz = road.endZ() - road.z(), square = rx * rx + rz * rz;
                double t = square == 0 ? 0 : Math.clamp(((mx - road.x()) * rx + (mz - road.z()) * rz) / square, 0, 1);
                double wx = road.x() + t * rx - mx, wz = road.z() + t * rz - mz, far = Math.hypot(wx, wz);
                if (far > STREET || far == 0) continue;
                double ahead = (wx * nx + wz * nz) / far;
                if (ahead < .5) continue;
                double away = far * (2 - ahead) + Math.max(0, 6 - length) * 2 + (street(road.kind()) ? 0 : 15);
                if (away >= cost || away >= least) continue;
                boolean seen = true;
                for (double d = 1.5; d < far && seen; d += 2) seen = !built(around, mx + wx * d / far, mz + wz * d / far);
                if (seen) cost = away;
            }
            if (cost < least) {
                least = cost;
                best = i;
            }
        }
        return best;
    }

    private static boolean built(CitySource.Features around, double x, double z) {
        for (CitySource.Building b : around.buildings()) if (b.base() < 3 && stands(b, x, z)) return true;
        return false;
    }

    /** Whether houses stand along it, unlike a drive, an alley or a path. */
    private static boolean street(String kind) {
        return switch (kind) {
            case "primary", "secondary", "tertiary", "minor", "residential", "living_street", "unclassified", "pedestrian" -> true;
            default -> false;
        };
    }
}

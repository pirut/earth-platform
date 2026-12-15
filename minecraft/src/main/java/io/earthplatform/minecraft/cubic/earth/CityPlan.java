package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * One horizontal column, shared by all its vertical cubes, lighting and zoom. A coarser
 * column samples the same silhouettes and street profiles at the centres of its voxels.
 */
final class CityPlan {
    interface Terrain {
        int land(int x, int z);
        int water(int x, int z);
        double latitude(int x, int z);
        default int realm(int x, int z) { return Ecoregions.NO_REALM; }
        default int typicalHeight(int x, int z) { return 0; }
        double scale(int x, int z);
    }

    static final CityPlan EMPTY = new CityPlan();
    final Cell[] cells = new Cell[256];
    int highest = Integer.MIN_VALUE;
    int lowest = Integer.MAX_VALUE;

    private CityPlan() {}

    static CityPlan build(int x0, int z0, int step, Terrain terrain, CitySource.Features features,
                          Function<CitySource.Building, CityBuilding> resolve) {
        if (features.buildings().isEmpty() && features.roads().isEmpty()) return EMPTY;
        CityPlan plan = new CityPlan();
        double half = (step >> 1) + .5;
        for (var f : features.buildings()) {
            CityBuilding b = resolve.apply(f);
            // Thin parts of taller buildings should not vanish just because the coarser grid
            // happens to miss their centre. This also preserves sub-metre spires at full scale.
            int x1 = Math.max(0, (int)Math.ceil((b.minX-x0-half)/step));
            int x2 = Math.min(15, (int)Math.floor((b.maxX-x0-half)/step));
            int z1 = Math.max(0, (int)Math.ceil((b.minZ-z0-half)/step));
            int z2 = Math.min(15, (int)Math.floor((b.maxZ-z0-half)/step));
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                CityBuilding.Slice sample = b.sample(x0 + x*step + half, z0 + z*step + half, step);
                if (sample != null) plan.cell(x, z).add(sample);
            }
            if (f.height() >= 36 && (b.maxX-b.minX < step || b.maxZ-b.minZ < step)) {
                double cx = (b.minX+b.maxX)*.5, cz = (b.minZ+b.maxZ)*.5;
                int x = (int)Math.floor((cx-x0)/step), z = (int)Math.floor((cz-z0)/step);
                if (x >= 0 && z >= 0 && x < 16 && z < 16) {
                    var cap = b.sample(cx, cz, step);
                    if (cap != null) plan.cell(x,z).add(cap);
                }
            }
        }
        double scale = Math.clamp(terrain.scale(x0 + step*8, z0 + step*8), .55, 2.5);
        for (Road r : features.roads()) {
            int rank = rank(r.kind());
            if (step >= 4 && rank < 3 || step >= 8 && rank < 5) continue;
            double radius = Math.clamp(radius(rank, r.oneWay()) / scale, 1, 13);
            double extent = radius + (rank >= 3 && rank < 7 && !r.dirt() ? 2 : rank >= 7 || r.bridge() ? 1 : 0);
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), length = Math.hypot(dx, dz);
            if (length < .01) continue;
            int x1 = Math.max(0, (int)Math.ceil((Math.min(r.x(),r.endX())-extent-x0-half)/step));
            int x2 = Math.min(15, (int)Math.floor((Math.max(r.x(),r.endX())+extent-x0-half)/step));
            int z1 = Math.max(0, (int)Math.ceil((Math.min(r.z(),r.endZ())-extent-z0-half)/step));
            int z2 = Math.min(15, (int)Math.floor((Math.max(r.z(),r.endZ())+extent-z0-half)/step));
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                double bx = x0 + x*step + half, bz = z0 + z*step + half;
                double t = Math.clamp(((bx-r.x())*dx + (bz-r.z())*dz)/(length*length), 0, 1);
                double px = r.x() + t*dx, pz = r.z() + t*dz;
                double dist = Math.hypot(bx-px, bz-pz);
                if (dist > extent) continue;
                double signed = ((bx-r.x())*dz - (bz-r.z())*dx)/length;
                double along = Math.abs(dx) >= Math.abs(dz) ? bx : bz;
                Street s = new Street(r, rank, dist, radius, signed, (int)Math.floor(along), dx/length, dz/length,
                        (int)Math.floor(px), (int)Math.floor(pz), Math.min(r.before() + t*length, r.after() + (1-t)*length));
                Cell c = plan.cell(x,z);
                if (r.bridge()) c.bridge = c.better(c.bridge, s);
                else c.road = c.better(c.road, s);
            }
        }
        for (int cell = 0; cell < 256; cell++) {
            Cell c = plan.cells[cell];
            if (c == null) continue;
            int x = x0 + (cell & 15)*step + (step>>1), z = z0 + (cell >> 4)*step + (step>>1);
            if (!c.finish(terrain, x, z, step)) {
                plan.cells[cell] = null;
                continue;
            }
            plan.highest = Math.max(plan.highest, c.top);
            plan.lowest = Math.min(plan.lowest, c.low);
        }
        return plan.highest == Integer.MIN_VALUE ? EMPTY : plan;
    }

    private Cell cell(int x, int z) {
        int i = (z << 4) + x;
        if (cells[i] == null) cells[i] = new Cell();
        return cells[i];
    }

    private static int rank(String kind) {
        return switch (kind) {
            case "motorway" -> 8;
            case "trunk" -> 7;
            case "primary" -> 6;
            case "secondary" -> 5;
            case "tertiary" -> 4;
            case "minor", "residential", "living_street", "unclassified" -> 3;
            case "service", "track" -> 2;
            default -> 1;
        };
    }

    private static double radius(int rank, boolean oneWay) {
        return switch (rank) {
            case 8 -> oneWay ? 5 : 7.5;
            case 7, 6 -> oneWay ? 4 : 6;
            case 5 -> oneWay ? 3.5 : 5;
            case 4 -> 4;
            case 3 -> oneWay ? 2.25 : 3;
            case 2 -> 2;
            default -> 1.15;
        };
    }

    private record Street(Road road, int rank, double distance, double radius, double side, int along,
                          double dx, double dz, int centreX, int centreZ, double run) {
        // Median along the centre line removes isolated bumps without flattening a slope.
        int grade(Terrain terrain) {
            int x = (int)Math.round(5*dx), z = (int)Math.round(5*dz);
            int a = terrain.land(centreX-x, centreZ-z), b = terrain.land(centreX+x, centreZ+z);
            return Math.clamp(terrain.land(centreX, centreZ), Math.min(a,b), Math.max(a,b));
        }
        boolean verge() { return distance > radius; }
        boolean post() { return road.bridge() && verge() && distance >= radius + .4; }
        boolean light() {
            // One column of the pavement at regular intervals, staggered across the street.
            return rank >= 4 && rank < 7 && !road.dirt() && !road.bridge()
                    && distance > radius + .75 && distance <= radius + 1.5
                    && Math.floorMod(along, 32) == (side < 0 ? 16 : 0);
        }
        boolean pier() { return distance < 1.25 && Math.floorMod(along, 24) < 2; }
        Block paving(boolean junction, int voxel) {
            if (verge()) return distance < radius + .85 ? POLISHED_ANDESITE : SMOOTH_STONE;
            if (road.dirt()) return rank < 2 ? DIRT_PATH : COARSE_DIRT;
            if (rank == 1) return STONE_BRICKS;
            if (rank == 2) return ANDESITE;
            if (rank >= 4 && voxel == 1 && !junction) {
                double d = Math.abs(side);
                if (rank >= 6 && distance > radius - .9) return WHITE_CONCRETE;
                double halfStripe = .5 * Math.max(Math.abs(dx),Math.abs(dz));
                if (!road.oneWay() && side >= -halfStripe && side < halfStripe && distance < 1) return rank >= 5 ? YELLOW_TERRACOTTA :
                        Math.floorMod(along, 9) < 4 ? WHITE_CONCRETE : GRAY_CONCRETE;
                double stripe = road.oneWay() ? side : d - 3;
                if (radius >= 4 && stripe >= -halfStripe && stripe < halfStripe && Math.floorMod(along, 10) < 4)
                    return WHITE_CONCRETE;
            }
            return GRAY_CONCRETE;
        }
    }

    static final class Cell {
        private List<CityBuilding.Slice> parts;
        private Street road, bridge;
        private int ground, roadY, deck, bed, low, top;
        private boolean junction, crossing, lamp, intersection, wet;
        private int nodeX, nodeZ;
        int top() { return top; }
        boolean overWater() { return wet && bridge != null; }
        boolean open() { return !lamp && parts == null && bridge == null && (road == null || ground == roadY); }

        private void add(CityBuilding.Slice slice) {
            if (parts == null) parts = new ArrayList<>(1);
            parts.add(slice);
        }

        private Street better(Street a, Street b) {
            if (a == null) return b;
            if (a.road.layer() != b.road.layer()) return a.road.layer() > b.road.layer() ? a : b;
            double det = a.dx*b.dz - b.dx*a.dz;
            if (Math.abs(det) > .55 && Math.min(a.rank,b.rank) >= 3 && !a.road.bridge()) {
                // Grade both directions from the same point, including the marked crossings.
                double offset = ((b.road.x()-a.road.x())*b.dz - (b.road.z()-a.road.z())*b.dx) / det;
                int ix = (int)Math.floor(a.road.x()+offset*a.dx), iz = (int)Math.floor(a.road.z()+offset*a.dz);
                if (Math.abs(ix-a.centreX) <= 16 && Math.abs(iz-a.centreZ) <= 16) {
                    intersection = true;
                    nodeX = ix;
                    nodeZ = iz;
                }
                if (!a.verge() && !b.verge()) junction = true;
                if (a.verge() != b.verge() && Math.max(a.rank,b.rank) >= 4) {
                    Street street = a.verge() ? b : a;
                    crossing |= ((int)Math.floor(street.side) & 1) == 0;
                }
            }
            if (a.verge() != b.verge()) return a.verge() ? b : a;
            if (a.rank != b.rank) return a.rank > b.rank ? a : b;
            return a.distance <= b.distance ? a : b;
        }

        private boolean finish(Terrain t, int x, int z, int step) {
            ground = t.land(x, z);
            int water = t.water(x, z);
            wet = water > ground;
            if (parts != null) {
                // No solid plinth across a mapped river or bay. Small shoreline discrepancies
                // are left to the foundation, as are steep-sided lots on sloping streets.
                if (wet && water - ground > 2) parts = null;
                else {
                    parts.removeIf(p -> p.roof() <= ground - 1);
                    if (parts.isEmpty()) parts = null;
                }
            }
            if (parts != null) {
                parts.sort(Comparator.comparingInt(CityBuilding.Slice::bottom).reversed()
                        .thenComparing(Comparator.comparingInt(CityBuilding.Slice::roof).reversed())
                        .thenComparingLong(s -> s.building().id));
                if (parts.getLast().building().ground == parts.getLast().bottom()) road = null;
            }
            if (wet && road != null) {
                // A short ditch under an otherwise continuous road can have a culvert.
                // Never extend an untagged causeway across open water.
                int dx = (int)Math.round(road.dx*4), dz = (int)Math.round(road.dz*4);
                if (water-ground > 3 || t.land(x-dx,z-dz) < water || t.land(x+dx,z+dz) < water) road = null;
            }
            if (road == null && parts == null && bridge == null) return false;
            low = Integer.MAX_VALUE;
            top = ground;
            if (road != null) {
                int centre = intersection ? t.land(nodeX, nodeZ) : road.grade(t);
                roadY = wet ? water + 1 : Math.clamp(centre, ground-2, ground+2);
                low = wet ? roadY : Math.min(roadY - 1, ground);
                lamp = step == 1 && road.light() && !junction && bridge == null && parts == null;
                top = roadY + (lamp ? 5 : 0);
            }
            if (bridge != null) {
                int centre = Math.max(t.land(bridge.centreX, bridge.centreZ), t.water(bridge.centreX, bridge.centreZ));
                int lift = Math.max(1, bridge.road.layer()) * 5;
                int ramp = Math.min(lift, 1 + (int)(bridge.run/3));
                deck = Math.max(Math.max(ground, water) + 1, centre + ramp);
                bed = bridge.pier() && road == null && deck-ground <= 48 ? ground : deck-1;
                low = Math.min(low, bed);
                top = Math.max(top, deck + (bridge.post() ? 1 : 0));
            }
            if (parts != null) for (var p : parts) {
                int base = p.bottom();
                low = Math.min(low, base == p.building().ground ? Math.min(base, ground) : base);
                top = Math.max(top, p.roof());
            }
            return true;
        }

        boolean replaced(int y) { return y >= low && y <= Math.max(ground + 32, top + 2); }

        /** A null state leaves the original terrain or the water under a bridge in place. */
        BlockState state(int y, int voxel) {
            if (!replaced(y)) return null;
            if (bridge != null) {
                if (bridge.post() && y == deck+1) return STONE_BRICK_WALL.defaultBlockState();
                if (y == deck) return bridge.paving(junction, voxel).defaultBlockState();
                if (y == deck-1 || bridge.pier() && y >= bed && y < deck) return STONE_BRICKS.defaultBlockState();
            }
            if (parts != null) {
                for (var p : parts) {
                    if (y >= p.bottom() && y <= p.roof()) return p.state(y, voxel);
                    if (p.bottom() == p.building().ground && y < p.bottom() && y >= ground)
                        return STONE_BRICKS.defaultBlockState();
                }
            }
            if (road != null) {
                if (lamp && voxel == 1 && y > roadY && y <= roadY + 5)
                    return switch (y-roadY) {
                        case 1, 5 -> POLISHED_DEEPSLATE.defaultBlockState();
                        case 4 -> OCHRE_FROGLIGHT.defaultBlockState();
                        default -> IRON_BARS.defaultBlockState();
                    };
                if (y == roadY) return crossing && !junction && voxel == 1 ? WHITE_CONCRETE.defaultBlockState()
                        : road.paving(junction, voxel).defaultBlockState();
                if (y < roadY && y >= low) return STONE.defaultBlockState();
            }
            if (road == null && ((bridge != null && y < deck) || (y <= ground && parts == null))) return null;
            return AIR.defaultBlockState();
        }
    }
}

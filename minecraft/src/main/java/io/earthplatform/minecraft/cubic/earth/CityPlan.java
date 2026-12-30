package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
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
        default CityBridges bridges() { return null; }
        default boolean detailedCities() { return false; }
        default boolean horizonCities() { return false; }
        default boolean streetCities() { return false; }
        /** Mapped buildings and roads about a building being furnished. Never asked for in styles before streets-v4. */
        @Nullable default CitySource.Features nearby(int x0, int z0, int width) { return null; }
        /** Who plans a building's rooms if this thread must never wait, as the server thread; null to plan them here. */
        @Nullable default Executor roomWorkers() { return null; }
        /** Interiors plug in at {@link CityRooms}; only tests replace this. */
        default CityRooms planRooms(CityBuilding building) { return new CityRooms(building); }
        default boolean warmCoast(int x, int z) { return false; }
        /** Whether a footpath or track leaves no mark on the ground drawn at a column, or far voxel, as on a glacier. */
        default boolean pathless(int x, int z, int step) { return false; }
        default int surveyedHeight(CitySource.Building feature) { return 0; }
        default CitySource.Features surroundings(int x0, int z0, int width) { return null; }
        /** Heights, widths and paving of streets-v4; null in older styles. */
        @Nullable default CityStreets streets() { return null; }
        /** Ground and water of a column on its own, whose neighbours nobody will ask for. Only asked for by {@link #streets()}. */
        default int[] ground(int x, int z) { return new int[] {land(x, z), water(x, z)}; }
        /** The bundled English name of the country, empty where unknown. Only asked for by {@link #streets()}. */
        default String country(int x, int z) { return ""; }
        /** The top block of natural ground and what is under it. Only asked for by {@link #streets()}. */
        default BlockState[] cover(int x, int z) { return new BlockState[] {GRASS_BLOCK.defaultBlockState(), DIRT.defaultBlockState()}; }
    }

    static final CityPlan EMPTY = new CityPlan();
    final Cell[] cells = new Cell[256];
    int highest = Integer.MIN_VALUE;
    int lowest = Integer.MAX_VALUE;
    int clearance = 34;

    private CityPlan() {}

    static CityPlan build(int x0, int z0, int step, Terrain terrain, CitySource.Features features,
                          Function<CitySource.Building, CityBuilding> resolve) {
        return build(x0, z0, step, terrain, features, resolve, -1, null);
    }

    /** Resolve one near cell with the canonical chunk origin, scale and complete feature halo.
     * The temporary layout stays private; it must never enter a near-plan cache.
     */
    static Cell placementCell(int x, int z, Terrain terrain, CitySource.Features features,
                              Function<CitySource.Building, CityBuilding> resolve) {
        return placementCell(x, z, terrain, new PlacementInput(x, z, features), resolve);
    }

    /** Retain only the last chunk's shore context: development bounds can be large in cities. */
    static final class PlacementInput {
        private final int x0, z0;
        private final CitySource.Features features;
        private CityShore.Input shore;
        private boolean shoreReady;

        PlacementInput(int x, int z, CitySource.Features features) {
            x0 = x & ~15; z0 = z & ~15;
            this.features = features;
        }
        boolean covers(int x, int z) { return (x & ~15) == x0 && (z & ~15) == z0; }
        private CityShore.Column[] shore(Terrain terrain, int target) {
            if (!shoreReady) {
                shore = CityShore.prepare(x0, z0, 1, terrain, features);
                shoreReady = true;
            }
            return CityShore.plan(shore, target);
        }
    }

    static Cell placementCell(int x, int z, Terrain terrain, PlacementInput input,
                              Function<CitySource.Building, CityBuilding> resolve) {
        if (!input.covers(x, z)) throw new IllegalArgumentException("Tree cell outside chunk input");
        int target = (z & 15)*16 + (x & 15);
        return build(input.x0, input.z0, 1, terrain, input.features, resolve, target, input).cells[target];
    }

    private static CityPlan build(int x0, int z0, int step, Terrain terrain, CitySource.Features features,
                                  Function<CitySource.Building, CityBuilding> resolve, int target, PlacementInput input) {
        int minX = target < 0 ? 0 : target & 15, maxX = target < 0 ? 15 : minX;
        int minZ = target < 0 ? 0 : target >> 4, maxZ = target < 0 ? 15 : minZ;
        CityBridges bridges = terrain.bridges();
        List<CityBridges.Span> spans = bridges == null || !CityBridges.candidate(features) ? List.of() : bridges.spans(x0, z0, step*16, terrain);
        CityShore.Column[] shore = !terrain.detailedCities() ? null : input == null
                ? CityShore.plan(x0, z0, step, terrain, features, target) : input.shore(terrain, target);
        if (features.buildings().isEmpty() && features.roads().isEmpty() && spans.isEmpty() && shore == null
                && (terrain.streets() == null || !terrain.streets().centre(x0, z0, step*16))) return EMPTY;
        CityPlan plan = new CityPlan();
        // A corrected water surface can sit six blocks below the old false shore.
        if (shore != null) plan.clearance = 40;
        double half = (step >> 1) + .5;
        for (var f : features.buildings()) {
            if (spans.stream().anyMatch(span -> span.owns(f))) continue;
            CityBuilding b = resolve.apply(f);
            // Thin parts of taller buildings should not vanish just because the coarser grid
            // happens to miss their centre. This also preserves sub-metre spires at full scale.
            int x1 = Math.max(minX, (int)Math.ceil((b.minX-x0-half)/step));
            int x2 = Math.min(maxX, (int)Math.floor((b.maxX-x0-half)/step));
            int z1 = Math.max(minZ, (int)Math.ceil((b.minZ-z0-half)/step));
            int z2 = Math.min(maxZ, (int)Math.floor((b.maxZ-z0-half)/step));
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                CityBuilding.Slice sample = b.sample(x0 + x*step + half, z0 + z*step + half, step);
                if (sample != null) plan.cell(x, z).add(sample);
            }
            if (f.height() >= 36 && (b.maxX-b.minX < step || b.maxZ-b.minZ < step)) {
                double cx = (b.minX+b.maxX)*.5, cz = (b.minZ+b.maxZ)*.5;
                int x = (int)Math.floor((cx-x0)/step), z = (int)Math.floor((cz-z0)/step);
                if (x >= minX && z >= minZ && x <= maxX && z <= maxZ) {
                    var cap = b.sample(cx, cz, step);
                    if (cap != null) plan.cell(x,z).add(cap);
                }
            }
        }
        double measuredScale = terrain.scale(x0 + step*8, z0 + step*8);
        double scale = terrain.horizonCities() ? measuredScale : Math.clamp(measuredScale, .55, 2.5);
        List<Road> roads = features.roads();
        CityStreets streets = terrain.streets();
        CityStreets.Field field = streets == null ? null : streets.field(x0, z0, step*16);
        CityRoads[] profiles = null;
        Map<Node, Arms> nodes = null;
        if (terrain.horizonCities() && (step == 1 || streets != null)) {
            // A stable fold also makes overlapping profiles independent of source feature order.
            roads = roads.stream().sorted(ROAD_ORDER).toList();
            profiles = new CityRoads[roads.size()];
            nodes = new HashMap<>();
            for (int i = 0; i < profiles.length; i++) {
                Road r = roads.get(i);
                if (streets != null && distant(rank(r.kind()), step) && !streets.pavable(r, rank(r.kind()))) continue;
                CityRoads profile = streets == null ? CityRoads.design(r, rank(r.kind()), scale) : streets.design(r, rank(r.kind()));
                profiles[i] = profile;
                if (step > 1 || !profile.crossings()) continue;
                double dx = r.endX()-r.x(), dz = r.endZ()-r.z(), length = Math.hypot(dx,dz);
                if (length < .01) continue;
                nodes.computeIfAbsent(new Node(r.x(),r.z(),r.layer()), n -> new Arms()).add(dx/length,dz/length);
                nodes.computeIfAbsent(new Node(r.endX(),r.endZ(),r.layer()), n -> new Arms()).add(-dx/length,-dz/length);
            }
        }
        for (int index = 0; index < roads.size(); index++) {
            Road r = roads.get(index);
            int rank = rank(r.kind());
            CityRoads design = profiles != null ? profiles[index]
                    : terrain.horizonCities() && !distant(rank, step) ? CityRoads.design(r, rank, scale) : null;
            // A town paved from front to front keeps its small streets to the last mapped level.
            if (distant(rank, step) && (design == null || design.section == null || !design.section.paved())) {
                if (profiles != null) profiles[index] = null;
                continue;
            }
            boolean path = path(r);
            double radius = design == null ? Math.clamp(radius(rank, r.oneWay()) / scale, 1, 13) : design.radius;
            double extent = design == null ? radius + (rank >= 3 && rank < 7 && !r.dirt() ? 2 : rank >= 7 || r.bridge() ? 1 : 0)
                    : design.extent;
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), length = Math.hypot(dx, dz);
            if (length < .01) continue;
            int x1 = Math.max(minX, (int)Math.ceil((Math.min(r.x(),r.endX())-extent-x0-half)/step));
            int x2 = Math.min(maxX, (int)Math.floor((Math.max(r.x(),r.endX())+extent-x0-half)/step));
            int z1 = Math.max(minZ, (int)Math.ceil((Math.min(r.z(),r.endZ())-extent-z0-half)/step));
            int z2 = Math.min(maxZ, (int)Math.floor((Math.max(r.z(),r.endZ())+extent-z0-half)/step));
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                double bx = x0 + x*step + half, bz = z0 + z*step + half;
                double t = Math.clamp(((bx-r.x())*dx + (bz-r.z())*dz)/(length*length), 0, 1);
                double px = r.x() + t*dx, pz = r.z() + t*dz;
                double dist = Math.hypot(bx-px, bz-pz);
                if (dist > extent) continue;
                // A deck ends at its abutment. Rounded off, its railings stood on the street it leads to.
                if (streets != null && r.bridge() && (t == 0 || t == 1) && streets.bridge(r).ends(r, t == 0)) continue;
                double signed = ((bx-r.x())*dz - (bz-r.z())*dx)/length;
                if (design != null && !design.contains(dist, signed)) continue;
                // A mapped lawn or water beyond the pavement ends the paving of a town centre.
                if (streets != null && dist > radius+design.verge && !CityStreets.open(features.waterfront(), (int)Math.floor(bx), (int)Math.floor(bz))) continue;
                if (path && terrain.pathless(x0 + x*step + (step>>1), z0 + z*step + (step>>1), step)) continue;
                double along = Math.abs(dx) >= Math.abs(dz) ? bx : bz;
                Street s = new Street(r, rank, dist, radius, signed, (int)Math.floor(along), dx/length, dz/length,
                        px, pz, Math.min(r.before() + t*length, r.after() + (1-t)*length),
                        design, design == null ? along : CityRoads.phase(bx, bz, dx/length, dz/length), length);
                Cell c = plan.cell(x,z);
                if (r.bridge()) c.bridge = c.better(c.bridge, s, nodes);
                else {
                    c.road = c.better(c.road, s, nodes);
                    if (streets != null) {
                        if (c.grade == null) c.grade = new CityStreets.Grade();
                        c.grade.add(field, design, rank, dist, signed, px, pz, dx/length, dz/length, true);
                    }
                }
            }
        }
        for (CityBridges.Span span : spans) for (int z=minZ; z<=maxZ; z++) for (int x=minX; x<=maxX; x++) {
            CityBridges.Slice sample = span.sample(x0+x*step, z0+z*step, step);
            if (sample != null) plan.cell(x,z).suspension = sample;
        }
        if (streets != null) {
            for (int i = 0; i < profiles.length; i++) if (profiles[i] != null && !roads.get(i).bridge()) bend(plan, field, roads.get(i), profiles[i], x0, z0, step, minX, maxX, minZ, maxZ);
            int[][] entrances = step == 1 ? streets.entrances(x0, z0, target) : null;
            var pads = streets.ground(x0, z0, step, roads, profiles, field, features.waterfront(), i -> {
                Cell c = plan.cells[i];
                return c != null && !c.bare() || shore != null && shore[i] != null && !shore[i].keepsVegetation();
            }, entrances, target);
            for (int i = 0; i < 256; i++) {
                if (pads != null && pads[i] != null) plan.cell(i & 15, i >> 4).pad = pads[i];
                Cell c = plan.cells[i];
                if (c == null) continue;
                if (c.bridge != null) c.deckLevel = streets.bridge(c.bridge.road)
                        .at(c.bridge.road, x0 + (i & 15)*step + half, z0 + (i >> 4)*step + half);
                if (c.grade == null) continue;
                if (entrances != null && entrances[i] != null)
                    c.grade.door(2*entrances[i][0] - 1 - entrances[i][1], 2*entrances[i][0] + entrances[i][1]);
                c.halves = c.grade.halves(field, x0 + (i & 15)*step + half, z0 + (i >> 4)*step + half);
                c.grade = null;
                c.graded = true;
            }
        }
        // A street's height doesn't come from its column, so a far one only needs the ground the column is drawn with.
        Terrain natural = streets != null && step > 1 && terrain instanceof CityEarthGenerator city ? city.shoreTerrain(step) : terrain;
        for (int cell = target < 0 ? 0 : target; cell < (target < 0 ? 256 : target+1); cell++) {
            // A lawn that was graded beside a street is the street's.
            if (shore != null && shore[cell] != null && (plan.cells[cell] == null || plan.cells[cell].pad == null)) plan.cell(cell & 15, cell >> 4).shore = shore[cell];
            Cell c = plan.cells[cell];
            if (c == null) continue;
            int x = x0 + (cell & 15)*step + (step>>1), z = z0 + (cell >> 4)*step + (step>>1);
            if (!c.finish(natural, x, z, step)) {
                plan.cells[cell] = null;
                continue;
            }
            c.structureLow = c.low;
            if (c.shore != null) {
                c.low = Math.min(c.low, c.shore.low());
                if (c.road == null && c.parts == null && c.bridge == null && c.suspension == null)
                    c.top = c.shore.top();
            }
            // Keep overhanging park branches beyond the clearance of a nearby
            // path, lot or roof. Use the map halo so chunk edges behave identically.
            if (terrain.detailedCities() && !c.keepsVegetation() && !c.overWater())
                c.parkEdge = CityShore.nearPark(features.waterfront(),x,z);
            plan.highest = Math.max(plan.highest, step == 1 ? c.sky() : c.top);
            plan.lowest = Math.min(plan.lowest, c.low);
        }
        return plan.highest == Integer.MIN_VALUE ? EMPTY : plan;
    }

    /** Lets a street bend the height of the ones it crosses, a little further than it is wide. */
    private static void bend(CityPlan plan, CityStreets.Field field, Road r, CityRoads design, int x0, int z0, int step,
                             int minX, int maxX, int minZ, int maxZ) {
        int rank = rank(r.kind());
        double length = Math.hypot(r.endX()-r.x(), r.endZ()-r.z()), wide = CityStreets.Grade.fade(design.radius), half = (step >> 1) + .5;
        if (rank < 2 || length < .01) return;
        int x1 = Math.max(minX, (int)Math.ceil((Math.min(r.x(),r.endX())-wide-x0-half)/step));
        int x2 = Math.min(maxX, (int)Math.floor((Math.max(r.x(),r.endX())+wide-x0-half)/step));
        int z1 = Math.max(minZ, (int)Math.ceil((Math.min(r.z(),r.endZ())-wide-z0-half)/step));
        int z2 = Math.min(maxZ, (int)Math.floor((Math.max(r.z(),r.endZ())+wide-z0-half)/step));
        for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
            Cell c = plan.cells[z*16 + x];
            if (c != null && c.grade != null) c.grade.near(field, design, r, rank, length, x0 + x*step + half, z0 + z*step + half);
        }
    }

    /** Whether a road is too small for a distant level, unless a town is paved round it. */
    private static boolean distant(int rank, int step) { return step >= 4 && rank < 3 || step >= 8 && rank < 5; }

    private Cell cell(int x, int z) {
        int i = (z << 4) + x;
        if (cells[i] == null) cells[i] = new Cell();
        return cells[i];
    }

    /** A footpath or track, which some ground takes no mark of. */
    static boolean path(Road r) { return !r.bridge() && (rank(r.kind()) == 1 || r.kind().equals("track")); }

    static int rank(String kind) {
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

    // Endpoint identity comes from mapped coordinates, not rounded intersection arithmetic.
    private static final double NODE_EPSILON = 1e-7;
    private record Node(double x, double z, int layer) {}
    private static final class Arms {
        private final List<double[]> directions = new ArrayList<>(3);
        void add(double dx, double dz) {
            if (directions.size() == 3) return;
            for (double[] d : directions) if (dx*d[0] + dz*d[1] > 1-1e-8) return;
            directions.add(new double[]{dx,dz});
        }
        boolean through() { return directions.size() >= 3; }
    }

    private static boolean forward(Road r) {
        return r.x() < r.endX() || r.x() == r.endX() && r.z() <= r.endZ();
    }

    static final Comparator<Road> ROAD_ORDER = Comparator
            .comparingInt(Road::layer)
            .thenComparingDouble(r -> Math.min(r.x(),r.endX()))
            .thenComparingDouble(r -> forward(r) ? r.z() : r.endZ())
            .thenComparingDouble(r -> Math.max(r.x(),r.endX()))
            .thenComparingDouble(r -> forward(r) ? r.endZ() : r.z())
            .thenComparing(Road::kind).thenComparing(Road::dirt).thenComparing(Road::bridge)
            .thenComparing(Road::oneWay)
            .thenComparingDouble(Road::x).thenComparingDouble(Road::z)
            .thenComparingDouble(Road::before).thenComparingDouble(Road::after);

    private static Node sharedNode(Street a, Street b, double offset, double otherOffset) {
        boolean start = Math.abs(offset) <= NODE_EPSILON;
        boolean end = Math.abs(offset-a.length) <= NODE_EPSILON;
        boolean otherStart = Math.abs(otherOffset) <= NODE_EPSILON;
        boolean otherEnd = Math.abs(otherOffset-b.length) <= NODE_EPSILON;
        if (!(start || end) || !(otherStart || otherEnd)) return null;
        double ax = start ? a.road.x() : a.road.endX(), az = start ? a.road.z() : a.road.endZ();
        double bx = otherStart ? b.road.x() : b.road.endX(), bz = otherStart ? b.road.z() : b.road.endZ();
        if (Math.hypot(ax-bx,az-bz) > NODE_EPSILON) return null;
        // Pick an actual endpoint even if a reconstructed coordinate lies just below an integer.
        return ax < bx || ax == bx && az <= bz ? new Node(ax,az,a.road.layer()) : new Node(bx,bz,a.road.layer());
    }

    private record Street(Road road, int rank, double distance, double radius, double side, int along,
                          double dx, double dz, double px, double pz, double run, CityRoads design, double phase, double length) {
        int centreX() { return (int)Math.floor(px); }
        int centreZ() { return (int)Math.floor(pz); }
        // Median along the centre line removes isolated bumps without flattening a slope.
        int grade(Terrain terrain) {
            int x = (int)Math.round(5*dx), z = (int)Math.round(5*dz);
            int centreX = centreX(), centreZ = centreZ();
            int a = terrain.land(centreX-x, centreZ-z), b = terrain.land(centreX+x, centreZ+z);
            return Math.clamp(terrain.land(centreX, centreZ), Math.min(a,b), Math.max(a,b));
        }
        boolean verge() { return distance > radius; }
        boolean post() { return road.bridge() && verge() && distance >= radius + .4; }
        boolean light() {
            double lightSide = design != null && (dx < 0 || dx == 0 && dz < 0) ? -side : side;
            // One column of the pavement at regular intervals, staggered across the street.
            return (design == null || design.sidewalk) && rank >= 4 && rank < 7 && !road.dirt() && !road.bridge()
                    && distance > radius + .75 && distance <= radius + 1.5
                    && Math.floorMod(along, 32) == (lightSide < 0 ? 16 : 0);
        }
        boolean pier() { return distance < 1.25 && Math.floorMod(along, 24) < 2; }
        Block paving(boolean junction, int voxel) {
            if (design != null) return design.paving(distance, side, phase, dx, dz, junction, voxel);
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
        private CityBridges.Slice suspension;
        private CityShore.Column shore;
        private int ground, waterTop, roadY, roadBed, deck, bed, low, structureLow, top;
        private boolean junction, crossing, lamp, intersection, wet, parkEdge;
        private int nodeX, nodeZ;
        private CityStreets.Grade grade;
        private CityStreets.Pad pad;
        private int halves;
        private boolean roadSlab, deckSlab, cut, graded;
        private double deckLevel;
        int top() { return top; }
        private boolean bare() { return road == null && parts == null && bridge == null && suspension == null; }
        /** The highest block that keeps out the sky: the top, or the half block on it that distant columns leave out. */
        int sky() {
            boolean slab = bare() ? pad != null && (pad.halves() & 1) != 0 : bridge != null && top == deck ? deckSlab
                    : road != null && top == roadY && parts == null && suspension == null && roadSlab;
            return slab ? top + 1 : top;
        }
        boolean keepsVegetation() {
            return shore != null && shore.keepsVegetation() && road == null && bridge == null
                    && parts == null && suspension == null;
        }
        int mappedWater() { return shore == null ? Integer.MIN_VALUE : shore.waterLevel(); }
        boolean overWater() { return shore != null ? shore.overWater() : wet && (bridge != null || suspension != null); }
        boolean open() { return (shore == null || road != null || parts != null || shore.open()) && suspension == null && !lamp && parts == null && bridge == null && (road == null || ground == roadY && !roadSlab) && (pad == null || !bare() || pad.level()); }

        private void add(CityBuilding.Slice slice) {
            if (parts == null) parts = new ArrayList<>(1);
            parts.add(slice);
        }

        private Street better(Street a, Street b, Map<Node, Arms> nodes) {
            if (a == null) return b;
            if (a.road.layer() != b.road.layer()) return a.road.layer() > b.road.layer() ? a : b;
            double det = a.dx*b.dz - b.dx*a.dz;
            boolean modern = a.design != null;
            if (Math.abs(det) > .55 && Math.min(a.rank,b.rank) >= 3 && !a.road.bridge()
                    && (!modern || !b.road.bridge() && !a.road.dirt() && !b.road.dirt()
                    && !a.design.ramp && !b.design.ramp && !a.design.expressway && !b.design.expressway)) {
                // Grade both directions from the same point, including the marked crossings.
                double offset = ((b.road.x()-a.road.x())*b.dz - (b.road.z()-a.road.z())*b.dx) / det;
                double otherOffset = ((b.road.x()-a.road.x())*a.dz - (b.road.z()-a.road.z())*a.dx) / det;
                Node node = modern ? sharedNode(a,b,offset,otherOffset) : null;
                int ix = (int)Math.floor(node == null ? a.road.x()+offset*a.dx : node.x),
                        iz = (int)Math.floor(node == null ? a.road.z()+offset*a.dz : node.z);
                // Only absorb floating-point error, never a radius-sized extension past an end.
                boolean onSegments = !modern || offset >= -NODE_EPSILON && offset <= a.length+NODE_EPSILON
                        && otherOffset >= -NODE_EPSILON && otherOffset <= b.length+NODE_EPSILON;
                if (onSegments && Math.abs(ix-a.centreX()) <= 16 && Math.abs(iz-a.centreZ()) <= 16) {
                    intersection = true;
                    nodeX = ix;
                    nodeZ = iz;
                }
                if (onSegments && !a.verge() && !b.verge()) junction = true;
                boolean interiorNode = !modern || offset > a.radius && offset < a.length-a.radius
                        || otherOffset > b.radius && otherOffset < b.length-b.radius
                        || node != null && nodes != null && nodes.containsKey(node) && nodes.get(node).through();
                if (onSegments && interiorNode && (!modern || nodes != null) && a.verge() != b.verge() && Math.max(a.rank,b.rank) >= 4) {
                    Street street = a.verge() ? b : a;
                    crossing |= modern ? a.design.crossings() && b.design.crossings() && street.design.crossingStripe(street.side,street.dx,street.dz)
                            : ((int)Math.floor(street.side) & 1) == 0;
                }
            }
            if (a.verge() != b.verge()) {
                Street off = a.verge() ? a : b, on = a.verge() ? b : a;
                // In streets-v4 a path drawn along a pavement is that pavement.
                return on.rank == 1 && off.rank > 2 && off.design != null && off.design.section != null && off.design.sidewalk ? off : on;
            }
            if (a.rank != b.rank) return a.rank > b.rank ? a : b;
            return a.distance <= b.distance ? a : b;
        }

        private boolean finish(Terrain t, int x, int z, int step) {
            // A footpath reaching the promenade must not punch through the face of the seawall.
            if (shore != null && shore.quayEdge() && road != null && (road.rank <= 2 || road.verge())) road = null;
            if (shore != null && road == null && parts == null && bridge == null && suspension == null) {
                ground = top = shore.top();
                low = shore.low();
                return true;
            }
            if (pad != null && bare()) {
                shore = null;
                ground = pad.land();
                low = pad.low();
                top = pad.surface();
                return true;
            }
            ground = t.land(x, z);
            int water = waterTop = t.water(x, z);
            wet = water > ground;
            // The span takes the place of the generic elevated deck. An independent
            // street or a low building beneath an approach still needs its own grade.
            if (suspension != null) bridge = null;
            if (parts != null) {
                // No solid plinth across a mapped river or bay. Small shoreline discrepancies
                // are left to the foundation, as are steep-sided lots on sloping streets.
                if (wet && water - ground > 2) parts = null;
                else {
                    parts.removeIf(p -> p.roof() <= ground - 1 ||
                            suspension != null && p.roof() >= suspension.deck - 2);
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
                if (road.design != null) crossing = false;
                // A short ditch under an otherwise continuous road can have a culvert.
                // Never extend an untagged causeway across open water.
                int dx = (int)Math.round(road.dx*4), dz = (int)Math.round(road.dz*4);
                if (graded && road.verge() || water-ground > 3 || t.land(x-dx,z-dz) < water || t.land(x+dx,z+dz) < water) road = null;
            }
            if (road == null && parts == null && bridge == null && suspension == null) {
                if (shore == null) return false;
                low = shore.low();
                top = shore.top();
                return true;
            }
            low = Integer.MAX_VALUE;
            top = ground;
            if (road != null) {
                int centre = graded ? 0 : intersection ? t.land(nodeX, nodeZ) : road.grade(t);
                roadY = wet ? water + 1 : Math.clamp(centre, ground-2, ground+2);
                if (graded) {
                    if (wet) halves = Math.max(halves, 2*water + 2);
                    roadY = halves >> 1;
                    roadSlab = (halves & 1) != 0 && CityStreets.slab(crossing && !junction ? WHITE_CONCRETE : road.paving(junction || wet, 1)) != null;
                }
                low = roadBed = wet ? roadY : Math.min(roadY - 1, ground);
                lamp = step == 1 && road.light() && !junction && bridge == null && parts == null
                        && (suspension == null || suspension.low > roadY+5);
                top = roadY + (lamp ? 5 : 0);
            }
            if (bridge != null) {
                if (t.streets() == null) {
                    int lift = Math.max(1, bridge.road.layer()) * 5;
                    int centre = Math.max(t.land(bridge.centreX(), bridge.centreZ()), t.water(bridge.centreX(), bridge.centreZ()));
                    int ramp = Math.min(lift, 1 + (int)(bridge.run/3));
                    deck = Math.max(Math.max(ground, water) + 1, centre + ramp);
                } else {
                    // Starts at the height the street arrives at, and climbs in half blocks.
                    cut = true;
                    int halves = (int)Math.round(2*deckLevel);
                    if (wet) halves = Math.max(halves, 2*water + 2);
                    deck = halves >> 1;
                    deckSlab = (halves & 1) != 0 && CityStreets.slab(bridge.paving(junction, 1)) != null;
                }
                bed = bridge.pier() && road == null && deck-ground <= 48 ? Math.min(ground, deck-1) : deck-1;
                low = Math.min(low, bed);
                // Ground above the deck of a bridge in a cut is taken away.
                if (cut && road == null && parts == null && suspension == null) top = deck;
                top = Math.max(top, deck + (bridge.post() ? 1 : 0));
            }
            if (parts != null) for (var p : parts) {
                int base = p.bottom();
                low = Math.min(low, base == p.building().ground ? Math.min(base, ground) : base);
                top = Math.max(top, p.roof());
            }
            if (suspension != null) {
                low = Math.min(low, suspension.low);
                top = Math.max(top, suspension.top);
            }
            return true;
        }

        boolean replaced(int y) { return y >= low && y <= Math.max(ground + 32, top + 2); }

        /** A null state leaves the original terrain or the water under a bridge in place. */
        BlockState state(int y, int voxel, CitySampling purpose) {
            if (parkEdge && y > Math.max(top,ground)+4) return null;
            if (pad != null && bare()) return pad.state(y, purpose);
            if (shore != null && road == null && parts == null && bridge == null && suspension == null)
                return shore.state(y, voxel);
            if (shore != null && y < structureLow) return shoreState(y, voxel);
            if (!replaced(y)) {
                if (shore == null || y > top) return null;
                return shoreState(y, voxel);
            }
            if (suspension != null) {
                BlockState state = suspension.state(y, voxel);
                if (state != null) return state;
                if (road == null && parts == null) return shoreState(y, voxel);
                // The lower road is no longer the highest surface in its column.
                // A coarse sample at the centre of its voxel can miss its one-block top.
                if (road != null && voxel > 1 && Math.floorDiv(roadY,voxel) == Math.floorDiv(y,voxel))
                    return road.paving(junction || wet && road.design != null, voxel).defaultBlockState();
            }
            if (bridge != null) {
                if (bridge.post() && y == deck+1) return STONE_BRICK_WALL.defaultBlockState();
                if (deckSlab && y == deck+1 && purpose != CitySampling.FAR) {
                    BlockState half = CityStreets.slab(bridge.paving(junction, voxel));
                    if (half != null) return half;
                }
                if (y == deck) return bridge.paving(junction, voxel).defaultBlockState();
                if (y == deck-1 || bridge.pier() && y >= bed && y < deck) return STONE_BRICKS.defaultBlockState();
            }
            if (parts != null) {
                for (var p : parts) {
                    if (y >= p.bottom() && y <= p.roof()) return p.state(y, voxel, purpose);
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
                        : road.paving(junction || wet && road.design != null, voxel).defaultBlockState();
                if (roadSlab && y == roadY+1 && purpose != CitySampling.FAR) {
                    BlockState half = CityStreets.slab(crossing && !junction ? WHITE_CONCRETE : road.paving(junction || wet, voxel));
                    if (half != null) return half;
                }
                if (y < roadY && y >= (shore == null ? low : roadBed)) return STONE.defaultBlockState();
            }
            if (road == null && ((bridge != null && y < deck) || (y <= ground && parts == null && !(cut && y > deck))))
                return shoreState(y, voxel);
            if (shore != null && road != null && parts == null && y < roadBed) return shoreState(y, voxel);
            return AIR.defaultBlockState();
        }

        /** The data of a block entity a building's rooms placed at this height, empty if they gave none, or null if they didn't place it. */
        @Nullable CompoundTag blockEntity(int y, BlockState placed) {
            if (parts != null) for (var p : parts)
                if (y >= p.bottom() && y <= p.roof()) return p.blockEntity(y, placed);
            return null;
        }

        private BlockState shoreState(int y, int voxel) {
            if (shore == null) return null;
            BlockState state = shore.state(y, voxel);
            // A shore's vegetation cleanup must not drain existing water under a structure.
            if (state != null && state.isAir() && wet && y <= waterTop) return null;
            return state;
        }
    }
}

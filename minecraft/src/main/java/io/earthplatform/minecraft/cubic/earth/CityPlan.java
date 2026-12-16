package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadCuts;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.function.Function;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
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
        /** Urban worlds only: how a mapped tower part belongs to a larger tower, or null. */
        default CityTowers.Member tower(CitySource.Building feature) { return null; }
        default CityGradeTrim.Cache gradeInputs() { return null; }
        default CityRoadProfiles roadProfiles() { return null; }
        default boolean detailedCities() { return false; }
        default boolean horizonCities() { return false; }
        default boolean urbanCities() { return false; }
        default boolean overtureCities() { return false; }
        default boolean warmCoast(int x, int z) { return false; }
        default int surveyedHeight(CitySource.Building feature) { return 0; }
        default CitySource.Features surroundings(int x0, int z0, int width) { return null; }
        /** The ground a far level actually drew at its voxel centres; the exact terrain at full scale. */
        default Terrain groundLattice(int step) { return this; }
    }

    static final CityPlan EMPTY = new CityPlan();
    final Cell[] cells = new Cell[256];
    int highest = Integer.MIN_VALUE;
    int lowest = Integer.MAX_VALUE;
    // Ordinary trees reach 34 blocks above their roots. Allow for a neighbouring
    // root on higher ground and for the centre of an eight-block canopy voxel.
    private static final int CANOPY_CLEARANCE = 40;
    int clearance = 34;
    boolean hasFloor;
    private boolean hasStackedDecks;

    private CityPlan() {}

    static CityPlan build(int x0, int z0, int step, Terrain terrain, CitySource.Features features,
                          Function<CitySource.Building, CityBuilding> resolve) {
        CityRoadProfiles grades = profiles(terrain, features);
        CityPlan plan = layout(x0, z0, step, terrain, features, resolve, -1, null, grades);
        if (step != 1 || !terrain.overtureCities() || plan == EMPTY) return plan;
        boolean trim = plan.needsTrim();
        var inputs = trim || plan.hasFloor ? CityGradeTrim.inputs(plan, x0, z0, terrain, features, resolve) : null;
        var streets = trim ? CityGradeTrim.solve(inputs) : null;
        var floor = plan.hasFloor ? new CityPodiumGrade(inputs) : null;
        // Choose every surface from the original grades. A fixed corner alone needs no solve.
        for (int i = 0; i < plan.cells.length; i++) {
            Cell c = plan.cells[i];
            if (c == null || !CityCurb.canStep(c.curb)) continue;
            if ((c.curb & CityCurb.FIXED) == 0) {
                c.halfStep = streets.halfStep(i, inputs);
            } else {
                int lows = CityCurb.projectedLows(plan, i, x0, z0, c.roadY, c.road.road, grades, features);
                if (lows == 0) continue;
                if (inputs == null) inputs = CityGradeTrim.inputs(plan, x0, z0, terrain, features, resolve);
                c.halfStep = CityCurb.fixed(inputs, i, lows);
            }
        }
        if (trim) plan.trim(streets);
        if (floor != null) for (int i = 0; i < plan.cells.length; i++) {
            Cell c = plan.cells[i];
            if (c != null && c.podium != null && c.podium.floor) c.podium.pave(floor, i);
        }
        // Both grade solvers and their cached neighbors need the original pair of decks.
        if (plan.hasStackedDecks) plan.separateForks();
        return plan;
    }

    /** Resolve one near cell with the canonical chunk origin, scale and complete feature halo.
     * Only presence and vegetation eligibility are final. Heights and states precede the
     * V5 fill trim. Never fetch neighboring layouts or cache a single target as a full chunk.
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
        private CityGround.Survey ground;
        private boolean groundReady;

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
        private CityGround.Survey ground(Terrain terrain) {
            if (!groundReady) {
                ground = CityGround.survey(x0, z0, 1, terrain, features);
                groundReady = true;
            }
            return ground;
        }
    }

    static Cell placementCell(int x, int z, Terrain terrain, PlacementInput input,
                              Function<CitySource.Building, CityBuilding> resolve) {
        if (!input.covers(x, z)) throw new IllegalArgumentException("Tree cell outside chunk input");
        int target = (z & 15)*16 + (x & 15);
        return layout(input.x0, input.z0, 1, terrain, input.features, resolve, target, input).cells[target];
    }

    // Complete ownership before trimming. Neither tree probes nor neighboring inputs recurse into build.
    static CityPlan layout(int x0, int z0, int step, Terrain terrain, CitySource.Features features,
                           Function<CitySource.Building, CityBuilding> resolve, int target, PlacementInput input) {
        return layout(x0, z0, step, terrain, features, resolve, target, input, profiles(terrain, features));
    }

    private static CityRoadProfiles profiles(Terrain terrain, CitySource.Features features) {
        if (features.roads().isEmpty() || !terrain.urbanCities()) return null;
        CityRoadProfiles grades = terrain.roadProfiles();
        return grades != null ? grades : new CityRoadProfiles(terrain);
    }

    private static CityPlan layout(int x0, int z0, int step, Terrain terrain, CitySource.Features features,
                                   Function<CitySource.Building, CityBuilding> resolve, int target, PlacementInput input,
                                   CityRoadProfiles grades) {
        int minX = target < 0 ? 0 : target & 15, maxX = target < 0 ? 15 : minX;
        int minZ = target < 0 ? 0 : target >> 4, maxZ = target < 0 ? 15 : minZ;
        CityBridges bridges = terrain.bridges();
        List<CityBridges.Span> spans = bridges == null || !CityBridges.candidate(features) ? List.of() : bridges.spans(x0, z0, step*16, terrain);
        CityShore.Column[] shore = !terrain.detailedCities() ? null : input == null
                ? CityShore.plan(x0, z0, step, terrain, features, target) : input.shore(terrain, target);
        // Urban ground evidence comes before any skip or zoom filter, so every level and the
        // tree probe agree on which false water is dry, with or without waterfront data.
        CityGround.Survey ground = !terrain.urbanCities() ? null : input == null
                ? CityGround.survey(x0, z0, step, terrain, features) : input.ground(terrain);
        if (features.buildings().isEmpty() && features.roads().isEmpty() && spans.isEmpty() && shore == null && ground == null) return EMPTY;
        CityPlan plan = new CityPlan();
        // A corrected water surface can sit six blocks below the old false shore.
        if (terrain.urbanCities() || shore != null || ground != null) plan.clearance = CANOPY_CLEARANCE;
        if (terrain.overtureCities()) resolve = CityGalleryRoof.bind(features.buildings(), resolve, x0, z0, step*16);
        double half = (step >> 1) + .5;
        boolean urban = terrain.urbanCities();
        boolean overture = terrain.overtureCities();
        boolean fullNearV5 = target < 0 && step == 1 && overture;
        boolean platform = false;
        Map<CityBuilding.RoofBand, Cell> mappedRoofs = null;
        var porticos = terrain.overtureCities() ? CityColonnade.find(features.buildings(), x0, z0, step*16) : null;
        for (var f : features.buildings()) {
            // The halo still supplies ground and shore evidence above. Resolving a tower
            // outside this column would query its neighbours just for that context.
            if (terrain.overtureCities() && outside(f, x0, z0, step * 16)) continue;
            if (spans.stream().anyMatch(span -> span.owns(f))) continue;
            CityBuilding b = resolve.apply(f);
            if (fullNearV5 && b.podium != null && b.podium.platform()) platform = true;
            if (porticos != null) {
                var portico = CityColonnade.match(porticos, f, b);
                if (portico != null && portico.place(f, b, x0, z0, step)) continue;
            }
            if (mappedRoofs == null && b.cap != null && b.roofBand != null) mappedRoofs = new HashMap<>();
            // A compact mast gets one voxel. Test its centre even in neighbouring plans so
            // they agree on whether to fall back for a hole or a concave outline.
            boolean compactSpire = step > 1 && terrain.overtureCities() && b.isCompactSpire(step);
            if (compactSpire) {
                double cx = (b.minX + b.maxX) * .5, cz = (b.minZ + b.maxZ) * .5;
                var tip = b.sample(cx, cz, step, true);
                if (tip != null) {
                    int x = Math.floorDiv((int) Math.floor(cx) - x0, step);
                    int z = Math.floorDiv((int) Math.floor(cz) - z0, step);
                    if (x >= minX && z >= minZ && x <= maxX && z <= maxZ) plan.cell(x, z).add(tip);
                    continue;
                }
            }
            // Thin parts of taller buildings should not vanish just because the coarser grid
            // happens to miss their centre. This also preserves sub-metre spires at full scale.
            if (step > 1 && (b.frame != null ||
                    urban && (f.height() >= 36 || b.top - b.ground >= 36) && b.isThinFor(step))) {
                int x1 = Math.max(minX, Math.floorDiv((int) Math.floor(b.minX) - x0, step));
                int x2 = Math.min(maxX, Math.floorDiv((int) Math.floor(b.maxX) - x0, step));
                int z1 = Math.max(minZ, Math.floorDiv((int) Math.floor(b.minZ) - z0, step));
                int z2 = Math.min(maxZ, Math.floorDiv((int) Math.floor(b.maxZ) - z0, step));
                for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                    // Frames test the entire aligned cell, even when its centre hits the portal.
                    CityBuilding.Slice sample = b.frame == null
                            ? b.sample(x0 + x*step + half, z0 + z*step + half, step) : null;
                    if (sample == null) sample = b.sampleThinCell(x0 + x*step, z0 + z*step, step, compactSpire);
                    if (sample != null) plan.cell(x, z).add(sample);
                }
                continue;
            }
            int x1 = Math.max(minX, (int)Math.ceil((b.minX-x0-half)/step));
            int x2 = Math.min(maxX, (int)Math.floor((b.maxX-x0-half)/step));
            int z1 = Math.max(minZ, (int)Math.ceil((b.minZ-z0-half)/step));
            int z2 = Math.min(maxZ, (int)Math.floor((b.maxZ-z0-half)/step));
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                CityBuilding.Slice sample = b.sample(x0 + x*step + half, z0 + z*step + half, step);
                if (sample != null) plan.cell(x, z).add(sample);
            }
            if (b.facets == null && f.height() >= 36 && (b.maxX-b.minX < step || b.maxZ-b.minZ < step)) {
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
        List<Road> roads = terrain.urbanCities() ? features.roads().stream().map(CityRoads::canonical).toList() : features.roads();
        Map<Road, CityRoads> profiles = null;
        Map<Node, Arms> nodes = null;
        if (terrain.horizonCities() && step == 1 || terrain.urbanCities()) {
            // A stable fold also makes overlapping profiles independent of source feature order.
            roads = roads.stream().sorted(overture ? V5_ROAD_ORDER : ROAD_ORDER).toList();
            profiles = new HashMap<>();
            nodes = new HashMap<>();
            for (Road r : roads) {
                CityRoads profile = CityRoads.design(r, rank(r.kind()), scale, overture);
                profiles.put(r, profile);
                if (!profile.crossings()) continue;
                double dx = r.endX()-r.x(), dz = r.endZ()-r.z(), length = Math.hypot(dx,dz);
                if (length < .01) continue;
                nodes.computeIfAbsent(new Node(r.x(),r.z(),r.layer()), n -> new Arms()).add(dx/length,dz/length);
                nodes.computeIfAbsent(new Node(r.endX(),r.endZ(),r.layer()), n -> new Arms()).add(-dx/length,-dz/length);
            }
        }
        CityRoadProfiles.Sampler sampler = fullNearV5 && grades != null ? grades.sampler(x0, z0) : null;
        for (Road r : roads) {
            int rank = rank(r.kind());
            boolean omitted = step >= 4 && rank < 3 || step >= 8 && rank < 5;
            if (omitted && (!urban || r.dirt() || r.bridge() || r.layer() > 0)) continue;
            CityRoads design = profiles != null ? profiles.get(r)
                    : terrain.horizonCities() ? CityRoads.design(r, rank, scale, overture) : null;
            double radius = design == null ? Math.clamp(radius(rank, r.oneWay()) / scale, 1, 13) : design.radius;
            double extent = design == null ? radius + (rank >= 3 && rank < 7 && !r.dirt() ? 2 : rank >= 7 || r.bridge() ? 1 : 0)
                    : design.extent;
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), length = Math.hypot(dx, dz);
            if (length < .01) continue;
            boolean footway = fullNearV5 && narrowFootway(r);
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
                double signed = ((bx-r.x())*dz - (bz-r.z())*dx)/length;
                if (design != null && !design.contains(dist, signed)) continue;
                // Keep the exact pavement mask even where zoom omits the street.
                // No grade tile or widened road is needed to clip the coarse canopy.
                if (omitted) {
                    if (!CityGround.protectedVoxel(features.waterfront(), x0 + x*step, z0 + z*step, step))
                        plan.cell(x,z).clearCanopy = true;
                    continue;
                }
                double along = Math.abs(dx) >= Math.abs(dz) ? bx : bz;
                Street s = new Street(r, rank, dist, radius, signed, (int)Math.floor(along), dx/length, dz/length,
                        (int)Math.floor(px), (int)Math.floor(pz), Math.min(r.before() + t*length, r.after() + (1-t)*length),
                        design, design == null ? along : CityRoads.phase(bx, bz, dx/length, dz/length), length,
                        sampler != null ? sampler.sample(r, bx, bz, features)
                                : grades == null ? null : grades.profile(r, bx, bz, features, fullNearV5));
                Cell c = plan.cell(x,z);
                // A losing road still owns its whole footprint, including sidewalks and raised lanes.
                c.footwayOnly &= footway;
                if (urban && !r.dirt()) c.clearCanopy = true;
                if (terrain.urbanCities() && (r.bridge() || r.layer() > 0)) {
                    if (fullNearV5) c.capture(s, nodes, true);
                    else c.capture(s, nodes);
                } else if (r.bridge()) c.bridge = c.better(c.bridge, s, nodes);
                else c.road = c.better(c.road, s, nodes);
            }
        }
        for (CityBridges.Span span : spans) for (int z=minZ; z<=maxZ; z++) for (int x=minX; x<=maxX; x++) {
            CityBridges.Slice sample = span.sample(x0+x*step, z0+z*step, step);
            if (sample != null) plan.cell(x,z).suspension = sample;
        }
        boolean protectedArea = fullNearV5 && CityCurb.mayProtect(features.waterfront(), x0, z0);
        CityGround.View groundView = terrain.urbanCities() ? CityGround.view(terrain, features.waterfront(), x0, z0, step) : null;
        for (int cell = target < 0 ? 0 : target; cell < (target < 0 ? 256 : target+1); cell++) {
            CityGround.Spill spill = ground == null ? null : ground.spill(cell);
            if (ground != null && ground.fix(cell) != null) plan.cell(cell & 15, cell >> 4).fix = ground.fix(cell);
            // Square paving can only replace bare ground. Keep structures, repaired grades and runoff.
            if (shore != null && shore[cell] != null && (!shore[cell].square() || plan.cells[cell] == null && spill == null))
                plan.cell(cell & 15, cell >> 4).shore = shore[cell];
            Cell c = plan.cells[cell];
            if (spill != null && (c == null || c.shore != null && c.keepsVegetation())) {
                if (c == null) c = plan.cell(cell & 15, cell >> 4);
                c.spill = spill;
            }
            if (c == null) continue;
            int x = x0 + (cell & 15)*step + (step>>1), z = z0 + (cell >> 4)*step + (step>>1);
            if (groundView != null) groundView.focus(x, z);
            // A low roof can be culled against an uphill grade. The mapped
            // footprint still excludes tree roots, including in a park.
            if (urban && (c.parts != null || c.suspension != null)) c.clearCanopy = true;
            // Test the original footprint before finish can discard a low roof or reclaim water.
            c.footwayOnly = c.footwayOnly && c.road != null && c.parts == null && c.suspension == null
                    && spill == null && (c.fix == null || c.fix.water() == Integer.MIN_VALUE)
                    && (shore == null || shore[cell] == null || shore[cell].keepsVegetation());
            if (c.parts != null && c.parts.size() == 1 && c.parts.getFirst().building().ruins())
                c.ruin = (features.waterfront().flags(x, z) & CityWaterfront.SAND) != 0 ? SANDSTONE : STONE_BRICKS;
            if (porticos != null && c.parts != null) for (var portico : porticos.supports) {
                CityBuilding span = portico.support(cell);
                if (span != null) c.support(span, portico, cell, CityGround.protectedVoxel(features.waterfront(),
                        x - (step>>1), z - (step>>1), step));
            }
            // Finish can suppress a street or discard a frame. Both still own their footprint.
            boolean candidate = platform && spill == null && (shore == null || shore[cell] == null)
                    && c.availableForPodium();
            if (fullNearV5 && c.elevated != null && c.elevated.size() == 2 && !c.forkBlocked)
                c.forkBlocked = c.parts != null || spill != null || shore != null && shore[cell] != null
                        || features.waterfront().has(x, z, CityGround.PROTECTED);
            if (!c.finish(groundView != null ? groundView : terrain, x, z, step, mappedRoofs)) {
                plan.cells[cell] = null;
                continue;
            }
            if (overture && step == 1 && c.road != null && c.parts != null && spill == null)
                c.reserveHeadroom(features.waterfront(), x, z);
            if (c.pyramid != null) plan.clearance = Math.max(plan.clearance, c.clearTop - c.top);
            c.structureLow = c.low;
            if (c.shore != null) {
                c.low = Math.min(c.low, c.shore.low());
                if (c.road == null && c.parts == null && c.bridge == null && c.suspension == null)
                    c.top = c.shore.top();
            }
            // Older styles and soft paths still allow branches from nearby parks.
            if (!c.clearCanopy && terrain.detailedCities() && !c.keepsVegetation() && !c.overWater())
                c.parkEdge = CityShore.nearPark(features.waterfront(),x,z);
            if (candidate && c.parts != null && c.parts.getLast().building().podium != null
                    && (long)c.top + CANOPY_CLEARANCE <= Integer.MAX_VALUE
                    && !features.waterfront().has(x, z, CityGround.PROTECTED)) {
                c.podium = CityPodium.prepare(c.parts, c.ground, c.wet ? c.waterTop : Integer.MIN_VALUE);
                if (c.podium != null && c.podium.floor) {
                    c.low = c.structureLow = Math.min(c.low, c.ground);
                    plan.hasFloor = true;
                }
            }
            if (fullNearV5 && c.road != null)
                c.dryMoves = c.resolveDryMoves(protectedArea ? features.waterfront() : CityWaterfront.EMPTY, x, z, sampler);
            if (fullNearV5 && c.decks != null && c.decks.size() == 2) plan.hasStackedDecks = true;
            plan.include(c);
        }
        return plan.highest == Integer.MIN_VALUE ? EMPTY : plan;
    }

    private void include(Cell c) {
        highest = Math.max(highest, c.top);
        lowest = Math.min(lowest, c.low);
        if (c.fix != null) lowest = Math.min(lowest, c.fix.floor());
    }

    private void separateForks() {
        // Keep the pre-fork maximum for every overflow check, regardless of cell order.
        boolean changed = false;
        for (Cell c : cells) if (c != null && c.separateFork(this)) changed = true;
        if (!changed) return;
        highest = Integer.MIN_VALUE;
        lowest = Integer.MAX_VALUE;
        for (Cell c : cells) if (c != null) include(c);
    }

    // A pull starts at a two-block drop. It can only enter from outside through
    // a movable perimeter cell. A final lift also needs an originally high street.
    // This shortcut is for the centre only. Halo layouts always keep every mover.
    boolean needsTrim() {
        for (int i = 0; i < cells.length; i++) {
            Cell c = cells[i];
            if (c == null) continue;
            if (c.movable()) return true;
            if (c.dryMoves == 0) continue;
            if ((i & 15) == 0 || (i & 15) == 15 || i < 16 || i >= 240) return true;
            if (c.canStart(cells[i-1]) || c.canStart(cells[i+1])
                    || c.canStart(cells[i-16]) || c.canStart(cells[i+16])) return true;
        }
        return false;
    }

    private void trim(CityGradeTrim grid) {
        highest = Integer.MIN_VALUE;
        lowest = Integer.MAX_VALUE;
        for (int i = 0; i < cells.length; i++) {
            Cell c = cells[i];
            if (c == null) continue;
            int y = grid.grade(i);
            if (c.dryMoves != 0 && c.roadY != y) {
                c.trimPaving(y);
                clearance = Math.max(clearance, c.clearTop - c.top);
            } else if (y < c.ground && c.movable()) {
                c.trim(y);
                clearance = Math.max(clearance, c.clearTop - c.top);
            }
            include(c);
        }
    }

    static boolean outside(CitySource.Building feature, int x, int z, int width) {
        double[] ring = feature.rings().getFirst();
        boolean west = true, east = true, north = true, south = true;
        for (int i = 0; i < ring.length; i += 2) {
            west &= ring[i] < x;
            east &= ring[i] >= x + width;
            north &= ring[i + 1] < z;
            south &= ring[i + 1] >= z + width;
            if (!(west || east || north || south)) return false;
        }
        return true;
    }

    private Cell cell(int x, int z) {
        int i = (z << 4) + x;
        if (cells[i] == null) cells[i] = new Cell();
        return cells[i];
    }

    static boolean narrowFootway(Road r) {
        var info = r.info();
        return "path".equals(r.kind()) && r.layer() == 0 && !r.bridge() && !r.oneWay() && !r.dirt()
                && info != null && ("footway".equals(info.subclass()) || "pedestrian".equals(info.subclass()))
                && info.service().isEmpty() && !info.ramp() && !info.expressway() && info.direction() == 0
                && info.lanes() >= 0 && info.lanes() <= 1 && info.speedKph() == 0
                && info.width() >= 0 && info.width() <= 4;
    }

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

    private static final Comparator<Road> ROAD_ORDER = Comparator
            .comparingInt(Road::layer)
            .thenComparingDouble(r -> Math.min(r.x(),r.endX()))
            .thenComparingDouble(r -> forward(r) ? r.z() : r.endZ())
            .thenComparingDouble(r -> Math.max(r.x(),r.endX()))
            .thenComparingDouble(r -> forward(r) ? r.endZ() : r.z())
            .thenComparing(Road::kind).thenComparing(Road::dirt).thenComparing(Road::bridge)
            .thenComparing(Road::oneWay)
            .thenComparingDouble(Road::x).thenComparingDouble(Road::z)
            .thenComparingDouble(Road::before).thenComparingDouble(Road::after);

    static final Comparator<Road> V5_ROAD_ORDER = ROAD_ORDER.thenComparing(Road::info, CityRoads.INFO_ORDER)
            .thenComparing(Road::cuts, Comparator.nullsLast(Comparator.comparingLong(RoadCuts::start)
                    .thenComparingLong(RoadCuts::end)));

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
                          double dx, double dz, int centreX, int centreZ, double run, CityRoads design, double phase, double length, CityRoadProfiles.Profile profile) {
        // Median along the centre line removes isolated bumps without flattening a slope.
        int grade(Terrain terrain) {
            int x = (int)Math.round(5*dx), z = (int)Math.round(5*dz);
            int a = terrain.land(centreX-x, centreZ-z), b = terrain.land(centreX+x, centreZ+z);
            return Math.clamp(terrain.land(centreX, centreZ), Math.min(a,b), Math.max(a,b));
        }
        boolean verge() { return distance > radius; }
        boolean protectsFork() {
            if (verge()) return design != null && design.sidewalk;
            // Only the rounded shoulder of a discarded cap can yield its space.
            return !(profile != null && profile.endcap() && design != null && distance > design.travelRadius);
        }
        boolean inferredMotorway() {
            var info = road.info();
            return rank == 8 && road.bridge() && road.oneWay() && !road.dirt() && !verge()
                    && length >= 8 && profile != null && !profile.endcap() && design != null && design.overture
                    && info != null && (info.direction() == 1 || info.direction() == -1)
                    && info.lanes() <= 0 && info.width() == 0;
        }
        int headroom() {
            if (road.layer() != 0 || road.bridge() || road.dirt()) return 0;
            if (verge()) return design != null && design.sidewalk ? 2 : 0;
            if (rank >= 2) return 4;
            return narrowFootway(road) ? 2 : 0;
        }
        boolean post() { return road.bridge() && verge() && distance >= radius + .4
                && (profile == null || !profile.endcap() && design.lateralRail(distance,side)); }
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
        private static final Comparator<CityBuilding.Slice> PART_ORDER =
                Comparator.comparingInt(CityBuilding.Slice::bottom).reversed()
                .thenComparing(Comparator.comparingInt(CityBuilding.Slice::roof).reversed())
                // A fitted eave can coincide exactly with the top course of its gallery.
                .thenComparingInt(s -> s.building().galleryPitch() ? 0 : 1)
                .thenComparingLong(s -> s.building().id);

        private List<CityBuilding.Slice> parts;
        private CityBuilding.Slice pyramid;
        private CityPodium podium;
        private Block ruin;
        private int clearTop = Integer.MIN_VALUE;
        private int roadCeiling = Integer.MIN_VALUE;
        private int pierTop = Integer.MIN_VALUE;
        private Street road, bridge;
        private List<Street> elevated;
        private List<Deck> decks;
        private record Deck(Street street, int y, int bed, boolean rail) {}
        private CityBridges.Slice suspension;
        private CityShore.Column shore;
        private CityGround.Fix fix;
        private CityGround.Spill spill;
        private int ground, waterTop, roadY, roadBed, deck, bed, low, structureLow, top;
        private boolean junction, crossing, lamp, intersection, wet, parkEdge, clearCanopy;
        private boolean hasFrame, dryClosed, forkBlocked;
        private int vacatedBed = Integer.MIN_VALUE;
        private byte dryMoves, curb, halfStep;
        private boolean footwayOnly = true;
        private int nodeX, nodeZ;
        int top() { return top; }

        /** Keep existing leaves above this height. Roots and replacement bounds stay unchanged. */
        int crownClearanceY() {
            if (!footwayOnly || road == null || wet || bridge != null || elevated != null || decks != null
                    || pierTop != Integer.MIN_VALUE || lamp || ruin != null) return Integer.MAX_VALUE;
            int crown = Math.max(top, Math.max(ground, roadY));
            if (dryClosed) crown = Math.max(crown, clearTop - CANOPY_CLEARANCE);
            return (int)Math.min(Integer.MAX_VALUE, (long)crown + 4);
        }

        boolean keepsVegetation() {
            if (clearCanopy) return false;
            if (spill != null || fix != null && fix.natural() && bare()) return true;
            return shore != null && shore.keepsVegetation() && road == null && bridge == null
                    && parts == null && suspension == null;
        }
        private boolean bare() {
            return shore == null && road == null && parts == null && bridge == null && suspension == null;
        }
        int mappedWater() { return shore == null ? Integer.MIN_VALUE : shore.waterLevel(); }
        boolean overWater() { return shore != null ? shore.overWater() : wet && (bridge != null || suspension != null || hasFrame); }
        boolean open() {
            return !dryClosed && (shore == null || road != null || parts != null || shore.open())
                    && suspension == null && !lamp && parts == null && bridge == null && (road == null || ground == roadY);
        }

        private void add(CityBuilding.Slice slice) {
            if (parts == null) parts = new ArrayList<>(1);
            parts.add(slice);
        }

        private void capture(Street street, Map<Node, Arms> nodes) {
            capture(street, nodes, false);
        }

        private void capture(Street street, Map<Node, Arms> nodes, boolean protectTravel) {
            if (elevated == null) elevated = new ArrayList<>(2);
            for (int i = 0; i < elevated.size(); i++) {
                Street previous = elevated.get(i);
                if (previous.road.layer() != street.road.layer()) continue;
                Street winner = better(previous, street, nodes);
                elevated.set(i, winner);
                // The top layer uses this same comparison. A higher layer always stays above it.
                if (bridge == previous) bridge = winner;
                if (protectTravel) {
                    Street loser = winner == previous ? street : previous;
                    forkBlocked |= loser.protectsFork();
                }
                return;
            }
            elevated.add(street);
            bridge = better(bridge, street, nodes);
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
                if (onSegments && Math.abs(ix-a.centreX) <= 16 && Math.abs(iz-a.centreZ) <= 16) {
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
            if (a.verge() != b.verge()) return a.verge() ? b : a;
            if (a.rank != b.rank) return a.rank > b.rank ? a : b;
            return a.distance <= b.distance ? a : b;
        }

        private void support(CityBuilding span, CityColonnade portico, int cell, boolean protectedWater) {
            // Require a real overhead slice on this lattice. Other structures (including
            // doors) keep their space. A co-located mapped plinth is part of the pier.
            if (parts.stream().noneMatch(p -> p.building() == span)) return;
            int underside = span.bottom;
            for (var p : parts) {
                if (p.building() == span || portico.ownsPlinth(p.building(), cell)) continue;
                // Raised ornament can overlap the arcade roof on uneven ground.
                // Stop at its underside, leaving every mapped upper slice intact.
                if (!portico.arcade() || p.bottom() == p.building().ground || p.roof() < span.bottom) return;
                underside = Math.min(underside, p.bottom());
            }
            parts.removeIf(p -> p.building().tinyPlinth());
            if (!protectedWater && road == null && bridge == null && suspension == null
                    && (shore == null || !shore.overWater())) pierTop = underside;
        }

        private boolean availableForPodium() {
            if (parts == null || road != null || bridge != null || elevated != null || decks != null
                    || suspension != null || shore != null || spill != null || pierTop != Integer.MIN_VALUE
                    || ruin != null || lamp || pyramid != null) return false;
            for (var part : parts) {
                var b = part.building();
                if (b.frame != null || b.ruins() || b.pyramid != null) return false;
            }
            return true;
        }

        void summarizeFloor(CityPodiumGrade.Sites sites, int i) {
            if (podium != null && podium.floor) sites.add(i, podium.source, podium.target, podium.shaft);
        }

        private boolean finish(Terrain t, int x, int z, int step, Map<CityBuilding.RoofBand, Cell> mappedRoofs) {
            // A footpath reaching the promenade must not punch through the face of the seawall.
            if (shore != null && shore.quayEdge() && road != null && (road.rank <= 2 || road.verge())) road = null;
            if (shore != null && road == null && parts == null && bridge == null && suspension == null) {
                // A mapped lawn, lot or quay already rebuilt this column from the far level's ground.
                fix = null;
                ground = top = shore.top();
                low = shore.low();
                return true;
            }
            if (spill != null) {
                low = ground = top = spill.land();
                return true;
            }
            ground = t.land(x, z);
            int water = waterTop = t.water(x, z);
            // Even if the urban grade later reclaims this cell, require dry ground for a shaft.
            if (pierTop != Integer.MIN_VALUE && water > ground) pierTop = Integer.MIN_VALUE;
            if (fix != null) {
                // Rebuilt urban ground. The fill below comes from the fix itself, so a
                // street profile or deck can never leave the old bed or water exposed.
                // On a dry repair keep just the original local line, excluding runoff in Fix.water.
                if (water <= ground || step != 1 || !t.overtureCities()) waterTop = Integer.MIN_VALUE;
                ground = fix.grade();
                water = Integer.MIN_VALUE;
            }
            wet = water > ground;
            if (pierTop != Integer.MIN_VALUE && (pierTop <= ground || (long)pierTop - ground > 56))
                pierTop = Integer.MIN_VALUE;
            if (ruin != null) {
                // Seat each short wall on the local grade without levelling a slope or damming water.
                if (!wet && road == null && bridge == null && suspension == null) {
                    var wall = parts.getFirst();
                    low = ground + 1;
                    top = ground + (wall.roof() - wall.bottom());
                    return true;
                }
                parts = null;
                ruin = null;
            }
            if (parts != null) for (CityBuilding.Slice p : parts) if (p.building().pyramid != null) {
                // The perimeter supplies the monument's datum; an elevated centre DEM is
                // existing stone, not a new foundation. The mass owns its entire footprint.
                pyramid=p;
                parts=List.of(p);
                road=null; bridge=null; elevated=null; decks=null; suspension=null; shore=null;
                wet=false;
                low=Math.min(ground,p.bottom());
                top=p.roof();
                clearTop=Math.max(ground+32,p.building().top+2);
                if (clearCanopy) clearTop = Math.max(clearTop, top + CANOPY_CLEARANCE);
                return true;
            }
            // The span takes the place of the generic elevated deck. An independent
            // street or a low building beneath an approach still needs its own grade.
            if (suspension != null) { bridge = null; elevated = null; }
            if (parts != null) {
                // No solid plinth across a mapped river or bay. Small shoreline discrepancies
                // are left to the foundation, as are steep-sided lots on sloping streets.
                if (wet) {
                    boolean deep = water - ground > 2;
                    parts.removeIf(p -> p.building().frame == null ? deep : p.roof() <= waterTop);
                }
                if (!parts.isEmpty()) {
                    // A taller inferred slice would stamp air through the pitch and a flat roof above it.
                    // Tag bands with this cell so the same outline still fills its own extensions.
                    if (mappedRoofs != null && parts.size() > 1) for (var part : parts) {
                        var b = part.building();
                        if (b.cap != null && b.roofBand != null) mappedRoofs.put(b.roofBand, this);
                    }
                    parts.removeIf(p -> p.roof() <= ground - 1 ||
                            suspension != null && p.roof() >= suspension.deck - 2 ||
                            mappedRoofs != null && p.building().cap == null &&
                                    mappedRoofs.get(p.building().roofBand) == this);
                }
                if (parts.isEmpty()) parts = null;
            }
            if (parts != null) {
                parts.sort(PART_ORDER);
                for (var p : parts) if (p.building().frame != null) hasFrame = true;
                if (hasFrame) {
                    // A street survives only if every grounded owner leaves it open.
                    for (var p : parts) if (p.bottom() == p.building().ground && !p.portal()) road = null;
                } else if (parts.getLast().building().ground == parts.getLast().bottom()) road = null;
            }
            if (wet && road != null) {
                if (road.design != null) crossing = false;
                // A short ditch under an otherwise continuous road can have a culvert.
                // Never extend an untagged causeway across open water.
                int dx = (int)Math.round(road.dx*4), dz = (int)Math.round(road.dz*4);
                if (water-ground > 3 || t.land(x-dx,z-dz) < water || t.land(x+dx,z+dz) < water) road = null;
            }
            if (road == null && parts == null && bridge == null && suspension == null) {
                if (shore == null && fix != null) {
                    low = fix.floor();
                    top = ground;
                    return true;
                }
                if (shore == null) {
                    if (!clearCanopy || wet) return false;
                    low = top = ground;
                    return true;
                }
                low = shore.low();
                top = shore.top();
                return true;
            }
            low = Integer.MAX_VALUE;
            top = ground;
            if (road != null) {
                int centre = intersection ? t.land(nodeX, nodeZ) : road.grade(t);
                roadY = t.urbanCities() && road.profile != null
                        ? (wet ? Math.max(water+1,road.profile.y()) : road.profile.y())
                        : wet ? water + 1 : Math.clamp(centre, ground-2, ground+2);
                // Reclaimed urban ground is supplied locally by finish(), not Terrain.land().
                if (t.urbanCities() && !wet && t.water(x,z)>t.land(x,z)) roadY=Math.max(roadY,ground);
                low = roadBed = wet ? roadY : Math.min(roadY - 1, ground);
                lamp = step == 1 && road.light() && !junction && bridge == null && parts == null
                        && (suspension == null || suspension.low > roadY+5);
                top = roadY + (lamp ? 5 : 0);
            }
            if (t.urbanCities() && elevated != null) {
                decks = new ArrayList<>(elevated.size());
                elevated.sort(Comparator.comparingInt(s -> s.road.layer()));
                for (Street street : elevated) {
                    int y = street.profile.y();
                    // A connected ramp is one surface at a layer change. Its rounded cap or
                    // shoulder must not become a second, raised deck across the travelling lane.
                    if (road != null && obscuresTravel(street, road, roadY)) continue;
                    if (elevated.stream().anyMatch(other -> other != street
                            && obscuresTravel(street, other, other.profile.y()))) continue;
                    // Supports are lateral and may never occupy any lower travelling surface.
                    boolean pier = street.design.lateralPier(street.side,street.phase)
                            && !street.profile.endcap()
                            && y-ground<=48 && (road==null || road.verge())
                            && decks.stream().noneMatch(d -> !d.street.verge());
                    int bottom=pier?ground:y-1;
                    // Five levels separate two one-block surfaces and four open travel blocks.
                    // Omit the upper underside wherever a thicker deck would consume that space.
                    if (road != null && !road.verge() && roadY < y) bottom=Math.max(bottom,roadY+5);
                    for (Street lower : elevated) if (!lower.verge() && lower.profile.y()<y)
                        bottom=Math.max(bottom,lower.profile.y()+5);
                    bottom=Math.min(bottom,y);
                    boolean rail=street.post() && (road==null || road.verge() || Math.abs(roadY-y)>2);
                    decks.add(new Deck(street,y,bottom,rail));
                    low=Math.min(low,bottom);top=Math.max(top,y+(rail?1:0));
                    if (street==bridge) {deck=y;bed=bottom;}
                }
            } else if (bridge != null) {
                int centre = Math.max(t.land(bridge.centreX, bridge.centreZ), t.water(bridge.centreX, bridge.centreZ));
                int lift = Math.max(1, bridge.road.layer()) * 5;
                int ramp = Math.min(lift, 1 + (int)(bridge.run/3));
                deck = Math.max(Math.max(ground, water) + 1, centre + ramp);
                bed = bridge.pier() && road == null && deck-ground <= 48 ? ground : deck-1;
                low = Math.min(low, bed);
                top = Math.max(top, deck + (bridge.post() ? 1 : 0));
            }
            if (pierTop != Integer.MIN_VALUE) low = Math.min(low, ground + 1);
            if (parts != null) for (var p : parts) {
                int base = p.bottom();
                if (wet && p.building().frame != null) low = Math.min(low, waterTop+1);
                else low = Math.min(low, base == p.building().ground ? Math.min(base, ground) : base);
                top = Math.max(top, p.roof());
            }
            if (suspension != null) {
                low = Math.min(low, suspension.low);
                top = Math.max(top, suspension.top);
            }
            return true;
        }

        private boolean separateFork(CityPlan plan) {
            if (decks == null || decks.size() != 2 || elevated == null || elevated.size() != 2
                    || forkBlocked || !clearCanopy || parts != null || podium != null || hasFrame
                    || pyramid != null || ruin != null || lamp || suspension != null || pierTop != Integer.MIN_VALUE
                    || wet || shore != null || fix != null || spill != null || dryMoves != 0) return false;
            Deck a = decks.getFirst(), b = decks.getLast();
            Street lower = a.street, upper = b.street;
            if (lower != elevated.getFirst() || upper != elevated.getLast() || bridge != upper
                    || !lower.inferredMotorway() || !upper.inferredMotorway()
                    || lower.road.layer() <= 0 || upper.road.layer() <= lower.road.layer()
                    || lower.profile.y() != a.y || upper.profile.y() != b.y
                    || a.rail || b.rail || a.bed != (long)a.y - 1 || b.bed != b.y
                    || top != b.y || deck != b.y || bed != b.bed) return false;
            long gap = (long)b.y - a.y, height = (long)a.y - ground;
            if (gap < 1 || gap > 4 || height < 6 || road != null && (long)a.y - roadY < 6) return false;
            // A lateral support can coincide with a clipped bed. Never edit a support column.
            if (height <= 48 && (road == null || road.verge()) && lower.design.lateralPier(lower.side, lower.phase))
                return false;

            var first = lower.road.info();
            var second = upper.road.info();
            int flow = first.direction() * second.direction();
            double alignment = flow * (lower.dx * upper.dx + lower.dz * upper.dz);
            boolean between = flow * lower.side * upper.side < 0;
            if (first.ramp() == second.ramp() || !(alignment > .97) || !between) return false;
            double da = lower.distance - lower.design.travelRadius;
            double db = upper.distance - upper.design.travelRadius;
            if (!(Math.max(da, db) > 0)) return false;
            boolean keepUpper = da > db || da == db && first.ramp();
            Street loser = keepUpper ? lower : upper;
            if (!(Math.abs(loser.side) > loser.design.travelRadius) || loser.paving(junction, 1) != GRAY_CONCRETE)
                return false;

            long through = (long)b.y + CANOPY_CLEARANCE;
            int winnerY = keepUpper ? b.y : a.y;
            long clearance = Math.max(plan.clearance, through - winnerY);
            if (through > Integer.MAX_VALUE || (long)plan.highest + clearance > Integer.MAX_VALUE) return false;

            // Close the lateral opening above the old lower lane, but never extend below its bed.
            Deck winner = a;
            if (keepUpper) {
                vacatedBed = a.bed;
                winner = new Deck(upper, b.y, (int)Math.min((long)b.y - 1, (long)a.y + 1), false);
            } else clearTop = Math.max(clearTop, (int)through);
            decks = List.of(winner);
            bridge = winner.street;
            top = deck = winner.y;
            bed = winner.bed;
            plan.clearance = (int)clearance;
            return true;
        }

        // Use the retained street and its finished grade, including dry ground repairs.
        private void reserveHeadroom(CityWaterfront map, int x, int z) {
            if (wet || shore != null || bridge != null || decks != null || suspension != null
                    || pierTop != Integer.MIN_VALUE || lamp) return;
            int gap = road.headroom();
            if (gap == 0) return;
            int ceiling = roadY + gap + 1;
            // PART_ORDER puts the lowest floor last. Never cut a conflicting owner or its roof.
            if (parts.getLast().bottom() >= ceiling || map.has(x, z, CityGround.PROTECTED)) return;
            for (var p : parts) {
                if (!p.building().ordinaryRaisedFloor() || p.bottom() <= roadY || p.roof() <= ceiling) return;
            }
            roadCeiling = ceiling;
        }

        private static boolean obscuresTravel(Street candidate, Street lane, int laneY) {
            if (lane.verge() || lane.profile.endcap()
                    || Math.abs(candidate.profile.y()-laneY)>4) return false;
            if (candidate.verge() || candidate.profile.endcap()) return true;
            if (!rampJoin(candidate,lane)) return false;
            // Prefer the nearest real carriageway, with a stable tie across feature order.
            return candidate.distance>lane.distance || candidate.distance==lane.distance
                    && (candidate.design.overture ? V5_ROAD_ORDER : ROAD_ORDER).compare(candidate.road,lane.road)>0;
        }

        private static boolean rampJoin(Street a, Street b) {
            if (Math.abs(a.dx*b.dx+a.dz*b.dz)<.7 && !a.design.ramp && !b.design.ramp) return false;
            Road r=a.road,s=b.road;
            if (a.design.overture) return CityRoads.joinedEndpoints(r,s);
            return Math.hypot(r.x()-s.x(),r.z()-s.z())<=.8
                    || Math.hypot(r.x()-s.endX(),r.z()-s.endZ())<=.8
                    || Math.hypot(r.endX()-s.x(),r.endZ()-s.z())<=.8
                    || Math.hypot(r.endX()-s.endX(),r.endZ()-s.endZ())<=.8;
        }

        private boolean travelClearance(int y) {
            if (road != null && !road.verge() && y>roadY && y<=roadY+4) return true;
            for (Deck d : decks) if (!d.street.verge() && y>d.y && y<=d.y+4) return true;
            return false;
        }

        private boolean frameVisible(CityBuilding.Slice part, int y, int voxel) {
            int row = Math.floorDiv(y, voxel);
            int bottom = Math.min(part.bottom(), ground);
            int water = wet ? Math.max(waterTop, mappedWater()) : mappedWater();
            if (row < Math.floorDiv(bottom, voxel) || row > Math.floorDiv(part.roof(), voxel)
                    || row <= Math.floorDiv(water, voxel)) return false;
            if (road != null && y >= roadBed && y <= roadY+4) return false;
            return !deckBand(Math.min(y, part.roof()));
        }

        // Defer only the frame between stacked carriageways, including high decks in
        // the bracing. A verge by itself owns its rail and support, not a travel lane.
        private boolean deckBand(int y) {
            if (decks == null) return false;
            int from = Integer.MAX_VALUE, to = Integer.MIN_VALUE;
            for (Deck d : decks) if (!d.street.verge()) {
                from = Math.min(from, d.bed);
                to = Math.max(to, d.y + 6);
            }
            return y >= from && y <= to;
        }

        private byte streetRole() {
            if (road == null) return 0;
            return road.rank == 1 ? PATH : road.verge() ? VERGE : DRIVER;
        }

        private boolean canStart(Cell other) {
            if (other == null || other.road == null) return false;
            long delta = (long) other.roadY - roadY;
            if ((dryMoves & LIFT) != 0 && delta >= 2) return true;
            return (dryMoves & LOWER) != 0 && delta <= -2
                    && (streetRole() != DRIVER || other.streetRole() == DRIVER);
        }

        // A parallel road can win the grade tie. Resolve the exact source once, even
        // when the winner has no dry move or the evidence rules that move out.
        private byte resolveDryMoves(CityWaterfront map, int x, int z, CityRoadProfiles.Sampler sampler) {
            byte moves = dryEligibility(map, x, z);
            boolean candidate = road.design != null && road.design.overture && road.profile != null
                    && !road.profile.approach() && !road.profile.endcap() && !road.design.ramp
                    && road.road.layer() == 0 && !road.road.bridge() && !road.road.dirt() && streetRole() != PATH
                    && bridge == null && elevated == null && decks == null && suspension == null
                    && pierTop == Integer.MIN_VALUE && parts == null && !hasFrame && pyramid == null
                    && ruin == null && podium == null && !lamp && shore == null && spill == null
                    && !wet && !junction && !crossing
                    && (moves != 0 || map.isEmpty() || !map.has(x, z, CityGround.PROTECTED));
            if (moves == 0 && !candidate) return 0;
            boolean needLower = (moves & LOWER) != 0 && (long)roadY - ground < 4;
            var profile = road.profile;
            if (sampler != null) {
                profile = sampler.evidence(road.road, x + .5, z + .5, profile, needLower, (moves & LIFT) != 0);
                if (profile.approach()) return 0;
            }
            if (needLower && !profile.lower()) moves &= ~LOWER;
            if (!profile.higher()) moves &= ~LIFT;
            if (candidate && moves == 0) classifyCurb();
            return moves;
        }

        private void classifyCurb() {
            int f = trimFloor(roadY);
            curb = CityCurb.SAFE;
            if (f == roadY) curb |= CityCurb.FIXED;
            if (streetRole() == VERGE && road.design.sidewalk) curb |= CityCurb.SIDE;
            if (!CityCurb.writable(f, roadY, fix) || fix != null && f <= waterTop) return;
            if (streetRole() == VERGE) {
                if (!road.design.sidewalk || f == roadY && road.profile.y() != roadY) return;
                Block block = road.paving(false, 1);
                if (block != POLISHED_ANDESITE && block != SMOOTH_STONE) return;
            }
            curb |= CityCurb.ELIGIBLE;
        }

        boolean fixedAt(long y, boolean lower) {
            return (curb & CityCurb.FIXED) != 0 && roadY == y && (lower || streetRole() != DRIVER);
        }

        private byte dryEligibility(CityWaterfront map, int x, int z) {
            if (road.profile == null || road.profile.approach() || road.design.ramp
                    || road.road.layer() != 0 || road.road.bridge() || road.road.dirt()
                    || wet || fix != null || shore != null || spill != null || pierTop != Integer.MIN_VALUE
                    || suspension != null || ruin != null || pyramid != null || parts != null
                    || bridge != null && decks == null) return 0;
            long fill = (long)roadY - ground;
            boolean lower = fill > 0;
            boolean lift = fill <= 1 && (fill != 0 || decks != null && !decks.isEmpty())
                    && !lamp && narrowFootway(road.road) && !open();
            if ((!lower && !lift) || map.has(x, z, CityGround.PROTECTED)) return 0;
            if (decks != null) for (Deck d : decks) {
                if (d.bed < (long)roadY + 4) return 0;
                if (d.bed < (long)roadY + 6) lift = false;
            }
            // Keep finish's suppression decision. Only a distant cap or shoulder
            // over a driving lane is safe to leave suppressed while cutting.
            if (elevated != null) for (Street s : elevated) if (!retained(s)) {
                if (streetRole() != DRIVER || (!s.verge() && !s.profile.endcap())
                        || Math.abs((long)s.profile.y() - roadY) < 2) return 0;
                lift = false;
            }
            return (byte)((lower ? LOWER : 0) | (lift ? LIFT : 0));
        }

        private boolean retained(Street street) {
            if (decks != null) for (Deck d : decks) if (d.street == street) return true;
            return false;
        }

        void summarizeStreet(CityGradeTrim.Input input, int i) {
            input.curb[i] = curb;
            if (wet || lamp || elevated != null || suspension != null || bridge != null)
                input.curb[i] |= CityCurb.BLOCK_DIAGONAL;
            if (road == null && input.kind[i] == DRY && input.floor[i] < input.height[i]
                    && !fix.natural() && !lamp && dryMoves == 0) input.curb[i] |= CityCurb.BARE;
            input.role[i] = streetRole();
            input.moves[i] = dryMoves;
            if ((dryMoves & LOWER) != 0)
                input.floor[i] = (int)Math.max(ground, (long)roadY - (input.role[i] == DRIVER ? 1 : 4));
            if (decks != null) for (Deck d : decks) input.addDeck(i, d.y);
            if (suspension != null && suspension.deck != Integer.MAX_VALUE) input.addDeck(i, suspension.deck);
        }

        private void trimPaving(int y) {
            int oldTop = top;
            dryClosed = true; // A cut down to ground must not open a new landing.
            roadY = y;
            low = structureLow = roadBed = Math.clamp((long)y - 1, Integer.MIN_VALUE, ground);
            top = lamp ? y + 5 : y;
            // All retained beds are strictly above both versions of the pavement.
            if (decks != null) for (Deck d : decks) top = Math.max(top, d.y + (d.rail ? 1 : 0));
            clearTop = (int)Math.min(Integer.MAX_VALUE, (long)Math.max(oldTop, top) + CANOPY_CLEARANCE);
        }

        private boolean movable() {
            if (fix == null || waterTop == Integer.MIN_VALUE || ground <= waterTop || wet
                    || shore != null || spill != null || pierTop != Integer.MIN_VALUE || bridge != null
                    || elevated != null || decks != null || suspension != null || parts != null
                    || pyramid != null || ruin != null) return false;
            return road == null || road.profile != null && road.road.layer() == 0 && !road.road.bridge()
                    && !road.road.dirt() && roadY == ground && road.profile.y() < ground;
        }

        int trimFloor(int height) {
            if (!movable()) return height;
            return road == null ? waterTop : Math.max(waterTop, road.profile.y());
        }

        int boundaryHeight(int water) {
            if (road != null) return roadY;
            if (ruin != null) return ground;
            if (parts != null) for (int i = parts.size() - 1; i >= 0; i--) {
                var part = parts.get(i);
                if (part.bottom() == part.building().ground && !part.portal()) return part.bottom();
            }
            if (shore != null) return shore.grade(fix == null ? water : waterTop);
            return Math.max(ground, water);
        }

        int retainedWater(Terrain terrain, int x, int z) {
            int water = mappedWater();
            if (fix != null) return water;
            // A monument can suppress the wet flag without reclaiming the raw source.
            if (wet || pyramid != null && waterTop > ground) return Math.max(water, waterTop);
            // Shore-only owners can discard a survey fix and return before the raw focus probe.
            if (shore != null) {
                int raw = terrain.water(x, z);
                if (raw > terrain.land(x, z)) return Math.max(water, raw);
            }
            return water;
        }

        byte gradeKind() {
            if (road != null) return CityGradeTrim.STREET;
            return bare() && !wet && spill == null && pierTop == Integer.MIN_VALUE
                    ? CityGradeTrim.DRY : CityGradeTrim.BOUNDARY;
        }

        private void trim(int y) {
            clearTop = fix.water() + 1;
            if (clearCanopy) clearTop = Math.max(clearTop, top + CANOPY_CLEARANCE);
            fix = new CityGround.Fix(y, fix.floor(), fix.water(), fix.natural(), fix.cover());
            ground = top = y;
            if (road != null) {
                roadY = y;
                low = structureLow = roadBed = y - 1;
                if (lamp) top += 5;
            }
        }

        boolean replaced(int y) {
            if (pyramid != null) return y >= low && y <= clearTop;
            return y >= low && y <= Math.max(clearTop, clearCanopy ? top + CANOPY_CLEARANCE
                    : Math.max(ground + 32, top + (decks == null ? 2 : 4)));
        }

        /** A null state leaves the original terrain or the water under a bridge in place. */
        BlockState state(int y, int voxel) {
            if (spill != null) {
                if (y > spill.land() && y <= spill.top()) return AIR.defaultBlockState();
                return shore == null ? null : shore.state(y, voxel);
            }
            if (ruin != null) {
                if (y <= ground) return fix == null ? null : fix.bare(y, voxel);
                return y <= top ? ruin.defaultBlockState() : replaced(y) ? AIR.defaultBlockState() : null;
            }
            if (pyramid != null) {
                if (!replaced(y)) return null;
                return y > top ? AIR.defaultBlockState() : pyramid.state(y,voxel);
            }
            if (clearCanopy && y > top && y <= Math.max(clearTop, top + CANOPY_CLEARANCE)
                    && (voxel == 1 || Math.floorDiv(y, voxel) > Math.floorDiv(top, voxel))) return AIR.defaultBlockState();
            if (clearCanopy && bare() && fix == null)
                return voxel > 1 && y == top ? ANDESITE.defaultBlockState() : null;
            if (fix == null) return planned(y, voxel);
            return bare() ? fix.bare(y, voxel) : fix.under(y, planned(y, voxel));
        }

        private BlockState planned(int y, int voxel) {
            // A coarse voxel's centre may lie outside the exact deck's replacement bounds.
            // Keep its surface even when the near deck is only one block thick.
            if (decks != null && voxel > 1) for (Deck d : decks)
                if (Math.floorDiv(y,voxel)==Math.floorDiv(d.y,voxel))
                    return d.street.paving(junction,voxel).defaultBlockState();
            if (parkEdge && y > Math.max(top,ground)+4) return null;
            if (shore != null && road == null && parts == null && bridge == null && suspension == null)
                return shore.state(y, voxel);
            // The frame's base can be in the upper half of the first voxel, above its centre.
            boolean frameBase = hasFrame && voxel > 1 && y < structureLow
                    && Math.floorDiv(y, voxel) == Math.floorDiv(structureLow, voxel);
            if (shore != null && y < structureLow && !frameBase) return shoreState(y, voxel);
            if (!replaced(y) && !frameBase) {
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
            if (decks != null) {
                for (Deck d : decks) {
                    boolean surface=voxel==1 ? y==d.y : Math.floorDiv(y,voxel)==Math.floorDiv(d.y,voxel);
                    if (surface) return d.street.paving(junction,voxel).defaultBlockState();
                }
                // Without a ground street, the terrain fallback would expose the old shoulder.
                if (voxel == 1 && vacatedBed != Integer.MIN_VALUE && y >= vacatedBed && y < bed)
                    return AIR.defaultBlockState();
                // Travel space wins over rails, piers, lamps and mapped building slices.
                if (travelClearance(y)) return AIR.defaultBlockState();
                for (Deck d : decks) {
                    if (d.rail && voxel==1 && y==d.y+1) return STONE_BRICK_WALL.defaultBlockState();
                    if (y>=d.bed && y<d.y) return STONE_BRICKS.defaultBlockState();
                }
            } else if (bridge != null) {
                if (bridge.post() && y == deck+1) return STONE_BRICK_WALL.defaultBlockState();
                if (y == deck) return bridge.paving(junction, voxel).defaultBlockState();
                if (y == deck-1 || bridge.pier() && y >= bed && y < deck) return STONE_BRICKS.defaultBlockState();
            }
            if (y > ground && y < pierTop)
                return (voxel == 1 && (y <= ground + 2 || y == pierTop - 1)
                        ? CUT_SANDSTONE : SMOOTH_QUARTZ).defaultBlockState();
            if (podium != null && podium.floor && y <= podium.bottom) {
                if (voxel == 1) return podium.state(y);
                if (y < podium.bottom) return null; // Keep the old replacement bound for coarse samples.
            }
            if (parts != null) {
                if (voxel == 1 && y > roadY && y < roadCeiling) return AIR.defaultBlockState();
                for (var p : parts) {
                    if (p.building().frame != null) {
                        // Only a frame's air is transparent. Ordinary doorways still own their air.
                        if (!frameVisible(p, y, voxel)) continue;
                        BlockState member = p.state(y, voxel);
                        if (!member.isAir()) return member;
                        continue;
                    }
                    // The normal winner at the underside supplies its own floor, even at a setback.
                    if (y >= p.bottom() && y <= p.roof())
                        return p.state(voxel == 1 && y == roadCeiling ? p.bottom() : y, voxel);
                    if (p.bottom() == p.building().ground && y < p.bottom() && y >= ground)
                        return p.state(y, voxel);
                }
                if (voxel == 1 && podium != null && y == podium.seat) return POLISHED_DEEPSLATE.defaultBlockState();
            }
            if (road != null) {
                if (lamp && voxel == 1 && y > roadY && y <= roadY + 5)
                    return switch (y-roadY) {
                        case 1, 5 -> POLISHED_DEEPSLATE.defaultBlockState();
                        case 4 -> OCHRE_FROGLIGHT.defaultBlockState();
                        default -> IRON_BARS.defaultBlockState();
                    };
                if (hasFrame && voxel > 1 && Math.floorDiv(roadY, voxel) == Math.floorDiv(y, voxel))
                    return road.paving(junction || wet && road.design != null, voxel).defaultBlockState();
                if (y == roadY && voxel == 1 && halfStep != 0)
                    return CityCurb.state(road.paving(false, 1), halfStep);
                if (y == roadY) return crossing && !junction && voxel == 1 ? WHITE_CONCRETE.defaultBlockState()
                        : road.paving(junction || wet && road.design != null, voxel).defaultBlockState();
                if (y < roadY && y >= (shore == null && !hasFrame ? low : roadBed)) return STONE.defaultBlockState();
            }
            if (hasFrame) {
                if (road != null && y > roadY) return AIR.defaultBlockState();
                BlockState surface = shoreState(y, voxel);
                if (surface != null) return surface;
                // Null lets the terrain (or a corrected grade) show through the opening.
                int floor = wet ? waterTop : ground;
                return Math.floorDiv(y, voxel) <= Math.floorDiv(floor, voxel) ? null : AIR.defaultBlockState();
            }
            if (road == null && ((bridge != null && y < (decks==null?deck:decks.getFirst().y)) || (y <= ground && parts == null)))
                return shoreState(y, voxel);
            if (shore != null && road != null && parts == null && y < roadBed) return shoreState(y, voxel);
            return AIR.defaultBlockState();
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

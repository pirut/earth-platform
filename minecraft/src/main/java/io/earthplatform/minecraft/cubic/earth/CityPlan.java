package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.function.Predicate;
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
    /** What the buildings of a place are like. */
    record Looks(CityRoofKit roofs, CityFront.Kit fronts) {}

    interface Terrain {
        int land(int x, int z);
        int water(int x, int z);
        double latitude(int x, int z);
        default int realm(int x, int z) { return Ecoregions.NO_REALM; }
        default int typicalHeight(int x, int z) { return 0; }
        /** What roofs are like at a place, or null for those of the styles before streets-v4. */
        @Nullable default CityRoofKit roofs(int x, int z) { return null; }
        /** What walls and windows are like there, given what {@link #roofs} said. */
        default CityFront.Kit fronts(int x, int z, CityRoofKit roofs) { return CityFront.kit(null, 90, roofs); }
        /** Both, for one look at where the place is. Null where there are no {@link #roofs}. */
        @Nullable default Looks looks(int x, int z) {
            CityRoofKit roofs = roofs(x, z);
            return roofs == null ? null : new Looks(roofs, fronts(x, z, roofs));
        }
        double scale(int x, int z);
        default CityBridges bridges() { return null; }
        /** Landmarks in one column of cells, or null if none is near it, or this world has none. */
        @Nullable default Landmarks.Stamp landmarks(int x0, int z0, int step) { return null; }
        default boolean detailedCities() { return false; }
        default boolean horizonCities() { return false; }
        default boolean streetCities() { return false; }
        /** Mapped buildings and roads about a building being furnished. Never asked for in styles before streets-v4. */
        @Nullable default CitySource.Features nearby(int x0, int z0, int width) { return null; }
        /** The buildings of {@link #nearby} alone, for less work. */
        @Nullable default List<CitySource.Building> nearbyBuildings(int x0, int z0, int width) {
            CitySource.Features around = nearby(x0, z0, width);
            return around == null ? null : around.buildings();
        }
        /** Who plans a building's rooms if this thread must never wait, as the server thread; null to plan them here. */
        @Nullable default Executor roomWorkers() { return null; }
        /** Where room plans are kept within a limit; null to keep each as long as its building. */
        @Nullable default RoomPlans roomPlans() { return null; }
        /**
         * Twice the height of the block people stand on once roads and shore are laid, and one more for a slab on it, or
         * {@link #NO_FOOTING} in water, under a bridge or at a lamp post. Buildings are left out. The same whichever cube
         * asks. Only for streets-v4.
         */
        default int footing(int x, int z) {
            int land = land(x, z);
            return water(x, z) > land ? NO_FOOTING : 2 * land;
        }
        /** Whether cars drive over a block. */
        default boolean carriageway(int x, int z) { return false; }
        /** The top of the water in a column once the shore is laid, in a mapped pool too. Far below the ground if it is dry. */
        default int standingWater(int x, int z) { return water(x, z); }
        /** The parts a surveyed tower is split into, or none. */
        default List<CitySource.Building> parts(CitySource.Building mapped) { return List.of(); }
        /** The building of a mapped footprint, as it stands in the world. */
        default CityBuilding building(CitySource.Building feature, long seed) { return new CityBuilding(feature, seed, this); }
        /** Whether a building up to this roof is left out in a column, or cut through: in open water, or where a bridge takes its place. */
        default boolean cleared(int x, int z, int roof) { return water(x, z) > land(x, z) + 2; }
        /** Interiors plug in at {@link CityRooms}; only tests replace this. */
        default CityRooms planRooms(CityBuilding building) { return new CityRooms(building); }
        default boolean warmCoast(int x, int z) { return false; }
        /** Whether so little rain falls at a place that it is a desert. */
        default boolean dry(int x, int z) { return false; }
        /** Whether a footpath or track leaves no mark on the ground drawn at a column, or far voxel, as on a glacier. */
        default boolean pathless(int x, int z, int step) { return false; }
        /** What a footpath is worn into at a column, or far voxel, where the ground is drawn as steep bare rock; null where it is laid as mapped. */
        @Nullable default BlockState ledge(int x, int z, int step) { return null; }
        /** Whether a mapped area of grass at a height is thin mountain turf, which keeps its own ground, rather than a lawn. */
        default boolean wildTurf(int x, int z, int y) { return false; }
        default int surveyedHeight(CitySource.Building feature) { return 0; }
        /** The ground as it is drawn in a cell, which in far levels is not quite {@link #land}. */
        default int drawnLand(int x, int z, int step) { return land(x, z); }
        default CitySource.Features surroundings(int x0, int z0, int width) { return null; }
        /** Heights, widths and paving of streets-v4; null in older styles. */
        @Nullable default CityStreets streets() { return null; }
        /** Ground and water of a column on its own, whose neighbours nobody will ask for. Only asked for by {@link #streets()}. */
        default int[] groundAndWater(int x, int z) { return new int[] {land(x, z), water(x, z)}; }
        /** The bundled English name of the country, empty where unknown. Only asked for by {@link #streets()}. */
        default String country(int x, int z) { return ""; }
        /** The top block of natural ground and what is under it. Only asked for by {@link #streets()}. */
        default BlockState[] cover(int x, int z) { return new BlockState[] {GRASS_BLOCK.defaultBlockState(), DIRT.defaultBlockState()}; }
    }

    static final int NO_FOOTING = Integer.MIN_VALUE;
    static final CityPlan EMPTY = new CityPlan();
    final Cell[] cells = new Cell[256];
    int highest = Integer.MIN_VALUE;
    int lowest = Integer.MAX_VALUE;
    int clearance = 34;

    private CityPlan() {}

    /**
     * The rooms of every building in these heights, to hold on to while a cube is made, so none is dropped halfway. Asks for all
     * of them before it throws if any are missing; otherwise a thread that can't plan them itself would ask for one home per attempt.
     */
    List<CityRooms> rooms(int y0, int y1) {
        Set<CityBuilding> asked = new HashSet<>();
        List<CityRooms> held = new ArrayList<>();
        MissingTerrainException missing = null;
        for (Cell cell : cells) if (cell != null && cell.parts != null) for (CityBuilding.Slice part : cell.parts) {
            CityBuilding building = part.building();
            if (part.bottom() > y1 || part.roof() < y0 || !asked.add(building)) continue;
            try { held.add(building.takeRooms(new CityBuilding.Cube(part.x() & ~15, part.z() & ~15, y0, y1))); }
            catch (MissingTerrainException pending) { missing = pending; }
        }
        if (missing == null) return held;
        // Only a cube that has to come back needs those it got already to wait for it.
        for (CityRooms rooms : held) rooms.building.awaitRooms(rooms);
        throw missing;
    }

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
        private List<CitySource.Building> homes;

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
        return build(lay(x0, z0, step, terrain, features, target, input), terrain, resolve, target, input);
    }

    /** The roads, bridges and shore of one chunk before its buildings. It never changes, so many threads can build on it. */
    static final class Ground {
        private final int x0, z0, step;
        private final CitySource.Features features;
        private final List<CityBridges.Span> spans;
        private final boolean shore;
        private final Cell[] cells;
        /** Works out the banks and courts of one column, or of all if it is negative; null if there are none. */
        @Nullable private final java.util.function.IntFunction<CityStreets.Pad[]> paving;

        private Ground(int x0, int z0, int step, CitySource.Features features, List<CityBridges.Span> spans, boolean shore, Cell[] cells,
                       @Nullable java.util.function.IntFunction<CityStreets.Pad[]> paving) {
            this.x0 = x0; this.z0 = z0; this.step = step;
            this.features = features;
            this.spans = spans;
            this.shore = shore;
            this.cells = cells;
            this.paving = paving;
        }

        /** The columns to build on, which are the caller's own. */
        private Cell[] copy(int target) {
            Cell[] out = new Cell[256];
            CityStreets.Pad[] pads = paving == null ? null : paving.apply(target);
            for (int i = 0; i < 256; i++) out[i] = copy(cells[i], pads == null ? null : pads[i]);
            return out;
        }
        private static Cell copy(Cell laid, CityStreets.Pad pad) {
            if (laid == null && pad == null) return null;
            Cell cell = laid == null ? new Cell() : new Cell(laid);
            cell.pad = pad;
            return cell;
        }

        private Cell finished(Terrain terrain, int x, int z) {
            int i = (z - z0)*16 + x - x0;
            // Homes ask for a few columns of a chunk, often one nobody will ever build.
            CityStreets.Pad[] pads = paving == null ? null : paving.apply(i);
            Cell cell = copy(cells[i], pads == null ? null : pads[i]);
            if (cell == null) return null;
            return cell.finish(terrain, x, z, 1) ? cell : null;
        }
        int footing(Terrain terrain, int x, int z) {
            Cell cell = finished(terrain, x, z);
            if (cell != null) return cell.footing();
            int land = terrain.land(x, z);
            return terrain.water(x, z) > land ? NO_FOOTING : 2 * land;
        }
        boolean carriageway(int x, int z) {
            Cell cell = cells[(z - z0)*16 + x - x0];
            return cell != null && cell.road != null && !cell.road.verge() && cell.road.rank >= 3;
        }
        /** Whether a bridge goes through a building up to this roof: its deck, or what holds the deck up. */
        boolean spanned(Terrain terrain, int x, int z, int roof) {
            Cell cell = cells[(z - z0)*16 + x - x0];
            if (cell == null) return false;
            if (cell.suspension != null) return roof >= cell.suspension.deck - 2;
            if (cell.bridge == null) return false;
            Cell laid = finished(terrain, x, z);
            return roof >= laid.deck - 1 || cell.bridge.pier() && laid.deck - laid.ground <= 48;
        }
        int mappedWater(int x, int z) {
            Cell cell = cells[(z - z0)*16 + x - x0];
            return cell == null ? Integer.MIN_VALUE : cell.mappedWater();
        }
    }

    static Ground ground(int x0, int z0, Terrain terrain, CitySource.Features features) { return lay(x0, z0, 1, terrain, features, -1, null); }

    static CityPlan build(Ground ground, Terrain terrain, Function<CitySource.Building, CityBuilding> resolve) {
        return build(ground, terrain, resolve, -1, null);
    }

    private static Ground lay(int x0, int z0, int step, Terrain terrain, CitySource.Features features, int target, PlacementInput input) {
        int minX = target < 0 ? 0 : target & 15, maxX = target < 0 ? 15 : minX;
        int minZ = target < 0 ? 0 : target >> 4, maxZ = target < 0 ? 15 : minZ;
        CityBridges bridges = terrain.bridges();
        List<CityBridges.Span> spans = bridges == null || !CityBridges.candidate(features) ? List.of() : bridges.spans(x0, z0, step*16, terrain);
        CityShore.Column[] shore = !terrain.detailedCities() ? null : input == null
                ? CityShore.plan(x0, z0, step, terrain, features, target) : input.shore(terrain, target);
        CityPlan plan = new CityPlan();
        double half = (step >> 1) + .5;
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
                CityRoads profile = streets == null || r.bridge() ? CityRoads.design(r, rank(r.kind()), scale) : streets.design(r, rank(r.kind()));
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
                Street s = street(r, rank, design, radius, extent, dx, dz, length, bx, bz);
                if (s == null) continue;
                // A mapped lawn or water beyond the pavement ends the paving of a town centre.
                if (streets != null && s.distance > radius+design.verge && !CityStreets.open(features.waterfront(), (int)Math.floor(bx), (int)Math.floor(bz))) continue;
                if (path && terrain.pathless(x0 + x*step + (step>>1), z0 + z*step + (step>>1), step)) continue;
                Cell c = plan.cell(x,z);
                if (r.bridge()) c.bridge = c.better(c.bridge, s, nodes);
                else {
                    c.road = c.better(c.road, s, nodes);
                    if (streets != null) {
                        if (c.grade == null) c.grade = new CityStreets.Grade();
                        c.grade.add(field, design, r, rank, s.distance, s.side, s.px, s.pz, s.dx, s.dz, true);
                    }
                }
            }
        }
        for (CityBridges.Span span : spans) for (int z=minZ; z<=maxZ; z++) for (int x=minX; x<=maxX; x++) {
            CityBridges.Slice sample = span.sample(x0+x*step, z0+z*step, step);
            if (sample != null) plan.cell(x,z).suspension = sample;
        }
        if (streets != null) {
            Rails rails = null;
            for (int i = 0; i < 256; i++) {
                Cell c = plan.cells[i];
                if (c == null || c.bridge == null) continue;
                if (rails == null) rails = new Rails(terrain, streets, field, features.waterfront(), roads, profiles, spans, scale);
                c.rail = rails.at(c.bridge, x0 + (i & 15)*step + (step>>1), z0 + (i >> 4)*step + (step>>1));
            }
        }
        java.util.function.IntFunction<CityStreets.Pad[]> paving = null;
        // An empty square can still be paved, as a court.
        if (streets != null && !(features.buildings().isEmpty() && features.roads().isEmpty() && spans.isEmpty() && shore == null
                && !streets.centre(x0, z0, step*16))) {
            for (int i = 0; i < profiles.length; i++) if (profiles[i] != null && !roads.get(i).bridge()) bend(plan, field, roads.get(i), profiles[i], x0, z0, step, minX, maxX, minZ, maxZ);
            int[][] entrances = step == 1 ? streets.entrances(x0, z0, target) : null;
            List<Road> sorted = roads;
            CityRoads[] designs = profiles;
            // A field is for one thread at a time.
            paving = column -> streets.ground(x0, z0, step, sorted, designs, streets.field(x0, z0, step*16), features.waterfront(), i -> {
                Cell c = plan.cells[i];
                return c != null && !c.bare() || shore != null && shore[i] != null && !shore[i].keepsVegetation();
            }, entrances, column);
            for (int i = 0; i < 256; i++) {
                Cell c = plan.cells[i];
                if (c == null || c.grade == null) continue;
                if (entrances != null && entrances[i] != null)
                    c.grade.door(2*entrances[i][0] - 1 - entrances[i][1], 2*entrances[i][0] + entrances[i][1]);
                c.halves = c.grade.halves(field, x0 + (i & 15)*step + half, z0 + (i >> 4)*step + half);
                c.grade = null;
                c.graded = true;
            }
        }
        if (shore != null) for (int cell = target < 0 ? 0 : target; cell < (target < 0 ? 256 : target+1); cell++)
            if (shore[cell] != null) plan.cell(cell & 15, cell >> 4).shore = shore[cell];
        return new Ground(x0, z0, step, features, spans, shore != null, plan.cells, paving);
    }

    private static CityPlan build(Ground ground, Terrain terrain, Function<CitySource.Building, CityBuilding> resolve, int target, PlacementInput input) {
        int minX = target < 0 ? 0 : target & 15, maxX = target < 0 ? 15 : minX;
        int minZ = target < 0 ? 0 : target >> 4, maxZ = target < 0 ? 15 : minZ;
        int x0 = ground.x0, z0 = ground.z0, step = ground.step;
        CitySource.Features features = ground.features;
        List<CityBridges.Span> spans = ground.spans;
        List<CitySource.Building> buildings = features.buildings();
        if (step == 1 && terrain.streetCities()) {
            List<CitySource.Building> homes = input != null && input.homes != null ? input.homes : nearHomes(ground, terrain);
            if (input != null) input.homes = homes;
            if (!homes.isEmpty()) {
                homes = new ArrayList<>(homes);
                homes.addAll(0, buildings);
                buildings = homes;
            }
        }
        Landmarks.Stamp marks = terrain.landmarks(x0, z0, step);
        Cell[] laid = ground.copy(target);
        if (marks == null && buildings.isEmpty() && features.roads().isEmpty() && spans.isEmpty() && !ground.shore
                && (terrain.streets() == null || Arrays.stream(laid).allMatch(Objects::isNull))) return EMPTY;
        CityPlan plan = new CityPlan();
        System.arraycopy(laid, 0, plan.cells, 0, 256);
        // A corrected water surface can sit six blocks below the old false shore.
        if (ground.shore) plan.clearance = 40;
        double half = (step >> 1) + .5;
        for (var f : buildings) {
            if (spans.stream().anyMatch(span -> span.owns(f)) || marks != null && marks.claims(f)) continue;
            CityBuilding b = resolve.apply(f);
            // Thin parts of taller buildings should not vanish just because the coarser grid
            // happens to miss their centre. This also preserves sub-metre spires at full scale.
            // A gap beside the front door of a home can be closed one block outside its walls.
            boolean in = step == 1 && (b.home || b.entered && b.base == b.ground);
            int out = in ? 1 : 0;
            int x1 = Math.max(minX, (int)Math.ceil((b.minX-x0-half)/step) - out);
            int x2 = Math.min(maxX, (int)Math.floor((b.maxX-x0-half)/step) + out);
            int z1 = Math.max(minZ, (int)Math.ceil((b.minZ-z0-half)/step) - out);
            int z2 = Math.min(maxZ, (int)Math.floor((b.maxZ-z0-half)/step) + out);
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                CityBuilding.Slice sample = b.sample(x0 + x*step + half, z0 + z*step + half, step);
                if (sample != null) plan.cell(x, z).add(sample);
            }
            // For a single column most homes are too far away to have a step in it, and need no front door yet.
            if (in && b.maxX + CityHome.REACH >= x0 + minX && b.minX - CityHome.REACH <= x0 + maxX + 1
                    && b.maxZ + CityHome.REACH >= z0 + minZ && b.minZ - CityHome.REACH <= z0 + maxZ + 1) {
                CityHome.Porch porch = b.porch();
                for (int k = 0; k < porch.length(); k++) {
                    int x = porch.x(k) - x0, z = porch.z(k) - z0;
                    if (x < minX || z < minZ || x > maxX || z > maxZ) continue;
                    Cell cell = plan.cell(x, z);
                    // Two homes can want the same block. Steps come before a level doorstep, then the lower id.
                    if (cell.porch != null && (cell.porch.built() != porch.built() ? cell.porch.built() : cell.porch.home().id < b.id)) continue;
                    cell.porch = porch;
                    cell.pace = k;
                }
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
        // A street's height doesn't come from its column, so a far one only needs the ground the column is drawn with.
        Terrain natural = terrain.streets() != null && step > 1 && terrain instanceof CityEarthGenerator city ? city.shoreTerrain(step) : terrain;
        for (int cell = target < 0 ? 0 : target; cell < (target < 0 ? 256 : target+1); cell++) {
            Landmarks.Column mark = marks == null ? null : marks.cells[cell];
            if (mark != null) mark = mark.on(terrain.drawnLand(x0 + (cell & 15)*step + (step>>1), z0 + (cell >> 4)*step + (step>>1), step));
            // The ways of the map go on over its open ground.
            if (mark != null && mark.yard() && plan.cells[cell] != null && plan.cells[cell].road != null) mark = mark.paved(plan.cells[cell].road.paving(false, step).defaultBlockState());
            // Nothing else is left where a landmark stands on the ground. Over it, or on a roof, the rest stays.
            if (mark != null && (mark.grounded || plan.cells[cell] == null)) plan.cells[cell] = new Cell();
            Cell c = plan.cells[cell];
            if (c == null) continue;
            int x = x0 + (cell & 15)*step + (step>>1), z = z0 + (cell >> 4)*step + (step>>1);
            if (!c.finish(c.bridge == null && c.suspension == null ? natural : terrain, x, z, step)) {
                if (mark == null) {
                    plan.cells[cell] = null;
                    continue;
                }
                c.landmark(mark, terrain.drawnLand(x, z, step), true);
                plan.reach(c, step);
                continue;
            }
            // Only a plan that is drawn needs it: footings, landings and trees ask one cell at a time and see no blocks.
            if (target < 0 && c.road != null && c.road.footpath() && !c.wet) c.ledge = terrain.ledge(c.road.centreX(), c.road.centreZ(), step);
            c.structureLow = c.low;
            if (c.shore != null) {
                c.low = Math.min(c.low, c.shore.low());
                if (c.road == null && c.parts == null && c.bridge == null && c.suspension == null && c.porch == null)
                    c.top = c.shore.top();
            }
            // Keep overhanging park branches beyond the clearance of a nearby
            // path, lot or roof. Use the map halo so chunk edges behave identically.
            if (terrain.detailedCities() && !c.keepsVegetation() && !c.overWater())
                c.parkEdge = CityShore.nearPark(features.waterfront(),x,z);
            if (mark != null) c.landmark(mark, terrain.drawnLand(x, z, step), false);
            plan.reach(c, step);
        }
        return plan.highest == Integer.MIN_VALUE ? EMPTY : plan;
    }

    /** What a road is at a point, or null if that is beside it. */
    @Nullable private static Street street(Road r, int rank, @Nullable CityRoads design, double radius, double extent,
                                           double dx, double dz, double length, double bx, double bz) {
        double t = Math.clamp(((bx-r.x())*dx + (bz-r.z())*dz)/(length*length), 0, 1);
        double px = r.x() + t*dx, pz = r.z() + t*dz;
        double dist = Math.hypot(bx-px, bz-pz);
        if (dist > extent) return null;
        double signed = ((bx-r.x())*dz - (bz-r.z())*dx)/length;
        if (design != null && !design.contains(dist, signed)) return null;
        double along = Math.abs(dx) >= Math.abs(dz) ? bx : bz;
        return new Street(r, rank, dist, radius, signed, (int)Math.floor(along), dx/length, dz/length,
                px, pz, Math.min(r.before() + t*length, r.after() + (1-t)*length),
                design, design == null ? along : CityRoads.phase(bx, bz, dx/length, dz/length), length);
    }

    private static int deck(Terrain t, Street bridge, int ground, int water) {
        int centre = Math.max(t.land(bridge.centreX(), bridge.centreZ()), t.water(bridge.centreX(), bridge.centreZ()));
        return Math.max(Math.max(ground, water) + 1, centre + rise(bridge.road, bridge.run));
    }

    /**
     * Where the decks of streets-v4 have a railing: on the last column of their pavement beside a drop of two blocks or water, and never
     * across the way. A deck ends in a half circle, so it has an edge in front of the street it leads to as well, and two decks can
     * have one between them. Neither is a drop. It looks at single columns, so chunks and far levels agree.
     */
    private static final class Rails {
        private static final double TOUCH = .55, SIDEWAYS = .75;
        private static final int LOW = -1 << 24;
        private final Terrain terrain;
        private final CityStreets streets;
        private final CityStreets.Field field;
        private final CityWaterfront waterfront;
        private final List<Road> roads;
        private final CityRoads[] designs;
        private final List<CityBridges.Span> spans;
        /** What one stands on, far down if that is water, and the bridge if it is a deck, with what lies under that. */
        private record Surface(int top, int under, @Nullable Road deck) {
            /** Whether one falls off a deck here. A column has one deck, so a lower one ends at the edge of the one above it. */
            boolean below(int from) { return top < from - 2 || top > from + 3 && under < from - 1; }
        }
        private final Map<Long, Surface> surfaces = new HashMap<>();

        Rails(Terrain terrain, CityStreets streets, CityStreets.Field field, CityWaterfront waterfront, List<Road> roads,
              CityRoads[] drawn, List<CityBridges.Span> spans, double scale) {
            this.terrain = terrain;
            this.streets = streets;
            this.field = field;
            this.waterfront = waterfront;
            this.roads = roads;
            this.spans = spans;
            designs = drawn.clone();
            // Small streets that a far level leaves out count all the same.
            for (int i = 0; i < designs.length; i++) if (designs[i] == null) {
                Road r = roads.get(i);
                designs[i] = r.bridge() ? CityRoads.design(r, rank(r.kind()), scale) : streets.design(r, rank(r.kind()));
            }
        }

        @Nullable private Street on(int i, int x, int z) {
            Road r = roads.get(i);
            CityRoads design = designs[i];
            double bx = x + .5, bz = z + .5, extent = design.extent, dx = r.endX()-r.x(), dz = r.endZ()-r.z();
            if (bx < Math.min(r.x(),r.endX())-extent || bx > Math.max(r.x(),r.endX())+extent || bz < Math.min(r.z(),r.endZ())-extent
                    || bz > Math.max(r.z(),r.endZ())+extent) return null;
            double length = Math.hypot(dx, dz);
            return length < .01 ? null : street(r, rank(r.kind()), design, design.radius, extent, dx, dz, length, bx, bz);
        }

        boolean at(Street bridge, int x, int z) {
            // Beside another deck that overlaps with this one it is the carriageway that ends here.
            if (!bridge.verge() && !crowded(bridge.road, x, z)) return false;
            int deck = deck(terrain, bridge, terrain.land(x, z), terrain.water(x, z));
            boolean drop = false;
            for (int dz = -1; dz <= 1 && !drop; dz++) for (int dx = -1; dx <= 1; dx++)
                if (dx != 0 || dz != 0) {
                    Surface beside = surface(x + dx, z + dz);
                    // Two decks side by side often carry one road, and differ by the ground under them. So does one deck along its way.
                    drop |= beside.deck == null ? bridge.verge() && beside.top < deck - 1
                            : Math.abs(dx*bridge.dx + dz*bridge.dz) < SIDEWAYS && (dx == 0 || dz == 0) && beside.below(deck) && !together(bridge.road, beside.deck);
                }
            return drop && !way(bridge, deck, x, z);
        }

        /** Whether another bridge than this one and what goes on from it is at a column or right beside it. */
        private boolean crowded(Road bridge, int x, int z) {
            for (int i = 0; i < designs.length; i++) {
                Road r = roads.get(i);
                if (r.bridge() && java.awt.geom.Line2D.ptSegDist(r.x(), r.z(), r.endX(), r.endZ(), x+.5, z+.5) <= designs[i].extent + 1 && !together(bridge, r)) return true;
            }
            return false;
        }

        /** Whether two pieces of bridges are one, or one goes on from the other. */
        private static boolean together(Road a, Road b) {
            return a == b || Math.hypot(a.x()-b.endX(), a.z()-b.endZ()) < TOUCH || Math.hypot(a.endX()-b.x(), a.endZ()-b.z()) < TOUCH
                    || Math.hypot(a.x()-b.x(), a.z()-b.z()) < TOUCH || Math.hypot(a.endX()-b.endX(), a.endZ()-b.endZ()) < TOUCH || CityStreets.Grade.copies(a, b);
        }

        /** Whether a deck or a street has its way here. */
        private boolean way(Street bridge, int deck, int x, int z) {
            for (int i = 0; i < designs.length; i++) {
                Road r = roads.get(i);
                if (!r.bridge()) continue;
                Street s = on(i, x, z);
                if (s == null) continue;
                if (!s.verge() && r.layer() != bridge.road.layer() && Math.abs(deck(terrain, s, terrain.land(x, z), terrain.water(x, z)) - deck) <= 1) return true;
                if (r.before() <= .01 && leads(x, z, r.x(), r.z(), designs[i].extent) || r.after() <= .01 && leads(x, z, r.endX(), r.endZ(), designs[i].extent)) return true;
            }
            return false;
        }

        /** Whether a street goes on here from the end of a bridge, pavement and all. What is past the end of that street itself doesn't count. */
        private boolean leads(int x, int z, double endX, double endZ, double extent) {
            if (Math.hypot(x+.5-endX, z+.5-endZ) > extent + 1) return false;
            for (int i = 0; i < designs.length; i++) {
                Road r = roads.get(i);
                if (r.bridge() || r.layer() < 0 || java.awt.geom.Line2D.ptSegDist(r.x(), r.z(), r.endX(), r.endZ(), endX, endZ) >= TOUCH) continue;
                Street s = on(i, x, z);
                if (s == null || s.distance > s.radius + designs[i].verge) continue;
                double along = (x+.5-r.x())*s.dx + (z+.5-r.z())*s.dz;
                if (along >= 0 && along <= s.length) return true;
            }
            return false;
        }

        private Surface surface(int x, int z) {
            return surfaces.computeIfAbsent(((long) x << 32) ^ (z & 0xffffffffL), k -> {
                int ground = terrain.land(x, z), water = terrain.water(x, z), top = water > ground ? LOW : ground;
                for (CityBridges.Span span : spans) {
                    CityBridges.Slice slice = span.sample(x, z, 1);
                    if (slice != null) top = Math.max(top, slice.deck);
                }
                Cell cell = new Cell();
                for (int i = 0; i < designs.length; i++) {
                    Road r = roads.get(i);
                    Street s = on(i, x, z);
                    if (s == null) continue;
                    if (r.bridge()) cell.bridge = cell.better(cell.bridge, s, null);
                    else if (water <= ground && (s.distance <= s.radius + designs[i].verge || CityStreets.open(waterfront, x, z)) && !(path(r) && terrain.pathless(x, z, 1))) {
                        if (cell.grade == null) cell.grade = new CityStreets.Grade();
                        cell.grade.add(field, designs[i], r, s.rank, s.distance, s.side, s.px, s.pz, s.dx, s.dz, true);
                    }
                }
                if (cell.grade != null) {
                    for (int i = 0; i < designs.length; i++) {
                        Road r = roads.get(i);
                        double length = Math.hypot(r.endX()-r.x(), r.endZ()-r.z());
                        if (!r.bridge() && length >= .01) cell.grade.near(field, designs[i], r, rank(r.kind()), length, x + .5, z + .5);
                    }
                    top = cell.grade.halves(field, x + .5, z + .5) + 1 >> 1;
                } else if (water <= ground && cell.bridge == null) {
                    // The bank beside a street, or a court.
                    int i = (z & 15)*16 + (x & 15);
                    CityStreets.Pad[] pads = streets.ground(x & ~15, z & ~15, 1, roads, designs, field, waterfront, c -> false, null, i);
                    if (pads != null && pads[i] != null) top = Math.max(top, pads[i].surface());
                }
                int under = top;
                if (cell.bridge != null) top = Math.max(top, deck(terrain, cell.bridge, ground, water));
                return new Surface(top, under, cell.bridge == null ? null : cell.bridge.road);
            });
        }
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

    /** Only the landmarks of a coarse column, where nothing else of the map is drawn. */
    static CityPlan landmarks(Landmarks.Stamp marks, int x0, int z0, int step, IntBinaryOperator land) {
        CityPlan plan = new CityPlan();
        // What grows on the ground there is at least a voxel tall.
        plan.clearance = Math.max(34, 2*step);
        for (int i = 0; i < 256; i++) if (marks.cells[i] != null) {
            int drawn = land.applyAsInt(x0 + (i & 15)*step + (step>>1), z0 + (i >> 4)*step + (step>>1));
            Landmarks.Column mark = marks.cells[i].on(drawn);
            if (mark == null) continue;
            Cell c = plan.cells[i] = new Cell();
            c.landmark(mark, drawn, true);
            plan.reach(c, step);
        }
        return plan.highest == Integer.MIN_VALUE ? EMPTY : plan;
    }

    private void reach(Cell c, int step) {
        highest = Math.max(highest, step == 1 ? c.sky() : c.top());
        lowest = Math.min(lowest, c.low);
    }

    /**
     * Homes outside a chunk that may have something in it all the same: the steps to their front door, or a bit of wall beside it.
     * The chunk's own list stops at its edge, and what else reads that list has to go on doing so.
     */
    private static List<CitySource.Building> nearHomes(Ground ground, Terrain terrain) {
        List<CitySource.Building> around = terrain.nearbyBuildings(ground.x0 - CityHome.REACH, ground.z0 - CityHome.REACH, 16 + 2 * CityHome.REACH);
        if (around == null) return List.of();
        Set<Long> known = new HashSet<>();
        for (CitySource.Building b : ground.features.buildings()) known.add(b.id());
        List<CitySource.Building> homes = new ArrayList<>();
        for (CitySource.Building b : around) {
            if (b.base() != 0) continue;
            List<CitySource.Building> parts = b.height() < CityMassing.MIN_HEIGHT ? List.of() : terrain.parts(b);
            for (CitySource.Building part : parts.isEmpty() ? List.of(b) : parts) if (part.base() == 0 && !known.contains(part.id())) homes.add(part);
        }
        return homes;
    }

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

    /** The ground at a centre line. A median along it removes isolated bumps without flattening a slope. */
    static int grade(Terrain terrain, int x, int z, double dx, double dz) {
        int ox = (int)Math.round(5*dx), oz = (int)Math.round(5*dz);
        int a = terrain.land(x-ox, z-oz), b = terrain.land(x+ox, z+oz);
        return Math.clamp(terrain.land(x, z), Math.min(a,b), Math.max(a,b));
    }

    /** How far a deck lies above the ground this far from the bridge's nearer end. */
    static int rise(Road bridge, double run) { return Math.min(Math.max(1, bridge.layer()) * 5, 1 + (int)(run/3)); }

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
        int grade(Terrain terrain) { return CityPlan.grade(terrain, centreX(), centreZ(), dx, dz); }
        /** An unpaved path for feet alone. Tracks and all that is paved keep their own surface on any ground. */
        boolean footpath() { return rank == 1 && road.dirt() && !road.bridge() && !road.kind().equals("pedestrian"); }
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
        /** Whether the deck has a railing here, if that was worked out by what is beside it. */
        private Boolean rail;
        private CityBridges.Slice suspension;
        private CityShore.Column shore;
        /** The rock a footpath is laid in here, or null where it keeps its own surface. */
        private BlockState ledge;
        /** What leads to a home's front door here, and how many blocks out from the wall that is. */
        private CityHome.Porch porch;
        private int pace;
        private int ground, waterTop, roadY, roadBed, deck, bed, low, structureLow, top;
        private boolean junction, crossing, lamp, intersection, wet, parkEdge;
        private Landmarks.Column landmark;
        /** The ground a landmark goes down to, and whether there is nothing here but the landmark. */
        private int landmarkGround;
        private boolean bare;
        private int nodeX, nodeZ;
        private CityStreets.Grade grade;
        private CityStreets.Pad pad;
        private int halves;
        private boolean roadSlab, graded;
        Cell() {}
        /** A cell with the same roads, bridges and shore, and nothing else yet. */
        private Cell(Cell laid) {
            road = laid.road;
            bridge = laid.bridge;
            rail = laid.rail;
            suspension = laid.suspension;
            shore = laid.shore;
            junction = laid.junction;
            crossing = laid.crossing;
            intersection = laid.intersection;
            nodeX = laid.nodeX;
            nodeZ = laid.nodeZ;
            pad = laid.pad;
            halves = laid.halves;
            graded = laid.graded;
        }
        private boolean post() { return rail == null ? bridge.post() : rail; }
        private int footing() {
            if (bridge != null || suspension != null || lamp) return NO_FOOTING;
            if (road != null) return 2 * roadY + (roadSlab ? 1 : 0);
            if (pad != null) return pad.halves();
            int height = shore != null ? shore.footing() : wet ? NO_FOOTING : ground;
            return height == NO_FOOTING ? height : 2 * height;
        }
        /** Sets a landmark on, or over, what is here. */
        private void landmark(Landmarks.Column mark, int drawn, boolean bare) {
            landmark = mark;
            this.bare = bare;
            landmarkGround = drawn;
            low = Math.min(bare ? mark.low : low, mark.grounded ? Math.min(mark.low, drawn) : mark.low);
        }
        int top() { return landmark == null ? top : bare ? landmark.top : Math.max(top, landmark.top); }
        /** Whether a landmark takes anything away here. */
        private boolean marked() { return landmark != null && !landmark.airy; }
        /** The top a far cell is lowered to, or MIN_VALUE where that is up to the terrain. */
        int skin() { return landmark == null || !landmark.airy ? top() : bare ? Integer.MIN_VALUE : top; }
        private boolean bare() { return porch == null && road == null && parts == null && bridge == null && suspension == null; }
        /** The highest block that keeps out the sky: the top, or the half block on it that distant columns leave out. */
        int sky() {
            if (landmark != null && (bare || landmark.top > top)) return top();
            boolean slab = bare() ? pad != null && (pad.halves() & 1) != 0 : road != null && top == roadY && parts == null && suspension == null && roadSlab;
            return slab ? top + 1 : top;
        }
        boolean keepsVegetation() {
            if (bare && landmark.airy) return true;
            return !marked() && shore != null && shore.keepsVegetation() && road == null && bridge == null
                    && porch == null && parts == null && suspension == null;
        }
        int mappedWater() { return shore == null || marked() ? Integer.MIN_VALUE : shore.waterLevel(); }
        /** The ground under {@link #mappedWater}, where there is any. */
        int mappedBed() { return shore.bed(); }
        boolean overWater() { return !marked() && (shore != null ? shore.overWater() : wet && (bridge != null || suspension != null)); }
        boolean open() { return !marked() && porch == null && (shore == null || road != null || parts != null || shore.open()) && suspension == null && !lamp && parts == null && bridge == null && (road == null || ground == roadY && !roadSlab) && (pad == null || !bare() || pad.level()); }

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
            // A lawn that was graded or paved is the street's, but a building takes both.
            if (parts != null && porch == null) pad = null;
            if (pad != null) shore = null;
            if (pad != null && bare()) {
                ground = pad.land();
                low = pad.low();
                top = pad.surface();
                return true;
            }
            if (shore != null && road == null && parts == null && bridge == null && suspension == null && porch == null) {
                ground = top = shore.top();
                low = shore.low();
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
                    // The passage outside a front door is lower than a wall, and has to be dug out of a slope.
                    parts.removeIf(p -> p.roof() <= ground - 1 && !(p.closing() && HomeCell.element((short) p.door()) == Element.PASSAGE) ||
                            suspension != null && p.roof() >= suspension.deck - 2);
                    if (parts.isEmpty()) parts = null;
                }
            }
            if (parts != null && porch != null) {
                // Without its steps a home has no way in, so a bit of wall beside the door next door makes way for them.
                CityHome.Porch way = porch;
                int tread = way.y(pace);
                Predicate<CityBuilding.Slice> gives = p -> p.closing() && p.building() != way.home();
                // But only if they stay: a level way in gives in to a road, and any to a bridge or to a building in the way.
                boolean stays = bridge == null && suspension == null && (way.built() || road == null);
                for (var p : parts) stays &= gives.test(p) || !p.grounded() && CityHome.clear(tread, p.bottom());
                if (stays) parts.removeIf(gives);
                else porch = null;
                if (parts.isEmpty()) parts = null;
            }
            if (parts != null) {
                parts.sort(CityBuilding.Slice.ORDER);
                if (parts.getLast().grounded()) road = null;
            }
            CityHome.Porch level = null;
            if (porch != null) {
                if (bridge != null || suspension != null) porch = null;
                // Steps take the place of the road. It keeps what stands over it clear by itself.
                else if (porch.built()) road = null;
                else if (road != null) {
                    // The paving outside a level door is no higher than its floor, or people could not get in under the lintel.
                    level = porch;
                    porch = null;
                }
                if (porch != null) {
                    top = porch.y(pace);
                    low = Math.min(top, ground);
                    if (shore != null) low = Math.min(low, shore.low());
                    if (pad != null) low = Math.min(low, pad.low());
                    if (!porch.built() && shore != null) top = Math.max(top, shore.top());
                    // What hangs over it, high enough to walk under.
                    if (parts != null) for (var p : parts) top = Math.max(top, p.roof());
                    return true;
                }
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
            if (bridge != null) {
                deck = deck(t, bridge, ground, water);
                // The street a deck ends on goes under it, never through it.
                if (graded && road != null && Math.max(halves + 1 >> 1, wet ? water + 1 : Integer.MIN_VALUE) >= deck) road = null;
            }
            if (road != null) {
                int centre = graded ? 0 : intersection ? t.land(nodeX, nodeZ) : road.grade(t);
                roadY = wet ? water + 1 : Math.clamp(centre, ground-2, ground+2);
                if (graded) {
                    if (wet) halves = Math.max(halves, 2*water + 2);
                    roadY = halves >> 1;
                    // Under a low deck the half block goes, for the head room.
                    roadSlab = (halves & 1) != 0 && (bridge == null || deck - roadY > 5) && (level == null || roadY < level.home().bottom()) && CityStreets.slab(crossing && !junction ? WHITE_CONCRETE : road.paving(junction || wet, 1)) != null;
                }
                low = roadBed = wet ? roadY : Math.min(roadY - 1, ground);
                lamp = step == 1 && road.light() && !junction && bridge == null && parts == null
                        && (suspension == null || suspension.low > roadY+5);
                top = roadY + (lamp ? 5 : 0);
            }
            if (bridge != null) {
                bed = bridge.pier() && road == null && deck-ground <= 48 ? ground : deck-1;
                low = Math.min(low, bed);
                top = Math.max(top, deck + (post() ? 1 : 0));
            }
            if (parts != null) for (var p : parts) {
                int base = p.bottom();
                low = Math.min(low, p.grounded() ? Math.min(base, ground) : base);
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
            if (landmark != null) {
                boolean under = landmark.under(y);
                BlockState state = under || landmark.over(y) ? null : landmark.state(y, purpose);
                if (state != null) return state;
                if (bare && !under && !landmark.cuts && Math.floorDiv(y, voxel) <= Math.floorDiv(landmarkGround, voxel)) return null;
                if (bare) return !under ? AIR.defaultBlockState() : landmark.grounded
                        && Math.floorDiv(y, voxel) > Math.floorDiv(landmarkGround, voxel) ? landmark.fill(purpose) : null;
                if (!landmark.airy) y = landmark.shown(y);
                if (!under && y > top) return AIR.defaultBlockState();
            }
            if (parkEdge && y > Math.max(top,ground)+4) return null;
            if (pad != null && bare()) return pad.state(y, purpose);
            if (porch != null) return porchState(y, voxel, purpose);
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
                    return ledge != null ? ledge : road.paving(junction || wet && road.design != null, voxel).defaultBlockState();
            }
            if (bridge != null) {
                if (post() && y == deck+1) return STONE_BRICK_WALL.defaultBlockState();
                if (y == deck) return bridge.paving(junction, voxel).defaultBlockState();
                if (y == deck-1 || bridge.pier() && y >= bed && y < deck) return STONE_BRICKS.defaultBlockState();
            }
            if (parts != null) {
                for (var p : parts) {
                    if (y >= p.bottom() && y <= p.roof()) return p.state(y, voxel, purpose);
                    if (p.grounded() && y < p.bottom() && y >= ground)
                        return p.building().foundation().defaultBlockState();
                }
            }
            if (road != null) {
                if (lamp && voxel == 1 && y > roadY && y <= roadY + 5)
                    return switch (y-roadY) {
                        case 1, 5 -> POLISHED_DEEPSLATE.defaultBlockState();
                        case 4 -> OCHRE_FROGLIGHT.defaultBlockState();
                        default -> IRON_BARS.defaultBlockState();
                    };
                // Under a path in rock the ground stays as it is, and what fills a dip is the path's own rock.
                if (ledge != null && y <= roadY && y >= (shore == null ? low : roadBed)) return y > Math.min(ground, roadY - 1) ? ledge : shoreState(y, voxel);
                if (y == roadY) return crossing && !junction && voxel == 1 ? WHITE_CONCRETE.defaultBlockState()
                        : road.paving(junction || wet && road.design != null, voxel).defaultBlockState();
                if (roadSlab && y == roadY+1 && purpose != CitySampling.FAR) {
                    BlockState half = CityStreets.slab(crossing && !junction ? WHITE_CONCRETE : road.paving(junction || wet, voxel));
                    if (half != null) return half;
                }
                if (y < roadY && y >= (shore == null ? low : roadBed)) return STONE.defaultBlockState();
            }
            if (road == null && ((bridge != null && y < deck) || (y <= ground && parts == null)))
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

        /** Steps, or a cut into the slope, from the ground up; before a level door only the room to stand in front of it. */
        private BlockState porchState(int y, int voxel, CitySampling purpose) {
            int step = porch.y(pace);
            if (parts != null) for (var p : parts) if (y >= p.bottom() && y <= p.roof()) return p.state(y, voxel, purpose);
            if (!porch.built()) return y > step && y <= step + 3 ? AIR.defaultBlockState() : pad != null ? pad.state(y, purpose) : shoreState(y, voxel);
            if (y == step) return porch.block(pace);
            if (y > step) return y <= Math.max(ground, step) + 32 ? AIR.defaultBlockState() : null;
            // The shore can have been dug away under the old ground, and steps don't float.
            BlockState below = y > ground ? null : shoreState(y, voxel);
            return y > ground || below != null && below.isAir() ? STONE_BRICKS.defaultBlockState() : below;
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

package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/** A bounded, immutable carriageway profile. Geography and policy are resolved once per segment. */
final class CityRoads {
    enum Standard { US, UK, EUROPE, JAPAN, AUSTRALIA, NEUTRAL }

    final Standard standard;
    final int lanes, direction;
    final boolean oneWay, ramp, expressway, urban, leftDriving, sidewalk, marked;
    final double radius, extent, travelRadius, laneWidth, scale;
    private final double innerShoulder, outerShoulder;
    private final boolean asymmetricShoulders, bridge;
    private final int innerSign;
    private final Block surface;
    /** Blocks of pavement or railing past the carriageway. */
    final double verge;
    private final double dash, period, laneDash, lanePeriod;
    /** What streets-v4 made of the surroundings, null before it. */
    @Nullable final CityStreets.Section section;

    private CityRoads(Road road, int rank, double metresPerBlock, @Nullable CityStreets.Section section) {
        this.section = section;
        bridge = road.bridge();
        RoadInfo info = road.info();
        String country = info == null || info.country() == null ? "" : info.country();
        standard = standard(country);
        leftDriving = CityRegions.left(country);
        scale = Double.isFinite(metresPerBlock) && metresPerBlock > 0 ? metresPerBlock : 1;
        direction = info != null && info.direction() < 0 ? -1 : 1;
        innerSign = (leftDriving ? -1 : 1) * direction;
        oneWay = road.oneWay() || info != null && info.direction() != 0;
        ramp = info != null && info.ramp();
        expressway = rank == 8 || info != null && info.expressway();
        urban = info != null && info.urban();
        String subclass = info == null ? "" : info.subclass();
        String service = info == null ? "" : info.service();
        boolean access = "driveway".equals(service) || "parking_aisle".equals(service);
        boolean shared = "living_street".equals(road.kind()) || "living_street".equals(subclass);
        int speed = info != null && info.speedKph() > 0 ? info.speedKph()
                : expressway ? 100 : ramp ? 60 : rank >= 6 ? urban ? 50 : 80 : rank >= 4 ? urban ? 40 : 60 : 30;
        boolean fast = expressway || speed >= 80;
        double nominal = nominalLane(standard, rank, urban, speed);
        int count = info != null && info.lanes() > 0 ? Math.clamp(info.lanes(), 1, 12)
                : rank < 3 || access || shared || ramp ? 1 : oneWay ? fast || rank >= 6 ? 2 : 1 : 2;
        boolean fitted = section != null && section.width() > 0;
        boolean suppliedWidth = fitted || info != null && Double.isFinite(info.width()) && info.width() > 0;
        double width = fitted ? section.width() : suppliedWidth ? info.width()
                : rank == 1 ? 2.3 : rank == 2 ? access ? 3 : 4 : count * nominal;
        if (suppliedWidth && (info.lanes() <= 0) && rank >= 3 && !access && !shared) {
            // A wide mapped carriageway can carry several lanes; never invent a third, reversible
            // or turn lane in an undirected road. There is no lane allocation in the tile schema.
            count = Math.clamp((int)Math.floor(width / nominal + .15), 1, 12);
            if (!oneWay && count > 1 && (count & 1) != 0) count--;
        }
        lanes = count;
        sidewalk = urban && rank >= 3 && rank <= 6 && !road.dirt() && !ramp && !expressway && !access && !road.bridge();
        verge = road.bridge() ? 1 : sidewalk ? Math.min(2, 1.8 / scale) : 0;
        // Supplied width describes the mapped paved carriageway. Do not widen it again with an
        // inferred shoulder. Separate mapped one-way carriageways never receive a second median.
        double shoulder = !suppliedWidth && rank >= 3 && !road.dirt() && !sidewalk && !shared && !access
                ? (fast ? 1.5 : rank >= 5 ? .65 : .25) / scale : 0;
        outerShoulder = shoulder;
        asymmetricShoulders = oneWay && expressway && !ramp && !road.bridge() && shoulder > 0;
        innerShoulder = asymmetricShoulders ? shoulder * .5 : shoulder;
        radius = Math.min(18 - verge, Math.max(.5, width / (2 * scale) + shoulder));
        travelRadius = Math.max(.5, radius - shoulder);
        laneWidth = travelRadius * 2 / lanes;
        extent = section != null && section.paved() ? Math.max(radius + verge, Math.max(section.left(), section.right())) : radius + verge;
        // At least a usable lane width is needed before painting a real-world road pattern.
        // Unknown odd two-way allocations get edge lines only, rather than a fabricated median.
        marked = (rank >= 4 || rank == 3 && (speed >= 50 || info != null && info.lanes() >= 2))
                && !road.dirt() && !access && !shared && laneWidth * scale >= 2.4 && (section == null || section.surface() == null);
        surface = section != null && section.surface() != null ? section.surface() : road.dirt() ? rank < 2 ? DIRT_PATH : COARSE_DIRT
                : rank == 1 ? STONE_BRICKS : rank == 2 ? ANDESITE : GRAY_CONCRETE;
        dash = standard == Standard.US ? 3.048 : standard == Standard.UK ? speed > 64 ? 3 : 2
                : standard == Standard.JAPAN ? fast ? 8 : 5 : fast ? 3 : 2;
        double gap = standard == Standard.US ? 9.144 : standard == Standard.UK ? speed > 64 ? 6 : 4
                : standard == Standard.JAPAN ? fast ? 12 : 5 : fast ? 9 : 4;
        period = dash + gap;
        laneDash = standard == Standard.UK ? speed > 64 ? 2 : 1 : dash;
        lanePeriod = standard == Standard.UK ? speed > 64 ? 9 : 6 : period;
    }

    static CityRoads design(Road road, int rank, double metresPerBlock) {
        return new CityRoads(road, rank, metresPerBlock, null);
    }

    static CityRoads design(Road road, int rank, double metresPerBlock, CityStreets.Section section) {
        return new CityRoads(road, rank, metresPerBlock, section);
    }

    /** Blocks from the centre line to the end of the paving on one side. */
    double reach(double side) {
        return section == null || !section.paved() ? extent : Math.max(radius + verge, side > 0 ? section.right() : section.left());
    }

    private static Standard standard(String country) {
        return switch (country) {
            case "United States of America", "United States" -> Standard.US;
            case "United Kingdom" -> Standard.UK;
            case "Japan" -> Standard.JAPAN;
            case "Australia" -> Standard.AUSTRALIA;
            case "France", "Germany", "Spain", "Portugal", "Italy", "Netherlands", "Belgium", "Luxembourg",
                    "Switzerland", "Austria", "Denmark", "Sweden", "Finland", "Poland", "Czechia", "Czech Republic",
                    "Slovakia", "Hungary", "Slovenia", "Croatia", "Romania", "Bulgaria", "Greece", "Estonia",
                    "Latvia", "Lithuania" -> Standard.EUROPE;
            default -> Standard.NEUTRAL;
        };
    }

    private static double nominalLane(Standard standard, int rank, boolean urban, int speed) {
        return switch (standard) {
            // FDM 2026 Table 210.2.1 is context dependent; these are visual defaults, not a
            // determination of Florida context class, freight route or project compliance.
            case US -> speed >= 80 || !urban ? 3.6576 : speed >= 60 ? 3.3528 : 3.048;
            case UK -> speed >= 80 ? 3.65 : 3.25;
            case JAPAN -> speed >= 80 ? 3.5 : urban && rank <= 4 ? 2.75 : 3.25;
            case AUSTRALIA -> speed >= 80 ? 3.5 : urban && rank <= 4 ? 3 : 3.3;
            case EUROPE, NEUTRAL -> speed >= 80 ? 3.5 : urban && rank <= 4 ? 3 : 3.25;
        };
    }

    /** Dot product with a canonical world-space tangent; clipping cannot restart the dash cycle. */
    static double phase(double x, double z, double dx, double dz) {
        double sign = dx < 0 || dx == 0 && dz < 0 ? -1 : 1;
        return (x * dx + z * dz) * sign;
    }

    boolean contains(double distance, double side) {
        if (section != null && section.paved()) return distance <= reach(side);
        if (!asymmetricShoulders) return distance <= extent;
        // On a separately mapped expressway carriageway the median shoulder is narrower.
        // Keep the lane centre on the mapped line; driving side and actual one-way direction
        // decide which side receives the outer shoulder, independently of paint colour.
        return distance <= travelRadius + (side * innerSign > 0 ? innerShoulder : outerShoulder);
    }

    boolean crossings() {
        // No observed crossing tags: a restrained visual inference at ordinary urban junctions.
        // UK/Australian controlled crossing layouts need more data than this schema supplies.
        return sidewalk && marked && !ramp && !expressway && (standard == Standard.US
                || standard == Standard.EUROPE || standard == Standard.JAPAN);
    }

    boolean crossingStripe(double side, double dx, double dz) {
        // Use the same world-space handedness when a segment is digitised in reverse.
        double canonicalSide = dx < 0 || dx == 0 && dz < 0 ? -side : side;
        return Math.floorMod((int)Math.floor(canonicalSide * scale), 2) == 0;
    }

    Block paving(double distance, double side, double along, double dx, double dz, boolean junction, int voxel) {
        // The gutter is a single row, which would only speckle distant voxels.
        if (section != null && distance > radius && !bridge) return section.gutter() != null && voxel == 1
                && distance <= radius + (section.gutter() == POLISHED_ANDESITE ? Math.min(.85, .6 / scale) : 1) ? section.gutter() : section.beside(distance, side, radius);
        if (distance > radius) return sidewalk && distance < radius + Math.min(.85, .6 / scale)
                ? POLISHED_ANDESITE : SMOOTH_STONE;
        if (!marked || voxel != 1 || junction) return surface;
        // One voxel approximates a sub-metre paint stripe. At coarse LOD the asphalt is solid;
        // resampling a dash or zebra pattern would create a checkerboard across the horizon.
        double halfStripe = .5 * Math.max(Math.abs(dx), Math.abs(dz));
        double edge = travelRadius - Math.min(.5, .3 / scale);
        if (stripe(side - edge, halfStripe) || stripe(side + edge, halfStripe)) {
            // Signed relative to traffic, not the coordinate axis or the digitisation direction.
            // MUTCD yellow is the left edge of a one-way road; all other supported styles use white.
            return standard == Standard.US && oneWay && side * direction > 0 ? YELLOW_TERRACOTTA : WHITE_CONCRETE;
        }
        if (lanes < 2 || !oneWay && (lanes & 1) != 0
                || standard == Standard.UK && !oneWay && travelRadius * 2 * scale < 5.5) return surface;
        double at = side + travelRadius;
        int boundary = (int)Math.round(at / laneWidth);
        if (boundary < 1 || boundary >= lanes || !stripe(at - boundary * laneWidth, halfStripe)) return surface;
        double metre = along * scale;
        boolean centre = !oneWay && boundary * 2 == lanes;
        // MUTCD Figure 3B-2: double solid yellow on ordinary undivided 4+ lane roads.
        // At block resolution the pair is represented by one continuous yellow stripe.
        if (centre && standard == Standard.US && lanes >= 4) return YELLOW_TERRACOTTA;
        double cycle = centre ? period : lanePeriod;
        double paint = centre ? dash : laneDash;
        if (metre - Math.floor(metre / cycle) * cycle >= paint) return surface;
        return centre && standard == Standard.US ? YELLOW_TERRACOTTA : WHITE_CONCRETE;
    }

    private static boolean stripe(double offset, double halfWidth) {
        return offset >= -halfWidth && offset < halfWidth;
    }
}

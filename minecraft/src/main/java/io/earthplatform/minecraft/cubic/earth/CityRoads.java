package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadCuts;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import java.util.Comparator;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/** A bounded, immutable carriageway profile. Geography and policy are resolved once per segment. */
final class CityRoads {
    enum Standard { US, UK, EUROPE, JAPAN, AUSTRALIA, NEUTRAL }

    final Standard standard;
    final int lanes, direction;
    final boolean overture, oneWay, ramp, expressway, urban, leftDriving, sidewalk, marked;
    final double radius, extent, travelRadius, laneWidth, scale;
    private final double innerShoulder, outerShoulder;
    private final boolean asymmetricShoulders, edgeLines;
    private final int innerSign;
    private final Block surface;
    private final double dash, period, laneDash, lanePeriod;

    private CityRoads(Road road, int rank, double metresPerBlock, boolean overture) {
        this.overture = overture;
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
        // One mapped carriageway. Keep a gap even for opposing lines only seven metres apart.
        if (overture && rank == 5 && "secondary".equals(road.kind()) && info != null && oneWay && urban
                && !road.dirt() && !road.bridge() && road.layer() == 0 && !ramp && !expressway
                && !shared && service.isEmpty() && !"link".equals(subclass) && !subclass.endsWith("_link")
                && info.lanes() == 0 && info.width() == 0 && info.speedKph() >= 0 && info.speedKph() <= 50) {
            count = 2;
            nominal = Math.min(nominal, 2.75);
        }
        boolean suppliedWidth = info != null && Double.isFinite(info.width()) && info.width() > 0;
        double width = suppliedWidth ? info.width()
                : rank == 1 ? 2.3 : rank == 2 ? access ? 3 : 4 : count * nominal;
        if (suppliedWidth && (info.lanes() <= 0) && rank >= 3 && !access && !shared) {
            // A wide mapped carriageway can carry several lanes; never invent a third, reversible
            // or turn lane in an undirected road. There is no lane allocation in the tile schema.
            count = Math.clamp((int)Math.floor(width / nominal + .15), 1, 12);
            if (!oneWay && count > 1 && (count & 1) != 0) count--;
        }
        lanes = count;
        sidewalk = urban && rank >= 3 && rank <= 6 && !road.dirt() && !ramp && !expressway && !access && !road.bridge();
        double verge = road.bridge() ? 1 : sidewalk ? Math.min(2, 1.8 / scale) : 0;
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
        extent = radius + verge;
        // At least a usable lane width is needed before painting a real-world road pattern.
        // Unknown odd two-way allocations get edge lines only, rather than a fabricated median.
        marked = (rank >= 4 || rank == 3 && (speed >= 50 || info != null && info.lanes() >= 2))
                && !road.dirt() && !access && !shared && laneWidth * scale >= 2.4;
        // Edge lines compete with the curb on narrow streets. Preserve highway shoulder separators.
        edgeLines = !overture || !sidewalk && !ramp && (fast || outerShoulder >= .75 || travelRadius * 2 >= 9);
        surface = road.dirt() ? rank < 2 ? DIRT_PATH : COARSE_DIRT
                : rank == 1 ? STONE_BRICKS : rank == 2 ? ANDESITE : GRAY_CONCRETE;
        dash = standard == Standard.US ? 3.048 : standard == Standard.UK ? speed > 64 ? 3 : 2
                : standard == Standard.JAPAN ? fast ? 8 : 5 : fast ? 3 : 2;
        double gap = standard == Standard.US ? 9.144 : standard == Standard.UK ? speed > 64 ? 6 : 4
                : standard == Standard.JAPAN ? fast ? 12 : 5 : fast ? 9 : 4;
        period = dash + gap;
        laneDash = standard == Standard.UK ? speed > 64 ? 2 : 1 : dash;
        lanePeriod = standard == Standard.UK ? speed > 64 ? 9 : 6 : period;
    }

    /** V4 uses one orientation for height, half-open paint ties and duplicate folding. */
    static Road canonical(Road road) {
        if (road.x()<road.endX() || road.x()==road.endX() && road.z()<=road.endZ()) return road;
        RoadInfo i=road.info();
        if (i!=null) i=new RoadInfo(-i.direction(),i.ramp(),i.expressway(),i.lanes(),i.width(),i.speedKph(),
                i.subclass(),i.service(),i.country(),i.urban());
        return new Road(road.endX(),road.endZ(),road.x(),road.z(),road.kind(),road.dirt(),road.bridge(),
                road.oneWay(),road.layer(),road.after(),road.before(),i,
                road.cuts()==null ? null : new RoadCuts(road.cuts().end(),road.cuts().start()));
    }

    /** V5 transitions apply to whole segments. Any genuine contact keeps the transition,
     * even if a different pair of endpoints was cut together at the same map edge. */
    static boolean joinedEndpoints(Road a, Road b) {
        for (int i=0;i<2;i++) for (int j=0;j<2;j++) {
            double dx=(i==0?a.x():a.endX())-(j==0?b.x():b.endX());
            double dz=(i==0?a.z():a.endZ())-(j==0?b.z():b.endZ());
            if (Math.hypot(dx,dz)<=CityRoadProfiles.JOIN && !parallelCut(a,i==0,b,j==0)) return true;
        }
        return false;
    }

    private static boolean parallelCut(Road a, boolean first, Road b, boolean otherFirst) {
        if (a.cuts()==null || b.cuts()==null || !a.cuts().sharesEdge(first,b.cuts(),otherFirst)) return false;
        if (!(a.layer()>0 && b.layer()==0 && !b.bridge() || b.layer()>0 && a.layer()==0 && !a.bridge()))
            return false;
        // Use the full projected arms pointing into the tile, independent of query clipping.
        double ax=a.endX()-a.x(), az=a.endZ()-a.z(), bx=b.endX()-b.x(), bz=b.endZ()-b.z();
        double al=Math.hypot(ax,az), bl=Math.hypot(bx,bz);
        if (!Double.isFinite(al) || !Double.isFinite(bl)
                || al<CityRoadProfiles.STEP || bl<CityRoadProfiles.STEP) return false;
        double dot=(ax/al)*(bx/bl)+(az/al)*(bz/bl);
        return (first==otherFirst ? dot : -dot)>.97;
    }

    static CityRoads design(Road road, int rank, double metresPerBlock) {
        return design(road, rank, metresPerBlock, false);
    }

    static CityRoads design(Road road, int rank, double metresPerBlock, boolean overture) {
        return new CityRoads(road, rank, metresPerBlock, overture);
    }

    // Prefer observations to defaults before comparing the values of conflicting observations.
    // RoadInfo normalizes absent strings to empty strings.
    static final Comparator<RoadInfo> INFO_ORDER = Comparator.nullsLast(Comparator
            .comparing((RoadInfo i) -> i.lanes() <= 0)
            .thenComparing(i -> !(i.width() > 0 && Double.isFinite(i.width())))
            .thenComparing(i -> i.direction() == 0)
            .thenComparing(i -> i.speedKph() <= 0)
            .thenComparing(i -> i.subclass().isEmpty())
            .thenComparing(i -> i.service().isEmpty())
            .thenComparing(i -> i.country().isEmpty())
            .thenComparing(i -> !i.ramp()).thenComparing(i -> !i.expressway()).thenComparing(i -> !i.urban())
            .thenComparingInt(RoadInfo::lanes).thenComparingDouble(RoadInfo::width)
            .thenComparingInt(RoadInfo::direction).thenComparingInt(RoadInfo::speedKph)
            .thenComparing(RoadInfo::subclass).thenComparing(RoadInfo::service).thenComparing(RoadInfo::country));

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
        if (!asymmetricShoulders) return distance <= extent;
        // On a separately mapped expressway carriageway the median shoulder is narrower.
        // Keep the lane centre on the mapped line; driving side and actual one-way direction
        // decide which side receives the outer shoulder, independently of paint colour.
        return distance <= travelRadius + (side * innerSign > 0 ? innerShoulder : outerShoulder);
    }

    /** V4 barriers and piers are lateral details, never round endpoint caps. */
    boolean lateralRail(double distance, double side) {
        return distance > radius && Math.abs(side) >= radius + .4;
    }

    boolean lateralPier(double side, double along) {
        return Math.abs(Math.abs(side)-(radius+.25)) <= .6
                && Math.floorMod((int)Math.floor(along),32)<2;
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
        if (distance > radius) return sidewalk && distance < radius + Math.min(.85, .6 / scale)
                ? POLISHED_ANDESITE : SMOOTH_STONE;
        if (!marked || voxel != 1 || junction) return surface;
        // On a round cap the remaining squared distance is the overshoot along the tangent.
        // Allow one block for bends and a small tolerance for projected world coordinates.
        if (overture && distance * distance - side * side > 1 + 1e-6) return surface;
        // One voxel approximates a sub-metre paint stripe. At coarse LOD the asphalt is solid;
        // resampling a dash or zebra pattern would create a checkerboard across the horizon.
        double halfStripe = .5 * Math.max(Math.abs(dx), Math.abs(dz));
        double edge = travelRadius - Math.min(.5, .3 / scale);
        if (edgeLines && (stripe(side - edge, halfStripe) || stripe(side + edge, halfStripe))) {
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

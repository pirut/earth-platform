package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.GlobeProjection;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Where Minecraft's own villages, temples and other buildings may stand in a world that shows the real ones: away from
 * landmarks and from mapped buildings, and on no mapped street. All of it is worked out from the map, in metres, so it is
 * the same for every place and at every scale.
 */
final class StructureSites implements Predicate<List<BoundingBox>> {
    /** Kept with a world. A change to where anything may stand needs a new one. */
    static final String ID = "clear-v1";

    /** How far from what a landmark covers, in metres: a village is up to 150 m wide, and here still well apart from it. */
    static final double LANDMARK = 500;
    /** How far from any mapped building, in metres. */
    static final double BESIDE = 50;
    /**
     * How far from {@link #HAMLET} mapped buildings, in metres: a place of its own, where one farm is not. Keeping this far
     * from any one building would leave the farmland of the Netherlands 4 villages of 100, where this leaves 11.
     */
    static final double BUILT_UP = 150;
    static final int HAMLET = 5;

    private final CitySource map;
    @Nullable private final Landmarks landmarks;
    private final GlobeProjection grid;
    private final BooleanSupplier onTick;

    /** @param onTick whether the calling thread is the server's, which never waits for the map */
    StructureSites(CitySource map, @Nullable Landmarks landmarks, GlobeProjection grid, BooleanSupplier onTick) {
        this.map = map;
        this.landmarks = landmarks;
        this.grid = grid;
        this.onTick = onTick;
    }

    @Override public boolean test(List<BoundingBox> ground) {
        if (ground.isEmpty()) return true;
        Rectangle2D all = null;
        for (BoundingBox box : ground) {
            Rectangle2D piece = floor(box);
            if (all == null) all = piece;
            else all.add(piece);
        }
        // One scale for the whole of it, as it is laid out in one piece.
        double block = grid.groundMetresPerBlock(all.getCenterX(), all.getCenterY());
        double clear = LANDMARK / block;
        // Needs no map.
        if (landmarks != null && landmarks.near(all.getMinX() - clear, all.getMinY() - clear, all.getMaxX() + clear, all.getMaxY() + clear))
            for (BoundingBox box : ground) {
                Rectangle2D piece = floor(box);
                if (landmarks.near(piece.getMinX() - clear, piece.getMinY() - clear, piece.getMaxX() + clear, piece.getMaxY() + clear)) return false;
            }
        double beside = BESIDE / block, apart = BUILT_UP / block;
        CitySource.Features near = map.on(all.getMinX() - apart, all.getMinY() - apart, all.getMaxX() + apart, all.getMaxY() + apart, !onTick.getAsBoolean());
        for (CitySource.Road road : near.roads()) {
            double half = halfWidth(road, block);
            for (BoundingBox box : ground) if (distance(floor(box), road.x(), road.z(), road.endX(), road.endZ()) <= half) return false;
        }
        int houses = 0;
        for (CitySource.Building building : near.buildings()) {
            double way = Double.POSITIVE_INFINITY;
            for (BoundingBox box : ground) way = Math.min(way, distance(floor(box), building.rings().getFirst()));
            if (way <= beside || way <= apart && ++houses >= HAMLET) return false;
        }
        return true;
    }

    /** The ground of a piece's blocks. */
    static Rectangle2D floor(BoundingBox box) {
        return new Rectangle2D.Double(box.minX(), box.minZ(), box.getXSpan(), box.getZSpan());
    }

    /** From a street's middle to the outer edge of its verge or pavement, as it is drawn, in blocks. */
    static double halfWidth(CitySource.Road road, double metresPerBlock) {
        return CityRoads.design(road, CityPlan.rank(road.kind()), metresPerBlock).extent;
    }

    /** How far a line is from a rectangle, 0 if they touch. */
    static double distance(Rectangle2D box, double x, double z, double endX, double endZ) {
        double x0 = box.getMinX(), z0 = box.getMinY(), x1 = box.getMaxX(), z1 = box.getMaxY();
        if (box.intersectsLine(x, z, endX, endZ)) return 0;
        // Two shapes without a hollow side that do not meet are nearest at a corner or an end of one of them.
        double near = Math.min(outside(x, x0, x1, z, z0, z1), outside(endX, x0, x1, endZ, z0, z1));
        near = Math.min(near, Math.min(Line2D.ptSegDist(x, z, endX, endZ, x0, z0), Line2D.ptSegDist(x, z, endX, endZ, x1, z0)));
        return Math.min(near, Math.min(Line2D.ptSegDist(x, z, endX, endZ, x0, z1), Line2D.ptSegDist(x, z, endX, endZ, x1, z1)));
    }

    private static double outside(double x, double x0, double x1, double z, double z0, double z1) {
        return Math.hypot(Math.max(0, Math.max(x0 - x, x - x1)), Math.max(0, Math.max(z0 - z, z - z1)));
    }

    /** How far a building's outline is from a rectangle, 0 if it touches or holds it. */
    static double distance(Rectangle2D box, double[] ring) {
        double near = Double.POSITIVE_INFINITY;
        boolean inside = false;
        double px = box.getCenterX(), pz = box.getCenterY();
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            near = Math.min(near, distance(box, ring[j], ring[j + 1], ring[i], ring[i + 1]));
            if (ring[i + 1] > pz != ring[j + 1] > pz && px < (ring[j] - ring[i]) * (pz - ring[i + 1]) / (ring[j + 1] - ring[i + 1]) + ring[i]) inside = !inside;
        }
        return inside ? 0 : near;
    }
}

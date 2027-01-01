package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Blocks;

/**
 * Wind turbines in the place of the thin round buildings the map has for them, near and at the far levels that draw buildings.
 * Each is a small landmark of its own: that is what draws things which reach out over the ground, block by block and voxel
 * by voxel alike.
 */
final class Turbines {
    /** Where the wind comes from in most of the lands that have wind farms. All face it, so those of one farm agree. */
    private static final double FACING = 270;
    /** The blades stand still in one of so many positions. */
    static final int POSES = 3;
    /** Further than any reaches from its middle, in metres. */
    private static final int REACH = 100, FOOT = 4;

    private final CitySource source;
    private final GlobeProjection grid;
    private final int sea;
    private final RotatingCache<Long, Landmarks> standing = new RotatingCache<>(512);
    private final RotatingCache<Long, List<Landmarks>> feet = new RotatingCache<>(1024);
    private final RotatingCache<Integer, LandmarkModel> models = new RotatingCache<>(32);

    Turbines(CitySource source, GlobeProjection grid, int sea) {
        this.source = source;
        this.grid = grid;
        this.sea = sea;
    }

    void shed() {
        standing.shed();
        feet.shed();
        models.shed();
    }

    /** Adds those near a column of cells to what is there already. */
    @Nullable Landmarks.Stamp stamp(@Nullable Landmarks.Stamp out, int x0, int z0, int step, Landmarks.Ground ground) {
        double scale = grid.groundMetresPerBlock(x0 + step*8, z0 + step*8);
        // Heights stay real while the ground shrinks: there the blades would be a second pole.
        if (!(scale <= Landmark.COARSEST_GROUND)) return out;
        for (CitySource.Turbine t : source.turbines(x0, z0, 16*step, (int) Math.ceil(REACH/scale) + step + 1)) out = at(t).stamp(out, x0, z0, step, ground);
        return out;
    }

    /** Whether the tower of one fills a block's column. Its blades are far over it, and people walk about under them. */
    boolean stands(int x, int z, Landmarks.Ground ground) {
        // Asked for one column after another.
        long chunk = ((long) (x >> 4) << 32) ^ (z >> 4 & 0xffffffffL);
        List<Landmarks> near = feet.get(chunk);
        if (near == null) {
            int x0 = x & -16, z0 = z & -16;
            double scale = grid.groundMetresPerBlock(x0 + 8, z0 + 8);
            near = !(scale <= Landmark.COARSEST_GROUND) ? List.of()
                    : source.turbines(x0, z0, 16, (int) Math.ceil(FOOT/scale) + 2).stream().map(this::at).toList();
            feet.put(chunk, near);
        }
        for (Landmarks one : near) if (one.stands(x, z, ground)) return true;
        return false;
    }

    private Landmarks at(CitySource.Turbine t) {
        Landmarks known = standing.get(t.id());
        if (known != null) return known;
        int pose = (int) Math.floorMod(t.id()*0x9E3779B97F4A7C15L >>> 32, (long) POSES);
        LandmarkModel model = models.get(t.height()*POSES + pose);
        if (model == null) models.put(t.height()*POSES + pose, model = model(t.height(), pose));
        LandmarkModel whole = model;
        Landmarks made = new Landmarks(grid, sea, List.of(new Landmark("turbine", t.latitude(), t.longitude(), FACING, Landmark.Footing.MAST,
                Math.hypot(whole.maxX(), Math.max(whole.maxZ(), -whole.minZ)) + 1, 0, 0, 0, 0, () -> whole, (x, z) -> Math.hypot(x, z) < 3)));
        Landmarks raced = standing.putIfAbsent(t.id(), made);
        return raced == null ? made : raced;
    }

    /**
     * A usual one of this height, with the blades as they are when one points straight up: some maps give the height of the hub,
     * and then it comes out smaller than it is, but never taller than the map says.
     */
    static LandmarkModel model(int height, int pose) {
        double blade = height/3.0, hub = height-blade, foot = Math.max(1.5, height*.0125), neck = Math.max(1, height*.0075);
        double half = Math.max(1, height*.01), back = -Math.max(2, height*.035), rotor = Math.ceil(foot+1);
        var b = new LandmarkModel.Builder(-blade-1, blade+1, 0, height+1, Math.min(back, -foot)-1, rotor+2);
        int white = b.matter(Blocks.WHITE_CONCRETE), thin = b.matter(LandmarkModel.Matter.thin(Blocks.WHITE_CONCRETE, Blocks.WHITE_CONCRETE, 1, 1));
        b.limb(0, 0, 0, foot, 0, hub, 0, neck, (x, y, z) -> white);
        b.box(-half, half, hub-half, hub+half, back, rotor, white);
        b.ball(0, hub, rotor, half, half, 1.5, (x, y, z) -> white);
        for (int k = 0; k < 3; k++) {
            double turn = Math.toRadians(120*k + 120.0*pose/POSES), sin = Math.sin(turn), cos = Math.cos(turn), root = Math.max(.75, height*.0085);
            b.add(-blade, blade, hub-blade, hub+blade, rotor-.5, rotor+.5, (x, y, z) -> {
                double along = x*sin + (y-hub)*cos, across = Math.abs(x*cos - (y-hub)*sin);
                // Broadest at a fifth of its length.
                double share = along/blade;
                return share >= 0 && share <= 1 && across <= (share < .2 ? root*(.6 + 2*share) : root - (root-.3)*(share-.2)/.8);
            }, thin);
            // In small steps to the side and up, so that voxels of any size it goes through share sides and it holds together by itself.
            int steps = (int) Math.ceil(4*blade);
            for (int i = 0; i < steps; i++) {
                double from = (blade-.25)*i/steps, to = (blade-.25)*(i+1)/steps;
                b.line(from*sin, hub + from*cos, rotor, to*sin, hub + from*cos, rotor, thin, 8);
                b.line(to*sin, hub + from*cos, rotor, to*sin, hub + to*cos, rotor, thin, 8);
            }
        }
        b.line(0, .5, 0, 0, hub, 0, white, 8);
        return b.build();
    }
}

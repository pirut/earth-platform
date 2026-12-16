package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static net.minecraft.world.level.block.Blocks.*;

/** Original street eligibility, fixed corners and the landing rule shared by both kinds of sidewalk. */
final class CityCurb {
    static final byte SAFE = 1, FIXED = 2, SIDE = 4, ELIGIBLE = 8, BARE = 16;
    static final byte BLOCK_ARM = 32, BLOCK_DIAGONAL = 64;
    // Direction bits follow CityGradeTrim.EDGES. Opposites differ in the low bit of the index.
    static final byte SLAB = 16;
    private static final int[] DX = {-1, 1, 0, 0}, DZ = {0, 0, -1, 1};

    private CityCurb() {}

    static boolean mayProtect(CityWaterfront map, int x, int z) {
        return !map.isEmpty() && map.mayHave(x, z, x + 16, z + 16, CityGround.PROTECTED);
    }

    static boolean writable(int f, int h, CityGround.Fix fix) {
        long top = h + 40L;
        return f > Integer.MIN_VALUE && top <= Integer.MAX_VALUE
                && (fix == null || fix.water() < Integer.MAX_VALUE
                && Math.max(top, fix.water() + 1L) - f <= Integer.MAX_VALUE);
    }

    static boolean canStep(byte flags) { return (flags & (SIDE | ELIGIBLE)) == (SIDE | ELIGIBLE); }

    // The two lows must be perpendicular. Each known neighbour fixes the sign of its
    // entire axis, so even a chunk corner has at most one possible pair.
    static int projectedLows(CityPlan plan, int i, int x0, int z0, int v, CitySource.Road road,
                             CityRoadProfiles grades, CitySource.Features features) {
        int lows = 15;
        for (int d = 0; d < 4; d++) {
            int x = (i & 15) + DX[d], z = (i >> 4) + DZ[d];
            if (!inside(x, z)) continue;
            CityPlan.Cell q = plan.cells[x + 16*z];
            if (q == null) return 0;
            if (q.fixedAt(v, false)) lows &= ~(1 << d);
            else if (q.fixedAt(v - 1L, true)) lows &= ~(1 << (d ^ 1));
            else return 0;
            if ((lows & 3) == 0 || (lows & 12) == 0) return 0;
        }
        int x = x0 + (i & 15), z = z0 + (i >> 4);
        int dx = (lows & 1) != 0 ? -1 : 1, dz = (lows & 4) != 0 ? -1 : 1;
        boolean zFirst = !CityRoadProfiles.sameCore(x, z, x + dx, z);
        for (int n = 0; n < 2; n++) {
            boolean alongZ = (n == 0) == zFirst;
            var y = grades.projectedHeight(road, alongZ ? x : x + dx, alongZ ? z + dz : z, features);
            if (y.isEmpty() || y.getAsInt() != v - 1L) return 0;
        }
        return lows;
    }

    private static boolean inside(int x, int z) { return ((x | z) & ~15) == 0; }
    private static int slot(int x, int z) { return (z & 15) * 16 + (x & 15); }

    static byte fixed(Inputs inputs, int i, int lows) {
        int x = i & 15, z = i >> 4, v = inputs.at(0, 0).height[i], drivers = 0;
        for (int d = 0; d < 4; d++) {
            int a = x + DX[d], b = z + DZ[d], j = slot(a, b);
            Input in = inputs.at(a >> 4, b >> 4);
            boolean lower = (lows & (1 << d)) != 0;
            if ((in.curb[j] & FIXED) == 0 || in.height[j] != (lower ? v - 1L : v)) return 0;
            if (in.role[j] == DRIVER) {
                if (!lower) return 0;
                drivers |= 1 << d;
            }
        }
        int common = 15;
        for (int a = 0; a < 2; a++) for (int b = 2; b < 4; b++) {
            int u = x + DX[a], w = z + DZ[b], j = slot(u, w);
            Input in = inputs.at(u >> 4, w >> 4);
            if (in.height[j] + ((in.moves[j] & LIFT) != 0 ? 1L : 0L) > v)
                common &= (1 << a) | (1 << b);
        }
        return landing(common, lows, drivers);
    }

    static byte landing(int common, int lows, int drivers) {
        if (common == 15) return SLAB;
        int choices = common & ~lows & opposite(lows);
        int preferred = choices & opposite(drivers);
        if (preferred != 0) choices = preferred;
        return Integer.bitCount(choices) == 1 ? (byte)choices : 0;
    }

    private static int opposite(int bits) { return ((bits & 5) << 1) | ((bits & 10) >> 1); }

    static BlockState state(Block material, byte step) {
        boolean curb = material == POLISHED_ANDESITE;
        if (step == SLAB) return (curb ? POLISHED_ANDESITE_SLAB : SMOOTH_STONE_SLAB).defaultBlockState();
        Direction facing = switch (step) {
            case 1 -> Direction.WEST;
            case 2 -> Direction.EAST;
            case 4 -> Direction.NORTH;
            case 8 -> Direction.SOUTH;
            default -> throw new IllegalArgumentException("Invalid sidewalk step " + step);
        };
        return (curb ? POLISHED_ANDESITE_STAIRS : STONE_STAIRS).defaultBlockState().setValue(StairBlock.FACING, facing);
    }
}

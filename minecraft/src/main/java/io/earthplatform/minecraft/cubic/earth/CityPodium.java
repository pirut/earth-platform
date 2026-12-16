package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.CityBuilding.Slice;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/** One open bay beneath a mapped platform, or just a bearing course beneath its tower. */
final class CityPodium {
    final long source;
    final int bottom, target, seat;
    final boolean floor, shaft;
    private final boolean light, band;
    private int level;
    private BlockState paving;

    private CityPodium(Slice p, int ground, boolean floor, int seat) {
        source = p.building().podium.platformSourceId();
        bottom = p.bottom();
        this.floor = floor;
        this.seat = seat;
        level = ground;
        long cap = Math.min((long)bottom - 5, (long)p.building().ground + 2);
        target = floor ? (int)Math.max(ground, Math.min((long)ground + 3, cap)) : ground;
        int u = Math.floorMod(p.u(), 10), v = Math.floorMod(p.v(), 10);
        shaft = floor && p.inset() >= 1.75 && u < 2 && v < 2;
        light = floor && p.inset() >= 1.75 && u == 5 && v == 5;
        band = u == 0 || v == 0;
        paving = (band || shaft ? POLISHED_ANDESITE : SMOOTH_STONE).defaultBlockState();
    }

    /** Parts have survived finish and are in the exact order used by Cell.planned. */
    static CityPodium prepare(List<Slice> parts, int ground, int water) {
        Slice p = parts.getLast();
        var b = p.building();
        if (b.podium == null || !b.podium.platform() || b.podium.platformSourceId() == 0
                || !b.ordinaryRaisedFloor() || p.roof() <= p.bottom()
                || ground == Integer.MIN_VALUE || (long)ground + 3 > Integer.MAX_VALUE
                || b.ground == Integer.MIN_VALUE || (long)b.ground + 2 > Integer.MAX_VALUE
                || (long)p.bottom() - 5 < Integer.MIN_VALUE) return null;
        Slice tower = null;
        int matches = 0;
        for (int i = 0; i < parts.size() - 1; i++) {
            Slice upper = parts.get(i);
            var other = upper.building();
            if (upper.bottom() <= other.ground || upper.bottom() <= p.bottom()) return null;
            var tag = other.podium;
            if (tag != null && !tag.platform() && tag.platformSourceId() == b.podium.platformSourceId()) {
                matches++;
                tower = upper;
            }
        }
        long gap = (long)p.bottom() - ground;
        boolean floor = water == Integer.MIN_VALUE && gap >= 3 && gap <= 14;
        int seat = Integer.MIN_VALUE;
        if (matches == 1 && tower.building().podiumTower() && (long)tower.bottom() - p.roof() == 2
                && (long)p.roof() + 1 >= (long)Math.max(ground, water) + 4
                && winner(parts, p.roof() + 1) == null
                && winner(parts, p.roof()) == p && winner(parts, tower.bottom()) == tower
                && full(p.state(p.roof(), 1)) && full(tower.state(tower.bottom(), 1))) {
            seat = p.roof() + 1;
        }
        return floor || seat != Integer.MIN_VALUE ? new CityPodium(p, ground, floor, seat) : null;
    }

    private static Slice winner(List<Slice> parts, int y) {
        for (Slice part : parts) if (part.bottom() <= y && y <= part.roof()) return part;
        return null;
    }

    private static boolean full(BlockState state) {
        return state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                && (state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                || state.is(GLASS) || state.is(TINTED_GLASS) || state.getBlock() instanceof StainedGlassBlock);
    }

    void pave(CityPodiumGrade grade, int i) {
        level = grade.level(i);
        Direction high = grade.facing(i);
        // The default stone stair is straight, bottom half and dry.
        if (high != null) paving = STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, high);
    }

    /** Called only for the dry interval from the original grade through the soffit. */
    BlockState state(int y) {
        if (y < level) return STONE.defaultBlockState();
        if (y == level) return paving;
        Block block;
        if (y == bottom) {
            if (light && (long)bottom - level >= 4) block = OCHRE_FROGLIGHT;
            else block = band || shaft ? SMOOTH_SANDSTONE : SMOOTH_QUARTZ;
        } else if (!shaft) block = AIR;
        else if (y == level + 1) block = POLISHED_ANDESITE;
        else if (y == bottom - 1) block = CUT_SANDSTONE;
        else block = QUARTZ_PILLAR;
        return block.defaultBlockState();
    }
}

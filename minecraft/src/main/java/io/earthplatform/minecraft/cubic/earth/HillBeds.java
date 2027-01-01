package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.Strata;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Rock layers for a hillside outside layered country. The engine draws a face's rock at every height only from {@link Strata.Layers}, which count
 * depths under a datum found from canyons and tablelands. A hillside has neither, and its beds go by height, so here they all hang under one datum
 * above every mountain on Earth. Only {@link Strata.Layers#at} may be asked of these: their ledges belong to no real place.
 */
final class HillBeds {
    private HillBeds() {}

    /** Layers of a made-up tableland 20 km high and cut in two everywhere, which {@link Strata} takes for layered country. */
    private static final Strata.Layers HIGH = new Strata(0, new Strata.Globe() {
        @Override public double metres(double x, double z) { return (Math.floorMod((long) Math.floor(x / 128), 2) == 0) ? 20_000 : 19_000; }
        @Override public double metresPerBlock(double z) { return 50; }
        @Override public boolean arid(double x, double z) { return true; }
    }, null).layers(8, 8, 0);

    /** The depth those layers have at block height 0. */
    private static final int ZERO = zero();

    private static int zero() {
        int[] depth = {-1};
        HIGH.with(d -> { depth[0] = d; return Blocks.STONE.defaultBlockState(); }).at(0);
        if (depth[0] < 15_000) throw new IllegalStateException("datum at " + depth[0]);
        return depth[0];
    }

    /** @param sea the block height of 0 m */
    static Strata.Layers of(CanyonBeds.Hillside beds, int sea) {
        return HIGH.with(new Strata.Rock() {
            @Override public BlockState at(int depth) { return beds.at(ZERO - depth - sea); }
            @Override public int top(int depth) { return depth - beds.top(ZERO - depth - sea) + ZERO - depth - sea; }
        });
    }
}

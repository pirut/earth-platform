package io.earthplatform.minecraft.cubic.gen;

import static org.junit.jupiter.api.Assertions.*;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** One lone, snowed-on conifer in far voxels, at every way it can lie in them. */
class FarTreeShapeTest {
    private static final int HEIGHT = 8;

    @BeforeAll static void boot() { SurfacePacketFixtures.biomes(); }

    /** A cone 8 blocks tall: rings 7, 5, 5, 3, 3 and 1 wide round its trunk, and a tip. */
    private static TreeShape cone() {
        var blocks = new Long2ObjectOpenHashMap<BlockState>();
        for (int y = 0; y < HEIGHT - 2; y++) blocks.put(BlockPos.asLong(0, y, 0), Blocks.SPRUCE_LOG.defaultBlockState());
        for (int y = 1; y < HEIGHT; y++) {
            double radius = Math.max(0, 3.0 * (HEIGHT - 1 - y) / (HEIGHT - 2));
            for (int z = -3; z <= 3; z++) for (int x = -3; x <= 3; x++)
                if (Math.hypot(x, z) <= radius + 0.25) blocks.put(BlockPos.asLong(x, y, z), Blocks.SPRUCE_LEAVES.defaultBlockState());
        }
        return new TreeShape(blocks, 0f);
    }

    /** Flat forest ground at 70 whose only tree is the cone at one place, showing in voxels of {@code wide} by the given shares. */
    private static final class Lone extends SurfaceGenerator {
        private final TreeShape tree = cone();
        private final int ox, oy, oz, wide, over, base;

        Lone(int ox, int oy, int oz, int wide, int over, int base) {
            super(5L, SurfacePacketFixtures.biomes(), RandomSource.create(5L));
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.wide = wide;
            this.over = over;
            this.base = base;
        }

        @Override void farTreeBlocks(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, boolean mats, TreeShape.Sink sink) {
            tree.place(ox, oy, oz, 0, 1L, true, 0, x0, y0, z0, x1, y1, z1, (x, z) -> -1, sink);
        }
        @Override protected int farTreeFill(BlockState leaves, int v, int quarter) { return v == wide ? over : quarter; }
        @Override protected int farTreeBaseFill(BlockState leaves, int v, int quarter) { return v == wide ? base : quarter; }
        @Override protected void ground(int x, int z, int[] out) {
            out[0] = 70;
            out[1] = DRY;
        }
        @Override protected Surface surface(int x, int z, int ground, int water, int slope) {
            return new Surface(holder(SurfacePacketFixtures.biomes(), Biomes.FOREST), Blocks.PACKED_MUD.defaultBlockState(), DIRT, 100, 0, 0, 0, 0, false);
        }
        @Override public String id() { return "test_lone_tree"; }
        @Override public int seaLevel() { return 62; }
        @Override protected int shoreLevel() { return 62; }
        @Override protected boolean emeralds(int maxGround) { return false; }
    }

    private static void everyAlignment(int level, int over, int base) {
        int v = 1 << level, white = 0;
        for (int ay = 0; ay < v; ay++) for (int az = 0; az < v; az++) for (int ax = 0; ax < v; ax++) {
            int ox = 12 + ax, oy = 80 + ay, oz = 12 + az;
            FarColumn column = new FarColumn();
            new Lone(ox, oy, oz, v, over, base).farColumn(level, 0, 0, column);
            String told = "level " + level + " at " + ax + " " + ay + " " + az;
            int top = Integer.MIN_VALUE;
            boolean snowed = false;
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                boolean green = false;
                for (int y = column.sections.size() * 16 - 1; y >= 0; y--) {
                    var section = column.sections.get(y >> 4);
                    int world = (column.bottom * 16 + y) * v;
                    if (section == null || world + v <= 76) continue;
                    BlockState state = section.getBlockState(x, y & 15, z);
                    boolean leaves = state.getBlock() instanceof LeavesBlock, snow = state.is(Blocks.SNOW_BLOCK);
                    if (leaves || snow) top = Math.max(top, world + v);
                    assertFalse(snow && green, told + ": a green voxel over a white one");
                    green |= leaves;
                    snowed |= snow;
                }
            }
            assertNotEquals(Integer.MIN_VALUE, top, told + ": the tree is gone");
            assertTrue(Math.abs(top - (oy + HEIGHT)) <= v, told + ": top " + top + " for " + (oy + HEIGHT));
            if (snowed) white++;
        }
        assertTrue(white > 0, "level " + level + " shows no snow at all");
    }

    @Test void aLoneConiferShowsAtLevelOneWhateverItsAlignment() { everyAlignment(1, 2, 2); }

    /** Forest v2's shares at level 2: four blocks over a shown voxel, twelve at a crown's foot. */
    @Test void aLoneConiferShowsAtLevelTwoWithItsSnowOnTopWhateverItsAlignment() { everyAlignment(2, 4, 12); }
}

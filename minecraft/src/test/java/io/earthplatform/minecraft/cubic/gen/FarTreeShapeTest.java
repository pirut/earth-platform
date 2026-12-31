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
        private final TreeShape tree;
        private final boolean snow;
        private final int ox, oy, oz, wide, over, base;

        Lone(TreeShape tree, boolean snow, int ox, int oy, int oz, int wide, int over, int base) {
            super(5L, SurfacePacketFixtures.biomes(), RandomSource.create(5L));
            this.tree = tree;
            this.snow = snow;
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.wide = wide;
            this.over = over;
            this.base = base;
        }

        @Override void farTreeBlocks(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, boolean mats, TreeShape.Sink sink) {
            tree.place(ox, oy, oz, 0, 1L, snow, 0, x0, y0, z0, x1, y1, z1, (x, z) -> -1, sink);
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

    /**
     * A giant's 2 by 2 trunk with a skirt at its foot, a leaf now and then up its side and a few leaves on its head: where
     * the trunk lies across two voxels, a middle one holds enough to count but too much trunk to be drawn.
     */
    private static Long2ObjectOpenHashMap<BlockState> giant() {
        var blocks = new Long2ObjectOpenHashMap<BlockState>();
        BlockState leaves = Blocks.SPRUCE_LEAVES.defaultBlockState();
        for (int z = -2; z <= 3; z++) for (int x = -2; x <= 3; x++) for (int y = 1; y <= 2; y++) blocks.put(BlockPos.asLong(x, y, z), leaves);
        for (int y = 0; y < 14; y++) for (int z = 0; z <= 1; z++) for (int x = 0; x <= 1; x++)
            blocks.put(BlockPos.asLong(x, y, z), Blocks.SPRUCE_LOG.defaultBlockState());
        // One leaf a side in every voxel of 4 it passes, so half a trunk there is eight logs to a leaf or so.
        for (int y = 3; y < 14; y += 4) {
            blocks.put(BlockPos.asLong(-1, y, 0), leaves);
            blocks.put(BlockPos.asLong(2, y, 1), leaves);
        }
        for (int y = 14; y <= 15; y++) for (int z = 0; z <= 1; z++) for (int x = 0; x <= 1; x++) blocks.put(BlockPos.asLong(x, y, z), leaves);
        return blocks;
    }

    /** A voxel drawn with none drawn under it holds a crown's foot's share: nothing stands on a voxel left out. */
    private static void nothingStandsOverAir(int level, int over, int base) {
        int v = 1 << level;
        var blocks = giant();
        for (int ay = 0; ay < v; ay++) for (int az = 0; az < v; az++) for (int ax = 0; ax < v; ax++) {
            int ox = 12 + ax, oy = 80 + ay, oz = 12 + az;
            FarColumn column = new FarColumn();
            new Lone(new TreeShape(new Long2ObjectOpenHashMap<>(blocks), 0f), false, ox, oy, oz, v, over, base).farColumn(level, 0, 0, column);
            var count = new java.util.HashMap<BlockPos, Integer>();
            for (long at : blocks.keySet())
                count.merge(new BlockPos(ox + BlockPos.getX(at) >> level, oy + BlockPos.getY(at) >> level, oz + BlockPos.getZ(at) >> level), 1, Integer::sum);
            int drawn = 0;
            for (var voxel : count.entrySet()) {
                BlockPos p = voxel.getKey();
                if (!drawn(column, p.getX(), p.getY(), p.getZ())) continue;
                drawn++;
                if (p.getY() > oy >> level && !drawn(column, p.getX(), p.getY() - 1, p.getZ()))
                    assertTrue(voxel.getValue() >= base, "level " + level + " at " + ax + " " + ay + " " + az + ": " + voxel + " stands over air");
            }
            assertTrue(drawn > 0, "the tree is gone");
        }
    }

    private static boolean drawn(FarColumn column, int x, int y, int z) {
        int row = y - column.bottom * 16;
        if (row < 0 || row >> 4 >= column.sections.size() || column.sections.get(row >> 4) == null) return false;
        return !column.sections.get(row >> 4).getBlockState(x, row & 15, z).isAir();
    }

    private static void everyAlignment(int level, int over, int base) {
        int v = 1 << level, white = 0;
        for (int ay = 0; ay < v; ay++) for (int az = 0; az < v; az++) for (int ax = 0; ax < v; ax++) {
            int ox = 12 + ax, oy = 80 + ay, oz = 12 + az;
            FarColumn column = new FarColumn();
            new Lone(cone(), true, ox, oy, oz, v, over, base).farColumn(level, 0, 0, column);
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

    @Test void nothingOfAGiantStandsOverAirAtAnyAlignment() {
        nothingStandsOverAir(1, 2, 2);
        nothingStandsOverAir(2, 4, 12);
    }

    @Test void aLoneConiferShowsAtLevelOneWhateverItsAlignment() { everyAlignment(1, 2, 2); }

    /** Forest v2's shares at level 2: four blocks over a shown voxel, twelve at a crown's foot. */
    @Test void aLoneConiferShowsAtLevelTwoWithItsSnowOnTopWhateverItsAlignment() { everyAlignment(2, 4, 12); }
}

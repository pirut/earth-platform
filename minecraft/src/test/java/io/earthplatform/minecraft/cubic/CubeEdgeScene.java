package io.earthplatform.minecraft.cubic;

import java.util.function.IntPredicate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/** A cube and the 26 round it over made-up ground, all loaded or only some, for what is at the edge of the loaded cubes. */
public final class CubeEdgeScene {
    /** The block at a place; the middle cube is 0 to 15 each way. */
    public interface Ground { BlockState at(int x, int y, int z); }

    public static final BlockState AIR = Blocks.AIR.defaultBlockState(), STONE = Blocks.STONE.defaultBlockState(), WATER = Blocks.WATER.defaultBlockState(),
            LEAVES = Blocks.OAK_LEAVES.defaultBlockState();
    private static final int HIGHEST = 80, LOWEST = -20;

    public final PalettedContainer<BlockState>[] states;
    public final int[][] tops;

    private CubeEdgeScene(PalettedContainer<BlockState>[] states, int[][] tops) { this.states = states; this.tops = tops; }

    /** {@code loaded} says which of the 27 cubes are there; a column with none of them has no sky tops, as on a client. */
    @SuppressWarnings("unchecked")
    public static CubeEdgeScene of(Ground ground, IntPredicate loaded) {
        PalettedContainer<BlockState>[] states = new PalettedContainer[27];
        int[][] tops = new int[9][];
        for (int c = 0; c < 27; c++) {
            if (!loaded.test(c)) continue;
            int ox = (c % 3 - 1) * 16, oy = (c / 9 - 1) * 16, oz = (c / 3 % 3 - 1) * 16;
            states[c] = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES);
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                states[c].getAndSetUnchecked(x, y, z, ground.at(ox + x, oy + y, oz + z));
            if (tops[c % 9] != null) continue;
            int[] column = tops[c % 9] = new int[256];
            for (int i = 0; i < 256; i++) {
                int y = HIGHEST;
                while (y > LOWEST && CubeLight.opacity(ground.at(ox + (i & 15), y, oz + (i >> 4))) == 0) y--;
                column[i] = y;
            }
        }
        return new CubeEdgeScene(states, tops);
    }

    /** Way 0 goes over every block, 1 is the fast one, 2 the one with reduced halos. */
    public CubeLight.Field light(int way) {
        return way == 2 ? CubeLight.light(states, tops, 0, true, new byte[27][]) : CubeLight.light(states, tops, 0, way == 1);
    }

    /** Still water of one depth over a flat bed at height 4. */
    public static Ground sea(int depth) { return (x, y, z) -> y <= 4 ? STONE : y <= 4 + depth ? WATER : AIR; }

    /** Water at the foot of a wall of rock that runs east and west: the sea is south of it, 6 deep. */
    public static Ground seaCliff() { return (x, y, z) -> y <= (z < 8 ? 26 : 2) ? STONE : y <= 8 ? WATER : AIR; }

    /** Flat land 12 blocks over a cave that runs east and west. */
    public static Ground cave() { return (x, y, z) -> y > 21 || y >= 3 && y < 9 && z >= 4 && z < 12 ? AIR : STONE; }

    /** A bare hillside, rising to the north. */
    public static Ground hillside() { return (x, y, z) -> y <= 8 - Math.floorDiv(z, 2) ? STONE : AIR; }

    /** Even ground whose top row is the highest of its cube, under a canopy of leaves four to eight blocks over it. */
    public static Ground canopy() { return (x, y, z) -> y <= 15 ? STONE : y >= 19 && y <= 23 ? LEAVES : AIR; }

    /** The same ground under a deck of rock that runs east and west, open to both sides. */
    public static Ground deck() { return (x, y, z) -> y <= 15 || y >= 20 && y <= 21 && z >= 4 && z < 12 ? STONE : AIR; }

    /** And under one 40 blocks up. */
    public static Ground highDeck() { return (x, y, z) -> y <= 15 || y >= 55 && y <= 56 && z >= 4 && z < 12 ? STONE : AIR; }

    /** A closed room under level ground, up to the east end of the cube. */
    public static Ground room() { return (x, y, z) -> y > 12 || x >= 6 && x < 16 && y >= 5 && y < 9 && z >= 8 && z < 12 ? AIR : STONE; }

    /** Water 6 deep over a flat bed at height 4, up to a quay of rock to the east. */
    public static Ground quay() { return (x, y, z) -> y <= (x < 16 ? 4 : 13) ? STONE : y <= 10 ? WATER : AIR; }

    /** A ledge of rock over the ground, open to the south. */
    public static Ground overhang() { return (x, y, z) -> y <= 2 || z < 10 && y >= 9 && y < 30 ? STONE : AIR; }
}

package io.earthplatform.minecraft.cubic.gen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.LeavesBlock;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The outlines forest v2 plants: a low conifer is a pointed cone, and a rainforest crown has no knob over its middle. */
class CrownOutlineTest {
    @BeforeAll
    static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** A shape's leaves as offsets from its origin. */
    private static List<BlockPos> leaves(TreeShape shape) {
        List<BlockPos> made = new ArrayList<>();
        shape.place(0, 0, 0, 0, 0L, false, 0, -64, -64, -64, 64, 128, 64, (x, z) -> -1, (x, y, z, state, kind) -> {
            if (state.getBlock() instanceof LeavesBlock) made.add(new BlockPos(x, y, z));
        });
        return made;
    }

    @Test
    void aConiferIsAPointedConeWideAtTheFootAtEveryHeight() {
        for (int height = 7; height <= 20; height++) for (long seed = 0; seed < 20; seed++) {
            var leaves = leaves(RegionalTrees.growTall(seed, height <= 9 ? RegionalTrees.Species.CONIFER_LOW : RegionalTrees.Species.CONIFER, height));
            int[] wide = new int[height];
            for (BlockPos p : leaves) {
                assertTrue(p.getY() < height, height + ": " + p);
                wide[p.getY()]++;
            }
            String told = height + " blocks, seed " + seed + ": " + java.util.Arrays.toString(wide);
            int foot = height >= 9 ? 2 : 1, widest = 0;
            for (int y = 0; y < height; y++) if (wide[y] > wide[widest]) widest = y;
            assertEquals(foot, widest, told);
            assertEquals(1, wide[height - 1], told);
            assertTrue(wide[height - 2] <= 5, told);
            for (int y = foot + 2; y < height - 2; y++) assertTrue(wide[y] <= wide[y - 2], told);
            if (height > 9) continue;
            // A low one is no post: from 7 wide at the foot it steps in through 5 and 3 to its tip.
            int[] across = new int[height];
            for (BlockPos p : leaves) across[p.getY()] = Math.max(across[p.getY()], 2 * Math.abs(p.getX()) + 1);
            assertEquals(7, across[foot], told);
            for (int y = foot + 1; y < height; y++) assertTrue(across[y] <= across[y - 1], told);
            for (int width : new int[] {5, 3, 1}) assertTrue(java.util.Arrays.stream(across).anyMatch(w -> w == width), width + " in " + told);
        }
    }

    @Test
    void aRainforestCrownIsItsHeightAndEndsInNoLoneLeaf() {
        for (var species : new RegionalTrees.Species[] {RegionalTrees.Species.TROPICAL_SMALL, RegionalTrees.Species.TROPICAL_CROWN,
                RegionalTrees.Species.TROPICAL_EMERGENT}) {
            var shapes = RegionalTrees.shapes(species, SurfaceGenerator.Tree.JUNGLE);
            int asked = species == RegionalTrees.Species.TROPICAL_SMALL ? 12 : species == RegionalTrees.Species.TROPICAL_CROWN ? 18 : 28;
            for (long seed = 0; seed < 8; seed++) assertEquals(asked, 1 + leaves(RegionalTrees.growTall(seed, species, asked))
                    .stream().mapToInt(BlockPos::getY).max().orElseThrow(), species.name());
            int offCentre = 0;
            for (TreeShape shape : shapes) {
                var leaves = leaves(shape);
                int top = leaves.stream().mapToInt(BlockPos::getY).max().orElseThrow();
                var head = leaves.stream().filter(p -> p.getY() == top).toList();
                assertTrue(head.size() >= 3, species + ": " + head);
                if (head.stream().mapToInt(BlockPos::getX).average().orElseThrow() != 0
                        && head.stream().mapToInt(BlockPos::getZ).average().orElseThrow() != 0) offCentre++;
            }
            assertTrue(offCentre * 2 >= shapes.length, species + " heads off the middle: " + offCentre + " of " + shapes.length);
        }
    }
}

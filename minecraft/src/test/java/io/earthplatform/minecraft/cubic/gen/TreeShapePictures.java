package io.earthplatform.minecraft.cubic.gen;

import io.earthplatform.minecraft.cubic.gen.RegionalTrees.Species;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Opt-in: draws side and top views of the gum, dwarf pine, southern beech and podocarp shapes beside one broadleaf oak, in flat
 * block colours (no textures or lighting), into the folder named by {@code EARTH_TREE_PICTURES}.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_TREE_PICTURES", matches = ".+")
class TreeShapePictures {
    private static final int SCALE = 6, GAP = 3;
    private static final Color SKY = new Color(0xCFE3F5), GRASS = new Color(0x7A9A4A), INK = new Color(0x202020);

    private record View(String name, Map<BlockPos, BlockState> blocks) {}

    @Test void draw() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        List<View> tall = new ArrayList<>(), low = new ArrayList<>(), south = new ArrayList<>();
        tall.add(view("oak", RegionalTrees.shapes(Species.BROADLEAF_OAK)[3]));
        // Two seeds at 24 and at 30.
        int[] eucalypts = {14, 18, 21, 24, 24, 27, 30, 30};
        for (int i = 0; i < eucalypts.length; i++)
            tall.add(view("gum " + eucalypts[i], RegionalTrees.growTall(101 + i * 7919L, Species.EUCALYPT, eucalypts[i])));
        low.add(view("oak", RegionalTrees.shapes(Species.BROADLEAF_OAK)[3]));
        for (int i = 0; i < 3; i++)
            low.add(view("mallee " + (6 + i), RegionalTrees.growTall(11 + i * 7919L, Species.MALLEE, 6 + i)));
        int[] snowGums = {5, 6, 8, 10, 12};
        for (int i = 0; i < snowGums.length; i++)
            low.add(view("snow " + snowGums[i], RegionalTrees.growTall(31 + i * 7919L, Species.SNOW_GUM, snowGums[i])));
        int[] heights = {8, 16, 23, 30};
        for (Species species : List.of(Species.SOUTHERN_BEECH, Species.PODOCARP)) for (int i = 0; i < heights.length; i++)
            south.add(view((species == Species.PODOCARP ? "podo " : "beech ") + heights[i], RegionalTrees.growTall(51 + i * 7919L, species, heights[i])));
        for (int i = 0; i < 4; i++)
            low.add(view("pine " + (i + 1), RegionalTrees.growTall(5 + i * 7919L, Species.DWARF_PINE, 2)));
        File folder = new File(System.getenv("EARTH_TREE_PICTURES"));
        folder.mkdirs();
        ImageIO.write(sheet(tall), "png", new File(folder, "eucalypts.png"));
        ImageIO.write(sheet(low), "png", new File(folder, "mallee-dwarf-pine.png"));
        ImageIO.write(sheet(south), "png", new File(folder, "beech-podocarp.png"));
    }

    private static View view(String name, TreeShape shape) {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        shape.place(0, 0, 0, 0, 1L, false, 0, -32, -8, -32, 32, 64, 32, (x, z) -> -1,
                (x, y, z, state, kind) -> blocks.put(new BlockPos(x, y, z), state));
        return new View(name, blocks);
    }

    private static Color colour(Block block) {
        if (block == Blocks.OAK_LEAVES) return new Color(0x6B8E2F);
        if (block == Blocks.BIRCH_LEAVES) return new Color(0x6E9049);
        if (block == Blocks.SPRUCE_LEAVES) return new Color(0x45684A);
        if (block == Blocks.DARK_OAK_LEAVES) return new Color(0x47702A);
        if (block == Blocks.BIRCH_FENCE) return new Color(0xF0E2B0);
        if (block == Blocks.STRIPPED_BIRCH_LOG || block == Blocks.STRIPPED_BIRCH_WOOD) return new Color(0xD3C08A);
        if (block == Blocks.ACACIA_LOG || block == Blocks.ACACIA_WOOD) return new Color(0x6A645C);
        if (block == Blocks.OAK_LOG || block == Blocks.OAK_WOOD) return new Color(0x6B5232);
        if (block == Blocks.SPRUCE_LOG) return new Color(0x3B2A16);
        return new Color(0x6B5232);
    }

    /** Side views on a shared ground line, each with its top view below. Farther blocks are drawn darker. */
    private static BufferedImage sheet(List<View> views) {
        int tallest = 0, width = GAP, deepest = 0;
        List<int[]> boxes = new ArrayList<>();
        for (View v : views) {
            var x = v.blocks().keySet().stream().mapToInt(BlockPos::getX).summaryStatistics();
            var y = v.blocks().keySet().stream().mapToInt(BlockPos::getY).summaryStatistics();
            var z = v.blocks().keySet().stream().mapToInt(BlockPos::getZ).summaryStatistics();
            int cell = Math.max(x.getMax() - x.getMin() + 1, 9);
            boxes.add(new int[] {width, cell, x.getMin() - (cell - (x.getMax() - x.getMin() + 1)) / 2, z.getMin()});
            width += cell + GAP;
            tallest = Math.max(tallest, y.getMax() + 1);
            deepest = Math.max(deepest, z.getMax() - z.getMin() + 1);
        }
        int label = 16, ground = (tallest + 1) * SCALE + label, top = ground + 2 * SCALE + label;
        BufferedImage image = new BufferedImage(width * SCALE, top + (deepest + 1) * SCALE, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(SKY);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setColor(GRASS);
        g.fillRect(0, ground, image.getWidth(), 2 * SCALE);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        g.setColor(INK);
        g.drawString("Offline drawing of the block shapes, not the game. Side views, then top views.", GAP * SCALE, 12);
        for (int i = 0; i < views.size(); i++) {
            int[] box = boxes.get(i);
            Map<BlockPos, BlockState> side = new HashMap<>(), above = new HashMap<>();
            Map<BlockPos, Integer> depth = new HashMap<>(), height = new HashMap<>();
            views.get(i).blocks().forEach((p, state) -> {
                BlockPos s = new BlockPos(p.getX(), p.getY(), 0), a = new BlockPos(p.getX(), 0, p.getZ());
                if (depth.getOrDefault(s, -99) < p.getZ()) { depth.put(s, p.getZ()); side.put(s, state); }
                if (height.getOrDefault(a, -99) < p.getY()) { height.put(a, p.getY()); above.put(a, state); }
            });
            int highest = height.values().stream().mapToInt(Integer::intValue).max().orElse(0);
            side.forEach((p, state) -> {
                int x = (box[0] + p.getX() - box[2]) * SCALE, y = ground - (p.getY() + 1) * SCALE;
                // A fence is a post a quarter as wide as a block.
                if (state.getBlock() instanceof net.minecraft.world.level.block.FenceBlock) {
                    g.setColor(colour(state.getBlock()));
                    g.fillRect(x + SCALE / 2 - 1, y, 2, SCALE);
                } else block(g, x, y, colour(state.getBlock()), 1 - 0.035 * Math.max(0, 5 - depth.get(p)));
            });
            above.forEach((p, state) -> block(g, (box[0] + p.getX() - box[2]) * SCALE, top + (p.getZ() - box[3]) * SCALE,
                    colour(state.getBlock()), 1 - 0.02 * Math.min(14, highest - height.get(p))));
            g.setColor(INK);
            g.drawString(views.get(i).name(), box[0] * SCALE, ground + 2 * SCALE + 12);
        }
        g.dispose();
        return image;
    }

    private static void block(Graphics2D g, int x, int y, Color c, double shade) {
        double s = Math.max(0.6, Math.min(1, shade));
        g.setColor(new Color((int) (c.getRed() * s), (int) (c.getGreen() * s), (int) (c.getBlue() * s)));
        g.fillRect(x, y, SCALE, SCALE);
        g.setColor(new Color((int) (c.getRed() * s * 0.82), (int) (c.getGreen() * s * 0.82), (int) (c.getBlue() * s * 0.82)));
        g.drawLine(x, y + SCALE - 1, x + SCALE - 1, y + SCALE - 1);
        g.drawLine(x + SCALE - 1, y, x + SCALE - 1, y + SCALE - 1);
    }
}

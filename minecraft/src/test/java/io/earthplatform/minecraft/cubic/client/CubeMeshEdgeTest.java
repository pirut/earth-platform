package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.earthplatform.minecraft.cubic.CubeEdgeScene;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.zoom.ZoomReducedHalo;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The sky light vanilla's own model pass writes on the sea floor's faces, out of the neighborhood a cube at the edge of the
 * loaded ones is meshed from: the bright line in the water was these faces.
 */
class CubeMeshEdgeTest {
    @BeforeAll static void bootstrap() { SurfacePacketFixtures.biomes(); }

    /** A full block's upper face and nothing else. */
    private record TopFace() implements BakedModel {
        private static final List<BakedQuad> QUAD = List.of(new BakedQuad(quad(), -1, Direction.UP, null, true));

        private static int[] quad() {
            int[] data = new int[32];
            float[][] corners = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
            for (int i = 0; i < 4; i++) {
                data[i * 8] = Float.floatToRawIntBits(corners[i][0]);
                data[i * 8 + 1] = Float.floatToRawIntBits(1);
                data[i * 8 + 2] = Float.floatToRawIntBits(corners[i][1]);
                data[i * 8 + 3] = -1;
            }
            return data;
        }

        @Override public List<BakedQuad> getQuads(BlockState state, Direction face, RandomSource random) { return face == Direction.UP ? QUAD : List.of(); }
        @Override public boolean useAmbientOcclusion() { return true; }
        @Override public boolean isGui3d() { return true; }
        @Override public boolean usesBlockLight() { return true; }
        @Override public boolean isCustomRenderer() { return false; }
        @Override public TextureAtlasSprite getParticleIcon() { return null; }
        @Override public ItemTransforms getTransforms() { return ItemTransforms.NO_TRANSFORMS; }
        @Override public ItemOverrides getOverrides() { return ItemOverrides.EMPTY; }
    }

    /** Keeps the sky light of every corner written, in sixteenths of a level. */
    private static final class SkyLight implements VertexConsumer {
        final List<Integer> corners = new ArrayList<>();
        @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setUv(float u, float v) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { corners.add(v); return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
    }

    @SuppressWarnings("unchecked")
    private static CubeMesher.Snapshot snapshot(CubeEdgeScene scene) {
        return new CubeMesher.Snapshot(0, 0, 0, 0, 0, scene.states, new PalettedContainerRO[27], scene.tops, 0, 0, 0, false, null,
                Map.of(), Map.of());
    }

    /** The sky light on the bed's faces (the bed is at height 4) along the cube from west to east, in levels. */
    private static double[] bed(CubeEdgeScene.Ground ground, IntPredicate loaded) {
        BlockAndTintGetter view = CubeMesher.view(snapshot(CubeEdgeScene.of(ground, loaded)));
        ModelBlockRenderer renderer = new ModelBlockRenderer(new BlockColors());
        double[] light = new double[16];
        for (int x = 0; x < 16; x++) {
            BlockPos pos = new BlockPos(x, 4, 8);
            SkyLight faces = new SkyLight();
            renderer.tesselateWithAO(view, new TopFace(), view.getBlockState(pos), pos, new PoseStack(), faces, true, RandomSource.create(1), 1, OverlayTexture.NO_OVERLAY);
            if (faces.corners.isEmpty()) continue; // covered
            assertEquals(4, faces.corners.size());
            light[x] = faces.corners.stream().mapToInt(i -> i).average().orElseThrow() / 16;
        }
        return light;
    }

    @Test void theSeaFloorIsAsDarkAtTheEdgeAsInTheMiddle() {
        StringBuilder wrong = new StringBuilder();
        for (int depth : new int[] {4, 8, 30}) {
            double[] all = bed(CubeEdgeScene.sea(depth), c -> true), edge = bed(CubeEdgeScene.sea(depth), c -> c % 3 != 2);
            if (!Arrays.equals(all, edge)) wrong.append("\n  sea ").append(depth).append(" deep: ").append(all[8]).append(" with everything loaded; at the edge, west to east ").append(Arrays.toString(edge));
        }
        assertEquals("", wrong.toString());
    }

    /**
     * Daylight on a wall that faces rock not loaded is for that wall: the floor that meets it reads the same places at its
     * corners, and had daylight in a closed room and by a quay.
     */
    @Test void noDaylightComesThroughTheWallAtTheEdge() {
        for (var ground : List.of(CubeEdgeScene.room(), CubeEdgeScene.quay())) {
            double[] all = bed(ground, c -> true), edge = bed(ground, c -> c != 14);
            assertArrayEquals(Arrays.copyOfRange(all, 6, 16), Arrays.copyOfRange(edge, 6, 16));
        }
    }

    /** Air over a zoom tile is known to be air, and light goes that way over a partition and round a roof. */
    @Test void emptyHalosOfAZoomTileAreAir() {
        CubeEdgeScene.Ground yard = (x, y, z) -> y <= 4 || x == 18 ? CubeEdgeScene.STONE : x == 20 && y == 15 && z == 8 ? Blocks.GLOWSTONE.defaultBlockState() : CubeEdgeScene.AIR;
        PalettedContainer<BlockState>[] states = CubeEdgeScene.of(yard, c -> c >= 9 && c < 18).states;
        int[][] tops = new int[9][256];
        for (int[] column : tops) Arrays.fill(column, 40);
        // Over the middle column lies rock, over the others nothing.
        byte[][] halo = new byte[9][];
        Arrays.fill(halo, ZoomReducedHalo.EMPTY);
        halo[4] = ZoomReducedHalo.UNIFORM_OPAQUE;
        for (boolean wall : new boolean[] {false, true}) {
            byte[][] over = wall ? halo : null;
            @SuppressWarnings("unchecked") PalettedContainerRO<Holder<Biome>>[] biomes = new PalettedContainerRO[9];
            var tile = new ZoomTileData(0, 0, 0, 0, ZoomTileData.Status.READY, Arrays.copyOfRange(states, 9, 18), biomes, tops, 0, 0, over, null);
            BlockAndTintGetter view = CubeMesher.view(ZoomPatch.snapshot(tile, 0, Vec3.ZERO, false));
            // One up, five across and one down from the lamp.
            assertEquals(8, view.getBrightness(LightLayer.BLOCK, new BlockPos(15, 15, 8)));
        }
    }

    /** The water's own surface goes on past the edge with no wall, and is lit as the rest of it. */
    @Test void theWaterHasNoWallAtTheEdge() {
        for (int depth : new int[] {4, 8}) {
            BlockAndTintGetter view = CubeMesher.view(snapshot(CubeEdgeScene.of(CubeEdgeScene.sea(depth), c -> c % 3 != 2)));
            for (int y = 5; y <= 4 + depth; y++) assertFalse(view.getFluidState(new BlockPos(16, y, 8)).isEmpty());
        }
    }

    /** Ground that is not loaded hides no face of what is, and a wall that faces it is not black. */
    @Test void rockNotLoadedHidesNoFaceAndLeavesNoBlackWall() {
        BlockAndTintGetter view = CubeMesher.view(snapshot(CubeEdgeScene.of(CubeEdgeScene.hillside(), c -> c % 3 != 2)));
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) assertTrue(view.getBlockState(new BlockPos(16, y, z)).isAir());
        BlockPos pastTheTop = new BlockPos(16, 8, 0);
        assertTrue(view.getBlockState(pastTheTop.west()).is(CubeEdgeScene.STONE.getBlock()));
        assertTrue(view.getBrightness(LightLayer.SKY, pastTheTop) >= 12);
    }
}

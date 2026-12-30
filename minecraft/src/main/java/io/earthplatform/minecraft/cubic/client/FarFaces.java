package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.platform.NativeImage;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.platform.ClientPlatform;
import io.earthplatform.minecraft.EarthPlatformMod;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.MapColor;

/**
 * How a block face looks on a far voxel: the sprite its model shows on that side, that sprite's
 * average colour, and the biome tint the model asks for. Safe on mesher threads; results are cached.
 */
final class FarFaces {
    /**
     * Sprite bounds in the block atlas, the sprite's mean colour (alpha over all pixels), the tint index (-1 none, -2 fluid),
     * whether the face is plain (no texture to show), its {@link FarTextureArray} slice index (0 = none/white), and an
     * optional second-pass overlay sprite (such as {@code grass_block_side_overlay}) with its own layer, tint index and mean ARGB.
     */
    record Face(float u0, float v0, float u1, float v1, int rgb, int tint, boolean plain,
                int layer, int overlayLayer, int overlayTint, int overlayRgb) {
        Face(float u0, float v0, float u1, float v1, int rgb, int tint) {
            this(u0, v0, u1, v1, rgb, tint, false, 0, 0, -1, 0);
        }
        Face(float u0, float v0, float u1, float v1, int rgb, int tint, boolean plain) {
            this(u0, v0, u1, v1, rgb, tint, plain, 0, 0, -1, 0);
        }
    }

    /** The plain white sprite far terrain draws untextured faces and water with (see {@link #white}). */
    static final ResourceLocation WHITE = ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, "block/far_white");
    /** Near-white vanilla sprites to stand in for {@link #WHITE} if a resource pack left it out of the block atlas. */
    private static final ResourceLocation[] WHITE_STAND_INS = {
            ResourceLocation.withDefaultNamespace("block/snow"), ResourceLocation.withDefaultNamespace("block/white_concrete")};
    /** Map colour for a block with none (glass, air-like blocks): mid grey. */
    static final int NO_MAP_COLOUR = 0x808080;
    /** Blocks already reported as having no texture far terrain can show, so each is logged once. */
    private static final Set<net.minecraft.world.level.block.Block> REPORTED = ConcurrentHashMap.newKeySet();
    private record TintKey(BlockState state, Holder<Biome> biome, int index) {}

    private final ConcurrentHashMap<BlockState, Face[]> faces = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<TintKey, Integer> tints = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<TextureAtlasSprite, Integer> averages = new ConcurrentHashMap<>();
    @Nullable private volatile FarTextureArray textureArray;
    @Nullable private volatile float[] waterSpriteBounds;
    @Nullable private volatile float[] waterSpriteMean;

    FarFaces() {}

    FarFaces(@Nullable FarTextureArray textureArray) {
        this.textureArray = textureArray;
    }

    void textureArray(@Nullable FarTextureArray textureArray) {
        this.textureArray = textureArray;
    }

    @Nullable FarTextureArray textureArray() {
        return textureArray;
    }

    /** Atlas UV bounds (u0, v0, u1, v1) of the still water sprite for world-space tiling in {@code earthplatform_water.fsh}. */
    float[] waterSpriteBounds() {
        float[] cached = waterSpriteBounds;
        if (cached != null) return cached;
        Face water = face(Blocks.WATER.defaultBlockState(), Direction.UP);
        float du = (water.u1() - water.u0()) / 32.0F, dv = (water.v1() - water.v0()) / 32.0F;
        float[] bounds = water.plain()
                ? new float[] {water.u0(), water.v0(), water.u1(), water.v1()}
                : new float[] {water.u0() + du, water.v0() + dv, water.u1() - du, water.v1() - dv};
        waterSpriteBounds = bounds;
        return bounds;
    }

    /**
     * What the water sprite averages to: its colour, which far water's vertex colours are already multiplied by, and its
     * opacity, which is near water's. A plain water face is drawn with the white sprite and vanilla's opacity.
     */
    float[] waterSpriteMean() {
        float[] cached = waterSpriteMean;
        if (cached != null) return cached;
        Face water = face(Blocks.WATER.defaultBlockState(), Direction.UP);
        int argb = water.rgb();
        float[] mean = water.plain() ? new float[] {1, 1, 1, 180 / 255.0F}
                : new float[] {(argb >> 16 & 255) / 255.0F, (argb >> 8 & 255) / 255.0F, (argb & 255) / 255.0F, (argb >>> 24) / 255.0F};
        waterSpriteMean = mean;
        return mean;
    }

    /** Forgets everything worked out from the block atlas and the colour maps, after a resource reload. */
    void clear() {
        faces.clear();
        tints.clear();
        averages.clear();
        waterSpriteBounds = null;
        waterSpriteMean = null;
        FarTextureArray array = this.textureArray;
        if (array != null) array.clear();
    }

    Face face(BlockState state, Direction direction) {
        Face[] cached = faces.get(state);
        if (cached == null) cached = faces.computeIfAbsent(state, this::bake);
        return cached[direction.get3DDataValue()];
    }

    /** The RGB multiplier the block's colour handler gives this face in a biome; white when untinted. */
    int tint(BlockState state, Holder<Biome> biome, Face face) {
        return tintIndex(state, biome, face.tint);
    }

    /** The RGB multiplier for a face's optional second-pass overlay sprite (e.g. grass block side overlay). */
    int overlayTint(BlockState state, Holder<Biome> biome, Face face) {
        return tintIndex(state, biome, face.overlayTint);
    }

    private int tintIndex(BlockState state, Holder<Biome> biome, int index) {
        if (index == -1) return 0xFFFFFF;
        TintKey lookup = new TintKey(state, biome, index);
        Integer cached = tints.get(lookup);
        if (cached != null) return cached;
        return tints.computeIfAbsent(lookup, key -> {
            BiomeView view = new BiomeView(biome);
            int color = key.index == -2
                    ? ClientPlatform.INSTANCE.fluidTint(state.getFluidState(), view, BlockPos.ZERO)
                    : Minecraft.getInstance().getBlockColors().getColor(state, view, BlockPos.ZERO, key.index);
            return color == -1 ? 0xFFFFFF : color & 0xFFFFFF;
        });
    }

    /**
     * Works out a block's six faces. A face never shows Minecraft's missing texture (magenta and black, a purple
     * haze far off): a model that has none of its own for a side (a mod's block with no model, a resource pack
     * that leaves a texture out, a modded fluid with no still texture) or a sprite from another atlas gives way
     * to the particle texture, and failing that to the block's map colour, drawn plain.
     */
    private Face[] bake(BlockState state) {
        Face[] baked = new Face[6];
        try {
            FluidState fluid = state.getFluidState();
            if (!fluid.isEmpty() && state.getRenderShape() != RenderShape.MODEL) {
                TextureAtlasSprite still = ClientPlatform.INSTANCE.fluidStill(fluid, new BiomeView(null), BlockPos.ZERO);
                Face face = !usable(still) ? plain(state)
                        : fluid.getType().isSame(Fluids.WATER) ? water(still) : face(still, -2);
                java.util.Arrays.fill(baked, face);
                return baked;
            }
            BakedModel model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
            RandomSource random = RandomSource.create();
            TextureAtlasSprite particle = null;
            for (Direction direction : Direction.values()) {
                random.setSeed(42L);
                List<BakedQuad> quads = ClientPlatform.INSTANCE.quads(model, state, direction, random, null, null);
                BakedQuad primary = firstUsable(quads, null);
                BakedQuad overlay = primary != null ? overlayQuad(quads, null, primary) : null;
                if (primary == null) {
                    random.setSeed(42L);
                    quads = ClientPlatform.INSTANCE.quads(model, state, null, random, null, null);
                    primary = firstUsable(quads, direction);
                    if (primary != null) overlay = overlayQuad(quads, direction, primary);
                }
                if (primary != null) {
                    // For two-pass faces (such as grass_block_side + grass_block_side_overlay), keep the untinted base
                    // sprite as primary and the tinted cutout sprite as overlay so shader compositing tints only the overlay.
                    if (overlay != null && primary.isTinted() && !overlay.isTinted()) {
                        BakedQuad swap = primary;
                        primary = overlay;
                        overlay = swap;
                    }
                    baked[direction.get3DDataValue()] = face(
                            primary.getSprite(), primary.isTinted() ? primary.getTintIndex() : -1,
                            overlay == null ? null : overlay.getSprite(),
                            overlay != null && overlay.isTinted() ? overlay.getTintIndex() : -1);
                    continue;
                }
                if (particle == null) particle = ClientPlatform.INSTANCE.particleIcon(model);
                baked[direction.get3DDataValue()] = usable(particle) ? face(particle, -1) : plain(state);
            }
        } catch (RuntimeException broken) {
            // A model that throws when asked without a world (some mods' do) would fail every far mesh it is in.
            report(state, broken);
            java.util.Arrays.fill(baked, plain(state));
        }
        return baked;
    }

    /** The first quad facing {@code direction} (any, if null) whose sprite far terrain can show. */
    @Nullable private static BakedQuad firstUsable(List<BakedQuad> quads, @Nullable Direction direction) {
        for (BakedQuad quad : quads)
            if ((direction == null || quad.getDirection() == direction) && usable(quad.getSprite())) return quad;
        return null;
    }

    /**
     * A second distinct-sprite quad facing {@code direction} (e.g. {@code grass_block_side_overlay}), preferring a
     * tinted quad when {@code primary} is untinted (or untinted when {@code primary} is tinted).
     */
    @Nullable private static BakedQuad overlayQuad(List<BakedQuad> quads, @Nullable Direction direction, BakedQuad primary) {
        BakedQuad fallback = null;
        TextureAtlasSprite baseSprite = primary.getSprite();
        for (BakedQuad quad : quads) {
            if (quad == primary) continue;
            if (direction != null && quad.getDirection() != direction) continue;
            TextureAtlasSprite sprite = quad.getSprite();
            if (!usable(sprite) || sprite.equals(baseSprite)) continue;
            if (quad.isTinted() != primary.isTinted()) return quad;
            if (fallback == null) fallback = quad;
        }
        return fallback;
    }

    /** Whether far terrain can draw a sprite: it is on the block atlas, which far terrain samples, and is not the missing texture. */
    static boolean usable(@Nullable TextureAtlasSprite sprite) {
        return sprite != null && usable(sprite.atlasLocation(), sprite.contents().name());
    }

    static boolean usable(ResourceLocation atlas, ResourceLocation name) {
        return InventoryMenu.BLOCK_ATLAS.equals(atlas) && !MissingTextureAtlasSprite.getLocation().equals(name);
    }

    /** A face with no texture: the block's map colour on the white sprite. */
    private Face plain(BlockState state) {
        report(state, null);
        float[] white = white();
        return new Face(white[0], white[1], white[2], white[3], 0xFF000000 | mapColour(state), -1, true);
    }

    /** The block's colour on maps, as RGB; mid grey for blocks maps leave out. */
    static int mapColour(BlockState state) {
        try {
            MapColor colour = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            return colour == null || colour == MapColor.NONE ? NO_MAP_COLOUR : colour.col & 0xFFFFFF;
        } catch (RuntimeException unknown) {
            return NO_MAP_COLOUR;
        }
    }

    private static void report(BlockState state, @Nullable RuntimeException failure) {
        if (!REPORTED.add(state.getBlock())) return;
        if (failure == null) EarthPlatformMod.LOGGER.warn("Far terrain: {} has no texture it can show, drawing it in its map colour", state);
        else EarthPlatformMod.LOGGER.warn("Far terrain: the model of {} failed, drawing it in its map colour", state, failure);
    }

    /**
     * The middle two texels of the plain white sprite (u0, v0, u1, v1). The span is kept, not collapsed to a
     * point, as shader packs derive surface tangents from it. Should a resource pack leave the white sprite out
     * of the block atlas, a near-white vanilla one stands in, never the missing texture.
     */
    static float[] white() {
        TextureAtlasSprite white = sprite(WHITE);
        for (int i = 0; !usable(white) && i < WHITE_STAND_INS.length; i++) white = sprite(WHITE_STAND_INS[i]);
        float du = (white.getU1() - white.getU0()) / 16.0F, dv = (white.getV1() - white.getV0()) / 16.0F;
        float u = (white.getU0() + white.getU1()) / 2, v = (white.getV0() + white.getV1()) / 2;
        return new float[] {u - du, v - dv, u + du, v + dv};
    }

    private Face face(TextureAtlasSprite sprite, int tint) {
        return face(sprite, tint, null, -1);
    }

    private Face face(TextureAtlasSprite sprite, int tint, @Nullable TextureAtlasSprite overlay, int overlayTint) {
        FarTextureArray array = this.textureArray;
        int layer = array != null ? array.register(sprite) : 0;
        int overlayLayer = overlay != null && array != null ? array.register(overlay) : 0;
        int overlayRgb = overlay != null ? average(overlay) : 0;
        return new Face(sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1(),
                average(sprite), tint, false, layer, overlayLayer, overlay != null ? overlayTint : -1, overlayRgb);
    }

    /** The still water face: its colour is the {@link #waterMean}, which the shader is told as the sprite's mean. */
    private Face water(TextureAtlasSprite still) {
        Face face = face(still, -2);
        int argb;
        try {
            NativeImage image = ClientPlatform.INSTANCE.originalImage(still.contents());
            argb = waterMean(image::getPixelRGBA, still.contents().width(), still.contents().height());
        } catch (RuntimeException unreadable) {
            return face;
        }
        return new Face(face.u0(), face.v0(), face.u1(), face.v1(), argb, face.tint(), false, face.layer(), 0, -1, 0);
    }

    static TextureAtlasSprite sprite(ResourceLocation name) {
        return Minecraft.getInstance().getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS).getSprite(name);
    }

    /** Mean ARGB of a sprite's first frame (see {@link #mean}). */
    private int average(TextureAtlasSprite sprite) {
        return averages.computeIfAbsent(sprite, unused -> {
            try {
                NativeImage image = ClientPlatform.INSTANCE.originalImage(sprite.contents());
                return mean(image::getPixelRGBA, sprite.contents().width(), sprite.contents().height());
            } catch (RuntimeException unreadable) {
                return 0xFF808080;
            }
        });
    }

    /** Mean ARGB of pixels read as ABGR: colour over the mostly opaque pixels, alpha over all of them. */
    static int mean(java.util.function.IntBinaryOperator pixel, int width, int height) {
        return mean(pixel, width, height, false);
    }

    /**
     * {@link #mean} for a water sprite. Where most of what shows is more than half clear, as a resource pack's clear
     * water is, each pixel's colour counts by its opacity instead: left out, such a sprite's colour came out white.
     * Other sprites keep the plain mean: a soft-edged cutout's colour is that of its opaque pixels.
     */
    static int waterMean(java.util.function.IntBinaryOperator pixel, int width, int height) {
        return mean(pixel, width, height, true);
    }

    private static int mean(java.util.function.IntBinaryOperator pixel, int width, int height, boolean water) {
        long r = 0, g = 0, b = 0, n = 0, a = 0, clear = 0, byR = 0, byG = 0, byB = 0;
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int abgr = pixel.applyAsInt(x, y), opacity = abgr >>> 24;
            a += opacity;
            byR += (long) (abgr & 255) * opacity; byG += (long) (abgr >> 8 & 255) * opacity; byB += (long) (abgr >> 16 & 255) * opacity;
            if (opacity < 128) {
                if (opacity > 0) clear++;
                continue;
            }
            r += abgr & 255; g += abgr >> 8 & 255; b += abgr >> 16 & 255; n++;
        }
        int alpha = (int) (a / Math.max(1, (long) width * height)) << 24;
        if (water && clear > n) { r = byR; g = byG; b = byB; n = a; }
        return n == 0 ? alpha | 0xFFFFFF : alpha | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
    }

    /** A one-biome world for block colour handlers: every position tints as that biome. */
    private record BiomeView(@Nullable Holder<Biome> biome) implements BlockAndTintGetter {
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            return biome == null ? 0xFFFFFF : resolver.getColor(biome.value(), pos.getX(), pos.getZ());
        }
        @Override public float getShade(Direction direction, boolean shade) { return 1.0F; }
        @Override public LevelLightEngine getLightEngine() { return Minecraft.getInstance().level.getLightEngine(); }
        @Override @Nullable public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return Blocks.AIR.defaultBlockState(); }
        @Override public FluidState getFluidState(BlockPos pos) { return Blocks.AIR.defaultBlockState().getFluidState(); }
        @Override public int getHeight() { return CubeWorld.MAX_Y - CubeWorld.MIN_Y + 1; }
        @Override public int getMinBuildHeight() { return CubeWorld.MIN_Y; }
    }
}

package io.earthplatform.minecraft.cubic.play.client;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.mixin.EarthWeightedModelMixin;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedEntry;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Green slopes: in Earth worlds the sides of grass, podzol and mycelium wear the block's own top texture, and snow where
 * snow lies on them, so a slope of one-block steps is not crossed by brown lines of dirt.
 *
 * <p>Near blocks (our mesher, vanilla's and Sodium's) and far terrain ({@code FarFaces}) all take a block's faces from the
 * game's one table of block models. So the few models are changed there as an Earth level opens, before anything of it is
 * meshed, and put back as it closes: near and far agree, other worlds never see them, and no frame or mesh does anything
 * more. A side is one face instead of vanilla's two (dirt, and the tinted overlay over it).
 *
 * <p>A block whose model or block state file comes from a resource pack or another mod is left to it. Packs that only
 * change textures keep the effect, with their own top texture.
 *
 * <p>Everything here runs on the render thread.
 */
public final class GreenSlopes {
    static final List<Block> BLOCKS = List.of(Blocks.GRASS_BLOCK, Blocks.PODZOL, Blocks.MYCELIUM);
    /** Ints a vertex of a baked quad takes, and where its texture coordinates lie among them. */
    private static final int VERTEX = 8, U = 4, V = 5;

    /** The game's table of block models, as last loaded. */
    @Nullable private static Map<BlockState, BakedModel> models;
    /** The game's own models of the states changed in {@link #models}; empty while none is. */
    private static Map<BlockState, BakedModel> own = Map.of();
    private static boolean earth;
    /** The setting as the terrain on screen was made with. */
    private static boolean chosen;

    private GreenSlopes() {}

    /** A resource load filled the table of block models anew. */
    public static void modelsLoaded(Map<BlockState, BakedModel> loaded) {
        models = loaded;
        own = Map.of();
        update();
    }

    /** The client is about to show this level, or none. */
    public static void levelChanges(@Nullable ClientLevel level) {
        earth = level != null && Cubic.isCubic(level.dimension());
        update();
    }

    /**
     * The setting changed while on the Earth: loads the resources again, which is how the game itself takes up a change
     * to block models, and meshes everything near and far again. Elsewhere the next Earth level takes it up.
     */
    static void tick() {
        if (!earth || on() == chosen) return;
        chosen = on();
        Minecraft.getInstance().reloadResourcePacks();
    }

    private static boolean on() { return EarthConfig.CLIENT_SPEC.isLoaded() && EarthConfig.GREEN_SLOPES.get(); }

    private static void update() {
        chosen = on();
        boolean wanted = earth && chosen;
        if (models == null || wanted != own.isEmpty()) return;
        try {
            if (wanted) {
                ResourceManager resources = Minecraft.getInstance().getResourceManager();
                own = wear(models, state -> vanilla(resources, state), model -> ((EarthWeightedModelMixin) model).earthplatform$choices());
                EarthPlatformMod.LOGGER.info("Green slopes: {} of {} grass, podzol and mycelium states show their top on their sides; a resource pack or mod draws the rest",
                        own.size(), BLOCKS.size() * 2);
            } else {
                models.putAll(own);
                own = Map.of();
            }
        } catch (RuntimeException unusual) {
            // Another mod's own table of models may not take ours. Brown steps are no reason to stop the game.
            EarthPlatformMod.LOGGER.warn("Green slopes: the block models could not be changed", unusual);
        }
    }

    /**
     * Puts the green models in the table and returns the ones they replaced. Only values of keys already there change, so
     * a mesher thread reading the table meanwhile gets the one model or the other.
     */
    static Map<BlockState, BakedModel> wear(Map<BlockState, BakedModel> models, Predicate<BlockState> ours,
                                            Function<WeightedBakedModel, List<WeightedEntry.Wrapper<BakedModel>>> choices) {
        BakedQuad snow = face(models.get(Blocks.SNOW_BLOCK.defaultBlockState()), Direction.UP);
        Map<BlockState, BakedModel> green = new IdentityHashMap<>(), replaced = new IdentityHashMap<>();
        for (Block block : BLOCKS) for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            boolean snowy = state.getValue(SnowyDirtBlock.SNOWY);
            BakedModel model = models.get(state);
            if (model == null || snowy && snow == null || !ours.test(state)) continue;
            BakedModel made = green(model, snowy ? snow : null, choices);
            if (made == null) continue;
            green.put(state, made);
            replaced.put(state, model);
        }
        models.putAll(green);
        return replaced;
    }

    /** The model with its sides wearing {@code cover}'s texture, or its own top's; null for a model of a kind or shape we don't know. */
    @Nullable static BakedModel green(BakedModel model, @Nullable BakedQuad cover, Function<WeightedBakedModel, List<WeightedEntry.Wrapper<BakedModel>>> choices) {
        if (model.getClass() == SimpleBakedModel.class) return green((SimpleBakedModel) model, cover);
        if (model.getClass() != WeightedBakedModel.class) return null;
        // The same weights in the same order, so every block keeps the turn it had.
        List<WeightedEntry.Wrapper<BakedModel>> made = new ArrayList<>();
        for (var choice : choices.apply((WeightedBakedModel) model)) {
            BakedModel green = green(choice.data(), cover, choices);
            if (green == null) return null;
            made.add(WeightedEntry.wrap(green, choice.weight().asInt()));
        }
        return new WeightedBakedModel(made);
    }

    @Nullable private static BakedModel green(SimpleBakedModel model, @Nullable BakedQuad cover) {
        BakedQuad top = cover != null ? cover : face(model, Direction.UP);
        if (top == null || !quads(model, null).isEmpty()) return null;
        Map<Direction, List<BakedQuad>> faces = new EnumMap<>(Direction.class);
        for (Direction direction : Direction.values()) {
            List<BakedQuad> quads = quads(model, direction);
            if (direction.getAxis().isHorizontal()) {
                if (quads.isEmpty() || quads.getFirst().getVertices().length != 4 * VERTEX) return null;
                quads = List.of(dressed(quads.getFirst(), top));
            }
            faces.put(direction, quads);
        }
        return new SimpleBakedModel(List.of(), faces, model.useAmbientOcclusion(), model.usesBlockLight(), model.isGui3d(),
                model.getParticleIcon(), model.getTransforms(), model.getOverrides());
    }

    /** A side's quad with the texture and tint of another, each corner at the same place of the texture as before. */
    private static BakedQuad dressed(BakedQuad side, BakedQuad cover) {
        TextureAtlasSprite from = side.getSprite(), to = cover.getSprite();
        int[] vertices = side.getVertices().clone();
        for (int at = 0; at < vertices.length; at += VERTEX) {
            vertices[at + U] = Float.floatToRawIntBits(to.getU(from.getUOffset(Float.intBitsToFloat(vertices[at + U]))));
            vertices[at + V] = Float.floatToRawIntBits(to.getV(from.getVOffset(Float.intBitsToFloat(vertices[at + V]))));
        }
        return new BakedQuad(vertices, cover.getTintIndex(), side.getDirection(), to, side.isShade());
    }

    @Nullable private static BakedQuad face(@Nullable BakedModel model, Direction direction) {
        // Another mod's kind of model may want to know where it stands before it says what it shows.
        List<BakedQuad> quads = model == null || model.getClass() != SimpleBakedModel.class ? List.of() : quads(model, direction);
        return quads.isEmpty() ? null : quads.getFirst();
    }

    private static List<BakedQuad> quads(BakedModel model, @Nullable Direction direction) {
        return model.getQuads(null, direction, RandomSource.create(42L));
    }

    /** Whether the game's own files say how a state looks, with no resource pack or mod over them. */
    static boolean vanilla(ResourceManager resources, BlockState state) {
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return vanilla(resources, "blockstates/" + name + ".json")
                && vanilla(resources, "models/block/" + (state.getValue(SnowyDirtBlock.SNOWY) ? "grass_block_snow" : name) + ".json");
    }

    private static boolean vanilla(ResourceManager resources, String path) {
        List<Resource> stack = resources.getResourceStack(ResourceLocation.withDefaultNamespace(path));
        return !stack.isEmpty() && stack.stream().allMatch(resource -> "vanilla".equals(resource.sourcePackId()));
    }
}

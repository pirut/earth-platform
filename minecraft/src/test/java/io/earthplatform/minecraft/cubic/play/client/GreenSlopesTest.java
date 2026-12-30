package io.earthplatform.minecraft.cubic.play.client;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.platform.NativeImage;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.BlockModelRotation;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedEntry;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Slopes of grass are green and not lined with dirt, on the game's own models, baked as the game bakes them. */
class GreenSlopesTest {
    private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
    private final Map<ResourceLocation, TextureAtlasSprite> sprites = new HashMap<>();
    private final List<SpriteContents> images = new ArrayList<>();
    private final Map<BlockState, BakedModel> models = new IdentityHashMap<>();

    @BeforeEach void bakeTheGamesOwnModels() {
        for (Block block : GreenSlopes.BLOCKS) {
            String name = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getPath();
            models.put(state(block, false), turned("block/" + name));
            models.put(state(block, true), baked("block/grass_block_snow", BlockModelRotation.X0_Y0));
        }
        for (Block block : List.of(Blocks.SNOW_BLOCK, Blocks.DIRT))
            models.put(block.defaultBlockState(), baked("block/" + (block == Blocks.DIRT ? "dirt" : "snow_block"), BlockModelRotation.X0_Y0));
    }

    @AfterEach void freeTheImages() { images.forEach(SpriteContents::close); }

    @Test void vanillaDrawsDirtOnTheSidesOfGrass() {
        assertEquals(List.of("block/grass_block_side", "block/grass_block_side_overlay"),
                names(models.get(state(Blocks.GRASS_BLOCK, false)), Direction.NORTH), "the brown lines this is about");
    }

    @Test void everySideWearsTheTopAndNothingElseChanges() {
        Map<BlockState, BakedModel> before = new IdentityHashMap<>(models);
        assertEquals(6, wear(state -> true).size());
        for (Block block : GreenSlopes.BLOCKS) {
            BlockState state = state(block, false);
            BakedModel was = before.get(state), now = models.get(state);
            for (long seed = 0; seed < 32; seed++) {
                BakedQuad top = quads(was, Direction.UP, seed).getFirst();
                for (Direction side : SIDES) {
                    List<BakedQuad> quads = quads(now, side, seed);
                    assertEquals(1, quads.size(), "one face where vanilla's grass has two");
                    assertSame(top.getSprite(), quads.getFirst().getSprite());
                    assertEquals(top.getTintIndex(), quads.getFirst().getTintIndex(), "grass sides take the biome's green as the top does");
                    assertEquals(side, quads.getFirst().getDirection());
                    assertTrue(quads.getFirst().isShade(), "a step still shows, as a darker green");
                }
                // The same turn of the top at every place, and the same dirt below.
                assertEquals(quads(was, Direction.UP, seed), quads(now, Direction.UP, seed));
                assertEquals(quads(was, Direction.DOWN, seed), quads(now, Direction.DOWN, seed));
            }
            assertSame(was.getParticleIcon(), now.getParticleIcon());
            assertEquals(was.useAmbientOcclusion(), now.useAmbientOcclusion());
        }
        assertEquals(0, quads(models.get(state(Blocks.GRASS_BLOCK, false)), Direction.NORTH, 1).getFirst().getTintIndex());
        assertSame(before.get(Blocks.DIRT.defaultBlockState()), models.get(Blocks.DIRT.defaultBlockState()));
    }

    @Test void underSnowTheSidesAreSnow() {
        wear(state -> true);
        for (Block block : GreenSlopes.BLOCKS) for (Direction side : SIDES) {
            BakedModel model = models.get(state(block, true));
            assertEquals(List.of("block/snow"), names(model, side));
            assertFalse(quads(model, side, 1).getFirst().isTinted(), "snow is not green");
            assertEquals(List.of("block/grass_block_top"), names(model, Direction.UP));
        }
    }

    @Test void theTextureLiesOnTheSideAsTheOldOneDid() {
        BakedQuad was = quads(models.get(state(Blocks.GRASS_BLOCK, false)), Direction.WEST, 5).getFirst();
        wear(state -> true);
        BakedQuad now = quads(models.get(state(Blocks.GRASS_BLOCK, false)), Direction.WEST, 5).getFirst();
        TextureAtlasSprite from = was.getSprite(), to = now.getSprite();
        assertNotSame(from, to);
        for (int at = 0; at < 32; at++) {
            int a = was.getVertices()[at], b = now.getVertices()[at];
            if (at % 8 == 4) assertEquals(from.getUOffset(Float.intBitsToFloat(a)), to.getUOffset(Float.intBitsToFloat(b)), 1e-4F);
            else if (at % 8 == 5) assertEquals(from.getVOffset(Float.intBitsToFloat(a)), to.getVOffset(Float.intBitsToFloat(b)), 1e-4F);
            else assertEquals(a, b, "corners, colour and normal stay");
        }
    }

    @Test void theOldModelsGoBackWhole() {
        Map<BlockState, BakedModel> before = new IdentityHashMap<>(models);
        Map<BlockState, BakedModel> own = wear(state -> true);
        assertNotEquals(before, models);
        models.putAll(own);
        assertEquals(before, models, "other worlds have the game's own models");
    }

    @Test void theNearMesherStillSkipsBuriedGrass() {
        // CubeMesher leaves out buried blocks only for these two very classes.
        wear(state -> true);
        for (Block block : GreenSlopes.BLOCKS) {
            assertSame(WeightedBakedModel.class, models.get(state(block, false)).getClass());
            assertSame(SimpleBakedModel.class, models.get(state(block, true)).getClass());
        }
    }

    /** Far terrain picks a side's sprite and its overlay from the same model, with these two. */
    @Test void farTerrainTakesTheSameGreenSide() throws Exception {
        assertEquals(List.of("block/grass_block_side", "block/grass_block_side_overlay"), farSide(models.get(state(Blocks.GRASS_BLOCK, false))));
        wear(state -> true);
        assertEquals(List.of("block/grass_block_top"), farSide(models.get(state(Blocks.GRASS_BLOCK, false))));
        assertEquals(List.of("block/snow"), farSide(models.get(state(Blocks.GRASS_BLOCK, true))));
    }

    @Test void modelsOfAPackOrAModStay() {
        BakedModel grass = models.get(state(Blocks.GRASS_BLOCK, false));
        assertEquals(5, wear(state -> state != state(Blocks.GRASS_BLOCK, false)).size());
        assertSame(grass, models.get(state(Blocks.GRASS_BLOCK, false)));

        // A mod's own kind of model, and a table without snow.
        BakedModel strange = (BakedModel) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {BakedModel.class},
                (proxy, method, args) -> { throw new AssertionError("asked a mod's model for " + method.getName()); });
        assertNull(GreenSlopes.green(strange, null, GreenSlopesTest::choices));
        models.put(Blocks.SNOW_BLOCK.defaultBlockState(), strange);
        assertDoesNotThrow(() -> wear(state -> true));
    }

    @Test void aPacksModelOrBlockStateWinsAndItsTexturesDoNot() {
        BlockState grass = state(Blocks.GRASS_BLOCK, false), snowy = state(Blocks.GRASS_BLOCK, true), podzol = state(Blocks.PODZOL, false);
        ResourceManager plain = resources(Map.of());
        assertTrue(GreenSlopes.vanilla(plain, grass) && GreenSlopes.vanilla(plain, snowy) && GreenSlopes.vanilla(plain, podzol));

        ResourceManager model = resources(Map.of("models/block/grass_block.json", "file/bushy.zip"));
        assertFalse(GreenSlopes.vanilla(model, grass));
        assertTrue(GreenSlopes.vanilla(model, snowy) && GreenSlopes.vanilla(model, podzol));

        ResourceManager states = resources(Map.of("blockstates/grass_block.json", "mod_resources"));
        assertFalse(GreenSlopes.vanilla(states, grass) || GreenSlopes.vanilla(states, snowy));
        assertFalse(GreenSlopes.vanilla(resources(Map.of("models/block/grass_block_snow.json", "file/bushy.zip")), snowy));

        assertTrue(GreenSlopes.vanilla(resources(Map.of("textures/block/grass_block_side.png", "file/faithful.zip")), grass));
    }

    @Test void itIsOnUnlessThePlayerSaysNot() { assertTrue(EarthConfig.GREEN_SLOPES.getDefault()); }

    /** The level's mixin is required and would stop the game; the table's is not, and would do nothing without a word. */
    @Test void theGameStillHasThePlacesTheMixinsHook() throws Exception {
        assertEquals(void.class, BlockModelShaper.class.getDeclaredMethod("replaceCache", Map.class).getReturnType());
        assertEquals(void.class, Minecraft.class.getDeclaredMethod("updateLevelInEngines", ClientLevel.class).getReturnType());
        assertEquals(List.class, WeightedBakedModel.class.getDeclaredField("list").getType());
        try (var in = getClass().getResourceAsStream("/earthplatform.cubic.mixins.json")) {
            String listed = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            String client = listed.substring(listed.indexOf("\"client\""));
            for (String mixin : List.of("EarthGrassLevelMixin", "EarthGrassModelsMixin", "EarthWeightedModelMixin"))
                assertTrue(client.contains('"' + mixin + '"'), mixin + " belongs to the client alone, so a dedicated server never loads it");
        }
    }

    // ---------------------------------------------------------------------------------------------

    private Map<BlockState, BakedModel> wear(java.util.function.Predicate<BlockState> ours) { return GreenSlopes.wear(models, ours, GreenSlopesTest::choices); }

    @SuppressWarnings("unchecked")
    private static List<WeightedEntry.Wrapper<BakedModel>> choices(WeightedBakedModel model) {
        try {
            var list = WeightedBakedModel.class.getDeclaredField("list");
            list.setAccessible(true);
            return (List<WeightedEntry.Wrapper<BakedModel>>) list.get(model);
        } catch (ReflectiveOperationException changed) {
            throw new AssertionError(changed);
        }
    }

    private static List<String> farSide(BakedModel model) throws Exception {
        Class<?> faces = Class.forName("io.earthplatform.minecraft.cubic.client.FarFaces");
        var first = faces.getDeclaredMethod("firstUsable", List.class, Direction.class);
        var second = faces.getDeclaredMethod("overlayQuad", List.class, Direction.class, BakedQuad.class);
        first.setAccessible(true);
        second.setAccessible(true);
        List<BakedQuad> quads = quads(model, Direction.NORTH, 42);
        BakedQuad primary = (BakedQuad) first.invoke(null, quads, null), overlay = (BakedQuad) second.invoke(null, quads, null, primary);
        return Stream.of(primary, overlay).filter(java.util.Objects::nonNull).map(GreenSlopesTest::name).toList();
    }

    private static BlockState state(Block block, boolean snowy) { return block.defaultBlockState().setValue(SnowyDirtBlock.SNOWY, snowy); }

    private static List<BakedQuad> quads(BakedModel model, Direction side, long seed) { return model.getQuads(null, side, RandomSource.create(seed)); }

    private static List<String> names(BakedModel model, Direction side) { return quads(model, side, 1).stream().map(GreenSlopesTest::name).toList(); }

    private static String name(BakedQuad quad) { return quad.getSprite().contents().name().getPath(); }

    private BakedModel turned(String model) {
        return new WeightedBakedModel(Stream.of(BlockModelRotation.X0_Y0, BlockModelRotation.X0_Y90, BlockModelRotation.X0_Y180, BlockModelRotation.X0_Y270)
                .map(turn -> WeightedEntry.wrap(baked(model, turn), 1)).toList());
    }

    private BakedModel baked(String name, BlockModelRotation turn) {
        BlockModel model = read(ResourceLocation.withDefaultNamespace(name));
        model.resolveParents(GreenSlopesTest::read);
        return model.bake(null, model, material -> sprite(material.texture()), turn, true);
    }

    private static BlockModel read(ResourceLocation name) {
        String path = "/assets/" + name.getNamespace() + "/models/" + name.getPath() + ".json";
        var in = Blocks.class.getResourceAsStream(path);
        assertNotNull(in, path);
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return BlockModel.fromStream(reader);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /** A 16 by 16 sprite at a place of its own in a 256 by 256 atlas. */
    private TextureAtlasSprite sprite(ResourceLocation name) {
        return sprites.computeIfAbsent(name, key -> {
            SpriteContents contents = new SpriteContents(key, new FrameSize(16, 16), new NativeImage(16, 16, true), ResourceMetadata.EMPTY);
            images.add(contents);
            int place = images.size();
            return new TextureAtlasSprite(InventoryMenu.BLOCK_ATLAS, contents, 256, 256, place % 16 * 16, place / 16 * 16) {};
        });
    }

    /** The game's own files, with the given ones also in a pack above. */
    private static ResourceManager resources(Map<String, String> above) {
        return new ResourceManager() {
            @Override public List<Resource> getResourceStack(ResourceLocation path) {
                return Stream.of("vanilla", above.getOrDefault(path.getPath(), "")).filter(pack -> !pack.isEmpty()).map(GreenSlopesTest::in).toList();
            }
            @Override public Optional<Resource> getResource(ResourceLocation path) { return Optional.of(getResourceStack(path).getLast()); }
            @Override public Set<String> getNamespaces() { return Set.of("minecraft"); }
            @Override public Map<ResourceLocation, Resource> listResources(String path, java.util.function.Predicate<ResourceLocation> filter) { return Map.of(); }
            @Override public Map<ResourceLocation, List<Resource>> listResourceStacks(String path, java.util.function.Predicate<ResourceLocation> filter) { return Map.of(); }
            @Override public Stream<PackResources> listPacks() { return Stream.empty(); }
        };
    }

    private static Resource in(String pack) {
        var info = new PackLocationInfo(pack, net.minecraft.network.chat.Component.literal(pack), PackSource.DEFAULT, Optional.empty());
        PackResources resources = (PackResources) java.lang.reflect.Proxy.newProxyInstance(GreenSlopesTest.class.getClassLoader(), new Class<?>[] {PackResources.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "location" -> info;
                    case "packId" -> pack;
                    default -> throw new AssertionError(method.getName());
                });
        return new Resource(resources, () -> { throw new java.io.IOException("not read"); });
    }
}

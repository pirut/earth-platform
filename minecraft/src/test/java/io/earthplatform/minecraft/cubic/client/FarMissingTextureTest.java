package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.Map;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.Test;

/**
 * Far terrain never draws Minecraft's missing texture (#308, the magenta and black checker that reads as
 * purple far off): a face with nothing to show is plain, in the block's map colour, at every level.
 */
class FarMissingTextureTest {
    @Test void theMissingTextureAndOtherAtlasesAreNotUsable() {
        assertTrue(FarFaces.usable(InventoryMenu.BLOCK_ATLAS, ResourceLocation.withDefaultNamespace("block/stone")));
        assertFalse(FarFaces.usable(InventoryMenu.BLOCK_ATLAS, MissingTextureAtlasSprite.getLocation()),
                "the missing texture is never drawn on far terrain");
        assertFalse(FarFaces.usable(ResourceLocation.withDefaultNamespace("textures/atlas/signs.png"), ResourceLocation.withDefaultNamespace("entity/signs/oak")),
                "far terrain samples only the block atlas, so a sprite from another one would show the wrong texture");
        assertFalse(FarFaces.usable(null));
    }

    @Test void plainFacesTakeTheBlocksMapColour() {
        assertEquals(MapColor.GRASS.col, FarFaces.mapColour(Blocks.GRASS_BLOCK.defaultBlockState()));
        assertEquals(MapColor.STONE.col, FarFaces.mapColour(Blocks.STONE.defaultBlockState()));
        assertEquals(FarFaces.NO_MAP_COLOUR, FarFaces.mapColour(Blocks.AIR.defaultBlockState()), "a block maps leave out is mid grey, not black");
    }

    @Test void aPlainFaceIsNeverTexturedAndGainsItsTextureOnAReload() throws Exception {
        BlockState broken = Blocks.STONE.defaultBlockState(), fine = Blocks.DIRT.defaultBlockState();
        FarFaces faces = new FarFaces();
        Map<BlockState, FarFaces.Face[]> cached = cache(faces);
        cached.put(broken, six(new FarFaces.Face(0.4f, 0.4f, 0.41f, 0.41f, 0xFF000000 | MapColor.STONE.col, -1, true)));
        cached.put(fine, six(new FarFaces.Face(0.1f, 0.1f, 0.2f, 0.2f, 0xFF866043, -1)));
        FarLooks looks = new FarLooks();

        int plain = looks.id(faces, broken, Direction.UP, null, true), textured = looks.id(faces, fine, Direction.UP, null, true);
        assertEquals(0, flags(looks, plain) & FarLooks.TEXTURED, "a face with no texture is drawn in its colour even on a textured level");
        assertEquals(MapColor.STONE.col, average(looks, plain));
        assertEquals(FarLooks.TEXTURED, flags(looks, textured) & FarLooks.TEXTURED);

        // A resource pack that brings the texture back: the look keeps its id and shows the texture.
        cached.put(broken, six(new FarFaces.Face(0.3f, 0.3f, 0.4f, 0.4f, 0xFF7F7F7F, -1)));
        looks.reload(faces);
        assertEquals(FarLooks.TEXTURED, flags(looks, plain) & FarLooks.TEXTURED);
        assertEquals(0x7F7F7F, average(looks, plain));
    }

    private static int flags(FarLooks looks, int id) { return looks.copy(id, id + 1)[7]; }

    private static int average(FarLooks looks, int id) { return looks.copy(id, id + 1)[4]; }

    private static FarFaces.Face[] six(FarFaces.Face face) {
        FarFaces.Face[] six = new FarFaces.Face[6];
        Arrays.fill(six, face);
        return six;
    }

    @SuppressWarnings("unchecked")
    private static Map<BlockState, FarFaces.Face[]> cache(FarFaces faces) throws Exception {
        var field = FarFaces.class.getDeclaredField("faces");
        field.setAccessible(true);
        return (Map<BlockState, FarFaces.Face[]>) field.get(faces);
    }
}

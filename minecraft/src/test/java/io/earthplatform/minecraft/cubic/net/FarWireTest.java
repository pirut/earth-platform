package io.earthplatform.minecraft.cubic.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.far.Far;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

/** Far columns and the word of quick stand-ins cross the wire whole, with nothing left over. */
class FarWireTest {
    private static RegistryFriendlyByteBuf buffer() { return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY); }

    @Test void columnKeepsItsStandInMark() {
        short[] drops = new short[256];
        for (int i = 0; i < 256; i++) drops[i] = (short) (i * 251);
        long key = Far.key(8, -2573, 877);
        for (boolean preview : new boolean[] {false, true}) {
            var buffer = buffer();
            CubePayloads.FarColumnData.CODEC.encode(buffer, new CubePayloads.FarColumnData(key, -3, List.of(new byte[] {1, 2, 3}, new byte[0]), drops, preview));
            CubePayloads.FarColumnData back = CubePayloads.FarColumnData.CODEC.decode(buffer);
            assertEquals(0, buffer.readableBytes());
            assertEquals(key, back.key());
            assertEquals(-3, back.bottom());
            assertEquals(2, back.sections().size());
            assertArrayEquals(new byte[] {1, 2, 3}, back.sections().get(0));
            assertEquals(0, back.sections().get(1).length);
            assertArrayEquals(drops, back.drops());
            assertEquals(preview, back.preview());
        }
    }

    @Test void theDepthOfAColumnsWaterGoesOnlyToClientsThatKnowIt() {
        byte[] depths = new byte[256];
        for (int i = 0; i < 256; i++) depths[i] = (byte) (i * 7);
        long key = Far.key(5, 12, -9);
        var deep = new CubePayloads.FarColumnData(key, -3, List.of(new byte[] {1, 2, 3}), new short[256], new byte[0], true, depths);
        var flat = new CubePayloads.FarColumnData(key, -3, List.of(new byte[] {1, 2, 3}), new short[256], true);
        assertTrue(deep.deep() && !flat.deep());
        // The older payload says nothing of it, byte for byte.
        var old = buffer();
        var now = buffer();
        CubePayloads.FarColumnData.CODEC.encode(old, flat);
        CubePayloads.FarColumnData.CODEC.encode(now, deep);
        assertEquals(old, now);
        assertFalse(CubePayloads.FarColumnData.CODEC.decode(now).deep());
        var buffer = buffer();
        CubePayloads.FarDeepColumn.CODEC.encode(buffer, new CubePayloads.FarDeepColumn(deep));
        assertEquals(old.writerIndex() + 256, buffer.readableBytes());
        var back = CubePayloads.FarDeepColumn.CODEC.decode(buffer).column();
        assertEquals(0, buffer.readableBytes());
        assertEquals(key, back.key());
        assertTrue(back.preview());
        assertArrayEquals(depths, back.depths());
        assertArrayEquals(new byte[] {1, 2, 3}, back.sections().get(0));
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.FarDeepColumn.CODEC.encode(buffer(), new CubePayloads.FarDeepColumn(flat)));
    }

    @Test void scaleSaysWhetherStandInsAreToBeHad() {
        for (String projectionId : new String[] {MercatorGrid.PROJECTION_ID, BteDymaxionProjection.PROJECTION_ID}) {
            for (boolean previews : new boolean[] {false, true}) {
                var buffer = buffer();
                CubePayloads.EarthScale.CODEC.encode(buffer, new CubePayloads.EarthScale(1.2643, previews, projectionId));
                CubePayloads.EarthScale back = CubePayloads.EarthScale.CODEC.decode(buffer);
                assertEquals(0, buffer.readableBytes());
                assertEquals(1.2643, back.metresPerBlock());
                assertEquals(previews, back.previews());
                assertEquals(projectionId, back.projectionId());
            }
        }
    }

    @Test void standInRequestHoldsAFullBatch() {
        // As many keys as one request carries, of the two coarsest levels.
        long[] keys = new long[CubePayloads.FarPreviewRequest.MAX_KEYS];
        for (int i = 0; i < keys.length; i++) keys[i] = Far.key(Far.MAX_LEVEL - 1 + (i & 1), i - 2000, 7 * i);
        var buffer = buffer();
        CubePayloads.FarPreviewRequest.CODEC.encode(buffer, new CubePayloads.FarPreviewRequest(keys));
        assertArrayEquals(keys, CubePayloads.FarPreviewRequest.CODEC.decode(buffer).keys());
        assertEquals(0, buffer.readableBytes());
        assertTrue(Far.valid(keys[0]) && Far.level(keys[1]) == Far.MAX_LEVEL);
        assertFalse(Far.PREVIEW_LEVEL < Far.MIN_LEVEL);
    }

    @Test void whatIsAskedOfColumnsHeldAndSaidOfThemCrossesWholeAndShort() {
        var buffer = buffer();
        var said = new CubePayloads.FarAsOf(0x89ABCDEF, 70_000, 300);
        CubePayloads.FarAsOf.CODEC.encode(buffer, said);
        assertTrue(buffer.readableBytes() < 10);
        assertEquals(said, CubePayloads.FarAsOf.CODEC.decode(buffer));

        long[] keys = new long[CubePayloads.FarCheck.MAX_KEYS];
        int[] asOf = new int[keys.length];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = Far.key(i % 9, i - 200, -7 * i);
            asOf[i] = i * 131;
        }
        CubePayloads.FarCheck.CODEC.encode(buffer, new CubePayloads.FarCheck(12, -5, keys, asOf));
        var check = CubePayloads.FarCheck.CODEC.decode(buffer);
        assertEquals(12, check.serial());
        assertEquals(-5, check.stamp());
        assertArrayEquals(keys, check.keys());
        assertArrayEquals(asOf, check.asOf());
        assertEquals(0, buffer.readableBytes());

        long[] same = {-1, 0, 5, Long.MIN_VALUE, 0, 0, 0, -1};
        CubePayloads.FarSame.CODEC.encode(buffer, new CubePayloads.FarSame(12, same));
        assertTrue(buffer.readableBytes() < 70, "a bit each");
        var back = CubePayloads.FarSame.CODEC.decode(buffer);
        assertEquals(12, back.serial());
        assertArrayEquals(same, back.same());
        assertEquals(0, buffer.readableBytes());

        var tooMany = buffer();
        CubePayloads.FarCheck.CODEC.encode(tooMany, new CubePayloads.FarCheck(1, 1, new long[513], new int[513]));
        assertThrows(io.netty.handler.codec.DecoderException.class, () -> CubePayloads.FarCheck.CODEC.decode(tooMany));
        var tooLong = buffer();
        CubePayloads.FarSame.CODEC.encode(tooLong, new CubePayloads.FarSame(1, new long[9]));
        assertThrows(io.netty.handler.codec.DecoderException.class, () -> CubePayloads.FarSame.CODEC.decode(tooLong));
    }

    @Test void whatIsLetGoAndRefusedCrossesWholeAndNoLongerThanAllowed() {
        long[] keys = new long[CubePayloads.FarForget.MAX_KEYS], standIns = {Far.key(8, 0, 0), Far.key(7, -3, 9)};
        for (int i = 0; i < keys.length; i++) keys[i] = Far.key(i % 9, i - 200, -7 * i);
        var buffer = buffer();
        CubePayloads.FarForget.CODEC.encode(buffer, new CubePayloads.FarForget(keys));
        assertArrayEquals(keys, CubePayloads.FarForget.CODEC.decode(buffer).keys());
        assertEquals(0, buffer.readableBytes());
        CubePayloads.FarRefused.CODEC.encode(buffer, new CubePayloads.FarRefused(keys, standIns));
        CubePayloads.FarRefused back = CubePayloads.FarRefused.CODEC.decode(buffer);
        assertArrayEquals(keys, back.keys());
        assertArrayEquals(standIns, back.standIns());
        assertEquals(0, buffer.readableBytes());

        var tooMany = buffer();
        tooMany.writeLongArray(new long[CubePayloads.FarForget.MAX_KEYS + 1]);
        assertThrows(io.netty.handler.codec.DecoderException.class, () -> CubePayloads.FarForget.CODEC.decode(tooMany));
        // A length with nothing behind it is turned away before any memory is set aside for it.
        var bluff = buffer();
        bluff.writeVarInt(Integer.MAX_VALUE);
        assertThrows(io.netty.handler.codec.DecoderException.class, () -> CubePayloads.FarForget.CODEC.decode(bluff));
    }

    @Test void theSightsOfAWorldCrossWholeAndNoLongerThanAllowed() {
        var sights = List.of(new Far.Sight(-2_573_114, 877_310, 6, 2), new Far.Sight(0, Integer.MIN_VALUE, 512, 1));
        var buffer = buffer();
        CubePayloads.FarSights.CODEC.encode(buffer, new CubePayloads.FarSights(sights));
        assertEquals(sights, CubePayloads.FarSights.CODEC.decode(buffer).sights());
        assertEquals(0, buffer.readableBytes());
        var bluff = buffer();
        bluff.writeVarInt(Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.FarSights.CODEC.decode(bluff));
    }
}

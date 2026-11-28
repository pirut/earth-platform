package io.earthplatform.minecraft.cubic.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.far.Far;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

/** Far columns and the word of quick stand-ins cross the wire whole, with nothing left over. */
class FarWireTest {
    private static FriendlyByteBuf buffer() { return new FriendlyByteBuf(Unpooled.buffer()); }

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
        assertTrue(buffer.readableBytes() <= 32767, "1.20.1 serverbound custom payload limit");
        assertArrayEquals(keys, CubePayloads.FarPreviewRequest.CODEC.decode(buffer).keys());
        assertEquals(0, buffer.readableBytes());
        assertTrue(Far.valid(keys[0]) && Far.level(keys[1]) == Far.MAX_LEVEL);
        assertFalse(Far.PREVIEW_LEVEL < Far.MIN_LEVEL);
    }

    @Test void oversizedPreviewRequestsAreRejectedInBothDirections() {
        var buffer = buffer();
        try {
            assertThrows(EncoderException.class, () -> CubePayloads.FarPreviewRequest.CODEC.encode(buffer,
                    new CubePayloads.FarPreviewRequest(new long[4001])));
            assertEquals(0, buffer.readableBytes());
            buffer.writeLongArray(new long[4001]);
            assertThrows(DecoderException.class, () -> CubePayloads.FarPreviewRequest.CODEC.decode(buffer));
        } finally { buffer.release(); }
    }

    @Test void aggregateClientboundPayloadsCannotPassOneMiB() {
        var buffer = buffer();
        try {
            assertThrows(EncoderException.class, () -> CubePayloads.CubeData.CODEC.encode(buffer,
                    new CubePayloads.CubeData(0, 3000, 0, new byte[1 << 20], List.of())));
            assertEquals(0, buffer.readableBytes(), "oversized cube was not partially written");
            assertThrows(EncoderException.class, () -> CubePayloads.FarColumnData.CODEC.encode(buffer,
                    new CubePayloads.FarColumnData(Far.key(Far.MAX_LEVEL, 0, 0), 0,
                            List.of(new byte[600_000], new byte[600_000]), new short[256])));
            assertEquals(0, buffer.readableBytes(), "aggregate far sections exceed the limit");
            buffer.writeZero((1 << 20) + 1);
            assertThrows(DecoderException.class, () -> CubePayloads.CubeData.CODEC.decode(buffer));
            assertThrows(DecoderException.class, () -> CubePayloads.FarColumnData.CODEC.decode(buffer));
        } finally { buffer.release(); }
    }

    @Test void clientboundLimitIncludesTheForgeDiscriminator() {
        var buffer = buffer();
        try {
            // Three coordinate bytes, three length bytes and one tag-count byte: exactly 1 MiB on Fabric.
            var cube = new CubePayloads.CubeData(0, 0, 0, new byte[(1 << 20) - 7], List.of());
            CubePayloads.CubeData.CODEC.encode(buffer, cube);
            assertEquals(1 << 20, buffer.readableBytes());
            buffer.clear();
            buffer.writeByte(0); // Forge's discriminator consumes one of the transport's bytes.
            assertThrows(EncoderException.class, () -> CubePayloads.CubeData.CODEC.encode(buffer, cube));
            assertEquals(1, buffer.readableBytes());
        } finally { buffer.release(); }
    }

    @Test void malformedFarSectionCountsAreRejected() {
        var buffer = buffer();
        try {
            buffer.writeLong(0); buffer.writeInt(0); buffer.writeVarInt(Far.MAX_SECTIONS + 1);
            assertThrows(DecoderException.class, () -> CubePayloads.FarColumnData.CODEC.decode(buffer));
        } finally { buffer.release(); }
    }
}

package io.earthplatform.minecraft.cubic.net;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

/** Block change batches each fit 1.20.1's 1 MiB clientbound custom payload, however many blocks a tick changed. */
class BlockChangesBatchTest {
    /** Forge's channel discriminator comes before the payload; leave room for it and more. */
    private static final int PREFIX = 16;

    @Test void aWorldEditSizedFillSplitsIntoPacketsUnderTheLimit() {
        List<CubePayloads.Change> changes = new ArrayList<>();
        // A 75k block fill at extreme coordinates and heights, so every varint takes its most bytes.
        for (int i = 0; i < 75_000; i++) changes.add(new CubePayloads.Change(-30_000_000 + i, -16_384 + i % 32_768, 30_000_000 - i, Integer.MAX_VALUE - i, null));
        // With a block entity on every hundredth change, as a fill of chests and signs would have.
        for (int i = 0; i < changes.size(); i += 100) {
            CubePayloads.Change c = changes.get(i);
            changes.set(i, new CubePayloads.Change(c.x(), c.y(), c.z(), c.state(), tag(4_000)));
        }
        assertFits(changes, CubePayloads.BlockChanges.batches(changes));
    }

    @Test void bigBlockEntityTagsSplitByBytesNotCount() {
        List<CubePayloads.Change> changes = new ArrayList<>();
        for (int i = 0; i < 200; i++) changes.add(new CubePayloads.Change(i, 64, 0, 1, tag(60_000)));
        List<CubePayloads.BlockChanges> batches = CubePayloads.BlockChanges.batches(changes);
        assertTrue(batches.size() >= 13, "200 changes of 60 kB need at least 13 batches, got " + batches.size());
        assertFits(changes, batches);
    }

    @Test void aTagTooBigForAnyPacketGoesWithoutItsTag() {
        List<CubePayloads.Change> changes = List.of(
                new CubePayloads.Change(1, 2, 3, 4, tag(100)),
                new CubePayloads.Change(5, 6, 7, 8, tag(2_000_000)),
                new CubePayloads.Change(9, 10, 11, 12, null));
        List<CubePayloads.BlockChanges> batches = CubePayloads.BlockChanges.batches(changes);
        List<CubePayloads.Change> sent = batches.stream().flatMap(b -> b.changes().stream()).toList();
        assertEquals(3, sent.size());
        assertNotNull(sent.get(0).blockEntity());
        assertNull(sent.get(1).blockEntity());
        assertEquals(8, sent.get(1).state());
        for (CubePayloads.BlockChanges batch : batches) assertTrue(encode(batch).length + PREFIX <= CubePayloads.CLIENTBOUND_LIMIT);
    }

    @Test void nothingChangedSendsNothing() {
        assertTrue(CubePayloads.BlockChanges.batches(List.of()).isEmpty());
    }

    private static void assertFits(List<CubePayloads.Change> changes, List<CubePayloads.BlockChanges> batches) {
        assertTrue(batches.size() > 1, "expected the changes to need more than one packet");
        List<CubePayloads.Change> received = new ArrayList<>();
        for (CubePayloads.BlockChanges batch : batches) {
            assertTrue(batch.changes().size() <= CubePayloads.BlockChanges.MAX_BATCH_CHANGES);
            byte[] bytes = encode(batch);
            assertTrue(bytes.length <= CubePayloads.BlockChanges.MAX_BATCH_BYTES, "batch of " + bytes.length + " bytes");
            assertTrue(bytes.length + PREFIX <= CubePayloads.CLIENTBOUND_LIMIT);
            FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
            received.addAll(CubePayloads.BlockChanges.CODEC.decode(in).changes());
            assertEquals(0, in.readableBytes());
        }
        assertEquals(changes, received, "every change arrives once, in order");
    }

    private static byte[] encode(CubePayloads.BlockChanges batch) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            CubePayloads.BlockChanges.CODEC.encode(buf, batch);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            return bytes;
        } finally { buf.release(); }
    }

    private static CompoundTag tag(int bytes) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:chest");
        tag.putByteArray("data", new byte[bytes]);
        return tag;
    }
}

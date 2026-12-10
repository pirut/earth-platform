package io.earthplatform.minecraft.cubic.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.network.FriendlyByteBuf;

/** Test helper: reads the raw block-state palette IDs a zoom tile body puts on the wire, section by section. */
public final class WirePalettes {
    private WirePalettes() {}

    /** Every section's raw palette IDs in a {@link io.earthplatform.minecraft.cubic.zoom.ZoomWire#encodeBody} body. */
    public static List<Set<Integer>> sections(byte[] body) {
        List<Set<Integer>> out = new ArrayList<>();
        ByteBuf raw = Unpooled.wrappedBuffer(body);
        try {
            FriendlyByteBuf f = new FriendlyByteBuf(raw);
            f.readVarInt(); // minY
            f.readVarInt(); // maxY
            int count = f.readVarInt();
            for (int i = 0; i < count; i++) out.add(section(f.readByteArray()));
            return out;
        } finally {
            raw.release();
        }
    }

    /** Parses the raw wire block-state palette IDs written by {@link net.minecraft.world.level.chunk.LevelChunkSection#write}. */
    public static Set<Integer> section(byte[] sectionBytes) {
        Set<Integer> ids = new HashSet<>();
        if (sectionBytes.length == 0) return ids;
        ByteBuf raw = Unpooled.wrappedBuffer(sectionBytes);
        try {
            FriendlyByteBuf f = new FriendlyByteBuf(raw);
            f.readShort(); // nonEmptyBlockCount
            int bits = f.readByte() & 0xFF;
            if (bits == 0) {
                ids.add(f.readVarInt());
            } else if (bits <= 8) {
                int paletteLen = f.readVarInt();
                for (int i = 0; i < paletteLen; i++) ids.add(f.readVarInt());
            } else {
                long[] data = f.readLongArray();
                int perLong = 64 / bits;
                long mask = (1L << bits) - 1L;
                for (int i = 0; i < 4096; i++) ids.add((int) ((data[i / perLong] >>> ((i % perLong) * bits)) & mask));
            }
            return ids;
        } finally {
            raw.release();
        }
    }
}

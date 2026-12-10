package io.earthplatform.minecraft.cubic.zoom;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Worker-safe wire encoding, framing, and decoding for zoom patch tiles. Served and lateral halo sections serialize
 * only post-anti-xray block states and biomes (never block-entity NBT); outside-served-range vertical halos
 * ({@code maxY + 1} and {@code minY - 1}) serialize losslessly via {@link ZoomReducedHalo} as 4-bit opacity and
 * 4-bit block light only — never real block IDs.
 */
public final class ZoomWire {
    private static final byte[] EMPTY = new byte[0];
    private static final int MAX_SECTION_BYTES = 256 * 1024;
    /** Default target part payload cap (12 KiB, safely under both 48 KiB normal and 24 KiB nearWaiting player caps). */
    public static final int DEFAULT_MAX_FRAME_WIRE_BYTES = 12 * 1024;

    private ZoomWire() {}

    /** Encoded ready tile body (or status-only notification) with exact byte size for server LRU & pacing. */
    public record EncodedTile(int cx, int cz, long revision, byte status, byte[] body) {
        public int bodyBytes() { return body.length; }

        /** Splits this encoded tile into bounded wire frames whose {@link CubePayloads.ZoomTile#wireSize()} never exceeds {@code maxFrameWireBytes}. */
        public List<CubePayloads.ZoomTile> frames(int maxFrameWireBytes) {
            return ZoomWire.frame(cx, cz, revision, status, body, maxFrameWireBytes);
        }
    }

    /** Encodes a worker-produced {@link ZoomTileData} into an {@link EncodedTile} with exact wire body bytes. */
    public static EncodedTile encodeTile(ZoomTileData data, long revision) {
        if (data.status() != ZoomTileData.Status.READY || data.states() == null || data.biomes() == null || data.tops() == null) {
            byte status = switch (data.status()) {
                case TALL -> CubePayloads.ZoomTile.STATUS_TALL;
                default -> CubePayloads.ZoomTile.STATUS_FAILED;
            };
            return new EncodedTile(data.cx(), data.cz(), revision, status, EMPTY);
        }
        byte[] body = encodeBody(data);
        return new EncodedTile(data.cx(), data.cz(), revision, CubePayloads.ZoomTile.STATUS_READY, body);
    }

    /** Serializes a READY {@link ZoomTileData}'s body (heights, sections, reduced halos, 3x3 tops, hidden count). */
    public static byte[] encodeBody(ZoomTileData data) {
        if (data.minY() < -CubePayloads.ZoomTile.MAX_CUBE_Y || data.maxY() > CubePayloads.ZoomTile.MAX_CUBE_Y) {
            throw new IllegalArgumentException("ZoomTile Y out of bounds: " + data.minY() + ".." + data.maxY());
        }
        long heightLong = (long) data.maxY() - (long) data.minY() + 1L;
        if (data.maxY() < data.minY() || heightLong < 1L || heightLong > CubePayloads.ZoomTile.MAX_HEIGHT) {
            throw new IllegalArgumentException("ZoomTile height out of bounds: " + data.minY() + ".." + data.maxY());
        }
        int height = (int) heightLong;
        int count = height * 9;
        PalettedContainer<BlockState>[] states = data.states();
        PalettedContainerRO<Holder<Biome>>[] biomes = data.biomes();

        ByteBuf raw = Unpooled.buffer(4096);
        try {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeVarInt(data.minY());
            buf.writeVarInt(data.maxY());
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                if (states == null || biomes == null || i >= states.length || states[i] == null || biomes[i] == null) {
                    buf.writeByteArray(EMPTY);
                } else {
                    LevelChunkSection section = new LevelChunkSection(states[i], biomes[i]);
                    section.recalcBlockCounts();
                    buf.writeByteArray(CubeCodec.sectionBytes(section));
                }
            }
            byte[][] topSrc = data.topHalo();
            buf.writeVarInt(9);
            for (int c = 0; c < 9; c++) {
                byte[] h = topSrc == null || c >= topSrc.length || topSrc[c] == null ? EMPTY : topSrc[c];
                buf.writeByteArray(h);
            }
            byte[][] bottomSrc = data.bottomHalo();
            buf.writeVarInt(9);
            for (int c = 0; c < 9; c++) {
                byte[] h;
                if (bottomSrc == null || c >= bottomSrc.length) h = ZoomReducedHalo.UNIFORM_OPAQUE;
                else if (bottomSrc[c] == null) h = EMPTY;
                else h = bottomSrc[c];
                buf.writeByteArray(h);
            }
            for (int c = 0; c < 9; c++) writeTops(buf, data.tops()[c]);
            buf.writeVarInt(Math.max(0, data.hidden()));

            int len = raw.readableBytes();
            if (len > CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES) {
                throw new IllegalArgumentException("Encoded ZoomTile exceeds max wire bytes: " + len);
            }
            byte[] out = new byte[len];
            raw.readBytes(out);
            return out;
        } finally {
            raw.release();
        }
    }

    /** Splits an encoded tile body into bounded {@link CubePayloads.ZoomTile} frames fitting inside {@code maxFrameWireBytes}. */
    public static List<CubePayloads.ZoomTile> frame(int cx, int cz, long revision, byte status, byte[] body, int maxFrameWireBytes) {
        if (status != CubePayloads.ZoomTile.STATUS_READY) {
            return List.of(CubePayloads.ZoomTile.statusOnly(cx, cz, revision, status));
        }
        // Worst-case exact header overhead: FRAME_OVERHEAD(36) + cx(5) + cz(5) + rev(10) + status(1) + idx(5) + count(5) + len(5) = 72.
        int overhead = CubePayloads.ZoomTile.FRAME_OVERHEAD + 36;
        int maxPayload = Math.clamp(maxFrameWireBytes - overhead, 256, CubePayloads.ZoomTile.MAX_PART_BYTES);
        int total = body.length;
        int partCount = Math.max(1, (total + maxPayload - 1) / maxPayload);
        if (partCount > CubePayloads.ZoomTile.MAX_PARTS) {
            // Never raise maxPayload above maxFrameWireBytes - overhead, or frames would exceed the active send cap.
            throw new IllegalArgumentException("ZoomTile exceeds max frame count: " + partCount + " > " + CubePayloads.ZoomTile.MAX_PARTS);
        }
        List<CubePayloads.ZoomTile> frames = new ArrayList<>(partCount);
        for (int i = 0; i < partCount; i++) {
            int from = i * maxPayload;
            int to = Math.min(total, from + maxPayload);
            byte[] slice = (from == 0 && to == total) ? body : Arrays.copyOfRange(body, from, to);
            frames.add(new CubePayloads.ZoomTile(cx, cz, revision, status, i, partCount, slice));
        }
        return frames;
    }

    /** Decodes a reassembled READY tile body into {@link ZoomTileData} on a client worker thread with strict bounds checks. */
    @SuppressWarnings("unchecked")
    public static ZoomTileData decodeBody(int cx, int cz, byte[] body, Registry<Biome> biomes) {
        long start = System.nanoTime();
        if (cx < -CubePayloads.ZoomTile.MAX_COORD || cx > CubePayloads.ZoomTile.MAX_COORD
                || cz < -CubePayloads.ZoomTile.MAX_COORD || cz > CubePayloads.ZoomTile.MAX_COORD) {
            throw new IllegalArgumentException("ZoomTile coords out of bounds: " + cx + "," + cz);
        }
        if (body == null || body.length == 0 || body.length > CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES) {
            throw new IllegalArgumentException("ZoomTile body length out of bounds: " + (body == null ? 0 : body.length));
        }
        ByteBuf raw = Unpooled.wrappedBuffer(body);
        try {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            int minY = buf.readVarInt();
            int maxY = buf.readVarInt();
            if (minY < -CubePayloads.ZoomTile.MAX_CUBE_Y || maxY > CubePayloads.ZoomTile.MAX_CUBE_Y) {
                throw new IllegalArgumentException("ZoomTile Y out of bounds: " + minY + ".." + maxY);
            }
            long heightLong = (long) maxY - (long) minY + 1L;
            if (maxY < minY || heightLong < 1L || heightLong > CubePayloads.ZoomTile.MAX_HEIGHT) {
                throw new IllegalArgumentException("ZoomTile height out of bounds: " + minY + ".." + maxY);
            }
            int height = (int) heightLong;
            int expectedSections = height * 9;
            int sectionCount = buf.readVarInt();
            if (sectionCount != expectedSections) {
                throw new IllegalArgumentException("ZoomTile section count mismatch: " + sectionCount + " != " + expectedSections);
            }
            long aggregateBytes = 0L;
            PalettedContainer<BlockState>[] states = new PalettedContainer[expectedSections];
            PalettedContainerRO<Holder<Biome>>[] biomeOut = new PalettedContainerRO[expectedSections];
            for (int i = 0; i < expectedSections; i++) {
                byte[] sec = buf.readByteArray(MAX_SECTION_BYTES);
                aggregateBytes += sec.length;
                if (aggregateBytes > CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES) {
                    throw new IllegalArgumentException("ZoomTile aggregate section bytes exceeded cap");
                }
                if (sec.length == 0) continue;
                LevelChunkSection section = CubeCodec.readSection(sec, biomes);
                states[i] = section.getStates();
                biomeOut[i] = section.getBiomes();
            }
            int topCount = buf.readVarInt();
            if (topCount != 0 && topCount != 9) throw new IllegalArgumentException("ZoomTile topHalo count: " + topCount);
            byte[][] topHalo = topCount == 0 ? null : new byte[9][];
            for (int c = 0; c < topCount; c++) {
                byte[] h = buf.readByteArray(ZoomReducedHalo.MAX_BYTES);
                if (!ZoomReducedHalo.isValid(h)) throw new IllegalArgumentException("Invalid ZoomTile topHalo RLE");
                aggregateBytes += h.length;
                if (aggregateBytes > CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES) {
                    throw new IllegalArgumentException("ZoomTile aggregate bytes exceeded cap");
                }
                topHalo[c] = h;
            }
            int bottomCount = buf.readVarInt();
            if (bottomCount != 0 && bottomCount != 9) throw new IllegalArgumentException("ZoomTile bottomHalo count: " + bottomCount);
            byte[][] bottomHalo = bottomCount == 0 ? null : new byte[9][];
            for (int c = 0; c < bottomCount; c++) {
                byte[] h = buf.readByteArray(ZoomReducedHalo.MAX_BYTES);
                if (!ZoomReducedHalo.isValid(h)) throw new IllegalArgumentException("Invalid ZoomTile bottomHalo RLE");
                aggregateBytes += h.length;
                if (aggregateBytes > CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES) {
                    throw new IllegalArgumentException("ZoomTile aggregate bytes exceeded cap");
                }
                bottomHalo[c] = h;
            }
            int[][] tops = new int[9][];
            for (int c = 0; c < 9; c++) tops[c] = readTops(buf);
            int hidden = buf.readVarInt();
            if (hidden < 0) throw new IllegalArgumentException("ZoomTile negative hidden count: " + hidden);
            return new ZoomTileData(cx, cz, minY, maxY, ZoomTileData.Status.READY,
                    states, biomeOut, tops, System.nanoTime() - start, hidden, topHalo, bottomHalo);
        } finally {
            raw.release();
        }
    }

    /** Convenience for tests/callers: decodes a status-only or single-part {@link CubePayloads.ZoomTile}. */
    public static ZoomTileData decode(CubePayloads.ZoomTile payload, Registry<Biome> biomes) {
        long start = System.nanoTime();
        if (payload.status() != CubePayloads.ZoomTile.STATUS_READY) {
            ZoomTileData.Status status = payload.status() == CubePayloads.ZoomTile.STATUS_TALL
                    ? ZoomTileData.Status.TALL : ZoomTileData.Status.FAILED;
            return ZoomTileData.empty(payload.cx(), payload.cz(), 0, -1, status, System.nanoTime() - start);
        }
        if (payload.partCount() != 1 || payload.partIndex() != 0) {
            throw new IllegalArgumentException("Use ZoomTileAssembler for multi-part ZoomTile: " + payload.partIndex() + "/" + payload.partCount());
        }
        return decodeBody(payload.cx(), payload.cz(), payload.data(), biomes);
    }

    private static void writeTops(FriendlyByteBuf buf, int[] column) {
        int prev = column[0];
        buf.writeVarInt(zigzagEncode(prev));
        for (int i = 1; i < 256; i++) {
            int v = column[i];
            buf.writeVarInt(zigzagEncode(v - prev));
            prev = v;
        }
    }

    private static int[] readTops(FriendlyByteBuf buf) {
        int[] column = new int[256];
        int prev = zigzagDecode(buf.readVarInt());
        column[0] = prev;
        for (int i = 1; i < 256; i++) {
            prev += zigzagDecode(buf.readVarInt());
            column[i] = prev;
        }
        return column;
    }

    private static int zigzagEncode(int v) { return (v << 1) ^ (v >> 31); }
    private static int zigzagDecode(int v) { return (v >>> 1) ^ -(v & 1); }
}

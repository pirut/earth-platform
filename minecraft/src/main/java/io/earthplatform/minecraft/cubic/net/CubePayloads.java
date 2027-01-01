package io.earthplatform.minecraft.cubic.net;

import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.platform.Loader;
import io.earthplatform.minecraft.platform.Payloads;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * Cube traffic. Positions travel as separate ints, never BlockPos.asLong, whose 12-bit Y would
 * wrap above Y 2047.
 */
public final class CubePayloads {
    private CubePayloads() {}

    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, path); }

    /** One full cube: vanilla section bytes plus block entity update tags. */
    public record CubeData(int x, int y, int z, byte[] section, List<CompoundTag> blockEntities) implements CustomPacketPayload {
        public static final Type<CubeData> TYPE = new Type<>(id("cube_data"));
        public static final StreamCodec<RegistryFriendlyByteBuf, CubeData> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.x); buf.writeVarInt(p.y); buf.writeVarInt(p.z);
            buf.writeByteArray(p.section);
            buf.writeVarInt(p.blockEntities.size());
            for (CompoundTag tag : p.blockEntities) buf.writeNbt(tag);
        }, buf -> {
            int x = buf.readVarInt(), y = buf.readVarInt(), z = buf.readVarInt();
            byte[] section = buf.readByteArray(1 << 20);
            int count = buf.readVarInt();
            List<CompoundTag> tags = new ArrayList<>(count);
            for (int i = 0; i < count; i++) tags.add(buf.readNbt());
            return new CubeData(x, y, z, section, tags);
        });
        /** Rough size on the wire, for pacing. */
        public int size() { return 16 + section.length + 256 * blockEntities.size(); }
        @Override public Type<CubeData> type() { return TYPE; }
    }

    public record CubeUnload(long[] keys) implements CustomPacketPayload {
        public static final Type<CubeUnload> TYPE = new Type<>(id("cube_unload"));
        public static final StreamCodec<RegistryFriendlyByteBuf, CubeUnload> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeLongArray(p.keys), buf -> new CubeUnload(buf.readLongArray()));
        @Override public Type<CubeUnload> type() { return TYPE; }
    }

    public record Change(int x, int y, int z, int state, @Nullable CompoundTag blockEntity) {}

    /** Block changes inside cubes the receiver already holds. */
    public record BlockChanges(List<Change> changes) implements CustomPacketPayload {
        public static final Type<BlockChanges> TYPE = new Type<>(id("cube_changes"));
        public static final StreamCodec<RegistryFriendlyByteBuf, BlockChanges> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.changes.size());
            for (Change c : p.changes) {
                buf.writeVarInt(c.x); buf.writeVarInt(c.y); buf.writeVarInt(c.z); buf.writeVarInt(c.state);
                buf.writeBoolean(c.blockEntity != null);
                if (c.blockEntity != null) buf.writeNbt(c.blockEntity);
            }
        }, buf -> {
            int count = buf.readVarInt();
            List<Change> changes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int x = buf.readVarInt(), y = buf.readVarInt(), z = buf.readVarInt(), state = buf.readVarInt();
                changes.add(new Change(x, y, z, state, buf.readBoolean() ? buf.readNbt() : null));
            }
            return new BlockChanges(changes);
        });
        @Override public Type<BlockChanges> type() { return TYPE; }
    }

    /** Sky tops for one 16x16 cube column. */
    public record ColumnTops(int cubeX, int cubeZ, int[] tops) implements CustomPacketPayload {
        public static final Type<ColumnTops> TYPE = new Type<>(id("cube_column_tops"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ColumnTops> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.cubeX); buf.writeVarInt(p.cubeZ); buf.writeVarIntArray(p.tops);
        }, buf -> new ColumnTops(buf.readVarInt(), buf.readVarInt(), buf.readVarIntArray(256)));
        @Override public Type<ColumnTops> type() { return TYPE; }
    }

    /** Far-terrain columns the client is missing, by {@link Far} key. */
    public record FarRequest(long[] keys) implements CustomPacketPayload {
        public static final int MAX_KEYS = 512;
        public static final Type<FarRequest> TYPE = new Type<>(id("far_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarRequest> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeLongArray(p.keys), buf -> new FarRequest(buf.readLongArray(null, MAX_KEYS)));
        @Override public Type<FarRequest> type() { return TYPE; }
    }

    /**
     * Columns of the coarsest far levels the client holds nothing for, by {@link Far} key, to be
     * sent quick stand-ins for at once: a server whose generator makes them says so with its
     * {@link EarthScale}. The real columns are asked for with {@link FarRequest} as ever.
     */
    public record FarPreviewRequest(long[] keys) implements CustomPacketPayload {
        public static final int MAX_KEYS = 4096;
        public static final Type<FarPreviewRequest> TYPE = new Type<>(id("far_preview_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarPreviewRequest> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeLongArray(p.keys), buf -> new FarPreviewRequest(buf.readLongArray(null, MAX_KEYS)));
        @Override public Type<FarPreviewRequest> type() { return TYPE; }
    }

    /**
     * One far-terrain column: its lowest section's Y in level units, then each section's vanilla
     * section bytes (voxels as blocks, plus biomes) from the bottom up, empty for an all-air
     * section, then each voxel column's drop (see {@link io.earthplatform.minecraft.cubic.gen.FarColumn#drops}).
     * A column sent as runs has no sections and its runs in {@code packet} (see
     * {@link io.earthplatform.minecraft.cubic.gen.FarSurfacePacket#encode}), which is empty otherwise.
     * {@code preview} marks a quick stand-in (see {@link FarPreviewRequest}), which the client shows
     * and goes on asking for the real column in place of. {@code depths}, empty for none, is how deep its water
     * really is (see {@link io.earthplatform.minecraft.cubic.gen.FarColumn#depths}); it is not part of this payload, which
     * older clients and servers read and write as ever, but of {@link FarDeepColumn}.
     */
    public record FarColumnData(long key, int bottom, List<byte[]> sections, short[] drops, byte[] packet, boolean preview, byte[] depths) implements CustomPacketPayload {
        private static final byte[] NONE = new byte[0];
        /** In place of the section count, which never passes {@link Far#MAX_SECTIONS}: runs follow, not sections. */
        private static final int RUNS = 0x7FFF;
        public FarColumnData(long key, int bottom, List<byte[]> sections, short[] drops, byte[] packet, boolean preview) { this(key, bottom, sections, drops, packet, preview, NONE); }
        public FarColumnData(long key, int bottom, List<byte[]> sections, short[] drops) { this(key, bottom, sections, drops, NONE, false); }
        public FarColumnData(long key, int bottom, List<byte[]> sections, short[] drops, byte[] packet) { this(key, bottom, sections, drops, packet, false); }
        public FarColumnData(long key, int bottom, List<byte[]> sections, short[] drops, boolean preview) { this(key, bottom, sections, drops, NONE, preview); }
        public boolean compact() { return packet.length > 0; }
        /** Whether it has water whose depth is known. */
        public boolean deep() { return depths.length == 256; }
        public static final Type<FarColumnData> TYPE = new Type<>(id("far_column"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarColumnData> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeLong(p.key);
            buf.writeInt(p.bottom);
            if (p.compact()) {
                buf.writeVarInt(RUNS);
                buf.writeByteArray(p.packet);
            } else {
                buf.writeVarInt(p.sections.size());
                for (byte[] section : p.sections) buf.writeByteArray(section);
            }
            for (short drop : p.drops) buf.writeShort(drop);
            buf.writeBoolean(p.preview);
        }, buf -> {
            long key = buf.readLong();
            int bottom = buf.readInt(), sent = buf.readVarInt(), count = sent == RUNS ? 0 : Math.min(sent, Far.MAX_SECTIONS);
            byte[] packet = sent == RUNS ? buf.readByteArray(io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.MAX_BYTES) : NONE;
            List<byte[]> sections = new ArrayList<>(count);
            for (int i = 0; i < count; i++) sections.add(buf.readByteArray(1 << 20));
            short[] drops = new short[256];
            for (int i = 0; i < 256; i++) drops[i] = buf.readShort();
            return new FarColumnData(key, bottom, sections, drops, packet, buf.readBoolean());
        });
        /** Rough size on the wire, for pacing. */
        public int size() {
            int size = 528 + packet.length + depths.length;
            for (byte[] section : sections) size += 4 + section.length;
            return size;
        }
        @Override public Type<FarColumnData> type() { return TYPE; }
    }

    /**
     * A {@link FarColumnData} and the depth of its water, a byte a voxel column, on an optional channel: sent in its
     * place to clients that know it, where the column has water. Others get the column alone, and go by its voxels.
     */
    public record FarDeepColumn(FarColumnData column) implements CustomPacketPayload {
        public static final Type<FarDeepColumn> TYPE = new Type<>(id("far_deep_column"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarDeepColumn> CODEC = StreamCodec.of((buf, p) -> {
            if (!p.column.deep()) throw new IllegalArgumentException("Far column without water depths");
            FarColumnData.CODEC.encode(buf, p.column);
            buf.writeBytes(p.column.depths);
        }, buf -> {
            FarColumnData column = FarColumnData.CODEC.decode(buf);
            byte[] depths = new byte[256];
            buf.readBytes(depths);
            return new FarDeepColumn(new FarColumnData(column.key, column.bottom, column.sections, column.drops, column.packet, column.preview, depths));
        });
        @Override public Type<FarDeepColumn> type() { return TYPE; }
    }

    /**
     * An Earth world's map scale, sent when a player's far terrain starts: how many metres a block
     * spans at the equator. Map stretch grows toward the poles, so the client measures its haze in
     * ground metres rather than blocks. {@code previews} says the server answers {@link FarPreviewRequest}.
     */
    public record EarthScale(double metresPerBlock, boolean previews, String projectionId) implements CustomPacketPayload {
        public EarthScale(double metresPerBlock, boolean previews) {
            this(metresPerBlock, previews, MercatorGrid.PROJECTION_ID);
        }
        public static final Type<EarthScale> TYPE = new Type<>(id("earth_scale"));
        public static final StreamCodec<RegistryFriendlyByteBuf, EarthScale> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeDouble(p.metresPerBlock); buf.writeBoolean(p.previews); buf.writeUtf(p.projectionId, 64); },
                buf -> new EarthScale(buf.readDouble(), buf.readBoolean(), buf.readUtf(64)));
        @Override public Type<EarthScale> type() { return TYPE; }
    }


    // Optional far-request payloads (on optional channels: a side without them is simply never sent any) ----------

    /**
     * Far columns, real and stand-in, the client asked for and no longer wants, by {@link Far} key, so the server
     * neither makes nor sends them. One that is on its way already still comes.
     */
    public record FarForget(long[] keys) implements CustomPacketPayload {
        public static final int MAX_KEYS = 512;
        public static final Type<FarForget> TYPE = new Type<>(id("far_forget"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarForget> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeLongArray(p.keys), buf -> new FarForget(buf.readLongArray(null, MAX_KEYS)));
        @Override public Type<FarForget> type() { return TYPE; }
    }

    /**
     * Far columns the client asked for with {@link FarRequest}, and stand-ins it asked for with {@link
     * FarPreviewRequest}, that the server will not send now, by {@link Far} key: the client need not wait for them,
     * and may ask again. Refusing a stand-in says nothing of the real column. At most one of these a tick.
     */
    public record FarRefused(long[] keys, long[] standIns) implements CustomPacketPayload {
        public static final int MAX_KEYS = 1024;
        public static final Type<FarRefused> TYPE = new Type<>(id("far_refused"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarRefused> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeLongArray(p.keys); buf.writeLongArray(p.standIns); },
                buf -> new FarRefused(buf.readLongArray(null, MAX_KEYS), buf.readLongArray(null, MAX_KEYS)));
        /** Rough size on the wire, for pacing. */
        public int size() { return 16 + 8 * (keys.length + standIns.length); }
        @Override public Type<FarRefused> type() { return TYPE; }
    }

    /**
     * Said ahead of the real far columns sent after it, whenever it changes: they are as the ground was {@code asOf} a
     * moment of the server's count of changes, 0 where the server cannot say, and were sent after it had read the
     * client's {@link FarCheck} number {@code heard}, 0 for none. {@code stamp} tells one run of a server from another.
     */
    public record FarAsOf(int stamp, int asOf, int heard) implements CustomPacketPayload {
        public static final Type<FarAsOf> TYPE = new Type<>(id("far_as_of"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarAsOf> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeInt(p.stamp); buf.writeVarInt(p.asOf); buf.writeVarInt(p.heard); },
                buf -> new FarAsOf(buf.readInt(), buf.readVarInt(), buf.readVarInt()));
        /** Rough size on the wire, for pacing. */
        public static final int SIZE = 32;
        @Override public Type<FarAsOf> type() { return TYPE; }
    }

    /**
     * Far columns the client holds and asks for again, by {@link Far} key, each with what {@link FarAsOf} said of the
     * one it holds, or 0. The server names those still the same in one {@link FarSame} and sends the others, as for
     * {@link FarRequest}. {@code serial} is above 0 and used once.
     */
    public record FarCheck(int serial, int stamp, long[] keys, int[] asOf) implements CustomPacketPayload {
        public static final int MAX_KEYS = FarRequest.MAX_KEYS;
        public static final Type<FarCheck> TYPE = new Type<>(id("far_check"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarCheck> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.serial);
            buf.writeInt(p.stamp);
            buf.writeLongArray(p.keys);
            for (int asOf : p.asOf) buf.writeVarInt(asOf);
        }, buf -> {
            int serial = buf.readVarInt(), stamp = buf.readInt();
            long[] keys = buf.readLongArray(null, MAX_KEYS);
            int[] asOf = new int[keys.length];
            for (int i = 0; i < asOf.length; i++) asOf[i] = buf.readVarInt();
            return new FarCheck(serial, stamp, keys, asOf);
        });
        @Override public Type<FarCheck> type() { return TYPE; }
    }

    /**
     * Of the columns in the {@link FarCheck} of this number, those that are still as the client holds them, a bit each
     * in its order: they are not sent, and the server sends what changes in them from now on as if it had sent them.
     */
    public record FarSame(int serial, long[] same) implements CustomPacketPayload {
        public static final Type<FarSame> TYPE = new Type<>(id("far_same"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarSame> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeVarInt(p.serial); buf.writeLongArray(p.same); },
                buf -> new FarSame(buf.readVarInt(), buf.readLongArray(null, (FarCheck.MAX_KEYS + 63) / 64)));
        @Override public Type<FarSame> type() { return TYPE; }
    }

    // Optional zoom patch payloads (registered on optional channels; EarthScale and VERSION stay byte-identical) -----

    private static int varIntSize(int v) {
        int n = 1;
        while ((v & ~0x7F) != 0) { v >>>= 7; n++; }
        return n;
    }

    private static int varLongSize(long v) {
        int n = 1;
        while ((v & ~0x7FL) != 0L) { v >>>= 7; n++; }
        return n;
    }

    /**
     * Server zoom capabilities, sent on join, dimension change, or config change only when the client
     * advertises the optional zoom channel. Clients must not send {@link ZoomAim} until enabled here.
     */
    public record ZoomCaps(boolean enabled, boolean offThreadSupported, int maxPatchRadius, int maxTileHeight, int revision) implements CustomPacketPayload {
        public static final Type<ZoomCaps> TYPE = new Type<>(id("zoom_caps"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ZoomCaps> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeBoolean(p.enabled);
            buf.writeBoolean(p.offThreadSupported);
            buf.writeVarInt(p.maxPatchRadius);
            buf.writeVarInt(p.maxTileHeight);
            buf.writeVarInt(p.revision);
        }, buf -> new ZoomCaps(
                buf.readBoolean(),
                buf.readBoolean(),
                Math.clamp(buf.readVarInt(), 0, 128),
                Math.clamp(buf.readVarInt(), 1, 32),
                buf.readVarInt()));
        @Override public Type<ZoomCaps> type() { return TYPE; }
    }

    /**
     * Client's current zoom aim only — never arbitrary tile coordinates. When {@code active} is false,
     * tells the server that zoom ended so it cancels any pending snapshot jobs for the player.
     */
    public record ZoomAim(boolean active, double eyeX, double eyeY, double eyeZ,
                          double lookX, double lookY, double lookZ,
                          float fovFactor, int requestedRadius, float curvature,
                          double nearReach, int sequence) implements CustomPacketPayload {
        public static final Type<ZoomAim> TYPE = new Type<>(id("zoom_aim"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ZoomAim> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeBoolean(p.active);
            buf.writeVarInt(p.sequence);
            if (p.active) {
                buf.writeDouble(p.eyeX); buf.writeDouble(p.eyeY); buf.writeDouble(p.eyeZ);
                buf.writeDouble(p.lookX); buf.writeDouble(p.lookY); buf.writeDouble(p.lookZ);
                buf.writeFloat(p.fovFactor);
                buf.writeVarInt(p.requestedRadius);
                buf.writeFloat(p.curvature);
                buf.writeDouble(p.nearReach);
            }
        }, buf -> {
            boolean active = buf.readBoolean();
            int seq = buf.readVarInt();
            if (!active) return clear(seq);
            return new ZoomAim(true,
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readFloat(), buf.readVarInt(), buf.readFloat(), buf.readDouble(), seq);
        });

        public static ZoomAim clear(int sequence) {
            return new ZoomAim(false, 0, 0, 0, 0, 0, 1, 1.0f, 0, 0.0f, 0, sequence);
        }

        @Override public Type<ZoomAim> type() { return TYPE; }
    }

    /**
     * Rate-limited client retry/nack for columns within the server's active {@link ZoomPlan} that were
     * dropped due to decode/memory/mesh/upload failure. The server strictly intersects with its active plan
     * so clients can never request arbitrary coordinates.
     */
    public record ZoomRetry(int planSequence, long[] columns) implements CustomPacketPayload {
        public static final int MAX_COLUMNS = 16;
        public static final Type<ZoomRetry> TYPE = new Type<>(id("zoom_retry"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ZoomRetry> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.planSequence);
            int n = Math.min(p.columns.length, MAX_COLUMNS);
            buf.writeVarInt(n);
            for (int i = 0; i < n; i++) buf.writeLong(p.columns[i]);
        }, buf -> {
            int seq = buf.readVarInt();
            int n = buf.readVarInt();
            if (n < 0 || n > MAX_COLUMNS) throw new IllegalArgumentException("ZoomRetry column count out of bounds: " + n);
            long[] cols = new long[n];
            for (int i = 0; i < n; i++) cols[i] = buf.readLong();
            return new ZoomRetry(seq, cols);
        });
        @Override public Type<ZoomRetry> type() { return TYPE; }
    }

    /**
     * Server-selected spiral of tile columns for the player's latest validated {@link ZoomAim}.
     * Tells the client which tiles are wanted (and where the server ray hit) without letting the client choose coordinates.
     */
    public record ZoomPlan(int sequence, int capsRevision, boolean active,
                           double hitX, double hitY, double hitZ, int effectiveRadius,
                           long[] columns) implements CustomPacketPayload {
        public static final int MAX_COLUMNS = 256;
        public static final int PACKET_OVERHEAD = 24;
        public static final Type<ZoomPlan> TYPE = new Type<>(id("zoom_plan"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ZoomPlan> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.sequence);
            buf.writeVarInt(p.capsRevision);
            buf.writeBoolean(p.active);
            if (p.active) {
                buf.writeDouble(p.hitX); buf.writeDouble(p.hitY); buf.writeDouble(p.hitZ);
                buf.writeVarInt(p.effectiveRadius);
                int n = Math.min(p.columns.length, MAX_COLUMNS);
                buf.writeVarInt(n);
                for (int i = 0; i < n; i++) buf.writeLong(p.columns[i]);
            }
        }, buf -> {
            int seq = buf.readVarInt(), capsRev = buf.readVarInt();
            boolean active = buf.readBoolean();
            if (!active) return empty(seq, capsRev);
            double hx = buf.readDouble(), hy = buf.readDouble(), hz = buf.readDouble();
            int radius = Math.clamp(buf.readVarInt(), 0, 128);
            int n = buf.readVarInt();
            if (n < 0 || n > MAX_COLUMNS) throw new IllegalArgumentException("ZoomPlan column count out of bounds: " + n);
            long[] cols = new long[n];
            for (int i = 0; i < n; i++) cols[i] = buf.readLong();
            if (!Double.isFinite(hx) || !Double.isFinite(hy) || !Double.isFinite(hz)) {
                throw new IllegalArgumentException("ZoomPlan hit coordinates must be finite");
            }
            return new ZoomPlan(seq, capsRev, true, hx, hy, hz, radius, cols);
        });

        public static ZoomPlan empty(int sequence, int capsRevision) {
            return new ZoomPlan(sequence, capsRevision, false, 0, 0, 0, 0, new long[0]);
        }

        /** Exact encoded wire bytes including packet framing overhead, for strict pacing. */
        public int wireSize() {
            int bytes = PACKET_OVERHEAD + varIntSize(sequence) + varIntSize(capsRevision) + 1;
            if (!active) return bytes;
            int n = Math.min(columns.length, MAX_COLUMNS);
            return bytes + 24 + varIntSize(effectiveRadius) + varIntSize(n) + n * 8;
        }

        @Override public Type<ZoomPlan> type() { return TYPE; }
    }

    /**
     * Server-selected framed zoom tile payload. Large ready tiles are split into bounded frames
     * ({@code partIndex} of {@code partCount}) so no single packet ever overshoots the per-player or
     * world per-tick wire cap. Status-only notifications ({@link #STATUS_TALL}, {@link #STATUS_INVALIDATED})
     * carry {@code partCount == 0} and empty {@code data}. Never carries block-entity NBT.
     */
    public record ZoomTile(int cx, int cz, long revision, byte status,
                           int partIndex, int partCount, byte[] data) implements CustomPacketPayload {
        public static final byte STATUS_READY = 0;
        public static final byte STATUS_TALL = 1;
        public static final byte STATUS_INVALIDATED = 2;
        public static final byte STATUS_FAILED = 3;
        public static final int MAX_HEIGHT = 32;
        public static final int MAX_COORD = 2_000_000;
        /** Absolute cube-Y bound well within CubeKey's 20-bit signed Y and block-Y shift (Integer.MAX_VALUE >> 4). */
        public static final int MAX_CUBE_Y = 500_000;
        /** Matches MAX_TILE_WIRE_BYTES (2 MiB) at the minimum 2 KiB frame cap (~1976 payload bytes/frame => <= 1062 parts). */
        public static final int MAX_PARTS = 1100;
        public static final int MAX_PART_BYTES = 48 * 1024;
        public static final int MAX_TILE_WIRE_BYTES = 2 * 1024 * 1024;
        public static final int FRAME_OVERHEAD = 36;
        private static final byte[] EMPTY = new byte[0];

        public static final Type<ZoomTile> TYPE = new Type<>(id("zoom_tile"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ZoomTile> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.cx);
            buf.writeVarInt(p.cz);
            buf.writeVarLong(p.revision);
            buf.writeByte(p.status);
            if (p.status == STATUS_READY) {
                buf.writeVarInt(p.partIndex);
                buf.writeVarInt(p.partCount);
                buf.writeByteArray(p.data);
            }
        }, buf -> {
            int cx = buf.readVarInt(), cz = buf.readVarInt();
            if (cx < -MAX_COORD || cx > MAX_COORD || cz < -MAX_COORD || cz > MAX_COORD) {
                throw new IllegalArgumentException("ZoomTile coords out of bounds: " + cx + "," + cz);
            }
            long revision = buf.readVarLong();
            byte status = buf.readByte();
            if (status < STATUS_READY || status > STATUS_FAILED) {
                throw new IllegalArgumentException("ZoomTile status out of bounds: " + status);
            }
            if (status != STATUS_READY) {
                return new ZoomTile(cx, cz, revision, status, 0, 0, EMPTY);
            }
            int partIndex = buf.readVarInt();
            int partCount = buf.readVarInt();
            if (partCount < 1 || partCount > MAX_PARTS || partIndex < 0 || partIndex >= partCount) {
                throw new IllegalArgumentException("ZoomTile framing out of bounds: " + partIndex + "/" + partCount);
            }
            byte[] data = buf.readByteArray(MAX_PART_BYTES);
            return new ZoomTile(cx, cz, revision, status, partIndex, partCount, data);
        });

        public static ZoomTile statusOnly(int cx, int cz, long revision, byte status) {
            return new ZoomTile(cx, cz, revision, status, 0, 0, EMPTY);
        }

        /** Exact encoded wire bytes including packet framing overhead, for strict pacing. */
        public int wireSize() {
            int bytes = FRAME_OVERHEAD + varIntSize(cx) + varIntSize(cz) + varLongSize(revision) + 1;
            if (status != STATUS_READY) return bytes;
            return bytes + varIntSize(partIndex) + varIntSize(partCount) + varIntSize(data.length) + data.length;
        }

        @Override public Type<ZoomTile> type() { return TYPE; }
    }

    /**
     * The places a world draws finer from afar than the ground round them (see {@link Far.Sight}), sent when a player's far terrain
     * starts, only where there are any. A client without this channel draws them as the ground.
     */
    public record FarSights(java.util.List<Far.Sight> sights) implements CustomPacketPayload {
        public static final int MAX_SIGHTS = 1024;
        public static final Type<FarSights> TYPE = new Type<>(id("far_sights"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FarSights> CODEC = StreamCodec.of((buf, p) -> {
            int count = Math.min(p.sights.size(), MAX_SIGHTS);
            buf.writeVarInt(count);
            for (Far.Sight sight : p.sights.subList(0, count)) {
                buf.writeInt(sight.x());
                buf.writeInt(sight.z());
                buf.writeVarInt(sight.radius());
                buf.writeVarInt(sight.finer());
            }
        }, buf -> {
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_SIGHTS) throw new IllegalArgumentException("Too many far sights: " + count);
            java.util.List<Far.Sight> sights = new java.util.ArrayList<>(count);
            for (int i = 0; i < count; i++) sights.add(new Far.Sight(buf.readInt(), buf.readInt(), buf.readVarInt(), buf.readVarInt()));
            return new FarSights(java.util.List.copyOf(sights));
        });
        @Override public Type<FarSights> type() { return TYPE; }
    }

    /** Version of this group of payloads; NeoForge refuses a connection whose two sides differ. */
    public static final String VERSION = "cubic-4";

    public static void register(Payloads registrar) {
        registrar.toClient(CubeData.TYPE, CubeData.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.cube(p); });
        registrar.toClient(CubeUnload.TYPE, CubeUnload.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.unload(p); });
        registrar.toClient(BlockChanges.TYPE, BlockChanges.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.changes(p); });
        registrar.toClient(ColumnTops.TYPE, ColumnTops.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.tops(p); });
        registrar.toClient(FarColumnData.TYPE, FarColumnData.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.far(p); });
        registrar.toClient(EarthScale.TYPE, EarthScale.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.scale(p); });
        registrar.toServer(FarRequest.TYPE, FarRequest.CODEC, (p, player) -> {
            if (CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld world) world.far().request(player, p.keys());
        });
        registrar.toServer(FarPreviewRequest.TYPE, FarPreviewRequest.CODEC, (p, player) -> {
            if (CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld world) world.far().requestPreviews(player, p.keys());
        });
        // Optional zoom patch channels: clients or servers without them connect normally and stay LOD.
        registrar.optionalToClient(ZoomCaps.TYPE, ZoomCaps.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.zoomCaps(p); });
        registrar.optionalToClient(ZoomPlan.TYPE, ZoomPlan.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.zoomPlan(p); });
        registrar.optionalToClient(ZoomTile.TYPE, ZoomTile.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.zoomTile(p); });
        registrar.optionalToServer(ZoomAim.TYPE, ZoomAim.CODEC, (p, player) -> {
            if (CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld world) world.zoom().handleAim(player, p);
        });
        registrar.optionalToServer(ZoomRetry.TYPE, ZoomRetry.CODEC, (p, player) -> {
            if (CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld world) world.zoom().handleRetry(player, p);
        });
        // Without it a world's sights are drawn as the ground round them.
        registrar.optionalToClient(FarSights.TYPE, FarSights.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.farSights(p); });
        // Optional far-request channels: without them the client waits ten seconds for what does not come, as before.
        registrar.optionalToClient(FarRefused.TYPE, FarRefused.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.farRefused(p); });
        registrar.optionalToServer(FarForget.TYPE, FarForget.CODEC, (p, player) -> {
            if (CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld world) world.far().forget(player, p.keys());
        });
        // Without it far water goes by the voxels its column came in, as before.
        registrar.optionalToClient(FarDeepColumn.TYPE, FarDeepColumn.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.far(p.column()); });
        // Without these the server sends again whatever is asked for, as before.
        registrar.optionalToClient(FarAsOf.TYPE, FarAsOf.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.farAsOf(p); });
        registrar.optionalToClient(FarSame.TYPE, FarSame.CODEC, p -> { if (Loader.INSTANCE.isClient()) CubicClientReceiver.farSame(p); });
        registrar.optionalToServer(FarCheck.TYPE, FarCheck.CODEC, (p, player) -> {
            if (CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld world) world.far().check(player, p);
        });
    }
}

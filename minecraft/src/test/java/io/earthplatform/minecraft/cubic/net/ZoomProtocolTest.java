package io.earthplatform.minecraft.cubic.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeLight;
import io.earthplatform.minecraft.cubic.zoom.ZoomAntiXray;
import io.earthplatform.minecraft.cubic.zoom.ZoomReducedHalo;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileAssembler;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import io.earthplatform.minecraft.cubic.zoom.ZoomWire;
import io.earthplatform.minecraft.platform.Payloads;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Verifies optional channel registration, byte-identical backward compatibility of {@link CubePayloads.EarthScale}
 * and {@link CubePayloads#VERSION}, round-trip codecs for all zoom payloads (including framed {@link CubePayloads.ZoomTile}
 * and {@link CubePayloads.ZoomRetry}), raw wire palette absence of hidden ores, lossless reduced halos into
 * {@link CubeLight}, bounded {@link ZoomTileAssembler} reassembly, and malformed packet rejection.
 */
class ZoomProtocolTest {
    private static Registry<Biome> biomes;
    private static RegistryAccess.Frozen registryAccess;

    @BeforeAll static void setup() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> registry.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        biomes = registry.freeze();
        registryAccess = new RegistryAccess.ImmutableRegistryAccess(List.of(biomes)).freeze();
    }

    private static RegistryFriendlyByteBuf buf() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), registryAccess);
    }

    /** Parses the raw wire block-state palette IDs written by {@link net.minecraft.world.level.chunk.LevelChunkSection#write}. */
    private static Set<Integer> readRawSectionPaletteIds(byte[] sectionBytes) {
        return WirePalettes.section(sectionBytes);
    }

    @Test void earthScaleAndProtocolVersionRemainByteIdentical() {
        assertEquals("cubic-4", CubePayloads.VERSION, "protocol version must stay cubic-4");

        CubePayloads.EarthScale payload = new CubePayloads.EarthScale(1.25, true, MercatorGrid.PROJECTION_ID);
        RegistryFriendlyByteBuf out = buf();
        CubePayloads.EarthScale.CODEC.encode(out, payload);

        RegistryFriendlyByteBuf expected = buf();
        expected.writeDouble(1.25);
        expected.writeBoolean(true);
        expected.writeUtf(MercatorGrid.PROJECTION_ID, 64);

        byte[] actualBytes = new byte[out.readableBytes()];
        out.getBytes(0, actualBytes);
        byte[] expectedBytes = new byte[expected.readableBytes()];
        expected.getBytes(0, expectedBytes);
        assertArrayEquals(expectedBytes, actualBytes, "EarthScale wire format must stay byte-identical");

        CubePayloads.EarthScale decoded = CubePayloads.EarthScale.CODEC.decode(out);
        assertEquals(payload, decoded);
    }

    @Test void zoomPayloadsRegisterOnlyAsOptionalChannels() {
        List<CustomPacketPayload.Type<?>> reqS2C = new ArrayList<>();
        List<CustomPacketPayload.Type<?>> reqC2S = new ArrayList<>();
        List<CustomPacketPayload.Type<?>> optS2C = new ArrayList<>();
        List<CustomPacketPayload.Type<?>> optC2S = new ArrayList<>();

        Payloads spy = new Payloads() {
            @Override public <T extends CustomPacketPayload> Payloads toClient(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, Consumer<T> handler) {
                reqS2C.add(type); return this;
            }
            @Override public <T extends CustomPacketPayload> Payloads toServer(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
                reqC2S.add(type); return this;
            }
            @Override public <T extends CustomPacketPayload> Payloads optionalToClient(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, Consumer<T> handler) {
                optS2C.add(type); return this;
            }
            @Override public <T extends CustomPacketPayload> Payloads optionalToServer(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
                optC2S.add(type); return this;
            }
        };

        CubePayloads.register(spy);

        // Existing required channels remain untouched.
        assertTrue(reqS2C.contains(CubePayloads.EarthScale.TYPE));
        assertTrue(reqS2C.contains(CubePayloads.CubeData.TYPE));
        assertTrue(reqC2S.contains(CubePayloads.FarRequest.TYPE));

        // All zoom payloads are strictly optional.
        assertFalse(reqS2C.contains(CubePayloads.ZoomCaps.TYPE));
        assertFalse(reqS2C.contains(CubePayloads.ZoomPlan.TYPE));
        assertFalse(reqS2C.contains(CubePayloads.ZoomTile.TYPE));
        assertFalse(reqC2S.contains(CubePayloads.ZoomAim.TYPE));
        assertFalse(reqC2S.contains(CubePayloads.ZoomRetry.TYPE));

        // So are the far terrain's, which came later.
        assertFalse(reqS2C.contains(CubePayloads.FarRefused.TYPE));
        assertFalse(reqS2C.contains(CubePayloads.FarDeepColumn.TYPE));
        assertFalse(reqS2C.contains(CubePayloads.FarSights.TYPE));
        assertFalse(reqC2S.contains(CubePayloads.FarForget.TYPE));

        assertEquals(List.of(CubePayloads.ZoomCaps.TYPE, CubePayloads.ZoomPlan.TYPE, CubePayloads.ZoomTile.TYPE, CubePayloads.FarSights.TYPE, CubePayloads.FarRefused.TYPE,
                CubePayloads.FarDeepColumn.TYPE, CubePayloads.FarAsOf.TYPE, CubePayloads.FarSame.TYPE), optS2C);
        assertEquals(List.of(CubePayloads.ZoomAim.TYPE, CubePayloads.ZoomRetry.TYPE, CubePayloads.FarForget.TYPE, CubePayloads.FarCheck.TYPE), optC2S);
    }

    @Test void zoomCapsAimRetryAndPlanRoundTripAndValidateBounds() {
        RegistryFriendlyByteBuf b = buf();
        CubePayloads.ZoomCaps caps = new CubePayloads.ZoomCaps(true, true, 64, 12, 7);
        CubePayloads.ZoomCaps.CODEC.encode(b, caps);
        assertEquals(caps, CubePayloads.ZoomCaps.CODEC.decode(b));

        // Active aim
        b = buf();
        CubePayloads.ZoomAim active = new CubePayloads.ZoomAim(true, 100.5, 80.25, -40.75, 0.0, -0.2, 0.98, 10.0F, 48, 1.5e-7F, 128.0, 42);
        CubePayloads.ZoomAim.CODEC.encode(b, active);
        assertEquals(active, CubePayloads.ZoomAim.CODEC.decode(b));

        // Clear aim is compact
        b = buf();
        CubePayloads.ZoomAim clear = CubePayloads.ZoomAim.clear(43);
        CubePayloads.ZoomAim.CODEC.encode(b, clear);
        assertTrue(b.readableBytes() <= 8, "clear aim packet should be compact");
        CubePayloads.ZoomAim decodedClear = CubePayloads.ZoomAim.CODEC.decode(b);
        assertFalse(decodedClear.active());
        assertEquals(43, decodedClear.sequence());

        // ZoomRetry round-trip and bounds
        b = buf();
        CubePayloads.ZoomRetry retry = new CubePayloads.ZoomRetry(42, new long[] {CubeKey.column(1, 2), CubeKey.column(-3, 4)});
        CubePayloads.ZoomRetry.CODEC.encode(b, retry);
        CubePayloads.ZoomRetry decodedRetry = CubePayloads.ZoomRetry.CODEC.decode(b);
        assertEquals(42, decodedRetry.planSequence());
        assertArrayEquals(retry.columns(), decodedRetry.columns());

        RegistryFriendlyByteBuf badRetry = buf();
        badRetry.writeVarInt(1);
        badRetry.writeVarInt(CubePayloads.ZoomRetry.MAX_COLUMNS + 1);
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.ZoomRetry.CODEC.decode(badRetry));

        // Plan hit & empty + exact wireSize
        b = buf();
        CubePayloads.ZoomPlan plan = new CubePayloads.ZoomPlan(42, 7, true, 1234.5, 70.0, -567.25, 48, new long[] {10L, 20L, 30L});
        CubePayloads.ZoomPlan.CODEC.encode(b, plan);
        assertEquals(b.readableBytes() + CubePayloads.ZoomPlan.PACKET_OVERHEAD, plan.wireSize(), "ZoomPlan.wireSize matches payload + packet framing overhead");
        CubePayloads.ZoomPlan decodedPlan = CubePayloads.ZoomPlan.CODEC.decode(b);
        assertEquals(42, decodedPlan.sequence());
        assertEquals(7, decodedPlan.capsRevision());
        assertTrue(decodedPlan.active());
        assertEquals(1234.5, decodedPlan.hitX());
        assertArrayEquals(new long[] {10L, 20L, 30L}, decodedPlan.columns());

        b = buf();
        CubePayloads.ZoomPlan emptyPlan = CubePayloads.ZoomPlan.empty(43, 7);
        CubePayloads.ZoomPlan.CODEC.encode(b, emptyPlan);
        assertEquals(b.readableBytes() + CubePayloads.ZoomPlan.PACKET_OVERHEAD, emptyPlan.wireSize());
        CubePayloads.ZoomPlan decodedEmpty = CubePayloads.ZoomPlan.CODEC.decode(b);
        assertFalse(decodedEmpty.active());
        assertEquals(0, decodedEmpty.columns().length);

        // Non-finite hit coordinates rejected on decode
        RegistryFriendlyByteBuf nanPlan = buf();
        nanPlan.writeVarInt(1); nanPlan.writeVarInt(1); nanPlan.writeBoolean(true);
        nanPlan.writeDouble(Double.NaN); nanPlan.writeDouble(0); nanPlan.writeDouble(0);
        nanPlan.writeVarInt(48); nanPlan.writeVarInt(0);
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.ZoomPlan.CODEC.decode(nanPlan));
    }

    @Test void zoomTileWireHasZeroHiddenOreIdsInRawSerializedPaletteAndLosslessReducedHalosInCubeLight() {
        @SuppressWarnings("unchecked")
        PalettedContainer<BlockState>[] states = new PalettedContainer[9];
        @SuppressWarnings("unchecked")
        PalettedContainerRO<Holder<Biome>>[] biomeArr = new PalettedContainerRO[9];
        Holder<Biome> plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        for (int i = 0; i < 9; i++) {
            states[i] = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
            biomeArr[i] = new PalettedContainer<>(biomes.asHolderIdMap(), plains, PalettedContainer.Strategy.SECTION_BIOMES);
        }
        // Center cube (index 4): expose top layer y=15 to air, bury DIAMOND_ORE at (5,5,5) inside stone, expose COAL_ORE at (5,14,5).
        BlockState[] centerVoxels = new BlockState[4096];
        Arrays.fill(centerVoxels, Blocks.STONE.defaultBlockState());
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) centerVoxels[(15 << 8) | (z << 4) | x] = Blocks.AIR.defaultBlockState();
        centerVoxels[(5 << 8) | (5 << 4) | 5] = Blocks.DIAMOND_ORE.defaultBlockState();
        centerVoxels[(14 << 8) | (5 << 4) | 5] = Blocks.COAL_ORE.defaultBlockState();
        centerVoxels[(14 << 8) | (6 << 4) | 6] = Blocks.WATER.defaultBlockState();

        // Filter off-array (same contract as ZoomSource.hide) and materialize a BRAND-NEW PalettedContainer from post-filter voxels!
        int hidden = ZoomAntiXray.filter(new ZoomAntiXray.Box<BlockState>() {
            @Override public int width() { return 16; }
            @Override public int height() { return 16; }
            @Override public int depth() { return 16; }
            @Override public BlockState get(int x, int y, int z) { return centerVoxels[(y << 8) | (z << 4) | x]; }
            @Override public void set(int x, int y, int z, BlockState value) { centerVoxels[(y << 8) | (z << 4) | x] = value; }
        }, s -> s.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), s -> !s.isAir(), y -> Blocks.STONE.defaultBlockState());
        assertEquals(1, hidden);

        PalettedContainer<BlockState> freshCenter = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            BlockState st = centerVoxels[(y << 8) | (z << 4) | x];
            if (st != Blocks.STONE.defaultBlockState()) freshCenter.set(x, y, z, st);
        }
        states[4] = freshCenter;

        // Reduced topHalo: (8,0,8) has BOTH opacity=15 AND emission=10; (9,0,8) has opacity=0 AND emission=10.
        byte[][] topHalo = new byte[9][];
        byte[] topRaw = new byte[ZoomReducedHalo.VOLUME];
        topRaw[(0 << 8) | (8 << 4) | 8] = ZoomReducedHalo.pack(15, 10);
        topRaw[(0 << 8) | (9 << 4) | 8] = ZoomReducedHalo.pack(0, 10);
        topHalo[4] = ZoomReducedHalo.encodeRaw(topRaw);

        int[][] tops = new int[9][256];
        for (int c = 0; c < 9; c++) for (int b = 0; b < 256; b++) tops[c][b] = 64 + (b & 7) - (b >> 5);

        ZoomTileData raw = new ZoomTileData(10, -20, 4, 4, ZoomTileData.Status.READY, states, biomeArr, tops, 1234L, hidden, topHalo, null);
        ZoomWire.EncodedTile encoded = ZoomWire.encodeTile(raw, 99L);
        byte[] body = encoded.body();

        // 1. Inspect the RAW serialized wire palette bytes directly: hidden DIAMOND_ORE ID MUST BE COMPLETELY ABSENT!
        int diamondOreId = Block.BLOCK_STATE_REGISTRY.getId(Blocks.DIAMOND_ORE.defaultBlockState());
        int coalOreId = Block.BLOCK_STATE_REGISTRY.getId(Blocks.COAL_ORE.defaultBlockState());
        ByteBuf inspectBuf = Unpooled.wrappedBuffer(body);
        try {
            FriendlyByteBuf f = new FriendlyByteBuf(inspectBuf);
            assertEquals(4, f.readVarInt()); // minY
            assertEquals(4, f.readVarInt()); // maxY
            int secCount = f.readVarInt();
            assertEquals(9, secCount);
            boolean sawCoalInCenterPalette = false;
            for (int i = 0; i < secCount; i++) {
                byte[] secBytes = f.readByteArray();
                Set<Integer> paletteIds = readRawSectionPaletteIds(secBytes);
                assertFalse(paletteIds.contains(diamondOreId),
                        "raw serialized wire palette for section " + i + " must NOT contain hidden DIAMOND_ORE id " + diamondOreId);
                if (i == 4 && paletteIds.contains(coalOreId)) sawCoalInCenterPalette = true;
            }
            assertTrue(sawCoalInCenterPalette, "exposed COAL_ORE id must be present in center palette");
        } finally {
            inspectBuf.release();
        }

        // 2. Round-trip framed wire payload through CODEC and ZoomTileAssembler.
        List<CubePayloads.ZoomTile> frames = encoded.frames(ZoomWire.DEFAULT_MAX_FRAME_WIRE_BYTES);
        assertFalse(frames.isEmpty());
        ZoomTileAssembler assembler = new ZoomTileAssembler();
        byte[] reassembled = null;
        for (CubePayloads.ZoomTile frame : frames) {
            RegistryFriendlyByteBuf wireBuf = buf();
            CubePayloads.ZoomTile.CODEC.encode(wireBuf, frame);
            assertEquals(wireBuf.readableBytes() + CubePayloads.ZoomTile.FRAME_OVERHEAD, frame.wireSize(), "ZoomTile.wireSize matches payload + frame overhead");
            assertTrue(frame.wireSize() <= ZoomWire.DEFAULT_MAX_FRAME_WIRE_BYTES, "frame respects wire cap");
            CubePayloads.ZoomTile received = CubePayloads.ZoomTile.CODEC.decode(wireBuf);
            assertEquals(10, received.cx());
            assertEquals(-20, received.cz());
            assertEquals(99L, received.revision());
            reassembled = assembler.accept(received, 1_000L);
        }
        assertNotNull(reassembled);
        ZoomTileData decoded = ZoomWire.decodeBody(10, -20, reassembled, biomes);
        assertEquals(ZoomTileData.Status.READY, decoded.status());
        assertEquals(Blocks.STONE.defaultBlockState(), decoded.states()[4].get(5, 5, 5));
        assertEquals(Blocks.COAL_ORE.defaultBlockState(), decoded.states()[4].get(5, 14, 5));
        assertEquals(Blocks.WATER.defaultBlockState(), decoded.states()[4].get(6, 14, 6));
        assertArrayEquals(tops[4], decoded.tops()[4]);

        // 3. Feed decoded lossless reduced topHalo into CubeLight and verify BOTH opacity=15 AND emission=10 take effect!
        @SuppressWarnings("unchecked")
        PalettedContainer<BlockState>[] neighStates = new PalettedContainer[27];
        byte[][] reducedHalos = new byte[27][];
        for (int i = 0; i < 9; i++) neighStates[9 + i] = decoded.states()[i];
        reducedHalos[18 + 4] = ZoomReducedHalo.decode(decoded.topHalo()[4]); // directly above center cube
        // Set tops to 80 (topHalo y=0 is world y=80, so sky=15 sits at y >= 81 directly above topHalo y=0).
        int[][] roofTops = new int[9][256];
        for (int c = 0; c < 9; c++) Arrays.fill(roofTops[c], 80);
        CubeLight.Field field = CubeLight.light(neighStates, roofTops, 4, true, reducedHalos);
        byte[] centerLight = CubeLight.centre(field);
        // 1. At (8,15,8) directly beneath topHalo's (8,0,8) packed(op=15, em=10): block light spreads from 10 to 9.
        int underOpaque = centerLight[(15 << 8) | (8 << 4) | 8] & 0xFF;
        assertEquals(9, underOpaque & 0xF, "block light 10 from opaque reduced halo spreads to 9 in air below");
        // 2. Inside topHalo y=0 (field y=32): opaque (op=15, em=10) at (24,32,24) blocks skylight (sky=0),
        //    whereas transparent (op=0, em=10) at (25,32,24) lets skylight spread from y=33 (sky=14)!
        assertEquals(0, field.sky[CubeLight.index(24, 32, 24)] & 0xFF, "op=15 reduced halo voxel blocks skylight while emitting block light");
        assertEquals(14, field.sky[CubeLight.index(25, 32, 24)] & 0xFF, "op=0 reduced halo voxel passes skylight");
        assertEquals(10, field.block[CubeLight.index(24, 32, 24)] & 0xFF, "op=15 reduced halo voxel retains exact emission 10");
    }

    @Test void framedZoomTileMultiPartReassemblyBoundsStaleRevisionAndTimeout() {
        byte[] bigBody = new byte[15_000];
        for (int i = 0; i < bigBody.length; i++) bigBody[i] = (byte) (i * 31 + 7);
        int cap = 4096;
        List<CubePayloads.ZoomTile> frames = ZoomWire.frame(5, -7, 10L, CubePayloads.ZoomTile.STATUS_READY, bigBody, cap);
        assertTrue(frames.size() >= 4, "15 KiB body splits into >= 4 bounded frames");
        for (CubePayloads.ZoomTile f : frames) {
            assertTrue(f.wireSize() <= cap, "every frame wireSize <= cap: " + f.wireSize());
        }

        ZoomTileAssembler assembler = new ZoomTileAssembler();
        // Deliver out of order + duplicate part + stale lower revision -> must still assemble cleanly!
        assertNull(assembler.accept(frames.get(2), 1_000L));
        assertNull(assembler.accept(frames.get(2), 1_001L), "duplicate part ignored");
        // Stale revision 9 ignored while revision 10 is pending
        CubePayloads.ZoomTile stale = new CubePayloads.ZoomTile(5, -7, 9L, CubePayloads.ZoomTile.STATUS_READY, 0, frames.size(), new byte[] {1});
        assertNull(assembler.accept(stale, 1_002L));
        assertEquals(1, assembler.pendingCount());

        for (int i = 0; i < frames.size(); i++) {
            if (i == 2) continue;
            byte[] res = assembler.accept(frames.get(i), 1_003L + i);
            if (i == frames.size() - 1) {
                assertArrayEquals(bigBody, res, "reassembled bytes match exact body");
            } else {
                assertNull(res);
            }
        }
        assertEquals(0, assembler.pendingCount());
        assertEquals(0L, assembler.bufferedBytes());

        // Timeout pruning removes abandoned partial assemblies
        assertNull(assembler.accept(frames.get(0), 10_000L));
        assertEquals(1, assembler.pendingCount());
        assembler.prune(new LongOpenHashSet(new long[] {CubeKey.column(5, -7)}), 10_000L + ZoomTileAssembler.TIMEOUT_NANOS + 1L);
        assertEquals(0, assembler.pendingCount(), "expired partial pruned");
        assertEquals(0L, assembler.bufferedBytes());

        // Unwanted pruning removes partials no longer in wanted set
        assertNull(assembler.accept(frames.get(0), 20_000L));
        assembler.prune(new LongOpenHashSet(new long[] {CubeKey.column(99, 99)}), 20_001L);
        assertEquals(0, assembler.pendingCount(), "unwanted partial pruned");
        assertEquals(0L, assembler.bufferedBytes());
    }

    @Test void zoomWireAndCodecRejectMalformedHeightsIntOverflowCoordsAndParts() {
        // 1. 32-bit int overflow in maxY - minY + 1 (minY=MIN_VALUE, maxY=MAX_VALUE -> wraps to 0 in 32-bit int!)
        ByteBuf overflowRaw = Unpooled.buffer();
        try {
            FriendlyByteBuf f = new FriendlyByteBuf(overflowRaw);
            f.writeVarInt(Integer.MIN_VALUE);
            f.writeVarInt(Integer.MAX_VALUE);
            f.writeVarInt(0);
            byte[] overflowBytes = new byte[overflowRaw.readableBytes()];
            overflowRaw.getBytes(0, overflowBytes);
            assertThrows(IllegalArgumentException.class, () -> ZoomWire.decodeBody(0, 0, overflowBytes, biomes),
                    "32-bit height overflow must be rejected");
        } finally {
            overflowRaw.release();
        }

        // 2. Height > MAX_HEIGHT rejected
        ByteBuf tallRaw = Unpooled.buffer();
        try {
            FriendlyByteBuf f = new FriendlyByteBuf(tallRaw);
            f.writeVarInt(0);
            f.writeVarInt(CubePayloads.ZoomTile.MAX_HEIGHT + 5);
            byte[] tallBytes = new byte[tallRaw.readableBytes()];
            tallRaw.getBytes(0, tallBytes);
            assertThrows(IllegalArgumentException.class, () -> ZoomWire.decodeBody(0, 0, tallBytes, biomes));
        } finally {
            tallRaw.release();
        }

        // 3. Out-of-bounds coords and bad partIndex/partCount rejected on wire codec
        RegistryFriendlyByteBuf badCoords = buf();
        badCoords.writeVarInt(CubePayloads.ZoomTile.MAX_COORD + 1);
        badCoords.writeVarInt(0);
        badCoords.writeVarLong(1L);
        badCoords.writeByte(CubePayloads.ZoomTile.STATUS_TALL);
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.ZoomTile.CODEC.decode(badCoords));

        RegistryFriendlyByteBuf badParts = buf();
        badParts.writeVarInt(0);
        badParts.writeVarInt(0);
        badParts.writeVarLong(1L);
        badParts.writeByte(CubePayloads.ZoomTile.STATUS_READY);
        badParts.writeVarInt(3); // partIndex == partCount -> invalid!
        badParts.writeVarInt(3);
        badParts.writeByteArray(new byte[] {1});
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.ZoomTile.CODEC.decode(badParts));
    }

    private static byte[] bodyWithY(int minY, int maxY) {
        RegistryFriendlyByteBuf b = buf();
        b.writeVarInt(minY);
        b.writeVarInt(maxY);
        b.writeVarInt(0);
        byte[] out = new byte[b.readableBytes()];
        b.readBytes(out);
        return out;
    }

    private static RegistryFriendlyByteBuf tileFrame(int cx, int cz) {
        RegistryFriendlyByteBuf b = buf();
        b.writeVarInt(cx);
        b.writeVarInt(cz);
        b.writeVarLong(1L);
        b.writeByte(CubePayloads.ZoomTile.STATUS_READY);
        b.writeVarInt(0);
        b.writeVarInt(1);
        b.writeByteArray(new byte[] {1});
        return b;
    }

    @Test void integerMinValueCoordinatesAreRejectedBySignedChecks() {
        // Math.abs(Integer.MIN_VALUE) is negative and used to slip past "> MAX_COORD".
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.ZoomTile.CODEC.decode(tileFrame(Integer.MIN_VALUE, 0)));
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.ZoomTile.CODEC.decode(tileFrame(0, Integer.MIN_VALUE)));
        assertThrows(IllegalArgumentException.class, () -> CubePayloads.ZoomTile.CODEC.decode(tileFrame(CubePayloads.ZoomTile.MAX_COORD + 1, 0)));
        assertEquals(-CubePayloads.ZoomTile.MAX_COORD, CubePayloads.ZoomTile.CODEC.decode(tileFrame(-CubePayloads.ZoomTile.MAX_COORD, 0)).cx());
        byte[] body = bodyWithY(4, 4);
        assertThrows(IllegalArgumentException.class, () -> ZoomWire.decodeBody(Integer.MIN_VALUE, 0, body, biomes));
        assertThrows(IllegalArgumentException.class, () -> ZoomWire.decodeBody(0, Integer.MIN_VALUE, body, biomes));
    }

    @Test void outOfRangeAbsoluteTileYIsRejectedBeforeDecodingSections() {
        int max = CubePayloads.ZoomTile.MAX_CUBE_Y;
        assertTrue(max <= CubeKeyLimits.MAX_CUBE_Y && ((long) max << 4) + 15 < Integer.MAX_VALUE, "block-Y shift never overflows");
        // A 2-cube-high range at the very top of int would pass the height check and wrap an inclusive Y loop forever.
        for (int[] range : new int[][] {
                {Integer.MAX_VALUE - 1, Integer.MAX_VALUE}, {Integer.MAX_VALUE, Integer.MAX_VALUE},
                {Integer.MIN_VALUE, Integer.MIN_VALUE + 1}, {max, max + 1}, {-max - 1, -max}}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> ZoomWire.decodeBody(0, 0, bodyWithY(range[0], range[1]), biomes), "range " + range[0] + ".." + range[1]);
            assertTrue(e.getMessage().contains("Y out of bounds"), e.getMessage());
        }
        ZoomTileData huge = ZoomTileData.empty(0, 0, Integer.MAX_VALUE - 1, Integer.MAX_VALUE, ZoomTileData.Status.READY, 0L);
        assertThrows(IllegalArgumentException.class, () -> ZoomWire.encodeBody(huge));
    }

    /** CubeKey packs Y in 20 signed bits. */
    private static final class CubeKeyLimits {
        static final int MAX_CUBE_Y = (1 << 19) - 1;
    }

    @Test void maxTileBodyFramesWithinMaxPartsAtTheMinimumTwoKibFrameCap() {
        int minFrame = 2 * 1024; // the legal minimum 4 KiB player cap, halved under nearWaiting
        byte[] maxBody = new byte[CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES];
        List<CubePayloads.ZoomTile> frames = ZoomWire.frame(-1_999_999, 1_999_999, Long.MAX_VALUE, CubePayloads.ZoomTile.STATUS_READY, maxBody, minFrame);
        assertTrue(frames.size() <= CubePayloads.ZoomTile.MAX_PARTS, "frames=" + frames.size());
        int total = 0;
        for (CubePayloads.ZoomTile f : frames) {
            assertTrue(f.wireSize() <= minFrame, "frame " + f.partIndex() + " wireSize " + f.wireSize() + " > " + minFrame);
            RegistryFriendlyByteBuf wire = buf();
            CubePayloads.ZoomTile.CODEC.encode(wire, f);
            assertEquals(f.data().length, CubePayloads.ZoomTile.CODEC.decode(wire).data().length, "decodes under MAX_PARTS");
            wire.release();
            total += f.data().length;
        }
        assertEquals(maxBody.length, total);
        // A body that needs more than MAX_PARTS frames at this cap is refused, never framed with oversized parts.
        assertThrows(IllegalArgumentException.class,
                () -> ZoomWire.frame(0, 0, 1L, CubePayloads.ZoomTile.STATUS_READY, new byte[CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES], 1024));
    }

    @Test void expiredPartialUnderPressureNeverLeaksBufferedBytesAndReportsDrops() {
        List<long[]> drops = new ArrayList<>();
        ZoomTileAssembler asm = new ZoomTileAssembler((col, rev) -> drops.add(new long[] {col, rev}));
        int part = CubePayloads.ZoomTile.MAX_PART_BYTES;
        long a = CubeKey.column(1, 1), b = CubeKey.column(2, 2);
        assertNull(asm.accept(new CubePayloads.ZoomTile(1, 1, 7L, CubePayloads.ZoomTile.STATUS_READY, 0, 2, new byte[part]), 0L));
        // Fill the aggregate buffer with several legal, incomplete tiles. No single tile can hold 8 MiB.
        int partsPerColumn = CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES / part;
        long remaining = ZoomTileAssembler.MAX_TOTAL_BYTES - part;
        for (int i = 0; remaining > 0; i++) {
            int length = (int) Math.min(remaining, part);
            int cx = 2 + i / partsPerColumn;
            assertNull(asm.accept(new CubePayloads.ZoomTile(cx, 2, 3L, CubePayloads.ZoomTile.STATUS_READY,
                    i % partsPerColumn, partsPerColumn + 1, new byte[length]), 0L));
            remaining -= length;
        }
        assertEquals(ZoomTileAssembler.MAX_TOTAL_BYTES, asm.bufferedBytes());
        // Long after the timeout, A's last part arrives while the buffer is under pressure.
        long later = ZoomTileAssembler.TIMEOUT_NANOS + 1L;
        assertNull(asm.accept(new CubePayloads.ZoomTile(1, 1, 7L, CubePayloads.ZoomTile.STATUS_READY, 1, 2, new byte[part]), later),
                "A's stale part 0 expired, so its part 1 starts a fresh partial instead of completing a detached one");
        assertEquals(1, asm.pendingCount());
        assertEquals(part, asm.bufferedBytes(), "only A's fresh part is buffered: zero leaked bytes");
        assertTrue(drops.stream().anyMatch(d -> d[0] == a && d[1] == 7L), "expired A reported for retry");
        assertTrue(drops.stream().anyMatch(d -> d[0] == b && d[1] == 3L), "expired B evicted and reported for retry");
        asm.remove(a);
        assertEquals(0L, asm.bufferedBytes(), "counter returns exactly to zero");
        assertEquals(0, asm.pendingCount());
    }

    @Test void capacityEvictionNeverEvictsTheIncomingColumnAndReportsVictims() {
        List<Long> dropped = new ArrayList<>();
        ZoomTileAssembler asm = new ZoomTileAssembler((col, rev) -> dropped.add(col));
        for (int i = 0; i < ZoomTileAssembler.MAX_PENDING; i++) {
            assertNull(asm.accept(new CubePayloads.ZoomTile(i, 0, 1L, CubePayloads.ZoomTile.STATUS_READY, 0, 2, new byte[64]), i));
        }
        // Column 0 is oldest, but touching it again moves it to the back of the LRU.
        assertNull(asm.accept(new CubePayloads.ZoomTile(0, 0, 1L, CubePayloads.ZoomTile.STATUS_READY, 0, 3, new byte[64]), 100L));
        assertTrue(dropped.isEmpty(), "a newer framing of the same column replaces it without a drop");
        assertNull(asm.accept(new CubePayloads.ZoomTile(999, 0, 1L, CubePayloads.ZoomTile.STATUS_READY, 0, 2, new byte[64]), 101L));
        assertEquals(List.of(CubeKey.column(1, 0)), dropped, "the least recently used OTHER column is evicted and reported");
        assertEquals(ZoomTileAssembler.MAX_PENDING, asm.pendingCount());
        assertEquals(64L * ZoomTileAssembler.MAX_PENDING, asm.bufferedBytes());
    }
}

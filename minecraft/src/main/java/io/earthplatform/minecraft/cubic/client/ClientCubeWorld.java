package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.compat.CubicMaps;
import io.earthplatform.minecraft.cubic.compat.FlywheelCompat;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import io.earthplatform.minecraft.platform.ClientPlatform;
import io.earthplatform.minecraft.platform.Platform;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** Client copy of the cubes the server streamed to this player, plus their meshes. */
public final class ClientCubeWorld extends CubeWorld {
    private final ClientLevel client;
    private final Registry<Biome> biomes;
    final CubeRenderer renderer;
    private final FarRequestLink farLink = new FarRequestLink(
            () -> ClientPlatform.INSTANCE.canSendToServer(CubePayloads.FarForget.TYPE), Platform.INSTANCE::sendToServer);
    private final FarRenderer far;
    private final Object localPipeToken;
    private boolean drainingLocalPipe;
    @Nullable private Object shaderIds;

    public ClientCubeWorld(ClientLevel level) {
        // Shared reads: Flywheel's workers read blocks and light while they build and relight machines.
        super(level, true);
        this.client = level;
        this.biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        this.localPipeToken = LocalPipe.attach(level.dimension(), () -> Minecraft.getInstance().execute(this::drainLocalPipe));
        this.renderer = new CubeRenderer(this);
        this.far = new FarRenderer(this);
    }

    /** The store for the level the player is in, created on first use. */
    @Nullable public static ClientCubeWorld current() { return attach(Minecraft.getInstance().level); }

    @Nullable public static ClientCubeWorld attach(@Nullable ClientLevel level) {
        if (level == null || !Cubic.isCubic(level.dimension())) return null;
        CubeWorld existing = CubicLevel.of(level);
        if (existing instanceof ClientCubeWorld world) return world;
        ClientCubeWorld created = new ClientCubeWorld(level);
        ((CubicLevel) level).earthplatform$setCubes(created);
        return created;
    }

    public ClientLevel client() { return client; }
    public CubeRenderer renderer() { return renderer; }
    public FarRenderer far() { return far; }
    @Override public double earthMetresPerBlock() { return far.metresPerBlock(); }
    @Override @javax.annotation.Nullable public io.earthplatform.geography.globe.GlobeProjection earthProjection() { return far.projection(); }
    FarRequestLink farLink() { return farLink; }
    /** The server will not send these far columns now (see {@link FarRequestLink}). */
    public void farRefused(CubePayloads.FarRefused payload) { farLink.refused(payload); }

    /** Unknown columns count as open sky until the server sends their tops. */
    @Override protected int baselineTop(int x, int z) { return MIN_Y - 1; }

    @Override public void blockChanged(BlockPos pos) {}

    /** A cube a mod rewrote in place, such as an Axiom edit, is meshed again. */
    @Override protected void onRewritten(Cube cube) { renderer.cubeRewritten(cube.key); }

    /** Flywheel hears of it as of one a chunk stored, including one replacing another in the same block. */
    @Override protected void blockEntityStored(BlockEntity entity) { FlywheelCompat.blockEntityStored(client, entity); }

    @Override protected void onStateStored(Cube cube, BlockPos pos, BlockState old, BlockState state) {
        renderer.blockChanged(pos, old, state);
    }

    @Override public int getBrightness(LightLayer layer, BlockPos pos) {
        int light = renderer.light(pos, layer);
        return light >= 0 ? light : super.getBrightness(layer, pos);
    }

    /** Client thread: drains zero-copy singleplayer near-cube events delivered via {@link LocalPipe}. */
    public void drainLocalPipe() {
        if (drainingLocalPipe || !isOwnerThread() || renderer.isScheduling()) return;
        LocalPipe.clearWake(localPipeToken);
        if (!LocalPipe.hasCubes(localPipeToken)) return;
        drainingLocalPipe = true;
        try {
            for (LocalPipe.CubeEvent event; (event = LocalPipe.pollCube(localPipeToken)) != null; ) {
                if (event instanceof LocalPipe.CubeSection cube) {
                    receiveSection(cube.x(), cube.y(), cube.z(), cube.section(), cube.blockEntities());
                } else if (event instanceof LocalPipe.CubeUnloadEvent unload) {
                    unloadInternal(unload.keys());
                } else if (event instanceof LocalPipe.BlockChangesEvent changes) {
                    applyInternal(changes.changes());
                } else if (event instanceof LocalPipe.ColumnTopsEvent topsEvent) {
                    topsInternal(topsEvent.tops());
                }
            }
        } finally {
            drainingLocalPipe = false;
        }
    }

    public void receive(CubePayloads.CubeData payload) {
        drainLocalPipe();
        receiveSection(payload.x(), payload.y(), payload.z(), CubeCodec.readSection(payload.section(), biomes), payload.blockEntities());
    }

    private void receiveSection(int x, int y, int z, LevelChunkSection section, List<CompoundTag> blockEntities) {
        Cube cube = new Cube(x, y, z, section);
        Cube before = cubes.get(cube.key);
        adopt(cube);
        for (CompoundTag tag : blockEntities) {
            BlockEntity entity = getBlockEntity(new BlockPos(tag.getInt("x"), tag.getInt("y"), tag.getInt("z")), true);
            if (entity != null) Platform.INSTANCE.handleUpdateTag(entity, tag, client.registryAccess());
        }
        renderer.cubeArrived(cube.key, before);
        CubicMaps.columnChanged(client, cube.x, cube.z);
    }

    /**
     * Everything this client holds, as the packets that would bring it back: the far terrain's scale and
     * columns, each column's sky tops, then every cube with its block entities. A replay recorder (Flashback)
     * writes them into each snapshot, so playing a replay from any point rebuilds the world as it stood
     * there, rather than only what the server happened to send after it. Client thread.
     */
    public void snapshot(java.util.function.Consumer<net.minecraft.network.protocol.common.custom.CustomPacketPayload> out) {
        drainLocalPipe();
        far.snapshot(out);
        for (var entry : tops.long2ObjectEntrySet()) {
            long column = entry.getLongKey();
            out.accept(new CubePayloads.ColumnTops(CubeKey.columnX(column), CubeKey.columnZ(column), entry.getValue().clone()));
        }
        for (Cube cube : cubes.values()) {
            java.util.List<CompoundTag> entities = new java.util.ArrayList<>();
            for (BlockEntity entity : cube.blockEntities().values()) {
                if (entity.isRemoved()) continue;
                try {
                    CompoundTag tag = entity.getUpdateTag(client.registryAccess());
                    BlockPos pos = entity.getBlockPos();
                    tag.putInt("x", pos.getX()); tag.putInt("y", pos.getY()); tag.putInt("z", pos.getZ());
                    entities.add(tag);
                } catch (RuntimeException unsaved) {
                    // One block entity a mod cannot write on the client costs only that one in the replay.
                }
            }
            out.accept(new CubePayloads.CubeData(cube.x, cube.y, cube.z, CubeCodec.sectionBytes(cube.section), entities));
        }
    }

    public void unload(long[] keys) {
        drainLocalPipe();
        unloadInternal(keys);
    }

    private void unloadInternal(long[] keys) {
        for (long key : keys) {
            Cube cube = cubes.get(key);
            if (cube != null) forget(cube);
            renderer.drop(key, cube);
        }
    }

    public void apply(CubePayloads.BlockChanges payload) {
        drainLocalPipe();
        applyInternal(payload);
    }

    private void applyInternal(CubePayloads.BlockChanges payload) {
        for (CubePayloads.Change change : payload.changes()) {
            BlockPos pos = new BlockPos(change.x(), change.y(), change.z());
            if (Cubic.TRACE) io.earthplatform.minecraft.EarthPlatformMod.LOGGER.info("cubic: client change at {} -> {} (cube present: {})",
                    pos, Block.stateById(change.state()), cube(CubeKey.ofBlock(pos)) != null);
            if (cube(CubeKey.ofBlock(pos)) == null) continue;
            client.setServerVerifiedBlockState(pos, Block.stateById(change.state()), 19);
            CubicMaps.columnChanged(client, pos.getX() >> 4, pos.getZ() >> 4);
            if (change.blockEntity() != null) {
                BlockEntity entity = getBlockEntity(pos, true);
                if (entity != null) Platform.INSTANCE.handleUpdateTag(entity, change.blockEntity(), client.registryAccess());
            }
        }
    }

    public void tops(CubePayloads.ColumnTops payload) {
        drainLocalPipe();
        topsInternal(payload);
    }

    private void topsInternal(CubePayloads.ColumnTops payload) {
        long column = CubeKey.column(payload.cubeX(), payload.cubeZ());
        int[] old = putTops(column, payload.tops());
        renderer.topsChanged(payload.cubeX(), payload.cubeZ(), old, payload.tops());
        CubicMaps.columnChanged(client, payload.cubeX(), payload.cubeZ());
    }

    /** Remeshes what carries a shader pack's format and ids when the pack comes, goes or remaps its blocks. */
    public void checkShaders() {
        var ids = ShaderBlocks.ids();
        if (ids == shaderIds) return;
        shaderIds = ids;
        renderer.remeshAll();
        far.shadersChanged(ids);
    }

    @Nullable private Object atlasMark;
    private int lookOptions = -1;

    /**
     * Remeshes after what vanilla rebuilds its own chunks for and nothing told ours: a resource reload, which
     * stitches the block atlas again and moves every sprite, and the options a mesh bakes in (graphics mode,
     * smooth lighting, biome blend). Without it terrain kept the old textures until the player left and came back.
     */
    public void checkResources() {
        var options = net.minecraft.client.Minecraft.getInstance().options;
        int now = options.graphicsMode().get().getId() | (options.ambientOcclusion().get() ? 8 : 0) | options.biomeBlendRadius().get() << 4;
        // Sprites are made anew by every stitch, so a different object here means a different atlas layout.
        Object mark;
        try {
            mark = FarFaces.sprite(net.minecraft.resources.ResourceLocation.withDefaultNamespace("block/stone"));
        } catch (RuntimeException midReload) {
            return;
        }
        boolean first = atlasMark == null;
        boolean reloaded = mark != atlasMark, optionsChanged = now != lookOptions;
        atlasMark = mark;
        lookOptions = now;
        if (first || !reloaded && !optionsChanged) return;
        renderer.remeshAll();
        if (reloaded) far.resourcesReloaded();
    }

    /** Drops every cube; the server streams them again, for example after a respawn. */
    public void reset() {
        LocalPipe.clearCubes(client.dimension());
        for (Cube cube : new java.util.ArrayList<>(cubes.values())) {
            forget(cube);
            renderer.drop(cube.key, cube);
        }
        clearTops();
    }

    public void close() {
        LocalPipe.detach(client.dimension(), localPipeToken);
        renderer.close();
        far.close();
        for (Cube cube : new java.util.ArrayList<>(cubes.values())) forget(cube);
        clearTops();
        FlywheelCompat.levelClosed();
    }
}

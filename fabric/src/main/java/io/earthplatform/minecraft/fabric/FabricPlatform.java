package io.earthplatform.minecraft.fabric;

import io.earthplatform.minecraft.fabric.mixin.ConnectionAccess;
import io.earthplatform.minecraft.fabric.mixin.PacketListenerAccess;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.platform.Payloads;
import io.earthplatform.minecraft.platform.Platform;
import io.netty.channel.Channel;
import io.netty.handler.codec.EncoderException;
import java.util.Collection;
import javax.annotation.Nullable;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * {@link Platform} on Fabric. Fabric leaves vanilla's block code as it is, so Forge's block
 * hooks are vanilla's behaviour here: no snapshots, no load and unload calls. Fabric API's block
 * entity load and unload events do fire, as its LevelChunk hooks fire them for vanilla chunks.
 */
public final class FabricPlatform implements Platform {
    /** The running server, kept from Fabric's server lifecycle events. */
    @Nullable static volatile MinecraftServer server;

    @Override @Nullable public MinecraftServer currentServer() { return server; }

    /**
     * The payload is encoded and its vanilla packet built here, on the calling (server) thread, so a
     * payload too big for 1.20.1's 1 MiB custom packet limit would throw out of the level tick. It is
     * dropped for this player with a warning instead.
     */
    @Override public void sendToPlayer(ServerPlayer player, Payloads.Payload payload) {
        try {
            ServerPlayNetworking.send(player, payload.type().id(), FabricPayloads.encode(payload));
        } catch (IllegalArgumentException | EncoderException oversized) {
            EarthPlatformMod.LOGGER.warn("Earth Platform: could not send {} to {}, dropped it: {}",
                    payload.type().id(), player.getScoreboardName(), oversized.toString());
        }
    }

    @Override public void sendToServer(Payloads.Payload payload) { ClientPlayNetworking.send(payload.type().id(), FabricPayloads.encode(payload)); }

    @Override @Nullable public Channel channel(ServerPlayer player) {
        if (player.connection == null) return null;
        Connection connection = ((PacketListenerAccess) player.connection).earthplatform$connection();
        return connection == null || connection.isMemoryConnection() ? null : ((ConnectionAccess) connection).earthplatform$channel();
    }

    @Override public boolean capturingSnapshots(Level level) { return false; }

    @Override @Nullable public Object captureSnapshot(Level level, BlockPos pos, int flags) { return null; }

    @Override public void dropSnapshot(Level level, Object snapshot) {}

    @Override public void onBlockStateChange(BlockState state, Level level, BlockPos pos, BlockState old) {}

    /**
     * Fabric API fires its block entity load event from LevelChunk, which never holds the cubic
     * level's block entities. Its API lookup caches (the peripherals CC: Tweaked's computers see,
     * other mods' energy and item transfer) are cleared by that event and its unload twin, so
     * without them a computer kept seeing the empty space beside it from before a modem was placed.
     */
    @Override public void addFreshBlockEntities(Level level, Collection<BlockEntity> entities) {
        if (level instanceof ServerLevel server) for (BlockEntity entity : entities) ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.invoker().onLoad(entity, server);
    }

    @Override public void onChunkUnloaded(BlockEntity entity) { unloaded(entity); }

    @Override public void removedBlockEntity(BlockEntity entity) { unloaded(entity); }

    private static void unloaded(BlockEntity entity) {
        if (entity.getLevel() instanceof ServerLevel server) ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.invoker().onUnload(entity, server);
    }

    /** What vanilla's block entity data packet does with the tag. */
    @Override public void handleUpdateTag(BlockEntity entity, CompoundTag tag) { entity.load(tag); }

    @Override public CompoundTag persistentData(Entity entity) { return new CompoundTag(); }

    @Override @Nullable public long[] tickTimes(MinecraftServer server, ResourceKey<Level> dimension) { return null; }
}

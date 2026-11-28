package io.earthplatform.minecraft.forge;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.platform.Payloads;
import io.earthplatform.minecraft.platform.Platform;
import io.netty.channel.Channel;
import io.netty.handler.codec.EncoderException;
import java.util.Collection;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.util.BlockSnapshot;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;

/** {@link Platform} on Forge (and NeoForge 47.1): its hooks, as the game code called them on NeoForge. */
public final class ForgePlatform implements Platform {
    @Override @Nullable public MinecraftServer currentServer() { return ServerLifecycleHooks.getCurrentServer(); }

    /**
     * Forge encodes the payload and builds the vanilla packet here, on the calling (server) thread, so a
     * payload too big for 1.20.1's 1 MiB custom packet limit would throw out of the level tick. It is
     * dropped for this player with a warning instead.
     */
    @Override public void sendToPlayer(ServerPlayer player, Payloads.Payload payload) {
        try {
            ForgePayloads.channel(payload.type()).send(PacketDistributor.PLAYER.with(() -> player), new ForgePayloads.Envelope(payload));
        } catch (IllegalArgumentException | EncoderException oversized) {
            EarthPlatformMod.LOGGER.warn("Earth Platform: could not send {} to {}, dropped it: {}",
                    payload.type().id(), player.getScoreboardName(), oversized.toString());
        }
    }

    @Override public void sendToServer(Payloads.Payload payload) {
        ForgePayloads.channel(payload.type()).sendToServer(new ForgePayloads.Envelope(payload));
    }

    @Override @Nullable public Channel channel(ServerPlayer player) {
        Connection connection = player.connection == null ? null : player.connection.connection;
        return connection == null || connection.isMemoryConnection() ? null : connection.channel();
    }

    @Override public boolean capturingSnapshots(Level level) { return level.captureBlockSnapshots; }

    @Override @Nullable public Object captureSnapshot(Level level, BlockPos pos, int flags) {
        if (!level.captureBlockSnapshots || level.isClientSide) return null;
        BlockSnapshot snapshot = BlockSnapshot.create(level.dimension(), level, pos, flags);
        level.capturedBlockSnapshots.add(snapshot);
        return snapshot;
    }

    @Override public void dropSnapshot(Level level, Object snapshot) { level.capturedBlockSnapshots.remove((BlockSnapshot) snapshot); }

    @Override public void onBlockStateChange(BlockState state, Level level, BlockPos pos, BlockState old) { state.onBlockStateChange(level, pos, old); }

    @Override public void addFreshBlockEntities(Level level, Collection<BlockEntity> entities) { level.addFreshBlockEntities(entities); }

    @Override public void onChunkUnloaded(BlockEntity entity) { entity.onChunkUnloaded(); }

    /** Forge's BlockEntity.setRemoved already invalidates the capabilities cached for it. */
    @Override public void removedBlockEntity(BlockEntity entity) {}

    @Override public void handleUpdateTag(BlockEntity entity, CompoundTag tag) { entity.handleUpdateTag(tag); }

    @Override public CompoundTag persistentData(net.minecraft.world.entity.Entity entity) { return entity.getPersistentData(); }

    @Override @Nullable public long[] tickTimes(MinecraftServer server, ResourceKey<Level> dimension) { return server.getTickTime(dimension); }

    @Override @Nullable public Object forcedTicketOwner(@Nullable Object ticketValue) {
        return ticketValue instanceof io.earthplatform.minecraft.forge.mixin.TicketOwnerAccess owner ? owner.earthplatform$owner() : null;
    }
}

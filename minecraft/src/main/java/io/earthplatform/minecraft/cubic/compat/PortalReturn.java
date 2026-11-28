package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.platform.Platform;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Round trips through other mods' dimension portals that start in the Earth world. Those mods send
 * players home to the Overworld and search for or build a return portal, which can't work in the cubic
 * world (its carrier is only 16 blocks tall). Instead the Earth portal a player used is remembered on
 * the way in, and the way out lands beside it.
 */
public final class PortalReturn {
    public static final String AETHER_RETURN = "earthplatform:aether_return";
    private static final ResourceLocation AETHER = new ResourceLocation("aether", "the_aether");

    private PortalReturn() {}

    /**
     * Falling out of the bottom of the Aether drops you into the Overworld. Someone who came from the
     * Earth world lands back beside their Earth portal instead, rather than in another dimension.
     * Called as an entity is about to change dimension; true cancels that trip.
     */
    public static boolean fallFromAether(Entity entity, ResourceKey<Level> dimension) {
        if (!(entity.level() instanceof ServerLevel level) || dimension != Level.OVERWORLD
                || !level.dimension().location().equals(AETHER) || !Platform.INSTANCE.persistentData(entity).contains(AETHER_RETURN)) return false;
        level.getServer().execute(() -> {
            if (entity.isRemoved() || entity.level() != level) return;
            returnToEarth(AETHER_RETURN, level, entity);
        });
        return true;
    }

    /** Call when an entity uses a portal in {@code level}; remembers it if that is the Earth world. */
    public static boolean rememberIfEarth(String key, ServerLevel level, Entity entity, BlockPos portal) {
        if (!Cubic.isCubic(level.dimension())) return false;
        Platform.INSTANCE.persistentData(entity).put(key, NbtUtils.writeBlockPos(portal));
        return true;
    }

    /** Teleports an entity back beside its remembered Earth portal. Returns true if handled. */
    public static boolean returnToEarth(String key, ServerLevel level, Entity entity) {
        return returnEntityToEarth(key, level, entity) != null;
    }

    /** Teleports an entity back beside its remembered Earth portal, or returns null if it didn't come from Earth. */
    @Nullable
    public static Entity returnEntityToEarth(String key, ServerLevel level, Entity entity) {
        CompoundTag data = Platform.INSTANCE.persistentData(entity);
        if (!data.contains(key, Tag.TAG_COMPOUND)) return null;
        ServerLevel earth = level.getServer().getLevel(Cubic.LEVEL);
        BlockPos portal = NbtUtils.readBlockPos(data.getCompound(key));
        data.remove(key);
        if (earth == null || !(CubicLevel.of(earth) instanceof ServerCubeWorld cubes)) return null;
        cubes.loadAround(portal);
        Vec3 dest = Vec3.atBottomCenterOf(beside(earth, portal));
        entity.setDeltaMovement(Vec3.ZERO);
        entity.setPortalCooldown();
        if (entity instanceof ServerPlayer player) {
            player.teleportTo(earth, dest.x, dest.y, dest.z, player.getYRot(), player.getXRot());
            player.connection.send(new ClientboundLevelEventPacket(1032, BlockPos.ZERO, 0, false));
            return player;
        }
        entity.teleportTo(earth, dest.x, dest.y, dest.z, Set.of(), entity.getYRot(), entity.getXRot());
        return entity;
    }

    /** A free spot next to the portal, so the player doesn't land back in it. */
    static BlockPos beside(ServerLevel earth, BlockPos portal) {
        for (int r = 1; r <= 4; r++) {
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                for (int dy = 1; dy >= -1; dy--) {
                    BlockPos feet = portal.offset(dx, dy, dz);
                    if (earth.getBlockState(feet.below()).isSolid() && earth.getBlockState(feet).getCollisionShape(earth, feet).isEmpty()
                            && earth.getBlockState(feet.above()).getCollisionShape(earth, feet.above()).isEmpty()
                            && !earth.getBlockState(feet).is(earth.getBlockState(portal).getBlock())) {
                        return feet;
                    }
                }
            }
        }
        return portal.above();
    }
}

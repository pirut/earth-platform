package io.earthplatform.minecraft.cubic.compat;

import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;

/**
 * Flashback, the Fabric replay mod. It plays a replay back through a server of its own inside the
 * client, whose levels hold only what the recording says. A cubic level there must not make or send
 * cubes: the recorded cube packets rebuild the world, and the world's generator has nothing to work
 * from there (Axis Mundi's needs its hidden source levels, which a replay server never has).
 * Named as text, so the engine runs without Flashback.
 */
public final class FlashbackCompat {
    private FlashbackCompat() {}

    static final String REPLAY_SERVER = "com.moulberry.flashback.playback.ReplayServer";

    private static final ClassValue<Boolean> REPLAY = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            for (Class<?> at = type; at != null; at = at.getSuperclass()) if (REPLAY_SERVER.equals(at.getName())) return true;
            return false;
        }
    };

    /** Whether this server plays a Flashback replay back, rather than running a world. */
    public static boolean replayServer(@Nullable MinecraftServer server) {
        return server != null && REPLAY.get(server.getClass());
    }
}

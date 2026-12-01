package io.earthplatform.minecraft.cubic.play;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.netty.buffer.ByteBuf;
import javax.annotation.Nullable;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.ConfigurationTask;

/**
 * Turns a client away at connect, with a plain message, when its Earth Platform build differs
 * from the server's. The cube and far terrain payloads change between builds without their
 * channel versions changing, so a mismatched pair used to join and then fail to decode, or quietly
 * drew wrong.
 *
 * <p>The server sends its build while configuring the connection; the client answers with its
 * own and the server lets it in only on a match. A client that cannot be asked (an older build,
 * or no Earth Platform) is turned away too. The check is the server's: a client only answers when
 * asked, so it still joins servers without Earth Platform.
 *
 * <p>This is the payload, the rule and the messages; each loader's glue registers the channel and
 * the configuration task its own way ({@code NeoForgeBuildCheck}, {@code FabricBuildCheck}).
 */
public final class BuildCheck {
    /** The configuration task that holds a joining client until its build is known. */
    public static final ConfigurationTask.Type TASK = new ConfigurationTask.Type(ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, "build_check").toString());

    private static final String INSTALL = "\n\nInstall the same Earth Platform build as the server to join.";

    /** What marks the connection on which this client last heard a server's build. */
    @Nullable private static volatile Object heard;

    private BuildCheck() {}

    /** One side's build: the mod version, such as {@code 0.1.0-beta.88}. Sent by the server, then by the client in answer. */
    public record Build(String version) implements CustomPacketPayload {
        public static final Type<Build> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, "build"));
        public static final StreamCodec<ByteBuf, Build> CODEC = ByteBufCodecs.STRING_UTF8.map(Build::new, Build::version);
        @Override public Type<Build> type() { return TYPE; }
    }

    /** Whether a client on {@code client} may join a server on {@code server}: only the very same build. */
    public static boolean matches(String server, @Nullable String client) { return server.equals(client); }

    /**
     * Server: turns {@code player} away, whose build is {@code client}, or null for a NeoForge
     * client too old (before build 68) to have the channel. Returns what to tell them.
     */
    public static Component refuse(String player, String server, @Nullable String client) {
        if (client == null) EarthPlatformMod.LOGGER.info("Turned away {}: their Earth Platform is older than build 68, this server runs {}", player, server);
        else EarthPlatformMod.LOGGER.info("Turned away {}: they run Earth Platform {}, this server runs {}", player, client, server);
        return Component.literal(mismatch(server, client));
    }

    /**
     * Server: turns {@code player} away, who cannot be asked for a build at all. For a loader that
     * lets clients without the mod reach this point, as Fabric does.
     */
    public static Component refuseAbsent(String player, String server) {
        EarthPlatformMod.LOGGER.info("Turned away {}: they have an older Earth Platform build or none, this server runs {}", player, server);
        return Component.literal(absent(server));
    }

    static String mismatch(String server, @Nullable String client) {
        String yours = client == null ? "an Earth Platform build older than 68" : "Earth Platform " + client;
        return "This server runs Earth Platform " + server + ", and you have " + yours + "." + INSTALL;
    }

    static String absent(String server) {
        return "This server runs Earth Platform " + server + ", and you have an older Earth Platform build or none." + INSTALL;
    }

    static String tooOld(String client) {
        return "This server runs an older Earth Platform build than yours (" + client + ")." + INSTALL;
    }

    /** Client: a server sent its build on {@code connection} (any object that marks it), or null to forget the last. */
    public static void heard(@Nullable Object connection) { heard = connection; }

    /**
     * Client, once in the world: why to leave a server too old to have sent its build, or null.
     * Only for a remote server that has Earth Platform's channels. {@code version} is this game's build.
     */
    @Nullable public static Component tooOld(Object connection, boolean earthServer, String version) {
        boolean heardBuild = heard == connection;
        heard = null;
        if (heardBuild || !earthServer) return null;
        EarthPlatformMod.LOGGER.warn("Leaving the server: it runs an Earth Platform build too old to check builds, this game runs {}", version);
        return Component.literal(tooOld(version));
    }

    /** A channel every server with Earth Platform has, toward the client. */
    public static ResourceLocation toClientChannel() { return CubePayloads.CubeData.TYPE.id(); }

    /** A channel every server with Earth Platform has, toward the server. */
    public static CustomPacketPayload.Type<?> toServerChannel() { return CubePayloads.FarRequest.TYPE; }
}

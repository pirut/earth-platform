package io.earthplatform.minecraft.fabric;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.play.BuildCheck;
import io.earthplatform.minecraft.cubic.play.BuildCheck.Build;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

/**
 * {@link BuildCheck} on Fabric: the server sends its build while configuring the connection, the
 * client answers with its own and the server lets it in only on a match. Fabric lets any client
 * reach the configuration phase, so the server also turns away one that has no such channel: an
 * older build, or no Earth Platform at all.
 */
final class FabricBuildCheck {
    /** Marks that the server now being joined sent its build. A client has one connection at a time. */
    private static final Object HEARD = new Object();

    private FabricBuildCheck() {}

    /** The mod version, the same value NeoForge compares. */
    static String version() {
        return FabricLoader.getInstance().getModContainer(EarthPlatformMod.MOD_ID).map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
    }

    /** Both sides: the channel, and the server's half of the check. */
    static void register() {
        PayloadTypeRegistry.configurationS2C().register(Build.TYPE, Build.CODEC);
        PayloadTypeRegistry.configurationC2S().register(Build.TYPE, Build.CODEC);
        // A task added here runs before vanilla's configuration, and holds the client until it is completed.
        ServerConfigurationConnectionEvents.CONFIGURE.register((handler, server) -> handler.addTask(new Task(handler)));
        ServerConfigurationNetworking.registerGlobalReceiver(Build.TYPE, (client, context) -> {
            ServerConfigurationPacketListenerImpl handler = context.networkHandler();
            String ours = version();
            if (BuildCheck.matches(ours, client.version())) handler.completeTask(BuildCheck.TASK);
            else handler.disconnect(BuildCheck.refuse(name(handler), ours, client.version()));
        });
    }

    private record Task(ServerConfigurationPacketListenerImpl handler) implements ConfigurationTask {
        @Override public Type type() { return BuildCheck.TASK; }

        @Override public void start(Consumer<Packet<?>> sender) {
            if (ServerConfigurationNetworking.canSend(handler, Build.TYPE)) sender.accept(ServerConfigurationNetworking.createS2CPacket(new Build(version())));
            else handler.disconnect(BuildCheck.refuseAbsent(name(handler), version()));
        }
    }

    private static String name(ServerConfigurationPacketListenerImpl handler) { return handler.getOwner().getName(); }

    /** The client's half, apart so a dedicated server never loads the client networking classes. */
    static final class Client {
        private Client() {}

        static void register() {
            ClientConfigurationConnectionEvents.INIT.register((handler, client) -> BuildCheck.heard(null));
            // Only answers when asked, so servers without Earth Platform are joined as before.
            ClientConfigurationNetworking.registerGlobalReceiver(Build.TYPE, (server, context) -> {
                BuildCheck.heard(HEARD);
                context.responseSender().sendPacket(new Build(version()));
            });
            ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
                boolean earthServer = !client.isLocalServer() && ClientPlayNetworking.canSend(BuildCheck.toServerChannel());
                Component tooOld = BuildCheck.tooOld(HEARD, earthServer, version());
                // After the login packet is handled, so the disconnect screen shows the reason.
                if (tooOld != null) client.tell(() -> handler.getConnection().disconnect(tooOld));
            });
        }
    }
}

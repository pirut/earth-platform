package io.earthplatform.minecraft.neoforge;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.play.BuildCheck;
import io.earthplatform.minecraft.cubic.play.BuildCheck.Build;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.configuration.ServerConfigurationPacketListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.configuration.ICustomConfigurationTask;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * {@link BuildCheck} on NeoForge: the server sends its build while configuring the connection, the
 * client answers with its own and the server lets it in only on a match. Builds before 68 have no
 * such channel, so the server turns those away too. The channel is optional, so it never changes
 * how NeoForge negotiates the rest.
 */
final class NeoForgeBuildCheck {
    private NeoForgeBuildCheck() {}

    static String version() {
        return ModList.get().getModContainerById(EarthPlatformMod.MOD_ID).map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown");
    }

    static void register(PayloadRegistrar registrar) {
        registrar.optional().configurationBidirectional(Build.TYPE, Build.CODEC, new DirectionalPayloadHandler<>(NeoForgeBuildCheck::fromServer, NeoForgeBuildCheck::fromClient));
    }

    static void tasks(RegisterConfigurationTasksEvent event) { event.register(new Task(event.getListener())); }

    private record Task(ServerConfigurationPacketListener listener) implements ICustomConfigurationTask {
        @Override public Type type() { return BuildCheck.TASK; }

        @Override public void run(Consumer<CustomPacketPayload> sender) {
            if (listener.hasChannel(Build.TYPE)) sender.accept(new Build(version()));
            else listener.disconnect(BuildCheck.refuse(name(listener), version(), null));
        }
    }

    /** Client: answers with its own build. */
    private static void fromServer(Build server, IPayloadContext context) {
        BuildCheck.heard(context.connection());
        context.reply(new Build(version()));
    }

    /** Server: lets the client in only on a match. */
    private static void fromClient(Build client, IPayloadContext context) {
        String ours = version();
        if (BuildCheck.matches(ours, client.version())) context.finishCurrentTask(BuildCheck.TASK);
        else context.disconnect(BuildCheck.refuse(name((ServerConfigurationPacketListener) context.listener()), ours, client.version()));
    }

    /**
     * Client, once in the world: why to leave a server too old to have sent its build, or null.
     * Only for a remote server that has Earth Platform's channels.
     */
    @Nullable static Component tooOld(Connection connection, boolean earthServer) { return BuildCheck.tooOld(connection, earthServer, version()); }

    static ResourceLocation earthChannel() { return BuildCheck.toClientChannel(); }

    private static String name(ServerConfigurationPacketListener listener) {
        return listener instanceof ServerConfigurationPacketListenerImpl impl ? impl.getOwner().getName() : "a player";
    }
}

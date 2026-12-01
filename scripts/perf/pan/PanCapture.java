package io.earthplatform.minecraft.cubic.client;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.LinkedHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

public final class PanCapture {
    private static final Path OUT = Path.of(System.getProperty("earth.pan.output"));
    private static final int X = -10526923, Y = 1302, Z = -3592714;
    private static long requested, playable, settled, startPan, lastFrame;
    private static final long DEADLINE = System.nanoTime() + 2_700_000_000_000L;
    private static boolean done;
    private static final ArrayList<Long> frames = new ArrayList<>();
    private static final Map<String,Object> report = new LinkedHashMap<>();

    private static void write(String event) {
        try {
            report.put("phase",event);
            Files.writeString(OUT, new Gson().toJson(report));
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    public static void frame(Minecraft mc) {
        if (done) return;
        if (System.nanoTime() >= DEADLINE) {
            done = true;
            report.put("screen", mc.screen == null ? "none" : mc.screen.getClass().getSimpleName());
            write("incomplete after 45 minutes");
            mc.stop();
            return;
        }
        if (mc.screen instanceof net.minecraft.client.gui.screens.BackupConfirmScreen backup) {
            // Agent-made quick-play save. Use the game's own backup-and-open button.
            for (var widget : backup.children()) {
                if (widget instanceof net.minecraft.client.gui.components.Button button
                        && button.getMessage().equals(net.minecraft.network.chat.Component.translatable("selectWorld.backupJoinConfirmButton"))) {
                    write("backing up disposable world");
                    button.onPress();
                    return;
                }
            }
        }
        if (mc.getSingleplayerServer() == null || mc.player == null) return;
        long now = System.nanoTime();
        var server = mc.getSingleplayerServer();
        if (requested == 0) {
            var playerId = mc.player.getUUID();
            requested = now;
            report.put("xyz", java.util.List.of(X,Y,Z));
            report.put("gpu", org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER));
            report.put("resolution", java.util.List.of(mc.getWindow().getWidth(), mc.getWindow().getHeight()));
            report.put("heapBytes",Runtime.getRuntime().maxMemory());
            write("teleport requested");
            server.execute(() -> {
                var key = ResourceKey.<Level>create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("earthplatform","cubic"));
                var level = java.util.Objects.requireNonNull(server.getLevel(key));
                var player = java.util.Objects.requireNonNull(server.getPlayerList().getPlayer(playerId));
                player.setGameMode(GameType.SPECTATOR);
                player.teleportTo(level, X + 0.5, Y, Z + 0.5, 0, 5);
            });
            return;
        }
        var world = ClientCubeWorld.current();
        if (world == null || mc.level == null || !mc.level.dimension().location().toString().equals("earthplatform:cubic")
                || Math.abs(mc.player.getX()-X)>2 || Math.abs(mc.player.getZ()-Z)>2
                || mc.screen != null || world.renderer().visibleMeshCount() <= 0) return;
        if (playable == 0) {
            playable = now;
            report.put("firstPlayableSecondsFromTravel", (now-requested)/1e9);
            report.put("cubesAtArrival",world.loadedCubes());
            write("playable");
        }
        var far = world.far().perfState();
        if (settled==0 && far.wanted()>0 && far.settled()>=far.wanted() && far.visible()>0) {
            settled = now;
            report.put("settleSecondsFromTravel", (now-requested)/1e9);
            report.put("settledColumns", far.settled());
            write("settled");
        }
        // Record a bounded path even when the far queue never settles.
        if (startPan == 0 && ((settled!=0 && now-settled >= 2_000_000_000L) || now-playable >= 120_000_000_000L)) {
            startPan=lastFrame=now;
            report.put("settledBeforePan",settled!=0);
            report.put("farAtPanStart",far);
            write("pan");
            return;
        }
        if (startPan == 0) return;
        double t=(now-startPan)/1e9;
        frames.add(now-lastFrame);
        lastFrame=now;
        mc.player.setYRot((float)(90 * Math.min(t, 16) / 16));
        mc.player.setXRot(5);
        mc.options.fov().set(t>=4 && t<12 ? 30 : 70);
        if (t < 16) return;
        long[] samples=frames.stream().mapToLong(Long::longValue).sorted().toArray();
        report.put("frames",samples.length);
        report.put("frameP95Ms", samples[(int)Math.ceil(samples.length*.95)-1]/1e6);
        report.put("frameP99Ms", samples[(int)Math.ceil(samples.length*.99)-1]/1e6);
        report.put("farAtPanEnd",far);
        done=true;
        write("complete");
        mc.stop();
    }
}

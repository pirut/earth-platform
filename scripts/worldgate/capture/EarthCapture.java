package io.earthplatform.minecraft.cubic.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import io.earthplatform.minecraft.platform.Loader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

/**
 * Test-only frame capture, installed into a disposable worktree by scripts/worldgate/capture/run.py.
 * Does nothing unless EARTH_CAPTURE_REQUEST names a request file. Never ship a jar that has it.
 */
public final class EarthCapture {
    private static final String REQUEST = System.getenv("EARTH_CAPTURE_REQUEST");
    private static JsonObject request;
    private static final JsonArray shots = new JsonArray();
    private static final JsonObject receipt = new JsonObject();
    private static int index, stable;
    private static long waiting;
    private static String lastCounts;
    private static CompletableFuture<double[]> target;
    private static double[] at;
    private static boolean done;

    public static void frame() {
        if (REQUEST == null || done) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            tick(mc);
        } catch (Throwable t) {
            done = true;
            try {
                JsonObject failure = new JsonObject();
                failure.addProperty("site", index);
                failure.addProperty("error", t.toString());
                Files.writeString(Path.of(REQUEST).resolveSibling("failure.json"), new Gson().toJson(failure));
            } catch (Exception ignored) {
                // No receipt is written, so the runner fails either way.
            }
            mc.stop();
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private static void tick(Minecraft mc) throws Exception {
        long now = System.nanoTime();
        if (request == null) {
            request = JsonParser.parseString(Files.readString(Path.of(REQUEST))).getAsJsonObject();
            waiting = now;
        }
        check(now - waiting < request.get("timeout_seconds").getAsLong() * 1_000_000_000L,
                "timed out: terrain, LOD or upload work never held still");
        if (mc.screen instanceof BackupConfirmScreen backup) {
            for (var widget : backup.children()) {
                if (widget instanceof Button button
                        && button.getMessage().equals(Component.translatable("selectWorld.backupJoinConfirmButton"))) {
                    button.onPress();
                    return;
                }
            }
        }
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null || mc.level == null) return;
        boolean photon = request.get("shader").getAsString().equals("photon");
        int width = request.get("width").getAsInt(), height = request.get("height").getAsInt();

        mc.options.hideGui = true;
        mc.options.fov().set(70);
        mc.options.fovEffectScale().set(0.0);
        mc.options.bobView().set(false);
        mc.options.cloudStatus().set(CloudStatus.OFF);
        mc.getToasts().clear();
        var frame = mc.getMainRenderTarget();
        if (frame.width != width || frame.height != height) {
            // Window sizes are in screen units, which a high density display scales up.
            var window = mc.getWindow();
            window.setWindowed(width * window.getScreenWidth() / window.getWidth(),
                    height * window.getScreenHeight() / window.getHeight());
            stable = 0;
            return;
        }

        JsonArray sites = request.getAsJsonArray("sites");
        JsonObject site = sites.get(index).getAsJsonObject();
        if (target == null) {
            var playerId = mc.player.getUUID();
            target = new CompletableFuture<>();
            CompletableFuture<double[]> result = target;
            server.execute(() -> {
                try {
                    check(server.overworld().getSeed() == request.get("seed").getAsLong(), "wrong world seed");
                    var rules = server.getGameRules();
                    rules.getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                    rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
                    rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
                    server.overworld().setDayTime(6000);
                    server.overworld().setWeatherParameters(1_000_000, 0, false, false);
                    var level = server.getLevel(Cubic.LEVEL);
                    check(level != null && CubicLevel.of(level) instanceof ServerCubeWorld, "not a cubic Earth world");
                    ServerCubeWorld cubes = (ServerCubeWorld) CubicLevel.of(level);
                    check(cubes.generator() instanceof EarthGenerator, "not an Earth generator");
                    EarthGenerator earth = (EarthGenerator) cubes.generator();
                    double x, y, z;
                    if (site.has("y")) {
                        x = site.get("x").getAsDouble();
                        y = site.get("y").getAsDouble();
                        z = site.get("z").getAsDouble();
                    } else {
                        int[] block = earth.block(site.get("lat").getAsDouble(), site.get("lon").getAsDouble());
                        x = block[0] + 0.5;
                        y = earth.surfaceY(block[0], block[1]) + request.get("altitude").getAsInt();
                        z = block[1] + 0.5;
                    }
                    var player = server.getPlayerList().getPlayer(playerId);
                    check(player != null, "player left");
                    player.setGameMode(GameType.SPECTATOR);
                    player.teleportTo(level, x, y, z, site.get("yaw").getAsFloat(), site.get("pitch").getAsFloat());
                    result.complete(new double[] {x, y, z});
                } catch (Throwable t) {
                    result.completeExceptionally(t);
                }
            });
            waiting = now;
            stable = 0;
            at = null;
            return;
        }
        if (at == null) {
            if (!target.isDone()) return;
            at = target.join();
            waiting = now;
        }
        if (!Cubic.isCubic(mc.level.dimension())) return;
        mc.player.setDeltaMovement(Vec3.ZERO);
        mc.player.getAbilities().flying = true;
        mc.player.moveTo(at[0], at[1], at[2], site.get("yaw").getAsFloat(), site.get("pitch").getAsFloat());

        ClientCubeWorld world = ClientCubeWorld.current();
        if (world == null || mc.screen != null || mc.getOverlay() != null) {
            stable = 0;
            return;
        }
        check(ShaderBlocks.IRIS, "Iris must be installed in both shader states");
        check(ShaderBlocks.packInUse() == photon, "shader state differs from the request");
        var far = world.far().perfState();
        var near = world.renderer();
        boolean idle = world.loadedCubes() > 0 && far.wanted() > 0 && far.settled() >= far.wanted() && far.visible() > 0
                && far.requested() == 0 && far.meshing() == 0 && near.pendingCount() == 0
                && size(near, "built") == 0 && size(world.far(), "built") == 0 && size(world.far(), "decodes") == 0
                && size(world.far(), "dueColumns") == 0 && field(world.far(), "pendingUpload") == null
                && LocalPipe.farCount(mc.level.dimension()) == 0;
        String counts = world.loadedCubes() + "/" + near.meshCount() + "/" + far.held() + "/" + far.visible();
        // Empty queues right after a teleport only mean the server has not answered yet.
        stable = idle && now - waiting > 5_000_000_000L ? (counts.equals(lastCounts) ? stable + 1 : 1) : 0;
        lastCounts = counts;
        if (stable < request.get("stable_frames").getAsInt()) return;

        String name = site.get("id").getAsString() + ".png";
        try (var image = Screenshot.takeScreenshot(frame)) {
            image.writeToFile(Path.of(request.get("output").getAsString()).resolve(name));
        }
        JsonObject shot = new JsonObject();
        shot.addProperty("id", site.get("id").getAsString());
        shot.addProperty("file", name);
        shot.addProperty("x", at[0]);
        shot.addProperty("y", at[1]);
        shot.addProperty("z", at[2]);
        shot.addProperty("yaw", site.get("yaw").getAsDouble());
        shot.addProperty("pitch", site.get("pitch").getAsDouble());
        shot.addProperty("day_time", mc.level.getDayTime() % 24000);
        shot.addProperty("stable_frames", stable);
        shot.addProperty("raining", mc.level.isRaining());
        shots.add(shot);
        target = null;
        waiting = now;
        if (++index < sites.size()) return;

        receipt.addProperty("schema", 1);
        receipt.addProperty("complete", true);
        receipt.addProperty("loader", Loader.INSTANCE.isModLoaded("fabricloader") ? "fabric" : "neoforge");
        receipt.addProperty("gpu", org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER));
        receipt.addProperty("gl_version", org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION));
        receipt.addProperty("seed", request.get("seed").getAsLong());
        receipt.addProperty("width", width);
        receipt.addProperty("height", height);
        receipt.addProperty("shader", request.get("shader").getAsString());
        receipt.addProperty("offline", Boolean.getBoolean("earthplatform.earth.offline"));
        receipt.add("shots", shots);
        Path out = Path.of(request.get("output").getAsString());
        Path part = out.resolve("probe.json.part");
        Files.writeString(part, new Gson().toJson(receipt));
        Files.move(part, out.resolve("probe.json"), StandardCopyOption.ATOMIC_MOVE);
        done = true;
        mc.stop();
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    /** Length of a private work queue. A renamed field fails the capture rather than passing it. */
    private static int size(Object owner, String name) throws Exception {
        Object queue = field(owner, name);
        if (queue instanceof Collection<?> collection) return collection.size();
        Method size = queue.getClass().getDeclaredMethod("size");
        size.setAccessible(true);
        return (int) size.invoke(queue);
    }
}

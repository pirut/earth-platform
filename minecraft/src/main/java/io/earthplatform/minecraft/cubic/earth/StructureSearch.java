package io.earthplatform.minecraft.cubic.earth;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.mixin.EarthCommandSenderMixin;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceOrTagKeyArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.slf4j.Logger;

/**
 * /locate structure as someone types it, in an Earth that keeps villages clear of real places. Whether one may stand takes
 * the map of its surroundings, up to 1,600 blocks away and mostly not fetched yet, which the server thread never waits for. Wrecks
 * and ruins of the sea take the floor under all of each, in an Earth without cities too.
 * So the search runs beside the game and answers in the chat. Whatever needs the command's result at once keeps vanilla's
 * way, which is told what is known by then.
 */
public final class StructureSearch {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Chunks, as vanilla's command has it. */
    private static final int RADIUS = 100;
    /** Who is waiting for an answer. */
    private static final Set<Object> LOOKING = ConcurrentHashMap.newKeySet();

    private StructureSearch() {}

    /** Whoever asked, for as long as they are there. */
    interface Asker {
        boolean there();
        void say(Component text);
        void fail(Component text);
        void found(SurfaceGenerator.Located where, Duration took);
    }

    /**
     * Starts a search if a player or the server's console typed this very command, and the world is one of these.
     *
     * @return the command's result, or null to leave it to vanilla
     */
    @Nullable public static Integer begin(CommandContext<CommandSourceStack> context, CommandSourceStack source, ResourceOrTagKeyArgument.Result<Structure> structure) {
        if (!typed(context, source, ((EarthCommandSenderMixin) source).earthplatform$sender()) || !(CubicLevel.of(source.getLevel()) instanceof ServerCubeWorld cubes)
                || !(cubes.generator() instanceof EarthGenerator earth)) return null;
        var registry = source.getLevel().registryAccess().registryOrThrow(Registries.STRUCTURE);
        HolderSet<Structure> wanted = structure.unwrap().<HolderSet<Structure>>map(
                key -> registry.getHolder(key).map(HolderSet::direct).orElse(null), tag -> registry.getTag(tag).orElse(null));
        if (wanted == null) return null; // vanilla says what is wrong
        if (wanted.stream().noneMatch(s -> earth.searchesAside(s.value()))) return null;
        MinecraftServer server = source.getServer();
        ServerPlayer player = source.getPlayer();
        BlockPos from = BlockPos.containing(source.getPosition());
        return look(player == null ? server : List.of(server, player.getUUID()), structure.asPrintable(),
                () -> earth.search(s -> wanted.contains(registry.wrapAsHolder(s)), from.getX(), from.getZ(), RADIUS), Util.ioPool(), server, new Asker() {
            @Override public boolean there() { return StructureSearch.there(server, player, source.getLevel(), cubes); }
            @Override public void say(Component text) { source.sendSuccess(() -> text, false); }
            @Override public void fail(Component text) { source.sendFailure(text); }
            @Override public void found(SurfaceGenerator.Located where, Duration took) {
                LocateCommand.showLocateResult(source, structure, from, Pair.of(where.at(), registry.wrapAsHolder(where.structure())),
                        "commands.locate.structure.success", false, took);
            }
        }) ? 1 : 0;
    }

    /**
     * Whether a command was typed as it stands, by a player for themselves or at a dedicated server's console: not run by
     * another command, a function or a block, and with nobody waiting for its result.
     *
     * @param sender who sent it, whoever it runs as
     */
    static boolean typed(CommandContext<CommandSourceStack> context, CommandSourceStack source, CommandSource sender) {
        if (context.getNodes().isEmpty() || source.isSilent() || source.callback() != CommandResultCallback.EMPTY) return false;
        // What /execute runs starts farther on in what was typed.
        String before = context.getInput().substring(0, context.getNodes().getFirst().getRange().getStart());
        if (!before.isBlank() && !before.equals("/")) return false;
        if (sender instanceof ServerPlayer player) return source.getEntity() == player;
        return sender instanceof MinecraftServer server && server.isDedicatedServer() && source.getEntity() == null;
    }

    /**
     * Whether an answer still means anything where it goes: the world it was looked for in is open, and the player is in it
     * and never left. Elsewhere its coordinates would be another place, with a click that goes there. One who died and came
     * back is somebody else to the game.
     */
    static boolean there(MinecraftServer server, @Nullable ServerPlayer player, ServerLevel level, CubeWorld cubes) {
        if (!server.isRunning() || server.isStopped() || CubicLevel.of(level) != cubes) return false;
        return player == null || !player.hasDisconnected() && player.level() == level && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    /** Looks for something beside the game, for one who is not waiting for another search yet. False if they are. */
    static boolean look(Object who, String what, Supplier<SurfaceGenerator.Located> search, Executor workers, Executor server, Asker asker) {
        if (!LOOKING.add(who)) {
            asker.say(gray("Still looking for the last one..."));
            return false;
        }
        asker.say(gray("Looking for " + what + "..."));
        long began = System.nanoTime();
        CompletableFuture<SurfaceGenerator.Located> looking;
        try { looking = CompletableFuture.supplyAsync(search, workers); }
        catch (RuntimeException refused) { looking = CompletableFuture.failedFuture(refused); }
        looking.whenComplete((where, failure) -> LOOKING.remove(who)).whenCompleteAsync((where, failure) -> {
            try { answer(what, where, failure, began, asker); }
            catch (RuntimeException | LinkageError broken) { LOGGER.error("Cubic world: the answer to a search for {} failed", what, broken); }
        }, server);
        return true;
    }

    private static void answer(String what, @Nullable SurfaceGenerator.Located where, @Nullable Throwable failure, long began, Asker asker) {
        if (!asker.there()) return;
        if (failure != null) {
            LOGGER.error("Cubic world: looking for {} failed", what, failure);
            asker.fail(Component.literal("Looking for " + what + " failed. The server's log says why."));
        } else if (where.at() != null) {
            asker.found(where, Duration.ofNanos(System.nanoTime() - began));
            if (!where.complete()) asker.say(gray("There may be a nearer one: map data for some places on the way is missing."));
        } else if (where.complete()) asker.fail(Component.translatable("commands.locate.structure.not_found", what));
        else asker.fail(Component.literal("Could not look everywhere for " + what + ": map data is missing. Try again later."));
    }

    private static Component gray(String text) { return Component.literal(text).withStyle(ChatFormatting.GRAY); }
}

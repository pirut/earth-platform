package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import io.earthplatform.minecraft.cubic.far.FakeViewer;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** Which /locate runs beside the game, and what whoever typed it is told, when. */
class StructureSearchTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** How a command came to run, as the real parser has it: only what someone typed for themselves may answer later. */
    @Test void onlyWhatAPlayerOrTheConsoleTypedIsTyped() throws Exception {
        FakeViewer player = FakeViewer.at(0, 0, false), other = FakeViewer.at(0, 0, false);
        MinecraftServer console = fake(DedicatedServer.class);
        for (String slash : List.of("", "/")) {
            assertTrue(typed(slash + "locate structure village", source(player, player)));
            assertTrue(typed(slash + "locate structure village", source(console, null)));
            // Somebody else's, or another command's, even if in the end it is for the one who typed it.
            for (String through : List.of("execute run locate structure village", "execute as run locate structure village", "execute as run execute run locate structure village"))
                for (CommandSourceStack source : List.of(source(player, player), source(console, null))) assertFalse(typed(slash + through, source), through);
        }
        assertFalse(typed("locate structure village", source(player, other)), "run as somebody else");
        assertFalse(typed("locate structure village", source(console, player)));
        // A function, whose output nobody reads, and one that waits for the result (execute store).
        assertFalse(typed("locate structure village", source(player, player).withSuppressedOutput()));
        assertFalse(typed("locate structure village", source(console, null).withSuppressedOutput()));
        assertFalse(typed("locate structure village", source(player, player).withCallback((success, result) -> {})));
        // A command block, a sign that was clicked, and a console at the other end of a line.
        assertFalse(typed("locate structure village", source(CommandSource.NULL, null)));
        assertFalse(typed("locate structure village", source(CommandSource.NULL, player)));
        assertFalse(typed("locate structure village", source(fake(net.minecraft.server.rcon.RconConsoleSource.class), null)));
    }

    private static boolean typed(String input, CommandSourceStack source) throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        List<Boolean> seen = new ArrayList<>();
        dispatcher.register(Commands.literal("locate").then(Commands.literal("structure").then(Commands.literal("village").executes(context -> {
            seen.add(StructureSearch.typed(context, context.getSource(), context.getSource().source));
            return 1;
        }))));
        var execute = dispatcher.register(Commands.literal("execute"));
        dispatcher.register(Commands.literal("execute").then(Commands.literal("run").redirect(dispatcher.getRoot()))
                .then(Commands.literal("as").fork(execute, context -> List.of(context.getSource()))));
        // The game skips the slash and keeps it in the text.
        var reader = new com.mojang.brigadier.StringReader(input);
        if (input.startsWith("/")) reader.skip();
        dispatcher.execute(dispatcher.parse(reader, source));
        assertEquals(1, seen.size());
        return seen.getFirst();
    }

    private static CommandSourceStack source(CommandSource sender, net.minecraft.world.entity.Entity as) {
        return new CommandSourceStack(sender, Vec3.ZERO, Vec2.ZERO, null, 2, "test", Component.literal("test"), null, as);
    }
    private static <T> T fake(Class<T> of) throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return of.cast(((sun.misc.Unsafe) field.get(null)).allocateInstance(of));
    }

    /** Work that runs when told to. */
    private static final class Later extends ArrayDeque<Runnable> implements Executor {
        @Override public void execute(Runnable work) { add(work); }
        void run() { while (!isEmpty()) poll().run(); }
    }
    private static final class Heard implements StructureSearch.Asker {
        final List<String> said = new ArrayList<>();
        boolean there = true;
        @Override public boolean there() { return there; }
        @Override public void say(Component text) { said.add("say " + text.getString()); }
        @Override public void fail(Component text) { said.add("fail " + (text.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t ? t.getKey() : text.getString())); }
        @Override public void found(SurfaceGenerator.Located where, Duration took) {
            assertFalse(took.isNegative());
            said.add("found " + where.at().toShortString());
        }
    }

    private static final BlockPos AT = new BlockPos(1, 2, 3);
    private static SurfaceGenerator.Located located(BlockPos at, boolean complete) { return new SurfaceGenerator.Located(at, null, complete, false); }

    @Test void thereAreThreeAnswersAndTheFirstWordComesAtOnce() {
        assertEquals(List.of("say Looking for #village...", "found 1, 2, 3"), hear(() -> located(AT, true)));
        assertEquals(List.of("say Looking for #village...", "found 1, 2, 3", "say There may be a nearer one: map data for some places on the way is missing."), hear(() -> located(AT, false)));
        assertEquals(List.of("say Looking for #village...", "fail commands.locate.structure.not_found"), hear(() -> located(null, true)));
        assertEquals(List.of("say Looking for #village...", "fail Could not look everywhere for #village: map data is missing. Try again later."), hear(() -> located(null, false)));
        assertEquals(List.of("say Looking for #village...", "fail Looking for #village failed. The server's log says why."), hear(() -> { throw new IllegalStateException("on purpose"); }));
    }

    private static List<String> hear(Supplier<SurfaceGenerator.Located> search) {
        Later workers = new Later(), server = new Later();
        Heard heard = new Heard();
        Object who = new Object();
        assertTrue(StructureSearch.look(who, "#village", search, workers, server, heard));
        assertEquals(List.of("say Looking for #village..."), heard.said, "before anything is looked at");
        workers.run();
        assertEquals(1, heard.said.size(), "the answer is the server thread's to give");
        server.run();
        assertTrue(StructureSearch.look(who, "#village", search, workers, server, new Heard()), "over, however it ended");
        workers.run();
        return heard.said;
    }

    @Test void onePlayerHasOneSearchAndOthersTheirs() {
        Later workers = new Later(), server = new Later();
        Heard first = new Heard(), again = new Heard(), other = new Heard();
        assertTrue(StructureSearch.look("a player", "#village", () -> located(AT, true), workers, server, first));
        assertFalse(StructureSearch.look("a player", "igloo", () -> { throw new AssertionError(); }, workers, server, again));
        assertEquals(List.of("say Still looking for the last one..."), again.said);
        assertTrue(StructureSearch.look("another", "igloo", () -> located(null, true), workers, server, other));
        assertEquals(2, workers.size());
        workers.run();
        server.run();
        assertEquals(2, first.said.size());
        assertEquals(1, again.said.size());
        assertEquals(2, other.said.size());
    }

    @Test void whoIsGoneIsToldNothing() {
        for (Supplier<SurfaceGenerator.Located> search : List.<Supplier<SurfaceGenerator.Located>>of(() -> located(AT, true), () -> located(null, false), () -> { throw new IllegalStateException("on purpose"); })) {
            Later workers = new Later(), server = new Later();
            Heard heard = new Heard();
            assertTrue(StructureSearch.look("gone", "#village", search, workers, server, heard));
            workers.run();
            heard.there = false;
            server.run();
            assertEquals(1, heard.said.size());
        }
    }

    @Test void aSearchThatCannotStartIsOver() {
        Heard heard = new Heard();
        for (int i = 0; i < 2; i++) assertTrue(StructureSearch.look("refused", "#village", () -> located(AT, true), work -> { throw new RejectedExecutionException("closing"); }, Runnable::run, heard));
        assertEquals(4, heard.said.size());
        assertTrue(heard.said.get(1).startsWith("fail Looking for"));
    }

    /**
     * The hook may find nothing without a word, as other mods change the command too. So this looks whether the game's own is
     * as the hook has it: one lambda of those named that takes the command's context and starts the search.
     */
    @Test void theCommandIsWhereTheHookLooksForIt() throws Exception {
        ClassNode command = new ClassNode();
        try (ZipFile jar = new ZipFile(System.getProperty("earthplatform.test.minecraftJar")); var in = jar.getInputStream(jar.getEntry("net/minecraft/server/commands/LocateCommand.class"))) {
            new ClassReader(in).accept(command, 0);
        }
        String context = "(L" + CommandContext.class.getName().replace('.', '/') + ";)I";
        List<String> hooked = new ArrayList<>();
        for (var method : command.methods) for (var at : method.instructions)
            if (at instanceof MethodInsnNode call && call.name.equals("locateStructure") && call.owner.equals(command.name)) {
                assertEquals(context, method.desc);
                assertNotEquals(0, method.access & Opcodes.ACC_STATIC);
                assertEquals("(Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/commands/arguments/ResourceOrTagKeyArgument$Result;)I", call.desc);
                hooked.add(method.name);
            }
        assertEquals(1, hooked.size());
        assertTrue(List.of("lambda$register$5", "method_43914").contains(hooked.getFirst()), hooked.toString());
    }

    /** These tests run in a loaded game, so the hook is in its class by now. */
    @Test void theHookIsInTheCommand() {
        assertTrue(java.util.Arrays.stream(net.minecraft.server.commands.LocateCommand.class.getDeclaredMethods()).anyMatch(m -> m.getName().contains("searchAside")));
        CommandSourceStack source = source(CommandSource.NULL, null);
        assertSame(CommandSource.NULL, ((io.earthplatform.minecraft.cubic.mixin.EarthCommandSenderMixin) source).earthplatform$sender());
    }
}

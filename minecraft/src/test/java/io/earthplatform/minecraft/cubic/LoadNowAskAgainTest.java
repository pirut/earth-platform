package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link ServerCubeWorld#loadNow} with a generator that asks to be asked again, on a world with just enough in it to load a
 * cube, whose server thread is the test's own.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LoadNowAskAgainTest {
    private static final long KEY = CubeKey.pack(1, 2, 3);
    @TempDir Path save;
    private CubeStorage storage;

    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach void close() throws Exception {
        if (storage != null) storage.close();
    }

    private static final class Again extends RuntimeException { Again() { super("still loading"); } }

    /** Never has a cube: it asks to be asked again, and answers nothing else of the engine's questions about failures. */
    private static class Asks implements CubeGenerator {
        final AtomicInteger calls = new AtomicInteger();
        @Override public String id() { return "asks"; }
        @Override public LevelChunkSection generate(int x, int y, int z) { calls.incrementAndGet(); throw new Again(); }
        @Override public boolean askAgain(Throwable failure) { return failure instanceof Again; }
        @Override public int surfaceY(int x, int z) { return 0; }
        @Override public void farColumn(int level, int x, int z, FarColumn out) {}
        @Override public int seaLevel() { return 0; }
    }

    private MinecraftServer server;

    private ServerCubeWorld world(CubeGenerator generator) throws Exception {
        server = make(GameTestServer.class);
        set(MinecraftServer.class, "serverThread", server, Thread.currentThread());
        set(MinecraftServer.class, "running", server, true);
        set(MinecraftServer.class, "levels", server, new HashMap<>());
        set(MinecraftServer.class, "profiler", server, InactiveProfiler.INSTANCE);
        set(MinecraftServer.class, "tickRateManager", server, make(ServerTickRateManager.class));
        set(BlockableEventLoop.class, "pendingRunnables", server, new java.util.concurrent.ConcurrentLinkedQueue<>());
        ServerLevel level = make(ServerLevel.class);
        set(ServerLevel.class, "server", level, server);
        ServerCubeWorld world = make(ServerCubeWorld.class);
        storage = new CubeStorage(save);
        set(CubeWorld.class, "cubes", world, new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        set(ServerCubeWorld.class, "server", world, level);
        set(ServerCubeWorld.class, "generator", world, generator);
        set(ServerCubeWorld.class, "storage", world, storage);
        set(ServerCubeWorld.class, "untouchedStores", world, new ServerCubeWorld.UntouchedStoreQueue<Object>(() -> false, key -> null, null, entry -> true, (key, failure) -> { }));
        set(ServerCubeWorld.class, "syncRetries", world, new SyncRetries<>(new SyncRetries.Allowance(System::nanoTime, line -> { }), world.new Asking()));
        set(ServerCubeWorld.class, "pending", world, new it.unimi.dsi.fastutil.longs.LongOpenHashSet());
        set(ServerCubeWorld.class, "failureRetries", world, new ServerCubeWorld.FailureRetries());
        set(ServerCubeWorld.class, "waits", world, io.earthplatform.geography.globe.GroundWaits.current());
        return world;
    }

    private static int failures(ServerCubeWorld world) throws Exception {
        var field = ServerCubeWorld.class.getDeclaredField("failures");
        field.setAccessible(true);
        return field.getInt(world);
    }

    private static it.unimi.dsi.fastutil.longs.LongOpenHashSet pending(ServerCubeWorld world) throws Exception {
        var field = ServerCubeWorld.class.getDeclaredField("pending");
        field.setAccessible(true);
        return (it.unimi.dsi.fastutil.longs.LongOpenHashSet) field.get(world);
    }

    /** The caller holds things half done: a {@code /place} whose jigsaw a {@code /fill} behind it must not overtake. */
    @Test void noneOfTheServersTasksRunInsideALoad() throws Exception {
        Asks generator = new Asks();
        ServerCubeWorld world = world(generator);
        List<String> ran = new ArrayList<>();
        server.tell(new TickTask(0, () -> ran.add("a command")));
        assertNull(world.loadNow(1, 2, 3));
        assertTrue(generator.calls.get() > 1, "tried again");
        assertTrue(ran.isEmpty(), "run inside the load: " + ran);
        // It was there to be run: the server's own wait does.
        server.managedBlock(() -> !ran.isEmpty());
        assertEquals(List.of("a command"), ran);
    }

    @Test void aWorkersAnswerIsStillTakenAfterALoadGaveUp() throws Exception {
        Asks generator = new Asks();
        ServerCubeWorld world = world(generator);
        assertTrue(pending(world).add(KEY));
        assertNull(world.loadNow(1, 2, 3));
        assertEquals(1, failures(world));
        assertTrue(pending(world).contains(KEY), "still asked for");
    }

    @Test void aWorkersAnswerIsStillTakenAfterALoadFailed() throws Exception {
        ServerCubeWorld world = world(new Asks() {
            @Override public LevelChunkSection generate(int x, int y, int z) { calls.incrementAndGet(); throw new IllegalStateException("broken"); }
        });
        assertTrue(pending(world).add(KEY));
        assertNull(world.loadNow(1, 2, 3));
        assertEquals(1, failures(world));
        assertTrue(pending(world).contains(KEY));
    }

    @Test void aServerThatStopsEndsTheLoad() throws Exception {
        Asks generator = new Asks() {
            @Override public LevelChunkSection generate(int x, int y, int z) {
                if (calls.incrementAndGet() == 2) server.halt(false);
                throw new Again();
            }
        };
        ServerCubeWorld world = world(generator);
        assertNull(world.loadNow(1, 2, 3));
        assertEquals(2, generator.calls.get());
        assertEquals(0, failures(world));
    }

    @Test void aNapLastsThroughAnInterruptAndHandsItBack() {
        long began = System.nanoTime();
        Thread.currentThread().interrupt();
        ServerCubeWorld.nap(() -> System.nanoTime() - began > 20_000_000);
        assertTrue(Thread.interrupted());
        assertTrue(System.nanoTime() - began > 20_000_000);
    }

    private static <T> T make(Class<T> of) throws Exception { return of.cast(unsafe().allocateInstance(of)); }
    private static void set(Class<?> owner, String name, Object target, Object value) throws Exception {
        long at = unsafe().objectFieldOffset(owner.getDeclaredField(name));
        if (value instanceof Boolean flag) unsafe().putBoolean(target, at, flag);
        else unsafe().putObject(target, at, value);
    }
    private static sun.misc.Unsafe unsafe() throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (sun.misc.Unsafe) field.get(null);
    }
}

package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.far.FarServer;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * A player going places: the real renderer and the real far server, in singleplayer, with no game, window or GL. Goes
 * through a tick as {@link FarRenderer#tick} does. In place of the meshers, a mesh takes two ticks, 512 at once. Reaches
 * the renderer by name, so that the same file also runs on a build from before columns were kept by memory.
 *
 * <p>In step (see {@link #inStep}) a tick is the same on every machine: what came is all put in, and what the tick gave to
 * the threads beside it, to make, plan or list, is done before the next.
 */
final class FarTrip implements AutoCloseable {
    /** What a column's mesh takes on the GPU by level, as {@link FarMeshCostBench} finds on the Cubic world type. */
    static final int[] MESH_BYTES = {6700, 6700, 6400, 9300, 10500, 11000, 12700, 14000, 14800};
    private static final int MESH_TICKS = 2, MESHES = 512;

    final FarRenderer renderer;
    final FarServer server;
    final CubeStorage storage;
    final CubeCodec codec;
    final Long2ObjectOpenHashMap<FarRenderer.Column> columns;
    final Long2IntOpenHashMap requested;
    final ServerPlayer player;
    private final Object pipe;
    private final java.util.Set<FarRenderer.Column> due;
    private final FarPlaces<FarRenderer.Column> places;
    private final ArrayDeque<Map.Entry<Integer, FarRenderer.Column>> building = new ArrayDeque<>();
    private final Map<String, Field> fields = new HashMap<>();
    /** Whether what came is let in: off, it waits as if still on its way. */
    boolean installing = true;
    private final MethodHandle apply, request, stoodAt, wake, grew, over;
    /** Keys asked for, each time. */
    final LongArrayList asked = new LongArrayList();
    /** By key, the ticks it was asked for at. */
    final Long2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.IntArrayList> askedAt = new Long2ObjectOpenHashMap<>();
    /** Requests that never get to the server. */
    java.util.function.LongPredicate lost = key -> false;
    /** How many ticks what the server sends is on its way; and what is, in the order sent. */
    int delay;
    private record Way(int due, LocalPipe.FarColumn column) {}
    private final ArrayDeque<Way> way = new ArrayDeque<>();
    /** Whether each tick waits for all it gave to other threads. Off for measuring: things then take the time they take. */
    private final boolean inStep;
    /** The server and its saves; and whether it is this trip's own, to be closed with it. */
    private final Host host;
    private final boolean alone;
    /** The player, if on another machine: columns come as packets then, encoded. */
    @javax.annotation.Nullable private final io.earthplatform.minecraft.cubic.far.FakeViewer remote;
    private record Packet(int due, CustomPacketPayload payload) {}
    private final ArrayDeque<Packet> packets = new ArrayDeque<>();
    /** Whether both sides know how to say that a column is still the same (see {@link FarChecks}): if not, one of them is older. */
    boolean checks;
    /** Told of each packet to the server and to the client. */
    Consumer<CustomPacketPayload> up = payload -> {}, down = payload -> {};
    /** What the server's own thread spent, on all trips. */
    static long serverNanos;
    /** The longest any one wait of a tick may take before the test fails, saying what for. */
    private static final long PATIENCE = 300_000_000_000L;
    int bx, bz, ticks, meshes, mostColumns;
    /** The longest any one call of the render thread's work took, in milliseconds, and which it was; Java stopped for its own memory in none of them, but in the longest of those. */
    double longest, longestCollecting;
    /** How long each of those calls took. */
    final it.unimi.dsi.fastutil.doubles.DoubleArrayList calls = new it.unimi.dsi.fastutil.doubles.DoubleArrayList();
    String longestWhat = "";
    private int[] stoodHere;
    /** How many ticks a plan takes: until it is done, the list of the one before is asked from. */
    int planTicks = 1;
    private int planBegun;

    @SuppressWarnings("unchecked")
    FarTrip(Path world, CubeGenerator generator, long serverCacheBytes, boolean inStep) throws Exception {
        this(new Host(world, generator, serverCacheBytes, inStep), inStep, true, null);
    }

    /** One of several players of a server, each on a machine of its own; see {@link #tickAll}. */
    FarTrip(Host host, boolean inStep) throws Exception { this(host, inStep, false, io.earthplatform.minecraft.cubic.far.FakeViewer.at(0, 0, true)); }

    /** A far server and its saves. */
    static final class Host implements AutoCloseable {
        final CubeStorage storage;
        final CubeCodec codec = new CubeCodec(SurfacePacketFixtures.biomes());
        final FarServer server;
        /** The far server's workers, in step only. */
        private Counted making;

        Host(Path world, CubeGenerator generator, long cacheBytes, boolean inStep) throws Exception {
            storage = new CubeStorage(world.resolve("cubes"));
            // No replay recorder in a test: columns go from the server straight to the renderer.
            Field bypass = LocalPipe.class.getDeclaredField("bypassDisabled");
            bypass.setAccessible(true);
            bypass.setInt(null, 1);
            server = new FarServer(generator, storage, codec, SurfacePacketFixtures.biomes());
            Class<?> recent = Class.forName(FarServer.class.getName() + "$Recent");
            var small = recent.getDeclaredConstructor(long.class);
            small.setAccessible(true);
            FarRendererFixture.set(FarServer.class, server, "cache", small.newInstance(cacheBytes));
            if (!inStep) return;
            // Counts every job until it is done; the pool itself cannot say so for one just being begun.
            Object workers = of(server, "workers");
            making = new Counted((ExecutorService) of(workers, "threads"));
            FarRendererFixture.set(workers.getClass(), workers, "threads", making);
            // Its look over the saves goes on beside the ticks too.
            if (of(server, "scan") instanceof Thread scan) {
                scan.join(PATIENCE / 1_000_000);
                if (scan.isAlive()) throw new AssertionError("still looking over the saves after five minutes");
            }
        }

        @Override public void close() throws java.io.IOException {
            server.close();
            // The server's look over the saves goes on past that, and would write to a folder being deleted.
            for (Thread thread : Thread.getAllStackTraces().keySet())
                if (thread.getName().equals("Far builds scan")) {
                    try { thread.join(10_000); }
                    catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                }
            storage.close();
        }
    }

    @SuppressWarnings("unchecked")
    private FarTrip(Host host, boolean inStep, boolean alone, @javax.annotation.Nullable io.earthplatform.minecraft.cubic.far.FakeViewer remote) throws Exception {
        this.host = host;
        this.alone = alone;
        this.remote = remote;
        this.inStep = inStep;
        renderer = FarRendererFixture.renderer();
        pipe = remote == null ? LocalPipe.attach(FarRendererFixture.DIMENSION) : null;
        columns = (Long2ObjectOpenHashMap<FarRenderer.Column>) get("columns");
        requested = (Long2IntOpenHashMap) get("requested");
        due = (java.util.Set<FarRenderer.Column>) get("dueColumns");
        places = (FarPlaces<FarRenderer.Column>) get("places");
        storage = host.storage;
        codec = host.codec;
        server = host.server;
        // Frames have time enough for all that is ready.
        if (inStep) set("installs", new FarInstallBudget(1000 * FarInstallBudget.TICK));
        player = remote != null ? remote : player();
        set("server", (Consumer<CustomPacketPayload>) payload -> {
            up.accept(payload);
            long[] all = payload instanceof CubePayloads.FarRequest request ? request.keys() : payload instanceof CubePayloads.FarCheck check ? check.keys() : null;
            if (all == null) return;
            asked.addElements(asked.size(), all);
            for (long key : all) askedAt.computeIfAbsent(key, none -> new it.unimi.dsi.fastutil.ints.IntArrayList()).add(ticks);
            if (payload instanceof CubePayloads.FarCheck check) {
                // Packets do not get lost by halves; which are is for the test to say, and it never means a part of one.
                if (java.util.Arrays.stream(all).noneMatch(lost)) spent(() -> server.check(player, check));
                return;
            }
            long[] keys = java.util.Arrays.stream(all).filter(key -> !lost.test(key)).toArray();
            // A request of nothing says something of its own.
            if (keys.length > 0 || all.length == 0) spent(() -> server.request(player, keys));
        });
        set("checks", new FarChecks(() -> checks, false));
        apply = find("apply", MethodType.methodType(void.class, FarRenderer.PlanSnapshot.class));
        request = find("request", MethodType.methodType(void.class));
        stoodAt = find("stoodAt", MethodType.methodType(void.class, int.class, int.class));
        wake = find("wakeSlice", MethodType.methodType(void.class));
        over = find("over", MethodType.methodType(long.class));
        grew = find("grew", MethodType.methodType(void.class, long.class, long.class, int.class));
    }

    private static Object of(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    /** Runs jobs on another executor, and counts those not finished. */
    private static final class Counted extends java.util.concurrent.AbstractExecutorService {
        private final ExecutorService on;
        /** Jobs not finished, waiting ones included. */
        private int open;

        Counted(ExecutorService on) { this.on = on; }

        private synchronized void count(int more) { if ((open += more) == 0) notifyAll(); }

        /** Waits until none is left, {@link #PATIENCE} at most; how many are. */
        synchronized int left() throws InterruptedException {
            long until = System.nanoTime() + PATIENCE;
            for (long wait; open > 0 && (wait = until - System.nanoTime()) > 0; ) wait(wait / 1_000_000 + 1);
            return open;
        }

        @Override public void execute(Runnable job) {
            count(1);
            try {
                on.execute(() -> {
                    try { job.run(); }
                    finally { count(-1); }
                });
            } catch (java.util.concurrent.RejectedExecutionException closed) {
                count(-1);
                throw closed;
            }
        }

        @Override public void shutdown() { on.shutdown(); }
        @Override public List<Runnable> shutdownNow() { return on.shutdownNow(); }
        @Override public boolean isShutdown() { return on.isShutdown(); }
        @Override public boolean isTerminated() { return on.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) throws InterruptedException { return on.awaitTermination(timeout, unit); }
    }

    private AssertionError late(String what) { return new AssertionError("tick " + ticks + ": after five minutes, still " + what); }

    /** Waits for {@code job}, which another thread does; none if null. */
    private void await(java.util.concurrent.Future<?> job, String what) throws Exception {
        try { if (job != null) job.get(PATIENCE, java.util.concurrent.TimeUnit.NANOSECONDS); }
        catch (java.util.concurrent.TimeoutException over) { throw late(what); }
    }

    /** How many columns came and are not in the renderer yet. */
    private int received() throws Exception { return ((FarDecodeQueue<?>) get("decodes")).size() + LocalPipe.farCount(FarRendererFixture.DIMENSION); }

    /** Frames until all that came is in the renderer: other threads make it ready. */
    private void installAll() throws Exception {
        long until = System.nanoTime() + PATIENCE;
        for (int left; (left = received()) > 0; ) {
            if (System.nanoTime() - until > 0) throw late(left + " columns come and not put in");
            renderer.installFrame();
            if (received() > 0) java.util.concurrent.locks.LockSupport.parkNanos(50_000L);
        }
    }

    /** Waits for what this tick gave to other threads: columns to be made, a plan, and a list of columns to lay by, sorted. */
    private void finishTick() throws Exception {
        int left = host.making.left();
        if (left > 0) throw late(left + " columns being made by the server");
        await((CompletableFuture<?>) get("pendingPlan"), "a plan being made");
        sorted();
    }

    private void sorted() throws Exception { await((java.util.concurrent.Future<?>) of(get("eviction"), "sorting"), "a list being sorted of columns to lay by"); }

    private static MethodHandle find(String name, MethodType type) throws Exception {
        try { return MethodHandles.privateLookupIn(FarRenderer.class, MethodHandles.lookup()).findVirtual(FarRenderer.class, name, type); }
        catch (NoSuchMethodException missing) { return null; }
    }

    Object get(String name) throws Exception { return field(name).get(renderer); }

    void set(String name, Object value) throws Exception { field(name).set(renderer, value); }

    boolean has(String name) {
        try { return field(name) != null; }
        catch (Exception missing) { return false; }
    }

    private Field field(String name) throws Exception {
        Field field = fields.get(name);
        if (field == null) {
            field = FarRenderer.class.getDeclaredField(name);
            field.setAccessible(true);
            fields.put(name, field);
        }
        return field;
    }

    /** A player in this process, as far as the far server looks, with a session as after its first request. */
    @SuppressWarnings("unchecked") private ServerPlayer player() throws Exception {
        ServerPlayer player = FarRendererFixture.hollow(ServerPlayer.class);
        ServerLevel level = FarRendererFixture.hollow(ServerLevel.class);
        FarRendererFixture.set(Level.class, level, "dimension", FarRendererFixture.DIMENSION);
        FarRendererFixture.set(Entity.class, player, "level", level);
        FarRendererFixture.set(Entity.class, player, "uuid", new UUID(1, 2));
        FarRendererFixture.set(Entity.class, player, "blockPosition", BlockPos.ZERO);
        var connection = FarRendererFixture.hollow(Wire.class);
        connection.sent = new java.util.ArrayList<>();
        connection.trip = this;
        FarRendererFixture.set(ServerCommonPacketListenerImpl.class, connection, "connection", FarRendererFixture.hollow(net.minecraft.network.Connection.class));
        FarRendererFixture.set(ServerPlayer.class, player, "connection", connection);
        Class<?> type = Class.forName(FarServer.class.getName() + "$Session");
        var make = type.getDeclaredConstructor(Object.class);
        make.setAccessible(true);
        Object session = make.newInstance(connection);
        Field sessions = FarServer.class.getDeclaredField("sessions"), lanes = FarServer.class.getDeclaredField("lanes");
        sessions.setAccessible(true);
        lanes.setAccessible(true);
        ((Map<UUID, Object>) sessions.get(server)).put(player.getUUID(), session);
        Object[] one = (Object[]) java.lang.reflect.Array.newInstance(type, 1);
        one[0] = session;
        lanes.set(server, one);
        return player;
    }

    /** Its client does not know refusals: the renderer reads none. */
    private static final class Wire extends ServerGamePacketListenerImpl {
        private List<CustomPacketPayload> sent;
        private FarTrip trip;
        private List<CustomPacketPayload> take() {
            List<CustomPacketPayload> out = sent;
            sent = new java.util.ArrayList<>();
            return out;
        }
        @Override public void send(net.minecraft.network.protocol.Packet<?> packet) {
            sent.add(((net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket) packet).payload());
        }
        @Override public void send(net.minecraft.network.protocol.Packet<?> packet, net.minecraft.network.PacketSendListener listener) { send(packet); }
        private Wire() { super(null, null, null, net.minecraft.server.network.CommonListenerCookie.createInitial(null, false)); }
        @Override public boolean hasChannel(CustomPacketPayload.Type<?> type) {
            return trip.checks && (type == CubePayloads.FarSame.TYPE || type == CubePayloads.FarAsOf.TYPE);
        }
    }

    /** What the server believes this player has. */
    LongOpenHashSet sent() throws Exception {
        Field sessions = FarServer.class.getDeclaredField("sessions");
        sessions.setAccessible(true);
        Object session = ((Map<?, ?>) sessions.get(server)).get(player.getUUID());
        Field sent = session.getClass().getDeclaredField("sent");
        sent.setAccessible(true);
        return (LongOpenHashSet) sent.get(session);
    }

    void go(int bx, int bz) throws Exception {
        this.bx = bx;
        this.bz = bz;
        if (remote != null) remote.move(bx, bz);
        else FarRendererFixture.set(Entity.class, player, "blockPosition", new BlockPos(bx, 100, bz));
    }

    void stoodAt() throws Exception { call(stoodAt, renderer, bx, bz); }

    private static Object call(MethodHandle handle, Object... arguments) throws Exception {
        try { return handle.invokeWithArguments(arguments); }
        catch (Exception | Error failed) { throw failed; }
        catch (Throwable failed) { throw new IllegalStateException(failed); }
    }

    /** Calls one of the renderer's own methods, on a column. */
    void call(String name, FarRenderer.Column column) throws Exception {
        call(find(name, MethodType.methodType(void.class, FarRenderer.Column.class)), renderer, column);
    }

    /**
     * A generator whose columns are a few of another's, handed out again and again, each its own by a drop: made in no
     * time and sharing their memory, so a trip of many views needs neither a minute nor gigabytes.
     */
    static final class Samples implements CubeGenerator {
        private static final int KINDS = 4;
        private final CubeGenerator from;
        private final FarColumn[] made = new FarColumn[(Far.MAX_LEVEL + 1) * KINDS];

        Samples(CubeGenerator from) { this.from = from; }

        @Override public void farColumn(int level, int x, int z, FarColumn out) { from.farColumn(level, x, z, out); }

        @Override public void farColumnCompact(int level, int x, int z, FarColumn out) {
            int kind = Math.floorMod(x + 2 * z, KINDS);
            FarColumn sample;
            synchronized (made) {
                sample = made[level * KINDS + kind];
                if (sample == null) from.farColumnCompact(level, 3000 / Far.width(level) + kind, 0, sample = made[level * KINDS + kind] = new FarColumn());
            }
            out.bottom = sample.bottom;
            out.packet = sample.packet;
            out.sections.addAll(sample.sections);
            System.arraycopy(sample.drops, 0, out.drops, 0, 256);
            out.drops[0] = (short) (Far.key(level, x, z) * 0x9E3779B97F4A7C15L >>> 56);
        }

        @Override public String id() { return "samples"; }
        @Override public LevelChunkSection generate(int x, int y, int z) { return from.generate(x, y, z); }
        @Override public int surfaceY(int x, int z) { return from.surfaceY(x, z); }
        @Override public int seaLevel() { return from.seaLevel(); }
    }

    private interface Work { void run() throws Throwable; }

    private static long collections() {
        long count = 0;
        for (var collector : COLLECTORS) count += collector.getCollectionCount();
        return count;
    }

    private static final List<java.lang.management.GarbageCollectorMXBean> COLLECTORS = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();

    private void timed(String what, Work work) throws Exception {
        long collections = collections();
        long start = System.nanoTime();
        try { work.run(); }
        catch (Exception | Error failed) { throw failed; }
        catch (Throwable failed) { throw new IllegalStateException(failed); }
        double ms = (System.nanoTime() - start) / 1e6;
        calls.add(ms);
        if (collections != collections()) longestCollecting = Math.max(longestCollecting, ms);
        else if (ms > longest) { longest = ms; longestWhat = what; }
    }

    /** A tick of both sides, with one frame. */
    void tick() throws Exception { tick(1, 0); }

    /** A tick of both sides, with {@code frames} frames, spread over {@code nanos}: for measuring only, as nothing in step needs time to pass. */
    void tick(int frames, long nanos) throws Exception {
        clientTick(frames, nanos);
        spent(() -> server.tick(List.of(player)));
        serverSent();
        if (inStep) finishTick();
    }

    private static void spent(Runnable work) {
        long start = System.nanoTime();
        try { work.run(); }
        finally { serverNanos += System.nanoTime() - start; }
    }

    /** A tick of a server and all its players. */
    static void tickAll(List<FarTrip> trips) throws Exception {
        for (FarTrip trip : trips) trip.clientTick(1, 0);
        List<ServerPlayer> players = trips.stream().map(trip -> trip.player).toList();
        spent(() -> trips.get(0).server.tick(players));
        for (FarTrip trip : trips) trip.serverSent();
        for (FarTrip trip : trips) if (trip.inStep) trip.finishTick();
    }

    private void fromServer(CustomPacketPayload payload) {
        if (payload instanceof CubePayloads.FarColumnData column) renderer.receive(column);
        else if (payload instanceof CubePayloads.FarAsOf said) renderer.asOf(said);
        else if (payload instanceof CubePayloads.FarSame named) renderer.same(named);
    }

    /** What the server sent this tick is on its way. */
    private void serverSent() {
        for (CustomPacketPayload payload : remote != null ? remote.take() : ((Wire) player.connection).take()) {
            down.accept(payload);
            packets.add(new Packet(ticks + Math.max(1, delay), payload));
        }
        if (delay > 0 || !way.isEmpty())
            for (LocalPipe.FarColumn sent; (sent = LocalPipe.pollFarReal(FarRendererFixture.DIMENSION)) != null; ) way.add(new Way(ticks + delay, sent));
        mostColumns = Math.max(mostColumns, columns.size());
    }

    private void clientTick(int frames, long nanos) throws Exception {
        long begun = System.nanoTime();
        set("ticks", ++ticks);
        while (!packets.isEmpty() && packets.peek().due <= ticks) fromServer(packets.poll().payload);
        while (!way.isEmpty() && way.peek().due <= ticks) LocalPipe.sendFar(FarRendererFixture.DIMENSION, way.poll().column);
        renderer.leaveBehind(bx, bz);
        if (stoodAt != null) timed("stood", () -> stoodAt.invoke(renderer, bx, bz));
        for (int frame = 1; frame <= frames; frame++) {
            if (installing) timed("install", renderer::installFrame);
            if (installing && inStep) installAll();
            for (long wait; (wait = begun + nanos * frame / (frames + 1) - System.nanoTime()) > 0; ) java.util.concurrent.locks.LockSupport.parkNanos(wait);
        }
        mesh();
        plan();
        timed("request", () -> request.invoke(renderer));
    }

    boolean onItsWay(long key) { return way.stream().anyMatch(sent -> sent.column.key() == key); }

    void ticks(int count) throws Exception { for (int i = 0; i < count; i++) tick(); }

    interface There { boolean is() throws Exception; }

    /** Ticks until {@code there}; fails, saying {@code what} never came, after a thousand. */
    void until(String what, There there) throws Exception {
        for (int i = 0; !there.is(); i++) {
            if (i == 1000) throw new AssertionError("tick " + ticks + ": not after 1000 ticks: " + what);
            tick();
        }
    }

    /** The columns a tick frees before the rest waits for the next. */
    private static final int FREED = 512;

    /** A slice of evicting ends after a millisecond: goes on with what a slow machine had no time for, of {@code held} columns before it. */
    private void evictOn(int held) throws Exception {
        var eviction = (FarEviction<?>) get("eviction");
        var kept = (FarKept) get("kept");
        while (held - columns.size() < FREED && (eviction.running() || (long) call(over, renderer) > 0 && kept.size() > 0)) {
            sorted();
            // It runs once a tick.
            set("evictedAt", ticks - 1);
            renderer.evictSlice();
        }
    }

    @SuppressWarnings("unchecked") private void plan() throws Exception {
        var pending = (CompletableFuture<FarRenderer.PlanSnapshot>) get("pendingPlan");
        if (pending == null) {
            int held = columns.size();
            timed("evictSlice", renderer::evictSlice);
            if (inStep) evictOn(held);
        }
        if (wake != null) {
            timed("wake", () -> wake.invoke(renderer));
            while (inStep && !((LongArrayList) get("waking")).isEmpty()) call(wake, renderer);
        }
        if (pending != null && ticks - planBegun < planTicks) return;
        if (pending != null) {
            // A tick is 50 ms, longer than any plan.
            var done = pending.join();
            set("pendingPlan", null);
            if (Math.abs((long) bx - done.bx()) < Far.width(Far.MAX_LEVEL) && Math.abs((long) bz - done.bz()) < Far.width(Far.MAX_LEVEL)) {
                timed("apply", () -> apply.invoke(renderer, done));
                timed("evict", renderer::evict);
            }
        }
        boolean moved = stoodHere == null || Math.abs((long) bx - stoodHere[0]) >= 64 || Math.abs((long) bz - stoodHere[1]) >= 64;
        if (ticks % 10 != 0 && !moved) return;
        stoodHere = new int[] {bx, bz};
        planBegun = ticks;
        var input = snapshot();
        var batch = (FarPlanColumns<FarRenderer.Column>) get("changedColumns");
        set("changedColumns", new FarPlanColumns<FarRenderer.Column>());
        if (has("plannedBatch")) set("plannedBatch", batch);
        boolean asks = !CubicClient.inReplay();
        int[] went = !has("stood") || !asks ? new int[0]
                : (int[]) call(find("stood", MethodType.methodType(int[].class, int.class, int.class)), renderer, bx, bz);
        set("pendingPlan", CompletableFuture.supplyAsync(() -> {
            try { take(batch, input, went); }
            catch (Exception failed) { throw new IllegalStateException(failed); }
            return input.compute();
        }, (ExecutorService) get("PLANNER")));
    }

    private void take(FarPlanColumns<FarRenderer.Column> batch, FarRenderer.PlanSnapshot input, int[] went) throws Exception {
        if (!has("plannerHeld")) {
            batch.apply(input.columns(), input.meshed());
            return;
        }
        Object held = get("plannerHeld");
        call(MethodHandles.privateLookupIn(FarPlanColumns.class, MethodHandles.lookup())
                .findVirtual(FarPlanColumns.class, "apply", MethodType.methodType(void.class, Long2ObjectOpenHashMap.class, LongOpenHashSet.class, held.getClass(), int[].class, int.class))
                , batch, input.columns(), input.meshed(), held, went, input.tick());
    }

    /** The plan's input, unzoomed, its parts by name as an older build has fewer. */
    private FarRenderer.PlanSnapshot snapshot() throws Exception {
        var parts = FarRenderer.PlanSnapshot.class.getRecordComponents();
        Object[] values = new Object[parts.length];
        Class<?>[] types = new Class<?>[parts.length];
        for (int i = 0; i < parts.length; i++) {
            types[i] = parts[i].getType();
            values[i] = switch (parts[i].getName()) {
                case "bx" -> bx;
                case "bz" -> bz;
                case "finest" -> finestLevel;
                case "hole" -> Far.hole();
                case "outer" -> Far.outer();
                case "lookZ" -> 1.0;
                case "eye" -> new Vec3(bx, 100, bz);
                case "motion" -> FarZoom.Motion.STILL;
                case "columns" -> get("plannerColumns");
                case "meshed" -> get("plannerMeshed");
                case "walkSplit" -> get("walkSplit");
                case "oldSplit" -> get("zoomSplit");
                case "oldWanted" -> get("wantedKeys");
                case "asked" -> new Long2IntOpenHashMap();
                case "tick" -> ticks;
                case "out" -> new FarRenderer.PlanResult();
                case "sights" -> java.util.List.of();
                case "held" -> get("plannerHeld");
                case "asks" -> !CubicClient.inReplay();
                default -> types[i] == int.class ? (Object) 0 : types[i] == double.class ? (Object) 0.0 : types[i] == float.class ? (Object) 0F
                        : types[i] == boolean.class ? (Object) false : null;
            };
        }
        var make = FarRenderer.PlanSnapshot.class.getDeclaredConstructor(types);
        make.setAccessible(true);
        return make.newInstance(values);
    }

    /** The meshers: first meshes first, and what a finished one changes in the renderer. */
    @SuppressWarnings("unchecked") private void mesh() throws Exception {
        while (!building.isEmpty() && building.peek().getKey() <= ticks) {
            var column = building.poll().getValue();
            column.building = false;
            if (columns.get(column.key) != column) continue;
            boolean first = !column.meshed;
            column.meshed = true;
            column.showingPreview = false;
            places.meshed(column);
            if (first) ((FarPlanColumns<FarRenderer.Column>) get("changedColumns")).set(column.key, column, true);
            long grown = MESH_BYTES[column.level] - column.bytes;
            column.bytes += grown;
            set("vertexBytes", (long) get("vertexBytes") + grown);
            if (grew != null) call(grew, renderer, column.key, grown, 0);
            if (column.stale && column.due < 0) { column.due = ticks + 3; due.add(column); }
        }
        if (due.isEmpty()) return;
        var ready = due.stream().filter(column -> column.due <= ticks)
                .sorted(java.util.Comparator.comparing((FarRenderer.Column column) -> !column.building).thenComparing(column -> column.meshed)).toList();
        for (var column : ready) {
            if (!column.building && building.size() >= MESHES) break;
            column.due = -1;
            due.remove(column);
            if (column.building) { column.stale = true; continue; }
            column.building = true;
            column.stale = false;
            column.meshings++;
            meshes++;
            building.add(Map.entry(ticks + MESH_TICKS, column));
        }
    }

    /** The finest level a view goes down to, as {@link FarZoom#finest}. */
    static int finestLevel = Far.MIN_LEVEL;

    /** The columns a view from here draws: each level's own ring. */
    static LongArrayList view(int bx, int bz) {
        LongArrayList keys = new LongArrayList();
        Far.around(bx, bz, finestLevel, Far.hole(), Far.outer(), key -> {
            if (!Far.refined(Far.level(key), Far.x(key), Far.z(key), bx, bz, finestLevel)) keys.add(key);
        });
        return keys;
    }

    /** How many of them stand, real and meshed. */
    int drawn(LongArrayList view) {
        int drawn = 0;
        for (int i = 0; i < view.size(); i++) {
            var column = columns.get(view.getLong(i));
            if (column != null && column.meshed && !column.preview) drawn++;
        }
        return drawn;
    }

    /**
     * How many of them can be drawn at their own level: a column is drawn in place of its four only while not all of
     * them stand, each itself or by its own four.
     */
    int drawable(LongArrayList view, int bx, int bz) {
        int drawn = 0;
        for (int i = 0; i < view.size(); i++) {
            long key = view.getLong(i);
            if (!stands(key)) continue;
            boolean whole = true;
            for (int level = Far.level(key), x = Far.x(key), z = Far.z(key); whole && level < Far.MAX_LEVEL; level++, x >>= 1, z >>= 1)
                for (int side = 0; side < 4; side++) whole &= ready(Far.key(level, (x & -2) + (side & 1), (z & -2) + (side >> 1)), bx, bz);
            if (whole) drawn++;
        }
        return drawn;
    }

    private boolean stands(long key) {
        var column = columns.get(key);
        return column != null && column.meshed && !column.preview;
    }

    private boolean ready(long key, int bx, int bz) {
        if (stands(key)) return true;
        int level = Far.level(key), x = Far.x(key), z = Far.z(key);
        if (level == finestLevel || !Far.refined(level, x, z, bx, bz, finestLevel)) return false;
        for (int side = 0; side < 4; side++) if (!ready(Far.key(level - 1, 2 * x + (side & 1), 2 * z + (side >> 1)), bx, bz)) return false;
        return true;
    }

    /** Nothing left to ask for, to come or to mesh. */
    boolean settled() throws Exception {
        return drawn(view(bx, bz)) == view(bx, bz).size() && requested.isEmpty() && way.isEmpty() && packets.isEmpty() && due.isEmpty() && building.isEmpty()
                && !LocalPipe.hasFar(FarRendererFixture.DIMENSION);
    }

    /** Ticks until the view here stands whole and nothing more comes. */
    void settle(int most) throws Exception {
        for (int i = 0, still = 0; i < most; i++) {
            tick(1, inStep ? 0 : 2_000_000);
            still = settled() ? still + 1 : 0;
            if (still > 25) return;
        }
        throw new AssertionError("not settled after " + most + " ticks: " + drawn(view(bx, bz)) + " of " + view(bx, bz).size() + " drawn, "
                + requested.size() + " asked for, " + due.size() + " due");
    }

    @Override public void close() throws java.io.IOException {
        if (remote == null) LocalPipe.detach(FarRendererFixture.DIMENSION, pipe);
        renderer.close();
        if (alone) host.close();
    }
}

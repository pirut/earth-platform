package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.far.FakeViewer;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.far.FarServer;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Path;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * A player's far view loading over the real {@link FarServer}, tick by tick: the client's half is the far renderer's own
 * order, request window and asking ({@link FarRenderer#priority}, {@link FarRequests}, {@link FarRequestWindow}), put
 * together here as {@code FarRenderer} does, without the drawing. Packets take a tick each way. The server makes so many
 * real columns and so many stand-ins a tick, in the order its own workers take them (see {@link Pace}), so real columns
 * come later than stand-ins as they do in the game, and a run gives nearly the same answer every time.
 */
final class FarViewOrderSim implements AutoCloseable {
    private static final int PLAN_TICKS = 10, RETRY_TICKS = 200, REFRESH = 2048;

    final FarServer server;
    final FakeViewer viewer;
    private final CubeStorage storage;
    /** The connection takes a tick's share of bytes every so many ticks. */
    private final int every;
    private final FarRequestLink link;
    @Nullable private final Object pipe;
    private final FarRequestWindow window = new FarRequestWindow(512, 4096);
    final Long2IntOpenHashMap requested = new Long2IntOpenHashMap(), previewsAsked = new Long2IntOpenHashMap();
    final LongOpenHashSet real = new LongOpenHashSet(), standIns = new LongOpenHashSet(), unmeshed = new LongOpenHashSet();
    private LongArrayList plan = new LongArrayList(), previewPlan = new LongArrayList();
    private Plan pending;
    private int planned, previewCursor;
    private boolean replanned, planNow = true, previews;
    int ticks, bx, bz;
    private double lookX, lookZ = 1;
    /** Real columns sent, by key, and the tick the first of each went; what they and the stand-ins weighed. */
    final Long2IntOpenHashMap sentAt = new Long2IntOpenHashMap();
    /** Places sent anything at all, a stand-in or the real column. */
    final LongOpenHashSet shown = new LongOpenHashSet();
    long columnBytes, standInBytes;
    int columnsSent, standInsSent, unwanted, unwantedStandIns, refused, expired, forgotten;

    /**
     * A generator that makes only so many real columns and stand-ins a tick; its server's workers wait at it as they
     * would for the processor.
     */
    static final class Pace implements java.lang.reflect.InvocationHandler {
        private final CubeGenerator generator;
        private final int realPerTick, standInsPerTick;
        private final java.util.concurrent.Semaphore real = new java.util.concurrent.Semaphore(0, true), standIns = new java.util.concurrent.Semaphore(0, true);

        /** 0 real columns a tick for as many as are asked for. */
        Pace(CubeGenerator generator, int realPerTick, int standInsPerTick) {
            this.generator = generator;
            this.realPerTick = realPerTick;
            this.standInsPerTick = standInsPerTick;
        }

        CubeGenerator paced() {
            return realPerTick == 0 ? generator : (CubeGenerator) java.lang.reflect.Proxy.newProxyInstance(CubeGenerator.class.getClassLoader(), new Class<?>[] {CubeGenerator.class}, this);
        }

        @Override public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] arguments) throws Throwable {
            switch (method.getName()) {
                case "farColumn", "farColumnCompact" -> real.acquire();
                case "farPreview" -> standIns.acquire();
                default -> {}
            }
            try { return method.invoke(generator, arguments); }
            catch (java.lang.reflect.InvocationTargetException failed) { throw failed.getCause(); }
        }

        /** A tick's worth is made; returns once the workers are done with it. */
        void tick(FarServer server) throws InterruptedException {
            if (realPerTick == 0) { FakeViewer.settle(server); return; }
            real.drainPermits();
            standIns.drainPermits();
            real.release(realPerTick);
            standIns.release(standInsPerTick);
            for (int quiet = 0; quiet < 3; Thread.sleep(0, 300_000)) quiet = FakeViewer.working(server) ? 0 : quiet + 1;
        }

        void open() {
            real.release(1 << 20);
            standIns.release(1 << 20);
        }
    }

    private final Pace pace;

    private record Plan(LongArrayList plan, LongArrayList previews, int bx, int bz) {}

    /** A server that makes all it is asked for before its tick. */
    FarViewOrderSim(CubeGenerator generator, Path world, int every, boolean linked) { this(new Pace(generator, 0, 0), world, every, linked); }

    /** {@code every} 0 is a player in the server's own process, whom nothing holds back; {@code linked} has the client half. */
    FarViewOrderSim(Pace pace, Path world, int every, boolean linked) {
        this.pace = pace;
        // As the server decides it; the packet that says so is sent for an Earth generator only.
        previews = pace.generator.farPreviews(Far.MAX_LEVEL);
        var biomes = SurfacePacketFixtures.biomes();
        storage = new CubeStorage(world.resolve("cubes"));
        server = new FarServer(pace.paced(), storage, new CubeCodec(biomes), biomes);
        this.every = every;
        viewer = FakeViewer.at(0, 0, every > 0);
        viewer.knowsRefusals(linked);
        requested.defaultReturnValue(Integer.MIN_VALUE / 2);
        link = linked ? new FarRequestLink(() -> true, packet -> {
            forgotten += packet.keys().length;
            server.forget(viewer, packet.keys());
        }) : null;
        sentAt.defaultReturnValue(-1);
        pipe = every == 0 ? attach() : null;
    }

    /** Hands columns over in this process, as singleplayer does; the tests' loader counts as a dedicated server, which never does. */
    private static Object attach() {
        bypass(1);
        return LocalPipe.attach(FakeViewer.DIMENSION);
    }

    private static void bypass(int state) {
        try {
            var field = LocalPipe.class.getDeclaredField("bypassDisabled");
            field.setAccessible(true);
            field.setInt(null, state);
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }

    void look(double x, double z) {
        lookX = x;
        lookZ = z;
        viewer.look(x, z);
        planNow = true;
    }

    void teleport(int x, int z) {
        bx = x;
        bz = z;
        viewer.move(x, z);
        planNow = true;
    }

    private boolean wanted(long key) { return Far.kept(key, bx, bz, Far.MIN_LEVEL, Far.hole(), Far.outer()); }

    /** The columns drawn within 60 degrees of the look, as the renderer counts its view. */
    LongOpenHashSet drawnInView() {
        LongOpenHashSet out = new LongOpenHashSet();
        Far.around(bx, bz, key -> { if (!Far.refined(Far.level(key), Far.x(key), Far.z(key), bx, bz) && inView(key)) out.add(key); });
        return out;
    }

    private boolean inView(long key) {
        int width = Far.width(Far.level(key));
        double cx = (Far.x(key) + 0.5) * width - bx, cz = (Far.z(key) + 0.5) * width - bz, length = Math.sqrt(cx * cx + cz * cz);
        return length < width || cx * lookX + cz * lookZ >= 0.5 * length;
    }

    void tick() throws InterruptedException {
        ticks++;
        window.tick();
        for (CustomPacketPayload packet : viewer.take()) receive(packet);
        if (pipe != null) {
            for (LocalPipe.FarColumn column; (column = LocalPipe.pollFarReal(FakeViewer.DIMENSION)) != null; ) receive(column.key(), false);
            for (LocalPipe.FarColumn column; (column = LocalPipe.pollFarPreview(FakeViewer.DIMENSION)) != null; ) receive(column.key(), true);
        }
        if (link != null) link.readRefusals(requested, previewsAsked, key -> false);
        if (pending != null) {
            if (pending.bx == bx && pending.bz == bz) apply(pending);
            pending = null;
        }
        if (planNow || ticks % PLAN_TICKS == 0) {
            planNow = false;
            pending = plan();
        }
        request();
        askPreviews();
        pace.tick(server);
        viewer.writable(every <= 1 || ticks % every == 0);
        server.tick(List.of(viewer));
        for (CustomPacketPayload packet : viewer.sentSoFar()) if (packet instanceof CubePayloads.FarColumnData column) {
            shown.add(column.key());
            if (column.preview()) {
                standInsSent++;
                // For a place left behind, or one whose real column has gone out.
                if (!wanted(column.key()) || sentAt.containsKey(column.key())) unwantedStandIns++;
                standInBytes += column.size();
                continue;
            }
            columnsSent++;
            columnBytes += column.size();
            sentAt.putIfAbsent(column.key(), ticks);
            if (!wanted(column.key())) unwanted++;
        }
    }

    private void receive(CustomPacketPayload packet) {
        if (packet instanceof CubePayloads.EarthScale scale) previews = scale.previews();
        else if (packet instanceof CubePayloads.FarColumnData column) receive(column.key(), column.preview());
        else if (packet instanceof CubePayloads.FarRefused no) {
            refused += no.keys().length + no.standIns().length;
            link.refused(no);
        }
    }

    private void receive(long key, boolean preview) {
        if (pipe != null) {
            shown.add(key);
            if (!preview) {
                columnsSent++;
                sentAt.putIfAbsent(key, ticks - 1);
                if (!wanted(key)) unwanted++;
            } else {
                standInsSent++;
                if (!wanted(key) || sentAt.containsKey(key)) unwantedStandIns++;
            }
        }
        previewsAsked.remove(key);
        if (preview) {
            if (!real.contains(key)) standIns.add(key);
            return;
        }
        window.received();
        requested.remove(key);
        standIns.remove(key);
        real.add(key);
        if (link != null && link.holdsBack(key)) unmeshed.add(key);
    }

    /** What {@code FarRenderer.PlanSnapshot#compute} gives a player standing still, with every column that came taken as meshed. */
    private Plan plan() {
        LongArrayList missing = new LongArrayList(), bare = new LongArrayList(), bareLater = new LongArrayList();
        int[] near = new int[2];
        int finest = Far.MIN_LEVEL;
        Far.around(bx, bz, key -> {
            int level = Far.level(key);
            boolean held = real.contains(key) || standIns.contains(key), refined = Far.refined(level, Far.x(key), Far.z(key), bx, bz);
            if (previews && !held && level >= Far.PREVIEW_LEVEL) {
                if (level >= Far.BACKDROP_LEVEL) bare.add(key);
                else if (level > finest + 1 && !refined) bareLater.add(key);
            }
            if (!refined && level <= finest + 1 && inView(key)) { near[0]++; if (!held) near[1]++; }
            if (!real.contains(key)) missing.add(key);
        });
        LongArrayList order = new LongArrayList(), standInOrder = new LongArrayList();
        FarRenderer.sortByRank(missing, key -> FarRenderer.priority(key, bx, bz, lookX, lookZ, finest, Far.hole(), Far.outer(), this::childrenReady));
        order.addAll(missing);
        if (previews) {
            // As the renderer: those asked for and still awaited are not planned again.
            java.util.function.LongPredicate awaited = key -> previewsAsked.containsKey(key) && ticks - previewsAsked.get(key) <= RETRY_TICKS;
            bare.removeIf(awaited);
            bareLater.removeIf(awaited);
            FarRenderer.sortByRank(bare, key -> FarRenderer.standInOrder(key, bx, bz, lookX, lookZ, finest, Far.hole(), Far.outer()));
            FarRenderer.sortByRank(bareLater, key -> FarRenderer.standInOrder(key, bx, bz, lookX, lookZ, finest, Far.hole(), Far.outer()));
            standInOrder.addAll(bare);
            if (near[1] * 8 <= near[0]) standInOrder.addAll(bareLater);
        }
        return new Plan(order, standInOrder, bx, bz);
    }

    private boolean childrenReady(int level, int x, int z, int bx, int bz) {
        for (int i = 0; i < 4; i++) {
            int child = level - 1, cx = 2 * x + (i & 1), cz = 2 * z + (i >> 1);
            long key = Far.key(child, cx, cz);
            if (!real.contains(key) && !standIns.contains(key) && (!Far.refined(child, cx, cz, bx, bz) || !childrenReady(child, cx, cz, bx, bz))) return false;
        }
        return true;
    }

    private void apply(Plan next) {
        for (var entry : requested.long2IntEntrySet()) if (ticks - entry.getIntValue() > RETRY_TICKS) expired++;
        if (link != null) link.planned(requested, previewsAsked, key -> !wanted(key), key -> false, real::contains, ticks, RETRY_TICKS, unmeshed::remove);
        else requested.long2IntEntrySet().removeIf(entry -> FarRequests.letGo(!wanted(entry.getLongKey()), ticks - entry.getIntValue() > RETRY_TICKS, false));
        previewsAsked.long2IntEntrySet().removeIf(entry -> ticks - entry.getIntValue() > RETRY_TICKS);
        plan = next.plan;
        previewPlan = next.previews;
        planned = previewCursor = 0;
        replanned = true;
    }

    /** {@code FarRenderer#request} and {@code #refresh}. */
    private void request() {
        var onItsWay = FarRequests.onItsWay(real::contains, requested::containsKey, key -> false);
        if (replanned) {
            replanned = false;
            if (!requested.isEmpty()) {
                LongArrayList keys = new LongArrayList(), fresh = new LongArrayList();
                planned = FarRequests.again(plan, REFRESH, Math.min(4096, 2 * window.size()) - requested.size(), requested::containsKey, onItsWay, keys, fresh);
                for (int i = 0; i < fresh.size(); i++) requested.put(fresh.getLong(i), ticks);
                if (!keys.isEmpty()) {
                    server.request(viewer, new long[0]);
                    for (int from = 0; from < keys.size(); from += 512) server.request(viewer, keys.subList(from, Math.min(keys.size(), from + 512)).toLongArray());
                }
            }
        }
        int room = window.size() - requested.size();
        for (int packets = 0; packets < 4 && planned < plan.size() && room > 0; packets++) {
            LongArrayList keys = new LongArrayList();
            planned = FarRequests.next(plan, planned, Math.min(room, 512), onItsWay, keys);
            if (keys.isEmpty()) break;
            for (int i = 0; i < keys.size(); i++) requested.put(keys.getLong(i), ticks);
            server.request(viewer, keys.toLongArray());
            room -= keys.size();
        }
    }

    private void askPreviews() {
        int room = window.size() - previewsAsked.size();
        LongArrayList ask = new LongArrayList();
        for (int stop = Math.min(previewPlan.size(), previewCursor + Math.max(0, room)); previewCursor < stop; ) {
            long key = previewPlan.getLong(previewCursor++);
            if (real.contains(key) || standIns.contains(key) || previewsAsked.containsKey(key)) continue;
            ask.add(key);
            previewsAsked.put(key, ticks);
        }
        if (!ask.isEmpty()) server.requestPreviews(viewer, ask.toLongArray());
    }

    @Override public void close() throws Exception {
        if (pipe != null) {
            LocalPipe.detach(FakeViewer.DIMENSION, pipe);
            bypass(0);
        }
        pace.open();
        server.close();
        storage.close();
    }
}

package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.earth.TripEarth;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.netty.buffer.Unpooled;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a server spends on players coming back to a view they hold: {@code EARTH_FRAME_BENCH=1}, with {@code
 * -Dearthplatform.far.store=true} and 2 GB of heap for one player and 10 for ten. Real renderers and one real far server, the
 * Earth generator over made-up hills and forest with level 0 on, and all that crosses the wire encoded and counted, uncompressed.
 */
class FarRepeatBench {
    private static final int AWAY = 3_000_000, APART = 200_000;
    /** Off, the clients are as old ones: everything is sent again, twice. */
    private static final boolean CHECKS = !"false".equals(System.getProperty("earthplatform.test.farChecks"));

    @Test void onePlayer(@TempDir Path world) throws Exception { run(world, 1); }

    @Test void tenPlayers(@TempDir Path world) throws Exception { run(world, 10); }

    private int players, homeX, homeZ;
    private final Map<Long, Long> cpu = new HashMap<>();
    /** Packets and bytes to the server and to the clients, and columns sent. */
    private final long[] up = new long[2], down = new long[2];
    private long columns;
    private final List<FarTrip> trips = new ArrayList<>();
    private FarTrip.Host host;
    /** By player and level, a cube built on while away, and the ticks it took to show. */
    private int[][] shown;
    private long[][] built;
    private int back;

    private void run(Path world, int players) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue("1".equals(System.getenv("EARTH_FRAME_BENCH")));
        this.players = players;
        var earth = TripEarth.hills(true);
        var game = FarRendererFixture.game(FarRendererFixture.emptyGame());
        var thread = FarRendererFixture.renderThread(Thread.currentThread());
        int zoomFinest = FarZoom.finest;
        FarTrip.finestLevel = FarZoom.finest = Far.FINEST_LEVEL;
        try (earth; var server = new FarTrip.Host(world.resolve("trip"), earth.generator(), 96L << 20, true)) {
            host = server;
            CubeGenerator land = earth.generator();
            homeX = earth.homeX();
            homeZ = earth.homeZ();
            for (int i = 0; i < players; i++) {
                FarTrip trip = new FarTrip(host, true);
                trip.set("finest", Far.FINEST_LEVEL);
                trip.set("keep", new FarKeepBudget(FarKeepBudget.standard(4L << 30, 16L << 30, false)));
                trip.delay = 2;
                trip.checks = CHECKS;
                trip.up = payload -> count(up, payload);
                trip.down = payload -> {
                    count(down, payload);
                    if (payload instanceof CubePayloads.FarColumnData) columns++;
                };
                trips.add(trip);
            }
            for (int i = 0; i < players; i++) {
                trips.get(i).go(homeX + i * APART, homeZ);
                settle();
            }
            System.out.println("REPEAT all views made");
            var view = FarTrip.view(homeX, homeZ);
            System.out.printf("REPEAT players=%d view=%d level 0=%d%n", players, view.size(), view.longStream().filter(key -> Far.level(key) == 0).count());
            // All to one place: making ten views more would take as long as all the rest.
            for (int i = 0; i < players; i++) trips.get(i).go(homeX + AWAY, homeZ);
            settle();
            ticks(2400);
            built = new long[players][Far.EDIT_LEVELS + 1];
            for (int i = 0; i < players; i++) for (int level = 0; level <= Far.EDIT_LEVELS; level++) build(land, built[i][level] = built(i, level));
            ticks(40);
            shown = new int[players][Far.EDIT_LEVELS + 1];
            back = trips.get(0).ticks;
            for (int i = 0; i < players; i++) trips.get(i).go(homeX + i * APART, homeZ);
            phase("0-600", 600);
            phase("600-1150", 550);
            phase("1150-1800", 650);
            phase("1800-2400", 600);
            for (int level = 0; level <= Far.EDIT_LEVELS; level++) {
                int[] at = new int[players];
                for (int i = 0; i < players; i++) at[i] = shown[i][level];
                System.out.println("REPEAT what was built while away shows at level " + level + " after ticks " + java.util.Arrays.toString(at));
            }
        } finally {
            for (FarTrip trip : trips) trip.close();
            FarTrip.finestLevel = Far.MIN_LEVEL;
            FarZoom.finest = zoomFinest;
            FarRendererFixture.game(game);
            FarRendererFixture.renderThread(thread);
        }
    }

    private static void count(long[] into, CustomPacketPayload payload) {
        into[0]++;
        into[1] += bytes(payload);
    }

    /** As it is on the wire before compression, with its channel's name. */
    @SuppressWarnings("unchecked") private static int bytes(CustomPacketPayload payload) {
        try {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            Field codec = payload.getClass().getField("CODEC");
            ((net.minecraft.network.codec.StreamCodec<RegistryFriendlyByteBuf, CustomPacketPayload>) codec.get(null)).encode(buffer, payload);
            return 2 + payload.type().id().toString().length() + buffer.readableBytes();
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }

    private void settle() throws Exception {
        for (int still = 0, i = 0; still < 25; i++) {
            if (i == 12_000) throw new AssertionError("not settled");
            FarTrip.tickAll(trips);
            boolean all = true;
            for (FarTrip trip : trips) if (!trip.settled()) { all = false; break; }
            still = all ? still + 1 : 0;
        }
    }

    private void ticks(int count) throws Exception {
        for (int i = 0; i < count; i++) {
            FarTrip.tickAll(trips);
            if (shown != null) look();
        }
    }

    /** The column built on for a player at a level: some way out in the middle of the level's ring. */
    private long built(int player, int level) {
        long[] own = FarTrip.view(homeX + player * APART, homeZ).longStream().filter(key -> Far.level(key) == level).toArray();
        return own[own.length / 3];
    }

    private void build(CubeGenerator land, long key) throws Exception {
        int level = Far.level(key);
        int cubeX = Far.x(key) << level, cubeZ = Far.z(key) << level, cubeY = Math.floorDiv(land.surfaceY(cubeX * 16 + 8, cubeZ * 16 + 8), 16) + 1;
        var cube = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int i = 0; i < 4096; i++) cube.setBlockState(i & 15, i >> 8, i >> 4 & 15, Blocks.GOLD_BLOCK.defaultBlockState(), false);
        var tag = host.codec.writeGenerated(cubeX, cubeY, cubeZ, cube, List.of());
        tag.remove(CubeCodec.UNTOUCHED);
        host.storage.put(CubeKey.pack(cubeX, cubeY, cubeZ), tag);
        host.server.edited(cubeX, cubeZ);
    }

    private void look() {
        for (int i = 0; i < players; i++) for (int level = 0; level <= Far.EDIT_LEVELS; level++) {
            if (shown[i][level] > 0) continue;
            var column = trips.get(i).columns.get(built[i][level]);
            if (column != null && gold(column)) shown[i][level] = trips.get(i).ticks - back;
        }
    }

    private static boolean gold(FarRenderer.Column column) {
        for (int cell = 0; cell < 256; cell++) for (int row = 0; row < column.rows(); row++)
            if (column.state(cell & 15, row, cell >> 4).is(Blocks.GOLD_BLOCK)) return true;
        return false;
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private long made() throws Exception { return Long.parseLong(get(host.server, "madeRuns").toString()) + Long.parseLong(get(host.server, "madeDense").toString()); }

    private long disk() throws Exception { return Long.parseLong(get(get(host.server, "store"), "hits").toString()); }

    /** Processor time of the far server's threads so far. */
    private long workers() {
        var threads = ManagementFactory.getThreadMXBean();
        for (var info : threads.getThreadInfo(threads.getAllThreadIds())) {
            if (info == null || !info.getThreadName().startsWith("Earth far terrain")) continue;
            long now = threads.getThreadCpuTime(info.getThreadId());
            if (now > 0) cpu.put(info.getThreadId(), now);
        }
        return cpu.values().stream().mapToLong(Long::longValue).sum();
    }

    private void phase(String name, int count) throws Exception {
        long made = made(), disk = disk(), workers = workers(), own = FarTrip.serverNanos, sent = columns;
        long[] upBefore = up.clone(), downBefore = down.clone();
        for (FarTrip trip : trips) trip.asked.clear();
        for (int i = 0; i < count; i += 50) {
            ticks(50);
            workers();
        }
        long asked = 0, finest = 0;
        for (FarTrip trip : trips) {
            asked += trip.asked.size();
            finest += trip.asked.longStream().filter(key -> Far.level(key) == 0).count();
        }
        System.out.printf(Locale.ROOT, "REPEAT %s: asked=%d (level 0: %d) columns sent=%d, made=%d, from disk=%d; up %d packets %.1f KB, down %d packets %.1f KB; CPU workers %.0f ms, server thread %.0f ms%n",
                name, asked, finest, columns - sent, made() - made, disk() - disk, up[0] - upBefore[0], (up[1] - upBefore[1]) / 1e3,
                down[0] - downBefore[0], (down[1] - downBefore[1]) / 1e3, (workers() - workers) / 1e6, (FarTrip.serverNanos - own) / 1e6);
    }
}

package io.earthplatform.minecraft.cubic.far;

import com.mojang.authlib.GameProfile;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadPoolExecutor;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * A player with just enough of itself for {@link FarServer}: who, where, in which dimension, and a connection that
 * keeps what it is sent. No constructor of the game's classes runs, so no server is needed, and everything between the
 * far server and the packet leaving goes the way it does in the game.
 */
public final class FakeViewer extends ServerPlayer {
    public static final ResourceKey<Level> DIMENSION = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("chunks3", "far_test"));
    private static final ServerLevel LEVEL = emptyLevel();

    private UUID id;
    private Wire wire;
    private float yaw;

    private FakeViewer() { super(null, LEVEL, null, ClientInformation.createDefault()); }

    /** A player on another machine, if {@code remote}, or in this process. */
    public static FakeViewer at(int bx, int bz, boolean remote) {
        try {
            FakeViewer viewer = (FakeViewer) unsafe().allocateInstance(FakeViewer.class);
            viewer.id = UUID.randomUUID();
            viewer.wire = (Wire) unsafe().allocateInstance(Wire.class);
            viewer.wire.sent = new ArrayList<>();
            viewer.wire.knowsRefusals = viewer.wire.knowsDepths = true;
            viewer.wire.link = new Link(remote);
            viewer.connection = viewer.wire;
            viewer.move(bx, bz);
            return viewer;
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }

    /** The same player over a new connection. */
    FakeViewer rejoined() {
        FakeViewer again = at(blockPosition().getX(), blockPosition().getZ(), wire.link.remote);
        again.id = id;
        return again;
    }

    public void move(int bx, int bz) { set(Entity.class, "blockPosition", this, new BlockPos(bx, 80, bz)); }
    /** Turns it to look along {@code x} and {@code z}. */
    public void look(double x, double z) { yaw = (float) Math.toDegrees(Math.atan2(-x, z)); }
    @Override public float getYRot() { return yaw; }
    /** Whether its connection can take more; while it cannot, terrain waits. */
    public void writable(boolean writable) { wire.link.channel.writable = writable; }
    /** Whether its client knows the optional packets. */
    public void knowsRefusals(boolean knows) { wire.knowsRefusals = knows; }

    /** Whether its client knows columns that say how deep their water is. */
    public void knowsDepths(boolean knows) { wire.knowsDepths = knows; }
    /** How many columns it was sent as such. Otherwise they are as all others here. */
    public int deepColumns() { return wire.deepColumns; }

    /** What it was sent since last asked, in order. */
    public List<CustomPacketPayload> take() {
        List<CustomPacketPayload> out = wire.sent;
        wire.sent = new ArrayList<>();
        return out;
    }

    /** The same, left to be taken. */
    public List<CustomPacketPayload> sentSoFar() { return wire.sent; }

    @Override public UUID getUUID() { return id; }
    @Override public GameProfile getGameProfile() { return new GameProfile(id, "viewer"); }
    @Override public ServerLevel serverLevel() { return LEVEL; }

    /** The threads a far server makes columns and stand-ins on. */
    static List<ThreadPoolExecutor> pools(FarServer server) {
        return List.of((ThreadPoolExecutor) get(FarWorkers.class, "threads", get(FarServer.class, "workers", server)),
                (ThreadPoolExecutor) get(FarServer.class, "previewWorkers", server),
                (ThreadPoolExecutor) get(FarServer.class, "edgeWorkers", server));
    }

    /** Waits until a far server has made all it was asked for. */
    public static void settle(FarServer server) throws InterruptedException {
        for (long end = System.nanoTime() + 300_000_000_000L; !idle(server); Thread.sleep(1))
            if (System.nanoTime() > end) throw new AssertionError("still at work: " + pools(server) + ", threads seen " + threads());
    }

    /**
     * Whether a far server's threads have nothing left to do. The pools' own counts do not tell: a job just taken off the
     * queue is counted nowhere until its thread has marked itself busy. That thread is running, not waiting, so the threads
     * are looked at after the queues and before the counts, and no job may have ended meanwhile (it may have left another).
     */
    static boolean idle(FarServer server) {
        var pools = pools(server);
        long ended = 0;
        for (var pool : pools) ended += pool.getCompletedTaskCount();
        for (var pool : pools) if (!pool.getQueue().isEmpty()) return false;
        List<Thread> threads = threads();
        int expected = 0;
        for (var pool : pools) expected += pool.getPoolSize();
        if (threads.size() < expected) return false; // one just begun, or their names have changed
        for (Thread thread : threads) if (!waits(thread)) return false;
        for (var pool : pools) if (pool.getActiveCount() > 0) return false;
        for (var pool : pools) ended -= pool.getCompletedTaskCount();
        return ended == 0;
    }

    /** Whether a thread of a far server is doing anything but wait, for whatever it waits. */
    public static boolean working(FarServer server) {
        for (Thread thread : threads()) if (!waits(thread)) return true;
        return false;
    }

    private static boolean waits(Thread thread) {
        return switch (thread.getState()) {
            case WAITING, TIMED_WAITING, TERMINATED -> true;
            default -> false;
        };
    }

    /** The threads far servers make columns and stand-ins on, by name: a pool does not give out its own. */
    private static List<Thread> threads() {
        Thread[] all = new Thread[Thread.activeCount() + 64];
        List<Thread> out = new ArrayList<>();
        for (int i = 0, n = Thread.enumerate(all); i < n; i++)
            if (all[i].getName().startsWith("Earth far terrain") || all[i].getName().startsWith("Earth far stand-ins")) out.add(all[i]);
        return out;
    }

    private static final class Wire extends ServerGamePacketListenerImpl {
        private List<CustomPacketPayload> sent;
        private boolean knowsRefusals, knowsDepths;
        private int deepColumns;
        private Link link;

        private Wire() { super(null, null, null, CommonListenerCookie.createInitial(null, false)); }
        @Override public Connection getConnection() { return link; }
        @Override public boolean hasChannel(CustomPacketPayload.Type<?> type) { return type == CubePayloads.FarDeepColumn.TYPE ? knowsDepths : knowsRefusals; }
        @Override public void send(Packet<?> packet) {
            CustomPacketPayload payload = ((ClientboundCustomPayloadPacket) packet).payload();
            if (payload instanceof CubePayloads.FarDeepColumn deep) {
                deepColumns++;
                payload = deep.column();
            }
            sent.add(payload);
        }
        @Override public void send(Packet<?> packet, PacketSendListener listener) { send(packet); }
    }

    private static final class Link extends Connection {
        final Pipe channel = new Pipe();
        private final boolean remote;
        Link(boolean remote) {
            super(PacketFlow.SERVERBOUND);
            this.remote = remote;
        }
        @Override public boolean isMemoryConnection() { return !remote; }
        @Override public Channel channel() { return channel; }
    }

    private static final class Pipe extends EmbeddedChannel {
        private boolean writable = true;
        @Override public boolean isWritable() { return writable; }
    }

    private static ServerLevel emptyLevel() {
        try {
            ServerLevel level = (ServerLevel) unsafe().allocateInstance(ServerLevel.class);
            set(Level.class, "dimension", level, DIMENSION);
            return level;
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }

    static Object get(Class<?> owner, String name, Object target) {
        try {
            var field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }

    private static void set(Class<?> owner, String name, Object target, Object value) {
        try {
            var unsafe = unsafe();
            unsafe.putObject(target, unsafe.objectFieldOffset(owner.getDeclaredField(name)), value);
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }

    private static sun.misc.Unsafe unsafe() {
        try {
            var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (sun.misc.Unsafe) field.get(null);
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }
}

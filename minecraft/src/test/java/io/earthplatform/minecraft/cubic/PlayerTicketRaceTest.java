package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.mixin.DistanceManagerAccess;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.SortedArraySet;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

/**
 * A player who leaves a chunk and comes back before the worker pool has run the player ticket throttler (a respawn
 * and a teleport back, on a server whose workers are busy making cubes) must still have the chunk's player ticket
 * afterwards. Vanilla judged the return by the throttler's own copy of the chunk's level, which the workers update
 * later: still "has a ticket" from before the player left, so the return asked for no ticket, and the workers then
 * removed the one the player had left behind. The chunk stayed unloaded until the player next changed chunk.
 * {@link io.earthplatform.minecraft.cubic.mixin.CubicPlayerTicketMixin} judges the return against the level last acted on.
 */
class PlayerTicketRaceTest {
    /** Runs tasks at once, or holds them until {@link #drain}: a worker pool that is busy, then catches up. */
    private static final class Held implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean hold;
        @Override public void execute(Runnable task) { if (hold) tasks.add(task); else task.run(); }
        void drain() { for (Runnable task; (task = tasks.poll()) != null; ) task.run(); }
    }

    private static final class Manager extends DistanceManager {
        Manager(Executor workers, Executor main) { super(workers, main); }
        @Override protected boolean isChunkToRemove(long chunkPos) { return false; }
        @Override protected ChunkHolder getChunk(long chunkPos) { return null; }
        @Override protected ChunkHolder updateChunkScheduling(long chunkPos, int newLevel, ChunkHolder holder, int oldLevel) { return null; }
    }

    private final Held workers = new Held(), main = new Held();
    private final Manager manager = new Manager(workers, main);
    private final SectionPos at = SectionPos.of(3, 4, -7);
    private Object tracker;
    private Method trackerUpdates;

    /** What a server tick does with players' tickets: the tracker's updates, then whatever the workers and the server thread were given. */
    private void tick(boolean workersBusy) throws Exception {
        if (tracker == null) {
            Field field = DistanceManager.class.getDeclaredField("playerTicketManager");
            field.setAccessible(true);
            tracker = field.get(manager);
            trackerUpdates = tracker.getClass().getDeclaredMethod("runAllUpdates");
            trackerUpdates.setAccessible(true);
        }
        trackerUpdates.invoke(tracker);
        if (workersBusy) return;
        // The workers' tasks hand work to the server thread, whose tasks may hand more to the workers.
        for (int i = 0; i < 8; i++) { workers.drain(); main.drain(); }
    }

    private boolean hasPlayerTicket() {
        SortedArraySet<Ticket<?>> tickets = ((DistanceManagerAccess) (Object) manager).earthplatform$tickets().get(ChunkPos.asLong(at.x(), at.z()));
        return tickets != null && tickets.stream().anyMatch(ticket -> ticket.getType() == TicketType.PLAYER);
    }

    @Test void aPlayerWhoComesBackBeforeTheWorkersCatchUpKeepsTheTicket() throws Exception {
        Method viewDistance = DistanceManager.class.getDeclaredMethod("updatePlayerTickets", int.class);
        viewDistance.setAccessible(true);
        viewDistance.invoke(manager, 0); // only the player's own chunk, to keep it to one ticket
        workers.hold = main.hold = true;

        manager.addPlayer(at, null);
        tick(false);
        assertTrue(hasPlayerTicket(), "the player's chunk has its ticket");

        manager.removePlayer(at, null); // dies, and respawns elsewhere
        tick(true);
        manager.addPlayer(at, null); // teleported back while the workers are still busy
        tick(true);
        tick(false);
        assertTrue(hasPlayerTicket(), "the chunk the player came back to keeps its ticket");

        // And the usual case still lets go: leaving for good removes it.
        manager.removePlayer(at, null);
        tick(false);
        assertTrue(!hasPlayerTicket(), "a chunk the player left has no ticket");
    }
}

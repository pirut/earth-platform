package io.earthplatform.minecraft.cubic.earth;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;

/**
 * Keeps the rooms of a world's homes within a limit in bytes, apart from the cache of the buildings themselves, which is limited by
 * count. A building only has a weak reference to its rooms, so dropping them here frees them once no cube is using them.
 * A dropped home is planned again when needed, and comes out the same.
 */
final class RoomPlans {
    static final long LIMIT = 64L << 20;
    /** How much of the limit can go to homes the server thread waits for, more than any cube has. */
    static final long MOST_AWAITED = 16L << 20;
    /** How many homes wait between their front door and their rooms. Each takes some 20 KB for that long. */
    private static final int MOST_BEGUN = 128;
    /** How long rooms stay for the server thread to come back. */
    private static final long AWAITED = TimeUnit.SECONDS.toNanos(60);

    private final long limit, mostAwaited;
    /** The one used longest ago comes first. */
    private final LinkedHashSet<CityRooms> free = new LinkedHashSet<>();
    /** What the server thread has to come back for, and until when, the first to run out first. Never dropped to make room. */
    private final LinkedHashMap<CityRooms, Long> awaited = new LinkedHashMap<>();
    private final Map<CityBuilding, CityHome.Start> begun = new LinkedHashMap<>();
    private long bytes, awaitedBytes;

    RoomPlans(long limit) { this(limit, MOST_AWAITED); }

    RoomPlans(long limit, long mostAwaited) {
        this.limit = limit;
        this.mostAwaited = mostAwaited;
    }

    /** Keeps rooms a cube is using, past the ones no cube has used lately. */
    synchronized void use(CityRooms rooms) {
        expire();
        add(rooms);
        if (awaited.containsKey(rooms)) return;
        free.remove(rooms);
        free.add(rooms);
        trim(rooms);
    }

    /**
     * Keeps rooms for the server thread, which never waits but comes back later. They stay for a while however short memory is.
     * Otherwise a cube with several homes could go on asking for one while another is dropped. Past their share the oldest are
     * kept like any others, but never the last one asked for, or nothing would ever come of it.
     */
    synchronized void await(CityRooms rooms) {
        expire();
        add(rooms);
        free.remove(rooms);
        if (awaited.remove(rooms) == null) awaitedBytes += rooms.counted;
        awaited.put(rooms, System.nanoTime() + AWAITED);
        while (awaitedBytes > mostAwaited && awaited.size() > 1) letGo(awaited.firstEntry().getKey());
        trim(rooms);
    }

    /** The cube that had to wait for these is made. They are kept like any others from now on. */
    synchronized void release(List<CityRooms> made) {
        for (CityRooms rooms : made) if (awaited.containsKey(rooms)) letGo(rooms);
        trim(null);
    }

    private void expire() {
        while (!awaited.isEmpty() && awaited.firstEntry().getValue() - System.nanoTime() <= 0) letGo(awaited.firstEntry().getKey());
    }

    private void letGo(CityRooms rooms) {
        awaited.remove(rooms);
        awaitedBytes -= rooms.counted;
        free.add(rooms);
    }

    /** Counts rooms at what they take now. Those of a large building grow as its storeys are planned. */
    private void add(CityRooms rooms) {
        long now = rooms.bytes(), more = now - rooms.counted;
        rooms.kept = true;
        rooms.counted = now;
        bytes += more;
        if (awaited.containsKey(rooms)) awaitedBytes += more;
    }

    /** Drops the oldest until the rest is within the limit, but not the rooms in use. */
    private void trim(@Nullable CityRooms inUse) {
        while (bytes > limit && !free.isEmpty() && free.getFirst() != inUse) drop(free.removeFirst());
    }

    private void drop(CityRooms rooms) {
        rooms.kept = false;
        bytes -= rooms.counted;
        rooms.counted = 0;
    }

    /** Lets go of everything memory can be short of, but the few rooms the server thread still has to come back for. */
    synchronized void shed() {
        begun.clear();
        expire();
        free.forEach(this::drop);
        free.clear();
    }

    synchronized long bytes() { return bytes; }
    synchronized long awaitedBytes() { return awaitedBytes; }
    synchronized int size() { return free.size() + awaited.size(); }

    synchronized void begun(CityBuilding home, CityHome.Start start) {
        if (begun.size() >= MOST_BEGUN) begun.remove(begun.keySet().iterator().next());
        begun.put(home, start);
    }

    @Nullable synchronized CityHome.Start take(CityBuilding home) { return begun.remove(home); }
}

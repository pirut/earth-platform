package io.earthplatform.minecraft.cubic.earth;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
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
    /** How many homes wait between their front door and their rooms. Each takes some 20 KB for that long. */
    private static final int MOST_BEGUN = 128;
    /** How long rooms stay for the server thread to come back. */
    private static final long AWAITED = TimeUnit.SECONDS.toNanos(60);

    private final long limit;
    private final ArrayDeque<CityRooms> kept = new ArrayDeque<>();
    private final Map<CityBuilding, CityHome.Start> begun = new LinkedHashMap<>();
    private long bytes;

    RoomPlans(long limit) { this.limit = limit; }

    /** Keeps rooms a cube is using, past the ones no cube has used lately. */
    synchronized void use(CityRooms rooms) {
        rooms.used = true;
        if (rooms.kept) return;
        rooms.kept = true;
        kept.add(rooms);
        bytes += rooms.bytes();
        // Twice round at most: the first time lets go of the ones not used since the last time. The newest always stays.
        for (int turns = 2 * kept.size(); bytes > limit && turns > 0; turns--) {
            CityRooms oldest = kept.poll();
            if (oldest == rooms || oldest.used || awaited(oldest)) {
                oldest.used = false;
                kept.add(oldest);
            } else drop(oldest);
        }
    }

    /**
     * Keeps rooms for the server thread, which never waits but comes back later. They stay for a while however short memory is.
     * Otherwise a cube with several homes could go on asking for one while another is dropped.
     */
    synchronized void await(CityRooms rooms) {
        rooms.awaitedUntil = System.nanoTime() + AWAITED | 1;
        use(rooms);
    }

    private static boolean awaited(CityRooms rooms) { return rooms.awaitedUntil != 0 && rooms.awaitedUntil - System.nanoTime() > 0; }

    /** Lets go of everything memory can be short of, but rooms the server thread still has to come back for. */
    synchronized void shed() {
        begun.clear();
        for (int left = kept.size(); left > 0; left--) {
            CityRooms next = kept.poll();
            if (awaited(next)) kept.add(next);
            else drop(next);
        }
    }

    private void drop(CityRooms rooms) {
        rooms.kept = false;
        bytes -= rooms.bytes();
    }

    synchronized long bytes() { return bytes; }
    synchronized int size() { return kept.size(); }

    synchronized void begun(CityBuilding home, CityHome.Start start) {
        if (begun.size() >= MOST_BEGUN) begun.remove(begun.keySet().iterator().next());
        begun.put(home, start);
    }

    @Nullable synchronized CityHome.Start take(CityBuilding home) { return begun.remove(home); }
}

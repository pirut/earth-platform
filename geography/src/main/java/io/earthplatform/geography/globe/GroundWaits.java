package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.HostBackoff.Trouble;
import io.earthplatform.geography.globe.HostBackoff.Why;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * The files that ground of the running world waits for now, by the host that has not sent them. A cube, a far column or
 * an arrival that could not be made for want of a file waits for it until that file came, the ground was made after all,
 * or nobody wants that ground any more. A host lacks while anything waits for a file of its own; nothing else it sends
 * or answers ends that. A source that is done without when it fails never gets here.
 *
 * <p>Each world has its own: what still fails for a world that was left counts for that one, which nobody reads any more.
 */
public final class GroundWaits {
    private static final long NEVER = Long.MIN_VALUE;
    /** Most cubes, columns and arrivals noted; beyond it what waits already says enough. */
    private static final int MOST = 8192;

    private static volatile GroundWaits current = new GroundWaits();

    private GroundWaits() { this(HostBackoff::clock); }

    private GroundWaits(LongSupplier clock) {
        this.clock = clock;
        this.begun = clock.getAsLong();
    }

    /** The running world's. */
    public static GroundWaits current() { return current; }

    /** For a world that is about to load, or once one has closed. */
    public static GroundWaits begin() { return current = new GroundWaits(); }

    /** Package-private for tests: a world by another clock. */
    static GroundWaits begin(LongSupplier clock) { return current = new GroundWaits(clock); }

    /** A host that ground waits on: whose data it has, why it does not come, and since when (see {@link HostBackoff#clock}). */
    public record Lacking(String what, String host, Why why, int status, long since) {
        public long seconds(long clock) { return Math.max(0, clock - since) / 1_000_000_000L; }
    }

    /** One file, or part of one, and who waits for it. */
    private static final class Need {
        Trouble trouble;
        long at;
        final Set<Object> waiters = new HashSet<>();
        Need(Trouble trouble) { this.trouble = trouble; }
    }

    private static final class Host {
        /** By the file's path. */
        final Map<String, List<Need>> files = new HashMap<>();
        int needs;
        /** When it began to lack, or last did; when it last ceased to, and whether that was because the file came. */
        long since, ended = NEVER;
        boolean came;
    }

    private record Waiter(BooleanSupplier still, Set<Need> needs) {}

    private final LongSupplier clock;
    private final long begun;
    private final Map<String, Host> hosts = new HashMap<>();
    private final Map<Object, Waiter> waiters = new HashMap<>();
    /** Whether anything waits: read without the lock by the many that wait for nothing. */
    private volatile boolean any;

    /**
     * Ground could not be made for this reason, and is tried again. Any thread.
     *
     * @param waiter which ground: equal for every try of the same
     * @param still  whether that ground is still wanted and tried for; asked by {@link #prune} alone
     */
    public synchronized void needed(Object waiter, Throwable failure, BooleanSupplier still) {
        long now = clock.getAsLong();
        Trouble trouble = null;
        int depth = 0;
        for (Throwable cause = failure; cause != null && depth++ < 16; cause = cause.getCause())
            if (cause instanceof MissingTerrainException missing) { trouble = missing.trouble(); break; }
        Waiter known = waiters.get(waiter);
        if (trouble == null || known == null && waiters.size() >= MOST) return;
        Host host = hosts.computeIfAbsent(HostBackoff.hostKey(trouble.uri()), h -> new Host());
        List<Need> file = host.files.computeIfAbsent(HostBackoff.pathKey(trouble.uri()), p -> new ArrayList<>());
        Need need = null;
        for (Need one : file) if (one.trouble.offset() == trouble.offset() && one.trouble.length() == trouble.length()) need = one;
        if (need == null) {
            file.add(need = new Need(trouble));
            // The try that failed began earlier, but no earlier than this world, or than what the host sent last.
            if (host.needs++ == 0) host.since = Math.min(now, Math.max(trouble.since(), Math.max(begun, host.ended)));
        }
        need.trouble = trouble;
        need.at = now;
        need.waiters.add(waiter);
        Set<Need> needs = known == null ? new HashSet<>() : known.needs;
        needs.add(need);
        waiters.put(waiter, new Waiter(still, needs));
        any = true;
    }

    /** The ground was made: every file it waited for has come. Any thread. */
    public void made(Object waiter) { if (any) end(waiter, true); }

    /** Nobody wants that ground any more. Any thread. */
    public void dropped(Object waiter) { if (any) end(waiter, false); }

    private synchronized void end(Object waiter, boolean came) {
        Waiter gone = waiters.remove(waiter);
        if (gone == null) return;
        for (Need need : gone.needs) {
            need.waiters.remove(waiter);
            if (came || need.waiters.isEmpty()) end(need, came);
        }
        any = !waiters.isEmpty();
    }

    /** Called holding the lock, after the need's own waiter was dealt with. */
    private void end(Need need, boolean came) {
        Host host = hosts.get(HostBackoff.hostKey(need.trouble.uri()));
        String path = HostBackoff.pathKey(need.trouble.uri());
        List<Need> file = host.files.get(path);
        if (file == null || !file.remove(need)) return;
        if (file.isEmpty()) host.files.remove(path);
        for (Object waiter : need.waiters) {
            Waiter other = waiters.get(waiter);
            if (other == null) continue;
            other.needs.remove(need);
            if (other.needs.isEmpty()) waiters.remove(waiter);
        }
        if (--host.needs > 0) return;
        host.ended = clock.getAsLong();
        host.came = came;
    }

    /** A reader has accepted these bytes of a file: whoever waits for any of them waits for them no more. */
    static void delivered(URI uri, long offset, long length) { current.came(uri, offset, length); }

    private void came(URI uri, long offset, long length) {
        if (!any) return;
        synchronized (this) {
            Host host = hosts.get(HostBackoff.hostKey(uri));
            List<Need> file = host == null ? null : host.files.get(HostBackoff.pathKey(uri));
            if (file == null) return;
            for (Need need : List.copyOf(file)) {
                Trouble wanted = need.trouble;
                // Written so that a whole file's length does not overflow.
                if (wanted.offset() - offset < length && offset - wanted.offset() < wanted.length()) end(need, true);
            }
            any = !waiters.isEmpty();
        }
    }

    /** Lets go of ground nobody wants or tries for any more. On the thread that may ask {@code still}: the server's. */
    public void prune() {
        if (!any) return;
        Map<Object, Waiter> all;
        synchronized (this) { all = new HashMap<>(waiters); }
        all.forEach((waiter, one) -> {
            if (one.still.getAsBoolean()) return;
            synchronized (this) {
                // Unless it failed again meanwhile.
                if (waiters.get(waiter) == one) end(waiter, false);
            }
        });
    }

    /** The hosts ground waits on now, longest first, each with the reason it last gave. */
    public List<Lacking> lacking() {
        if (!any) return List.of();
        List<Lacking> found = new ArrayList<>();
        synchronized (this) {
            hosts.forEach((name, host) -> {
                Need last = null;
                for (List<Need> file : host.files.values()) for (Need need : file) if (last == null || need.at > last.at) last = need;
                if (last != null) found.add(new Lacking(last.trouble.what(), name, last.trouble.why(), last.trouble.status(), host.since));
            });
        }
        found.sort(Comparator.comparingLong(Lacking::since).thenComparing(Lacking::host));
        return found;
    }

    /** When the last file waited for from the host came, or {@link Long#MIN_VALUE} while one is still missing or if it was given up; an empty name for any host. */
    public synchronized long back(String host) {
        if (!host.isEmpty()) return back(hosts.get(host));
        long last = NEVER;
        for (Host one : hosts.values()) last = Math.max(last, back(one));
        return last;
    }

    private static long back(Host host) { return host == null || host.needs > 0 || !host.came ? NEVER : host.ended; }
}

package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared pauses and outage checks per data host. When a server replies 429 or 503 it wants fewer
 * requests, so every transfer to that host waits out the pause together; when a host stops
 * answering altogether (or fails across multiple distinct canonical paths with 5xx), every transfer
 * to it fails at once instead of tying up worker threads in timeouts, while a background check
 * watches for it to come back.
 */
public final class HostBackoff {
    /** How many slow-down replies (429 / 503) one transfer will wait out before giving up. */
    static final int ATTEMPTS = 5;
    /** Longest single pause honoured from a Retry-After header or doubling backoff. */
    static final long MAX_PAUSE_MS = 30_000;

    private static final Map<String, AtomicLong> UNTIL = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> LOGGED = new ConcurrentHashMap<>();

    /**
     * How many tries in a row must fail before a host counts as down, and how long that streak must
     * go on for: many transfers broken off together by one blip are retried at once and come back.
     * Timeouts count at once, as each has already waited, and one connection timeout is enough.
     * HTTP 5xx replies are tracked separately from transport errors and require
     * {@link #DOWN_AFTER_PATHS} distinct canonical failing paths so one broken tile URL cannot
     * blackhole every healthy tile on the same host or prime an unrelated connection reset.
     */
    static final int DOWN_AFTER = 3;
    static final int DOWN_AFTER_PATHS = 3;
    static final long DOWN_STREAK_MS = 1_000;
    /** How long a host stays down before it is checked again, doubling up to the longest. */
    static final long FIRST_DOWN_MS = 5_000, LONGEST_DOWN_MS = 60_000;
    private static final int MAX_TRACKED_PATHS = 64;
    private static final int MAX_PROBE_CANDIDATES = 16;
    private static final int MAX_PROBE_DRAIN_BYTES = 65_536;

    private record ProbeCandidate(String path, URI uri) {}

    private static final class Health {
        final AtomicLong failedTransport = new AtomicLong(), streakTransportStart = new AtomicLong();
        final AtomicLong failed5xx = new AtomicLong(), streak5xxStart = new AtomicLong();
        final Set<String> failingPaths = ConcurrentHashMap.newKeySet();
        final Set<String> recentBadPaths = ConcurrentHashMap.newKeySet();
        final CopyOnWriteArrayList<ProbeCandidate> probeCandidates = new CopyOnWriteArrayList<>();
        final Set<String> probeCandidatePaths = ConcurrentHashMap.newKeySet();
        final Set<String> triedProbePaths = ConcurrentHashMap.newKeySet();
        volatile ProbeCandidate lastHealthy;
        volatile long downUntil, downFor, downSince;
        /** When anything of a reply of the host's last came, and when one last came whole; {@link #NEVER} before the first. */
        final AtomicLong heard = new AtomicLong(NEVER), answered = new AtomicLong(NEVER);
        /** When a connection first timed out since the host was last heard; guarded by synchronized (this). */
        long doubted = NEVER;
        boolean checking; // guarded by synchronized (this)
        /** Pauses asked for in a row with no other reply between, and when the last was; guarded by synchronized (this). */
        int pauses;
        long pausedAt = NEVER;
        /** When the pauses in a row began, and when the first try did that no answer has followed; guarded by synchronized (this). */
        long slowSince = NEVER, silentSince = NEVER;
        /** What ground waits on from this host, or null; when it was last found missing, and when another file came since; guarded by synchronized (this). */
        Trouble needed;
        long neededAt = NEVER, elsewhere = NEVER;
        /** When a file last came from the host; {@link #NEVER} before the first. */
        volatile long delivered = NEVER;
        volatile String what;
    }

    private static final long NEVER = Long.MIN_VALUE, EPOCH = System.nanoTime();
    /** When anything of a reply of any host last came: whether the line itself still carries anything. */
    private static final AtomicLong LINE_HEARD = new AtomicLong(NEVER);

    private static final Map<String, Health> HEALTH = new ConcurrentHashMap<>();
    static final Duration DEFAULT_CHECK_TIMEOUT = Duration.ofSeconds(20);
    private static volatile Duration checkTimeout = DEFAULT_CHECK_TIMEOUT;
    private static volatile java.net.http.HttpClient checker;
    private static final ScheduledExecutorService PROBE_TIMEOUTS = createProbeTimeoutScheduler();

    private static ScheduledExecutorService createProbeTimeoutScheduler() {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1, NamedThreads.daemon("earth-host-check-timeout"));
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    private HostBackoff() {}

    /** Package-private for tests: overrides recovery probe timeout (pass {@code null} to restore default). */
    static void setCheckTimeoutForTest(Duration timeout) {
        checkTimeout = timeout == null ? DEFAULT_CHECK_TIMEOUT : timeout;
        checker = null;
    }

    static String hostKey(URI uri) {
        String authority = uri.getAuthority();
        return authority != null ? authority : String.valueOf(uri.getHost());
    }

    /** Canonical path key (query strings stripped and {@code .}/{@code ..} segments resolved). */
    static String pathKey(URI uri) {
        String path = uri.normalize().getPath();
        return path != null ? path : "";
    }

    private static boolean isHttp5xx(Object why) {
        return why instanceof String s && s.startsWith("HTTP 5");
    }

    private static void rememberProbeCandidate(Health health, String path, URI uri) {
        if (health.probeCandidatePaths.contains(path)) return;
        synchronized (health.probeCandidates) {
            if (health.probeCandidatePaths.contains(path)) return;
            if (health.probeCandidates.size() >= MAX_PROBE_CANDIDATES) {
                ProbeCandidate evicted = health.probeCandidates.remove(0);
                health.probeCandidatePaths.remove(evicted.path());
            }
            health.probeCandidates.add(new ProbeCandidate(path, uri));
            health.probeCandidatePaths.add(path);
        }
    }

    /**
     * Fails at once while the uri's host is down. When it is due another check, that is started off to
     * the side: no caller ever waits on a host that is down, the server thread included.
     */
    static void reachable(URI uri, String what) {
        Health health = HEALTH.get(hostKey(uri));
        if (health == null || health.downFor == 0) return;
        String path = pathKey(uri);
        rememberProbeCandidate(health, path, uri);
        URI probeUri = null;
        long outageSince = 0L, silentSince;
        synchronized (health) {
            if (health.downFor == 0) return;
            silentSince = health.silentSince;
            if (System.currentTimeMillis() >= health.downUntil && !health.checking) {
                health.checking = true;
                outageSince = health.downSince;
                probeUri = chooseProbeUri(uri, path, health);
            }
        }
        if (probeUri != null) {
            check(probeUri, health, outageSince);
        }
        throw missing(uri, what, NO_ANSWER, silentSince, what + " server " + uri.getHost() + " can't be reached; trying it again shortly");
    }

    /**
     * Selects a recovery probe URI in stable canonical-path order: prefers the remembered healthy URI
     * first, then advances through untried canonical-path candidates in stable insertion order (adding
     * the current request only at the end if not already covered) so alternating requests can never pin
     * probing on one broken tile and skip a healthy candidate.
     */
    private static URI chooseProbeUri(URI requested, String reqPath, Health health) {
        List<ProbeCandidate> candidates = new ArrayList<>(health.probeCandidates.size() + 2);
        Set<String> seen = new HashSet<>();
        ProbeCandidate healthy = health.lastHealthy;
        if (healthy != null && seen.add(healthy.path())) {
            candidates.add(healthy);
        }
        for (ProbeCandidate candidate : health.probeCandidates) {
            if (!health.recentBadPaths.contains(candidate.path()) && seen.add(candidate.path())) {
                candidates.add(candidate);
            }
        }
        for (ProbeCandidate candidate : health.probeCandidates) {
            if (seen.add(candidate.path())) {
                candidates.add(candidate);
            }
        }
        if (seen.add(reqPath)) {
            candidates.add(new ProbeCandidate(reqPath, requested));
        }
        for (ProbeCandidate candidate : candidates) {
            if (health.triedProbePaths.add(candidate.path())) {
                return candidate.uri();
            }
        }
        // Full rotation completed: start a fresh round from index 0.
        health.triedProbePaths.clear();
        ProbeCandidate first = candidates.get(0);
        health.triedProbePaths.add(first.path());
        return first.uri();
    }

    /** Asks the host for the first byte of a healthy (or rotated) file with a hard body deadline; any non-5xx answer means it is back. */
    private static void check(URI uri, Health health, long outageSince) {
        try {
            Thread.ofVirtual().name("earth-host-check").start(() -> {
                boolean recovered = false;
                try {
                    Duration timeout = checkTimeout;
                    java.net.http.HttpClient http = checker;
                    if (http == null) checker = http = java.net.http.HttpClient.newBuilder().connectTimeout(timeout)
                            .followRedirects(java.net.http.HttpClient.Redirect.NEVER).build();
                    java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(uri).timeout(timeout)
                            .header("User-Agent", "earth-platform/check").header("Range", "bytes=0-0").GET().build();
                    HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                    InputStream rawStream = response.body();
                    AtomicBoolean bodyTimedOut = new AtomicBoolean();
                    ScheduledFuture<?> bodyDeadline = PROBE_TIMEOUTS.schedule(() -> {
                        bodyTimedOut.set(true);
                        try { rawStream.close(); }
                        catch (IOException | RuntimeException ignored) { /* already closed */ }
                    }, Math.max(1L, timeout.toNanos()), TimeUnit.NANOSECONDS);
                    try (InputStream bodyStream = rawStream) {
                        int status = response.statusCode();
                        byte[] scratch = new byte[4096];
                        int remaining = MAX_PROBE_DRAIN_BYTES;
                        while (remaining > 0) {
                            int read = bodyStream.read(scratch, 0, Math.min(scratch.length, remaining));
                            if (read < 0) break;
                            remaining -= read;
                        }
                        if (bodyTimedOut.get()) {
                            throw new HttpTimeoutException("Recovery probe body timed out after " + timeout.toMillis() + " ms for " + uri);
                        }
                        if (status < 500 || slowDown(status)) {
                            began(uri, status);
                            answered(uri);
                            if (status == 200 || status == 206) delivered(uri);
                            recovered = true;
                        }
                    } finally {
                        bodyDeadline.cancel(false);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (IOException | RuntimeException failure) {
                    // Still down.
                } finally {
                    synchronized (health) {
                        if (!recovered && health.downFor != 0 && health.downSince == outageSince) {
                            health.downFor = Math.min(LONGEST_DOWN_MS, health.downFor * 2);
                            health.downUntil = System.currentTimeMillis() + health.downFor;
                        }
                        health.checking = false;
                    }
                }
            });
        } catch (Throwable failedToStart) {
            synchronized (health) {
                health.checking = false;
            }
            throw failedToStart;
        }
    }

    /** The time {@link #failed(URI, String, Object, long)} takes a try to have begun at. */
    public static long clock() { return System.nanoTime() - EPOCH; }

    /**
     * A reply's headers are in. One that neither asks us to slow down nor is a failure of the host ends its pauses in a
     * row at once: a long body may take many pauses of others to come whole.
     */
    static void began(URI uri, int status) {
        heard(uri);
        if (status >= 500 || slowDown(status)) return;
        Health health = HEALTH.computeIfAbsent(hostKey(uri), h -> new Health());
        synchronized (health) { health.pauses = 0; }
    }

    /** A reply's headers are in, or more of its body, whatever they say and whether or not the rest will follow. */
    static void heard(URI uri) { heard(uri, clock()); }

    /** Several threads tell of what they heard, some late: the times only ever move forward. */
    static void heard(URI uri, long now) {
        HEALTH.computeIfAbsent(hostKey(uri), h -> new Health()).heard.accumulateAndGet(now, Math::max);
        LINE_HEARD.accumulateAndGet(now, Math::max);
    }

    /** The host answered (any non-5xx HTTP status): it is up. */
    static void answered(URI uri) {
        Health health = HEALTH.computeIfAbsent(hostKey(uri), h -> new Health());
        String path = pathKey(uri);
        health.lastHealthy = new ProbeCandidate(path, uri);
        rememberProbeCandidate(health, path, uri);
        health.recentBadPaths.remove(path);
        long now = clock();
        health.answered.accumulateAndGet(now, Math::max);
        // The end of a body says as much as its beginning did.
        heard(uri, now);
        health.failedTransport.set(0);
        health.streakTransportStart.set(0);
        health.failed5xx.set(0);
        health.streak5xxStart.set(0);
        health.failingPaths.clear();
        health.triedProbePaths.clear();
        long downSeconds = -1L;
        String what = null;
        synchronized (health) {
            health.silentSince = NEVER;
            if (health.downFor != 0) {
                downSeconds = (System.currentTimeMillis() - health.downSince) / 1000;
                what = health.what;
                health.downFor = 0;
                health.downUntil = 0L;
            }
        }
        if (downSeconds >= 0L) {
            System.getLogger("earthplatform").log(System.Logger.Level.INFO, "{0} host {1} is reachable again after {2} s; downloads resume",
                    what, uri.getHost(), downSeconds);
        }
    }

    /**
     * A try begun at {@code begun} (see {@link #clock}) failed without an answer. A connection that did not open while
     * the host was heard, at any time during the try, says that the line is full, not that the host is down: a landing on
     * a slow line opens some hundred connections at once, a few of which may not get through in time, and taking the host
     * for down then failed all the others with it. Such a try is only tried again. So is a first connection that timed
     * out while only other hosts were heard, as when a landing asks this one for little: down is a second, begun after
     * it. With nothing heard from any host all through the try, the line itself may be gone, and it counts at once. A
     * reply that failed after its connection opened counts, unless a whole one came from the host during the try and the
     * line was still heard in the later half of it: a host that begins replies and never ends one is not answering.
     */
    static void failed(URI uri, String what, IOException why, long begun) {
        long now = clock();
        Health health = HEALTH.computeIfAbsent(hostKey(uri), h -> new Health());
        if (why instanceof java.net.http.HttpConnectTimeoutException) {
            if (health.heard.get() > begun) return;
            if (LINE_HEARD.get() > begun) {
                synchronized (health) {
                    if (health.doubted <= health.heard.get()) health.doubted = now;
                    if (begun < health.doubted) return;
                }
            }
        } else if (health.answered.get() > begun && LINE_HEARD.get() > begun + (now - begun) / 2) return;
        synchronized (health) { if (health.silentSince == NEVER) health.silentSince = begun; }
        failed(uri, what, why);
    }

    /** A try failed without an answer (refused, timed out, broken off) or with a server error. */
    static void failed(URI uri, String what, Object why) {
        String host = String.valueOf(uri.getHost());
        Health health = HEALTH.computeIfAbsent(hostKey(uri), h -> new Health());
        health.what = what;
        String path = pathKey(uri);
        rememberProbeCandidate(health, path, uri);
        long now = System.currentTimeMillis();
        // Already down: transfers started before it went down still report in, and change nothing.
        if (health.downFor != 0) return;
        if (isHttp5xx(why)) {
            if (health.recentBadPaths.size() >= MAX_TRACKED_PATHS) health.recentBadPaths.clear();
            health.recentBadPaths.add(path);
            if (health.failingPaths.size() < MAX_TRACKED_PATHS) health.failingPaths.add(path);
            long streak = health.streak5xxStart.updateAndGet(start -> start == 0 ? now : start);
            long count = health.failed5xx.incrementAndGet();
            if (health.failingPaths.size() < DOWN_AFTER_PATHS) return;
            if (count < DOWN_AFTER) return;
            if (now - streak < DOWN_STREAK_MS) return;
        } else {
            // Many transfers can fail together: the streak starts with whichever of them reports first.
            long streak = health.streakTransportStart.updateAndGet(start -> start == 0 ? now : start);
            // A connection that could not even be made in the whole timeout is down already: no need for more tries.
            boolean connectTimeout = why instanceof java.net.http.HttpConnectTimeoutException;
            long count = health.failedTransport.incrementAndGet();
            if (count < DOWN_AFTER && !connectTimeout) return;
            if (now - streak < DOWN_STREAK_MS && !(why instanceof HttpTimeoutException)) return;
        }
        synchronized (health) {
            if (health.downFor != 0) return;
            health.triedProbePaths.clear();
            health.downSince = now;
            if (health.silentSince == NEVER) health.silentSince = clock();
            health.downFor = FIRST_DOWN_MS;
            health.downUntil = now + FIRST_DOWN_MS;
        }
        System.getLogger("earthplatform").log(System.Logger.Level.WARNING,
                "{0} host {1} is not answering ({2}); places that need it wait until it is back, checked every few seconds to a minute",
                what, host, why);
    }

    /** Sorted, deduplicated host keys currently in outage backoff (including a probe in flight). */
    public static List<String> downHosts() {
        return HEALTH.entrySet().stream().filter(entry -> entry.getValue().downFor != 0)
                .map(Map.Entry::getKey).sorted().toList();
    }

    /** Whether any data host is down now. */
    public static boolean anyDown() {
        for (Health health : HEALTH.values()) if (health.downFor != 0) return true;
        return false;
    }

    /** Whether {@code uri}'s host is currently marked down; package-private for tests. */
    static boolean isDown(URI uri) {
        Health health = HEALTH.get(hostKey(uri));
        return health != null && health.downFor != 0;
    }

    /** Package-private for tests: immediately makes the next recovery probe due. */
    static void expireBackoffForTest(URI uri) {
        Health health = HEALTH.get(hostKey(uri));
        if (health != null) {
            synchronized (health) {
                health.downUntil = 0L;
            }
        }
    }

    /** Package-private for tests: whether a recovery probe is currently in flight for {@code uri}'s host. */
    static boolean isCheckingForTest(URI uri) {
        Health health = HEALTH.get(hostKey(uri));
        if (health == null) return false;
        synchronized (health) {
            return health.checking;
        }
    }

    /** Package-private for tests: clears host state for {@code uri}'s authority. */
    static void clear(URI uri) {
        String key = hostKey(uri);
        HEALTH.remove(key);
        UNTIL.remove(key);
        LOGGED.remove(key);
    }

    /** Hosts whose refusal is in the log already: a filtered network refuses every file, and one line says it. */
    private static final Set<String> REFUSED = ConcurrentHashMap.newKeySet();

    /** Logs the first file a host refuses (403), once in a session. */
    static void refused(URI uri, String what) {
        if (REFUSED.add(hostKey(uri)))
            System.getLogger("earthplatform").log(System.Logger.Level.WARNING, "{0} host {1} refused {2} (HTTP 403); a filtered network does that. Ground that needs it waits, and it is asked again later",
                    what, uri.getHost(), uri.getPath());
    }

    // What ground waits on --------------------------------------------------------------------------

    /** Why a host did not send a file: it refuses it (403), has it no more (404), asks to slow down, answers with another status, sends something else, or nothing. */
    public enum Why { REFUSED, GONE, SLOW, ERROR, WRONG, SILENT }

    /** In place of an HTTP status: no answer at all, or one that is not the file asked for. */
    static final int NO_ANSWER = 0, WRONG_ANSWER = -1;

    /** A file a host did not send: whose data, the file, why, the HTTP status if there was one, and since when (see {@link #clock}). */
    public record Trouble(String what, URI uri, Why why, int status, long since) {}

    /** A host that ground has waited on: whose data it has, why it does not come and for how long. */
    public record Lacking(String what, String host, Why why, int status, long seconds) {}

    /** How long ground must have waited on a host before anybody is told. */
    public static final int TELL_SECONDS = 15;
    /** A need not found again in this long is over: ground is asked for again within a minute, and the player may have left. */
    static final long NEED_LAPSES = TimeUnit.SECONDS.toNanos(150);
    /** The same once another file came from the host after it: somewhat longer than the longest wait before asking again. */
    static final long NEED_LAPSES_SERVED = TimeUnit.SECONDS.toNanos(70);

    /** The exception for a file its host did not send, with an HTTP status, {@link #NO_ANSWER} or {@link #WRONG_ANSWER}, failing since then. */
    static MissingTerrainException missing(URI uri, String what, int status, long since, String message) {
        Why why = switch (status) {
            case 403 -> Why.REFUSED;
            case 404, 410 -> Why.GONE;
            case 429, 503 -> Why.SLOW;
            case NO_ANSWER -> Why.SILENT;
            case WRONG_ANSWER, 200, 206 -> Why.WRONG;
            default -> Why.ERROR;
        };
        return new MissingTerrainException(message, new Trouble(what, uri, why, status, since == NEVER ? clock() : since));
    }

    /**
     * Ground could not be made for this reason and waits. Only this makes a host one to tell players of: a source that is
     * done without when it fails (building heights, a finer elevation) never gets here, whatever its host answers.
     */
    public static void needed(Throwable failure) { needed(failure, clock()); }

    static void needed(Throwable failure, long now) {
        Trouble trouble = null;
        int depth = 0;
        for (Throwable cause = failure; cause != null && depth++ < 16; cause = cause.getCause())
            if (cause instanceof MissingTerrainException missing) { trouble = missing.trouble(); break; }
        if (trouble == null) return;
        Health health = HEALTH.computeIfAbsent(hostKey(trouble.uri), h -> new Health());
        synchronized (health) {
            // A long try can fail after another file came: the wait began no earlier than that.
            long since = over(health, now) ? Math.min(Math.max(trouble.since, health.delivered), now) : health.needed.since;
            health.needed = new Trouble(trouble.what, trouble.uri, trouble.why, trouble.status, since);
            health.neededAt = now;
            health.elsewhere = NEVER;
        }
    }

    /** Whether nothing waits on the host any more; called holding its lock. */
    private static boolean over(Health health, long now) {
        return health.needed == null || now - health.neededAt > NEED_LAPSES
                || health.elsewhere != NEVER && now - health.elsewhere > NEED_LAPSES_SERVED;
    }

    /** A file came whole. It ends the wait for that file, and for any other when the host was silent or slow rather than refusing. */
    static void delivered(URI uri) { delivered(uri, clock()); }

    static void delivered(URI uri, long now) {
        Health health = HEALTH.computeIfAbsent(hostKey(uri), h -> new Health());
        synchronized (health) {
            health.delivered = Math.max(health.delivered, now);
            if (health.needed == null) return;
            if (health.needed.why == Why.SILENT || health.needed.why == Why.SLOW || pathKey(health.needed.uri).equals(pathKey(uri))) health.needed = null;
            else if (health.elsewhere == NEVER) health.elsewhere = now;
        }
    }

    /** The hosts ground has waited on for {@link #TELL_SECONDS} or longer, longest first. Reads memory only. */
    public static List<Lacking> lacking() { return lacking(TELL_SECONDS, clock()); }

    static List<Lacking> lacking(int seconds, long now) {
        List<Lacking> found = new ArrayList<>();
        for (Map.Entry<String, Health> entry : HEALTH.entrySet()) {
            Health health = entry.getValue();
            synchronized (health) {
                if (over(health, now)) continue;
                long waited = TimeUnit.NANOSECONDS.toSeconds(now - health.needed.since);
                if (waited >= seconds) found.add(new Lacking(health.needed.what, entry.getKey(), health.needed.why, health.needed.status, waited));
            }
        }
        found.sort(java.util.Comparator.comparingLong(Lacking::seconds).reversed().thenComparing(Lacking::host));
        return found;
    }

    /** Whether a file came from the host, or from one that replaced it, at or after {@code since} (see {@link #clock}). */
    public static boolean deliveredSince(String host, long since) {
        Health health = HEALTH.get(host);
        return health != null && health.delivered != NEVER && health.delivered >= since;
    }

    /**
     * The same files come from another host: ground waits on this one no longer, and if down it counts as down no longer.
     * Nothing asks for it any more, so it would never be found to be back.
     */
    static void replaced(URI uri) {
        Health health = HEALTH.get(hostKey(uri));
        if (health == null) return;
        synchronized (health) {
            if (health.needed != null) {
                health.needed = null;
                health.delivered = clock();
            }
            if (health.downFor == 0) return;
            health.downFor = 0;
            health.downUntil = 0L;
            health.silentSince = NEVER;
            health.failedTransport.set(0);
            health.streakTransportStart.set(0);
            health.failed5xx.set(0);
            health.streak5xxStart.set(0);
            health.failingPaths.clear();
        }
    }

    static boolean slowDown(int status) { return status == 429 || status == 503; }

    /** Whether the uri's host is paused now. */
    static boolean paused(URI uri) {
        AtomicLong until = UNTIL.get(hostKey(uri));
        return until != null && until.get() > System.currentTimeMillis();
    }

    /**
     * Waits until the uri's host is no longer paused, and returns whether it had to. Throws instead for a transfer that has
     * {@code waited} for it before, once the host has asked for {@link #ATTEMPTS} pauses in a row and answered nothing else:
     * the terrain is asked for again later. One that has not waited yet gets its try after the pause, so that a host which
     * recovers is found.
     */
    static boolean await(URI uri, String what, boolean waited) throws InterruptedException {
        AtomicLong until = UNTIL.get(hostKey(uri));
        if (until == null) return false;
        boolean slept = false;
        for (long wait; (wait = until.get() - System.currentTimeMillis()) > 0; slept = true) {
            if ((waited || slept) && refusing(uri))
                throw missing(uri, what, 429, slowSince(uri), what + " server " + uri.getHost() + " keeps asking us to slow down; trying it again shortly");
            Thread.sleep(Math.min(wait, MAX_PAUSE_MS));
        }
        return slept;
    }

    private static long slowSince(URI uri) {
        Health health = HEALTH.get(hostKey(uri));
        if (health == null) return NEVER;
        synchronized (health) { return health.slowSince; }
    }

    private static boolean refusing(URI uri) {
        Health health = HEALTH.get(hostKey(uri));
        if (health == null) return false;
        synchronized (health) { return health.pauses >= ATTEMPTS; }
    }

    /**
     * Pauses the host after a slow-down reply to a try begun at {@code begun} (see {@link #clock}): its Retry-After seconds
     * when given, else 1 s doubling per attempt or pause in a row. The replies to one rush of tries count as one pause.
     */
    static void pause(URI uri, HttpResponse<?> response, int attempt, String what, long begun) {
        Health health = HEALTH.computeIfAbsent(hostKey(uri), h -> new Health());
        synchronized (health) {
            if (begun > health.pausedAt) {
                // Not in a row with one of long ago: a host that goes on pausing is asked again within the longest pause.
                if (begun > health.pausedAt + 2 * TimeUnit.MILLISECONDS.toNanos(MAX_PAUSE_MS)) health.pauses = 0;
                if (health.pauses++ == 0) health.slowSince = begun;
                health.pausedAt = clock();
            }
            attempt = Math.max(attempt, health.pauses);
        }
        long ms = pauseMillis(response.headers().firstValue("Retry-After").orElse(null), attempt);
        String key = hostKey(uri);
        String host = String.valueOf(uri.getHost());
        long until = System.currentTimeMillis() + ms;
        UNTIL.computeIfAbsent(key, h -> new AtomicLong()).accumulateAndGet(until, Math::max);
        AtomicLong logged = LOGGED.computeIfAbsent(key, h -> new AtomicLong());
        long now = System.currentTimeMillis(), last = logged.get();
        if (now - last > 60_000 && logged.compareAndSet(last, now))
            System.getLogger("earthplatform").log(System.Logger.Level.WARNING, "{0} host {1} asked us to slow down (HTTP {2}); pausing downloads from it for {3} s",
                    what, host, response.statusCode(), (ms + 999) / 1000);
    }

    static long pauseMillis(String retryAfter, int attempt) {
        if (retryAfter != null) {
            try { return Math.max(1_000, Math.min(MAX_PAUSE_MS, Long.parseLong(retryAfter.trim()) * 1000)); }
            catch (NumberFormatException httpDate) { /* a date form: fall back to doubling */ }
        }
        return Math.min(MAX_PAUSE_MS, 1_000L << Math.max(0, Math.min(attempt - 1, 5)));
    }
}

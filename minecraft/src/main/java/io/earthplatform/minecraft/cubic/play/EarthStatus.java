package io.earthplatform.minecraft.cubic.play;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.GroundWaits;
import io.earthplatform.geography.globe.GroundWaits.Lacking;
import io.earthplatform.geography.globe.HostBackoff;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.platform.Platform;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * What the Earth's data downloads are doing, told to each player so their screen can say so:
 * how many files are on their way, and whether the data servers can be reached at all.
 */
public final class EarthStatus {
    /** Normal play. */
    public static final byte PLAYING = 0;
    /** Waiting for the data around the world's home before the player can arrive. */
    public static final byte PREPARING = 1;

    /** Nothing wrong. */
    public static final byte OK = 0;
    /** The data servers can't be reached. */
    public static final byte UNREACHABLE = 1;
    /** Offline mode is on and the place is not in the cache. */
    public static final byte OFFLINE_MODE = 2;

    public record Payload(byte phase, byte problem, int downloading, int recent, int waitedSeconds, String place) implements CustomPacketPayload {
        public static final Type<Payload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, "earth_status"));
        public static final StreamCodec<FriendlyByteBuf, Payload> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeByte(p.phase); buf.writeByte(p.problem); buf.writeVarInt(p.downloading); buf.writeVarInt(p.recent);
            buf.writeVarInt(p.waitedSeconds); buf.writeUtf(p.place, 256);
        }, buf -> new Payload(buf.readByte(), buf.readByte(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readUtf(256)));
        @Override public Type<Payload> type() { return TYPE; }
    }

    /** How long an arrival must have waited for a host before its screen names it. */
    static final int TELL_SECONDS = 15;
    private static final int WINDOW = 15;
    private final long[] downloads = new long[WINDOW], failures = new long[WINDOW];
    private int second;
    private int downloading, recent;
    private boolean wasUnreachable;
    private final Network network;
    private final EarthMissing.Notices notices = new EarthMissing.Notices();
    private EarthMissing.Payload missing = EarthMissing.Payload.NONE;
    private final Map<UUID, EarthMissing.Payload> missingSent = new HashMap<>();
    private final Map<UUID, Long> missingSentAt = new HashMap<>();
    private final Map<UUID, Payload> sent = new HashMap<>();
    private final Map<UUID, Long> sentAt = new HashMap<>();

    EarthStatus() { this(List.of(URI.create(TerrariumTileSource.AWS_TERRAIN_TILES + "0/0/0.png"), ClimateSource.CHELSA, WorldCoverSource.AWS_WORLDCOVER)); }

    /** @param servers asked whether there is a network at all: each of another keeper */
    EarthStatus(List<URI> servers) { this(HostBackoff::lastHeard, () -> reach(servers)); }

    /** @param heard when any data host was last heard; {@code reach} begins a check: whether any of several servers answers */
    EarthStatus(LongSupplier heard, Supplier<CompletableFuture<Boolean>> reach) { network = new Network(heard, reach); }

    /** Called once a second on the server thread while an Earth level runs. */
    void sample(GroundWaits waits, long now) {
        TerrariumTileSource.Stats tiles = CubicSettings.tiles().stats();
        var cover = CubicSettings.cover().stats();
        var climate = CubicSettings.climate().stats();
        long totalDownloads = tiles.downloads() + cover.downloads() + climate.downloads();
        long totalFailures = tiles.failures() + cover.failures() + climate.failures();
        int slot = second++ % WINDOW, last = (slot + WINDOW - 2) % WINDOW, oldest = (slot + 1) % WINDOW;
        downloads[slot] = totalDownloads;
        failures[slot] = totalFailures;
        downloading = tiles.inFlight();
        recent = second > 2 ? (int) (totalDownloads - downloads[last]) : 0;
        boolean full = second > WINDOW;
        boolean failing = full && totalFailures - failures[oldest] >= 3 && totalDownloads == downloads[oldest];
        long clock = HostBackoff.clock();
        waits.prune();
        missing(waits, failing, clock);
        var downHosts = new java.util.TreeSet<>(HostBackoff.downHosts());
        boolean nowUnreachable = network.down || !downHosts.isEmpty();
        if (nowUnreachable && !wasUnreachable) {
            EarthPlatformMod.LOGGER.warn("Earth data servers unreachable: {}. Check connectivity, firewall/proxy settings and latest.log",
                    network.down ? "none of the map servers answers" : String.join(", ", downHosts));
        }
        wasUnreachable = nowUnreachable;
    }

    /** Takes what ground waits for now: for the arrival screen, the chat and the log. */
    void missing(GroundWaits waits, boolean failing, long clock) {
        List<Lacking> lacking = network.judge(waits, failing, clock);
        missing = EarthMissing.Payload.NONE;
        if (!lacking.isEmpty() && lacking.getFirst().seconds(clock) >= TELL_SECONDS) missing = EarthMissing.Payload.of(lacking.getFirst());
        for (var line : notices.sample(lacking, waits, clock)) {
            if (line.back()) EarthPlatformMod.LOGGER.info(line.text()); else EarthPlatformMod.LOGGER.warn(line.text());
        }
    }

    /**
     * Whether there is a network at all. One silent host proves nothing: only when nothing is heard from any, and none of
     * several servers answers a check, is it gone; no host is blamed then, nor before the check is in.
     */
    private static final class Network {
        private static final long SECOND = 1_000_000_000L, NEVER = Long.MIN_VALUE;
        /** How long after a sign of the network a silent host is one that is silent alone; checks come at least this often. */
        private static final long HEARD_LATELY = 15 * SECOND, CHECKED_LATELY = 45 * SECOND, CHECK_EVERY = 15 * SECOND;
        /** Once the network is back, hosts that did not answer are checked again within a minute. */
        private static final long COMING_BACK = 60 * SECOND;
        /** For how long before a failed check no host may have been heard either, for there to be no network. */
        private static final long UNHEARD = 30 * SECOND;

        private final LongSupplier line;
        private final Supplier<CompletableFuture<Boolean>> reach;
        private CompletableFuture<Boolean> check;
        private long judged = NEVER, checked = NEVER, answered = NEVER, backAt = NEVER, lackingSince = NEVER;
        volatile boolean down;

        Network(LongSupplier line, Supplier<CompletableFuture<Boolean>> reach) {
            this.line = line;
            this.reach = reach;
        }

        private static boolean within(long then, long clock, long span) { return then != NEVER && clock - then <= span; }

        /** Begins a check, unless one runs or began lately. */
        void check(long clock) {
            if (check != null || offlineMode() || within(checked, clock, CHECK_EVERY)) return;
            checked = clock;
            check = reach.get();
        }

        /** What may be said of the hosts that lack: one entry without a host for all of them while there is no network. */
        List<Lacking> judge(GroundWaits waits, boolean failing, long clock) {
            List<Lacking> lacking = waits.lacking();
            // The game stood still since (paused, asleep or hung): a check from before says nothing about now.
            if (check != null && judged != NEVER && checked <= judged && !within(judged, clock, CHECK_EVERY)) check = null;
            judged = clock;
            boolean done = check != null && check.isDone();
            long lastHeard = line.getAsLong();
            if (done) {
                if (check.getNow(false)) answered = clock;
                else {
                    long last = Math.max(answered, lastHeard);
                    if (last == NEVER || last <= checked - UNHEARD) down = true;
                }
                check = null;
            }
            if (down && Math.max(answered, lastHeard) > checked) {
                down = false;
                backAt = clock;
                lackingSince = NEVER;
            }
            boolean silent = lacking.stream().anyMatch(one -> one.why() == HostBackoff.Why.SILENT);
            boolean heard = within(lastHeard, clock, HEARD_LATELY);
            if (failing || down || silent && !heard) check(clock);
            if (lacking.isEmpty()) return lacking;
            if (down) {
                if (lackingSince == NEVER) lackingSince = lacking.getFirst().since();
                return List.of(new Lacking("", "", HostBackoff.Why.SILENT, 0, lackingSince));
            }
            List<Lacking> told = new ArrayList<>();
            for (Lacking one : lacking) {
                if (one.why() != HostBackoff.Why.SILENT) told.add(one);
                else if (heard || within(answered, clock, CHECKED_LATELY)) {
                    // Silent only since a reader last accepted anything of it: a slow one still brings other files.
                    long since = Math.max(one.since(), waits.accepted(one.host()));
                    if (backAt != NEVER) since = Math.max(since, backAt + COMING_BACK);
                    told.add(new Lacking(one.what(), one.host(), one.why(), one.status(), since));
                }
            }
            told.sort(java.util.Comparator.comparingLong(Lacking::since));
            return told;
        }
    }

    /** What the arrival waits on, after {@link #TELL_SECONDS} of it. */
    EarthMissing.Payload missing() { return missing; }

    /** Tells a waiting player what their land waits on when it changed, and every few seconds anyway. */
    void sendMissing(ServerPlayer player, long now) {
        UUID id = player.getUUID();
        EarthMissing.Payload before = missingSent.getOrDefault(id, EarthMissing.Payload.NONE);
        if (missing.equals(before) && (!missing.any() || now - missingSentAt.getOrDefault(id, 0L) < 5_000)) return;
        missingSent.put(id, missing);
        missingSentAt.put(id, now);
        if (Platform.INSTANCE.canSendToPlayer(player, EarthMissing.Payload.TYPE)) Platform.INSTANCE.sendToPlayer(player, missing);
    }

    /** Tells a player on the Earth that land is missing, and why, and that it is coming again (see {@link EarthMissing.Notices}). */
    void chat(ServerPlayer player) {
        for (Component line : chat(player.getUUID(), HostBackoff.clock())) player.sendSystemMessage(line);
    }

    List<Component> chat(UUID player, long clock) { return notices.chat(player, clock); }

    static boolean offlineMode() { return Boolean.getBoolean("earthplatform.earth.offline"); }

    /** Whether nothing answers at all. */
    boolean noNetwork() { return network.down; }

    /** Whether there is no network, or any data host is down, as when only the climate's is. */
    boolean unreachable() { return network.down || HostBackoff.anyDown(); }

    /** Shared lazily-initialized probe client so offline 15 s retries never leak SelectorManager threads. */
    private static final class ProbeHttp {
        static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    }

    /** Asks the servers at once, off the server thread: whether any of them answers, whatever it says. */
    static CompletableFuture<Boolean> reach(List<URI> servers) {
        List<CompletableFuture<Boolean>> all = new ArrayList<>();
        var any = new CompletableFuture<Boolean>();
        for (URI server : servers) all.add(CompletableFuture.supplyAsync(() -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(server).timeout(Duration.ofSeconds(10))
                        .method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
                ProbeHttp.CLIENT.send(request, HttpResponse.BodyHandlers.discarding());
                return any.complete(true);
            } catch (Exception failure) {
                return false;
            }
        }, task -> Thread.ofVirtual().name("earth-network-check").start(task)));
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).whenComplete((done, failure) -> any.complete(false));
        return any;
    }

    /** Forces a reachability check now, as when the home area could not be fetched. */
    void suspect() {
        network.check(HostBackoff.clock());
    }

    Payload payload(byte phase, byte problem, int waitedSeconds, String place) {
        return new Payload(phase, problem, downloading, recent, waitedSeconds, place);
    }

    /**
     * A playing player's status. Downloads are the server's, shared by everyone, so they are told
     * only to a player whose own terrain is still on its way, not to one whose ground is all there
     * while another player loads a place far away.
     */
    Payload playing(byte problem, boolean ownTerrainWaiting) {
        return ownTerrainWaiting ? payload(PLAYING, problem, 0, "") : new Payload(PLAYING, problem, 0, 0, 0, "");
    }

    /** Sends a player their status when it changed, and every few seconds anyway. */
    void send(ServerPlayer player, Payload payload, long now) {
        UUID id = player.getUUID();
        if (payload.equals(sent.get(id)) && now - sentAt.getOrDefault(id, 0L) < 5_000) return;
        sent.put(id, payload);
        sentAt.put(id, now);
        Platform.INSTANCE.sendToPlayer(player, payload);
    }

    void forget(UUID player) { sent.remove(player); sentAt.remove(player); missingSent.remove(player); missingSentAt.remove(player); }
}

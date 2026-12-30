package io.earthplatform.minecraft.cubic.play;

import io.earthplatform.geography.globe.HostBackoff;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.platform.Platform;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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

    private static final int WINDOW = 15;
    private final long[] downloads = new long[WINDOW], failures = new long[WINDOW];
    private int second;
    private int downloading, recent;
    private volatile boolean unreachable;
    private boolean wasUnreachable;
    private CompletableFuture<Boolean> probe;
    private long nextProbe;
    private boolean silent;
    private final EarthMissing.Notices notices = new EarthMissing.Notices();
    private EarthMissing.Payload missing = EarthMissing.Payload.NONE;
    private final Map<UUID, EarthMissing.Payload> missingSent = new HashMap<>();
    private final Map<UUID, Long> missingSentAt = new HashMap<>();
    private final Map<UUID, Payload> sent = new HashMap<>();
    private final Map<UUID, Long> sentAt = new HashMap<>();

    /** Called once a second on the server thread while an Earth level runs. */
    void sample(long now) {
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
        if (probe != null && probe.isDone()) {
            unreachable = !probe.getNow(true);
            probe = null;
        }
        List<HostBackoff.Lacking> lacking = HostBackoff.lacking();
        // A host that does not answer at all: checked once whether anything else does.
        boolean nowSilent = lacking.stream().anyMatch(one -> one.why() == HostBackoff.Why.SILENT);
        if (!nowSilent) silent = false;
        // Check for real before telling anyone they're offline, and keep checking while they are.
        if (probe == null && (failing || unreachable || nowSilent && !silent) && now >= nextProbe && !offlineMode()) {
            probe = reach();
            nextProbe = now + 15_000;
            silent = nowSilent;
        }
        missing(lacking);
        if (unreachable && totalDownloads > downloads[(slot + WINDOW - 1) % WINDOW]) unreachable = false;
        var downHosts = new java.util.TreeSet<>(HostBackoff.downHosts());
        if (unreachable) downHosts.add(TerrariumTileSource.AWS_TERRAIN_TILES.getAuthority());
        boolean nowUnreachable = !downHosts.isEmpty();
        if (nowUnreachable && !wasUnreachable) {
            EarthPlatformMod.LOGGER.warn("Earth data servers unreachable: {} (elevation probe failed: {}). Check connectivity, firewall/proxy settings and latest.log",
                    String.join(", ", downHosts), unreachable);
        }
        wasUnreachable = nowUnreachable;
    }

    /** Takes the hosts ground waits on now: for the arrival screen, the chat and, once for each host, the log. */
    void missing(List<HostBackoff.Lacking> lacking) {
        missing = lacking.isEmpty() ? EarthMissing.Payload.NONE : EarthMissing.Payload.of(lacking.getFirst(), network(lacking.getFirst()));
        for (var line : notices.sample(lacking, this::network, HostBackoff.clock())) {
            if (line.back()) EarthPlatformMod.LOGGER.info(line.text()); else EarthPlatformMod.LOGGER.warn(line.text());
        }
    }

    /** Whether some data host other than this one may still be reached: false once the elevation server failed its check too. */
    private boolean network(HostBackoff.Lacking lacking) {
        return !unreachable || lacking.host().equals(TerrariumTileSource.AWS_TERRAIN_TILES.getAuthority());
    }

    /** What the arrival waits on, after {@link HostBackoff#TELL_SECONDS} of it. */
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

    /** Tells a player on the Earth, once for each host, that land is missing for it, and once that it is back. */
    void chat(ServerPlayer player) {
        for (Component line : notices.chat(player.getUUID())) player.sendSystemMessage(line);
    }

    static boolean offlineMode() { return Boolean.getBoolean("earthplatform.earth.offline"); }

    /** Whether the elevation server failed a check, or any data host is down, as when only the climate's is. */
    boolean unreachable() { return unreachable || HostBackoff.anyDown(); }

    /** Shared lazily-initialized probe client so offline 15 s retries never leak SelectorManager threads. */
    private static final class ProbeHttp {
        static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    }

    /** Asks the elevation server for its smallest tile, off the server thread. */
    private static CompletableFuture<Boolean> reach() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(TerrariumTileSource.AWS_TERRAIN_TILES + "0/0/0.png"))
                        .timeout(Duration.ofSeconds(10)).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
                return ProbeHttp.CLIENT.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() < 500;
            } catch (Exception failure) {
                return false;
            }
        });
    }

    /** Forces a reachability check now, as when the home area could not be fetched. */
    void suspect(long now) {
        if (probe == null && !offlineMode() && now >= nextProbe) { probe = reach(); nextProbe = now + 15_000; }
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

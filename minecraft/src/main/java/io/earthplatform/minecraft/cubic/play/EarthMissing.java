package io.earthplatform.minecraft.cubic.play;

import io.earthplatform.geography.globe.GroundWaits;
import io.earthplatform.geography.globe.GroundWaits.Lacking;
import io.earthplatform.geography.globe.HostBackoff.Why;
import io.earthplatform.minecraft.EarthPlatformMod;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * What {@link EarthStatus} says when a data host that ground depends on refuses or is gone: which data is missing, the
 * host and why. The texts carry their English with them, so a dedicated server's log and a client without this mod's
 * language file read the same.
 */
public final class EarthMissing {
    /** How long land must have been missing in play before the chat says so; the arrival screen says it after {@link EarthStatus#TELL_SECONDS}. */
    static final int CHAT_SECONDS = 30;

    private EarthMissing() {}

    /** What keeps a waiting player's land from coming, or {@link #NONE}. Optional: an older client shows its plain "can't reach" text. */
    public record Payload(String what, String host, byte why, int status, boolean network) implements CustomPacketPayload {
        public static final Payload NONE = new Payload("", "", (byte) 0, 0, true);
        public static final Type<Payload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, "earth_missing"));
        public static final StreamCodec<FriendlyByteBuf, Payload> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.what, 64); buf.writeUtf(p.host, 256); buf.writeByte(p.why); buf.writeVarInt(p.status); buf.writeBoolean(p.network);
        }, buf -> new Payload(buf.readUtf(64), buf.readUtf(256), buf.readByte(), buf.readVarInt(), buf.readBoolean()));
        @Override public Type<Payload> type() { return TYPE; }

        /** Of a host, or of all of them when it is named by none: there is no network. */
        static Payload of(Lacking lacking) {
            String what = lacking.what(), host = lacking.host();
            return new Payload(what.substring(0, Math.min(64, what.length())), host.substring(0, Math.min(256, host.length())),
                    (byte) lacking.why().ordinal(), Math.max(0, lacking.status()), !host.isEmpty());
        }

        public boolean any() { return !network || !host.isEmpty(); }

        private Why reason() {
            Why[] all = Why.values();
            return why >= 0 && why < all.length ? all[why] : Why.ERROR;
        }

        /** One line: what is missing, the host, and why. */
        public MutableComponent line() {
            Component data = data(what);
            if (!network) return text("line.offline", "No connection to any of the map servers. Trying again.");
            return switch (reason()) {
                case REFUSED -> text("line.refused", "%1$s is not coming: %2$s refuses it (403). Trying again.", data, host);
                case GONE -> text("line.gone", "%1$s is not coming: %2$s no longer has the file (%3$s). Trying again.", data, host, String.valueOf(status));
                case SLOW -> text("line.slow", "%1$s is not coming: %2$s keeps asking us to slow down. Trying again.", data, host);
                case ERROR -> text("line.error", "%1$s is not coming: %2$s answers with an error (%3$s). Trying again.", data, host, String.valueOf(status));
                case WRONG -> text("line.wrong", "%1$s is not coming: %2$s sends something else. Trying again.", data, host);
                case SILENT -> text("line.silent", "%1$s is not coming: %2$s does not answer. Trying again.", data, host);
            };
        }

        /** What the player can do about it. */
        public MutableComponent hint() {
            if (!network) return text("hint.offline", "Check the internet connection. A firewall may also be blocking it.");
            if (reason() == Why.SLOW) return text("hint.slow", "The server is busy. Land comes as soon as it answers.");
            return text("hint", "A firewall may be blocking it, or a newer version of Earth Platform may know a new address.");
        }
    }

    /** A source's name as players know it. */
    static Component data(String what) {
        String key = what.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
        String english = switch (what) {
            case "Elevation tiles" -> "Elevation data";
            case "Canopy height" -> "Tree height data";
            case "Cities" -> "City data";
            case "Roads" -> "The road map";
            case "Field shapes" -> "Farm field data";
            default -> what + " data";
        };
        return text("source." + key, english);
    }

    private static MutableComponent text(String key, String english, Object... args) {
        return Component.translatableWithFallback("earthplatform.missing." + key, english, args);
    }

    /**
     * Who has been told what: each player, and the log as one more reader. A reader is told of a host once it has lacked
     * for {@link #CHAT_SECONDS} and still does, once for as long as it goes on and at most every {@link #REPEAT_SECONDS},
     * and told that it is back once what was waited for came. Server thread only.
     */
    static final class Notices {
        /** How often a reader may be told of the same host again when it lacks again. */
        static final int REPEAT_SECONDS = 600;
        /** How long nothing must have been missing from a host before it is called back. */
        static final int BACK_SECONDS = 10;
        private static final long SECOND = 1_000_000_000L;

        /** What a reader was told of a host, when, and of which time it lacked; {@code owed} until told that it is back. */
        private record Told(Payload missing, long at, long since, boolean owed) {}

        private final Map<UUID, Map<String, Told>> readers = new HashMap<>();
        private final Map<String, Told> log = new LinkedHashMap<>();
        private List<Lacking> lacking = List.of();
        private GroundWaits waits = GroundWaits.current();

        /** A line for the log: that land is missing, or that it is {@code back}. */
        record Line(boolean back, String text) {}

        /** Takes what may be said to lack now, and returns the lines for the log. */
        List<Line> sample(List<Lacking> lacking, GroundWaits waits, long clock) {
            this.lacking = lacking;
            this.waits = waits;
            List<Line> lines = new ArrayList<>();
            for (Payload one : news(log, clock)) lines.add(new Line(false, one.line().getString() + " Land that needs it waits. " + one.hint().getString()));
            for (Payload one : back(log, clock)) lines.add(new Line(true, back(one).getString()));
            return lines;
        }

        /** The chat lines for a player on the Earth. */
        List<Component> chat(UUID player, long clock) {
            Map<String, Told> told = readers.computeIfAbsent(player, id -> new LinkedHashMap<>());
            List<Component> lines = new ArrayList<>();
            for (Payload one : news(told, clock))
                lines.add(text("chat", "Some land cannot load. %1$s %2$s", one.line(), one.hint()).withStyle(ChatFormatting.YELLOW));
            for (Payload one : back(told, clock)) lines.add(back(one).withStyle(ChatFormatting.GREEN));
            return lines;
        }

        private List<Payload> news(Map<String, Told> reader, long clock) {
            List<Payload> news = new ArrayList<>();
            for (Lacking one : lacking) {
                if (one.seconds(clock) < CHAT_SECONDS) continue;
                Told before = reader.get(one.host());
                if (before != null && (before.since == one.since() || clock - before.at < REPEAT_SECONDS * SECOND)) continue;
                Payload missing = Payload.of(one);
                reader.put(one.host(), new Told(missing, clock, one.since(), true));
                news.add(missing);
            }
            return news;
        }

        private List<Payload> back(Map<String, Told> reader, long clock) {
            List<Payload> back = new ArrayList<>();
            List<Lacking> waited = null;
            for (var all = reader.entrySet().iterator(); all.hasNext(); ) {
                var entry = all.next();
                String host = entry.getKey();
                Told told = entry.getValue();
                if (!told.owed || lacking.stream().anyMatch(one -> one.host().equals(host))) continue;
                if (waited == null) waited = waits.lacking();
                // Without a network every host was waited for: any of them will do.
                if (!host.isEmpty() && waited.stream().anyMatch(one -> one.host().equals(host))) continue;
                long came = waits.back(host);
                if (came > told.at) {
                    if (clock - came < BACK_SECONDS * SECOND) continue;
                    back.add(told.missing);
                } else if (host.isEmpty() && !waited.isEmpty()) continue;
                // Or nobody waits any more, and it never came: nothing to say, now or when something else of it does.
                entry.setValue(new Told(told.missing, told.at, told.since, false));
            }
            return back;
        }

        static MutableComponent back(Payload missing) {
            if (!missing.network) return text("back.offline", "The connection is back. Missing land fills in now.");
            return text("back", "%1$s is coming again. Missing land fills in now.", data(missing.what));
        }
    }
}

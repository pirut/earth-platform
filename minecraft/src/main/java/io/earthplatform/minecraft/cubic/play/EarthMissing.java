package io.earthplatform.minecraft.cubic.play;

import io.earthplatform.geography.globe.HostBackoff;
import io.earthplatform.geography.globe.HostBackoff.Lacking;
import io.earthplatform.geography.globe.HostBackoff.Why;
import io.earthplatform.minecraft.EarthPlatformMod;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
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
    /** How long land must have been missing in play before the chat says so; the arrival screen says it after {@link HostBackoff#TELL_SECONDS}. */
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

        /** @param network whether another data host was found to answer, or none was asked */
        static Payload of(Lacking lacking, boolean network) {
            String what = lacking.what(), host = lacking.host();
            return new Payload(what.substring(0, Math.min(64, what.length())), host.substring(0, Math.min(256, host.length())),
                    (byte) lacking.why().ordinal(), Math.max(0, lacking.status()), network);
        }

        public boolean any() { return !host.isEmpty(); }

        private Why reason() {
            Why[] all = Why.values();
            return why >= 0 && why < all.length ? all[why] : Why.ERROR;
        }

        private boolean offline() { return reason() == Why.SILENT && !network; }

        /** One line: what is missing, the host, and why. */
        public MutableComponent line() {
            Component data = data(what);
            if (offline()) return text("line.offline", "%1$s is not coming: no connection to %2$s or any other data server. Trying again.", data, host);
            return switch (reason()) {
                case REFUSED -> text("line.refused", "%1$s is not coming: %2$s refuses it (403). Trying again.", data, host);
                case GONE -> text("line.gone", "%1$s is not coming: %2$s no longer has the file (404). Trying again.", data, host);
                case SLOW -> text("line.slow", "%1$s is not coming: %2$s keeps asking us to slow down. Trying again.", data, host);
                case ERROR -> text("line.error", "%1$s is not coming: %2$s answers with an error (%3$s). Trying again.", data, host, String.valueOf(status));
                case WRONG -> text("line.wrong", "%1$s is not coming: %2$s sends something else. Trying again.", data, host);
                case SILENT -> text("line.silent", "%1$s is not coming: %2$s does not answer. Trying again.", data, host);
            };
        }

        /** What the player can do about it. */
        public MutableComponent hint() {
            if (offline()) return text("hint.offline", "Check the internet connection. A firewall may also be blocking it.");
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
            case "Field shapes" -> "Farm field data";
            default -> what + " data";
        };
        return text("source." + key, english);
    }

    private static MutableComponent text(String key, String english, Object... args) {
        return Component.translatableWithFallback("earthplatform.missing." + key, english, args);
    }

    /** Who has been told what in this session: once for each host that land is missing for, and once when it is back. Server thread only. */
    static final class Notices {
        private static final class Host {
            /** As it was when first said in chat, or as it is until then. */
            Payload missing;
            /** When this was first said (see {@link HostBackoff#clock}), and whether the host has been back since. */
            final long since;
            boolean chat, back;
            final Set<UUID> told = new HashSet<>(), toldBack = new HashSet<>();
            Host(Payload missing, long since) { this.missing = missing; this.since = since; }
        }

        private final Map<String, Host> hosts = new LinkedHashMap<>();

        /** A line for the log: that land is missing, or that it is {@code back}. */
        record Line(boolean back, String text) {}

        /** Takes what is lacking now, and returns the lines for the log. {@code network}: see {@link Payload#of}. */
        List<Line> sample(List<Lacking> lacking, Predicate<Lacking> network, long clock) {
            List<Line> log = new ArrayList<>();
            Set<String> now = new HashSet<>();
            for (Lacking one : lacking) {
                now.add(one.host());
                Host host = hosts.get(one.host());
                if (host == null) {
                    hosts.put(one.host(), host = new Host(Payload.of(one, network.test(one)), clock));
                    log.add(new Line(false, host.missing.line().getString() + " Land that needs it waits. " + host.missing.hint().getString()));
                } else if (!host.chat) host.missing = Payload.of(one, network.test(one));
                if (one.seconds() >= CHAT_SECONDS) host.chat = true;
            }
            for (Map.Entry<String, Host> entry : hosts.entrySet()) {
                Host host = entry.getValue();
                if (host.back || now.contains(entry.getKey()) || !HostBackoff.deliveredSince(entry.getKey(), host.since)) continue;
                host.back = true;
                log.add(new Line(true, back(host.missing).getString()));
            }
            return log;
        }

        /** The chat lines a player on the Earth has not had yet. */
        List<Component> chat(UUID player) {
            List<Component> lines = new ArrayList<>();
            for (Host host : hosts.values()) {
                if (!host.back) {
                    if (host.chat && host.told.add(player))
                        lines.add(text("chat", "Some land cannot load. %1$s %2$s", host.missing.line(), host.missing.hint()).withStyle(ChatFormatting.YELLOW));
                } else if (host.told.contains(player) && host.toldBack.add(player)) {
                    lines.add(back(host.missing).withStyle(ChatFormatting.GREEN));
                }
            }
            return lines;
        }

        private static MutableComponent back(Payload missing) {
            return text("back", "%1$s is coming again. Missing land fills in now.", data(missing.what));
        }
    }
}

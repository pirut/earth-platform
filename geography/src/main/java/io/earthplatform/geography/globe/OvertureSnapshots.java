package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.OvertureArchive.Outcome;
import io.earthplatform.geography.globe.OvertureArchive.Tile;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32C;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

/** One permanent V5 building decision per nonempty OFM tile, including negative results.
 * Store only the matches, in original building order. No Overture geometry travels with the save. */
final class OvertureSnapshots {
    @FunctionalInterface interface Archive { Tile load(int x, int y) throws IOException, InterruptedException; }
    @FunctionalInterface interface Matcher { Map<Integer, BuildingDetails> match(CityTile tile, int ty, byte[] data) throws IOException; }
    @FunctionalInterface interface LiveCheck { void check() throws IOException, InterruptedException; }

    private record Base(int x, int y, String edition, byte[] hash, int buildings) {}
    private record Decision(Outcome outcome, String release, Map<Integer, BuildingDetails> details) {}

    private static final int MAGIC = 0x4f564201; // OVB, version 1
    private static final int MAX_BYTES = 16 << 20;
    private static final int MAX_DATASETS = 64;
    private static final int MAX_TEXT = 1024;
    private static final System.Logger LOG = System.getLogger("earthplatform");
    private final Set<Path> warned = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean warnedOutage = new AtomicBoolean();
    private final Path root;
    private final boolean online;
    private final Archive archive;
    private final Matcher matcher;
    private volatile boolean noticeWritten;

    OvertureSnapshots(Path world, boolean online) {
        this(world, online, (x, y) -> OvertureArchive.shared().load(x, y), OvertureBuildings::match);
    }

    OvertureSnapshots(Path world, boolean online, Archive archive, Matcher matcher) {
        root = world.resolve("cities/overture-buildings-v1");
        this.online = online;
        this.archive = archive;
        this.matcher = matcher;
    }

    private Path file(int x, int y) {
        return root.resolve(Integer.toString(x)).resolve(y + ".ovb");
    }

    // Never repopulate a lost OFM base from a newer edition beneath a saved decision.
    void requireBase(int x, int y, Path base) throws IOException {
        if (!Files.notExists(file(x, y), LinkOption.NOFOLLOW_LINKS) && Files.notExists(base))
            throw restore(base, new IOException("Missing OpenFreeMap snapshot"));
    }

    IOException restore(Path file, IOException cause) {
        String message = "Cannot read city snapshot " + file + ". Restore this file from a matching world backup.";
        if (warned.add(file)) LOG.log(System.Logger.Level.WARNING, message, cause);
        return new IOException(message, cause);
    }

    Map<Integer, BuildingDetails> resolve(int x, int y, String edition, byte[] bytes, CityTile tile, LiveCheck live)
            throws IOException, InterruptedException {
        Base base = new Base(x, y, edition, sha256(bytes), tile.buildings.size());
        Path file = file(x, y);
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return read(file, base).details();
        if (!online) throw new IOException("Overture snapshot unavailable offline: " + file);

        CityFiles.checkInterrupted();
        Tile source = archive.load(x, y);
        CityFiles.checkInterrupted();
        Outcome outcome = source.outcome();
        Map<Integer, BuildingDetails> details = Map.of();
        if (outcome == Outcome.DATA) {
            try {
                details = matcher.match(tile, y, source.data());
            } catch (IOException malformed) {
                // Only a verified archive tile rejected by the decoder is permanent.
                outcome = Outcome.UNSUPPORTED;
            }
        }
        CityFiles.checkInterrupted();
        Decision decision = new Decision(outcome, source.release(), details);
        validate(decision, base);
        if (outage(outcome)) live.check();
        ensureNotice();
        CityFiles.publish(file, temp -> write(temp, base, decision));
        Decision winner = read(file, base);
        if (outage(winner.outcome()) && warnedOutage.compareAndSet(false, true))
            LOG.log(System.Logger.Level.WARNING, "Overture buildings " + winner.outcome()
                    + " during a prolonged outage. Saved OpenFreeMap alone for " + file + ".");
        return winner.details();
    }

    private void ensureNotice() throws IOException, InterruptedException {
        if (noticeWritten) return;
        notice(root.resolve("NOTICE.txt"), BuildingDetails.CREDIT);
        noticeWritten = true;
    }

    void notice(Path file, String credit) throws IOException, InterruptedException {
        byte[] expected = credit.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (Files.notExists(file)) CityFiles.publish(file, temp -> Files.write(temp, expected));
        try (var in = Files.newInputStream(file)) {
            require(Arrays.equals(expected, in.readNBytes(expected.length + 1)));
        } catch (IOException corrupt) {
            throw restore(file, corrupt);
        }
    }

    private static boolean outage(Outcome outcome) {
        return outcome == Outcome.UNREACHABLE || outcome == Outcome.UNUSABLE;
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid or mismatched Overture snapshot");
    }

    private static void validate(Decision d, Base base) throws IOException {
        require(base.x() >= 0 && base.x() < CityTiles.SIDE && base.y() >= 0 && base.y() < CityTiles.SIDE);
        require(d.release().isEmpty() ? outage(d.outcome()) : d.release().matches("[A-Za-z0-9._-]{1,128}"));
        require(d.outcome() == Outcome.DATA || d.details().isEmpty());
        require(d.details().size() <= base.buildings());
    }

    // CRC32C covers the complete header, records and payload length. Record names, never enum
    // ordinals, are on disk. The footer must be followed immediately by physical EOF.
    private static void write(Path temp, Base base, Decision d) throws IOException {
        var crc = new CRC32C();
        try (var out = new DataOutputStream(new CheckedOutputStream(
                new BufferedOutputStream(Files.newOutputStream(temp)), crc))) {
            out.writeInt(MAGIC);
            out.writeInt(base.x());
            out.writeInt(base.y());
            out.writeUTF(base.edition());
            out.write(base.hash());
            out.writeUTF(d.outcome().name());
            out.writeUTF(d.release());
            out.writeInt(d.details().size());
            for (var entry : new TreeMap<>(d.details()).entrySet()) {
                int ordinal = entry.getKey();
                require(ordinal >= 0 && ordinal < base.buildings());
                out.writeInt(ordinal);
                writeDetails(out, entry.getValue());
                require(out.size() <= MAX_BYTES - 8);
            }
            out.writeInt(out.size());
            out.writeInt((int) crc.getValue());
        }
    }

    private Decision read(Path file, Base base) throws IOException {
        var crc = new CRC32C();
        try (var raw = Files.newInputStream(file);
             var in = new DataInputStream(new CheckedInputStream(new BufferedInputStream(raw), crc))) {
            long size = Files.size(file);
            require(size <= MAX_BYTES);
            require(in.readInt() == MAGIC && in.readInt() == base.x() && in.readInt() == base.y());
            require(in.readUTF().equals(base.edition()) && Arrays.equals(in.readNBytes(32), base.hash()));
            Outcome outcome = Outcome.valueOf(in.readUTF());
            String release = in.readUTF();
            int count = in.readInt();
            require(count >= 0 && count <= base.buildings() && (count == 0 || outcome == Outcome.DATA));
            Map<Integer, BuildingDetails> details = new HashMap<>();
            int previous = -1;
            for (int i = 0; i < count; i++) {
                int ordinal = in.readInt();
                require(ordinal > previous && ordinal < base.buildings());
                details.put(ordinal, readDetails(in));
                previous = ordinal;
            }
            require(in.readInt() == size - 8);
            int checksum = (int) crc.getValue();
            require(in.readInt() == checksum && in.read() == -1);
            Decision decision = new Decision(outcome, release, Map.copyOf(details));
            validate(decision, base);
            return decision;
        } catch (IllegalArgumentException invalid) {
            throw restore(file, new IOException(invalid));
        } catch (IOException corrupt) {
            throw restore(file, corrupt);
        }
    }

    private static String text(String value) throws IOException {
        require(value.length() <= MAX_TEXT);
        return value;
    }

    private static int measure(int value) throws IOException {
        require(value >= 0 && value <= 65535);
        return value;
    }

    private static void writeDetails(DataOutputStream out, BuildingDetails b) throws IOException {
        out.writeUTF(text(b.id()));
        out.writeUTF(text(b.parentId()));
        out.writeBoolean(b.hasParts());
        out.writeUTF(text(b.kind()));
        out.writeUTF(text(b.subtype()));
        out.writeShort(measure(b.height()));
        out.writeShort(measure(b.floors()));
        out.writeUTF(text(b.facadeColor()));
        out.writeUTF(text(b.facadeMaterial()));
        out.writeUTF(text(b.roofShape()));
        out.writeUTF(text(b.roofColor()));
        out.writeUTF(text(b.roofMaterial()));
        out.writeShort(measure(b.roofHeight()));
        require(b.datasets().size() <= MAX_DATASETS);
        // BuildingDetails has already sorted and deduplicated the sources.
        out.writeByte(b.datasets().size());
        for (String dataset : b.datasets()) out.writeUTF(text(dataset));
    }

    private static BuildingDetails readDetails(DataInputStream in) throws IOException {
        String id = text(in.readUTF()), parent = text(in.readUTF());
        int parts = in.readUnsignedByte();
        require(parts <= 1);
        String kind = text(in.readUTF()), subtype = text(in.readUTF());
        int height = in.readUnsignedShort(), floors = in.readUnsignedShort();
        String color = text(in.readUTF()), material = text(in.readUTF());
        String shape = text(in.readUTF()), roofColor = text(in.readUTF()), roofMaterial = text(in.readUTF());
        int roofHeight = in.readUnsignedShort();
        int count = in.readUnsignedByte();
        require(count <= MAX_DATASETS);
        List<String> datasets = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String dataset = text(in.readUTF());
            require(i == 0 || dataset.compareTo(datasets.getLast()) > 0);
            datasets.add(dataset);
        }
        return new BuildingDetails(id, parent, parts != 0, kind, subtype, height, floors, color, material,
                shape, roofColor, roofMaterial, roofHeight, List.copyOf(datasets));
    }
}

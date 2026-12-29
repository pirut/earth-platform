package io.earthplatform.minecraft.cubic;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.minecraft.cubic.far.FarServer;
import io.earthplatform.minecraft.cubic.far.FarWorkers;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.IdMap;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** What {@link CubicBench} and {@link FirstVisitBench} share: the game's worker counts, registries and fingerprints. */
final class BenchSupport {
    private BenchSupport() {}

    /**
     * Cube workers as the game sizes them. Copied from the {@code ServerCubeWorld} constructor, where the formula
     * sits inline; {@code BenchSupportTest} fails if that source line changes.
     */
    static int cubeThreads(int cores) { return cores <= 8 ? Math.max(2, cores - 2) : Math.clamp(cores - 4, 2, 16); }

    /** Far workers at work: {@code FarServer.WORKERS} for a machine with {@code cores} processors. */
    static int farBusy(int cores) { return Math.clamp(FarWorkers.defaultBusy(cores), 2, 20); }

    /** Far columns at once: {@code FarServer.MOST_WORKERS}. */
    static int farMost(int busy) { return Math.clamp(FarServer.mostWorkersFor(busy), busy, 64); }

    /** Stand-in threads: {@code FarServer.PREVIEW_WORKERS}. */
    static int previewThreads(int cores, int busy) { return Math.clamp(FarServer.previewWorkersFor(cores, busy), 1, 20); }

    /** Whether the server makes far columns as runs ({@code FarServer.PACKETS}). */
    static boolean surfacePackets() { return Boolean.parseBoolean(System.getProperty("earthplatform.far.surfacePackets", "true")); }

    record Game(HolderLookup.Provider lookup, MappedRegistry<Biome> biomes) {}

    /**
     * Vanilla's registries as a world has them, with the mod's own biome and, unless {@code tags} is false, vanilla's
     * block and biome tags: without them no tree passed its footing and the far trees were never drawn.
     */
    static Game game(boolean tags) throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        // By name: far packets are sent with biome ids, and vanilla's lookup lists the biomes in a different order each run.
        lookup.lookupOrThrow(Registries.BIOME).listElements().sorted(java.util.Comparator.comparing(holder -> holder.key().location()))
                .forEach(holder -> biomes.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        String jar = null;
        if (tags) {
            jar = System.getProperty("earthplatform.test.minecraftJar").replace("-merged.jar", "-client-extra-aka-minecraft-resources.jar");
            bindTags(jar, "block", net.minecraft.core.registries.BuiltInRegistries.BLOCK);
        }
        for (String name : List.of("glacial_lake")) {
            try (var in = BenchSupport.class.getResourceAsStream("/data/earthplatform/worldgen/biome/" + name + ".json")) {
                var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in));
                Biome biome = Biome.DIRECT_CODEC.parse(net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, lookup), json).getOrThrow();
                biomes.register(net.minecraft.resources.ResourceKey.create(Registries.BIOME, net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("earthplatform", name)),
                        biome, RegistrationInfo.BUILT_IN);
            }
        }
        if (jar != null) bindTags(jar, "worldgen/biome", biomes);
        return new Game(lookup, biomes);
    }

    /** Binds vanilla's tags of one kind from the game jar onto a registry, following tags that name tags. */
    private static <T> void bindTags(String merged, String kind, net.minecraft.core.Registry<T> registry) throws IOException {
        java.util.Map<String, List<String>> raw = new java.util.TreeMap<>();
        try (var jar = new java.util.zip.ZipFile(merged)) {
            String root = "data/minecraft/tags/" + kind + "/";
            for (var entries = jar.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                if (!entry.getName().startsWith(root) || !entry.getName().endsWith(".json")) continue;
                List<String> values = new ArrayList<>();
                try (var in = new java.io.InputStreamReader(jar.getInputStream(entry))) {
                    for (var value : com.google.gson.JsonParser.parseReader(in).getAsJsonObject().getAsJsonArray("values"))
                        values.add(value.isJsonObject() ? value.getAsJsonObject().get("id").getAsString() : value.getAsString());
                }
                raw.put("minecraft:" + entry.getName().substring(root.length(), entry.getName().length() - 5), values);
            }
        }
        if (raw.isEmpty()) throw new IOException("no " + kind + " tags in " + merged);
        java.util.Map<net.minecraft.tags.TagKey<T>, List<net.minecraft.core.Holder<T>>> tags = new java.util.HashMap<>();
        for (String name : raw.keySet()) {
            List<net.minecraft.core.Holder<T>> members = new ArrayList<>();
            java.util.ArrayDeque<String> open = new java.util.ArrayDeque<>(List.of("#" + name));
            java.util.Set<String> seen = new java.util.HashSet<>();
            while (!open.isEmpty()) {
                String next = open.pop();
                if (!seen.add(next)) continue;
                if (next.startsWith("#")) open.addAll(raw.getOrDefault(next.substring(1), List.of()));
                else registry.getHolder(net.minecraft.resources.ResourceLocation.parse(next)).ifPresent(members::add);
            }
            tags.put(net.minecraft.tags.TagKey.create(registry.key(), net.minecraft.resources.ResourceLocation.parse(name)), members);
        }
        ((MappedRegistry<T>) registry).bindTags(tags);
    }

    /** A save a bench writes, watched from before its first use: {@code close} only logs what it lost. */
    record Save(CubeStorage storage, Queue<CubeStorage.Problem> problems) {
        static Save of(CubeStorage storage) {
            Queue<CubeStorage.Problem> problems = new ConcurrentLinkedQueue<>();
            storage.onProblem(problems::add);
            return new Save(storage, problems);
        }

        /**
         * Closes it, and fails if any of it did not reach the disk: a write that failed, or a region file that could not
         * be read (its edits are dropped, and {@code unsavedReport} leaves it out) or was damaged and set aside.
         */
        void closeSaved() throws IOException {
            storage.close();
            List<String> lost = new ArrayList<>(storage.unsavedReport());
            for (CubeStorage.Problem problem : problems) {
                lost.add(problem.keptAs() == null ? "Could not read region file " + problem.file() + "; nothing was saved to it"
                        : "Region file " + problem.file() + " was damaged and set aside as " + problem.keptAs());
            }
            if (!lost.isEmpty()) throw new IOException("The save is incomplete, so this run does not count: " + lost);
        }
    }

    /** Blocks by state id and biomes by name. */
    static void fingerprint(MessageDigest digest, LevelChunkSection section) {
        byte[] ids = new byte[4096 * 2];
        for (int i = 0; i < 4096; i++) {
            int id = Block.getId(section.getBlockState(i & 15, i >> 8, i >> 4 & 15));
            ids[2 * i] = (byte) id; ids[2 * i + 1] = (byte) (id >> 8);
        }
        digest.update(ids);
        for (int i = 0; i < 64; i++) name(digest, section.getBiomes().get(i & 3, i >> 4, i >> 2 & 3));
    }

    /** What a cube starts with beyond blocks: block entities, entities and ticks, in the order made. */
    static void fingerprint(MessageDigest digest, List<CompoundTag> blockEntities, List<CompoundTag> entities, List<?> ticks) {
        for (List<?> list : List.of(blockEntities, entities, ticks)) {
            digest.update(ByteBuffer.allocate(4).putInt(list.size()).array());
            // SNBT writes compound keys in order.
            for (Object item : list) digest.update(item.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /** A whole far column: its bottom, all 16 bits of every drop, its sections and its compact runs. */
    static void fingerprint(MessageDigest digest, FarColumn column, IdMap<Holder<Biome>> biomeIds) throws IOException {
        ByteBuffer head = ByteBuffer.allocate(4 + 2 * column.drops.length + 4);
        head.putInt(column.bottom);
        for (short drop : column.drops) head.putShort(drop);
        head.putInt(column.sections.size());
        digest.update(head.array());
        for (LevelChunkSection section : column.sections) {
            digest.update((byte) (section == null ? 0 : 1));
            if (section != null) fingerprint(digest, section);
        }
        digest.update((byte) (column.packet == null ? 0 : 1));
        if (column.packet != null) fingerprint(digest, column.packet, biomeIds);
    }

    static void fingerprint(MessageDigest digest, FarSurfacePacket packet, IdMap<Holder<Biome>> biomeIds) throws IOException {
        // What is kept and sent, edits and revision too; the reads below also hold if the encoding changes shape.
        digest.update(packet.encode(biomeIds));
        ByteBuffer head = ByteBuffer.allocate(12 + 2 * 256);
        head.putInt(packet.level()).putInt(packet.bottom()).putInt(packet.height());
        for (int cell = 0; cell < 256; cell++) head.putShort(packet.drop(cell));
        digest.update(head.array());
        ByteBuffer run = ByteBuffer.allocate(8);
        for (int cell = 0; cell < 256; cell++) {
            for (int i = packet.firstRun(cell); i < packet.afterLastRun(cell); i++) {
                run.clear();
                digest.update(run.putInt(packet.runEnd(i)).putInt(packet.runStateId(i)).array());
            }
            digest.update((byte) 0xff);
        }
        for (int i = 0; i < 16; i++) name(digest, packet.biome((i & 3) * 4, (i >> 2) * 4));
    }

    private static void name(MessageDigest digest, net.minecraft.core.Holder<Biome> biome) {
        digest.update(biome.unwrapKey().orElseThrow().location().toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A working copy of a pinned world: its properties and, for a city world, the sibling {@code cities} folder of
     * saved map tiles, without following links.
     */
    static Path copyWorld(Path pin, Path into) throws IOException {
        Files.createDirectories(into);
        Files.copy(pin, into.resolve("generator.properties"));
        java.util.Properties pins = new java.util.Properties();
        try (var input = Files.newInputStream(pin)) { pins.load(input); }
        Path cities = pin.getParent().resolve("cities");
        if (!pins.getProperty("earth.cities", "").isEmpty() && Files.exists(cities, LinkOption.NOFOLLOW_LINKS)) {
            copyCities(cities, into.resolve("cities"));
        }
        return into;
    }

    private static void copyCities(Path source, Path destination) throws IOException {
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("City cache must be a directory, not a link or file: " + source);
        }
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectory(destination.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                    throw new IOException("City cache contains a link or non-regular file: " + file);
                }
                Files.copy(file, destination.resolve(source.relativize(file)), LinkOption.NOFOLLOW_LINKS);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}

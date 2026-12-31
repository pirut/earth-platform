package io.earthplatform.minecraft.cubic.gen;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;

/** Vanilla's own worldgen data with its tags and structure templates, read from the game's jar as a server reads it. */
public final class VanillaData {
    public final RegistryAccess registries;
    public final StructureTemplateManager templates;

    private static VanillaData made;

    public static synchronized VanillaData get() throws Exception {
        if (made == null) made = new VanillaData();
        return made;
    }

    private VanillaData() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        File jar = new File(System.getProperty("earthplatform.test.minecraftJar").replace("-merged.jar", "-client-extra-aka-minecraft-resources.jar"));
        Path own = Path.of(VanillaData.class.getResource("/data/earthplatform/worldgen/biome/glacial_lake.json").toURI());
        for (int i = 0; i < 5; i++) own = own.getParent();
        List<PackResources> packs = List.of(new FilePackResources.FileResourcesSupplier(jar).openPrimary(info("vanilla")), new PathPackResources(info("earthplatform"), own));
        ResourceManager data = new MultiPackResourceManager(PackType.SERVER_DATA, packs);
        RegistryAccess built = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        RegistryAccess loaded = RegistryDataLoader.load(data, built, RegistryDataLoader.WORLDGEN_REGISTRIES);
        registries = new RegistryAccess.ImmutableRegistryAccess(java.util.stream.Stream.concat(built.registries(), loaded.registries()));
        for (var entry : registries.registries().toList()) tags(entry.value(), data);
        templates = new StructureTemplateManager(data, LevelStorageSource.createDefault(Files.createTempDirectory("structures")).createAccess("none"),
                DataFixers.getDataFixer(), BuiltInRegistries.BLOCK.asLookup());
    }

    private static PackLocationInfo info(String id) { return new PackLocationInfo(id, Component.literal(id), PackSource.BUILT_IN, Optional.empty()); }

    private static <T> void tags(Registry<T> registry, ResourceManager data) {
        Map<TagKey<T>, List<Holder<T>>> bound = new HashMap<>();
        new TagLoader<Holder<T>>(registry::getHolder, Registries.tagsDirPath(registry.key())).loadAndBuild(data)
                .forEach((id, holders) -> bound.put(TagKey.create(registry.key(), id), new ArrayList<>(holders)));
        registry.bindTags(bound);
    }

    public RandomState randomState(long seed) {
        return RandomState.create(registries.registryOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD),
                registries.lookupOrThrow(Registries.NOISE), seed);
    }

    /** A generator's structures from this data, as a level's are. */
    VanillaStructures attach(SurfaceGenerator generator, long seed) {
        VanillaStructures structures = generator.attachStructures(registries, randomState(seed));
        structures.templates(templates);
        return structures;
    }

    /** What a level asks of its generator's structures, for tests in other packages. */
    public record Placed(VanillaStructures of) {
        public List<StructureStart> startsAt(int chunkX, int chunkZ, Predicate<Structure> wanted) { return of.startsAt(chunkX, chunkZ, wanted); }
        public StructureStart startOf(Structure structure, int chunkX, int chunkZ) { return of.startOf(structure, chunkX, chunkZ); }
        public BlockPos locate(Predicate<Structure> wanted, int x, int z, int radius) { return of.locate(wanted, x, z, radius); }
        /** Which thread is the server's. */
        public void serverThread(java.util.function.BooleanSupplier onServerThread) { of.serverThread(onServerThread); }
        public boolean clears(int x, int z) { return of.clears(x, z); }
    }
    public Placed place(SurfaceGenerator generator, long seed) { return new Placed(attach(generator, seed)); }
}

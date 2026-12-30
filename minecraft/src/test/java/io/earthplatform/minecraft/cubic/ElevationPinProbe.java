package io.earthplatform.minecraft.cubic;

import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.Downloads;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.IntStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;

/**
 * Writes the ground and water a world makes round a place, from live data, for comparing elevation pins:
 * the world is opened as a saved one is, so every source, repair and correction runs as in the game.
 *
 * <pre>java -cp ... io.earthplatform.minecraft.cubic.ElevationPinProbe CACHE_DIR PIN|new LAT LON SIZE_BLOCKS STEP OUT.bin</pre>
 *
 * OUT.bin holds, big-endian, the side and then side x side ints of ground Y, and the same of water Y.
 */
public final class ElevationPinProbe {
    public static void main(String[] args) throws Exception {
        CubicSettings.cacheFolderOverride = Path.of(args[0]);
        double latitude = Double.parseDouble(args[2]), longitude = Double.parseDouble(args[3]);
        int size = Integer.parseInt(args[4]), step = Integer.parseInt(args[5]), side = size / step;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        lookup.lookupOrThrow(Registries.BIOME).listElements().forEach(holder -> biomes.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        try (var in = ElevationPinProbe.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = com.google.gson.JsonParser.parseReader(new InputStreamReader(in));
            biomes.register(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")),
                    Biome.DIRECT_CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, lookup), json).getOrThrow(), RegistrationInfo.BUILT_IN);
        }
        Path world = Files.createTempDirectory("elevation-pin-probe");
        CubicSettings.pinEarth(world, EarthSettings.at(latitude, longitude), "");
        Path pins = world.resolve("generator.properties");
        Properties properties = new Properties();
        try (var in = Files.newBufferedReader(pins)) { properties.load(in); }
        if (!"new".equals(args[1])) properties.setProperty("earth.elevation", args[1]);
        try (var out = Files.newBufferedWriter(pins)) { properties.store(out, null); }
        System.out.println("pin " + properties.getProperty("earth.elevation"));

        long start = System.nanoTime();
        EarthGenerator earth = (EarthGenerator) CubicSettings.open(world, 1234L, biomes);
        int[] centre = earth.block(latitude, longitude);
        retried(() -> earth.prepareNear(centre[0], centre[1]));
        System.out.printf("near data %.1f s: %s%n", (System.nanoTime() - start) / 1e9, Downloads.since(java.util.Map.of()));
        int[] ground = new int[side * side], water = new int[side * side];
        IntStream.range(0, side * side).parallel().forEach(at -> {
            int x = centre[0] + (at % side - side / 2) * step, z = centre[1] + (at / side - side / 2) * step;
            retried(() -> {
                ground[at] = earth.surfaceY(x, z);
                water[at] = earth.waterY(x, z);
            });
        });
        System.out.printf("grid %.1f s: %s%n", (System.nanoTime() - start) / 1e9, Downloads.since(java.util.Map.of()));
        try (var out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(Path.of(args[6]))))) {
            out.writeInt(side);
            for (int y : ground) out.writeInt(y);
            for (int y : water) out.writeInt(y);
        }
        int at = side / 2 * side + side / 2;
        System.out.println("centre ground " + ground[at] + " water " + water[at] + " sea " + earth.seaLevel());
        System.exit(0);
    }

    /** Data that did not arrive is asked for again, as the game does. */
    private static void retried(Runnable work) {
        for (int attempt = 0; ; attempt++) {
            try {
                work.run();
                return;
            } catch (MissingTerrainException late) {
                if (attempt == 100) throw late;
                LockSupport.parkNanos(3_000_000_000L);
            }
        }
    }
}

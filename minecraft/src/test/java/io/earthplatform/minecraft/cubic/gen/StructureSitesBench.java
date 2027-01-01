package io.earthplatform.minecraft.cubic.gen;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.earth.CityEarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import io.earthplatform.minecraft.cubic.earth.StructureSitesSurvey;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Counts Minecraft's surface structures in real places with vanilla's own data, without the rule that keeps them clear of
 * real buildings and with it, and lists how near each comes to what is mapped there.
 *
 * <p>{@code EARTH_SITES_CACHE=<map data> EARTH_SITES_OUT=<folder> EARTH_SITES_PLACES="name,latitude,longitude;..."
 * ./gradlew test --tests '*StructureSitesBench'}, with {@code EARTH_SITES_KM} for the side of the square (10) and
 * {@code EARTH_SITES_SETS} for the structure sets (all on the surface).
 */
@EnabledIfEnvironmentVariable(named = "EARTH_SITES_PLACES", matches = ".+")
class StructureSitesBench {
    private static final long SEED = 1234;
    private static final String SETS = "villages,pillager_outposts,desert_pyramids,jungle_temples,igloos,swamp_huts,woodland_mansions,ruined_portals,trail_ruins,shipwrecks,ocean_ruins";

    @Test void count() throws Exception {
        Path cache = Path.of(System.getenv("EARTH_SITES_CACHE")), out = Path.of(System.getenv("EARTH_SITES_OUT"));
        double side = Double.parseDouble(System.getenv().getOrDefault("EARTH_SITES_KM", "10"));
        String[] sets = System.getenv().getOrDefault("EARTH_SITES_SETS", SETS).split(",");
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, cache);
        Files.createDirectories(out);
        VanillaData data = VanillaData.get();
        for (String place : System.getenv("EARTH_SITES_PLACES").split(";")) {
            String[] part = place.split(",");
            double latitude = Double.parseDouble(part[1]), longitude = Double.parseDouble(part[2]);
            Path world = out.resolve("world-" + part[0]);
            Files.createDirectories(world);
            long began = System.nanoTime();
            List<String> lines = new ArrayList<>();
            double block = 0;
            // In small squares, each in a world opened anew: a whole area keeps more ground in memory than a test has.
            int cells = (int) Math.ceil(side/2.5);
            for (int cell = 0; cell < cells*cells; cell++) {
                CubicSettings.pinEarth(world, EarthSettings.at(latitude, longitude), "", true);
                CityEarthGenerator city = (CityEarthGenerator) CubicSettings.open(world, SEED, data.registries.registryOrThrow(Registries.BIOME));
                VanillaStructures structures = data.attach(city, SEED);
                int[] home = city.block(latitude, longitude);
                block = city.grid().groundMetresPerBlock(home[0], home[1]);
                double wide = side*1000/block/cells;
                int minX = (int) (home[0] - side*500/block + wide*(cell%cells)), minZ = (int) (home[1] - side*500/block + wide*(cell/cells));
                int maxX = (int) (minX + wide), maxZ = (int) (minZ + wide);
                List<Callable<String>> work = new ArrayList<>();
                // Layouts read their ground one after the other, so it is fetched ahead.
                List<Callable<String>> ahead = new ArrayList<>();
                for (String name : sets) {
                    StructureSet set = data.registries.registryOrThrow(Registries.STRUCTURE_SET).get(net.minecraft.resources.ResourceLocation.withDefaultNamespace(name));
                    RandomSpreadStructurePlacement spread = (RandomSpreadStructurePlacement) set.placement();
                    int step = spread.spacing();
                    for (int rz = Math.floorDiv(minZ >> 4, step); rz <= Math.floorDiv(maxZ >> 4, step); rz++)
                        for (int rx = Math.floorDiv(minX >> 4, step); rx <= Math.floorDiv(maxX >> 4, step); rx++) {
                            ChunkPos at = spread.getPotentialStructureChunk(SEED, rx*step, rz*step);
                            int x = at.getMiddleBlockX(), z = at.getMiddleBlockZ();
                            if (x < minX || x >= maxX || z < minZ || z >= maxZ) continue;
                            ahead.add(() -> patiently(() -> String.valueOf(city.biome(x, city.surfaceY(x, z), z))));
                            work.add(() -> of(structures, city, name, at));
                        }
                }
                var workers = Executors.newFixedThreadPool(8);
                try {
                    for (Future<String> ready : workers.invokeAll(ahead)) ready.get();
                    for (Future<String> line : workers.invokeAll(work)) lines.add(line.get());
                } finally { workers.shutdownNow(); }
            }
            Files.write(out.resolve(part[0] + ".csv"), lines);
            Map<String, int[]> counts = new TreeMap<>();
            for (String line : lines) {
                String[] cell = line.split(",");
                int[] n = counts.computeIfAbsent(cell[0], k -> new int[3]);
                n[0]++;
                if (cell.length > 2) { n[1]++; if (cell[4].equals("true")) n[2]++; }
            }
            StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "%s, %.0f km square, %.3f m a block, %.0f s:", part[0], side, block, (System.nanoTime()-began)/1e9));
            counts.forEach((name, n) -> text.append(String.format(" %s %d of %d places, %d with the rule;", name, n[1], n[0], n[2])));
            System.out.println(text);
        }
    }

    /** A line for a place: what {@link VanillaStructures#start} is made of, step by step, as it is there without the rule and with it. */
    private static String of(VanillaStructures structures, CityEarthGenerator city, String set, ChunkPos at) throws Exception {
        for (Object kind : (List<?>) field(structures, "kinds")) {
            if (!((net.minecraft.core.Holder<?>) call(kind, "set")).getRegisteredName().equals("minecraft:" + set)) continue;
            Object laid = patiently(() -> (boolean) call(structures, "startsIn", kind, at.x, at.z) ? call(structures, "laid", kind, at.x, at.z) : null);
            if (laid == null) return set + ",none";
            StructureStart start = (StructureStart) call(laid, "start");
            boolean stands = patiently(() -> (boolean) call(structures, "stands", laid));
            Object site = call(laid, "site");
            @SuppressWarnings("unchecked") List<BoundingBox> ground = site == null ? List.of() : (List<BoundingBox>) field(site, "ground");
            return set + "," + VanillaData.get().registries.registryOrThrow(Registries.STRUCTURE).getKey(start.getStructure()) + "," + at.getMiddleBlockX() + "," + at.getMiddleBlockZ() + "," + stands + "," + StructureSitesSurvey.of(city, ground);
        }
        throw new AssertionError("no set " + set);
    }

    private static Object field(Object of, String name) throws Exception {
        var field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }
    private static Object call(Object of, String name, Object... with) throws Exception {
        for (var method : of.getClass().getDeclaredMethods()) if (method.getName().equals(name) && method.getParameterCount() == with.length
                && (with.length == 0 || method.getParameterTypes()[0].isInstance(with[0]))) {
            method.setAccessible(true);
            try { return method.invoke(of, with); }
            catch (java.lang.reflect.InvocationTargetException failed) { throw failed.getCause() instanceof Exception cause ? cause : failed; }
        }
        throw new AssertionError(name);
    }

    private static <T> T patiently(Callable<T> what) throws Exception {
        for (int tries = 0; ; tries++) {
            try { return what.call(); }
            catch (MissingTerrainException | VanillaStructures.StartFailed missing) {
                if (tries == 20) throw missing;
                Thread.sleep(3000);
            }
        }
    }
}

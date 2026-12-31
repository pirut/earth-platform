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
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Counts Minecraft's surface structures in real places with vanilla's own data, in a new world without the rule that keeps
 * them clear of real buildings and in one with it, and lists how near each comes to what is mapped there.
 *
 * <p>{@code EARTH_SITES_CACHE=<map data> EARTH_SITES_OUT=<folder> EARTH_SITES_PLACES="name,latitude,longitude;..."
 * ./gradlew test --tests '*StructureSitesBench'}, with {@code EARTH_SITES_KM} for the side of the square (10) and
 * {@code EARTH_SITES_SETS} for the structure sets (all on the surface).
 */
@EnabledIfEnvironmentVariable(named = "EARTH_SITES_PLACES", matches = ".+")
class StructureSitesBench {
    private static final long SEED = 1234;
    private static final String SETS = "villages,pillager_outposts,desert_pyramids,jungle_temples,igloos,swamp_huts,woodland_mansions,ruined_portals,trail_ruins";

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
            // One folder for both, so that the map is fetched once.
            Path world = out.resolve("world-" + part[0]);
            Files.createDirectories(world);
            CityEarthGenerator[] city = new CityEarthGenerator[2];
            VanillaStructures[] structures = new VanillaStructures[2];
            for (int i = 0; i < 2; i++) {
                Files.deleteIfExists(world.resolve("generator.properties"));
                if (i == 0) System.setProperty("earthplatform.earth.structures", "false");
                else System.clearProperty("earthplatform.earth.structures");
                CubicSettings.pinEarth(world, EarthSettings.at(latitude, longitude), "", true);
                city[i] = (CityEarthGenerator) CubicSettings.open(world, SEED, data.registries.registryOrThrow(Registries.BIOME));
                structures[i] = data.attach(city[i], SEED);
            }
            int[] home = city[0].block(latitude, longitude);
            double block = city[0].grid().groundMetresPerBlock(home[0], home[1]);
            int half = (int) (side*500/block);
            List<Callable<String>> work = new ArrayList<>();
            // Layouts read their ground one after the other, so it is fetched ahead.
            List<Callable<String>> ahead = new ArrayList<>();
            for (String name : sets) {
                StructureSet set = data.registries.registryOrThrow(Registries.STRUCTURE_SET).get(net.minecraft.resources.ResourceLocation.withDefaultNamespace(name));
                RandomSpreadStructurePlacement spread = (RandomSpreadStructurePlacement) set.placement();
                int step = spread.spacing();
                for (int rz = Math.floorDiv(home[1]-half >> 4, step); rz <= Math.floorDiv(home[1]+half >> 4, step); rz++)
                    for (int rx = Math.floorDiv(home[0]-half >> 4, step); rx <= Math.floorDiv(home[0]+half >> 4, step); rx++) {
                        ChunkPos at = spread.getPotentialStructureChunk(SEED, rx*step, rz*step);
                        if (Math.abs(at.getMiddleBlockX()-home[0]) > half || Math.abs(at.getMiddleBlockZ()-home[1]) > half) continue;
                        ahead.add(() -> patiently(() -> String.valueOf(city[0].biome(at.getMiddleBlockX(), city[0].surfaceY(at.getMiddleBlockX(), at.getMiddleBlockZ()), at.getMiddleBlockZ()))));
                        work.add(() -> {
                            StructureStart start = patiently(() -> start(structures[0], name, at));
                            if (start != null) return name + "," + data.registries.registryOrThrow(Registries.STRUCTURE).getKey(start.getStructure()) + ","
                                    + at.getMiddleBlockX() + "," + at.getMiddleBlockZ() + "," + (patiently(() -> start(structures[1], name, at)) != null) + ","
                                    + StructureSitesSurvey.of(city[1], start);
                            return name + ",none";
                        });
                    }
            }
            long began = System.nanoTime();
            List<String> lines = new ArrayList<>();
            var workers = Executors.newFixedThreadPool(12);
            try {
                for (Future<String> ready : workers.invokeAll(ahead)) ready.get();
                for (Future<String> line : workers.invokeAll(work)) lines.add(line.get());
            } finally { workers.shutdownNow(); }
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

    /** The start of a set in a chunk, where {@link VanillaStructures#startOf} would take one whose data is on its way for none. */
    private static StructureStart start(VanillaStructures structures, String set, ChunkPos at) throws Exception {
        var kinds = VanillaStructures.class.getDeclaredField("kinds");
        kinds.setAccessible(true);
        for (Object kind : (List<?>) kinds.get(structures)) {
            var holder = kind.getClass().getDeclaredMethod("set");
            holder.setAccessible(true);
            if (!((net.minecraft.core.Holder<?>) holder.invoke(kind)).getRegisteredName().equals("minecraft:" + set)) continue;
            var placed = VanillaStructures.class.getDeclaredMethod("startsIn", kind.getClass(), int.class, int.class);
            var start = VanillaStructures.class.getDeclaredMethod("start", kind.getClass(), int.class, int.class);
            placed.setAccessible(true);
            start.setAccessible(true);
            try {
                Object made = (boolean) placed.invoke(structures, kind, at.x, at.z) ? start.invoke(structures, kind, at.x, at.z) : null;
                if (made == null) return null;
                var inner = made.getClass().getDeclaredMethod("start");
                inner.setAccessible(true);
                return (StructureStart) inner.invoke(made);
            } catch (java.lang.reflect.InvocationTargetException failed) {
                throw failed.getCause() instanceof Exception cause ? cause : failed;
            }
        }
        throw new AssertionError("no set " + set);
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

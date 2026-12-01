package io.earthplatform.minecraft.cubic.compat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks every mixin into another mod against real jars of those mods, when a folder of them is
 * given: {@code -Dearthplatform.test.compatJars=/path/to/mods} (or the environment variable
 * {@code EARTH_COMPAT_JARS}). Third-party jars are never in the repository, so without the folder
 * the audit is skipped. A mixin that {@link MixinTargetCheck} would leave out for a jar in the
 * folder fails here, before a player meets it; a mod with no jar in the folder is not checked.
 */
class CompatMixinAuditTest {
    private static final String PACKAGE = "io/earthplatform/minecraft/cubic/mixin/";

    @Test void compatMixinsFitTheModJarsProvided() throws Exception {
        String folder = System.getProperty("earthplatform.test.compatJars", System.getenv("EARTH_COMPAT_JARS"));
        Assumptions.assumeTrue(folder != null && Files.isDirectory(Path.of(folder)), "No folder of mod jars given; skipping the compat mixin audit");
        Map<String, byte[]> classes = new HashMap<>();
        try (var jars = Files.list(Path.of(folder))) {
            for (Path jar : jars.filter(path -> path.toString().endsWith(".jar")).sorted().toList())
                try (InputStream in = Files.newInputStream(jar)) { read(in, classes, 0); }
        }
        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (String name : compatMixins()) {
            ClassNode mixin = node(resource(PACKAGE + name.replace('.', '/') + ".class"));
            for (String target : targets(mixin)) {
                byte[] bytes = classes.get(target);
                if (bytes == null) continue;
                checked++;
                String problem = MixinTargetCheck.problem(mixin, node(bytes), 1);
                if (problem != null) problems.add(name + " -> " + target + ": " + problem);
            }
        }
        assertTrue(problems.isEmpty(), "Compat mixins that no longer fit the mods in " + folder + ":\n" + String.join("\n", problems));
        assertTrue(checked > 0, "No compat mixin target was found in the jars in " + folder);
    }

    /** Every compat mixin the config lists has a class file: a renamed or deleted one would stop the game at start. */
    @Test void everyListedCompatMixinExists() throws Exception {
        for (String name : compatMixins())
            assertNotNull(getClass().getClassLoader().getResource(PACKAGE + name.replace('.', '/') + ".class"), name);
    }

    /** The compat mixins as class paths under the mixin package, from their own config where there is one, else from the cubic config's {@code compat.} entries. */
    private static List<String> compatMixins() throws Exception {
        boolean own = CompatMixinAuditTest.class.getClassLoader().getResource("earthplatform.compat.mixins.json") != null;
        JsonObject root = JsonParser.parseString(new String(resource(own ? "earthplatform.compat.mixins.json" : "earthplatform.cubic.mixins.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        List<String> names = new ArrayList<>();
        for (String section : List.of("mixins", "client"))
            for (JsonElement element : root.getAsJsonArray(section)) {
                String name = element.getAsString();
                if (own) names.add("compat." + name);
                else if (name.startsWith("compat.")) names.add(name);
            }
        assertFalse(names.isEmpty(), "no compat mixins listed");
        return names;
    }

    private static List<String> targets(ClassNode mixin) {
        List<String> targets = new ArrayList<>();
        for (List<AnnotationNode> list : java.util.Arrays.asList(mixin.visibleAnnotations, mixin.invisibleAnnotations)) {
            if (list == null) continue;
            for (AnnotationNode annotation : list) {
                if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;") || annotation.values == null) continue;
                for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
                    Object value = annotation.values.get(i + 1);
                    if ("targets".equals(annotation.values.get(i))) for (Object each : (List<?>) value) targets.add(((String) each).replace('.', '/'));
                    if ("value".equals(annotation.values.get(i))) for (Object each : (List<?>) value) targets.add(((Type) each).getInternalName());
                }
            }
        }
        return targets;
    }

    private static byte[] resource(String path) throws Exception {
        try (InputStream in = CompatMixinAuditTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, path);
            return in.readAllBytes();
        }
    }

    private static ClassNode node(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    /** Classes in a jar and in the jars nested in it (mods bundle their libraries and sometimes themselves). */
    private static void read(InputStream in, Map<String, byte[]> classes, int depth) throws Exception {
        ZipInputStream zip = new ZipInputStream(in);
        for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
            String name = entry.getName();
            if (name.endsWith(".class")) classes.putIfAbsent(name.substring(0, name.length() - 6), zip.readAllBytes());
            else if (name.endsWith(".jar") && depth < 2) read(new ByteArrayInputStream(zip.readAllBytes()), classes, depth + 1);
        }
    }
}

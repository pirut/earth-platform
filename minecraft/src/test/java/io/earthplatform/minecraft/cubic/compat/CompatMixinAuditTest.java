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

    /**
     * The same for the mixins that apply on Fabric, where nothing checks them as the game starts and one that misses is
     * silent: ours as Fabric's build translated them, with the names its reference map gives, against a folder of the
     * mods' Fabric jars ({@code -Dearthplatform.test.compatFabricJars} or {@code EARTH_COMPAT_FABRIC_JARS}). Needs Earth Platform's
     * Fabric jar built; it looks in that project's build folder, or at {@code EARTH_COMPAT_FABRIC_BUILD}.
     */
    @Test void compatMixinsFitTheFabricModJarsProvided() throws Exception {
        String folder = System.getProperty("earthplatform.test.compatFabricJars", System.getenv("EARTH_COMPAT_FABRIC_JARS"));
        Assumptions.assumeTrue(folder != null && Files.isDirectory(Path.of(folder)), "No folder of Fabric mod jars given; skipping the Fabric compat mixin audit");
        Map<String, byte[]> classes = new HashMap<>(), ours = new HashMap<>();
        try (var jars = Files.list(Path.of(folder))) {
            for (Path jar : jars.filter(path -> path.toString().endsWith(".jar")).sorted().toList())
                try (InputStream in = Files.newInputStream(jar)) { read(in, classes, 0); }
        }
        Path built = fabricJar();
        try (InputStream in = Files.newInputStream(built)) { read(in, ours, 0); }
        JsonObject names;
        try (var jar = new java.util.zip.ZipFile(built.toFile())) {
            names = JsonParser.parseString(new String(jar.getInputStream(jar.getEntry("earthplatform.refmap.json")).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("mappings");
        }
        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (String simple : OptionalMixins.ON_FABRIC) {
            String path = PACKAGE + "compat/" + simple;
            assertNotNull(ours.get(path), simple + " is not in " + built);
            ClassNode mixin = node(ours.get(path));
            translate(mixin, names.getAsJsonObject(path));
            for (String target : targets(mixin)) {
                byte[] bytes = classes.get(target);
                if (bytes == null) continue;
                checked++;
                String problem = MixinTargetCheck.problem(mixin, node(bytes), 1);
                if (problem != null) problems.add(simple + " -> " + target + ": " + problem);
            }
        }
        assertTrue(problems.isEmpty(), "Compat mixins that do not fit the Fabric mods in " + folder + ":\n" + String.join("\n", problems));
        assertTrue(checked > 0, "No compat mixin target was found in the jars in " + folder);
    }

    private static Path fabricJar() throws Exception {
        String given = System.getenv("EARTH_COMPAT_FABRIC_BUILD");
        if (given != null) return Path.of(given);
        Path libs = Path.of(System.getProperty("earthplatform.test.projectDirectory"), "../fabric/build/libs");
        try (var jars = Files.list(libs)) {
            return jars.filter(path -> path.toString().endsWith(".jar") && !path.toString().endsWith("-sources.jar"))
                    .max(java.util.Comparator.comparingLong(path -> path.toFile().lastModified())).orElseThrow(() -> new AssertionError("no Fabric jar in " + libs));
        }
    }

    /** Puts the reference map's names in the mixin's injection points, as Mixin does when it applies it. */
    private static void translate(ClassNode mixin, JsonObject names) {
        if (names == null) return;
        for (var method : mixin.methods)
            for (List<AnnotationNode> list : java.util.Arrays.asList(method.visibleAnnotations, method.invisibleAnnotations))
                if (list != null) for (AnnotationNode annotation : list) translate(annotation, names);
    }

    private static void translate(AnnotationNode annotation, JsonObject names) {
        if (annotation.values == null) return;
        for (int i = 1; i < annotation.values.size(); i += 2) annotation.values.set(i, translated(annotation.values.get(i), names));
    }

    private static Object translated(Object value, JsonObject names) {
        if (value instanceof String text && names.has(text)) return names.get(text).getAsString();
        if (value instanceof AnnotationNode nested) translate(nested, names);
        if (value instanceof List<?> list) return new ArrayList<Object>(list.stream().map(each -> translated(each, names)).toList());
        return value;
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

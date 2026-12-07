package io.earthplatform.minecraft.cubic.compat.create;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicVerifier;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks {@link CreateHeightMixins#AUDIT} against real Create and Create Big Cannons jars, for when they
 * update. Opt-in: set {@code EARTH_CREATE_JAR} and/or {@code EARTH_CBC_JAR} to the jars, then run
 * {@code ./gradlew test --tests '*CreateHeightAuditTest' --rerun -i}. The level height calls in Create's
 * code must match the audit exactly, class by class and method by method; the rewrite must find every
 * call it expects, and the targets must be the classes with a call to rewrite. The rewritten methods
 * must verify, and every skipped entry must still match a call.
 */
class CreateHeightAuditTest {
    @EnabledIfEnvironmentVariable(named = "EARTH_CREATE_JAR", matches = ".+")
    @Test void createHeightCallsMatchTheAudit() throws Exception {
        audit(System.getenv("EARTH_CREATE_JAR"), "com/simibubi/create/", "CreateHeightTargetsMixin");
    }

    @EnabledIfEnvironmentVariable(named = "EARTH_CBC_JAR", matches = ".+")
    @Test void bigCannonsHeightCallsMatchTheAudit() throws Exception {
        audit(System.getenv("EARTH_CBC_JAR"), CreateHeightMixins.CBC, "BigCannonsHeightTargetsMixin");
    }

    /** One mod's jar against the audit entries under its package and the targets of its marker mixin. */
    private static void audit(String jar, String prefix, String marker) throws Exception {
        Set<String> targets = targets(marker);
        Map<String, Integer> found = new TreeMap<>(), rewritten = new TreeMap<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(Path.of(jar)))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (!entry.getName().startsWith(prefix) || !entry.getName().endsWith(".class")) continue;
                ClassNode node = new ClassNode();
                new ClassReader(zip.readAllBytes()).accept(node, 0);
                for (MethodNode method : node.methods)
                    for (AbstractInsnNode insn : method.instructions)
                        if (insn instanceof MethodInsnNode call && CreateHeightMixins.OWNERS.contains(call.owner) && CreateHeightMixins.CALLS.containsKey(call.name + call.desc))
                            found.merge(key(node.name, method.name + method.desc, call.owner + "." + call.name + call.desc), 1, Integer::sum);
                if (!targets.contains(node.name)) continue;
                Map<String, Integer> sites = new HashMap<>();
                rewritten.put(node.name, CreateHeightMixins.rewrite(node, sites));
                assertEquals(List.of(), CreateHeightMixins.shortfalls(node, sites), node.name + ": audited calls the rewrite did not find");
                for (MethodNode method : node.methods) new Analyzer<>(new BasicVerifier()).analyze(node.name, method);
            }
        }
        Map<String, Integer> expected = new TreeMap<>();
        for (CreateHeightMixins.Site site : CreateHeightMixins.AUDIT)
            if (site.clazz().startsWith(prefix)) expected.put(key(site.clazz(), site.method(), site.call()), site.count());
        System.out.println(marker + " height calls: " + found.size() + " sites, " + rewritten.values().stream().mapToInt(Integer::intValue).sum() + " rewritten in " + rewritten);

        assertEquals(expected, found, "the jar's level height calls differ from CreateHeightMixins.AUDIT");
        for (CreateHeightMixins.Site site : CreateHeightMixins.AUDIT)
            if (!site.rewrite() && site.clazz().startsWith(prefix)) assertTrue(found.containsKey(key(site.clazz(), site.method(), site.call())), "skipped entry matches no call in the jar: " + site);
        Set<String> rewriteClasses = CreateHeightMixins.AUDIT.stream().filter(site -> site.rewrite() && site.clazz().startsWith(prefix)).map(CreateHeightMixins.Site::clazz).collect(Collectors.toSet());
        assertEquals(rewriteClasses, targets, "targets differ from the classes with audited calls to rewrite");
        assertEquals(targets, rewritten.keySet(), "targets missing from this Create jar");
        assertEquals(CreateHeightMixins.AUDIT.stream().filter(site -> site.rewrite() && site.clazz().startsWith(prefix)).mapToInt(CreateHeightMixins.Site::count).sum(),
                rewritten.values().stream().mapToInt(Integer::intValue).sum(), "calls rewritten");
    }

    private static String key(String clazz, String method, String call) { return clazz + "#" + method + " : " + call; }

    /** The classes a marker mixin names, as internal names. */
    @SuppressWarnings("unchecked")
    private static Set<String> targets(String marker) throws Exception {
        try (InputStream in = CreateHeightAuditTest.class.getClassLoader()
                .getResourceAsStream("io/earthplatform/minecraft/cubic/compat/create/mixin/" + marker + ".class")) {
            assertNotNull(in);
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, 0);
            for (AnnotationNode annotation : node.invisibleAnnotations)
                if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;"))
                    for (int i = 0; i < annotation.values.size(); i += 2)
                        if ("targets".equals(annotation.values.get(i)))
                            return ((List<String>) annotation.values.get(i + 1)).stream().map(t -> t.replace('.', '/')).collect(Collectors.toSet());
        }
        throw new AssertionError(marker + " names no targets");
    }
}

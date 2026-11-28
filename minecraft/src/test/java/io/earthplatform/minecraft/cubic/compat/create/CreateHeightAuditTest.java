package io.earthplatform.minecraft.cubic.compat.create;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * Checks the target list and skip list against a real Create jar, for when Create updates. Opt-in:
 * set {@code EARTH_CREATE_JAR} to the jar, then run
 * {@code ./gradlew test --tests '*CreateHeightAuditTest' --rerun -i}. Every build-height call on a
 * level in Create's code must be in a target class or on the skip list, every target must still have
 * a call to rewrite, and the rewritten methods must verify.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_CREATE_JAR", matches = ".+")
class CreateHeightAuditTest {
    @Test void everyCreateHeightCallIsAudited() throws Exception {
        Set<String> targets = targets();
        Map<String, Integer> rewritten = new TreeMap<>();
        List<String> unaudited = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(Path.of(System.getenv("EARTH_CREATE_JAR"))))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (!entry.getName().startsWith("com/simibubi/create/") || !entry.getName().endsWith(".class")) continue;
                ClassNode node = new ClassNode();
                new ClassReader(zip.readAllBytes()).accept(node, 0);
                for (MethodNode method : node.methods) {
                    for (AbstractInsnNode insn : method.instructions) {
                        if (!(insn instanceof MethodInsnNode call) || !CreateHeightMixins.OWNERS.contains(call.owner)
                                || !CreateHeightMixins.CALLS.containsKey(call.name + call.desc)) continue;
                        boolean skipped = CreateHeightMixins.SKIP.getOrDefault(node.name, Set.of()).contains(method.name);
                        if (!targets.contains(node.name) && !skipped) unaudited.add(node.name + "." + method.name + " calls " + call.owner + "." + call.name);
                    }
                }
                if (!targets.contains(node.name)) continue;
                rewritten.put(node.name, CreateHeightMixins.rewrite(node));
                for (MethodNode method : node.methods) new Analyzer<>(new BasicVerifier()).analyze(node.name, method);
            }
        }
        System.out.println("Create height rewrites: " + rewritten + ", total " + rewritten.values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(List.of(), unaudited, "height calls in classes neither targeted nor skipped");
        assertEquals(targets, rewritten.keySet(), "targets missing from this Create jar");
        assertEquals(Set.of(), rewritten.entrySet().stream().filter(e -> e.getValue() == 0).map(Map.Entry::getKey).collect(Collectors.toSet()),
                "targets with nothing left to rewrite");
    }

    /** The classes named by {@code CreateHeightTargetsMixin}, as internal names. */
    @SuppressWarnings("unchecked")
    private static Set<String> targets() throws Exception {
        try (InputStream in = CreateHeightAuditTest.class.getClassLoader()
                .getResourceAsStream("io/earthplatform/minecraft/cubic/compat/create/mixin/CreateHeightTargetsMixin.class")) {
            assertNotNull(in);
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, 0);
            for (AnnotationNode annotation : node.invisibleAnnotations)
                if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;"))
                    for (int i = 0; i < annotation.values.size(); i += 2)
                        if ("targets".equals(annotation.values.get(i)))
                            return ((List<String>) annotation.values.get(i + 1)).stream().map(t -> t.replace('.', '/')).collect(Collectors.toSet());
        }
        throw new AssertionError("CreateHeightTargetsMixin names no targets");
    }
}

package io.earthplatform.minecraft;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A mixin that overrides an interface's default method on a class must not call {@code Interface.super}.
 * Mixin 0.8.5 (Forge 47) moves that call onto the target class as an interface call, which the JVM
 * rejects the first time it runs ({@code IncompatibleClassChangeError: ... must be Methodref constant}).
 * Such a mixin writes out the default's own body instead.
 */
class MixinSuperCallTest {
    @Test void noMixinCallsAnInterfaceDefaultThroughSuper() throws Exception {
        Path root = Path.of(MixinSuperCallTest.class.getClassLoader()
                .getResource("io/earthplatform/minecraft/cubic/mixin/CubicLevelReaderMixin.class").toURI())
                .getParent().getParent().getParent().getParent().getParent().getParent();
        List<String> found = new ArrayList<>();
        int mixins = 0;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                ClassNode node = new ClassNode();
                try (InputStream in = Files.newInputStream(file)) { new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES); }
                if (!isMixin(node)) continue;
                mixins++;
                for (MethodNode method : node.methods)
                    for (AbstractInsnNode insn : method.instructions)
                        if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESPECIAL && call.itf)
                            found.add(node.name + "." + method.name + " calls " + call.owner + ".super." + call.name);
            }
        }
        assertTrue(mixins > 100, "found the mixin classes under " + root + " (" + mixins + ")");
        assertEquals(List.of(), found);
    }

    private static boolean isMixin(ClassNode node) {
        if (node.invisibleAnnotations == null) return false;
        for (AnnotationNode annotation : node.invisibleAnnotations)
            if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) return true;
        return false;
    }
}

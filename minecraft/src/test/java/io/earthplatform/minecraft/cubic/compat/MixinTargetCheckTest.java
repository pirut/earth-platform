package io.earthplatform.minecraft.cubic.compat;

import java.io.InputStream;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Another mod's update must cost one compatibility fix, never the game (#270: a {@code @Shadow}
 * field that lives on the target's superclass stopped the game whenever a storm started).
 */
class MixinTargetCheckTest {
    private static final String LEVEL = "Lnet/minecraft/world/level/Level;";
    private static final String BLOCK_POS = "Lnet/minecraft/core/BlockPos;";

    private static ClassNode mixin(String simpleName) throws Exception {
        String path = "io/earthplatform/minecraft/cubic/mixin/compat/" + simpleName + ".class";
        try (InputStream in = MixinTargetCheckTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, path);
            ClassNode node = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(node, 0);
            return node;
        }
    }

    private static ClassNode target(String name, Consumer<ClassNode> members) {
        ClassNode node = new ClassNode();
        node.name = name;
        node.superName = "java/lang/Object";
        members.accept(node);
        return node;
    }

    private static MethodNode method(int access, String name, String desc) {
        MethodNode method = new MethodNode(access, name, desc, null, null);
        method.instructions.add(new InsnNode(Opcodes.RETURN));
        return method;
    }

    /** Supercell.changeY as PM Weather ships it: the constant 69.0 the mixin replaces. */
    private static MethodNode changeY(double constant) {
        MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC, "changeY", "(" + BLOCK_POS + ")V", null, null);
        method.instructions.add(new LdcInsnNode(constant));
        method.instructions.add(new InsnNode(Opcodes.POP2));
        method.instructions.add(new InsnNode(Opcodes.RETURN));
        return method;
    }

    @Test void shadowFieldMustBeOnTheTargetItself() throws Exception {
        ClassNode stormMixin = mixin("PMWeatherStormPosMixin");
        ClassNode storm = target("dev/protomanly/pmweather/weather/Storm", node -> {
            node.fields.add(new FieldNode(Opcodes.ACC_PUBLIC, "level", LEVEL, null, null));
            node.methods.add(method(Opcodes.ACC_PUBLIC, "getBlockPos", "()" + BLOCK_POS));
        });
        assertNull(MixinTargetCheck.problem(stormMixin, storm, 1));

        ClassNode moved = target("dev/protomanly/pmweather/weather/Storm", node ->
                node.methods.add(method(Opcodes.ACC_PUBLIC, "getBlockPos", "()" + BLOCK_POS)));
        String problem = MixinTargetCheck.problem(stormMixin, moved, 1);
        assertNotNull(problem, "A @Shadow field the target does not declare stops the game unless the mixin is left out");
        assertTrue(problem.contains("level"), problem);

        ClassNode retyped = target("dev/protomanly/pmweather/weather/Storm", node -> {
            node.fields.add(new FieldNode(Opcodes.ACC_PUBLIC, "level", "Lnet/minecraft/server/level/ServerLevel;", null, null));
            node.methods.add(method(Opcodes.ACC_PUBLIC, "getBlockPos", "()" + BLOCK_POS));
        });
        assertNotNull(MixinTargetCheck.problem(stormMixin, retyped, 1));

        ClassNode nowStatic = target("dev/protomanly/pmweather/weather/Storm", node -> {
            node.fields.add(new FieldNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "level", LEVEL, null, null));
            node.methods.add(method(Opcodes.ACC_PUBLIC, "getBlockPos", "()" + BLOCK_POS));
        });
        assertNotNull(MixinTargetCheck.problem(stormMixin, nowStatic, 1));
    }

    /** The mixin whose shadowed {@code level} was Storm's field, not Supercell's, in every PM Weather version (#270). */
    @Test void supercellMixinFitsAClassWithoutALevelField() throws Exception {
        ClassNode supercell = target("dev/protomanly/pmweather/weather/storms/Supercell", node -> node.methods.add(changeY(69.0)));
        assertNull(MixinTargetCheck.problem(mixin("PMWeatherSupercellMixin"), supercell, 1));
    }

    @Test void optionalInjectorsMayMissButRequiredOnesMayNot() throws Exception {
        ClassNode supercellMixin = mixin("PMWeatherSupercellMixin"); // require = 0
        ClassNode renamed = target("dev/protomanly/pmweather/weather/storms/Supercell", node -> node.methods.add(method(Opcodes.ACC_PUBLIC, "setY", "(" + BLOCK_POS + ")V")));
        assertNull(MixinTargetCheck.problem(supercellMixin, renamed, 1), "require = 0 on a missing method is Mixin's to skip");
        ClassNode otherConstant = target("dev/protomanly/pmweather/weather/storms/Supercell", node -> node.methods.add(changeY(70.0)));
        assertNull(MixinTargetCheck.problem(supercellMixin, otherConstant, 1));

        // The same handler without its own require falls back to the config's default of 1.
        for (MethodNode handler : supercellMixin.methods)
            if (handler.visibleAnnotations != null)
                for (var annotation : handler.visibleAnnotations) {
                    int at = annotation.values == null ? -1 : annotation.values.indexOf("require");
                    if (at >= 0) {
                        annotation.values.remove(at + 1);
                        annotation.values.remove(at);
                    }
                }
        assertNotNull(MixinTargetCheck.problem(supercellMixin, renamed, 1));
        assertNotNull(MixinTargetCheck.problem(supercellMixin, otherConstant, 1));
        assertNull(MixinTargetCheck.problem(supercellMixin, renamed, 0));
        ClassNode same = target("dev/protomanly/pmweather/weather/storms/Supercell", node -> node.methods.add(changeY(69.0)));
        assertNull(MixinTargetCheck.problem(supercellMixin, same, 1));
    }

    @Test void handlerMustMatchStaticTargets() throws Exception {
        ClassNode supercellMixin = mixin("PMWeatherSupercellMixin");
        ClassNode becameStatic = target("dev/protomanly/pmweather/weather/storms/Supercell", node -> {
            MethodNode method = changeY(69.0);
            method.access |= Opcodes.ACC_STATIC;
            node.methods.add(method);
        });
        assertNotNull(MixinTargetCheck.problem(supercellMixin, becameStatic, 1), "An instance handler in a static method fails even with require = 0");
    }

    @Test void wrappedCallsAreLookedForInTheNamedMethod() throws Exception {
        ClassNode bounds = mixin("PMWeatherStormBoundsMixin"); // every injector has require = 0
        ClassNode storm = target("dev/protomanly/pmweather/weather/Storm", node -> {
            MethodNode move = new MethodNode(Opcodes.ACC_PUBLIC, "move", "()V", null, null);
            move.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/world/level/Level", "getMaxBuildHeight", "()I"));
            move.instructions.add(new InsnNode(Opcodes.RETURN));
            node.methods.add(move);
        });
        assertNull(MixinTargetCheck.problem(bounds, storm, 1));
        assertNull(MixinTargetCheck.problem(bounds, target("dev/protomanly/pmweather/weather/Storm", node -> {}), 1));
    }
}

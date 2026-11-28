package io.earthplatform.minecraft.cubic.compat.create;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicVerifier;
import static org.junit.jupiter.api.Assertions.*;

/** The Create height rewrite: what the helpers answer, which calls change, and that the result runs. */
class CreateHeightMixinsTest {
    private static final String LEVEL = "net/minecraft/world/level/Level";
    private static final String ACCESSOR = "net/minecraft/world/level/LevelAccessor";
    private static final String HEIGHT = "net/minecraft/world/level/LevelHeightAccessor";
    private static final String CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
    private static final String POS = "net/minecraft/core/BlockPos";

    /** A vanilla-sized level that is not cubic: Y -64 to 319. */
    private static class Flat implements LevelHeightAccessor {
        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }
    }

    /** A level with cubes on a 16-block carrier, as the Earth dimension is. */
    private static final class Cubic extends Flat implements CubicLevel {
        private final CubeWorld cubes = new CubeWorld(null) {
            @Override protected int baselineTop(int x, int z) { return 0; }
            @Override public void blockChanged(BlockPos pos) {}
        };
        @Override public int getHeight() { return 16; }
        @Override public int getMinBuildHeight() { return 0; }
        @Override public @Nullable CubeWorld earthplatform$cubes() { return cubes; }
        @Override public void earthplatform$setCubes(@Nullable CubeWorld cubes) {}
        @Override public void earthplatform$keepInChunks(int minX, int minZ, int maxX, int maxZ) {}
        @Override public boolean earthplatform$keptInChunks(int chunkX, int chunkZ) { return false; }
    }

    @Test void helpersGiveCubicLevelsTheCubesRangeAndKeepOtherAnswers() {
        Flat flat = new Flat();
        assertEquals(-64, CreateHeights.minBuildHeight(flat, flat.getMinBuildHeight()));
        assertEquals(320, CreateHeights.maxBuildHeight(flat, flat.getMaxBuildHeight()));
        assertEquals(384, CreateHeights.height(flat, flat.getHeight()));
        assertTrue(CreateHeights.isOutsideBuildHeight(flat, 320, flat.isOutsideBuildHeight(320)));
        assertFalse(CreateHeights.isOutsideBuildHeight(flat, new BlockPos(0, -64, 0), flat.isOutsideBuildHeight(-64)));

        Cubic cubic = new Cubic();
        assertEquals(CubeWorld.MIN_Y, CreateHeights.minBuildHeight(cubic, cubic.getMinBuildHeight()));
        assertEquals(CubeWorld.MAX_Y + 1, CreateHeights.maxBuildHeight(cubic, cubic.getMaxBuildHeight()));
        assertEquals(32768, CreateHeights.height(cubic, cubic.getHeight()));
        assertFalse(CreateHeights.isOutsideBuildHeight(cubic, 320, cubic.isOutsideBuildHeight(320)));
        assertFalse(CreateHeights.isOutsideBuildHeight(cubic, new BlockPos(0, -5000, 0), true));
        assertTrue(CreateHeights.isOutsideBuildHeight(cubic, CubeWorld.MAX_Y + 1, false));
        assertTrue(CreateHeights.isOutsideBuildHeight(cubic, new BlockPos(0, CubeWorld.MIN_Y - 1, 0), false));
        // The carrier itself still reports its own 16 blocks: only the rewritten calls change.
        assertEquals(16, cubic.getMaxBuildHeight());
    }

    @Test void rewritesLevelCallsAndLeavesChunksWrappersSkipsAndMergedCodeAlone() throws Exception {
        ClassNode target = node("com/simibubi/create/test/Synthetic");
        MethodNode level = method(target, "levelCalls", "(L" + LEVEL + ";L" + ACCESSOR + ";L" + POS + ";)I");
        call(level, 0, Opcodes.INVOKEVIRTUAL, LEVEL, "getMinBuildHeight", "()I");
        call(level, 0, Opcodes.INVOKEVIRTUAL, LEVEL, "getMaxBuildHeight", "()I");
        level.instructions.add(new InsnNode(Opcodes.IADD));
        call(level, 1, Opcodes.INVOKEINTERFACE, ACCESSOR, "getHeight", "()I");
        level.instructions.add(new InsnNode(Opcodes.IADD));
        level.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        level.instructions.add(new VarInsnNode(Opcodes.ALOAD, 2));
        MethodInsnNode original = new MethodInsnNode(Opcodes.INVOKEVIRTUAL, LEVEL, "isOutsideBuildHeight", "(L" + POS + ";)Z", false);
        level.instructions.add(original);
        level.instructions.add(new InsnNode(Opcodes.IADD));
        level.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
        level.instructions.add(new InsnNode(Opcodes.ICONST_5));
        level.instructions.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, ACCESSOR, "isOutsideBuildHeight", "(I)Z", true));
        level.instructions.add(new InsnNode(Opcodes.IADD));
        level.instructions.add(new InsnNode(Opcodes.IRETURN));

        MethodNode other = method(target, "otherOwners", "(L" + CHUNK + ";Lcom/simibubi/create/foundation/virtualWorld/VirtualRenderWorld;)I");
        call(other, 0, Opcodes.INVOKEVIRTUAL, CHUNK, "getMinBuildHeight", "()I");
        call(other, 1, Opcodes.INVOKEVIRTUAL, "com/simibubi/create/foundation/virtualWorld/VirtualRenderWorld", "getMaxBuildHeight", "()I");
        other.instructions.add(new InsnNode(Opcodes.IADD));
        call(other, 0, Opcodes.INVOKEVIRTUAL, CHUNK, "getSectionsCount", "()I");
        other.instructions.add(new InsnNode(Opcodes.IADD));
        other.instructions.add(new InsnNode(Opcodes.IRETURN));

        MethodNode merged = method(target, "handler$abc$othermod$wrap", "(L" + LEVEL + ";)I");
        merged.visibleAnnotations = new ArrayList<>(List.of(new AnnotationNode("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;")));
        call(merged, 0, Opcodes.INVOKEVIRTUAL, LEVEL, "getMinBuildHeight", "()I");
        merged.instructions.add(new InsnNode(Opcodes.IRETURN));

        level.maxStack = 3;
        level.maxLocals = 3;
        assertEquals(5, CreateHeightMixins.rewrite(target));
        assertEquals(List.of("getMinBuildHeight", "minBuildHeight", "getMaxBuildHeight", "maxBuildHeight", "getHeight", "height",
                "isOutsideBuildHeight", "isOutsideBuildHeight", "isOutsideBuildHeight", "isOutsideBuildHeight"), calls(level));
        assertTrue(level.instructions.contains(original), "the original call stays for other mods' late injectors to find");
        assertEquals(Opcodes.INVOKEVIRTUAL, original.getOpcode());
        assertEquals(LEVEL, original.owner);
        assertEquals("(L" + HEIGHT + ";L" + POS + ";Z)Z", ((MethodInsnNode) original.getNext()).desc);
        assertEquals(Opcodes.DUP2, original.getPrevious().getOpcode());
        assertEquals(List.of("getMinBuildHeight", "getMaxBuildHeight", "getSectionsCount"), calls(other));
        assertEquals(List.of("getMinBuildHeight"), calls(merged));
        new Analyzer<>(new BasicVerifier()).analyze(target.name, level);

        assertEquals(0, CreateHeightMixins.rewrite(target), "a second pass changes nothing");
        assertEquals(10, calls(level).size());
    }

    @Test void skipListKeepsTheCarrierAnswer() {
        ClassNode target = node("com/simibubi/create/compat/trainmap/TrainMapManager");
        MethodNode skipped = method(target, "mapYtoAlpha", "(L" + LEVEL + ";)I");
        call(skipped, 0, Opcodes.INVOKEVIRTUAL, LEVEL, "getMinBuildHeight", "()I");
        skipped.instructions.add(new InsnNode(Opcodes.IRETURN));
        MethodNode kept = method(target, "elsewhere", "(L" + LEVEL + ";)I");
        call(kept, 0, Opcodes.INVOKEVIRTUAL, LEVEL, "getMinBuildHeight", "()I");
        kept.instructions.add(new InsnNode(Opcodes.IRETURN));

        assertEquals(1, CreateHeightMixins.rewrite(target));
        assertEquals(List.of("getMinBuildHeight"), calls(skipped));
        assertEquals(List.of("getMinBuildHeight", "minBuildHeight"), calls(kept));
    }

    @Test void rewrittenBytecodeRunsAndAnswersPerLevel() throws Exception {
        ClassNode target = node("com/simibubi/create/test/Runnable");
        MethodNode bottom = method(target, "bottom", "(L" + HEIGHT + ";)I");
        call(bottom, 0, Opcodes.INVOKEINTERFACE, HEIGHT, "getMinBuildHeight", "()I");
        bottom.instructions.add(new InsnNode(Opcodes.IRETURN));
        MethodNode top = method(target, "top", "(L" + HEIGHT + ";)I");
        call(top, 0, Opcodes.INVOKEINTERFACE, HEIGHT, "getMaxBuildHeight", "()I");
        top.instructions.add(new InsnNode(Opcodes.IRETURN));
        MethodNode outside = method(target, "outside", "(L" + HEIGHT + ";L" + POS + ";)Z");
        outside.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        outside.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
        outside.instructions.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, HEIGHT, "isOutsideBuildHeight", "(L" + POS + ";)Z", true));
        outside.instructions.add(new InsnNode(Opcodes.IRETURN));
        assertEquals(3, CreateHeightMixins.rewrite(target));

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        target.accept(writer);
        byte[] bytes = writer.toByteArray();
        Class<?> loaded = new ClassLoader(getClass().getClassLoader()) {
            Class<?> define() { return defineClass(target.name.replace('/', '.'), bytes, 0, bytes.length); }
        }.define();
        Method b = loaded.getMethod("bottom", LevelHeightAccessor.class);
        Method t = loaded.getMethod("top", LevelHeightAccessor.class);
        Method o = loaded.getMethod("outside", LevelHeightAccessor.class, BlockPos.class);

        Flat flat = new Flat();
        assertEquals(-64, b.invoke(null, flat));
        assertEquals(320, t.invoke(null, flat));
        assertEquals(true, o.invoke(null, flat, new BlockPos(0, 400, 0)));
        Cubic cubic = new Cubic();
        assertEquals(CubeWorld.MIN_Y, b.invoke(null, cubic));
        assertEquals(CubeWorld.MAX_Y + 1, t.invoke(null, cubic));
        assertEquals(false, o.invoke(null, cubic, new BlockPos(0, 400, 0)));
        assertEquals(false, o.invoke(null, cubic, new BlockPos(0, -400, 0)));
    }

    private static ClassNode node(String name) {
        ClassNode target = new ClassNode();
        target.version = Opcodes.V21;
        target.access = Opcodes.ACC_PUBLIC;
        target.name = name;
        target.superName = "java/lang/Object";
        return target;
    }

    private static MethodNode method(ClassNode target, String name, String desc) {
        MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, desc, null, null);
        target.methods.add(method);
        return method;
    }

    private static void call(MethodNode method, int local, int opcode, String owner, String name, String desc) {
        method.instructions.add(new VarInsnNode(Opcodes.ALOAD, local));
        method.instructions.add(new MethodInsnNode(opcode, owner, name, desc, opcode == Opcodes.INVOKEINTERFACE));
    }

    private static List<String> calls(MethodNode method) {
        List<String> names = new ArrayList<>();
        for (AbstractInsnNode insn : method.instructions) if (insn instanceof MethodInsnNode call) names.add(call.name);
        return names;
    }
}

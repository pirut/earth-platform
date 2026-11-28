package io.earthplatform.minecraft.cubic.net;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.InputStream;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;

/** Run the compiled HEAD hooks on the real 1.20.1 instance buffer methods without a game launch. */
class BlockPosWireTest {
    @Test void tallPositionsRoundTripAndOrdinaryPositionsKeepTheirVanillaBytes() throws Exception {
        Class<?> bufferClass = patchedBuffer();
        for (int y : new int[] {Integer.MIN_VALUE, -9000, -2048, -2047, 0, 2047, 2048, 3832, Integer.MAX_VALUE}) {
            ByteBuf bytes = Unpooled.buffer();
            try {
                Object buffer = bufferClass.getConstructor(ByteBuf.class).newInstance(bytes);
                BlockPos pos = new BlockPos(12214958, y, -3332340);
                bufferClass.getMethod("writeBlockPos", BlockPos.class).invoke(buffer, pos);
                assertEquals(y > -2048 && y <= 2047 ? 8 : 12, bytes.readableBytes());
                if (bytes.readableBytes() == 8) assertEquals(pos.asLong(), bytes.getLong(0));
                assertEquals(pos, bufferClass.getMethod("readBlockPos").invoke(buffer));
                assertEquals(0, bytes.readableBytes());
            } finally { bytes.release(); }
        }
    }

    private static Class<?> patchedBuffer() throws Exception {
        String owner = "net/minecraft/network/FriendlyByteBuf";
        String mixin = "io/earthplatform/minecraft/cubic/mixin/CubicBlockPosWireMixin";
        ClassNode target = read(owner), hooks = read(mixin);
        String callback = "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
        for (MethodNode method : target.methods) {
            boolean write = method.name.equals("writeBlockPos") && method.desc.equals("(Lnet/minecraft/core/BlockPos;)L" + owner + ";");
            boolean read = method.name.equals("readBlockPos") && method.desc.equals("()Lnet/minecraft/core/BlockPos;");
            if (!write && !read) continue;
            MethodNode hook = hooks.methods.stream().filter(h -> h.name.equals(write ? "earthplatform$writeTall" : "earthplatform$readTall")).findFirst().orElseThrow();
            int local = method.maxLocals;
            InsnList prefix = new InsnList();
            prefix.add(new TypeInsnNode(Opcodes.NEW, callback)); prefix.add(new InsnNode(Opcodes.DUP));
            prefix.add(new LdcInsnNode(method.name)); prefix.add(new InsnNode(Opcodes.ICONST_1));
            prefix.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, callback, "<init>", "(Ljava/lang/String;Z)V", false));
            prefix.add(new VarInsnNode(Opcodes.ASTORE, local)); prefix.add(new VarInsnNode(Opcodes.ALOAD, 0));
            if (write) prefix.add(new VarInsnNode(Opcodes.ALOAD, 1));
            prefix.add(new VarInsnNode(Opcodes.ALOAD, local));
            prefix.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, owner, hook.name, hook.desc, false));
            prefix.add(new VarInsnNode(Opcodes.ALOAD, local));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, callback, "isCancelled", "()Z", false));
            LabelNode vanilla = new LabelNode(); prefix.add(new JumpInsnNode(Opcodes.IFEQ, vanilla));
            prefix.add(new VarInsnNode(Opcodes.ALOAD, local));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, callback, "getReturnValue", "()Ljava/lang/Object;", false));
            prefix.add(new TypeInsnNode(Opcodes.CHECKCAST, write ? owner : "net/minecraft/core/BlockPos"));
            prefix.add(new InsnNode(Opcodes.ARETURN)); prefix.add(vanilla);
            method.instructions.insert(prefix); method.maxLocals++;
        }
        for (MethodNode method : hooks.methods) if (method.name.startsWith("earthplatform$")) {
            MethodNode copy = new MethodNode(method.access, method.name, method.desc, method.signature, null);
            method.accept(new MethodRemapper(copy, new SimpleRemapper(mixin, owner)));
            target.methods.add(copy);
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        target.accept(writer); byte[] bytes = writer.toByteArray();
        return new ClassLoader(BlockPosWireTest.class.getClassLoader()) {
            Class<?> define() { return defineClass(owner.replace('/', '.'), bytes, 0, bytes.length); }
        }.define();
    }

    private static ClassNode read(String name) throws Exception {
        try (InputStream input = BlockPosWireTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
            assertNotNull(input, name); ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, 0); return node;
        }
    }
}

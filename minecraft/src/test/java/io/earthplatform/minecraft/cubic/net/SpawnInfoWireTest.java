package io.earthplatform.minecraft.cubic.net;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import java.io.InputStream;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;

/** Exercise the real 1.20.1 packet writers with the mixins' compiled FIELD redirects.
 * Plain JUnit has no game Mixin environment; the tiny loader applies just those redirects. */
class SpawnInfoWireTest {
    private static ResourceKey<Level> CUBIC;

    @BeforeAll static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        CUBIC = ResourceKey.create(Registries.DIMENSION, new ResourceLocation("earthplatform", "cubic"));
    }

    @Test void loginAndRespawnKeepVanillaDeathLayout() throws Exception {
        for (int y : new int[] {-9000, -2048, -2047, 156, 2047, 3832}) {
            BlockPos death = new BlockPos(12214958, y, -3332340);
            BlockPos expected = new BlockPos(death.getX(), Math.max(-2047, Math.min(2047, y)), death.getZ());
            var location = Optional.of(GlobalPos.of(CUBIC, death));
            Object[] loginArgs = {1, false, GameType.SURVIVAL, null, Set.of(CUBIC), RegistryAccess.EMPTY,
                    BuiltinDimensionTypes.OVERWORLD, CUBIC, 42L, 20, 8, 8, false, true, false, true, location, 17};
            Object[] respawnArgs = {BuiltinDimensionTypes.OVERWORLD, CUBIC, 42L, GameType.SURVIVAL, null, false, true, (byte) 3, location, 17};
            check(ClientboundLoginPacket.class, "CubicSpawnInfoWireMixin", loginArgs, expected, true);
            check(ClientboundRespawnPacket.class, "CubicRespawnInfoWireMixin", respawnArgs, expected, false);
        }
    }

    private static void check(Class<?> packet, String mixin, Object[] args, BlockPos expected, boolean login) throws Exception {
        Class<?> patched = redirected(packet, mixin);
        var constructor = java.util.Arrays.stream(patched.getConstructors()).filter(c -> c.getParameterCount() == args.length).findFirst().orElseThrow();
        Object instance = constructor.newInstance(args);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            patched.getMethod("write", FriendlyByteBuf.class).invoke(instance, buffer);
            // Vanilla's own packet reader must consume every byte, including the field after death.
            if (login) {
                ClientboundLoginPacket back = new ClientboundLoginPacket(buffer);
                assertEquals(expected, back.lastDeathLocation().orElseThrow().pos());
                assertEquals(17, back.portalCooldown());
            } else {
                ClientboundRespawnPacket back = new ClientboundRespawnPacket(buffer);
                assertEquals(expected, back.getLastDeathLocation().orElseThrow().pos());
                assertEquals(17, back.getPortalCooldown());
            }
            assertEquals(0, buffer.readableBytes(), "bytes past the vanilla packet layout");
        } finally { buffer.release(); }
    }

    private static Class<?> redirected(Class<?> packet, String mixinName) throws Exception {
        String owner = packet.getName().replace('.', '/');
        String mixin = "io/earthplatform/minecraft/cubic/mixin/" + mixinName;
        ClassNode target = read(owner), hooks = read(mixin);
        String fieldTarget = "L" + owner + ";lastDeathLocation:Ljava/util/Optional;";
        MethodNode redirect = hooks.methods.stream().filter(m -> m.name.equals("earthplatform$vanillaDeath")).findFirst().orElseThrow();
        AnnotationNode annotation = redirect.visibleAnnotations.stream().filter(a -> a.desc.endsWith("/Redirect;")).findFirst().orElseThrow();
        AnnotationNode at = (AnnotationNode) annotation.values.get(annotation.values.indexOf("at") + 1);
        assertEquals(fieldTarget, at.values.get(at.values.indexOf("target") + 1));
        int replaced = 0;
        for (MethodNode method : target.methods) if (method.name.equals("write")) {
            // Mixin 0.8.5 (Forge 47) refuses a static handler for an instance target: "'static' modifier of
            // handler method does not match target". Fabric's newer Mixin let one through.
            assertEquals(method.access & Opcodes.ACC_STATIC, redirect.access & Opcodes.ACC_STATIC,
                    mixinName + ": the handler must be static exactly when " + owner + ".write is");
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (instruction instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD
                        && field.owner.equals(owner) && field.name.equals("lastDeathLocation")) {
                    // As Mixin applies an instance redirect: the packet stays on the stack as the handler's argument.
                    InsnList call = new InsnList();
                    call.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    call.add(new InsnNode(Opcodes.SWAP));
                    call.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, owner, redirect.name, redirect.desc, false));
                    method.instructions.insertBefore(field, call);
                    method.instructions.remove(field);
                    method.maxStack++;
                    replaced++;
                }
            }
        }
        assertEquals(1, replaced, "exactly one death field read in the real packet writer");
        for (MethodNode method : hooks.methods) if (method.name.startsWith("earthplatform$")) {
            MethodNode copy = new MethodNode(method.access, method.name, method.desc, method.signature, null);
            method.accept(new MethodRemapper(copy, new SimpleRemapper(mixin, owner)));
            target.methods.add(copy);
        }
        ClassWriter writer = new ClassWriter(0);
        target.accept(writer);
        byte[] bytes = writer.toByteArray();
        return new ClassLoader(packet.getClassLoader()) {
            Class<?> define() { return defineClass(packet.getName(), bytes, 0, bytes.length); }
        }.define();
    }

    private static ClassNode read(String name) throws Exception {
        try (InputStream input = SpawnInfoWireTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
            assertNotNull(input, name);
            ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, 0);
            return node;
        }
    }
}

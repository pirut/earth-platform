package io.earthplatform.minecraft.cubic.compat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import static org.junit.jupiter.api.Assertions.*;

class CreateSchematicHeightCompatTest {

    @Test void mixinsJsonRegistersCreateSchematicMixinsAndOptionalMixinsGatesThem() throws Exception {
        OptionalMixins plugin = new OptionalMixins();
        assertFalse(plugin.shouldApplyMixin(
                "net.createmod.catnip.levelWrappers.WrappedLevel",
                "io.earthplatform.minecraft.cubic.mixin.compat.CreateSchematicLevelMixin"),
                "CreateSchematicLevelMixin must not apply when Catnip/Ponder is absent");
        assertFalse(plugin.shouldApplyMixin(
                "com.simibubi.create.foundation.utility.BlockHelper",
                "io.earthplatform.minecraft.cubic.mixin.compat.CreateSchematicRailMixin"),
                "CreateSchematicRailMixin must not apply when Create is absent");
        assertTrue(plugin.shouldApplyMixin(
                "net.minecraft.world.level.LevelReader",
                "io.earthplatform.minecraft.cubic.mixin.compat.SableCarrierHeightMixin"),
                "SableCarrierHeightMixin targets vanilla LevelReader and must apply");

        try (InputStream in = getClass().getClassLoader().getResourceAsStream("earthplatform.cubic.mixins.json")) {
            assertNotNull(in, "earthplatform.cubic.mixins.json");
            JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            Set<String> common = strings(root.getAsJsonArray("mixins"));
            assertTrue(common.contains("compat.CreateSchematicLevelMixin"), "Missing compat.CreateSchematicLevelMixin");
            assertTrue(common.contains("compat.CreateSchematicRailMixin"), "Missing compat.CreateSchematicRailMixin");
            assertTrue(common.contains("compat.SableCarrierHeightMixin"), "Missing compat.SableCarrierHeightMixin");
        }
    }

    @Test void verifyAllMixinBytecodeTargetsAgainstCreateAndPonderJarsIfPresent() throws Exception {
        Path createJar = findCreateJar();
        Assumptions.assumeTrue(createJar != null, "CREATE_JAR not set or missing; skipping ASM target check");

        try (ZipFile createZip = new ZipFile(createJar.toFile())) {
            // 1. Create BlockHelper.placeRailWithoutUpdate (exact signature & chunk-section access)
            ClassNode blockHelper = readClass(createZip, "com/simibubi/create/foundation/utility/BlockHelper");
            MethodNode placeRail = assertHasMethod(blockHelper, "placeRailWithoutUpdate",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V");
            assertTrue((placeRail.access & Opcodes.ACC_STATIC) != 0, "placeRailWithoutUpdate must be static");
            assertHasInvoke(placeRail, "net/minecraft/world/level/chunk/LevelChunk", "getSectionIndex", "(I)I", 1);
            assertHasInvoke(placeRail, "net/minecraft/world/level/chunk/LevelChunk", "getSection",
                    "(I)Lnet/minecraft/world/level/chunk/LevelChunkSection;", 1);

            MethodNode placeSchematicBlock = assertHasMethod(blockHelper, "placeSchematicBlock",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/nbt/CompoundTag;)V");
            assertHasInvoke(placeSchematicBlock, "com/simibubi/create/foundation/utility/BlockHelper", "placeRailWithoutUpdate",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V", 1);

            // 2. ContraptionWorld overrides getMinBuildHeight and getHeight directly so it keeps its own bounds
            ClassNode contraptionWorld = readClass(createZip, "com/simibubi/create/content/contraptions/ContraptionWorld");
            assertEquals("net/createmod/catnip/levelWrappers/WrappedLevel", contraptionWorld.superName);
            assertHasMethod(contraptionWorld, "getMinBuildHeight", "()I");
            assertHasMethod(contraptionWorld, "getHeight", "()I");

            // The other WrappedLevel subclasses Create builds are not SchematicLevels and must keep the carrier height.
            for (String other : new String[]{
                    "com/simibubi/create/content/kinetics/drill/CobbleGenLevel",
                    "com/simibubi/create/content/kinetics/deployer/DeployerHandler$ItemUseWorld",
                    "com/simibubi/create/content/contraptions/wrench/NonVisualizationLevel"}) {
                assertEquals("net/createmod/catnip/levelWrappers/WrappedLevel", readClass(createZip, other).superName, other);
            }

            // Schematic paths construct a plain SchematicLevel, which the exact-class check relies on.
            MethodNode printerInit = assertHasMethod(readClass(createZip, "com/simibubi/create/content/schematics/SchematicPrinter"),
                    "loadSchematic", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Z)V");
            assertTrue(newsClass(printerInit, "net/createmod/catnip/levelWrappers/SchematicLevel"),
                    "SchematicPrinter.loadSchematic must build a plain SchematicLevel");

            // 3. Embedded jar-in-jar Ponder/Catnip WrappedLevel & SchematicLevel
            byte[] ponderJarBytes = readEmbeddedJar(createZip, "META-INF/jarjar/ponder-");
            assertNotNull(ponderJarBytes, "Expected embedded Ponder jar in " + createJar);

            ClassNode wrappedLevel = readClassFromJarBytes(ponderJarBytes, "net/createmod/catnip/levelWrappers/WrappedLevel");
            assertHasField(wrappedLevel, "level", "Lnet/minecraft/world/level/Level;");
            assertNull(findMethod(wrappedLevel, "getMinBuildHeight", "()I"),
                    "WrappedLevel must inherit getMinBuildHeight() from LevelReader");
            assertNull(findMethod(wrappedLevel, "getHeight", "()I"),
                    "WrappedLevel must inherit getHeight() from LevelReader");

            MethodNode getMaxBuildHeight = assertHasMethod(wrappedLevel, "getMaxBuildHeight", "()I");
            assertHasInvoke(getMaxBuildHeight, "net/createmod/catnip/levelWrappers/WrappedLevel", "getMinBuildHeight", "()I", 1);
            assertHasInvoke(getMaxBuildHeight, "net/createmod/catnip/levelWrappers/WrappedLevel", "getHeight", "()I", 1);

            MethodNode isOutsideInt = assertHasMethod(wrappedLevel, "isOutsideBuildHeight", "(I)Z");
            assertHasInvoke(isOutsideInt, "net/createmod/catnip/levelWrappers/WrappedLevel", "getMinBuildHeight", "()I", 1);
            assertHasInvoke(isOutsideInt, "net/createmod/catnip/levelWrappers/WrappedLevel", "getMaxBuildHeight", "()I", 1);

            ClassNode schematicLevel = readClassFromJarBytes(ponderJarBytes, "net/createmod/catnip/levelWrappers/SchematicLevel");
            assertEquals("net/createmod/catnip/levelWrappers/WrappedLevel", schematicLevel.superName);
            assertNull(findMethod(schematicLevel, "getMinBuildHeight", "()I"),
                    "SchematicLevel must inherit getMinBuildHeight() from LevelReader");
            assertNull(findMethod(schematicLevel, "getHeight", "()I"),
                    "SchematicLevel must inherit getHeight() from LevelReader");
            MethodNode getBlockEntity = assertHasMethod(schematicLevel, "getBlockEntity",
                    "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/entity/BlockEntity;");
            assertHasInvoke(getBlockEntity, "net/createmod/catnip/levelWrappers/SchematicLevel", "isOutsideBuildHeight",
                    "(Lnet/minecraft/core/BlockPos;)Z", 1);

            // PonderLevel subclasses SchematicLevel and is deliberately excluded by the exact-class check.
            assertEquals("net/createmod/catnip/levelWrappers/SchematicLevel",
                    readClassFromJarBytes(ponderJarBytes, "net/createmod/ponder/api/level/PonderLevel").superName);
        }
    }

    private static Path findCreateJar() {
        String env = System.getenv("CREATE_JAR");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env);
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    private static Set<String> strings(JsonArray array) {
        Set<String> out = new HashSet<>();
        for (JsonElement el : array) out.add(el.getAsString());
        return out;
    }

    private static ClassNode readClass(ZipFile zip, String internalName) throws Exception {
        ZipEntry entry = zip.getEntry(internalName + ".class");
        assertNotNull(entry, "Missing class " + internalName);
        try (InputStream in = zip.getInputStream(entry)) {
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, 0);
            return node;
        }
    }

    private static byte[] readEmbeddedJar(ZipFile zip, String prefix) throws Exception {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.getName().startsWith(prefix) && entry.getName().endsWith(".jar")) {
                try (InputStream in = zip.getInputStream(entry)) {
                    return in.readAllBytes();
                }
            }
        }
        return null;
    }

    private static ClassNode readClassFromJarBytes(byte[] jarBytes, String internalName) throws Exception {
        String target = internalName + ".class";
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(jarBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.getName().equals(target)) {
                    ClassNode node = new ClassNode();
                    new ClassReader(zis.readAllBytes()).accept(node, 0);
                    return node;
                }
            }
        }
        fail("Missing embedded class " + internalName);
        return null;
    }

    private static boolean newsClass(MethodNode m, String internalName) {
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof TypeInsnNode t && t.getOpcode() == Opcodes.NEW && t.desc.equals(internalName)) return true;
        }
        return false;
    }

    private static void assertHasField(ClassNode cls, String name, String desc) {
        for (FieldNode f : cls.fields) {
            if (f.name.equals(name) && f.desc.equals(desc)) return;
        }
        fail("Missing field " + cls.name + "." + name + ":" + desc);
    }

    private static MethodNode findMethod(ClassNode cls, String name, String desc) {
        for (MethodNode m : cls.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) return m;
        }
        return null;
    }

    private static MethodNode assertHasMethod(ClassNode cls, String name, String desc) {
        MethodNode m = findMethod(cls, name, desc);
        assertNotNull(m, "Missing method " + cls.name + "." + name + desc);
        return m;
    }

    private static void assertHasInvoke(MethodNode m, String owner, String name, String desc, int expectedCount) {
        int count = 0;
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof MethodInsnNode mi && mi.owner.equals(owner) && mi.name.equals(name) && mi.desc.equals(desc)) {
                count++;
            }
        }
        assertEquals(expectedCount, count, "Invoke count mismatch in " + m.name + " for " + owner + "." + name + desc);
    }
}

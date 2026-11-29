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

/**
 * Create schematics above the carrier's Y 15 on Forge 1.20.1. The bytecode checks run against a real
 * Create Forge jar when {@code CREATE_JAR} names one; it ships in SRG names, which the SRG constants
 * below are, from Forge 1.20.1's {@code namedToIntermediate.tsrg}.
 */
class CreateSchematicHeightCompatTest {
    private static final String GET_MIN = "m_141937_", GET_MAX = "m_151558_", GET_HEIGHT = "m_141928_";
    private static final String OUTSIDE_Y = "m_151562_", OUTSIDE_POS = "m_151570_", GET_BLOCK_ENTITY = "m_7702_";
    private static final String SECTION_INDEX = "m_151564_", GET_SECTION = "m_183278_";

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
        assertFalse(plugin.shouldApplyMixin(
                "net.minecraft.world.level.Level",
                "io.earthplatform.minecraft.cubic.mixin.compat.CreateSchematicHeightMixin"),
                "CreateSchematicHeightMixin targets vanilla Level but must not apply when Catnip/Ponder is absent");
        assertFalse(plugin.shouldApplyMixin(
                "com.simibubi.create.content.equipment.potatoCannon.AllPotatoProjectileEntityHitActions$ChorusTeleport",
                "io.earthplatform.minecraft.cubic.mixin.compat.CreateChorusClampMixin"),
                "CreateChorusClampMixin must not apply when Create is absent");
        // On Forge the Create height rewrite replaces these two; they stay for Fabric.
        for (String fabricOnly : new String[]{"CreateBuildHeightMixin", "CreateContraptionMixin"})
            assertFalse(plugin.shouldApplyMixin("net.minecraft.world.level.Level", "io.earthplatform.minecraft.cubic.mixin.compat." + fabricOnly),
                    fabricOnly + " is Fabric-only");

        try (InputStream in = getClass().getClassLoader().getResourceAsStream("earthplatform.cubic.mixins.json")) {
            assertNotNull(in, "earthplatform.cubic.mixins.json");
            JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            Set<String> common = strings(root.getAsJsonArray("mixins"));
            assertTrue(common.contains("compat.CreateSchematicLevelMixin"), "Missing compat.CreateSchematicLevelMixin");
            assertTrue(common.contains("compat.CreateSchematicRailMixin"), "Missing compat.CreateSchematicRailMixin");
            assertTrue(common.contains("compat.CreateSchematicHeightMixin"), "Missing compat.CreateSchematicHeightMixin");
            assertTrue(common.contains("compat.CreateChorusClampMixin"), "Missing compat.CreateChorusClampMixin");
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
            assertTrue((placeRail.access & Opcodes.ACC_PRIVATE) != 0, "placeRailWithoutUpdate is private in Create 6.0.8 for 1.20.1");
            assertHasInvoke(placeRail, "net/minecraft/world/level/chunk/LevelChunk", SECTION_INDEX, "(I)I", 1);
            assertHasInvoke(placeRail, "net/minecraft/world/level/chunk/LevelChunk", GET_SECTION,
                    "(I)Lnet/minecraft/world/level/chunk/LevelChunkSection;", 1);

            MethodNode placeSchematicBlock = assertHasMethod(blockHelper, "placeSchematicBlock",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/nbt/CompoundTag;)V");
            assertHasInvoke(placeSchematicBlock, "com/simibubi/create/foundation/utility/BlockHelper", "placeRailWithoutUpdate",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V", 1);

            // 2. ContraptionWorld overrides getMinBuildHeight and getHeight directly so it keeps its own bounds
            ClassNode contraptionWorld = readClass(createZip, "com/simibubi/create/content/contraptions/ContraptionWorld");
            assertEquals("net/createmod/catnip/levelWrappers/WrappedLevel", contraptionWorld.superName);
            assertHasMethod(contraptionWorld, GET_MIN, "()I");
            assertHasMethod(contraptionWorld, GET_HEIGHT, "()I");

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

            // The chorus potato's one clamp (Mth.clamp, SRG m_14008_), which CreateChorusClampMixin wraps.
            MethodNode chorus = assertHasMethod(readClass(createZip, "com/simibubi/create/content/equipment/potatoCannon/AllPotatoProjectileEntityHitActions$ChorusTeleport"),
                    "execute", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/phys/EntityHitResult;"
                            + "Lcom/simibubi/create/api/equipment/potatoCannon/PotatoProjectileEntityHitAction$Type;)Z");
            assertHasInvoke(chorus, "net/minecraft/util/Mth", "m_14008_", "(DDD)D", 1);

            // 3. Embedded jar-in-jar Ponder/Catnip WrappedLevel & SchematicLevel
            byte[] ponderJarBytes = readEmbeddedJar(createZip, "meta-inf/jarjar/ponder-forge-1.20.1-");
            assertNotNull(ponderJarBytes, "Expected embedded Ponder jar in " + createJar);

            ClassNode wrappedLevel = readClassFromJarBytes(ponderJarBytes, "net/createmod/catnip/levelWrappers/WrappedLevel");
            assertHasField(wrappedLevel, "level", "Lnet/minecraft/world/level/Level;");
            assertEquals("net/minecraft/world/level/Level", wrappedLevel.superName);
            assertNull(findMethod(wrappedLevel, GET_MIN, "()I"),
                    "WrappedLevel must inherit getMinBuildHeight() from Level, where CreateSchematicHeightMixin overrides it");
            assertNull(findMethod(wrappedLevel, GET_HEIGHT, "()I"),
                    "WrappedLevel must inherit getHeight() from Level, where CreateSchematicHeightMixin overrides it");

            MethodNode getMaxBuildHeight = assertHasMethod(wrappedLevel, GET_MAX, "()I");
            assertHasInvoke(getMaxBuildHeight, "net/createmod/catnip/levelWrappers/WrappedLevel", GET_MIN, "()I", 1);
            assertHasInvoke(getMaxBuildHeight, "net/createmod/catnip/levelWrappers/WrappedLevel", GET_HEIGHT, "()I", 1);

            MethodNode isOutsideInt = assertHasMethod(wrappedLevel, OUTSIDE_Y, "(I)Z");
            assertHasInvoke(isOutsideInt, "net/createmod/catnip/levelWrappers/WrappedLevel", GET_MIN, "()I", 1);
            assertHasInvoke(isOutsideInt, "net/createmod/catnip/levelWrappers/WrappedLevel", GET_MAX, "()I", 1);

            ClassNode schematicLevel = readClassFromJarBytes(ponderJarBytes, "net/createmod/catnip/levelWrappers/SchematicLevel");
            assertEquals("net/createmod/catnip/levelWrappers/WrappedLevel", schematicLevel.superName);
            assertNull(findMethod(schematicLevel, GET_MIN, "()I"),
                    "SchematicLevel must inherit getMinBuildHeight() from Level");
            assertNull(findMethod(schematicLevel, GET_HEIGHT, "()I"),
                    "SchematicLevel must inherit getHeight() from Level");
            MethodNode getBlockEntity = assertHasMethod(schematicLevel, GET_BLOCK_ENTITY,
                    "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/entity/BlockEntity;");
            assertHasInvoke(getBlockEntity, "net/createmod/catnip/levelWrappers/SchematicLevel", OUTSIDE_POS,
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
            if (entry.getName().toLowerCase(java.util.Locale.ROOT).startsWith(prefix) && entry.getName().endsWith(".jar")) {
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

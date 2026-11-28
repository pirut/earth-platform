package io.earthplatform.minecraft.cubic.compat.create;

import io.earthplatform.minecraft.platform.Loader;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * One rewrite for every place Create bounds gameplay by the level's build height, instead of a
 * mixin per call. The classes come from an audit of Create 6.0.10 and are listed in
 * {@code CreateHeightTargetsMixin}; after the mixins apply, every call there to a level's
 * {@code getMinBuildHeight}, {@code getMaxBuildHeight}, {@code getHeight} or
 * {@code isOutsideBuildHeight} has its answer passed through {@link CreateHeights}, which swaps in
 * the cubes' range in a cubic level and keeps the answer everywhere else.
 *
 * <p>The original call stays where it was: its receiver (and argument) are duplicated before it, and
 * the helper runs after it. Other mods' {@code @WrapOperation}s are applied late, after this rewrite,
 * and {@code @Redirect}s look for the same instruction, so both still find and wrap it; in a cubic
 * level the helper has the last word, so wrapped and unwrapped calls give the same range.
 *
 * <p>Calls on chunks, Create's own wrapper levels and any other owner are left alone, and so are the
 * methods in {@link #SKIP}, which use the height as a scale or a carrier size rather than a bound.
 * Code other mods merge into these classes is left alone too. NeoForge only: the config is not
 * registered on Fabric, whose Create port has not been audited.
 */
public final class CreateHeightMixins implements IMixinConfigPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/CreateHeights");
    static final String BRIDGE = "io/earthplatform/minecraft/cubic/compat/create/CreateHeights";
    private static final String HEIGHT = "net/minecraft/world/level/LevelHeightAccessor";
    private static final String MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";

    /** Level types whose height calls are rewritten. Chunks share the methods but size sections by them. */
    static final Set<String> OWNERS = Set.of(
            "net/minecraft/world/level/Level",
            "net/minecraft/server/level/ServerLevel",
            "net/minecraft/client/multiplayer/ClientLevel",
            "net/minecraft/world/level/LevelAccessor",
            "net/minecraft/world/level/LevelReader",
            "net/minecraft/world/level/CommonLevelAccessor",
            "net/minecraft/world/level/ServerLevelAccessor",
            "net/minecraft/world/level/WorldGenLevel",
            "net/minecraft/world/level/BlockGetter",
            "net/minecraft/world/level/BlockAndTintGetter",
            "net/minecraft/world/level/LevelHeightAccessor");

    /** The calls rewritten, by name and descriptor: the {@link CreateHeights} method each answer passes through. */
    static final Map<String, String> CALLS = Map.of(
            "getMinBuildHeight()I", "minBuildHeight",
            "getMaxBuildHeight()I", "maxBuildHeight",
            "getHeight()I", "height",
            "isOutsideBuildHeight(I)Z", "isOutsideBuildHeight",
            "isOutsideBuildHeight(Lnet/minecraft/core/BlockPos;)Z", "isOutsideBuildHeight");

    /**
     * Audited calls that keep the carrier's answer, as class and method. The train map shades trains
     * by height from the bottom of the world, so the cubes' range would make every train opaque; ore
     * features generate carrier chunks; the block-and-tint wrappers report the level they wrap.
     */
    static final Map<String, Set<String>> SKIP = Map.of(
            "com/simibubi/create/compat/trainmap/TrainMapManager", Set.of("mapYtoAlpha"),
            "com/simibubi/create/infrastructure/worldgen/LayeredOreFeature", Set.of("place"),
            "com/simibubi/create/content/decoration/copycat/FilteredBlockAndTintGetter", Set.of("getHeight", "getMinBuildHeight"),
            "com/simibubi/create/foundation/utility/worldWrappers/WrappedBlockAndTintGetter", Set.of("getHeight", "getMinBuildHeight"));

    private static final AtomicInteger TOTAL = new AtomicInteger();
    private boolean create;

    @Override public void onLoad(String mixinPackage) { create = Loader.INSTANCE.hasMod("create"); }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return create; }

    @Override public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixinInfo) {
        if (!mixinClassName.endsWith(".CreateHeightTargetsMixin")) return;
        int count = rewrite(target);
        LOG.debug("Rewrote {} Create height calls in {} ({} so far)", count, targetClassName, TOTAL.addAndGet(count));
    }

    /** Rewrites the height calls in one class and returns how many it changed. */
    static int rewrite(ClassNode target) {
        Set<String> skipped = SKIP.getOrDefault(target.name, Set.of());
        int count = 0;
        for (MethodNode method : target.methods) {
            if (skipped.contains(method.name) || merged(method)) continue;
            int before = count;
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (!(insn instanceof MethodInsnNode call) || call.getOpcode() == Opcodes.INVOKESTATIC || call.getOpcode() == Opcodes.INVOKESPECIAL) continue;
                String bridge = CALLS.get(call.name + call.desc);
                if (bridge == null || !OWNERS.contains(call.owner) || rewritten(call)) continue;
                // level [arg] -> level [arg] level [arg] -> level [arg] answer -> answer
                int close = call.desc.indexOf(')');
                String arg = call.desc.substring(1, close), answer = call.desc.substring(close + 1);
                method.instructions.insertBefore(call, new InsnNode(arg.isEmpty() ? Opcodes.DUP : Opcodes.DUP2));
                MethodInsnNode helper = new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, bridge, "(L" + HEIGHT + ";" + arg + answer + ")" + answer, false);
                method.instructions.insert(call, helper);
                insn = helper;
                count++;
            }
            if (count > before) method.maxStack += 2;
        }
        return count;
    }

    /** A call already followed by its helper, so a second pass changes nothing. */
    private static boolean rewritten(MethodInsnNode call) {
        return call.getNext() instanceof MethodInsnNode next && next.getOpcode() == Opcodes.INVOKESTATIC && BRIDGE.equals(next.owner);
    }

    private static boolean merged(MethodNode method) {
        for (List<AnnotationNode> list : List.of(
                method.visibleAnnotations == null ? List.<AnnotationNode>of() : method.visibleAnnotations,
                method.invisibleAnnotations == null ? List.<AnnotationNode>of() : method.invisibleAnnotations))
            for (AnnotationNode annotation : list) if (MERGED.equals(annotation.desc)) return true;
        return false;
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixinInfo) {}
}

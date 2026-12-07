package io.earthplatform.minecraft.cubic.compat.create;

import io.earthplatform.minecraft.platform.Loader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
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
 * One rewrite for every place Create, or an add-on built on its contraptions, bounds gameplay by the
 * level's build height, instead of a mixin per call. The classes come from an audit of Create 6.0.10
 * and Create Big Cannons 5.11.7 and are listed in {@code CreateHeightTargetsMixin} and
 * {@code BigCannonsHeightTargetsMixin}; after the mixins apply, every call there to a level's
 * {@code getMinBuildHeight}, {@code getMaxBuildHeight}, {@code getHeight} or
 * {@code isOutsideBuildHeight} has its answer passed through {@link CreateHeights}, which swaps in
 * the cubes' range in a cubic level and keeps the answer everywhere else.
 *
 * <p>The original call stays where it was: its receiver (and argument) are duplicated before it, and
 * the helper runs after it. Other mods' late injectors, {@code @WrapOperation} and
 * {@code @ModifyExpressionValue}, are applied after this rewrite, still find the original call and
 * wrap it; in a cubic level the helper has the last word, so wrapped and unwrapped calls give the
 * same range. A plain {@code @Redirect} is not late: Mixin applies it before this rewrite and
 * replaces the call, so that site has nothing left to rewrite and keeps the redirect's answer.
 * {@link #AUDIT} lists how many calls each method should have, and a method with fewer logs a warning.
 *
 * <p>Calls on chunks, Create's own wrapper levels and any other owner are left alone, and so are the
 * audited sites marked as skipped, which use the height as a scale or a carrier size rather than a
 * bound, or have a mixin of their own. Code other mods merge into these classes is left alone too.
 * Sable plot columns get the cubes' range here, as the per-class mixins this replaced gave it; that
 * is deliberate. NeoForge only: the config is not registered on Fabric, whose Create port has not
 * been audited.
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
     * One audited level height call in Create 6.0.10: the class (internal name), the method (name and
     * descriptor), the call as {@code owner.name+descriptor}, how many times the method makes it, and
     * whether the rewrite handles it. {@code CreateHeightAuditTest} compares this list with a Create jar.
     */
    record Site(String clazz, String method, String call, int count, boolean rewrite) {
        /** Method and call: what the rewrite counts per site. */
        String site() { return method + " : " + call; }
    }

    private static final String C = "com/simibubi/create/";
    /** Create Big Cannons, which builds its cannons from Create contraptions. */
    static final String CBC = "rbasamoyai/createbigcannons/";
    private static final String LEVEL = "net/minecraft/world/level/Level.";
    private static final String MIN = LEVEL + "getMinBuildHeight()I", MAX = LEVEL + "getMaxBuildHeight()I", OUTSIDE = LEVEL + "isOutsideBuildHeight(Lnet/minecraft/core/BlockPos;)Z";
    private static final String BLOCK_AND_TINT = "net/minecraft/world/level/BlockAndTintGetter.";

    /**
     * Every level height call in Create 6.0.10, with the verdict for each. Skipped: the train map shades
     * trains by height from the bottom of the world, so the cubes' range would make every train opaque; ore
     * features generate carrier chunks; the block-and-tint wrappers report the level they wrap; the chorus
     * potato has its own mixin ({@code CreateChorusClampMixin}); chromatic compound's beacon scan walks down to
     * the level's bottom, thousands of blocks per item per tick in a cubic level, and stays as it was.
     */
    static final List<Site> AUDIT = List.of(
            new Site(C + "content/kinetics/mechanicalArm/ArmBlockEntity", "isAreaActuallyLoaded(Lnet/minecraft/core/BlockPos;I)Z", MIN, 1, true),
            new Site(C + "content/kinetics/mechanicalArm/ArmBlockEntity", "isAreaActuallyLoaded(Lnet/minecraft/core/BlockPos;I)Z", MAX, 1, true),
            new Site(C + "content/contraptions/pulley/PulleyBlockEntity", "getExtensionRange()I", MIN, 1, true),
            new Site(C + "content/contraptions/pulley/PulleyBlockEntity", "getMinValue()I", MIN, 1, true),
            new Site(C + "content/decoration/MetalScaffoldingBlockItem",
                    "updatePlacementContext(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/item/context/BlockPlaceContext;", MAX, 1, true),
            new Site(C + "content/contraptions/elevator/ElevatorColumn", "gatherAll()V", "net/minecraft/world/level/LevelAccessor.getMinBuildHeight()I", 1, true),
            new Site(C + "content/contraptions/elevator/ElevatorColumn", "gatherAll()V", "net/minecraft/world/level/LevelAccessor.getMaxBuildHeight()I", 1, true),
            new Site(C + "content/contraptions/Contraption", "moveBlock(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/Direction;Ljava/util/Queue;Ljava/util/Set;)Z", OUTSIDE, 1, true),
            new Site(C + "content/contraptions/Contraption", "addBlocksToWorld(Lnet/minecraft/world/level/Level;Lcom/simibubi/create/content/contraptions/StructureTransform;)V", MIN, 1, true),
            new Site(C + "content/contraptions/piston/PistonContraption",
                    "addToInitialFrontier(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;Ljava/util/Queue;)Z", OUTSIDE, 1, true),
            new Site(C + "content/kinetics/saw/TreeCutter",
                    "findTree(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lcom/simibubi/create/content/kinetics/saw/TreeCutter$Tree;",
                    "net/minecraft/world/level/BlockGetter.getHeight()I", 1, true),
            new Site(C + "compat/trainmap/TrainMapManager", "mapYtoAlpha(D)I", "net/minecraft/client/multiplayer/ClientLevel.getMinBuildHeight()I", 1, false),
            new Site(C + "infrastructure/worldgen/LayeredOreFeature", "place(Lnet/minecraft/world/level/levelgen/feature/FeaturePlaceContext;)Z",
                    "net/minecraft/world/level/WorldGenLevel.isOutsideBuildHeight(I)Z", 1, false),
            new Site(C + "content/decoration/copycat/FilteredBlockAndTintGetter", "getHeight()I", BLOCK_AND_TINT + "getHeight()I", 1, false),
            new Site(C + "content/decoration/copycat/FilteredBlockAndTintGetter", "getMinBuildHeight()I", BLOCK_AND_TINT + "getMinBuildHeight()I", 1, false),
            new Site(C + "foundation/utility/worldWrappers/WrappedBlockAndTintGetter", "getHeight()I", BLOCK_AND_TINT + "getHeight()I", 1, false),
            new Site(C + "foundation/utility/worldWrappers/WrappedBlockAndTintGetter", "getMinBuildHeight()I", BLOCK_AND_TINT + "getMinBuildHeight()I", 1, false),
            new Site(C + "content/equipment/potatoCannon/AllPotatoProjectileEntityHitActions$ChorusTeleport",
                    "execute(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/phys/EntityHitResult;Lcom/simibubi/create/api/equipment/potatoCannon/PotatoProjectileEntityHitAction$Type;)Z",
                    LEVEL + "getHeight()I", 1, false),
            new Site(C + "content/legacy/ChromaticCompoundItem", "onEntityItemUpdate(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/item/ItemEntity;)Z", MIN, 1, false),
            // Create Big Cannons 5.11.7: cannon mounts, carriages and fixed mounts refuse to assemble a cannon outside
            // the build height; cannon loaders, cannon builders and Aeronautics/Sable assembly stop at it.
            new Site(CBC + "cannon_control/cannon_mount/CannonMountBlockEntity", "assemble()V", OUTSIDE, 1, true),
            new Site(CBC + "cannon_control/fixed_cannon_mount/FixedCannonMountBlockEntity", "assemble()V", OUTSIDE, 1, true),
            new Site(CBC + "cannon_control/carriage/CannonCarriageBlockEntity",
                    "assemble(Lrbasamoyai/createbigcannons/cannon_control/carriage/CannonCarriageEntity;)V", OUTSIDE, 1, true),
            new Site(CBC + "cannon_loading/CannonLoadingContraption", "moveBlock(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/Direction;Ljava/util/Queue;Ljava/util/Set;)Z", OUTSIDE, 1, true),
            new Site(CBC + "cannon_loading/CannonLoadingContraption",
                    "addToInitialFrontier(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;Ljava/util/Queue;)Z", OUTSIDE, 1, true),
            new Site(CBC + "crafting/builtup/CannonBuildingContraption",
                    "addToInitialFrontier(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;Ljava/util/Queue;)Z", OUTSIDE, 1, true),
            new Site(CBC + "remix/ContraptionRemix",
                    "customChecks(Lcom/simibubi/create/content/contraptions/Contraption;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"
                            + "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;Ljava/util/Queue;Ljava/util/Set;"
                            + "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V", OUTSIDE, 1, true),
            new Site(CBC + "compat/simulated/SimulatedCompat",
                    "attachCannonBlocksFromMount(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Ljava/util/Set;)Ljava/lang/Iterable;",
                    OUTSIDE, 1, true));

    /** The audited methods the rewrite leaves alone, by class: method name and descriptor. */
    static final Map<String, Set<String>> SKIP = AUDIT.stream().filter(site -> !site.rewrite())
            .collect(Collectors.groupingBy(Site::clazz, Collectors.mapping(Site::method, Collectors.toUnmodifiableSet())));

    private static final AtomicInteger TOTAL = new AtomicInteger();
    private boolean create;

    @Override public void onLoad(String mixinPackage) { create = Loader.INSTANCE.hasMod("create"); }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return create && Loader.INSTANCE.hasClass(targetClassName); }

    @Override public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixinInfo) {
        if (!mixinClassName.endsWith("HeightTargetsMixin")) return;
        Map<String, Integer> sites = new HashMap<>();
        int count = rewrite(target, sites);
        LOG.debug("Rewrote {} Create height calls in {} ({} so far)", count, targetClassName, TOTAL.addAndGet(count));
        List<String> missing = shortfalls(target, sites);
        if (!missing.isEmpty())
            LOG.warn("{} has fewer height calls than the audit (Create 6.0.10, Create Big Cannons 5.11.7) expects: {}. Another mod's @Redirect "
                    + "may have replaced them, or that mod's version differs; those sites keep the carrier's range.", targetClassName, missing);
    }

    /** Rewrites the height calls in one class and returns how many it changed. */
    static int rewrite(ClassNode target) { return rewrite(target, new HashMap<>()); }

    /** As {@link #rewrite(ClassNode)}, also counting the calls changed per {@link Site#site() site}. */
    static int rewrite(ClassNode target, Map<String, Integer> sites) {
        Set<String> skipped = SKIP.getOrDefault(target.name, Set.of());
        int count = 0;
        for (MethodNode method : target.methods) {
            if (skipped.contains(method.name + method.desc) || merged(method)) continue;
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
                sites.merge(method.name + method.desc + " : " + call.owner + "." + call.name + call.desc, 1, Integer::sum);
                insn = helper;
                count++;
            }
            if (count > before) method.maxStack += 2;
        }
        return count;
    }

    /** The audited rewrite sites in a class that made fewer calls than {@link #AUDIT} expects, given the counts {@code rewrite} returned. */
    static List<String> shortfalls(ClassNode target, Map<String, Integer> sites) {
        List<String> missing = new ArrayList<>();
        for (Site site : AUDIT) {
            if (!site.rewrite() || !site.clazz().equals(target.name)) continue;
            int found = sites.getOrDefault(site.site(), 0);
            if (found < site.count()) missing.add(site.site() + " (" + found + " of " + site.count() + ")");
        }
        return missing;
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

package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.client.ClientCubeWorld;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Grassier Grass (Shorter Grass) meshes its blades a section at a time from the chunk's section array, which in a cubic
 * level holds only the 16-block carrier: every section of the ground looked empty, and stayed so. Its two questions,
 * whether a section has grass and what its blocks are, are answered from the cube instead, and it is told when cubes
 * come, go and are lit, which it otherwise learns from chunk packets. Does nothing without the mod.
 */
public final class GrassierGrassCompat {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/Compat");
    private static final String PACKAGE = "com.leonardoinc22.shortgrass.client.render.";
    @Nullable private static final Handles HANDLES = Handles.find();
    /** What the worker reads instead of each region made by {@link #region}, until it asks for it. */
    private static final Map<Object, Supplier<BlockAndTintGetter>> VIEWS = Collections.synchronizedMap(new WeakHashMap<>());
    /** Which blocks the mod draws; read from it at its first question, when it has started. */
    @Nullable private static Predicate<BlockState> drawn;
    @Nullable private static Constructor<?> regions;
    static volatile boolean failed;

    private GrassierGrassCompat() {}

    /**
     * Which sections the mod holds grass for or is making it, and its ways to say a section's blocks, or only its light,
     * changed. Only a section it holds may be marked: any other in its range it makes anyway, and it forgets a mark only
     * with the section, so marks for the rest of the world would pile up for a whole journey.
     */
    record Handles(LongPredicate held, LongConsumer blocksChanged, LongConsumer lightChanged) {
        @Nullable private static Handles find() {
            try {
                ClassLoader loader = GrassierGrassCompat.class.getClassLoader();
                Class<?> cache = Class.forName(PACKAGE + "GrassSectionCache", false, loader), builder = Class.forName(PACKAGE + "GrassSectionBuilder", false, loader);
                String missing = missing(shipped(cache), shipped(builder), handler -> woven(cache, handler) || woven(builder, handler));
                if (missing != null) throw new NoSuchMethodException(missing);
                return of(cache);
            } catch (ClassNotFoundException absent) {
                return null;
            } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError changed) {
                LOG.warn("Grassier Grass is installed but its code changed; it will draw no grass in cubic dimensions", changed);
                return null;
            }
        }

        /** Reads what we need of the mod's cache; throws when any of it is gone, not made yet or no longer static. */
        static Handles of(Class<?> cache) throws ReflectiveOperationException {
            Long2ObjectMap<?> made = (Long2ObjectMap<?>) field(cache, "CACHE");
            LongSet making = (LongSet) field(cache, "IN_FLIGHT");
            return new Handles(section -> made.containsKey(section) || making.contains(section),
                    marker(cache, "markSectionDirty"), marker(cache, "markSectionLightDirty"));
        }

        private static Object field(Class<?> owner, String name) throws ReflectiveOperationException {
            Field field = owner.getDeclaredField(name);
            if (!Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException("static " + name);
            field.setAccessible(true);
            Object value = field.get(null);
            if (value == null) throw new NoSuchFieldException(name + " with something in it");
            return value;
        }

        private static LongConsumer marker(Class<?> owner, String name) throws ReflectiveOperationException {
            Method method = owner.getDeclaredMethod(name, long.class);
            if (!Modifier.isStatic(method.getModifiers())) throw new NoSuchMethodException("static " + name);
            method.setAccessible(true);
            return section -> {
                try {
                    method.invoke(null, section);
                } catch (InvocationTargetException problem) {
                    throw new IllegalStateException(problem.getCause());
                } catch (IllegalAccessException problem) {
                    throw new IllegalStateException(problem);
                }
            };
        }

        /** The class as the mod ships it, before any mixin. */
        private static ClassNode shipped(Class<?> type) throws IOException {
            String path = type.getName().replace('.', '/') + ".class";
            try (InputStream in = type.getClassLoader().getResourceAsStream(path)) {
                if (in == null) throw new FileNotFoundException(path);
                ClassNode node = new ClassNode();
                new ClassReader(in).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                return node;
            }
        }

        /** Whether a mixin of ours went into the class; Mixin keeps the handler's name at the end of the one it gives it. */
        private static boolean woven(Class<?> type, String handler) {
            return Arrays.stream(type.getDeclaredMethods()).anyMatch(method -> method.getName().endsWith(handler));
        }
    }

    /**
     * The first part of the way from "this cube has grass" to its blocks that is not in place, or null when all are. The
     * two mixins can drop out one by one, and one that finds nothing to change goes in without a word; with only some of
     * them the mod would look the section up past the chunk's end, or read a region with nothing in it, and crash.
     */
    @Nullable static String missing(ClassNode cache, ClassNode builder, Predicate<String> woven) {
        for (String handler : new String[] {"earthplatform$askTheCube", "earthplatform$cubeRegion", "earthplatform$readTheCube"})
            if (!woven.test(handler)) return "the mixin with " + handler;
        // Classes and not names: the game's methods are named differently on Fabric.
        String regions = Type.getInternalName(RenderRegionCache.class);
        String made = Type.getMethodDescriptor(Type.getType(RenderChunkRegion.class), Type.getType(Level.class), Type.getType(SectionPos.class));
        if (!every(cache, "submitBuild", method -> Arrays.stream(method.instructions.toArray())
                .anyMatch(each -> each instanceof MethodInsnNode call && call.owner.equals(regions) && call.desc.equals(made))))
            return "GrassSectionCache.submitBuild making a region";
        Type blocks = Type.getType(BlockAndTintGetter.class);
        if (!every(builder, "emit", method -> Arrays.stream(Type.getArgumentTypes(method.desc)).filter(blocks::equals).count() == 1))
            return "GrassSectionBuilder.emit taking blocks to read";
        return null;
    }

    /** Whether there is a static method of this name, and all of them pass. */
    private static boolean every(ClassNode owner, String name, Predicate<MethodNode> test) {
        var named = owner.methods.stream().filter(method -> method.name.equals(name)).toList();
        return !named.isEmpty() && named.stream().allMatch(method -> (method.access & Opcodes.ACC_STATIC) != 0 && test.test(method));
    }

    /** Whether the cube at a section has blocks the mod draws, or null to leave the answer to the mod. */
    @Nullable public static Boolean mayHaveGrass(ClientLevel level, long section) {
        CubeWorld cubes = cubes(level, section);
        if (cubes == null) return null;
        Cube cube = cubes.cube(CubeKey.pack(SectionPos.x(section), SectionPos.y(section), SectionPos.z(section)));
        if (cube == null || cube.isEmpty() || HANDLES == null || failed) return false;
        try {
            if (drawn == null) drawn = drawnBlocks();
            if (regions == null) regions = regionConstructor();
            return cube.section.maybeHas(drawn);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
            fail(changed);
            return false;
        }
    }

    /** Whether {@link #region} answers for a section, rather than the chunk's own sections. */
    public static boolean inCubes(Level level, SectionPos section) {
        return CubicLevel.at(level, section.minBlockX(), section.minBlockZ()) instanceof ClientCubeWorld;
    }

    /**
     * What the mod hands its worker for a cube: a region with no chunks in it, which only stands for the cube's blocks
     * until the worker asks {@link #view} for them. Null when the cube is gone; the mod then asks again next frame.
     */
    @Nullable public static RenderChunkRegion region(Level level, SectionPos section) {
        if (HANDLES == null || failed || !(CubicLevel.at(level, section.minBlockX(), section.minBlockZ()) instanceof ClientCubeWorld cubes)) return null;
        Supplier<BlockAndTintGetter> view = cubes.renderer().neighbourhood(CubeKey.pack(section.x(), section.y(), section.z()));
        return view == null ? null : region(level, view);
    }

    /** The same, for blocks already asked for. */
    @Nullable public static RenderChunkRegion region(@Nullable Level level, Supplier<BlockAndTintGetter> view) {
        try {
            if (regions == null) regions = regionConstructor();
            Class<?>[] types = regions.getParameterTypes();
            Object[] values = new Object[types.length];
            for (int i = 0; i < types.length; i++)
                values[i] = types[i] == int.class ? (Object) 0 : types[i] == Level.class ? level : null;
            RenderChunkRegion region = (RenderChunkRegion) regions.newInstance(values);
            VIEWS.put(region, view);
            return region;
        } catch (ReflectiveOperationException | RuntimeException changed) {
            fail(changed);
            return null;
        }
    }

    /** On the mod's worker: the cube's blocks if {@link #region} made this getter, else the getter itself. */
    public static BlockAndTintGetter view(BlockAndTintGetter given) {
        Supplier<BlockAndTintGetter> view = VIEWS.remove(given);
        return view == null ? given : view.get();
    }

    /** A cube came, in the place of {@code before} if there was one. */
    public static void cubeArrived(ClientCubeWorld cubes, long key, @Nullable Cube before) {
        tell(HANDLES, mod -> cubeArrived(mod, cubes::cube, key, before));
    }

    static void cubeArrived(Handles mod, LongFunction<Cube> cubes, long key, @Nullable Cube before) {
        Cube cube = cubes.apply(key);
        if (cube != null && !cube.isEmpty() || before != null && !before.isEmpty()) changed(mod, key, cube, before);
        blends(mod, cubes, key);
    }

    /** A mod rewrote a cube in place, so what was in it is not known. */
    public static void cubeRewritten(ClientCubeWorld cubes, long key) {
        tell(HANDLES, mod -> {
            for (int up = -1; up <= 1; up++) mark(mod, mod.blocksChanged, key, up);
            blends(mod, cubes::cube, key);
        });
    }

    /** The server took back a cube, {@code gone} if it was here: its grass goes, and what it covered below shows. */
    public static void cubeGone(long key, @Nullable Cube gone) {
        tell(HANDLES, mod -> cubeGone(mod, key, gone));
    }

    static void cubeGone(Handles mod, long key, @Nullable Cube gone) {
        changed(mod, key, gone, null);
    }

    /**
     * A cube's grass is made again, and that of the cube below, whose top blocks it may cover. So is that of the cube
     * above when either of these has a block at its top: the mod draws no blades for short grass on a grass block,
     * whose own blades stand there, so without the news both would be drawn.
     */
    private static void changed(Handles mod, long key, @Nullable Cube one, @Nullable Cube other) {
        withBelow(mod, mod.blocksChanged, key);
        if (mod.held.test(section(key, 1)) && (topped(one) || topped(other))) mark(mod, mod.blocksChanged, key, 1);
    }

    /** Whether a cube has anything in its top layer. */
    private static boolean topped(@Nullable Cube cube) {
        if (cube == null || cube.isEmpty()) return false;
        for (int i = 0; i < 256; i++) if (!cube.section.getBlockState(i & 15, 15, i >> 4).isAir()) return true;
        return false;
    }

    /** The grass of the cubes beside a new one, corners too, is made again where the biomes differ: the colour blends across the border. */
    private static void blends(Handles mod, LongFunction<Cube> cubes, long key) {
        int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
        Cube cube = cubes.apply(key);
        if (cube == null) return;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            long section = SectionPos.asLong(x + dx, y, z + dz);
            if (dx == 0 && dz == 0 || !mod.held.test(section)) continue;
            Cube beside = cubes.apply(CubeKey.pack(x + dx, y, z + dz));
            if (beside != null && !beside.isEmpty() && !sameBiome(cube, beside)) mod.blocksChanged.accept(section);
        }
    }

    /** A cube was lit again, as when a cube beside it came or a torch was placed: grass in it and just below takes the new light. */
    public static void lightChanged(long key) {
        tell(HANDLES, mod -> withBelow(mod, mod.lightChanged, key));
    }

    static void withBelow(Handles mod, LongConsumer mark, long key) {
        for (int up = -1; up <= 0; up++) mark(mod, mark, key, up);
    }

    private static void mark(Handles mod, LongConsumer mark, long key, int up) {
        long section = section(key, up);
        if (mod.held.test(section)) mark.accept(section);
    }

    private static long section(long key, int up) {
        return SectionPos.asLong(CubeKey.x(key), CubeKey.y(key) + up, CubeKey.z(key));
    }

    /** Brings the mod news, if it is here; anything that goes wrong in it ends the grass and not the game. */
    static void tell(@Nullable Handles mod, Consumer<Handles> news) {
        if (mod == null || failed) return;
        try {
            news.accept(mod);
        } catch (RuntimeException | LinkageError problem) {
            fail(problem);
        }
    }

    /** Whether both cubes are of one and the same biome throughout. */
    static boolean sameBiome(Cube one, Cube other) {
        Holder<Biome> biome = one.section.getBiomes().get(0, 0, 0);
        return !one.section.getBiomes().maybeHas(each -> each != biome) && !other.section.getBiomes().maybeHas(each -> each != biome);
    }

    @Nullable private static CubeWorld cubes(ClientLevel level, long section) {
        return CubicLevel.at(level, SectionPos.x(section) << 4, SectionPos.z(section) << 4);
    }

    @SuppressWarnings("unchecked")
    private static Predicate<BlockState> drawnBlocks() throws ReflectiveOperationException {
        Field field = Class.forName(PACKAGE + "GrassGeometry").getDeclaredField("RENDERS_CONTENT");
        field.setAccessible(true);
        return (Predicate<BlockState>) field.get(null);
    }

    /** Minecraft's own; NeoForge adds a longer one. */
    private static Constructor<?> regionConstructor() {
        Constructor<?> shortest = Arrays.stream(RenderChunkRegion.class.getDeclaredConstructors())
                .min(Comparator.comparingInt(Constructor::getParameterCount)).orElseThrow();
        shortest.setAccessible(true);
        return shortest;
    }

    private static void fail(Throwable problem) {
        if (failed) return;
        failed = true;
        LOG.warn("Grassier Grass changed in a way this does not know; it will draw no new grass in cubic dimensions", problem);
    }
}

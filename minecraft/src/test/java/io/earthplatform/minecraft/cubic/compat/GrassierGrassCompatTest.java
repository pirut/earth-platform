package io.earthplatform.minecraft.cubic.compat;

import static org.junit.jupiter.api.Assertions.*;
import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

class GrassierGrassCompatTest {
    @BeforeAll static void bootstrap() { SurfacePacketFixtures.biomes(); }

    @Test void nothingHappensWithoutTheMod() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.leonardoinc22.shortgrass.client.render.GrassRenderPass"));
        // No world to look at: any of these that did something would fail on it.
        assertDoesNotThrow(() -> GrassierGrassCompat.cubeArrived(null, 0, null));
        assertDoesNotThrow(() -> GrassierGrassCompat.cubeGone(0, null));
        assertDoesNotThrow(() -> GrassierGrassCompat.cubeRewritten(null, 0));
        assertDoesNotThrow(() -> GrassierGrassCompat.lightChanged(0));
        OptionalMixins plugin = new OptionalMixins();
        String mod = "com.leonardoinc22.shortgrass.client.render.", ours = "io.earthplatform.minecraft.cubic.mixin.compat.";
        assertFalse(plugin.shouldApplyMixin(mod + "GrassSectionBuilder", ours + "GrassierGrassSectionMixin"));
        assertFalse(plugin.shouldApplyMixin(mod + "GrassSectionCache", ours + "GrassierGrassRegionMixin"));
    }

    /** The mod's worker gets the cube's blocks once for each region made for it, worked out there and not before. */
    @Test void aRegionStandsForItsBlocksUntilTheWorkerAsks() {
        AtomicInteger made = new AtomicInteger();
        BlockAndTintGetter[] blocks = new BlockAndTintGetter[1];
        RenderChunkRegion region = GrassierGrassCompat.region(null, () -> { made.incrementAndGet(); return blocks[0]; });
        RenderChunkRegion other = GrassierGrassCompat.region(null, () -> fail("not this one"));
        assertNotNull(region);
        assertNotSame(region, other);
        blocks[0] = other;
        assertEquals(0, made.get());
        assertSame(other, GrassierGrassCompat.view(region));
        assertEquals(1, made.get());
        assertSame(region, GrassierGrassCompat.view(region), "a region of the mod's own is read as it is");
        assertEquals(1, made.get());
    }

    private static Cube cube(ResourceKey<Biome> west, ResourceKey<Biome> east) {
        LevelChunkSection section = new LevelChunkSection(SurfacePacketFixtures.biomes());
        Holder<Biome> one = SurfacePacketFixtures.biomes().getHolderOrThrow(west), two = SurfacePacketFixtures.biomes().getHolderOrThrow(east);
        section.fillBiomesFromNoise((x, y, z, sampler) -> x < 2 ? one : two, null, 0, 0, 0);
        return new Cube(0, 0, 0, section);
    }

    /** Grass beside a cube that comes later is made again only where its colour may change. */
    @Test void onlyDifferentBiomesBlendAcrossABorder() {
        Cube plains = cube(Biomes.PLAINS, Biomes.PLAINS), desert = cube(Biomes.DESERT, Biomes.DESERT), mixed = cube(Biomes.PLAINS, Biomes.DESERT);
        assertTrue(GrassierGrassCompat.sameBiome(plains, cube(Biomes.PLAINS, Biomes.PLAINS)));
        assertFalse(GrassierGrassCompat.sameBiome(plains, desert));
        assertFalse(GrassierGrassCompat.sameBiome(plains, mixed));
        assertFalse(GrassierGrassCompat.sameBiome(mixed, plains));
        assertFalse(GrassierGrassCompat.sameBiome(mixed, mixed));
    }

    /** The mod as far as its marks go: what it holds, makes and forgets, and when (its GrassSectionCache). */
    private static final class Mod {
        static final int RADIUS = 2, VERTICAL = 2;
        final Map<Long, Cube> cubes = new HashMap<>();
        final Map<Long, String> made = new HashMap<>(), making = new HashMap<>();
        final Set<Long> dirty = new HashSet<>(), lightDirty = new HashSet<>();
        final GrassierGrassCompat.Handles handles = new GrassierGrassCompat.Handles(
                section -> made.containsKey(section) || making.containsKey(section), dirty::add, lightDirty::add);
        int x;

        void arrives(Cube cube) {
            Cube before = cubes.put(cube.key, cube);
            GrassierGrassCompat.cubeArrived(handles, cubes::get, cube.key, before);
        }

        void goes(Cube cube) {
            GrassierGrassCompat.cubeGone(handles, cube.key, cubes.remove(cube.key));
        }

        boolean inRange(long section) {
            int dx = SectionPos.x(section) - x, dz = SectionPos.z(section);
            return Math.abs(SectionPos.y(section)) <= VERTICAL && dx * dx + dz * dz <= RADIUS * RADIUS;
        }

        void starts(long section) {
            dirty.remove(section);
            lightDirty.remove(section);
            making.put(section, look(section));
        }

        void finishes() {
            made.putAll(making);
            making.clear();
        }

        void frame() {
            made.keySet().removeIf(section -> {
                if (inRange(section)) return false;
                dirty.remove(section);
                lightDirty.remove(section);
                return true;
            });
            for (int y = -VERTICAL; y <= VERTICAL; y++) for (int dz = -RADIUS; dz <= RADIUS; dz++) for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                long section = SectionPos.asLong(x + dx, y, dz);
                if (inRange(section) && !making.containsKey(section) && (!made.containsKey(section) || dirty.contains(section))) starts(section);
            }
        }

        /** What the grass of a section is made from: its cube, what covers it, whether it stands on grass, and the other biomes round it. */
        String look(long section) {
            int sx = SectionPos.x(section), sy = SectionPos.y(section), sz = SectionPos.z(section);
            Cube own = cubes.get(CubeKey.pack(sx, sy, sz)), above = cubes.get(CubeKey.pack(sx, sy + 1, sz)), below = cubes.get(CubeKey.pack(sx, sy - 1, sz));
            if (own == null || own.isEmpty()) return "";
            StringBuilder look = new StringBuilder().append(System.identityHashCode(own)).append(above == null || above.isEmpty() ? " open" : " covered")
                    .append(below != null && below.section.getBlockState(0, 15, 0).is(Blocks.GRASS_BLOCK) ? " on grass" : "").append(" |");
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                Cube beside = cubes.get(CubeKey.pack(sx + dx, sy, sz + dz));
                if (beside != null && beside != own && !GrassierGrassCompat.sameBiome(own, beside)) look.append(' ').append(dx).append(',').append(dz);
            }
            return look.toString();
        }
    }

    private static Cube cube(int x, int y, int z, ResourceKey<Biome> biome, boolean ground) {
        Cube cube = new Cube(x, y, z, cube(biome, biome).section);
        if (ground) for (int at : new int[] {0, 15}) cube.section.setBlockState(0, at, 0, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        return cube;
    }

    /** However the cubes round some grass come, and wherever the mod is in making it, the grass ends up as if they had all been there. */
    @Test void grassIsRightInEveryOrderOfArrival() {
        List<Cube> cubes = List.of(cube(0, 0, 0, Biomes.PLAINS, true), cube(0, 1, 0, Biomes.PLAINS, true), cube(0, 2, 0, Biomes.PLAINS, false),
                cube(1, 0, 1, Biomes.DESERT, true), cube(-1, 0, 0, Biomes.DESERT, false));
        List<List<Cube>> orders = new ArrayList<>();
        orders(cubes, new ArrayList<>(), orders);
        assertEquals(120, orders.size());
        // Between two arrivals the mod does nothing, starts, or starts and finishes.
        for (List<Cube> order : orders) for (int pace = 0; pace < 243; pace++) {
            Mod mod = new Mod();
            int steps = pace;
            for (Cube cube : order) {
                mod.arrives(cube);
                if (steps % 3 > 0) mod.frame();
                if (steps % 3 > 1) mod.finishes();
                steps /= 3;
            }
            settles(mod);
            for (Cube cube : order) { mod.goes(cube); settles(mod, false); }
        }
    }

    private static void orders(List<Cube> left, List<Cube> taken, List<List<Cube>> all) {
        if (left.isEmpty()) all.add(List.copyOf(taken));
        for (Cube next : left) {
            List<Cube> rest = new ArrayList<>(left), order = new ArrayList<>(taken);
            rest.remove(next);
            order.add(next);
            orders(rest, order, all);
        }
    }

    private static void settles(Mod mod) { settles(mod, true); }

    /** Without {@code blends} for cubes that went: grass beside one keeps the colour it had, the right one. */
    private static void settles(Mod mod, boolean blends) {
        for (int i = 0; i < 3; i++) { mod.finishes(); mod.frame(); }
        assertTrue(mod.making.isEmpty());
        mod.made.forEach((section, look) -> assertEquals(blends ? mod.look(section) : mod.look(section).split("\\|")[0], blends ? look : look.split("\\|")[0]));
    }

    /** Air where a covering cube was lets the grass below show again; air where nothing was is no news. */
    @Test void onlyAirThatReplacesSomethingIsNews() {
        Mod mod = new Mod();
        mod.arrives(cube(0, 0, 0, Biomes.PLAINS, true));
        settles(mod);
        mod.arrives(cube(0, 1, 0, Biomes.PLAINS, false));
        assertTrue(mod.dirty.isEmpty());
        mod.arrives(cube(0, 1, 0, Biomes.PLAINS, true));
        assertEquals(Set.of(SectionPos.asLong(0, 2, 0), SectionPos.asLong(0, 1, 0), SectionPos.asLong(0, 0, 0)), mod.dirty);
        settles(mod);
        mod.arrives(cube(0, 1, 0, Biomes.PLAINS, false));
        assertEquals(Set.of(SectionPos.asLong(0, 2, 0), SectionPos.asLong(0, 1, 0), SectionPos.asLong(0, 0, 0)), mod.dirty, "the old one's top is gone");
        settles(mod);
        Cube low = cube(0, 1, 0, Biomes.PLAINS, false);
        low.section.setBlockState(0, 14, 0, Blocks.STONE.defaultBlockState(), false);
        mod.arrives(low);
        assertEquals(Set.of(SectionPos.asLong(0, 1, 0), SectionPos.asLong(0, 0, 0)), mod.dirty, "nothing reaches the cube above");
        settles(mod);
    }

    /** The mod forgets a mark only with the section it holds: on a long trip none may be left for anything else. */
    @Test void marksDoNotPileUpOnALongTrip() {
        Mod mod = new Mod();
        int sections = (2 * Mod.VERTICAL + 1) * (2 * Mod.RADIUS + 1) * (2 * Mod.RADIUS + 1), marked = 0;
        for (mod.x = 0; mod.x < 200; mod.x++) {
            // Cubes come well past the grass's range, ahead, beside, above and below, and those behind go.
            for (int z = -4; z <= 4; z++) for (int y = -4; y <= 4; y++) for (int ahead : new int[] {8, 2}) {
                Cube cube = cube(mod.x + ahead, y, z, (mod.x & 4) == 0 ? Biomes.PLAINS : Biomes.DESERT, y <= 0);
                mod.arrives(cube);
                GrassierGrassCompat.withBelow(mod.handles, mod.handles.lightChanged(), cube.key);
                long behind = CubeKey.pack(mod.x - 8, y, z);
                if (mod.cubes.containsKey(behind)) mod.goes(mod.cubes.get(behind));
            }
            for (Set<Long> marks : List.of(mod.dirty, mod.lightDirty)) {
                marked += marks.size();
                assertTrue(marks.stream().allMatch(mod.handles.held()::test), "only what the mod holds");
                assertTrue(marks.size() <= 2 * sections);
            }
            if ((mod.x & 1) == 0) mod.finishes();
            mod.frame();
        }
        assertTrue(marked > 0);
        mod.x += 100;
        mod.finishes();
        mod.frame();
        assertTrue(mod.dirty.isEmpty() && mod.lightDirty.isEmpty(), "all forgotten once it left");
    }

    private static final Set<String> HANDLERS = Set.of("earthplatform$askTheCube", "earthplatform$cubeRegion", "earthplatform$readTheCube");
    private static final String BLOCKS = "Lnet/minecraft/world/level/BlockAndTintGetter;", REGION = "Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;";

    private static ClassNode owner(String method, int access, String desc, String calledName, String calledDesc) {
        ClassNode node = new ClassNode();
        MethodNode made = new MethodNode(access, method, desc, null, null);
        if (calledDesc != null) made.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/client/renderer/chunk/RenderRegionCache", calledName, calledDesc, false));
        node.methods.add(made);
        return node;
    }

    /** With any one part of the way missing, no cube is said to have grass. */
    @Test void grassIsOnlyPromisedWhenEveryPartIsInPlace() {
        String createRegion = "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/SectionPos;)" + REGION;
        ClassNode cache = owner("submitBuild", Opcodes.ACC_STATIC, "()Z", "createRegion", createRegion), builder = owner("emit", Opcodes.ACC_STATIC, "(" + BLOCKS + "J)V", null, null);
        assertNull(GrassierGrassCompat.missing(cache, builder, HANDLERS::contains));
        assertNull(GrassierGrassCompat.missing(owner("submitBuild", Opcodes.ACC_STATIC, "()Z", "method_39969", createRegion), builder, HANDLERS::contains), "Fabric's name");
        for (String handler : HANDLERS) assertNotNull(GrassierGrassCompat.missing(cache, builder, each -> !each.equals(handler) && HANDLERS.contains(each)), handler);
        for (ClassNode changed : List.of(new ClassNode(), owner("submitBuild", 0, "()Z", "createRegion", createRegion), owner("submitBuild", Opcodes.ACC_STATIC, "()Z", null, null),
                owner("submitBuild", Opcodes.ACC_STATIC, "()Z", "createRegion", "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/SectionPos;Z)" + REGION)))
            assertNotNull(GrassierGrassCompat.missing(changed, builder, HANDLERS::contains));
        for (ClassNode changed : List.of(new ClassNode(), owner("emit", 0, "(" + BLOCKS + "J)V", null, null), owner("emit", Opcodes.ACC_STATIC, "(" + REGION + "J)V", null, null),
                owner("emit", Opcodes.ACC_STATIC, "(" + BLOCKS + BLOCKS + ")V", null, null)))
            assertNotNull(GrassierGrassCompat.missing(cache, changed, HANDLERS::contains));
    }

    @SuppressWarnings("unused") private static class Whole {
        static final Long2ObjectOpenHashMap<Object> CACHE = new Long2ObjectOpenHashMap<>();
        static final LongOpenHashSet IN_FLIGHT = new LongOpenHashSet(), MARKED = new LongOpenHashSet(), LIT = new LongOpenHashSet();
        private static void markSectionDirty(long section) { MARKED.add(section); }
        private static void markSectionLightDirty(long section) { LIT.add(section); }
    }
    @SuppressWarnings("unused") private static class NoCacheYet {
        static Long2ObjectOpenHashMap<Object> CACHE;
        static final LongOpenHashSet IN_FLIGHT = new LongOpenHashSet();
        static void markSectionDirty(long section) {}
        static void markSectionLightDirty(long section) {}
    }
    @SuppressWarnings("unused") private static class NothingInFlightYet {
        static final Long2ObjectOpenHashMap<Object> CACHE = new Long2ObjectOpenHashMap<>();
        static LongOpenHashSet IN_FLIGHT;
        static void markSectionDirty(long section) {}
        static void markSectionLightDirty(long section) {}
    }
    @SuppressWarnings("unused") private static class CacheOfAnObject {
        final Long2ObjectOpenHashMap<Object> CACHE = new Long2ObjectOpenHashMap<>();
        static final LongOpenHashSet IN_FLIGHT = new LongOpenHashSet();
        static void markSectionDirty(long section) {}
        static void markSectionLightDirty(long section) {}
    }
    @SuppressWarnings("unused") private static class MarkOfAnObject {
        static final Long2ObjectOpenHashMap<Object> CACHE = new Long2ObjectOpenHashMap<>();
        static final LongOpenHashSet IN_FLIGHT = new LongOpenHashSet();
        void markSectionDirty(long section) {}
        static void markSectionLightDirty(long section) {}
    }
    @SuppressWarnings("unused") private static class LightMarkOfAnObject {
        static final Long2ObjectOpenHashMap<Object> CACHE = new Long2ObjectOpenHashMap<>();
        static final LongOpenHashSet IN_FLIGHT = new LongOpenHashSet();
        static void markSectionDirty(long section) {}
        void markSectionLightDirty(long section) {}
    }

    /** With the cache's sets not there or a mark no longer static, the mod counts as changed before any cube comes. */
    @Test void theCacheIsOnlyUsedWithEveryPartInPlace() throws Exception {
        GrassierGrassCompat.Handles whole = GrassierGrassCompat.Handles.of(Whole.class);
        assertFalse(whole.held().test(5));
        Whole.CACHE.put(5, new Object());
        Whole.IN_FLIGHT.add(6);
        assertTrue(whole.held().test(5) && whole.held().test(6));
        whole.blocksChanged().accept(5);
        whole.lightChanged().accept(6);
        assertEquals(Set.of(5L), Whole.MARKED);
        assertEquals(Set.of(6L), Whole.LIT);
        for (Class<?> changed : List.of(Object.class, NoCacheYet.class, NothingInFlightYet.class, CacheOfAnObject.class, MarkOfAnObject.class, LightMarkOfAnObject.class))
            assertThrows(ReflectiveOperationException.class, () -> GrassierGrassCompat.Handles.of(changed), changed.getSimpleName());
    }

    /** A mod that fails when asked or told ends its grass, not the game, and is left alone after that. */
    @Test void aFailureInTheModStaysThere() {
        Cube cube = cube(0, 0, 0, Biomes.PLAINS, true);
        List<GrassierGrassCompat.Handles> broken = List.of(
                new GrassierGrassCompat.Handles(section -> { throw new NullPointerException(); }, section -> {}, section -> {}),
                new GrassierGrassCompat.Handles(section -> true, section -> { throw new IllegalStateException(); }, section -> {}),
                new GrassierGrassCompat.Handles(section -> true, section -> { throw new NoSuchMethodError(); }, section -> {}));
        try {
            for (GrassierGrassCompat.Handles mod : broken) {
                GrassierGrassCompat.failed = false;
                assertDoesNotThrow(() -> GrassierGrassCompat.tell(mod, told -> GrassierGrassCompat.cubeArrived(told, key -> cube, cube.key, null)));
                assertTrue(GrassierGrassCompat.failed);
                GrassierGrassCompat.tell(mod, told -> fail("told again"));
            }
        } finally {
            GrassierGrassCompat.failed = false;
        }
    }
}

package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

/** A far renderer with no game, window or GL: columns come, are kept and go as they do in one, but are never meshed. */
final class FarRendererFixture {
    static final ResourceKey<Level> DIMENSION = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("earthplatform:far_fixture"));

    private FarRendererFixture() {}

    /** Stands an empty game in for the running one, as code asks it whether a replay plays; returns the one before, to put back. */
    static Minecraft game(Minecraft game) throws Exception {
        Field field = Minecraft.class.getDeclaredField("instance");
        field.setAccessible(true);
        Minecraft before = (Minecraft) field.get(null);
        field.set(null, game);
        return before;
    }

    static Minecraft emptyGame() throws Exception { return hollow(Minecraft.class); }

    /** A game in which a replay plays. */
    static Minecraft replay() throws Exception {
        Minecraft game = emptyGame();
        game.player = hollow(com.replaymod.FixtureCamera.class);
        return game;
    }

    /** Makes this thread the render thread, or {@code null} for whichever was before; returns the one before. */
    static Thread renderThread(Thread thread) throws Exception {
        Field field = com.mojang.blaze3d.systems.RenderSystem.class.getDeclaredField("renderThread");
        field.setAccessible(true);
        Thread before = (Thread) field.get(null);
        field.set(null, thread);
        return before;
    }

    static FarRenderer renderer() throws Exception {
        ClientLevel level = hollow(ClientLevel.class);
        set(Level.class, level, "dimension", DIMENSION);
        set(Level.class, level, "registryAccess", new RegistryAccess.ImmutableRegistryAccess(List.of(SurfacePacketFixtures.biomes())));
        ClientCubeWorld world = hollow(ClientCubeWorld.class);
        set(CubeWorld.class, world, "level", level);
        set(ClientCubeWorld.class, world, "client", level);
        FarRenderer renderer = new FarRenderer(world);
        // No GL here: columns due a mesh are let go, as on a machine that cannot draw far terrain.
        set(FarRenderer.class, renderer, "unsupported", true);
        return renderer;
    }

    @SuppressWarnings("unchecked") private static <T> T hollow(Class<T> type) throws Exception {
        Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (T) ((sun.misc.Unsafe) field.get(null)).allocateInstance(type);
    }

    static Object get(Object target, String name) throws Exception {
        Field field = FarRenderer.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}

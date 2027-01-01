package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;

/** Pieces of a running game with just enough in them to be asked. No constructor of the game's classes runs. */
final class FakeGame {
    private FakeGame() {}

    static class FakeLevel extends ServerLevel {
        private RegistryAccess registries;
        private FakeLevel() { super(null, null, null, null, null, null, null, false, 0, List.of(), false, null); }
        @Override public RegistryAccess registryAccess() { return registries; }
        @Override public FeatureFlagSet enabledFeatures() { return FeatureFlags.DEFAULT_FLAGS; }
    }

    /** A level with the cubes of a generator, or none. */
    static FakeLevel level(RegistryAccess registries, @Nullable SurfaceGenerator generator) {
        FakeLevel level = make(FakeLevel.class);
        level.registries = registries;
        if (generator != null) ((CubicLevel) level).earthplatform$setCubes(cubes(generator));
        return level;
    }
    static ServerCubeWorld cubes(SurfaceGenerator generator) {
        ServerCubeWorld cubes = make(ServerCubeWorld.class);
        set(ServerCubeWorld.class, "generator", cubes, generator);
        return cubes;
    }

    static <T> T make(Class<T> of) {
        try { return of.cast(unsafe().allocateInstance(of)); }
        catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }
    static void set(Class<?> owner, String name, Object target, Object value) {
        try {
            var at = unsafe().objectFieldOffset(owner.getDeclaredField(name));
            if (value instanceof Boolean flag) unsafe().putBoolean(target, at, flag);
            else unsafe().putObject(target, at, value);
        } catch (ReflectiveOperationException broken) { throw new AssertionError(broken); }
    }
    private static sun.misc.Unsafe unsafe() throws ReflectiveOperationException {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (sun.misc.Unsafe) field.get(null);
    }
}

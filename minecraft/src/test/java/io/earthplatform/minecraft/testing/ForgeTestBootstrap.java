package io.earthplatform.minecraft.testing;

import java.lang.reflect.Field;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.fluids.FluidType;
import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

/**
 * Does what Forge 47's registry bake would do for the tests, which run on plain JUnit with no game
 * loaded. Forge takes the block-state id table and each state's cache out of vanilla's
 * {@code Blocks} static init and fills them in its block registry callback, so after
 * {@link Bootstrap#bootStrap()} alone every state has id -1 and no cached fluid state: packets
 * reject every run, water reads as air and fluid ticks never match. Forge's {@code Entity}
 * constructor also sizes a map from {@code FluidType.SIZE}, which counts a Forge registry that is
 * never made here, and reads Forge's empty fluid type from that registry. Runs once per test JVM, before any test class, through the JUnit
 * {@code LauncherSessionListener} service.
 */
public final class ForgeTestBootstrap implements LauncherSessionListener {
    private static boolean done;

    @Override
    public void launcherSessionOpened(LauncherSession session) {
        bootStrap();
    }

    public static synchronized void bootStrap() {
        if (done) return;
        done = true;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (Block.BLOCK_STATE_REGISTRY.size() == 0) {
            for (Block block : BuiltInRegistries.BLOCK)
                for (BlockState state : block.getStateDefinition().getPossibleStates()) Block.BLOCK_STATE_REGISTRY.add(state);
            Blocks.rebuildCache();
        }
        try {
            // Lazy.Fast computes from its supplier while the supplier is set, so the supplier goes too.
            Field supplier = FluidType.SIZE.getClass().getDeclaredField("supplier");
            Field instance = FluidType.SIZE.getClass().getDeclaredField("instance");
            supplier.setAccessible(true);
            instance.setAccessible(true);
            if (supplier.get(FluidType.SIZE) != null) {
                instance.set(FluidType.SIZE, BuiltInRegistries.FLUID.size());
                supplier.set(FluidType.SIZE, null);
            }
            Field value = ForgeMod.EMPTY_TYPE.getClass().getDeclaredField("value");
            value.setAccessible(true);
            if (value.get(ForgeMod.EMPTY_TYPE) == null)
                value.set(ForgeMod.EMPTY_TYPE, new FluidType(FluidType.Properties.create().descriptionId("block.minecraft.air")));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Forge's FluidType.SIZE or ForgeMod.EMPTY_TYPE changed shape; update the test bootstrap", failure);
        }
    }
}

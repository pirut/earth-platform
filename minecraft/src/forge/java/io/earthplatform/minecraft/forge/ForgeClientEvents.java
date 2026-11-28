package io.earthplatform.minecraft.forge;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.client.CubicClient;
import io.earthplatform.minecraft.cubic.client.Flawless;
import io.earthplatform.minecraft.cubic.client.PerfExportCommand;
import io.earthplatform.minecraft.cubic.client.PerformanceDiagnostics;
import io.earthplatform.minecraft.cubic.compat.CubicCompat;
import io.earthplatform.minecraft.cubic.compat.axiom.AxiomCubes;
import io.earthplatform.minecraft.cubic.jet.JetHud;
import io.earthplatform.minecraft.cubic.play.EarthWorlds;
import io.earthplatform.minecraft.cubic.play.client.EarthCompassHud;
import io.earthplatform.minecraft.cubic.play.client.EarthFlight;
import io.earthplatform.minecraft.cubic.play.client.EarthPlayClient;
import io.earthplatform.minecraft.cubic.play.client.EarthPostcardScreen;
import io.earthplatform.minecraft.platform.ClientPlatform;
import io.earthplatform.minecraft.platform.Loader;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.CustomizeGuiOverlayEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RegisterPresetEditorsEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.joml.Matrix4f;

/** Forge's client events, handed to the game code. */
@Mod.EventBusSubscriber(modid = EarthPlatformMod.MOD_ID, value = Dist.CLIENT)
public final class ForgeClientEvents {
    private ForgeClientEvents() {}

    /** Client setup and registration, on the mod's own event bus. */
    @Mod.EventBusSubscriber(modid = EarthPlatformMod.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        private Setup() {}

        @SubscribeEvent public static void setup(FMLClientSetupEvent event) {
            // Mods > Earth Platform > Config opens the mod's own settings screen.
            ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                    () -> new ConfigScreenHandler.ConfigScreenFactory((minecraft, parent) -> ClientPlatform.INSTANCE.configScreen(parent)));
            if (Loader.INSTANCE.hasClass("org.embeddedt.embeddium.api.OptionGUIConstructionEvent"))
                io.earthplatform.minecraft.cubic.play.client.SodiumOptions.registerEmbeddium();
            event.enqueueWork(Flawless::offer);
        }

        @SubscribeEvent public static void presetEditors(RegisterPresetEditorsEvent event) {
            event.register(EarthWorlds.PRESET, (parent, context) -> EarthPlayClient.presetEditor(parent));
        }

        @SubscribeEvent public static void keys(RegisterKeyMappingsEvent event) {
            event.register(EarthFlight.KEY);
            event.register(EarthPostcardScreen.KEY);
        }
    }

    @SubscribeEvent public static void load(LevelEvent.Load event) { CubicClient.load(event.getLevel()); }
    @SubscribeEvent public static void unload(LevelEvent.Unload event) { CubicClient.unload(event.getLevel()); }

    private static final boolean AXIOM = Loader.INSTANCE.hasMod("axiom");

    @SubscribeEvent public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            CubicClient.tickStart();
            return;
        }
        CubicClient.tick();
        CubicCompat.tick();
        EarthFlight.clientTick();
        EarthPostcardScreen.clientTick();
        EarthCompassHud.tick();
        JetHud.tick();
        if (AXIOM) AxiomCubes.flush(true);
    }

    @SubscribeEvent public static void respawn(ClientPlayerNetworkEvent.Clone event) { CubicClient.respawn(); }

    @SubscribeEvent public static void loggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        EarthPlayClient.loggedOut();
        EarthCompassHud.loggedOut();
        CubicCompat.logout();
    }

    /** A frame starts and ends: Forge 1.20.1's render tick, which wraps GameRenderer.render. */
    @SubscribeEvent public static void frame(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) CubicClient.frame();
        else PerformanceDiagnostics.frame();
    }

    /**
     * The level's draw stages. In 1.20.1 the camera's model-view rotation is on the pose stack, not
     * a separate matrix, so the stage hands the game code a copy of the stack's top as the model view.
     */
    @SubscribeEvent public static void render(RenderLevelStageEvent event) {
        CubicClient.Stage stage = stage(event.getStage());
        if (stage != null) CubicClient.render(stage, event.getCamera(), event.getFrustum(), new Matrix4f(event.getPoseStack().last().pose()),
                event.getProjectionMatrix(), event.getPoseStack(), event.getPartialTick());
    }

    private static CubicClient.Stage stage(RenderLevelStageEvent.Stage stage) {
        if (stage == RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS) return CubicClient.Stage.AFTER_CUTOUT_BLOCKS;
        if (stage == RenderLevelStageEvent.Stage.AFTER_ENTITIES) return CubicClient.Stage.AFTER_ENTITIES;
        if (stage == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) return CubicClient.Stage.AFTER_BLOCK_ENTITIES;
        if (stage == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return CubicClient.Stage.AFTER_TRANSLUCENT_BLOCKS;
        if (stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) return CubicClient.Stage.AFTER_PARTICLES;
        return null;
    }

    @SubscribeEvent public static void debugText(CustomizeGuiOverlayEvent.DebugText event) { CubicClient.debugText(event.getLeft()); }

    @SubscribeEvent public static void fogColour(ViewportEvent.ComputeFogColor event) {
        float light = CubicClient.waterFogLight(event.getCamera());
        if (light == 1.0F) return;
        event.setRed(event.getRed() * light);
        event.setGreen(event.getGreen() * light);
        event.setBlue(event.getBlue() * light);
    }

    @SubscribeEvent public static void fog(ViewportEvent.RenderFog event) {
        float[] fog = CubicClient.fog(event.getMode(), event.getType(), event.getCamera(), event.getFarPlaneDistance());
        if (fog == null) return;
        event.setNearPlaneDistance(fog[0]);
        event.setFarPlaneDistance(fog[1]);
        event.setCanceled(true);
    }

    @SubscribeEvent public static void hud(RenderGuiEvent.Post event) {
        CubicClient.waiting(event.getGuiGraphics());
        EarthPlayClient.hud(event.getGuiGraphics());
    }

    @SubscribeEvent public static void screenOpened(ScreenEvent.Init.Post event) {
        Screen screen = event.getScreen();
        EarthPlayClient.createWorld(screen);
        EarthPlayClient.pauseMenu(screen, event.getListenersList(), event::addListener);
    }

    @SubscribeEvent public static void clientCommands(RegisterClientCommandsEvent event) { PerfExportCommand.register(event.getDispatcher()); }
}

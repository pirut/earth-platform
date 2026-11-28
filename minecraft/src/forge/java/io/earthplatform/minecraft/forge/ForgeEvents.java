package io.earthplatform.minecraft.forge;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.CubicEvents;
import io.earthplatform.minecraft.cubic.CubicPoiClaims;
import io.earthplatform.minecraft.cubic.CubicSpawns;
import io.earthplatform.minecraft.cubic.compat.PortalReturn;
import io.earthplatform.minecraft.cubic.compat.SableWind;
import io.earthplatform.minecraft.cubic.compat.axiom.AxiomCubes;
import io.earthplatform.minecraft.cubic.earth.ImageryCalibration;
import io.earthplatform.minecraft.cubic.play.EarthAdmin;
import io.earthplatform.minecraft.cubic.play.EarthBasics;
import io.earthplatform.minecraft.cubic.play.EarthCompass;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import io.earthplatform.minecraft.cubic.play.EarthExplorer;
import io.earthplatform.minecraft.cubic.play.EarthMemory;
import io.earthplatform.minecraft.cubic.play.EarthRules;
import io.earthplatform.minecraft.cubic.play.EarthWorlds;
import io.earthplatform.minecraft.cubic.play.PlaceTrigger;
import io.earthplatform.minecraft.cubic.portal.CubicTravel;
import io.earthplatform.minecraft.platform.Loader;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityTravelToDimensionEvent;
import net.minecraftforge.event.entity.SpawnPlacementRegisterEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.level.SleepFinishedTimeEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;

/**
 * Forge's events, on both sides, handed to the game code. Where Forge 1.20.1 has no event the
 * NeoForge build used, a mixin in {@code io.earthplatform.minecraft.forge.mixin} stands in
 * (the respawn position: {@code PlayerListRespawnMixin}).
 */
@Mod.EventBusSubscriber(modid = EarthPlatformMod.MOD_ID)
public final class ForgeEvents {
    private ForgeEvents() {}

    /** Setup and registration, on the mod's own event bus. */
    @Mod.EventBusSubscriber(modid = EarthPlatformMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        private Setup() {}

        @SubscribeEvent public static void configLoaded(ModConfigEvent.Loading event) { EarthConfig.apply(event.getConfig()); }
        @SubscribeEvent public static void configReloaded(ModConfigEvent.Reloading event) { EarthConfig.apply(event.getConfig()); }

        @SubscribeEvent public static void setup(FMLCommonSetupEvent event) {
            EarthConfig.setup();
            // The earthplatform:reached_place advancement criterion, which datapacks name in their advancements.
            // Vanilla's trigger map is not thread-safe, and setup runs mods in parallel, so it joins on the main thread.
            event.enqueueWork(() -> CriteriaTriggers.register(PlaceTrigger.INSTANCE));
        }

        @SubscribeEvent public static void placements(SpawnPlacementRegisterEvent event) {
            CubicSpawns.placements(new CubicSpawns.Rules() {
                @Override public <T extends Entity> void or(EntityType<T> type, SpawnPlacements.SpawnPredicate<T> rule) {
                    event.register(type, rule, SpawnPlacementRegisterEvent.Operation.OR);
                }
            });
        }
    }

    // Levels -------------------------------------------------------------------------------------

    @SubscribeEvent public static void load(LevelEvent.Load event) { CubicEvents.load(event.getLevel()); }
    @SubscribeEvent public static void save(LevelEvent.Save event) { CubicEvents.save(event.getLevel()); }
    @SubscribeEvent public static void unload(LevelEvent.Unload event) { CubicEvents.unload(event.getLevel()); }

    @SubscribeEvent public static void levelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        CubicEvents.tick(event.level);
        SableWind.tick(event.level);
    }

    @SubscribeEvent public static void sleptThrough(SleepFinishedTimeEvent event) { EarthBasics.sleptThrough(event.getLevel(), event.getNewTime()); }

    @SubscribeEvent public static void join(EntityJoinLevelEvent event) {
        if (event.loadedFromDisk()) CubicPoiClaims.join(event.getEntity(), event.getLevel());
    }

    @SubscribeEvent public static void travel(EntityTravelToDimensionEvent event) {
        if (PortalReturn.fallFromAether(event.getEntity(), event.getDimension())) event.setCanceled(true);
    }

    // Commands -----------------------------------------------------------------------------------

    @SubscribeEvent public static void commands(RegisterCommandsEvent event) {
        CubicEvents.commands(event.getDispatcher());
        ImageryCalibration.commands(event.getDispatcher());
    }

    /** /earth last, so it can add to commands other mods made. */
    @SubscribeEvent(priority = EventPriority.LOWEST) public static void earthCommands(RegisterCommandsEvent event) {
        EarthWorlds.commands(event.getDispatcher());
    }

    // Server -------------------------------------------------------------------------------------

    @SubscribeEvent public static void aboutToStart(ServerAboutToStartEvent event) { EarthWorlds.aboutToStart(event.getServer()); }

    @SubscribeEvent public static void started(ServerStartedEvent event) {
        EarthWorlds.started(event.getServer());
        EarthAdmin.started(event.getServer());
        EarthMemory.started(event.getServer());
    }

    @SubscribeEvent public static void stopping(ServerStoppingEvent event) { EarthAdmin.stopping(); }

    @SubscribeEvent public static void stopped(ServerStoppedEvent event) {
        EarthWorlds.stopped();
        EarthCompass.stopped();
        EarthExplorer.stopped();
        EarthRules.stopped();
    }

    private static final boolean AXIOM = Loader.INSTANCE.hasMod("axiom");

    @SubscribeEvent public static void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        EarthWorlds.tick(event.getServer());
        EarthRules.tick(event.getServer());
        EarthMemory.tick(event.getServer());
        if (AXIOM) AxiomCubes.flush(false);
    }

    // Players ------------------------------------------------------------------------------------

    @SubscribeEvent public static void loggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        EarthWorlds.loggedIn(event.getEntity());
        EarthCompass.loggedIn(event.getEntity());
        if (event.getEntity() instanceof ServerPlayer player) EarthMemory.loggedIn(player);
    }

    @SubscribeEvent public static void respawned(PlayerEvent.PlayerRespawnEvent event) {
        EarthWorlds.respawned(event.getEntity());
        EarthCompass.respawned(event.getEntity());
    }

    @SubscribeEvent public static void changedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) CubicTravel.changedDimension(player, event.getFrom(), event.getTo());
        EarthWorlds.changedDimension(event.getEntity());
        EarthCompass.changedDimension(event.getEntity());
    }

    @SubscribeEvent public static void loggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        EarthWorlds.loggedOut(event.getEntity());
        EarthCompass.loggedOut(event.getEntity());
        EarthExplorer.loggedOut(event.getEntity());
        EarthRules.loggedOut(event.getEntity());
    }
}

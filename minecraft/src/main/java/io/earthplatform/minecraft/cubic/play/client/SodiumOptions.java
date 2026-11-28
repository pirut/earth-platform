package io.earthplatform.minecraft.cubic.play.client;

import com.google.common.collect.ImmutableList;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import io.earthplatform.minecraft.cubic.play.EngineToggles;
import io.earthplatform.minecraft.platform.Loader;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;
import me.jellysquid.mods.sodium.client.gui.options.OptionFlag;
import me.jellysquid.mods.sodium.client.gui.options.OptionGroup;
import me.jellysquid.mods.sodium.client.gui.options.OptionImpl;
import me.jellysquid.mods.sodium.client.gui.options.OptionImpact;
import me.jellysquid.mods.sodium.client.gui.options.OptionPage;
import me.jellysquid.mods.sodium.client.gui.options.control.ControlValueFormatter;
import me.jellysquid.mods.sodium.client.gui.options.control.CyclingControl;
import me.jellysquid.mods.sodium.client.gui.options.control.SliderControl;
import me.jellysquid.mods.sodium.client.gui.options.control.TickBoxControl;
import me.jellysquid.mods.sodium.client.gui.options.storage.OptionStorage;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;

/** The option API shared by Sodium 0.5.13 and Embeddium 0.3.31. */
public final class SodiumOptions {
    private SodiumOptions() {}
    private static final OptionStorage<ForgeConfigSpec> STORAGE = new OptionStorage<>() {
        public ForgeConfigSpec getData() { return EarthConfig.CLIENT_SPEC; }
        public void save() { EarthConfig.CLIENT_SPEC.save(); EarthConfig.apply(EarthConfig.CLIENT_SPEC); }
    };
    public static void addPage(List<OptionPage> pages) { pages.add(earthPage()); }
    public static OptionPage earthPage() {
        ImmutableList.Builder<OptionGroup> groups = ImmutableList.builder();
        var terrain = OptionGroup.createBuilder()
                .add(integer("farDetail", EarthConfig.FAR_DETAIL::get, EarthConfig.FAR_DETAIL::set, 4,
                        io.earthplatform.minecraft.cubic.far.Far.MAX_DETAIL, 1, value -> Component.literal(distance(value)), false))
                .add(OptionImpl.createBuilder(EarthConfig.Sharpness.class, STORAGE)
                        .setName(name("farSharpness")).setTooltip(tooltip("farSharpness"))
                        .setControl(option -> new CyclingControl<>(option, EarthConfig.Sharpness.class,
                                java.util.Arrays.stream(EarthConfig.Sharpness.values()).map(EarthConfig.Sharpness::getTranslatedName).toArray(Component[]::new)))
                        .setBinding((spec, value) -> EarthConfig.FAR_SHARPNESS.set(value), spec -> EarthConfig.FAR_SHARPNESS.get())
                        .setImpact(OptionImpact.HIGH).build())
                .add(integer("farTargetFps", () -> EarthConfig.FAR_TARGET_FPS.get() / 5 * 5, EarthConfig.FAR_TARGET_FPS::set, 0, 240, 5,
                        value -> value == 0 ? Component.translatable("options.off") : Component.translatable("options.framerate", value), false))
                .add(integer("farTexturedLevels", EarthConfig.FAR_TEXTURED_LEVELS::get, EarthConfig.FAR_TEXTURED_LEVELS::set, 0, 8, 1,
                        value -> Component.literal(Integer.toString(value)), true));
        addToggles(terrain, EngineToggles.Group.FAR_TERRAIN);
        groups.add(terrain.build());
        for (EngineToggles.Group group : EngineToggles.Group.values()) {
            if (group == EngineToggles.Group.FAR_TERRAIN) continue;
            var builder = OptionGroup.createBuilder();
            boolean populated = false;
            if (group == EngineToggles.Group.SKY) {
                builder.add(integer("cloudHeight", () -> EarthConfig.CLOUD_HEIGHT.get() / 100 * 100, EarthConfig.CLOUD_HEIGHT::set, 0, 9000, 100,
                        value -> value == 0 ? Component.translatable("earthplatform.sodium.vanillaClouds") : Component.literal(value + " m"), false));
                builder.add(bool("layeredClouds", EarthConfig.LAYERED_CLOUDS::get, EarthConfig.LAYERED_CLOUDS::set));
                populated = true;
            }
            if (addToggles(builder, group) || populated) groups.add(builder.build());
        }
        groups.add(OptionGroup.createBuilder().add(bool("showDownloads", EarthConfig.SHOW_DOWNLOADS::get, EarthConfig.SHOW_DOWNLOADS::set))
                .add(bool("preselectEarth", EarthConfig.PRESELECT_EARTH::get, EarthConfig.PRESELECT_EARTH::set)).build());
        return new OptionPage(Component.literal("Earth Platform"), groups.build());
    }
    private static boolean addToggles(OptionGroup.Builder group, EngineToggles.Group heading) {
        boolean added = false;
        for (EngineToggles.Toggle toggle : EngineToggles.of(EngineToggles.Side.CLIENT, heading)) {
            if (!toggle.sodium()) continue;
            var value = EarthConfig.toggle(toggle);
            var builder = OptionImpl.createBuilder(Boolean.class, STORAGE)
                    .setName(Component.translatable(toggle.langKey())).setTooltip(Component.translatable(toggle.langKey() + ".tooltip"))
                    .setControl(TickBoxControl::new).setBinding((spec, on) -> value.set(on), spec -> value.get()).setImpact(OptionImpact.VARIES);
            if (toggle.when() == EngineToggles.When.RESTART) builder.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
            group.add(builder.build()); added = true;
        }
        return added;
    }
    private static OptionImpl<ForgeConfigSpec, Boolean> bool(String key, Supplier<Boolean> get, Consumer<Boolean> set) {
        return OptionImpl.createBuilder(Boolean.class, STORAGE).setName(name(key)).setTooltip(tooltip(key))
                .setControl(TickBoxControl::new).setBinding((spec, value) -> set.accept(value), spec -> get.get()).setImpact(OptionImpact.LOW).build();
    }
    private static OptionImpl<ForgeConfigSpec, Integer> integer(String key, Supplier<Integer> get, Consumer<Integer> set,
            int min, int max, int step, ControlValueFormatter format, boolean restart) {
        var builder = OptionImpl.createBuilder(Integer.class, STORAGE).setName(name(key)).setTooltip(tooltip(key))
                .setControl(option -> new SliderControl(option, min, max, step, format))
                .setBinding((spec, value) -> set.accept(value), spec -> get.get()).setImpact(OptionImpact.HIGH);
        if (restart) builder.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
        return builder.build();
    }
    /** Forge-only hook. Embeddium linkage stays in the guarded helper. */
    public static void registerEmbeddium() {
        if (Loader.INSTANCE.hasClass("org.embeddedt.embeddium.api.OptionGUIConstructionEvent")) Embeddium.register();
    }
    private static final class Embeddium {
        static void register() { org.embeddedt.embeddium.api.OptionGUIConstructionEvent.BUS.addListener(event -> addPage(event.getPages())); }
    }
    static String distance(int detail) {
        int km = EarthConfig.distanceKm(detail);
        return String.format(Locale.ROOT, "%d km (%d mi)", km, Math.round(km * 0.621371));
    }
    private static Component name(String key) { return Component.translatable("earthplatform.configuration." + key); }
    private static Component tooltip(String key) { return Component.translatable("earthplatform.configuration." + key + ".tooltip"); }
}

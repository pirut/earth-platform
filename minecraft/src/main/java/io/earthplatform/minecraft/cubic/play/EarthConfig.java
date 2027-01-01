package io.earthplatform.minecraft.cubic.play;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.platform.Loader;
import io.earthplatform.minecraft.platform.Platform;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.TranslatableEnum;

/**
 * The player-facing settings, in config/earthplatform-client.toml and earthplatform-common.toml
 * and on the mod's config screen. Engine settings still read their {@code -D} system properties;
 * a property given on the command line wins over the file. NeoForge's config system runs them on
 * both loaders: on Fabric it is Forge Config API Port's copy (a required mod, installed next to it), so the files and
 * the screen are the same. The loader registers the two specs and calls {@link #apply} as they load.
 */
public final class EarthConfig {
    // Client --------------------------------------------------------------------------------------
    public static final ModConfigSpec CLIENT_SPEC;
    public static final ModConfigSpec.IntValue FAR_DETAIL;
    public static final ModConfigSpec.EnumValue<Sharpness> FAR_SHARPNESS;
    /** Which version of the far settings the file holds: below 2, its sharpness is moved once (see {@link #keptSharpness}). */
    public static final ModConfigSpec.IntValue SETTINGS_VERSION;
    public static final ModConfigSpec.IntValue FAR_TARGET_FPS;
    public static final ModConfigSpec.IntValue FAR_TEXTURED_LEVELS;
    public static final ModConfigSpec.BooleanValue SHOW_DOWNLOADS;
    public static final ModConfigSpec.BooleanValue PRESELECT_EARTH;
    public static final ModConfigSpec.BooleanValue GREEN_SLOPES;
    public static final ModConfigSpec.IntValue CLOUD_HEIGHT;
    public static final ModConfigSpec.BooleanValue LAYERED_CLOUDS;
    public static final ModConfigSpec.EnumValue<CloudQuality> CLOUD_QUALITY;
    public static final ModConfigSpec.DoubleValue CLOUD_OPACITY;

    // Common --------------------------------------------------------------------------------------
    public static final ModConfigSpec COMMON_SPEC;
    public static final ModConfigSpec.ConfigValue<String> DEFAULT_HOME;
    public static final ModConfigSpec.ConfigValue<String> DEFAULT_PROJECTION;
    public static final ModConfigSpec.BooleanValue OFFLINE;
    public static final ModConfigSpec.BooleanValue CITIES;
    public static final ModConfigSpec.BooleanValue SATELLITE_IMAGERY;
    public static final ModConfigSpec.IntValue CAVE_LAVA_DEPTH;
    public static final ModConfigSpec.BooleanValue CUSTOM_TREES;
    public static final ModConfigSpec.IntValue CACHE_LIMIT_GB;
    public static final ModConfigSpec.BooleanValue ANYONE_CAN_TRAVEL;
    public static final ModConfigSpec.BooleanValue ANYONE_CAN_USE_HOMES;
    public static final ModConfigSpec.BooleanValue PLAYERS_CHOOSE_START;
    public static final ModConfigSpec.BooleanValue TELEPORT_REQUESTS;
    public static final ModConfigSpec.BooleanValue SHOW_PLAYERS_ON_MAP;
    public static final ModConfigSpec.BooleanValue COUNTRY_NAMES;
    public static final ModConfigSpec.IntValue TRAVEL_LEVELS_PER_1000_KM;
    public static final ModConfigSpec.IntValue TRAVEL_COOLDOWN;
    public static final ModConfigSpec.BooleanValue DAILY_RACE;
    public static final ModConfigSpec.ConfigValue<String> RACE_REWARD;
    public static final ModConfigSpec.IntValue WEB_MAP_PORT;
    public static final ModConfigSpec.ConfigValue<String> WEB_MAP_ADDRESS;
    public static final ModConfigSpec.BooleanValue WARPS;
    public static final ModConfigSpec.BooleanValue RANDOM_TRIPS;
    public static final ModConfigSpec.BooleanValue WHERE_ON_EARTH;
    public static final ModConfigSpec.BooleanValue RACES;
    public static final ModConfigSpec.BooleanValue WEB_MAP;
    public static final ModConfigSpec.BooleanValue SURVIVAL_MAP;
    public static final ModConfigSpec.BooleanValue LOCALIZED_DAY_NIGHT;
    public static final ModConfigSpec.IntValue YEAR_LENGTH_DAYS;
    public static final ModConfigSpec.BooleanValue MODDED_BIOMES;
    public static final ModConfigSpec.IntValue CHUNK_LOADER_CUBES;
    /** {@link #CHUNK_LOADER_CUBES}' default: about 70 forced chunks apart from each other, or a 20 by 20 forced area. */
    public static final int DEFAULT_CHUNK_LOADER_CUBES = 8192;

    /** The settings behind the engine switches (see {@link EngineToggles}), in whichever file each lives. */
    private static final Map<EngineToggles.Toggle, ModConfigSpec.BooleanValue> TOGGLES = new LinkedHashMap<>();

    static {
        ModConfigSpec.Builder client = new ModConfigSpec.Builder();
        FAR_DETAIL = client.comment("How far the far terrain reaches (4 to 48): 4 is about 37 km, 11 about 94 km, 24 about 201 km.",
                        "25 to 48 (up to about 397 km) is the extreme range, for very powerful computers.",
                        "Farther costs memory and video memory and takes longer to fill in. Default 11. Changes at once, without a restart.",
                        "The sharpness setting scales this while playing; this one sets how far the far terrain reaches.")
                .translation(key("farDetail")).defineInRange("detail", 11, 4, Far.MAX_DETAIL);
        FAR_SHARPNESS = client.comment("How sharp far terrain looks: how close coarser levels take over. Changes at once, without a restart.",
                        "Sharper keeps finer voxels further out but takes longer to fill in and uses more memory; Fast fills in quickest. Default Balanced.",
                        "Extreme and Ultra are for very powerful computers: several times the far columns, GPU memory and fill-in time of Balanced,",
                        "and single-digit frame rates even on fast ones, Ultra most of all.")
                .translation(key("farSharpness")).defineEnum("sharpness", Sharpness.BALANCED);
        // Starts at 1: a file saved before it had this gets it so, and is told from one already moved.
        SETTINGS_VERSION = client.comment("Which version of these settings this is; leave it as it is.")
                .translation(key("settingsVersion")).defineInRange("settingsVersion", 1, 1, 2);
        FAR_TARGET_FPS = client.comment("A frame rate to hold, in frames per second, or 0 for off (the default). When set, far terrain sharpness",
                        "steps down, a choice at a time and no lower than Fast, while the game runs slower than this, and back up",
                        "to the sharpness chosen above when there is room again. It never goes sharper than that choice, and it",
                        "leaves the far distance alone.")
                .translation(key("farTargetFps")).defineInRange("targetFrameRate", 0, 0, 240);
        // A new key, so configs saved with the old default of 2 take up the new one.
        FAR_TEXTURED_LEVELS = client.comment("How many far levels are drawn with block textures; further ones use flat colors. Default 8, all of them.")
                .translation(key("farTexturedLevels")).gameRestart().defineInRange("texturedFarLevels", 8, 0, 8);
        SHOW_DOWNLOADS = client.comment("Show a small note while Earth data downloads, and when it can't be reached.")
                .translation(key("showDownloads")).define("showDownloadStatus", true);
        PRESELECT_EARTH = client.comment("Pick the Earth world type when you open Create World.")
                .translation(key("preselectEarth")).define("preselectEarth", true);
        GREEN_SLOPES = client.comment("In Earth worlds, draw the sides of grass, podzol and mycelium blocks like their tops, and like snow under snow,",
                        "near and far, so hills are not crossed by brown lines. Only how blocks are drawn: the world stays the same, and other",
                        "worlds keep their look. A resource pack with its own grass block models keeps those. Changing it on the Earth reloads the resources.")
                .translation(key("greenSlopes")).define("greenSlopes", true);
        CLOUD_HEIGHT = client.comment("Height of the clouds in Earth worlds, in meters above sea level; they also stay at least 1200 m over",
                        "the ground you stand on. 0 keeps vanilla clouds at Y 192. Shader packs draw their own clouds. Default 2500.")
                .translation(key("cloudHeight")).defineInRange("cloudHeight", 2500, 0, 9000);
        LAYERED_CLOUDS = client.comment("Experimental: draw three thick cloud banks at 0.65, 1.5 and 3 times the cloud height, each with its own wind,",
                        "and weather that clears and clouds over, instead of the single deck. Without a shader pack only. Off by default:",
                        "clouds can still cut into mountains, and the high bank can show straight streaks. Changes at once.")
                .translation(key("layeredClouds")).define("layeredClouds", false);
        CLOUD_QUALITY = client.comment("How finely the layered clouds are sampled: Balanced, High or Cinematic (16, 24 or 32 samples a bank).",
                        "Higher costs GPU time. Default High.")
                .translation(key("cloudQuality")).defineEnum("cloudQuality", CloudQuality.HIGH);
        CLOUD_OPACITY = client.comment("The most the layered clouds may hide, from 0.2 to 0.98, so some of the view stays when flying inside a bank. Default 0.72.")
                .translation(key("cloudOpacity")).defineInRange("cloudOpacity", .72, .2, .98);
        defineToggles(client, EngineToggles.Side.CLIENT);
        CLIENT_SPEC = client.build();

        ModConfigSpec.Builder common = new ModConfigSpec.Builder();
        DEFAULT_HOME = common.comment("Where new Earth worlds start when nobody picked a place: a famous place id (see /earth places)",
                        "or \"latitude,longitude\". Singleplayer worlds can pick one on the Create World screen.")
                .translation(key("defaultHome")).define("defaultHome", EarthPlaces.YOSEMITE.id(), value -> value instanceof String text && home(text) != null);
        DEFAULT_PROJECTION = common.comment("Map projection for new Earth worlds: \"web-mercator-v1\" (default, north-up) or \"bte-dymaxion-v1\" (BuildTheEarth upright conformal Modified Airocean, ~1:1 scale worldwide).",
                        "Singleplayer worlds can pick one on the Create World screen.")
                .translation(key("defaultProjection")).define("defaultProjection", MercatorGrid.PROJECTION_ID, value -> value instanceof String text && GlobeProjection.supported(text));
        CITIES = common.comment("Generate cities, roads and farm fields in new dedicated server worlds, from OpenStreetMap and Fields of The World.",
                        "The server downloads map tiles from OpenFreeMap and field outlines from Fields of The World (CC BY 4.0) as places are explored.")
                .translation(key("cities")).define("cities", false);
        OFFLINE = common.comment("Never download Earth data; only places already in the cache generate.")
                .translation(key("offline")).gameRestart().define("offline", false);
        CACHE_LIMIT_GB = common.comment("Largest size of the downloaded Earth data cache, in gigabytes; the least recently used files go first,",
                        "when the game starts and as it grows, never ones this session has used. 0 keeps everything.")
                .translation(key("cacheLimit")).defineInRange("cacheLimitGb", 8, 0, 1024);
        SATELLITE_IMAGERY = common.comment("Color the ground of new Earth worlds from satellite photos (EOX Sentinel-2 cloudless imagery,",
                        "downloaded like the terrain). Off by default; existing worlds keep what they were made with.")
                .translation(key("satelliteImagery")).define("satelliteImagery", false);
        CAVE_LAVA_DEPTH = common.comment("How many blocks under sea level caves in new Earth worlds start to fill with lava (under the sea floor out at sea).",
                        "Default " + SurfaceGenerator.DEFAULT_LAVA_DEPTH + ", as deep under sea level as vanilla's lava lies (about Y -56). Larger puts the lava deeper,",
                        "leaving more dry caves to explore; " + SurfaceGenerator.MOST_LAVA_DEPTH + " leaves almost none. Existing worlds keep the depth they were made with.")
                .translation(key("caveLavaDepth")).defineInRange("caveLavaDepth", SurfaceGenerator.DEFAULT_LAVA_DEPTH, SurfaceGenerator.LEAST_LAVA_DEPTH, SurfaceGenerator.MOST_LAVA_DEPTH);
        CUSTOM_TREES = common.comment("Grow Earth's own tree shapes: climate-adapted regional trees (palms, emergent rainforest canopies, tall boreal pines,",
                        "Mediterranean cypresses and stone pines, savanna baobabs and flat-top acacias, and taller broadleaf oaks and birches),",
                        "giant sequoias, redwoods and firs in their real groves, and leaf caps over bare log tops, all from vanilla blocks.",
                        "Set to false for vanilla Minecraft trees only, near and far. Applies to newly generated land after the world reloads.")
                .translation(key("customTrees")).worldRestart().define("customTrees", true);
        ANYONE_CAN_TRAVEL = common.comment("Let every player use /earth goto. When false, only operators can (singleplayer always can).")
                .translation(key("anyoneCanTravel")).define("anyoneCanTravel", false);
        ANYONE_CAN_USE_HOMES = common.comment("Let every player save a home with /earth sethome and go back with /earth home, and go to the server spawn",
                        "with /earth spawn. When false, only players who may travel can.")
                .translation(key("anyoneCanUseHomes")).define("anyoneCanUseHomes", true);
        PLAYERS_CHOOSE_START = common.comment("Let each new player choose, once, where they start on a globe; they respawn there after that",
                        "when they have no bed. Operators can reset a player's choice with /earth spawn player <name> reset.")
                .translation(key("playersChooseStart")).define("playersChooseStart", false);
        TELEPORT_REQUESTS = common.comment("Let players ask to teleport to each other with /earth tpa and /earth tpahere.")
                .translation(key("teleportRequests")).define("teleportRequests", true);
        SHOW_PLAYERS_ON_MAP = common.comment("Show other players as dots on the travel map and the spawn picker.")
                .translation(key("showPlayersOnMap")).define("showPlayersOnMap", true);
        COUNTRY_NAMES = common.comment("Show \"Now entering <country>\" on screen when a player crosses a border (Natural Earth borders).")
                .translation(key("countryNames")).define("countryNames", true);
        TRAVEL_LEVELS_PER_1000_KM = common.comment("What a trip by command costs players in survival, in experience levels per 1000 km (at least 1).",
                        "Operators and creative players travel free. 0 makes travel free for everyone.")
                .translation(key("travelLevels")).defineInRange("travelLevelsPer1000Km", 0, 0, 1000);
        TRAVEL_COOLDOWN = common.comment("Seconds a survival player waits between trips by command. 0 for none.")
                .translation(key("travelCooldown")).defineInRange("travelCooldownSeconds", 0, 0, 86_400);
        DAILY_RACE = common.comment("Start a race to a random famous place each day (UTC) once someone is online. Operators can always start one with /earth race start.")
                .translation(key("dailyRace")).define("dailyRace", false);
        RACE_REWARD = common.comment("The race winner's prize: an item and a count, such as \"minecraft:diamond 5\". Empty for none.")
                .translation(key("raceReward")).define("raceReward", "minecraft:diamond 5");
        WARPS = common.comment("Let players use the server's warps (/earth warp). Operators make them with /earth setwarp.")
                .translation(key("warps")).define("warps", true);
        RANDOM_TRIPS = common.comment("Let players take random trips to land with /earth random.")
                .translation(key("randomTrips")).define("randomTrips", true);
        WHERE_ON_EARTH = common.comment("Allow Where on Earth guessing rounds (/earth guess).")
                .translation(key("whereOnEarth")).define("whereOnEarth", true);
        RACES = common.comment("Allow races to famous places (/earth race).")
                .translation(key("races")).define("races", true);
        WEB_MAP = common.comment("Serve a live web map of the players at http://<server>:<webMapPort>/ for sharing outside the game.",
                        "It shows player names and where they are to anyone who can reach the port.")
                .translation(key("webMap")).define("webMap", false);
        WEB_MAP_PORT = common.comment("The web map's port.")
                .translation(key("webMapPort")).defineInRange("webMapPort", 8123, 1, 65_535);
        WEB_MAP_ADDRESS = common.comment("The address the web map answers on: 0.0.0.0 for every network the server is on,",
                        "127.0.0.1 for this computer only, or one of the server's own IP addresses.")
                .translation(key("webMapAddress")).define("webMapAddress", "0.0.0.0");
        SURVIVAL_MAP = common.comment("Let players who can't use the travel map open the map (N) anyway, to look around and point a compass",
                        "at a spot, a famous place, their home or another player (/earth compass). It never moves anyone.")
                .translation(key("survivalMap")).define("survivalMap", true);
        LOCALIZED_DAY_NIGHT = common.comment("Progress the day/night cycle from each spot's real longitude, latitude and season,",
                        "so players in Australia and Canada see different times of day and opposite seasons. Off keeps one shared sky everywhere.")
                .translation(key("localizedDayNight")).define("localizedDayNight", false);
        YEAR_LENGTH_DAYS = common.comment("In-game days in one full seasonal year when localizedDayNight is on (longer summer days and shorter winter days,",
                        "flipped between hemispheres). 0 keeps equal 12-hour days and nights everywhere. Default 96.")
                .translation(key("yearLengthDays")).defineInRange("yearLengthDays", EarthSolar.DEFAULT_YEAR_DAYS, 0, 3650);
        MODDED_BIOMES = common.comment("Use realistic biomes and surface blocks from installed biome mods (such as Biomes O' Plenty, Regions Unexplored",
                        "and Oh The Biomes We've Gone) where they fit Earth's climates and landscapes. When false, Earth worlds use vanilla biomes and blocks only.")
                .translation(key("moddedBiomes")).define("moddedBiomes", true);
        CHUNK_LOADER_CUBES = common.comment("Most Earth cubes (16x16x16 blocks) that chunk loaders may keep loaded while no player is near:",
                        "/forceload, Nether portal tickets and mods' chunk loaders. A forced chunk keeps 117 cubes (its ring, 96 blocks up and down);",
                        "loaders past the limit keep only their vanilla chunk, and operators are told. 0 keeps none.")
                .translation(key("chunkLoaderCubeLimit")).defineInRange("chunkLoaderCubeLimit", DEFAULT_CHUNK_LOADER_CUBES, 0, 262_144);
        defineToggles(common, EngineToggles.Side.COMMON);
        COMMON_SPEC = common.build();
    }

    private EarthConfig() {}

    /** One section a group, one on/off setting a toggle, named for the screens by language keys. */
    private static void defineToggles(ModConfigSpec.Builder builder, EngineToggles.Side side) {
        for (EngineToggles.Group group : EngineToggles.Group.values()) {
            var toggles = EngineToggles.of(side, group);
            if (toggles.isEmpty()) continue;
            builder.comment(group.label + ": engine switches that are also -Dearthplatform... flags (see docs/FLAGS.md)").translation(key("group." + group.key)).push(group.key);
            for (EngineToggles.Toggle toggle : toggles) {
                builder.comment("Same as -D" + toggle.systemProperty() + "=" + !toggle.defaultValue() + " on the command line, which wins over this setting.",
                        toggle.when() == EngineToggles.When.RESTART ? "Takes effect when the game starts." : "Takes effect for worlds made after the change.");
                builder.translation(toggle.langKey());
                if (toggle.when() == EngineToggles.When.RESTART) builder.gameRestart();
                TOGGLES.put(toggle, builder.define(toggle.key(), toggle.defaultValue()));
            }
            builder.pop();
        }
    }

    /** The setting that switches an engine flag. */
    public static ModConfigSpec.BooleanValue toggle(EngineToggles.Toggle toggle) { return TOGGLES.get(toggle); }

    /** Layered cloud sampling choices; {@code CloudVolume} turns them into samples per bank. */
    public enum CloudQuality implements TranslatableEnum {
        BALANCED, HIGH, CINEMATIC;

        @Override public Component getTranslatedName() { return Component.translatable(key("cloudQuality." + name().toLowerCase(java.util.Locale.ROOT))); }
    }

    /**
     * Far terrain sharpness choices, as scales of the detail (see {@link Far#sharpness}).
     * Even the default keeps each level a bit past where it would turn to blurry squares on screen,
     * since far terrain drawn as blocks shows its block size far more than smooth ground did.
     * Extreme and Ultra, past {@link Far#EXTREME_SCALE}, are for very powerful computers and big
     * screens: far voxels about 0.4 and 0.3 times Balanced's size on screen at the default
     * distance, at about 4.6 and 7.8 times its far columns.
     */
    public enum Sharpness implements TranslatableEnum {
        FAST(1.0), BALANCED(1.3), SHARP(1.6), SHARPEST(2.0), SHARPEST_PLUS(Far.EXTREME_SCALE), EXTREME(3.0), ULTRA(4.0);

        final double scale;

        Sharpness(double scale) { this.scale = scale; }

        @Override public Component getTranslatedName() { return Component.translatable(key("farSharpness." + name().toLowerCase(java.util.Locale.ROOT))); }
    }

    /** How far the far terrain reaches with a detail setting, in kilometers where a block is a meter. */
    public static int distanceKm(int detail) {
        return (int) Math.round((2 * detail + 1) * (double) Far.width(Far.MAX_LEVEL) / 1000.0);
    }

    /** Sets the far terrain's distance from a screen in game: saved to the file and in effect at once. */
    public static void setDetail(int detail) {
        if (FAR_DETAIL.get() != detail) {
            FAR_DETAIL.set(detail);
            CLIENT_SPEC.save();
        }
        Far.detail(detail);
    }

    /** Sets the far terrain's sharpness from a screen in game: saved to the file and in effect at once. */
    public static void setSharpness(Sharpness sharpness) {
        FAR_SHARPNESS.set(sharpness);
        CLIENT_SPEC.save();
        steps = 0;
        applySharpness();
    }

    /**
     * How many choices below the one chosen the far terrain's sharpness is held for now, to keep
     * the frame rate asked for (see {@link #FAR_TARGET_FPS}); 0 when nothing holds it down.
     */
    private static volatile int steps;

    public static int sharpnessSteps() { return steps; }

    /** The most {@link #sharpnessSteps} the choice made leaves: down to Fast. */
    public static int mostSharpnessSteps() { return FAR_SHARPNESS.get().ordinal(); }

    /** Holds the sharpness that many choices below the one chosen, in effect at once; never saved. */
    public static void sharpnessSteps(int below) {
        // None held needs no look at the choice made, so it can be let go of before the config is read.
        int now = below <= 0 ? 0 : Math.min(below, mostSharpnessSteps());
        if (now == steps) return;
        steps = now;
        applySharpness();
    }

    private static void applySharpness() {
        Sharpness[] all = Sharpness.values();
        Far.sharpness(all[Math.max(0, FAR_SHARPNESS.get().ordinal() - steps)].scale);
    }

    /**
     * The sharpness that keeps a setting from before version 2 as sharp as it was: then the normal choices scaled the
     * whole distance, up to {@link Far#NORMAL_DETAIL} columns, now no more of it than {@link Far#DEFAULT_DETAIL}. The
     * first choice with the middle it had, or the next one wider; {@code sharpness} itself where nothing changed.
     */
    static Sharpness keptSharpness(Sharpness sharpness, int detail) {
        int reached = Math.clamp(detail, 4, Far.MAX_DETAIL);
        if (reached <= Far.DEFAULT_DETAIL || sharpness.scale > Far.EXTREME_SCALE) return sharpness;
        long had = Math.clamp(Math.round(Math.min(reached, Far.NORMAL_DETAIL) * sharpness.scale), 4, Far.NORMAL_DETAIL);
        for (Sharpness choice : Sharpness.values())
            if (Far.hole(choice.scale, reached) >= had) return choice;
        return sharpness;
    }

    /** Moves a file from before version 2 once, by the distance it starts with: the command line's where given. */
    private static void keepPicture() {
        if (SETTINGS_VERSION.get() >= 2) return;
        int detail = FROM_COMMAND_LINE.contains("earthplatform.far.detail")
                ? Integer.getInteger("earthplatform.far.detail", Far.DEFAULT_DETAIL) : FAR_DETAIL.get();
        FAR_SHARPNESS.set(keptSharpness(FAR_SHARPNESS.get(), detail));
        SETTINGS_VERSION.set(2);
        CLIENT_SPEC.save();
    }

    private static String key(String name) { return EarthPlatformMod.MOD_ID + ".configuration." + name; }

    /** Settings for a home written as a place id or "latitude,longitude", or null when it is neither. */
    public static EarthSettings home(String text) {
        return home(text, MercatorGrid.PROJECTION_ID);
    }

    /** Settings for a home written as a place id or "latitude,longitude" under the given projection, or null when invalid. */
    public static EarthSettings home(String text, String projection) {
        var place = EarthPlaces.byId(text.trim());
        if (place.isPresent()) return EarthSettings.at(place.get().latitude(), place.get().longitude(), projection);
        String[] parts = text.split(",");
        if (parts.length != 2) return null;
        try { return EarthSettings.at(Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim()), projection); }
        catch (RuntimeException invalid) { return null; }
    }

    /** Hands the file's values to the engine through its system properties, unless the command line set them. Runs on loading and reloading. */
    public static void apply(ModConfig config) {
        if (config.getSpec() == CLIENT_SPEC) {
            keepPicture();
            property("earthplatform.far.detail", Integer.toString(FAR_DETAIL.get()));
            if (!FROM_COMMAND_LINE.contains("earthplatform.far.detail")) Far.detail(FAR_DETAIL.get());
            property("earthplatform.far.textured", Integer.toString(FAR_TEXTURED_LEVELS.get()));
            property("earthplatform.clouds.layered", Boolean.toString(LAYERED_CLOUDS.get()));
            property("earthplatform.clouds.quality", CLOUD_QUALITY.get().name().toLowerCase(java.util.Locale.ROOT));
            property("earthplatform.clouds.opacity", Double.toString(CLOUD_OPACITY.get()));
            steps = Math.min(steps, mostSharpnessSteps());
            applySharpness();
            applyToggles(EngineToggles.Side.CLIENT);
        } else if (config.getSpec() == COMMON_SPEC) {
            property("earthplatform.earth.offline", Boolean.toString(OFFLINE.get()));
            property("earthplatform.earth.imagery", Boolean.toString(SATELLITE_IMAGERY.get()));
            property("earthplatform.earth.caveLavaDepth", Integer.toString(CAVE_LAVA_DEPTH.get()));
            applyToggles(EngineToggles.Side.COMMON);
            // An edited file takes effect on a running server at once, as /earth settings does.
            var server = Platform.INSTANCE.currentServer();
            if (server != null) server.execute(() -> EarthToggles.changed(server));
        }
    }

    /** The sides whose settings the loader has loaded once: the first load is the start, later ones are edits. */
    private static final Set<EngineToggles.Side> LOADED = EnumSet.noneOf(EngineToggles.Side.class);

    /** Sets the engine switches' properties from the file just loaded; see {@link EngineToggles}. */
    private static synchronized void applyToggles(EngineToggles.Side side) {
        boolean startup = LOADED.add(side);
        boolean early = EngineToggles.preloaded();
        var late = EngineToggles.apply(System.getProperties(), EngineToggles.commandLine(), EngineToggles.of(side),
                toggle -> TOGGLES.get(toggle).getRaw(), startup, early);
        if (startup) EngineToggles.warnLate(late, early, EarthPlatformMod.LOGGER::warn);
    }

    /** Engine properties given on the command line, which the file never overrides. */
    private static final java.util.Set<String> FROM_COMMAND_LINE = java.util.stream.Stream.of(
            "earthplatform.far.detail", "earthplatform.far.textured", "earthplatform.clouds.layered", "earthplatform.clouds.quality",
            "earthplatform.clouds.opacity", "earthplatform.earth.offline", "earthplatform.earth.imagery", "earthplatform.earth.caveLavaDepth")
            .filter(key -> System.getProperty(key) != null).collect(java.util.stream.Collectors.toUnmodifiableSet());

    /** Sets satellite imagery from the Create World screen: saved to the file and in effect for the next new world. */
    public static void setImagery(boolean on) {
        SATELLITE_IMAGERY.set(on);
        COMMON_SPEC.save();
        property("earthplatform.earth.imagery", Boolean.toString(on));
    }

    /** Turns the layered clouds on or off from a screen in game: saved to the file and in effect at once. */
    public static void setLayeredClouds(boolean on) {
        LAYERED_CLOUDS.set(on);
        CLIENT_SPEC.save();
        property("earthplatform.clouds.layered", Boolean.toString(on));
    }

    /** Whether new worlds get satellite imagery, counting a command-line setting. */
    public static boolean imagery() { return Boolean.getBoolean("earthplatform.earth.imagery"); }

    /** Whether Earth worlds grow custom regional tree shapes instead of classic vanilla trees alone. */
    public static boolean customTrees() { return COMMON_SPEC.isLoaded() ? CUSTOM_TREES.get() : CUSTOM_TREES.getDefault(); }

    /** Whether installed biome mods' realistic biomes and surface blocks are used. */
    public static boolean moddedBiomes() {
        try { return COMMON_SPEC.isLoaded() ? MODDED_BIOMES.get() : true; }
        catch (RuntimeException unloaded) { return true; }
    }

    private static void property(String key, String value) {
        if (!FROM_COMMAND_LINE.contains(key)) System.setProperty(key, value);
    }

    /** Common setup, once the config has loaded. */
    public static void setup() {
        io.earthplatform.geography.globe.DiskCache.log = EarthPlatformMod.LOGGER::info;
        io.earthplatform.geography.globe.DiskCache.limit(Loader.INSTANCE.gameDir().resolve("earthplatform").resolve("cache"), (long) CACHE_LIMIT_GB.get() << 30);
    }
}

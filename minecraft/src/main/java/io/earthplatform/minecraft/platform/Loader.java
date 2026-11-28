package io.earthplatform.minecraft.platform;

import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * What the game code asks of the mod loader, Forge or Fabric, before and outside the game: which
 * mods are installed and where the game folder is. Safe from mixin plugins, which run before any
 * Minecraft class may load, so nothing here names one. The game-side calls are in {@link Platform}.
 */
public interface Loader {
    Loader INSTANCE = load(Loader.class);

    /** "forge" (Forge, and NeoForge 47.1, which names itself forge) or "fabric". */
    String name();

    /** That loader's own version, such as a Forge build or a Fabric Loader build. */
    String version();

    boolean isModLoaded(String modId);

    /**
     * Whether {@code modId} is installed, including a mod whose constructor has not run yet.
     * {@link #isModLoaded} can still be false while this process is constructing mods.
     */
    boolean hasMod(String modId);

    /** Whether a class file is in an installed mod's jar or on the class path, without loading it. */
    boolean hasClass(String className);

    /**
     * Maps an intermediary class name ({@code a.b.C}) to this runtime's name. Forge runs Mojang
     * class names directly; Fabric translates from intermediary through its mapping resolver.
     */
    default String runtimeClassName(String intermediary, String mojang) { return mojang; }

    /**
     * Maps an intermediary method name on {@code intermediaryOwner} (dotted) with an intermediary
     * descriptor to this runtime's name. Forge returns {@code mojang}, right only in a dev run: a
     * Forge 1.20.1 release runs SRG member names, so code that looks up Minecraft members by name
     * there must carry the SRG name itself. (Axiom, the one caller, has no Forge 1.20.1 build.)
     */
    default String runtimeMethodName(String intermediaryOwner, String intermediaryName, String intermediaryDesc, String mojang) {
        return mojang;
    }

    /** The game folder: config, saves and the Earth data cache live under it. */
    Path gameDir();

    /** Whether this is the game client (true in singleplayer too), not a dedicated server. */
    boolean isClient();

    /** A mod that asks renderers for flawless frames, and where to hand it a renderer's switch. */
    record FlawlessRequester(String modId, Consumer<Function<String, Consumer<Boolean>>> accept) {}

    /** The installed mods that ask for flawless frames (FREX's convention, which each loader declares its own way). */
    List<FlawlessRequester> flawlessFrameRequesters();

    /** The one implementation the loader's half of the mod ships, in META-INF/services. */
    static <T> T load(Class<T> type) {
        return ServiceLoader.load(type, type.getClassLoader()).findFirst()
                .orElseThrow(() -> new IllegalStateException("No " + type.getSimpleName() + " for this mod loader"));
    }
}

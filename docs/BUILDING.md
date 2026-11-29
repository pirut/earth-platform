# Building and testing

This is the `mc/1.20.1` branch: Earth Platform for Minecraft 1.20.1 on Forge, NeoForge and Fabric. `main` is the Minecraft 1.21.1 line, with its own copy of this page.

The mod is one Gradle project in `minecraft/`, which builds one jar for both Forge 1.20.1 and NeoForge 1.20.1 (NeoForge's 1.20.1 line, 47.1.x, is a fork of Forge 47.1 and still loads Forge mods). It also compiles the pure Java code in `geography/` as an extra source folder, so there is a single jar. A second project in `fabric/` builds the Fabric jar from the same sources plus a little Fabric glue; see [Fabric](#fabric).

## What you need

- JDK 21 for Gradle, and JDK 17 for the mod: Minecraft 1.20.1 runs on Java 17, so both projects compile with a Java 17 toolchain. `minecraft/scripts/gradle.sh` runs Gradle on 21 and hands Gradle Homebrew's `openjdk@17` and `openjdk@21` when they are installed; elsewhere, point `org.gradle.java.installations.paths` (or `fromEnv`) at a JDK 17. The Forge project can also download one through the Foojay resolver.
- Gradle 9.2.1, through the wrapper in `minecraft/` or your own install. A fresh clone has no `gradle-wrapper.jar` (the `*.jar` ignore rule catches it), so run `gradle wrapper` once in `minecraft/` or call an installed Gradle 9.2.1 directly. `scripts/gradle.sh` finds the wrapper's Gradle in its download cache when it can.
- Network access to Maven Central, `maven.minecraftforge.net` and Mojang's download hosts. Gradle fetches Minecraft 1.20.1 and Forge 47.1.47, the build the jar compiles against: every Forge API the mod calls is in both Forge 47.1 to 47.4 and NeoForge 47.1.106, so one jar runs on both.
- Three files you download yourself, because the mod builds against them but never bundles them. Every build task checks their SHA-256 first. Embeddium and Oculus are the Forge ports of Sodium and Iris:

| Environment variable | File | SHA-256 |
| --- | --- | --- |
| `EARTH_INSTALLED_EMBEDDIUM_JAR` | [embeddium-0.3.31+mc1.20.1.jar](https://cdn.modrinth.com/data/sk9rgfiA/versions/UTbfe5d1/embeddium-0.3.31%2Bmc1.20.1.jar) | `eed3d1325f2acc2fd4e69bb495e5ccb91d962126ac5330f0582ebc2a3daf47fb` |
| `EARTH_INSTALLED_OCULUS_JAR` | [oculus-mc1.20.1-1.8.0.jar](https://cdn.modrinth.com/data/GchcoXML/versions/iQ1SwGc3/oculus-mc1.20.1-1.8.0.jar) | `0945df0cba0f62b3901dd80c3268e5311b770ece78c78037a45db12ac0425fef` |
| `EARTH_INSTALLED_SHADER_PACK` | [photon_v1.3b.zip](https://cdn.modrinth.com/data/lLqFfGNs/versions/gUv7fBPN/photon_v1.3b.zip), unmodified | `120897768eaa8cb1f14a3e98f88dff009ae3204ee3b96904a4fe8586edfc1ead` |

Set each variable to the file's absolute path, or pass the same paths as `-PinstalledEmbeddiumJar=`, `-PinstalledOculusJar=` and `-PinstalledShaderPack=`.

## Build

From the repository root:

```sh
./minecraft/scripts/gradle.sh build verifyShimArtifact
```

The jar is `minecraft/build/libs/earthplatform-<version>.jar` (for example `earthplatform-0.1.0-beta.87.jar`; the version is `mod_version` in `minecraft/gradle.properties`). That one file is the whole mod, for Forge and NeoForge alike. It is reobfuscated to SRG names, carries its Mixin refmap (`earthplatform.refmap.json`) and names its mixin configs in `META-INF/MANIFEST.MF` (`MixinConfigs`), and bundles MixinExtras in `META-INF/jarjar/`. `verifyShimArtifact` runs the full test suite, then checks that no Embeddium, Oculus or Photon file leaked into the jar or onto a runtime classpath. `scripts/gradle.sh` also passes an `HTTPS_PROXY` on to Java when one is set.

## Test

```sh
./minecraft/scripts/gradle.sh test --continue
```

The unit tests run in about ten minutes, and all should pass. They run on plain JUnit with Minecraft and Forge on the class path but no game loaded; `ForgeTestBootstrap` (a JUnit launcher listener in `minecraft/src/test`) does the part of Forge's registry setup the tests need, which Forge would otherwise do when the game loads. The tests include `GlobeTest`, a harness for the Earth data code that serves synthetic tiles from a local HTTP server. GitHub runs the same build and tests on every pull request into `mc/1.20.1`, and boots a dedicated server on Forge, NeoForge and Fabric with the built jars (`.github/workflows/ci.yml`). Publishing is separate: a pull request labeled `build` that merges into `mc/1.20.1` releases the newest build as `combined-NN-mc1.20.1`, and when the repository has a `MODRINTH_TOKEN` secret that release uploads the jars to Modrinth as `<version>+mc1.20.1` and `<version>+mc1.20.1-fabric` (`.github/workflows/release.yml`). How to open that pull request is in [Shipping a build](release/RELEASE-DAY.md#shipping-a-build).

Headless checks: `runServer` boots a dedicated development server, and `runGameTestServer` is the same server with Forge's game-test hook (`forge.enabledGameTestNamespaces=earthplatform`), which runs the Earth Platform game tests and exits. The Fabric project has `runServer` too.

## Try it in game

Install the jar into a Forge 47.4.29 (any 47.1.47 or newer) or NeoForge 47.1.106 instance for Minecraft 1.20.1 and create a new Earth world. Use a fresh world after any change to terrain generation, because a world keeps the data choices it was made with. Downloaded Earth data lands in `earthplatform/cache` inside the game folder.

## Fabric

`fabric/` builds `fabric/build/libs/earthplatform-fabric-<version>.jar` with Fabric Loom. It compiles `minecraft/src/main` and `geography/` as they are, with the Fabric glue in `fabric/src/main/java`, and takes its version from `minecraft/gradle.properties`. It needs Gradle 9.5 or newer (CI uses 9.8.2), the same JDK 21 and 17, and the Fabric builds of Iris and Sodium for 1.20.1, checked by SHA-256 like the Forge inputs:

| Environment variable | File | SHA-256 |
| --- | --- | --- |
| `EARTH_INSTALLED_FABRIC_IRIS_JAR` | [iris-1.7.6+mc1.20.1.jar](https://cdn.modrinth.com/data/YL57xq9U/versions/s5eFLITc/iris-1.7.6%2Bmc1.20.1.jar) | `9eb15e563e0c9ae6eff15b7863f8432dd290cf9f724c7373e9b15b14aa829ed5` |
| `EARTH_INSTALLED_FABRIC_SODIUM_JAR` | [sodium-fabric-0.5.13+mc1.20.1.jar](https://cdn.modrinth.com/data/AANobbMI/versions/OihdIimA/sodium-fabric-0.5.13%2Bmc1.20.1.jar) | `688c26029ce69f0b1f7cf936866656ca6723228ac46c4aef5b5f793b1e6abd22` |

```sh
EARTH_GRADLE_PROJECT=../fabric ./minecraft/scripts/gradle.sh build
```

The Fabric jar bundles [Forge Config API Port](https://github.com/Fuzss/forgeconfigapiport) 8.0.3 in `META-INF/jars/`, and needs Fabric Loader 0.16.14 or newer and Fabric API 0.92 or newer for 1.20.1.

Shared code reaches the loader only through `io.earthplatform.minecraft.platform` (`Loader`, `Platform`, `ClientPlatform`, `Payloads`), which each loader fills in through `META-INF/services`. The Forge side lives in `minecraft/src/forge` (event subscribers, payload registration, Forge-only mixins in `earthplatform.forge.mixins.json`); the Fabric side in `fabric/src/main` (Fabric API callbacks and the mixins Fabric needs for hooks Forge provides as events, in `earthplatform.fabric.mixins.json`). Config files use Forge's config classes on both, through Forge Config API Port on Fabric. Compatibility mixins for other mods (`mixin/compat`) run on Forge and NeoForge; on Fabric only those named in `OptionalMixins.ON_FABRIC`, and the two in `OptionalMixins.FABRIC_ONLY` run on Fabric alone. On Forge and NeoForge, Create's build-height calls are rewritten by `earthplatform.create.mixins.json` (`CreateHeightMixins`), which `fabric.mod.json` does not register.

### Mixin rules on 1.20.1

- Forge 47 and NeoForge 47.1 ship Mixin 0.8.5. It cannot inject into an interface, so a hook on an interface's default method is a class mixin that overrides it (and calls `Interface.super`); see `CubicLevelReaderMixin`. An accessor interface may hold only `@Accessor` and `@Invoker` methods, so helpers built on one live outside the mixin package (`portal/NetherPortalInfo`).
- The annotation processor cannot see synthetic lambda methods, so it cannot map them to SRG names for the refmap. A shared mixin that targets a lambda sets `remap = false`, lists the lambda by name only (no descriptor, since an unmapped one keeps Mojang class names that Fabric's runtime lacks): its source name (Forge dev), SRG name (Forge and NeoForge at runtime) and Fabric intermediary name, and marks the handler `@SuppressWarnings("target")`; see `CubicJetTickMixin`. Take the SRG name from `minecraft/build/moddev/artifacts/namedToIntermediate.tsrg`.
- An injector's handler is static exactly when its target method is. Mixin 0.8.5 refuses a static `@Redirect` on an instance method's field read, where Fabric's newer Mixin lets it through, so a mismatch only breaks Forge and NeoForge, and only once the target class loads. CI's server boots set `-Dearthplatform.auditMixins=true`, which force-loads every mixin target once the server is up, to catch these.
- A mixin that overrides an interface's default on a class (Level overrides `LevelReader`'s, since Mixin 0.8.5 cannot inject into an interface) must not call `Interface.super`: Mixin 0.8.5 moves that call onto the target class as an interface call, which throws `IncompatibleClassChangeError` the first time it runs. Write out the default's own body; `MixinSuperCallTest` checks every mixin.
- A mixin config plugin that rewrites bytecode itself (`CreateHeightMixins`) sees SRG names on Forge and NeoForge at runtime but Mojang names in a dev run and the unit tests, so it matches both; `CreateHeightMixins.srg` takes its names from `namedToIntermediate.tsrg`.
- A hook that exists on only one loader goes in that loader's mixin config: Fabric's `ServerPlayer` overrides `changeDimension(ServerLevel)`, Forge's only has the teleporter overload, so the player portal hook is `fabric/.../mixin/PlayerPortalMixin`.

## Where things are

Start with the `package-info.java` in each package: it says what the package does and which classes to read first.

| Path | What it is |
| --- | --- |
| `minecraft/src/forge/java/io/earthplatform/minecraft/forge` | The Forge and NeoForge entry point (`EarthPlatformForge`) and every Forge event the mod listens to (`ForgeEvents`, `ForgeClientEvents`) |
| `fabric/src/main/java/io/earthplatform/minecraft/fabric` | The Fabric entry points (`EarthPlatformFabric`, `EarthPlatformFabricClient`) and their mixins |
| `minecraft/src/main/java/io/earthplatform/minecraft/platform` | What shared code asks of the loader |
| `.../minecraft/cubic` | The cubic world engine: cubes from Y -16384 to 16383, how they are made, saved, lit and sent (`ServerCubeWorld`, `CubeWorld`, `CubeStorage`, `CubicEvents`) |
| `.../minecraft/cubic/gen` | Terrain shared by every cubic world: `SurfaceGenerator` turns column heights into cubes; caves, rock layers, plants, trees and vanilla structures |
| `.../minecraft/cubic/earth` | The real Earth: `EarthGenerator` decides every column's height, water and surface from the Earth data |
| `.../minecraft/cubic/far` | Far terrain on the server: the voxel pyramid (`Far`) and the workers that make its columns (`FarServer`) |
| `.../minecraft/cubic/client` | Drawing: near cubes (`CubeRenderer`), far terrain (`FarRenderer`, `FarMesher` and `FarColumnMesh`, `FarGpu`, `FarShaders`) and shader pack support (`FarLod`, `PhotonCompat`) |
| `.../minecraft/cubic/net` | Cube and far column traffic, and the pacing for remote players |
| `.../minecraft/cubic/play` | What players and operators use: the Earth world type, settings, `/earth` commands, spawns, the travel map, games. Screens are in `play/client` |
| `.../minecraft/cubic/mixin` | Hooks into vanilla, Forge, Oculus/Iris and Embeddium/Sodium, listed in `src/main/resources/earthplatform.cubic.mixins.json`; `mixin/compat` hooks into optional mods |
| `.../minecraft/cubic/compat`, `portal`, `jet` | Other mods, Nether and End travel, the jet stream |
| `geography/src/main/java/io/earthplatform/geography/globe` | The Earth data, with no Minecraft code: elevation tiles and national layers, land cover, climate, rivers, imagery, and their download and cache code |
| `minecraft/src/test` | Unit tests, and `GlobeTest`, which runs the Earth data code against a local tile server. `CubicBench` (opt-in, set `EARTH_BENCH`) prints a world fingerprint for checking that a change leaves generation alone |
| [docs/FLAGS.md](FLAGS.md) | Every `-Dearthplatform.*` developer flag |
| [ROADMAP.md](../ROADMAP.md) | How the engine works and what comes next |

### Changing things safely

- A world pins its generator and data sources when it is made. Anything that changes generation needs a fresh world to see, and changes every world made after it.
- Seed salts, hash functions, saved ids, network payload ids, cache folder names, mixin class names and flag names are read by saved worlds, other clients or the mixin system. Keep them as they are unless you mean to break compatibility.
- Before and after a generation change, compare `CubicBench` fingerprints: `EARTH_BENCH=<cache folder> ./minecraft/scripts/gradle.sh test --tests '*CubicBench' --rerun -i`.

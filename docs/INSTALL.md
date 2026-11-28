# Installing Earth Platform for Minecraft 1.20.1

This page is for the Minecraft 1.20.1 builds, made on the `mc/1.20.1` branch. Their releases are tagged `combined-NN-mc1.20.1` on the [Releases page](https://github.com/pirut/earth-platform/releases?q=mc1.20.1&expanded=true) and are listed for 1.20.1 on Modrinth and CurseForge. For Minecraft 1.21.1, see the install guide on `main`.

## What you need

- Minecraft: Java Edition **1.20.1** and **Java 17** (the Minecraft Launcher brings its own)
- **Forge 47.4.29** (any Forge 47.1.47 or newer works), or **NeoForge 47.1.106** for 1.20.1, or **Fabric Loader 0.16.14** or newer with **Fabric API** 0.92 or newer (see [Fabric](#fabric)). Forge and NeoForge take the same jar.
- At least **4 GB** of memory for the game; at least **6 GB** if you use shaders such as Photon or raise the far terrain detail (on an M4 Pro Mac with Photon, 4 GB gave 8 to 18 fps where 6 GB gave 36 to 60)
- An internet connection the first time you visit each place
- A few GB of free disk space for downloaded Earth data (the limit is a setting)

## The quick way: an install pack

Each 1.20.1 release comes with two pack files, `earth-platform-forge-<build>.mrpack` and `earth-platform-fabric-<build>.mrpack`. A pack sets up Minecraft 1.20.1, the mod loader, Earth Platform, its shader mods (Embeddium and Oculus on Forge, Sodium and Iris on Fabric) and the Photon shader pack in one step, with Photon switched on.

1. Download one of the two files from the newest [1.20.1 release](https://github.com/pirut/earth-platform/releases?q=mc1.20.1&expanded=true). Either works; pick Forge if you have no preference.
2. Open it with a launcher that reads Modrinth packs: in the Modrinth App, **Add instance → From file**; in Prism Launcher, **Add Instance → Import** (or drag the file onto the window); in ATLauncher, **Import**.
3. Set the instance's memory to **6 GB** (a pack can't set this for you), then press Play. Singleplayer → Create New World: the world type is already **Earth**.

The pack holds the Earth Platform jar itself. The shader mods and Photon are not copied into it: your launcher downloads each from its own Modrinth page. The rest of this page is the same setup by hand.

## Install

1. Download the [Forge 1.20.1-47.4.29 installer](https://maven.minecraftforge.net/net/minecraftforge/forge/1.20.1-47.4.29/forge-1.20.1-47.4.29-installer.jar) (or the [NeoForge 1.20.1-47.1.106 installer](https://maven.neoforged.net/releases/net/neoforged/forge/1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar)), run it and choose **Install client**.
2. Open the Minecraft Launcher. Under **Installations**, edit the new Forge profile, open **More options** and change `-Xmx2G` in **JVM arguments** to `-Xmx4G` (or more).
3. Start the profile once so it creates its folders, then quit.
4. Put the Earth Platform jar into the `mods` folder of your game directory:
   - Windows: `%APPDATA%\.minecraft\mods`
   - macOS: `~/Library/Application Support/minecraft/mods`
   - Linux: `~/.minecraft/mods`
5. Start the game. Singleplayer → Create New World: the world type is already **Earth**. Press **Customize** to pick a starting place.

Other launchers (Prism, Modrinth App, CurseForge App, MultiMC): make a Forge 47.4.29 or NeoForge 47.1.106 instance for 1.20.1, add the jar, and set the memory to 4 GB or more (6 GB or more with shaders). Prism defaults to 4 GB, so raise it if you use Photon.

## Fabric

The Fabric jar is the same mod for the Fabric loader; worlds, settings and servers work the same way. It is named `earthplatform-fabric-<version>.jar` on the Releases page.

1. Run the [Fabric installer](https://fabricmc.net/use/installer/) for Minecraft 1.20.1 (Fabric Loader 0.16.14 or newer), or make a Fabric 1.20.1 instance in Prism, the Modrinth App or MultiMC.
2. Put [Fabric API](https://modrinth.com/mod/fabric-api/version/0.92.12+1.20.1) (0.92 or newer for 1.20.1) and the Earth Platform Fabric jar in `mods`, and give the game 4 GB or more (6 GB or more with shaders). The jar brings its own copy of Forge Config API Port.
3. For shaders, use [Sodium 0.5.13](https://modrinth.com/mod/sodium/version/mc1.20.1-0.5.13-fabric) and [Iris 1.7.6](https://modrinth.com/mod/iris/version/1.7.6+1.20.1) for Fabric 1.20.1. Sodium must be 0.5.11 or a later 0.5 release and Iris 1.7.5 or a later 1.7 release; the game refuses to start with anything else.

The settings screen is under Options → Video Settings → Earth Platform with Sodium, or in [Mod Menu](https://modrinth.com/mod/modmenu) if you have it. A Fabric server takes the same steps as a Forge one below, with the Fabric server launcher and Fabric API in its `mods` folder; players and the server need the same loader.

## Shaders (optional)

On Forge and NeoForge, Earth Platform is tested with this set. Embeddium and Oculus are the Forge ports of Sodium and Iris. Embeddium must be 0.3.31 or a later 0.3 release and Oculus 1.8.0 or a later 1.8 release; the game refuses to start with an older version or a new major version of either. On Fabric, use Sodium and Iris as in [Fabric](#fabric) with the same Photon.

| Project | Version | Goes in |
| --- | --- | --- |
| [Embeddium](https://modrinth.com/mod/embeddium/version/0.3.31+mc1.20.1) | 0.3.31 for 1.20.1 | `mods` |
| [Oculus](https://modrinth.com/mod/oculus/version/1.20.1-1.8.0) | 1.8.0 for 1.20.1 | `mods` |
| [Photon](https://modrinth.com/shader/photon-shader/version/v1.3b) | v1.3b | `shaderpacks` (leave it zipped) |

Choose Photon under Options → Video Settings → Shader Packs. Press **K** to turn shaders off and on.

Packs that ship Voxy support (Photon does) light the far terrain the same way as nearby blocks. Other packs light near blocks normally, but far terrain may look flat or too bright. Suggested Photon settings for the Earth are in [Flying and far terrain](FLIGHT-RENDERING.md#recommended-photon-settings).

### On a Mac

Use the same official Photon zip at its default settings; there is nothing to change. Apple's OpenGL has no compute shaders and fewer texture slots than Photon's defaults need, so on a Mac Earth Platform makes an adapted copy of the pack for your own game in `earthplatform/photon-compat/` inside the game folder, and Oculus or Iris loads that. Your Photon zip is never changed, and other systems run Photon exactly as it is.

On a Mac, three Photon features are unavailable: **Colored Lights** (hidden from the menu), **Colored Shadows** and **Cloud Shadows** (shown, but stay off). To load Photon without the adapted copy, add `-Dearthplatform.photon.compat=off` to the JVM arguments.

## Satellite ground colors (optional)

Earth Platform can use Sentinel-2 cloudless satellite imagery by EOX to match bare ground and plant cover more closely to each place. It is off by default. To turn it on for a new world, press **Customize** in Create World and set **Satellite imagery** to ON. To make it the default for every new world (and on servers), set `satelliteImagery = true` in `config/earthplatform-common.toml`, or use Mods → Earth Platform → Config. Worlds made with imagery keep using it, and worlds made without it never use it.

The JVM argument `-Dearthplatform.earth.imagery=true` (or `=false`) also works and overrides the setting. Imagery adds downloads from `tiles.maps.eox.at`.

## Other mods

For other mods, see [Which other mods work?](FAQ.md#which-other-mods-work) in the FAQ.

## Dedicated servers

1. Run the Forge 1.20.1-47.4.29 (or NeoForge 1.20.1-47.1.106) installer with **Install server**. The server runs on Java 17.
2. Put the Earth Platform jar in the server's `mods` folder.
3. Before the world is first created, set `level-type=earthplatform\:earth` in `server.properties`.
4. Optionally set `defaultHome` in `config/earthplatform-common.toml` to a place id from `/earth places` or to `latitude,longitude`.
5. Once it runs, operators can move the spawn on a globe with `/earth spawn pick`, send players places and more; see [Server commands](PLAYING.md#server-commands).

The server downloads Earth data, so it needs internet access. Players need the same Earth Platform version and the same loader as the server; they do not need Embeddium, Oculus, Sodium, Iris or a shader pack.

## Updating

Replace the jar with the new one. Ground you have already explored is saved and doesn't change under your builds. Ground you haven't visited yet is generated by the new version, and while Earth Platform is in alpha the generator still improves between releases, so you may see a seam where old and new ground meet. For the best result, start a fresh world after a big update.

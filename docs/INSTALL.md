# Installing Earth Platform

## What you need

- Minecraft: Java Edition **1.21.1**
- **NeoForge 21.1.256** (later 21.1.x builds should work but are untested), or **Fabric Loader 0.16.14** or newer with **Fabric API** 0.116 or newer and **Forge Config API Port** 21.1.6 or newer (see [Fabric](#fabric))
- At least **4 GB** of memory for the game; at least **6 GB** if you use shaders such as Photon or raise the far terrain detail (on an M4 Pro Mac with Photon, 4 GB gave 8 to 18 fps where 6 GB gave 36 to 60)
- An internet connection the first time you visit each place
- A few GB of free disk space for downloaded Earth data (the limit is a setting)

## The quick way: an install pack

Each release comes with two pack files, `earth-platform-neoforge-<build>.mrpack` and `earth-platform-fabric-<build>.mrpack`. A pack sets up Minecraft 1.21.1, the mod loader, Earth Platform, Sodium, Iris and the Photon shader pack in one step, with Photon switched on.

1. Download one of the two files from the [latest release](https://github.com/pirut/earth-platform/releases/latest). Either works; pick NeoForge if you have no preference.
2. Open it with a launcher that reads Modrinth packs: in the Modrinth App, **Add instance → From file**; in Prism Launcher, **Add Instance → Import** (or drag the file onto the window); in ATLauncher, **Import**.
3. Set the instance's memory to **6 GB** (a pack can't set this for you), then press Play. Singleplayer → Create New World: the world type is already **Earth**.

The pack holds the Earth Platform jar itself. Sodium, Iris and Photon are not copied into it: your launcher downloads each from its own Modrinth page. The Fabric pack also has your launcher download Fabric API and Forge Config API Port 21.1.6, and it sets up Fabric Loader 0.19.5. That is the version the pack picks, not the minimum: a hand-made instance still works from 0.16.14. The rest of this page is the same setup by hand.

## Install

1. Download the [NeoForge 21.1.256 installer](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.256/neoforge-21.1.256-installer.jar), run it and choose **Install client**.
2. Open the Minecraft Launcher. Under **Installations**, edit the new NeoForge profile, open **More options** and change `-Xmx2G` in **JVM arguments** to `-Xmx4G` (or more).
3. Start the profile once so it creates its folders, then quit.
4. Put the Earth Platform jar into the `mods` folder of your game directory:
   - Windows: `%APPDATA%\.minecraft\mods`
   - macOS: `~/Library/Application Support/minecraft/mods`
   - Linux: `~/.minecraft/mods`
5. Start the game. Singleplayer → Create New World: the world type is already **Earth**. Press **Customize** to pick a starting place.

Other launchers (Prism, Modrinth App, CurseForge App, MultiMC): make a NeoForge 21.1.256 instance for 1.21.1, add the jar, and set the memory to 4 GB or more (6 GB or more with shaders). Prism defaults to 4 GB, so raise it if you use Photon.

## Fabric

The Fabric jar is the same mod for the Fabric loader; worlds, settings and servers work the same way. It is named `earthplatform-fabric-<version>.jar` on the Releases page.

1. Run the [Fabric installer](https://fabricmc.net/use/installer/) for Minecraft 1.21.1, or make a Fabric 1.21.1 instance in Prism, the Modrinth App or MultiMC.
2. Put [Fabric API](https://modrinth.com/mod/fabric-api) (0.116 or newer for 1.21.1), [Forge Config API Port](https://modrinth.com/mod/forge-config-api-port) (required; 21.1.6 or newer for 1.21.1, Fabric build) and the Earth Platform Fabric jar in `mods`, and give the game 4 GB or more (6 GB or more with shaders).
3. For shaders, use the Fabric builds of [Sodium](https://modrinth.com/mod/sodium/version/mc1.21.1-0.8.13-fabric) and [Iris](https://modrinth.com/mod/iris/version/1.8.14-beta.1%2B1.21.1-fabric) with the same version rules as below.

The settings screen is under Options → Video Settings → Earth Platform with Sodium, or in [Mod Menu](https://modrinth.com/mod/modmenu) if you have it. A Fabric server takes the same steps as a NeoForge one below, with the Fabric server launcher and both Fabric API and Forge Config API Port in its `mods` folder; players and the server need the same loader.

## Shaders (optional)

Earth Platform is tested with this set. Iris must be 1.8.14 or a later 1.8 release and Sodium 0.8.12 or a later 0.8 release; the game refuses to start with an older version or a new major version of either.

| Project | Version | Goes in |
| --- | --- | --- |
| [Sodium](https://modrinth.com/mod/sodium/version/mc1.21.1-0.8.12-beta.1-neoforge) | 0.8.12-beta.1 for NeoForge 1.21.1 | `mods` |
| [Iris](https://modrinth.com/mod/iris/version/1.8.14-beta.1%2B1.21.1-neoforge) | 1.8.14-beta.1 for NeoForge 1.21.1 | `mods` |
| [Photon](https://modrinth.com/shader/photon-shader/version/v1.3b) | v1.3b | `shaderpacks` (leave it zipped) |

Choose Photon under Options → Video Settings → Shader Packs. Press **K** to turn shaders off and on.

Packs that ship Voxy support (Photon does) light the far terrain the same way as nearby blocks. Other packs light near blocks normally, but far terrain may look flat or too bright. Suggested Photon settings for the Earth are in [Flying and far terrain](FLIGHT-RENDERING.md#recommended-photon-settings).

### On a Mac

Use the same official Photon zip at its default settings; there is nothing to change. Apple's OpenGL has no compute shaders and fewer texture slots than Photon's defaults need, so on a Mac Earth Platform makes an adapted copy of the pack for your own game in `earthplatform/photon-compat/` inside the game folder, and Iris loads that. Your Photon zip is never changed, and other systems run Photon exactly as it is.

On a Mac, three Photon features are unavailable: **Colored Lights** (hidden from the menu), **Colored Shadows** and **Cloud Shadows** (shown, but stay off). To load Photon without the adapted copy, add `-Dearthplatform.photon.compat=off` to the JVM arguments.

## Satellite ground colors (optional)

Earth Platform can use Sentinel-2 cloudless satellite imagery by EOX to match bare ground and plant cover more closely to each place. It is off by default. To turn it on for a new world, press **Customize** in Create World and set **Satellite imagery** to ON. To make it the default for every new world (and on servers), set `satelliteImagery = true` in `config/earthplatform-common.toml`, or use Mods → Earth Platform → Config. Worlds made with imagery keep using it, and worlds made without it never use it.

The JVM argument `-Dearthplatform.earth.imagery=true` (or `=false`) also works and overrides the setting. Imagery adds downloads from `tiles.maps.eox.at`.

## Other mods

For other mods, see [Which other mods work?](FAQ.md#which-other-mods-work) in the FAQ.

## Dedicated servers

1. Run the NeoForge 21.1.256 installer with **Install server**.
2. Put the Earth Platform jar in the server's `mods` folder.
3. Before the world is first created, set `level-type=earthplatform\:earth` in `server.properties`.
4. Optionally set `defaultHome` in `config/earthplatform-common.toml` to a place id from `/earth places` or to `latitude,longitude`.
5. Once it runs, operators can move the spawn on a globe with `/earth spawn pick`, send players places and more; see [Server commands](PLAYING.md#server-commands).

The server downloads Earth data, so it needs internet access. Players need the same Earth Platform version; they do not need Iris, Sodium or a shader pack.

## Updating

Replace the jar with the new one. Ground you have already explored is saved and doesn't change under your builds. Ground you haven't visited yet is generated by the new version, and while Earth Platform is in alpha the generator still improves between releases, so you may see a seam where old and new ground meet. For the best result, start a fresh world after a big update.

Earth Platform build 89 is a stability pass, with fixes for the problems players reported on GitHub: downloads that stall or fail, saves, cube loading, the renderers and the hooks into other mods no longer hang, crash or get stuck in the cases below.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

**Fabric players:** Forge Config API Port is no longer packed inside Earth Platform. Modrinth and CurseForge launchers install it for you; if you install by hand, add [Forge Config API Port](https://modrinth.com/mod/forge-config-api-port) to your mods folder.

### Fixes

- **Stalled downloads:** A terrain download whose connection went quiet part-way (a Wi-Fi change, a VPN reconnecting) could hold its worker forever, and with enough of them terrain stopped loading until a restart. A download with no data for its whole timeout is now dropped and tried again; a slow one that keeps arriving is left to finish.
- **Cut-off downloads:** A response that ended short of its announced length could be taken as whole. It is now an error and is fetched again.
- **Refused downloads:** A data host answering "forbidden" (rate limits, a captive portal) was saved as "no data here" for good, leaving flat or bare patches until the cache was deleted. Only a real "not found" is saved now; older empty markers are asked again when online.
- **Cache that cannot be written:** A full disk or a read-only cache folder failed terrain that had already downloaded fine. The data is used anyway and the problem is logged once.
- **Server freezes:** The server thread could wait on terrain data while deciding whether a cube is deep underground, and a player arriving while the data host was down could stop the server. Both now wait without blocking.
- **Cubes that never load:** A cube whose read or generation ended in an error (out of memory, another mod's class failing to load) stayed pending forever. It is now tried again.
- **Autosave hitches:** The periodic save waited for the disk on the server thread. It now hands region files to the writer as the game does for its own chunks; `/save-all flush` and stopping still wait. `/save-off` now also holds back the cube files, so backups copy a still world.
- **Damaged or locked region files:** One region that could not be written no longer stops the others from saving, and a region file that could not be read just now (held by a virus scanner or sync tool) no longer empties the far terrain store.
- **Terrain meshes:** A near or far mesh whose build failed was never built again, leaving a hole or a stale block until relog, and leaked memory each time. It is now retried and its memory freed.
- **Resource packs and video settings:** Changing resource packs in a world left near and far terrain with scrambled textures, and changing Graphics, Smooth Lighting or Biome Blend did nothing to terrain already drawn. Terrain now rebuilds, with the old one drawn until the new one is in.
- **Far water on macOS:** Far water could go blank when its buffer grew, on drivers where a buffer copy does nothing.
- **Shader packs:** A far-terrain shader program that failed to link could crash every frame; a failed set is now dropped whole.
- **Other mods updating:** Earth Platform's hooks into other mods (Sable, PM Weather, Xaero's maps, Chunky and more) could stop the game from starting when one of those mods changed its internals in an update. Such a hook is now left out with a warning in the log.
- **Axiom on NeoForge:** A rewrite meant for world height calls could also catch window and widget height calls and crash the client. It now only takes calls on world types.
- **Leaving a world:** The clouds kept the whole previous world in memory after leaving it.

### Fixes from your reports

- **Holes in the ground with biome mods:** A tree from another mod that could not be grown stopped its whole 16-block cube from generating, leaving a square hole and a stuck "Loading terrain" message. The ground now always generates; an area that had a hole fills in when it loads on this build.
- **Water walls at the Dead Sea:** Shores of lakes below sea level filled with water up to normal sea level, in pillars and curtains hundreds of blocks tall. Water there now stays at the lake's own level.
- **Streams reach the shore:** Streams and rivers now run all the way into fjords and lakes, where their last stretch used to be missing (Geirangerfjord).
- **Sunken lakes:** A small lake beside lower water no longer sinks into a walled pit.
- **Water on mountainsides:** Fixed walls and pits of water on steep coastal mountainsides (Måtind on Andøya, Trollveggen, Na Pali): water that satellite data mistakes for a mountain's shadow no longer climbs the slope or cuts straight-walled bays into it. For worlds created on build 85 or later.
- **Tundra bogs:** Bogs in climates where the forest around them is snowy are now snowy with frozen pools, also with Biomes O' Plenty.
- **Trees in the sea:** Rocks standing out of the sea that the land cover sees as water no longer grow a lone tree.
- **Iceland:** Open grass and scrub in cool maritime climates such as southern Iceland and the Aleutians no longer grow scattered spruce. The Alps keep their subalpine forest.
- **Causeways:** Causeways built of fill across lagoons, such as those at Cape Canaveral and Tampa Bay, stay whole instead of breaking into a line of islets.
- **Country names:** The location readout names the right country in border towns far more often (Drobeta-Turnu Severin is in Romania). Borders now come from Natural Earth's 1:10m map, which adds about half a megabyte to the jar.
- **Salt flats:** Salt on the floors of deep basins, such as Badwater in Death Valley, stays white instead of being covered by bare rock.
- **Farmland:** Farmland in new worlds is green. The broad brown patches of coarse dirt that covered whole farming regions, such as Ukraine, the Beauce and Kansas, are gone. Worlds made on earlier builds keep theirs.

### Other mods

- **ProtoManly's Weather:** No longer crashes the game when a storm starts.
- **HBM's Nuclear Tech (NTM Continuum):** Nuclear bombs now leave their crater in the Earth. Only terrain loaded when the bomb goes off is destroyed.
- **Xaero's Minimap and World Map on Fabric:** They now draw the Earth's terrain instead of black.
- **Embeddium:** The game no longer fails to start with Embeddium installed.
- **Create: Sky and Twilight Forest:** Earth's fixes for both work again with their current versions (Create: Sky 0.1.2, Twilight Forest 4.8).
- **Sable ships:** With Create Aeronautics, Create: Deep Seas or Seaworthy, the sea is no longer drawn inside a sealed hull in nearby water when no shader pack is on.
- **Mobs that spawn "in the Overworld":** Mods that only spawn mobs in biomes tagged as Overworld, such as The Undead Revamped, now spawn them in the Earth.
- **Chunk loaders:** On a full server, a chunk loader too big to fit no longer cuts short the far side of a portal item loop.

### Settings

- **Cave lava depth:** `caveLavaDepth` in the common config sets how many blocks below sea level caves fill with lava in new worlds, from 16 to 4096. The default, 118, is what worlds generate now.

### Travel

- **Natural features by name:** `/earth find`, `/earth visit` and the travel map's search now find some 20,000 well-known lakes, peaks, waterfalls, glaciers, canyons and parks, such as `/earth visit Skogafoss`. Names come from GeoNames (CC BY 4.0).

### Shader packs

- **Complementary Reimagined and Unbound:** Version r5.10 failed to load with far terrain and fell back to no shaders. It loads now (Iris's limit of 16 color targets is raised to 32, #337).
- **Holes in far hills:** Under BSL and Complementary, patches of far terrain could show as flat, sky-colored sheets. Culling that skips hidden far terrain read its depth map wrongly on some drivers and left out terrain in plain view. Fixed.
- **Purple or green far terrain:** Under packs that support Distant Horizons but not Voxy, and when a pack's far-terrain code failed to build, nearby far terrain could be purple or green (#348, #308). It is now drawn with the pack's own terrain shading.
- **Photon on Macs:** Photon 1.4 and the older 1.2a failed on Macs, where Earth Platform adapts Photon for the Mac's graphics driver. Both work now.

### Credits

- **Credits page:** The mod's settings screen has a new Credits button. It thanks every data source, the projects Earth Platform builds on, everyone who reported an issue and everyone who contributed code.

### Multiplayer

- **Fabric servers check the build:** Like NeoForge, a Fabric server now checks that a joining player has the same Earth Platform build, and says so plainly when they do not, where a mismatch used to fail in confusing ways. A Fabric client on this build cannot join a Fabric server on build 88 or older.
- **Engine commands:** `/cubes find` and `/cubes goto` are for operators and the singleplayer owner. `/cubes enter`, `/cubes leave` and `/earth` travel are unchanged.

### Saved worlds

- None of these changes alter saved worlds. The terrain fixes show in newly generated areas; ground you have already explored stays as it was saved.

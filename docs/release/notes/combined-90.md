Earth Platform build 90 makes far terrain look right while it loads, fixes chunks that stayed unloaded when a player came straight back, and lets Flashback replays play back Earth worlds.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### Fixes

- **Chunks load again when you come straight back:** After dying and respawning far away, going back to where you were (a teleport, or a bed near the spot) could leave the ground there unloaded for minutes: blocks did nothing, mobs stood still and commands said "That position is not loaded", until you walked into another chunk. It happened most on busy or small servers. The game now always keeps the chunks around a returning player loaded.
- **Mesas in the sea:** Tall, straight-walled blocks of land no longer stand in the sea on some Arctic coasts (seen near Jökulsárlón, Iceland), caused by faults in the elevation data (#355). Newly generated areas only.

### Far terrain

- **Far terrain while loading:** Distant terrain that is still sharpening no longer shows walls of giant smeared pixels, black panels or checkerboards.
- **Sun-lit far hills and haze:** With no shader pack on, far hills are lit by the sun or moon across their slopes and fade into a light haze with distance. Setting "Sun-lit far hills and haze".

### Other mods

- **Flashback (Fabric):** Replays of an Earth world play back. The replay no longer generates its own terrain over the recorded one, and jumping around in a replay shows the whole world, far terrain included.

### Saved worlds

- None of these changes alter saved worlds. The terrain fix shows in newly generated areas; ground you have already explored stays as it was saved.

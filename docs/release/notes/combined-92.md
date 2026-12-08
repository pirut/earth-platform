Earth Platform build 92 makes distant terrain follow your view as you turn and move, and makes loading far terrain look better without a shader pack.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### Far terrain

- **Far terrain follows your view:** The server used to make far terrain in the order it was asked for, so after a turn or a move it first worked through what you had been looking at before. It now keeps each player's waiting far terrain ordered by their latest view, and makes whatever is wanted most at that moment. On a 14-core M4 Pro, after turning round 6 seconds after landing, terrain showed to the horizon in the new direction about 2 seconds sooner. Players on a server take turns.
- **Far forests show tree crowns while loading:** Without a shader pack, forests that are still loading are drawn block by block as tree crowns with dark gaps, instead of flat slabs with one stretched leaf texture.
- **Far block colors blend:** Without a shader pack, the coarse far blocks no longer end in hard squares of one color each. Their colors run into each other across the edges, the way biome colors blend up close. Blocks keep their shape, and leaves and ground stay apart, so trees keep their outline. Loading ground shows its block's average color instead of a stretched texture.

### Saved worlds

- None of these changes alter saved worlds.

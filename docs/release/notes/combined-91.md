Earth Platform build 91 cleans up far-north terrain in Iceland and beyond, gives the dry tropics the right plants, fixes purple far terrain, and makes Create Deep Seas, Create Aeronautics, Create Big Cannons and elevator mods work properly in the Earth world.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### Terrain

- **Iceland lumps:** Random steep lumps and hills in Iceland and other far-north areas (bad satellite heights caused by clouds) are flattened back to the real ground, for example around Skógafoss (#366). Real hills and cliffs stay.
- **Iceland gaps:** Vestmannaeyjar, Grímsey and gap strips across Iceland now follow real heights instead of a coarse, too-low fill with walled blocks (#372).
- **Sydney:** The CBD's tower clusters are no longer turned into round lumpy hills (#373).
- **Caribbean and dry tropics:** New worlds give the drier Caribbean, and other dry tropics, seasonal forest, scrub and savanna instead of dense jungle. Wet places keep their rainforest (#369).

### Far terrain

- **Purple far terrain:** Distant terrain no longer turns purple or checkered when a block or fluid has no texture it can draw (some mods and resource packs); those blocks show in their map colour (#308).

### Other mods

- **Create: Deep Seas:** Ships float at the right height in the Earth world, and the sea is no longer drawn inside a sealed hull (#256).
- **Create Aeronautics:** Flaps and other moving parts of ships work in the Earth world, so planes steer (#275).
- **Create Big Cannons:** Cannons assemble, and their shots hit terrain, at any height in the Earth world (#371).
- **Create elevators:** Floors thousands of blocks apart stay in the floor list after a restart and can be called from any floor.
- **Moving Elevators:** Works at Earth heights and depths, and far floors are no longer forgotten.
- **C2Chunk:** Now marked incompatible, because it breaks the Earth world's height (#371).

### Saved worlds

- None of these changes alter saved worlds. The terrain fixes show in newly generated areas; ground you have already explored stays as it was saved. The dry-tropics change applies to new worlds only.

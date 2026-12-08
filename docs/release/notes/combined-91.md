Earth Platform build 91 fixes first visits that hung for minutes since build 90, cleans up far-north terrain in Iceland and beyond, gives the dry tropics the right plants, fixes purple far terrain, and makes Create Deep Seas, Create Aeronautics, Create Big Cannons and elevator mods work properly in the Earth world.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### Speed

- **First visits no longer hang for minutes:** Since build 90, travelling to a place for the first time could take two minutes or more on a fast connection, with "Body read stalled" and "unreachable" in the log, and distant terrain that never finished loading. Elevation downloads were waiting on each other until none could be read. Measured in a test with an empty cache at Mount Rainier: the data fetch did not finish in 7 minutes before and takes 4.3 seconds now.
- **Chests and signs cost less to draw:** The renderer went through every loaded cube each frame to find the few holding a chest or a sign. It now keeps a list of them.
- **Plain clouds cost less while flying:** Without a shader pack, the cloud deck worked out where mountains poke through it on every frame the camera moved. It now does that ten times a second.

### Terrain

- **Iceland lumps:** Random steep lumps and hills in Iceland and other far-north areas (bad satellite heights caused by clouds) are flattened back to the real ground, for example around Skógafoss (#366). Real hills and cliffs stay.
- **Iceland gaps:** Vestmannaeyjar, Grímsey and gap strips across Iceland now follow real heights instead of a coarse, too-low fill with walled blocks (#372).
- **Sydney:** The CBD's tower clusters are no longer turned into round lumpy hills (#373).
- **Caribbean and dry tropics:** New worlds give the drier Caribbean, and other dry tropics, seasonal forest, scrub and savanna instead of dense jungle. Wet places keep their rainforest (#369).

### Far terrain

- **Far terrain loads outward from you:** Every detail level used to fill its own ring at the same time, so the middle distance often stood finished while the ground in front of you was still a flat coarse slab. Real far terrain is now asked for, made and drawn by how many blocks away it is, nearest first. On a 14-core M4 Pro the ground under the player turned real about 5 seconds after arriving in both test runs, where the old order took 3 seconds in one run and 10 in the other.
- **What you are looking at loads first:** Far terrain behind you now waits for what is in view, except within 512 blocks, where the ground fills in all round.
- **Coarse far terrain sharpens in one step:** A coarse far piece used to step down one detail level every half second, even with every level loaded. It now goes straight to the finest terrain loaded under it, and nothing fades while a view is still loading.
- **Less sky and fewer slabs right after a travel:** The horizon and the first real ground round the landing spot are made during the travel wait and sent as you land.
- **Far terrain costs less to make:** Ground with no water or river anywhere near skips its shore and river lookups, about 15% less work per far piece in a mountain test. The world it makes is the same.
- **No more strips of missing ground on open hillsides:** Near the edge of the loaded chunks, a strip of hillside in plain sight could be left undrawn, showing a trench with far terrain's side wall across it. Cave culling judged a cube by its middle, which on a slope is often under the ground. It now also tries the cube's corners.
- **Far terrain reads as blocks again:** Without a shader pack, far blocks keep their own light (lit tops, shaded sides) until they are about a pixel wide, far forests stand a tree's height above the ground instead of lying flat, and gaps in far leaves no longer draw black. Smooth far ground is off by default again.
- **Purple far terrain:** Distant terrain no longer turns purple or checkered when a block or fluid has no texture it can draw (some mods and resource packs); those blocks show in their map colour (#308).

### Trees

- **Vanilla trees switch:** Turning **Custom trees** off in the config now gives vanilla Minecraft trees only, near and far. Before, giant sequoias, redwoods and firs still grew. On (the default) is unchanged.

### Servers

- **Respawn crash:** On a dedicated server, a player who died without a bed could freeze the server until its watchdog stopped it. The landing is now found off the server thread.
- **/cubes enter, /earth spawn and Nether portals:** Entering the Earth world these ways no longer stalls the server while it finds ground.

### Other mods

- **For mod makers:** New `EarthPlaces` API turns a real latitude and longitude into block positions and lets a mod build into Earth cubes as they generate. See `docs/API.md`.
- **Create: Deep Seas:** Ships float at the right height in the Earth world, and the sea is no longer drawn inside a sealed hull (#256).
- **Create Aeronautics:** Flaps and other moving parts of ships work in the Earth world, so planes steer (#275).
- **Create Big Cannons:** Cannons assemble, and their shots hit terrain, at any height in the Earth world (#371).
- **Create elevators:** Floors thousands of blocks apart stay in the floor list after a restart and can be called from any floor.
- **Moving Elevators:** Works at Earth heights and depths, and far floors are no longer forgotten.
- **C2Chunk:** Now marked incompatible, because it breaks the Earth world's height (#371).

### Saved worlds

- None of these changes alter saved worlds. The terrain fixes show in newly generated areas; ground you have already explored stays as it was saved. The dry-tropics change applies to new worlds only.

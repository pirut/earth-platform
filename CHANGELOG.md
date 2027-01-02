# Changelog

## Unreleased

- A far distance past the default (11, about 94 km) now only moves the edge of the far terrain. It no longer also makes
  every level sharper, which made twice the distance cost about four times the columns. If you had saved a farther
  distance, you keep that distance, the land inside it is now as sharp as at the default distance, and it is much faster.
  A higher far terrain sharpness brings back about the old picture.
- Landing with a farther distance set no longer waits for the Earth data of the whole distance first: the new edge
  loads its data as it is drawn.
- An edit past the loaded cubes (WorldEdit, `/place`, a jigsaw block) is no longer lost when the land there is only a
  moment away from being ready. The game tries again for up to a second, and one line in the log names what it still
  could not load.

## 0.1.0 (unreleased, first public alpha)

The first release of Earth Platform for Minecraft 1.21.1 and NeoForge 21.1.

### The Earth
- The whole planet at one block per meter, with true heights from Y -16384 to 16383.
- Elevation from AWS Terrain Tiles, with ocean floors from bathymetry. Bad pixels in the source tiles (deep pits, lone spikes) are found and mended, so places like Aconcagua, Bora Bora and the Amazon have no holes or spires.
- Finer heights where better surveys exist: USGS 3DEP (about 10 m) across the United States, REMA across Antarctica, and Copernicus GLO-30 to fill fjords such as Milford Sound and the far north beyond the main survey's reach.
- Towns stand on the ground beneath their roofs, not on the rooftops the elevation survey sees.
- Rivers, lakes and estuaries lie level, at the same height near and far, and estuaries join the sea.
- Narrow rivers are carved into the land from JRC Global Surface Water, so streams under 100 m wide are there too.
- Reservoirs fill level over the land they drowned, and ponds and creeks beside the sea sit at its level.
- Famous landscapes: the Grand Canyon and the Colorado Plateau in their real rock layers, the karst towers of Zhangjiajie, Guilin and Ha Long Bay, Victoria Falls' gorges and Iguazu's Devil's Throat.
- The deep sea darkens with depth to navy, and its floor is bare below 60 blocks.
- Land cover from ESA WorldCover: forests, shrubland, grassland, bare rock and sand, snow and ice, wetlands, mangroves, moss, lakes and rivers at their surveyed height.
- Biomes from the real climate (CHELSA, 1981-2010), corrected for each place's height, so mountains carry snow and conifers above warm valleys, and refined by the RESOLVE ecoregion map (swamps in Florida, mangroves in the Everglades).
- Ground and biomes tuned against satellite views around the world: glacial lakes, volcanic cones, ice-scoured rock, salt pans, desert washes, sloughs and swamps, Mediterranean garrigue, peat bogs and rice country.
- Every surface block vanilla grows, placed where it would grow on Earth: cacti in the Americas, cherry groves in East Asia, bamboo in South and East Asia, coral reefs in warm seas.
- Minecraft's own trees chosen by biome, and giant sequoias at real size in the Sierra Nevada's groves.
- Optional ground colors guided by Sentinel-2 cloudless satellite imagery (off by default).
- No cities: built-up land becomes the wild land around it.

- Other mods can build into the terrain as it generates (`EarthPlaces.decorateCubes`), and read a column's generated ground height (`EarthPlaces.groundY`).

### Survival
- Ordinary survival at any height: mining, crafting, light, death and respawn.
- The ground you explore is saved with the world, as in vanilla, so places you've been load from the save. Only the surface and what you change are kept, about 2 to 4 MB per square kilometer.
- Mobs walk, chase and wander; villagers take jobs, sleep in beds and trade.
- Sleeping skips the night and clears the rain.
- The Bonus Chest world option places its chest beside your first arrival on the Earth.
- Chests, barrels and furnaces show up straight away, after relogging and in newly loaded villages.
- The sky stays bright in real places below sea level, such as Death Valley.
- Caves, ores and vanilla structures, including villages, strongholds, trial chambers and ancient cities; `/locate` and eyes of ender find them.
- Nether and End through normal portals, with portals on the Earth linking back where you built them.
- Pistons and sticky pistons, raids from Bad Omen, and bees in generated bee nests.
- Chunk loading works on the Earth: `/forceload` keeps the spot you ran it from loaded and ticking at your height, so farms, furnaces, hoppers, mobs and machines keep going while you are away. Nether portal item loops and mods' chunk loaders (NeoForge's forced chunks, such as Advanced Peripherals' Chunky Turtle) keep their area loaded too, and forced spots survive a restart.

### Seeing far
- Textured voxel far terrain out to about 94,000 blocks, at real height, with see-through far water, so distant ranges such as Denali and Annapurna stand clear on the horizon.
- Far view and sharpness on the pause menu: 37 to 201 km of far terrain, and Fast to Sharpest. Extreme settings for very powerful computers go further: up to 397 km, and Extreme and Ultra sharpness for far blocks a half and a third of Balanced's size on screen.
- Soft clouds at the Earth's cloud height, kept clear of the jet stream.
- Works with Iris and Photon, which light near blocks and far terrain alike.
- Iris uses Overworld shaders for Earth unless a pack maps Earth explicitly, and raises Iris 1.8's 16-target limit to 32 so Voxy-capable packs such as Complementary r5.10 can allocate `colortex18` and `colortex19`. Far terrain supports legacy lightmap calls and writes to the pack's additional Voxy color targets.
- More shader packs draw far terrain right: Complementary Reimagined and Unbound load, BSL and Complementary no longer show sky-colored holes in far hills, far terrain under Distant Horizons packs is no longer purple or green near you, and Photon 1.4 and 1.2a run on Macs.
- Nearby ground's meshing and uploads are spread over frames, so teleporting, fast flight and switching shader packs should not stall a single frame (contributed by VanceCStone, #161).
- A spyglass sharpens a nearby peak when you zoom at it from a plane or a mountain top (contributed by VanceCStone, #161).
- Distant flat-colored water is nearly opaque, so the seabed no longer shows through far oceans and lakes without a shader pack (contributed by VanceCStone, #161).
- Experimental, off by default: layered clouds, three cloud banks with their own wind and regional weather, switched on from the config screen or Sodium's Earth page, with quality and opacity settings in the config screen. A server flag keeps sending the real ground and water to players flying low over it, `-Dearthplatform.cubic.flightSurface=true`. More flags for trying faster meshing, smoother far ground, and a far view that curves away with the Earth and hazes when you fly high. See [Flying and far terrain](docs/FLIGHT-RENDERING.md) (contributed by VanceCStone, #161).
- Macs run the stock Photon download at its defaults: the mod adapts it for Apple's OpenGL on your own computer.

### Getting around
- An Earth world type, chosen by default in Create World, with a picker for famous places or any latitude and longitude.
- You arrive on open ground with a landmark in sight, facing the view.
- `/earth visit`, `/earth goto`, `/earth places`, `/earth where` and `/earth home`.
- `/earth bug` files a report. With Bug Courier installed it opens that mod's report screen; without it, a prefilled GitHub issue. The game runs the same if Bug Courier is not installed.
- The jet stream: glide with an elytra above Y 9,200 and the wind carries you at over 1,000 blocks a second, fast enough to cross a continent in under an hour.
- A "Preparing your Earth" screen on first arrival, and a quiet note while data downloads or when it can't be reached.
- A creative travel map: press N (or `/earth map`), click anywhere on the globe, and the camera flies out to the globe and back down at the new place.
- Offline play in places you have visited. Downloaded data is capped at 8 GB by default, dropping the least recently used files first.
- Settings in Mods → Earth Platform → Config.

### Servers
- Dedicated servers with several players on the same Earth.
- Server commands: spawn picked on the globe, homes, warps, random trips, teleport requests, borders, team starts, country names, GeoGuessr rounds, races, preloading, a status page and a live web map.

### Other mods
- Xaero's Minimap, Xaero's World Map and JourneyMap map the Earth world, including ground above Y 2047.
- Create contraptions (bearings, pistons and the rest) assemble in the Earth world.
- Create's shafts, cogwheels and other machines Flywheel draws show in the Earth world after you rejoin, travel, or reload with F3+A or `/flywheel backend`, not only when placed in view, and light up when a torch is placed beside them.
- Create Aeronautics ships assemble, fly and save in the Earth world, with air pressure from the real atmosphere. The jet stream carries ships east too, the altitude sensor reads from sea level to 10 km, and ships shade mobs at any height.
- Moving parts on Create Aeronautics ships keep their collision shapes attached at the correct position far from the map origin.
- AE2 spatial storage captures and places Earth blocks, and AE2 meteorites generate in the Earth world.
- Create's saws fell bamboo and other tall plants of any height in the Earth world, and chorus fruit fired from the potato cannon can now teleport targets anywhere in the Earth world's height.
- Create's mechanical arm, pulley, scaffolding and elevators, Waystones, Mekanism (Digital Miner, multiblocks and pipes), Immersive Engineering's multiblocks and the Twilight Forest portal work in the Earth world.
- Create schematics (saving, previewing, pasting and printing with the Schematicannon, including block entities, belts and rails) work at any Earth height rather than cutting off at the carrier ceiling.
- CC: Tweaked computers, turtles, monitors, modems, rednet, GPS and pocket computers work at any height in the Earth world, on NeoForge and Fabric.
- Cobblemon spawns Pokémon in the Earth world; Aether and Twilight Forest portals take you there and back.
- Chunky pre-generates the Earth world: the ground in the area you give it is generated and saved, so arriving there later loads it from the save.
- `/locate biome` and Nature's Compass find the Earth's biomes; Quark and Handcrafted work at any height; Lithium no longer drops players through the ground.
- Other mods can put things at real places: `io.earthplatform.api.EarthPlaces` turns a latitude and longitude into block coordinates in any Earth world and back ([Java API](docs/API.md)).
- JEI, EMI, Jade, AppleSkin, Ars Nouveau, AE2 networks, Refined Storage 2, Iron's Spells, FTB Quests and Teams, Farmer's Delight, Sophisticated Backpacks, Supplementaries, YUNG's structures and Open Parties and Claims work unchanged.

### Known issues
- Iris must be 1.8.14 or a later 1.8 release, and Sodium 0.8.12 or a later 0.8 release.
- On a Mac, Photon's Colored Lights, Colored Shadows and Cloud Shadows are unavailable (the mod adapts stock Photon for Apple's OpenGL automatically).
- Layered clouds can turn the view white when you fly through the middle bank (about Y 3,400 to 4,200), show straight streaks on the top bank, and cut into distant mountains (contributed by VanceCStone, #161).
- Create Aeronautics ships with players aboard ride the jet stream at 40 blocks a second; only empty ships reach elytra speed.
- Create Aeronautics and Sable ships no longer shake far from the map origin: their physics runs near zero, so a ship at 10 million blocks moves as smoothly as one at the spawn (contributed by Cheesidibb1, #197).
- Physics boxes and ropes (such as Aeronautics rope connectors) now work far from the map origin too, instead of pulling their ships toward a point millions of blocks away.
- Dragging and rotating a ship with the physics staff far from the map origin turns it around the block you selected.
- The physics staff's selection box, and other Create outlines drawn on ships, now sit exactly on their blocks far from the map origin.
- In the Earth world, AE2's meteorite compass finds meteorites by map column only and doesn't notice blocks changed later.
- Other mods that check build height or read chunks themselves may misbehave in the Earth world; please report them.
- Blocks you place above Y 9,000 have no collision for a player gliding in the jet stream.
- A place nobody has visited loads more slowly the first time, while its map data downloads; later visits are fast.

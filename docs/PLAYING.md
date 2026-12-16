# Playing on the Earth

## Make a world

1. Install the mod (NeoForge 21.1 for Minecraft 1.21.1).
2. Singleplayer → Create New World. The **World Type** is already **Earth** (World tab).
3. Press **Customize** to choose where you start: a famous place from the list, **Surprise me**, any latitude and longitude, or **Choose on a globe...**: spin and zoom a globe of the real Earth (drag, scroll, arrow keys) and click where you want to begin. Close up it loads real terrain and land cover with a natural urban tint. The **Satellite: OFF** button at the upper left of the globe is a separate map option: turn it on for real EOX 2016 imagery (about 10 m pixels at z14), then zoom further for mapped OpenFreeMap streets and individual building footprints. Higher zooms up to z19 reveal geometry, not finer satellite photos. The same button is on the **N** map. It is off each time a map opens, changes only that map and does not enable Cities & Roads or ground coloring. Offline it uses cached tiles and the built-in NASA Blue Marble map. Without a choice you start in Yosemite Valley.
4. For real streets and buildings, enable [Cities & Roads](CITIES.md). New worlds automatically use Overture Maps for details on matching OpenFreeMap buildings. Leave it off for wilderness.
5. Create the world. The first visit to a place downloads its terrain, land cover and climate; a "Preparing your Earth" screen shows while that happens. It is kept on disk, so later visits are instant and work offline.

## Travel

The globe has a search box (top right): type a town or a famous place, press Enter or click a match, and the pin lands there. It works on the Create World globe, the travel map and the survival map.

Press **F8** to take a postcard: a screenshot without the hotbar, your hand or chat, with the place, its coordinates and height, and its place code written along the bottom. It is saved in the game's `screenshots` folder as `earth-postcard-<date>.png`. Anyone with the mod can type the code after `/earth code` to stand where you stood.

| Command | What it does |
| --- | --- |
| `/earth visit <place>` | Go to a famous place, e.g. `/earth visit everest` (tab completes) |
| `/earth goto <latitude> <longitude>` | Go anywhere, e.g. `/earth goto 46.5935 7.9090` |
| `/earth places` | List famous places; click one to go there |
| `/earth visit <town>` | Go to where a town is, e.g. `/earth visit Zermatt` or `/earth visit Paris, Texas`. Any town of 1,000 people or more; the biggest of that name unless you add a state or country. The Earth here is wild land, so you arrive at the town's spot, not in a town |
| `/earth find <name>` | List the towns, famous places and well-known natural features (some 20,000 lakes, peaks, waterfalls, glaciers, canyons and parks) a name could mean; click one to go there. `/earth visit` and the travel map's search find them too, e.g. `/earth visit Skogafoss` |
| `/earth code` | Your place code: twelve letters and digits holding where you stand and which way you face |
| `/earth code <code>` | Go to the spot a place code holds, facing the same way, e.g. `/earth code S6GV-H1C2-DS2C` |
| `/earth where` | Your latitude, longitude, real height and country, and how stretched the map is there (blocks are 1 m wide only at the world's home latitude) |
| `/earth bug` | File a bug. With [Bug Courier](https://github.com/pirut/mc-mods/releases?q=bug-courier) installed, this opens its report screen (the pause menu's **Report a mod bug** button does the same). Without it, a prefilled GitHub issue opens. Nothing is sent until you press Submit |
| `/earth random` | A random trip to somewhere on land; `/earth random <km>` stays within that distance |
| `/earth sethome` | Save where you stand as your home |
| `/earth home` | Back to your home, or to your spawn if you haven't set one |
| `/earth spawn` | Back to your spawn: your own or your team's if an operator gave you one, else the server spawn |
| `/earth warps`, `/earth warp <name>` | List the server's warps (click one to go), or go to one |
| `/earth tpa <player>`, `/earth tpahere <player>` | Ask to go to another player, or ask them to come to you; they click **Accept** or **Deny** (or `/earth tpaccept`, `/earth tpdeny`). Requests last two minutes |
| `/earth race` | During a race, how far the finish is and which way |
| `/earth guess` | During a Where on Earth round, opens the globe to mark where you think you are |

Crossing into another country shows its name on screen, as "Now entering France".

### The travel map

In creative mode, press **N** (or run `/earth map`) to open a globe centered on you. Click where you want to go and press **Travel here**: the camera climbs out to the globe, swings across the planet and comes back down at the new place while its terrain loads. The key can be changed under Controls → Earth Platform.

### The map and compasses

Players who can't use the travel map, such as survival players on a server, get a map instead: **N** (or `/earth map`) opens the same globe, centered on you, but it never moves anyone. It shows where you are, the other players and where your compass points. Click a spot, a famous place or a player and press **Point compass here** to point a compass you carry there.

On the Earth a plain compass points to your spawn (your own, your team's or the server's) and a recovery compass to where you died. A compass in your hand says on the action bar what it points to and how far away that is. A pointed compass works like a lodestone compass with no lodestone, and one pointed at a player follows them while they're on the Earth. During a Where on Earth round every compass spins and shows no distance.

| Command | What it does |
| --- | --- |
| `/earth compass` | Where the compass in your hand points, how far and which way |
| `/earth compass to <latitude> <longitude>` | Points a compass at a spot: the one in your hand, or else one you carry (one off a stack) |
| `/earth compass place <place>` | Points it at a famous place (tab completes) |
| `/earth compass here` | Points it at where you stand, to find your way back |
| `/earth compass player <player>` | Follows a player; they're told |
| `/earth compass home` | Points it at your home |
| `/earth compass spawn` | Makes the compass in your hand a plain one again |

### The jet stream

For survival travel, climb high and glide. With an elytra, the wind above about Y 9,200 carries you along your heading at over 1,000 blocks a second, a little faster eastward and a little slower westward, so a continent takes under an hour. Fireworks pointed steeply up climb fast (about 30 take you from the ground into the wind); in the wind they add nothing, and your elytra doesn't wear. Tip your nose down to leave the wind; you slow over a few kilometers before landing. The terrain below stays drawn as far terrain the whole way.

### Ocean currents

The sea has a fast way across too. Paddle a boat out where open sea runs a few hundred blocks ahead, and the action bar tells you an ocean current runs there: sprint while you paddle forward to catch it. Over a few seconds it speeds the boat up to about 900 blocks a second the way it faces, so an ocean takes an hour or two. Like the real surface currents it runs a little faster westward in the tropics and eastward in the middle latitudes, and a little slower the other way. Once it has you, you can let go of the keys; steer with **A** and **D**. The boat looks ahead and slows to a stop before land or sea ice, and back (**S**) slows it to a stop whenever you like; sprint and paddle forward again to catch the current again. While the current has you, the sea around you is drawn as far terrain; where you stop, the boat floats while the ground there comes in, which takes a few seconds somewhere new.

### Earth advancements

Setting foot on the Earth opens an Earth tab on the advancements screen (**L**), with goals for going places: stand on ground 2,000, 4,000 and 8,000 meters up; stand 50 meters below sea level in the open, as in Death Valley or by the Dead Sea; dive 100 and 1,000 meters down in the sea; cross the equator and the date line; go past the Arctic and Antarctic Circles; visit 2, 10 and 50 countries; get 5,000 km from your spawn, and then to the far side of the Earth from it; ride the jet stream and an ocean current; point a compass, and catch up with the player it follows. Around the World takes the whole way round the Earth in one trip: its progress counts each 10 degrees of longitude, and teleporting or respawning starts the trip over. Heights and depths go by the ground itself, so towers and mine shafts don't count, and nothing is awarded during a Where on Earth round. Datapacks and quest mods can add goals for real places with the `earthplatform:reached_place` criterion; see [Datapacks and quest mods](DATAPACKS.md).

### Commands

In singleplayer you can always travel. On servers only operators can, unless `anyoneCanTravel` is on. Operators and the server console can send someone else: `/earth goto <latitude> <longitude> <player>`.

## Settings

Mods → Earth Platform → Config, or the files in `config/`. On NeoForge the Mods list has the Config button. On Fabric the same screen is in Mod Menu when it is installed; without Mod Menu, use the **All Earth settings** button on Sodium's Earth page (Video Settings), or edit the files.

| Setting | File | Default | What it does |
| --- | --- | --- | --- |
| `detail` | client | 11 (4 to 48) | How far fine far terrain reaches. Lower helps weaker GPUs; higher needs more memory, and past 24 is the extreme range for very powerful computers. Changes at once (also the far view slider on the pause menu) |
| `sharpness` | client | Balanced | How close coarser far levels take over: Fast, Balanced, Sharp, Sharpest, Extreme or Ultra. Changes at once (also on the pause menu) |
| `targetFrameRate` | client | 0 (off; up to 240) | A frame rate to hold. Far terrain sharpness steps down a choice at a time, no lower than Fast, while the game runs slower than this, and back up to your `sharpness` when there is room again. Never sharper than your choice; the far distance is left alone. F3 shows when it is holding the sharpness down |
| `texturedFarLevels` | client | 8 (0 to 8) | How many far levels use block textures; further ones use flat colors. Restart to apply |
| `showDownloadStatus` | client | on | The small note while Earth data downloads or can't be reached |
| `preselectEarth` | client | on | Create World starts with the Earth world type |
| `cloudHeight` | client | 2500 | Cloud height in meters; 0 gives vanilla clouds |
| `layeredClouds` | client | off | Experimental: three cloud banks with their own wind and regional weather instead of the single deck. Not drawn under a shader pack. Changes at once (also on Sodium's Earth page). See [FLIGHT-RENDERING.md](FLIGHT-RENDERING.md) |
| `cloudQuality` | client | High | With `layeredClouds`: Balanced, High or Cinematic. Higher costs more GPU time. Changes at once |
| `cloudOpacity` | client | 0.72 (0.2 to 0.98) | With `layeredClouds`: the most the clouds may hide, so some of the view stays when you fly inside a bank. Changes at once |
| `cities` | common | off | Adds [Cities & Roads](CITIES.md) to new dedicated server worlds. Singleplayer uses the Customize screen. |
| `defaultHome` | common | Yosemite Valley | Where new worlds start when nobody picks: a place id from `/earth places`, or `latitude,longitude` |
| `satelliteImagery` | common | off | Ground colors from EOX satellite imagery for new worlds (also a toggle on the Customize screen) |
| `caveLavaDepth` | common | 118 (16 to 4096) | How many blocks under sea level caves start to fill with lava in new worlds (under the sea floor out at sea). 118 is vanilla's depth, about Y -56; larger leaves more dry caves below. Each world keeps the depth it was made with |
| `customTrees` | common | on | Earth's own tree shapes: regional palms, rainforest giants, boreal pines, cypresses, baobabs and acacias, and giant sequoias, redwoods and firs in their groves. Off grows vanilla Minecraft trees only, near and far. Applies to land generated after the world reloads; land already saved keeps its trees |
| `offline` | common | off | Never download; only places already cached generate. Restart to apply |
| `cacheLimitGb` | common | 8 | Size limit for cached data (excludes saved city files) in GB (0 for no limit); the least recently used files go first, when the game starts and as the cache grows |
| `anyoneCanTravel` | common | off | Let every player use `/earth goto` on servers |

Command-line `-Dearthplatform.far.detail`, `-Dearthplatform.far.textured`, `-Dearthplatform.clouds.layered`, `-Dearthplatform.clouds.quality`, `-Dearthplatform.clouds.opacity`, `-Dearthplatform.earth.offline`, `-Dearthplatform.earth.imagery` and `-Dearthplatform.earth.caveLavaDepth` still win over the files. The other on/off developer flags are also settings (see [Engine switches](#engine-switches) below), and all of them are listed in [FLAGS.md](FLAGS.md).

### Engine switches

Every on/off developer flag in [FLAGS.md](FLAGS.md) is also a switch in the same two files and on the config screen, under these headings. Each has a one-line description and says when it takes effect: **Restart the game to apply** (read once when the game starts), or **Applies to worlds you make after changing it** (the Data for new worlds group). Experimental ones say so in their name and are off by default. A `-D` value on the command line still wins over the file.

| Group | File | What is in it |
| --- | --- | --- |
| Far terrain | client | Smooth far ground, block-sized far textures, fading between levels, sharper far terrain when zoomed, keeping far terrain off the ground you stand on. The server's far stand-ins are in the common file's group of the same name |
| Flying and horizon | client | Curved horizon and high-altitude haze (both experimental, no shader pack), smooth ground while cruising high (config screen only: it needs the command-line `far.smoothFrom` past 5 as well). In the common file: real blocks for low flight (experimental, a server setting) |
| Clouds and sky | client | Precise far depth for the layered clouds (the cloud settings themselves are the ones above) |
| Nearby blocks | client | Cave culling, shadow culling under shader packs, occlusion culling, skipping sealed stone, reusing block copies (the last three experimental). In the common file: loading what you look at first, and making every buried cube |
| Compatibility | client | Far terrain's own depth under packs, Distant Horizons packs, and the GPU culling paths (OpenGL 4.3 only for hiding far faces; the two-phase pre-pass and the occlusion-query one are experimental) |
| Data for new worlds | common | Whether new worlds use the canopy height map, the rock and soil maps and plants by ecoregion realm. Each world keeps what it was made with. The six elevation layer flags (Copernicus, 3DEP, HRDEM, REMA, IGN, GSI) are not settings, only command-line flags, because bare-earth heights are not yet tied to each world's layers |
| Speed-ups and comparisons | both | Faster ways of doing the same work, mostly on by default, and the older ways to compare them with (`far.splitRanges` and `earth.everyLayer` are off by default and slower). None should change what you see or the blocks made; switch one only to compare |
| Diagnostics | both | Self-checks, logs and timers for testing. Most slow the game down. Not on Sodium's page |

Sodium's Earth page has the player-facing ones (looks, culling, shader pack and graphics card switches, 18 in all, with Far terrain, Flying and horizon, Sky, Nearby blocks and Compatibility headings). The speed-ups and the diagnostics are on the config screen only. Some switches only matter in some setups, and their descriptions say so: shader packs only, no shader pack only, OpenGL 4.3 only, only with the layered clouds on, a server setting.

## The Nether, the End and other dimensions

Nether portals work as usual: a portal built on the Earth leads to the Nether, and coming back puts you at the portal you built. Strongholds generate underground (eyes of ender find them), and leaving the End brings you home to the Earth. Dying in the Nether or the End respawns you at your bed or the Earth's start. The Twilight Forest portal works too, and its return trip brings you back to where you left.

## Chunk loading

On the Earth a chunk is 32,768 blocks tall, so keeping a chunk loaded means keeping a stretch of it: the Earth keeps the cubes (16 by 16 by 16 blocks) round the height that matters, and they tick as if a player stood there. Block entities (furnaces, hoppers, machines), mobs and items, crops and saplings (random ticks), redstone, water and lava all keep going.

- **`/forceload add`** keeps the spot it was run from, at the height of whoever ran it. Stand in your farm at Y 1200 and run `/forceload add ~ ~`: the chunk and the ring of chunks round it stay loaded from 96 blocks below you to 96 blocks above. Ranges (`/forceload add <from> <to>`) work the same way, all at your height. Command blocks use their own height, and `/execute positioned <x> <y> <z> run forceload add <x> <z>` picks a height exactly. Forced again from more than 96 blocks above or below, a chunk keeps both heights (up to four).
- From the **server console**, which has no height of its own, a chunk keeps its ground band: 96 blocks up and down from the ground. Mods that force a chunk without saying where get the same.
- **`/forceload query <x> <z>`** shows the heights a chunk keeps; **`/forceload remove`** lets them go. Forced chunks and their heights are saved with the world. Chunks forced off while Earth Platform wasn't installed lose their Earth heights when the world next loads, and the log says how many.
- **Crops and saplings** grow with nobody near in the forced chunk itself, from about 80 blocks below to about 70 above the height it keeps. Nearer the top, the bottom or the ring of chunks round it, a tree could grow into ground that isn't loaded and lose its top, so random ticks wait there until a player comes. Furnaces, hoppers, machines, mobs and redstone run in the whole area. Nothing grows while the game is frozen with `/tick freeze`.
- **Nether portals.** An entity coming through a portal keeps the 5x5 chunks round the exit loaded for a while, 32 blocks up and down from it, so a portal item loop keeps both its ends loaded, as in vanilla.
- **Mods' chunk loaders** that use NeoForge's forced chunks (a chunk-loader block, Advanced Peripherals' Chunky Turtle) keep their chunks loaded round the height of the block or entity that loads them. On Fabric, only `/forceload` and portals.
- Kept cubes load in over a few seconds, through the same workers as everything else, so a `/setblock` straight after `/forceload add` in a place nobody has been may still find it unloaded.
- **The limit.** `chunkLoaderCubeLimit` in `config/earthplatform-common.toml` caps the cubes all of this may keep (8192 by default; one forced chunk keeps 117, and a chunk forced beside one already kept adds only what it doesn't share, 39 for a neighbour). It is first come, first served: loaders get in in the order they were first forced, and that order is saved with the world. A loader already kept is never put out for another; one that doesn't fit keeps only its vanilla chunk, with everything forced after it, until room frees up, and operators are told in chat and in the log. Portal exits whose ticket has run out give way to anything that needs their room. 0 turns it off.

## Other mods

See [Which other mods work?](FAQ.md#which-other-mods-work) and [Known limitations](FAQ.md#known-limitations) in the FAQ.

## Servers

Set `level-type=earthplatform\:earth` in `server.properties` before the world is first created, and `defaultHome` in `config/earthplatform-common.toml` (a place id from `/earth places`, or `latitude,longitude`). Players join straight onto the Earth.

### Server commands

These are for operators, and all of them work from the server console too. Wherever a command takes a spot, you can write it three ways: `to <latitude> <longitude>`, `place <famous place>` (tab completes), or `here` for where you stand.

| Command | What it does |
| --- | --- |
| `/earth spawn pick` | Opens the globe; click a spot and press **Set spawn here** to make it the server spawn |
| `/earth spawn set to <lat> <lon>`, `set place <place>`, `set here` | Moves the server spawn: where new players arrive and where players without a bed respawn |
| `/earth spawn reset` | The world's starting point is the server spawn again |
| `/earth spawn info` | Shows where the server spawn is |
| `/earth spawn player <players> to <lat> <lon>` (or `place`, `here`) | Gives players their own spawn, used when they have no bed |
| `/earth spawn player <players> reset` | Back to the server spawn; also lets them choose their start again |
| `/earth send <players> to <lat> <lon>` (or `place`, `here`) | Sends players somewhere, e.g. `/earth send @a place everest` |
| `/earth send <players> random [km]` | Sends each player on their own random trip |
| `/earth send <players> spawn` / `home` | Sends players to the server spawn or to their homes |
| `/earth setwarp <name> here` (or `to`, `place`), `/earth delwarp <name>` | Adds a warp or removes one |
| `/earth team <team> spawn to <lat> <lon>` (or `place`, `here`, `reset`) | Gives a vanilla `/team` its own start |
| `/earth teams spread [km]` | Gives every team a random start on land, at least that far apart (2000 km unless given) |
| `/earth border` | Shows the server's border |
| `/earth border box <south> <west> <north> <east>` | Keeps players inside a latitude and longitude box |
| `/earth border around <km>` | A box that many kilometers each way around the server spawn |
| `/earth border country <name>` | Keeps players inside one country, e.g. `/earth border country Switzerland` |
| `/earth border reset` | No border |
| `/earth race start [place]` | A race to a famous place (a random one unless named). The first player to get within 250 meters wins the prize; a travel command takes a player out. `/earth race stop` calls it off |
| `/earth guess start [players]` | A Where on Earth round, a guessing game: everyone is dropped at the same random spot and marks on the globe where they think they are. Points by distance, up to 5000. `/earth guess end` reveals early; `/earth guess scores` totals the rounds |
| `/earth preload <km>` | Downloads the Earth data within that many kilometers of the server spawn ahead of time, nearest first. `/earth preload stop` ends it |
| `/earth settings` | Lists every feature below with clickable **[ON]** / **[OFF]** buttons. `/earth settings <feature> on` or `off` switches one, `/earth settings travelCost 3` sets a number. Saved to the config file and in effect at once, no restart |
| `/earth admin` | Server status: TPS, memory, downloads, cache size, border, warps, web map and who is online (click a name to go there) |

**The border.** Trips past the border are refused, whoever sends them, and players who walk out are put back. Operators in creative can cross it. Random trips, team starts and Where on Earth spots stay inside it.

**The players' globe.** When an operator picks a spawn on the globe, other players show as green dots (`showPlayersOnMap`).

**The web map.** With `webMap` on, the server serves a live world map at `http://<your server>:8123/` with everyone online, the spawn and the warps, updating every few seconds. Open the port in your firewall to share it, or set `webMapAddress` to `127.0.0.1` to keep it on the server's own computer.

**Turning features on and off.** Every feature is optional. Operators switch them in game with `/earth settings` (or edit `config/earthplatform-common.toml`; a running server picks up the edit). A feature switched off disappears from players' commands at once; a race or Where on Earth round that is on ends. Operators keep their own tools (spawn, send, warps, border, preload) whatever the switches say.

| Setting | Default | What it does |
| --- | --- | --- |
| `homes` (`anyoneCanUseHomes` in the file) | on | Players can use `/earth sethome`, `/earth home` and `/earth spawn` |
| `warps` | on | Players can use `/earth warp` |
| `randomTrips` | on | Players can use `/earth random` (players who may travel always can) |
| `teleportRequests` | on | Players can use `/earth tpa` and `/earth tpahere` |
| `anyoneCanTravel` | off | Players can use `/earth visit`, `/earth goto` and the travel map |
| `chooseStart` (`playersChooseStart`) | off | New players get a **Choose on the map** button and pick, once, where they start (`/earth start`); they respawn there without a bed |
| `countryNames` | on | "Now entering ..." when a player crosses a border |
| `playersOnMap` (`showPlayersOnMap`) | on | Other players as dots on the globe and the web map; compasses can follow them |
| `survivalMap` | on | Players without the travel map open the map with **N** and point compasses with it (`/earth compass`) |
| `whereOnEarth` | on | Where on Earth guessing rounds |
| `races` | on | Races |
| `dailyRace` | off | A race to a random famous place each day (UTC) |
| `webMap` | off | The live web map |
| `travelCost` (`travelLevelsPer1000Km`) | 0 | In survival, trips players start themselves cost this many experience levels per 1000 km (at least one). Operators and creative players go free |
| `travelCooldown` (`travelCooldownSeconds`) | 0 | In survival, seconds a player waits between their own trips |
| `webMapPort` | 8123 | The web map's port |
| `webMapAddress` | `0.0.0.0` | Where the web map answers: `0.0.0.0` for every network, `127.0.0.1` for this computer only, or one of the server's own IP addresses |
| `raceReward` (file only) | `minecraft:diamond 5` | The race prize as `item count`; empty for none |

Console commands run in the overworld, but these `/earth` commands always act on the Earth, so you don't need `execute in`.

## Offline

Fully downloaded areas work offline. Keep the terrain cache and the save’s `cities/openfreemap-v1` and `cities/overture-buildings-v1` folders. Incomplete city tiles wait for a connection. When the data servers can't be reached, a note at the top of the screen says so; new ground fills in once the connection is back. A new world whose starting place was never downloaded waits on the "Preparing your Earth" screen and keeps retrying.

## How Earth worlds work

An Earth world's overworld is an empty stand-in that nobody stays in. New players, respawns without a bed and anyone who would land in it are sent to the Earth (the `earthplatform:cubic` dimension). Older saves made with the Default world type keep `/cubes enter`.

The Earth shares the overworld's clock and weather: sleeping through the night on the Earth skips it and clears the rain, as in vanilla. New players, and players respawning without a bed, land spread over the `spawnRadius` game rule (10 blocks when it is 0, as Earth worlds set it) around the start, so players joining a server don't stack on one block. With **Bonus Chest** on in Create World, the chest and its torches appear beside where you first arrive on the Earth. Clouds float a few kilometers up (`cloudHeight` in the client settings, 0 for vanilla clouds), and the sky stays bright in real places below sea level such as Death Valley and the Dead Sea.

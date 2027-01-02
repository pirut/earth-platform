# Cities & Roads

![Midtown Manhattan in Minecraft with the same camera and seed, with Cities & Roads off and on](images/cities-manhattan-photon.jpg)

## Start a filming world

1. In Minecraft 1.21.1 choose **Create New World → Earth → Customize**. Switch **Cities & Roads** on. Pick Creative, allow commands and use seed `1234` for the shots below. On a dedicated server set `cities = true` in `config/earthplatform-common.toml` before creating the world. The choice stays with the save. Existing worlds keep their settings. A new world with cities on also draws real [farm fields](FIELDS.md).
2. For a trip across continents, choose **BTE Dymaxion**. For identical before and after shots, make two Web Mercator worlds with the same home latitude, longitude and seed. Change only **Cities & Roads**. Web Mercator is true to scale at the home latitude.
3. Use stock Photon with Iris and Sodium, or play without shaders. Give the game at least 6 GB with shaders. Start at 12 chunks and low far detail. Fly the route once and let nearby buildings and the distant skyline finish loading before recording. Press **F1** to hide the HUD.

New city saves pin `earth.cityStyle=horizon-v3`; older city saves retain their existing style and three final mapped levels. Saved worlds with Cities & Roads off remain unchanged; new ones have roads and bridges taken out of the ground (see `earthplatform.earth.roadless` in [FLAGS.md](FLAGS.md)). The waterfront style includes mapped piers and warm coastal appearances. Where conditions permit near developed shorelines, it also reshapes shallow beds. Existing worlds keep their terrain style. Suspension bridges are reconstructed where tower evidence exists; their approaches and cables use generic inferred geometry, so they may not match the real structure.

### Experimental: streets-v4

`-Dearthplatform.earth.cityStyle=streets-v4` makes a new world with Cities & Roads on use the next city style. It is never chosen by default. Near by, from outside, it differs from `horizon-v3` in its [roofs](#roofs), its [fronts](#fronts) and the colours of its towers, and in its doors: homes and all other buildings have one, on the street if they can. Its streets are new. Its rules may change until the first public release that offers it, when they freeze, so use it only for test worlds. It also reads points of interest and land use from the same map tiles, to work out what each building is used for. A tile whose points or land use can't be read still loads without them.

Homes have rooms: a front door on the street, a hall, kitchen, living room, bedrooms and bathrooms, with doors, stairs, lights and furniture. On a slope the door gets up to four stone steps, or a small cut into the hillside. If no wall can have a way in, the home gets no door. A storey is three clear blocks high. Two it has in a house of seven metres, whose two storeys would not fit otherwise, in the middle one of three storeys in eleven metres, and at times in the highest one. Houses of 8, 11 and 12 metres keep the two or three storeys they have on the map: the highest one lies half in the roof, with three clear blocks in the middle and two along the walls. Where a steep roof leaves room over the storeys it holds one more, with a window in the gable. Beside a lower roof the ceiling comes down to it, and only what has a room behind it up there is glass. No room but a bath, a hall or a closet is narrower than three blocks, and a small home has one open room downstairs. Narrow houses get winding stairs. Furniture, wall colours, woods, rugs and pictures go by the part of the world, the size of the home and the home itself, so the house next door looks different. This is a rule, not data: no map says how a home is furnished. Every room and stair has light: slim lamps, or one lying in the ceiling where a wall or a wardrobe hides it upstairs, and lanterns only in a house with hardly another near it. Under the lowest roofs there is light without a lamp to see, as a lamp would be in the way. A sofa has two arms and a low table on a rug before it, one window of a room has curtains, and bed, rug and picture share a colour. Everything is made of ordinary blocks, and nothing holds loot. A building is a home if the map says so or says nothing, it covers 30 to 240 square metres (up to 420 if it is low), and it has at most six storeys. From three storeys up, a shop or office on the map counts as a tenant downstairs. Homes that are too narrow for stairs and rooms, often old terraces that stand at an angle to the block grid, keep their open floors and get a door and lights. What the rooms leave of the space under a pitched roof is filled in, so nothing can spawn there. A home with open water running through it stays empty, and so does one with a raised road running through it. Nothing is furnished where another part of the building starts within its walls. The wall between two homes has the finish of the rooms; an outer wall is one block thick, so inside it looks as it does from the street. A server keeps up to 64 MB of room plans and works out dropped ones again when needed, with the same result.

All other buildings with room to stand in can be entered too: blocks of flats, offices and towers, shops, restaurants, churches, warehouses and sheds. They have a front door, a stairwell that leads to every storey, and lamps. Storeys are four blocks apart, so three are clear; the highest one takes what is left of the height, from two clear blocks up to six. The rows of windows stand at the storeys. Hospitals, schools, shops, offices and hotels have white or light grey ceilings with the lamps in them. A ceiling is also the floor above it, so that floor has the same colour, with a small mat over each lamp. Under the roof of such a building hangs a white ceiling with light tubes, unless the highest storey is a low one. What is inside goes by the use the map tiles give a building, and by what exactly they name there, such as a bakery or a library:

- **Flats**, for homes too large for one family: a corridor on each storey, with flats behind doors. Each has a window and rooms like those of a home, and the one next door is another one.
- **Offices**, also for town halls: a lobby with a desk and seats, then floors with desks, meeting rooms behind glass, seats and a small kitchen. Towers have closed lift doors beside the stairs, for show. Four kinds of floor take turns, all the way up.
- **Hotels**: a lobby, and over it a corridor with rooms, each with a bed or two, a desk, a wardrobe and mostly a bath of its own.
- **Schools and universities**: classrooms off a corridor, with desks in rows that face a board, here and there a room with books, and an office. Some lower ones are a gym with wall bars and hoops.
- **Hospitals**: a lobby, a floor with treatment rooms, and wards with beds along the walls. A narrow wing is one long ward. **Doctors and dentists** have a waiting room and treatment rooms. Nobody can sleep in those beds.
- **Shops** have a counter and goods by their kind: food, clothes, books, tools, medicine, or a bit of each. A hairdresser has mirrors, a bank a counter behind glass.
- **Restaurants** have laid tables and a kitchen, **fast food** a tiled floor and a long counter, **cafes** cake, **bars** bottles behind a bar, **bakeries** bread.
- **Libraries** have rows of bookshelves, **museums and galleries** exhibits on stands and pictures, **theatres and cinemas** rows of red seats before a stage, **churches** benches and an altar in one high room, **warehouses and factories** racks in one high hall.
- Flats or offices lie over shops, restaurants and small galleries.
- **Any other** building is flats or offices, whichever the map has more of round it. A shed has a cupboard and a chest of drawers.

Where the tiles have a shop but no point that names its kind, the kind is a guess by how common each one is on the map. The tiles don't say where the rooms of a school or a hospital are, or how any building is divided, so all of that is a rule and not data. Stations, sports centres, fire stations and post offices have no rooms of their own yet. A part of a tower that starts higher up is reached by the stairs of the part under it, and one with others all round it by a door in the wall between them. What stays without people: buildings with no place for a door, mostly sheds under 12 square metres and slices of a tower that others cover, and the top of a spire too slim for stairs. Those are filled in, so nothing can spawn there.

![A home in Levittown from a real map tile, cut open one storey at a time. A drawing, not a game screenshot](images/home-cutaways.png)

These are drawings made from the generated blocks, not game screenshots.

Wind farms have turbines: a slim white tower that tapers, a nacelle and three still blades, all of plain concrete, with every one facing west. They are drawn from the same model near by and at far levels 1–3, where single buildings are drawn. The map tiles do not say what is a turbine. Some mappers drew the foot of each one as a building with a height, which used to give a bare pole. Such a pole becomes a turbine only if it is round, 45 to 260 m high, 2 to 10 m wide and 12 to 55 times as high as it is wide, has no colour of its own but white, has at most four buildings within 150 m, and stands 150 to 1,500 m from another one like it of the same height, give or take 3 %. That leaves chimneys, masts and lighthouses alone, and also a turbine that stands by itself. The blade tips reach the height on the map. Most wind farms, such as those in Flevoland, at Tehachapi and at Altamont, are not in the tiles as buildings at all, so nothing stands there.

Its distant skyline (far levels 4–8 and quick previews) uses measured building heights from DLR's [WSF 3D](https://download.geoservice.dlr.de/WSF3D/files/global/) map, one value for each cell of about 90 m, so Midtown has towers and Edam does not. The map is from about 2012, it doesn't say which building in a cell is the tall one, and the lots drawn in a cell are made up around its value. Built-up land the map doesn't have is drawn as a small town, 4 to 7 blocks tall. Until the heights of a place have arrived, its far terrain shows the `horizon-v3` skyline, or a low town in `streets-v4`, and is made again when they have. DLR's server can be slow. With it out of reach, or offline without a cache, distant cities keep it; everything else is as usual. A world with more than about 19 projected metres to a block keeps it at the farthest levels for good, as the map is too fine to read there; on the Dymaxion projection that starts at about 3.6 metres to a block. Between 81° north and 81° south each far level then has measured heights in every place or in none; nearer the poles a few places can keep the older skyline.

From 16 m voxels on (far level 4, which starts 2 to 4 km from the player) there are no single houses any more. `horizon-v3` makes every built-up voxel there a roof, in soft patches of four colours. `streets-v4` shows a roof, a street, paving or a yard in each voxel, in the shares the nearer levels have of them in the same kind of place: a dense old town, a centre of towers, a low district, a suburb with lawns, a desert town with bare yards. The roofs are those of the country. Roofs stand as high as the heights say, and streets and yards lie on the ground. Wide streets show as lines down to 32 m voxels, side streets at 16 m. Farther out only their share of the ground is left. None of this comes from the map: where those streets run is made up, though fixed for each place, as no map tiles are loaded so far out. Two voxels side by side are always one thing, so the grain is no finer than that. A measured tower stands where the heights have it, streets or not. Houses that the land cover takes for trees or grass are drawn too, if built-up land lies right beside them; snow, sand and fields stay as they are, and so does the inside of a park. Nothing else tells a park from a garden that far out. Country and rainfall are looked up once for each square of 256 blocks, so a border runs in the same place at every level. Where no heights are known, a town is low, 4 to 10 blocks.

![New York from the harbour, drawn offline: the old skyline, the new one and the mapped buildings](images/skyline-new-york-harbour.png)

`CitySkylineBench` in the tests draws these pictures and compares the skyline with the mapped buildings of eleven cities.

Its streets are level across, climb in half blocks and are as wide as their class and the houses beside them allow. Paving meets the doorsteps and the ends of bridges, which are those of `horizon-v3`. Town centres are paved from front to front: dark setts with lighter pavements in the old towns of continental Europe, brick carriageways in the Netherlands, Belgium and northern Germany, asphalt with pavements elsewhere. Pavements are of one stone from the kerb to the fronts, with a street tree in its pit now and then. Mapped parks and lawns stay green. Ports, rail yards and car parks are paved, and the tracks of a yard are laid where the map has them. In suburbs each house has its own yard, a lawn or, in a dry climate, mostly bare warm ground with a few desert plants, with a drive, a path to the door and a band of stone along the walls. [The rules](ROAD-DESIGN.md#streets-v4) are in the road design notes. In these drawings, cut off a storey above the street, `horizon-v3` is on the left and `streets-v4` on the right.

![The centre of Sydney with the old and the new streets](images/streets-sydney.jpg)

![Rothenburg's old town with the old and the new streets](images/streets-rothenburg.jpg)

![Edam with the old and the new streets](images/streets-edam.jpg)

`CityStreetsBench` in the tests draws these and measures the streets. `CityGroundBench` does the same for what lies between the houses. Here the ground is as it was above, and with plots below:

![Lower Manhattan, its pavements unbroken and with street trees](images/plots-lower-manhattan.jpg)

![Levittown, with a lawn, a drive and a path for each house](images/plots-levittown.jpg)

### Roofs

In `streets-v4` a town has the roofs of its part of the world. The city tiles carry only the height, base, colour and use of a building, and nothing of OpenStreetMap's `roof:shape`, `roof:material` or `roof:colour`. So the shape and covering of a roof are always a rule, never the map's own, and a single well-known roof can be wrong. The rules go by country, by latitude and region where there is none, and by the use, size and height of the building:

| Where | Pitched | Covered with |
| --- | --- | --- |
| The Netherlands to Romania, Denmark, Sweden | nearly all houses and most larger buildings, steep | orange-red and brown-red tile, some slate |
| Britain, Ireland, northern France | the same | dark slate, some brown |
| The Mediterranean, southern France | nearly all houses, low | round clay tile |
| United States, Canada | low houses only; rows and blocks are flat | dark shingle; flat ones are tarred |
| Japan, China, Korea | low houses | dark tile; flat ones are pale concrete |
| Towns of the Andes | most | clay tile |
| The desert from Morocco to Afghanistan | hardly any | sand and clay |

`CityRoofKit` has the whole list. On a pitched roof one straight ridge runs along the long side, whatever nooks the walls have, a building with wings gets one for each, and the slopes are stairs or slabs. Its height is part of the height on the map; only a chimney stands one block over it. Outlines not made of rectangles, such as round or triangular ones, slope up from the nearest wall. A flat roof has a rim, and the larger ones a few units of plant. No roof is green, and none has glass in it.

Most towers are pale gray, beige, white or glass, and about one in twelve is dark. A slim old tower in a town of pitched roofs, and a church up to 60 m high, are of stone under a pointed roof and not office towers. If the map names a wall colour, the closest block is used.

Far away the roofs keep the colour they have close up. Levels 1–3 draw the same buildings; from level 4 on, the raised ground of a town takes the usual roofs of its country.

Left before and right after, close up and at far level 4: Edam, Rothenburg, Park Slope in New York, and Tokyo. [More places](images/roofs).

![Edam](images/roofs/edam.png)

![Rothenburg ob der Tauber](images/roofs/rothenburg.png)

![Park Slope, New York](images/roofs/park-slope.png)

![Tokyo](images/roofs/tokyo.png)

`RoofBench` in the tests draws these from the real map tiles and counts ridges, bumps, colours and blank walls.

### Fronts

In `streets-v4` the walls and windows of a town go by its part of the world too. The city tiles have a wall colour for a few buildings and a use for some, and nothing of windows, doors, material or style. So this comes from the map:

- the colour of a wall, where the map has one: the closest block is used, under every rule below
- the use, where the map has one, and the outline and height

All else is a rule:

| Where | Usual walls | One in ten |
| --- | --- | --- |
| The Netherlands, Belgium, Britain, Ireland | brick, red to brown | white or cream paint, gray stone |
| Germany and most of central Europe | cream, white and gray plaster, some with dark timber under a steep roof | ocher, pink, brick |
| Russia, Kazakhstan, Mongolia and others with northern roofs | the same plaster without timber | ocher, pink, brick |
| Denmark | homes: ocher and red plaster, brick, cream; larger buildings: brick, cream | white, orange, gray; ocher on larger buildings |
| Sweden, Norway, Finland | red and white boards, cream, ocher | brown boards, gray |
| Northern France | limestone and white plaster | timber, brick |
| The Mediterranean | cream, peach, limestone | ocher, orange, pink |
| United States, Canada | town houses in rows: brownstone and red brick; other houses white, cream, gray, brick | limestone, pale gray; blue, ocher |
| Japan | white, cream and pale gray render, pale tiles on larger buildings | brown boards, gray |
| Australia | red brick, sandstone, cream | white, dark brick, gray |
| Morocco | red earth | cream, white |

`CityFront` has the whole list. Half of the buildings of a district share its usual look, four in ten have another usual one and one in ten a rare one, so neighbours differ but a street stays calm.

- **Windows** stand in a grid laid out from the middle of each wall, the same from both ends, with a lintel over each. The corner blocks stay wall, and a height that is left over under the roof has no windows. A round building has its grid right round it. Larger buildings and town houses have a sill of nearly the wall's own colour. Homes have one or two panes to a window, offices more glass, and industrial halls a few wide windows above head height.
- **Shops** have large panes at street level under a band. A building counts as one if the map says so, and so do two in five of the larger buildings without a use on the map.
- **Town houses** are narrow homes under flat roofs in the United States and Canada. They have a cornice along the street, and plain walls without windows where the next house stands, also where they rise above it. The ground floor lies two blocks up, with steps to the front door, if they fit before the whole front: a street is within 22 m and in sight, the ground is nearly level and dry, no neighbour, road or sidewalk is in the way, and nothing hangs low over them. Otherwise the door is level.
- **Rooms** are planned after the front, so none is cut and each front door can be reached from the street.

Towers, churches, old towers and villas on warm coasts keep the walls they had. Far levels 1–3 draw walls of the same block as close up. At level 1 blocks of flats and offices have the windows of the same grid, in a solid gray block; smaller buildings and levels 2 and 3 have none. From level 4 on, the raised ground of a town takes the usual walls of its country.

Worlds already made with the experimental `streets-v4` get these fronts in new chunks. Chunks that are saved stay as they are, so there can be an edge between the two.

Left before and right after, close up, in the street and at far levels 1 and 2: Park Slope, Copenhagen, Rothenburg and Tokyo. [More places](images/fronts).

![Park Slope, New York](images/fronts/park-slope.png)

![Copenhagen](images/fronts/copenhagen.png)

![Rothenburg ob der Tauber](images/fronts/rothenburg.png)

![Tokyo](images/fronts/tokyo.png)

### Houses nobody has mapped

In many cities the map has the streets and no houses. Where land cover says that such ground is built up, `streets-v4` lays plots along both sides of the streets and builds on them as the country does, as high as DLR's height map says: blocks of flats wall to wall in Cairo, low houses under metal roofs in Kinshasa. A mapped building always wins, a place that is mapped gets none, and squares, parks, schools, fields, railways and historic sites stay open. When the height map does not answer, the houses have the usual height of the country until it does. These houses are a guess; the streets are real. What was measured, the rule, and what is not right about it are in [City infill](CITY-INFILL.md).

Worlds already made with the experimental `streets-v4` get these houses in new chunks, so there can be an edge to the old ones.

## Landmarks

The map has no shape for some famous things. In a new world with Cities & Roads on, Earth Platform draws its own, at their real coordinates, in real size and turned the real way, near by and at every distance they are tall enough for:

| Landmark | Travel command | What it stands on |
| --- | --- | --- |
| Statue of Liberty | `/earth goto 40.6880 -74.0435` | The ground at her coordinates, with her granite pedestal and the eleven-pointed Fort Wood round it, in place of the map's blocks. She is 46 m tall, 93 m with them, and faces southeast. Her island has mown lawns and a sea wall of gray stone. |
| Christ the Redeemer | `/earth goto -22.9510 -43.2090` | The highest ground within 160 m of his coordinates. In the elevation data Corcovado's top lies about 125 m west of the real one and is lower, so that is where he stands, on two small terraces with low plain walls on the summit rock, with stairs between them and down behind. |
| Sydney Opera House | `/earth goto -33.8590 151.2140` | Sea level, on a podium of its own with the paved broadwalk and forecourt of Bennelong Point round it, in place of the flat block the map gives. |
| Stonehenge | `/earth goto 51.1785 -1.8270` | The ground at its middle, each stone where OpenStreetMap's outlines have it: the ring with six of its lintels, three whole trilithons, the fallen stones, and the rough, leaning Heel Stone 77 m out. The grass is short inside its bank. The city tiles have no shape there. |
| Ahu Tongariki, Easter Island | `/earth goto -27.1257 -109.2776` | Fifteen moai of 5.6 to 8.7 m on their platform, one with a red topknot, looking inland with their backs to the sea, on open grass for 400 m round. |
| Mount Rushmore | `/earth goto 43.8778 -103.4565` | The slope of the elevation data, held at the ridge behind the heads. The model brings the wall that slope lacks: four heads 18 m high in pale fresh-cut granite come out of light gray, cracked granite, Washington with his lapels, Jefferson, Roosevelt with mustache and glasses and Lincoln with his beard, with the blasted rubble below, which runs out into the slope. They look southeast; rock that is higher stays. |
| Hollywood Sign | `/earth goto 34.1320 -118.3214` | Nine white letters 13.7 m high, each on posts on its own piece of the slope. |
| Tokyo Tower | `/earth goto 35.6575 139.7470` | The ground at its middle: 333 m of orange and white lattice with both decks and the building at its foot, in place of the map's 130 m. |
| Pyramids of Khufu, Khafre and Menkaure, Giza | `/earth goto 29.9750 31.1345` | Stepped pyramids with the sides and heights they have today, 138.5, 136.4 and 61 m, in place of the map's boxes. Khafre's keeps its smooth casing at the tip. The old way into Khufu's is a niche 17 m up and 7.3 m east of the middle of its north side, under two pairs of great leaning blocks, and the one visitors use is an opening lower down in the middle. |
| Great Sphinx, Giza | `/earth goto 29.9750 31.1390` | The level floor of the hollow it was cut from, which is cut out of the plateau here too. 73 m long and 20 m high, it looks due east, with its headcloth, the worn layers of its body, its paws and the stele between them. The low walls of the Sphinx Temple and the valley temple are before it, and what is left of those of Amenhotep II's temple beside it, by now the color of the sand. |
| Six queens' pyramids, Giza | `/earth goto 29.9785 31.1365` | Three east of Khufu's and three south of Menkaure's, 30 to 46 m wide, with the tops they have lost cut off. |

The models are original work, shaped from published measures. The heights of the Opera House's shells are estimates but for the highest, and so is the edge of its broadwalk. So are which moai has which height and the space between them, the shape of the Sphinx between its published length, width and height, the height of the walls of the temples round it, the heights of Stonehenge's smaller stones, and the shapes of the faces of Mount Rushmore. The gaps between Stonehenge's uprights are a little wider than the real ones, which would close up in blocks of a metre. Tokyo Tower's decks are about 120 and 223.55 m over its own ground, as [Japanese Wikipedia](https://ja.wikipedia.org/wiki/東京タワー) and the structural engineers' paper on its retrofit have them; the 150 and 250 m its operator gives count from sea level. It is orange up to the top of the main deck, with [seven equal bands](https://www.tokyotower.co.jp/plan/towerpedia/) of orange and white over that. Its feet are 88 m apart as published; the piers in OpenStreetMap are about 82.5 m apart.

How much of the queens' pyramids still stands is an estimate too: sources give their first heights, 30 m for Khufu's queens, but only "about two thirds lost" for the northernmost, and nothing for the others that we found. Christ's terraces are an estimate made to fit a steep summit.

No tree or bamboo takes root close to a landmark, near by or in the far view: within 72 m of Christ the Redeemer, 56 m of the Statue of Liberty, 64 m of Tokyo Tower, 75 m of the middle of Stonehenge and 400 m of the moai. From there on the edge wanders, up to 30 % further out and 15 % on average, so the forest does not end in a circle. It is the same edge in blocks and in voxels of every size. Each landmark's line in `Landmark.ALL` has its own distance, and those in deserts have none. Christ's is that wide because the ridge behind him falls slowly: from there on even the tallest crowns stay below his feet.

Some grounds are looked after: all of Liberty Island, and Stonehenge inside its bank. They have short turf without tall grass, flowers or pumpkins, and where they end at water the quay is of gray stone in every world. Their trees and the paths of the map stay. `kept` in a landmark's line says how far that goes.

Where the ground is higher than a landmark it stays and covers that part, but for the Opera House, the Sphinx and Khafre's pyramid. The elevation data still has part of that pyramid, up to 19 m high along its south side, so it stands on the middle height of the ground round it, and what is left over there is cut away. The temple of Amenhotep II beside the Sphinx lies outside the hollow: its walls go down to the ground where that falls away, and are covered where it is higher ([on three made-up slopes](images/landmarks/great-sphinx-slopes.png)). That cut fades into the plateau over 24 m along an uneven line, and the paths of the map go on across it.

### Landmarks from afar

Far terrain is drawn in voxels of 2, 4, 8 m and more. A voxel used to be filled where a landmark took up at least 40 % of it. That is right for a pyramid, but a letter of the Hollywood Sign is 1.5 m thick and a stone of Stonehenge 1.2 m, so whether they were seen at all was up to chance. One rule now holds for all landmarks:

- **A model says which of its parts are thin, and how thin.** Voxels more than 1.25 times as large do not measure how much of such a part they hold. They draw its strokes, the middle lines of a leg, a letter or a stone, with a pen exactly one voxel wide. A stroke is never lost and never two voxels wide, so the legs of Tokyo Tower stay four legs with sky between them.
- **What is written stays inside its own outline.** The strokes of a letter move in towards its middle by half a pen, and leave a voxel free to the next letter where there is room for one. The hole of a letter counts for more than that gap: where the hole would close, the letter is drawn three voxels wide with an open middle, and may touch the next one.
- **What stands in a row stays apart.** If two stones of a ring, or two moai, would share a side, the later one in the model's order is left out. There are fewer of them from afar, but they do not close up into a wall.
- **A thin part keeps its own color.** It is not mixed with what lies behind it. It is also of a block the far view does not take for ground, or the grass beside it would show on top. What stands on the ground is raised to at least three quarters of a voxel for the same reason, and left out if it is lower than half of one.
- **Bands of paint take turns.** Where a voxel is about as high as one of Tokyo Tower's bands, its rows are orange and white in turn, not whichever has a little more.
- **Notches fill.** Small cuts, as those under a moai's chin, are only there in blocks of a metre. Coarser voxels would show them as gaps.

Each model says at which size its strokes end: 8 m voxels for the stones and the moai, 16 m for the letters, 64 m for the tower. All of it is worked out for a whole landmark at once from its place alone, so it does not matter which part is asked for first. At 8 m a whole letter is one or two voxels wide and the sign is a broken row of white slabs, and at 32 m the sign, Stonehenge and the moai are gone.

**Landmarks are drawn finer than the ground round them.** The far view picks the size of its voxels by distance alone: 8 m from 1.4 km on, 32 m from 5.6 km on. People look at the Hollywood Sign from Griffith Observatory, 2.6 km away, where that made four white lumps of it. So the server tells each player where the landmarks are, and the far view draws the few columns they stand in as if they were nearer: four times as near for the sign, twice for all others. The pyramids are large and plain and need none of it. `finer` and `seen` in a landmark's line in `Landmark.ALL` say how much and how far from its middle. It costs a landmark in sight 4 to 60 columns more, and the Opera House up to 100 from a kilometre away, where the far view holds 17,000. Where there is no landmark it costs nothing.

The sign is now drawn in voxels of 2 m from the observatory, and from 6 km it is a dashed white line of the right length. A wall that faces away from the light is drawn at about 60 % of its brightness, which made gray letters of white concrete, so they are of snow near by and of white wool from afar. In voxels of 4 m and more they have no posts and go down to the slope, as gray posts took a third of the sign. On a screen 1080 pixels high it is only about four pixels high from the observatory, so some strokes still fall between pixels there. Through a spyglass or on a 4K screen the word is plain.

![The Hollywood Sign from Griffith Observatory and from 6.3 km, before and now](images/landmarks/hollywood-sign-sight.png)

Mount Rushmore's heads lie side by side in the same pale rock, and the paler matter won every voxel. Two kinds of strokes now keep them apart: the plain rock between two heads, in voxels up to 8 m, and the shadow under each brow in those of 2 m. Neither is darker than the cliff. In larger voxels such a shadow would be half a face, and the four heads looked like four dark marks.

![Mount Rushmore from 1 to 4.5 km, before and now](images/landmarks/mount-rushmore-sight.png)

Blocks can be larger than a metre too. In a world whose home is far from the equator, places nearer to it are drawn at more metres a block, 1.33 at the sign for a home at 51.5° N. Letters and stones thinner than such a block are drawn by their strokes from just over a metre a block on, so none of them is lost near by.

![The Hollywood Sign at 1.33 m a block, as blocks and in the finest voxels](images/landmarks/hollywood-sign-coarse.png)

Statues have a rule of their own near by, where a block is between 0.75 and 1.34 m: a model can give them block by block, with stairs, slabs and walls for what is smaller than a block. That is how each moai has a brow over deep eyes, a nose, lips, a chin that stands out over the chest, ears, and arms at the sides of a body wider than its head, and how the Sphinx has narrow eyes and a striped headcloth that slopes out to its shoulders. Stairs know only four ways, so the moai look due west, 34 degrees off the real 304. Their platform keeps its real direction. Each stands on the middle of a block, and where two would share a side, one moves over by a block. In worlds of another scale they are sampled as everything else is.

![Moai from the land and face on](images/landmarks/ahu-tongariki-faces.png)
![The Sphinx's head](images/landmarks/great-sphinx-face.png)

![The Hollywood Sign as blocks and from 500 m, 1, 2 and 6 km, before and now](images/landmarks/hollywood-sign-views.png)
![Stonehenge, before and now](images/landmarks/stonehenge-views.png)
![Ahu Tongariki, before and now](images/landmarks/ahu-tongariki-views.png)
![Mount Rushmore, before and now](images/landmarks/mount-rushmore-views.png)
![Tokyo Tower, before and now](images/landmarks/tokyo-tower-views.png)
![The pyramids of Giza, before and now](images/landmarks/pyramids-of-giza-views.png)
![The Great Sphinx, which is new](images/landmarks/great-sphinx-views.png)

These are drawings too, all at one size, so what is far away is enlarged as by a spyglass.

### Where landmarks are left out, and more drawings

A landmark is left out where the world's ground is coarser than 2.5 m a block at its place, as heights stay real and it would be a pole there. The choice is saved as `earth.landmarks=v1`; worlds made before it have none, and `-Dearthplatform.earth.landmarks=false` makes a new one without. To add a landmark, write its model and give it a line in `Landmark.ALL`. `LandmarkBench` in the tests draws them.

These drawings are made offline from the generated blocks and far voxels on the real ground. They are not screenshots. Those of Ahu Tongariki, Mount Rushmore and the Great Sphinx are older than the faces and the rock shown above, and all drawings here are older than the white of the sign, the head of Christ, the dark glass of the Opera House and the softer shadows of the moai and of Mount Rushmore:

![The Statue of Liberty from its front, its right, above and at an angle](images/landmarks/statue-of-liberty-near.png)
![Christ the Redeemer from his front, his right, above and at an angle](images/landmarks/christ-the-redeemer-near.png)
![The Sydney Opera House from the north, the east, above and at an angle](images/landmarks/sydney-opera-house-near.png)

![Stonehenge from the northeast, the south, above and at an angle](images/landmarks/stonehenge-near.png)
![Ahu Tongariki from the land, the sea, above and at an angle](images/landmarks/ahu-tongariki-near.png)
![Mount Rushmore from its front, the terrace below, above and at an angle](images/landmarks/mount-rushmore-near.png)
![The Hollywood Sign from the city, above, the southeast and the ridge behind](images/landmarks/hollywood-sign-near.png)
![Tokyo Tower from its front, over a corner, its legs and from above](images/landmarks/tokyo-tower-near.png)
![The pyramids of Giza](images/landmarks/pyramids-of-giza-near.png)
![The Great Sphinx from the southeast, the east, the south and above](images/landmarks/great-sphinx-near.png)
![The head of the Sphinx, its hollow and the valley temple](images/landmarks/great-sphinx-close.png)

![Fort Wood and the foot of the pedestal from close by](images/landmarks/statue-of-liberty-fort.png)

The [same folder](images/landmarks) has them close up and at far levels 1 to 6.

Measures: [English Heritage](https://www.english-heritage.org.uk/visit/places/stonehenge/) for Stonehenge, the [U.S. National Park Service](https://www.nps.gov/moru/learn/kidsyouth/how-big-are-the-heads.htm) for Mount Rushmore, Wikipedia for the pyramids, the [Great Sphinx](https://en.wikipedia.org/wiki/Great_Sphinx_of_Giza), Ahu Tongariki, Tokyo Tower and the Hollywood Sign, [cromwell-intl.com](https://cromwell-intl.com/) for the moai's heights, and outlines © OpenStreetMap contributors.

### Ruins

In a world with landmarks and the city style `streets-v4`, a building that the map has a point for as ruins (`historic=ruins` in OpenStreetMap) is not drawn as a house, wherever it is. Older styles do not read such points, so in the default `horizon-v3` the tombs of Giza are ordinary buildings; the pyramids and the queens' pyramids are landmarks and stand in both.

- **A tomb** in the desert from Morocco to Pakistan, where under 350 mm of rain falls a year: a plain solid outline becomes a mastaba, a low block of sandstone with sloping sides, 3 to 5 m high.
- **A platform**: an outline of over 2,000 m², its courtyards not counted, becomes solid steps of 4 to 8 m. The map has no height for these, so the Pyramid of the Moon is a low mound and not 43 m high. A very large abbey becomes one too.
- **Broken walls**: any other outline. They follow the ground, so on a hillside each piece stands on its own spot.

They are of sandstone in the desert, mossy stone bricks in south and south-east Asia, andesite in Mexico and the rest of the warm Americas, and stone bricks elsewhere. They have no windows and nobody lives there.

What stands wins over a ruins point: a building over 20 m high, a part that starts above the ground, what has a part mapped over it, as a temple with its roof, and one that also holds a shop, a church, a castle, a museum, a station, a palace, a fort or a monument. The city tiles do not say which outlines are tombs or pyramids, so a tomb without a ruins point is still drawn as a house, and so is the temple in the middle of the Bayon.

These drawings are of `streets-v4`:

![The queens' pyramids of Giza and the tombs round them, from four sides](images/landmarks/tombs-of-giza-near.png)

![The Pyramid of the Moon at Teotihuacan](images/landmarks/pyramid-of-the-moon-near.png)

![The Bayon at Angkor](images/landmarks/bayon-near.png)

![Walls on the slope of Delphi](images/landmarks/delphi-near.png)

## Villages and temples among real places

Minecraft still builds its own villages, outposts and temples, as survival players need them. In a new world with Cities & Roads on they keep clear of the real ones. Nothing of one, with the ground it levels round it, may be

- within 500 m of what a [landmark](#landmarks) covers,
- within 50 m of any mapped building, or within 150 m of five of them,
- on a mapped street, track or footpath, or on its verge.

Five buildings are a hamlet, and fewer are most often one farm. One that a map tile cuts in two counts once. North and south of where the map ends (85°) nothing is mapped, so nothing is in the way. Distances are in metres, so they are the same at every world scale. A landmark that a coarse world leaves out keeps nothing away.

The rule asks what a structure is, not its name: anything whose pieces show on the ground follows it, from other mods too. That is villages, pillager outposts, desert pyramids, jungle temples, igloos, swamp huts, woodland mansions, trail ruins with a top over the ground, shipwrecks on a beach, shipwrecks and ocean ruins in water up to 30 blocks deep, and ruined portals that are not buried. Mineshafts, strongholds, ancient cities, trial chambers, buried treasure, ocean monuments, wrecks and ruins in deeper water, the Nether and the End stay as they were. So does what another mod makes in an underground step, wherever its top is.

A place that is refused has nothing at all: no levelled ground, no cleared trees, no mobs, and `/locate` goes on to the next one.

`/locate structure`, typed by a player or at a dedicated server's console, works beside the game there and answers in the chat, as it may have to fetch the map on the way. It has three answers: where the nearest one is (and whether a nearer one could not be checked), that there is none, or that it could not look everywhere because map data is missing. Each player has one search at a time. Whoever dies, leaves or goes to another dimension meanwhile is told nothing.

Whatever needs its answer at once is told only what is already known, so the game never waits for the map: `/execute ... run locate`, functions, command blocks, cartographers and dolphins. What is not known yet is worked out aside for the next time. Structures that the rule does not ask about, such as strongholds and ocean monuments, are found as before. In worlds without Cities & Roads the same goes for shipwrecks and ocean ruins alone, which are left out where the water does not cover them (`earth.seaFloor` in [FLAGS.md](FLAGS.md)); everything else is found as before there.

A cartographer picks the trades of a level once and keeps them. If it is not known yet where the nearest woodland mansion is, the place in the list stays open, and the map is there a few seconds later, or whenever the map data comes. If there truly is none, another trade takes the place, as in vanilla. The search starts when somebody first trades with that cartographer.

The choice is saved as `earth.structures=clear-v1`. Worlds made before it keep every structure where it was, and `-Dearthplatform.earth.structures=false` makes a new one without. `StructureSitesBench` in the tests counts them for any place.

## Camera stops

| Area | Travel command | Shot |
| --- | --- | --- |
| Midtown Manhattan | `/earth goto 40.7484 -73.9857` | Start at street level, then climb past the tower setbacks. |
| Paris, Left Bank | `/earth goto 48.8540 2.3400` | Track along the roofline and look down into the courtyards. |
| Shibuya, Tokyo | `/earth goto 35.6595 139.7005` | Follow the diagonal streets through the high-rises. |
| Downtown Dubai | `/earth goto 25.1972 55.2744` | Back away about a kilometre to fit the tallest spire in frame. |
| West Palm Beach | `/earth goto 26.7135 -80.0520` | Fly low above the lane markings and planted lots. |
| Sydney | `/earth goto -33.8680 151.2100` | Follow the grid north to the harbour. |

For these Photon views, create a new city world for each row using Web Mercator and seed `1234`. In Creative flight in the Earth dimension, run the command, set the listed FOV, and use noon and clear weather. The coordinates apply to the specified home latitude and longitude.

| View | Home latitude, longitude | Start command | FOV |
| --- | --- | --- | --- |
| Golden Gate Bridge from Battery | 37.808838, -122.47525 | `/tp @s -10771591.461 114 -3596715.579 157 -5` | 32 |
| West Palm Beach lake | 26.7154, -80.04625 | `/tp @s -7959494.971 231 -2758321.651 74 22` | 70 |
| West Palm Beach harbor | 26.712111, -80.048242 | `/tp @s -7959922.994 67 -2758035.201 33 -4` | 70 |

![West Palm Beach waterfront and Golden Gate Bridge before and after the shoreline and bridge changes, using the same cameras with Photon](images/cities-waterfront-photon.jpg)

For the Manhattan comparison, use Web Mercator with home **40.7458, -73.9891** in both worlds. From the Earth dimension run `/tp @s -6240024.253 335 -3769062.637 -136 7` in Creative flight. Set noon and clear weather. These block coordinates apply only to that projection and home latitude.

For a longer Midtown flyover, make a separate Web Mercator world with home **40.7391, -73.9898**. Start in Creative flight and run `/tp @s -6240711.900 439 -3768696.446 -151 23`. Fly straight ahead at a fixed altitude to pass the Empire State Building on your left. A 1.67 km take ends near X −6239900, Z −3770160. For a bridge shot, try `/earth goto 48.8579 2.3393`, climb to Y 156 and look northeast toward the Île de la Cité.

## What comes from the map

OpenStreetMap supplies footprints, available heights, streets and bridge tags through OpenFreeMap. The generator fills gaps in heights, chooses materials and builds the windows, entrances, floors and roofs. The streets follow the game terrain. A mapped tunnel is omitted at the surface. Building interiors are shells with floors. Some streets and buildings are missing from the source, and terrain and maps can disagree, especially along shorelines. In horizon-v3, final mapped cities appear at far levels 1–3. Levels 4–8 and temporary previews across levels use raised district silhouettes inferred from ESA WorldCover built-up density, without street downloads; streets-v4 takes its heights from a map instead (above). Coarse cells do not guarantee small settlements or individual buildings.

Mapped roads use signed one-way directions and ramps where available. Markings and widths follow regional assumptions informed by road-design guidance; OpenFreeMap samples do not provide actual lane counts or widths. The bundled Natural Earth 1:10m country map selects traffic rules, with approximate coasts and borders. See [road design](ROAD-DESIGN.md) for details. No DOT or OpenStreetMap data is bundled.

A compact edition 1 height raster is bundled for downtown West Palm Beach, Florida. It uses only USGS 3DEP lidar from FL_Peninsular_FDEM_PalmBeach_2019 and represents processed elevation differences between roof and local ground returns. It fills missing building height attributes. Where the 2019 survey shows distinct roof levels within a mapped footprint, the generator may infer a shared podium and towers while preserving the mapped maximum height. These shapes are approximations and may not reflect later construction or the exact building. The lidar is public domain, courtesy of the U.S. Geological Survey. No USGS lidar is downloaded while playing. [Source lidar](https://s3-us-west-2.amazonaws.com/usgs-lidar-public/FL_Peninsular_FDEM_PalmBeach_2019/ept.json). No OpenStreetMap data is bundled.

The first visit needs internet access. Each visited area keeps its own copy of the city tiles in `dimensions/earthplatform/cubic/cities/openfreemap-v1/` inside the save. Keep these files and the accompanying `NOTICE.txt` when backing it up. They are separate from the normal terrain cache. Unvisited areas may use a newer map edition. If downloads fail, let the game retry. To fly offline, first cover the whole route online and keep the terrain cache as well as the world. If a saved city file is damaged and its original edition is still available, the game can fetch that edition again. Otherwise restore the file from a backup.

## Benchmark a saved city world

First visit the area online and make a separate copy of the game's `earthplatform/cache` directory. Run the benchmark from the repository's `minecraft/` directory. Use absolute paths to the cache copy and the save's `dimensions/earthplatform/cubic/generator.properties`.

```sh
EARTH_BENCH="/absolute/path/to/cache-copy" \
EARTH_BENCH_WORLD="/absolute/path/to/generator.properties" \
./gradlew test --tests '*CubicBench' --rerun -i
```

For fixed city places with recorded results, use the cases of [`scripts/perf/bench.py`](../scripts/perf/README.md).

The benchmark reports city plan time, cube time, save size and block entities, and fails if data is missing. It runs offline at the pinned home and copies the sibling `cities/` directory into a temporary world when cities are enabled. It rejects symbolic links and non-regular files in that directory. Keep the saved tiles and terrain cache populated for the area being measured; missing data can affect the result. The original world is not modified.

## Video credit

Keep this credit legible on screen and include the links in the description.

[OpenFreeMap](https://openfreemap.org/) · [© OpenMapTiles](https://openmaptiles.org/) · © OpenStreetMap contributors (ODbL) · https://www.openstreetmap.org/copyright

See [Earth Platform credits](../CREDITS.md) for terrain sources and [third-party notices](../THIRD_PARTY_NOTICES.md) before redistributing map data.

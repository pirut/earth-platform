# Real fields: crops and colours

New worlds made with **Cities & Roads** on draw each mapped farm field with one look (`FieldRules`); with it off, farmland is green. The one switch is Cities & Roads: the Customize screen, or `cities` in the server config. It is chosen when the world is made.

The save records two things. `earth.farmland=fields-ftw2e-2024` names the data the fields are drawn from, and every new world has it. `earth.cities` says whether the world has cities, and so fields. Worlds made by releases before this have `earth.farmland=green`, or no line, and stay exactly as they were, with cities too.

Fields are loaded in the background, and ground waits two seconds for them at most. When a load fails, or is still on its way, the cube is tried again a little later, so a hiccup of the field host leaves no mark. Ground is made as green farmland only when nothing at all has come from the host for a minute of asking, or when one square has failed for a minute (at least three tries) while others may load. The first square that comes from the host ends the first (one read from the disk cache does not); loading the failing square ends the second, and it is asked for less and less often. Cubes made afterwards have their fields. Offline with nothing downloaded, and where the file stays unreadable, the ground is green at once. A far column made without its fields is made again.

Cubes saved during a long outage, or over a square that kept failing, stay green.

## Lines, patches and steps

Near ground draws each field's lines along its long side, as drivers do: east to west or north to south, whichever the box round the whole field is longer in, never on a diagonal. A field that a field tile cuts is the exception: its direction comes from its number alone, whatever its shape. Every tile it is in, every session and every level then draws the same lines, and no tile beyond a column's own is ever read for them. The price is that some long cut fields have their rows across the short side, as some real farmers' fields do. Measured on 8 by 8 tiles (December 2026 data):

| Where | Fields cut by a tile | All fields: longer than 2 to 1 and rows across |
| --- | --- | --- |
| Beauce | 21.6 % | 1.9 % |
| Caen | 13.8 % | 0.7 % |
| Flevoland | 18.1 % | 1.6 % |
| Iowa | 16.1 % | 2.1 % |
| Punjab | 2.8 % | 0.4 % |

| Field | Lines |
| --- | --- |
| Wheat, rape, flax, beet, potatoes | pairs of wheel tracks (dirt path) every 20 blocks, and a ring of track 3 blocks in from the edge |
| Stubble | a swath of straw (stripped oak wood) every 7 blocks, and the same ring |
| Ploughed | furrows of terracotta, 2 blocks in 6 |
| Grass, fallow | mown stripes of moss, 3 blocks in 10 |
| Maize | none |

Ploughed fields also have broad patches of another tone (terracotta), the same at every level. Coarse dirt is not used, because with `earth.coarseDirt=false` it becomes grass. The lines are only one block wide, so only near ground and the first far level draw them: a wider voxel would sample them into dashes. Ripe wheat has no patches: a younger crop would go on growing.

Where a field's column stands above a neighbour, the dirt side of farmland, paths and grass shows under its top. Near ground handles it by what stands on that lower neighbour. Only the field data is asked: a step down to a road or a building keeps the field's own ground and shows its dirt side. On grassland steeper than a field's look allows (the limit at the end of this page), a step is left as it is.

- **Something tall** (ripe wheat, maize, rape, a hedge): it stands before the side, so the column keeps its own ground and plant, and no line of another colour follows the step.
- **Nothing tall** (a track or ring of track, the field's edge, stubble, root crops, flax, grass): the column's ground is a block whose sides match its top: stripped oak wood for wheat (wheat stands on farmland only, so the step is a row without it), oak planks for stubble and tracks, moss for everything else, with short grass on the root crops.

From far off, the first far level keeps the field's own far block on every column, steps included, and so do saved and edited cubes. That level draws a block's real side, so on stubble, grass and fallow, whose far blocks are dirt path and grass, a step still shows that block's own dirt side. Wheat (oak planks), maize, rape, flax, beet and potatoes have blocks that look alike on all sides. The sides are shaded as any block's are.

## Which crops

The shares for four regions come from public crop areas. The other regions are estimates.

| Region in the game | Figures used | Source |
| --- | --- | --- |
| Normandy and western France | Basse- and Haute-Normandie, 2023, arable land: cereals without maize 46 %, grain and green maize 21 %, rape 10 %, fibre flax 6 %, temporary grass and fodder 9 %, sugar beet 2 %, potatoes 2 %, other 4 % | Eurostat `apro_cpshr` |
| Dutch polders and Low Countries | Flevoland and Zeeland, 2023: cereals 27 %, potatoes 19 %, vegetables and other roots and bulbs 27 %, sugar beet 11 %, temporary grass 9 %, maize 5 %, flax 1 % | Eurostat `apro_cpshr` |
| Po valley | Lombardy, 2023: maize 35 %, grass and fodder 30 %, other cereals 25 %, soya 6 %, vegetables 3 % | Eurostat `apro_cpshr` |
| US corn belt | Iowa, 2024: maize 12.9 million acres, soya beans 10.05, hay 1.07 | [USDA NASS state overview](https://www.nass.usda.gov/Quick_Stats/Ag_Overview/stateOverview.php?state=Iowa&year=2024) |

The shares in the game are our own adaptation of Eurostat data (regions added together, crops grouped and rounded); Eurostat is not responsible for this adaptation. Eurostat data may be reused with the source named and changes stated ([Eurostat copyright notice](https://ec.europa.eu/eurostat/help/copyright-notice)); USDA NASS figures are works of the US government.

Permanent grassland is not in these shares: WorldCover maps most of it as grassland, which the game draws as pasture already.

Central Kansas is left out of the corn belt box: it is wheat country.

A cereal field is drawn in late summer: six in ten ripe, three cut to stubble, one ploughed. Every crop is full grown, because a younger one would go on growing up close and leave its far colour behind. Carrot plants stand for sugar beet and vegetables, potato plants also for soya, large ferns for maize and sunflowers for rape.

Where the ground is such that a two-block plant would lie in two cubes (one height in sixteen), a low one stands there instead: a fern for maize (ΔE 2 to the large ferns, up close) and a dandelion for rape (ΔE 16, visibly greener; no one-block plant comes nearer).

## Colours

No plants are drawn from far off, so a field is one block there. It is the block whose top texture is nearest to what the field's blocks average when seen at a slant: the crop texture (tinted where the game tints it) over the ground, with the ground showing through two crop planes. Averaged from the vanilla 1.21.1 textures; ΔE is CIE76, where about 2 is hard to see.

| Look | Near, average RGB | Far block | ΔE | ΔE straight down |
| --- | --- | --- | --- | --- |
| Ripe wheat | 162,141,73 | oak planks | 9.6 (was 22.2) | 3.3 (was 27.2) |
| Sugar beet | 102,117,48 | lime terracotta | 2.1 (was 4.5) | 9.8 (was 12.8) |
| Potatoes, soya | 112,120,58 | lime terracotta | 3.5 (was 7.8) | 14.0 (was 17.0) |
| Stubble | 148,122,65 | dirt path (also near) | 0 (was 25.5) | 0 |
| Ploughed | 144,104,77 | rooted dirt (also near) | 0 | 0 |
| Maize | 73,95,45 | green concrete | 3.5 | 3.8 |
| Rape | 136,148,47 | bamboo block | 10.0 | 9.3 |
| Flax | 83,112,76 | flowering azalea leaves | 10.9 | 7.4 |
| Pasture | 83,108,51 | grass block | 0.6 | 0.4 |

![Near and far colours](images/real-fields-near-far-colours.png)

The picture is computed from the textures, not taken in the game.

## Seen in the game

Without a shader, near Caen (December 2026), ripe wheat measured RGB 165,146,75 up close, as computed, and 160,129,79 far off, which is oak planks' own colour: ΔE about 12, a visible curve where real blocks end. No ordinary block matches. The nearest vanilla top texture is stripped bamboo block (ΔE 8.4 to the measured near colour), and the far renderer counts it as a log, so it would draw wheat fields as trees. A match needs the far renderer to colour a voxel apart from its block (a per-look tint), which is an engine change.

A field follows the slope of its hillside: none where the ground rises more than one block per block, along x and z summed, over 12 blocks each way.

## Between the fields

Where a country has something between its fields, it stands on the mapped outlines (`FieldEdges`). The boxes and shares are our own rough reading of the pages named, not a dataset, and nothing more is downloaded. The first box that holds a place decides.

| Where (as a box of latitude and longitude) | Between fields | Edges that have it | Read in |
| --- | --- | --- | --- |
| Beauce; Ukraine; the Cerrado | nothing: one crop meets the next | | [Beauce](https://en.wikipedia.org/wiki/Beauce), [Field system](https://en.wikipedia.org/wiki/Field_system) |
| Ireland's west (Connemara, the Burren: 52.8 to 54.3° N, west of 8.7° W), Yorkshire Dales | dry stone wall | 9 in 10 | [Burren](https://en.wikipedia.org/wiki/Burren), [Yorkshire Dales](https://en.wikipedia.org/wiki/Yorkshire_Dales), [Dry stone](https://en.wikipedia.org/wiki/Dry_stone) |
| Scotland | dry stone wall | 7 in 10 | same |
| Rest of Ireland; England and Wales; Brittany and Normandy | hedge | 85, 80, 75 in 100 | [Bocage](https://en.wikipedia.org/wiki/Bocage) |
| Flevoland, the Dutch and Belgian low country | water ditch | 85 to 90 in 100 | [Flevoland](https://en.wikipedia.org/wiki/Flevoland), [Polder](https://en.wikipedia.org/wiki/Polder) |
| US Great Plains | shelter belt of trees | 14 in 100, 5 in 100 east of 96° W | [Great Plains Shelterbelt](https://en.wikipedia.org/wiki/Great_Plains_Shelterbelt) |
| Punjab; Japan, Korea, the Yangtze plain; rice country in the rest of Asia | low earth bank (mud brick slab) | all | [Levee](https://en.wikipedia.org/wiki/Levee) |
| Rest of Europe | grass margin, some with a farm track | 1 in 5 has a track | |
| Anywhere else | the mown strip alone, as before | | |

- Outlines up to 3 m apart, or overlapping by as much, are one edge: one line, midway, which both fields share. Further apart, as across a lane, each field has its own line just inside its outline.
- A hedge, wall or ditch is open for 2 blocks in every 40, and every outline also has one opening beside the middle of its longest edge, so that no field is shut.
- A road or street cuts any line, as its blocks replace it.
- Posts and rails stand only round pasture on margins and on the plains, with a gate every 40 blocks and at the outline's own opening. Pasture is decided per field, not per column: a field sown with grass, or mapped as grassland in most of three places just inside it. A field the source cuts at a tile's border is asked tile by tile. So a crop field beside grassland that no outline covers has no fence.
- A ditch holds water only where the ground stands at least as high on all four sides; elsewhere it is grass.
- Near blocks draw everything. The first far level draws a hedge, wall, bank, ditch or track as a line at least one voxel wide; fences are not drawn there. At 4 blocks to a voxel and wider, the crops meet.
- Where the region's mix already has a row of trees on an edge, the trees stand in place of the ditch or margin.
- A city's plan reads none of this, so that no column waits for the plan that waits for it.

Not right yet:

- Openings are at even steps. They are not placed where a track or farm road reaches the field.
- The boxes are coarse: a country's border or a soil's edge does not end a hedge, and most regions outside Europe, the Plains, Punjab and paddy Asia have only the strip.
- The outlines are predicted. Where two fields' outlines miss each other by more than 3 m, there are two lines with a gap between, whether or not a lane lies there: nothing tells the two apart. A missed field has no edge.
- Walls are one block, so a player or mob can jump them; they do not keep animals in.

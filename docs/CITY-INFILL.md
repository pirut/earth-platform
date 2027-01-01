# Houses for streets that have none on the map

In Cairo, Karachi, Tehran or Bogota OpenStreetMap has every street and hardly a building. A world with the city style `streets-v4` lays plots along such streets and builds on them (`CityInfill`). This page has what was measured, why it is done by a rule, and the rule.

## What the map lacks

One map tile (1.3 to 2.4 km wide) for each place, of 27 December 2026. Streets were walked in steps of 10 m, and both sides looked at 8 m behind the pavement, where ESA WorldCover says that the ground is built up: how many of these points have a building within 8 m. The last three columns are the share of the built-up ground that lies under buildings.

| Place | Map: houses | Streets with a house beside them, now | with the rule | with Overture | Ground under houses, now | with the rule | with Overture |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Cairo centre | 883 | 9% | 92% | 59% | 6% | 40% | 23% |
| Giza (Faisal) | 44 | 1% | 96% | 34% | 1% | 48% | 14% |
| Giza by the pyramids | 443 | 4% | 92% | 34% | 2% | 44% | 13% |
| Lagos (Mushin) | 16,257 | 89% | 89% | 93% | 38% | 38% | 40% |
| Kinshasa (Ngaba) | 9,803 | 40% | 88% | 95% | 14% | 33% | 36% |
| Nairobi (Umoja) | 21,416 | 80% | 84% | 89% | 33% | 34% | 36% |
| Karachi (Orangi) | 27 | 1% | 95% | 96% | 0% | 36% | 43% |
| Delhi (Laxmi Nagar) | 3,588 | 36% | 88% | 66% | 15% | 37% | 26% |
| Mumbai (Dharavi-Sion) | 2,061 | 50% | 68% | 76% | 17% | 27% | 30% |
| Dhaka (Mirpur) | 21,362 | 96% | 96% | 96% | 60% | 60% | 50% |
| Jakarta (Tambora) | 35,698 | 91% | 91% | 92% | 51% | 51% | 52% |
| Manila (Tondo) | 25,971 | 88% | 89% | 93% | 48% | 49% | 51% |
| Hanoi (Dong Da) | 3,881 | 40% | 74% | 83% | 17% | 33% | 33% |
| Shanghai (Hongkou) | 1,162 | 36% | 61% | 60% | 19% | 27% | 27% |
| Chengdu (Wuhou) | 1,681 | 61% | 61% | 68% | 29% | 30% | 32% |
| Seoul (Mapo) | 7,278 | 78% | 83% | 83% | 31% | 33% | 32% |
| Riyadh (Malaz) | 1,271 | 37% | 77% | 55% | 20% | 39% | 28% |
| Tehran (Narmak) | 125 | 4% | 88% | 63% | 3% | 48% | 30% |
| Istanbul (Fatih) | 9,354 | 90% | 90% | 91% | 44% | 44% | 44% |
| Lima (Los Olivos) | 1,147 | 16% | 82% | 77% | 9% | 39% | 30% |
| Mexico City (Iztapalapa) | 468 | 10% | 83% | 73% | 7% | 44% | 38% |
| Bogota (Kennedy) | 760 | 10% | 87% | 86% | 5% | 42% | 40% |
| Sao Paulo (Sapopemba) | 29,911 | 87% | 87% | 91% | 46% | 47% | 49% |
| US suburb (Naperville IL) | 1,014 | 27% | 32% | 31% | 14% | 15% | 16% |
| Spanish town (Antequera) | 462 | 16% | 91% | 90% | 10% | 47% | 47% |
| Russian town (Uglich) | 968 | 71% | 71% | 79% | 15% | 15% | 18% |
| Edam | 2,547 | 80% | 80% | 80% | 40% | 40% | 40% |
| Accra (Nima) | 12,513 | 42% | 81% | 86% | 22% | 37% | 39% |
| Addis Ababa (Merkato) | 1,227 | 13% | 91% | 92% | 6% | 33% | 35% |
| Luxor | 1,230 | 21% | 90% | 74% | 10% | 41% | 35% |

Most places fall in two groups. Where people have mapped the houses, 71 to 96 of 100 points have one. Where they have not, it is 1 to 21. Kinshasa, Delhi, Hanoi, Accra, Mumbai, Riyadh and Shanghai have quarters of both kinds. Chengdu and Naperville are mapped, and low because houses there stand back from the street. Lagos is mapped nearly everywhere: of seven squares looked at, five got under 40 houses by the rule.

## A rule, or footprints from another source

| | Plots by rule | Overture Maps | Microsoft | Google Open Buildings |
| --- | --- | --- | --- | --- |
| Licence | none needed | ODbL, with CC BY parts | ODbL | CC BY 4.0 or ODbL |
| Read without a key | nothing to read | yes: one PMTiles file of 168 GB by range requests, zoom 14 | yes, whole files of about 75 km | yes, whole files of some 500 km |
| Download for one place | 0. Land cover and heights are read already | 0.1 to 3.5 MB for each map tile, 0.9 MB on average, and 10 KB of directory | 45 to 130 MB for a city | up to 8 GB |
| How long an edition stays | for good: what was read is saved with the world | 60 days, two releases. Each tile would have to be saved with the world, as those of OpenFreeMap are | not stated; files are replaced | the same one since 2023 |
| Streets with a house, in the worst places | Giza 96%, Cairo 92%, Tehran 88% | Giza 34%, Cairo 59%, Tehran 63% | in Overture already | in Overture already; only the south of the world |
| What it looks like | a plausible town | the real plan where a computer could tell the houses apart, as in Karachi; big gaps where they stand wall to wall | | |
| Server | none | a public bucket with no promise; one of some 45 requests was cut off after a minute | | |

**The rule now, and Overture later.** The densest cities need the rule in either case, as aerial pictures do not separate houses that touch. Overture would make the low towns real: Karachi, Bogota, Addis Ababa. It can go in front of the rule without changing it: its footprints would count as mapped ones, and the rule fills what is still missing.

## The rule

**Which ground.** Worked out for one map tile at a time.

- The ground is built up by land cover (10 m), and so is half of all ground within 45 m. That leaves out farms and scattered villages.
- The height map (DLR's WSF 3D, 90 m) has buildings there.
- At most 40 of 100 built-up spots within 90 m, streets not counted, have a mapped building within 8 m. Otherwise people have mapped the place, and what is open is open.
- Nothing is laid on squares, forecourts, footways, bridges and car parks that the map has with their area; on parks, pitches, playgrounds, cemeteries, schools, libraries, hospitals, industry, barracks, quarries, stadiums, rows of garages, airfields with their runways and taxiways, fields, meadows, grass, golf courses, sand, woods, water, historic sites such as the Giza plateau, railways or canals; or within 30 m of a landmark. None of that counts as ground that lacks houses either, so a campus or a rail yard does not make the mapped town round it look unmapped. Nor do the mapped sheds of a works make the bare streets beside it look mapped. It is read for every tile with a town, some 2 ms of the 20 to 520 ms a tile takes.

**The plots.**

1. Streets come in order of their class, then by their points. Motorways, ramps, bridges, driveways and aisles of car parks have no houses. Footpaths have them only where houses stand wall to wall.
2. Each side is walked from its start. Wherever a house of the size that is usual there fits, one is set, or a smaller one. It must not touch a mapped building, a street and its pavement, closed ground or another house. A street gets the room that is usual for its class, or what its mapped width or lanes are drawn with and 2 m of pavement, whichever is more. In the 52 tiles looked at no street had a width or a number of lanes, so today that is the class.
3. Two more rows follow behind the first, as deep blocks have houses in their middle. Small houses then fill corners in countries that build wall to wall.

**What stands on them.** By country: wall to wall (Egypt, South Asia, Latin America, the Mediterranean, the Middle East), very narrow houses (Vietnam), a house in a small yard (most of Africa, Indonesia), a house in a garden (northern Europe, North America, Japan), or long blocks of flats where roofs are high (China, Korea, Central Asia). Size and storeys follow the height map, with a spread from house to house; a main street has higher ones, and a house is at most about three times as high as it is wide.

**The same from every side.** A tile is worked out whole, from what that tile holds, and no house reaches over its edge. So chunks, far levels 0 to 3 and neighbours agree, and no tile waits for the next. A tile that lies on the date line is the same one from both sides.

**What is saved, and when a server is out.** Land cover and heights are saved with the world in `cities/infill-v1`, 1 to 4 KB for each tile. A street is then the same years later, or when a server does not answer. Only a whole answer is saved, and the first one saved stays. That a place has no height map at all is an answer too. A damaged file is told of in the log and made again, and only a file that was read and found damaged is replaced. One that cannot be read now, as when another program holds it, is asked for again and not replaced.

When the heights do not come within 20 seconds, the town is built for now with the usual height of the country. When land cover is refused, it has only its mapped houses for now. Neither is saved. What is made of such a tile is marked as lacking something, as ground without its trees or depth is, and whoever uses it has what lacks asked for again, at most once a second. Once it is there, far columns are made again.

Chunks are not, today. The world saves every chunk from the ground to the roofs as it is made, also one made for now, and such a chunk keeps its houses for good. That holds for all ground made without its data, so it is changed in the engine (branch `earth-100x/lacking-cubes`). The infill goes in before that, and both have to be in before a release. After it a chunk that lacks something is not saved and comes right when it is next loaded. The generator says of every chunk of such a town that it lacks something. A chunk that somebody changed during the outage is saved in either case and stays. It can keep half a house beside the whole one of its neighbor; in one check its walls were 10 m high, and 37 m beside it.

**Into the normal code.** The houses join the mapped footprints as they are read (`CitySource`), with outline and height, and marked as homes. A mapped building gets its use and its kind from the points and the land the map has there; a house of the rule does not, so it never becomes a shop, a school or a hospital. Streets, pavements, roofs, fronts, doors, rooms, the far levels and the rule that keeps villages out of towns treat them like any other building.

## What is not right

- The streets are real, the houses are not. Nobody will find their own.
- A mosque, a market or a tower that is not mapped is not there either; a house stands in its place.
- The height map knows a mean of 90 m. A lone tower makes its neighbours too high.
- Squares and yards that the map does not have as an area, and that land cover does not tell apart, are built over if a street leads past them. So are old quarters that are mapped as a protected area only, as whole towns are.
- The second and third row stand in the block without a path to the street. Their doors open to a gap between houses.
- Houses along trunk roads are no homes with a street door (`CityHome` leaves out trunk roads), as with mapped houses.
- There is a gap of a few metres along the edges of map tiles, every 1.2 to 2.4 km.
- One-storey houses, as in Kinshasa or the edge of Jakarta, have their own roofs up to 4 m voxels. In the ring of 8 m voxels they are lower than a voxel, and the far renderer evens their colour into the pavement round them (`FarMesher.evenCover`), as it does with mapped ones. From 16 m voxels on the horizon has the colours of a town again.
- Steep ground is not asked about. Land cover says that houses are there, and the building code sets each on its own slope.

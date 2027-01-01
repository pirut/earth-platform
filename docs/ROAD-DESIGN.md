# Mapped road design in horizon-v3

When `CityPlan.Terrain.horizonCities()` is enabled, `CityRoads` creates a road profile for each mapped segment. The setting defaults to false. Earlier city modes keep their existing road rules.

The profiles approximate road design with Minecraft blocks. They are not surveyed cross-sections, traffic restrictions, or certification against a design manual. The mod does not bundle FDOT data or manual pages.

## Map data and defaults

The mapped line determines a road's position and digitisation direction. Roads are not moved to a generated grid. Existing paved and unpaved, bridge, and layer classifications still apply.

`CitySource.RoadInfo` can provide one-way direction, ramp and expressway status, lane count, paved width, speed, subclass, service, country and nearby-building context. Missing numerical values are zero, an unknown country is empty, and the record itself may be null. Country comes from bundled boundaries. `CityRegions.left` determines driving side. Urban context means at least four building centres within 64 blocks of the segment midpoint, counted from the same source tile. Buildings in adjacent tiles are not counted, so tile edges can miss this context. It is not a DOT context class.

A positive mapped width or lane count takes precedence over its inferred value. A mapped width does not gain an inferred shoulder. Speed affects fallback lane widths and dash lengths, but a mapped speed limit is not necessarily a design speed. The OpenFreeMap development sample lacked lane count, width and speed, so most of its cross-sections are inferred even where centerlines and one-way direction are mapped.

## Width and layout

A one-way line represents one carriageway. Separately mapped one-way lines retain their mapped separation, without a second carriageway or median added to either line. A motorway label alone does not establish a divided road. A two-way line remains undivided.

Without a lane count, ordinary two-way roads use two lanes, ramps use one, and major one-way roads use two. Paths, service access and living streets use one. A supplied width can refine the count. Inferred two-way counts are even unless only one lane fits. A supplied odd two-way count is retained, but internal paint is omitted because the data does not identify turn or reversible lanes. Counts are capped at 12. The drawing extent, including sidewalks and bridge railings, is capped at the 18-block query margin. Widths are clipped to fit, with a minimum road radius of half a block.

Fallback lane widths in metres are:

| Palette | Urban local | Other urban | High speed / rural fallback |
| --- | --- | --- | --- |
| US | 3.048 (10 ft), below 60 km/h | 3.3528 (11 ft), 60–79 km/h | 3.6576 (12 ft), at least 80 km/h or nonurban |
| UK | 3.25 | 3.25 | 3.65 at least 80 km/h |
| Continental Europe | 3.0 | 3.25 | 3.5 at least 80 km/h |
| Japan | 2.75 | 3.25 | 3.5 at least 80 km/h |
| Australia | 3.0 | 3.3 | 3.5 at least 80 km/h |
| Unknown | 3.0 | 3.25 | 3.5 at least 80 km/h |

The US values are inspired by FDM Table 210.2.1. Its requirements also depend on context, design speed, freight designation, alignment and other conditions unavailable to the renderer. Its notes generally require 12-foot lanes on undivided two-lane roads, with conditional exceptions. The renderer's 10- and 11-foot defaults do not establish that an exception applies. Other palettes use visual defaults, not complete national design calculations. For non-US palettes, nonurban roads below 80 km/h use the other-urban column.

Where eligible, inferred paved shoulders are 1.5 m on high-speed roads, 0.65 m on other major roads and 0.25 m on smaller roads. On separately mapped expressway carriageways, the inferred inner shoulder is half the outer shoulder. Driving side and one-way direction determine which side is inner, while travel lanes stay centered on the mapped line. Bridges keep symmetric decks and railings. Eligible paved urban streets receive a curb and sidewalk up to 1.8 m wide, capped at two blocks. The curb material is a stylistic edge, not inferred curb paint or a parking restriction. Ramps, expressways, driveways, parking access, paths, bridges and unpaved roads do not receive inferred sidewalks.

## Paint and crossings

US two-lane opposing-flow lines are broken yellow. On ordinary undivided two-way roads with an even count of four or more lanes, one continuous yellow block stripe approximates the double solid yellow separation shown in TxDOT TMUTCD Part 3, Section 3B.01, paragraph 06 and Figure 3B-2. This assumes equal through-lane allocation; mapped data does not identify special turn or reversible lanes. Odd two-way counts keep their existing omission of internal paint. Same-direction lane separators remain broken white. The left travel edge of a US one-way road is yellow and the other edge is white, including when the line is digitised against traffic. UK, continental European, Japanese, Australian and neutral palettes use white ordinary lines. The renderer does not infer no-passing zones, stop controls, bus lanes, cycle lanes, turn arrows or yellow parking restrictions from road class.

US broken lines use a 10-foot mark and 30-foot gap. UK center lines use 2/4 m at up to 40 mph and 3/6 m above that threshold, approximated as 64 km/h. UK same-direction lane lines use 1/5 m and 2/7 m respectively. UK opposing-flow paint is omitted below 5.5 m of travel width. Japan uses an inferred 5/5 m local or 8/12 m high-speed module. Other palettes use an inferred 2/4 m local or 3/9 m high-speed module. These inferred modules are visual approximations, not rules for every jurisdiction.

Ordinary low-speed residential streets, living streets, paths, access lanes and unpaved roads have no inferred longitudinal paint. Multiple mapped lanes or a higher speed can permit markings on a residential road. Paint is omitted when effective lanes are narrower than 2.4 m. Stripe coverage is half open so an integer-coordinate centerline selects one of its two adjacent voxel centers.

At qualifying same-layer junctions, overlapping carriageways suppress longitudinal paint. Junctions are checked against finite segments, so their extensions cannot create a junction. A tiny numeric tolerance admits shared endpoints without extending finite segments by a road radius, and shared-node grade uses the actual mapped coordinate. A simple bend with two distinct arms does not produce a crosswalk; a shared mapped node with at least three distinct eligible same-layer arms can, including split T and four-way junctions. At eligible paved urban junctions with sidewalks and either an unsplit segment continuing through the node or at least three distinct eligible arms, US, continental European and Japanese palettes can draw inferred striped approach crossings. These are decorative, not mapped observations. UK, Australian and unknown palettes omit them because crossing and control details are missing. Ramps, expressways, bridges, roads on different layers and dirt roads do not produce inferred crossings. Complex junctions still lack lane connectivity and traffic-control data.

## Scale and precedence

Ground metres per block convert profile and dash lengths. A world-space tangent sets dash phase, so clipping or reversing a straight segment does not restart the pattern. Continuous phase around bends would require polyline chainage that `RoadInfo` does not contain.

Paint and crossing stripes disappear when the voxel step exceeds one, leaving solid asphalt rather than a distant checkerboard. Existing class filtering also omits minor roads at larger steps. The renderer does not add unmapped streets or guarantee that sub-voxel roads survive every coarse sample.

Buildings, corrected shoreline, water, generic bridge decks and suspension spans retain `CityPlan` precedence. Untagged roads do not become causeways over open water. A surviving shallow culvert receives plain paving. Bridge decks may retain road paint, without inferred pedestrian crossings. Suspension bridges keep their dedicated renderer.

## streets-v4

The experimental `streets-v4` style keeps the lanes and paint above and changes the rest in `CityStreets`. Its rules may change until its first public release.

- **Height.** A carriageway takes its height from a smoothed ground (a cubic B-spline over points 16 blocks apart), read at the centre line. It is level across and climbs in half blocks with slabs. Streets that cross bend each other from up to eight blocks beyond their carriageways, but never from further than 18 blocks from their centre lines, where the map is no longer read. So a crossing on a steep slope has no full step. The outer lanes of a street wider than 20 blocks run over to the ground beside it. Pavements lie half a block higher and come down again a block and a half before the house fronts, then run level with the ground there. Within six blocks of a street the ground is cut or filled to meet it, but never below water within three blocks.
- **Doors.** A building's ground floor is level with the paving at its longest wall, at most half a block above it and at most three blocks from the ground under its middle. Within six blocks of a doorway the paving gives way to the floor, half a block for each column, so it never stands above the doorstep and two blocks stay free under the lintel. A furnished home looks for its front door once the streets are laid, and counts a slab as the step it is; its steps never start in a carriageway. Ground right beside the paving is at most one step from it, on the low side of a hill too.
- **Bridges.** They are those of `horizon-v3`: every piece of the map has its own deck, five blocks up for each layer, with the same width, railings and piers. A street that leads to the end of one goes over to the height its deck starts at. The smoothed ground is brought there by up to four blocks, in full beside the deck and fading out over the next sixteen, so by a quarter of a block for each block at most. Under the bridge itself nothing is raised. A street that crosses below between the ends goes down by what it lacks for three clear blocks under the whole width of the deck, but never below the ground itself, and by 16 blocks at most. It goes down and comes up again by a quarter of a block for each block along the streets, and the streets that join it on the way go with it. One beside it, or one that passes over, stays. Where 16 blocks aren't enough, or the way down would reach another bridge's end, the street isn't brought down, and ends at the deck if it is too high for it. Where a deck leaves only three blocks or less over a street, the street has no half blocks. A deck covers the street it ends on. A street over a stream ends at a deck that is lower than the street. Nothing else about a street changes under a bridge. Where two tiles of the map have their own copies of a road, every chunk reads both, and the road counts once.
- **Width.** Without a mapped width or lane count, a carriageway in a town is 13 m for primary and secondary roads, 9.6 m for tertiary, 7 m for minor and 4 m for shared streets; one-way streets are narrower. It is never more than the usual gap between the house fronts allows with a pavement on each side.
- **Paving.** A centre is a place where 48% of the ground is built on, 40% where most buildings have five storeys or in a country that lays setts, or 28% along a street whose fronts are at most 13 m apart. The first two blend from one 64-block square to the next, like the built share itself. It also needs about thirty houses in the surrounding 200 blocks, or tall ones, so terraces keep their gardens and farms their yards. There paving runs from front to front and courts are paved. Mapped grass, pitches, sand and water are left alone beyond a street's own pavement, and beyond the path itself for paths and service roads.
- **Surface.** Low town centres in continental European countries that lay setts have a carriageway of dark setts (tuff bricks) between cobblestone gutters, smooth stone along the fronts and stone bricks in yards and squares. Streets below primary and secondary class in towns of the Netherlands, Belgium and Germany north of 52.9° are brick. Other streets are asphalt. The map tiles only tell paved from unpaved, so this goes by country, density and building height. A street has one country, that of its middle.
- **From afar.** Far levels 1–3 use the same widths, heights and surfaces, without slabs, gutters or the slopes at doorsteps. Small streets stay to level 3 where a town is paved throughout.

### Canals of streets-v4

`CityCanals` lays them into the ground and water that everything else is made from, so streets, houses and distant voxels meet the same water.

- **Where.** A column is a canal's if the map's `water` layer has it as anything but sea and the middle line of a canal (`waterway` of class `canal`, not in a tunnel, on an aqueduct or dry for part of the year) passes within 60 m. Where more than 85% of the canals of a square mile were water already, they are a harbour's docks and keep their own rules.
- **Level.** The water's height comes from a fixed grid of 512 blocks, never from the place that asks. Each cell looks at both banks of its canals every 16 blocks. A point of the grid is one block below the lower quarter of the banks in its own and the eight cells around, or as high as the water that was there already, where that is much of it. Where it is within a block and a half of the points around, it takes the height in the middle of theirs, so a flat town has one level. Between points the height runs evenly and is rounded to blocks. It is read at the nearest point of the middle line, so it is the same from bank to bank. Where a canal runs into water that was there already it comes to its level, by one block in eight at most. Where the banks in those cells differ by more than 48 blocks there is no canal.
- **Steps.** A step in the water is one block. The upper side has a sill of stone across the canal, one block under water, that the water falls over.
- **Banks.** The ground at the edge is one block over the water and rises no faster than a third of a block for each block over the next 12. A street beside a canal lies two blocks over it, with its pavement at most three. Quays are brick with a stone edge where streets are brick too, otherwise stone bricks, where 15% of the ground is built on. Elsewhere the bank is the ground's own. Where a canal at the level of the sea runs into a harbour, its own bed and banks go on to the harbour's water.
- **Crossings.** A street across a canal has a deck at least two blocks over the water, a mapped bridge one of three blocks. A street that only runs along the edge ends at the quay. A street that goes down under a bridge beside a canal goes down by half a block at most within 20 blocks of the water, and by half a block more for each block beyond that up to 32, so the canal never runs out into it, even where that leaves less room under the deck.

## References

- [FDOT Design Manual 2026, Chapter 210](https://fdotwww.blob.core.windows.net/sitefinity/docs/default-source/roadway/fdm/2026/2026fdm210arterialscollectors.pdf), Table 210.2.1 and notes: contextual lane widths.
- [FDOT 2026 Standard Plans, Index 711-001](https://fdotwww.blob.core.windows.net/sitefinity/docs/default-source/design/standardplans/2026/idx/711-001.pdf): US marking examples, including a white 10-foot mark and 30-foot gap skip line.
- [TxDOT TMUTCD, Part 3](https://www.txdot.gov/content/dam/docs/division/trf/tmutcd/part-3-markings.pdf), Section 3B.01, paragraph 06 and Figure 3B-2: double solid yellow separation for undivided two-way roads of four or more through lanes. The renderer approximates the pair with one continuous block stripe and cannot identify special turn or reversible-lane cases.
- [California MUTCD 2026, Chapter 3B](https://dot.ca.gov/-/media/dot-media/programs/safety-programs/documents/ca-mutcd/2026/2026-camutcd-2026-3b-a11y.pdf): corroborating multilane centerline guidance.
- [FHWA MUTCD, 11th edition, Part 3](https://mutcd.fhwa.dot.gov/pdfs/11th_Edition/part3.pdf): US pavement marking reference.
- [UK Traffic Signs Manual](https://www.gov.uk/government/publications/traffic-signs-manual), [Chapter 5](https://assets.publishing.service.gov.uk/media/5c4ace6ded915d38a0611abc/traffic-signs-manual-chapter-05.pdf): Sections 2.2–2.3, Figures 2-1 and 2-3, and Tables 2-1 and 2-2 cover center and lane line modules and narrow-road center lines.
- [MLIT Roads in Japan 2024](https://www.mlit.go.jp/road/road_e/pdf/ROAD2024web.pdf): road structure and class-dependent lane widths. The renderer does not infer a Japanese legal road class from an OpenMapTiles class.
- [Transport for NSW, road lines and markings](https://www.nsw.gov.au/driving-boating-and-transport/driving-nsw/roads-safety-and-rules/road-lanes-lines-markings/road-lines-markings): dividing, lane and edge lines. Australian widths in the table are visual defaults.
- [UN Convention on Road Signs and Signals, 1968](https://treaties.un.org/doc/Publication/UNTS/Volume%201091/volume-1091-I-16743-English.pdf): background on road marking meanings. The continental palette does not implement every national supplement.

`CityRoadsTest` has rendering fixtures for dimensions, regional paint, one-way edges, shoulders, stripe placement, dash phase, ramps, residential streets, coarse surfaces, junctions, bridges, water and the legacy gate.

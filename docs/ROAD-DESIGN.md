# Mapped road design

Cities & Roads is off by default. New worlds with it enabled use `urban-v5` and automatically request Overture building details. Existing saves keep their style. `CityRoads` designs each mapped segment in horizon-v3, urban-v4 and urban-v5. Earlier styles keep their own rules.

The profiles approximate road design with Minecraft blocks. They are not surveyed cross-sections, traffic restrictions, or certification against a design manual. The mod does not bundle FDOT data or manual pages.

## Map data and defaults

The mapped line determines a road's position and digitisation direction. Roads are not moved to a generated grid. Existing paved and unpaved, bridge, and layer classifications still apply.

`CitySource.RoadInfo` can provide one-way direction, ramp and expressway status, lane count, paved width, speed, subclass, service, country and nearby-building context. Missing numerical values are zero, an unknown country is empty, and the record itself may be null. Country comes from bundled boundaries. `CityRegions.left` determines driving side. Urban context means at least four building centres within 64 blocks of the segment midpoint, counted from the same source tile. Buildings in adjacent tiles are not counted, so tile edges can miss this context. It is not a DOT context class.

A positive mapped width or lane count takes precedence over its inferred value. A mapped width does not gain an inferred shoulder. Speed affects fallback lane widths and dash lengths, but a mapped speed limit is not necessarily a design speed. The OpenFreeMap development sample lacked lane count, width and speed, so most of its cross-sections are inferred even where centerlines and one-way direction are mapped.

## Street and bridge grades

Urban-v4 and urban-v5 use terrain and mapped road geometry to build connected street and bridge approach profiles. A bounded local grade calculation uses one block of rise per eight blocks of horizontal distance, before block rounding. Same-layer connections share grades. Crossings on different layers remain separate, including stacked decks. The profiles are approximations, and terrain or missing map data can still produce imperfect results. Suspension bridges retain their dedicated geometry. Horizon-v3 and older styles keep their existing elevation rules.

In V5, two endpoints clipped at the same map edge can coincide without forming a ramp. This exception applies only to a layer-zero road without a bridge tag and a positive-layer road. Both segments must run at least eight blocks in nearly the same direction into the tile. A separate endpoint connection still joins them.

At full detail, urban-v5 trims excess fill over former water after it chooses the street at each block. Eight passes spread a lower street grade along adjoining pavement, including sidewalks and paved paths, at one block per eight before rounding. Bare fill can step down toward streets or dry ground by one block per block. The old waterline and the street profile set lower limits. Nearby water, building bases and other ground can limit a cut. Dry banks and bridge decks keep their heights.

On dry ground at full detail, V5 can lower raised layer-zero paving toward a lower street, even across a junction. A driving lane can drop by one block at most, and only another driving lane can pull it down. Paths and verges can drop by up to four blocks. The cut stops at ground level. A narrow paved footway can rise one block if an adjoining street is at least two blocks higher and no adjoining surface is lower.

The dry adjustment leaves terrain, tagged ramps, direct bridge approaches and decks in place. It follows unbranched approaches for up to 128 blocks. Water, overhead clearance and adjoining deck joints can limit or prevent a change. These rules affect newly generated terrain only. Steps can remain where roads branch or paving meets a lot.

## V5 curbs and sidewalk corners

Consider a road built on fill above an old waterline at height 69. The road profile calls for 70, but the fill raises it to 72. Even after trimming, a target of 70⅛ rounds up to 71. That last block can stop a player walking diagonally onto the sidewalk.

At full detail, V5 checks for this rounding error on the fifth pass over repaired fill. The higher of the road profile and the old waterline sets the local minimum. The target must be exactly one eighth above the local minimum, and the rounded grade must be one block above it. The minimum must clear the old waterline and satisfy nearby water and ground limits. At least two of the four sides must touch driving lanes, all at that minimum.

A higher neighbour can only be a sidewalk under repair, one block up with the same minimum. Its other three sides must touch street paving at the minimum or one block above it, with every driving lane at the minimum. A higher diagonal must also be a repaired sidewalk one block up with the same minimum, connected to the lane through two such sidewalks.

At that outside corner, both neighbours beyond the corner must be between the minimum and two blocks above it. Only one can be bare repaired fill. Any driving lane must be at the minimum, and at most one paved neighbour can be two blocks up. That neighbour must itself be a sidewalk under repair with the same minimum.

V5 makes the cut on the final pass. It removes at most one block without pulling down other streets. The lane keeps its full paving block and paint.

### Fixed and repaired sidewalks

- **Fixed corners** have no room to lower the paving under either grade rule. They need exactly two lower sides meeting at a right angle. Both must be one block down, with the other two level. All four neighbours must be fixed street paving. The sidewalk’s own road profile must match at the centre and at both lower block centres. A missing or conflicting grade rules out the step. Checking the profile first avoids loading neighbouring layouts for every slope.
- **Repaired sidewalks** must hold the same height through the last two passes and stay above their local minimum. Normally all four neighbours must be street paving, level or one block lower, with at least one lower side. A sidewalk that has reached its minimum keeps its full block.

In both cases, any adjoining driving lanes must be on the low sides. On repaired fill the local minimum must clear the old waterline. Only paved streets on layer zero qualify. V5 skips end caps, junctions, crossings, ramps, bridge approaches, decks and paving eligible for the dry adjustments above. Water, protected shorelines, lamps, buildings and overhead roads can also rule out a change.

### When a slab would leave a high bank

A bottom slab splits a full step into two half steps. If any diagonal landing could be higher than the original sidewalk, V5 looks for a stair instead. Its high half must face a level neighbour and reach every high diagonal. Its low half must meet lower paving. A driving lane on the low side takes priority over a sidewalk. If no direction works or two tie, the full tile stays.

Two cases next to a lane that qualified for the final cut have their own landing rules.

- **Beside the lane**, a repaired sidewalk one block up gets a stair facing away from the lane if either far diagonal is high, even with low ground straight ahead.
- **Across the corner**, a repaired sidewalk still one block up can qualify through the two repaired sides even beside a bare bank. The stair faces any outside neighbour above the sidewalk. If both are higher, the stair faces the bare bank. If only the far diagonal is high, the stair faces the higher of the two outside neighbours. Equal heights favour the X axis.

Both cases use a slab when the outside edge needs no stair. Only the sidewalk surface changes. Polished andesite has matching slabs and stairs. Smooth stone has a matching slab. Minecraft has no smooth stone stairs, so the stair uses the slightly different stone texture. Other materials keep their full blocks.

A bank one block above the high half of a stair still takes a jump or a detour. Walls, lamps and vegetation can block a route even when the paving lines up. These rules apply worldwide to newly generated terrain. Changing the road fingerprint alone leaves saved blocks in place.

## V5 elevated motorway forks

At a shared endpoint, the ramp join still favors the nearer centerline. Farther into a split, two decks can overlap even after the join ends. At full detail, V5 can trim an inferred shoulder between them. Both bridges must carry one-way motorway traffic in nearly the same direction on different positive layers, with their surfaces one to four blocks apart. Exactly one must be a tagged ramp. A mapped width or lane count on either road rules out trimming.

V5 compares each block’s distance from the two travel edges by subtracting half the travel width from each centerline distance. It trims only the shoulder farther outside its lanes. A tie keeps the through road. If the block selected for removal carries paint or lies on or inside its travel edge, both decks stay. Different lane widths or counts can shift the shoulder seam sideways where the rule changes.

Piers and extra elevated levels block trimming. So does a competing lane or sidewalk, even if another road took precedence on that layer. The remaining deck keeps its grade and markings. If the upper deck stays, a stone-brick edge extends one to three blocks below it. Roads underneath stay in place. The rule adds no fences, and drops can remain between the diverging routes.

## V5 pedestrian squares

A closed layer-one pedestrian line wholly inside a tile can outline a ground-level square. Building outlines at street level must match at least three vertices and share a full edge with the square. A paved footway must meet one of the square’s vertices. V5 rejects the square if an elevated route crosses it or comes too close. Nearby mapped water and piers also block the conversion. If the evidence is missing or ambiguous, V5 keeps the line.

## V5 passages and bridge towers

Ordinary tunnels stay off the surface because their tags alone give no evidence of a deck. V5 can keep a short passage on a bridge when all these checks pass.

- A straight 3–16 m segment tagged `brunnel=tunnel` meets two distinct, nearly aligned `brunnel=bridge` approaches. Each adjoining segment measures at least 6 m. The joins must be unambiguous and inside one tile. Each segment must project to at least one block without a break.
- All three explicitly carry `surface=paved`, the same integer `layer` from 1 to 5 and the same `class` (trunk, primary, secondary or tertiary). Only `network` and `bicycle` may accompany those four tags. Network values must agree.

V5 can draw two uprights and a braced crossbeam for a unique Overture `bridge_structure` match with subtype `transportation`. Both sources must agree on a height of 48–200 m. The complete, freestanding footprint must be a single near-rectangle, 18–64 m by 2–10 m, with a minimum aspect ratio of 4:1 and room for at least 16 by 3 blocks. Height must reach 1.4 times the span. Parts, floor counts, roof or façade details and conflicting building uses rule it out. A frame alone supplies no road.

At full resolution (L0), V5 can lift the underside of an ordinary raised floor to leave four clear blocks over a dry, paved layer-zero road or two over a sidewalk or qualifying footway. Every overlapping floor must already start above the street and its roof must clear the new underside. Water, shore works, piers, bridges, lamps and special structures can block the adjustment.

Eligible footways are paved layer-zero paths tagged `footway` or `pedestrian`, at most 4 m wide with at most one lane. Missing width and lane count qualify. One-way, service, speed, ramp and expressway tags can disqualify them. Where only these paths overlap on dry ground, V5 can retain dry leaves more than four blocks above the highest of the surface, ground and path. It still clears trunks.

## Width and layout

A one-way line represents one carriageway. Separately mapped one-way lines retain their mapped separation, without a second carriageway or median added to either line. A motorway label alone does not establish a divided road. A two-way line remains undivided.

Without a lane count, ordinary two-way roads use two lanes, ramps use one, and one-way roads use two if fast or ranked primary or higher and one otherwise. Paths, service access and living streets use one. A supplied width can refine the count. Inferred two-way counts are even unless only one lane fits. A supplied odd two-way count is retained, but internal paint is omitted because the data does not identify turn or reversible lanes. Counts are capped at 12. The drawing extent, including sidewalks and bridge railings, is capped at the 18-block query margin. Widths are clipped to fit, with a minimum road radius of half a block.

V5 makes one exception for paved urban one-way `secondary` streets on layer zero. If both lane count and width are missing, V5 infers two lanes capped at 2.75 m each. This applies only when speed is unknown or at most 50 km/h. Bridges, links, ramps, expressways, living streets and roads with service tags are excluded.

### Fallback lane widths in metres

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

US two-lane opposing-flow lines are broken yellow. On ordinary undivided two-way roads with an even count of four or more lanes, one continuous yellow block stripe approximates the double solid yellow separation shown in TxDOT TMUTCD Part 3, Section 3B.01, paragraph 06 and Figure 3B-2. This assumes equal through-lane allocation; mapped data does not identify special turn or reversible lanes. Odd two-way counts keep their existing omission of internal paint. Same-direction lane separators remain broken white. Where edge lines apply, the left travel edge of a US one-way road is yellow and the other edge is white, including when the line is digitised against traffic. UK, continental European, Japanese, Australian and neutral palettes use white ordinary lines. The renderer does not infer no-passing zones, stop controls, bus lanes, cycle lanes, turn arrows or yellow parking restrictions from road class.

V5 skips edge lines beside sidewalks and on ramps. Elsewhere a marked road needs expressway status, a speed of at least 80 km/h, an outer shoulder of at least 0.75 blocks or a travel width of at least nine blocks for edge lines. Lane dividers can still appear without edge lines. Longitudinal paint stops within one block of a segment end on its rounded cap.

US broken lines use a 10-foot mark and 30-foot gap. UK center lines use 2/4 m at up to 40 mph and 3/6 m above that threshold, approximated as 64 km/h. UK same-direction lane lines use 1/5 m and 2/7 m respectively. UK opposing-flow paint is omitted below 5.5 m of travel width. Japan uses an inferred 5/5 m local or 8/12 m high-speed module. Other palettes use an inferred 2/4 m local or 3/9 m high-speed module. These inferred modules are visual approximations, not rules for every jurisdiction.

Ordinary low-speed residential streets, living streets, paths, access lanes and unpaved roads have no inferred longitudinal paint. Multiple mapped lanes or a higher speed can permit markings on a residential road. Paint is omitted when effective lanes are narrower than 2.4 m. Stripe coverage is half open so an integer-coordinate centerline selects one of its two adjacent voxel centers.

At qualifying same-layer junctions, overlapping carriageways suppress longitudinal paint. Junctions are checked against finite segments, so their extensions cannot create a junction. A tiny numeric tolerance admits shared endpoints without extending finite segments by a road radius, and shared-node grade uses the actual mapped coordinate. A simple bend with two distinct arms does not produce a crosswalk; a shared mapped node with at least three distinct eligible same-layer arms can, including split T and four-way junctions. At eligible paved urban junctions with sidewalks and either an unsplit segment continuing through the node or at least three distinct eligible arms, US, continental European and Japanese palettes can draw inferred striped approach crossings. These are decorative, not mapped observations. UK, Australian and unknown palettes omit them because crossing and control details are missing. Ramps, expressways, bridges, roads on different layers and dirt roads do not produce inferred crossings. Complex junctions still lack lane connectivity and traffic-control data.

## Scale and precedence

Ground metres per block convert profile and dash lengths. A world-space tangent sets dash phase, so clipping or reversing a straight segment does not restart the pattern. Continuous phase around bends would require polyline chainage that `RoadInfo` does not contain.

Paint and crossing stripes disappear when the voxel step exceeds one, leaving solid asphalt rather than a distant checkerboard. Existing class filtering also omits minor roads at larger steps. The renderer does not add unmapped streets or guarantee that sub-voxel roads survive every coarse sample.

Buildings, corrected shoreline, water, generic bridge decks and suspension spans retain `CityPlan` precedence. Untagged roads do not become causeways over open water. A surviving shallow culvert receives plain paving. Bridge decks may retain road paint, without inferred pedestrian crossings. Suspension bridges keep their dedicated renderer.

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

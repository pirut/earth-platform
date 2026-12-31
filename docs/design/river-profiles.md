# River profiles: one level for each stretch of a river

A design for new worlds with `earth.hydrology` v4. There is no code yet, only a probe.

Today three sources each give a level: `LakeLevels` (pools), `reachLevels` with `lakeSurface` (1,024-block cells) and `riverSurface` (32-block points). They meet along cell borders. That makes the staircase on the Rio Negro, and the pool at 245 beside the river at 242 on the Hoh.

## 1. What a river body is, and why the answer is local

**Water graph.** Its nodes are world-fixed samples of the mapped water: 64 blocks apart in wide water (the survey samples we keep already), 8 blocks in narrow water and river-map channels. Neighbours are joined if their ground differs by at most 8 m (`DROP`). A fall, a dam or dry land parts them. Nobody ever walks a whole body.

**Stretches.** Each 1,024-block square with water has one *centre*, its widest sample. A front runs from each centre through the water and starts late, by a fixed random part of `R`. A sample belongs to the front that comes first. No front runs farther than `R`. Fronts are slow in narrow water and where the ground falls, so they tend to meet there.

**Level.** One number for each stretch, read from its centre: the lowest 10 to 40% of the ground of the water within `D` along the water, weighted `(1 - d²/D²)²`.

- *Fixed distance.* A level depends only on data within `R + D`: 12 km (`R` 4,096, `D` 8,192 blocks), or 24 km for water over about 2 km wide. The Amazon's length does not matter.
- *No step at the border of that distance.* The weight is zero there, and so is its slope.
- *Same for all who ask.* Centres, delays and samples are fixed in the world; ties go by delay, then position.

**Probe**, 64-block samples, windows of 8 km. Each place was worked out twice, from windows with different corners. The two agreed on every sample.

| Place | Steps between neighbours: today | Profile |
|---|---|---|
| Rio Negro, `D` 8 km | 184, a staircase on the cell grid | 204, off the grid, but a zigzag in mid-river |
| Rio Negro, `D` 16 km | 184 | 79: one line across the river, the rest on small side water |
| Mississippi | 22 | 14 |
| Hoh (samples too coarse to prove much) | 27 | 1 |
| Three Gorges | 1,780, of them 319 over 8 blocks | 1,609, **of them 1,479 over 8 blocks: wrong** |

Two weak points. A river may still rise by one block downstream where the survey errs; only a walk to the sea could rule that out, and the probe did not count it. Just above a fall the window sees upstream only and reads too high; the bank rule (section 3) has to catch that.

## 2. Where the steps go, and what keeps a lake level

- **Steps** lie only where two stretches meet: where both fronts arrive together, blended between samples, so the line is smooth and off the grid. Falls over 8 m part the graph and stay where they are.
- **Lakes** keep the pools of `LakeLevels`. A pool is one node with one level, and no front enters it. A stretch that touches it and reads within 4 m of it takes its level.
- **Lakes too big for that** (over 16 km) are stretches. Where most samples agree to half a metre, the survey saw the surface, and that value is taken as it is, so all stretches of the lake get the same number.
- **Reservoirs newer than the survey** show the old valley. Their level comes from the shores, as in `drownedGround`, with the same tapered window. "Flat river water is no drowned valley" decides which case it is. This is the least certain part.

## 3. Banks

Walls come from water and ground that ask different sources. In this order:

1. **The level respects the bank.** A stretch lies no higher than 95% of its own shore, as pools do now.
2. **Steep water is cut short.** Where the ground under the water falls more than 1 in 20, `R` and `D` shrink, down to 32 blocks. A stream on a slope becomes a flight of short, level steps across it. This is for the Rio Negro's north bank (126 walls), Alleghe and the Hoh.
3. **The bank knows the water.** Fronts go on over dry ground for 16 blocks. A dry column there is raised to the highest water that touches it, by at most 4 blocks. If more is missing, the stretch is lowered instead, before any column is made.

Water then has air beside it only at a true step between two levels. The tests check that on every column; it is not assumed.

## 4. Near and far, cost, missing data

- **Same at every level.** Stretches never depend on the voxel. Beds may still differ by level (`lakeDepth`); that is not part of this.
- **Cost.** A column does one lookup in a kept tile, at every level, instead of 4 cells and 16 samples. The work is in the tile. Probe, 8 x 8 km, one thread: Rio Negro 1.2 s (`reachLevels` today: 7.1 s), Mississippi 64 ms (45 ms), Hoh 2 ms (21 ms); with `D` 16 km up to 5 s on the Rio Negro. Reading the wider window comes on top: 0.6 to 1.1 s the first time, on all threads. The limit for the build is today's time at every level; if it is missed, wide water goes to 128-block samples.
- **Offline or refused data.** A stretch notes what it lacked (`lackMark`, `testsSince`) and is judged again when it comes. The window is 24 km instead of 7 km, so more is fetched on arrival, and ground at the edge of saved data waits more often. That is a real price.

## 5. What it replaces

| Today | After, in v4 |
|---|---|
| `reachLevels`, the blending in `lakeSurface` | the stretch's level |
| `riverSurface`, `riverNode`, `groundNode` | river-map channels are nodes of the same graph |
| `drownedGround`, `fallingWater` | the shore rule, and the joins of the graph |
| `LakeLevels` | stays and only names pools; its rule for scraps beside rivers goes |
| `SlopeWater`, `FaintRivers` | stay; they say whether there is water, never how high |

Older worlds keep the old code unchanged.

## 6. Tests, and steps to build

**Tests**, each with deliberate breaks: the same level from other windows, in any order, from many threads and at every voxel; no step on a tile, cell or chunk border; a made-up river 200 km long whose level does not move when data beyond `R + D` does; a falling river with noise; a lake with a river in and out; a fall; a dam; no water above a dry neighbour. Then the 120 places before and after, and the 54 files of older worlds unchanged.

**Steps**, each its own PR:

1. The graph and its stretches as a class with tests, used by nothing.
2. Wide water takes its level from it, with the shore rule. Ends the Rio Negro's staircase. **Go or no-go: every reservoir keeps its level.**
3. River-map channels join. Ends the Hoh's three levels.
4. The bank rules. Ends the walls.
5. Remove what v4 no longer uses.

**To decide:** Is 24 km of data round a place acceptable? Is a rare one-block rise downstream?

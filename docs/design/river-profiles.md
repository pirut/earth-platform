# River levels: what the probe says

For new worlds with `earth.hydrology` v4. This replaces the older design of "stretches", which the review turned down. There is no code in the mod, only a probe.

**Answer: no-go as asked. Go for a smaller part: plain running rivers only, once it is about a thousand times cheaper.**

## What was tried

`reachLevels` gives all joined water in a cell of 1,024 blocks one number for each of its bodies. The probe gives each survey sample (64 blocks) a level of its own:

- It walks the joined water round the sample, up to 3,000 m and never more than 47 samples. It does not cross a drop over 8 m, a fall, a dam or dry land.
- It works out the river's own fall along that water and takes it off, so a falling river is not read from its lower end.
- The level is the mean of the lowest 10 to 40% of the ground, weighted `(1 - d²/R²)²`, so nothing steps where the walk ends.
- Between a fall of 3% and 5% it fades to the ground itself.
- Water over a valley older than its dam takes the middle of its shores, with the same weights.

42 places, windows 5 to 9 km across, at the survey's samples. "Steps" are between neighbouring samples of water. "New" means a step of 2 or more that is larger than today's. A second setting (2,000 m, 15 to 50%) gave much the same.

## Gate by gate

| Gate | Result |
|---|---|
| The reservoirs keep their level, with no more steps than today | **Fails.** 14 of the 24 get new steps of 2 or more: Primavera 129 (up to 7), Mooserboden 86 (up to 24), Three Gorges west 80 (up to 10), Belo Monte 62 (up to 10), Itaipu 33, Yacyretá 21, GERD south 19, Lake Mead by the dam 13, Jirau 10 |
| A river at about 1 in 250 lies no more than 1 under its bed | **Much better, not fully met.** Waimakariri (1 in 209): 523 of 1,159 samples too low become 44, steps of 2 or more 72 become 2. Hoh (1 in 187): 62 of 185 become 11, steps of 2 or more 3 become 0 |
| Rivers with locks | **Steps pass, depth does not.** No new step of 2 or more on the Moselle (2 places), Danube or Rhine. But on one part of the Moselle 122 of 1,235 samples lie more than 1 too low, 3 today: the walk passes a weir lower than 8 m |
| An estuary and a delta meet the sea at its level | **Not proven.** Gironde, Thames, Rhine and Ebro get no step of 2 or more. The Mississippi delta gets 73, up to 3, where the survey reads 2 to 6 m under the sea. The probe did not apply the mod's sea rules, so how any of them meets the sea was not measured |
| No place slower than today | **Fails by far.** 0.3 to 26 ms for each sample of a plain river, on a busy machine. That is 0.1 to 6 seconds for a cell. Today a cell takes 0.2 to 51 ms |
| No more data fetched | **Fails as built.** A sample's own ground is within the 7 x 7 cells read today. But the walk stops at drowned water and falls, and whether a neighbouring cell has those is worked out from *its* 7 x 7 cells. The probe read 13 x 13 |
| At most 32 MB kept | Should pass: 1 KB for a cell's levels, about 250 KB of work space for a thread. Estimated, not measured |

## What does work

**Left alone, the reservoirs stop failing.** In a third run, water over an old valley kept today's level, and plain water near it or near the sea went over to the new level by degrees, over 16 samples:

| | Steps of 2 or more | New |
|---|---|---|
| Primavera, Yacyretá, Itaipu, Belo Monte (2), Three Gorges by the dam, Baihetan, Nam Theun 2, Santo Antônio | as today, or 2 fewer | 0 |
| Three Gorges west | 162 to 160 | 2, one of 9 |
| GERD south | 17 to 26 | 9, up to 3 |
| Jirau, Lake Mead by the dam, above Santo Antônio | 63 to 54, 159 to 152, 75 to 68 | 2, 1, 1 |
| Orinoco (7.65, -66.2), with islands read as an old valley | 110 to 105 | 3, of 2 |
| Mooserboden | 0 to 23 | 23, of 2; the mod gives a pool this size one level, which the probe does not know |
| Itaipu north, Ticino, Rhône, Waimakariri, Hoh | 16 to 0, 7 to 0, 2 to 0, 72 to 2, 3 to 0 | 0, 0, 0, 2, 0 |

So the gain is on **rivers that fall fast**: one big step at a cell's edge becomes several of one block, and the river lies in its bed. The total number of steps goes up, because a falling river needs them.

On wide flat rivers it helps little. The Mississippi goes from 51 to 82 steps of one block, the Gironde from 133 to 287. There the level lies near the middle between two blocks, and small differences tip it over.

## What I would do

1. **Do not change water over old valleys.** The middle of near shores is not steadier than today's rule.
2. **Plain rivers that fall more than about 1 in 1,000 only.** Flat ones keep today's level, with a smooth change between.
3. **Solve the cost first, or stop.** One idea, not tried: one node for 4 x 4 samples (256 blocks) and levels read at those nodes, then blended between nodes of the same water. That is 256 times less work, and still not enough alone.
4. **Solve the data reach second.** Tell drops and falls from the survey's samples themselves, not from the neighbours' finished cells.
5. **Count weirs.** A step of 2 to 8 m in the survey across a whole river must stop the walk, or the water above a lock sinks.

If 3 or 4 cannot be met, today's `reachLevels` should stay. The bank rule (PR "water banks") already takes away most of the walls a player sees, at far less cost.

## Limits of this probe

- It compared levels at samples, not blocks in a world. No pictures, and nothing was looked at in the game.
- "Bed" is the middle of the survey within two samples, which is itself a guess for a narrow river.
- Xiluodu has no mapped water in its window, so it proves nothing. Times were taken while a full test run used the machine.

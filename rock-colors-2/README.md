# Rock and sand colours of dry country

Before (integration at a341e7b2) and after, drawn from real map data by the generator itself (relief v3, no game started) with the blocks' real texture colours. Each place has a row before and a row after, seen from above: close by (192 m wide), the first far level (192 m), the third (1 km) and the fifth (4 km).

- `from-the-side.png`: seven places as a player sees them, from blocks close by into the far levels: the Grand Canyon, Death Valley, Wadi Rum, the hills at Hoover Dam, Saguaro, Ormiston Gorge and the Brandberg. Three columns: before this PR, as the council last saw it (8ce70790), now.
- `round-3-rock-hills.png`: after the third round, where the sand seas are a list of outlines. Fossil Rock, Jebel Buhais, Mides, Font's Point and the Theban Hills, as a player sees them and from above. Three columns: round 1 (c21ff38d), round 2 (87ea283e), now.
- `round-3-dunes.png`: the same for Liwa, Erg Chebbi, the Rig-e Yalan in the Lut, Great Sand Dunes in Colorado and the Kelso Dunes.
- `round-2-dunes.png`: after the council's second round. Erg Chebbi and Liwa as a player sees them and from above. Three columns: before this PR, as last reviewed (c21ff38d), now.
- `round-2-rocks.png`: the same for Socotra beside the Haggier, Lanzarote's scrub, Wadi Rum and the Valley of Fire.
- `round-2-limestone.png`: limestone plains at Riyadh and Palmyra, buff sandstone and sand where they were white terracotta.
- `round-2-bushes.png`: dead bushes (crosses) in real red scrub, 96 x 96 m, as last reviewed and now: 31 and 193 in the Valley of Fire, 38 and 97 at AlUla.
- `volcanic-and-limestone.png`: Hoover Dam's hills and the desert beside I-11, Socotra's Diksam plateau and Haggier mountains.
- `deserts.png`: Death Valley, the Atacama's coast and its core, the Grand Canyon.
- `islands-and-red-rock.png`: Fuerteventura, Lanzarote, Wadi Rum, Petra.
- `red-sand.png`: Uluru, Dune 45 in the Namib, Monument Valley, Zion.
- `more.png`: Zhangye, Jebel Shams in Oman, the Judean Desert over the Dead Sea, Guadalupe.
- `after-elsewhere.png`, `after-granite.png`: after only, for the Mojave, the Sonora, the Sahara, the Zagros, Purnululu, Troodos, St Catherine, Capitol Reef.

What to look at:

- Hoover's steep hills have no pale sandstone patches any more, Ormiston's quartzite is red, and the Brandberg is brown granite, not black lava.
- No orange and no dark red contour bands on Hoover's hills; no red canyon on Socotra, in Oman or on the islands.
- A plain is one ground with soft drifts of a second one, and calmer with distance. Where sand meets grit there is an edge; it is ragged over some tens of blocks.
- The Grand Canyon from the rim down: cream cliffs, the deep red Hermit, red-brown Supai in bands, the brown Redwall, a pale line in the Muav, grey-green Tonto, dark schist.
- Uluru's rock is the same block for block.

Blue spots on Lanzarote, in Wadi Rum's wall and at Uluru's foot are false ponds; they were there before and belong to another thread. The green and brown speckle where sparse grass grows (Lanzarote, Guadalupe, Purnululu, Troodos, Hoover's I-11) is the older rule for grass and is as it was.

## How noisy the ground is

Ground without plants, **before / first version of this change / now**. "Now" is measured again after the council's first round. Saguaro, Ormiston and Hoover's hills are new in the table, so they have only the last number.

How many of a hundred neighbouring voxels have a different block:

| Place | Close by | 1st far level | 3rd | 5th |
|---|---|---|---|---|
| GrandCanyon | 17.4 / 0.4 / **0.6** | 19.2 / 5.7 / **3.3** | 18.9 / 17.2 / **14.8** | 38.4 / 34.5 / **37.1** |
| DeathValley | 7.2 / 44.8 / **3.2** | 7.5 / 66.3 / **3.6** | 11.2 / 51.5 / **4.3** | 12.6 / 53.7 / **12.8** |
| WadiRum | 6.8 / 55.1 / **3.4** | 5.9 / 69.3 / **5.0** | 12.1 / 48.9 / **4.0** | 21.7 / 48.9 / **23.1** |
| AtacamaCore | 45.2 / 35.3 / **3.9** | 44.9 / 52.1 / **4.8** | 38.5 / 43.9 / **0.6** | 46.9 / 48.9 / **4.6** |
| Petra | 16.5 / 27.5 / **5.8** | 16.3 / 35.8 / **7.6** | 26.5 / 40.5 / **13.6** | 44.6 / 52.0 / **37.9** |
| Hoover | 3.6 / 20.2 / **13.1** | 5.2 / 31.5 / **19.2** | 27.6 / 44.7 / **8.5** | 13.6 / 51.8 / **17.8** |
| HooverI11 | 18.3 / 35.2 / **13.8** | 20.8 / 53.5 / **14.1** | 53.3 / 47.4 / **22.0** | 39.7 / 53.0 / **16.0** |
| Lanzarote | 44.0 / 44.1 / **9.9** | 49.2 / 49.5 / **8.6** | 45.6 / 45.0 / **14.3** | 45.5 / 46.6 / **26.4** |
| Fuerteventura | 0.0 / 47.8 / **3.2** | 0.0 / 47.1 / **5.7** | 10.2 / 51.4 / **11.9** | 5.0 / 57.0 / **15.5** |
| Uluru | 7.3 / 7.3 / **7.3** | 13.5 / 13.5 / **13.5** | 28.6 / 30.1 / **28.8** | 5.0 / 39.3 / **5.3** |
| MonumentValley | 0.0 / 10.7 / **2.7** | 0.0 / 13.9 / **4.1** | 2.6 / 10.5 / **0.0** | 2.5 / 14.6 / **4.4** |
| Zion | 23.9 / 0.4 / **1.0** | 20.9 / 2.6 / **3.1** | 18.1 / 15.1 / **16.1** | 25.8 / 26.9 / **32.9** |
| Diksam | 22.8 / 28.3 / **5.7** | 26.3 / 43.0 / **8.8** | 47.2 / 48.4 / **8.5** | 55.3 / 54.6 / **25.2** |
| Haggier | 40.3 / 27.7 / **12.1** | 44.1 / 28.2 / **13.0** | 33.3 / 33.8 / **23.9** | 44.3 / 44.3 / **37.9** |
| AtacamaCoast | 35.6 / 32.1 / **4.5** | 35.9 / 49.2 / **5.9** | 25.0 / 42.9 / **1.1** | 35.4 / 48.7 / **4.9** |
| CapitolReef | 25.8 / 25.6 / **5.6** | 28.1 / 36.5 / **8.0** | 31.0 / 34.1 / **17.6** | 48.1 / 50.2 / **41.0** |
| Zhangye | 3.3 / 34.2 / **6.8** | 0.0 / 54.9 / **5.7** | 5.9 / 45.9 / **1.9** | 16.6 / 52.2 / **6.8** |
| JebelShams | 46.3 / 13.2 / **6.1** | 47.2 / 20.3 / **9.4** | 51.8 / 39.5 / **19.0** | 59.1 / 54.1 / **39.2** |
| DeadSea | 8.5 / 26.6 / **4.4** | 8.5 / 41.1 / **7.0** | 15.7 / 31.7 / **7.7** | 14.5 / 39.4 / **15.6** |
| Guadalupe | 48.6 / 47.7 / **5.0** | 48.5 / 47.1 / **6.5** | 48.5 / 48.2 / **11.5** | 53.9 / 48.3 / **24.7** |
| Mojave | 2.2 / 27.3 / **5.0** | 2.6 / 44.4 / **5.2** | 13.1 / 38.9 / **8.8** | 27.3 / 45.0 / **18.2** |
| Sonora | 11.6 / 31.2 / **7.6** | 13.4 / 43.9 / **8.6** | 26.2 / 40.1 / **6.9** | 26.2 / 44.7 / **17.6** |
| Sahara | 6.2 / 34.3 / **4.1** | 6.5 / 54.2 / **5.0** | 7.6 / 46.4 / **0.8** | 7.2 / 51.9 / **2.4** |
| Zagros | 19.5 / 7.1 / **3.2** | 19.6 / 11.1 / **5.1** | 28.5 / 27.3 / **13.1** | 24.1 / 43.9 / **33.9** |
| Purnululu | 47.9 / 47.8 / **3.1** | 47.8 / 47.7 / **4.6** | 46.8 / 45.9 / **0.6** | 49.5 / 48.2 / **17.2** |
| Troodos | 39.7 / 39.7 / **39.7** | 48.6 / 48.6 / **48.6** | 56.5 / 56.5 / **56.5** | 51.6 / 51.6 / **51.6** |
| StCatherine | 40.7 / 19.7 / **11.8** | 45.1 / 27.5 / **17.7** | 46.0 / 40.4 / **14.9** | 48.8 / 52.0 / **16.2** |
| Dune45 | 0.0 / 0.0 / **0.0** | 0.0 / 0.0 / **0.0** | 9.4 / 0.0 / **0.0** | 12.8 / 0.0 / **0.0** |
| SaguaroS | **4.4** | **5.0** | **2.4** | **10.6** |
| Ormiston | **1.8** | **5.4** | **13.9** | **37.6** |
| HooverHills | **29.4** | **23.9** | **5.5** | **14.7** |

The mean jump in brightness from a voxel to its neighbour (0 to 255, blocks that are the same count as 0):

| Place | Close by | 1st far level | 3rd | 5th |
|---|---|---|---|---|
| GrandCanyon | 3.69 / 0.05 / **0.12** | 4.76 / 0.97 / **0.75** | 6.35 / 3.97 / **4.66** | 11.30 / 7.72 / **8.97** |
| DeathValley | 6.12 / 23.35 / **1.96** | 6.40 / 36.22 / **1.70** | 8.82 / 19.24 / **1.73** | 9.93 / 19.84 / **2.87** |
| WadiRum | 6.02 / 27.37 / **1.33** | 5.24 / 37.81 / **1.48** | 10.60 / 20.44 / **1.97** | 11.89 / 19.84 / **11.45** |
| AtacamaCore | 35.46 / 16.89 / **0.17** | 35.57 / 26.91 / **0.02** | 27.26 / 19.52 / **0.29** | 33.88 / 23.12 / **1.90** |
| Petra | 11.09 / 13.08 / **2.87** | 10.91 / 17.37 / **2.92** | 19.42 / 14.71 / **4.91** | 29.32 / 17.33 / **15.17** |
| Hoover | 1.84 / 3.81 / **2.24** | 2.79 / 6.00 / **3.36** | 15.25 / 9.00 / **0.96** | 11.09 / 9.91 / **1.68** |
| HooverI11 | 16.07 / 3.61 / **2.46** | 17.37 / 5.98 / **2.45** | 39.05 / 6.68 / **1.01** | 22.94 / 7.45 / **1.46** |
| Lanzarote | 9.75 / 11.95 / **4.58** | 8.84 / 11.43 / **2.57** | 18.67 / 12.70 / **5.15** | 33.73 / 15.41 / **8.92** |
| Fuerteventura | 0.00 / 10.65 / **0.66** | 0.00 / 10.68 / **1.12** | 2.83 / 9.29 / **2.19** | 0.85 / 10.01 / **3.20** |
| Uluru | 0.54 / 0.53 / **0.54** | 1.00 / 0.98 / **0.99** | 2.46 / 2.47 / **2.29** | 0.57 / 6.08 / **0.50** |
| MonumentValley | 0.00 / 1.84 / **0.52** | 0.00 / 2.45 / **0.80** | 0.89 / 1.83 / **0.00** | 0.65 / 2.51 / **0.84** |
| Zion | 22.71 / 0.04 / **0.10** | 18.73 / 0.26 / **0.30** | 4.21 / 3.40 / **3.70** | 6.39 / 7.34 / **7.95** |
| Diksam | 16.32 / 11.53 / **4.00** | 19.15 / 20.20 / **6.68** | 30.97 / 14.66 / **4.31** | 37.20 / 17.73 / **11.05** |
| Haggier | 7.35 / 7.61 / **4.70** | 7.88 / 8.45 / **5.54** | 10.39 / 15.00 / **11.35** | 14.78 / 21.81 / **19.18** |
| AtacamaCoast | 8.53 / 5.29 / **0.33** | 8.67 / 9.21 / **0.22** | 6.71 / 7.39 / **0.23** | 22.12 / 9.03 / **1.05** |
| CapitolReef | 25.72 / 8.50 / **1.08** | 27.67 / 11.90 / **2.14** | 18.25 / 8.84 / **6.10** | 26.76 / 11.34 / **9.83** |
| Zhangye | 2.30 / 8.44 / **2.65** | 0.00 / 9.30 / **0.55** | 3.86 / 4.95 / **0.38** | 12.20 / 6.47 / **1.62** |
| JebelShams | 31.58 / 5.59 / **3.67** | 32.20 / 9.96 / **6.03** | 30.35 / 15.26 / **9.70** | 36.29 / 22.89 / **18.98** |
| DeadSea | 7.27 / 12.34 / **0.75** | 7.20 / 20.88 / **1.41** | 12.58 / 15.36 / **2.92** | 10.88 / 19.79 / **6.46** |
| Guadalupe | 7.24 / 10.70 / **1.54** | 7.50 / 10.53 / **1.80** | 13.95 / 12.55 / **4.07** | 26.57 / 15.46 / **8.61** |
| Mojave | 1.40 / 2.67 / **0.29** | 1.65 / 4.68 / **0.13** | 13.23 / 4.74 / **0.06** | 24.66 / 7.51 / **0.03** |
| Sonora | 12.80 / 3.15 / **2.58** | 14.71 / 5.37 / **3.24** | 28.81 / 4.73 / **0.02** | 28.18 / 7.28 / **0.40** |
| Sahara | 5.29 / 2.43 / **0.31** | 5.56 / 4.21 / **0.27** | 6.50 / 3.30 / **0.05** | 6.17 / 3.92 / **0.13** |
| Zagros | 8.81 / 4.06 / **2.18** | 7.87 / 6.52 / **3.32** | 24.83 / 14.09 / **7.52** | 18.39 / 23.37 / **18.90** |
| Purnululu | 10.26 / 10.23 / **0.65** | 10.26 / 10.16 / **0.99** | 9.98 / 9.59 / **0.06** | 14.94 / 13.60 / **5.80** |
| Troodos | 7.75 / 7.75 / **7.75** | 9.77 / 9.77 / **9.77** | 10.11 / 10.11 / **10.11** | 12.06 / 12.06 / **12.06** |
| StCatherine | 29.37 / 1.86 / **0.76** | 31.32 / 2.36 / **0.80** | 29.18 / 2.36 / **0.75** | 32.03 / 2.87 / **0.84** |
| Dune45 | 0.00 / 0.00 / **0.00** | 0.00 / 0.00 / **0.00** | 8.00 / 0.00 / **0.00** | 10.87 / 0.00 / **0.00** |
| SaguaroS | **0.85** | **1.73** | **0.26** | **0.47** |
| Ormiston | **0.25** | **0.54** | **2.14** | **8.53** |
| HooverHills | **12.11** | **5.40** | **0.69** | **2.23** |

Higher than at the last review, and why: Hoover, I-11, the Sonora and the Mojave, and Death Valley at the far levels. Scrub now has small drifts of sand for its cacti and a second ground that holds dead bushes. The two grounds are close in brightness, so the jump stays small at far levels. Hoover's hills are steep volcanic rock in streaks of four browns and grays.

Higher than before this change, and why: Hoover close by, Fuerteventura, Zhangye and Monument Valley were solid red sand; Zion's fifth level has its bands, and Haggier's far levels have pale and grey beds where all was red. Wadi Rum's fifth level is the mesas, not the floor. On the Mojave and the Zagros more neighbours differ here and there, but by less. Troodos is not touched by this change.

## After the council's second round

Places of `round-2-dunes.png` and `round-2-rocks.png`, **before this PR / as last reviewed / now**. Neighbours with a different block, of a hundred:

| Place | Close by | 1st far level | 3rd | 5th |
|---|---|---|---|---|
| Erg Chebbi | 7.6 / 5.4 / **0.0** | 6.9 / 8.0 / **0.0** | 7.1 / 9.1 / **0.0** | 7.7 / 11.3 / **6.5** |
| Liwa | 7.7 / 1.8 / **0.0** | 8.8 / 2.6 / **0.0** | 8.0 / 2.2 / **0.4** | 9.1 / 9.9 / **2.6** |
| Beside the Haggier | 15.8 / 0.2 / **0.4** | 18.4 / 4.1 / **3.6** | 39.4 / 15.7 / **15.6** | 47.0 / 36.4 / **27.1** |
| Lanzarote's scrub | 46.2 / 7.2 / **7.8** | 48.5 / 11.8 / **11.1** | 31.7 / 15.6 / **8.8** | 48.4 / 25.7 / **24.9** |
| Wadi Rum | 6.8 / 3.4 / **3.4** | 5.9 / 5.0 / **5.0** | 12.1 / 4.0 / **4.0** | 21.7 / 23.1 / **23.1** |

Riyadh (as last reviewed / now: 4.0 / **3.4**, 5.8 / **5.8**, 1.4 / **1.7**, 6.0 / **5.9**) and Palmyra (8.2 / **7.3**, 9.3 / **8.9**, 8.4 / **7.6**, 12.5 / **12.2**) are as calm as before.

Of the tables above, Lanzarote, the Dead Sea, Zagros, Diksam, Haggier, Jebel Shams, Petra and Wadi Rum were measured again after this round; the last five are the same. The Dead Sea and the Zagros are a little less calm, for buff and tan limestone differ more in brightness than the two pale clays did. `more.png` and `after-elsewhere.png` still show those two as they were in round 1. Beside the Haggier the jumps in brightness are larger than at the last review (8.33 for 3.57 at the third level), because pale and grey-brown beds differ more than two reds.

# Cities seen from far away

Offline drawings of `streets-v4`, before and after the change, not screenshots: each block has the mean color of its texture, and there is no light or shader, and only a little haze in the flight views. They are drawn from the generated far columns, with the cover the far mesher gives them and the game's block and fluid tags bound.

- `*-levels.png`: the same 2 km of a city at 4, 8, 16, 32 and 64 m voxels (far levels 2 to 6), before above, after below.
- `*-flight.png`: the view from a plane 260 m up (El Paso: 400 m, looking south into Mexico) over some 15 km of city, before above, after below. Each distance has the voxels the game draws there: 4 m up to 1.4 km, 8 m to 2.8 km, 16 m to 5.6 km, 32 m to 11.2 km, 64 m beyond.
- `elpaso-border.png`: 5 km round the border of El Paso and Ciudad Juárez at 16, 32 and 64 m voxels, before above, after below. The border is where the country data has it, which is not quite the river.

"Before" is the branch earth-100x/city-green (#519) at 69aa983a (the levels of the ten cities: at 7a72612b), "after" is earth-100x/far-cities.

**The building heights are a stand-in.** DLR's server for the measured heights (WSF 3D) refused connections on the day. Both sides use heights worked out from the mapped buildings of each city, in cells as large as DLR's.

## Mean color and speckle

Of each 2 km square, at far levels 2 to 6. Speckle, after the color, is the share of neighboring voxels whose colors clearly differ, in percent. A step is the distance in RGB between the mean colors of two levels.

| City | | L2 | L3 | L4 | L5 | L6 | step 2-3 | 3-4 | 4-5 | 5-6 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Jakarta | before | #7f746d 35 | #8a7e78 39 | #c3a18a 16 | #c4a28b 24 | #c5a48f 29 | 19 | 69 | 2 | 5 |
|  | after | #7f746d 35 | #80756e 41 | #8c8375 48 | #898172 56 | #867d6f 54 | 2 | 19 | 5 | 5 |
| Kinshasa | before | #6a725c 12 | #707761 11 | #9d967f 21 | #9e9881 27 | #9c9782 32 | 9 | 63 | 2 | 2 |
|  | after | #6a725c 12 | #6f7660 12 | #7e816b 40 | #7b7f68 44 | #767a61 45 | 7 | 22 | 5 | 9 |
| Edam | before | #5f6a48 14 | #606e4c 17 | #646441 15 | #646440 20 | #646441 24 | 6 | 16 | 0 | 1 |
|  | after | #5f6a48 14 | #5f6a48 17 | #5e6844 26 | #5f6945 29 | #5b6944 30 | 1 | 4 | 2 | 4 |
| Naperville | before | #526342 17 | #546843 37 | #415e31 26 | #405e30 31 | #3e5e2d 35 | 5 | 29 | 1 | 4 |
|  | after | #526342 17 | #516441 37 | #476532 33 | #466431 35 | #44632f 36 | 3 | 17 | 2 | 3 |
| Paris | before | #737370 23 | #777673 32 | #4b4948 10 | #494949 11 | #4a4a4a 14 | 5 | 75 | 2 | 2 |
|  | after | #737370 23 | #767573 32 | #74746d 46 | #73736d 44 | #74736e 43 | 5 | 6 | 1 | 2 |
| Manhattan | before | #6b6e6c 21 | #707270 26 | #8a8d88 23 | #8b8d89 31 | #939691 32 | 7 | 45 | 1 | 14 |
|  | after | #6b6e6c 21 | #6f7170 26 | #6a6c67 47 | #696b67 50 | #676965 47 | 7 | 12 | 2 | 3 |
| Phoenix | before | #847c68 20 | #8f8673 28 | #62615e 12 | #605f5d 15 | #60605e 20 | 19 | 62 | 3 | 1 |
|  | after | #847c68 20 | #89806c 28 | #908770 49 | #8b846d 51 | #87806d 55 | 7 | 11 | 7 | 6 |
| Tokyo | before | #70706d 29 | #7d7d79 35 | #656765 13 | #626462 17 | #5c5e5c 22 | 22 | 38 | 5 | 10 |
|  | after | #70706d 29 | #747571 36 | #767771 43 | #747570 45 | #73746e 45 | 8 | 3 | 3 | 2 |
| Cairo | before | #7c7873 16 | #8c8781  9 | #c5af8f 12 | #c6b190 14 | #c8b592 15 | 26 | 71 | 3 | 5 |
|  | after | #7c7873 16 | #8a857f 10 | #a69d88 48 | #9d957e 52 | #978f7b 53 | 24 | 37 | 15 | 9 |
| Rome | before | #7e756e 24 | #817770 32 | #976b59 21 | #996b59 28 | #9b6d5c 31 | 4 | 34 | 2 | 4 |
|  | after | #7e756e 24 | #80776f 32 | #837b6f 47 | #82796e 49 | #81786d 51 | 3 | 5 | 2 | 2 |
| Mean | before | | | | | | 12 | 50 | 2 | 5 |
| Mean | after | | | | | | 7 | 14 | 4 | 4 |

Level 3 differs a little as well, as the streets of a town now stay at 8 m voxels.

Where the map has few houses (most of Cairo, much of Jakarta and Kinshasa) the near levels show bare ground between streets, and the far ones a town. #527 puts houses there. With its houses in levels 2 and 3 (and without the streets this change keeps at level 3) the step into level 4 is smaller than the one before it on average, though not in Edam, Naperville, Paris and Manhattan:

| City | L2 | L3 | L4 | step 2-3 | 3-4 |
| --- | --- | --- | --- | --- | --- |
| Jakarta | #7f746d 35 | #8a7e78 39 | #8c8375 48 | 19 | 6 |
| Kinshasa | #6f765e 22 | #777e66 25 | #7e816b 40 | 14 | 9 |
| Edam | #5f6a48 14 | #606e4c 17 | #5e6844 26 | 6 | 10 |
| Naperville | #526443 17 | #546844 37 | #476532 33 | 5 | 22 |
| Paris | #737370 23 | #777673 32 | #74746d 46 | 5 | 7 |
| Manhattan | #6b6e6c 21 | #6f7270 26 | #6a6c67 47 | 7 | 12 |
| Phoenix | #847c68 20 | #8f8673 28 | #908770 49 | 19 | 3 |
| Tokyo | #70706d 29 | #7d7d79 35 | #767771 43 | 22 | 12 |
| Cairo | #8f887b 28 | #9d988d 32 | #a69d88 48 | 28 | 11 |
| Rome | #7e756e 24 | #817770 32 | #837b6f 47 | 4 | 4 |
| Mean | | | | 13 | 10 |

Coarser voxels are bound to speckle more, as fewer of them lie in one roof. Level 2 thinned to every fourth, eighth and sixteenth voxel has a speckle of 30 to 70, 35 to 76 and 38 to 80 in these cities, and levels 4 to 6 now have 26 to 49, 29 to 56 and 30 to 55.

What is still made up: where the streets at 16 and 32 m voxels run, and which voxel is a roof. No map tiles are loaded that far out.

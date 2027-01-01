# Cities seen from far away

Offline drawings of `streets-v4`, before and after the change, not screenshots: each block has the mean color of its texture, and there is no light or shader, and only a little haze in the flight views. They are drawn from the generated far columns, with the cover the far mesher gives them and the game's block and fluid tags bound.

- `*-levels.png`: the same 2 km of a city at 4, 8, 16, 32 and 64 m voxels (far levels 2 to 6), before above, after below.
- `*-flight.png`: the view from a plane 260 m up over some 15 km of city, before above, after below. Each distance has the voxels the game draws there: 4 m up to 1.4 km, 8 m to 2.8 km, 16 m to 5.6 km, 32 m to 11.2 km, 64 m beyond.

"Before" is the branch earth-100x/city-green (#519) at 7a72612b, "after" is earth-100x/far-cities.

**The building heights are a stand-in.** DLR's server for the measured heights (WSF 3D) did not complete a TLS handshake on the day. Both sides use heights worked out from the mapped buildings of each city, in cells as large as DLR's.

## Mean color and speckle

Of each 2 km square, at far levels 2 to 6. Speckle, after the color, is the share of neighboring voxels whose colors clearly differ, in percent. A step is the distance in RGB between the mean colors of two levels.

| City | | L2 | L3 | L4 | L5 | L6 | step 2-3 | 3-4 | 4-5 | 5-6 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Jakarta | before | #7f746d 35 | #8a7e78 39 | #c3a18a 16 | #c4a28b 24 | #c5a48f 29 | 19 | 69 | 2 | 5 |
|  | after | #7f746d 35 | #80756e 41 | #8b8576 71 | #878070 80 | #837e6e 81 | 2 | 21 | 9 | 5 |
| Kinshasa | before | #6a725c 12 | #707761 11 | #9d967f 21 | #9e9881 27 | #9c9782 32 | 9 | 63 | 2 | 2 |
|  | after | #6a725c 12 | #6f7660 12 | #7a8068 56 | #767c63 61 | #70795e 58 | 7 | 17 | 8 | 8 |
| Edam | before | #5f6a48 14 | #606e4c 17 | #646441 15 | #646440 20 | #646441 24 | 6 | 16 | 0 | 1 |
|  | after | #5f6a48 14 | #5f6a48 17 | #5c6844 35 | #5b6944 37 | #586842 39 | 1 | 6 | 1 | 4 |
| Naperville | before | #526342 17 | #546843 37 | #415e31 26 | #405e30 31 | #3e5e2d 35 | 5 | 29 | 1 | 4 |
|  | after | #526342 17 | #516441 37 | #4e673c 55 | #4c6639 55 | #4a6436 55 | 3 | 7 | 3 | 4 |
| Paris | before | #737370 23 | #777673 32 | #4b4948 10 | #494949 11 | #4a4a4a 14 | 5 | 75 | 2 | 2 |
|  | after | #737370 23 | #767573 32 | #74746d 66 | #72726b 70 | #74736e 66 | 5 | 6 | 4 | 4 |
| Manhattan | before | #6b6e6c 21 | #707270 26 | #8a8d88 23 | #8b8d89 31 | #939691 32 | 7 | 45 | 1 | 14 |
|  | after | #6b6e6c 21 | #6f7170 26 | #6a6d68 62 | #676a65 71 | #686b67 71 | 7 | 10 | 6 | 3 |
| Phoenix | before | #847c68 20 | #8f8673 28 | #62615e 12 | #605f5d 15 | #60605e 20 | 19 | 62 | 3 | 1 |
|  | after | #847c68 20 | #89806c 28 | #89826c 75 | #86806a 76 | #827c6a 80 | 7 | 3 | 4 | 6 |
| Tokyo | before | #70706d 29 | #7d7d79 35 | #656765 13 | #626462 17 | #5c5e5c 22 | 22 | 38 | 5 | 10 |
|  | after | #70706d 29 | #747571 36 | #777973 65 | #73756e 68 | #72736c 66 | 8 | 5 | 8 | 2 |
| Cairo | before | #7c7873 16 | #8c8781  9 | #c5af8f 12 | #c6b190 14 | #c8b592 15 | 26 | 71 | 3 | 5 |
|  | after | #7c7873 16 | #8a857f 10 | #a79e8a 69 | #9c937e 76 | #988f7b 73 | 24 | 39 | 20 | 7 |
| Rome | before | #7e756e 24 | #817770 32 | #976b59 21 | #996b59 28 | #9b6d5c 31 | 4 | 34 | 2 | 4 |
|  | after | #7e756e 24 | #80776f 32 | #827a6e 66 | #81786c 69 | #7e796f 73 | 3 | 5 | 3 | 4 |
| Mean | before | | | | | | 12 | 50 | 2 | 5 |
| Mean | after | | | | | | 7 | 12 | 6 | 5 |

Level 3 differs a little as well, as the streets of a town now stay at 8 m voxels.

Where the map has few houses (most of Cairo, much of Jakarta and Kinshasa) the near levels show bare ground between streets, and the far ones a town. #527 puts houses there. With its houses in levels 2 and 3 (and without the streets this change keeps at level 3) the step into level 4 is smaller than the one before it on average, though not in Edam, Naperville, Paris and Manhattan, where both are small:

| City | L2 | L3 | L4 | step 2-3 | 3-4 |
| --- | --- | --- | --- | --- | --- |
| Jakarta | #7f746d 35 | #8a7e78 39 | #8b8576 71 | 19 | 7 |
| Kinshasa | #6f765e 22 | #777e66 25 | #7a8068 56 | 14 | 4 |
| Edam | #5f6a48 14 | #606e4c 17 | #5c6844 35 | 6 | 11 |
| Naperville | #526443 17 | #546844 37 | #4e673c 55 | 5 | 10 |
| Paris | #737370 23 | #777673 32 | #74746d 66 | 5 | 6 |
| Manhattan | #6b6e6c 21 | #6f7270 26 | #6a6d68 62 | 7 | 10 |
| Phoenix | #847c68 20 | #8f8673 28 | #89826c 75 | 19 | 11 |
| Tokyo | #70706d 29 | #7d7d79 35 | #777973 65 | 22 | 9 |
| Cairo | #8f887b 28 | #9d988d 32 | #a79e8a 69 | 28 | 12 |
| Rome | #7e756e 24 | #817770 32 | #827a6e 66 | 4 | 4 |
| Mean | | | | 13 | 9 |

Coarser voxels are bound to speckle more, as fewer of them lie in one roof. Level 2 thinned to every fourth, eighth and sixteenth voxel has a speckle of 30 to 70, 35 to 76 and 38 to 80 in these cities, and levels 4 to 6 now have 35 to 75, 37 to 80 and 39 to 81.

What is still made up: where the streets at 16 and 32 m voxels run, and which voxel is a roof. No map tiles are loaded that far out.

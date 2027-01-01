# Cities seen from far away

Offline drawings of `streets-v4`, before and after the change, not screenshots: each block has the mean color of its texture, and there is no light or shader, and only a little haze in the flight views. They are drawn from the generated far columns, with the cover the far mesher gives them and the game's block and fluid tags bound.

- `*-levels.png`: the same 2 km of a city at 4, 8, 16, 32 and 64 m voxels (far levels 2 to 6), before above, after below.
- `*-flight.png`: the view from a plane 260 m up (El Paso: 400 m, looking south into Mexico) over some 15 km of city, before above, after below. Each distance has the voxels the game draws there: 4 m up to 1.4 km, 8 m to 2.8 km, 16 m to 5.6 km, 32 m to 11.2 km, 64 m beyond.
- `elpaso-border.png`: 5 km round the border of El Paso and Ciudad Juárez at 16, 32 and 64 m voxels, before above, after below. The border is where the country data has it, which is not quite the river.
- `manhattan-towers.png`: 8 km of New York at 32, 64, 128 and 256 m voxels, before (above) and after (below) a lone tower stood in any voxel. More voxels are towers, in about the same color.

For the levels of the ten cities and the table, "after" is earth-100x/far-cities with the houses of #527 merged in, and "before" has the old far levels and, near by, the houses of an earlier state of #527. The flight views and the border are from the first review round, without #527 and before lone towers stood from 64 m voxels on. There "before" is earth-100x/city-green (#519) at 69aa983a.

**The building heights are a stand-in.** DLR's server for the measured heights (WSF 3D) refused connections on the day. Both sides use heights worked out from the mapped buildings of each city, in cells as large as DLR's.

## Mean color and speckle

Of each 2 km square, at far levels 2 to 6. Speckle, after the color, is the share of neighboring voxels whose colors clearly differ, in percent. A step is the distance in RGB between the mean colors of two levels.

| City | | L2 | L3 | L4 | L5 | L6 | step 2-3 | 3-4 | 4-5 | 5-6 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Jakarta | before | #7f746d 35 | #8a7e78 39 | #c3a18a 16 | #c4a28b 24 | #c5a48f 29 | 19 | 69 | 2 | 5 |
|  | after | #7f746d 35 | #81766f 48 | #8c8375 51 | #898172 59 | #867e6f 55 | 3 | 18 | 5 | 6 |
| Kinshasa | before | #6f765e 22 | #777e66 25 | #9d967f 21 | #9e9881 27 | #9c9782 32 | 14 | 52 | 2 | 2 |
|  | after | #6e765e 22 | #717860 31 | #7e816b 43 | #7b7f68 48 | #777a61 47 | 4 | 20 | 5 | 10 |
| Edam | before | #5f6a48 14 | #606e4c 17 | #646441 15 | #646440 20 | #646441 24 | 6 | 16 | 0 | 1 |
|  | after | #5f6a48 14 | #5f6b48 19 | #5e6844 28 | #5f6945 31 | #5b6844 30 | 1 | 5 | 2 | 4 |
| Naperville | before | #526443 17 | #546844 37 | #415e31 26 | #405e30 31 | #3e5e2d 35 | 5 | 29 | 1 | 4 |
|  | after | #526442 17 | #516441 38 | #476532 34 | #466431 37 | #44632e 36 | 3 | 17 | 2 | 4 |
| Paris | before | #737370 23 | #777673 32 | #4b4948 10 | #494949 11 | #4a4a4a 14 | 5 | 75 | 2 | 2 |
|  | after | #747371 24 | #787774 34 | #74746d 47 | #73726c 48 | #75746f 45 | 6 | 9 | 2 | 4 |
| Manhattan | before | #6b6e6c 21 | #6f7270 26 | #8a8d88 23 | #8b8d89 31 | #939691 32 | 7 | 45 | 1 | 14 |
|  | after | #6b6e6c 22 | #707270 28 | #6a6c67 47 | #696b66 53 | #6a6d68 49 | 8 | 12 | 2 | 3 |
| Phoenix | before | #847c68 20 | #8f8673 28 | #62615e 12 | #605f5d 15 | #60605e 20 | 19 | 62 | 3 | 1 |
|  | after | #847c68 21 | #887f6b 30 | #8e866f 53 | #89826c 55 | #87806d 55 | 6 | 10 | 7 | 3 |
| Tokyo | before | #70706d 29 | #7d7d79 35 | #656765 13 | #626462 17 | #5c5e5c 22 | 22 | 38 | 5 | 10 |
|  | after | #70706d 29 | #737370 40 | #767771 46 | #74756f 49 | #73746e 45 | 6 | 5 | 3 | 1 |
| Cairo | before | #8f887b 28 | #9d988d 32 | #c5af8f 12 | #c6b190 14 | #c8b592 15 | 28 | 46 | 3 | 5 |
|  | after | #90897b 28 | #958e81 43 | #a69d88 51 | #9c947d 55 | #988f7b 54 | 9 | 24 | 18 | 6 |
| Rome | before | #7e756e 24 | #817770 32 | #976b59 21 | #996b59 28 | #9b6d5c 31 | 4 | 34 | 2 | 4 |
|  | after | #7e766e 24 | #807770 35 | #837a6f 50 | #82796d 55 | #81786e 53 | 4 | 5 | 3 | 1 |
| Mean | before | | | | | | 13 | 47 | 2 | 5 |
| Mean | after | | | | | | 5 | 13 | 5 | 4 |

Where the map has few houses and #527 lays none, as in parts of Cairo and Kinshasa, the near levels show bare ground between streets and the far ones a town. Coarser voxels are bound to speckle more, as fewer of them lie in one roof.

What is still made up: where the streets at 16 and 32 m voxels run, and which voxel is a roof. No map tiles are loaded that far out.

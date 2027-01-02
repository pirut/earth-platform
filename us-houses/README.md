# Houses that look like their part of the United States

Offline drawings, before on the left and after on the right, of the same places. Not screenshots: each block has the mean color of its texture, and there is no light, fog or shader. They are drawn from the blocks the generator makes in `streets-v4`.

"Before" is the head of PR 527 (56599e7d), "after" is branch `earth-100x/us-houses` on top of it.

| Place | Point | Drawings |
| --- | --- | --- |
| Phoenix | 33.4864, -112.1934 | near, street, far |
| Los Angeles, Van Nuys | 34.1950, -118.4700 | near, street, far |
| Miami, western suburbs | 25.7450, -80.3350 | near, far |
| Houston, Bellaire | 29.7170, -95.4340 | near, street, far |
| Levittown, New York | 40.7170, -73.5060 | near, street, far |
| Seattle, Green Lake | 47.6850, -122.3800 | near, street, far |

- `*-near.png`: from the southeast, from the northwest, from above, and closer.
- `*-street.png`: from eye height in a street and across it. Miami has none: no street is close enough to the point.
- `*-far.png`: far levels 1 to 6 (2 to 64 m voxels).

Roofs of the buildings in the "near" drawings, by color, before and after:

| Place | Buildings | Dark or dark brown | Gray | Pale or sandy | Brown or red |
| --- | --- | --- | --- | --- | --- |
| Phoenix | 159 | 117 → 0 | 0 → 41 | 2 → 34 | 40 → 84 |
| Los Angeles | 176 | 137 → 34 | 0 → 37 | 13 → 50 | 20 → 49 |
| Miami | 103 | 83 → 7 | 0 → 35 | 7 → 31 | 13 → 30 |
| Houston | 144 | 125 → 31 | 2 → 62 | 9 → 14 | 8 → 37 |
| Levittown | 177 | 140 → 140 | 0 → 0 | 2 → 2 | 35 → 35 |
| Seattle | 329 | 280 → 240 | 0 → 31 | 23 → 12 | 26 → 46 |

## Building heights were missing

The host of the height map (download.geoservice.dlr.de) refused TLS connections while these were drawn. So levels 4 to 6 show the color of a town, but not its real raised ground, and there are no houses on streets where the map has none. That holds for before and after alike.

## What is still wrong

- No garage doors, and no driveways that lead to one.
- All roofs are steps of half a block, so a low roof looks coarse, and nearly flat on a wide house.
- Houses in one street are more mixed than in a real tract, where a builder repeated three or four plans.
- Phoenix: some houses have a wall color that fits, but are two stories high and narrow. About one in four is meant to be.
- Phoenix: a few of its houses are still of dark brown brick.
- Houston: a house there is brick more often than in a real street of that kind, or hardly ever, as half the houses of a 96-block square share a wall.
- Levittown: cape houses there have a story and a half. Ours have one or two.

## Merging with far-cities

`far-cities-merge.patch` is the merge of this branch with `earth-100x/far-cities` (PR 537, dd0ea135), resolved, as a diff against that commit. Seven files conflict. `CityHousesTest` and `CityGrainTest` passed on this merge. Since then a line of colors for Phoenix, the stamp in `CityTownTest` and the docs have changed in it.

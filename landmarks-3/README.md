# Landmarks, third pass: whiter sign, rounder head, softer faces

Drawings, not screenshots: made offline from the real models on the real elevation data, without the game's light, trees, buildings or smoothing. In each picture the top row (the left column for the sign) is before (233fd604) and the other is now. "Far" pictures show voxels of 2, 4 and 8 m, which are far levels 1, 2 and 3. Glass is drawn as the solid color it blends to.

| Picture | What to look at |
| --- | --- |
| [hollywood-sign](hollywood-sign.png) | Head-on, blocks and far levels 1 to 3. Snow block near by, white wool from afar. The W has open strokes. From level 2 on the letters reach down to the slope and the posts are gone. |
| [hollywood-sign-observatory](hollywood-sign-observatory.png) | From Griffith Observatory, 2.6 km away, one ray for each pixel. Left and middle: 1080 lines at level 2 and level 1. Right: 2160 lines at level 1. At 1080 lines the sign is only a few pixels high: white now, but still not a word one can read. |
| [christ-the-redeemer-near](christ-the-redeemer-near.png), [far](christ-the-redeemer-far.png) | Round, bowed head with hair and beard, flat hands, a plain parapet on the terraces. The wider clearing round the summit can't be seen here, since no trees are drawn. |
| [mount-rushmore-near](mount-rushmore-near.png), [far](mount-rushmore-far.png) | W, J, R, L are the four faces. Jefferson has both eyes and a whole mouth, Roosevelt has a mustache and glasses. From afar light faces instead of dark marks. |
| [moai-near](moai-near.png), [far](moai-far.png) | Eyes and lips one tone darker than the stone. The far levels are the same as before. |
| [stonehenge-near](stonehenge-near.png), [far](stonehenge-far.png) | The Heel Stone leans, is rough and narrows to the top. The far levels are the same as before. |
| [sydney-opera-house-near](sydney-opera-house-near.png), [far](sydney-opera-house-far.png) | Dark bronze glass in the mouths of the shells. |
| [great-sphinx-near](great-sphinx-near.png), [far](great-sphinx-far.png) | The stele is a plain brown slab, the temple walls are sandstone and lower. |

Not drawn: Liberty Island. Its statue has not changed; the seawall is gray and the lawn is mown, which only the game shows.

## Quads at the far levels

All landmarks but the pyramids together. Counted offline with plain greedy merging for each block, not with the game's own mesher, so only the difference counts.

| Far level | Voxel | Before | Now | Change |
| --- | --- | --- | --- | --- |
| 1 | 2 m | 19,926 | 19,887 | -39 |
| 2 | 4 m | 4,386 | 4,346 | -40 |
| 3 | 8 m | 1,281 | 1,279 | -2 |

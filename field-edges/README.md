# What stands between real fields: before and after

Before = the head of PR 511 (d7a00c4a). After = earth-100x/field-edges. Real FTW field outlines, land cover and heights; 256 by 256 blocks of near ground, made by the generator and drawn from the block data with vanilla texture averages. These are not game screenshots: no shader, simplified plant and fence shapes.

`*-above.png` is north up, two pixels a block. `*-eye.png` is cast from 1.62 blocks above the ground.

| Sheet | Window centre | What to look for |
| --- | --- | --- |
| normandy | 48.949, -0.787 | hedges already stood there; now one per shared edge, with openings, and part of the lower lane's hedge is gone |
| burren | 52.97, -9.35 | dry stone walls where thin hedges were |
| flevoland | 52.542, 5.583 | ditches by the left-hand fields; tree rows and plain margins elsewhere |
| kansas | 38.5, -98.5 | posts and rails round pasture. The window has no shelter belt |
| beauce | 48.2, 1.6 | open: nothing stands between fields |
| punjab | 30.791, 75.782 | low earth banks round fields |

`kansas-belt-forced-above.png` gives EVERY edge a shelter belt, only to show what one looks like. The real share is 14 edges in 100.

## After review round 1 (9bffd8d8)

Drawn from generated blocks, not game screenshots.

- `round1-normandy-above.png`: a40aa674 beside the fix.
- `round1-kansas-belt-above.png`: a shelter belt as it comes now, beside a40aa674.
- `round1-plains-pasture-above.png`: fenced pasture at two places in eastern Kansas.

The magenta blocks in the earlier drawings were a fault of the drawing script, which had no texture for bark blocks such as `oak_wood`. The game draws them normally.

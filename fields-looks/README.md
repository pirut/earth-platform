# Farm fields: step lines and field detail

Drawn from the generated ground (not screenshots): each block in the average colour of its vanilla texture. Caen (49.1, -0.25) and Flevoland (52.7, 5.6), Cities & Roads on, seed 1234. Left is the code before, right after.

- `*-steps.png`: seen at a slant from the south, so the sides of one-block steps show.
- `*-near.png`: the near cubes from straight above.
- `*-far1.png`: far level 1 from straight above.

| What was wrong | Now |
| --- | --- |
| Dark brown lines at every step (dirt sides of farmland, paths, grass) | gone; the step's block has matching sides |
| A field was one flat colour | wheel tracks, headland ring, straw swaths, furrows, mown stripes; patches on ploughed land |
| Worse | seen from above, a faint pale line now follows each step in wheat |
| Left | shade on step sides, far levels included; ripe wheat's far colour; hedges, walls and margins; moss squares and the pit |

## Second round (PR 511, no pale lines along steps, lines along the long side)

`caen-near`, `caen-steps`, `caen-eye`, `caen-far0` and `flevoland-near` are redrawn: left is PR 511 as it was at 45a806ff, right is after review round 2 (a cut field's direction comes from its number; in `flevoland-near` the right-hand field's rows turned for that reason, if it is a cut one). Wheat now stands as upright plants in the slant views (two flat planes a column, so an approximation of the game's crop model). The table above and the other drawings are from the first round, and their ploughed tone is the old one (coarse dirt; it is terracotta now).

- `caen-eye.png`: a few steps seen from nearly level.
- `caen-far0.png`: far level 0 from straight above.
- Dirt still shows between the tips of the wheat on a step's side; the pale line is gone.
- The light and dark relief lines left in `caen-near` are the drawing's own slope shading.

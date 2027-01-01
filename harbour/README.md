Drawings for the harbour edges change (PR 475, after council round 3): shore v2 with cities on (streets-v4), seen from above, before on the left and after on the right.

These are drawn from the terrain code's own answers. They are not pictures from the game.

- `<place>.png`: 1024 by 1024 blocks. Bright yellow is sandstone, pale yellow is sand, light blue is shallow water, dark blue is deep water. Pink water stands above the sea's level, orange water below it.
- `levels-<place>.png`: 2048 by 2048 blocks without buildings. Blue is water at the sea's level (62). Orange 61, yellow 63, lime 64, green 65, cyan 66, white and pink higher, red and purple lower.

All pictures are redrawn from integration as of #499, which has the new sea floor and no roads in worlds without cities. "Before" is that integration, "after" is this PR merged with it. The level pictures of nine places (ams, bat, del, dhe, gen, ham, mal, osl, rot) were redrawn after the last change: a lake is joined to a harbour only through a bridge that was taken away.

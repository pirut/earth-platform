Drawings for the harbour edges change (PR 475, after council round 3): shore v2 with cities on (streets-v4), seen from above, before on the left and after on the right.

These are drawn from the terrain code's own answers. They are not pictures from the game.

- `<place>.png`: 1024 by 1024 blocks. Bright yellow is sandstone, pale yellow is sand, light blue is shallow water, dark blue is deep water. Pink water stands above the sea's level, orange water below it.
- `levels-<place>.png`: 2048 by 2048 blocks without buildings. Blue is water at the sea's level (62). Orange 61, yellow 63, lime 64, green 65, cyan 66, white and pink higher, red and purple lower.

The `levels-` pictures are redrawn for round 3. "Before" is integration as of #494, and new worlds without buildings now have no roads or bridges, so docks go on where a bridge used to be. Changed most: Den Helder, Zeebrugge, Rotterdam and Oslo. The pictures with cities are the same as after round 2, because the terrain there is the same.

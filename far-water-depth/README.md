# Far water by its true depth

Before (integration at cda68ef9) and after, in pairs. Drawn from the real far meshes of a world pinned to `earth.seaFloor=v1`, looked at from straight above, with the water shader's own formula for colour and opacity but without glint, waves and haze. In the middle stand the game's own blocks, lit by `CubeLight`, 10 chunks each way (8 at Liberty Island).

- `1-nasa.jpg`, `2-clearwater.jpg`, `3-jandia.jpg`, `4-hana.jpg`, `5-nyc.jpg`: 6144 blocks wide, far levels 0 to 4 as rings round the middle
- `6-near-edge-liberty.jpg`: 768 blocks wide, the edge of the loaded blocks off Liberty Island

Before, every level had a blue of its own, with a straight edge where two levels meet, and a bright line ran round the loaded blocks. The soft grey disc round the middle is the shader's own change from near water to far water, as before.

The straight edges that stay are on land: each level has its own share of tree cover and ground there. This change does not touch them.

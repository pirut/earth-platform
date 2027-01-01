# Houses for streets that have none on the map

Offline drawings of what the generator makes with the city style `streets-v4`, before and after `CityInfill`. Not screenshots: each block has the mean colour of its texture.

- `*-near.png` 160 m from above and close by, `*-street.png` from the street, `*-far.png` far levels 1 to 6, `*-wide.png` 1 km in 4 m voxels and 2 km in 8 m voxels.
- Giza, Cairo, Delhi, Jakarta and Kinshasa: `before` and `after`.
- Lagos and Istanbul are well mapped. Near, street and far drawings are the same file before and after. Lagos is the same in the wide one too; in Istanbul 2 km take in a few blocks that the map has empty.
- `plan-*.png` is one map tile from above: red is what the map has, blue what the rule adds, darker where it is higher.

"Before" is the integration branch at ee8aa591.

After the first council round (1 January 2027). "Before" is 542d9cb9, "after" is the fixed branch with integration at 21fab58e. That also brought furnished rooms (#503, #507), so what is seen through windows and at cut walls differs for that reason.

- `plan-cairo-square.png`: the square by the Nile at 30.0504, 31.2277 from above. Yellow is what the map has as squares and footways, brown the mapped buildings, blue the houses laid by the rule, red those that stood on a square. 33 before, 0 after.
- `cairo-square-before-near.png`, `cairo-square-after-near.png`: the same place in blocks.
- `plan-wide-street.png`: a street in Giza with a mapped width of 16 m. The real map gives no width for it; it was set by hand for this drawing. Red houses stand in the carriageway: 143 along the whole street before, 0 after.
- `giza-avenue-*.png`: a wide avenue in Giza as the map has it, with no width. Its houses kept clear of it before too, and are the same.

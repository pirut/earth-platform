# Low roofs keep their color from afar

Offline drawings of the far view at levels 3 to 6 (8, 16, 32 and 64 m voxels), before and after the change in `FarMesher.evenCover`. Not screenshots: each block has the mean color of its texture, and there is no light, fog or shader. They are drawn from the generated blocks with the cover the far mesher gives them, with the game's block tags bound as in the game.

- Towns: `jakarta`, `kinshasa`, `naperville` (US suburb), `edam`, `zermatt` (on a slope).
- Places that should stay as they are: `farm` (Beauce), `snowfield` (Alps), `forest` (Finland, round a lake).
- Each has `*-before-levels.png` and `*-after-levels.png`. The change is in the 8 m picture. Coarser levels differ in a few cells.

"Before" and "after" are both the integration branch at ee92e8ec with the houses of PR 527 (style `streets-v4`), as Jakarta and Kinshasa have few mapped houses without them.

Mean color of a 1024 m square at each level, and in brackets its speckle: the share of neighboring cells whose colors clearly differ. One value means before and after are the same.

| Place | 1 m | 2 m | 4 m | 8 m | 16 m | 32 m | 64 m |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Jakarta | `#6c6a53` (20) | `#6d6b54` (25) | `#6a6650` (32) → `#696650` (35) | `#828179` (12) → `#857b70` (33) | `#b5967a` (22) → `#b59679` (22) | `#af9374` (33) | `#af997a` (38) |
| Kinshasa | `#717362` (23) | `#707261` (29) | `#6c6c5e` (35) → `#6b6c5c` (39) | `#868383` (10) → `#87807e` (23) | `#b7a696` (15 → 16) | `#b2a192` (24) | `#b2a89d` (29) |
| Naperville, US suburb | `#586a48` (18) | `#566848` (18) | `#546745` (21) | `#637058` (25) → `#637057` (27) | `#506245` (22 → 23) | `#506345` (29) | `#406030` (41) |
| Edam | `#6c6e52` (21) | `#6a6c50` (22) | `#6a6b4e` (26) → `#696b4e` (27) | `#6e735d` (24) → `#6f735d` (28) | `#746245` (19 → 20) | `#766247` (25) | `#616440` (21) |
| Zermatt, steep village | `#626852` (19) | `#616851` (21) | `#616750` → `#606750` (26) | `#676b5b` (29 → 32) | `#716f53` (30) → `#717053` (33) | `#626e4e` → `#636e4e` (31) | `#636b4c` (36) |
| Farm plain, Beauce | `#486f29` (4.4) | `#74713f` (2.5) | `#74713f` (2.2) | `#71703e` (3.7) | `#6a6d3c` (5.4 → 5.7) | `#6f6a39` → `#706a39` (8.1) | `#79713d` (10) |
| Snowfield, Alps | `#edf1f1` (1.9) | `#f3f3f3` (1.0) | `#f3f3f3` (1.5) | `#f5f5f4` (2.3) | `#fafafa` (1.8) | `#f0efef` (2.8) | `#fbfbfb` (1.9) |
| Forest and lake, Finland | `#3f5335` (24) | `#3e5233` (23) | `#415234` (36) | `#415235` (46) | `#335430` (20) | `#33532e` (22) | `#385823` (23) |

The Jakarta drawing "after" and the table were made again after the first council round (1 January 2027), with the sections next door known to the mesher as in the game. 81 pixels of the drawing and one value of the table (Zermatt, 4 m) moved. The other drawings are from before that round.

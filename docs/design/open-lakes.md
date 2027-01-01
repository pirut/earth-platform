# Lakes behind removed bridges: survey, and a no

**Question.** Worlds without cities remove bridge decks. The water under a deck is found, but the finder of lakes (`LakeLevels`) and the
sea's samples (`seaWater`, `followsToSea`) still see the deck as land. A dock behind a bridge can so get its own level, one to three
blocks off the sea. Can we ask twice, once with the bridges closed and once with them open, and choose pool by pool?

**Answer: no, not with the data we read today.** Nothing was built. At one of five places (Hamburg) the rule is a clear gain. At
Zeebrugge it turns a lock chamber into sea, and at Rotterdam, Den Helder and Oslo it changes nothing.

## The rule that was tried

A pool keeps its level with the bridges closed. It becomes sea only if, with the bridges open, the finder itself says "sea" and at least
half of its cells join the sea. Pools under 12 cells are left alone.

## How it was measured

`open-lakes/patch.py` and `patch2.py` change a copy of `EarthGenerator` so that `-Dprobe.open=true` opens the bridges for the finder and
for the sea's samples. `open-lakes/PoolProbe.java.txt` reads both answers every 8 blocks over 8192 x 8192 blocks at each place.
`pools.py` reads the files, `rule.py` tries the rule and lists crossings, `chg.py` lists pools. The base is cda68ef9, in a world without
cities. Levels are blocks over the sea. "Steps" are crossings whose two sides differ. "Ground" is the survey's own height of the water,
lower quarter / median, in metres.

| Place | Crossings | Steps today | Steps, rule | Steps, all open | Cells the rule changes | Cells all open changes |
|---|---|---|---|---|---|---|
| Zeebrugge | 4 | 2 | 1 | 0 | 906 | 1,055 |
| Rotterdam | 19 | 4 | 4 | 2 | 0 | 509 |
| Hamburg | 37 | 10 | 3 | 0 | 12,485 | 15,453 |
| Den Helder | 6 | 3 | 3 | 1 | 0 | 6,044 |
| Oslo | 0 | 0 | 0 | 0 | 0 | 0 |
| *Must stay:* IJmuiden | 7 | 1 | 1 | 0 | 0 | 318 |
| *Must stay:* Haringvliet | 0 | 0 | 0 | 0 | 0 | 0 |
| *Must stay:* polder, 52.90, 4.80 | 2 | 2 | 2 | 0 | 0 | 2,535 |
| *Must stay:* Ottawa | 28 | 8 | 8 | 1 | 0 | 7,592 |
| *Must stay:* Mälaren | 1 | 0 | 0 | 0 | 0 | 42 |

So the rule leaves every must-stay place alone. It fails on the places it should mend.

Oslo and the Haringvliet test nothing: no bridge deck over water was found in those squares. No road tile was missing at Oslo.

## The pools

| Place | Pool | Cells | Closed | Open | Ground | What it is (inferred from place and shape) |
|---|---|---|---|---|---|---|
| Zeebrugge | 51.3340, 3.2171 | 906 | +2 | 0 | 2.7 / 4.7 | **the Vandamme lock chamber; must not be sea** |
| Zeebrugge | 51.3277, 3.1983 | 149 | +3 | 0 | 2.9 / 3.0 | the Visart lock; the rule leaves it |
| Zeebrugge | 51.3151, 3.2198 | 57,232 | +2 | +2 | 1.9 / 2.0 | the inner dock; rightly stays |
| Hamburg | 53.5227, 9.9298 | 3,919 | -2 | 0 | -2.4 / -2.4 | harbor basin |
| Hamburg | 53.5173, 9.9739 | 3,237 | -2 | 0 | 0.4 / 1.0 | harbor basin |
| Hamburg | 53.5255, 10.0126 | 2,614 | -1 | 0 | -1.0 / -0.9 | harbor basin |
| Hamburg | 53.5310, 9.9761 | 1,294 | +2 | 0 | 2.3 / 2.9 | harbor basin |
| Den Helder | 52.9426, 4.7856 | 4,194 | -1 | -1, 0, +1 and +2 in parts | 0.5 / 1.0 | one inland canal |
| IJmuiden | 52.4725, 4.6246 | 318 | +6 | +4 | 5.6 / 5.7 | inland pond |
| Polder | 52.9074, 4.7915 | 2,157 | -1 | 0 (1,538 cells) | -0.5 / -0.2 | polder canal |
| Ottawa | 45.4356, -75.6745 | 1,784 | +53 | +51 | 52.3 / 52.9 | Rideau River |
| Ottawa | 45.4216, -75.7162 | 1,098 | +49 | +40 | 48.4 / 49.0 | Ottawa River over the Chaudière dam |

## Why it does not hold

1. **A lock looks like a basin.** Zeebrugge's lock chamber (+2, ground 2.7 / 4.7) and a tidal basin in Hamburg (+2, ground 2.3 / 2.9)
   have the same closed level, the same open answer and much the same heights. The gates are often bridges too. No limit on level, size or
   height that I can see parts them.
2. **Most steps are not at the sea.** All four at Rotterdam and all three at Den Helder cut an inland canal in two halves with levels of
   their own. Neither half is sea, so a rule about the sea can't help.
3. **Just opening the bridges is worse.** One canal at Den Helder breaks into four levels, the polder's canal rises to the sea, and the
   water over Ottawa's dam falls 9 blocks.
4. **It can cost downloads.** With bridges open everywhere, the finder followed the river at Ottawa for more than 24 minutes and read 668
   road tiles instead of 8 or 9, before I stopped it. The Oslo, Ottawa and Mälaren numbers above come from runs that open bridges only
   within 0.08 degrees of the place (17 to 22 s). The other places ran with no such limit.

## What could work later

- Locks, sluices and dams from the map. A pool with a lock gate on its edge would never be opened. That is a new map layer and a new
  download, so it is a decision of its own.
- For canals: if both sides of one deck are inland and within a block or two, give both the level of the larger side. This is a separate
  rule, and it was not tried.

## Limits

8-block cells miss narrow canals. One map scale, near level only. What each pool is was read from its place and shape, not from a map of
locks.

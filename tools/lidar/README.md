# Offline USGS 1 m pilot

Start with [the measured report](../../docs/research/USGS-1M-PILOT.md). These tools
are Earth data research, licensed LGPL-3.0-only. Nothing here is loaded by the mod.

- `acquire.py`: explicit anonymous, content-pinned, bounded USGS range acquisition.
- `ranges.py`: range validation, cumulative IO budget and isolated GDAL bridge.
- `snapshot.py`: Earth-only opt-in native UTM sampler; no network access.
- `compare.py`: actual pinned 10 m source comparison and labelled PNG hillshade.
- `test_pilot.py`: standalone checks; no Gradle or game process.
- `piercecounty-range-pins.json`: reviewed source ranges and metadata hash.
- `baseline-range-pins.json`: exact consumed ranges of Earth's historical 10 m input.

Missing covered data is an error; outside the acquired coverage is `None`.
No source, cache or unknown-version failure should silently choose weaker data.

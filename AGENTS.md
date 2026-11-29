# Earth Platform — Agent Instructions

## Cubic engine changes go to Chunks3 first

Chunks3 is the home of the cubic engine. Any change to the cubic engine that Earth Platform needs (cube storage, generation pipeline, far terrain/LOD renderer, lighting, networking, engine mixins, engine flags and settings) is made in Chunks3 (`pirut/mc-mods`, `mods/chunks3`) first, in a Chunks3 PR. Earth Platform then takes the same change in its own copy of the engine (until it depends on Chunks3), and its PR links the Chunks3 PR (`https://github.com/pirut/mc-mods/pull/<n>`).

Earth Platform must never have an engine feature that Chunks3 lacks. Earth-only work (Earth data and terrain look, jet stream, Earth travel, Earth's own compat) stays in Earth. If an engine change somehow lands in Earth first, port it to Chunks3 in the same session with `mods/chunks3/tools/port_from_earth.py`.

PRs that touch engine paths are checked by CI (`scripts/check_engine_upstream.py`): link the Chunks3 PR in the PR description, or include a line starting with `Chunks3: n/a` and a reason if the change is Earth-only.

## Where to read first

- `CONTRIBUTING.md` — PR rules, LGPL-3.0-only licensing, data-source rules, and stock-Photon requirement.
- `docs/BUILDING.md` — build and test setup (JDK 21, Gradle, checked external inputs).
- `docs/` — engine flags (`FLAGS.md`), flight rendering (`FLIGHT-RENDERING.md`), FAQ, and gameplay docs.

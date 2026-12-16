# Contributing to Earth Platform

Thanks for helping. Bug reports with a place (latitude and longitude) and a screenshot are the most useful thing you can send.

## Reporting a problem

Open an [issue](https://github.com/pirut/earth-platform/issues/new/choose) and fill in the form. Players can also file one from the game: install the optional [Bug Courier](https://github.com/pirut/mc-mods/releases?q=bug-courier) mod and use **Report a mod bug**, or run `/earth bug` without it. Before you do:

- Try a **fresh world**. A world keeps the data choices it was made with, so fixes to terrain only show in new worlds.
- Check the [FAQ](docs/FAQ.md) for memory, shader and first-visit questions.
- Include `logs/latest.log` or the crash report.

Security problems go to the private form on the [Security tab](https://github.com/pirut/earth-platform/security/advisories/new), not a public issue. See [SECURITY.md](SECURITY.md).

## Changing the code

- Build and test as described in [docs/BUILDING.md](docs/BUILDING.md): JDK 21, Gradle 9.2.1, and three checked files (Iris, Sodium, stock Photon) that the build uses but never bundles.
- Keep pull requests to one change, and say what a player sees before and after. Attach a labelled comparison image. Match the camera, seed and shader settings for screenshots. Label offline renders, measured plots and diagrams clearly.
- Terrain fixes should be rules that work everywhere (from elevation, land cover, climate, slope and so on), not lists of hand-placed spots.
- The mod must keep working with **stock, unmodified** Photon. Fixes go in the mod, not in a shader pack.
- CI builds and tests every pull request.

## Cubic engine changes

Chunks3 is the home of the cubic engine. Any change to the cubic engine that Earth Platform needs (cube storage, generation pipeline, far terrain/LOD renderer, lighting, networking, engine mixins, engine flags and settings) is made in [Chunks3](https://github.com/pirut/mc-mods/tree/main/mods/chunks3) (`pirut/mc-mods`, `mods/chunks3`) first, in a Chunks3 PR. Earth Platform then takes the same change in its own copy of the engine (until it depends on Chunks3), and its PR links the Chunks3 PR.

Earth Platform must never have an engine feature that Chunks3 lacks. Earth-only work (Earth data and terrain look, jet stream, Earth travel, Earth's own compat) stays in Earth. If an engine change somehow lands in Earth first, port it to Chunks3 in the same session with `mods/chunks3/tools/port_from_earth.py`.

CI checks pull requests touching engine paths (`scripts/check_engine_upstream.py`): include a link to the Chunks3 PR (`https://github.com/pirut/mc-mods/pull/<n>`) in the PR description, or add a line starting with `Chunks3: n/a` followed by a reason if the change is Earth-only.

## License and originality

Earth Platform is licensed **LGPL-3.0-only** (see [LICENSE](LICENSE) and [COPYING](COPYING)). By opening a pull request you agree that your contribution is licensed the same way.

- Only submit code you wrote yourself. Don't copy code from other mods, even with changes, unless its license is compatible and you name the source in the pull request. In particular, nothing may come from Voxy, whose code is all rights reserved.
- New data sources need a license that allows redistribution in an open-source mod, and a credit in [CREDITS.md](CREDITS.md), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and the mods list (`credits` in `minecraft/src/main/templates/META-INF/neoforge.mods.toml`). Keep HydroSHEDS out of the project.
- Cities & Roads streams OpenStreetMap through OpenFreeMap. New city worlds also use Overture Maps Buildings for matching details. Keep both datasets outside the mod, preserve attribution and ODbL terms in both loaders and saves, and regenerate credits with `python3 scripts/update_credits.py --offline`. Keep wilderness the default and preserve existing world settings and saved tiles.

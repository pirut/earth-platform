"""Compare two independent fresh-server replays of the same saved carrier panel."""
import argparse
from contextlib import redirect_stdout
import json
import re
from pathlib import Path

import compare
from verify_repeats import verify_inputs


def compare_replays(loader, pin, captures, out, generated_ids_from=None):
    captures = [root.resolve() for root in captures]
    fixtures = [root / pin for root in captures]
    sources = [Path(json.loads((f / "receipt.json").read_text())["source"]).resolve() for f in fixtures]
    if len(set(captures + [s.parent for s in sources])) != 4:
        raise ValueError("two distinct original captures and two distinct replay captures are required")
    verify_inputs([s.parent for s in sources] + captures, loader, pin)
    panels = []
    times = []
    outcomes = []
    for root, fixture, source in zip(captures, fixtures, sources):
        invocation = json.loads((root.parent / "invocation.json").read_text())
        if invocation.get("liveCarrierPin") != pin or not (root / "COMPLETE").is_file():
            raise ValueError(f"incomplete live replay for {pin} in {root}")
        panel = json.loads((fixture / "coordinates.json").read_text())
        if panel != json.loads((source / "coordinates.json").read_text()):
            raise ValueError("source and replay have different coordinate panels")
        panels.append(panel)
        observation = json.loads((fixture / "carrier-observation.json").read_text())
        times.append(observation["gameTime"])
        if not observation["runsNormally"]:
            raise ValueError(f"simulation was frozen at the witness: {fixture}")
        witness = json.loads((fixture / "live-carriers.json").read_text())
        x, y, z = witness["witnessXYZ"]
        if (witness["ticks"], witness["loadedObligations"], x, z) != (20, 3, 9, 8) or not 12288 <= y <= 12294:
            raise ValueError(f"unexpected live replay witness: {fixture}")
        fluid = witness["fluid"]
        if isinstance(fluid, dict):
            falling = fluid == dict(id="minecraft:flowing_water", amount=8, source=False, falling=True)
            dry = fluid == dict(id="minecraft:empty", amount=0, source=False, falling=False)
            valid = falling or (pin != "highlands-v1" and dry)
        else:
            # Earlier 1A builds used FluidState.toString() in this debug receipt.
            valid = bool(re.fullmatch(r"(?:minecraft:flowing_water|net\.minecraft\.world\.level\.material\."
                                      r"WaterFluid\$Flowing@[0-9a-f]+)\[falling=true,level=8\]", fluid))
        if not valid or fluid != observation["downstream"] or observation["fallingTickStillScheduled"]:
            raise ValueError(f"unexpected water front or undelivered tick: {fixture}")
        outcomes.append((x, y, z, fluid.get("id") if isinstance(fluid, dict) else "minecraft:flowing_water"))
    if outcomes[0] != outcomes[1]:
        raise ValueError(f"mismatched post-dispatch water fronts: {outcomes}")
    if times[0] != times[1]:
        raise ValueError("replay clocks differ")
    if panels[0] != panels[1]:
        raise ValueError("the two coordinate panels differ")
    out.mkdir(mode=0o700, parents=True, exist_ok=False)
    databases = []
    for fixture, label in zip(fixtures, ("old", "new")):
        phase = fixture / "post-restart"
        database = out / (label + ".sqlite")
        compare.dump(argparse.Namespace(manifest=fixture / "coordinates.json", regions=phase / "cubes",
                     heights=phase / "heightmaps.jsonl", dimension=phase / "dimension", output=database,
                     phase="after-restart", allow_missing_cubes=False))
        databases.append(database)
    with (out / "diff.jsonl").open("x") as stream, redirect_stdout(stream):
        return compare.diff(argparse.Namespace(old=databases[0], new=databases[1], generated_ids_from=generated_ids_from))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("loader", choices=("fabric", "neoforge"))
    parser.add_argument("pin")
    parser.add_argument("a", type=Path)
    parser.add_argument("b", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--generated-ids-from", nargs=2, type=Path, metavar=("OLD_PRE", "NEW_PRE"))
    args = parser.parse_args()
    raise SystemExit(compare_replays(args.loader, args.pin, (args.a, args.b), args.output, args.generated_ids_from))

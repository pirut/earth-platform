"""Generate a single pin twice and replay each stopped carrier in a fresh server."""
import argparse
from contextlib import redirect_stdout
import json
from pathlib import Path
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import compare
from verify_live import compare_replays
from verify_repeats import verify_inputs


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("checkout", type=Path)
    p.add_argument("loader", choices=("fabric", "neoforge"))
    p.add_argument("gradle", type=Path)
    p.add_argument("cache", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("pin", choices=("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1"))
    p.add_argument("--seed-constructors", action="store_true", help="fix unseeded entity and Regions Unexplored pine/larch constructor inputs")
    p.add_argument("--current-data", action="store_true")
    p.add_argument("--normal-overworld", action="store_true",
                   help="compare the Earth dimension alongside a vanilla noise overworld")
    p.add_argument("--generation-pack", choices=("stock", "bop", "regions", "regions-mythic"), default="stock")
    p.add_argument("--generation-mods", type=Path)
    p.add_argument("--cache-manifest", type=Path)
    p.add_argument("--coordinate-manifest", type=Path,
                   help="require the complete generation order of this previously frozen panel")
    p.add_argument("--water-witnesses-only", action="store_true")
    p.add_argument("--match-generated-uuids", action="store_true",
                   help="use only the identities from matched pre-dispatch entity slots on all three phases")
    args = p.parse_args()
    args.output.mkdir(mode=0o700, parents=True, exist_ok=False)
    options = ["--only-pin", args.pin, "--generation-pack", args.generation_pack]
    for name in ("current_data", "normal_overworld", "seed_constructors", "water_witnesses_only", "generation_mods", "cache_manifest"):
        value = getattr(args, name)
        if value:
            options.append("--" + name.replace("_", "-"))
            if isinstance(value, Path):
                options.append(str(value.resolve()))

    expected = args.coordinate_manifest
    corpus = HERE.parent / "corpus"
    if expected is None:
        if not args.current_data or args.pin == "highlands-v1":
            expected = corpus / (args.pin + ".json")
        elif args.generation_pack == "regions":
            projection = "mercator" if args.pin == "web-mercator-v1" else "bte"
            profile = "water" if args.water_witnesses_only else "regions"
            known = corpus / "current" / f"{profile}-{projection}-coordinates.json"
            if known.is_file():
                expected = known
    expected_panel = json.loads(expected.read_text()) if expected else None
    originals, replays = [], []
    base = [sys.executable, HERE / "run.py", args.checkout, args.loader, args.gradle, args.cache]
    for member in ("a", "b"):
        run = args.output / member
        subprocess.run([*base, run, *options], check=True)
        source = run / "capture"
        panel = json.loads((source / args.pin / "coordinates.json").read_text())
        if expected_panel is not None and panel != expected_panel:
            raise ValueError(f"generation order or coordinates differ from frozen {expected}")
        originals.append(source)

    verify_inputs(originals, args.loader, args.pin)
    panels = [json.loads((source / args.pin / "coordinates.json").read_text()) for source in originals]
    if panels[0] != panels[1]:
        raise ValueError("the two generation runs used different coordinate manifests or generation order")
    differences = {}
    uuid_sources = None
    for phase, barrier in (("pre-dispatch", "before-dispatch"), ("post-simulation", "after-simulation")):
        databases = []
        for member, source in zip(("a", "b"), originals):
            fixture = source / args.pin
            stored = fixture / phase
            database = args.output / f"{phase}-{member}.sqlite"
            compare.dump(argparse.Namespace(manifest=fixture / "coordinates.json", regions=stored / "cubes",
                         dimension=stored / "dimension", heights=stored / "heightmaps.jsonl",
                         output=database, phase=barrier, allow_missing_cubes=False))
            databases.append(database)
        audit = None
        if args.match_generated_uuids and phase == "pre-dispatch":
            uuid_sources = tuple(databases)
            audit = args.output / "generated-uuids.json"
        report = args.output / (phase + "-diff.jsonl")
        with report.open("x") as stream, redirect_stdout(stream):
            differences[phase] = compare.diff(argparse.Namespace(old=databases[0], new=databases[1],
                                               generated_ids_from=uuid_sources, write_generated_id_map=audit))
    for member, source in zip(("a", "b"), originals):
        restart = args.output / (member + "-restart")
        subprocess.run([*base, restart, *options, "--restart-from", source, "--live-carrier-pin", args.pin], check=True)
        replays.append(restart / "capture")
    differences["post-restart"] = compare_replays(args.loader, args.pin, replays, args.output / "post-restart", uuid_sources)
    (args.output / "result.json").write_text(json.dumps(dict(loader=args.loader, pin=args.pin,
          phaseExitCodes=differences), indent=2) + "\n")
    return int(any(differences.values()))


if __name__ == "__main__":
    raise SystemExit(main())

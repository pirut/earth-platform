"""Verify two independent generation runs and their fresh-JVM reloads per loader."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path

from nbt import chunks, parse
from receipt import validated, fixture_identity, random_inputs as read_random_inputs


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()


def fingerprint(path):
    sha = hashlib.sha256()
    if path.suffix == ".nbt":
        sha.update(canonical(parse(gzip.decompress(path.read_bytes()))))
    elif path.suffix == ".mca":
        for position, chunk in chunks(path):
            sha.update(canonical([position, chunk]) + b"\n")
    elif path.suffix == ".jsonl":
        with path.open() as stream:
            for line in stream:
                sha.update(canonical(json.loads(line)) + b"\n")
    else:
        with path.open("rb") as stream:
            while block := stream.read(1024 * 1024):
                sha.update(block)
    return sha.hexdigest()


def capture(root, pin, phase):
    if not (root / "COMPLETE").is_file():
        raise ValueError(f"missing completion receipt: {root}")
    fixture = root / pin
    manifest = json.loads((fixture / "coordinates.json").read_text())
    if not manifest["cubes"] or manifest["pin"] != pin:
        raise ValueError(f"wrong coordinate panel: {fixture}")
    directory = fixture / phase
    if not any((directory / "cubes").glob("r.*.nbt")) or not (directory / "heightmaps.jsonl").stat().st_size:
        raise ValueError(f"incomplete capture: {directory}")
    files = {p.relative_to(directory).as_posix(): fingerprint(p)
             for p in sorted(directory.rglob("*")) if p.is_file()}
    return manifest, files


def verify_inputs(roots, loader, pin):
    if len(roots) not in (2, 4):
        raise ValueError("expected two independent runs with optional fresh restarts")
    identities, run_ids, random_inputs = [], [], []
    for i, root in enumerate(roots):
        receipt = validated(root)
        run_ids.append(receipt["run"])
        invocation = root.parent / "invocation.json"
        runtime = json.loads(invocation.read_text())
        if runtime["loader"] != loader or runtime["sourceRun"] != (None if i < 2 else run_ids[i-2]):
            raise ValueError(f"unexpected loader or source run in {invocation}")
        fixture = root / pin
        cache = json.loads((root.parent / "cache-sha256.json").read_text())
        identities.append(fixture_identity(fixture, runtime, cache))
        random_inputs.append(read_random_inputs(fixture, runtime))
    if len(set(run_ids)) != len(roots):
        raise ValueError("expected independent completed runs")
    if any(a != b for a, b in zip(random_inputs[::2], random_inputs[1::2])):
        raise ValueError(f"{pin}: independent runs consumed different constructor seed inputs")
    if any(identity != identities[0] for identity in identities[1:]):
        raise ValueError(f"{pin}: fixture, cache, engine, probe, external inputs or server settings differ")
    for original in roots[:2]:
        run = json.loads((original / pin / "receipt.json").read_text())
        if run["ticks"] != 20 or run["network"] or run["pin"] != pin:
            raise ValueError(f"expected matched offline simulation in {original}")
    for original, restart in zip(roots[:2], roots[2:]):
        reopened = json.loads((restart / pin / "receipt.json").read_text())
        if Path(reopened["source"]).resolve() != (original / pin).resolve():
            raise ValueError(f"restart receipt belongs to a different run: {restart}")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("loader", choices=("neoforge", "fabric"))
    for name in ("a", "b", "restart_a", "restart_b"):
        p.add_argument(name, type=Path)
    p.add_argument("--pin", choices=("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1"),
                   help="verify one independently booted pin")
    args = p.parse_args()
    roots = (args.a, args.b, args.restart_a, args.restart_b)
    if len({r.resolve() for r in roots}) != 4:
        p.error("supply four distinct completed captures")
    different = False
    for pin in ([args.pin] if args.pin else ("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1")):
        verify_inputs(roots, args.loader, pin)
        for phase in ("pre-dispatch", "post-simulation", "post-restart"):
            pair = roots[2:] if phase == "post-restart" else roots[:2]
            (old_panel, old), (new_panel, new) = [capture(r, pin, phase) for r in pair]
            if old_panel != new_panel:
                raise ValueError(f"coordinate manifests differ for {pin} {phase}")
            changed = [{"file": k, "old": old.get(k), "new": new.get(k)}
                       for k in sorted(old.keys() | new.keys()) if old.get(k) != new.get(k)]
            print(json.dumps(dict(loader=args.loader, pin=pin, phase=phase,
                                  files=len(old.keys() | new.keys()), differences=changed)), flush=True)
            different |= bool(changed)
    return int(different)


if __name__ == "__main__":
    raise SystemExit(main())

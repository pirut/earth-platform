"""Verify two independent generation runs and their fresh-JVM reloads per loader."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path

from nbt import chunks, parse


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
    settings = []
    current_inputs = []
    random_inputs = []
    for root in roots:
        invocation = root / "invocation.json"
        if not invocation.exists() and root.name == "capture":
            invocation = root.parent / "invocation.json"
        runtime = json.loads(invocation.read_text())
        if runtime["loader"] != loader:
            raise ValueError(f"unexpected loader in {invocation}")
        if runtime.get("currentData"):
            cache = invocation.parent / "cache-sha256.json"
            checksum = hashlib.sha256(canonical(json.loads(cache.read_text()))).hexdigest()
            current_inputs.append((runtime["head"], runtime["settings"], runtime["generationPack"],
                                   runtime["generationMods"], runtime.get("waterPanel", False), checksum))
        fixture = root / pin
        entropy = fixture / "rng-inputs.json"
        recorded = json.loads(entropy.read_text()) if entropy.exists() else {}
        if runtime.get("seedConstructors", False) != bool(recorded):
            raise ValueError(f"randomness profile differs from invocation in {fixture}")
        if recorded and (recorded.get("profile") != "constructor-seeds-v1"
                         or any(type(recorded.get(k)) is not int or recorded[k] < 0
                                for k in ("entityConstructors", "treeConstructors"))):
            raise ValueError(f"invalid constructor seed receipt in {fixture}")
        random_inputs.append(recorded)
        pinned = (fixture / "generator.properties").read_text().splitlines()
        # java.util.Properties may prepend a generated timestamp in a comment.
        properties = sorted(line for line in pinned if line and not line.startswith(("#", "!")))
        inputs = json.loads((fixture / "inputs.json").read_text())
        settings.append((inputs, properties))
    if any(a != b for a, b in zip(random_inputs[::2], random_inputs[1::2])):
        raise ValueError(f"{pin}: independent runs consumed different constructor seed inputs")
    if current_inputs and (len(current_inputs) != len(roots)
                           or any(inputs != current_inputs[0] for inputs in current_inputs[1:])):
        raise ValueError(f"{pin}: different current-data cache, engine, mod or panel inputs")
    if any(s != settings[0] for s in settings[1:]):
        raise ValueError(f"{pin}: registry, JVM or generator inputs differ")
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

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


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("loader", choices=("neoforge", "fabric"))
    for name in ("a", "b", "restart_a", "restart_b"):
        p.add_argument(name, type=Path)
    args = p.parse_args()
    roots = (args.a, args.b, args.restart_a, args.restart_b)
    if len({r.resolve() for r in roots}) != 4:
        p.error("supply four distinct completed captures")
    different = False
    for pin in ("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1"):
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

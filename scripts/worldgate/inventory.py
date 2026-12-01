"""Inventory or verify an offline save copy. Outputs may contain private player data."""
import argparse
import gzip
import hashlib
import json
import os
from pathlib import Path
import shutil

from nbt import chunks, field, parse


def files(root):
    if not root.is_dir() or root.is_symlink():
        raise ValueError("expected an offline save directory")
    # pathlib globbing can suppress unreadable-directory errors. A complete
    # inventory must fail if any directory in the stopped save cannot be read.
    with os.scandir(root) as entries:
        children = sorted(entries, key=lambda entry: entry.name)
    for child in children:
        path = Path(child.path)
        if child.is_dir(follow_symlinks=False):
            yield from files(path)
        elif child.is_file(follow_symlinks=False):
            yield path
        else:
            raise ValueError(f"refusing link or special file {path}")


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as stream:
        while block := stream.read(1024 * 1024):
            sha.update(block)
    return sha.hexdigest()


def hashes(root):
    return {path.relative_to(root).as_posix(): digest(path) for path in files(root)}


def inventory(root):
    for path in files(root):
        name = path.relative_to(root).as_posix()
        yield {"file": name, "sha256": digest(path), "bytes": path.stat().st_size}
        if path.suffix == ".mca":
            for coord, nbt in chunks(path):
                yield {"file": name, "chunk": coord, "nbt": nbt}
        elif path.suffix in (".dat", ".dat_old", ".nbt"):
            data = path.read_bytes()
            if data.startswith(b"\x1f\x8b"):
                data = gzip.decompress(data)
            root_nbt = parse(data)
            if path.parent.name == "cubes" and path.name.startswith("r."):
                cubes = field(root_nbt, "cubes", 10)
                yield {"file": name, "header": {k: v for k, v in root_nbt.items() if k != "cubes"}}
                for key in sorted(cubes):
                    yield {"file": name, "packed_key": key, "cube": field(cubes, key, 10)}
            else:
                yield {"file": name, "nbt": root_nbt}
        elif path.suffix == ".json":
            yield {"file": name, "json": json.loads(path.read_bytes())}


def outside(destination, root):
    if root.resolve() in (destination.resolve(), *destination.resolve().parents):
        raise ValueError("write destination inside source")


def verified_copy(source, destination, expected):
    outside(destination, source)
    if hashes(source) != expected:
        raise ValueError("source differs from hash manifest")
    # Never merge into an existing directory.
    shutil.copytree(source, destination, symlinks=True)
    if hashes(destination) != expected:
        raise ValueError(f"copy failed verification: {destination}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    for action in ("inventory", "backup", "restore"):
        p = commands.add_parser(action)
        p.add_argument("source", type=Path)
        p.add_argument("destination", type=Path)
        if action != "inventory":
            p.add_argument("hash_manifest", type=Path)
    args = parser.parse_args()
    outside(args.destination, args.source)
    if args.action == "inventory":
        with args.destination.open("x") as stream:
            for entry in inventory(args.source):
                print(json.dumps(entry, sort_keys=True, separators=(",", ":")), file=stream)
            print('{"complete":true}', file=stream)
    elif args.action == "backup":
        outside(args.hash_manifest, args.source)
        outside(args.hash_manifest, args.destination)
        expected = hashes(args.source)
        with args.hash_manifest.open("x") as stream:
            verified_copy(args.source, args.destination, expected)
            json.dump(expected, stream, indent=2, sort_keys=True)
    else:
        verified_copy(args.source, args.destination, json.loads(args.hash_manifest.read_text()))


if __name__ == "__main__":
    main()

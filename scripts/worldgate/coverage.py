"""Report observed terrain witnesses across a loader's pre-dispatch snapshots."""
import argparse
import collections
import json
from pathlib import Path
import sqlite3


def structure_cubes(receipt):
    bounds = json.loads(receipt.read_text())["placedCubeBounds"]
    if not bounds:
        raise ValueError(f"no placed structure bounds in {receipt}")
    for box in bounds:
        if (len(box) != 6 or any(type(i) is not int for i in box)
                or any(lo > hi for lo, hi in zip(box[::2], box[1::2]))):
            raise ValueError(f"invalid placed cube bounds in {receipt}")
    return bounds


def observed(db, bounds=()):
    # Only naturally generated sections qualify. User edits and injected tick
    # sentinels cannot prove that a structure, ore provider or biome ran.
    db.execute("""create temp table generated as select cube from records
                  where category='untouched' and value='1'""")
    db.execute("create unique index generated_cube on generated(cube)")
    # Cave carving may leave ordinary air in the interior of an underground section.
    surfaces = {}
    for xyz, value in db.execute("select xyz, value from records where category='heightmaps' and slot='surface'"):
        x, _, z = json.loads(xyz)
        surfaces[x, z] = json.loads(value)
    sql = """select category, records.cube, xyz, value from records join generated using(cube)
             where category in ('blocks','biomes','fluid_ticks')"""
    names = collections.Counter()
    examples = {}
    for category, cube, xyz, value in db.execute(sql):
        if category == "fluid_ticks":
            kinds = ["natural_fluid_tick"]
            pos = json.loads(cube)
            if any(all(lo <= v <= hi for v, lo, hi in zip(pos, box[::2], box[1::2])) for box in bounds):
                kinds.append("structure_fluid_tick")
        elif category == "blocks":
            block = json.loads(value)[0]
            kinds = []
            if block == "minecraft:lava":
                kinds.append("lava")
            if block in ("minecraft:cave_air", "minecraft:air"):
                x, y, z = json.loads(xyz)
                if y <= surfaces[x, z] - 16:
                    kinds.append("subsurface_air")
            if block.endswith(("_log", "_wood")):
                kinds.append("tree_wood")
            if not block.startswith("minecraft:") and block.endswith("_ore"):
                kinds.append("modded_ore")
        else:
            biome = json.loads(value)
            kinds = []
            if biome == "earthplatform:glacial_lake":
                kinds.append("glacial_lake")
            if "forest" in biome or "woodland" in biome or "taiga" in biome:
                kinds.append("forest_biome")
            if "ocean" in biome:
                kinds.append("ocean")
            if biome.endswith(("beach", "shore")):
                kinds.append("shore")
            if not biome.startswith(("minecraft:", "earthplatform:")):
                kinds.append("modded_biome")
        for name in kinds:
            names[name] += 1
            examples.setdefault(name, dict(cube=json.loads(cube), xyz=json.loads(xyz), value=json.loads(value)))
    return names, examples


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", nargs="+", type=Path)
    parser.add_argument("--structure", nargs=2, type=Path, action="append", default=[],
                        metavar=("SNAPSHOT", "STRUCTURE_SEARCH_JSON"),
                        help="count structure fluid ticks only inside the placed bounds for this snapshot")
    args = parser.parse_args()
    structures = {db.resolve(): structure_cubes(receipt) for db, receipt in args.structure}
    if len(structures) != len(args.structure) or structures.keys() - {path.resolve() for path in args.snapshot}:
        parser.error("each structure receipt must name one of the input snapshots exactly once")
    seen = set()
    for path in args.snapshot:
        with sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True) as db:
            meta = json.loads(db.execute("select value from metadata").fetchone()[0])
            if meta["phase"] != "before-dispatch":
                raise ValueError(f"expected a pre-dispatch snapshot: {path}")
            counts, locations = observed(db, structures.get(path.resolve(), ()))
            print(json.dumps(dict(meta, counts=counts, examples=locations), sort_keys=True))
            seen.update(counts)
    required = {"structure_fluid_tick", "lava", "tree_wood", "modded_ore", "glacial_lake",
                "ocean", "shore", "modded_biome", "subsurface_air", "forest_biome"}
    missing = sorted(required - seen)
    print(json.dumps({"missing": missing}))
    return int(bool(missing))


if __name__ == "__main__":
    raise SystemExit(main())

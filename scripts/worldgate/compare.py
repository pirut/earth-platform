"""Dump a frozen coordinate panel to SQLite and report semantic differences."""
import argparse
import collections
import gzip
import json
import math
from pathlib import Path
import sqlite3
import struct
import sys
import uuid

from generated_ids import bijection, entities, opaque_references, translate
from nbt import chunks, field, items, parse


# The canonical encoder is shared by the millions of cells in a capture.
encode = json.JSONEncoder(sort_keys=True, separators=(",", ":"), allow_nan=False).encode


def vector_key(coords):
    return "[%d,%d,%d]" % tuple(coords)


def cells(tag, name, side):
    container = field(tag, name, 10)
    palette = items(container, "palette", 10 if name == "blocks" else 8)
    if not palette:
        raise ValueError(f"empty {name} palette")
    if name == "blocks":
        states = []
        for entry in palette:
            state = field(entry, "Name", 8)
            props = field(entry, "Properties", 10) if "Properties" in entry else {}
            states.append([state, {key: field(props, key, 8) for key in props}])
        palette = states
    size = side ** 3
    if len(palette) == 1 and "data" not in container:
        yield from [palette[0]] * size
        return
    bits = max(4 if side == 16 else 1, (len(palette) - 1).bit_length())
    per_word = 64 // bits
    words = field(container, "data", 12)
    if len(words) != (size + per_word - 1) // per_word:
        raise ValueError(f"wrong {name} packed length")
    for i in range(size):
        index = (words[i // per_word] >> (bits * (i % per_word))) & ((1 << bits) - 1)
        yield palette[index]


def absolute(cube, local):
    return tuple(c * 16 + n for c, n in zip(cube, local))


def coordinates(tag):
    return tuple(field(tag, axis, 3) for axis in "xyz")


def lane(tag, key, native):
    result = []
    for tick in items(tag, key, 10):
        pos = coordinates(tick)
        names = ("i", "t", "p") if native else ("id", "delay", "priority")
        result.append((pos, field(tick, names[0], 8), field(tick, names[1], 3),
                       field(tick, names[2], 3)))
    return result


def entity_pos(entity):
    coords = items(entity, "Pos", 6)
    if len(coords) != 3:
        raise ValueError("invalid entity Pos")
    return tuple(math.floor(struct.unpack(">d", bytes.fromhex(v))[0]) for v in coords)


def keyed_entries(compound, name):
    entries = items(compound, name, 10)
    ids = [field(entry, "id", 8) for entry in entries]
    if len(set(ids)) != len(ids):
        raise ValueError(f"duplicate entity {name} id")
    entries.sort(key=lambda entry: field(entry, "id", 8))
    return entries


def entity_nbt(entity):
    # AttributeMap and AttributeInstance load by registry/modifier ID, and
    # serialize map.values(). Their entry order can differ between JVMs.
    for _, node in entities(entity):
        if "attributes" in node:
            for attr in keyed_entries(node, "attributes"):
                if "modifiers" in attr:
                    keyed_entries(attr, "modifiers")
    return entity


def cube_rows(cube, tag):
    origin = absolute(cube, (0, 0, 0))
    if coordinates(tag) != cube:
        raise ValueError(f"stored XYZ does not match key {cube}")
    for name, side in (("blocks", 16), ("biomes", 4)):
        for i, value in enumerate(cells(tag, name, side)):
            scale = 16 // side
            local = ((i % side) * scale, (i // (side*side)) * scale, ((i // side) % side) * scale)
            yield name, absolute(cube, local), "", value
    for name in ("untouched", "unpopulated"):
        yield name, origin, "", field(tag, name, 1) if name in tag else 0
    for name in ("block_entities", "entities"):
        if name in tag:
            for i, entity in enumerate(items(tag, name, 10)):
                pos = coordinates(entity) if name == "block_entities" else entity_pos(entity)
                yield name, pos, "" if name == "block_entities" else str(i), entity_nbt(entity) if name == "entities" else entity
    extras = field(tag, "extras", 10) if "extras" in tag else {}
    lanes = ("block_ticks", "fluid_ticks")
    for name in lanes:
        old = lane(tag, name, False) if name in tag else []
        new = lane(extras, name, True) if name in extras else []
        if old and new and old != new:
            raise ValueError(f"conflicting {name} lanes in {cube}")
        for i, (pos, kind, delay, priority) in enumerate(old or new):
            if tuple(n // 16 for n in pos) != cube:
                raise ValueError(f"out-of-cube {name} at {pos}")
            yield name, pos, str(i), [kind, delay, priority]
    if "post_process" in extras:
        for i, mark in enumerate(field(extras, "post_process", 11)):
            if not 0 <= mark <= 4095:
                raise ValueError(f"invalid packed post-processing position {mark} in {cube}")
            pos = absolute(cube, (mark & 15, (mark >> 4) & 15, mark >> 8))
            yield "post_process", pos, str(i), mark
    for key in extras.keys() - {*lanes, "post_process"}:
        yield "extras", origin, key, extras[key]
    known = {"x", "y", "z", "blocks", "biomes", "unpopulated", "untouched", "entities",
             "block_entities", "extras", *lanes}
    for key in tag.keys() - known:
        yield "cube_fields", origin, key, tag[key]


def packed(cube):
    x, y, z = cube
    val = ((x & 0x3fffff) << 42) | ((z & 0x3fffff) << 20) | (y & 0xfffff)
    return str(val - (1 << 64) if val >= 1 << 63 else val)


def carrier_rows(dimension, panel):
    if not dimension.is_dir():
        raise ValueError(f"missing capture dimension {dimension}")
    columns = {(x, z) for x, _, z in panel}
    for folder in ("region", "entities"):
        for rx, rz in sorted({(x // 32, z // 32) for x, z in columns}):
            path = dimension / folder / f"r.{rx}.{rz}.mca"
            if not path.exists():
                continue
            for col, chunk in chunks(path):
                if col not in columns:
                    continue
                if folder == "entities":
                    for i, entity in enumerate(items(chunk, "Entities", 10)):
                        pos = entity_pos(entity)
                        cube = tuple(n // 16 for n in pos)
                        if cube in panel:
                            yield cube, "live_entities", pos, str(i), entity_nbt(entity)
                    continue
                for name in ("block_ticks", "fluid_ticks"):
                    if name in chunk:
                        for i, (pos, kind, delay, priority) in enumerate(lane(chunk, name, True)):
                            cube = tuple(n // 16 for n in pos)
                            if cube in panel:
                                yield cube, "carrier_" + name, pos, str(i), [kind, delay, priority]


def heights(path, panel, types):
    counts = collections.Counter()
    with path.open() as stream:
        for line in stream:
            row = json.loads(line)
            cube, pos = tuple(row["cube"]), tuple(row["xyz"])
            kind = row["type"]
            if (len(pos) != 3 or any(type(n) is not int for n in pos + cube)
                    or cube not in panel or kind not in types):
                raise ValueError(f"unexpected heightmap key {row}")
            if pos[1] != cube[1] * 16 or (pos[0] // 16, pos[2] // 16) != (cube[0], cube[2]):
                raise ValueError(f"heightmap column outside cube {row}")
            value = row["value"]
            if type(value) != int:
                raise ValueError("expected integer height")
            counts[cube, kind] += 1
            yield cube, "heightmaps", (pos[0], cube[1]*16, pos[2]), kind, value
    for cube in panel:
        for kind in types:
            if counts[cube, kind] != 256:
                raise ValueError(f"incomplete heightmap {kind} in {cube}")


def records(args, manifest):
    if any(not isinstance(c, list) or len(c) != 3 or any(type(v) is not int for v in c)
           for c in manifest["cubes"]):
        raise ValueError("expected integer cube triples")
    panel = set(map(tuple, manifest["cubes"]))
    if not panel or len(panel) != len(manifest["cubes"]):
        raise ValueError("empty panel or duplicate cube")
    if not args.regions.is_dir():
        raise ValueError(f"missing cube capture directory {args.regions}")
    groups = collections.defaultdict(list)
    for cube in panel:
        groups[tuple(n // 8 for n in cube)].append(cube)
    for path in sorted(args.regions.glob("r.*.*.*.nbt")):
        _, rx, ry, rz, _ = path.name.split(".")
        region_key = tuple(map(int, (rx, ry, rz)))
        region = field(parse(gzip.decompress(path.read_bytes())), "cubes", 10)
        for key in region:
            saved = coordinates(field(region, key, 10))
            if packed(saved) != key or tuple(c // 8 for c in saved) != region_key:
                raise ValueError(f"cube {key} has inconsistent coordinates in {path}")
            yield saved, "saved_keys", absolute(saved, (0, 0, 0)), "", key
        for cube in sorted(groups.pop(region_key, [])):
            if packed(cube) not in region and args.allow_missing_cubes:
                continue
            tag = field(region, packed(cube), 10)
            for row in cube_rows(cube, tag):
                yield (cube, *row)
    if groups and not args.allow_missing_cubes:
        raise ValueError(f"missing regions for manifest cubes: {groups}")
    types = manifest.get("heightmaps", ["surface", "sky", "WORLD_SURFACE", "OCEAN_FLOOR",
                                        "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES",
                                        "WORLD_SURFACE_WG", "OCEAN_FLOOR_WG"])
    if not {"surface", "sky"}.issubset(types):
        raise ValueError("manifest requires surface and sky heightmaps")
    yield from heights(args.heights, panel, types)
    yield from carrier_rows(args.dimension, panel)


def dump(args):
    manifest = json.loads(args.manifest.read_text())
    meta = {k: manifest[k] for k in ("seed", "pin")}
    meta["phase"] = args.phase
    # Exclusive create. Failed captures cannot be mistaken for complete ones.
    args.output.touch(exist_ok=False)
    try:
        with sqlite3.connect(args.output) as db:
            db.execute("create table metadata(value text)")
            db.execute("insert into metadata values(?)", (encode(meta),))
            db.execute("""create table records(category text, cube text, xyz text, slot text, value text,
                       primary key(category,cube,xyz,slot)) without rowid""")
            db.executemany("insert into records values(?,?,?,?,?)",
                           ((kind, vector_key(cube), vector_key(pos), slot, encode(val))
                            for cube, kind, pos, slot, val in records(args, manifest)))
    except BaseException:
        args.output.unlink()
        raise


def diff(args):
    def connect(path):
        return sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)
    with connect(args.old) as old, connect(args.new) as new:
        meta, other = (json.loads(db.execute("select value from metadata").fetchone()[0])
                       for db in (old, new))
        if meta != other:
            raise ValueError(f"unmatched capture metadata: {meta} and {other}")
        source_pair = getattr(args, "generated_ids_from", None)
        mapping = bijection(*source_pair, meta) if source_pair else {}
        changed = {uid for uid, target in mapping.items() if uid != target}
        strings = {str(uuid.UUID(bytes=struct.pack(">4i", *uid))) for uid in changed}
        erase_known = dict.fromkeys(changed, ())
        audit = getattr(args, "write_generated_id_map", None)
        if audit:
            if not source_pair:
                raise ValueError("an ID map audit requires --generated-ids-from")
            with audit.open("x") as stream:
                json.dump([{"old": old_id, "new": new_id} for old_id, new_id in sorted(mapping.items())],
                          stream, indent=2)
        sql = "select * from records order by category,cube,xyz,slot"
        a, b = old.execute(sql), new.execute(sql)
        left, right = next(a, None), next(b, None)
        counts = collections.Counter()
        totals = collections.Counter()
        while left or right:
            key = min(row[:4] for row in (left, right) if row)
            values = []
            for row in (left, right):
                values.append(row[-1] if row and row[:4] == key else None)
            category, cube, pos, slot = key
            totals[category] += 1
            expected = values[0]
            if mapping and expected is not None and category in ("entities", "live_entities"):
                expected = encode(translate(json.loads(expected), mapping))
            ambiguous = []
            if changed and values[0] is not None and category in ("entities", "live_entities", "block_entities", "extras", "cube_fields"):
                raw = json.loads(values[0])
                if category in ("entities", "live_entities"):
                    raw = [10, translate(raw, erase_known)]
                elif category == "block_entities":
                    raw = [10, raw]
                ambiguous = list(opaque_references(raw, changed, strings))
            if expected != values[1] or ambiguous:
                counts[category] += 1
                print(encode(dict(meta, category=category, cube=json.loads(cube), xyz=json.loads(pos),
                                  slot=slot, **({"unclassifiedUuidPaths": ambiguous} if ambiguous else {}), old=json.loads(values[0]) if values[0] else None,
                                  new=json.loads(values[1]) if values[1] else None,
                                  **({"expectedAfterUuidMap": json.loads(expected)} if expected != values[0] else {}))))
            if values[0] is not None:
                left = next(a, None)
            if values[1] is not None:
                right = next(b, None)
        print(encode(dict(meta, compared=totals, differences=sum(counts.values()), by_category=counts,
                          **({"generatedUuidChanges": sum(a != b for a, b in mapping.items())} if source_pair else {}))))
        return int(bool(counts))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(required=True)
    p = modes.add_parser("dump")
    for name in ("manifest", "regions", "dimension", "heights", "output"):
        p.add_argument(name, type=Path)
    p.add_argument("phase", choices=("before-dispatch", "after-simulation", "after-restart"))
    p.add_argument("--allow-missing-cubes", action="store_true",
                   help="candidate capture only: report deleted manifest cubes in diff output")
    p.set_defaults(run=dump)
    p = modes.add_parser("diff")
    for name in ("old", "new"):
        p.add_argument(name, type=Path)
    p.add_argument("--generated-ids-from", nargs=2, type=Path, metavar=("OLD_PRE", "NEW_PRE"),
                   help="apply the bijection of freshly generated UUIDs in these matched pre-dispatch dumps")
    p.add_argument("--write-generated-id-map", type=Path, help="write all matched IDs to a fresh audit file")
    p.set_defaults(run=diff)
    args = parser.parse_args()
    return args.run(args)


if __name__ == "__main__":
    sys.exit(main())

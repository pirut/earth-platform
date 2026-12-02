"""Dump a frozen coordinate panel to SQLite and report semantic differences."""
import argparse
import collections
import gzip
import json
import math
from pathlib import Path
import sqlite3
from contextlib import closing, ExitStack
import struct
import sys
import uuid

from generated_ids import bijection, entities, opaque_references, translate
from inventory import digest
from receipt import provenance, signature, validated
from parity import StructureWitnesses, attribution_for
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
        for path in sorted((dimension / folder).glob("*.mca")):
            _, rx, rz, _ = path.name.split(".")
            column = (int(rx) * 32, 0, int(rz) * 32)
            yield column, "carrier_files", absolute(column, (0, 0, 0)), folder, path.name
            for (x, z), chunk in chunks(path):
                # Column-owned NBT has no cube Y. Anchor it at the column origin.
                column = (x, 0, z)
                origin = absolute(column, (0, 0, 0))
                category = "carrier_fields" if folder == "region" else "carrier_entity_fields"
                yield column, category, origin, "", "present"
                for key, tag in chunk.items():
                    if folder == "region" and key in ("block_ticks", "fluid_ticks"):
                        ticks = items(chunk, key, 10)
                        yield column, category, origin, key, [tag.kind, tag.value[0]]
                        for i, (pos, kind, delay, priority) in enumerate(lane(chunk, key, True)):
                            if (pos[0] // 16, pos[2] // 16) != (x, z):
                                raise ValueError(f"misplaced carrier tick {pos} in {(x, z)}")
                            cube = tuple(n // 16 for n in pos)
                            extra = {k: v for k, v in ticks[i].items() if k not in {"i", "x", "y", "z", "t", "p"}}
                            yield cube, "carrier_" + key, pos, str(i), [kind, delay, priority, extra]
                    elif folder == "entities" and key == "Entities":
                        yield column, category, origin, key, [tag.kind, tag.value[0]]
                        for i, entity in enumerate(items(chunk, key, 10)):
                            pos = entity_pos(entity)
                            cube = tuple(n // 16 for n in pos)
                            yield cube, "live_entities", pos, encode([x, z, i]), entity_nbt(entity)
                    elif folder == "region" and key == "LastUpdate" and (x, z) not in columns and tag.kind == 4:
                        yield column, category, origin, key, [4, "outside-panel clock"]
                    else:
                        yield column, category, origin, key, tag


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
    diagnostic = getattr(args, "diagnostic", False)
    if not diagnostic and args.allow_missing_cubes:
        raise ValueError("missing-cube inspection requires --diagnostic")
    proof = None if diagnostic else provenance(args)
    meta.update(phase=args.phase, manifest=signature(manifest), format=2)

    # Exclusive create. Failed captures cannot be mistaken for complete ones.
    args.output.touch(exist_ok=False)
    try:
        with sqlite3.connect(args.output) as db:
            db.execute("create table metadata(value text)")
            db.execute("create table provenance(value text not null)")
            db.execute("insert into provenance values(?)", (encode(proof),))
            db.execute("insert into metadata values(?)", (encode(meta),))
            db.execute("""create table records(category text, cube text, xyz text, slot text, value text,
                       primary key(category,cube,xyz,slot)) without rowid""")
            db.executemany("insert into records values(?,?,?,?,?)",
                           ((kind, vector_key(cube), vector_key(pos), slot, encode(val))
                            for cube, kind, pos, slot, val in records(args, manifest)))
        if proof:
            validated(args.manifest.resolve().parent.parent)
            with dump_receipt(args.output).open("x") as stream:
                json.dump({"format": 2, "run": proof["run"], "sha256": digest(args.output)}, stream)
    except BaseException:
        args.output.unlink()
        raise


def dump_receipt(path):
    return path.with_name(path.name + ".receipt.json")


def connect(path):
    return sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)


def header(db, path, diagnostic):
    meta = json.loads(db.execute("select value from metadata").fetchone()[0])
    if meta.get("format") != 2:
        raise ValueError("legacy dump lacks full carrier data; dump the raw capture again")
    proof = json.loads(db.execute("select value from provenance").fetchone()[0])
    if not diagnostic:
        if not proof:
            raise ValueError("a diagnostic dump cannot certify a gate")
        seal = json.loads(dump_receipt(path).read_text())
        if seal != {"format": 2, "run": proof["run"], "sha256": digest(path)}:
            raise ValueError(f"dump receipt or database hash mismatch: {path}")
    return meta, proof


def matched_proofs(proofs, heads):
    reference = proofs[0]
    for key in ("run", "generation"):
        if len({p[key] for p in proofs}) != len(proofs):
            raise ValueError("independent captures and generations required")
    for i, other in enumerate(proofs):
        expected = dict(reference["identity"])
        if heads:
            if reference["identity"]["runtime"]["head"] != heads[0]:
                raise ValueError("unexpected reference engine head")
            expected["runtime"] = dict(expected["runtime"], head=heads[1 if i == 1 else 0])
        if other["identity"] != expected or any(other[k] != reference[k] for k in ("rng", "liveCarrierPin", "bounds")):
            raise ValueError("different fixture, runtime, structure bounds or replay inputs")


class EntityMapping:
    def __init__(self, mapping):
        self.mapping = mapping
        self.changed = {uid for uid, target in mapping.items() if uid != target}
        self.strings = {str(uuid.UUID(bytes=struct.pack(">4i", *uid))) for uid in self.changed}
        self.erase_known = dict.fromkeys(self.changed, ())

    def apply(self, category, slot, value):
        if not self.changed or value is None:
            return value, []
        if category in ("entities", "live_entities"):
            raw = json.loads(value)
            expected = encode(translate(json.loads(value), self.mapping))
            tag = [10, translate(raw, self.erase_known)]
        else:
            expected = value
            if category == "block_entities":
                tag = [10, json.loads(value)]
            elif category in ("carrier_block_ticks", "carrier_fluid_ticks"):
                tag = [10, json.loads(value)[3]]
            elif category == "carrier_fields" and (not slot or slot in ("block_ticks", "fluid_ticks")):
                return value, []
            elif category == "carrier_entity_fields" and (not slot or slot == "Entities"):
                return value, []
            elif category in ("extras", "cube_fields", "carrier_fields", "carrier_entity_fields"):
                tag = json.loads(value)
            else:
                return value, []
        return expected, list(opaque_references(tag, self.changed, self.strings))


def diff(args):
    diagnostic = getattr(args, "diagnostic", False)
    repeat_path = getattr(args, "parity_old_repeat", None)
    mode = "parity" if repeat_path else "exact"
    with ExitStack() as stack:
        paths = [args.old, args.new] + ([repeat_path] if repeat_path else [])
        dbs = [stack.enter_context(closing(connect(path))) for path in paths]
        headers = [header(db, path, diagnostic) for db, path in zip(dbs, paths)]
        meta, proof = headers[0]
        if any(other != meta for other, _ in headers):
            raise ValueError("unmatched seed, phase, pin or ordered coordinate manifest")
        if repeat_path and diagnostic:
            raise ValueError("parity attribution requires certified old-vs-old evidence")
        if not diagnostic:
            matched_proofs([p for _, p in headers], getattr(args, "engine_heads", None))
        if repeat_path and (not proof["bounds"] or proof["identity"]["runtime"]["generationPack"] != "regions"
                            or proof["identity"]["runtime"]["seedConstructors"]):
            raise ValueError("D5 parity requires unseeded Regions Unexplored and placed structure bounds")
        source_pair = getattr(args, "generated_ids_from", None)

        def uuid_map(pair, sides):
            for path, side in zip(pair, sides):
                with closing(connect(path)) as source:
                    _, pre = header(source, path, diagnostic)
                    expected = headers[side][1]
                    if not diagnostic and (pre["run"] != expected["generation"] or pre["identity"] != expected["identity"]):
                        raise ValueError("UUID evidence is from another generation")
            return bijection(*pair, meta)
        mapping = uuid_map(source_pair, (0, 1)) if source_pair else {}
        repeat_pre = getattr(args, "repeat_pre", None)
        if repeat_pre and not (repeat_path and source_pair):
            raise ValueError("--repeat-pre requires parity and the matched UUID pair")
        repeat_map = uuid_map((source_pair[0], repeat_pre), (0, 2)) if repeat_pre else {}
        candidate_ids = EntityMapping(mapping)
        repeat_ids = EntityMapping(repeat_map)
        audit = getattr(args, "write_generated_id_map", None)
        if audit:
            if not source_pair:
                raise ValueError("an ID map audit requires --generated-ids-from")
            with audit.open("x") as stream:
                json.dump([{"old": old_id, "new": new_id} for old_id, new_id in sorted(mapping.items())],
                          stream, indent=2)
        sql = "select * from records order by category,cube,xyz,slot"
        witnesses = []
        if repeat_path:
            witnesses = [StructureWitnesses(db, proof["bounds"]) for db in dbs]
        cursors = [db.execute(sql) for db in dbs]
        rows = [next(cursor, None) for cursor in cursors]
        counts = collections.Counter()
        attributed = collections.Counter()
        totals = collections.Counter()
        while any(rows):
            key = min(row[:4] for row in rows if row)
            values = [row[-1] if row and row[:4] == key else None for row in rows]
            category, cube, pos, slot = key
            totals[category] += 1
            expected, ambiguous = candidate_ids.apply(category, slot, values[0])
            attribution = None
            repeat_failure = False
            if repeat_path:
                for witness, value in zip(witnesses, values):
                    if value is not None:
                        witness.observe(key, value)
                baseline, repeat_ambiguous = repeat_ids.apply(category, slot, values[0])
                repeat_failure = bool(repeat_ambiguous)
                if baseline != values[2]:
                    repeat_reason = attribution_for(category, baseline, values[2], values[2])
                    repeat_failure |= not repeat_reason
                    if repeat_reason and expected != values[1]:
                        attribution = attribution_for(category, expected, values[2], values[1])
            if expected != values[1] or ambiguous or repeat_failure:
                if attribution and not ambiguous and not repeat_failure:
                    attributed[attribution] += 1
                else:
                    counts[category] += 1
                print(encode(dict(meta, category=category, cube=json.loads(cube), xyz=json.loads(pos),
                                  slot=slot, **({"unclassifiedUuidPaths": ambiguous} if ambiguous else {}),
                                  old=json.loads(values[0]) if values[0] else None,
                                  new=json.loads(values[1]) if values[1] else None,
                                  **({"oldRepeat": json.loads(values[2]) if values[2] else None,
                                      "attribution": attribution, "oldRepeatUnexplained": repeat_failure} if repeat_path else {}),
                                  **({"expectedAfterUuidMap": json.loads(expected)} if expected != values[0] else {}))))
            for i, value in enumerate(values):
                if value is not None:
                    rows[i] = next(cursors[i], None)
        witness_reports = [w.report() for w in witnesses]
        if any(report != witness_reports[0] for report in witness_reports):
            counts["structure_witnesses"] += 1
        print(encode(dict(meta, **({"structureWitnesses": dict(zip(("old", "new", "oldRepeat"), witness_reports))}
                                  if witnesses else {}), compared=totals, differences=sum(counts.values()) + sum(attributed.values()),
                          unexplained=sum(counts.values()), by_category=counts, attributed=attributed,
                          mode="diagnostic" if diagnostic else mode,
                          gate=None if diagnostic else ("fail" if counts else "pass"),
                          **({"generatedUuidChanges": sum(a != b for a, b in mapping.items())} if source_pair else {}))))
        return 2 if diagnostic else int(bool(counts))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(required=True)
    p = modes.add_parser("dump")
    for name in ("manifest", "regions", "dimension", "heights", "output"):
        p.add_argument(name, type=Path)
    p.add_argument("phase", choices=("before-dispatch", "after-simulation", "after-restart"))
    p.add_argument("--allow-missing-cubes", action="store_true",
                   help="candidate capture only: report deleted manifest cubes in diff output")
    p.add_argument("--diagnostic", action="store_true", help="inspect an unsealed capture; ineligible for certification")
    p.set_defaults(run=dump)
    p = modes.add_parser("diff")
    for name in ("old", "new"):
        p.add_argument(name, type=Path)
    p.add_argument("--generated-ids-from", nargs=2, type=Path, metavar=("OLD_PRE", "NEW_PRE"),
                   help="apply the bijection of freshly generated UUIDs in these matched pre-dispatch dumps")
    p.add_argument("--write-generated-id-map", type=Path, help="write all matched IDs to a fresh audit file")
    p.add_argument("--diagnostic", action="store_true", help="emit a diagnostic report and exit 2")
    p.add_argument("--parity-old-repeat", type=Path, help="D5 independent old-engine witness dump at this barrier")
    p.add_argument("--repeat-pre", type=Path, help="pre-dispatch UUID source of the old repeat")
    p.add_argument("--engine-heads", nargs=2, metavar=("OLD", "NEW"), help="expected engine revisions for an upgrade")
    p.set_defaults(run=diff)
    args = parser.parse_args()
    return args.run(args)


if __name__ == "__main__":
    sys.exit(main())

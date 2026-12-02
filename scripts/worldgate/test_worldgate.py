"""End-to-end mutation controls with an independent NBT writer (nbtlib 2.0.4)."""
import contextlib
import copy
import gzip
import io
import json
from pathlib import Path
import sqlite3
import shutil
import receipt
import struct
import tempfile
import unittest
import zlib
from argparse import Namespace

import nbtlib as n
import compare
from coverage import observed
import inventory
from verify_repeats import verify_inputs


def compound_list(*values):
    return n.List[n.Compound](values)


def ints(**values):
    return {key: n.Int(value) for key, value in values.items()}


def make_cube():
    pos = ints(x=-1, y=0, z=0)
    tick = n.Compound(dict(pos, id=n.String("minecraft:water"), **ints(priority=1, delay=4)))
    named = n.Compound({"id": n.String("test:sample"), "components": n.Compound({"test:n": n.Byte(7)})})
    passenger = n.Compound({"id": n.String("minecraft:pig"), "UUID": n.IntArray([0, 1, 2, 3])})
    entity = n.Compound({"id": n.String("minecraft:boat"), "Pos": n.List[n.Double]([-1, 0, 0]),
                         "Passengers": compound_list(passenger)})
    be = n.Compound(dict(pos, id=n.String("test:crate"), Items=compound_list(named)))
    palette = compound_list(n.Compound({"Name": n.String("minecraft:air")}),
                            n.Compound({"Name": n.String("minecraft:stone")}))
    return n.Compound(dict(pos, v=n.Int(1), untouched=n.Byte(1), unpopulated=n.Byte(1),
                           blocks=n.Compound({"palette": palette, "data": n.LongArray([0]*256)}),
                           biomes=n.Compound({"palette": n.List[n.String](["minecraft:river"])}),
                           block_entities=compound_list(be), entities=compound_list(entity),
                           block_ticks=compound_list(tick), fluid_ticks=compound_list(copy.deepcopy(tick), copy.deepcopy(tick)),
                           extras=n.Compound({"post_process": n.IntArray([3, 1])})))


def raw(tag):
    data = io.BytesIO()
    n.File(tag).write(data)
    return data.getvalue()


def write_chunk(path, tag):
    path.parent.mkdir(exist_ok=True)
    payload = zlib.compress(raw(tag))
    sector = struct.pack(">IB", len(payload) + 1, 2) + payload
    header = bytearray(8192)
    header[31*4:32*4] = b"\0\0\2\1"  # chunk -1,0 in region -1,0
    path.write_bytes(header + sector.ljust(4096, b"\0"))


class WorldGateTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.world = self.root / "fixture"
        self.regions = self.world / "cubes"
        self.regions.mkdir(parents=True)
        self.manifest = self.root / "panel.json"
        self.manifest.write_text(json.dumps({"seed": 19, "pin": "test", "cubes": [[-1, 0, 0]]}))
        self.cube = make_cube()
        self.extra_cubes = {}
        self.maps = self.root / "maps"
        self.draw_heights(64)
        self.capture_carrier()

    def draw_heights(self, first):
        with self.maps.open("w") as stream:
            for x in range(-16, 0):
                for z in range(16):
                    for kind in ("sky", "surface", "WORLD_SURFACE", "OCEAN_FLOOR",
                                 "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES",
                                 "WORLD_SURFACE_WG", "OCEAN_FLOOR_WG"):
                        print(json.dumps(dict(cube=[-1, 0, 0], xyz=[x, 0, z], type=kind,
                                              value=first if (x,z,kind)==(-1,0,"sky") else 64)), file=stream)

    def capture_carrier(self):
        tag = self.cube["fluid_ticks"][0]
        new = n.Compound({key: tag[old] for key, old in
                          zip("ixyztp", ("id","x","y","z","delay","priority"))})
        self.carrier = n.Compound({"fluid_ticks": compound_list(new), "block_ticks": compound_list(new)})
        self.live = n.Compound({"Entities": copy.deepcopy(self.cube["entities"])})
        self.write_carrier()

    def write_carrier(self):
        for folder, tag in [("region", self.carrier), ("entities", self.live)]:
            write_chunk(self.world / folder / "r.-1.0.mca", tag)

    def save(self, name, phase="after-restart"):
        region = {"v": n.Int(1), "cubes": n.Compound({compare.packed((-1,0,0)): self.cube, **self.extra_cubes})}
        (self.regions / "r.-1.0.0.nbt").write_bytes(gzip.compress(raw(region)))
        db = self.root / name
        compare.dump(Namespace(manifest=self.manifest, regions=self.regions, dimension=self.world,
                               heights=self.maps, output=db, phase=phase, diagnostic=True, allow_missing_cubes=False))
        return db

    def differences(self, old, new, **options):
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            status = compare.diff(Namespace(diagnostic=True, old=old, new=new, **options))
        summary = json.loads(report.getvalue().splitlines()[-1])
        self.assertEqual(status, 2)
        self.assertIsNone(summary["gate"])
        return summary["by_category"]

    def test_equivalent_encodings(self):
        old = self.save("legacy")
        for name in ("block_ticks", "fluid_ticks"):
            nested = [n.Compound({k: tick[v] for k,v in zip("ixyztp", ("id","x","y","z","delay","priority"))})
                      for tick in self.cube.pop(name)]
            self.cube["extras"][name] = compound_list(*nested)
        self.cube["blocks"]["palette"].reverse()
        self.cube["blocks"]["data"] = n.LongArray([0x1111111111111111]*256)
        for i in range(2):
            self.assertEqual(self.differences(old, self.save(f"nested{i}")), {})

    def test_mutations(self):
        old = self.save("original")
        self.cube["blocks"]["data"][0] = 1
        self.cube["biomes"]["palette"][0] = n.String("minecraft:ocean")
        self.cube["block_entities"][0]["Items"][0]["components"]["test:n"] = n.Int(7)
        self.cube["entities"][0]["Passengers"][0]["UUID"][0] = 1
        self.cube["extras"]["post_process"] = n.IntArray([1, 3])
        self.cube["extras"]["opaque"] = n.Long(7)
        self.cube["block_ticks"][0]["delay"] = n.Int(3)
        self.cube["fluid_ticks"].pop()
        self.cube.pop("unpopulated")
        self.cube.pop("untouched")
        self.cube["future"] = n.String("opaque")
        extra = copy.deepcopy(self.cube)
        extra["y"] = n.Int(1)
        self.extra_cubes[compare.packed((-1, 1, 0))] = extra
        self.draw_heights(65)
        self.carrier["fluid_ticks"][0]["p"] = n.Int(-1)
        self.carrier["block_ticks"].clear()
        self.live["Entities"][0]["Passengers"].clear()
        self.write_carrier()
        result = self.differences(old, self.save("mutated"))
        expected = ("blocks", "biomes", "block_entities", "entities", "extras", "block_ticks",
                    "fluid_ticks", "unpopulated", "untouched", "cube_fields", "heightmaps",
                    "carrier_fluid_ticks", "carrier_block_ticks", "live_entities", "saved_keys")
        counts = dict.fromkeys(expected, 1)
        counts.update(biomes=64, post_process=4)
        self.assertEqual(result, counts)
        if __name__ == "__main__":
            print(json.dumps(result, sort_keys=True))

    def test_generated_uuid_references(self):
        entity = self.cube["entities"][0]
        new_id = [0, 1, 2, 99]
        entity["Owner"] = copy.deepcopy(entity["Passengers"][0]["UUID"])
        self.capture_carrier()
        old = self.save("before-old", "before-dispatch")
        entity["Passengers"][0]["UUID"] = n.IntArray(new_id)
        entity["Owner"] = n.IntArray(new_id)
        self.capture_carrier()
        new = self.save("before-new", "before-dispatch")
        ids = (old, new)
        self.assertEqual(self.differences(old, new, generated_ids_from=ids), {})
        self.assertTrue(self.differences(old, new))
        # A stale owner remains byte-identical on both sides while its target changed.
        self.live["Entities"][0]["Owner"] = n.IntArray([0, 1, 2, 3])
        self.write_carrier()
        stale = self.save("stale-reference", "before-dispatch")
        self.assertIn("live_entities", self.differences(old, stale, generated_ids_from=ids))

    def test_entity_attribute_maps(self):
        passenger = self.cube["entities"][0]["Passengers"][0]
        entries = [n.Compound({"id": n.String("minecraft:" + name), "base": n.Double(base)})
                   for name, base in (("generic.follow_range", 24), ("generic.knockback_resistance", .25))]
        passenger["attributes"] = compound_list(*entries)
        old = self.save("ordered")
        passenger["attributes"] = compound_list(*reversed(entries))
        self.assertFalse(self.differences(old, self.save("permuted")))
        entries[0]["base"] = n.Double(25)
        self.assertIn("entities", self.differences(old, self.save("changed-attribute")))
        passenger["attributes"] = compound_list(entries[0], entries[0])
        with self.assertRaisesRegex(ValueError, "duplicate entity attributes id"):
            self.save("duplicate-attribute")

    def test_unclassified_modded_uuid_reference(self):
        uid = [0, 1, 2, 3]
        self.cube["block_entities"][0]["test:tracked_passenger"] = n.IntArray(uid)
        old = self.save("opaque-old", "before-dispatch")
        self.cube["entities"][0]["Passengers"][0]["UUID"] = n.IntArray([5, 6, 7, 8])
        self.capture_carrier()
        new = self.save("opaque-new", "before-dispatch")
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            self.assertEqual(2, compare.diff(Namespace(diagnostic=True, old=old, new=new, generated_ids_from=(old, new))))
        self.assertIn('"unclassifiedUuidPaths":[["test:tracked_passenger"]]', report.getvalue())

    def test_heightmap_coordinate_types(self):
        rows = self.maps.read_text().splitlines()
        original = json.loads(rows[0])
        for pos in ([-15.5, 0, 0], [-16, 1, 0]):
            with self.subTest(pos=pos):
                rows[0] = json.dumps(dict(original, xyz=pos))
                self.maps.write_text("\n".join(rows) + "\n")
                with self.assertRaisesRegex(ValueError, "heightmap"):
                    self.save("invalid-coordinate")
                self.assertFalse((self.root / "invalid-coordinate").exists())

    def sealed(self, label, changes=None, modded=False):
        root = self.root / label
        fixture = root / "capture/test"
        fixture.mkdir(parents=True)
        shutil.copyfile(self.manifest, fixture / "coordinates.json")
        (fixture / "generator.properties").write_text("generator=test\n")
        (fixture / "inputs.json").write_text('{"seed":19}')
        (fixture / "receipt.json").write_text('{"pin":"test","ticks":20,"network":false,"cubes":1}')
        (fixture / "rng-inputs.json").write_text("{}")
        if modded:
            (fixture / "structure-search.json").write_text('{"placedCubeBounds":[[-1,-1,0,0,0,0]]}')
        h = "a" * 64
        runtime = dict(loader="fabric", head="1" * 40, jvm="JDK21", settings=h,
                       instrumentation=dict.fromkeys(receipt.probe_sources(), h), probe=h, inputs={"jar":h},
                       launcher=h, seedConstructors=False, normalOverworld=False, warm=False,
                       onlyPin="test", liveCarrierPin=None, sourceRun=None, currentData=modded,
                       generationPack="regions" if modded else None, generationMods={"ru.jar":h} if modded else {},
                       waterPanel=False)
        runtime.update(changes or {})
        (root / "invocation.json").write_text(json.dumps(runtime))
        (root / "cache-sha256.json").write_text(json.dumps({"tile": h}))
        (fixture.parent / "COMPLETE").write_text("Frozen corpus completed\n")
        # Exercise the real capture/dump interfaces, with independent source NBT.
        self.save(label + "-raw")
        for phase in receipt.PHASES.values():
            d = fixture / phase
            shutil.copytree(self.regions, d / "cubes")
            for folder in ("region", "entities"):
                shutil.copytree(self.world / folder, d / "dimension" / folder)
            shutil.copyfile(self.maps, d / "heightmaps.jsonl")
        receipt.issue(root)
        return fixture

    def certified_dump(self, fixture):
        d = fixture / "pre-dispatch"
        output = fixture.parents[1] / "pre.sqlite"
        compare.dump(Namespace(manifest=fixture / "coordinates.json", regions=d / "cubes",
                               heights=d / "heightmaps.jsonl", dimension=d / "dimension",
                               allow_missing_cubes=False, phase="before-dispatch", output=output))
        return output

    def gate(self, a, b, **options):
        stream = io.StringIO()
        with contextlib.redirect_stdout(stream):
            status = compare.diff(Namespace(old=a, new=b, **options))
        return status, json.loads(stream.getvalue().splitlines()[-1])

    def test_carrier_fields_independently(self):
        for key in ("InhabitedTime", "LastUpdate", "structures", "neoforge:attachments", "future"):
            self.carrier[key] = n.Long(1)
        self.write_carrier()
        old = self.certified_dump(self.sealed("reference"))
        for i, key in enumerate(("InhabitedTime", "LastUpdate", "structures", "neoforge:attachments", "future")):
            with self.subTest(key=key):
                self.carrier[key] = n.Int(1) if key == "future" else n.Long(99999)
                self.write_carrier()
                status, report = self.gate(old, self.certified_dump(self.sealed("candidate"+str(i))))
                self.assertEqual((status, report["by_category"]), (1, {"carrier_fields":1}))
                self.carrier[key] = n.Long(1)

    def test_outside_panel_clock_only(self):
        self.carrier.update({"LastUpdate":n.Long(3), "InhabitedTime":n.Long(1)})
        path = self.world / "region/r.0.0.mca"  # slot 31 -> column (31, 0)
        write_chunk(path, n.Compound({"LastUpdate":n.Long(3), "InhabitedTime":n.Long(1)}))
        old = self.save("old-clock")
        for i, (clock, inhabited, equal) in enumerate(((n.Long(4), n.Long(1), True),
                (n.Int(3), n.Long(1), False), (n.Long(3), n.Long(2), False))):
            write_chunk(path, n.Compound({"LastUpdate":clock, "InhabitedTime":inhabited}))
            self.assertEqual(not self.differences(old, self.save("clock-"+str(i))), equal)
        write_chunk(path, n.Compound({"InhabitedTime":n.Long(1)}))
        self.assertIn("carrier_fields", self.differences(old, self.save("removed-clock")))

    def test_parity_drowned_draws(self):
        from parity import attribution_for
        def drowned(amount, health=20, actor="minecraft:drowned"):
            bits = struct.pack(">d", amount).hex()
            attribute = {"id":[8,"minecraft:zombie.spawn_reinforcements"], "base":[6,bits]}
            return json.dumps({"id":[8,actor], "attributes":[9,[10,[attribute]]], "Health":[2,health]})
        self.assertTrue(attribution_for("entities", drowned(.01), drowned(.09), drowned(.05)))
        for new in (drowned(.11), drowned(.05, 0), drowned(.05, actor="minecraft:pig"), None):
            self.assertIsNone(attribution_for("entities", drowned(.01), drowned(.09), new))

    def test_dump_tamper(self):
        a, b = [self.certified_dump(self.sealed(label)) for label in ("old", "new")]
        with sqlite3.connect(b) as db:
            db.execute("delete from records where category='carrier_fields'")
        with self.assertRaisesRegex(ValueError, "database hash mismatch"):
            self.gate(a, b)

    def test_interrupted_and_missing_carrier(self):
        for label, lost in (("interrupted", "capture-receipt.json"),
                            ("missing-carrier", "capture/test/pre-dispatch/dimension/region/r.-1.0.mca"),
                            ("missing-marker", "capture/COMPLETE")):
            fixture = self.sealed(label)
            (fixture.parents[1] / lost).unlink()
            with self.assertRaises((ValueError, FileNotFoundError)):
                self.certified_dump(fixture)
        db = self.save("diagnostic")
        with self.assertRaisesRegex(ValueError, "diagnostic dump"):
            self.gate(db, db)
        for label, lost in (("truncated", "cubes/r.-1.0.0.nbt"), ("tampered", "heightmaps.jsonl")):
            fixture = self.sealed(label)
            (fixture / "pre-dispatch" / lost).write_bytes(b"")
            with self.assertRaisesRegex(ValueError, "hash mismatch"):
                self.certified_dump(fixture)

    def test_input_receipts_every_profile(self):
        for modded in (False, True):
            a = self.sealed(f"ref-{modded}", modded=modded)
            b = self.sealed(f"same-{modded}", modded=modded)
            verify_inputs([a.parent,b.parent], "fabric", "test")
            self.assertEqual(self.gate(self.certified_dump(a), self.certified_dump(b))[0], 0)
            for key, value in (("head","2"*40), ("settings","b"*64), ("inputs",{"jar":"b"*64}),
                               ("jvm","other"), ("instrumentation", dict.fromkeys(receipt.probe_sources(),"b"*64)),
                               ("launcher","d"*64)):
                changes = {key:value}
                if key == "instrumentation":
                    changes["probe"] = "b"*64
                changed = self.sealed(f"{key}-{modded}", changes, modded)
                with self.assertRaisesRegex(ValueError, "fixture"):
                    verify_inputs([a.parent,changed.parent], "fabric", "test")
        with self.assertRaisesRegex(ValueError, "instrumentation"):
            self.sealed("partial-instrumentation", {"instrumentation":{"FrozenCorpus.java":"b"*64}})

    def test_parity_requires_attribution_at_each_key(self):
        old = self.certified_dump(self.sealed("old", modded=True))
        state = self.cube["blocks"]["palette"][1]
        state["Name"] = n.String("regions_unexplored:pine_leaves")
        self.cube["blocks"]["data"][0] = 1
        repeat = self.certified_dump(self.sealed("repeat", modded=True))
        new = self.certified_dump(self.sealed("new", modded=True))
        status, report = self.gate(old, new, parity_old_repeat=repeat)
        self.assertEqual((status, report["gate"], report["unexplained"]), (0, "pass", 0))
        self.assertEqual(sum(report["attributed"].values()), 1)
        self.assertEqual(self.gate(old, new)[0], 1)
        for i, what in enumerate(("outside", "ore", "chest", "tick", "biome", "entity")):
            cube = copy.deepcopy(self.cube)
            if what == "outside": self.cube["blocks"]["data"][0] = 17
            if what == "ore": self.cube["blocks"]["palette"][1]["Name"] = n.String("test:silver_ore")
            if what == "chest": self.cube["block_entities"].clear()
            if what == "tick": self.cube["fluid_ticks"].pop()
            if what == "biome": self.cube["biomes"]["palette"][0] = n.String("minecraft:ocean")
            if what == "entity": self.cube["entities"].clear()
            changed = self.certified_dump(self.sealed("negative"+str(i), modded=True))
            self.assertEqual(self.gate(old, changed, parity_old_repeat=repeat)[0], 1, what)
            self.cube = cube
        with self.assertRaisesRegex(ValueError, "independent"):
            self.gate(old, new, parity_old_repeat=new)

    def test_structure_tick_requires_placed_bounds(self):
        database = self.save("structure", "before-dispatch")
        for bounds, expected in (((), 0), ([[0, 0, 0, 0, 0, 0]], 0), ([[-1, -1, 0, 0, 0, 0]], 2)):
            with self.subTest(bounds=bounds), sqlite3.connect(database) as db:
                counts, _ = observed(db, bounds)
                self.assertEqual(2, counts["natural_fluid_tick"])
                self.assertEqual(expected, counts["structure_fluid_tick"])

    def test_deleted_region(self):
        original = self.save("original")
        (self.regions / "r.-1.0.0.nbt").unlink()
        missing = self.root / "missing"
        capture = Namespace(manifest=self.manifest, regions=self.regions, dimension=self.world,
                            heights=self.maps, output=missing, phase="after-restart", diagnostic=True, allow_missing_cubes=False)
        with self.assertRaisesRegex(ValueError, "missing regions"):
            compare.dump(capture)
        capture.allow_missing_cubes = True
        compare.dump(capture)
        result = self.differences(original, missing)
        self.assertEqual(result["saved_keys"], 1)
        self.assertEqual(result["blocks"], 4096)
        self.assertEqual(result["fluid_ticks"], 2)

    def test_empty_entity_region(self):
        path = self.world / "entities/r.0.0.mca"
        path.touch()
        self.assertEqual(list(inventory.chunks(path)), [])
        path.write_bytes(b"\x00")
        with self.assertRaisesRegex(ValueError, "truncated Anvil header"):
            list(inventory.chunks(path))

    def test_restore(self):
        self.save("first")
        digest = inventory.hashes(self.world)
        backup = self.root / "backup"
        restored = self.root / "restored"
        inventory.verified_copy(self.world, backup, digest)
        inventory.verified_copy(backup, restored, digest)
        self.assertEqual(list(inventory.inventory(self.world)), list(inventory.inventory(restored)))
        with self.assertRaises(FileExistsError):
            inventory.verified_copy(backup, restored, digest)


if __name__ == "__main__":
    unittest.main()

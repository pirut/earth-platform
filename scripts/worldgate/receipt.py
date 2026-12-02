"""Capture-time receipts for the offline world gate. Only the producer issues receipts."""
import hashlib
import json
from pathlib import Path
import os
import re
import uuid

from inventory import digest, hashes

PHASES = {"before-dispatch": "pre-dispatch", "after-simulation": "post-simulation",
          "after-restart": "post-restart"}
SCHEMA = "earth-capture-v2"
SHA256 = re.compile(r"[a-f0-9]{64}")


def read(path):
    return json.loads(path.read_text())


def signature(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def hash_map(value, *, empty=False):
    if (not isinstance(value, dict) or (not empty and not value)
            or any(not isinstance(v, str) or not SHA256.fullmatch(v) for v in value.values())):
        raise ValueError("invalid input hash inventory")
    return value


def probe_sources():
    base = "minecraft/src/main/java/io/earthplatform/minecraft/"
    sources = [base + "diagnostics/" + f + ".java" for f in ("FrozenCorpus", "CorpusRandom", "FaultCorpus")]
    sources += [base + "cubic/SnapshotCube.java", "minecraft/src/main/resources/earthplatform.cubic.mixins.json"]
    sources += [base + "cubic/mixin/" + f + ".java" for f in (
        "CorpusEntityRandomMixin", "CorpusTreeRandomMixin", "WorldGateRegionWriteMixin")]
    patch = Path(__file__).parent / "probe/loader-hooks.patch"
    sources.extend(line[6:] for line in patch.read_text().splitlines() if line.startswith("+++ b/"))
    return sources


def runtime_identity(runtime, cache):
    # The launcher records content identities; output paths and replay source paths vary per run.
    identity = {k: runtime[k] for k in (
        "loader", "head", "settings", "jvm", "inputs", "probe", "instrumentation", "launcher",
        "currentData", "onlyPin", "normalOverworld", "generationPack", "generationMods",
        "seedConstructors", "waterPanel")}
    if runtime["loader"] not in ("fabric", "neoforge") or not re.fullmatch(r"[0-9a-f]{40}", runtime["head"]):
        raise ValueError("invalid loader or engine head")
    hash_map({k: identity[k] for k in ("settings", "probe", "launcher")})
    hash_map(identity["inputs"])
    hash_map(identity["generationMods"], empty=True)
    installed = hash_map(identity["instrumentation"])
    if not set(probe_sources()).issubset(installed):
        raise ValueError("incomplete probe instrumentation inventory")
    if installed.get("minecraft/src/main/java/io/earthplatform/minecraft/diagnostics/FrozenCorpus.java") != identity["probe"]:
        raise ValueError("probe and instrumentation hashes disagree")
    if not runtime["jvm"] or runtime["warm"]:
        raise ValueError("a gate requires a recorded JVM and offline capture")
    return dict(identity, cache=signature(hash_map(cache)))


def issue(root):
    capture = root / "capture"
    invocation = read(root / "invocation.json")
    runtime_identity(invocation, read(root / "cache-sha256.json"))
    if (capture / "COMPLETE").read_text() != "Frozen corpus completed\n":
        raise ValueError("probe did not complete")
    selected = invocation["onlyPin"] or invocation["liveCarrierPin"]
    pins = [selected] if selected else [
        "highlands-v1", "web-mercator-v1", "bte-dymaxion-v1"]
    if {p.name for p in capture.iterdir() if p.is_dir()} != set(pins):
        raise ValueError("incomplete set of capture pins")
    for pin in pins:
        fixture = capture / pin
        phases = ["post-restart"] if invocation["sourceRun"] else PHASES.values()
        for phase in phases:
            directory = fixture / phase
            if not ((directory / "dimension").is_dir() and (directory / "heightmaps.jsonl").stat().st_size
                    and any((directory / "cubes").glob("r.*.nbt"))):
                raise ValueError(f"incomplete capture at {directory}")
            if phase != "pre-dispatch" and not any((directory / "dimension/region").glob("r.*.mca")):
                raise ValueError(f"missing saved carrier regions at {directory}")
    receipt = dict(schema=SCHEMA, run=str(uuid.uuid4()), files=hashes(capture),
                   invocation=digest(root / "invocation.json"), cache=digest(root / "cache-sha256.json"))
    # Exclusive final publication after every file has closed and all hashes are known.
    temp = root / "capture-receipt.partial"
    with temp.open("x") as out:
        json.dump(receipt, out, sort_keys=True)
    os.link(temp, root / "capture-receipt.json")
    temp.unlink()


def validated(capture):
    root = capture.parent
    path = root / "capture-receipt.json"
    if capture.name != "capture" or not path.is_file():
        raise ValueError(f"missing v2 completed-capture receipt for {capture}")
    receipt = read(path)
    if (receipt["schema"] != SCHEMA
            or str(uuid.UUID(receipt["run"])) != receipt["run"]
            or digest(root / "invocation.json") != receipt["invocation"]
            or digest(root / "cache-sha256.json") != receipt["cache"]
            or (capture / "COMPLETE").read_text() != "Frozen corpus completed\n"):
        raise ValueError(f"invalid completed-capture receipt at {root}")
    expected = hash_map(receipt["files"])
    actual = hashes(capture)
    if actual != expected:
        changed = sorted(k for k in actual.keys() | expected.keys() if actual.get(k) != expected.get(k))
        raise ValueError(f"capture file inventory or hash mismatch: {changed}")
    return receipt


def fixture_identity(fixture, runtime, cache):
    panel = read(fixture / "coordinates.json")
    run = read(fixture / "receipt.json")
    if run["cubes"] != len(panel["cubes"]) or panel["pin"] != fixture.name:
        raise ValueError("capture receipt does not match coordinate manifest")
    if not runtime["sourceRun"] and (run["ticks"] != 20 or run["network"] is not False or run["pin"] != fixture.name):
        raise ValueError("expected completed offline 20-tick generation")
    properties = (fixture / "generator.properties").read_text().splitlines()
    settings = [line for line in properties if line and not line.startswith(("#", "!"))]
    if runtime["onlyPin"] and runtime["onlyPin"] != fixture.name:
        raise ValueError("requested pin differs from the producer invocation")
    return dict(runtime=runtime_identity(runtime, cache), panel=signature(panel),
                registry=signature(read(fixture / "inputs.json")), generator=signature(settings))


def random_inputs(fixture, runtime):
    rng = read(fixture / "rng-inputs.json")
    if ((not runtime["seedConstructors"] and rng != {}) or
            (runtime["seedConstructors"] and (rng.get("profile") != "constructor-seeds-v1"
             or type(rng.get("seed")) is not int or any(type(rng.get(k)) is not int or rng[k] < 0
             for k in ("treeConstructors", "entityConstructors"))))):
        raise ValueError("invalid constructor seed receipt")
    return rng


def provenance(args):
    fixture = args.manifest.resolve().parent
    directory = fixture / PHASES[args.phase]
    paths = (args.manifest, args.regions, args.dimension, args.heights)
    if [p.resolve() for p in paths] != [fixture / "coordinates.json", directory / "cubes",
                                         directory / "dimension", directory / "heightmaps.jsonl"]:
        raise ValueError("snapshot paths are not one captured pin and phase")
    capture = fixture.parent
    receipt = validated(capture)
    runtime = read(capture.parent / "invocation.json")
    if bool(runtime["sourceRun"]) != (args.phase == "after-restart"):
        raise ValueError("gate needs generation barriers or an independent fresh-JVM restart")
    identity = fixture_identity(fixture, runtime, read(capture.parent / "cache-sha256.json"))
    rng = random_inputs(fixture, runtime)
    from coverage import structure_cubes
    structure = fixture / "structure-search.json"
    # Restarts use the generating fixture's structure evidence, bound by its receipt.
    if runtime["sourceRun"]:
        source = Path(read(fixture / "receipt.json")["source"])
        if source.name != fixture.name or validated(source.parent)["run"] != runtime["sourceRun"]:
            raise ValueError("restart belongs to a different generation")
        original = source.parent.parent
        if fixture_identity(source, read(original / "invocation.json"), read(original / "cache-sha256.json")) != identity:
            raise ValueError("restart inputs differ from the generating fixture")
        structure = source / "structure-search.json"
    bounds = structure_cubes(structure) if structure.exists() and read(structure).get("placedCubeBounds") else []
    return dict(bounds=bounds, run=receipt["run"], generation=runtime["sourceRun"] or receipt["run"],
                identity=identity, liveCarrierPin=runtime["liveCarrierPin"],
                rng=rng)

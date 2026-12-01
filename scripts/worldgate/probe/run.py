"""Run one old-engine capture in a fresh server, with the installed probe."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from inventory import digest, hashes
from receipt import issue, probe_sources, validated


def stage_fabric_config_libraries(mods):
    # Loom exposes the remapped config port on the dev classpath without its
    # nested mod jars. TerraBlender also embeds NightConfig, at a lower version.
    lock = json.loads((Path(__file__).resolve().parents[1] / "corpus/fabric-config-libraries.json").read_text())
    override = os.environ.get("EARTH_FABRIC_CONFIG_PORT_JAR")
    if override:
        candidates = [Path(override)]
    else:
        group, artifact, version = lock["module"].split(":")
        gradle = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
        cache = gradle / "caches/modules-2/files-2.1" / group / artifact / version
        candidates = sorted(cache.glob("*/" + lock["artifact"]))
    source = next((jar for jar in candidates if jar.is_file() and digest(jar) == lock["sha256"]), None)
    if source is None:
        raise ValueError("supply the locked Forge Config API Port jar via EARTH_FABRIC_CONFIG_PORT_JAR")
    staged = {}
    with zipfile.ZipFile(source) as archive:
        for entry, expected in lock["nested"].items():
            data = archive.read(entry)
            name = Path(entry).name
            if hashlib.sha256(data).hexdigest() != expected:
                raise ValueError(f"wrong embedded config library: {entry}")
            with (mods / name).open("xb") as stream:
                stream.write(data)
            staged[name] = expected
    return staged


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("checkout", type=Path)
    p.add_argument("loader", choices=("fabric", "neoforge"))
    p.add_argument("gradle", help="installed Gradle executable")
    p.add_argument("cache", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--warm", action="store_true", help="allow the initial Terrarium fetch")
    p.add_argument("--restart-from", type=Path, help="previous capture directory")
    p.add_argument("--live-carrier-pin", choices=("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1"))
    p.add_argument("--only-pin", choices=("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1"),
                   help="run this pin in its own fresh world and JVM")
    p.add_argument("--seed-constructors", action="store_true", help="fix unseeded entity and Regions Unexplored pine/larch constructor inputs")
    p.add_argument("--current-data", action="store_true",
                   help="use the current Earth preset, generator settings and normal dataset cache layout")
    p.add_argument("--normal-overworld", action="store_true",
                   help="exercise the Earth dimension alongside a vanilla noise overworld")
    p.add_argument("--water-witnesses-only", action="store_true",
                   help="capture the locked coastal and glacial sites as a separate current-data panel")
    p.add_argument("--generation-pack", choices=("bop", "regions", "regions-mythic", "stock"), default="bop")
    p.add_argument("--generation-mods", type=Path,
                   help="directory containing the checksummed generation jars for this loader")
    p.add_argument("--cache-manifest", type=Path,
                   help="explicit cache-sha256.json for the selected panel (required for current-data)")
    args = p.parse_args()
    if args.water_witnesses_only and (not args.current_data or args.only_pin not in ("web-mercator-v1", "bte-dymaxion-v1")):
        p.error("--water-witnesses-only requires --current-data and an Earth --only-pin")
    if args.current_data and args.generation_pack != "stock" and not args.generation_mods:
        p.error("--current-data needs --generation-mods")
    if args.generation_pack == "stock" and args.generation_mods:
        p.error("the stock generation panel has no additional jars")
    if args.normal_overworld and not args.current_data:
        p.error("--normal-overworld requires --current-data")
    if args.generation_mods and not args.current_data:
        p.error("generation mods belong to the current-data panel")
    if args.only_pin and args.live_carrier_pin and args.only_pin != args.live_carrier_pin:
        p.error("--only-pin and --live-carrier-pin differ")
    if args.live_carrier_pin and not args.restart_from:
        p.error("--live-carrier-pin needs --restart-from")
    source_run = validated(args.restart_from)["run"] if args.restart_from else None
    if not args.warm and not args.cache.is_dir():
        p.error("offline cache is missing")
    expected_cache = None
    if not args.warm:
        if args.cache_manifest:
            expected_cache = json.loads(args.cache_manifest.read_text())
        elif args.current_data:
            p.error("offline current-data runs need the warmup --cache-manifest")
        else:
            lock = Path(__file__).resolve().parents[1] / "corpus/terrarium.sha256"
            expected_cache = {name: sha for sha, name in
                              (line.split("  ", 1) for line in lock.read_text().splitlines())}
        if not expected_cache or hashes(args.cache) != expected_cache:
            raise ValueError("dataset cache differs from frozen inputs")
    root = args.output.resolve()
    root.mkdir(mode=0o700, parents=True, exist_ok=False)
    game = root / "server"
    capture = root / "capture"
    game.mkdir()
    capture.mkdir()
    server_config = Path(__file__).with_name("server.properties")
    shutil.copyfile(server_config, game / "server.properties")
    (game / "eula.txt").write_text("eula=true\n")
    pin = game / "world/dimensions/earthplatform/cubic/generator.properties"
    pin.parent.mkdir(parents=True)
    pin.write_text("generator=highlands-v1\n")
    env = os.environ.copy()
    for setting in ("EARTH_FAULT_OUTPUT", "EARTH_FAULT_MODE", "EARTH_FAULT_KILL", "EARTH_BASELINE_CARRIER_PIN", "EARTH_BASELINE_ONLY_PIN"):
        env.pop(setting, None)
    env.pop("EARTH_BASELINE_SEED_CONSTRUCTORS", None)
    env.pop("EARTH_BASELINE_ORE_NAMESPACE", None)
    if args.seed_constructors:
        env["EARTH_BASELINE_SEED_CONSTRUCTORS"] = "1"
    if args.only_pin:
        env["EARTH_BASELINE_ONLY_PIN"] = args.only_pin
    if args.live_carrier_pin:
        env["EARTH_BASELINE_CARRIER_PIN"] = args.live_carrier_pin
        carrier = args.restart_from / args.live_carrier_pin / "post-simulation/dimension"
        for folder in ("region", "entities"):
            shutil.copytree(carrier / folder, pin.parent / folder)
    env.pop("EARTH_BASELINE_CURRENT_DATA", None)
    mod_hashes = {}
    env.pop("EARTH_BASELINE_BIOME_NAMESPACE", None)
    if args.generation_mods:
        namespace, manifest = {"bop": ("biomesoplenty", "generation-mods.json"),
                               "regions-mythic": ("regions_unexplored", "regions-mythic-mods.json"),
                               "regions": ("regions_unexplored", "regions-generation-mods.json")}[args.generation_pack]
        env["EARTH_BASELINE_BIOME_NAMESPACE"] = namespace
        env["EARTH_BASELINE_ORE_NAMESPACE"] = "mythicupgrades" if args.generation_pack == "regions-mythic" else "galosphere"
        lock = Path(__file__).resolve().parents[1] / "corpus" / manifest
        (game / "mods").mkdir()
        for artifact in json.loads(lock.read_text())[args.loader]:
            jar = args.generation_mods / artifact["name"]
            if digest(jar) != artifact["sha256"]:
                raise ValueError(f"wrong generation mod checksum: {jar}")
            shutil.copyfile(jar, game / "mods" / jar.name)
            mod_hashes[jar.name] = artifact["sha256"]
        if args.loader == "fabric" and args.generation_pack in ("regions", "regions-mythic"):
            mod_hashes.update(stage_fabric_config_libraries(game / "mods"))
    env.pop("EARTH_BASELINE_WATER_SITES", None)
    env.pop("EARTH_BASELINE_WATER_ONLY", None)
    if args.current_data:
        water_sites = Path(__file__).resolve().parents[1] / "corpus/current/water-sites.json"
        env["EARTH_BASELINE_WATER_SITES"] = str(water_sites)
        if args.water_witnesses_only:
            env["EARTH_BASELINE_WATER_ONLY"] = "1"
        env["EARTH_BASELINE_CURRENT_DATA"] = "1"
        args.cache.mkdir(parents=True, exist_ok=True)
        cache_link = game / "earthplatform/cache"
        cache_link.parent.mkdir()
        cache_link.symlink_to(args.cache.resolve(), target_is_directory=True)
        props = game / "server.properties"
        settings = props.read_text().replace("generate-structures=false", "generate-structures=true")
        overworld = "minecraft:normal" if args.normal_overworld else "earthplatform:earth"
        settings = settings.replace("level-type=minecraft:flat", "level-type=" + overworld)
        props.write_text("\n".join(line for line in settings.splitlines() if not line.startswith("generator-settings=")) + "\n")
    project = args.checkout / ("fabric" if args.loader == "fabric" else "minecraft")
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=project, text=True).strip()
    cmd = [args.gradle, "--max-workers=3", "--console=plain", "runServer",
           f"-PbaselineRun={game}", f"-PbaselineOutput={capture}",
           f"-PbaselineCache={args.cache.resolve()}", f"-PbaselineWarm={str(args.warm).lower()}"]
    if args.restart_from:
        cmd.append(f"-PbaselineSource={args.restart_from.resolve()}")
    java = Path(os.environ["JAVA_HOME"]) / "bin/java"
    version = subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True)
    inputs = {key: digest(Path(value)) for key, value in os.environ.items()
              if key.startswith(("EARTH_INSTALLED_", "EARTH_BUG_COURIER"))}
    sources = probe_sources()
    installed = {name: digest(args.checkout / name) for name in sources}
    if env.get("EARTH_PROBE_CLASSES"):
        installed.update({"classes/" + k: v for k, v in hashes(Path(env["EARTH_PROBE_CLASSES"])).items()})
    launcher = shutil.which(args.gradle)
    if not launcher:
        raise ValueError("cannot resolve the capture launcher")
    (root / "invocation.json").write_text(json.dumps(dict(head=head, loader=args.loader, jvm=version,
        cmd=cmd, inputs=inputs, probe=installed[sources[0]], instrumentation=installed,
        launcher=digest(Path(launcher)), sourceRun=source_run, warm=args.warm, settings=digest(game / "server.properties"),
        seedConstructors=args.seed_constructors, currentData=args.current_data, normalOverworld=args.normal_overworld, onlyPin=args.only_pin, waterPanel=args.water_witnesses_only, generationPack=args.generation_pack if args.current_data else None, generationMods=mod_hashes, liveCarrierPin=args.live_carrier_pin), indent=2))
    with (root / "runtime.log").open("w") as log:
        subprocess.run(cmd, cwd=project, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
    # A replay launcher may stage an actual class/resource image instead of invoking Gradle.
    binary = game / "binary"
    if binary.is_dir():
        invocation = root / "invocation.json"
        runtime = json.loads(invocation.read_text())
        for tree in ("classes", "resources"):
            for key, value in hashes(binary / tree).items():
                runtime["instrumentation"][f"image/{tree}/{key}"] = value
        invocation.write_text(json.dumps(runtime, indent=2))
    if not (capture / "COMPLETE").is_file():
        raise RuntimeError("server exited without completing the capture")
    if args.only_pin and {p.name for p in capture.iterdir() if p.is_dir()} != {args.only_pin}:
        (capture / "COMPLETE").unlink()
        raise RuntimeError("probe did not isolate the selected pin")
    if args.current_data or expected_cache is not None:
        actual_cache = hashes(args.cache)
        if not actual_cache or (expected_cache is not None and actual_cache != expected_cache):
            (capture / "COMPLETE").unlink()
            raise ValueError("empty or changed current dataset cache")
        (root / "cache-sha256.json").write_text(json.dumps(actual_cache, sort_keys=True, indent=2) + "\n")

    if not args.warm:
        issue(root)


if __name__ == "__main__":
    main()

"""Run one old-engine capture in a fresh server, with the installed probe."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from inventory import digest


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("checkout", type=Path)
    p.add_argument("loader", choices=("fabric", "neoforge"))
    p.add_argument("gradle", help="installed Gradle executable")
    p.add_argument("cache", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--warm", action="store_true", help="allow the initial Terrarium fetch")
    p.add_argument("--restart-from", type=Path, help="previous capture directory")
    args = p.parse_args()
    if args.restart_from and not (args.restart_from / "COMPLETE").is_file():
        p.error("--restart-from needs a completed capture")
    if not args.warm and not args.cache.is_dir():
        p.error("offline cache is missing")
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
    project = args.checkout / ("fabric" if args.loader == "fabric" else "minecraft")
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=project, text=True).strip()
    cmd = [args.gradle, "--no-daemon", "--console=plain", "runServer",
           f"-PbaselineRun={game}", f"-PbaselineOutput={capture}",
           f"-PbaselineCache={args.cache.resolve()}", f"-PbaselineWarm={str(args.warm).lower()}"]
    if args.restart_from:
        cmd.append(f"-PbaselineSource={args.restart_from.resolve()}")
    java = Path(os.environ["JAVA_HOME"]) / "bin/java"
    version = subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True)
    inputs = {key: digest(Path(value)) for key, value in os.environ.items()
              if key.startswith(("EARTH_INSTALLED_", "EARTH_BUG_COURIER")) and Path(value).is_file()}
    probe = args.checkout / "minecraft/src/main/java/io/earthplatform/minecraft/diagnostics/FrozenCorpus.java"
    (root / "invocation.json").write_text(json.dumps(dict(head=head, loader=args.loader, jvm=version,
        cmd=cmd, inputs=inputs, probe=digest(probe), settings=digest(server_config)), indent=2))
    with (root / "runtime.log").open("w") as log:
        subprocess.run(cmd, cwd=project, stdout=log, stderr=subprocess.STDOUT, check=True)
    if not (capture / "COMPLETE").is_file():
        raise RuntimeError("server exited without completing the capture")


if __name__ == "__main__":
    main()

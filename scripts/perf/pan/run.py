"""Run the same Yosemite pan twice on an agent-generated, stopped historical world."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time


HERE = Path(__file__).resolve().parent
PIN = "web-mercator-v1"
LOCK = HERE.parents[1] / "worldgate/corpus/terrarium.sha256"
sys.path.insert(0, str(HERE.parents[1] / "worldgate"))
from inventory import digest, hashes


def install(checkout):
    if not (checkout / ".git").is_file():
        raise ValueError("use a linked worktree")
    if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=checkout, text=True).strip() != "1dbf1ef5a4efd37ae1429be046d110f8cce2e802":
        raise ValueError("use a fresh worktree at 1dbf1ef5")
    subprocess.run(["git", "apply", "--check", HERE / "capture.patch"], cwd=checkout, check=True)
    target = checkout / "minecraft/src/main/java/io/earthplatform/minecraft/cubic/client/PanCapture.java"
    if target.exists():
        raise FileExistsError(target)
    subprocess.run(["git", "apply", HERE / "capture.patch"], cwd=checkout, check=True)
    shutil.copyfile(HERE / "PanCapture.java", target)


def pair(args):
    source = args.source_run.resolve()
    receipt = json.loads((source / "invocation.json").read_text())
    if (not (source / "capture/COMPLETE").is_file() or (receipt.get("onlyPin") or receipt.get("liveCarrierPin")) != PIN
            or receipt.get("currentData") or receipt.get("warm")):
        raise ValueError("expected a stopped, single-pin historical Mercator probe run")
    fixture = source / "capture" / PIN
    panel = json.loads((fixture / "coordinates.json").read_text())
    if panel["seed"] != 339088 or panel["pin"] != PIN:
        raise ValueError("source has a different seed or projection")
    expected = {name: value for value, name in
                (line.split("  ", 1) for line in LOCK.read_text().splitlines())}
    if hashes(args.cache) != expected:
        raise ValueError("Terrarium cache differs from the historical corpus")
    world = source / "server/world"
    if not (world / "level.dat").is_file():
        raise ValueError("source run has no stopped world")
    args.output.mkdir(mode=0o700, parents=True, exist_ok=False)
    for member in ("a", "b"):
        out = args.output.resolve() / member
        game = out / "client"
        (game / "saves").mkdir(parents=True)
        shutil.copytree(world, game / "saves/Panel")
        shutil.copytree(args.cache, game / "earthplatform/cache/terrarium-v1")
        (game / "options.txt").write_text(
            "version:3955\nfullscreen:false\npauseOnLostFocus:false\nskipMultiplayerWarning:true\n"
            "onboardAccessibility:false\nrenderDistance:6\nsimulationDistance:5\nenableVsync:false\nmaxFps:120\n")
        cmd = [str(args.gradle.resolve()), "--offline", "--no-daemon", "--max-workers=2", "--console=plain",
               "runClient", "-PpanRun=" + str(game), "-PpanOut=" + str(out / "capture.json")]
        started = time.monotonic()
        (out / "invocation.json").write_text(json.dumps(dict(command=cmd, loadBefore=os.getloadavg(),
                source=str(source), seed=339088, pin=PIN, cacheManifestSHA256=digest(LOCK), shader="off", yaw=[0, 90], fov=[70, 30, 70]), indent=2))
        with (out / "gradle.log").open("x") as log:
            rc = subprocess.run(cmd, cwd=args.checkout / "minecraft", stdout=log, stderr=subprocess.STDOUT).returncode
        (out / "result.json").write_text(json.dumps(dict(exit=rc, loadAfter=os.getloadavg(),
                                                         elapsedSeconds=time.monotonic() - started), indent=2))
        if rc or json.loads((out / "capture.json").read_text())["phase"] != "complete":
            raise RuntimeError(f"incomplete client capture in {out}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("install").add_argument("checkout", type=Path)
    run = sub.add_parser("pair")
    for name in ("checkout", "gradle", "source_run", "cache", "output"):
        run.add_argument(name, type=Path)
    args = parser.parse_args()
    if args.action == "install":
        install(args.checkout)
    else:
        pair(args)

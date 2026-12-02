"""Generate, edit, back up and reopen an agent-made world on a dedicated loader."""
import argparse
import json
import os
from pathlib import Path
import secrets
import gzip
import shutil
import socket
import struct
import subprocess
import time

from inventory import digest, hashes, inventory, verified_copy
from nbt import field, items, parse


def recv(sock, size):
    data = bytearray()
    while len(data) < size:
        block = sock.recv(size - len(data))
        if not block:
            raise ConnectionError("RCON connection closed")
        data.extend(block)
    return bytes(data)


class Console:
    def __init__(self, port, password):
        self.socket = socket.create_connection(("127.0.0.1", port), timeout=30)
        self.request(3, password)

    def request(self, kind, message):
        packet = struct.pack("<ii", 17, kind) + message.encode() + b"\0\0"
        self.socket.sendall(struct.pack("<i", len(packet)) + packet)
        size, = struct.unpack("<i", recv(self.socket, 4))
        response = recv(self.socket, size)
        if struct.unpack("<i", response[:4])[0] != 17:
            raise ValueError("RCON authentication failed")
        return response[8:-2].decode()

    def command(self, command):
        answer = self.request(2, command)
        print(command, answer, flush=True)
        return answer


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def boot(args, directory, restored):
    if args.test_mod_dir:
        lock = json.loads((Path(__file__).parent / "corpus/played-mods.json").read_text())[args.loader]
        jar = args.test_mod_dir / lock["file"]
        if digest(jar) != lock["sha256"]:
            raise ValueError(f"unexpected test mod checksum: {jar.name}")
        mods = directory / "mods"
        mods.mkdir(exist_ok=True)
        shutil.copy2(jar, mods / jar.name)
    password = secrets.token_hex(24)
    rcon = port()
    props = directory / "server.properties"
    props.write_text(f"server-ip=127.0.0.1\nserver-port=0\nenable-rcon=true\nrcon.port={rcon}\n"
                     f"rcon.password={password}\nonline-mode=false\nlevel-name=world\nlevel-seed=339088\n"
                     "view-distance=2\nsimulation-distance=2\nlevel-type=earthplatform:earth\n")
    (directory / "eula.txt").write_text("eula=true\n")
    init = directory / "working-directory.gradle"
    init.write_text("""allprojects {
    afterEvaluate {
        def directory = System.getenv('WORLDGATE_DEDICATED_DIR')
        if (extensions.findByName('neoForge')) {
            neoForge.runs.server.gameDirectory = file(directory)
        }
        if (extensions.findByName('loom')) {
            loom.runs.server.runDir = project.relativePath(file(directory))
        }
    }
}
""")
    env = dict(os.environ, WORLDGATE_DEDICATED_DIR=str(directory))
    project = args.checkout / ("minecraft" if args.loader == "neoforge" else "fabric")
    with (directory / "server-launch.log").open("wb") as log:
        proc = subprocess.Popen([args.gradle, "--offline", "--console=plain", "--max-workers=3",
                                 "-I", str(init), "runServer"], cwd=project, env=env, stdout=log,
                                stderr=subprocess.STDOUT)
        deadline = time.monotonic() + 1800
        console = None
        try:
            while time.monotonic() < deadline:
                if proc.poll() is not None:
                    raise RuntimeError(f"server exited {proc.returncode}, see {log.name}")
                try:
                    console = Console(rcon, password)
                    break
                except OSError:
                    time.sleep(1)
            if not console:
                raise TimeoutError(f"server never ready, see {log.name}")
            at = "execute in earthplatform:cubic positioned -8 1600 -8 run "
            if not restored:
                console.command(at + "forceload add ~ ~")
            for _ in range(180):
                if not restored:
                    console.command(at + "setblock ~ ~ ~ minecraft:chest")
                    console.command(at + "item replace block ~ ~ ~ container.4 with "
                                    "minecraft:diamond[minecraft:custom_data={worldgate:1b}] 11")
                result = console.command(at + "data get block ~ ~ ~ Items[{Slot:4b}]")
                if all(part in result for part in ("minecraft:diamond", "worldgate: 1b", "count: 11", "Slot: 4b")):
                    break
                time.sleep(1)
            else:
                raise AssertionError("chest/slot/components failed verification")
            if args.test_mod_dir:
                if not restored:
                    console.command(at + "setblock ~1 ~ ~ computercraft:disk_drive")
                    console.command(at + "item replace block ~1 ~ ~ container.0 with "
                                    "minecraft:music_disc_cat[minecraft:custom_data={drive_test:1b}]")
                drive = console.command(at + "data get block ~1 ~ ~")
                if not all(term in drive for term in ("computercraft:disk_drive", "music_disc_cat", "drive_test")):
                    raise AssertionError("modded disk drive, item or custom component missing")
            tick_stats = console.command("tick query")
            (directory / "tick-query.json").write_text(json.dumps({
                "tick_query": tick_stats, "load_averages": os.getloadavg(),
                "loader": args.loader, "restored": restored
            }, indent=2))
            console.socket.settimeout(300)
            console.command("save-all flush")
        finally:
            if console:
                try:
                    console.command("stop")
                except ConnectionError:
                    pass
                console.socket.close()
            if proc.poll() is None and not console:
                proc.terminate()
            proc.wait(timeout=120)
        if proc.returncode:
            raise RuntimeError(f"server exited {proc.returncode}")
    # Remove the ephemeral management password from evidence.
    lines = props.read_text().splitlines()
    props.write_text("\n".join(line for line in lines if not line.startswith("rcon.password="))+"\n")


def add_legacy_region(world, donor):
    """Add an untouched old-engine tick fixture to the stopped generated world."""
    cubes = field(parse(gzip.decompress(donor.read_bytes())), "cubes", 10)
    totals = {lane: sum(len(items(cube.value, lane, 10)) for cube in cubes.values()
                        if lane in cube.value) for lane in ("block_ticks", "fluid_ticks")}
    if not all(totals.values()):
        raise ValueError("fixture must contain pending legacy block and fluid ticks")
    target = world / "dimensions/earthplatform/cubic/cubes" / donor.name
    with target.open("xb") as output, donor.open("rb") as source:
        shutil.copyfileobj(source, output)
    print(f"Added stopped legacy fixture {donor.name}: {totals}", flush=True)


def restore_drill(args, world):
    if args.legacy_region:
        add_legacy_region(world, args.legacy_region)
    expected = hashes(world)
    (args.output / "hashes.json").write_text(json.dumps(expected, indent=2, sort_keys=True))
    verified_copy(world, args.output / "backup", expected)
    restore = args.output / "restore"
    restore.mkdir()
    verified_copy(args.output / "backup", restore / "world", expected)
    for label, path in (("before", world), ("restored", restore / "world")):
        with (args.output / f"{label}.jsonl").open("x") as stream:
            for entry in inventory(path):
                print(json.dumps(entry, sort_keys=True, separators=(",", ":")), file=stream)
            print('{"complete":true}', file=stream)
    if hashes(world) != hashes(restore / "world"):
        raise RuntimeError("restored tree changed before boot")
    boot(args, restore, True)
    print("Restored chest, quantity and component verified after a fresh JVM boot.", flush=True)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("loader", choices=("neoforge", "fabric"))
    p.add_argument("checkout", type=Path)
    p.add_argument("gradle")
    p.add_argument("output", type=Path)
    p.add_argument("--test-mod-dir", type=Path, help="directory with the pinned CC: Tweaked mod")
    p.add_argument("--legacy-region", type=Path, help="nonoverlapping old-engine fixture region")
    args = p.parse_args()
    args.output = args.output.resolve()
    args.output.mkdir(mode=0o700, parents=True, exist_ok=False)
    original = args.output / "original"
    world = original / "world"
    pin = world / "dimensions/earthplatform/cubic/generator.properties"
    pin.parent.mkdir(parents=True)
    pin.write_text("generator=highlands-v1\n")
    boot(args, original, False)
    restore_drill(args, world)


if __name__ == "__main__":
    main()

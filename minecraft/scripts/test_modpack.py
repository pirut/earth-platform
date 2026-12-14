"""Offline regression checks for the release pack CLI.

Run with: python3 -m unittest discover -s minecraft/scripts -p 'test_*.py'
"""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile


class ModpackTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.jars = {}
        for loader in ("neoforge", "fabric"):
            jar = self.root / f"earthplatform-{loader}.jar"
            jar.write_bytes(f"fixture-{loader}".encode())
            self.jars[loader] = jar
        self.build()

    def build(self):
        subprocess.run([sys.executable, str(Path(__file__).with_name("modpack.py")),
                        "test-version", str(self.jars["neoforge"]),
                        str(self.jars["fabric"]), str(self.root), "test-suffix"],
                       check=True, capture_output=True, text=True)

    def pack_path(self, loader):
        return self.root / f"earth-platform-{loader}-test-suffix.mrpack"

    def index(self, loader):
        with zipfile.ZipFile(self.pack_path(loader)) as pack:
            return json.loads(pack.read("modrinth.index.json"))

    def test_fabric_runtime_dependencies(self):
        index = self.index("fabric")
        self.assertEqual(index["dependencies"],
                         {"minecraft": "1.21.1", "fabric-loader": "0.19.5"})
        files = {entry["path"]: entry for entry in index["files"]}
        self.assertEqual(set(files), {
            "mods/ForgeConfigAPIPort-v21.1.6-1.21.1-Fabric.jar",
            "mods/fabric-api-0.116.18+1.21.1.jar",
            "mods/sodium-fabric-0.8.13+mc1.21.1.jar",
            "mods/iris-fabric-1.8.14-beta.1+mc1.21.1.jar",
            "shaderpacks/photon_v1.3b.zip",
        })
        config = files["mods/ForgeConfigAPIPort-v21.1.6-1.21.1-Fabric.jar"]
        self.assertEqual(config["downloads"], [
            "https://cdn.modrinth.com/data/ohNO6lps/versions/N5qzq0XV/ForgeConfigAPIPort-v21.1.6-1.21.1-Fabric.jar"])
        self.assertEqual(config["fileSize"], 633065)
        self.assertEqual(config["hashes"], {
            "sha1": "18bf1f21cd2db6dcd4e42db85eae54e2a49a48ee",
            "sha512": "cd9296e78ba969f7aed6e3692aa25eb61c102c79c55ca5f9592576bacaa26feab5d5d48fa30cf07ca852e0f1d42afc4d4558feff69a67b225183d2bc15898cf9",
        })

    def test_neoforge_dependencies(self):
        index = self.index("neoforge")
        self.assertEqual(index["dependencies"],
                         {"minecraft": "1.21.1", "neoforge": "21.1.259"})
        self.assertEqual({entry["path"] for entry in index["files"]}, {
            "mods/sodium-neoforge-0.8.13+mc1.21.1.jar",
            "mods/iris-neoforge-1.8.14-beta.1+mc1.21.1.jar",
            "shaderpacks/photon_v1.3b.zip",
        })

    def test_overrides_and_reproducibility(self):
        originals = {loader: self.pack_path(loader).read_bytes() for loader in self.jars}
        self.build()
        for loader, jar in self.jars.items():
            with self.subTest(loader=loader):
                self.assertEqual(self.pack_path(loader).read_bytes(), originals[loader])
                with zipfile.ZipFile(self.pack_path(loader)) as pack:
                    self.assertEqual(set(pack.namelist()), {
                        "modrinth.index.json", "overrides/config/iris.properties",
                        "overrides/mods/" + jar.name,
                    })
                    self.assertEqual(pack.read("overrides/mods/" + jar.name), jar.read_bytes())
                    self.assertEqual(pack.read("overrides/config/iris.properties"),
                                     b"enableShaders=true\nshaderPack=photon_v1.3b.zip\n")
                    self.assertEqual(self.index(loader)["versionId"], "test-version")


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Makes the one-click install packs: a Modrinth pack (.mrpack) for Forge and one for Fabric.

usage: modpack.py <version> <forge jar> <fabric jar> <out dir> [name suffix]

A launcher that opens .mrpack files (Modrinth App, Prism Launcher, ATLauncher and others) sets up
Minecraft 1.20.1, the mod loader, Earth Platform, Embeddium and Oculus (Forge) or Sodium and Iris
(Fabric), and the Photon shader pack from one file, with Photon switched on. The Earth Platform jar
rides inside the pack; the other mods and the shader pack are not copied: the pack names each one's
own download on Modrinth, with its size and checksums, and the launcher fetches it from there. They
are the versions the release is built and tested against (see .github/workflows/release.yml). The
Forge jar runs on NeoForge 1.20.1 too, but the pack installs Forge, the loader most 1.20.1 launchers
offer. A pack can't set how much memory the game gets: that stays a launcher setting (about 6 GB
with shaders).
"""
import json, pathlib, sys, zipfile

MINECRAFT = "1.20.1"
FORGE = "47.4.29"
FABRIC_LOADER = "0.16.14"

def pin(path, url, size, sha1, sha512):
    return {"path": path, "hashes": {"sha1": sha1, "sha512": sha512}, "env": {"client": "required", "server": "unsupported"},
            "downloads": [url], "fileSize": size}

PHOTON = pin("shaderpacks/photon_v1.3b.zip", "https://cdn.modrinth.com/data/lLqFfGNs/versions/gUv7fBPN/photon_v1.3b.zip", 3800987,
             "d975d25c9686de5f10e8b86c8518613cdf3f040a",
             "40bcbac9c656f2965f543e4b35cd0698723b2db8b67662f1b53c14223cfbef7d60d7fbf0176f73fcadd0d1e19ba60d951ed77e9eece8c8df7dca4d2be6315309")

PACKS = {
    "forge": {"loader": {"forge": FORGE}, "shader_config": "oculus.properties", "files": [
        pin("mods/embeddium-0.3.31+mc1.20.1.jar",
            "https://cdn.modrinth.com/data/sk9rgfiA/versions/UTbfe5d1/embeddium-0.3.31%2Bmc1.20.1.jar", 1320675,
            "bb2fa8f3e493af16af9160d049f96c614a1faf2f",
            "ffbf2da4685260a4d5c14c621708bd20722563f084f042d3dfb0a7b87f048e39299648c854a93939129da0d23a15a91ec628560d601e76074b08e275f6e132e9"),
        pin("mods/oculus-mc1.20.1-1.8.0.jar",
            "https://cdn.modrinth.com/data/GchcoXML/versions/iQ1SwGc3/oculus-mc1.20.1-1.8.0.jar", 2851119,
            "984f774e71790deaec674c7587bd24e0711871b2",
            "1bb4ac77400d6684347988ed298a692c2cb15cf7923693607eb8739b171a20fef7412259e9e157111d9ce21779badab386029956f7d2283a9e611722a373e9d5"),
        PHOTON]},
    "fabric": {"loader": {"fabric-loader": FABRIC_LOADER}, "shader_config": "iris.properties", "files": [
        pin("mods/fabric-api-0.92.12+1.20.1.jar",
            "https://cdn.modrinth.com/data/P7dR8mSH/versions/rvI2dfzR/fabric-api-0.92.12%2B1.20.1.jar", 2137232,
            "3e9cdd3e2f827ca9a259df9eb8e31949437b6bd4",
            "de9da2344043b3e9ef9fb7dbfff5f2577b06000c4f73f2a37959a80123141169084cece19133bd299b45feaaa4648bdaca2ea085684888cc8c55cc9134a477ca"),
        pin("mods/sodium-fabric-0.5.13+mc1.20.1.jar",
            "https://cdn.modrinth.com/data/AANobbMI/versions/OihdIimA/sodium-fabric-0.5.13%2Bmc1.20.1.jar", 971552,
            "bcdbf37d9494e405cba210d7a80ed58e756297b5",
            "81c64f9c2d3402dfa43ee54d8f5a054f5243bfb08984e3addcab9fe885073c79c43c1c8c41e8f30b625d26a656f82a8e5f370bbbbf222ff1c08f4b324edb7ea4"),
        pin("mods/iris-1.7.6+mc1.20.1.jar",
            "https://cdn.modrinth.com/data/YL57xq9U/versions/s5eFLITc/iris-1.7.6%2Bmc1.20.1.jar", 2726899,
            "880c0b9ce38bb4997645793407c1801df83f4233",
            "f1337b0441c31269bd3bfcb28647d521326a83e73128c1ac8d065615f8a5a4ca1e8c96a468b356584236ece5b164ec8d8a52b1878064f4e391ecf4f32885e301"),
        PHOTON]},
}

# Oculus (Forge) and Iris (Fabric) start with Photon on; Oculus reads oculus.properties, Iris
# iris.properties. Nothing else is preset: the player's own options stay theirs.
SHADERS = "enableShaders=true\nshaderPack=photon_v1.3b.zip\n"

def main():
    version, jars, out = sys.argv[1], {"forge": sys.argv[2], "fabric": sys.argv[3]}, pathlib.Path(sys.argv[4])
    suffix = sys.argv[5] if len(sys.argv) > 5 else version
    out.mkdir(parents=True, exist_ok=True)
    for loader, pack in PACKS.items():
        index = {"formatVersion": 1, "game": "minecraft", "versionId": version,
                 "name": "Earth Platform", "summary": "The real Earth in Minecraft 1.20.1, with Embeddium and Oculus (Forge) or Sodium and Iris (Fabric) and the Photon shader pack set up.",
                 "files": pack["files"], "dependencies": {"minecraft": MINECRAFT, **pack["loader"]}}
        target = out / f"earth-platform-{loader}-{suffix}.mrpack"
        with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as zip:
            # Fixed dates, so the same inputs give the same file.
            def add(name, data):
                zip.writestr(zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)), data, zipfile.ZIP_DEFLATED)
            add("modrinth.index.json", json.dumps(index, indent=2))
            add("overrides/config/" + pack["shader_config"], SHADERS)
            jar = pathlib.Path(jars[loader])
            add("overrides/mods/" + jar.name, jar.read_bytes())
        print(f"{target} {target.stat().st_size} bytes")

if __name__ == "__main__":
    main()

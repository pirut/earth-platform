"""Install row 1A instrumentation in an explicit, disposable old-engine worktree."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True).strip()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("worktree", type=Path)
    args = p.parse_args()
    root = args.worktree.resolve()
    if not (root / ".git").is_file():
        raise ValueError("expected a linked worktree")
    if git(root, "rev-parse", "HEAD") != git(root, "rev-parse", "1dbf1ef5^{commit}"):
        raise ValueError("expected old Earth 1dbf1ef5")
    if git(root, "status", "--porcelain"):
        raise ValueError("expected a clean disposable worktree")
    here = Path(__file__).resolve().parent
    target = root / "minecraft/src/main/java/io/earthplatform/minecraft/diagnostics/FrozenCorpus.java"
    patch = here / "loader-hooks.patch"
    git(root, "apply", "--check", str(patch))
    git(root, "apply", str(patch))
    shutil.copyfile(here / "FrozenCorpus.java", target)
    shutil.copyfile(here / "CorpusRandom.java", target.with_name("CorpusRandom.java"))
    shutil.copyfile(here / "SnapshotCube.java", target.parents[1] / "cubic/SnapshotCube.java")
    faults = here.parent / "faults"
    shutil.copyfile(faults / "FaultCorpus.java", target.with_name("FaultCorpus.java"))
    mixin = "WorldGateRegionWriteMixin"
    shutil.copyfile(faults / (mixin + ".java"), target.parents[1] / "cubic/mixin" / (mixin + ".java"))
    config = root / "minecraft/src/main/resources/earthplatform.cubic.mixins.json"
    settings = json.loads(config.read_text())
    settings["mixins"].append(mixin)
    for name in ("CorpusEntityRandomMixin", "CorpusTreeRandomMixin"):
        shutil.copyfile(here / (name + ".java"), target.parents[1] / "cubic/mixin" / (name + ".java"))
        settings["mixins"].append(name)
    config.write_text(json.dumps(settings, indent=2) + "\n")
    test_package = root / "minecraft/src/test/java/io/earthplatform/minecraft/cubic"
    for test in (faults / "tests").glob("*.java"):
        shutil.copyfile(test, test_package / test.name)


if __name__ == "__main__":
    main()

"""Add both benchmark methods to a disposable old-engine server with the row 1A probe."""
import argparse
from pathlib import Path
import shutil
import subprocess


def install(root):
    root = root.resolve()
    rev = subprocess.check_output(["git", "-C", root, "rev-parse", "HEAD"], text=True).strip()
    if not (root / ".git").is_file() or rev != "1dbf1ef5a4efd37ae1429be046d110f8cce2e802":
        raise ValueError("expected a linked 1dbf1ef5 worktree")
    here = Path(__file__).resolve().parent
    src = root / "minecraft/src/main/java/io/earthplatform/minecraft"
    probe = src / "diagnostics/FrozenCorpus.java"
    hook = "        if (FaultCorpus.active()) {"
    original = probe.read_text()
    if original.count(hook) != 1 or "ServerBench.run(" in original:
        raise ValueError("install worldgate/probe/install.py once before installing this bench")
    dest = src / "cubic"
    for name in ("CubicBench.java", "FirstVisitBench.java", "ServerBench.java"):
        if (dest / name).exists():
            raise FileExistsError(dest / name)
    for name in ("CubicBench.java", "FirstVisitBench.java"):
        # The last benches that compile against this old engine; later ones use newer engine methods.
        source = subprocess.check_output(["git", "-C", here, "show",
                "9b3dc591:minecraft/src/test/java/io/earthplatform/minecraft/cubic/" + name], encoding="utf-8")
        # Standalone servers have no JUnit. Retain the complete method bodies,
        # including the PR's percentile reporting, while removing test discovery.
        lines = [s for s in source.splitlines() if not s.strip().startswith(
            ("import org.junit.", "@Test", "@EnabledIfEnvironmentVariable"))]
        (dest / name).write_text("\n".join(lines) + "\n")
    shutil.copyfile(here / "ServerBench.java", dest / "ServerBench.java")
    probe.write_text(original.replace(hook, """        String benchmark = System.getenv("EARTH_SERVER_BENCH");
        if (driving() && benchmark != null) {
            ServerBench.run(server, Path.of(System.getProperty("earthplatform.baseline.output")), benchmark);
            return;
        }
""" + hook))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path)
    install(parser.parse_args().checkout)

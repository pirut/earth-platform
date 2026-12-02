#!/usr/bin/env python3
"""Refresh the in-game Credits list (assets/earthplatform/credits/credits.json).

The Credits screen in the mod's config shows three lists:

1. Data and software: every section of CREDITS.md (the agencies whose data builds the world, and
   the projects whose ideas the engine follows), with its "Thank you" line.
2. Issue reporters: every GitHub user who opened an issue in this repository.
3. Code contributors: every author of a merged pull request, plus the people named under
   "## Contributors" in CREDITS.md (work that landed by hand rather than through a GitHub merge).

Bots and the repository owner (the mod's author, credited as the author everywhere else) are left
out of lists 2 and 3. The release workflow runs this script just before it builds, so every
release carries the current lists; the checked-in file is what a build without network access
uses. Run it by hand with:

    GH_TOKEN=... python3 scripts/update_credits.py [--repo pirut/earth-platform]

With no token it tries `gh auth token`. With --offline it only rebuilds list 1 from CREDITS.md and
keeps the people already in the file. It never fails a build: if GitHub can't be reached it says
so and keeps the people already in the file.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CREDITS_MD = ROOT / "CREDITS.md"
OUT = ROOT / "minecraft/src/main/resources/assets/earthplatform/credits/credits.json"

# CREDITS.md sections that aren't a source to thank on the Credits screen.
SKIP_SECTIONS = {"contributors", "trademarks"}
# Sections from here on in CREDITS.md are software and ideas rather than data.
SOFTWARE_FROM = "software"


def plain(text: str) -> str:
    """Markdown to the plain text the game draws: links keep their words, emphasis and code marks go."""
    text = re.sub(r"!\[[^\]]*\]\([^)]*\)", "", text)
    text = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", text)
    text = re.sub(r"\*\*|__|`", "", text)
    text = re.sub(r"(?<!\w)\*(?!\s)([^*]+)(?<!\s)\*(?!\w)", r"\1", text)
    return re.sub(r"\s+", " ", text).strip()


def first_sentence(text: str) -> str:
    match = re.match(r"(.+?[.!?])(\s|$)", text)
    return match.group(1) if match else text


def sections(markdown: str):
    """(heading, paragraphs) for every '## ' section of CREDITS.md, in order."""
    out, heading, paragraphs, current = [], None, [], []
    for line in markdown.splitlines() + ["## end"]:
        if line.startswith("## "):
            if current:
                paragraphs.append(" ".join(current))
            if heading is not None:
                out.append((heading, paragraphs))
            heading, paragraphs, current = line[3:].strip(), [], []
        elif not line.strip():
            if current:
                paragraphs.append(" ".join(current))
            current = []
        elif heading is not None:
            current.append(line.strip())
    return out


def data_entries(markdown: str):
    """The Data and Software groups: a name and a one-line thank-you for each CREDITS.md section."""
    data, software, in_software = [], [], False
    for heading, paragraphs in sections(markdown):
        key = heading.lower()
        if key.startswith(SOFTWARE_FROM):
            in_software = True
        if key in SKIP_SECTIONS or key == "end":
            continue
        thanks = next((p for p in paragraphs if p.startswith("**Thank you**")), None)
        if thanks:
            line = plain(thanks)
        else:
            body = next((p for p in paragraphs if not p.startswith("**What it gives")), "")
            line = first_sentence(plain(body))
        name = plain(re.sub(r"\s*\((downloaded while you play|bundled)\)\s*$", "", heading))
        (software if in_software else data).append({"name": name, "thanks": line})
    return data, software


def hand_landed_contributors(markdown: str):
    """Names bolded at the start of a paragraph under '## Contributors' in CREDITS.md."""
    for heading, paragraphs in sections(markdown):
        if heading.lower() == "contributors":
            return [m.group(1) for p in paragraphs for m in [re.match(r"\*\*([^*]+)\*\*", p)] if m]
    return []


def token():
    for name in ("GH_TOKEN", "GITHUB_TOKEN"):
        if os.environ.get(name):
            return os.environ[name]
    try:
        return subprocess.run(["gh", "auth", "token"], capture_output=True, text=True, check=True).stdout.strip() or None
    except (OSError, subprocess.CalledProcessError):
        return None


def github_items(repo: str, auth):
    """Every issue and pull request in the repository (the issues endpoint returns both)."""
    items, page = [], 1
    while True:
        request = urllib.request.Request(
            f"https://api.github.com/repos/{repo}/issues?state=all&per_page=100&page={page}",
            headers={"Accept": "application/vnd.github+json", "User-Agent": "earth-platform-credits"})
        if auth:
            request.add_header("Authorization", f"Bearer {auth}")
        with urllib.request.urlopen(request, timeout=30) as response:
            batch = json.load(response)
        items.extend(batch)
        if len(batch) < 100:
            return items
        page += 1


def is_bot(user) -> bool:
    return user.get("type") == "Bot" or user.get("login", "").endswith("[bot]")


def people(items, owner: str, extra_contributors):
    reporters, contributors = set(), set(extra_contributors)
    for item in items:
        user = item.get("user") or {}
        login = user.get("login")
        if not login or is_bot(user) or login.lower() == owner.lower():
            continue
        pull = item.get("pull_request")
        if pull is None:
            reporters.add(login)
        elif pull.get("merged_at"):
            contributors.add(login)
    order = lambda names: sorted(names, key=lambda n: (n.lower(), n))
    return order(reporters), order(contributors)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "pirut/earth-platform"))
    parser.add_argument("--offline", action="store_true", help="don't ask GitHub; keep the people already in the file")
    parser.add_argument("--check", action="store_true", help="exit 1 if the data list in the file is out of date with CREDITS.md")
    args = parser.parse_args()

    markdown = CREDITS_MD.read_text(encoding="utf-8")
    data, software = data_entries(markdown)
    old = json.loads(OUT.read_text(encoding="utf-8")) if OUT.exists() else {}

    if args.check:
        stale = old.get("data") != data or old.get("software") != software
        if stale:
            print("credits.json is out of date with CREDITS.md: run python3 scripts/update_credits.py --offline", file=sys.stderr)
        return 1 if stale else 0

    reporters, contributors = old.get("issueReporters", []), old.get("contributors", [])
    if not args.offline:
        try:
            owner = args.repo.split("/")[0]
            reporters, contributors = people(github_items(args.repo, token()), owner, hand_landed_contributors(markdown))
        except (urllib.error.URLError, OSError, ValueError) as error:
            print(f"warning: GitHub could not be read ({error}); keeping the people already listed", file=sys.stderr)

    result = {
        "_comment": "Made by scripts/update_credits.py from CREDITS.md and the GitHub issue tracker. Don't edit by hand.",
        "data": data,
        "software": software,
        "issueReporters": reporters,
        "contributors": contributors,
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{OUT.relative_to(ROOT)}: {len(data)} data sources, {len(software)} software credits, "
          f"{len(reporters)} issue reporters, {len(contributors)} contributors")
    return 0


if __name__ == "__main__":
    sys.exit(main())

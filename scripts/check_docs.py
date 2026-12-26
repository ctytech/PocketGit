#!/usr/bin/env python3
"""Check the local links and heading anchors in PocketGit's documentation.

Run from anywhere: python3 scripts/check_docs.py

The documentation is what git tracks. Change records and plans are kept
locally and ignored, so a link is checked against the tracked files: one
that resolves only because of a local file is reported as broken, exactly
as it would be in a fresh clone. A new page has to be staged to be checked.
"""
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# Generated from the resolved dependencies; the license texts are not ours.
SKIPPED = {"THIRD_PARTY_NOTICES.md"}
LINK_RE = re.compile(r"!?\[[^\]]*\]\(([^)\s]+)(?:\s+\"[^\"]*\")?\)")


def git_paths(*args):
    """Paths listed by `git ls-files args`, relative to the root. None without git."""
    try:
        done = subprocess.run(["git", "ls-files", *args], cwd=ROOT, capture_output=True, text=True, check=False)
    except OSError:
        return None
    return [line for line in done.stdout.split("\n") if line] if done.returncode == 0 else None


def anchors(path: Path) -> set[str]:
    out = set()
    for line in path.read_text(encoding="utf-8").splitlines():
        m = re.match(r"^(#{1,6})\s+(.*?)\s*$", line)
        if not m:
            continue
        text = re.sub(r"\s+#+$", "", m.group(2)).strip().lower()
        text = re.sub(r"[^0-9a-z \-]", "", text).replace(" ", "-")
        out.add(text)
    return out


def main() -> int:
    tracked = git_paths()
    untracked = git_paths("--others", "--exclude-standard", "*.md")
    if untracked:
        print(f"NOTE not checked (untracked): {', '.join(untracked)}; stage them with git add")
    if tracked is None:
        docs = sorted(ROOT.glob("*.md")) + sorted((ROOT / "docs").glob("**/*.md"))
    else:
        docs = sorted(ROOT / name for name in tracked if name.endswith(".md"))
    bad = checked = 0
    for path in docs:
        if path.name in SKIPPED:
            continue
        text = path.read_text(encoding="utf-8")
        text = re.sub(r"```[\s\S]*?```", "", text)
        text = re.sub(r"`[^`\n]*`", "", text)
        for m in LINK_RE.finditer(text):
            target = m.group(1).strip("<>")
            if target.startswith(("http://", "https://", "mailto:", "#")):
                continue
            rel, _, fragment = target.partition("#")
            target_path = (path.parent / rel).resolve() if rel else path
            checked += 1
            if tracked is not None and target_path.is_relative_to(ROOT):
                # A directory is present when it holds a tracked file.
                name = target_path.relative_to(ROOT).as_posix()
                exists = name in tracked or any(f.startswith(name + "/") for f in tracked)
            else:
                exists = target_path.exists()
            if not exists:
                print(f"BROKEN {path.relative_to(ROOT)} -> {target}")
                bad += 1
            elif fragment and target_path.suffix == ".md" and fragment not in anchors(target_path):
                print(f"ANCHOR {path.relative_to(ROOT)} -> {target}")
                bad += 1
    print(f"{checked} local links checked, {bad} broken")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())

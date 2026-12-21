#!/usr/bin/env python3
"""Check relative Markdown links and heading anchors in PocketGit docs.

Run from anywhere: python3 scripts/check_docs.py
"""
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FILES = [ROOT / "README.md", ROOT / "CONTRIBUTING.md", ROOT / "SECURITY.md", ROOT / "CHANGELOG.md"]
FILES += sorted((ROOT / "docs").glob("**/*.md"))
LINK_RE = re.compile(r"!?\[[^\]]*\]\(([^)\s]+)(?:\s+\"[^\"]*\")?\)")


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
    bad = 0
    checked = 0
    for path in FILES:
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
            if not target_path.exists():
                print(f"BROKEN {path.relative_to(ROOT)} -> {target}")
                bad += 1
            elif fragment and target_path.suffix == ".md" and fragment not in anchors(target_path):
                print(f"ANCHOR {path.relative_to(ROOT)} -> {target}")
                bad += 1
    print(f"{checked} local links checked, {bad} broken")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())

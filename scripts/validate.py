#!/usr/bin/env python3
"""Check that every skill is well formed and that the marketplace lists it. Standard library only."""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
errors = []


def check(condition, message):
    if not condition:
        errors.append(message)


def check_skill(folder):
    skill = folder / "SKILL.md"
    label = skill.relative_to(ROOT)
    if not skill.is_file():
        errors.append(f"{label}: missing")
        return
    text = skill.read_text(encoding="utf-8")
    header = re.match(r"---\n(.*?)\n---\n", text, re.DOTALL)
    if not header:
        errors.append(f"{label}: no frontmatter")
        return
    fields = dict(re.findall(r"^([\w-]+): (.+)$", header[1], re.MULTILINE))
    description = fields.get("description", "")
    check(fields.get("name") == folder.name, f"{label}: name must be '{folder.name}'")
    check(re.fullmatch(r"[a-z0-9-]{1,64}", folder.name), f"{label}: name must be kebab-case, at most 64 characters")
    check(0 < len(description) <= 1024, f"{label}: description must have 1 to 1024 characters")
    check(not re.search(r"[<>]|: ", description), f"{label}: description must not contain <, > or ': '")
    check(len(text.splitlines()) < 500, f"{label}: keep it under 500 lines")

    linked = set(re.findall(r"`((?:references|assets|scripts)/[\w./-]+)`", text))
    for path in linked:
        check((folder / path).exists(), f"{label}: links to missing {path}")
    for reference in sorted((folder / "references").glob("*.md")):
        path = f"references/{reference.name}"
        check(path in linked, f"{label}: does not mention {path}, so it would never be read")

    for case in sorted(p for p in (folder / "evals").glob("*") if p.is_dir()):
        for needed in ("prompt.md", "case.yaml"):
            check((case / needed).is_file(), f"{case.relative_to(ROOT)}: missing {needed}")
        check(any((case / "graders").glob("*.md")), f"{case.relative_to(ROOT)}: no graders")


def main():
    marketplace = json.loads((ROOT / ".claude-plugin/marketplace.json").read_text())
    listed = {entry["name"]: entry for entry in marketplace["plugins"]}
    folders = sorted(p for p in (ROOT / "plugins").iterdir() if p.is_dir())
    check(set(listed) == {p.name for p in folders}, "marketplace.json and plugins/ do not list the same plugins")
    count = 0
    for folder in folders:
        manifest = json.loads((folder / ".claude-plugin/plugin.json").read_text())
        check(manifest["name"] == folder.name, f"{folder.name}: plugin.json name differs from its folder")
        check(listed.get(folder.name, {}).get("source") == f"./plugins/{folder.name}",
              f"{folder.name}: wrong source in marketplace.json")
        skills = [p for p in (folder / "skills").iterdir() if p.is_dir()]
        check(skills, f"{folder.name}: has no skills")
        for skill in skills:
            check_skill(skill)
            count += 1
    print("\n".join(errors) if errors else f"OK: {len(folders)} plugin(s), {count} skill(s)")
    return int(bool(errors))


if __name__ == "__main__":
    sys.exit(main())

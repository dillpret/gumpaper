#!/usr/bin/env python3
"""GumPaper's version number: checks it on a change, and says what to publish (README.md).

  version.py check --base REV [--merged]   fail when the version does not fit what changed since REV
  version.py publish [--notes FILE]        print the version if it is new, else nothing; write its notes
"""
import argparse, pathlib, re, subprocess, sys

VERSION = re.compile(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)")
SHIPPED = re.compile(r"(app|ink|core|store|text)/src/(main|release)/")
MAYBE = re.compile(r"(build\.gradle\.kts|settings\.gradle\.kts|gradle\.properties|gradle/.*|(app|ink|core|store|text)/build\.gradle\.kts)")


def parse(text):
    found = VERSION.fullmatch(text.strip())
    if not found:
        raise ValueError(f"not a version like 0.2.0: {text.strip()!r}")
    return tuple(int(n) for n in found.groups())


def name(version):
    return ".".join(map(str, version))


def steps(version):
    major, minor, patch = version
    return [(major, minor, patch + 1), (major, minor + 1, 0), (major + 1, 0, 0)]


def sections(changelog):
    """The notes of every version in the change list."""
    parts = re.split(r"^## (\S+)[ \t]*$", changelog, flags=re.M)
    return {parse(v): notes.strip() for v, notes in zip(parts[1::2], parts[2::2])}


def problems(old, new, changed, tags, notes):
    """Why `new` can't be the version of a change to the files `changed`; `old` is None before there was one."""
    if new == old:
        shipped = [f for f in changed if SHIPPED.match(f)]
        if not shipped:
            return []
        return [f"the app changed ({shipped[0]}{f' and {len(shipped) - 1} more' if len(shipped) > 1 else ''}) "
                f"but version.txt is still {name(new)}, as on main. Raise it to one of: {', '.join(map(name, steps(old)))}"]
    out = []
    if old and new not in steps(old):
        out.append(f"{name(new)} is not one step above main's {name(old)}. Use one of: {', '.join(map(name, steps(old)))}")
    if new in tags:
        out.append(f"v{name(new)} is already published. Take the next number")
    if not notes.get(new):
        out.append(f"CHANGELOG.md has no notes under '## {name(new)}'")
    return out


def to_publish(new, tags, notes):
    """The notes to publish `new` with, or None when it is not above every published version."""
    last = max(tags, default=(0, 0, 0))
    if new <= last:
        return None
    waiting = [v for v in sorted(notes, reverse=True) if last < v <= new and notes[v]]
    if new not in waiting:
        raise ValueError(f"CHANGELOG.md has no notes under '## {name(new)}'")
    if len(waiting) == 1:
        return notes[new]
    return "\n\n".join(f"## {name(v)}\n\n{notes[v]}" for v in waiting)


def git(*args):
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout


def published():
    """Every version tag on GitHub; asked for each time, because a checkout may lack tags."""
    refs = (line.split("refs/tags/v", 1) for line in git("ls-remote", "--tags", "--refs", "origin", "v*").splitlines())
    return {parse(ref[1]) for ref in refs if len(ref) == 2 and VERSION.fullmatch(ref[1])}


def check(base, merged):
    old = parse(git("show", f"{base}:version.txt")) if git("ls-tree", base, "version.txt") else None
    changed = git("diff", "--name-only", "--no-renames", base, "HEAD").splitlines()
    new = parse(pathlib.Path("version.txt").read_text())
    # Once merged, the same run may have published this version a moment ago.
    found = problems(old, new, changed, set() if merged else published(), sections(pathlib.Path("CHANGELOG.md").read_text()))
    for problem in found:
        print(f"::error file=version.txt::{problem}")
    if not found:
        print(f"Version {name(new)} is right" + (f" (main has {name(old)})." if old else "."))
        if new == old and any(MAYBE.fullmatch(f) for f in changed):
            print("::notice::The build files changed. If that changes the installed app (a library it ships, say), raise the version.")
    return 1 if found else 0


def publish(notes_file):
    new = parse(pathlib.Path("version.txt").read_text())
    notes = to_publish(new, published(), sections(pathlib.Path("CHANGELOG.md").read_text()))
    if notes is None:
        print(f"{name(new)} is not above every published version: nothing to publish.", file=sys.stderr)
        return 0
    if notes_file:
        pathlib.Path(notes_file).write_text(notes + "\n")
    print(name(new))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    checking = commands.add_parser("check")
    checking.add_argument("--base", required=True)
    checking.add_argument("--merged", action="store_true")
    commands.add_parser("publish").add_argument("--notes")
    args = parser.parse_args()
    return check(args.base, args.merged) if args.command == "check" else publish(args.notes)


if __name__ == "__main__":
    sys.exit(main())

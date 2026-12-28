#!/usr/bin/env python3
"""Stops new code quality problems without asking for the old ones to be fixed first.

Scans the code as it is now and as it was on main, and fails when the change adds a problem or
makes an old one worse. There is no list of old problems to keep: main itself is the list, so it
can only shrink. What is checked, and what to do when it fails, is in README.md beside this file.

  python3 tools/quality/quality.py              the working tree against where it left origin/main
  python3 tools/quality/quality.py --base REF   against another commit

Needs Python 3.12 and Java 17 or newer. detekt is downloaded once from Maven Central.
"""
import argparse, collections, concurrent.futures, hashlib, io, os, pathlib, re, subprocess, sys, tarfile, tempfile, time, urllib.request
import xml.etree.ElementTree as ET

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent.parent
# The first detekt line that reads Kotlin 2.5; 1.23.8, the last stable one, stops at Kotlin 2.0.
DETEKT = "2.0.0-alpha.8"
DETEKT_SHA256 = "ccd64e300167dea08270c51b67d5aee0cf1d5f89b1be9f03da8a9dfd4f7dcc4c"
DETEKT_URL = f"https://repo1.maven.org/maven2/dev/detekt/detekt-cli/{DETEKT}/detekt-cli-{DETEKT}-all.jar"

FILE_LINES = 500  # lines of code in a file, comments and blank lines left out
LINE_WIDTH = 160  # a longer line counts as two or more, so joining lines never makes a file smaller

# One problem. `name` is the function, class, file or link it is about, or "" when it has none.
# `size` is how bad it is (lines, complexity), or 0 when it is simply there or not.
Finding = collections.namedtuple("Finding", "rule file line name size text message")


# ---- detekt ----

def detekt_jar():
    cache = pathlib.Path(os.environ.get("GUMPAPER_TOOL_CACHE") or pathlib.Path.home() / ".cache" / "gumpaper")
    jar = cache / f"detekt-cli-{DETEKT}-all.jar"
    if jar.is_file() and hashlib.sha256(jar.read_bytes()).hexdigest() == DETEKT_SHA256:
        return jar
    cache.mkdir(parents=True, exist_ok=True)
    for attempt in range(5):
        try:
            data = urllib.request.urlopen(DETEKT_URL, timeout=120).read()
            break
        except OSError as e:
            if attempt == 4:
                raise SystemExit(f"detekt could not be downloaded: {e}")
            time.sleep(5 * (attempt + 1))
    if hashlib.sha256(data).hexdigest() != DETEKT_SHA256:
        raise SystemExit("the detekt download is not the pinned file")
    part = jar.with_suffix(f".{os.getpid()}")
    part.write_bytes(data)
    part.replace(jar)
    return jar


def run_detekt(jar, root, sources):
    dirs = sorted({str(root / "/".join(s.split("/")[:4])) for s in sources})
    with tempfile.TemporaryDirectory() as tmp:
        report = pathlib.Path(tmp) / "report.xml"
        # The limits always come from this tree, so both sides are held to the same ones.
        r = subprocess.run(["java", "-jar", str(jar), "--input", os.pathsep.join(dirs), "--config", str(HERE / "detekt.yml"),
                            "--parallel", "--base-path", str(root), "--report", f"checkstyle:{report}"],
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        # 0 is clean and 2 is "problems found"; anything else means the scan itself did not work.
        if r.returncode not in (0, 2) or not report.is_file():
            raise SystemExit(f"detekt did not run ({r.returncode}):\n{(r.stdout + r.stderr)[-4000:]}")
        return parse_detekt(report.read_text(encoding="utf-8"), sources)


def parse_detekt(xml, sources):
    out = []
    for f in ET.fromstring(xml).iter("file"):
        file = f.get("name").replace("\\", "/")
        file = next((s for s in sources if file == s or file.endswith("/" + s)), file)
        for e in f.iter("error"):
            message, line = e.get("message"), int(e.get("line"))
            name = re.match(r"(?:The function|Function|Class) (\S+) ", message)
            size = re.search(r"\(complexity: (\d+)\)|too long \((\d+)\)", message)
            out.append(Finding(e.get("source").split(".")[-1], file, line, name.group(1) if name else "",
                               int(size.group(1) or size.group(2)) if size else 0, line_text(sources, file, line), message))
    return out


def line_text(sources, file, line):
    lines = sources.get(file, "").split("\n")
    return " ".join(lines[line - 1].split()) if 0 < line <= len(lines) else ""


# ---- checks of our own ----

def without_comments(code):
    """The code with its comments blanked, line numbers kept. Strings are left alone."""
    pattern = r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])+\'|//[^\n]*|/\*[\s\S]*?\*/'
    return re.sub(pattern, lambda m: re.sub(r"[^\n]", " ", m.group()) if m.group()[0] == "/" else m.group(), code)


def file_size(code):
    return sum(1 + (len(l) - 1) // LINE_WIDTH for l in (x.strip() for x in code.split("\n")) if l and not l.startswith("import "))


ORDINAL = re.compile(r"\bordinal\b|\.entries(?:\[|\.get\w*\(|\.elementAt)|\b(?:enumV|v)alues(?:<\w+>)?\(\)(?:\[|\.get\w*\(|\.elementAt)")
SAVES = re.compile(r"\b(?:\w*[mM]eta|save\w*|put\w*|write\w*|read\w*|encode\w*|decode\w*|store\w*)\s*\(|\$\{[^}]*\bordinal\b")
KEEPS_DATA = ("core/", "text/", "store/", "app/src/main/kotlin/app/gumpaper/app/data/", "app/src/main/kotlin/app/gumpaper/app/backup/")


def list_positions(file, code, raw):
    """Saved values that are a place in a list: reordering the list would change old notes."""
    for n, l in enumerate(code.split("\n"), 1):
        if ORDINAL.search(l) and (file.startswith(KEEPS_DATA) or SAVES.search(l)):
            yield Finding("ListPosition", file, n, "", 0, " ".join(l.split()),
                          "A place in a list (ordinal, entries[i]) may end up in saved data, where reordering the list would change old notes. Give each value a fixed code.")


def closing(code, at):
    """Where the bracket opened at `at` closes."""
    depth = 0
    for i in range(at, len(code)):
        if code[i] in "{(":
            depth += 1
        elif code[i] in "})":
            depth -= 1
            if depth == 0:
                return i
    return len(code) - 1


def silent_failures(file, code, raw):
    """runCatching whose failure nobody looks at. detekt only knows about catch blocks."""
    for m in re.finditer(r"\brunCatching\s*[{(]", code):
        after = code[closing(code, m.end() - 1) + 1:].lstrip()
        before = code[code.rfind("\n", 0, m.start()) + 1:m.start()].strip()
        dropped = re.match(r"\.getOr(Null|Default)\b", after)
        # A statement of its own, with nothing done to the result.
        unused = not after.startswith((".", "?", ")", ",")) and (before == "" or before.endswith(("{", ")", "else", ";", "->")))
        n = code.count("\n", 0, m.start()) + 1
        lines = raw.split("\n")
        if (dropped or unused) and not any("expected" in l and "//" in l for l in lines[max(0, n - 2):n]):
            yield Finding("SilentFailure", file, n, "", 0, line_text({file: raw}, file, n),
                          "This drops an error without a trace. Log it with onFailure, or say why it is fine in a comment that starts with `expected:`.")


QUIET = re.compile(r"@(?:file:)?Suppress(?:Warnings)?\s*\([^)]*\"(?:detekt[:.]?)?(?:all|detekt|complexity|exceptions|empty-?blocks|LongMethod|LargeClass|\w*ComplexMethod|ComplexMethod|NestedBlockDepth|SwallowedException|PrintStackTrace|EmptyCatchBlock|ReturnFromFinally|ThrowingExceptionFromFinally)\"", re.I)


def switched_off(file, code, raw):
    for m in QUIET.finditer(code):
        n = code.count("\n", 0, m.start()) + 1
        yield Finding("SwitchedOff", file, n, "", 0, line_text({file: raw}, file, n), "This switches a quality check off in the code. Fix what it found instead.")


APP = "app/src/main/kotlin/app/gumpaper/app/"


def app_links(sources):
    """Which of the app's packages use which others, each with the first place that does."""
    links = {}
    for file, raw in sorted(sources.items()):
        if not file.startswith(APP):
            continue
        rest = file[len(APP):].split("/")
        here = rest[0] if len(rest) > 1 else "(top)"
        for n, l in enumerate(without_comments(raw).split("\n"), 1):
            for m in re.finditer(r"\bapp\.gumpaper\.app\.(\w+)", l):
                there = m.group(1) if m.group(1)[0].islower() else "(top)"
                if there != here and not l.startswith("package "):
                    links.setdefault((here, there), (file, n))
    return links


def reaches(links, start, goal):
    seen, todo = set(), [start]
    while todo:
        at = todo.pop()
        if at == goal:
            return True
        if at not in seen:
            seen.add(at)
            todo += [b for a, b in links if a == at]
    return False


def new_links(before, now, allowed):
    """Links main does not have. A brand-new package may use others, but not in a circle."""
    known = {p for link in before for p in link}
    for (a, b), (file, n) in sorted(now.items()):
        if (a, b) in before or (a, b) in allowed:
            continue
        circle = reaches(now, b, a)
        if (a in known and b in known) or circle:
            yield Finding("PackageLink", file, n, f"{a} -> {b}", 0, "",
                          f"New link between the app's packages: {a} now uses {b}" + (", which also leads back to it" if circle else "") +
                          ". Pass in what it needs instead, or give the reason in tools/quality/allowed-links.txt.")


def allowed_links():
    links = set()
    for l in (HERE / "allowed-links.txt").read_text(encoding="utf-8").splitlines():
        m = re.match(r"\s*([\w()]+)\s*->\s*([\w()]+)\s+\S", l)
        if m:
            links.add((m.group(1), m.group(2)))
    return links


def own_checks(sources):
    out = []
    for file, raw in sorted(sources.items()):
        code = without_comments(raw)
        size = file_size(code)
        if size > FILE_LINES:
            out.append(Finding("FileSize", file, 1, file.split("/")[-1], size, "", f"{file.split('/')[-1]} has {size} lines of code. The most is {FILE_LINES}."))
        for check in (list_positions, silent_failures, switched_off):
            out += check(file, code, raw)
    return out


def lint_baselines(root):
    """What Android lint's baselines excuse, one finding for each kind of problem and module."""
    out = []
    for module in ("app", "ink"):
        file = root / module / "lint-baseline.xml"
        if file.is_file():
            ids = collections.Counter(i.get("id") for i in ET.parse(file).getroot().iter("issue"))
            out += [Finding("LintBaseline", f"{module}/lint-baseline.xml", 1, f"{module} {i}", n, "",
                            f"The lint baseline excuses {n} {i} problems. It may only shrink: fix the new one.") for i, n in sorted(ids.items())]
    return out


# ---- comparing ----

def worse(before, now):
    """The findings in `now` that main does not already have at least as badly.

    A problem that only moved, to another line or another file, is not new.
    """
    old = list(before)

    def take(finding, same):
        fits = [o for o in old if o.rule == finding.rule and o.size >= finding.size and same(o)]
        if fits:
            old.remove(min(fits, key=lambda o: o.size))
        return bool(fits)

    # The closest match first: the same thing in the same file, then moved to another file, and
    # last something renamed (the same size) or reworded where it stands.
    steps = [
        lambda f: lambda o: o.file == f.file and o.name == f.name and o.text == f.text and o.size == f.size,
        lambda f: lambda o: o.file == f.file and o.name == f.name and f.name != "",
        lambda f: lambda o: o.name == f.name and (f.name != "" or o.text == f.text),
        lambda f: lambda o: o.file == f.file and (o.size == f.size),
    ]
    left = sorted(now, key=lambda f: -f.size)
    for step in steps:
        left = [f for f in left if not take(f, step(f))]
    return sorted(left, key=lambda f: (f.file, f.line))


def git(*args, binary=False):
    r = subprocess.run(["git", "-C", str(ROOT), *args], capture_output=True)
    if r.returncode:
        raise SystemExit(f"git {' '.join(args)}: {r.stderr.decode(errors='replace').strip()}")
    return r.stdout if binary else r.stdout.decode().strip()


def base_commit(given):
    if given:
        return git("rev-parse", "--verify", given + "^{commit}")
    base = git("merge-base", "HEAD", "origin/main")
    clean = not git("status", "--porcelain")
    return git("rev-parse", "HEAD^1") if clean and base == git("rev-parse", "HEAD") else base


def read_sources(root):
    return {p.relative_to(root).as_posix(): p.read_text(encoding="utf-8").replace("\r\n", "\n") for p in sorted(root.glob("*/src/main/kotlin/**/*.kt"))}


def scan(jar, root):
    sources = read_sources(root)
    if not sources:
        raise SystemExit(f"no main code found in {root}")
    return run_detekt(jar, root, sources) + own_checks(sources) + lint_baselines(root), app_links(sources)


def main():
    ap = argparse.ArgumentParser(description="Fails when a change adds a code quality problem or makes one worse.")
    ap.add_argument("--base", help="the commit to compare with (default: where this branch left origin/main)")
    base = base_commit(ap.parse_args().base)
    jar = detekt_jar()
    with tempfile.TemporaryDirectory() as tmp, concurrent.futures.ThreadPoolExecutor() as both:
        with tarfile.open(fileobj=io.BytesIO(git("archive", "--format=tar", base, binary=True))) as tar:
            tar.extractall(tmp, filter="data")
        after, main_side = both.submit(scan, jar, ROOT), both.submit(scan, jar, pathlib.Path(tmp).resolve())
        (now, links), (before, links_before) = after.result(), main_side.result()

    # A module's first lint baseline has nothing to be compared with.
    had = {f.file for f in before}
    first = [f for f in now if f.rule == "LintBaseline" and f.file not in had and not git("ls-tree", base, "--", f.file)]
    bad = worse(before, [f for f in now if f not in first])
    bad += new_links(links_before, links, allowed_links())
    report(base, before, now, links_before, links, bad)
    sys.exit(1 if bad else 0)


def report(base, before, now, links_before, links, bad):
    old, new = collections.Counter(f.rule for f in before), collections.Counter(f.rule for f in now)
    old["PackageLink"], new["PackageLink"] = len(links_before), len(links)
    table = ["| Check | On main | Now |", "|---|---:|---:|"] + [f"| {r} | {old[r]} | {new[r]} |" for r in sorted(set(old) | set(new))]
    print("\n".join(table) + "\n")
    for f in bad:
        was = max((o.size for o in before if o.rule == f.rule and o.name == f.name and o.file == f.file and f.name), default=0)
        message = f.message + (f" It was {was} on main and may only get smaller." if f.size and was else "")
        print(f"{f.file}:{f.line}: [{f.rule}] {message}")
        if os.environ.get("GITHUB_ACTIONS"):
            print(f"::error file={f.file},line={f.line},title={f.rule}::{message}")
    verdict = f"{len(bad)} new or worse than on main ({base[:7]}). See tools/quality/README.md." if bad else f"Nothing new or worse than on main ({base[:7]})."
    print(verdict)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as s:
            s.write("## Code quality\n\n" + verdict + "\n\n" + "".join(f"- `{f.file}:{f.line}` {f.rule}: {f.message}\n" for f in bad) + "\n" + "\n".join(table) + "\n")


if __name__ == "__main__":
    main()

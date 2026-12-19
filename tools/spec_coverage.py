#!/usr/bin/env python3
"""Reports which Phase 1 requirements have an automated test that names them.

A test covers an ID when the ID (for example SAFE-05 or AC-30) appears in a test source file,
in a comment or the test name. Prints a Markdown report; with --summary it also appends it to
$GITHUB_STEP_SUMMARY. With --gate it exits 1 when any automatable requirement has no test
(the WU-20 gate: every Phase 1 auto requirement is named by a test, 2026-12-19).
"""
import os, pathlib, re, sys

root = pathlib.Path(__file__).resolve().parent.parent
reqs = []
for line in (root / "spec" / "phase1-requirements.tsv").read_text().splitlines():
    if line.startswith("#") or not line.strip():
        continue
    rid, kind, title = (line.split("\t") + ["", ""])[:3]
    reqs.append((rid, kind, title))

found = {}
for p in root.glob("*/src/*[tT]est*/**/*.kt"):
    for m in re.finditer(r"\b([A-Z]{2,7}-\d{2})\b", p.read_text(errors="ignore")):
        found.setdefault(m.group(1), set()).add(p.name)

auto = [r for r in reqs if r[1] == "auto"]
deferred = [r for r in reqs if r[1] == "deferred"]
covered = [r for r in auto if r[0] in found]
missing = [r for r in auto if r[0] not in found]
lines = [f"## Spec coverage (Phase 1)", "",
         f"{len(covered)} of {len(auto)} automatable requirements are named by a test "
         f"({len(reqs) - len(auto) - len(deferred)} more are manual: performance, device feel, owner judgement; "
         f"{len(deferred)} are deferred to later phases).", "",
         "| ID | Tests | Requirement |", "|---|---|---|"]
for rid, kind, title in auto:
    tests = ", ".join(sorted(found.get(rid, []))) or "**none**"
    lines.append(f"| {rid} | {tests} | {title} |")
if deferred:
    lines += ["", "Deferred: " + ", ".join(r[0] for r in deferred) + "."]
report = "\n".join(lines) + "\n"
print(report)
if "--summary" in sys.argv and os.environ.get("GITHUB_STEP_SUMMARY"):
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
        f.write(report)
if "--gate" in sys.argv and missing:
    print("Untested automatable requirements: " + ", ".join(r[0] for r in missing), file=sys.stderr)
    sys.exit(1)

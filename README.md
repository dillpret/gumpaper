# GumPaper

The real GumPaper app (Phase 1 onward). The throwaway prototype lives in `dillpret/gumpaper-prototype`.
The product specification, ADRs and Bible text package live in the project files, not here; the
ESV text is never committed to this repository (TEXT-04).

## Layout

| Module | Kind | Holds |
|---|---|---|
| `core` | Plain Kotlin | Ids, millimetre geometry, the data model, edits and undo, ink ownership, the eraser, the stroke codec |
| `text` | Plain Kotlin | Bound-text model (sources, division paths, locators, frozen layout) and the Bible package reader |
| `store` | Plain Kotlin | SQLite schema, migrations, safety snapshots, autosave writer |
| `dataset` | Plain Kotlin | PERF-11 heavy dataset generator |
| `ink` | Android library | Wet ink, brushes, grain, mesh and tile caches, tile renderer |
| `app` | Android app | App shell and wiring; screens follow the mockups |

## Building

- Plain-Kotlin tests anywhere: `./gradlew -Pgumpaper.jvmOnly=true test` (needs only Maven Central).
- Code quality: `python3 tools/quality/quality.py` fails when a change adds a problem main does not have (`tools/quality/README.md`). Run it before opening a pull request.
- Android: CI builds everything. `preview` builds install as the separate app **GumPaper Preview**
  (`app.gumpaper.preview`) with their own data. The everyday app (`app.gumpaper`) is built and
  published only from `main`, signed with the release key (see `signing/README.md`).
- Versions: a pull request that changes the installed app raises `version.txt` and adds its notes to
  `CHANGELOG.md`; merging it publishes that version (`tools/version/README.md`).

## Backup

A backup is one ordinary zip file with the whole bag in it, saved and opened through Android's own
file screens, so it can live in Google Drive or anywhere else. GumPaper has no internet access and no
Google sign-in. `store/backup` holds the rules (what is in the file, checking it, trading the bag),
tested on any JVM; `app/backup` holds writing to the chosen place, the daily job and the card.

## A full bag

`store/src/sample` makes one made-up bag with every kind of book, object, tool, ink and decoration
in it. `WholeBagTest` backs it up, restores it as on a clean install and compares every row, file
and drawn page. `tools/install-over.sh` does the same across an update, on an emulator: it fills an
older build with the bag, installs a newer one over it and compares.

## Data saved by earlier builds

**These checks are off until 1.0.** Nothing saved before then has to be kept, so a change to the
schema or to a stored format needs no sample for now.

`store/src/test/resources/older` holds one small, made-up database for each schema and format the
app had saved in when the checks were written. `OlderDataTest` upgrades every one with the current
code, reads all of it and takes every undo step in it; `OlderDataStartTest` starts the app on two of
them on the emulator.

To switch them on at 1.0:

1. Remove the `@Ignore` line from `OlderDataTest` and from `OlderDataStartTest`.
2. Bring `SampleData.kt` up to date with what the app saves (a column nothing fills fails the test).
3. Run `./gradlew -Pgumpaper.jvmOnly=true :store:saveSampleData` and commit the new file.
4. 1.0 starts with an empty bag, so a sample from before it that no longer opens can be deleted
   instead of fixed. Then lower the number of samples `OlderDataTest` expects, and point
   `OlderDataStartTest` at ones that are left.

From then on, every change to the schema or to a stored format repeats steps 2 and 3, and a file
saved by 1.0 or later is never replaced or removed: it is the only copy of what that build saved.
If two branches took the same schema number, the one merged second renumbers its step and makes
its file again.

## License

GumPaper is free software: you can redistribute it and/or modify it under the terms of the GNU
General Public License as published by the Free Software Foundation, either version 3 of the
License, or (at your option) any later version. It is distributed in the hope that it will be
useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
FOR A PARTICULAR PURPOSE. See [LICENSE](LICENSE) for the full text.

Anyone may use, study, copy and change the code, and contribute back; anything built from it and
shared with others must also be released under the GPL with its source.

Bundled third-party material keeps its own licence:

- EB Garamond and Literata fonts (`ink/src/main/assets/fonts/`): SIL Open Font License 1.1, see the
  `*-OFL.txt` files beside them.
- US English hyphenation patterns (`text/src/main/resources/app/gumpaper/text/hyph/`): see
  `hyph-en-us-NOTICE.txt`.
- Bible text is not part of this repository and is not covered by this licence (TEXT-04).


## Spec coverage

Tests name the spec requirements they check (`// Spec: SAFE-05, AC-30` or an ID in a test name).
`spec/phase1-requirements.tsv` lists the Phase 1 requirements and acceptance checks from the
spec's work units; `python3 tools/spec_coverage.py` reports which automatable ones no test names
yet, and CI adds that report to each run's summary.

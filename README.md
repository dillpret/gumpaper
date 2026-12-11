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
- Android: CI builds everything. `preview` builds install as the separate app **GumPaper Preview**
  (`app.gumpaper.preview`) with their own data. The everyday app (`app.gumpaper`) is built and
  published only from `main`, signed with the release key (see `signing/README.md`).

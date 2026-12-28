# Version numbers

GumPaper uses semantic versioning, MAJOR.MINOR.PATCH. The version lives only in `version.txt`; the
app's version name is read from it.

Every pull request that changes what is in the installed app raises the version once, by one step
above main's, and adds a section to `CHANGELOG.md`. The biggest kind of change in it decides:

| Step | From 0.2.1 | For |
|---|---|---|
| PATCH | 0.2.2 | Fixes, speed-ups and internal changes with nothing new to use |
| MINOR | 0.3.0 | A new or changed feature and, before 1.0, a change to how saved data is stored |
| MAJOR | 1.0.0 | Only when the owner says so |

Changes to only tests, build checks or documents leave the version alone and publish nothing.

Bring in main and set the number just before merging. If another pull request took the number,
take the next one. Two that took the same number clash in `CHANGELOG.md`, on purpose.

`python3 tools/version/version.py check --base origin/main` (commit first) is what the cloud's
`quality` job runs. It fails when:

- something under a shipped module's `src/main` changed and the version was not raised;
- the version is not exactly one step above main's, went down, or already has a tag;
- the version has no notes in `CHANGELOG.md`.

A change to only the Gradle files can go either way (a new library version ships, a new test library
does not), so the check just says so.

After a merge, CI publishes main as the release `vMAJOR.MINOR.PATCH` when that version is above every
version tag there is. A version whose run was cancelled by the next merge is never published; its
notes go out with the next one. Version tags are never moved, deleted or reused.

Android's own version code is separate: it is the CI run number. Renaming `ci.yml` would start that
count again from 1, and Android would then refuse every update.

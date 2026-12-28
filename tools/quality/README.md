# The quality check

`python3 tools/quality/quality.py` compares the main code with main and fails when a change adds a
problem or makes an old one worse. The cloud checks run it on every pull request (the `quality`
job); run it before opening one, it takes a few seconds. It needs Python 3.12, Java 17 or newer,
and Maven Central for the first run. It does not need Android.

There is no file of old problems. Main is the list: whatever is there today may stay, whatever is
made smaller or removed can't grow back. A problem that moves to another file is not new.

| Check | The limit | When it fails |
|---|---|---|
| LongMethod | 60 lines | Split the function. |
| CyclomaticComplexMethod, CognitiveComplexMethod | 14, 15 | Move branches into functions with names. A plain table of codes in a `when` is free. |
| NestedBlockDepth | 4 deep | Return early, or move the inside out. |
| LargeClass, FileSize | 600 lines, 500 lines of code | Move one job into a class of its own. Comments, blank lines and imports are free; a line over 160 characters counts as two or more. |
| SwallowedException, EmptyCatchBlock | none | Log the error or pass it on. If dropping it is right, name it `expected` and say why in a comment. |
| SilentFailure | none | The same for `runCatching { }.getOrNull()` and the like: use `onFailure`, or put `// expected: why` on it or the line above. |
| PrintStackTrace, ReturnFromFinally, ThrowingExceptionFromFinally | none | |
| ListPosition | none | Saved values never use `ordinal` or `entries[i]`, because reordering the list would change old notes. Give each value a fixed code. |
| PackageLink | none | The app's packages gain no new links to each other. A new package may use others, but not in a circle. A link chosen on purpose goes in `allowed-links.txt` with its reason. |
| SwitchedOff | none | `@Suppress` can't switch these checks off. |
| LintBaseline | none | See below. |

The limits detekt checks are in `detekt.yml`. The pull request's own limits are used on both
sides, so tightening one never fails code that was already there. The scan looks at main code, not
at tests. ListPosition and SilentFailure read the text of the code, so they can miss unusual ways
of writing the same thing.

## Android lint

The `lint` job runs `./gradlew :app:lintDebug :ink:lintDebug`, which needs the Android SDK and
Google's Maven repository. The problems that were there when it was added are in
`app/lint-baseline.xml` and `ink/lint-baseline.xml`; anything else fails. After fixing some of
them, run `./gradlew :app:updateLintBaselineDebug :ink:updateLintBaselineDebug`. The quality check fails if a
baseline ever excuses more of a kind of problem than it did on main.

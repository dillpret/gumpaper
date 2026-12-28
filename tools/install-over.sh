#!/usr/bin/env bash
# Spec: SCOPE-14, ENG-01
# Installs a newer build over an older one that holds a full bag, and checks that nothing in the
# bag was lost, moved or drawn differently (WholeBagTest).
#
#   tools/install-over.sh <older checkout> <newer checkout> [adb serial]
#
# Both checkouts must be built first, the newer one with a higher version code (this number, not
# version.txt):
#   GITHUB_RUN_NUMBER=1 ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest   (older)
#   GITHUB_RUN_NUMBER=2 ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest   (newer)
# The older checkout needs WholeBagTest too; copy it in if it is from before that test.
#
# For an emulator only: it uninstalls the debug app, with everything in it.
set -euo pipefail
older=${1:?older checkout}; newer=${2:?newer checkout}
serial=${3:-$(adb devices | awk '$1 ~ /^emulator-/ && $2 ~ /^device/ { print $1; exit }')}
[[ $serial == emulator-* ]] || { echo "no emulator is running" >&2; exit 2; }
app=app.gumpaper.debug
apk() { echo "$1/app/build/outputs/apk/debug/app-debug.apk"; }
tests() { echo "$1/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"; }
part() { # name of the part, test
    local out
    out=$(adb -s "$serial" shell am instrument -w -e wholeBag "$1" -e class "app.gumpaper.app.WholeBagTest#$2" $app.test/androidx.test.runner.AndroidJUnitRunner)
    echo "$out"
    grep -q "^OK (1 test)" <<<"$out" || { echo "FAILED: $2" >&2; exit 1; }
}
for f in "$(apk "$older")" "$(tests "$older")" "$(apk "$newer")" "$(tests "$newer")"; do [[ -f $f ]] || { echo "not built: $f" >&2; exit 2; }; done

adb -s "$serial" uninstall $app >/dev/null 2>&1 || true
adb -s "$serial" uninstall $app.test >/dev/null 2>&1 || true
adb -s "$serial" install "$(apk "$older")"
adb -s "$serial" install -t "$(tests "$older")"
part make beforeTheUpdate
adb -s "$serial" install -r "$(apk "$newer")"
adb -s "$serial" install -r -t "$(tests "$newer")"
part check afterTheUpdate
echo "The bag came through the update unchanged."

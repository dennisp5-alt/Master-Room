#!/usr/bin/env bash
# Installs the app and its tests on the running emulator and runs, in order:
#   1. StabilityTest: decoding, AAC, saving, playback stress, the service (notifications allowed)
#   2. the same service check with notifications refused
#   3. UiSmokeTest: the whole flow on the real screens, with screenshots
#   4. RestoreTest after force-stopping the app (a process death), then again with a damaged session
#   5. a new master, killed the moment it is done, must come back
# Every run must pass; results and logcat go to ui-screens/.
set -u
APK=app/build/outputs/apk
PKG=com.dennis.masterroom.trial
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
mkdir -p ui-screens
adb install -r "$APK/debug/app-debug.apk"
adb install -r "$APK/androidTest/debug/app-debug-androidTest.apk"
fails=0
run() {
  local name="$1"; shift
  echo "=== $name" | tee -a ui-screens/result.txt
  adb shell am instrument -w -r "$@" "$RUNNER" > "ui-screens/$name.txt" 2>&1
  cat "ui-screens/$name.txt" >> ui-screens/result.txt
  # One line per test: passed, failed or skipped (assumption not met on this system).
  awk '/INSTRUMENTATION_STATUS: test=/{t=$0; sub(/.*test=/,"",t)} /INSTRUMENTATION_STATUS_CODE: /{c=$2; if (c=="0") print "  pass " t; else if (c=="-2") print "  FAIL " t; else if (c=="-4") print "  skip " t; else if (c=="-3") print "  ignored " t}' "ui-screens/$name.txt"
  grep -E "^OK \(" "ui-screens/$name.txt" || { echo "FAILED: $name"; tail -40 "ui-screens/$name.txt"; fails=$((fails+1)); }
}
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb logcat -c
run stability -e class com.dennis.masterroom.ui.StabilityTest
adb shell am force-stop "$PKG"
run genre-blend -e class com.dennis.masterroom.ui.GenreBlendUiTest
adb shell am force-stop "$PKG"
adb shell pm revoke "$PKG" android.permission.POST_NOTIFICATIONS || true
run service-no-notifications -e class com.dennis.masterroom.ui.StabilityTest#serviceStoppedBeforeItStartsDoesNotCrash
adb shell am force-stop "$PKG"
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
run smoke -e class com.dennis.masterroom.UiSmokeTest#wholeFlow
adb pull "/sdcard/Android/data/$PKG/files/screens/." ui-screens/ || true
adb shell am force-stop "$PKG"
run restore -e class com.dennis.masterroom.ui.RestoreTest#comesBackAfterProcessDeath
adb shell am force-stop "$PKG"
run restore-damaged -e class com.dennis.masterroom.ui.RestoreTest#damagedSessionStillOpens
adb shell am force-stop "$PKG"
# Master a new song and kill the app the moment it says the takes are ready.
run master-then-kill -e class com.dennis.masterroom.UiSmokeTest#masterThenStop
adb shell am force-stop "$PKG"
run restore-after-kill -e class com.dennis.masterroom.ui.RestoreTest#roundFinishedJustBeforeDeathComesBack
adb logcat -d -s StabilityTest:I > ui-screens/measurements.txt || true
echo "=== measurements"; grep -E "PERF|AAC|Length limit|refused" ui-screens/measurements.txt || true
adb logcat -d -t 3000 > ui-screens/logcat.txt || true
echo "runs failed: $fails"
test "$fails" = 0

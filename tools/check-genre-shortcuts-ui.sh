#!/usr/bin/env bash
set -euo pipefail
mkdir -p genre-shortcut-ui-results
APK=app/build/outputs/apk
PKG=com.dennis.masterroom.genretrial
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
adb install -r "$APK/debug/app-debug.apk"
adb install -r "$APK/androidTest/debug/app-debug-androidTest.apk"
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
for cls in GenreBlendUiTest GenreShortcutsUiTest StabilityTest; do
  adb shell am force-stop "$PKG"
  adb shell am instrument -w -r -e class "com.dennis.masterroom.ui.$cls" "$RUNNER" | tee "genre-shortcut-ui-results/$cls.txt"
  grep -E '^OK \(' "genre-shortcut-ui-results/$cls.txt"
done

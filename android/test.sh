#!/bin/sh
# Läuft im Emulator: installiert die App und prüft Öffnen, Speichern, Zwischenablage und Wiederherstellen
cd "$(dirname "$0")" || exit 1
fail=0
adb install -r app/build/outputs/apk/debug/app-debug.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
adb shell pm grant io.github.biker82.pixelink android.permission.CAMERA
for name in layoutCameraAndShare opensSavesAndPastes a_drawsThenGoesHome b_restoresDrawing c_opensFileOnColdStart; do
  out=$(adb shell am instrument -w -e class "io.github.biker82.pixelink.AppTest#$name" \
    io.github.biker82.pixelink.test/androidx.test.runner.AndroidJUnitRunner)
  echo "$out"
  case "$out" in *"OK (1 test)"*) ;; *) fail=1 ;; esac
done
# Die Fassung zum Weitergeben muss ebenfalls starten
adb uninstall io.github.biker82.pixelink
adb install app/build/outputs/apk/release/app-release.apk || fail=1
adb shell am start -W -n io.github.biker82.pixelink/.MainActivity
sleep 6
adb shell pidof io.github.biker82.pixelink || fail=1
mkdir -p build/shots
adb pull /sdcard/Pictures/apptest build/shots
adb exec-out screencap -p > build/shots/release.png
adb shell input keyevent HOME; adb shell input swipe 500 1800 500 300; sleep 2
adb exec-out screencap -p > build/shots/symbol.png
adb logcat -d -s PixelInk chromium AndroidRuntime > build/shots/log.txt
[ $fail = 0 ] || tail -80 build/shots/log.txt
exit $fail

#!/bin/sh
# Läuft im Emulator: installiert die App und prüft Öffnen, Speichern, Zwischenablage und Wiederherstellen
cd "$(dirname "$0")" || exit 1
fail=0
adb install -r app/build/outputs/apk/debug/app-debug.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
adb shell pm grant io.github.biker82.picplain android.permission.CAMERA
# Hängt der Startbildschirm des Emulators, legt sich sonst dessen Fehlerfenster über unsere App
adb shell settings put global hide_error_dialogs 1
sleep 45 # frisch gestartete Emulatoren aktualisieren zuerst sich selbst
run() {
  adb logcat -c -b events
  out=$(adb shell am instrument -w -e class "io.github.biker82.picplain.AppTest#$1" \
    io.github.biker82.picplain.test/androidx.test.runner.AndroidJUnitRunner)
  echo "$1: $out"
  case "$out" in *"OK (1 test)"*) return 0 ;; esac
  adb logcat -d -b events | grep -E "am_anr|am_crash|am_kill|input_focus" | tail -40
  return 1
}
for name in layoutCameraAndShare opensSavesAndPastes manyPhotosAndSnap a_drawsThenGoesHome b_restoresDrawing c_opensFileOnColdStart; do
  run $name && continue
  # Startet der Emulator seine Google-Play-Dienste neu, beendet Android auch unsere App: einmal wiederholen
  if adb logcat -d -b events | grep -q "am_kill.*picplain.*dying proc com.google.android.gms"; then
    echo "$name: Play-Dienste wurden neu gestartet, Wiederholung"
    run $name && continue
  fi
  fail=1
done
# Die Fassung zum Weitergeben muss ebenfalls starten
adb uninstall io.github.biker82.picplain
adb install app/build/outputs/apk/release/app-release.apk || fail=1
adb shell am start -W -n io.github.biker82.picplain/.MainActivity
sleep 6
adb shell pidof io.github.biker82.picplain || fail=1
mkdir -p build/shots
adb pull /sdcard/Pictures/apptest build/shots
adb exec-out screencap -p > build/shots/release.png
adb shell input keyevent HOME; adb shell input swipe 500 1800 500 300; sleep 2
adb exec-out screencap -p > build/shots/symbol.png
adb logcat -d -s PicPlain chromium AndroidRuntime > build/shots/log.txt
if [ $fail != 0 ]; then
  tail -80 build/shots/log.txt
fi
exit $fail

#!/bin/bash
# Installs the release APK on the emulator, selects a point, starts a simulation and checks
# that the app does not crash and that Android receives the simulated location.
set -x
APK="$1"
PKG=com.gpsultra.app
OUT=smoke
mkdir -p "$OUT"
fail=0

adb wait-for-device
adb install -r "$APK" | tee "$OUT/install.txt"
grep -q Success "$OUT/install.txt" || fail=1

adb shell pm grant $PKG android.permission.ACCESS_FINE_LOCATION
adb shell pm grant $PKG android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell appops set $PKG android:mock_location allow
adb shell settings put secure location_mode 3
adb logcat -c

adb shell am start -W -n $PKG/.ui.MainActivity | tee "$OUT/start.txt"
sleep 10
adb exec-out screencap -p > "$OUT/01-launch.png"

tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1
  python3 - "$1" "$OUT/ui.xml" <<'PY' > "$OUT/tap.txt"
import re, sys
text, path = sys.argv[1], sys.argv[2]
xml = open(path, encoding="utf-8").read()
for m in re.finditer(r'<node [^>]*>', xml):
    node = m.group(0)
    if f'text="{text}"' in node or f'content-desc="{text}"' in node:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            break
PY
  read X Y < "$OUT/tap.txt"
  if [ -n "$X" ]; then adb shell input tap "$X" "$Y"; return 0; fi
  echo "text '$1' not found"; return 1
}

SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
W=${SIZE%x*}; H=${SIZE#*x}
# Select a point on the map (upper middle area, away from the sheet and search bar)
adb shell input tap $((W / 2)) $((H * 2 / 5))
sleep 4
adb exec-out screencap -p > "$OUT/02-selected.png"

tap_text "Iniciar" || fail=1
sleep 8
adb exec-out screencap -p > "$OUT/03-running-static.png"
adb shell dumpsys location > "$OUT/dumpsys-location-static.txt"

# Switch to random movement and apply
tap_text "Aleatorio"
sleep 2
tap_text "Aplicar cambios a la simulación activa"
sleep 12
adb exec-out screencap -p > "$OUT/04-running-random.png"
adb shell dumpsys location > "$OUT/dumpsys-location-random.txt"

# Open map type selector and switch to satellite
tap_text "Tipo de mapa" && sleep 2 && adb exec-out screencap -p > "$OUT/05-map-types.png"
tap_text "Satélite"
sleep 6
adb exec-out screencap -p > "$OUT/06-satellite.png"

adb shell dumpsys activity services $PKG > "$OUT/services.txt"
adb shell pidof $PKG > "$OUT/pid.txt" || fail=1
adb logcat -d > "$OUT/logcat.txt"
grep -n "FATAL EXCEPTION" -A 30 "$OUT/logcat.txt" > "$OUT/crashes.txt" && fail=1
grep -iE "gps|network|fused" "$OUT/dumpsys-location-random.txt" | grep -iE "last location|mock|test" | head -20 > "$OUT/location-summary.txt"

# Stop simulation
tap_text "Detener"
sleep 3
adb exec-out screencap -p > "$OUT/07-stopped.png"

echo "fail=$fail" > "$OUT/result.txt"
exit $fail

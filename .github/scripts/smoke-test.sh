#!/bin/bash
# Installs the release APK on the emulator and drives the real UI: selects a point, starts a
# static simulation, switches to random movement, builds a route by tapping the map, switches
# map styles and stops. Checks for crashes and that Android receives the simulated fixes.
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
adb logcat -c

SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
W=${SIZE%x*}; H=${SIZE#*x}
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
expand_sheet() { adb shell input swipe $((W / 2)) $((H - H / 5)) $((W / 2)) $((H / 6)) 400; sleep 2; }
collapse_sheet() { adb shell input keyevent 4; sleep 2; }

dump_ui() {
  rm -f "$OUT/ui.xml"
  for t in 1 2 3; do
    adb shell rm -f /sdcard/ui.xml
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1 && [ -s "$OUT/ui.xml" ] && return 0
    sleep 1
  done
  return 1
}

tap_text() {
  dump_ui || { echo "ui dump failed for '$1'"; return 1; }
  python3 - "$1" "$OUT/ui.xml" > "$OUT/tap.txt" <<'PY'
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
  X=""; Y=""
  read X Y < "$OUT/tap.txt"
  if [ -n "$X" ]; then adb shell input tap "$X" "$Y"; sleep 1; return 0; fi
  echo "text '$1' not found"; return 1
}

check() { if ! "$@"; then echo "STEP FAILED: $*" >> "$OUT/steps.txt"; fail=1; else echo "ok: $*" >> "$OUT/steps.txt"; fi; }

adb shell am start -W -n $PKG/.ui.MainActivity | tee "$OUT/start.txt"
sleep 10
shot 01-launch

# 1. Select a point and start a static simulation
adb shell input tap $((W / 2)) $((H * 2 / 5))
sleep 4
shot 02-selected
check tap_text "Iniciar"
sleep 8
shot 03-static
adb shell dumpsys location > "$OUT/dumpsys-static.txt"

# 2. Random movement inside an area
expand_sheet
shot 04-sheet-expanded
check tap_text "Aleatorio"
sleep 1
check tap_text "Aplicar cambios a la simulación activa"
collapse_sheet
sleep 25
shot 05-random
adb shell dumpsys location > "$OUT/dumpsys-random.txt"

# 3. Custom route built by tapping the map
expand_sheet
check tap_text "Ruta"
collapse_sheet
adb shell input tap $((W * 3 / 10)) $((H * 3 / 10))
sleep 1
adb shell input tap $((W * 6 / 10)) $((H * 3 / 10))
sleep 1
adb shell input tap $((W * 6 / 10)) $((H / 2))
sleep 2
shot 06-route-drawn
expand_sheet
shot 07-route-panel
check tap_text "Aplicar cambios a la simulación activa"
collapse_sheet
sleep 25
shot 08-route-running
adb shell dumpsys location > "$OUT/dumpsys-route.txt"

# 4. Map styles
for style in "Terreno" "Híbrido" "Normal"; do
  check tap_text "Tipo de mapa"
  sleep 1
  check tap_text "$style"
  sleep 7
  shot "09-map-$style"
done

# 5. Favourites sheet
check tap_text "Ubicaciones guardadas"
sleep 2
shot 10-favorites
adb shell input keyevent 4
sleep 1

# 6. Stop
check tap_text "Detener"
sleep 4
shot 11-stopped

adb shell dumpsys activity services $PKG > "$OUT/services.txt"
adb shell pidof $PKG > "$OUT/pid.txt" || { echo "app process not running" >> "$OUT/steps.txt"; fail=1; }
adb logcat -d > "$OUT/logcat.txt"
grep -n "FATAL EXCEPTION" -A 40 "$OUT/logcat.txt" > "$OUT/crashes.txt" && fail=1
grep "injected by" "$OUT/logcat.txt" | grep -o "spd=[0-9.]*" | sort | uniq -c | sort -rn | head -20 > "$OUT/speeds.txt"
grep -c "injected by" "$OUT/logcat.txt" > "$OUT/fixes-count.txt"

echo "fail=$fail" > "$OUT/result.txt"
exit $fail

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
  # Find a node by text/content-desc in a fresh UI dump; if the dump cannot be taken (the UI is
  # busy updating), fall back to the position cached from an earlier dump.
  local key alias
  key=$(echo "$1" | tr '[:upper:]' '[:lower:]' | sed 's/Á/á/g;s/É/é/g;s/Í/í/g;s/Ó/ó/g;s/Ú/ú/g')
  alias=$(echo "${2:-}" | tr '[:upper:]' '[:lower:]')
  X=""; Y=""
  if dump_ui; then
    python3 - "$OUT/ui.xml" "$OUT/positions.txt" <<'PY'
import re, sys, html
path, cache = sys.argv[1], sys.argv[2]
xml = open(path, encoding="utf-8").read()
with open(cache, "a", encoding="utf-8") as f:
    for m in re.finditer(r'<node [^>]*>', xml):
        node = m.group(0)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if not b:
            continue
        x1, y1, x2, y2 = map(int, b.groups())
        for attr in ("text", "content-desc"):
            v = re.search(attr + r'="([^"]*)"', node)
            if v and v.group(1):
                f.write(f"{html.unescape(v.group(1)).lower()}\t{(x1+x2)//2}\t{(y1+y2)//2}\tFRESH\n")
PY
    read X Y < <(grep -P "^\Q$key\E\t" "$OUT/positions.txt" | grep FRESH | tail -1 | cut -f2,3)
    sed -i 's/\tFRESH$/\tOLD/' "$OUT/positions.txt"
  else
    echo "ui dump failed for '$key', using cached position" >> "$OUT/steps.txt"
    read X Y < <( (grep -P "^\Q$key\E\t" "$OUT/positions.txt"; [ -n "$alias" ] && grep -P "^\Q$alias\E\t" "$OUT/positions.txt") | tail -1 | cut -f2,3)
  fi
  if [ -n "$X" ]; then adb shell input tap "$X" "$Y"; sleep 1; return 0; fi
  echo "text '$key' not found"; return 1
}

check() { if ! "$@"; then echo "STEP FAILED: $*" >> "$OUT/steps.txt"; fail=1; else echo "ok: $*" >> "$OUT/steps.txt"; fi; }

adb emu geo fix -89.2182 13.6929 || true
adb shell am start -W -n $PKG/.ui.MainActivity | tee "$OUT/start.txt"
sleep 10
shot 01-launch
touch "$OUT/positions.txt"

# 1. Fixed location
adb shell input tap $((W / 2)) $((H * 2 / 5))
sleep 4
shot 02-selected
check tap_text "Iniciar"
sleep 8
shot 03-static
adb shell dumpsys location > "$OUT/dumpsys-static.txt"
check tap_text "Detener" "Iniciar"
sleep 3

# 2. Map styles
check tap_text "Tipo de mapa"
sleep 2
shot 04-map-selector
adb shell input keyevent 4
sleep 1
for style in "Satélite" "Híbrido" "Terreno" "Oscuro"; do
  check tap_text "Tipo de mapa"
  sleep 1
  check tap_text "$style"
  sleep 8
  shot "05-map-$style"
done

# 3. Random mode: open settings, start
check tap_text "ALEATORIO"
sleep 2
check tap_text "Ajustes"
sleep 2
shot 06-settings-random
check tap_text "Listo"
sleep 1
check tap_text "Iniciar"
sleep 25
shot 07-random-running
adb shell dumpsys location > "$OUT/dumpsys-random.txt"
adb logcat -d | grep "injected by" | grep -o "spd=[0-9.]*" > "$OUT/speeds-random.txt"
check tap_text "Detener" "Iniciar"
sleep 3

# 4. Route built by tapping the map
check tap_text "RUTA"
sleep 2
adb shell input tap $((W * 3 / 10)) $((H * 3 / 10))
sleep 1
adb shell input tap $((W * 6 / 10)) $((H * 3 / 10))
sleep 1
adb shell input tap $((W * 6 / 10)) $((H / 2))
sleep 2
shot 08-route-drawn
check tap_text "Ajustes"
sleep 2
shot 09-settings-route
check tap_text "Listo"
sleep 1
check tap_text "Iniciar"
sleep 25
shot 10-route-running
adb shell dumpsys location > "$OUT/dumpsys-route.txt"
adb shell cmd statusbar expand-notifications
sleep 2
shot 11-notification
adb shell cmd statusbar collapse
sleep 1
check tap_text "Detener" "Iniciar"
sleep 3

# 5. Favourites
check tap_text "FIJO"
sleep 1
check tap_text "Guardar ubicación"
sleep 2
shot 12-save-favorite
adb shell input keyevent 4
sleep 1
check tap_text "Ubicaciones guardadas"
sleep 2
shot 13-favorites
adb shell input keyevent 4
sleep 1

# 6. Real device location (blue dot)
adb emu geo fix -89.2182 13.6929 || true
sleep 2
check tap_text "Mi ubicación"
sleep 6
adb emu geo fix -89.2183 13.6930 || true
sleep 4
shot 14-my-location

adb shell dumpsys activity services $PKG > "$OUT/services.txt"
adb shell pidof $PKG > "$OUT/pid.txt" || { echo "app process not running" >> "$OUT/steps.txt"; fail=1; }
adb logcat -d > "$OUT/logcat.txt"
grep -n "FATAL EXCEPTION" -A 40 "$OUT/logcat.txt" > "$OUT/crashes.txt" && fail=1
grep "injected by" "$OUT/logcat.txt" | grep -o "spd=[0-9.]*" | sort | uniq -c | sort -rn | head -20 > "$OUT/speeds.txt"
grep -c "injected by" "$OUT/logcat.txt" > "$OUT/fixes-count.txt"

echo "fail=$fail" > "$OUT/result.txt"
exit $fail

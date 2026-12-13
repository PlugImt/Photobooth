#!/usr/bin/env bash
# Measures the booth's energy footprint on the tablet over a fixed window.
# Usage: tools/energy-measure.sh <label> [seconds=300] [serial]
# Leave the app on the welcome screen (or the screen to measure) during the window; output goes to build/energy/<label>/.
set -euo pipefail
label=${1:?label}; secs=${2:-300}; serial=${3:-${ANDROID_SERIAL:-}}
adb() { command adb ${serial:+-s "$serial"} "$@"; }
out="build/energy/$label"; mkdir -p "$out"
pkg=com.photobooth
adb shell dumpsys battery > "$out/battery-start.txt"
adb shell dumpsys batterystats --reset > /dev/null
adb shell dumpsys gfxinfo $pkg reset > /dev/null
adb shell dumpsys cpuinfo > /dev/null
start_level=$(adb shell dumpsys battery | awk '/ level:/{print $2}')
echo "[$label] measuring ${secs}s, battery ${start_level}%"
for i in $(seq 1 $((secs / 30))); do
  adb shell top -b -n 1 -o PID,%CPU,RES,ARGS | grep -E "$pkg|surfaceflinger" | head -3 >> "$out/top.txt" || true
  sleep 30
done
end_level=$(adb shell dumpsys battery | awk '/ level:/{print $2}')
adb shell dumpsys battery > "$out/battery-end.txt"
adb shell dumpsys batterystats $pkg > "$out/batterystats.txt"
adb shell dumpsys gfxinfo $pkg framestats > "$out/gfxinfo.txt"
adb shell dumpsys cpuinfo > "$out/cpuinfo.txt"
adb shell dumpsys power | grep -iE "wake lock|PARTIAL|FULL|SCREEN" > "$out/power.txt" || true
adb shell dumpsys usb > "$out/usb.txt" || true
{
  echo "battery: ${start_level}% -> ${end_level}% in ${secs}s"
  grep -E "Total frames rendered|Janky frames" "$out/gfxinfo.txt" | head -2
  grep -E "$pkg" "$out/cpuinfo.txt" | head -2
  awk '{s+=$2; n++} END {if (n) printf "app %%CPU avg (top): %.1f\n", s/n}' <(grep "$pkg" "$out/top.txt" | awk '{print $1, $2}')
  grep -E "Estimated power use|Uid u0a.*: " "$out/batterystats.txt" | head -3
  grep -E "max current|current now|charge counter|status:|AC powered|USB powered" "$out/battery-end.txt"
} | tee "$out/summary.txt"

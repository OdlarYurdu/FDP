#!/usr/bin/env bash
# speed.sh APK DM SAMPLES RESULT
# How long the app as it is released takes to start and to open documents for the first time, on the device at hand:
# installed as from a browser, installed together with its profile as FDP updates itself, and with all of its code
# compiled, which is the best there can be. The first two take turns, because a device gets faster and slower by itself.
set -euo pipefail
apk=$1 dm=$2 samples=$3 result=$4
app=az.odlaryurdu.fdp
times=5
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
# Android knows that they belong together by their names.
cp "$apk" "$work/FDP.apk"
cp "$dm" "$work/FDP.dm"

office=application/vnd.openxmlformats-officedocument
declare -A type=([avionika.pdf]=application/pdf [hesabat.docx]=$office.wordprocessingml.document [teqdimat.pptx]=$office.presentationml.presentation [cedvel.xlsx]=$office.spreadsheetml.sheet)
declare -A uri
# Android says that it has started a little before its storage is there.
for _ in $(seq 60); do
  ! adb shell 'touch /sdcard/Download/ready && rm /sdcard/Download/ready' > /dev/null 2>&1 || break
  sleep 1
done
for file in "${!type[@]}"; do
  adb push "$samples/$file" /sdcard/Download/ > /dev/null
done
adb shell content call --uri content://media --method scan_volume --arg external_primary > /dev/null || true
for file in "${!type[@]}"; do
  for _ in $(seq 20); do
    id=$(adb shell "content query --uri content://media/external/file --projection _id --where \"_display_name='$file'\"" | sed -nE 's/.*_id=([0-9]+).*/\1/p' | head -1)
    [ -z "$id" ] || break
    sleep 1
  done
  [ -n "$id" ] || { echo "::error::The device does not find $file"; exit 1; }
  uri[$file]=content://media/external/file/$id
done

# Milliseconds from the start of the app until it shows what it was started for.
start() {
  adb shell am force-stop $app
  # FDP keeps the pages it has made, and opening them again says nothing.
  [ "$1" = home ] || adb shell pm clear $app > /dev/null
  sleep 1.5
  adb logcat -c
  if [ "$1" = home ]; then adb shell am start -W -n $app/.MainActivity > /dev/null
  else adb shell am start -W -n $app/.MainActivity -a android.intent.action.VIEW -d "${uri[$1]}" -t "${type[$1]}" --grant-read-uri-permission > /dev/null; fi
  local drawn
  for _ in $(seq 100); do
    drawn=$(adb logcat -d -s ActivityTaskManager:I | sed -nE "s/.*Fully drawn $app.*: \+(([0-9]+)s)?([0-9]+)ms.*/\2 \3/p" | tail -1)
    [ -z "$drawn" ] || break
    sleep 0.2
  done
  [ -n "$drawn" ] || { echo "::error::$1 is not shown" >&2; adb logcat -d | tail -60 >&2; exit 1; }
  awk '{ print NF == 2 ? $1 * 1000 + $2 : $1 }' <<< "$drawn"
}

round() {
  for what in home avionika.pdf hesabat.docx teqdimat.pptx cedvel.xlsx; do
    for _ in $(seq $times); do start $what >> "$work/$1 $what"; done
  done
}

state() { adb shell dumpsys package dexopt | grep -A4 "\[$app\]" | grep -oE 'status=[a-z-]+\]? ?\[?reason=[a-z-]+' | head -1; }

for turn in 1 2; do
  adb uninstall $app > /dev/null 2>&1 || true
  adb install "$work/FDP.apk" > /dev/null
  echo "Without the profile, turn $turn: $(state)"
  round plain
  adb uninstall $app > /dev/null
  adb install-multiple "$work/FDP.apk" "$work/FDP.dm" > /dev/null
  profiled=$(state)
  echo "With the profile, turn $turn: $profiled"
  # Otherwise Android has thrown the profile away, and FDP would hand it over for nothing.
  grep -q speed-profile <<< "$profiled" || { echo "::error::Android has not used the profile"; adb shell dumpsys package dexopt | grep -A6 "\[$app\]"; exit 1; }
  round profiled
done
adb shell cmd package compile -m speed -f $app > /dev/null
echo "Everything compiled: $(state)"
round all

median() { sort -n "$work/$1" | awk '{ a[NR] = $1 } END { print int((a[int((NR + 1) / 2)] + a[int(NR / 2) + 1]) / 2) }'; }
{
  echo "| First opening, ms (median) | Without profile | With profile | Everything compiled |"
  echo "|---|---|---|---|"
  for what in home avionika.pdf hesabat.docx teqdimat.pptx cedvel.xlsx; do
    echo "| $what | $(median "plain $what") | $(median "profiled $what") | $(median "all $what") |"
  done
  echo
  for f in "$work"/*\ *; do echo "$(basename "$f"): $(paste -sd' ' "$f")"; done
} | tee "$result"

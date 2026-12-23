#!/usr/bin/env bash
# Temporary: repeats two tests and notes memory, to find out why the emulator stops.
out=trial; mkdir -p $out
trap 'kill $(jobs -p) 2> /dev/null' EXIT
adb shell settings put global hide_error_dialogs 1
adb install -g app/build/outputs/apk/debug/app-x86_64-debug.apk; adb install -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell getprop | grep -iE "hwui|vulkan|egl|gles" > $out/props.txt
adb logcat -G 8M; adb logcat -v time > $out/logcat.txt 2>&1 &
( while true; do
  echo "$(date +%T) host $(free -m | awk '/Mem/{print "used",$3,"avail",$7}') emulator $(ps -eo rss,comm | awk '/qemu/{s+=$1} END{print int(s/1024)}') app $(timeout 8 adb shell dumpsys meminfo az.odlaryurdu.fdp 2>/dev/null | awk '/Native Heap:/{n=$3} /Graphics:/{g=$2} /TOTAL PSS:/{t=$3} END{print "native",n,"graphics",g,"total",t}')"
  sleep 4; done > $out/memory.txt 2>&1 ) &
for i in $(seq 5); do for t in swipesCountWhenThePhoneIsSlow trialQuickSwipes; do
  echo "$(date +%T) $i $t" | tee -a $out/memory.txt
  timeout 300 adb shell am instrument -w -e locale az -e class az.odlaryurdu.fdp.ui.UiTest#$t az.odlaryurdu.fdp.test/androidx.test.runner.AndroidJUnitRunner > $out/$i-$t.txt 2>&1
  grep -E "^OK|FAILURES|Error|crashed|Process|not found|offline" $out/$i-$t.txt | head -3
  if grep -q FAILURES $out/$i-$t.txt; then adb pull /sdcard/Android/data/az.odlaryurdu.fdp/files/shots $out/shots-$i > /dev/null 2>&1; fi
  if ! timeout 15 adb shell true; then echo "EMULATOR GONE in $i $t"; sleep 10; mkdir -p $out/crash; for d in /tmp/android-runner/emu-crash*; do cp -r "$d" $out/crash/; done; ls -laR $out/crash; tail -4 $out/memory.txt; exit 1; fi
done; done

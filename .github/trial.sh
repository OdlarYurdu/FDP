mkdir -p out
adb shell settings put global hide_error_dialogs 1
adb install app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
runner=$(adb shell pm list instrumentation | tr -d '\r' | grep -i odlaryurdu | sed -E 's/instrumentation:([^ ]+).*/\1/')
for i in 1 2 3 4 5 6; do
  adb logcat -c
  adb shell am instrument -w -e locale en -e trial $1 -e class az.odlaryurdu.fdp.ui.UiTest#writesWithTheKeysOfThePhone "$runner" > out/result-$i.txt 2>&1
  adb logcat -d -s fdpime:I > out/log-$i.txt
  tail -4 out/result-$i.txt
done
exit 0

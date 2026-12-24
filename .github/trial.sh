mkdir -p out
adb root; sleep 5; adb wait-for-device
adb shell settings put global hide_error_dialogs 1
adb install app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
runner=$(adb shell pm list instrumentation | tr -d '\r' | grep -i odlaryurdu | sed -E 's/instrumentation:([^ ]+).*/\1/')
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
  adb shell am instrument -w -e locale en -e class az.odlaryurdu.fdp.ui.UiTest#trialOfBoldKeys "$runner" > out/result-$i.txt 2>&1
  adb pull /sdcard/Android/data/az.odlaryurdu.fdp/files/shots out/shots-$i > /dev/null; rm -f out/shots-$i/*home*
  tail -4 out/result-$i.txt
done
exit 0

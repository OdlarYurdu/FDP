#!/usr/bin/env bash
# inspect.sh VERSION APK...
# Looks at what was built before it is signed: only FDP itself, in the right version, not open to
# debuggers and with no other permissions than these may get the key.
set -euo pipefail
version=$1
shift
allowed="android.permission.CAMERA
android.permission.INTERNET
android.permission.REQUEST_INSTALL_PACKAGES
az.odlaryurdu.fdp.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
aapt=${AAPT2:-$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/aapt2}
for apk in "$@"; do
  about=$("$aapt" dump badging "$apk")
  fail() { echo "::error::$(basename "$apk"): $1"; exit 1; }
  grep -q "^package: name='az.odlaryurdu.fdp' .*versionName='$version'" <<< "$about" || fail "not FDP $version"
  if grep -q "^application-debuggable" <<< "$about"; then fail "open to debuggers"; fi
  used=$(sed -nE "s/^uses-permission[^:]*: name='([^']+)'.*/\1/p" <<< "$about" | sort -u)
  more=$(comm -23 <(echo "$used") <(sort <<< "$allowed"))
  [ -z "$more" ] || fail "unexpected permission: $more"
done

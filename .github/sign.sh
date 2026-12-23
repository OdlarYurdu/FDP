#!/usr/bin/env bash
# sign.sh KEYSTORE LINEAGE APK...
# FDP was first signed with a key named "Android Debug", which says nothing about who made the app.
# This signs with the key "fdp" and encloses the proof (LINEAGE) that the old key handed over to it,
# so that phones with an older FDP accept the update. A keystore without "fdp" leaves the APKs as they are.
set -euo pipefail
keystore=$1 lineage=$2
shift 2
if ! keytool -list -keystore "$keystore" -storepass android -alias fdp > /dev/null 2>&1; then
  echo "::notice::The keystore holds only the old key; the APKs stay signed with it."
  exit 0
fi
signer=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/apksigner
for apk in "$@"; do
  # Android 12 and newer read scheme 3. Scheme 2 cannot change keys and would show the old one again.
  "$signer" sign --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false \
    --ks "$keystore" --ks-pass pass:android --ks-key-alias androiddebugkey \
    --next-signer --ks "$keystore" --ks-pass pass:android --ks-key-alias fdp \
    --lineage "$lineage" --rotation-min-sdk-version 28 "$apk"
done

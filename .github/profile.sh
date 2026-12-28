#!/usr/bin/env bash
# profile.sh DM APK...
# Looks at the list of code that Android compiles while it installs FDP (see baseline-prof.txt). FDP hands it over with
# an update. It must hold nothing else, be made for Android 12 and newer, and fit the code of every one of the APKs.
set -euo pipefail
dm=$1
shift
fail() { echo "::error::$(basename "$dm"): $1"; exit 1; }
[ "$(unzip -Z1 "$dm" | sort | paste -sd' ')" = "primary.prof primary.profm" ] || fail "holds something else: $(unzip -Z1 "$dm" | paste -sd' ')"
[ "$(unzip -p "$dm" primary.prof | head -c 7 | tr '\0' ' ')" = "pro 015" ] || fail "not made for Android 12 and newer"
[ "$(stat -c %s "$dm")" -lt 1000000 ] || fail "larger than FDP accepts"
code=$(for apk in "$@"; do unzip -v "$apk" '*.dex' | awk '$NF ~ /dex$/ { print $(NF-1), $NF }'; done | sort -u)
[ "$(wc -l <<< "$code")" = 1 ] || fail "the APKs do not have the same code: $code"

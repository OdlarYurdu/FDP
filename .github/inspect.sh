#!/usr/bin/env bash
# inspect.sh VERSION APK...
# Looks at what was built before it is signed: only FDP itself, in the right version, not open to
# debuggers, with no other permissions than these and with native code that keeps to itself may get the key.
set -euo pipefail
version=$1
shift
allowed="android.permission.CAMERA
android.permission.INTERNET
android.permission.REQUEST_INSTALL_PACKAGES
az.odlaryurdu.fdp.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
# What native code would need to reach the network, to start programs or to bring in more code.
reach='__(sendto|recvfrom)_chk|accept4?|bind|connect|getaddrinfo|gethostby.*|listen|recv(from|m?msg)?|send(to|m?msg)?|socket|(android_)?dlopen(_ext)?|exec[a-z]+|f?execve|popen|posix_spawnp?|system|syscall|v?fork'
libs=$(mktemp -d)
trap 'rm -r "$libs"' EXIT
aapt=${AAPT2:-$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/aapt2}
for apk in "$@"; do
  about=$("$aapt" dump badging "$apk")
  fail() { echo "::error::$(basename "$apk"): $1"; exit 1; }
  grep -q "^package: name='az.odlaryurdu.fdp' .*versionName='$version'" <<< "$about" || fail "not FDP $version"
  if grep -q "^application-debuggable" <<< "$about"; then fail "open to debuggers"; fi
  used=$(sed -nE "s/^uses-permission[^:]*: name='([^']+)'.*/\1/p" <<< "$about" | sort -u)
  more=$(comm -23 <(echo "$used") <(sort <<< "$allowed"))
  [ -z "$more" ] || fail "unexpected permission: $more"
  unzip -q "$apk" 'lib/*' -d "$libs/$(basename "$apk")"
  for dir in "$libs/$(basename "$apk")"/lib/*; do
    # The engine of the scanner has to be the one in the repository: engine.yml builds that again whenever it changes.
    cmp "$dir/libscan.so" "$(dirname "$0")/../app/src/main/jniLibs/$(basename "$dir")/libscan.so" || fail "another engine of the scanner"
  done
  for lib in "$libs/$(basename "$apk")"/lib/*/*.so; do
    name=$(basename "$lib")
    needs=$(readelf --dyn-syms --wide "$lib" | awk '$7 == "UND" { sub("@.*", "", $8); print $8 }')
    grep -qx __cxa_finalize <<< "$needs" || fail "$name cannot be read"
    asks=$(grep -xE "$reach" <<< "$needs" || true)
    # MuPDF can ask the system for an external "zip" when it writes Word files. FDP writes them itself.
    # The engine of the scanner uses "syscall" for its locks and the numbers of its threads. It was built from its sources and compared above.
    case "$name $asks" in "$name " | "libmupdf_java.so system" | "libscan.so syscall") ;; *) fail "$name can use: $asks" ;; esac
  done
done

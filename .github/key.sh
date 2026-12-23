#!/usr/bin/env bash
# key.sh FILE: writes the keystore from the secret in $KEY to FILE and checks that it holds the keys of FDP.
set -euo pipefail
[ -n "${KEY:-}" ] || { echo "::error::The secret FDP_SIGNING_KEY is missing (Settings -> Secrets and variables -> Actions)."; exit 1; }
umask 077
tr -d '[:space:]' <<< "$KEY" | base64 -d > "$1" || { echo "::error::FDP_SIGNING_KEY was not copied completely."; exit 1; }
has() { keytool -list -v -keystore "$1" -storepass android -alias "$2" 2> /dev/null | tr -d ':' | grep -i "SHA256 *$3" > /dev/null; }
has "$1" androiddebugkey "$OLD_CERTIFICATE" || { echo "::error::FDP_SIGNING_KEY was not copied completely, or it is another key."; exit 1; }
has "$1" fdp "$CERTIFICATE" || { echo "::error::FDP_SIGNING_KEY still holds the old key. Put the text of the new file into it."; exit 1; }
echo "::notice::The new signing key is in place."

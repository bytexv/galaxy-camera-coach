#!/bin/sh
# Requires the isolated detectorreplay application and matching test APK installed on an offline local AVD.
set -eu
if [ "$#" -ne 4 ]; then
    echo "Usage: replay-device.sh emulator-PORT samples.bin.gz private-output-dir output-name" >&2
    exit 2
fi
serial=$1
bundle=$2
out=$3
prefix=$4
case "$serial" in emulator-[0-9]*) ;; *) echo "Expected a local AVD" >&2; exit 2;; esac
case "$prefix" in ''|*[!a-zA-Z0-9_-]*) exit 2;; esac
app=dev.stillpoint.camera.detectorreplay
device() { adb -s "$serial" "$@"; }
test "$(device shell cmd connectivity airplane-mode | tr -d '\r')" = enabled
test -s "$bundle"
mkdir -p "$out"
device shell run-as "$app" mkdir -p files
device shell -T run-as "$app" dd of=files/replay.bin.gz bs=65536 < "$bundle" >/dev/null
host_sha=$(shasum -a 256 "$bundle" | cut -d' ' -f1)
guest_sha=$(device shell run-as "$app" sha256sum files/replay.bin.gz | cut -d' ' -f1)
test "$host_sha" = "$guest_sha"
device shell am instrument -w -r -e class dev.stillpoint.camera.DetectorReplayTest "$app.test/androidx.test.runner.AndroidJUnitRunner" > "$out/$prefix.instrumentation.log"
grep -q 'OK (1 test)' "$out/$prefix.instrumentation.log"
device exec-out run-as "$app" cat files/detections.tsv > "$out/$prefix.detections.tsv"
device exec-out run-as "$app" cat files/tracks.tsv > "$out/$prefix.tracks.tsv"
device shell run-as "$app" rm files/replay.bin.gz files/detections.tsv files/tracks.tsv

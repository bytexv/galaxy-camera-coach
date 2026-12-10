#!/bin/sh
set -eu
if [ "$#" -ne 2 ]; then echo "Usage: sh experiments/android-shadow/run.sh weights.txt private-output-dir" >&2; exit 2; fi
test -f "$1"
d=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
root=$(CDPATH='' cd -- "$d/../.." && pwd)
out=$2
mkdir -p "$out"; out=$(CDPATH='' cd -- "$out" && pwd)
generated="$out/generated"
mkdir -p "$generated/dev/stillpoint/camera" "$out/host"
cp "$root/experiments/observed/ObservedFeatures.java" "$generated/dev/stillpoint/camera/"
cp "$1" "$out/shadow.weights"
shasum -a 256 "$out/shadow.weights" "$root/experiments/observed/ObservedFeatures.java" > "$out/inputs.sha256"
javac -d "$out/host" "$root/experiments/observed/ObservedFeatures.java" "$d/Golden.java"
java -cp "$out/host" dev.stillpoint.camera.Golden "$out/shadow.weights" > "$out/shadow.golden"
cd "$root"
./gradlew --offline -Dshadow.generated="$generated" -I "$d/shadow.init.gradle" :app:assembleDebug :app:assembleDebugAndroidTest > "$out/build.log"
serial=emulator-5558
app=dev.stillpoint.camera.experiment
device() { adb -s "$serial" "$@"; }
if ! device get-state 2>/dev/null | tr -d '\r' | grep -qx device; then
    echo "Start the disposable Stillpoint_API33 AVD on emulator-5558 before running this test." >&2
    exit 2
fi
test "$(device shell getprop ro.boot.qemu | tr -d '\r')" = 1
device emu avd name | tr -d '\r' | grep -qx 'Stillpoint_API33'
test "$(device shell getprop ro.build.version.sdk | tr -d '\r')" = "33"
device install --no-incremental -r -t app/build/outputs/apk/debug/app-debug.apk
device install --no-incremental -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
device shell pm grant "$app" android.permission.CAMERA
device shell input keyevent KEYCODE_WAKEUP
device shell wm dismiss-keyguard
prior_auto=$(device shell settings get system accelerometer_rotation | tr -d '\r')
prior_rotation=$(device shell settings get system user_rotation | tr -d '\r')
restore() {
    for entry in "accelerometer_rotation:$prior_auto" "user_rotation:$prior_rotation"; do
        key=${entry%%:*}; value=${entry#*:}
        if [ "$value" = null ]; then device shell settings delete system "$key" >/dev/null
        else device shell settings put system "$key" "$value"; fi
    done
    device emu automation play "$ANDROID_HOME/emulator/resources/macros/Reset_position" >/dev/null || true
}
trap restore EXIT
device shell settings put system accelerometer_rotation 0
device shell settings put system user_rotation 0
device shell run-as "$app" mkdir -p files
for file in shadow.weights shadow.golden; do
    device push "$out/$file" "/data/local/tmp/$file" >/dev/null
    device shell run-as "$app" cp "/data/local/tmp/$file" "files/$file"
done
device emu automation play "$ANDROID_HOME/emulator/resources/macros/Reset_position"
sleep 1
trace="shadow-$(date +%s)-$$"
device shell am force-stop "$app"
device shell am instrument -w -r -e shadowRun "$trace" -e class dev.stillpoint.camera.ShadowDeviceTest "$app.test/androidx.test.runner.AndroidJUnitRunner" > "$out/instrumentation.log" &
case_pid=$!
requested=0
for trial in $(seq 1 100); do
    if device logcat -d -s StillpointShadow:I | grep -Fq "$trace REQUEST_MOTION"; then
        device emu automation play "$ANDROID_HOME/emulator/resources/macros/Track_horizontal_plane" > "$out/motion.log"
        requested=1; break
    fi
    kill -0 "$case_pid" 2>/dev/null || break
    sleep 1
done
wait "$case_pid"
device logcat -d -s StillpointShadow:I | grep -F "$trace " > "$out/metrics.log"
cat "$out/metrics.log"
test "$requested" = 1
grep -q 'OK (1 test)' "$out/instrumentation.log"
grep -q OK "$out/motion.log"
echo "PASS. Private results: $out"
